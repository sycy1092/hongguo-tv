package cn.hongguo.tv.media;

import android.media.MediaDataSource;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import cn.hongguo.tv.cache.MediaCache;

/**
 * 边下载边解密边播放。
 *
 * 上游的是 faststart MP4：ftyp + moov 在最前面，moov 里的 stco/stsz 给出了
 * 每个加密样本的绝对偏移和大小。以前必须把整集下载完才能解密，因为解密器
 * 用的是完整文件；其实只要拿到 moov，就可以按偏移顺序逐样本解密，把明文
 * 写进一个持续增长的文件，同时让 MediaPlayer 通过 MediaDataSource 从里面读。
 *
 * 流程：
 *   1. HTTP 顺序读文件头（ftyp/moov/free ... 直到 mdat 头）
 *   2. 解析样本表，把 moov 的加密信令改掉，先把文件头写进明文临时文件
 *   3. 通知播放器可以起播（MediaDataSource.getSize 返回完整文件长度）
 *   4. 继续读 mdat，遇到加密样本就按样本序号解密后写盘；其余字节原样写
 *   5. 全部写完把 .part 改名成正式缓存文件
 *
 * 读到的位置超过已写好的字节时，MediaDataSource.readAt 会阻塞等下载，
 * 所以不会读到不完整的数据；取消/退出时 .part 会被删掉，不影响已有缓存。
 */
public final class StreamingEpisode {

    private static final String TAG = "HgStream";
    private static final int MAX_HEADER_BYTES = 32 * 1024 * 1024;
    private static final int MAX_SAMPLE_BYTES = 32 * 1024 * 1024;
    private static final long MAX_FILE_BYTES = 512L * 1024 * 1024;

    private StreamingEpisode() {
    }

    public interface Listener {
        void onProgress(String stage, int pct);

        /** source 实际是 MediaDataSource（只在 API 23+ 才有，用 Object 避免旧系统加载不到类）。 */
        void onReady(Object source);

        void onDone(File plain);

        void onError(String message);
    }

    /** moov 不在前面、没有样本表等：退回原来的整集下载路径。 */
    public static final class NotStreamable extends IOException {
        public NotStreamable() {
            super("片源不支持流式播放");
        }
    }

    /**
     * 尝试从 urls 里流式播放；成功后后台线程会一直跑到整集写完（onDone）。
     * 成功返回时 listener 已经收到了 onDone；失败通过 listener.onError 报告，
     * NotStreamable 抛给调用方去走旧的整集下载。
     */
    public static void stream(String vid, String definition, List<String> urls, String spadeA,
                              MediaCache cache, PreparationCancellation cancellation, Listener listener)
            throws NotStreamable {
        File plain = cache.plainFile(vid, definition);
        File staged = new File(plain.getPath() + ".part");
        Exception last = null;
        if (urls != null) {
            for (String url : urls) {
                if (url == null || url.isEmpty()) continue;
                if (cancellation.cancelled()) return;
                Job job = new Job(vid, definition, plain, staged, cancellation, listener);
                try {
                    job.run(url, spadeA);
                    return;
                } catch (NotStreamable notStreamable) {
                    job.cleanup();
                    throw notStreamable;
                } catch (InterruptedIOException stop) {
                    boolean closed = job.closed;
                    job.cleanup();
                    if (closed || cancellation.cancelled()) return;
                    last = stop;
                } catch (Throwable error) {
                    boolean closed = job.closed;
                    boolean ready = job.readyNotified;
                    boolean done = job.success;
                    job.cleanup();
                    if (done) return;
                    if (closed) return;
                    if (cancellation.cancelled() || Thread.currentThread().isInterrupted()) return;
                    if (ready) {
                        Log.w(TAG, "流式播放中断", error);
                        listener.onError(message(error, "视频加载中断，请重试"));
                        return;
                    }
                    last = error instanceof Exception ? (Exception) error : new IOException(error);
                }
            }
        }
        if (cancellation.cancelled()) return;
        listener.onError(message(last, "视频暂时加载失败，请稍后重试"));
    }

    private static String message(Throwable error, String fallback) {
        String text = error == null ? null : error.getMessage();
        return text == null || text.isEmpty() ? fallback : text;
    }

    private static final class Job {
        final File plain;
        final File staged;
        final PreparationCancellation cancellation;
        final Listener listener;
        final Object lock = new Object();

        volatile long total;
        volatile long available;
        volatile boolean finished;
        volatile boolean failed;
        volatile boolean closed;
        volatile boolean readyNotified;
        volatile String failure = "";

        HttpURLConnection connection;
        RandomAccessFile writer;
        Source source;
        boolean success;
        int lastPct = -1;

        Job(String vid, String definition, File plain, File staged,
            PreparationCancellation cancellation, Listener listener) {
            this.plain = plain;
            this.staged = staged;
            this.cancellation = cancellation;
            this.listener = listener;
        }

        void run(String url, String spadeA) throws Exception {
            cancellation.bindWorker();
            cancellation.check();
            checkClosed();
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0");
            connection = c;
            cancellation.bindConnection(c);
            int status;
            try {
                status = c.getResponseCode();
            } catch (IOException error) {
                if (closed) throw new InterruptedIOException("source closed");
                throw error;
            }
            if (status != 200) throw new IOException("片源不可用（HTTP " + status + "）");
            long declared = contentLength(c);
            if (declared <= 0 || declared > MAX_FILE_BYTES) throw new NotStreamable();
            total = declared;

            InputStream in = new BufferedInputStream(c.getInputStream(), 64 * 1024);
            try {
                ByteArrayOutputStream header = new ByteArrayOutputStream(256 * 1024);
                Decryptor.StreamLayout layout = null;
                long pos = 0;
                long mdatPayloadStart = -1;
                while (pos < total) {
                    checkClosed();
                    cancellation.check();
                    byte[] boxHeader = new byte[8];
                    readFully(in, boxHeader, 0, 8);
                    long size = u32(boxHeader, 0);
                    String type = new String(boxHeader, 4, 4, StandardCharsets.US_ASCII);
                    int headerSize = 8;
                    byte[] extended = null;
                    if (size == 1) {
                        extended = new byte[8];
                        readFully(in, extended, 0, 8);
                        size = u64(extended, 0);
                        headerSize = 16;
                    } else if (size == 0) {
                        size = total - pos;
                    }
                    if (size < headerSize || size > total - pos) throw new IOException("MP4 结构异常");
                    if ("mdat".equals(type)) {
                        if (layout == null) throw new NotStreamable();
                        header.write(boxHeader);
                        if (extended != null) header.write(extended);
                        mdatPayloadStart = pos + headerSize;
                        pos += headerSize;
                        break;
                    }
                    if (size > MAX_HEADER_BYTES - header.size()) throw new NotStreamable();
                    header.write(boxHeader);
                    if (extended != null) header.write(extended);
                    int payload = (int) (size - headerSize);
                    if ("moov".equals(type)) {
                        byte[] moov = new byte[payload];
                        readFully(in, moov, 0, payload);
                        header.write(moov);
                        try {
                            layout = Decryptor.streamLayout(header.toByteArray());
                        } catch (Exception unsupported) {
                            throw new NotStreamable();
                        }
                    } else if (payload > 0) {
                        byte[] buffer = new byte[Math.min(64 * 1024, payload)];
                        int remain = payload;
                        while (remain > 0) {
                            checkClosed();
                            cancellation.check();
                            int want = Math.min(buffer.length, remain);
                            readFully(in, buffer, 0, want);
                            header.write(buffer, 0, want);
                            remain -= want;
                        }
                    }
                    pos += size;
                }
                if (layout == null || mdatPayloadStart < 0) throw new NotStreamable();
                byte[] headerBytes = header.toByteArray();
                if (headerBytes.length != mdatPayloadStart) throw new IOException("文件头长度不一致");
                // 样本表必须都落在 mdat 之后、文件长度之内，且同一轨的偏移递增；
                // 不满足说明不是我们能边下边解的 faststart MP4，退回整集下载。
                for (Decryptor.StreamTrack track : layout.tracks) {
                    long previous = -1;
                    for (int i = 0; i < track.sizes.length; i++) {
                        int sampleSize = track.sizes[i];
                        long offset = track.offsets[i];
                        if (sampleSize <= 0 || sampleSize > MAX_SAMPLE_BYTES
                                || offset < mdatPayloadStart || offset < previous
                                || offset + sampleSize > total) {
                            throw new NotStreamable();
                        }
                        previous = offset;
                    }
                }

                byte[] key = Spade.contentKey(spadeA);
                if (key == null) throw new IOException("密钥解析失败");
                SecretKeySpec keySpec = new SecretKeySpec(key, "AES");
                Decryptor.stripEncryptionSignaling(headerBytes, layout.videoCodec);

                writer = new RandomAccessFile(staged, "rw");
                writer.setLength(0);
                writer.write(headerBytes);
                synchronized (lock) {
                    available = headerBytes.length;
                    lock.notifyAll();
                }
                source = new Source(staged, this);
                readyNotified = true;
                listener.onProgress("下载中", 0);
                listener.onReady(source);

                // 按文件偏移顺序处理 mdat：普通字节原样写，加密样本解密后写。
                int[] next = new int[layout.tracks.size()];
                byte[] copyBuffer = new byte[64 * 1024];
                long streamPos = mdatPayloadStart;
                while (streamPos < total) {
                    checkClosed();
                    cancellation.check();
                    long minOffset = Long.MAX_VALUE;
                    int trackIndex = -1;
                    for (int t = 0; t < layout.tracks.size(); t++) {
                        Decryptor.StreamTrack track = layout.tracks.get(t);
                        if (next[t] >= track.sizes.length) continue;
                        long offset = track.offsets[next[t]];
                        if (offset < minOffset) {
                            minOffset = offset;
                            trackIndex = t;
                        }
                    }
                    if (trackIndex < 0) {
                        copyInput(in, writer, total - streamPos, copyBuffer, this);
                        availableChanged(total - streamPos);
                        streamPos = total;
                        break;
                    }
                    Decryptor.StreamTrack track = layout.tracks.get(trackIndex);
                    if (minOffset < streamPos) {
                        long end = minOffset + track.sizes[next[trackIndex]];
                        if (end <= streamPos) {
                            next[trackIndex]++;
                            continue;
                        }
                        throw new IOException("样本偏移异常");
                    }
                    if (minOffset > streamPos) {
                        long gap = minOffset - streamPos;
                        copyInput(in, writer, gap, copyBuffer, this);
                        availableChanged(gap);
                        streamPos = minOffset;
                    }
                    int sampleIndex = next[trackIndex];
                    int sampleSize = track.sizes[sampleIndex];
                    if (sampleSize <= 0 || sampleSize > MAX_SAMPLE_BYTES) throw new IOException("样本大小异常");
                    if (minOffset + sampleSize > total) throw new IOException("样本超出文件");
                    byte[] sample = new byte[sampleSize];
                    readFully(in, sample, 0, sampleSize);
                    cancellation.check();
                    checkClosed();
                    decryptSample(sample, sampleSize, keySpec, track.baseIv + sampleIndex);
                    writer.write(sample);
                    availableChanged(sampleSize);
                    next[trackIndex]++;
                    streamPos += sampleSize;
                }
                checkClosed();
                cancellation.check();
                if (streamPos != total) throw new IOException("下载不完整");
                writer.close();
                writer = null;
                if (!staged.renameTo(plain)) {
                    copyFile(staged, plain, cancellation);
                    staged.delete();
                }
                synchronized (lock) {
                    available = total;
                    finished = true;
                    lock.notifyAll();
                }
                success = true;
                listener.onProgress("就绪", 100);
                listener.onDone(plain);
            } catch (Exception error) {
                fail(error);
                throw error;
            } catch (Error error) {
                fail(error);
                throw error;
            } finally {
                closeWriter();
                try {
                    in.close();
                } catch (Exception ignored) {
                }
                try {
                    c.disconnect();
                } catch (Exception ignored) {
                }
                cancellation.clearConnection(c);
                if (!success) staged.delete();
            }
        }

        void fail(Throwable error) {
            synchronized (lock) {
                failed = true;
                failure = message(error, "视频加载失败");
                lock.notifyAll();
            }
        }

        void availableChanged(long delta) {
            long now;
            synchronized (lock) {
                available += delta;
                now = available;
                lock.notifyAll();
            }
            int pct = total > 0 ? (int) (now * 85 / total) : 0;
            if (pct != lastPct && (pct <= 1 || pct >= 84 || pct % 5 == 0)) {
                lastPct = pct;
                listener.onProgress("下载中", pct);
            }
        }

        void cleanup() {
            closeWriter();
            if (source != null) {
                source.closeReaderOnly();
                source = null;
            }
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (Exception ignored) {
                }
            }
            if (!success) staged.delete();
        }

        void closeWriter() {
            if (writer != null) {
                try {
                    writer.close();
                } catch (Exception ignored) {
                }
                writer = null;
            }
        }

        void checkClosed() throws InterruptedIOException {
            if (closed) throw new InterruptedIOException("source closed");
        }

        long contentLength(HttpURLConnection c) {
            // getContentLengthLong 是 API 24 才有的；这里手动解析头，兼容 Android 6。
            String header = c.getHeaderField("Content-Length");
            if (header != null) {
                try {
                    return Long.parseLong(header.trim());
                } catch (NumberFormatException ignored) {
                }
            }
            return -1;
        }
    }

    private static void readFully(InputStream in, byte[] buffer, int offset, int length)
            throws IOException {
        int done = 0;
        while (done < length) {
            int n = in.read(buffer, offset + done, length - done);
            if (n < 0) throw new IOException("下载不完整");
            done += n;
        }
    }

    private static void copyInput(InputStream in, RandomAccessFile out, long count, byte[] buffer,
                                  Job job) throws Exception {
        long remain = count;
        while (remain > 0) {
            job.checkClosed();
            job.cancellation.check();
            int want = (int) Math.min(buffer.length, remain);
            int n = in.read(buffer, 0, want);
            if (n < 0) throw new IOException("下载不完整");
            out.write(buffer, 0, n);
            remain -= n;
        }
    }

    private static void decryptSample(byte[] data, int length, SecretKeySpec key, long high)
            throws Exception {
        byte[] iv = new byte[16];
        for (int b = 0; b < 8; b++) {
            iv[b] = (byte) (high >>> (56 - b * 8));
        }
        Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(iv));
        byte[] plain = cipher.doFinal(data, 0, length);
        System.arraycopy(plain, 0, data, 0, length);
    }

    private static void copyFile(File from, File to, PreparationCancellation cancellation)
            throws Exception {
        try (InputStream in = new FileInputStream(from);
             FileOutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[64 * 1024];
            while (true) {
                cancellation.check();
                int n = in.read(buffer);
                if (n < 0) break;
                out.write(buffer, 0, n);
            }
        }
    }

    private static long u32(byte[] data, int p) {
        return ((long) (data[p] & 0xFF) << 24) | ((data[p + 1] & 0xFF) << 16)
                | ((data[p + 2] & 0xFF) << 8) | (data[p + 3] & 0xFF);
    }

    private static long u64(byte[] data, int p) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (data[p + i] & 0xFF);
        return v;
    }

    /** MediaPlayer 从这里随机读明文；读到还没写完的位置会等后台线程。 */
    static final class Source extends MediaDataSource {
        private final Job job;
        private final RandomAccessFile reader;
        private final FileChannel channel;
        private volatile boolean closed;

        Source(File staged, Job job) throws IOException {
            this.job = job;
            this.reader = new RandomAccessFile(staged, "r");
            this.channel = reader.getChannel();
        }

        @Override
        public int readAt(long position, byte[] buffer, int offset, int size) throws IOException {
            if (closed) throw new IOException("source closed");
            if (position < 0 || buffer == null || offset < 0 || size < 0
                    || offset + size > buffer.length) {
                throw new IOException("bad read");
            }
            if (size == 0) return 0;
            long availableNow;
            synchronized (job.lock) {
                while (true) {
                    if (closed) throw new IOException("source closed");
                    if (job.failed) throw new IOException(job.failure.isEmpty()
                            ? "stream failed" : job.failure);
                    if (job.available > position) {
                        availableNow = job.available;
                        break;
                    }
                    if (job.finished && job.available >= job.total) {
                        if (position >= job.total) return -1;
                        availableNow = job.available;
                        break;
                    }
                    try {
                        job.lock.wait(200);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("interrupted");
                    }
                }
            }
            if (position >= job.total) return -1;
            int want = (int) Math.min(size, Math.min(availableNow, job.total) - position);
            if (want <= 0) return -1;
            ByteBuffer bytes = ByteBuffer.wrap(buffer, offset, want);
            int n = channel.read(bytes, position);
            if (n < 0) return -1;
            return n;
        }

        @Override
        public long getSize() {
            return job.total;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (!job.finished && !job.failed) {
                job.closed = true;
            }
            synchronized (job.lock) {
                job.lock.notifyAll();
            }
            closeReaderOnly();
            if (job.closed && !job.finished && job.connection != null) {
                final HttpURLConnection active = job.connection;
                new Thread(() -> {
                    try {
                        active.disconnect();
                    } catch (Exception ignored) {
                    }
                }, "stream-close").start();
            }
        }

        void closeReaderOnly() {
            try {
                channel.close();
            } catch (Exception ignored) {
            }
            try {
                reader.close();
            } catch (Exception ignored) {
            }
        }
    }
}

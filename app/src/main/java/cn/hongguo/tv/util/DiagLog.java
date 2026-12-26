package cn.hongguo.tv.util;

import java.io.File;
import java.io.FileWriter;
import java.io.RandomAccessFile;

/**
 * 播放诊断日志：写到 files/play-debug.txt（外部 files 目录，adb 可直接 pull）。
 *
 * <p>手机上看不到 logcat，复现「播完一集卡在缓冲中」后把这份文件发出来就能定位：
 * 每次 play() / 取流 / 缓存锁 / 下载 / onPrepared / 失败 / 看门狗触发都会带时间戳记一行。
 * 文件超过 512KB 时只保留末尾 256KB，不会无限长。</p>
 */
public final class DiagLog {
    private static final Object LOCK = new Object();
    private static final long MAX_BYTES = 512L * 1024;
    private static final long KEEP_BYTES = 256L * 1024;
    private static volatile File target;

    private DiagLog() {
    }

    public static void init(File dir) {
        if (dir == null) return;
        File f = new File(dir, "play-debug.txt");
        target = f;
        try {
            if (!f.exists()) f.createNewFile();
        } catch (Exception ignored) {
        }
    }

    public static File file() {
        return target;
    }

    public static void log(String tag, String message) {
        File f = target;
        if (f == null) return;
        synchronized (LOCK) {
            try {
                if (f.length() > MAX_BYTES) trim(f);
                try (FileWriter writer = new FileWriter(f, true)) {
                    writer.write(System.currentTimeMillis() + " [" + Thread.currentThread().getName()
                            + "] " + tag + " " + message + "\n");
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void trim(File f) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            long length = raf.length();
            int keep = (int) Math.min(KEEP_BYTES, length);
            byte[] tail = new byte[keep];
            raf.seek(length - keep);
            raf.readFully(tail);
            raf.setLength(0);
            raf.write(tail);
        } catch (Exception ignored) {
        }
    }
}

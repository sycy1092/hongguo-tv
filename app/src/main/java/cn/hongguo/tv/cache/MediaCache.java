package cn.hongguo.tv.cache;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 解密后 mp4 的本地缓存。
 *
 * 为什么落盘：
 *   片源是 CENC 加密的 faststart MP4，moov 里记的样本偏移是相对完整文件的。
 *   播放页现在会先把文件头（moov）读出来，按样本偏移边下载边解密写进
 *   这里的 .part 文件，MediaDataSource 直接读正在增长的明文；整集写完后
 *   改名为正式明文缓存，同一集第二次播放直接命中。旧系统/非 faststart
 *   片源仍走「整集下载 → 解密 → 播放本地文件」的原路径。
 *
 * 为什么用「清晰度 + vid」做 key：
 *   同一集不同清晰度的密文与密钥都不同，混用会解出噪声。
 *
 * 淘汰策略：按最后访问时间清理，上限 2GB。电视盒子存储小，
 * 不设上限很快会把用户空间吃满。
 */
public final class MediaCache {

    private static final String TAG = "HgCache";

    /** 缓存上限。超了按最久未使用删除。 */
    private static final long MAX_BYTES = 2L * 1024 * 1024 * 1024;

    private final File dir;

    public MediaCache(Context ctx) {
        this.dir = new File(ctx.getCacheDir(), "media");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            Log.w(TAG, "缓存目录创建失败: " + dir);
        }
    }

    /** 某一集某清晰度的明文缓存文件。 */
    public File plainFile(String vid, String definition) {
        return new File(dir, key(vid, definition) + ".mp4");
    }

    /** 密文临时文件（解密完就删）。 */
    public File cipherFile(String vid, String definition) {
        return new File(dir, key(vid, definition) + ".enc");
    }

    /** 明文是否已就绪且非空。 */
    public boolean has(String vid, String definition) {
        File f = plainFile(vid, definition);
        if (!f.isFile() || f.length() <= 0) {
            return false;
        }
        // 触摸一下，让 LRU 淘汰知道它刚被用过
        f.setLastModified(System.currentTimeMillis());
        return true;
    }

    /** 临时文件（.enc 密文 / .part 未提交的明文）放多久算残留（按年龄清理时只删超过这个时长的）。 */
    private static final long STALE_TEMP_MS = 60L * 60L * 1000L;

    /** 清理：先删残留的临时文件，再按最后访问时间淘汰到上限以内。 */
    public void trim() {
        trim(MAX_BYTES, 0);
    }

    /**
     * 按「总量 + 未使用时长」清理：先删残留临时文件；明文超过 maxAgeMillis 没再被访问就删；
     * 剩下的按最后访问时间淘汰到 limitBytes 以内。
     *
     * @param limitBytes   明文缓存保留上限（字节）
     * @param maxAgeMillis 多久没访问就删（毫秒；&lt;=0 表示不按年龄清，只按上限）
     * @return 本次删掉的字节数
     */
    public long trim(long limitBytes, long maxAgeMillis) {
        File[] files = dir.listFiles();
        if (files == null) {
            return 0;
        }
        long freed = 0;
        long now = System.currentTimeMillis();
        long total = 0;
        java.util.List<File> alive = new java.util.ArrayList<>();
        for (File f : files) {
            if (!f.isFile()) {
                continue;
            }
            String name = f.getName();
            long len = f.length();
            // 密文 / 未提交的明文是中间产物。旧行为是任何时刻都可删；自动清理可能和
            // 下载并行（启动时），所以按年龄清的时候只删放久了的，别动正在写的。
            if (name.endsWith(".enc") || name.endsWith(".part")) {
                if (maxAgeMillis <= 0 || now - f.lastModified() > STALE_TEMP_MS) {
                    if (f.delete()) {
                        freed += len;
                        Log.i(TAG, "清理残留临时文件 " + name);
                    }
                }
                continue;
            }
            if (maxAgeMillis > 0 && now - f.lastModified() > maxAgeMillis) {
                if (f.delete()) {
                    freed += len;
                    Log.i(TAG, "清理过期缓存 " + name + " (" + len / 1024 / 1024 + "MB)");
                }
                continue;
            }
            total += len;
            alive.add(f);
        }
        if (total <= limitBytes) {
            return freed;
        }
        // 最久未访问的排前面
        java.util.Collections.sort(alive, (a, b) ->
                Long.compare(a.lastModified(), b.lastModified()));
        for (File f : alive) {
            if (total <= limitBytes) {
                break;
            }
            long len = f.length();
            if (f.delete()) {
                total -= len;
                freed += len;
                Log.i(TAG, "淘汰 " + f.getName() + " (" + len / 1024 / 1024 + "MB)");
            }
        }
        return freed;
    }

    /** 缓存占用（字节）。 */
    public long usedBytes() {
        long total = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile()) {
                    total += f.length();
                }
            }
        }
        return total;
    }

    /** 清空全部缓存。 */
    public void clear() {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            f.delete();
        }
    }

    /**
     * 缓存键：vid + 清晰度 的短哈希。
     *
     * 不用原名拼接是因为 vid 很长、清晰度带斜杠之类字符，
     * 直接做文件名在不同文件系统上行为不一致。
     */
    private static String key(String vid, String definition) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] h = md.digest((vid + "|" + definition).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) {
                sb.append(String.format(Locale.US, "%02x", h[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return vid.hashCode() + "-" + definition.hashCode();
        }
    }
}

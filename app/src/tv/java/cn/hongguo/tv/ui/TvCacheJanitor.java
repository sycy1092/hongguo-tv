package cn.hongguo.tv.ui;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.util.Locale;

import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.update.ApkInstaller;

/**
 * TV 端缓存自动维护。
 *
 * <p>盒子 /data 只有 5.6GB（空闲约 1.6GB），原来播放缓存上限 2GB，而且只有退出播放页
 * 才会 trim，缓存很容易攒得很大。现在：</p>
 *   · 播放缓存上限 512MB；7 天没再访问的直接删；
 *   · 应用每次启动后台自动清理一次；退出播放页也用同一套规则；
 *   · 顺手清掉过期的片库快照（json）和旧安装包；
 *   · 账号页可以看当前缓存占用、手动清空。</p>
 */
public final class TvCacheJanitor {

    private static final String TAG = "HgCache";

    /** 解密播放缓存上限：原来 2GB → 512MB。 */
    public static final long MAX_MEDIA_BYTES = 512L * 1024 * 1024;
    /** 播放缓存多久没再访问就清掉（7 天）。 */
    public static final long MAX_MEDIA_AGE_MS = 7L * 24 * 60 * 60 * 1000;
    /** 片库快照的有效期，和 CatalogRepository 自己判断的 7 天一致。 */
    private static final long CATALOG_AGE_MS = 7L * 24 * 60 * 60 * 1000;

    private TvCacheJanitor() {
    }

    /** 应用启动时调用：后台线程里自动清理，不阻塞界面。 */
    public static void autoTrimAsync(final Context context) {
        final Context app = context.getApplicationContext();
        Thread thread = new Thread(() -> trim(app), "tv-cache-auto");
        thread.setDaemon(true);
        thread.start();
    }

    /** 自动清理一次，返回释放的字节数。 */
    public static long trim(Context context) {
        long before = usedBytes(context);
        try {
            new MediaCache(context).trim(MAX_MEDIA_BYTES, MAX_MEDIA_AGE_MS);
        } catch (Throwable error) {
            Log.w(TAG, "自动清理播放缓存失败", error);
        }
        try {
            purgeOlder(new File(context.getCacheDir(), "catalog-v1"), CATALOG_AGE_MS);
        } catch (Throwable ignored) {
        }
        try {
            ApkInstaller.cleanOld(context);
        } catch (Throwable ignored) {
        }
        long after = usedBytes(context);
        if (before != after) {
            Log.i(TAG, "自动清理缓存 " + mb(before) + " -> " + mb(after));
        }
        return Math.max(0, before - after);
    }

    /** 当前缓存目录（播放缓存 + 片库快照 + 安装包）的总占用，字节。 */
    public static long usedBytes(Context context) {
        return sizeOf(context.getCacheDir());
    }

    /**
     * 手动清空：播放缓存 + 片库快照（旧安装包由 cleanOld 处理）。
     * 观看记录、追剧、预约不在缓存目录，不受影响。返回释放的字节数。
     */
    public static long clearAll(Context context) {
        long before = usedBytes(context);
        try {
            new MediaCache(context).clear();
        } catch (Throwable error) {
            Log.w(TAG, "清空播放缓存失败", error);
        }
        deleteChildren(new File(context.getCacheDir(), "catalog-v1"));
        try {
            ApkInstaller.cleanOld(context);
        } catch (Throwable ignored) {
        }
        long after = usedBytes(context);
        long freed = Math.max(0, before - after);
        Log.i(TAG, "手动清理缓存 " + mb(before) + " -> " + mb(after));
        return freed;
    }

    /** 读数文本：0 B / 312 MB / 1.2 GB。 */
    public static String format(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024) return (bytes / 1024) + " KB";
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.0f MB", bytes / 1024d / 1024d);
        return String.format(Locale.US, "%.1f GB", bytes / 1024d / 1024d / 1024d);
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, "%.1f MB", bytes / 1024d / 1024d);
    }

    /** 删掉目录里超过 maxAgeMillis 没动过的文件（不递归子目录）。 */
    private static long purgeOlder(File dir, long maxAgeMillis) {
        long freed = 0;
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return 0;
        long now = System.currentTimeMillis();
        for (File f : files) {
            if (f.isFile() && now - f.lastModified() > maxAgeMillis) {
                long len = f.length();
                if (f.delete()) freed += len;
            }
        }
        return freed;
    }

    private static long sizeOf(File file) {
        if (file == null) return 0;
        if (file.isFile()) return file.length();
        long total = 0;
        File[] files = file.listFiles();
        if (files != null) {
            for (File f : files) total += sizeOf(f);
        }
        return total;
    }

    private static void deleteChildren(File dir) {
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                deleteChildren(f);
                f.delete();
            } else {
                f.delete();
            }
        }
    }
}

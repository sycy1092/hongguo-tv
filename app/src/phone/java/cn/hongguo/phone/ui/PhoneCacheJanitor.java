package cn.hongguo.phone.ui;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.update.ApkInstaller;

/**
 * 手机版缓存自动维护（对应 TV 的 TvCacheJanitor）。
 *
 * 手机版之前从不 trim，几周下来视频缓存可以涨到七八 GB。策略：
 *   - 解密播放缓存上限 800MB，7 天没再访问的直接删；确保整个应用缓存稳定在 1GB 内；
 *   - 启动、回到推荐页、退出播放页时后台执行，不阻塞界面；
 *   - 顺手清过期的片库快照和旧安装包。
 */
final class PhoneCacheJanitor {

    private static final String TAG = "HgCache";
    /** 播放缓存上限：700MB，给扫描间隔内的新下载和其它缓存留出余量，整个 App 缓存控制在 1GB 内。 */
    static final long MAX_MEDIA_BYTES = 700L * 1024 * 1024;
    private static final long MAX_MEDIA_AGE_MS = 7L * 24 * 60 * 60 * 1000;
    private static final long CHECK_INTERVAL_MS = 15_000L;

    private static final Object LAST_LOCK = new Object();
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static long lastCheckAt;

    private PhoneCacheJanitor() {
    }

    /** 每两分钟最多检查一次；真正清理放到后台线程。 */
    static void maybeTrimAsync(Context context) {
        long now = System.currentTimeMillis();
        synchronized (LAST_LOCK) {
            if (now - lastCheckAt < CHECK_INTERVAL_MS) return;
            lastCheckAt = now;
        }
        autoTrimAsync(context);
    }

    static void autoTrimAsync(final Context context) {
        final Context app = context.getApplicationContext();
        if (!RUNNING.compareAndSet(false, true)) return;
        Thread thread = new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                trim(app);
            } finally {
                RUNNING.set(false);
            }
        }, "phone-cache-auto");
        thread.setDaemon(true);
        thread.start();
    }

    static long trim(Context context) {
        long before = 0;
        long after = 0;
        long freed = 0;
        try {
            MediaCache cache = new MediaCache(context);
            before = cache.usedBytes();
            freed = cache.trim(MAX_MEDIA_BYTES, MAX_MEDIA_AGE_MS);
            after = cache.usedBytes();
        } catch (Throwable error) {
            Log.w(TAG, "清理播放缓存失败", error);
        }
        try {
            purgeOlder(new File(context.getCacheDir(), "catalog-v1"), MAX_MEDIA_AGE_MS);
        } catch (Throwable ignored) {
        }
        try {
            ApkInstaller.cleanOld(context);
        } catch (Throwable ignored) {
        }
        cn.hongguo.tv.util.DiagLog.log("cache-trim", "before=" + before + " after=" + after + " freed=" + freed);
        Log.i(TAG, "手机缓存清理 " + mb(before) + " -> " + mb(after));
        return Math.max(0, freed);
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, "%.1f MB", bytes / 1024d / 1024d);
    }

    private static void purgeOlder(File dir, long maxAgeMillis) {
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return;
        long now = System.currentTimeMillis();
        for (File file : files) {
            if (file.isFile() && now - file.lastModified() > maxAgeMillis) file.delete();
        }
    }
}

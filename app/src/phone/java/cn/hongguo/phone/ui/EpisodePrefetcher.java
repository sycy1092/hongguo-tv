package cn.hongguo.phone.ui;

import java.util.List;

import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.media.EpisodePreparer;
import cn.hongguo.tv.media.PreparationCancellation;
import cn.hongguo.tv.media.TrackPicker;

/**
 * 后五集预缓存：当前集稳定播放后在后台按顺序下载+解密后面的几集。
 *
 * 用和播放同一条取轨逻辑（PhoneTracks），缓存键就是清晰度，所以预热过的集
 * 切过去直接命中；切集/退出时取消，不会和前台抢带宽抢太久。
 */
final class EpisodePrefetcher {

    private static final int AHEAD = 5;
    /** 每集取流之间隔一下，别一股脑把取流接口打满（限流时会回 200 空包）。 */
    private static final long GAP_MS = 300;

    private final cn.hongguo.tv.api.Api api;
    private final cn.hongguo.tv.cache.MediaCache cache;
    private final EpisodePreparer preparer;

    private Thread worker;
    private int cap = PhoneTracks.DEFAULT_CAP;
    /** 每次 start/cancel 递增；旧线程用自己记下的 run 对比，过期的直接退出。 */
    private volatile int generation;
    private volatile PreparationCancellation cancellation;

    EpisodePrefetcher(cn.hongguo.tv.api.Api api, MediaCache cache, EpisodePreparer preparer) {
        this.api = api;
        this.cache = cache;
        this.preparer = preparer;
    }

    /** 取消正在进行的预缓存（切集、退出、暂停都调用）。 */
    void cancel() {
        generation++;
        cn.hongguo.tv.util.DiagLog.log("prefetch-cancel", "gen=" + generation);
        PreparationCancellation current = cancellation;
        cancellation = null;
        if (current != null) current.cancel();
        Thread running = worker;
        worker = null;
        if (running != null) running.interrupt();
    }

    /** vids 是当前集之后的集（按顺序），最多取前 AHEAD 个。 */
    void start(final List<String> vids, int qualityCap) {
        cancel();
        cap = qualityCap > 0 ? qualityCap : PhoneTracks.DEFAULT_CAP;
        if (vids == null || vids.isEmpty()) return;
        final int run = generation;
        cn.hongguo.tv.util.DiagLog.log("prefetch-start", "gen=" + run + " count=" + vids.size());
        Thread thread = new Thread(() -> {
            int started = 0;
            for (String vid : vids) {
                if (run != generation || Thread.currentThread().isInterrupted()) return;
                if (vid == null || vid.isEmpty()) continue;
                if (started >= AHEAD) return;
                started++;
                try {
                    cn.hongguo.tv.util.DiagLog.log("prefetch-pick", "vid=" + vid);
                    TrackPicker.Track track = PhoneTracks.pick(api, vid, cap);
                    // 前台播放同一集时直接复用这条轨道，滑过去不用再请求一次取流。
                    PhoneTracks.remember(vid, track, cap);
                    if (run != generation || Thread.currentThread().isInterrupted()) return;
                    if (cache.has(vid, track.definition)) continue;
                    PreparationCancellation token = new PreparationCancellation();
                    if (run != generation) { token.cancel(); return; }
                    cancellation = token;
                    try {
                        cn.hongguo.tv.util.DiagLog.log("prefetch-prepare", "vid=" + vid + " def=" + track.definition);
                    preparer.prepare(vid, track, token, new EpisodePreparer.Listener() {
                            @Override public void onProgress(String stage, int pct) { }
                            @Override public void onDone(java.io.File plain) { }
                            @Override public void onError(String message) { }
                        }, () -> PhoneTracks.pick(api, vid, cap));
                    } finally {
                        if (cancellation == token) cancellation = null;
                    }
                } catch (Exception ignored) {
                    // 某一集取不到就跳过，让前台播放继续。
                }
                if (run == generation) {
                    try { Thread.sleep(GAP_MS); } catch (InterruptedException stop) { return; }
                }
            }
        }, "phone-prefetch");
        worker = thread;
        thread.start();
    }
}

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

    private final cn.hongguo.tv.api.Api api;
    private final MediaCache cache;
    private final EpisodePreparer preparer;

    private Thread worker;
    private int cap = PhoneTracks.DEFAULT_CAP;
    private volatile boolean cancelled;
    private PreparationCancellation cancellation;

    EpisodePrefetcher(cn.hongguo.tv.api.Api api, MediaCache cache, EpisodePreparer preparer) {
        this.api = api;
        this.cache = cache;
        this.preparer = preparer;
    }

    /** 取消正在进行的预缓存（切集、退出、暂停都调用）。 */
    void cancel() {
        cancelled = true;
        PreparationCancellation current = cancellation;
        if (current != null) current.cancel();
        if (worker != null) worker.interrupt();
        worker = null;
    }

    /** vids 是当前集之后的集（按顺序），最多取前 AHEAD 个。 */
    void start(final List<String> vids, int qualityCap) {
        cancel();
        cap = qualityCap > 0 ? qualityCap : PhoneTracks.DEFAULT_CAP;
        if (vids == null || vids.isEmpty()) return;
        cancelled = false;
        worker = new Thread(() -> {
            int started = 0;
            for (String vid : vids) {
                if (cancelled || started >= AHEAD) return;
                started++;
                if (vid == null || vid.isEmpty()) continue;
                try {
                    TrackPicker.Track track = PhoneTracks.pick(api, vid, cap);
                    if (cache.has(vid, track.definition)) continue;
                    if (cancelled) return;
                    PreparationCancellation token = new PreparationCancellation();
                    cancellation = token;
                    preparer.prepare(vid, track, token, new EpisodePreparer.Listener() {
                        @Override public void onProgress(String stage, int pct) { }
                        @Override public void onDone(java.io.File plain) { }
                        @Override public void onError(String message) { }
                    }, () -> PhoneTracks.pick(api, vid, cap));
                } catch (Exception ignored) {
                    // 某一集取不到就跳过，让前台播放继续。
                } finally {
                    cancellation = null;
                }
            }
        }, "phone-prefetch");
        worker.start();
    }
}

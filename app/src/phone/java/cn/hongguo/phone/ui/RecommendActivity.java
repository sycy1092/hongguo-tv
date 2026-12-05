package cn.hongguo.phone.ui;

import android.app.Activity;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.cache.PlayProgress;
import cn.hongguo.tv.media.EpisodePreparer;
import cn.hongguo.tv.media.PreparationCancellation;
import cn.hongguo.tv.media.TrackPicker;

/**
 * 推荐流：推荐接口的剧集一条一条往下刷，自动播放，上滑下一部、下滑上一部。
 *
 * 播放链路和播放页一致（取流 → 缓存 → 解密 → MediaPlayer），只显示当前一条；
 * 每部剧从上次看到的那一集继续。进到一条后预缓存后面 5 条的首集。
 */
public final class RecommendActivity extends Activity implements SurfaceHolder.Callback {

    private static final String TAG = "HgRecommend";
    private static final int AHEAD_PREFETCH = 5;

    private final List<Api.Series> items = new ArrayList<>();
    private final Map<String, List<Integer>> episodeNums = new LinkedHashMap<>();
    private final Map<String, List<String>> episodeVids = new LinkedHashMap<>();

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Api api;
    private MediaCache cache;
    private EpisodePreparer preparer;
    private EpisodePrefetcher prefetcher;
    private int qualityCap;

    private FrameLayout box;
    private SurfaceView surface;
    private SurfaceHolder holder;
    private boolean surfaceReady;
    private File pendingFile;
    private MediaPlayer player;
    private TextView titleView, statusView, hintView;
    private int position = -1;
    private String session = "";
    private int offset;
    private boolean hasMore = true;
    private boolean loading;
    private long generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        api = new Api(this);
        cache = new MediaCache(this);
        preparer = new EpisodePreparer(cache);
        prefetcher = new EpisodePrefetcher(api, cache, preparer);
        qualityCap = getSharedPreferences("hg_phone_prefs", MODE_PRIVATE)
                .getInt("quality", PhoneTracks.DEFAULT_CAP);
        buildUi();
        loadPage();
    }

    private void buildUi() {
        box = new FrameLayout(this);
        box.setBackgroundColor(Color.BLACK);

        surface = new SurfaceView(this);
        holder = surface.getHolder();
        holder.addCallback(this);
        box.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        statusView = PhoneUi.text(this, "正在加载推荐…", 14, 0xFFFFFFFF);
        statusView.setGravity(Gravity.CENTER);
        box.addView(statusView, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout top = PhoneUi.row(this);
        top.setBackgroundColor(0x4D000000);
        top.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 10),
                PhoneUi.dp(this, 12), PhoneUi.dp(this, 6));
        android.widget.EditText search = PhoneSearchBar.field(this, "搜剧名");
        top.addView(search, new LinearLayout.LayoutParams(-1, -2));
        box.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // 剧名压在画面上（底部渐变区域），不占头部空间。
        titleView = PhoneUi.title(this, "", 20);
        titleView.setTextColor(0xFFFFFFFF);
        titleView.setShadowLayer(6f, 0f, 2f, 0xCC000000);
        titleView.setPadding(PhoneUi.dp(this, 16), 0, PhoneUi.dp(this, 16), 0);
        FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        titleLp.bottomMargin = PhoneUi.dp(this, 78);
        box.addView(titleView, titleLp);

        hintView = PhoneUi.text(this, "上滑下一部 · 下滑上一部 · 点画面进播放页", 11, 0xCCFFFFFF);
        hintView.setGravity(Gravity.CENTER);
        hintView.setBackgroundColor(0x55000000);
        hintView.setPadding(0, PhoneUi.dp(this, 8), 0, PhoneUi.dp(this, 8));
        box.addView(hintView, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        box.setOnTouchListener(new View.OnTouchListener() {
            float downY, downX;
            long downAt;

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = event.getY();
                        downX = event.getX();
                        downAt = System.currentTimeMillis();
                        return true;
                    case MotionEvent.ACTION_UP:
                        float dy = event.getY() - downY;
                        float dx = event.getX() - downX;
                        if (Math.abs(dy) > PhoneUi.dp(RecommendActivity.this, 60)
                                && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                            if (dy < 0) next();
                            else previous();
                        } else if (System.currentTimeMillis() - downAt < 300) {
                            preview();
                        }
                        return true;
                }
                return false;
            }
        });

        LinearLayout root = PhoneUi.column(this);
        root.setBackgroundColor(Color.BLACK);
        root.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(PhoneNav.bar(this, PhoneNav.RECOMMEND), new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
    }

    /** 按视频宽高比在容器里留黑边居中（适应），横竖版都不拉伸。 */
    private void applyAspect(int width, int height) {
        if (width <= 0 || height <= 0 || surface == null || box == null) return;
        int boxWidth = box.getWidth();
        int boxHeight = box.getHeight();
        if (boxWidth <= 0 || boxHeight <= 0) {
            android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
            boxWidth = metrics.widthPixels;
            boxHeight = metrics.heightPixels;
        }
        float scale = Math.min((float) boxWidth / width, (float) boxHeight / height);
        int scaledWidth = Math.round(width * scale);
        int scaledHeight = Math.round(height * scale);
        surface.setLayoutParams(new FrameLayout.LayoutParams(scaledWidth, scaledHeight, Gravity.CENTER));
    }

    private void loadPage() {
        if (loading || !hasMore) return;
        loading = true;
        final String useSession = session;
        final int useOffset = offset;
        new Thread(() -> {
            try {
                Api.FeedPage page = api.feed(useSession, useOffset);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    loading = false;
                    session = page.session == null ? "" : page.session;
                    offset = page.offset;
                    hasMore = page.hasMore;
                    items.addAll(page.items);
                    if (position < 0) {
                        if (items.isEmpty()) {
                            statusView.setText("推荐暂时没有内容");
                            return;
                        }
                        play(0);
                    }
                });
            } catch (Exception error) {
                Log.w(TAG, "推荐流加载失败", error);
                ui.post(() -> {
                    loading = false;
                    if (items.isEmpty()) statusView.setText(message(error, "推荐加载失败，稍后再试"));
                });
            }
        }, "recommend-feed").start();
    }

    private void next() {
        if (position + 1 < items.size()) {
            play(position + 1);
            return;
        }
        loadPage();
        statusView.setVisibility(View.VISIBLE);
        statusView.setText("正在加载更多推荐…");
    }

    private void previous() {
        if (position > 0) play(position - 1);
    }

    private void preview() {
        Api.Series series = currentSeries();
        if (series != null) PhonePlay.open(this, api, series, message -> { });
    }

    private Api.Series currentSeries() {
        return position >= 0 && position < items.size() ? items.get(position) : null;
    }

    private void play(int index) {
        if (index < 0 || index >= items.size()) return;
        final long request = ++generation;
        position = index;
        final Api.Series series = items.get(index);
        titleView.setText(series.title);
        titleView.setVisibility(series.title == null || series.title.isEmpty() ? View.GONE : View.VISIBLE);
        statusView.setVisibility(View.VISIBLE);
        statusView.setText("正在准备…");
        releasePlayer();
        if (prefetcher != null) prefetcher.cancel();
        new Thread(() -> {
            try {
                loadEpisodes(series);
                List<String> vids = episodeVids.get(series.seriesId);
                if (vids == null || vids.isEmpty()) {
                    ui.post(() -> {
                        if (request != generation) return;
                        statusView.setText("这部暂时没有可播的集");
                    });
                    return;
                }
                int wanted = new PlayProgress(this).episode(series.seriesId);
                int target = Math.max(0, Math.min(wanted <= 0 ? 0 : wanted - 1, vids.size() - 1));
                String vid = vids.get(target);
                TrackPicker.Track track = PhoneTracks.pick(api, vid, qualityCap);
                if (request != generation) return;
                PreparationCancellation cancellation = new PreparationCancellation();
                preparer.prepare(vid, track, cancellation, new EpisodePreparer.Listener() {
                    @Override public void onProgress(String stage, int pct) {
                        ui.post(() -> {
                            if (request != generation) return;
                            statusView.setText(stage + (pct > 0 && pct < 100 ? " " + pct + "%" : ""));
                        });
                    }
                    @Override public void onDone(File plain) {
                        ui.post(() -> {
                            if (request != generation) return;
                            statusView.setVisibility(View.GONE);
                            pendingFile = plain;
                            if (surfaceReady) attachPlayer();
                        });
                    }
                    @Override public void onError(String message) {
                        ui.post(() -> {
                            if (request != generation) return;
                            statusView.setText(message);
                        });
                    }
                }, () -> PhoneTracks.pick(api, vid, qualityCap));
                prefetchNext(index);
            } catch (Exception error) {
                Log.w(TAG, "推荐播放失败", error);
                ui.post(() -> {
                    if (request != generation) return;
                    statusView.setVisibility(View.VISIBLE);
                    statusView.setText(message(error, "这部暂时播不了，上滑看下一部"));
                });
            }
        }, "recommend-play").start();
    }

    /** 预缓存后面 5 条推荐的首集。 */
    private void prefetchNext(int index) {
        List<String> vids = new ArrayList<>();
        for (int i = index + 1; i <= index + AHEAD_PREFETCH && i < items.size(); i++) {
            Api.Series series = items.get(i);
            try {
                loadEpisodes(series);
            } catch (Exception ignored) {
                continue;
            }
            List<String> list = episodeVids.get(series.seriesId);
            if (list != null && !list.isEmpty()) {
                int wanted = new PlayProgress(this).episode(series.seriesId);
                int target = Math.max(0, Math.min(wanted <= 0 ? 0 : wanted - 1, list.size() - 1));
                vids.add(list.get(target));
            }
        }
        if (!vids.isEmpty()) prefetcher.start(vids, qualityCap);
    }

    private void loadEpisodes(Api.Series series) throws Exception {
        if (episodeVids.containsKey(series.seriesId)) return;
        JSONArray raw = Api.parseEpisodes(api.episodes(series.seriesId), series.seriesId);
        List<String> vids = new ArrayList<>();
        List<Integer> nums = new ArrayList<>();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject item = raw.optJSONObject(i);
            if (item == null) continue;
            String vid = item.optString("vid", "");
            if (vid.isEmpty()) continue;
            vids.add(vid);
            nums.add(item.optInt("num", i + 1));
        }
        episodeVids.put(series.seriesId, vids);
        episodeNums.put(series.seriesId, nums);
    }

    private void attachPlayer() {
        File file = pendingFile;
        if (file == null || holder == null) return;
        try {
            releasePlayer();
            MediaPlayer mp = new MediaPlayer();
            mp.setDisplay(holder);
            mp.setDataSource(file.getAbsolutePath());
            mp.setOnVideoSizeChangedListener((media, width, height) -> applyAspect(width, height));
            mp.setOnPreparedListener(media -> {
                statusView.setVisibility(View.GONE);
                applyAspect(media.getVideoWidth(), media.getVideoHeight());
                media.start();
            });
            // 一部播完就进这部剧的播放页接着看，不再自动刷下一条。
            mp.setOnCompletionListener(media -> ui.post(this::preview));
            mp.setOnErrorListener((media, what, extra) -> {
                statusView.setVisibility(View.VISIBLE);
                statusView.setText("这部播放失败，上滑看下一部");
                return true;
            });
            mp.prepareAsync();
            player = mp;
        } catch (Exception error) {
            Log.w(TAG, "播放失败", error);
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("这部播放失败，上滑看下一部");
        }
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.reset();
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (pendingFile != null) attachPlayer();
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        releasePlayer();
    }

    @Override protected void onPause() {
        super.onPause();
        if (player != null && player.isPlaying()) player.pause();
        if (prefetcher != null) prefetcher.cancel();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        generation++;
        if (prefetcher != null) prefetcher.cancel();
        releasePlayer();
        api = null;
    }

    private static String message(Exception error, String fallback) {
        String text = error == null ? null : error.getMessage();
        return text == null || text.isEmpty() ? fallback : text;
    }
}

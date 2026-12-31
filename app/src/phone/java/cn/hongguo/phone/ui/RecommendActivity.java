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
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.LibraryRepository;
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
    /** 预缓存窗口：始终铺满当前位置之后的这么多条推荐。 */
    private static final int PREFETCH_WINDOW = 3;
    /** 推荐流数据至少提前备好后面几条，不够就继续拉下一页。 */
    private static final int PREFETCH_ITEMS = 4;

    private final List<Api.Series> items = new ArrayList<>();
    private final Map<String, List<Integer>> episodeNums = new ConcurrentHashMap<>();
    private final Map<String, List<String>> episodeVids = new ConcurrentHashMap<>();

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
    /** 流式播放时 MediaPlayer 的 MediaDataSource（API 23+；其它情况为 null）。 */
    private Object pendingSource;
    private volatile PreparationCancellation preparation;
    private MediaPlayer player;
    /** 下一部正在准备/已准备好的播放器（在它 prepared 之前，当前画面继续保留旧的一帧）。 */
    private MediaPlayer preparingPlayer;
    /** 流式播放时 MediaPlayer 的 MediaDataSource（API 23+；其它情况为 null）。 */
    private Object currentSource;
    private Object preparingSource;
    private boolean switching;
    private TextView titleView, statusView, speedBtn;
    private LinearLayout chipsRow;
    private TextView descView, expandView, watchBtn;
    private boolean descExpanded;
    /** 当前条目的播放器是否已经 prepared（用于延迟显示加载提示，快速切换不闪字）。 */
    private boolean playbackReady;
    private static final float[] SPEEDS = {0.75f, 1f, 1.25f, 1.5f, 2f, 3f};
    private float speed = 1f;
    private int position = -1;
    /** 推荐流里正在播的这一集的集号（0 = 还不知道）。 */
    private volatile int playingNum;
    /** 正在播的这一集在当前剧分集列表里的下标（预取下一集用，-1 = 还不知道）。 */
    private volatile int playingIndexInDrama = -1;
    /** 已经跳去播放页，回来时不要自动重播这条。 */
    private boolean handedOff;
    /** 用户单击暂停过；回到推荐页时保持暂停。 */
    private boolean pausedByTap;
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
        try {
            File diagDir = getExternalFilesDir(null);
            cn.hongguo.tv.util.DiagLog.init(diagDir != null ? diagDir : getFilesDir());
        } catch (Exception ignored) {
        }
        // 每次启动 App 在后台把视频缓存压到 700MB 以内（整个 App 缓存留出余量控制在 1GB 内）。
        PhoneCacheJanitor.maybeTrimAsync(this);
        speed = getSharedPreferences("hg_phone_prefs", MODE_PRIVATE).getFloat("speed", 1f);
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
        top.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        speedBtn = PhoneUi.text(this, formatSpeed(speed), 12, PhoneUi.ACCENT);
        speedBtn.setGravity(Gravity.CENTER);
        speedBtn.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 6),
                PhoneUi.dp(this, 12), PhoneUi.dp(this, 6));
        speedBtn.setBackground(PhoneUi.rounded(PhoneUi.CARD, 18, 0x22FFFFFF, this));
        speedBtn.setOnClickListener(v -> cycleSpeed());
        LinearLayout.LayoutParams speedLp = new LinearLayout.LayoutParams(-2, -2);
        speedLp.leftMargin = PhoneUi.dp(this, 8);
        top.addView(speedBtn, speedLp);
        box.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // 底部不再放手势提示条，画面保持干净。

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
                            // 单击只暂停/继续，不再跳播放页（上下滑时误触太频繁）。
                            togglePlayPause();
                        }
                        return true;
                }
                return false;
            }
        });

        // 画面下方的信息区（对齐官方推荐页）：标题 ›、分类标签、第N集|简介、观看完整漫剧按钮。
        LinearLayout panel = PhoneUi.column(this);
        panel.setBackgroundColor(Color.BLACK);
        panel.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 10),
                PhoneUi.dp(this, 16), PhoneUi.dp(this, 10));

        titleView = PhoneUi.title(this, "", 19);
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setTextColor(0xFFFFFFFF);
        titleView.setOnClickListener(v -> openInfo());
        panel.addView(titleView, new LinearLayout.LayoutParams(-1, -2));

        chipsRow = PhoneUi.row(this);
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(-1, -2);
        chipsLp.topMargin = PhoneUi.dp(this, 8);
        panel.addView(chipsRow, chipsLp);

        LinearLayout descRow = PhoneUi.row(this);
        descRow.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
        descLp.topMargin = PhoneUi.dp(this, 8);
        descView = PhoneUi.text(this, "", 13, 0xFFB8BCC4);
        descView.setMaxLines(2);
        descView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        descView.setLineSpacing(0f, 1.15f);
        descRow.addView(descView, new LinearLayout.LayoutParams(0, -2, 1));
        expandView = PhoneUi.text(this, "展开", 13, 0xFFEAC58B);
        expandView.setPadding(PhoneUi.dp(this, 8), 0, 0, 0);
        expandView.setOnClickListener(v -> toggleDesc());
        descRow.addView(expandView, new LinearLayout.LayoutParams(-2, -2));
        panel.addView(descRow, descLp);

        watchBtn = PhoneUi.text(this, "▶ 观看完整漫剧", 15, 0xFFFFFFFF);
        watchBtn.setGravity(Gravity.CENTER);
        watchBtn.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 12),
                PhoneUi.dp(this, 12), PhoneUi.dp(this, 12));
        watchBtn.setBackground(PhoneUi.rounded(0xFF1D2026, 12, 0x33FFFFFF, this));
        watchBtn.setOnClickListener(v -> watchFull());
        LinearLayout.LayoutParams watchLp = new LinearLayout.LayoutParams(-1, -2);
        watchLp.topMargin = PhoneUi.dp(this, 12);
        panel.addView(watchBtn, watchLp);

        LinearLayout root = PhoneUi.column(this);
        root.setBackgroundColor(Color.BLACK);
        root.addView(box, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(panel, new LinearLayout.LayoutParams(-1, -2));
        root.addView(PhoneNav.bar(this, PhoneNav.RECOMMEND), new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
    }

    /** 单击画面：暂停/继续，不离开推荐流。 */
    private void togglePlayPause() {
        MediaPlayer mp = player;
        if (mp == null || switching) return;
        try {
            if (mp.isPlaying()) {
                mp.pause();
                pausedByTap = true;
            } else if (playbackReady) {
                mp.start();
                pausedByTap = false;
            }
        } catch (Exception ignored) {
        }
    }

    private void toggleDesc() {
        descExpanded = !descExpanded;
        descView.setMaxLines(descExpanded ? 8 : 2);
        descView.setEllipsize(descExpanded ? null : android.text.TextUtils.TruncateAt.END);
        expandView.setText(descExpanded ? "收起" : "展开");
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
        if (loading) return;
        loading = true;
        final String useSession = session;
        final int useOffset = offset;
        new Thread(() -> {
            try {
                // 上游一页固定 6 条，这里像桌面端那样连翻几页凑够一批，
                // 只要游标还在前进就继续，不能只看 has_more。
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (Api.Series item : items) seen.add(item.seriesId);
                List<Api.Series> fetched = new ArrayList<>();
                String currentSession = useSession;
                int currentOffset = useOffset;
                boolean advanced = false;
                for (int page = 0; page < 4; page++) {
                    Api.FeedPage result = api.feed(currentSession, currentOffset);
                    if (result.items.isEmpty()) break;
                    for (Api.Series item : result.items) {
                        if (item.seriesId == null || item.seriesId.isEmpty()) continue;
                        if (seen.add(item.seriesId)) fetched.add(item);
                    }
                    boolean moved = result.offset > currentOffset;
                    currentSession = result.session == null ? currentSession : result.session;
                    currentOffset = result.offset;
                    advanced = advanced || moved;
                    if (!moved || fetched.size() >= 8) break;
                }
                final String nextSession = currentSession;
                final int nextOffset = currentOffset;
                final boolean more = advanced;
                final List<Api.Series> batch = fetched;
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    loading = false;
                    session = nextSession;
                    offset = nextOffset;
                    hasMore = more;
                    if (cn.hongguo.tv.BuildConfig.DEBUG) {
                        try (java.io.FileWriter writer = new java.io.FileWriter(
                                new java.io.File(getExternalFilesDir(null), "feed-prefetch.log"), true)) {
                            writer.write(System.currentTimeMillis() + " page got=" + batch.size()
                                    + " hasMore=" + more + " offset=" + nextOffset
                                    + " total=" + (items.size() + batch.size()) + "\n");
                        } catch (Exception ignored) {
                        }
                    }
                    items.addAll(batch);
                    if (position < 0) {
                        if (items.isEmpty()) {
                            statusView.setText("推荐暂时没有内容");
                            return;
                        }
                        play(0);
                        // 推荐流起来后顺手把排行榜默认榜（系列剧·推荐）预热到内存，打开排行页不用等。
                        ui.postDelayed(this::warmRankings, 1500);
                    }
                    // 数据也预取：后面不够 PREFETCH_ITEMS 条就继续拉下一页。
                    if (hasMore && items.size() < position + 1 + PREFETCH_ITEMS) loadPage();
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
            if (items.size() < position + 1 + PREFETCH_ITEMS) loadPage();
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

    /** 倍速：和播放页共用同一个偏好，改完下一部也生效。 */
    private void cycleSpeed() {
        int next = 0;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - speed) < 0.01f) {
                next = (i + 1) % SPEEDS.length;
                break;
            }
        }
        speed = SPEEDS[next];
        getSharedPreferences("hg_phone_prefs", MODE_PRIVATE).edit().putFloat("speed", speed).apply();
        if (speedBtn != null) speedBtn.setText(formatSpeed(speed));
        if (player != null) applySpeed(player);
    }

    private void applySpeed(MediaPlayer media) {
        if (media == null) return;
        // setPlaybackParams / PlaybackParams 是 Android 6（API 23）才有的。
        if (android.os.Build.VERSION.SDK_INT < 23) return;
        try {
            media.setPlaybackParams(new android.media.PlaybackParams().setSpeed(speed));
        } catch (Exception ignored) {
        }
    }

    private static String formatSpeed(float value) {
        if (Math.abs(value - Math.round(value)) < 0.01f) return ((int) value) + "×";
        return String.valueOf(value).replace(".0", "") + "×";
    }

    /** 标题与分类标签（切到一条就刷新）。 */
    private void bindSeries(Api.Series series) {
        titleView.setText(series.title == null || series.title.isEmpty() ? "" : series.title + " ›");
        titleView.setVisibility(series.title == null || series.title.isEmpty() ? View.GONE : View.VISIBLE);
        chipsRow.removeAllViews();
        String category = series.category == null ? "" : series.category.trim();
        String[] tags = category.isEmpty() ? new String[0] : category.split("\\s*[·/|,，]\\s*");
        for (String tag : tags) {
            if (tag == null || tag.isEmpty()) continue;
            TextView chip = PhoneUi.text(this, tag, 12, 0xFFE5E7EB);
            chip.setPadding(PhoneUi.dp(this, 10), PhoneUi.dp(this, 4),
                    PhoneUi.dp(this, 10), PhoneUi.dp(this, 4));
            chip.setBackground(PhoneUi.rounded(0x1FFFFFFF, 14, 0x33FFFFFF, this));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = PhoneUi.dp(this, 8);
            chipsRow.addView(chip, lp);
        }
        chipsRow.setVisibility(tags.length > 0 ? View.VISIBLE : View.GONE);
        descExpanded = false;
        descView.setMaxLines(2);
        descView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        expandView.setText("展开");
        descView.setText("");
        descView.setVisibility(View.GONE);
        expandView.setVisibility(View.GONE);
        int count = series.episodeCount;
        watchBtn.setText(count > 0 ? "▶ 观看完整漫剧 · 全" + count + "集" : "▶ 观看完整漫剧");
    }

    /** 集数已知后补上「第N集 | 简介」和总集数。 */
    private void bindEpisode(Api.Series series, int num, int total) {
        int count = series.episodeCount > 0 ? series.episodeCount : total;
        if (count > 0) watchBtn.setText("▶ 观看完整漫剧 · 全" + count + "集");
        String intro = series.intro == null ? "" : series.intro.trim();
        String line = num > 0 ? "第" + num + "集" : "";
        if (!intro.isEmpty()) line = line.isEmpty() ? intro : line + " | " + intro;
        descView.setText(line);
        boolean longText = intro.length() > 38;
        descView.setVisibility(line.isEmpty() ? View.GONE : View.VISIBLE);
        expandView.setVisibility(longText ? View.VISIBLE : View.GONE);
    }

    /** 底部「观看完整漫剧」：进播放页，从本机上次看到的那一集继续。 */
    private void watchFull() {
        Api.Series series = currentSeries();
        if (series != null) openPlayer(series, 0, false);
    }

    /** 推荐视频播完：进这部剧的播放页，直接接着播下一集。 */
    private void openNextEpisode() {
        Api.Series series = currentSeries();
        if (series == null || api == null) return;
        int num = playingNum;
        int next = num > 0 ? num + 1 : 0;
        List<Integer> nums = episodeNums.get(series.seriesId);
        if (nums != null && num > 0) {
            int at = nums.indexOf(num);
            if (at >= 0) next = at + 1 < nums.size() ? nums.get(at + 1) : nums.get(at);
        }
        // 播完交接给播放页；返回推荐页时不要重播这条已经播完的视频。
        handedOff = true;
        openPlayer(series, next, false);
    }

    /** 点剧名：进播放页并直接弹出这部剧的简介。 */
    private void openInfo() {
        Api.Series series = currentSeries();
        if (series != null) openPlayer(series, 0, true);
    }

    private void openPlayer(final Api.Series series, int startNum, boolean showInfo) {
        if (api == null) return;
        PhonePlay.Fail fail = message -> {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText(message);
        };
        if (startNum > 0) {
            PhonePlay.openAt(this, api, series, startNum, showInfo, fail);
        } else {
            PhonePlay.open(this, api, series, fail, showInfo);
        }
    }

    private Api.Series currentSeries() {
        return position >= 0 && position < items.size() ? items.get(position) : null;
    }

    private void play(int index) {
        if (index < 0 || index >= items.size()) return;
        PhoneCacheJanitor.maybeTrimAsync(this);
        final long request = ++generation;
        position = index;
        final Api.Series series = items.get(index);
        playingNum = 0;
        playingIndexInDrama = -1;
        handedOff = false;
        pausedByTap = false;
        descExpanded = false;
        playbackReady = false;
        bindSeries(series);
        // 保留旧画面的最后一帧，等下一部 prepared 再交接；先把旧播放器暂停，别让它继续播。
        final boolean hadFrame = player != null;
        if (player != null) {
            try {
                if (player.isPlaying()) player.pause();
            } catch (Exception ignored) {
            }
        }
        switching = true;
        clearPendingCandidate();
        // 有旧画面时不急着显示加载文字；快速切换通常在几十毫秒内完成，超过阈值才提示。
        statusView.setVisibility(View.GONE);
        ui.postDelayed(() -> {
            if (request != generation || playbackReady) return;
            if (statusView.getVisibility() == View.VISIBLE) return;
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("正在准备…");
        }, hadFrame ? 800 : 350);
        if (preparation != null) preparation.cancel();
        preparation = null;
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
                playingIndexInDrama = target;
                List<Integer> nums = episodeNums.get(series.seriesId);
                int targetNum = nums != null && target < nums.size() ? nums.get(target)
                        : (wanted > 0 ? wanted : target + 1);
                playingNum = targetNum;
                final int shownNum = targetNum;
                final int total = vids.size();
                ui.post(() -> {
                    if (request != generation) return;
                    bindEpisode(series, shownNum, total);
                });
                TrackPicker.Track track = PhoneTracks.pick(api, vid, qualityCap);
                if (request != generation) return;
                PreparationCancellation cancellation = new PreparationCancellation();
                if (request != generation) {
                    cancellation.cancel();
                    return;
                }
                preparation = cancellation;
                final boolean[] streamingStarted = {false};
                preparer.prepareStreaming(vid, track, cancellation,
                        new cn.hongguo.tv.media.StreamingEpisode.Listener() {
                    @Override public void onProgress(String stage, int pct) {
                        ui.post(() -> {
                            if (request != generation) return;
                            if ("已缓存".equals(stage) || "就绪".equals(stage)) return;
                            // 只有加载提示已经亮出来（真等久了）才更新百分比，避免快速滑动闪字。
                            if (statusView.getVisibility() == View.VISIBLE) {
                                statusView.setText(stage + (pct > 0 && pct < 100 ? " " + pct + "%" : ""));
                            }
                        });
                    }
                    @Override public void onReady(Object source) {
                        streamingStarted[0] = true;
                        cn.hongguo.tv.util.DiagLog.log("stream-ready", "vid=" + vid
                                + " def=" + track.definition);
                        ui.post(() -> {
                            if (request != generation) return;
                            startStreamPlayer(source);
                        });
                    }
                    @Override public void onDone(File plain) {
                        cn.hongguo.tv.util.DiagLog.log("prepare-done", "vid=" + vid
                                + " bytes=" + (plain == null ? -1 : plain.length())
                                + " streaming=" + streamingStarted[0]);
                        ui.post(() -> {
                            if (request != generation) return;
                            if (streamingStarted[0]) return; // 已经在播了，这里只是整集缓存写完
                            statusView.setVisibility(View.GONE);
                            startPlayer(plain);
                        });
                    }
                    @Override public void onError(String message) {
                        cn.hongguo.tv.util.DiagLog.log("prepare-error", "vid=" + vid + " msg=" + message);
                        ui.post(() -> {
                            if (request != generation) return;
                            statusView.setText(message);
                        });
                    }
                }, () -> PhoneTracks.pick(api, vid, qualityCap));
            } catch (Exception error) {
                Log.w(TAG, "推荐播放失败", error);
                // 解不了的（编码/分辨率超出这台手机）：提示一下自动跳下一条，别停在这里。
                final boolean undecodable = error instanceof PhoneTracks.Unavailable;
                ui.post(() -> {
                    if (request != generation) return;
                    statusView.setVisibility(View.VISIBLE);
                    if (undecodable) {
                        statusView.setText("这集手机解不了，已跳到下一条");
                        ui.postDelayed(() -> {
                            if (request != generation) return;
                            if (position + 1 < items.size()) next();
                            else statusView.setText("这部暂时播不了，上滑看下一部");
                        }, 700);
                    } else {
                        statusView.setText(message(error, "这部暂时播不了，上滑看下一部"));
                    }
                });
            }
        }, "recommend-play").start();
    }

    /** 预取规划会拉分集列表（网络），统一放后台线程，别占 UI 线程。 */
    private void prefetchAheadAsync(final int index) {
        new Thread(() -> prefetchAhead(index), "recommend-prefetch-plan").start();
    }

    /**
     * 预缓存：以当前位置为准，往后铺满 PREFETCH_WINDOW 条推荐的首集；
     * 另外把当前这部剧的下一集也预取好，推荐视频播完自动进播放页时直接命中缓存。
     */
    private void prefetchAhead(int index) {
        // 后面几部的分集列表并行拉，之前串行 3 次要 1 秒多，预取还没开始用户就滑到了。
        List<Api.Series> ahead = new ArrayList<>();
        for (int i = index + 1; i <= index + PREFETCH_WINDOW && i < items.size(); i++) {
            ahead.add(items.get(i));
        }
        if (!ahead.isEmpty()) {
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(ahead.size());
            for (final Api.Series series : ahead) {
                new Thread(() -> {
                    try {
                        loadEpisodes(series);
                    } catch (Exception ignored) {
                    } finally {
                        latch.countDown();
                    }
                }, "recommend-meta").start();
            }
            try {
                latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        List<String> vids = new ArrayList<>();
        for (Api.Series series : ahead) {
            List<String> list = episodeVids.get(series.seriesId);
            if (list != null && !list.isEmpty()) {
                int wanted = new PlayProgress(this).episode(series.seriesId);
                int target = Math.max(0, Math.min(wanted <= 0 ? 0 : wanted - 1, list.size() - 1));
                String nextVid = list.get(target);
                if (!vids.contains(nextVid)) vids.add(nextVid);
            }
        }
        // 当前剧的下一集（播完自动进播放页要用的那条）。
        if (index >= 0 && index < items.size()) {
            int at = playingIndexInDrama;
            List<String> currentVids = episodeVids.get(items.get(index).seriesId);
            if (at >= 0 && currentVids != null && at + 1 < currentVids.size()) {
                String nextVid = currentVids.get(at + 1);
                if (!vids.contains(nextVid)) vids.add(nextVid);
            }
        }
        if (cn.hongguo.tv.BuildConfig.DEBUG) {
            try (java.io.FileWriter writer = new java.io.FileWriter(
                    new java.io.File(getExternalFilesDir(null), "feed-prefetch.log"), true)) {
                writer.write(System.currentTimeMillis() + " pos=" + index + " items=" + items.size()
                        + " prefetch=" + vids.size() + "\\n");
            } catch (Exception ignored) {
            }
        }
        if (!vids.isEmpty()) prefetcher.start(vids, qualityCap);
    }

    /** 推荐页加载完后，后台预热排行榜默认榜（系列剧 · 推荐）。 */
    private void warmRankings() {
        Api useApi = api;
        if (useApi != null) RankingsCache.prefetch(useApi, "series", "recommend");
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

    private void releasePreparing() {
        if (preparingPlayer != null) {
            try {
                preparingPlayer.reset();
                preparingPlayer.release();
            } catch (Exception ignored) {
            }
            preparingPlayer = null;
        }
        if (preparingSource != null) {
            Object source = preparingSource;
            preparingSource = null;
            StreamSource.close(source);
        }
    }

    /** 丢弃还没接手画面的候选（切换前调用；当前正在显示的 player 不动）。 */
    private void clearPendingCandidate() {
        releasePreparing();
        if (pendingSource != null) {
            Object source = pendingSource;
            pendingSource = null;
            StreamSource.close(source);
        }
        pendingFile = null;
    }

    private void releaseActivePlayer() {
        if (player != null) {
            try {
                player.reset();
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
        if (currentSource != null) {
            Object source = currentSource;
            currentSource = null;
            StreamSource.close(source);
        }
        playbackReady = false;
    }

    private void releasePlayer() {
        releaseActivePlayer();
        releasePreparing();
        if (pendingSource != null) {
            Object source = pendingSource;
            pendingSource = null;
            StreamSource.close(source);
        }
        switching = false;
    }

    private void startPlayer(File plain) {
        clearPendingCandidate();
        pendingFile = plain;
        if (surfaceReady) attachPlayer();
        else statusView.setText("正在准备…");
    }

    private void startStreamPlayer(Object source) {
        clearPendingCandidate();
        pendingSource = source;
        if (surfaceReady) attachStreamPlayer();
        else statusView.setText("正在等待画面…");
    }

    private void attachPlayer() {
        attachPlayer(pendingFile, null);
    }

    private void attachStreamPlayer() {
        attachPlayer(null, pendingSource);
    }

    private void attachPlayer(File file, Object source) {
        if ((file == null && source == null) || holder == null) return;
        releasePreparing();
        try {
            final MediaPlayer mp = new MediaPlayer();
            // 先不 setDisplay：旧播放器暂停后保留最后一帧，等新播放器 prepared 再交接。
            if (source != null) StreamSource.setDataSource(mp, source);
            else mp.setDataSource(file.getAbsolutePath());
            final long playerGen = generation;
            mp.setOnVideoSizeChangedListener((media, width, height) -> {
                if (playerGen == generation) applyAspect(width, height);
            });
            mp.setOnPreparedListener(media -> {
                if (playerGen != generation || media != preparingPlayer) {
                    try { media.release(); } catch (Exception ignored) { }
                    return;
                }
                preparingPlayer = null;
                final Object newSource = preparingSource;
                preparingSource = null;
                if (!surfaceReady || holder == null) {
                    try { media.release(); } catch (Exception ignored) { }
                    if (newSource != null) StreamSource.close(newSource);
                    return;
                }
                try {
                    media.setDisplay(holder);
                } catch (Exception ignored) {
                }
                playbackReady = true;
                switching = false;
                cn.hongguo.tv.util.DiagLog.log("prepared", "num=" + playingNum
                        + " duration=" + media.getDuration());
                statusView.setVisibility(View.GONE);
                applyAspect(media.getVideoWidth(), media.getVideoHeight());
                applySpeed(media);
                media.start();
                // 新画面已经起来了，再释放旧播放器/旧数据源。
                final MediaPlayer old = player;
                final Object oldSource = currentSource;
                player = media;
                currentSource = newSource;
                pendingSource = null;
                if (old != null && old != media) {
                    try {
                        old.reset();
                        old.release();
                    } catch (Exception ignored) {
                    }
                }
                if (oldSource != null && oldSource != newSource) {
                    StreamSource.close(oldSource);
                }
                // 第一帧出来再预取下一部，避免和当前集的首次取流/缓冲抢带宽。
                prefetchAheadAsync(position);
            });
            // 一部播完就进这部剧的播放页，接着播下一集（不再刷下一条）。
            mp.setOnCompletionListener(media -> {
                if (playerGen != generation || media != player) return;
                ui.post(this::openNextEpisode);
            });
            mp.setOnErrorListener((media, what, extra) -> {
                if (playerGen != generation) return true;
                if (media == preparingPlayer) {
                    releasePreparing();
                } else if (media == player) {
                    releaseActivePlayer();
                }
                switching = false;
                statusView.setVisibility(View.VISIBLE);
                statusView.setText("这部播放失败，上滑看下一部");
                return true;
            });
            preparingPlayer = mp;
            preparingSource = source;
            mp.prepareAsync();
        } catch (Exception error) {
            Log.w(TAG, "播放失败", error);
            switching = false;
            releasePreparing();
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("这部播放失败，上滑看下一部");
        }
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (player != null) {
            try { player.setDisplay(holder); } catch (Exception ignored) { }
        } else {
            if (preparingPlayer == null) {
                if (pendingSource != null) attachStreamPlayer();
                else if (pendingFile != null) attachPlayer();
            }
        }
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

    @Override protected void onResume() {
        super.onResume();
        // 回到推荐页（含从播放页返回）时把待同步的观看记录补传一次。
        try {
            LibraryRepository.get(this).uploadPending();
        } catch (Exception ignored) {
        }
        // 从播放页/后台回来：不是主动暂停、也不是已经交接给播放页的话，接着播当前这条。
        if (player != null && playbackReady && !handedOff && !pausedByTap && !switching) {
            try {
                if (!player.isPlaying()) player.start();
            } catch (Exception ignored) {
            }
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        generation++;
        if (preparation != null) preparation.cancel();
        if (prefetcher != null) prefetcher.cancel();
        releasePlayer();
        api = null;
    }

    private static String message(Exception error, String fallback) {
        String text = error == null ? null : error.getMessage();
        return text == null || text.isEmpty() ? fallback : text;
    }
}
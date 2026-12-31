package cn.hongguo.phone.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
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
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.R;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.ui.ImageLoader;
import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.cache.SeasonRepository;

import cn.hongguo.tv.media.EpisodePreparer;
import cn.hongguo.tv.media.PreparationCancellation;
import cn.hongguo.tv.media.TrackPicker;

/**
 * 手机播放页：画面满屏居中，控制条浮在底部，选集走弹窗。
 *
 * 取流和 TV 版共用同一套：Api 取模型 → TrackPicker 挑可解码轨道 →
 * EpisodePreparer 整集下载解密进 MediaCache → MediaPlayer 播放明文 mp4。
 */
public class PlayerActivity extends Activity implements SurfaceHolder.Callback {

    static final String EXTRA_SERIES_ID = "seriesId";
    static final String EXTRA_TITLE = "title";
    static final String EXTRA_INTRO = "intro";
    static final String EXTRA_COUNT = "episodeCount";
    static final String EXTRA_HOT = "hot";
    static final String EXTRA_CATEGORY = "category";
    static final String EXTRA_EPISODES = "episodes";static final String EXTRA_COVER = "cover";
    static final String EXTRA_INDEX = "index";
    /** 想从第几集开始（按集号，不是下标）；有它时以它为准，避免列表过滤后下标错位。 */
    static final String EXTRA_NUM = "startNum";

    private static final String TAG = "HgPhonePlay";
    private static final int CAP = 1080;
    private static final float[] SPEEDS = {0.75f, 1f, 1.25f, 1.5f, 2f, 3f};
    private static final String PREFS = "hg_phone_prefs";
    private static final long CONTROLS_IDLE_MS = 4000;

    private static final class Episode {
        String vid;
        int num;
    }

    private final List<Episode> episodes = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Api api;
    private MediaCache cache;

    private EpisodePreparer preparer;

    private String seriesId, seriesTitle, seriesCover = "";
    private String seriesIntro = "", seriesHot = "", seriesCategory = "";
    private int seriesCount;
    private int index;

    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private boolean surfaceReady;
    private MediaPlayer player;
    private File pendingFile;
    /** 流式播放时 MediaPlayer 的 MediaDataSource（API 23+；其它情况为 null）。 */
    private Object pendingSource;
    /** 当前集的播放器是否已经 prepared；用来延迟显示「缓冲中」，快速切集不闪字。 */
    private boolean playbackReady;

    private PreparationCancellation preparation;
    private int loadGeneration;

    private FrameLayout videoBox;
    private LinearLayout topBar, bottomBar;
    private TextView statusView, timeView, titleView, favoriteBtn, badgeView;
    private BrightnessBar brightnessBar;
    /** prepareAsync 卡在「缓冲中」时的重试计数。 */
    private int prepareRetries;
    private ImageView playPause, fullscreenBtn;
    private SeekBar seekBar;
    private boolean dragging;
    /** 最近一次视频的真实宽高，横竖屏切换后按它重新摆画面。 */
    private int videoWidth, videoHeight;
    private boolean fullscreen;
    /** 本集是不是自动连播过来的（用来决定"没有清晰度"时跳过还是报错）。 */
    private boolean automaticAdvance;
    /** 自动连播进来的这一集从头播，不沿用上一集的续播点。 */
    private boolean startFresh;
    private long lastSaveAt;
    private EpisodePrefetcher prefetcher;
    private TextView speedBtn, qualityBtn;
    private float speed = 1f;
    private float brightness = -1f;
    /** 清晰度上限（1080/720/540…），来自本机偏好。 */
    private int qualityCap = PhoneTracks.DEFAULT_CAP;
    /** 画面模式：true = 铺满整屏（等比裁切），false = 适应（整幅可见，留黑边）。 */
    private boolean fillScreen = true;
    private TextView modeBtn;
    private String currentDefinition = "";
    private final Runnable hideControls = () -> setControlsVisible(false);
    /** 多季信息：点选集或本季播完才去查，查不到就按单季处理。 */
    private List<cn.hongguo.tv.cache.SeasonRepository.Season> seasons;
    private int seasonIndex = 1;
    private boolean seasonsLoaded;
    /** 切季时旧进度已经手动存过，play() 不要再用新 seriesId 存一次。 */
    private boolean skipNextSave;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        seriesId = getIntent().getStringExtra(EXTRA_SERIES_ID);
        seriesTitle = getIntent().getStringExtra(EXTRA_TITLE);
        seriesCover = getIntent().getStringExtra(EXTRA_COVER);
        seriesIntro = orEmpty(getIntent().getStringExtra(EXTRA_INTRO));
        seriesHot = orEmpty(getIntent().getStringExtra(EXTRA_HOT));
        seriesCategory = orEmpty(getIntent().getStringExtra(EXTRA_CATEGORY));
        seriesCount = getIntent().getIntExtra(EXTRA_COUNT, 0);
        index = Math.max(0, getIntent().getIntExtra(EXTRA_INDEX, 0));
        parseEpisodes(getIntent().getStringExtra(EXTRA_EPISODES));
        int startNum = getIntent().getIntExtra(EXTRA_NUM, 0);
        if (startNum > 0) {
            // 集号为准。列表里偶尔有取不到播放地址的集被过滤掉，所以找不到就取后面最近的一集。
            int exact = -1, nearest = -1;
            for (int i = 0; i < episodes.size(); i++) {
                int num = episodes.get(i).num;
                if (num == startNum) {
                    exact = i;
                    break;
                }
                if (num > startNum && nearest < 0) nearest = i;
            }
            if (exact >= 0) index = exact;
            else if (nearest >= 0) index = nearest;
        }

        api = new Api(this);
        cache = new MediaCache(this);

        preparer = new EpisodePreparer(cache);
        prefetcher = new EpisodePrefetcher(api, cache, preparer);
        try {
            java.io.File diagDir = getExternalFilesDir(null);
            cn.hongguo.tv.util.DiagLog.init(diagDir != null ? diagDir : getFilesDir());
        } catch (Exception ignored) {
        }
        speed = getSharedPreferences(PREFS, MODE_PRIVATE).getFloat("speed", 1f);
        qualityCap = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("quality", PhoneTracks.DEFAULT_CAP);
        fillScreen = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("fill2", false);
        brightness = getSharedPreferences(PREFS, MODE_PRIVATE).getFloat("brightness", -1f);

        buildUi();
        applyBrightness();
        // 从推荐页点剧名进来时，直接把这个剧的简介弹出来（和点播放页标题同一个面板）。
        if (getIntent().getBooleanExtra("showInfo", false)) {
            ui.postDelayed(this::showSeriesInfo, 900);
        }
        if (cn.hongguo.tv.BuildConfig.DEBUG && getIntent().getBooleanExtra("lastEpisode", false)
                && !episodes.isEmpty()) {
            index = episodes.size() - 1;
        }
        if (cn.hongguo.tv.BuildConfig.DEBUG && getIntent().getBooleanExtra("picker", false)) {
            ui.postDelayed(this::showEpisodePicker, 3000);
        }
        if (episodes.isEmpty()) {
            statusView.setText("没有可播的集");
            return;
        }
        play(index);
    }

    @Override protected void onPause() {
        super.onPause();
        saveProgress();
        // 切后台/锁屏时暂停（不在后台偷偷播）；回来由 onResume 接着播。
        if (player != null && player.isPlaying()) {
            player.pause();
            pausedByBackground = true;
            setPlayPauseIcon(false);
        }
        if (prefetcher != null) prefetcher.cancel();
        setControlsVisible(true);
    }

    @Override protected void onResume() {
        super.onResume();
        // 解锁/切回来：之前是切后台暂停的，就自动接着播；手动暂停的不动。
        if (pausedByBackground) {
            pausedByBackground = false;
            if (player != null && !player.isPlaying()) {
                player.start();
                applySpeed(player);
                setPlayPauseIcon(true);
                tick();
            }
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        saveProgress();
        loadGeneration++;
        if (prefetcher != null) prefetcher.cancel();
        if (preparation != null) preparation.cancel();
        releasePlayer();
        preparer = null;
        ui.removeCallbacksAndMessages(null);
        // 退出播放页后后台清理一次，把视频缓存压回 700MB 以内。
        PhoneCacheJanitor.autoTrimAsync(this);
        // 退出播放页时把方向还给竖屏，别让列表页停在横屏。
        if (fullscreen) {
            fullscreen = false;
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }
    }

    private void parseEpisodes(String json) {
        if (json == null) return;
        try {
            JSONArray list = new JSONArray(json);
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                Episode episode = new Episode();
                episode.vid = item.optString("vid", "");
                episode.num = item.optInt("num", i + 1);
                if (!episode.vid.isEmpty()) episodes.add(episode);
            }
        } catch (Exception error) {
            Log.w(TAG, "集列表解析失败", error);
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        videoBox = new FrameLayout(this);
        videoBox.setBackgroundColor(Color.BLACK);
        root.addView(videoBox, new FrameLayout.LayoutParams(-1, -1));

        surfaceView = new SurfaceView(this);
        holder = surfaceView.getHolder();
        holder.addCallback(this);
        videoBox.addView(surfaceView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        // 中央状态：加载百分比 / 错误 / 等待画面。
        statusView = PhoneUi.text(this, "", 14, 0xFFFFFFFF);
        statusView.setGravity(Gravity.CENTER);
        statusView.setOnClickListener(v -> togglePlayPause());
        videoBox.addView(statusView, new FrameLayout.LayoutParams(-1, -1));

        // 顶部：返回 + 剧名/集数，跟着控制条一起显隐。
        topBar = PhoneUi.row(this);
        topBar.setBackgroundColor(0x99000000);
        topBar.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 10),
                PhoneUi.dp(this, 12), PhoneUi.dp(this, 10));
        TextView back = PhoneUi.button(this, "返回", false);
        back.setOnClickListener(v -> finish());
        topBar.addView(back);
        titleView = PhoneUi.title(this, "", 14);
        titleView.setSingleLine(false);
        titleView.setMaxLines(2);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1);
        titleLp.leftMargin = PhoneUi.dp(this, 10);
        titleView.setOnClickListener(v -> showSeriesInfo());
        topBar.addView(titleView, titleLp);
        // 列表页点卡片直接开播后，详情页不再是必经之路，收藏入口放到播放页顶上。
        favoriteBtn = PhoneUi.button(this, "☆ 收藏", false);
        favoriteBtn.setOnClickListener(v -> toggleFavorite());
        topBar.addView(favoriteBtn);
        videoBox.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // 常驻角标：控制条收起后也能知道在看哪部剧、第几集。
        badgeView = PhoneUi.text(this, "", 12, 0xE6FFFFFF);
        badgeView.setSingleLine(true);
        badgeView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        int badgeWidth = Math.round(PhoneUi.screenWidth(this) * 0.74f);
        badgeView.setMaxWidth(badgeWidth);
        badgeView.setPadding(PhoneUi.dp(this, 10), PhoneUi.dp(this, 4),
                PhoneUi.dp(this, 10), PhoneUi.dp(this, 4));
        badgeView.setBackground(PhoneUi.rounded(0x66000000, 10, this));
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        badgeLp.setMargins(PhoneUi.dp(this, 12), PhoneUi.dp(this, 12), PhoneUi.dp(this, 12), 0);
        videoBox.addView(badgeView, badgeLp);

        // 底部：进度 + 上一集/播放/下一集/选集。
        bottomBar = PhoneUi.column(this);
        bottomBar.setBackgroundColor(0x99000000);
        bottomBar.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 6),
                PhoneUi.dp(this, 12), PhoneUi.dp(this, 10));

        LinearLayout progressRow = PhoneUi.row(this);
        timeView = PhoneUi.text(this, "00:00 / 00:00", 12, 0xFFE6E6E6);
        progressRow.addView(timeView);
        seekBar = new SeekBar(this);
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(0, -2, 1);
        seekLp.leftMargin = PhoneUi.dp(this, 8);
        seekLp.rightMargin = PhoneUi.dp(this, 8);
        progressRow.addView(seekBar, seekLp);
        speedBtn = PhoneUi.text(this, formatSpeed(speed), 10, PhoneUi.ACCENT);
        speedBtn.setPadding(PhoneUi.dp(this, 5), PhoneUi.dp(this, 3),
                PhoneUi.dp(this, 5), PhoneUi.dp(this, 3));
        speedBtn.setBackground(PhoneUi.rounded(PhoneUi.CARD, 8, 0x33FFFFFF, this));
        speedBtn.setGravity(Gravity.CENTER);
        speedBtn.setOnClickListener(v -> cycleSpeed());
        qualityBtn = PhoneUi.text(this, qualityLabel(), 10, PhoneUi.ACCENT);
        qualityBtn.setPadding(PhoneUi.dp(this, 6), PhoneUi.dp(this, 3),
                PhoneUi.dp(this, 6), PhoneUi.dp(this, 3));
        qualityBtn.setBackground(PhoneUi.rounded(PhoneUi.CARD, 8, 0x33FFFFFF, this));
        qualityBtn.setGravity(Gravity.CENTER);
        qualityBtn.setOnClickListener(v -> showQualityPicker());
        modeBtn = PhoneUi.text(this, fillScreen ? "铺满" : "适应", 10, PhoneUi.ACCENT);
        modeBtn.setPadding(PhoneUi.dp(this, 5), PhoneUi.dp(this, 3),
                PhoneUi.dp(this, 5), PhoneUi.dp(this, 3));
        modeBtn.setBackground(PhoneUi.rounded(PhoneUi.CARD, 8, 0x33FFFFFF, this));
        modeBtn.setGravity(Gravity.CENTER);
        modeBtn.setOnClickListener(v -> toggleFillMode());
        bottomBar.addView(progressRow);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                timeView.setText(format(value) + " / " + format(player == null ? 0 : player.getDuration()));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                ui.removeCallbacks(hideControls);
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                if (player != null) player.seekTo(bar.getProgress());
                scheduleHide();
            }
        });

        LinearLayout buttonRow = PhoneUi.row(this);
        buttonRow.setGravity(Gravity.CENTER_VERTICAL);
        buttonRow.setPadding(0, PhoneUi.dp(this, 4), 0, 0);
        ImageView previous = iconButton(R.drawable.ic_skip_previous, false);
        previous.setContentDescription("上一集");
        previous.setOnClickListener(v -> play(index - 1));
        buttonRow.addView(previous);
        playPause = iconButton(R.drawable.ic_pause, true);
        playPause.setOnClickListener(v -> togglePlayPause());
        LinearLayout.LayoutParams pauseLp = new LinearLayout.LayoutParams(iconSize(), rowHeight());
        pauseLp.leftMargin = PhoneUi.dp(this, 6);
        buttonRow.addView(playPause, pauseLp);
        ImageView next = iconButton(R.drawable.ic_skip_next, false);
        next.setContentDescription("下一集");
        next.setOnClickListener(v -> play(index + 1));
        LinearLayout.LayoutParams nextLp = new LinearLayout.LayoutParams(iconSize(), rowHeight());
        nextLp.leftMargin = PhoneUi.dp(this, 6);
        buttonRow.addView(next, nextLp);
        buttonRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        // 倍速、画质、画面模式都放这一行，进度条那条只留时间轴。
        buttonRow.addView(speedBtn, chipParams(0));
        buttonRow.addView(qualityBtn, chipParams(8));
        buttonRow.addView(modeBtn, chipParams(8));
        // 横版片源才有全屏按钮：竖屏片源本来就铺满，用不上。
        fullscreenBtn = iconButton(R.drawable.ic_fullscreen, false);
        fullscreenBtn.setVisibility(View.GONE);
        fullscreenBtn.setOnClickListener(v -> toggleFullscreen());
        LinearLayout.LayoutParams fullLp = new LinearLayout.LayoutParams(iconSize(), rowHeight());
        fullLp.leftMargin = PhoneUi.dp(this, 4);
        fullLp.rightMargin = PhoneUi.dp(this, 6);
        buttonRow.addView(fullscreenBtn, fullLp);
        ImageView picker = iconButton(R.drawable.ic_list, false);
        picker.setContentDescription("选集");
        picker.setOnClickListener(v -> showEpisodePicker());
        LinearLayout.LayoutParams pickerLp = new LinearLayout.LayoutParams(iconSize(), rowHeight());
        pickerLp.leftMargin = PhoneUi.dp(this, 8);
        pickerLp.rightMargin = PhoneUi.dp(this, 10);
        buttonRow.addView(picker, pickerLp);
        bottomBar.addView(buttonRow);

        videoBox.addView(bottomBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        // 画面手势：左右拖动定位，上下滑切集，轻点显隐控制条。
        videoBox.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            long startX;
            long downAt;
            boolean seeking, swiping;

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        downY = event.getY();
                        downAt = System.currentTimeMillis();
                        startX = player == null ? 0 : player.getCurrentPosition();
                        seeking = false;
                        swiping = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (player == null) return true;
                        float dx = event.getX() - downX;
                        float dy = event.getY() - downY;
                        // 纵向位移明显大于横向时按「切集」处理，不去拖进度。
                        if (Math.abs(dy) > PhoneUi.dp(PlayerActivity.this, 24)
                                && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                            swiping = true;
                            return true;
                        }
                        if (Math.abs(dx) > PhoneUi.dp(PlayerActivity.this, 18)) {
                            seeking = true;
                            long delta = (long) (dx / Math.max(1, videoBox.getWidth()) * player.getDuration());
                            long target = Math.max(0, Math.min(player.getDuration(), startX + delta));
                            timeView.setText(format(target) + " / " + format(player.getDuration()));
                            seekBar.setProgress((int) target);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        float upDy = event.getY() - downY;
                        if (swiping && Math.abs(upDy) > PhoneUi.dp(PlayerActivity.this, 60)) {
                            // 上滑下一集，下滑上一集。
                            if (upDy < 0) {
                                if (index + 1 < episodes.size()) {
                                    automaticAdvance = true;
                                    play(index + 1);
                                } else {
                                    statusView.setVisibility(View.VISIBLE);
                                    statusView.setText("已是本季最后一集");
                                    setControlsVisible(true);
                                }
                            } else if (index > 0) {
                                automaticAdvance = true;
                                play(index - 1);
                            } else {
                                statusView.setVisibility(View.VISIBLE);
                                statusView.setText("已是第一集");
                                setControlsVisible(true);
                            }
                            scheduleHide();
                        } else if (seeking && player != null) {
                            player.seekTo(seekBar.getProgress());
                            scheduleHide();
                        } else if (System.currentTimeMillis() - downAt < 300) {
                            setControlsVisible(topBar.getVisibility() != View.VISIBLE);
                        }
                        return true;
                }
                return false;
            }
        });

        // 左侧亮度条（跟官方一样）：太阳图标居中；按住上下滑动时展开成竖条，下半截点亮表示亮度。
        brightnessBar = new BrightnessBar(this);
        brightnessBar.setContentDescription("亮度");
        brightnessBar.setBrightness(brightness > 0 ? brightness : systemBrightness());
        brightnessBar.setOnTouchListener(brightnessTouch);
        FrameLayout.LayoutParams brightnessLp = new FrameLayout.LayoutParams(
                PhoneUi.dp(this, 52), PhoneUi.dp(this, 44),
                Gravity.START | Gravity.CENTER_VERTICAL);
        brightnessLp.leftMargin = PhoneUi.dp(this, 6);
        videoBox.addView(brightnessBar, brightnessLp);

        setContentView(root);
        updateTitle();
        setControlsVisible(true);
    }

    private void updateTitle() {
        if (episodes.isEmpty()) return;
        int num = episodes.get(Math.min(index, episodes.size() - 1)).num;
        String label = seriesTitle == null ? "" : seriesTitle;
        // 标题里已经带季号（如「…第五季」）就别再拼一次，避免出现「第九季 第五季」。
        int titleSeason = cn.hongguo.tv.api.SeasonMatcher.parseTitle(label).index;
        if (seasonIndex > 1 && titleSeason != seasonIndex) label = label + " 第" + seasonIndex + "季";
        titleView.setText(label + " ›   第 " + num + " 集");
        if (badgeView != null) {
            badgeView.setText(label.isEmpty() ? "第 " + num + " 集" : label + " · 第 " + num + " 集");
        }
    }

    private void setControlsVisible(boolean visible) {
        if (topBar == null || bottomBar == null) return;
        topBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (badgeView != null) badgeView.setVisibility(visible ? View.GONE : View.VISIBLE);
        bottomBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (brightnessBar != null) brightnessBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) collapseBrightnessBar();
        if (visible) scheduleHide();
        else ui.removeCallbacks(hideControls);
        // 控制条显隐同步切换状态栏，并重算画面尺寸。
        applySystemBars();
        applyStage();
    }

    private void scheduleHide() {
        ui.removeCallbacks(hideControls);
        if (player != null && player.isPlaying()) ui.postDelayed(hideControls, CONTROLS_IDLE_MS);
    }

    /**
     * 季列表：官方仓库 → 逐季拉单剧详情补全 → 标题兜底，取到季数最多的那一份。
     * 批量详情经常缺官方字段，逐季拉一次才能按 album + season_index 把每一季都认出来。
     */
    /** 自动连播的临时失败处理：先重试本集一次，再不行跳下一集。 */
    /** 切后台/锁屏时是我们暂停的，回来要自动接着播。 */
    private boolean pausedByBackground;
    private boolean autoMode;
    private int autoFailCount;
    private static final java.util.concurrent.ExecutorService TRACK_POOL =
            java.util.concurrent.Executors.newCachedThreadPool();
    private static final java.util.Map<String, List<SeasonRepository.Season>> seasonMemory =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 选集面板里正在查看的那一季（可能不是正在播放的季）。 */
    private Dialog pickerDialog;
    private SeasonRepository.Season previewSeason;
    private String previewSeasonId;
    private List<Episode> previewEpisodes;
    private static final java.util.Set<String> seasonLoading =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    private List<SeasonRepository.Season> loadSeasons() {
        // 同一步剧只查一次：预热和打开选集可能同时进来，第二个直接等第一个的结果。
        if (!seasonLoading.add(seriesId)) {
            for (int i = 0; i < 150; i++) {
                List<SeasonRepository.Season> running = seasonMemory.get(seriesId);
                if (running != null) return running;
                try { Thread.sleep(100); } catch (InterruptedException ignored) { break; }
            }
            return new java.util.ArrayList<>();
        }
        try {
            return loadSeasonsOnce();
        } finally {
            seasonLoading.remove(seriesId);
        }
    }

    private List<SeasonRepository.Season> loadSeasonsOnce() {
        List<SeasonRepository.Season> cached = seasonMemory.get(seriesId);
        if (cached != null && cached.size() > 1) {
            seasonLog("== memory hit sid=" + seriesId + " items=" + cached.size());
            return cached;
        }
        cached = readSeasonCache(seriesId);
        if (cached != null && cached.size() > 1) {
            seasonLog("== disk hit sid=" + seriesId + " items=" + cached.size());
            seasonMemory.put(seriesId, cached);
            return cached;
        }
        List<SeasonRepository.Season> best = new java.util.ArrayList<>();
        SeasonRepository repository = new SeasonRepository(api);
        seasonLog("== loadSeasons sid=" + seriesId + " title=" + seriesTitle);
        // 官方「系列剧」单元一次给全（带季号/集数），优先用它，不会因为搜索分页丢季。
        List<SeasonRepository.Season> official = cn.hongguo.tv.cache.SeasonCell.read(api, seriesId);
        seasonLog("official cell=" + official.size());
        if (official.size() > 1) {
            seasonMemory.put(seriesId, official);
            writeSeasonCache(seriesId, official);
            return official;
        }
        // 回退：搜索 + 同族候选并发详情（有缓存时几乎瞬时）。
        List<SeasonRepository.Season> detailed = loadSeasonsByDetail();
        seasonLog("detail items=" + detailed.size());
        if (detailed.size() > 1) {
            seasonMemory.put(seriesId, detailed);
            writeSeasonCache(seriesId, detailed);
            seasonLog("final items=" + detailed.size() + " via detail");
            return detailed;
        }
        try {
            best = repository.overview(seriesId).items;
            seasonLog("official items=" + best.size());
        } catch (Exception error) {
            Log.w(TAG, "官方季信息失败", error);
            seasonLog("official failed: " + error);
        }
        if (detailed.size() > best.size()) best = detailed;
        if (best.size() <= 1) {
            try {
                List<SeasonRepository.Season> byTitle =
                        repository.overviewByTitle(seriesId, seriesTitle).items;
                seasonLog("title items=" + byTitle.size());
                if (byTitle.size() > best.size()) best = byTitle;
            } catch (Exception error) {
                Log.w(TAG, "标题季兜底失败", error);
                seasonLog("title failed: " + error);
            }
        }
        seasonLog("final items=" + best.size());
        if (best.size() > 1) {
            seasonMemory.put(seriesId, best);
            writeSeasonCache(seriesId, best);
        }
        return best;
    }

    /** 后台补季列表；加载完原地刷新面板，季 tab 自己长出来。 */
    private void loadSeasonsAsync() {
        new Thread(() -> {
            List<SeasonRepository.Season> found = loadSeasons();
            final List<SeasonRepository.Season> value = found;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                seasons = value == null ? new ArrayList<>() : value;
                seasonsLoaded = value != null && !value.isEmpty();
                seasonIndex = Math.max(1, seasonIndexOf(seriesId));
                refreshPicker();
            });
        }, "phone-seasons").start();
    }

    /** 原地刷新选集面板内容；弹窗没开才重新打开。 */
    private void refreshPicker() {
        if (pickerDialog != null && pickerDialog.isShowing()) {
            pickerDialog.setContentView(buildPickerPanel(pickerDialog));
        } else {
            showEpisodePicker();
        }
    }

    /** 选集面板里点季 tab：只切换到「查看」这一季，不播放。 */
    private void previewSeason(SeasonRepository.Season season) {
        if (season == null) return;
        seasonLog("previewSeason n=" + season.number + " sid=" + season.series.seriesId
                + " current=" + seriesId);
        if (season.series.seriesId.equals(seriesId)) {
            previewSeason = null;
            previewSeasonId = null;
            previewEpisodes = null;
            refreshPicker();
            return;
        }
        if (season.series.seriesId.equals(previewSeasonId) && previewEpisodes != null) {
            refreshPicker();
            return;
        }
        statusView.setVisibility(View.VISIBLE);
        statusView.setText("正在打开第 " + season.number + " 季…");
        new Thread(() -> {
            try {
                JSONArray raw = Api.parseEpisodes(api.episodes(season.series.seriesId), season.series.seriesId);
                final List<Episode> list = parseList(raw);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    statusView.setVisibility(View.GONE);
                    if (list.isEmpty()) {
                        statusView.setVisibility(View.VISIBLE);
                        statusView.setText("第 " + season.number + " 季没有可播的集");
                        return;
                    }
                    previewSeason = season;
                    previewSeasonId = season.series.seriesId;
                    previewEpisodes = list;
                    refreshPicker();
                });
            } catch (Exception error) {
                ui.post(() -> {
                    statusView.setVisibility(View.VISIBLE);
                    statusView.setText("第 " + season.number + " 季打不开");
                });
            }
        }, "preview-season").start();
    }

    /** 季列表缓存：同一部剧查一次就够，别每次播完都重新搜一遍。 */
    private List<SeasonRepository.Season> readSeasonCache(String sid) {
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences("hg_season_cache_v2", MODE_PRIVATE);
            String raw = sp.getString(sid, null);
            if (raw == null) return null;
            int cut = raw.indexOf('\n');
            long savedAt = Long.parseLong(raw.substring(0, cut));
            if (System.currentTimeMillis() - savedAt > 6L * 3600_000L) return null;
            org.json.JSONArray rows = new org.json.JSONArray(raw.substring(cut + 1));
            List<SeasonRepository.Season> out = new java.util.ArrayList<>();
            for (int i = 0; i < rows.length(); i++) {
                org.json.JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                Api.Series series = new Api.Series();
                series.seriesId = row.optString("sid", "");
                series.title = row.optString("t", "");
                series.episodeCount = row.optInt("c", 0);
                if (series.seriesId.isEmpty()) continue;
                out.add(SeasonRepository.Season.of(row.optInt("n", 0), series, row.optInt("f", 1)));
            }
            return out.isEmpty() ? null : out;
        } catch (Exception error) {
            return null;
        }
    }

    private void writeSeasonCache(String sid, List<SeasonRepository.Season> seasons) {
        try {
            org.json.JSONArray rows = new org.json.JSONArray();
            for (SeasonRepository.Season season : seasons) {
                org.json.JSONObject row = new org.json.JSONObject();
                row.put("n", season.number);
                row.put("sid", season.series.seriesId);
                row.put("t", season.series.title);
                row.put("c", season.series.episodeCount);
                row.put("f", season.firstEpisode);
                rows.put(row);
            }
            getSharedPreferences("hg_season_cache_v2", MODE_PRIVATE).edit()
                    .putString(sid, System.currentTimeMillis() + "\n" + rows.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** 进播放页预热季列表：只做探测，结果不回填 UI，完整列表由打开选集时查询。 */
    private void warmSeasons() {
        if (seriesId == null || seriesId.isEmpty()) return;
        if (readSeasonCache(seriesId) != null) return;
        // 起播和预缓存正在抢带宽：季列表晚 25 秒再查，而且只跑轻量版（1 页搜索、并发 2）。
        ui.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (player == null || !player.isPlaying()) return;
            if (readSeasonCache(seriesId) != null) return;
            new Thread(() -> {
                try {
                    // 轻量版会漏季（只 1 页、候选上限 6），不能当结果用，否则「缺 4、5 季」会被固化。
                    loadSeasonsLight();
                } catch (Exception ignored) {
                }
            }, "warm-seasons").start();
        }, 60_000L);
    }

    /** DEBUG：季识别的每一步写进 files/season-debug.txt，手机上看不到 logcat 时用它定位。 */
    private void seasonLog(String text) {
        try (java.io.FileWriter writer = new java.io.FileWriter(
                new java.io.File(getExternalFilesDir(null), "season-debug.txt"), true)) {
            writer.write(text + "\n");
        } catch (Exception ignored) {
        }
    }

    /** 逐季拉单剧详情补齐官方字段，再按季号收进列表。 */
    /** 预热用：只做探测（1 页搜索、候选上限 6），会漏季，所以绝不写缓存/内存。 */
    private List<SeasonRepository.Season> loadSeasonsLight() {
        if (!seasonLoading.add(seriesId)) {
            for (int i = 0; i < 150; i++) {
                List<SeasonRepository.Season> running = seasonMemory.get(seriesId);
                if (running != null) return running;
                try { Thread.sleep(100); } catch (InterruptedException ignored) { break; }
            }
            return new java.util.ArrayList<>();
        }
        try {
            List<SeasonRepository.Season> found = loadSeasonsByDetail(true);
            seasonLog("light probe items=" + (found == null ? -1 : found.size()));
            return found == null ? new java.util.ArrayList<>() : found;
        } finally {
            seasonLoading.remove(seriesId);
        }
    }

    private List<SeasonRepository.Season> loadSeasonsByDetail() {
        return loadSeasonsByDetail(false);
    }

    /** light=true：只翻一页搜索、不补搜、并发 2，用于播放中的预热，避免抢视频带宽。 */
    private List<SeasonRepository.Season> loadSeasonsByDetail(boolean light) {
        List<SeasonRepository.Season> out = new java.util.ArrayList<>();
        try {
            cn.hongguo.tv.api.SeasonMatcher.Metadata current = singleMetadata(seriesId);
            if (current == null) { seasonLog("detail: current metadata null"); return out; }
            cn.hongguo.tv.api.SeasonMatcher.Title currentTitle =
                    cn.hongguo.tv.api.SeasonMatcher.parseTitle(current.series.title);
            String query = currentTitle.base.isEmpty()
                    ? cn.hongguo.tv.api.SeasonMatcher.discoveryQuery(currentTitle)
                    : currentTitle.base;
            seasonLog("detail: base=[" + currentTitle.base + "] idx=" + currentTitle.index
                    + " official=" + current.official() + " album=" + current.relatedAlbumId
                    + " season=" + current.seasonIndex + " multi=" + current.multiSeason
                    + " kind=" + current.contentType + " actors=" + current.actors.size());
            if (query.isEmpty()) { seasonLog("detail: query empty"); return out; }
            List<Api.Series> hits = api.seasonSearch(query, light ? 1 : 8);
            seasonLog("detail: search [" + query + "] hits=" + (hits == null ? -1 : hits.size())
                    + " diag=" + cn.hongguo.tv.api.SeasonSearch.lastDiagnostics);
            // 长标题（剧名+副标题）搜索会被泛化，召回一堆别家剧；再拿分隔符前的前缀补一轮。
            String shortened = cn.hongguo.tv.api.SeasonMatcher.discoveryQuery(currentTitle);
            if (!light && !shortened.isEmpty() && !shortened.equals(query)) {
                try {
                    List<Api.Series> extra = api.seasonSearch(shortened);
                    seasonLog("detail: search2 [" + shortened + "] hits="
                            + (extra == null ? -1 : extra.size()));
                    if (hits == null) {
                        hits = extra;
                    } else if (extra != null) {
                        java.util.Set<String> seen = new java.util.HashSet<>();
                        for (Api.Series one : hits) if (one != null) seen.add(one.seriesId);
                        for (Api.Series one : extra) if (one != null && seen.add(one.seriesId)) hits.add(one);
                    }
                } catch (Exception ignored) {
                }
            }
            if (hits == null) return out;
            for (int i = 0; i < Math.min(hits.size(), 12); i++) {
                Api.Series hit = hits.get(i);
                if (hit != null) seasonLog("  hit " + hit.seriesId + " " + hit.title);
            }
            // 先按标题家族预筛，只对「同一部剧的某一季」拉详情；召回里绝大部分是别家剧。
            final String currentKey = titleKey(currentTitle.base);
            java.util.List<Api.Series> family = new java.util.ArrayList<>();
            for (Api.Series hit : hits) {
                if (hit == null || hit.seriesId == null || hit.seriesId.isEmpty()) continue;
                if (hit.seriesId.equals(seriesId)) { family.add(hit); continue; }
                cn.hongguo.tv.api.SeasonMatcher.Title row =
                        cn.hongguo.tv.api.SeasonMatcher.parseTitle(hit.title);
                if (row.index > 0 && titleKey(row.base).equals(currentKey)) family.add(hit);
                if (family.size() >= (light ? 6 : 40)) break;
            }
            seasonLog("detail: family=" + family.size());

            // 并发拉详情：串行拉几十条会让「播完本季」等太久。
            final cn.hongguo.tv.api.SeasonMatcher.Metadata currentMeta = current;
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(light ? 2 : 4);
            java.util.List<java.util.concurrent.Future<cn.hongguo.tv.api.SeasonMatcher.Metadata>> tasks =
                    new java.util.ArrayList<>();
            for (final Api.Series hit : family) {
                tasks.add(pool.submit(() -> hit.seriesId.equals(seriesId)
                        ? currentMeta : singleMetadata(hit.seriesId)));
            }
            pool.shutdown();
            java.util.Map<Integer, SeasonRepository.Season> found = new java.util.LinkedHashMap<>();
            for (int i = 0; i < family.size(); i++) {
                Api.Series hit = family.get(i);
                try {
                    cn.hongguo.tv.api.SeasonMatcher.Metadata meta =
                            tasks.get(i).get(10, java.util.concurrent.TimeUnit.SECONDS);
                    if (meta == null) continue;
                    int number = cn.hongguo.tv.api.SeasonMatcher.matchNumber(current, meta);
                    if (number <= 0) {
                        cn.hongguo.tv.api.SeasonMatcher.Title row =
                                cn.hongguo.tv.api.SeasonMatcher.parseTitle(meta.series.title);
                        if (row.index > 0 && titleKey(row.base).equals(currentKey)) {
                            number = row.index;
                        }
                    }
                    seasonLog("  cand " + hit.seriesId + " match=" + number + " title=" + meta.series.title);
                    if (number <= 0 || found.containsKey(number)) continue;
                    found.put(number, SeasonRepository.Season.of(number, meta.series,
                            meta.firstEpisode > 0 ? meta.firstEpisode : 1));
                } catch (Exception ignored) {
                }
            }
            out.addAll(found.values());
            java.util.Collections.sort(out, (a, b) -> Integer.compare(a.number, b.number));
        } catch (Exception error) {
            Log.w(TAG, "逐季补全失败", error);
        }
        return out;
    }

    private cn.hongguo.tv.api.SeasonMatcher.Metadata singleMetadata(String sid) {
        try {
            java.util.Map<String, cn.hongguo.tv.api.SeasonMatcher.Metadata> one =
                    api.seasonDetails(java.util.Collections.singletonList(sid));
            return one == null ? null : one.get(sid);
        } catch (Exception error) {
            return null;
        }
    }

    /** 标题家族键：忽略标点空白，只留文字数字。 */
    private static String titleKey(String value) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isLetterOrDigit(c) || (c >= 0x4E00 && c <= 0x9FFF)) {
                out.append(Character.toLowerCase(c));
            }
        }
        return out.toString();
    }

    /** 选集弹窗：底部升起的网格，多季时先选季，再选集。 */
    private void showEpisodePicker() {
        if (episodes.isEmpty()) return;
        ui.removeCallbacks(hideControls);
        // 不再等季列表：先把面板弹出来（当前季的集数立刻可选），季信息在后台补。
        if (!seasonsLoaded) loadSeasonsAsync();

        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(buildPickerPanel(dialog));
        pickerDialog = dialog;
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.55f;
            params.gravity = Gravity.BOTTOM;
            params.width = WindowManager.LayoutParams.MATCH_PARENT;
            params.height = Math.round(getResources().getDisplayMetrics().heightPixels * 0.62f);
            window.setAttributes(params);
        }
        dialog.setOnDismissListener(d -> {
            pickerDialog = null;
            // 面板关掉就把预览态清干净，下次打开回到当前播放季。
            previewSeason = null;
            previewSeasonId = null;
            previewEpisodes = null;
            scheduleHide();
        });
    }

    /** 面板内容可以原地重建：切季时不关闭弹窗，避免"收起又弹出"的闪动。 */
    private LinearLayout buildPickerPanel(final Dialog dialog) {
        LinearLayout panel = PhoneUi.column(this);
        panel.setBackground(PhoneUi.rounded(0xFF191C22, 16, 0xFF2A2E36, this));
        panel.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 14),
                PhoneUi.dp(this, 16), PhoneUi.dp(this, 8));

        // 面板里显示哪一季的集：默认当前播放季；点了别的季 tab 只是切换查看，不播放。
        final List<Episode> view = previewEpisodes != null && previewSeasonId != null
                && !previewSeasonId.equals(seriesId) ? previewEpisodes : episodes;
        final boolean previewing = view != episodes;
        seasonLog("picker view=" + view.size() + " previewing=" + previewing
                + " previewSid=" + previewSeasonId);
        final int viewIndex = previewing ? -1 : index;

        TextView heading = PhoneUi.title(this, "选集 · 共 " + (previewing ? view.size() : currentSeasonSize()) + " 集", 16);
        panel.addView(heading);
        TextView hint = PhoneUi.text(this, previewing && previewSeason != null
                ? "第 " + previewSeason.number + " 季 · 选一集开始播放" : seasonHint(), 11, PhoneUi.DIM);
        hint.setPadding(0, PhoneUi.dp(this, 4), 0, 0);
        panel.addView(hint);

        if (!seasonsLoaded) {
            TextView loading = PhoneUi.text(this, "正在读取全部季…", 11, PhoneUi.DIM);
            loading.setPadding(0, PhoneUi.dp(this, 8), 0, 0);
            panel.addView(loading);
        }
        if (seasons != null && seasons.size() > 1) {
            // 季多时横向滑动：每季固定 wrap_content（单行不压缩），第 6 季以后滑过去就能选。
            android.widget.HorizontalScrollView bar = new android.widget.HorizontalScrollView(this);
            bar.setHorizontalScrollBarEnabled(false);
            bar.setFillViewport(false);
            LinearLayout chips = PhoneUi.row(this);
            chips.setPadding(0, PhoneUi.dp(this, 10), PhoneUi.dp(this, 4), 0);
            for (cn.hongguo.tv.cache.SeasonRepository.Season season : seasons) {
                String highlighted = previewSeasonId != null ? previewSeasonId : seriesId;
                boolean active = season.series.seriesId.equals(highlighted);
                TextView chip = PhoneUi.text(this, "第" + season.number + "季", 12,
                        active ? 0xFF17181C : PhoneUi.TEXT);
                chip.setGravity(Gravity.CENTER);
                chip.setSingleLine(true);
                chip.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 6),
                        PhoneUi.dp(this, 12), PhoneUi.dp(this, 6));
                chip.setBackground(active
                        ? PhoneUi.rounded(PhoneUi.ACCENT, 8, this)
                        : PhoneUi.rounded(PhoneUi.CARD, 8, 0x22FFFFFF, this));
                chip.setOnClickListener(v -> {
                    // 弹窗不关，原地切到这一季的集数；点具体某一集才开播。
                    previewSeason(season);
                });
                LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(-2, -2);
                chipLp.rightMargin = PhoneUi.dp(this, 8);
                chips.addView(chip, chipLp);
            }
            bar.addView(chips, new android.widget.HorizontalScrollView.LayoutParams(-2, -2));
            panel.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        }

        ScrollView scroller = new ScrollView(this);
        LinearLayout grid = PhoneUi.column(this);
        grid.setPadding(0, PhoneUi.dp(this, 12), 0, PhoneUi.dp(this, 8));
        int columns = 6;
        int gap = PhoneUi.dp(this, 8);
        int cell = (PhoneUi.screenWidth(this) - PhoneUi.dp(this, 32) - gap * (columns - 1)) / columns;
        LinearLayout row = null;
        for (int i = 0; i < view.size(); i++) {
            if (i % columns == 0) {
                row = PhoneUi.row(this);
                row.setPadding(0, 0, 0, gap);
                grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            final int position = i;
            boolean current = i == viewIndex;
            TextView cellView = PhoneUi.text(this, String.valueOf(view.get(i).num), 14,
                    current ? 0xFF17181C : PhoneUi.TEXT);
            cellView.setGravity(Gravity.CENTER);
            cellView.setPadding(0, PhoneUi.dp(this, 10), 0, PhoneUi.dp(this, 10));
            cellView.setBackground(current
                    ? PhoneUi.rounded(PhoneUi.ACCENT, 8, this)
                    : PhoneUi.rounded(PhoneUi.CARD, 8, 0x22FFFFFF, this));
            cellView.setOnClickListener(v -> {
                // 选集后不关面板：列表跟着切到这一季并高亮刚点的这一集。
                if (previewing && previewSeason != null) {
                    SeasonRepository.Season target = previewSeason;
                    int episodeNumber = view.get(position).num;
                    previewSeason = null;
                    previewSeasonId = null;
                    previewEpisodes = null;
                    switchSeason(target, episodeNumber, false);
                } else {
                    play(position);
                    refreshPicker();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cell, -2);
            if (i % columns != 0) lp.leftMargin = gap;
            row.addView(cellView, lp);
        }
        scroller.addView(grid, new ScrollView.LayoutParams(-1, -2));
        panel.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1));
        return panel;
    }

    private int currentSeasonSize() {
        if (seasons != null) {
            for (cn.hongguo.tv.cache.SeasonRepository.Season season : seasons) {
                if (season.series.seriesId.equals(seriesId) && season.series.episodeCount > 0) return season.series.episodeCount;
            }
        }
        return episodes.size();
    }

    private String seasonHint() {
        String text = "当前第 " + episodes.get(Math.min(index, episodes.size() - 1)).num + " 集";
        if (seasons != null && seasons.size() > 1) {
            text = "第 " + currentSeasonNumber() + " 季 · " + text + "（共 " + seasons.size() + " 季）";
        }
        return text;
    }

    private int seasonIndexOf(String id) {
        if (seasons != null) {
            for (cn.hongguo.tv.cache.SeasonRepository.Season season : seasons) {
                if (season.series.seriesId.equals(id)) return season.number;
            }
        }
        return -1;
    }

    /** 当前这一季的季号：查到的列表优先，其次标题里的季号。 */
    private int currentSeasonNumber() {
        int found = seasonIndexOf(seriesId);
        return found > 0 ? found : Math.max(1, seasonIndex);
    }

    /** 换季：先把这个地址的进度存好，再换剧集列表。position 是集号（0 = 按该季历史进度）。 */
    private void switchSeason(SeasonRepository.Season season, int episodeNumber, boolean auto) {
        if (season == null) return;
        statusView.setVisibility(View.VISIBLE);
        statusView.setText("正在打开第 " + season.number + " 季…");
        new Thread(() -> {
            try {
                JSONArray raw = Api.parseEpisodes(api.episodes(season.series.seriesId), season.series.seriesId);
                final List<Episode> list = parseList(raw);
                // 手动切季要接着这一季上次看到的地方；自动连播才从第 1 集开始。
                final int wanted = episodeNumber > 0
                        ? episodeNumber
                        : auto ? 0 : PhoneProgress.lastEpisode(this, season.series.seriesId);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (list.isEmpty()) {
                        statusView.setText("第 " + season.number + " 季没有可播的集");
                        return;
                    }
                    saveProgress();
                    skipNextSave = true;
                    seriesId = season.series.seriesId;
                    seasonIndex = season.number;
                    // 换季后页面上的剧名/封面/简介要跟着换，不然会显示上一季的标题再拼一个季号。
                    if (season.series.title != null && !season.series.title.isEmpty()) {
                        seriesTitle = season.series.title;
                    }
                    seriesCover = season.series.cover;
                    seriesIntro = season.series.intro;
                    seriesHot = season.series.hot;
                    seriesCategory = season.series.category;
                    if (season.series.episodeCount > 0) seriesCount = season.series.episodeCount;
                    episodes.clear();
                    episodes.addAll(list);
                    int target = 0;
                    if (wanted > 0) {
                        boolean matched = false;
                        for (int i = 0; i < episodes.size(); i++) {
                            if (episodes.get(i).num == wanted) { target = i; matched = true; break; }
                        }
                        // 集号不连续/不是从 1 开始时，按「第 N 条」兜底，别默默回到第 1 集。
                        if (!matched) target = Math.max(0, Math.min(wanted - 1, episodes.size() - 1));
                    }
                    index = Math.max(0, Math.min(target, episodes.size() - 1));
                    automaticAdvance = auto;
                    updateTitle();
                    play(index);
                    // 面板还开着就地刷新：切到新季并高亮刚选的那一集。
                    refreshPicker();
                });
            } catch (Exception error) {
                Log.w(TAG, "换季失败", error);
                final String message = error.getMessage();
                ui.post(() -> statusView.setText(message == null || message.isEmpty()
                        ? "第 " + season.number + " 季打开失败" : message));
            }
        }, "phone-season-open").start();
    }

    private List<Episode> parseList(JSONArray raw) {
        List<Episode> out = new ArrayList<>();
        if (raw == null) return out;
        for (int i = 0; i < raw.length(); i++) {
            JSONObject item = raw.optJSONObject(i);
            if (item == null) continue;
            Episode episode = new Episode();
            episode.vid = item.optString("vid", "");
            episode.num = item.optInt("num", i + 1);
            if (!episode.vid.isEmpty()) out.add(episode);
        }
        return out;
    }

    /** 底部一排按钮：字号和内边距都比默认紧凑，窄屏才放得下 7 个。 */
    /** 底部一排图标按钮：统一 44×34dp 的圆角底，图标居中。 */
    /** 亮度条的拖动范围：按住上下滑约 260dp 走满 10%~100%。 */
    private static final int BRIGHTNESS_DRAG_DP = 260;

    /** 太阳/亮度条的手势：按下展开竖条，上下滑动调亮度，松手一会儿收回成图标。 */
    private final View.OnTouchListener brightnessTouch = new View.OnTouchListener() {
        private float startY;
        private float startValue;

        @Override public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    ui.removeCallbacks(collapseBrightnessRunnable);
                    startY = event.getRawY();
                    startValue = brightness > 0 ? brightness : systemBrightness();
                    expandBrightnessBar();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = startY - event.getRawY();
                    float value = startValue + dy / PhoneUi.dp(PlayerActivity.this, BRIGHTNESS_DRAG_DP);
                    setBrightness(value);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    ui.postDelayed(collapseBrightnessRunnable, 900);
                    return true;
            }
            return false;
        }
    };

    private final Runnable collapseBrightnessRunnable = this::collapseBrightnessBar;

    private void expandBrightnessBar() {
        if (brightnessBar == null) return;
        brightnessBar.setExpanded(true);
        resizeBrightnessBar(PhoneUi.dp(this, 240));
    }

    private void collapseBrightnessBar() {
        if (brightnessBar == null) return;
        ui.removeCallbacks(collapseBrightnessRunnable);
        brightnessBar.setExpanded(false);
        resizeBrightnessBar(PhoneUi.dp(this, 44));
    }

    private void resizeBrightnessBar(int height) {
        ViewGroup.LayoutParams lp = brightnessBar.getLayoutParams();
        if (lp != null && lp.height != height) {
            lp.height = height;
            brightnessBar.setLayoutParams(lp);
        }
    }

    private float systemBrightness() {
        try {
            int value = android.provider.Settings.System.getInt(
                    getContentResolver(), android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(0.1f, Math.min(1f, value / 255f));
        } catch (Exception ignored) {
            return 0.5f;
        }
    }

    /** 只改当前播放窗口的亮度（不碰系统设置，退出播放页自动恢复）。 */
    private void setBrightness(float value) {
        brightness = Math.max(0.1f, Math.min(1f, value));
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = brightness;
        getWindow().setAttributes(lp);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat("brightness", brightness).apply();
        if (brightnessBar != null) brightnessBar.setBrightness(brightness);
    }

    private void applyBrightness() {
        if (brightness <= 0) return;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = brightness;
        getWindow().setAttributes(lp);
    }

    private ImageView iconButton(int icon, boolean primary) {
        ImageView view = new ImageView(this);
        view.setImageResource(icon);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setPadding(PhoneUi.dp(this, 10), PhoneUi.dp(this, 7),
                PhoneUi.dp(this, 10), PhoneUi.dp(this, 7));
        view.setBackground(primary
                ? PhoneUi.rounded(PhoneUi.ACCENT, 8, this)
                : PhoneUi.rounded(PhoneUi.CARD, 8, 0x33FFFFFF, this));
        view.setColorFilter(primary ? 0xFF17181C : 0xFFFFFFFF);
        view.setClickable(true);
        view.setLayoutParams(new LinearLayout.LayoutParams(iconSize(), rowHeight()));
        return view;
    }

    private int iconSize() {
        return PhoneUi.dp(this, 44);
    }

    private int rowHeight() {
        return PhoneUi.dp(this, 34);
    }

    /** 倍速/画质/画面模式：和图标按钮同高，宽度按文字自适应。 */
    private LinearLayout.LayoutParams chipParams(int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, rowHeight());
        lp.leftMargin = PhoneUi.dp(this, leftMarginDp);
        return lp;
    }

    /** 播放/暂停图标随手势切换。 */
    private void setPlayPauseIcon(boolean playing) {
        if (playPause == null) return;
        playPause.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        playPause.setContentDescription(playing ? "暂停" : "播放");
    }

    private TextView controlButton(String label, boolean primary) {
        TextView view = PhoneUi.button(this, label, primary);
        view.setTextSize(12);
        view.setPadding(PhoneUi.dp(this, 10), PhoneUi.dp(this, 4),
                PhoneUi.dp(this, 10), PhoneUi.dp(this, 4));
        return view;
    }

    private String qualityLabel() {
        if (currentDefinition == null || currentDefinition.isEmpty()) return "画质";
        return currentDefinition.toUpperCase(Locale.US);
    }

    /** 读取当前集的可解码清晰度，弹窗让用户选。 */
    private void showQualityPicker() {
        if (episodes.isEmpty()) return;
        final String vid = episodes.get(Math.min(index, episodes.size() - 1)).vid;
        ui.removeCallbacks(hideControls);
        statusView.setVisibility(View.VISIBLE);
        statusView.setText("正在读取清晰度…");
        new Thread(() -> {
            try {
                final List<TrackPicker.Track> tracks = PhoneTracks.list(api, vid);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    statusView.setVisibility(View.GONE);
                    showQualityDialog(tracks);
                });
            } catch (Exception error) {
                Log.w(TAG, "清晰度读取失败", error);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    statusView.setVisibility(View.VISIBLE);
                    statusView.setText("清晰度暂时读不到，稍后再试");
                    ui.postDelayed(() -> statusView.setVisibility(View.GONE), 1800);
                });
            }
        }, "quality-list").start();
    }

    private void showQualityDialog(List<TrackPicker.Track> tracks) {
        if (tracks.isEmpty()) {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("这集只有一种清晰度");
            ui.postDelayed(() -> statusView.setVisibility(View.GONE), 1500);
            return;
        }
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView scroll = new ScrollView(this);
        LinearLayout panel = PhoneUi.column(this);
        panel.setBackground(PhoneUi.rounded(0xFF191C22, 16, 0xFF2A2E36, this));
        panel.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 12),
                PhoneUi.dp(this, 16), PhoneUi.dp(this, 12));
        panel.addView(PhoneUi.title(this, "清晰度", 16));
        TextView hint = PhoneUi.text(this, "选完会按当前进度重新加载这一集", 11, PhoneUi.DIM);
        hint.setPadding(0, PhoneUi.dp(this, 4), 0, PhoneUi.dp(this, 8));
        panel.addView(hint);
        for (TrackPicker.Track track : tracks) {
            String label = track.definition.toUpperCase(Locale.US)
                    + "  " + track.width + "×" + track.height
                    + (track.size > 0 ? "  " + Math.round(track.size / 1048576f) + "MB" : "");
            boolean current = track.definition.equals(currentDefinition);
            TextView row = PhoneUi.button(this, label, current);
            row.setOnClickListener(v -> {
                dialog.dismiss();
                applyQuality(track);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = PhoneUi.dp(this, 8);
            panel.addView(row, lp);
        }
        scroll.addView(panel, new ScrollView.LayoutParams(-1, -2));
        dialog.setContentView(scroll);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.55f;
            params.gravity = Gravity.CENTER;
            params.width = Math.round(getResources().getDisplayMetrics().widthPixels * 0.82f);
            params.height = WindowManager.LayoutParams.WRAP_CONTENT;
            window.setAttributes(params);
        }
        dialog.setOnDismissListener(d -> scheduleHide());
    }

    /** 切换清晰度：记住偏好，再按同一集重新准备（会自动从当前进度续上）。 */
    private void applyQuality(TrackPicker.Track track) {
        int cap = Math.max(240, PhoneTracks.shortSide(track));
        qualityCap = cap;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("quality", cap).apply();
        if (track.definition.equals(currentDefinition)) return;
        statusView.setVisibility(View.VISIBLE);
        statusView.setText("正在切换到 " + track.definition.toUpperCase(Locale.US) + "…");
        play(index);
    }

    /**
     * 只有竖版片源可以铺满；横版片源一律适应（不管是否全屏）。
     *
     * 横版铺满会裁掉两侧、只留中间一条，看电影/漫剧并不合适；所以横版固定适应，
     * 「画面」按钮也隐藏，避免给一个按了没反应的按钮。
     */
    private boolean effectiveFill() {
        return fillScreen && videoWidth <= videoHeight;
    }

    /** 画面模式：铺满（等比裁切填满整屏）↔ 适应（整幅可见，留黑边）。 */
    private void toggleFillMode() {
        fillScreen = !effectiveFill();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("fill2", fillScreen).apply();
        setStageAspect(videoWidth, videoHeight);
    }

    /**
     * 画面满屏居中：按视频真实比例在整屏里等比缩放。
     *
     * 短剧是 1080×1920（9:16），竖屏手机上就是「撑满宽度、上下留黑边」；
     * 横屏片源则相反。任何情况都不拉伸、不裁切。
     */
    private void setStageAspect(int videoWidth, int videoHeight) {
        if (videoBox == null || surfaceView == null || videoWidth <= 0 || videoHeight <= 0) return;
        this.videoWidth = videoWidth;
        this.videoHeight = videoHeight;
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        boolean fill = effectiveFill();
        float scale = fill
                ? Math.max((float) screenWidth / videoWidth, (float) screenHeight / videoHeight)
                : Math.min((float) screenWidth / videoWidth, (float) screenHeight / videoHeight);
        int width = Math.round(videoWidth * scale);
        int height = Math.round(videoHeight * scale);
        surfaceView.setLayoutParams(new FrameLayout.LayoutParams(width, height, Gravity.CENTER));
        // 横版片源才给「全屏」：竖屏片源竖着看已经铺满。
        boolean landscape = videoWidth > videoHeight;
        if (!landscape && fullscreen) {
            // 换到竖版片源时别把用户留在横屏里。
            fullscreen = false;
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            applySystemBars();
        }
        if (modeBtn != null) {
            modeBtn.setText(fill ? "铺满" : "适应");
            modeBtn.setVisibility(videoWidth <= videoHeight ? View.VISIBLE : View.GONE);
        }
        if (fullscreenBtn != null) {
            fullscreenBtn.setVisibility(landscape ? View.VISIBLE : View.GONE);
            fullscreenBtn.setContentDescription(fullscreen ? "退出全屏" : "全屏");
        }
    }

    /** 横版片源切全屏：转 90° + 隐藏系统栏；再点一次回到竖屏。 */
    private void toggleFullscreen() {
        if (videoWidth <= 0 || videoWidth <= videoHeight) return;
        fullscreen = !fullscreen;
        if (fullscreen) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        } else {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }
        applySystemBars();
        if (fullscreenBtn != null) fullscreenBtn.setContentDescription(fullscreen ? "退出全屏" : "全屏");
        ui.postDelayed(this::applyStage, 300);
        scheduleHide();
    }

    /** 旋转后按新的屏幕尺寸重算画面，别等下一集才纠正。 */
    private void applyStage() {
        if (videoWidth > 0 && videoHeight > 0) setStageAspect(videoWidth, videoHeight);
    }

    private void applySystemBars() {
        android.view.View decor = getWindow().getDecorView();
        // 控制条隐藏时沉浸全屏，点屏幕弹出控制条时把状态栏放出来（看时间/电量）。
        boolean controlsShowing = topBar != null && topBar.getVisibility() == View.VISIBLE;
        if (!controlsShowing) {
            decor.setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                    | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } else {
            decor.setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        applyStage();
    }

    /** 准备并播放第 position 集。取流和解密都在后台线程。 */
    private void play(int position) {
        if (position < 0 || position >= episodes.size()) return;
        // 先用旧集号把当前这一集的进度存下来，再切 index。
        // 顺序反了会把上一集结尾的位置记到下一集头上，下一集一开播就跳到结尾。
        if (skipNextSave) skipNextSave = false;
        else saveProgress();
        index = position;
        updateTitle();
        releasePlayer();
        if (prefetcher != null) prefetcher.cancel();
        final boolean auto = automaticAdvance;
        automaticAdvance = false;
        autoMode = auto;
        if (!auto) autoFailCount = 0;
        startFresh = auto;

        final Episode episode = episodes.get(position);
        final int request = ++loadGeneration;
        PhoneCacheJanitor.maybeTrimAsync(this);
        cn.hongguo.tv.util.DiagLog.log("play", "pos=" + position + " num=" + episode.num + " auto=" + auto
                + " req=" + request + " quality=" + qualityCap + " sid=" + seriesId + " vid=" + episode.vid);
        if (preparation != null) preparation.cancel();
        final PreparationCancellation cancellation = new PreparationCancellation();
        preparation = cancellation;
        playbackReady = false;
        // 缓存命中/流式起播通常几十毫秒就 prepared；先不显示「缓冲中」，超过 350ms 再亮出来。
        statusView.setVisibility(View.GONE);
        ui.postDelayed(() -> {
            if (request != loadGeneration || playbackReady) return;
            if (statusView.getVisibility() == View.VISIBLE) return;
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("第 " + episode.num + " 集 缓冲中…");
        }, 350);
        // 默认不显示按钮和进度条，轻点画面才出来。
        setControlsVisible(false);

        new Thread(() -> {
            try {
                TrackPicker.Track track;
                try {
                    java.util.concurrent.Future<TrackPicker.Track> future = TRACK_POOL.submit(
                            () -> PhoneTracks.pick(api, episode.vid, qualityCap));
                    try {
                        track = future.get(30, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (java.util.concurrent.TimeoutException timeout) {
                        future.cancel(true);
                        throw new IOException("取流超时");
                    } catch (java.util.concurrent.ExecutionException failed) {
                        Throwable cause = failed.getCause();
                        if (cause instanceof PhoneTracks.Unavailable) throw (PhoneTracks.Unavailable) cause;
                        throw new IOException(cause == null || cause.getMessage() == null
                                ? "取流失败" : cause.getMessage());
                    }
                } catch (PhoneTracks.Unavailable unavailable) {
                    // 自动连播时遇到没有可解码清晰度的集，跳过它继续往下播，别停在这里。
                    if (auto && index + 1 < episodes.size()) {
                        post(request, () -> {
                            statusView.setVisibility(View.VISIBLE);
                            statusView.setText("第 " + episode.num + " 集没有可用清晰度，已跳到下一集");
                            automaticAdvance = true;
                            play(index + 1);
                        });
                        return;
                    }
                    fail(request, "这集没有手机能解码的清晰度，换一集试试");
                    return;
                }
                if (request != loadGeneration || cancellation.cancelled()) return;
                cn.hongguo.tv.util.DiagLog.log("pick-ok", "num=" + episode.num + " req=" + request
                        + " def=" + track.definition + " urls=" + (track.urls == null ? 0 : track.urls.size()));
                final TrackPicker.Track selected = track;
                final int trackWidth = selected.width, trackHeight = selected.height;
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    currentDefinition = selected.definition;
                    if (qualityBtn != null) qualityBtn.setText(qualityLabel());
                    setStageAspect(trackWidth, trackHeight);
                });
                final boolean[] streamingStarted = {false};
                preparer.prepareStreaming(episode.vid, selected, cancellation,
                        new cn.hongguo.tv.media.StreamingEpisode.Listener() {
                    @Override public void onProgress(String stage, int pct) {
                        if (!"下载中".equals(stage) || pct <= 0 || pct >= 100 || pct % 10 == 0) {
                            cn.hongguo.tv.util.DiagLog.log("progress", "num=" + episode.num + " req=" + request
                                    + " stage=" + stage + " pct=" + pct);
                        }
                        post(request, () -> {
                            if (playbackReady) return;
                            if ("重新连接片源".equals(stage)) statusView.setVisibility(View.VISIBLE);
                            if (statusView.getVisibility() == View.VISIBLE) {
                                statusView.setText("第 " + episode.num + " 集 "
                                        + stage + (pct > 0 && pct < 100 ? " " + pct + "%" : ""));
                            }
                        });
                    }
                    @Override public void onReady(Object source) {
                        streamingStarted[0] = true;
                        cn.hongguo.tv.util.DiagLog.log("stream-ready", "num=" + episode.num + " req=" + request);
                        post(request, () -> startStreamPlayer(source));
                    }
                    @Override public void onDone(File plain) {
                        cn.hongguo.tv.util.DiagLog.log("prepare-done", "num=" + episode.num + " req=" + request
                                + " bytes=" + (plain == null ? -1 : plain.length()));
                        post(request, () -> {
                            if (streamingStarted[0]) {
                                // 流式播放早已开始，这里只是整集下完了；预取已经在 onPrepared 启动过。
                                return;
                            }
                            startPlayer(plain);
                        });
                    }
                    @Override public void onError(String message) {
                        cn.hongguo.tv.util.DiagLog.log("prepare-error", "num=" + episode.num + " req=" + request + " msg=" + message);
                        fail(request, message);
                    }
                }, () -> PhoneTracks.pick(api, episode.vid, qualityCap));
            } catch (Exception error) {
                Log.w(TAG, "准备失败", error);
                cn.hongguo.tv.util.DiagLog.log("play-error", "num=" + episode.num + " req=" + request + " err=" + error);
                fail(request, error.getMessage() == null || error.getMessage().isEmpty()
                        ? "取流失败，请稍后重试" : error.getMessage());
            }
        }, "phone-prepare").start();
        // 看门狗：30 秒还停在「缓冲中…」就走 fail()（自动连播会重试本集 / 跳下一集），不无限等。
        ui.postDelayed(() -> {
            if (request != loadGeneration || player != null) return;
            CharSequence text = statusView.getText();
            if (text != null && (text.toString().contains("缓冲中") || text.toString().contains("正在重试"))) {
                Log.w(TAG, "准备超时，仍然停在缓冲中");
                cn.hongguo.tv.util.DiagLog.log("watchdog", "req=" + request + " num=" + episode.num + " text=" + text);
                fail(request, "加载超时，请重试");
            }
        }, 30000);
    }

    private void startPlayer(File plain) {
        releasePlayer();
        pendingFile = plain;
        if (surfaceReady) attachPlayer();
        else statusView.setText("正在等待画面…");
    }

    private void startStreamPlayer(Object source) {
        releasePlayer();
        pendingFile = null;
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
        try {
            final MediaPlayer mp = new MediaPlayer();
            if (source != null) StreamSource.setDataSource(mp, source);
            else mp.setDataSource(file.getAbsolutePath());
            mp.setSurface(holder.getSurface());
            mp.setOnPreparedListener(media -> {
                if (isFinishing() || isDestroyed()) {
                    media.release();
                    return;
                }
                player = media;
                playbackReady = true;
                prepareRetries = 0;
                cn.hongguo.tv.util.DiagLog.log("prepared", "num=" + currentNum() + " duration=" + media.getDuration());
                // 解码器报的真实尺寸最可靠（模型字段可能缺失），以它为准再校正一次。
                if (media.getVideoWidth() > 0 && media.getVideoHeight() > 0) {
                    setStageAspect(media.getVideoWidth(), media.getVideoHeight());
                }
                long duration = media.getDuration();
                long resume = startFresh ? 0 : PhoneProgress.resumeAt(this, seriesId, currentNum(), duration);
                // 上次停在片尾（3 秒内）就当看完，从头播，别一开播又跳到结尾。
                if (resume > 0 && duration > 0 && resume >= duration - 3000) resume = 0;
                if (resume > 0) media.seekTo((int) resume);
                media.start();
                applySpeed(media);
                statusView.setVisibility(View.GONE);
                setPlayPauseIcon(true);
                seekBar.setMax(media.getDuration());
                setControlsVisible(false);
                tick();
                // 第一帧出来就开始预取下一集：流式集也趁播放时后台下，手动切集才来得及。
                startPrefetch();
                warmSeasons();
            });
            mp.setOnCompletionListener(media -> onEpisodeEnd());
            mp.setOnErrorListener((media, what, extra) -> {
                fail(loadGeneration, "播放失败（" + what + "/" + extra + "），可换一集试试");
                return true;
            });
            player = mp;
            mp.prepareAsync();
            statusView.setText("缓冲中…");
            if (file != null) {
                // 本地文件坏了时 prepareAsync 会一直停在「缓冲中…」：12 秒没起来就删缓存重下一次。
                final File loadingFile = file;
                ui.postDelayed(() -> {
                    if (player != null || pendingFile != loadingFile || isFinishing() || isDestroyed()) return;
                    cn.hongguo.tv.util.DiagLog.log("prepare-timeout", "retries=" + prepareRetries + " file=" + loadingFile.getName());
                    if (++prepareRetries > 2) {
                        statusView.setText("播放器准备超时，请换一集试试");
                        return;
                    }
                    Log.w(TAG, "prepareAsync 超时，删掉缓存重试");
                    releasePlayer();
                    loadingFile.delete();
                    statusView.setText("缓存异常，正在重新下载…");
                    play(index);
                }, 12000);
            }
        } catch (Exception error) {
            Log.w(TAG, "播放器初始化失败", error);
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("播放失败，请重试");
        }
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    /** 点标题弹出剧集信息：封面、集数、热度、简介、标签，顺手带收藏和继续播放。 */
    private void showSeriesInfo() {
        if (seriesId == null || seriesId.isEmpty()) return;
        ui.removeCallbacks(hideControls);
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView scroll = new ScrollView(this);
        LinearLayout panel = PhoneUi.column(this);
        panel.setBackground(PhoneUi.rounded(0xFF191C22, 16, 0xFF2A2E36, this));
        panel.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 14),
                PhoneUi.dp(this, 16), PhoneUi.dp(this, 16));

        LinearLayout head = PhoneUi.row(this);
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(0xFF23262E);
        int coverWidth = PhoneUi.dp(this, 84);
        head.addView(cover, new LinearLayout.LayoutParams(coverWidth, Math.round(coverWidth * 4f / 3f)));
        ImageLoader.load(cover, seriesCover);

        LinearLayout copy = PhoneUi.column(this);
        copy.setPadding(PhoneUi.dp(this, 12), 0, 0, 0);
        TextView name = PhoneUi.title(this, seriesTitle == null ? "" : seriesTitle, 17);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        copy.addView(name);
        StringBuilder meta = new StringBuilder();
        int count = seriesCount > 0 ? seriesCount : episodes.size();
        if (count > 0) meta.append("全 ").append(count).append(" 集");
        if (!seriesHot.isEmpty()) meta.append(meta.length() > 0 ? " · " : "").append(seriesHot);
        if (meta.length() > 0) {
            TextView metaView = PhoneUi.text(this, meta.toString(), 12, PhoneUi.DIM);
            metaView.setPadding(0, PhoneUi.dp(this, 6), 0, 0);
            copy.addView(metaView);
        }
        head.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(head);

        LinearLayout actions = PhoneUi.row(this);
        actions.setPadding(0, PhoneUi.dp(this, 14), 0, 0);
        TextView favorite = PhoneUi.button(this, "☆ 收藏", false);
        favorite.setOnClickListener(v -> {
            dialog.dismiss();
            toggleFavorite();
        });
        actions.addView(favorite, new LinearLayout.LayoutParams(0, -2, 1));
        TextView play = PhoneUi.button(this, "继续播放 第 " + currentNum() + " 集", true);
        play.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(0, -2, 1);
        playLp.leftMargin = PhoneUi.dp(this, 10);
        actions.addView(play, playLp);
        panel.addView(actions);

        if (!seriesCategory.isEmpty()) {
            TextView section = PhoneUi.title(this, "标签", 14);
            section.setPadding(0, PhoneUi.dp(this, 16), 0, PhoneUi.dp(this, 6));
            panel.addView(section);
            LinearLayout tags = PhoneUi.row(this);
            for (String tag : seriesCategory.split("[·,，/]")) {
                String clean = tag.trim();
                if (clean.isEmpty()) continue;
                TextView chip = PhoneUi.text(this, clean, 11, PhoneUi.DIM);
                chip.setBackground(PhoneUi.rounded(0xFF23262E, 10, 0x22FFFFFF, this));
                chip.setPadding(PhoneUi.dp(this, 10), PhoneUi.dp(this, 5),
                        PhoneUi.dp(this, 10), PhoneUi.dp(this, 5));
                LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(-2, -2);
                chipLp.rightMargin = PhoneUi.dp(this, 8);
                tags.addView(chip, chipLp);
            }
            panel.addView(tags);
        }

        TextView introTitle = PhoneUi.title(this, "基本信息", 14);
        introTitle.setPadding(0, PhoneUi.dp(this, 16), 0, PhoneUi.dp(this, 6));
        panel.addView(introTitle);
        final TextView intro = PhoneUi.text(this,
                seriesIntro.isEmpty() ? "暂无简介" : seriesIntro, 12, PhoneUi.DIM);
        intro.setLineSpacing(PhoneUi.dp(this, 3), 1f);
        intro.setMaxLines(4);
        intro.setEllipsize(android.text.TextUtils.TruncateAt.END);
        panel.addView(intro);
        if (seriesIntro.length() > 60) {
            TextView more = PhoneUi.text(this, "展开", 12, PhoneUi.ACCENT);
            more.setPadding(0, PhoneUi.dp(this, 6), 0, 0);
            more.setOnClickListener(v -> {
                boolean expanded = intro.getMaxLines() == Integer.MAX_VALUE;
                intro.setMaxLines(expanded ? 4 : Integer.MAX_VALUE);
                intro.setEllipsize(expanded ? android.text.TextUtils.TruncateAt.END : null);
                more.setText(expanded ? "展开" : "收起");
            });
            panel.addView(more);
        }

        scroll.addView(panel, new ScrollView.LayoutParams(-1, -2));
        dialog.setContentView(scroll);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.55f;
            params.gravity = Gravity.CENTER;
            params.width = Math.round(getResources().getDisplayMetrics().widthPixels * 0.9f);
            params.height = WindowManager.LayoutParams.WRAP_CONTENT;
            window.setAttributes(params);
        }
        dialog.setOnDismissListener(d -> scheduleHide());
    }

    /** 播放页收藏开关：未登录先引导登录，登录后写云端并同步本机。 */
    private void toggleFavorite() {
        if (!Account.load(this).loggedIn()) {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("登录后才能收藏");
            startActivity(new Intent(this, LoginActivity.class));
            return;
        }
        final Api.Series series = new Api.Series();
        series.seriesId = seriesId;
        series.title = seriesTitle == null ? "" : seriesTitle;
        series.cover = seriesCover == null ? "" : seriesCover;
        final boolean wanted = !"★ 已收藏".contentEquals(favoriteBtn.getText());
        favoriteBtn.setEnabled(false);
        LibraryRepository.get(this).favorite(series, wanted, result -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            favoriteBtn.setEnabled(true);
            if (result != null && result.ok()) {
                favoriteBtn.setText(wanted ? "★ 已收藏" : "☆ 收藏");
            } else {
                statusView.setVisibility(View.VISIBLE);
                statusView.setText(result == null || result.error == null || result.error.isEmpty()
                        ? "收藏没成功，稍后再试" : result.error);
            }
        }));
    }

    private int currentNum() {
        return episodes.isEmpty() ? 1 : episodes.get(Math.min(index, episodes.size() - 1)).num;
    }

    private void onEpisodeEnd() {
        saveProgressAtDuration();
        cn.hongguo.tv.util.DiagLog.log("episode-end", "index=" + index + " total=" + episodes.size()
                + " num=" + currentNum() + " sid=" + seriesId);
        if (index + 1 < episodes.size()) {
            automaticAdvance = true;
            play(index + 1);
            return;
        }
        // 本季最后一集：找下一季的第一集接着播（多季剧集）。
        statusView.setVisibility(View.VISIBLE);
        statusView.setText("本季已播完，正在找下一季…");
        setPlayPauseIcon(false);
        new Thread(() -> {
            List<SeasonRepository.Season> found = loadSeasons();
            final List<SeasonRepository.Season> value = found;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                // 先把新查到的季列表装上，再算「当前是第几季」——否则查不到当前季时
                // currentSeasonNumber() 会退回 1，下一页就永远跳到第二季第一集。
                if (value != null && value.size() > 1) {
                    seasons = value;
                    seasonsLoaded = true;
                    seasonIndex = Math.max(1, seasonIndexOf(seriesId));
                }
                int currentNumber = seasonIndexOf(seriesId);
                if (currentNumber <= 0) currentNumber = Math.max(1, seasonIndex);
                SeasonRepository.Season next = null;
                if (value != null) {
                    for (SeasonRepository.Season season : value) {
                        if (season.number <= currentNumber) continue;
                        if (season.series.seriesId.equals(seriesId)) continue;
                        if (next == null || season.number < next.number) next = season;
                    }
                }
                if (next == null) {
                    statusView.setText("已是最后一集");
                    setControlsVisible(true);
                    return;
                }
                cn.hongguo.tv.util.DiagLog.log("next-season", "next=" + (next == null ? "none" : next.number)
                        + " current=" + currentNumber);
                automaticAdvance = true;
                switchSeason(next, 0, true);
            });
        }, "phone-next-season").start();
    }

    /** 播放倍速：写进本机偏好，下一集沿用。 */
    private void cycleSpeed() {
        int next = 0;
        for (int i = 0; i < SPEEDS.length; i++) {
            if (Math.abs(SPEEDS[i] - speed) < 0.01f) {
                next = (i + 1) % SPEEDS.length;
                break;
            }
        }
        speed = SPEEDS[next];
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat("speed", speed).apply();
        if (speedBtn != null) speedBtn.setText(formatSpeed(speed));
        applySpeed(player);
        if (player != null && !player.isPlaying()) {
            // setPlaybackParams 在暂停状态下可能把播放拉起来，这里恢复成暂停。
            player.pause();
            setPlayPauseIcon(false);
        }
    }

    private void applySpeed(MediaPlayer media) {
        if (media == null) return;
        // setPlaybackParams / PlaybackParams 是 Android 6（API 23）才有的。
        if (android.os.Build.VERSION.SDK_INT < 23) return;
        try {
            media.setPlaybackParams(new android.media.PlaybackParams().setSpeed(speed));
        } catch (Exception error) {
            Log.w(TAG, "设置倍速失败", error);
        }
    }

    private static String formatSpeed(float value) {
        if (Math.abs(value - Math.round(value)) < 0.01f) return ((int) value) + "×";
        return String.valueOf(value).replace(".0", "") + "×";
    }

    /** 当前集开始播后，后台把后面 5 集按同一档清晰度预缓存到本地。 */
    private void startPrefetch() {
        if (prefetcher == null) return;
        List<String> ahead = new ArrayList<>();
        // 对齐上游：只预取「下一集」，不再每次对后面 5 集都重新取流（请求量是之前被限流的诱因）。
        for (int i = index + 1; i < episodes.size() && ahead.size() < 1; i++) {
            ahead.add(episodes.get(i).vid);
        }
        cn.hongguo.tv.util.DiagLog.log("prefetch-request", "count=" + ahead.size() + " from=" + index);
        prefetcher.start(ahead, qualityCap);
    }

    private void togglePlayPause() {
        if (player == null) {
            if (pendingFile == null && pendingSource == null) play(index);
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            setPlayPauseIcon(false);
            saveProgress();
            setControlsVisible(true);
        } else {
            player.start();
            applySpeed(player);
            setPlayPauseIcon(true);
            scheduleHide();
        }
    }

    private void tick() {
        ui.postDelayed(() -> {
            if (player == null) return;
            try {
                if (!dragging) {
                    int position = player.getCurrentPosition();
                    seekBar.setProgress(position);
                    timeView.setText(format(position) + " / " + format(player.getDuration()));
                    // 每 10 秒落一次进度：进程被强杀（force-stop / 崩溃）时也不丢当前位置。
                    long now = System.currentTimeMillis();
                    if (now - lastSaveAt > 10000 && position > 0) {
                        lastSaveAt = now;
                        // 播放中的定时落盘只写本机，同步交给 LibraryRepository 合并上传，
                        // 避免每 10 秒就打一轮历史/续播接口。
                        saveProgress(false);
                    }
                }
                ui.postDelayed(this::tick, 500);
            } catch (IllegalStateException ignored) {
                // 播放器已释放。
            }
        }, 500);
    }

    private String currentVid() {
        if (episodes.isEmpty()) return "";
        int at = Math.min(Math.max(index, 0), episodes.size() - 1);
        String vid = episodes.get(at).vid;
        return vid == null ? "" : vid;
    }

    private void saveProgress() {
        saveProgress(true);
    }

    private void saveProgress(boolean flush) {
        if (player == null || episodes.isEmpty()) return;
        try {
            PhoneProgress.save(this, seriesId, seriesTitle, seriesCover, currentVid(), currentNum(),
                    player.getCurrentPosition(), player.getDuration(), flush);
        } catch (IllegalStateException ignored) {
            // 已释放。
        }
    }

    private void saveProgressAtDuration() {
        if (episodes.isEmpty()) return;
        long duration = 0;
        if (player != null) {
            try { duration = player.getDuration(); } catch (IllegalStateException ignored) { }
        }
        PhoneProgress.save(this, seriesId, seriesTitle, seriesCover, currentVid(), currentNum(), Math.max(0, duration - 1000), duration);
    }

    private void releasePlayer() {
        if (player != null) {
            try {
                player.reset();
                player.release();
            } catch (Exception ignored) {
                // 释放失败不影响下一集。
            }
            player = null;
        }
        if (pendingSource != null) {
            Object source = pendingSource;
            pendingSource = null;
            StreamSource.close(source);
        }
    }


    private void fail(int request, String message) {
        if (request != loadGeneration) return;
        cn.hongguo.tv.util.DiagLog.log("fail", "req=" + request + " msg=" + message + " auto=" + autoMode
                + " count=" + autoFailCount + " index=" + index);
        if (autoMode) {
            if (autoFailCount == 0) {
                autoFailCount = 1;
                statusView.setVisibility(View.VISIBLE);
                statusView.setText("网络不稳定，正在重试…");
                ui.postDelayed(() -> {
                    if (request == loadGeneration && !isFinishing()) {
                        automaticAdvance = true;
                        play(index);
                    }
                }, 1200);
                return;
            }
            autoFailCount = 0;
            if (index + 1 < episodes.size()) {
                statusView.setVisibility(View.VISIBLE);
                statusView.setText("这一集暂时取不到，跳到下一集…");
                ui.postDelayed(() -> {
                    if (request == loadGeneration && !isFinishing()) {
                        automaticAdvance = true;
                        play(index + 1);
                    }
                }, 1200);
                return;
            }
        }
        post(request, () -> {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText(message);
            setControlsVisible(true);
        });
    }

    private void post(int request, Runnable action) {
        ui.post(() -> {
            if (isFinishing() || isDestroyed() || request != loadGeneration) return;
            action.run();
        });
    }

    private static String format(long ms) {
        long total = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60);
    }

    // SurfaceHolder.Callback

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (player != null) {
            // 从后台回来：把画面重新挂上（后台时只保留音频）。
            try { player.setSurface(holder.getSurface()); } catch (Exception ignored) { }
        } else if (pendingSource != null) {
            attachStreamPlayer();
        } else if (pendingFile != null) {
            attachPlayer();
        }
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        // 后台/锁屏也可能销毁 Surface：保留播放器（音频继续），回来再挂画面。
        if (player != null) { try { player.setSurface(null); } catch (Exception ignored) { } }
    }
}
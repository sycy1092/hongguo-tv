package cn.hongguo.tv.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.cache.PlayProgress;
import cn.hongguo.tv.media.EpisodePreparer;
import cn.hongguo.tv.media.TrackPicker;
import cn.hongguo.tv.media.SeasonPlaybackCoordinator;
import cn.hongguo.tv.media.PreparationCancellation;
import cn.hongguo.tv.cache.SeasonRepository;

/**
 * 播放页：连续播放 + 进度记忆 + 清晰度切换 + 倍速。
 *
 * 电视遥控器交互：
 *   确定 / 播放暂停 —— 暂停或继续
 *   左 / 右        —— 快退 / 快进 10 秒
 *   上 / 下        —— 上一集 / 下一集
 *   菜单键 / M     —— 清晰度切换（在可选档位间循环）
 *   返回           —— 退出（自动保存进度）
 *
 * 为什么用 MediaPlayer 而不是 ExoPlayer：
 *   包体约束。解密后已是标准 mp4（hvc1 + mp4a），系统解码器够用。
 *   老电视对 H.265 的支持依赖厂商，TrackPicker 已先问过系统解码能力。
 */
public class PlayerActivity extends TvActivity implements SurfaceHolder.Callback {

    private static final String TAG = "HgPlayer";

    public static final String EXTRA_SERIES_ID = "series_id";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_COVER = "cover";
    public static final String EXTRA_EPISODES = "episodes";
    public static final String EXTRA_START_INDEX = "start_index";
    private static final String STATE_IDENTITY = "playback_identity";
    private static final String STATE_POSITION = "start_position_ms";

    private static final int SEEK_MS = 10000;
    /** 进度自动保存间隔。 */
    private static final long SAVE_INTERVAL_MS = 5000;
    /** 可用倍速。 */
    private static final float[] SPEEDS = {0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f};

    /** 倍速可用：Android 6+ 用系统 MediaPlayer，Android 5 用 ExoPlayer（见 createPlayback）。 */
    private static final boolean SPEED_SUPPORTED = true;

    private SurfaceView surface;
    private TextView status;
    private TextView titleView;
    private TextView timeView;
    private TextView qualityView;
    private TextView speedView;
    /** 收藏按钮：显示当前是否已收藏，点击切换。 */
    private TextView favView;
    /** 当前剧是否在云端书架里；未登录或还没查过时为 false。 */
    private volatile boolean favorited;
    private boolean favoriteBusy;
    /** 是否已经成功查过一次书架状态（决定按钮文案能不能信）。 */
    private volatile boolean favoriteKnown;
    /** 系列封面（进度上报用，让手机端历史里也有图）。 */
    private String seriesCover = "";
    private android.widget.SeekBar bar;
    private android.widget.ImageView pauseView, prevView, nextView;
    /** 右上角小进度：左右键调进度时显示，暂停时带暂停图标并常驻。 */
    private LinearLayout seekHud;
    private android.widget.SeekBar seekHudBar;
    private TextView seekHudTime;
    private android.widget.ImageView seekHudPause;
    private LinearLayout overlay;
    /** 工具栏上的可聚焦控件：控制栏隐藏时禁用焦点，展开时恢复。 */
    private final java.util.List<View> toolbarButtons = new java.util.ArrayList<>();

    private TvPlayback player;
    private boolean prepared;
    private boolean surfaceReady;
    private File pendingFile;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private Api api;
    private MediaCache cache;
    private PlayProgress progress;
    private EpisodePreparer preparer;
    /** 账号接口：登录后把进度同步到云端（手机「历史」页能看到）。 */
    private cn.hongguo.tv.account.AccountApi account;
    /** 云端已知的最新集号；0 表示还没读过。 */
    private volatile int cloudEpisode;
    /** 上一次上报的「集号|位置」，避免每个 tick 都打一次网络。 */
    private String lastReported = "";

    private String seriesId;
    private String seriesTitle;
    private final List<Ep> episodes = new ArrayList<>();
    private int index;
    private volatile int loadGeneration;
    private cn.hongguo.tv.cache.LibraryRepository library;
    private String playbackOwner;
    private long requestedStartPosition=-1;
    private boolean forceFlush;
    private boolean autoplay=true;
    private boolean foreground;
    private android.app.AlertDialog playbackMenu;
    private android.app.AlertDialog episodePicker;
    private android.app.AlertDialog qualityPicker;
    private android.app.AlertDialog speedPicker;
    private SeasonRepository.Overview seasonOverview;
    /** 选集面板里正在预览的另一季（null = 当前播放季）。 */
    private SeasonRepository.Season pickerSeason;
    private List<Ep> pickerEpisodes;
    private final SeasonPlaybackCoordinator seasonPlayback = new SeasonPlaybackCoordinator();
    /** EpisodePreparer writes fixed cache files; serialize preparation without another decoder. */
    private static final Object preparationLock = new Object();
    private PreparationCancellation episodePreparation, seasonPreparation;
    /** 下一集的预取任务：只下载解密到缓存文件，真正切集时直接接管同一份任务。 */
    private EpisodeLoad nextEpisodeLoad, activeEpisodeLoad;
    private static final class EpisodeLoad {
        final String series, identity, vid;
        final int episodeIndex, number, cap;
        final PreparationCancellation cancellation = new PreparationCancellation();
        File file;
        String definition = "";
        int request;
        EpisodeLoad(String series, String identity, Ep episode, int index, int cap) {
            this.series=series;this.identity=identity;this.vid=episode.vid;
            this.number=episode.num;this.episodeIndex=index;this.cap=cap;
        }
    }
    private boolean overviewBusy, nextPreparing, switchingSeason;
    private String overviewError = "", nextError = "";
    private SeasonTarget nextTarget;
    private SeasonRepository.Season retrySeason;
    private String playbackIdentity;
    private int favoriteGeneration;
    private boolean userPaused, seeking, armAfterSeekAdvance;
    private boolean playbackWanted = true;
    private int seekSettledPosition;

    private static final class SeasonTarget {
        SeasonRepository.Season season;
        List<Ep> episodes;
        File file;
        String definition;
        int cap, firstIndex;
    }


    /** 当前清晰度上限，用于切换。 */
    private int capIndex;
    /** Test-visible playback state; harmless in production. */
    volatile int playbackPositionProbe;
    volatile int playbackDurationProbe;
    volatile String playbackStatusProbe = "";
    private static final int[] CAPS = {1080, 720, 540, 480, 360};
    private static final String[] CAP_NAMES = {"1080p", "720p", "540p", "480p", "360p"};
    /** 当前倍速下标。 */
    private int speedIndex;

    /** 实际选中的清晰度名（TrackPicker 可能因设备能力降档）。 */
    private String actualDefinition = "";

    private final Runnable saveTick = new Runnable() {
        @Override
        public void run() {
            if (!foreground || isFinishing() || isDestroyed()) return;
            saveProgress();
            ui.postDelayed(this, SAVE_INTERVAL_MS);
        }
    };

    private static final class Ep {
        String vid;
        int num;
        String title;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String identity = cn.hongguo.tv.account.Account.load(this).sessionIdentity();
        if (savedInstanceState != null && savedInstanceState.containsKey(EXTRA_SERIES_ID)) {
            if (!identity.equals(savedInstanceState.getString(STATE_IDENTITY, ""))) { finish(); return; }
            restorePlaybackIntent(savedInstanceState);
        }
        String intentIdentity = getIntent().getStringExtra(STATE_IDENTITY);
        if (intentIdentity != null && !identity.equals(intentIdentity)) { finish(); return; }
        getIntent().putExtra(STATE_IDENTITY, identity);
        cn.hongguo.tv.sign.RequestSigner.bind(this);
        seriesId = getIntent().getStringExtra(EXTRA_SERIES_ID);
        seriesTitle = getIntent().getStringExtra(EXTRA_TITLE);
        seriesCover = getIntent().getStringExtra(EXTRA_COVER);
        if (seriesCover == null) {
            seriesCover = "";
        }
        parseEpisodes(getIntent().getStringExtra(EXTRA_EPISODES));
        if (episodes.isEmpty()) {
            finish();
            return;
        }

        api = new Api(this);
        cache = new MediaCache(this);
        progress = new PlayProgress(this);
        library = cn.hongguo.tv.cache.LibraryRepository.get(this);
        playbackOwner = library.owner();
        playbackIdentity = cn.hongguo.tv.account.Account.load(this).sessionIdentity();
        seasonPlayback.enter(seriesId, playbackIdentity);
        requestedStartPosition = getIntent().getLongExtra("start_position_ms",-1);
        autoplay = getPreferences(0).getBoolean("autoplay",true);
        capIndex = Math.max(0,Math.min(CAPS.length-1,getPreferences(0).getInt("quality",0)));
        speedIndex = Math.max(0,Math.min(SPEEDS.length-1,getPreferences(0).getInt("speed",0)));
        preparer = new EpisodePreparer(cache);
        account = new cn.hongguo.tv.account.AccountApi(this);
        // 沿用上次选的画面比例模式
        aspectMode = progress.aspectMode();
        if (savedInstanceState != null && savedInstanceState.containsKey(EXTRA_SERIES_ID)) {
            capIndex = Math.max(0, Math.min(CAPS.length - 1, savedInstanceState.getInt("player_quality", capIndex)));
            speedIndex = Math.max(0, Math.min(SPEEDS.length - 1, savedInstanceState.getInt("player_speed", speedIndex)));
            aspectMode = Math.max(0, Math.min(MODE_NAMES.length - 1, savedInstanceState.getInt("player_aspect", aspectMode)));
            autoplay = savedInstanceState.getBoolean("player_autoplay", autoplay);
            playbackWanted = savedInstanceState.getBoolean("player_wanted", true);
        }

        buildUi();

        // 续播：优先用 Intent 指定的集，否则用记忆里的集
        int start = getIntent().getIntExtra(EXTRA_START_INDEX, -1);
        if (start < 0) {
            start = indexOfEpisode(progress.episode(seriesId));
        }
        index = Math.max(0, Math.min(start, episodes.size() - 1));
        // 后台读一次云端最新集号，用于进度合并保护（不阻塞播放）
        library.uploadPending();
        // 后台查一次收藏状态（未登录会立刻返回，不发请求）
        loadFavoriteState();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // Surface 包一层裁剪容器：「填充」模式下 Surface 会比屏幕大，
        // 不裁剪会溢出到别的界面之上。clipChildren 让超出部分被切掉，
        // 这正是「填充」想要的视觉效果（放大后裁边）。
        FrameLayout videoBox = new FrameLayout(this);
        videoBox.setClipChildren(true);
        videoBox.setClipToPadding(true);

        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        videoBox.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(videoBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 控制层放在**底部**。
        //
        // 为什么在下面：竖屏短剧的画面居中、上下都有黑边，信息放顶部会
        // 压在画面上方的大片黑边里，离画面太远看着散。放底部是播放器
        // 的通行做法（进度条本来就在底部，标题紧贴它更自然）。
        //
        // 外层用 FrameLayout 让内容贴底；内层 LinearLayout 排内容。
        FrameLayout bottomBar = new FrameLayout(this);
        // 不要给控制栏加渐变背景。
        //
        // 早先用黑色渐变「保证文字可读」，但它会永久压暗画面底部 ——
        // 控制栏淡出后那层渐变还在（alpha 动画作用在 overlay 上，
        // bottomBar 的背景不受影响），观感很差。
        // 现在只在控制栏实际显示时给 overlay 一个半透明底，
        // 隐藏后画面上不留任何遮挡。
        bottomBar.setBackgroundColor(Color.TRANSPARENT);

        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        // 半透明底只挂在 overlay 上，跟着 alpha 动画一起淡出。
        // 这样文字在亮画面上可读，而控制栏隐藏后画面完全不被遮挡。
        GradientDrawable ovBg = new GradientDrawable();
        ovBg.setColor(0xD00D1523);
        overlay.setBackground(ovBg);
        // 安全边距：电视 overscan 会裁边，信息必须留在 5%（约 48dp）以内。
        // 控制栏高度整体压紧（原来 436px，至少砍掉三分之一）。
        overlay.setPadding(dp(48), dp(6), dp(48), dp(8));
        FrameLayout.LayoutParams ovlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ovlp.gravity = Gravity.BOTTOM;
        bottomBar.addView(overlay, ovlp);

        // 剧名/季数/集数：屏幕左上角，和控制栏一起显示/隐藏。
        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(22);
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setPadding(dp(16), dp(10), dp(16), dp(10));
        titleView.setBackground(TvFocus.round(this, 10, 0xB30D1523, 0, 0));
        titleView.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.8f));

        // 状态 + 时间 + 清晰度 放同一行，横向排列更紧凑
        LinearLayout infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        infoRow.setPadding(0, dp(2), 0, dp(2));

        status = new TextView(this);
        status.setTextColor(0xFFCCCCCC);
        status.setTextSize(14);
        infoRow.addView(status);

        timeView = new TextView(this);
        timeView.setTextColor(0xFFAAAAAA);
        timeView.setTextSize(14);
        timeView.setPadding(dp(16), 0, 0, 0);
        infoRow.addView(timeView);

        // 遥控器操作栏：上一集 / 播放暂停 / 下一集 用图标，其它用文字；
        // 进度条不可选（纯展示），左右键随时快进/快退，上下键在按钮间选。
        overlay.addView(infoRow);

        // 进度条只是展示，不参与焦点选择（不能像按钮那样被选中）；
        // 快进/快退直接用遥控器左右键：任何状态下每次 10 秒（见 onKeyDown）。
        bar = new android.widget.SeekBar(this);
        bar.setMax(1000);
        bar.setFocusable(false);
        bar.setFocusableInTouchMode(false);
        bar.setClickable(false);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(TvUi.ACCENT));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF304159));
        bar.setThumbTintList(android.content.res.ColorStateList.valueOf(TvUi.ACCENT));
        bar.setPadding(dp(12), 0, dp(12), 0);
        overlay.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(32)));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(2), 0, dp(2));
        prevView = TvUi.iconButton(this, cn.hongguo.tv.R.drawable.ic_skip_previous, "上一集", this::playPrevious);
        addToolbarButton(actions, prevView);
        pauseView = TvUi.iconButton(this, cn.hongguo.tv.R.drawable.ic_pause, "暂停", this::togglePause);
        addToolbarButton(actions, pauseView);
        nextView = TvUi.iconButton(this, cn.hongguo.tv.R.drawable.ic_skip_next, "下一集", this::playNext);
        addToolbarButton(actions, nextView);
        qualityView = TvUi.button(this, "清晰度", false, this::showQualityPicker);
        addToolbarButton(actions, qualityView);
        speedView = TvUi.button(this, "倍速", false, () -> {
            if (SPEED_SUPPORTED) {
                showSpeedPicker();
            } else {
                setStatus("当前盒子（Android 5）不支持倍速，Android 6 及以上可用");
                showOverlay();
            }
        });
        addToolbarButton(actions, speedView);
        TextView episodeView = TvUi.button(this, "选集", false, this::showEpisodePicker);
        addToolbarButton(actions, episodeView);
        favView = TvUi.button(this, "追剧", false, this::toggleFavorite);
        addToolbarButton(actions, favView);
        updateQualityLabel();
        updateSpeedLabel();
        updateFavoriteLabel();
        overlay.addView(actions);

        TextView hint=TvUi.text(this,"确定  暂停/播放    左右  快进退    下  控制栏    返回  收起",13,TvUi.DIM);
        hint.setPadding(0,dp(2),0,0);overlay.addView(hint);
        setToolbarFocusable(false);

        // bottomBar 自己必须贴底。
        //
        // 早先只给内部的 overlay 设了 gravity=BOTTOM，但 bottomBar 本身
        // 是 WRAP_CONTENT 且没设 gravity，FrameLayout 默认把它放顶部 ——
        // 结果整块控制栏跑到屏幕上方，还压了一条黑渐变在画面上。
        // 外层 LayoutParams 的 gravity 才是决定位置的那个。
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.BOTTOM;
        root.addView(bottomBar, barLp);
        FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.gravity = Gravity.TOP | Gravity.START;
        titleLp.setMargins(dp(48), dp(24), dp(48), 0);
        root.addView(titleView, titleLp);

        // 右上角小进度：左右键快进/快退时显示「小进度条 + 时间」；
        // 暂停时再加上暂停/播放图标并常驻，播放时隐藏。
        seekHud = new LinearLayout(this);
        seekHud.setOrientation(LinearLayout.HORIZONTAL);
        seekHud.setGravity(Gravity.CENTER_VERTICAL);
        seekHud.setPadding(dp(14), dp(8), dp(14), dp(8));
        seekHud.setBackground(TvFocus.round(this, 10, 0xB30D1523, 0, 0));
        seekHudBar = new android.widget.SeekBar(this);
        seekHudBar.setMax(1000);
        seekHudBar.setFocusable(false);
        seekHudBar.setFocusableInTouchMode(false);
        seekHudBar.setClickable(false);
        seekHudBar.setProgressTintList(android.content.res.ColorStateList.valueOf(TvUi.ACCENT));
        seekHudBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF304159));
        seekHudBar.setThumbTintList(android.content.res.ColorStateList.valueOf(TvUi.ACCENT));
        seekHudBar.setPadding(dp(6), dp(6), dp(6), dp(6));
        seekHud.addView(seekHudBar, new LinearLayout.LayoutParams(dp(190), ViewGroup.LayoutParams.WRAP_CONTENT));
        seekHudTime = TvUi.text(this, "0:00 / 0:00", 14, TvUi.TEXT);
        seekHudTime.setPadding(dp(12), 0, 0, 0);
        seekHud.addView(seekHudTime);
        seekHudPause = new android.widget.ImageView(this);
        seekHudPause.setImageResource(cn.hongguo.tv.R.drawable.ic_play);
        seekHudPause.setPadding(dp(12), 0, 0, 0);
        seekHud.addView(seekHudPause, new LinearLayout.LayoutParams(dp(26), dp(26)));
        seekHud.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hudLp.gravity = Gravity.TOP | Gravity.END;
        hudLp.setMargins(0, dp(24), dp(48), 0);
        root.addView(seekHud, hudLp);

        setContentView(root);
    }

    // ------------------------------------------------------------ 播放控制

    private void play(int i) {
        if (!playbackUiActive() || i < 0 || i >= episodes.size()) {
            return;
        }
        // 切集前先存当前进度，否则切走后进度丢失
        flushProgress();
        cancelEpisodePreparation();
        cancelSeasonWork();
        nextError = "";
        retrySeason = null;
        EpisodeLoad warm = nextEpisodeLoad;
        if (!matches(warm, i)) { cancelNextEpisode(); warm = null; }
        else nextEpisodeLoad = null;
        if (i != index) {
            // 换集一律从头播：不把上一集的续播位置带过来。
            requestedStartPosition = 0;
            // 换集把焦点从控制栏收回：左右键恢复快进/快退，按确定可重新展开控制栏。
            if (getCurrentFocus() != null) getCurrentFocus().clearFocus();
            setToolbarFocusable(false);
        }
        index = i;
        Ep ep = episodes.get(i);
        final int request = ++loadGeneration;
        // 下载/解密期间保留上一集最后一帧，等新文件就绪再交接，避免切集黑屏。
        // 上面已经按旧集号存过进度，这里把 prepared 置 false，防止后续写错集号。
        if (player != null && prepared) { try { player.pause(); } catch (IllegalStateException ignored) { } }
        prepared = false; pendingFile = null;
        ui.removeCallbacks(ticker); ui.removeCallbacks(hideOverlay);
        setStatus("第 " + ep.num + " 集 准备中…");
        updateTitleText();
        hideSeekHudNow();
        bar.setProgress(0); timeView.setText("");
        final EpisodeLoad job = warm != null ? warm : new EpisodeLoad(seriesId, playbackIdentity, ep, i, CAPS[capIndex]);
        job.request = request; activeEpisodeLoad = job; episodePreparation = job.cancellation;
        if (job.file != null && job.file.isFile() && job.file.length() > 0) acceptEpisode(job);
        else if (warm == null || job.file != null) loadEpisode(job);
        checkSeasonTail();
    }

    private boolean matches(EpisodeLoad job, int selected) {
        return job != null && !job.cancellation.cancelled() && selected >= 0 && selected < episodes.size()
                && job.series.equals(seriesId) && job.identity.equals(playbackIdentity)
                && job.cap == CAPS[capIndex] && job.episodeIndex == selected && job.vid.equals(episodes.get(selected).vid);
    }

    private boolean ownsEpisode(EpisodeLoad job) {
        return playbackUiActive() && foreground && samePlaybackAccount()
                && !job.cancellation.cancelled() && job.series.equals(seriesId) && job.identity.equals(playbackIdentity)
                && job.cap == CAPS[capIndex] && (nextEpisodeLoad == job || activeEpisodeLoad == job);
    }

    private void acceptEpisode(EpisodeLoad job) {
        if (!ownsEpisode(job) || activeEpisodeLoad != job || job.request != loadGeneration || index != job.episodeIndex) return;
        activeEpisodeLoad = null; episodePreparation = null;
        actualDefinition = job.definition; updateQualityLabel();
        startPlayback(job.file, job.number);
    }

    /** 取流：真实 App 签名通道优先，轨道不可解时按 PC 客户端方式重取兼容轨道。 */
    protected TrackPicker.Track episodeTrack(String vid, int cap) throws Exception {
        JSONObject model = Api.findVideoModel(api.videoModel(vid), vid);
        if (model == null) throw new java.io.IOException("取流失败");
        try {
            return TrackPicker.pickLenient(model, cap);
        } catch (TrackPicker.NoDecodableTrackException noTrack) {
            Log.i(TAG, "App 轨道不可解，按 PC 客户端方式重取兼容轨道");
            JSONObject compatible = api.compatibleVideoModel(model, vid);
            JSONObject fallback = compatible == null ? null : Api.findVideoModel(compatible, vid);
            if (fallback == null) fallback = compatible;
            if (fallback == null) throw noTrack;
            return TrackPicker.pickLenient(fallback, cap);
        }
    }

    private void loadEpisode(EpisodeLoad job) {
        new Thread(() -> {
            try {
                job.cancellation.bindWorker();
                final TrackPicker.Track selected = episodeTrack(job.vid, job.cap);
                Log.i(TAG, "第 " + job.number + " 集 选中 " + selected);
                final String[] definition = {selected.definition};
                job.cancellation.check();
                synchronized (preparationLock) {
                    job.cancellation.check();
                    preparer.prepare(job.vid, selected, job.cancellation, new EpisodePreparer.Listener() {
                        @Override public void onProgress(String stage, int pct) {
                            ui.post(() -> {
                                if (ownsEpisode(job) && activeEpisodeLoad == job && job.request == loadGeneration)
                                    setStatus("第 " + job.number + " 集 " + stage + (pct > 0 && pct < 100 ? " " + pct + "%" : ""));
                            });
                        }
                        @Override public void onDone(File file) {
                            ui.post(() -> {
                                if (!ownsEpisode(job)) return;
                                job.file = file; job.definition = definition[0];
                                acceptEpisode(job);
                            });
                        }
                        @Override public void onError(String message) { episodeFailed(job, message); }
                    }, () -> { TrackPicker.Track fresh = episodeTrack(job.vid, job.cap); definition[0] = fresh.definition; return fresh; });
                }
            } catch (Throwable failure) {
                if (!job.cancellation.cancelled()) {
                    Log.e(TAG, "取流异常", failure);
                    String message = failure.getMessage();
                    episodeFailed(job, message == null || message.isEmpty() ? "取流失败，请稍后重试" : message);
                }
            } finally { job.cancellation.finished(); }
        }, job.request == 0 ? "episode-prefetch" : "episode-load").start();
    }

    private void episodeFailed(EpisodeLoad job, String message) {
        ui.post(() -> {
            if (!ownsEpisode(job)) return;
            if (nextEpisodeLoad == job) nextEpisodeLoad = null;
            if (activeEpisodeLoad == job && job.request == loadGeneration) {
                activeEpisodeLoad = null; episodePreparation = null; fail(message);
            }
        });
    }

    /** 当前集就绪后，后台把下一集取流、下载、解密好，切集时不再等待。 */
    private void preloadNextEpisode() {
        if (!foreground || !prepared || activeEpisodeLoad != null || !playbackUiActive() || !samePlaybackAccount()
                || index + 1 >= episodes.size()) return;
        if (matches(nextEpisodeLoad, index + 1)) return;
        cancelNextEpisode();
        EpisodeLoad job = new EpisodeLoad(seriesId, playbackIdentity, episodes.get(index + 1), index + 1, CAPS[capIndex]);
        nextEpisodeLoad = job; loadEpisode(job);
    }

    private void cancelNextEpisode() {
        if (nextEpisodeLoad != null) { nextEpisodeLoad.cancellation.cancel(); nextEpisodeLoad = null; }
    }

    /** Check lifetime and request generation together on the same thread that owns the views. */
    private void postLoad(int request, Runnable action) {
        ui.post(() -> {
            if (request == loadGeneration && playbackUiActive() && foreground && samePlaybackAccount()) action.run();
        });
    }

    private boolean playbackUiActive() {
        return status != null && !isFinishing() && !isDestroyed();
    }

    private boolean currentPlayer(TvPlayback candidate, int request) {
        return candidate == player && request == loadGeneration && playbackUiActive()
                && foreground && samePlaybackAccount();
    }

    /** Android 5 用 ExoPlayer（可倍速），Android 6+ 沿用系统 MediaPlayer。 */
    private TvPlayback createPlayback() {
        if (android.os.Build.VERSION.SDK_INT < 23) return new ExoPlayback(this);
        return new MediaPlayback();
    }

    private void startPlayback(File f, int epNum) {
        if (!playbackUiActive() || !foreground || !samePlaybackAccount()) return;
        if (!surfaceReady) {
            pendingFile = f;
            return;
        }
        releasePlayer();
        final int request = loadGeneration;
        try {
            final TvPlayback pb = createPlayback();
            player = pb;
            pb.setSource(surface, f);
            pb.setCallback(new TvPlayback.Callback() {
                @Override public void onVideoSize(int w, int h) {
                    if (!currentPlayer(pb, request)) return;
                    // 按视频真实宽高比调整 Surface，不做拉伸。
                    // 竖屏短剧的素材是 1080x1920，按真实宽高定 Surface 才能铺满屏幕高度。
                    applyAspect(w, h);
                }

                @Override public void onPrepared() {
                    if (!currentPlayer(pb, request)) return;
                    prepared = true;
                    // 续播：同一集重进时回到上次位置
                    long dur = pb.getDuration();
                    long at = resumeTarget(epNum, dur);
                    if (at > 0) {
                        pb.seekTo((int) at);
                    }
                    applySpeed();
                    // 这一集如果只有别的清晰度，明确说一声；按钮上仍显示用户选的档位。
                    String qualityNote = actualDefinition != null && !actualDefinition.isEmpty()
                            && !actualDefinition.equalsIgnoreCase(CAP_NAMES[capIndex])
                            ? "（本集用 " + actualDefinition + "）" : "";
                    setStatus("播放中" + (at > 0 ? "（续播）" : "") + qualityNote);
                    userPaused = !playbackWanted;
                    seeking = false;
                    armAfterSeekAdvance = false;
                    if (!userPaused) {
                        seasonPlayback.armCompletion();
                        if (foreground) pb.start();
                        hideSeekHudNow();
                    } else {
                        setStatus("已暂停");
                        showSeekHud(true);
                    }
                    startTicker();
                    scheduleHideOverlay();
                    preloadNextEpisode();
                    checkSeasonTail();
                }

                @Override public void onCompletion() {
                    if (!currentPlayer(pb, request) || !seasonPlayback.completionArmed()
                            || userPaused || seeking || !completedNearEnd()) return;
                    flushProgress();
                    if (!foreground || switchingSeason) return;
                    if (autoplay && index + 1 < episodes.size()) {
                        requestedStartPosition = 0;
                        play(index + 1);
                    } else if (autoplay) {
                        seasonPlayback.completed();
                        continueAtSeasonEnd();
                    } else {
                        setStatus(autoplay ? "已是最后一集" : "本集播放完毕");
                        showOverlay();
                    }
                }

                @Override public void onSeekComplete() {
                    if (!currentPlayer(pb, request) || !seeking) return;
                    seeking = false;
                    seekSettledPosition = pb.getCurrentPosition();
                    armAfterSeekAdvance = !userPaused;
                    if (armAfterSeekAdvance) ui.postDelayed(armSeekCompletion, 100);
                    checkSeasonTail();
                }

                @Override public void onError(String message) {
                    if (!currentPlayer(pb, request)) return;
                    Log.e(TAG, "播放错误 " + message);
                    fail("播放失败（" + message + "）");
                }
            });
            pb.prepare();
        } catch (Throwable e) {
            Log.e(TAG, "起播异常", e);
            fail("无法播放：" + e.getMessage());
        }
    }

    private boolean completedNearEnd() {
        try {
            int duration = player.getDuration();
            return duration > 0 && player.getCurrentPosition() >= Math.max(0, duration - 750);
        } catch (Throwable error) { return false; }
    }

    /**
     * 画面比例模式。
     *
     * 为什么需要手动切换：
     *   红果上游把竖屏素材（9:16）装进 16:9 容器再返回，MediaPlayer 上报的
     *   宽高是 1920x1080，但画面内容只占中间一条竖条。这种「容器比例 ≠
     *   内容比例」的情况，靠 API 拿不到真实内容比例，只能让用户选。
     *
     * 三种模式覆盖所有场景：
     *   适应（FIT）  —— 保持比例完整显示，可能有黑边。默认。
     *   填充（FILL） —— 铺满屏幕，超出部分裁掉。竖屏素材选这个才铺满。
     *   拉伸（STRETCH）—— 变形铺满。画面有人脸时不建议，但有些用户偏好。
     */
    private static final int MODE_FIT = 0;
    private static final int MODE_FILL = 1;
    private static final int MODE_STRETCH = 2;
    private static final String[] MODE_NAMES = {"适应", "填充", "拉伸"};

    private int aspectMode = MODE_FIT;
    private int lastVideoW;
    private int lastVideoH;

    /**
     * 按视频宽高比 + 当前模式设置 Surface 尺寸。
     *
     * 用 CENTER 定位而不是拉伸：拉伸会让人脸变形，竖屏短剧里特别明显。
     */
    private void applyAspect(int videoW, int videoH) {
        if (videoW <= 0 || videoH <= 0) {
            return;
        }
        lastVideoW = videoW;
        lastVideoH = videoH;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        float videoRatio = (float) videoW / videoH;
        float screenRatio = (float) screenW / screenH;

        int w;
        int h;
        switch (aspectMode) {
            case MODE_FILL:
                // 铺满：取能覆盖屏幕的最大尺寸，超出部分由父容器裁掉
                if (videoRatio > screenRatio) {
                    h = screenH;
                    w = (int) (screenH * videoRatio);
                } else {
                    w = screenW;
                    h = (int) (screenW / videoRatio);
                }
                break;
            case MODE_STRETCH:
                w = screenW;
                h = screenH;
                break;
            case MODE_FIT:
            default:
                // 适应：完整显示，不裁不拉
                if (videoRatio > screenRatio) {
                    w = screenW;
                    h = (int) (screenW / videoRatio);
                } else {
                    h = screenH;
                    w = (int) (screenH * videoRatio);
                }
                break;
        }
        Log.i(TAG, "画面 " + videoW + "x" + videoH + " 模式=" + MODE_NAMES[aspectMode]
                + " -> surface " + w + "x" + h);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = Gravity.CENTER;
        surface.setLayoutParams(lp);
    }

    /** 切换画面比例模式。选择会记住，下次播放自动沿用。 */
    private void cycleAspect() {
        aspectMode = (aspectMode + 1) % MODE_NAMES.length;
        progress.saveAspectMode(aspectMode);
        if (lastVideoW > 0) {
            applyAspect(lastVideoW, lastVideoH);
        }
        setStatus("画面：" + MODE_NAMES[aspectMode]);
    }

    /** 计算续播起点。duration 未知时按 0 处理。 */
    private long resumeTarget(int epNum, long durationMs) {
        if(requestedStartPosition>=0){long at=requestedStartPosition;requestedStartPosition=-1;return durationMs>0?Math.min(at,Math.max(0,durationMs-300)):at;}
        return progress.resumeAt(seriesId, epNum, durationMs);
    }

    /** 进度条刷新。 */
    private void startTicker() {
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (player != null && prepared) {
                try {
                    int pos = player.getCurrentPosition();
                    int dur = player.getDuration();
                    // 盒子的 MediaPlayer 在起播/切集瞬间偶尔返回 Integer.MAX_VALUE，
                    // 直接格式化会显示成「35791:23 / 1:10」。
                    if (dur > 0) pos = Math.max(0, Math.min(pos, dur));
                    playbackPositionProbe = pos;
                    playbackDurationProbe = dur;
                    if (armAfterSeekAdvance && !userPaused && player.isPlaying()
                            && pos > seekSettledPosition + 100) {
                        armAfterSeekAdvance = false;
                        seasonPlayback.armCompletion();
                    }
                    if (dur > 0) {
                        bar.setProgress((int) (pos * 1000L / dur));
                        // Android 5 没有倍速能力，别再显示一个并未生效的「0.75×」。
                        timeView.setText(SPEED_SUPPORTED
                                ? String.format(Locale.US, "%s / %s  %s×", fmt(pos), fmt(dur), trimSpeed())
                                : String.format(Locale.US, "%s / %s", fmt(pos), fmt(dur)));
                    }
                    if (pauseView != null) updatePlayPauseIcon(!userPaused);
                    if (seekHud != null && seekHud.getVisibility() == View.VISIBLE) updateSeekHud(-1);
                } catch (Throwable ignored) {
                }
                ui.postDelayed(this, 1000);
            }
        }
    };

    private final Runnable armSeekCompletion = new Runnable() {
        @Override public void run() {
            if (!armAfterSeekAdvance || !foreground || userPaused || seeking || !prepared
                    || player == null || !samePlaybackAccount()) return;
            try {
                if (!player.isPlaying()) return;
                if (player.getCurrentPosition() > seekSettledPosition + 100) {
                    armAfterSeekAdvance = false;
                    seasonPlayback.armCompletion();
                } else ui.postDelayed(this, 100);
            } catch (IllegalStateException ignored) { }
        }
    };

    private static String fmt(int ms) {
        int s = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private String trimSpeed() {
        float f = SPEEDS[speedIndex];
        return f == Math.round(f) ? String.valueOf((int) f)
                : String.valueOf(f).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    /** 应用当前倍速。低于 Android 6 没有 setPlaybackParams，直接跳过。 */
    private void applySpeed() {
        if (player == null || !prepared) {
            return;
        }
        try {
            player.setSpeed(SPEEDS[speedIndex]);
        } catch (Throwable e) {
            Log.w(TAG, "倍速设置失败", e);
        }
    }

    private void saveProgress() {
        if(player==null||!prepared||library==null||!samePlaybackAccount())return;
        try {
            cn.hongguo.tv.cache.WatchRecord r=new cn.hongguo.tv.cache.WatchRecord();
            r.seriesId=seriesId;r.title=seriesTitle==null?"":seriesTitle;r.cover=seriesCover;
            r.episode=episodes.get(index).num;r.vid=episodes.get(index).vid;r.total=episodes.size();
            r.position=Math.max(0,player.getCurrentPosition());r.duration=Math.max(0,player.getDuration());r.watchedAt=System.currentTimeMillis();
            library.save(r,forceFlush);
        }catch(RuntimeException e){Log.w(TAG,"本机观看位置保存失败",e);}
    }

    private void flushProgress(){forceFlush=true;try{saveProgress();}finally{forceFlush=false;}}

    private boolean samePlaybackAccount() {
        return library != null && playbackOwner != null && playbackOwner.equals(library.owner())
                && playbackIdentity.equals(cn.hongguo.tv.account.Account.load(this).sessionIdentity());
    }

    private boolean currentSeasonWork(SeasonPlaybackCoordinator.Ticket ticket) {
        return playbackUiActive() && samePlaybackAccount()
                && seasonPlayback.accepts(ticket, seriesId, playbackIdentity, foreground);
    }

    /** Do not retain an automatic jump across pause, seek, episode choice or another season choice. */
    private void cancelSeasonWork() {
        seasonPlayback.cancel();
        if (seasonPreparation != null) { seasonPreparation.cancel(); seasonPreparation = null; }
        seeking = false;
        armAfterSeekAdvance = false;
        ui.removeCallbacks(armSeekCompletion);
        overviewBusy = false;
        nextPreparing = false;
        switchingSeason = false;
    }

    private void cancelEpisodePreparation() {
        activeEpisodeLoad = null;
        if (episodePreparation != null) { episodePreparation.cancel(); episodePreparation = null; }
    }

    private void checkSeasonTail() {
        if (foreground && !episodes.isEmpty() && index >= Math.max(0, episodes.size() - 3))
            loadSeasonOverview();
    }

    private void loadSeasonOverview() {
        if (!foreground || !playbackUiActive() || !samePlaybackAccount()) return;
        if (seasonOverview != null && seriesId.equals(seasonOverview.seriesId)) {
            prepareNextSeason();
            return;
        }
        if (overviewBusy) return;
        overviewBusy = true;
        overviewError = "";
        final SeasonPlaybackCoordinator.Ticket ticket = seasonPlayback.ticket();
        final String seasonTitle = seriesTitle == null ? "" : seriesTitle;
        final String seasonCover = seriesCover == null ? "" : seriesCover;
        final int currentEpisodes = episodes.size();
        new Thread(() -> {
            try {
                // 季列表固定读官方「系列剧」单元（桌面版 season_cell、手机版 SeasonCell
                // 是同一个接口 /reading/bookapi/plan/v），不按标题去搜索结果里拼；
                // 没有这个单元就按单季处理。
                SeasonRepository.Overview fetched = cn.hongguo.tv.cache.SeasonCell.overview(
                        api, ticket.seriesId, seasonTitle, seasonCover, currentEpisodes);
                final SeasonRepository.Overview result = fetched;
                ui.post(() -> {
                    if (!currentSeasonWork(ticket)) return;
                    overviewBusy = false;
                    seasonOverview = result;
                    updateTitleText();
                    // 选集面板开着时季列表才回来：刷新面板，把季 tab 显示出来。
                    refreshEpisodePicker();
                    prepareNextSeason();
                    if (seasonPlayback.ended()) continueAtSeasonEnd();
                });
            } catch (Exception error) {
                ui.post(() -> {
                    if (!currentSeasonWork(ticket)) return;
                    overviewBusy = false;
                    overviewError = "暂时读取不到季信息，请重试";
                    if (seasonPlayback.ended()) {
                        setStatus(overviewError);
                        showOverlay();
                    }
                });
            }
        }, "season-overview").start();
    }

    private void prepareNextSeason() {
        if (!foreground || !prepared || switchingSeason || episodes.isEmpty() || index != episodes.size() - 1
                || seasonOverview == null || seasonOverview.next == null || nextPreparing
                || !nextError.isEmpty()) return;
        SeasonRepository.Season next = seasonOverview.next;
        if (nextTarget != null && nextTarget.cap == CAPS[capIndex]
                && next.series.seriesId.equals(nextTarget.season.series.seriesId)) return;
        nextPreparing = true;
        final SeasonPlaybackCoordinator.Ticket ticket = seasonPlayback.ticket();
        prepareSeasonTarget(next, ticket, false);
    }

    private void selectSeason(SeasonRepository.Season season) {
        if (!foreground || !samePlaybackAccount()) return;
        cancelNextEpisode();
        if (seriesId.equals(season.series.seriesId)) {
            requestedStartPosition = 0;
            play(indexOfEpisode(season.firstEpisode));
            return;
        }
        if (!prepared) {
            cancelEpisodePreparation();
            ++loadGeneration;
            releasePlayer();
        }
        cancelSeasonWork();
        switchingSeason = true;
        nextError = "";
        retrySeason = null;
        setStatus("正在准备第 " + season.number + " 季…");
        showOverlay();
        SeasonPlaybackCoordinator.Ticket ticket = seasonPlayback.ticket();
        if (nextTarget != null && nextTarget.cap == CAPS[capIndex]
                && season.series.seriesId.equals(nextTarget.season.series.seriesId)) {
            switchToSeason(nextTarget, ticket);
        } else prepareSeasonTarget(season, ticket, true);
    }

    /** Resolve and decrypt the first episode using the same cache path as normal episode playback. */
    private void prepareSeasonTarget(SeasonRepository.Season season,
                                     SeasonPlaybackCoordinator.Ticket ticket, boolean manual) {
        prepareSeasonTarget(season, ticket, manual, season.firstEpisode);
    }

    private void prepareSeasonTarget(SeasonRepository.Season season,
                                     SeasonPlaybackCoordinator.Ticket ticket, boolean manual,
                                     int episodeNumber) {
        final int cap = CAPS[capIndex];
        final PreparationCancellation cancellation = new PreparationCancellation();
        seasonPreparation = cancellation;
        new Thread(() -> {
            try {
                JSONArray json = Api.parseEpisodes(api.episodes(season.series.seriesId), season.series.seriesId);
                List<Ep> targetEpisodes = readEpisodes(json.toString());
                if (targetEpisodes.isEmpty()) throw new java.io.IOException("下一季暂无可播放集数");
                if (!seasonPlayback.isCurrent(ticket)) return;
                int wanted = episodeNumber > 0 ? episodeNumber : season.firstEpisode;
                int first = 0;
                for (int i = 0; i < targetEpisodes.size(); i++)
                    if (targetEpisodes.get(i).num == wanted) { first = i; break; }
                Ep episode = targetEpisodes.get(first);
                JSONObject model = Api.findVideoModel(api.videoModel(episode.vid), episode.vid);
                if (model == null) throw new java.io.IOException("下一季取流失败");
                TrackPicker.Track track = TrackPicker.pickLenient(model, cap);
                SeasonTarget target = new SeasonTarget();
                target.season = season; target.episodes = targetEpisodes; target.definition = track.definition;
                target.cap = cap; target.firstIndex = first;
                synchronized (preparationLock) {
                    if (!seasonPlayback.isCurrent(ticket) || cancellation.cancelled()) return;
                    // The UI validates again before adopting this cache file. No player is created here.
                    preparer.prepare(episode.vid, track, cancellation, new EpisodePreparer.Listener() {
                        @Override public void onProgress(String stage, int percent) {
                            if (manual) ui.post(() -> {
                                if (currentSeasonWork(ticket)) setStatus("第 " + season.number + " 季 · " + stage);
                            });
                        }
                        @Override public void onDone(File file) {
                            target.file = file;
                            ui.post(() -> {
                                if (!currentSeasonWork(ticket)) return;
                                nextPreparing = false;
                                nextError = "";
                                if (manual) switchToSeason(target, ticket);
                                else {
                                    nextTarget = target;
                                    if (seasonPlayback.ended()) continueAtSeasonEnd();
                                }
                            });
                        }
                        @Override public void onError(String message) { seasonTargetFailed(ticket, manual, season); }
                    }, () -> TrackPicker.pickLenient(Api.findVideoModel(api.videoModel(episode.vid),episode.vid),cap));
                }
            } catch (Exception error) { seasonTargetFailed(ticket, manual, season); }
        }, manual ? "season-switch" : "season-prefetch").start();
    }

    private void seasonTargetFailed(SeasonPlaybackCoordinator.Ticket ticket, boolean manual,
                                    SeasonRepository.Season season) {
        ui.post(() -> {
            if (!currentSeasonWork(ticket)) return;
            nextPreparing = false;
            switchingSeason = false;
            nextError = "下一季暂时加载失败，可在全部季中重试";
            retrySeason = season;
            if (manual || seasonPlayback.ended()) {
                setStatus(nextError);
                showOverlay();
            }
        });
    }

    private void continueAtSeasonEnd() {
        if (!seasonPlayback.canContinue(seasonPlayback.ticket(), seriesId, playbackIdentity,
                foreground && playbackUiActive() && samePlaybackAccount(), autoplay) || switchingSeason) return;
        if (seasonOverview == null || !seriesId.equals(seasonOverview.seriesId)) {
            setStatus(overviewError.isEmpty() ? "本季播放完毕 · 正在查找下一季…" : overviewError);
            if (overviewError.isEmpty()) loadSeasonOverview();
        } else if (seasonOverview.next == null) {
            seasonPlayback.consumed();
            setStatus("全部季已播放完毕");
            showOverlay();
        } else if (!nextError.isEmpty()) {
            setStatus(nextError);
            showOverlay();
        } else if (nextTarget != null && nextTarget.cap == CAPS[capIndex]
                && seasonOverview.next.series.seriesId.equals(nextTarget.season.series.seriesId)) {
            switchToSeason(nextTarget, seasonPlayback.ticket());
        } else {
            setStatus("本季播放完毕 · 正在准备下一季…");
            prepareNextSeason();
        }
    }

    private void switchToSeason(SeasonTarget target, SeasonPlaybackCoordinator.Ticket ticket) {
        if (!currentSeasonWork(ticket) || target.file == null || !target.file.isFile()) return;
        // Save using the old season fields before replacing any progress or favorite ownership.
        flushProgress();
        cancelNextEpisode();
        ++loadGeneration;
        ++favoriteGeneration;
        if (episodePicker != null) { episodePicker.dismiss(); episodePicker = null; }
        if (playbackMenu != null) { playbackMenu.dismiss(); playbackMenu = null; }
        releasePlayer();
        seriesId = target.season.series.seriesId;
        seriesTitle = target.season.series.title;
        seriesCover = target.season.series.cover == null ? "" : target.season.series.cover;
        episodes.clear(); episodes.addAll(target.episodes);
        index = target.firstIndex;
        requestedStartPosition = 0;
        updatePlaybackIntent(0);
        actualDefinition = target.definition;
        seasonPlayback.enter(seriesId, playbackIdentity);
        seasonOverview = null; overviewError = ""; nextError = ""; nextTarget = null;
        retrySeason = null;
        overviewBusy = false; nextPreparing = false; switchingSeason = false;
        favorited = false; favoriteKnown = false; favoriteBusy = false;
        updateTitleText();
        timeView.setText(""); bar.setProgress(0);
        updateQualityLabel(); updateFavoriteLabel();
        setStatus("第 " + target.season.number + " 季准备就绪");
        startPlayback(target.file, episodes.get(index).num);
        loadFavoriteState();
        checkSeasonTail();
    }

    // ------------------------------------------------------------ Control visibility

    /** 控制栏 5 秒没有操作就自动收起（暂停时也一样）。 */
    private LinearLayout pickerPanel;
    private TextView pickerTitle, pickerCurrent;
    private LinearLayout pickerChips, pickerGrid;
    private android.widget.HorizontalScrollView pickerSeasonBar;
    private android.widget.ScrollView pickerScroller;
    private TextView pickerFocusTarget;

    private static final long OVERLAY_HIDE_MS = 5000;

    private final Runnable hideOverlay = () -> {
        if (overlay == null || !foreground || isFinishing() || isDestroyed()) return;
        // 选清晰度/倍速/选集等弹窗还开着的时候不算空闲，等弹窗关掉再重新计时。
        if (episodePicker != null && episodePicker.isShowing()
                || playbackMenu != null && playbackMenu.isShowing()
                || qualityPicker != null && qualityPicker.isShowing()
                || speedPicker != null && speedPicker.isShowing()) {
            scheduleHideOverlay();
            return;
        }
        // 准备中/起播失败时把状态留在屏幕上（尤其失败原因），别 5 秒后一起藏掉。
        if (!prepared) {
            scheduleHideOverlay();
            return;
        }
        // 焦点在按钮上也照样收起：自动隐藏后会清掉焦点，左右键回到快进/快退。
        hideToolbar();
    };

    /** 重新开始 5 秒自动隐藏计时。任何遥控操作都会调用它。 */
    private void scheduleHideOverlay() {
        ui.removeCallbacks(hideOverlay);
        ui.postDelayed(hideOverlay, OVERLAY_HIDE_MS);
    }

    private void setToolbarFocusable(boolean on) {
        for (View v : toolbarButtons) {
            if (v != null) v.setFocusable(on);
        }
    }

    /** 焦点是否落在底部控制栏的按钮上。 */
    private boolean toolbarFocused() {
        View f = getCurrentFocus();
        while (f != null) {
            if (f == overlay) return true;
            android.view.ViewParent p = f.getParent();
            f = p instanceof View ? (View) p : null;
        }
        return false;
    }

    private void addToolbarButton(LinearLayout row, View button) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(10), 0);
        row.addView(button, lp);
        toolbarButtons.add(button);
    }

    /** 确定键：展开控制栏并把焦点放到「暂停/继续」上，不直接暂停。 */
    private void showToolbar() {
        if (overlay == null) return;
        updatePlayPauseIcon(!userPaused);
        setToolbarFocusable(true);
        overlay.animate().alpha(1f).setDuration(150).start();
        if (titleView != null) titleView.animate().alpha(1f).setDuration(150).start();
        if (pauseView != null) pauseView.requestFocus();
        ui.removeCallbacks(hideOverlay);
        scheduleHideOverlay();
    }

    private void hideToolbar() {
        if (overlay == null) return;
        ui.removeCallbacks(hideOverlay);
        if (getCurrentFocus() != null) getCurrentFocus().clearFocus();
        setToolbarFocusable(false);
        overlay.animate().alpha(0f).setDuration(150).start();
        if (titleView != null) titleView.animate().alpha(0f).setDuration(150).start();
    }

    private void playPrevious() {
        showOverlay();
        if (index > 0) {
            requestedStartPosition = 0;
            play(index - 1);
        } else {
            setStatus("已是第一集");
        }
    }

    private void playNext() {
        showOverlay();
        if (index + 1 < episodes.size()) {
            requestedStartPosition = 0;
            play(index + 1);
        } else if (autoplay) {
            seasonPlayback.armCompletion();
            seasonPlayback.completed();
            setStatus("本季播放完毕 · 正在查找下一季…");
            if (seasonPlayback.ended()) continueAtSeasonEnd();
        } else {
            setStatus("已是本季最后一集");
        }
    }

    /**
     * 显示叠加层并重置隐藏计时。
     *
     * <p>这里不改按钮的 focusable：正常播放时按左右键要能快进/快退，如果顺手把按钮
     * 变成可聚焦，按键抬起后焦点会落到某个按钮上，之后的左右键就变成移动焦点了。
     * 让按钮可聚焦是「确定」键触发的 {@link #showToolbar()} 的事。
     */
    private void showOverlay() {
        if (overlay != null) {
            overlay.animate().alpha(1f).setDuration(150).start();
            if (titleView != null) titleView.animate().alpha(1f).setDuration(150).start();
        }
        scheduleHideOverlay();
    }

    private void fail(String msg) {
        setStatus("✗ " + msg);
    }

    private void setStatus(String s) {
        playbackStatusProbe = s == null ? "" : s;
        if (!playbackUiActive()) return;
        status.setText(s);
        Log.i(TAG, s);
    }

    private void releasePlayer() {
        prepared = false;
        pendingFile = null;
        ui.removeCallbacks(ticker);
        TvPlayback previous = player;
        player = null;
        if (previous != null) previous.release();
    }

    // ------------------------------------------------------------ 清晰度 / 倍速

    /** 切下一档清晰度并从当前位置续播。 */
    private void cycleQuality() {
        capIndex = (capIndex + 1) % CAPS.length;
        getPreferences(0).edit().putInt("quality",capIndex).apply();
        long at = 0;
        try {
            if (player != null && prepared) {
                at = player.getCurrentPosition();
            }
        } catch (Throwable ignored) {
        }
        setStatus("切换到 " + CAP_NAMES[capIndex] + "…");
        updateQualityLabel();
        // 换档后缓存键变了，会重新下载解密；位置靠进度记忆带过去
        requestedStartPosition=at;
        play(index);
    }

    /** 刷新清晰度标签：显示用户选的档位，和清晰度对话框里的「当前」保持一致。 */
    private void updateQualityLabel() {
        if (qualityView == null) {
            return;
        }
        qualityView.setText("清晰度 " + CAP_NAMES[capIndex]);
    }

    /** 切下一档倍速。 */
    private void cycleSpeed() {
        speedIndex = (speedIndex + 1) % SPEEDS.length;
        getPreferences(0).edit().putInt("speed",speedIndex).apply();
        applySpeed();
        updateSpeedLabel();
        setStatus("倍速 " + trimSpeed() + "×");
    }

    private void updateSpeedLabel() {
        if (speedView != null) speedView.setText(SPEED_SUPPORTED ? "倍速 " + trimSpeed() + "×" : "倍速 不支持");
    }

    /** 左上角标题：剧名 + 第 N 季 + 第 N 集（季号优先用官方系列剧列表里的当前季）。 */
    private void updateTitleText() {
        if (titleView == null || episodes.isEmpty()) return;
        String full = seriesTitle == null ? "" : seriesTitle;
        cn.hongguo.tv.api.SeasonMatcher.Title parsed = cn.hongguo.tv.api.SeasonMatcher.parseTitle(full);
        String name = parsed.explicit && !parsed.base.isEmpty() ? parsed.base : full;
        int season = parsed.index;
        if (seasonOverview != null && seasonOverview.current != null
                && seriesId.equals(seasonOverview.current.series.seriesId)
                && seasonOverview.current.number > 0) {
            season = seasonOverview.current.number;
        }
        if (season <= 0) season = 1;
        int episode = episodes.get(Math.min(index, episodes.size() - 1)).num;
        titleView.setText(name + "  第" + season + "季  第 " + episode + " 集");
    }

    private void updatePlayPauseIcon(boolean playing) {
        if (pauseView == null) return;
        pauseView.setImageResource(playing
                ? cn.hongguo.tv.R.drawable.ic_pause : cn.hongguo.tv.R.drawable.ic_play);
        pauseView.setContentDescription(playing ? "暂停" : "播放");
    }

    // ------------------------------------------------------------ 收藏

    /**
     * 切换收藏状态。
     *
     * 未登录时直接提示去账号页登录 —— 收藏是云端行为，没有账号就没有
     * 可写的地方，静默失败会让用户以为收藏成功了。
     */
    private void toggleFavorite() {
        showOverlay();
        cn.hongguo.tv.account.Account a = cn.hongguo.tv.account.Account.load(this);
        if (!a.loggedIn()) {
            setStatus("登录后才能收藏");
            return;
        }
        if(favoriteBusy)return;
        if(!favoriteKnown){loadFavoriteState();setStatus("正在确认追剧状态…");return;}
        favoriteBusy=true;
        updateFavoriteLabel();
        final boolean target = !favorited;
        setStatus(target ? "正在加入收藏…" : "正在取消收藏…");
        Api.Series item=new Api.Series();item.seriesId=seriesId;item.title=seriesTitle;item.cover=seriesCover;item.episodeCount=episodes.size();
        final int request = ++favoriteGeneration;
        final String sid = seriesId;
        library.favorite(item,target,result->postFavorite(request,sid,()->{favoriteBusy=false;favoriteKnown=result.known;if(result.known)favorited=result.enabled;updateFavoriteLabel();setStatus(result.ok()?(result.enabled?"已加入追剧":"已取消追剧"):result.error);}));
    }

    /** 读一次云端书架，确定当前剧是否已收藏。失败保持「收藏」文案（不谎报已收藏）。 */
    private void loadFavoriteState() {
        cn.hongguo.tv.account.Account a = cn.hongguo.tv.account.Account.load(this);
        if (!a.loggedIn()) {
            favoriteKnown = true;
            favorited = false;
            updateFavoriteLabel();
            return;
        }
        if(favoriteBusy)return;
        favoriteBusy=true;updateFavoriteLabel();
        Api.Series item=new Api.Series();item.seriesId=seriesId;
        final int request = ++favoriteGeneration;
        final String sid = seriesId;
        library.loadFavorite(item,result->postFavorite(request,sid,()->{favoriteBusy=false;favoriteKnown=result.known;if(result.known)favorited=result.enabled;updateFavoriteLabel();}));
    }

    private void postFavorite(int request, String sid, Runnable action) {
        ui.post(() -> {
            if (request == favoriteGeneration && sid.equals(seriesId) && foreground
                    && playbackUiActive() && samePlaybackAccount()) action.run();
        });
    }

    private void updateFavoriteLabel() {
        if (favView == null || isFinishing() || isDestroyed()) {
            return;
        }
        favView.setText(favoriteBusy?"确认中…":!favoriteKnown?"重试追剧状态":favorited?"已追剧":"追剧");
        favView.setEnabled(!favoriteBusy);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(4));
        // 已收藏用品牌红，未收藏用中性灰 —— 一眼能看出状态
        g.setColor(favorited ? 0xCC735B35 : 0xDD263750);
        favView.setBackground(g);
    }

    // ------------------------------------------------------------ 遥控器

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // 控制栏展开且焦点在按钮上：左右/上下在按钮间移动焦点，确定执行，返回收起。
        if (toolbarFocused()) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                hideToolbar();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_M) {
                if (event.getRepeatCount() != 0) return true;
                showPlaybackMenu();
                return true;
            }
            // 在按钮上按方向键也算操作，重新计 5 秒。
            scheduleHideOverlay();
            return super.onKeyDown(keyCode, event);
        }
        // 只有播放器处理的操作显示反馈，不因系统或未知按键遮挡画面。
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                // 控制栏还显示着（比如刚按左右键快进过）：返回键只收控制栏；
                // 已经收起时再按返回才退出播放页。
                if (overlay != null && overlay.getAlpha() > 0.05f) {
                    hideToolbar();
                    return true;
                }
                return super.onKeyDown(keyCode, event);
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                // 确定：控制播放/暂停（控制栏没有聚焦时）。
                if (event.getRepeatCount() == 0) togglePause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (event.getRepeatCount() == 0) togglePause();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                // 调进度只弹右上角小进度，底部控制栏不出现。
                seekBy(-SEEK_MS);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                seekBy(SEEK_MS);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (event.getRepeatCount() != 0) return true;
                showOverlay();
                showPlaybackMenu();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                // 下键打开控制栏并聚焦到按钮上，之后用方向键选各功能按钮、确定执行。
                if (event.getRepeatCount() != 0) return true;
                showToolbar();
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_M:
                if (event.getRepeatCount() != 0) return true;
                showOverlay();
                showPlaybackMenu();
                return true;
            case KeyEvent.KEYCODE_S:
                showOverlay();
                cycleSpeed();
                return true;
            case KeyEvent.KEYCODE_F:
                toggleFavorite();
                return true;
            case KeyEvent.KEYCODE_A:
                // 画面比例：适应 / 填充 / 拉伸
                showOverlay();
                cycleAspect();
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    private void showPlaybackMenu(){
        if (!playbackUiActive()) return;
        if(playbackMenu!=null&&playbackMenu.isShowing())return;
        // 用「标签 + 动作编号」两张平行表，Android 5 上就没有倍速这一项，
        // 下标不会错位。
        java.util.List<String> labels=new java.util.ArrayList<>();
        java.util.List<Integer> actions=new java.util.ArrayList<>();
        labels.add("选集 · 当前第 "+episodes.get(index).num+" 集");actions.add(0);
        labels.add("清晰度 · "+(actualDefinition.isEmpty()?CAP_NAMES[capIndex]:actualDefinition));actions.add(2);
        if(SPEED_SUPPORTED){labels.add("倍速 · "+trimSpeed()+"×");actions.add(3);}
        else {labels.add("倍速 · 本机不支持");actions.add(7);}
        labels.add("画面 · "+MODE_NAMES[aspectMode]);actions.add(4);
        labels.add(autoplay?"关闭自动连播":"开启自动连播");actions.add(5);
        labels.add(favorited?"取消追剧":"加入追剧");actions.add(6);
        playbackMenu=new android.app.AlertDialog.Builder(this).setTitle("播放设置").setItems(labels.toArray(new String[0]),(d,which)->{switch(actions.get(which)){case 0:showEpisodePicker();break;case 2:showQualityPicker();break;case 3:cycleSpeed();break;case 4:cycleAspect();break;case 5:toggleAutoplay();break;case 6:toggleFavorite();break;case 7:setStatus("当前盒子（Android 5）不支持倍速，Android 6 及以上可用");showOverlay();break;}}).setNegativeButton("返回播放",null).show();
    }

    /** 清晰度选择：直接列出可用档位，不用循环猜。 */
    private void showQualityPicker(){
        if(!playbackUiActive())return;
        showOverlay();
        String[] names=new String[CAPS.length];
        for(int i=0;i<CAPS.length;i++)names[i]=CAP_NAMES[i]+(i==capIndex?" · 当前":"");
        qualityPicker = new android.app.AlertDialog.Builder(this)
                .setTitle("清晰度")
                .setSingleChoiceItems(names,capIndex,(d,which)->{d.dismiss();if(which!=capIndex)applyQuality(which);})
                .setNegativeButton("返回播放",null)
                .show();
    }

    private void applyQuality(int which){
        capIndex=Math.max(0,Math.min(CAPS.length-1,which));
        getPreferences(0).edit().putInt("quality",capIndex).apply();
        long at=0;
        try{ if(player!=null&&prepared) at=player.getCurrentPosition(); }catch(Throwable ignored){}
        setStatus("切换到 "+CAP_NAMES[capIndex]+"…");
        updateQualityLabel();
        // 换档后缓存键变了，会重新下载解密；位置靠进度记忆带过去
        requestedStartPosition=at;
        play(index);
    }

    /** 倍速选择：列全部档位。 */
    private void showSpeedPicker(){
        if(!playbackUiActive())return;
        showOverlay();
        String[] names=new String[SPEEDS.length];
        for(int i=0;i<SPEEDS.length;i++)names[i]=speedName(SPEEDS[i])+(i==speedIndex?" · 当前":"");
        speedPicker = new android.app.AlertDialog.Builder(this)
                .setTitle("倍速")
                .setSingleChoiceItems(names,speedIndex,(d,which)->{
                    d.dismiss();
                    speedIndex=which;
                    getPreferences(0).edit().putInt("speed",speedIndex).apply();
                    applySpeed();
                    updateSpeedLabel();
                    setStatus("倍速 "+trimSpeed()+"×");
                })
                .setNegativeButton("返回播放",null)
                .show();
    }

    private static String speedName(float value){
        return value==Math.round(value) ? ((int)value)+"×"
                : String.valueOf(value).replaceAll("0+$","").replaceAll("\\.$","")+"×";
    }

    private void toggleAutoplay() {
        autoplay = !autoplay;
        getPreferences(0).edit().putBoolean("autoplay", autoplay).apply();
        if (!autoplay) {
            cancelSeasonWork();
            // Disabling continuation must still allow the current episode's natural end UI.
            try { if (prepared && player != null && player.isPlaying() && !userPaused && !seeking)
                seasonPlayback.armCompletion(); } catch (IllegalStateException ignored) { }
        } else checkSeasonTail();
        setStatus(autoplay ? "自动连播已开启" : "自动连播已关闭");
    }
    private void showEpisodePicker() {
        showEpisodePicker(false);
    }

    private void showEpisodePicker(boolean keepPreview) {
        if (!playbackUiActive() || episodePicker != null && episodePicker.isShowing()) return;
        if (!keepPreview) { pickerSeason = null; pickerEpisodes = null; }
        showOverlay();
        // 季列表还没拿到或不是当前剧的：顺手拉一次；拿到后只把季 tab 填进已打开的面板。
        if (seasonOverview == null || !seriesId.equals(seasonOverview.seriesId)) loadSeasonOverview();
        buildPickerViews();
        episodePicker = new android.app.AlertDialog.Builder(this).setView(pickerPanel).create();
        episodePicker.setOnDismissListener(d -> {
            if (episodePicker == d) {
                episodePicker = null;
                pickerPanel = null; pickerTitle = null; pickerCurrent = null;
                pickerChips = null; pickerSeasonBar = null; pickerGrid = null;
                pickerScroller = null; pickerFocusTarget = null;
            }
        });
        episodePicker.show();
        applyPickerWindow();
        focusPickerTarget();
    }

    /**
     * 季列表晚到 / 切了查看的季：原地更新标题、季 tab、集数格。
     *
     * <p>不要 dismiss 再重新 show，也不要 setView 换整块内容——用户会看到列表「闪一下」。</p>
     */
    private void refreshEpisodePicker() {
        if (episodePicker == null || !episodePicker.isShowing() || pickerPanel == null) return;
        updatePickerHeader();
        populatePickerChips();
        populatePickerGrid();
        focusPickerTarget();
    }

    /** 搭好选集面板的骨架；集数格和季 tab 之后原地重填。 */
    private void buildPickerViews() {
        pickerPanel = TvUi.column(this);
        pickerPanel.setBackground(TvFocus.round(this, 16, TvUi.SURFACE, 0xFF2E3E55, 1));
        pickerPanel.setPadding(TvUi.dp(this, 20), TvUi.dp(this, 16), TvUi.dp(this, 20), TvUi.dp(this, 16));
        LinearLayout head = TvUi.row(this);
        pickerTitle = TvUi.heading(this, "", 20);
        head.addView(pickerTitle, new LinearLayout.LayoutParams(0, TvUi.dp(this, 40), 1));
        pickerCurrent = TvUi.text(this, "", 14, TvUi.DIM);
        pickerCurrent.setPadding(0, 0, TvUi.dp(this, 16), 0);
        head.addView(pickerCurrent);
        head.addView(TvUi.button(this, "返回播放", false, () -> { if (episodePicker != null) episodePicker.dismiss(); }),
                new LinearLayout.LayoutParams(TvUi.dp(this, 132), TvUi.dp(this, 40)));
        pickerPanel.addView(head);

        pickerSeasonBar = new android.widget.HorizontalScrollView(this);
        pickerSeasonBar.setHorizontalScrollBarEnabled(false);
        pickerSeasonBar.setFillViewport(false);
        pickerChips = TvUi.row(this);
        pickerChips.setPadding(0, TvUi.dp(this, 10), 0, 0);
        pickerSeasonBar.addView(pickerChips);
        pickerSeasonBar.setVisibility(View.GONE);
        pickerPanel.addView(pickerSeasonBar, new LinearLayout.LayoutParams(-1, -2));

        pickerScroller = new android.widget.ScrollView(this);
        pickerScroller.setFocusable(false);
        pickerScroller.setClipToPadding(false);
        pickerGrid = TvUi.column(this);
        pickerGrid.setPadding(0, TvUi.dp(this, 12), 0, 0);
        pickerScroller.addView(pickerGrid, new android.widget.ScrollView.LayoutParams(-1, -2));
        pickerPanel.addView(pickerScroller, new LinearLayout.LayoutParams(-1, 0, 1));

        updatePickerHeader();
        populatePickerChips();
        populatePickerGrid();
    }

    private boolean pickerPreviewing() {
        return pickerSeason != null && pickerEpisodes != null
                && !pickerSeason.series.seriesId.equals(seriesId);
    }

    private void updatePickerHeader() {
        if (pickerTitle == null || pickerCurrent == null) return;
        boolean previewing = pickerPreviewing();
        pickerTitle.setText(previewing
                ? "选集 · 第 " + pickerSeason.number + " 季 · 共 " + pickerEpisodes.size() + " 集"
                : "选集 · 共 " + episodes.size() + " 集");
        pickerCurrent.setText(previewing
                ? "第 " + pickerSeason.number + " 季"
                : "正在看第 " + episodes.get(Math.min(index, episodes.size() - 1)).num + " 集");
    }

    /** 季 tab：点一下只切换下面显示的剧集，不播放；点具体集数才切到那一季播放。 */
    private void populatePickerChips() {
        if (pickerChips == null || pickerSeasonBar == null) return;
        pickerChips.removeAllViews();
        if (seasonOverview == null || seasonOverview.items.size() <= 1) {
            pickerSeasonBar.setVisibility(View.GONE);
            return;
        }
        for (final SeasonRepository.Season season : seasonOverview.items) {
            boolean active = pickerSeason != null
                    ? pickerSeason.series.seriesId.equals(season.series.seriesId)
                    : season.series.seriesId.equals(seriesId);
            TextView chip = TvUi.tab(this, "第" + season.number + "季", active, () -> choosePickerSeason(season));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, TvUi.dp(this, 40));
            cp.setMargins(0, 0, TvUi.dp(this, 8), 0);
            pickerChips.addView(chip, cp);
        }
        pickerSeasonBar.setVisibility(View.VISIBLE);
    }

    /** 集数格：按当前查看的季（或预览的另一季）原地重填。 */
    private void populatePickerGrid() {
        if (pickerGrid == null) return;
        final boolean previewing = pickerPreviewing();
        final List<Ep> view = previewing ? pickerEpisodes : episodes;
        pickerGrid.removeAllViews();
        final int columns = 12;
        final int gap = TvUi.dp(this, 8);
        LinearLayout row = null;
        final TextView[] currentCell = new TextView[1];
        for (int i = 0; i < view.size(); i++) {
            if (i % columns == 0) {
                row = TvUi.row(this);
                row.setPadding(0, 0, 0, gap);
                pickerGrid.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            final int position = i;
            boolean active = !previewing && i == index;
            TextView cell = TvUi.text(this, String.valueOf(view.get(i).num), 16, active ? TvUi.BG : TvUi.TEXT);
            cell.setGravity(Gravity.CENTER);
            cell.setFocusable(true);
            cell.setFocusableInTouchMode(true);
            cell.setClickable(true);
            cell.setMinHeight(TvUi.dp(this, 44));
            cell.setBackground(TvFocus.stateBg(this, 8,
                    active ? TvUi.ACCENT : 0xFF1E2B3F,
                    active ? 0xFFFBE5BE : 0xFF34445D,
                    active ? TvUi.ACCENT : 0xFF2A3A52,
                    0xFFFFE8BA));
            cell.setOnClickListener(v -> {
                if (episodePicker != null) episodePicker.dismiss();
                if (previewing) {
                    chooseSeasonEpisode(pickerSeason, view.get(position).num);
                } else {
                    requestedStartPosition = 0;
                    play(position);
                }
            });
            if (active) currentCell[0] = cell;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            if (i % columns != 0) lp.leftMargin = gap;
            row.addView(cell, lp);
        }
        if (previewing && pickerGrid.getChildCount() > 0) {
            pickerFocusTarget = (TextView) ((LinearLayout) pickerGrid.getChildAt(0)).getChildAt(0);
        } else {
            pickerFocusTarget = currentCell[0];
        }
    }

    private void applyPickerWindow() {
        if (episodePicker == null) return;
        android.view.Window window = episodePicker.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams params = window.getAttributes();
            params.dimAmount = 0.6f;
            params.gravity = Gravity.CENTER;
            params.width = Math.round(getResources().getDisplayMetrics().widthPixels * 0.84f);
            params.height = Math.round(getResources().getDisplayMetrics().heightPixels * 0.76f);
            window.setAttributes(params);
        }
    }

    private void focusPickerTarget() {
        final TextView target = pickerFocusTarget;
        final android.widget.ScrollView scroller = pickerScroller;
        if (target == null || scroller == null) return;
        scroller.post(() -> {
            target.requestFocus();
            scroller.scrollTo(0, Math.max(0, target.getTop() - TvUi.dp(this, 80)));
        });
    }

    /** 选集面板里点季 tab：只切换下面显示的剧集，不播放。 */
    private void choosePickerSeason(final SeasonRepository.Season season) {
        if (season == null) return;
        if (season.series.seriesId.equals(seriesId)) {
            if (pickerSeason == null && pickerEpisodes == null) return;
            pickerSeason = null;
            pickerEpisodes = null;
            refreshEpisodePicker();
            return;
        }
        if (pickerSeason != null && pickerEpisodes != null
                && season.series.seriesId.equals(pickerSeason.series.seriesId)) return;
        setStatus("正在读取第 " + season.number + " 季…");
        showOverlay();
        new Thread(() -> {
            try {
                JSONArray raw = Api.parseEpisodes(api.episodes(season.series.seriesId), season.series.seriesId);
                final List<Ep> list = readEpisodes(raw.toString());
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (list.isEmpty()) {
                        setStatus("第 " + season.number + " 季暂无可播放集数");
                        return;
                    }
                    pickerSeason = season;
                    pickerEpisodes = list;
                    refreshEpisodePicker();
                });
            } catch (Exception error) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setStatus("第 " + season.number + " 季打开失败");
                    showOverlay();
                });
            }
        }, "picker-season").start();
    }

    /** 在选集面板的季 tab 里点了另一季的某一集：切到那一季并从该集开始播。 */
    private void chooseSeasonEpisode(final SeasonRepository.Season season, int episodeNum) {
        if (season == null) return;
        if (season.series.seriesId.equals(seriesId)) {
            for (int i = 0; i < episodes.size(); i++) {
                if (episodes.get(i).num == episodeNum) {
                    requestedStartPosition = 0;
                    play(i);
                    return;
                }
            }
            return;
        }
        cancelSeasonWork();
        switchingSeason = true;
        setStatus("正在打开第 " + season.number + " 季…");
        showOverlay();
        prepareSeasonTarget(season, seasonPlayback.ticket(), true, episodeNum);
    }


    private void togglePause() {
        if (player == null || !prepared) {
            if (activeEpisodeLoad != null || pendingFile != null) { playbackWanted = !playbackWanted; userPaused = !playbackWanted; }
            return;
        }
        try {
            cancelSeasonWork();
            if (player.isPlaying()) {
                playbackWanted = false;
                userPaused = true;
                player.pause();
                setStatus("已暂停");
                showSeekHud(true);
                flushProgress();
            } else {
                playbackWanted = true;
                userPaused = false;
                player.start();
                seasonPlayback.armCompletion();
                setStatus("播放中");
                hideSeekHudNow();
                checkSeasonTail();
            }
        } catch (Throwable e) {
            Log.w(TAG, "暂停切换失败", e);
        }
    }

    private final Runnable hideSeekHud = () -> {
        if (seekHud == null || userPaused) return; // 暂停时右上角小进度常驻
        seekHud.setVisibility(View.GONE);
    };

    /** 显示右上角小进度：paused=true 时带暂停/播放图标并一直留着，播放中 2.5 秒后自动消失。 */
    private void showSeekHud(boolean paused) {
        if (seekHud == null) return;
        seekHudPause.setVisibility(paused ? View.VISIBLE : View.GONE);
        seekHudPause.setImageResource(paused
                ? cn.hongguo.tv.R.drawable.ic_play : cn.hongguo.tv.R.drawable.ic_pause);
        updateSeekHud(-1);
        seekHud.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideSeekHud);
        if (!paused) ui.postDelayed(hideSeekHud, 2500);
    }

    private void hideSeekHudNow() {
        ui.removeCallbacks(hideSeekHud);
        if (seekHud != null) seekHud.setVisibility(View.GONE);
    }

    private void updateSeekHud(int at) {
        if (seekHud == null || player == null || !prepared) return;
        try {
            int dur = Math.max(0, player.getDuration());
            int pos = at >= 0 ? at : player.getCurrentPosition();
            if (dur > 0) pos = Math.max(0, Math.min(pos, dur));
            if (dur > 0) seekHudBar.setProgress((int) (pos * 1000L / dur));
            seekHudTime.setText(fmt(pos) + " / " + fmt(dur));
        } catch (Throwable ignored) { }
    }

    private void seekBy(int deltaMs) {
        if (player == null || !prepared) {
            return;
        }
        try {
            cancelSeasonWork();
            seeking = true;
            armAfterSeekAdvance = false;
            int pos = player.getCurrentPosition();
            int dur = player.getDuration();
            int target = Math.max(0, Math.min(dur, pos + deltaMs));
            player.seekTo(target);
            // 只更新时间那一行，不要覆盖 status。
            // 早先这里调 setStatus(时间)，会和 timeView 的时间叠在一起，
            // 出现「1:22 / 1:29  1:24 / 1:29」这种重复显示。
            timeView.setText(String.format(Locale.US, "%s / %s  %s×",
                    fmt(target), fmt(dur), trimSpeed()));
            showSeekHud(userPaused);
            updateSeekHud(target);
        } catch (Throwable e) {
            Log.w(TAG, "seek 失败", e);
        }
    }

    // ------------------------------------------------------------ Surface

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (!playbackUiActive()) return;
        surfaceReady = true;
        if (pendingFile != null) {
            File f = pendingFile;
            pendingFile = null;
            startPlayback(f, episodes.get(index).num);
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        cancelNextEpisode();
        cancelSeasonWork();
    }

    // ------------------------------------------------------------ 生命周期

    private String serializedEpisodes() {
        JSONArray items = new JSONArray();
        for (Ep episode : episodes) {
            JSONObject item = new JSONObject();
            try {
                item.put("vid", episode.vid); item.put("num", episode.num); item.put("title", episode.title);
                items.put(item);
            } catch (org.json.JSONException error) { throw new IllegalStateException("集列表保存失败"); }
        }
        return items.toString();
    }

    private long currentPlaybackPosition() {
        try { if (player != null && prepared) return Math.max(0, player.getCurrentPosition()); }
        catch (IllegalStateException ignored) { }
        if (requestedStartPosition >= 0) return requestedStartPosition;
        if (progress != null && !episodes.isEmpty() && progress.episode(seriesId) == episodes.get(index).num)
            return progress.position(seriesId);
        return 0;
    }

    private void updatePlaybackIntent(long position) {
        Intent current = new Intent(getIntent());
        current.putExtra(EXTRA_SERIES_ID, seriesId).putExtra(EXTRA_TITLE, seriesTitle)
                .putExtra(EXTRA_COVER, seriesCover).putExtra(EXTRA_EPISODES, serializedEpisodes())
                .putExtra(EXTRA_START_INDEX, index).putExtra(STATE_POSITION, Math.max(0, position))
                .putExtra(STATE_IDENTITY, playbackIdentity);
        setIntent(current);
    }

    private void restorePlaybackIntent(Bundle state) {
        Intent current = new Intent(getIntent());
        current.putExtra(EXTRA_SERIES_ID, state.getString(EXTRA_SERIES_ID))
                .putExtra(EXTRA_TITLE, state.getString(EXTRA_TITLE))
                .putExtra(EXTRA_COVER, state.getString(EXTRA_COVER))
                .putExtra(EXTRA_EPISODES, state.getString(EXTRA_EPISODES))
                .putExtra(EXTRA_START_INDEX, state.getInt(EXTRA_START_INDEX))
                .putExtra(STATE_POSITION, state.getLong(STATE_POSITION))
                .putExtra(STATE_IDENTITY, state.getString(STATE_IDENTITY));
        setIntent(current);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (episodes.isEmpty() || !samePlaybackAccount()) return;
        long position = currentPlaybackPosition();
        updatePlaybackIntent(position);
        state.putString(EXTRA_SERIES_ID, seriesId); state.putString(EXTRA_TITLE, seriesTitle);
        state.putString(EXTRA_COVER, seriesCover); state.putString(EXTRA_EPISODES, serializedEpisodes());
        state.putInt(EXTRA_START_INDEX, index); state.putLong(STATE_POSITION, position);
        state.putString(STATE_IDENTITY, playbackIdentity);
        state.putInt("player_quality", capIndex); state.putInt("player_speed", speedIndex);
        state.putInt("player_aspect", aspectMode); state.putBoolean("player_autoplay", autoplay);
        state.putBoolean("player_wanted", playbackWanted);
    }

    @Override
    protected void onPause() {
        foreground=false;
        cancelEpisodePreparation();
        cancelNextEpisode();
        cancelSeasonWork();
        userPaused = true;
        seeking = false;
        armAfterSeekAdvance = false;
        ++favoriteGeneration;
        if (favoriteBusy) favoriteKnown = false;
        favoriteBusy = false;
        if (!prepared) ++loadGeneration;
        super.onPause();
        flushProgress();
        ui.removeCallbacks(saveTick);
        ui.removeCallbacks(ticker);
        ui.removeCallbacks(hideOverlay);
        if (player != null && prepared) {
            try {
                player.pause();
            } catch (Throwable ignored) {
            }
        } else if (player != null) {
            releasePlayer();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground=true;
        if(library!=null&&!samePlaybackAccount()){finish();return;}
        ui.removeCallbacks(saveTick);
        ui.postDelayed(saveTick, SAVE_INTERVAL_MS);
        if (player != null && prepared) {
            startTicker();
            preloadNextEpisode();
        } else if (!episodes.isEmpty() && status != null) play(index);
        checkSeasonTail();
        if (!favoriteKnown) loadFavoriteState();
    }

    @Override
    protected void onDestroy() {
        loadGeneration++;
        cancelEpisodePreparation();
        cancelNextEpisode();
        ++favoriteGeneration;
        cancelSeasonWork();
        foreground = false;
        flushProgress();
        ui.removeCallbacksAndMessages(null);
        if (overlay != null) overlay.animate().cancel();
        if (titleView != null) titleView.animate().cancel();
        if (playbackMenu != null) playbackMenu.dismiss();
        if (episodePicker != null) episodePicker.dismiss();
        releasePlayer();
        if (cache != null) new Thread(() -> { synchronized (preparationLock) { cache.trim(TvCacheJanitor.MAX_MEDIA_BYTES, TvCacheJanitor.MAX_MEDIA_AGE_MS); } }, "cache-trim").start();
        super.onDestroy();
    }

    // ------------------------------------------------------------ 入参

    private void parseEpisodes(String json) {
        episodes.addAll(readEpisodes(json));
    }

    private static List<Ep> readEpisodes(String json) {
        List<Ep> parsed = new ArrayList<>();
        if (json == null) {
            return parsed;
        }
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Ep e = new Ep();
                e.vid = o.optString("vid");
                e.num = o.optInt("num", i + 1);
                e.title = o.optString("title");
                if (!e.vid.isEmpty()) {
                    parsed.add(e);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "集列表解析失败", e);
        }
        return parsed;
    }

    /** 集号 → 列表下标。找不到返回 0。 */
    private int indexOfEpisode(int num) {
        for (int i = 0; i < episodes.size(); i++) {
            if (episodes.get(i).num == num) {
                return i;
            }
        }
        return 0;
    }

    /** 供其它页面跳转用。 */
    public static Intent intent(android.content.Context ctx, String seriesId,
                                String title, String episodesJson) {
        return intent(ctx, seriesId, title, "", episodesJson);
    }

    /** 带封面的跳转：云端历史有封面，手机端列表才有图。 */
    public static Intent intent(android.content.Context ctx, String seriesId,
                                String title, String cover, String episodesJson) {
        Intent i = new Intent(ctx, PlayerActivity.class);
        i.putExtra(EXTRA_SERIES_ID, seriesId);
        i.putExtra(EXTRA_TITLE, title);
        i.putExtra(EXTRA_COVER, cover == null ? "" : cover);
        i.putExtra(EXTRA_EPISODES, episodesJson);
        return i;
    }

    private int dp(int v) {
        return (int) android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}

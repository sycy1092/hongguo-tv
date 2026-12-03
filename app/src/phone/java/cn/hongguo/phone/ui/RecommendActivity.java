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
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.media.EpisodePreparer;
import cn.hongguo.tv.media.PreparationCancellation;
import cn.hongguo.tv.media.TrackPicker;

/**
 * 推荐流：竖屏满屏播放，上下滑动换剧，不滑就顺着这部剧往下播。
 *
 * 一页 = 一部剧的当前集。向上滑看下一部，向下滑回上一部；一集播完自动播
 * 下一集，本剧播完自动进入下一部。取流/解密和详情页进播放器是同一套。
 */
public class RecommendActivity extends Activity implements SurfaceHolder.Callback {

    private static final String TAG = "HgPhoneFeed";
    private static final int CAP = 1080;
    private static final long CONTROLS_IDLE_MS = 4000;
    private static final int SWIPE_DP = 72;

    private static final class Episode {
        String vid;
        int num;
    }

    private final List<Api.Series> dramas = new ArrayList<>();
    private final List<Episode> episodes = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Api api;
    private MediaCache cache;
    private EpisodePreparer preparer;
    private LibraryRepository library;

    private String feedSession = "";
    private int feedOffset;
    private boolean feedHasMore = true, feedLoading;
    private int dramaIndex;
    private int episodeIndex;
    private String seriesId = "", seriesTitle = "", seriesCover = "";
    private boolean favorite;

    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private boolean surfaceReady;
    private MediaPlayer player;
    private File pendingFile;
    private PreparationCancellation preparation;
    private int generation;

    private FrameLayout videoBox;
    private LinearLayout topBar, bottomBar;
    private TextView statusView, timeView, titleView, playPause;
    private SeekBar seekBar;
    private boolean dragging;
    private final Runnable hideControls = () -> setControlsVisible(false);

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        api = new Api(this);
        cache = new MediaCache(this);
        preparer = new EpisodePreparer(cache);
        library = LibraryRepository.get(this);
        buildUi();
        loadFeed();
    }

    @Override protected void onPause() {
        super.onPause();
        saveProgress();
        if (player != null && player.isPlaying()) player.pause();
        setControlsVisible(true);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        saveProgress();
        generation++;
        if (preparation != null) preparation.cancel();
        releasePlayer();
        ui.removeCallbacksAndMessages(null);
    }

    // ------------------------------------------------------------ 布局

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

        statusView = PhoneUi.text(this, "正在加载推荐…", 14, 0xFFFFFFFF);
        statusView.setGravity(Gravity.CENTER);
        statusView.setOnClickListener(v -> togglePlayPause());
        videoBox.addView(statusView, new FrameLayout.LayoutParams(-1, -1));

        topBar = PhoneUi.row(this);
        topBar.setBackgroundColor(0xB3000000);
        topBar.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 10),
                PhoneUi.dp(this, 12), PhoneUi.dp(this, 10));
        TextView back = PhoneUi.button(this, "我的", false);
        back.setOnClickListener(v -> startActivity(new Intent(this, MineActivity.class)));
        topBar.addView(back);
        titleView = PhoneUi.title(this, "", 14);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1);
        titleLp.leftMargin = PhoneUi.dp(this, 10);
        topBar.addView(titleView, titleLp);
        videoBox.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        bottomBar = PhoneUi.column(this);
        bottomBar.setBackgroundColor(0xB3000000);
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
        buttonRow.setPadding(0, PhoneUi.dp(this, 4), 0, 0);
        playPause = PhoneUi.button(this, "暂停", true);
        playPause.setOnClickListener(v -> togglePlayPause());
        buttonRow.addView(playPause);
        TextView picker = PhoneUi.button(this, "选集", false);
        LinearLayout.LayoutParams pickerLp = new LinearLayout.LayoutParams(-2, -2);
        pickerLp.leftMargin = PhoneUi.dp(this, 8);
        picker.setOnClickListener(v -> showEpisodePicker());
        buttonRow.addView(picker, pickerLp);
        buttonRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        TextView next = PhoneUi.button(this, "换一部", false);
        next.setOnClickListener(v -> stepDrama(1));
        buttonRow.addView(next);
        bottomBar.addView(buttonRow);

        videoBox.addView(bottomBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        videoBox.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            long startX, downAt;
            boolean seeking, swiped;

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        downY = event.getY();
                        downAt = System.currentTimeMillis();
                        startX = player == null ? 0 : player.getCurrentPosition();
                        seeking = false;
                        swiped = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getX() - downX;
                        float dy = event.getY() - downY;
                        if (!swiped && Math.abs(dy) > PhoneUi.dp(RecommendActivity.this, SWIPE_DP)
                                && Math.abs(dy) > Math.abs(dx)) {
                            swiped = true;
                            stepDrama(dy < 0 ? 1 : -1);
                            return true;
                        }
                        if (player != null && Math.abs(dx) > PhoneUi.dp(RecommendActivity.this, 18)
                                && Math.abs(dx) > Math.abs(dy)) {
                            seeking = true;
                            long delta = (long) (dx / Math.max(1, videoBox.getWidth()) * player.getDuration());
                            long target = Math.max(0, Math.min(player.getDuration(), startX + delta));
                            timeView.setText(format(target) + " / " + format(player.getDuration()));
                            seekBar.setProgress((int) target);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (seeking && player != null) {
                            player.seekTo(seekBar.getProgress());
                            scheduleHide();
                        } else if (!swiped && System.currentTimeMillis() - downAt < 300) {
                            setControlsVisible(topBar.getVisibility() != View.VISIBLE);
                        }
                        return true;
                }
                return false;
            }
        });

        setContentView(root);
        setControlsVisible(true);
    }

    private void setControlsVisible(boolean visible) {
        topBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        bottomBar.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) scheduleHide();
        else ui.removeCallbacks(hideControls);
    }

    private void scheduleHide() {
        ui.removeCallbacks(hideControls);
        if (player != null && player.isPlaying()) ui.postDelayed(hideControls, CONTROLS_IDLE_MS);
    }

    // ------------------------------------------------------------ 推荐流

    private void loadFeed() {
        if (feedLoading || !feedHasMore) return;
        feedLoading = true;
        final String session = feedSession;
        final int offset = feedOffset;
        new Thread(() -> {
            try {
                Api.FeedPage page = api.feed(session, offset);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    feedLoading = false;
                    feedSession = page.session;
                    feedOffset = page.offset;
                    feedHasMore = page.hasMore && !page.items.isEmpty();
                    if (page.items.isEmpty() && dramas.isEmpty()) {
                        statusView.setText("推荐暂时没有内容，稍后重试");
                        return;
                    }
                    dramas.addAll(page.items);
                    if (dramas.isEmpty()) return;
                    if (seriesId.isEmpty()) startDrama(0);
                });
            } catch (Exception error) {
                Log.w(TAG, "推荐加载失败", error);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    feedLoading = false;
                    if (dramas.isEmpty()) {
                        statusView.setText(error.getMessage() == null ? "推荐加载失败，轻点重试" : error.getMessage());
                        statusView.setOnClickListener(v -> loadFeed());
                    }
                });
            }
        }, "feed").start();
    }

    /** 上下一部 +1 / -1；到头了先补一页推荐。 */
    private void stepDrama(int delta) {
        int target = dramaIndex + delta;
        if (target < 0) {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("已经是第一部");
            ui.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()) statusView.setVisibility(View.GONE);
            }, 1200);
            return;
        }
        if (target >= dramas.size()) {
            if (feedHasMore) {
                loadFeed();
                statusView.setVisibility(View.VISIBLE);
                statusView.setText("正在加载下一部…");
            } else {
                target = 0;
            }
            if (target >= dramas.size()) return;
        }
        saveProgress();
        startDrama(target);
    }

    /** 切到第 position 部：拉集列表，从上次看到的那一集继续。 */
    private void startDrama(int position) {
        if (position < 0 || position >= dramas.size()) return;
        dramaIndex = position;
        Api.Series series = dramas.get(position);
        seriesId = series.seriesId;
        seriesTitle = series.title;
        seriesCover = series.cover == null ? "" : series.cover;
        episodes.clear();
        episodeIndex = 0;
        releasePlayer();
        favorite = false;
        statusView.setVisibility(View.VISIBLE);
        statusView.setText(series.title + "  正在读取集数…");
        updateTitle();
        final int request = ++generation;

        new Thread(() -> {
            try {
                JSONObject response = api.episodes(seriesId);
                JSONArray list = Api.parseEpisodes(response, seriesId);
                List<Episode> parsed = new ArrayList<>();
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item == null) continue;
                    Episode episode = new Episode();
                    episode.vid = item.optString("vid", "");
                    episode.num = item.optInt("num", i + 1);
                    if (!episode.vid.isEmpty()) parsed.add(episode);
                }
                ui.post(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    episodes.clear();
                    episodes.addAll(parsed);
                    if (episodes.isEmpty()) {
                        statusView.setText("这部剧暂时没有可播的集");
                        return;
                    }
                    int resume = PhoneProgress.lastEpisode(this, seriesId);
                    int start = 0;
                    for (int i = 0; i < episodes.size(); i++) {
                        if (episodes.get(i).num == resume) {
                            start = i;
                            break;
                        }
                    }
                    playEpisode(start);
                });
            } catch (Exception error) {
                Log.w(TAG, "集数加载失败", error);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    statusView.setText(error.getMessage() == null ? "集数读取失败" : error.getMessage());
                });
            }
        }, "feed-episodes").start();
    }

    // ------------------------------------------------------------ 播放

    private void playEpisode(int position) {
        if (position < 0 || position >= episodes.size()) {
            stepDrama(1);
            return;
        }
        saveProgress();
        episodeIndex = position;
        releasePlayer();
        final Episode episode = episodes.get(position);
        final int request = ++generation;
        if (preparation != null) preparation.cancel();
        final PreparationCancellation cancellation = new PreparationCancellation();
        preparation = cancellation;
        statusView.setVisibility(View.VISIBLE);
        statusView.setText("第 " + episode.num + " 集 准备中…");
        updateTitle();

        new Thread(() -> {
            try {
                JSONObject model = api.videoModel(episode.vid);
                JSONObject videoModel = Api.findVideoModel(model, episode.vid);
                if (videoModel == null) {
                    fail(request, "取流失败，请稍后重试");
                    return;
                }
                TrackPicker.Track track;
                try {
                    track = TrackPicker.pick(videoModel, CAP);
                } catch (TrackPicker.NoDecodableTrackException noTrack) {
                    JSONObject compatible = api.compatibleVideoModel(videoModel, episode.vid);
                    JSONObject compatibleModel = compatible == null ? null
                            : Api.findVideoModel(compatible, episode.vid);
                    if (compatibleModel == null) compatibleModel = compatible;
                    if (compatibleModel == null) throw noTrack;
                    track = TrackPicker.pick(compatibleModel, CAP);
                }
                if (request != generation || cancellation.cancelled()) return;
                final TrackPicker.Track selected = track;
                final int trackWidth = selected.width, trackHeight = selected.height;
                ui.post(() -> {
                    if (!isFinishing() && !isDestroyed()) setStageAspect(trackWidth, trackHeight);
                });
                preparer.prepare(episode.vid, selected, cancellation, new EpisodePreparer.Listener() {
                    @Override public void onProgress(String stage, int pct) {
                        post(request, () -> statusView.setText("第 " + episode.num + " 集 "
                                + stage + (pct > 0 && pct < 100 ? " " + pct + "%" : "")));
                    }
                    @Override public void onDone(File plain) {
                        post(request, () -> startPlayer(plain));
                    }
                    @Override public void onError(String message) {
                        fail(request, message);
                    }
                }, () -> TrackPicker.pick(Api.findVideoModel(api.videoModel(episode.vid), episode.vid), CAP));
            } catch (Exception error) {
                Log.w(TAG, "准备失败", error);
                fail(request, error.getMessage() == null || error.getMessage().isEmpty()
                        ? "取流失败，请稍后重试" : error.getMessage());
            }
        }, "feed-prepare").start();
    }

    private void startPlayer(File plain) {
        releasePlayer();
        pendingFile = plain;
        if (surfaceReady) attachPlayer();
        else statusView.setText("正在等待画面…");
    }

    private void attachPlayer() {
        File file = pendingFile;
        if (file == null || holder == null) return;
        try {
            final MediaPlayer mp = new MediaPlayer();
            mp.setDataSource(file.getAbsolutePath());
            mp.setSurface(holder.getSurface());
            mp.setOnPreparedListener(media -> {
                if (isFinishing() || isDestroyed()) {
                    media.release();
                    return;
                }
                player = media;
                if (media.getVideoWidth() > 0 && media.getVideoHeight() > 0) {
                    setStageAspect(media.getVideoWidth(), media.getVideoHeight());
                }
                long resume = PhoneProgress.resumeAt(this, seriesId, currentNum(), media.getDuration());
                if (resume > 0) media.seekTo((int) resume);
                media.start();
                statusView.setVisibility(View.GONE);
                playPause.setText("暂停");
                seekBar.setMax(media.getDuration());
                scheduleHide();
                tick();
            });
            mp.setOnCompletionListener(media -> onEpisodeEnd());
            mp.setOnErrorListener((media, what, extra) -> {
                fail(generation, "播放失败（" + what + "/" + extra + "）");
                return true;
            });
            mp.prepareAsync();
            statusView.setText("缓冲中…");
        } catch (Exception error) {
            Log.w(TAG, "播放器初始化失败", error);
            statusView.setText("播放失败，请重试");
        }
    }

    private int currentNum() {
        return episodes.isEmpty() ? 1 : episodes.get(Math.min(episodeIndex, episodes.size() - 1)).num;
    }

    /** 一集播完：本剧还有就下一集，没有就自动进下一部（这就是“不滑就自动往下看”）。 */
    private void onEpisodeEnd() {
        saveProgressAtDuration();
        if (episodeIndex + 1 < episodes.size()) playEpisode(episodeIndex + 1);
        else stepDrama(1);
    }

    private void togglePlayPause() {
        if (player == null) {
            if (pendingFile == null) playEpisode(episodeIndex);
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            playPause.setText("播放");
            saveProgress();
            setControlsVisible(true);
        } else {
            player.start();
            playPause.setText("暂停");
            scheduleHide();
        }
    }

    private void updateTitle() {
        if (episodes.isEmpty()) {
            titleView.setText(seriesTitle);
            return;
        }
        int num = episodes.get(Math.min(episodeIndex, episodes.size() - 1)).num;
        titleView.setText(seriesTitle + "  第 " + num + " 集");
    }

    private void setStageAspect(int videoWidth, int videoHeight) {
        if (videoBox == null || surfaceView == null || videoWidth <= 0 || videoHeight <= 0) return;
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        float scale = Math.min((float) screenWidth / videoWidth, (float) screenHeight / videoHeight);
        surfaceView.setLayoutParams(new FrameLayout.LayoutParams(
                Math.round(videoWidth * scale), Math.round(videoHeight * scale), Gravity.CENTER));
    }

    /** 选集弹窗：只列当前这部剧的集数。 */
    private void showEpisodePicker() {
        if (episodes.isEmpty()) return;
        ui.removeCallbacks(hideControls);
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = PhoneUi.column(this);
        panel.setBackground(PhoneUi.rounded(0xFF191C22, 16, 0xFF2A2E36, this));
        panel.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 14), PhoneUi.dp(this, 16), PhoneUi.dp(this, 8));
        TextView heading = PhoneUi.title(this, seriesTitle + " · 共 " + episodes.size() + " 集", 15);
        panel.addView(heading);
        TextView hint = PhoneUi.text(this, "当前第 " + currentNum() + " 集", 11, PhoneUi.DIM);
        hint.setPadding(0, PhoneUi.dp(this, 4), 0, 0);
        panel.addView(hint);

        ScrollView scroller = new ScrollView(this);
        LinearLayout grid = PhoneUi.column(this);
        grid.setPadding(0, PhoneUi.dp(this, 12), 0, PhoneUi.dp(this, 8));
        int columns = 6;
        int gap = PhoneUi.dp(this, 8);
        int cell = (PhoneUi.screenWidth(this) - PhoneUi.dp(this, 32) - gap * (columns - 1)) / columns;
        LinearLayout row = null;
        for (int i = 0; i < episodes.size(); i++) {
            if (i % columns == 0) {
                row = PhoneUi.row(this);
                row.setPadding(0, 0, 0, gap);
                grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            final int position = i;
            boolean current = i == episodeIndex;
            TextView cellView = PhoneUi.text(this, String.valueOf(episodes.get(i).num), 14,
                    current ? 0xFF17181C : PhoneUi.TEXT);
            cellView.setGravity(Gravity.CENTER);
            cellView.setPadding(0, PhoneUi.dp(this, 10), 0, PhoneUi.dp(this, 10));
            cellView.setBackground(current
                    ? PhoneUi.rounded(PhoneUi.ACCENT, 8, this)
                    : PhoneUi.rounded(PhoneUi.CARD, 8, 0x22FFFFFF, this));
            cellView.setOnClickListener(v -> {
                dialog.dismiss();
                playEpisode(position);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cell, -2);
            if (i % columns != 0) lp.leftMargin = gap;
            row.addView(cellView, lp);
        }
        scroller.addView(grid, new ScrollView.LayoutParams(-1, -2));
        panel.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1));
        dialog.setContentView(panel);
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
        dialog.setOnDismissListener(d -> scheduleHide());
    }

    // ------------------------------------------------------------ 进度

    private void tick() {
        ui.postDelayed(() -> {
            if (player == null) return;
            try {
                if (!dragging) {
                    int position = player.getCurrentPosition();
                    seekBar.setProgress(position);
                    timeView.setText(format(position) + " / " + format(player.getDuration()));
                }
                ui.postDelayed(this::tick, 500);
            } catch (IllegalStateException ignored) {
                // 播放器已释放。
            }
        }, 500);
    }

    private void saveProgress() {
        if (player == null || episodes.isEmpty() || seriesId.isEmpty()) return;
        try {
            PhoneProgress.save(this, seriesId, seriesTitle, seriesCover, currentNum(), player.getCurrentPosition(), player.getDuration());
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
        PhoneProgress.save(this, seriesId, seriesTitle, seriesCover, currentNum(), Math.max(0, duration - 1000), duration);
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
    }

    private void fail(int request, String message) {
        post(request, () -> {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText(message);
            statusView.setOnClickListener(v -> playEpisode(episodeIndex));
            setControlsVisible(true);
        });
    }

    private void post(int request, Runnable action) {
        ui.post(() -> {
            if (isFinishing() || isDestroyed() || request != generation) return;
            action.run();
        });
    }

    private static String format(long ms) {
        long total = Math.max(0, ms) / 1000;
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60);
    }

    // ------------------------------------------------------------ Surface

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (pendingFile != null && player == null) attachPlayer();
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        releasePlayer();
    }
}

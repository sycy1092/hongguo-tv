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
import android.widget.HorizontalScrollView;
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

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.cache.PlayProgress;
import cn.hongguo.tv.media.EpisodePreparer;
import cn.hongguo.tv.media.PreparationCancellation;
import cn.hongguo.tv.media.TrackPicker;

/**
 * 手机播放页：上半个 16:9 画面 + 选集条，触摸操作。
 *
 * 取流和 TV 版完全共用同一套：Api 取模型 → TrackPicker 挑可解码轨道 →
 * EpisodePreparer 整集下载解密进 MediaCache → MediaPlayer 播放明文 mp4。
 * 这样"已缓存"的集在手机和 TV 上是同一份文件逻辑，缓存上限也一致。
 */
public class PlayerActivity extends Activity implements SurfaceHolder.Callback {

    static final String EXTRA_SERIES_ID = "seriesId";
    static final String EXTRA_TITLE = "title";
    static final String EXTRA_EPISODES = "episodes";
    static final String EXTRA_INDEX = "index";

    private static final String TAG = "HgPhonePlay";
    private static final int CAP = 1080;

    private static final class Episode {
        String vid;
        int num;
    }

    private final List<Episode> episodes = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private Api api;
    private MediaCache cache;
    private PlayProgress progress;
    private EpisodePreparer preparer;

    private String seriesId, seriesTitle;
    private int index;

    private SurfaceView surfaceView;
    private SurfaceHolder holder;
    private boolean surfaceReady;
    private MediaPlayer player;
    private File pendingFile;
    private long pendingStartMs;

    private PreparationCancellation preparation;
    private int loadGeneration;

    private FrameLayout videoBox;
    private LinearLayout controls;
    private TextView statusView, timeView, titleView, backView, playPause;
    private SeekBar seekBar;
    private LinearLayout episodeStrip;
    private boolean dragging;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        seriesId = getIntent().getStringExtra(EXTRA_SERIES_ID);
        seriesTitle = getIntent().getStringExtra(EXTRA_TITLE);
        index = Math.max(0, getIntent().getIntExtra(EXTRA_INDEX, 0));
        parseEpisodes(getIntent().getStringExtra(EXTRA_EPISODES));

        api = new Api(this);
        cache = new MediaCache(this);
        progress = new PlayProgress(this);
        preparer = new EpisodePreparer(cache);

        buildUi();
        if (episodes.isEmpty()) {
            statusView.setText("没有可播的集");
            return;
        }
        play(index);
    }

    @Override protected void onPause() {
        super.onPause();
        saveProgress();
        if (player != null && player.isPlaying()) player.pause();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        saveProgress();
        loadGeneration++;
        if (preparation != null) preparation.cancel();
        releasePlayer();
        preparer = null;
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

        LinearLayout column = PhoneUi.column(this);
        column.setBackgroundColor(PhoneUi.BG);
        root.addView(column, new FrameLayout.LayoutParams(-1, -1));

        // 画面区域：比例跟视频走。短剧基本都是 1080x1920（9:16），
        // 按 16:9 的固定盒子放会把人拉宽，所以先按竖屏占位，拿到轨道信息后再精确调整。
        videoBox = new FrameLayout(this);
        videoBox.setBackgroundColor(Color.BLACK);
        column.addView(videoBox, new LinearLayout.LayoutParams(-1, 0));

        surfaceView = new SurfaceView(this);
        holder = surfaceView.getHolder();
        holder.addCallback(this);
        videoBox.addView(surfaceView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        setStageAspect(9, 16);

        // 中央状态：加载百分比 / 错误 / 暂停。
        statusView = PhoneUi.text(this, "", 14, 0xFFFFFFFF);
        statusView.setGravity(Gravity.CENTER);
        statusView.setOnClickListener(v -> togglePlayPause());
        videoBox.addView(statusView, new FrameLayout.LayoutParams(-1, -1));

        backView = PhoneUi.button(this, "返回", false);
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        backLp.setMargins(PhoneUi.dp(this, 12), PhoneUi.dp(this, 10), 0, 0);
        backView.setOnClickListener(v -> finish());
        videoBox.addView(backView, backLp);

        // 底部控制条：进度 + 时间 + 播放/暂停。
        controls = PhoneUi.column(this);
        controls.setBackgroundColor(0xB3000000);
        controls.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 6),
                PhoneUi.dp(this, 12), PhoneUi.dp(this, 6));
        LinearLayout controlRow = PhoneUi.row(this);
        playPause = PhoneUi.button(this, "暂停", true);
        playPause.setOnClickListener(v -> togglePlayPause());
        controlRow.addView(playPause);
        seekBar = new SeekBar(this);
        LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(0, -2, 1);
        seekLp.leftMargin = PhoneUi.dp(this, 10);
        controlRow.addView(seekBar, seekLp);
        timeView = PhoneUi.text(this, "00:00 / 00:00", 12, 0xFFE6E6E6);
        timeView.setPadding(PhoneUi.dp(this, 10), 0, 0, 0);
        controlRow.addView(timeView);
        controls.addView(controlRow);
        FrameLayout.LayoutParams controlsLp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        videoBox.addView(controls, controlsLp);

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser || player == null) return;
                timeView.setText(format(value) + " / " + format(player.getDuration()));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                if (player != null) player.seekTo(bar.getProgress());
            }
        });

        // 视频区手势：左右拖动定位，轻点显示/隐藏控制条。
        videoBox.setOnTouchListener(new View.OnTouchListener() {
            float downX;
            long startX;
            long downAt;
            boolean seeking;

            @Override public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX(); downAt = System.currentTimeMillis();
                        startX = player == null ? 0 : player.getCurrentPosition();
                        seeking = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (player == null) return true;
                        float dx = event.getX() - downX;
                        if (Math.abs(dx) > PhoneUi.dp(PlayerActivity.this, 18)) {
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
                        } else if (System.currentTimeMillis() - downAt < 300) {
                            controls.setVisibility(controls.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                        }
                        return true;
                }
                return false;
            }
        });

        // 下方信息区：放在可滚动容器里，竖屏画面占得多也够用。
        ScrollView lower = new ScrollView(this);
        lower.setBackgroundColor(PhoneUi.BG);
        LinearLayout below = PhoneUi.column(this);

        LinearLayout info = PhoneUi.column(this);
        info.setBackgroundColor(PhoneUi.BG);
        info.setPadding(PhoneUi.dp(this, 14), PhoneUi.dp(this, 10),
                PhoneUi.dp(this, 14), PhoneUi.dp(this, 12));
        titleView = PhoneUi.title(this, seriesTitle == null ? "" : seriesTitle, 16);
        info.addView(titleView);
        TextView hint = PhoneUi.text(this, "左右拖动画面可快进快退，轻点显示控制条", 11, PhoneUi.DIM);
        hint.setPadding(0, PhoneUi.dp(this, 4), 0, PhoneUi.dp(this, 8));
        info.addView(hint);
        below.addView(info, new LinearLayout.LayoutParams(-1, -2));

        // 选集条：横向滚动，当前集高亮。
        HorizontalScrollView scroller = new HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setBackgroundColor(PhoneUi.BG);
        scroller.setPadding(PhoneUi.dp(this, 10), 0, PhoneUi.dp(this, 10), PhoneUi.dp(this, 10));
        episodeStrip = PhoneUi.row(this);
        scroller.addView(episodeStrip, new HorizontalScrollView.LayoutParams(-2, -2));
        below.addView(scroller, new LinearLayout.LayoutParams(-1, -2));

        // 换集按钮 + 缓存说明，填满竖屏剩下的空间。
        LinearLayout actions = PhoneUi.row(this);
        actions.setPadding(PhoneUi.dp(this, 14), PhoneUi.dp(this, 10),
                PhoneUi.dp(this, 14), 0);
        TextView previous = PhoneUi.button(this, "上一集", false);
        previous.setOnClickListener(v -> play(index - 1));
        actions.addView(previous);
        TextView next = PhoneUi.button(this, "下一集", false);
        next.setOnClickListener(v -> play(index + 1));
        LinearLayout.LayoutParams nextLp = new LinearLayout.LayoutParams(-2, -2);
        nextLp.leftMargin = PhoneUi.dp(this, 8);
        actions.addView(next, nextLp);
        below.addView(actions, new LinearLayout.LayoutParams(-1, -2));

        TextView footer = PhoneUi.text(this, "看完自动播下一集；进度会记在本机，下次从这里继续", 11, PhoneUi.DIM);
        footer.setPadding(PhoneUi.dp(this, 14), PhoneUi.dp(this, 10), PhoneUi.dp(this, 14), PhoneUi.dp(this, 16));
        below.addView(footer);

        lower.addView(below, new ScrollView.LayoutParams(-1, -2));
        column.addView(lower, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        renderStrip();
        updateTitle();
    }

    private void renderStrip() {
        if (episodeStrip == null) return;
        episodeStrip.removeAllViews();
        for (int i = 0; i < episodes.size(); i++) {
            final int position = i;
            boolean current = i == index;
            TextView cell = PhoneUi.text(this, String.valueOf(episodes.get(i).num), 13,
                    current ? 0xFF17181C : PhoneUi.TEXT);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 7),
                    PhoneUi.dp(this, 12), PhoneUi.dp(this, 7));
            cell.setBackground(current
                    ? PhoneUi.rounded(PhoneUi.ACCENT, 8, this)
                    : PhoneUi.rounded(PhoneUi.CARD, 8, 0x22FFFFFF, this));
            cell.setOnClickListener(v -> play(position));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = PhoneUi.dp(this, 6);
            episodeStrip.addView(cell, lp);
        }
    }

    private void updateTitle() {
        if (episodes.isEmpty()) return;
        int num = episodes.get(Math.min(index, episodes.size() - 1)).num;
        titleView.setText((seriesTitle == null ? "" : seriesTitle + "  ") + "第 " + num + " 集");
    }

    /**
     * 按视频真实宽高摆画面，绝不拉伸。
     *
     * 短剧片源是 1080x1920（9:16），以前塞进 16:9 的固定盒子里所以人被拉宽了。
     * 现在：宽度撑满、高度按真实比例，总高最多占屏幕 70%（剩下的留给选集），
     * 超出就居中留黑边而不是裁切或变形。
     */
    private void setStageAspect(int videoWidth, int videoHeight) {
        if (videoBox == null || surfaceView == null || videoWidth <= 0 || videoHeight <= 0) return;
        int screenWidth = PhoneUi.screenWidth(this);
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        float aspect = (float) videoHeight / (float) videoWidth;
        int boxHeight = Math.round(Math.min(screenWidth * aspect, screenHeight * 0.70f));
        android.view.ViewGroup.LayoutParams boxParams = videoBox.getLayoutParams();
        if (boxParams != null) {
            boxParams.height = boxHeight;
            videoBox.setLayoutParams(boxParams);
        }
        int surfaceWidth = Math.min(screenWidth, Math.round(boxHeight / aspect));
        int surfaceHeight = Math.min(boxHeight, Math.round(surfaceWidth * aspect));
        surfaceView.setLayoutParams(new FrameLayout.LayoutParams(surfaceWidth, surfaceHeight, Gravity.CENTER));
    }

    /** 准备并播放第 position 集。取流和解密都在后台线程。 */
    private void play(int position) {
        if (position < 0 || position >= episodes.size()) return;
        index = position;
        updateTitle();
        renderStrip();
        saveProgress();
        releasePlayer();

        final Episode episode = episodes.get(position);
        final int request = ++loadGeneration;
        if (preparation != null) preparation.cancel();
        final PreparationCancellation cancellation = new PreparationCancellation();
        preparation = cancellation;
        statusView.setText("第 " + episode.num + " 集 准备中…");
        statusView.setVisibility(View.VISIBLE);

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
                if (request != loadGeneration || cancellation.cancelled()) return;
                final TrackPicker.Track selected = track;
                // 拿到轨道立刻按真实宽高摆画面，别等下载完才纠比例。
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
                        post(request, () -> startPlayer(plain, episode.num));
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
        }, "phone-prepare").start();
    }

    private void startPlayer(File plain, int num) {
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
                // 解码器报的真实尺寸最可靠（有些模型字段为空），以它为准再校正一次。
                if (media.getVideoWidth() > 0 && media.getVideoHeight() > 0) {
                    setStageAspect(media.getVideoWidth(), media.getVideoHeight());
                }
                long resume = progress.resumeAt(seriesId, currentNum(), media.getDuration());
                if (resume > 0) media.seekTo((int) resume);
                media.start();
                statusView.setVisibility(View.GONE);
                playPause.setText("暂停");
                seekBar.setMax(media.getDuration());
                tick();
            });
            mp.setOnCompletionListener(media -> onEpisodeEnd());
            mp.setOnErrorListener((media, what, extra) -> {
                fail(loadGeneration, "播放失败（" + what + "/" + extra + "），可换一集试试");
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
        return episodes.isEmpty() ? 1 : episodes.get(Math.min(index, episodes.size() - 1)).num;
    }

    private void onEpisodeEnd() {
        saveProgressAtDuration();
        if (index + 1 < episodes.size()) {
            play(index + 1);
        } else {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText("已是最后一集");
            playPause.setText("播放");
        }
    }

    private void togglePlayPause() {
        if (player == null) {
            if (pendingFile == null) play(index);
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            playPause.setText("播放");
            saveProgress();
        } else {
            player.start();
            playPause.setText("暂停");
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
                }
                ui.postDelayed(this::tick, 500);
            } catch (IllegalStateException ignored) {
                // 播放器已释放。
            }
        }, 500);
    }

    private void saveProgress() {
        if (player == null || episodes.isEmpty()) return;
        try {
            progress.save(seriesId, currentNum(), player.getCurrentPosition());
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
        progress.save(seriesId, currentNum(), Math.max(0, duration - 1000));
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
        if (pendingFile != null && player == null) attachPlayer();
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        releasePlayer();
    }
}

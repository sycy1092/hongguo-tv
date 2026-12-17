package cn.hongguo.tv.ui;

import android.media.MediaPlayer;
import android.view.SurfaceView;

import java.io.File;

/** Android 6+ 的系统播放器实现（原有行为，带 setPlaybackParams 倍速）。 */
final class MediaPlayback implements TvPlayback {

    private final MediaPlayer mp = new MediaPlayer();

    @Override
    public void setSource(SurfaceView surface, File file) {
        try {
            mp.setDisplay(surface.getHolder());
            mp.setDataSource(file.getAbsolutePath());
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    @Override
    public void setCallback(final Callback callback) {
        mp.setOnPreparedListener(m -> callback.onPrepared());
        mp.setOnCompletionListener(m -> callback.onCompletion());
        mp.setOnSeekCompleteListener(m -> callback.onSeekComplete());
        mp.setOnVideoSizeChangedListener((m, w, h) -> callback.onVideoSize(w, h));
        mp.setOnErrorListener((m, what, extra) -> {
            callback.onError(what + "/" + extra);
            return true;
        });
    }

    @Override
    public void prepare() {
        mp.prepareAsync();
    }

    @Override
    public void start() {
        mp.start();
    }

    @Override
    public void pause() {
        try { mp.pause(); } catch (IllegalStateException ignored) { }
    }

    @Override
    public boolean isPlaying() {
        try { return mp.isPlaying(); } catch (IllegalStateException error) { return false; }
    }

    @Override
    public void seekTo(int ms) {
        try { mp.seekTo(ms); } catch (IllegalStateException ignored) { }
    }

    @Override
    public int getCurrentPosition() {
        try { return mp.getCurrentPosition(); } catch (IllegalStateException error) { return 0; }
    }

    @Override
    public int getDuration() {
        try { return mp.getDuration(); } catch (IllegalStateException error) { return 0; }
    }

    @Override
    public void setSpeed(float speed) {
        try {
            boolean wasPlaying = mp.isPlaying();
            android.media.PlaybackParams params = mp.getPlaybackParams();
            params.setSpeed(speed);
            mp.setPlaybackParams(params);
            // 暂停状态下 setPlaybackParams 可能把播放拉起来。
            if (!wasPlaying) mp.pause();
        } catch (Throwable ignored) { }
    }

    @Override
    public void release() {
        try {
            mp.setOnPreparedListener(null);
            mp.setOnCompletionListener(null);
            mp.setOnErrorListener(null);
            mp.setOnVideoSizeChangedListener(null);
            mp.setOnSeekCompleteListener(null);
            mp.release();
        } catch (Throwable ignored) { }
    }
}

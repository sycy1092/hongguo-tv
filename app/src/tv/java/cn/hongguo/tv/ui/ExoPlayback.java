package cn.hongguo.tv.ui;

import android.content.Context;
import android.net.Uri;
import android.view.SurfaceView;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.PlaybackParameters;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.video.VideoSize;

import java.io.File;

/**
 * Android 5 的播放内核。
 *
 * <p>系统 MediaPlayer 的 PlaybackParams 是 API 23 才有的，Android 5 上没法调倍速；
 * ExoPlayer 走系统 MediaCodec 硬解，音频变速用自带的 Sonic（保持音调），
 * 所以 0.75~3 倍速都能用。
 */
final class ExoPlayback implements TvPlayback {

    private final ExoPlayer player;
    private Callback callback;
    private boolean preparedOnce;

    ExoPlayback(Context context) {
        player = new ExoPlayer.Builder(context).build();
    }

    @Override
    public void setSource(SurfaceView surface, File file) {
        player.setVideoSurfaceView(surface);
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)));
    }

    @Override
    public void setCallback(final Callback callback) {
        this.callback = callback;
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY && !preparedOnce) {
                    preparedOnce = true;
                    callback.onPrepared();
                } else if (state == Player.STATE_ENDED) {
                    callback.onCompletion();
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                String message = error.getErrorCodeName();
                callback.onError(message == null || message.isEmpty() ? "播放失败" : message);
            }

            @Override
            public void onVideoSizeChanged(VideoSize size) {
                callback.onVideoSize(size.width, size.height);
            }

            @Override
            public void onPositionDiscontinuity(Player.PositionInfo oldPosition,
                                                Player.PositionInfo newPosition, int reason) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) callback.onSeekComplete();
            }
        });
    }

    @Override
    public void prepare() {
        player.prepare();
    }

    @Override
    public void start() {
        player.play();
    }

    @Override
    public void pause() {
        player.pause();
    }

    @Override
    public boolean isPlaying() {
        return player.isPlaying();
    }

    @Override
    public void seekTo(int ms) {
        player.seekTo(ms);
    }

    @Override
    public int getCurrentPosition() {
        return (int) Math.max(0, player.getCurrentPosition());
    }

    @Override
    public int getDuration() {
        long duration = player.getDuration();
        if (duration == C.TIME_UNSET || duration < 0) return 0;
        return (int) duration;
    }

    @Override
    public void setSpeed(float speed) {
        player.setPlaybackParameters(new PlaybackParameters(speed));
    }

    @Override
    public void release() {
        try { player.release(); } catch (Throwable ignored) { }
    }
}

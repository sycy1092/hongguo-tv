package cn.hongguo.tv.ui;

import android.view.SurfaceView;

import java.io.File;

/**
 * TV 播放内核抽象。
 *
 * <p>Android 6+ 走系统 MediaPlayer（有 setPlaybackParams，倍速可用）；
 * Android 5 的系统 MediaPlayer 没有倍速 API，改用 ExoPlayer：
 * 它同样用系统 MediaCodec 硬解，音频变速用自带的 Sonic，0.75~3 倍速都能用。
 */
interface TvPlayback {

    interface Callback {
        void onPrepared();
        void onCompletion();
        void onError(String message);
        void onSeekComplete();
        void onVideoSize(int width, int height);
    }

    void setSource(SurfaceView surface, File file);

    void setCallback(Callback callback);

    void prepare();

    void start();

    void pause();

    boolean isPlaying();

    void seekTo(int ms);

    int getCurrentPosition();

    int getDuration();

    void setSpeed(float speed);

    void release();
}

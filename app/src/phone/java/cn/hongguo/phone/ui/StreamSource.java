package cn.hongguo.phone.ui;

import android.media.MediaPlayer;

/**
 * 只在 Android 6+ 的流式播放路径里加载：把 StreamingEpisode 交出来的
 * MediaDataSource 挂到 MediaPlayer 上。单独放一个类，避免 Android 5
 * 设备在加载 PlayerActivity/RecommendActivity 时碰到 MediaDataSource。
 */
final class StreamSource {

    private StreamSource() {
    }

    static void setDataSource(MediaPlayer player, Object source) throws Exception {
        player.setDataSource((android.media.MediaDataSource) source);
    }

    static void close(Object source) {
        if (source instanceof android.media.MediaDataSource) {
            try {
                ((android.media.MediaDataSource) source).close();
            } catch (Exception ignored) {
            }
        }
    }
}

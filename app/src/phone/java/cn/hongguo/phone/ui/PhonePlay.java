package cn.hongguo.phone.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.PlayProgress;

/**
 * 直接开播：任何列表点一下就进播放页，不再过详情页。
 *
 * 起始集按本机观看进度（PlayProgress）取上次看到的那一集，没有就从第 1 集开始；
 * 播放器自己还会从上次的秒数续播。集数列表只在这条后台线程里拉一次。
 */
final class PhonePlay {

    interface Fail {
        void onFail(String message);
    }

    private PhonePlay() {}

    static void open(final Activity activity, final Api api, final String seriesId,
                     final String title, final String cover, final Fail fail) {
        final Handler ui = new Handler(Looper.getMainLooper());
        final int last = new PlayProgress(activity).episode(seriesId);
        new Thread(() -> {
            try {
                JSONArray list = Api.parseEpisodes(api.episodes(seriesId), seriesId);
                ui.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (list.length() == 0) {
                        if (fail != null) fail.onFail("这部剧暂时没有可播放的集数");
                        return;
                    }
                    Intent intent = new Intent(activity, PlayerActivity.class);
                    intent.putExtra(PlayerActivity.EXTRA_SERIES_ID, seriesId);
                    intent.putExtra(PlayerActivity.EXTRA_TITLE, title);
                    intent.putExtra(PlayerActivity.EXTRA_COVER, cover);
                    intent.putExtra(PlayerActivity.EXTRA_EPISODES, list.toString());
                    intent.putExtra(PlayerActivity.EXTRA_INDEX, 0);
                    if (last > 0) intent.putExtra(PlayerActivity.EXTRA_NUM, last);
                    activity.startActivity(intent);
                });
            } catch (Exception error) {
                final String message = error.getMessage() == null ? "打开失败，再点一次试试" : error.getMessage();
                ui.post(() -> {
                    if (fail != null) fail.onFail(message);
                });
            }
        }, "phone-open-play").start();
    }
}

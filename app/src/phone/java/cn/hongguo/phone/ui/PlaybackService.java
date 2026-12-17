package cn.hongguo.phone.ui;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * 播放时挂一个前台服务：切到别的 App 或锁屏后进程不被回收，视频/音频继续。
 * 通知栏显示当前剧集，点通知回到播放页；退出播放页（finish）时停止。
 */
public final class PlaybackService extends Service {
    private static final String CHANNEL = "hg_playback";
    private static final int NOTIFICATION_ID = 0x5A01;
    private static final String EXTRA_TITLE = "title";
    private static volatile String lastTitle = "";

    public static void ensure(Context context, String title) {
        lastTitle = title == null ? "" : title;
        Intent intent = new Intent(context, PlaybackService.class).putExtra(EXTRA_TITLE, lastTitle);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception ignored) {
            // 后台启动前台服务受限时不影响播放本身。
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, PlaybackService.class));
        } catch (Exception ignored) {
        }
    }

    public static String lastTitle() {
        return lastTitle;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String title = intent.getStringExtra(EXTRA_TITLE);
            if (title != null) lastTitle = title;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL, "后台播放", NotificationManager.IMPORTANCE_LOW);
                channel.setShowBadge(false);
                manager.createNotificationChannel(channel);
            }
        }
        try {
            startForeground(NOTIFICATION_ID, build());
        } catch (Exception ignored) {
        }
        return START_STICKY;
    }

    private Notification build() {
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Intent open = new Intent(this, PlayerActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pending = PendingIntent.getActivity(this, 0, open, flags);
        builder.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("红果短剧")
                .setContentText(lastTitle.isEmpty() ? "正在播放" : lastTitle)
                .setContentIntent(pending)
                .setOngoing(true)
                .setShowWhen(false);
        return builder.build();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}

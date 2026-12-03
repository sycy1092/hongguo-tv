package cn.hongguo.phone.ui;

import android.content.Context;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.cache.HistoryStore;
import cn.hongguo.tv.cache.WatchRecord;

/**
 * 手机端写观看进度：把剧名和封面一起写进去。
 *
 * TV 的 PlayProgress.save 只收（剧 ID、集、位置），不带剧名和封面，
 * 结果「我的 → 观看历史」里只能显示一串数字 ID。这里直接写 HistoryStore
 * 的完整记录，登录后 LibraryRepository 同步时也能带上这些字段。
 */
final class PhoneProgress {

    private PhoneProgress() {}

    static void save(Context context, String seriesId, String title, String cover,
                     int episode, long position, long duration) {
        if (seriesId == null || seriesId.isEmpty() || episode <= 0) return;
        WatchRecord record = new WatchRecord();
        record.seriesId = seriesId;
        record.title = title == null ? "" : title;
        record.cover = cover == null ? "" : cover;
        record.episode = episode;
        record.position = Math.max(0, position);
        record.duration = Math.max(0, duration);
        record.watchedAt = System.currentTimeMillis();
        String owner = Account.load(context).libraryKey();
        HistoryStore.get(context).merge(owner, record, false);
    }

    static int lastEpisode(Context context, String seriesId) {
        WatchRecord record = HistoryStore.get(context).find(Account.load(context).libraryKey(), seriesId);
        return record == null ? 1 : record.episode;
    }

    static long resumeAt(Context context, String seriesId, int episode, long durationMs) {
        WatchRecord record = HistoryStore.get(context).find(Account.load(context).libraryKey(), seriesId);
        if (record == null || record.episode != episode) return 0;
        return durationMs > 0 ? Math.min(record.position, Math.max(0, durationMs - 300)) : record.position;
    }
}

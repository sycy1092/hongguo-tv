package cn.hongguo.phone.ui;

import android.content.Context;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.cache.HistoryStore;
import cn.hongguo.tv.cache.LibraryRepository;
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

    static void save(Context context, String seriesId, String title, String cover, String vid,
                     int episode, long position, long duration) {
        save(context, seriesId, title, cover, vid, episode, position, duration, true);
    }

    /**
     * flush=true 立即上传；flush=false 只落本机，由 LibraryRepository 稍后合并上传
     * （播放中每 10 秒落一次进度时用 false，别每次都打一遍同步接口）。
     */
    static void save(Context context, String seriesId, String title, String cover, String vid,
                     int episode, long position, long duration, boolean flush) {
        if (seriesId == null || seriesId.isEmpty() || episode <= 0) return;
        WatchRecord record = new WatchRecord();
        record.seriesId = seriesId;
        record.title = title == null ? "" : title;
        record.cover = cover == null ? "" : cover;
        record.vid = vid == null ? "" : vid;
        record.episode = episode;
        record.position = Math.max(0, position);
        record.duration = Math.max(0, duration);
        record.watchedAt = System.currentTimeMillis();
        // 走 LibraryRepository.save：会把记录标成待同步并触发上传。
        // 之前直接 merge(..., false) 只写本机、pending=0，云端永远收不到，
        // 桌面端/其他设备也就看不到手机端看过的剧。
        LibraryRepository.get(context).save(record, flush);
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

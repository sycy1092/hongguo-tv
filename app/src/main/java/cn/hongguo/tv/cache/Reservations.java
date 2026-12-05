package cn.hongguo.tv.cache;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.account.AccountApi;

/**
 * 账号预约列表：读取 `/reading/user/subscribe/list/v1/` 的待上线与已上线两个分区。
 *
 * 解析单独抽出来，方便用合成 JSON 跑 JVM 单测；写入（预约/取消）上游仍是关闭状态，
 * 电脑版也只做了读取核对，所以这里同样只读。
 */
public final class Reservations {

    private Reservations() {}

    public static final class Item {
        public String id = "", title = "", cover = "", note = "";
        public int episodeCount;
        public long publishAt;
        public boolean online;
    }

    /** 一页 20 条，最多取两页（40 条）足够手机端浏览。 */
    static final int PAGE = 20;
    private static final int MAX_PAGES = 2;

    public static List<Item> fetch(AccountApi api, Account account) throws IOException {
        List<Item> all = new ArrayList<>();
        for (boolean online : new boolean[]{false, true}) {
            int offset = 0;
            for (int page = 0; page < MAX_PAGES; page++) {
                JSONObject root = api.subscribeList(account, online, offset);
                List<Item> items = parse(root, online);
                all.addAll(items);
                int next = nextOffset(root);
                if (next <= offset) break;
                offset = next;
            }
        }
        return all;
    }

    /** 解析一页；结构不认识时抛 IllegalArgumentException，调用方当作"暂时读不到"。 */
    static List<Item> parse(JSONObject root, boolean online) throws IOException {
        List<Item> out = new ArrayList<>();
        if (root == null || root.optInt("code", -1) != 0) throw new IOException("预约列表暂时读不到");
        JSONObject data = root.optJSONObject("data");
        if (data == null) throw new IOException("预约列表暂时读不到");
        JSONArray rows = data.optJSONArray("subscribe_items");
        if (rows == null) return out;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            if (!row.optBoolean("has_subscribed", true)) continue;
            JSONObject detail = row.optJSONObject("subscribe_data");
            JSONObject video = detail == null ? null : detail.optJSONObject("video_detail");
            String seriesId = identity(detail == null ? "" : detail.optString("series_id", ""));
            if (seriesId.isEmpty()) seriesId = identity(row.optString("series_id", ""));
            String reservation = identity(row.optString("item_id", ""));
            String title = text(video == null ? "" : video.optString("series_title", ""));
            if (title.isEmpty() && detail != null) title = text(detail.optString("title", ""));
            if (title.isEmpty()) title = text(row.optString("name", row.optString("item_desc", "")));
            if (title.isEmpty() || (seriesId.isEmpty() && reservation.isEmpty())) continue;
            Item item = new Item();
            item.id = seriesId.isEmpty() ? reservation : seriesId;
            item.title = title;
            item.cover = text(video == null ? "" : video.optString("series_cover", ""));
            if (item.cover.isEmpty() && detail != null) item.cover = text(detail.optString("cover", ""));
            if (item.cover.isEmpty()) item.cover = text(row.optString("cover", ""));
            item.note = text(row.optString("sub_info", ""));
            item.episodeCount = Math.max(0, video == null ? 0 : video.optInt("episode_cnt", 0));
            item.publishAt = stamp(row.optLong("schedule_publish_time", 0));
            if (item.publishAt == 0) item.publishAt = stamp(row.optLong("expected_publish_time", 0));
            // 行内状态优先（有的响应在待上线分区里也带已上线条目），没有就用请求的分区。
            item.online = row.has("is_online") ? row.optBoolean("is_online") : online;
            out.add(item);
        }
        return out;
    }

    private static int nextOffset(JSONObject root) {
        JSONObject data = root == null ? null : root.optJSONObject("data");
        if (data == null || !data.optBoolean("has_more", false)) return -1;
        int next = data.optInt("next_offset", -1);
        return next > 0 && next <= 2000 ? next : -1;
    }

    private static String identity(String value) {
        String text = value == null ? "" : value.trim();
        return text.matches("[1-9][0-9]{7,18}") ? text : "";
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    /** 上游时间戳可能给秒也可能给毫秒，统一成毫秒。 */
    private static long stamp(long value) {
        if (value <= 0) return 0;
        if (value < 100000000000L) return value * 1000;
        return value;
    }
}

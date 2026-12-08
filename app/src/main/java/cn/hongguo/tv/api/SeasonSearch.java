package cn.hongguo.tv.api;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 搜索分页与候选解析的只读边界，便于在无网络 JVM 中验证官方数据形状。 */
public final class SeasonSearch {
    public interface Source { JSONObject load(Map<String, String> query) throws IOException; }
    /** 最近一次搜索的形态，写进诊断文件用（手机看不到 logcat）。 */
    public static volatile String lastDiagnostics = "";
    private SeasonSearch() { }

    public static List<Api.Series> find(String query, Source source) throws IOException {
        return find(query, source, 4);
    }

    /** maxPages=1 时只翻第一页，用于「预热」这类不能抢带宽的场景。 */
    public static List<Api.Series> find(String query, Source source, int maxPages) throws IOException {
        if (query == null || query.trim().isEmpty() || query.length() > 80 || source == null) throw SeasonMatcher.unavailable();
        List<Api.Series> out = new ArrayList<>(); Set<String> seen = new HashSet<>();
        String offset = "0", passback = "", searchId = "";
        int pages = Math.max(1, Math.min(12, maxPages));
        for (int page = 0; page < pages; page++) {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("query", query); q.put("tab_name", "feed"); q.put("tab_type", "29"); q.put("search_source", "1");
            q.put("offset", offset); q.put("count", "0"); q.put("use_correct", "false");
            if (!passback.isEmpty()) q.put("passback", passback);
            if (!searchId.isEmpty()) q.put("search_id", searchId);
            JSONObject raw;
            try { raw = source.load(q); }
            catch (IOException error) { throw SeasonMatcher.unavailable(); }
            if (raw == null || raw.optInt("code", 0) != 0) throw SeasonMatcher.unavailable();
            JSONArray tabs = raw.optJSONArray("search_tabs");
            if (tabs == null) throw SeasonMatcher.unavailable();
            if (tabs.length() == 0) break;
            // 桌面端只取「剧集」tab（tab_type=29），综合 tab(11) 里全是别家剧的推荐位。
            JSONObject tab = null;
            StringBuilder seenTabs = new StringBuilder();
            for (int i = 0; i < tabs.length(); i++) {
                JSONObject candidate = tabs.optJSONObject(i);
                if (candidate == null) continue;
                String type = candidate.optString("tab_type", "");
                if (seenTabs.length() > 0) seenTabs.append(',');
                seenTabs.append(type);
                if ("29".equals(type)) { tab = candidate; break; }
            }
            lastDiagnostics = "tabs=[" + seenTabs + "] picked=" + (tab != null)
                    + " rows=" + (tab == null ? -1 : (tab.optJSONArray("data") == null ? -1 : tab.optJSONArray("data").length()))
                    + " hasMore=" + (tab != null && tab.optBoolean("has_more", false));
            if (tab == null) tab = tabs.optJSONObject(0);
            JSONArray rows = tab == null ? null : tab.optJSONArray("data");
            if (rows == null) throw SeasonMatcher.unavailable();
            for (int i = 0; i < rows.length() && out.size() < 120; i++) {
                JSONObject cell = rows.optJSONObject(i);
                if (cell == null) continue;
                Object videos = cell.opt("video_data");
                if (videos instanceof JSONArray) {
                    JSONArray array = (JSONArray) videos;
                    for (int k = 0; k < array.length() && out.size() < 120; k++) add(out, seen, array.optJSONObject(k), cell);
                } else if (videos instanceof JSONObject) add(out, seen, (JSONObject) videos, cell);
                if (out.size() < 120) add(out, seen, cell, cell);
            }
            if (out.size() >= 120 || !tab.optBoolean("has_more", false) || rows.length() == 0) break;
            String nextOffset = tab.isNull("next_offset") ? "" : tab.optString("next_offset", "");
            String nextPassback = tab.optString("passback", passback);
            if (nextOffset.isEmpty() || (offset.equals(nextOffset) && passback.equals(nextPassback))) throw SeasonMatcher.unavailable();
            offset = nextOffset; passback = nextPassback; searchId = tab.optString("search_id", searchId);
        }
        return out;
    }

    private static void add(List<Api.Series> out, Set<String> seen, JSONObject video, JSONObject cell) {
        if (video == null) return;
        JSONObject detail = video.optJSONObject("video_detail");
        if (detail == null) detail = cell.optJSONObject("video_detail");
        // 综合 tab 也有小说的 numeric book_id，集数仅用来确认剧集形状。
        boolean seriesShape = !video.optString("series_id", "").isEmpty()
                || (detail != null && !detail.optString("series_id", "").isEmpty())
                || video.optInt("episode_cnt", 0) > 0 || (detail != null && detail.optInt("episode_cnt", 0) > 0);
        if (!seriesShape) return;
        String sid = video.optString("series_id", video.optString("book_id", ""));
        if (sid.isEmpty() && detail != null) sid = detail.optString("series_id", detail.optString("book_id", ""));
        if (sid.isEmpty()) sid = cell.optString("book_id", cell.optString("search_result_id", ""));
        String title = video.optString("title", video.optString("series_title", ""));
        if (title.isEmpty() && detail != null) title = detail.optString("series_title", detail.optString("title", ""));
        if (title.isEmpty()) {
            JSONObject highlight = cell.optJSONObject("search_high_light");
            JSONObject titleNode = highlight == null ? null : highlight.optJSONObject("title");
            if (titleNode != null) title = titleNode.optString("text", "");
        }
        title = title.replaceAll("<[^>]+>", "").trim();
        if (!SeasonMatcher.validId(sid) || title.isEmpty() || !seen.add(sid)) return;
        Api.Series candidate = new Api.Series(); candidate.seriesId = sid;
        candidate.title = title.length() > 200 ? title.substring(0, 200) : title;
        out.add(candidate);
    }
}
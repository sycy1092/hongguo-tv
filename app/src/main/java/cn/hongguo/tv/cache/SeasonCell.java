package cn.hongguo.tv.cache;

import cn.hongguo.tv.api.Api;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 官方「系列剧」单元（plan/v）直接给出的季列表。
 *
 * <p>原版 App 的选集面板就是读这里：每项带 season_index、episode_cnt、封面和热度，
 * 一次请求拿全，不需要先搜索再逐个校验，也就不会因为搜索分页少几条而丢季。</p>
 */
public final class SeasonCell {
    private SeasonCell() {
    }

    /** 官方系列剧；任何异常都返回空列表，调用方自己回退到官方详情链路。 */
    public static List<SeasonRepository.Season> read(Api api, String seriesId) {
        List<SeasonRepository.Season> out = new ArrayList<>();
        if (api == null || seriesId == null || seriesId.isEmpty()) return out;
        try {
            JSONArray rows = api.seasonCell(seriesId);
            if (rows == null) return out;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String sid = row.optString("series_id", "");
                int index = row.optInt("season_index", 0);
                int count = row.optInt("episode_cnt", 0);
                // 未上线的一季没有集数，留着只会让后续读详情失败。
                if (sid.isEmpty() || index <= 0 || count <= 0) continue;
                Api.Series series = new Api.Series();
                series.seriesId = sid;
                series.title = row.optString("title", "");
                series.cover = row.optString("cover", "");
                series.intro = row.optString("video_desc", "");
                series.episodeCount = count;
                series.hot = heat(row);
                out.add(SeasonRepository.Season.of(index, series, 1));
            }
            Collections.sort(out, (a, b) -> Integer.compare(a.number, b.number));
        } catch (Exception ignored) {
        }
        return out;
    }

    /**
     * 直接把官方「系列剧」cell 转成季概览（桌面版 season_cell 和手机版读的是同一个接口）。
     *
     * <p>cell 里没有当前季时（单季剧，或上游没给这个单元），只放当前季一项；
     * 不再按标题去搜索结果里拼季列表。</p>
     */
    public static SeasonRepository.Overview overview(Api api, String seriesId,
                                                     String title, String cover, int episodeCount) {
        List<SeasonRepository.Season> items = new ArrayList<>(read(api, seriesId));
        boolean hasCurrent = false;
        for (SeasonRepository.Season item : items) {
            if (seriesId.equals(item.series.seriesId)) {
                hasCurrent = true;
                break;
            }
        }
        if (!hasCurrent) {
            Api.Series current = new Api.Series();
            current.seriesId = seriesId;
            current.title = title == null ? "" : title;
            current.cover = cover == null ? "" : cover;
            current.episodeCount = Math.max(0, episodeCount);
            int number = cn.hongguo.tv.api.SeasonMatcher.parseTitle(current.title).index;
            if (number <= 0) number = 1;
            items.add(SeasonRepository.Season.of(number, current, 1));
        }
        return SeasonRepository.Overview.of(seriesId, items, "official-cell");
    }

    /** sub_title_list 里 data_type=27 的是热度文案。 */
    private static String heat(JSONObject row) {
        JSONArray subs = row.optJSONArray("sub_title_list");
        if (subs == null) return "";
        for (int i = 0; i < subs.length(); i++) {
            JSONObject item = subs.optJSONObject(i);
            if (item != null && item.optInt("data_type", 0) == 27) {
                String text = item.optString("content", "");
                return text.length() > 40 ? text.substring(0, 40) : text;
            }
        }
        return "";
    }
}

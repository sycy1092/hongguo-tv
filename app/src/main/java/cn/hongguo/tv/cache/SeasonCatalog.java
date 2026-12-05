package cn.hongguo.tv.cache;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.api.SeasonMatcher;

/**
 * 多季信息：照桌面端 service/seasons.py 的做法找「同一部剧的其他季」。
 *
 * 优先用官方关联（详情里的 related_album_id + season_index），拿不到就退回标题家族匹配
 * （同一 base、标题里带季号）。只用于选集弹窗的季切换和「播完本季自动跳下一季」，
 * 拿不到就当单季处理，绝不因此报错。
 */
public final class SeasonCatalog {

    /** 只读边界：季详情 + 搜索，方便电视端和手机端共用同一套判定。 */
    public interface Source {
        Map<String, SeasonMatcher.Metadata> details(List<String> ids) throws IOException;
        List<Api.Series> search(String query) throws IOException;
    }

    public static final class Season {
        public final int index;
        public final String seriesId, title;
        public final int count;

        Season(int index, String seriesId, String title, int count) {
            this.index = index;
            this.seriesId = seriesId;
            this.title = title;
            this.count = count;
        }
    }

    private SeasonCatalog() {}

    public static List<Season> overview(Api api, String seriesId, String title) throws IOException {
        if (api == null) return Collections.emptyList();
        return overview(new Source() {
            @Override public Map<String, SeasonMatcher.Metadata> details(List<String> ids) throws IOException {
                return api.seasonDetails(ids);
            }
            @Override public List<Api.Series> search(String query) throws IOException {
                return api.seasonSearch(query);
            }
        }, seriesId, title);
    }

    public static List<Season> overview(Source source, String seriesId, String title) throws IOException {
        if (source == null || seriesId == null || seriesId.isEmpty()) return Collections.emptyList();
        Map<Integer, Season> found = new LinkedHashMap<>();
        SeasonMatcher.Metadata current = metadata(source, seriesId);
        SeasonMatcher.Title parsed = SeasonMatcher.parseTitle(title == null ? "" : title);
        int currentIndex = current != null && current.seasonIndex > 0
                ? current.seasonIndex
                : (parsed.index > 0 ? parsed.index : 1);
        found.put(currentIndex, new Season(currentIndex, seriesId, title == null ? "" : title,
                current == null ? 0 : current.series.episodeCount));

        if (parsed.base.isEmpty() || parsed.base.length() > 80) return sorted(found);

        // 桌面端 discoveryQuery：base 里带「:」这类分隔时，用分隔符前面那截去搜，
        // 否则搜「剧名 副标题」只能搜到它自己。
        String query = parsed.base;
        int cut = firstSeparator(query);
        if (cut > 2) query = query.substring(0, cut).trim();
        List<Api.Series> candidates;
        try {
            candidates = source.search(query);
            android.util.Log.i("HgSeason", "search " + query + " n=" + (candidates == null ? -1 : candidates.size()));
            if (candidates == null || candidates.size() <= 1) {
                candidates = source.search(parsed.base);
                android.util.Log.i("HgSeason", "search " + parsed.base + " n=" + (candidates == null ? -1 : candidates.size()));
            }
        } catch (IOException error) {
            android.util.Log.w("HgSeason", "season search failed", error);
            return sorted(found);
        }
        if (candidates == null || candidates.isEmpty()) return sorted(found);

        for (Api.Series candidate : candidates) {
            if (candidate == null || candidate.seriesId.isEmpty() || candidate.seriesId.equals(seriesId)) continue;
            SeasonMatcher.Title row = SeasonMatcher.parseTitle(candidate.title);
            boolean sameFamily = row.index > 0 && key(row.base).equals(key(parsed.base));
            if (!sameFamily) continue;
            int index = row.index;
            if (index <= 0 || found.containsKey(index)) continue;
            found.put(index, new Season(index, candidate.seriesId, candidate.title, candidate.episodeCount));
        }
        return sorted(found);
    }

    private static int firstSeparator(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == ':' || c == '\uFF1A' || c == ',' || c == '\uFF0C'
                    || c == '\u00B7' || c == '|' || c == '\u4E28') {
                return i;
            }
        }
        return -1;
    }

    /** 标题家族键：去掉标点和空白，只留文字数字（季号已由 parseTitle 剥掉）。 */
    public static String key(String value) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isLetterOrDigit(c) || (c >= 0x4E00 && c <= 0x9FFF)) {
                out.append(Character.toLowerCase(c));
            }
        }
        return out.toString();
    }

    private static List<Season> sorted(Map<Integer, Season> found) {
        List<Season> seasons = new ArrayList<>(found.values());
        Collections.sort(seasons, (left, right) -> Integer.compare(left.index, right.index));
        return seasons;
    }

    private static SeasonMatcher.Metadata metadata(Source source, String seriesId) {
        try {
            Map<String, SeasonMatcher.Metadata> one =
                    source.details(Collections.singletonList(seriesId));
            return one == null ? null : one.get(seriesId);
        } catch (IOException error) {
            return null;
        }
    }

    /** 桌面端 _same_kind：内容类型不同就不是同一部剧的下一季。 */
    static boolean sameKind(SeasonMatcher.Metadata current, SeasonMatcher.Metadata candidate) {
        if (current == null || candidate == null) return true;
        String left = current.contentType, right = candidate.contentType;
        if (left == null || left.isEmpty() || right == null || right.isEmpty()) return true;
        return left.equals(right);
    }
}

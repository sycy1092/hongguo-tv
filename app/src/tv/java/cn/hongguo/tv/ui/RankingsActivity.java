package cn.hongguo.tv.ui;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.LibraryRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Official rankings, with separate category and board controls for the remote. */
public class RankingsActivity extends TvActivity {
    private final ExecutorService loader = Executors.newFixedThreadPool(2);
    private final List<List<View>> focusRows = new ArrayList<>();
    private Api api;
    private LibraryRepository library;
    private LinearLayout categories, boards;
    private GridLayout results;
    private int columns = 3;
    private ScrollView resultsScroll;
    private TextView back, status;
    private String category = "series", board = "recommend";
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        cn.hongguo.tv.sign.RequestSigner.bind(this);
        api = new Api(this);
        library = LibraryRepository.get(this);
        if (saved != null) {
            category = saved.getString("rank-category", "series");
            board = saved.getString("rank-board", "recommend");
        }
        if (!"series".equals(category) && !"comic".equals(category)
                && !"short_play".equals(category) && !"ai_series".equals(category)) category = "series";
        if (!validBoard(category, board)) board = "recommend";
        buildUi();
        load();
    }

    private static boolean validBoard(String category, String board) {
        if ("series".equals(category)) return "recommend".equals(board) || "new".equals(board);
        return "recommend".equals(board) || "new".equals(board) || "hot".equals(board);
    }

    private void buildUi() {
        LinearLayout root = TvUi.column(this);
        root.setBackgroundColor(TvUi.BG);
        root.setPadding(dp(32), dp(16), dp(32), dp(16));
        LinearLayout header = TvUi.row(this);
        back = TvUi.button(this, "‹ 返回", false, this::finish);
        back.setMinHeight(dp(36));
        back.setTextSize(15);
        back.setTag("rank-back");
        header.addView(back, new LinearLayout.LayoutParams(dp(76), dp(36)));
        TextView title = TvUi.heading(this, "排行榜", 23);
        title.setPadding(dp(16), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        categories = TvUi.row(this);
        header.addView(categories);
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(40)));
        LinearLayout filters = TvUi.row(this);
        filters.setPadding(0, dp(8), 0, dp(8));
        boards = TvUi.row(this);
        filters.addView(boards);
        status = TvUi.text(this, "正在加载官方榜单…", 12, TvUi.DIM);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(dp(12), 0, 0, 0);
        status.setSingleLine();
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        filters.addView(status, new LinearLayout.LayoutParams(0, -1, 1));
        root.addView(filters, new LinearLayout.LayoutParams(-1, dp(52)));
        resultsScroll = new ScrollView(this);
        resultsScroll.setFocusable(false);
        resultsScroll.setVerticalScrollBarEnabled(false);
        results = new GridLayout(this);
        results.setColumnCount(columns);
        results.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        resultsScroll.addView(results, new ScrollView.LayoutParams(-1, -2));
        resultsScroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l != oldR - oldL) layoutResults();
        });
        root.addView(resultsScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        renderControls();
        categories.findViewWithTag("rank-category:" + category).requestFocus();
    }

    private void renderControls() {
        View focused = getCurrentFocus();
        Object tag = focused == null ? null : focused.getTag();
        categories.removeAllViews();
        boards.removeAllViews();
        // Same category set as the desktop client: series, comic, short play, AI.
        String[][] types = {{"系列剧", "series"}, {"漫剧", "comic"},
                {"真人短剧", "short_play"}, {"AI 剧", "ai_series"}};
        for (String[] type : types) {
            TextView tab = TvUi.tab(this, type[0], category.equals(type[1]), () -> {
                if (category.equals(type[1])) return;
                category = type[1];
                if (!validBoard(category, board)) board = "recommend";
                renderControls();
                load();
            });
            compactTab(tab);
            tab.setTag("rank-category:" + type[1]);
            categories.addView(tab);
        }
        String[][] choices = "series".equals(category)
                ? new String[][]{{"推荐榜", "recommend"}, {"新季榜", "new"}}
                : new String[][]{{"推荐榜", "recommend"}, {"热播榜", "hot"}, {"新剧榜", "new"}};
        for (String[] choice : choices) {
            TextView tab = TvUi.tab(this, choice[0], board.equals(choice[1]), () -> {
                if (board.equals(choice[1])) return;
                board = choice[1];
                renderControls();
                load();
            });
            compactTab(tab);
            tab.setTag("rank-board:" + choice[1]);
            boards.addView(tab);
        }
        linkFocus();
        View restored = tag == null ? null : getWindow().getDecorView().findViewWithTag(tag);
        if (restored != null) restored.requestFocus();
        else if (focused != null) boards.findViewWithTag("rank-board:" + board).requestFocus();
    }

    private void compactTab(TextView tab) {
        tab.setTextSize(15);
        tab.setMinHeight(dp(36));
        tab.setPadding(dp(14), 0, dp(14), 0);
        tab.setLayoutParams(new LinearLayout.LayoutParams(-2, dp(36)));
    }

    private void load() {
        final int request = ++generation;
        final String selectedCategory = category, selectedBoard = board;
        boolean resultFocused = results.hasFocus();
        results.removeAllViews();
        if (resultFocused) boards.findViewWithTag("rank-board:" + board).requestFocus();
        resultsScroll.scrollTo(0, 0);
        status.setText(label() + " · 正在加载…");
        linkFocus();
        loader.execute(() -> {
            try {
                List<Api.Series> rows = requestRank(selectedCategory, selectedBoard);
                publish(request, () -> showRows(rows));
            } catch (Exception error) {
                publish(request, () -> showRetry("榜单暂时加载失败，请重试。"));
            }
        });
    }

    /** Debug fixtures replace transport while exercising the actual request-generation guard. */
    protected List<Api.Series> requestRank(String category, String board) throws Exception {
        return api.rank(category, board, 50);
    }

    private void publish(int request, Runnable action) {
        runOnUiThread(() -> {
            if (request != generation || isFinishing() || isDestroyed()) return;
            action.run();
        });
    }

    private String label() {
        String type = "series".equals(category) ? "系列剧"
                : "comic".equals(category) ? "漫剧"
                : "short_play".equals(category) ? "真人短剧" : "AI 剧";
        String selected = "new".equals(board) ? ("series".equals(category) ? "新季榜" : "新剧榜")
                : "hot".equals(board) ? "热播榜" : "推荐榜";
        return type + " · " + selected;
    }

    private void showRows(List<Api.Series> rows) {
        results.removeAllViews();
        if (rows.isEmpty()) {
            showRetry("这个榜单暂时没有内容，可稍后刷新。");
            return;
        }
        status.setText(label() + " · 官方排序 · " + rows.size() + " 部");
        for (Api.Series series : rows) results.addView(rankRow(series));
        layoutResults();
    }

    private void showRetry(String message) {
        results.removeAllViews();
        status.setText(label() + " · " + message);
        TextView retry = TvUi.button(this, "重新加载榜单", true, this::load);
        retry.setTag("rank-retry");
        results.addView(retry);
        layoutResults();
    }

    private void layoutResults() {
        int width = resultsScroll.getWidth();
        if (width <= 0) return;
        columns = Math.max(1, Math.min(3, (width + dp(8)) / dp(280)));
        // Clear explicit old row/column specs before reducing the column count.
        for (int i = 0; i < results.getChildCount(); i++)
            results.getChildAt(i).setLayoutParams(new GridLayout.LayoutParams());
        results.setColumnCount(columns);
        int cellWidth = (width - dp(8) * (columns - 1)) / columns;
        for (int i = 0; i < results.getChildCount(); i++) {
            View item = results.getChildAt(i);
            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                    GridLayout.spec(i / columns), GridLayout.spec(i % columns));
            params.width = cellWidth;
            params.height = dp("rank-retry".equals(item.getTag()) ? 44 : 96);
            params.setMargins(0, 0, i % columns + 1 < columns ? dp(8) : 0, dp(8));
            item.setLayoutParams(params);
        }
        linkFocus();
    }

    private View rankRow(Api.Series series) {
        LinearLayout row = TvUi.row(this);
        row.setId(View.generateViewId());
        row.setTag("rank-item:" + series.seriesId);
        row.setContentDescription("第 " + series.rank + " 名，" + series.title + "，" + series.category + "，" + series.hot);
        row.setPadding(dp(8), dp(8), dp(10), dp(8));
        TvFocus.applyCard(row, this, 10);
        FrameLayout cover = new FrameLayout(this);
        cover.addView(TvUi.poster(this, series.cover, 50, 68), new FrameLayout.LayoutParams(-1, -1));
        TextView rank = TvUi.heading(this, String.valueOf(series.rank), 14);
        rank.setGravity(Gravity.CENTER);
        rank.setTextColor(series.rank <= 3 ? TvUi.BG : TvUi.TEXT);
        rank.setBackground(TvFocus.round(this, 5, series.rank <= 3 ? TvUi.ACCENT : 0xE6182438, 0, 0));
        cover.addView(rank, new FrameLayout.LayoutParams(dp(25), dp(23), Gravity.TOP | Gravity.START));
        row.addView(cover, new LinearLayout.LayoutParams(dp(50), dp(68)));
        LinearLayout copy = TvUi.column(this);
        copy.setGravity(Gravity.CENTER_VERTICAL);
        copy.setPadding(dp(10), 0, 0, 0);
        TextView title = TvUi.heading(this, series.title, 15);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        copy.addView(title);
        String detail = !series.category.isEmpty() ? series.category
                : series.episodeCount > 0 ? series.episodeCount + " 集" : "选集与分季";
        TextView meta = TvUi.text(this, detail, 11, TvUi.DIM);
        meta.setSingleLine();
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setPadding(0, dp(3), 0, dp(1));
        copy.addView(meta);
        TextView heat = TvUi.text(this, series.hot.isEmpty() ? series.intro : series.hot, 11, TvUi.ACCENT);
        heat.setSingleLine();
        heat.setEllipsize(TextUtils.TruncateAt.END);
        if (!TextUtils.isEmpty(heat.getText())) copy.addView(heat);
        row.addView(copy, new LinearLayout.LayoutParams(0, -1, 1));
        row.setOnClickListener(view -> SeriesDialog.show(this, series, library));
        return row;
    }

    private void linkFocus() {
        focusRows.clear();
        List<View> categoryRow = new ArrayList<>(), boardRow = new ArrayList<>();
        categoryRow.add(back);
        for (int index = 0; index < categories.getChildCount(); index++) categoryRow.add(categories.getChildAt(index));
        for (int index = 0; index < boards.getChildCount(); index++) boardRow.add(boards.getChildAt(index));
        if (!categoryRow.isEmpty()) focusRows.add(categoryRow);
        if (!boardRow.isEmpty()) focusRows.add(boardRow);
        for (int index = 0; index < results.getChildCount(); index += columns) {
            List<View> row = new ArrayList<>();
            for (int cell = index; cell < Math.min(index + columns, results.getChildCount()); cell++)
                row.add(results.getChildAt(cell));
            focusRows.add(row);
        }
        TvFocus.linkRows(focusRows);
        View selectedBoard = boards.findViewWithTag("rank-board:" + board);
        View selectedCategory = categories.findViewWithTag("rank-category:" + category);
        for (View tab : categoryRow) {
            tab.setNextFocusUpId(tab.getId());
            if (selectedBoard != null) tab.setNextFocusDownId(selectedBoard.getId());
        }
        for (View tab : boardRow) {
            if (selectedCategory != null) tab.setNextFocusUpId(selectedCategory.getId());
            tab.setNextFocusDownId(results.getChildCount() > 0 ? results.getChildAt(0).getId() : tab.getId());
        }
        for (int i = 0; i < Math.min(columns, results.getChildCount()); i++)
            if (selectedBoard != null) results.getChildAt(i).setNextFocusUpId(selectedBoard.getId());
        if (results.getChildCount() > 0) {
            int lastRow = (results.getChildCount() - 1) / columns * columns;
            for (int i = lastRow; i < results.getChildCount(); i++)
                results.getChildAt(i).setNextFocusDownId(results.getChildAt(i).getId());
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("rank-category", category);
        state.putString("rank-board", board);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        generation++;
        loader.shutdownNow();
        super.onDestroy();
    }

    private int dp(int value) { return TvUi.dp(this, value); }
}

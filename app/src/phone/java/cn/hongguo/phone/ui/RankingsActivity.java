package cn.hongguo.phone.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.ui.ImageLoader;

/** 排行榜：四类榜单 + 各自的推荐/新剧/热播，竖屏列表。 */
public class RankingsActivity extends Activity {

    private static final String TAG = "HgPhoneRank";

    private static final String[] CATEGORIES = {"series", "comic", "short_play", "ai_series"};
    private static final String[] CATEGORY_NAMES = {"系列剧", "漫剧", "真人短剧", "AI 剧"};
    private static final String[][] BOARDS = {
            {"recommend", "new"},
            {"recommend", "new", "hot"},
            {"recommend", "new", "hot"},
            {"recommend", "new", "hot"},
    };
    private static final String[] BOARD_NAMES = {"推荐", "新剧", "热播"};

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final List<Api.Series> items = new ArrayList<>();

    private Api api;
    private LinearLayout categoryRow, boardRow, content;
    private TextView status;

    private int category, board;
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        api = new Api(this);
        buildUi();
        renderTabs();
        load();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        generation++;
        loader.shutdownNow();
    }

    private void buildUi() {
        LinearLayout root = PhoneUi.column(this);
        root.setBackgroundColor(PhoneUi.BG);
        root.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 12), PhoneUi.dp(this, 16), 0);

        LinearLayout bar = PhoneUi.row(this);
        TextView title = PhoneUi.title(this, "排行榜", 16);
        bar.addView(title, new LinearLayout.LayoutParams(-2, -2));
        android.widget.EditText search = PhoneSearchBar.field(this, "搜剧名");
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(0, -2, 1);
        searchLp.leftMargin = PhoneUi.dp(this, 12);
        bar.addView(search, searchLp);
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        categoryRow = PhoneUi.row(this);
        categoryRow.setPadding(0, PhoneUi.dp(this, 12), 0, 0);
        root.addView(categoryRow, new LinearLayout.LayoutParams(-1, -2));
        boardRow = PhoneUi.row(this);
        boardRow.setPadding(0, PhoneUi.dp(this, 8), 0, PhoneUi.dp(this, 4));
        root.addView(boardRow, new LinearLayout.LayoutParams(-1, -2));

        status = PhoneUi.text(this, "正在加载榜单…", 12, PhoneUi.DIM);
        status.setPadding(0, PhoneUi.dp(this, 4), 0, PhoneUi.dp(this, 6));
        root.addView(status);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        content = PhoneUi.column(this);
        content.setPadding(0, 0, 0, PhoneUi.dp(this, 24));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(PhoneNav.bar(this, PhoneNav.RANKINGS), new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
    }

    private void renderTabs() {
        categoryRow.removeAllViews();
        for (int i = 0; i < CATEGORY_NAMES.length; i++) {
            final int index = i;
            TextView tab = PhoneUi.button(this, CATEGORY_NAMES[i], i == category);
            tab.setOnClickListener(v -> {
                if (category == index) return;
                category = index;
                if (board >= BOARDS[category].length) board = 0;
                renderTabs();
                load();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = PhoneUi.dp(this, 8);
            categoryRow.addView(tab, lp);
        }
        boardRow.removeAllViews();
        String[] boards = BOARDS[category];
        for (int i = 0; i < boards.length; i++) {
            final int index = i;
            TextView tab = PhoneUi.button(this, BOARD_NAMES[i], i == board);
            tab.setOnClickListener(v -> {
                if (board == index) return;
                board = index;
                renderTabs();
                load();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = PhoneUi.dp(this, 8);
            boardRow.addView(tab, lp);
        }
    }

    private void load() {
        final int request = ++generation;
        final String cat = CATEGORIES[category], brd = BOARDS[category][board];
        status.setText("正在加载榜单…");
        content.removeAllViews();
        loader.execute(() -> {
            try {
                // 推荐页已预热默认榜时这里直接命中缓存；其它榜单照常现拉并缓存 15 分钟。
                List<Api.Series> rows = RankingsCache.fetch(api, cat, brd);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    items.clear();
                    items.addAll(rows);
                    render();
                });
            } catch (Exception error) {
                Log.w(TAG, "榜单加载失败", error);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    status.setText(error.getMessage() == null ? "榜单暂时不可用" : error.getMessage());
                });
            }
        });
    }

    private void render() {
        content.removeAllViews();
        if (items.isEmpty()) {
            status.setText("这个榜单暂时没有内容");
            return;
        }
        status.setText(CATEGORY_NAMES[category] + " · " + BOARD_NAMES[board] + " · 共 " + items.size() + " 部");
        for (int i = 0; i < items.size(); i++) {
            content.addView(row(i + 1, items.get(i)));
        }
    }

    private View row(int rank, Api.Series series) {
        LinearLayout row = PhoneUi.row(this);
        row.setBackground(PhoneUi.rounded(PhoneUi.CARD, 10, this));
        row.setPadding(PhoneUi.dp(this, 10), PhoneUi.dp(this, 8), PhoneUi.dp(this, 10), PhoneUi.dp(this, 8));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.bottomMargin = PhoneUi.dp(this, 8);
        row.setLayoutParams(rowLp);
        row.setOnClickListener(v -> openDetail(series));

        TextView number = PhoneUi.title(this, String.valueOf(rank), rank <= 3 ? 20 : 15);
        number.setTextColor(rank <= 3 ? PhoneUi.ACCENT : PhoneUi.DIM);
        number.setGravity(Gravity.CENTER);
        row.addView(number, new LinearLayout.LayoutParams(PhoneUi.dp(this, 34), -2));

        int thumbWidth = PhoneUi.dp(this, 54);
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(0xFF23262E);
        row.addView(cover, new LinearLayout.LayoutParams(thumbWidth, Math.round(thumbWidth * 4f / 3f)));
        ImageLoader.load(cover, series.cover);

        LinearLayout copy = PhoneUi.column(this);
        copy.setPadding(PhoneUi.dp(this, 10), 0, 0, 0);
        TextView name = PhoneUi.text(this, series.title, 14, PhoneUi.TEXT);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        copy.addView(name);
        String meta = series.episodeCount > 0 ? "共 " + series.episodeCount + " 集" : series.hot;
        if (meta != null && !meta.isEmpty()) copy.addView(PhoneUi.text(this, meta, 11, PhoneUi.DIM));
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    /** 点卡片直接开播，不过详情页；取不到集数时把原因显示在状态行。 */
    private void openDetail(Api.Series series) {
        PhonePlay.open(this, api, series, message -> {
            if (status != null) status.setText(message);
        });
    }
}

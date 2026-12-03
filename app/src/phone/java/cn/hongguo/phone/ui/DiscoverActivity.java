package cn.hongguo.phone.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.hongguo.tv.api.Api;

/**
 * 发现页：分类 + 排序的两列海报流，滚到底自动续页。
 *
 * 不再一进来就自动播放；想看剧从卡片点进去。
 */
public class DiscoverActivity extends Activity {

    private static final String TAG = "HgPhoneDiscover";
    private static final int PAGE_SIZE = 18;

    /** 分类：0 短剧、1 漫剧、2 AI 短剧（和 Api.GENRES 对应）。 */
    private static final String[] GENRE_NAMES = {"短剧", "漫剧", "AI 短剧"};
    private static final String[] SORTS = {"hot_score", "online_time"};
    private static final String[] SORT_NAMES = {"热播", "最新"};

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final List<Api.Series> items = new ArrayList<>();

    private Api api;
    private LinearLayout genreRow, sortRow, content;
    private ScrollView scroll;
    private TextView status, moreBtn;

    private int genre, sort = 0, offset;
    private boolean loading, hasMore = true;
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        api = new Api(this);
        buildUi();
        load(true);
        // 调试/验收用：adb 拉起时可以把登录码直接带进来（只在 debug 构建生效）。
        if (cn.hongguo.tv.BuildConfig.DEBUG) {
            String code = getIntent() == null ? null : getIntent().getStringExtra("importCode");
            if (code != null && !code.isEmpty()) {
                startActivity(new Intent(this, LoginActivity.class).putExtra(LoginActivity.EXTRA_IMPORT_CODE, code));
            }
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        generation++;
        loader.shutdownNow();
    }

    private void buildUi() {
        LinearLayout root = PhoneUi.column(this);
        root.setBackgroundColor(PhoneUi.BG);

        LinearLayout header = PhoneUi.row(this);
        header.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 14),
                PhoneUi.dp(this, 16), PhoneUi.dp(this, 6));
        TextView brand = PhoneUi.title(this, "发现", 22);
        brand.setTextColor(PhoneUi.ACCENT);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        TextView rank = PhoneUi.button(this, "排行榜", false);
        rank.setOnClickListener(v -> startActivity(new Intent(this, RankingsActivity.class)));
        header.addView(rank);
        TextView search = PhoneUi.button(this, "搜索", false);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-2, -2);
        searchLp.leftMargin = PhoneUi.dp(this, 8);
        search.setOnClickListener(v -> startActivity(new Intent(this, SearchActivity.class)));
        header.addView(search, searchLp);
        TextView mine = PhoneUi.button(this, "我的", false);
        LinearLayout.LayoutParams mineLp = new LinearLayout.LayoutParams(-2, -2);
        mineLp.leftMargin = PhoneUi.dp(this, 8);
        mine.setOnClickListener(v -> startActivity(new Intent(this, MineActivity.class)));
        header.addView(mine, mineLp);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        genreRow = PhoneUi.row(this);
        genreRow.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 8), PhoneUi.dp(this, 16), 0);
        root.addView(genreRow, new LinearLayout.LayoutParams(-1, -2));
        sortRow = PhoneUi.row(this);
        sortRow.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 8), PhoneUi.dp(this, 16), PhoneUi.dp(this, 4));
        root.addView(sortRow, new LinearLayout.LayoutParams(-1, -2));

        status = PhoneUi.text(this, "正在加载…", 12, PhoneUi.DIM);
        status.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 4), PhoneUi.dp(this, 16), PhoneUi.dp(this, 6));
        root.addView(status);

        scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        content = PhoneUi.column(this);
        content.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 4),
                PhoneUi.dp(this, 16), PhoneUi.dp(this, 24));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            View child = scroll.getChildAt(0);
            if (child == null || loading || !hasMore) return;
            if (y + scroll.getHeight() >= child.getHeight() - PhoneUi.dp(this, 400)) load(false);
        });
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
        renderTabs();
    }

    private void renderTabs() {
        genreRow.removeAllViews();
        for (int i = 0; i < GENRE_NAMES.length; i++) {
            final int index = i;
            TextView tab = PhoneUi.button(this, GENRE_NAMES[i], i == genre);
            tab.setOnClickListener(v -> {
                if (genre == index) return;
                genre = index;
                renderTabs();
                load(true);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = PhoneUi.dp(this, 8);
            genreRow.addView(tab, lp);
        }
        sortRow.removeAllViews();
        for (int i = 0; i < SORT_NAMES.length; i++) {
            final int index = i;
            TextView tab = PhoneUi.button(this, SORT_NAMES[i], i == sort);
            tab.setOnClickListener(v -> {
                if (sort == index) return;
                sort = index;
                renderTabs();
                load(true);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = PhoneUi.dp(this, 8);
            sortRow.addView(tab, lp);
        }
    }

    private void load(boolean reset) {
        if (reset) {
            offset = 0;
            hasMore = true;
            items.clear();
            render();
        }
        if (loading || !hasMore) return;
        loading = true;
        final int request = ++generation;
        final int start = offset, selectedGenre = genre;
        final String sortKey = SORTS[sort];
        status.setText("正在加载…");
        loader.execute(() -> {
            try {
                Api.BrowsePage page = api.browse(selectedGenre, "", sortKey, start, PAGE_SIZE);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    loading = false;
                    offset = page.nextOffset;
                    hasMore = page.hasMore && !page.items.isEmpty();
                    items.addAll(page.items);
                    render();
                });
            } catch (Exception error) {
                Log.w(TAG, "发现加载失败", error);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    loading = false;
                    status.setText(error.getMessage() == null ? "加载失败，换个分类试试" : error.getMessage());
                    if (moreBtn != null) moreBtn.setText("重试");
                });
            }
        });
    }

    private void render() {
        content.removeAllViews();
        if (items.isEmpty()) {
            status.setText("这个分类暂时没有内容");
            return;
        }
        status.setText(GENRE_NAMES[genre] + " · " + SORT_NAMES[sort] + " · 已加载 " + items.size() + " 部");
        int gap = PhoneUi.dp(this, 10);
        int cardWidth = (PhoneUi.screenWidth(this) - PhoneUi.dp(this, 32) - gap) / 2;
        PhoneUi.fillGrid(this, content, items, 2, gap, cardWidth, this::openDetail);

        moreBtn = PhoneUi.button(this, hasMore ? "加载更多" : "没有更多了", false);
        moreBtn.setEnabled(hasMore);
        moreBtn.setOnClickListener(v -> load(false));
        LinearLayout footer = PhoneUi.row(this);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, PhoneUi.dp(this, 10), 0, 0);
        footer.addView(moreBtn);
        content.addView(footer);
    }

    private void openDetail(Api.Series series) {
        Intent intent = new Intent(this, DetailActivity.class);
        intent.putExtra(DetailActivity.EXTRA_ID, series.seriesId);
        intent.putExtra(DetailActivity.EXTRA_TITLE, series.title);
        intent.putExtra(DetailActivity.EXTRA_COVER, series.cover);
        intent.putExtra(DetailActivity.EXTRA_INTRO, series.intro);
        intent.putExtra(DetailActivity.EXTRA_COUNT, series.episodeCount);
        startActivity(intent);
    }
}

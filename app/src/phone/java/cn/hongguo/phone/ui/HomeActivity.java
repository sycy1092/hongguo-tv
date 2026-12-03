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

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;

/**
 * 手机首页：竖屏两列海报流，滚到底自动续页。
 *
 * 数据走和 TV 版同一个 Api（签名、设备身份、兼容轨道都在 Api 内部），
 * 这里只负责排版与翻页。
 */
public class HomeActivity extends Activity {

    private static final String TAG = "HgPhone";
    private static final int PAGE_SIZE = 18;

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final List<Api.Series> items = new ArrayList<>();

    private Api api;
    private LinearLayout content;
    private ScrollView scroll;
    private TextView status;
    private TextView accountBtn;
    private TextView moreBtn;

    private int offset;
    private boolean loading;
    private boolean hasMore = true;
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        api = new Api(this);
        buildUi();
        loadMore();
    }

    @Override protected void onResume() {
        super.onResume();
        updateAccountButton();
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
                PhoneUi.dp(this, 16), PhoneUi.dp(this, 10));
        TextView brand = PhoneUi.title(this, "红果短剧", 22);
        brand.setTextColor(PhoneUi.ACCENT);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        TextView search = PhoneUi.button(this, "搜索", false);
        search.setOnClickListener(v -> startActivity(new Intent(this, SearchActivity.class)));
        header.addView(search);
        accountBtn = PhoneUi.button(this, "我的", false);
        accountBtn.setOnClickListener(v -> startActivity(new Intent(this, LoginActivity.class)));
        LinearLayout.LayoutParams accountLp = new LinearLayout.LayoutParams(-2, -2);
        accountLp.leftMargin = PhoneUi.dp(this, 8);
        header.addView(accountBtn, accountLp);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        status = PhoneUi.text(this, "正在加载推荐…", 12, PhoneUi.DIM);
        status.setPadding(PhoneUi.dp(this, 16), 0, PhoneUi.dp(this, 16), PhoneUi.dp(this, 6));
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
            if (y + scroll.getHeight() >= child.getHeight() - PhoneUi.dp(this, 400)) loadMore();
        });
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
    }

    private void updateAccountButton() {
        if (accountBtn != null) accountBtn.setText(Account.load(this).loggedIn() ? "我的" : "登录");
    }

    private void loadMore() {
        if (loading || !hasMore) return;
        loading = true;
        final int request = ++generation;
        final int start = offset;
        status.setText("正在加载…");
        loader.execute(() -> {
            try {
                Api.BrowsePage page = api.browse(0, "", "hot_score", start, PAGE_SIZE);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    loading = false;
                    offset = page.nextOffset;
                    hasMore = page.hasMore && !page.items.isEmpty();
                    if (start == 0) items.clear();
                    items.addAll(page.items);
                    render();
                });
            } catch (Exception error) {
                Log.w(TAG, "首页加载失败", error);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    loading = false;
                    status.setText(error.getMessage() == null ? "推荐暂时加载失败，下拉重试" : error.getMessage());
                    if (moreBtn != null) moreBtn.setText("重试");
                });
            }
        });
    }

    private void render() {
        content.removeAllViews();
        if (items.isEmpty()) {
            status.setText("暂时没有推荐内容，稍后再试");
            return;
        }
        status.setText("推荐 · 已加载 " + items.size() + " 部");
        int gap = PhoneUi.dp(this, 10);
        int cardWidth = (PhoneUi.screenWidth(this) - PhoneUi.dp(this, 32) - gap) / 2;
        PhoneUi.fillGrid(this, content, items, 2, gap, cardWidth, this::openDetail);

        moreBtn = PhoneUi.button(this, hasMore ? "加载更多" : "没有更多了", false);
        moreBtn.setEnabled(hasMore);
        moreBtn.setOnClickListener(v -> loadMore());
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

package cn.hongguo.phone.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.account.AccountApi;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.HistoryStore;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.WatchRecord;
import cn.hongguo.tv.ui.ImageLoader;

/**
 * 我的：账号 + 三个页签（观看历史 / 收藏 / 预约），列表统一用卡片。
 *
 * 预约只读：上游的写入开关本来就没打开（桌面版同样只读），所以这里只展示
 * 待上线和已上线两个分区，不提供预约/取消按钮。
 */
public class MineActivity extends Activity {

    private static final String[] TABS = {"观看历史", "收藏", "预约"};

    private Account account;
    private LibraryRepository library;
    private AccountApi accountApi;
    private final ExecutorService loader = Executors.newSingleThreadExecutor();

    private LinearLayout tabRow, accountBox, content;
    private TextView status;

    private int tab;
    private boolean reservationsLoading;
    private String reservationsError = "";
    private List<Reservations.Item> reservations = new ArrayList<>();

    private final Runnable refresh = () -> {
        if (!isFinishing() && !isDestroyed()) render();
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        library = LibraryRepository.get(this);
        accountApi = new AccountApi(this);
        buildUi();
    }

    @Override protected void onResume() {
        super.onResume();
        account = Account.load(this);
        library.observe(refresh);
        if (account.loggedIn()) library.sync(true);
        render();
        if (account.loggedIn() && reservations.isEmpty() && !reservationsLoading) loadReservations();
    }

    @Override protected void onPause() {
        super.onPause();
        library.unobserve(refresh);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        loader.shutdownNow();
    }

    private void buildUi() {
        LinearLayout root = PhoneUi.column(this);
        root.setBackgroundColor(PhoneUi.BG);
        root.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 12), PhoneUi.dp(this, 16), 0);

        LinearLayout bar = PhoneUi.row(this);
        TextView back = PhoneUi.button(this, "发现", false);
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        TextView rank = PhoneUi.button(this, "排行榜", false);
        rank.setOnClickListener(v -> startActivity(new Intent(this, RankingsActivity.class)));
        LinearLayout.LayoutParams rankLp = new LinearLayout.LayoutParams(-2, -2);
        rankLp.rightMargin = PhoneUi.dp(this, 8);
        bar.addView(rank, rankLp);
        TextView search = PhoneUi.button(this, "搜索", false);
        search.setOnClickListener(v -> startActivity(new Intent(this, SearchActivity.class)));
        bar.addView(search);
        root.addView(bar);

        status = PhoneUi.text(this, "", 12, PhoneUi.DIM);
        status.setPadding(0, PhoneUi.dp(this, 8), 0, PhoneUi.dp(this, 4));
        root.addView(status);

        accountBox = PhoneUi.column(this);
        root.addView(accountBox, new LinearLayout.LayoutParams(-1, -2));

        tabRow = PhoneUi.row(this);
        tabRow.setPadding(0, PhoneUi.dp(this, 4), 0, PhoneUi.dp(this, 6));
        root.addView(tabRow, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        content = PhoneUi.column(this);
        content.setPadding(0, 0, 0, PhoneUi.dp(this, 24));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
    }

    private void render() {
        account = Account.load(this);
        boolean loggedIn = account.loggedIn();
        status.setText(loggedIn
                ? "已登录 " + account.displayName() + " · 手机和电视的收藏、历史、预约同一份"
                : "未登录：可以先随便看；登录后收藏、历史和预约才会同步");

        renderAccountRow(loggedIn);
        renderTabs();
        renderTabContent(loggedIn);
    }

    private void renderAccountRow(boolean loggedIn) {
        // 账号行单独一块，和页签分开，避免互相影响布局。
        accountBox.removeAllViews();
        if (loggedIn) {
            LinearLayout row = PhoneUi.row(this);
            TextView who = PhoneUi.text(this, account.displayName(), 13, PhoneUi.DIM);
            row.addView(who, new LinearLayout.LayoutParams(0, -2, 1));
            TextView logout = PhoneUi.button(this, "退出登录", false);
            logout.setOnClickListener(v -> {
                Account.clear(this);
                reservations.clear();
                reservationsError = "";
                render();
            });
            row.addView(logout);
            accountBox.addView(row, new LinearLayout.LayoutParams(-1, -2));
        } else {
            TextView login = PhoneUi.button(this, "验证码登录 / 注册", true);
            login.setOnClickListener(v -> startActivity(new Intent(this, LoginActivity.class)));
            accountBox.addView(login, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private void renderTabs() {
        tabRow.removeAllViews();
        LinearLayout row = PhoneUi.row(this);
        row.setPadding(0, PhoneUi.dp(this, 6), 0, 0);
        for (int i = 0; i < TABS.length; i++) {
            final int index = i;
            TextView tabView = PhoneUi.button(this, TABS[i], i == tab);
            tabView.setOnClickListener(v -> {
                if (tab == index) return;
                tab = index;
                render();
                if (tab == 2 && account.loggedIn() && reservations.isEmpty() && !reservationsLoading) {
                    loadReservations();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = PhoneUi.dp(this, 8);
            row.addView(tabView, lp);
        }
        tabRow.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private void renderTabContent(boolean loggedIn) {
        content.removeAllViews();
        if (!loggedIn) {
            content.addView(emptyText("登录后才能同步" + TABS[tab] + "（点上面的「验证码登录 / 注册」或从电脑导入）"));
            TextView login = PhoneUi.button(this, "去登录", true);
            login.setOnClickListener(v -> startActivity(new Intent(this, LoginActivity.class)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = PhoneUi.dp(this, 12);
            content.addView(login, lp);
            return;
        }
        String owner = account.libraryKey();
        if (tab == 0) renderHistory(owner);
        else if (tab == 1) renderFavorites(owner);
        else renderReservations();
    }

    private void renderHistory(String owner) {
        List<WatchRecord> history = HistoryStore.get(this).page(owner, "", 0, 100);
        if (history.isEmpty()) {
            content.addView(emptyText("还没有观看记录"));
            return;
        }
        for (WatchRecord record : history) {
            Api.Series series = new Api.Series();
            series.seriesId = record.seriesId;
            series.title = record.title;
            series.cover = record.cover;
            series.episodeCount = record.total;
            content.addView(card(series, "看到第 " + record.episode + " 集",
                    record.duration > 0 ? percent(record.position, record.duration) : "", "继续", true));
        }
    }

    private void renderFavorites(String owner) {
        List<Api.Series> favorites = HistoryStore.get(this).favorites(owner);
        if (favorites.isEmpty()) {
            content.addView(emptyText("还没有收藏：详情页右上角可以收藏"));
            return;
        }
        for (Api.Series series : favorites) {
            content.addView(card(series,
                    series.episodeCount > 0 ? "共 " + series.episodeCount + " 集" : "",
                    "", "查看", false));
        }
    }

    private void renderReservations() {
        if (reservationsLoading) {
            content.addView(emptyText("正在读取预约…"));
            return;
        }
        if (!reservationsError.isEmpty()) {
            content.addView(emptyText(reservationsError));
            TextView retry = PhoneUi.button(this, "重试", false);
            retry.setOnClickListener(v -> loadReservations());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.topMargin = PhoneUi.dp(this, 10);
            content.addView(retry, lp);
            return;
        }
        List<Reservations.Item> offline = new ArrayList<>(), online = new ArrayList<>();
        for (Reservations.Item item : reservations) {
            if (item.online) online.add(item);
            else offline.add(item);
        }
        if (reservations.isEmpty()) {
            content.addView(emptyText("还没有预约：预约只能在电脑版操作（手机端上游写入开关没打开）"));
            return;
        }
        content.addView(section("待上线 · " + offline.size()));
        if (offline.isEmpty()) content.addView(emptyText("没有待上线的预约"));
        for (Reservations.Item item : offline) {
            content.addView(reservationCard(item));
        }
        content.addView(section("已上线 · " + online.size()));
        if (online.isEmpty()) content.addView(emptyText("没有已上线的预约"));
        for (Reservations.Item item : online) {
            content.addView(reservationCard(item));
        }
        content.addView(emptyText("预约和取消目前只能在电脑版操作；这里只同步展示结果"));
    }

    private void loadReservations() {
        if (reservationsLoading || !account.loggedIn()) return;
        reservationsLoading = true;
        reservationsError = "";
        render();
        final Account snapshot = account;
        loader.execute(() -> {
            try {
                List<Reservations.Item> rows = Reservations.fetch(accountApi, snapshot);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    reservationsLoading = false;
                    reservations = rows;
                    if (tab == 2) render();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    reservationsLoading = false;
                    reservationsError = "预约列表暂时读不到，稍后再试";
                    if (tab == 2) render();
                });
            }
        });
    }

    private View reservationCard(Reservations.Item item) {
        Api.Series series = new Api.Series();
        series.seriesId = item.id;
        series.title = item.title;
        series.cover = item.cover;
        series.episodeCount = item.episodeCount;
        String meta;
        if (item.online) {
            meta = "已上线" + (item.episodeCount > 0 ? " · 共 " + item.episodeCount + " 集" : "");
        } else if (!item.note.isEmpty()) {
            meta = item.note;
        } else if (item.publishAt > 0) {
            meta = "预计 " + new SimpleDateFormat("M月d日", Locale.CHINA).format(new Date(item.publishAt)) + " 上线";
        } else {
            meta = "待上线";
        }
        return card(series, meta, "", item.online ? "去看" : "查看", item.online);
    }

    /** 卡片列表项：封面 + 剧名 + 一行说明 + 右侧按钮。 */
    private View card(Api.Series series, String meta, String progress, String action, boolean primary) {
        LinearLayout row = PhoneUi.row(this);
        row.setBackground(PhoneUi.rounded(PhoneUi.CARD, 12, this));
        row.setPadding(PhoneUi.dp(this, 10), PhoneUi.dp(this, 10), PhoneUi.dp(this, 10), PhoneUi.dp(this, 10));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.bottomMargin = PhoneUi.dp(this, 10);
        row.setLayoutParams(rowLp);
        row.setOnClickListener(v -> openDetail(series));

        int thumbWidth = PhoneUi.dp(this, 72);
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(0xFF23262E);
        row.addView(cover, new LinearLayout.LayoutParams(thumbWidth, Math.round(thumbWidth * 4f / 3f)));
        ImageLoader.load(cover, series.cover);

        LinearLayout copy = PhoneUi.column(this);
        copy.setPadding(PhoneUi.dp(this, 12), 0, PhoneUi.dp(this, 8), 0);
        TextView name = PhoneUi.text(this, series.title, 15, PhoneUi.TEXT);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        copy.addView(name);
        if (meta != null && !meta.isEmpty()) {
            TextView metaView = PhoneUi.text(this, meta, 12, PhoneUi.DIM);
            metaView.setPadding(0, PhoneUi.dp(this, 4), 0, 0);
            copy.addView(metaView);
        }
        if (progress != null && !progress.isEmpty()) {
            TextView progressView = PhoneUi.text(this, progress, 11, PhoneUi.ACCENT);
            progressView.setPadding(0, PhoneUi.dp(this, 3), 0, 0);
            copy.addView(progressView);
        }
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));

        TextView actionView = PhoneUi.button(this, action, primary);
        actionView.setOnClickListener(v -> openDetail(series));
        row.addView(actionView, new LinearLayout.LayoutParams(-2, -2));
        return row;
    }

    private TextView section(String title) {
        TextView heading = PhoneUi.title(this, title, 15);
        heading.setPadding(0, PhoneUi.dp(this, 14), 0, PhoneUi.dp(this, 8));
        return heading;
    }

    private TextView emptyText(String message) {
        TextView view = PhoneUi.text(this, message, 12, PhoneUi.DIM);
        view.setLineSpacing(PhoneUi.dp(this, 3), 1f);
        return view;
    }

    private static String percent(long position, long duration) {
        if (duration <= 0) return "";
        int value = (int) Math.max(0, Math.min(100, position * 100 / duration));
        return "进度 " + value + "%";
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

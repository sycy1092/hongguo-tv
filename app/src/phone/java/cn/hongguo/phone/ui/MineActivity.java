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

import java.util.List;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.HistoryStore;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.WatchRecord;
import cn.hongguo.tv.ui.ImageLoader;

/**
 * 我的：登录状态、观看历史、收藏。登录后先跟云端同步一次再显示。
 *
 * 预约还没接协议（这个仓库的 TV/手机端都没有预约接口，只有桌面端有），
 * 这一栏先说明，不假装已经同步。
 */
public class MineActivity extends Activity {

    private Account account;
    private LibraryRepository library;
    private LinearLayout content;
    private TextView status;

    private final Runnable refresh = () -> {
        if (!isFinishing() && !isDestroyed()) render();
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        library = LibraryRepository.get(this);
        buildUi();
    }

    @Override protected void onResume() {
        super.onResume();
        account = Account.load(this);
        library.observe(refresh);
        if (account.loggedIn()) library.sync(true);
        render();
    }

    @Override protected void onPause() {
        super.onPause();
        library.unobserve(refresh);
    }

    private void buildUi() {
        LinearLayout root = PhoneUi.column(this);
        root.setBackgroundColor(PhoneUi.BG);
        root.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 12), PhoneUi.dp(this, 16), 0);

        LinearLayout bar = PhoneUi.row(this);
        TextView back = PhoneUi.button(this, "推荐", false);
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        TextView browse = PhoneUi.button(this, "全部剧集", false);
        browse.setOnClickListener(v -> startActivity(new Intent(this, HomeActivity.class)));
        LinearLayout.LayoutParams browseLp = new LinearLayout.LayoutParams(-2, -2);
        browseLp.rightMargin = PhoneUi.dp(this, 8);
        bar.addView(browse, browseLp);
        TextView search = PhoneUi.button(this, "搜索", false);
        search.setOnClickListener(v -> startActivity(new Intent(this, SearchActivity.class)));
        bar.addView(search);
        root.addView(bar);

        status = PhoneUi.text(this, "", 12, PhoneUi.DIM);
        status.setPadding(0, PhoneUi.dp(this, 10), 0, PhoneUi.dp(this, 6));
        root.addView(status);

        ScrollView scroll = new ScrollView(this);
        content = PhoneUi.column(this);
        content.setPadding(0, 0, 0, PhoneUi.dp(this, 24));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
    }

    private void render() {
        if (content == null) return;
        content.removeAllViews();
        account = Account.load(this);
        boolean loggedIn = account.loggedIn();
        status.setText(loggedIn
                ? "已登录 " + account.displayName() + " · 收藏和历史会与手机端同步"
                : "未登录：可以先随便看；登录后收藏和观看历史才会同步");

        content.addView(section("账号"));
        if (loggedIn) {
            LinearLayout row = PhoneUi.row(this);
            TextView who = PhoneUi.text(this, account.displayName(), 15, PhoneUi.TEXT);
            row.addView(who, new LinearLayout.LayoutParams(0, -2, 1));
            TextView logout = PhoneUi.button(this, "退出登录", false);
            logout.setOnClickListener(v -> {
                Account.clear(this);
                render();
            });
            row.addView(logout);
            content.addView(row);
        } else {
            TextView login = PhoneUi.button(this, "验证码登录 / 注册", true);
            login.setOnClickListener(v -> startActivity(new Intent(this, LoginActivity.class)));
            content.addView(login, new LinearLayout.LayoutParams(-1, -2));
        }

        content.addView(section("预约"));
        TextView reservationNote = PhoneUi.text(this,
                "手机端还没有预约接口：预约请在电脑版操作，上线提醒和已预约列表暂时只在那里可见。",
                12, PhoneUi.DIM);
        reservationNote.setLineSpacing(PhoneUi.dp(this, 3), 1f);
        content.addView(reservationNote);

        String owner = account.libraryKey();
        content.addView(section("观看历史"));
        List<WatchRecord> history = HistoryStore.get(this).page(owner, "", 0, 30);
        if (history.isEmpty()) {
            content.addView(emptyText(loggedIn ? "还没有观看记录" : "登录后会同步手机和电视上看过的剧"));
        } else {
            for (WatchRecord record : history) content.addView(historyRow(record));
        }

        content.addView(section("收藏"));
        List<Api.Series> favorites = HistoryStore.get(this).favorites(owner);
        if (favorites.isEmpty()) {
            content.addView(emptyText(loggedIn ? "还没有收藏" : "登录后会同步手机和电视上的收藏"));
        } else {
            LinearLayout row = null;
            int gap = PhoneUi.dp(this, 10);
            int cardWidth = (PhoneUi.screenWidth(this) - PhoneUi.dp(this, 32) - gap) / 2;
            for (int i = 0; i < favorites.size(); i++) {
                if (i % 2 == 0) {
                    row = PhoneUi.row(this);
                    row.setPadding(0, 0, 0, gap);
                    content.addView(row, new LinearLayout.LayoutParams(-1, -2));
                }
                Api.Series series = favorites.get(i);
                View card = PhoneUi.posterCard(this, series, cardWidth, v -> openDetail(series));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardWidth, -2);
                if (i % 2 != 0) lp.leftMargin = gap;
                row.addView(card, lp);
            }
        }
    }

    private TextView section(String title) {
        TextView heading = PhoneUi.title(this, title, 16);
        heading.setPadding(0, PhoneUi.dp(this, 18), 0, PhoneUi.dp(this, 8));
        return heading;
    }

    private TextView emptyText(String message) {
        return PhoneUi.text(this, message, 12, PhoneUi.DIM);
    }

    private View historyRow(WatchRecord record) {
        LinearLayout row = PhoneUi.row(this);
        row.setBackground(PhoneUi.rounded(PhoneUi.CARD, 10, this));
        row.setPadding(PhoneUi.dp(this, 8), PhoneUi.dp(this, 8), PhoneUi.dp(this, 10), PhoneUi.dp(this, 8));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.bottomMargin = PhoneUi.dp(this, 8);
        row.setLayoutParams(rowLp);

        int thumbWidth = PhoneUi.dp(this, 56);
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(0xFF23262E);
        row.addView(cover, new LinearLayout.LayoutParams(thumbWidth, Math.round(thumbWidth * 4f / 3f)));
        ImageLoader.load(cover, record.cover);

        LinearLayout copy = PhoneUi.column(this);
        copy.setPadding(PhoneUi.dp(this, 10), 0, 0, 0);
        copy.addView(PhoneUi.text(this, record.title.isEmpty() ? record.seriesId : record.title, 14, PhoneUi.TEXT));
        copy.addView(PhoneUi.text(this, "看到第 " + record.episode + " 集", 11, PhoneUi.DIM));
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));

        TextView play = PhoneUi.button(this, "继续", true);
        play.setOnClickListener(v -> {
            Api.Series series = new Api.Series();
            series.seriesId = record.seriesId;
            series.title = record.title;
            series.cover = record.cover;
            openDetail(series);
        });
        row.addView(play);
        return row;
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

package cn.hongguo.phone.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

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
import cn.hongguo.tv.cache.Reservations;
import cn.hongguo.tv.cache.WatchRecord;
import cn.hongguo.tv.ui.ImageLoader;

/**
 * 我的：账号 + 三个页签（观看历史 / 收藏 / 预约），内容一律两列海报卡片。
 *
 * 预约页签里面再分「未上线 / 已上线」两个小页签；预约只读——上游写入开关本来
 * 就没打开（桌面版同样只读），所以这里只展示，不给预约/取消按钮。
 */
public class MineActivity extends Activity {

    private static final String[] TABS = {"观看历史", "收藏", "预约"};
    private static final int COLUMNS = 2;
    /** 历史页每页 8 条（4 行），首次进入先加载 2 页，避免一次创建上百张卡片和封面请求。 */
    private static final int HISTORY_PAGE_SIZE = 8;
    private static final int HISTORY_INITIAL_PAGES = 2;
    private static final int HISTORY_LOAD_MORE_DP = 500;

    private Account account;
    private LibraryRepository library;
    private AccountApi accountApi;
    private Api api;
    private final ExecutorService loader = Executors.newSingleThreadExecutor();

    private LinearLayout tabRow, accountBox, content;
    private TextView status;
    private ScrollView scrollView;
    private LinearLayout historyGrid;
    private String historyOwner = "";
    private int historyShown;
    private int historyTotal;
    private boolean historyLoading;
    /** 同步结束后刷新时恢复已加载条数和滚动位置，避免又从 16 条/页面顶部重来。 */
    private int historyRestoreCount;
    private int historyRestoreScroll;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private int tab;
    /** 预约页签内的分区：false = 未上线，true = 已上线。 */
    private boolean reservesOnline;
    private boolean reservationsLoading;
    private String reservationsError = "";
    private List<Reservations.Item> reservations = new ArrayList<>();

    private final Runnable renderWhenSynced = this::onSyncedRefresh;
    private final Runnable refresh = this::onLibraryChanged;

    /** 一格卡片要用到的内容。 */
    private static final class Tile {
        String id = "", title = "", cover = "", intro = "", meta = "";
        int count;
        /** 历史卡片记着上次看到第几集，点卡片直接从这集播。0 表示不是历史条目。 */
        int episodeNum;
        /** 0 = 历史，1 = 收藏，2 = 预约。决定删除时走哪条路径。 */
        int kind;
        /** 能不能直接播（预约里未上线的不能，点进去看详情）。 */
        boolean playable;
        /** -1 表示这张卡不显示进度条。 */
        int progress = -1;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        library = LibraryRepository.get(this);
        accountApi = new AccountApi(this);
        api = new Api(this);
        buildUi();
    }

    @Override protected void onResume() {
        super.onResume();
        // 从「允许安装未知应用」设置页回来后继续调起安装器。
        if (updateHandoff.resume(this) != null) render();
        account = Account.load(this);
        library.observe(refresh);
        if (account.loggedIn()) library.sync(true);
        ui.removeCallbacks(renderWhenSynced);
        historyRestoreCount = 0;
        historyRestoreScroll = 0;
        render();
        if (account.loggedIn() && reservations.isEmpty() && !reservationsLoading) loadReservations();
    }

    @Override protected void onPause() {
        super.onPause();
        library.unobserve(refresh);
        ui.removeCallbacks(renderWhenSynced);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        loader.shutdownNow();
    }

    private void onLibraryChanged() {
        ui.removeCallbacks(renderWhenSynced);
        ui.postDelayed(renderWhenSynced, 300);
    }

    /** 同步中（历史可能有几千条、要分很多页）先不重建页面，等同步彻底结束再刷新一次。 */
    private void onSyncedRefresh() {
        if (isFinishing() || isDestroyed()) return;
        if (library != null && library.syncing()) {
            ui.removeCallbacks(renderWhenSynced);
            ui.postDelayed(renderWhenSynced, 400);
            return;
        }
        if (tab == 0 && historyGrid != null) {
            historyRestoreCount = historyShown;
            historyRestoreScroll = scrollView == null ? 0 : scrollView.getScrollY();
        }
        render();
    }

    private void buildUi() {
        LinearLayout root = PhoneUi.column(this);
        root.setBackgroundColor(PhoneUi.BG);
        root.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 12), PhoneUi.dp(this, 16), 0);

        LinearLayout bar = PhoneUi.row(this);
        TextView brand = PhoneUi.title(this, "我的", 22);
        brand.setTextColor(PhoneUi.ACCENT);
        bar.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        TextView search = PhoneUi.button(this, "搜索", false);
        search.setOnClickListener(v -> startActivity(new Intent(this, SearchActivity.class)));
        bar.addView(search);
        root.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        status = PhoneUi.text(this, "", 12, PhoneUi.DIM);
        status.setPadding(0, PhoneUi.dp(this, 8), 0, PhoneUi.dp(this, 4));
        root.addView(status);

        accountBox = PhoneUi.column(this);
        root.addView(accountBox, new LinearLayout.LayoutParams(-1, -2));

        tabRow = PhoneUi.row(this);
        tabRow.setPadding(0, PhoneUi.dp(this, 4), 0, PhoneUi.dp(this, 6));
        root.addView(tabRow, new LinearLayout.LayoutParams(-1, -2));

        scrollView = new ScrollView(this);
        scrollView.setVerticalScrollBarEnabled(false);
        content = PhoneUi.column(this);
        content.setPadding(0, 0, 0, PhoneUi.dp(this, 24));
        scrollView.addView(content, new ScrollView.LayoutParams(-1, -2));
        scrollView.getViewTreeObserver().addOnScrollChangedListener(this::maybeLoadHistoryPage);
        root.addView(scrollView, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(PhoneNav.bar(this, PhoneNav.MINE), new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
    }

    private void render() {
        account = Account.load(this);
        boolean loggedIn = account.loggedIn();
        status.setText(loggedIn
                ? "已登录 " + account.displayName()
                    + (library.error() == null || library.error().isEmpty()
                        ? " · 手机和电视的收藏、历史、预约同一份"
                        : " · 同步失败：" + library.error())
                : "未登录：可以先随便看；登录后收藏、历史和预约才会同步");

        renderAccountRow(loggedIn);
        renderUpdateRow();
        renderTabs();
        renderTabContent(loggedIn);
    }

    private void renderAccountRow(boolean loggedIn) {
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
            TextView login = PhoneUi.button(this, "登录", true);
            login.setOnClickListener(v -> startActivity(new Intent(this, LoginActivity.class)));
            accountBox.addView(login, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    /** 「我的」页固定的检查更新入口（不需要登录）。 */
    private void renderUpdateRow() {
        TextView check = PhoneUi.button(this, "检查更新", false);
        check.setOnClickListener(v -> checkUpdate());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = PhoneUi.dp(this, 8);
        accountBox.addView(check, lp);
    }

    private void checkUpdate() {
        status.setText("正在检查更新…");
        new Thread(() -> {
            cn.hongguo.tv.update.Updater.Result r = cn.hongguo.tv.update.Updater.checkPhone(this);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                render();
                showUpdateResult(r);
            });
        }, "phone-update").start();
    }

    private final cn.hongguo.tv.update.ApkInstaller.Handoff updateHandoff =
            new cn.hongguo.tv.update.ApkInstaller.Handoff();

    private void showUpdateResult(cn.hongguo.tv.update.Updater.Result r) {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("检查更新");
        if (r.ok && r.updateAvailable) {
            StringBuilder msg = new StringBuilder(r.message());
            if (r.notes != null && !r.notes.isEmpty()) msg.append("\n\n").append(r.notes);
            if (r.size > 0) msg.append("\n\n安装包 ").append(r.size / 1024 / 1024).append("MB");
            b.setMessage(msg.toString());
            b.setPositiveButton("下载并安装", (d, w) -> downloadAndInstall(r));
            b.setNeutralButton("用浏览器下载", (d, w) -> cn.hongguo.tv.update.Updater.openDownloadPage(this, r.pageUrl));
            b.setNegativeButton("稍后", null);
        } else {
            b.setMessage(r.message());
            b.setPositiveButton("知道了", null);
            b.setNegativeButton("取消", null);
        }
        b.show();
    }

    /** 手机版也走应用内直接下载：下到 cache/updates，校验 sha256 后交给系统安装器。 */
    private void downloadAndInstall(cn.hongguo.tv.update.Updater.Result r) {
        if (r.apkUrl == null || r.apkUrl.isEmpty()) {
            status.setText("更新信息里没有安装包地址");
            return;
        }
        java.io.File dir = new java.io.File(getCacheDir(), "updates");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            status.setText("无法创建下载目录");
            return;
        }
        final java.io.File dst = new java.io.File(dir, "hongguo-phone-" + r.latest + ".apk");
        if (dst.isFile() && dst.length() == r.size && sha256Matches(dst, r.sha256)) {
            startInstall(dst, r.latest);
            return;
        }
        final android.app.ProgressDialog pd = new android.app.ProgressDialog(this);
        pd.setTitle("下载更新 " + r.latest);
        pd.setMessage("准备中…");
        pd.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> cn.hongguo.tv.update.ApkInstaller.download(
                r.apkUrl, r.sha256, r.size, dst,
                new cn.hongguo.tv.update.ApkInstaller.Progress() {
                    @Override public void onProgress(int pct, long done, long total) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            pd.setProgress(pct);
                            pd.setMessage(pct + "%  " + (done / 1024 / 1024) + " / " + (total / 1024 / 1024) + " MB");
                        });
                    }

                    @Override public void onError(String message) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            pd.dismiss();
                            status.setText(message);
                        });
                    }

                    @Override public void onDone(java.io.File apk) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            pd.dismiss();
                            status.setText("下载完成，正在安装…");
                            startInstall(apk, r.latest);
                        });
                    }
                }), "phone-update-download").start();
    }

    private void startInstall(java.io.File apk, String version) {
        cn.hongguo.tv.update.ApkInstaller.InstallResult result = updateHandoff.start(this, apk, version);
        if (result == cn.hongguo.tv.update.ApkInstaller.InstallResult.FAILED) {
            status.setText("安装包与当前应用不匹配，或系统安装器不可用。");
        } else if (result == cn.hongguo.tv.update.ApkInstaller.InstallResult.REQUESTED_PERMISSION) {
            status.setText("请在系统设置里允许本应用安装未知应用，返回后继续安装");
        }
    }

    private static boolean sha256Matches(java.io.File f, String expect) {
        try {
            return expect.equalsIgnoreCase(cn.hongguo.tv.update.ApkInstaller.sha256(f));
        } catch (Throwable e) {
            return false;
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
                historyGrid = null;
                historyShown = 0;
                historyTotal = 0;
                historyRestoreCount = 0;
                historyRestoreScroll = 0;
                ui.removeCallbacks(renderWhenSynced);
                render();
                scrollView.scrollTo(0, 0);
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
        if (tab != 0) {
            historyGrid = null;
            historyShown = 0;
            historyTotal = 0;
        }
        if (!loggedIn) {
            // 未登录只留上面那个「登录」按钮，这里不再重复一个。
            content.addView(emptyText("登录后才能同步" + TABS[tab]));
            return;
        }
        String owner = account.libraryKey();
        if (tab == 0) renderHistory(owner);
        else if (tab == 1) renderFavorites(owner);
        else renderReservations();
    }

    // ------------------------------------------------------------------ 三个页签

    private void renderHistory(String owner) {
        historyOwner = owner;
        historyGrid = null;
        historyShown = 0;
        historyTotal = HistoryStore.get(this).count(owner);
        int firstSize = HISTORY_PAGE_SIZE * HISTORY_INITIAL_PAGES;
        int want = Math.max(firstSize, historyRestoreCount);
        List<WatchRecord> history = new ArrayList<>();
        while (history.size() < want) {
            List<WatchRecord> chunk = HistoryStore.get(this).page(owner, "",
                    history.size(), Math.min(200, want - history.size()));
            if (chunk.isEmpty()) break;
            history.addAll(chunk);
        }
        final int restoreY = historyRestoreScroll;
        historyRestoreCount = 0;
        historyRestoreScroll = 0;
        if (history.isEmpty()) {
            historyTotal = 0;
            content.addView(emptyText("还没有观看记录"));
            return;
        }
        historyGrid = PhoneUi.column(this);
        content.addView(historyGrid, new LinearLayout.LayoutParams(-1, -2));
        appendTilesToGrid(historyGrid, historyTiles(history));
        historyShown = history.size();
        if (historyTotal < historyShown) historyTotal = historyShown;
        cn.hongguo.tv.util.DiagLog.log("history-render", "shown=" + historyShown
                + " total=" + historyTotal + " got=" + history.size());
        // 同步结束后的刷新回到原来滚动位置；首次进入保持顶部。
        scrollView.post(() -> {
            if (restoreY > 0) scrollView.scrollTo(0, restoreY);
            maybeLoadHistoryPage();
        });
    }

    private List<Tile> historyTiles(List<WatchRecord> records) {
        List<Tile> tiles = new ArrayList<>();
        for (WatchRecord record : records) {
            Tile tile = new Tile();
            tile.id = record.seriesId;
            tile.title = record.title;
            tile.cover = record.cover;
            tile.count = record.total;
            tile.episodeNum = record.episode;
            tile.kind = 0;
            tile.playable = true;
            tile.meta = "看到第 " + record.episode + " 集";
            tile.progress = record.duration > 0
                    ? (int) Math.max(0, Math.min(100, record.position * 100 / record.duration))
                    : -1;
            tiles.add(tile);
        }
        return tiles;
    }

    /** 滚动到离底部不远时再取下一页 8 条，追加到现有网格末尾（不重建已有卡片）。 */
    private void maybeLoadHistoryPage() {
        if (tab != 0 || historyGrid == null || historyLoading || !account.loggedIn()) return;
        if (historyShown >= historyTotal) return;
        View child = scrollView.getChildAt(0);
        if (child == null) return;
        int viewBottom = scrollView.getScrollY() + scrollView.getHeight();
        int contentBottom = child.getMeasuredHeight();
        if (contentBottom - viewBottom > PhoneUi.dp(this, HISTORY_LOAD_MORE_DP)) return;
        historyLoading = true;
        try {
            List<WatchRecord> more = HistoryStore.get(this).page(historyOwner, "", historyShown, HISTORY_PAGE_SIZE);
            if (more.isEmpty()) {
                historyTotal = historyShown;
                return;
            }
            appendTilesToGrid(historyGrid, historyTiles(more));
            historyShown += more.size();
            if (historyTotal < historyShown) historyTotal = historyShown;
            cn.hongguo.tv.util.DiagLog.log("history-page", "shown=" + historyShown
                    + " total=" + historyTotal + " got=" + more.size());
        } finally {
            historyLoading = false;
        }
        scrollView.post(this::maybeLoadHistoryPage);
    }

    private void renderFavorites(String owner) {
        List<Api.Series> favorites = HistoryStore.get(this).favorites(owner);
        if (favorites.isEmpty()) {
            content.addView(emptyText("还没有收藏：详情页右上角可以收藏"));
            return;
        }
        List<Tile> tiles = new ArrayList<>();
        for (Api.Series series : favorites) {
            Tile tile = new Tile();
            tile.id = series.seriesId;
            tile.title = series.title;
            tile.cover = series.cover;
            tile.intro = series.intro;
            tile.count = series.episodeCount;
            tile.meta = series.episodeCount > 0 ? "共 " + series.episodeCount + " 集" : "";
            tile.kind = 1;
            tile.playable = true;
            tiles.add(tile);
        }
        renderGrid(tiles);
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

        // 预约内部再分「未上线 / 已上线」两个小页签。
        LinearLayout sub = PhoneUi.row(this);
        sub.setPadding(0, 0, 0, PhoneUi.dp(this, 10));
        TextView offlineTab = PhoneUi.button(this, "未上线 " + offline.size(), !reservesOnline);
        offlineTab.setOnClickListener(v -> {
            if (reservesOnline) {
                reservesOnline = false;
                render();
            }
        });
        sub.addView(offlineTab);
        TextView onlineTab = PhoneUi.button(this, "已上线 " + online.size(), reservesOnline);
        onlineTab.setOnClickListener(v -> {
            if (!reservesOnline) {
                reservesOnline = true;
                render();
            }
        });
        LinearLayout.LayoutParams onlineLp = new LinearLayout.LayoutParams(-2, -2);
        onlineLp.leftMargin = PhoneUi.dp(this, 8);
        sub.addView(onlineTab, onlineLp);
        content.addView(sub, new LinearLayout.LayoutParams(-1, -2));

        List<Reservations.Item> source = reservesOnline ? online : offline;
        if (!source.isEmpty()) {
            List<Tile> tiles = new ArrayList<>();
            for (Reservations.Item item : source) {
                Tile tile = new Tile();
                tile.id = item.id;
                tile.title = item.title;
                tile.cover = item.cover;
                tile.count = item.episodeCount;
                tile.kind = 2;
                tile.playable = item.online;
                tile.meta = item.online
                        ? (item.episodeCount > 0 ? "已上线 · 共 " + item.episodeCount + " 集" : "已上线")
                        : reservationMeta(item);
                tiles.add(tile);
            }
            renderGrid(tiles);
        }
        if (reservations.isEmpty()) {
            content.addView(emptyText("这个账号还没有预约"));
        } else if (source.isEmpty()) {
            content.addView(emptyText(reservesOnline ? "还没有已上线的预约" : "没有待上线的预约"));
        }
        content.addView(emptyText("预约和取消目前只能在电脑版操作；这里只同步展示结果"));
    }

    private String reservationMeta(Reservations.Item item) {
        if (!item.note.isEmpty()) return item.note;
        if (item.publishAt > 0) {
            return "预计 " + new SimpleDateFormat("M月d日", Locale.CHINA).format(new Date(item.publishAt)) + " 上线";
        }
        return "待上线";
    }

    // ------------------------------------------------------------------ 卡片网格

    /** 两列海报卡片：图 + 剧名 + 一行说明 +（可选）进度条。 */
    private void renderGrid(List<Tile> tiles) {
        LinearLayout grid = PhoneUi.column(this);
        content.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        appendTilesToGrid(grid, tiles);
    }

    /** 往指定网格追加卡片（历史分页时只加新的一页，不重建已有卡片）。 */
    private void appendTilesToGrid(LinearLayout grid, List<Tile> tiles) {
        if (grid == null || tiles == null || tiles.isEmpty()) return;
        int gap = PhoneUi.dp(this, 12);
        int available = PhoneUi.screenWidth(this) - PhoneUi.dp(this, 32);
        int cardWidth = (available - gap) / COLUMNS;
        int start = 0;
        while (start < tiles.size()) {
            LinearLayout row = PhoneUi.row(this);
            row.setPadding(0, 0, 0, gap);
            int count = Math.min(COLUMNS, tiles.size() - start);
            for (int k = 0; k < count; k++) {
                View card = tileCard(tiles.get(start + k), cardWidth);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardWidth, -2);
                if (k > 0) lp.leftMargin = gap;
                row.addView(card, lp);
            }
            for (int k = count; k < COLUMNS; k++) {
                View spacer = new View(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardWidth, 1);
                lp.leftMargin = gap;
                row.addView(spacer, lp);
            }
            grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
            start += COLUMNS;
        }
    }

    private View tileCard(final Tile tile, int cardWidth) {
        LinearLayout card = PhoneUi.column(this);
        card.setBackground(PhoneUi.rounded(PhoneUi.CARD, 12, this));
        card.setClickable(true);
        card.setOnClickListener(v -> {
            if (tile.kind == 0) playFromHistory(tile);
            else if (tile.playable) {
                PhonePlay.open(this, api, tileSeries(tile), message -> status.setText(message));
            } else {
                // 预约里还没上线的那几部没有可播集数，进详情看预计上线时间。
                openDetail(tile);
            }
        });

        int coverWidth = cardWidth;
        int coverHeight = Math.round(cardWidth * 4f / 3f);
        FrameLayout cover = new FrameLayout(this);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(PhoneUi.rounded(0xFF23262E, 12, this));
        image.setClipToOutline(true);
        // 封面单独裁圆角，跟卡片背景的 12dp 对齐；删除按钮放在外层不被裁切。
        FrameLayout imageClip = new FrameLayout(this);
        imageClip.setBackground(PhoneUi.rounded(0xFF23262E, 12, this));
        imageClip.setClipToOutline(true);
        imageClip.addView(image, new FrameLayout.LayoutParams(coverWidth, coverHeight));
        cover.addView(imageClip, new FrameLayout.LayoutParams(coverWidth, coverHeight));
        ImageLoader.load(image, tile.cover);

        TextView remove = PhoneUi.text(this, "✕", 12, 0xFFFFFFFF);
        remove.setGravity(Gravity.CENTER);
        remove.setBackground(PhoneUi.rounded(0x99000000, 14, this));
        remove.setOnClickListener(v -> confirmRemove(tile));
        FrameLayout.LayoutParams removeLp = new FrameLayout.LayoutParams(
                PhoneUi.dp(this, 28), PhoneUi.dp(this, 28), Gravity.TOP | Gravity.END);
        removeLp.topMargin = PhoneUi.dp(this, 6);
        removeLp.rightMargin = PhoneUi.dp(this, 6);
        cover.addView(remove, removeLp);

        card.addView(cover, new LinearLayout.LayoutParams(coverWidth, coverHeight));

        // 标题固定占两行、说明固定占一行、进度条区域固定高度：
        // 历史/收藏/预约卡片无论标题一行还是两行、有没有进度条，外面尺寸都完全一样。
        TextView name = PhoneUi.text(this, tile.title, 13, PhoneUi.TEXT);
        name.setMaxLines(2);
        name.setMinLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(PhoneUi.dp(this, 8), PhoneUi.dp(this, 7), PhoneUi.dp(this, 8), 0);
        card.addView(name);

        TextView meta = PhoneUi.text(this, tile.meta == null || tile.meta.isEmpty() ? " " : tile.meta,
                11, PhoneUi.DIM);
        meta.setMaxLines(1);
        meta.setMinLines(1);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        meta.setPadding(PhoneUi.dp(this, 8), PhoneUi.dp(this, 3), PhoneUi.dp(this, 8), 0);
        card.addView(meta);

        int innerWidth = cardWidth - PhoneUi.dp(this, 16);
        int barHeight = PhoneUi.dp(this, 3);
        FrameLayout progressArea = new FrameLayout(this);
        progressArea.setPadding(PhoneUi.dp(this, 8), PhoneUi.dp(this, 6),
                PhoneUi.dp(this, 8), PhoneUi.dp(this, 10));
        if (tile.progress >= 0) {
            FrameLayout track = new FrameLayout(this);
            track.setBackground(PhoneUi.rounded(0xFF2A2E36, 2, this));
            View fill = new View(this);
            fill.setBackground(PhoneUi.rounded(PhoneUi.ACCENT, 2, this));
            track.addView(fill, new FrameLayout.LayoutParams(
                    Math.max(PhoneUi.dp(this, 4), Math.round(innerWidth * tile.progress / 100f)), barHeight));
            progressArea.addView(track, new FrameLayout.LayoutParams(-1, barHeight));
        }
        LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(
                -1, PhoneUi.dp(this, 6 + 3 + 10));
        card.addView(progressArea, progressLp);
        return card;
    }

    // ------------------------------------------------------------------ 控件与跳转

    private TextView emptyText(String message) {
        TextView view = PhoneUi.text(this, message, 12, PhoneUi.DIM);
        view.setLineSpacing(PhoneUi.dp(this, 3), 1f);
        return view;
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

    /** 历史卡片点一下直接播上次那一集，不再过详情页。 */
    private void playFromHistory(final Tile tile) {
        status.setText("正在打开「" + tile.title + "」第 " + tile.episodeNum + " 集…");
        loader.execute(() -> {
            try {
                JSONArray list = Api.parseEpisodes(api.episodes(tile.id), tile.id);
                int start = 0;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item != null && item.optInt("num", i + 1) == tile.episodeNum) {
                        start = i;
                        break;
                    }
                }
                final JSONArray payload = list;
                final int index = start;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    render();
                    if (payload.length() == 0) {
                        status.setText("这部剧暂时没有可播放的集数");
                        return;
                    }
                    Intent intent = new Intent(this, PlayerActivity.class);
                    intent.putExtra(PlayerActivity.EXTRA_SERIES_ID, tile.id);
                    intent.putExtra(PlayerActivity.EXTRA_TITLE, tile.title);
                    intent.putExtra(PlayerActivity.EXTRA_COVER, tile.cover);
                    intent.putExtra(PlayerActivity.EXTRA_EPISODES, payload.toString());
                    intent.putExtra(PlayerActivity.EXTRA_INDEX,
                            Math.max(0, Math.min(index, payload.length() - 1)));
                    // 集号为准：播放器按自己的列表过滤后再定位，避免下标错位。
                    intent.putExtra(PlayerActivity.EXTRA_NUM, tile.episodeNum);
                    startActivity(intent);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    status.setText("打开失败，再点一次试试");
                });
            }
        });
    }

    private void confirmRemove(final Tile tile) {
        String what = tile.kind == 1 ? "收藏" : tile.kind == 2 ? "预约" : "观看记录";
        new AlertDialog.Builder(this)
                .setMessage("删除这条" + what + "？\n" + tile.title)
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> removeTile(tile))
                .show();
    }

    /** 历史只删本机（带墓碑，云端旧记录不会把它顶回来）；收藏和预约还要通知云端。 */
    private void removeTile(final Tile tile) {
        final String owner = account.libraryKey();
        if (tile.kind == 0) {
            HistoryStore.get(this).remove(owner, tile.id);
            render();
            return;
        }
        final Account snapshot = account;
        status.setText("正在删除…");
        loader.execute(() -> {
            String error = "";
            try {
                if (tile.kind == 1) {
                    accountApi.setFavorite(snapshot, tile.id, false);
                    Api.Series series = new Api.Series();
                    series.seriesId = tile.id;
                    series.title = tile.title;
                    series.cover = tile.cover;
                    series.episodeCount = tile.count;
                    HistoryStore.get(this).favorite(owner, series, false);
                } else {
                    accountApi.setReservation(snapshot, tile.id, false);
                }
            } catch (Exception failure) {
                error = failure.getMessage() == null ? "删除失败" : failure.getMessage();
            }
            final String message = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!message.isEmpty()) {
                    render();
                    status.setText("删除失败：" + message);
                    return;
                }
                if (tile.kind == 2) {
                    List<Reservations.Item> left = new ArrayList<>();
                    for (Reservations.Item item : reservations) {
                        if (!item.id.equals(tile.id)) left.add(item);
                    }
                    reservations = left;
                }
                render();
                status.setText(tile.kind == 1 ? "已取消收藏" : "已取消预约");
            });
        });
    }

    /** 卡片数据转成 Api.Series，直接播和信息弹窗都用得上。 */
    private Api.Series tileSeries(Tile tile) {
        Api.Series series = new Api.Series();
        series.seriesId = tile.id;
        series.title = tile.title;
        series.cover = tile.cover;
        series.intro = tile.intro;
        series.episodeCount = tile.count;
        return series;
    }

    private void openDetail(Tile tile) {
        Intent intent = new Intent(this, DetailActivity.class);
        intent.putExtra(DetailActivity.EXTRA_ID, tile.id);
        intent.putExtra(DetailActivity.EXTRA_TITLE, tile.title);
        intent.putExtra(DetailActivity.EXTRA_COVER, tile.cover);
        intent.putExtra(DetailActivity.EXTRA_INTRO, tile.intro);
        intent.putExtra(DetailActivity.EXTRA_COUNT, tile.count);
        startActivity(intent);
    }
}

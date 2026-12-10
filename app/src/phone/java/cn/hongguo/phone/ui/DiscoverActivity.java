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
import cn.hongguo.tv.cache.SeasonCatalog;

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
    private LinearLayout sortRow, content;
    private ScrollView scroll;
    private TextView status, moreBtn;

    private int genre, sort = 0, offset;
    private boolean loading, hasMore = true;
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // 首次启动先领一台本机匿名设备，内容接口与取流都用它（失败就退回随包身份）。
        if (cn.hongguo.tv.v5.DeviceRegistration.load(this) == null) {
            cn.hongguo.tv.v5.DeviceRegistration.ensure(this);
        }
        api = new Api(this);
        buildUi();
        load(true);
        // 临时：v5 移植探针，只在 debug 构建里响应。
        if (cn.hongguo.tv.BuildConfig.DEBUG && getIntent() != null) {
            if (getIntent().getStringExtra("seasonProbe") != null) runSeasonProbe(getIntent().getStringExtra("seasonProbe"));
            if (getIntent().getStringExtra("openSeries") != null) {
                openSeriesProbe(getIntent().getStringExtra("openSeries"), getIntent().getStringExtra("openTitle"));
            }
            if ("1".equals(getIntent().getStringExtra("v5Register"))) runRegisterProbe();
            if ("1".equals(getIntent().getStringExtra("v5Spike"))) runDigestSpike();
        }
        if (cn.hongguo.tv.BuildConfig.DEBUG && getIntent() != null
                && "1".equals(getIntent().getStringExtra("v5Session"))) {
            runV5SessionProbe();
        }
        // 首次启动在后台给自己领一台匿名播放设备（不阻塞界面）。
        if (cn.hongguo.tv.v5.DeviceRegistration.load(this) == null) {
            new Thread(() -> cn.hongguo.tv.v5.DeviceRegistration.ensure(this), "v5-register").start();
        }

        // 季接口诊断：正式包也能跑，方便真机确认 plan/v 是否给全季。
        if (getIntent() != null && getIntent().getStringExtra("seasonCell") != null) {
            runSeasonCellProbe(getIntent().getStringExtra("seasonCell"));
        }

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

        LinearLayout header = PhoneSearchBar.header(this);
        PhoneSearchBar.addField(this, header);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // 分类（短剧 / 漫剧 / AI 短剧）已按需求去掉，默认就是短剧。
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
        // 不用 View.setOnScrollChangeListener（API 23）：Android 5 的盒子上没有这个方法。
        scroll.getViewTreeObserver().addOnScrollChangedListener(() -> {
            View child = scroll.getChildAt(0);
            if (child == null || loading || !hasMore) return;
            int y = scroll.getScrollY();
            if (y + scroll.getHeight() >= child.getHeight() - PhoneUi.dp(this, 400)) load(false);
        });
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(PhoneNav.bar(this, PhoneNav.DISCOVER), new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
        renderTabs();
    }

    private void renderTabs() {
        sortRow.removeAllViews();
        for (int i = 0; i < SORT_NAMES.length; i++) {
            final int index = i;
            TextView tab = PhoneUi.text(this, SORT_NAMES[i], 13,
                    i == sort ? 0xFF17181C : PhoneUi.TEXT);
            tab.setPadding(PhoneUi.dp(this, 14), PhoneUi.dp(this, 6),
                    PhoneUi.dp(this, 14), PhoneUi.dp(this, 6));
            tab.setBackground(i == sort
                    ? PhoneUi.rounded(PhoneUi.ACCENT, 16, this)
                    : PhoneUi.rounded(PhoneUi.CARD, 16, 0x22FFFFFF, this));
            tab.setClickable(true);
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

    /** 临时：v5 主机直连探针。 */

    /** 临时探针入口：后台线程跑，避免卡主线程。 */
    private void runDigestSpike() {
        final java.io.File library = new java.io.File(getApplicationInfo().nativeLibraryDir, "libhongguo_signer.so");
        java.io.File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        final java.io.File out = new java.io.File(dir, "digest.txt");
        try {
            java.io.FileWriter clear = new java.io.FileWriter(out, false);
            clear.write("");
            clear.close();
        } catch (Exception ignored) {
        }
        // 16MB 栈：SDK 的 digest 内部会递归建表，默认 1MB 容易栈溢出。
        Thread worker = new Thread(null, () -> V5DigestSpike.run(library, out), "v5-spike", 16L * 1024 * 1024);
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
    }

    /** 临时：跑一次设备注册，结果写外部 files/v5register.txt。 */
    private void runRegisterProbe() {
        java.io.File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        final java.io.File out = new java.io.File(dir, "v5register.txt");
        try {
            java.io.FileWriter clear = new java.io.FileWriter(out, false);
            clear.write("");
            clear.close();
        } catch (Exception ignored) {
        }
        final android.content.Context self = this;
        Thread worker = new Thread(null, () -> {
            long started = System.currentTimeMillis();
            try {
                cn.hongguo.tv.v5.DeviceRegistration.Identity identity =
                        cn.hongguo.tv.v5.DeviceRegistration.register(self);
                cn.hongguo.tv.v5.V5Session.append(out, "ok device_id=" + identity.deviceId
                        + " iid=" + identity.iid + " ms=" + (System.currentTimeMillis() - started) + "\\n");
            } catch (Throwable error) {
                cn.hongguo.tv.v5.V5Session.append(out, "failed " + error.getClass().getSimpleName()
                        + ": " + String.valueOf(error.getMessage()) + "\\n");
            }
        }, "v5-register", 8L * 1024 * 1024);
        worker.start();
    }

    /** 临时：跑一次 v5 会话交换，结果写外部 files/v5session.txt。 */
    private void runV5SessionProbe() {
        java.io.File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        final java.io.File out = new java.io.File(dir, "v5session.txt");
        try {
            java.io.FileWriter clear = new java.io.FileWriter(out, false);
            clear.write("");
            clear.close();
        } catch (Exception ignored) {
        }
        final android.content.Context self = this;
        Thread worker = new Thread(null, () -> {
            try {
                java.io.ByteArrayOutputStream config = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream input = getAssets().open("sdk-app-config.encoded")) {
                    byte[] block = new byte[4096];
                    int count;
                    while ((count = input.read(block)) > 0) config.write(block, 0, count);
                }
                cn.hongguo.tv.v5.V5Codec.Materials materials =
                        cn.hongguo.tv.v5.V5Codec.decodeAppConfig(config.toByteArray(), "8662");
                java.io.File lib = new java.io.File(getApplicationInfo().nativeLibraryDir, "libhongguo_signer.so");
                byte[] imageBytes = cn.hongguo.tv.util.Io.readFile(lib);
                cn.hongguo.tv.v5.V5Codec.ImageParts image = cn.hongguo.tv.v5.V5Codec.readSdkImage(imageBytes);
                boolean digestReady = cn.hongguo.tv.v5.V5Digest.initialize(self);
                byte[] probe = new byte[52];
                byte[] digestValue = cn.hongguo.tv.v5.V5Digest.digest(probe, 0, 1700000000);
                cn.hongguo.tv.v5.V5Session.append(out, "init=" + digestReady + " digest="
                        + (digestValue == null ? "null" : digestValue.length) + "\\n");
                cn.hongguo.tv.v5.V5Session.Session session =
                        cn.hongguo.tv.v5.V5Session.exchange(self, materials, image, out);
                cn.hongguo.tv.v5.V5Session.append(out, "status=" + session.status
                        + " tokenLen=" + session.token.length() + "\\n");
            } catch (Throwable error) {
                cn.hongguo.tv.v5.V5Session.append(out, "failed " + error.getClass().getSimpleName()
                        + ": " + String.valueOf(error.getMessage()) + "\\n");
            }
        }, "v5-session", 16L * 1024 * 1024);
        worker.start();
    }

    /** 临时：查某部剧的季信息，结果写外部 files/seasons.txt。 */
    /** DEBUG：直接读官方「系列剧」单元并写盘，用来确认 plan/v 是否给全季。 */
    private void runSeasonCellProbe(final String sid) {
        java.io.File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        final java.io.File out = new java.io.File(dir, "season-cell.txt");
        try { new java.io.FileWriter(out, false).close(); } catch (Exception ignored) {
        }
        new Thread(() -> {
            try {
                long started = System.currentTimeMillis();
                java.util.List<cn.hongguo.tv.cache.SeasonRepository.Season> list =
                        cn.hongguo.tv.cache.SeasonCell.read(api, sid);
                long cost = System.currentTimeMillis() - started;
                StringBuilder text = new StringBuilder();
                text.append("sid=").append(sid).append(" cost=").append(cost).append("ms count=")
                        .append(list.size()).append("\\n");
                for (cn.hongguo.tv.cache.SeasonRepository.Season season : list) {
                    text.append("  第").append(season.number).append("季 episode_cnt=")
                            .append(season.series.episodeCount).append(" title=")
                            .append(season.series.title).append(" hot=")
                            .append(season.series.hot).append("\\n");
                }
                try (java.io.FileWriter writer = new java.io.FileWriter(out, true)) {
                    writer.write(text.toString());
                }
            } catch (Exception error) {
                try (java.io.FileWriter writer = new java.io.FileWriter(out, true)) {
                    writer.write("failed: " + error + "\\n");
                } catch (Exception ignored) {
                }
            }
        }, "season-cell-probe").start();
    }

    private void runSeasonProbe(final String query) {
        java.io.File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        final java.io.File out = new java.io.File(dir, "seasons.txt");
        try {
            java.io.FileWriter clear = new java.io.FileWriter(out, false);
            clear.write("");
            clear.close();
        } catch (Exception ignored) {
        }
        new Thread(() -> {
            try {
                java.util.List<cn.hongguo.tv.api.Api.Series> found = api.seasonSearch(query);
                cn.hongguo.tv.v5.V5Session.append(out, "search=" + query + " results=" + found.size() + "\n");
                for (cn.hongguo.tv.api.Api.Series series : found) {
                    cn.hongguo.tv.api.SeasonMatcher.Title parsed =
                            cn.hongguo.tv.api.SeasonMatcher.parseTitle(series.title);
                    cn.hongguo.tv.v5.V5Session.append(out, "  " + series.seriesId + "  " + series.title
                            + "  idx=" + parsed.index + " safe=" + parsed.safe
                            + " base=[" + parsed.base + "] key=[" + SeasonCatalog.key(parsed.base) + "]\n");
                }
                if (!found.isEmpty()) {
                    java.util.Map<String, cn.hongguo.tv.api.SeasonMatcher.Metadata> metas =
                            api.seasonDetails(java.util.Collections.singletonList(found.get(0).seriesId));
                    cn.hongguo.tv.api.SeasonMatcher.Metadata meta = metas.get(found.get(0).seriesId);
                    cn.hongguo.tv.v5.V5Session.append(out, "meta=" + (meta == null ? "null"
                            : ("album=" + meta.relatedAlbumId + " season=" + meta.seasonIndex
                            + " multi=" + meta.multiSeason + " official=" + meta.official()
                            + " kind=" + meta.contentType + " count=" + meta.series.episodeCount)) + "\n");
                }
                if (!found.isEmpty()) {
                    cn.hongguo.tv.api.Api.Series first = found.get(0);
                    cn.hongguo.tv.cache.SeasonRepository repository =
                            new cn.hongguo.tv.cache.SeasonRepository(api);
                    java.util.List<cn.hongguo.tv.cache.SeasonRepository.Season> seasons;
                    try {
                        seasons = repository.overview(first.seriesId).items;
                    } catch (Exception official) {
                        seasons = repository.overviewByTitle(first.seriesId, first.title).items;
                    }
                    cn.hongguo.tv.v5.V5Session.append(out, "overview=" + seasons.size() + " seasons\n");
                    for (cn.hongguo.tv.cache.SeasonRepository.Season season : seasons) {
                        cn.hongguo.tv.v5.V5Session.append(out, "  S" + season.number + " "
                                + season.series.seriesId + " " + season.series.title
                                + " count=" + season.series.episodeCount + "\n");
                    }
                }
            } catch (Throwable error) {
                cn.hongguo.tv.v5.V5Session.append(out, "failed " + error + "\n");
            }
        }, "season-probe").start();
    }

    /** 临时：直接打开某部剧的播放页。 */
    private void openSeriesProbe(final String seriesId, final String title) {
        final cn.hongguo.tv.api.Api.Series series = new cn.hongguo.tv.api.Api.Series();
        series.seriesId = seriesId;
        series.title = title == null ? "" : title;
        if (getIntent() != null && getIntent().getBooleanExtra("picker", false)) {
            android.util.Log.i("HgSeasonProbe", "picker extra forwarded");
        }
        PhonePlay.open(this, api, series, message -> android.util.Log.w("HgSeasonProbe", message));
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
            status.setVisibility(View.VISIBLE);
            status.setText("这个分类暂时没有内容");
            return;
        }
        status.setVisibility(View.GONE);
        // 分组标题：左边「热播短剧」，右边更新时间口径。
        LinearLayout head = PhoneUi.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, PhoneUi.dp(this, 6), 0, PhoneUi.dp(this, 10));
        TextView label = PhoneUi.title(this, SORT_NAMES[sort] + "短剧", 16);
        head.addView(label);
        head.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        TextView count = PhoneUi.text(this, items.size() + " 部", 11, PhoneUi.DIM);
        head.addView(count);
        content.addView(head);
        int gap = PhoneUi.dp(this, 14);
        int cardWidth = (PhoneUi.screenWidth(this) - PhoneUi.dp(this, 32) - gap) / 2;
        PhoneUi.fillGrid(this, content, items, 2, gap, cardWidth, this::openDetail);

        moreBtn = PhoneUi.button(this, hasMore ? "加载更多" : "没有更多了", false);
        moreBtn.setEnabled(hasMore);
        moreBtn.setOnClickListener(v -> load(false));
        LinearLayout footer = PhoneUi.row(this);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, PhoneUi.dp(this, 14), 0, PhoneUi.dp(this, 8));
        footer.addView(moreBtn);
        content.addView(footer);
    }

    /** 点卡片直接开播，不过详情页；取不到集数时把原因显示在状态行。 */
    private void openDetail(Api.Series series) {
        PhonePlay.open(this, api, series, message -> {
            if (status != null) status.setText(message);
        });
    }
}
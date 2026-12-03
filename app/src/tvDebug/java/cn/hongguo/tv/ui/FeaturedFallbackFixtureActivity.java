package cn.hongguo.tv.ui;

import android.os.Bundle;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Exercise the official website fallback with a controlled response order. */
public final class FeaturedFallbackFixtureActivity extends MainActivity {
    public static final String FAIL_FRESH = "fail_fresh";
    public final CountDownLatch hotAttempted = new CountDownLatch(1);
    public final CountDownLatch freshStarted = new CountDownLatch(1);
    public final CountDownLatch releaseFresh = new CountDownLatch(1);

    @Override public File getCacheDir() {
        File dir = new File(super.getCacheDir(), "qa-featured-fallback");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IllegalStateException("首页验收缓存目录不可用");
        }
        return dir;
    }

    @Override protected void onCreate(Bundle saved) {
        if (!getPackageName().endsWith(".qa") || Account.load(this).loggedIn()) {
            throw new IllegalStateException("首页回退验收仅限访客 QA 包");
        }
        File catalog = new File(getCacheDir(), "catalog-v1");
        for (String rail : new String[]{"hot_score", "online_time", "featured_hot"}) {
            File snapshot = new File(catalog, "0--" + rail + ".json");
            if (snapshot.exists() && !snapshot.delete()) throw new IllegalStateException("首页验收快照无法重置");
        }
        super.onCreate(saved);
    }

    @Override List<Api.Series> loadFeaturedCategory(int genre, String order) throws IOException {
        if ("hot_score".equals(order)) {
            hotAttempted.countDown();
            throw new IOException("验收：热播分类离线");
        }
        if (!"online_time".equals(order)) throw new IOException("首页验收收到意外排序");
        freshStarted.countDown();
        try {
            if (!releaseFresh.await(60, TimeUnit.SECONDS)) throw new IOException("新剧栏验收超时");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("新剧栏验收已结束", e);
        }
        if (getIntent().getBooleanExtra(FAIL_FRESH, false)) throw new IOException("验收：新剧分类离线");
        return Collections.emptyList();
    }
}

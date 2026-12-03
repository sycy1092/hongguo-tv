package cn.hongguo.tv.ui;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.CatalogRepository;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Live homepage regression: the late fresh rail must preserve the successful website hot rail. */
public final class FeaturedFallbackDeviceTest extends InstrumentationTestCase {
    private FeaturedFallbackFixtureActivity home;

    public void testLateEmptyFreshRailKeepsOfficialHeroAndHotRail() throws Exception {
        checkLateFresh(false);
    }

    public void testLateFailedFreshRailKeepsOfficialHeroAndHotRail() throws Exception {
        checkLateFresh(true);
    }

    private void checkLateFresh(boolean failFresh) throws Exception {
        Context target = getInstrumentation().getTargetContext();
        assertEquals("cn.hongguo.tv.qa", target.getPackageName());
        assertFalse("首页验收需要独立访客用户", Account.load(target).loggedIn());
        home = (FeaturedFallbackFixtureActivity) getInstrumentation().startActivitySync(
                new Intent(target, FeaturedFallbackFixtureActivity.class)
                        .putExtra(FeaturedFallbackFixtureActivity.FAIL_FRESH, failFresh)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        assertTrue("热播分类未触发失败条件", home.hotAttempted.await(5, TimeUnit.SECONDS));
        assertTrue("新剧栏未启动", home.freshStarted.await(5, TimeUnit.SECONDS));

        Field pending = MainActivity.class.getDeclaredField("pendingHomeRails");
        pending.setAccessible(true);
        awaitUi("新剧栏等待时官网热播未显示", () -> pending.getInt(home) == 1
                && hasText(home.getWindow().getDecorView(), "精选好剧 · 短剧"));
        List<Api.Series> official = new CatalogRepository(home).cached(0, "", "featured_hot");
        assertFalse("本次官网回退没有写入热播作品", official.isEmpty());
        verifyHome(official);

        home.releaseFresh.countDown();
        awaitUi("新剧栏返回后渲染未完成", () -> pending.getInt(home) == 0);
        verifyHome(official);
    }

    private void verifyHome(List<Api.Series> official) throws Exception {
        onUi(() -> {
            View root = home.getWindow().getDecorView();
            Api.Series first = official.get(0);
            View hero = root.findViewWithTag("hero:" + first.seriesId);
            assertNotNull("首页没有展示官网第一部作品的选集入口", hero);
            assertTrue("首页主推剧名不符", hasText((View) hero.getParent(), first.title));
            assertTrue("热播栏标题消失", hasText(root, "正在热播"));
            View firstCard = root.findViewWithTag("series:" + first.seriesId + ":hot_score");
            assertNotNull("热播栏第一部作品消失", firstCard);
            ViewGroup rail = (ViewGroup) firstCard.getParent();
            assertEquals("热播卡片数量变化", official.size(), rail.getChildCount());
            for (int i = 0; i < official.size(); i++) {
                Api.Series series = official.get(i);
                View card = rail.getChildAt(i);
                assertEquals("热播顺序变化", "series:" + series.seriesId + ":hot_score", card.getTag());
                assertTrue("热播卡片未显示对应剧名", hasText(card, series.title));
            }
            assertTrue("首页成功状态被覆盖", hasText(root, "精选好剧 · 短剧"));
            assertNull("首页显示了空片单重试按钮", root.findViewWithTag("retry-catalog"));
            assertFalse("空的新剧栏仍显示在首页", hasText(root, "新鲜上架"));
            return null;
        });
    }

    private static boolean hasText(View view, String text) {
        if (view instanceof TextView && text.contentEquals(((TextView) view).getText())) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasText(group.getChildAt(i), text)) return true;
            }
        }
        return false;
    }

    private <T> T onUi(Callable<T> check) throws Exception {
        FutureTask<T> task = new FutureTask<>(check);
        getInstrumentation().runOnMainSync(task);
        return task.get();
    }

    private void awaitUi(String description, Callable<Boolean> condition) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 25000;
        do {
            if (onUi(condition)) return;
            SystemClock.sleep(40);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail(description);
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (home != null) {
                home.releaseFresh.countDown();
                onUi(() -> { home.finish(); return null; });
                awaitUi("首页验收页面未销毁", home::isDestroyed);
            }
        } finally {
            super.tearDown();
        }
    }
}

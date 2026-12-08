package cn.hongguo.tv.ui;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.test.InstrumentationTestCase;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.graphics.Rect;
import android.widget.TextView;
import cn.hongguo.tv.account.Account;
import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Tests the real rankings worker and focus graph with controlled responses. */
public class RankingsDeviceTest extends InstrumentationTestCase {
    private Activity activity;
    private RankingsFixtureActivity rankings;

    @Override protected void setUp() throws Exception {
        super.setUp();
        assertTrue(getInstrumentation().getTargetContext().getPackageName().endsWith(".qa"));
        assertFalse(Account.load(getInstrumentation().getTargetContext()).loggedIn());
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (rankings != null) rankings.releaseSlow.countDown();
            if (activity != null) {
                main(() -> { if (!activity.isDestroyed()) activity.finish(); return null; });
                waitFor("榜单页面没有销毁", activity::isDestroyed);
            }
            getInstrumentation().waitForIdleSync();
        } finally { super.tearDown(); }
    }

    private void open() { open(1); }

    private void open(int count) {
        rankings = (RankingsFixtureActivity) getInstrumentation().startActivitySync(
                new Intent(getInstrumentation().getTargetContext(), RankingsFixtureActivity.class)
                        .putExtra("fixture_count", count)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        activity = rankings;
        waitFor("默认系列剧推荐榜未显示", () -> title().contains("series/recommend"));
    }

    public void testDenseGridShowsTwelveAndRemoteReachesAllFifty() {
        open(50);
        waitFor("首屏没有完整显示 12 部作品", () -> main(() -> {
            int visible = 0; Rect bounds = new Rect();
            for (int i = 0; i < results().getChildCount(); i++) {
                View card = results().getChildAt(i);
                if (card.getGlobalVisibleRect(bounds) && bounds.width() == card.getWidth()
                        && bounds.height() == card.getHeight()) visible++;
            }
            return visible >= 12;
        }));
        assertEquals(50, (int) main(() -> results().getChildCount()));
        assertTrue("长标题卡片的文字被裁切", main(() -> textFits(results().getChildAt(0))));
        main(() -> results().getChildAt(0).requestFocus());
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        waitFor("右键未到第二名", () -> main(() -> rankings.getCurrentFocus() == results().getChildAt(1)));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        waitFor("下键未保持同列到第五名", () -> main(() -> rankings.getCurrentFocus() == results().getChildAt(4)));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
        waitFor("上键未返回第二名", () -> main(() -> rankings.getCurrentFocus() == results().getChildAt(1)));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        for (int i = 0; i < 16; i++) getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        waitFor("未能滚动到最后一排的第 50 名", () -> main(() -> {
            View last=results().getChildAt(49);Rect bounds=new Rect();
            return rankings.getCurrentFocus()==last && last.getGlobalVisibleRect(bounds)
                    && bounds.height()==last.getHeight();
        }));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(main(() -> rankings.getCurrentFocus() == results().getChildAt(49)));
        for (int i = 0; i < 16; i++) getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
        waitFor("首排向上没有回到榜单选择", () -> focusIs("rank-board:recommend"));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
        waitFor("榜单选择向上没有回到当前分类", () -> focusIs("rank-category:series"));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
        waitFor("分类向左不能到返回按钮", () -> focusIs("rank-back"));
    }

    private boolean textFits(View view) {
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            if (text.getLayout() == null) return false;
            int lines = Math.min(text.getMaxLines(), text.getLayout().getLineCount());
            int required = text.getLayout().getLineBottom(lines - 1);
            int available = text.getHeight() - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom();
            return required <= available;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) if (!textFits(group.getChildAt(i))) return false;
        }
        return true;
    }

    public void testSeriesBoardsAndRemoteCanReachTheRankedResult() {
        open();
        assertNotNull(view("rank-category:series"));
        assertNotNull(view("rank-board:new"));
        assertNull(view("rank-board:hot"));
        main(() -> rankings.getWindow().getDecorView().findViewWithTag("rank-category:series").requestFocus());
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        waitFor("系列剧分类向下未到推荐榜", () -> focusIs("rank-board:recommend"));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        waitFor("新季榜没有请求与显示真实选择", () -> title().contains("series/new"));
        assertTrue(rankings.requests.contains("series/new"));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
        waitFor("榜单向下未到第一名", () -> focusIs("rank-item:9913377000000000081"));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
        waitFor("第一名向上未回到已选新季榜", () -> focusIs("rank-board:new"));
        click("rank-category:comic");
        waitFor("漫剧榜未保留", () -> title().contains("comic/new"));
        assertNotNull(view("rank-board:hot"));
    }

    public void testLateBoardResultCannotReplaceNewSelection() throws Exception {
        checkLate(false);
    }

    public void testLateBoardErrorCannotReplaceNewSelection() throws Exception {
        checkLate(true);
    }

    private void checkLate(boolean fail) throws Exception {
        open();
        rankings.slowNew = true;
        rankings.failSlow = fail;
        click("rank-board:new");
        assertTrue(rankings.slowStarted.await(4, TimeUnit.SECONDS));
        assertEquals("切榜时保留了旧榜内容", 0, (int) main(() -> results().getChildCount()));
        click("rank-board:recommend");
        waitFor("新选择没有先显示", () -> title().contains("series/recommend"));
        String before = title();
        rankings.releaseSlow.countDown();
        assertTrue(rankings.slowFinished.await(4, TimeUnit.SECONDS));
        getInstrumentation().waitForIdleSync();
        assertEquals(before, title());
        assertNull(view("rank-retry"));
    }

    public void testFailureAndEmptyBoardCanBeRetried() {
        open();
        rankings.failNewOnce = true;
        click("rank-board:new");
        waitFor("失败后未提供重试", () -> view("rank-retry") != null);
        click("rank-retry");
        waitFor("重试没有重新请求原榜单", () -> title().contains("series/new"));
        assertEquals(2, rankings.newAttempts.get());
        click("rank-board:recommend");
        waitFor("未回到推荐榜", () -> title().contains("series/recommend"));
        rankings.emptyNew = true;
        click("rank-board:new");
        waitFor("空榜单未提供刷新", () -> view("rank-retry") != null);
        assertTrue(main(() -> ((TextView) field("status")).getText().toString()).contains("暂时没有内容"));
        rankings.emptyNew = false;
        click("rank-retry");
        waitFor("空榜单刷新后没有恢复内容", () -> title().contains("series/new"));
    }

    public void testHomeEntryAndBackRestoreTheRankNavigation() {
        MainActivity home = (MainActivity) getInstrumentation().startActivitySync(
                new Intent(getInstrumentation().getTargetContext(), MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        activity = home;
        waitFor("首页排行入口不存在", () -> home.hasWindowFocus()
                && home.getWindow().getDecorView().findViewWithTag("nav-rank") != null);
        Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(RankingsActivity.class.getName(), null, false);
        Activity opened = null;
        try {
            main(() -> {
                View nav = home.getWindow().getDecorView().findViewWithTag("nav-rank");
                nav.requestFocus();
                return nav.performClick();
            });
            opened = getInstrumentation().waitForMonitorWithTimeout(monitor, 10000);
            assertNotNull("排行入口没有打开榜单页", opened);
            final Activity rankPage = opened;
            waitFor("榜单页没有进入前台", rankPage::hasWindowFocus);
            getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            waitFor("返回后没有恢复排行入口焦点", () -> home.hasWindowFocus()
                    && home.getCurrentFocus() != null && "nav-rank".equals(home.getCurrentFocus().getTag()));
        } finally {
            getInstrumentation().removeMonitor(monitor);
            if (opened != null) {
                Activity target = opened;
                main(() -> { if (!target.isDestroyed()) target.finish(); return null; });
            }
        }
    }

    private ViewGroup results() { return (ViewGroup) field("results"); }
    private String title() {
        return main(() -> results().getChildCount() > 0
                && results().getChildAt(0).getContentDescription() != null
                ? results().getChildAt(0).getContentDescription().toString() : "");
    }
    private boolean focusIs(String tag) {
        return main(() -> rankings.getCurrentFocus() != null && tag.equals(rankings.getCurrentFocus().getTag()));
    }
    private View view(String tag) { return main(() -> rankings.getWindow().getDecorView().findViewWithTag(tag)); }
    private void click(String tag) {
        assertTrue("控件不可操作：" + tag, main(() -> {
            View target = rankings.getWindow().getDecorView().findViewWithTag(tag);
            if (target == null) return false;
            target.requestFocus();
            return target.performClick();
        }));
    }
    private Object field(String name) {
        try { Field field = RankingsActivity.class.getDeclaredField(name); field.setAccessible(true); return field.get(rankings); }
        catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }
    private <T> T main(Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> result.set(action.get()));
        return result.get();
    }
    private void waitFor(String message, Supplier<Boolean> condition) {
        long deadline = System.currentTimeMillis() + 12000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.get()) return;
            try { Thread.sleep(25); } catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
        }
        fail(message);
    }
}

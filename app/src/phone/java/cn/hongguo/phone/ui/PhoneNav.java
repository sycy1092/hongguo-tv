package cn.hongguo.phone.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 底部导航：发现 / 排行榜 / 我的。
 *
 * 三个页面各自是独立 Activity（没引 AndroidX，不搭 Fragment），切换时直接
 * startActivity + finish 当前页，栈里始终只留一个页面，返回键就是退出应用。
 *
 * 推荐流暂时下线：它一进就自动连续取流，容易触发上游限流；入口先藏起来，
 * 需要时从代码里打开 RecommendActivity 仍可进入。
 */
final class PhoneNav {

    /** 推荐页暂时不在导航里露面，传这个值表示「没有选中项」。 */
    static final int RECOMMEND = -1;
    static final int DISCOVER = 0;
    static final int RANKINGS = 1;
    static final int MINE = 2;

    private static final String[] LABELS = {"发现", "排行榜", "我的"};

    private PhoneNav() {}

    /** 生成底部导航条，current 传当前页，点别的项会切过去。 */
    static LinearLayout bar(Activity activity, int current) {
        LinearLayout row = PhoneUi.row(activity);
        row.setBackgroundColor(0xFF14171D);
        int height = PhoneUi.dp(activity, 56);
        row.setLayoutParams(new LinearLayout.LayoutParams(-1, height));
        for (int index = 0; index < LABELS.length; index++) {
            final int target = index;
            boolean selected = index == current;
            LinearLayout item = PhoneUi.column(activity);
            item.setGravity(Gravity.CENTER);
            item.setClickable(true);
            item.setBackgroundColor(selected ? 0xFF1B1F27 : Color.TRANSPARENT);
            TextView label = PhoneUi.text(activity, LABELS[index], 13,
                    selected ? PhoneUi.ACCENT : PhoneUi.DIM);
            label.setGravity(Gravity.CENTER);
            item.addView(label);
            View underline = new View(activity);
            underline.setBackgroundColor(selected ? PhoneUi.ACCENT : Color.TRANSPARENT);
            LinearLayout.LayoutParams underlineLp = new LinearLayout.LayoutParams(
                    PhoneUi.dp(activity, 22), PhoneUi.dp(activity, 2));
            underlineLp.topMargin = PhoneUi.dp(activity, 5);
            item.addView(underline, underlineLp);
            item.setOnClickListener(v -> {
                if (target == current) return;
                open(activity, target);
            });
            row.addView(item, new LinearLayout.LayoutParams(0, height, 1));
        }
        return row;
    }

    private static void open(Activity activity, int target) {
        Class<?> page = target == RANKINGS ? RankingsActivity.class
                : target == MINE ? MineActivity.class
                : DiscoverActivity.class;
        Intent intent = new Intent(activity, page);
        // 顶层只留一个页面：新页面起来后关掉当前页，避免栈里堆一个。
        intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        activity.startActivity(intent);
        activity.finish();
        activity.overridePendingTransition(0, 0);
    }
}

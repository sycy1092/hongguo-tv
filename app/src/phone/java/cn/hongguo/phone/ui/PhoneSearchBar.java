package cn.hongguo.phone.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;

/**
 * 页面头部的搜索框：直接在里面输入，回车（或键盘搜索键）就带着关键词进搜索页。
 *
 * 除了「我的」，所有页面的头部都用这个，不再先点一个「搜索」按钮再跳页。
 */
final class PhoneSearchBar {

    private PhoneSearchBar() {}

    /** 返回一个圆角搜索输入框，宽度靠外部 LayoutParams 控制。 */
    static EditText field(final Activity activity, String hint) {
        EditText input = new EditText(activity);
        input.setHint(hint == null || hint.isEmpty() ? "搜剧名" : hint);
        input.setHintTextColor(0xFF6E7480);
        input.setTextColor(PhoneUi.TEXT);
        input.setTextSize(13);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setBackground(PhoneUi.rounded(PhoneUi.CARD, 18, 0x22FFFFFF, activity));
        input.setPadding(PhoneUi.dp(activity, 14), PhoneUi.dp(activity, 6),
                PhoneUi.dp(activity, 14), PhoneUi.dp(activity, 6));
        input.setOnEditorActionListener((v, actionId, event) -> {
            submit(activity, input);
            return true;
        });
        return input;
    }

    private static void submit(Activity activity, EditText input) {
        String query = input.getText().toString().trim();
        if (query.isEmpty()) return;
        input.clearFocus();
        open(activity, query);
        input.setText("");
    }

    static void open(Context context, String query) {
        Intent intent = new Intent(context, SearchActivity.class);
        intent.putExtra(SearchActivity.EXTRA_QUERY, query);
        context.startActivity(intent);
    }

    /** 头部一行：搜索框铺满（可选右侧留一个按钮位置）。 */
    static LinearLayout header(Activity activity) {
        LinearLayout row = PhoneUi.row(activity);
        row.setPadding(PhoneUi.dp(activity, 16), PhoneUi.dp(activity, 10),
                PhoneUi.dp(activity, 16), PhoneUi.dp(activity, 6));
        return row;
    }

    static void addField(Activity activity, LinearLayout row) {
        EditText input = field(activity, "搜剧名");
        row.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
    }

    /** 头部左侧放一个小标题，右侧放搜索框。 */
    static void addTitleAndField(Activity activity, LinearLayout row, String title) {
        android.widget.TextView label = PhoneUi.title(activity, title, 16);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1);
        row.addView(label, titleLp);
        EditText input = field(activity, "搜剧名");
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, -2, 1);
        inputLp.leftMargin = PhoneUi.dp(activity, 10);
        row.addView(input, inputLp);
    }

    static void hide(View view) {
        if (view != null) view.setVisibility(View.GONE);
    }
}

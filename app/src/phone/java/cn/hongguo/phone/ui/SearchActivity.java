package cn.hongguo.phone.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.hongguo.tv.api.Api;

/** 手机搜索：输入剧名，两列结果，点进详情。 */
public class SearchActivity extends Activity {

    private static final String TAG = "HgPhoneSearch";
    /** 从别的页面带过来的关键词：打开就自动搜。 */
    static final String EXTRA_QUERY = "query";

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private Api api;
    private EditText input;
    private LinearLayout results;
    private TextView status;
    private int generation;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        api = new Api(this);
        buildUi();
        String preset = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_QUERY);
        if (preset != null && !preset.trim().isEmpty()) {
            input.setText(preset.trim());
            input.clearFocus();
            search();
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
        root.setPadding(PhoneUi.dp(this, 14), PhoneUi.dp(this, 12), PhoneUi.dp(this, 14), 0);

        LinearLayout bar = PhoneUi.row(this);
        TextView back = PhoneUi.button(this, "返回", false);
        back.setOnClickListener(v -> finish());
        bar.addView(back);

        input = new EditText(this);
        input.setHint("搜剧名");
        input.setHintTextColor(0xFF6E7480);
        input.setTextColor(PhoneUi.TEXT);
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setBackground(PhoneUi.rounded(PhoneUi.CARD, 10, 0x22FFFFFF, this));
        input.setPadding(PhoneUi.dp(this, 10), PhoneUi.dp(this, 8),
                PhoneUi.dp(this, 10), PhoneUi.dp(this, 8));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, -2, 1);
        inputLp.leftMargin = PhoneUi.dp(this, 8);
        bar.addView(input, inputLp);

        TextView go = PhoneUi.button(this, "搜索", true);
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(-2, -2);
        goLp.leftMargin = PhoneUi.dp(this, 8);
        bar.addView(go, goLp);
        go.setOnClickListener(v -> search());
        input.setOnEditorActionListener((v, actionId, event) -> {
            search();
            return true;
        });
        root.addView(bar);

        status = PhoneUi.text(this, "输入剧名开始搜索", 12, PhoneUi.DIM);
        status.setPadding(0, PhoneUi.dp(this, 12), 0, PhoneUi.dp(this, 6));
        root.addView(status);

        ScrollView scroll = new ScrollView(this);
        results = PhoneUi.column(this);
        results.setPadding(0, PhoneUi.dp(this, 4), 0, PhoneUi.dp(this, 24));
        scroll.addView(results, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(root);
    }

    private void search() {
        final String query = input.getText().toString().trim();
        if (query.isEmpty()) {
            status.setText("先输入剧名");
            return;
        }
        final int request = ++generation;
        status.setText("正在搜索…");
        results.removeAllViews();
        // 收起系统键盘，不然结果被挡掉一半。
        input.clearFocus();
        android.view.inputmethod.InputMethodManager keyboard =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(input.getWindowToken(), 0);
        loader.execute(() -> {
            try {
                List<Api.Series> items = parse(api.search(query));
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    render(query, items);
                });
            } catch (Exception error) {
                Log.w(TAG, "搜索失败", error);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != generation) return;
                    status.setText(error.getMessage() == null ? "搜索失败，请重试" : error.getMessage());
                });
            }
        });
    }

    /** search/tab/v 的结构：search_tabs[].data[] → video_data[]。 */
    private static List<Api.Series> parse(JSONObject body) {
        List<Api.Series> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        JSONArray tabs = body == null ? null : body.optJSONArray("search_tabs");
        if (tabs == null) return out;
        for (int i = 0; i < tabs.length(); i++) {
            JSONObject tab = tabs.optJSONObject(i);
            JSONArray data = tab == null ? null : tab.optJSONArray("data");
            if (data == null) continue;
            for (int k = 0; k < data.length(); k++) {
                JSONObject cell = data.optJSONObject(k);
                if (cell == null) continue;
                JSONArray videos = cell.optJSONArray("video_data");
                if (videos != null) {
                    for (int v = 0; v < videos.length(); v++) add(out, seen, videos.optJSONObject(v));
                }
                add(out, seen, cell);
            }
        }
        return out;
    }

    private static void add(List<Api.Series> out, Set<String> seen, JSONObject node) {
        Api.Series series = Api.Series.from(node);
        if (series != null && seen.add(series.seriesId)) out.add(series);
    }

    private void render(String query, List<Api.Series> items) {
        results.removeAllViews();
        if (items.isEmpty()) {
            status.setText("没有找到「" + query + "」");
            return;
        }
        status.setText("找到 " + items.size() + " 部");
        int gap = PhoneUi.dp(this, 10);
        int cardWidth = (PhoneUi.screenWidth(this) - PhoneUi.dp(this, 28) - gap) / 2;
        PhoneUi.fillGrid(this, results, items, 2, gap, cardWidth, series -> {
            // 搜索结果点一下直接开播。
            PhonePlay.open(this, api, series,
                    message -> status.setText(message));
        });
        if (results.getChildCount() > 0) results.setGravity(Gravity.TOP);
    }
}

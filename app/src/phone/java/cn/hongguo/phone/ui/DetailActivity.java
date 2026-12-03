package cn.hongguo.phone.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.PlayProgress;
import cn.hongguo.tv.ui.ImageLoader;

/** 手机详情页：封面、简介、选集。点集直接进播放页。 */
public class DetailActivity extends Activity {

    static final String EXTRA_ID = "seriesId";
    static final String EXTRA_TITLE = "title";
    static final String EXTRA_COVER = "cover";
    static final String EXTRA_INTRO = "intro";
    static final String EXTRA_COUNT = "episodeCount";

    private static final String TAG = "HgPhone";

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private Api api;
    private LibraryRepository library;
    private String seriesId, title;
    private LinearLayout episodeBox;
    private TextView status;
    private TextView resumeBtn;
    private TextView favoriteBtn;
    private boolean favorite, favoriteBusy;
    private final List<JSONObject> episodes = new ArrayList<>();

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        seriesId = getIntent().getStringExtra(EXTRA_ID);
        title = getIntent().getStringExtra(EXTRA_TITLE);
        api = new Api(this);
        library = LibraryRepository.get(this);
        buildUi();
        loadEpisodes();
    }

    @Override protected void onResume() {
        super.onResume();
        // 从播放页回来时进度已经变了：重新画一次选集，高亮才不会停在旧的那一集。
        if (!episodes.isEmpty()) renderEpisodes();
        updateResume();
        refreshFavorite();
    }

    /** 收藏状态：登录后向云端核对一次，未登录就是未收藏。 */
    private void refreshFavorite() {
        if (library == null || seriesId == null) return;
        library.loadFavorite(series(), result -> {
            if (isFinishing() || isDestroyed()) return;
            favorite = result.known && result.enabled;
            renderFavoriteButton();
        });
    }

    private void toggleFavorite() {
        if (seriesId == null || favoriteBusy) return;
        if (!Account.load(this).loggedIn()) {
            status.setText("收藏需要先登录");
            startActivity(new Intent(this, LoginActivity.class));
            return;
        }
        favoriteBusy = true;
        favoriteBtn.setEnabled(false);
        final boolean desired = !favorite;
        library.favorite(series(), desired, result -> {
            if (isFinishing() || isDestroyed()) return;
            favoriteBusy = false;
            favoriteBtn.setEnabled(true);
            if (!result.known) {
                status.setText(result.error == null || result.error.isEmpty() ? "收藏暂时没成功，请重试" : result.error);
                return;
            }
            favorite = result.enabled;
            status.setText(favorite ? "已加入收藏" : "已取消收藏");
            renderFavoriteButton();
        });
    }

    private void renderFavoriteButton() {
        if (favoriteBtn == null) return;
        favoriteBtn.setText(favorite ? "★ 已收藏" : "☆ 收藏");
        favoriteBtn.setBackground(favorite
                ? PhoneUi.rounded(PhoneUi.ACCENT, 10, this)
                : PhoneUi.rounded(PhoneUi.CARD, 10, 0x33FFFFFF, this));
        favoriteBtn.setTextColor(favorite ? 0xFF17181C : PhoneUi.TEXT);
    }

    /** 收藏接口要整条剧集信息，用进来的 Intent 参数拼一份。 */
    private Api.Series series() {
        Api.Series series = new Api.Series();
        series.seriesId = seriesId;
        series.title = title == null ? "" : title;
        series.cover = getIntent().getStringExtra(EXTRA_COVER);
        if (series.cover == null) series.cover = "";
        series.episodeCount = getIntent().getIntExtra(EXTRA_COUNT, 0);
        return series;
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        loader.shutdownNow();
    }

    private void buildUi() {
        LinearLayout root = PhoneUi.column(this);
        root.setBackgroundColor(PhoneUi.BG);

        LinearLayout bar = PhoneUi.row(this);
        bar.setPadding(PhoneUi.dp(this, 12), PhoneUi.dp(this, 12), PhoneUi.dp(this, 16), PhoneUi.dp(this, 6));
        TextView back = PhoneUi.button(this, "返回", false);
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        favoriteBtn = PhoneUi.button(this, "☆ 收藏", false);
        favoriteBtn.setOnClickListener(v -> toggleFavorite());
        bar.addView(favoriteBtn);
        root.addView(bar);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = PhoneUi.column(this);
        body.setPadding(PhoneUi.dp(this, 16), PhoneUi.dp(this, 6), PhoneUi.dp(this, 16), PhoneUi.dp(this, 28));

        LinearLayout head = PhoneUi.row(this);
        head.setGravity(Gravity.TOP);
        int coverWidth = PhoneUi.dp(this, 96);
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundColor(0xFF23262E);
        head.addView(cover, new LinearLayout.LayoutParams(coverWidth, Math.round(coverWidth * 4f / 3f)));
        ImageLoader.load(cover, getIntent().getStringExtra(EXTRA_COVER));

        LinearLayout copy = PhoneUi.column(this);
        copy.setPadding(PhoneUi.dp(this, 12), 0, 0, 0);
        TextView name = PhoneUi.title(this, title == null ? "" : title, 18);
        copy.addView(name);
        int count = getIntent().getIntExtra(EXTRA_COUNT, 0);
        TextView meta = PhoneUi.text(this, count > 0 ? "共 " + count + " 集" : "", 12, PhoneUi.DIM);
        meta.setPadding(0, PhoneUi.dp(this, 6), 0, 0);
        copy.addView(meta);
        resumeBtn = PhoneUi.button(this, "继续观看", true);
        resumeBtn.setOnClickListener(v -> playAt(resumeEpisode()));
        LinearLayout.LayoutParams resumeLp = new LinearLayout.LayoutParams(-2, -2);
        resumeLp.topMargin = PhoneUi.dp(this, 10);
        resumeBtn.setVisibility(View.GONE);
        copy.addView(resumeBtn, resumeLp);
        head.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(head);

        String intro = getIntent().getStringExtra(EXTRA_INTRO);
        if (intro != null && !intro.isEmpty()) {
            TextView text = PhoneUi.text(this, intro, 13, PhoneUi.DIM);
            text.setLineSpacing(PhoneUi.dp(this, 3), 1f);
            text.setPadding(0, PhoneUi.dp(this, 14), 0, 0);
            body.addView(text);
        }

        TextView heading = PhoneUi.title(this, "选集", 16);
        heading.setPadding(0, PhoneUi.dp(this, 18), 0, PhoneUi.dp(this, 8));
        body.addView(heading);

        status = PhoneUi.text(this, "正在读取集数…", 12, PhoneUi.DIM);
        body.addView(status);

        episodeBox = PhoneUi.column(this);
        body.addView(episodeBox);

        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    private void loadEpisodes() {
        loader.execute(() -> {
            try {
                JSONObject response = api.episodes(seriesId);
                JSONArray list = Api.parseEpisodes(response, seriesId);
                List<JSONObject> parsed = new ArrayList<>();
                for (int index = 0; index < list.length(); index++) {
                    JSONObject item = list.optJSONObject(index);
                    if (item != null && !item.optString("vid", "").isEmpty()) parsed.add(item);
                }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    episodes.clear();
                    episodes.addAll(parsed);
                    renderEpisodes();
                });
            } catch (Exception error) {
                Log.w(TAG, "集数加载失败", error);
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) status.setText("集数暂时读不到，返回重试");
                });
            }
        });
    }

    private void renderEpisodes() {
        episodeBox.removeAllViews();
        if (episodes.isEmpty()) {
            status.setText("这部剧暂时没有可播的集");
            return;
        }
        status.setText("共 " + episodes.size() + " 集");
        int columns = 5;
        int gap = PhoneUi.dp(this, 8);
        int cell = (PhoneUi.screenWidth(this) - PhoneUi.dp(this, 32) - gap * (columns - 1)) / columns;
        LinearLayout row = null;
        int watched = new PlayProgress(this).episode(seriesId);
        for (int index = 0; index < episodes.size(); index++) {
            if (index % columns == 0) {
                row = PhoneUi.row(this);
                row.setPadding(0, 0, 0, gap);
                episodeBox.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            final int position = index;
            int number = episodes.get(index).optInt("num", index + 1);
            TextView cellView = PhoneUi.text(this, String.valueOf(number), 14,
                    number == watched ? 0xFF17181C : PhoneUi.TEXT);
            cellView.setGravity(Gravity.CENTER);
            cellView.setPadding(0, PhoneUi.dp(this, 10), 0, PhoneUi.dp(this, 10));
            cellView.setBackground(number == watched
                    ? PhoneUi.rounded(PhoneUi.ACCENT, 8, this)
                    : PhoneUi.rounded(PhoneUi.CARD, 8, 0x22FFFFFF, this));
            cellView.setOnClickListener(v -> playAt(position));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cell, -2);
            if (index % columns != 0) lp.leftMargin = gap;
            row.addView(cellView, lp);
            if (index % columns == columns - 1) row = null;
        }
    }

    private int resumeEpisode() {
        int last = new PlayProgress(this).episode(seriesId);
        if (last <= 0) return 0;
        for (int index = 0; index < episodes.size(); index++) {
            if (episodes.get(index).optInt("num", index + 1) == last) return index;
        }
        return 0;
    }

    private void updateResume() {
        if (resumeBtn == null) return;
        int last = new PlayProgress(this).episode(seriesId);
        if (last > 0 && !episodes.isEmpty()) {
            resumeBtn.setVisibility(View.VISIBLE);
            resumeBtn.setText("继续观看 第 " + last + " 集");
        } else {
            resumeBtn.setVisibility(View.GONE);
        }
    }

    private void playAt(int index) {
        if (episodes.isEmpty()) return;
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra(PlayerActivity.EXTRA_SERIES_ID, seriesId);
        intent.putExtra(PlayerActivity.EXTRA_TITLE, title);
        intent.putExtra(PlayerActivity.EXTRA_COVER, getIntent().getStringExtra(EXTRA_COVER));
        JSONArray list = new JSONArray();
        for (JSONObject item : episodes) list.put(item);
        intent.putExtra(PlayerActivity.EXTRA_EPISODES, list.toString());
        intent.putExtra(PlayerActivity.EXTRA_INDEX, Math.max(0, Math.min(index, episodes.size() - 1)));
        startActivity(intent);
    }
}

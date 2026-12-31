package cn.hongguo.phone.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.ui.ImageLoader;

/**
 * 手机版共用的视图小工具。
 *
 * 和 TV 版一样不引 AndroidX：所有控件都是系统 View，纯 Java 构建，
 * 这样包体不变大，也不用为两个形态维护两套依赖。
 */
final class PhoneUi {

    static final int BG = 0xFF0F1115;
    static final int CARD = 0xFF191C22;
    static final int TEXT = 0xFFF2F3F5;
    static final int DIM = 0xFF9AA0AA;
    static final int ACCENT = 0xFFEAC58B;

    private PhoneUi() {}

    static int dp(Context c, float value) {
        return Math.round(value * c.getResources().getDisplayMetrics().density);
    }

    static LinearLayout column(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    static LinearLayout row(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.HORIZONTAL);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    static TextView text(Context c, String value, float size, int color) {
        TextView t = new TextView(c);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    static TextView title(Context c, String value, float size) {
        TextView t = text(c, value, size, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** 圆角背景；用于卡片、按钮和输入框。 */
    static GradientDrawable rounded(int color, float radius, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radius));
        return d;
    }

    static GradientDrawable rounded(int color, float radius, int strokeColor, Context c) {
        GradientDrawable d = rounded(color, radius, c);
        d.setStroke(dp(c, 1), strokeColor);
        return d;
    }

    static TextView button(Context c, String label, boolean primary) {
        TextView b = text(c, label, 14, primary ? 0xFF17181C : TEXT);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(c, 14), dp(c, 9), dp(c, 14), dp(c, 9));
        b.setBackground(primary
                ? rounded(ACCENT, 10, c)
                : rounded(CARD, 10, 0x33FFFFFF, c));
        b.setClickable(true);
        return b;
    }

    /** 海报卡：图 + 剧名 + 集数/热度。 */
    static LinearLayout posterCard(Context c, Api.Series series, int widthPx, View.OnClickListener click) {
        LinearLayout card = column(c);
        card.setBackground(rounded(CARD, 12, c));
        card.setClickable(true);
        card.setOnClickListener(click);

        ImageView image = new ImageView(c);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(rounded(0xFF23262E, 12, c));
        image.setClipToOutline(true);
        card.addView(image, new LinearLayout.LayoutParams(widthPx, Math.round(widthPx * 4f / 3f)));
        ImageLoader.load(image, series.cover);

        // 标题固定两行、说明固定一行，长标题换行也不会把某张卡片单独撑高。
        TextView name = text(c, series.title, 13, TEXT);
        name.setMaxLines(2);
        name.setMinLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(dp(c, 8), dp(c, 7), dp(c, 8), 0);
        card.addView(name);

        String meta = series.episodeCount > 0 ? "共 " + series.episodeCount + " 集" : series.hot;
        if (meta == null || meta.isEmpty()) meta = " ";
        TextView hint = text(c, meta, 11, DIM);
        hint.setMaxLines(1);
        hint.setMinLines(1);
        hint.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hint.setPadding(dp(c, 8), dp(c, 2), dp(c, 8), dp(c, 8));
        card.addView(hint);
        return card;
    }

    /** 两列网格：一次把整批剧集铺进容器，最后一行不满时用空 View 占位。 */
    static void fillGrid(Context c, LinearLayout column, List<Api.Series> items, int columns, int gapPx,
                         int cardWidthPx, CardTap tap) {
        LinearLayout row = null;
        for (int index = 0; index < items.size(); index++) {
            if (index % columns == 0) {
                row = row(c);
                row.setPadding(0, 0, 0, gapPx);
                column.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            final Api.Series series = items.get(index);
            View card = posterCard(c, series, cardWidthPx, v -> tap.onTap(series));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardWidthPx, -2);
            if (index % columns != 0) lp.leftMargin = gapPx;
            row.addView(card, lp);
            if (index % columns == columns - 1) row = null;
        }
        if (row != null) {
            for (int pad = items.size() % columns; pad > 0 && pad < columns; pad++) {
                View spacer = new View(c);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cardWidthPx, 1);
                lp.leftMargin = gapPx;
                row.addView(spacer, lp);
            }
        }
    }

    interface CardTap {
        void onTap(Api.Series series);
    }

    static int screenWidth(Context c) {
        return c.getResources().getDisplayMetrics().widthPixels;
    }

    static void marginBottom(View v, Context c, float dp) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).bottomMargin = dp(c, dp);
            v.setLayoutParams(lp);
        }
    }
}

package cn.hongguo.phone.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;

import cn.hongguo.tv.R;

/**
 * 官方同款左侧亮度条：平时只有一个居中的太阳图标；
 * 按住上下滑动时展开成竖向圆角胶囊，下半截白色点亮表示当前亮度。
 */
final class BrightnessBar extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final RectF rect = new RectF();
    private Drawable icon;
    private float value = 0.5f;
    private boolean expanded;

    BrightnessBar(Context context) {
        super(context);
        try {
            icon = context.getDrawable(R.drawable.ic_brightness);
            if (icon != null) icon.setTint(Color.WHITE);
        } catch (Exception ignored) {
        }
        paint.setStyle(Paint.Style.FILL);
    }

    void setBrightness(float value) {
        this.value = Math.max(0f, Math.min(1f, value));
        invalidate();
    }

    void setExpanded(boolean expanded) {
        this.expanded = expanded;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float radius = w / 2f;
        if (expanded) {
            rect.set(0, 0, w, h);
            paint.setColor(0x33FFFFFF);
            canvas.drawRoundRect(rect, radius, radius, paint);

            float top = h * (1f - value);
            canvas.save();
            clip.reset();
            clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.clipPath(clip);
            paint.setColor(0xCCFFFFFF);
            canvas.drawRect(0, top, w, h, paint);
            canvas.restore();
        }
        if (icon != null) {
            float size = dp(26);
            float cx = w / 2f, cy = h / 2f;
            icon.setBounds(Math.round(cx - size / 2f), Math.round(cy - size / 2f),
                    Math.round(cx + size / 2f), Math.round(cy + size / 2f));
            icon.setTint(expanded && value > 0.62f ? 0xFF3A3A3A : Color.WHITE);
            icon.draw(canvas);
        }
    }

    private float dp(int value) {
        return value * getResources().getDisplayMetrics().density;
    }
}

package com.yxtomasz.mergeshade;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 媒体进度条：底轨是整条圆角胶囊，已播放段按 Drawable level 裁剪且末端保持半圆。
 * 原生 ProgressBar/SeekBar 只负责 setLevel，不依赖 LayerDrawable/ClipDrawable 的裁剪行为。
 */
final class MediaProgressDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int trackColor;
    private final int activeColor;
    private final int trackHeight;
    private final RectF rect = new RectF();

    MediaProgressDrawable(int trackColor, int activeColor, int trackHeight) {
        this.trackColor = trackColor;
        this.activeColor = activeColor;
        this.trackHeight = Math.max(1, trackHeight);
    }

    @Override
    public void draw(Canvas canvas) {
        RectF b = new RectF(getBounds());
        if (b.width() <= 0 || b.height() <= 0) return;
        float cy = b.centerY();
        float top = cy - trackHeight / 2f;
        float radius = trackHeight / 2f;
        paint.setColor(trackColor);
        rect.set(b.left, top, b.right, top + trackHeight);
        canvas.drawRoundRect(rect, radius, radius, paint);

        float fraction = Math.max(0f, Math.min(1f, getLevel() / 10000f));
        if (fraction <= 0f) return;
        float width = b.width() * fraction;
        paint.setColor(activeColor);
        rect.set(b.left, top, b.left + width, top + trackHeight);
        canvas.drawRoundRect(rect, Math.min(radius, width / 2f), Math.min(radius, width / 2f), paint);
    }

    @Override
    public boolean onLevelChange(int level) {
        invalidateSelf();
        return true;
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
        invalidateSelf();
    }
}

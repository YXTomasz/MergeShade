package com.yxtomasz.mergeshade;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * 安卓原生媒体卡片的动态背景：专辑封面 center-crop 铺满圆角卡片，叠加逐渐加深的暗色 scrim
 * 保证白色文字/控件可读。无封面时退回从封面主色派生的渐变。
 */
final class MediaAlbumBackgroundDrawable extends Drawable {
    private final Bitmap bitmap;
    private final float cornerRadius;
    private final int fallbackTop;
    private final int fallbackBottom;
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final RectF rect = new RectF();
    private final Rect src = new Rect();

    MediaAlbumBackgroundDrawable(Bitmap bitmap, float cornerRadius, int fallbackTop, int fallbackBottom) {
        this.bitmap = bitmap;
        this.cornerRadius = cornerRadius;
        this.fallbackTop = fallbackTop;
        this.fallbackBottom = fallbackBottom;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        rect.set(b);
        clipPath.reset();
        clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW);
        int save = canvas.save();
        canvas.clipPath(clipPath);
        if (bitmap != null && bitmap.getWidth() > 0 && bitmap.getHeight() > 0) {
            int bw = bitmap.getWidth();
            int bh = bitmap.getHeight();
            float scale = Math.max(b.width() / (float) bw, b.height() / (float) bh);
            float srcW = b.width() / scale;
            float srcH = b.height() / scale;
            float left = (bw - srcW) / 2f;
            float top = (bh - srcH) / 2f;
            src.set(Math.round(left), Math.round(top), Math.round(left + srcW), Math.round(top + srcH));
            canvas.drawBitmap(bitmap, src, b, bitmapPaint);
        } else {
            fallbackPaint.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                    new int[]{fallbackTop, fallbackBottom}, null, Shader.TileMode.CLAMP));
            canvas.drawRect(b, fallbackPaint);
        }
        // 顶部轻压暗保证标题可读，底部更深一些让进度/图标从唱片封面上浮出来。
        scrimPaint.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom,
                new int[]{0x55000000, 0x66000000, 0x96000000},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(b, scrimPaint);
        canvas.restoreToCount(save);
        // 与 Material 3 深色卡片一致的极细边缘高光。
        Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1f, cornerRadius * 0.03f));
        edge.setColor(0x33FFFFFF);
        rect.inset(0.5f, 0.5f);
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, edge);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    @Override
    public void setAlpha(int alpha) {
        bitmapPaint.setAlpha(alpha);
        scrimPaint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        bitmapPaint.setColorFilter(colorFilter);
    }
}

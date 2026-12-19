package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;

/** IM 通知主头像：把 largeIcon 居中裁切成圆形并描一圈浅色细边。 */
final class AvatarView extends View {
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private Bitmap bitmap;
    private boolean roundedSquare;

    AvatarView(Context context) {
        super(context);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(Math.max(1f, context.getResources().getDisplayMetrics().density));
        ringPaint.setColor(0x66FFFFFF);
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(0x33FFFFFF);
    }

    void setBitmap(Bitmap b) {
        bitmap = b;
        invalidate();
    }

    /** true=右侧头像样式：居中裁成圆角方形，不描圆环；false=原 APP 图标位的圆形头像。 */
    void setRoundedSquare(boolean square) {
        roundedSquare = square;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (roundedSquare) {
            float radius = Math.min(w, h) * 0.22f;
            clip.reset();
            clip.addRoundRect(new RectF(0, 0, w, h), radius, radius, Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(clip);
            canvas.drawRect(0, 0, w, h, bgPaint);
            drawCenterCrop(canvas, w, h);
            canvas.restoreToCount(save);
            return;
        }
        float r = Math.min(w, h) / 2f;
        float cx = w / 2f;
        float cy = h / 2f;
        clip.reset();
        clip.addCircle(cx, cy, r, Path.Direction.CW);
        int save = canvas.save();
        canvas.clipPath(clip);
        canvas.drawRect(0, 0, w, h, bgPaint);
        drawCenterCrop(canvas, w, h);
        canvas.restoreToCount(save);
        canvas.drawCircle(cx, cy, Math.max(0f, r - ringPaint.getStrokeWidth() / 2f), ringPaint);
    }

    private void drawCenterCrop(Canvas canvas, int w, int h) {
        if (bitmap != null && !bitmap.isRecycled() && bitmap.getWidth() > 0 && bitmap.getHeight() > 0) {
            // CENTER_CROP：取源图中央的正方形区域，再铺满视图。
            int side = Math.min(bitmap.getWidth(), bitmap.getHeight());
            int sx = (bitmap.getWidth() - side) / 2;
            int sy = (bitmap.getHeight() - side) / 2;
            src.set(sx, sy, sx + side, sy + side);
            dst.set(0, 0, w, h);
            canvas.drawBitmap(bitmap, src, dst, bitmapPaint);
        }
    }
}

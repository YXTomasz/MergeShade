package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** 通知标题旁的触摸记录按钮图标：空闲为向右三角形，录制中为圆角方块。 */
final class TouchRecordIconView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path triangle = new Path();
    private boolean recording;

    TouchRecordIconView(Context context) {
        super(context);
        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    void setRecording(boolean value) {
        if (recording == value) return;
        recording = value;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (recording) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFF6262);
            float r = Math.min(w, h) * 0.27f;
            canvas.drawRoundRect(new RectF(w / 2f - r, h / 2f - r, w / 2f + r, h / 2f + r),
                    r * 0.22f, r * 0.22f, paint);
        } else {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            triangle.reset();
            float half = Math.min(w, h) * 0.33f;
            float cx = w / 2f, cy = h / 2f;
            triangle.moveTo(cx - half * 0.72f, cy - half);
            triangle.lineTo(cx + half * 0.95f, cy);
            triangle.lineTo(cx - half * 0.72f, cy + half);
            triangle.close();
            canvas.drawPath(triangle, paint);
        }
    }
}

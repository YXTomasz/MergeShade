package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** 回复按钮里的左向回复箭头（圆角填充，参考 Material reply 图标轮廓）。 */
final class ReplyIconView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    ReplyIconView(Context context) {
        super(context);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFFFFFFF);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        path.reset();
        path.moveTo(w * 0.42f, h * 0.24f);
        path.lineTo(w * 0.14f, h * 0.50f);
        path.lineTo(w * 0.42f, h * 0.76f);
        path.lineTo(w * 0.42f, h * 0.60f);
        path.cubicTo(w * 0.63f, h * 0.60f, w * 0.78f, h * 0.67f, w * 0.86f, h * 0.82f);
        path.cubicTo(w * 0.84f, h * 0.56f, w * 0.68f, h * 0.42f, w * 0.42f, h * 0.40f);
        path.close();
        canvas.drawPath(path, paint);
    }
}

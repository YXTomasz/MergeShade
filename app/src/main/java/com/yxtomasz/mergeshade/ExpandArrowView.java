package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** 按钮通知折叠时的圆角展开（V）图标；比分组标题栏的小箭头更陡、更粗，不再显得扁平。 */
final class ExpandArrowView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    ExpandArrowView(Context context) {
        super(context);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(0xFFFFFFFF);
        paint.setStrokeWidth(2.5f * context.getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        path.reset();
        path.moveTo(w * 0.22f, h * 0.30f);
        path.lineTo(w * 0.50f, h * 0.68f);
        path.lineTo(w * 0.78f, h * 0.30f);
        canvas.drawPath(path, paint);
    }
}

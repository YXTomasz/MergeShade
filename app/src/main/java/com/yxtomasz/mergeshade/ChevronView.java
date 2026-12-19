package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** 分组折叠箭头：默认朝下，展开时由外层做 rotation 动画翻成朝上。 */
final class ChevronView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    ChevronView(Context context) {
        super(context);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(0xFFFFFFFF);
        paint.setStrokeWidth(2.2f * context.getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        path.reset();
        path.moveTo(w * 0.22f, h * 0.36f);
        path.lineTo(w * 0.5f, h * 0.64f);
        path.lineTo(w * 0.78f, h * 0.36f);
        canvas.drawPath(path, paint);
    }
}

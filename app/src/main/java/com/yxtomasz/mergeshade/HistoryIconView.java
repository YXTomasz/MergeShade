package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** 通知标题栏「全部清除」左侧的小图标：圆形箭头 + 时钟指针（历史通知记录入口）。 */
final class HistoryIconView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;

    HistoryIconView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xE6FFFFFF);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        // 按 Material history 图标的 24dp 网格绘制，再缩放到视图大小
        float s = Math.min(w, h) / 24f * 0.94f;
        float tx = (w - 24f * s) / 2f;
        float ty = (h - 24f * s) / 2f;
        path.reset();
        // 圆环 + 左侧箭头
        path.moveTo(13f, 3f);
        path.cubicTo(8.03f, 3f, 4f, 7.03f, 4f, 12f);
        path.lineTo(1f, 12f);
        path.lineTo(4.89f, 15.89f);
        path.lineTo(4.96f, 16.03f);
        path.lineTo(9f, 12f);
        path.lineTo(6f, 12f);
        path.cubicTo(6f, 8.13f, 9.13f, 5f, 13f, 5f);
        path.cubicTo(16.87f, 5f, 20f, 8.13f, 20f, 12f);
        path.cubicTo(20f, 15.87f, 16.87f, 19f, 13f, 19f);
        path.cubicTo(11.07f, 19f, 9.32f, 18.21f, 8.06f, 16.94f);
        path.lineTo(6.64f, 18.36f);
        path.cubicTo(8.27f, 19.99f, 10.51f, 21f, 13f, 21f);
        path.cubicTo(17.97f, 21f, 22f, 16.97f, 22f, 12f);
        path.cubicTo(22f, 7.03f, 17.97f, 3f, 13f, 3f);
        path.close();
        // 时钟指针
        path.moveTo(12f, 8f);
        path.lineTo(12f, 13f);
        path.lineTo(16.28f, 15.54f);
        path.lineTo(17f, 14.33f);
        path.lineTo(13.5f, 12.25f);
        path.lineTo(13.5f, 8f);
        path.close();

        canvas.save();
        canvas.translate(tx, ty);
        canvas.scale(s, s);
        canvas.drawPath(path, paint);
        canvas.restore();
    }
}

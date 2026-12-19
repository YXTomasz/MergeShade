package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * 长按管理菜单里的圆片图标：
 *  - 0 = 关闭（铃铛带斜杠）
 *  - 1 = 更多设置（三个圆点）
 *  - 2 = 通知设置替代用：铃铛右下角一个空心小六边形，六边形中心一个圆点
 *  - 3 = 小窗打开（空心的微圆角矩形，参考系统“迷你小窗”图标的主体，不带加号和内部小窗）
 */
final class PillIconView extends View {
    static final int ICON_DISMISS = 0;
    static final int ICON_MORE = 1;
    static final int ICON_SETTINGS_BELL = 2;
    static final int ICON_SMALL_WINDOW = 3;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int icon;

    PillIconView(Context context, int icon) {
        super(context);
        this.icon = icon;
        float density = context.getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(0xFFFFFFFF);
        paint.setStrokeWidth(1.9f * density);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (icon == ICON_SMALL_WINDOW) {
            // 空心的微圆角矩形：仅描边，无内部填充/小窗、无加号。
            float left = w * 0.25f, top = h * 0.17f, right = w * 0.75f, bottom = h * 0.83f;
            float radius = w * 0.055f;
            // 用 addRoundRect + drawPath（与铃铛等描边图标同一绘制方式），确保只画白色边框，
            // 中间透明露出圆片背景；边框粗细沿用同一个 paint（1.9dp）。
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xFFFFFFFF);
            path.reset();
            path.addRoundRect(new RectF(left, top, right, bottom), radius, radius, Path.Direction.CW);
            canvas.drawPath(path, paint);
            return;
        }
        if (icon == ICON_MORE) {
            float r = w * 0.055f;
            float cy = h * 0.5f;
            canvas.drawCircle(w * 0.30f, cy, r, fill);
            canvas.drawCircle(w * 0.50f, cy, r, fill);
            canvas.drawCircle(w * 0.70f, cy, r, fill);
            return;
        }
        if (icon == ICON_SETTINGS_BELL) {
            // 铃铛轮廓（略偏左上，给右下角留出六边形位置）
            path.reset();
            path.moveTo(w * 0.20f, h * 0.60f);
            path.quadTo(w * 0.27f, h * 0.52f, w * 0.27f, h * 0.40f);
            path.quadTo(w * 0.28f, h * 0.21f, w * 0.46f, h * 0.21f);
            path.quadTo(w * 0.64f, h * 0.21f, w * 0.65f, h * 0.40f);
            path.quadTo(w * 0.65f, h * 0.52f, w * 0.72f, h * 0.60f);
            path.close();
            canvas.drawPath(path, paint);
            canvas.drawCircle(w * 0.46f, h * 0.69f, w * 0.05f, fill);
            // 右下角空心小六边形
            float cx = w * 0.70f, cy = h * 0.68f, r = w * 0.175f;
            Path hex = new Path();
            for (int i = 0; i < 6; i++) {
                double a = Math.PI / 3.0 * i - Math.PI / 6.0;
                float x = cx + (float) (Math.cos(a) * r);
                float y = cy + (float) (Math.sin(a) * r);
                if (i == 0) hex.moveTo(x, y); else hex.lineTo(x, y);
            }
            hex.close();
            canvas.drawPath(hex, paint);
            // 六边形中心圆点
            canvas.drawCircle(cx, cy, w * 0.045f, fill);
            return;
        }
        // 铃铛轮廓
        path.reset();
        path.moveTo(w * 0.24f, h * 0.64f);
        path.quadTo(w * 0.31f, h * 0.56f, w * 0.31f, h * 0.44f);
        path.quadTo(w * 0.32f, h * 0.25f, w * 0.50f, h * 0.25f);
        path.quadTo(w * 0.68f, h * 0.25f, w * 0.69f, h * 0.44f);
        path.quadTo(w * 0.69f, h * 0.56f, w * 0.76f, h * 0.64f);
        path.close();
        canvas.drawPath(path, paint);
        canvas.drawCircle(w * 0.50f, h * 0.73f, w * 0.055f, fill);
        // 斜杠
        canvas.drawLine(w * 0.24f, h * 0.22f, w * 0.76f, h * 0.78f, paint);
    }
}

package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** 自绘的媒体传输图标（播放/暂停/上一曲/下一曲），不依赖应用图标或平台版本。 */
final class MediaGlyphView extends View {
    static final int PLAY = 0;
    static final int PAUSE = 1;
    static final int PREVIOUS = 2;
    static final int NEXT = 3;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private int glyph = PLAY;

    MediaGlyphView(Context context) {
        super(context);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFFFFFFF);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setGlyph(int glyph) {
        if (this.glyph == glyph) return;
        this.glyph = glyph;
        invalidate();
    }

    void setGlyphColor(int color) {
        if (paint.getColor() == color) return;
        paint.setColor(color);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float s = Math.min(w, h);
        float cx = w / 2f;
        float cy = h / 2f;
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        switch (glyph) {
            case PAUSE: {
                // 与 MIUI 原生暂停动效的静止帧同形：两根末端全圆角的胶囊竖条。
                float bw = s * 0.235f;
                float bh = s * 0.64f;
                float gap = s * 0.12f;
                float r = bw / 2f;
                float top = cy - bh / 2f;
                canvas.drawRoundRect(new RectF(cx - gap - bw, top, cx - gap, top + bh),
                        r, r, paint);
                canvas.drawRoundRect(new RectF(cx + gap, top, cx + gap + bw, top + bh),
                        r, r, paint);
                break;
            }
            case PREVIOUS:
            case NEXT: {
                boolean next = glyph == NEXT;
                float dir = next ? 1f : -1f;
                // 竖条在图标前进方向的反侧。
                float barW = s * 0.115f;
                float barH = s * 0.48f;
                float bx = next ? cx - s * 0.36f : cx + s * 0.36f - barW;
                canvas.drawRoundRect(new RectF(bx, cy - barH / 2f, bx + barW, cy + barH / 2f),
                        barW * 0.35f, barW * 0.35f, paint);
                path.reset();
                // 三角形尖端朝该图标的方向。
                float tipX = cx + dir * s * 0.34f;
                float baseX = cx + dir * -s * 0.17f;
                path.moveTo(tipX, cy);
                path.lineTo(baseX, cy - s * 0.29f);
                path.lineTo(baseX, cy + s * 0.29f);
                path.close();
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                paint.setStrokeWidth(s * 0.085f);
                canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.FILL);
                break;
            }
            case PLAY:
            default: {
                path.reset();
                path.moveTo(cx + s * 0.34f, cy);
                path.lineTo(cx - s * 0.22f, cy - s * 0.32f);
                path.lineTo(cx - s * 0.22f, cy + s * 0.32f);
                path.close();
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                paint.setStrokeWidth(s * 0.10f);
                canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.FILL);
                break;
            }
        }
    }
}

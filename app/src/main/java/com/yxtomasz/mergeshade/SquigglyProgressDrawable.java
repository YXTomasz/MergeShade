package com.yxtomasz.mergeshade;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.animation.DecelerateInterpolator;

/**
 * Android 16/17 原生媒体面板的蛇形进度条（AOSP SystemUI SquigglyProgress）的 Java 移植。
 *
 * 原实现：
 * packages/SystemUI/src/com/android/systemui/media/controls/ui/drawable/SquigglyProgress.kt
 * Copyright (C) 2022 The Android Open Source Project, Apache License 2.0.
 *
 * 与 AOSP 原版一样用三次贝塞尔连接正弦波采样点，播放时相位随时间平滑前进、振幅渐起到满幅；
 * 但这里只在已播放区间生成波浪，并把振幅在进度点之前渐弱到 0，使波浪终点恰好落在 y=0 的
 * 中线上，与右侧未播放的直线连续衔接（不会出现之前波浪延伸到进度点右边或末端断开的问题）。
 */
final class SquigglyProgressDrawable extends Drawable {
    private static final float TWO_PI = (float) (Math.PI * 2.0);
    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private float heightFraction;
    private ValueAnimator heightAnimator;
    private float phaseOffset;
    private long lastFrameTime = -1L;
    /** 振幅从满幅渐弱到 0 的距离（单位：波长）。 */
    private final float transitionPeriods = 1.5f;
    private final float waveLength;
    private final float lineAmplitude;
    private final float phaseSpeed;
    private final float strokeWidth;
    private boolean animate;

    SquigglyProgressDrawable(float waveLength, float lineAmplitude, float phaseSpeed,
                             float strokeWidth, int activeColor, int trackColor) {
        this.waveLength = Math.max(1f, waveLength);
        this.lineAmplitude = Math.max(0f, lineAmplitude);
        this.phaseSpeed = phaseSpeed;
        this.strokeWidth = Math.max(1f, strokeWidth);
        wavePaint.setStyle(Paint.Style.STROKE);
        wavePaint.setStrokeCap(Paint.Cap.ROUND);
        wavePaint.setStrokeJoin(Paint.Join.ROUND);
        wavePaint.setStrokeWidth(this.strokeWidth);
        wavePaint.setColor(activeColor);
        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(activeColor);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setStrokeWidth(this.strokeWidth);
        linePaint.setColor(trackColor);
    }

    boolean isAnimating() {
        return animate;
    }

    void setAnimate(boolean value) {
        if (animate == value) return;
        animate = value;
        if (animate) lastFrameTime = SystemClock.uptimeMillis();
        if (heightAnimator != null) heightAnimator.cancel();
        heightAnimator = ValueAnimator.ofFloat(heightFraction, animate ? 1f : 0f);
        if (animate) {
            heightAnimator.setStartDelay(60L);
            heightAnimator.setDuration(800L);
            heightAnimator.setInterpolator(new DecelerateInterpolator(1.5f));
        } else {
            heightAnimator.setDuration(550L);
            heightAnimator.setInterpolator(new DecelerateInterpolator(1.8f));
        }
        heightAnimator.addUpdateListener(a -> {
            heightFraction = (float) a.getAnimatedValue();
            invalidateSelf();
        });
        heightAnimator.start();
    }

    @Override
    public void draw(Canvas canvas) {
        android.graphics.Rect b = getBounds();
        float totalWidth = b.width();
        if (totalWidth <= 0f || b.height() <= 0) return;
        if (animate) {
            // 和 AOSP 一样在 draw 中按单调时钟推进相位，并预约下一帧，波形随屏幕刷新率流动。
            invalidateSelf();
            long now = SystemClock.uptimeMillis();
            if (lastFrameTime < 0L) lastFrameTime = now;
            phaseOffset += (now - lastFrameTime) / 1000f * phaseSpeed;
            phaseOffset %= waveLength;
            lastFrameTime = now;
        }

        float progress = Math.max(0f, Math.min(1f, getLevel() / 10000f));
        float progressPx = totalWidth * progress;
        float waveStart = -phaseOffset - waveLength / 2f;
        float fadeLength = transitionPeriods * waveLength;
        float fadeStart = progressPx - fadeLength;

        path.rewind();
        path.moveTo(waveStart, 0f);
        float currentX = waveStart;
        float waveSign = 1f;
        float currentAmp = amplitude(waveStart, waveSign, progressPx, fadeStart, fadeLength);
        float dist = waveLength / 2f;
        while (currentX < progressPx - 0.001f) {
            waveSign = -waveSign;
            // 最后一段精确结束在 progressPx；此时 envelope 为 0，端点 y=0。
            float nextX = Math.min(currentX + dist, progressPx);
            float midX = (currentX + nextX) / 2f;
            float nextAmp = amplitude(nextX, waveSign, progressPx, fadeStart, fadeLength);
            path.cubicTo(midX, currentAmp, midX, nextAmp, nextX, nextAmp);
            currentAmp = nextAmp;
            currentX = nextX;
        }

        float clipTop = lineAmplitude + strokeWidth;
        canvas.save();
        canvas.translate(b.left, b.centerY());
        if (progressPx > 0f) {
            canvas.save();
            canvas.clipRect(0f, -clipTop, progressPx, clipTop);
            canvas.drawPath(path, wavePaint);
            canvas.restore();
        }
        if (progressPx < totalWidth) {
            // 未播放部分为同色系的低透明度直线，起点与波浪末端同为 y=0，无断点。
            canvas.drawLine(progressPx, 0f, totalWidth, 0f, linePaint);
        }
        // 当前播放进度位置的小圆点：盖住波浪末端与未播放直线的接点。
        canvas.drawCircle(progressPx, 0f, strokeWidth * 1.65f, dotPaint);
        // 已播放起点圆头（progress=0 时是暗轨起点的小圆点）。与波浪起点使用同一高度。
        float startAmp = (float) Math.cos(Math.abs(waveStart) / waveLength * TWO_PI);
        if (progressPx > 0f) {
            canvas.drawPoint(0f, startAmp * lineAmplitude * heightFraction, wavePaint);
        } else {
            canvas.drawPoint(0f, 0f, linePaint);
        }
        canvas.restore();
    }

    /** 到进度点之前渐弱到 0 的包络；不会把波形延伸到已播放进度右侧。 */
    private float amplitude(float x, float sign, float progressPx, float fadeStart, float fadeLength) {
        float coeff = 1f;
        if (x > fadeStart && fadeLength > 0f) {
            coeff = (progressPx - x) / fadeLength;
            if (coeff < 0f) coeff = 0f;
            else if (coeff > 1f) coeff = 1f;
        }
        return sign * heightFraction * lineAmplitude * coeff;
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
        wavePaint.setAlpha(alpha);
        dotPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        wavePaint.setColorFilter(colorFilter);
        linePaint.setColorFilter(colorFilter);
        dotPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }
}

package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.view.View;
import android.widget.ScrollView;

/**
 * Miuix 风格顶部渐变模糊层。
 * 把滚动内容在标题栏区域内的部分先缩小绘制成快照，做多次盒式模糊（近似高斯），再按垂直
 * alpha 渐变叠回标题栏：顶部完全模糊、向下逐渐恢复清晰；最后叠一层自下而上消失的主题色渐变。
 * 用缩小快照 + 软件盒式模糊，兼容 minSdk 29（不需要 Android 12 的 RenderEffect / 系统模糊）。
 */
final class GradientBlurView extends View {
    private View source;
    private ScrollView scroller;
    private Bitmap frame;
    private boolean updateScheduled;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Runnable updateTask = new Runnable() {
        @Override
        public void run() {
            updateScheduled = false;
            rebuild();
        }
    };

    GradientBlurView(Context context) {
        super(context);
        setWillNotDraw(false);
        bitmapPaint.setFilterBitmap(true);
        bitmapPaint.setDither(true);
    }

    void attachSource(View source, ScrollView scroller) {
        this.source = source;
        this.scroller = scroller;
        requestUpdate();
    }

    /** 合并同一帧内的多次请求，在下一帧绘制前重新生成模糊快照。 */
    void requestUpdate() {
        if (updateScheduled) return;
        updateScheduled = true;
        postOnAnimation(updateTask);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        requestUpdate();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(updateTask);
        updateScheduled = false;
        if (frame != null) {
            frame.recycle();
            frame = null;
        }
    }

    private void rebuild() {
        View src = source;
        ScrollView sc = scroller;
        int w = getWidth(), h = getHeight();
        if (src == null || sc == null || w <= 2 || h <= 2) return;
        // 快照宽度固定为 360px：既保留足够轮廓，又让模糊计算量很小；放大回原尺寸后即为柔和渐变模糊。
        int bw = 360;
        int bh = Math.max(12, Math.round(h * (bw / (float) w)));
        Bitmap small;
        try {
            small = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        } catch (Throwable t) {
            return;
        }
        Canvas c = new Canvas(small);
        c.drawColor(UiKit.BG);
        c.scale(bw / (float) w, bh / (float) h);
        // source 位于 ScrollView 内容中：换算到标题栏坐标（含滚动与越界 translationY）。
        float ty = src.getTop() + src.getTranslationY() - sc.getScrollY();
        c.translate(src.getLeft(), ty);
        try {
            src.draw(c);
        } catch (Throwable ignored) {
        }
        int[] pixels = new int[bw * bh];
        small.getPixels(pixels, 0, bw, 0, 0, bw, bh);
        // 三次横向 + 三次纵向盒式模糊近似高斯模糊，半径 5（在 360px 快照上已经很强）。
        final int radius = 5;
        int[] tmp = new int[bw * bh];
        for (int pass = 0; pass < 3; pass++) {
            boxBlurHorizontal(pixels, tmp, bw, bh, radius);
            boxBlurVertical(tmp, pixels, bw, bh, radius);
        }
        for (int i = 0; i < pixels.length; i++) pixels[i] |= 0xFF000000;
        small.setPixels(pixels, 0, bw, 0, 0, bw, bh);
        Bitmap old = frame;
        frame = small;
        if (old != null && old != small) old.recycle();
        invalidate();
    }

    private static void boxBlurHorizontal(int[] src, int[] dst, int w, int h, int r) {
        int div = 2 * r + 1;
        for (int y = 0; y < h; y++) {
            int base = y * w;
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int p = src[base + clamp(i, 0, w - 1)];
                sr += (p >> 16) & 0xFF; sg += (p >> 8) & 0xFF; sb += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                dst[base + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int add = src[base + clamp(x + r + 1, 0, w - 1)];
                int rem = src[base + clamp(x - r, 0, w - 1)];
                sr += ((add >> 16) & 0xFF) - ((rem >> 16) & 0xFF);
                sg += ((add >> 8) & 0xFF) - ((rem >> 8) & 0xFF);
                sb += (add & 0xFF) - (rem & 0xFF);
            }
        }
    }

    private static void boxBlurVertical(int[] src, int[] dst, int w, int h, int r) {
        int div = 2 * r + 1;
        for (int x = 0; x < w; x++) {
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int p = src[clamp(i, 0, h - 1) * w + x];
                sr += (p >> 16) & 0xFF; sg += (p >> 8) & 0xFF; sb += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int add = src[clamp(y + r + 1, 0, h - 1) * w + x];
                int rem = src[clamp(y - r, 0, h - 1) * w + x];
                sr += ((add >> 16) & 0xFF) - ((rem >> 16) & 0xFF);
                sg += ((add >> 8) & 0xFF) - ((rem >> 8) & 0xFF);
                sb += (add & 0xFF) - (rem & 0xFF);
            }
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        Bitmap f = frame;
        if (f != null && !f.isRecycled()) {
            // 先把模糊图绘制在离屏层，再用 DST_IN 的垂直 alpha 渐变做遮罩：顶部 100% 模糊，向下渐变到 0。
            int save = canvas.saveLayer(0, 0, w, h, null);
            bitmapPaint.setShader(null);
            canvas.drawBitmap(f, null, new android.graphics.Rect(0, 0, w, h), bitmapPaint);
            maskPaint.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{ 0xFFFFFFFF, 0xFFFFFFFF, 0x00FFFFFF },
                    new float[]{ 0f, 0.52f, 1f }, Shader.TileMode.CLAMP));
            maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            canvas.drawRect(0, 0, w, h, maskPaint);
            canvas.restoreToCount(save);
        }
        // 主题色渐变 scrim：保证标题文字的可读性，同时越往下越透明。
        scrimPaint.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{ UiKit.alpha(UiKit.BG, 0.70f), UiKit.alpha(UiKit.BG, 0.46f),
                        UiKit.alpha(UiKit.BG, 0f) },
                new float[]{ 0f, 0.50f, 1f }, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, scrimPaint);
    }
}

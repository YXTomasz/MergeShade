package com.yxtomasz.mergeshade;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** HyperOS 风格开关：胶囊轨道 + 白色圆点，带短滑动动画。 */
final class HyperSwitch extends View {
    interface OnCheckedChangeListener {
        void onCheckedChanged(boolean checked);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF track = new RectF();
    private boolean checked;
    private float fraction;
    private OnCheckedChangeListener listener;
    private ValueAnimator animator;

    HyperSwitch(Context context) {
        super(context);
        trackPaint.setColor(UiKit.SWITCH_OFF);
        thumbPaint.setColor(0xFFFFFFFF);
        setClickable(true);
        setFocusable(true);
    }

    void setOnCheckedChangeListener(OnCheckedChangeListener l) {
        listener = l;
    }

    boolean isChecked() {
        return checked;
    }

    void setChecked(boolean value) {
        setChecked(value, false);
    }

    private void setChecked(boolean value, boolean animate) {
        if (checked == value) return;
        checked = value;
        if (animator != null) animator.cancel();
        float target = value ? 1f : 0f;
        if (!animate || !isLaidOut()) {
            fraction = target;
            invalidate();
            return;
        }
        animator = ValueAnimator.ofFloat(fraction, target);
        animator.setDuration(160);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> {
            fraction = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize(UiKit.dp(getContext(), 52), widthMeasureSpec),
                resolveSize(UiKit.dp(getContext(), 32), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float th = Math.min(h, UiKit.dp(getContext(), 30));
        float top = (h - th) / 2f;
        track.set(0, top, w, top + th);
        float r = th / 2f;
        trackPaint.setColor(blend(UiKit.SWITCH_OFF, UiKit.ACCENT, fraction));
        canvas.drawRoundRect(track, r, r, trackPaint);
        float thumbR = UiKit.dp(getContext(), 11.5f);
        float minX = r, maxX = w - r;
        float cx = minX + (maxX - minX) * fraction;
        thumbPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(cx, h / 2f, thumbR, thumbPaint);
    }

    private static int blend(int a, int b, float f) {
        f = Math.max(0f, Math.min(1f, f));
        int aa = android.graphics.Color.alpha(a), ar = android.graphics.Color.red(a),
                ag = android.graphics.Color.green(a), ab = android.graphics.Color.blue(a);
        int ba = android.graphics.Color.alpha(b), br = android.graphics.Color.red(b),
                bg = android.graphics.Color.green(b), bb = android.graphics.Color.blue(b);
        return android.graphics.Color.argb(Math.round(aa + (ba - aa) * f),
                Math.round(ar + (br - ar) * f), Math.round(ag + (bg - ag) * f),
                Math.round(ab + (bb - ab) * f));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            if (!isPressed()) return true;
            setChecked(!checked, true);
            if (listener != null) listener.onCheckedChanged(checked);
            performClick();
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }
}

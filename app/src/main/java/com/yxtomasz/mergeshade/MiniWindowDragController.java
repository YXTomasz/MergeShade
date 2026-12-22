package com.yxtomasz.mergeshade;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;

/**
 * 长按管理态「短横线 → 下拉变 MIUI 小窗」的手势状态机。
 *
 * 逻辑主要移植自 MIUI SystemUI 的
 * com.android.systemui.statusbar.notification.policy.AppMiniWindowRowTouchHelper：
 *  - 阈值：mini_window_trigger_threshold = 15dp、mini_window_max_trigger_threshold = 60dp（横屏 50dp）
 *  - alpha = 1 - clamp(f / maxTrigger, 0, 1)
 *  - afterFriction(f, 屏幕长边) * 0.5 的橡皮筋位移
 *  - 松手时 VelocityTracker 的 yVelocity > 1000px/s 或已位移超过 trigger 阈值 → 触发
 * 原生把这些参数交给 ExpandableNotificationRowInjector.applyMiniWindowExpandParams 去改
 * 整棵 row 的 top/bottom/alpha；我们只有自绘卡片，所以近似成 translationY / alpha。
 */
final class MiniWindowDragController {
    private static final String TAG = MergeShadeModule.TAG;

    interface Callback {
        void onTrackingStart();

        void onTrackingUpdate(float alpha);

        void onTrackingEnd();

        void onTriggered();
    }

    private final View mRow;
    private final View mMiniBar;
    private final LinearLayout mPills;
    private final Callback mCallback;

    private final int mTouchSlop;
    private final float mTriggerThreshold;
    private final float mMaxTriggerThreshold;
    private final int mFrictionRange;
    private final VelocityTracker mVelocityTracker = VelocityTracker.obtain();

    private boolean mTouching;
    private boolean mTracking;
    private boolean mAbandon;
    private boolean mFinished;
    private int mTrackingPointer;
    private float mInitialTouchX;
    private float mInitialTouchY;
    private float mBaseTranslationY;
    private float mBarBaseTranslationY;
    private ValueAnimator mResetAnim;

    MiniWindowDragController(Context context, View row, View miniBar, LinearLayout pills, Callback callback) {
        mRow = row;
        mMiniBar = miniBar;
        mPills = pills;
        mCallback = callback;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        float density = context.getResources().getDisplayMetrics().density;
        mTriggerThreshold = 15f * density;
        boolean landscape = context.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        mMaxTriggerThreshold = (landscape ? 50f : 60f) * density;
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int minSide = Math.min(dm.widthPixels, dm.heightPixels);
        int maxSide = Math.max(dm.widthPixels, dm.heightPixels);
        // 原生：方向不是横屏时把 min 当 max 用（即竖屏取屏幕长边）
        mFrictionRange = landscape ? minSide : maxSide;
    }

    /** 自 AppMiniWindowRowTouchHelper.afterFriction 原样抄来。 */
    static float afterFriction(float f, float f2) {
        float abs = Math.abs(f) / Math.abs(f2);
        if (abs > f2) abs = f2;
        float f3 = abs * abs;
        return ((((f3 * abs) / 3.0f) - f3) + abs) * f2;
    }

    /** 手是否落在可起拖的区域：被长按的卡片本身，或底部短横线附近。 */
    private boolean inDragZone(float x, float y) {
        float l = mRow.getLeft() + mRow.getTranslationX();
        float t = mRow.getTop() + mRow.getTranslationY();
        float r = l + mRow.getWidth() * mRow.getScaleX();
        float b = t + mRow.getHeight() * mRow.getScaleY();
        if (x >= l && x <= r && y >= t && y <= b) return true;
        if (mMiniBar != null) {
            float pad = 24f * mRow.getResources().getDisplayMetrics().density;
            float bl = mMiniBar.getLeft() - pad;
            float bt = mMiniBar.getTop() - pad;
            float br = mMiniBar.getLeft() + mMiniBar.getWidth() + pad;
            float bb = mMiniBar.getTop() + mMiniBar.getHeight() + pad;
            return x >= bl && x <= br && y >= bt && y <= bb;
        }
        return false;
    }

    private void startTracking() {
        mTracking = true;
        mRow.animate().cancel();
        if (mMiniBar != null) {
            mMiniBar.animate().cancel();
            mBarBaseTranslationY = mMiniBar.getTranslationY();
        }
        mRow.setScaleX(1f);
        mRow.setScaleY(1f);
        mBaseTranslationY = mRow.getTranslationY();
        Log.i(TAG, "miniWindow drag start: baseTransY=" + mBaseTranslationY
                + " touchSlop=" + mTouchSlop + " trigger=" + mTriggerThreshold
                + " maxTrigger=" + mMaxTriggerThreshold);
        if (mCallback != null) mCallback.onTrackingStart();
        onMiniWindowTracking(0f);
    }

    /**
     * 原 AppMiniWindowRowTouchHelper.onMiniWindowTracking（f 为自按下点起的向下位移）。
     * 原生会算 top/bottom/alpha 交给 applyMiniWindowExpandParams；这里落成：
     * translationY = base + f + afterFriction*0.5，alpha = 1 - f/maxTrigger。
     */
    private void onMiniWindowTracking(float f) {
        if (mFinished) return;
        if (f < 0f) return;
        float alpha = 1f - clamp(f / mMaxTriggerThreshold, 0f, 1f);
        float af = f == 0f ? 0f : afterFriction(f, mFrictionRange) * 0.5f;
        mRow.setTranslationY(mBaseTranslationY + f + af);
        if (mMiniBar != null) mMiniBar.setTranslationY(mBarBaseTranslationY + f + af);
        mRow.setAlpha(alpha);
        if (mPills != null) mPills.setAlpha(alpha);
        if (mMiniBar != null) mMiniBar.setAlpha(alpha);
        if (mCallback != null) mCallback.onTrackingUpdate(alpha);
        if (f > mMaxTriggerThreshold) trigger();
    }

    /** 原 onMiniWindowTrackingEnd：松手速度 >1000px/s 或位移超过 trigger 阈值 -> 触发。 */
    private void onMiniWindowTrackingEnd(MotionEvent ev) {
        mVelocityTracker.addMovement(ev);
        mVelocityTracker.computeCurrentVelocity(1000);
        float vy = mVelocityTracker.getYVelocity(0);
        float progress = mRow.getTranslationY() - mBaseTranslationY;
        Log.i(TAG, "miniWindow drag end: vy=" + vy + " progress=" + progress
                + " trigger=" + mTriggerThreshold);
        if (vy > 1000f || progress > mTriggerThreshold) {
            trigger();
        } else {
            startResetAnimation();
        }
    }

    private void trigger() {
        if (mFinished) return;
        mFinished = true;
        mTracking = false;
        mTouching = false;
        Log.i(TAG, "miniWindow trigger");
        if (mCallback != null) mCallback.onTriggered();
    }

    private void startResetAnimation() {
        final float fromTY = mRow.getTranslationY();
        final float fromBarTY = mMiniBar == null ? 0f : mMiniBar.getTranslationY();
        final float fromAlpha = mRow.getAlpha();
        if (mResetAnim != null) mResetAnim.cancel();
        final ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(240);
        va.setInterpolator(new DecelerateInterpolator(1.4f));
        va.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            mRow.setTranslationY(fromTY + (mBaseTranslationY - fromTY) * f);
            if (mMiniBar != null) {
                mMiniBar.setTranslationY(fromBarTY + (mBarBaseTranslationY - fromBarTY) * f);
            }
            float alpha = fromAlpha + (1f - fromAlpha) * f;
            mRow.setAlpha(alpha);
            if (mPills != null) mPills.setAlpha(alpha);
            if (mMiniBar != null) mMiniBar.setAlpha(alpha);
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (mResetAnim == va) mResetAnim = null;
                finishReset();
            }
        });
        mResetAnim = va;
        va.start();
    }

    private void finishReset() {
        mRow.setTranslationY(mBaseTranslationY);
        if (mMiniBar != null) mMiniBar.setTranslationY(mBarBaseTranslationY);
        mRow.setAlpha(1f);
        if (mPills != null) mPills.setAlpha(1f);
        if (mMiniBar != null) mMiniBar.setAlpha(1f);
        mTracking = false;
        mTouching = false;
        mAbandon = false;
        mFinished = false;
        mVelocityTracker.clear();
        if (mCallback != null) mCallback.onTrackingEnd();
    }

    /** 退出管理态/重建时立即收掉手势（不再触发，也不留动画）。 */
    void cancel() {
        if (mResetAnim != null) {
            mResetAnim.cancel();
            mResetAnim = null;
        }
        if (mTracking || mTouching) {
            mRow.setTranslationY(mBaseTranslationY);
            if (mMiniBar != null) mMiniBar.setTranslationY(mBarBaseTranslationY);
            mRow.setAlpha(1f);
            if (mPills != null) mPills.setAlpha(1f);
            if (mMiniBar != null) mMiniBar.setAlpha(1f);
        }
        mTouching = false;
        mTracking = false;
        mAbandon = false;
        mFinished = false;
        mVelocityTracker.clear();
    }

    void destroy() {
        cancel();
        try {
            mVelocityTracker.recycle();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 由 ManageLayer.onTouchEvent 委托。未开始拖时返回 false，让外层照常处理点击
     * （点击空白/卡片仍是退出管理态）；一旦进入 tracking 就返回 true 独占后续事件。
     */
    boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                mTrackingPointer = ev.getPointerId(0);
                mInitialTouchX = ev.getX();
                mInitialTouchY = ev.getY();
                mTouching = inDragZone(mInitialTouchX, mInitialTouchY);
                mTracking = false;
                mAbandon = false;
                mFinished = false;
                mVelocityTracker.clear();
                mVelocityTracker.addMovement(ev);
                return false;
            }
            case MotionEvent.ACTION_MOVE: {
                mVelocityTracker.addMovement(ev);
                if (!mTouching || mAbandon) return false;
                int idx = ev.findPointerIndex(mTrackingPointer);
                if (idx < 0) idx = 0;
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                float f = y - mInitialTouchY;
                if (!mTracking) {
                    if (f < -mTouchSlop) {
                        mAbandon = true;
                        return false;
                    }
                    if (f > mTouchSlop && Math.abs(f) > Math.abs(x - mInitialTouchX)) {
                        startTracking();
                    }
                    if (!mTracking) return false;
                }
                onMiniWindowTracking(f);
                return true;
            }
            case MotionEvent.ACTION_UP: {
                mVelocityTracker.addMovement(ev);
                if (!mTracking) {
                    mTouching = false;
                    return false;
                }
                onMiniWindowTrackingEnd(ev);
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                if (mTracking) {
                    startResetAnimation();
                    return true;
                }
                mTouching = false;
                return false;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                if (!mTracking) return false;
                int pid = ev.getPointerId(ev.getActionIndex());
                if (mTrackingPointer == pid) {
                    int newIndex = ev.getActionIndex() == 0 ? 1 : 0;
                    if (newIndex < ev.getPointerCount()) {
                        mTrackingPointer = ev.getPointerId(newIndex);
                        mInitialTouchX = ev.getX(newIndex);
                        mInitialTouchY = ev.getY(newIndex);
                    }
                }
                return true;
            }
            default:
                return mTracking;
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}

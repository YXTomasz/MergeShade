package com.yxtomasz.mergeshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;

/**
 * AppMiniWindowRowTouchHelper 阶段 2 移植：
 *  - 模态 row 内按下后向下拖动：按原生的 afterFriction / alpha / top / bottom 公式拉伸；
 *  - 松手：按原生 miniWindowEase(-2,0.82,0.4) 与 SineOut 150ms alpha 回弹；
 *  - 距离/速度启动条件只上报，由阶段 3 接原生小窗，不在本阶段执行启动。
 *
 * 本工程没有原生 ViewState/AmbientState，所以 pick 高度用 row.getActualHeight()，
 * 位置用 row.getLocationOnScreen()，并在外层 frameLayer 坐标系中把 top 位移映射到 row.translationY。
 */
final class MiniWindowRowTouchHelperPort {
    static final int REASON_DISTANCE = 1;
    static final int REASON_SPEED = 2;

    private final ModalWindowViewPort mHost;
    private final Context mContext;
    private final int mTouchSlop;
    private final VelocityTracker mVelocityTracker = VelocityTracker.obtain();

    private float mInitialTouchX;
    private float mInitialTouchY;
    private int mTrackingPointer;
    private boolean mTouchingMiniWindowRow;
    private boolean mTrackingMiniWindowRow;
    private boolean mAbandonMiniWindowTracks;
    private boolean mLaunchRequested;

    private ModalNotificationRow mPickedRow;
    private int mPickedWidth;
    private int mPickedHeight;
    private int mPickedLeft;
    private int mPickedRight;
    private int mPickedTop;
    private float mBaseTranslationY;
    private int mStartTop;

    private float mMaxTriggerThreshold;
    private float mTriggerThreshold;

    private final Params mParams = new Params();
    private ValueAnimator mResetGeometryAnim;
    private ValueAnimator mResetAlphaAnim;
    private boolean mResetActive;
    private boolean mResetGeoDone;
    private boolean mResetAlphaDone;

    private static final class Params {
        float alpha = 1f;
        float backgroundAlpha = 1f;
        float left;
        float right;
        float top;
        float bottom;
        int startHeight;
    }

    /** 阶段 4 进入形变前冻结的当前视觉矩形/alpha；屏幕绝对坐标。 */
    static final class LaunchSnapshot {
        float left;
        float top;
        float right;
        float bottom;
        float alpha;
        float backgroundAlpha;
        int startHeight;

        int width() { return Math.max(1, Math.round(right - left)); }
        int height() { return Math.max(1, Math.round(bottom - top)); }
    }

    LaunchSnapshot snapshotForLaunch() {
        LaunchSnapshot s = new LaunchSnapshot();
        s.left = mParams.left;
        s.top = mParams.top;
        s.right = mParams.right;
        s.bottom = mParams.bottom;
        s.alpha = mParams.alpha;
        s.backgroundAlpha = mParams.backgroundAlpha;
        s.startHeight = mParams.startHeight;
        return s;
    }

    MiniWindowRowTouchHelperPort(ModalWindowViewPort host, Context context) {
        mHost = host;
        mContext = context;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        mMaxTriggerThreshold = dimension("mini_window_max_trigger_threshold", 60f);
        mTriggerThreshold = dimension("mini_window_trigger_threshold", 15f);
    }

    boolean isTracking() {
        return mTrackingMiniWindowRow;
    }

    /** 原生 mTouchingMiniWindowRow：已成功把某个通知行认作下拉候选（还没越过 touchSlop）。 */
    boolean isTouchingMiniWindowRow() {
        return mTouchingMiniWindowRow;
    }

    /** 原生 onInterceptTouchEvent 的有效分支；返回 true 时宿主应取消子树并转入 onTouchEvent。 */
    boolean onInterceptTouchEvent(MotionEvent ev) {
        if (ev == null) return false;
        int action = ev.getActionMasked();
        int pointerIndex = ev.findPointerIndex(mTrackingPointer);
        if (pointerIndex < 0) {
            mTrackingPointer = ev.getPointerId(0);
            pointerIndex = 0;
        }
        float x = ev.getRawX(pointerIndex);
        float y = ev.getRawY(pointerIndex);

        if (action == MotionEvent.ACTION_DOWN) {
            if (mResetActive) finishResetImmediately();
            mInitialTouchX = x;
            mInitialTouchY = y;
            mTrackingPointer = ev.getPointerId(0);
            mAbandonMiniWindowTracks = false;
            mLaunchRequested = false;
            ModalNotificationRow row = rowAtRaw(x, y);
            if (row == null || !mHost.canStartMiniWindowDrag()) {
                mTouchingMiniWindowRow = false;
                return false;
            }
            mTouchingMiniWindowRow = true;
            onMiniWindowChildPicked(row);
            return false;
        }

        if (action == MotionEvent.ACTION_MOVE) {
            if (!mTouchingMiniWindowRow || mAbandonMiniWindowTracks) return false;
            float dy = y - mInitialTouchY;
            if (dy < -mTouchSlop) mAbandonMiniWindowTracks = true;
            if (!mTrackingMiniWindowRow && dy > mTouchSlop
                    && Math.abs(dy) > Math.abs(x - mInitialTouchX)) {
                ModalNotificationRow row = mHost.getModalRowForMiniWindow();
                if (row != null) onMiniWindowChildPicked(row);
                mInitialTouchX = x;
                mInitialTouchY = y;
                if (mPickedRow != null) {
                    mMaxTriggerThreshold = dimension(
                            "mini_window_max_trigger_threshold", 60f);
                    mTriggerThreshold = dimension("mini_window_trigger_threshold", 15f);
                    mPickedRow.setExpandAnimationRunning(true);
                    mTrackingMiniWindowRow = true;
                    mParams.startHeight = mPickedHeight;
                    mParams.left = mPickedLeft;
                    mParams.top = mPickedTop;
                    mParams.right = mPickedRight;
                    mParams.backgroundAlpha = 1f;
                    mBaseTranslationY = mPickedRow.getTranslationY();
                    android.util.Log.i(MergeShadeModule.TAG, "miniWindow track start h="
                            + mPickedHeight + " top=" + mPickedTop + " max="
                            + mMaxTriggerThreshold + " trigger=" + mTriggerThreshold);
                    onMiniWindowTracking(0f);
                }
            }
            return mTrackingMiniWindowRow;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            onMiniWindowTrackingEnd();
            return false;
        }
        if (action == MotionEvent.ACTION_POINTER_UP) {
            handlePointerUp(ev);
        }
        return mTrackingMiniWindowRow;
    }

    /** 原生 onTouchEvent：开始 tracking 后的 MOVE/UP/CANCEL 都走这里。 */
    boolean onTouchEvent(MotionEvent ev) {
        if (ev == null) return false;
        mVelocityTracker.addMovement(ev);
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE) {
            if (!mTrackingMiniWindowRow) return false;
            int idx = ev.findPointerIndex(mTrackingPointer);
            if (idx < 0) {
                mTrackingPointer = ev.getPointerId(0);
                idx = 0;
            }
            float y = ev.getRawY(idx);
            onMiniWindowTracking(y - mInitialTouchY);
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean wasTracking = mTrackingMiniWindowRow;
            onMiniWindowTrackingEnd();
            return wasTracking;
        }
        if (action == MotionEvent.ACTION_POINTER_UP) {
            handlePointerUp(ev);
        }
        return mTrackingMiniWindowRow;
    }

    private void handlePointerUp(MotionEvent ev) {
        int idx = ev.getActionIndex();
        int pointerId = ev.getPointerId(idx);
        if (mTrackingPointer != pointerId) return;
        int count = ev.getPointerCount();
        int newIndex = ev.getPointerId(0) == pointerId ? 1 : 0;
        if (newIndex >= count) return;
        mTrackingPointer = ev.getPointerId(newIndex);
        mInitialTouchX = ev.getRawX(newIndex);
        mInitialTouchY = ev.getRawY(newIndex);
    }

    private ModalNotificationRow rowAtRaw(float rawX, float rawY) {
        ModalNotificationRow row = mHost.getModalRowForMiniWindow();
        if (row == null || !row.isAttachedToWindow()) return null;
        int[] loc = new int[2];
        row.getLocationOnScreen(loc);
        if (rawX <= loc[0] || rawX >= loc[0] + row.getWidth()) return null;
        if (rawY <= loc[1] || rawY >= loc[1] + row.getHeight()) return null;
        return row;
    }

    /** 原生 onMiniWindowChildPicked 的有效字段。 */
    private void onMiniWindowChildPicked(ModalNotificationRow row) {
        mPickedRow = row;
        mPickedWidth = row.getWidth();
        int h = row.getActualHeight();
        if (h <= 0) h = Math.max(row.getHeight(), row.getMeasuredHeight());
        mPickedHeight = Math.max(h, 0);
        int[] loc = new int[2];
        row.getLocationOnScreen(loc);
        mPickedLeft = loc[0];
        mPickedRight = loc[0] + mPickedWidth;
        mPickedTop = loc[1];
    }

    /** 原生 afterFriction(float, float)。 */
    static float afterFriction(float f, float f2) {
        float abs = Math.abs(f) / Math.abs(f2);
        if (abs > f2) abs = f2;
        float f3 = abs * abs;
        return ((((f3 * abs) / 3.0f) - f3) + abs) * f2;
    }

    /** 原生 onMiniWindowTracking(float) 的 alpha/top/bottom 状态机。 */
    private void onMiniWindowTracking(float f) {
        if (mResetActive || mPickedRow == null) return;
        if (f >= 0f) {
            float coerceIn = 1f - clamp(f / mMaxTriggerThreshold, 0f, 1f);
            DisplayMetrics dm = mContext.getResources().getDisplayMetrics();
            float shortEdge = Math.min(dm.widthPixels, dm.heightPixels);
            float longEdge = Math.max(dm.widthPixels, dm.heightPixels);
            Configuration cfg = mContext.getResources().getConfiguration();
            float span = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
                    ? shortEdge : longEdge;
            float after = f == 0f ? 0f : afterFriction(f, span) * 0.5f;
            float after2 = after;
            int i2 = (int) after;
            int bottom = (int) (mParams.top + mPickedHeight
                    + (f < 0f ? 0f : f) + i2);
            int top;
            if (f == 0f) {
                mStartTop = (int) mParams.top;
                top = (int) mParams.top + i2;
            } else {
                top = mStartTop + i2;
                bottom = mPickedHeight + top
                        + (int) (after2 >= 0f ? after2 : 0f) + i2;
            }
            mParams.alpha = coerceIn;
            mParams.top = top;
            mParams.bottom = bottom;
            applyCurrentParams();
            if (f > mMaxTriggerThreshold && !mLaunchRequested) {
                mLaunchRequested = true;
                // 宿主成功接管后会让本 helper detach，且已从当前拉伸状态开始 DOWNPULL 退场；
                // 不能继续走下面 menu alpha 更新或稍后的回弹。
                if (mHost.onMiniWindowLaunchRequested(REASON_DISTANCE, 0f)) return;
            }
        }
        mHost.onMiniWindowTrackingUpdate(mParams.alpha);
    }

    private void applyCurrentParams() {
        if (mPickedRow == null) return;
        int newHeight = Math.max(0, Math.round(mParams.bottom - mParams.top));
        mPickedRow.setTranslationY(mBaseTranslationY + (mParams.top - mStartTop));
        mPickedRow.applyMiniWindowExpandParams(newHeight, mPickedHeight,
                mParams.alpha, mParams.backgroundAlpha);
    }

    /** 原生 onMiniWindowTrackingEnd：距离/速度条件判定 + 未启动时回弹。 */
    private void onMiniWindowTrackingEnd() {
        if (mTrackingMiniWindowRow && !mLaunchRequested) {
            mVelocityTracker.computeCurrentVelocity(1000);
            float vy = mVelocityTracker.getYVelocity();
            float heightGain = (mParams.bottom - mParams.top) - mParams.startHeight;
            if (vy > 1000f && heightGain > mTriggerThreshold) {
                mLaunchRequested = true;
                // 成功时宿主会 detach（清掉 mTrackingMiniWindowRow），下面不再进入 spring 回弹。
                boolean accepted = mHost.onMiniWindowLaunchRequested(REASON_SPEED, vy);
                android.util.Log.i(MergeShadeModule.TAG, "miniWindow track end vy=" + vy
                        + " gain=" + heightGain + " speedLaunchAccepted=" + accepted);
                if (accepted) return;
            }
            android.util.Log.i(MergeShadeModule.TAG, "miniWindow track end vy=" + vy
                    + " gain=" + heightGain + " launchRequested=" + mLaunchRequested);
        }
        if (mTrackingMiniWindowRow) {
            startResetAnimation();
        }
        mTouchingMiniWindowRow = false;
        mTrackingMiniWindowRow = false;
        mAbandonMiniWindowTracks = false;
        mVelocityTracker.clear();
    }

    /**
     * 阶段 3：宿主已成功发起小窗启动，准备从当前拉伸状态开始 DOWNPULL 退场。
     * 只归还触摸状态，不把 row 复位（与 cancel() 的区别）；随后调用方驱动 exitModal。
     */
    void detachForLaunch() {
        cancelResetAnimators();
        mPickedRow = null;
        mTouchingMiniWindowRow = false;
        mTrackingMiniWindowRow = false;
        mAbandonMiniWindowTracks = false;
        mLaunchRequested = false;
        mResetActive = false;
        mResetGeoDone = false;
        mResetAlphaDone = false;
        mVelocityTracker.clear();
    }

    /** 原生 onMiniWindowTrackingEnd 的 spring 回弹（未启动分支）。 */
    private void startResetAnimation() {
        if (mPickedRow == null) return;
        cancelResetAnimators();
        mResetActive = true;
        mResetGeoDone = false;
        mResetAlphaDone = false;
        final float fromTop = mParams.top;
        final float fromBottom = mParams.bottom;
        final float toTop = mStartTop;
        final float toBottom = mStartTop + mPickedHeight;
        final float fromAlpha = mParams.alpha;
        MiuixSpringEase.Spring geoEase = MiuixSpringEase.miniWindow(
                Math.abs(toTop - fromTop), MiuixSpringEase.MIN_VISIBLE_PIXELS,
                Math.abs(toBottom - fromBottom), MiuixSpringEase.MIN_VISIBLE_PIXELS);
        final ValueAnimator geo = ValueAnimator.ofFloat(0f, 1f);
        geo.setDuration(geoEase.durationMs());
        geo.setInterpolator(geoEase);
        geo.addUpdateListener(a -> {
            if (!mResetActive) return;
            float f = (float) a.getAnimatedValue();
            mParams.top = lerp(fromTop, toTop, f);
            mParams.bottom = lerp(fromBottom, toBottom, f);
            applyCurrentParams();
        });
        geo.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mResetGeometryAnim == animation) mResetGeometryAnim = null;
                mResetGeoDone = true;
                maybeFinishReset();
            }
        });
        mResetGeometryAnim = geo;
        geo.start();

        final ValueAnimator alphaAnim = ValueAnimator.ofFloat(0f, 1f);
        alphaAnim.setDuration(150L);
        // InterpolateEaseStyle(15) = SineEaseOutInterpolator。
        alphaAnim.setInterpolator(f -> (float) Math.sin(f * Math.PI / 2.0d));
        alphaAnim.addUpdateListener(a -> {
            if (!mResetActive) return;
            float f = (float) a.getAnimatedValue();
            mParams.alpha = fromAlpha + (1f - fromAlpha) * f;
            applyCurrentParams();
        });
        alphaAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mResetAlphaAnim == animation) mResetAlphaAnim = null;
                mResetAlphaDone = true;
                maybeFinishReset();
            }
        });
        mResetAlphaAnim = alphaAnim;
        alphaAnim.start();
    }

    private void maybeFinishReset() {
        if (!mResetActive || !mResetGeoDone || !mResetAlphaDone) return;
        finishResetImmediately();
    }

    private void finishResetImmediately() {
        if (mPickedRow == null) {
            mResetActive = false;
            return;
        }
        mParams.top = mStartTop;
        mParams.bottom = mStartTop + mPickedHeight;
        mParams.alpha = 1f;
        mParams.backgroundAlpha = 1f;
        applyCurrentParams();
        mPickedRow.resetMiniWindowExpandVisual();
        mPickedRow.setExpandAnimationRunning(false);
        mPickedRow = null;
        mResetActive = false;
        mResetGeoDone = false;
        mResetAlphaDone = false;
        mLaunchRequested = false;
        mHost.onMiniWindowResetFromTouch();
    }

    private void cancelResetAnimators() {
        if (mResetGeometryAnim != null) {
            ValueAnimator a = mResetGeometryAnim;
            mResetGeometryAnim = null;
            a.removeAllUpdateListeners();
            a.removeAllListeners();
            a.cancel();
        }
        if (mResetAlphaAnim != null) {
            ValueAnimator a = mResetAlphaAnim;
            mResetAlphaAnim = null;
            a.removeAllUpdateListeners();
            a.removeAllListeners();
            a.cancel();
        }
    }

    /** 宿主退出/销毁时调用：如果还有拉伸/回弹状态，先恢复 row，避免残留透明或高度。 */
    void cancel() {
        cancelResetAnimators();
        // 注意：长按进模态后残余手势的 DOWN 会 onMiniWindowChildPicked(row) 记下 mPickedRow
        // （mPickedHeight = 进入前的折叠高/位移）。但如果没有真正开始拖（mTrackingMiniWindowRow）
        // 也没有回弹（mResetActive），row 的高度/位移并没有被改过；此时若照样「恢复」
        // 会把进入模态的展开状态（actualHeight/translationY）整回折叠态。
        // 只有确实处于拉伸/回弹时才恢复。
        boolean active = mTrackingMiniWindowRow || mResetActive;
        if (mPickedRow != null && active) {
            mPickedRow.setTranslationY(mBaseTranslationY);
            mPickedRow.setActualHeight(mPickedHeight);
            mPickedRow.resetMiniWindowExpandVisual();
            mPickedRow.setExpandAnimationRunning(false);
        }
        mPickedRow = null;
        mTouchingMiniWindowRow = false;
        mTrackingMiniWindowRow = false;
        mAbandonMiniWindowTracks = false;
        mLaunchRequested = false;
        mResetActive = false;
        mResetGeoDone = false;
        mResetAlphaDone = false;
        mVelocityTracker.clear();
    }

    private float dimension(String name, float fallbackDp) {
        Resources res = mContext.getResources();
        int id = res.getIdentifier(name, "dimen", "com.android.systemui");
        if (id != 0) return res.getDimension(id);
        return fallbackDp * res.getDisplayMetrics().density;
    }

    private static float clamp(float v, float min, float max) {
        return v < min ? min : (v > max ? max : v);
    }

    private static float lerp(float from, float to, float f) {
        return from + (to - from) * f;
    }
}

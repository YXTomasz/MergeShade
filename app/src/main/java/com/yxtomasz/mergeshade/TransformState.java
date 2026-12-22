package com.yxtomasz.mergeshade;

import android.util.Log;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * 逐方法搬自 HyperOS 4 / Android 17 SystemUI
 * com.android.systemui.statusbar.notification.TransformState（recovered 版本）。
 *
 * 适配点：
 *  - ViewTransformationHelper      -> ViewTransformationHelperLite
 *  - CrossFadeHelper               -> CrossFadeHelperPort
 *  - ExpandableNotificationRow     -> ModalNotificationRow
 *  - ViewClippingUtil              -> ViewClippingUtilPort（setTagInternal -> setTag）
 *  - Interpolators.FAST_OUT_SLOW_IN / LINEAR_OUT_SLOW_IN -> 同参数 PathInterpolator
 *  - NotificationUtils.interpolate -> 本地 interpolate()
 *  - MessagingPropertyAnimator.getTop/getLayoutTop -> MessagingPropertyAnimatorPort
 *  - Pools.SimplePool              -> TransformStatePool（android.util.Pools 是 @hide）
 *  - R.id.transformation_*_tag / align_transform_end_tag：直接使用恢复出的 SystemUI
 *    资源 id 字面量（与 ImageTransformState 的 image_icon_tag 做法一致）。这些 tag 由
 *    SystemUI 的 wrapper 在设备上写入/读取，必须与原生数值一致，不能用本应用 R.id 替代。
 *
 * 未搬入（当前不用的 SystemUI 专属分支，已在 createFrom 中排除）：
 *  - MessagingLayoutTransformState / MessagingImageTransformState（Messaging*）
 *  - ImageTransformState 的 HybridNotificationView appear/disappear 分支（见该类 TODO）
 */
class TransformState {

    // ---- constants (inlined by the compiler; not present as fields in the dex) ----
    public static final int TRANSFORM_X = 0x1;
    public static final int TRANSFORM_Y = 0x10;
    public static final int TRANSFORM_ALL = TRANSFORM_X | TRANSFORM_Y; // 0x11 = 17
    private static final float UNDEFINED = -1.0f;

    // 恢复出的 SystemUI 资源 id（不能换成本应用 R.id：设备上由 SystemUI 以这些 key 读写 tag）。
    private static final int TRANSFORMATION_START_X = 0x7f0b0cb4;
    private static final int TRANSFORMATION_START_Y = 0x7f0b0cb5;
    private static final int TRANSFORMATION_START_SCLALE_X = 0x7f0b0cb2;
    private static final int TRANSFORMATION_START_SCLALE_Y = 0x7f0b0cb3;
    private static final int ALIGN_END_TAG = 0x7f0b00ca;

    /** Interpolators.FAST_OUT_SLOW_IN 的同参数实现。 */
    static final PathInterpolator FAST_OUT_SLOW_IN = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
    /** Interpolators.LINEAR_OUT_SLOW_IN 的同参数实现。 */
    static final PathInterpolator LINEAR_OUT_SLOW_IN = new PathInterpolator(0f, 0f, 0.2f, 1f);

    // ---- fields (smali 6-25) ----
    public static final TransformStatePool<TransformState> sInstancePool = new TransformStatePool<>(40);
    public static final ViewClippingUtilPort.ClippingParameters CLIPPING_PARAMETERS =
            new ViewClippingUtilPort.ClippingParameters() {
                @Override
                public boolean shouldFinish(View view) {
                    if (view instanceof ModalNotificationRow) {
                        return !((ModalNotificationRow) view).isChildInGroup();
                    }
                    return false;
                }

                @Override
                public void onClippingStateChanged(View view, boolean isClipping) {
                    if (view instanceof ModalNotificationRow) {
                        ModalNotificationRow row = (ModalNotificationRow) view;
                        if (isClipping) {
                            row.setClipToActualHeight(true);
                        } else if (row.isChildInGroup()) {
                            row.setClipToActualHeight(false);
                        }
                    }
                }
            };

    public boolean mAlignEnd;
    public Interpolator mDefaultInterpolator = FAST_OUT_SLOW_IN;        // smali 64-66
    public final int[] mOwnPosition = new int[2];                         // smali 54-58
    public boolean mSameAsAny;
    // MIUI: type is the concrete ViewTransformationHelper, not the AOSP TransformInfo interface
    public ViewTransformationHelperLite mTransformInfo;
    // MIUI: only mTransformationEndY exists. There is NO mTransformationEndX field in this dex.
    public float mTransformationEndY = -1.0f;                             // smali 60-62
    public View mTransformedView;

    // =====================================================================
    // static helpers
    // =====================================================================

    /** smali 71-271 */
    public static TransformState createFrom(View view, ViewTransformationHelperLite transformInfo) {
        if (view == null) {
            return null;
        }
        if (view instanceof TextView) {
            TextViewTransformState result = TextViewTransformState.sInstancePool.acquire();
            if (result == null) {
                result = new TextViewTransformState();
            }
            result.initFrom(view, transformInfo);
            return result;
        }
        if (view.getId() == 0x102020a) { // com.android.internal.R.id.actions_container
            ActionListTransformState result = ActionListTransformState.sInstancePool.acquire();
            if (result == null) {
                result = new ActionListTransformState();
            }
            result.initFrom(view, transformInfo);
            return result;
        }
        if (view.getId() == 0x1020483) { // com.android.internal.R.id.notification_messaging
            MessagingLayoutTransformState result = MessagingLayoutTransformState.obtain();
            result.initFrom(view, transformInfo);
            return result;
        }
        if ("com.android.internal.widget.MessagingImageMessage"
                .equals(view.getClass().getName())) {
            MessagingImageTransformState result = MessagingImageTransformState.obtain();
            result.initFrom(view, transformInfo);
            return result;
        }
        if (view instanceof ImageView) {
            ImageTransformState result = ImageTransformState.sInstancePool.acquire();
            if (result == null) {
                result = new ImageTransformState();
            }
            result.initFrom(view, transformInfo);
            return result;
        }
        if (view instanceof ProgressBar) {
            ProgressTransformState result = ProgressTransformState.sInstancePool.acquire();
            if (result == null) {
                result = new ProgressTransformState();
            }
            result.initFrom(view, transformInfo);
            return result;
        }
        TransformState result = sInstancePool.acquire();
        if (result == null) {
            result = new TransformState();
        }
        result.initFrom(view, transformInfo);
        return result;
    }

    /** 兼容旧调用（无 helper 上下文）。 */
    public static TransformState createFrom(View view) {
        return createFrom(view, null);
    }

    /** smali 273-281. MIUI: static, not the AOSP instance method. */
    public static void setClippingDeactivated(View view, boolean deactivated) {
        ViewClippingUtilPort.setClippingDeactivated(view, deactivated, CLIPPING_PARAMETERS);
    }

    /** View.isLayoutRtl() 的公开等价实现（@hide API 不可编译）。 */
    private static boolean isLayoutRtl(View view) {
        return view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
    }

    /** NotificationUtils.interpolate(start, end, amount)：-(start - end) * amount + start 的等价形式。 */
    static float interpolate(float start, float end, float amount) {
        return start + (end - start) * amount;
    }

    // =====================================================================
    // lifecycle / simple accessors
    // =====================================================================

    /** smali 611-633 */
    public void initFrom(View view, ViewTransformationHelperLite transformInfo) {
        mTransformedView = view;
        mTransformInfo = transformInfo;
        mAlignEnd = Boolean.TRUE.equals(view.getTag(ALIGN_END_TAG)); // 0x7f0b00ca
    }

    /** 兼容旧调用（无 helper 上下文）。 */
    public void initFrom(View view) {
        initFrom(view, null);
    }

    /** smali 724-730 */
    public boolean sameAs(TransformState otherState) {
        return mSameAsAny;
    }

    /** smali 847-855 */
    public boolean transformScale(TransformState otherState) {
        return sameAs(otherState);
    }

    /** smali 800-845 */
    public final boolean transformRightEdge(TransformState otherState) {
        boolean alignEnd = mAlignEnd && otherState.mAlignEnd;
        // View.isLayoutRtl() 是 @hide；公开等价实现 getLayoutDirection() == LAYOUT_DIRECTION_RTL。
        boolean isRtl = isLayoutRtl(mTransformedView) && isLayoutRtl(otherState.mTransformedView);
        return alignEnd ^ isRtl;
    }

    /** smali 411-421 */
    public int getContentWidth() {
        return mTransformedView.getWidth();
    }

    /** smali 399-409 */
    public int getContentHeight() {
        return mTransformedView.getHeight();
    }

    /** smali 557-582 */
    public final float getTransformationStartX() {
        Object tag = mTransformedView.getTag(TRANSFORMATION_START_X);
        if (tag == null) {
            return UNDEFINED;
        }
        return ((Float) tag).floatValue();
    }

    /** smali 584-609 */
    public final float getTransformationStartY() {
        Object tag = mTransformedView.getTag(TRANSFORMATION_START_Y);
        if (tag == null) {
            return UNDEFINED;
        }
        return ((Float) tag).floatValue();
    }

    // MIUI: 原 dex 没有独立的 scale tag getter/setter，这些读写内联在 transformViewFrom/To 中；
    // 这里抽成私有辅助仅为可读性，与内联序列 1:1 等价。
    private float readTransformationStartScaleX() {
        Object tag = mTransformedView.getTag(TRANSFORMATION_START_SCLALE_X);
        return (tag == null) ? UNDEFINED : ((Float) tag).floatValue();
    }

    private float readTransformationStartScaleY() {
        Object tag = mTransformedView.getTag(TRANSFORMATION_START_SCLALE_Y);
        return (tag == null) ? UNDEFINED : ((Float) tag).floatValue();
    }

    /** smali 469-555 */
    public final int[] getLocationOnScreen() {
        View view = mTransformedView;
        int[] ownPosition = mOwnPosition;
        view.getLocationOnScreen(ownPosition);
        ownPosition[0] = (int) (ownPosition[0]
                - (mTransformedView.getPivotX() * (1.0f - mTransformedView.getScaleX())));
        int y = (int) (ownPosition[1]
                - (mTransformedView.getPivotY() * (1.0f - mTransformedView.getScaleY())));
        ownPosition[1] = y;
        ownPosition[1] = y - (MessagingPropertyAnimatorPort.getTop(mTransformedView)
                - MessagingPropertyAnimatorPort.getLayoutTop(mTransformedView));
        return ownPosition;
    }

    /** smali 423-467 */
    public final int[] getLaidOutLocationOnScreen() {
        int[] location = getLocationOnScreen();
        location[0] = (int) (location[0] - mTransformedView.getTranslationX());
        location[1] = (int) (location[1] - mTransformedView.getTranslationY());
        return location;
    }

    /** smali 285-319 */
    public final void abortTransformation() {
        Float undefined = Float.valueOf(UNDEFINED);
        mTransformedView.setTag(TRANSFORMATION_START_X, undefined);
        mTransformedView.setTag(TRANSFORMATION_START_Y, undefined);
        mTransformedView.setTag(TRANSFORMATION_START_SCLALE_X, undefined);
        mTransformedView.setTag(TRANSFORMATION_START_SCLALE_Y, undefined);
    }

    /** smali 690-722 */
    public void resetTransformedView() {
        mTransformedView.setTranslationX(0.0f);
        mTransformedView.setTranslationY(0.0f);
        mTransformedView.setScaleX(1.0f);
        mTransformedView.setScaleY(1.0f);
        setClippingDeactivated(mTransformedView, false);
        abortTransformation();
    }

    /** smali 635-641 */
    public void prepareFadeIn() {
        resetTransformedView();
    }

    /** smali 354-397 */
    public final void ensureVisible() {
        if (mTransformedView.getVisibility() == View.INVISIBLE
                || mTransformedView.getAlpha() != 1.0f) {
            mTransformedView.setAlpha(1.0f);
            mTransformedView.setVisibility(View.VISIBLE);
        }
    }

    /**
     * smali 321-340。native 第二参是 TransformableView；本工程用 Object，
     * 只有 ImageTransformState 的 HybridNotificationView 分支会用到它（已排除）。
     */
    public void appear(float transformationAmount, Object otherView) {
        if (transformationAmount == 0.0f) {
            prepareFadeIn();
        }
        CrossFadeHelperPort.fadeIn(mTransformedView, transformationAmount, true /* remap */);
    }

    /** smali 342-352. MIUI: 3-arg fadeOut with remap=true. */
    public void disappear(float transformationAmount, Object otherView) {
        CrossFadeHelperPort.fadeOut(mTransformedView, transformationAmount, true /* remap */);
    }

    /** smali 732-798 */
    public void setVisible(boolean visible, boolean force) {
        if (!force && mTransformedView.getVisibility() == View.GONE) {
            return;
        }
        if (mTransformedView.getVisibility() != View.GONE) {
            mTransformedView.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
        }
        mTransformedView.animate().cancel();
        mTransformedView.setAlpha(visible ? 1.0f : 0.0f);
        resetTransformedView();
    }

    /** smali 664-688 */
    public void reset() {
        mTransformedView = null;
        mTransformInfo = null;
        mSameAsAny = false;
        mTransformationEndY = UNDEFINED;
        mAlignEnd = false;
        mDefaultInterpolator = FAST_OUT_SLOW_IN;
    }

    /** smali 643-662 */
    public void recycle() {
        reset();
        if (getClass() == TransformState.class) {
            sInstancePool.release(this);
        }
    }

    // =====================================================================
    // public entry points (float)
    // =====================================================================

    /** smali 857-894 */
    public void transformViewFrom(TransformState otherState, float transformationAmount) {
        mTransformedView.animate().cancel();
        if (sameAs(otherState)) {
            ensureVisible();
        } else {
            CrossFadeHelperPort.fadeIn(mTransformedView, transformationAmount, true);
        }
        transformViewFullyFrom(otherState, transformationAmount);
    }

    /** smali 2029-2087 */
    public boolean transformViewTo(TransformState otherState, float transformationAmount) {
        mTransformedView.animate().cancel();
        boolean sameAs = sameAs(otherState);
        View transformedView = mTransformedView;
        if (sameAs) {
            if (transformedView.getVisibility() != View.VISIBLE) {
                return false;
            }
            mTransformedView.setAlpha(0.0f);
            mTransformedView.setVisibility(View.INVISIBLE);
            return false;
        }
        CrossFadeHelperPort.fadeOut(transformedView, transformationAmount, true);
        transformViewFullyTo(otherState, transformationAmount);
        return true;
    }

    /** smali 1486-1496 */
    public void transformViewFullyFrom(TransformState otherState, float transformationAmount) {
        transformViewFrom(otherState, TRANSFORM_ALL, null, transformationAmount);
    }

    /** smali 1498-1508 */
    public void transformViewFullyTo(TransformState otherState, float transformationAmount) {
        transformViewTo(otherState, TRANSFORM_ALL, null, transformationAmount);
    }

    /** 兼容旧的简化调用名：等价于原生 transformViewFrom(other, amount)。 */
    @Deprecated
    public void transformFrom(TransformState otherState, float transformationAmount) {
        transformViewFrom(otherState, transformationAmount);
    }

    /** 兼容旧的简化调用名：等价于原生 transformViewTo(other, amount)。 */
    @Deprecated
    public boolean transformTo(TransformState otherState, float transformationAmount) {
        return transformViewTo(otherState, transformationAmount);
    }

    // =====================================================================
    // transformViewFrom(otherState, flags, customTransformation, amount)
    // smali 896-1484
    // =====================================================================

    public void transformViewFrom(TransformState otherState, int transformationFlags,
            ViewTransformationHelperLite.CustomTransformation customTransformation,
            float transformationAmount) {

        final Float undefined = Float.valueOf(UNDEFINED);
        final View transformedView = mTransformedView;

        // MIUI: 只读取 TRANSFORM_X；没有 transformY 局部量，Y 相关读写全部无条件执行。
        boolean transformX = (transformationFlags & TRANSFORM_X) != 0;

        int ownContentHeight = getContentHeight();
        int otherContentHeight = otherState.getContentHeight();
        boolean differentHeight = otherContentHeight != ownContentHeight
                && otherContentHeight != 0 && ownContentHeight != 0;

        int ownContentWidth = getContentWidth();
        int otherContentWidth = otherState.getContentWidth();
        boolean differentWidth = otherContentWidth != ownContentWidth
                && otherContentWidth != 0 && ownContentWidth != 0;

        boolean transformScale = (differentHeight || differentWidth)
                && transformScale(otherState);
        boolean transformRightEdge = transformRightEdge(otherState);

        // ---- guard: 是否需要（重新）初始化 transformation start tags ----
        boolean amountIsZero = (transformationAmount == 0.0f);
        if (amountIsZero
                || (transformX && getTransformationStartX() == UNDEFINED)
                || getTransformationStartY() == UNDEFINED
                || (transformScale && readTransformationStartScaleX() == UNDEFINED
                        && differentWidth)
                || (transformScale && readTransformationStartScaleY() == UNDEFINED
                        && differentHeight)) {

            int[] otherPosition;
            if (transformationAmount != 0.0f) {
                otherPosition = otherState.getLaidOutLocationOnScreen();
            } else {
                otherPosition = otherState.getLocationOnScreen();
            }
            int[] ownStablePosition = getLaidOutLocationOnScreen();

            if (customTransformation == null
                    || !customTransformation.initTransformation(this, otherState)) {

                if (transformX) {
                    if (transformRightEdge) {
                        int otherViewWidth = otherState.mTransformedView.getWidth();
                        int ownViewWidth = transformedView.getWidth();
                        float startX = (otherPosition[0] + otherViewWidth)
                                - (ownStablePosition[0] + ownViewWidth);
                        mTransformedView.setTag(TRANSFORMATION_START_X, Float.valueOf(startX));
                    } else {
                        float startX = otherPosition[0] - ownStablePosition[0];
                        mTransformedView.setTag(TRANSFORMATION_START_X, Float.valueOf(startX));
                    }
                }

                // MIUI: unconditional (no transformY gate)
                float startY = otherPosition[1] - ownStablePosition[1];
                mTransformedView.setTag(TRANSFORMATION_START_Y, Float.valueOf(startY));

                View otherView = otherState.mTransformedView;

                if (transformScale && differentWidth) {
                    float startScaleX = (otherContentWidth * otherView.getScaleX())
                            / (float) ownContentWidth;
                    mTransformedView.setTag(TRANSFORMATION_START_SCLALE_X, Float.valueOf(startScaleX));
                    transformedView.setPivotX(
                            transformRightEdge ? transformedView.getWidth() : 0.0f);
                } else {
                    mTransformedView.setTag(TRANSFORMATION_START_SCLALE_X, undefined);
                }

                if (transformScale && differentHeight) {
                    float startScaleY = (otherContentHeight * otherView.getScaleY())
                            / (float) ownContentHeight;
                    mTransformedView.setTag(TRANSFORMATION_START_SCLALE_Y, Float.valueOf(startScaleY));
                    transformedView.setPivotY(0.0f);
                } else {
                    mTransformedView.setTag(TRANSFORMATION_START_SCLALE_Y, undefined);
                }
            }

            if (!transformX) {
                mTransformedView.setTag(TRANSFORMATION_START_X, undefined);
            }
            // MIUI: 没有 "if (!transformY) setTransformationStartY(UNDEFINED)" 块。
            if (!transformScale) {
                mTransformedView.setTag(TRANSFORMATION_START_SCLALE_X, undefined);
                mTransformedView.setTag(TRANSFORMATION_START_SCLALE_Y, undefined);
            }
            setClippingDeactivated(transformedView, true);
        }

        // ---- apply the interpolation ----
        float interpolatedValue = mDefaultInterpolator.getInterpolation(transformationAmount);

        if (transformX) {
            float interpolation = interpolatedValue;
            if (customTransformation != null) {
                Interpolator customInterpolator =
                        customTransformation.getCustomInterpolator(TRANSFORM_X, true /* isFrom */);
                if (customInterpolator != null) {
                    // MIUI: hard cast to PathInterpolator
                    interpolation = ((PathInterpolator) customInterpolator)
                            .getInterpolation(transformationAmount);
                }
            }
            transformedView.setTranslationX(interpolate(
                    getTransformationStartX(), 0.0f, interpolation));
        }

        // MIUI: unconditional (no transformY gate)
        float interpolationY = interpolatedValue;
        if (customTransformation != null) {
            Interpolator customInterpolator =
                    customTransformation.getCustomInterpolator(TRANSFORM_Y, true /* isFrom */);
            if (customInterpolator != null) {
                interpolationY = ((PathInterpolator) customInterpolator)
                        .getInterpolation(transformationAmount);
            }
        }
        transformedView.setTranslationY(interpolate(
                getTransformationStartY(), 0.0f, interpolationY));

        if (transformScale) {
            Object tagX = mTransformedView.getTag(TRANSFORMATION_START_SCLALE_X);
            float transformationStartScaleX = (tagX == null) ? UNDEFINED : ((Float) tagX).floatValue();
            if (transformationStartScaleX != UNDEFINED) {
                transformedView.setScaleX(interpolate(
                        transformationStartScaleX, 1.0f, interpolatedValue));
            }
            Object tagY = mTransformedView.getTag(TRANSFORMATION_START_SCLALE_Y);
            float transformationStartScaleY = (tagY == null) ? UNDEFINED : ((Float) tagY).floatValue();
            if (transformationStartScaleY != UNDEFINED) {
                transformedView.setScaleY(interpolate(
                        transformationStartScaleY, 1.0f, interpolatedValue));
            }
        }
    }

    // =====================================================================
    // transformViewTo(otherState, flags, customTransformation, amount)
    // smali 1510-2027
    // =====================================================================

    // MIUI: this overload is public final (AOSP declares it private).
    public final void transformViewTo(TransformState otherState, int transformationFlags,
            ViewTransformationHelperLite.CustomTransformation customTransformation,
            float transformationAmount) {

        final Float undefined = Float.valueOf(UNDEFINED);
        final View transformedView = mTransformedView;

        // MIUI: 只读取 TRANSFORM_X；Y 无条件执行。
        boolean transformX = (transformationFlags & TRANSFORM_X) != 0;

        boolean transformScale = transformScale(otherState);
        boolean transformRightEdge = transformRightEdge(otherState);
        int ownContentWidth = getContentWidth();
        int otherContentWidth = otherState.getContentWidth();

        // ---- capture the current values as the animation start ----
        if (transformationAmount == 0.0f) {

            if (transformX) {
                float transformationStartX = getTransformationStartX();
                if (transformationStartX == UNDEFINED) {
                    transformationStartX = transformedView.getTranslationX();
                }
                mTransformedView.setTag(TRANSFORMATION_START_X, Float.valueOf(transformationStartX));
            }

            // MIUI: unconditional (no transformY gate)
            float transformationStartY = getTransformationStartY();
            if (transformationStartY == UNDEFINED) {
                transformationStartY = transformedView.getTranslationY();
            }
            mTransformedView.setTag(TRANSFORMATION_START_Y, Float.valueOf(transformationStartY));

            if (transformScale && otherContentWidth != ownContentWidth) {
                float startScaleX = transformedView.getScaleX();
                mTransformedView.setTag(TRANSFORMATION_START_SCLALE_X, Float.valueOf(startScaleX));
                transformedView.setPivotX(
                        transformRightEdge ? transformedView.getWidth() : 0.0f);
            } else {
                mTransformedView.setTag(TRANSFORMATION_START_SCLALE_X, undefined);
            }

            if (transformScale
                    && otherState.getContentHeight() != getContentHeight()) {
                float startScaleY = transformedView.getScaleY();
                mTransformedView.setTag(TRANSFORMATION_START_SCLALE_Y, Float.valueOf(startScaleY));
                transformedView.setPivotY(0.0f);
            } else {
                mTransformedView.setTag(TRANSFORMATION_START_SCLALE_Y, undefined);
            }

            setClippingDeactivated(transformedView, true);
        }

        // ---- apply the interpolation ----
        float interpolatedValue = mDefaultInterpolator.getInterpolation(transformationAmount);
        int[] otherStablePosition = otherState.getLaidOutLocationOnScreen();
        int[] ownPosition = getLaidOutLocationOnScreen();

        if (transformX) {
            int ownViewWidth = transformedView.getWidth();
            int otherViewWidth = otherState.mTransformedView.getWidth();
            float endX;
            if (transformRightEdge) {
                endX = (otherStablePosition[0] + otherViewWidth)
                        - (ownPosition[0] + ownViewWidth);
            } else {
                endX = otherStablePosition[0] - ownPosition[0];
            }

            float interpolation = interpolatedValue;
            if (customTransformation != null) {
                if (customTransformation.customTransformTarget(this, otherState)) {
                    // MIUI: sets endX to UNDEFINED (-1.0f); no mTransformationEndX field.
                    endX = UNDEFINED;
                }
                Interpolator customInterpolator =
                        customTransformation.getCustomInterpolator(TRANSFORM_X, false /* isFrom */);
                if (customInterpolator != null) {
                    interpolation = ((PathInterpolator) customInterpolator)
                            .getInterpolation(transformationAmount);
                }
            }
            transformedView.setTranslationX(interpolate(
                    getTransformationStartX(), endX, interpolation));
        }

        // MIUI: unconditional (no transformY gate)
        float endY = otherStablePosition[1] - ownPosition[1];
        float interpolationY = interpolatedValue;
        if (customTransformation != null) {
            if (customTransformation.customTransformTarget(this, otherState)) {
                endY = mTransformationEndY;
            }
            Interpolator customInterpolator =
                    customTransformation.getCustomInterpolator(TRANSFORM_Y, false /* isFrom */);
            if (customInterpolator != null) {
                interpolationY = ((PathInterpolator) customInterpolator)
                        .getInterpolation(transformationAmount);
            }
        }
        transformedView.setTranslationY(interpolate(
                getTransformationStartY(), endY, interpolationY));

        if (transformScale) {
            Object tagX = mTransformedView.getTag(TRANSFORMATION_START_SCLALE_X);
            float transformationStartScaleX = (tagX == null) ? UNDEFINED : ((Float) tagX).floatValue();
            if (transformationStartScaleX != UNDEFINED) {
                float endScaleX = interpolate(
                        transformationStartScaleX,
                        (otherContentWidth / (float) ownContentWidth),
                        interpolatedValue);
                // MIUI: NaN guard + Log.w, absent from AOSP
                if (!Float.isNaN(endScaleX)) {
                    transformedView.setScaleX(endScaleX);
                } else {
                    Log.w("TransformState", "endScaleX is NaN "
                            + transformationStartScaleX + " "
                            + ownContentWidth + " "
                            + interpolatedValue);
                }
            }

            Object tagY = mTransformedView.getTag(TRANSFORMATION_START_SCLALE_Y);
            float transformationStartScaleY = (tagY == null) ? UNDEFINED : ((Float) tagY).floatValue();
            if (transformationStartScaleY != UNDEFINED) {
                float endScaleY = interpolate(
                        transformationStartScaleY,
                        (otherState.getContentHeight() / (float) getContentHeight()),
                        interpolatedValue);
                // MIUI: NaN guard + Log.w, absent from AOSP
                if (!Float.isNaN(endScaleY)) {
                    transformedView.setScaleY(endScaleY);
                } else {
                    Log.w("TransformState", "endScaleY is NaN "
                            + transformationStartScaleY + " "
                            + otherState.getContentHeight() + " "
                            + getContentHeight() + " "
                            + interpolatedValue);
                }
            }
        }
    }
}

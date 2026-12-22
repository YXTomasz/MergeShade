package com.yxtomasz.mergeshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.Stack;

/**
 * 搬自 HyperOS 4 / Android 17 SystemUI
 * com.android.systemui.statusbar.ViewTransformationHelper（recovered 版，smali 737 行 + 内部类）。
 *
 * 已搬入：
 *  - 字段 mCustomTransformations / mKeysTransformingToSimilar / mTransformedViews /
 *    mViewTransformationAnimation
 *  - addRemainingTransformTypes / addTransformedView(int,View) / addTransformedView(View) /
 *    addViewTransformingToSimilar(View) / getCurrentState(int) / setVisible(boolean)
 *  - transformFrom(float, TransformableViewLite) / transformTo(float, TransformableViewLite)
 *    （自定义变换优先，配对走 transformViewFrom/To，无配对走 appear/disappear，state 用完 recycle）
 *  - 动画驱动版 transformFrom(TransformableViewLite)（360ms LINEAR ValueAnimator，结束 setVisible(true)，
 *    取消时 abortTransformations）与 transformTo(TransformableViewLite, Runnable)
 *    （结束 endRunnable.run() + setVisible(false)，取消时 abortTransformations）
 *  - static abstract CustomTransformation（5 个方法，与 recovered 一致）
 *
 * 适配：
 *  - TransformableView -> TransformableViewLite（均实现该接口）
 *  - com.android.systemui R.id.contains_transformed_view (0x7f0b02c5) 用字面量：
 *    设备上该 tag 只在 helper 内部读写，但字面量与原生完全一致，也不依赖插件 context 能否解析 SystemUI 资源
 *  - Interpolators.LINEAR -> LinearInterpolator；360L 为原生硬编码
 *  - MIUI 没有 reset()/setCustomTransformation()；本工程为 ModalContentView 结束态复位保留
 *    reset()（清 translation/scale/alpha、恢复可见性、清 HARDWARE layer、恢复裁剪），
 *    并额外保留 fromRoot(context, root) 工厂与 size()。
 *  - 额外提供 setCustomTransformation(CustomTransformation,int) 以填充 mCustomTransformations
 *    （AOSP 有、MIUI 删除了 setter，但字段与读取逻辑保留）。
 *  - MIUI 的 transformTo(..., Runnable) 结束时不对 endRunnable 判空（原生会 NPE），这里照搬；
 *    调用方需传非空 Runnable。
 */
final class ViewTransformationHelperLite implements TransformableViewLite {

    /** SystemUI R.id.contains_transformed_view = 0x7f0b02c5。 */
    private static final int CONTAINS_TRANSFORMED_VIEW_TAG = 0x7f0b02c5;

    /** Interpolators.LINEAR。 */
    private static final Interpolator LINEAR = new LinearInterpolator();

    /** 原 StackStateAnimator.ANIMATION_DURATION_STANDARD，MIUI 硬编码 360L。 */
    private static final long TRANSFORMATION_DURATION = 360L;

    // ---- fields (smali 10-16) ----
    final ArrayMap<Integer, CustomTransformation> mCustomTransformations = new ArrayMap<>();
    final ArraySet<Integer> mKeysTransformingToSimilar = new ArraySet<>();
    final ArrayMap<Integer, View> mTransformedViews = new ArrayMap<>();
    ValueAnimator mViewTransformationAnimation;

    /** 本工程 reset() 用：记录被淡出/置 INVISIBLE 的 view，结束复位时恢复可见。 */
    private final Set<View> mFadeOutViews =
            Collections.newSetFromMap(new IdentityHashMap<View, Boolean>());
    private boolean mClippingDeactivated;

    ViewTransformationHelperLite() {
        // ArrayMap/ArraySet 已在字段初始化；与原生构造函数对应。
    }

    static ViewTransformationHelperLite fromRoot(Context ctx, View root) {
        ViewTransformationHelperLite h = new ViewTransformationHelperLite();
        if (root == null) return h;
        // 关键：MIUI 模板 View 的 context 是 SystemUI 自己的 ContextImpl（RemoteViews.apply 时用的），
        // 而 ModalContentView 的 getContext() 是插件 context。必须用 root.getContext() 才能解析
        // com.android.systemui:id/app_icon —— 这也正是原生 wrapper 用 mContext 的地方。
        if (root.getContext() != null) ctx = root.getContext();
        // 原生 mAppIcon = view.findViewById(R.id.app_icon); addTransformedView(0, mAppIcon)
        try {
            int appId = ctx.getResources().getIdentifier("app_icon", "id", "com.android.systemui");
            View app = null;
            if (appId != 0) {
                app = root.findViewById(appId);
            }
            if (app == null) {
                // 我们的普通模板来自 Android Notification.Builder：app 图标的 id 是 android:id/icon
                //（NotificationRowIconView），不是 MIUI 的 com.android.systemui:id/app_icon。
                app = root.findViewById(android.R.id.icon);
                appId = android.R.id.icon;
            }
            if (app == null) {
                int leftId = ctx.getResources().getIdentifier("left_icon", "id", "android");
                if (leftId != 0) app = root.findViewById(leftId);
            }
            if (app != null) h.addTransformedView(0, app);
        } catch (Throwable ignored) {
        }
        h.addRemainingTransformTypes(root);
        return h;
    }

    // ---- smali 20-65：R8 nest 合成访问器（原 AOSP private abortTransformations()） ----
    private static void abortTransformations(ViewTransformationHelperLite helper) {
        for (Integer key : helper.mTransformedViews.keySet()) {
            TransformState state = helper.getCurrentState(key);
            if (state == null) {
                continue;
            }
            state.abortTransformation();
            state.recycle();
        }
    }

    // ---- smali 95-228 ----
    void addRemainingTransformTypes(View viewRoot) {
        if (viewRoot == null) return;
        for (View transformed : mTransformedViews.values()) {
            View view = transformed;
            while (view != null && view != viewRoot.getParent()) {
                view.setTag(CONTAINS_TRANSFORMED_VIEW_TAG, Boolean.TRUE);
                view = view.getParent() instanceof View ? (View) view.getParent() : null;
            }
        }
        Stack<View> stack = new Stack<>();
        stack.push(viewRoot);
        while (!stack.isEmpty()) {
            View child = stack.pop();
            Boolean containsView = (Boolean) child.getTag(CONTAINS_TRANSFORMED_VIEW_TAG);
            int id = child.getId();
            if (containsView == null && id != View.NO_ID) {
                // 只给有 id 的 view 注册
                addTransformedView(id, child);
                continue;
            }
            child.setTag(CONTAINS_TRANSFORMED_VIEW_TAG, null);
            if (child instanceof ViewGroup && !mTransformedViews.containsValue(child)) {
                ViewGroup group = (ViewGroup) child;
                for (int i = 0; i < group.getChildCount(); i++) {
                    stack.push(group.getChildAt(i));
                }
            }
        }
    }

    // ---- smali 230-243 ----
    void addTransformedView(int key, View transformedView) {
        mTransformedViews.put(key, transformedView);
    }

    // ---- smali 245-266 ----
    void addTransformedView(View transformedView) {
        int key = transformedView.getId();
        if (key != View.NO_ID) {
            addTransformedView(key, transformedView);
            return;
        }
        throw new IllegalArgumentException("View argument does not have a valid id");
    }

    // ---- smali 268-297 ----
    void addViewTransformingToSimilar(View transformedView) {
        int key = transformedView.getId();
        if (key != View.NO_ID) {
            addTransformedView(key, transformedView);
            mKeysTransformingToSimilar.add(key);
            return;
        }
        throw new IllegalArgumentException("View argument does not have a valid id");
    }

    /** AOSP 的 setCustomTransformation（MIUI dex 删除了 setter，但字段/读取逻辑保留）。 */
    void setCustomTransformation(CustomTransformation customTransformation, int viewType) {
        mCustomTransformations.put(viewType, customTransformation);
    }

    // ---- smali 299-351 ----
    @Override
    public TransformState getCurrentState(int fadingView) {
        View view = mTransformedViews.get(fadingView);
        if (view != null && view.getVisibility() != View.GONE) {
            TransformState transformState = TransformState.createFrom(view, this);
            if (mKeysTransformingToSimilar.contains(fadingView)) {
                transformState.mSameAsAny = true;
            }
            return transformState;
        }
        return null;
    }

    int size() {
        return mTransformedViews.size();
    }

    // ---- smali 353-407 ----
    @Override
    public void setVisible(boolean visible) {
        if (mViewTransformationAnimation != null) {
            mViewTransformationAnimation.cancel();
        }
        for (Integer key : mTransformedViews.keySet()) {
            TransformState state = getCurrentState(key);
            if (state == null) {
                continue;
            }
            state.setVisible(visible, false /* force */);
            state.recycle();
        }
    }

    // ---- smali 409-493 ----
    @Override
    public void transformFrom(float transformationAmount, TransformableViewLite notification) {
        activateClippingDeactivation();
        for (Integer viewType : mTransformedViews.keySet()) {
            TransformState ownState = getCurrentState(viewType);
            if (ownState == null) {
                continue;
            }
            CustomTransformation customTransformation = mCustomTransformations.get(viewType);
            if (customTransformation != null
                    && customTransformation.transformFrom(ownState, notification, transformationAmount)) {
                ownState.recycle();
                continue;
            }
            TransformState otherState = notification == null
                    ? null : notification.getCurrentState(viewType);
            if (otherState != null) {
                ownState.transformViewFrom(otherState, transformationAmount);
                otherState.recycle();
            } else {
                ownState.appear(transformationAmount, notification);
            }
            ownState.recycle();
        }
    }

    // ---- smali 495-572 ----
    @Override
    public void transformFrom(TransformableViewLite notification) {
        if (mViewTransformationAnimation != null) {
            mViewTransformationAnimation.cancel();
        }
        mViewTransformationAnimation = ValueAnimator.ofFloat(0.0f, 1.0f);
        mViewTransformationAnimation.addUpdateListener(
                animation -> transformFrom(animation.getAnimatedFraction(), notification));
        mViewTransformationAnimation.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (!mCancelled) {
                    setVisible(true);
                } else {
                    abortTransformations(ViewTransformationHelperLite.this);
                }
            }
        });
        mViewTransformationAnimation.setInterpolator(LINEAR);
        mViewTransformationAnimation.setDuration(TRANSFORMATION_DURATION);
        mViewTransformationAnimation.start();
    }

    // ---- smali 574-658 ----
    @Override
    public void transformTo(float transformationAmount, TransformableViewLite notification) {
        activateClippingDeactivation();
        for (Integer viewType : mTransformedViews.keySet()) {
            TransformState ownState = getCurrentState(viewType);
            if (ownState == null) {
                continue;
            }
            CustomTransformation customTransformation = mCustomTransformations.get(viewType);
            if (customTransformation != null
                    && customTransformation.transformTo(ownState, notification, transformationAmount)) {
                ownState.recycle();
                continue;
            }
            TransformState otherState = notification == null
                    ? null : notification.getCurrentState(viewType);
            if (otherState != null) {
                ownState.transformViewTo(otherState, transformationAmount);
                otherState.recycle();
            } else {
                ownState.disappear(transformationAmount, notification);
            }
            // 本工程 reset() 需要知道哪些 view 被淡出/置 INVISIBLE，结束时恢复可见。
            mFadeOutViews.add(mTransformedViews.get(viewType));
            ownState.recycle();
        }
    }

    // ---- smali 660-737 ----
    @Override
    public void transformTo(TransformableViewLite notification, Runnable endRunnable) {
        if (mViewTransformationAnimation != null) {
            mViewTransformationAnimation.cancel();
        }
        mViewTransformationAnimation = ValueAnimator.ofFloat(0.0f, 1.0f);
        mViewTransformationAnimation.addUpdateListener(
                animation -> transformTo(animation.getAnimatedFraction(), notification));
        mViewTransformationAnimation.setInterpolator(LINEAR);
        mViewTransformationAnimation.setDuration(TRANSFORMATION_DURATION);
        mViewTransformationAnimation.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (!mCancelled) {
                    // MIUI: 没有 endRunnable != null 判空（AOSP 有），null 会 NPE
                    endRunnable.run();
                    setVisible(false);
                    mViewTransformationAnimation = null;
                } else {
                    abortTransformations(ViewTransformationHelperLite.this);
                }
            }
        });
        mViewTransformationAnimation.start();
    }

    /**
     * 本工程自有的取消入口（ModalContentView.finishTransition 用）：取消正在运行的
     * 360ms ValueAnimator。ValueAnimator.cancel() 会同步走 onAnimationCancel/onAnimationEnd，
     * 其中 mCancelled=true 分支只做 abortTransformations，不会再 setVisible 或执行 endRunnable。
     */
    void cancelAnimation() {
        if (mViewTransformationAnimation != null) {
            ValueAnimator animation = mViewTransformationAnimation;
            mViewTransformationAnimation = null;
            animation.cancel();
        }
    }

    /** 本工程自有的结束态复位（MIUI 的 helper 没有 reset()；ModalContentView 动画结束时调用）。 */
    void reset() {
        for (View v : mTransformedViews.values()) {
            if (v == null) continue;
            v.setTranslationX(0f);
            v.setTranslationY(0f);
            v.setScaleX(1f);
            v.setScaleY(1f);
            v.setAlpha(1f);
            if (mFadeOutViews.remove(v)) v.setVisibility(View.VISIBLE);
            ViewClippingUtilPort.setClippingDeactivated(v, false);
            // CrossFadeHelper 在中间 alpha 时切了 HARDWARE layer；结束时必须按原生 updateLayerType 清掉，
            // 否则复杂通知（按钮等）会在动画结束/下一次切换时留下消失一下或闪一遍的渲染残影。
            CrossFadeHelperPort.updateLayerType(1f, v);
        }
        mClippingDeactivated = false;
        mFadeOutViews.clear();
    }

    private void activateClippingDeactivation() {
        if (mClippingDeactivated) return;
        mClippingDeactivated = true;
        for (View v : mTransformedViews.values()) {
            if (v != null) ViewClippingUtilPort.setClippingDeactivated(v, true);
        }
    }

    // =====================================================================
    // ViewTransformationHelper$CustomTransformation (smali 1-30)
    // =====================================================================

    /**
     * 与 recovered 的 5 个方法一致；原生 TransformableView 第二参适配为 TransformableViewLite。
     * 注意：MIUI 的 TransformState 会把 getCustomInterpolator 返回值硬转型成 PathInterpolator，
     * 返回其它 Interpolator 实现会抛 ClassCastException。
     */
    static abstract class CustomTransformation {

        /** 返回 true 表示已自行完成变换，调用方跳过默认逻辑 */
        public abstract boolean transformTo(TransformState ownState,
                TransformableViewLite notification, float transformationAmount);

        /** 返回 true 表示已自行完成变换，调用方跳过默认逻辑 */
        public abstract boolean transformFrom(TransformState ownState,
                TransformableViewLite notification, float transformationAmount);

        /**
         * 自定义初始化。TransformState.transformViewFrom(...) 在 start-tag 初始化块里调用；
         * 返回 true 时整段 tag 初始化被跳过。
         */
        public boolean initTransformation(TransformState ownState, TransformState otherState) {
            return false;
        }

        /**
         * TransformState.transformViewTo(...) 调用；
         * 返回 true 时 MIUI 把 endX 置为 -1.0f、endY 置为 mTransformationEndY。
         */
        public boolean customTransformTarget(TransformState ownState, TransformState otherState) {
            return false;
        }

        /**
         * @param interpolationType TransformState.TRANSFORM_X(0x1) / TRANSFORM_Y(0x10)
         * @param isFrom true = transformViewFrom 方向
         */
        public Interpolator getCustomInterpolator(int interpolationType, boolean isFrom) {
            return null;
        }
    }
}

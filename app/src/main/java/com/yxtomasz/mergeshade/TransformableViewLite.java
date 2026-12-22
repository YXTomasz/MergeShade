package com.yxtomasz.mergeshade;

/**
 * 搬自原生 com.android.systemui.statusbar.TransformableView（TransformableView.smali 1-24）。
 * MIUI 版没有 AOSP 的 TRANSFORMING_VIEW_* 常量，调用方直接用 int。
 */
interface TransformableViewLite {

    TransformState getCurrentState(int fadingView);

    void setVisible(boolean visible);

    void transformFrom(float transformationAmount, TransformableViewLite notification);

    void transformFrom(TransformableViewLite notification);

    void transformTo(float transformationAmount, TransformableViewLite notification);

    void transformTo(TransformableViewLite notification, Runnable endRunnable);
}

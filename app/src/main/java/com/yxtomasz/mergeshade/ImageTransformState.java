package com.yxtomasz.mergeshade;

import android.graphics.drawable.Icon;
import android.view.View;
import android.widget.ImageView;

/**
 * 搬自 ImageTransformState.recovered.java（HyperOS 4 SystemUI）。
 *
 * 已搬入：sInstancePool / mIcon / initFrom / recycle / reset / sameAs。
 * 适配/排除：
 *  - appear/disappear 的 `otherView instanceof HybridNotificationView` 分支：当前工程没有
 *    HybridNotificationView，且该类型只在锁屏 hybrid 通知里用到，已用 TODO 标注并排除；
 *    这两个方法默认只走 super.appear/super.disappear（CrossFadeHelper.fadeIn/fadeOut remap=true）。
 *  - 原 R.id.image_icon_tag = 0x7f0b0584 是 SystemUI 资源 id，必须用字面量（设备上 tag 由
 *    SystemUI 写入），不能用本应用 R.id。
 *  - Icon.sameAs(Icon) 是 @hide，继续用反射调用。
 */
class ImageTransformState extends TransformState {
    private static final int ICON_TAG = 0x7f0b0584;

    /** 原生 ImageTransformState.sInstancePool。 */
    static final TransformStatePool<ImageTransformState> sInstancePool =
            new TransformStatePool<>(40);

    public Icon mIcon;

    // TODO: HybridNotificationView 分支（保留说明，不参与当前普通通知变换）
    // @Override
    // public final void appear(float transformationAmount, Object otherView) {
    //     if (otherView instanceof HybridNotificationView) {
    //         if (transformationAmount == 0.0f) {
    //             mTransformedView.setPivotY(0.0f);
    //             mTransformedView.setPivotX(mTransformedView.getWidth() / 2);
    //             resetTransformedView();
    //         }
    //         transformationAmount = Math.max(Math.min(
    //                 (transformationAmount * 360.0f - 150.0f) / 210.0f, 1.0f), 0.0f);
    //         CrossFadeHelperPort.fadeIn(mTransformedView, transformationAmount, false);
    //         transformationAmount = LINEAR_OUT_SLOW_IN.getInterpolation(transformationAmount);
    //         mTransformedView.setScaleX(transformationAmount);
    //         mTransformedView.setScaleY(transformationAmount);
    //         return;
    //     }
    //     super.appear(transformationAmount, otherView);
    // }
    //
    // TODO: disappear 的 HybridNotificationView 分支同理（resetTransformedView 不调用）。

    @Override
    public void initFrom(View view, ViewTransformationHelperLite transformInfo) {
        super.initFrom(view, transformInfo);
        if (view instanceof ImageView) {
            Object tag = view.getTag(ICON_TAG);
            mIcon = tag instanceof Icon ? (Icon) tag : null;
        }
    }

    @Override
    public void recycle() {
        super.recycle();
        if (getClass() == ImageTransformState.class) {
            sInstancePool.release(this);
        }
    }

    @Override
    public void reset() {
        super.reset();
        mIcon = null;
    }

    @Override
    public boolean sameAs(TransformState otherState) {
        if (mSameAsAny) return true;
        if (!(otherState instanceof ImageTransformState)) return false;
        ImageTransformState other = (ImageTransformState) otherState;
        if (mIcon == other.mIcon) return true;
        if (mIcon == null || other.mIcon == null) return false;
        try {
            // Icon.sameAs(Icon) 是 @hide，编译期用反射按原生调用。
            Object r = mIcon.getClass().getMethod("sameAs", Icon.class).invoke(mIcon, other.mIcon);
            return r instanceof Boolean && (Boolean) r;
        } catch (Throwable t) {
            return false;
        }
    }
}

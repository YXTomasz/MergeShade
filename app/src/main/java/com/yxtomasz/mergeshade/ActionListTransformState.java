package com.yxtomasz.mergeshade;

/**
 * 逐方法搬自 ActionListTransformState.recovered.java（MIUI 声明为 final）。
 * sInstancePool / recycle / resetTransformedView / sameAs / transformViewFullyFrom / To。
 */
final class ActionListTransformState extends TransformState {

    /** 原生 ActionListTransformState.sInstancePool。 */
    static final TransformStatePool<ActionListTransformState> sInstancePool =
            new TransformStatePool<>(40);

    @Override
    public void recycle() {
        super.recycle();
        sInstancePool.release(this);
    }

    /** 保留 translationY：action list 靠它贴底对齐，与 transform 无关。 */
    @Override
    public void resetTransformedView() {
        float y = mTransformedView.getTranslationY();
        super.resetTransformedView();
        mTransformedView.setTranslationY(y);
    }

    /** MIUI: 完全忽略 mSameAsAny（与 AOSP 一致）。 */
    @Override
    public boolean sameAs(TransformState otherState) {
        return otherState instanceof ActionListTransformState;
    }

    /** 不做 Y 变换，交给 wrapper 按 content height 处理。 */
    @Override
    public void transformViewFullyFrom(TransformState otherState, float transformationAmount) {
        // 空实现（smali 66-68 仅有 return-void）
    }

    @Override
    public void transformViewFullyTo(TransformState otherState, float transformationAmount) {
        // 空实现（smali 72-74 仅有 return-void）
    }
}

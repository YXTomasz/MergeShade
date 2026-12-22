package com.yxtomasz.mergeshade;

/**
 * 逐方法搬自 ProgressTransformState.recovered.java（MIUI 声明为 final）。
 * sInstancePool / recycle / sameAs。
 */
final class ProgressTransformState extends TransformState {

    /** 原生 ProgressTransformState.sInstancePool。 */
    static final TransformStatePool<ProgressTransformState> sInstancePool =
            new TransformStatePool<>(40);

    @Override
    public void recycle() {
        super.recycle();
        sInstancePool.release(this);
    }

    @Override
    public boolean sameAs(TransformState otherState) {
        if (otherState instanceof ProgressTransformState) {
            return true;
        }
        return mSameAsAny;
    }
}

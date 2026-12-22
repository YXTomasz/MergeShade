package com.yxtomasz.mergeshade;

import android.util.ArraySet;
import android.view.View;
import android.view.ViewGroup;

/**
 * 搬自 ViewClippingUtil.recovered.java（framework 侧 com.android.internal.widget.ViewClippingUtil）。
 * 逐级关闭/恢复父容器的 clipChildren/clipToPadding；停止条件由 ClippingParameters 决定
 * （TransformState.CLIPPING_PARAMETERS 的 ExpandableNotificationRow 已适配为 ModalNotificationRow）。
 * framework 的 setTagInternal(int, Object) 换成公开的 setTag(int, Object)，tag key 用 res/values/ids.xml
 * 中声明的应用资源 id（与 framework 的 0x0102xxxx 数值不同，避免冲突）。
 */
final class ViewClippingUtilPort {
    // 原生 ViewClippingUtil 用 setTagInternal(framework R.id.*)，公开 setTag 只允许应用自己的 R.id.*；
    // 因此使用 res/values/ids.xml 中声明的应用资源 id（与原生字段语义一一对应）。
    private static final int CLIP_CLIPPING_SET = R.id.clip_clipping_set_tag;
    private static final int CLIP_CHILDREN_TAG = R.id.clip_children_tag;
    private static final int CLIP_TO_PADDING = R.id.clip_to_padding_tag;

    private ViewClippingUtilPort() {
    }

    /** 原生 ViewClippingUtil.ClippingParameters。 */
    interface ClippingParameters {
        /** 是否在这个 view 上停止继续向上处理 */
        boolean shouldFinish(View view);

        /** 是否允许在此 view 上启用 clipping */
        default boolean isClippingEnablingAllowed(View view) {
            return !MessagingPropertyAnimatorPort.isAnimatingTranslation(view);
        }

        /** clipping 状态变化回调 */
        default void onClippingStateChanged(View view, boolean isClipping) {
        }
    }

    /** 旧调用入口：停止条件为碰到 ModalNotificationRow（与改造前行为一致）。 */
    private static final ClippingParameters LEGACY_PARAMETERS = new ClippingParameters() {
        @Override
        public boolean shouldFinish(View view) {
            return view instanceof ModalNotificationRow;
        }
    };

    static void setClippingDeactivated(View transformedView, boolean deactivated) {
        setClippingDeactivated(transformedView, deactivated, LEGACY_PARAMETERS);
    }

    /** 原 ViewClippingUtil.setClippingDeactivated(View, boolean, ClippingParameters)。 */
    @SuppressWarnings("unchecked")
    static void setClippingDeactivated(View transformedView, boolean deactivated,
            ClippingParameters clippingParameters) {
        if (!deactivated && !clippingParameters.isClippingEnablingAllowed(transformedView)) {
            return;
        }
        if (!(transformedView.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) transformedView.getParent();
        do {
            if (!deactivated && !clippingParameters.isClippingEnablingAllowed(transformedView)) {
                return;
            }
            ArraySet<View> clipSet = (ArraySet<View>) parent.getTag(CLIP_CLIPPING_SET);
            if (clipSet == null) {
                clipSet = new ArraySet<>();
                parent.setTag(CLIP_CLIPPING_SET, clipSet);
            }
            Boolean clipChildren = (Boolean) parent.getTag(CLIP_CHILDREN_TAG);
            if (clipChildren == null) {
                clipChildren = parent.getClipChildren();
                parent.setTag(CLIP_CHILDREN_TAG, clipChildren);
            }
            Boolean clipToPadding = (Boolean) parent.getTag(CLIP_TO_PADDING);
            if (clipToPadding == null) {
                clipToPadding = parent.getClipToPadding();
                parent.setTag(CLIP_TO_PADDING, clipToPadding);
            }
            if (!deactivated) {
                clipSet.remove(transformedView);
                if (clipSet.isEmpty()) {
                    parent.setClipChildren(clipChildren);
                    parent.setClipToPadding(clipToPadding);
                    parent.setTag(CLIP_CLIPPING_SET, null);
                    clippingParameters.onClippingStateChanged(parent, true /* isClipping */);
                }
            } else {
                clipSet.add(transformedView);
                parent.setClipChildren(false);
                parent.setClipToPadding(false);
                clippingParameters.onClippingStateChanged(parent, false /* isClipping */);
            }
            if (clippingParameters.shouldFinish(parent)) {
                return;
            }
        } while ((parent = parent.getParent() instanceof ViewGroup ? (ViewGroup) parent.getParent() : null) != null);
    }
}

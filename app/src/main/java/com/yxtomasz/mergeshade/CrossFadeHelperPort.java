package com.yxtomasz.mergeshade;

import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * 搬自官方 CrossFadeHelper.recovered.java 的 fadeIn/fadeOut(View,float,boolean) 与 updateLayerType。
 * 设备字节码的 ALPHA_IN / ALPHA_OUT 是 PathInterpolator(0.4,0,1,1) /
 * (0,0,0.8,1)。ALPHA_OUT 的端点取自同一份 Interpolators.smali。
 */
final class CrossFadeHelperPort {
    private static final float END_POINT = 0.5833333f; // 210 / 360
    private static final PathInterpolator ALPHA_IN = new PathInterpolator(0.4f, 0f, 1f, 1f);
    private static final PathInterpolator ALPHA_OUT = new PathInterpolator(0f, 0f, 0.8f, 1f);

    private CrossFadeHelperPort() {
    }

    /** Device Interpolators.ALPHA_IN, reused by the classic wrapper one-shot fades. */
    static PathInterpolator alphaIn() {
        return ALPHA_IN;
    }

    /** Device Interpolators.ALPHA_OUT, reused by the classic wrapper one-shot fades. */
    static PathInterpolator alphaOut() {
        return ALPHA_OUT;
    }

    static void fadeIn(View view, float fadeInAmount, boolean remap) {
        view.animate().cancel();
        if (view.getVisibility() == View.INVISIBLE) view.setVisibility(View.VISIBLE);
        if (remap) fadeInAmount = Math.min(fadeInAmount / END_POINT, 1.0f);
        float alpha = ALPHA_IN.getInterpolation(fadeInAmount);
        view.setAlpha(alpha);
        updateLayerType(alpha, view);
    }

    static void fadeOut(View view, float fadeOutAmount, boolean remap) {
        view.animate().cancel();
        if (fadeOutAmount == 1.0f && view.getVisibility() != View.GONE) {
            view.setVisibility(View.INVISIBLE);
        } else if (view.getVisibility() == View.INVISIBLE) {
            view.setVisibility(View.VISIBLE);
        }
        if (remap) fadeOutAmount = Math.min(fadeOutAmount / END_POINT, 1.0f);
        float alpha = ALPHA_OUT.getInterpolation(1.0f - fadeOutAmount);
        view.setAlpha(alpha);
        updateLayerType(alpha, view);
    }

    static void updateLayerType(float alpha, View view) {
        int tagId = view.getContext().getResources()
                .getIdentifier("cross_fade_layer_type_changed_tag", "id", "com.android.systemui");
        if (view.hasOverlappingRendering() && alpha > 0.0f && alpha < 1.0f) {
            if (view.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                view.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                if (tagId != 0) view.setTag(tagId, Boolean.TRUE);
                return;
            }
        } else if (view.getLayerType() == View.LAYER_TYPE_HARDWARE
                && tagId != 0 && view.getTag(tagId) != null) {
            view.setLayerType(View.LAYER_TYPE_NONE, null);
        }
    }
}

package com.yxtomasz.mergeshade;

import android.view.View;

/**
 * 搬自 com.android.internal.widget.MessagingPropertyAnimator 被 TransformState /
 * ViewClippingUtil 用到的 3 个静态方法（见 TransformSupport.dependency_report.md 4.3）。
 * 三个 tag key 是 framework 的 com.android.internal.R.id，数值必须与设备上的 framework 一致，
 * 不能换成本应用 R.id。
 */
final class MessagingPropertyAnimatorPort {
    private static final int TOP_TAG = 16909758;              // 0x10205be
    private static final int LAYOUT_TOP_TAG = 16909754;        // 0x10205ba
    private static final int ANIMATING_TRANSLATION_TAG = 16909757; // 0x10205bd
    private static final int ANIMATING_ALPHA_TAG = 16909751;       // 0x10205b7

    private MessagingPropertyAnimatorPort() {
    }

    static int getTop(View view) {
        Integer n = (Integer) view.getTag(TOP_TAG);
        return n == null ? view.getTop() : n;
    }

    static int getLayoutTop(View view) {
        Integer n = (Integer) view.getTag(LAYOUT_TOP_TAG);
        return n == null ? getTop(view) : n;
    }

    static boolean isAnimatingTranslation(View view) {
        return view.getTag(ANIMATING_TRANSLATION_TAG) != null;
    }

    static boolean isAnimatingAlpha(View view) {
        return view.getTag(ANIMATING_ALPHA_TAG) != null;
    }
}

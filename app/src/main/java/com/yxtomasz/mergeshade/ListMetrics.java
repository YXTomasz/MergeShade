package com.yxtomasz.mergeshade;

import android.content.Context;
import android.content.res.Resources;

/**
 * 列表层从原生 SystemUI 读取的间距常量。
 *
 * 与 {@link MessagingMeasure} 一样按资源名读取：SystemUI 的资源 id 在不同版本可能不同。
 * 全部接口都带 fallback；读不到资源时退回当前版本的 dp 值，避免列表布局崩溃。
 */
final class ListMetrics {
    private static final String SYSTEMUI_PKG = "com.android.systemui";

    private ListMetrics() {
    }

    private static int dimen(Context c, String name, float fallbackDp) {
        if (c == null) return Math.round(fallbackDp);
        try {
            Resources res = c.getResources();
            int id = res.getIdentifier(name, "dimen", SYSTEMUI_PKG);
            if (id != 0) return res.getDimensionPixelSize(id);
        } catch (Throwable ignored) {
        }
        try {
            return Math.round(fallbackDp * c.getResources().getDisplayMetrics().density);
        } catch (Throwable ignored) {
            return Math.round(fallbackDp);
        }
    }

    private static int color(Context c, String name, int fallback) {
        if (c == null) return fallback;
        try {
            Resources res = c.getResources();
            int id = res.getIdentifier(name, "color", SYSTEMUI_PKG);
            if (id != 0) return res.getColor(id, null);
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    /**
     * 原 NotificationStackScrollLayout.initView：
     * mPaddingBetweenElements = max(0, notification_divider_height)。
     */
    static int paddingBetweenElements(Context c) {
        return Math.max(0, dimen(c, "notification_divider_height", 8f));
    }

    /** 模板外侧通知内容左 margin：notification_content_margin_start。 */
    static int contentMarginStart(Context c) {
        return dimen(c, "notification_content_margin_start", 0f);
    }

    /** 模板外侧通知内容右 margin：notification_content_margin_end。 */
    static int contentMarginEnd(Context c) {
        return dimen(c, "notification_content_margin_end", 16f);
    }

    /** 通知列表所在 shade 内容列的横向 margin。 */
    static int shadeContentMarginH(Context c) {
        return dimen(c, "notification_shade_content_margin_horizontal", 16f);
    }

    /** Native NSSL.mMinimumPaddings / mSidePaddings (notification_side_paddings). */
    static int notificationSidePadding(Context c) {
        return Math.max(0, dimen(c, "notification_side_paddings", 14f));
    }

    /** 子通知容器内最小间距。 */
    static int minSpacingChildren(Context c) {
        return dimen(c, "notification_minimum_spacing_between_children", 0.5f);
    }

    /** 相邻通知的 z 距离。 */
    static int zDistance(Context c) {
        return dimen(c, "z_distance_between_notifications", 0.5f);
    }

    static int bundleGapHeight(Context c) {
        return Math.max(0, dimen(c, "bundle_divider_height", 2f));
    }

    static int bundleExpandedGapHeight(Context c) {
        return Math.max(0, dimen(c, "bundle_expanded_divider_height", 6f));
    }

    static boolean clipNotificationScrollToTop(Context c) {
        try {
            Resources res = c.getResources();
            int id = res.getIdentifier("config_clipNotificationScrollToTop", "bool", SYSTEMUI_PKG);
            if (id != 0) return res.getBoolean(id);
        } catch (RuntimeException ignored) { }
        return true; // value on target firmware
    }

    // NotificationChildrenContainer.initDimens$3 / MIUI injector spacing.
    static int groupChildPadding(Context c) {
        return Math.max(0, dimen(c, "notification_children_padding", 4f));
    }

    static int bundleChildDivider(Context c) {
        return Math.max(0, dimen(c, "bundle_children_container_divider_height", 2f));
    }

    static int groupCollapsedHeaderMargin(Context c) {
        return Math.max(0, dimen(c, "notification_children_container_margin_top_miui", 0f));
    }

    static int groupExpandedHeaderMargin(Context c) {
        return Math.max(0, dimen(c, "notification_children_container_top_padding_miui", 13f));
    }

    /** Native getGroupHeaderHeight adds these two paddings to the header measurement. */
    static int groupHeaderTopPadding(Context c) {
        return Math.max(0, dimen(c, "notification_group_header_top_padding_miui", 16f));
    }

    static int groupHeaderBottomPadding(Context c) {
        return Math.max(0, dimen(c, "notification_group_header_bottom_padding_miui", 4f));
    }

    static int groupCollapsedBottomPadding(Context c) {
        return Math.max(0, dimen(c, "notification_children_collapsed_bottom_padding_miui", 26f));
    }

    // ---- notification_group_template_part_app_icon (round 76) ----
    static int groupAppIconSize(Context c) {
        return Math.max(1, dimen(c, "notification_app_icon_size", 38f));
    }

    static int groupAppIconMargin(Context c) {
        return Math.max(0, dimen(c, "notification_app_icon_margin", 15f));
    }

    // ---- NotificationChildrenContainerInjectorImpl.mGroupNumberFl ----
    static int groupNumberFrameSize(Context c) {
        return Math.max(1, dimen(c, "notification_group_number_fl_size", 34f));
    }

    /** Native resource is -11dp: the 34dp frame overlaps the 38dp app icon. */
    static int groupNumberMarginEnd(Context c) {
        return dimen(c, "notification_group_number_fl_margin_end", -11f);
    }

    static int groupNumberMarginTop(Context c) {
        return dimen(c, "notification_group_number_fl_margin_top", -11f);
    }

    static int groupNumberSize(Context c) {
        return Math.max(1, dimen(c, "notification_group_number_size", 18f));
    }

    static int groupNumberTextSize(Context c) {
        return Math.max(1, dimen(c, "notification_group_number_text_size", 12f));
    }

    static int groupNumberTextPaddingTop(Context c) {
        return dimen(c, "notification_group_number_text_padding_top", 1f);
    }

    static int groupNumberBgColor(Context c) {
        return color(c, "miui_group_number_bg_color", 0xF2EEEEEE);
    }

    static int groupNumberTextColor(Context c) {
        return color(c, "miui_group_number_text_color", 0x99000000);
    }

    static int groupNumberShadowElevation(Context c) {
        return Math.max(0, dimen(c, "notification_group_number_shadow_elevation", 6f));
    }
}

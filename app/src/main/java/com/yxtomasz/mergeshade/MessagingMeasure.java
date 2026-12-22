package com.yxtomasz.mergeshade;

import android.content.Context;
import android.content.res.Resources;
import android.view.View;

/**
 * 2025 messaging（framework 平台模板）的测量上界，复制自原生：
 *  - contracted：NotificationContentView.onMeasure 的 `mSmallHeight`（AT_MOST）
 *      ExpandableNotificationRow.initDimens/updateLimits →
 *      showGoogleStyle ? notification_2025_min_height : notification_min_height；
 *  - expanded：`mNotificationMaxHeight` = notification_max_height。
 *  - actions 可见时：NotificationMessagingTemplateViewWrapper.getMinLayoutHeight() →
 *      notification_messaging_actions_min_height。
 */
final class MessagingMeasure {
    private MessagingMeasure() {
    }

    static boolean isMessagingTemplate(View v) {
        if (v == null) return false;
        Object tag = v.getTag();
        if (tag == null) return false;
        String s = String.valueOf(tag);
        // 2025 media 模板（tag "media" / "bigMediaNarrow"）同样带 match_parent 列，需要同一套限高。
        return s.contains("messaging")
                || s.toLowerCase(java.util.Locale.ROOT).contains("media");
    }

    private static Resources res(Context c) {
        return c.getResources();
    }

    private static int dimen(Context c, String name, int fallbackDp) {
        try {
            int id = res(c).getIdentifier(name, "dimen", "com.android.systemui");
            if (id != 0) return res(c).getDimensionPixelSize(id);
        } catch (Throwable ignored) {
        }
        return Math.round(fallbackDp * c.getResources().getDisplayMetrics().density);
    }

    /** 原 ExpandableNotificationRow.initDimens：mMaxSmallHeight。 */
    static int smallHeight(Context c) {
        if (showGoogleStyle(c)) return dimen(c, "notification_2025_min_height", 72);
        return dimen(c, "notification_min_height", 106);
    }

    /** 原 NotificationContentView.mNotificationMaxHeight = notification_max_height。 */
    static int expandedMaxHeight(Context c) {
        return dimen(c, "notification_max_height", 358);
    }

    static int minHeightWithActions(Context c) {
        return dimen(c, "notification_messaging_actions_min_height", 0);
    }

    private static boolean showGoogleStyle(Context c) {
        try {
            Class<?> cls = Class.forName(
                    "com.miui.systemui.notification.NotificationSettingsHelper",
                    false, c.getClassLoader());
            java.lang.reflect.Method m = cls.getDeclaredMethod("showGoogleStyle");
            m.setAccessible(true);
            Object r = m.invoke(null);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            return false;
        }
    }
}

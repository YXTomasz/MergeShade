package com.yxtomasz.mergeshade;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.RemoteViews;

/** Shared native-style application of app RemoteViews for list and modal copies. */
final class CustomViewNotificationContent {
    private CustomViewNotificationContent() { }

    /** Mirrors MiuiBaseNotifUtil.isCustomViewNotification(Notification). */
    static boolean isCustomViewNotification(DataStore.Item item) {
        return item != null && (item.contentView != null || item.bigContentView != null);
    }

    /**
     * Applies the app's RemoteViews and adds the native
     * MiuiNotificationCustomViewWrapper outer margin.
     *
     * @param big false: contentView (fallback bigContentView for list rows);
     *            true: bigContentView only.
     */
    static View build(Context context, DataStore.Item item, boolean big) {
        try {
            if (item == null) return null;
            RemoteViews rv = big ? item.bigContentView : item.contentView;
            if (rv == null && !big) rv = item.bigContentView;
            if (rv == null) return null;
            Context sysui = MiGlassCardPort.systemUiPackageContext(context);
            FrameLayout parent = new FrameLayout(sysui);
            View applied = rv.apply(sysui, parent);
            int margin = customViewMargin(item, sysui);
            if (margin <= 0) return applied;
            FrameLayout spaced = new FrameLayout(sysui);
            spaced.setPadding(margin, margin, margin, margin);
            spaced.addView(applied, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            return spaced;
        } catch (Throwable t) {
            android.util.Log.w(MergeShadeModule.TAG, "custom RemoteViews apply failed", t);
            return null;
        }
    }

    /** Mirrors MiuiNotificationCustomViewWrapper.getCustomViewMargin(). */
    static int customViewMargin(DataStore.Item item, Context sysui) {
        try {
            Notification n = item == null || item.sbn == null
                    ? null : item.sbn.getNotification();
            Bundle extras = n == null ? null : n.extras;
            if (extras != null && extras.getBoolean("miui.customHideBorder", false)) return 0;
            if (isHighPriorityCustomViewWhitelisted(item == null ? null : item.pkg)) return 0;
            int id = sysui.getResources().getIdentifier(
                    "notification_custom_view_margin", "dimen", "com.android.systemui");
            return id == 0 ? 0 : sysui.getResources().getDimensionPixelSize(id);
        } catch (Throwable t) {
            android.util.Log.w(MergeShadeModule.TAG, "custom view margin unavailable", t);
            return 0;
        }
    }

    private static boolean isHighPriorityCustomViewWhitelisted(String pkg) {
        if (pkg == null) return false;
        try {
            ClassLoader loader = MergeShadeModule.systemUiLoader();
            if (loader == null) return false;
            Class<?> type = Class.forName(
                    "com.android.systemui.statusbar.notification.policy.HighPriorityNotificationHelper",
                    false, loader);
            Object instance = type.getField("instance").get(null);
            if (instance == null) return false;
            Object lazy = type.getField("whitelist$delegate").get(instance);
            Object map = lazy == null ? null : lazy.getClass().getMethod("getValue").invoke(lazy);
            return map instanceof java.util.Map && ((java.util.Map<?, ?>) map).containsKey(pkg);
        } catch (Throwable t) {
            return false;
        }
    }
}

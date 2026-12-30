package com.yxtomasz.mergeshade;

import android.content.Context;
import android.os.SystemClock;

import org.json.JSONObject;

import java.lang.reflect.Field;

/**
 * Runtime gate shared by the SystemUI and system_server hooks.
 *
 * <p>The user setting lives in the module app's data directory. Both target
 * processes read it through the existing provider, with a short cache so a
 * notification pipeline callback does not perform a binder call every time.
 * If the provider cannot be read, the safe default (enabled) wins.</p>
 */
final class SystemNotificationCollectionPolicy {
    private static final long REFRESH_MS = 1000L;
    private static volatile boolean blocking = true;
    private static volatile long checkedAt;

    private SystemNotificationCollectionPolicy() {
    }

    static boolean isBlocking(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (checkedAt != 0L && now - checkedAt < REFRESH_MS) return blocking;
        synchronized (SystemNotificationCollectionPolicy.class) {
            now = SystemClock.elapsedRealtime();
            if (checkedAt != 0L && now - checkedAt < REFRESH_MS) return blocking;
            if (context != null) {
                JSONObject config = ConfigBridge.fetch(context);
                if (config != null) {
                    blocking = config.optBoolean(
                            ConfigStore.KEY_DISABLE_SYSTEM_NOTIFICATION_COLLECTION, true);
                }
            }
            checkedAt = now;
            return blocking;
        }
    }

    /** FoldCoordinator$foldFilter$1 -> this$0 (FoldCoordinator) -> context. */
    static Context foldCoordinatorContext(Object foldFilter) {
        Object coordinator = readField(foldFilter, "this$0");
        Object context = readField(coordinator, "context");
        return context instanceof Context ? (Context) context : null;
    }

    /** GroupHelper -> mContext (system_server context). */
    static Context groupHelperContext(Object groupHelper) {
        Object context = readField(groupHelper, "mContext");
        return context instanceof Context ? (Context) context : null;
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        try {
            Class<?> type = target.getClass();
            while (type != null) {
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field.get(target);
                } catch (NoSuchFieldException ignored) {
                    type = type.getSuperclass();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return null;
    }
}

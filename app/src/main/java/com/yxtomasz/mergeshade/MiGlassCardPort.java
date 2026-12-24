package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * Experimental row-glass adapter for the module-owned NotificationBackgroundView clones.
 *
 * <p>The native NotificationRowGlassEffect requires a real ExpandableNotificationRow and
 * writes to that row's background. Passing our clone there would modify the original
 * notification center. This port instead replays the verified native calls on the cloned
 * NotificationBackgroundView: transparent custom background, element blend, the normal
 * 42-float glass array and material type 1. Only this host's view is touched.</p>
 */
final class MiGlassCardPort {
    private static final String TAG = MergeShadeModule.TAG;
    private static final int TYPE_GLASS = 1;
    private static final WeakHashMap<View, Boolean> ACTIVE = new WeakHashMap<>();
    private static final WeakHashMap<View, Drawable> ORIGINAL_BACKGROUND = new WeakHashMap<>();
    private static final WeakHashMap<View, int[]> LAST_SDF = new WeakHashMap<>();
    private static boolean loggedUnavailable;

    private MiGlassCardPort() { }

    static boolean isActive(View wrapper) {
        return wrapper != null && ACTIVE.containsKey(wrapper);
    }

    /** Apply the normal-row GLASS recipe to the cloned native background. */
    static boolean apply(NativeRowBackgroundPort wrapper) {
        if (wrapper == null || wrapper.background == null) return false;
        View background = wrapper.background;
        if (ACTIVE.containsKey(wrapper)) return true;
        Context context = background.getContext();
        try {
            ClassLoader loader = background.getClass().getClassLoader();
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            // Save the pre-glass drawable so non-GLASS cleanup can restore the ordinary card.
            Object original = field(background, "mBackground");
            if (original instanceof Drawable) ORIGINAL_BACKGROUND.put(wrapper, (Drawable) original);

            // Mirrors NotificationRowGlassEffect -> NotificationRowBlurEffect.apply():
            // clear material, set transparent background, element blend.
            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, 0, background);
            int transparentId = resource(context, "notification_heads_up_transparent_bg", "drawable", 0x7f08184c);
            Drawable transparent = context.getResources().getDrawable(transparentId, context.getTheme());
            background.getClass().getMethod("setCustomBackground", Drawable.class)
                    .invoke(background, transparent);

            int color1 = resourceId(context, "notification_element_blend_shade_color_1", "color", 0x7f060bc6);
            int color2 = resourceId(context, "notification_element_blend_shade_color_2", "color", 0x7f060bc7);
            int mode1 = resourceId(context, "notification_element_blend_shade_mode_1", "integer", 0x7f0c011c);
            int mode2 = resourceId(context, "notification_element_blend_shade_mode_2", "integer", 0x7f0c011d);
            Class<?> util = Class.forName(
                    "com.android.systemui.statusbar.notification.utils.NotificationUtil", false, loader);
            Method blend = util.getMethod("applyElementViewBlend", Context.class, View.class,
                    boolean.class, int.class, int.class, int.class, int.class, boolean.class);
            blend.invoke(null, context, background, false,
                    context.getColor(color1), context.getResources().getInteger(mode1),
                    context.getColor(color2), context.getResources().getInteger(mode2), false);

            float[] params = normalGlassParams(context, loader);
            if (params == null) throw new IllegalStateException("notification_glass_params_normal unavailable");
            invokeStatic(glass, "setMiGlassCompat", new Class<?>[]{View.class, float[].class},
                    background, params);
            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, TYPE_GLASS, background);
            ACTIVE.put(wrapper, Boolean.TRUE);
            LAST_SDF.remove(background);
            Log.i(TAG, "MiGlass card apply: view=" + background.getClass().getSimpleName()
                    + " width=" + background.getWidth() + " height=" + background.getHeight()
                    + " params=" + params.length);
            return true;
        } catch (Throwable t) {
            ACTIVE.remove(wrapper);
            Log.w(TAG, "MiGlass card apply unavailable", t);
            try {
                clear(wrapper);
            } catch (Throwable ignored) { }
            return false;
        }
    }

    /** Feed the current animated card height to MiGlass (native uses actualHeight). */
    static void updateHeight(NativeRowBackgroundPort wrapper, int actualHeight) {
        if (wrapper == null || wrapper.background == null || !ACTIVE.containsKey(wrapper)) return;
        View background = wrapper.background;
        int width = background.getWidth();
        if (width <= 0 || actualHeight <= 0) return;
        int[] previous = LAST_SDF.get(background);
        if (previous != null && previous[0] == width && previous[1] == actualHeight) return;
        try {
            ClassLoader loader = background.getClass().getClassLoader();
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            invokeStatic(glass, "setMiGlassSdfMaxSizeCompat",
                    new Class<?>[]{View.class, float.class, float.class},
                    background, (float) width, (float) actualHeight);
            LAST_SDF.put(background, new int[]{width, actualHeight});
            Log.i(TAG, "MiGlass card SDF w=" + width + " h=" + actualHeight
                    + " bg=" + background.getWidth() + "x" + background.getHeight()
                    + " wrapper=" + wrapper.getWidth() + "x" + wrapper.getHeight());
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass card SDF update unavailable", t);
        }
    }

    /** Native NotificationRowGlassEffect.clear order, then restore the saved drawable. */
    static void clear(NativeRowBackgroundPort wrapper) {
        if (wrapper == null || wrapper.background == null) return;
        View background = wrapper.background;
        try {
            ClassLoader loader = background.getClass().getClassLoader();
            Class<?> blur = Class.forName("com.miui.systemui.util.MiBlurCompat", false, loader);
            invokeStatic(blur, "setMiViewBlurModeCompat",
                    new Class<?>[]{int.class, View.class}, 0, background);
            invokeStatic(blur, "clearMiBackgroundBlendColorCompat",
                    new Class<?>[]{View.class}, background);
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            invokeStatic(glass, "setMiGlassCompat", new Class<?>[]{View.class, float[].class},
                    background, new float[42]);
            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, 0, background);
            Drawable original = ORIGINAL_BACKGROUND.remove(wrapper);
            if (original != null) {
                background.getClass().getMethod("setCustomBackground", Drawable.class)
                        .invoke(background, original);
            }
            ACTIVE.remove(wrapper);
            LAST_SDF.remove(background);
            Log.i(TAG, "MiGlass card clear");
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass card clear unavailable", t);
        }
    }

    private static float[] normalGlassParams(Context context, ClassLoader loader) throws Exception {
        int id = resource(context, "notification_glass_params_normal", "array", 0x7f0300ce);
        String[] values = context.getResources().getStringArray(id);
        if (values == null || values.length != 42) return null;
        float[] result = new float[values.length];
        for (int i = 0; i < values.length; i++) result[i] = Float.parseFloat(values[i]);
        return result;
    }

    private static int resourceId(Context context, String name, String type, int fallback) {
        int id = context.getResources().getIdentifier(name, type, "com.android.systemui");
        return id != 0 ? id : fallback;
    }

    private static int resource(Context context, String name, String type, int fallback) {
        return resourceId(context, name, type, fallback);
    }

    private static void invokeStatic(Class<?> type, String method, Class<?>[] parameterTypes,
                                     Object... args) throws Exception {
        type.getMethod(method, parameterTypes).invoke(null, args);
    }

    private static Object field(Object target, String name) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) { }
        }
        return null;
    }
}

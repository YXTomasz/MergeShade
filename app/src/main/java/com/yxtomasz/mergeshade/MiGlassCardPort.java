package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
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
    private static final WeakHashMap<View, Boolean> MODAL_ACTIVE = new WeakHashMap<>();
    private static final WeakHashMap<View, Drawable> MODAL_ORIGINAL = new WeakHashMap<>();
    private static final WeakHashMap<View, int[]> MODAL_LAST_SDF = new WeakHashMap<>();
    private static boolean loggedUnavailable;
    private static volatile ClassLoader sysuiLoader;
    private static volatile Context sysuiContext;
    private static final java.util.HashMap<View, ModalShadeState> MODAL_SHADES =
            new java.util.HashMap<>();

    private static final class ModalShadeState {
        final View shade;
        final View root;
        final float maxScale;
        final Class<?> blur;

        ModalShadeState(View shade, View root, float maxScale, Class<?> blur) {
            this.shade = shade;
            this.root = root;
            this.maxScale = maxScale;
            this.blur = blur;
        }
    }

    private MiGlassCardPort() { }

    static boolean isActive(View wrapper) {
        return wrapper != null && ACTIVE.containsKey(wrapper);
    }

    static boolean isModalActive(View row) {
        return row != null && MODAL_ACTIVE.containsKey(row);
    }

    /** SystemUI resource context for ModalNotificationRow so native outline dimens resolve. */
    static Context modalContext(Context fallback) {
        return sysuiContext != null ? sysuiContext : fallback;
    }

    static void logBlurEnvironment(View start, String label) {
        try {
            View v = start;
            while (v != null) {
                String mode = "?", radius = "?", scale = "?";
                try {
                    mode = String.valueOf(v.getClass()
                            .getMethod("getMiBackgroundBlurMode").invoke(v));
                    radius = String.valueOf(v.getClass()
                            .getMethod("getMiBackgroundBlurRadius").invoke(v));
                    scale = String.valueOf(v.getClass()
                            .getMethod("getMiBackgroundBlurScaleRatio").invoke(v));
                } catch (Throwable ignored) { }
                Log.i(TAG, label + " view=" + v.getClass().getSimpleName()
                        + " size=" + v.getWidth() + "x" + v.getHeight()
                        + " bgMode=" + mode + " bgRadius=" + radius + " bgScale=" + scale);
                android.view.ViewParent parent = v.getParent();
                v = parent instanceof View ? (View) parent : null;
            }
        } catch (Throwable t) {
            Log.w(TAG, "blur environment probe unavailable", t);
        }
    }

    /** Copy the notification-window root blur ratio/radius so list→modal glass does not jump. */
    static boolean copyBlurEnvironment(View source, View target) {
        if (source == null || target == null) return false;
        try {
            Class<?> sourceType = source.getClass();
            int mode = ((Number) sourceType.getMethod("getMiBackgroundBlurMode")
                    .invoke(source)).intValue();
            int radius = ((Number) sourceType.getMethod("getMiBackgroundBlurRadius")
                    .invoke(source)).intValue();
            float scale = ((Number) sourceType.getMethod("getMiBackgroundBlurScaleRatio")
                    .invoke(source)).floatValue();
            ClassLoader loader = sysuiLoader != null
                    ? sysuiLoader : target.getContext().getClassLoader();
            Class<?> blur = Class.forName("com.miui.systemui.util.MiBlurCompat", false, loader);
            invokeStatic(blur, "setMiBackgroundBlurModeCompat",
                    new Class<?>[]{int.class, View.class}, mode, target);
            invokeStatic(blur, "setMiBackgroundBlurRadiusCompat",
                    new Class<?>[]{int.class, View.class}, radius, target);
            invokeStatic(blur, "setMiBackgroundBlurScaleRatioCompat",
                    new Class<?>[]{float.class, View.class}, scale, target);
            Log.i(TAG, "MiGlass modal matched list blur env mode=" + mode
                    + " radius=" + radius + " scale=" + scale);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass modal blur environment copy unavailable", t);
            return false;
        }
    }

    /**
     * Port of ModalControllerImpl's window setup: a modal is its own window, so
     * the notification-row glass material needs the native pass-window blur /
     * container blur enabled on that window root. Without it MiGlass leaves the
     * transparent background drawable visually empty.
     */
    static boolean applyModalWindowBlur(View root) {
        if (root == null) return false;
        Context context = sysuiContext != null ? sysuiContext : root.getContext();
        try {
            ClassLoader loader = sysuiLoader != null ? sysuiLoader : context.getClassLoader();
            Class<?> blurUtil = Class.forName(
                    "com.miui.systemui.notification.MiuiBaseNotifUtil", false, loader);
            boolean enabled = Boolean.TRUE.equals(blurUtil.getMethod(
                    "isBackgroundBlurOpened", Context.class).invoke(null, context));
            Class<?> blur = Class.forName("com.miui.systemui.util.MiBlurCompat", false, loader);
            if (enabled) {
                int radius = context.getResources().getDimensionPixelSize(resourceId(
                        context, "modal_glass_blur_max_radius", "dimen", 0x7f071340));
                Class<?> util = Class.forName(
                        "com.android.systemui.statusbar.notification.utils.NotificationUtil",
                        false, loader);
                Method apply = util.getMethod("applyContainerViewBlur", Context.class, View.class,
                        int.class, int.class, boolean.class);
                apply.invoke(null, context, root, radius, radius, false);
                Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
                int small = context.getResources().getDimensionPixelSize(resourceId(
                        context, "notification_glass_small_blur_max_radius", "dimen", 0x7f0714f6));
                int big = context.getResources().getDimensionPixelSize(resourceId(
                        context, "notification_glass_big_blur_max_radius", "dimen", 0x7f0714f5));
                invokeStatic(glass, "setMiGlassBlurRadius",
                        new Class<?>[]{View.class, int.class, int.class}, root, small, big);
            } else {
                invokeStatic(blur, "setMiBackgroundBlurModeCompat",
                        new Class<?>[]{int.class, View.class}, 0, root);
                invokeStatic(blur, "setMiBackgroundBlurRadiusCompat",
                        new Class<?>[]{int.class, View.class}, 0, root);
                invokeStatic(blur, "setPassWindowBlurEnabledCompat",
                        new Class<?>[]{View.class, boolean.class}, root, false);
                Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
                invokeStatic(glass, "setMiGlassBlurRadius",
                        new Class<?>[]{View.class, int.class, int.class}, root, 0, 0);
            }
            return enabled;
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass modal window blur setup unavailable", t);
            return false;
        }
    }

    /**
     * Native miui_modal_window has a full-size shade_background View behind
     * ModalWindowView. ModalWindowManager.setBlurRatio(1, true) drives that
     * view's blur mode / blend colors / alpha. Recreate that final state for
     * our frameLayer so the glass card sits over the matching bright backdrop
     * rather than a darker raw window blur.
     */
    static View addModalWindowShade(View windowRoot, android.view.ViewGroup frameLayer) {
        if (windowRoot == null || frameLayer == null) return null;
        Context context = sysuiContext != null ? sysuiContext : windowRoot.getContext();
        try {
            View shade = new View(context);
            shade.setFocusable(false);
            shade.setClickable(false);
            shade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            try {
                shade.getClass().getMethod("setForceHasOverlappingRendering", boolean.class)
                        .invoke(shade, false);
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
            shade.setAlpha(0f);
            ((android.view.ViewGroup) windowRoot).addView(shade, 0,
                    new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            ClassLoader loader = sysuiLoader != null ? sysuiLoader : context.getClassLoader();
            Class<?> blur = Class.forName("com.miui.systemui.util.MiBlurCompat", false, loader);
            invokeStatic(blur, "setMiViewBlurModeCompat",
                    new Class<?>[]{int.class, View.class}, 0, shade);
            // Native BlurUtilsExt picks the _bionics array when the active
            // notification material is GLASS (0x7f030128), the normal array
            // otherwise. Our modal only adds this shade for glass rows.
            int colorsId = resourceId(context, "window_background_blend_colors_bionics",
                    "array", 0x7f030128);
            int[] colors = context.getResources().getIntArray(colorsId);
            if (colors != null) {
                Method setBlend = blur.getMethod("setMiBackgroundBlendColors",
                        View.class, int[].class, float.class);
                setBlend.invoke(null, shade, colors, 1f);
            }
            float maxScale = 1f;
            try {
                java.lang.reflect.Field f = blur.getDeclaredField("MAX_SCALE_RADIUS");
                f.setAccessible(true);
                maxScale = f.getFloat(null);
            } catch (ReflectiveOperationException ignored) { }
            Method scale = blur.getMethod("setMiBackgroundBlurScaleRatioCompat",
                    float.class, View.class);
            scale.invoke(null, 0f, windowRoot);
            MODAL_SHADES.put(frameLayer, new ModalShadeState(shade, windowRoot, maxScale, blur));
            Log.i(TAG, "MiGlass modal shade added colors="
                    + (colors == null ? "null" : colors.length) + " maxScale=" + maxScale);
            return shade;
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass modal shade unavailable", t);
            return null;
        }
    }

    /** Animate the native modal's shade/backdrop ratio together with enter/exit progress. */
    static void setModalWindowBlurRatio(View frameLayer, float ratio) {
        if (frameLayer == null) return;
        ModalShadeState state = MODAL_SHADES.get(frameLayer);
        if (state == null) return;
        ratio = Math.max(0f, Math.min(1f, ratio));
        try {
            invokeStatic(state.blur, "setMiViewBlurModeCompat",
                    new Class<?>[]{int.class, View.class}, ratio > 0f ? 1 : 0, state.shade);
            state.shade.setAlpha(ratio);
            invokeStatic(state.blur, "setMiBackgroundBlurScaleRatioCompat",
                    new Class<?>[]{float.class, View.class}, state.maxScale * ratio, state.root);
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass modal blur ratio update failed", t);
        }
    }

    static void removeModalWindowShade(View frameLayer) {
        if (frameLayer != null) MODAL_SHADES.remove(frameLayer);
    }

    /** Native expandedParamsUpdating/groupExpansionChanging pass true to setRoundRect. */
    static void setOutlineAnimating(NativeRowBackgroundPort wrapper, boolean animating) {
        if (wrapper == null || wrapper.background == null) return;
        View background = wrapper.background;
        try {
            ClassLoader loader = background.getClass().getClassLoader();
            Class<?> util = Class.forName(
                    "com.android.systemui.statusbar.notification.utils.NotificationUtil",
                    false, loader);
            Method setRoundRect = util.getMethod("setRoundRect",
                    View.class, boolean.class, boolean.class);
            setRoundRect.invoke(null, background, animating, false);
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass outline animating update unavailable", t);
        }
    }

    /** Apply the normal-row GLASS recipe to the cloned native background. */
    static boolean apply(NativeRowBackgroundPort wrapper) {
        if (wrapper == null || wrapper.background == null) return false;
        View background = wrapper.background;
        rememberSystemUiLoader(background.getClass().getClassLoader());
        rememberSystemUiContext(background.getContext());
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

    /**
     * Apply the same normal-row GLASS recipe directly to a modal
     * ModalNotificationRow. Modal rows cannot be wrapped in the cloned
     * NotificationBackgroundView (ModalWindowViewPort needs the row itself),
     * so the row keeps a transparent rounded 24dp outline and MiGlass draws
     * the normal native material over it.
     */
    static boolean applyToModalRow(View row) {
        if (row == null) return false;
        if (MODAL_ACTIVE.containsKey(row)) return true;
        Context context = row.getContext();
        Context nativeContext = sysuiContext != null ? sysuiContext : context;
        try {
            ClassLoader loader = sysuiLoader != null ? sysuiLoader : context.getClassLoader();
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            Drawable original = row.getBackground();
            MODAL_ORIGINAL.put(row, original);
            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, 0, row);
            GradientDrawable transparent = new GradientDrawable();
            transparent.setShape(GradientDrawable.RECTANGLE);
            transparent.setColor(0);
            transparent.setCornerRadius(24f * nativeContext.getResources().getDisplayMetrics().density);
            row.setBackground(transparent);
            row.setClipToOutline(true);

            int color1 = resourceId(nativeContext, "notification_element_blend_shade_color_1", "color", 0x7f060bc6);
            int color2 = resourceId(nativeContext, "notification_element_blend_shade_color_2", "color", 0x7f060bc7);
            int mode1 = resourceId(nativeContext, "notification_element_blend_shade_mode_1", "integer", 0x7f0c011c);
            int mode2 = resourceId(nativeContext, "notification_element_blend_shade_mode_2", "integer", 0x7f0c011d);
            Class<?> util = Class.forName(
                    "com.android.systemui.statusbar.notification.utils.NotificationUtil", false, loader);
            Method blend = util.getMethod("applyElementViewBlend", Context.class, View.class,
                    boolean.class, int.class, int.class, int.class, int.class, boolean.class);
            blend.invoke(null, nativeContext, row, false,
                    nativeContext.getColor(color1), nativeContext.getResources().getInteger(mode1),
                    nativeContext.getColor(color2), nativeContext.getResources().getInteger(mode2), false);
            float[] params = normalGlassParams(nativeContext, loader);
            if (params == null) throw new IllegalStateException("notification_glass_params_normal unavailable");
            invokeStatic(glass, "setMiGlassCompat", new Class<?>[]{View.class, float[].class}, row, params);
            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, TYPE_GLASS, row);
            MODAL_ACTIVE.put(row, Boolean.TRUE);
            updateModalHeight(row, row.getWidth(), row.getHeight());
            Log.i(TAG, "MiGlass modal apply: class=" + row.getClass().getSimpleName()
                    + " width=" + row.getWidth() + " height=" + row.getHeight()
                    + " params=" + params.length);
            return true;
        } catch (Throwable t) {
            MODAL_ACTIVE.remove(row);
            Log.w(TAG, "MiGlass modal apply unavailable", t);
            Drawable original = MODAL_ORIGINAL.remove(row);
            if (original != null) {
                try { row.setBackground(original); row.setClipToOutline(false); } catch (Throwable ignored) { }
            }
            return false;
        }
    }

    static void updateModalHeight(View row, int width, int height) {
        if (row == null || !MODAL_ACTIVE.containsKey(row) || width <= 0 || height <= 0) return;
        int[] previous = MODAL_LAST_SDF.get(row);
        if (previous != null && previous[0] == width && previous[1] == height) return;
        try {
            ClassLoader loader = sysuiLoader != null ? sysuiLoader : row.getClass().getClassLoader();
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            invokeStatic(glass, "setMiGlassSdfMaxSizeCompat",
                    new Class<?>[]{View.class, float.class, float.class},
                    row, (float) width, (float) height);
            MODAL_LAST_SDF.put(row, new int[]{width, height});
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass modal SDF update unavailable", t);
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

    private static void rememberSystemUiLoader(ClassLoader loader) {
        if (sysuiLoader == null && loader != null) sysuiLoader = loader;
    }

    private static void rememberSystemUiContext(Context context) {
        if (sysuiContext == null && context != null) sysuiContext = context;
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

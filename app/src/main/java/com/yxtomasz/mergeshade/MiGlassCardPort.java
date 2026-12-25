package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.TextView;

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
    private static final WeakHashMap<View, Boolean> FIXED_ACTIVE = new WeakHashMap<>();
    private static final WeakHashMap<View, Drawable> FIXED_ORIGINAL = new WeakHashMap<>();
    private static final WeakHashMap<View, int[]> FIXED_LAST_SDF = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> MODAL_MENU_ACTIVE = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> MODAL_DIALOG_ACTIVE = new WeakHashMap<>();
    /** Exact GroupCollapseButtonGlassEffect.apply() array from SystemUI. */
    private static final float[] COLLAPSE_GLASS_PARAMS = new float[]{
            0.67f, 0.16f, 0.09f, 0f, 0.24f, 1.4f, -0.02f, 0.3f,
            0.6f, 1f, 0.03f, 1f, 1f, 1f, 0.1f, 0.2f, 0.3f, 1f, 1f,
            72f, 3.8f, 80f, 800f, 1.2f, 1f, -0.4f, 0.6f, -0.8f,
            1.4f, 0.7f, 0.8f, 1.15f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f
    };
    private static boolean loggedUnavailable;
    private static volatile ClassLoader sysuiLoader;
    private static volatile Context sysuiContext;
    private static volatile Context fixedGlassContext;
    private static final java.util.HashMap<View, ModalShadeState> MODAL_SHADES =
            new java.util.HashMap<>();

    private static final class ModalShadeState {
        final View shade;
        final View root;
        final float maxScale;
        final Class<?> blur;
        final int[] blendColors;
        final boolean blend;

        ModalShadeState(View shade, View root, float maxScale, Class<?> blur,
                int[] blendColors, boolean blend) {
            this.shade = shade;
            this.root = root;
            this.maxScale = maxScale;
            this.blur = blur;
            this.blendColors = blendColors;
            this.blend = blend;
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
            ClassLoader loader = sysuiLoader != null ? sysuiLoader
                    : MergeShadeModule.systemUiLoader();
            if (loader == null) loader = context.getClassLoader();
            Class<?> blur = Class.forName("com.miui.systemui.util.MiBlurCompat", false, loader);
            boolean blend = useModalBlendBlur(context, loader);
            if (!blend) {
                Log.i(TAG, "MiGlass modal window blur: blend blur unavailable");
                return false;
            }
            if (root.isAttachedToWindow()) {
                boolean pass = Boolean.TRUE.equals(blur.getMethod(
                        "getPassWindowBlurEnabledCompat", View.class).invoke(null, root));
                if (!pass) {
                    invokeStatic(blur, "setPassWindowBlurEnabledCompat",
                            new Class<?>[]{View.class, boolean.class}, root, true);
                    invokeStatic(blur, "setMiBackgroundBlurModeCompat",
                            new Class<?>[]{int.class, View.class}, 1, root);
                }
                // 原生 applyModalContainerBlur 的 blend 分支：通知栏窗口本身已被模糊；
                // 独立 modal 窗口必须把 NotificationShade 排除出自己的模糊采样，否则
                // 会把已模糊的结果再模糊一次而变暗。
                excludeNotificationShadeFromBlur(blur, root);
            }
            int radius = context.getResources().getDimensionPixelSize(resourceId(
                    context, "modal_glass_blur_max_radius", "dimen", 0x7f071340));
            invokeStatic(blur, "setMiBackgroundBlurRadiusCompat",
                    new Class<?>[]{int.class, View.class}, radius, root);
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            invokeStatic(glass, "setMiGlassBlurRadius",
                    new Class<?>[]{View.class, int.class, int.class}, root, radius, radius);
            Log.i(TAG, "MiGlass modal window blur applied (NotificationShade excluded) radius=" + radius);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass modal window blur setup unavailable", t);
            return false;
        }
    }

    /** Mirrors BlurUtilsExt.getUseBlendBlur(): !lowEnd && background blur opened. */
    private static boolean useModalBlendBlur(Context context, ClassLoader loader) {
        try {
            Class<?> configs = Class.forName("com.miui.utils.configs.MiuiConfigs", false, loader);
            if (Boolean.TRUE.equals(configs.getMethod("isLowEndDevice").invoke(null))) {
                return false;
            }
            Class<?> blur = Class.forName("com.miui.systemui.util.MiBlurCompat", false, loader);
            Object opened = blur.getMethod("getBackgroundBlurOpened", Context.class)
                    .invoke(null, context);
            return Boolean.TRUE.equals(opened);
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass modal blend blur detection unavailable", t);
            return false;
        }
    }

    /** Native BlurUtilsImpl -> MiBlurCompat.setMiBlurWinExcMethod(windowView, "NotificationShade"). */
    private static void excludeNotificationShadeFromBlur(Class<?> blur, View root) throws Exception {
        Object lazy = blur.getField("setMiBlurWinExcMethod$delegate").get(null);
        Object method = lazy.getClass().getMethod("getValue").invoke(lazy);
        if (method instanceof Method) {
            ((Method) method).invoke(root, "NotificationShade");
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
            MODAL_SHADES.put(frameLayer, new ModalShadeState(shade, windowRoot, maxScale, blur,
                colors, useModalBlendBlur(context, loader)));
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
        setModalWindowBlurRatio(frameLayer, ratio, false);
    }

    static void setModalWindowBlurRatio(View frameLayer, float ratio, boolean useMaxScale) {
        if (frameLayer == null) return;
        ModalShadeState state = MODAL_SHADES.get(frameLayer);
        if (state == null) return;
        ratio = Math.max(0f, Math.min(1f, ratio));
        try {
            invokeStatic(state.blur, "setMiViewBlurModeCompat",
                    new Class<?>[]{int.class, View.class}, ratio > 0f ? 1 : 0, state.shade);
            if (state.blend && state.blendColors != null) {
                invokeStatic(state.blur, "setMiBackgroundBlendColors",
                        new Class<?>[]{View.class, int[].class, float.class},
                        state.shade, state.blendColors, 1f);
            }
            // 用户明确不需要背景压暗：shade 不作为可见遮罩；只保留窗口
            // blur 环境与比例驱动（玻璃由 MiGlass 材质自身绘制）。
            state.shade.setAlpha(0f);
            float scale = useMaxScale ? state.maxScale : state.maxScale * ratio;
            invokeStatic(state.blur, "setMiBackgroundBlurScaleRatioCompat",
                    new Class<?>[]{float.class, View.class}, scale, state.root);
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

    /**
     * The native group-collapse button has its own glass effect
     * (GroupCollapseButtonGlassEffect), not the notification-card recipe.
     * Replay that exact sequence on a module-owned fixed button.
     */
    static boolean applyToCollapseButton(View button) {
        if (button == null || FIXED_ACTIVE.containsKey(button)) return button != null;
        Context context = button.getContext();
        Context nativeContext = sysuiContext != null ? sysuiContext : fixedGlassContext(context);
        try {
            ClassLoader loader = sysuiLoader != null ? sysuiLoader
                    : MergeShadeModule.systemUiLoader();
            if (loader == null) loader = context.getClassLoader();
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            rememberSystemUiLoader(loader);
            FIXED_ORIGINAL.put(button, button.getBackground());
            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, 0, button);
            int transparentId = resource(nativeContext, "notification_heads_up_transparent_bg",
                    "drawable", 0x7f08184c);
            Drawable transparent = nativeContext.getResources().getDrawable(
                    transparentId, nativeContext.getTheme());
            button.setBackground(transparent);

            int color1 = resourceId(nativeContext,
                    "collapse_group_notification_button_notification_center_color_1", "color", 0x7f0600a5);
            int color2 = resourceId(nativeContext,
                    "collapse_group_notification_button_notification_center_color_2", "color", 0x7f0600a6);
            int mode1 = resourceId(nativeContext,
                    "collapse_group_notification_button_mode_1", "integer", 0x7f0c002d);
            int mode2 = resourceId(nativeContext,
                    "collapse_group_notification_button_mode_2", "integer", 0x7f0c002e);
            Class<?> util = Class.forName(
                    "com.android.systemui.statusbar.notification.utils.NotificationUtil", false, loader);
            Method blend = util.getMethod("applyElementViewBlend", Context.class, View.class,
                    boolean.class, int.class, int.class, int.class, int.class, boolean.class);
            blend.invoke(null, nativeContext, button, false,
                    nativeContext.getColor(color1), nativeContext.getResources().getInteger(mode1),
                    nativeContext.getColor(color2), nativeContext.getResources().getInteger(mode2), false);

            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, 1, button);
            invokeStatic(glass, "setMiGlassCompat", new Class<?>[]{View.class, float[].class},
                    button, COLLAPSE_GLASS_PARAMS);
            FIXED_ACTIVE.put(button, Boolean.TRUE);
            updateFixedGlassSize(button, button.getWidth(), button.getHeight());
            button.addOnLayoutChangeListener((v, left, top, right, bottom,
                                             oldLeft, oldTop, oldRight, oldBottom) ->
                    updateFixedGlassSize(v, right - left, bottom - top));
            Log.i(TAG, "MiGlass collapse-button style apply: view="
                    + button.getClass().getSimpleName() + " width=" + button.getWidth()
                    + " height=" + button.getHeight());
            return true;
        } catch (Throwable t) {
            FIXED_ACTIVE.remove(button);
            Drawable original = FIXED_ORIGINAL.remove(button);
            if (original != null) {
                try { button.setBackground(original); } catch (Throwable ignored) { }
            }
            Log.w(TAG, "MiGlass collapse-button style apply unavailable", t);
            return false;
        }
    }

    private static void updateFixedGlassSize(View button, int width, int height) {
        if (button == null || !FIXED_ACTIVE.containsKey(button) || width <= 0 || height <= 0) return;
        int[] previous = FIXED_LAST_SDF.get(button);
        if (previous != null && previous[0] == width && previous[1] == height) return;
        try {
            ClassLoader loader = sysuiLoader != null ? sysuiLoader
                    : MergeShadeModule.systemUiLoader();
            if (loader == null) loader = button.getClass().getClassLoader();
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            invokeStatic(glass, "setMiGlassSdfMaxSizeCompat",
                    new Class<?>[]{View.class, float.class, float.class},
                    button, (float) width, (float) height);
            FIXED_LAST_SDF.put(button, new int[]{width, height});
            Log.i(TAG, "MiGlass collapse-button SDF w=" + width + " h=" + height);
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass collapse-button SDF update unavailable", t);
        }
    }

    /** Port of ModalMenuGlassEffect + ModalMenuBlurEffect for a modal menu chip icon. */
    static boolean applyToModalMenuItem(ImageView icon) {
        if (icon == null || MODAL_MENU_ACTIVE.containsKey(icon)) return icon != null;
        Context context = icon.getContext();
        try {
            ClassLoader loader = sysuiLoader != null ? sysuiLoader
                    : MergeShadeModule.systemUiLoader();
            if (loader == null) loader = context.getClassLoader();
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            rememberSystemUiLoader(loader);
            int bgId = resourceId(context, "miui_notification_menu_ic_bg_inactive_transparent",
                    "drawable", 0x7f0813ff);
            icon.setBackgroundResource(bgId);
            icon.setClipToOutline(true);
            icon.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    int min = Math.min(view.getWidth(), view.getHeight());
                    if (min > 0) outline.setOval(0, 0, min, min);
                }
            });
            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, 0, icon);
            Class<?> blur = Class.forName("com.miui.systemui.util.MiBlurCompat", false, loader);
            boolean blurOpened = Boolean.TRUE.equals(blur.getMethod(
                    "getBackgroundBlurOpened", Context.class).invoke(null, context));
            if (blurOpened) {
                invokeStatic(blur, "setMiViewBlurModeCompat",
                        new Class<?>[]{int.class, View.class}, 1, icon);
                invokeStatic(blur, "clearMiBackgroundBlendColorCompat",
                        new Class<?>[]{View.class}, icon);
                int color1 = context.getColor(resourceId(context,
                        "modal_dialog_button_light_color_1", "color", 0x7f060b62));
                int color2 = context.getColor(resourceId(context,
                        "modal_dialog_button_light_color_2", "color", 0x7f060b63));
                int mode1 = context.getResources().getInteger(resourceId(context,
                        "modal_dialog_button_mode_1", "integer", 0x7f0c00f4));
                int mode2 = context.getResources().getInteger(resourceId(context,
                        "modal_dialog_button_mode_2", "integer", 0x7f0c00f5));
                Method setBlend = blur.getMethod("setMiBackgroundBlendColors$default",
                        View.class, int[].class);
                setBlend.invoke(null, icon, new int[]{color1, mode1, color2, mode2});
            }
            invokeStatic(glass, "setMiGlassCompat",
                    new Class<?>[]{View.class, float[].class}, icon, COLLAPSE_GLASS_PARAMS);
            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, 1, icon);
            MODAL_MENU_ACTIVE.put(icon, Boolean.TRUE);
            Log.i(TAG, "MiGlass modal menu chip apply: width=" + icon.getWidth()
                    + " height=" + icon.getHeight() + " blur=" + blurOpened);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass modal menu chip apply unavailable", t);
            return false;
        }
    }

    /** Port of ModalDialogGlassEffect for the modal's secondary confirm dialog. */
    static boolean applyToModalDialog(View dialog) {
        if (dialog == null || MODAL_DIALOG_ACTIVE.containsKey(dialog)) return dialog != null;
        Context context = dialog.getContext();
        Drawable originalBackground = dialog.getBackground();
        int confirmId = resourceId(context, "modal_dialog_positive_button",
                "id", 0x7f0b07ad);
        TextView positive = dialog.findViewById(confirmId);
        Drawable originalPositive = positive == null ? null : positive.getBackground();
        try {
            ClassLoader loader = sysuiLoader != null ? sysuiLoader
                    : MergeShadeModule.systemUiLoader();
            if (loader == null) loader = context.getClassLoader();
            Class<?> glass = Class.forName("com.miui.systemui.util.MiGlassCompat", false, loader);
            rememberSystemUiLoader(loader);
            int blur = context.getResources().getDimensionPixelSize(resourceId(context,
                    "modal_glass_blur_max_radius", "dimen", 0x7f071340));
            dialog.setBackground(null);
            int color1 = context.getColor(resourceId(context,
                    "notification_element_blend_shade_color_1", "color", 0x7f060bc6));
            int color2 = context.getColor(resourceId(context,
                    "notification_element_blend_shade_color_2", "color", 0x7f060bc7));
            int mode1 = context.getResources().getInteger(resourceId(context,
                    "notification_element_blend_shade_mode_1", "integer", 0x7f0c011c));
            int mode2 = context.getResources().getInteger(resourceId(context,
                    "notification_element_blend_shade_mode_2", "integer", 0x7f0c011d));
            Class<?> util = Class.forName(
                    "com.android.systemui.statusbar.notification.utils.NotificationUtil",
                    false, loader);
            Method blend = util.getMethod("applyElementViewBlend", Context.class, View.class,
                    boolean.class, int.class, int.class, int.class, int.class, boolean.class);
            blend.invoke(null, context, dialog, false, color1, mode1, color2, mode2, false);
            if (positive != null) {
                int confirmBg = resourceId(context, "modal_dialog_confirm_btn_bg",
                        "drawable", 0x7f0817df);
                positive.setBackground(context.getDrawable(confirmBg));
            }
            invokeStatic(glass, "setMiGlassBlurRadius",
                    new Class<?>[]{View.class, int.class, int.class}, dialog, blur, blur);
            invokeStatic(glass, "setMiViewMaterialTypeCompat",
                    new Class<?>[]{int.class, View.class}, 1, dialog);
            invokeStatic(glass, "setMiGlassCompat",
                    new Class<?>[]{View.class, float[].class}, dialog, COLLAPSE_GLASS_PARAMS);
            MODAL_DIALOG_ACTIVE.put(dialog, Boolean.TRUE);
            Log.i(TAG, "MiGlass modal dialog apply: blurRadius=" + blur);
            return true;
        } catch (Throwable t) {
            MODAL_DIALOG_ACTIVE.remove(dialog);
            dialog.setBackground(originalBackground);
            if (positive != null) positive.setBackground(originalPositive);
            Log.w(TAG, "MiGlass modal dialog apply unavailable", t);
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

    /** Plugin Context cannot resolve SystemUI resource IDs; use its package context here. */
    private static Context fixedGlassContext(Context pluginContext) {
        if (fixedGlassContext != null) return fixedGlassContext;
        try {
            Context c = pluginContext.createPackageContext("com.android.systemui",
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            fixedGlassContext = c;
            return c;
        } catch (Throwable t) {
            Log.w(TAG, "collapse-button SystemUI resource context unavailable", t);
            return pluginContext;
        }
    }

    /** The collapse-button glass installs a native outline provider that reads SystemUI resources. */
    static Context collapseButtonContext(Context pluginContext) {
        return fixedGlassContext(pluginContext);
    }

    /** Shared SystemUI package context for resources that the plugin Context cannot resolve. */
    static Context systemUiPackageContext(Context pluginContext) {
        return fixedGlassContext(pluginContext);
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

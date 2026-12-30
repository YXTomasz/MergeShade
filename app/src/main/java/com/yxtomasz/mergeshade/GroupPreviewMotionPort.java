package com.yxtomasz.mergeshade;

import android.util.Log;
import android.view.View;
import android.view.animation.Interpolator;

import java.lang.reflect.Field;
import java.util.WeakHashMap;

/**
 * Classic MIUI group-preview text cross-fade.
 *
 * <p>In classic style HybridNotificationViewInjectorImpl short-circuits the
 * AOSP ViewTransformationHelper path:
 * <ul>
 *   <li>normal expansion: MiuiCrossFadeHelper.fadeOut(title/text,
 *       GROUP_ELEMENT_INTERPOLATOR, callback), 210ms ViewPropertyAnimator;</li>
 *   <li>collapse: MiuiCrossFadeHelper.fadeIn(title/text,
 *       GROUP_ELEMENT_COLLAPSE_INTERPOLATOR), 210ms ViewPropertyAnimator.</li>
 * </ul>
 * The float overloads are for user-driven expansion and use different curves;
 * calling them once per group frame was what made the previews stay opaque
 * until the very end. This port starts the same one-shot 210ms animators. The
 * native fadeOut end action additionally hides the whole HybridNotificationView
 * (NotificationContentView's hiddenView callback), rather than waiting for the
 * 550ms group transition to remove the preview. An in-flight reversal changes
 * the active direction and cancels the fade, so a preview selected again is
 * never hidden.</p>
 *
 * <p>User-verified native structure: native inherits the messaging preview
 * content (including the avatar and preview text) into the child notification
 * and handles the avatar disappearance inside the child. This module does not
 * replicate that structure. For the existing group-preview surface the avatar
 * must follow the preview content's transparency so the preview appears and
 * disappears as one visual unit; the conversation icon is therefore driven by
 * the same 210ms fade-out/fade-in as title and text. This is a module-local
 * adaptation, not a claim that native HybridNotificationViewInjectorImpl
 * animates mConversationIconView.</p>
 */
final class GroupPreviewMotionPort {
    static final long NATIVE_FADE_DURATION_MS = 210L; // 0xd2 in MiuiCrossFadeHelper
    static final int DIRECTION_FADE_OUT = 1;
    static final int DIRECTION_FADE_IN = 2;

    private static final String ANIMATION_EXTENSIONS =
            "com.android.systemui.statusbar.notification.stack"
                    + ".MiuiNotificationAnimationExtensionsKt";
    private static final String GROUP_ELEMENT = "GROUP_ELEMENT_INTERPOLATOR";
    private static final String GROUP_ELEMENT_COLLAPSE =
            "GROUP_ELEMENT_COLLAPSE_INTERPOLATOR";
    private static final WeakHashMap<View, Integer> ACTIVE_DIRECTION =
            new WeakHashMap<>();
    private static boolean loggedFallback;

    private GroupPreviewMotionPort() {
    }

    static int direction(boolean expanding) {
        return expanding ? DIRECTION_FADE_OUT : DIRECTION_FADE_IN;
    }

    /** Called after content selection has attached the two participating views. */
    static void apply(boolean expanding, View selected, View outgoing) {
        View previewSurface = expanding ? outgoing : selected;
        View preview = previewRoot(previewSurface);
        if (preview == null) return;

        int direction = direction(expanding);
        Integer previous;
        synchronized (ACTIVE_DIRECTION) {
            previous = ACTIVE_DIRECTION.get(preview);
            if (previous != null && previous == direction) return;
            ACTIVE_DIRECTION.put(preview, direction);
        }

        View title = viewField(preview, "mTitleView");
        View text = viewField(preview, "mTextView");
        View icon = viewField(preview, "mConversationIconView");
        if (title == null && text == null && icon == null) return;

        if (expanding) {
            Interpolator interpolator = nativeInterpolator(preview, GROUP_ELEMENT);
            Runnable hidePreview = () -> finishFadeOut(preview);
            animateAlpha(title, 0f, interpolator, hidePreview);
            animateAlpha(text, 0f, interpolator, hidePreview);
            animateAlpha(icon, 0f, interpolator, hidePreview);
        } else {
            Interpolator interpolator = nativeInterpolator(
                    preview, GROUP_ELEMENT_COLLAPSE);
            // Native selectLayout() makes the newly selected Hybrid view the
            // visible content before its preview content fades back in.
            preview.setVisibility(View.VISIBLE);
            // A fresh collapsed preview is entering from the invisible state.
            // On a mid-flight reversal keep the current fadeOut alpha so the
            // native animator continues from where the previous fade stopped.
            if (previous == null || previous != DIRECTION_FADE_OUT) {
                prepareFadeInStart(title);
                prepareFadeInStart(text);
                prepareFadeInStart(icon);
            } else {
                if (title != null) title.setVisibility(View.VISIBLE);
                if (text != null) text.setVisibility(View.VISIBLE);
                if (icon != null) icon.setVisibility(View.VISIBLE);
            }
            animateAlpha(title, 1f, interpolator, null);
            animateAlpha(text, 1f, interpolator, null);
            animateAlpha(icon, 1f, interpolator, null);
        }
        Log.i(MergeShadeModule.TAG, "classic preview fade "
                + (expanding ? "out" : "in") + " duration="
                + NATIVE_FADE_DURATION_MS + "ms preview="
                + preview.getClass().getSimpleName());
    }

    static void reset(View selected) {
        View preview = previewRoot(selected);
        if (preview == null) return;
        synchronized (ACTIVE_DIRECTION) {
            ACTIVE_DIRECTION.remove(preview);
        }
        preview.setVisibility(View.VISIBLE);
        preview.setAlpha(1f);
        View title = viewField(preview, "mTitleView");
        View text = viewField(preview, "mTextView");
        View icon = viewField(preview, "mConversationIconView");
        for (View child : new View[]{title, text, icon}) {
            if (child == null) continue;
            child.animate().cancel();
            child.setAlpha(1f);
            child.setTranslationX(0f);
            child.setTranslationY(0f);
            child.setScaleX(1f);
            child.setScaleY(1f);
            child.setVisibility(View.VISIBLE);
        }
        if (isConversation(preview)) {
            // The sender slot is GONE in the recorded classic preview.
            View sender = viewField(preview, "mConversationSenderName");
            if (sender != null) sender.setVisibility(View.GONE);
        }
    }

    private static void prepareFadeInStart(View view) {
        if (view == null) return;
        view.animate().cancel();
        view.setAlpha(0f);
        view.setVisibility(View.VISIBLE);
    }

    private static void animateAlpha(View view, float target, Interpolator interpolator,
                                     Runnable endAction) {
        if (view == null) return;
        view.animate().cancel();
        if (view.getVisibility() == View.INVISIBLE) view.setVisibility(View.VISIBLE);
        android.view.ViewPropertyAnimator animator = view.animate()
                .alpha(target)
                .setDuration(NATIVE_FADE_DURATION_MS)
                .setInterpolator(interpolator == null
                        ? new android.view.animation.AccelerateDecelerateInterpolator()
                        : interpolator);
        if (endAction != null) animator.withEndAction(endAction);
        animator.start();
    }

    /**
     * Native fadeOut end action: NotificationContentView$2 runs after the
     * 210ms fade and calls hiddenView.setVisible(false) unless that view has
     * become the current one again. HybridNotificationView.setVisible(false)
     * makes the whole view INVISIBLE, including mConversationIconView.
     */
    private static void finishFadeOut(View preview) {
        synchronized (ACTIVE_DIRECTION) {
            Integer direction = ACTIVE_DIRECTION.get(preview);
            if (direction == null || direction != DIRECTION_FADE_OUT) return;
        }
        if (preview.getVisibility() != View.GONE) {
            preview.setVisibility(View.INVISIBLE);
        }
    }

    private static Interpolator nativeInterpolator(View preview, String fieldName) {
        try {
            ClassLoader loader = preview.getClass().getClassLoader();
            Class<?> type = Class.forName(ANIMATION_EXTENSIONS, false, loader);
            Field field = type.getField(fieldName);
            Object value = field.get(null);
            if (value instanceof Interpolator) return (Interpolator) value;
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Fall through to the explicit warning below.
        }
        if (!loggedFallback) {
            loggedFallback = true;
            Log.w(MergeShadeModule.TAG,
                    "classic preview interpolator unavailable: " + fieldName);
        }
        return null;
    }

    private static boolean isConversation(View preview) {
        return preview.getClass().getSimpleName().contains("Conversation");
    }

    private static View previewRoot(View surface) {
        if (surface == null) return null;
        View root = surface;
        if (surface instanceof NativeRowBackgroundPort) {
            root = ((NativeRowBackgroundPort) surface).content;
        }
        return root != null && root.getClass().getSimpleName().contains("Hybrid") ? root : null;
    }

    static boolean isPreviewSurface(View surface) {
        return previewRoot(surface) != null;
    }

    /** The preview is a native-inflated HybridNotificationView; read its public fields. */
    private static View viewField(View preview, String name) {
        Class<?> type = preview.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                Object value = field.get(preview);
                return value instanceof View ? (View) value : null;
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }
}

package com.yxtomasz.mergeshade;

import android.view.View;
import android.util.Log;

import java.lang.reflect.Field;
import java.util.IdentityHashMap;

/**
 * Local adapter for the collapsed group preview transition recorded in round 73.
 *
 * <p>The native view calls HybridNotificationView.mTransformationHelper for
 * 360ms (LINEAR). CrossFadeHelper's fadeIn/fadeOut remap to its 0.5833333
 * endpoint. A normal Hybrid fades its title/text; a conversation Hybrid keeps
 * the title visible on collapse, moves the title/text slot by the captured
 * 44px top-line offset, and fades the message/icon. The independent local
 * preview views were inflated by the native binder, so their mTitleView and
 * mTextView fields are the same fields the native hybrid helper animates.</p>
 */
final class GroupPreviewMotionPort {
    static final long TRANSFORMATION_DURATION_MS = 360L;
    /** Native c0: the preview title/text target sits 44px down after expansion. */
    static final float CONVERSATION_TITLE_SHIFT_PX = 44f;
    private static final IdentityHashMap<View, Integer> lastLoggedBucket =
            new IdentityHashMap<>();

    private GroupPreviewMotionPort() { }

    /** Shared 550ms group clock -> native ViewTransformationHelper 360ms LINEAR. */
    static float transformationAmount(float groupFraction) {
        float amount = groupFraction * (float) StackMotionPort.GROUP_DURATION_MS
                / (float) TRANSFORMATION_DURATION_MS;
        return Math.max(0f, Math.min(1f, amount));
    }

    static void apply(boolean expanding, float amount, View selected, View outgoing) {
        if (expanding) {
            View oldPreview = previewRoot(outgoing);
            if (oldPreview != null) {
                fadeOutPreview(oldPreview, amount);
                logBucket("out", outgoing, oldPreview, amount);
            }
        } else {
            View newPreview = previewRoot(selected);
            if (newPreview != null) {
                fadeInPreview(newPreview, amount);
                logBucket("in", selected, newPreview, amount);
            }
        }
    }

    private static void logBucket(String direction, View surface, View preview, float amount) {
        int bucket = Math.min(10, Math.max(0, (int) (amount * 10f)));
        Integer previous = lastLoggedBucket.put(preview, bucket);
        if (previous != null && previous == bucket) return;
        String background = "";
        if (surface instanceof NativeRowBackgroundPort) {
            View bg = ((NativeRowBackgroundPort) surface).background;
            background = " bgVis=" + bg.getVisibility() + " bgA=" + bg.getAlpha();
        }
        View title = viewField(preview, "mTitleView");
        View text = viewField(preview, "mTextView");
        Log.i(MergeShadeModule.TAG, "LP " + direction + " amount=" + amount
                + " preview=" + preview.getClass().getSimpleName()
                + " surfaceVis=" + surface.getVisibility() + " surfaceA=" + surface.getAlpha()
                + background
                + " rootVis=" + preview.getVisibility() + " rootA=" + preview.getAlpha()
                + " titleA=" + (title == null ? -1f : title.getAlpha())
                + " titleVis=" + (title == null ? -1 : title.getVisibility())
                + " titleY=" + (title == null ? 0f : title.getTranslationY())
                + " textA=" + (text == null ? -1f : text.getAlpha())
                + " textVis=" + (text == null ? -1 : text.getVisibility())
                + " textY=" + (text == null ? 0f : text.getTranslationY()));
    }

    static void reset(View selected) {
        View preview = previewRoot(selected);
        if (preview == null) return;
        preview.setVisibility(View.VISIBLE);
        preview.setAlpha(1f);
        View title = viewField(preview, "mTitleView");
        View text = viewField(preview, "mTextView");
        View icon = viewField(preview, "mConversationIconView");
        for (View child : new View[]{title, text, icon}) {
            if (child == null) continue;
            child.setAlpha(1f);
            child.setTranslationY(0f);
            child.setVisibility(View.VISIBLE);
        }
        if (isConversation(preview)) {
            // The sender slot is GONE in the recorded native preview.
            View sender = viewField(preview, "mConversationSenderName");
            if (sender != null) sender.setVisibility(View.GONE);
        }
    }

    private static void fadeOutPreview(View preview, float amount) {
        View title = viewField(preview, "mTitleView");
        View text = viewField(preview, "mTextView");
        if (isConversation(preview)) {
            // Conversation title is consumed by TransformState for the new top line.
            if (title != null) {
                title.setAlpha(0f);
                title.setVisibility(View.INVISIBLE);
            }
            if (text != null) {
                CrossFadeHelperPort.fadeOut(text, amount, true);
                text.setTranslationY(CONVERSATION_TITLE_SHIFT_PX * amount);
            }
            fadeOut(viewField(preview, "mConversationIconView"), amount);
        } else {
            fadeOut(title, amount);
            fadeOut(text, amount);
        }
        if (amount >= 1f) preview.setVisibility(View.INVISIBLE);
    }

    private static void fadeInPreview(View preview, float amount) {
        View title = viewField(preview, "mTitleView");
        View text = viewField(preview, "mTextView");
        preview.setVisibility(View.VISIBLE);
        preview.setAlpha(1f);
        if (isConversation(preview)) {
            if (title != null) {
                title.setVisibility(View.VISIBLE);
                title.setAlpha(1f);
                title.setTranslationY(CONVERSATION_TITLE_SHIFT_PX * (1f - amount));
            }
            if (text != null) {
                CrossFadeHelperPort.fadeIn(text, amount, true);
                text.setTranslationY(CONVERSATION_TITLE_SHIFT_PX * (1f - amount));
            }
            fadeIn(viewField(preview, "mConversationIconView"), amount);
        } else {
            fadeIn(title, amount);
            fadeIn(text, amount);
        }
    }

    private static void fadeOut(View view, float amount) {
        if (view != null) CrossFadeHelperPort.fadeOut(view, amount, true);
    }

    private static void fadeIn(View view, float amount) {
        if (view != null) CrossFadeHelperPort.fadeIn(view, amount, true);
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

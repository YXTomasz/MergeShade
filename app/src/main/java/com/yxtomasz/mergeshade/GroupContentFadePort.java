package com.yxtomasz.mergeshade;

import android.util.Log;
import android.view.View;

import java.util.WeakHashMap;

/**
 * Classic MIUI full-content cross-fade for group children.
 *
 * <p>Native NotificationContentView.selectLayout(animate=true) performs a
 * one-shot content switch: the hidden wrapper's transformTo(TransformableView,
 * Runnable) fades alpha to 0 over 210ms with ALPHA_OUT, and the newly visible
 * wrapper's transformFrom(TransformableView) starts at 0 and fades to 1 over
 * 210ms with ALPHA_IN. For classic style MiuiNotificationViewWrapper owns the
 * expanded wrapper; the single-line preview uses the MIUI Hybrid injector.
 *
 * <p>Native group animateTo() ends by iterating every attached child and
 * calling its showing NotificationContentView.selectLayout(true, false). That
 * one-shot content switch owns the visible content alpha for all children.
 * The group child-layer table and its 550ms per-index curves are separate
 * background/scale state and must not overwrite this 210ms content fade.</p>
 */
final class GroupContentFadePort {
    static final long NATIVE_FADE_DURATION_MS = 210L;
    static final int DIRECTION_FADE_OUT = 1;
    static final int DIRECTION_FADE_IN = 2;

    private static final WeakHashMap<View, Integer> ACTIVE_DIRECTION =
            new WeakHashMap<>();

    private GroupContentFadePort() {
    }

    static int direction(boolean expanding) {
        return expanding ? DIRECTION_FADE_IN : DIRECTION_FADE_OUT;
    }

    /** Apply the one-shot fade to the full surface's content (not its background). */
    static void apply(boolean expanding, View surface) {
        View content = fullContentRoot(surface);
        if (content == null) return;
        int direction = direction(expanding);
        Integer previous;
        synchronized (ACTIVE_DIRECTION) {
            previous = ACTIVE_DIRECTION.get(content);
            if (previous != null && previous == direction) return;
            ACTIVE_DIRECTION.put(content, direction);
        }
        content.animate().cancel();
        if (expanding) {
            // Native transformFrom sets a fresh incoming wrapper to alpha 0.
            // A reversal keeps the current fade-out alpha and continues up.
            if (previous == null || previous != DIRECTION_FADE_OUT) {
                content.setAlpha(0f);
            }
            content.setVisibility(View.VISIBLE);
            content.animate()
                    .alpha(1f)
                    .setDuration(NATIVE_FADE_DURATION_MS)
                    .setInterpolator(CrossFadeHelperPort.alphaIn())
                    .start();
        } else {
            content.animate()
                    .alpha(0f)
                    .setDuration(NATIVE_FADE_DURATION_MS)
                    .setInterpolator(CrossFadeHelperPort.alphaOut())
                    .start();
        }
        Log.i(MergeShadeModule.TAG, "classic child full content fade "
                + (expanding ? "in" : "out") + " duration="
                + NATIVE_FADE_DURATION_MS + "ms content="
                + content.getClass().getSimpleName());
    }

    static void reset(View surface) {
        View content = fullContentRoot(surface);
        if (content == null) return;
        synchronized (ACTIVE_DIRECTION) {
            ACTIVE_DIRECTION.remove(content);
        }
        content.animate().cancel();
        content.setAlpha(1f);
    }

    /** The native full wrapper is the content view inside the cloned background holder. */
    private static View fullContentRoot(View surface) {
        if (surface == null) return null;
        if (surface instanceof NativeRowBackgroundPort) {
            return ((NativeRowBackgroundPort) surface).content;
        }
        return surface;
    }
}

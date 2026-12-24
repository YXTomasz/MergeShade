package com.yxtomasz.mergeshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.util.Log;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Stage-1 local view geometry transition. It owns the only write path for the
 * animated properties of local stack rows and keeps two separate values:
 * a snapshot of what was last displayed and the layout target computed from
 * the new local group state. Coordinates are in the top-down content space of
 * the row's direct container (host for roots, children container for group
 * children); no screen/window coordinates enter this state.
 */
final class StackMotionPort {
    static final long SIMPLE_DURATION_MS = 240L;

    private final Runnable requestFrame;
    private final IdentityHashMap<View, ExpandableViewStatePort> presented =
            new IdentityHashMap<>();
    private final IdentityHashMap<View, ExpandableViewStatePort> from =
            new IdentityHashMap<>();
    private ValueAnimator animation;
    private boolean pending;
    private boolean targetExpanded;
    private float fraction = 1f;
    private int fromContentHeight;
    private int targetContentHeight;
    private int frameLines;
    private long generation;
    private Runnable onSettled;

    StackMotionPort(Runnable requestFrame) {
        this.requestFrame = requestFrame;
    }

    void setOnSettled(Runnable listener) {
        onSettled = listener;
    }

    boolean isBusy() {
        return pending || animation != null;
    }

    boolean isTransitioning() {
        return animation != null;
    }

    boolean isPending() {
        return pending;
    }

    float fraction() {
        return fraction;
    }

    long generation() {
        return generation;
    }

    /** Capture the displayed geometry before the local logical state changes. */
    void begin(boolean expanded, int visibleContentHeight) {
        ValueAnimator old = animation;
        animation = null;
        if (old != null) old.cancel();
        generation++;
        pending = true;
        targetExpanded = expanded;
        fraction = 0f;
        frameLines = 0;
        from.clear();
        for (Map.Entry<View, ExpandableViewStatePort> entry : presented.entrySet()) {
            from.put(entry.getKey(), entry.getValue().copy());
        }
        fromContentHeight = Math.max(0, visibleContentHeight);
        targetContentHeight = fromContentHeight;
        Log.i(MergeShadeModule.TAG, "LS snapshot gen=" + generation
                + " expand=" + expanded + " views=" + from.size()
                + " content=" + fromContentHeight);
    }

    void setTargetContentHeight(int height) {
        if (isBusy()) targetContentHeight = Math.max(0, height);
    }

    int displayContentHeight(int targetHeight) {
        if (!isBusy()) return targetHeight;
        float f = clamp01(fraction);
        return Math.round(fromContentHeight + (targetContentHeight - fromContentHeight) * f);
    }

    /** Start the simple clock only after the first target layout has been applied. */
    void startIfPending() {
        if (!pending) return;
        pending = false;
        fraction = 0f;
        ValueAnimator next = ValueAnimator.ofFloat(0f, 1f);
        next.setDuration(SIMPLE_DURATION_MS);
        next.setInterpolator(new LinearInterpolator());
        animation = next;
        next.addUpdateListener(a -> {
            if (animation != a) return;
            fraction = (Float) a.getAnimatedValue();
            if (frameLines < 48) {
                frameLines++;
                Log.i(MergeShadeModule.TAG, "LS frame gen=" + generation
                        + " f=" + fraction + " content="
                        + displayContentHeight(targetContentHeight));
            }
            requestFrame.run();
        });
        next.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override public void onAnimationCancel(Animator a) {
                if (animation == a) cancelled = true;
            }

            @Override public void onAnimationEnd(Animator a) {
                if (animation != a) return;
                animation = null;
                if (cancelled) return;
                fraction = 1f;
                from.clear();
                if (onSettled != null) onSettled.run();
                requestFrame.run();
                Log.i(MergeShadeModule.TAG, "LS end gen=" + generation
                        + " content=" + targetContentHeight);
            }
        });
        next.start();
        Log.i(MergeShadeModule.TAG, "LS start gen=" + generation
                + " expand=" + targetExpanded + " duration=" + SIMPLE_DURATION_MS
                + " views=" + from.size());
    }

    /**
     * Resolve the geometry to display for this frame. Target state objects are
     * never modified. A missing snapshot falls back to the target for that view.
     */
    ExpandableViewStatePort resolve(View view, ExpandableViewStatePort target) {
        ExpandableViewStatePort result = target.copy();
        if (!isBusy()) return result;
        ExpandableViewStatePort start = from.get(view);
        if (start == null) return result;
        if (fraction <= 0f) return start.copy();
        if (fraction >= 1f) return result;
        float f = fraction;
        result.xTranslation = lerp(start.xTranslation, target.xTranslation, f);
        result.yTranslation = lerp(start.yTranslation, target.yTranslation, f);
        result.zTranslation = lerp(start.zTranslation, target.zTranslation, f);
        result.scaleX = lerp(start.scaleX, target.scaleX, f);
        result.scaleY = lerp(start.scaleY, target.scaleY, f);
        result.alpha = lerp(start.alpha, target.alpha, f);
        result.height = Math.max(0, Math.round(lerp(start.height, target.height, f)));
        // Callers compute viewport/geometry clipping after this interpolation
        // from the displayed y/height and the current scroll environment.
        result.clipTopAmount = 0;
        result.clipBottomAmount = 0;
        result.hidden = false;
        result.gone = target.gone;
        return result;
    }

    /** Layout and property write entry point for the active or settled state. */
    void layoutAndApply(View view, ExpandableViewStatePort display, int width, int targetHeight) {
        if (targetHeight != display.height) {
            // First place the internal content with its target geometry, then
            // make the actual/hit-test/a11y bounds match the displayed height.
            view.layout(0, 0, width, targetHeight);
            view.layout(0, 0, width, display.height);
        } else {
            view.layout(0, 0, width, display.height);
        }
        apply(view, display);
        if (targetHeight > display.height) {
            // A target-sized child tree must stay painted inside the smaller
            // displayed bounds even though the row layout itself is exact.
            int top = Math.max(0, Math.min(display.height, display.clipTopAmount));
            view.setClipBounds(new Rect(0, top, width,
                    Math.max(top, display.height - Math.max(0, display.clipBottomAmount))));
        }
    }

    /** Property-only write used when scrolling changes clipping without a layout pass. */
    void apply(View view, ExpandableViewStatePort display) {
        display.applyToView(view);
        presented.put(view, display.copy());
    }

    /**
     * Rebind/detach must not leave an animation referencing removed local rows.
     * The next static layout repopulates the presentation map.
     */
    void cancelImmediate() {
        boolean wasBusy = isBusy();
        ValueAnimator old = animation;
        animation = null;
        if (old != null) old.cancel();
        pending = false;
        fraction = 1f;
        from.clear();
        presented.clear();
        if (wasBusy && onSettled != null) onSettled.run();
    }

    private static float lerp(float a, float b, float f) {
        return a + (b - a) * f;
    }

    private static float clamp01(float f) {
        return Math.max(0f, Math.min(1f, f));
    }
}

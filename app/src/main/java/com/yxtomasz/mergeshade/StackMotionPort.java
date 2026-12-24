package com.yxtomasz.mergeshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.util.Log;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.view.animation.LinearInterpolator;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Local view geometry and group layer transition. It owns the only write path
 * for the animated properties of local stack rows and keeps two separate values:
 * a snapshot of what was last displayed and the layout target computed from
 * the new local group state. Coordinates are in the top-down content space of
 * the row's direct container (host for roots, children container for group
 * children); no screen/window coordinates enter this state.
 */
final class StackMotionPort {
    static final long GROUP_DURATION_MS = 550L;

    private final Runnable requestFrame;
    private final TimeInterpolator fallback;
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
        // MIUI uses the normal FAST_OUT_SLOW_IN fallback when a role has no
        // group-specific curve. This is a local PathInterpolator, not native state.
        fallback = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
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

    boolean isTargetExpanded() {
        return targetExpanded;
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
        // Native expand sets the group/container height to its final value while
        // rows travel into place. Collapse drives height down over the window.
        if (targetExpanded) return Math.max(0, targetHeight);
        float f = clamp01(fraction);
        float eased = fallback.getInterpolation(f);
        return Math.round(fromContentHeight + (targetContentHeight - fromContentHeight) * eased);
    }

    /** Start the simple clock only after the first target layout has been applied. */
    void startIfPending() {
        if (!pending) return;
        pending = false;
        fraction = 0f;
        ValueAnimator next = ValueAnimator.ofFloat(0f, 1f);
        next.setDuration(GROUP_DURATION_MS);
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
                + " expand=" + targetExpanded + " duration=" + GROUP_DURATION_MS
                + " views=" + from.size());
    }

    /**
     * Resolve a direct host row. The group root owns only the header layer;
     * ordinary top-level rows use the event's default branch where native has
     * no per-child mapping.
     */
    ExpandableViewStatePort resolveTopLevel(View view, ExpandableViewStatePort target,
                                            boolean groupRoot) {
        return resolve(view, target, groupRoot ? GroupMotionRolePort.Scope.GROUP_ROOT
                : GroupMotionRolePort.Scope.TOP_LEVEL, -1, 0);
    }

    /** Resolve a child of NotificationChildrenContainerPort with its live row role. */
    ExpandableViewStatePort resolveChild(View view, ExpandableViewStatePort target,
                                         int index, int total) {
        return resolve(view, target, GroupMotionRolePort.Scope.CHILD_ROW, index, total);
    }

    private ExpandableViewStatePort resolve(View view, ExpandableViewStatePort target,
                                            GroupMotionRolePort.Scope scope,
                                            int index, int total) {
        ExpandableViewStatePort result = target.copy();
        if (!isBusy()) return result;
        ExpandableViewStatePort start = from.get(view);
        if (start == null) return result;
        if (fraction <= 0f) return start.copy();
        if (fraction >= 1f) return result;
        float f = fraction;
        float fallbackF = fallback.getInterpolation(f);
        result.xTranslation = lerp(start.xTranslation, target.xTranslation, fallbackF);
        result.yTranslation = lerp(start.yTranslation, target.yTranslation,
                fractionFor(targetExpanded, scope, GroupMotionCurvePort.Property.TRANSLATION_Y,
                        index, total, f));
        result.zTranslation = lerp(start.zTranslation, target.zTranslation, fallbackF);
        result.scaleX = lerp(start.scaleX, target.scaleX, fallbackF);
        result.scaleY = lerp(start.scaleY, target.scaleY, fallbackF);
        result.alpha = lerp(start.alpha, target.alpha, fallbackF);
        if (target.height >= start.height) {
            // The recorded expand filter has no animateHeight, and group rows
            // start the frame at their final actual height. Only reduction
            // (collapse) is interpolated, with the normal fallback curve.
            result.height = target.height;
        } else {
            result.height = Math.max(0, Math.round(lerp(start.height, target.height, fallbackF)));
        }
        if (scope == GroupMotionRolePort.Scope.CHILD_ROW) {
            float bgSX = fractionFor(targetExpanded, GroupMotionRolePort.Scope.CHILD_BACKGROUND,
                    GroupMotionCurvePort.Property.SCALE_X, index, total, f);
            float bgSY = fractionFor(targetExpanded, GroupMotionRolePort.Scope.CHILD_BACKGROUND,
                    GroupMotionCurvePort.Property.SCALE_Y, index, total, f);
            float bgA = fractionFor(targetExpanded, GroupMotionRolePort.Scope.CHILD_BACKGROUND,
                    GroupMotionCurvePort.Property.ALPHA, index, total, f);
            float ctSX = fractionFor(targetExpanded, GroupMotionRolePort.Scope.CHILD_CONTENT,
                    GroupMotionCurvePort.Property.SCALE_X, index, total, f);
            float ctSY = fractionFor(targetExpanded, GroupMotionRolePort.Scope.CHILD_CONTENT,
                    GroupMotionCurvePort.Property.SCALE_Y, index, total, f);
            float ctA = fractionFor(targetExpanded, GroupMotionRolePort.Scope.CHILD_CONTENT,
                    GroupMotionCurvePort.Property.ALPHA, index, total, f);
            result.layerBackgroundScaleX = lerp(start.layerBackgroundScaleX,
                    target.layerBackgroundScaleX, bgSX);
            result.layerBackgroundScaleY = lerp(start.layerBackgroundScaleY,
                    target.layerBackgroundScaleY, bgSY);
            result.layerBackgroundAlpha = lerp(start.layerBackgroundAlpha,
                    target.layerBackgroundAlpha, bgA);
            result.layerContentScaleX = lerp(start.layerContentScaleX,
                    target.layerContentScaleX, ctSX);
            result.layerContentScaleY = lerp(start.layerContentScaleY,
                    target.layerContentScaleY, ctSY);
            result.layerContentAlpha = lerp(start.layerContentAlpha,
                    target.layerContentAlpha, ctA);
        } else if (scope == GroupMotionRolePort.Scope.GROUP_ROOT) {
            result.layerHeaderAlpha = lerp(start.layerHeaderAlpha, target.layerHeaderAlpha,
                    fractionFor(targetExpanded, GroupMotionRolePort.Scope.GROUP_HEADER,
                            GroupMotionCurvePort.Property.ALPHA, -1, 0, f));
            result.layerHeaderTranslationY = lerp(start.layerHeaderTranslationY,
                    target.layerHeaderTranslationY, fallbackF);
        }
        // Callers compute viewport/geometry clipping after this interpolation
        // from the displayed y/height and the current scroll environment.
        result.clipTopAmount = 0;
        result.clipBottomAmount = 0;
        result.hidden = false;
        result.gone = target.gone;
        return result;
    }

    private float fractionFor(boolean expanding, GroupMotionRolePort.Scope scope,
                              GroupMotionCurvePort.Property property,
                              int index, int total, float timeFraction) {
        GroupMotionCurvePort.Curve curve = GroupMotionRolePort.curve(expanding, scope,
                property, index, total);
        return curve == null ? fallback.getInterpolation(timeFraction)
                : curve.getInterpolation(timeFraction);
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
        if (isBusy() || targetHeight > display.height) {
            // During a transition a row may carry content measured for its
            // target height (for example the compact preview while the old
            // full card is fading above it). Clip drawing to the displayed
            // row bounds; at rest these bounds are cleared by state apply.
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

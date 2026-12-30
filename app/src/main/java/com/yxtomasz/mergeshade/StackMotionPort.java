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
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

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
    /** Views whose ADD AnimationEvent gives them a synthetic zero-height/fade-in start. */
    private final Set<View> reflowAddedViews = new HashSet<>();
    private ValueAnimator animation;
    private boolean pending;
    private boolean reflow;
    private View groupTransitionOwner;
    private boolean reflowNeeded;
    private long reflowDurationMs;
    private StackStateAnimatorPort.Transition reflowTransition;
    private boolean targetExpanded;
    private float fraction = 1f;
    private int fromContentHeight;
    private int targetContentHeight;
    private int frameLines;

    /** Last geometry actually written to the row; null before its first apply. */
    ExpandableViewStatePort displayedState(View view) {
        return presented.get(view);
    }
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

    /**
     * Public ScrollView applies scroll before drawing, while our row states
     * use content coordinates. When the scroll offset is clamped during a
     * transition, shift the captured from-states by the scroll delta so the
     * first animated frame stays at the previous screen position.
     */
    void shiftFromY(View view, float deltaY) {
        if (deltaY == 0f) return;
        ExpandableViewStatePort state = from.get(view);
        if (state != null) state.yTranslation += deltaY;
    }

    /** True only for the group expand/collapse transition, never for gap refill. */
    boolean isGroupTransition() {
        return isBusy() && !reflow;
    }

    /**
     * Only the group whose expand/collapse started this transition owns the
     * per-group child, header, icon and glass animations. Other groups may
     * move as stack rows, but must not replay the group choreography.
     */
    boolean isGroupTransitionOwner(Object view) {
        return view != null && view == groupTransitionOwner && isGroupTransition();
    }

    View groupTransitionOwnerView() {
        return groupTransitionOwner;
    }

    boolean isReflow() {
        return isBusy() && reflow;
    }

    /** The displayed state of a row captured at the start of the current reflow. */
    ExpandableViewStatePort reflowStartState(View view) {
        ExpandableViewStatePort start = from.get(view);
        return start == null ? null : start.copy();
    }

    /** A transient exiting row no longer participates in future snapshots. */
    void forgetView(View view) {
        presented.remove(view);
        from.remove(view);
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
    void begin(boolean expanded, int visibleContentHeight, View owner) {
        ValueAnimator old = animation;
        animation = null;
        if (old != null) old.cancel();
        generation++;
        pending = true;
        reflow = false;
        groupTransitionOwner = owner;
        reflowNeeded = false;
        reflowTransition = null;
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

    /**
     * Snapshot the current rows before a deletion / height change is applied.
     * The target positions come from the next normal layout pass. Only rows
     * whose y or height really changes are animated, top to bottom.
     */
    void beginReflow(int visibleContentHeight, List<AnimationEventPort> events,
                     long additionalDelayMs) {
        ValueAnimator old = animation;
        animation = null;
        if (old != null) old.cancel();
        generation++;
        pending = true;
        reflow = true;
        groupTransitionOwner = null;
        reflowNeeded = false;
        reflowTransition = StackStateAnimatorPort.prepare(events, additionalDelayMs);
        reflowDurationMs = Math.max(1L, reflowTransition.durationMs
                + reflowTransition.additionalDelayMs);
        targetExpanded = false;
        fraction = 0f;
        frameLines = 0;
        from.clear();
        reflowAddedViews.clear();
        if (events != null) {
            for (AnimationEventPort event : events) {
                if (event != null && event.animationType == AnimationEventPort.ADD
                        && event.changingView instanceof View) {
                    reflowAddedViews.add((View) event.changingView);
                }
            }
        }
        for (Map.Entry<View, ExpandableViewStatePort> entry : presented.entrySet()) {
            from.put(entry.getKey(), entry.getValue().copy());
        }
        fromContentHeight = Math.max(0, visibleContentHeight);
        targetContentHeight = fromContentHeight;
        Log.i(MergeShadeModule.TAG, "LS reflow snapshot gen=" + generation
                + " views=" + from.size() + " content=" + fromContentHeight
                + " duration=" + reflowDurationMs + " delay=" + additionalDelayMs
                + " events=" + (events == null ? 0 : events.size()));
    }

    void setTargetContentHeight(int height) {
        if (isBusy()) targetContentHeight = Math.max(0, height);
    }

    int displayContentHeight(int targetHeight) {
        if (!isBusy()) return targetHeight;
        if (reflow) {
            // The refill uses the native removal/resize event duration and its
            // default FAST_OUT_SLOW_IN timing, not the group's 550 ms clock.
            float eased = fallback.getInterpolation(clamp01(fraction));
            return Math.round(fromContentHeight
                    + (targetHeight - fromContentHeight) * eased);
        }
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
        if (reflow && (!reflowNeeded || reflowTransition == null)) {
            pending = false;
            fraction = 1f;
            from.clear();
            reflowTransition = null;
            reflow = false;
            return;
        }
        pending = false;
        fraction = 0f;
        if (!reflow) {
            reflowDurationMs = GROUP_DURATION_MS;
        }
        ValueAnimator next = ValueAnimator.ofFloat(0f, 1f);
        next.setDuration(reflowDurationMs);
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
                reflowTransition = null;
                reflow = false;
                if (onSettled != null) onSettled.run();
                requestFrame.run();
                Log.i(MergeShadeModule.TAG, "LS end gen=" + generation
                        + " content=" + targetContentHeight);
            }
        });
        next.start();
        Log.i(MergeShadeModule.TAG, "LS start gen=" + generation
                + " expand=" + targetExpanded + " reflow=" + reflow
                + " duration=" + reflowDurationMs
                + " views=" + from.size());
    }

    /**
     * Resolve a direct host row. The group root owns only the header layer;
     * ordinary top-level rows use the event's default branch where native has
     * no per-child mapping.
     */
    ExpandableViewStatePort resolveTopLevel(View view, ExpandableViewStatePort target,
                                            boolean groupRoot) {
        if (reflow) return resolveReflow(view, target);
        return resolve(view, target, groupRoot ? GroupMotionRolePort.Scope.GROUP_ROOT
                : GroupMotionRolePort.Scope.TOP_LEVEL, -1, 0);
    }

    /** Resolve a child of NotificationChildrenContainerPort with its live row role. */
    ExpandableViewStatePort resolveChild(View view, ExpandableViewStatePort target,
                                         int index, int total) {
        // Group children follow the same view-resize/remove reflow as top-level
        // rows; they must not snap to their new y while their siblings yield.
        if (reflow) return resolveReflow(view, target);
        return resolve(view, target, GroupMotionRolePort.Scope.CHILD_ROW, index, total);
    }

    /**
     * Resolver for the minimal native removal/resize event branch. The event
     * list is already merged to an AnimationFilter and duration by
     * StackStateAnimatorPort; this method only applies the filter bits and the
     * native default FAST_OUT_SLOW_IN fallback to the local from -> target
     * geometry. There is no custom stagger and no under-damped overshoot.
     */
    private ExpandableViewStatePort resolveReflow(View view, ExpandableViewStatePort target) {
        ExpandableViewStatePort result = target.copy();
        if (!isBusy()) return result;
        ExpandableViewStatePort start = from.get(view);
        if (start == null && reflowAddedViews.contains(view)) {
            // Native ADD AnimationEvent: the new row fades/expands in from zero height.
            // (VIEW_RESIZE alone has no ADD event and keeps its old direct-target path.)
            start = target.copy();
            start.alpha = 0f;
            start.height = 0;
            start.stackClipTopAmount = 0;
            start.viewportClipTopAmount = 0;
            start.clipBottomAmount = 0;
        }
        if (start == null) {
            // Newly added rows have no previous snapshot. They still mean the
            // reflow target changed; otherwise startIfPending() sees no change
            // and leaves the host stuck at the previous (much shorter) content
            // height when startup data finishes arriving.
            reflowNeeded = true;
            return result;
        }
        AnimationFilterPort filter = reflowTransition == null
                ? null : reflowTransition.filter;
        if (filter == null) return result;
        boolean yChanged = Math.abs(start.yTranslation - target.yTranslation) > 0.5f;
        boolean heightChanged = start.height != target.height;
        boolean clipChanged = start.stackClipTopAmount != target.stackClipTopAmount;
        boolean changed = yChanged || heightChanged || clipChanged;
        if (changed) {
            reflowNeeded = true;
        }
        if (fraction <= 0f) return start.copy();
        if (fraction >= 1f) return result;
        if (!changed) return result;
        AnimationPropertiesPort properties = reflowTransition.propertiesFor(target, 0);
        long eventDuration = Math.max(1L, reflowTransition.durationMs);
        long elapsedMs = Math.round(fraction * reflowDurationMs) - properties.delay;
        if (elapsedMs <= 0L) return start.copy();
        if (elapsedMs >= eventDuration) return result;
        float local = clamp01(elapsedMs / (float) eventDuration);
        float progress = fallback.getInterpolation(local);
        if (filter.animateX) {
            result.xTranslation = lerp(start.xTranslation, target.xTranslation, progress);
        }
        if (filter.animateY) {
            result.yTranslation = lerp(start.yTranslation, target.yTranslation, progress);
        }
        if (filter.animateZ) {
            result.zTranslation = lerp(start.zTranslation, target.zTranslation, progress);
        }
        if (filter.animateScale) {
            result.scaleX = lerp(start.scaleX, target.scaleX, progress);
            result.scaleY = lerp(start.scaleY, target.scaleY, progress);
        }
        if (filter.animateAlpha) {
            result.alpha = lerp(start.alpha, target.alpha, progress);
        }
        if (filter.animateHeight) {
            result.height = Math.max(0,
                    Math.round(lerp(start.height, target.height, progress)));
        }
        if (filter.animateTopInset) {
            result.stackClipTopAmount = resolveStackClipTop(
                    start.stackClipTopAmount, target.stackClipTopAmount, true, progress);
        }
        result.viewportClipTopAmount = 0;
        result.clipBottomAmount = 0;
        result.hidden = false;
        result.gone = target.gone;
        result.updateEffectiveClipTop();
        return result;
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
        float rowAlphaF = scope == GroupMotionRolePort.Scope.CHILD_ROW
                ? fractionFor(targetExpanded, scope, GroupMotionCurvePort.Property.ALPHA,
                        index, total, f)
                : fallbackF;
        result.alpha = lerp(start.alpha, target.alpha, rowAlphaF);
        if (scope == GroupMotionRolePort.Scope.CHILD_ROW && index > 0
                && target.height < start.height) {
            // Native NotificationChildrenContainer.updateState uses
            // getShowingLayout().getMinHeight(true) while the group expansion
            // is changing. The showing layout is still the old one for the
            // whole transition: on expand c1-c4 snap to their full heights,
            // and on collapse c1-c4 stay 243 and only switch to the 55 px
            // compact height at the end. c0 is the visible child and keeps
            // the normal height interpolation (199 -> 52).
            result.height = start.height;
        } else if (target.height >= start.height) {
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
        result.stackClipTopAmount = resolveStackClipTop(
                start.stackClipTopAmount, target.stackClipTopAmount, true, fallbackF);
        result.viewportClipTopAmount = 0;
        result.clipBottomAmount = 0;
        result.hidden = false;
        result.gone = target.gone;
        result.updateEffectiveClipTop();
        return result;
    }

    /** Clip target animation; FOSI progress is supplied by the caller. */
    static int resolveStackClipTop(int start, int target, boolean animate, float progress) {
        if (!animate) return target;
        return Math.max(0, Math.round(lerp(start, target, progress)));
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
        if (display.clipToActualHeight && (isBusy() || targetHeight > display.height)) {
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
        boolean ownsGestureTransform = view instanceof ExpandableViewStatePort.StateTarget
                && ((ExpandableViewStatePort.StateTarget) view).ownsGestureTransform();
        float gestureTranslationX = ownsGestureTransform ? view.getTranslationX() : 0f;
        float gestureAlpha = ownsGestureTransform ? view.getAlpha() : 0f;
        display.applyToView(view);
        if (ownsGestureTransform) {
            // Media progress/text refreshes can request a layout every 250 ms while a card
            // is being horizontally swiped. Reapply the swipe-owned transform after the
            // general stack state pass so that refresh does not flash the row to x=0.
            view.setTranslationX(gestureTranslationX);
            view.setAlpha(gestureAlpha);
        }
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
        reflowTransition = null;
        reflow = false;
        reflowAddedViews.clear();
        groupTransitionOwner = null;
        reflowNeeded = false;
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

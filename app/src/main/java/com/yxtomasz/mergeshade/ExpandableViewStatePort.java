package com.yxtomasz.mergeshade;

import android.graphics.Rect;
import android.view.View;

/** Notification row geometry used only for settled stack and group layout. */
final class ExpandableViewStatePort extends StackViewStatePort {
    static final int LOCATION_UNKNOWN = 0;
    static final int LOCATION_HIDDEN_TOP = 2;
    static final int LOCATION_MAIN_AREA = 4;
    static final int LOCATION_SHELF = 64;

    interface StateTarget {
        void applyStackState(ExpandableViewStatePort state);

        /**
         * Row-level horizontal swipe/settle animators own translationX and alpha for the
         * duration of that gesture. A concurrent stack/refresh pass must not reset them
         * back to the settled value between two pointer samples.
         */
        default boolean ownsGestureTransform() {
            return false;
        }
    }

    int height;
    /** Target/animated inter-notification clipping; independent of the viewport. */
    int stackClipTopAmount;
    /** Top of the physical viewport relative to this row for the current frame. */
    int viewportClipTopAmount;
    /** Final effective clipping (max of stack and viewport); never fed back as input. */
    int clipTopAmount;
    int clipBottomAmount;
    /** Native mClipToActualHeight: child-in-group transforms disable row-height clipping. */
    boolean clipToActualHeight = true;
    int notGoneIndex = -1;
    int location = LOCATION_UNKNOWN;
    boolean headsUpIsVisible;
    boolean hideSensitive;
    boolean inShelf;
    boolean transparent;
    /** Group membership limit, separate from viewport/geometry visibility. */
    boolean excludedByLimit;

    // Local layer targets. CHILD_BACKGROUND and CHILD_CONTENT are kept apart
    // because their curves differ by role/index in the recorded group event.
    float layerBackgroundScaleX = 1f;
    float layerBackgroundScaleY = 1f;
    float layerBackgroundAlpha = 1f;
    float layerContentScaleX = 1f;
    float layerContentScaleY = 1f;
    float layerContentAlpha = 1f;
    float layerHeaderAlpha = 1f;
    float layerHeaderTranslationY = 0f;

    void resetViewState(View view, int intrinsicHeight) {
        reset(view);
        height = Math.max(0, intrinsicHeight);
        stackClipTopAmount = 0;
        viewportClipTopAmount = 0;
        clipTopAmount = 0;
        clipBottomAmount = 0;
        clipToActualHeight = true;
        notGoneIndex = -1;
        location = LOCATION_UNKNOWN;
        headsUpIsVisible = false;
        hideSensitive = false;
        inShelf = false;
        transparent = false;
        excludedByLimit = false;
        layerBackgroundScaleX = 1f;
        layerBackgroundScaleY = 1f;
        layerBackgroundAlpha = 1f;
        layerContentScaleX = 1f;
        layerContentScaleY = 1f;
        layerContentAlpha = 1f;
        layerHeaderAlpha = 1f;
        layerHeaderTranslationY = 0f;
    }

    /** Immutable snapshot boundary; a transition never keeps mutable target objects. */
    ExpandableViewStatePort copy() {
        ExpandableViewStatePort result = new ExpandableViewStatePort();
        result.xTranslation = xTranslation;
        result.yTranslation = yTranslation;
        result.zTranslation = zTranslation;
        result.scaleX = scaleX;
        result.scaleY = scaleY;
        result.alpha = alpha;
        result.gone = gone;
        result.hidden = hidden;
        result.height = height;
        result.stackClipTopAmount = stackClipTopAmount;
        result.viewportClipTopAmount = viewportClipTopAmount;
        result.clipTopAmount = clipTopAmount;
        result.clipBottomAmount = clipBottomAmount;
        result.clipToActualHeight = clipToActualHeight;
        result.notGoneIndex = notGoneIndex;
        result.location = location;
        result.headsUpIsVisible = headsUpIsVisible;
        result.hideSensitive = hideSensitive;
        result.inShelf = inShelf;
        result.transparent = transparent;
        result.excludedByLimit = excludedByLimit;
        result.layerBackgroundScaleX = layerBackgroundScaleX;
        result.layerBackgroundScaleY = layerBackgroundScaleY;
        result.layerBackgroundAlpha = layerBackgroundAlpha;
        result.layerContentScaleX = layerContentScaleX;
        result.layerContentScaleY = layerContentScaleY;
        result.layerContentAlpha = layerContentAlpha;
        result.layerHeaderAlpha = layerHeaderAlpha;
        result.layerHeaderTranslationY = layerHeaderTranslationY;
        return result;
    }

    @Override void applyToView(View view) {
        updateEffectiveClipTop();
        super.applyToView(view);
        if (view instanceof StateTarget) ((StateTarget) view).applyStackState(this);
        int top = Math.max(0, Math.min(height, clipTopAmount));
        view.setClipBounds(clipToActualHeight
                && (top > 0 || clipBottomAmount > 0 || view.getHeight() > height)
                ? new Rect(0, top, view.getWidth(),
                        Math.max(top, height - Math.max(0, clipBottomAmount))) : null);
    }

    /** Merge kind: stack and viewport top clips take their maximum, never sum. */
    void updateEffectiveClipTop() {
        int effective = Math.max(stackClipTopAmount, viewportClipTopAmount);
        clipTopAmount = Math.max(0, Math.min(Math.max(0, height), effective));
    }
}

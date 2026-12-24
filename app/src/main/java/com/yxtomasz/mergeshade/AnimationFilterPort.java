package com.yxtomasz.mergeshade;

/**
 * Minimal port of the native AnimationFilter state used by removal/refill.
 *
 * <p>The filter table follows NotificationStackScrollLayout$AnimationEvent.FILTERS
 * as read from this ROM. Only bits observed in the removal trace are used by the
 * local StackMotionPort; the remaining fields keep the native merge semantics.</p>
 */
final class AnimationFilterPort {
    boolean animateAlpha;
    boolean animateX;
    boolean animateY;
    boolean animateZ;
    boolean animateHeight;
    boolean animateTopInset;
    boolean animateHideSensitive;
    boolean animateScale;
    boolean hasDelays;
    boolean hasGoToFullShadeEvent;
    long customDelay = -1L;

    /** Native combineFilter(): OR the flags and the animated-property set. */
    void combineFilter(AnimationFilterPort other) {
        if (other == null) return;
        animateAlpha |= other.animateAlpha;
        animateX |= other.animateX;
        animateY |= other.animateY;
        animateZ |= other.animateZ;
        animateHeight |= other.animateHeight;
        animateTopInset |= other.animateTopInset;
        animateHideSensitive |= other.animateHideSensitive;
        animateScale |= other.animateScale;
        hasDelays |= other.hasDelays;
    }

    /**
     * Native NotificationStackScrollLayout$AnimationEvent.FILTERS entries.
     * Types 0..17 match the ROM's packed-switch labels; only the types needed
     * by the local removal/refill path are exercised here.
     */
    static AnimationFilterPort forEventType(int animationType) {
        AnimationFilterPort filter = new AnimationFilterPort();
        switch (animationType) {
            case 0: // ADD
            case 1: // REMOVE
            case 6: // CHANGE_POSITION
            case 10: // GROUP_EXPANSION_CHANGED
                filter.animateAlpha = true;
                filter.animateHeight = true;
                filter.animateTopInset = true;
                filter.animateY = true;
                filter.animateZ = true;
                break;
            case 2: // REMOVE_SWIPED_OUT
            case 3: // TOP_PADDING_CHANGED
            case 9: // VIEW_RESIZE
            case 14: // HEADS_UP_OTHER
                filter.animateHeight = true;
                filter.animateTopInset = true;
                filter.animateY = true;
                filter.animateZ = true;
                break;
            case 4: // ACTIVATED_CHILD
                filter.animateZ = true;
                break;
            case 5: // DIMMED
                break;
            case 7: // GO_TO_FULL_SHADE
                filter.animateHeight = true;
                filter.animateTopInset = true;
                filter.animateY = true;
                filter.animateZ = true;
                filter.hasDelays = true;
                break;
            case 8: // HIDE_SENSITIVE
                filter.animateHideSensitive = true;
                break;
            case 11: // HEADS_UP_APPEAR
                filter.animateHeight = true;
                filter.animateTopInset = true;
                filter.animateY = true;
                filter.animateZ = true;
                filter.animateScale = true;
                break;
            case 12: // HEADS_UP_DISAPPEAR
                filter.animateHeight = true;
                filter.animateTopInset = true;
                filter.animateY = true;
                filter.animateZ = true;
                filter.animateScale = true;
                filter.animateAlpha = true;
                filter.hasDelays = true;
                break;
            case 13: // HEADS_UP_DISAPPEAR_CLICK
                filter.animateHeight = true;
                filter.animateTopInset = true;
                filter.animateY = true;
                filter.animateZ = true;
                filter.hasDelays = true;
                break;
            case 15: // EVERYTHING
                filter.animateAlpha = true;
                filter.animateHideSensitive = true;
                filter.animateHeight = true;
                filter.animateTopInset = true;
                filter.animateY = true;
                filter.animateZ = true;
                break;
            case 16: // HEADS_UP_CYCLING_OUT
            case 17: // HEADS_UP_CYCLING_IN
                filter.animateHeight = true;
                filter.animateTopInset = true;
                filter.animateY = true;
                filter.animateZ = true;
                filter.hasDelays = true;
                break;
            default:
                break;
        }
        return filter;
    }
}

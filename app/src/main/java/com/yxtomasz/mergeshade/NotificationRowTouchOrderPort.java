package com.yxtomasz.mergeshade;

/**
 * Pure port of the intercept term composition in
 * NotificationStackScrollLayoutController.TouchHandler.onInterceptTouchEvent (decompiled
 * lines 935-960). The host's Android view hierarchy currently supplies the individual
 * callbacks in the effective order Guts/long-press → ExpandHelper → NSSL scroll →
 * SwipeHelper; this port records the exact boolean gates so future wiring can pass the
 * real callback results instead of approximating them.
 */
final class NotificationRowTouchOrderPort {
    private NotificationRowTouchOrderPort() {
    }

    /** Native z, z2, z3, z4 terms and the final OR return value. */
    static final class Decision {
        final boolean longPressedSwipe;
        final boolean expand;
        final boolean scroll;
        final boolean swipe;
        final boolean intercepted;

        Decision(boolean longPressedSwipe, boolean expand, boolean scroll, boolean swipe) {
            this.longPressedSwipe = longPressedSwipe;
            this.expand = expand;
            this.scroll = scroll;
            this.swipe = swipe;
            this.intercepted = swipe || scroll || expand || longPressedSwipe;
        }
    }

    /**
     * @param longPressedView          mLongPressedView != null
     * @param swipeIsSwiping           mSwipeHelper.mIsSwiping
     * @param onlyScrolling            NSSL.getOnlyScrollingInThisMotion()
     * @param gutsExposed             NotificationGutsManager.mNotificationGutsExposed != null
     * @param expandControllerVisible  the notificationExpandController is visible
     * @param expandingNotification    NSSL.mExpandingNotification
     * @param expandedInThisMotion     NSSL.getExpandedInThisMotion()
     * @param disallowDismiss          NSSL.getDisallowDismissInThisMotion()
     * @param longPressedSwipeHandled  mSwipeHelper.onInterceptTouchEvent(ev) for z
     * @param expandHandled            expandHelper.onInterceptTouchEvent(ev)
     * @param scrollHandled            NSSL.onInterceptTouchEventScroll(ev)
     * @param swipeHandled             swipeHelper.onInterceptTouchEvent(ev) for z4
     */
    static Decision evaluate(boolean longPressedView,
                             boolean swipeIsSwiping,
                             boolean onlyScrolling,
                             boolean gutsExposed,
                             boolean expandControllerVisible,
                             boolean expandingNotification,
                             boolean expandedInThisMotion,
                             boolean disallowDismiss,
                             boolean isBeingDragged,
                             boolean longPressedSwipeHandled,
                             boolean expandHandled,
                             boolean scrollHandled,
                             boolean swipeHandled) {
        // z: the long-pressed view's already-open SwipeHelper lane.
        boolean z = longPressedView && longPressedSwipeHandled;
        // z2: ExpandHelper runs before the scroll gate, gated by Guts/long-press/only-scrolling.
        boolean z2 = longPressedView == false && !swipeIsSwiping && !onlyScrolling
                && !gutsExposed && expandHandled;
        // z3: NSSL's own scroll intercept.
        boolean z3 = longPressedView == false && !swipeIsSwiping && !expandingNotification
                && expandControllerVisible && scrollHandled;
        // z4: SwipeHelper's remaining case runs after the scroll gate.
        boolean z4 = !(longPressedView || isBeingDragged || expandingNotification
                || expandedInThisMotion || onlyScrolling || disallowDismiss)
                && swipeHandled;
        return new Decision(z, z2, z3, z4);
    }
}

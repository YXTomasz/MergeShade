package com.yxtomasz.mergeshade;

import java.util.List;

/**
 * Phase 1 port of the geometry predicates and per-gesture state used by native
 * NotificationStackScrollLayout's TouchHandler.
 *
 * <p>This class deliberately has no Android MotionEvent/View dependency yet. The first migration
 * step ports the contracts only; the event routing in NotificationOverlayView is unchanged until
 * a later step wires these methods into the actual dispatch path.
 */
final class NotificationStackTouchPort {
    // MotionEvent.ACTION_* selected values used by the native empty-space gate.
    static final int ACTION_DOWN = 0;
    static final int ACTION_UP = 1;
    static final int ACTION_MOVE = 2;
    static final int ACTION_CANCEL = 3;
    static final int ACTION_POINTER_UP = 6;
    // StatusBarState.SHADE / StatusBarState.KEYGUARD.
    static final int STATUS_BAR_STATE_SHADE = 0;
    static final int STATUS_BAR_STATE_KEYGUARD = 1;

    interface EmptySpaceClickListener {
        void onEmptySpaceClick(float x, float y);
    }

    /**
     * Snapshot of one NSSL child's geometry. Coordinates for isBelowLastNotification are in
     * NSSL-local space. Footer content coordinates are relative to the footer child, matching
     * FooterView.mContent's native convention.
     */
    static final class ChildGeometry {
        float x;
        float y;
        float actualHeight;
        float clipBottomAmount;
        float clipTopAmount;
        float topOverlap;
        float bottomOverlap;
        boolean visible = true;
        /** Native getChildAtPosition only accepts VISIBLE, while isBelow uses != GONE. */
        boolean interactive = true;
        boolean emptyShade;
        boolean footer;
        float footerContentLeft;
        float footerContentTop;
        float footerContentWidth;
        float footerContentHeight;
    }

    /**
     * Snapshot of the NSSL/panel geometry needed by the pure predicates.
     * nsslX uses the same horizontal coordinate space as sideEmptySpaceClicked's rawX parameter.
     */
    static final class Geometry {
        float nsslX;
        float nsslY;
        float nsslWidth;
        float sidePadding;
        float topPadding;
        float stackTranslation;
        float stackingBottom = Float.POSITIVE_INFINITY;
        float scrollableRegionFirst = Float.NaN;
        float scrollableRegionSecond = Float.NaN;
        float scrimTopPadding;
        int statusBarState = STATUS_BAR_STATE_SHADE;
    }

    // ---------------------------------------------------------------------------------------
    // Native NSSL fields. Set here in the same order/lifecycle as the native TouchHandler;
    // downstream steps attach drag/scroll logic to them. Not wired to real touch yet.
    // ---------------------------------------------------------------------------------------

    /** NSSL.mTouchIsClick */
    boolean mTouchIsClick;
    /** NSSL.mIsDownInPanel */
    boolean mIsDownInPanel;
    float mInitialTouchX;
    float mInitialTouchY;
    int mActivePointerId = -1;
    float mLastMotionY;
    float mDownX;
    boolean mIsBeingDragged;
    boolean mExpandedInThisMotion;
    boolean mOnlyScrollingInThisMotion;
    boolean mDisallowScrollingInThisMotion;
    boolean mDisallowDismissInThisMotion;
    boolean mScrolledToTopOnFirstDown;
    boolean mTouchSlopExceeded;
    boolean mTouchBeyondStackingBottom;
    boolean mTouchDiscardedByNumState;
    /** NSSLInjector.isDownInScrollableRegion, captured for the lifetime of one gesture. */
    boolean mIsDownInScrollableRegion;
    /** DOWN was below the last notification or in the native side gutter. */
    private boolean mInitialTouchInEmptySpace;

    /**
     * Port of NotificationStackScrollLayout.isBelowLastNotification.
     *
     * <p>All coordinates are NSSL-local. The last visible row that extends below the pointer
     * makes the point "inside content"; the footer uses its inner content rectangle instead;
     * an empty-shade view counts as empty immediately.
     */
    static boolean isBelowLastNotification(float x, float y, List<ChildGeometry> children,
                                           float stackTranslation, float topPadding) {
        if (children != null) {
            for (int i = children.size() - 1; i >= 0; i--) {
                ChildGeometry child = children.get(i);
                if (child == null || !child.visible) continue;
                if (child.y > y && !child.emptyShade) return false;
                boolean below = y > child.y + child.actualHeight
                        - Math.max(child.clipBottomAmount, child.bottomOverlap);
                if (child.footer) {
                    if (below) continue;
                    float localX = x - child.x;
                    float localY = y - child.y;
                    if (localX >= child.footerContentLeft
                            && localX <= child.footerContentLeft + child.footerContentWidth
                            && localY >= child.footerContentTop
                            && localY <= child.footerContentTop + child.footerContentHeight) {
                        return false;
                    }
                    // Native falls through to the next child for the footer's non-content area.
                    continue;
                }
                if (child.emptyShade) return true;
                if (!below) return false;
            }
        }
        return y > stackTranslation + topPadding;
    }

    /**
     * Port of NotificationStackScrollLayoutInjector.sideEmptySpaceClicked.
     * rawX must be in the same coordinate space as geometry.nsslX; y is the initial local
     * touch Y. The native strict comparisons are intentional (boundary is not in the gutter).
     */
    static boolean sideEmptySpaceClicked(float rawX, float y, Geometry geometry) {
        if (y <= geometry.topPadding + geometry.stackTranslation) return false;
        float nsslX = geometry.nsslX;
        float right = nsslX + geometry.nsslWidth;
        return rawX < nsslX + geometry.sidePadding
                || rawX > right - geometry.sidePadding;
    }

    /**
     * Port of NotificationPanelViewController.isInContentBounds.
     * x/y use the same coordinate space as geometry.nsslX (NSSL full width, including
     * sidePadding; side gutters are not excluded here).
     */
    static boolean isInContentBounds(float x, float y, Geometry geometry,
                                     List<ChildGeometry> children) {
        if (geometry.statusBarState == STATUS_BAR_STATE_KEYGUARD
                && (Float.isNaN(geometry.scrollableRegionFirst)
                    || y < geometry.scrollableRegionFirst)) {
            return false;
        }
        if (y > geometry.stackingBottom) return false;
        return !isBelowLastNotification(x - geometry.nsslX, y, children,
                        geometry.stackTranslation, geometry.topPadding)
                && x > geometry.nsslX
                && x < geometry.nsslX + geometry.nsslWidth;
    }

    /**
     * Port of NotificationStackScrollLayoutInjector.isInScrollableRegion.
     * Native tests whether scrollableRegion has enough height after scrimTopPadding, then
     * checks the touched y against the unscoped region bounds.
     */
    static boolean isInScrollableRegion(float y, Geometry geometry) {
        float first = geometry.scrollableRegionFirst;
        float second = geometry.scrollableRegionSecond;
        if (Float.isNaN(first) || Float.isNaN(second)) return false;
        if (first + geometry.scrimTopPadding >= second) return false;
        return y >= first && y <= second;
    }

    /** True when the gesture's DOWN satisfied either empty-space predicate. */
    boolean wasInitialTouchInEmptySpace() {
        return mInitialTouchInEmptySpace;
    }

    /**
     * NSSL.getChildAtPosition(x, y, false, false, true) for the local host: z3 means
     * x is the full NSSL width, while y is tested against the displayed row bounds.
     * The native method does not enforce mMinInteractionHeight when z == false.
     */
    static boolean hasChildAtPosition(float localX, float localY, Geometry geometry,
                                      List<ChildGeometry> children) {
        if (children == null || localX < 0f || localX > geometry.nsslWidth) return false;
        for (ChildGeometry child : children) {
            if (child == null || !child.visible || !child.interactive) continue;
            float top = child.y + Math.max(Math.max(0f, child.clipTopAmount), child.topOverlap);
            float bottom = child.y + child.actualHeight
                    - Math.max(child.clipBottomAmount, child.bottomOverlap);
            if (localY >= top && localY <= bottom) return true;
        }
        return false;
    }

    /**
     * Host touch-target gate for scroll/handoff. In addition to a literal child hit, a point in
     * the visual gap between two interactive rows belongs to the list content (the same way
     * isBelowLastNotification already treats gaps as inside content). The literal native
     * getChildAtPosition remains available above; the host's rows have no overlapping hit area
     * spanning the inter-row divider, so using only the literal hit creates a dead strip.
     */
    static boolean hasTouchTargetAt(float localX, float localY, Geometry geometry,
                                    List<ChildGeometry> children) {
        if (children == null || localX < 0f || localX > geometry.nsslWidth) return false;
        if (hasChildAtPosition(localX, localY, geometry, children)) return true;
        float previousBottom = Float.NEGATIVE_INFINITY;
        for (ChildGeometry child : children) {
            if (child == null || !child.visible || !child.interactive) continue;
            float top = child.y + Math.max(Math.max(0f, child.clipTopAmount), child.topOverlap);
            float bottom = child.y + child.actualHeight
                    - Math.max(child.clipBottomAmount, child.bottomOverlap);
            if (previousBottom != Float.NEGATIVE_INFINITY
                    && localY >= previousBottom && localY <= top) {
                return true;
            }
            previousBottom = Math.max(previousBottom, bottom);
        }
        return false;
    }

    /**
     * Port of NSSL.onInterceptTouchEventScroll. The host still owns the physical
     * scroll/fling after this returns true; this method owns only the native gates
     * and mIsBeingDragged lifecycle.
     *
     * @param scrollY host ScrollView's current scroll offset (not consumed in the
     *                decision itself; retained for native mScrolledToTopOnFirstDown)
     * @param flingInProgress native reads !mScroller.isFinished() on DOWN
     */
    boolean onInterceptTouchEventScroll(int action, float localX, float localY,
                                        int pointerId, float effectiveTouchSlop,
                                        int scrollY, boolean flingInProgress,
                                        Geometry geometry, List<ChildGeometry> children) {
        if (action == ACTION_DOWN) {
            mIsDownInScrollableRegion = isInScrollableRegion(localY, geometry);
        }
        if (!mIsDownInScrollableRegion) return false;
        if (action == ACTION_MOVE && mIsBeingDragged) return true;

        if (action == ACTION_DOWN) {
            // On this host this is the notification-center surface, not MIUI's
            // control-center branch, so native records ownScrollY == 0 here.
            mScrolledToTopOnFirstDown = scrollY == 0;
            if (!hasTouchTargetAt(localX, localY, geometry, children)) {
                mIsBeingDragged = false;
                mActivePointerId = -1;
                return false;
            }
            mLastMotionY = localY;
            mDownX = localX;
            mActivePointerId = pointerId;
            mIsBeingDragged = flingInProgress;
            return mIsBeingDragged;
        }

        if (action == ACTION_MOVE) {
            if (mActivePointerId == -1) return false;
            float dy = Math.abs(localY - mLastMotionY);
            float dx = Math.abs(localX - mDownX);
            if (dy > effectiveTouchSlop && dy > dx) {
                mIsBeingDragged = true;
                mLastMotionY = localY;
                mDownX = localX;
            }
            return mIsBeingDragged;
        }

        if (action == ACTION_UP || action == ACTION_CANCEL
                || action == ACTION_POINTER_UP) {
            mIsBeingDragged = false;
            mActivePointerId = -1;
        }
        return false;
    }

    /**
     * DOWN part of NSSL.onScrollTouch. This is the path that runs when onInterceptTouchEventScroll
     * rejected a no-child touch (for example the empty area below the last notification) but the
     * NSSL/ScrollView itself became the touch target, so its onTouchEvent can still claim the
     * gesture later. The native onScrollTouch DOWN loop accepts when there is at least one
     * notification row and the pointer is above the bottom empty margin. The host has no
     * separate empty margin (stackingBottom is the viewport bottom), so an in-region DOWN with
     * any visible interactive row is accepted. The top header band is part of the scrollable
     * region too; when Panel does not intercept it (not at bottom/Q S), this onTouchEvent
     * path is what lets the top band pull the list / top over-scroll.
     */
    boolean onScrollTouchDown(float localX, float localY, int pointerId,
                              Geometry geometry, List<ChildGeometry> children) {
        if (!isInScrollableRegion(localY, geometry)) return false;
        boolean hasRow = false;
        if (children != null) {
            for (ChildGeometry child : children) {
                if (child != null && child.visible && child.interactive) {
                    hasRow = true;
                    break;
                }
            }
        }
        if (!hasRow) return false;
        mLastMotionY = localY;
        mDownX = localX;
        mActivePointerId = pointerId;
        mIsBeingDragged = false;
        return true;
    }

    /** End the owner lock after BounceScrollView has consumed the matching UP/CANCEL. */
    void endScrollGesture() {
        mIsBeingDragged = false;
        mActivePointerId = -1;
    }

    /**
     * Port of NSSL.handleEmptySpaceClick. Returns true only when the native callback would fire.
     * The caller owns hit geometry and supplies the effective touch slop (native selects
     * touchSlop or touchSlop*slopMultiplier by MotionEvent classification).
     *
     * @param rawX current raw X for sideEmptySpaceClicked
     * @param localX/localY NSSL-local pointer coordinates
     */
    boolean handleEmptySpaceClick(int action, float rawX, float localX, float localY,
                                  float effectiveTouchSlop, Geometry geometry,
                                  List<ChildGeometry> children,
                                  EmptySpaceClickListener listener) {
        if (action == ACTION_DOWN) {
            // Native TouchHandler.onInterceptTouchEvent resets these before calling the handler.
            mTouchIsClick = true;
            mIsDownInPanel = false;
            mExpandedInThisMotion = false;
            mOnlyScrollingInThisMotion = false;
            mDisallowScrollingInThisMotion = false;
            mDisallowDismissInThisMotion = false;
            mInitialTouchX = localX;
            mInitialTouchY = localY;
        }

        float initialX = mInitialTouchX;
        float initialY = mInitialTouchY;
        boolean belowLast = isBelowLastNotification(initialX, initialY, children,
                geometry.stackTranslation, geometry.topPadding);
        boolean sideEmpty = sideEmptySpaceClicked(rawX, initialY, geometry);
        if (action == ACTION_DOWN) {
            mInitialTouchInEmptySpace = belowLast || sideEmpty;
        }

        if (action == ACTION_DOWN) {
            if (belowLast || sideEmpty) return false;
            mIsDownInPanel = true;
            return false;
        }
        if (action == ACTION_UP) {
            if (geometry.statusBarState == STATUS_BAR_STATE_KEYGUARD
                    || !mTouchIsClick || mIsDownInPanel) {
                return false;
            }
            if (belowLast || sideEmpty) {
                if (listener != null) listener.onEmptySpaceClick(initialX, initialY);
                return true;
            }
            return false;
        }
        if (action == ACTION_MOVE && mTouchIsClick) {
            if (Math.abs(localY - initialY) > effectiveTouchSlop
                    || Math.abs(localX - initialX) > effectiveTouchSlop) {
                mTouchIsClick = false;
            }
        }
        return false;
    }
}

package com.yxtomasz.mergeshade;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.List;

/**
 * Android/MotionEvent adapter for {@link NotificationStackTouchPort}.
 *
 * <p>The router snapshots the geometry of the views that are already displayed by the local
 * stack host. It does not introduce a second scroll owner: BounceScrollView asks this object
 * whether the native NSSL gate allows it to start, while the overlay asks it to run the native
 * empty-space-click gate before children see each event.
 *
 * <p>In phase 4 the native mTouchStartedInEmptyArea distinction is restored: empty-area
 * upward drag is handed to ExpandController, while an empty-area horizontal drag (and a
 * touchHeaderArea horizontal drag) is replayed to ControlCenterWindowViewImpl's existing
 * touch chain. This router never calls a switch controller itself.
 */
final class NotificationStackTouchRouter {
    interface Listener {
        void onEmptySpaceClick();
        /** Arm the existing ControlCenterExpandController for this gesture. */
        boolean beginExpandDrag();
        void changeExpand(float deltaY, float distanceFromDown, boolean finalChange);
        void finishExpandDrag(float velocityY);
        float maxExpandVelocity();
        boolean forwardToControlCenterPanel(MotionEvent event);
    }

    private final Context context;
    private final BounceScrollView scrollView;
    private final NotificationStackHostPort stack;
    private final Listener listener;
    private final NotificationStackTouchPort port = new NotificationStackTouchPort();
    private final NotificationStackTouchPort.Geometry geometry =
            new NotificationStackTouchPort.Geometry();
    private final List<NotificationStackTouchPort.ChildGeometry> children = new ArrayList<>();
    private final NotificationStackTouchPort.EmptySpaceClickListener emptyClickListener;

    private final NotificationPanelHandoffPort panelHandoff = new NotificationPanelHandoffPort();
    private boolean expandHandoffCaptured;
    private boolean expandChangeActive;
    private boolean startedExpandHandoffThisEvent;
    private float expandLastY;
    private float expandDownY;
    private VelocityTracker expandVelocity;
    /** Native empty-area start: vertical goes to ExpandController, horizontal to the hierarchy. */
    private boolean panelAreaCandidate;
    /** Native touchHeaderArea: only horizontal delegates to hierarchy; vertical is NSSL/Panel. */
    private boolean headerAreaCandidate;
    /** The horizontal decision has replayed the buffered gesture to the ControlCenter hierarchy. */
    private boolean panelHorizontalOwned;
    private boolean startedPanelHorizontalThisEvent;
    private final List<MotionEvent> panelTouchBuffer = new ArrayList<>();

    NotificationStackTouchRouter(Context context, BounceScrollView scrollView,
                                 NotificationStackHostPort stack, Listener listener) {
        this.context = context;
        this.scrollView = scrollView;
        this.stack = stack;
        this.listener = listener;
        this.emptyClickListener = (x, y) -> listener.onEmptySpaceClick();
    }

    /**
     * Called by BounceScrollView at DOWN after it has read its current fling state, before
     * cancelAnim() ends that fling. Native sets mOnlyScrollingInThisMotion from
     * !mScroller.isFinished() at this same point in TouchHandler.
     */
    void onDownWasScrolling(boolean wasScrolling) {
        if (wasScrolling) port.mOnlyScrollingInThisMotion = true;
    }

    boolean isOnlyScrollingInThisMotion() {
        return port.mOnlyScrollingInThisMotion;
    }

    /**
     * Real z4 gate from Native TouchHandler. The caller has already checked that the current
     * movement would start a row swipe; this composes it with the shared per-gesture state
     * through NotificationRowTouchOrderPort. ExpandHelper (z2) is out of the reduced scope
     * and is not consulted.
     */
    boolean canTreeRowBeginSwipe() {
        NotificationRowTouchOrderPort.Decision decision =
                NotificationRowTouchOrderPort.evaluate(
                        false, false, port.mOnlyScrollingInThisMotion, false, true, false,
                        port.mExpandedInThisMotion, port.mDisallowDismissInThisMotion,
                        port.mIsBeingDragged, false, false, false, true);
        return decision.swipe;
    }

    /** Runs before NotificationOverlayView dispatches an event to its children. */
    boolean beforeSuperDispatch(MotionEvent event) {
        int action = event.getActionMasked();
        snapshotGeometry();
        float rawX = event.getRawX();
        float rawY = event.getRawY();
        float localX = rawX - geometry.nsslX;
        float localY = rawY - geometry.nsslY;

        if (action == MotionEvent.ACTION_DOWN) {
            recycleExpandVelocity();
            expandVelocity = VelocityTracker.obtain();
        }
        if (expandVelocity != null) expandVelocity.addMovement(event);

        boolean clickFired = port.handleEmptySpaceClick(action, rawX, localX, localY,
                touchSlop(event), geometry, children, emptyClickListener);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL) {
            TouchTrace.ev("NSSL_EMPTY_GATE", "action=" + TouchTrace.actionName(action)
                    + " local=" + TouchTrace.fmt(localX) + "," + TouchTrace.fmt(localY)
                    + " click=" + port.mTouchIsClick
                    + " downInPanel=" + port.mIsDownInPanel
                    + " initialEmpty=" + port.wasInitialTouchInEmptySpace()
                    + " fired=" + clickFired);
        }

        startedExpandHandoffThisEvent = false;
        startedPanelHorizontalThisEvent = false;

        if (action == MotionEvent.ACTION_DOWN) {
            clearPanelTouchBuffer();
            panelHorizontalOwned = false;
        }
        if (panelHorizontalOwned) {
            listener.forwardToControlCenterPanel(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                panelHorizontalOwned = false;
                recycleExpandVelocity();
                clearPanelTouchBuffer();
            }
            return true;
        }

        if (action == MotionEvent.ACTION_DOWN) {
            expandHandoffCaptured = false;
            expandChangeActive = false;
            expandLastY = rawY;
            expandDownY = rawY;
            boolean startedOnContent = !port.wasInitialTouchInEmptySpace()
                    && NotificationStackTouchPort.hasTouchTargetAt(
                            localX, localY, geometry, children);
            panelAreaCandidate = isNativeEmptyAreaStart(rawX, localY);
            headerAreaCandidate = localY < geometry.topPadding;
            panelHandoff.onDown(startedOnContent, panelAreaCandidate, headerAreaCandidate,
                    scrollView.isAtBottomForHandoff(), rawX, rawY);
            if (panelAreaCandidate || headerAreaCandidate) {
                panelTouchBuffer.add(MotionEvent.obtain(event));
            }
        }

        if (action == MotionEvent.ACTION_MOVE && !expandHandoffCaptured
                && !port.mIsBeingDragged) {
            if (panelAreaCandidate || headerAreaCandidate) {
                panelTouchBuffer.add(MotionEvent.obtain(event));
            }
            int decision = panelHandoff.onMove(rawX, rawY, touchSlop(event));
            if (decision == NotificationPanelHandoffPort.DECISION_PANEL) {
                clearPanelTouchBuffer();
                if (listener.beginExpandDrag()) {
                    expandHandoffCaptured = true;
                    expandChangeActive = true;
                    expandLastY = rawY;
                    startedExpandHandoffThisEvent = true;
                    float firstDeltaY = rawY - expandDownY;
                    listener.changeExpand(firstDeltaY, 0f, false);
                    TouchTrace.ev("NSSL_PANEL_HANDOFF_START", "downY="
                            + TouchTrace.fmt(expandDownY) + " rawY=" + TouchTrace.fmt(rawY)
                            + " deltaY=" + TouchTrace.fmt(firstDeltaY));
                    return true;
                }
                TouchTrace.ev("NSSL_PANEL_HANDOFF_UNAVAILABLE",
                        "native ExpandController is not bound; NSSL keeps the gesture");
            } else if (decision == NotificationPanelHandoffPort.DECISION_PANEL_HORIZONTAL) {
                boolean forwarded = true;
                for (MotionEvent buffered : panelTouchBuffer) {
                    if (!listener.forwardToControlCenterPanel(buffered)) {
                        forwarded = false;
                        break;
                    }
                }
                clearPanelTouchBuffer();
                if (forwarded) {
                    panelHorizontalOwned = true;
                    startedPanelHorizontalThisEvent = true;
                    TouchTrace.ev("NSSL_PANEL_HORIZONTAL_HANDOFF",
                            "replayed=" + "down+preMoves+current to ControlCenterWindow");
                    return true;
                }
                TouchTrace.ev("CC_PANEL_FORWARD_UNAVAILABLE",
                        "ControlCenterWindow touch bridge is not bound");
            } else if (decision == NotificationPanelHandoffPort.DECISION_LIST) {
                clearPanelTouchBuffer();
                TouchTrace.ev("NSSL_PANEL_HANDOFF_DECLINED", "raw="
                        + TouchTrace.fmt(rawX) + "," + TouchTrace.fmt(rawY)
                        + " downAtBottom=" + scrollView.isAtBottomForHandoff());
            }
        }

        if (expandHandoffCaptured) {
            if (action == MotionEvent.ACTION_MOVE) {
                listener.changeExpand(rawY - expandLastY, 0f, false);
                expandLastY = rawY;
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                if (expandChangeActive) {
                    listener.changeExpand(rawY - expandLastY, rawY - expandDownY, true);
                }
                float vy = finishExpandVelocity();
                listener.finishExpandDrag(vy);
                TouchTrace.ev("NSSL_PANEL_HANDOFF_END", "canceled=false velocityY="
                        + TouchTrace.fmt(vy) + " totalY=" + TouchTrace.fmt(rawY - expandDownY));
                expandHandoffCaptured = false;
                expandChangeActive = false;
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                float vy = finishExpandVelocity();
                listener.finishExpandDrag(vy);
                TouchTrace.ev("NSSL_PANEL_HANDOFF_END", "canceled=true velocityY="
                        + TouchTrace.fmt(vy));
                expandHandoffCaptured = false;
                expandChangeActive = false;
                return true;
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            clearPanelTouchBuffer();
            recycleExpandVelocity();
        }
        return false;
    }

    boolean startedExpandHandoffThisEvent() {
        return startedExpandHandoffThisEvent;
    }

    boolean startedPanelHorizontalThisEvent() {
        return startedPanelHorizontalThisEvent;
    }

    boolean isExpandHandoffActive() {
        return expandHandoffCaptured;
    }

    private void clearPanelTouchBuffer() {
        for (MotionEvent event : panelTouchBuffer) event.recycle();
        panelTouchBuffer.clear();
    }

    private float finishExpandVelocity() {
        float vy = 0f;
        if (expandVelocity != null) {
            try {
                float max = listener.maxExpandVelocity();
                if (max > 0f && Float.isFinite(max)) {
                    expandVelocity.computeCurrentVelocity(1000, max);
                } else {
                    expandVelocity.computeCurrentVelocity(1000);
                }
                vy = expandVelocity.getYVelocity(0);
            } catch (Throwable ignored) {
                vy = 0f;
            }
        }
        recycleExpandVelocity();
        return vy;
    }

    private void recycleExpandVelocity() {
        if (expandVelocity != null) {
            expandVelocity.recycle();
            expandVelocity = null;
        }
    }

    /**
     * Called from BounceScrollView.onInterceptTouchEvent before normal ScrollView interception.
     * This method owns the NSSL gate; the Bounce view executes the resulting scroll.
     */
    boolean onInterceptTouchEventScroll(MotionEvent event) {
        // Native TouchHandler z3 requires !mSwipeHelper.mIsSwiping. After the z4 gate
        // let a row start swiping, NSSL must not become a scroll owner in that gesture.
        if (stack.hasRowSwipeInProgress()) return false;
        snapshotGeometry();
        float localX = event.getRawX() - geometry.nsslX;
        float localY = event.getRawY() - geometry.nsslY;
        int action = event.getActionMasked();
        boolean wasDragged = port.mIsBeingDragged;
        boolean intercepted = port.onInterceptTouchEventScroll(action, localX, localY,
                event.getPointerId(0), touchSlop(event), scrollView.getScrollY(), false,
                geometry, children);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL || wasDragged != intercepted) {
            TouchTrace.ev("NSSL_SCROLL_GATE", "action=" + TouchTrace.actionName(action)
                    + " local=" + TouchTrace.fmt(localX) + "," + TouchTrace.fmt(localY)
                    + " inRegion=" + port.mIsDownInScrollableRegion
                    + " dragged=" + port.mIsBeingDragged
                    + " intercepted=" + intercepted);
        }
        return intercepted;
    }

    /** BounceScrollView became its own touch target after onIntercept rejected the no-child DOWN. */
    void onScrollTouchDown(MotionEvent event) {
        snapshotGeometry();
        float localX = event.getRawX() - geometry.nsslX;
        float localY = event.getRawY() - geometry.nsslY;
        boolean accepted = port.onScrollTouchDown(localX, localY, event.getPointerId(0),
                geometry, children);
        TouchTrace.ev("NSSL_SCROLL_TOUCH_DOWN", "action=DOWN local="
                + TouchTrace.fmt(localX) + "," + TouchTrace.fmt(localY)
                + " accepted=" + accepted);
    }

    boolean isBeingDragged() {
        return port.mIsBeingDragged;
    }

    /** The overlay's left-edge extension lies outside the NSSL/ScrollView x span. */
    boolean isLeftOfNssl(float rawX) {
        return rawX < geometry.nsslX;
    }

    void endScrollGesture() {
        port.endScrollGesture();
    }

    private void snapshotGeometry() {
        int[] location = new int[2];
        scrollView.getLocationOnScreen(location);
        geometry.nsslX = location[0];
        geometry.nsslY = location[1];
        geometry.nsslWidth = scrollView.getWidth();
        geometry.sidePadding = ListMetrics.notificationSidePadding(context);
        geometry.topPadding = scrollView.getPaddingTop();
        geometry.stackTranslation = 0f;
        geometry.stackingBottom = scrollView.getHeight();
        geometry.scrollableRegionFirst = 0f;
        geometry.scrollableRegionSecond = scrollView.getHeight();
        geometry.scrimTopPadding = 0f;
        geometry.statusBarState = NotificationStackTouchPort.STATUS_BAR_STATE_SHADE;
        stack.appendTouchChildren(children, location[0], location[1]);
    }

    /**
     * Native TouchHandler records mTouchStartedInEmptyArea = !isInContentBounds(x, y).
     * isInContentBounds itself includes gaps, the side padding inside NSSL's width and the
     * top band; below-last (for the whole width, including side padding) and points outside
     * the NSSL width are empty. The top band is tracked separately via touchHeaderArea and
     * must not be folded into this flag.
     */
    private boolean isNativeEmptyAreaStart(float rawX, float localY) {
        return !NotificationStackTouchPort.isInContentBounds(rawX, localY,
                geometry, children);
    }

    /** Native handleEmptySpaceClick uses the ambiguous-handedness multiplier for stylus events. */
    private float touchSlop(MotionEvent event) {
        ViewConfiguration configuration = ViewConfiguration.get(context);
        float slop = configuration.getScaledTouchSlop();
        try {
            if (event.getClassification() == 1) {
                return slop * configuration.getScaledAmbiguousGestureMultiplier();
            }
        } catch (Throwable ignored) {
            // Older framework builds do not expose stylus classification.
        }
        return slop;
    }
}

package com.yxtomasz.mergeshade;

/**
 * Panel-layer decision rules kept outside the NSSL state machine:
 * <ul>
 *   <li>card content: bottom + first effective upward movement hands off (stage 3);</li>
 *   <li>native mTouchStartedInEmptyArea: cumulative upward over slop hands off, horizontal
 *       delegates to the ControlCenter hierarchy, downward stays undecided until NSSL's own
 *       onTouchEvent path claims it (or a later cumulative upward intervenes);</li>
 *   <li>canCollapsePanelOnTouch: already at bottom + upward hands off from header/gutter too;</li>
 *   <li>touchHeaderArea: horizontal delegates to the hierarchy, vertical stays NSSL/panel.</li>
 * </ul>
 */
final class NotificationPanelHandoffPort {
    static final int DECISION_NONE = 0;
    static final int DECISION_LIST = 1;
    static final int DECISION_PANEL = 2;
    static final int DECISION_PANEL_HORIZONTAL = 3;

    private boolean armed;
    private boolean startedOnContent;
    private boolean panelArea;
    private boolean headerArea;
    private boolean downAtBottom;
    private boolean decided;
    private float downX;
    private float downY;

    void onDown(boolean startedOnContent, boolean panelArea, boolean headerArea,
                boolean downAtBottom, float rawX, float rawY) {
        this.armed = true;
        this.startedOnContent = startedOnContent;
        this.panelArea = panelArea;
        this.headerArea = headerArea;
        this.downAtBottom = downAtBottom;
        this.decided = false;
        this.downX = rawX;
        this.downY = rawY;
    }

    /** Called for every MOVE until a decision is made. */
    int onMove(float rawX, float rawY, float effectiveTouchSlop) {
        if (!armed || decided) return DECISION_NONE;
        float dx = rawX - downX;
        float dy = rawY - downY;
        float absX = Math.abs(dx);
        float absY = Math.abs(dy);
        if (panelArea) {
            // NotificationPanelViewController.TouchHandler's empty-area branch only begins
            // tracking on a cumulative upward move: f7 < -touchSlop and |dy| > |dx|.
            // A downward-first empty gesture stays undecided, so a later cumulative upward
            // move in the same gesture can still take it; it is not owned by NSSL.
            if (absY > effectiveTouchSlop && absY > absX && dy < 0f) {
                decided = true;
                return DECISION_PANEL;
            }
            if (absX > effectiveTouchSlop && absX >= absY) {
                decided = true;
                return DECISION_PANEL_HORIZONTAL;
            }
            return DECISION_NONE;
        }
        // NVP.TouchHandler only starts an expand/collapse handoff when the vertical
        // displacement exceeds slop and is strictly larger than the horizontal one.
        if (absY > effectiveTouchSlop && absY > absX) {
            decided = true;
            // canCollapsePanelOnTouch() is true when the stack is already at its bottom (or
            // QS is expanded in the native Shade). Its upward condition alone can start a
            // Panel collapse even when the start is in the top header band or side gutter.
            if (downAtBottom && dy < 0f) return DECISION_PANEL;
            if (startedOnContent) {
                return downAtBottom && dy < 0f ? DECISION_PANEL : DECISION_LIST;
            }
            return DECISION_LIST;
        }
        // The user confirmed that a first effective horizontal movement (or downward
        // movement) also consumes this gesture's chance for a bottom-up handoff.
        if (absX > effectiveTouchSlop && absX >= absY) {
            decided = true;
            return headerArea ? DECISION_PANEL_HORIZONTAL : DECISION_LIST;
        }
        return DECISION_NONE;
    }

    boolean isDecided() {
        return decided;
    }

    void onUpOrCancel() {
        armed = false;
    }
}

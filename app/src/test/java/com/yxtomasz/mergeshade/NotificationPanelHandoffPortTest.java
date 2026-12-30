package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

/** NSSL -> existing ExpandController bottom-up first-effective-movement rule. */
public class NotificationPanelHandoffPortTest {
    private static NotificationPanelHandoffPort down(boolean content, boolean bottom) {
        NotificationPanelHandoffPort port = new NotificationPanelHandoffPort();
        port.onDown(content, !content, false, bottom, 500f, 1000f);
        return port;
    }

    @Test
    public void bottomContentUpwardsFirstEffectiveMoveHandsOffOnce() {
        NotificationPanelHandoffPort p = down(true, true);
        assertEquals(NotificationPanelHandoffPort.DECISION_NONE,
                p.onMove(500f, 995f, 8f));
        assertEquals(NotificationPanelHandoffPort.DECISION_PANEL,
                p.onMove(500f, 990f, 8f));
        assertEquals("the decision is made once; later NSSL moves cannot re-open it",
                NotificationPanelHandoffPort.DECISION_NONE,
                p.onMove(500f, 900f, 8f));
    }

    @Test
    public void bottomContentDownwardsFirstMoveBelongsToNssl() {
        NotificationPanelHandoffPort p = down(true, true);
        assertEquals(NotificationPanelHandoffPort.DECISION_LIST,
                p.onMove(500f, 1012f, 8f));
        assertEquals("a reverse upward move in the same gesture cannot hand off",
                NotificationPanelHandoffPort.DECISION_NONE,
                p.onMove(500f, 990f, 8f));
    }

    @Test
    public void horizontalFirstMoveConsumesTheHandoffChance() {
        NotificationPanelHandoffPort p = down(true, true);
        assertEquals(NotificationPanelHandoffPort.DECISION_LIST,
                p.onMove(512f, 1003f, 8f));
        assertEquals(NotificationPanelHandoffPort.DECISION_NONE,
                p.onMove(512f, 950f, 8f));
    }

    @Test
    public void notAtBottomOnDownNeverHandsOffAfterScrollingToTheEnd() {
        NotificationPanelHandoffPort p = down(true, false);
        assertEquals(NotificationPanelHandoffPort.DECISION_LIST,
                p.onMove(500f, 990f, 8f));
        assertEquals(NotificationPanelHandoffPort.DECISION_NONE,
                p.onMove(500f, 900f, 8f));
    }

    @Test
    public void panelAreaVerticalStaysWithPanelPortButHorizontalDelegatesToHierarchy() {
        NotificationPanelHandoffPort p = down(false, true);
        assertEquals(NotificationPanelHandoffPort.DECISION_PANEL,
                p.onMove(500f, 990f, 8f));
        p = down(false, true);
        assertEquals("empty-area downward first is not a handoff; it also must not decide for NSSL",
                NotificationPanelHandoffPort.DECISION_NONE,
                p.onMove(500f, 1010f, 8f));
        assertFalse(p.isDecided());
        assertEquals("cumulative upward later in the same gesture still reaches Panel",
                NotificationPanelHandoffPort.DECISION_PANEL,
                p.onMove(500f, 980f, 8f));
        p = down(false, true);
        assertEquals(NotificationPanelHandoffPort.DECISION_PANEL_HORIZONTAL,
                p.onMove(512f, 1003f, 8f));
        p = down(false, true);
        assertEquals(NotificationPanelHandoffPort.DECISION_PANEL_HORIZONTAL,
                p.onMove(490f, 1003f, 8f));
    }

    @Test
    public void topBandOrSideGutterCollapsesOnUpAtBottomLikeCanCollapsePanelOnTouch() {
        // Neither empty-area flag nor content hit: this is the top header band / side gutter.
        NotificationPanelHandoffPort p = new NotificationPanelHandoffPort();
        p.onDown(false, false, true, true, 500f, 1000f);
        assertEquals(NotificationPanelHandoffPort.DECISION_PANEL,
                p.onMove(500f, 980f, 8f));

        p = new NotificationPanelHandoffPort();
        p.onDown(false, false, true, false, 500f, 1000f);
        assertEquals("not at bottom and not empty area: canCollapsePanelOnTouch is false",
                NotificationPanelHandoffPort.DECISION_LIST,
                p.onMove(500f, 980f, 8f));

        // touchHeaderArea participates in native's horizontal allow-parent-intercept rule.
        p = new NotificationPanelHandoffPort();
        p.onDown(false, false, true, true, 500f, 1000f);
        assertEquals(NotificationPanelHandoffPort.DECISION_PANEL_HORIZONTAL,
                p.onMove(520f, 1000f, 8f));
        p = new NotificationPanelHandoffPort();
        p.onDown(false, false, true, false, 500f, 1000f);
        assertEquals(NotificationPanelHandoffPort.DECISION_PANEL_HORIZONTAL,
                p.onMove(480f, 1000f, 8f));
    }

    @Test
    public void verticalMustStrictlyExceedSlopAndHorizontalDistance() {
        NotificationPanelHandoffPort p = down(true, true);
        assertEquals(NotificationPanelHandoffPort.DECISION_NONE,
                p.onMove(500f, 992f, 8f));
        p = down(true, true);
        // Equal vertical/horizontal displacement fails the native strict `abs(dy) > abs(dx)`
        // test and therefore belongs to the list/horizontal path, not the panel handoff.
        assertEquals(NotificationPanelHandoffPort.DECISION_LIST,
                p.onMove(520f, 980f, 8f));
    }

    @Test
    public void newDownRearmsTheDecision() {
        NotificationPanelHandoffPort p = down(true, true);
        assertEquals(NotificationPanelHandoffPort.DECISION_LIST,
                p.onMove(500f, 1012f, 8f));
        p.onUpOrCancel();
        p.onDown(true, false, false, true, 500f, 1000f);
        assertEquals(NotificationPanelHandoffPort.DECISION_PANEL,
                p.onMove(500f, 988f, 8f));
    }
}

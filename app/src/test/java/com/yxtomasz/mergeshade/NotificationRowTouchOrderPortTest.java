package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Native TouchHandler z / z2 / z3 / z4 intercept composition. */
public class NotificationRowTouchOrderPortTest {
    private static NotificationRowTouchOrderPort.Decision evaluate(
            boolean longPressedView, boolean swipeIsSwiping, boolean onlyScrolling,
            boolean gutsExposed, boolean expandVisible, boolean expanding,
            boolean expandedInMotion, boolean disallowDismiss, boolean dragged,
            boolean zResult, boolean z2Result, boolean z3Result, boolean z4Result) {
        return NotificationRowTouchOrderPort.evaluate(longPressedView, swipeIsSwiping,
                onlyScrolling, gutsExposed, expandVisible, expanding, expandedInMotion,
                disallowDismiss, dragged, zResult, z2Result, z3Result, z4Result);
    }

    @Test
    public void expandAndScrollNeedNoLongPressNoSwipingNoGutsAndNoOnlyScrolling() {
        NotificationRowTouchOrderPort.Decision d = evaluate(false, false, false,
                false, true, false, false, false, false,
                false, true, true, true);
        assertTrue(d.expand);
        assertTrue(d.scroll);
        assertTrue(d.swipe);
        assertTrue(d.intercepted);

        d = evaluate(false, false, true, false, true, false, false, false, false,
                false, true, true, true);
        assertFalse("onlyScrolling gates z2/z4 but not z3", d.expand);
        assertTrue(d.scroll);
        assertFalse(d.swipe);
    }

    @Test
    public void exposedGutsBlocksExpandButNotTheScrollTerm() {
        NotificationRowTouchOrderPort.Decision d = evaluate(false, false, false,
                true, true, false, false, false, false,
                false, true, true, false);
        assertFalse(d.expand);
        assertTrue(d.scroll);
        assertTrue(d.intercepted);
    }

    @Test
    public void draggedExpandedOrDisallowedDismissBlocksOnlySwipeTerm() {
        assertFalse(evaluate(false, false, false, false, true, false, false, false, true,
                false, false, false, true).swipe);
        assertFalse(evaluate(false, false, false, false, true, false, true, false, false,
                false, false, false, true).swipe);
        assertFalse(evaluate(false, false, false, false, true, false, false, true, false,
                false, false, false, true).swipe);
    }

    @Test
    public void longPressedLaneIsOnlyTheLongPressedSwipeTerm() {
        NotificationRowTouchOrderPort.Decision d = evaluate(true, false, false,
                false, true, false, false, false, false,
                true, true, true, true);
        assertTrue(d.longPressedSwipe);
        assertFalse("z2 requires no long-pressed view", d.expand);
        assertFalse("z3 requires no long-pressed view", d.scroll);
        assertFalse("z4 requires no long-pressed view", d.swipe);
        assertTrue(d.intercepted);
    }
}

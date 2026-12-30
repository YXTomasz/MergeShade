package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** ExpandableNotificationRow$1.onClick branch selection. */
public class NotificationRowClickPortTest {
    @Test
    public void onlyCollapsedTopLevelRowWithClickToListReturnsEarly() {
        assertEquals(NotificationRowClickPort.Outcome.CLICK_TO_LIST,
                NotificationRowClickPort.decide(false, false, false, true));
        assertEquals(NotificationRowClickPort.Outcome.TOGGLE_EXPANSION,
                NotificationRowClickPort.decide(true, false, false, true));
        assertEquals(NotificationRowClickPort.Outcome.TOGGLE_EXPANSION,
                NotificationRowClickPort.decide(false, true, false, true));
        assertEquals(NotificationRowClickPort.Outcome.TOGGLE_EXPANSION,
                NotificationRowClickPort.decide(false, false, true, true));
        assertEquals(NotificationRowClickPort.Outcome.TOGGLE_EXPANSION,
                NotificationRowClickPort.decide(false, false, false, false));
    }

    @Test
    public void publicModeEarlyReturnGate() {
        assertTrue(NotificationRowClickPort.shouldIgnoreToggle(true));
        assertFalse(NotificationRowClickPort.shouldIgnoreToggle(false));
    }
}

package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Group child visibility/clipping rules stay stable across animation changes. */
public class GroupClipPortTest {
    @Test
    public void beyondVisibleBottomOrLimitIsHiddenWhenNoGroupTransitionOwnsIt() {
        assertTrue(GroupClipPort.hidden(200, 180, false, false));
        assertTrue(GroupClipPort.hidden(20, 180, true, false));
        assertFalse(GroupClipPort.hidden(20, 180, false, false));
    }

    @Test
    public void groupTransitionOwnerKeepsLimitChildrenAvailableForItsFadeTrack() {
        assertFalse(GroupClipPort.hidden(20, 180, true, true));
        assertTrue(GroupClipPort.hidden(200, 180, false, true));
    }

    @Test
    public void bottomClipNeverExceedsChildHeight() {
        assertEquals(0, GroupClipPort.clipBottom(20, 100, 180, false, false));
        assertEquals(20, GroupClipPort.clipBottom(100, 100, 180, false, false));
        assertEquals(100, GroupClipPort.clipBottom(200, 100, 180, false, true));
        assertEquals(0, GroupClipPort.clipBottom(200, 100, 180, true, false));
    }

    @Test
    public void owningGroupTransitionDisablesChildClipToActualHeight() {
        assertFalse(GroupClipPort.clipsToActualHeight(true));
        assertTrue(GroupClipPort.clipsToActualHeight(false));
    }
}

package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StatusBarControlCenterEntryTest {
    @Test public void routesOnlyInteractiveUnlockedStatusBarWhenEnabled() {
        assertTrue(StatusBarControlCenterEntry.shouldRoute(
                "status_bar", true, false, true));
        assertFalse("other touch sources stay native",
                StatusBarControlCenterEntry.shouldRoute("notif_shade", true, false, true));
        assertFalse("disabled feature stays native",
                StatusBarControlCenterEntry.shouldRoute("status_bar", false, false, true));
        assertFalse("keyguard stays native",
                StatusBarControlCenterEntry.shouldRoute("status_bar", true, true, true));
        assertFalse("screen off stays native",
                StatusBarControlCenterEntry.shouldRoute("status_bar", true, false, false));
    }
}

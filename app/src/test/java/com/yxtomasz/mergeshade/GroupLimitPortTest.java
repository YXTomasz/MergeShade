package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Native max-visible-children fallback values for group branches. */
public class GroupLimitPortTest {
    @Test
    public void nativeStableLimitWins() {
        assertEquals(4, GroupLimitPort.allowed(4, false, false, false));
        assertEquals(0, GroupLimitPort.allowed(0, true, true, true));
    }

    @Test
    public void bundleCollapsedHasNoPreviewAndExpandedAllowsFifty() {
        assertEquals(0, GroupLimitPort.allowed(-1, true, false, true));
        assertEquals(50, GroupLimitPort.allowed(-1, true, true, true));
    }

    @Test
    public void normalAndBundledGroupsFollowCollapsedExpandedConstants() {
        assertEquals(3, GroupLimitPort.allowed(-1, false, false, false));
        assertEquals(5, GroupLimitPort.allowed(-1, false, false, true));
        assertEquals(10, GroupLimitPort.allowed(-1, false, true, false));
        assertEquals(10, GroupLimitPort.allowed(-1, false, true, true));
    }
}

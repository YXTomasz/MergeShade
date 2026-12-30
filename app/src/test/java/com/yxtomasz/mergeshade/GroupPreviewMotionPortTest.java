package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GroupPreviewMotionPortTest {
    @Test public void classicNormalExpansionAndCollapseUseNative210msFade() {
        assertEquals(210L, GroupPreviewMotionPort.NATIVE_FADE_DURATION_MS);
        assertEquals(GroupPreviewMotionPort.DIRECTION_FADE_OUT,
                GroupPreviewMotionPort.direction(true));
        assertEquals(GroupPreviewMotionPort.DIRECTION_FADE_IN,
                GroupPreviewMotionPort.direction(false));
    }
}

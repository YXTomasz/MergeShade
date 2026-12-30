package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GroupContentFadePortTest {
    @Test public void firstChildFullContentUsesNative210msCrossFade() {
        assertEquals(210L, GroupContentFadePort.NATIVE_FADE_DURATION_MS);
        assertEquals(GroupContentFadePort.DIRECTION_FADE_IN,
                GroupContentFadePort.direction(true));
        assertEquals(GroupContentFadePort.DIRECTION_FADE_OUT,
                GroupContentFadePort.direction(false));
    }
}

package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GroupPreviewMotionPortTest {
    @Test public void groupClockMapsToNativeLinearTransformationWindow() {
        assertEquals(0f, GroupPreviewMotionPort.transformationAmount(0f), 0f);
        assertEquals(550f / 2f / 360f,
                GroupPreviewMotionPort.transformationAmount(0.5f), 1e-6f);
        // The native 360ms helper has finished before the 550ms group window.
        assertEquals(1f, GroupPreviewMotionPort.transformationAmount(360f / 550f), 1e-6f);
        assertEquals(1f, GroupPreviewMotionPort.transformationAmount(1f), 0f);
    }
}

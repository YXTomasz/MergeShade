package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ChildDrawingOrderPortTest {
    @Test public void drawsChildrenBottomToTopThenHeaderWithoutDroppingFirstChild() {
        int[] viewIndexes = {1, 2, 3, 4, 5};
        int[] actual = new int[6];
        for (int i = 0; i < actual.length; i++) {
            actual[i] = ChildDrawingOrderPort.order(6, 0, viewIndexes, i);
        }
        int[] expected = {5, 4, 3, 2, 1, 0};
        for (int i = 0; i < expected.length; i++) {
            assertEquals("drawing position " + i, expected[i], actual[i]);
        }
    }

    @Test public void appIconOverlayDrawsLastWithoutBreakingChildPermutation() {
        int[] viewIndexes = {1, 2, 3, 4, 5};
        int[] actual = new int[7];
        for (int i = 0; i < actual.length; i++) {
            actual[i] = ChildDrawingOrderPort.orderWithOverlay(7, 0, 6, viewIndexes, i);
        }
        int[] expected = {5, 4, 3, 2, 1, 0, 6};
        for (int i = 0; i < expected.length; i++) {
            assertEquals("drawing position " + i, expected[i], actual[i]);
        }
    }
}

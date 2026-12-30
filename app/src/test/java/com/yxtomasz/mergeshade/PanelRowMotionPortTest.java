package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PanelRowMotionPortTest {
    @Test public void appearanceStartsAllRowsAtTheSameTopClusterAndEndsAtTheirRowY() {
        float rowY0 = 0f;
        float rowY1 = 264f;
        float rowY2 = 520f;
        float half0 = 94f;
        float half1 = 121.5f;
        float small = -47f;

        assertEquals(small - half0, PanelRowMotionPort.translationY(
                rowY0, half0, small, 0f), 0.001f);
        assertEquals(small - half1, PanelRowMotionPort.translationY(
                rowY1, half1, small, 0f), 0.001f);

        // At T=1 the common small offset is fully faded out.
        assertEquals(rowY0, PanelRowMotionPort.translationY(
                rowY0, half0, small, 1f), 0.001f);
        assertEquals(rowY1, PanelRowMotionPort.translationY(
                rowY1, half1, small, 1f), 0.001f);
        assertEquals(rowY2, PanelRowMotionPort.translationY(
                rowY2, half1, small, 1f), 0.001f);
    }

    @Test public void commonSmallOffsetCancelsFromRowSpacing() {
        float t = 0.3f;
        float rowY0 = 0f;
        float rowY1 = 264f;
        float half = 110f;

        float a0 = PanelRowMotionPort.translationY(rowY0, half, -47f, t);
        float a1 = PanelRowMotionPort.translationY(rowY1, half, -47f, t);
        float b0 = PanelRowMotionPort.translationY(rowY0, half, 20f, t);
        float b1 = PanelRowMotionPort.translationY(rowY1, half, 20f, t);
        assertEquals(a1 - a0, b1 - b0, 0.001f);
        assertTrue(a1 - a0 < rowY1);
    }

    @Test public void intermediateExpandTransYCompressesSpacingByItsProgress() {
        float half = 100f;
        float t = 0.3f;
        float y0 = PanelRowMotionPort.translationY(300f, half, 0f, t);
        float y1 = PanelRowMotionPort.translationY(600f, half, 0f, t);
        assertEquals(0.3f * 300f, y1 - y0, 0.001f);
        assertTrue(y1 - y0 < 300f);
    }

    @Test public void cardScaleRunsFromNativeHalfToFull() {
        assertEquals(0.5f, PanelRowMotionPort.cardScale(0f), 0.001f);
        assertEquals(0.75f, PanelRowMotionPort.cardScale(0.5f), 0.001f);
        assertEquals(1f, PanelRowMotionPort.cardScale(1f), 0.001f);
    }
}

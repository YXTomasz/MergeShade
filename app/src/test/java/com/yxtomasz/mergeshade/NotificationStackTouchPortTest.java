package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Native NSSL empty-space / content-bounds / scrollable-region contracts. */
public class NotificationStackTouchPortTest {
    private static NotificationStackTouchPort.ChildGeometry row(float y, float height) {
        NotificationStackTouchPort.ChildGeometry child =
                new NotificationStackTouchPort.ChildGeometry();
        child.y = y;
        child.actualHeight = height;
        return child;
    }

    private static NotificationStackTouchPort.ChildGeometry footer(float x, float y,
                                                                    float height) {
        NotificationStackTouchPort.ChildGeometry child = row(y, height);
        child.x = x;
        child.footer = true;
        child.footerContentLeft = 10f;
        child.footerContentTop = 20f;
        child.footerContentWidth = 100f;
        child.footerContentHeight = 30f;
        return child;
    }

    private static NotificationStackTouchPort.Geometry geometry() {
        NotificationStackTouchPort.Geometry g = new NotificationStackTouchPort.Geometry();
        g.nsslX = 100f;
        g.nsslWidth = 800f;
        g.sidePadding = 20f;
        g.topPadding = 50f;
        g.stackTranslation = 0f;
        g.stackingBottom = 900f;
        g.scrollableRegionFirst = 100f;
        g.scrollableRegionSecond = 800f;
        g.scrimTopPadding = 20f;
        return g;
    }

    @Test
    public void belowLastNotificationIsFalseInsideRowsAndGaps() {
        List<NotificationStackTouchPort.ChildGeometry> children = Arrays.asList(
                row(100f, 200f), row(350f, 200f));
        float top = 50f;

        assertFalse(NotificationStackTouchPort.isBelowLastNotification(
                500f, 20f, children, 0f, top));
        assertFalse(NotificationStackTouchPort.isBelowLastNotification(
                500f, 150f, children, 0f, top));
        assertFalse("the gap below an upper row is still inside content",
                NotificationStackTouchPort.isBelowLastNotification(
                        500f, 310f, children, 0f, top));
        assertFalse(NotificationStackTouchPort.isBelowLastNotification(
                500f, 500f, children, 0f, top));
        assertFalse("exactly at the last bottom is not below",
                NotificationStackTouchPort.isBelowLastNotification(
                        500f, 550f, children, 0f, top));
        assertTrue(NotificationStackTouchPort.isBelowLastNotification(
                500f, 551f, children, 0f, top));
    }

    @Test
    public void touchHandlerDownResetsPerGesturePolicyFlags() {
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        port.mExpandedInThisMotion = true;
        port.mOnlyScrollingInThisMotion = true;
        port.mDisallowScrollingInThisMotion = true;
        port.mDisallowDismissInThisMotion = true;

        port.handleEmptySpaceClick(NotificationStackTouchPort.ACTION_DOWN,
                150f, 50f, 100f, 8f, geometry(),
                Collections.singletonList(row(100f, 200f)), null);

        assertFalse(port.mExpandedInThisMotion);
        assertFalse(port.mOnlyScrollingInThisMotion);
        assertFalse(port.mDisallowScrollingInThisMotion);
        assertFalse(port.mDisallowDismissInThisMotion);
        assertTrue(port.mTouchIsClick);
    }

    @Test
    public void belowLastNotificationUsesClipBottomAndBottomOverlap() {
        NotificationStackTouchPort.ChildGeometry child = row(100f, 200f);
        child.clipBottomAmount = 120f;
        assertFalse(NotificationStackTouchPort.isBelowLastNotification(
                500f, 180f, Collections.singletonList(child), 0f, 0f));
        assertTrue(NotificationStackTouchPort.isBelowLastNotification(
                500f, 181f, Collections.singletonList(child), 0f, 0f));

        child = row(100f, 200f);
        child.bottomOverlap = 20f;
        assertFalse(NotificationStackTouchPort.isBelowLastNotification(
                500f, 280f, Collections.singletonList(child), 0f, 0f));
        assertTrue(NotificationStackTouchPort.isBelowLastNotification(
                500f, 281f, Collections.singletonList(child), 0f, 0f));
    }

    @Test
    public void belowLastNotificationTreatsFooterContentAsContentButItsOutsideAsEmpty() {
        NotificationStackTouchPort.ChildGeometry footer = footer(50f, 100f, 200f);
        List<NotificationStackTouchPort.ChildGeometry> children =
                Collections.singletonList(footer);

        // x=60 is footer-local 10, y=125 is footer-local 25: inside mContent.
        assertFalse(NotificationStackTouchPort.isBelowLastNotification(
                60f, 125f, children, 0f, 0f));
        // Outside the content rectangle but still inside the footer's vertical bounds.
        assertTrue(NotificationStackTouchPort.isBelowLastNotification(
                200f, 125f, children, 0f, 0f));
        // Below the footer entirely.
        assertTrue(NotificationStackTouchPort.isBelowLastNotification(
                60f, 301f, children, 0f, 0f));
    }

    @Test
    public void emptyShadeCountsAsEmptyEvenAboveItsTopAndHiddenChildrenAreSkipped() {
        NotificationStackTouchPort.ChildGeometry empty =
                new NotificationStackTouchPort.ChildGeometry();
        empty.y = 100f;
        empty.actualHeight = 100f;
        empty.emptyShade = true;
        assertTrue(NotificationStackTouchPort.isBelowLastNotification(
                500f, 10f, Collections.singletonList(empty), 0f, 50f));

        NotificationStackTouchPort.ChildGeometry hidden = row(100f, 500f);
        hidden.visible = false;
        assertTrue("a hidden child does not cover the point",
                NotificationStackTouchPort.isBelowLastNotification(
                        500f, 200f, Collections.singletonList(hidden), 0f, 50f));
    }

    @Test
    public void sideEmptySpaceUsesVerticalGateAndStrictGutterBoundaries() {
        NotificationStackTouchPort.Geometry g = geometry();
        float y = 200f;
        assertFalse("not above the top padding",
                NotificationStackTouchPort.sideEmptySpaceClicked(0f, 50f, g));
        assertTrue(NotificationStackTouchPort.sideEmptySpaceClicked(119f, y, g));
        assertFalse("gutter boundary itself is not empty",
                NotificationStackTouchPort.sideEmptySpaceClicked(120f, y, g));
        assertFalse(NotificationStackTouchPort.sideEmptySpaceClicked(500f, y, g));
        assertFalse(NotificationStackTouchPort.sideEmptySpaceClicked(880f, y, g));
        assertTrue(NotificationStackTouchPort.sideEmptySpaceClicked(881f, y, g));
    }

    @Test
    public void scrollableRegionUsesNativeScrimGuardAndInclusiveYRange() {
        NotificationStackTouchPort.Geometry g = geometry();
        assertFalse(NotificationStackTouchPort.isInScrollableRegion(99f, g));
        assertTrue(NotificationStackTouchPort.isInScrollableRegion(100f, g));
        assertTrue(NotificationStackTouchPort.isInScrollableRegion(500f, g));
        assertTrue(NotificationStackTouchPort.isInScrollableRegion(800f, g));
        assertFalse(NotificationStackTouchPort.isInScrollableRegion(801f, g));

        g.scrollableRegionFirst = 480f;
        g.scrollableRegionSecond = 500f;
        g.scrimTopPadding = 20f;
        // first + scrimTopPadding >= second: native reports no scrollable region even
        // though y=490 is numerically inside [480, 500].
        assertFalse(NotificationStackTouchPort.isInScrollableRegion(490f, g));

        g.scrollableRegionFirst = Float.NaN;
        assertFalse(NotificationStackTouchPort.isInScrollableRegion(490f, g));
    }

    @Test
    public void contentBoundsIncludesSidePaddingButNotOutsideNsslOrBeyondStackingBottom() {
        NotificationStackTouchPort.Geometry g = geometry();
        List<NotificationStackTouchPort.ChildGeometry> children = Arrays.asList(
                row(100f, 300f), row(450f, 300f));

        assertTrue("side padding is part of isInContentBounds, unlike empty-space click",
                NotificationStackTouchPort.isInContentBounds(105f, 200f, g, children));
        assertTrue("a gap between rows still lies inside content",
                NotificationStackTouchPort.isInContentBounds(500f, 310f, g, children));
        assertFalse(NotificationStackTouchPort.isInContentBounds(95f, 200f, g, children));
        assertFalse(NotificationStackTouchPort.isInContentBounds(950f, 200f, g, children));
        assertFalse(NotificationStackTouchPort.isInContentBounds(500f, 751f, g, children));
        assertFalse(NotificationStackTouchPort.isInContentBounds(500f, 901f, g, children));

        g.statusBarState = NotificationStackTouchPort.STATUS_BAR_STATE_KEYGUARD;
        assertFalse(NotificationStackTouchPort.isInContentBounds(500f, 99f, g, children));
        assertTrue(NotificationStackTouchPort.isInContentBounds(500f, 100f, g, children));
    }

    private static final class ClickRecorder
            implements NotificationStackTouchPort.EmptySpaceClickListener {
        int count;
        float x;
        float y;

        @Override
        public void onEmptySpaceClick(float clickX, float clickY) {
            count++;
            x = clickX;
            y = clickY;
        }
    }

    private static boolean click(NotificationStackTouchPort port,
                                 NotificationStackTouchPort.Geometry g,
                                 List<NotificationStackTouchPort.ChildGeometry> children,
                                 int action, float localX, float localY, float slop,
                                 ClickRecorder recorder) {
        return port.handleEmptySpaceClick(action, g.nsslX + localX, localX, localY,
                slop, g, children, recorder);
    }

    @Test
    public void clickGateRequiresEmptyStartAndNoSlopMovement() {
        NotificationStackTouchPort.Geometry g = geometry();
        List<NotificationStackTouchPort.ChildGeometry> children = Arrays.asList(
                row(100f, 300f), row(450f, 300f));
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        ClickRecorder recorder = new ClickRecorder();

        click(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                500f, 200f, 8f, recorder);
        assertTrue(port.mIsDownInPanel);
        assertFalse(click(port, g, children, NotificationStackTouchPort.ACTION_UP,
                500f, 200f, 8f, recorder));
        assertEquals(0, recorder.count);

        click(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                500f, 751f, 8f, recorder);
        assertFalse(port.mIsDownInPanel);
        assertTrue(click(port, g, children, NotificationStackTouchPort.ACTION_UP,
                500f, 751f, 8f, recorder));
        assertEquals(1, recorder.count);
        assertEquals(500f, recorder.x, 0.001f);
        assertEquals(751f, recorder.y, 0.001f);
    }

    @Test
    public void clickGateRejectsSlopMovementAndKeyguard() {
        NotificationStackTouchPort.Geometry g = geometry();
        List<NotificationStackTouchPort.ChildGeometry> children =
                Collections.singletonList(row(100f, 300f));

        NotificationStackTouchPort port = new NotificationStackTouchPort();
        ClickRecorder recorder = new ClickRecorder();
        click(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                500f, 500f, 8f, recorder);
        assertTrue(port.mTouchIsClick);
        click(port, g, children, NotificationStackTouchPort.ACTION_MOVE,
                500f, 520f, 8f, recorder);
        assertFalse(port.mTouchIsClick);
        assertFalse(click(port, g, children, NotificationStackTouchPort.ACTION_UP,
                500f, 520f, 8f, recorder));
        assertEquals(0, recorder.count);

        port = new NotificationStackTouchPort();
        g.statusBarState = NotificationStackTouchPort.STATUS_BAR_STATE_KEYGUARD;
        click(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                500f, 500f, 8f, recorder);
        assertFalse(click(port, g, children, NotificationStackTouchPort.ACTION_UP,
                500f, 500f, 8f, recorder));
        assertEquals(0, recorder.count);
    }

    @Test
    public void sideGutterDownIsAnEmptyClickEvenInsideContentXRange() {
        NotificationStackTouchPort.Geometry g = geometry();
        List<NotificationStackTouchPort.ChildGeometry> children =
                Collections.singletonList(row(100f, 300f));
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        ClickRecorder recorder = new ClickRecorder();

        // local x=5 => raw x=105, inside the left 20px side gutter.
        click(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                5f, 200f, 8f, recorder);
        assertFalse(port.mIsDownInPanel);
        assertTrue(click(port, g, children, NotificationStackTouchPort.ACTION_UP,
                5f, 200f, 8f, recorder));
        assertEquals(1, recorder.count);
        assertEquals(5f, recorder.x, 0.001f);
    }

    @Test
    public void emptyShadeOrBelowFooterTapIsHandledAsEmptyClick() {
        NotificationStackTouchPort.Geometry g = geometry();
        List<NotificationStackTouchPort.ChildGeometry> footerChildren =
                Collections.singletonList(footer(50f, 100f, 200f));
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        ClickRecorder recorder = new ClickRecorder();
        click(port, g, footerChildren, NotificationStackTouchPort.ACTION_DOWN,
                500f, 125f, 8f, recorder);
        assertFalse(port.mIsDownInPanel);
        assertTrue(click(port, g, footerChildren, NotificationStackTouchPort.ACTION_UP,
                500f, 125f, 8f, recorder));
        assertEquals(1, recorder.count);

        NotificationStackTouchPort.ChildGeometry empty =
                new NotificationStackTouchPort.ChildGeometry();
        empty.emptyShade = true;
        port = new NotificationStackTouchPort();
        recorder = new ClickRecorder();
        click(port, g, Collections.singletonList(empty), NotificationStackTouchPort.ACTION_DOWN,
                500f, 500f, 8f, recorder);
        assertTrue(click(port, g, Collections.singletonList(empty),
                NotificationStackTouchPort.ACTION_UP, 500f, 500f, 8f, recorder));
        assertEquals(1, recorder.count);
    }

    private static boolean intercept(NotificationStackTouchPort port,
                                    NotificationStackTouchPort.Geometry g,
                                    List<NotificationStackTouchPort.ChildGeometry> children,
                                    int action, float x, float y, int pointerId,
                                    float slop, int scrollY) {
        return port.onInterceptTouchEventScroll(action, x, y, pointerId, slop,
                scrollY, false, g, children);
    }

    @Test
    public void scrollGateCapturesDraggedFlagOnlyAfterVerticalSlopOnAHitChild() {
        NotificationStackTouchPort.Geometry g = geometry();
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        List<NotificationStackTouchPort.ChildGeometry> children =
                Collections.singletonList(row(100f, 300f));

        assertFalse(intercept(port, g, children,
                NotificationStackTouchPort.ACTION_DOWN,
                500f, 200f, 7, 8f, 0));
        assertTrue(port.mIsDownInScrollableRegion);
        assertEquals(7, port.mActivePointerId);
        assertTrue(port.mScrolledToTopOnFirstDown);
        assertFalse(port.mIsBeingDragged);

        assertTrue("vertical slop transfers the gesture to NSSL",
                intercept(port, g, children, NotificationStackTouchPort.ACTION_MOVE,
                        500f, 220f, 7, 8f, 0));
        assertTrue(port.mIsBeingDragged);
        assertTrue("once dragged, every later MOVE stays owned",
                intercept(port, g, children, NotificationStackTouchPort.ACTION_MOVE,
                        500f, 222f, 7, 8f, 0));
        assertFalse(intercept(port, g, children, NotificationStackTouchPort.ACTION_UP,
                500f, 222f, 7, 8f, 0));
        assertFalse(port.mIsBeingDragged);
        assertEquals(-1, port.mActivePointerId);

        assertFalse(intercept(port, g, children,
                NotificationStackTouchPort.ACTION_DOWN,
                500f, 200f, 7, 8f, 50));
        assertFalse(port.mScrolledToTopOnFirstDown);
    }

    @Test
    public void scrollGateRejectsDownOutsideScrollableRegion() {
        NotificationStackTouchPort.Geometry g = geometry();
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        List<NotificationStackTouchPort.ChildGeometry> children =
                Collections.singletonList(row(0f, 300f));

        // geometry() has scrollableRegion [100, 800].
        assertFalse(intercept(port, g, children,
                NotificationStackTouchPort.ACTION_DOWN,
                500f, 50f, 3, 8f, 0));
        assertFalse(port.mIsDownInScrollableRegion);
        assertFalse(intercept(port, g, children,
                NotificationStackTouchPort.ACTION_MOVE,
                500f, 250f, 3, 8f, 0));
        assertFalse(port.mIsBeingDragged);
    }

    @Test
    public void scrollGateRequiresVisibleInteractiveChildAtDisplayedBounds() {
        NotificationStackTouchPort.Geometry g = geometry();
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        List<NotificationStackTouchPort.ChildGeometry> children =
                Collections.singletonList(row(100f, 150f));

        assertFalse(intercept(port, g, children,
                NotificationStackTouchPort.ACTION_DOWN,
                500f, 300f, 2, 8f, 0));
        assertFalse(intercept(port, g, children,
                NotificationStackTouchPort.ACTION_MOVE,
                500f, 350f, 2, 8f, 0));
        assertFalse("no child hit must not start dragging", port.mIsBeingDragged);

        NotificationStackTouchPort.ChildGeometry clipped = row(100f, 300f);
        clipped.clipTopAmount = 200f;
        clipped.clipBottomAmount = 50f;
        List<NotificationStackTouchPort.ChildGeometry> one =
                Collections.singletonList(clipped);
        assertFalse(NotificationStackTouchPort.hasChildAtPosition(
                500f, 200f, g, one));
        assertTrue(NotificationStackTouchPort.hasChildAtPosition(
                500f, 330f, g, one));
        assertFalse("clip bottom closes the interactive area",
                NotificationStackTouchPort.hasChildAtPosition(500f, 351f, g, one));

        clipped.interactive = false;
        assertFalse("INVISIBLE rows are not getChildAtPosition targets",
                NotificationStackTouchPort.hasChildAtPosition(500f, 330f, g, one));
    }

    @Test
    public void scrollGateDoesNotDragForMostlyHorizontalMovement() {
        NotificationStackTouchPort.Geometry g = geometry();
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        List<NotificationStackTouchPort.ChildGeometry> children =
                Collections.singletonList(row(100f, 300f));

        assertFalse(intercept(port, g, children,
                NotificationStackTouchPort.ACTION_DOWN,
                500f, 200f, 4, 8f, 0));
        assertFalse(intercept(port, g, children,
                NotificationStackTouchPort.ACTION_MOVE,
                540f, 212f, 4, 8f, 0));
        assertFalse(port.mIsBeingDragged);
        assertTrue("a later vertical move can still take the gesture",
                intercept(port, g, children, NotificationStackTouchPort.ACTION_MOVE,
                        540f, 260f, 4, 8f, 0));
    }

    @Test
    public void initialEmptySpaceClassificationMatchesTheDownGate() {
        NotificationStackTouchPort.Geometry g = geometry();
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        ClickRecorder recorder = new ClickRecorder();
        List<NotificationStackTouchPort.ChildGeometry> children =
                Collections.singletonList(row(100f, 300f));

        click(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                500f, 200f, 8f, recorder);
        assertFalse(port.wasInitialTouchInEmptySpace());
        click(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                500f, 500f, 8f, recorder);
        assertTrue(port.wasInitialTouchInEmptySpace());
        click(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                5f, 200f, 8f, recorder);
        assertTrue("side gutter is also a native empty-space start",
                port.wasInitialTouchInEmptySpace());
    }

    @Test
    public void interRowGapIsAScrollTargetAndCanStartDragging() {
        NotificationStackTouchPort.Geometry g = geometry();
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        List<NotificationStackTouchPort.ChildGeometry> children = Arrays.asList(
                row(100f, 100f), row(250f, 100f));

        assertTrue(NotificationStackTouchPort.hasTouchTargetAt(500f, 225f, g, children));
        assertFalse("above the first row is not content",
                NotificationStackTouchPort.hasTouchTargetAt(500f, 90f, g, children));
        assertFalse("below the last row is not a gap",
                NotificationStackTouchPort.hasTouchTargetAt(500f, 360f, g, children));
        assertFalse("outside the NSSL width is not a hit",
                NotificationStackTouchPort.hasTouchTargetAt(-1f, 225f, g, children));

        assertFalse(intercept(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                500f, 225f, 5, 8f, 0));
        assertTrue("a drag that starts in the card gap must still be able to scroll",
                intercept(port, g, children, NotificationStackTouchPort.ACTION_MOVE,
                        500f, 210f, 5, 8f, 0));
        assertTrue(port.mIsBeingDragged);
    }

    @Test
    public void emptyAreaTouchEventPathCanStillClaimTheGestureAfterInterceptRejectedIt() {
        NotificationStackTouchPort.Geometry g = geometry();
        NotificationStackTouchPort port = new NotificationStackTouchPort();
        List<NotificationStackTouchPort.ChildGeometry> children =
                Collections.singletonList(row(100f, 200f));

        // y=500 is below the last row: the intercept gate rejects it, but the NSSL touch-event
        // fallback accepts DOWN, sets the pointer baseline, and a later MOVE can start dragging.
        assertFalse(intercept(port, g, children, NotificationStackTouchPort.ACTION_DOWN,
                500f, 500f, 6, 8f, 0));
        assertEquals(-1, port.mActivePointerId);
        assertTrue(port.onScrollTouchDown(500f, 500f, 6, g, children));
        assertEquals(6, port.mActivePointerId);
        assertFalse(port.mIsBeingDragged);
        assertTrue(intercept(port, g, children, NotificationStackTouchPort.ACTION_MOVE,
                500f, 515f, 6, 8f, 0));
        assertTrue(port.mIsBeingDragged);
        assertFalse("no visible row means the onTouchEvent DOWN fallback does not claim",
                new NotificationStackTouchPort().onScrollTouchDown(
                        500f, 500f, 1, g, Collections.emptyList()));
    }
}

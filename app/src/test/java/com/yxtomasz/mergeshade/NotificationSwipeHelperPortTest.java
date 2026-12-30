package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Native SwipeHelper terminal dismiss predicates. */
public class NotificationSwipeHelperPortTest {
    @Test
    public void farEnoughUsesStrictSixtyPercentOfMeasuredWidth() {
        assertFalse(NotificationSwipeHelperPort.swipedFarEnough(600f, 1000f));
        assertTrue(NotificationSwipeHelperPort.swipedFarEnough(600.1f, 1000f));
        assertTrue(NotificationSwipeHelperPort.swipedFarEnough(-600.1f, 1000f));
    }

    @Test
    public void fastEnoughRequiresEscapeVelocityAndMatchingBooleanDirection() {
        float escape = 500f;
        assertFalse(NotificationSwipeHelperPort.swipedFastEnough(500f, -100f, escape));
        assertTrue(NotificationSwipeHelperPort.swipedFastEnough(-500.1f, -100f, escape));
        assertTrue(NotificationSwipeHelperPort.swipedFastEnough(500.1f, 100f, escape));
        assertFalse("positive velocity does not dismiss a leftward translation",
                NotificationSwipeHelperPort.swipedFastEnough(900f, -100f, escape));
        assertTrue("native's boolean-direction check also accepts leftward velocity at translation 0",
                NotificationSwipeHelperPort.swipedFastEnough(-900f, 0f, escape));
        assertFalse(NotificationSwipeHelperPort.swipedFastEnough(-100f, -100f, escape));
    }

    @Test
    public void shouldDismissRequiresClearableAndEitherPredicate() {
        assertFalse(NotificationSwipeHelperPort.shouldDismiss(false, 700f, 1000f, 0f, 500f));
        assertTrue(NotificationSwipeHelperPort.shouldDismiss(true, -700f, 1000f, 0f, 500f));
        assertTrue(NotificationSwipeHelperPort.shouldDismiss(true, 0f, 1000f, -900f, 500f));
        assertFalse(NotificationSwipeHelperPort.shouldDismiss(true, 10f, 1000f, 100f, 500f));
    }

    @Test
    public void nonClearableTranslationIsCappedAtThirtyPercent() {
        assertFalse(NotificationSwipeHelperPort.translation(900f, 1000f, false) > 300f);
        assertTrue(NotificationSwipeHelperPort.translation(1000f, 1000f, false) == 300f);
        assertTrue(NotificationSwipeHelperPort.translation(-5000f, 1000f, false) == -300f);
        assertTrue(NotificationSwipeHelperPort.translation(1500f, 1000f, true) == 1000f);
        assertTrue(NotificationSwipeHelperPort.translation(-1500f, 1000f, true) == -1000f);
    }
}

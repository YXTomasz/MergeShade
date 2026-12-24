package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/**
 * Golden values from round79_native_remove_trace.log (this ROM, not AOSP).
 */
public class StackStateAnimatorPortTest {
    @Test public void swipedOutRemovalMatchesNativeEventAndFilter() {
        AnimationEventPort remove = AnimationEventPort.removeSwipedOut("removed");
        AnimationEventPort sensitive = AnimationEventPort.hideSensitive();
        StackStateAnimatorPort.Transition transition =
                StackStateAnimatorPort.prepare(Arrays.asList(remove, sensitive), 0L);
        assertEquals(360L, transition.durationMs);
        AnimationFilterPort filter = transition.filter;
        assertFalse(filter.animateAlpha);
        assertTrue(filter.animateHeight);
        assertTrue(filter.animateTopInset);
        assertFalse(filter.animateX);
        assertTrue(filter.animateY);
        assertTrue(filter.animateZ);
        assertFalse(filter.animateScale);
        assertTrue(filter.animateHideSensitive);
        assertFalse(filter.hasDelays);
        assertFalse(filter.hasGoToFullShadeEvent);
        assertEquals(360L, remove.length);
        assertEquals(360L, sensitive.length);
        assertEquals("A0H1T1X0Y1Z1S0DS1D0G0GE0", flags(filter));

        AnimationPropertiesPort props = transition.propertiesFor(new ExpandableViewStatePort(), 0);
        assertEquals(360L, props.duration);
        assertEquals(0L, props.delay);
        assertNull("native translationY lookup returned null",
                props.customInterpolator("row", "translationY"));
    }

    @Test public void nonSwipeRemovalKeepsNative464AndAlpha() {
        AnimationEventPort remove = AnimationEventPort.remove("removed");
        StackStateAnimatorPort.Transition transition =
                StackStateAnimatorPort.prepare(Collections.singletonList(remove), 0L);
        assertEquals(464L, transition.durationMs);
        assertTrue(transition.filter.animateAlpha);
        assertTrue(transition.filter.animateHeight);
        assertTrue(transition.filter.animateY);
        assertEquals(0L, transition.calculateChildAnimationDelay(new ExpandableViewStatePort(), 9));
    }

    @Test public void viewResizeUses360HeightAndYAndNoAlpha() {
        AnimationEventPort resize = AnimationEventPort.viewResize("row");
        StackStateAnimatorPort.Transition transition =
                StackStateAnimatorPort.prepare(Collections.singletonList(resize), 0L);
        assertEquals(360L, transition.durationMs);
        assertFalse(transition.filter.animateAlpha);
        assertTrue(transition.filter.animateHeight);
        assertTrue(transition.filter.animateY);
        assertTrue(transition.filter.animateTopInset);
        assertTrue(transition.filter.animateZ);
        assertFalse(transition.filter.animateHideSensitive);
        assertEquals("A0H1T1X0Y1Z1S0DS0D0G0GE0", flags(transition.filter));
    }

    @Test public void mergeUsesMaximumEventLengthAndOrFlags() {
        List<AnimationEventPort> events = Arrays.asList(
                AnimationEventPort.viewResize("a"),
                new AnimationEventPort(AnimationEventPort.CHANGE_POSITION, 900L, "b"));
        StackStateAnimatorPort.Transition transition =
                StackStateAnimatorPort.prepare(events, 25L);
        assertEquals(900L, transition.durationMs);
        assertTrue(transition.filter.animateAlpha);
        assertTrue(transition.filter.animateHeight);
        assertTrue(transition.filter.animateY);
        assertFalse(transition.filter.animateHideSensitive);
        assertEquals(0L, transition.calculateChildAnimationDelay(new ExpandableViewStatePort(), 0));
        assertEquals(0L, transition.calculateChildAnimationDelay(new ExpandableViewStatePort(), 4));
    }

    @Test public void allNativeEventFiltersMatchTheRomTable() {
        String[] expected = {
                "A1H1T1X0Y1Z1S0DS0D0G0GE0",
                "A1H1T1X0Y1Z1S0DS0D0G0GE0",
                "A0H1T1X0Y1Z1S0DS0D0G0GE0",
                "A0H1T1X0Y1Z1S0DS0D0G0GE0",
                "A0H0T0X0Y0Z1S0DS0D0G0GE0",
                "A0H0T0X0Y0Z0S0DS0D0G0GE0",
                "A1H1T1X0Y1Z1S0DS0D0G0GE0",
                "A0H1T1X0Y1Z1S0DS0D1G0GE0",
                "A0H0T0X0Y0Z0S0DS1D0G0GE0",
                "A0H1T1X0Y1Z1S0DS0D0G0GE0",
                "A1H1T1X0Y1Z1S0DS0D0G0GE0",
                "A0H1T1X0Y1Z1S1DS0D0G0GE0",
                "A1H1T1X0Y1Z1S1DS0D1G0GE0",
                "A0H1T1X0Y1Z1S0DS0D1G0GE0",
                "A0H1T1X0Y1Z1S0DS0D0G0GE0",
                "A1H1T1X0Y1Z1S0DS1D0G0GE0",
                "A0H1T1X0Y1Z1S0DS0D1G0GE0",
                "A0H1T1X0Y1Z1S0DS0D1G0GE0"
        };
        for (int type = 0; type < expected.length; type++) {
            assertEquals("type " + type, expected[type],
                    flags(AnimationFilterPort.forEventType(type)));
        }
    }

    private static String flags(AnimationFilterPort filter) {
        return "A" + (filter.animateAlpha ? 1 : 0)
                + "H" + (filter.animateHeight ? 1 : 0)
                + "T" + (filter.animateTopInset ? 1 : 0)
                + "X" + (filter.animateX ? 1 : 0)
                + "Y" + (filter.animateY ? 1 : 0)
                + "Z" + (filter.animateZ ? 1 : 0)
                + "S" + (filter.animateScale ? 1 : 0)
                + "DS" + (filter.animateHideSensitive ? 1 : 0)
                + "D" + (filter.hasDelays ? 1 : 0)
                + "G" + (filter.hasGoToFullShadeEvent ? 1 : 0)
                + "GE0";
    }
}

package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/** Scheme B invariants: target clipping is separate from animated and viewport clipping. */
public class StackClippingModelTest {
    private static StackNodePort node(String key, float y, int height) {
        StackNodePort node = new StackNodePort(key, null);
        node.state.yTranslation = y;
        node.state.height = height;
        return node;
    }

    private static StackAmbientStatePort clippingAmbient() {
        StackAmbientStatePort ambient = new StackAmbientStatePort();
        ambient.clipNotificationScrollToTop = true;
        return ambient;
    }

    private static List<ExpandableViewStatePort> copies(List<StackNodePort> nodes) {
        List<ExpandableViewStatePort> states = new ArrayList<>();
        for (StackNodePort node : nodes) states.add(node.state.copy());
        return states;
    }

    @Test public void nonOverlappingTargetsHaveNoStackClip() {
        StackAmbientStatePort ambient = clippingAmbient();
        List<StackNodePort> nodes = new ArrayList<>();
        nodes.add(node("group", 0f, 500));
        nodes.add(node("next", 600f, 243));

        new StackScrollAlgorithmPort().calculateTargetClipping(nodes, ambient);

        assertEquals(0, nodes.get(0).state.stackClipTopAmount);
        assertEquals(0, nodes.get(1).state.stackClipTopAmount);
    }

    @Test public void transientDisplayedOverlapDoesNotBecomeStackClip() {
        StackAmbientStatePort ambient = clippingAmbient();
        List<StackNodePort> nodes = new ArrayList<>();
        nodes.add(node("group", 0f, 500));
        nodes.add(node("next", 600f, 243));
        StackScrollAlgorithmPort algorithm = new StackScrollAlgorithmPort();
        algorithm.calculateTargetClipping(nodes, ambient);

        List<ExpandableViewStatePort> displayed = copies(nodes);
        displayed.get(0).height = 700; // the collapsing group's transient rectangle
        algorithm.updateViewportClipping(displayed, ambient);

        ExpandableViewStatePort next = displayed.get(1);
        assertEquals(0, next.stackClipTopAmount);
        assertEquals(0, next.viewportClipTopAmount);
        assertEquals(0, next.clipTopAmount);
    }

    @Test public void actualTargetOverlapStillClips() {
        StackAmbientStatePort ambient = clippingAmbient();
        List<StackNodePort> nodes = new ArrayList<>();
        nodes.add(node("above", 0f, 300));
        nodes.add(node("below", 200f, 100));
        StackScrollAlgorithmPort algorithm = new StackScrollAlgorithmPort();
        algorithm.calculateTargetClipping(nodes, ambient);

        assertEquals(100, nodes.get(1).state.stackClipTopAmount);
        List<ExpandableViewStatePort> displayed = copies(nodes);
        algorithm.updateViewportClipping(displayed, ambient);
        assertEquals(100, displayed.get(1).clipTopAmount);
    }

    @Test public void effectiveTopClipTakesMaxAndClampsToHeight() {
        ExpandableViewStatePort state = new ExpandableViewStatePort();
        state.height = 100;
        state.stackClipTopAmount = 60;
        state.viewportClipTopAmount = 35;
        state.updateEffectiveClipTop();
        assertEquals(60, state.clipTopAmount);

        state.stackClipTopAmount = 20;
        state.viewportClipTopAmount = 35;
        state.updateEffectiveClipTop();
        assertEquals(35, state.clipTopAmount);

        state.stackClipTopAmount = 500;
        state.updateEffectiveClipTop();
        assertEquals(100, state.clipTopAmount);
    }

    @Test public void viewportClippingIsIndependentFromStackClipping() {
        StackAmbientStatePort ambient = clippingAmbient();
        ambient.scrollY = 100;
        List<StackNodePort> nodes = new ArrayList<>();
        nodes.add(node("row", 0f, 250));
        nodes.get(0).state.stackClipTopAmount = 10;
        StackScrollAlgorithmPort algorithm = new StackScrollAlgorithmPort();
        List<ExpandableViewStatePort> displayed = copies(nodes);

        algorithm.updateViewportClipping(displayed, ambient);

        assertEquals(10, displayed.get(0).stackClipTopAmount);
        assertEquals(100, displayed.get(0).viewportClipTopAmount);
        assertEquals(100, displayed.get(0).clipTopAmount);
    }

    @Test public void clipAnimationInterpolatesFromPresentedToTarget() {
        assertEquals(40, StackMotionPort.resolveStackClipTop(0, 40, true, 1f));
        assertEquals(0, StackMotionPort.resolveStackClipTop(0, 40, true, 0f));
        assertEquals(20, StackMotionPort.resolveStackClipTop(0, 40, true, 0.5f));
        assertEquals(40, StackMotionPort.resolveStackClipTop(0, 40, false, 0.25f));
        // An interrupted animation restarts from its presented value.
        assertEquals(25, StackMotionPort.resolveStackClipTop(10, 40, true, 0.5f));
    }

    @Test public void copyCarriesIndependentClipFields() {
        ExpandableViewStatePort state = new ExpandableViewStatePort();
        state.height = 120;
        state.stackClipTopAmount = 30;
        state.viewportClipTopAmount = 70;
        state.clipTopAmount = 70;

        ExpandableViewStatePort copy = state.copy();

        assertEquals(30, copy.stackClipTopAmount);
        assertEquals(70, copy.viewportClipTopAmount);
        assertEquals(70, copy.clipTopAmount);
    }
}

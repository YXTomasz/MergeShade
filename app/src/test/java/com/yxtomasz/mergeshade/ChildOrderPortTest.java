package com.yxtomasz.mergeshade;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Group children only move when they fall outside the longest stable order. */
public class ChildOrderPortTest {
    @Test
    public void unchangedAndAppendedOrdersNeedNoMoves() {
        List<String> current = Arrays.asList("A", "B", "C");
        assertArrayEquals(new boolean[]{true, true, true},
                ChildOrderPort.keepInPlace(current, current));
        assertArrayEquals(new boolean[]{true, true, true},
                ChildOrderPort.keepInPlace(current, Arrays.asList("A", "B", "C", "D")));
    }

    @Test
    public void insertionAndRemovalKeepExistingOrderStable() {
        List<String> current = Arrays.asList("A", "B", "C");
        assertArrayEquals(new boolean[]{true, true, true},
                ChildOrderPort.keepInPlace(current, Arrays.asList("X", "A", "B", "C")));
        assertArrayEquals(new boolean[]{true, false, true},
                ChildOrderPort.keepInPlace(current, Arrays.asList("A", "C")));
    }

    @Test
    public void onlyMembersOutsideTheLongestStableSubsequenceMove() {
        boolean[] moveA = ChildOrderPort.keepInPlace(
                Arrays.asList("A", "B", "C"), Arrays.asList("B", "C", "A"));
        assertArrayEquals(new boolean[]{false, true, true}, moveA);

        boolean[] moveC = ChildOrderPort.keepInPlace(
                Arrays.asList("A", "B", "C"), Arrays.asList("C", "A", "B"));
        assertArrayEquals(new boolean[]{true, true, false}, moveC);

        boolean[] swap = ChildOrderPort.keepInPlace(
                Arrays.asList("A", "B"), Arrays.asList("B", "A"));
        assertArrayEquals(new boolean[]{true, false}, swap);
    }

    @Test
    public void dividerExtrasAreIncludedBeforeTheCardStack() {
        int[] order = ChildDrawingOrderPort.orderAll(6, 0, 4,
                new int[]{1, 2, 3}, new int[]{5});
        assertArrayEquals(new int[]{5, 3, 2, 1, 0, 4}, order);
    }

}

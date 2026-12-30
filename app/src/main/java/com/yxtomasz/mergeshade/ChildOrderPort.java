package com.yxtomasz.mergeshade;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Minimal-move order projection for keyed group children. */
final class ChildOrderPort {
    private ChildOrderPort() {
    }

    /**
     * Mark the members of {@code current} that already form a longest
     * increasing subsequence of {@code desired}. Callers keep those children
     * attached and only move the unmarked ones.
     */
    static <T> boolean[] keepInPlace(List<T> current, List<T> desired) {
        boolean[] keep = new boolean[current.size()];
        if (current.isEmpty() || desired.isEmpty()) return keep;
        Map<T, Integer> position = new HashMap<>();
        for (int i = 0; i < desired.size(); i++) position.put(desired.get(i), i);
        int[] sequence = new int[current.size()];
        for (int i = 0; i < current.size(); i++) {
            Integer p = position.get(current.get(i));
            sequence[i] = p == null ? -1 : p;
        }
        int[] length = new int[current.size()];
        int[] previous = new int[current.size()];
        int bestIndex = -1;
        int bestLength = 0;
        for (int i = 0; i < sequence.length; i++) {
            if (sequence[i] < 0) continue;
            length[i] = 1;
            previous[i] = -1;
            for (int j = 0; j < i; j++) {
                if (sequence[j] < 0 || sequence[j] >= sequence[i]) continue;
                if (length[j] + 1 <= length[i]) continue;
                length[i] = length[j] + 1;
                previous[i] = j;
            }
            if (length[i] > bestLength) {
                bestLength = length[i];
                bestIndex = i;
            }
        }
        for (int i = bestIndex; i >= 0; i = previous[i]) keep[i] = true;
        return keep;
    }
}

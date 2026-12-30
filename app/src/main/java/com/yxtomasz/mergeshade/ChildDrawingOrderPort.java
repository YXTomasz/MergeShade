package com.yxtomasz.mergeshade;

/** Pure index mapping for NotificationChildrenContainerPort's drawing order. */
final class ChildDrawingOrderPort {
    private ChildDrawingOrderPort() { }

    /**
     * Full index permutation with native dividers treated as lower layers.
     * Extras draw first, then attached children bottom-to-top, then the header
     * and the collapsed-group overlays (app icon, then group number badge).
     */
    static int[] orderAll(int childCount, int headerIndex, int overlayIndex,
                          int[] attachedViewIndexes, int[] extraIndexes) {
        return orderAll(childCount, headerIndex,
                overlayIndex < 0 ? new int[0] : new int[]{overlayIndex},
                attachedViewIndexes, extraIndexes);
    }

    /** Same ordering with multiple overlays drawn above the header, in argument order. */
    static int[] orderAll(int childCount, int headerIndex, int[] overlayIndexes,
                          int[] attachedViewIndexes, int[] extraIndexes) {
        int[] result = new int[childCount];
        boolean[] used = new boolean[childCount];
        int out = 0;
        if (extraIndexes != null) {
            for (int index : extraIndexes) {
                if (index >= 0 && index < childCount && !used[index]) {
                    used[index] = true;
                    result[out++] = index;
                }
            }
        }
        if (attachedViewIndexes != null) {
            for (int i = attachedViewIndexes.length - 1; i >= 0; i--) {
                int index = attachedViewIndexes[i];
                if (index >= 0 && index < childCount && !used[index]) {
                    used[index] = true;
                    result[out++] = index;
                }
            }
        }
        if (headerIndex >= 0 && headerIndex < childCount && !used[headerIndex]) {
            used[headerIndex] = true;
            result[out++] = headerIndex;
        }
        if (overlayIndexes != null) {
            for (int overlayIndex : overlayIndexes) {
                if (overlayIndex >= 0 && overlayIndex < childCount && !used[overlayIndex]) {
                    used[overlayIndex] = true;
                    result[out++] = overlayIndex;
                }
            }
        }
        for (int i = 0; i < childCount && out < childCount; i++) {
            if (!used[i]) result[out++] = i;
        }
        return result;
    }
}

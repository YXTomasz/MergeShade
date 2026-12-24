package com.yxtomasz.mergeshade;

/** Pure index mapping for NotificationChildrenContainerPort's drawing order. */
final class ChildDrawingOrderPort {
    private ChildDrawingOrderPort() { }

    /**
     * Draw children from bottom to top (reverse attached order), then the
     * header. Every attached child index must appear exactly once.
     */
    static int order(int childCount, int headerIndex, int[] attachedViewIndexes,
                     int drawingPosition) {
        if (headerIndex >= 0 && drawingPosition == childCount - 1) return headerIndex;
        int fromBottom = attachedViewIndexes.length - 1 - drawingPosition;
        if (fromBottom >= 0 && fromBottom < attachedViewIndexes.length) {
            return attachedViewIndexes[fromBottom];
        }
        return drawingPosition;
    }

    /**
     * Same reversed child order with one extra overlay (the collapsed app
     * icon). The overlay draws last so it stays above the preview rows.
     */
    static int orderWithOverlay(int childCount, int headerIndex, int overlayIndex,
                                int[] attachedViewIndexes, int drawingPosition) {
        if (drawingPosition < attachedViewIndexes.length) {
            return attachedViewIndexes[attachedViewIndexes.length - 1 - drawingPosition];
        }
        if (drawingPosition == attachedViewIndexes.length) {
            return headerIndex >= 0 ? headerIndex : overlayIndex;
        }
        if (drawingPosition == attachedViewIndexes.length + 1 && overlayIndex >= 0) {
            return overlayIndex;
        }
        return drawingPosition;
    }
}

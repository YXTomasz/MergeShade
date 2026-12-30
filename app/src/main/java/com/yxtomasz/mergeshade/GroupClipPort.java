package com.yxtomasz.mergeshade;

/** Pure child visibility/clip math for NotificationChildrenContainerPort. */
final class GroupClipPort {
    private GroupClipPort() {
    }

    static boolean hidden(int targetY, int visibleBottom,
                          boolean excludedByLimit, boolean ownTransition) {
        return targetY >= visibleBottom || (!ownTransition && excludedByLimit);
    }

    static int clipBottom(int y, int height, int visibleBottom, boolean hidden,
                          boolean ownTransition) {
        if (hidden && !ownTransition) return 0;
        return Math.max(0, Math.min(height,
                Math.round(y + height - Math.max(0, visibleBottom))));
    }

    /**
     * Native TransformState$1 sets clipToActualHeight(false) for a row that is
     * a child in a group while its content transformation deactivates clipping.
     * The row therefore must not be cut by its shrunk display height during the
     * owning group's transition; the group container still clips its viewport.
     */
    static boolean clipsToActualHeight(boolean ownTransition) {
        return !ownTransition;
    }
}

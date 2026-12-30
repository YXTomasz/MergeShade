package com.yxtomasz.mergeshade;

/**
 * Pure branch decision from ExpandableNotificationRow$1.onClick.
 * Special keyguard multi-state click-to-list is a return-early path; all other clicks call
 * toggleExpansionState(view, true). The pending group expansion state changes are handled by
 * the TreeRow bundle path (GroupExpansionManagerPort / toggleExpansionState).
 */
final class NotificationRowClickPort {
    enum Outcome {
        CLICK_TO_LIST,
        TOGGLE_EXPANSION
    }

    private NotificationRowClickPort() {
    }

    static Outcome decide(boolean childInGroup, boolean groupExpanded, boolean isExpanded,
                          boolean shouldClickToList) {
        if (!childInGroup && !groupExpanded && !isExpanded && shouldClickToList) {
            return Outcome.CLICK_TO_LIST;
        }
        return Outcome.TOGGLE_EXPANSION;
    }

    /**
     * ExpandableNotificationRow.toggleExpansionState's leading shouldShowPublic early return.
     * The present host has no public notification mode; this helper keeps the native gate
     * explicit for later wiring.
     */
    static boolean shouldIgnoreToggle(boolean shouldShowPublic) {
        return shouldShowPublic;
    }
}

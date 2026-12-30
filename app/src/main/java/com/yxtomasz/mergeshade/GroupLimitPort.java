package com.yxtomasz.mergeshade;

/** Pure native fallback for NotificationChildrenContainer.getMaxAllowedVisibleChildren(). */
final class GroupLimitPort {
    private GroupLimitPort() {
    }

    static int allowed(int nativeLimit, boolean bundle, boolean childrenExpanded,
                       boolean bundledGroup) {
        if (nativeLimit >= 0) return nativeLimit;
        if (bundle) return childrenExpanded ? 50 : 0;
        if (childrenExpanded) return 10;
        return bundledGroup ? 5 : 3;
    }
}

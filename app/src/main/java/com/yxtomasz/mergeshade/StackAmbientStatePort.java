package com.yxtomasz.mergeshade;

/** Local list environment. The surrounding ScrollView owns physical scrolling for now. */
final class StackAmbientStatePort {
    int contentHeight;
    int paddingBetweenElements;
    int bundleGapHeight;
    int bundleExpandedGapHeight;
    int zDistanceBetweenElements;
    boolean clipNotificationScrollToTop;

    int scrollY;
    int topPadding;
    int layoutHeight;
    int layoutMinHeight;
    int layoutMaxHeight;
    float stackY;
    float stackTranslation;
    float expansionFraction = 1f;
    boolean shadeExpanded = true;

    // State boundaries not yet supplied by the host: privacy, shelf, HUN and keyguard.
    boolean hideSensitive;
    boolean onKeyguard;
    boolean expansionChanging;

    boolean updateViewport(int scroll, int height, int padding, float stackY, float translation) {
        scroll = Math.max(0, scroll);
        height = Math.max(0, height);
        padding = Math.max(0, padding);
        boolean changed = scrollY != scroll || layoutHeight != height || topPadding != padding
                || this.stackY != stackY || stackTranslation != translation;
        scrollY = scroll;
        layoutHeight = height;
        layoutMaxHeight = height;
        topPadding = padding;
        this.stackY = stackY;
        stackTranslation = translation;
        return changed;
    }

    float contentToViewport(float y) {
        return stackY + stackTranslation + y - scrollY;
    }

    /** Normal, non-dozing branch of AmbientState.getInnerHeight. */
    int getInnerHeight() {
        // Local contentHeight excludes the external ScrollView's padding.
        return Math.max(layoutMinHeight, Math.min(layoutHeight, contentHeight + topPadding) - topPadding);
    }
}
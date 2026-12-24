package com.yxtomasz.mergeshade;

import android.graphics.Rect;
import android.view.View;

/** Notification row geometry used only for settled stack and group layout. */
final class ExpandableViewStatePort extends StackViewStatePort {
    static final int LOCATION_UNKNOWN = 0;
    static final int LOCATION_HIDDEN_TOP = 2;
    static final int LOCATION_MAIN_AREA = 4;
    static final int LOCATION_SHELF = 64;

    interface StateTarget {
        void applyStackState(ExpandableViewStatePort state);
    }

    int height;
    int clipTopAmount;
    int clipBottomAmount;
    int notGoneIndex = -1;
    int location = LOCATION_UNKNOWN;
    boolean headsUpIsVisible;
    boolean hideSensitive;
    boolean inShelf;
    boolean transparent;

    void resetViewState(View view, int intrinsicHeight) {
        reset(view);
        height = Math.max(0, intrinsicHeight);
        clipTopAmount = 0;
        clipBottomAmount = 0;
        notGoneIndex = -1;
        location = LOCATION_UNKNOWN;
        headsUpIsVisible = false;
        hideSensitive = false;
        inShelf = false;
        transparent = false;
    }

    @Override void applyToView(View view) {
        super.applyToView(view);
        if (view instanceof StateTarget) ((StateTarget) view).applyStackState(this);
        int top = Math.max(0, Math.min(height, clipTopAmount));
        view.setClipBounds(top > 0 || clipBottomAmount > 0 || view.getHeight() > height
                ? new Rect(0, top, view.getWidth(),
                        Math.max(top, height - Math.max(0, clipBottomAmount))) : null);
    }
}

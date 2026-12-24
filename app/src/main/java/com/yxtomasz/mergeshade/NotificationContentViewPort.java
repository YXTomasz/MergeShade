package com.yxtomasz.mergeshade;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Shows exactly one content view in its settled state.
 * The experimental stack host no longer runs a group expansion/collapse transition.
 */
final class NotificationContentViewPort extends FrameLayout {
    private View selected;

    NotificationContentViewPort(Context context) {
        super(context);
        setClipChildren(false);
    }

    void select(View next) {
        if (selected == next) return;
        removeAllViews();
        selected = next;
        if (next == null) return;
        addView(next, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        next.setAlpha(1f);
        next.setVisibility(VISIBLE);
        requestLayout();
    }

    void resetSelection() {
        removeAllViews();
        selected = null;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        if (selected != null) {
            int h = selected.getMeasuredHeight() + getPaddingTop() + getPaddingBottom();
            setMeasuredDimension(getMeasuredWidth(), resolveSize(h, heightSpec));
        }
    }
}

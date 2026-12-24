package com.yxtomasz.mergeshade;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Module-owned content selection boundary. At rest it displays one view; during
 * a local transition the outgoing view stays attached but invisible until the
 * presentation engine settles it, so a rebound or second toggle cannot remove
 * a view that the transition still references.
 */
final class NotificationContentViewPort extends FrameLayout {
    private final StackMotionPort motion;
    private View selected;
    private View outgoing;

    NotificationContentViewPort(Context context, StackMotionPort motion) {
        super(context);
        this.motion = motion;
        setClipChildren(false);
    }

    void select(View next) {
        if (selected == next) return;
        View previous = selected;
        if (!motion.isBusy()) {
            if (outgoing != null) {
                if (outgoing != next) removeView(outgoing);
                outgoing = null;
            }
            if (previous != null && previous != next && previous.getParent() == this) {
                removeView(previous);
            }
        } else {
            // The old visual content remains alive for the whole transition.
            // On expansion the old compact preview is hidden behind the full
            // card. On collapse the old full card stays above the new compact
            // preview so its shrink/fade remains visible for the whole window.
            if (outgoing != null && outgoing != next) {
                removeView(outgoing);
                outgoing = null;
            }
            if (previous != null && previous != next && previous.getParent() == this) {
                // Both sides of the content change remain painted during the
                // transition. The direction decides which one is above.
                previous.setVisibility(VISIBLE);
                previous.setAlpha(1f);
                outgoing = previous;
            }
        }
        selected = next;
        if (next != null) {
            if (next.getParent() != this) {
                addView(next, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            }
            next.setAlpha(1f);
            next.setVisibility(VISIBLE);
        }
        if (motion.isBusy()) {
            if (motion.isTargetExpanded()) {
                if (selected != null) bringChildToFront(selected);
            } else if (outgoing != null && outgoing.getParent() == this) {
                bringChildToFront(outgoing);
            }
        }
        requestLayout();
    }

    void resetSelection() {
        if (outgoing != null) {
            if (outgoing != selected && outgoing.getParent() == this) removeView(outgoing);
            outgoing = null;
        }
        if (selected != null && selected.getParent() == this) removeView(selected);
        selected = null;
        requestLayout();
    }

    /** Called once by the local transition owner when its last frame is done. */
    void settleTransition() {
        if (outgoing != null) {
            if (outgoing != selected && outgoing.getParent() == this) removeView(outgoing);
            outgoing = null;
        }
        if (selected != null) {
            selected.setAlpha(1f);
            selected.setVisibility(VISIBLE);
        }
        requestLayout();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        if (selected != null) {
            int h = selected.getMeasuredHeight() + getPaddingTop() + getPaddingBottom();
            setMeasuredDimension(getMeasuredWidth(), resolveSize(h, heightSpec));
        }
    }
}

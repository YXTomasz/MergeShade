package com.yxtomasz.mergeshade;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Group-owned header and child states. Stable geometry follows the native container
 * metrics; the diagnostic header and module-owned rows still have local measurements.
 */
final class NotificationChildrenContainerPort extends ViewGroup {
    private View header;
    private final StackMotionPort motion;
    private final List<View> attachedChildren = new ArrayList<>();
    private final Map<View, ExpandableViewStatePort> states = new IdentityHashMap<>();
    private NativeRowStatePort.GroupLayout nativeLayout;
    private boolean childrenExpanded;
    private boolean bundle;
    private boolean bundledGroup;
    private int intrinsicHeight;
    private int actualHeight;
    private int clipBottomAmount;
    private int headerTopInset;
    private int expandedHeaderMargin;
    private int parentLocation = ExpandableViewStatePort.LOCATION_UNKNOWN;
    private boolean parentHideSensitive;
    private boolean parentInShelf;
    private float parentZTranslation;

    NotificationChildrenContainerPort(Context context, View header, StackMotionPort motion) {
        super(context);
        this.header = header;
        this.motion = motion;
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        setClipChildren(true);
        setChildrenDrawingOrderEnabled(true);
    }

    void setHeader(View next) {
        if (next == null || next == header) return;
        if (next.getParent() instanceof ViewGroup) ((ViewGroup) next.getParent()).removeView(next);
        removeView(header);
        header = next;
        addView(header, 0, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        requestLayout();
    }

    void setGroupType(boolean bundle, boolean bundledGroup) {
        if (this.bundle == bundle && this.bundledGroup == bundledGroup) return;
        this.bundle = bundle;
        this.bundledGroup = bundledGroup;
        requestLayout();
    }

    void setNativeLayout(NativeRowStatePort.GroupLayout layout) {
        nativeLayout = layout;
        requestLayout();
    }

    void setChildrenExpanded(boolean expanded) {
        if (childrenExpanded == expanded) return;
        childrenExpanded = expanded;
        requestLayout();
    }

    int getMaxAllowedVisibleChildren() {
        if (nativeLayout != null && nativeLayout.visibleLimit >= 0) {
            // Header-only branch of getIntrinsicHeightAosp for minimized groups.
            if (!childrenExpanded && nativeLayout.lowPriority) return 0;
            return nativeLayout.visibleLimit;
        }
        if (bundle) return childrenExpanded ? 50 : 0;
        if (childrenExpanded) return 10;
        return bundledGroup ? 5 : 3;
    }

    void setAttachedChildren(List<View> next) {
        for (View child : new ArrayList<>(attachedChildren)) {
            if (!next.contains(child)) {
                removeView(child);
                states.remove(child);
            }
        }
        for (int i = 0; i < next.size(); i++) {
            View child = next.get(i);
            int targetIndex = i + 1; // header is the separate first child
            if (child.getParent() == null || indexOfChild(child) != targetIndex) {
                if (child.getParent() == this) removeView(child);
                addView(child, targetIndex, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            }
            if (!states.containsKey(child)) states.put(child, new ExpandableViewStatePort());
        }
        attachedChildren.clear();
        attachedChildren.addAll(next);
        requestLayout();
    }

    int updateNotGoneIndices(int nextIndex) {
        for (View child : attachedChildren) {
            if (child.getVisibility() == GONE) continue;
            states.get(child).notGoneIndex = nextIndex++;
            if (child instanceof StackScrollAlgorithmPort.Row) {
                nextIndex = ((StackScrollAlgorithmPort.Row) child).updateChildNotGoneIndices(nextIndex);
            }
        }
        return nextIndex;
    }

    /** Parent ExpandableViewState owns actual height and inherited child metadata. */
    void setParentState(ExpandableViewStatePort parent, int offset) {
        parentLocation = parent.location;
        parentHideSensitive = parent.hideSensitive;
        parentInShelf = parent.inShelf;
        parentZTranslation = parent.zTranslation;
        int nextHeight = Math.max(0, parent.height - offset);
        int nextClip = Math.max(0, parent.clipBottomAmount);
        // Always apply the final frame, even if rounded height did not change.
        actualHeight = nextHeight;
        clipBottomAmount = nextClip;
        if (isLaidOut()) {
            int boundsHeight = Math.max(getMeasuredHeight(), actualHeight);
            if (getHeight() != boundsHeight) layout(getLeft(), getTop(), getRight(), getTop() + boundsHeight);
            else updateChildrenClipping();
        }
    }

    int getIntrinsicHeight() { return intrinsicHeight; }

    /** Collapsed-header displacement in local layout coordinates. */
    float collapsedHeaderOffset() {
        int topPadding = ListMetrics.groupHeaderTopPadding(getContext());
        return Math.max(0f, expandedHeaderMargin + header.getMeasuredHeight() - topPadding);
    }

    int attachedChildIndex(View child) { return attachedChildren.indexOf(child); }

    int attachedChildCount() { return attachedChildren.size(); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int childWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        int childHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        int limit = getMaxAllowedVisibleChildren();
        NativeRowStatePort.GroupLayout layout = nativeLayout;
        int childPadding = layout == null ? ListMetrics.groupChildPadding(getContext()) : layout.childPadding;
        int divider = layout == null
                ? (bundle ? ListMetrics.bundleChildDivider(getContext()) : ListMetrics.paddingBetweenElements(getContext()))
                : layout.dividerHeight;
        int collapsedMargin = layout == null
                ? (bundle ? 0 : ListMetrics.groupCollapsedHeaderMargin(getContext())) : layout.collapsedHeaderMargin;
        int expandedMargin = layout == null
                ? (bundle ? 0 : ListMetrics.groupExpandedHeaderMargin(getContext())) : layout.expandedHeaderMargin;
        int bottomPadding = layout == null
                ? (bundle ? 0 : ListMetrics.groupCollapsedBottomPadding(getContext())) : layout.collapsedBottomPadding;
        expandedHeaderMargin = expandedMargin;
        // Native getIntrinsicHeight() adds the header height through childrenExpanded
        // (plus the special low-priority header-only branch), not through the
        // header View's transient visibility. The measurement path keeps that ownership.
        boolean lowPriority = layout != null && layout.lowPriority && !childrenExpanded;
        header.measure(childWidth, childHeight);
        int headerRegion = layout != null ? layout.headerRegion
                : (header.getVisibility() == GONE ? 0 : header.getMeasuredHeight());
        if ((childrenExpanded || lowPriority) && header.getVisibility() != GONE) {
            int measuredRegion = header.getMeasuredHeight();
            if (childrenExpanded && layout != null && layout.miuiStyle && !bundle) {
                // Native getGroupHeaderHeight (expanded branch) = measured header
                // + top padding + bottom padding; it does not add the additional
                // expanded margin in this branch. The real container is still
                // collapsed when this host owns expansion, so groupLayout()
                // cannot report that expanded headerRegion.
                measuredRegion += ListMetrics.groupHeaderTopPadding(getContext())
                        + ListMetrics.groupHeaderBottomPadding(getContext());
            }
            headerRegion = Math.max(headerRegion, measuredRegion);
        }
        boolean miui = layout == null || layout.miuiStyle;
        int currentHeaderTranslation = layout == null ? 0 : layout.currentHeaderTranslation;
        // Native getGroupHeaderHeight(): collapsed MIUI group still returns
        // mAdditionalExpandedHeaderMargin (13dp), not zero.  Expanded uses the
        // measured group header plus its top/bottom padding (already in
        // headerRegion above).
        int groupHeaderHeight = childrenExpanded
                ? headerRegion
                : (miui ? expandedMargin : 0);
        // Native NotificationChildrenContainer.updateState() starts child Y at
        // collapsedHeaderMargin + mCurrentHeaderTranslation + getGroupHeaderHeight().
        int y = collapsedMargin + currentHeaderTranslation + groupHeaderHeight;
        // Native getIntrinsicHeightAosp() is a second, separate accumulator:
        // it does NOT start at getGroupHeaderHeight().  Its first-child
        // mAdditionalExpandedHeaderMargin is cancelled by
        // getIntrinsicHeight()'s getGroupHeaderHeight()-extra subtraction for
        // expanded MIUI, and its collapsed bottom padding overlaps the
        // collapsed top inset.  Keeping both accumulators separate is what
        // makes the collapsed preview block vertically centred.
        int heightAccumulator = collapsedMargin + currentHeaderTranslation;
        for (int i = 0; i < attachedChildren.size(); i++) {
            View child = attachedChildren.get(i);
            child.measure(childWidth, childHeight);
            ExpandableViewStatePort state = states.get(child);
            state.resetViewState(child, child.getMeasuredHeight());
            state.excludedByLimit = i >= limit;
            state.hidden = false;
            state.alpha = state.excludedByLimit ? 0f : 1f;
            float collapsedScale = Math.max(0.5f, 1f - 0.05f * i);
            state.layerBackgroundScaleX = childrenExpanded ? 1f : collapsedScale;
            state.layerBackgroundScaleY = childrenExpanded ? 1f : collapsedScale;
            state.layerBackgroundAlpha = childrenExpanded ? 1f : 0f;
            state.layerContentScaleX = childrenExpanded ? 1f : collapsedScale;
            state.layerContentScaleY = childrenExpanded ? 1f : collapsedScale;
            state.layerContentAlpha = childrenExpanded ? 1f : 0f;
            if (i == 0) {
                if (childrenExpanded) {
                    // MIUI updateState adds only divider after the group header;
                    // getIntrinsicHeightAosp still accounts additional margin.
                    y += divider + (miui ? 0 : expandedMargin);
                    if (i < limit) heightAccumulator += expandedMargin + divider;
                }
            } else {
                int gap = childrenExpanded ? divider : childPadding;
                y += gap;
                if (i < limit) heightAccumulator += gap;
            }
            // Keep every attached child positioned even when outside the visible limit,
            // as updateState does; only intrinsic height stops at the limit.
            state.yTranslation = y;
            y += state.height;
            if (i < limit) heightAccumulator += state.height;
        }
        if (lowPriority) {
            intrinsicHeight = headerRegion;
        } else if (childrenExpanded) {
            if (miui) heightAccumulator += Math.max(0, headerRegion - expandedMargin);
            intrinsicHeight = heightAccumulator;
        } else {
            intrinsicHeight = heightAccumulator + bottomPadding;
        }
        // getGroupHeaderHeight() is measured + topPadding + bottomPadding. The
        // top padding belongs above the header (native's measured header sits
        // inside that region, not at its top edge), leaving only bottomPadding
        // between header and the first child. Laying the header out at y=0 put
        // both paddings below the measured header and made the expanded group
        // look 16dp too far from its first child.
        headerTopInset = childrenExpanded && miui && !bundle && header.getVisibility() != GONE
                ? ListMetrics.groupHeaderTopPadding(getContext()) : 0;
        setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(intrinsicHeight, heightSpec));
        actualHeight = getMeasuredHeight();
        clipBottomAmount = 0;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        header.layout(0, headerTopInset, r - l, headerTopInset + header.getMeasuredHeight());
        updateChildrenClipping();
    }

    /**
     * Native visual stacking puts the bottom child behind the cards above it.
     * ViewGroup's default order paints later indices last (on top), so draw
     * attached children from bottom to top and keep the header in front.
     */
    @Override protected int getChildDrawingOrder(int childCount, int drawingPosition) {
        if (attachedChildren.isEmpty()) {
            return drawingPosition;
        }
        int headerIndex = header == null ? -1 : indexOfChild(header);
        int[] attachedViewIndexes = new int[attachedChildren.size()];
        for (int i = 0; i < attachedViewIndexes.length; i++) {
            attachedViewIndexes[i] = indexOfChild(attachedChildren.get(i));
        }
        return ChildDrawingOrderPort.order(childCount, headerIndex,
                attachedViewIndexes, drawingPosition);
    }

    /** Final geometry: visible limit, actual height and child bottom clipping. */
    private void updateChildrenClipping() {
        int visibleBottom = Math.max(0, actualHeight - clipBottomAmount);
        for (View child : attachedChildren) {
            ExpandableViewStatePort target = states.get(child);
            target.location = parentLocation;
            target.hideSensitive = parentHideSensitive;
            target.inShelf = parentInShelf;
            target.zTranslation = childrenExpanded ? parentZTranslation : 0f;
            ExpandableViewStatePort state = motion.resolveChild(child, target,
                    attachedChildren.indexOf(child), attachedChildren.size());
            boolean outsideVisibleBounds = state.yTranslation >= visibleBottom;
            // Viewport/actual geometry hides immediately. The group visible-limit
            // fade stays on its linear alpha track until the transition ends.
            state.hidden = outsideVisibleBounds
                    || (!motion.isBusy() && target.excludedByLimit);
            if (state.hidden) state.alpha = 0f;
            state.clipBottomAmount = state.hidden ? 0 : Math.max(0, Math.min(state.height,
                    Math.round(state.yTranslation + state.height - visibleBottom)));
            motion.layoutAndApply(child, state, getWidth(), target.height);
        }
    }
}

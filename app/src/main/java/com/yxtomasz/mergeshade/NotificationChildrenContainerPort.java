package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Group-owned header and child states. Stable geometry follows the native container
 * metrics; the diagnostic header and module-owned rows still have local measurements.
 */
final class NotificationChildrenContainerPort extends ViewGroup {
    private View header;
    private View groupAppIcon;
    private FrameLayout groupNumberFrame;
    private TextView groupNumber;
    private final List<View> dividers = new ArrayList<>();
    private Supplier<View> dividerFactory;
    private int collapsedHeightForIcon;
    private float expandedFirstChildY;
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
    private int expandedHeaderMargin;
    private int parentLocation = ExpandableViewStatePort.LOCATION_UNKNOWN;
    private boolean parentHideSensitive;
    private boolean parentInShelf;
    private float parentZTranslation;
    private int measuredDividerHeight;
    private float dividerAlpha = 1f;
    private boolean showDividersWhenExpanded;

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

    /** Module-owned copy of the collapsed-group app icon (native injector mAppIcon). */
    void setGroupAppIcon(View icon) {
        if (groupAppIcon != icon) {
            if (groupAppIcon != null && groupAppIcon.getParent() == this) removeView(groupAppIcon);
            groupAppIcon = icon;
            if (icon != null) addView(icon, new LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        }
        updateGroupNumberBadge();
        requestLayout();
    }

    boolean hasGroupAppIcon() {
        return groupAppIcon != null;
    }

    /**
     * Native NotificationChildrenContainerInjectorImpl.mGroupNumberFl: a 34dp
     * locator frame over the app icon's top-right, containing an 18dp count
     * circle. It is drawn only for collapsed groups with more than one child.
     */
    private void updateGroupNumberBadge() {
        int count = attachedChildren.size();
        if (groupAppIcon == null || count <= 1) {
            if (groupNumberFrame != null) {
                groupNumberFrame.setAlpha(0f);
                groupNumberFrame.setVisibility(INVISIBLE);
            }
            return;
        }
        if (groupNumberFrame == null) createGroupNumberBadge();
        groupNumber.setText(String.valueOf(count));
        if (groupNumberFrame.getParent() != this) addView(groupNumberFrame);
        applyGroupAppIconMotion();
    }

    private void createGroupNumberBadge() {
        Context iconContext = groupAppIcon.getContext();
        int frameSize = ListMetrics.groupNumberFrameSize(iconContext);
        int badgeSize = ListMetrics.groupNumberSize(iconContext);
        FrameLayout frame = new FrameLayout(iconContext);
        frame.setClipChildren(false);
        frame.setClipToPadding(false);

        TextView number = new TextView(iconContext);
        number.setTextColor(ListMetrics.groupNumberTextColor(iconContext));
        number.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                ListMetrics.groupNumberTextSize(iconContext));
        number.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        number.setGravity(Gravity.CENTER);
        number.setPadding(0, ListMetrics.groupNumberTextPaddingTop(iconContext), 0, 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(ListMetrics.groupNumberBgColor(iconContext));
        number.setBackground(bg);
        number.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        // Preserve the previous badge's approved circular elevation shadow.
        number.setElevation(2.5f * iconContext.getResources().getDisplayMetrics().density);
        frame.addView(number, new FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.CENTER));

        groupNumberFrame = frame;
        groupNumber = number;
        addView(frame, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        requestLayout();
    }

    void setDividerFactory(Supplier<View> factory) {
        dividerFactory = factory;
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
        return GroupLimitPort.allowed(nativeLayout == null ? -1 : nativeLayout.visibleLimit,
                bundle, childrenExpanded, bundledGroup);
    }

    void setAttachedChildren(List<View> next) {
        if (groupAppIcon != null && groupAppIcon.getParent() == this) removeView(groupAppIcon);
        if (groupNumberFrame != null && groupNumberFrame.getParent() == this) {
            removeView(groupNumberFrame);
        }
        List<View> current = new ArrayList<>(attachedChildren);
        boolean membershipChanged = current.size() != next.size() || !next.containsAll(current);
        if (membershipChanged) {
            // Native removeNotification(): detach the divider at the removed
            // child's index, fade it in the container overlay, then drop it.
            for (int i = current.size() - 1; i >= 0; i--) {
                if (!next.contains(current.get(i)) && i < dividers.size()) {
                    animateRemovedDivider(i);
                }
            }
            for (View divider : new ArrayList<>(dividers)) {
                if (divider.getParent() == this) removeView(divider);
            }
            dividers.clear();
        }
        boolean[] keep = ChildOrderPort.keepInPlace(current, next);
        for (int i = 0; i < current.size(); i++) {
            View child = current.get(i);
            boolean desired = next.contains(child);
            if (!desired) states.remove(child);
            if (!desired || !keep[i]) {
                if (child.getParent() == this) removeView(child);
            }
        }
        for (int i = 0; i < next.size(); i++) {
            View child = next.get(i);
            int targetIndex = i + 1; // header is the separate first child
            if (child.getParent() == null || indexOfChild(child) != targetIndex) {
                if (child.getParent() instanceof ViewGroup) {
                    ((ViewGroup) child.getParent()).removeView(child);
                }
                addView(child, targetIndex, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            }
            if (!states.containsKey(child)) states.put(child, new ExpandableViewStatePort());
        }
        attachedChildren.clear();
        attachedChildren.addAll(next);
        if (groupAppIcon != null) addView(groupAppIcon);
        updateGroupNumberBadge();
        ensureDividers(next.size());
        requestLayout();
    }

    private void animateRemovedDivider(int index) {
        if (index < 0 || index >= dividers.size()) return;
        View divider = dividers.remove(index);
        if (divider.getParent() == this) removeView(divider);
        android.view.ViewGroupOverlay overlay = getOverlay();
        if (overlay == null) return;
        try {
            overlay.add(divider);
        } catch (RuntimeException e) {
            return;
        }
        android.animation.TimeInterpolator interpolator;
        try {
            Class<?> interpolators = Class.forName(
                    "com.android.app.animation.Interpolators", false,
                    divider.getContext().getClassLoader());
            interpolator = (android.animation.TimeInterpolator)
                    interpolators.getField("ALPHA_OUT").get(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            interpolator = new android.view.animation.DecelerateInterpolator();
        }
        divider.animate().cancel();
        divider.animate()
                .alpha(0f)
                .setDuration(210L)
                .setInterpolator(interpolator)
                .setStartDelay(0L)
                .withEndAction(() -> overlay.remove(divider))
                .start();
    }

    private void ensureDividers(int count) {
        while (dividers.size() > count) {
            View divider = dividers.remove(dividers.size() - 1);
            if (divider.getParent() == this) removeView(divider);
        }
        while (dividers.size() < count) {
            View divider = dividerFactory == null ? null : dividerFactory.get();
            if (divider == null) break;
            divider.setVisibility(INVISIBLE);
            divider.setAlpha(0f);
            dividers.add(divider);
            addView(divider, new LayoutParams(LayoutParams.MATCH_PARENT,
                    measuredDividerHeight > 0 ? measuredDividerHeight
                            : LayoutParams.WRAP_CONTENT));
        }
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

    /** Recorded native GroupHeader ViewState translationY after expansion. */
    float expandedHeaderTranslationY() {
        return ListMetrics.groupHeaderTopPadding(getContext());
    }

    /** Recorded native collapsed ViewState: additional expanded margin + header height. */
    float collapsedHeaderTranslationY() {
        return expandedHeaderMargin + header.getMeasuredHeight();
    }

    int attachedChildIndex(View child) { return attachedChildren.indexOf(child); }

    int attachedChildCount() { return attachedChildren.size(); }

    int firstChildTargetHeight() {
        if (attachedChildren.isEmpty()) return -1;
        ExpandableViewStatePort state = states.get(attachedChildren.get(0));
        return state == null ? -1 : state.height;
    }

    float firstChildTargetY() {
        if (attachedChildren.isEmpty()) return 0f;
        ExpandableViewStatePort state = states.get(attachedChildren.get(0));
        return state == null ? 0f : state.yTranslation;
    }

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
        measuredDividerHeight = Math.max(0, divider);
        dividerAlpha = layout == null ? 1f : layout.dividerAlpha;
        showDividersWhenExpanded = layout != null && layout.showDividersWhenExpanded;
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
        int dividerSpec = MeasureSpec.makeMeasureSpec(measuredDividerHeight, MeasureSpec.EXACTLY);
        for (View dividerView : dividers) dividerView.measure(childWidth, dividerSpec);
        if (miui && !childrenExpanded && inOwnerGroupTransition()
                && attachedChildren.size() > 3) {
            // Native updateState() collapsed MIUI branch:
            //   if (index >= 3 && isGroupExpansionChanging())
            //     childViewState.setYTranslation(
            //         "NCCInj.setYT.forChild",
            //         attachedChildren.get(2).getViewState().mYTranslation);
            // c3/c4 therefore converge onto the third compact preview slot
            // (index 2), not onto their own lower 55 px row slots. Without
            // this their old full-height cards finish below the preview card
            // and paint over the next top-level notification.
            ExpandableViewStatePort anchor = states.get(attachedChildren.get(2));
            if (anchor != null) {
                for (int i = 3; i < attachedChildren.size(); i++) {
                    ExpandableViewStatePort overLimit = states.get(attachedChildren.get(i));
                    if (overLimit != null) overLimit.yTranslation = anchor.yTranslation;
                }
            }
        }
        if (lowPriority) {
            intrinsicHeight = headerRegion;
        } else if (childrenExpanded) {
            if (miui) heightAccumulator += Math.max(0, headerRegion - expandedMargin);
            intrinsicHeight = heightAccumulator;
        } else {
            intrinsicHeight = heightAccumulator + bottomPadding;
        }
        if (!childrenExpanded) collapsedHeightForIcon = intrinsicHeight;
        if (groupAppIcon != null) {
            // The overlay lives in the plugin window, whose density differs from
            // SystemUI's. The copied ImageView keeps the native mAppIcon context, so
            // resolve the same dp resources in the same density as the native icon.
            int iconSize = ListMetrics.groupAppIconSize(groupAppIcon.getContext());
            groupAppIcon.measure(MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(iconSize, MeasureSpec.EXACTLY));
        }
        if (groupNumberFrame != null && groupAppIcon != null) {
            Context iconContext = groupAppIcon.getContext();
            int frameSize = ListMetrics.groupNumberFrameSize(iconContext);
            groupNumberFrame.measure(MeasureSpec.makeMeasureSpec(frameSize, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(frameSize, MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(intrinsicHeight, heightSpec));
        actualHeight = getMeasuredHeight();
        clipBottomAmount = 0;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        header.layout(0, 0, r - l, header.getMeasuredHeight());
        layoutGroupAppIcon(r - l);
        updateChildrenClipping();
    }

    private void layoutGroupAppIcon(int width) {
        if (groupAppIcon == null) return;
        Context iconContext = groupAppIcon.getContext();
        int size = ListMetrics.groupAppIconSize(iconContext);
        int collapsedHeight = collapsedHeightForIcon > 0 ? collapsedHeightForIcon : intrinsicHeight;
        int left = Math.min(ListMetrics.groupAppIconMargin(iconContext), Math.max(0, width - size));
        int top = Math.max(0, (collapsedHeight - size) / 2);
        groupAppIcon.layout(left, top, left + size, top + size);
        if (groupNumberFrame != null) {
            int frameSize = ListMetrics.groupNumberFrameSize(iconContext);
            int frameLeft = groupAppIcon.getRight()
                    - ListMetrics.groupNumberMarginEnd(iconContext) - frameSize;
            int frameTop = groupAppIcon.getTop() + ListMetrics.groupNumberMarginTop(iconContext);
            groupNumberFrame.layout(frameLeft, frameTop,
                    frameLeft + frameSize, frameTop + frameSize);
        }
        applyGroupAppIconMotion();
    }

    private void applyGroupAppIconMotion() {
        if (groupAppIcon == null) return;
        float expandedY = expandedFirstChildY > 0f ? expandedFirstChildY : firstChildTargetY();
        float alpha;
        float y;
        boolean ownTransition = inOwnerGroupTransition();
        if (!ownTransition) {
            alpha = childrenExpanded ? 0f : 1f;
            y = childrenExpanded ? expandedY : 0f;
        } else {
            // round75 INTERP: ImageView (mAppIcon) uses the group's default
            // expand curve (.99/.4) and collapse curve (.99/.7), for both
            // translationY and alpha. groupElement(.99/.2) made the icon
            // restore noticeably faster than the card.
            GroupMotionCurvePort.Curve curve = GroupMotionRolePort.curve(
                    motion.isTargetExpanded(), GroupMotionRolePort.Scope.TOP_LEVEL,
                    GroupMotionCurvePort.Property.TRANSLATION_Y, 0, 0);
            float progress = curve == null
                    ? motion.fraction() : curve.getInterpolation(motion.fraction());
            if (motion.isTargetExpanded()) {
                alpha = 1f - progress;
                y = expandedY * progress;
            } else {
                alpha = progress;
                y = expandedY * (1f - progress);
            }
        }
        groupAppIcon.setAlpha(Math.max(0f, Math.min(1f, alpha)));
        groupAppIcon.setTranslationY(y);
        groupAppIcon.setVisibility(alpha <= 0f && !ownTransition ? INVISIBLE : VISIBLE);
        if (groupNumberFrame != null) {
            float badgeAlpha = attachedChildren.size() > 1
                    ? Math.max(0f, Math.min(1f, alpha)) : 0f;
            groupNumberFrame.setAlpha(badgeAlpha);
            groupNumberFrame.setTranslationY(y);
            groupNumberFrame.setVisibility(badgeAlpha <= 0f && !ownTransition
                    ? INVISIBLE : VISIBLE);
        }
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
        int[] overlayIndexes;
        if (groupAppIcon == null) {
            overlayIndexes = new int[0];
        } else if (groupNumberFrame == null) {
            overlayIndexes = new int[]{ indexOfChild(groupAppIcon) };
        } else {
            overlayIndexes = new int[]{
                    indexOfChild(groupAppIcon), indexOfChild(groupNumberFrame) };
        }
        int[] extraIndexes = new int[dividers.size()];
        for (int i = 0; i < extraIndexes.length; i++) {
            extraIndexes[i] = indexOfChild(dividers.get(i));
        }
        return ChildDrawingOrderPort.orderAll(childCount, headerIndex, overlayIndexes,
                attachedViewIndexes, extraIndexes)[drawingPosition];
    }

    /** Final geometry: visible limit, actual height and child bottom clipping. */
    private void updateChildrenClipping() {
        if (childrenExpanded && !attachedChildren.isEmpty()) {
            ExpandableViewStatePort first = states.get(attachedChildren.get(0));
            if (first != null) expandedFirstChildY = first.yTranslation;
        }
        applyGroupAppIconMotion();
        int visibleBottom = Math.max(0, actualHeight - clipBottomAmount);
        boolean ownTransition = inOwnerGroupTransition();
        // Native TransformState/ViewClippingUtil.setClippingDeactivated walks
        // up from the transforming child content and turns off clipChildren on
        // every parent up to (not including) the group root row. Without this
        // the container still cuts the first child's full card while it fades
        // above the shrinking single-line row.
        boolean shouldClipChildren = !ownTransition;
        if (getClipChildren() != shouldClipChildren) {
            setClipChildren(shouldClipChildren);
        }
        for (View child : attachedChildren) {
            ExpandableViewStatePort target = states.get(child);
            target.location = parentLocation;
            target.hideSensitive = parentHideSensitive;
            target.inShelf = parentInShelf;
            target.zTranslation = childrenExpanded ? parentZTranslation : 0f;
            ExpandableViewStatePort state = motion.isGroupTransition() && !ownTransition
                    ? target.copy()
                    : motion.resolveChild(child, target,
                            attachedChildren.indexOf(child), attachedChildren.size());
            // Native child-in-group rows drop mClipToActualHeight while the
            // owning group transforms their content; clipping them to the
            // shrinking display height cuts the first child's full card.
            state.clipToActualHeight = GroupClipPort.clipsToActualHeight(ownTransition);
            // Viewport/actual geometry hides immediately. The group visible-limit
            // fade stays on its linear alpha track until the transition ends.
            state.hidden = GroupClipPort.hidden(Math.round(state.yTranslation),
                    visibleBottom, target.excludedByLimit, ownTransition);
            if (state.hidden) state.alpha = 0f;
            state.clipBottomAmount = GroupClipPort.clipBottom(Math.round(state.yTranslation),
                    state.height, visibleBottom, state.hidden, ownTransition);
            motion.layoutAndApply(child, state, getWidth(), target.height);
            // Native updateChildrenClipping() keeps the row in layout but marks
            // it INVISIBLE when it is hidden and the group is not fading through
            // an expansion/collapse window. Animation-owned children must stay
            // VISIBLE so alpha/translation can finish their native track.
            child.setVisibility(state.hidden && !ownTransition ? INVISIBLE : VISIBLE);
            int index = attachedChildren.indexOf(child);
            if (index >= 0 && index < dividers.size()) {
                View divider = dividers.get(index);
                divider.layout(0, 0, getWidth(), measuredDividerHeight);
                divider.setTranslationY(state.yTranslation - measuredDividerHeight);
                // Native ViewState gates divider alpha with
                // mShowDividersWhenExpanded (MIUI group expansion has it off).
                float alpha = childrenExpanded && showDividersWhenExpanded
                        && state.alpha != 0f ? dividerAlpha : 0f;
                divider.setAlpha(alpha);
                divider.setVisibility(alpha > 0f ? VISIBLE : INVISIBLE);
            }
        }
    }

    /**
     * Native groups wrap this container in their background port before
     * putting it into TreeRow. Walk up to the TreeRow owner instead of
     * comparing only the immediate parent.
     */
    private boolean inOwnerGroupTransition() {
        android.view.ViewParent parent = getParent();
        while (parent != null) {
            if (motion.isGroupTransitionOwner(parent)) return true;
            parent = parent.getParent();
        }
        return false;
    }
}

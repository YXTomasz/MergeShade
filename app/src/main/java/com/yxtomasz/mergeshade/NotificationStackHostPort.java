package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.util.Log;
import java.util.Objects;
import android.widget.TextView;
import android.widget.ScrollView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Standalone experimental host. Never takes ownership of real shade row Views. */
final class NotificationStackHostPort extends ViewGroup {
    interface Actions {
        void open(DataStore.Item item);
        void dismiss(DataStore.Item item, boolean wholeGroup);
        void manage(DataStore.Item item, View row);
    }
interface MediaCards {
    View create(DataStore.Item item);
    View createMinimalMediaBody(DataStore.Item item);
    void release(View card);
        int style();
        /** False where v1.1.5 kept its module-owned BigPicture/RemoteInput/media path. */
        boolean useLegacyRow(DataStore.Item item);
        /** Static post-processing v1.1.5 applied to a native template before wrapping. */
        void decorateNativeContent(View content, DataStore.Item item);
    }

    private final Actions actions;
    private final MediaCards mediaCards;
    private final StackAmbientStatePort ambient = new StackAmbientStatePort();
    private final StackScrollAlgorithmPort algorithm = new StackScrollAlgorithmPort();
    private final StackMotionPort motion;
    private final List<StackNodePort> nodes = new ArrayList<>();
    private final Map<String, StackNodePort> byKey = new LinkedHashMap<>();
    private final TextView empty;
    private boolean loggedViewport;
    private int lastContentHeight;
    private boolean scrollClampInProgress;
    private int lastTreeRoots = -1;
    private int lastTreeNodes = -1;
    private int lastTreeBranches = -1;
    private int lastTreeChildLinks = -1;
    private String lastRootKinds = "";
    private String pendingSwipeDismissKey;
    private long pendingSwipeDismissAt;
    private View pendingSwipeDismissView;
    private final List<View> exitingViews = new ArrayList<>();

    /** Modal copies rebuild from the Item, but need the native source state for the real glass background. */
    static NativeRowStatePort nativeStateForSourceRow(View row) {
        return row instanceof TreeRow ? ((TreeRow) row).nativeState : null;
    }

    NotificationStackHostPort(Context context, Actions actions, MediaCards mediaCards) {
        super(context);
        this.actions = actions;
        this.mediaCards = mediaCards;
        motion = new StackMotionPort(this::requestLayout);
        motion.setOnSettled(this::onMotionSettled);
        setClipChildren(false);
        ambient.paddingBetweenElements = ListMetrics.paddingBetweenElements(context);
        ambient.bundleGapHeight = ListMetrics.bundleGapHeight(context);
        ambient.bundleExpandedGapHeight = ListMetrics.bundleExpandedGapHeight(context);
        ambient.zDistanceBetweenElements = ListMetrics.zDistance(context);
        ambient.clipNotificationScrollToTop = ListMetrics.clipNotificationScrollToTop(context);
        empty = new TextView(context);
        empty.setText("暂无通知");
        empty.setTextColor(0xffd0d0d0);
        empty.setPadding(dp(12), dp(16), dp(12), dp(16));
        addView(empty, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    void submitTree(List<StackEntryModel> entries) {
        int previousContentHeight = lastContentHeight;
        // A tree replacement normally ends an active group transition. A
        // regular removal/height change instead starts a local gap-refill
        // transition from the last displayed geometry.
        boolean canReflow = !nodes.isEmpty()
                && (!motion.isBusy() || motion.isReflow());
        if (!canReflow) motion.cancelImmediate();
        Map<String, StackNodePort> next = new LinkedHashMap<>();
        boolean reused = false;
        NativeRowStatePort cardTemplate = findMediaCardTemplate(entries);
        for (StackEntryModel entry : entries) {
            if (entry == null || entry.key == null || next.containsKey(entry.key)) continue;
            if (entry.special != null && !entry.special.visible) continue;
            StackNodePort node = byKey.get(entry.key);
            boolean moduleMediaNewCard = entry.isModuleMedia()
                    && mediaCards != null
                    && mediaCards.style() == ConfigStore.MEDIA_STYLE_MINIMAL;
            boolean wantTreeRow = entry.special == null
                    && (!entry.isModuleMedia() || moduleMediaNewCard);
            if (node != null && (node.view instanceof TreeRow) != wantTreeRow) {
                if (node.view instanceof SpecialRow) {
                    ((SpecialRow) node.view).release();
                } else {
                    ((TreeRow) node.view).releaseLegacyMedia();
                }
                motion.forgetView(node.view);
                removeView(node.view);
                byKey.remove(entry.key);
                node = null;
            }
            if (node != null) reused = true;
            if (node == null) node = new StackNodePort(entry.key,
                    wantTreeRow ? new TreeRow(getContext()) : new SpecialRow(getContext()));
            node.kind = entry.kind;
            if (node.view instanceof TreeRow) {
                TreeRow row = (TreeRow) node.view;
                row.borrowedNativeState = entry.isModuleMedia() && entry.nativeState == null
                        ? cardTemplate : null;
                // A reused row may previously have been a group-preview child.
                // Top-level rows must never keep that compact preview state.
                row.groupPreview = false;
                row.collapsedGroupAction = null;
                row.bind(entry);
            }
            else if (!((SpecialRow) node.view).bind(entry)) continue;
            next.put(entry.key, node);
        }
        List<View> exitViews = new ArrayList<>();
        List<ExpandableViewStatePort> exitStarts = new ArrayList<>();
        List<AnimationEventPort> exitEvents = new ArrayList<>();
        if (canReflow && reused && !next.isEmpty()) {
            List<StackNodePort> removed = new ArrayList<>();
            for (StackNodePort old : byKey.values()) {
                if (!next.containsKey(old.key)) removed.add(old);
            }
            List<AnimationEventPort> events = new ArrayList<>();
            List<AnimationEventPort> removedEvents = new ArrayList<>();
            if (!removed.isEmpty()) {
                boolean matchedSwipe = false;
                long now = SystemClock.uptimeMillis();
                for (StackNodePort old : removed) {
                    boolean swipedOut = old.key.equals(pendingSwipeDismissKey)
                            && now - pendingSwipeDismissAt <= 2000L;
                    swipedOut |= old.view == pendingSwipeDismissView;
                    AnimationEventPort event = swipedOut
                            ? AnimationEventPort.removeSwipedOut(old.view)
                            : AnimationEventPort.remove(old.view);
                    removedEvents.add(event);
                    events.add(event);
                    matchedSwipe |= swipedOut;
                }
                events.add(AnimationEventPort.hideSensitive());
                if (matchedSwipe) {
                    pendingSwipeDismissKey = null;
                    pendingSwipeDismissView = null;
                }
            } else {
                events.add(AnimationEventPort.viewResize(null));
            }
            motion.beginReflow(previousContentHeight, events, 0L);
            Log.i(MergeShadeModule.TAG, "LS reflow events gen=" + motion.generation()
                    + " removed=" + removed.size()
                    + " type=" + events.get(0).animationType
                    + " filter=" + filterFlags(events));
            for (int i = 0; i < removed.size(); i++) {
                StackNodePort old = removed.get(i);
                if (!(old.view instanceof TreeRow)) continue;
                ExpandableViewStatePort start = motion.reflowStartState(old.view);
                if (start == null) continue;
                exitViews.add(old.view);
                exitStarts.add(start);
                exitEvents.add(removedEvents.get(i));
            }
        } else if (canReflow) {
            motion.cancelImmediate();
        }
        for (StackNodePort old : byKey.values()) {
            if (!next.containsKey(old.key)) {
                int exitIndex = exitViews.indexOf(old.view);
                if (exitIndex < 0) {
                    if (old.view instanceof SpecialRow) ((SpecialRow) old.view).release();
                    else if (old.view instanceof TreeRow) ((TreeRow) old.view).releaseLegacyMedia();
                }
                removeView(old.view);
            }
        }
        nodes.clear();
        nodes.addAll(next.values());
        logTreeShape(entries, next);
        for (int i = 0; i < nodes.size(); i++) {
            View view = nodes.get(i).view;
            int desired = i + 1;
            if (view.getParent() == null) {
                addView(view, desired, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            } else if (indexOfChild(view) != desired) {
                removeView(view);
                addView(view, desired, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            }
        }
        byKey.clear();
        byKey.putAll(next);
        for (int i = 0; i < exitViews.size(); i++) {
            View view = exitViews.get(i);
            exitingViews.add(view);
            addView(view);
            startRemovedRowExit(view, exitStarts.get(i), exitEvents.get(i));
        }
        empty.setVisibility(nodes.isEmpty() && exitingViews.isEmpty() ? VISIBLE : GONE);
        requestLayout();
    }

    /**
     * Media notifications come from the standalone media module and have no
     * NotificationEntry / NativeRowStatePort. Borrow a regular GLASS row's
     * background state only as a geometry/background prototype for the new
     * TreeRow card; the content itself never reads this prototype.
     */
    private NativeRowStatePort findMediaCardTemplate(List<StackEntryModel> entries) {
        if (mediaCards == null || mediaCards.style() != ConfigStore.MEDIA_STYLE_MINIMAL) return null;
        NativeRowStatePort fallback = null;
        for (StackEntryModel entry : entries) {
            if (entry == null || entry.special != null || entry.isModuleMedia()
                    || entry.nativeState == null) continue;
            if (!Boolean.TRUE.equals(entry.nativeState.isGlassMaterial())) continue;
            if ("notification".equals(entry.kind)) return entry.nativeState;
            if (fallback == null) fallback = entry.nativeState;
        }
        return fallback;
    }

    private static String filterFlags(List<AnimationEventPort> events) {
        AnimationFilterPort filter = StackStateAnimatorPort.prepare(events, 0L).filter;
        return "A" + (filter.animateAlpha ? 1 : 0)
                + "H" + (filter.animateHeight ? 1 : 0)
                + "T" + (filter.animateTopInset ? 1 : 0)
                + "X" + (filter.animateX ? 1 : 0)
                + "Y" + (filter.animateY ? 1 : 0)
                + "Z" + (filter.animateZ ? 1 : 0)
                + "S" + (filter.animateScale ? 1 : 0)
                + "DS" + (filter.animateHideSensitive ? 1 : 0)
                + "D" + (filter.hasDelays ? 1 : 0)
                + "G" + (filter.hasGoToFullShadeEvent ? 1 : 0);
    }

    /**
     * Transient-row half of the removal lifecycle. The view is already detached
     * from normal stack nodes; the local host keeps it painted above them until
     * its removal event length finishes, shrinking height / fading alpha
     * according to the same event filter.
     */
    private void startRemovedRowExit(final View view, ExpandableViewStatePort start,
                                     final AnimationEventPort event) {
        final int width = Math.max(1, getWidth());
        final int startHeight = Math.max(0, start.height);
        final float startY = start.yTranslation;
        float alpha = view.getAlpha();
        final boolean animateAlpha = event.filter.animateAlpha;
        final boolean animateHeight = event.filter.animateHeight;
        if (!animateAlpha && event.animationType == AnimationEventPort.REMOVE_SWIPED_OUT) {
            alpha = 0f;
            view.setAlpha(0f);
        }
        final float startAlpha = alpha;
        view.setTranslationY(startY);
        view.layout(0, 0, width, startHeight);
        view.setClipBounds(new android.graphics.Rect(0, 0, width, startHeight));
        final android.animation.TimeInterpolator ease =
                new android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f);
        android.animation.ValueAnimator animator =
                android.animation.ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(Math.max(1L, event.length));
        animator.setInterpolator(new android.view.animation.LinearInterpolator());
        animator.addUpdateListener(a -> {
            float eased = ease.getInterpolation((Float) a.getAnimatedValue());
            if (animateHeight) {
                int height = Math.max(0, Math.round(startHeight * (1f - eased)));
                view.layout(0, 0, width, height);
                view.setClipBounds(new android.graphics.Rect(0, 0, width, height));
            }
            if (animateAlpha) view.setAlpha(startAlpha * (1f - eased));
        });
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override public void onAnimationCancel(android.animation.Animator a) {
                cancelled = true;
            }

            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (cancelled) return;
        if (view.getParent() == NotificationStackHostPort.this) {
            removeView(view);
        }
        if (view instanceof TreeRow) ((TreeRow) view).releaseLegacyMedia();
        exitingViews.remove(view);
                motion.forgetView(view);
                if (nodes.isEmpty() && exitingViews.isEmpty()) {
                    empty.setVisibility(VISIBLE);
                }
                requestLayout();
                Log.i(MergeShadeModule.TAG, "LS exit end type=" + event.animationType
                        + " height=" + startHeight + " alpha=" + startAlpha);
            }
        });
        Log.i(MergeShadeModule.TAG, "LS exit start type=" + event.animationType
                + " length=" + event.length + " height=" + startHeight
                + " alpha=" + startAlpha + " animateHeight=" + animateHeight
                + " animateAlpha=" + animateAlpha);
        animator.start();
    }

    /** One compact line per distinct render-tree shape; no notification text is logged. */
    private void logTreeShape(List<StackEntryModel> entries, Map<String, StackNodePort> tree) {
        int[] totals = new int[3]; // nodes, branches, child links
        StringBuilder kinds = new StringBuilder();
        for (StackNodePort node : tree.values()) {
            if (kinds.length() > 0) kinds.append(',');
            kinds.append(node.kind);
            if (kinds.length() > 120) {
                kinds.setLength(117);
                kinds.append("...");
            }
        }
        java.util.HashSet<String> counted = new java.util.HashSet<>();
        for (StackEntryModel entry : entries) {
            if (entry == null || entry.key == null || !tree.containsKey(entry.key)
                    || (entry.special != null && !entry.special.visible) || !counted.add(entry.key)) continue;
            countTree(entry, totals);
        }
        String rootKinds = kinds.toString();
        if (tree.size() == lastTreeRoots && totals[0] == lastTreeNodes
                && totals[1] == lastTreeBranches && totals[2] == lastTreeChildLinks
                && rootKinds.equals(lastRootKinds)) return;
        lastTreeRoots = tree.size();
        lastTreeNodes = totals[0];
        lastTreeBranches = totals[1];
        lastTreeChildLinks = totals[2];
        lastRootKinds = rootKinds;
        Log.i(MergeShadeModule.TAG, "stack tree: roots=" + tree.size()
                + " nodes=" + totals[0] + " branches=" + totals[1]
                + " childLinks=" + totals[2] + " rootKinds=" + rootKinds);
    }

    private static void countTree(StackEntryModel entry, int[] totals) {
        totals[0]++;
        if (entry.children.isEmpty()) return;
        totals[1]++;
        totals[2] += entry.children.size();
        for (StackEntryModel child : entry.children) countTree(child, totals);
    }

    /** Reopen state: every expanded group returns to its initial collapsed state. */
    int collapseGroupsForReopen() {
        int collapsed = 0;
        for (StackNodePort node : nodes) {
            if (!(node.view instanceof TreeRow)) continue;
            TreeRow row = (TreeRow) node.view;
            if (row.group && row.expanded) {
                // Use the existing collapse transition path so the native group
                // background, header layers and child heights settle correctly.
                row.onGroupHeaderClick();
                collapsed++;
            }
        }
        return collapsed;
    }

    View firstRow() {
        for (StackNodePort node : nodes) if (!node.isSection()) return node.view;
        return null;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int childWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        int childHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        for (StackNodePort node : nodes) node.view.measure(childWidth, childHeight);
        readViewport();
        algorithm.resetViewStates(nodes, ambient);
        algorithm.calculateTargetClipping(nodes, ambient);
        if (clampScrollToContentHeight(ambient.contentHeight)) {
            readViewport();
            algorithm.resetViewStates(nodes, ambient);
            algorithm.calculateTargetClipping(nodes, ambient);
        }
        for (StackNodePort node : nodes) {
            if (node.view instanceof TreeRow) ((TreeRow) node.view).prepareGroupLayerTargets(node.state);
        }
        if (motion.isBusy()) motion.setTargetContentHeight(ambient.contentHeight);
        if (nodes.isEmpty()) empty.measure(childWidth, childHeight);
        int desired = nodes.isEmpty() ? empty.getMeasuredHeight()
                : motion.displayContentHeight(ambient.contentHeight);
        lastContentHeight = desired;
        setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(desired, heightSpec));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        if (nodes.isEmpty()) empty.layout(0, 0, r - l, empty.getMeasuredHeight());
        readViewport();
        layoutAndApply(r - l, true);
        motion.startIfPending();
    }

    /** Observe the already-existing ScrollView, without applying its translation again. */
    private boolean readViewport() {
        if (!(getParent() instanceof View)) return false;
        View content = (View) getParent();
        if (!(content.getParent() instanceof ScrollView)) return false;
        ScrollView scroll = (ScrollView) content.getParent();
        boolean changed = ambient.updateViewport(scroll.getScrollY(), scroll.getHeight(),
                scroll.getPaddingTop(), content.getTop() + getTop(),
                content.getTranslationY() + getTranslationY());
        if (!loggedViewport && ambient.layoutHeight > 0) {
            loggedViewport = true;
            Log.i(MergeShadeModule.TAG, "stack viewport active: height=" + ambient.layoutHeight
                    + " topPadding=" + ambient.topPadding + " bundleGap=" + ambient.bundleGapHeight
                    + " expandedGap=" + ambient.bundleExpandedGapHeight
                    + " clipTop=" + ambient.clipNotificationScrollToTop);
        }
        return changed;
    }

    void onViewportChanged() {
        if (scrollClampInProgress) return;
        if (readViewport() && !nodes.isEmpty()) {
            layoutAndApply(getWidth(), false);
        }
    }

    /**
     * Mirrors NSSL.clampScrollPosition: after content height shrinks, clamp
     * ownScrollY to the new range in the same pass. This is not a separate
     * scroll animation; the existing StackMotion from-state runs to the
     * targets recomputed with the clamped viewport.
     */
    private boolean clampScrollToContentHeight(int contentHeight) {
        if (getParent() == null) return false;
        android.view.ViewParent parent = getParent();
        BounceScrollView scroll = null;
        while (parent instanceof android.view.View) {
            if (parent instanceof BounceScrollView) {
                scroll = (BounceScrollView) parent;
                break;
            }
            parent = ((android.view.View) parent).getParent();
        }
        if (scroll == null) return false;
        int range = scroll.scrollRangeForContentHeight(contentHeight);
        if (scroll.getScrollY() <= range) return false;
        int oldScroll = scroll.getScrollY();
        scrollClampInProgress = true;
        try {
            scroll.scrollTo(scroll.getScrollX(), range);
        } finally {
            scrollClampInProgress = false;
        }
        if (motion.isBusy()) {
            // Only top-level rows live in content coordinates; child rows are
            // relative to their group container and must keep their state.
            float delta = range - oldScroll;
            for (StackNodePort node : nodes) motion.shiftFromY(node.view, delta);
        }
        Log.i(MergeShadeModule.TAG, "scroll clamp on content-height change: scrollY "
                + oldScroll + " -> " + range + " content=" + contentHeight);
        return true;
    }

    /**
     * The sole presentation pass for local stack rows. Target calculation stays
     * above this boundary; StackMotionPort writes the resulting display values.
     */
    private void layoutAndApply(int width, boolean layoutRows) {
        List<ExpandableViewStatePort> states = new ArrayList<>(nodes.size());
        for (StackNodePort node : nodes) {
            boolean groupRoot = node.view instanceof TreeRow && ((TreeRow) node.view).group;
            states.add(motion.resolveTopLevel(node.view, node.state, groupRoot));
        }
        // Project the displayed geometry through the current viewport after
        // interpolation; target-position clipping would hide a row too early.
        algorithm.updateViewportClipping(states, ambient);
        for (int i = 0; i < nodes.size(); i++) {
            StackNodePort node = nodes.get(i);
            ExpandableViewStatePort displayed = states.get(i);
            if (layoutRows) {
                motion.layoutAndApply(node.view, displayed, width, node.state.height);
            } else {
                motion.apply(node.view, displayed);
            }
        }
    }

    @Override protected void onDetachedFromWindow() {
        motion.cancelImmediate();
        super.onDetachedFromWindow();
    }

    private void onMotionSettled() {
        for (StackNodePort node : nodes) {
            if (node.view instanceof TreeRow) {
                ((TreeRow) node.view).settleTransitionViews();
            }
        }
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    /** Distinct module-owned section labels and an adapter for existing media cards. */
    private final class SpecialRow extends FrameLayout {
        View mediaCard;
        DataStore.Item boundMedia;
        int boundStyle = -1;
        SpecialRow(Context context) { super(context); }

        boolean bind(StackEntryModel entry) {
            if (!entry.isModuleMedia() || entry.item == null || mediaCards == null) return false;
            DataStore.Item item = entry.item;
            if (mediaCard != null && boundMedia != null && boundStyle == mediaCards.style() && Objects.equals(item.key, boundMedia.key)
                    && Objects.equals(item.mediaToken, boundMedia.mediaToken)
                    && Objects.equals(item.styleSig, boundMedia.styleSig)
                    && item.sbn == boundMedia.sbn) {
                boundMedia = item;
                return true;
            }
            release();
            try {
                mediaCard = mediaCards.create(item);
                if (mediaCard == null) return false;
                boundMedia = item;
                boundStyle = mediaCards.style();
                addView(mediaCard, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
                return true;
            } catch (RuntimeException e) {
                Log.w(MergeShadeModule.TAG, "experimental media bind unavailable", e);
                release();
                return false;
            }
        }

        void release() {
            if (mediaCard == null) return;
            mediaCards.release(mediaCard);
            removeView(mediaCard);
            mediaCard = null;
            boundMedia = null;
        }
    }

    /** Group owns a ChildrenContainer; individual rows reuse the existing content binder. */
    private final class TreeRow extends LinearLayout implements ExpandableViewStatePort.StateTarget, StackScrollAlgorithmPort.Row {
        final TextView groupHeader;
        View nativeGroupHeader;
        TextView nativeGroupInfo;
        View nativeGroupButton;
        final NotificationContentViewPort content;
        final NotificationChildrenContainerPort childContainer;
        View groupSurface;
        final Map<String, TreeRow> children = new LinkedHashMap<>();
        DataStore.Item currentItem;
        NativeRowStatePort nativeState;
        NativeRowStatePort borrowedNativeState;
        DataStore.Item fullBoundItem;
        ListNotificationRow nativeRow;
        BasicRow fallbackRow;
        View compactPreview;
        boolean compactPreviewNative;
        Object compactPreviewModel;
        View fullContent;
        View fullSurface;
        View fullSurfaceBase;
        boolean legacyFullContent;
        android.graphics.drawable.Drawable legacyBackground;
        boolean expanded;
        boolean bound;
        boolean group;
        boolean moduleMedia;
        boolean groupPreview;
        Runnable collapsedGroupAction;
        boolean showSummaryContent;
        int childCount;
        String groupLabel;
        String lastHeaderLayoutLog;
        String lastGroupBackgroundLog;
        int collapsedGroupBackgroundHeight;
        int groupBackgroundFromHeight = -1;
        int groupBackgroundToHeight = -1;
        float groupBackgroundFromTranslation;
        float groupBackgroundToTranslation = Float.NaN;
        private float swipeDownX;
        private float swipeDownY;
        private final float swipeSlop;
        private final float swipeEscapeVelocity;
        private float swipeLastX;
        private long swipeLastTime;
        private float swipeLastVx;
        private float swipePeakVx;
        private boolean swipeTracking;
        private boolean swipeDragging;
        private boolean swipeSettling;
        private boolean rowDragHandoff;
        private boolean swipeLongPressed;
        private android.animation.ValueAnimator groupPressAnimator;
        private float groupPressScale = 1f;
        private boolean groupPressArmed;
        private final int swipeLongPressTimeout;
        private final Runnable swipeLongPressTask = () -> {
            if (!swipeTracking || swipeDragging || swipeLongPressed || motion.isBusy()) return;
            // Groups switch on press completion / release through the press
            // state machine, never on ViewConfiguration's long-press timeout.
            if (group) return;
            swipeLongPressed = true;
            swipeTracking = false;
            DataStore.Item item = currentItem;
            resetPressScale();
            if (item != null) actions.manage(item, TreeRow.this);
        };

        TreeRow(Context context) {
            super(context);
            setOrientation(VERTICAL);
            setClipChildren(false);
            groupHeader = new TextView(context);
            groupHeader.setTextColor(0xff9fc5e2);
            groupHeader.setTextSize(13);
            groupHeader.setPadding(dp(12), dp(8), dp(12), dp(8));
            groupHeader.setBackgroundColor(0xff26323d);
            groupHeader.setOnClickListener(v -> onGroupHeaderClick());

            content = new NotificationContentViewPort(context, motion);
            addView(content, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            childContainer = new NotificationChildrenContainerPort(context, groupHeader, motion);
            addView(childContainer, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            groupSurface = childContainer;
            swipeSlop = ViewConfiguration.get(context).getScaledPagingTouchSlop();
            swipeEscapeVelocity = 500f
                    * context.getResources().getDisplayMetrics().density;
            swipeLongPressTimeout = Math.round(
                    ViewConfiguration.getLongPressTimeout() * 1.5f);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (swipeLongPressed) {
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    swipeLongPressed = false;
                    resetPressScale();
                }
                return true;
            }
            // Collapsed-preview children are visual rows inside the group
            // preview, not independent touch targets: the parent group owns
            // press/long-press before it expands. Their compactPreview click
            // still routes back to collapsedGroupAction on short release.
            if (!group && groupPreview) return false;
            boolean topLevelRow = getParent() == NotificationStackHostPort.this;
            boolean groupChildRow = getParent() instanceof NotificationChildrenContainerPort;
            if (motion.isBusy() || (!topLevelRow && !groupChildRow)
                    || currentItem == null || swipeSettling) {
                return false;
            }
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN
                    && isTouchInsideExpandedChild(ev)) {
                // Expanded group children own their touch entirely: parent must
                // not press-scale the whole group, start its long-press timer,
                // or intercept a horizontal swipe as a group swipe.
                removeCallbacks(swipeLongPressTask);
                swipeTracking = false;
                swipeDragging = false;
                return false;
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    swipeDownX = ev.getRawX();
                    swipeDownY = ev.getRawY();
                    swipeLastX = ev.getRawX();
                    swipeLastTime = ev.getEventTime();
                    swipeLastVx = 0f;
                    swipePeakVx = 0f;
                    swipeTracking = true;
                    swipeDragging = false;
                    swipeLongPressed = false;
                    rowDragHandoff = false;
                    removeCallbacks(swipeLongPressTask);
                    if (group && isTouchInsideGroupCollapseButton(ev)) {
                        // The collapse arrow is a button: it must collapse
                        // without scaling the group and without swipe gestures.
                        swipeTracking = false;
                        cancelGroupPressScale();
                        return false;
                    }
                    if (group) {
                        groupPressArmed = true;
                        animatePressDown();
                    } else {
                        animatePressDown();
                        postDelayed(swipeLongPressTask, swipeLongPressTimeout);
                    }
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (!swipeTracking) return false;
                    trackSwipeSample(ev);
                    float dx = ev.getRawX() - swipeDownX;
                    float dy = ev.getRawY() - swipeDownY;
                    if (Math.abs(dx) > swipeSlop || Math.abs(dy) > swipeSlop) {
                        removeCallbacks(swipeLongPressTask);
                        if (Math.abs(dy) >= Math.abs(dx)) {
                            swipeTracking = false;
                            swipeLastVx = 0f;
                            if (group) {
                                cancelGroupPressScale();
                            } else {
                                animate().cancel();
                                setScaleX(1f);
                                setScaleY(1f);
                            }
                            return startRowDragHandoff(ev);
                        }
                        swipeTracking = false;
                        swipeDragging = true;
                        if (group) {
                            cancelGroupPressScale();
                        } else {
                            animate().cancel();
                            setScaleX(1f);
                            setScaleY(1f);
                        }
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(swipeLongPressTask);
                    swipeTracking = false;
                    swipeLastVx = 0f;
                    resetPressScale();
                    return false;
                default:
                    return false;
            }
        }

        private boolean isTouchInsideExpandedChild(MotionEvent ev) {
            if (!group || !expanded || children.isEmpty()) return false;
            float rawX = ev.getRawX();
            float rawY = ev.getRawY();
            int[] loc = new int[2];
            for (TreeRow child : children.values()) {
                if (child == null || child.getParent() != childContainer
                        || child.getVisibility() == GONE) continue;
                child.getLocationOnScreen(loc);
                if (rawX >= loc[0] && rawX < loc[0] + child.getWidth()
                        && rawY >= loc[1] && rawY < loc[1] + child.getHeight()) {
                    return true;
                }
            }
            return false;
        }

        private boolean isTouchInsideGroupCollapseButton(MotionEvent ev) {
            View button = nativeGroupButton;
            if (!group || button == null || button.getVisibility() != VISIBLE
                    || button.getWidth() == 0 || button.getHeight() == 0) return false;
            int[] loc = new int[2];
            button.getLocationOnScreen(loc);
            float rawX = ev.getRawX();
            float rawY = ev.getRawY();
            if (rawX < loc[0] || rawX >= loc[0] + button.getWidth()) return false;
            if (expanded && isInsideExpandedHeaderBand(ev)) return true;
            return rawY >= loc[1] && rawY < loc[1] + button.getHeight();
        }

        /**
         * The expanded header lane spans the full gap from the group top
         * (including its top margin) to the first child notification top:
         * title, margins and the spaces above/below the native header view.
         */
        private boolean isInsideExpandedHeaderBand(MotionEvent ev) {
            if (!group || !expanded || children.isEmpty()) return false;
            int[] location = new int[2];
            getLocationOnScreen(location);
            float rawX = ev.getRawX();
            float rawY = ev.getRawY();
            if (rawX < location[0] || rawX >= location[0] + getWidth()) return false;
            float bottom = Float.MAX_VALUE;
            for (TreeRow child : children.values()) {
                if (child == null || child.getVisibility() == GONE) continue;
                child.getLocationOnScreen(location);
                bottom = Math.min(bottom, location[1]);
            }
            if (bottom == Float.MAX_VALUE) return false;
            int[] groupLocation = new int[2];
            getLocationOnScreen(groupLocation);
            return rawY >= groupLocation[1] && rawY < bottom;
        }

        /** The existing self-managed overscroll must receive vertical drags
         * even when the ScrollView has no scroll range and would not
         * intercept on its own. */
        private boolean startRowDragHandoff(MotionEvent ev) {
            BounceScrollView scroll = findBounceScrollView();
            if (scroll == null) return false;
            scroll.handleRowDragDown();
            scroll.handleRowDragEvent(ev);
            rowDragHandoff = true;
            return true;
        }

        private BounceScrollView findBounceScrollView() {
            android.view.ViewParent parent = getParent();
            while (parent instanceof View) {
                if (parent instanceof BounceScrollView) return (BounceScrollView) parent;
                parent = ((View) parent).getParent();
            }
            return null;
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (swipeLongPressed) {
                if (ev.getActionMasked() == MotionEvent.ACTION_UP
                        || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    swipeLongPressed = false;
                    resetPressScale();
                }
                return true;
            }
            if (rowDragHandoff) {
                BounceScrollView scroll = findBounceScrollView();
                if (scroll != null) scroll.handleRowDragEvent(ev);
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    rowDragHandoff = false;
                    swipeTracking = false;
                    swipeLastVx = 0f;
                }
                return true;
            }
            if (!swipeDragging && group && groupPressArmed) {
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) return true;
                if (action == MotionEvent.ACTION_UP) {
                    removeCallbacks(swipeLongPressTask);
                    swipeTracking = false;
                    swipeLastVx = 0f;
                    resetPressScale();
                    onGroupHeaderClick();
                    return true;
                }
                if (action == MotionEvent.ACTION_CANCEL) {
                    removeCallbacks(swipeLongPressTask);
                    swipeTracking = false;
                    swipeLastVx = 0f;
                    resetPressScale();
                    return true;
                }
                if (action == MotionEvent.ACTION_MOVE) {
                    trackSwipeSample(ev);
                    float dx = ev.getRawX() - swipeDownX;
                    float dy = ev.getRawY() - swipeDownY;
                    if (Math.abs(dx) > swipeSlop || Math.abs(dy) > swipeSlop) {
                        removeCallbacks(swipeLongPressTask);
                        if (Math.abs(dy) >= Math.abs(dx)) {
                            swipeTracking = false;
                            swipeLastVx = 0f;
                            cancelGroupPressScale();
                            return startRowDragHandoff(ev);
                        }
                        swipeTracking = false;
                        swipeDragging = true;
                        swipeLongPressed = false;
                        cancelGroupPressScale();
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        return true;
                    }
                }
                return true;
            }
            if (!swipeDragging) return super.onTouchEvent(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    trackSwipeSample(ev);
                    float moveDx = swipeTranslation(ev.getRawX() - swipeDownX);
                    setTranslationX(moveDx);
                    setAlpha(1f - Math.min(1f,
                            Math.abs(moveDx) / Math.max(1f, getWidth())));
                    return true;
                case MotionEvent.ACTION_UP: {
                    float rawDx = ev.getRawX() - swipeDownX;
                    float dx = swipeTranslation(rawDx);
                    float vx = swipeLastVx;
                    if (swipePeakVx * rawDx > 0f
                            && Math.abs(swipePeakVx) > Math.abs(vx)) {
                        vx = swipePeakVx;
                    }
                    swipeDragging = false;
                    boolean far = Math.abs(dx) > getWidth() * 0.60f;
                    boolean fast = Math.abs(vx) > swipeEscapeVelocity
                            && Math.signum(vx) == Math.signum(dx);
                    boolean dismiss = currentItem != null && currentItem.clearable
                            && (far || fast);
                    float direction = fast ? Math.signum(vx) : Math.signum(dx);
                    if (direction == 0f) direction = dx >= 0f ? 1f : -1f;
                    Log.i(MergeShadeModule.TAG, "tree swipe finish dx=" + dx
                            + " vx=" + vx + " far=" + far + " fast=" + fast
                            + " dismiss=" + dismiss);
                    finishSwipe(dismiss, direction, fast, dx, vx);
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    swipeDragging = false;
                    finishSwipe(false, 1f, false, 0f, 0f);
                    return true;
                default:
                    return true;
            }
        }

        private float swipeTranslation(float dx) {
            float width = Math.max(1f, getWidth());
            if (currentItem != null && !currentItem.clearable) {
                float abs = Math.abs(dx);
                float sign = dx < 0f ? -1f : (dx > 0f ? 1f : 0f);
                float max = width * 0.3f;
                if (abs >= width) return sign * max;
                return sign * max * (float) Math.sin(abs / width * Math.PI / 2.0d);
            }
            return Math.max(-width, Math.min(width, dx));
        }

        private void animatePressDown() {
            if (group) {
                float amplitude = Math.abs(groupPressScale - 0.9f);
                MiuixSpringEase.Spring ease = MiuixSpringEase.pressDown(
                        amplitude, MiuixSpringEase.MIN_VISIBLE_SCALE);
                cancelGroupPressAnimator();
                startGroupPressAnimator(0.9f, ease, true);
                return;
            }
            float amplitude = Math.max(Math.abs(getScaleX() - 0.9f),
                    Math.abs(getScaleY() - 0.9f));
            MiuixSpringEase.Spring ease = MiuixSpringEase.pressDown(
                    amplitude, MiuixSpringEase.MIN_VISIBLE_SCALE);
            animate().cancel();
            animate().scaleX(0.9f).scaleY(0.9f)
                    .setDuration(ease.durationMs())
                    .setInterpolator(ease)
                    .start();
        }

        private void resetPressScale() {
            if (group) {
                groupPressArmed = false;
                cancelGroupPressAnimator();
                float amplitude = Math.abs(groupPressScale - 1f);
                if (amplitude < 0.001f) {
                    groupPressScale = 1f;
                    setScaleX(1f);
                    setScaleY(1f);
                    return;
                }
                MiuixSpringEase.Spring ease = MiuixSpringEase.pressUp(
                        amplitude, MiuixSpringEase.MIN_VISIBLE_SCALE);
                startGroupPressAnimator(1f, ease, false);
                return;
            }
            animate().cancel();
            float amplitude = Math.max(Math.abs(getScaleX() - 1f),
                    Math.abs(getScaleY() - 1f));
            if (amplitude < 0.001f) {
                setScaleX(1f);
                setScaleY(1f);
                return;
            }
            MiuixSpringEase.Spring ease = MiuixSpringEase.pressUp(
                    amplitude, MiuixSpringEase.MIN_VISIBLE_SCALE);
            animate().scaleX(1f).scaleY(1f)
                    .setDuration(ease.durationMs())
                    .setInterpolator(ease)
                    .start();
        }

        private void cancelGroupPressAnimator() {
            android.animation.ValueAnimator animator = groupPressAnimator;
            if (animator == null) return;
            groupPressAnimator = null;
            animator.cancel();
        }

        private void cancelGroupPressScale() {
            groupPressArmed = false;
            cancelGroupPressAnimator();
            groupPressScale = 1f;
            setScaleX(1f);
            setScaleY(1f);
        }

        /**
         * Press feedback is independent from the 550ms group geometry motion.
         * A group toggle happens either on early release (the normal click
         * path) or automatically when the down animation reaches its 0.9 end
         * while the gesture is still armed. Cancellation never toggles.
         */
        private void startGroupPressAnimator(float target, MiuixSpringEase.Spring ease,
                                             boolean downAnimation) {
            android.animation.ValueAnimator animator =
                    android.animation.ValueAnimator.ofFloat(groupPressScale, target);
            animator.setDuration(ease.durationMs());
            animator.setInterpolator(ease);
            groupPressAnimator = animator;
            animator.addUpdateListener(a -> {
                if (groupPressAnimator != a) return;
                groupPressScale = (Float) a.getAnimatedValue();
                setScaleX(groupPressScale);
                setScaleY(groupPressScale);
            });
            animator.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator a) {
                    if (groupPressAnimator != a) return;
                    groupPressAnimator = null;
                    if (!downAnimation || !groupPressArmed) return;
                    groupPressArmed = false;
                    swipeTracking = false;
                    swipeLongPressed = true;
                    resetPressScale();
                    onGroupHeaderClick();
                }
            });
            animator.start();
        }

        private void trackSwipeSample(MotionEvent ev) {
            long time = ev.getEventTime();
            float x = ev.getRawX();
            if (time > swipeLastTime) {
                swipeLastVx = (x - swipeLastX) * 1000f / (time - swipeLastTime);
                if (Math.abs(swipeLastVx) > Math.abs(swipePeakVx)) {
                    swipePeakVx = swipeLastVx;
                }
                swipeLastX = x;
                swipeLastTime = time;
            }
        }

        private void finishSwipe(final boolean dismiss, final float direction,
                                 final boolean fast, final float dx, final float vx) {
            swipeSettling = true;
            android.view.ViewPropertyAnimator animator = animate();
            if (dismiss) {
                long duration = 180L;
                android.animation.TimeInterpolator interpolator =
                        new android.view.animation.DecelerateInterpolator(1.6f);
                if (!fast) {
                    float distance = Math.max(1f, getWidth() * Math.abs(direction) - Math.abs(dx));
                    duration = Math.min(100L, Math.max(1L,
                            Math.round(distance * 1000f / Math.max(1f, Math.abs(vx)))));
                    interpolator = new android.view.animation.AccelerateDecelerateInterpolator();
                }
                animator.translationX(direction * Math.max(1f, getWidth()))
                        .alpha(0f)
                        .setDuration(duration)
                        .setInterpolator(interpolator)
                        .withEndAction(() -> {
                            swipeSettling = false;
                            DataStore.Item item = currentItem;
                            if (item != null) {
                                pendingSwipeDismissKey = item.key;
                                pendingSwipeDismissView = TreeRow.this;
                                pendingSwipeDismissAt = SystemClock.uptimeMillis();
                                actions.dismiss(item, group);
                            }
                        });
            } else {
                float startTranslation = getTranslationX();
                MiuixSpringEase.Spring snapBack = MiuixSpringEase.swipeSnapBack(
                        Math.abs(startTranslation), MiuixSpringEase.MIN_VISIBLE_PIXELS);
                animator.translationX(0f)
                        .alpha(1f)
                        .setDuration(snapBack.durationMs())
                        .setInterpolator(snapBack)
                        .withEndAction(() -> swipeSettling = false);
            }
            animator.start();
        }

        void bind(StackEntryModel entry) {
            moduleMedia = entry.isModuleMedia();
            group = !"notification".equals(entry.kind) && !moduleMedia;
            nativeState = entry.nativeState != null ? entry.nativeState : borrowedNativeState;
            if (group && nativeState != null) {
                // Group expansion belongs to this host. Do not copy or write the
                // original notification center's GroupExpansionManager state.
                if (nativeGroupHeader == null) bindNativeGroupHeader();
            }
            childCount = entry.notificationCount();
            groupLabel = entry.item == null ? null : entry.item.appLabel;
            // A group summary supplies the header/identity, not an independent contracted card.
            showSummaryContent = !group || entry.children.isEmpty();
            childContainer.setGroupType("bundle".equals(entry.kind), entry.bundledGroup);
            bindContent(entry.item);
            Map<String, TreeRow> next = new LinkedHashMap<>();
            for (StackEntryModel child : entry.children) {
                if (child == null || next.containsKey(child.key)) continue;
                TreeRow row = children.get(child.key);
                if (row == null) row = new TreeRow(getContext());
                row.collapsedGroupAction = this::onGroupHeaderClick;
                row.groupPreview = !expanded;
                row.bind(child);
                next.put(child.key, row);
            }
            List<View> views = new ArrayList<>(next.values());
            childContainer.setAttachedChildren(views);
            if (group) {
                View appIcon = nativeState == null ? null : nativeState.createNativeGroupAppIcon();
                if (appIcon != null) childContainer.setGroupAppIcon(appIcon);
            }
            children.clear();
            children.putAll(next);
            updateGroupVisibility();
            bound = true;
            if (nativeState != null) {
                nativeState.logBackgroundState();
            }
        }

        private void setExpanded(boolean value) {
            if (expanded == value) return;
            expanded = value;
        }

        private void onGroupHeaderClick() {
            if (!group) return;
            boolean requested = !expanded;
            // Recovery and the geometry transition start together. Press
            // scale is never folded into the StackMotion from snapshot.
            resetPressScale();
            if (isLaidOut() && !children.isEmpty()) {
                if (groupSurface instanceof NativeRowBackgroundPort) {
                    NativeRowBackgroundPort surface = (NativeRowBackgroundPort) groupSurface;
                    int current = surface.nativeActualHeight();
                    if (current <= 0) current = surface.getHeight();
                    float currentTranslation = surface.background.getY();
                    if (requested) {
                        if (current > 0) collapsedGroupBackgroundHeight = current;
                        groupBackgroundFromHeight = current;
                        groupBackgroundToHeight = -1;
                        groupBackgroundFromTranslation = currentTranslation;
                        groupBackgroundToTranslation = Float.NaN;
                    } else {
                        groupBackgroundFromHeight = current;
                        groupBackgroundToHeight = collapsedGroupBackgroundHeight > 0
                                ? collapsedGroupBackgroundHeight : current;
                        groupBackgroundFromTranslation = currentTranslation;
                        groupBackgroundToTranslation = 0f;
                    }
                }
                motion.begin(requested, lastContentHeight);
            }
            setExpanded(requested);
            updateGroupVisibility();
            requestLayout();
            Boolean original = nativeState == null ? null : nativeState.isGroupExpanded();
            Log.i(MergeShadeModule.TAG, "local group expansion: requested=" + requested
                    + " actual=" + expanded + " original=" + original);
        }

        private void settleTransitionViews() {
            content.settleTransition();
            for (TreeRow child : children.values()) child.settleTransitionViews();
            if (group) updateGroupBackground();
        }

        private void onGroupPreviewClick(DataStore.Item item) {
            if (collapsedGroupAction != null) collapsedGroupAction.run();
            else actions.open(item);
        }

        private void bindNativeGroupHeader() {
            View header = nativeState.createNativeGroupHeader();
            if (header == null) return;
            nativeGroupHeader = header;
            // MIUI's group header text is also a group toggle area: a short
            // tap must fire immediately on release, not after a long-press
            // timeout. The collapse arrow keeps its own child click.
            header.setOnClickListener(v -> onGroupHeaderClick());
            int infoId = header.getResources().getIdentifier(
                    "group_info", "id", "com.android.systemui");
            if (infoId == 0) infoId = 0x7f0b04f0;
            nativeGroupInfo = header.findViewById(infoId);
            int buttonId = header.getResources().getIdentifier(
                    "collapse_button", "id", "com.android.systemui");
            if (buttonId == 0) buttonId = 0x7f0b0291;
            nativeGroupButton = header.findViewById(buttonId);
            if (nativeGroupButton != null) nativeGroupButton.setOnClickListener(v -> onGroupHeaderClick());
            childContainer.setHeader(header);
            nativeState.bindNativeGroupHeaderBinders(header);
            Log.i(MergeShadeModule.TAG, "native group header active: "
                    + header.getClass().getSimpleName());
        }

        private void updateGroupVisibility() {
            NativeRowStatePort.GroupLayout layout = group && nativeState != null
                    ? nativeState.groupLayout(expanded) : null;
            childContainer.setNativeLayout(layout);
            childContainer.setVisibility(group ? VISIBLE : GONE);
            childContainer.setChildrenExpanded(expanded);
            // Compute after applying the new expanded state: the low-priority collapsed
            // branch returns visibleLimit=0 only after childrenExpanded is false.
            boolean hasCollapsedPreview = !expanded && nativeState != null
                    && !children.isEmpty()
                    && childContainer.getMaxAllowedVisibleChildren() > 0;
            View visibleHeader = nativeGroupHeader != null ? nativeGroupHeader : groupHeader;
            if (nativeGroupHeader != null) applyNativeHeaderSettled();
            else visibleHeader.setVisibility(group && (expanded || !hasCollapsedPreview)
                    ? VISIBLE : GONE);
            if (group && hasCollapsedPreview) {
                childContainer.setOnClickListener(v -> onGroupHeaderClick());
            } else {
                childContainer.setOnClickListener(null);
                childContainer.setClickable(false);
            }
            String label = groupLabel == null || groupLabel.isEmpty() ? "" : groupLabel + " · ";
            if (layout != null && !layout.headerText.isEmpty()) label = layout.headerText + " · ";
            String action = expanded ? "折叠通知组" : "展开通知组";
            groupHeader.setText(layout != null && !layout.headerText.isEmpty()
                    ? label + action : label + action + " · " + childCount);
            if (nativeGroupInfo != null) {
                nativeGroupInfo.setText(layout != null && !layout.headerText.isEmpty()
                        ? layout.headerText : label + action + " · " + childCount);
            }
            for (TreeRow child : children.values()) {
                child.setGroupPreview(group && !expanded);
            }
            updateGroupBackground();
        }

        private void updateGroupBackground() {
            if (!group || childCount == 0 || nativeState == null) return;
            if (!(groupSurface instanceof NativeRowBackgroundPort)) {
                int index = indexOfChild(childContainer);
                if (index >= 0) removeView(childContainer);
                View wrapped = nativeState.wrapGroupWithInitializedBackground(childContainer);
                if (wrapped != null) {
                    groupSurface = wrapped;
                    addView(wrapped, Math.max(0, index), new LinearLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
                } else {
                    addView(childContainer, Math.max(0, index), new LinearLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
                }
            }
            if (groupSurface instanceof NativeRowBackgroundPort) {
                nativeState.syncNativeBackground(groupSurface);
                NativeRowBackgroundPort glassSurface = (NativeRowBackgroundPort) groupSurface;
                Boolean glass = nativeState.isGlassMaterial();
                // Round-73/75 root: visible (bga=1) at rest collapsed and through
                // the expansion window, then GONE at settle. Its View height stays
                // full, while mActualHeight shrinks 256 -> 199 and its visible
                // superTranslationY moves 0 -> 160 (the first child's slot).
                boolean keepGroupBackground = !expanded || motion.isGroupTransition();
                if (Boolean.TRUE.equals(glass) && keepGroupBackground) {
                    MiGlassCardPort.apply(glassSurface);
                } else if (MiGlassCardPort.isActive(glassSurface)) {
                    MiGlassCardPort.clear(glassSurface);
                }
                View bg = glassSurface.background;
                bg.setVisibility(keepGroupBackground ? VISIBLE : GONE);
                if (keepGroupBackground) bg.setAlpha(1f);
                boolean visible = bg.getVisibility() == VISIBLE && bg.getAlpha() > 0f;
                groupHeader.setBackgroundColor(visible ? 0 : 0xff26323d);
                String signature = "expanded=" + expanded + " busy=" + motion.isGroupTransition()
                        + " glass=" + MiGlassCardPort.isActive(glassSurface)
                        + " bgVis=" + bg.getVisibility() + " bgA=" + bg.getAlpha()
                        + " bgH=" + bg.getHeight()
                        + " bgActual=" + glassSurface.nativeActualHeight()
                        + " groupH=" + groupSurface.getHeight();
                if (!signature.equals(lastGroupBackgroundLog)) {
                    lastGroupBackgroundLog = signature;
                    Log.i(MergeShadeModule.TAG, "local group background: " + signature);
                }
            }
        }

        @Override public int updateChildNotGoneIndices(int nextIndex) {
            return group ? childContainer.updateNotGoneIndices(nextIndex) : nextIndex;
        }

        @Override public boolean isGroupExpandedForStack() { return group && expanded; }

        @Override public void applyStackState(ExpandableViewStatePort state) {
            if (group) {
                // StackMotion owns geometry only for the group root. The
                // independent press animation owns this scale.
                setScaleX(groupPressScale);
                setScaleY(groupPressScale);
                childContainer.setParentState(state, childContainer.getTop());
                applyGroupLayerState(state);
                if (groupSurface instanceof NativeRowBackgroundPort) {
                    NativeRowBackgroundPort surface = (NativeRowBackgroundPort) groupSurface;
                    int backgroundHeight = state.height;
                    if (motion.isGroupTransition() && groupBackgroundFromHeight >= 0
                            && groupBackgroundToHeight >= 0) {
                        float progress = GroupMotionRolePort.groupElement()
                                .getInterpolation(motion.fraction());
                        backgroundHeight = Math.round(groupBackgroundFromHeight
                                + (groupBackgroundToHeight - groupBackgroundFromHeight) * progress);
                    } else if (motion.isGroupTransition() && groupBackgroundFromHeight >= 0) {
                        int target = childContainer.firstChildTargetHeight();
                        if (target > 0) {
                            groupBackgroundToHeight = target;
                            groupBackgroundToTranslation = childContainer.firstChildTargetY();
                            float progress = GroupMotionRolePort.groupElement()
                                    .getInterpolation(motion.fraction());
                            backgroundHeight = Math.round(groupBackgroundFromHeight
                                    + (target - groupBackgroundFromHeight) * progress);
                        }
                    } else if (expanded && groupBackgroundToHeight > 0) {
                        backgroundHeight = groupBackgroundToHeight;
                    }
                    surface.setNativeActualHeight(backgroundHeight);
                    MiGlassCardPort.updateHeight(surface, backgroundHeight);
                    if (motion.isGroupTransition() && !Float.isNaN(groupBackgroundToTranslation)) {
                        GroupMotionCurvePort.Curve translationCurve = GroupMotionRolePort.curve(
                                motion.isTargetExpanded(), GroupMotionRolePort.Scope.TOP_LEVEL,
                                GroupMotionCurvePort.Property.TRANSLATION_Y, 0, 0);
                        float progress = translationCurve == null
                                ? motion.fraction() : translationCurve.getInterpolation(motion.fraction());
                        float translationY = groupBackgroundFromTranslation
                                + (groupBackgroundToTranslation - groupBackgroundFromTranslation) * progress;
                        applySuperTranslationY(surface.background, translationY);
                    }
                }
            }
            else {
                applyContentLayerState(state);
                if (fullSurface instanceof NativeRowBackgroundPort) {
                    MiGlassCardPort.updateHeight((NativeRowBackgroundPort) fullSurface, state.height);
                }
            }
        }

        /** Targets for the top-level group's native header layer. */
        private void prepareGroupLayerTargets(ExpandableViewStatePort state) {
            if (!group || nativeGroupHeader == null) return;
            state.layerHeaderAlpha = expanded ? 1f : 0f;
            state.layerHeaderTranslationY = expanded
                    ? childContainer.expandedHeaderTranslationY()
                    : childContainer.collapsedHeaderTranslationY();
        }

        private void applyGroupLayerState(ExpandableViewStatePort state) {
            if (nativeGroupHeader == null) return;
            nativeGroupHeader.setAlpha(clamp01(state.layerHeaderAlpha));
            nativeGroupHeader.setTranslationY(state.layerHeaderTranslationY);
            applySuperTranslationY(nativeGroupHeader, state.layerHeaderTranslationY);
            if (motion.isGroupTransition()) {
                nativeGroupHeader.setVisibility(VISIBLE);
            } else {
                nativeGroupHeader.setVisibility(expanded || !hasCollapsedPreview()
                        ? VISIBLE : INVISIBLE);
            }
            View first = children.isEmpty() ? null : children.values().iterator().next();
            String signature = "expanded=" + expanded + " busy=" + motion.isGroupTransition()
                    + " top=" + getTop() + " headerTop=" + nativeGroupHeader.getTop()
                    + " headerTranslation=" + nativeGroupHeader.getTranslationY()
                    + " headerHeight=" + nativeGroupHeader.getMeasuredHeight()
                    + " headerVisibility=" + nativeGroupHeader.getVisibility()
                    + " headerAlpha=" + nativeGroupHeader.getAlpha()
                    + " containerTop=" + childContainer.getTop()
                    + " firstTop=" + (first == null ? -1 : first.getTop());
            if (!signature.equals(lastHeaderLayoutLog)) {
                lastHeaderLayoutLog = signature;
                Log.i(MergeShadeModule.TAG, "local group header layout: " + signature);
            }
        }

        /**
         * The native background and content child are separate animated views.
         * In this host the full grown card carries the two layers; compact
         * previews remain owned by NotificationContentViewPort's lifecycle.
         */
        private void applyContentLayerState(ExpandableViewStatePort state) {
            content.applyGroupPreviewMotion(motion.fraction(), motion.isTargetExpanded());
            if (!(fullSurface instanceof NativeRowBackgroundPort)) return;
            NativeRowBackgroundPort surface = (NativeRowBackgroundPort) fullSurface;
            surface.background.setScaleX(state.layerBackgroundScaleX);
            surface.background.setScaleY(state.layerBackgroundScaleY);
            applySuperScale(surface.background, state.layerBackgroundScaleX, state.layerBackgroundScaleY);
            surface.background.setAlpha(clamp01(state.layerBackgroundAlpha));
            surface.content.setScaleX(state.layerContentScaleX);
            surface.content.setScaleY(state.layerContentScaleY);
            surface.content.setAlpha(clamp01(state.layerContentAlpha));
        }

        /**
         * NotificationBackgroundView extends PropertiesFrameLayout, whose
         * setScaleX() only writes the logical _scaleX field. Rendering and matrix
         * transforms use the super View scale, so the super setter is required.
         */
        private void applySuperScale(View view, float sx, float sy) {
            try {
                view.getClass().getMethod("setSuperScaleX", float.class).invoke(view, sx);
                view.getClass().getMethod("setSuperScaleY", float.class).invoke(view, sy);
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }

        private float clamp01(float value) {
            return Math.max(0f, Math.min(1f, value));
        }

        private boolean hasCollapsedPreview() {
            return !expanded && nativeState != null && !children.isEmpty()
                    && childContainer.getMaxAllowedVisibleChildren() > 0;
        }

        /** Header is placed at its settled position; no transition values are applied. */
        private void applyNativeHeaderSettled() {
            if (!group || nativeGroupHeader == null) return;
            if (motion.isGroupTransition()) {
                nativeGroupHeader.setVisibility(VISIBLE);
                return;
            }
            if (expanded || !hasCollapsedPreview()) {
                nativeGroupHeader.setVisibility(VISIBLE);
                nativeGroupHeader.setAlpha(1f);
                nativeGroupHeader.setTranslationY(childContainer.expandedHeaderTranslationY());
                applySuperTranslationY(nativeGroupHeader, childContainer.expandedHeaderTranslationY());
            } else {
                nativeGroupHeader.setVisibility(INVISIBLE);
                nativeGroupHeader.setAlpha(0f);
                nativeGroupHeader.setTranslationY(childContainer.collapsedHeaderTranslationY());
                applySuperTranslationY(nativeGroupHeader, childContainer.collapsedHeaderTranslationY());
            }
        }

        /**
         * PropertiesFrameLayout keeps a logical translationY for ViewState,
         * while ExpandableViewInjector also applies the visible value through
         * setSuperTranslationY. Plain setTranslationY alone does not move it.
         */
        private void applySuperTranslationY(View view, float value) {
            try {
                view.getClass().getMethod("setSuperTranslationY", float.class)
                        .invoke(view, value);
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }

        private void setGroupPreview(boolean preview) {
            if (groupPreview == preview) return;
            groupPreview = preview;
            if (!group) bindContent(currentItem);
        }

        private void showContent(View view) {
            content.select(view);
        }
    private void bindContent(DataStore.Item item) {
        currentItem = item;
        if (item == null || !showSummaryContent) {
                content.resetSelection();
                content.setVisibility(GONE);
                return;
            }
            content.setVisibility(VISIBLE);
            if (groupPreview && !group) {
                NativeRowStatePort.Preview preview = nativeState == null ? null : nativeState.preview();
                Object nativeModel = nativeState == null ? null : nativeState.singleLineModel();
                if (nativeModel != null) {
                    boolean needsInflate = !compactPreviewNative || compactPreview == null
                            || compactPreviewModel != nativeModel;
                    if (needsInflate) {
                        View nativePreview = nativeState.createNativeSingleLinePreview(nativeModel);
                        if (nativePreview != null) {
                            View surface = nativeState.wrapWithNativeBackground(nativePreview);
                            compactPreview = surface != null ? surface : nativePreview;
                            compactPreviewNative = true;
                            compactPreviewModel = nativeModel;
                        }
                    }
                }
                if (nativeModel != null && compactPreviewNative && compactPreview != null
                        && compactPreviewModel == nativeModel) {
                    nativeState.syncNativeBackground(compactPreview);
                    compactPreview.setMinimumHeight(preview == null ? 0 : preview.height);
                    compactPreview.setOnClickListener(v -> onGroupPreviewClick(item));
                    showContent(compactPreview);
                    return;
                }
                // Model unavailable or native inflation failed: retain an explicitly
                // labelled-as-diagnostic text fallback instead of presenting it as native.
                if (compactPreview == null || compactPreviewNative) {
                    compactPreview = fallbackCompactPreview();
                    compactPreviewNative = false;
                    compactPreviewModel = null;
                }
                TextView compact = (TextView) compactPreview;
                String title = item.title == null ? "" : item.title;
                String body = item.text == null ? "" : item.text;
                if (preview != null) {
                    title = preview.title;
                    body = preview.text;
                }
                compact.setMinHeight(preview == null ? 0 : preview.height);
                compact.setText(body.isEmpty() ? title : title.isEmpty() ? body : title + " · " + body);
                compactPreview.setOnClickListener(v -> onGroupPreviewClick(item));
                showContent(compactPreview);
                return;
            }

        boolean mediaSignatureSame = !moduleMedia || (fullBoundItem != null
                && Objects.equals(fullBoundItem.mediaToken, item.mediaToken)
                && Objects.equals(fullBoundItem.styleSig, item.styleSig));
        if (fullContent != null && fullBoundItem != null && fullBoundItem.sbn == item.sbn
                && Objects.equals(fullBoundItem.title, item.title)
                && Objects.equals(fullBoundItem.text, item.text)
                && fullBoundItem.progress == item.progress
                && fullBoundItem.progressMax == item.progressMax
                && fullBoundItem.progressIndeterminate == item.progressIndeterminate
                && mediaSignatureSame) {
                fullContent.setOnClickListener(v -> actions.open(item));
                fullBoundItem = item;
                showFullContent();
            return;
        }
        if (legacyFullContent) releaseLegacyMedia();
        fullBoundItem = item;
        if (isCustomViewNotification(item)) {
            View custom = buildCustomViewContent(item);
            if (custom != null) {
                Log.i(MergeShadeModule.TAG, "experimental custom RemoteViews row selected pkg="
                        + item.pkg);
                fullContent = custom;
                legacyFullContent = true;
                showFullContent();
                return;
            }
        }
        if (mediaCards != null && mediaCards.useLegacyRow(item)) {
            try {
                View legacy = moduleMedia && mediaCards.style() == ConfigStore.MEDIA_STYLE_MINIMAL
                        ? mediaCards.createMinimalMediaBody(item) : null;
                if (legacy == null) legacy = mediaCards.create(item);
                if (legacy != null) {
                        Log.i(MergeShadeModule.TAG, "experimental legacy row selected pkg="
                                + item.pkg + " bigPicture=" + (item.bigPicture != null));
                        fullContent = legacy;
                        legacyFullContent = true;
                        showFullContent();
                        return;
                    }
                } catch (RuntimeException e) {
                    Log.w(MergeShadeModule.TAG, "experimental legacy row unavailable", e);
                }
            }
            // Existing module factory invokes the device's content binder. Reuse its contracted path.
            try {
                View nativeContent = NativeCardFactory.buildContent(getContext(), item);
                if (nativeContent != null) {
                    if (mediaCards != null) mediaCards.decorateNativeContent(nativeContent, item);
                    attachExpandButtonToManage(nativeContent);
                    NativeViewWrapperLite wrapper = NativeViewWrapperLite.wrap(nativeContent, item);
                    if (nativeRow == null) {
                        nativeRow = new ListNotificationRow(getContext());
                        nativeRow.setBackgroundColor(0xff26323d);
                        nativeRow.setFocusable(true);
                    }
                    nativeRow.setListContent(nativeContent, wrapper);
                    nativeRow.setOnClickListener(v -> actions.open(item));
                    fullContent = nativeRow;
                    legacyFullContent = false;
                    showFullContent();
                    return;
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "experimental row bind failed", t);
            }
            if (fallbackRow == null) fallbackRow = new BasicRow(getContext());
            fallbackRow.bind(item, actions);
            fullContent = fallbackRow;
            legacyFullContent = false;
        showFullContent();
    }

    /** Mirrors MiuiBaseNotifUtil.isCustomViewNotification(Notification). */
    private static boolean isCustomViewNotification(DataStore.Item item) {
        return item != null && (item.contentView != null || item.bigContentView != null);
    }

    private View buildCustomViewContent(DataStore.Item item) {
        try {
            android.widget.RemoteViews rv = item.contentView != null
                    ? item.contentView : item.bigContentView;
            if (rv == null) return null;
            Context sysui = MiGlassCardPort.systemUiPackageContext(getContext());
            android.widget.FrameLayout parent = new android.widget.FrameLayout(sysui);
            View applied = rv.apply(sysui, parent);
            int margin = customViewMargin(item, sysui);
            if (margin <= 0) return applied;
            android.widget.FrameLayout spaced = new android.widget.FrameLayout(sysui);
            spaced.setPadding(margin, margin, margin, margin);
            spaced.addView(applied, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
            return spaced;
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "custom RemoteViews apply failed", t);
            return null;
        }
    }

    /** Mirrors MiuiNotificationCustomViewWrapper.getCustomViewMargin(). */
    private int customViewMargin(DataStore.Item item, Context sysui) {
        try {
            android.app.Notification n = item == null || item.sbn == null
                    ? null : item.sbn.getNotification();
            android.os.Bundle extras = n == null ? null : n.extras;
            if (extras != null && extras.getBoolean("miui.customHideBorder", false)) return 0;
            if (isHighPriorityCustomViewWhitelisted(item == null ? null : item.pkg)) return 0;
            int id = sysui.getResources().getIdentifier(
                    "notification_custom_view_margin", "dimen", "com.android.systemui");
            return id == 0 ? 0 : sysui.getResources().getDimensionPixelSize(id);
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "custom view margin unavailable", t);
            return 0;
        }
    }

    private boolean isHighPriorityCustomViewWhitelisted(String pkg) {
        if (pkg == null) return false;
        try {
            ClassLoader loader = MergeShadeModule.systemUiLoader();
            if (loader == null) return false;
            Class<?> type = Class.forName(
                    "com.android.systemui.statusbar.notification.policy.HighPriorityNotificationHelper",
                    false, loader);
            Object instance = type.getField("instance").get(null);
            if (instance == null) return false;
            Object lazy = type.getField("whitelist$delegate").get(instance);
            Object map = lazy == null ? null : lazy.getClass().getMethod("getValue").invoke(lazy);
            return map instanceof java.util.Map && ((java.util.Map<?, ?>) map).containsKey(pkg);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Free the module-owned legacy media view when its TreeRow is replaced or removed. */
    private void releaseLegacyMedia() {
        if (!legacyFullContent) return;
        if (fullContent != null && mediaCards != null) {
            try {
                mediaCards.release(fullContent);
            } catch (RuntimeException e) {
                Log.w(MergeShadeModule.TAG, "legacy media release failed", e);
            }
        }
        fullContent = null;
        fullSurface = null;
        fullSurfaceBase = null;
        legacyBackground = null;
        legacyFullContent = false;
        fullBoundItem = null;
    }

    /** 2025 messaging 折叠模板自带的展开按钮：列表行不原位展开，沿用旧列表映射进模态。 */
        private void attachExpandButtonToManage(View nativeContent) {
            View button = nativeContent.findViewById(0x102032e); // android:id/expand_button
            if (button == null) return;
            button.setOnClickListener(v -> {
                DataStore.Item item = currentItem;
                if (!group && item != null && !motion.isBusy()) {
                    actions.manage(item, TreeRow.this);
                }
            });
        }

        private void showFullContent() {
            if (fullContent == null) return;
            View display = fullContent;
            if (!group && nativeState != null && fullContent == nativeRow) {
                if (fullSurfaceBase != fullContent) {
                    fullSurface = nativeState.wrapWithNativeBackground(fullContent);
                    fullSurfaceBase = fullSurface == null ? null : fullContent;
                }
                if (fullSurface instanceof NativeRowBackgroundPort) {
                    // This host owns group expansion; the original row stays collapsed.
                    // Emulate getShowChildBackground() for a locally expanded group child.
                    boolean locallyExpandedChild = collapsedGroupAction != null && !groupPreview;
                    nativeState.syncNativeBackground(fullSurface, locallyExpandedChild);
                    nativeRow.setBackgroundColor(0);
                    display = fullSurface;
                    Boolean glass = nativeState.isGlassMaterial();
                    if (glass != null && glass) {
                        MiGlassCardPort.apply((NativeRowBackgroundPort) fullSurface);
                    } else if (MiGlassCardPort.isActive(fullSurface)) {
                        MiGlassCardPort.clear((NativeRowBackgroundPort) fullSurface);
                    }
                } else {
                    nativeRow.setBackgroundColor(0xff26323d);
                }
        } else if (!group && nativeState != null && legacyFullContent) {
                Boolean glass = nativeState.isGlassMaterial();
                if (glass != null && glass) {
                    if (fullSurfaceBase != fullContent) {
                        fullSurface = nativeState.wrapWithNativeBackground(fullContent);
                        fullSurfaceBase = fullSurface == null ? null : fullContent;
                    }
                    if (fullSurface instanceof NativeRowBackgroundPort) {
                        if (legacyBackground == null) legacyBackground = fullContent.getBackground();
                        fullContent.setBackground(null);
                        // Legacy reply rows can also be children of a locally
                        // expanded group; their cloned background is collapsed
                        // in the original center just like the native template.
                        boolean locallyExpandedChild = collapsedGroupAction != null && !groupPreview;
                        nativeState.syncNativeBackground(fullSurface, locallyExpandedChild);
                        MiGlassCardPort.apply((NativeRowBackgroundPort) fullSurface);
                        display = fullSurface;
                    }
                } else if (legacyBackground != null) {
                    fullContent.setBackground(legacyBackground);
                legacyBackground = null;
            }
        } else if (!group && nativeState == null && legacyFullContent) {
            if (fullSurfaceBase != fullContent) {
                fullSurface = NativeRowStatePort.wrapWithFreshBackground(getContext(), fullContent);
                fullSurfaceBase = fullSurface == null ? null : fullContent;
            }
            if (fullSurface instanceof NativeRowBackgroundPort) {
                if (legacyBackground == null) legacyBackground = fullContent.getBackground();
                fullContent.setBackground(null);
                MiGlassCardPort.apply((NativeRowBackgroundPort) fullSurface);
                display = fullSurface;
            }
        } else if (!group && nativeState == null && fullContent == nativeRow) {
            if (fullSurfaceBase != fullContent) {
                fullSurface = NativeRowStatePort.wrapWithFreshBackground(getContext(), fullContent);
                fullSurfaceBase = fullSurface == null ? null : fullContent;
            }
            if (fullSurface instanceof NativeRowBackgroundPort) {
                nativeRow.setBackgroundColor(0);
                MiGlassCardPort.apply((NativeRowBackgroundPort) fullSurface);
                display = fullSurface;
            }
        }
            display.setOnClickListener(v -> actions.open(currentItem));
            showContent(display);
        }

        private TextView fallbackCompactPreview() {
            TextView compact = new TextView(getContext());
            compact.setPadding(dp(12), dp(8), dp(12), dp(8));
            compact.setTextSize(13);
            compact.setTextColor(0xffe6edf4);
            compact.setBackgroundColor(0xff26323d);
            compact.setSingleLine(true);
            compact.setEllipsize(android.text.TextUtils.TruncateAt.END);
            return compact;
        }
    }

    // A simple diagnostic row, not a port of the proprietary template.
    private final class BasicRow extends LinearLayout {
        final TextView app;
        final TextView title;
        final TextView body;

        BasicRow(Context context) {
            super(context);
            setOrientation(VERTICAL);
            setPadding(dp(12), dp(10), dp(12), dp(10));
            setBackgroundColor(0xff26323d);
            app = text(11, 0xff9fc5e2);
            title = text(15, 0xfff0f4f7);
            title.setTypeface(null, Typeface.BOLD);
            body = text(13, 0xffcbd4dc);
            body.setMaxLines(3);
            addView(app);
            addView(title);
            addView(body);
        }

        private TextView text(int size, int color) {
            TextView view = new TextView(getContext());
            view.setTextSize(size);
            view.setTextColor(color);
            return view;
        }

        void bind(DataStore.Item item, Actions actions) {
            app.setText(item.appLabel == null ? item.pkg : item.appLabel);
            title.setText(item.title);
            body.setText(item.text);
            setOnClickListener(v -> actions.open(item));
        }
    }
}

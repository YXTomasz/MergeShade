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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Standalone experimental host. Never takes ownership of real shade row Views. */
final class NotificationStackHostPort extends ViewGroup {
    interface Actions {
        void open(DataStore.Item item);
        void dismiss(DataStore.Item item);
        void dismissGroup(List<String> notificationKeys);
        void manage(DataStore.Item item, View row);
        void reply(DataStore.Item item, View row);
    }
interface MediaCards {
    View createMinimalMediaBody(DataStore.Item item);
    View createMiuiMediaBody(DataStore.Item item);
    void release(View card);
        int style();
        /** Static post-processing v1.1.5 applied to a native template before wrapping. */
        void decorateNativeContent(View content, DataStore.Item item);
    }

    private final Actions actions;
    private final MediaCards mediaCards;
    private final StackAmbientStatePort ambient = new StackAmbientStatePort();
    private final StackScrollAlgorithmPort algorithm = new StackScrollAlgorithmPort();
    private final GroupExpansionManagerPort groupExpansion = new GroupExpansionManagerPort();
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
    private boolean clearAllAnimating;
    /** First appearance may happen before the listener has produced any row. */
    private boolean rowAppearPending;
    /** Nearest row receiving an otherwise-unowned touch that started in a visible card gap. */
    private TreeRow gapTouchTarget;
    private NotificationStackTouchRouter touchRouter;

    void setTouchRouter(NotificationStackTouchRouter router) {
        touchRouter = router;
    }

    /**
     * A lockscreen hide happens without the normal panel-close animation. Drop any in-flight
     * stack/group/reflow motion here so a stale height/clip state cannot replay a per-card
     * bottom-bound reveal when the panel opens again after unlock.
     */
    void cancelMotionForReset() {
        motion.cancelImmediate();
    }

    /** NotificationSwipeHelper.mIsSwiping surrogate for TouchHandler z3's gate. */
    boolean hasRowSwipeInProgress() {
        for (StackNodePort node : nodes) {
            if (!(node.view instanceof TreeRow)) continue;
            TreeRow row = (TreeRow) node.view;
            if (row.hasSwipeInProgressRecursive()) return true;
        }
        return false;
    }

    /** Fallback when a dismissed key never reaches the system notification-removal callback. */
    void recoverPendingSwipeDismiss(String key) {
        if (key == null || !key.equals(pendingSwipeDismissKey)) return;
        View view = pendingSwipeDismissView;
        if (view instanceof TreeRow) ((TreeRow) view).abortPendingSwipeDismiss();
        pendingSwipeDismissKey = null;
        pendingSwipeDismissView = null;
        pendingSwipeDismissAt = 0L;
    }

    /** Modal copies rebuild from the Item, but need the native source state for the real glass background. */
    static NativeRowStatePort nativeStateForSourceRow(View row) {
        return row instanceof TreeRow ? ((TreeRow) row).nativeState : null;
    }

    static void setModalSourceHidden(View row, boolean hidden) {
        if (row instanceof TreeRow) ((TreeRow) row).modalSourceHidden = hidden;
    }

    static boolean isModalSourceHidden(View row) {
        return row instanceof TreeRow && ((TreeRow) row).modalSourceHidden;
    }

    NotificationStackHostPort(Context context, Actions actions, MediaCards mediaCards) {
        super(context);
        this.actions = actions;
        this.mediaCards = mediaCards;
        motion = new StackMotionPort(this::requestLayout);
        motion.setOnSettled(this::onMotionSettled);
        groupExpansion.addOnGroupExpansionChangeListener(
                this::onGroupExpansionChangedFromManager);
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

    /** Native controller's OnGroupExpansionChangeListener consumer. */
    private void onGroupExpansionChangedFromManager(boolean expanded, String key) {
        boolean changed = false;
        for (StackNodePort node : nodes) {
            if (!(node.view instanceof TreeRow)) continue;
            TreeRow row = (TreeRow) node.view;
            changed |= row.applyGroupExpansionFromStore(key, expanded);
        }
        if (changed) requestLayout();
    }

    /**
     * The host has real visual gaps between card views (the native row hit rectangles can overlap
     * their divider area). A touch that starts in such a gap has no child target. Give the nearest
     * top-level row the chance to start its horizontal swipe (positioned by the actual distance
     * to the upper/lower row), while vertical movement still goes through the normal ScrollView /
     * NSSL gate. A gap tap has no target and intentionally performs no click.
     */
    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            gapTouchTarget = null;
            TreeRow nearest = findNearestGapRow(ev.getX(), ev.getY());
            if (nearest != null && nearest.beginGapSwipeTouch(ev)) {
                gapTouchTarget = nearest;
                TouchTrace.ev("GAP_TOUCH_TARGET", "raw=" + TouchTrace.fmt(ev.getRawX())
                        + "," + TouchTrace.fmt(ev.getRawY())
                        + " row=" + nearest.currentItem.key);
                return true;
            }
        }
        if (gapTouchTarget != null) {
            TreeRow target = gapTouchTarget;
            if (action == MotionEvent.ACTION_MOVE) {
                if (target.swipeDragging) {
                    target.onTouchEvent(ev);
                } else if (target.handleGapSwipeMove(ev)) {
                    target.onTouchEvent(ev);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (target.swipeDragging) target.onTouchEvent(ev);
                else target.cancelGapSwipeTouch(ev);
                gapTouchTarget = null;
                return true;
            }
            // Pointer-only events are held with the proxied target; state changes are not needed
            // for the normal one-finger gap gesture.
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    private TreeRow findNearestGapRow(float localX, float localY) {
        if (localX < 0f || localX > getWidth()) return null;
        TreeRow above = null;
        TreeRow below = null;
        float aboveBottom = Float.NEGATIVE_INFINITY;
        float belowTop = Float.POSITIVE_INFINITY;
        for (StackNodePort node : nodes) {
            if (!(node.view instanceof TreeRow)) continue;
            TreeRow row = (TreeRow) node.view;
            if (row.getVisibility() != VISIBLE || row.currentItem == null) continue;
            float top = row.getY();
            float bottom = top + row.getHeight();
            ExpandableViewStatePort state = motion.displayedState(row);
            if (state != null) {
                top += Math.max(0, state.clipTopAmount);
                bottom -= Math.max(0, state.clipBottomAmount);
            }
            if (localY >= top && localY <= bottom) return null;
            if (bottom <= localY && bottom > aboveBottom) {
                above = row;
                aboveBottom = bottom;
            }
            if (top >= localY && top < belowTop) {
                below = row;
                belowTop = top;
            }
        }
        if (above == null || below == null) return null;
        return (localY - aboveBottom) <= (belowTop - localY) ? above : below;
    }

    /** Media styles rendered as a body inside the common TreeRow card. */
    private boolean mediaUsesTreeRow() {
        if (mediaCards == null) return false;
        int style = mediaCards.style();
        return style == ConfigStore.MEDIA_STYLE_MINIMAL
                || style == ConfigStore.MEDIA_STYLE_MIUI
                || style == ConfigStore.MEDIA_STYLE_TEMPLATE;
    }

    /**
     * Native clear-all: set clearAllInProgress, then dismiss rows from the
     * bottom up with 180ms horizontal swipes. Delays are the native
     * performDismissAllAnimations staircase: 0, 55, 105, 150, ... ms.
     * Actual notification cancellation is delayed until the final animation
     * ends, otherwise submitTree() would immediately rebuild an empty list.
     */
    boolean startClearAllAnimation(final Runnable onFinished) {
        if (clearAllAnimating) return true;
        List<StackNodePort> targets = new ArrayList<>();
        for (StackNodePort node : nodes) {
            if (node.view instanceof TreeRow && node.clearable) targets.add(node);
        }
        if (targets.isEmpty()) return false;
        clearAllAnimating = true;
        if (motion.isBusy()) motion.cancelImmediate();
        final int width = Math.max(1, getWidth());
        final int count = targets.size();
        long delay = 0L;
        int step = 60;
        for (int i = count - 1; i >= 0; i--) {
            final int index = i;
            final View view = targets.get(i).view;
            view.animate().cancel();
            view.animate()
                    .translationX(-width)
                    .alpha(0f)
                    .setStartDelay(delay)
                    .setDuration(180L)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f))
                    .withEndAction(() -> {
                        if (index != 0) return;
                        clearAllAnimating = false;
                        if (onFinished != null) onFinished.run();
                    });
            step = Math.max(10, step - 5);
            delay += step;
        }
        Log.i(MergeShadeModule.TAG, "LS clearAll animation start rows=" + count);
        return true;
    }

    void submitTree(List<StackEntryModel> entries, boolean animateRows) {
        if (clearAllAnimating) return;
        // The panel may be hidden or still expanding when a notification update
        // arrives. Native has no visible row animation in that state; render the
        // final tree instead of replaying ADD/reflow animation when the panel opens.
        boolean animate = animateRows && isShown();
        int previousContentHeight = lastContentHeight;
        List<StackEntryModel> roots = StackEntryModel.renderedRoots(entries);
        if (!nodes.isEmpty() && sameRenderedStructure(roots)) {
            // Native content updates rebind the existing row instead of replacing
            // the NSSL tree. Keep the live group animation (and its snapshots)
            // intact; only a real structural change may cancel it.
            boolean canReflow = !motion.isBusy() || motion.isReflow();
            updateContentOnly(roots);
            if (canReflow && animate) {
                List<AnimationEventPort> events = new ArrayList<>();
                events.add(AnimationEventPort.viewResize(null));
                motion.beginReflow(previousContentHeight, events, 0L);
                Log.i(MergeShadeModule.TAG, "LS reflow events gen=" + motion.generation()
                        + " removed=0 type=" + events.get(0).animationType
                        + " filter=" + filterFlags(events));
            } else if (!animate && motion.isBusy()) {
                motion.cancelImmediate();
            }
            requestLayout();
            return;
        }
        // A tree replacement normally ends an active group transition. A
        // regular removal/height change instead starts a local gap-refill
        // transition from the last displayed geometry.
        View activeGroupOwner = motion.isGroupTransition()
                ? motion.groupTransitionOwnerView() : null;
        Map<String, StackNodePort> next = new LinkedHashMap<>();
        List<StackNodePort> addedNodes = new ArrayList<>();
        boolean reused = false;
        NativeRowStatePort cardTemplate = findMediaCardTemplate(entries);
        for (StackEntryModel entry : entries) {
            if (entry == null || entry.key == null || next.containsKey(entry.key)) continue;
            // Unsupported/onboarding special nodes are not rendered by this host.
            if (entry.special != null) continue;
            StackNodePort node = byKey.get(entry.key);
            if (node != null && !(node.view instanceof TreeRow)) {
                motion.forgetView(node.view);
                removeView(node.view);
                byKey.remove(entry.key);
                node = null;
            }
            if (node != null) reused = true;
            if (node == null) {
                node = new StackNodePort(entry.key, new TreeRow(getContext()));
                addedNodes.add(node);
            }
            boolean reconcile = node.view instanceof TreeRow
                    && Objects.equals(node.kind, entry.kind);
            node.kind = entry.kind;
            node.clearable = entry.hasClearable();
            TreeRow row = (TreeRow) node.view;
            row.borrowedNativeState = entry.isModuleMedia() && entry.nativeState == null
                    ? cardTemplate : null;
            // A reused row may previously have been a group-preview child.
            // Top-level rows must never keep that compact preview state.
            row.groupPreview = false;
            row.collectedChild = false;
            row.collapsedGroupAction = null;
            if (reconcile) row.reconcile(entry);
            else row.bind(entry);
            next.put(entry.key, node);
        }
        if (!animate && motion.isBusy()) motion.cancelImmediate();
        boolean ownerKept = activeGroupOwner != null && containsView(next, activeGroupOwner);
        if (activeGroupOwner != null && !ownerKept) motion.cancelImmediate();
        boolean preserveGroupMotion = ownerKept && motion.isGroupTransition();
        boolean canReflow = !nodes.isEmpty()
                && (!motion.isBusy() || motion.isReflow());
        if (!canReflow && !preserveGroupMotion) motion.cancelImmediate();
        List<View> exitViews = new ArrayList<>();
        List<ExpandableViewStatePort> exitStarts = new ArrayList<>();
        List<AnimationEventPort> exitEvents = new ArrayList<>();
        if (canReflow && reused && !next.isEmpty() && animate) {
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
            for (StackNodePort added : addedNodes) {
                if (added.view instanceof TreeRow) {
                    events.add(AnimationEventPort.add(added.view));
                }
            }
            for (StackNodePort node : next.values()) {
                if (!(node.view instanceof TreeRow)) continue;
                TreeRow groupRow = (TreeRow) node.view;
                for (View removedChild : groupRow.removedGroupChildren) {
                    events.add(AnimationEventPort.remove(removedChild));
                }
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
                    if (old.view instanceof TreeRow) ((TreeRow) old.view).releaseLegacyMedia();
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
        Set<String> validGroupKeys = new HashSet<>();
        collectGroupKeys(roots, validGroupKeys);
        groupExpansion.retainOnly(validGroupKeys);
        for (int i = 0; i < exitViews.size(); i++) {
            View view = exitViews.get(i);
            exitingViews.add(view);
            addView(view);
            startRemovedRowExit(view, exitStarts.get(i), exitEvents.get(i));
        }
        for (StackNodePort node : nodes) {
            if (!(node.view instanceof TreeRow)) continue;
            TreeRow groupRow = (TreeRow) node.view;
            for (int i = 0; i < groupRow.removedGroupChildren.size(); i++) {
                View removedChild = groupRow.removedGroupChildren.get(i);
                ExpandableViewStatePort start = motion.reflowStartState(removedChild);
                if (start == null) continue;
                // The exit view is reparented to the host, so translate the
                // child-container-relative start Y into host coordinates.
                start.yTranslation = groupRow.removedGroupChildTops.get(i);
                if (removedChild.getParent() instanceof ViewGroup) {
                    ((ViewGroup) removedChild.getParent()).removeView(removedChild);
                }
                exitingViews.add(removedChild);
                addView(removedChild);
                startRemovedRowExit(removedChild, start, AnimationEventPort.remove(removedChild));
            }
        }
        empty.setVisibility(nodes.isEmpty() && exitingViews.isEmpty() ? VISIBLE : GONE);
        if (!isShown()) {
            // Rows created/rebound while the panel is hidden must start from
            // the native row hidden alpha so the next appearance animates them.
            resetAllRowAppearancesHidden();
        } else if (rowAppearPending && !nodes.isEmpty()) {
            // The first appearance crossed the native threshold while the
            // listener/list was still empty. Once the first rows exist and have
            // been laid out, play their appearance from the hidden state.
            rowAppearPending = false;
            post(() -> {
                resetAllRowAppearancesHidden();
                animateRowsAppear();
            });
        }
        requestLayout();
    }

    private boolean sameRenderedStructure(List<StackEntryModel> roots) {
        if (roots == null || roots.size() != nodes.size()) return false;
        for (int i = 0; i < roots.size(); i++) {
            StackEntryModel entry = roots.get(i);
            StackNodePort node = nodes.get(i);
            if (entry == null || node == null || !Objects.equals(entry.key, node.key)
                    || !(node.view instanceof TreeRow)) return false;
            TreeRow row = (TreeRow) node.view;
            if (!Objects.equals(row.structureSignature, entry.structureSignature())) return false;
        }
        return true;
    }

    private void updateContentOnly(List<StackEntryModel> roots) {
        for (StackEntryModel entry : roots) {
            StackNodePort node = byKey.get(entry.key);
            if (node != null && node.view instanceof TreeRow) {
                node.clearable = entry.hasClearable();
                ((TreeRow) node.view).updateContent(entry);
            }
        }
    }

    /**
     * Media notifications come from the standalone media module and have no
     * NotificationEntry / NativeRowStatePort. Borrow a regular GLASS row's
     * background state only as a geometry/background prototype for the new
     * TreeRow card; the content itself never reads this prototype.
     */
    private NativeRowStatePort findMediaCardTemplate(List<StackEntryModel> entries) {
        if (!mediaUsesTreeRow()) return null;
        NativeRowStatePort fallback = null;
        for (StackEntryModel entry : entries) {
            if (entry == null || entry.special != null || entry.isModuleMedia()
                    || entry.nativeState == null) continue;
            // Keep the media-card template selection tied to actual native GLASS rows:
            // in "通透的玻璃" mode media must stay on the fresh background path that
            // produced the reference media-card look.
            if (!Boolean.TRUE.equals(entry.nativeState.isGlassMaterial())) continue;
            if ("notification".equals(entry.kind)) return entry.nativeState;
            if (fallback == null) fallback = entry.nativeState;
        }
        return fallback;
    }

    private static boolean containsView(Map<String, StackNodePort> tree, View view) {
        for (StackNodePort node : tree.values()) {
            if (node != null && node.view == view) return true;
        }
        return false;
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

    /** Group keys that still exist in the rendered tree after a structural commit. */
    private static void collectGroupKeys(List<StackEntryModel> roots, Set<String> out) {
        for (StackEntryModel entry : roots) {
            if (entry == null) continue;
            if (entry.special == null && !entry.isModuleMedia()
                    && !"notification".equals(entry.kind) && entry.key != null) {
                out.add(entry.key);
            }
            collectGroupKeys(entry.children, out);
        }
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
        int collapsed = groupExpansion.size();
        if (collapsed == 0) return 0;
        // Native collapseGroups() clears the expansion collection without
        // playing a synthetic user click for every group. Settle any running
        // transition first, then project the cleared model into every row.
        if (motion.isBusy()) motion.cancelImmediate();
        groupExpansion.clearAll();
        for (StackNodePort node : nodes) {
            if (!(node.view instanceof TreeRow)) continue;
            ((TreeRow) node.view).settleTransitionViews();
        }
        requestLayout();
        // The reopen reset runs at the start of the panel-out animation. Projecting
        // the collapsed group state updates its glass background before the row
        // has been measured at the collapsed height (the previous size is still
        // the expanded height). The normal next layout pass would shrink it a
        // frame later, leaving the outgoing panel showing one large glass card
        // with the group children already hidden. Measure/layout synchronously
        // here so the background height and group height are already settled in
        // the same main-thread message that starts the panel-out animation.
        settleLayoutImmediately();
        return collapsed;
    }

    /** V1: animate top-level rows with the native panel-visible alpha branch. */
    void animateRowsAppear() {
        int index = 0;
        for (StackNodePort node : nodes) {
            if (!(node.view instanceof TreeRow)) continue;
            ((TreeRow) node.view).animateRowAppearance(true, index++, null);
        }
        rowAppearPending = (index == 0);
    }

    /**
     * V1 hide branch. The callback runs after every top-level row finished its
     * alpha spring; the caller hides the list layer only then.
     */
    void animateRowsDisappear(Runnable onAllFinished) {
        rowAppearPending = false;
        List<TreeRow> rows = new ArrayList<>();
        for (StackNodePort node : nodes) {
            if (node.view instanceof TreeRow) rows.add((TreeRow) node.view);
        }
        if (rows.isEmpty()) {
            if (onAllFinished != null) onAllFinished.run();
            return;
        }
        int[] remaining = {rows.size()};
        for (int i = 0; i < rows.size(); i++) {
            rows.get(i).animateRowAppearance(false, i, () -> {
                if (--remaining[0] == 0 && onAllFinished != null) onAllFinished.run();
            });
        }
    }

    /** Project the next appearance from alpha=0 without running an exit spring. */
    void resetAllRowAppearancesHidden() {
        for (StackNodePort node : nodes) {
            if (node.view instanceof TreeRow) {
                ((TreeRow) node.view).resetRowAppearanceHidden();
            }
        }
    }

    /** Fully collapsed: drop the pre-pull/opening common offset for the next open. */
    void resetAllRowSmallOffsets() {
        for (StackNodePort node : nodes) {
            if (node.view instanceof TreeRow) {
                ((TreeRow) node.view).resetRowSmallHidden();
            }
        }
    }

    /**
     * Only the common smallTransY is fed back here. The index-dependent
     * bigTransY term is deliberately absent: it was the part that changed row
     * spacing during overscroll. A common offset cannot change spacing.
     */
    void setRowExpandInputs(float expandHeight) {
        float friction = PanelRowMotionPort.friction(expandHeight,
                getResources().getDisplayMetrics().heightPixels);
        float smallTarget = PanelRowMotionPort.smallTransY(expandHeight, friction);
        for (StackNodePort node : nodes) {
            if (node.view instanceof TreeRow) {
                ((TreeRow) node.view).setRowSmallTarget(smallTarget);
            }
        }
    }

    /** Apply the current measured targets immediately for the reopen reset. */
    private void settleLayoutImmediately() {
        int width = getWidth();
        if (width <= 0) return;
        int widthSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        int heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        measure(widthSpec, heightSpec);
        layout(getLeft(), getTop(), getLeft() + getMeasuredWidth(),
                getTop() + getMeasuredHeight());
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
        if (clearAllAnimating || scrollClampInProgress) return;
        if (readViewport() && !nodes.isEmpty()) {
            layoutAndApply(getWidth(), false);
        }
    }

    /**
     * Snapshot the rows actually displayed by this host for the NSSL touch port.
     * Coordinates are in the current NSSL/scroll viewport space: callers pass
     * that viewport's screen origin, and all rows use the same origin. The
     * displayed motion state (not a target being animated toward) supplies clips.
     */
    void appendTouchChildren(List<NotificationStackTouchPort.ChildGeometry> out,
                             int viewportScreenX, int viewportScreenY) {
        out.clear();
        int[] location = new int[2];
        for (StackNodePort node : nodes) {
            View row = node.view;
            if (row == null || row.getVisibility() == View.GONE) continue;
            row.getLocationOnScreen(location);
            NotificationStackTouchPort.ChildGeometry child =
                    new NotificationStackTouchPort.ChildGeometry();
            child.x = location[0] - viewportScreenX;
            child.y = location[1] - viewportScreenY;
            child.actualHeight = row.getHeight();
            child.visible = row.getVisibility() != View.GONE;
            child.interactive = row.getVisibility() == View.VISIBLE;
            ExpandableViewStatePort displayed = motion.displayedState(row);
            if (displayed == null) displayed = node.state;
            child.clipBottomAmount = displayed.clipBottomAmount;
            child.clipTopAmount = displayed.clipTopAmount;
            // No shelf / overlap representation exists in this host; native
            // ExpandableView returns 0 for these when there is no overlap.
            child.topOverlap = 0f;
            child.bottomOverlap = 0f;
            out.add(child);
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
                TreeRow row = (TreeRow) node.view;
                row.setGroupExpansionChanging(false);
                row.settleTransitionViews();
            }
        }
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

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
        final List<View> removedGroupChildren = new ArrayList<>();
        final List<Integer> removedGroupChildTops = new ArrayList<>();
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
        /** GroupExpansionManagerImpl key for this bundle/summary row (null for non-groups). */
        String groupKey;
        Set<String> groupNotificationKeys = new HashSet<>();
        /** ExpandableNotificationRow.mGroupExpansionChanging / pending state. */
        boolean groupExpansionChanging;
        boolean groupExpansionChangingPending;
        boolean bound;
        String structureSignature;
        String contentSignature;
        String presentationSignature;
        boolean pendingPresentation;
        boolean group;
        boolean collectedGroup;
        boolean collectedChild;
        boolean moduleMedia;
        boolean groupPreview;
        View collectedPreview;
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
        private boolean swipeLongPressed;
        /** Source row is held invisible by the modal; stack refreshes must not reveal it. */
        boolean modalSourceHidden;
        private android.animation.ValueAnimator groupPressAnimator;
        private float groupPressScale = 1f;
        /** V1 per-row panel visible animation: native expandAlpha only. */
        private android.animation.ValueAnimator rowExpandAlphaAnimator;
        private android.animation.ValueAnimator rowExpandTranslateAnimator;
        private android.animation.ValueAnimator rowSmallAnimator;
        private float rowExpandAlpha = 1f;
        private float rowExpandScale = 1f;
        private float rowExpandTransX = 1f;
        private float rowExpandTransY = 1f;
        /** Common native changeExpand.smallTransY (no index term). */
        private float rowSmallTransY;
        private float rowSmallTargetY;
        private int rowAppearanceToken;
        private float lastStackAlpha = 1f;
        private float lastStackX;
        private float lastStackTranslationY;
        private boolean groupPressArmed;
        private final int swipeLongPressTimeout;
        private final Runnable swipeLongPressTask = () -> {
            if (!swipeTracking || swipeDragging || swipeLongPressed
                    || rowTouchBlockedByMotion()) return;
            // Groups switch on press completion / release through the press
            // state machine, never on ViewConfiguration's long-press timeout.
            if (group) return;
            swipeLongPressed = true;
            swipeTracking = false;
            DataStore.Item item = currentItem;
            // 不先 resetPressScale() 启动回到 1.0 的回弹：模态接管当前按压比例作为起点。
            // 先启动回弹会有一帧正常大小的列表卡闪现，叠在仍在缩小的卡片上。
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
            childContainer.setDividerFactory(() ->
                    nativeState == null ? null : nativeState.createNativeGroupDivider());
            addView(childContainer, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            groupSurface = childContainer;
            swipeSlop = ViewConfiguration.get(context).getScaledPagingTouchSlop();
            swipeEscapeVelocity = 500f
                    * context.getResources().getDisplayMetrics().density;
            swipeLongPressTimeout = Math.round(
                    ViewConfiguration.getLongPressTimeout() * 1.5f);
        }

        /**
         * Group expansion is a local transition that must not lock out a new gesture on
         * the freshly revealed child/row. Other stack animations (reflow/dismiss/height
         * changes) keep their original busy guard.
         */
        private boolean rowTouchBlockedByMotion() {
            // Native has no mGroupExpansionChanging/isGroupTransition touch gate: row
            // presses and long presses are accepted throughout the expansion animation.
            // Only the unrelated reflow/dismiss/height busy animations keep their guard.
            return motion.isBusy() && !motion.isGroupTransition();
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (clearAllAnimating) return true;
            if (swipeLongPressed) {
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    swipeLongPressed = false;
                    resetPressScale();
                }
                return true;
            }
            if (touchRouter != null && touchRouter.isOnlyScrollingInThisMotion()) {
                // Native TouchHandler z2 (ExpandHelper) and z4 (SwipeHelper after the
                // scroll gate) both require !getOnlyScrollingInThisMotion(). The NSSL
                // scroll gate is still allowed to claim vertically on this gesture.
                return false;
            }
            // Collapsed-preview children are visual rows inside the group
            // preview, not independent touch targets: the parent group owns
            // press/long-press before it expands. Their compactPreview click
            // still routes back to collapsedGroupAction on short release.
            if (!group && groupPreview) return false;
            boolean topLevelRow = getParent() == NotificationStackHostPort.this;
            boolean groupChildRow = getParent() instanceof NotificationChildrenContainerPort;
            if (rowTouchBlockedByMotion() || (!topLevelRow && !groupChildRow)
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
                        if (Math.abs(dy) >= Math.abs(dx)
                                || (touchRouter != null && !touchRouter.canTreeRowBeginSwipe())) {
                            swipeTracking = false;
                            swipeLastVx = 0f;
                            if (group) {
                                cancelGroupPressScale();
                            } else {
                                animate().cancel();
                                setScaleX(1f);
                                setScaleY(1f);
                            }
                            return false;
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
         * Gap-proxied DOWN: arm only the horizontal swipe state. A gap point is not part of
         * either card, so it must not trigger the row's press scale, long-press timer or click.
         */
        boolean beginGapSwipeTouch(MotionEvent ev) {
            if (clearAllAnimating || swipeLongPressed || swipeSettling) return false;
            if (getParent() != NotificationStackHostPort.this || currentItem == null
                    || rowTouchBlockedByMotion()) return false;
            swipeDownX = ev.getRawX();
            swipeDownY = ev.getRawY();
            swipeLastX = ev.getRawX();
            swipeLastTime = ev.getEventTime();
            swipeLastVx = 0f;
            swipePeakVx = 0f;
            swipeTracking = true;
            swipeDragging = false;
            swipeLongPressed = false;
            groupPressArmed = false;
            removeCallbacks(swipeLongPressTask);
            return true;
        }

        /** Gap-proxied MOVE before the row owns the gesture. Returns true once swipe-dragging starts. */
        boolean handleGapSwipeMove(MotionEvent ev) {
            if (!swipeTracking) return false;
            trackSwipeSample(ev);
            float dx = ev.getRawX() - swipeDownX;
            float dy = ev.getRawY() - swipeDownY;
            if (Math.abs(dx) > swipeSlop || Math.abs(dy) > swipeSlop) {
                removeCallbacks(swipeLongPressTask);
                if (Math.abs(dy) >= Math.abs(dx)
                        || (touchRouter != null && !touchRouter.canTreeRowBeginSwipe())) {
                    swipeTracking = false;
                    swipeLastVx = 0f;
                    if (group) cancelGroupPressScale();
                    else {
                        animate().cancel();
                        setScaleX(1f);
                        setScaleY(1f);
                    }
                    return false;
                }
                swipeTracking = false;
                swipeDragging = true;
                if (group) cancelGroupPressScale();
                else {
                    animate().cancel();
                    setScaleX(1f);
                    setScaleY(1f);
                }
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            return false;
        }

        /** Gap-proxied UP/CANCEL before any swipe started: discard without a row click. */
        void cancelGapSwipeTouch(MotionEvent ev) {
            removeCallbacks(swipeLongPressTask);
            swipeTracking = false;
            swipeDragging = false;
            swipeLastVx = 0f;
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
        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (clearAllAnimating) return true;
            if (swipeLongPressed) {
                if (ev.getActionMasked() == MotionEvent.ACTION_UP
                        || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    swipeLongPressed = false;
                    resetPressScale();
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
                        if (Math.abs(dy) >= Math.abs(dx)
                                || (touchRouter != null && !touchRouter.canTreeRowBeginSwipe())) {
                            swipeTracking = false;
                            swipeLastVx = 0f;
                            cancelGroupPressScale();
                            return false;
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
                    TouchTrace.frame("ROW_SWIPE_MOVE", "dx=" + TouchTrace.fmt(moveDx)
                            + " rawX=" + TouchTrace.fmt(ev.getRawX())
                            + " trans=" + TouchTrace.fmt(getTranslationX())
                            + " alpha=" + TouchTrace.fmt(getAlpha())
                            + " dragging=" + swipeDragging
                            + " settling=" + swipeSettling);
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
                    boolean far = NotificationSwipeHelperPort.swipedFarEnough(dx, getWidth());
                    boolean fast = NotificationSwipeHelperPort.swipedFastEnough(
                            vx, dx, swipeEscapeVelocity);
                    boolean dismiss = currentItem != null
                            && NotificationSwipeHelperPort.shouldDismiss(
                                    currentItem.clearable, dx, getWidth(), vx,
                                    swipeEscapeVelocity);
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
            return NotificationSwipeHelperPort.translation(dx, getWidth(),
                    currentItem == null || currentItem.clearable);
        }

        boolean hasSwipeInProgressRecursive() {
            if (swipeDragging) return true;
            for (TreeRow child : children.values()) {
                if (child != null && child.hasSwipeInProgressRecursive()) return true;
            }
            return false;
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
                            // Keep the dismissed transform owned until the refreshed tree
                            // actually removes/replaces this row. Clearing it here lets a
                            // relayout/reset pass in the 220ms DataStore debounce snap the
                            // invisible row back to x=0/alpha=1 for one frame.
                            DataStore.Item item = currentItem;
                            if (item != null) {
                                pendingSwipeDismissKey = item.key;
                                pendingSwipeDismissView = TreeRow.this;
                                pendingSwipeDismissAt = SystemClock.uptimeMillis();
                                if (group) {
                                    actions.dismissGroup(new ArrayList<>(groupNotificationKeys));
                                } else {
                                    actions.dismiss(item);
                                }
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

        void abortPendingSwipeDismiss() {
            swipeSettling = false;
            swipeDragging = false;
            swipeTracking = false;
            setTranslationX(0f);
            setAlpha(1f);
        }

        void bind(StackEntryModel entry) {
            moduleMedia = entry.isModuleMedia();
            group = !"notification".equals(entry.kind) && !moduleMedia;
            String previousGroupKey = groupKey;
            if (group) {
                groupKey = entry.key;
                // Expansion is model-owned. A reused or newly created row only
                // projects the current set membership; it never writes its old
                // View boolean back into the authoritative set.
                expanded = groupExpansion.isGroupExpanded(groupKey);
            } else {
                if (previousGroupKey != null) {
                    groupExpansion.setGroupExpanded(previousGroupKey, false);
                }
                groupKey = null;
                expanded = false;
            }
            collectedGroup = entry.isCollectedGroup();
            groupNotificationKeys = entry.notificationKeys();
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
                row.collectedChild = collectedGroup;
                row.bind(child);
                next.put(child.key, row);
            }
            List<View> views = new ArrayList<>(next.values());
            removedGroupChildren.clear();
            removedGroupChildTops.clear();
            int[] hostLocation = new int[2];
            int[] removedLocation = new int[2];
            NotificationStackHostPort.this.getLocationInWindow(hostLocation);
            for (TreeRow oldChild : children.values()) {
                if (next.containsValue(oldChild)) continue;
                oldChild.getLocationInWindow(removedLocation);
                removedGroupChildren.add(oldChild);
                removedGroupChildTops.add(removedLocation[1] - hostLocation[1]);
            }
            childContainer.setAttachedChildren(views);
            if (group) {
                View appIcon = nativeState == null ? null : nativeState.createNativeGroupAppIcon();
                if (appIcon != null) childContainer.setGroupAppIcon(appIcon);
            }
            children.clear();
            children.putAll(next);
            updateGroupVisibility();
            bound = true;
            structureSignature = entry.structureSignature();
            captureContentAndPresentation(entry);
            if (nativeState != null) {
                nativeState.logBackgroundState();
            }
        }

        /**
         * Structural reconciliation for an already existing row. Unchanged
         * content takes the content-only path; a group reuses its container and
         * existing children, then only binds added or kind-changed children.
         */
        void reconcile(StackEntryModel entry) {
            if (Objects.equals(structureSignature, entry.structureSignature())) {
                updateContent(entry);
                return;
            }
            moduleMedia = entry.isModuleMedia();
            group = !"notification".equals(entry.kind) && !moduleMedia;
            String previousGroupKey = groupKey;
            if (group) {
                groupKey = entry.key;
                expanded = groupExpansion.isGroupExpanded(groupKey);
            } else {
                if (previousGroupKey != null) {
                    groupExpansion.setGroupExpanded(previousGroupKey, false);
                }
                groupKey = null;
                expanded = false;
            }
            collectedGroup = entry.isCollectedGroup();
            groupNotificationKeys = entry.notificationKeys();
            nativeState = entry.nativeState != null ? entry.nativeState : borrowedNativeState;
            if (group && nativeState != null && nativeGroupHeader == null) {
                bindNativeGroupHeader();
            }
            childCount = entry.notificationCount();
            groupLabel = entry.item == null ? null : entry.item.appLabel;
            showSummaryContent = !group || entry.children.isEmpty();
            childContainer.setGroupType("bundle".equals(entry.kind), entry.bundledGroup);
            bindContent(entry.item, motion.isGroupTransition());
            if (!group) {
                structureSignature = entry.structureSignature();
                bound = true;
                return;
            }

            Map<String, TreeRow> next = new LinkedHashMap<>();
            for (StackEntryModel child : entry.children) {
                if (child == null || child.key == null || next.containsKey(child.key)) continue;
                boolean childIsGroup = child.special == null && !child.isModuleMedia()
                        && !"notification".equals(child.kind);
                TreeRow row = children.get(child.key);
                if (row != null && row.group != childIsGroup) row = null;
                row = row == null ? new TreeRow(getContext()) : row;
                row.collapsedGroupAction = this::onGroupHeaderClick;
                row.groupPreview = !expanded;
                row.collectedChild = collectedGroup;
                if (row.structureSignature == null) row.bind(child);
                else row.reconcile(child);
                next.put(child.key, row);
            }
            List<View> views = new ArrayList<>(next.values());
            removedGroupChildren.clear();
            removedGroupChildTops.clear();
            int[] hostLocation = new int[2];
            int[] removedLocation = new int[2];
            NotificationStackHostPort.this.getLocationInWindow(hostLocation);
            for (TreeRow oldChild : children.values()) {
                if (next.containsValue(oldChild)) continue;
                oldChild.getLocationInWindow(removedLocation);
                removedGroupChildren.add(oldChild);
                removedGroupChildTops.add(removedLocation[1] - hostLocation[1]);
            }
            childContainer.setAttachedChildren(views);
            if (nativeState != null && !childContainer.hasGroupAppIcon()) {
                View appIcon = nativeState.createNativeGroupAppIcon();
                if (appIcon != null) childContainer.setGroupAppIcon(appIcon);
            }
            children.clear();
            children.putAll(next);
            updateGroupVisibility();
            bound = true;
            structureSignature = entry.structureSignature();
            captureContentAndPresentation(entry);
            if (nativeState != null) nativeState.logBackgroundState();
        }

        /** Rebind content on rows whose rendered tree is unchanged. */
        private void updateContent(StackEntryModel entry) {
            nativeState = entry.nativeState != null ? entry.nativeState : borrowedNativeState;
            groupNotificationKeys = entry.notificationKeys();
            groupLabel = entry.item == null ? null : entry.item.appLabel;
            String nextContent = entry.item == null ? null : entry.item.contentSignature();
            String nextPresentation = currentPresentationSignature();
            boolean contentChanged = !Objects.equals(contentSignature, nextContent);
            boolean presentationChanged = !Objects.equals(presentationSignature, nextPresentation);
            boolean preview = !group && groupPreview;
            boolean preserve = motion.isGroupTransition();
            if (!group || showSummaryContent) {
                if (contentChanged || preview) {
                    if (preserve && presentationChanged) pendingPresentation = true;
                    bindContent(entry.item, preserve);
                } else if (presentationChanged) {
                    if (preserve) pendingPresentation = true;
                    else bindContent(entry.item, false);
                }
            } else if (presentationChanged) {
                if (preserve) pendingPresentation = true;
                else updateGroupBackground();
            }
            contentSignature = nextContent;
            presentationSignature = nextPresentation;
            if (group) {
                updateGroupHeaderText(nativeState == null ? null
                        : nativeState.groupLayout(expanded));
            }
            Set<String> seen = new HashSet<>();
            for (StackEntryModel child : entry.children) {
                if (child == null || child.key == null || !seen.add(child.key)) continue;
                TreeRow row = children.get(child.key);
                if (row != null) row.updateContent(child);
            }
        }

        private void captureContentAndPresentation(StackEntryModel entry) {
            contentSignature = entry.item == null ? null : entry.item.contentSignature();
            presentationSignature = currentPresentationSignature();
            pendingPresentation = false;
        }

        private String currentPresentationSignature() {
            if (nativeState == null) return "no-native";
            String source = nativeState == borrowedNativeState ? "borrowed" : "native";
            return source + "|" + nativeState.materialStateKey();
        }

        private void applyPresentation() {
            if (!pendingPresentation) return;
            pendingPresentation = false;
            if (group) {
                updateGroupBackground();
            } else {
                bindContent(currentItem, false);
            }
        }

        private void setExpanded(boolean value) {
            if (!group || groupKey == null) {
                expanded = value;
                return;
            }
            boolean stored = groupExpansion.isGroupExpanded(groupKey);
            if (stored == value) {
                if (expanded != value) applyGroupExpansionFromStore(groupKey, value);
                return;
            }
            groupExpansion.setGroupExpanded(groupKey, value);
        }

        /**
         * Native OnGroupExpansionChangeListener consumer. Only the matching
         * group is projected; unrelated expanded groups keep their set state.
         */
        boolean applyGroupExpansionFromStore(String key, boolean value) {
            boolean changed = false;
            if (group && key != null && key.equals(groupKey)) {
                expanded = value;
                updateGroupVisibility();
                changed = true;
            }
            for (TreeRow child : children.values()) {
                changed |= child.applyGroupExpansionFromStore(key, value);
            }
            return changed;
        }

        /** Ported bundle branch of ExpandableNotificationRow.setUserExpanded(boolean, boolean). */
        private void setUserExpanded(boolean value, boolean animate) {
            setExpanded(value);
        }

        /** Ported GroupExpansionManager listener consumer: setChildrenExpanded. */
        private void setChildrenExpanded(boolean value) {
            childContainer.setChildrenExpanded(value);
        }

        private void beginGroupExpansionChanging() {
            groupExpansionChangingPending = true;
            final android.view.ViewTreeObserver.OnPreDrawListener clear =
                    new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    groupExpansionChangingPending = false;
                    getViewTreeObserver().removeOnPreDrawListener(this);
                    if (!motion.isBusy()) groupExpansionChanging = false;
                    return true;
                }
            };
            getViewTreeObserver().addOnPreDrawListener(clear);
            onGroupExpansionAnimationChanged(true);
        }

        /**
         * ExpandableNotificationRowInjector.onGroupExpansionAnimationChanged host counterpart.
         * There is no native row injector here; the changing flag is what gates the state
         * animator and is cleared when the host motion settles.
         */
        private void onGroupExpansionAnimationChanged(boolean changing) {
            groupExpansionChanging = changing;
        }

        /** ExpandableNotificationRow.setGroupExpansionChanging; pending pre-draw blocks it. */
        void setGroupExpansionChanging(boolean changing) {
            if (groupExpansionChangingPending) return;
            groupExpansionChanging = changing;
        }

        /**
         * StatusBarNotificationPresenter.onExpandClicked host boundary. The current host has
         * no presenter collapse-others feature; record the click and keep expansion local.
         */
        private void onExpandClicked(boolean expand) {
            TouchTrace.ev("ROW_EXPAND_CLICKED", "key="
                    + (currentItem == null ? null : currentItem.key)
                    + " expand=" + expand + " childInGroup=false");
        }

        /** ExpandableView.OnHeightChangedListener host boundary: host layout is request-driven. */
        private void notifyHeightChanged() {
            requestLayout();
        }

        private void onGroupHeaderClick() {
            // Native ExpandableNotificationRow$1.onClick: the group has no special
            // click-to-list branch (the host has no such mode), so a click whose
            // shouldShowPublic gate is false continues to toggleExpansionState.
            if (NotificationRowClickPort.shouldIgnoreToggle(false)) return;
            NotificationRowClickPort.Outcome click =
                    NotificationRowClickPort.decide(false, expanded, false, false);
            if (click == NotificationRowClickPort.Outcome.TOGGLE_EXPANSION) {
                toggleExpansionState(null, true);
            }
        }

        /**
         * Native bundle branch: isGroupExpanded is read from GroupExpansionManager, then
         * setUserExpanded(!expanded, true) updates state and the manager listener calls
         * setChildrenExpanded. The host still owns the tree-motion transition; non-bundle
         * notification expansion (ExpandHelper/setUserExpanded false branch) is not in this
         * slice of the phase-5 migration.
         */
        private void toggleExpansionState(View source, boolean animate) {
            if (!group) return;
            beginGroupExpansionChanging();
            boolean requested = groupKey != null
                    ? !groupExpansion.isGroupExpanded(groupKey) : !expanded;
            onExpandClicked(requested);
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
                motion.begin(requested, lastContentHeight, this);
            }
            setUserExpanded(requested, animate);
            notifyHeightChanged();
            Boolean original = nativeState == null ? null : nativeState.isGroupExpanded();
            Log.i(MergeShadeModule.TAG, "local group expansion: requested=" + requested
                    + " actual=" + expanded + " original=" + original);
        }

        private void settleTransitionViews() {
            content.settleTransition();
            for (TreeRow child : children.values()) child.settleTransitionViews();
            if (group) updateGroupBackground();
            applyPresentation();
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
            setChildrenExpanded(expanded);
            // Compute after applying the new expanded state: the low-priority collapsed
            // branch returns visibleLimit=0 only after childrenExpanded is false.
            boolean hasCollapsedPreview = hasCollapsedPreview();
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
            updateGroupHeaderText(layout);
            for (TreeRow child : children.values()) {
                child.setGroupPreview(group && !expanded);
            }
            updateGroupBackground();
        }

        private void updateGroupHeaderText(NativeRowStatePort.GroupLayout layout) {
            String label = groupLabel == null || groupLabel.isEmpty() ? "" : groupLabel + " · ";
            if (layout != null && !layout.headerText.isEmpty()) label = layout.headerText + " · ";
            String action = expanded ? "折叠通知组" : "展开通知组";
            groupHeader.setText(layout != null && !layout.headerText.isEmpty()
                    ? label + action : label + action + " · " + childCount);
            if (nativeGroupInfo != null) {
                nativeGroupInfo.setText(layout != null && !layout.headerText.isEmpty()
                        ? layout.headerText : label + action + " · " + childCount);
            }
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
                // The recorded MIUI root background stays visible through the
                // expansion window (bga=1) and only disappears at settle. Hiding
                // it as soon as isGroupExpanded() flips makes the collapsed
                // preview glass pop out at the start of the expansion. Keep it
                // through the owning transition, fading its alpha in sync with
                // the incoming first-child background, then hide at settle.
                boolean groupTransitionOwner = motion.isGroupTransition()
                        && motion.isGroupTransitionOwner(this);
                boolean keepGroupBackground = !expanded || groupTransitionOwner;
                if (Boolean.TRUE.equals(glass) && keepGroupBackground) {
                    MiGlassCardPort.apply(glassSurface);
                } else if (MiGlassCardPort.isActive(glassSurface)) {
                    MiGlassCardPort.clear(glassSurface);
                }
                View bg = glassSurface.background;
                bg.setVisibility(keepGroupBackground ? VISIBLE : GONE);
                if (keepGroupBackground && !groupTransitionOwner) bg.setAlpha(1f);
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

        @Override public boolean ownsGestureTransform() {
            return swipeDragging || swipeSettling;
        }

        @Override public void applyStackState(ExpandableViewStatePort state) {
            lastStackAlpha = state.alpha;
            lastStackX = state.xTranslation;
            lastStackTranslationY = state.yTranslation;
            if (swipeDragging || swipeSettling) {
                TouchTrace.frame("ROW_STACK_APPLY", "xTranslation="
                        + TouchTrace.fmt(state.xTranslation)
                        + " trans=" + TouchTrace.fmt(getTranslationX())
                        + " dragging=" + swipeDragging
                        + " settling=" + swipeSettling
                        + " busy=" + motion.isBusy());
            }
            if (group) {
                boolean ownGroupTransition = motion.isGroupTransitionOwner(this);
                // StackMotion owns geometry only for the group root. The
                // independent press animation owns this scale.
                setScaleX(groupPressScale);
                setScaleY(groupPressScale);
                childContainer.setParentState(state, childContainer.getTop());
                applyGroupLayerState(state);
                if (groupSurface instanceof NativeRowBackgroundPort) {
                    NativeRowBackgroundPort surface = (NativeRowBackgroundPort) groupSurface;
                    int backgroundHeight = state.height;
                    if (ownGroupTransition && groupBackgroundFromHeight >= 0
                            && groupBackgroundToHeight >= 0) {
                        float progress = GroupMotionRolePort.groupElement()
                                .getInterpolation(motion.fraction());
                        backgroundHeight = Math.round(groupBackgroundFromHeight
                                + (groupBackgroundToHeight - groupBackgroundFromHeight) * progress);
                    } else if (ownGroupTransition && groupBackgroundFromHeight >= 0) {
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
                    if (ownGroupTransition && !Float.isNaN(groupBackgroundToTranslation)) {
                        GroupMotionCurvePort.Curve translationCurve = GroupMotionRolePort.curve(
                                motion.isTargetExpanded(), GroupMotionRolePort.Scope.TOP_LEVEL,
                                GroupMotionCurvePort.Property.TRANSLATION_Y, 0, 0);
                        float progress = translationCurve == null
                                ? motion.fraction() : translationCurve.getInterpolation(motion.fraction());
                        float translationY = groupBackgroundFromTranslation
                                + (groupBackgroundToTranslation - groupBackgroundFromTranslation) * progress;
                        applySuperTranslationY(surface.background, translationY);
                    } else if (!expanded) {
                        // A list refresh can cancel the collapse animation mid-way
                        // (StackMotionPort.cancelImmediate). The height already
                        // snaps to the collapsed target, but the glass background
                        // translation is only written inside the transition branch.
                        // Leaving that half-way value shifts the preview glass down
                        // until another manual expand/collapse creates a fresh range.
                        surface.background.setTranslationY(0f);
                        applySuperTranslationY(surface.background, 0f);
                    }
                    if (ownGroupTransition) {
                        // The group root glass cross-fades with the first
                        // child's background: expansion 1 -> 0, collapse 0 -> 1.
                        if (nativeState != null
                                && Boolean.TRUE.equals(nativeState.isGlassMaterial())
                                && !MiGlassCardPort.isActive(surface)) {
                            MiGlassCardPort.apply(surface);
                        }
                        float progress = GroupMotionRolePort.groupElement()
                                .getInterpolation(motion.fraction());
                        float alpha = motion.isTargetExpanded() ? 1f - progress : progress;
                        View groupBackground = surface.background;
                        groupBackground.setVisibility(VISIBLE);
                        groupBackground.setAlpha(clamp01(alpha));
                    } else {
                        // Settled states. Expanded groups have no shared
                        // glass; collapsed groups show the full preview glass.
                        View groupBackground = surface.background;
                        if (expanded) {
                            groupBackground.setVisibility(GONE);
                        } else {
                            groupBackground.setVisibility(VISIBLE);
                            groupBackground.setAlpha(1f);
                        }
                    }
                }
            }
            else {
                applyContentLayerState(state);
                if (fullSurface instanceof NativeRowBackgroundPort) {
                    MiGlassCardPort.updateHeight((NativeRowBackgroundPort) fullSurface, state.height);
                }
            }
            applyRowExpandState();
        }

        private void applyRowExpandState() {
            setAlpha(clamp01(lastStackAlpha * rowExpandAlpha));
            // Scale the card wrapper, not the row root: the row root's scale is
            // owned by the long-press/group press animation.
            View card = group ? groupSurface : fullSurface;
            if (card != null) {
                // Native scheduleUpdate maps expandScale through
                // lerp(0.5, 1, expandScale) for the normal notification center.
                float scale = PanelRowMotionPort.cardScale(rowExpandScale);
                card.setScaleX(scale);
                card.setScaleY(scale);
            }
            if (!ownsGestureTransform()) {
                float xBase = getLayoutDirection() == LAYOUT_DIRECTION_RTL
                        ? getWidth() / 4f : -getWidth() / 4f;
                setTranslationX(lastStackX + xBase * (1f - rowExpandTransX));
            }
            // Native scheduleUpdate() appearance branch. The common smallTransY
            // is faded out by T so that T=1 is exactly rowY; the index-dependent
            // bigTransY is intentionally omitted (it changed spacing on stretch).
            float half = getHeight() / 2f;
            setTranslationY(PanelRowMotionPort.translationY(
                    lastStackTranslationY, half, rowSmallTransY, rowExpandTransY));
        }

        /**
         * V1 per-row native visible animation: expandAlpha/expandScale
         * (showScaleAlphaEase) and expandTransX/expandTransY (showExpandEase)
         * on appear; hideExpandEase on disappear. delayPer=index/10.
         */
        private void animateRowAppearance(boolean show, int index, Runnable onEnd) {
            final int token = ++rowAppearanceToken;
            cancelRowAppearanceAnimators();
            final float target = show ? 1f : 0f;
            final float startAlpha = rowExpandAlpha;
            final float startScale = rowExpandScale;
            final float startX = rowExpandTransX;
            final float startY = rowExpandTransY;
            boolean alphaNeeded = Math.abs(target - startAlpha) >= 0.001f
                    || Math.abs(target - startScale) >= 0.001f;
            boolean transNeeded = Math.abs(target - startX) >= 0.001f
                    || Math.abs(target - startY) >= 0.001f;
            if (!alphaNeeded && !transNeeded) {
                rowExpandAlpha = target;
                rowExpandScale = target;
                rowExpandTransX = target;
                rowExpandTransY = target;
                applyRowExpandState();
                if (onEnd != null) onEnd.run();
                return;
            }
            final int[] remaining = {(alphaNeeded ? 1 : 0) + (transNeeded ? 1 : 0)};
            final Runnable partDone = () -> {
                if (token != rowAppearanceToken) return;
                if (--remaining[0] == 0 && onEnd != null) onEnd.run();
            };
            if (alphaNeeded) {
                MiuixSpringEase.Spring spring = show
                        ? MiuixSpringEase.panelRowAppear(index,
                                Math.abs(target - startAlpha), Math.abs(target - startScale))
                        : MiuixSpringEase.panelRowHide(index,
                                Math.abs(target - startAlpha), Math.abs(target - startScale));
                final android.animation.ValueAnimator animator =
                        android.animation.ValueAnimator.ofFloat(0f, 1f);
                animator.setDuration(spring.durationMs());
                animator.setInterpolator(spring);
                animator.addUpdateListener(a -> {
                    if (rowExpandAlphaAnimator != a) return;
                    float f = (Float) a.getAnimatedValue();
                    rowExpandAlpha = startAlpha + (target - startAlpha) * f;
                    rowExpandScale = startScale + (target - startScale) * f;
                    applyRowExpandState();
                });
                animator.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(android.animation.Animator a) {
                        if (rowExpandAlphaAnimator != a) return;
                        rowExpandAlphaAnimator = null;
                        rowExpandAlpha = target;
                        rowExpandScale = target;
                        applyRowExpandState();
                        partDone.run();
                    }
                });
                rowExpandAlphaAnimator = animator;
                animator.start();
            }
            if (transNeeded) {
                // Native Folme animates the normalized properties
                // expandTransX/expandTransY (minVisibleChange .004/.001),
                // then scheduleUpdate maps them to pixel offsets. Keep the
                // spring amplitudes normalized too; multiplying by row
                // width/height would shorten the spring independently of the
                // row's actual travel.
                MiuixSpringEase.Spring spring = show
                        ? MiuixSpringEase.panelRowTranslateAppear(index,
                                Math.abs(target - startX),
                                Math.abs(target - startY))
                        : MiuixSpringEase.panelRowTranslateHide(index,
                                Math.abs(target - startX),
                                Math.abs(target - startY));
                final android.animation.ValueAnimator animator =
                        android.animation.ValueAnimator.ofFloat(0f, 1f);
                animator.setDuration(spring.durationMs());
                animator.setInterpolator(spring);
                animator.addUpdateListener(a -> {
                    if (rowExpandTranslateAnimator != a) return;
                    float f = (Float) a.getAnimatedValue();
                    rowExpandTransX = startX + (target - startX) * f;
                    rowExpandTransY = startY + (target - startY) * f;
                    applyRowExpandState();
                });
                animator.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(android.animation.Animator a) {
                        if (rowExpandTranslateAnimator != a) return;
                        rowExpandTranslateAnimator = null;
                        rowExpandTransX = target;
                        rowExpandTransY = target;
                        applyRowExpandState();
                        partDone.run();
                    }
                });
                rowExpandTranslateAnimator = animator;
                animator.start();
            }
        }

        private void cancelRowAppearanceAnimators() {
            if (rowExpandAlphaAnimator != null) {
                android.animation.ValueAnimator animator = rowExpandAlphaAnimator;
                rowExpandAlphaAnimator = null;
                animator.cancel();
            }
            if (rowExpandTranslateAnimator != null) {
                android.animation.ValueAnimator animator = rowExpandTranslateAnimator;
                rowExpandTranslateAnimator = null;
                animator.cancel();
            }
        }

        /** Spring the common native changeExpand.smallTransY toward raw input. */
        private void setRowSmallTarget(float target) {
            if (Math.abs(target - rowSmallTargetY) < 0.01f) return;
            rowSmallTargetY = target;
            if (rowSmallAnimator != null) {
                android.animation.ValueAnimator animator = rowSmallAnimator;
                rowSmallAnimator = null;
                animator.cancel();
            }
            final float start = rowSmallTransY;
            float amplitude = Math.abs(target - start);
            if (amplitude < 0.01f) {
                rowSmallTransY = target;
                applyRowExpandState();
                return;
            }
            MiuixSpringEase.Spring spring =
                    MiuixSpringEase.panelRowExpandExtra(amplitude);
            final android.animation.ValueAnimator animator =
                    android.animation.ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(spring.durationMs());
            animator.setInterpolator(spring);
            animator.addUpdateListener(a -> {
                if (rowSmallAnimator != a) return;
                float f = (Float) a.getAnimatedValue();
                rowSmallTransY = start + (target - start) * f;
                applyRowExpandState();
            });
            animator.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator a) {
                    if (rowSmallAnimator != a) return;
                    rowSmallAnimator = null;
                    rowSmallTransY = target;
                    applyRowExpandState();
                }
            });
            rowSmallAnimator = animator;
            animator.start();
        }

        private void resetRowAppearanceHidden() {
            rowAppearanceToken++;
            cancelRowAppearanceAnimators();
            rowExpandAlpha = 0f;
            rowExpandScale = 0f;
            rowExpandTransX = 0f;
            rowExpandTransY = 0f;
            applyRowExpandState();
        }

        /**
         * Only at full collapse. At the appearance threshold the native
         * changeExpand smallTransY spring is still carrying its pre-pull
         * negative value; resetting it there would lose the native top cluster.
         */
        private void resetRowSmallHidden() {
            if (rowSmallAnimator != null) {
                android.animation.ValueAnimator animator = rowSmallAnimator;
                rowSmallAnimator = null;
                animator.cancel();
            }
            rowSmallTransY = 0f;
            rowSmallTargetY = 0f;
            applyRowExpandState();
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
            if (motion.isGroupTransition() && !motion.isGroupTransitionOwner(this)) {
                applyNativeHeaderSettled();
                return;
            }
            nativeGroupHeader.setAlpha(clamp01(state.layerHeaderAlpha));
            nativeGroupHeader.setTranslationY(state.layerHeaderTranslationY);
            applySuperTranslationY(nativeGroupHeader, state.layerHeaderTranslationY);
            if (motion.isGroupTransitionOwner(this)) {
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
            if (!motion.isGroupTransition() || isGroupTransitionMember()) {
                content.applyGroupPreviewMotion(motion.fraction(), motion.isTargetExpanded());
            }
            if (!(fullSurface instanceof NativeRowBackgroundPort)) return;
            NativeRowBackgroundPort surface = (NativeRowBackgroundPort) fullSurface;
            surface.background.setScaleX(state.layerBackgroundScaleX);
            surface.background.setScaleY(state.layerBackgroundScaleY);
            applySuperScale(surface.background, state.layerBackgroundScaleX, state.layerBackgroundScaleY);
            surface.background.setAlpha(clamp01(state.layerBackgroundAlpha));
            boolean oneShotFullContent = !group
                    && getParent() instanceof NotificationChildrenContainerPort
                    && motion.isGroupTransition() && isGroupTransitionMember();
            // Native group layer states still carry content scale, but the
            // visible content alpha is owned by the 210ms one-shot
            // NotificationContentView cross-fade for every attached child.
            surface.content.setScaleX(state.layerContentScaleX);
            surface.content.setScaleY(state.layerContentScaleY);
            if (!oneShotFullContent) {
                surface.content.setAlpha(clamp01(state.layerContentAlpha));
            }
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

        /** A child row follows the group that owns the current transition, never another group. */
        private boolean isGroupTransitionMember() {
            if (motion.isGroupTransitionOwner(this)) return true;
            android.view.ViewParent parent = getParent();
            while (parent != null) {
                if (motion.isGroupTransitionOwner(parent)) return true;
                parent = parent.getParent();
            }
            return false;
        }

        private boolean hasCollapsedPreview() {
            return !expanded && (nativeState != null || collectedGroup) && !children.isEmpty()
                    && childContainer.getMaxAllowedVisibleChildren() > 0;
        }

        /** Header is placed at its settled position; no transition values are applied. */
        private void applyNativeHeaderSettled() {
            if (!group || nativeGroupHeader == null) return;
            if (motion.isGroupTransitionOwner(this)) {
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
        bindContent(item, false);
    }

    private void bindContent(DataStore.Item item, boolean preserveGroupTransition) {
        currentItem = item;
        View contentBeforeRebind = fullContent;
        if (item == null || !showSummaryContent) {
                content.resetSelection();
                content.setVisibility(GONE);
                return;
            }
            content.setVisibility(VISIBLE);
            if (groupPreview && !group && collectedChild) {
                showCollectedPreview(item);
                return;
            }
            if (groupPreview && !group) {
                View previewBeforeRebind = compactPreview;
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
                    if (!preserveGroupTransition || compactPreview != previewBeforeRebind) {
                        nativeState.syncNativeBackground(compactPreview);
                    }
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
                showFullContent(preserveGroupTransition
                        && fullContent == contentBeforeRebind);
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
                showFullContent(preserveGroupTransition
                        && fullContent == contentBeforeRebind);
                return;
            }
        }
        boolean legacyMediaBody = mediaCards != null && moduleMedia
                && (mediaCards.style() != ConfigStore.MEDIA_STYLE_TEMPLATE || item.sbn == null);
        if (legacyMediaBody) {
            try {
                View legacy = null;
                if (moduleMedia) {
                    int style = mediaCards.style();
                    if (style == ConfigStore.MEDIA_STYLE_MINIMAL) {
                        legacy = mediaCards.createMinimalMediaBody(item);
                    } else if (style == ConfigStore.MEDIA_STYLE_MIUI) {
                        legacy = mediaCards.createMiuiMediaBody(item);
                    }
                }
                if (legacy != null) {
                        Log.i(MergeShadeModule.TAG, "experimental legacy row selected pkg="
                                + item.pkg + " bigPicture=" + (item.bigPicture != null));
                        fullContent = legacy;
                        legacyFullContent = true;
                        showFullContent(preserveGroupTransition
                                && fullContent == contentBeforeRebind);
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
                    View oldNativeContent = nativeRow == null ? null
                            : nativeRow.getListContentView();
                    if (oldNativeContent != null
                            && MiuiClassicTemplateFactory.reapplyBuilt(oldNativeContent, nativeContent)) {
                        nativeContent = oldNativeContent;
                        Log.i(MergeShadeModule.TAG, "experimental native content reapply pkg=" + item.pkg);
                    }
                    if (mediaCards != null) mediaCards.decorateNativeContent(nativeContent, item);
                    attachExpandButtonToManage(nativeContent);
                    NativeViewWrapperLite wrapper = NativeViewWrapperLite.wrap(nativeContent, item);
                    attachNativeReplyActionToManage(wrapper, item);
                    if (nativeRow == null) {
                        nativeRow = new ListNotificationRow(getContext());
                        nativeRow.setBackgroundColor(0xff26323d);
                        nativeRow.setFocusable(true);
                    }
                    nativeRow.setListContent(nativeContent, wrapper);
                    nativeRow.setOnClickListener(v -> actions.open(item));
                    fullContent = nativeRow;
                    legacyFullContent = false;
                    showFullContent(preserveGroupTransition
                            && fullContent == contentBeforeRebind);
                    return;
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "experimental row bind failed", t);
            }
            if (fallbackRow == null) fallbackRow = new BasicRow(getContext());
            fallbackRow.bind(item, actions);
            fullContent = fallbackRow;
            legacyFullContent = false;
        showFullContent(preserveGroupTransition
                && fullContent == contentBeforeRebind);
    }

    /** Mirrors MiuiBaseNotifUtil.isCustomViewNotification(Notification). */
    private static boolean isCustomViewNotification(DataStore.Item item) {
        return CustomViewNotificationContent.isCustomViewNotification(item);
    }

    private View buildCustomViewContent(DataStore.Item item) {
        return CustomViewNotificationContent.build(getContext(), item, false);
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

    /**
     * 可回复通知的原生右侧 miui_action：列表卡右边显示“回复”，点击进入回复模态并自动弹键盘。
     * 按钮文字由模板 builder 按 miui.contractedAction 填充。
     */
    private void attachNativeReplyActionToManage(NativeViewWrapperLite wrapper, DataStore.Item item) {
        if (wrapper == null || wrapper.miuiAction == null) return;
        if (!MiuiClassicTemplateFactory.hasFreeFormReply(item)) return;
        wrapper.miuiAction.setOnClickListener(v -> {
            if (!group && item != null) {
                actions.reply(item, TreeRow.this);
            }
        });
    }

    /** 2025 messaging 折叠模板自带的展开按钮：列表行不原位展开，沿用旧列表映射进模态。 */
        private void attachExpandButtonToManage(View nativeContent) {
            View button = nativeContent.findViewById(0x102032e); // android:id/expand_button
            if (button == null) return;
            button.setOnClickListener(v -> {
                DataStore.Item item = currentItem;
                if (!group && item != null) {
                    actions.manage(item, TreeRow.this);
                }
            });
        }

        private void showFullContent() {
            showFullContent(false);
        }

        private void showFullContent(boolean preserveGroupTransition) {
            if (fullContent == null) return;
            if (preserveGroupTransition) {
                // StackMotionPort owns these layers until the group transition
                // settles. Only refresh the existing content and click target;
                // do not overwrite its animated alpha/visibility/selection.
                View display = fullSurface instanceof NativeRowBackgroundPort
                        ? fullSurface : fullContent;
                display.setOnClickListener(v -> actions.open(currentItem));
                fullContent.setOnClickListener(v -> actions.open(currentItem));
                return;
            }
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
                }
                legacyBackground = null;
            }
            else if (!group && nativeState == null && legacyFullContent) {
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

        /**
         * Collected-group rows keep the group's normal child measure/transition
         * but their closed preview is a blank module-owned card. No title, body,
         * app icon or action is bound in this mode. An expanded row uses the
         * regular full notification path above.
         */
        private void showCollectedPreview(DataStore.Item item) {
            if (collectedPreview == null) {
                CollectedNotificationPreview blank =
                        new CollectedNotificationPreview(getContext(), dp(20));
                NativeRowBackgroundPort wrapped =
                        NativeRowStatePort.wrapWithFreshBackground(getContext(), blank);
                if (wrapped != null) {
                    MiGlassCardPort.apply(wrapped);
                    collectedPreview = wrapped;
                } else {
                    blank.setBackgroundColor(0xff26323d);
                    collectedPreview = blank;
                }
            }
            collectedPreview.setOnClickListener(v -> onGroupPreviewClick(item));
            showContent(collectedPreview);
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

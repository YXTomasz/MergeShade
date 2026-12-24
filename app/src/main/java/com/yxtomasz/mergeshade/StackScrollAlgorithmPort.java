package com.yxtomasz.mergeshade;

import android.view.View;
import java.util.ArrayList;
import java.util.List;

/**
 * Local adaptation of resetViewStates: reset, collect non-GONE roots, index
 * attached children, position, and calculate viewport clipping. Shelf and HUN
 * are separate branches and are not represented by fake nodes.
 */
final class StackScrollAlgorithmPort {
    interface Row {
        int updateChildNotGoneIndices(int nextIndex);
        boolean isGroupExpandedForStack();
    }

    static final class AlgorithmState {
        final List<StackNodePort> visibleChildren = new ArrayList<>();
        float currentYPosition;
        float currentExpandedYPosition;
    }

    private final AlgorithmState algorithmState = new AlgorithmState();

    void resetViewStates(List<StackNodePort> nodes, StackAmbientStatePort ambient) {
        AlgorithmState state = algorithmState;
        state.visibleChildren.clear();
        state.currentYPosition = -ambient.scrollY;
        state.currentExpandedYPosition = -ambient.scrollY;
        int index = 0;
        for (StackNodePort node : nodes) {
            ExpandableViewStatePort viewState = node.state;
            viewState.resetViewState(node.view, node.view.getMeasuredHeight());
            if (viewState.gone) continue;
            viewState.transparent = node.isSection();
            viewState.notGoneIndex = index++;
            if (node.view instanceof Row) {
                index = ((Row) node.view).updateChildNotGoneIndices(index);
            }
            state.visibleChildren.add(node);
        }

        StackNodePort previous = null;
        for (StackNodePort node : state.visibleChildren) {
            ExpandableViewStatePort viewState = node.state;
            int gap = getGapHeightForChild(node, previous, ambient);
            state.currentYPosition += gap;
            state.currentExpandedYPosition += gap;
            // Keep the target in host content coordinates. The external ScrollView
            // has already applied -scrollY to the entire host.
            viewState.yTranslation = state.currentYPosition + ambient.scrollY;
            viewState.location = ExpandableViewStatePort.LOCATION_MAIN_AREA;
            viewState.hideSensitive = ambient.hideSensitive;
            viewState.zTranslation = 0f; // stable, unpinned ordinary row
            int advance = viewState.height + ambient.paddingBetweenElements;
            state.currentYPosition += advance;
            state.currentExpandedYPosition += advance;
            previous = node;
        }

        // The module host measures its content, not a fixed-height shade window.
        ambient.contentHeight = state.visibleChildren.isEmpty() ? 0 :
                Math.max(0, Math.round(state.currentExpandedYPosition + ambient.scrollY)
                        - ambient.paddingBetweenElements);
    }

    private int getGapHeightForChild(StackNodePort node, StackNodePort previous,
                                     StackAmbientStatePort ambient) {
        if (previous != null && previous.isSection()) return 0;
        if (!node.isBundle() && (previous == null || !previous.isBundle())) return 0;
        if (isExpandedBundle(node) || isExpandedBundle(previous)) return ambient.bundleExpandedGapHeight;
        return ambient.bundleGapHeight;
    }

    private boolean isExpandedBundle(StackNodePort node) {
        return node != null && node.isBundle() && node.view instanceof Row
                && ((Row) node.view).isGroupExpandedForStack();
    }

    /**
     * Target notification-to-notification clipping. This uses only the target
     * layout (target y/height), never a transient animated rectangle, and it
     * does not include the physical viewport boundary.
     */
    void calculateTargetClipping(List<StackNodePort> nodes, StackAmbientStatePort ambient) {
        boolean clippingEnabled = ambient.clipNotificationScrollToTop;
        float precedingEnd = Float.NEGATIVE_INFINITY;
        for (StackNodePort node : nodes) {
            ExpandableViewStatePort target = node.state;
            target.stackClipTopAmount = 0;
            if (target.gone) continue;
            float start = target.yTranslation;
            float end = start + target.height;
            if (clippingEnabled) {
                target.stackClipTopAmount = Math.max(0, Math.min(target.height,
                        (int) Math.max(0f, precedingEnd - start)));
            }
            if (!target.transparent) precedingEnd = Math.max(precedingEnd, end);
        }
    }

    /**
     * Viewport part of clipping for the current displayed frame. It only
     * computes how much of this row is above the viewport, and feeds the
     * effective clip as max(stack, viewport). It must not accumulate current
     * frame heights across rows and must not overwrite stackClipTopAmount.
     */
    void updateViewportClipping(List<ExpandableViewStatePort> states,
                                StackAmbientStatePort ambient) {
        for (ExpandableViewStatePort state : states) {
            if (state.gone) continue;
            state.hidden = false;
            state.viewportClipTopAmount = 0;
            state.clipBottomAmount = 0;
            float start = ambient.contentToViewport(state.yTranslation);
            float end = start + state.height;
            state.location = end <= 0f ? ExpandableViewStatePort.LOCATION_HIDDEN_TOP
                    : ExpandableViewStatePort.LOCATION_MAIN_AREA;
            if (ambient.clipNotificationScrollToTop && start < 0f) {
                state.viewportClipTopAmount = Math.max(0, Math.min(state.height,
                        (int) -start));
            }
            state.hidden = state.location == ExpandableViewStatePort.LOCATION_HIDDEN_TOP;
            state.updateEffectiveClipTop();
        }
    }
}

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

    /** Stable, non-pinned clipping branch. Mutates a display-state copy only. */
    void updateClipping(List<ExpandableViewStatePort> states, StackAmbientStatePort ambient) {
        // ScrollView already clips to the physical viewport; the existing overlay header
        // clipping remains separate. No extra header inset is applied a second time.
        float clipStart = 0f;
        for (ExpandableViewStatePort state : states) {
            if (state.gone) continue;
            // Clipping is derived from the displayed geometry and the current
            // viewport every pass, not from a target computed at another y.
            state.hidden = false;
            state.clipTopAmount = 0;
            state.clipBottomAmount = 0;
            float start = ambient.contentToViewport(state.yTranslation);
            float end = start + state.height;
            state.location = end <= 0f ? ExpandableViewStatePort.LOCATION_HIDDEN_TOP
                    : ExpandableViewStatePort.LOCATION_MAIN_AREA;
            if (ambient.clipNotificationScrollToTop && start < clipStart) {
                state.clipTopAmount = Math.max(state.clipTopAmount,
                        Math.min(state.height, Math.max(0, (int) (clipStart - start))));
            }
            state.hidden = state.location == ExpandableViewStatePort.LOCATION_HIDDEN_TOP;
            // No bottom/shelf cut-off yet: external viewport owns the bottom clip.
            if (!state.transparent) clipStart = Math.max(clipStart, end);
        }
    }
}

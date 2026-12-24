package com.yxtomasz.mergeshade;

import java.util.List;

/**
 * Minimal port of StackStateAnimator / StackStateAnimatorInjector for removal
 * and view-resize events. It mirrors the native event/filter/properties merge
 * order, not the HUN, shelf, panel or group event branches.
 */
final class StackStateAnimatorPort {
    private StackStateAnimatorPort() { }

    static final class Transition {
        final long durationMs;
        final long additionalDelayMs;
        final AnimationFilterPort filter;

        Transition(long durationMs, long additionalDelayMs, AnimationFilterPort filter) {
            this.durationMs = durationMs;
            this.additionalDelayMs = additionalDelayMs;
            this.filter = filter;
        }

        AnimationPropertiesPort propertiesFor(ExpandableViewStatePort state, int index) {
            AnimationPropertiesPort properties = new AnimationPropertiesPort();
            properties.duration = durationMs;
            // initAnimationProperties(): delay = calculateChildAnimationDelay
            // + mCurrentAdditionalDelay (the latter is 0 in round79).
            properties.delay = additionalDelayMs
                    + calculateChildAnimationDelay(state, index);
            properties.filter = filter;
            return properties;
        }

        /**
         * Native calculateChildAnimationDelay: customDelay first, then the
         * hasDelays gate. The round79 removal combined filter has hasDelays
         * false, so this branch returns 0 for every affected row.
         */
        long calculateChildAnimationDelay(ExpandableViewStatePort state, int index) {
            if (filter.customDelay != -1L) return filter.customDelay;
            if (!filter.hasDelays) return 0L;
            // GO_TO_FULL_SHADE / per-removal delay expansion is outside this
            // minimal removal branch; keep the event-level floor instead of
            // inventing a non-native stagger for it.
            return additionalDelayMs;
        }
    }

    static Transition prepare(List<AnimationEventPort> events, long additionalDelayMs) {
        AnimationFilterPort combined = new AnimationFilterPort();
        long duration = 0L;
        if (events != null) {
            for (AnimationEventPort event : events) {
                if (event == null) continue;
                combined.combineFilter(event.filter);
                if (event.animationType == 7 /* GO_TO_FULL_SHADE */) {
                    combined.hasGoToFullShadeEvent = true;
                }
                duration = Math.max(duration, event.length);
            }
        }
        return new Transition(duration, Math.max(0L, additionalDelayMs), combined);
    }
}

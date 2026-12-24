package com.yxtomasz.mergeshade;

/** Native AnimationProperties values relevant to the local removal/refill branch. */
final class AnimationPropertiesPort {
    long duration;
    long delay;
    AnimationFilterPort filter;

    /**
     * Native ViewState.startYTranslationAnimation uses the custom interpolator
     * returned here, else FAST_OUT_SLOW_IN. The round79 removal trace returned
     * null for translationY; StackMotionPort owns that default interpolator.
     */
    Object customInterpolator(Object view, String property) {
        return null;
    }
}

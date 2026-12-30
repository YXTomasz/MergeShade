package com.yxtomasz.mergeshade;

/**
 * Pure terminal-decision portion of MIUI NotificationSwipeHelper:
 * swipedFarEnough (0.60 * measured width), swipedFastEnough (escape velocity with the
 * velocity sign matching the translation direction), and the host's non-dismissable
 * rubber-band translation. The gesture interception/lifecycle remains in TreeRow's
 * existing swipe path until the unified TouchHandler ordering is migrated.
 */
final class NotificationSwipeHelperPort {
    private NotificationSwipeHelperPort() {
    }

    static boolean swipedFarEnough(float translation, float measuredWidth) {
        return Math.abs(translation) > measuredWidth * 0.60f;
    }

    /**
     * Native compares the booleans (velocityX > 0) and (translation > 0), so a leftward
     * escape velocity also qualifies when translation is zero after a reverse flick.
     */
    static boolean swipedFastEnough(float velocityX, float translation,
                                    float escapeVelocity) {
        return Math.abs(velocityX) > escapeVelocity
                && (velocityX > 0f) == (translation > 0f);
    }

    static boolean shouldDismiss(boolean clearable, float translation, float measuredWidth,
                                 float velocityX, float escapeVelocity) {
        return clearable && (swipedFarEnough(translation, measuredWidth)
                || swipedFastEnough(velocityX, translation, escapeVelocity));
    }

    /** Host's existing non-clearable rubber-band follows the native 30% sinusoidal cap. */
    static float translation(float rawDx, float width, boolean clearable) {
        float safeWidth = Math.max(1f, width);
        if (!clearable) {
            float abs = Math.abs(rawDx);
            float sign = rawDx < 0f ? -1f : (rawDx > 0f ? 1f : 0f);
            float max = safeWidth * 0.3f;
            if (abs >= safeWidth) return sign * max;
            return sign * max * (float) Math.sin(abs / safeWidth * Math.PI / 2.0d);
        }
        return Math.max(-safeWidth, Math.min(safeWidth, rawDx));
    }
}

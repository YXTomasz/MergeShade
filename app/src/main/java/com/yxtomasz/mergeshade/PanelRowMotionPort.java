package com.yxtomasz.mergeshade;

/**
 * Row geometry from MiuiPanelAnimValueObjectImpl.scheduleUpdate() at the
 * non-scrolled-to-top appearance branch.
 *
 * Native inputs (verified by debug.sysui.panel.anim logs):
 * - actual card scale = 0.5 + 0.5*expandScale, so it animates 0.5 -> 1;
 * - smallTransY is a common offset for every row (native changeExpand);
 * - the index-dependent bigTransY part is intentionally omitted here because
 *   it changed row spacing during overscroll. Only the common smallTransY is
 *   used, and only while the appearance spread is active.
 */
final class PanelRowMotionPort {
    static final float EXPAND_THRESHOLD = 200f;

    private PanelRowMotionPort() {}

    /** Native Folme.afterFrictionValue for the panel's screenHeight. */
    static float friction(float expandHeight, float screenHeight) {
        float delta = expandHeight - EXPAND_THRESHOLD;
        return delta <= 0f ? 0f
                : MiniWindowRowTouchHelperPort.afterFriction(delta, screenHeight);
    }

    static float smallTransY(float expandHeight, float friction) {
        return expandHeight <= EXPAND_THRESHOLD
                ? expandHeight - EXPAND_THRESHOLD : 0.6f * friction;
    }

    /**
     * Module row coordinate system (row layout top 0, final rowY at T=1).
     *
     * The native non-top branch is:
     * {@code actualY = stackY - h/2 + small + T*(rowY + h/2 - stackY)}.
     * Module rowY already excludes the stack/header origin, reducing it to
     * {@code -h/2 + small + T*(rowY + h/2)}.
     *
     * small is faded by (1-T) so that after appearance T=1 the row is exactly
     * rowY. This keeps the raw common offset from altering overscroll layout;
     * spacing is always independent of small because it is added to every row.
     */
    static float translationY(float rowY, float halfHeight, float smallTransY,
                              float expandTransY) {
        return smallTransY * (1f - expandTransY)
                - halfHeight + expandTransY * (rowY + halfHeight);
    }

    /** Native scheduleUpdate scale mapping: lerp(0.5, 1, expandScale). */
    static float cardScale(float expandScale) {
        return 0.5f + 0.5f * expandScale;
    }
}

package com.yxtomasz.mergeshade;

/**
 * Local role-to-curve table for the group animation window.
 *
 * <p>The child row/background/content cases are the live native outputs
 * recorded in round 70. The group-element curve is the miui
 * GROUP_ELEMENT_INTERPOLATOR used by header alpha and the first child's
 * background fade. A null result means "use the property's normal fallback",
 * not "use a generic group spring".</p>
 */
final class GroupMotionRolePort {
    enum Scope { TOP_LEVEL, GROUP_ROOT, CHILD_ROW, CHILD_BACKGROUND, CHILD_CONTENT, GROUP_HEADER }

    private GroupMotionRolePort() { }

    static GroupMotionCurvePort.Curve curve(boolean expanding, Scope scope,
                                           GroupMotionCurvePort.Property property,
                                           int index, int total) {
        if (scope == Scope.GROUP_HEADER) {
            return property == GroupMotionCurvePort.Property.ALPHA ? groupElement() : null;
        }
        if (scope == Scope.CHILD_ROW) {
            // round73 native INTERP: the row's own alpha also uses the
            // companion curve (for collapse idx3/4 d=.945/.9225), not the
            // generic FOSI fallback. The fallback left over-limit child cards
            // visible longer than native while the next top-level row rises.
            if (property == GroupMotionCurvePort.Property.TRANSLATION_Y
                    || property == GroupMotionCurvePort.Property.ALPHA) {
                return companion(expanding, property, index, total);
            }
            return null;
        }
        if (scope == Scope.CHILD_BACKGROUND) {
            if (index == 0) return property == GroupMotionCurvePort.Property.ALPHA
                    ? groupElement() : null;
            if (property == GroupMotionCurvePort.Property.ALPHA
                    || property == GroupMotionCurvePort.Property.SCALE_X
                    || property == GroupMotionCurvePort.Property.SCALE_Y) {
                return companion(expanding, property, index, total);
            }
            return null;
        }
        if (scope == Scope.CHILD_CONTENT) {
            if (index == 0) return null;
            if (property == GroupMotionCurvePort.Property.ALPHA
                    || property == GroupMotionCurvePort.Property.SCALE_X
                    || property == GroupMotionCurvePort.Property.SCALE_Y) {
                return companion(expanding, property, index, total);
            }
            return null;
        }
        if (property == GroupMotionCurvePort.Property.TRANSLATION_Y) {
            return expanding ? new GroupMotionCurvePort.Curve(0.99f, 0.4f)
                    : new GroupMotionCurvePort.Curve(0.99f, 0.7f);
        }
        return null;
    }

    static GroupMotionCurvePort.Curve groupElement() {
        return new GroupMotionCurvePort.Curve(0.99f, 0.2f);
    }

    private static GroupMotionCurvePort.Curve companion(boolean expanding,
                                                        GroupMotionCurvePort.Property property,
                                                        int index, int total) {
        return expanding ? GroupMotionCurvePort.expand(property, index, total)
                : GroupMotionCurvePort.collapse(property, index, total);
    }
}

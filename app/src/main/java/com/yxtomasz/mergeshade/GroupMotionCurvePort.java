package com.yxtomasz.mergeshade;

/**
 * Pure local math for the group transition interpolators.
 *
 * <p>The constructor arithmetic and interpolation expression follow the
 * decompiled {@code com.miui.utils.animation.PhysicBasedInterpolator} and its
 * Builder. The role table follows
 * {@code GroupExpandingEvent$Companion.getInterpolatorForIndex} and
 * {@code GroupCollapseEvent$Companion.getInterpolatorForIndex}. This class has
 * no Android or native-object dependencies and does not read any view state.</p>
 */
final class GroupMotionCurvePort {
    enum Property { ALPHA, TRANSLATION_Y, SCALE_X, SCALE_Y, OTHER }

    static final class Curve {
        final float r;
        final float w;
        final float c2;

        Curve(float damping, float response) {
            double w0Squared = Math.pow(6.283185307179586d / (double) response, 2.0d);
            float p0 = (float) w0Squared;
            double twiceDampedW0 = (double) damping * 12.566370614359172d * 1.0d
                    / (double) response;
            float v1 = (float) twiceDampedW0;
            float fourP0 = 4.0f * p0;
            float root = (float) Math.sqrt((double) fourP0 - (double) v1 * (double) v1);
            w = root / 2.0f;
            r = -(v1 / 2.0f) * 1.0f;
            // Builder helper m(r, -1, 0, w): (0 - (r * -1)) / w = r / w.
            // Keep the sign of r (negative): the c2 term is added after -cos.
            c2 = r / w;
        }

        float getInterpolation(float fraction) {
            double decay = Math.pow(Math.E, (double) r * (double) fraction);
            double cosine = -Math.cos((double) w * (double) fraction);
            double sine = (double) c2 * Math.sin((double) w * (double) fraction);
            return (float) ((cosine + sine) * decay + 1.0d);
        }
    }

    private GroupMotionCurvePort() { }

    static Curve expand(Property property, int index, int total) {
        int divisor = total <= 1 ? 1 : total - 1;
        if (property == Property.ALPHA) {
            if (index == 0) return new Curve(0.99f, 0.4f);
            float t = (float) (index - 1) / (float) divisor;
            return new Curve(lerp(0.9f, 0.99f, t), lerp(0.2f, 1.0f, t));
        }
        if (property == Property.TRANSLATION_Y) {
            if (index == 0) return new Curve(0.99f, 0.4f);
            float t = (float) (index - 1) / (float) divisor;
            return new Curve(lerp(0.9f, 0.99f, t), lerp(0.4f, 0.66f, t));
        }
        if (property == Property.SCALE_X || property == Property.SCALE_Y) {
            if (index == 0) return null;
            float dampingT = (float) (index - 1) / 7.0f;
            float responseT = (float) (index - 1) / (float) divisor;
            return new Curve(lerp(0.9f, 0.99f, dampingT),
                    lerp(0.8f, 1.0f, responseT));
        }
        return null;
    }

    static Curve collapse(Property property, int index, int total) {
        int divisor = total <= 1 ? 1 : total - 1;
        if (property == Property.ALPHA) {
            if (index == 0) return new Curve(0.99f, 0.7f);
            float t = (float) (index - 1) / (float) divisor;
            return new Curve(lerp(0.99f, 0.9f, t), lerp(0.6f, 0.2f, t));
        }
        if (property == Property.TRANSLATION_Y
                || property == Property.SCALE_X || property == Property.SCALE_Y) {
            return new Curve(0.99f, 0.7f);
        }
        return null;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}

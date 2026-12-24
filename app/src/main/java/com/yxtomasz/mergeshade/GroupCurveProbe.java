package com.yxtomasz.mergeshade;

import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Temporary, read-only differential probe. It invokes only the native static
 * interpolation selector with synthetic inputs and samples the returned pure
 * interpolators; it never applies an animation or writes notification state.
 */
final class GroupCurveProbe {
    /** Matrix captured in round69; flip to true only when regenerating the fixture. */
    private static final boolean ENABLED = false;
    private static boolean ran;
    private static final int[] SAMPLE_T_BITS = new int[17];

    static {
        for (int i = 0; i < SAMPLE_T_BITS.length; i++) {
            SAMPLE_T_BITS[i] = Float.floatToRawIntBits((float) i / 16.0f);
        }
    }

    private GroupCurveProbe() { }

    static void runOnce(ClassLoader loader) {
        if (ran || !ENABLED) return;
        ran = true;
        try {
            Class<?> expand = Class.forName(
                    "com.android.systemui.statusbar.notification.stack.GroupExpandingEvent$Companion",
                    false, loader);
            Class<?> collapse = Class.forName(
                    "com.android.systemui.statusbar.notification.stack.GroupCollapseEvent$Companion",
                    false, loader);
            sampleDirection("EXPAND", expand);
            sampleDirection("COLLAPSE", collapse);
            Log.i(MergeShadeModule.TAG, "GC complete");
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "GC unavailable", t);
        }
    }

    private static void sampleDirection(String direction, Class<?> companion) throws Exception {
        Method select = companion.getDeclaredMethod("getInterpolatorForIndex",
                int.class, int.class, android.util.Property.class);
        String[] names = {"ALPHA", "TRANSLATION_Y", "SCALE_X", "SCALE_Y", "TRANSLATION_Z"};
        android.util.Property<?, ?>[] props = {
                View.ALPHA, View.TRANSLATION_Y, View.SCALE_X, View.SCALE_Y, View.TRANSLATION_Z
        };
        for (int total = 1; total <= 8; total++) {
            for (int index = 0; index < total; index++) {
                for (int p = 0; p < props.length; p++) {
                    Object curve;
                    try {
                        curve = select.invoke(null, index, total, props[p]);
                    } catch (Throwable t) {
                        Log.w(MergeShadeModule.TAG, "GC select failed " + direction
                                + " index=" + index + " total=" + total + " prop=" + names[p], t);
                        continue;
                    }
                    if (curve == null) {
                        Log.i(MergeShadeModule.TAG, "GC event=" + direction + " total=" + total
                                + " index=" + index + " prop=" + names[p] + " null=1");
                        continue;
                    }
                    Class<?> type = curve.getClass();
                    float r = floatField(type, curve, "r");
                    float w = floatField(type, curve, "w");
                    float c2 = floatField(type, curve, "c2");
                    Method sample = type.getMethod("getInterpolation", float.class);
                    StringBuilder line = new StringBuilder(260);
                    line.append("GC event=").append(direction)
                            .append(" total=").append(total).append(" index=").append(index)
                            .append(" prop=").append(names[p])
                            .append(" r=").append(Integer.toHexString(Float.floatToRawIntBits(r)))
                            .append(" w=").append(Integer.toHexString(Float.floatToRawIntBits(w)))
                            .append(" c2=").append(Integer.toHexString(Float.floatToRawIntBits(c2)))
                            .append(" f=");
                    for (int i = 0; i < SAMPLE_T_BITS.length; i++) {
                        float t = Float.intBitsToFloat(SAMPLE_T_BITS[i]);
                        float result = (Float) sample.invoke(curve, t);
                        if (i > 0) line.append(',');
                        line.append(Integer.toHexString(Float.floatToRawIntBits(result)));
                    }
                    Log.i(MergeShadeModule.TAG, line.toString());
                }
            }
        }
    }

    private static float floatField(Class<?> type, Object target, String name) throws Exception {
        Field field = type.getField(name);
        return field.getFloat(target);
    }
}

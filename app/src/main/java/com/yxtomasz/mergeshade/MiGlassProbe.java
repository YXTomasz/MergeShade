package com.yxtomasz.mergeshade;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewParent;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Read-only capture of the 42-float MiGlass parameters passed by the original
 * notification center to its NotificationBackgroundView. It never calls or
 * mutates the glass effect; it only records the call arguments and geometry.
 *
 * <p>Deliberately does not log notification text. The key is only a correlation
 * handle for matching the same card across measurements.</p>
 */
final class MiGlassProbe {
    private static final Set<String> seenNonCardClasses = new HashSet<>();
    private static final WeakHashMap<View, String> trackedCards = new WeakHashMap<>();
    private static final WeakHashMap<View, String> lastGeometry = new WeakHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long SAMPLE_DURATION_MS = 300000L;
    private static final int MAX_SAMPLE_LINES = 6000;
    private static boolean sampling;
    private static long samplingUntil;
    private static int sampleLines;
    private static final Runnable SAMPLE_RUNNABLE = new Runnable() {
        @Override public void run() { sampleGeometry(); }
    };

    private MiGlassProbe() { }

    static void logSetGlass(View view, float[] params) {
        if (view == null) return;
        try {
            String cls = view.getClass().getName();
            if (!cls.contains("NotificationBackgroundView")) {
                synchronized (seenNonCardClasses) {
                    if (seenNonCardClasses.add(cls)) {
                        Log.i(MergeShadeModule.TAG, "MiGlass non-card call class=" + cls);
                    }
                }
                return;
            }
            View row = findNativeRow(view);
            if (row == null) return;
            String key = keyOf(row);
            trackedCards.put(view, key);
            StringBuilder out = new StringBuilder(512);
            out.append("MiGlass42 key=").append(key).append(' ').append(geometryFields(view, row))
                    .append(" paramCount=").append(params == null ? 0 : params.length).append(" params=");
            if (params != null) {
                for (int i = 0; i < params.length; i++) {
                    if (i > 0) out.append(',');
                    out.append(params[i]);
                }
            }
            Log.i(MergeShadeModule.TAG, out.toString());
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "MiGlass parameter probe failed", t);
        }
    }

    /** MiGlassCompat sets the SDF max size when material type 1 is applied. */
    static void logSdfMaxSize(View view, float width, float height) {
        try {
            View row = cardRow(view);
            if (row == null) return;
            String key = keyOf(row);
            trackedCards.put(view, key);
            Log.i(MergeShadeModule.TAG, "MiGlassSdf key=" + key
                    + " sdfW=" + width + " sdfH=" + height + ' ' + geometryFields(view, row));
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "MiGlass SDF probe failed", t);
        }
    }

    static void logBlurRadius(View view, int small, int big) {
        try {
            View row = cardRow(view);
            if (row == null) return;
            Log.i(MergeShadeModule.TAG, "MiGlassBlur key=" + keyOf(row)
                    + " small=" + small + " big=" + big + ' ' + geometryFields(view, row));
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "MiGlass blur probe failed", t);
        }
    }

    static void logMaterialType(int type, View view) {
        try {
            View row = cardRow(view);
            if (row == null) return;
            Log.i(MergeShadeModule.TAG, "MiGlassType key=" + keyOf(row)
                    + " type=" + type + ' ' + geometryFields(view, row));
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "MiGlass type probe failed", t);
        }
    }

    /** Arm a short, low-frequency geometry session (3 minutes, capped line count). */
    static void beginGeometrySampling() {
        long now = SystemClock.uptimeMillis();
        samplingUntil = Math.max(samplingUntil, now + SAMPLE_DURATION_MS);
        if (sampling) return;
        lastGeometry.clear();
        sampleLines = 0;
        sampling = true;
        MAIN.removeCallbacks(SAMPLE_RUNNABLE);
        MAIN.postDelayed(SAMPLE_RUNNABLE, 100L);
        Log.i(MergeShadeModule.TAG, "MiGlass geometry sampling start: cards=" + trackedCards.size());
    }

    private static void sampleGeometry() {
        if (!sampling) return;
        long now = SystemClock.uptimeMillis();
        if (now > samplingUntil || sampleLines >= MAX_SAMPLE_LINES) {
            sampling = false;
            Log.i(MergeShadeModule.TAG, "MiGlass geometry sampling end: lines=" + sampleLines);
            return;
        }
        try {
            ArrayList<Map.Entry<View, String>> cards = new ArrayList<>(trackedCards.entrySet());
            for (Map.Entry<View, String> entry : cards) {
                View view = entry.getKey();
                if (view == null || !view.isAttachedToWindow()) continue;
                View row = findNativeRow(view);
                if (row == null) continue;
                Rect visible = new Rect();
                if (!view.getGlobalVisibleRect(visible)) continue;
                String geometry = geometryFields(view, row);
                if (geometry.equals(lastGeometry.get(view))) continue;
                lastGeometry.put(view, geometry);
                Log.i(MergeShadeModule.TAG, "MiGlassGeom key=" + entry.getValue()
                        + ' ' + geometry);
                sampleLines++;
                if (sampleLines >= MAX_SAMPLE_LINES) {
                    sampling = false;
                    Log.i(MergeShadeModule.TAG, "MiGlass geometry sampling end: lines=" + sampleLines);
                    return;
                }
            }
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "MiGlass geometry sampling failed", t);
        }
        MAIN.postDelayed(SAMPLE_RUNNABLE, 100L);
    }

    private static boolean isCardBackground(View view) {
        return view != null && view.getClass().getName().contains("NotificationBackgroundView");
    }

    private static View cardRow(View view) {
        if (!isCardBackground(view)) return null;
        return findNativeRow(view);
    }

    private static String geometryFields(View view, View row) {
        int[] bgLoc = new int[2];
        int[] rowLoc = new int[2];
        view.getLocationOnScreen(bgLoc);
        row.getLocationOnScreen(rowLoc);
        Rect visible = new Rect();
        boolean hasVisible = view.getGlobalVisibleRect(visible);
        return "bgW=" + view.getWidth()
                + " bgH=" + view.getHeight()
                + " bgSX=" + view.getScaleX()
                + " bgSY=" + view.getScaleY()
                + " bgAlpha=" + view.getAlpha()
                + " bgVis=" + view.getVisibility()
                + " bgLeft=" + view.getLeft()
                + " bgTop=" + view.getTop()
                + " bgTx=" + view.getTranslationX()
                + " bgTy=" + view.getTranslationY()
                + " bgScreenX=" + bgLoc[0]
                + " bgScreenY=" + bgLoc[1]
                + " visible=" + (hasVisible
                        ? visible.left + "," + visible.top + "," + visible.right + "," + visible.bottom
                        : "none")
                + " rowW=" + row.getWidth()
                + " rowH=" + row.getHeight()
                + " rowSX=" + row.getScaleX()
                + " rowSY=" + row.getScaleY()
                + " rowAlpha=" + row.getAlpha()
                + " rowLeft=" + row.getLeft()
                + " rowTop=" + row.getTop()
                + " rowTx=" + row.getTranslationX()
                + " rowTy=" + row.getTranslationY()
                + " rowScreenX=" + rowLoc[0]
                + " rowScreenY=" + rowLoc[1]
                + " actualH=" + actualHeight(row);
    }

    private static View findNativeRow(View view) {
        ViewParent parent = view.getParent();
        for (int depth = 0; parent != null && depth < 12; depth++) {
            if (parent instanceof View) {
                View candidate = (View) parent;
                if (candidate.getClass().getName().endsWith("ExpandableNotificationRow")) {
                    return candidate;
                }
                parent = candidate.getParent();
            } else {
                break;
            }
        }
        return null;
    }

    private static String keyOf(View row) {
        try {
            Object entry = row.getClass().getMethod("getEntry").invoke(row);
            if (entry != null) {
                Object key = declaredField(entry, "key");
                if (key != null) return String.valueOf(key);
            }
        } catch (Throwable ignored) { }
        return "obj:" + Integer.toHexString(System.identityHashCode(row));
    }

    private static int actualHeight(View row) {
        try {
            Object value = row.getClass().getMethod("getActualHeight").invoke(row);
            return value instanceof Number ? ((Number) value).intValue() : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static Object declaredField(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) { }
        }
        return null;
    }
}

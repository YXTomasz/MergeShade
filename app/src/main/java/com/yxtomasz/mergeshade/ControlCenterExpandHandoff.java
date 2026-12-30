package com.yxtomasz.mergeshade;

import android.util.Log;
import android.view.View;

import java.lang.reflect.Method;

/**
 * Reflection-only bridge to the plugin's existing
 * {@code miui.systemui.controlcenter.windowview.ControlCenterExpandController}.
 *
 * <p>The MergeShade overlay is a sibling of the native control-center panel. Native panel touch
 * ownership is bypassed for touches in the overlay, so this bridge reuses the real controller
 * that is already attached to the current page for the bottom-up handoff and its MOVE / UP /
 * CANCEL lifecycle. It does not create a second expand controller or write an expand height.
 */
final class ControlCenterExpandHandoff {
    private static final String TAG = MergeShadeModule.TAG;
    private static final String CONTROLLER_CLASS =
            "miui.systemui.controlcenter.windowview.ControlCenterExpandController";

    private final Object controller;
    private final Method onExpandChange;
    private final Method onExpandFinish;
    private final Method getAppearance;
    private final Method getExpandHeight;
    private final Method getExpandThresh;
    private final Method getStretchHeight;
    private final Method getMaxVelocity;
    private final Object windowController;

    private ControlCenterExpandHandoff(Object controller, Method onExpandChange,
                                       Method onExpandFinish, Method getAppearance,
                                       Method getExpandHeight, Method getExpandThresh,
                                       Method getStretchHeight,
                                       Method getMaxVelocity, Object windowController) {
        this.controller = controller;
        this.onExpandChange = onExpandChange;
        this.onExpandFinish = onExpandFinish;
        this.getAppearance = getAppearance;
        this.getExpandHeight = getExpandHeight;
        this.getExpandThresh = getExpandThresh;
        this.getStretchHeight = getStretchHeight;
        this.getMaxVelocity = getMaxVelocity;
        this.windowController = windowController;
    }

    /** Resolve the controller from the live window view; returns null until the plugin is ready. */
    static ControlCenterExpandHandoff bindFromWindow(View windowView) {
        if (windowView == null) return null;
        try {
            Object windowController = windowView.getClass()
                    .getMethod("getWindowViewController").invoke(windowView);
            Object controller = windowController.getClass()
                    .getMethod("getExpandController").invoke(windowController);
            return fromController(controller, windowView);
        } catch (Throwable t) {
            Log.w(TAG, "bind ControlCenterExpandController from window failed: " + t);
            return null;
        }
    }

    /** Hook path: {@code notifyExpansionChanged} runs on the actual controller instance. */
    static ControlCenterExpandHandoff fromController(Object controller, View windowView) {
        if (controller == null || !CONTROLLER_CLASS.equals(controller.getClass().getName())) {
            return null;
        }
        try {
            Class<?> c = controller.getClass();
            Method change = c.getMethod("onExpandChange",
                    float.class, float.class, boolean.class);
            Method finish = c.getMethod("onExpandFinish", float.class);
            Method appearance = c.getMethod("getAppearance");
            Method height = c.getMethod("getExpandHeight");
            Method threshold = c.getMethod("getExpandThresh");
            Method stretch = c.getMethod("getStretchHeight");
            Method maxVelocity = null;
            Object windowController = null;
            if (windowView != null) {
                windowController = windowView.getClass()
                        .getMethod("getWindowViewController").invoke(windowView);
                maxVelocity = windowController.getClass().getMethod("getMaxVelocity");
            }
            return new ControlCenterExpandHandoff(controller, change, finish, appearance,
                    height, threshold, stretch, maxVelocity, windowController);
        } catch (Throwable t) {
            Log.w(TAG, "resolve ControlCenterExpandController methods failed: " + t);
            return null;
        }
    }

    boolean isAvailable() {
        return controller != null;
    }

    Object target() {
        return controller;
    }

    void change(float deltaY, float distanceFromDown, boolean finalChange) {
        invoke(onExpandChange, deltaY, distanceFromDown, finalChange);
    }

    void finish(float velocityY) {
        invoke(onExpandFinish, velocityY);
    }

    boolean appearance() {
        try {
            return (Boolean) getAppearance.invoke(controller);
        } catch (Throwable t) {
            Log.w(TAG, "read ControlCenter expand appearance failed: " + t);
            return false;
        }
    }

    float maxVelocity() {
        if (getMaxVelocity == null) return Float.MAX_VALUE;
        try {
            return ((Number) getMaxVelocity.invoke(windowController)).floatValue();
        } catch (Throwable t) {
            return Float.MAX_VALUE;
        }
    }

    /**
     * Native control-center stretch in px. The plugin returns
     * {@code SpreadRowsAnimator.getExpandValues()[0]}; the per-frame callback
     * {@code notifyStretchHeightChanged} is the authoritative live stream.
     * Reading the getter is a fallback for frames where a refresh races the
     * callback.
     */
    float stretch() {
        try {
            return ((Number) getStretchHeight.invoke(controller)).floatValue();
        } catch (Throwable t) {
            return 0f;
        }
    }

    /** Raw native expand height in px, not the clamped 0..1 expansion. */
    float expandHeight() {
        try {
            return ((Number) getExpandHeight.invoke(controller)).floatValue();
        } catch (Throwable t) {
            return 200f;
        }
    }

    String state() {
        try {
            return "appearance=" + getAppearance.invoke(controller)
                    + " expandHeight=" + getExpandHeight.invoke(controller)
                    + " threshold=" + getExpandThresh.invoke(controller)
                    + " stretch=" + getStretchHeight.invoke(controller);
        } catch (Throwable t) {
            return "state-unavailable";
        }
    }

    private void invoke(Method method, float first, float second, boolean last) {
        if (method == null) return;
        try {
            method.invoke(controller, first, second, last);
        } catch (Throwable t) {
            Log.w(TAG, "invoke " + method.getName() + " failed: " + t);
        }
    }

    private void invoke(Method method, float value) {
        if (method == null) return;
        try {
            method.invoke(controller, value);
        } catch (Throwable t) {
            Log.w(TAG, "invoke " + method.getName() + " failed: " + t);
        }
    }
}

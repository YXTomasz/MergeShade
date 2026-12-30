package com.yxtomasz.mergeshade;

import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import java.lang.reflect.Method;

/**
 * Forwards a horizontal empty/header gesture to the ControlCenter window's own touch hierarchy.
 *
 * <p>The overlay is a sibling view over the left part of ControlCenterWindowViewImpl. For a
 * horizontal gesture starting in an empty area (or the header band), the overlay replays the
 * buffered DOWN/pre-MOVEs/current MOVE into this native entry. The native hierarchy decides
 * whether it cancels an expand gesture and sets allowInterceptSwitchEvent (or invokes its own
 * switching path). MergeShade does not duplicate that decision and never calls a switch
 * controller directly. Vertical gestures do not use this bridge.
 */
final class ControlCenterWindowTouchBridge {
    private static final String TAG = MergeShadeModule.TAG;

    private final View windowView;
    private final Method handleExternalTouchEvent;
    private final Method getAllowInterceptSwitchEvent;

    private ControlCenterWindowTouchBridge(View windowView, Method handleExternalTouchEvent,
                                           Method getAllowInterceptSwitchEvent) {
        this.windowView = windowView;
        this.handleExternalTouchEvent = handleExternalTouchEvent;
        this.getAllowInterceptSwitchEvent = getAllowInterceptSwitchEvent;
    }

    static ControlCenterWindowTouchBridge bind(View windowView) {
        if (windowView == null) return null;
        try {
            Method handle = windowView.getClass()
                    .getMethod("handleExternalTouchEvent", MotionEvent.class);
            Method allow = windowView.getClass().getMethod("getAllowInterceptSwitchEvent");
            return new ControlCenterWindowTouchBridge(windowView, handle, allow);
        } catch (Throwable t) {
            Log.w(TAG, "bind ControlCenterWindow touch bridge failed: " + t);
            return null;
        }
    }

    boolean dispatch(MotionEvent event) {
        try {
            Object result = handleExternalTouchEvent.invoke(windowView, event);
            boolean handled = Boolean.TRUE.equals(result);
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                    || event.getActionMasked() == MotionEvent.ACTION_MOVE
                    || event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                TouchTrace.ev("CC_PANEL_FORWARD", "action="
                        + TouchTrace.actionName(event.getActionMasked())
                        + " handled=" + handled
                        + " allowSwitch=" + allowInterceptSwitch());
            }
            return handled;
        } catch (Throwable t) {
            Log.w(TAG, "forward to ControlCenter window failed: " + t);
            return false;
        }
    }

    private boolean allowInterceptSwitch() {
        try {
            return Boolean.TRUE.equals(getAllowInterceptSwitchEvent.invoke(windowView));
        } catch (Throwable t) {
            return false;
        }
    }
}

package com.yxtomasz.mergeshade;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.PowerManager;
import android.util.Log;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * Replicates the control-center expansion entry for status-bar gestures.
 *
 * <p>Native status-bar touches reach {@code MiuiShadeTouchHandlerImpl.handleExternalTouch},
 * which normally calls {@code ControlCenterEventHandlerImpl.handleExpandEvent}.
 * That path is gated by {@code ControlCenterControllerImpl.isPanelEnabled()},
 * which native turns off while a heads-up notification is pinned; it then falls
 * back to the native notification panel. The plugin's own expansion entry,
 * {@code ControlCenterContent.handleExpandTouchEvent(MotionEvent)}, does not
 * depend on that gate or on the heads-up touch helper.</p>
 *
 * <p>For status-bar-origin gestures only (source {@code status_bar}), when the
 * module's full-status-bar option is enabled, the screen is interactive and
 * the keyguard is not showing, this hook forwards the whole DOWN/MOVE/UP/CANCEL
 * stream directly to the control-center content. It does not hook any
 * HeadsUp class or the native startExpandMotion path, so the heads-up
 * notification's own gesture handling stays untouched.</p>
 */
final class StatusBarControlCenterEntry {
    private static final String TAG = "MergeShade";
    private static final String CC_HANDLER =
            "com.miui.systemui.controlcenter.container.ControlCenterEventHandlerImpl";
    private static final String CC_CONTENT_CONTROLLER =
            "com.miui.systemui.controlcenter.container.ControlCenterContentController";
    private static final String MIUI_TOUCH_HANDLER =
            "com.miui.systemui.shade.MiuiShadeTouchHandlerImpl";
    private static final String NPVC_INJECTOR =
            "com.android.systemui.shade.NotificationPanelViewControllerInjector";
    private static final String HEADS_UP_MANAGER =
            "com.android.systemui.statusbar.notification.headsup.HeadsUpManager";

    private static boolean installed;
    private static Field fContentController;
    private static Field fHandlerContext;
    private static Field fTouchHandlerCcHandler;
    private static Field fTouchHandlerNotificationInjector;
    private static Field fContent;
    private static Field fHeadsUpManager;
    private static Method mUnpinAll;
    private static WeakReference<Object> contentRef;
    private static Class<?> contentClass;
    private static Method mHandleExpandTouch;
    private static boolean routeLogged;
    private static boolean missingContentLogged;
    private static boolean feedFailureLogged;
    private static Boolean fullStatusBarCache;
    private static boolean unpinLogged;
    private static boolean unpinFailureLogged;
    private static int touchSlop;

    /** Main-thread state for one status-bar gesture. */
    private static boolean routing;
    private static float downRawY;
    private static boolean headsUpUnpinned;

    private StatusBarControlCenterEntry() {}

    /** Pure policy used by the hook and by unit tests. */
    static boolean shouldRoute(String source, boolean fullStatusBar,
            boolean keyguardLocked, boolean interactive) {
        return "status_bar".equals(source)
                && fullStatusBar
                && !keyguardLocked
                && interactive;
    }

    static void install(XposedModule module, ClassLoader cl) {
        if (installed) return;
        installed = true;
        try {
            Class<?> handlerCls = Class.forName(CC_HANDLER, false, cl);
            fContentController = declareField(handlerCls, "contentController");
            fHandlerContext = declareField(handlerCls, "context");

            Class<?> contentControllerCls = Class.forName(CC_CONTENT_CONTROLLER, false, cl);
            fContent = declareField(contentControllerCls, "content");

            Class<?> touchCls = Class.forName(MIUI_TOUCH_HANDLER, false, cl);
            fTouchHandlerCcHandler = declareField(touchCls, "controlCenterEventHandlerImpl");
            fTouchHandlerNotificationInjector = declareField(touchCls, "notificationTouchHandler");

            Class<?> injectorCls = Class.forName(NPVC_INJECTOR, false, cl);
            fHeadsUpManager = declareField(injectorCls, "headsUpManager");

            Method external = null;
            for (Method m : touchCls.getDeclaredMethods()) {
                Class<?>[] params = m.getParameterTypes();
                if ("handleExternalTouch".equals(m.getName()) && params.length == 3
                        && params[0] == MotionEvent.class && params[1] == String.class) {
                    external = m;
                    break;
                }
            }
            if (external == null) throw new NoSuchMethodException("handleExternalTouch");
            external.setAccessible(true);
            module.hook(external).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        MotionEvent ev = (MotionEvent) chain.getArgs().get(0);
                        String source = (String) chain.getArgs().get(1);
                        if (ev == null) return chain.proceed();
                        int action = ev.getActionMasked();
                        Object touchHandler = chain.getThisObject();
                        if (!routing) {
                            if (action != MotionEvent.ACTION_DOWN) return chain.proceed();
                            Object handler = getField(fTouchHandlerCcHandler, touchHandler);
                            Context ctx = contextOf(handler);
                            if (ctx == null) return chain.proceed();
                            if (!shouldRoute(source, fullStatusBarEnabled(ctx),
                                    keyguardLocked(ctx), interactive(ctx))) {
                                return chain.proceed();
                            }
                            Object content = contentOf(handler);
                            if (content == null) {
                                if (!missingContentLogged) {
                                    missingContentLogged = true;
                                    Log.w(TAG, "status-bar control-center entry: content unavailable");
                                }
                                return chain.proceed();
                            }
                            if (touchSlop <= 0) {
                                touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
                            }
                            downRawY = ev.getRawY();
                            headsUpUnpinned = false;
                            routing = true;
                            feed(content, ev);
                            if (!routeLogged) {
                                routeLogged = true;
                                Log.i(TAG, "status-bar control-center entry: direct expand touch event");
                            }
                            return true;
                        }
                        Object handler = getField(fTouchHandlerCcHandler, touchHandler);
                        Object content = contentOf(handler);
                        if (content == null) {
                            routing = false;
                            return true;
                        }
                        if (action == MotionEvent.ACTION_MOVE && !headsUpUnpinned) {
                            if (ev.getRawY() - downRawY > touchSlop) {
                                unpinHeadsUp(touchHandler);
                                headsUpUnpinned = true;
                            }
                        }
                        feed(content, ev);
                        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                            routing = false;
                        }
                        return true;
                    });
            Log.i(TAG, "status-bar control-center entry hooks installed");
        } catch (Throwable t) {
            Log.w(TAG, "status-bar control-center entry hooks unavailable", t);
        }
    }

    private static void feed(Object content, MotionEvent ev) {
        try {
            Method method = handleExpandMethod(content);
            if (method == null) {
                if (!feedFailureLogged) {
                    feedFailureLogged = true;
                    Log.w(TAG, "status-bar control-center entry: handleExpandTouchEvent missing");
                }
                return;
            }
            method.invoke(content, ev);
        } catch (Throwable t) {
            if (!feedFailureLogged) {
                feedFailureLogged = true;
                Log.w(TAG, "status-bar control-center entry: forward failed", t);
            }
        }
    }

    private static Method handleExpandMethod(Object content) throws Exception {
        Class<?> cls = content.getClass();
        if (mHandleExpandTouch != null && contentClass == cls) return mHandleExpandTouch;
        Method found = findMethod(cls, "handleExpandTouchEvent", MotionEvent.class);
        if (found != null) {
            found.setAccessible(true);
            mHandleExpandTouch = found;
            contentClass = cls;
        }
        return found;
    }

    private static Method findMethod(Class<?> cls, String name, Class<?> param) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0] == param) {
                    return m;
                }
            }
        }
        for (Class<?> i : cls.getInterfaces()) {
            Method m = findMethod(i, name, param);
            if (m != null) return m;
        }
        return null;
    }

    private static Method findZeroArg(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == 0) {
                    return m;
                }
            }
        }
        for (Class<?> i : cls.getInterfaces()) {
            Method m = findZeroArg(i, name);
            if (m != null) return m;
        }
        return null;
    }

    private static void unpinHeadsUp(Object touchHandler) {
        try {
            Object injector = getField(fTouchHandlerNotificationInjector, touchHandler);
            Object manager = getField(fHeadsUpManager, injector);
            if (manager == null) return;
            if (mUnpinAll == null) {
                mUnpinAll = findZeroArg(manager.getClass(), "unpinAll");
                if (mUnpinAll != null) mUnpinAll.setAccessible(true);
            }
            if (mUnpinAll == null) {
                if (!unpinFailureLogged) {
                    unpinFailureLogged = true;
                    Log.w(TAG, "status-bar control-center entry: unpinAll missing on "
                            + manager.getClass().getName());
                }
                return;
            }
            mUnpinAll.invoke(manager);
            if (!unpinLogged) {
                unpinLogged = true;
                Log.i(TAG, "status-bar control-center entry: unpin heads-up on downward pull");
            }
        } catch (Throwable t) {
            if (!unpinFailureLogged) {
                unpinFailureLogged = true;
                Log.w(TAG, "status-bar control-center entry: unpin heads-up failed", t);
            }
        }
    }

    private static Object contentOf(Object handler) {
        if (handler == null) return null;
        Object cached = contentRef == null ? null : contentRef.get();
        if (cached != null) return cached;
        try {
            Object controller = getField(fContentController, handler);
            if (controller == null) return null;
            Object content = getField(fContent, controller);
            if (content != null) contentRef = new WeakReference<>(content);
            return content;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Context contextOf(Object handler) {
        if (handler == null) return null;
        try {
            Object c = getField(fHandlerContext, handler);
            return c instanceof Context ? (Context) c : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean keyguardLocked(Context ctx) {
        KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isKeyguardLocked();
    }

    private static boolean interactive(Context ctx) {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    private static boolean fullStatusBarEnabled(Context ctx) {
        Boolean cached = fullStatusBarCache;
        if (cached != null) return cached;
        try {
            if (OverlayController.get().isFullStatusBarControlCenter()) {
                fullStatusBarCache = Boolean.TRUE;
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            org.json.JSONObject cfg = ConfigBridge.fetch(ctx);
            boolean value = cfg != null && cfg.optBoolean(
                    ConfigStore.KEY_CONTROL_CENTER_FULL_STATUSBAR, false);
            fullStatusBarCache = value;
            Log.i(TAG, "status-bar control-center entry config fullStatusBar=" + value);
            return value;
        } catch (Throwable t) {
            Log.w(TAG, "status-bar control-center entry config read failed", t);
            return false;
        }
    }

    private static Object getField(Field field, Object target) {
        try {
            return field == null ? null : field.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field declareField(Class<?> cls, String name) throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}

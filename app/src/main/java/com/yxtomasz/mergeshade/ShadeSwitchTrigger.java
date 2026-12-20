package com.yxtomasz.mergeshade;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 捕获原生 ShadeSwitchControllerImpl，供通知列表空白区域的“向右滑”直接调用系统已有的
 * 控制中心 → 原生通知中心切换。调用的是完整原生切换流程，不模拟触摸、不操作页面位移。
 */
final class ShadeSwitchTrigger {
    private static final String TAG = MergeShadeModule.TAG;
    private static final Object LOCK = new Object();
    private static boolean installed;
    private static Object controller;
    private static Method switchToNotification;

    private ShadeSwitchTrigger() {
    }

    static void install(XposedModule module, ClassLoader cl) {
        if (installed) return;
        try {
            Class<?> cls = Class.forName("com.miui.systemui.shade.ShadeSwitchControllerImpl",
                    false, cl);
            Method method = cls.getDeclaredMethod("switchToNotification");
            method.setAccessible(true);
            Constructor<?>[] constructors = cls.getDeclaredConstructors();
            for (Constructor<?> ctor : constructors) {
                module.hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            synchronized (LOCK) {
                                controller = chain.getThisObject();
                                switchToNotification = method;
                            }
                            Log.i(TAG, "ShadeSwitchController captured");
                            return result;
                        });
            }
            installed = true;
            Log.i(TAG, "shade switch hooks installed, ctorCount=" + constructors.length);
        } catch (Throwable t) {
            Log.e(TAG, "install shade switch hooks failed", t);
        }
    }

    /** 必须从主线程调用。返回是否成功发起原生切换。 */
    static boolean switchToNativeNotificationCenter() {
        Object target;
        Method method;
        synchronized (LOCK) {
            target = controller;
            method = switchToNotification;
        }
        if (target == null || method == null) {
            Log.w(TAG, "switch to notification unavailable: controller not captured");
            return false;
        }
        try {
            method.invoke(target);
            Log.i(TAG, "switch to native notification center requested");
            return true;
        } catch (InvocationTargetException e) {
            Log.e(TAG, "switch to notification failed", e.getCause() != null ? e.getCause() : e);
        } catch (Throwable t) {
            Log.e(TAG, "switch to notification failed", t);
        }
        return false;
    }
}

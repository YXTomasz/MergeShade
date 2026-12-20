package com.yxtomasz.mergeshade;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 给原生顶部渐变裁剪增加第二个布尔门控源，不另造模糊节点，也不改原生滚动状态。
 *
 * 原生 ShadeHeaderClipController 的 clipEnabled 会调用 FloatFlowAnimator.update(0/1)。
 * 这里只拦截该 controller 自己的 animator：原生目标为 1 时照常执行；原生目标为 0 而通知列
 * 需要顶部裁剪时，阻止这次关闭。通知列不再需要裁剪后，再用原生上次的更新参数把动画目标交还。
 */
final class HeaderClipTrigger {
    private static final String TAG = MergeShadeModule.TAG;

    private static final Object LOCK = new Object();
    private static final ThreadLocal<Boolean> SELF_UPDATE = new ThreadLocal<>();

    private static boolean systemHooksInstalled;
    private static boolean pluginHooksInstalled;

    /** ShadeHeaderClipController.clipAnimator；只处理这一个实例。 */
    private static Object targetAnimator;
    private static Method animatorUpdate;

    /** 最近一次原生对目标 animator 的输入。 */
    private static boolean haveNativeUpdate;
    private static boolean nativeTarget;
    private static Object nativeConfig;
    private static boolean appliedTarget;

    /** MergeShade 自己的门控：列表触发 + 当前确实允许顶部裁剪（主面板）。 */
    private static boolean notificationRequested;
    private static boolean mainPanelAllowed = true;

    private static boolean loggedOnce;
    private static boolean loggedRequest;
    private static boolean loggedAllowed;
    private static boolean loggedNative;
    private static boolean loggedEffective;

    private HeaderClipTrigger() {
    }

    // ---------------------------------------------------------------- SystemUI 侧

    static void installSystemHooks(XposedModule module, ClassLoader cl) {
        if (systemHooksInstalled) return;
        try {
            Class<?> animatorClass = Class.forName("com.miui.systemui.util.FloatFlowAnimator", false, cl);
            Method update = null;
            for (Method m : animatorClass.getDeclaredMethods()) {
                Class<?>[] params = m.getParameterTypes();
                if ("update".equals(m.getName()) && params.length == 3
                        && params[0] == float.class && params[2] == boolean.class) {
                    update = m;
                    break;
                }
            }
            if (update == null) throw new NoSuchMethodException("FloatFlowAnimator.update");
            update.setAccessible(true);
            animatorUpdate = update;
            module.hook(update).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(HeaderClipTrigger::onAnimatorUpdate);

            Class<?> controllerClass = Class.forName(
                    "com.miui.systemui.shade.header.ShadeHeaderClipController", false, cl);
            Field animatorField = controllerClass.getDeclaredField("clipAnimator");
            animatorField.setAccessible(true);
            Constructor<?>[] constructors = controllerClass.getDeclaredConstructors();
            for (Constructor<?> ctor : constructors) {
                module.hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            try {
                                onControllerCreated(animatorField.get(chain.getThisObject()));
                            } catch (Throwable t) {
                                Log.e(TAG, "capture clipAnimator failed", t);
                            }
                            return result;
                        });
            }
            systemHooksInstalled = true;
            Log.i(TAG, "header clip system hooks installed, ctorCount=" + constructors.length);
        } catch (Throwable t) {
            Log.e(TAG, "install header clip system hooks failed", t);
        }
    }

    private static void onControllerCreated(Object animator) {
        synchronized (LOCK) {
            targetAnimator = animator;
            haveNativeUpdate = false;
            nativeTarget = false;
            nativeConfig = null;
            appliedTarget = false;
        }
        Log.i(TAG, "header clip animator captured: " + (animator == null ? "null" : animator.getClass().getName()));
    }

    /**
     * 插件侧：一条只读旁路，用来知道原生此刻是否允许主面板顶部裁剪。
     * updateClipHeader(boolean) 的参数是 inMainPanel。把结果留给渲染控制器做补充门控，
     * 不写回插件的 clipHeader，也不影响亮度滑块等其他读取者。
     */
    static void installPluginHooks(XposedModule module, ClassLoader pluginLoader) {
        if (pluginHooksInstalled) return;
        try {
            Class<?> cls = Class.forName(
                    "miui.systemui.controlcenter.windowview.ControlCenterWindowViewController",
                    false, pluginLoader);
            Method target = null;
            try {
                target = cls.getDeclaredMethod("updateClipHeader", boolean.class);
            } catch (NoSuchMethodException e) {
                // 仅作为版本差异的兜底：较旧版本的 updateClip 入口同样带 inMainPanel。
                target = cls.getDeclaredMethod("updateClip", boolean.class);
            }
            module.hook(target).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            setMainPanelAllowed((Boolean) chain.getArg(0));
                        } catch (Throwable t) {
                            Log.w(TAG, "record inMainPanel failed", t);
                        }
                        return chain.proceed();
                    });
            pluginHooksInstalled = true;
            Log.i(TAG, "header clip main-panel gate hooked: " + target.getName());
        } catch (Throwable t) {
            Log.e(TAG, "install header clip plugin hooks failed", t);
        }
    }

    // ---------------------------------------------------------------- 组合门控

    /** 通知列表的原始门控（只表达列表状态；展开态、主面板资格由调用方合并）。 */
    static void setNotificationRequest(boolean requested) {
        boolean changed;
        synchronized (LOCK) {
            changed = notificationRequested != requested;
            notificationRequested = requested;
        }
        if (changed) {
            refresh("notification=" + requested);
        }
    }

    static void setMainPanelAllowed(boolean allowed) {
        boolean changed;
        synchronized (LOCK) {
            changed = mainPanelAllowed != allowed;
            mainPanelAllowed = allowed;
        }
        if (changed) {
            refresh("mainPanel=" + allowed);
        }
    }

    private static boolean supplementWantedLocked() {
        return notificationRequested && mainPanelAllowed;
    }

    private static boolean effectiveWantedLocked() {
        return nativeTarget || supplementWantedLocked();
    }

    /**
     * 拦截原生对 ShadeHeaderClipController.clipAnimator 的更新。
     * 仅额外处理“原生想关、通知列表仍想开”的组合；其他情况完全透传。
     */
    private static Object onAnimatorUpdate(XposedInterface.Chain chain) throws Throwable {
        if (BYPASS_SELF_UPDATE()) return chain.proceed();

        Object self = chain.getThisObject();
        synchronized (LOCK) {
            if (self != targetAnimator) return chain.proceed();

            boolean wanted = ((Number) chain.getArg(0)).floatValue() > 0.5f;
            Object config = chain.getArg(1);
            nativeTarget = wanted;
            nativeConfig = config;
            haveNativeUpdate = true;

            boolean effective = effectiveWantedLocked();
            if (effective == wanted) {
                appliedTarget = effective;
                // 只有 MergeShade 参与时才记录；右侧原生单独滚动时保持零额外日志，
                // 避免在原生模糊切换的那一帧引入不必要的主线程开销。
                if (notificationRequested) logStateLocked("native update");
                return chain.proceed();
            }

            // native wanted 0 but our notification list still needs the clip.
            if (appliedTarget) {
                // Already at 1: swallow the native 0 update so the running spring is not restarted.
                return null;
            }
            appliedTarget = true;
            // 此刻是我们的补充门控在维持 1，面板处于可见态；用与原生可见更新相同的路径。
            return chain.proceed(new Object[]{Float.valueOf(1f), config, Boolean.TRUE});
        }
    }

    private static boolean BYPASS_SELF_UPDATE() {
        return SELF_UPDATE.get() != null;
    }

    /** 通知请求或原生允许状态变化时，若组合目标变了，用原生上次的参数单独驱动同一个 animator。 */
    private static void refresh(String reason) {
        synchronized (LOCK) {
            boolean effective = effectiveWantedLocked();
            logStateLocked(reason);
            if (targetAnimator == null || animatorUpdate == null || !haveNativeUpdate) return;
            if (effective == appliedTarget) return;

            boolean previous = appliedTarget;
            appliedTarget = effective;
            // 补充驱动只发生在 MergeShade 面板可见并展开时。原生在可见态传入 force=true，
            // 走 folme.to(...) 渐变；隐藏/启动时那次 update 的 force=false 是旧状态，
            // 不能复用到下一次可见触发，否则会落到 folme.setTo(...) 瞬间生效。
            SELF_UPDATE.set(Boolean.TRUE);
            try {
                animatorUpdate.invoke(targetAnimator,
                        Float.valueOf(effective ? 1f : 0f), nativeConfig, Boolean.TRUE);
                Log.i(TAG, "header clip supplemented: target=" + (effective ? 1 : 0)
                        + " native=" + (nativeTarget ? 1 : 0) + " request=" + notificationRequested
                        + " allowed=" + mainPanelAllowed + " reason=" + reason);
            } catch (InvocationTargetException e) {
                appliedTarget = previous;
                Log.e(TAG, "drive native clipAnimator failed", e.getCause() != null ? e.getCause() : e);
            } catch (Throwable t) {
                appliedTarget = previous;
                Log.e(TAG, "drive native clipAnimator failed", t);
            } finally {
                SELF_UPDATE.remove();
            }
        }
    }

    /** 用原生更新与请求状态做轻量去重日志，排查时不需要逐帧输出。 */
    private static void logStateLocked(String reason) {
        boolean effective = effectiveWantedLocked();
        if (!loggedOnce || loggedRequest != notificationRequested || loggedAllowed != mainPanelAllowed
                || loggedNative != nativeTarget || loggedEffective != effective) {
            loggedOnce = true;
            loggedRequest = notificationRequested;
            loggedAllowed = mainPanelAllowed;
            loggedNative = nativeTarget;
            loggedEffective = effective;
            Log.i(TAG, "header clip state native=" + (nativeTarget ? 1 : 0)
                    + " request=" + notificationRequested + " allowed=" + mainPanelAllowed
                    + " effective=" + (effective ? 1 : 0) + " reason=" + reason);
        }
    }
}

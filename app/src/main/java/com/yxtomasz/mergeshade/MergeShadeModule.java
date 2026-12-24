package com.yxtomasz.mergeshade;

import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 合并通知栏（MergeShade）入口。
 *
 * 作用域：com.android.systemui。
 * 1) 在 SystemUI 侧 Hook MiuiNotificationListener，拿到系统通知监听器实例（数据源 + 取消/点击能力）；
 * 2) 监视 BaseDexClassLoader，捕获 miui.systemui.plugin 插件的 ClassLoader；
 * 3) 在插件的 ControlCenterWindowViewImpl.onAttachedToWindow 时，把通知列表容器挂进控制中心页左侧。
 */
public class MergeShadeModule extends XposedModule {
    public static final String TAG = "MergeShade";

    private static final String SYSTEMUI_PKG = "com.android.systemui";
    private static final String PLUGIN_DEX_HINT = "MIUISystemUIPlugin";
    private static final String PLUGIN_VIEW_CLASS =
            "miui.systemui.controlcenter.windowview.ControlCenterWindowViewImpl";
    private static final String SYSTEM_LISTENER_CLASS =
            "com.android.systemui.statusbar.notification.MiuiNotificationListener";

    private volatile ClassLoader pluginLoader;

    /** 插件 ClassLoader（miuix.animation 等库类在这里；null = 插件还没加载） */
    static ClassLoader pluginLoader() {
        return pluginLoaderRef;
    }
    private static volatile ClassLoader pluginLoaderRef;
    private static volatile ClassLoader systemUiLoaderRef;

    /** SystemUI 本体 ClassLoader（MiGlassCompat 等系统类在这里，不是插件 loader）。 */
    static ClassLoader systemUiLoader() {
        return systemUiLoaderRef;
    }
    private volatile boolean systemHooksInstalled;
    private volatile boolean pluginHooksInstalled;
    private volatile boolean fullStatusBarHotZoneLogged;
    private volatile boolean phantomRemovedLogged;

    @Override
    public void onPackageReady(PackageReadyParam param) {
        try {
            if (!SYSTEMUI_PKG.equals(param.getPackageName())) return;
            Log.i(TAG, "onPackageReady " + param.getPackageName()
                    + " api=" + getApiVersion()
                    + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
            installSystemHooks(param.getClassLoader());
            watchPluginLoader();
        } catch (Throwable t) {
            Log.e(TAG, "onPackageReady failed", t);
        }
    }

    // ---------------------------------------------------------------- SystemUI side

    private void installSystemHooks(ClassLoader cl) {
        if (systemHooksInstalled) return;
        systemHooksInstalled = true;
        systemUiLoaderRef = cl;
        installNativeListHook(cl);
        installNativeGroupHooks(cl);
        try {
            Class<?> listenerCls = Class.forName(SYSTEM_LISTENER_CLASS, false, cl);
            hookListener(listenerCls, "onListenerConnected");
            hookListener(listenerCls, "onNotificationPosted",
                    StatusBarNotification.class, NotificationListenerService.RankingMap.class);
            hookListener(listenerCls, "onNotificationRemoved",
                    StatusBarNotification.class, NotificationListenerService.RankingMap.class, int.class);
            hookListener(listenerCls, "onNotificationRankingUpdate",
                    NotificationListenerService.RankingMap.class);
            Log.i(TAG, "system hooks installed: " + SYSTEM_LISTENER_CLASS);
        } catch (Throwable t) {
            Log.e(TAG, "installSystemHooks failed", t);
        }
        // 顶部渐变裁剪触发器：捕获原生 ShadeHeaderClipController 的 clipAnimator，
        // 让通知列表也能复用它的门控，而不是新建第二个渐变节点。
        HeaderClipTrigger.installSystemHooks(this, cl);
        // 捕获原生控制中心/通知中心切换控制器，供通知列表空白区域右滑调用。
        ShadeSwitchTrigger.install(this, cl);
        // 状态栏下滑路由：ControlCenterEventHandlerImpl.handleExpandEvent 用 getCtrlHotZoneShare()
        // 决定 ACTION_DOWN 的 x 是否落在控制中心热区（平板原生只有右侧 25%）。开启用户配置后
        // 把热区份额临时返回 1.0，原生后续的跟手展开、通知层跟随都沿用同一事件链，不伪造触摸。
        try {
            Class<?> ccEventCls = Class.forName(
                    "com.miui.systemui.controlcenter.container.ControlCenterEventHandlerImpl",
                    false, cl);
            Method hotZoneShare = ccEventCls.getDeclaredMethod("getCtrlHotZoneShare");
            hook(hotZoneShare).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object original = chain.proceed();
                try {
                    if (OverlayController.get().isFullStatusBarControlCenter()) {
                        if (!fullStatusBarHotZoneLogged) {
                            fullStatusBarHotZoneLogged = true;
                            Log.i(TAG, "full status bar control-center hot zone active (share=1.0)");
                        }
                        return 1.0f;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "full status bar hot zone check failed", t);
                }
                return original;
            });
            Log.i(TAG, "status-bar control-center hot-zone hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "status-bar control-center hot-zone hook not available", t);
        }
        installMiGlassProbe(cl);
        installGroupMotionTraceProbe(cl);
        GroupCurveProbe.runOnce(cl);
    }

    /**
     * Temporary read-only research trace. Every callback gates itself on a real
     * native group animation event; callbacks only observe or log metadata.
     */
    private void installGroupMotionTraceProbe(ClassLoader cl) {
        try {
            Class<?> entryAdapter = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.EntryAdapter",
                    false, cl);
            Class<?> groupManager = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.render.GroupExpansionManagerImpl",
                    false, cl);
            Method setExpanded = groupManager.getDeclaredMethod("setGroupExpanded",
                    entryAdapter, boolean.class);
            hook(setExpanded).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            GroupTraceProbe.onGroupExpansionRequest(chain.getArgs().get(0),
                                    Boolean.TRUE.equals(chain.getArgs().get(1)));
                        } catch (Throwable t) { Log.w(TAG, "GT manager hook failed", t); }
                        return chain.proceed();
                    });

            Class<?> injector = Class.forName(
                    "com.android.systemui.statusbar.notification.stack.StackStateAnimatorInjector",
                    false, cl);
            Method start = injector.getDeclaredMethod("startAnimationForEvents",
                    java.util.ArrayList.class, long.class);
            hook(start).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            GroupTraceProbe.onEvents(chain.getArgs().get(0),
                                    ((Number) chain.getArgs().get(1)).longValue());
                        }
                        catch (Throwable t) { Log.w(TAG, "GT events hook failed", t); }
                        return chain.proceed();
                    });

            Class<?> contentView = Class.forName(
                    "com.android.systemui.statusbar.notification.row.NotificationContentView",
                    false, cl);
            Method selectLayout = contentView.getDeclaredMethod("selectLayout",
                    boolean.class, boolean.class);
            hook(selectLayout).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            GroupTraceProbe.onSelectLayoutEnter(chain.getThisObject(),
                                    Boolean.TRUE.equals(chain.getArgs().get(0)),
                                    Boolean.TRUE.equals(chain.getArgs().get(1)));
                        } catch (Throwable t) { Log.w(TAG, "GT select enter hook failed", t); }
                        Object result = chain.proceed();
                        try {
                            GroupTraceProbe.onSelectLayoutExit(chain.getThisObject(),
                                    Boolean.TRUE.equals(chain.getArgs().get(0)),
                                    Boolean.TRUE.equals(chain.getArgs().get(1)));
                        } catch (Throwable t) { Log.w(TAG, "GT select exit hook failed", t); }
                        return result;
                    });

            Class<?> animatorProperties = Class.forName(
                    "com.android.systemui.statusbar.notification.stack.StackStateAnimator$1",
                    false, cl);
            Method custom = animatorProperties.getDeclaredMethod("getCustomInterpolator",
                    View.class, android.util.Property.class);
            hook(custom).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            GroupTraceProbe.onCustomInterpolator(chain.getThisObject(),
                                    (View) chain.getArgs().get(0),
                                    chain.getArgs().get(1), result);
                        } catch (Throwable t) { Log.w(TAG, "GT interp hook failed", t); }
                        return result;
                    });

            Class<?> stackAnimator = Class.forName(
                    "com.android.systemui.statusbar.notification.stack.StackStateAnimator",
                    false, cl);
            Class<?> expandable = Class.forName(
                    "com.android.systemui.statusbar.notification.row.ExpandableView", false, cl);
            Class<?> viewState = Class.forName(
                    "com.android.systemui.statusbar.notification.stack.ViewState", false, cl);
            Class<?> expandableState = Class.forName(
                    "com.android.systemui.statusbar.notification.stack.ExpandableViewState",
                    false, cl);
            Class<?> animationProperties = Class.forName(
                    "com.android.systemui.statusbar.notification.stack.AnimationProperties",
                    false, cl);
            Method init = stackAnimator.getDeclaredMethod("initAnimationProperties",
                    expandable, expandableState, int.class);
            hook(init).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            GroupTraceProbe.onInitProperties(chain.getThisObject(),
                                    (View) chain.getArgs().get(0),
                                    chain.getArgs().get(1),
                                    ((Number) chain.getArgs().get(2)).intValue());
                        } catch (Throwable t) { Log.w(TAG, "GT init hook failed", t); }
                        return result;
                    });

            Method animateTo = expandableState.getDeclaredMethod("animateTo",
                    View.class, animationProperties);
            hook(animateTo).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            GroupTraceProbe.onAnimateTo(chain.getThisObject(),
                                    (View) chain.getArgs().get(0), chain.getArgs().get(1));
                        } catch (Throwable t) { Log.w(TAG, "GT animateTo hook failed", t); }
                        return chain.proceed();
                    });

            Class<?> propertyAnimator = Class.forName(
                    "com.android.systemui.statusbar.notification.PropertyAnimator", false, cl);
            Class<?> animProperty = Class.forName(
                    "com.android.systemui.statusbar.notification.AnimatableProperty", false, cl);
            Method propertyStart = propertyAnimator.getDeclaredMethod("startAnimation",
                    View.class, animProperty, float.class, animationProperties);
            hook(propertyStart).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            GroupTraceProbe.onPropertyStart(chain.getArgs().get(0),
                                    chain.getArgs().get(1),
                                    ((Number) chain.getArgs().get(2)).floatValue(),
                                    chain.getArgs().get(3));
                        } catch (Throwable t) { Log.w(TAG, "GT property hook failed", t); }
                        return chain.proceed();
                    });

            String[][] viewStateMethods = {
                    {"startAlphaAnimation", "alpha"},
                    {"startXTranslationAnimation", "translationX"},
                    {"startYTranslationAnimation", "translationY"},
                    {"startZTranslationAnimation", "translationZ"}
            };
            for (String[] entry : viewStateMethods) {
                Method m = viewState.getDeclaredMethod(entry[0], View.class, animationProperties);
                final String property = entry[1];
                hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            try {
                                GroupTraceProbe.onViewStateAnimation(property,
                                        chain.getThisObject(), (View) chain.getArgs().get(0),
                                        chain.getArgs().get(1));
                            } catch (Throwable t) { Log.w(TAG, "GT ViewState hook failed", t); }
                            return result;
                        });
            }

            Class<?> transform = Class.forName(
                    "com.android.systemui.statusbar.notification.TransformState", false, cl);
            Method from = transform.getDeclaredMethod("transformViewFrom", transform, float.class);
            hook(from).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            GroupTraceProbe.onTransformFrom(chain.getThisObject(),
                                    chain.getArgs().get(0),
                                    ((Number) chain.getArgs().get(1)).floatValue());
                        } catch (Throwable t) { Log.w(TAG, "GT TXFROM hook failed", t); }
                        return chain.proceed();
                    });
            Method to = transform.getDeclaredMethod("transformViewTo", transform, float.class);
            hook(to).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            GroupTraceProbe.onTransformTo(chain.getThisObject(),
                                    chain.getArgs().get(0),
                                    ((Number) chain.getArgs().get(1)).floatValue(), result);
                        } catch (Throwable t) { Log.w(TAG, "GT TXTO hook failed", t); }
                        return result;
                    });
            Log.i(TAG, "group motion trace probe installed");
        } catch (Throwable t) {
            Log.w(TAG, "group motion trace probe unavailable", t);
        }
    }

    private void installMiGlassProbe(ClassLoader cl) {
        try {
            Class<?> glassCompat = Class.forName(
                    "com.miui.systemui.util.MiGlassCompat", false, cl);
            Method setGlass = glassCompat.getDeclaredMethod(
                    "setMiGlassCompat", View.class, float[].class);
            hook(setGlass).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            MiGlassProbe.logSetGlass((View) chain.getArgs().get(0),
                                    (float[]) chain.getArgs().get(1));
                        } catch (Throwable t) {
                            Log.w(TAG, "MiGlass parameter probe failed", t);
                        }
                        return result;
                    });
            try {
                Method setSdf = glassCompat.getDeclaredMethod(
                        "setMiGlassSdfMaxSizeCompat", View.class, float.class, float.class);
                hook(setSdf).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            try {
                                MiGlassProbe.logSdfMaxSize((View) chain.getArgs().get(0),
                                        ((Number) chain.getArgs().get(1)).floatValue(),
                                        ((Number) chain.getArgs().get(2)).floatValue());
                            } catch (Throwable t) {
                                Log.w(TAG, "MiGlass SDF probe failed", t);
                            }
                            return result;
                        });
            } catch (Throwable t) {
                Log.w(TAG, "MiGlass SDF probe unavailable", t);
            }
            try {
                Method setBlur = glassCompat.getDeclaredMethod(
                        "setMiGlassBlurRadius", View.class, int.class, int.class);
                hook(setBlur).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            try {
                                MiGlassProbe.logBlurRadius((View) chain.getArgs().get(0),
                                        ((Number) chain.getArgs().get(1)).intValue(),
                                        ((Number) chain.getArgs().get(2)).intValue());
                            } catch (Throwable t) {
                                Log.w(TAG, "MiGlass blur probe failed", t);
                            }
                            return result;
                        });
            } catch (Throwable t) {
                Log.w(TAG, "MiGlass blur probe unavailable", t);
            }
            try {
                Method setType = glassCompat.getDeclaredMethod(
                        "setMiViewMaterialTypeCompat", int.class, View.class);
                hook(setType).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            try {
                                MiGlassProbe.logMaterialType(
                                        ((Number) chain.getArgs().get(0)).intValue(),
                                        (View) chain.getArgs().get(1));
                            } catch (Throwable t) {
                                Log.w(TAG, "MiGlass type probe failed", t);
                            }
                            return result;
                        });
            } catch (Throwable t) {
                Log.w(TAG, "MiGlass type probe unavailable", t);
            }
            Log.i(TAG, "MiGlass parameter probe installed");
        } catch (Throwable t) {
            Log.w(TAG, "MiGlass parameter probe unavailable", t);
        }
    }

    private void installNativeListHook(ClassLoader cl) {
        try {
            Class<?> builder = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.render.NodeSpecBuilder", false, cl);
            Class<?> controller = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.render.NodeController", false, cl);
            Method method = builder.getDeclaredMethod("buildNodeSpec", controller, java.util.List.class);
            hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object entries = chain.getArgs().get(1);
                    if (entries instanceof java.util.List) {
                        NativeListBridge.capture((java.util.List<?>) entries, result);
                        OverlayController.get().scheduleNativeListRefresh();
                    }
                } catch (Throwable t) {
                    NativeListBridge.invalidate();
                    OverlayController.get().scheduleNativeListRefresh();
                    Log.w(TAG, "native list capture failed", t);
                }
                return result;
            });
            Log.i(TAG, "native list hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "native list hook unavailable", t);
        }
    }
    private void installNativeGroupHooks(ClassLoader cl) {
        try {
            Class<?> manager = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.render.GroupExpansionManagerImpl", false, cl);
            Class<?> adapter = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.EntryAdapter", false, cl);
            Method method = manager.getDeclaredMethod("setGroupExpanded", adapter, boolean.class);
            hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                OverlayController.get().scheduleNativeListRefresh();
                return result;
            });
            Log.i(TAG, "native group expansion hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "native group expansion hook unavailable", t);
        }
        try {
            Class<?> hybrid = Class.forName(
                    "com.android.systemui.statusbar.notification.row.HybridNotificationView", false, cl);
            Method method = hybrid.getDeclaredMethod("bind", CharSequence.class, CharSequence.class, CharSequence.class);
            hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                OverlayController.get().scheduleNativeListRefresh();
                return result;
            });
            Log.i(TAG, "native single-line bind hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "native single-line bind hook unavailable", t);
        }
        try {
            Class<?> binder = Class.forName(
                    "com.android.systemui.statusbar.notification.row.ui.viewbinder.SingleLineViewBinder",
                    false, cl);
            Class<?> model = Class.forName(
                    "com.android.systemui.statusbar.notification.row.ui.viewmodel.SingleLineViewModel",
                    false, cl);
            Class<?> hybrid = Class.forName(
                    "com.android.systemui.statusbar.notification.row.HybridNotificationView",
                    false, cl);
            Method bind = binder.getDeclaredMethod("bind", model, hybrid);
            hook(bind).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    Object viewModel = chain.getArgs().get(0);
                    Object view = chain.getArgs().get(1);
                    NativeRowStatePort.rememberSingleLineModel(view, viewModel);
                    OverlayController.get().scheduleNativeListRefresh();
                } catch (Throwable t) {
                    Log.w(TAG, "native single-line model retention failed", t);
                }
                return result;
            });
            Log.i(TAG, "native single-line view-model hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "native single-line view-model hook unavailable", t);
        }
    }

    private void hookListener(Class<?> cls, String name, Class<?>... params) {
        try {
            Method m = cls.getDeclaredMethod(name, params);
            hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    if ("onListenerConnected".equals(name)) {
                        Object self = chain.getThisObject();
                        if (self instanceof NotificationListenerService) {
                            DataStore.setListener((NotificationListenerService) self);
                            // 提前注册 ping/重启广播接收器，避免 SystemUI 重启后尚未展开控制中心时检测不到作用域。
                            OverlayController.get().registerEarlyReceiver((NotificationListenerService) self);
                            Log.i(TAG, "captured listener: " + self.getClass().getName());
                        }
                    }
                    boolean shouldRefresh = true;
                    if ("onNotificationRemoved".equals(name)) {
                        // MIUI/系统偶发对同一个已不在活跃列表里的 key 每隔 ~220ms 重复回调
                        // onNotificationRemoved（日志常伴 “Got bad rankingMap … reason 0”）。
                        // 只为上一份真实快照里出现过的通知调度刷新，避免幽灵删除把快照/重建风暴放大。
                        Object removed = null;
                        try {
                            if (!chain.getArgs().isEmpty()) removed = chain.getArgs().get(0);
                        } catch (Throwable ignored) {
                        }
                        if (removed instanceof StatusBarNotification) {
                            String key = ((StatusBarNotification) removed).getKey();
                            if (!DataStore.isTrackedNotificationKey(key)) {
                                shouldRefresh = false;
                                if (!phantomRemovedLogged) {
                                    phantomRemovedLogged = true;
                                    Log.i(TAG, "ignore phantom onNotificationRemoved key=" + key);
                                }
                            }
                        }
                    }
                    if (shouldRefresh) OverlayController.get().scheduleRefresh();
                } catch (Throwable t) {
                    Log.w(TAG, "listener hook post failed: " + name, t);
                }
                return result;
            });
        } catch (Throwable t) {
            Log.e(TAG, "hookListener " + name + " failed", t);
        }
    }

    // ---------------------------------------------------------------- plugin loader

    private void watchPluginLoader() {
        try {
            Class<?> baseDex = Class.forName("dalvik.system.BaseDexClassLoader");
            Constructor<?>[] ctors = baseDex.getDeclaredConstructors();
            Log.i(TAG, "BaseDexClassLoader ctors: " + ctors.length);
            for (Constructor<?> ctor : ctors) {
                try {
                    hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            String dexPath = null;
                            if (!chain.getArgs().isEmpty() && chain.getArgs().get(0) != null) {
                                dexPath = String.valueOf(chain.getArgs().get(0));
                            }
                            if (dexPath != null && dexPath.contains(PLUGIN_DEX_HINT)) {
                                Log.i(TAG, "plugin loader created via ctor: " + dexPath);
                                onPluginLoader((ClassLoader) chain.getThisObject(), "ctor");
                            }
                        } catch (Throwable t) {
                            Log.w(TAG, "ctor hook failed", t);
                        }
                        return result;
                    });
                } catch (Throwable t) {
                    Log.w(TAG, "skip ctor hook " + ctor, t);
                }
            }
            Method findClass = baseDex.getDeclaredMethod("findClass", String.class);
            hook(findClass).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                try {
                    if (result instanceof Class) {
                        String n = ((Class<?>) result).getName();
                        if (n.startsWith("miui.systemui.controlcenter.")) {
                            onPluginLoader(((Class<?>) result).getClassLoader(), "findClass:" + n);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "findClass hook failed", t);
                }
                return result;
            });
            Log.i(TAG, "plugin loader watcher installed");
        } catch (Throwable t) {
            Log.e(TAG, "watchPluginLoader failed", t);
        }
    }

    private void onPluginLoader(ClassLoader loader, String how) {
        if (loader == null) return;
        if (pluginLoader != null) return;
        synchronized (this) {
            if (pluginLoader != null) return;
            pluginLoader = loader;
            pluginLoaderRef = loader;
        }
        Log.i(TAG, "captured plugin loader via " + how);
        new Handler(Looper.getMainLooper()).post(() -> installPluginHooks(loader));
    }

    // ---------------------------------------------------------------- plugin side

    private void installPluginHooks(ClassLoader loader) {
        if (pluginHooksInstalled) return;
        pluginHooksInstalled = true;
        try {
            Class<?> viewCls = Class.forName(PLUGIN_VIEW_CLASS, false, loader);

            Method attached = viewCls.getDeclaredMethod("onAttachedToWindow");
            hook(attached).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    OverlayController.get().onWindowAttached((View) chain.getThisObject());
                } catch (Throwable t) {
                    Log.e(TAG, "attach overlay failed", t);
                }
                return r;
            });

            Method detached = viewCls.getDeclaredMethod("onDetachedFromWindow");
            hook(detached).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                try {
                    OverlayController.get().onWindowDetached((View) chain.getThisObject());
                } catch (Throwable t) {
                    Log.w(TAG, "detach overlay failed", t);
                }
                return chain.proceed();
            });

            Method measure = viewCls.getDeclaredMethod("onMeasure", int.class, int.class);
            hook(measure).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    OverlayController.get().requestAttach((View) chain.getThisObject());
                } catch (Throwable t) {
                    Log.w(TAG, "ensure attach failed", t);
                }
                return r;
            });

            Method intercept = viewCls.getDeclaredMethod("onInterceptTouchEvent", MotionEvent.class);
            hook(intercept).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                try {
                    MotionEvent ev = (MotionEvent) chain.getArgs().get(0);
                    if (OverlayController.get().shouldBypassNativeIntercept((View) chain.getThisObject(), ev)) {
                        return false;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "intercept hook failed", t);
                }
                return chain.proceed();
            });

            // 原生控制中心展开比例（0..1），用于通知层跟手/触发式展开收起动画
            try {
                Class<?> ecCls = Class.forName(
                        "miui.systemui.controlcenter.windowview.ControlCenterExpandController",
                        false, loader);
                Method notifyExp = ecCls.getDeclaredMethod("notifyExpansionChanged", float.class);
                hook(notifyExp).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        float exp = (float) chain.getArgs().get(0);
                        OverlayController.get().onExpansionChanged(exp);
                    } catch (Throwable t) {
                        Log.w(TAG, "notifyExpansionChanged hook failed", t);
                    }
                    return r;
                });
                // 原生「面板是否处于出现态」的开关：false 时只是手指预拉/回弹，
                // 原生面板并未显示，通知层也不该出现。
                Method notifyApp = ecCls.getDeclaredMethod("notifyAppearanceChanged",
                        boolean.class, boolean.class);
                hook(notifyApp).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        boolean appearing = (boolean) chain.getArgs().get(0);
                        OverlayController.get().onAppearanceChanged(appearing);
                    } catch (Throwable t) {
                        Log.w(TAG, "notifyAppearanceChanged hook failed", t);
                    }
                    return r;
                });
                Method notifyVis = ecCls.getDeclaredMethod("notifyVisibleChanged", boolean.class);
                hook(notifyVis).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        boolean vis = (boolean) chain.getArgs().get(0);
                        OverlayController.get().onPanelVisibleChanged(vis);
                    } catch (Throwable t) {
                        Log.w(TAG, "notifyVisibleChanged hook failed", t);
                    }
                    return r;
                });
                Log.i(TAG, "expansion/visible hooks installed");
            } catch (Throwable t) {
                Log.w(TAG, "expansion hooks not available", t);
            }

            // 通知管理态：在复刻区域以外的点击先只退出管理界面（保留控制中心），
            // 需要拦截窗口级 dispatchTouchEvent 才能吞掉外部触摸。
            try {
            Method dispatch = viewCls.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
                hook(dispatch).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        MotionEvent ev = (MotionEvent) chain.getArgs().get(0);
                        if (OverlayController.get().interceptManageTouch((View) chain.getThisObject(), ev)) {
                            return true;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "dispatch manage hook failed", t);
                    }
                    return chain.proceed();
                });
            } catch (Throwable t) {
                Log.w(TAG, "dispatchTouchEvent hook not available", t);
            }

            // 只读记录当前是否在主面板，供我们与系统侧顶部裁剪门控组合。
            HeaderClipTrigger.installPluginHooks(this, loader);

            OverlayController.get().markPluginReady();
            Log.i(TAG, "plugin hooks installed: " + PLUGIN_VIEW_CLASS);
        } catch (Throwable t) {
            Log.e(TAG, "installPluginHooks failed", t);
        }
    }
}

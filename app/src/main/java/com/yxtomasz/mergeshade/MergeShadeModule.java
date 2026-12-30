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

    private static final String NATIVE_MODAL_TRACE_TAG = "MergeShadeNativeModal";
    private static final java.util.WeakHashMap<Object, String> NATIVE_MODAL_ROWS = new java.util.WeakHashMap<>();

    private static Object nativeField(Object target, String name) {
        if (target == null) return null;
        try {
            Class<?> c = target.getClass();
            while (c != null) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(target);
                } catch (NoSuchFieldException e) {
                    c = c.getSuperclass();
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static Object nativeCall(Object target, String name) {
        if (target == null) return null;
        try {
            java.lang.reflect.Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) { return null; }
    }

    /**
     * Native BrightnessSliderController's mirror lifecycle is STARTED only while the brightness
     * slider is being tracked in the main panel.  Reading it after the original seek listener
     * method lets the early returns (EDIT mode / secondary brightness panel) remain untouched.
     */
    private static boolean brightnessMirrorActive(Object seekListener) {
        Object controller = nativeField(seekListener, "this$0");
        if (controller == null) return false;
        Object lifecycle = nativeCall(controller, "getLifecycle");
        Object state = nativeCall(lifecycle, "getCurrentState");
        String name = String.valueOf(state);
        return "STARTED".equals(name) || "RESUMED".equals(name);
    }

    private static String nativeViewTrace(Object view) {
        if (view == null) return "null";
        if (!(view instanceof View)) return view.getClass().getSimpleName();
        View v = (View) view;
        return v.getClass().getSimpleName() + "("
                + "vis=" + v.getVisibility()
                + " alpha=" + v.getAlpha()
                + " w=" + v.getWidth() + " h=" + v.getHeight()
                + " actual=" + nativeCall(v, "getActualHeight")
                + " sx=" + v.getScaleX() + " sy=" + v.getScaleY()
                + ")";
    }

    private static String nativeModalState(String event, Object modalView) {
        if (modalView == null) return "t=" + android.os.SystemClock.uptimeMillis() + " event=" + event;
        Object entry = nativeField(modalView, "mEntry");
        Object source = nativeField(entry, "row");
        return "t=" + android.os.SystemClock.uptimeMillis() + " event=" + event
                + " firstEnter=" + nativeField(modalView, "mFirstEnterAnimating")
                + " exitAnim=" + nativeField(modalView, "mIsExitAnimating")
                + " showMenu=" + nativeField(modalView, "mShowMenu")
                + " surfaceSync=" + (nativeField(modalView, "mSurfaceSyncGroup") != null)
                + " source=" + nativeViewTrace(source)
                + " row=" + nativeViewTrace(nativeField(modalView, "mModalRow"))
                + " menu=" + nativeViewTrace(nativeField(modalView, "mMenuView"))
                + " content=" + nativeViewTrace(nativeField(modalView, "mContentView"))
                + " miniBar=" + nativeViewTrace(nativeField(modalView, "mMiniWindowBar"))
                + " dialog=" + nativeViewTrace(nativeField(modalView, "mDialogContainer"));
    }

    private static void rememberNativeModalRows(Object modalView, Object entryArg) {
        try {
            Object entry = entryArg != null ? entryArg : nativeField(modalView, "mEntry");
            Object source = nativeField(entry, "row");
            Object modal = nativeField(modalView, "mModalRow");
            if (source != null) NATIVE_MODAL_ROWS.put(source, "source");
            if (modal != null) NATIVE_MODAL_ROWS.put(modal, "modal");
        } catch (Throwable ignored) { }
    }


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
    private volatile boolean systemServerGroupingHookInstalled;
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

    /**
     * system_server owns the "more notifications" section grouping. The
     * custom notice list does not yet mirror that native collection mode, so
     * the module can suppress its decision before a group key is assigned.
     */
    @Override
    public void onSystemServerStarting(XposedModuleInterface.SystemServerStartingParam param) {
        try {
            installSystemServerGroupingHook(param.getClassLoader());
        } catch (Throwable t) {
            Log.w(TAG, "system_server notification collection hook unavailable", t);
        }
    }

    // ---------------------------------------------------------------- SystemUI side

    private void installSystemHooks(ClassLoader cl) {
        if (systemHooksInstalled) return;
        systemHooksInstalled = true;
        systemUiLoaderRef = cl;
        installNativeListHook(cl);
        installNativeGroupHooks(cl);
        // Native modal trace disabled after saving the comparison capture.
        installSystemUIFoldSuppressionHook(cl);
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
        // 状态栏下滑直接进入控制中心插件自己的展开入口：仅接管
        // source=status_bar 的状态栏转发事件流，直接喂给
        // ControlCenterContent.handleExpandTouchEvent，绕过原生
        // handleExpandEvent/isPanelEnabled 的 HUN 门控；不触碰 HUN 自身逻辑。
        StatusBarControlCenterEntry.install(this, cl);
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
    /** Keep folded "unimportant" entries in the main SystemUI list while enabled. */
    private void installSystemUIFoldSuppressionHook(ClassLoader cl) {
        try {
            Class<?> filter = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.coordinator."
                            + "FoldCoordinator$foldFilter$1", false, cl);
            Class<?> entry = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.NotificationEntry",
                    false, cl);
            Method method = filter.getDeclaredMethod("shouldFilterOut", entry, long.class);
            hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (SystemNotificationCollectionPolicy.isBlocking(
                                SystemNotificationCollectionPolicy.foldCoordinatorContext(
                                        chain.getThisObject()))) {
                            return false;
                        }
                        return chain.proceed();
                    });
            Log.i(TAG, "native unimportant-notification filter hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "native unimportant-notification filter hook unavailable", t);
        }
    }

    /**
     * Keep GroupHelper from assigning Aggregate_* group keys in system_server
     * while the corresponding app setting is enabled. Hooking the narrower
     * maybeGroupWithSections() entry leaves explicit app groups untouched.
     */
    private void installSystemServerGroupingHook(ClassLoader cl) {
        if (systemServerGroupingHookInstalled) return;
        systemServerGroupingHookInstalled = true;
        try {
            Class<?> groupHelper = Class.forName(
                    "com.android.server.notification.GroupHelper", false, cl);
            Class<?> record = Class.forName(
                    "com.android.server.notification.NotificationRecord", false, cl);
            Method method = groupHelper.getDeclaredMethod(
                    "maybeGroupWithSections", record, boolean.class);
            hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (SystemNotificationCollectionPolicy.isBlocking(
                                SystemNotificationCollectionPolicy.groupHelperContext(
                                        chain.getThisObject()))) {
                            return false;
                        }
                        return chain.proceed();
                    });
            Log.i(TAG, "system_server notification collection hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "system_server notification collection hook unavailable", t);
        }
    }

    private void installNativeGroupHooks(ClassLoader cl) {
        // Native row/view binders are rendering consumers, not notification data
        // sources. They must not postpone the module's pending list refresh.
        // SingleLineViewBinder is still observed only to retain the native model
        // used by the collapsed-group preview; it does not schedule a refresh.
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

    private void installNativeModalTrace(ClassLoader cl) {
        try {
            Class<?> modalView = Class.forName(
                    "com.android.systemui.statusbar.notification.modal.ModalWindowView", false, cl);
            Class<?> entry = Class.forName(
                    "com.android.systemui.statusbar.notification.collection.NotificationEntry", false, cl);
            Class<?> row = Class.forName(
                    "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow", false, cl);

            Method addRow = modalView.getDeclaredMethod("addRow", entry);
            hook(addRow).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("addRow.pre", self));
                Object result = chain.proceed();
                rememberNativeModalRows(self, chain.getArgs().get(0));
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("addRow.post", self));
                return result;
            });

            for (String name : new String[]{"addMenu", "removeMenu", "removeRow"}) {
                Method m = name.equals("addMenu")
                        ? modalView.getDeclaredMethod(name, entry)
                        : modalView.getDeclaredMethod(name);
                hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object self = chain.getThisObject();
                    Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState(name + ".pre", self));
                    Object result = chain.proceed();
                    rememberNativeModalRows(self, null);
                    Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState(name + ".post", self));
                    return result;
                });
            }

            Method enter = modalView.getDeclaredMethod("enterModal", entry, boolean.class, row);
            hook(enter).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("enterModal.pre", self));
                Object result = chain.proceed();
                rememberNativeModalRows(self, chain.getArgs().get(0));
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("enterModal.post", self));
                return result;
            });

            Method exit = modalView.getDeclaredMethod("exitModal", entry, String.class, boolean.class);
            hook(exit).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("exitModal(" + chain.getArgs().get(1) + ").pre", self));
                Object result = chain.proceed();
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("exitModal.post", self));
                return result;
            });

            Method focus = modalView.getDeclaredMethod("onWindowFocusChanged", boolean.class);
            hook(focus).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("focus(" + chain.getArgs().get(0) + ").pre", self));
                Object result = chain.proceed();
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("focus.post", self));
                return result;
            });

            Method start = modalView.getDeclaredMethod("startEnterModalAnimation");
            hook(start).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("startEnter.pre", self));
                Object result = chain.proceed();
                Log.i(NATIVE_MODAL_TRACE_TAG, nativeModalState("startEnter.post", self));
                return result;
            });

            Method visibility = row.getDeclaredMethod("setVisibility", int.class);
            hook(visibility).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                String role = NATIVE_MODAL_ROWS.get(self);
                if (role != null) {
                    Log.i(NATIVE_MODAL_TRACE_TAG, "rowVisibility.pre role=" + role
                            + " request=" + chain.getArgs().get(0) + " " + nativeViewTrace(self));
                }
                Object result = chain.proceed();
                if (role != null) {
                    Log.i(NATIVE_MODAL_TRACE_TAG, "rowVisibility.post role=" + role + " " + nativeViewTrace(self));
                }
                return result;
            });
            Log.i(TAG, "native modal lifecycle trace hooks installed");
        } catch (Throwable t) {
            Log.w(TAG, "native modal lifecycle trace hooks unavailable", t);
        }

        try {
            Class<?> glass = Class.forName(
                    "com.android.systemui.statusbar.notification.style.vieweffect.NotificationRowGlassEffect",
                    false, cl);
            Method apply = glass.getDeclaredMethod("apply", Object.class, android.content.Context.class);
            hook(apply).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object rowObj = chain.getArgs().get(0);
                String role = NATIVE_MODAL_ROWS.get(rowObj);
                if (role != null) Log.i(NATIVE_MODAL_TRACE_TAG, "glass.apply.pre role=" + role + " " + nativeViewTrace(rowObj));
                Object result = chain.proceed();
                if (role != null) Log.i(NATIVE_MODAL_TRACE_TAG, "glass.apply.post role=" + role + " " + nativeViewTrace(rowObj));
                return result;
            });
            Method clear = glass.getDeclaredMethod("clear", Object.class);
            hook(clear).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object rowObj = chain.getArgs().get(0);
                String role = NATIVE_MODAL_ROWS.get(rowObj);
                if (role != null) Log.i(NATIVE_MODAL_TRACE_TAG, "glass.clear.pre role=" + role + " " + nativeViewTrace(rowObj));
                Object result = chain.proceed();
                if (role != null) Log.i(NATIVE_MODAL_TRACE_TAG, "glass.clear.post role=" + role + " " + nativeViewTrace(rowObj));
                return result;
            });
            Log.i(TAG, "native modal glass trace hooks installed");
        } catch (Throwable t) {
            Log.w(TAG, "native modal glass trace hooks unavailable", t);
        }

        try {
            Class<?> wm = Class.forName(
                    "com.android.systemui.statusbar.notification.modal.ModalWindowManager", false, cl);
            Method blur = wm.getDeclaredMethod("setBlurRatio", float.class, boolean.class);
            hook(blur).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Log.i(NATIVE_MODAL_TRACE_TAG, "blurRatio.pre ratio=" + chain.getArgs().get(0)
                        + " max=" + chain.getArgs().get(1));
                Object result = chain.proceed();
                Log.i(NATIVE_MODAL_TRACE_TAG, "blurRatio.post ratio=" + chain.getArgs().get(0)
                        + " max=" + chain.getArgs().get(1));
                return result;
            });
            Log.i(TAG, "native modal blur trace hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "native modal blur trace hook unavailable", t);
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
                    Object controller = chain.getThisObject();
                    Object r = chain.proceed();
                    try {
                        OverlayController.get().onControlCenterExpandController(controller);
                        float exp = (float) chain.getArgs().get(0);
                        OverlayController.get().onExpansionChanged(exp);
                    } catch (Throwable t) {
                        Log.w(TAG, "notifyExpansionChanged hook failed", t);
                    }
                    return r;
                });
                // 原生控制中心窗口的整体越界拉伸（px）。plugin 的
                // SpreadRowsAnimator 每帧调用 notifyStretchHeightChanged，原生头容器
                // 也通过同一个回调消费它；这里直接迁移同一个值，不另起阈值或弹簧。
                Method notifyStretch = ecCls.getDeclaredMethod("notifyStretchHeightChanged",
                        float.class);
                hook(notifyStretch).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        float stretch = (float) chain.getArgs().get(0);
                        OverlayController.get().onStretchHeightChanged(stretch);
                    } catch (Throwable t) {
                        Log.w(TAG, "notifyStretchHeightChanged hook failed", t);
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

            installBrightnessMirrorHooks(loader);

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

    /**
     * Follow the native brightness mirror transition.  OnStartTrackingTouch sets
     * BrightnessSliderController.mirrorLifecycle to STARTED, which makes SpreadRowsAnimator hide
     * every main-panel row except the brightness slider, MainPanelHeaderController switch to the
     * empty mirror header, and BlurController hide the window blur.  OnStopTrackingTouch flips it
     * back.  The overlay's custom notification column is outside that hierarchy, so it listens
     * to the same two touches and mirrors the visibility transition with the same ease timing.
     */
    private void installBrightnessMirrorHooks(ClassLoader loader) {
        try {
            Class<?> seekListener = Class.forName(
                    "miui.systemui.controlcenter.panel.main.brightness.BrightnessSliderController$seekBarListener$1",
                    false, loader);
            Method start = seekListener.getDeclaredMethod(
                    "onStartTrackingTouch", android.widget.SeekBar.class);
            Method stop = seekListener.getDeclaredMethod(
                    "onStopTrackingTouch", android.widget.SeekBar.class);

            hook(start).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                boolean before = brightnessMirrorActive(self);
                try {
                    return chain.proceed();
                } finally {
                    boolean after = brightnessMirrorActive(self);
                    if (after != before) {
                        try {
                            OverlayController.get().onBrightnessMirrorState(after);
                        } catch (Throwable t) {
                            Log.w(TAG, "brightness mirror start sync failed", t);
                        }
                    }
                }
            });

            hook(stop).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                boolean before = brightnessMirrorActive(self);
                try {
                    return chain.proceed();
                } finally {
                    boolean after = brightnessMirrorActive(self);
                    if (after != before) {
                        try {
                            OverlayController.get().onBrightnessMirrorState(after);
                        } catch (Throwable t) {
                            Log.w(TAG, "brightness mirror stop sync failed", t);
                        }
                    }
                }
            });
            Log.i(TAG, "brightness mirror hooks installed");
        } catch (Throwable t) {
            Log.w(TAG, "brightness mirror hooks unavailable", t);
        }
    }
}

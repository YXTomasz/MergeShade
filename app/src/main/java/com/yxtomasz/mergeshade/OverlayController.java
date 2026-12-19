package com.yxtomasz.mergeshade;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.lang.reflect.Field;

import java.util.List;

/**
 * 负责把通知列表挂到插件控制中心窗口（ControlCenterWindowViewImpl）的左侧区域，
 * 跟随窗口尺寸变化更新宽度，并定期从 DataStore 刷新数据。
 */
final class OverlayController {
    private static final String TAG = MergeShadeModule.TAG;
    private static final String PLUGIN_PKG = "miui.systemui.plugin";
    private static final String PANEL_CONTAINER_ID = "main_panel_container";

    private static final OverlayController INSTANCE = new OverlayController();

    static OverlayController get() {
        return INSTANCE;
    }

    private final Handler main = new Handler(Looper.getMainLooper());

    private NotificationOverlayView overlay;
    private View windowView;
    private View panelContainer;
    private boolean pluginReady;
    private boolean refreshScheduled;
    private boolean attachScheduled;
    private int lastLoggedHeight = -1;

    private volatile float lastExpansion;
    private volatile boolean panelVisibleFlag;
    private volatile boolean panelAppearance;
    private boolean panelExpanded;
    private boolean consumingManageOutside;

    // 固定边距：SystemUI 启动后第一次附加窗口时从配置同步读取一次，之后永不改变
    // （检测结果只写配置文件，不参与当前进程布局；重启 SystemUI 后才会用新值）
    private boolean startupConfigLoaded;
    private int marginLandscape = -1;
    private int marginPortrait = -1;

    // 首次启动 App 触发的边距检测：横屏/竖屏各一次，仅写配置，不改当前布局
    private volatile boolean detectPending;
    /** 折叠通知是否始终显示标题栏（配置项，启动读一次，App 改时通过广播刷新）。 */
    private volatile boolean showGroupHeaderAlways = true;
    /** 长按通知进入管理态时，标题后是否显示 " [APP名]"（配置项，启动读一次）。 */
    private volatile boolean showAppNameOnLongPress = true;
    /** 底部退出策略：true=手势开始时未到底部的这次滑动不触发退出；false=原有底部越界即退出。 */
    private volatile boolean bottomExitOnlyAtBottom = true;
    /** 越界拖动阻尼系数（通知移动距离 / 手指越界距离），系统默认 0.4；越大越跟手。 */
    private volatile float overscrollDragFactor = (float) ConfigStore.DEFAULT_OVERSCROLL_DRAG_FACTOR;
    /** App「触摸测试记录」开关：true 时在通知标题旁显示录制按钮（启动读一次）。 */
    private volatile boolean touchLogEnabled;
    private float lastTraceExpansionQuant = -1f;
    /** IM 头像显示方式：0=不显示 / 1=APP图标位置 / 2=右侧（启动读一次，改后重启 SystemUI 生效）。 */
    private volatile int avatarDisplayMode = ConfigStore.AVATAR_MODE_ICON;
    /** 富样式实验开关（启动时读一次配置，固定使用）。 */
    private volatile boolean richButtons = true;
    private volatile boolean richReply = true;
    private volatile boolean richPicture = true;
    private volatile boolean richMedia = true;
    private volatile boolean richProgress = true;
    private volatile boolean richInbox = true;
    private volatile boolean richMessaging = true;
    private int savedMarginLandscape = -1;
    private int savedMarginPortrait = -1;
    private int savedTileTopLandscape = -1;
    private int savedTileTopPortrait = -1;
    private int detectMarginRetries;
    private int detectLayoutRetries;
    private Runnable detectMarginTask;
    private volatile boolean restartScheduled;
    private boolean detectReceiverRegistered;
    // 右侧控制中心面板宽度：启动后第一次量到就固定（同一设备横竖屏相同），之后不再变化
    private int fixedPanelWidth = -1;
    private final java.util.concurrent.ExecutorService configIO =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "MergeShade-config-io");
                t.setDaemon(true);
                return t;
            });

    // 顶部对齐（只在下拉展开后测一次）：日期文本中心 Y、右侧第一行卡片顶部 Y
    // 启动时从配置文件读到的固定上边距（-1 表示还没固定过：此时才允许做一次对齐并写回）
    private int topMarginLandscape = -1;
    private int topMarginPortrait = -1;
    /** 磁贴（右侧 main_panel 第一块 big_tile）上边距：对齐通知列表第一个通知上边缘，横竖屏各一份。 */
    private int tileTopMarginLandscape = -1;
    private int tileTopMarginPortrait = -1;
    /** 磁贴对齐稳定检测：连续两次在稳定展开态测到同一 baseTop 才应用并锁定。 */
    private int tileAlignCandidate = Integer.MIN_VALUE;
    private boolean tileAlignDone;
    private int lastLayoutW = -1;
    private int lastLayoutH = -1;

    /** 展开/旋转结束后再测量对齐（此时面板坐标已稳定）。 */
    private final Runnable realignTask = new Runnable() {
        @Override
        public void run() {
            realignNow();
        }
    };

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            refreshScheduled = false;
            refreshNow();
        }
    };

    private final View.OnLayoutChangeListener layoutListener = new View.OnLayoutChangeListener() {
        @Override
        public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                   int oldLeft, int oldTop, int oldRight, int oldBottom) {
            int w = right - left;
            int h = bottom - top;
            if (w > 0 && h > 0 && (w != lastLayoutW || h != lastLayoutH)) {
                lastLayoutW = w;
                lastLayoutH = h;
                tileAlignCandidate = Integer.MIN_VALUE;
                tileAlignDone = false;
                // 仅窗口尺寸/方向变化时更新布局位置（边距始终用启动时固定值，不会被配置改动触发）
                updateLayout();
                // 尺寸/方向变化：等布局稳定后重新对齐顶部；待检测时也在此后检测
                main.removeCallbacks(realignTask);
                main.postDelayed(realignTask, 350);
            }
            if (h != lastLoggedHeight) {
                lastLoggedHeight = h;
                Log.i(TAG, "window height=" + h);
                if (h <= 0 && overlay != null) {
                    // 插件窗口被折叠到 0 高：退出管理态并隐藏
                    panelExpanded = false;
                    panelAppearance = false;
                    overlay.cancelManageMode();
                    overlay.animatePanelOut();
                }
            }
        }
    };

    private OverlayController() {
    }

    void markPluginReady() {
        pluginReady = true;
    }

    /**
     * 兼容「插件视图在模块 Hook 装好之前就已经 attach」的情况：
     * 由 onMeasure Hook 反复检查，发现窗口视图还没挂通知层就补挂一次。
     */
    void requestAttach(View wv) {
        if (wv == null || attachScheduled) return;
        if (overlay != null && overlay.getParent() == wv) return;
        attachScheduled = true;
        main.post(() -> {
            attachScheduled = false;
            if (overlay == null || overlay.getParent() != wv) {
                onWindowAttached(wv);
            }
        });
    }

    void onWindowAttached(View wv) {
        if (wv == null) return;
        Log.i(TAG, "plugin window attached: " + wv.getClass().getName()
                + " size=" + wv.getWidth() + "x" + wv.getHeight());
        if (overlay != null && overlay.getParent() == wv) {
            updateLayout();
            scheduleRefresh();
            return;
        }
        try {
            windowView = wv;
            Context ctx = wv.getContext();
            DataStore.setContext(ctx);
            // SystemUI 启动后第一次附加窗口：同步读一次配置，之后本进程固定使用
            loadConfigAtStartup(wv, ctx);
            registerDetectReceiver(wv, ctx);
            detectMarginRetries = 0;
            detectLayoutRetries = 0;
            lastLayoutW = -1;
            lastLayoutH = -1;
            int id = 0;
            try {
                id = ctx.getResources().getIdentifier(PANEL_CONTAINER_ID, "id", PLUGIN_PKG);
            } catch (Throwable t) {
                Log.w(TAG, "getIdentifier failed", t);
            }
            panelContainer = id != 0 ? wv.findViewById(id) : null;
            tryLockPanelWidth(ctx, wv);

            overlay = new NotificationOverlayView(ctx, new NotificationOverlayView.Listener() {
                @Override
                public void onClick(DataStore.Item item) {
                    DataStore.open(item);
                }

                @Override
                public void onDismiss(DataStore.Item item) {
                    DataStore.cancel(item);
                    scheduleRefresh();
                }

                @Override
                public void onDismissAll() {
                    DataStore.cancelAll();
                    scheduleRefresh();
                }

                @Override
                public void onDismissPackage(String pkg) {
                    DataStore.cancelPackage(pkg);
                    scheduleRefresh();
                }

                @Override
                public void onOpenNotificationSettings(String pkg) {
                    DataStore.openNotificationSettings(pkg);
                }

                @Override
                public void onOpenInSmallWindow(DataStore.Item item) {
                    DataStore.openInSmallWindow(item);
                }

                @Override
                public void onDisableChannel(DataStore.Item item) {
                    DataStore.disableChannel(item);
                    scheduleRefresh();
                }

                @Override
                public void onDisableApp(String pkg) {
                    DataStore.disableApp(pkg);
                    scheduleRefresh();
                }

                @Override
                public void onOpenNotificationHistory() {
                    DataStore.openNotificationHistory();
                }

                @Override
                public void onCollapseRequested() {
                    DataStore.collapsePanels();
                }

                @Override
                public void onRefreshRequested() {
                    scheduleRefresh();
                }
            });
            overlay.setShowGroupHeaderAlways(showGroupHeaderAlways);
            overlay.setShowAppNameOnLongPress(showAppNameOnLongPress);
            overlay.setBottomExitOnlyAtBottom(bottomExitOnlyAtBottom);
            overlay.setOverscrollDragFactor(overscrollDragFactor);
            overlay.setTouchLogEnabled(touchLogEnabled);
            overlay.setAvatarDisplayMode(avatarDisplayMode);
            overlay.setRichOptions(richButtons, richReply, richPicture, richMedia, richProgress, richInbox, richMessaging);
            overlay.resetHiddenState();
            panelExpanded = false;

            int index = panelContainer != null
                    ? ((ViewGroup) wv).indexOfChild(panelContainer) + 1
                    : ((ViewGroup) wv).getChildCount();
            FrameLayout.LayoutParams lp = buildLayoutParams(wv);
            ((ViewGroup) wv).addView(overlay, index, lp);
            wv.addOnLayoutChangeListener(layoutListener);
            overlay.post(this::updateLayout);
            if (panelAppearance) {
                panelExpanded = true;
                overlay.post(overlay::animatePanelIn);
            }
            scheduleRefresh();
            Log.i(TAG, "overlay attached: panelId=" + id + " panelFound=" + (panelContainer != null)
                    + " index=" + index + " width=" + lp.width);
        } catch (Throwable t) {
            Log.e(TAG, "attach overlay failed", t);
        }
    }

    void onWindowDetached(View wv) {
        if (windowView != wv) return;
        try {
            if (overlay != null && overlay.getParent() == wv) {
                ((ViewGroup) wv).removeView(overlay);
            }
        } catch (Throwable t) {
            Log.w(TAG, "remove overlay failed", t);
        }
        if (windowView != null) {
            try {
                windowView.removeOnLayoutChangeListener(layoutListener);
            } catch (Throwable ignored) {
            }
        }
        overlay = null;
        panelContainer = null;
        windowView = null;
        panelExpanded = false;
        Log.i(TAG, "overlay detached");
    }

    void scheduleRefresh() {
        if (!pluginReady) return;
        main.removeCallbacks(refreshTask);
        main.postDelayed(refreshTask, 120);
    }

    /** 原生控制中心展开比例变化（仅记录，供排查）。 */
    void onExpansionChanged(final float expansion) {
        float prev = lastExpansion;
        lastExpansion = expansion;
        if (TouchTrace.isRecording()) {
            float quant = Math.round(expansion * 20f) / 20f;
            if (quant != lastTraceExpansionQuant) {
                lastTraceExpansionQuant = quant;
                TouchTrace.ev("PANEL_EXPANSION", "value=" + TouchTrace.fmt(expansion)
                        + " prev=" + TouchTrace.fmt(prev) + " appearance=" + panelAppearance);
            }
        } else {
            lastTraceExpansionQuant = -1f;
        }
        if (panelAppearance && expansion >= 0.999f && prev < 0.999f) {
            // 展开动画真正结束：等面板稳定后再对齐磁贴，不在仍随手指/弹簧移动时写 translationY。
            main.removeCallbacks(realignTask);
            main.postDelayed(realignTask, 260);
        }
        if (prev >= 0.98f && expansion < 0.95f) {
            Log.i(TAG, "native expansion dropped " + prev + " -> " + expansion);
        }

    }

    /** 原生面板「出现态」切换（hook 回调，主线程）：true=真正展开显示，false=预拉/收起。 */
    void onAppearanceChanged(final boolean appearing) {
        panelAppearance = appearing;
        TouchTrace.ev("PANEL_APPEARANCE", "appearing=" + appearing
                + " visible=" + panelVisibleFlag + " expansion=" + TouchTrace.fmt(lastExpansion));
        tileAlignCandidate = Integer.MIN_VALUE;
        tileAlignDone = false;
        Log.i(TAG, "panel appearance=" + appearing);
        if (appearing) {
            main.removeCallbacks(realignTask);
            main.postDelayed(realignTask, 420);
            main.postDelayed(realignTask, 900);
        }
        main.post(() -> {
            NotificationOverlayView ov = overlay;
            if (ov == null) return;
            if (appearing) {
                if (!panelExpanded) {
                    panelExpanded = true;
                    ov.animatePanelIn();
                }
            } else {
                ov.cancelManageMode();
                panelExpanded = false;
                ov.animatePanelOut();
            }
        });
    }

    /**
     * 通知管理态的外部触摸拦截：
     * 复刻区域内的触摸正常分发（卡片/圆片/空白退出），
     * 区域外的 DOWN 直接退出管理界面并吞掉整段手势，不让原生直接把控制中心收起。
     */
    boolean interceptManageTouch(View wv, MotionEvent ev) {
        NotificationOverlayView ov = overlay;
        TouchTrace.ev("CTRL_MANAGE_INTERCEPT", TouchTrace.motion(ev)
                + " managing=" + (ov != null && ov.isManaging())
                + " consuming=" + consumingManageOutside);
        if (ov == null || ev == null || !ov.isManaging()) {
            consumingManageOutside = false;
            return false;
        }
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (ov.containsRawPoint(ev.getRawX(), ev.getRawY())) {
                consumingManageOutside = false;
                return false;
            }
            consumingManageOutside = true;
            ov.dismissManageFromOutside();
            return true;
        }
        if (consumingManageOutside) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                consumingManageOutside = false;
            }
            return true;
        }
        return false;
    }

    void onPanelVisibleChanged(final boolean visible) {
        panelVisibleFlag = visible;
        TouchTrace.ev("PANEL_VISIBLE", "visible=" + visible + " appearance=" + panelAppearance);
        Log.i(TAG, "panel visible=" + visible);
        if (visible) {
            main.removeCallbacks(realignTask);
            main.postDelayed(realignTask, 420);
            main.postDelayed(realignTask, 900);
        }
        main.post(() -> {
            NotificationOverlayView ov = overlay;
            if (ov == null) return;
            if (visible) {
                if (panelAppearance && !panelExpanded) {
                    panelExpanded = true;
                    ov.animatePanelIn();
                }
            } else {
                panelAppearance = false;
                ov.cancelManageMode();
                if (panelExpanded) {
                    panelExpanded = false;
                }
                ov.animatePanelOut();
            }
        });
    }

    private void refreshNow() {
        NotificationOverlayView ov = overlay;
        if (ov == null) return;
        if (ov.isManaging()) {
            // 通知管理面板打开期间不重建列表，退出管理态时再刷新
            return;
        }
        if (ov.isBusy()) {
            // 有卡片正在跟手拖动/滑出/回弹，等动画结束再重建列表，避免打断手势
            main.removeCallbacks(refreshTask);
            main.postDelayed(refreshTask, 80);
            return;
        }
        try {
            List<DataStore.Item> items = DataStore.snapshot();
            ov.setItems(items);
            Log.i(TAG, "refresh: " + items.size() + " items, listener=" + DataStore.hasListener());
            updateLayout();
        } catch (Throwable t) {
            Log.e(TAG, "refresh failed", t);
        }
    }

    private void updateLayout() {
        View wv = windowView;
        NotificationOverlayView ov = overlay;
        if (wv == null || ov == null) return;
        try {
            if (wv.getWidth() <= 0 || wv.getHeight() <= 0) return;
            FrameLayout.LayoutParams nlp = buildLayoutParams(wv);
            ViewGroup.LayoutParams curRaw = ov.getLayoutParams();
            if (curRaw instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams cur = (FrameLayout.LayoutParams) curRaw;
                if (cur.width == nlp.width && cur.height == nlp.height
                        && cur.leftMargin == nlp.leftMargin && cur.topMargin == nlp.topMargin
                        && cur.bottomMargin == nlp.bottomMargin) {
                    return;
                }
            }
            ov.setLayoutParams(nlp);
        } catch (Throwable t) {
            Log.w(TAG, "updateLayout failed", t);
        }
    }

    /** 展开/旋转稳定后：只在 App 请求过检测（detectPending）时才测一次；位置本身完全由配置决定。 */
    private void realignNow() {
        View wv = windowView;
        NotificationOverlayView ov = overlay;
        if (wv == null || ov == null) return;
        if (wv.getWidth() <= 0 || wv.getHeight() <= 0) return;
        boolean hadWidth = fixedPanelWidth > 0;
        tryLockPanelWidth(wv.getContext(), wv);
        if (!hadWidth && fixedPanelWidth > 0) {
            // 首次量到面板宽度：只校准一次布局（之后固定，不再随任何布局过程变化）
            updateLayout();
        }
        maybeDetectMargin(wv);
        applyTileTopMargin(wv);
    }

    /** 同步读取一次配置（仅 SystemUI 启动后第一次附加窗口时），此后本进程固定使用缓存值。 */
    private void loadConfigAtStartup(View wv, Context ctx) {
        if (startupConfigLoaded) return;
        startupConfigLoaded = true;
        long t0 = android.os.SystemClock.uptimeMillis();
        Context appCtx = null;
        org.json.JSONObject cfg = null;
        try {
            appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            cfg = ConfigBridge.fetch(appCtx);
        } catch (Throwable t) {
            Log.w(TAG, "startup config fetch failed", t);
        }
        if (cfg != null) {
            marginLandscape = cfg.optInt(ConfigStore.KEY_LANDSCAPE, -1);
            marginPortrait = cfg.optInt(ConfigStore.KEY_PORTRAIT, -1);
            topMarginLandscape = cfg.optInt(ConfigStore.KEY_TOP_LANDSCAPE, -1);
            topMarginPortrait = cfg.optInt(ConfigStore.KEY_TOP_PORTRAIT, -1);
            tileTopMarginLandscape = cfg.optInt(ConfigStore.KEY_TILE_TOP_LANDSCAPE, -1);
            tileTopMarginPortrait = cfg.optInt(ConfigStore.KEY_TILE_TOP_PORTRAIT, -1);
            savedMarginLandscape = marginLandscape;
            savedMarginPortrait = marginPortrait;
            // 只在 App 主动发过检测请求时才会进入检测；配置缺值不自动触发
            detectPending = cfg.optBoolean(ConfigStore.KEY_DETECT_REQUESTED, false);
            showGroupHeaderAlways = cfg.optBoolean(ConfigStore.KEY_SHOW_GROUP_HEADER_ALWAYS, true);
            showAppNameOnLongPress = cfg.optBoolean(ConfigStore.KEY_SHOW_APP_NAME_ON_LONG_PRESS, true);
            bottomExitOnlyAtBottom = cfg.optBoolean(ConfigStore.KEY_BOTTOM_EXIT_ONLY_AT_BOTTOM, true);
            overscrollDragFactor = (float) cfg.optDouble(ConfigStore.KEY_OVERSCROLL_DRAG_FACTOR,
                    ConfigStore.DEFAULT_OVERSCROLL_DRAG_FACTOR);
            avatarDisplayMode = cfg.optInt(ConfigStore.KEY_AVATAR_DISPLAY_MODE, ConfigStore.AVATAR_MODE_ICON);
            richButtons = cfg.optBoolean(ConfigStore.KEY_RICH_BUTTON, true);
            richReply = cfg.optBoolean(ConfigStore.KEY_RICH_REPLY, true);
            richPicture = cfg.optBoolean(ConfigStore.KEY_RICH_PICTURE, true);
            richMedia = cfg.optBoolean(ConfigStore.KEY_RICH_MEDIA, true);
            richProgress = cfg.optBoolean(ConfigStore.KEY_RICH_PROGRESS, true);
            richInbox = cfg.optBoolean(ConfigStore.KEY_RICH_INBOX, true);
            richMessaging = cfg.optBoolean(ConfigStore.KEY_RICH_MESSAGING, true);
            Log.i(TAG, "startup config fixed: left=" + marginLandscape
                    + " top=" + topMarginLandscape
                    + " tileTop=" + tileTopMarginLandscape + "/" + tileTopMarginPortrait
                    + " detectPending=" + detectPending
                    + " cost=" + (android.os.SystemClock.uptimeMillis() - t0) + "ms");
        } else {
            Log.w(TAG, "startup config unavailable: fixed fallback, no detection");
            detectPending = false;
        }
    }

    /** 监听 App 首次启动的检测请求广播：只把「待检测」打开，不改当前进程已固定的边距。 */
    private void registerDetectReceiver(View wv, Context ctx) {
        if (detectReceiverRegistered) return;
        detectReceiverRegistered = true;
        try {
            Context base = ctx;
            if (wv != null) {
                View root = wv.getRootView();
                if (root != null) base = root.getContext();
            }
            Context app = null;
            try {
                app = base != null ? base.getApplicationContext() : null;
            } catch (Throwable ignored) {
                // onListenerConnected 早期的 NotificationListenerService 代理 Context 可能尚未 attach base。
            }
            if (app == null) {
                try {
                    Class<?> at = Class.forName("android.app.ActivityThread");
                    java.lang.reflect.Method current = at.getDeclaredMethod("currentApplication");
                    app = (Context) current.invoke(null);
                } catch (Throwable ignored) {
                }
            }
            if (app == null) app = base;
            android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context c, android.content.Intent intent) {
                    if (intent == null) return;
                    if (ConfigBridge.ACTION_DETECT.equals(intent.getAction())) {
                        onDetectRequested();
                    } else if (ConfigBridge.ACTION_PING.equals(intent.getAction())) {
                        // 权限页/作用域检测：模块在 SystemUI 内回写 pong 时间戳（证明已激活且在作用域内）。
                        ConfigBridge.markPong(c, System.currentTimeMillis());
                    } else if (ConfigBridge.ACTION_REBOOT_SYSTEM.equals(intent.getAction())) {
                        try {
                            android.os.PowerManager pm = (android.os.PowerManager)
                                    c.getSystemService(Context.POWER_SERVICE);
                            if (pm != null) pm.reboot("mergeshade_restart_system");
                        } catch (Throwable t) {
                            Log.e(TAG, "reboot system failed", t);
                        }
                    } else if (ConfigBridge.ACTION_RESTART_SYSTEMUI.equals(intent.getAction())) {
                        Log.i(TAG, "restart SystemUI requested by app");
                        android.os.Process.killProcess(android.os.Process.myPid());
                    } else if (ConfigBridge.ACTION_TOUCH_LOG_VISIBILITY.equals(intent.getAction())) {
                        final boolean enabled = intent.getBooleanExtra("enabled", false);
                        touchLogEnabled = enabled;
                        main.post(() -> {
                            NotificationOverlayView ov = overlay;
                            if (ov != null) ov.setTouchLogEnabled(enabled);
                        });
                    }
                    // 其它界面设置只写入配置文件，SystemUI 重启时读取一次；触摸记录按钮显示状态例外，实时广播。
                }
            };
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(ConfigBridge.ACTION_DETECT);
            f.addAction(ConfigBridge.ACTION_RESTART_SYSTEMUI);
            f.addAction(ConfigBridge.ACTION_PING);
            f.addAction(ConfigBridge.ACTION_REBOOT_SYSTEM);
            f.addAction(ConfigBridge.ACTION_TOUCH_LOG_VISIBILITY);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            } else {
                app.registerReceiver(r, f);
            }
            Log.i(TAG, "detect receiver registered");
        } catch (Throwable t) {
            detectReceiverRegistered = false;
            Log.w(TAG, "register detect receiver failed", t);
        }
    }

    /**
     * 在通知监听器已连接时提前注册广播接收器（早于控制中心窗口首次 attach）：
     * 这样权限检测页的 ACTION_PING、重启菜单在 SystemUI 重启后即可响应，无需先手动展开一次控制中心。
     */
    void registerEarlyReceiver(Context ctx) {
        registerDetectReceiver(null, ctx);
    }

    /** App 首次启动广播：进入待检测（横/竖屏各检测一次），不修改已固定的布局边距。 */
    private void onDetectRequested() {
        if (!startupConfigLoaded) return; // 窗口尚未附加：之后 loadConfigAtStartup 会从配置读到标记
        // App 首次启动会重置配置文件里的边距：本进程沿用启动时的固定值不动，重新记录两个方向
        savedMarginLandscape = -1;
        savedMarginPortrait = -1;
        savedTileTopLandscape = -1;
        savedTileTopPortrait = -1;
        detectMarginRetries = 0;
        detectLayoutRetries = 0;
        restartScheduled = false;
        // 检测由 App 在前台发起（此时控制中心已收起）：清掉旧进程残留的展开状态，
        // 防止旋转/收起动画的旧值让测量在面板没有真正展开时触发。
        lastExpansion = 0f;
        panelAppearance = false;
        panelExpanded = false;
        detectPending = true;
        Log.i(TAG, "detect requested by App: pending landscape & portrait (layout stays fixed="
                + marginLandscape + "/" + marginPortrait + ")");
        if (panelAppearance) {
            main.removeCallbacks(realignTask);
            main.postDelayed(realignTask, 400);
        }
    }

    /** 当前方向的固定右边距（仅使用启动时读到的值；未记录时用 20dp 兜底，永不在运行中跟配置变化）。 */
    private int activeMargin(Context ctx, View wv) {
        boolean landscape = wv.getWidth() >= wv.getHeight();
        int m = landscape ? marginLandscape : marginPortrait;
        return m > 0 ? m : dp(ctx, 20);
    }

    /**
     * 首次启动 App 后的边距检测：横屏、竖屏各测一次，只写入配置文件；
     * 当前 SystemUI 布局保持启动时固定值不变。两个方向都记录后清除标记；由 App 弹出 toast 并在 3s 后发出重启请求。
     */
    private void maybeDetectMargin(final View wv) {
        if (!detectPending || restartScheduled) return;
        if (!panelAppearance) return;
        if (wv.getWidth() <= 0 || wv.getHeight() <= 0) return;
        // 只在面板完全展开、没有越界跟手时测量（坐标稳定）
        if (lastExpansion < 0.99f) return;
        final boolean landscape = wv.getWidth() >= wv.getHeight();
        final int have = landscape ? savedMarginLandscape : savedMarginPortrait;
        final int haveTileTop = landscape ? savedTileTopLandscape : savedTileTopPortrait;
        if (have > 0 && haveTileTop > 0) {
            detectMarginRetries = 0;
            return;
        }
        final int w = wv.getWidth();
        int maxRight = findPanelMaxRight(wv);
        int left = (maxRight > 0 && maxRight <= w) ? (w - maxRight) : -1;
        int top = measureTopMargin(wv);
        if (left <= 0 || left > w / 5 || top <= 0) {
            if (++detectMarginRetries <= 8) {
                if (detectMarginTask != null) main.removeCallbacks(detectMarginTask);
                detectMarginTask = () -> maybeDetectMargin(wv);
                main.postDelayed(detectMarginTask, 180);
            } else {
                Log.w(TAG, "detect margins failed after retries left=" + left + " top=" + top);
            }
            return;
        }
        // 先让本进程的固定布局采用刚测到的 left/top，再重排通知层，等布局稳定后测
        // 「第一张通知卡片顶部」作为磁贴上边距目标。否则首次安装（配置仍为 -1）时会在
        // fallback 布局上测到错误的目标（例如 160），重启后原生磁贴就会整体上移压住状态栏。
        boolean fixedChanged = false;
        if (landscape) {
            if (marginLandscape != left) { marginLandscape = left; fixedChanged = true; }
            if (topMarginLandscape != top) { topMarginLandscape = top; fixedChanged = true; }
        } else {
            if (marginPortrait != left) { marginPortrait = left; fixedChanged = true; }
            if (topMarginPortrait != top) { topMarginPortrait = top; fixedChanged = true; }
        }
        if (fixedChanged && ++detectLayoutRetries <= 5) {
            Log.i(TAG, "detect: applied provisional left=" + left + " top=" + top
                    + " to fixed layout before measuring tileTop");
            updateLayout();
            if (detectMarginTask != null) main.removeCallbacks(detectMarginTask);
            detectMarginTask = () -> maybeDetectMargin(wv);
            main.postDelayed(detectMarginTask, 450);
            return;
        }
        detectLayoutRetries = 0;
        int tileTop = measureTileTop(wv);
        if (tileTop <= 0) {
            if (++detectMarginRetries <= 8) {
                if (detectMarginTask != null) main.removeCallbacks(detectMarginTask);
                detectMarginTask = () -> maybeDetectMargin(wv);
                main.postDelayed(detectMarginTask, 180);
            }
            return;
        }
        detectMarginRetries = 0;
        if (landscape) savedMarginLandscape = left;
        else savedMarginPortrait = left;
        if (landscape) savedTileTopLandscape = tileTop;
        else savedTileTopPortrait = tileTop;
        final boolean complete = savedMarginLandscape > 0 && savedMarginPortrait > 0
                && savedTileTopLandscape > 0 && savedTileTopPortrait > 0;
        if (complete) restartScheduled = true;
        Log.i(TAG, "detected margins (" + (landscape ? "landscape" : "portrait") + ") left=" + left
                + " top=" + top + " tileTop=" + tileTop + " maxRight=" + maxRight + " w=" + w
                + " (saved only; current layout fixed " + marginLandscape + "/" + topMarginLandscape + ")");
        final Context appCtx;
        try {
            Context c = wv.getContext();
            appCtx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        } catch (Throwable t) {
            if (complete) restartScheduled = false;
            return;
        }
        final int fLeft = left, fTop = top, fTileTop = tileTop;
        configIO.execute(() -> {
            boolean ok = ConfigBridge.saveMargins(appCtx, landscape, fLeft, fTop, fTileTop, complete);
            Log.i(TAG, "save margins (" + (landscape ? "landscape" : "portrait")
                    + ") left=" + fLeft + " top=" + fTop + " tileTop=" + fTileTop
                    + " clearDetect=" + complete + " to config: " + ok);
            if (complete && ok) {
                Log.i(TAG, "both directions detected and saved; waiting for App to restart SystemUI after its 3s toast");
            }
        });
    }

    /**
     * 测上边距：让复刻区标题「通知」的中心对齐原生日期文本中心时的 topMargin 值。
     * 注意此时复刻层还没到过正确位置（用的是配置缺省值），所以要按 delta 计算而不是直接读 lp.topMargin。
     */
    private int measureTopMargin(View wv) {
        try {
            View root = wv.getRootView();
            if (root == null) root = wv;
            int[] wvLoc = new int[2];
            wv.getLocationInWindow(wvLoc);
            int dateId = root.getResources().getIdentifier(
                    "normal_control_center_date_view", "id", "com.android.systemui");
            View date = dateId != 0 ? root.findViewById(dateId) : null;
            if (date == null && dateId != 0) date = findGlobalViewById(dateId);
            if (date == null || date.getVisibility() != View.VISIBLE || date.getHeight() <= 0) {
                return -1;
            }
            int[] l = new int[2];
            date.getLocationInWindow(l);
            int dateCenterY = l[1] - wvLoc[1] + date.getHeight() / 2;
            NotificationOverlayView ov = overlay;
            if (ov == null) return -1;
            int titleCenter = ov.getTitleCenterWindowY();
            ViewGroup.LayoutParams raw = ov.getLayoutParams();
            if (!(raw instanceof FrameLayout.LayoutParams)) return -1;
            int curTop = ((FrameLayout.LayoutParams) raw).topMargin;
            if (titleCenter <= 0 || dateCenterY <= 0) return -1;
            int top = curTop + (dateCenterY - titleCenter);
            Log.i(TAG, "measureTopMargin curTop=" + curTop + " titleCenter=" + titleCenter
                    + " dateCenter=" + dateCenterY + " -> top=" + top);
            return top > 0 ? top : -1;
        } catch (Throwable t) {
            Log.w(TAG, "measureTopMargin failed", t);
            return -1;
        }
    }

    /**
     * 测磁贴上边距：通知列表第一张可见通知卡片的上边缘窗口 Y（px）。
     * 该值写入横向/竖向各自的 tile_top_margin_*；SystemUI 下次启动后由 applyTileTopMargin 让
     * 右侧 main_panel 第一块磁贴的上边缘对齐同一高度。
     */
    private int measureTileTop(View wv) {
        try {
            NotificationOverlayView ov = overlay;
            if (ov == null) return -1;
            // 用「第一个顶层通知块」的顶部而不是里面第一张摘要卡/展开卡：
            // 分组通知带标题行时，摘要卡会额外下移约 100px；之前按卡片顶部测会得到 433 而不是 331，
            // 导致原生右侧磁贴被 main_panel.setTranslationY 向下推，出现整块磁贴异常位移。
            // 顶层块的顶部位置不随分组折叠/展开和通知数量变化，才是稳定的上边距参照。
            int y = ov.getFirstCardTopContentWindowY();
            if (y <= 0 || y >= wv.getHeight()) return -1;
            Log.i(TAG, "measureTileTop firstListBlockTop=" + y
                    + " landscape=" + (wv.getWidth() >= wv.getHeight()));
            return y;
        } catch (Throwable t) {
            Log.w(TAG, "measureTileTop failed", t);
            return -1;
        }
    }

    /**
     * 应用磁贴上边距：启动时从配置读到的 tileTopMarginLandscape/Portrait 是绝对窗口 Y。
     * 用 main_panel 第一块可见磁贴当前未平移的顶部 Y 计算 translationY，使第一块磁贴上边距 = 配置值。
     * 不改 RecyclerView 布局/滚动，因此不影响原生磁贴滑动和点击。
     */
    private void applyTileTopMargin(View wv) {
        if (wv == null) return;
        try {
            boolean landscape = wv.getWidth() >= wv.getHeight();
            int target = landscape ? tileTopMarginLandscape : tileTopMarginPortrait;
            NotificationOverlayView ovRef = overlay;
            if (ovRef != null) {
                Log.i(TAG, "tileTop reference listBlockTop=" + ovRef.getFirstCardTopContentWindowY()
                        + " firstCardTop=" + ovRef.getFirstNotificationTopWindowY()
                        + " landscape=" + landscape + " target=" + target);
            }
            if (target <= 0) return;
            // 关键保护：慢速拖拽展开时原生 main_panel 仍在窗口里移动，baseTop 会从 348 变成
            // 584/620，若立刻写 translationY=target-baseTop 会得到 -250~-300 的大位移并留在
            // 屏幕上（越界拖得越久越明显）。只允许完全展开态测量，并且同一 baseTop 连续两次
            // 出现（稳定）才应用一次；本次展开锁定后不再反复调整，避免回弹结束的小跳动。
            if (!panelAppearance || lastExpansion < 0.999f || tileAlignDone) return;
            View panel = findMainPanel(wv);
            if (!(panel instanceof ViewGroup)) return;
            ViewGroup vg = (ViewGroup) panel;
            View first = null;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c.getHeight() > 0 && c.getVisibility() == View.VISIBLE) {
                    first = c;
                    break;
                }
            }
            if (first == null) return;
            int[] loc = new int[2];
            first.getLocationInWindow(loc);
            float cur = panel.getTranslationY();
            int baseTop = loc[1] - Math.round(cur);
            if (baseTop != tileAlignCandidate) {
                tileAlignCandidate = baseTop;
                main.removeCallbacks(realignTask);
                main.postDelayed(realignTask, 260);
                Log.i(TAG, "tile top align waiting stable: baseTop=" + baseTop
                        + " target=" + target + " landscape=" + landscape);
                return;
            }
            float wanted = target - baseTop;
            if (Math.abs(cur - wanted) > 0.5f) {
                panel.setTranslationY(wanted);
                TouchTrace.ev("TILE_ALIGN", "landscape=" + landscape + " baseTop=" + baseTop
                        + " target=" + target + " translationY=" + TouchTrace.fmt(wanted));
                Log.i(TAG, "tile top align landscape=" + landscape + " baseTop=" + baseTop
                        + " target=" + target + " translationY=" + wanted);
            }
            tileAlignDone = true;
        } catch (Throwable t) {
            Log.w(TAG, "applyTileTopMargin failed", t);
        }
    }

    private View findMainPanel(View wv) {
        try {
            Context ctx = wv.getContext();
            int panelId = ctx.getResources().getIdentifier("main_panel", "id", PLUGIN_PKG);
            if (panelId == 0) return null;
            View panel = panelContainer != null ? panelContainer.findViewById(panelId) : null;
            if (panel == null) {
                View root = wv.getRootView();
                panel = root != null ? root.findViewById(panelId) : null;
            }
            return panel;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 跨所有 SystemUI 窗口（含 shade header 等独立窗口）查找视图。 */
    private static View findGlobalViewById(int id) {
        if (id == 0) return null;
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object viewsObj = f.get(inst);
            if (viewsObj instanceof java.util.List) {
                java.util.List<?> views = (java.util.List<?>) viewsObj;
                for (int i = views.size() - 1; i >= 0; i--) {
                    Object o = views.get(i);
                    if (!(o instanceof View)) continue;
                    View r = ((View) o).findViewById(id);
                    if (r != null && r.getVisibility() == View.VISIBLE) return r;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 检测完成并写入配置后重启 SystemUI，使固定边距在下次启动时生效。 */
    private void restartSystemUi() {
        try {
            Log.i(TAG, "restart SystemUI for fixed margins");
            android.os.Process.killProcess(android.os.Process.myPid());
        } catch (Throwable t) {
            Log.w(TAG, "restart SystemUI failed", t);
        }
    }

    /** 量到一次右侧面板的固定宽度后缓存（同一 SystemUI 进程内不再改变）。 */
    private void tryLockPanelWidth(Context ctx, View wv) {
        if (fixedPanelWidth > 0) return;
        try {
            if (panelContainer != null && panelContainer.getWidth() > 0) {
                fixedPanelWidth = panelContainer.getWidth();
                Log.i(TAG, "fixed panel width=" + fixedPanelWidth
                        + " left=" + relativeLeft(panelContainer, wv) + " wvW=" + wv.getWidth());
            }
        } catch (Throwable t) {
            Log.w(TAG, "lock panel width failed", t);
        }
    }

    /** 右侧面板 main_panel 可见子视图的最右边缘（相对 wv 左边）。仅首次检测时调用一次。 */
    private int findPanelMaxRight(View wv) {
        try {
            View panel = findMainPanel(wv);
            if (!(panel instanceof ViewGroup)) return -1;
            ViewGroup vg = (ViewGroup) panel;
            // 用布局坐标（getLeft/getRight 链，不含动画 translation/scale）：
            // 展开动画中窗口坐标会偏移（实测 420ms 时偏 38px），布局值始终稳定。
            int base = relativeLeft(vg, wv);
            int maxRight = -1;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c.getWidth() <= 0 || c.getHeight() <= 0) continue;
                int right = base + c.getRight();
                if (right > maxRight) maxRight = right;
            }
            return maxRight;
        } catch (Throwable t) {
            return -1;
        }
    }

    private FrameLayout.LayoutParams buildLayoutParams(View wv) {
        Context ctx = wv.getContext();
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int w = wv.getWidth() > 0 ? wv.getWidth() : dm.widthPixels;
        // 左边距 = 配置里记录的右侧卡片右边距（首次下拉时检测一次并持久化，不动态测量）
        int margin = activeMargin(ctx, wv);
        // 宽度用屏幕尺寸、固定边距与启动时固定的面板宽度计算，不依赖动画中途的面板实时布局
        int panelWidth = fixedPanelWidth > 0 ? fixedPanelWidth : dp(ctx, 330);
        int panelLeft = w - margin - panelWidth;
        if (panelLeft < w * 0.35f) panelLeft = Math.round(w * 0.70f);
        int available = Math.max(dp(ctx, 220), panelLeft - margin * 2);
        int width = Math.min(available, dp(ctx, 520));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        // root 自身左 padding 2dp，这里扣掉后卡片的视觉左缘正好等于 margin
        lp.leftMargin = Math.max(0, margin - dp(ctx, 2));
        // 位置完全由配置决定（SystemUI 启动读一次，之后进程内固定）；配置缺值才用默认值，绝不临时去测
        boolean landscape = wv.getWidth() >= wv.getHeight();
        int fixedTop = landscape ? topMarginLandscape : topMarginPortrait;
        lp.topMargin = fixedTop > 0 ? fixedTop : dp(ctx, 18);
        lp.bottomMargin = dp(ctx, 24);
        return lp;
    }

    private static int relativeLeft(View child, View ancestor) {
        int x = 0;
        View cur = child;
        while (cur != null && cur != ancestor) {
            x += cur.getLeft();
            android.view.ViewParent p = cur.getParent();
            if (!(p instanceof View)) break;
            cur = (View) p;
        }
        return x;
    }

    /**
     * 通知触摸现在由 NotificationOverlayView.dispatchTouchEvent 全权接管（复刻区域内的事件不再走原生），
     * 这里只需要在原生 onInterceptTouchEvent 里放行（返回 false 不拦截），保证事件能到达 overlay。
     * 实际上 overlay 是窗口的子视图，事件本来就会先到它；这个 hook 只作为兜底：对落在复刻区域内的
     * 事件一律不拦截。
     */
    boolean shouldBypassNativeIntercept(View wv, MotionEvent ev) {
        NotificationOverlayView ov = overlay;
        if (ov == null || ov.getParent() != wv || ev == null) return false;
        return ov.containsRawPoint(ev.getRawX(), ev.getRawY());
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}

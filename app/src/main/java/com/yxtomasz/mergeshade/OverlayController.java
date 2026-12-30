package com.yxtomasz.mergeshade;

import android.content.Context;
import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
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
    /** Wait this long for SystemUI's NodeSpecBuilder before collecting a fresh important item. */
    private static final long NATIVE_TREE_GRACE_MS = 1200L;

    private static final OverlayController INSTANCE = new OverlayController();

    static OverlayController get() {
        return INSTANCE;
    }

    private final Handler main = new Handler(Looper.getMainLooper());

    private NotificationOverlayView overlay;
    /** 顶部标题栏的独立前景宿主：挂在窗口根视图最后，层级高于原生 header_clip/headerForeground。 */
    private FrameLayout headerLayer;
    private ViewGroup headerLayerRoot;
    private ViewTreeObserver headerLayerObserver;
    private View windowView;
    private View panelContainer;
    private boolean pluginReady;
    private final RefreshDispatchGate refreshGate = new RefreshDispatchGate();
    private String lastNativeLagKey;
    /** Native control-center stretch in px, mirrored to the whole overlay. */
    private float nativeStretchY;
    private boolean nativeStretchActive;
    /** True after the control center fully collapsed reset was projected once. */
    private boolean panelCollapseResetDone;
    /** After a dismiss animation, poll the snapshot until the system actually removed that key. */
    private String fastDismissKey;
    private long fastDismissDeadline;
    private int fastDismissAttempts;
    private boolean attachScheduled;
    private int lastLoggedHeight = -1;

    private volatile float lastExpansion;
    private ControlCenterExpandHandoff expandHandoff;
    private ControlCenterWindowTouchBridge controlCenterTouchBridge;
    /** Native status-bar clock view, the start point of the large-clock pull-down animation. */
    private View statusBarClockView;
    /** True while our big clock is shown and the original status-bar clock is force-hidden. */
    private boolean statusBarClockSuppressed;
    private long statusBarClockLastLookup;
    /**
     * A horizontal gesture was handed to ControlCenterWindowViewImpl and its native hierarchy
     * (ShadeSwitch) now owns the window transition. Suppress local appearance animations while
     * that sibling transition runs. Vertical ExpandController handoffs must not set this:
     * their list animation is the native appearance-threshold callback, not a progress mirror.
     */
    private boolean touchExpandMirroring;
    private volatile boolean panelVisibleFlag;
    private volatile boolean panelAppearance;
    private boolean panelExpanded;
    /**
     * Row entry/reflow animations belong to a fully visible, settled notification
     * list. While the panel is hidden or still expanding, updates must land on
     * their final geometry so opening the panel never replays list animations.
     */
    private boolean suppressNextRowAnimation;
    private boolean consumingManageOutside;
    /** Last observed lockscreen state; overlay column must stay hidden while locked. */
    private boolean keyguardLocked;
    private boolean keyguardStateKnown;

    // SystemUI 启动后第一次附加窗口时从配置同步读取一次，之后固定使用。
    private boolean startupConfigLoaded;

    /** 状态栏下滑任意位置是否进入控制中心（启动时读一次配置，固定使用）。 */
    private volatile boolean fullStatusBarControlCenter;
    /** 通知页左上角时间右侧是否显示通知总数量（启动读一次，固定使用）。 */
    private volatile boolean showNotificationCount = false;
    /** 越界拖动阻尼系数（通知移动距离 / 手指越界距离），系统默认 0.4；越大越跟手。 */
    private volatile float overscrollDragFactor = (float) ConfigStore.DEFAULT_OVERSCROLL_DRAG_FACTOR;
    /** App「触摸测试记录」开关：true 时在通知标题旁显示录制按钮（启动读一次）。 */
    private volatile boolean touchLogEnabled;
    private float lastTraceExpansionQuant = -1f;
    /** IM 头像显示方式：0=不显示 / 1=APP图标位置 / 2=右侧（启动读一次，改后重启 SystemUI 生效）。 */
    private volatile int avatarDisplayMode = ConfigStore.AVATAR_MODE_ICON;
    private volatile int mediaControlStyle = ConfigStore.MEDIA_STYLE_MINIMAL;
    private boolean moduleReceiverRegistered;
    // 右侧控制中心面板宽度：启动后第一次量到就固定（同一设备横竖屏相同），之后不再变化
    private int fixedPanelWidth = -1;
    private int lastLayoutW = -1;
    private int lastLayoutH = -1;

    /** 每帧绘制前把叠加层自身的入场动画与管理态 fade 同步到标题栏前景层。 */
    private final ViewTreeObserver.OnPreDrawListener headerLayerSync =
            new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    syncHeaderLayerState();
                    return true;
                }
            };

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
            refreshGate.beginRun();
            refreshNow();
        }
    };

    private final Runnable fastDismissRecovery = new Runnable() {
        @Override
        public void run() {
            if (fastDismissKey == null) return;
            String key = fastDismissKey;
            fastDismissKey = null;
            NotificationOverlayView ov = overlay;
            if (ov != null) ov.recoverPendingSwipeDismiss(key);
            scheduleRefresh();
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
                Log.i(TAG, "window size changed " + w + "x" + h);
                // 仅窗口尺寸/方向变化时按原生控制中心当前布局更新通知层位置
                updateLayout();
                // 尺寸/方向变化：等布局稳定后重新同步面板宽度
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
                overlay.dismissModalForPanelClose();
                overlay.animatePanelOut();
                overlay.hidePanelContainerWhenListGone();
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

    /** Lockscreen check uses the platform KeyguardManager bound to the overlay's SystemUI context. */
    private boolean readKeyguardLocked() {
        NotificationOverlayView ov = overlay;
        if (ov == null) return false;
        try {
            KeyguardManager km = (KeyguardManager) ov.getContext()
                    .getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable t) {
            Log.w(TAG, "keyguard state read failed", t);
            return false;
        }
    }

    /**
     * The overlay list is owned by MergeShade and must not appear on the lockscreen. Native
     * lockscreen notifications remain untouched; only our self-drawn column is hidden.
     * Called on attach, appearance callbacks and screen/lock broadcasts.
     */
    void refreshKeyguardVisibility() {
        NotificationOverlayView ov = overlay;
        if (ov == null) return;
        boolean locked = readKeyguardLocked();
        if (keyguardStateKnown && locked == keyguardLocked) return;
        keyguardStateKnown = true;
        keyguardLocked = locked;
        Log.i(TAG, "keyguard state: locked=" + locked);
        if (locked) {
            if (ov.isManaging()) ov.dismissModalForPanelClose();
            ov.resetHiddenState();
            setOriginalStatusBarClockHidden(false);
            panelExpanded = false;
            // Lockscreen shade callbacks are not our notification-center expansion. Drop
            // those cached flags so unlocking cannot replay a stale animatePanelIn.
            panelAppearance = false;
            panelVisibleFlag = false;
        }
        refreshHeaderClipTrigger();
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
            expandHandoff = ControlCenterExpandHandoff.bindFromWindow(wv);
            controlCenterTouchBridge = ControlCenterWindowTouchBridge.bind(wv);
            Context ctx = wv.getContext();
            DataStore.setContext(ctx);
            // SystemUI 启动后第一次附加窗口：同步读一次配置，之后本进程固定使用
            loadConfigAtStartup(wv, ctx);
            registerModuleReceiver(wv, ctx);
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
                    if (item != null && item.key != null) {
                        fastDismissKey = item.key;
                        fastDismissDeadline = SystemClock.uptimeMillis() + 1200L;
                        fastDismissAttempts = 0;
                        main.removeCallbacks(fastDismissRecovery);
                        main.postDelayed(fastDismissRecovery, 1200L);
                        DataStore.cancel(item);
                    } else {
                        DataStore.cancel(item);
                        scheduleRefresh();
                    }
                }

                @Override
                public void onDismissGroup(java.util.List<String> notificationKeys) {
                    DataStore.cancelKeys(notificationKeys);
                    scheduleRefresh();
                }

                @Override
                public void onDismissAll() {
                    // Delay DataStore.cancelAll until the staggered native-style
                    // clear-all animation has finished its last (topmost) row.
                    if (overlay != null && overlay.startClearAllAnimation(() -> {
                        DataStore.cancelAll();
                        scheduleRefresh();
                    })) {
                        return;
                    }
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
                public boolean beginExpandDrag() {
                    if (expandHandoff == null || !expandHandoff.isAvailable()) {
                        expandHandoff = ControlCenterExpandHandoff.bindFromWindow(windowView);
                    }
                    if (expandHandoff == null || !expandHandoff.isAvailable()) return false;
                    TouchTrace.ev("NSSL_EXPAND_BEGIN", expandHandoff.state());
                    return true;
                }

                @Override
                public void changeExpand(float deltaY, float distanceFromDown,
                                         boolean finalChange) {
                    if (expandHandoff == null) return;
                    expandHandoff.change(deltaY, distanceFromDown, finalChange);
                    TouchTrace.frame("NSSL_EXPAND_MOVE", "deltaY="
                            + TouchTrace.fmt(deltaY) + " distance="
                            + TouchTrace.fmt(distanceFromDown) + " final=" + finalChange
                            + " " + expandHandoff.state());
                }

                @Override
                public void finishExpandDrag(float velocityY) {
                    if (expandHandoff == null) {
                        return;
                    }
                    expandHandoff.finish(velocityY);
                    boolean appearing = expandHandoff.appearance();
                    NotificationOverlayView ov = overlay;
                    if (ov != null && appearing != panelExpanded) {
                        // The native appearance callback normally arrives while the finger is
                        // still down, at the same threshold as the control-center rows. If the
                        // release lands before its posted animation work runs, settle that same
                        // transition once here; the posted callback will then see the target
                        // state and not restart the animation.
                        if (!appearing) ov.dismissModalForPanelClose();
                        panelExpanded = appearing;
                        if (appearing) ov.animatePanelIn();
                        else ov.animatePanelOut();
                    }
                    TouchTrace.ev("NSSL_EXPAND_END", "velocityY="
                            + TouchTrace.fmt(velocityY) + " appearing=" + appearing + " "
                            + expandHandoff.state());
                    refreshHeaderClipTrigger();
                }

                @Override
                public float maxExpandVelocity() {
                    return expandHandoff != null
                            ? expandHandoff.maxVelocity() : Float.MAX_VALUE;
                }

                @Override
                public boolean forwardToControlCenterPanel(MotionEvent event) {
                    return OverlayController.this.forwardToControlCenterPanel(event);
                }

                @Override
                public void onRefreshRequested() {
                    scheduleRefresh();
                }
            });
            overlay.setOverscrollDragFactor(overscrollDragFactor);
            overlay.setTouchLogEnabled(touchLogEnabled);
            overlay.setAvatarDisplayMode(avatarDisplayMode);
            overlay.setMediaControlStyle(mediaControlStyle);
            overlay.setShowNotificationCount(showNotificationCount);
            overlay.initNotificationStack();
            overlay.setTopClipRequestListener(requested -> refreshHeaderClipTrigger());
            overlay.resetHiddenState();
            nativeStretchY = 0f;
            nativeStretchActive = false;
        panelCollapseResetDone = true;
        overlay.setPanelStretchTranslationY(0f);
            panelExpanded = false;

            int index = panelContainer != null
                    ? ((ViewGroup) wv).indexOfChild(panelContainer) + 1
                    : ((ViewGroup) wv).getChildCount();
            FrameLayout.LayoutParams lp = buildLayoutParams(wv);
            ((ViewGroup) wv).addView(overlay, index, lp);
            attachForegroundHeaderLayer(wv, overlay, lp);
            wv.addOnLayoutChangeListener(layoutListener);
            overlay.post(this::updateLayout);
            refreshKeyguardVisibility();
            refreshHeaderClipTrigger();
            if (!keyguardLocked) syncHeaderClockExpansion(overlay, lastExpansion);
            if (panelAppearance && !keyguardLocked) {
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
            HeaderClipTrigger.setNotificationRequest(false);
            removeForegroundHeaderLayer();
            if (overlay != null) overlay.setTopClipRequestListener(null);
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
        setOriginalStatusBarClockHidden(false);
        statusBarClockView = null;
        statusBarClockSuppressed = false;
        statusBarClockLastLookup = 0L;
        expandHandoff = null;
        controlCenterTouchBridge = null;
        touchExpandMirroring = false;
        fastDismissKey = null;
        nativeStretchY = 0f;
        nativeStretchActive = false;
        panelCollapseResetDone = true;
        panelExpanded = false;
        Log.i(TAG, "overlay detached");
    }

    /**
     * 把通知标题栏从 NotificationOverlayView 里取出，挂到窗口根视图的最后一个子层。
     * 原生 ShadeHeaderContainer（包含 header_clip 与顶部压暗的 headerForeground）是
     * ControlCenterWindowViewImpl 的后续兄弟；只有挂到共同根视图并放到最后，标题栏才能真正
     * 位于它们上面。这里添加的是透明普通 FrameLayout，不调用任何私有模糊接口。
     */
    private void attachForegroundHeaderLayer(View wv, NotificationOverlayView ov,
                                             FrameLayout.LayoutParams overlayLp) {
        if (headerLayer != null) return;
        View root = wv.getRootView();
        if (!(root instanceof FrameLayout)) {
            Log.w(TAG, "header foreground layer unavailable: root="
                    + (root == null ? "null" : root.getClass().getName()));
            return;
        }
        try {
            FrameLayout rootFrame = (FrameLayout) root;
            View header = ov.getTopHeaderView();
            FrameLayout layer = new FrameLayout(rootFrame.getContext());
            layer.setClickable(false);
            layer.setFocusable(false);
            layer.setClipChildren(false);
            layer.setClipToPadding(false);
            int sidePad = dp(rootFrame.getContext(), 2);
            layer.setPadding(sidePad + ov.getLeftEdgeExtensionPx(), 0, sidePad, 0);
            // 与原生顶部文字/图标处在同一顶层层级；Z 仅用于根视图内部的绘制/命中顺序，无背景无阴影。
            layer.setTranslationZ(1000f);

            ViewParent oldParent = header.getParent();
            if (oldParent instanceof ViewGroup) ((ViewGroup) oldParent).removeView(header);
            ViewGroup.LayoutParams raw = header.getLayoutParams();
            FrameLayout.LayoutParams hlp = raw instanceof FrameLayout.LayoutParams
                    ? (FrameLayout.LayoutParams) raw
                    : new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            hlp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            layer.addView(header, hlp);

            FrameLayout.LayoutParams llp = headerLayerParams(overlayLp);
            layer.setVisibility(View.INVISIBLE);
            layer.setAlpha(0f);
            layer.setPivotX(ov.getLeftEdgeExtensionPx());
            layer.setPivotY(0f);
            rootFrame.addView(layer, llp);
            rootFrame.bringChildToFront(layer);

            headerLayer = layer;
            headerLayerRoot = rootFrame;
            headerLayerObserver = rootFrame.getViewTreeObserver();
            headerLayerObserver.addOnPreDrawListener(headerLayerSync);
            syncHeaderLayerState();
            Log.i(TAG, "header foreground layer attached: parent=" + rootFrame.getClass().getName()
                    + " index=" + rootFrame.indexOfChild(layer) + " z=" + layer.getZ());
        } catch (Throwable t) {
            Log.e(TAG, "attach header foreground layer failed", t);
        }
    }

    private FrameLayout.LayoutParams headerLayerParams(FrameLayout.LayoutParams overlayLp) {
        int width = overlayLp != null && overlayLp.width > 0
                ? overlayLp.width : ViewGroup.LayoutParams.MATCH_PARENT;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                width, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.leftMargin = overlayLp != null ? Math.max(0, overlayLp.leftMargin) : 0;
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        return lp;
    }

    /** 叠加层尺寸/横竖屏位置变化时，让标题栏宿主保持与叠加层同宽同左缘。 */
    private void updateHeaderLayerLayout(FrameLayout.LayoutParams overlayLp) {
        FrameLayout layer = headerLayer;
        if (layer == null || overlayLp == null) return;
        ViewGroup.LayoutParams raw = layer.getLayoutParams();
        if (!(raw instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
        int width = overlayLp.width > 0 ? overlayLp.width : ViewGroup.LayoutParams.MATCH_PARENT;
        int left = Math.max(0, overlayLp.leftMargin);
        int sidePad = dp(layer.getContext(), 2);
        int leftPad = sidePad + (overlay != null ? overlay.getLeftEdgeExtensionPx() : 0);
        int rightPad = sidePad;
        if (lp.width == width && lp.height == ViewGroup.LayoutParams.MATCH_PARENT
                && lp.leftMargin == left && lp.topMargin == 0 && lp.bottomMargin == 0
                && lp.gravity == (Gravity.TOP | Gravity.START)
                && layer.getPaddingLeft() == leftPad && layer.getPaddingRight() == rightPad) return;
        lp.width = width;
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.leftMargin = left;
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        layer.setLayoutParams(lp);
        layer.setPadding(leftPad, layer.getPaddingTop(), rightPad, layer.getPaddingBottom());
    }

    /**
     * 标题栏离开叠加层父级后不会再自动继承 overlay 入场缩放、位移、淡入淡出以及 root 的
     * 管理态淡出。每帧绘制前复制最终有效状态；不改变 listContainer 的顶部越界 translationY，
     * 因此“顶部下拉时标题随列表一起回弹”的逻辑仍由 NotificationOverlayView 原样控制。
     */
    private void syncHeaderLayerState() {
        FrameLayout layer = headerLayer;
        NotificationOverlayView ov = overlay;
        if (layer == null || ov == null) return;

        // 控制中心 ⇄ 原生通知中心切换时，原生 ShadeSwitchController 会平移/淡出
        // controlCenter.getContainer()（content_container，是 ControlCenterWindowViewImpl
        // 的祖先，不是通知列表的父 View）。列表和右侧磁贴继承了这个祖先变换，标题栏宿主
        // 挂在窗口根上不会自动继承；这里把 overlay 到根之间的祖先 translation/alpha 合并进来。
        boolean ancestorsVisible = true;
        float ancestorAlpha = 1f;
        float ancestorTx = 0f;
        float ancestorTy = 0f;
        ViewParent parent = ov.getParent();
        while (parent instanceof View && parent != headerLayerRoot) {
            View ancestor = (View) parent;
            if (ancestor.getVisibility() != View.VISIBLE) {
                ancestorsVisible = false;
                break;
            }
            ancestorAlpha *= ancestor.getAlpha();
            ancestorTx += ancestor.getTranslationX();
            ancestorTy += ancestor.getTranslationY();
            parent = ancestor.getParent();
        }

        int visibility = ov.isHeaderLayerVisible() && ancestorsVisible
                ? View.VISIBLE : View.INVISIBLE;
        if (layer.getVisibility() != visibility) layer.setVisibility(visibility);
        float alpha = ov.getHeaderLayerAlpha() * ancestorAlpha;
        if (layer.getAlpha() != alpha) layer.setAlpha(alpha);
        float sx = ov.getScaleX();
        float sy = ov.getScaleY();
        float tx = ov.getTranslationX() + ancestorTx;
        float ty = ov.getTranslationY() + ancestorTy;
        if (layer.getPivotX() != ov.getLeftEdgeExtensionPx()) {
            layer.setPivotX(ov.getLeftEdgeExtensionPx());
        }
        if (layer.getPivotY() != 0f) layer.setPivotY(0f);
        if (layer.getScaleX() != sx) layer.setScaleX(sx);
        if (layer.getScaleY() != sy) layer.setScaleY(sy);
        if (layer.getTranslationX() != tx) layer.setTranslationX(tx);
        if (layer.getTranslationY() != ty) layer.setTranslationY(ty);
    }

    private void removeForegroundHeaderLayer() {
        if (headerLayerObserver != null) {
            try {
                if (headerLayerObserver.isAlive()) {
                    headerLayerObserver.removeOnPreDrawListener(headerLayerSync);
                }
            } catch (Throwable ignored) {
            }
        }
        headerLayerObserver = null;
        FrameLayout layer = headerLayer;
        headerLayer = null;
        if (layer != null && layer.getParent() instanceof ViewGroup) {
            ((ViewGroup) layer.getParent()).removeView(layer);
        }
        headerLayerRoot = null;
    }

    void scheduleNativeListRefresh() {
        scheduleRefresh();
    }

    /**
     * Native BrightnessSliderController.mirrorLifecycle changed.
     * The native rows/header and the window blur are already driven by this exact lifecycle
     * (SpreadRowsAnimator / MainPanelHeaderController / BlurController).  Our notification
     * column is outside that row tree, so mirror the same hide/show transition here.
     */
    void onBrightnessMirrorState(boolean hidden) {
        NotificationOverlayView ov = overlay;
        Log.i(TAG, "brightness mirror state hidden=" + hidden + " overlay=" + (ov != null));
        if (ov != null) ov.animateBrightnessMirror(hidden);
    }

    void scheduleRefresh() {
        if (!pluginReady) return;
        if (!isPanelFullyExpanded()) {
            // The change arrived while the panel was hidden or still expanding.
            // Even if the task itself is delayed (native capture, touch gate),
            // its first render must be the already-settled list.
            suppressNextRowAnimation = true;
        }
        // 合并同一窗口内的多次原生绑定/监听请求。已经有一个待执行任务时，
        // 新请求只等待该任务读取最新快照，不能把 220ms deadline 不断后移。
        if (!refreshGate.request()) return;
        main.removeCallbacks(refreshTask);
        long delay = fastDismissKey != null
                && SystemClock.uptimeMillis() < fastDismissDeadline ? 16L : 220L;
        main.postDelayed(refreshTask, delay);
    }

    private boolean isPanelFullyExpanded() {
        return panelExpanded && panelAppearance && lastExpansion >= 0.999f && !keyguardLocked;
    }

    /**
     * Native control-center stretch callback (px, already the same value the
     * plugin's header container consumes). Mirrors it to the whole overlay so
     * the module header and list share one panel-level transform.
     */
    void onStretchHeightChanged(float stretch) {
        if (keyguardLocked) return;
        applyNativeStretch(stretch);
        syncRowExpandInputs();
    }

    /**
     * Raw expand height supplies the common smallTransY offset from the
     * native changeExpand formula. The index-dependent bigTransY term stays
     * out of this branch so overscroll cannot change row spacing.
     */
    private void syncRowExpandInputs() {
        NotificationOverlayView ov = overlay;
        if (ov != null && expandHandoff != null) {
            ov.setRowExpandInputs(expandHandoff.expandHeight());
        }
    }

    private void applyNativeStretch(float stretch) {
        float value = Math.max(0f, stretch);
        nativeStretchY = value;
        boolean active = value > 0.5f;
        if (active != nativeStretchActive) {
            nativeStretchActive = active;
            Log.i(TAG, "native stretch active=" + active + " value=" + value);
        }
        NotificationOverlayView ov = overlay;
        if (ov != null) ov.setPanelStretchTranslationY(value);
    }

    /** 原生控制中心展开比例变化（仅记录，供排查）。 */
    void onExpansionChanged(final float expansion) {
        float prev = lastExpansion;
        lastExpansion = expansion;
        syncRowExpandInputs();
        if (expansion > 0.0001f) {
            panelCollapseResetDone = false;
        }
        // Do not query KeyguardManager from this per-frame expansion callback: that is a
        // binder call to system_server and a continuous drag/animation would send dozens of
        // them per second (ActivityManager killed SystemUI for "Too many Binders to SYSTEM").
        // The keyguard state is refreshed by the screen broadcasts and by the two low-rate
        // appearance/visibility callbacks instead.
        if (keyguardLocked) {
            applyNativeStretch(0f);
            refreshHeaderClipTrigger();
            return;
        }
        NotificationOverlayView ov = overlay;
        if (ov != null) syncHeaderClockExpansion(ov, expansion);
        if (touchExpandMirroring && ov != null) {
            // Only the horizontal hierarchy handoff owns the window transform per frame.
            ov.setPanelExpansionFromNative(expansion);
        }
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
            // 展开动画真正结束：等面板稳定后再按右侧原生磁贴校准左侧列表 inset。
            main.removeCallbacks(realignTask);
            main.postDelayed(realignTask, 260);
        }
        if (prev >= 0.98f && expansion < 0.95f) {
            Log.i(TAG, "native expansion dropped " + prev + " -> " + expansion);
        }
        if (expansion <= 0.0001f && !panelAppearance) {
            if (ov != null) {
                // The list has no scale/alpha entrance of its own now: hide it
                // on the native zero-expansion frame, before the group reset
                // projects its collapsed state.
                ov.setPanelExpansionFromNative(0f);
            }
            maybeResetForPanelCollapse();
        }
        refreshHeaderClipTrigger();
    }

    /** 原生面板「出现态」切换（hook 回调，主线程）：true=真正展开显示，false=预拉/收起。 */
    void onAppearanceChanged(final boolean appearing) {
        refreshKeyguardVisibility();
        if (keyguardLocked) {
            applyNativeStretch(0f);
            Log.i(TAG, "keyguard locked: suppress self-drawn list appearance");
            refreshHeaderClipTrigger();
            return;
        }
        panelAppearance = appearing;
        if (appearing) {
            panelCollapseResetDone = false;
        }
        TouchTrace.ev("PANEL_APPEARANCE", "appearing=" + appearing
                + " visible=" + panelVisibleFlag + " expansion=" + TouchTrace.fmt(lastExpansion));
        Log.i(TAG, "panel appearance=" + appearing);
        if (touchExpandMirroring) {
            // A horizontal handoff is following the native ShadeSwitch transition (which is
            // inherited through the overlay's ancestors). Do not start a second transition.
            // Vertical ExpandController drags do not set this flag: they must cover the
            // native appearance threshold with the same in/out animation as other opens.
            refreshHeaderClipTrigger();
            return;
        }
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
                ov.dismissModalForPanelClose();
                if (panelExpanded) {
                    panelExpanded = false;
                    ov.animatePanelOut();
                }
                if (lastExpansion <= 0.0001f) {
                    ov.setPanelExpansionFromNative(0f);
                    maybeResetForPanelCollapse();
                }
            }
            refreshHeaderClipTrigger();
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
            if (ov.isManageExitingNow()) {
                // 退出收缩动画期间的新手势：立即收尾旧模态并把这次 DOWN 正常放行。
                ov.completeManageExitForNewTouch();
                consumingManageOutside = false;
                return false;
            }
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
        refreshKeyguardVisibility();
        if (keyguardLocked) {
            applyNativeStretch(0f);
            Log.i(TAG, "keyguard locked: suppress self-drawn list visible");
            refreshHeaderClipTrigger();
            return;
        }
        if (!visible) applyNativeStretch(0f);
        panelVisibleFlag = visible;
        TouchTrace.ev("PANEL_VISIBLE", "visible=" + visible + " appearance=" + panelAppearance);
        Log.i(TAG, "panel visible=" + visible);
        if (!visible) setOriginalStatusBarClockHidden(false);
        if (touchExpandMirroring) {
            refreshHeaderClipTrigger();
            return;
        }
        if (visible) {
            if (overlay != null) syncHeaderClockExpansion(overlay, lastExpansion);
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
                ov.dismissModalForPanelClose();
                if (panelExpanded) {
                    panelExpanded = false;
                    ov.animatePanelOut();
                }
                ov.setPanelExpansionFromNative(0f);
                ov.hidePanelContainerWhenListGone();
                maybeResetForPanelCollapse();
            }
            refreshHeaderClipTrigger();
        });
    }

    /**
     * Native collapses groups only when the notification stack's own expanded
     * height reaches zero: NotificationStackScrollLayout.setExpandedHeight()
     * calls setIsExpanded(false), whose change branch calls collapseGroups().
     * Bind that one-time reset to the control-center collapse signal instead of
     * this module's shorter list-out animation. A reversed open never reaches
     * zero and therefore keeps the group expanded, matching native.
     */
    private void maybeResetForPanelCollapse() {
        if (panelCollapseResetDone) return;
        NotificationOverlayView ov = overlay;
        if (ov == null) return;
        panelCollapseResetDone = true;
        ov.onPanelFullyCollapsed();
        Log.i(TAG, "panel collapsed reset: expansion=" + lastExpansion
                + " visible=" + panelVisibleFlag);
    }

    /** Hook from ControlCenterExpandController.notifyExpansionChanged's receiver. */
    void onControlCenterExpandController(Object controller) {
        if (controller == null) return;
        if (expandHandoff != null && expandHandoff.target() == controller) return;
        ControlCenterExpandHandoff bound =
                ControlCenterExpandHandoff.fromController(controller, windowView);
        if (bound != null) {
            expandHandoff = bound;
            Log.i(TAG, "ControlCenterExpandController handoff bound: " + bound.state());
        }
    }

    /**
     * Stage 4 horizontal delegate: replay the original DOWN/pre-MOVEs/current MOVE to the
     * ControlCenter hierarchy's external-touch entry. Its MainPanelTouchController then cancels
     * the expand gesture / sets allowInterceptSwitchEvent or invokes its own switch flow.
     * Vertical empty-area and content gestures never use this path.
     */
    boolean forwardToControlCenterPanel(MotionEvent event) {
        ControlCenterWindowTouchBridge bridge = controlCenterTouchBridge;
        if (bridge == null) {
            bridge = ControlCenterWindowTouchBridge.bind(windowView);
            controlCenterTouchBridge = bridge;
        }
        if (bridge == null) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) touchExpandMirroring = true;
        float heldExpansion = lastExpansion;
        bridge.dispatch(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touchExpandMirroring = false;
            NotificationOverlayView ov = overlay;
            if (ov != null) {
                // onExpandFinish writes the final 0/1 synchronously. Restore the last
                // finger-followed value, then let the existing visual shell settle from it.
                ov.setPanelExpansionFromNative(heldExpansion);
                boolean appearing = expandHandoff != null && expandHandoff.appearance();
                if (appearing) {
                    panelExpanded = true;
                    ov.animatePanelIn();
                } else {
                    panelExpanded = false;
                    ov.animatePanelOut();
                    ov.hidePanelContainerWhenListGone();
                }
            }
            TouchTrace.ev("CC_PANEL_NATIVE_END", "action="
                    + TouchTrace.actionName(action) + " held="
                    + TouchTrace.fmt(heldExpansion) + " state="
                    + (expandHandoff == null ? "unbound" : expandHandoff.state()));
            refreshHeaderClipTrigger();
        }
        return true;
    }

    private void refreshNow() {
        NotificationOverlayView ov = overlay;
        if (ov == null) return;
        if (ov.isManaging()) {
            // 通知管理面板打开期间不重建列表，退出管理态时再刷新。
            // 用户要求：模态卡片里的进度条也要继续更新 → 把新快照的进度原位写回模态的模板 ProgressBar
            // + title/text（原生 ModalControllerImpl 没有更新入口，这是本工程额外保留的行为）。
            try {
                ov.applyLiveProgressWhileManaging(DataStore.snapshot());
            } catch (Throwable t) {
                Log.w(TAG, "live progress while managing failed", t);
            }
            return;
        }
        if (ov.isBusy()) {
            // 有卡片正在跟手拖动/滑出/回弹，等动画结束再重建列表，避免打断手势
            refreshGate.retain();
            main.removeCallbacks(refreshTask);
            main.postDelayed(refreshTask, 80);
            return;
        }
        try {
            List<DataStore.Item> items = DataStore.snapshot();
            String pendingNativeKey = StackEntryModel.pendingNativeCaptureKey(
                    NativeListBridge.models(), items, System.currentTimeMillis(),
                    NATIVE_TREE_GRACE_MS);
            if (pendingNativeKey != null) {
                // The notification listener snapshot arrived before SystemUI
                // captured the rebuilt native tree. Rendering now would show
                // the new item as a tail "更多通知" placeholder for one frame.
                if (!pendingNativeKey.equals(lastNativeLagKey)) {
                    lastNativeLagKey = pendingNativeKey;
                    Log.i(TAG, "refresh deferred: waiting for native tree capture key="
                            + pendingNativeKey);
                }
                refreshGate.retain();
                main.removeCallbacks(refreshTask);
                main.postDelayed(refreshTask, 32L);
                return;
            }
            lastNativeLagKey = null;
            boolean animateRows = !suppressNextRowAnimation && isPanelFullyExpanded();
            suppressNextRowAnimation = false;
            ov.setItems(items, animateRows);
            Log.i(TAG, "refresh: " + items.size() + " items, listener=" + DataStore.hasListener());
            updateLayout();
            refreshHeaderClipTrigger();
            if (fastDismissKey != null) {
                if (!DataStore.isTrackedNotificationKey(fastDismissKey)) {
                    fastDismissKey = null;
                    main.removeCallbacks(fastDismissRecovery);
                    fastDismissAttempts = 0;
                } else if (SystemClock.uptimeMillis() < fastDismissDeadline) {
                    // The swipe-out animation is already complete. Keep polling per frame
                    // until the asynchronous SystemUI removal reaches the snapshot, so the
                    // native reflow/refill starts immediately instead of after the 220ms
                    // coalescing debounce.
                    if (fastDismissAttempts < 6) {
                        fastDismissAttempts++;
                        refreshGate.retain();
                        main.removeCallbacks(refreshTask);
                        main.postDelayed(refreshTask, 16L);
                    }
                    // At most six self-scheduled snapshot polls: after a removal callback the
                    // normal snapshot clears this immediately. Bounding the fallback avoids
                    // issuing an unbounded getActiveNotifications/getCurrentRanking binder
                    // burst if the system keeps a key listed for longer; the 1.2s recovery
                    // timer remains the final fallback.
                } else {
                    String key = fastDismissKey;
                    fastDismissKey = null;
                    ov.recoverPendingSwipeDismiss(key);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "refresh failed", t);
        }
    }

    /**
     * 只有面板完整展开、叠加层可见且仍在主面板时，才把通知列表的顶部滚动门控交给
     * 原生 ShadeHeaderClipController 的同一个 clipAnimator。原生自己的滚动门控始终保留。
     */
    private void refreshHeaderClipTrigger() {
        NotificationOverlayView ov = overlay;
        boolean active = ov != null && panelAppearance && panelExpanded && panelVisibleFlag
                && lastExpansion >= 0.999f
                && ov.getVisibility() == View.VISIBLE
                && ov.isTopClipRequested();
        HeaderClipTrigger.setNotificationRequest(active);
    }

    private void updateLayout() {
        View wv = windowView;
        NotificationOverlayView ov = overlay;
        if (wv == null || ov == null) return;
        try {
            if (wv.getWidth() <= 0 || wv.getHeight() <= 0) return;
            FrameLayout.LayoutParams nlp = buildLayoutParams(wv);
            updateHeaderLayerLayout(nlp);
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

    /** 展开/旋转稳定后同步当前面板宽度；通知层位置直接跟随原生控制中心布局。 */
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
            fullStatusBarControlCenter = cfg.optBoolean(ConfigStore.KEY_CONTROL_CENTER_FULL_STATUSBAR, false);
            showNotificationCount = cfg.optBoolean(ConfigStore.KEY_SHOW_NOTIFICATION_COUNT, false);
            overscrollDragFactor = (float) cfg.optDouble(ConfigStore.KEY_OVERSCROLL_DRAG_FACTOR,
                    ConfigStore.DEFAULT_OVERSCROLL_DRAG_FACTOR);
            avatarDisplayMode = cfg.optInt(ConfigStore.KEY_AVATAR_DISPLAY_MODE, ConfigStore.AVATAR_MODE_ICON);
            mediaControlStyle = ConfigStore.normalizeMediaStyle(
                    cfg.optInt(ConfigStore.KEY_MEDIA_CONTROL_STYLE, ConfigStore.MEDIA_STYLE_MINIMAL));
            Log.i(TAG, "startup config fixed: fullStatusBarCC=" + fullStatusBarControlCenter
                    + " showCount=" + showNotificationCount
                    + " cost=" + (android.os.SystemClock.uptimeMillis() - t0) + "ms");
        } else {
            Log.w(TAG, "startup config unavailable: using defaults");
        }
    }

    /** 状态栏下滑时由控制中心热区 Hook 读取：true 时把原生热区扩为整条状态栏。 */
    boolean isFullStatusBarControlCenter() {
        return fullStatusBarControlCenter;
    }

    /** 监听 App 的探测、重启与触摸记录显示广播。 */
    private void registerModuleReceiver(View wv, Context ctx) {
        if (moduleReceiverRegistered) return;
        moduleReceiverRegistered = true;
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
                    String action = intent.getAction();
                    if (Intent.ACTION_SCREEN_OFF.equals(action)
                            || Intent.ACTION_SCREEN_ON.equals(action)
                            || Intent.ACTION_USER_PRESENT.equals(action)) {
                        main.post(OverlayController.this::refreshKeyguardVisibility);
                        return;
                    }
                    if (ConfigBridge.ACTION_PING.equals(action)) {
                        // 权限页/作用域检测：模块在 SystemUI 内回写 pong 时间戳（证明已激活且在作用域内）。
                        ConfigBridge.markPong(c, System.currentTimeMillis());
                    } else if (ConfigBridge.ACTION_REBOOT_SYSTEM.equals(action)) {
                        try {
                            android.os.PowerManager pm = (android.os.PowerManager)
                                    c.getSystemService(Context.POWER_SERVICE);
                            if (pm != null) pm.reboot("mergeshade_restart_system");
                        } catch (Throwable t) {
                            Log.e(TAG, "reboot system failed", t);
                        }
                    } else if (ConfigBridge.ACTION_RESTART_SYSTEMUI.equals(action)) {
                        Log.i(TAG, "restart SystemUI requested by app");
                        android.os.Process.killProcess(android.os.Process.myPid());
                    } else if (ConfigBridge.ACTION_TOUCH_LOG_VISIBILITY.equals(action)) {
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
            f.addAction(ConfigBridge.ACTION_RESTART_SYSTEMUI);
            f.addAction(ConfigBridge.ACTION_PING);
            f.addAction(ConfigBridge.ACTION_REBOOT_SYSTEM);
            f.addAction(ConfigBridge.ACTION_TOUCH_LOG_VISIBILITY);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            } else {
                app.registerReceiver(r, f);
            }
            Log.i(TAG, "module receiver registered");
        } catch (Throwable t) {
            moduleReceiverRegistered = false;
            Log.w(TAG, "register module receiver failed", t);
        }
    }

    /**
     * 在通知监听器已连接时提前注册广播接收器（早于控制中心窗口首次 attach）：
     * 这样权限检测页的 ACTION_PING、重启菜单在 SystemUI 重启后即可响应，无需先手动展开一次控制中心。
     */
    void registerEarlyReceiver(Context ctx) {
        registerModuleReceiver(null, ctx);
    }

    /** 当前方向原生控制中心卡片列距窗口右边的实际间距；读取失败时退回系统尺寸/20dp。 */
    private int activeMargin(Context ctx, View wv) {
        // Read the native control-center card column's real right inset from
        // the window edge. In the current layout main_panel is [2245,0]-[3128,2136]
        // inside a 3200px window -> 72px = 26dp. This is the same outer edge the
        // right-side control center uses; do not confuse it with the 14dp
        // MiuiQSContainer.sideMargins applied inside that column.
        try {
            View main = findMainPanel(wv);
            if (main != null && main.getWidth() > 0) {
                int[] mainLoc = new int[2];
                int[] wvLoc = new int[2];
                main.getLocationInWindow(mainLoc);
                wv.getLocationInWindow(wvLoc);
                int gap = (wvLoc[0] + wv.getWidth())
                        - (mainLoc[0] + main.getWidth());
                if (gap > 0 && gap < wv.getWidth() / 3) return gap;
            }
        } catch (Throwable t) {
            Log.w(TAG, "activeMargin read main_panel failed", t);
        }
        try {
            int side = wv.getResources().getDimensionPixelSize(
                    wv.getResources().getIdentifier("notification_side_paddings",
                            "dimen", "com.android.systemui"));
            int pad = wv.getResources().getDimensionPixelSize(
                    wv.getResources().getIdentifier("qs_panel_header_padding",
                            "dimen", "com.android.systemui"));
            if (side > 0 && pad > 0) return side + pad;
        } catch (Throwable ignored) { }
        return dp(ctx, 26);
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

    /** Resolve the native status-bar clock; cached across frames, re-created on window changes. */
    private View findStatusBarClockView() {
        if (statusBarClockView != null && statusBarClockView.isAttachedToWindow()
                && statusBarClockView.getHeight() > 0) {
            return statusBarClockView;
        }
        long now = SystemClock.uptimeMillis();
        if (statusBarClockLastLookup != 0L && now - statusBarClockLastLookup < 500L) {
            return null;
        }
        statusBarClockLastLookup = now;
        try {
            Context ctx = windowView != null ? windowView.getContext()
                    : (overlay != null ? overlay.getContext() : null);
            if (ctx == null) return null;
            int id = ctx.getResources().getIdentifier("clock", "id", "com.android.systemui");
            // Fallback for the current SystemUI build if the sibling resource table is not
            // visible from the plugin context: id/clock was 0x7f0b027d in its resources.
            if (id == 0) id = 0x7f0b027d;
            int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
            int screenH = ctx.getResources().getDisplayMetrics().heightPixels;
            java.util.List<View> candidates = new java.util.ArrayList<>();
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object viewsObj = f.get(inst);
            java.util.List<?> roots = (java.util.List<?>) viewsObj;
            View best = null;
            for (int i = roots.size() - 1; i >= 0; i--) {
                Object o = roots.get(i);
                if (!(o instanceof View)) continue;
                collectViewsById((View) o, id, candidates);
            }
            for (View c : candidates) {
                int[] loc = new int[2];
                c.getLocationOnScreen(loc);
                boolean inTopLeft = c.getHeight() > 0 && loc[0] >= 0 && loc[1] >= 0
                        && loc[0] <= screenW / 2 && loc[1] <= screenH / 4;
                Log.i(TAG, "clock candidate root=" + c.getRootView().getClass().getSimpleName()
                        + " view=" + c.getClass().getSimpleName() + " vis=" + c.getVisibility()
                        + " xy=" + loc[0] + "," + loc[1] + " w=" + c.getWidth()
                        + " h=" + c.getHeight()
                        + " inTopLeft=" + inTopLeft);
                if (inTopLeft && c.getRootView().getClass().getName().contains("StatusBar")) {
                    best = c;
                    break;
                }
                if (inTopLeft && best == null) best = c;
            }
            if (best != null) {
                statusBarClockView = best;
                int[] loc = new int[2];
                best.getLocationOnScreen(loc);
                Log.i(TAG, "clock pull-down source: " + best.getClass().getSimpleName()
                        + " root=" + best.getRootView().getClass().getSimpleName()
                        + " xy=" + loc[0] + "," + loc[1] + " w=" + best.getWidth()
                        + " h=" + best.getHeight()
                        + " id=0x" + Integer.toHexString(id));
            } else {
                Log.i(TAG, "clock pull-down source not found id=0x" + Integer.toHexString(id)
                        + " candidates=" + candidates.size());
            }
        } catch (Throwable t) {
            Log.w(TAG, "find status bar clock failed", t);
        }
        return statusBarClockView;
    }

    private static void collectViewsById(View view, int id, java.util.List<View> out) {
        if (view == null) return;
        if (view.getId() == id) out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectViewsById(group.getChildAt(i), id, out);
            }
        }
    }

    private void syncHeaderClockExpansion(NotificationOverlayView ov, float expansion) {
        if (ov == null) return;
        View clock = findStatusBarClockView();
        int x = 0;
        int y = 0;
        int w = 0;
        if (clock != null) {
            int[] loc = new int[2];
            clock.getLocationOnScreen(loc);
            x = loc[0];
            // Use the native status-bar clock's vertical center: our large TextView keeps its
            // fixed (taller) layout height and scales around its own center; aligning top edges
            // would make the p=0 glyph visibly higher than the small status-bar clock.
            y = loc[1] + clock.getHeight() / 2;
            w = clock.getWidth();
        }
        ov.setHeaderClockExpansion(expansion, x, y, w);
        setOriginalStatusBarClockHidden(expansion > 0.0001f);
    }

    /**
     * While our large clock is visible, hide the original status-bar clock immediately and
     * on its own (not as part of the status-bar alpha fade). Keep forcing it INVISIBLE while
     * expansion>0 because the native status bar may still run its own fade/restore animator.
     * Only restore when we were the one that hid it; p=0 no-ops in normal collapsed state.
     */
    private void setOriginalStatusBarClockHidden(boolean hidden) {
        View clock = statusBarClockView;
        if (hidden) {
            statusBarClockSuppressed = true;
            if (clock != null) {
                if (clock.getVisibility() != View.INVISIBLE) clock.setVisibility(View.INVISIBLE);
                if (clock.getAlpha() != 0f) clock.setAlpha(0f);
            }
        } else if (statusBarClockSuppressed) {
            statusBarClockSuppressed = false;
            if (clock != null) {
                clock.setAlpha(1f);
                clock.setVisibility(View.VISIBLE);
            }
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

    private FrameLayout.LayoutParams buildLayoutParams(View wv) {
        Context ctx = wv.getContext();
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int w = wv.getWidth() > 0 ? wv.getWidth() : dm.widthPixels;
        // 通知层左缘直接跟随右侧原生控制中心卡片列的实际右边距
        int margin = activeMargin(ctx, wv);
        // 宽度用屏幕尺寸、原生卡片列右边距与启动时固定的面板宽度计算，不依赖动画中途的面板实时布局
        int panelWidth = fixedPanelWidth > 0 ? fixedPanelWidth : dp(ctx, 330);
        int panelLeft = w - margin - panelWidth;
        if (panelLeft < w * 0.35f) panelLeft = Math.round(w * 0.70f);
        int available = Math.max(dp(ctx, 220), panelLeft - margin * 2);
        int contentWidth = Math.min(available, dp(ctx, 520));
        // 容器向左扩到屏幕边缘，但内容列的位置/宽度保持原样：
        // 多出的 leftExtension 由 overlay 内部 root 的左侧 padding 抵消。
        int leftExtension = Math.max(0, margin - dp(ctx, 2));
        int width = contentWidth + leftExtension;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        // overlay 本身贴屏幕左边；原模块左缘（margin - 2dp）改由 root 内部左侧 padding 承担。
        lp.leftMargin = 0;
        // Static native MiuiNotificationHeaderView geometry starts at the window
        // top; the clock block is placed by its own bottom/side constraints, so
        // no top offset is applied.
        // 叠加层自身铺满整个窗口高度；标题栏和列表顶部留白由 NotificationOverlayView
        // 按原生 header 高度与间距计算，不再使用已移除的边距配置。
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        if (overlay != null) {
            overlay.setLeftEdgeExtension(leftExtension);
        }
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
        if (ov == null || ov.getParent() != wv || ev == null
                || ov.getVisibility() != View.VISIBLE) return false;
        return ov.containsRawPoint(ev.getRawX(), ev.getRawY());
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}

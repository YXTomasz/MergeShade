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
    private volatile boolean showGroupHeaderAlways = false;
    /** 长按通知进入管理态时，标题后是否显示 " [APP名]"（配置项，启动读一次）。 */
    private volatile boolean showAppNameOnLongPress = false;
    /** 底部退出策略：true=手势开始时未到底部的这次滑动不触发退出；false=原有底部越界即退出。 */
    private volatile boolean bottomExitOnlyAtBottom = true;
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
    /** 富样式实验开关（启动时读一次配置，固定使用）。 */
    private volatile boolean richButtons = true;
    private volatile boolean richReply = true;
    private volatile boolean richPicture = true;
    private volatile boolean richMedia = true;
    private volatile boolean richProgress = true;
    private volatile boolean richInbox = true;
    private volatile boolean richMessaging = true;
    private volatile int mediaControlStyle = ConfigStore.MEDIA_STYLE_MINIMAL;
    private int savedMarginLandscape = -1;
    private int savedMarginPortrait = -1;
    private int savedListInsetLandscape = -1;
    private int savedListInsetPortrait = -1;
    private int detectMarginRetries;
    private int detectLayoutRetries;
    // 边距检测的稳定门：展开动画未结束时右侧日期中心还会移动，候选值要隔 250ms 读到两次一致才采信。
    private int detectStableTop = Integer.MIN_VALUE;
    private int detectStableDateCenter = Integer.MIN_VALUE;
    private int lastTopMeasureDateCenter = -1;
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
    /** 左侧通知列表顶部额外缩进（px），使第一个顶层通知块对齐右侧原生第一块磁贴；横竖屏各一份。 */
    private int listInsetLandscape = -1;
    private int listInsetPortrait = -1;
    private boolean listInsetCalibratedLandscape;
    private boolean listInsetCalibratedPortrait;
    /** 列表缩进对齐的稳定性检测：连续两次在稳定展开态只读测到同一右侧原生磁贴顶部才应用并锁定。 */
    private int tileAlignCandidate = Integer.MIN_VALUE;
    private boolean tileAlignDone;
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
                Log.i(TAG, "window size changed " + w + "x" + h
                        + " detectPending=" + detectPending
                        + " savedMargins=" + savedMarginLandscape + "/" + savedMarginPortrait
                        + " savedInsets=" + savedListInsetLandscape + "/" + savedListInsetPortrait);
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
            if (detectPending) armDetectRetry(300);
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
                public void onSwitchToNotificationCenterRequested() {
                    ShadeSwitchTrigger.switchToNativeNotificationCenter();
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
            overlay.setMediaControlStyle(mediaControlStyle);
            overlay.setShowNotificationCount(showNotificationCount);
            overlay.setTopClipRequestListener(requested -> refreshHeaderClipTrigger());
            overlay.resetHiddenState();
            panelExpanded = false;

            int index = panelContainer != null
                    ? ((ViewGroup) wv).indexOfChild(panelContainer) + 1
                    : ((ViewGroup) wv).getChildCount();
            FrameLayout.LayoutParams lp = buildLayoutParams(wv);
            ((ViewGroup) wv).addView(overlay, index, lp);
            attachForegroundHeaderLayer(wv, overlay, lp);
            wv.addOnLayoutChangeListener(layoutListener);
            overlay.post(this::updateLayout);
            refreshHeaderClipTrigger();
            if (panelAppearance) {
                panelExpanded = true;
                overlay.post(overlay::animatePanelIn);
            }
            scheduleRefresh();
            Log.i(TAG, "overlay attached: panelId=" + id + " panelFound=" + (panelContainer != null)
                    + " index=" + index + " width=" + lp.width);
            if (detectPending) armDetectRetry(300);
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
            layer.setPadding(sidePad, 0, sidePad, 0);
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
            layer.setPivotX(0f);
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
        if (lp.width == width && lp.height == ViewGroup.LayoutParams.MATCH_PARENT
                && lp.leftMargin == left && lp.topMargin == 0 && lp.bottomMargin == 0
                && lp.gravity == (Gravity.TOP | Gravity.START)) return;
        lp.width = width;
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.leftMargin = left;
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        layer.setLayoutParams(lp);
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
        if (layer.getPivotX() != 0f) layer.setPivotX(0f);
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

    void scheduleRefresh() {
        if (!pluginReady) return;
        main.removeCallbacks(refreshTask);
        // 尾部防抖：通知监听器短时间密集回调（例如媒体状态刷新风暴）时合并成一次快照/重建，
        // 避免每 ~130ms 重建整张列表导致 View/Animator 大量分配。代价是通知出现最多晚约 0.22s。
        main.postDelayed(refreshTask, 220);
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
            // 展开动画真正结束：等面板稳定后再按右侧原生磁贴校准左侧列表 inset。
            main.removeCallbacks(realignTask);
            main.postDelayed(realignTask, 260);
        }
        if (prev >= 0.98f && expansion < 0.95f) {
            Log.i(TAG, "native expansion dropped " + prev + " -> " + expansion);
        }
        refreshHeaderClipTrigger();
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
            refreshHeaderClipTrigger();
        });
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
            main.removeCallbacks(refreshTask);
            main.postDelayed(refreshTask, 80);
            return;
        }
        try {
            List<DataStore.Item> items = DataStore.snapshot();
            ov.setItems(items);
            Log.i(TAG, "refresh: " + items.size() + " items, listener=" + DataStore.hasListener());
            updateLayout();
            refreshHeaderClipTrigger();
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
        applyListTopInset(wv);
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
            listInsetLandscape = cfg.optInt(ConfigStore.KEY_LIST_INSET_LANDSCAPE, -1);
            listInsetPortrait = cfg.optInt(ConfigStore.KEY_LIST_INSET_PORTRAIT, -1);
            listInsetCalibratedLandscape = cfg.optBoolean(
                    ConfigStore.KEY_LIST_INSET_CALIBRATED_LANDSCAPE, false);
            listInsetCalibratedPortrait = cfg.optBoolean(
                    ConfigStore.KEY_LIST_INSET_CALIBRATED_PORTRAIT, false);
            savedMarginLandscape = marginLandscape;
            savedMarginPortrait = marginPortrait;
            // 只在 App 主动发过检测请求时才会进入检测；配置缺值不自动触发
            detectPending = cfg.optBoolean(ConfigStore.KEY_DETECT_REQUESTED, false);
            showGroupHeaderAlways = cfg.optBoolean(ConfigStore.KEY_SHOW_GROUP_HEADER_ALWAYS, false);
            showAppNameOnLongPress = cfg.optBoolean(ConfigStore.KEY_SHOW_APP_NAME_ON_LONG_PRESS, false);
            bottomExitOnlyAtBottom = cfg.optBoolean(ConfigStore.KEY_BOTTOM_EXIT_ONLY_AT_BOTTOM, true);
            fullStatusBarControlCenter = cfg.optBoolean(ConfigStore.KEY_CONTROL_CENTER_FULL_STATUSBAR, false);
            showNotificationCount = cfg.optBoolean(ConfigStore.KEY_SHOW_NOTIFICATION_COUNT, false);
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
            mediaControlStyle = ConfigStore.normalizeMediaStyle(
                    cfg.optInt(ConfigStore.KEY_MEDIA_CONTROL_STYLE, ConfigStore.MEDIA_STYLE_MINIMAL));
            Log.i(TAG, "startup config fixed: left=" + marginLandscape
                    + " top=" + topMarginLandscape
                    + " listInset=" + listInsetLandscape + "/" + listInsetPortrait
                    + " calibrated=" + listInsetCalibratedLandscape + "/" + listInsetCalibratedPortrait
                    + " detectPending=" + detectPending
                    + " fullStatusBarCC=" + fullStatusBarControlCenter
                    + " showCount=" + showNotificationCount
                    + " cost=" + (android.os.SystemClock.uptimeMillis() - t0) + "ms");
        } else {
            Log.w(TAG, "startup config unavailable: fixed fallback, no detection");
            detectPending = false;
        }
    }

    /** 状态栏下滑时由控制中心热区 Hook 读取：true 时把原生热区扩为整条状态栏。 */
    boolean isFullStatusBarControlCenter() {
        return fullStatusBarControlCenter;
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
                    } else if (ConfigBridge.ACTION_CANCEL_DETECT.equals(intent.getAction())) {
                        onDetectCancelled();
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
            f.addAction(ConfigBridge.ACTION_CANCEL_DETECT);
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
        savedListInsetLandscape = -1;
        savedListInsetPortrait = -1;
        detectMarginRetries = 0;
        detectLayoutRetries = 0;
        detectStableTop = Integer.MIN_VALUE;
        detectStableDateCenter = Integer.MIN_VALUE;
        lastTopMeasureDateCenter = -1;
        restartScheduled = false;
        // 检测由 App 在前台发起（此时控制中心已收起）：清掉旧进程残留的展开状态，
        // 防止旋转/收起动画的旧值让测量在面板没有真正展开时触发。
        lastExpansion = 0f;
        panelAppearance = false;
        panelExpanded = false;
        detectPending = true;
        Log.i(TAG, "detect requested by App: pending landscape & portrait (layout stays fixed="
                + marginLandscape + "/" + marginPortrait + ")");
        armDetectRetry(300);
    }

    /** App 超时或用户改为手动填值：丢弃内存里的待检测状态和已排队的重测任务。 */
    private void onDetectCancelled() {
        detectPending = false;
        detectMarginRetries = 0;
        detectLayoutRetries = 0;
        detectStableTop = Integer.MIN_VALUE;
        detectStableDateCenter = Integer.MIN_VALUE;
        lastTopMeasureDateCenter = -1;
        if (detectMarginTask != null) main.removeCallbacks(detectMarginTask);
        Log.i(TAG, "detect cancelled by App: pending=false (layout stays fixed="
                + marginLandscape + "/" + topMarginLandscape + ")");
    }

    /**
     * 检测未完成时保持一个轻量轮询：不依赖之后是否还有 appearance / expansion / realign 回调。
     * 尤其是测完一个方向、旋转到另一个方向后，之前只靠 UI 事件驱动，回调没来检测就断在半路。
     */
    private void armDetectRetry(long delayMs) {
        if (detectMarginTask != null) main.removeCallbacks(detectMarginTask);
        detectMarginTask = () -> {
            View current = windowView;
            if (current != null) maybeDetectMargin(current);
        };
        main.postDelayed(detectMarginTask, delayMs);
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
        if (!panelAppearance) { armDetectRetry(300); return; }
        if (wv.getWidth() <= 0 || wv.getHeight() <= 0) { armDetectRetry(300); return; }
        // 只在面板完全展开、没有越界跟手时测量（坐标稳定）
        if (lastExpansion < 0.99f) { armDetectRetry(300); return; }
        final boolean landscape = wv.getWidth() >= wv.getHeight();
        final int have = landscape ? savedMarginLandscape : savedMarginPortrait;
        final int haveListInset = landscape ? savedListInsetLandscape : savedListInsetPortrait;
        if (have > 0 && haveListInset >= 0) {
            detectMarginRetries = 0;
            // 当前方向已经测完，但另一个方向还没测：继续轮询。切换横竖屏时 UI 的 appearance/expansion
            // 回调可能不会再来一次，只靠 realignTask 触发会让检测在这里悄悄停住。
            armDetectRetry(400);
            return;
        }
        final int w = wv.getWidth();
        int maxRight = findPanelMaxRight(wv);
        int left = (maxRight > 0 && maxRight <= w) ? (w - maxRight) : -1;
        int top = measureTopMargin(wv);
        if (left <= 0 || left > w / 5 || top <= 0) {
            if (++detectMarginRetries <= 8) {
                armDetectRetry(180);
            } else {
                Log.w(TAG, "detect margins failed after retries left=" + left + " top=" + top);
                detectMarginRetries = 0;
                armDetectRetry(800);
            }
            return;
        }
        // 控制中心展开/入场动画期间右侧日期中心还在移动，此时算出的 top 只是动画中间态（日志里
        // 曾有 244 这种“收敛得很快但并不是 217”的读数）。同一个候选 top + dateCenter 隔 250ms
        // 连续读到两次一致，才允许应用和保存。
        if (top != detectStableTop || lastTopMeasureDateCenter != detectStableDateCenter) {
            detectStableTop = top;
            detectStableDateCenter = lastTopMeasureDateCenter;
            armDetectRetry(250);
            return;
        }
        // 先让本进程的固定布局采用刚测到的 left/top，再重排通知层，等布局稳定后测
        // 左侧第一个顶层通知块与右侧原生第一块磁贴的顶部差值，作为列表顶部额外缩进。否则首次安装
        // （配置仍为 -1）时会在 fallback 布局上测到错误的缩进。
        boolean fixedChanged = false;
        if (landscape) {
            if (marginLandscape != left) { marginLandscape = left; fixedChanged = true; }
            if (topMarginLandscape != top) { topMarginLandscape = top; fixedChanged = true; }
        } else {
            if (marginPortrait != left) { marginPortrait = left; fixedChanged = true; }
            if (topMarginPortrait != top) { topMarginPortrait = top; fixedChanged = true; }
        }
        if (fixedChanged) {
            // 必须先让候选 top 真正生效，下一轮量到的 title/date 和 listInset 才是同一套布局。
            // 达到重试上限也不能掉到下面的测量：否则会把「未应用的 top」和「旧布局量出的 listInset」
            // 拼成一对保存（上次 154 + 171 就是这样写坏的）。
            updateLayout();
            if (++detectLayoutRetries <= 5) {
                Log.i(TAG, "detect: applied provisional left=" + left + " top=" + top
                        + " to fixed layout before measuring listInset");
                armDetectRetry(450);
            } else {
                Log.w(TAG, "detect: top margin did not settle after retries; skip saving this round top=" + top);
                detectLayoutRetries = 0;
                armDetectRetry(800);
            }
            return;
        }
        detectLayoutRetries = 0;
        int listInset = measureListInset(wv);
        if (listInset < 0) {
            if (++detectMarginRetries <= 8) {
                armDetectRetry(180);
            } else {
                detectMarginRetries = 0;
                armDetectRetry(800);
            }
            return;
        }
        detectMarginRetries = 0;
        detectStableTop = Integer.MIN_VALUE;
        detectStableDateCenter = Integer.MIN_VALUE;
        if (landscape) savedMarginLandscape = left;
        else savedMarginPortrait = left;
        if (landscape) savedListInsetLandscape = listInset;
        else savedListInsetPortrait = listInset;
        final boolean complete = savedMarginLandscape > 0 && savedMarginPortrait > 0
                && savedListInsetLandscape >= 0 && savedListInsetPortrait >= 0;
        if (complete) restartScheduled = true;
        Log.i(TAG, "detected margins (" + (landscape ? "landscape" : "portrait") + ") left=" + left
                + " top=" + top + " listInset=" + listInset + " maxRight=" + maxRight + " w=" + w
                + " (saved only; current layout fixed " + marginLandscape + "/" + topMarginLandscape + ")");
        final Context appCtx;
        try {
            Context c = wv.getContext();
            appCtx = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        } catch (Throwable t) {
            if (complete) restartScheduled = false;
            armDetectRetry(500);
            return;
        }
        final int fLeft = left, fTop = top, fListInset = listInset;
        configIO.execute(() -> {
            boolean ok = ConfigBridge.saveMargins(appCtx, landscape, fLeft, fTop, fListInset, complete);
            Log.i(TAG, "save margins (" + (landscape ? "landscape" : "portrait")
                    + ") left=" + fLeft + " top=" + fTop + " listInset=" + fListInset
                    + " clearDetect=" + complete + " to config: " + ok);
            if (complete && ok) {
                Log.i(TAG, "both directions detected and saved; waiting for App to restart SystemUI after its 3s toast");
            }
        });
        if (!complete) armDetectRetry(400);
    }

    /**
     * 测上边距：让复刻区标题「通知」的中心对齐原生日期文本中心时的 topMargin 值。
     * 用当前已生效的 header offset 加 title/date 中心的差值，并按 delta 计算。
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
            // 全高叠加层之后叠加层自己的 LP.topMargin 恒为 0，标题栏位置由
            // NotificationOverlayView 内部的 headerTopOffsetPx 决定。必须用当前生效的 offset 作基准；
            // 读 LP.topMargin 会把「相对当前位置的差值」当成「绝对值」，反复校准会来回跳动。
            int curTop = ov.getHeaderTopOffsetPx();
            if (titleCenter <= 0 || dateCenterY <= 0) return -1;
            lastTopMeasureDateCenter = dateCenterY;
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
     * 读取右侧原生 main_panel 第一块磁贴的窗口顶部 Y。
     * 只读：MergeShade 不再写 main_panel.translationY。
     * 滚动/顶部回弹（RecyclerView 非 IDLE，或仍能向上滚）时返回 -1，避免把瞬时位移当基准。
     */
    private int measureNativeTileBaseTop(View wv) {
        try {
            View panel = findMainPanel(wv);
            if (!(panel instanceof ViewGroup)) return -1;
            if (!isNativePanelIdle(panel)) return -1;
            ViewGroup vg = (ViewGroup) panel;
            View first = null;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c.getHeight() > 0 && c.getVisibility() == View.VISIBLE) {
                    first = c;
                    break;
                }
            }
            if (first == null) return -1;
            int[] loc = new int[2];
            first.getLocationInWindow(loc);
            return loc[1] > 0 ? loc[1] : -1;
        } catch (Throwable t) {
            Log.w(TAG, "measureNativeTileBaseTop failed", t);
            return -1;
        }
    }

    /** 右侧原生磁贴必须处于顶部且不在拖动/回弹状态，才能作为左侧 inset 的参照。 */
    private boolean isNativePanelIdle(View panel) {
        try {
            if (panel.canScrollVertically(-1)) return false;
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Method getScrollState = panel.getClass().getMethod("getScrollState");
            Object state = getScrollState.invoke(panel);
            if (state instanceof Integer) return ((Integer) state) == 0; // RecyclerView.SCROLL_STATE_IDLE
        } catch (Throwable ignored) {
            // 非 RecyclerView 或隐藏实现：退回“两次位置相同”的稳定性检查。
        }
        return true;
    }

    private int maxListInset(Context ctx) {
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        return Math.max(1, Math.round(Math.min(dm.widthPixels, dm.heightPixels) * 0.75f));
    }

    /**
     * 测列表缩进：wantedInset = 当前 inset + 原生右侧磁贴顶部 - 左侧第一个顶层通知块顶部。
     * 只影响左侧通知列表内部，不修改右侧 main_panel。
     */
    private int measureListInset(View wv) {
        try {
            NotificationOverlayView ov = overlay;
            if (ov == null) return -1;
            int leftTop = ov.getFirstCardTopContentWindowY();
            if (leftTop <= 0 || leftTop >= wv.getHeight()) return -1;
            int nativeTop = measureNativeTileBaseTop(wv);
            if (nativeTop <= 0) return -1;
            int current = ov.getListTopInset();
            int wanted = Math.max(0, Math.min(maxListInset(wv.getContext()),
                    current + nativeTop - leftTop));
            Log.i(TAG, "measureListInset leftBlockTop=" + leftTop + " nativeTileTop=" + nativeTop
                    + " currentInset=" + current + " -> inset=" + wanted
                    + " landscape=" + (wv.getWidth() >= wv.getHeight()));
            return wanted;
        } catch (Throwable t) {
            Log.w(TAG, "measureListInset failed", t);
            return -1;
        }
    }

    /**
     * 右侧原生磁贴作为固定基准，只给左侧通知列表 scrollView 增加顶部 inset。
     * 不再调用 main_panel.setTranslationY，右侧状态栏/磁贴及其回弹完全归原生所有。
     */
    private void applyListTopInset(View wv) {
        if (wv == null) return;
        try {
            boolean landscape = wv.getWidth() >= wv.getHeight();
            NotificationOverlayView ov = overlay;
            if (ov == null) return;
            if (!panelAppearance || lastExpansion < 0.999f || tileAlignDone) return;
            boolean calibrated = landscape ? listInsetCalibratedLandscape : listInsetCalibratedPortrait;
            if (calibrated) {
                // 已校准/用户已手动编辑：配置值就是最终值，不再自动覆盖，也不读取会瞬时变化的原生位置。
                tileAlignDone = true;
                return;
            }
            int nativeTop = measureNativeTileBaseTop(wv);
            if (nativeTop <= 0) {
                // 可能右侧正在滚动/顶部回弹，稍后再读；绝不在瞬时状态写任何平移。
                main.removeCallbacks(realignTask);
                main.postDelayed(realignTask, 260);
                return;
            }
            if (nativeTop != tileAlignCandidate) {
                tileAlignCandidate = nativeTop;
                main.removeCallbacks(realignTask);
                main.postDelayed(realignTask, 260);
                Log.i(TAG, "list inset align waiting stable: nativeTileTop=" + nativeTop
                        + " landscape=" + landscape);
                return;
            }
            int leftTop = ov.getFirstCardTopContentWindowY();
            if (leftTop <= 0) return;
            int curInset = ov.getListTopInset();
            int wanted = Math.max(0, Math.min(maxListInset(wv.getContext()),
                    curInset + nativeTop - leftTop));
            int configured = landscape ? listInsetLandscape : listInsetPortrait;
            if (wanted != curInset) ov.setListTopInset(wanted);
            if (wanted != configured) {
                if (landscape) listInsetLandscape = wanted;
                else listInsetPortrait = wanted;
                final boolean fLandscape = landscape;
                final int fInset = wanted;
                final Context appCtx = wv.getContext();
                configIO.execute(() -> {
                    boolean ok = ConfigBridge.saveListInset(appCtx, fLandscape, fInset);
                    Log.i(TAG, "save list inset (" + (fLandscape ? "landscape" : "portrait")
                            + ") inset=" + fInset + " to config: " + ok);
                });
            }
            if (landscape) listInsetCalibratedLandscape = true;
            else listInsetCalibratedPortrait = true;
            tileAlignDone = true;
            TouchTrace.ev("LIST_INSET_ALIGN", "landscape=" + landscape
                    + " nativeTileTop=" + nativeTop + " leftBlockTop=" + leftTop
                    + " fromInset=" + curInset + " toInset=" + wanted);
            Log.i(TAG, "list inset align landscape=" + landscape
                    + " nativeTileTop=" + nativeTop + " leftBlockTop=" + leftTop
                    + " fromInset=" + curInset + " toInset=" + wanted
                    + " configured=" + configured);
        } catch (Throwable t) {
            Log.w(TAG, "applyListTopInset failed", t);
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
        int top = fixedTop > 0 ? fixedTop : dp(ctx, 18);
        // 叠加层自身铺满整个窗口高度，标题栏通过内部 topMargin 放在配置位置；列表视口
        // 因此可以从窗口顶边一直到窗口底边（顶部/底部被原生模糊覆盖也照常作为背景）。
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        // 只改左侧通知列表内部的上方留白；右侧原生磁贴完全不动。旧配置缺值按 0，运行时会按右侧实测校准。
        if (overlay != null) {
            overlay.setHeaderTopOffset(top);
            overlay.setListTopInset(Math.max(0, landscape ? listInsetLandscape : listInsetPortrait));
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

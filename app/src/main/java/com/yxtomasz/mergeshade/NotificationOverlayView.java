package com.yxtomasz.mergeshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.view.LayoutInflater;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.app.Notification;
import android.app.RemoteInput;
import android.os.Bundle;
import android.widget.EditText;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.StyleSpan;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.WeakHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 挂在控制中心页左侧的通知列表（自绘，无外框底板）。
 *
 * 交互对齐原生通知中心：
 * - 左右滑动卡片：跟手位移，未达阈值松手带回弹，达到阈值或快速甩动则滑出并清除通知；
 * - 同一应用的通知归为一组：折叠时用一个卡片直接展示前两条通知的「标题 + 正文」摘要，
 *   点击分组头/摘要卡展开为独立卡片，再次点击收起；
 * - 长按卡片：先缩小作按压反馈，再略微上浮该通知，隐藏其余元素并压暗背景，
 *   在卡片下方显示「关闭通知 / 更多设置」圆片菜单（不可清除的通知不显示关闭通知）；
 * - 列表顶部继续下拉时橡皮筋阻尼随手指移动，松手过冲回弹；
 * - 列表下方空白区域：点击或上滑收起控制中心；
 * - 控制中心展开/收起时，整套列表从左上角缩放 + 淡入淡出。
 */
public final class NotificationOverlayView extends FrameLayout {

    interface Listener {
        void onClick(DataStore.Item item);

        void onDismiss(DataStore.Item item);

        void onDismissGroup(List<String> notificationKeys);

        void onDismissAll();

        void onDismissPackage(String pkg);

        void onOpenNotificationSettings(String pkg);

        /** 长按管理菜单「小窗打开」：以悬浮小窗方式打开通知内容/应用。 */
        void onOpenInSmallWindow(DataStore.Item item);

        /** 长按管理菜单「关闭频道通知」：只禁用该通知所在通道。 */
        void onDisableChannel(DataStore.Item item);

        /** 长按管理菜单「关闭应用通知」：关闭该应用的全部通知。 */
        void onDisableApp(String pkg);

        /** 打开系统「历史通知」页面。 */
        void onOpenNotificationHistory();

        /** 点击/上滑列表下方空白区域：请求收起控制中心。 */
        void onCollapseRequested();

        /** 底部 + 首次有效上移：把本段手势交给当前页面已有的 ExpandController。 */
        boolean beginExpandDrag();
        void changeExpand(float deltaY, float distanceFromDown, boolean finalChange);
        void finishExpandDrag(float velocityY);
        float maxExpandVelocity();
        /** Send a horizontal empty/header gesture to the real ControlCenterWindowView hierarchy. */
        boolean forwardToControlCenterPanel(MotionEvent event);

        /** 管理菜单关闭后需要重建列表。 */
        void onRefreshRequested();
    }

    /** 通知列表的“顶部裁剪需要开启”状态：只由滚动位置和顶部越界/回弹决定。 */
    interface TopClipRequestListener {
        void onTopClipRequestChanged(boolean requested);
    }

    private TopClipRequestListener topClipRequestListener;
    private boolean topClipRequested;

    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private static final String GLASS_FRAME_LOG_TAG = "MergeShadeGlassFrame";
    private boolean glassFrameTraceActive;
    private boolean glassFrameTraceSawEnterAnimating;
    private long glassFrameTraceStart;
    private int glassFrameTraceFrameCount;
    private final android.view.Choreographer.FrameCallback glassFrameTraceFrame =
            new android.view.Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!glassFrameTraceActive) return;
            long now = SystemClock.uptimeMillis();
            long t = now - glassFrameTraceStart;
            ModalWindowViewPort p = modalPort();
            ModalNotificationRow row = p == null ? null : p.getModalRow();
            NativeRowBackgroundPort holder = row == null ? null : row.getGlassBackgroundForTrace();
            View bg = holder == null ? null : holder.background;
            boolean enterAnimating = p != null && p.isEnterAnimating();
            if (enterAnimating) glassFrameTraceSawEnterAnimating = true;
            String trace = "frame=" + glassFrameTraceFrameCount
                    + " vsyncMs=" + (frameTimeNanos / 1_000_000L)
                    + " t=" + t
                    + " host=" + (modalSession.modalHost != null)
                    + " port=" + (p != null)
                    + " row=" + (row != null)
                    + " rowActualH=" + (row == null ? -1 : row.getActualHeight())
                    + " rowW=" + (row == null ? -1 : row.getWidth())
                    + " rowVis=" + (row == null ? -1 : row.getVisibility())
                    + " rowAlpha=" + (row == null ? -1f : row.getAlpha())
                    + " rowSx=" + (row == null ? -1f : row.getScaleX())
                    + " rowInModal=" + (p != null && p.isRowInModalState())
                    + " enterAnim=" + enterAnimating
                    + " exitAnim=" + (p != null && p.isExitAnimating())
                    + " bgVis=" + (bg == null ? -1 : bg.getVisibility())
                    + " bgAlpha=" + (bg == null ? -1f : bg.getAlpha())
                    + " bgW=" + (bg == null ? -1 : bg.getWidth())
                    + " bgH=" + (bg == null ? -1 : bg.getHeight())
                    + " bgActualH=" + (holder == null ? -1 : holder.nativeActualHeight())
                    + " " + MiGlassCardPort.traceState(holder);
            Log.i(GLASS_FRAME_LOG_TAG, trace);
            final int traceFrame = glassFrameTraceFrameCount;
            final ModalNotificationRow traceRow = row;
            if (traceRow != null) {
                traceRow.post(() -> {
                    NativeRowBackgroundPort h = traceRow.getGlassBackgroundForTrace();
                    View b = h == null ? null : h.background;
                    Log.i(GLASS_FRAME_LOG_TAG, "phase=post frame=" + traceFrame
                            + " rowActualH=" + traceRow.getActualHeight()
                            + " bgH=" + (b == null ? -1 : b.getHeight())
                            + " bgActualH=" + (h == null ? -1 : h.nativeActualHeight())
                            + " bgVis=" + (b == null ? -1 : b.getVisibility())
                            + " bgAlpha=" + (b == null ? -1f : b.getAlpha())
                            + " " + MiGlassCardPort.traceState(h));
                });
            }
            boolean goingOn = modalSession.modalHost != null && t < 3000
                    && (!glassFrameTraceSawEnterAnimating || enterAnimating);
            if (goingOn) {
                glassFrameTraceFrameCount++;
                android.view.Choreographer.getInstance().postFrameCallback(this);
            } else {
                glassFrameTraceActive = false;
                Log.i(GLASS_FRAME_LOG_TAG, "frame=" + glassFrameTraceFrameCount
                        + " t=" + t + " traceEnd");
            }
        }
    };

    private void startGlassFrameTrace() {
        glassFrameTraceActive = true;
        glassFrameTraceSawEnterAnimating = false;
        glassFrameTraceFrameCount = 0;
        glassFrameTraceStart = SystemClock.uptimeMillis();
        android.view.Choreographer.getInstance().postFrameCallback(glassFrameTraceFrame);
    }

    private final FrameLayout root;
    private final LinearLayout header;
    private final TextView titleView;
    /** Current native expansion used by the large-clock pull-down animation. */
    private float headerClockExpansion = 1f;
    private int headerClockStatusBarX;
    /** Native status-bar clock vertical center (screen coordinates). */
    private int headerClockStatusBarY;
    private int headerClockStatusBarWidth;
    /** Prevents the header listener from recursively handling a gesture it re-dispatched. */
    private boolean headerTimeForwarding;
    private final FrameLayout touchRecordBtn;
    private final TouchRecordIconView touchRecordIcon;
    private final LinearLayout listContainer;
    private NotificationStackHostPort notificationStack;
    private NotificationStackTouchRouter nsslTouchRouter;
    private final BounceScrollView scrollView;
    /**
     * The only layer that owns the panel appearance/exit transform. The outer overlay remains
     * the invisible container for the list and the separately hosted header layer; scaling the
     * outer view would also scale the header. The management-state fade still uses root alpha.
     */
    private final FrameLayout listLayer;
    /**
     * Clock-follow baseline: moves the complete list layer with the large-clock
     * deltaY while listLayer keeps owning its own scale/alpha/pivot. Native row
     * base positions are expressed relative to the header/stack origin.
     */
    private final FrameLayout listFollowLayer;
    private float listFollowTranslationY;
    /**
     * Native panel-level stretch (px). Applied to the outer overlay so the
     * separately hosted foreground header follows through the existing
     * syncHeaderLayerState() copy; never mixed with BounceScrollView overscroll.
     */
    private float panelStretchTranslationY;
    /** Hide the outer container after the list's out animation, when the whole panel is gone. */
    private boolean hidePanelAfterListOut;
    /**
     * 叠加层向左扩到屏幕边缘后，原模块左缘在叠加层内的偏移。
     * 只用内部左 padding 与动画 pivot 抵消，列/标题的实际屏幕位置不变。
     */
    private int leftEdgeExtensionPx;
    /** 顶部标题栏实测高度；列表内容从“标题栏高度 + 原生间距”开始。 */
    private int headerMeasuredHeight;
    private final TextView countView;
    private final TextView clearAllBtn;
    private FrameLayout historyBtn;
    /** Controls that enter from the left together when the panel appearance threshold fires. */
    private final List<View> headerActionViews = new ArrayList<>();
    /** Static per-control optical Y offsets (6dp on the round/pill buttons, 0 on count). */
    private float[] headerActionBaseTranslationY;
    private int headerActionStartOffsetPx;
    /** row -> 正文 TextView（长按管理态时判断是否可向上拉长显示完整用）。 */
    private final Map<View, TextView> rowBodyViews = new java.util.WeakHashMap<>();
    /** 模态副本 row -> 展开态正文副本文本（原生 mContractedChild / mExpandedChild 的两套 child 思路）。 */
    private final Map<View, TextView> rowBodyExpandedViews = new java.util.WeakHashMap<>();
    private final Map<View, DataStore.Item> rowItems = new java.util.WeakHashMap<>();
    /** 越界拖动阻尼系数（通知移动距离 / 手指越界距离），系统默认 0.4；越大越跟手。 */
    private float overscrollDragFactor = (float) ConfigStore.DEFAULT_OVERSCROLL_DRAG_FACTOR;
    /** IM 头像显示方式：0=不显示 / 1=APP图标位置 / 2=右侧（时间下方圆角方形）。 */
    private int avatarDisplayMode = ConfigStore.AVATAR_MODE_ICON;

    void setOverscrollDragFactor(float factor) {
        overscrollDragFactor = Math.max(0.20f, Math.min(0.80f, factor));
        if (scrollView != null) scrollView.setDragFactor(overscrollDragFactor);
    }

    void setAvatarDisplayMode(int mode) {
        avatarDisplayMode = mode == ConfigStore.AVATAR_MODE_NONE
                || mode == ConfigStore.AVATAR_MODE_RIGHT
                ? mode : ConfigStore.AVATAR_MODE_ICON;
    }

    /** App 设置开关 touch_log_enabled：控制是否在「通知」标题旁显示触摸测试录制按钮。 */
    void setTouchLogEnabled(boolean enabled) {
        TouchTrace.init(getContext(), enabled);
        touchRecordBtn.setVisibility(enabled ? View.VISIBLE : View.GONE);
        updateTouchRecordButton(TouchTrace.isRecording());
    }

    private void updateTouchRecordButton(boolean recording) {
        touchRecordIcon.setRecording(recording);
        touchRecordBtn.setContentDescription(recording ? "结束触摸记录" : "开始触摸记录");
    }

    private void toggleTouchRecording() {
        boolean now = TouchTrace.toggle(getContext());
        updateTouchRecordButton(now);
        if (now) {
            Toast.makeText(getContext(), "开始记录触摸测试", Toast.LENGTH_SHORT).show();
        } else {
            String file = TouchTrace.currentFileName();
            String msg = TouchTrace.savedPath() != null
                    ? "已结束记录触摸测试：" + file
                    : "已结束记录触摸测试（日志保存失败）";
            Toast.makeText(getContext(), msg, Toast.LENGTH_LONG).show();
        }
    }

    private int mediaControlStyle = ConfigStore.MEDIA_STYLE_MINIMAL;
    private boolean showNotificationCount = false;
    private final Runnable titleClockTick = new Runnable() {
        @Override
        public void run() {
            updateHeaderClock();
            scheduleHeaderClock();
        }
    };

    void setMediaControlStyle(int style) {
        mediaControlStyle = ConfigStore.normalizeMediaStyle(style);
    }

    void setShowNotificationCount(boolean show) {
        showNotificationCount = show;
        countView.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private static String formatHeaderClock() {
        java.util.Calendar now = java.util.Calendar.getInstance();
        return String.format(Locale.US, "%02d:%02d",
                now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE));
    }

    private void launchHeaderApp(String pkg, String fallbackAction) {
        try {
            Intent intent = getContext().getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent == null && fallbackAction != null) intent = new Intent(fallbackAction);
            if (intent == null) return;
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(intent);
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "header app launch failed pkg=" + pkg, t);
        }
    }

    /** 点击时间仍打开时钟；同时按通知中心点击收起的交互，主动收起当前控制中心。 */
    private void onHeaderTimeClick() {
        TouchTrace.ev("HEADER_TIME_CLICK", "collapseAndOpenClock");
        listener.onCollapseRequested();
        launchHeaderApp("com.android.deskclock", "android.intent.action.SHOW_ALARMS");
    }

    private void updateHeaderClock() {
        if (titleView == null) return;
        String text = formatHeaderClock();
        if (!text.contentEquals(titleView.getText())) titleView.setText(text);
    }

    private void scheduleHeaderClock() {
        main.removeCallbacks(titleClockTick);
        java.util.Calendar now = java.util.Calendar.getInstance();
        long untilNextMinute = 60_000L
                - (now.get(java.util.Calendar.SECOND) * 1000L + now.get(java.util.Calendar.MILLISECOND));
        main.postDelayed(titleClockTick, Math.max(500L, untilNextMinute + 80L));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateHeaderClock();
        scheduleHeaderClock();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelBrightnessMirrorAnimation();
        main.removeCallbacks(titleClockTick);
        // Overlay 被重建/移除时，独立 ModalHost 窗口不会随 View 树一起消失，必须显式收掉。
        if (modalSession.modalHost != null) hideModalHost(modalSession.modalHost, false);
        super.onDetachedFromWindow();
    }

    private final float density;

    private final ModalHostSession modalSession = new ModalHostSession();
    /** State owned by the single active modal window, including the native modal port. */
    private static final class ModalHostSession {
        DataStore.Item managedItem;
        View managedMiniBar;
        TextView managedBodyExpandedView;
        TextView managedBodyCollapsedView;
        ModalContentView managedBodyContentView;
        String managedExitMode = "OTHER";
        FrameLayout modalHost;
        WindowManager modalHostWindowManager;
        int modalHostOrientation;
        boolean modalHostExiting;
        boolean modalGestureDownInjected;
        Runnable afterModalExitAction;
        View modalHostScrim;
        FrameLayout modalHostFrameLayer;
        ValueAnimator modalHostScrimAnim;
        int modalHostCardW;
        int modalHostLayerH;
        int modalHostMiniExtraH;
        boolean manageBodyTransformStarted;
        View managedSourceRow;
        ViewGroup managedOriginParent;
        int managedOriginIndex;
        ViewGroup.LayoutParams managedOriginLp;
        View.OnTouchListener managedOriginTouch;
        boolean managedOriginClickable;
        boolean managedOriginFocusable;
        float managedLiftPx;
        int managedBaseRowTop;
        int managedBaseRowLeft;
        int managedBasePillsTop;
        int managedCollapsedHeight;
        int managedExpandedHeight;
        int managedImeShift;
        boolean managedImeTracking;
        ValueAnimator rootFadeAnim;
        boolean managingPending;
        boolean managedDiscardRow;
        boolean miniWindowMorphActive;
        int miniWindowMorphToken;
        ValueAnimator miniWindowMorphAnim;
        Runnable miniWindowMorphTimeout;
        Runnable miniWindowMorphFadeStarter;
        DataStore.MiniWindowLaunch miniWindowMorphLaunch;
        FrameLayout miniWindowMorphHost;
        ModalNotificationRow miniWindowMorphRow;
        DataStore.Item miniWindowMorphItem;
        boolean miniWindowMorphSent;
        boolean miniWindowMorphTouchDown;
        boolean miniWindowMorphReachedEnd;
        boolean miniWindowMorphAwaitingRelease;
        float miniWindowMorphLastTouchX;
        float miniWindowMorphLastTouchY;
        float miniWindowMorphDragLastX;
        float miniWindowMorphDragLastY;
        boolean miniWindowRefreshAfterExit;
        MiniWindowDragController miniWindowDrag;
    }

    private GradientDrawable clearAllBg;
    private boolean clearAllEnabled;

    private List<DataStore.Item> lastItems;

    /** 第1-2步：走原生模板的 ModalNotificationRow 的 ModalWindowViewPort 壳层（其它行仍为 null → 旧逻辑）。 */
    /** 原生 ModalExitMode 名（FOCUS/DISABLE/FOLD/MORE）：决定 port 退出走 exit/quickExit 等 ease。 */
    // 普通外部/空白退出应走原生 OTHER：位移+高度收缩；FOCUS 只用于焦点退出（transitionAlpha 淡出）。
    /** 新模态独立宿主：与旧全屏 ManageLayer 同级 sibling；只承载 ModalWindowViewPort 路径（row/menu/miniBar）。 */
    /**
     * 新模态的独立顶层窗口。非空表示 modalSession.modalHost 已经加到 WindowManager 而不是当前 Overlay 的
     * View 树里；此时所有坐标都是整个屏幕坐标，控制中心的 panel alpha/scale/收起不会再影响它。
     * 若系统拒绝这个窗口，退回旧的 overlay 内 hosted 路径（本字段为 null）。
     */
    /** 进入模态时的屏幕方向；期间方向变化时直接取消模态，不播放退场动画。 */
    /** 长按进入模态后，原 NotificationShade 窗口里的同一串手势还会继续到达 Overlay；
     *  首次到达时需要补一个合成 DOWN，模态 helper 才能原地接续下拉（复刻 ModalControllerImpl.maybeDispatchMotionEvent）。 */
    /** 回复发送：等模态完全收起后再真正发送 RemoteInput（避免应用提前更新导致模态状态提前结束）。 */
    /** 阶段 4：模态到小窗的本地形变进行中；期间冻结 ModalHost，不接受退出/刷新/触摸。 */
    /** 形变末端时手还没松：不 send，等手指拖动完、抬起再启动。 */
    /** miniBar 启动小窗后，通知已取消但 DOWNPULL 退场还在进行：等 hideModalHost 收尾后再刷新。 */
    /** ModalHost 内的窗口化遮罩（scrim）：替代原生窗口级 setBlurRatio；alpha 随进入/退出动画。 */
    /** ModalHost 内独立外框层（为后续 transitionAlpha/过渡预留）；row/menu/miniBar 都挂在这一层。 */
    /** 展开模态时，是否已到末段开始 contracted→expanded 的 selectLayout transform。 */
    /** 进入管理态时被隐藏的原列表行；退出动画结束时恢复可见（对齐原生 isRowInModalState + INVISIBLE）。 */
    /** createRow 期间：为 true 时正文会包一层 FrameLayout，放「折叠/展开」两个 TextView 子 child。 */
    private boolean creatingModalCopy;
    /**
     * 当前这一代行的触摸监听器。必须用强引用映射并在 rebuild 时清空：
     * 每次重建都会把整棵旧卡片 View 树留在堆里（曾导致 SystemUI Java 堆 OOM）。
     */
    // 管理态的静态定位基准：卡片/圆片原 topMargin、折叠/展开高度、当前因输入法上移量（px）。
    private boolean panelWantVisible;
    /**
     * 亮度条 mirror 态的透明度因子（1=正常，0=隐藏）。
     * 原生 BrightnessSliderController 触摸开始时把 mirrorLifecycle 置为 STARTED；
     * SpreadRowsAnimator 据此淡出除亮度条外的行并隐藏 header，BlurController 同时隐藏背景模糊。
     * 我们的通知列表/标题不在原生行树里，所以由 OverlayController 按同一生命周期驱动这个因子。
     */
    private float brightnessMirrorAlpha = 1f;
    private ValueAnimator brightnessMirrorAnimator;
    /** A gesture that started in the left-edge extension is forwarded to the NSSL scroll view. */
    private boolean leftEdgeForwarding;

    private int busyRows;

    NotificationOverlayView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        this.density = context.getResources().getDisplayMetrics().density;

        setClickable(false);
        setFocusable(false);
        setClipChildren(false);

        root = new FrameLayout(context);
        // listLayer translates/scales on panel appearance; the list itself must not be
        // clipped by the transparent outer container while it animates from/to the top-left.
        root.setClipChildren(false);
        root.setClipToPadding(false);
        // 不再绘制外层深色圆角底板，只保留内容本身。左右仍留 2dp；上下不加 padding，
        // 让列表视口覆盖整个窗口高度，标题栏只是叠在上面的前景。
        root.setPadding(dp(2), 0, dp(2), 0);
        addView(root, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部：当前时间（HH:mm）+ 可选通知总数 + 全部清除
        header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.BOTTOM);
        // 下面两个入口整体下移 6dp 后，按钮背景下沿略超出 LinearLayout 的底部 padding。
        // 不关闭 padding 裁剪时，圆/胶囊的最低几像素会被切平；标题层本身仍由前景层按窗口
        // 范围裁剪，因此这里只放开 header 内部对子 View 的 padding 裁剪。
        header.setClipChildren(false);
        header.setClipToPadding(false);
        // Native MiuiNotificationHeaderView static (fully expanded endpoint):
        // paddingStart/End = notification_side_paddings + qs_panel_header_padding,
        // paddingBottom = shade_header_bottom_padding, height = combined_header_height.
        int headerSidePadding = sysDimen("notification_side_paddings", 14)
                + sysDimen("qs_panel_header_padding", 12);
        // Native list rows are inset by notification_side_paddings(14dp) while
        // the header root is not. Our list starts at the header root's left, so
        // subtract that inset from the header's left padding: the clock/date
        // relative to the list left become 12dp / 12+2.03dp, same as native.
        int headerListInset = sysDimen("notification_side_paddings", 14);
        // Right-aligned actions/count get the same list-relative inset:
        // native list right = header root right - 14dp, so 26dp header padding
        // corresponds to 12dp from the list's right edge.
        int headerRightPadding = Math.max(0, headerSidePadding - headerListInset);
        header.setPadding(headerRightPadding, 0, headerRightPadding,
                sysDimen("shade_header_bottom_padding", 10));
        header.setMinimumHeight(sysDimen("combined_header_height", 125));

        titleView = new BottomAlignedClockTextView(context);
        titleView.setText(formatHeaderClock());
        titleView.setTextColor(0xFFFFFFFF);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                sysDimen("shade_header_notification_clock_text_size", 48));
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        // 保持大时钟容器（TextView 的布局高度/位置）不变，只用底部 gravity 把字形压到
        // 容器底部；不再通过改 margin/容器 top 的方式移动容器。
        titleView.setGravity(Gravity.BOTTOM);
        // 去掉字体上下额外留白，否则固定行高几乎占满 64dp 时 Gravity.BOTTOM 不会再下移。
        titleView.setIncludeFontPadding(false);

        // 日期/星期已按用户要求移除。保留原原生时钟的 64dp 高度与 -6dp bottom margin，
        // 让整列仍靠 header 底部锚定，从而把时钟下移补进日期原本占用的空位。
        LinearLayout headerClockColumn = new LinearLayout(context);
        headerClockColumn.setOrientation(LinearLayout.VERTICAL);
        headerClockColumn.setGravity(Gravity.BOTTOM);
        LinearLayout.LayoutParams clockColumnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clockColumnLp.gravity = Gravity.BOTTOM;
        header.addView(headerClockColumn, clockColumnLp);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                sysDimen("shade_header_notification_clock_height", 64));
        titleLp.bottomMargin = sysDimenOffset("qs_control_header_button_margin_bottom", -6);
        headerClockColumn.addView(titleView, titleLp);

        titleView.setClickable(true);
        titleView.setOnClickListener(v -> onHeaderTimeClick());
        titleView.setOnTouchListener(new HeaderTimeTouchForwarder());

        View headerSpacer = new View(context);
        header.addView(headerSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        countView = new TextView(context);
        countView.setTextColor(0xCCFFFFFF);
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        countView.setPadding(0, dp(4), dp(10), 0);
        countView.setShadowLayer(Math.max(1f, dpF(3)), 0, dpF(1), 0x66000000);
        header.addView(countView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Context topGlassContext = MiGlassCardPort.collapseButtonContext(context);

        // 触摸测试记录按钮：移到右侧操作组，位于历史通知左边；与历史通知使用相同的
        // 圆形玻璃按钮、相同直径和按压反馈。仍仅在 App 设置打开 touch_log_enabled 后显示。
        touchRecordBtn = new FrameLayout(topGlassContext);
        touchRecordBtn.setClickable(true);
        touchRecordBtn.setFocusable(true);
        touchRecordBtn.setContentDescription("开始触摸记录");
        GradientDrawable traceBg = new GradientDrawable();
        traceBg.setShape(GradientDrawable.OVAL);
        traceBg.setColor(0x1FFFFFFF);
        traceBg.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        touchRecordBtn.setBackground(traceBg);
        touchRecordIcon = new TouchRecordIconView(topGlassContext);
        FrameLayout.LayoutParams traceIconLp = new FrameLayout.LayoutParams(dp(20), dp(20));
        traceIconLp.gravity = Gravity.CENTER;
        touchRecordBtn.addView(touchRecordIcon, traceIconLp);
        touchRecordBtn.setOnClickListener(v -> toggleTouchRecording());
        touchRecordBtn.setOnTouchListener(new MediaPressFeedback());
        touchRecordBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams traceBtnLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        traceBtnLp.rightMargin = dp(5);
        header.addView(touchRecordBtn, traceBtnLp);

        // 历史通知入口：全部清除左边的小圆图标（系统保留原生历史通知页面）
        historyBtn = new FrameLayout(topGlassContext);
        historyBtn.setClickable(true);
        historyBtn.setFocusable(true);
        historyBtn.setContentDescription("历史通知");
        GradientDrawable histBg = new GradientDrawable();
        histBg.setShape(GradientDrawable.OVAL);
        histBg.setColor(0x1FFFFFFF);
        histBg.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        historyBtn.setBackground(histBg);
        HistoryIconView histIcon = new HistoryIconView(topGlassContext);
        FrameLayout.LayoutParams histIconLp = new FrameLayout.LayoutParams(dp(20), dp(20));
        histIconLp.gravity = Gravity.CENTER;
        historyBtn.addView(histIcon, histIconLp);
        historyBtn.setOnClickListener(v -> listener.onOpenNotificationHistory());
        historyBtn.setOnTouchListener(new MediaPressFeedback());
        LinearLayout.LayoutParams histBtnLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        histBtnLp.rightMargin = dp(5);
        header.addView(historyBtn, histBtnLp);

        // 全部清除：始终显示；没有可清除通知时置灰（偏淡、无点击效果）
        clearAllBtn = new TextView(topGlassContext);
        clearAllBtn.setText("全部清除");
        clearAllBtn.setTextColor(0xE6FFFFFF);
        clearAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clearAllBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        clearAllBg = new GradientDrawable();
        clearAllBg.setShape(GradientDrawable.RECTANGLE);
        clearAllBg.setCornerRadius(dpF(15));
        clearAllBg.setColor(0x26FFFFFF);
        clearAllBg.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        clearAllBtn.setBackground(clearAllBg);
        clearAllBtn.setOnClickListener(v -> {
            if (clearAllEnabled) listener.onDismissAll();
        });
        clearAllBtn.setOnTouchListener(new MediaPressFeedback());
        header.addView(clearAllBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 圆形按钮的图标/文字与普通按钮内部本来各有 6dp 的底部留白。把按钮本身下移
        // 同样的 6dp，让可见的图标底和文字底落到原来的按钮底高度。
        int headerActionOpticalShift = dp(6);
        touchRecordBtn.setTranslationY(headerActionOpticalShift);
        historyBtn.setTranslationY(headerActionOpticalShift);
        clearAllBtn.setTranslationY(headerActionOpticalShift);

        // 与分组标题栏的原生收起按钮使用同一套 GroupCollapseButtonGlassEffect 材质。
        MiGlassCardPort.applyToCollapseButton(touchRecordBtn);
        MiGlassCardPort.applyToCollapseButton(historyBtn);
        MiGlassCardPort.applyToCollapseButton(clearAllBtn);

        // 历史通知圆形按钮的直径 = 「全部清除」按钮的实际高度（比原来的 32dp 略小）。
        // 录制按钮做成与历史通知完全一致的圆按钮，放在历史通知左边。清除按钮高度随
        // 字体/密度重新测量时同步更新两个圆形按钮。
        clearAllBtn.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            int diameter = b - t;
            if (diameter > 0) syncHeaderRoundButtonDiameter(diameter);
        });

        // 右侧操作组的出现动画：按最终从左到右的顺序收集；与时钟的最终 y 关系不变，
        // 只在 X 方向从左侧滑入并渐显。录制/数量被配置隐藏时不强行改成可见。
        // Native ControlCenterHeaderExpandController slides the date with
        // normalControlDateTranslationX, whose maximum is header_control_offset (72dp).
        // Use the same magnitude here (to the left), so the entrance is actually visible.
        headerActionStartOffsetPx = sysDimen("header_control_offset", 72);
        headerActionViews.add(countView);
        headerActionViews.add(touchRecordBtn);
        headerActionViews.add(historyBtn);
        headerActionViews.add(clearAllBtn);
        headerActionBaseTranslationY = new float[]{
                countView.getTranslationY(), touchRecordBtn.getTranslationY(),
                historyBtn.getTranslationY(), clearAllBtn.getTranslationY()};
        resetHeaderActionAppearance();

        // 列表
        scrollView = new BounceScrollView(context);
        scrollView.setNsslVerticalBlocked(() -> isManaging() || isManageExitingNow());
        TouchTrace.bindScroll(scrollView);
        scrollView.setOnOverscrollChangedListener(() -> {
            syncHeaderWithTopOverscroll();
            refreshTopClipRequest();
        });
        scrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) ->
                refreshTopClipRequest());
        // 列表视口覆盖整个窗口：内容可滚到标题栏上方并一直延伸到屏幕底部。
        // 保留 padding 作为首条/末条的留白，但不裁剪到 padding。
        scrollView.setClipChildren(false);
        scrollView.setClipToPadding(false);
        scrollView.setPadding(0, dp(2), 0, dp(18));

        listContainer = new LinearLayout(context);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        // Per-row panel appearance spring may overshoot above scale=1. Do not
        // let the content-sized list container clip the scaled glass card before
        // the window viewport does (native row parent also leaves this free).
        listContainer.setClipChildren(false);
        listContainer.setClipToPadding(false);
        scrollView.addView(listContainer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        listLayer = new FrameLayout(context);
        listLayer.setClipChildren(false);
        listLayer.setClipToPadding(false);
        listLayer.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applyListAppearancePivot();
        listFollowLayer = new FrameLayout(context);
        listFollowLayer.setClipChildren(false);
        listFollowLayer.setClipToPadding(false);
        listFollowLayer.addView(listLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(listFollowLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams headerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.topMargin = 0;
        root.addView(header, headerLp);
        // 标题栏先测量、列表 padding 后算：高度变化时重算，保证首条通知仍落在原先对齐的位置。
        header.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            int h = Math.max(0, b - t);
            if (h != headerMeasuredHeight) {
                headerMeasuredHeight = h;
                applyScrollTopPadding();
            }
        });
        applyScrollTopPadding();
    }

    /** 顶部越界下拉时，让通知标题栏（通知/数量/历史/全部清除）与列表内容一起位移并一起回弹。 */
    private void syncHeaderWithTopOverscroll() {
        float ty = listContainer != null ? listContainer.getTranslationY() : 0f;
        float headerTy = Math.max(0f, ty);
        if (header.getTranslationY() != headerTy) {
            header.setTranslationY(headerTy);
        }
    }

    void setTopClipRequestListener(TopClipRequestListener listener) {
        topClipRequestListener = listener;
        refreshTopClipRequest();
    }

    /** 当前通知列表是否已经处于“向上离开初始位置”的状态。 */
    boolean isTopClipRequested() {
        return topClipRequested;
    }

    /**
     * 列表内容已经向上移动就请求顶部裁剪：
     * - 长列表可滚动时，离开顶部（scrollY > 0）代表内容已经进入标题区域；
     * - 短列表在底部继续上拉、或长列表在底部越界回弹时（内容负向位移），
     *   内容同样已经向上穿过原有位置，需要顶部裁剪。
     * 顶部向下拉/回弹（正位移）不算；实测原生右侧磁贴在顶部回弹时不会因此开启顶部模糊。
     * 不用连续位移控制模糊强度，只把这个结果当作布尔门控。
     */
    private void refreshTopClipRequest() {
        if (scrollView == null) return;
        notificationStack.onViewportChanged();
        boolean now;
        try {
            now = scrollView.getScrollY() > 0 || scrollView.getOverScroll() < 0f;
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "read top clip state failed", t);
            now = false;
        }
        if (now == topClipRequested) return;
        topClipRequested = now;
        TopClipRequestListener listener = topClipRequestListener;
        if (listener != null) listener.onTopClipRequestChanged(now);
    }

    boolean isBusy() {
        return busyRows > 0 || (nsslTouchRouter != null
                && nsslTouchRouter.isExpandHandoffActive());
    }

    /** A cancel request never produced a removal callback: restore the hidden row. */
    void recoverPendingSwipeDismiss(String key) {
        if (notificationStack != null) notificationStack.recoverPendingSwipeDismiss(key);
    }

    boolean isManaging() {
        return modalSession.modalHost != null || modalSession.managingPending;
    }


    /**
     * 模态打开期间 OverlayController.refreshNow 因 isManaging() 直接 return（不重建列表），
     * 但进度通知仍会持续 notify（~250ms 一次）。这里把新快照的进度值原位写回当前模态的
     * 模板 ProgressBar，让模态里的进度条继续走。
     */
    void applyLiveProgressWhileManaging(List<DataStore.Item> items) {
        if (!isManaging() || modalSession.managedItem == null || items == null) return;
        // 注意：ModalHost 路径没有给 managedRow 赋值（老 ManageLayer 路径才会）。模态行取 port 的 mModalRow。
        View bodyRow = modalPort() != null ? modalPort().getModalRow() : null;
        if (bodyRow == null) return;
        DataStore.Item now = null;
        for (DataStore.Item it : items) {
            if (it != null && TextUtils.equals(it.key, modalSession.managedItem.key)) { now = it; break; }
        }
        if (now == null) return;
        boolean changed = now.progress != modalSession.managedItem.progress
                || now.progressMax != modalSession.managedItem.progressMax
                || now.progressIndeterminate != modalSession.managedItem.progressIndeterminate;
        boolean textChanged = !TextUtils.equals(now.title, modalSession.managedItem.title)
                || !TextUtils.equals(now.text, modalSession.managedItem.text);
        if (!changed && !textChanged) return;
        if (changed) {
            applyProgressToProgressBars(bodyRow, now);
        }
        if (textChanged) {
            applySnapshotTextWhileManaging(bodyRow, now);
        }
        modalSession.managedItem.progress = now.progress;
        modalSession.managedItem.progressMax = now.progressMax;
        modalSession.managedItem.progressIndeterminate = now.progressIndeterminate;
        modalSession.managedItem.title = now.title;
        modalSession.managedItem.text = now.text;
    }

    private static android.widget.ProgressBar findProgressBarView(View v) {
        if (v == null) return null;
        if (v instanceof android.widget.ProgressBar) return (android.widget.ProgressBar) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.widget.ProgressBar pb = findProgressBarView(g.getChildAt(i));
                if (pb != null) return pb;
            }
        }
        return null;
    }

    private static void applyProgressToProgressBars(View v, DataStore.Item now) {
        if (v == null) return;
        if (v instanceof android.widget.ProgressBar) {
            android.widget.ProgressBar pb = (android.widget.ProgressBar) v;
            try {
                if (now.progressIndeterminate) {
                    pb.setIndeterminate(true);
                } else {
                    pb.setIndeterminate(false);
                    pb.setMax(Math.max(1, now.progressMax));
                    pb.setProgress(now.progress);
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "live progress apply failed", t);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) applyProgressToProgressBars(g.getChildAt(i), now);
        }
    }

    /** 进度通知标题/正文里携带百分比（“实时进度 42%”），模态里也要同步更新。 */
    private void applySnapshotTextWhileManaging(View bodyRow, DataStore.Item now) {
        try {
            // 注意：覆盖视图 getResources() 是插件 context（没有 SystemUI 资源包）→ getIdentifier=0。
            // 模板 view 的 context 是 RemoteViews.apply 时用的 SystemUI Context，要用它的 resources。
            android.content.res.Resources res = findSysuiResources(bodyRow);
            if (res == null) {
                Log.w(MergeShadeModule.TAG, "live text: no sysui resources found");
                return;
            }
            int titleId = res.getIdentifier("title", "id", "com.android.systemui");
            int textId = res.getIdentifier("text", "id", "com.android.systemui");
            if (titleId != 0) setTextByIdRecursive(bodyRow, titleId, now.title);
            if (textId != 0) setTextByIdRecursive(bodyRow, textId, now.text);
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "live text update failed", t);
        }
    }

    private static int setTextByIdRecursive(View v, int id, CharSequence text) {
        if (v == null) return 0;
        int n = 0;
        if (v.getId() == id && v instanceof TextView) {
            ((TextView) v).setText(text == null ? "" : text);
            n++;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                n += setTextByIdRecursive(g.getChildAt(i), id, text);
            }
        }
        return n;
    }

    /** 找带 SystemUI 资源包 Resources 的 view context（模板块的 context 是 sysui 的，row 自己是插件 ctx）。 */
    private static android.content.res.Resources findSysuiResources(View v) {
        if (v == null) return null;
        try {
            android.content.res.Resources r = v.getContext().getResources();
            if (r != null && r.getIdentifier("title", "id", "com.android.systemui") != 0) return r;
        } catch (Throwable ignored) {
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.content.res.Resources r = findSysuiResources(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 退出模态的收缩动画正在播放（列表已淡入可见，但旧 layer 尚未移除）。 */
    boolean isManageExitingNow() {
        return modalSession.modalHostExiting && modalSession.modalHost != null;
    }


    /**
     * 退出动画期间收到新的触摸起点：先把上一次模态退出立即收尾（移除旧 layer、恢复源行可见与触摸），
     * 再让这次的 DOWN 走正常列表分发。否则列表虽已淡入可见，第一次点击/滑动/长按仍会被旧 layer 吃掉。
     */
    void completeManageExitForNewTouch() {
        if (modalSession.modalHostExiting && modalSession.modalHost != null) {
            hideModalHost(modalSession.modalHost, false);
        }
    }


    // ---------------------------------------------------------------- 与右侧控制中心对齐用的调节

    /** Starts the staggered native-style clear-all swipe; callback runs after the final row. */
    boolean startClearAllAnimation(Runnable onFinished) {
        return notificationStack.startClearAllAnimation(onFinished);
    }

    /**
     * 把叠加层容器向左扩到屏幕边缘，但内容仍停在原来的屏幕坐标。
     * 容器宽度增加的 px 数由 root 的左侧 padding 补回，右侧 padding 不变，
     * 所以 scrollView/header 的可用宽度及所有子项位置都不会变化。
     */
    void setLeftEdgeExtension(int extensionPx) {
        int wanted = Math.max(0, extensionPx);
        if (leftEdgeExtensionPx == wanted) return;
        leftEdgeExtensionPx = wanted;
        root.setPadding(dp(2) + wanted, 0, dp(2), 0);
        setPivotX(wanted);
        applyListAppearancePivot();
        Log.i(MergeShadeModule.TAG, "module left edge extension=" + wanted
                + "px rootPadLeft=" + (dp(2) + wanted));
    }

    /**
     * 缩放起点 = 通知列表区域的左上角（用户截图中的橙点）：x=列表层本地 0，
     * y=scrollView 顶部 padding（第一条通知内容的顶边，不含标题栏本身的高度）。
     * 该值随 header 高度/列表顶部缩进变化，因此每次重新测量或调整列表 padding 后同步 pivot。
     */
    private void applyListAppearancePivot() {
        if (listLayer == null || scrollView == null) return;
        listLayer.setPivotX(0f);
        listLayer.setPivotY(scrollView.getPaddingTop());
    }

    int getLeftEdgeExtensionPx() {
        return leftEdgeExtensionPx;
    }

    /** 供 OverlayController 把顶部标题栏移到原生 header_clip/headerForeground 之上的前景层。 */
    View getTopHeaderView() {
        return header;
    }

    /** 标题栏前景层的有效透明度 = 叠加层入场/退场透明度 × 内部 root 的管理态淡入淡出。 */
    float getHeaderLayerAlpha() {
        return getAlpha() * root.getAlpha() * brightnessMirrorAlpha;
    }

    boolean isHeaderLayerVisible() {
        return getVisibility() == View.VISIBLE && root.getVisibility() == View.VISIBLE;
    }

    private void applyScrollTopPadding() {
        int top = headerMeasuredHeight
                + sysDimen("notification_panel_shade_header_top_padding", 6);
        top = Math.max(0, top);
        if (scrollView.getPaddingTop() == top) return;
        scrollView.setPadding(scrollView.getPaddingLeft(), top,
                scrollView.getPaddingRight(), scrollView.getPaddingBottom());
        applyListAppearancePivot();
    }

    // ---------------------------------------------------------------- 亮度条 mirror 同步

    private void setBrightnessMirrorAlpha(float alpha) {
        float clamped = Math.max(0f, Math.min(1f, alpha));
        brightnessMirrorAlpha = clamped;
        if (scrollView != null && scrollView.getAlpha() != clamped) scrollView.setAlpha(clamped);
    }

    private void cancelBrightnessMirrorAnimation() {
        ValueAnimator animator = brightnessMirrorAnimator;
        brightnessMirrorAnimator = null;
        if (animator != null) animator.cancel();
    }

    /**
     * 原生 BrightnessSliderController 触摸亮度条时把 mirrorLifecycle 置为 STARTED：
     * SpreadRowsAnimator 在 observer 里 changeVisible(false,true,true)，除亮度条外的行
     * 以 spring(0.9,0.2) 淡出、header 切到 EMPTY_MIRROR；松手回到 CREATED 时以
     * spring(0.95,0.45) + 100ms 延迟恢复。BlurController 在同一次生命周期切换里隐藏/恢复模糊。
     * 自定义通知层不在原生行树中，这里以同样的 ease/延迟驱动列表与前景标题栏的透明度。
     */
    void animateBrightnessMirror(boolean hidden) {
        float target = hidden ? 0f : 1f;
        cancelBrightnessMirrorAnimation();
        float from = brightnessMirrorAlpha;
        if (Math.abs(from - target) < 0.0001f) {
            setBrightnessMirrorAlpha(target);
            return;
        }
        float amplitude = Math.abs(target - from);
        MiuixSpringEase.Spring ease = hidden
                ? MiuixSpringEase.brightnessMirrorHide(amplitude, MiuixSpringEase.MIN_VISIBLE_ALPHA)
                : MiuixSpringEase.brightnessMirrorShow(amplitude, MiuixSpringEase.MIN_VISIBLE_ALPHA);
        final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(ease.durationMs());
        animator.setInterpolator(ease);
        if (!hidden) animator.setStartDelay(100L); // native mirrorWithAnimate(true): setDelay(100)
        animator.addUpdateListener(a -> {
            float p = (float) a.getAnimatedValue();
            setBrightnessMirrorAlpha(from + (target - from) * p);
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                if (brightnessMirrorAnimator == animator) {
                    brightnessMirrorAnimator = null;
                    setBrightnessMirrorAlpha(target);
                }
            }
        });
        brightnessMirrorAnimator = animator;
        Log.i(MergeShadeModule.TAG, "brightness mirror " + (hidden ? "hide" : "show")
                + " alpha=" + from + "->" + target + " duration=" + ease.durationMs()
                + (hidden ? "" : " delay=100"));
        animator.start();
    }

    // ---------------------------------------------------------------- 面板展开/收起动画

    /**
     * 立即回到「隐藏待展开」状态。入场/退场变换只属于 {@link #listLayer}，外层 overlay
     * 与独立前景标题层不再一起缩放/淡出；这里直接把列表层归位并把整个容器藏起来。
     */
    void resetHiddenState() {
        animate().cancel();
        listLayer.animate().cancel();
        cancelBrightnessMirrorAnimation();
        setBrightnessMirrorAlpha(1f);
        stopMediaTicker();
        setHostImeAllowed(false);
        panelWantVisible = false;
        hidePanelAfterListOut = false;
        // Outer overlay is only the container (list + header host). Normalize any legacy
        // whole-layer transform so the header layer does not inherit it.
        setPivotX(leftEdgeExtensionPx);
        setPivotY(0f);
        setAlpha(1f);
        setScaleX(1f);
        setScaleY(1f);
        setTranslationX(0f);
        panelStretchTranslationY = 0f;
        setTranslationY(0f);
        setVisibility(INVISIBLE);
        resetHeaderClockAppearance();
        resetHeaderActionAppearance();
        resetListAppearanceHidden();
        if (notificationStack != null) notificationStack.cancelMotionForReset();
        if (notificationStack != null) notificationStack.resetAllRowAppearancesHidden();
        resetStackForReopen();
        if (notificationStack != null) notificationStack.cancelMotionForReset();
    }

    /**
     * Initial/exit end state for the list-only appearance transform. The list scales around
     * its own top-left corner (the orange point), so it must not keep the old -56/-36dp
     * translation: that moved the left edge left of pivot and made the pivot edit look no-op.
     */
    private void resetListAppearanceHidden() {
        applyListAppearancePivot();
        listLayer.setAlpha(1f);
        listLayer.setScaleX(1f);
        listLayer.setScaleY(1f);
        listLayer.setTranslationX(0f);
        listLayer.setTranslationY(0f);
        listLayer.setVisibility(INVISIBLE);
    }

    /** Outer overlay is a transparent container; only listLayer plays the panel transform. */
    private void normalizeOuterAppearance() {
        setPivotX(leftEdgeExtensionPx);
        setPivotY(0f);
        setAlpha(1f);
        setScaleX(1f);
        setScaleY(1f);
        setTranslationX(0f);
        setTranslationY(panelStretchTranslationY);
    }

    /** Mirror the native panel stretch on the whole outer layer. */
    void setPanelStretchTranslationY(float value) {
        panelStretchTranslationY = Math.max(0f, value);
        setTranslationY(panelStretchTranslationY);
    }

    /** Raw native expand height for the common changeExpand smallTransY term. */
    void setRowExpandInputs(float expandHeight) {
        if (notificationStack != null) {
            notificationStack.setRowExpandInputs(expandHeight);
        }
    }

    private void setListFollowTranslationY(float value) {
        listFollowTranslationY = value;
        if (listFollowLayer != null) listFollowLayer.setTranslationY(value);
    }

    /** Leaving or reloading the shade starts from the top with all notification groups collapsed. */
    private void resetStackForReopen() {
        int collapsed = notificationStack.collapseGroupsForReopen();
        notificationStack.resetAllRowSmallOffsets();
        int oldScroll = scrollView == null ? 0 : scrollView.getScrollY();
        if (scrollView != null) scrollView.resetToTop();
        syncHeaderWithTopOverscroll();
        refreshTopClipRequest();
        Log.i(MergeShadeModule.TAG, "stack reopen reset: collapsedGroups=" + collapsed
                + " oldScroll=" + oldScroll);
    }

    /**
     * Called only when the native control-center panel has fully collapsed
     * (expanded height reached zero or its window became invisible), not when
     * this module's shorter list-out animation ends. Mirrors native
     * NotificationStackScrollLayout.setExpandedHeight() -> setIsExpanded(false)
     * -> collapseGroups().
     */
    void onPanelFullyCollapsed() {
        resetStackForReopen();
    }

    /**
     * During a stage-3 bottom-up handoff, use the native ControlCenterExpandController's
     * expansion value directly as the overlay progress. There is no local threshold,
     * VelocityTracker decision, spring or duration here: the controller owns those.
     * The list scales about its top-left point; there is intentionally no translation.
     */
    void setPanelExpansionFromNative(float expansion) {
        float progress = Math.max(0f, Math.min(1f, expansion));
        animate().cancel();
        listLayer.animate().cancel();
        cancelBrightnessMirrorAnimation();
        setBrightnessMirrorAlpha(1f);
        panelWantVisible = progress > 0f;
        hidePanelAfterListOut = false;
        normalizeOuterAppearance();
        setVisibility(progress > 0f ? VISIBLE : INVISIBLE);
        applyListAppearancePivot();
        listLayer.setVisibility(progress > 0f ? VISIBLE : INVISIBLE);
        // T1 observation mode: no whole-list fade or scale. The list only
        // follows the clock on listFollowLayer and is hidden at zero progress.
        listLayer.setAlpha(1f);
        listLayer.setScaleX(1f);
        listLayer.setScaleY(1f);
        listLayer.setTranslationX(0f);
        listLayer.setTranslationY(0f);
        if (progress > 0f) startMediaTicker();
        if (progress <= 0f && notificationStack != null) {
            notificationStack.resetAllRowAppearancesHidden();
            notificationStack.resetAllRowSmallOffsets();
        }
    }

    /** Show the list without its own scale/alpha animation; Y belongs to listFollowLayer. */
    void animatePanelIn() {
        animate().cancel();
        listLayer.animate().cancel();
        boolean listWasHidden = listLayer.getVisibility() != VISIBLE;
        cancelBrightnessMirrorAnimation();
        setBrightnessMirrorAlpha(1f);
        panelWantVisible = true;
        hidePanelAfterListOut = false;
        // Fallback for a non-drag open: if the expand controller never emitted an intermediate
        // fractional value, do not leave the clock transparent at its p=0 transform.
        if (headerClockExpansion <= 0.01f) resetHeaderClockAppearance();
        normalizeOuterAppearance();
        setVisibility(VISIBLE);
        applyListAppearancePivot();
        listLayer.setAlpha(1f);
        listLayer.setScaleX(1f);
        listLayer.setScaleY(1f);
        listLayer.setTranslationX(0f);
        listLayer.setTranslationY(0f);
        listLayer.setVisibility(VISIBLE);
        if (notificationStack != null) {
            // The header clock makes the overlay visible before the list
            // appearance threshold. Rows created in that pre-pull window have
            // never been projected to the hidden state, so a fresh appearance
            // must start them at alpha/scale/offset 0 before playing the native
            // per-row springs. A reversed animation (listLayer still visible)
            // instead continues from the current values.
            if (listWasHidden) notificationStack.resetAllRowAppearancesHidden();
            notificationStack.animateRowsAppear();
        }
        animateHeaderActionsIn();
        startMediaTicker();
    }

    /**
     * 右侧四个控制项的出现：不改变纵向位置（与时钟的 y 关系保持），只从左侧
     * headerActionStartOffsetPx 处滑到最终 X，同时 alpha 0→1。被配置隐藏的录制按钮/
     * 通知个数保持隐藏，不强行改成 VISIBLE。
     *
     * 参数对照原生 ControlCenterHeaderExpandController 的日期出现/离开动画：
     * alpha 0↔1，translationX 0↔±normalControlDateTranslationX（最大 header_control_offset
     * =72dp），两者均为 Folme spring(-2, {0.9, 0.25})。这里方向取左（负 X），以便
     * 控制项从左侧滑出；不设置固定 300ms/ease，而是用同一 spring 数学求时长。
     */
    private void animateHeaderActionsIn() {
        animateHeaderActions(true);
    }

    /** 消失动画：与出现相反，spring 返回 alpha 0、X=-72dp；Y 仍不动。 */
    private void animateHeaderActionsOut() {
        animateHeaderActions(false);
    }

    private void animateHeaderActions(boolean entering) {
        for (View action : headerActionViews) {
            action.animate().cancel();
            if (action.getVisibility() != View.VISIBLE) {
                _applyHeaderActionStart(action);
                continue;
            }
            // One spring instance per view: Spring keeps its interpolation progress.
            MiuixSpringEase.Spring ease = MiuixSpringEase.headerControl(
                    1f, MiuixSpringEase.MIN_VISIBLE_ALPHA,
                    headerActionStartOffsetPx, MiuixSpringEase.MIN_VISIBLE_PIXELS);
            action.animate()
                    .alpha(entering ? 1f : 0f)
                    .translationX(entering ? 0f : -headerActionStartOffsetPx)
                    .setDuration(ease.durationMs())
                    .setInterpolator(ease)
                    .start();
        }
    }

    /** 回到入场起点：alpha 0、左侧 offset；只改 X/alpha，不改 Y/高度。 */
    private void resetHeaderActionAppearance() {
        for (View action : headerActionViews) {
            action.animate().cancel();
            _applyHeaderActionStart(action);
        }
        setHeaderActionTranslationY(0f);
    }

    private void _applyHeaderActionStart(View action) {
        action.setAlpha(0f);
        action.setTranslationX(-headerActionStartOffsetPx);
    }

    /**
     * 让整行控制项跟随大时钟的可见文字中心：时钟中心从状态栏时钟中心移到最终中心，
     * 控制项在各自静态 optical Y 的基础上叠加同一段 Y 位移。动画结束后叠加量为 0，
     * 仍保留原来 6dp 的视觉对齐；只改 translationY，不改容器高度/位置。
     */
    private void setHeaderActionTranslationY(float deltaY) {
        if (headerActionBaseTranslationY == null) return;
        for (int i = 0; i < headerActionViews.size() && i < headerActionBaseTranslationY.length; i++) {
            View action = headerActionViews.get(i);
            action.setTranslationY(headerActionBaseTranslationY[i] + deltaY);
        }
    }

    /** 历史通知与录制按钮都是圆按钮，直径跟「全部清除」的实际高度保持一致。 */
    private void syncHeaderRoundButtonDiameter(int diameter) {
        if (diameter <= 0) return;
        for (View button : new View[]{historyBtn, touchRecordBtn}) {
            if (button == null) continue;
            ViewGroup.LayoutParams lp = button.getLayoutParams();
            if (lp == null) continue;
            if (lp.width == diameter && lp.height == diameter) continue;
            lp.width = diameter;
            lp.height = diameter;
            button.setLayoutParams(lp);
        }
    }

    /**
     * Begin the control-center close. The list itself keeps alpha=1 and scale=1
     * and only follows the clock; the overlay hides it on the native
     * zero-expansion/visibility-lost signal.
     */
    void animatePanelOut() {
        animate().cancel();
        listLayer.animate().cancel();
        stopMediaTicker();
        setHostImeAllowed(false);
        panelWantVisible = false;
        animateHeaderActionsOut();
        // V1: per-row visible hide spring at the appearance threshold; the
        // list layer itself only becomes invisible after all rows finished.
        Runnable hideList = () -> {
            if (!panelWantVisible) {
                listLayer.setVisibility(INVISIBLE);
                if (hidePanelAfterListOut) {
                    hidePanelAfterListOut = false;
                    setVisibility(INVISIBLE);
                }
            }
        };
        if (notificationStack != null) notificationStack.animateRowsDisappear(hideList);
        else hideList.run();
    }

    /**
     * The native panel is now fully hidden. Keep the header visible at the appearance
     * threshold, but hide the whole outer container once the list's out animation is done.
     * If the list has already gone (or its out animation was not started), hide immediately.
     */
    void hidePanelContainerWhenListGone() {
        if (panelWantVisible) return;
        resetHeaderActionAppearance();
        hidePanelAfterListOut = true;
        if (listLayer.getVisibility() != VISIBLE || listLayer.getAlpha() <= 0.001f) {
            hidePanelAfterListOut = false;
            listLayer.setVisibility(INVISIBLE);
            setVisibility(INVISIBLE);
        }
    }

    /**
     * 大时钟跟随原生展开进度：从状态栏左侧时钟的屏幕位置出发，缩放到最终大时钟的
     * 位置与字号。等价于原生 NotificationHeaderExpandController 的可见性 progress 动画：
     * scale = statusBarClockSize/bigTimeSize 线性插值到 1，translation 为起终点差值乘以
     * (1-progress)。这里不切换 TextView 字号（固定大字号缩放），因为两条 native 分支
     * 的等效字号都等于同一线性插值，避免在 0.5 临界点触发布局跳变。
     * 用户确认不需要透明度渐变；横屏时 x 位移固定为 0（原生 landscape 分支），竖屏才从
     * 状态栏时钟 x 出发。
     */
    void setHeaderClockExpansion(float expansion, int statusBarClockX, int statusBarClockY,
                                 int statusBarClockWidth) {
        headerClockStatusBarX = statusBarClockX;
        headerClockStatusBarY = statusBarClockY;
        headerClockStatusBarWidth = statusBarClockWidth;
        applyHeaderClockExpansion(expansion, true);
    }

    private void applyHeaderClockExpansion(float expansion, boolean allowShowContainer) {
        float progress = Math.max(0f, Math.min(1f, expansion));
        headerClockExpansion = progress;

        int[] target = titleLayoutLocationOnScreen();
        float bigSize = Math.max(1f, titleView.getTextSize());
        float smallSize = Math.max(1f, sysDimen("status_bar_clock_size_new", 14));
        float minScale = Math.min(1f, smallSize / bigSize);
        float scale = minScale + (1f - minScale) * progress;

        float titleCenterY = target[1] + titleTextCenterOffsetY();
        boolean landscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        if (landscape) {
            // 横屏状态栏左侧时间与最终大时钟的水平宽高比不同，不能直接沿用左边缘
            // 或最终 x。单独取状态栏时钟的实际水平中心作为起点；缩放围绕标题中心，
            // 这样 p=0 时字形中心正好落在状态栏时钟中心，p=1 时回到正常布局中心。
            titleView.setPivotX(titleView.getWidth() / 2f);
            float statusCenterX = headerClockStatusBarX + headerClockStatusBarWidth / 2f;
            float titleCenterX = target[0] + titleView.getWidth() / 2f;
            titleView.setTranslationX((statusCenterX - titleCenterX) * (1f - progress));
        } else {
            // 竖屏沿用已验证的“左边缘对齐状态栏时钟左边缘”。
            titleView.setPivotX(0f);
            titleView.setTranslationX((headerClockStatusBarX - target[0]) * (1f - progress));
        }
        titleView.setPivotY(titleView.getHeight() / 2f);
        titleView.setScaleX(scale);
        titleView.setScaleY(scale);
        float titleViewCenterY = target[1] + titleView.getHeight() / 2f;
        float scaledTextOffset = (titleCenterY - titleViewCenterY) * scale;
        titleView.setTranslationY(headerClockStatusBarY
                + (titleCenterY - headerClockStatusBarY) * progress
                - titleViewCenterY - scaledTextOffset);
        titleView.setAlpha(1f);
        // 控制项的整行 Y 跟随时钟文字的可见中心：时钟中心当前相对最终位置移动了多少，
        // 控制项就叠加多少 translationY。这样任意展开进度下两者的 Y 相对关系都保持
        // 最终态的差值，同时不改变各自 6dp optical shift / 容器布局。
        float followDeltaY = (headerClockStatusBarY - titleCenterY) * (1f - progress);
        setHeaderActionTranslationY(followDeltaY);
        // T1: the complete notification list shares the same clock-relative
        // vertical delta on a wrapper outside listLayer. listLayer keeps its
        // existing scale/alpha/pivot and outer-overlay stretch stays separate.
        setListFollowTranslationY(followDeltaY);

        // The clock animates before the native appearance threshold; the list still waits
        // for its own appearance callback/animation. Showing the outer container here only
        // reveals the header (listLayer remains hidden/transparent until animatePanelIn).
        if (allowShowContainer && progress > 0f && getVisibility() != VISIBLE) {
            normalizeOuterAppearance();
            setVisibility(VISIBLE);
        }
    }

    /** Reset the clock transform to its fully-expanded geometry (used by resetHiddenState). */
    private void resetHeaderClockAppearance() {
        headerClockExpansion = 1f;
        setListFollowTranslationY(0f);
        titleView.setPivotX(0f);
        titleView.setPivotY(0f);
        titleView.setScaleX(1f);
        titleView.setScaleY(1f);
        titleView.setTranslationX(0f);
        titleView.setTranslationY(0f);
        titleView.setAlpha(1f);
        setHeaderActionTranslationY(0f);
    }

    /** Layout position (screen coordinates) without any translation/scale of the clock itself. */
    private int[] titleLayoutLocationOnScreen() {
        int x = 0;
        int y = 0;
        View v = titleView;
        while (v != null) {
            x += v.getLeft();
            y += v.getTop();
            ViewParent parent = v.getParent();
            v = parent instanceof View ? (View) parent : null;
        }
        View rootView = titleView.getRootView();
        if (rootView != null) {
            int[] rootLoc = new int[2];
            rootView.getLocationOnScreen(rootLoc);
            x += rootLoc[0];
            y += rootLoc[1];
        }
        return new int[]{x, y};
    }

    /**
     * 当前 gravity=bottom 时，文字实际竖直中心相对 TextView 顶部的偏移。动画起点/缩放
     * 用这个中心而不是 TextView 盒子的中心，避免改成底部 gravity 后状态栏时钟起点对不齐。
     */
    private float titleTextCenterOffsetY() {
        android.text.Layout layout = titleView.getLayout();
        if (layout != null && layout.getLineCount() > 0) {
            float lineCenter = (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f;
            return titleView.getTotalPaddingTop() + lineCenter
                    + clockBaselineToBottomShift(titleView);
        }
        return titleView.getHeight() / 2f;
    }

    /**
     * 数字的下缘在 baseline；即使 Gravity.BOTTOM，字体 descent 段仍留在下方，导致
     * “文字贴着容器底”看起来还差一段。只在 TextView 内部绘制时下移，不出改 TextView
     * 的布局边界/位置，让数字基线落到容器底部。
     */
    private static float clockBaselineToBottomShift(TextView view) {
        android.text.Layout layout = view.getLayout();
        if (layout == null || layout.getLineCount() <= 0) return 0f;
        float baselineInView = view.getTotalPaddingTop() + layout.getLineBaseline(0);
        // Round digits such as 3 overshoot slightly below the baseline. Leave 2dp inside
        // the view clip so the bottom antialiasing/overshoot is not cut off.
        float safety = 2f * view.getResources().getDisplayMetrics().density;
        return Math.max(0f, view.getHeight() - baselineInView - safety);
    }

    private static final class BottomAlignedClockTextView extends TextView {
        BottomAlignedClockTextView(Context context) {
            super(context);
        }

        @Override protected void onDraw(Canvas canvas) {
            float shift = clockBaselineToBottomShift(this);
            if (shift <= 0f) {
                super.onDraw(canvas);
                return;
            }
            canvas.save();
            canvas.translate(0f, shift);
            super.onDraw(canvas);
            canvas.restore();
        }
    }

    void dismissModalForPanelClose() {
        modalSession.managingPending = false;
        if (modalSession.modalHost != null || modalSession.modalHostExiting) exitManageMode(true);
    }


    /** 触点（窗口坐标）是否落在复刻通知区域内。 */
    boolean containsRawPoint(float rawX, float rawY) {
        try {
            int[] loc = new int[2];
            getLocationInWindow(loc);
            return rawX >= loc[0] && rawX <= loc[0] + getWidth()
                    && rawY >= loc[1] && rawY <= loc[1] + getHeight();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 在复刻区域以外点击：只退出通知管理界面，保留控制中心。 */
    void dismissManageFromOutside() {
        if (modalSession.modalHost == null) return;
        exitManageModeAnimated(true);
    }


    // ---------------------------------------------------------------- 数据刷新

    private static boolean isDescendantOf(View child, View root) {
        for (View current = child; current != null; ) {
            if (current == root) return true;
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /** Called before the initial refresh when attaching to the control-center host. */
    void initNotificationStack() {
        if (notificationStack != null) return;
        notificationStack = new NotificationStackHostPort(getContext(),
                new NotificationStackHostPort.Actions() {
                    @Override public void open(DataStore.Item item) {
                        listener.onClick(item);
                    }
                    @Override public void dismiss(DataStore.Item item) {
                        listener.onDismiss(item);
                    }
                    @Override public void dismissGroup(List<String> notificationKeys) {
                        listener.onDismissGroup(notificationKeys);
                    }
                    @Override public void manage(DataStore.Item item, View row) {
                        beginManagePress(row, item);
                    }
                    @Override public void reply(DataStore.Item item, View row) {
                        beginReplyPress(row, item);
                    }
                },
                new NotificationStackHostPort.MediaCards() {
            @Override public View createMinimalMediaBody(DataStore.Item item) {
                // The new card owns background/rounding/touch; this class only
                // lays out the minimal media content.
                return buildMinimalMediaContentView(item);
            }

            @Override public View createMiuiMediaBody(DataStore.Item item) {
                // 小米原生媒体样式迁入 TreeRow：正文沿用既有小米原生 builder，
                // 但不自带卡片背景，交给 TreeRow 的玻璃卡片容器负责。
                return buildMiuiMediaBody(item);
            }

            @Override public int style() { return mediaControlStyle; }
                    @Override public void decorateNativeContent(View content, DataStore.Item item) {
                        applyImAvatarDisplayModeToNative(content, item);
                    }
                    @Override public void release(View card) {
                        mediaRefs.removeIf(ui -> isDescendantOf(ui.elapsed, card));
                        rowBodyViews.remove(card);
                        rowBodyExpandedViews.remove(card);
                        rowItems.remove(card);
                        rowActions.remove(card);
                    }
                });
        listContainer.addView(notificationStack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        nsslTouchRouter = new NotificationStackTouchRouter(getContext(), scrollView,
                notificationStack, new NotificationStackTouchRouter.Listener() {
                    @Override public void onEmptySpaceClick() {
                        TouchTrace.ev("NSSL_EMPTY_CLICK", "collapse requested");
                        listener.onCollapseRequested();
                    }

                    @Override public boolean beginExpandDrag() {
                        return listener.beginExpandDrag();
                    }

                    @Override public void changeExpand(float deltaY, float distanceFromDown,
                                                        boolean finalChange) {
                        listener.changeExpand(deltaY, distanceFromDown, finalChange);
                    }

                    @Override public void finishExpandDrag(float velocityY) {
                        listener.finishExpandDrag(velocityY);
                    }

                    @Override public float maxExpandVelocity() {
                        return listener.maxExpandVelocity();
                    }

                    @Override public boolean forwardToControlCenterPanel(MotionEvent event) {
                        return listener.forwardToControlCenterPanel(event);
                    }
                });
        scrollView.setNsslTouchRouter(nsslTouchRouter);
        notificationStack.setTouchRouter(nsslTouchRouter);
    }

    void setItems(List<DataStore.Item> items, boolean animateRows) {
        List<DataStore.Item> data = items == null ? java.util.Collections.emptyList() : items;
        data = applyMediaPin(data);
        List<DataStore.Item> unhidden = new ArrayList<>();
        for (DataStore.Item item : data) {
            if (item != null && !item.unimportantEntrance) unhidden.add(item);
        }
        data = unhidden;
        lastItems = data;
        List<StackEntryModel> tree = NativeListBridge.models();
        boolean nativeSource = tree != null;
        if (!nativeSource) tree = StackEntryModel.flat(data);
        else tree = StackEntryModel.withoutUnimportantEntrance(tree);
        tree = StackEntryModel.withModuleMedia(tree, data);
        tree = StackEntryModel.withCollectedGroup(tree, data);
        for (StackEntryModel node : tree) {
            if (node.isCollectedGroup()) {
                Log.i(MergeShadeModule.TAG, "collected notification group count="
                        + node.children.size());
            }
        }
        tree = StackEntryModel.sortForDisplay(tree);
        notificationStack.submitTree(tree, animateRows);
        if (mediaRefs.isEmpty()) stopMediaTicker(); else startMediaTicker();
        int count = 0;
        boolean clearable = false;
        for (StackEntryModel node : tree) {
            count += node.notificationCount();
            clearable |= node.hasClearable();
        }
        countView.setVisibility(showNotificationCount ? View.VISIBLE : View.GONE);
        countView.setText(showNotificationCount ? String.valueOf(count) : "");
        applyClearAllState(clearable);
    }

    private void pinMediaDuringAction(String key) {
        if (key == null) return;
        mediaPinKey = key;
        mediaPinUntil = SystemClock.elapsedRealtime() + 1800L;
        main.removeCallbacks(mediaPinExpiry);
        main.postDelayed(mediaPinExpiry, 1800L);
    }

    private void onMediaPinExpired() {
        mediaPinKey = null;
        listener.onRefreshRequested();
    }

    /**
     * 媒体 APP 切换自身功能键（桌面歌词等）时可能短暂 remove → re-post 通知；在 1.8 秒的
     * 过渡窗口内若该 key 暂时缺失或短暂失去媒体会话，就用上一帧的媒体 Item 占位，
     * 避免控件整张消失再出现。超过窗口或真正切到非媒体通知后仍按正常逻辑移除/替换。
     */
    private List<DataStore.Item> applyMediaPin(List<DataStore.Item> incoming) {
        String pinKey = mediaPinKey;
        if (pinKey == null) return incoming;
        long now = SystemClock.elapsedRealtime();
        if (now > mediaPinUntil) {
            mediaPinKey = null;
            main.removeCallbacks(mediaPinExpiry);
            return incoming;
        }
        DataStore.Item old = null;
        List<DataStore.Item> prev = lastItems;
        if (prev != null) {
            for (DataStore.Item it : prev) {
                if (it != null && pinKey.equals(it.key) && isMediaNotification(it)) {
                    old = it;
                    break;
                }
            }
        }
        if (old == null) return incoming;
        int index = -1;
        for (int i = 0; i < incoming.size(); i++) {
            DataStore.Item it = incoming.get(i);
            if (it != null && pinKey.equals(it.key)) {
                index = i;
                break;
            }
        }
        if (index >= 0 && isMediaNotification(incoming.get(index))) {
            // 媒体通知已真正回来：立即解除占位，后续使用最新会话数据。
            mediaPinKey = null;
            main.removeCallbacks(mediaPinExpiry);
            return incoming;
        }
        List<DataStore.Item> out = new ArrayList<>(incoming);
        if (index >= 0) {
            out.set(index, old);
        } else {
            out.add(0, old);
        }
        return out;
    }


    private void applyClearAllState(boolean enabled) {
        clearAllEnabled = enabled;
        clearAllBtn.setVisibility(View.VISIBLE);
        clearAllBtn.setTextColor(enabled ? 0xFFFFFFFF : 0x59FFFFFF);
        clearAllBg.setColor(enabled ? 0x2EFFFFFF : 0x0FFFFFFF);
        clearAllBg.setStroke(Math.max(1, dp(1)), enabled ? 0x59FFFFFF : 0x1FFFFFFF);
    }

    private void applyAppIconBadgeShadow(ImageView badge, float elevation) {
        badge.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                Drawable d = badge.getDrawable();
                if (d != null) {
                    try {
                        d.getOutline(outline);
                        if (!outline.isEmpty()) return;
                    } catch (Throwable ignored) {
                    }
                }
                int w = view.getWidth();
                int h = view.getHeight();
                if (w > 0 && h > 0) {
                    outline.setRoundRect(0, 0, w, h, Math.min(w, h) * 0.24f);
                } else {
                    outline.setEmpty();
                }
            }
        });
        badge.setElevation(elevation);
    }

    private static int blendArgb(int from, int to, float f) {
        f = f < 0f ? 0f : (f > 1f ? 1f : f);
        int a = Math.round(((from >>> 24) & 0xff) + (((to >>> 24) & 0xff) - ((from >>> 24) & 0xff)) * f);
        int r = Math.round(((from >>> 16) & 0xff) + (((to >>> 16) & 0xff) - ((from >>> 16) & 0xff)) * f);
        int g = Math.round(((from >>> 8) & 0xff) + (((to >>> 8) & 0xff) - ((from >>> 8) & 0xff)) * f);
        int b = Math.round((from & 0xff) + ((to & 0xff) - (from & 0xff)) * f);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    // ---------------------------------------------------------------- 行视图

    private GradientDrawable cardBackground() {
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{0x40FFFFFF, 0x1FFFFFFF});
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(24));
        bg.setStroke(Math.max(1, dp(1)), 0x4DFFFFFF);
        return bg;
    }

    private View createRow(final DataStore.Item item, boolean showAppMeta) {
        final Context ctx = getContext();
        // 重写第一步：最基础的「普通纯文字通知」尝试用 Android framework 的
        // Notification.Builder 重建原生模板 View（recoverBuilder→createContentView→apply）。
        // 失败自动回退到下面的自绘卡片；有媒体/富样式/进度/回复按钮的仍走旧路。
        if (!creatingModalCopy && !showAppMeta && useNativeTemplateCard(item)) {
            try {
                View nativeView = NativeCardFactory.buildContent(ctx, item);
                if (nativeView != null) {
                    applyImAvatarDisplayModeToNative(nativeView, item);
                    // 照抄 MiuiNotificationTemplateViewWrapper.onContentUpdated 的 dark-bg 文字颜色等。
                    NativeViewWrapperLite wrapper = NativeViewWrapperLite.wrap(nativeView, item);
                    ListNotificationRow holder = new ListNotificationRow(ctx);
                    holder.setBackground(cardBackground());
                    holder.setClickable(true);
                    holder.setFocusable(true);
                    holder.setListContent(nativeView, wrapper);
                    holder.setOnClickListener(v -> listener.onClick(item));
                    // 2025 messaging 折叠模板自带的展开按钮（NotificationExpandButton，0x102032e）：
                    // 原生 NotificationContentView 会给它 set mExpandClickListener（点击展开通知）。
                    // 本工程把“展开”映射为进入模态 → 箭头点击 = 长按进入模态（beginManagePress）。
                    attachNativeExpandButtonClick(nativeView, holder, item);
                    return holder;
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "native card build failed pkg=" + item.pkg, t);
            }
        }
        final boolean mediaNotification = isMediaNotification(item);
        if (!showAppMeta && mediaNotification) {
            if (mediaControlStyle == ConfigStore.MEDIA_STYLE_MIUI) {
                return createMediaCard(item);
            }
            if (mediaControlStyle == ConfigStore.MEDIA_STYLE_MINIMAL) {
                return createMinimalMediaCard(item);
            }
        }
        // 富样式（实验性）：按需给卡片追加额外内容；不支持/关闭的样式走普通卡片
        final boolean rich = !mediaNotification && hasRichParts(item);
        final boolean progressOn = !mediaNotification && showsProgress(item);
        final ProgressRef progressRef = progressOn ? new ProgressRef() : null;
        // 只有“可回复”或“普通文字按钮”才把展开图标移到卡片右下；媒体通知仍走旧展开方式。
        final boolean replyOn = hasFreeFormReply(item);
        final boolean plainButtonsOn = !replyOn && !mediaNotification && btnRichOn(item);
        final String actionTag = replyOn ? "r" : (plainButtonsOn ? "b" : null);
        final ActionUi actionUi = (!showAppMeta && actionTag != null) ? new ActionUi() : null;
        // 右侧头像样式：IM largeIcon 以圆角方形放在时间下方，原应用图标仍在左侧。
        final boolean avatarRight = avatarDisplayMode == ConfigStore.AVATAR_MODE_RIGHT
                && usesImAvatar(item) && !showAppMeta;
        final LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(rich ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (!rich) row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(cardBackground());
        row.setClickable(true);
        row.setFocusable(true);
        row.setClipChildren(false);
        row.setClipToPadding(false);

        // 头部一行（普通卡片就是整张卡）：图标 + 文字区
        final LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(14), dp(12), dp(16), dp(12));
        row.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        top.addView(createLeadingIcon(item), new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(13), 0, 0, 0);

        if (showAppMeta) {
            LinearLayout meta = new LinearLayout(ctx);
            meta.setOrientation(LinearLayout.HORIZONTAL);
            meta.setGravity(Gravity.CENTER_VERTICAL);

            TextView app = new TextView(ctx);
            app.setText(item.appLabel == null ? "" : item.appLabel);
            app.setTextColor(0xCCFFFFFF);
            app.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            app.setSingleLine(true);
            app.setEllipsize(TextUtils.TruncateAt.END);
            meta.addView(app, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView time = new TextView(ctx);
            time.setText(formatTime(item.time));
            time.setTextColor(0xB3FFFFFF);
            time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            meta.addView(time, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.bottomMargin = dp(1);
            texts.addView(meta, mlp);
        }

        // 标题行（时间放在标题右侧，和原生卡片一致）
        LinearLayout titleLine = new LinearLayout(ctx);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView progressCaption = null;

        TextView titleV = new TextView(ctx);
        titleV.setText(item.title == null ? "" : item.title);
        rowItems.put(row, item);
        titleV.setTextColor(0xFFFFFFFF);
        titleV.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        titleV.setTypeface(Typeface.DEFAULT_BOLD);
        titleV.setSingleLine(true);
        titleV.setEllipsize(TextUtils.TruncateAt.END);

        if (showAppMeta) {
            titleLine.addView(titleV, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else if (progressOn) {
            // 原生进度模板（MiuiNotificationProgressViewWrapper/BuilderRemoteViews）：
            // 标题与正文同一行（正文靠右、小字），进度条在文字列下方；不显示时间，也不另起正文行。
            titleLine.addView(titleV, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            progressCaption = new TextView(ctx);
            progressCaption.setText(item.text == null ? "" : item.text);
            progressCaption.setTextColor(0xCCFFFFFF);
            progressCaption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            progressCaption.setSingleLine(true);
            progressCaption.setEllipsize(TextUtils.TruncateAt.END);
            progressCaption.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            progressCaption.setMaxWidth(dp(190));
            LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            capLp.leftMargin = dp(8);
            titleLine.addView(progressCaption, capLp);
            progressRef.caption = progressCaption;
            progressRef.title = titleV;
        } else {
            titleLine.addView(titleV, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (!avatarRight) {
                TextView time = new TextView(ctx);
                time.setText(formatTime(item.time));
                time.setTextColor(0xB3FFFFFF);
                time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                time.setPadding(dp(8), 0, 0, 0);
                if (actionUi != null) {
                    // 折叠时时间在右侧独立列（图标上方）；展开后右列隐藏，时间回到标题行，和当前展开态一致。
                    time.setVisibility(View.GONE);
                    actionUi.inlineTime = time;
                }
                titleLine.addView(time, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
        texts.addView(titleLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 正文：富样式（图片大图/多行/消息）另有内容时收起普通正文；回复通知折叠时仍显示普通正文，
        // 只有点回复图标展开输入框后才把正文暂时隐藏（见 addActionDisclosure）。
        TextView bodyV = null;
        boolean richBody = rich && richHasOwnText(item);
        if (!richBody && !progressOn && item.text != null && !item.text.isEmpty()) {
            TextView textV = new TextView(ctx);
            textV.setText(item.text);
            textV.setTextColor(0xE6FFFFFF);
            textV.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            textV.setMaxLines(2);
            textV.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(2);
            if (creatingModalCopy) {
                // 模态副本：同一块正文用两个 child 叠放（原生 mContractedChild ↔ mExpandedChild 两套
                // content view 的思路）：折叠态 2 行 + ellipsize END；展开态 maxLines 8。
                // 展开/收起时两个 child alpha 交叉淡化 => 第二行行尾「省略号」渐变效果。
                ModalContentView bodyBox = new ModalContentView(ctx);
                bodyBox.setContractedChild(textV);
                TextView expandedText = new TextView(ctx);
                expandedText.setText(item.text);
                expandedText.setTextColor(0xE6FFFFFF);
                expandedText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
                expandedText.setMaxLines(8);
                expandedText.setEllipsize(TextUtils.TruncateAt.END);
                expandedText.setVisibility(View.GONE);
                bodyBox.setExpandedChild(expandedText);
                bodyBox.selectLayout(false, true);
                texts.addView(bodyBox, tlp);
                rowBodyExpandedViews.put(row, expandedText);
            } else {
                texts.addView(textV, tlp);
            }
            bodyV = textV;
            rowBodyViews.put(row, textV);
        }
        if (actionUi != null) actionUi.body = bodyV;

        top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (actionUi != null) attachActionUi(top, item, actionTag, actionUi, avatarRight);
        else if (avatarRight) attachRightAvatar(top, item);

        if (rich) {
            buildRichBody(item, row, titleV, texts, progressRef, actionUi);
        }

        // 常驻/不可清除的通知也允许左右滑动，只是松手必定回弹
        return row;
    }

    private void attachNativeExpandButtonClick(View nativeView, View holder, final DataStore.Item item) {
        try {
            View btn = nativeView.findViewById(0x102032e); // android:id/expand_button
            if (btn == null) return;
            btn.setOnClickListener(v -> {
                if (isManaging() || isManageExitingNow()) return;
                beginManagePress(holder, item);
            });
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "attach expand button click failed", t);
        }
    }

    // ================================================================ 富样式通知（实验性）
    // 参考原生：NotificationRowContentBinderInjectorImpl.buildBigBaseContent（带按钮的展开态才显示
    // actions）、MiuiNotificationTemplateViewWrapper、handleProgressBar/handleLargeIcon/handleActions。
    // 外观取 HyperOS 原生尺寸：action 文字 13.09sp、行高 29.09dp、按钮间距 12dp、左右 padding 7dp、
    // 内容左 63dp/右 15dp。无玻璃模糊。

    /** 行内“展开”区块的隐藏/显示：只在它自己的可见性变化时改签名，不触发重建。 */
    private final class RvRef {
        final DataStore.Item item;
        final String tag;
        View view;
        boolean shown;
        String text;

        RvRef(DataStore.Item item, String tag, String text) {
            this.item = item;
            this.tag = tag;
            this.text = text;
        }

        void setShown(boolean s) {
            if (s == shown) return;
            shown = s;
            if (view != null) view.setVisibility(s ? View.VISIBLE : View.GONE);
            if (item != null) recomputeExpandedSig(item);
        }
    }

    /** 每个 Item 当前各行绑定的 RvRef（数据更新→重建→旧行引用自然失效，随 rebuild 清空）。 */
    private final Map<DataStore.Item, List<RvRef>> richRefs = new HashMap<>();

    /** 回复/按钮卡片的右下角展开控件，以及展开后要切换的视图引用。 */
    private static final class ActionUi {
        LinearLayout rightCol;
        View trigger;
        TextView inlineTime;
        TextView body;
    }

    /** 一张回复/按钮卡片的可展开内容；进入长按管理态时由它把卡片临时展开为输入框/按钮行。 */
    private final class RowAction {
        final View row;
        final LinearLayout wrap;
        final ActionUi ui;
        final String tag;
        final int wrapOrigHeight;
        boolean expanded;

        RowAction(View row, LinearLayout wrap, ActionUi ui, String tag) {
            this.row = row;
            this.wrap = wrap;
            this.ui = ui;
            this.tag = tag;
            ViewGroup.LayoutParams wlp = wrap.getLayoutParams();
            this.wrapOrigHeight = wlp instanceof LinearLayout.LayoutParams
                    ? ((LinearLayout.LayoutParams) wlp).height : ViewGroup.LayoutParams.WRAP_CONTENT;
        }

        void apply(boolean show) {
            expanded = show;
            wrap.setVisibility(show ? View.VISIBLE : View.GONE);
            // 用户要求：展开后右侧按钮不显示，但时间位置不变，并保留原按钮的空白占位。
            // 按钮用 INVISIBLE（仍参与测量）而不是 GONE，右列/时间保持与折叠态相同，正文
            // 可用宽度不变，不会因重新换行造成卡片高度或下方菜单跳动。
            if (ui.inlineTime != null) ui.inlineTime.setVisibility(View.GONE);
            if (ui.rightCol != null) ui.rightCol.setVisibility(View.VISIBLE);
            if (ui.trigger != null) ui.trigger.setVisibility(show ? View.INVISIBLE : View.VISIBLE);
            // 回复展开态也保留正文（此前这里把回复正文隐藏了，导致展开后只剩标题+输入框）。
            if (ui.body != null) ui.body.setVisibility(View.VISIBLE);
            if (!show) resetWrapVisual();
        }

        /** 退出动画/立即退出后恢复 wrap 的布局参数与透明度，避免影响下次进入管理态或滑删动画。 */
        void resetWrapVisual() {
            wrap.setAlpha(1f);
            ViewGroup.LayoutParams wlp = wrap.getLayoutParams();
            if (wlp instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) wlp).height = wrapOrigHeight;
                wrap.setLayoutParams(wlp);
            }
        }
    }

    /** 行视图 → 可展开内容（仅回复/普通按钮卡片）；WeakHashMap 防止旧行长期占用。 */
    private final Map<View, RowAction> rowActions = new WeakHashMap<>();

    /** 进度通知当前绑定的原位更新目标（key → 标题/正文/ProgressBar）。 */
    private static final class ProgressRef {
        TextView title;
        TextView caption;
        android.widget.ProgressBar bar;
    }

    private final Map<String, ProgressRef> progressRefs = new HashMap<>();
    private final List<MediaUi> mediaRefs = new ArrayList<>();
    /** 跨卡片重建保留的平滑进度状态，避免媒体 APP 的延迟快照让圆点横向跳动。 */
    private final Map<String, MediaDisplayState> mediaDisplayStates = new HashMap<>();
    /** 切换媒体 APP 自身按钮（例如桌面歌词）时，部分 APP 会短暂撤下再重发通知；在此期间保留卡片。 */
    private String mediaPinKey;
    private long mediaPinUntil;
    private final Runnable mediaPinExpiry = this::onMediaPinExpired;
    private boolean mediaTickerRunning;
    private final Runnable mediaTicker = new Runnable() {
        @Override
        public void run() {
            mediaTickerRunning = false;
            if (mediaRefs.isEmpty() || getVisibility() != View.VISIBLE
                    || getWindowToken() == null) return;
            for (MediaUi ui : mediaRefs) {
                ui.refresh();
            }
            mediaTickerRunning = true;
            main.postDelayed(this, 250);
        }
    };

    private void startMediaTicker() {
        if (mediaRefs.isEmpty() || getVisibility() != View.VISIBLE
                || getWindowToken() == null || mediaTickerRunning) return;
        mediaTickerRunning = true;
        main.removeCallbacks(mediaTicker);
        main.post(mediaTicker);
    }

    private void stopMediaTicker() {
        mediaTickerRunning = false;
        main.removeCallbacks(mediaTicker);
    }

    private DataStore.Item mediaItemByKey(String key) {
        List<DataStore.Item> list = lastItems;
        if (key == null || list == null) return null;
        for (DataStore.Item it : list) {
            if (it != null && key.equals(it.key)) return it;
        }
        return null;
    }

    private void recomputeExpandedSig(DataStore.Item item) {
        if (item == null) return;
        List<RvRef> list = richRefs.get(item);
        if (list == null) return;
        StringBuilder sb = new StringBuilder();
        for (RvRef r : list) {
            if (r.shown) sb.append(r.tag);
        }
        item.expandedSig = sb.toString();
    }

    /** 原生只取真正允许自由输入的 RemoteInput；仅带选项/不允许输入的 RemoteInput 按普通按钮处理。 */
    private static RemoteInput freeFormInput(DataStore.Item.ActionInfo ai) {
        if (ai == null || ai.remoteInputs == null) return null;
        for (RemoteInput ri : ai.remoteInputs) {
            if (ri != null && ri.getAllowFreeFormInput()) return ri;
        }
        return null;
    }

    private static boolean hasFreeFormReply(DataStore.Item item) {
        if (item == null || item.actions == null) return false;
        for (DataStore.Item.ActionInfo a : item.actions) {
            if (freeFormInput(a) != null) return true;
        }
        return false;
    }

    /** 与原生 handleProgressBar 的 hasProgress 一致：max != 0 || indeterminate。 */
    private boolean showsProgress(DataStore.Item item) {
        return item != null && item.progress >= 0
                && (item.progressMax > 0 || item.progressIndeterminate);
    }

    private static boolean isMsgStyle(DataStore.Item item) {
        return item != null && item.template != null && item.template.contains("MessagingStyle");
    }

    private static boolean isMediaStyle(DataStore.Item item) {
        return item != null && item.template != null && item.template.contains("MediaStyle");
    }

    private static boolean isMediaNotification(DataStore.Item item) {
        return item != null && (item.isMedia || isMediaStyle(item));
    }

    private static boolean isInboxStyle(DataStore.Item item) {
        return item != null && item.template != null && item.template.contains("InboxStyle");
    }

    /** 是否启用「按钮」富样式（普通按钮或聊天的可回复按钮）。 */
    private boolean btnRichOn(DataStore.Item item) {
        return item != null && item.actions != null && !item.actions.isEmpty();
    }

    /**
     * 这张卡片是否需要富样式布局（与普通卡不同）：
     * 有启用的按钮 / 启用的回复或无 RemoteInput 的 MessagingStyle / 图片 / 开启的媒体进度 / 进度条 /
     * 多行（Inbox）/ 聊天消息（Messaging，含回复）/ 启用的进度条。
     */
    private boolean hasRichParts(DataStore.Item item) {
        if (item == null) return false;
        if (btnRichOn(item)) return true;
        if (isMsgStyle(item)) return true;
        if (hasFreeFormReply(item)) return true;
        if (item.bigPicture != null) return true;
        if (isMediaStyle(item)) return true;
        if (showsProgress(item)) return true;
        if (item.textLines != null && item.textLines.length > 0 && isInboxStyle(item)) return true;
        return false;
    }

    /** 富样式卡片是否用自己的正文区（大图 / 多行 / 消息 / 回复），普通 text 不再重复显示。 */
    private boolean richHasOwnText(DataStore.Item item) {
        if (item == null) return false;
        if (item.bigPicture != null) return true;
        if (isMsgStyle(item)) return true;
        if (item.textLines != null && item.textLines.length > 0 && isInboxStyle(item)) return true;
        return false;
    }

    /** 卡片富样式区：进度条写入文字列（标题下方）；图片/多行/消息/按钮仍追加在卡片底部。 */
    private void buildRichBody(final DataStore.Item item, final LinearLayout card, final TextView titleV,
                               final LinearLayout texts, final ProgressRef progressRef,
                               final ActionUi actionUi) {
        boolean mediaOn = isMediaStyle(item);
        boolean replyOn = hasFreeFormReply(item);
        int actionCount = btnRichOn(item) ? item.actions.size() : 0;

        // 1) 图片（BigPictureStyle）：卡片底部铺一张横向大图（原生在文字下方、圆角卡片内）
        if (item.bigPicture != null) {
            LinearLayout wrap = new LinearLayout(getContext());
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setPadding(dp(15), 0, dp(15), dp(12));
            ImageView iv = new ImageView(getContext());
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(item.bigPicture);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0x33FFFFFF);
            bg.setCornerRadius(dpF(14));
            iv.setClipToOutline(false);
            iv.setBackground(bg);
            int h = dp(160);
            if (item.bigPicture.getWidth() > 0 && item.bigPicture.getHeight() > 0) {
                // 宽度未知（重建时还没 layout），按内容区近似宽度算高度，上限 220dp
                float ratio = item.bigPicture.getHeight() / (float) item.bigPicture.getWidth();
                int approxW = Math.max(1, card.getWidth() - dp(30));
                if (approxW > dp(30)) h = Math.min(dp(220), Math.max(dp(80), Math.round(approxW * ratio)));
            }
            wrap.addView(iv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, h));
            card.addView(wrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // 2) 进度条：在文字列内、标题行下方，不跨到图标下方，不在右侧另加百分比（原生没有）。
        if (progressRef != null) {
            attachProgressBar(item, texts, progressRef);
        }

        // 3) InboxStyle 多行文本（标题行取 EXTRA_TITLE_BIG / 首行）
        if (item.textLines != null && item.textLines.length > 0 && isInboxStyle(item)) {
            addInboxBlock(item, card, titleV);
        } else if (item.textLines != null && item.textLines.length > 1) {
            addInboxBlock(item, card, titleV);
        }

        // 4) MessagingStyle 消息行
        if (isMsgStyle(item) && item.messages != null && !item.messages.isEmpty()) {
            addMessagingBlock(item, card);
        }

        // 5) 按钮 / 回复 / 媒体控件：按开关追加在卡片底部
        if (actionCount > 0 || mediaOn || replyOn) {
            addActionsBlock(item, card, true, actionUi);
        }
    }

    /** 创建并登记进度条；后续同一通知的进度更新只改这里登记过的视图，不重建整张列表。 */
    private void attachProgressBar(DataStore.Item item, LinearLayout texts, ProgressRef ref) {
        android.widget.ProgressBar pb = new android.widget.ProgressBar(getContext(), null,
                android.R.attr.progressBarStyleHorizontal);
        pb.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        pb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x40FFFFFF));
        pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(5);
        lp.bottomMargin = dp(1);
        lp.rightMargin = dp(2);
        texts.addView(pb, lp);
        ref.bar = pb;
        if (item.key != null) progressRefs.put(item.key, ref);
        applyProgressFields(ref, item);
    }

    /** 原位刷新标题/正文/进度值；ProgressBar.setProgress 自带系统同一套进度绘制。 */
    private void applyProgressFields(ProgressRef ref, DataStore.Item item) {
        if (ref == null || item == null) return;
        if (ref.title != null) ref.title.setText(item.title == null ? "" : item.title);
        if (ref.caption != null) ref.caption.setText(item.text == null ? "" : item.text);
        android.widget.ProgressBar pb = ref.bar;
        if (pb == null) return;
        if (item.progressIndeterminate) {
            if (!pb.isIndeterminate()) pb.setIndeterminate(true);
        } else {
            if (pb.isIndeterminate()) pb.setIndeterminate(false);
            int max = Math.max(1, item.progressMax);
            if (pb.getMax() != max) pb.setMax(max);
            pb.setProgress(Math.max(0, Math.min(max, item.progress)));
        }
    }

    private TextView richBodyText(int color, float size) {
        TextView tv = new TextView(getContext());
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        tv.setLineSpacing(dpF(2), 1f);
        return tv;
    }

    private void addInboxBlock(final DataStore.Item item, final LinearLayout card, final TextView titleV) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(63), 0, dp(15), dp(10));
        if (item.styleTitle != null && !item.styleTitle.isEmpty()) {
            TextView st = new TextView(getContext());
            st.setText(item.styleTitle);
            st.setTextColor(0xFFFFFFFF);
            st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            st.setTypeface(Typeface.DEFAULT_BOLD);
            st.setSingleLine(true);
            st.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stlp.bottomMargin = dp(2);
            box.addView(st, stlp);
        }
        for (CharSequence line : item.textLines) {
            if (line == null) continue;
            TextView tv = richBodyText(0xE6FFFFFF, 14f);
            tv.setText(line);
            tv.setMaxLines(1);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(1);
            box.addView(tv, lp);
        }
        card.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addMessagingBlock(final DataStore.Item item, final LinearLayout card) {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(63), 0, dp(15), dp(10));
        int n = item.messages.size();
        int start = Math.max(0, n - 3);
        for (int i = start; i < n; i++) {
            String[] m = item.messages.get(i);
            if (m == null) continue;
            String who = m[0] == null ? "" : m[0];
            String txt = m[1] == null ? "" : m[1];
            TextView tv = richBodyText(0xE6FFFFFF, 14f);
            SpannableStringBuilder sb = new SpannableStringBuilder();
            if (!who.isEmpty()) {
                int a = sb.length();
                sb.append(who).append("  ");
                sb.setSpan(new StyleSpan(Typeface.BOLD), a, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            sb.append(txt);
            tv.setText(sb);
            tv.setMaxLines(3);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = i == start ? 0 : dp(3);
            box.addView(tv, lp);
        }
        card.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /**
     * 按钮区：
     *  - 普通按钮：默认折叠成右侧小箭头，展开后显示一行等宽文字按钮（对应原生 buildBigBaseContent 的 actions 行）；
     *  - 可回复（存在 allowFreeFormInput=true 的 RemoteInput）：直接显示输入框 + 发送；若同时还有普通按钮，
     *    普通按钮仍放在输入框下方，不再被回复分支吞掉；
     *  - 媒体通知：维持原有折叠图标行，本轮不扩展。
     */
    private void addActionsBlock(final DataStore.Item item, final LinearLayout card, boolean enabled,
                                 final ActionUi actionUi) {
        final List<DataStore.Item.ActionInfo> acts = item.actions == null
                ? new ArrayList<DataStore.Item.ActionInfo>() : item.actions;
        boolean replyish = hasFreeFormReply(item);
        boolean media = isMediaStyle(item) && !replyish;
        if (media) {
            if (!enabled) return;
            if (acts.isEmpty()) {
                // 媒体样式但没有任何可点的控件：只保留右上角小箭头（和原生紧凑态一致，点开为空）
                LinearLayout empty = new LinearLayout(getContext());
                addDisclosureToggle(item, card, empty, makePill(item, "m"), "m");
                return;
            }
            final LinearLayout wrap = new LinearLayout(getContext());
            wrap.setOrientation(LinearLayout.VERTICAL);
            final LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(63), 0, dp(15), dp(12));
            for (int i = 0; i < acts.size(); i++) {
                final DataStore.Item.ActionInfo ai = acts.get(i);
                if (ai == null || (ai.pi == null && ai.title == null)) continue;
                View btn = makeActionButton(item, ai, true);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (row.getChildCount() > 0) blp.leftMargin = dp(8);
                row.addView(btn, blp);
            }
            if (row.getChildCount() == 0) return;
            wrap.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addDisclosureToggle(item, card, wrap, makePill(item, "m"), "m");
            return;
        }

        // ---- 回复（自由输入）：直接展开输入框 + 发送；普通按钮（如有）排在输入框下方
        if (replyish) {
            final LinearLayout wrap = new LinearLayout(getContext());
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.addView(buildReplyRow(item), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (enabled) {
                final boolean iconStyle = isMediaStyle(item);
                LinearLayout row = new LinearLayout(getContext());
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(63), 0, dp(15), dp(8));
                row.setBaselineAligned(false);
                for (DataStore.Item.ActionInfo ai : acts) {
                    if (ai == null || freeFormInput(ai) != null) continue;
                    if (!iconStyle && (ai.title == null || ai.title.isEmpty())) continue;
                    View btn = makeActionButton(item, ai, iconStyle);
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (row.getChildCount() > 0) blp.leftMargin = dp(12);
                    row.addView(btn, blp);
                }
                if (row.getChildCount() > 0) {
                    wrap.addView(row, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }
            if (actionUi != null) {
                addActionDisclosure(item, card, wrap, "r", actionUi, false);
            } else {
                addDisclosureToggle(item, card, wrap, makePill(item, "r"), "r", true);
            }
            return;
        }

        // ---- 普通按钮：一行文字按钮
        if (!enabled || acts.isEmpty()) return;
        final LinearLayout wrap = new LinearLayout(getContext());
        wrap.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(15), 0, dp(15), dp(10));
        row.setBaselineAligned(false);
        for (int i = 0; i < acts.size(); i++) {
            final DataStore.Item.ActionInfo ai = acts.get(i);
            if (ai == null) continue;
            if (ai.title == null || ai.title.isEmpty()) continue;
            TextView btn = makeActionButton(item, ai, false);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (row.getChildCount() > 0) blp.leftMargin = dp(12);
            row.addView(btn, blp);
        }
        if (row.getChildCount() == 0) return;
        wrap.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (actionUi != null) {
            addActionDisclosure(item, card, wrap, "b", actionUi, false);
        } else {
            addDisclosureToggle(item, card, wrap, makePill(item, "b"), "b");
        }
    }

    /** 收起态的“展开”胶囊：右侧一个圆形小箭头（仿折叠分组标题栏的 chevron 胶囊）。 */
    private FrameLayout makePill(final DataStore.Item item, final String tag) {
        final Context ctx = getContext();
        final FrameLayout pill = new FrameLayout(ctx);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setShape(GradientDrawable.OVAL);
        pbg.setColor(0x1FFFFFFF);
        pbg.setStroke(Math.max(1, dp(1)), 0x3DFFFFFF);
        pill.setBackground(pbg);
        ChevronView cv = new ChevronView(ctx);
        cv.setTag("chevron");
        FrameLayout.LayoutParams cvlp = new FrameLayout.LayoutParams(dp(14), dp(14));
        cvlp.gravity = Gravity.CENTER;
        pill.addView(cv, cvlp);
        pill.setClickable(true);
        return pill;
    }

    /** 常见的 IM/短信包名：即使模板为空，只要带 largeIcon 就按“头像主图 + 应用角标”渲染。 */
    private static final Set<String> IM_PACKAGES = new HashSet<>(Arrays.asList(
            "com.tencent.mobileqq", "com.tencent.mobileqqi", "com.tencent.minihd.qq",
            "com.tencent.qqlite", "com.tencent.tim", "com.tencent.mm", "com.tencent.wework",
            "com.alibaba.android.rimet", "com.dingtalk", "org.telegram.messenger",
            "org.telegram.messenger.web", "org.telegram.plus", "com.whatsapp", "com.whatsapp.w4b",
            "com.facebook.orca", "com.instagram.android", "com.discord", "com.microsoft.teams",
            "com.slack", "com.google.android.apps.messaging", "com.android.mms",
            "com.samsung.android.messaging", "com.xiaomi.channel"
    ));

    /** 是否是带头像的 IM 消息：必须有图片头像，并且属于消息类别 / MessagingStyle / 已知 IM 包。 */
    private boolean usesImAvatar(DataStore.Item item) {
        if (item == null || item.largeIcon == null) return false;
        return isMsgStyle(item)
                || "msg".equals(item.category)
                || "android.category.msg".equals(item.category)
                || (item.pkg != null && IM_PACKAGES.contains(item.pkg));
    }

    /**
     * 哪些通知先走原生模板 View 链路（重新构建 contracted/expanded）。带头像的 IM 通知（QQ 等）
     * 的模板依赖 MIUI wrapper 的额外 onContentUpdated 修正，暂时仍走原来的自绘实现。
     */
    private boolean useNativeTemplateCard(DataStore.Item item) {
        // P2 迁移：除媒体以外的通知类型
        // 全部走原生模板（普通文字/BigText/普通按钮/进度/Inbox/Messaging/IM 头像）。
        // BigPicture 也走原生模板（big 内容由 MiuiClassicTemplateFactory 的
        // 原生 BigPicture 分支构造）；RemoteInput 列表行也走原生模板，回复
        // 输入模态仍复用 createModalCopy 的旧完整回复 UI。
        if (item == null || item.sbn == null) return false;
        // 媒体：只有“媒体控件样式 = 系统模板”时才走原生模板（framework 2025 media 模板）；
        // 小米原生 / 基本功能两个自绘样式继续由 createRow 的旧分支处理。
        if (isMediaNotification(item)) {
            return mediaControlStyle == ConfigStore.MEDIA_STYLE_TEMPLATE;
        }
        return true;
    }

    /** 普通通知：应用图标；带头像 IM：圆形图片头像占原图标位，应用图标缩小放进头像右下角。 */
    private View createLeadingIcon(final DataStore.Item item) {
        final Context ctx = getContext();
        // 「不显示」和「右侧」模式左侧都保持普通应用图标；只有「APP图标位置」用大头像占位。
        if (!usesImAvatar(item) || avatarDisplayMode != ConfigStore.AVATAR_MODE_ICON) {
            ImageView icon = new ImageView(ctx);
            if (item.icon != null) icon.setImageDrawable(item.icon);
            return icon;
        }
        FrameLayout box = new FrameLayout(ctx);
        AvatarView avatar = new AvatarView(ctx);
        avatar.setBitmap(item.largeIcon);
        box.addView(avatar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ImageView badge = new ImageView(ctx);
        if (item.icon != null) badge.setImageDrawable(item.icon);
        // 直接显示 APP 图标原本的形状（圆形/圆角方形等由图标自身遮罩决定），
        // 不再额外套白色圆底和描边。
        badge.setScaleType(ImageView.ScaleType.FIT_CENTER);
        badge.setBackground(null);
        badge.setPadding(0, 0, 0, 0);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(20), dp(20));
        blp.gravity = Gravity.END | Gravity.BOTTOM;
        box.addView(badge, blp);
        applyAppIconBadgeShadow(badge, dpF(2.5f));
        return box;
    }

    /**
     * 原生模板路径的 IM 头像位置。
     *
     * 2025 迁移后，原生模板固定把 largeIcon 放在 right_icon（即设置里的「右侧」）。
     * 这里在交给 NativeViewWrapperLite 前处理其余两种自定义位置：
     *  - 不显示：隐藏 right_icon，保留模板自己的应用图标；
     *  - APP图标位置：隐藏 right_icon，并把原应用图标位置换成圆形头像 + 右下角应用角标。
     * 必须在 wrap 之前处理，让 wrapper resolve 到的 right_icon 初始可见性就是隐藏后的状态，
     * 这样它重新计算正文右边距时不会继续为已经不显示的右侧头像留空。
     */
    private void applyImAvatarDisplayModeToNative(View nativeView, DataStore.Item item) {
        if (nativeView == null || item == null || !usesImAvatar(item)
                || avatarDisplayMode == ConfigStore.AVATAR_MODE_RIGHT) return;
        try {
            Context c = nativeView.getContext();
            if (c == null) return;
            int rightId = c.getResources().getIdentifier("right_icon", "id", "com.android.systemui");
            View right = rightId != 0 ? nativeView.findViewById(rightId) : null;
            if (right == null) right = nativeView.findViewById(0x01020522); // android.R.id.right_icon
            if (right != null) right.setVisibility(View.GONE);
            if (avatarDisplayMode != ConfigStore.AVATAR_MODE_ICON) return;

            int appId = c.getResources().getIdentifier("app_icon", "id", "com.android.systemui");
            View app = appId != 0 ? nativeView.findViewById(appId) : null;
            if (app == null) app = nativeView.findViewById(android.R.id.icon);
            if (!(app instanceof ImageView)) return;
            ImageView appIcon = (ImageView) app;

            int size = dp(40);
            ViewGroup.LayoutParams lp = appIcon.getLayoutParams();
            if (lp != null && lp.width > 0) size = lp.width;
            Drawable avatarBadge = createNativeAvatarBadgeDrawable(item, size);
            if (avatarBadge == null) return;
            appIcon.setImageDrawable(avatarBadge);
            appIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            appIcon.setPadding(0, 0, 0, 0);
            appIcon.setBackground(null);
            appIcon.setVisibility(View.VISIBLE);
            if (item.appLabel != null) appIcon.setContentDescription(item.appLabel);
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "apply native IM avatar mode failed pkg="
                    + (item == null ? null : item.pkg), t);
        }
    }

    /** 把「APP图标位置」的圆形头像 + 右下角应用角标渲染成原生模板 app_icon 可用的位图 Drawable。 */
    private Drawable createNativeAvatarBadgeDrawable(DataStore.Item item, int sizePx) {
        if (item == null || item.largeIcon == null || sizePx <= 0) return null;
        try {
            // createLeadingIcon 里已有旧自绘路径的同一套头像/角标尺寸与描边，直接复用，
            // 保证切回原生模板后「APP图标位置」的视觉与此前一致。
            View icon = createLeadingIcon(item);
            int spec = View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY);
            icon.measure(spec, spec);
            icon.layout(0, 0, sizePx, sizePx);
            Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            icon.draw(new android.graphics.Canvas(bmp));
            return new BitmapDrawable(getResources(), bmp);
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "render native IM avatar drawable failed", t);
            return null;
        }
    }

    /** 右侧头像：largeIcon 居中裁成圆角方形（不再裁圆，也不叠应用角标），参考系统新样式。 */
    private View makeRightAvatar(final DataStore.Item item) {
        AvatarView avatar = new AvatarView(getContext());
        avatar.setRoundedSquare(true);
        avatar.setBitmap(item.largeIcon);
        return avatar;
    }

    /** 非交互卡片（如带头像的消息通知）的右侧列：时间在上，圆角方形头像在下。 */
    private void attachRightAvatar(final LinearLayout top, final DataStore.Item item) {
        final Context ctx = getContext();
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.END);

        TextView time = new TextView(ctx);
        time.setText(formatTime(item.time));
        time.setTextColor(0xB3FFFFFF);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        time.setGravity(Gravity.END);
        time.setSingleLine(true);
        col.addView(time, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View avatar = makeRightAvatar(item);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(46), dp(46));
        alp.topMargin = dp(4);
        alp.gravity = Gravity.END;
        col.addView(avatar, alp);

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(8);
        clp.gravity = Gravity.TOP;
        top.addView(col, clp);
    }

    /** 在卡片右侧（时间下方）挂上圆角回复/展开图标；展开后整个右列隐藏，时间回到标题行。 */
    private void attachActionUi(final LinearLayout top, final DataStore.Item item,
                                final String tag, final ActionUi ui, boolean addRightAvatar) {
        final Context ctx = getContext();
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.END);

        TextView time = new TextView(ctx);
        time.setText(formatTime(item.time));
        time.setTextColor(0xB3FFFFFF);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        time.setGravity(Gravity.END);
        time.setSingleLine(true);
        col.addView(time, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 回复按钮按 MIUI 原生 action 样式做成文字“回复”胶囊；其它展开按钮仍是图标方块。
        View trigger;
        if ("r".equals(tag)) {
            trigger = makeNativeReplyActionButton(item);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(3);
            tlp.gravity = Gravity.END;
            col.addView(trigger, tlp);
        } else {
            // 按钮宽度严格跟随时间文本宽度（不为按钮额外撑宽右列）；高度取同宽做圆角方块。
            int triggerSize = Math.max(dp(14),
                    (int) Math.ceil(time.getPaint().measureText(time.getText().toString())));
            FrameLayout iconTrigger = makeActionTrigger(ctx, tag, triggerSize);
            trigger = iconTrigger;
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(triggerSize, triggerSize);
            tlp.topMargin = dp(3);
            tlp.gravity = Gravity.END;
            col.addView(iconTrigger, tlp);
        }

        if (addRightAvatar) {
            View avatar = makeRightAvatar(item);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(46), dp(46));
            alp.topMargin = dp(4);
            alp.gravity = Gravity.END;
            col.addView(avatar, alp);
        }

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(8);
        clp.gravity = addRightAvatar ? Gravity.TOP : Gravity.CENTER_VERTICAL;
        top.addView(col, clp);
        ui.rightCol = col;
        ui.trigger = trigger;
    }

    /**
     * 普通（未展开）回复卡片的右侧按钮：按 MIUI 原生 Notification.Action 文本按钮样式：
     * notification_action_bg（20dp 圆角、14dp 横向 padding；模块深色玻璃使用原生夜间资源）、
     * 13.09sp 中等字重、notification_action_text_color、上下 7dp padding、minHeight 29.09dp。
     * 文字来自回复 action 的 title（常规为“回复”）。
     */
    private View makeNativeReplyActionButton(final DataStore.Item item) {
        final Context ctx = getContext();
        final TextView btn = new TextView(ctx);
        DataStore.Item.ActionInfo replyAct = findReplyAction(item);
        CharSequence label = replyAct != null && !TextUtils.isEmpty(replyAct.title)
                ? replyAct.title : "回复";
        btn.setText(label);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.09f);
        btn.setTextColor(0xE6FFFFFF);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        GradientDrawable fallback = new GradientDrawable();
        fallback.setShape(GradientDrawable.RECTANGLE);
        fallback.setColor(0x1AFFFFFF);
        fallback.setCornerRadius(dpF(20f));
        btn.setBackground(fallback);
        btn.setPadding(dp(14), dp(7), dp(14), dp(7));
        btn.setMinHeight(Math.round(dpF(29.09f)));
        btn.setClickable(true);
        btn.setFocusable(true);
        try {
            Context sc = ctx.createPackageContext("com.android.systemui",
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            Configuration config = new Configuration(sc.getResources().getConfiguration());
            config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                    | Configuration.UI_MODE_NIGHT_YES;
            Context night = sc.createConfigurationContext(config);
            Resources sr = night.getResources();
            int bgId = sr.getIdentifier("notification_action_bg", "drawable", "com.android.systemui");
            if (bgId != 0) {
                Drawable bg = sr.getDrawable(bgId, night.getTheme());
                if (bg != null) {
                    btn.setBackground(bg);
                    Rect pad = new Rect();
                    bg.getPadding(pad);
                    int yPad = sr.getDimensionPixelSize(sr.getIdentifier(
                            "notification_action_padding", "dimen", "com.android.systemui"));
                    btn.setPadding(pad.left, yPad, pad.right, yPad);
                }
            }
            int colorId = sr.getIdentifier("notification_action_text_color", "color", "com.android.systemui");
            if (colorId != 0) btn.setTextColor(sr.getColor(colorId, night.getTheme()));
            int textSizeId = sr.getIdentifier("notification_action_text_size", "dimen", "com.android.systemui");
            if (textSizeId != 0) btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, sr.getDimensionPixelSize(textSizeId));
            int minHId = sr.getIdentifier("notification_action_list_height", "dimen", "com.android.systemui");
            if (minHId != 0) btn.setMinHeight(sr.getDimensionPixelSize(minHId));
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "native reply action button resource load failed", t);
        }
        return btn;
    }

    /** 圆角展开/回复按钮：宽度=时间文本宽度（约 28-32dp），不再额外撑宽；圆角约为边长的 36%。 */
    private FrameLayout makeActionTrigger(final Context ctx, final String tag, final int sizePx) {
        FrameLayout button = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(sizePx * 0.36f);
        bg.setColor(0x29FFFFFF);
        bg.setStroke(Math.max(1, dp(1)), 0x59FFFFFF);
        button.setBackground(bg);
        button.setClickable(true);
        button.setFocusable(true);
        View glyph = "r".equals(tag) ? new ReplyIconView(ctx) : new ExpandArrowView(ctx);
        int glyphSize = Math.max(dp(12), Math.round(sizePx * 0.62f));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(glyphSize, glyphSize);
        ilp.gravity = Gravity.CENTER;
        button.addView(glyph, ilp);
        return button;
    }

    /**
     * 回复/按钮卡片：列表里始终是折叠态（普通卡片 + 右下角圆角图标）。
     * 点击右下角图标不再就地展开，而是和长按一样进入同一个“通知管理态”；
     * 进入管理态后由 RowAction.apply(true) 把这张被强调的卡片展开为输入框或按钮行。
     */
    private void addActionDisclosure(final DataStore.Item item, final LinearLayout card,
                                     final LinearLayout wrap, final String tag,
                                     final ActionUi ui, boolean startExpanded) {
        final RowAction action = new RowAction(card, wrap, ui, tag);
        rowActions.put(card, action);
        card.addView(wrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ui.trigger.setOnClickListener(v -> {
            if (isManaging() || isManageExitingNow()) return;
            // 点击右下角回复/展开按钮：进入管理态并展开，回复类型自动弹出软键盘。
            enterManageMode(card, item, false, true, true);
        });
        action.apply(false);
    }

    /** 展开回复输入框后请求焦点并主动调起软键盘；必须等输入框完成 attach/layout 再 showSoftInput。 */
    private void showReplyKeyboard(final View wrap) {
        if (modalSession.modalHostExiting || isManageExitingNow()) return;
        View found = wrap.findViewWithTag("reply_input");
        if (!(found instanceof EditText)) return;
        final EditText input = (EditText) found;
        // 旧 ManageLayer 的控制中心宿主窗口是 FLAG_ALT_FOCUSABLE_IM，不摘掉这个 flag 时
        // InputMethodManager 仍把 IME 目标留在桌面 Launcher 上。独立模态窗口没有这个 flag，
        // 不能再误改底下 NotificationShade 的 flags。
        if (modalSession.modalHost == null) setHostImeAllowed(true);
        input.postDelayed(() -> {
            if (modalSession.modalHostExiting || isManageExitingNow()) return;
            input.setFocusable(true);
            input.setFocusableInTouchMode(true);
            input.requestFocus();
            input.postDelayed(() -> {
                if (modalSession.modalHostExiting || isManageExitingNow()) return;
                if (input.getWindowToken() == null) return;
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) getContext()
                                .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, 0);
                ensureReplyAboveIme(wrap);
                wrap.postDelayed(() -> ensureReplyAboveIme(wrap), 300);
                wrap.postDelayed(() -> ensureReplyAboveIme(wrap), 600);
                wrap.postDelayed(() -> ensureReplyAboveIme(wrap), 1000);
            }, 90);
        }, 70);
    }

    /** 回复输入框可能位于管理图层（被强调的卡片）或普通滚动列表；两种情况分别保证它在键盘上方。 */
    private void ensureReplyAboveIme(final View wrap) {
        if (modalSession.modalHost != null) return;
        scrollReplyIntoView(wrap);
    }


    /** 逐帧跟随软键盘顶边：只在回复管理态生效；键盘收起时 wantedShift 回到 0，卡片先回长按初始位置。 */
    private final Runnable managedImeTracker = new Runnable() {
        @Override
        public void run() {
            if (!modalSession.managedImeTracking) return;
            updateManagedImePosition();
            postOnAnimation(this);
        }
    };

    private void startManagedImeTracking() {
        if (modalSession.managedImeTracking) return;
        modalSession.managedImeTracking = true;
        postOnAnimation(managedImeTracker);
    }

    private void stopManagedImeTracking() {
        modalSession.managedImeTracking = false;
        removeCallbacks(managedImeTracker);
    }

    /**
     * 可回复通知展开后的底部实时贴住软键盘顶边（可盖住下方小圆片）：
     *  - 基准位置 = 长按进入管理态后的位置（modalSession.managedBaseRowTop - lift，高度 modalSession.managedExpandedHeight）；
     *  - wantedShift = max(0, 基准底边 + 12dp - 当前可见窗口底边)；
     *  - 键盘动画每一帧/软键盘高度变化都会重算；键盘收起时 wantedShift 回到 0，
     *    卡片先回到长按位置，而不是直接跳回列表；
     *  - 卡片与圆片一起上移，圆片会被键盘遮住（这是允许的），不与键盘比高度。
     */
    private void updateManagedImePosition() {
        if (modalSession.modalHost != null) updateModalHostImePosition();
    }


    /** 新模态的回复输入态：键盘出现时整层随软键盘高度上移，收起时回到原位置。 */
    private void updateModalHostImePosition() {
        final FrameLayout host = modalSession.modalHost;
        final FrameLayout frame = modalSession.modalHostFrameLayer;
        final ModalWindowViewPort port = modalPort();
        if (host == null || frame == null || port == null || modalSession.modalHostExiting) return;
        if (!hasFreeFormReply(modalSession.managedItem)) return;
        ModalNotificationRow row = port.getModalRow();
        if (row == null) return;
        Rect visible = new Rect();
        host.getWindowVisibleDisplayFrame(visible);
        float baseBottom = frame.getTop() + row.getTop() + row.getTranslationY()
                + row.getActualHeight();
        int wanted = (int) Math.ceil(baseBottom + dp(12) - visible.bottom);
        if (wanted < 0) wanted = 0;
        int topLimit = (int) Math.ceil(frame.getTop() + row.getTop()
                + row.getTranslationY() - dp(12));
        if (topLimit < 0) topLimit = 0;
        if (wanted > topLimit) wanted = topLimit;
        float target = -wanted;
        if (Math.abs(frame.getTranslationY() - target) > 0.5f) {
            frame.setTranslationY(target);
        }
    }

    /** 普通滚动列表中的回复卡片（备用路径）：滚到键盘上方的可见区域。 */
    private void scrollReplyIntoView(final View wrap) {
        if (wrap == null || wrap.getParent() == null) return;
        wrap.post(() -> {
            if (wrap.getParent() == null) return;
            Rect rect = new Rect(0, 0, Math.max(1, wrap.getWidth()), Math.max(1, wrap.getHeight()));
            scrollView.requestChildRectangleOnScreen(wrap, rect, false);
            // NotificationShade 是系统窗口，adjustResize 后自绘层的 scrollView 可能仍按全屏高度测量；
            // 再按“实际可见窗口底边（已扣除输入法高度）”主动补滚一段，确保输入框不被键盘盖住。
            Rect visible = new Rect();
            wrap.getWindowVisibleDisplayFrame(visible);
            int[] loc = new int[2];
            wrap.getLocationInWindow(loc);
            int wrapBottom = loc[1] + wrap.getHeight();
            int delta = wrapBottom + dp(18) - visible.bottom;
            if (delta > 0) {
                scrollView.smoothScrollBy(0, delta);
            }
        });
    }

    /**
     * 控制中心全屏宿主窗口带有 FLAG_ALT_FOCUSABLE_IM（见 dumpsys window 的 NotificationShade）。
     * 要让软键盘在自绘回复输入框里弹出，必须临时清掉此 flag 并更新窗口布局；收起面板/发送回复后恢复，
     * 避免整个控制中心长期作为输入法目标。对照原生 RemoteInputView 在输入时让宿主窗口可接受 IME 的做法。
     */
    private void setHostImeAllowed(boolean allowed) {
        try {
            View root = getRootView();
            if (root == null) return;
            ViewGroup.LayoutParams raw = root.getLayoutParams();
            if (!(raw instanceof WindowManager.LayoutParams)) return;
            WindowManager.LayoutParams wlp = (WindowManager.LayoutParams) raw;
            boolean changed = false;
            if (allowed) {
                if ((wlp.flags & WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM) != 0) {
                    wlp.flags &= ~WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
                    changed = true;
                }
            } else {
                if ((wlp.flags & WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM) == 0) {
                    wlp.flags |= WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
                    changed = true;
                }
            }
            if (!changed) return;
            WindowManager wm = (WindowManager) root.getContext().getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            wm.updateViewLayout(root, wlp);
            Log.i(MergeShadeModule.TAG, "host window altFocusableIm=" + (!allowed)
                    + " flags=0x" + Integer.toHexString(wlp.flags));
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "setHostImeAllowed failed", t);
        }
    }

    /** 会话内记住每个通知各富样式块（按钮/回复/媒体）的展开/收起状态：key#tag -> shown。 */
    private final Map<String, Boolean> uiExpandedState = new HashMap<>();

    private String sigKey(DataStore.Item item, String tag) {
        return (item.key == null ? "" : item.key) + "#" + tag;
    }

    /** 把“收起胶囊 + 展开内容”挂到卡片上：收起时只露胶囊，点胶囊展开 wrap；展开后再点一次对应的胶囊/箭头收起。 */
    private void addDisclosureToggle(final DataStore.Item item, final LinearLayout card,
                                     final LinearLayout wrap, final FrameLayout pill, final String tag) {
        addDisclosureToggle(item, card, wrap, pill, tag, false);
    }

    private void addDisclosureToggle(final DataStore.Item item, final LinearLayout card,
                                     final LinearLayout wrap, final FrameLayout pill, final String tag,
                                     boolean startExpanded) {
        final RvRef ref = new RvRef(item, tag, null);
        ref.view = wrap;
        // 列表重建后保持用户上次的展开/收起状态（按 key#tag 记忆；新通知默认按 startExpanded）
        Boolean remembered = uiExpandedState.get(sigKey(item, tag));
        ref.shown = remembered != null ? remembered : startExpanded;
        List<RvRef> list = richRefs.get(item);
        if (list == null) {
            list = new ArrayList<>();
            richRefs.put(item, list);
        }
        list.add(ref);
        wrap.setVisibility(startExpanded ? View.VISIBLE : View.GONE);

        // 卡片底部：wrap（展开内容） + 收起胶囊行（右对齐）
        card.addView(wrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout pillRow = new LinearLayout(getContext());
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        pillRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(40), dp(26));
        plp.rightMargin = dp(10);
        plp.bottomMargin = dp(6);
        pillRow.addView(pill, plp);
        card.addView(pillRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 展开后在 wrap 底部放一个同样的“收起”小箭头行，点它收起
        final LinearLayout collRow = new LinearLayout(getContext());
        collRow.setOrientation(LinearLayout.HORIZONTAL);
        collRow.setGravity(Gravity.END);
        final FrameLayout coll = makePill(item, tag);
        ((ChevronView) coll.findViewWithTag("chevron")).setRotation(180f);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(40), dp(26));
        clp.rightMargin = dp(10);
        collRow.addView(coll, clp);
        collRow.setVisibility(View.GONE);
        wrap.addView(collRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable apply = () -> {
            boolean show = ref.shown;
            wrap.setVisibility(show ? View.VISIBLE : View.GONE);
            pillRow.setVisibility(show ? View.GONE : View.VISIBLE);
            collRow.setVisibility(show ? View.VISIBLE : View.GONE);
            ChevronView cv = (ChevronView) pill.findViewWithTag("chevron");
            if (cv != null) cv.setRotation(show ? 180f : 0f);
        };

        View.OnClickListener toggle = v -> {
            boolean show = !ref.shown;
            if (show) {
                wrap.setVisibility(View.VISIBLE);
                wrap.setAlpha(0f);
                wrap.animate().alpha(1f).setDuration(150).start();
            }
            ref.setShown(show);
            uiExpandedState.put(sigKey(item, tag), show);
            apply.run();
        };
        pill.setOnClickListener(toggle);
        coll.setOnClickListener(toggle);
        apply.run();
        if (startExpanded) {
            // 默认展开的块（回复 / 无按钮媒体控件）在布局后再补一次可见性
            card.post(this::recomputeExpandedSigAll);
        }
    }

    private void recomputeExpandedSigAll() {
        for (DataStore.Item it : richRefs.keySet()) recomputeExpandedSig(it);
    }

    /**
     * 按原生 MIUI 远程输入布局构造回复行：直接 inflate SystemUI 的 miui_remote_input，
     * 仅把两个依赖 SystemUI 控制器的类替换为同基类的普通 View（LinearLayout / EditText），
     * 所有尺寸、背景、描边、光标、发送按钮箭头和状态 selector 都来自原生资源。
     * 结构：RemoteInputView(hover horizontal)
     *       ├ remote_input_content(weight=1, marginStart=16dp, 原生圆角输入框背景)
     *       │   └ remote_input_text
     *       └ FrameLayout(gravity=center_vertical, marginStart/End=16dp)
     *           ├ remote_input_send (圆形使能态/禁用态背景 + 原生箭头矢量)
     *           └ remote_input_progress
     */
    private View buildReplyRow(final DataStore.Item item) {
        View nativeRow = null;
        EditText nativeInput = null;
        ImageButton nativeSend = null;
        try {
            Context sysuiCtx = getContext().createPackageContext("com.android.systemui",
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            Resources sysRes = sysuiCtx.getResources();
            int layoutId = sysRes.getIdentifier("miui_remote_input", "layout", "com.android.systemui");
            if (layoutId != 0) {
                LayoutInflater inflater = LayoutInflater.from(sysuiCtx).cloneInContext(sysuiCtx);
                inflater.setFactory2(new LayoutInflater.Factory2() {
                    @Override
                    public View onCreateView(View parent, String name, Context context, AttributeSet attrs) {
                        return newRemoteInputLayoutView(name, context, attrs);
                    }

                    @Override
                    public View onCreateView(String name, Context context, AttributeSet attrs) {
                        return newRemoteInputLayoutView(name, context, attrs);
                    }
                });
                View inflated = inflater.inflate(layoutId, null, false);
                int textId = sysRes.getIdentifier("remote_input_text", "id", "com.android.systemui");
                int sendId = sysRes.getIdentifier("remote_input_send", "id", "com.android.systemui");
                View tv = inflated.findViewById(textId);
                View sv = inflated.findViewById(sendId);
                if (tv instanceof EditText && sv instanceof ImageButton) {
                    nativeRow = inflated;
                    nativeInput = (EditText) tv;
                    nativeSend = (ImageButton) sv;
                    // 原生 RemoteInputView 是 MATCH_PARENT 加进 actions_container 的，容器高度
                    // 仍由它原来的 action 列表决定：NotificationActionListLayout 的 minHeight =
                    // 文本高度*1.9 + 2*notification_action_padding，再加 actions 的 15dp 底边距。
                    // MIUI RemoteInputView 根布局 gravity=center_vertical，所以把这一段高度设成
                    // 根布局 minimumHeight（不手调固定 dp）就能复现原生的上下居中留白。
                    int textSizeId = sysRes.getIdentifier("notification_action_text_size",
                            "dimen", "com.android.systemui");
                    int actionPadId = sysRes.getIdentifier("notification_action_padding",
                            "dimen", "com.android.systemui");
                    if (textSizeId != 0 && actionPadId != 0) {
                        int actionTextPx = sysRes.getDimensionPixelSize(textSizeId);
                        int actionPadPx = sysRes.getDimensionPixelSize(actionPadId);
                        int actionMin = Math.round(actionTextPx * 1.9f) + actionPadPx * 2;
                        int bottomMargin = Math.round(15f * sysRes.getDisplayMetrics().density);
                        inflated.setMinimumHeight(actionMin + bottomMargin);
                        // 原生 actions_container 的 actions 行还带着 15dp 底边距；再加上它才等于
                        // 截图里输入框到卡片底边的距离（只加在底部，避免把输入框整体往下推）。
                        inflated.setPadding(inflated.getPaddingLeft(), inflated.getPaddingTop(),
                                inflated.getPaddingRight(), inflated.getPaddingBottom() + bottomMargin);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "native remote input layout inflate failed, using fallback", t);
        }
        if (nativeRow == null || nativeInput == null || nativeSend == null) {
            return buildReplyRowFallback(item);
        }

        final EditText input = nativeInput;
        final ImageButton send = nativeSend;
        input.setTag("reply_input");
        input.setHint(replyHint(item));
        input.setEnabled(true);
        input.setFocusable(true);
        input.setFocusableInTouchMode(true);
        input.setShowSoftInputOnFocus(true);
        input.setCursorVisible(false);
        input.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) return;
            input.setCursorVisible(true);
            // 独立模态窗口本身没有 FLAG_ALT_FOCUSABLE_IM，只有旧 ManageLayer 需要改
            // NotificationShade 的 flags。不能给新模态窗口误改底下控制中心窗口。
            if (modalSession.modalHost == null) setHostImeAllowed(true);
            input.postDelayed(() -> {
                if (!input.isFocused() || input.getWindowToken() == null) return;
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) getContext()
                                .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, 0);
            }, 100);
        });

        final DataStore.Item.ActionInfo replyAct = findReplyAction(item);
        final RemoteInput replyInput = freeFormInput(replyAct);
        final Runnable sendReply = () -> {
            String txt = input.getText() == null ? "" : input.getText().toString();
            if (txt.trim().isEmpty() || replyAct == null || replyInput == null) return;
            input.setText("");
            input.clearFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getContext()
                            .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
            if (modalSession.modalHost == null) setHostImeAllowed(false);
            if (modalSession.modalHost != null || isManaging()) {
                // 先收起模态，等退出动画完全结束再发送文本。
                modalSession.afterModalExitAction = () -> DataStore.fireAction(item, replyAct, replyInput, txt);
                exitManageModeAnimated(true);
            } else {
                DataStore.fireAction(item, replyAct, replyInput, txt);
            }
        };
        send.setEnabled(false);
        send.setOnClickListener(v -> sendReply.run());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendReply.run();
                return true;
            }
            return false;
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                boolean can = s != null && s.toString().trim().length() > 0;
                send.setEnabled(can);
            }
        });
        return nativeRow;
    }

    /** 替换 miui_remote_input 中两个依赖 SystemUI Controller 的 View 类，其余 inflater 走系统默认。 */
    private static View newRemoteInputLayoutView(String name, Context context, AttributeSet attrs) {
        if ("com.android.systemui.statusbar.policy.RemoteInputView".equals(name)) {
            return new LinearLayout(context, attrs);
        }
        if (name != null && name.endsWith("RemoteInputView$RemoteEditText")) {
            return new EditText(context, attrs);
        }
        return null;
    }

    /** inflate 原生布局失败时的旧实现回退（仍保证可回复）。 */
    private LinearLayout buildReplyRowFallback(final DataStore.Item item) {
        final LinearLayout replyRow = new LinearLayout(getContext());
        replyRow.setOrientation(LinearLayout.HORIZONTAL);
        replyRow.setGravity(Gravity.CENTER_VERTICAL);
        replyRow.setPadding(dp(63), 0, dp(15), dp(10));
        final EditText input = new EditText(getContext());
        input.setHint(replyHint(item));
        input.setHintTextColor(0x80FFFFFF);
        input.setTextColor(0xFFFFFFFF);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setShowSoftInputOnFocus(true);
        input.setTag("reply_input");
        // 长按展开时不自动聚焦；用户手动点输入框后，同样先让宿主窗口可接受 IME 再弹软键盘。
        input.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) return;
            if (modalSession.modalHost == null) setHostImeAllowed(true);
            input.postDelayed(() -> {
                if (!input.isFocused() || input.getWindowToken() == null) return;
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) getContext()
                                .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input, 0);
            }, 100);
        });
        GradientDrawable ibg = new GradientDrawable();
        ibg.setColor(0x22FFFFFF);
        ibg.setCornerRadius(dpF(18));
        ibg.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        input.setBackground(ibg);
        input.setPadding(dp(14), dp(8), dp(14), dp(8));
        replyRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final DataStore.Item.ActionInfo replyAct = findReplyAction(item);
        final RemoteInput replyInput = freeFormInput(replyAct);
        final TextView send = new TextView(getContext());
        send.setText("发送");
        send.setTextColor(0xFFFFFFFF);
        send.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.09f);
        send.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        send.setGravity(Gravity.CENTER);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(0x1FFFFFFF);
        sbg.setCornerRadius(dpF(15));
        sbg.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        send.setBackground(sbg);
        send.setPadding(dp(14), dp(6), dp(14), dp(6));
        send.setClickable(true);
        send.setEnabled(false);
        send.setAlpha(0.45f);
        final Runnable sendReply = () -> {
            String txt = input.getText() == null ? "" : input.getText().toString();
            if (txt.trim().isEmpty() || replyAct == null || replyInput == null) return;
            input.setText("");
            input.clearFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getContext()
                            .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
            if (modalSession.modalHost == null) setHostImeAllowed(false);
            if (modalSession.modalHost != null || isManaging()) {
                // 先收起模态，等退出动画完全结束再发送 RemoteInput 结果。
                modalSession.afterModalExitAction = () -> DataStore.fireAction(item, replyAct, replyInput, txt);
                exitManageModeAnimated(true);
            } else {
                DataStore.fireAction(item, replyAct, replyInput, txt);
            }
        };
        send.setOnClickListener(v -> sendReply.run());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendReply.run();
                return true;
            }
            return false;
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                boolean can = s != null && s.toString().trim().length() > 0;
                send.setEnabled(can);
                send.setAlpha(can ? 1f : 0.45f);
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = dp(8);
        replyRow.addView(send, slp);
        return replyRow;
    }

    private DataStore.Item.ActionInfo findReplyAction(DataStore.Item item) {
        if (item == null || item.actions == null) return null;
        for (DataStore.Item.ActionInfo a : item.actions) {
            if (freeFormInput(a) != null) return a;
        }
        return null;
    }

    private RemoteInput replyInput(DataStore.Item item) {
        return freeFormInput(findReplyAction(item));
    }

    private CharSequence replyHint(DataStore.Item item) {
        RemoteInput in = replyInput(item);
        if (in != null && in.getLabel() != null) return in.getLabel();
        return "回复…";
    }

    /** 单个按钮视图。媒体通知用图标按钮（有 icon 用 icon，没有则用文字），普通按钮用文字。 */
    private TextView makeActionButton(final DataStore.Item item, final DataStore.Item.ActionInfo ai, boolean iconStyle) {
        final Context ctx = getContext();
        final TextView btn = new TextView(ctx);
        btn.setGravity(Gravity.CENTER);
        btn.setTextColor(0xE6FFFFFF);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.09f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x1FFFFFFF);
        bg.setCornerRadius(dpF(15));
        bg.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        btn.setBackground(bg);
        int padH = iconStyle ? 0 : dp(7);
        btn.setPadding(padH, dp(6), padH, dp(6));
        btn.setMinHeight(dp(29));
        btn.setClickable(true);
        btn.setFocusable(true);

        Drawable d = null;
        if (iconStyle && ai.icon != null) {
            try {
                d = ai.icon.loadDrawable(ctx);
            } catch (Throwable ignored) {
            }
        }
        if (d != null) {
            btn.setText("");
            btn.setCompoundDrawablePadding(0);
            btn.setGravity(Gravity.CENTER);
            d.setBounds(0, 0, dp(22), dp(22));
            btn.setCompoundDrawables(null, d, null, null);
            btn.setPadding(0, dp(6), 0, dp(6));
        } else {
            btn.setText(ai.title == null ? "" : ai.title);
        }
        btn.setOnClickListener(v -> onActionClick(item, ai));
        return btn;
    }

    private void onActionClick(final DataStore.Item item, final DataStore.Item.ActionInfo ai) {
        if (item == null || ai == null) return;
        if (isMediaNotification(item) && alternateMediaActionIconId(item, ai) != null) {
            pinMediaDuringAction(item.key);
        }
        try {
            DataStore.fireAction(item, ai, null, null);
        } catch (Throwable t) {
            listener.onClick(item);
        }
        // 普通按钮点击后不收起控制中心，但退出管理态回到通知列表，让应用更新/清除通知后的
        // 结果能立即重建显示（否则管理态期间刷新被暂停，会一直停留在旧卡片）。
        if (isManaging()) exitManageMode(true);
    }

    // ================================================================ 媒体控件通知

    private static final int MEDIA_ROLE_CUSTOM = 0;
    private static final int MEDIA_ROLE_PREVIOUS = 1;
    private static final int MEDIA_ROLE_PLAY_PAUSE = 2;
    private static final int MEDIA_ROLE_NEXT = 3;

    /**
     * 时间文本已移出 NSSL，挂在前景标题层里；不能让它的 clickable TextView 吞掉滑动。
     * 点击保持“打开时钟”，并补上控制中心自动收起；一旦移动超过 touch slop，就把从 DOWN
     * 开始的整段手势交回 {@link NotificationOverlayView#dispatchTouchEvent}，走和顶部
     * 空白区相同的 NSSL 滚动、Panel handoff 与横向 ControlCenter 层级回放。
     */
    private final class HeaderTimeTouchForwarder implements View.OnTouchListener {
        private final List<MotionEvent> pending = new ArrayList<>();
        private final float touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private boolean forwarded;
        private float downRawX;
        private float downRawY;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            // Fallback path where OverlayController could not move the header to its foreground
            // layer: the forwarded copy would otherwise re-enter this same listener.
            if (headerTimeForwarding) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    clearPending();
                    forwarded = false;
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    buffer(ev);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (forwarded) {
                        dispatchToOverlay(ev);
                    } else {
                        buffer(ev);
                        if (Math.abs(ev.getRawX() - downRawX) > touchSlop
                                || Math.abs(ev.getRawY() - downRawY) > touchSlop) {
                            forwarded = true;
                            TouchTrace.ev("HEADER_TIME_FORWARD_START", "raw="
                                    + TouchTrace.fmt(ev.getRawX()) + ","
                                    + TouchTrace.fmt(ev.getRawY())
                                    + " pending=" + pending.size());
                            for (MotionEvent buffered : pending) dispatchToOverlay(buffered);
                            clearPending();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (forwarded) {
                        dispatchToOverlay(ev);
                        forwarded = false;
                        clearPending();
                    } else {
                        clearPending();
                        v.performClick();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (forwarded) dispatchToOverlay(ev);
                    forwarded = false;
                    clearPending();
                    return true;
                default:
                    if (forwarded) dispatchToOverlay(ev);
                    else buffer(ev);
                    return true;
            }
        }

        private void buffer(MotionEvent ev) {
            pending.add(MotionEvent.obtain(ev));
        }

        private void clearPending() {
            for (MotionEvent e : pending) e.recycle();
            pending.clear();
        }

        private void dispatchToOverlay(MotionEvent ev) {
            MotionEvent copy = MotionEvent.obtain(ev);
            try {
                int[] from = new int[2];
                int[] to = new int[2];
                titleView.getLocationOnScreen(from);
                NotificationOverlayView.this.getLocationOnScreen(to);
                // MotionEvent x/y inside titleView's OnTouchListener is relative to the
                // title view. Convert it to the overlay's local space (not the reverse:
                // using target-minus-source here put the forwarded DOWN far outside NSSL).
                copy.offsetLocation(from[0] - to[0], from[1] - to[1]);
                headerTimeForwarding = true;
                NotificationOverlayView.this.dispatchTouchEvent(copy);
            } finally {
                headerTimeForwarding = false;
                copy.recycle();
            }
        }
    }

    /** 媒体按钮通用按压反馈：按下缩短到 0.86，松手/取消回弹到 1。 */
    private final class MediaPressFeedback implements View.OnTouchListener {
        private boolean down;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            if (!v.isEnabled()) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down = true;
                    v.animate().cancel();
                    v.animate().scaleX(0.86f).scaleY(0.86f).setDuration(90)
                            .setInterpolator(new DecelerateInterpolator()).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (down) {
                        down = false;
                        v.animate().cancel();
                        v.animate().scaleX(1f).scaleY(1f).setDuration(190)
                                .setInterpolator(new DecelerateInterpolator(1.5f)).start();
                    }
                    break;
                default:
                    break;
            }
            // 不消费事件，保留 View 自身的 OnClick（以及普通的按下可点击区域）。
            return false;
        }
    }

    private static final class MediaDisplayState {
        String track;
        long pos;
        long at;
        float speed;
        long lastDesired;
    }

    private final class MediaUi implements SeekBar.OnSeekBarChangeListener {
        final String key;
        DataStore.Item item;
        final SeekBar seek;
        final TextView elapsed;
        final TextView total;
        boolean userSeeking;

        MediaUi(String key, DataStore.Item item, SeekBar seek, TextView elapsed, TextView total) {
            this.key = key;
            this.item = item;
            this.seek = seek;
            this.elapsed = elapsed;
            this.total = total;
            if (seek != null) seek.setOnSeekBarChangeListener(this);
        }

        DataStore.Item current() {
            DataStore.Item fresh = mediaItemByKey(key);
            if (fresh != null) item = fresh;
            return item;
        }

        /**
         * UI 的平滑媒体时钟：正常按播放倍率前进；媒体 APP 的快照位置可能有数百毫秒延迟，
         * 负偏差不往回拉、正偏差用约 0.32s 时间常数平滑追上去，绝不把圆点瞬移。
         * 状态保存在 view 级 map 中，卡片因播放态变化重建时也不会重置位置。
         */
        long displayPosition(DataStore.Item it, long now) {
            String track = (it.mediaTitle == null ? "" : it.mediaTitle) + '\u0000'
                    + (it.mediaText == null ? "" : it.mediaText) + '\u0000' + it.mediaDurationMs;
            long duration = Math.max(0L, it.mediaDurationMs);
            long desired = DataStore.currentMediaPosition(it);
            float itemSpeed = it.mediaPlaying ? (it.mediaSpeed > 0f ? it.mediaSpeed : 1f) : 0f;
            MediaDisplayState st = mediaDisplayStates.get(key);
            if (st == null || !track.equals(st.track)) {
                st = new MediaDisplayState();
                st.track = track;
                st.pos = desired;
                st.at = now;
                st.speed = itemSpeed;
                st.lastDesired = desired;
                mediaDisplayStates.put(key, st);
                return desired;
            }
            boolean wasAdvancing = st.speed > 0.001f;
            long dtMs = Math.max(0L, now - st.at);
            long predicted = st.pos + Math.round(dtMs * (double) st.speed);
            if (predicted < st.pos) predicted = st.pos;
            if (duration > 0L) predicted = Math.min(predicted, duration);
            if (itemSpeed > 0.001f) {
                long delta = desired - predicted;
                if (delta > 0L) {
                    if (delta > 3000L) {
                        predicted = desired;
                    } else {
                        double dt = Math.max(0.001, dtMs / 1000.0);
                        double alpha = 1.0 - Math.exp(-dt / 0.32);
                        predicted += Math.round(delta * alpha);
                    }
                } else if (delta < -3000L) {
                    // 单曲循环回到开头或来自 APP 的大幅回退 seek：明显不是快照延迟，立即校正。
                    predicted = desired;
                }
                // 负偏差（快照比平滑时钟旧）忽略：播放位置不应倒退，否则圆点会周期性向左跳。
                st.speed = itemSpeed;
            } else {
                if (wasAdvancing) {
                    // 播放→暂停：停在预测到的最新位置；APP 的暂停快照常比这个位置旧。
                } else if (desired != st.lastDesired) {
                    // 一直暂停时新快照才视为外部 seek（用户拖动由 onStopTrackingTouch 单独重置）。
                    predicted = desired;
                }
                st.speed = 0f;
            }
            if (duration > 0L) predicted = Math.min(predicted, duration);
            st.pos = Math.max(0L, predicted);
            st.at = now;
            st.lastDesired = desired;
            return st.pos;
        }

        void refresh() {
            DataStore.Item it = current();
            if (it == null) return;
            long duration = it.mediaDurationMs;
            long now = SystemClock.elapsedRealtime();
            if (userSeeking) return;
            long pos = displayPosition(it, now);
            if (seek != null) {
                int p = (int) Math.max(0L, Math.min((long) seek.getMax(), pos));
                if (seek.getProgress() != p) seek.setProgress(p);
            }
            if (elapsed != null && !userSeeking) elapsed.setText(formatMediaTime(pos));
            if (total != null) total.setText(formatMediaTime(duration));
        }

        @Override
        public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
            if (fromUser && elapsed != null) elapsed.setText(formatMediaTime(progress));
        }

        @Override
        public void onStartTrackingTouch(SeekBar seekBar) {
            userSeeking = true;
            Log.i(MergeShadeModule.TAG, "media seek start key=" + key + " from=" + seekBar.getProgress());
        }

        @Override
        public void onStopTrackingTouch(SeekBar seekBar) {
            userSeeking = false;
            DataStore.Item it = current();
            if (it == null) return;
            long pos = Math.max(0L, seekBar.getProgress());
            it.mediaPositionMs = pos;
            it.mediaUpdateRealtime = SystemClock.elapsedRealtime();
            boolean ok = DataStore.mediaSeekTo(it, pos);
            Log.i(MergeShadeModule.TAG, "media seek stop key=" + key + " pos=" + pos
                    + " duration=" + it.mediaDurationMs + " token=" + (it.mediaToken != null) + " ok=" + ok);
            TouchTrace.ev("MEDIA_SEEK", "key=" + key + " pos=" + pos + " duration=" + it.mediaDurationMs
                    + " ok=" + ok);
            // 用户主动拖动/点击 seek 是权威位置：立即重置平滑时钟，不参与上面的防倒退/缓追逻辑。
            mediaDisplayStates.remove(key);
            refresh();
            startMediaTicker();
        }
    }

    private static String formatMediaTime(long ms) {
        if (ms < 0L) return "--:--";
        long totalSec = ms / 1000L;
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private static String actionTitle(DataStore.Item.ActionInfo ai) {
        return ai == null || ai.title == null ? "" : ai.title.trim();
    }

    private static int mediaActionRole(DataStore.Item.ActionInfo ai) {
        String raw = actionTitle(ai).toLowerCase(Locale.ROOT);
        String t = raw.replaceAll("\\s+", "");
        if (t.equals("上一首") || t.equals("上一曲") || t.equals("上一首歌曲")
                || t.equals("previous") || t.equals("prev") || t.equals("pre") || t.equals("previoustrack")
                || t.equals("skipprevious") || t.equals("skiptoprevious")) {
            return MEDIA_ROLE_PREVIOUS;
        }
        if (t.equals("下一首") || t.equals("下一曲") || t.equals("下一首歌曲")
                || t.equals("next") || t.equals("skiptonext") || t.equals("nexttrack")) {
            return MEDIA_ROLE_NEXT;
        }
        if (t.equals("播放") || t.equals("暂停") || t.equals("播放音乐") || t.equals("暂停音乐")
                || t.equals("播放/暂停") || t.equals("暂停/播放") || t.equals("play") || t.equals("pause")
                || t.equals("play/pause") || t.equals("pause/play") || t.equals("playpause")
                || t.equals("toggle")) {
            return MEDIA_ROLE_PLAY_PAUSE;
        }
        return MEDIA_ROLE_CUSTOM;
    }

    private static DataStore.Item.ActionInfo findMediaAction(DataStore.Item item, int role) {
        if (item == null || item.actions == null) return null;
        for (DataStore.Item.ActionInfo ai : item.actions) {
            if (ai != null && mediaActionRole(ai) == role) return ai;
        }
        return null;
    }

    private static List<DataStore.Item.ActionInfo> mediaCustomActions(DataStore.Item item) {
        List<DataStore.Item.ActionInfo> out = new ArrayList<>();
        if (item == null || item.actions == null) return out;
        for (DataStore.Item.ActionInfo ai : item.actions) {
            if (ai == null) continue;
            if (mediaActionRole(ai) == MEDIA_ROLE_CUSTOM) out.add(ai);
        }
        return out;
    }

    private View makeMediaArtwork(final DataStore.Item item, int sizePx, boolean showAppBadge) {
        FrameLayout box = new FrameLayout(getContext());
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(sizePx * 0.22f);
        bg.setColor(0x2EFFFFFF);
        box.setBackground(bg);
        if (item.largeIcon != null) {
            AvatarView art = new AvatarView(getContext());
            art.setRoundedSquare(true);
            art.setBitmap(item.largeIcon);
            box.addView(art, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            ImageView icon = new ImageView(getContext());
            if (item.icon != null) icon.setImageDrawable(item.icon);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int p = Math.max(6, sizePx / 5);
            icon.setPadding(p, p, p, p);
            box.addView(icon, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (showAppBadge && item.icon != null) {
            // 参考 HyperOS 媒体卡片：应用图标叠在专辑封面右下角内部，而不是单独占一列。
            ImageView app = new ImageView(getContext());
            app.setImageDrawable(item.icon);
            app.setScaleType(ImageView.ScaleType.FIT_CENTER);
            // 参考图中的 APP 角标约为封面边长的 27%；比上一版缩小，且不再添加额外白底。
            int bs = Math.max(dp(14), Math.round(sizePx * 0.27f));
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(bs, bs);
            blp.gravity = Gravity.END | Gravity.BOTTOM;
            blp.rightMargin = Math.max(1, Math.round(sizePx * 0.025f));
            blp.bottomMargin = Math.max(1, Math.round(sizePx * 0.025f));
            box.addView(app, blp);
        }
        return box;
    }

    private void addMiuiMediaControlsRow(final LinearLayout card, final DataStore.Item item,
                                         final int onColor, final int playBg) {
        final Context ctx = getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(2), dp(8), dp(0));
        row.setBaselineAligned(false);

        List<DataStore.Item.ActionInfo> customs = mediaCustomActions(item);
        int customLeft = (customs.size() + 1) / 2;
        for (int i = 0; i < customLeft; i++) {
            row.addView(makeMiuiMediaCell(item, customs.get(i), MEDIA_ROLE_CUSTOM,
                    onColor, playBg), mediaCellLp());
        }
        row.addView(makeMiuiMediaCell(item, findMediaAction(item, MEDIA_ROLE_PREVIOUS),
                MEDIA_ROLE_PREVIOUS, onColor, playBg), mediaCellLp());
        row.addView(makeMiuiMediaCell(item, findMediaAction(item, MEDIA_ROLE_PLAY_PAUSE),
                MEDIA_ROLE_PLAY_PAUSE, onColor, playBg), mediaCellLp());
        row.addView(makeMiuiMediaCell(item, findMediaAction(item, MEDIA_ROLE_NEXT),
                MEDIA_ROLE_NEXT, onColor, playBg), mediaCellLp());
        for (int i = customLeft; i < customs.size(); i++) {
            row.addView(makeMiuiMediaCell(item, customs.get(i), MEDIA_ROLE_CUSTOM,
                    onColor, playBg), mediaCellLp());
        }
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout.LayoutParams mediaCellLp() {
        return new LinearLayout.LayoutParams(0, dp(56), 1f);
    }

    private View makeMiuiMediaCell(final DataStore.Item item, final DataStore.Item.ActionInfo action,
                                    final int role, final int onColor, final int playBg) {
        FrameLayout cell = new FrameLayout(getContext());
        cell.setClickable(true);
        cell.setFocusable(true);
        String desc;
        boolean available = true;
        if (role == MEDIA_ROLE_CUSTOM) {
            desc = action == null ? "" : actionTitle(action);
            available = action != null;
        } else if (role == MEDIA_ROLE_PREVIOUS) {
            desc = "上一首";
            available = item.mediaToken != null || action != null;
        } else if (role == MEDIA_ROLE_NEXT) {
            desc = "下一首";
            available = item.mediaToken != null || action != null;
        } else {
            desc = item.mediaPlaying ? "暂停" : "播放";
            available = item.mediaToken != null || action != null;
        }
        cell.setContentDescription(desc);
        cell.setEnabled(available);
        cell.setAlpha(available ? 1f : 0.4f);

        if (role == MEDIA_ROLE_CUSTOM) {
            Drawable appIcon = loadMediaActionIcon(item, action, onColor);
            if (appIcon != null) {
                ImageView iv = new ImageView(getContext());
                iv.setImageDrawable(appIcon);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                // 自定义功能键基准 25dp：按用户画的 size-time 图，正常大小约为初始的
                // 63%（40dp × 0.63 ≈ 25dp）；松手后不能回到 40dp 的异常大小。
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(25), dp(25));
                lp.gravity = Gravity.CENTER;
                cell.addView(iv, lp);
            } else {
                TextView glyph = new TextView(getContext());
                String title = desc == null ? "" : desc.trim();
                glyph.setText(title.isEmpty() ? "…" : title.substring(0, 1));
                glyph.setTextColor(onColor);
                glyph.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f);
                glyph.setGravity(Gravity.CENTER);
                glyph.setSingleLine(true);
                cell.addView(glyph, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        } else {
            cell.addView(makeMiuiTransportGlyph(role, item.mediaPlaying));
        }
        if (role == MEDIA_ROLE_CUSTOM) {
            cell.setOnClickListener(v -> {
                if (action != null) onActionClick(item, action);
            });
        } else if (role == MEDIA_ROLE_PLAY_PAUSE) {
            cell.setOnClickListener(v -> {
                boolean before = item.mediaPlaying;
                long positionNow = DataStore.currentMediaPosition(item);
                boolean ok = onMediaTransportClick(item, action, role);
                if (ok) {
                    item.mediaPositionMs = Math.max(0L, positionNow);
                    item.mediaUpdateRealtime = SystemClock.elapsedRealtime();
                    item.mediaPlaying = !before;
                    if (item.mediaPlaying) {
                        if (item.mediaSpeed <= 0f) item.mediaSpeed = 1f;
                    } else {
                        item.mediaSpeed = 0f;
                    }
                    animateMiuiPlayPauseSwap(cell, !before);
                }
            });
        } else {
            cell.setOnClickListener(v -> onMediaTransportClick(item, action, role));
        }
        // 自定义键的基准已按用户 size-time 图缩小到正常大小；再叠加按压/切换缩放
        // 会显得异常小。自定义键保持 25dp 恒定，图标切换只做淡入淡出。
        cell.setOnTouchListener(new MediaPressFeedback());
        return cell;
    }

    /** 绘制一个 MIUI 标准播放键图标（带 42/48dp 的点击外框）；不可用时回退自绘。 */
    private View makeMiuiTransportGlyph(int role, boolean playing) {
        // 暂停：MIUI 的暂停 PNG 是直角竖条，动效资源第一帧又是三角形；改为按原生暂停动效的
        // 圆角胶囊路径自绘两根全圆角竖条。播放继续使用 MIUI 的圆角三角矢量图标。
        Drawable builtIn = (role == MEDIA_ROLE_PLAY_PAUSE && playing)
                ? null : loadMiuiTransportIcon(role, playing);
        if (builtIn != null) {
            ImageView iv = new ImageView(getContext());
            iv.setImageDrawable(builtIn);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            // MIUI 的这几个图标带 120 的画布内边距，ImageView 需要给到 42–48dp，实际图形才约 24–30dp。
            int edge = dp(role == MEDIA_ROLE_PLAY_PAUSE ? 42 : 48);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(edge, edge);
            lp.gravity = Gravity.CENTER;
            iv.setLayoutParams(lp);
            iv.setPivotX(edge / 2f);
            iv.setPivotY(edge / 2f);
            return iv;
        }
        MediaGlyphView glyph = new MediaGlyphView(getContext());
        glyph.setGlyph(role == MEDIA_ROLE_PREVIOUS ? MediaGlyphView.PREVIOUS
                : role == MEDIA_ROLE_NEXT ? MediaGlyphView.NEXT
                : (playing ? MediaGlyphView.PAUSE : MediaGlyphView.PLAY));
        glyph.setGlyphColor(0xFFFFFFFF);
        int gs = dp(role == MEDIA_ROLE_PLAY_PAUSE ? 36 : 28);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(gs, gs);
        lp.gravity = Gravity.CENTER;
        glyph.setLayoutParams(lp);
        glyph.setPivotX(gs / 2f);
        glyph.setPivotY(gs / 2f);
        return glyph;
    }

    private void animateMiuiPlayPauseSwap(final FrameLayout cell, boolean newPlaying) {
        if (cell == null || cell.getChildCount() != 1) return;
        final View oldIcon = cell.getChildAt(0);
        final View newIcon = makeMiuiTransportGlyph(MEDIA_ROLE_PLAY_PAUSE, newPlaying);
        newIcon.setAlpha(0f);
        newIcon.setScaleX(0.58f);
        newIcon.setScaleY(0.58f);
        cell.addView(newIcon);
        oldIcon.setPivotX(oldIcon.getWidth() / 2f);
        oldIcon.setPivotY(oldIcon.getHeight() / 2f);
        oldIcon.animate().alpha(0f).scaleX(0.58f).scaleY(0.58f)
                .setDuration(150).setInterpolator(new AccelerateInterpolator(1.2f))
                .withEndAction(() -> {
                    if (oldIcon.getParent() == cell) cell.removeView(oldIcon);
                }).start();
        newIcon.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(220).setStartDelay(40)
                .setInterpolator(new DecelerateInterpolator(1.35f)).start();
    }

    /** 优先加载小米 / MIUI 原生媒体图标；资源不存在时返回 null，由调用方回退。 */
    private Drawable loadMiuiTransportIcon(int role, boolean playing) {
        String[] names;
        if (role == MEDIA_ROLE_PREVIOUS) {
            names = new String[]{ "$ic_media_prev__0", "ic_media_prev", "ic_media_previous" };
        } else if (role == MEDIA_ROLE_NEXT) {
            names = new String[]{ "$ic_media_next__0", "ic_media_next" };
        } else {
            names = playing
                    ? new String[]{ "ic_media_pause_dark", "$ic_media_pause_button__0", "$ic_media_pause_animation__0", "ic_media_pause" }
                    : new String[]{ "$ic_media_play__0", "ic_media_play_dark", "ic_media_play" };
        }
        String[] packages = { "miui.systemui.plugin", "com.android.systemui" };
        for (String base : names) {
            for (String pkg : packages) {
                try {
                    int id = getResources().getIdentifier(base, "drawable", pkg);
                    if (id == 0) continue;
                    Drawable d = getResources().getDrawable(id, getContext().getTheme());
                    if (d != null) {
                        Log.i(MergeShadeModule.TAG, "media builtin icon " + pkg + "/" + base + " id=" + id);
                        d = d.mutate();
                        d.setTint(0xFFFFFFFF);
                        return d;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        Log.w(MergeShadeModule.TAG, "media builtin icon unavailable role=" + role + " playing=" + playing);
        return null;
    }

    /**
     * 自定义操作图标优先级：Notification.Action 的完整 Icon（若系统保留了包名）→
    * 优先用 Notification.Action 自己的图标资源；监听服务拿到的 Action.icon 常常只有资源 id、
    * 包名为空，不能直接 loadDrawable，因此再用 item.pkg 的 Resources 解析。
    * PlaybackState.CustomAction 的图标资源只作兜底，不作为首选（两套资源的留白尺寸不同）。
     */
    private Drawable loadMediaActionIcon(DataStore.Item item, DataStore.Item.ActionInfo action, int tint) {
        Drawable d = null;
        if (action != null && action.icon != null) {
            try {
                String pkg = action.icon.getResPackage();
                if (pkg != null && !pkg.isEmpty()) d = action.icon.loadDrawable(getContext());
            } catch (Throwable ignored) {
            }
        }
        // Notification.Action icons from the listener often have TYPE_RESOURCE
        // with an empty resPackage. Their numeric ID still belongs to the
        // posting app, so resolve it with that app's Resources.
        if (d == null && item != null && action != null && item.pkg != null
                && action.icon != null
                && action.icon.getType() == android.graphics.drawable.Icon.TYPE_RESOURCE) {
            int resId = action.icon.getResId();
            if (resId != 0) d = loadMediaActionIconById(item, resId, 0xFFFFFFFF);
        }
        if (d == null && item != null && action != null && item.mediaCustomActionIcons != null) {
            Integer resId = item.mediaCustomActionIcons.get(actionTitle(action));
            if (resId != null && resId != 0 && item.pkg != null) {
                d = loadMediaActionIconById(item, resId, 0xFFFFFFFF);
            }
        }
        if (d != null) {
            d = d.mutate();
            d.setTint(tint);
        } else if (action != null) {
            Log.w(MergeShadeModule.TAG, "media app action icon unavailable title=" + actionTitle(action));
        }
        return d;
    }

    /** 用媒体 APP 自己的 Resources 加载指定自定义动作图标 id，并按目标按钮着色。 */
    private Drawable loadMediaActionIconById(DataStore.Item item, int resId, int tint) {
        if (item == null || item.pkg == null || resId == 0) return null;
        try {
            android.content.res.Resources appRes = getContext().getPackageManager()
                    .getResourcesForApplication(item.pkg);
            Drawable d = appRes.getDrawable(resId, null);
            if (d == null) return null;
            d = d.mutate();
            d.setTint(tint);
            return d;
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "media custom action icon load failed pkg=" + item.pkg
                    + " res=" + Integer.toHexString(resId), t);
            return null;
        }
    }

    /**
     * 自定义功能键的“另一状态”图标：优先用 APP 资源里成对的 _open / 无后缀（或 _on / 无后缀）
     * 图标。例如 Salt Player 的桌面歌词：ic_hyper_os_desktop_lyrics ⇄ ic_hyper_os_desktop_lyrics_open。
     * 找不到成对资源时返回 null，点击仍保留按压缩放，只等待 APP 自己更新图标。
     */
    private Integer alternateMediaActionIconId(DataStore.Item item, DataStore.Item.ActionInfo action) {
        if (item == null || item.pkg == null || item.mediaCustomActionIcons == null) return null;
        Integer current = item.mediaCustomActionIcons.get(actionTitle(action));
        if (current == null || current == 0) return null;
        try {
            android.content.res.Resources appRes = getContext().getPackageManager()
                    .getResourcesForApplication(item.pkg);
            String name = appRes.getResourceEntryName(current);
            List<String> candidates = new ArrayList<>();
            if (name.endsWith("_open")) {
                candidates.add(name.substring(0, name.length() - 5));
            } else if (name.endsWith("_on")) {
                candidates.add(name.substring(0, name.length() - 3));
            } else {
                candidates.add(name + "_open");
                candidates.add(name + "_on");
            }
            for (String candidate : candidates) {
                int id = appRes.getIdentifier(candidate, "drawable", item.pkg);
                if (id != 0 && id != current) return id;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private boolean onMediaTransportClick(final DataStore.Item item,
                                          final DataStore.Item.ActionInfo action, int role) {
        if (item == null) return false;
        boolean ok;
        if (role == MEDIA_ROLE_PLAY_PAUSE) {
            ok = DataStore.mediaPlayPause(item);
            if (!ok && action != null) {
                DataStore.fireAction(item, action, null, null);
                ok = true;
            }
        } else {
            ok = DataStore.mediaSkip(item, role == MEDIA_ROLE_NEXT);
            if (!ok && action != null) {
                DataStore.fireAction(item, action, null, null);
                ok = true;
            }
        }
        TouchTrace.ev("MEDIA_CONTROL", "role=" + role + " ok=" + ok);
        if (isManaging()) exitManageMode(true);
        return ok;
    }

    private void addMediaProgressSection(final LinearLayout card, final DataStore.Item item,
                                         final int padH, final int onColor) {
        final Context ctx = getContext();
        long duration = Math.max(0L, item.mediaDurationMs);
        long pos = DataStore.currentMediaPosition(item);

        SeekBar seek = null;
        if (duration > 0L) {
            seek = makeMediaSeekBar(duration, pos);
        }

        TextView elapsed = new TextView(ctx);
        elapsed.setText(formatMediaTime(pos));
        elapsed.setTextColor(0xB8D9E1FF);
        elapsed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        elapsed.setGravity(Gravity.CENTER_VERTICAL);
        elapsed.setMinWidth(dp(44));
        TextView total = new TextView(ctx);
        total.setText(formatMediaTime(duration));
        total.setTextColor(0xB8D9E1FF);
        total.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        total.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        total.setMinWidth(dp(44));

        LinearLayout section = new LinearLayout(ctx);
        section.setOrientation(LinearLayout.HORIZONTAL);
        section.setGravity(Gravity.CENTER_VERTICAL);
        section.setPadding(padH, 0, padH, dp(12));
        section.addView(elapsed, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (seek != null) {
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            slp.leftMargin = dp(10);
            slp.rightMargin = dp(10);
            section.addView(seek, slp);
        } else {
            section.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        }
        section.addView(total, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        MediaUi ui = new MediaUi(item.key, item, seek, elapsed, total);
        mediaRefs.add(ui);
        ui.refresh();
        card.addView(section, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private SeekBar makeMediaSeekBar(long duration, long position) {
        final Context ctx = getContext();
        SeekBar seek = new SeekBar(ctx);
        int max = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, duration));
        seek.setMax(max);
        seek.setSplitTrack(false);
        seek.setProgressTintList(null);
        seek.setProgressBackgroundTintList(null);
        seek.setThumbTintList(null);
        int active = 0xB3FFFFFF;
        int track = 0x18FFFFFF;
        int thumb = 0x00FFFFFF;
        int trackH = dp(6);
        int thumbSize = dp(20);

        seek.setProgressDrawable(new MediaProgressDrawable(track, active, trackH));

        GradientDrawable thumbDrawable = new GradientDrawable();
        thumbDrawable.setShape(GradientDrawable.OVAL);
        thumbDrawable.setColor(thumb);
        thumbDrawable.setSize(thumbSize, thumbSize);
        seek.setThumb(thumbDrawable);
        seek.setThumbOffset(0);
        seek.setPadding(0, dp(10), 0, dp(10));
        seek.setMinimumHeight(dp(36));
        // 必须在 progressDrawable/thumb 设置完成后再写入进度：新 drawable 的 level 初始为 0，
        // 否则暂停重建时进度条停在 0，看起来像“暂停后没有已播放进度”。
        seek.setProgress((int) Math.max(0L, Math.min(max, position)));
        return seek;
    }

    private View buildMiuiMediaBody(final DataStore.Item item) {
        View body = createMediaCard(item);
        body.setBackground(null);
        return body;
    }

    private View createMediaCard(final DataStore.Item item) {
        final Context ctx = getContext();
        final LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        final int onColor = 0xFFFFFFFF;
        card.setBackground(cardBackground());
        final int padH = dp(15);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(padH, dp(14), padH, dp(7));
        int artSize = dp(60);
        top.addView(makeMediaArtwork(item, artSize, true),
                new LinearLayout.LayoutParams(artSize, artSize));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, 0, 0);
        TextView title = new TextView(ctx);
        String song = !TextUtils.isEmpty(item.mediaTitle) ? item.mediaTitle : item.title;
        title.setText(song == null ? "" : song);
        title.setTextColor(onColor);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView artist = new TextView(ctx);
        String sub = !TextUtils.isEmpty(item.mediaText) ? item.mediaText : item.text;
        artist.setText(sub == null ? "" : sub);
        artist.setTextColor(0xD9FFFFFF);
        artist.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(3);
        texts.addView(artist, alp);
        top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        addMiuiMediaControlsRow(card, item, onColor, 0x33FFFFFF);
        addMediaProgressSection(card, item, padH, onColor);

        return card;
    }

    /** 最简媒体通知：普通通知的两行布局与高度，无时间、无传输按钮，只保留自定义操作键。 */
    private View createMinimalMediaCard(final DataStore.Item item) {
        final MinimalMediaContentView row = buildMinimalMediaContentView(item);
        row.setBackground(cardBackground());
        row.setClickable(true);
        row.setFocusable(true);
        return row;
    }

    private MinimalMediaContentView buildMinimalMediaContentView(final DataStore.Item item) {
        MinimalMediaContentView body = new MinimalMediaContentView(getContext());
        body.bind(item, createLeadingIcon(item), mediaCustomActions(item),
                ai -> makeMinimalMediaAction(item, ai));
        return body;
    }

    private View makeMinimalMediaAction(final DataStore.Item item, final DataStore.Item.ActionInfo ai) {
        String title = actionTitle(ai);
        Drawable d = loadMediaActionIcon(item, ai, 0xFFFFFFFF);
        if (d == null && title.isEmpty()) return null;
        FrameLayout btn = new FrameLayout(getContext());
        // 最简风格的自定义键直接显示 APP 图标，不加白色圆形底色/描边。
        btn.setBackground(null);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setContentDescription(title.isEmpty() ? "自定义操作" : title);
        if (d != null) {
            ImageView iv = new ImageView(getContext());
            iv.setImageDrawable(d);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            // Respect the app's intrinsic icon density; 40dp is an upper
            // bound, not a size that should enlarge a 46px icon by 2.4x.
            int intrinsic = Math.max(d.getIntrinsicWidth(), d.getIntrinsicHeight());
            int iconSize = intrinsic > 0 ? Math.min(dp(40), intrinsic) : dp(40);
            // The touch container stays 48dp; the visible icon keeps its
            // intrinsic size when smaller.
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(iconSize, iconSize);
            lp.gravity = Gravity.CENTER;
            btn.addView(iv, lp);
        } else {
            TextView tv = new TextView(getContext());
            String shortTitle = title.length() > 2 ? title.substring(0, 2) : title;
            tv.setText(shortTitle);
            tv.setTextColor(0xE6FFFFFF);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            btn.addView(tv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        btn.setOnClickListener(v -> onActionClick(item, ai));
        btn.setOnTouchListener(new MediaPressFeedback());
        return btn;
    }

    // ---------------------------------------------------------------- 整块复刻区域的触摸接管

    // ------------------------------------------------------------------ 复刻区域触控

    /**
     * 复刻通知区域的触摸统一在这里分发：
     *  - 卡片的点按/长按/滑删、摘要展开、管理态等都在子视图里正常处理；
     *  - 纵向拖动由 NSSL port 的门槛决定是否交给 BounceScrollView 执行滚动、越界和回弹；
     *  - 列表已在底部且首个有效位移向上时，在 NSSL 取得 owner 前把 MOVE/UP/CANCEL 交给当前
     *    页面真实的 ControlCenterExpandController，浮层用其 expansion 值跟随；
     *  - 空区/顶部带/左侧扩展带先过 NSSL TouchRouter：单击空区收起、纵向交给 Panel/滚动、
     *    横向回放给 ControlCenterWindowView 的现有触摸层级；
     *  - 卡片间隙的纵向走同一个列表门；横向则代理给按显示边界距离最近的顶层卡片；
     *  - 左侧扩展带没有 child 命中时由 leftEdgeForwarding 转到同一 BounceScrollView。
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev == null) return false;
        int action = ev.getActionMasked();
        if (modalSession.modalHost != null) {
            dispatchModalInjectedGesture(ev);
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN && isManageExitingNow()) {
            // 新一次手势开始：退出动画不再继续挡住列表。
            completeManageExitForNewTouch();
        }
        float rawX = ev.getRawX();
        float rawY = ev.getRawY();
        if (action == MotionEvent.ACTION_DOWN) leftEdgeForwarding = false;
        TouchTrace.ev("OVERLAY_DISPATCH", TouchTrace.motion(ev) + " managing=" + isManaging()
                + " expandHandoff=" + nsslTouchRouter.isExpandHandoffActive());
        if (isManaging()) {
            if (modalSession.modalHost != null && modalPort() != null) {
                // 原生 ModalWindowView 在 onInterceptTouchEvent/onTouchEvent 里先交给
                // AppMiniWindowRowTouchHelper；这里在宿主 super 之前做同样的事。
                if (modalPort().isMiniWindowTracking()) {
                    modalPort().onMiniWindowTouchEvent(ev);
                    TouchTrace.ev("MINI_WINDOW_TRACKING_TOUCH", TouchTrace.motion(ev));
                    return true;
                }
                if (modalPort().onMiniWindowInterceptTouch(ev)) {
                    cancelSuperTouch(ev);
                    modalPort().onMiniWindowTouchEvent(ev);
                    TouchTrace.ev("MINI_WINDOW_TRACKING_START", TouchTrace.motion(ev));
                    return true;
                }
            }
            boolean r = super.dispatchTouchEvent(ev);
            TouchTrace.ev("OVERLAY_DISPATCH_RETURN", TouchTrace.motion(ev) + " handled=" + r + " managing=true");
            return r;
        }

        if (action == MotionEvent.ACTION_DOWN && !containsRawPoint(rawX, rawY)) return false;

        // Native NSSL TouchHandler runs the empty-space gate before the scroll owner and before
        // children see the event. Vertical empty/header/content drags use our NSSL/Panel gates
        // and the page's existing ControlCenterExpandController; only horizontal empty/header
        // gestures are replayed to the real ControlCenterWindowView hierarchy.
        boolean consumedByNssl = nsslTouchRouter.beforeSuperDispatch(ev);
        if (consumedByNssl) {
            if (leftEdgeForwarding) {
                forwardLeftEdgeCancel(ev);
                leftEdgeForwarding = false;
            }
            if (nsslTouchRouter.startedExpandHandoffThisEvent()
                    || nsslTouchRouter.startedPanelHorizontalThisEvent()) {
                // Parent-level capture: cancel the gesture already delivered to children.
                cancelSuperTouch(ev);
            }
            return true;
        }

        // The left-edge extension has no child View under it (root padding). Feed those
        // events into the same Bounce/NSSL empty-area path as below-last empty space, so
        // empty-space click, onScrollTouch top/bottom over-scroll and the Panel handoff
        // gates all see the gesture instead of it being dropped by an empty dispatch.
        if (action == MotionEvent.ACTION_DOWN && nsslTouchRouter.isLeftOfNssl(rawX)) {
            leftEdgeForwarding = true;
            TouchTrace.ev("NSSL_LEFT_EMPTY_BAND", TouchTrace.motion(ev));
        }
        if (leftEdgeForwarding) {
            forwardLeftEdgeToScrollView(ev);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                leftEdgeForwarding = false;
            }
            return true;
        }

        boolean handled = super.dispatchTouchEvent(ev);
        TouchTrace.ev("OVERLAY_DISPATCH_RETURN", TouchTrace.motion(ev) + " handled=" + handled
                + " managing=false over=" + TouchTrace.fmt(scrollView.getOverScroll()));
        return handled;
    }

    /** Forward a left-extension gesture to Bounce using the ScrollView's local coordinates. */
    private void forwardLeftEdgeToScrollView(MotionEvent ev) {
        MotionEvent copy = MotionEvent.obtain(ev);
        try {
            offsetForScrollView(copy);
            scrollView.dispatchTouchEvent(copy);
        } finally {
            copy.recycle();
        }
    }

    /** The NSSL/Panel gate captured the gesture after we had already forwarded its DOWN. */
    private void forwardLeftEdgeCancel(MotionEvent ev) {
        MotionEvent cancel = MotionEvent.obtain(ev);
        try {
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            offsetForScrollView(cancel);
            scrollView.dispatchTouchEvent(cancel);
        } finally {
            cancel.recycle();
        }
    }

    private void offsetForScrollView(MotionEvent ev) {
        int[] overlayLoc = new int[2];
        int[] scrollLoc = new int[2];
        getLocationOnScreen(overlayLoc);
        scrollView.getLocationOnScreen(scrollLoc);
        ev.offsetLocation(overlayLoc[0] - scrollLoc[0], overlayLoc[1] - scrollLoc[1]);
    }

    /** 取消已交给 scrollView 的当前手势，避免捕获右滑后它仍停在按下状态。 */
    private void cancelSuperTouch(MotionEvent ev) {
        MotionEvent cancel = MotionEvent.obtain(ev);
        try {
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
        } finally {
            cancel.recycle();
        }
    }

    // ---------------------------------------------------------------- 手势：跟手滑删 / 点击 / 长按



    // ---------------------------------------------------------------- 长按管理（原生风格）

    private void beginManagePress(final View row, final DataStore.Item item) {
        if (isManaging() || isManageExitingNow()) return;
        // 可交互通知长按：和原生通知中心一样，长按进入管理界面时就展开它的输入框/按钮；
        // 普通通知仍然只进入管理界面，不展开。
        // 长按进入管理态：可交互卡片同样展开输入框/按钮，但回复类型不自动弹软键盘。
        enterManageMode(row, item, false,
                rowActions.containsKey(row) || hasFreeFormReply(item), false);
    }

    /** 点击卡片右侧原生回复按钮：进入回复模态并自动弹出软键盘。 */
    private void beginReplyPress(final View row, final DataStore.Item item) {
        if (isManaging() || isManageExitingNow()) return;
        enterManageMode(row, item, false, true, true);
    }

    /**
     * 用当前 item 重新 createRow 一份「模态副本」行（对应原生 ModalRowInflater 的 modalRow 副本）。
     * 副本与列表原行完全独立：原 row 原封不动留在列表里（管理态时被 root fade 遮住），
     * 因此退出管理态直接 removeView(layer) 即可，不需要把同一 row 搬回来重新 layout。
     */
    private View createModalCopy(DataStore.Item item, boolean group) {
        final Context ctx = getContext();
        // RemoteViews 自定义通知：模态副本也使用应用自己的布局（contracted / expanded
        // 两个 RemoteViews），并共享自定义视图的原生外边距。expanded 高度比 contracted
        // 高时，进入模态的既有 textGrow 预测量会走原生式增高动画。
        if (!group && CustomViewNotificationContent.isCustomViewNotification(item)) {
            try {
                View contracted = CustomViewNotificationContent.build(ctx, item, false);
                if (contracted != null) {
                    View expanded = item.bigContentView == null ? null
                            : CustomViewNotificationContent.build(ctx, item, true);
                    ModalNotificationRow nr = new ModalNotificationRow(ctx);
                    ModalContentView cv = nr.getPrivateLayout();
                    cv.setContractedChild(contracted);
                    if (expanded != null && expanded != contracted) cv.setExpandedChild(expanded);
                    cv.selectLayout(false, true);
                    nr.setBackground(cardBackground());
                    nr.setClickable(false);
                    nr.setFocusable(false);
                    Log.i(MergeShadeModule.TAG, "custom RemoteViews modal copy pkg=" + item.pkg
                            + " expanded=" + (expanded != null));
                    return nr;
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "custom RemoteViews modal copy failed pkg="
                        + item.pkg, t);
            }
        }
        if (!group && hasFreeFormReply(item)) {
            try {
                View contracted = NativeCardFactory.buildContent(ctx, item);
                View expandedNative = NativeCardFactory.buildBigContent(ctx, item);
                if (expandedNative == null) {
                    expandedNative = NativeCardFactory.buildContent(ctx, item);
                }
                if (contracted != null && expandedNative != null) {
                    applyImAvatarDisplayModeToNative(contracted, item);
                    applyImAvatarDisplayModeToNative(expandedNative, item);
                    NativeViewWrapperLite.wrap(contracted, item);
                    // The native template rendered action buttons via handleActions.
                    // Replace that action row with the existing RemoteInputView below.
                    int actionsContainerId = expandedNative.getResources().getIdentifier(
                            "actions_container", "id", "com.android.systemui");
                    View actionContainer = actionsContainerId == 0 ? null
                            : expandedNative.findViewById(actionsContainerId);
                    if (actionContainer != null) actionContainer.setVisibility(View.GONE);
                    View reply = buildReplyRow(item);
                    if (reply != null) {
                        LinearLayout box = new LinearLayout(ctx);
                        box.setOrientation(LinearLayout.VERTICAL);
                        box.addView(expandedNative, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
                        box.addView(reply, new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT));
                        ModalNotificationRow nr = new ModalNotificationRow(ctx);
                        ModalContentView cv = nr.getPrivateLayout();
                        cv.setContractedChild(contracted);
                        cv.setExpandedChild(box);
                        cv.selectLayout(false, true);
                        nr.setBackground(cardBackground());
                        nr.setClickable(false);
                        nr.setFocusable(false);
                        Log.i(MergeShadeModule.TAG, "reply modal uses native template pkg=" + item.pkg);
                        return nr;
                    }
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "reply native modal copy failed pkg=" + item.pkg, t);
            }
        }
        // 自绘媒体样式（小米原生/基本功能）：外观仍用原来的 createMediaCard /
        // createMinimalMediaCard，但接入新模态框架 —— 和可回复通知一样把自绘卡放进
        // ModalNotificationRow 的 contracted child（无 expanded child），走 ModalHost /
        // ModalWindowViewPort，不再落回旧的 ManageLayer 路径。
        if (!group && isMediaNotification(item) && !useNativeTemplateCard(item)) {
            creatingModalCopy = true;
            View inner;
            try {
                inner = createRow(item, false);
            } finally {
                creatingModalCopy = false;
            }
            if (inner != null) {
                inner.setOnTouchListener(null);
                inner.setClickable(false);
                inner.setFocusable(false);
                ModalNotificationRow nr = new ModalNotificationRow(ctx);
                ModalContentView cv = nr.getPrivateLayout();
                cv.setContractedChild(inner);
                cv.selectLayout(false, true);
                RowAction act = rowActions.get(inner);
                if (act != null) rowActions.put(nr, act);
                inner.setBackground(null);
                nr.setBackground(cardBackground());
                nr.setClickable(false);
                nr.setFocusable(false);
                return nr;
            }
        }
        // 纯文字普通通知的模态副本：和列表源行同一套原生模板链路 —— contracted = createContentView，
        // expanded = createBigContentView，挂进 ModalNotificationRow / ModalContentView（复刻原生两 child）。
        if (useNativeTemplateCard(item)) {
            try {
                View contracted = NativeCardFactory.buildContent(ctx, item);
                View expanded = NativeCardFactory.buildBigContent(ctx, item);
                if (contracted != null) {
                    applyImAvatarDisplayModeToNative(contracted, item);
                    if (expanded != null) applyImAvatarDisplayModeToNative(expanded, item);
                    ModalNotificationRow nr = new ModalNotificationRow(ctx);
                    ModalContentView cv = nr.getPrivateLayout();
                    cv.setContractedChild(contracted);
                    if (expanded != null) cv.setExpandedChild(expanded);
                    // 原生 modal 中 isInModal=true，miniBarVisible 的等价条件就是该通知可小窗滑动。
                    // wrapper 的 actions_container 显示分支（miniBarVisible -> setVisibility(VISIBLE)）依赖它。
                    boolean miniBarVisible = DataStore.canOpenInSmallWindow(item);
                    NativeViewWrapperLite contractedWrapper = NativeViewWrapperLite.wrap(contracted, item);
                    NativeViewWrapperLite expandedWrapper = expanded == null ? null
                            : NativeViewWrapperLite.wrap(expanded, item);
                    if (contractedWrapper != null) contractedWrapper.setMiniBarVisible(miniBarVisible);
                    if (expandedWrapper != null) expandedWrapper.setMiniBarVisible(miniBarVisible);
                    cv.setContractedWrapper(contractedWrapper);
                    cv.setExpandedWrapper(expandedWrapper);
                    cv.selectLayout(false, true);
                    nr.setBackground(cardBackground());
                    nr.setClickable(false);
                    nr.setFocusable(false);
                    return nr;
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "native modal copy failed pkg=" + item.pkg, t);
            }
        }
        Log.w(MergeShadeModule.TAG, "modal copy unavailable pkg="
                + (item == null ? null : item.pkg));
        return null;
    }

    /**
     * The experimental list's glass lives on a cloned native
     * NotificationBackgroundView. A modal is a rebuilt row, so it needs its own
     * clone as a background child (behind ModalContentView) rather than the old
     * gradient drawable. This only engages when the source list row actually
     * has such a native background; legacy rows keep cardBackground().
     */
    private void attachModalGlassBackground(ModalNotificationRow row, View sourceRow) {
        try {
            NativeRowStatePort source = NotificationStackHostPort.nativeStateForSourceRow(sourceRow);
            NativeRowBackgroundPort holder;
            if (source == null) {
                // 无 nativeState 的普通通知（如 Fold 回插的百度网盘 RemoteViews）没有原生
                // 状态可借；列表走 wrapWithFreshBackground 的通用玻璃，模态必须同样补上，
                // 否则 row 仍保留 createModalCopy 的旧 cardBackground 渐变。
                View wrapped = NativeRowStatePort.wrapWithFreshBackground(
                        sourceRow.getContext(), new View(sourceRow.getContext()));
                if (!(wrapped instanceof NativeRowBackgroundPort)) return;
                holder = (NativeRowBackgroundPort) wrapped;
            } else {
                // Clone from the original native background, exactly like an experimental list row:
                // cloning the already-glassed list clone loses the original gradient/state on re-apply.
                View wrapped = source.wrapWithNativeBackground(new View(sourceRow.getContext()));
                if (!(wrapped instanceof NativeRowBackgroundPort)) return;
                holder = (NativeRowBackgroundPort) wrapped;
                if (holder.background == null) return;
                // Group children's native source background is GONE while the local
                // group is expanded; the list path forces it visible for that case.
                source.syncNativeBackground(holder, true);
            }
            if (holder.background == null) return;
            View background = holder.background;
            if (!MiGlassCardPort.apply(holder)) {
                Log.w(MergeShadeModule.TAG, "modal glass background apply failed; keeping gradient");
                return;
            }
            row.setBackground(null);
            row.setGlassBackground(holder);
            Log.i(MergeShadeModule.TAG, "modal glass background attached class="
                    + background.getClass().getSimpleName()
                    + (source == null ? " fresh" : " native"));
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "modal glass background attach failed; keeping gradient", t);
        }
    }



    private ModalWindowViewPort.MenuActionHandler newModalMenuHandler(final DataStore.Item item) {
        return new ModalWindowViewPort.MenuActionHandler() {
            @Override
            public void onMenuMoreSettings() {
                modalSession.managedExitMode = "MORE"; // 原生 more → animExitModal(MORE) 用 quickExit(-2,0.95,0.05)
                exitManageMode(true);
                listener.onOpenNotificationSettings(item.pkg);
            }

            @Override
            public void onMenuDisableNotifications() {
                // 确认弹窗点击确定后走这里：与原生确认后的顺序一致，DISABLE 模式退场并关闭应用通知。
                modalSession.managedExitMode = "DISABLE";
                exitManageModeAnimated(true);
                listener.onDisableApp(item.pkg);
            }

            @Override
            public void onMenuDisableChannel() {
                // 新增项：确认后关闭当前通知所属通道；使用同一 DISABLE（fade-only）退场模式。
                modalSession.managedExitMode = "DISABLE";
                exitManageModeAnimated(true);
                listener.onDisableChannel(item);
            }

            @Override
            public void onMenuCustomFold(boolean unfold) {
                // TODO：customFold 持久化未搬；原生确认后 saveCustomFold(±1) 并以 FOLD 模式退出。
                modalSession.managedExitMode = "FOLD";
                exitManageMode(true);
            }
        };
    }

    /**
     * 第3步续：新模态（ModalWindowViewPort / ModalNotificationRow）不再使用全屏 ManageLayer，
     * 改为独立 sibling ModalHost。host 宽度 = 卡片/通知列宽 w，left = 卡片左边界；内部坐标 x=0
     * 即卡片左边界，y 原点仍与窗口/父容器顶部对齐（所以 row 的 topMargin=cardTop 与旧层一致）。
     * 旧 ManageLayer 只留给 fallback 行（群组/QQ自绘/媒体/rich action 等）。
     */
    /** ModalHost 窗口化遮罩颜色（原生是窗口级 blur；本工程无窗口级 blur，用 scrim 近似）。 */
    private static final int MODAL_HOST_SCRIM_COLOR = 0x66000000;

    /**
     * 第1项：原生 ModalWindowView.startEnterModalAnimation 的 targetTranslationY 公式：
     *   translationY - max(collapsedHeight/2, intrinsicHeight + translationY - mMaxModalBottom)
     * 其中 translationY 是源行进入管理态前的窗口 Y；mMaxModalBottom =
     *   displayMetrics.heightPixels - navigation_bar_height - notification_modal_menu_bottom_max。
     * 返回值是本工程 host/frameLayer 中 row 相对 layout top 的 translationY（源行 layout top=源行窗口Y，起始 translation=0）。
     */
    private float computeModalTargetTranslationY(Context ctx, int sourceWindowY, int collapsedHeight, int intrinsicHeight) {
        int navBarHeight = 0;
        try {
            int navId = ctx.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (navId != 0) navBarHeight = ctx.getResources().getDimensionPixelSize(navId);
        } catch (Throwable ignored) {
        }
        int screenHeight = ctx.getResources().getDisplayMetrics().heightPixels - navBarHeight;
        int bottomMax = 0;
        try {
            int id = ctx.getResources().getIdentifier("notification_modal_menu_bottom_max", "dimen", "com.android.systemui");
            if (id != 0) bottomMax = ctx.getResources().getDimensionPixelOffset(id);
        } catch (Throwable ignored) {
        }
        if (bottomMax <= 0) bottomMax = Math.round(dpF(120f)); // 资源不可解析时的保守近似
        int maxModalBottom = screenHeight - bottomMax;
        float shift = Math.max(collapsedHeight / 2f, intrinsicHeight + sourceWindowY - maxModalBottom);
        if (shift < 0f) shift = 0f;
        return -shift;
    }

    /**
     * 原生 ModalWindowManager 使用的是 type 2017（STATUS_BAR_SUB_PANEL）的独立窗口：
     * 在 NotificationShade（2040 / baseLayer 171000）上方的 baseLayer 181000，高于应用窗口，
     * 低于导航栏/手势区。照它复制成我们自己的窗口（不复用原生 ModalWindowManager 实例）。
     *
     * 这里必须是全屏：卡片只在左侧，但“模态开始小窗过渡”后目标窗口可能在屏幕其它位置，
     * 临时层和后续远程动画都需要能画到整块屏幕，且屏幕坐标不再依赖 Overlay 的 left/top。
     */
    private static final int MODAL_HOST_WINDOW_TYPE = 2017;

    /**
     * 独立模态窗口只负责绘制“模态卡片及周围空白区域”，其余像素透明，不做全屏 scrim。
     * 不设 NOT_FOCUSABLE / NOT_TOUCH_MODAL：模态打开时用户焦点必须留在它上面；空白处点击由
     * ModalHost 自身的 OnClick 退出，和原来 Overlay 里点击空白退出一致。
     */
    private WindowManager.LayoutParams newModalWindowLayoutParams() {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
        lp.type = MODAL_HOST_WINDOW_TYPE;
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.format = android.graphics.PixelFormat.TRANSLUCENT;
        lp.flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
                | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS;
        lp.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            // 原生 ModalWindowManager 的系统栏 flags 组合会占掉一条系统栏高度；fitInsets 全关掉，
            // 保证 type 2017 的独立模态窗口真正是 3200×2136 全屏（之前只有 2092 高，会把
            // 确认弹窗底部按钮裁掉）。
            lp.setFitInsetsTypes(0);
            lp.setFitInsetsSides(0);
        }
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN;
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.windowAnimations = 0;
        lp.setTitle("MergeShadeModal");
        return lp;
    }

    /**
     * 独立窗口里的触摸入口。原 Overlay 的 dispatchTouchEvent 在 isManaging 分支手动把事件先交给
     * miniBar helper；模态搬出 Overlay 后，事件直接从 WindowManager 进入本窗口的根 View，因此这里
     * 复刻同一小段分发。普通触摸仍交给 FrameLayout 自身/子 View，模态外部空白由 host 的 OnClick 退出。
     */
    private final class ModalWindowHostView extends FrameLayout {
        final FrameLayout contentLayer;
        ModalNotificationRow modalRow;
        View miniWindowBar;
        ModalWindowViewPort modalPort;
        FrameLayout menuSlot;
        private Runnable pendingWindowFocusEnter;

        ModalWindowHostView(Context context) {
            super(context);
            setFocusable(true);
            setFocusableInTouchMode(true);
            contentLayer = new FrameLayout(context);
            contentLayer.setClipChildren(false);
            contentLayer.setClickable(false);
            addView(contentLayer, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        void ensureMenuSlot() {
            if (menuSlot != null) return;
            FrameLayout slot = new FrameLayout(getContext());
            slot.setClipChildren(false);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            slot.setVisibility(View.GONE);
            contentLayer.addView(slot, lp);
            menuSlot = slot;
        }

        void setupModalMenu(DataStore.Item item, ModalWindowViewPort.MenuActionHandler handler) {
            if (modalPort != null) modalPort.setupNativeMenu(item, handler);
        }

        void setMiniWindowLaunchHandler(ModalWindowViewPort.MiniWindowLaunchHandler handler) {
            if (modalPort != null) modalPort.setMiniWindowLaunchHandler(handler);
        }

        void startEnterModalAnimation(int targetHeight, float targetTranslationY, boolean animateContent) {
            if (modalPort != null) {
                modalPort.startEnterModalAnimation(targetHeight, targetTranslationY, animateContent);
            }
        }

        void exitModal(String mode, float targetTranslationY, int targetHeight,
                Runnable onComplete, Runnable onBeforeComplete) {
            if (modalPort != null) {
                modalPort.exitModal(mode, targetTranslationY, targetHeight, onComplete, onBeforeComplete);
            }
        }

        void afterWindowFocus(Runnable action) {
            pendingWindowFocusEnter = action;
        }

        void cancelPendingWindowFocusEnter() {
            pendingWindowFocusEnter = null;
        }

        @Override
        public void onWindowFocusChanged(boolean hasFocus) {
            super.onWindowFocusChanged(hasFocus);
            if (hasFocus && pendingWindowFocusEnter != null) {
                Runnable action = pendingWindowFocusEnter;
                pendingWindowFocusEnter = null;
                requestFocus();
                action.run();
            }
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            if (modalSession.miniWindowMorphActive) return true;
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP && modalSession.modalHost == this && !modalSession.modalHostExiting) {
                    if (modalPort() != null && modalPort().handleBackPressed()) {
                        // 已关闭最上层确认弹窗，模态保留。
                    } else {
                        Log.i(MergeShadeModule.TAG, "modal back key: exit modal");
                        exitManageModeAnimated(true);
                    }
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            if (ev == null) return false;
            modalSession.miniWindowMorphLastTouchX = ev.getRawX();
            modalSession.miniWindowMorphLastTouchY = ev.getRawY();
            if (modalSession.miniWindowMorphActive) {
                handleMiniWindowMorphTouch(ev);
                return true;
            }
            if (modalSession.modalHost != this || modalSession.modalHostWindowManager == null || modalPort() == null) {
                return super.dispatchTouchEvent(ev);
            }
            if (modalPort().isMiniWindowTracking()) {
                modalPort().onMiniWindowTouchEvent(ev);
                if (!modalPort().isMiniWindowTracking() && !modalSession.miniWindowMorphActive) {
                    // 未过阈值就松手：回到模态状态的固定 glass 颜色。
                    applyModalMiniBarColor(false);
                }
                TouchTrace.ev("MINI_WINDOW_TRACKING_TOUCH", TouchTrace.motion(ev));
                return true;
            }
            if (modalPort().onMiniWindowInterceptTouch(ev)) {
                MotionEvent cancel = MotionEvent.obtain(ev);
                try {
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                } finally {
                    cancel.recycle();
                }
                modalPort().onMiniWindowTouchEvent(ev);
                // 原生 updateMiniBarColor：进入模态时是 glass 固定色；一旦开始下拉拉升，
                // 切回按当前深/浅背景（night 资源）识别的 mini_window_bar_color。
                applyModalMiniBarColor(true);
                TouchTrace.ev("MINI_WINDOW_TRACKING_START", TouchTrace.motion(ev));
                return true;
            }
            return super.dispatchTouchEvent(ev);
        }
    }

    /**
     * 原生 ModalControllerImpl.maybeDispatchMotionEvent：Activity 的 TouchHandler 在长按进入
     * 模态后，把同一串 MotionEvent 继续转发给 ModalWindowView。第一次转发前先复制事件并
     * setAction(ACTION_DOWN)，让 ModalWindowView 的 AppMiniWindowRowTouchHelper 拿到一个起点；
     * 随后原样转发 MOVE，最终 UP 转 CANCEL（onMiniWindowTrackingEnd 同样会按 UP 处理速度阈值）。
     * 独立 ModalHost 窗口会把“新起手”的触摸直接送到自己；这里只处理仍在 NotificationShade
     * 窗口里的那次长按手势，用它避免“必须先松手再重新下拉”。
     */
    private void dispatchModalInjectedGesture(MotionEvent ev) {
        final FrameLayout host = modalSession.modalHost;
        if (host == null || ev == null) return;
        final int action = ev.getActionMasked();
        if (modalSession.miniWindowMorphActive) {
            // 形变开始后 helper 已 detach 并清掉 tracking；不能再按“候选为空”补一次合成 DOWN，
            // 否则会把拖过末段后的手指状态错误重置。原样把 MOVE/UP 交给形变末段拖拽处理。
            host.dispatchTouchEvent(ev);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                modalSession.modalGestureDownInjected = false;
            }
            return;
        }
        // 模态刚打开时可能还没完成首帧 layout / 还在入场缩放，合成 DOWN 的 rowAtRaw 检查会失败；
        // 这时不能把 downInjected 永久置 true（否则后续 MOVE 永远没起点）。只有 helper 真正
        // 接受了候选（mTouchingMiniWindowRow=true，此时还没越过 slop）才停止补 DOWN。
        boolean needDown = !modalSession.modalGestureDownInjected;
        if (!needDown && modalPort() != null && !modalPort().hasMiniWindowTouchCandidate()
                && !modalPort().isMiniWindowTracking()) {
            needDown = true;
        }
        if (needDown) {
            MotionEvent down = MotionEvent.obtain(ev);
            try {
                down.setAction(MotionEvent.ACTION_DOWN);
                host.dispatchTouchEvent(down);
            } finally {
                down.recycle();
            }
            modalSession.modalGestureDownInjected = true;
        }
        if (action == MotionEvent.ACTION_UP) {
            MotionEvent cancel = MotionEvent.obtain(ev);
            try {
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                host.dispatchTouchEvent(cancel);
            } finally {
                cancel.recycle();
            }
        } else {
            host.dispatchTouchEvent(ev);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            modalSession.modalGestureDownInjected = false;
        }
    }

    /** 形变已到终点但手指未松：按手指相对末段触摸点的位移拖动当前矩形，并同步最终 launchBounds。 */
    private void handleMiniWindowMorphTouch(MotionEvent ev) {
        if (!modalSession.miniWindowMorphActive || ev == null) return;
        final int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            modalSession.miniWindowMorphTouchDown = false;
            if (modalSession.miniWindowMorphAwaitingRelease) {
                modalSession.miniWindowMorphAwaitingRelease = false;
                Log.i(MergeShadeModule.TAG, "modal miniWindow stretch end release; send at "
                        + modalSession.miniWindowMorphLaunch.targetBounds);
                afterMiniWindowMorph(modalSession.miniWindowMorphHost, modalSession.miniWindowMorphRow,
                        modalSession.miniWindowMorphItem, modalSession.miniWindowMorphLaunch, modalSession.miniWindowMorphToken);
            }
            return;
        }
        if (action == MotionEvent.ACTION_MOVE && modalSession.miniWindowMorphReachedEnd
                && modalSession.miniWindowMorphAwaitingRelease) {
            float rawX = ev.getRawX();
            float rawY = ev.getRawY();
            int dx = Math.round(rawX - modalSession.miniWindowMorphDragLastX);
            int dy = Math.round(rawY - modalSession.miniWindowMorphDragLastY);
            modalSession.miniWindowMorphDragLastX = rawX;
            modalSession.miniWindowMorphDragLastY = rawY;
            if (dx != 0 || dy != 0) moveMiniWindowMorphBy(dx, dy);
        }
    }

    /** 末段拖动：矩形与即将发送的 ActivityOptions 任务外框一起移动，并限制在屏幕内。 */
    private void moveMiniWindowMorphBy(int dx, int dy) {
        if (!modalSession.miniWindowMorphActive || modalSession.miniWindowMorphLaunch == null
                || modalSession.miniWindowMorphRow == null) return;
        android.graphics.Rect b = modalSession.miniWindowMorphLaunch.targetBounds;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int cdx = Math.max(-b.left, Math.min(dm.widthPixels - b.right, dx));
        int cdy = Math.max(-b.top, Math.min(dm.heightPixels - b.bottom, dy));
        if (cdx == 0 && cdy == 0) return;
        ViewGroup.LayoutParams raw = modalSession.miniWindowMorphRow.getLayoutParams();
        if (raw instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
            lp.leftMargin += cdx;
            lp.topMargin += cdy;
            modalSession.miniWindowMorphRow.setLayoutParams(lp);
        }
        modalSession.miniWindowMorphLaunch.offsetTarget(cdx, cdy);
        Log.i(MergeShadeModule.TAG, "modal miniWindow end drag dx=" + cdx + " dy=" + cdy
                + " target=" + b);
    }

    /**
     * 创建并显示独立 ModalHost。
     * 窗口层级：WindowManager(独立全屏 type 2017 窗口)
     *            └─ ModalHost FrameLayout（全屏透明，可点击空白退出，承载 miniBar helper 分发）
     *                 └─ modalSession.modalHostFrameLayer (FrameLayout, MATCH_PARENT, 透明，为 transitionAlpha 预留)
     *                      ├─ ModalNotificationRow
     *                      ├─ miniBar
     *                      └─ mMenuSlot → 原生 mMenuContainer
     * 只允许存在一个 host：重复调用返回现有实例；destroy 时 modalSession.modalHost 置 null 后可再次创建。
     * 模态已经彻底从 NotificationOverlayView 的 View 树移除：WindowManager 添加失败也不再把
     * ModalHost addView 到通知列表，而是返回 null 让调用方清理并保持通知列表原状。
     */
    private ModalWindowViewPort modalPort() {
        return modalSession.modalHost instanceof ModalWindowHostView
                ? ((ModalWindowHostView) modalSession.modalHost).modalPort : null;
    }

    private FrameLayout showModalHost(Context ctx) {
        if (modalSession.modalHost != null) {
            updateModalHostGeometry();
            return modalSession.modalHost;
        }
        ModalWindowHostView host = new ModalWindowHostView(ctx);
        host.setClipChildren(false);
        host.setClickable(true);
        host.setFocusable(true);
        host.setOnClickListener(v -> {
            if (modalSession.modalHost == v && !modalSession.modalHostExiting && !modalSession.miniWindowMorphActive) exitManageModeAnimated(true);
        });
        // 用户实测后要求新模态「先不要做遮罩」：不创建、不 addView 任何 scrim/遮罩；
        // modalSession.modalHostScrim 保持 null（animateModalHostScrim 直接 no-op），host/frameLayer 全透明。
        FrameLayout frameLayer = host.contentLayer;
        modalSession.modalHost = host;
        modalSession.modalHostScrim = null;
        modalSession.modalHostFrameLayer = frameLayer;
        modalSession.modalHostExiting = false;
        modalSession.miniWindowRefreshAfterExit = false;
        modalSession.modalHostWindowManager = null;
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) throw new IllegalStateException("WindowManager unavailable");
            wm.addView(host, newModalWindowLayoutParams());
            modalSession.modalHostWindowManager = wm;
        } catch (Throwable t) {
            modalSession.modalHostWindowManager = null;
            if (host instanceof ModalWindowHostView) {
            ((ModalWindowHostView) host).cancelPendingWindowFocusEnter();
            ((ModalWindowHostView) host).modalRow = null;
            ((ModalWindowHostView) host).miniWindowBar = null;
            ((ModalWindowHostView) host).modalPort = null;
            ((ModalWindowHostView) host).menuSlot = null;
        }
        modalSession.modalHost = null;
            modalSession.modalHostScrim = null;
            modalSession.modalHostFrameLayer = null;
            modalSession.modalHostExiting = false;
            Log.w(MergeShadeModule.TAG, "modalSession.modalHost window add failed, aborted", t);
            return null;
        }
        return host;
    }

    /** host 级遮罩 alpha 动画：进入用 enter(-2,0.75,0.3)，退出按 mode 用 exit(-2,0.9,0.3)/quickExit(-2,0.95,0.05)。 */
    private void animateModalHostScrim(boolean visible, boolean quick) {
        final View scrim = modalSession.modalHostScrim;
        if (scrim == null) return;
        if (modalSession.modalHostScrimAnim != null) {
            ValueAnimator old = modalSession.modalHostScrimAnim;
            modalSession.modalHostScrimAnim = null;
            old.removeAllUpdateListeners();
            old.removeAllListeners();
            if (old.isStarted() || old.isRunning()) old.cancel();
        }
        final float from = scrim.getAlpha();
        final float to = visible ? 1f : 0f;
        if (from == to && !visible) return;
        MiuixSpringEase.Spring ease = visible
                ? MiuixSpringEase.enter(Math.abs(to - from), MiuixSpringEase.MIN_VISIBLE_ALPHA)
                : (quick ? MiuixSpringEase.quickExit(Math.abs(to - from), MiuixSpringEase.MIN_VISIBLE_ALPHA)
                : MiuixSpringEase.exit(Math.abs(to - from), MiuixSpringEase.MIN_VISIBLE_ALPHA));
        ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(ease.durationMs());
        va.setInterpolator(ease);
        va.addUpdateListener(a -> {
            if (modalSession.modalHostScrim != scrim) return;
            float f = (float) a.getAnimatedValue();
            float v = from + (to - from) * f;
            if (v < 0f) v = 0f; else if (v > 1f) v = 1f;
            scrim.setAlpha(v);
        });
        va.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (modalSession.modalHostScrim == scrim && !visible) scrim.setAlpha(0f);
            }
        });
        modalSession.modalHostScrimAnim = va;
        va.start();
    }

    /**
     * 同步 ModalHost 几何/IME：
     *  - host 始终 MATCH_PARENT 覆盖 NotificationOverlayView（通知列/左侧面板）；本 View 尺寸变化（横竖屏）
     *    时 host/scrim/frameLayer 自动跟随，onSizeChanged/onLayout 会再次调用本方法。
     *  - IME 高度 = 窗口可见区底边与 overlay 底边之差；host 设 paddingBottom=ime，使 host 的交互/遮罩区域
     *    不被键盘覆盖（MATCH_PARENT 的 scrim/frameLayer 在 padding 内布局），row/menu 锚点在顶部不受影响。
     *  - row 的 left/top 从当前源行(INVISIBLE 但仍在 list 中布局)相对 overlay 的坐标重新计算；miniBar 跟随
     *    卡片区域水平居中与最终底边。menu 在 frameLayer 中 CENTER_HORIZONTAL 自然居中，无需 cardLeft hack。
     */
    private void updateModalHostGeometry() {
        final FrameLayout host = modalSession.modalHost;
        if (host == null || modalSession.modalHostExiting) return;
        int[] loc = new int[2];
        getLocationInWindow(loc);
        int imeInset = 0;
        try {
            Rect visible = new Rect();
            getWindowVisibleDisplayFrame(visible);
            imeInset = Math.max(0, loc[1] + getHeight() - visible.bottom);
            if (imeInset > getHeight()) imeInset = 0;
        } catch (Throwable ignored) {
        }
        if (host.getPaddingBottom() != imeInset) {
            host.setPadding(0, 0, 0, imeInset);
        }
        ModalWindowHostView windowHost = modalSession.modalHost instanceof ModalWindowHostView
                ? (ModalWindowHostView) modalSession.modalHost : null;
        View row = windowHost != null && windowHost.modalRow != null ? windowHost.modalRow
                : (modalPort() != null ? modalPort().getModalRow() : null);
        View source = modalSession.managedSourceRow;
        int rowLeft = 0;
        int rowTop = 0;
        int rowW = modalSession.modalHostCardW;
        if (row != null && row.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams rlp = (FrameLayout.LayoutParams) row.getLayoutParams();
            if (source != null && source.getWidth() > 0) {
                // Use the unscaled list-slot position captured before the press
                // scale was applied. getLocationOnScreen() during the press
                // returns the scaled view's shifted left edge, which used to
                // move the modal to the right on its first frame.
                rowLeft = modalSession.managedBaseRowLeft;
                rowTop = modalSession.managedBaseRowTop;
                rowW = source.getWidth();
            } else {
                rowLeft = rlp.leftMargin;
                rowTop = rlp.topMargin;
                rowW = rlp.width > 0 ? rlp.width : modalSession.modalHostCardW;
            }
            boolean ch = false;
            if (rlp.leftMargin != rowLeft) { rlp.leftMargin = rowLeft; ch = true; }
            if (rlp.topMargin != rowTop) { rlp.topMargin = rowTop; ch = true; }
            // 宽度跟随列/卡片；高度动画/目标高度保持当前值，下一阶段再按新宽度重测展开高度。
            if (rowW > 0 && rlp.width != rowW) { rlp.width = rowW; ch = true; }
            if (ch) row.requestLayout();
        }
        // 新模态的 bar 是 ModalNotificationRow 的子 view（in-row，靠 onLayout 里的 Y 公式定位）；
        // 旧 ModalHost 的 bar 才是外置在 layer 里。之前只比较 managedRow（新模态里为 null），
        // 导致这段“外置 bar”的 topMargin/leftMargin 计算把 in-row bar 的 topMargin 也改了 → bar 掉出卡片。
        if (modalSession.managedMiniBar != null && !(modalSession.managedMiniBar.getParent() instanceof ModalNotificationRow)
                && modalSession.managedMiniBar.getParent() != row
                && modalSession.managedMiniBar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) modalSession.managedMiniBar.getLayoutParams();
            int barW = blp.width > 0 ? blp.width : dp(60);
            int barH = blp.height > 0 ? blp.height : Math.max(1, Math.round(dpF(3.5f)));
            int newLeft = rowLeft + (rowW - barW) / 2;
            int newTop = Math.round(rowTop + modalSession.modalHostLayerH + modalSession.modalHostMiniExtraH - dpF(7.5f) - barH);
            if (blp.leftMargin != newLeft || blp.topMargin != newTop) {
                blp.leftMargin = newLeft;
                blp.topMargin = newTop;
                modalSession.managedMiniBar.requestLayout();
            }
        }
    }

    /** 屏幕尺寸/方向变化时同步 host/row/menu/miniBar 几何。 */
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (modalSession.modalHost != null) updateModalHostGeometry();
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (modalSession.modalHost != null && !modalSession.modalHostExiting) updateModalHostGeometry();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (modalSession.miniWindowMorphActive) return;
        if (newConfig != null && newConfig.orientation != modalSession.modalHostOrientation) {
            if (modalSession.modalHost != null) {
                Log.i(MergeShadeModule.TAG, "modal orientation changed "
                        + modalSession.modalHostOrientation + "->" + newConfig.orientation + ", exit immediately");
                // 用户要求：模态期间屏幕旋转，直接退出模态显示通知列表，不播过渡动画。
                exitModalHostModeImmediate(true);
            }

        }
    }

    private void startModalEnterRootFade(final ModalWindowHostView host) {
        if (modalSession.modalHost != host) return;
        if (modalSession.rootFadeAnim != null) modalSession.rootFadeAnim.cancel();
        root.setVisibility(View.VISIBLE);
        root.setAlpha(1f);
        ValueAnimator fadeOut = ValueAnimator.ofFloat(0f, 1f);
        fadeOut.setDuration(150);
        fadeOut.setInterpolator(new DecelerateInterpolator(1.2f));
        fadeOut.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            if (modalSession.modalHost != host) return;
            root.setAlpha(1f - f);
        });
        fadeOut.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (modalSession.modalHost == host && !modalSession.modalHostExiting) {
                    root.setVisibility(View.INVISIBLE);
                    root.setAlpha(0f);
                }
            }
        });
        modalSession.rootFadeAnim = fadeOut;
        fadeOut.start();
    }

    private void startModalEnterAfterFocus(final ModalWindowHostView host,
            final ModalWindowViewPort port, final View sourceRow, final int enterTargetHeight,
            final float nativeTargetTy, final boolean enterAnimateContent) {
        final boolean[] started = {false};
        final Runnable begin = new Runnable() {
            @Override public void run() {
                if (started[0]) return;
                if (modalSession.modalHost != host || modalSession.modalHostExiting) return;
                started[0] = true;
                Log.i(MergeShadeModule.TAG, "modal enter focus-gated; arming surface sync");
                runModalEnterTransition(host, port, sourceRow, enterTargetHeight,
                        nativeTargetTy, enterAnimateContent);
            }
        };
        host.afterWindowFocus(begin);
        // The native path is focus-gated. Keep a bounded fallback so a window
        // that is denied focus cannot leave the modal permanently un-animated.
        host.postDelayed(begin, 350);
    }

    /**
     * Native ModalWindowView waits for its first window focus and then uses a
     * SurfaceSyncGroup for both the source row and the modal row. The sync
     * callback is the single handoff point: hide the source row, then start
     * the modal row animation from the captured pressed scale.
     */
    private void runModalEnterTransition(final ModalWindowHostView host,
            final ModalWindowViewPort port, final View sourceRow, final int enterTargetHeight,
            final float nativeTargetTy, final boolean enterAnimateContent) {
        if (!port.hasEnterBlurRatioStarted()) {
            try {
                MiGlassCardPort.applyModalWindowBlur(host);
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "modal enter blur setup failed", t);
            }
            port.startEnterBlurRatioAnimation();
        }
        final boolean[] completed = {false};
        final Runnable complete = new Runnable() {
            @Override public void run() {
                if (completed[0] || modalSession.modalHost != host || modalSession.modalHostExiting) return;
                completed[0] = true;
                Log.i(MergeShadeModule.TAG, "modal enter sync complete; hiding source and starting animation");
                NotificationStackHostPort.setModalSourceHidden(sourceRow, true);
                sourceRow.setVisibility(View.INVISIBLE);
                sourceRow.setScaleX(1f);
                sourceRow.setScaleY(1f);
                try {
                    host.startEnterModalAnimation(enterTargetHeight, nativeTargetTy, enterAnimateContent);
                } catch (Throwable t) {
                    Log.w(MergeShadeModule.TAG, "modal enter animation failed", t);
                }
                startModalEnterRootFade(host);
            }
        };
        try {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                android.window.SurfaceSyncGroup group =
                        new android.window.SurfaceSyncGroup("modal_shade_sync_group");
                java.lang.reflect.Method callback = android.window.SurfaceSyncGroup.class
                        .getMethod("addSyncCompleteCallback", java.util.concurrent.Executor.class, Runnable.class);
                callback.invoke(group, getContext().getMainExecutor(), complete);
                android.view.AttachedSurfaceControl sourceControl = sourceRow.getRootSurfaceControl();
                if (sourceControl != null) group.add(sourceControl, () -> { });
                ModalNotificationRow modalRow = port.getModalRow();
                android.view.AttachedSurfaceControl modalControl =
                        modalRow != null ? modalRow.getRootSurfaceControl() : null;
                if (modalControl != null) group.add(modalControl, () -> { });
                group.markSyncReady();
                host.postDelayed(complete, 350);
                return;
            }
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "modal SurfaceSyncGroup unavailable; using local handoff", t);
        }
        complete.run();
    }

    private void enterModalHostMode(final View sourceRow, final DataStore.Item item,
                                    final ModalNotificationRow row, final boolean autoKeyboard) {
        // Module-side MergeShadeGlassFrame trace disabled for native-modal comparison.
        // 每次进入新模态默认普通退出 OTHER（收缩+位移）；菜单点击才会临时改为 MORE/DISABLE/FOLD。
        modalSession.managedExitMode = "OTHER";
        modalSession.afterModalExitAction = null;
        modalSession.modalGestureDownInjected = false;
        modalSession.modalHostOrientation = getResources().getConfiguration().orientation;
        final Context ctx = getContext();
        final float pressedScale = Math.max(0.88f, Math.min(1f, sourceRow.getScaleX()));
        sourceRow.animate().cancel();
        sourceRow.setScaleX(1f);
        sourceRow.setScaleY(1f);
        row.animate().cancel();
        row.setScaleX(1f);
        row.setScaleY(1f);
        // 独立窗口使用屏幕绝对坐标。
        int[] rl = new int[2];
        sourceRow.getLocationOnScreen(rl);
        // 计算几何时临时按 scale=1 取未变换位置；视觉上先把源卡片恢复成长按后的按压 scale，
        // 等新窗口首帧真正画出来之后再隐藏它，避免“源先消失、模态窗口还没显示”的空白帧。
        sourceRow.setScaleX(pressedScale);
        sourceRow.setScaleY(pressedScale);
        // 用户明确：模态卡片宽度保持源通知列宽，不按原生 notification_panel_width 改宽。
        final int w = sourceRow.getWidth();
        if (w <= 0) return;
        row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int h = row.getMeasuredHeight();
        if (h <= 0) return;
        // 可回复通知进入新模态时直接展开回复区（对应旧路径的 reply RowAction.apply(true)）。
        // 必须在量折叠高 h 之后执行；后续原生 ModalWindowViewPort 的整段高度/菜单/进场
        // 动画才能以展开后的高度为终值，不再依赖旧 ManageLayer 的 layerH/IME 逻辑。
        RowAction modalReplyAction = hasFreeFormReply(item) ? rowActions.get(row) : null;
        int replyGrow = 0;
        if (modalReplyAction != null && !modalReplyAction.expanded) {
            modalReplyAction.apply(true);
            row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int mh = row.getMeasuredHeight();
            if (mh > h) replyGrow = mh - h;
        }
        busyRows = 0;
        modalSession.managedSourceRow = sourceRow;
        modalSession.managedOriginParent = null;
        modalSession.managedOriginIndex = -1;
        modalSession.managedOriginLp = null;
        modalSession.managedOriginTouch = null;
        modalSession.managedOriginClickable = false;
        modalSession.managedOriginFocusable = false;
        row.setOnTouchListener(null);
        row.setClickable(false);
        row.setFocusable(false);
        row.setPivotX(w / 2f);
        row.setPivotY(h / 2f);
        row.setScaleX(pressedScale);
        row.setScaleY(pressedScale);
        row.setTranslationX(0f);
        row.setTranslationY(0f);
        row.setAlpha(1f);

        // 原生模板展开预测量：先切 expanded 量高度，再切回 contracted 作为进场起点（旧路径相同）。
        int layerH = h;
        int textGrow = 0;
        ModalContentView cv = row.getPrivateLayout();
        modalSession.managedBodyContentView = null;
        if (cv != null && cv.getExpandedChild() != null) {
            try {
                cv.setIsContentExpandable(true);
                cv.setExpandedSelected(true);
                cv.selectLayout(false, true);
                row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                int mh = row.getMeasuredHeight();
                if (mh > h) {
                    textGrow = mh - h;
                    modalSession.managedBodyContentView = cv;
                    cv.setExpandedSelected(false);
                    cv.selectLayout(false, true);
                } else {
                    cv.setExpandedSelected(false);
                    cv.setIsContentExpandable(false);
                    cv.selectLayout(false, true);
                }
            } catch (Throwable ignored) {
            }
        }
        if (modalReplyAction != null) textGrow = replyGrow;
        layerH += textGrow;
        final boolean canSmallWindow = DataStore.canOpenInSmallWindow(item);
        final int miniExtraH = canSmallWindow ? Math.max(1, Math.round(dpF(3.5f))) : 0;
        final int cardTop = rl[1];
        final int cardLeft = rl[0];
        final float targetScale = 1.0f;
        modalSession.managedLiftPx = dpF(34f);
        modalSession.managedBaseRowTop = cardTop;
        modalSession.managedBaseRowLeft = cardLeft;
        modalSession.managedCollapsedHeight = h;
        modalSession.managedExpandedHeight = layerH;
        modalSession.managedBasePillsTop = 0;
        modalSession.managedImeShift = 0;
        modalSession.managedItem = item;
        modalSession.managedDiscardRow = false;
        modalSession.managingPending = false;
        modalSession.modalHostExiting = false;

        // ModalHost：独立窗口，使用屏幕坐标。
        modalSession.modalHostCardW = w;
        modalSession.modalHostLayerH = layerH;
        modalSession.modalHostMiniExtraH = miniExtraH;
        // 第1项：高度目标用 row.getIntrinsicHeight()；实际高度走 setActualHeight（MODAL_ROW_ACTUAL_HEIGHT）。
        row.setCollapsedHeight(h);
        row.setExpandedHeight(layerH + miniExtraH);
        int initialActualHeight = textGrow > 0 ? h + miniExtraH : layerH + miniExtraH;
        row.setActualHeight(initialActualHeight);
        final ModalWindowHostView host = (ModalWindowHostView) showModalHost(ctx);
        if (host == null) {
            // 窗口创建失败时不再回退到通知列表层：把源行恢复原状，保持列表可见。
            try {
                NotificationStackHostPort.setModalSourceHidden(sourceRow, false);
                sourceRow.setVisibility(View.VISIBLE);
                sourceRow.setScaleX(1f);
                sourceRow.setScaleY(1f);
            } catch (Throwable ignored) {
            }
            busyRows = 0;
            modalSession.managedSourceRow = null;
            modalSession.managedItem = null;
            modalSession.managedBodyContentView = null;
            modalSession.managedMiniBar = null;
            modalSession.modalHostCardW = 0;
            modalSession.modalHostLayerH = 0;
            modalSession.modalHostMiniExtraH = 0;
            resetManagedGeometry();
            Log.w(MergeShadeModule.TAG, "modalSession.modalHost enter aborted: window add failed pkg=" + item.pkg);
            return;
        }
        final int hostCardLeft = cardLeft;
        final int hostCardTop = cardTop;
        final FrameLayout frameLayer = modalSession.modalHostFrameLayer;
        if (frameLayer == null) throw new IllegalStateException("modalSession.modalHost frameLayer missing");

        // 原生 applyModalContainerBlur + ModalWindowManager.setBlurRatio 的窗口级玻璃环境。
        // 这是独立窗口自己的 backdrop；NotificationShade 被排除，避免二次模糊变暗。
        // 用 row 是否实际装上玻璃（nativeState 或无 nativeState 的 fresh fallback）决定
        // 是否设置 ModalHost 的窗口 blur/shade；不再只看 nativeState。
        if (row.hasGlassBackground()) {
            MiGlassCardPort.addModalWindowShade(host, frameLayer);
            MiGlassCardPort.setModalWindowBlurRatio(frameLayer, 0f, true);
            // 窗口模糊统一在 attach 后的首帧 OnPreDraw、startEnter 之前设置一次。
        }

        try {

        // 高度由 row.setActualHeight → ModalContentView.onMeasure(mActualHeight) 决定，LayoutParams 高度用 WRAP_CONTENT。
        // 首帧就固定为折叠后起始高度，避免 WRAP_CONTENT 第一轮测量先取 expanded 自然高度（下缘闪到目标高度）。
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(w, initialActualHeight);
        rlp.leftMargin = hostCardLeft;
        rlp.topMargin = hostCardTop;
        frameLayer.addView(row, rlp);
        ((ModalWindowHostView) host).modalRow = (ModalNotificationRow) row;

        // 阶段 1：直接 inflate 原生 heads_up_mini_window_bar（R.id.mini_window_bar / mini_window_icon），
        // 使用原生尺寸与 translationY 公式；颜色按用户要求覆盖为固定玻璃色，可见性仍由 canSmallWindow 决定。
        View bar = null;
        if (canSmallWindow) {
            bar = attachNativeMiniWindowBar(ctx, (ModalNotificationRow) row, item);
        }
        modalSession.managedMiniBar = bar;
        ((ModalWindowHostView) host).miniWindowBar = bar;

        // 其余通知元素淡出（保留 root/list 隐藏；token 用 modalSession.modalHost，不触碰旧 manageLayer）。

        // 挂 ModalWindowViewPort（外框层作为其 layer/menu slot 父容器），再按真实条件建原生菜单。
        host.ensureMenuSlot();
        ModalWindowViewPort port = ModalWindowViewPort.attach(frameLayer, host.menuSlot, row, bar, sourceRow);
        host.modalPort = port;
        host.menuSlot = port.getMenuSlot();
        if (hasFreeFormReply(item)) startManagedImeTracking();
        host.setMiniWindowLaunchHandler((launchedItem, reason, velocity) ->
                onModalMiniWindowLaunchRequested(port, launchedItem, reason, velocity));
        host.setupModalMenu(item, newModalMenuHandler(item));
        // Native ModalWindowManager.show applies the modal-container blur before
        // starting its 300ms blur-ratio animator. Our window becomes attached
        // only after the traversal, so set up blur in the queued post (which
        // runs from View.dispatchAttachedToWindow) and only then start ratio 0->1.
        host.post(() -> {
            if (modalSession.modalHost != host || modalSession.modalHostExiting) return;
            try {
                MiGlassCardPort.applyModalWindowBlur(host);
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "modal enter blur setup failed", t);
            }
            port.startEnterBlurRatioAnimation();
        });
        // 第1项：进入 targetTranslationY 切原生 ModalWindowView.startEnterModalAnimation 公式：
        // translationY - max(collapsedHeight/2, intrinsicHeight + translationY - mMaxModalBottom)。
        float nativeTargetTy = computeModalTargetTranslationY(ctx, rl[1], h, layerH + miniExtraH);
        Log.i(MergeShadeModule.TAG, "modalSession.modalHost enter geom: rl1=" + rl[1]
                + " collapsedH=" + h + " layerH=" + layerH + " miniExtraH=" + miniExtraH
                + " textGrow=" + textGrow + " nativeTargetTy=" + nativeTargetTy
                + " screenH=" + getResources().getDisplayMetrics().heightPixels);
        modalSession.managedExitMode = "OTHER";
        // 可回复通知的 ModalContentView 只有自绘 contracted child（没有 expanded child）；
        // 如果传 true，ModalContentView 会按原生 expanded 路径切换把唯一 child 隐藏。
        // 与原生 ModalWindowView 一致：startEnterModalAnimation 不能紧跟 addView 同步调。
        // native 用 SurfaceSyncGroup.add(rootSurfaceControl, runnable)，等首帧窗口 attach+layout
        // 之后再开始（ExpandableNotificationRow 的 selectLayout(true) 才读得到两端真实几何）。
        // 同步调时 mAttachInfo == null → View.getLocationOnScreen() 直接返回 (0,0)（framework
        // transformFromViewToWindowSpace 的早退分支）→ TransformState 起点全 0 → 展开没有图标动画。
        // 方案 B：整体推迟到首帧 OnPreDraw（此时已 attach、已 layout，getLocationOnScreen 有效）。
        final int enterTargetHeight = layerH + miniExtraH;
        final boolean enterAnimateContent = textGrow > 0 && cv != null && cv.getExpandedChild() != null;
        startModalEnterAfterFocus(host, port, sourceRow, enterTargetHeight, nativeTargetTy,
                enterAnimateContent);
        animateModalHostScrim(true, false);
        updateModalHostGeometry();
        if (autoKeyboard) {
            final View replyWrap = modalReplyAction != null
                    ? modalReplyAction.wrap
                    : (row.findViewWithTag("reply_input") != null ? row : null);
            if (replyWrap != null) {
                host.postDelayed(() -> {
                    if (modalSession.modalHost == host) showReplyKeyboard(replyWrap);
                }, 180);
            }
        }
        } catch (Throwable t) {
            // 添加窗口之后任何异常都要把独立窗口连同 port/dialog/菜单清掉，否则会留下
            // 全屏可拦截触摸的透明层。源行恢复为正常列表卡。
            Log.w(MergeShadeModule.TAG, "modalSession.modalHost enter failed pkg=" + item.pkg, t);
            try {
                NotificationStackHostPort.setModalSourceHidden(sourceRow, false);
                sourceRow.setVisibility(View.VISIBLE);
                sourceRow.setScaleX(1f);
                sourceRow.setScaleY(1f);
            } catch (Throwable ignored) {
            }
            try {
                if (modalSession.modalHost == host) hideModalHost(host, false);
            } catch (Throwable ignored2) {
                Log.w(MergeShadeModule.TAG, "modalSession.modalHost failed-entry cleanup failed", ignored2);
            }
        }
    }

    /**
     * 阶段 1：原生 heads_up_mini_window_bar 的 <merge> 布局直接 inflate 进 ModalNotificationRow。
     * 模态初始用原生 glass 色 #33FFFFFF / 2dp 圆角；开始拉升后由 applyModalMiniBarColor
     * 按 day/night 的 mini_window_bar_color 切换（#33000000 / #33FFFFFF）；
     * bar 的 translationY 沿用原生公式（setActualHeight → actualHeight - marginBottom - barHeight）。
     */
    private View attachNativeMiniWindowBar(Context ctx, ModalNotificationRow row, DataStore.Item item) {
        try {
            Context sysui = ctx.createPackageContext("com.android.systemui",
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            Resources res = sysui.getResources();
            int layoutId = res.getIdentifier("heads_up_mini_window_bar",
                    "layout", "com.android.systemui");
            if (layoutId == 0) {
                Log.w(MergeShadeModule.TAG, "native mini window bar layout missing");
                return null;
            }
            // 关键：<merge> 的 LayoutParams 由 root.getContext() 生成。直接传到 row 时，
            // row 的 Context 是 MergeShade，系统 UI 布局里的 @dimen 数字 ID 会按 MergeShade
            // 自己的资源表解析（此前 60dp×3.5dp 被解析成 52×31px）。所以先用 SystemUI Context
            // 建临时容器 inflate，再把带着已解析像素尺寸的 LayoutParams 的子 View 移入 row。
            FrameLayout inflatedRoot = new FrameLayout(sysui);
            LayoutInflater.from(sysui).inflate(layoutId, inflatedRoot, true);
            int barId = res.getIdentifier("mini_window_bar", "id", "com.android.systemui");
            int iconId = res.getIdentifier("mini_window_icon", "id", "com.android.systemui");
            View bar = inflatedRoot.findViewById(barId);
            ImageView icon = inflatedRoot.findViewById(iconId);
            if (bar == null) return null;
            int rowWidth = row.getLayoutParams() != null
                    ? row.getLayoutParams().width : row.getWidth();
            while (inflatedRoot.getChildCount() > 0) {
                View child = inflatedRoot.getChildAt(0);
                inflatedRoot.removeViewAt(0);
                ViewGroup.LayoutParams src = child.getLayoutParams();
                // 原布局是 TOP|CENTER_HORIZONTAL。实测在该 FrameLayout 子类里 CENTER_HORIZONTAL
                // 被排到了右边（x=rowWidth-childWidth），这里改用等效的 TOP|START + 精确 leftMargin，
                // 保证 bar/icon 都在 row 水平居中（旧自绘条也是这个中心位置）。
                FrameLayout.LayoutParams dst = new FrameLayout.LayoutParams(
                        src != null ? src.width : ViewGroup.LayoutParams.WRAP_CONTENT,
                        src != null ? src.height : ViewGroup.LayoutParams.WRAP_CONTENT);
                dst.gravity = Gravity.TOP | Gravity.LEFT;
                if (rowWidth > 0 && dst.width > 0) {
                    dst.leftMargin = Math.max(0, (rowWidth - dst.width) / 2);
                }
                row.addView(child, dst);
            }

            GradientDrawable barBg = new GradientDrawable();
            barBg.setShape(GradientDrawable.RECTANGLE);
            barBg.setCornerRadius(dpF(2f));
            barBg.setColor(0x33FFFFFF);
            bar.setBackground(barBg);

            int marginId = res.getIdentifier("mini_window_bar_marginBottom",
                    "dimen", "com.android.systemui");
            int marginBottom = marginId != 0 ? res.getDimensionPixelSize(marginId)
                    : Math.round(dpF(7.5f));
            row.setNativeMiniBarView(bar, marginBottom);

            if (icon != null) {
                Drawable appIcon = item != null ? item.icon : null;
                if (appIcon != null && appIcon.getConstantState() != null) {
                    appIcon = appIcon.getConstantState().newDrawable().mutate();
                }
                icon.setImageDrawable(appIcon);
                icon.setVisibility(View.GONE);
                icon.setAlpha(0f);
                row.setNativeMiniWindowIcon(icon);
            }
            bar.setVisibility(View.VISIBLE);
            bar.setAlpha(0f);
            return bar;
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "attach native mini window bar failed", t);
            return null;
        }
    }

    /**
     * 原生 ExpandableNotificationRowInjector.updateMiniBarColor 的三个可见状态：
     *  - 模态里：R.color.mini_window_bar_color_glass = #33ffffff（固定值）；
     *  - 开始拉升后：R.color.mini_window_bar_color，日间 #33000000 / 夜间 #33ffffff；
     *  - gamemode/transparent 等其它状态不在本绘制区域出现，不应用。
     */
    private void applyModalMiniBarColor(boolean dragStarted) {
        View bar = modalSession.managedMiniBar;
        if (bar == null) return;
        Drawable bg = bar.getBackground();
        if (!(bg instanceof GradientDrawable)) return;
        int color;
        if (!dragStarted) {
            color = 0x33FFFFFF; // mini_window_bar_color_glass
        } else {
            boolean night = (getContext().getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            color = night ? 0x33FFFFFF : 0x33000000; // mini_window_bar_color
        }
        ((GradientDrawable) bg).setColor(color);
    }

    /**
     * ModalHost 路径的动画退出：root/list 淡入 + port.exitModal(FOCUS/DISABLE/FOLD/MORE)；
     * 不触碰 manageLayer/manageExiting，不会触发旧 finishManageExit 或旧 shrink/grow 动画。
     */
    private void exitModalHostModeAnimated(final boolean requestRefresh) {
        if (modalSession.miniWindowMorphActive) return;
        final FrameLayout host = modalSession.modalHost;
        if (host == null || modalSession.modalHostExiting) return;
        modalSession.modalHostExiting = true;
        hideModalReplyKeyboardIfAny();
        stopManagedImeTracking();
        String exitMode = modalSession.managedExitMode == null ? "OTHER" : modalSession.managedExitMode;
        if ("DISABLE".equals(exitMode)) {
            // 用户要求：模态动画结束、通知列表重新露出前，被禁用的通知已经消失。
            // 列表源行改 GONE（不是只 INVISIBLE 留空位），并在随后刷新时跳过对它播
            // 外部删除/补位动画；效果等同于列表直接以最终内容出现。
            if (modalSession.managedSourceRow != null) modalSession.managedSourceRow.setVisibility(View.GONE);
        }
        // 第2项：原生只有 OTHER（位移退出）才会改变内容布局；FOCUS/DISABLE/FOLD/MORE 只做 transitionAlpha 淡出。
        if (modalSession.managedBodyContentView != null && "OTHER".equals(exitMode)) {
            modalSession.managedBodyContentView.setExpandedSelected(false);
            modalSession.managedBodyContentView.selectLayout(true, true);
        }
        if (modalSession.rootFadeAnim != null) {
            modalSession.rootFadeAnim.cancel();
            modalSession.rootFadeAnim = null;
        }
        root.setVisibility(View.VISIBLE);
        root.setAlpha(0f);
        ValueAnimator fadeIn = ValueAnimator.ofFloat(0f, 1f);
        fadeIn.setDuration(180);
        fadeIn.setInterpolator(new DecelerateInterpolator(1.4f));
        fadeIn.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            if (modalSession.modalHost != host) return;
            root.setAlpha(f);
        });
        fadeIn.start();
        modalSession.rootFadeAnim = fadeIn;
        FrameLayout.LayoutParams erlp = null;
        if (modalPort() != null) {
            View exitingRow = modalPort().getModalRow();
            if (exitingRow != null && exitingRow.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                erlp = (FrameLayout.LayoutParams) exitingRow.getLayoutParams();
            }
        }
        final int targetH = modalSession.managedCollapsedHeight > 0 ? modalSession.managedCollapsedHeight
                : (erlp != null ? erlp.height : 0);
        if (modalPort() == null) {
            hideModalHost(host, requestRefresh);
            return;
        }
        animateModalHostScrim(false, "MORE".equals(exitMode));
        // 原生 ModalWindowView.10.onUpdate 的 OTHER 分支：退场位移离目标 <0.5px 时提前
        // 恢复源行；原生 modalRow 与源行结构相同，叠在同一位置看不出来。本工程源行是
        // holder、模态行是 ModalNotificationRow，两层轮廓并不完全相同，所以恢复源行时
        // 还要让独立窗口内容在同一帧透明（WM LP alpha=0 + View alpha=0），再等一帧移除
        // 窗口：否则要么最后一帧露两张重叠，要么窗口先没了闪空槽。
        // DISABLE 必须在模态消失前保持源行 GONE，不能走这个提前恢复。
        final Runnable revealSourceBeforeComplete = "DISABLE".equals(exitMode) ? null : () -> {
            if (modalSession.managedSourceRow != null) {
                NotificationStackHostPort.setModalSourceHidden(modalSession.managedSourceRow, false);
                modalSession.managedSourceRow.setVisibility(View.VISIBLE);
            }
            host.setAlpha(0f);
            try {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) host.getLayoutParams();
                lp.alpha = 0f;
                WindowManager wm = modalSession.modalHostWindowManager;
                if (wm != null) wm.updateViewLayout(host, lp);
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "modal host alpha0 handoff failed", t);
            }
        };
        ((ModalWindowHostView) host).exitModal(exitMode, 0f, targetH, new Runnable() {
            @Override
            public void run() {
                if ("DISABLE".equals(exitMode)) {
                    hideModalHost(host, requestRefresh);
                    return;
                }
                // 等一帧让底层列表真正画出源行（窗口内容已经在 beforeComplete 透明）；
                // 下一帧再销毁独立窗口，窗口旧缓冲不会再和源行重叠。
                host.postOnAnimation(() -> {
                    if (modalSession.modalHost == host) hideModalHost(host, requestRefresh);
                });
            }
        }, revealSourceBeforeComplete);

    }

    /**
     * 阶段 3：miniBar 达到 DISTANCE/SPEED 阈值后的宿主处理。
     *
     * 顺序对应原生 onStartMiniWindowExpandAnimation + startEnterAndLaunchMiniWindow：
     * 隐藏菜单 → 真实启动（ActivityOptions + PendingIntent）→ 从当前拉伸状态 DOWNPULL 退场 →
     * 收起控制中心 → 延迟清除通知。阶段 3 不创建远程窗口动画，300ms 后直接清通知。
     *
     * 返回 true 表示本次手势已经被接管；false 则调用方继续按原 spring 回弹。
     */
    private boolean onModalMiniWindowLaunchRequested(ModalWindowViewPort port, DataStore.Item item,
            int reason, float velocity) {
        if (port == null || port != modalPort() || modalSession.modalHost == null || modalSession.modalHostExiting
                || modalSession.miniWindowMorphActive || item == null || item != modalSession.managedItem) {
            return false;
        }
        Log.i(MergeShadeModule.TAG, "modal miniWindow launch begin reason="
                + (reason == MiniWindowRowTouchHelperPort.REASON_SPEED ? "SPEED" : "DISTANCE")
                + " velocity=" + velocity + " pkg=" + item.pkg);
        port.hideMenuForMiniWindowLaunch();
        DataStore.MiniWindowLaunch prepared = DataStore.prepareMiniWindowLaunch(item);
        MiniWindowRowTouchHelperPort.LaunchSnapshot snapshot =
                prepared == null ? null : port.snapshotMiniWindowLaunch();
        if (prepared == null || snapshot == null || prepared.targetBounds == null
                || prepared.targetBounds.width() <= 0 || prepared.targetBounds.height() <= 0) {
            Log.w(MergeShadeModule.TAG, "modal miniWindow morph prepare unavailable; stage3 fallback");
            return fallbackStage3MiniWindowLaunch(port, item);
        }
        // 默认位置：不把原生默认的右侧 x 当作终点，而是让目标矩形与小窗条的中心保持在
        // 模态通知的横向中心线上。这样形变过程中 miniBar 没有横向位移。
        int modalCenterX = Math.round((snapshot.left + snapshot.right) / 2f);
        int nativeCenterX = (prepared.targetBounds.left + prepared.targetBounds.right) / 2;
        int defaultDx = modalCenterX - nativeCenterX;
        if (defaultDx != 0) {
            prepared.offsetTarget(defaultDx, 0);
            Log.i(MergeShadeModule.TAG, "modal miniWindow default horizontal center="
                    + modalCenterX + " dx=" + defaultDx
                    + " bounds=" + prepared.targetBounds);
        }
        return startMiniWindowMorph(port, item, snapshot, prepared);
    }

    /** 形变所需的启动参数/冻结快照不可用时的阶段 3 路径（仍保留原有启动与 DOWNPULL 收尾）。 */
    private boolean fallbackStage3MiniWindowLaunch(ModalWindowViewPort port, DataStore.Item item) {
        boolean launched = DataStore.launchMiniWindowFromGesture(item);
        if (!launched) {
            port.restoreMenuAfterMiniWindowLaunchFailure();
            Log.w(MergeShadeModule.TAG, "modal miniWindow launch failed pkg=" + item.pkg);
            return false;
        }
        modalSession.managedExitMode = "DOWNPULL";
        // 列表若在清除前刷新，也不要为被启动的通知播删除/补位动画。
        port.detachMiniWindowTouchForLaunch();
        // 与原生的 300ms 淡出边界一致：退场完成时不立即拿“当前还未取消”的旧数据刷新，
        // 等下面的延迟 dismiss 真正移除通知后再刷新；若那时退场还没结束，请求会攒到 hideModalHost。
        exitModalHostModeAnimated(false);
        // 原生 mCollapseRunnable：启动后收起整个通知面板（此时 modalSession.modalHostExiting=true，不会被重复退出）。
        DataStore.collapsePanels();

        // 原生要等 RemoteAnimation 结束后再 300ms 淡出、dismiss、reset；阶段 3 没有该回调，
        // 先用同样 300ms 延迟作为临时边界，阶段 4 再换成动画结束回调驱动。
        final DataStore.Item dismissItem = item;
        main.postDelayed(() -> {
            Log.i(MergeShadeModule.TAG, "modal miniWindow dismiss pkg=" + dismissItem.pkg);
            // 中途若已刷新过一次，suppress key 会被消费；真正清除前再设一次，跳过补位动画。
            boolean stillExiting = modalSession.modalHostExiting;
            if (stillExiting) modalSession.miniWindowRefreshAfterExit = true;
            DataStore.cancel(dismissItem);
            if (!stillExiting) listener.onRefreshRequested();
        }, 300L);
        return true;
    }

    /**
     * 阶段 4：从当前拉伸卡片形变到 launchBounds 指向的小窗目标矩形。
     * 复用同一个 ModalHost/ModalNotificationRow，不新建临时窗口，也不在形变中重排类型（只改
     * LayoutParams 宽高/位置和背景圆角，内容 alpha 随进度淡到 0）。形变完成后才发送启动。
     */
    private boolean startMiniWindowMorph(final ModalWindowViewPort port, final DataStore.Item item,
            final MiniWindowRowTouchHelperPort.LaunchSnapshot snap,
            final DataStore.MiniWindowLaunch launch) {
        final FrameLayout host = modalSession.modalHost;
        final ModalNotificationRow row = port == null ? null : port.getModalRowForMiniWindow();
        if (host == null || row == null || snap == null || launch == null
                || launch.targetBounds == null || snap.width() <= 1 || snap.height() <= 1) {
            return false;
        }
        final int token = ++modalSession.miniWindowMorphToken;
        final float startL = snap.left, startT = snap.top, startR = snap.right, startB = snap.bottom;
        final float targetL = launch.targetBounds.left, targetT = launch.targetBounds.top;
        final float targetR = launch.targetBounds.right, targetB = launch.targetBounds.bottom;
        final float startW = Math.max(1f, startR - startL);
        final float startH = Math.max(1f, startB - startT);
        final float targetW = Math.max(1f, targetR - targetL);
        final float targetH = Math.max(1f, targetB - targetT);
        final float startAlpha = Math.max(0f, Math.min(1f, snap.alpha));
        final int startHeight = snap.startHeight > 0 ? snap.startHeight : Math.round(startH);
        final android.graphics.drawable.Drawable rowBg = row.getBackground();
        final GradientDrawable gradient = rowBg instanceof GradientDrawable ? (GradientDrawable) rowBg : null;
        final float startRadius = gradient != null ? gradient.getCornerRadius() : dpF(24f);
        final float targetRadius = Math.min(startRadius, Math.min(targetW, targetH) / 2f);
        // 玻璃行把原生渐变背景清空并换成 NotificationBackgroundView 子层，row.getBackground()
        // 为 null，原先随 morph 变成不透明纯色的遮罩就消失了。玻璃行另行补一层位于玻璃之上、
        // 内容之下的 Morph 遮罩：颜色与圆角仍按原渐变遮罩的 f 进度变化。
        final GradientDrawable morphGlassCoverBg;
        final View morphGlassCover;
        final GradientDrawable morphFill;
        if (gradient == null && row.hasGlassBackground()) {
            morphGlassCoverBg = new GradientDrawable();
            morphGlassCoverBg.setShape(GradientDrawable.RECTANGLE);
            morphGlassCoverBg.setCornerRadius(startRadius);
            morphGlassCoverBg.setColors(new int[]{0x40FFFFFF, 0x1FFFFFFF});
            morphGlassCover = new View(getContext());
            morphGlassCover.setBackground(morphGlassCoverBg);
            morphGlassCover.setClickable(false);
            morphGlassCover.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int contentIndex = row.indexOfChild(row.getPrivateLayout());
            row.addView(morphGlassCover, contentIndex >= 0 ? contentIndex : 0,
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
            morphFill = morphGlassCoverBg;
        } else {
            morphGlassCoverBg = null;
            morphGlassCover = null;
            morphFill = gradient;
        }
        final View morphBar = modalSession.managedMiniBar;
        final int startBarW = morphBar != null && morphBar.getLayoutParams() != null
                ? morphBar.getLayoutParams().width : 0;
        // 原生小窗底部 caption 的可见宽度约为小窗宽度的 32%；from 60dp(~165px) 渐变到 ~317px。
        final int targetBarW = Math.max(1, Math.round(targetW * 0.32f));
        // 形变终点必须是不透明罩住原生过渡，否则会透出背后的展开动画。
        // 起点仍是原卡片的半透明白色渐变；随形变进度渐变到当前日夜模式对应的不透明填充。
        final boolean night = (getContext().getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        final int opaqueTop = night ? 0xFF2A2A2C : 0xFFFFFFFF;
        final int opaqueBottom = night ? 0xFF1B1B1D : 0xFFF8F8F8;

        modalSession.miniWindowMorphActive = true;
        modalSession.miniWindowMorphItem = item;
        modalSession.miniWindowMorphTouchDown = true;
        modalSession.miniWindowMorphReachedEnd = false;
        modalSession.miniWindowMorphAwaitingRelease = false;
        applyModalMiniBarColor(true);
        modalSession.miniWindowMorphHost = host;
        modalSession.miniWindowMorphRow = row;
        modalSession.miniWindowMorphLaunch = launch;
        modalSession.miniWindowMorphSent = false;
        modalSession.managedExitMode = "DOWNPULL";
        port.detachMiniWindowTouchForLaunch();

        final ValueAnimator morph = ValueAnimator.ofFloat(0f, 1f);
        morph.setDuration(300L);
        morph.setInterpolator(new DecelerateInterpolator(1.3f));
        morph.addUpdateListener(a -> {
            if (!modalSession.miniWindowMorphActive || modalSession.miniWindowMorphToken != token || modalSession.modalHost != host) return;
            float f = (float) a.getAnimatedValue();
            float curL = startL + (targetL - startL) * f;
            float curT = startT + (targetT - startT) * f;
            float curR = startR + (targetR - startR) * f;
            float curB = startB + (targetB - startB) * f;
            int iw = Math.max(1, Math.round(curR - curL));
            int ih = Math.max(1, Math.round(curB - curT));
            int il = Math.round(curL);
            int it = Math.round(curT);
            ViewGroup.LayoutParams raw = row.getLayoutParams();
            if (raw instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
                boolean changed = false;
                if (lp.width != iw) { lp.width = iw; changed = true; }
                if (lp.leftMargin != il) { lp.leftMargin = il; changed = true; }
                if (lp.topMargin != it) { lp.topMargin = it; changed = true; }
                if (changed) row.setLayoutParams(lp);
            }
            row.applyMiniWindowExpandParams(ih, startHeight,
                    startAlpha * (1f - f), Math.max(snap.backgroundAlpha, f));
            row.centerMiniWindowIconForMorph(iw, ih, Math.round(startW));
            if (morphBar != null && startBarW > 0) {
                row.centerMiniWindowBarForMorph(iw,
                        Math.max(1, Math.round(startBarW + (targetBarW - startBarW) * f)));
            }
            row.setTranslationX(0f);
            row.setTranslationY(0f);
            row.setScaleX(1f);
            row.setScaleY(1f);
            if (morphFill != null) {
                morphFill.setColors(new int[]{
                        blendArgb(0x40FFFFFF, opaqueTop, f),
                        blendArgb(0x1FFFFFFF, opaqueBottom, f)
                });
                morphFill.setCornerRadius(startRadius + (targetRadius - startRadius) * f);
            }
            row.requestLayout();
        });
        morph.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (modalSession.miniWindowMorphAnim == animation) modalSession.miniWindowMorphAnim = null;
                if (!modalSession.miniWindowMorphActive || modalSession.miniWindowMorphToken != token || modalSession.modalHost != host) return;
                afterMiniWindowMorph(host, row, item, launch, token);
            }
        });
        modalSession.miniWindowMorphAnim = morph;

        // 原生 onStartMiniWindowExpandAnimation 的 mCollapseRunnable：控制中心先收起，ModalHost
        // 留在独立窗口上继续完成本地形变（dismissModalForPanelClose / setItems 会被 morphActive 拦住）。
        DataStore.collapsePanels();
        morph.start();
        final Runnable timeout = new Runnable() {
            @Override
            public void run() {
                if (!modalSession.miniWindowMorphActive || modalSession.miniWindowMorphToken != token) return;
                Log.w(MergeShadeModule.TAG, "modal miniWindow morph timeout token=" + token);
                if (modalSession.miniWindowMorphSent) finishMiniWindowMorph(host, item);
                else abortMiniWindowMorph(item, "timeout");
            }
        };
        modalSession.miniWindowMorphTimeout = timeout;
        main.postDelayed(timeout, 1500L);
        Log.i(MergeShadeModule.TAG, "modal miniWindow morph start from=" + startL + "," + startT
                + "," + startR + "," + startB + " to=" + launch.targetBounds);
        return true;
    }

    private void afterMiniWindowMorph(FrameLayout host, ModalNotificationRow row, DataStore.Item item,
                                      DataStore.MiniWindowLaunch launch, int token) {
        if (!modalSession.miniWindowMorphActive || modalSession.miniWindowMorphToken != token || modalSession.modalHost != host) return;
        if (modalSession.miniWindowMorphTouchDown) {
            // 拉伸已结束（背景完全不透明），但手指还没抬：停在终点等手指。
            // 不立刻启动；之后的 MOVE 会按相对此刻触摸点的位移搬运矩形/最终 launchBounds，
            // 松开时才真正 PendingIntent.send。
            modalSession.miniWindowMorphReachedEnd = true;
            modalSession.miniWindowMorphAwaitingRelease = true;
            modalSession.miniWindowMorphDragLastX = modalSession.miniWindowMorphLastTouchX;
            modalSession.miniWindowMorphDragLastY = modalSession.miniWindowMorphLastTouchY;
            if (modalSession.miniWindowMorphTimeout != null) {
                main.removeCallbacks(modalSession.miniWindowMorphTimeout);
                modalSession.miniWindowMorphTimeout = null;
            }
            Log.i(MergeShadeModule.TAG, "modal miniWindow morph stretch end; waiting for finger release"
                    + " at=" + modalSession.miniWindowMorphDragLastX + "," + modalSession.miniWindowMorphDragLastY);
            return;
        }
        if (!launch.send()) {
            Log.w(MergeShadeModule.TAG, "modal miniWindow morph send failed; cleanup");
            abortMiniWindowMorph(item, "send failed");
            return;
        }
        modalSession.miniWindowMorphSent = true;
        Log.i(MergeShadeModule.TAG, "modal miniWindow morph send ok token=" + token);
        if (modalSession.miniWindowMorphTimeout != null) {
            main.removeCallbacks(modalSession.miniWindowMorphTimeout);
            modalSession.miniWindowMorphTimeout = null;
        }
        final Runnable safetyTimeout = new Runnable() {
            @Override
            public void run() {
                if (!modalSession.miniWindowMorphActive || modalSession.miniWindowMorphToken != token || modalSession.modalHost != host) return;
                Log.w(MergeShadeModule.TAG, "modal miniWindow morph post-send timeout token=" + token);
                finishMiniWindowMorph(host, item);
            }
        };
        modalSession.miniWindowMorphTimeout = safetyTimeout;
        main.postDelayed(safetyTimeout, 3000L);
        // 不再用 RemoteTransition 接管：原生 MiuiFreeformModeAnimation 必须在后台照常跑，
        // 它才会把 freeform caption（顶部三点、底部小横条）的 SurfaceControl 移到小窗上。
        // 占位停在 targetRect 继续盖住原生展开动画，等它跑完（实测约 580ms）再开始 300ms 淡出。
        final ValueAnimator fade = ValueAnimator.ofFloat(1f, 0f);
        fade.setDuration(300L);
        fade.setInterpolator(new DecelerateInterpolator(1.4f));
        fade.addUpdateListener(a -> {
            if (modalSession.miniWindowMorphActive && modalSession.miniWindowMorphToken == token) row.setAlpha((float) a.getAnimatedValue());
        });
        fade.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (modalSession.miniWindowMorphAnim == animation) modalSession.miniWindowMorphAnim = null;
                if (!modalSession.miniWindowMorphActive || modalSession.miniWindowMorphToken != token || modalSession.modalHost != host) return;
                finishMiniWindowMorph(host, item);
            }
        });
        final Runnable startFade = new Runnable() {
            @Override
            public void run() {
                if (!modalSession.miniWindowMorphActive || modalSession.miniWindowMorphToken != token || modalSession.modalHost != host) return;
                modalSession.miniWindowMorphFadeStarter = null;
                modalSession.miniWindowMorphAnim = fade;
                fade.start();
            }
        };
        modalSession.miniWindowMorphFadeStarter = startFade;
        main.postDelayed(startFade, 650L);
    }

    private void finishMiniWindowMorph(FrameLayout host, DataStore.Item item) {
        if (!modalSession.miniWindowMorphActive || modalSession.modalHost != host) return;
        cancelMiniWindowMorphCallbacks();
        DataStore.cancel(item);
        modalSession.miniWindowMorphActive = false;
        modalSession.miniWindowMorphSent = false;
        modalSession.miniWindowMorphLaunch = null;
        modalSession.miniWindowMorphRow = null;
        modalSession.miniWindowMorphHost = null;
        modalSession.miniWindowMorphItem = null;
        modalSession.miniWindowMorphTouchDown = false;
        modalSession.miniWindowMorphReachedEnd = false;
        modalSession.miniWindowMorphAwaitingRelease = false;
        Log.i(MergeShadeModule.TAG, "modal miniWindow morph finish pkg=" + item.pkg);
        hideModalHost(host, true);
    }

    private void abortMiniWindowMorph(DataStore.Item item, String reason) {
        if (!modalSession.miniWindowMorphActive) return;
        cancelMiniWindowMorphCallbacks();
        FrameLayout host = modalSession.miniWindowMorphHost;
        modalSession.miniWindowMorphActive = false;
        boolean hadSent = modalSession.miniWindowMorphSent;
        modalSession.miniWindowMorphSent = false;
        modalSession.miniWindowMorphLaunch = null;
        modalSession.miniWindowMorphRow = null;
        modalSession.miniWindowMorphHost = null;
        modalSession.miniWindowMorphItem = null;
        modalSession.miniWindowMorphTouchDown = false;
        modalSession.miniWindowMorphReachedEnd = false;
        modalSession.miniWindowMorphAwaitingRelease = false;
        Log.w(MergeShadeModule.TAG, "modal miniWindow morph abort reason=" + reason);
        if (host != null && modalSession.modalHost == host) hideModalHost(host, true);
        if (item != null && !hadSent) {
            // 若最终启动失败，尽量退回已有小窗启动路径（重新走一次，失败最终回 launch fallback）。
            try {
                boolean launched = DataStore.launchMiniWindowFromGesture(item);
                Log.i(MergeShadeModule.TAG, "modal miniWindow morph fallback launched=" + launched);
                if (launched) {
                    DataStore.collapsePanels();
                    final DataStore.Item dismissItem = item;
                    main.postDelayed(() -> {
                        DataStore.cancel(dismissItem);
                        listener.onRefreshRequested();
                    }, 300L);
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "modal miniWindow morph fallback failed", t);
            }
        }
    }

    /** 取消 morph 的 ValueAnimator / 超时 RPC，不改 `modalSession.miniWindowMorphActive`（由调用方负责）。 */
    private void cancelMiniWindowMorphCallbacks() {
        if (modalSession.miniWindowMorphAnim != null) {
            ValueAnimator a = modalSession.miniWindowMorphAnim;
            modalSession.miniWindowMorphAnim = null;
            a.removeAllUpdateListeners();
            a.removeAllListeners();
            if (a.isStarted() || a.isRunning()) a.cancel();
        }
        if (modalSession.miniWindowMorphTimeout != null) {
            main.removeCallbacks(modalSession.miniWindowMorphTimeout);
            modalSession.miniWindowMorphTimeout = null;
        }
        if (modalSession.miniWindowMorphFadeStarter != null) {
            main.removeCallbacks(modalSession.miniWindowMorphFadeStarter);
            modalSession.miniWindowMorphFadeStarter = null;
        }
        modalSession.miniWindowMorphToken++;
    }

    /** ModalHost 路径退出收尾：销毁 port（含 removeRow/menu/content）、清理 host/row/源行恢复/root。 */
    private void hideModalHost(FrameLayout host, boolean requestRefresh) {
        if (modalSession.modalHost != host) return;
        MiGlassCardPort.removeModalWindowShade(modalSession.modalHostFrameLayer);
        modalSession.modalGestureDownInjected = false;
        hideModalReplyKeyboardIfAny();
        final boolean refreshAfterHide = requestRefresh || modalSession.miniWindowRefreshAfterExit;
        modalSession.miniWindowRefreshAfterExit = false;
        stopManagedImeTracking();
        ModalWindowViewPort port = modalPort();
        if (port != null) port.destroy();
        if (modalSession.managedBodyContentView != null) {
            modalSession.managedBodyContentView.finishTransition();
        }
        modalSession.managedBodyContentView = null;
        modalSession.managedBodyCollapsedView = null;
        modalSession.managedBodyExpandedView = null;
        if (modalSession.modalHostScrimAnim != null) {
            modalSession.modalHostScrimAnim.cancel();
            modalSession.modalHostScrimAnim = null;
        }
        if (modalSession.modalHostScrim != null) modalSession.modalHostScrim.setAlpha(0f);
        WindowManager hostWm = modalSession.modalHostWindowManager;
        try {
            if (hostWm != null) hostWm.removeViewImmediate(host);
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "remove modalSession.modalHost failed", t);
        }
        modalSession.modalHostWindowManager = null;
        modalSession.modalHostScrim = null;
        modalSession.modalHostFrameLayer = null;
        modalSession.modalHost = null;
        modalSession.modalHostExiting = false;
        modalSession.modalHostCardW = 0;
        modalSession.modalHostLayerH = 0;
        modalSession.modalHostMiniExtraH = 0;
        boolean keepSourceGone = "DISABLE".equals(modalSession.managedExitMode);
        if (modalSession.managedSourceRow != null) {
            if (modalSession.managedSourceRow instanceof ModalNotificationRow) {
                ((ModalNotificationRow) modalSession.managedSourceRow).setIsRowInModalState(false);
            }
            NotificationStackHostPort.setModalSourceHidden(modalSession.managedSourceRow, false);
            modalSession.managedSourceRow.setVisibility(keepSourceGone ? View.GONE : View.VISIBLE);
            modalSession.managedSourceRow = null;
        }
        modalSession.managedMiniBar = null;
        modalSession.managedItem = null;
        modalSession.managedOriginParent = null;
        modalSession.managedOriginLp = null;
        modalSession.managedOriginTouch = null;
        modalSession.managedOriginIndex = -1;
        if (modalSession.rootFadeAnim != null) {
            modalSession.rootFadeAnim.cancel();
            modalSession.rootFadeAnim = null;
        }
        resetManagedGeometry();
        root.setAlpha(1f);
        root.setVisibility(View.VISIBLE);
        if (refreshAfterHide) listener.onRefreshRequested();
        Runnable afterExit = modalSession.afterModalExitAction;
        modalSession.afterModalExitAction = null;
        if (afterExit != null) afterExit.run();
    }

    /** ModalHost 路径立即退出：统一走 hideModalHost（取消动画/port.destroy/row/menu/源行/root/remove host）。 */
    private void exitModalHostModeImmediate(boolean requestRefresh) {
        FrameLayout host = modalSession.modalHost;
        if (host == null) return;
        hideModalHost(host, requestRefresh);
    }

    private void enterManageMode(View sourceRow, DataStore.Item item, boolean group, boolean expandAction,
                                  boolean autoKeyboard) {
        if (modalSession.modalHost != null) return;
        modalSession.managedExitMode = "OTHER";
        if (group) {
            Log.w(MergeShadeModule.TAG, "group modal path no longer supported");
            return;
        }
        final View row = createModalCopy(item, false);
        if (!(row instanceof ModalNotificationRow)) {
            Log.w(MergeShadeModule.TAG, "modal copy unavailable pkg="
                    + (item == null ? null : item.pkg));
            if (sourceRow != null) {
                sourceRow.setScaleX(1f);
                sourceRow.setScaleY(1f);
            }
            return;
        }
        attachModalGlassBackground((ModalNotificationRow) row, sourceRow);
        enterModalHostMode(sourceRow, item, (ModalNotificationRow) row, autoKeyboard);
    }





    private void resetManagedGeometry() {
        modalSession.managedImeTracking = false;
        removeCallbacks(managedImeTracker);
        modalSession.managedBaseRowTop = 0;
        modalSession.managedBaseRowLeft = 0;
        modalSession.managedBasePillsTop = 0;
        modalSession.managedCollapsedHeight = 0;
        modalSession.managedExpandedHeight = 0;
        modalSession.managedImeShift = 0;
    }

    /**
     * 外部点击退出管理。普通通知：圆片淡出、卡片缩放/上浮恢复、其余通知淡入。
     * 可交互卡片（已展开输入框/按钮）：完整收起动画——从当前（可能因键盘上移的）位置和展开高度，
     * 同步把 topMargin 移回原卡槽、translationY 从 -lift 回到 0、卡片高度从展开高度缩回折叠高度，
     * 小圆片淡出、通知列表淡入；动画结束后才折回内容并插回原列表，不再出现“短动画后闪回”。
     */
    private void exitManageModeAnimated(final boolean requestRefresh) {
        if (modalSession.miniWindowMorphActive) return;
        if (modalSession.modalHost != null) exitModalHostModeAnimated(requestRefresh);
    }




    /** 把管理态前记录的触摸监听与可点状态还给卡片。 */




    /** 管理退出时把可交互卡片恢复成折叠态（同时收起输入法并恢复宿主窗口的 IME 限制）。 */




    /** 隐藏回复输入框的软键盘并恢复 NotificationShade 的 ALT_FOCUSABLE_IM 标志。 */
    private void hideReplyKeyboard(final View wrap) {
        if (wrap != null) {
            View v = wrap.findViewWithTag("reply_input");
            if (v instanceof EditText) {
                EditText input = (EditText) v;
                input.clearFocus();
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) getContext()
                                .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
            }
        }
        if (modalSession.modalHost == null) setHostImeAllowed(false);
    }

    /** 新模态回复态退出时先清输入焦点/软键盘，再走模态动画。 */
    private void hideModalReplyKeyboardIfAny() {
        ModalWindowViewPort port = modalPort();
        ModalNotificationRow modalRow = port == null ? null : port.getModalRow();
        RowAction action = modalRow == null ? null : rowActions.get(modalRow);
        if (action != null && "r".equals(action.tag)) hideReplyKeyboard(action.wrap);
    }

    /** 立即退出管理（圆片操作 / 控制中心收起 / 列表重建时使用）。 */
    private void exitManageMode(boolean requestRefresh) {
        if (modalSession.miniWindowMorphActive) return;
        if (modalSession.modalHost != null) {
            if (modalSession.modalHostExiting) return;
            exitModalHostModeImmediate(requestRefresh);
        }
    }


    // ---------------------------------------------------------------- 工具

    private String formatTime(long millis) {
        if (millis <= 0) return "";
        Date d = new Date(millis);
        Date now = new Date();
        String today = new SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(now);
        String day = new SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(d);
        SimpleDateFormat fmt = today.equals(day)
                ? new SimpleDateFormat("HH:mm", Locale.getDefault())
                : new SimpleDateFormat("M/d HH:mm", Locale.getDefault());
        return fmt.format(d);
    }

    private android.content.res.Resources headerSysResources() {
        try {
            return MiGlassCardPort.collapseButtonContext(getContext()).getResources();
        } catch (Throwable ignored) {
            return getResources();
        }
    }

    private int sysDimen(String name, int fallbackDp) {
        android.content.res.Resources r = headerSysResources();
        int id = r.getIdentifier(name, "dimen", "com.android.systemui");
        if (id != 0) return r.getDimensionPixelSize(id);
        return dp(fallbackDp);
    }

    private int sysDimenOffset(String name, int fallbackDp) {
        android.content.res.Resources r = headerSysResources();
        int id = r.getIdentifier(name, "dimen", "com.android.systemui");
        if (id != 0) return r.getDimensionPixelOffset(id);
        return dp(fallbackDp);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private float dpF(float v) {
        return v * density;
    }
}

package com.yxtomasz.mergeshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.view.LayoutInflater;
import android.graphics.Bitmap;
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
import android.view.VelocityTracker;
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

        /** 在短列表下方空白区域起手向右滑：进入原生通知中心。 */
        void onSwitchToNotificationCenterRequested();

        /** 管理菜单关闭后需要重建列表。 */
        void onRefreshRequested();
    }

    /** 通知列表的“顶部裁剪需要开启”状态：只由滚动位置和顶部越界/回弹决定。 */
    interface TopClipRequestListener {
        void onTopClipRequestChanged(boolean requested);
    }

    private TopClipRequestListener topClipRequestListener;
    private boolean topClipRequested;

    /** NotificationSwipeHelper.swipedFarEnough：|translation| > measuredWidth * 0.6。 */
    private static final float DISMISS_FRACTION = 0.60f;
    /** NotificationSwipeHelper.getEscapeVelocity：500 * density。 */
    private static final float DISMISS_ESCAPE_VELOCITY = 500f;
    /** SwipeHelper.onTouchEvent 的 VelocityTracker.computeCurrentVelocity 最大速度：4000 * density。 */
    private static final float SWIPE_MAX_VELOCITY = 4000f;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final FrameLayout root;
    private final LinearLayout header;
    private final TextView titleView;
    private final FrameLayout touchRecordBtn;
    private final TouchRecordIconView touchRecordIcon;
    private final LinearLayout listContainer;
    private NotificationStackHostPort experimentalStack;
    private final BounceScrollView scrollView;
    /** 顶部标题栏相对窗口顶部的配置偏移；叠加层本身铺满整个窗口高度。 */
    private int headerTopOffsetPx;
    /** 通知列表顶部额外缩进（px）。 */
    private int listTopInsetPx;
    /** 顶部标题栏实测高度；列表内容从“标题栏底部 + 标题栏高度 + 缩进”开始。 */
    private int headerMeasuredHeight;
    private final TextView countView;
    private final TextView clearAllBtn;
    private final Map<String, Boolean> expandedGroups = new HashMap<>();
    /** row -> 标题 TextView / Item（管理态在标题后拼 [APP名] 时需要） */
    private final Map<View, TextView> rowTitleViews = new java.util.WeakHashMap<>();
    /** row -> 正文 TextView（长按管理态时判断是否可向上拉长显示完整用）。 */
    private final Map<View, TextView> rowBodyViews = new java.util.WeakHashMap<>();
    /** 模态副本 row -> 展开态正文副本文本（原生 mContractedChild / mExpandedChild 的两套 child 思路）。 */
    private final Map<View, TextView> rowBodyExpandedViews = new java.util.WeakHashMap<>();
    private final Map<View, DataStore.Item> rowItems = new java.util.WeakHashMap<>();
    /** 折叠通知：是否始终显示折叠标题栏（默认 true=现在效果；false=仅展开时显示，同原生）。 */
    private boolean showGroupHeaderAlways = false;
    /** 长按进入管理态时，标题后是否显示 " [APP名]"（配置项，启动时读一次，重启 SystemUI 才变）。 */
    private boolean showAppNameOnLongPress = false;
    /** 底部退出策略：true=手势开始时列表未到底部则本次滑动不触发退出；false=原有底部越界即退出。 */
    private boolean bottomExitOnlyAtBottom = true;
    /** 越界拖动阻尼系数（通知移动距离 / 手指越界距离），系统默认 0.4；越大越跟手。 */
    private float overscrollDragFactor = (float) ConfigStore.DEFAULT_OVERSCROLL_DRAG_FACTOR;
    /** IM 头像显示方式：0=不显示 / 1=APP图标位置 / 2=右侧（时间下方圆角方形）。 */
    private int avatarDisplayMode = ConfigStore.AVATAR_MODE_ICON;

    void setShowAppNameOnLongPress(boolean show) {
        showAppNameOnLongPress = show;
    }

    void setBottomExitOnlyAtBottom(boolean only) {
        bottomExitOnlyAtBottom = only;
    }

    void setOverscrollDragFactor(float factor) {
        overscrollDragFactor = Math.max(0.20f, Math.min(0.80f, factor));
        if (scrollView != null) scrollView.setDragFactor(overscrollDragFactor);
    }

    void setAvatarDisplayMode(int mode) {
        avatarDisplayMode = mode == ConfigStore.AVATAR_MODE_NONE
                || mode == ConfigStore.AVATAR_MODE_RIGHT
                ? mode : ConfigStore.AVATAR_MODE_ICON;
    }

    void setShowGroupHeaderAlways(boolean show) {
        if (showGroupHeaderAlways == show) return;
        showGroupHeaderAlways = show;
        // 重建列表以应用新规则（展开状态保留在 expandedGroups）
        if (lastItems != null) {
            rebuildWithEnter(lastItems);
        }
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

    // ---- 富样式（实验性）开关：由 OverlayController 启动读配置后下发 ----
    private boolean richButtons = true;
    private boolean richReply = true;
    private boolean richPicture = true;
    private boolean richMedia = true;
    private boolean richProgress = true;
    private boolean richInbox = true;
    private boolean richMessaging = true;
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
        main.removeCallbacks(titleClockTick);
        // Overlay 被重建/移除时，独立 ModalHost 窗口不会随 View 树一起消失，必须显式收掉。
        if (modalHost != null) hideModalHost(modalHost, false);
        super.onDetachedFromWindow();
    }

    void setRichOptions(boolean buttons, boolean reply, boolean picture, boolean media,
                        boolean progress, boolean inbox, boolean messaging) {
        richButtons = buttons;
        richReply = reply;
        richPicture = picture;
        richMedia = media;
        richProgress = progress;
        richInbox = inbox;
        richMessaging = messaging;
    }
    private final float density;

    private GradientDrawable clearAllBg;
    private boolean clearAllEnabled;

    // 外部删除（非手势划掉）过渡动画：按 key 追踪当前界面上的行/分组
    private final Map<String, View> rowViews = new HashMap<>();
    private final LinkedHashMap<String, GroupNode> groupNodes = new LinkedHashMap<>();
    private List<DataStore.Item> lastItems;
    private final Map<View, ValueAnimator> exitAnimators = new HashMap<>();
    private ViewTreeObserver.OnPreDrawListener pendingEnterPreDraw;
    private int externalExiting;
    private List<DataStore.Item> pendingItems;
    /**
     * DISABLE 退出已经用模态收缩动画移走对应通知；下一次 setItems 不再给这个 key
     * 播外部删除/补位动画（用户要求动画结束时列表里它已经不存在）。
     */
    private String suppressRemovalAnimationKey;

    /** 一个分组在界面上的节点（单条通知时 block 就是那张卡片本身）。 */
    private static final class GroupNode {
        String pkg;
        View block;
        View header;
        LinearLayout rowsWrap;
        boolean expanded;
        final List<String> keys = new ArrayList<>();
    }

    private FrameLayout manageLayer;
    private View managedRow;
    private DataStore.Item managedItem;
    private boolean managedIsGroup;
    private LinearLayout managedPills;
    private View managedMiniBar;
    private MiniWindowDragController miniWindowDrag;
    private TextView managedBodyExpandedView;
    private TextView managedBodyCollapsedView;
    private ModalContentView managedBodyContentView;
    private ValueAnimator manageGrowAnim;
    /** 第1-2步：走原生模板的 ModalNotificationRow 的 ModalWindowViewPort 壳层（其它行仍为 null → 旧逻辑）。 */
    private ModalWindowViewPort managedModalPort;
    /** 原生 ModalExitMode 名（FOCUS/DISABLE/FOLD/MORE）：决定 port 退出走 exit/quickExit 等 ease。 */
    // 普通外部/空白退出应走原生 OTHER：位移+高度收缩；FOCUS 只用于焦点退出（transitionAlpha 淡出）。
    private String managedExitMode = "OTHER";
    /** 新模态独立宿主：与旧全屏 ManageLayer 同级 sibling；只承载 ModalWindowViewPort 路径（row/menu/miniBar）。 */
    private FrameLayout modalHost;
    /**
     * 新模态的独立顶层窗口。非空表示 modalHost 已经加到 WindowManager 而不是当前 Overlay 的
     * View 树里；此时所有坐标都是整个屏幕坐标，控制中心的 panel alpha/scale/收起不会再影响它。
     * 若系统拒绝这个窗口，退回旧的 overlay 内 hosted 路径（本字段为 null）。
     */
    private WindowManager modalHostWindowManager;
    /** 进入模态时的屏幕方向；期间方向变化时直接取消模态，不播放退场动画。 */
    private int modalHostOrientation;
    private boolean modalHostExiting;
    /** 长按进入模态后，原 NotificationShade 窗口里的同一串手势还会继续到达 Overlay；
     *  首次到达时需要补一个合成 DOWN，模态 helper 才能原地接续下拉（复刻 ModalControllerImpl.maybeDispatchMotionEvent）。 */
    private boolean modalGestureDownInjected;
    /** 回复发送：等模态完全收起后再真正发送 RemoteInput（避免应用提前更新导致模态状态提前结束）。 */
    private Runnable afterModalExitAction;
    /** 阶段 4：模态到小窗的本地形变进行中；期间冻结 ModalHost，不接受退出/刷新/触摸。 */
    private boolean miniWindowMorphActive;
    private int miniWindowMorphToken;
    private ValueAnimator miniWindowMorphAnim;
    private Runnable miniWindowMorphTimeout;
    private Runnable miniWindowMorphFadeStarter;
    private DataStore.MiniWindowLaunch miniWindowMorphLaunch;
    private FrameLayout miniWindowMorphHost;
    private ModalNotificationRow miniWindowMorphRow;
    private DataStore.Item miniWindowMorphItem;
    private boolean miniWindowMorphSent;
    /** 形变末端时手还没松：不 send，等手指拖动完、抬起再启动。 */
    private boolean miniWindowMorphTouchDown;
    private boolean miniWindowMorphReachedEnd;
    private boolean miniWindowMorphAwaitingRelease;
    private float miniWindowMorphLastTouchX;
    private float miniWindowMorphLastTouchY;
    private float miniWindowMorphDragLastX;
    private float miniWindowMorphDragLastY;
    /** miniBar 启动小窗后，通知已取消但 DOWNPULL 退场还在进行：等 hideModalHost 收尾后再刷新。 */
    private boolean miniWindowRefreshAfterExit;
    /** ModalHost 内的窗口化遮罩（scrim）：替代原生窗口级 setBlurRatio；alpha 随进入/退出动画。 */
    private View modalHostScrim;
    /** ModalHost 内独立外框层（为后续 transitionAlpha/过渡预留）；row/menu/miniBar 都挂在这一层。 */
    private FrameLayout modalHostFrameLayer;
    private ValueAnimator modalHostScrimAnim;
    private int modalHostCardW;
    private int modalHostLayerH;
    private int modalHostMiniExtraH;
    /** 展开模态时，是否已到末段开始 contracted→expanded 的 selectLayout transform。 */
    private boolean manageBodyTransformStarted;
    /** 进入管理态时被隐藏的原列表行；退出动画结束时恢复可见（对齐原生 isRowInModalState + INVISIBLE）。 */
    private View managedSourceRow;
    /** createRow 期间：为 true 时正文会包一层 FrameLayout，放「折叠/展开」两个 TextView 子 child。 */
    private boolean creatingModalCopy;
    private ViewGroup managedOriginParent;
    private int managedOriginIndex;
    private ViewGroup.LayoutParams managedOriginLp;
    private View.OnTouchListener managedOriginTouch;
    /**
     * 当前这一代行的触摸监听器。必须用强引用映射并在 rebuild 时清空：
     * RowTouch 强引用整行 View，若作为 WeakHashMap 的 value 反向持有 key，弱 key 永远无法回收，
     * 每次重建都会把整棵旧卡片 View 树留在堆里（曾导致 SystemUI Java 堆 OOM）。
     */
    private final Map<View, View.OnTouchListener> rowTouchMap = new java.util.IdentityHashMap<>();
    private boolean managedOriginClickable;
    private boolean managedOriginFocusable;
    private View managedPlaceholder;
    private float managedLiftPx;
    // 管理态的静态定位基准：卡片/圆片原 topMargin、折叠/展开高度、当前因输入法上移量（px）。
    private int managedBaseRowTop;
    private int managedBasePillsTop;
    private int managedCollapsedHeight;
    private int managedExpandedHeight;
    private int managedImeShift;
    private boolean managedImeTracking;
    private ValueAnimator manageExitAnim;
    private ValueAnimator rootFadeAnim;
    private boolean managingPending;
    private boolean manageExiting;
    private boolean managedDiscardRow;
    private boolean panelWantVisible;

    private int busyRows;

    NotificationOverlayView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        this.density = context.getResources().getDisplayMetrics().density;

        setClickable(false);
        setFocusable(false);
        setClipChildren(false);

        root = new FrameLayout(context);
        // 不再绘制外层深色圆角底板，只保留内容本身。左右仍留 2dp；上下不加 padding，
        // 让列表视口覆盖整个窗口高度，标题栏只是叠在上面的前景。
        root.setPadding(dp(2), 0, dp(2), 0);
        addView(root, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部：当前时间（HH:mm）+ 可选通知总数 + 全部清除
        header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), 0, 0, dp(8));

        titleView = new TextView(context);
        titleView.setText(formatHeaderClock());
        titleView.setTextColor(0xFFFFFFFF);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setShadowLayer(Math.max(2f, dpF(5)), 0, dpF(1), 0x66000000);
        header.addView(titleView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 触摸测试记录按钮：紧跟左上角时间右侧，仅在 App 设置打开 touch_log_enabled 后显示。
        touchRecordBtn = new FrameLayout(context);
        touchRecordBtn.setClickable(true);
        touchRecordBtn.setFocusable(true);
        touchRecordBtn.setContentDescription("开始触摸记录");
        GradientDrawable traceBg = new GradientDrawable();
        traceBg.setShape(GradientDrawable.OVAL);
        traceBg.setColor(0x1FFFFFFF);
        traceBg.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        touchRecordBtn.setBackground(traceBg);
        touchRecordIcon = new TouchRecordIconView(context);
        FrameLayout.LayoutParams traceIconLp = new FrameLayout.LayoutParams(dp(18), dp(18));
        traceIconLp.gravity = Gravity.CENTER;
        touchRecordBtn.addView(touchRecordIcon, traceIconLp);
        touchRecordBtn.setOnClickListener(v -> toggleTouchRecording());
        touchRecordBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams traceBtnLp = new LinearLayout.LayoutParams(dp(30), dp(30));
        traceBtnLp.leftMargin = dp(4);
        traceBtnLp.rightMargin = dp(2);
        header.addView(touchRecordBtn, traceBtnLp);

        View headerSpacer = new View(context);
        header.addView(headerSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        countView = new TextView(context);
        countView.setTextColor(0xCCFFFFFF);
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        countView.setPadding(0, dp(4), dp(10), 0);
        countView.setShadowLayer(Math.max(1f, dpF(3)), 0, dpF(1), 0x66000000);
        header.addView(countView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Context topGlassContext = MiGlassCardPort.collapseButtonContext(context);
        // 历史通知入口：全部清除左边的小圆图标（系统保留原生历史通知页面）
        FrameLayout historyBtn = new FrameLayout(topGlassContext);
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

        // 与分组标题栏的原生收起按钮使用同一套 GroupCollapseButtonGlassEffect 材质。
        MiGlassCardPort.applyToCollapseButton(historyBtn);
        MiGlassCardPort.applyToCollapseButton(clearAllBtn);

        // 列表
        scrollView = new BounceScrollView(context);
        TouchTrace.bindScroll(scrollView);
        scrollView.setOnOverscrollChangedListener(() -> {
            syncHeaderWithTopOverscroll();
            refreshTopClipRequest();
        });
        scrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) ->
                refreshTopClipRequest());
        // 列表视口覆盖整个窗口：内容可滚到标题栏上方并一直延伸到屏幕底部。
        // 保留 padding 作为首条/末条的留白，但不裁剪到 padding。
        scrollView.setClipToPadding(false);
        scrollView.setPadding(0, dp(2), 0, dp(18));

        listContainer = new LinearLayout(context);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scrollView.addView(listContainer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams headerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.topMargin = dp(2);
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
        if (experimentalStack != null) experimentalStack.onViewportChanged();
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
        return busyRows > 0 || externalExiting > 0;
    }

    boolean isManaging() {
        return manageLayer != null || modalHost != null || managingPending;
    }

    /**
     * 模态打开期间 OverlayController.refreshNow 因 isManaging() 直接 return（不重建列表），
     * 但进度通知仍会持续 notify（~250ms 一次）。这里把新快照的进度值原位写回当前模态的
     * 模板 ProgressBar，让模态里的进度条继续走。
     */
    void applyLiveProgressWhileManaging(List<DataStore.Item> items) {
        if (!isManaging() || managedItem == null || items == null) return;
        // 注意：ModalHost 路径没有给 managedRow 赋值（老 ManageLayer 路径才会）。模态行取 port 的 mModalRow。
        View bodyRow = managedRow != null ? managedRow
                : (managedModalPort != null ? managedModalPort.getModalRow() : null);
        if (bodyRow == null) return;
        DataStore.Item now = null;
        for (DataStore.Item it : items) {
            if (it != null && TextUtils.equals(it.key, managedItem.key)) { now = it; break; }
        }
        if (now == null) return;
        boolean changed = now.progress != managedItem.progress
                || now.progressMax != managedItem.progressMax
                || now.progressIndeterminate != managedItem.progressIndeterminate;
        boolean textChanged = !TextUtils.equals(now.title, managedItem.title)
                || !TextUtils.equals(now.text, managedItem.text);
        if (!changed && !textChanged) return;
        if (changed) {
            applyProgressToProgressBars(bodyRow, now);
        }
        if (textChanged) {
            applySnapshotTextWhileManaging(bodyRow, now);
        }
        // 模态期间列表没有走 setItems → 列表 row 视图还是旧视觉。同步原位刷列表 row：
        // 这样退出模态、列表重新露出的瞬间就是真实进度，不会再先闪旧值再等 220ms 刷新。
        try {
            View listRow = managedItem.key == null ? null : rowViews.get(managedItem.key);
            if (listRow != null) {
                ProgressRef ref = progressRefs.get(managedItem.key);
                if (ref != null && ref.bar != null) applyProgressFields(ref, now);
                else applyNativeProgressRowLive(listRow, now);
            }
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "live progress list-side sync failed", t);
        }
        managedItem.progress = now.progress;
        managedItem.progressMax = now.progressMax;
        managedItem.progressIndeterminate = now.progressIndeterminate;
        managedItem.title = now.title;
        managedItem.text = now.text;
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
        return (manageExiting && manageLayer != null) || (modalHostExiting && modalHost != null);
    }

    /**
     * 退出动画期间收到新的触摸起点：先把上一次模态退出立即收尾（移除旧 layer、恢复源行可见与触摸），
     * 再让这次的 DOWN 走正常列表分发。否则列表虽已淡入可见，第一次点击/滑动/长按仍会被旧 layer 吃掉。
     */
    void completeManageExitForNewTouch() {
        if (modalHostExiting && modalHost != null) {
            hideModalHost(modalHost, false);
            return;
        }
        if (!manageExiting || manageLayer == null) return;
        finishManageExit(manageLayer, false);
    }

    // ---------------------------------------------------------------- 与右侧控制中心对齐用的测量/调节

    /** 标题「通知」文本在窗口坐标系里的中心 Y（0 表示尚未布局）。 */
    int getTitleCenterWindowY() {
        if (titleView == null || titleView.getHeight() <= 0) return -1;
        int[] l = new int[2];
        titleView.getLocationInWindow(l);
        return l[1] + titleView.getHeight() / 2;
    }

    /** 当前生效的标题栏顶部偏移（px）；全高叠加层的 LP.topMargin 恒为 0，不能再从那里读。 */
    int getHeaderTopOffsetPx() {
        return headerTopOffsetPx;
    }

    /**
     * 通知列表里第一张可见通知卡片（分组摘要卡或展开后的第一条通知卡）的上边缘窗口 Y。
     * 保留用于调试记录真正第一张通知卡片的顶部；对齐基准改为左侧第一个顶层通知块
     * （getFirstCardTopContentWindowY）；右侧原生磁贴不再移动。
     */
    int getFirstNotificationTopWindowY() {
        if (listContainer == null) return -1;
        View card = experimentalStack != null ? experimentalStack.firstRow() : firstVisibleNotificationCard(listContainer);
        if (card == null || card.getWidth() <= 0 || card.getHeight() <= 0) return -1;
        int[] l = new int[2];
        card.getLocationInWindow(l);
        return l[1];
    }

    private View firstVisibleNotificationCard(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE
                || v.getWidth() <= 0 || v.getHeight() <= 0) return null;
        if (v != listContainer && (rowTouchMap.containsKey(v) || rowItems.containsKey(v))) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = firstVisibleNotificationCard(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    /** 列表第一张卡片顶部 Y（以滚动内容坐标折算，不受当前滚动位置影响）。 */
    int getFirstCardTopContentWindowY() {
        if (listContainer.getChildCount() == 0) return -1;
        View first = experimentalStack != null ? experimentalStack.firstRow() : listContainer.getChildAt(0);
        if (first == null || first.getHeight() <= 0) return -1;
        int[] l = new int[2];
        first.getLocationInWindow(l);
        return l[1] + scrollView.getScrollY();
    }

    int getListTopPadding() {
        return scrollView.getPaddingTop();
    }

    void setListTopPadding(int px) {
        setListTopInset(Math.max(0, px - dp(2)));
    }

    /** 通知列表顶部相对基础 2dp padding 的额外缩进（px），不移动标题栏、更不移动右侧原生控制中心。 */
    int getListTopInset() {
        return listTopInsetPx;
    }

    /** 供 OverlayController 把顶部标题栏移到原生 header_clip/headerForeground 之上的前景层。 */
    View getTopHeaderView() {
        return header;
    }

    /** 标题栏前景层的有效透明度 = 叠加层入场/退场透明度 × 内部 root 的管理态淡入淡出。 */
    float getHeaderLayerAlpha() {
        return getAlpha() * root.getAlpha();
    }

    boolean isHeaderLayerVisible() {
        return getVisibility() == View.VISIBLE && root.getVisibility() == View.VISIBLE;
    }

    /** 只调整列表内部的上方留白，使左侧第一个顶层通知块对齐右侧原生第一块磁贴。 */
    void setListTopInset(int inset) {
        int wanted = Math.max(0, inset);
        if (listTopInsetPx == wanted) return;
        listTopInsetPx = wanted;
        applyScrollTopPadding();
    }

    /**
     * 叠加层本身从窗口顶部开始铺满全高；标题栏仍放在配置的 topMargin 处。
     * 列表内容顶部 = 标题栏顶部 + 标题栏高度 + 原有列表 padding，因此视觉对齐不变，
     * 但滚动后内容可以出现在标题栏上方直到窗口顶边。
     */
    void setHeaderTopOffset(int topPx) {
        int wanted = Math.max(0, topPx);
        if (headerTopOffsetPx == wanted) return;
        headerTopOffsetPx = wanted;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) header.getLayoutParams();
        int newTop = headerTopOffsetPx + dp(2);
        if (lp.topMargin != newTop) {
            lp.topMargin = newTop;
            header.setLayoutParams(lp);
        }
        applyScrollTopPadding();
    }

    private void applyScrollTopPadding() {
        int top = headerTopOffsetPx + dp(2) + headerMeasuredHeight + dp(2) + listTopInsetPx;
        top = Math.max(0, top);
        if (scrollView.getPaddingTop() == top) return;
        scrollView.setPadding(scrollView.getPaddingLeft(), top,
                scrollView.getPaddingRight(), scrollView.getPaddingBottom());
    }

    // ---------------------------------------------------------------- 面板展开/收起动画

    /** 立即回到「隐藏待展开」状态（从左上角缩小、透明）。 */
    void resetHiddenState() {
        animate().cancel();
        stopMediaTicker();
        setHostImeAllowed(false);
        panelWantVisible = false;
        setPivotX(0f);
        setPivotY(0f);
        setAlpha(0f);
        setScaleX(0.84f);
        setScaleY(0.84f);
        setTranslationX(-dpF(56));
        setTranslationY(-dpF(36));
        setVisibility(INVISIBLE);
        resetStackForReopen();
    }

    /** Leaving or reloading the shade starts from the top with all notification groups collapsed. */
    private void resetStackForReopen() {
        int collapsed = experimentalStack != null
                ? experimentalStack.collapseGroupsForReopen() : 0;
        int oldScroll = scrollView == null ? 0 : scrollView.getScrollY();
        if (scrollView != null) scrollView.resetToTop();
        syncHeaderWithTopOverscroll();
        refreshTopClipRequest();
        Log.i(MergeShadeModule.TAG, "stack reopen reset: collapsedGroups=" + collapsed
                + " oldScroll=" + oldScroll);
    }

    /** 触发一次展开动画：从左上角放大、浮起、淡入到位。 */
    void animatePanelIn() {
        animate().cancel();
        panelWantVisible = true;
        setPivotX(0f);
        setPivotY(0f);
        if (getVisibility() != VISIBLE || getAlpha() < 0.02f) {
            setAlpha(0f);
            setScaleX(0.84f);
            setScaleY(0.84f);
            setTranslationX(-dpF(56));
            setTranslationY(-dpF(36));
        }
        setVisibility(VISIBLE);
        animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                .setDuration(300)
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .start();
        startMediaTicker();
    }

    /** 触发一次收起动画：往左上角缩小、淡出至不可见。 */
    void animatePanelOut() {
        resetStackForReopen();
        animate().cancel();
        stopMediaTicker();
        setHostImeAllowed(false);
        panelWantVisible = false;
        if (getVisibility() != VISIBLE) {
            setAlpha(0f);
            setVisibility(INVISIBLE);
            return;
        }
        setPivotX(0f);
        setPivotY(0f);
        animate().alpha(0f)
                .scaleX(0.84f).scaleY(0.84f)
                .translationX(-dpF(56)).translationY(-dpF(36))
                .setDuration(220)
                .setInterpolator(new AccelerateInterpolator(1.5f))
                .withEndAction(() -> {
                    if (!panelWantVisible) setVisibility(INVISIBLE);
                }).start();
    }

    void cancelManageMode() {
        managingPending = false;
        if (manageLayer != null || modalHost != null || manageExiting || modalHostExiting) {
            exitManageMode(true);
        }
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
        if (manageLayer == null && modalHost == null) return;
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
    void setExperimentalStack(boolean enabled) {
        if (!enabled || experimentalStack != null) return;
        experimentalStack = new NotificationStackHostPort(getContext(),
                new NotificationStackHostPort.Actions() {
                    @Override public void open(DataStore.Item item) {
                        listener.onClick(item);
                    }
                    @Override public void dismiss(DataStore.Item item, boolean wholeGroup) {
                        if (wholeGroup) listener.onDismissPackage(item.pkg);
                        else listener.onDismiss(item);
                    }
                    @Override public void manage(DataStore.Item item, View row) {
                        beginManagePress(row, item);
                    }
                    @Override public void reply(DataStore.Item item, View row) {
                        beginReplyPress(row, item);
                    }
                },
                new NotificationStackHostPort.MediaCards() {
                    @Override public View create(DataStore.Item item) {
                        View card = createRow(item, false);
                        // Do not attach the old notification-row gesture handler to the new host.
                        rowTouchMap.remove(card);
                        card.setOnTouchListener(null);
                return card;
            }

            @Override public View createMinimalMediaBody(DataStore.Item item) {
                // The new card owns background/rounding/touch; this class only
                // lays out the minimal media content.
                return buildMinimalMediaContentView(item);
            }

            @Override public int style() { return mediaControlStyle; }
                    @Override public boolean useLegacyRow(DataStore.Item item) {
                        return !useNativeTemplateCard(item);
                    }
                    @Override public void decorateNativeContent(View content, DataStore.Item item) {
                        applyImAvatarDisplayModeToNative(content, item);
                    }
                    @Override public void release(View card) {
                        rowTouchMap.remove(card);
                        mediaRefs.removeIf(ui -> isDescendantOf(ui.elapsed, card));
                        rowTitleViews.remove(card);
                        rowBodyViews.remove(card);
                        rowBodyExpandedViews.remove(card);
                        rowItems.remove(card);
                        rowActions.remove(card);
                    }
                });
        listContainer.addView(experimentalStack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    void setItems(List<DataStore.Item> items) {
        if (experimentalStack != null) {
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
        tree = StackEntryModel.withUnimportant(tree, data);
        tree = StackEntryModel.sortForDisplay(tree);
        experimentalStack.submitTree(tree);
            if (mediaRefs.isEmpty()) stopMediaTicker(); else startMediaTicker();
            int count = 0;
            boolean clearable = false;
            for (StackEntryModel node : tree) {
                count += node.notificationCount();
                clearable |= node.hasClearable();
            }
            countView.setVisibility(View.VISIBLE);
            countView.setText((nativeSource ? "原生列表" : "备用列表")
                    + (showNotificationCount ? " · " + count : ""));
            applyClearAllState(clearable);
            return;
        }
        if (miniWindowMorphActive) {
            // 形变/启动期间应用/SystemUI 的列表刷新不能销毁 ModalHost 或重建列表。
            return;
        }
        // miniBar 启动小窗后的 DOWNPULL 退场期间，系统通知更新（例如打开目标应用时
        // 它自己清掉通知）不能让 setItems 立刻 destroy 掉正在跑的退场；最新数据先不处理，
        // 退出完成/启动后的延迟 dismiss 会请求刷新并拿到最新快照。
        if (modalHost != null && modalHostExiting && "DOWNPULL".equals(managedExitMode)) {
            return;
        }
        exitManageMode(false);
        String suppressedRemovalKey = suppressRemovalAnimationKey;
        suppressRemovalAnimationKey = null;
        if (items == null) items = new ArrayList<>();
        items = applyMediaPin(items);
        if (externalExiting > 0) {
            // 正在播放外部删除过渡动画：记下最新数据，等动画结束再重建列表
            pendingItems = new ArrayList<>(items);
            return;
        }
        if (lastItems != null && tryLiveUpdateProgress(items)) return;
        if (lastItems != null && tryLiveRebindChanged(items)) return;
        if (lastItems != null && sameData(lastItems, items)) return;
        if (lastItems != null && !lastItems.isEmpty()
                && !isOnlySuppressedRemoval(items, suppressedRemovalKey)
                && shouldAnimateRemoval(items) && startExternalExit(items)) {
            return;
        }
        rebuildWithEnter(items);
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

    private void rebuildWithEnter(List<DataStore.Item> items) {
        Set<String> oldKeys = new HashSet<>();
        Set<String> oldPkgs = new HashSet<>();
        if (lastItems != null) {
            for (DataStore.Item it : lastItems) {
                if (it.key != null) oldKeys.add(it.key);
                if (it.pkg != null) oldPkgs.add(it.pkg);
            }
        }
        Set<String> enterKeys = new HashSet<>();
        Set<String> enterPkgs = new HashSet<>();
        for (DataStore.Item it : items) {
            if (it.key != null && !oldKeys.contains(it.key)) enterKeys.add(it.key);
            if (it.pkg != null && !oldPkgs.contains(it.pkg)) enterPkgs.add(it.pkg);
        }
        // 新通知是否插入在“已有通知的中间”（列表中排在它后面还有旧通知 → 需要先腾出位置再缩放出现）
        Set<String> midEnterKeys = new HashSet<>();
        if (lastItems != null && !lastItems.isEmpty()) {
            // 从后往前扫：只有“索引更大的位置还有旧通知”的新行才需要让下面的旧行腾位。
            // 注意不能拿“尚未处理完的 oldKeys”判断，那实际表示新行上方还有旧通知，方向相反。
            boolean hasOldBelow = false;
            for (int i = items.size() - 1; i >= 0; i--) {
                DataStore.Item it = items.get(i);
                if (it == null || it.key == null) continue;
                if (!oldKeys.contains(it.key)) {
                    if (hasOldBelow) midEnterKeys.add(it.key);
                } else {
                    hasOldBelow = true;
                }
            }
        }
        rebuild(items, enterKeys, enterPkgs, midEnterKeys);
    }

    /** 数据完全一致时不重建列表（避免无意义的闪烁/打断动画）。 */
    private static boolean sameData(List<DataStore.Item> a, List<DataStore.Item> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            DataStore.Item x = a.get(i);
            DataStore.Item y = b.get(i);
            if (x == null || y == null) {
                if (x != y) return false;
                continue;
            }
            if (!TextUtils.equals(x.key, y.key)
                    || !TextUtils.equals(x.pkg, y.pkg)
                    || !TextUtils.equals(x.title, y.title)
                    || !TextUtils.equals(x.text, y.text)
                    || !TextUtils.equals(x.appLabel, y.appLabel)
                    || x.time != y.time
                    || x.clearable != y.clearable
                    || x.ongoing != y.ongoing
                    || x.isMedia != y.isMedia
                    || x.progress != y.progress
                    || x.progressMax != y.progressMax
                    || x.progressIndeterminate != y.progressIndeterminate
                    || !TextUtils.equals(x.styleSig, y.styleSig)
                    || !TextUtils.equals(x.expandedSig, y.expandedSig)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 进度通知实时刷新：只有标题/正文/进度值/最大值/确定态变化，且列表结构与顺序都没变时，
     * 直接更新已有 ProgressBar 和文字，不重建任何行，避免每 250ms 一次整表重排、闪烁或打断回复输入。
     * 任一结构字段变化、或该项没有已绑定的进度条（如分组当前折叠）时返回 false，交给常规重建。
     */
    private boolean tryLiveUpdateProgress(List<DataStore.Item> items) {
        List<DataStore.Item> old = lastItems;
        if (old == null || old.size() != items.size()) {
            return false;
        }
        boolean anyChange = false;
        for (int i = 0; i < old.size(); i++) {
            DataStore.Item x = old.get(i);
            DataStore.Item y = items.get(i);
            if (x == null || y == null) {
                if (x != y) return false;
                continue;
            }
            if (!TextUtils.equals(x.key, y.key)
                    || !TextUtils.equals(x.pkg, y.pkg)
                    || !TextUtils.equals(x.appLabel, y.appLabel)
                    || x.clearable != y.clearable
                    || x.ongoing != y.ongoing
                    || !TextUtils.equals(x.styleSig, y.styleSig)) {
                return false;
            }
            if (x.isMedia || y.isMedia) {
                if (!x.isMedia || !y.isMedia) return false;
                // 媒体会话的原始位置随通知刷新（部分播放器约每 500ms 一次），不能在 UI 重建列表。
                // 播放/暂停、歌曲、时长等结构信息已进入 styleSig；只有位置/倍率/时间戳可原位刷新。
                x.mediaPositionMs = y.mediaPositionMs;
                x.mediaSpeed = y.mediaSpeed;
                x.mediaUpdateRealtime = y.mediaUpdateRealtime;
                continue;
            }
            // 应用每 notify 一次，StatusBarNotification.getPostTime() 都可能刷新；进度通知的标题行
            // 不显示时间，不能因此拒绝原位更新。但非进度通知的 time 变化仍走重建以更新时间文本。
            boolean timeDiff = x.time != y.time;
            boolean liveDiff = !TextUtils.equals(x.title, y.title)
                    || !TextUtils.equals(x.text, y.text)
                    || x.progress != y.progress
                    || x.progressMax != y.progressMax
                    || x.progressIndeterminate != y.progressIndeterminate;
            if (liveDiff || timeDiff) {
                ProgressRef ref = y.key == null ? null : progressRefs.get(y.key);
                boolean hasRef = ref != null && ref.bar != null;
                if (!hasRef) {
                    // 迁移后进度通知走原生模板（没有 ProgressRef）：从列表 row 里找模板的 ProgressBar。
                    View rv = y.key == null ? null : rowViews.get(y.key);
                    if (rv == null || findProgressBarView(rv) == null) return false;
                }
                anyChange = true;
            }
        }
        if (!anyChange) return true;
        for (int i = 0; i < old.size(); i++) {
            DataStore.Item x = old.get(i);
            DataStore.Item y = items.get(i);
            if (x == null || y == null) continue;
            if (x.isMedia || y.isMedia) continue;
            // 新快照的 Item 是全新对象，展开态签名是 UI 状态，不属于数据变化。
            y.expandedSig = x.expandedSig;
            boolean timeDiff = x.time != y.time;
            boolean liveDiff = !TextUtils.equals(x.title, y.title)
                    || !TextUtils.equals(x.text, y.text)
                    || x.progress != y.progress
                    || x.progressMax != y.progressMax
                    || x.progressIndeterminate != y.progressIndeterminate;
            if (!liveDiff && !timeDiff) continue;
            // RowTouch / 按钮回调持有的是建行时的旧 Item；同步这些实时字段，避免回调看到过期标题或进度。
            x.time = y.time;
            x.title = y.title;
            x.text = y.text;
            x.progress = y.progress;
            x.progressMax = y.progressMax;
            x.progressIndeterminate = y.progressIndeterminate;
            ProgressRef ref2 = y.key == null ? null : progressRefs.get(y.key);
            if (ref2 != null && ref2.bar != null) {
                applyProgressFields(ref2, y);
            } else {
                View rv = y.key == null ? null : rowViews.get(y.key);
                if (rv != null) applyNativeProgressRowLive(rv, y);
            }
        }
        lastItems = new ArrayList<>(items);
        return true;
    }

    /** 原生模板列表 row 的进度原位刷新：模板 ProgressBar + id=title/text 的 TextView。 */
    private void applyNativeProgressRowLive(View row, DataStore.Item item) {
        try {
            applyProgressToProgressBars(row, item);
            android.content.res.Resources res = findSysuiResources(row);
            if (res == null) return;
            int titleId = res.getIdentifier("title", "id", "com.android.systemui");
            int textId = res.getIdentifier("text", "id", "com.android.systemui");
            if (titleId != 0) setTextByIdRecursive(row, titleId, item.title);
            if (textId != 0) setTextByIdRecursive(row, textId, item.text);
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "native progress row live update failed", t);
        }
    }

    private static final String NATIVE_TEMPLATE_ROW_TAG = "mergeshade:nativeTemplateRow";

    /**
     * 层2：同一 row 对象上的 content 重绑（对应原生 NotificationRowContentBinder.bindContent）。
     * 不删 rowViews 里的 holder（= 原生的同一个 ExpandableNotificationRow 对象）：只把 holder 里的
     * 模板 content 换成按新 Item 由 NativeCardFactory 重新构建 view 并重新 wrap。
     * 条件：列表 key 顺序/数量不变，且所有有变化的行都是 native-template 单行。
     */
    private boolean tryLiveRebindChanged(List<DataStore.Item> items) {
        List<DataStore.Item> old = lastItems;
        if (old == null || old.size() != items.size()) return false;
        List<Integer> changed = new ArrayList<>();
        for (int i = 0; i < old.size(); i++) {
            DataStore.Item x = old.get(i);
            DataStore.Item y = items.get(i);
            if (x == null || y == null) {
                if (x != y) return false;
                continue;
            }
            if (!TextUtils.equals(x.key, y.key)) return false;
            if (!itemEqualForRebind(x, y)) changed.add(i);
        }
        if (changed.isEmpty()) return true;
        for (int i : changed) {
            DataStore.Item y = items.get(i);
            View rv = y.key == null ? null : rowViews.get(y.key);
            if (!isNativeTemplateRow(rv) || !useNativeTemplateCard(y)) return false;
        }
        for (int i : changed) {
            DataStore.Item x = old.get(i);
            DataStore.Item y = items.get(i);
            View rv = rowViews.get(y.key);
            if (!rebindNativeTemplateRow(rv, y)) return false;
            y.expandedSig = x.expandedSig;
        }
        lastItems = new ArrayList<>(items);
        return true;
    }

    private static boolean itemEqualForRebind(DataStore.Item x, DataStore.Item y) {
        return TextUtils.equals(x.pkg, y.pkg)
                && TextUtils.equals(x.title, y.title)
                && TextUtils.equals(x.text, y.text)
                && TextUtils.equals(x.appLabel, y.appLabel)
                && x.time == y.time
                && x.clearable == y.clearable
                && x.ongoing == y.ongoing
                && x.isMedia == y.isMedia
                && x.progress == y.progress
                && x.progressMax == y.progressMax
                && x.progressIndeterminate == y.progressIndeterminate
                && TextUtils.equals(x.styleSig, y.styleSig);
    }

    private static boolean isNativeTemplateRow(View v) {
        return v != null && NATIVE_TEMPLATE_ROW_TAG.equals(v.getTag());
    }

    private boolean rebindNativeTemplateRow(View holder, DataStore.Item item) {
        if (!(holder instanceof ListNotificationRow) && !(holder instanceof FrameLayout)) return false;
        try {
            View nv = NativeCardFactory.buildContent(getContext(), item);
            if (nv == null) return false;
            applyImAvatarDisplayModeToNative(nv, item);
            NativeViewWrapperLite wrapper = NativeViewWrapperLite.wrap(nv, item);
            final DataStore.Item it = item;
            if (holder instanceof ListNotificationRow) {
                ListNotificationRow lr = (ListNotificationRow) holder;
                lr.setListContent(nv, wrapper);
                lr.setOnClickListener(v -> listener.onClick(it));
            } else {
                FrameLayout h = (FrameLayout) holder;
                h.removeAllViews();
                h.addView(nv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                h.setOnClickListener(v -> listener.onClick(it));
            }
            View.OnTouchListener otl = rowTouchMap.get(holder);
            if (otl instanceof RowTouch) ((RowTouch) otl).updateItem(item);
            rowItems.put(holder, item);
            holder.requestLayout();
            return true;
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "native template row rebind failed pkg=" + item.pkg, t);
            return false;
        }
    }

    /** 列表可见且确实有通知消失时，才值得播放删除过渡动画。 */
    private boolean shouldAnimateRemoval(List<DataStore.Item> items) {
        if (lastItems == null) return false;
        if (getParent() == null || getVisibility() != View.VISIBLE
                || getAlpha() < 0.05f || getWindowToken() == null) return false;
        Set<String> newKeys = new HashSet<>();
        for (DataStore.Item it : items) {
            if (it.key != null) newKeys.add(it.key);
        }
        for (DataStore.Item it : lastItems) {
            if (it.key != null && !newKeys.contains(it.key)) return true;
        }
        return false;
    }

    /** 本次 setItems 若只少了已由模态 DISABLE 动画移走的那个 key，则跳过列表补位动画。 */
    private boolean isOnlySuppressedRemoval(List<DataStore.Item> items, String suppressedKey) {
        if (suppressedKey == null || lastItems == null) return false;
        Set<String> newKeys = new HashSet<>();
        for (DataStore.Item it : items) {
            if (it != null && it.key != null) newKeys.add(it.key);
        }
        int missing = 0;
        for (DataStore.Item it : lastItems) {
            if (it == null || it.key == null || newKeys.contains(it.key)) continue;
            missing++;
            if (!suppressedKey.equals(it.key)) return false;
        }
        return missing > 0;
    }

    /**
     * 非手势删除（App 自己取消、其他路径清除等）：先让被删的行/分组淡出并收起高度，
     * 其余通知随列表高度收缩平滑上移，动画结束后再用最新数据重建。
     */
    private boolean startExternalExit(List<DataStore.Item> items) {
        Set<String> newKeys = new HashSet<>();
        Set<String> newPkgs = new HashSet<>();
        for (DataStore.Item it : items) {
            if (it.key != null) newKeys.add(it.key);
            if (it.pkg != null) newPkgs.add(it.pkg);
        }
        int started = 0;
        for (GroupNode node : new ArrayList<>(groupNodes.values())) {
            if (node.block == null || node.block.getParent() == null) continue;
            boolean groupGone = node.pkg == null || !newPkgs.contains(node.pkg);
            if (groupGone) {
                if (animateCollapse(node.block)) started++;
                continue;
            }
            boolean allOldGone = !node.keys.isEmpty();
            for (String k : node.keys) {
                if (newKeys.contains(k)) {
                    allOldGone = false;
                    break;
                }
            }
            if (allOldGone) {
                if (animateCollapse(node.block)) started++;
                continue;
            }
            if (node.expanded && node.rowsWrap != null && node.rowsWrap.getVisibility() == View.VISIBLE) {
                for (String k : node.keys) {
                    if (newKeys.contains(k)) continue;
                    View row = rowViews.get(k);
                    if (row != null && animateCollapse(row)) started++;
                }
            }
        }
        if (started <= 0) return false;
        pendingItems = new ArrayList<>(items);
        // 看门狗：万一某个高度动画异常未回调，1.4s 后强制收尾，避免 externalExiting 卡住导致长按失效
        removeCallbacks(exitWatchdog);
        postDelayed(exitWatchdog, 1400);
        return true;
    }

    private final Runnable exitWatchdog = new Runnable() {
        @Override
        public void run() {
            if (externalExiting <= 0 && pendingItems == null) return;
            android.util.Log.w(MergeShadeModule.TAG, "exit watchdog: force finish, exiting=" + externalExiting);
            abortExitAnimations();
            if (!isManaging()) finishPendingExit();
        }
    };

    private void abortExitAnimations() {
        List<ValueAnimator> ex = new ArrayList<>(exitAnimators.values());
        exitAnimators.clear();
        for (ValueAnimator a : ex) {
            try {
                a.cancel();
            } catch (Throwable ignored) {
            }
        }
        externalExiting = 0;
    }

    /** 让一个列表条目（或分组块）高度收缩到 0 并淡出，驱动下方条目平滑补位。 */
    private boolean animateCollapse(final View view) {
        if (view == null || view.getParent() == null) return false;
        // 注意：滑出动画结束后行的 alpha 为 0、translationX 已飞出，但 visibility 仍是 VISIBLE，
        // 必须允许它进入这里把高度收到 0（否则重建时下方行会瞬移）。
        if (!(view.getLayoutParams() instanceof LinearLayout.LayoutParams)) return false;
        final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) view.getLayoutParams();
        final int startH = view.getHeight();
        if (startH <= 0) return false;
        view.animate().cancel();
        view.setTranslationY(0f);
        view.setOnTouchListener(null);
        view.setClickable(false);
        final int startBM = lp.bottomMargin;
        lp.height = startH;
        view.requestLayout();

        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(230);
        anim.setInterpolator(new DecelerateInterpolator(1.4f));
        final float startAlpha = view.getAlpha();
        anim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            float inv = 1f - f;
            lp.height = Math.max(0, Math.round(startH * inv));
            lp.bottomMargin = Math.round(startBM * inv);
            // 已经滑出去（alpha=0）的行不把它淡回来
            if (startAlpha > 0.01f) view.setAlpha(startAlpha * inv);
            view.requestLayout();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (exitAnimators.remove(view) == null) return; // 已被取消
                view.setVisibility(View.GONE);
                if (externalExiting > 0) externalExiting--;
                if (externalExiting == 0) finishPendingExit();
            }
        });
        exitAnimators.put(view, anim);
        externalExiting++;
        anim.start();
        return true;
    }

    private void finishPendingExit() {
        List<DataStore.Item> items = pendingItems;
        pendingItems = null;
        externalExiting = 0;
        if (items == null || isManaging()) return;
        rebuildWithEnter(items);
    }

    private static void cancelViewAnimations(View v) {
        if (v == null) return;
        // v.animate() 会懒创建 ViewPropertyAnimator。旧实现对每个重建前的 View 都调用一次，
        // 即使它从未做过动画，也会留下上万个 animator；先看属性是否偏离静止值，只取消真正动过的。
        if (v.getAlpha() != 1f || v.getScaleX() != 1f || v.getScaleY() != 1f
                || v.getTranslationX() != 0f || v.getTranslationY() != 0f || v.getRotation() != 0f) {
            v.animate().cancel();
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                cancelViewAnimations(g.getChildAt(i));
            }
        }
    }

    private void rebuild(List<DataStore.Item> items, Set<String> enterKeys, Set<String> enterPkgs) {
        rebuild(items, enterKeys, enterPkgs, java.util.Collections.<String>emptySet());
    }

    private void rebuild(List<DataStore.Item> items, Set<String> enterKeys, Set<String> enterPkgs,
                         Set<String> midEnterKeys) {
        cancelPendingEnterAnimation();
        // 重建列表前停掉旧退出/入场动画，避免旧动画继续驱动已移除的视图
        removeCallbacks(exitWatchdog);
        abortExitAnimations();
        pendingItems = null;
        busyRows = 0;
        for (int i = 0; i < listContainer.getChildCount(); i++) {
            cancelViewAnimations(listContainer.getChildAt(i));
        }
        listContainer.removeAllViews();
        rowViews.clear();
        rowTitleViews.clear();
        rowBodyViews.clear();
        rowBodyExpandedViews.clear();
        rowItems.clear();
        groupNodes.clear();
        richRefs.clear();
        progressRefs.clear();
        rowActions.clear();
        // RowTouch.value 强引用已移除的旧行；不清理会让 WeakHashMap 退化成“永久强持有所有历史卡片”。
        rowTouchMap.clear();
        stopMediaTicker();
        mediaRefs.clear();

        int n = items.size();
        countView.setVisibility(showNotificationCount ? View.VISIBLE : View.GONE);
        countView.setText(showNotificationCount && n > 0 ? String.valueOf(n) : "");
        boolean anyItemClearable = false;
        for (DataStore.Item it : items) {
            if (it.clearable) {
                anyItemClearable = true;
                break;
            }
        }
        applyClearAllState(anyItemClearable && n > 0);

        if (n == 0) {
            TextView empty = new TextView(getContext());
            empty.setText("暂无通知");
            empty.setTextColor(0x99FFFFFF);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            empty.setGravity(Gravity.CENTER);
            empty.setShadowLayer(Math.max(1f, dpF(3)), 0, dpF(1), 0x66000000);
            listContainer.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)));
            scrollView.scrollTo(0, 0);
            lastItems = new ArrayList<>(items);
            return;
        }

        int savedScrollY = scrollView.getScrollY();

        // 按应用包名分组（保持时间倒序的首次出现顺序）
        LinkedHashMap<String, List<DataStore.Item>> groups = new LinkedHashMap<>();
        for (DataStore.Item item : items) {
            // 媒体控件通知独立成最顶层卡片，不和同一 APP 的其他通知一起收进分组摘要。
            String key = isMediaNotification(item)
                    ? "\u0000media:" + (item.key == null ? String.valueOf(System.identityHashCode(item)) : item.key)
                    : (item.pkg == null ? "" : item.pkg);
            List<DataStore.Item> g = groups.get(key);
            if (g == null) {
                g = new ArrayList<>();
                groups.put(key, g);
            }
            g.add(item);
        }

        for (Map.Entry<String, List<DataStore.Item>> e : groups.entrySet()) {
            List<DataStore.Item> group = e.getValue();
            if (group.size() == 1) {
                DataStore.Item it = group.get(0);
                // 普通状态：不显示第一行 APP 名称（只在长按进入管理态时把 [APP名] 拼在标题后）
                View row = createRow(it, false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = ListMetrics.paddingBetweenElements(getContext());
                listContainer.addView(row, lp);
                if (it.key != null) rowViews.put(it.key, row);
                GroupNode node = new GroupNode();
                // 媒体通知的 groups key 是独立的 "\0media:..."（不进同包分组），但删除动画
                // 需要用真实包名判断“这个 APP 是否还有通知”，否则任何其他通知消失时都会把
                // 媒体卡片当成整组已消失而折叠一瞬间。
                node.pkg = it.pkg != null ? it.pkg : e.getKey();
                node.block = row;
                node.expanded = false;
                if (it.key != null) node.keys.add(it.key);
                groupNodes.put(e.getKey(), node);
            } else {
                addGroup(e.getKey(), group);
            }
        }

        final int targetScroll = savedScrollY;
        scrollView.post(() -> scrollView.scrollTo(0, targetScroll));
        lastItems = new ArrayList<>(items);

        if ((enterKeys != null && !enterKeys.isEmpty())
                || (enterPkgs != null && !enterPkgs.isEmpty())) {
            startEnterAnimations(enterKeys, enterPkgs, midEnterKeys);
        }
        startMediaTicker();
    }

    /** 「全部清除」始终显示；没有可清除通知时置灰且点击无效。 */
    private void applyClearAllState(boolean enabled) {
        clearAllEnabled = enabled;
        clearAllBtn.setVisibility(View.VISIBLE);
        clearAllBtn.setTextColor(enabled ? 0xFFFFFFFF : 0x59FFFFFF);
        clearAllBg.setColor(enabled ? 0x2EFFFFFF : 0x0FFFFFFF);
        clearAllBg.setStroke(Math.max(1, dp(1)), enabled ? 0x59FFFFFF : 0x1FFFFFFF);
    }

    private void cancelPendingEnterAnimation() {
        if (pendingEnterPreDraw == null) return;
        ViewTreeObserver vto = getViewTreeObserver();
        if (vto.isAlive()) vto.removeOnPreDrawListener(pendingEnterPreDraw);
        pendingEnterPreDraw = null;
    }

    private void startEnterAnimations(final Set<String> enterKeys, final Set<String> enterPkgs,
                                      final Set<String> midEnterKeys) {
        if (getVisibility() != View.VISIBLE || getAlpha() < 0.05f) return;
        cancelPendingEnterAnimation();
        // rebuild 刚结束，子视图还没 measure/layout（height == 0）。必须在首帧真正绘制之前
        // （OnPreDraw）就设置旧行的临时 translationY；post 会在首帧已以新位置画过之后才运行，
        // 造成最下面旧通知先闪现在新位置、再被移回上方开始让位动画。
        pendingEnterPreDraw = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                pendingEnterPreDraw = null;
                ViewTreeObserver vto = getViewTreeObserver();
                if (vto.isAlive()) vto.removeOnPreDrawListener(this);
                if (getVisibility() != View.VISIBLE || getAlpha() < 0.05f) return true;
                // 先收集本次所有新出现的顶层视图（新单行 + 新分组块），作为同一个插入集合。
                // 这样后续计算让位时能跳过彼此，不会把同帧出现的另一条新通知也当成旧行平移，
                // 更不会出现后处理的 ViewPropertyAnimator.cancel() 把先前让位位移取消后遗留错位的重叠。
                Set<View> animated = new HashSet<>();
                List<View> entering = new ArrayList<>();
                if (enterPkgs != null) {
                    for (String pkg : enterPkgs) {
                        GroupNode node = groupNodes.get(pkg);
                        if (node == null || node.block == null) continue;
                        View block = node.block;
                        if (block.getParent() == null || block.getHeight() <= 0) continue;
                        // 新包名的“单条通知”也会同时出现在 enterKeys 中，交给统一的单行路径。
                        boolean singleRowHandledByKey = node.keys.size() == 1
                                && enterKeys != null && enterKeys.contains(node.keys.get(0))
                                && rowViews.get(node.keys.get(0)) == block;
                        if (singleRowHandledByKey) continue;
                        if (animated.add(block)) entering.add(block);
                    }
                }
                if (enterKeys != null) {
                    for (String key : enterKeys) {
                        View v = rowViews.get(key);
                        if (v == null || v.getParent() == null || v.getHeight() <= 0) continue;
                        if (!isShownUpTo(v)) continue; // 折叠分组里未显示的行不做入场动画
                        if (animated.add(v)) entering.add(v);
                    }
                }
                for (View v : entering) {
                    String key = keyOfView(v);
                    boolean inMiddle = key != null && midEnterKeys != null && midEnterKeys.contains(key);
                    if (key == null) inMiddle = hasFollowingSibling(v);
                    animateEnterScaled(v, inMiddle, animated);
                }
                return true;
            }
        };
        getViewTreeObserver().addOnPreDrawListener(pendingEnterPreDraw);
    }

    private boolean hasFollowingSibling(View v) {
        ViewParent p = v.getParent();
        if (!(p instanceof ViewGroup)) return false;
        ViewGroup vg = (ViewGroup) p;
        int idx = vg.indexOfChild(v);
        return idx >= 0 && idx < vg.getChildCount() - 1;
    }

    private String keyOfView(View v) {
        for (Map.Entry<String, View> e : rowViews.entrySet()) {
            if (e.getValue() == v) return e.getKey();
        }
        return null;
    }

    private boolean isShownUpTo(View v) {
        View cur = v;
        while (cur != null && cur != this) {
            if (cur.getVisibility() != View.VISIBLE) return false;
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return cur == this;
    }

    private void animateEnter(View v) {
        v.setAlpha(0f);
        v.setTranslationY(-dpF(10));
        v.animate().alpha(1f).translationY(0f).setDuration(200)
                .setInterpolator(new DecelerateInterpolator(1.4f)).start();
    }

    /**
     * 新通知入场（仿原生 StackStateAnimator 的 newAddChildren）：
     *  - 该行占位已在 rebuild 里就位，下方旧行已被推下——这里只做「从 0.6 缩放起来 + 淡入」；
     *  - 插入在中间时延迟 ~90ms 起步，让下方旧行的让位先动起来，再出现新卡片。
     */
    private void animateEnterScaled(View v, final boolean inMiddle, final Set<View> enteringViews) {
        if (v.getWidth() <= 0 || v.getHeight() <= 0) return;
        v.animate().cancel();
        // 该 View 如果同时被同帧另一个新通知当作 sibling 平移到上方，必须先清掉那个临时位移；
        // 否则 cancel() 会取消归位动画并把它永久留在偏移位置，和上方新卡片重叠。
        v.setTranslationY(0f);
        v.setPivotX(v.getWidth() * 0.5f);
        v.setPivotY(v.getHeight() * 0.5f);
        v.setScaleX(0.6f);
        v.setScaleY(0.6f);
        v.setAlpha(0f);
        if (inMiddle) {
            // 插入中间：先把下方旧行（从 v 的下边界开始）临时平移下来“腾位”，再让它们随新卡片出现归位。
            // 取 v 所在的父容器，找到 v 后面所有兄弟节点。
            ViewParent parent = v.getParent();
            if (parent instanceof ViewGroup && v.getLayoutParams() != null) {
                ViewGroup vg = (ViewGroup) parent;
                int idx = vg.indexOfChild(v);
                int shift = Math.max(1, v.getHeight());
                for (int i = idx + 1; i < vg.getChildCount(); i++) {
                    View sib = vg.getChildAt(i);
                    // 同帧新出现的其他卡片/分组块保持在自己的最终位置，仅做自身缩放淡入；
                    // 只让“之前就存在”的旧行从旧位置滑回新位置。
                    if (enteringViews != null && enteringViews.contains(sib)) continue;
                    // 先停在旧位置（上方），再滑到新位置。用 -= 以支持同一帧插入多条新通知时累计让位。
                    sib.setTranslationY(sib.getTranslationY() - shift);
                    sib.animate().translationY(0f)
                            .setDuration(220)
                            .setStartDelay(0)
                            .setInterpolator(new DecelerateInterpolator(1.6f))
                            .start();
                }
            }
        }
        v.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setStartDelay(inMiddle ? 90 : 0)
                .setDuration(inMiddle ? 220 : 180)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
    }

    // ---------------------------------------------------------------- 分组

    private void addGroup(final String pkg, final List<DataStore.Item> group) {
        final Context ctx = getContext();
        final LinearLayout block = new LinearLayout(ctx);
        block.setOrientation(LinearLayout.VERTICAL);
        final GroupNode node = new GroupNode();
        node.pkg = pkg;
        node.block = block;

        final LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(4), 0, dp(6));
        header.setClickable(true);

        TextView label = new TextView(ctx);
        String appName = group.get(0).appLabel == null ? "" : group.get(0).appLabel;
        label.setText(appName + "(" + group.size() + ")");
        label.setTextColor(0xFFFFFFFF);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setShadowLayer(Math.max(2f, dpF(5)), 0, dpF(1), 0x66000000);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final FrameLayout pill = new FrameLayout(ctx);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.RECTANGLE);
        pillBg.setCornerRadius(dpF(15));
        pillBg.setColor(0x1FFFFFFF);
        pillBg.setStroke(Math.max(1, dp(1)), 0x55FFFFFF);
        pill.setBackground(pillBg);
        final ChevronView chevron = new ChevronView(ctx);
        FrameLayout.LayoutParams chevLp = new FrameLayout.LayoutParams(dp(18), dp(18));
        chevLp.gravity = Gravity.CENTER;
        pill.addView(chevron, chevLp);
        header.addView(pill, new LinearLayout.LayoutParams(dp(48), dp(30)));

        final boolean expanded = Boolean.TRUE.equals(expandedGroups.get(pkg));
        chevron.setRotation(expanded ? 180f : 0f);
        block.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 关掉“始终显示”时，折叠态不显示标题栏（同原生：只有展开才显示）
        header.setVisibility(showGroupHeaderAlways || expanded ? View.VISIBLE : View.GONE);

        // 折叠态的一张摘要卡片：展示前两条通知的简要内容（标题 + 正文）
        final View summaryCard = createSummaryCard(group);
        // 摘要卡同样支持长按进入通知管理：点按展开/折叠，长按管理整个分组
        DataStore.Item groupItem = new DataStore.Item();
        groupItem.pkg = pkg;
        groupItem.appLabel = group.get(0).appLabel;
        groupItem.title = group.get(0).title;
        groupItem.text = "";
        // 折叠摘要卡：只有组内全部通知都可清除时才允许划掉整组；
        // 只要有一条常驻/不可清除通知，整组都不可删除（滑动回弹）
        boolean groupClearable = !group.isEmpty();
        for (DataStore.Item gi : group) {
            if (!gi.clearable) {
                groupClearable = false;
                break;
            }
        }
        groupItem.clearable = groupClearable;
        // 单击/长按都展开分组，左右滑动删除整组（不可删时回弹）
        RowTouch summaryTouch = new RowTouch(summaryCard, groupItem, true,
                () -> toggleGroup(pkg, block, chevron),
                () -> toggleGroup(pkg, block, chevron),
                true);
        rowTouchMap.put(summaryCard, summaryTouch);
        summaryCard.setOnTouchListener(summaryTouch);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = 0;
        block.addView(summaryCard, slp);
        summaryCard.setVisibility(expanded ? View.GONE : View.VISIBLE);

        // 展开态的独立通知卡片（放进一个可做高度动画的容器）
        final LinearLayout rowsWrap = new LinearLayout(ctx);
        rowsWrap.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < group.size(); i++) {
            DataStore.Item it = group.get(i);
            View row = createRow(it, false);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = ListMetrics.paddingBetweenElements(ctx);
            rowsWrap.addView(row, rlp);
            if (it.key != null) {
                rowViews.put(it.key, row);
                node.keys.add(it.key);
            }
        }
        node.header = header;
        node.rowsWrap = rowsWrap;
        node.expanded = expanded;
        LinearLayout.LayoutParams rwlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        block.addView(rowsWrap, rwlp);
        rowsWrap.setVisibility(expanded ? View.VISIBLE : View.GONE);
        if (!expanded) {
            rwlp.height = 0;
        }

        header.setOnClickListener(v -> toggleGroup(pkg, block, chevron));
        // 标题栏自身只有点击处理、没有 RowTouch。正常情况下 ScrollView 会拦截纵向拖动；
        // 但折叠动画后曾出现拦截不生效，起手在标题栏就无法滚动。这里像卡片一样补一条
        // 纯纵向的手势转交：没超过阈值时不消费，点击展开/折叠保持原样。
        header.setOnTouchListener(new GroupHeaderDragTouch());

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = ListMetrics.paddingBetweenElements(ctx);
        listContainer.addView(block, blp);
        groupNodes.put(pkg, node);
    }

    /** 分组标题栏上的纵向手势转交；只接管明显纵向的拖动，普通点按仍交给 OnClickListener。 */
    private final class GroupHeaderDragTouch implements View.OnTouchListener {
        private final float slop = ViewConfiguration.get(getContext()).getScaledPagingTouchSlop();
        private float downX;
        private float downY;
        private boolean handedOff;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    handedOff = false;
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (handedOff) {
                        scrollView.handleRowDragEvent(ev);
                        return true;
                    }
                    float dx = ev.getRawX() - downX;
                    float dy = ev.getRawY() - downY;
                    if (Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) {
                        handedOff = true;
                        v.cancelLongPress();
                        v.setPressed(false);
                        scrollView.handleRowDragDown();
                        scrollView.handleRowDragEvent(ev);
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP:
                    if (handedOff) {
                        scrollView.handleRowDragEvent(ev);
                        handedOff = false;
                        return true;
                    }
                    return false;
                case MotionEvent.ACTION_CANCEL:
                    if (handedOff) {
                        scrollView.handleRowDragEvent(ev);
                        handedOff = false;
                        return true;
                    }
                    return false;
                default:
                    if (handedOff) {
                        scrollView.handleRowDragEvent(ev);
                        return true;
                    }
                    return false;
            }
        }
    }

    /** 折叠分组摘要卡片：应用图标(+数量角标) + 最多两行「标题 正文」。 */
    private View createSummaryCard(final List<DataStore.Item> group) {
        final Context ctx = getContext();
        final LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(12), ListMetrics.contentMarginEnd(ctx), dp(12));
        card.setBackground(cardBackground());
        card.setClickable(true);
        card.setFocusable(true);
        // 角标要有一部分伸到圆角矩形外（模仿原生样式）：卡片与图标容器都不裁剪子视图
        card.setClipChildren(false);
        card.setClipToPadding(false);

        final DataStore.Item first = group.get(0);
        FrameLayout iconWrap = new FrameLayout(ctx);
        iconWrap.setClipChildren(false);
        iconWrap.setClipToPadding(false);
        ImageView icon = new ImageView(ctx);
        if (first.icon != null) icon.setImageDrawable(first.icon);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(40), dp(40));
        ilp.gravity = Gravity.CENTER;
        iconWrap.addView(icon, ilp);

        TextView badge = new TextView(ctx);
        badge.setText(String.valueOf(group.size()));
        badge.setTextColor(0xFF4A4D52);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(0xF2FFFFFF);
        badge.setBackground(badgeBg);
        // 角标：18dp 圆圈，整体向右上偏移（负 margin），使小圆圈有部分在圆角矩形之外。
        // 再从原位置向图标内侧（左下方向）各移半径的一半，让角标更贴近图标。
        int badgeSize = dp(18);
        int badgeRadius = badgeSize / 2;
        int inward = badgeRadius / 2;
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(badgeSize, badgeSize);
        blp.gravity = Gravity.TOP | Gravity.END;
        blp.topMargin = -badgeRadius + inward;
        blp.rightMargin = -badgeRadius + inward;
        iconWrap.addView(badge, blp);
        applyOvalBadgeShadow(badge, dpF(2.5f));
        // 图标容器允许角标溢出右上方（容器本身 40x40 与图标区域一致）
        LinearLayout.LayoutParams iwlp = new LinearLayout.LayoutParams(dp(40), dp(40));
        card.addView(iconWrap, iwlp);

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(13), 0, 0, 0);
        int lines = Math.min(2, group.size());
        for (int i = 0; i < lines; i++) {
            DataStore.Item it = group.get(i);
            TextView line = new TextView(ctx);
            line.setText(buildSummaryLine(it));
            line.setTextColor(0xF2FFFFFF);
            line.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            line.setSingleLine(true);
            line.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) llp.topMargin = dp(2);
            texts.addView(line, llp);
        }
        card.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return card;
    }

    /** 折叠通知数量角标：保留白色圆形轮廓，并用 View elevation 产生系统投影。 */
    private void applyOvalBadgeShadow(View badge, float elevation) {
        badge.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        badge.setElevation(elevation);
    }

    /**
     * IM 右下角 APP 角标：不再画固定白圆底，阴影轮廓直接跟随 APP 图标 Drawable 自身的形状；
     * 若图标无法提供 Outline（如普通位图），用接近原生自适应图标的圆角方形兜底。
     */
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

    private CharSequence buildSummaryLine(DataStore.Item it) {
        String t = it.title == null ? "" : it.title.trim();
        String tx = it.text == null ? "" : it.text.trim();
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (!t.isEmpty()) {
            int s = sb.length();
            sb.append(t);
            sb.setSpan(new StyleSpan(Typeface.BOLD), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (!tx.isEmpty()) {
            if (sb.length() > 0) sb.append(" ");
            sb.append(tx);
        }
        return sb;
    }

    private void toggleGroup(final String pkg, final LinearLayout block, final View chevron) {
        final View header = block.getChildAt(0);
        final View summary = block.getChildAt(1);
        final LinearLayout rowsWrap = block.getChildCount() > 2
                && block.getChildAt(2) instanceof LinearLayout ? (LinearLayout) block.getChildAt(2) : null;
        if (summary == null || rowsWrap == null) return;

        final boolean cur = Boolean.TRUE.equals(expandedGroups.get(pkg));
        final boolean expand = !cur;
        TouchTrace.ev("GROUP_TOGGLE", "pkg=" + pkg + " expand=" + expand
                + " blockW=" + block.getWidth() + " blockH=" + block.getHeight());
        expandedGroups.put(pkg, expand);
        GroupNode gn = groupNodes.get(pkg);
        if (gn != null) gn.expanded = expand;
        applyGroupState(header, summary, rowsWrap, chevron, expand);
        block.requestLayout();
        Log.i(MergeShadeModule.TAG, "group state applied pkg=" + pkg + " expanded=" + expand);
    }

    private void applyGroupState(View header, View summary, LinearLayout rowsWrap, View chevron, boolean expanded) {
        boolean showHeader = showGroupHeaderAlways || expanded;
        if (header != null) {
            header.setVisibility(showHeader ? View.VISIBLE : View.GONE);
            header.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
            header.setAlpha(1f);
        }
        if (expanded) {
            summary.setVisibility(View.GONE);
            summary.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
            rowsWrap.setVisibility(View.VISIBLE);
            rowsWrap.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
        } else {
            summary.setVisibility(View.VISIBLE);
            summary.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
            rowsWrap.setVisibility(View.GONE);
            rowsWrap.getLayoutParams().height = 0;
        }
        summary.setAlpha(1f);
        rowsWrap.setAlpha(1f);
        int childCount = rowsWrap.getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = rowsWrap.getChildAt(i);
            if (child == null) continue;
            child.setScaleX(1f);
            child.setScaleY(1f);
            child.setAlpha(1f);
            child.setTranslationY(0f);
            child.setTranslationZ(0f);
        }
        if (chevron != null) chevron.setRotation(expanded ? 180f : 0f);
        ViewParent p = summary.getParent();
        if (p instanceof View) ((View) p).requestLayout();
    }

    private float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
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
                    holder.setTag(NATIVE_TEMPLATE_ROW_TAG);
                    holder.setListContent(nativeView, wrapper);
                    holder.setOnClickListener(v -> listener.onClick(item));
                    // 2025 messaging 折叠模板自带的展开按钮（NotificationExpandButton，0x102032e）：
                    // 原生 NotificationContentView 会给它 set mExpandClickListener（点击展开通知）。
                    // 本工程把“展开”映射为进入模态 → 箭头点击 = 长按进入模态（beginManagePress）。
                    attachNativeExpandButtonClick(nativeView, holder, item);
                    RowTouch touch = new RowTouch(holder, item, true);
                    rowTouchMap.put(holder, touch);
                    holder.setOnTouchListener(touch);
                    return holder;
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "native card build failed pkg=" + item.pkg, t);
            }
        }
        final boolean mediaNotification = isMediaNotification(item);
        if (!showAppMeta && mediaNotification) {
            if (mediaControlStyle == ConfigStore.MEDIA_STYLE_MIUI) {
                return createMediaCard(item, false);
            }
            if (mediaControlStyle == ConfigStore.MEDIA_STYLE_ANDROID) {
                return createMediaCard(item, true);
            }
            if (mediaControlStyle == ConfigStore.MEDIA_STYLE_MINIMAL) {
                return createMinimalMediaCard(item);
            }
            // 不显示媒体控件：继续走普通通知布局；下面不再为媒体通知附加任何动作/进度。
        }
        // 富样式（实验性）：按需给卡片追加额外内容；不支持/关闭的样式走普通卡片
        final boolean rich = !mediaNotification && hasRichParts(item);
        final boolean progressOn = !mediaNotification && showsProgress(item);
        final ProgressRef progressRef = progressOn ? new ProgressRef() : null;
        // 只有“可回复”或“普通文字按钮”才把展开图标移到卡片右下；媒体通知仍走旧展开方式。
        final boolean replyOn = richReply && hasFreeFormReply(item);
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
        rowTitleViews.put(row, titleV);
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
        RowTouch touch = new RowTouch(row, item, true);
        rowTouchMap.put(row, touch);
        row.setOnTouchListener(touch);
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
            boolean waveAnimating = false;
            for (MediaUi ui : mediaRefs) {
                ui.refresh();
                if (ui.wave != null && ui.wave.isAnimating()) waveAnimating = true;
            }
            mediaTickerRunning = true;
            // 蛇形进度条在播放时让进度点也跟随约 30fps 更新，避免 250ms 一跳导致波浪终点卡顿。
            main.postDelayed(this, waveAnimating ? 33 : 250);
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

    /** 点击播放/暂停后先不让旧进度条起波浪，等系统回调触发的新卡片带来最终播放态再统一启动。 */
    private void holdMediaWave(String key, long millis) {
        if (key == null) return;
        long until = SystemClock.elapsedRealtime() + millis;
        for (MediaUi ui : mediaRefs) {
            if (key.equals(ui.key)) ui.waveHoldUntil = until;
        }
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
        return richProgress && item != null && item.progress >= 0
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
        if (item == null || item.actions == null || item.actions.isEmpty()) return false;
        if (hasFreeFormReply(item)) return richReply && richButtons;
        return richButtons;
    }

    /**
     * 这张卡片是否需要富样式布局（与普通卡不同）：
     * 有启用的按钮 / 启用的回复或无 RemoteInput 的 MessagingStyle / 图片 / 开启的媒体进度 / 进度条 /
     * 多行（Inbox）/ 聊天消息（Messaging，含回复）/ 启用的进度条。
     */
    private boolean hasRichParts(DataStore.Item item) {
        if (item == null) return false;
        if (btnRichOn(item)) return true;
        if (isMsgStyle(item) && richMessaging) return true;
        if (hasFreeFormReply(item) && richReply) return true;
        if (item.bigPicture != null && richPicture) return true;
        if (isMediaStyle(item) && richMedia) return true;
        if (isMediaStyle(item) && hasFreeFormReply(item) && richReply) return true;
        if (showsProgress(item)) return true;
        if (item.textLines != null && item.textLines.length > 0 && isInboxStyle(item) && richInbox) return true;
        return false;
    }

    /** 富样式卡片是否用自己的正文区（大图 / 多行 / 消息 / 回复），普通 text 不再重复显示。 */
    private boolean richHasOwnText(DataStore.Item item) {
        if (item == null) return false;
        if (item.bigPicture != null && richPicture) return true;
        if (isMsgStyle(item) && richMessaging) return true;
        if (item.textLines != null && item.textLines.length > 0 && isInboxStyle(item) && richInbox) return true;
        return false;
    }

    /** 卡片富样式区：进度条写入文字列（标题下方）；图片/多行/消息/按钮仍追加在卡片底部。 */
    private void buildRichBody(final DataStore.Item item, final LinearLayout card, final TextView titleV,
                               final LinearLayout texts, final ProgressRef progressRef,
                               final ActionUi actionUi) {
        boolean mediaOn = isMediaStyle(item) && richMedia;
        boolean replyOn = hasFreeFormReply(item) && richReply;
        int actionCount = btnRichOn(item) ? item.actions.size() : 0;

        // 1) 图片（BigPictureStyle）：卡片底部铺一张横向大图（原生在文字下方、圆角卡片内）
        if (item.bigPicture != null && richPicture) {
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
        if (item.textLines != null && item.textLines.length > 0 && isInboxStyle(item) && richInbox) {
            addInboxBlock(item, card, titleV);
        } else if (item.textLines != null && item.textLines.length > 1 && richInbox) {
            addInboxBlock(item, card, titleV);
        }

        // 4) MessagingStyle 消息行
        if (isMsgStyle(item) && item.messages != null && !item.messages.isEmpty() && richMessaging) {
            addMessagingBlock(item, card);
        }

        // 5) 按钮 / 回复 / 媒体控件：按开关追加在卡片底部
        if (actionCount > 0 || mediaOn || replyOn) {
            addActionsBlock(item, card, hasFreeFormReply(item) ? richReply && richButtons : richButtons, actionUi);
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
        if (replyish && richReply) {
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
        // 小米原生 / 安卓原生 / 基本功能 三个旧的自绘样式继续保留，由 createRow 的旧分支处理。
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
     * notification_action_bg（20dp 圆角、14dp 横向 padding、#1affffff 填充）、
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
            Resources sr = sc.getResources();
            int bgId = sr.getIdentifier("notification_action_bg", "drawable", "com.android.systemui");
            if (bgId != 0) {
                Drawable bg = sr.getDrawable(bgId, sc.getTheme());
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
            if (colorId != 0) btn.setTextColor(sr.getColor(colorId, sc.getTheme()));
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
        if (modalHostExiting || isManageExitingNow()) return;
        View found = wrap.findViewWithTag("reply_input");
        if (!(found instanceof EditText)) return;
        final EditText input = (EditText) found;
        // 旧 ManageLayer 的控制中心宿主窗口是 FLAG_ALT_FOCUSABLE_IM，不摘掉这个 flag 时
        // InputMethodManager 仍把 IME 目标留在桌面 Launcher 上。独立模态窗口没有这个 flag，
        // 不能再误改底下 NotificationShade 的 flags。
        if (modalHost == null) setHostImeAllowed(true);
        input.postDelayed(() -> {
            if (modalHostExiting || isManageExitingNow()) return;
            input.setFocusable(true);
            input.setFocusableInTouchMode(true);
            input.requestFocus();
            input.postDelayed(() -> {
                if (modalHostExiting || isManageExitingNow()) return;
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
        // 新模态是全屏独立窗口且 softInputMode=ADJUST_PAN，由 WindowManager 按 IME 做窗口平移；
        // 不能再把坐标当 NotificationShade 里的 overlay 去滚列表。
        if (modalHost != null) return;
        if (manageLayer != null && managedRow != null) {
            updateManagedImePosition();
        } else {
            scrollReplyIntoView(wrap);
        }
    }

    /** 逐帧跟随软键盘顶边：只在回复管理态生效；键盘收起时 wantedShift 回到 0，卡片先回长按初始位置。 */
    private final Runnable managedImeTracker = new Runnable() {
        @Override
        public void run() {
            if (!managedImeTracking) return;
            updateManagedImePosition();
            postOnAnimation(this);
        }
    };

    private void startManagedImeTracking() {
        if (managedImeTracking) return;
        managedImeTracking = true;
        postOnAnimation(managedImeTracker);
    }

    private void stopManagedImeTracking() {
        managedImeTracking = false;
        removeCallbacks(managedImeTracker);
    }

    /**
     * 可回复通知展开后的底部实时贴住软键盘顶边（可盖住下方小圆片）：
     *  - 基准位置 = 长按进入管理态后的位置（managedBaseRowTop - lift，高度 managedExpandedHeight）；
     *  - wantedShift = max(0, 基准底边 + 12dp - 当前可见窗口底边)；
     *  - 键盘动画每一帧/软键盘高度变化都会重算；键盘收起时 wantedShift 回到 0，
     *    卡片先回到长按位置，而不是直接跳回列表；
     *  - 卡片与圆片一起上移，圆片会被键盘遮住（这是允许的），不与键盘比高度。
     */
    private void updateManagedImePosition() {
        if (modalHost != null) {
            updateModalHostImePosition();
            return;
        }
        final View row = managedRow;
        final LinearLayout pills = managedPills;
        if (row == null || manageLayer == null || manageExiting) return;
        ViewGroup.LayoutParams rawR = row.getLayoutParams();
        ViewGroup.LayoutParams rawP = pills == null ? null : pills.getLayoutParams();
        if (!(rawR instanceof FrameLayout.LayoutParams)
                || (rawP != null && !(rawP instanceof FrameLayout.LayoutParams))) return;
        FrameLayout.LayoutParams rlp = (FrameLayout.LayoutParams) rawR;
        FrameLayout.LayoutParams plp = rawP instanceof FrameLayout.LayoutParams
                ? (FrameLayout.LayoutParams) rawP : null;
        Rect visible = new Rect();
        row.getWindowVisibleDisplayFrame(visible);

        int wantedShift = 0;
        RowAction action = rowActions.get(row);
        boolean replyExpanded = action != null && "r".equals(action.tag) && action.expanded;
        if (!replyExpanded) {
            replyExpanded = hasFreeFormReply(managedItem) && managedModalPort != null;
        }
        if (replyExpanded) {
            int restBottom = managedBaseRowTop - Math.round(managedLiftPx) + managedExpandedHeight;
            wantedShift = Math.max(0, restBottom + dp(12) - visible.bottom);
            // 不让卡片顶到窗口外：最多上移到距离窗口顶 12dp。
            wantedShift = Math.min(wantedShift, Math.max(0, managedBaseRowTop - dp(12)));
        }
        if (wantedShift == managedImeShift) return;
        managedImeShift = wantedShift;
        rlp.topMargin = managedBaseRowTop - wantedShift;
        if (plp != null) plp.topMargin = managedBasePillsTop - wantedShift;
        row.requestLayout();
        if (pills != null) pills.requestLayout();
    }

    /** 新模态的回复输入态：键盘出现时整层随软键盘高度上移，收起时回到原位置。 */
    private void updateModalHostImePosition() {
        final FrameLayout host = modalHost;
        final FrameLayout frame = modalHostFrameLayer;
        final ModalWindowViewPort port = managedModalPort;
        if (host == null || frame == null || port == null || modalHostExiting) return;
        if (!hasFreeFormReply(managedItem)) return;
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
            if (modalHost == null) setHostImeAllowed(true);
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
            if (modalHost == null) setHostImeAllowed(false);
            if (modalHost != null || isManaging()) {
                // 先收起模态，等退出动画完全结束再发送文本。
                afterModalExitAction = () -> DataStore.fireAction(item, replyAct, replyInput, txt);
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
            if (modalHost == null) setHostImeAllowed(true);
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
            if (modalHost == null) setHostImeAllowed(false);
            if (modalHost != null || isManaging()) {
                // 先收起模态，等退出动画完全结束再发送 RemoteInput 结果。
                afterModalExitAction = () -> DataStore.fireAction(item, replyAct, replyInput, txt);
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
        final SquigglyProgressDrawable wave;
        boolean userSeeking;
        /** 点击播放/暂停后，等待系统快照重建期间的短暂抑制，避免旧卡片先起一次波浪再被重建重置。 */
        long waveHoldUntil;

        MediaUi(String key, DataStore.Item item, SeekBar seek, TextView elapsed, TextView total) {
            this.key = key;
            this.item = item;
            this.seek = seek;
            this.elapsed = elapsed;
            this.total = total;
            this.wave = (seek != null && seek.getProgressDrawable() instanceof SquigglyProgressDrawable)
                    ? (SquigglyProgressDrawable) seek.getProgressDrawable() : null;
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
            if (userSeeking) {
                if (wave != null) wave.setAnimate(false);
                return;
            }
            long pos = displayPosition(it, now);
            if (seek != null) {
                int p = (int) Math.max(0L, Math.min((long) seek.getMax(), pos));
                if (seek.getProgress() != p) seek.setProgress(p);
            }
            if (waveHoldUntil > 0L && SystemClock.elapsedRealtime() >= waveHoldUntil) waveHoldUntil = 0L;
            if (wave != null) wave.setAnimate(it.mediaPlaying && !userSeeking && waveHoldUntil == 0L);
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
            if (wave != null) wave.setAnimate(false);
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

    private void addMediaTransportRow(final LinearLayout card, final DataStore.Item item,
                                      final boolean androidStyle) {
        if (!androidStyle) {
            addMiuiMediaControlsRow(card, item, false, 0xFFFFFFFF, 0x33FFFFFF);
            return;
        }
        final Context ctx = getContext();
        final int glyphColor = androidStyle ? 0xFFD0BCFF : 0xFFFFFFFF;
        final int playGlyphColor = androidStyle ? 0xFF241F35 : 0xFFFFFFFF;
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(androidStyle ? 2 : 4), 0, dp(androidStyle ? 0 : 2));
        row.setBaselineAligned(false);

        DataStore.Item.ActionInfo prev = findMediaAction(item, MEDIA_ROLE_PREVIOUS);
        DataStore.Item.ActionInfo playPause = findMediaAction(item, MEDIA_ROLE_PLAY_PAUSE);
        DataStore.Item.ActionInfo next = findMediaAction(item, MEDIA_ROLE_NEXT);

        row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        row.addView(makeMediaTransportButton(item, prev, MEDIA_ROLE_PREVIOUS, androidStyle, false,
                dp(androidStyle ? 46 : 44), glyphColor), centeredLp(androidStyle ? 3 : 2));
        row.addView(makeMediaTransportButton(item, playPause, MEDIA_ROLE_PLAY_PAUSE, androidStyle, true,
                dp(androidStyle ? 56 : 54), playGlyphColor), centeredLp(androidStyle ? 2 : 2));
        row.addView(makeMediaTransportButton(item, next, MEDIA_ROLE_NEXT, androidStyle, false,
                dp(androidStyle ? 46 : 44), glyphColor), centeredLp(androidStyle ? 3 : 2));
        row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /**
     * 小米原生媒体卡片的一行等宽功能键：自定义操作分居两侧，三个基本播放键居中。
     * 5 个按钮时每个占 1/5 宽度；没有自定义按钮时三个播放键仍各占 1/3。
     */
    private void addMiuiMediaControlsRow(final LinearLayout card, final DataStore.Item item,
                                         final boolean androidStyle, final int onColor,
                                         final int playBg) {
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
                    androidStyle, onColor, playBg), mediaCellLp());
        }
        row.addView(makeMiuiMediaCell(item, findMediaAction(item, MEDIA_ROLE_PREVIOUS),
                MEDIA_ROLE_PREVIOUS, androidStyle, onColor, playBg), mediaCellLp());
        row.addView(makeMiuiMediaCell(item, findMediaAction(item, MEDIA_ROLE_PLAY_PAUSE),
                MEDIA_ROLE_PLAY_PAUSE, androidStyle, onColor, playBg), mediaCellLp());
        row.addView(makeMiuiMediaCell(item, findMediaAction(item, MEDIA_ROLE_NEXT),
                MEDIA_ROLE_NEXT, androidStyle, onColor, playBg), mediaCellLp());
        for (int i = customLeft; i < customs.size(); i++) {
            row.addView(makeMiuiMediaCell(item, customs.get(i), MEDIA_ROLE_CUSTOM,
                    androidStyle, onColor, playBg), mediaCellLp());
        }
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout.LayoutParams mediaCellLp() {
        return new LinearLayout.LayoutParams(0, dp(56), 1f);
    }

    private View makeMiuiMediaCell(final DataStore.Item item, final DataStore.Item.ActionInfo action,
                                    final int role, final boolean androidStyle,
                                    final int onColor, final int playBg) {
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
                // APP 自定义功能键放大到 40dp，和三个原生播放图标的可见大小相近。
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(40), dp(40));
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
            // 安卓原生风格也复用小米的三个圆角播放图标（用户指定的统一形态）。
            cell.addView(makeMiuiTransportGlyph(role, item.mediaPlaying));
        }
        if (role == MEDIA_ROLE_CUSTOM) {
            cell.setOnClickListener(v -> {
                if (action == null) return;
                Integer alternate = alternateMediaActionIconId(item, action);
                onActionClick(item, action);
                if (alternate != null) {
                    Drawable next = loadMediaActionIconById(item, alternate, onColor);
                    if (next != null) {
                        if (item.mediaCustomActionIcons == null) item.mediaCustomActionIcons = new HashMap<>();
                        item.mediaCustomActionIcons.put(actionTitle(action), alternate);
                        animateMiuiCustomIconSwap(cell, next, alternate);
                    }
                }
            });
        } else if (role == MEDIA_ROLE_PLAY_PAUSE) {
            cell.setOnClickListener(v -> {
                boolean before = item.mediaPlaying;
                boolean ok = onMediaTransportClick(item, action, role);
                if (ok) {
                    holdMediaWave(item.key, 1500L);
                    item.mediaPlaying = !before;
                    animateMiuiPlayPauseSwap(cell, !before);
                }
            });
        } else {
            cell.setOnClickListener(v -> onMediaTransportClick(item, action, role));
        }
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

    /** Android 原生风格用圆角自绘传输图标，颜色取自唱片封面的 Material 强调色。 */
    private View makeAndroidGlyph(int role, boolean playing, int color) {
        MediaGlyphView glyph = new MediaGlyphView(getContext());
        glyph.setGlyph(role == MEDIA_ROLE_PREVIOUS ? MediaGlyphView.PREVIOUS
                : role == MEDIA_ROLE_NEXT ? MediaGlyphView.NEXT
                : (playing ? MediaGlyphView.PAUSE : MediaGlyphView.PLAY));
        glyph.setGlyphColor(color);
        int gs = dp(role == MEDIA_ROLE_PLAY_PAUSE ? 28 : 30);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(gs, gs);
        lp.gravity = Gravity.CENTER;
        glyph.setLayoutParams(lp);
        glyph.setPivotX(gs / 2f);
        glyph.setPivotY(gs / 2f);
        return glyph;
    }

    /**
     * 播放/暂停切换：旧图标边缩小边淡出，新图标淡入并放大到原大小；
     * 外部按钮本身的按压反馈由 MediaPressFeedback 同步缩小/恢复。
     */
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

    /** 点击自定义动作后立即切换图标：旧图标缩小淡出，新图标淡入放大，同时外层按钮回弹。 */
    private void animateMiuiCustomIconSwap(final FrameLayout cell, Drawable nextDrawable, int resId) {
        if (cell == null || nextDrawable == null || cell.getChildCount() != 1) return;
        final View oldIcon = cell.getChildAt(0);
        ImageView next = new ImageView(getContext());
        next.setImageDrawable(nextDrawable);
        next.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(40), dp(40));
        lp.gravity = Gravity.CENTER;
        next.setLayoutParams(lp);
        next.setPivotX(dp(40) / 2f);
        next.setPivotY(dp(40) / 2f);
        next.setAlpha(0f);
        next.setScaleX(0.58f);
        next.setScaleY(0.58f);
        cell.addView(next);
        oldIcon.setPivotX(oldIcon.getWidth() / 2f);
        oldIcon.setPivotY(oldIcon.getHeight() / 2f);
        oldIcon.animate().alpha(0f).scaleX(0.58f).scaleY(0.58f)
                .setDuration(150).setInterpolator(new AccelerateInterpolator(1.2f))
                .withEndAction(() -> {
                    if (oldIcon.getParent() == cell) cell.removeView(oldIcon);
                }).start();
        next.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(220).setStartDelay(40)
                .setInterpolator(new DecelerateInterpolator(1.35f)).start();
        Log.i(MergeShadeModule.TAG, "media custom icon optimistic switch res="
                + Integer.toHexString(resId));
    }

    private LinearLayout.LayoutParams centeredLp(int sideMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(sideMarginDp);
        lp.rightMargin = dp(sideMarginDp);
        return lp;
    }

    private View makeMediaTransportButton(final DataStore.Item item, final DataStore.Item.ActionInfo action,
                                          final int role, final boolean androidStyle, final boolean primary,
                                          final int sizePx, final int glyphColor) {
        FrameLayout button = new FrameLayout(getContext());
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (primary) {
            bg.setColor(androidStyle ? 0xFFD0BCFF : 0x33FFFFFF);
            if (!androidStyle) bg.setStroke(Math.max(1, dp(1)), 0x66FFFFFF);
        } else {
            bg.setColor(0x00000000);
        }
        button.setBackground(bg);
        button.setClickable(true);
        button.setFocusable(true);
        boolean available = item.mediaToken != null || action != null;
        button.setEnabled(available);
        button.setAlpha(available ? 1f : 0.4f);
        button.setContentDescription(role == MEDIA_ROLE_PREVIOUS ? "上一首"
                : role == MEDIA_ROLE_NEXT ? "下一首"
                : (item.mediaPlaying ? "暂停" : "播放"));

        MediaGlyphView glyph = new MediaGlyphView(getContext());
        glyph.setGlyph(role == MEDIA_ROLE_PREVIOUS ? MediaGlyphView.PREVIOUS
                : role == MEDIA_ROLE_NEXT ? MediaGlyphView.NEXT
                : (item.mediaPlaying ? MediaGlyphView.PAUSE : MediaGlyphView.PLAY));
        glyph.setGlyphColor(glyphColor);
        int gs = Math.round(sizePx * (primary ? 0.48f : 0.50f));
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(gs, gs);
        glp.gravity = Gravity.CENTER;
        button.addView(glyph, glp);
        button.setOnClickListener(v -> onMediaTransportClick(item, action, role));
        button.setOnTouchListener(new MediaPressFeedback());
        return button;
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
                                         final boolean androidStyle, final int padH,
                                         final int onColor) {
        final Context ctx = getContext();
        long duration = Math.max(0L, item.mediaDurationMs);
        long pos = DataStore.currentMediaPosition(item);

        SeekBar seek = null;
        if (duration > 0L) {
            seek = makeMediaSeekBar(duration, pos, androidStyle, onColor);
        }

        TextView elapsed = new TextView(ctx);
        elapsed.setText(formatMediaTime(pos));
        elapsed.setTextColor(androidStyle ? withAlpha(onColor, 0xC7) : 0xB8D9E1FF);
        elapsed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        elapsed.setGravity(Gravity.CENTER_VERTICAL);
        elapsed.setMinWidth(dp(androidStyle ? 0 : 44));
        TextView total = new TextView(ctx);
        total.setText(formatMediaTime(duration));
        total.setTextColor(androidStyle ? withAlpha(onColor, 0xC7) : 0xB8D9E1FF);
        total.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        total.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        total.setMinWidth(dp(androidStyle ? 0 : 44));

        LinearLayout section = new LinearLayout(ctx);
        // 两种完整风格都采用参考卡片的时间布局：已播放时间、进度条、总时长同一行。
        section.setOrientation(LinearLayout.HORIZONTAL);
        section.setGravity(Gravity.CENTER_VERTICAL);
        section.setPadding(padH, 0, padH, dp(androidStyle ? 14 : 12));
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

    private SeekBar makeMediaSeekBar(long duration, long position, boolean androidStyle, int onColor) {
        final Context ctx = getContext();
        SeekBar seek = new SeekBar(ctx);
        int max = (int) Math.max(1L, Math.min(Integer.MAX_VALUE, duration));
        seek.setMax(max);
        seek.setSplitTrack(false);
        seek.setProgressTintList(null);
        seek.setProgressBackgroundTintList(null);
        seek.setThumbTintList(null);
        int active = androidStyle ? withAlpha(onColor, 0xF0) : 0xB3FFFFFF;
        int track = androidStyle ? withAlpha(onColor, 0x42) : 0x18FFFFFF;
        int thumb = 0x00FFFFFF;
        int trackH = dp(6);
        int thumbSize = dp(20);

        if (androidStyle) {
            // AOSP SquigglyProgress 参数：约 22dp 波长、3.2dp 振幅、2.6dp 圆头描边、18dp/s 相位速度。
            seek.setProgressDrawable(new SquigglyProgressDrawable(
                    dpF(22), dpF(3.2f), dpF(18), dpF(2.6f), active, track));
        } else {
            seek.setProgressDrawable(new MediaProgressDrawable(track, active, trackH));
        }

        GradientDrawable thumbDrawable = new GradientDrawable();
        thumbDrawable.setShape(GradientDrawable.OVAL);
        thumbDrawable.setColor(thumb);
        thumbDrawable.setSize(thumbSize, thumbSize);
        seek.setThumb(thumbDrawable);
        seek.setThumbOffset(0);
        seek.setPadding(0, dp(10), 0, dp(10));
        seek.setMinimumHeight(dp(androidStyle ? 40 : 36));
        // 必须在 progressDrawable/thumb 设置完成后再写入进度：新 drawable 的 level 初始为 0，
        // 否则暂停重建时进度条停在 0，看起来像“暂停后没有已播放进度”。
        seek.setProgress((int) Math.max(0L, Math.min(max, position)));
        return seek;
    }

    private void addMediaCustomRow(final LinearLayout card, final DataStore.Item item,
                                   final boolean androidStyle, final int padH) {
        final List<DataStore.Item.ActionInfo> customs = mediaCustomActions(item);
        if (customs.isEmpty()) return;
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(padH, dp(3), padH, dp(androidStyle ? 12 : 10));
        for (DataStore.Item.ActionInfo ai : customs) {
            View btn = makeMediaCustomButton(item, ai, androidStyle);
            if (btn == null) continue;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (row.getChildCount() > 0) lp.leftMargin = dp(7);
            row.addView(btn, lp);
        }
        if (row.getChildCount() > 0) {
            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private View makeMediaCustomButton(final DataStore.Item item, final DataStore.Item.ActionInfo ai,
                                       final boolean androidStyle) {
        String title = actionTitle(ai);
        Drawable d = loadMediaActionIcon(item, ai, androidStyle ? 0xFFEADDFF : 0xFFFFFFFF);
        if (title.isEmpty() && d == null) return null;
        final Context ctx = getContext();
        TextView btn = new TextView(ctx);
        btn.setText(title.isEmpty() ? "操作" : title);
        btn.setTextColor(androidStyle ? 0xFFEADDFF : 0xE6FFFFFF);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setMaxWidth(dp(androidStyle ? 190 : 150));
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setIncludeFontPadding(false);
        btn.setPadding(dp(11), dp(7), dp(11), dp(7));
        btn.setMinHeight(dp(32));
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setContentDescription(title.isEmpty() ? "自定义操作" : title);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(androidStyle ? 0x33D0BCFF : 0x24FFFFFF);
        bg.setCornerRadius(dp(androidStyle ? 18 : 16));
        if (!androidStyle) bg.setStroke(Math.max(1, dp(1)), 0x4DFFFFFF);
        btn.setBackground(bg);
        if (d != null) {
            d.setBounds(0, 0, dp(18), dp(18));
            btn.setCompoundDrawables(d, null, null, null);
            btn.setCompoundDrawablePadding(dp(6));
        }
        btn.setOnClickListener(v -> onActionClick(item, ai));
        btn.setOnTouchListener(new MediaPressFeedback());
        return btn;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private static final class MediaTheme {
        final int top, bottom, on, onMuted, playBg;

        MediaTheme(int top, int bottom, int on, int onMuted, int playBg) {
            this.top = top;
            this.bottom = bottom;
            this.on = on;
            this.onMuted = onMuted;
            this.playBg = playBg;
        }
    }

    /**
     * 安卓原生风格不展示专辑图，但把专辑图的主色转为深色 Material 容器色：
     * 取高饱和色相中权重最大的区间，再归一化为可承载白字的低明度渐变。
     */
    private static MediaTheme deriveMediaTheme(Bitmap artwork) {
        int base = dominantArtworkColor(artwork);
        float[] hsv = new float[3];
        Color.colorToHSV(base, hsv);
        if (hsv[1] < 0.20f) hsv[1] = 0.36f;
        hsv[1] = Math.max(0.40f, Math.min(0.82f, hsv[1]));
        float[] top = hsv.clone();
        float[] bottom = hsv.clone();
        top[2] = 0.44f;
        bottom[2] = 0.30f;
        int cTop = Color.HSVToColor(top);
        int cBottom = Color.HSVToColor(bottom);
        int on = 0xFFFDF7FF;
        return new MediaTheme(cTop, cBottom, on, withAlpha(on, 0xCD), withAlpha(on, 0x33));
    }

    private static int dominantArtworkColor(Bitmap art) {
        final int fallback = 0xFF3D3B63;
        if (art == null || art.getWidth() <= 0 || art.getHeight() <= 0) return fallback;
        float[] weight = new float[24];
        float[] sumR = new float[24];
        float[] sumG = new float[24];
        float[] sumB = new float[24];
        int w = art.getWidth();
        int h = art.getHeight();
        int step = Math.max(1, Math.max(w, h) / 32);
        float[] hsv = new float[3];
        for (int y = step / 2; y < h; y += step) {
            for (int x = step / 2; x < w; x += step) {
                int c = art.getPixel(x, y);
                if (Color.alpha(c) < 160) continue;
                Color.colorToHSV(c, hsv);
                if (hsv[2] < 0.10f || hsv[1] < 0.12f) continue;
                int bin = Math.min(23, (int) (hsv[0] / 15f));
                float wt = (0.20f + 0.80f * hsv[1]) * (0.45f + 0.55f * hsv[2]);
                weight[bin] += wt;
                sumR[bin] += Color.red(c) * wt;
                sumG[bin] += Color.green(c) * wt;
                sumB[bin] += Color.blue(c) * wt;
            }
        }
        int best = -1;
        for (int i = 0; i < 24; i++) {
            if (weight[i] > 0f && (best < 0 || weight[i] > weight[best])) best = i;
        }
        if (best < 0) return fallback;
        return Color.rgb(Math.round(sumR[best] / weight[best]),
                Math.round(sumG[best] / weight[best]), Math.round(sumB[best] / weight[best]));
    }

    /**
     * 完整媒体卡片。小米原生：系统玻璃卡片 + 专辑封面与 APP 角标 + 五个等宽功能键。
     * 安卓原生：沿用同一套布局与按钮，但不显示专辑图和 APP 图；卡片渐变、文字、图标与进度
     * 都取自专辑封面的主色，采用 Material 3 的大圆角动态色卡片语言。
     */
    private View createMediaCard(final DataStore.Item item, final boolean androidStyle) {
        final Context ctx = getContext();
        final LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        final MediaTheme theme = androidStyle ? deriveMediaTheme(item.largeIcon) : null;
        final int onColor = theme != null ? theme.on : 0xFFFFFFFF;
        if (androidStyle) {
            // 安卓风格：整张卡片以专辑封面铺底（取色只用于无封面回退与 Material 控件强调色）。
            card.setBackground(new MediaAlbumBackgroundDrawable(
                    item.largeIcon, dpF(28), theme.top, theme.bottom));
        } else {
            card.setBackground(cardBackground());
        }
        final int padH = dp(androidStyle ? 18 : 15);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(androidStyle ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        top.setGravity(androidStyle ? Gravity.START : Gravity.CENTER_VERTICAL);
        top.setPadding(padH, dp(androidStyle ? 16 : 14), padH, dp(7));
        if (androidStyle) {
            // 安卓风格：媒体 APP 小图标独占曲名上方一行，缩小到 12dp；封面只在卡片背景里。
            int appSize = dp(12);
            FrameLayout appBox = new FrameLayout(ctx);
            if (item.icon != null) {
                ImageView app = new ImageView(ctx);
                app.setImageDrawable(item.icon);
                app.setScaleType(ImageView.ScaleType.FIT_CENTER);
                appBox.addView(app, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                GradientDrawable placeholder = new GradientDrawable();
                placeholder.setShape(GradientDrawable.RECTANGLE);
                placeholder.setCornerRadius(dpF(3));
                placeholder.setColor(0x33FFFFFF);
                appBox.setBackground(placeholder);
            }
            LinearLayout.LayoutParams appLp = new LinearLayout.LayoutParams(appSize, appSize);
            appLp.bottomMargin = dp(4);
            top.addView(appBox, appLp);
        } else {
            int artSize = dp(60);
            top.addView(makeMediaArtwork(item, artSize, true),
                    new LinearLayout.LayoutParams(artSize, artSize));
        }

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(androidStyle ? 0 : 14), 0, 0, 0);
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
        artist.setTextColor(theme != null ? theme.onMuted : 0xD9FFFFFF);
        artist.setTextSize(TypedValue.COMPLEX_UNIT_SP, androidStyle ? 13f : 13.5f);
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(3);
        texts.addView(artist, alp);
        if (androidStyle) {
            top.addView(texts, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        card.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 两种完整风格使用完全相同的信息顺序：标题区 → 五个等宽功能键 → 时间—进度条—时间。
        // 安卓风格只替换颜色、字体层级和图标语言；不再保留旧版独立专辑图和 Assist Chip 行。
        addMiuiMediaControlsRow(card, item, androidStyle, onColor,
                theme != null ? theme.playBg : 0x33FFFFFF);
        addMediaProgressSection(card, item, androidStyle, padH, onColor);

        final RowTouch touch = new RowTouch(card, item, true);
        rowTouchMap.put(card, touch);
        card.setOnTouchListener(touch);
        return card;
    }

    /** 最简媒体通知：普通通知的两行布局与高度，无时间、无传输按钮，只保留自定义操作键。 */
    private View createMinimalMediaCard(final DataStore.Item item) {
        final MinimalMediaContentView row = buildMinimalMediaContentView(item);
        row.setBackground(cardBackground());
        row.setClickable(true);
        row.setFocusable(true);
        final RowTouch touch = new RowTouch(row, item, true);
        rowTouchMap.put(row, touch);
        row.setOnTouchListener(touch);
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

    // ---------------------------------------------------------------- 底部空白区域：点击/上滑收起控制中心

    /**
     * 列表区域（含卡片之间的间隙）的触摸归属判定，只在 ACTION_DOWN 那一刻做一次：
     *  - 通知列表能滚动，且按下时不在底部：这次手势整段都是「滚列表」（哪怕之后滚过顶部/底部触发回弹，
     *    不松手也不会收起控制中心）；
     *  - 列表短到不能滚动，或已滑到底部：这次手势整段都是「收起控制中心」。
     */
    /** 触点在列表可见内容（卡片/分组头等）上则为 true。 */
    private boolean hitsVisibleContent(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        if (rawX < loc[0] || rawX > loc[0] + v.getWidth()
                || rawY < loc[1] || rawY > loc[1] + v.getHeight()) {
            return false;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (hitsVisibleContent(g.getChildAt(i), rawX, rawY)) return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 整块复刻区域的触摸接管

    // ------------------------------------------------------------------ 复刻区域触控

    /**
     * 复刻通知区域的触摸统一在这里分发：
     *  - 卡片的点按/长按/滑删、摘要展开、管理态等都在子视图里正常处理；
     *  - 纵向拖动（不管起始在卡片、标题栏还是间隙；不管列表能否滚动、是否在边界）由 scrollView
     *    自己处理（滚动/越界/回弹），完全不传给原生控制中心；
     *  - 在底部越界拉过阈值或快速上甩松手 → 收起控制中心；
     *  - 短列表下方真实空白区域：单击 → 收起控制中心；向右滑 → 调用原生 ShadeSwitchController
     *    进入通知中心。只观察从空白区域起手的手势，命中通知卡片的横向滑删不走这里。
     * 这里不再做任何“方向/阶段判断”，全部交给子视图和 scrollView（和原生一样，别人只做自己的事）。
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev == null) return false;
        int action = ev.getActionMasked();
        if (modalHost != null) {
            dispatchModalInjectedGesture(ev);
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN && isManageExitingNow()) {
            // 新一次手势开始：退出动画不再继续挡住列表。
            completeManageExitForNewTouch();
        }
        float rawX = ev.getRawX();
        float rawY = ev.getRawY();
        TouchTrace.ev("OVERLAY_DISPATCH", TouchTrace.motion(ev) + " managing=" + isManaging()
                + " suppressBottomExit=" + suppressBottomExitForGesture);
        if (isManaging()) {
            if (modalHost != null && managedModalPort != null) {
                // 原生 ModalWindowView 在 onInterceptTouchEvent/onTouchEvent 里先交给
                // AppMiniWindowRowTouchHelper；这里在宿主 super 之前做同样的事。
                if (managedModalPort.isMiniWindowTracking()) {
                    managedModalPort.onMiniWindowTouchEvent(ev);
                    TouchTrace.ev("MINI_WINDOW_TRACKING_TOUCH", TouchTrace.motion(ev));
                    return true;
                }
                if (managedModalPort.onMiniWindowInterceptTouch(ev)) {
                    cancelSuperTouch(ev);
                    managedModalPort.onMiniWindowTouchEvent(ev);
                    TouchTrace.ev("MINI_WINDOW_TRACKING_START", TouchTrace.motion(ev));
                    return true;
                }
            }
            boolean r = super.dispatchTouchEvent(ev);
            TouchTrace.ev("OVERLAY_DISPATCH_RETURN", TouchTrace.motion(ev) + " handled=" + r + " managing=true");
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                // 长按进入管理态后的松手：UP 到达后松手，重置越界判定状态
                releaseGVt();
            }
            return r;
        }

        if (action == MotionEvent.ACTION_DOWN) {
            blankRightSwipeCaptured = false;
            blankGestureCandidate = false;
            blankMaxDx = 0f;
        }

        // 已经从短列表下方空白区识别到「向右滑」：整段手势由这里消费，松手时调用原生切换。
        if (blankRightSwipeCaptured) {
            if (action == MotionEvent.ACTION_MOVE) {
                blankMaxDx = Math.max(blankMaxDx, rawX - blankDownX);
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                float dx = rawX - blankDownX;
                boolean commit = blankMaxDx > blankTouchSlop && dx > 0f;
                blankRightSwipeCaptured = false;
                suppressBottomExitForGesture = false;
                if (commit) {
                    TouchTrace.ev("BLANK_SWIPE_RIGHT", "dx=" + TouchTrace.fmt(dx)
                            + " maxDx=" + TouchTrace.fmt(blankMaxDx));
                    listener.onSwitchToNotificationCenterRequested();
                }
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                blankRightSwipeCaptured = false;
                suppressBottomExitForGesture = false;
                return true;
            }
            return true;
        }

        boolean blankTapCandidate = false;
        if (action == MotionEvent.ACTION_DOWN) {
            if (!containsRawPoint(rawX, rawY)) return false;
            releaseGVt();
            gVt = VelocityTracker.obtain();
            gVt.addMovement(ev);
            // 在 ACTION_DOWN 这一刻冻结策略：若此时列表还能继续向下滚（用户未滑到底），
            // 则这一次手势即使滑到最底部并继续越界，也不触发退出；下一次新手势再重新判定。
            suppressBottomExitForGesture = bottomExitOnlyAtBottom
                    && scrollView.canScrollVertically(1);
            blankTouchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
            blankDownX = rawX;
            blankDownY = rawY;
            blankGestureCandidate = isShortListBlankArea(rawY);
        } else if (gVt != null) {
            gVt.addMovement(ev);
        }

        if (action == MotionEvent.ACTION_MOVE && blankGestureCandidate) {
            float dx = rawX - blankDownX;
            float dy = rawY - blankDownY;
            if (dx > blankTouchSlop && dx > Math.abs(dy) * 1.2f
                    && Math.abs(dy) <= blankTouchSlop) {
                blankGestureCandidate = false;
                blankRightSwipeCaptured = true;
                blankMaxDx = dx;
                suppressBottomExitForGesture = false;
                TouchTrace.ev("BLANK_SWIPE_RIGHT_START", "dx=" + TouchTrace.fmt(dx)
                        + " dy=" + TouchTrace.fmt(dy));
                cancelSuperTouch(ev);
                releaseGVt();
                return true;
            }
            if (Math.abs(dx) > blankTouchSlop || Math.abs(dy) > blankTouchSlop) {
                blankGestureCandidate = false;
            }
        } else if (action == MotionEvent.ACTION_UP && blankGestureCandidate) {
            float dx = rawX - blankDownX;
            float dy = rawY - blankDownY;
            blankTapCandidate = Math.abs(dx) <= blankTouchSlop
                    && Math.abs(dy) <= blankTouchSlop;
            blankGestureCandidate = false;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            blankGestureCandidate = false;
        }

        boolean handled = super.dispatchTouchEvent(ev);
        TouchTrace.ev("OVERLAY_DISPATCH_RETURN", TouchTrace.motion(ev) + " handled=" + handled
                + " managing=false gVt=" + (gVt != null) + " over=" + TouchTrace.fmt(scrollView.getOverScroll()));
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            float vy = 0f;
            if (gVt != null) {
                gVt.computeCurrentVelocity(1000);
                vy = gVt.getYVelocity();
            }
            releaseGVt();
            if (action == MotionEvent.ACTION_UP) {
                // 底部越界：拉过阈值或快速上甩 → 收起控制中心（阈值判定在原 applyPanelFollow 的语义）
                float over = scrollView.getOverScroll();
                if (over < 0f) {
                    float maxOver = scrollView.getMaxOver();
                    boolean dismiss = -over > maxOver * PULL_TO_DISMISS_FRACTION || vy < -2200f;
                    boolean allowed = !suppressBottomExitForGesture;
                    if (dismiss && allowed) listener.onCollapseRequested();
                }
                if (blankTapCandidate) {
                    TouchTrace.ev("BLANK_TAP", "collapse requested");
                    listener.onCollapseRequested();
                }
            }
            suppressBottomExitForGesture = false;
        }
        return handled;
    }

    /**
     * 短列表下方、无任何通知内容的空白区域：
     * - 列表必须没有可滚动余量（比较短、整份内容能显示完）；
     * - 触点必须在 listContainer 实际内容底边之下。
     * 长列表在下方没有可见内容时，屏幕里只有滚动内容本身；滚到底后的列表归属滚动/底部退出逻辑。
     */
    private boolean isShortListBlankArea(float rawY) {
        try {
            if (scrollView == null || listContainer == null) return false;
            if (scrollView.canScrollVertically(-1) || scrollView.canScrollVertically(1)) return false;
            int[] loc = new int[2];
            listContainer.getLocationInWindow(loc);
            int contentBottom = loc[1] + listContainer.getHeight();
            return rawY > contentBottom + dp(1);
        } catch (Throwable t) {
            return false;
        }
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

    private VelocityTracker gVt;
    /** 短列表下方空白区的点按/右滑识别状态。 */
    private boolean blankGestureCandidate;
    private boolean blankRightSwipeCaptured;
    private float blankDownX;
    private float blankDownY;
    private float blankTouchSlop;
    private float blankMaxDx;
    /** 本次手势开始时列表还能继续下滑（未到底）：整个手势都不触发底部退出。 */
    private boolean suppressBottomExitForGesture;
    private void releaseGVt() {
        if (gVt != null) {
            gVt.recycle();
            gVt = null;
        }
    }

    private static final float PULL_TO_DISMISS_FRACTION = 0.42f; // 越界超过 maxOver 的比例 → 收起

    /** 列表滚动时卡片不进入按压/长按/滑删：清掉所有卡片上挂着的长按计时并恢复按压缩放。 */
    private void cancelRowPressForScroll() {
        for (View.OnTouchListener l : rowTouchMap.values()) {
            if (l instanceof RowTouch) ((RowTouch) l).cancelPress();
        }
    }

    // ---------------------------------------------------------------- 手势：跟手滑删 / 点击 / 长按

    private final class RowTouch implements View.OnTouchListener {
        private final View row;
        private DataStore.Item item;
        private final boolean swipeEnabled;
        private final Runnable tapAction;
        private final Runnable longPressAction;
        private final boolean dismissGroup;
        private final float slop;
        private final int longPressTimeout;
        private final float density;

        private float downX;
        private float downY;
        private boolean dragging;
        private boolean decided;
        private boolean counted;
        private boolean longPressed;
        private boolean cancelled;
        private VelocityTracker vt;
        private int moveCount;
        private float lastSampleX;
        private long lastSampleT;
        private float lastSampleVx;
        // 纵向拖动（不管列表能否滚动）整段交给 scrollView：滚动/越界/回弹都在 scrollView 里
        private boolean vDragging;

        // 长按计时自己维护，位移全部用 raw 屏幕坐标判断。
        // 不能用 GestureDetector 的局部坐标：按下后卡片缩到 0.94，父容器逆变换会把
        // MOVE 的局部坐标按 1/0.94 放大，离中心越远偏移越大（卡片右侧时间区域会超出
        // touch slop），长按计时就会被误判成滑动而取消，表现成「只有按压动画不进管理」。
        private final Runnable longPressTask = new Runnable() {
            @Override
            public void run() {
                if (dragging || longPressed || cancelled || isManaging() || vDragging) return;
                if (externalExiting > 0 || row.getParent() == null || row.getWindowToken() == null) return;
                longPressed = true;
                TouchTrace.ev("ROW_LONG_PRESS", "pkg=" + item.pkg + " longPressAction="
                        + (longPressAction != null));
                row.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                if (longPressAction != null) {
                    resetPressScale();
                    longPressAction.run();
                } else {
                    beginManagePress(row, item);
                }
            }
        };

        RowTouch(final View row, final DataStore.Item item, boolean swipeEnabled) {
            this(row, item, swipeEnabled, null, null, false);
        }

        /** 原位 content 重绑后把旧快照换成新快照（同一 row 对象的 RowTouch，不重建触摸状态）。 */
        void updateItem(DataStore.Item newItem) {
            this.item = newItem;
        }

        /** 列表滚动接管时：取消本次按压（停掉长按计时并恢复缩放）。 */
        void cancelPress() {
            if (longPressed || dragging || cancelled) return;
            cancelled = true;
            decided = true;
            row.removeCallbacks(longPressTask);
            resetPressScale();
        }

        /**
         * tapAction 非空时点击回调它（分组摘要卡点按=展开），否则打开通知。
         * longPressAction 非空时长按回调它（分组摘要卡长按=展开），否则进入通知管理。
         * dismissGroup 为 true 时滑掉后按包名清除整组（分组摘要卡），否则只清除当前条目。
         */
        RowTouch(final View row, final DataStore.Item item, boolean swipeEnabled,
                 Runnable tapAction, Runnable longPressAction, boolean dismissGroup) {
            this.row = row;
            this.item = item;
            this.swipeEnabled = swipeEnabled;
            this.tapAction = tapAction;
            this.longPressAction = longPressAction;
            this.dismissGroup = dismissGroup;
            Context ctx = row.getContext();
            // SwipeHelper 构造：mPagingTouchSlop = getScaledPagingTouchSlop()；
            // mLongPressTimeout = getLongPressTimeoutMillis() * 1.5。
            this.slop = ViewConfiguration.get(ctx).getScaledPagingTouchSlop();
            this.longPressTimeout = Math.round(ViewConfiguration.getLongPressTimeout() * 1.5f);
            this.density = ctx.getResources().getDisplayMetrics().density;
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            TouchTrace.ev("ROW_TOUCH", TouchTrace.motion(ev) + " pkg=" + item.pkg
                    + " key=" + item.key + " vDragging=" + vDragging + " dragging=" + dragging
                    + " longPressed=" + longPressed + " decided=" + decided + " cancelled=" + cancelled
                    + " tapAction=" + (tapAction != null));
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    dragging = false;
                    decided = false;
                    // 上一次失败的 snap-back 若还没结束就被新的 DOWN 取消，它的
                    // withEndAction 不会执行；这里必须先归还 busyRows，否则永久 isBusy()
                    // 会让 refreshNow 一直只 postDelayed 80ms，删除后不补位、新通知也不刷新。
                    if (counted) {
                        counted = false;
                        setRowBusy(-1);
                    }
                    longPressed = false;
                    cancelled = false;
                    vDragging = false;
                    recycle();
                    vt = VelocityTracker.obtain();
                    trackVelocity(ev);
                    moveCount = 0;
                    lastSampleX = ev.getRawX();
                    lastSampleT = ev.getEventTime();
                    lastSampleVx = 0f;
                    // 按压缩小反馈从手指按下就开始
                    row.animate().cancel();
                    row.setTranslationX(0f);
                    setSwipeContentAlpha(row, 1f);
                    // 原生 STATE_TOUCH_DOWN：scaleX/scaleY = 0.9，使用 miuix 物理弹簧 touchEase。
                    float touchDownAmp = Math.max(Math.abs(row.getScaleX() - 0.9f),
                            Math.abs(row.getScaleY() - 0.9f));
                    MiuixSpringEase.Spring touchDownEase = MiuixSpringEase.pressDown(
                            touchDownAmp, MiuixSpringEase.MIN_VISIBLE_SCALE);
                    row.animate().scaleX(0.9f).scaleY(0.9f)
                            .setDuration(touchDownEase.durationMs())
                            .setInterpolator(touchDownEase)
                            .start();
                    row.removeCallbacks(longPressTask);
                    row.postDelayed(longPressTask, longPressTimeout);
                    return true;

                case MotionEvent.ACTION_MOVE: {
                    if (vDragging) {
                        // 纵向拖动整段归 scrollView（含长按之后才开始的拖动）
                        scrollView.handleRowDragEvent(ev);
                        return true;
                    }
                    if (longPressed) {
                        // 已进入管理态（长按菜单），卡片不再自己处理
                        return true;
                    }
                    float dx = ev.getRawX() - downX;
                    float dy = ev.getRawY() - downY;
                    trackVelocity(ev);
                    long sampleDt = ev.getEventTime() - lastSampleT;
                    if (sampleDt > 0) {
                        lastSampleVx = (ev.getRawX() - lastSampleX) * 1000f / sampleDt;
                        lastSampleX = ev.getRawX();
                        lastSampleT = ev.getEventTime();
                        moveCount++;
                    }
                    // SwipeHelper.onInterceptTouchEvent：ambiguous gesture 时 paging slop
                    // 乘以 ViewConfiguration.getAmbiguousGestureMultiplier()。
                    float effectiveSlop = slop;
                    if (ev.getClassification()
                            == MotionEvent.CLASSIFICATION_AMBIGUOUS_GESTURE) {
                        effectiveSlop *= ViewConfiguration.getAmbiguousGestureMultiplier();
                    }
                    if (!decided && (Math.abs(dx) > effectiveSlop
                            || Math.abs(dy) > effectiveSlop)) {
                        if (Math.abs(dy) >= Math.abs(dx)) {
                            // 纵向拖动（无论列表能否滚动、是否在边界）：交给 scrollView 处理。
                            // 注意：长按计时不清——按住不动超时仍进长按；长按后继续纵向拖动也走这里，
                            // 文档说“无缝衔接”：已进入管理态就先退出管理态，再把这段拖动交给列表。
                            vDragging = true;
                            decided = true;
                            TouchTrace.ev("ROW_VERTICAL_START", "dy=" + TouchTrace.fmt(dy)
                                    + " dx=" + TouchTrace.fmt(dx) + " pkg=" + item.pkg);
                            row.animate().cancel();
                            row.setScaleX(1f);
                            row.setScaleY(1f);
                            if (longPressed) {
                                // 长按后未松手直接纵向拖动：撤销管理态，手势无缝交给列表滚动
                                exitManageMode(false);
                                longPressed = false;
                                row.removeCallbacks(longPressTask);
                            }
                            scrollView.handleRowDragDown();
                            // 用手指当前点合成 DOWN：起始坐标就是当前触点（之前的长按期间手指没动）
                            scrollView.handleRowDragEvent(ev);
                            return true;
                        }
                        decided = true;
                        // 水平滑动才算“滑动”：取消长按，进入滑删
                        row.removeCallbacks(longPressTask);
                        if (swipeEnabled && !longPressed) {
                            dragging = true;
                            counted = true;
                            TouchTrace.ev("ROW_HORIZONTAL_START", "dx=" + TouchTrace.fmt(dx)
                                    + " dy=" + TouchTrace.fmt(dy) + " pkg=" + item.pkg);
                            row.animate().cancel();
                            row.setScaleX(1f);
                            row.setScaleY(1f);
                            setRowBusy(+1);
                            ViewGroup parent = (ViewGroup) row.getParent();
                            if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                        }
                    }
                    if (dragging) {
                        int w = Math.max(1, row.getMeasuredWidth());
                        // SwipeHelper.onTouchEvent 的非可删除项约束：
                        // 超过宽度后封顶到 0.3 * width；未超过宽度时按
                        // sign(dx) * 0.3 * width * sin(|dx| / width * π/2) 施加阻力。
                        float translation = dx;
                        if (!item.clearable) {
                            float absDx = Math.abs(dx);
                            float sign = dx < 0 ? -1f : (dx > 0 ? 1f : 0f);
                            float constrainedMax = w * 0.3f;
                            if (absDx >= w) {
                                translation = sign * constrainedMax;
                            } else {
                                double ratio = absDx / (float) w;
                                translation = sign * (float) (constrainedMax
                                        * Math.sin(ratio * Math.PI / 2.0));
                            }
                        }
                        row.setTranslationX(translation);
                        float p = Math.max(0f, Math.min(1f, Math.abs(translation) / w));
                        setSwipeContentAlpha(row, 1f - p);
                        return true;
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP: {
                    row.removeCallbacks(longPressTask);
                    if (vDragging) {
                        TouchTrace.ev("ROW_DRAG_UP", "pkg=" + item.pkg + " dy="
                                + TouchTrace.fmt(ev.getRawY() - downY));
                        // 必须把松手事件交回 scrollView：否则它收不到 ACTION_UP，overTop/overAccum
                        // 不会复位，也不会启动回弹，通知列表就会停在越界位置（下次从卡片拖动还会续接旧状态）。
                        scrollView.handleRowDragEvent(ev);
                        vDragging = false;
                        longPressed = false;
                        recycle();
                        return true;
                    }
                    trackVelocity(ev);
                    if (dragging) {
                        if (vt != null) {
                            vt.computeCurrentVelocity(1000, SWIPE_MAX_VELOCITY * density);
                        }
                        float vx = vt != null ? vt.getXVelocity() : 0f;
                        if (vx == 0f && moveCount >= 2) {
                            // 少数触摸序列的 VelocityTracker 在 UP 时给 0；保底用最后两次采样的
                            // 瞬时速度，避免快速短滑被误判成慢拖。
                            vx = lastSampleVx;
                        }
                        finishSwipe(row.getTranslationX(), vx);
                    } else if (!longPressed && !cancelled) {
                        float dx = ev.getRawX() - downX;
                        float dy = ev.getRawY() - downY;
                        boolean tap = !decided
                                && Math.abs(dx) <= slop && Math.abs(dy) <= slop;
                        resetPressScale();
                        if (tap) {
                            TouchTrace.ev("ROW_TAP", "pkg=" + item.pkg + " tapAction="
                                    + (tapAction != null) + " longPressed=" + longPressed);
                            if (tapAction != null) tapAction.run();
                            else listener.onClick(item);
                        }
                    }
                    vDragging = false;
                    recycle();
                    return true;
                }

                case MotionEvent.ACTION_CANCEL:
                    row.removeCallbacks(longPressTask);
                    cancelled = true;
                    TouchTrace.ev("ROW_CANCEL", "pkg=" + item.pkg + " vDragging=" + vDragging
                            + " dragging=" + dragging + " longPressed=" + longPressed);
                    if (vDragging) {
                        vDragging = false;
                        MotionEvent c = MotionEvent.obtain(ev);
                        scrollView.handleRowDragEvent(c);
                        c.recycle();
                        recycle();
                        return true;
                    }
                    try {
                        trackVelocity(ev);
                    } catch (Throwable ignored) {
                    }
                    if (!longPressed) resetPressScale();
                    if (dragging) {
                        finishSwipe(row.getTranslationX(), 0f);
                    }
                    recycle();
                    return true;

                default:
                    return false;
            }
        }

        private void finishSwipe(float dx, float vx) {
            dragging = false;
            int w = row.getMeasuredWidth();
            if (w <= 0) w = dp(320);
            float threshold = w * DISMISS_FRACTION;
            boolean far = Math.abs(dx) > threshold;
            boolean fast = Math.abs(vx) > DISMISS_ESCAPE_VELOCITY * density
                    && Math.signum(vx) == Math.signum(dx);
            boolean dismiss = item.clearable && (far || fast);
            Log.i(MergeShadeModule.TAG, "row swipe up pkg=" + item.pkg + " dx=" + dx
                    + " w=" + w + " vx=" + vx + " far=" + far + " fast=" + fast
                    + " clearable=" + item.clearable + " dismiss=" + dismiss
                    + " escapeV=" + (DISMISS_ESCAPE_VELOCITY * density)
                    + " moves=" + moveCount + " lastSampleVx=" + lastSampleVx);
            if (dismiss) {
                float dir = (float) (fast ? Math.signum(vx) : Math.signum(dx));
                if (dir == 0f) dir = dx >= 0 ? 1f : -1f;
                // MiuiNotificationSwipeCallback.getTotalTranslationLength：screen width。
                float target = dir * getResources().getDisplayMetrics().widthPixels;
                // NotificationSwipeHelper.dismissChild(view, velocity, !swipedFastEnough)。
                // 快速轻甩走 fling dismiss；够远但慢的走 ACCELERATE_DECELERATE，时长
                // min(100, |target - translation| * 1000 / |velocity|)。
                android.animation.TimeInterpolator interpolator;
                long duration;
                if (fast) {
                    interpolator = new DecelerateInterpolator(1.6f);
                    duration = 180;
                } else {
                    interpolator = new android.view.animation.AccelerateDecelerateInterpolator();
                    long byVelocity = Math.round(Math.abs(target - dx) * 1000f
                            / Math.max(1f, Math.abs(vx)));
                    duration = Math.min(100L, byVelocity);
                }
                row.animate().translationX(target).alpha(0f)
                        .setDuration(duration)
                        .setInterpolator(interpolator)
                        .withEndAction(() -> {
                            // 不再直接 setVisibility(GONE)：让 setItems 的 startExternalExit 通过
                            // animateCollapse 把这一行高度平滑收成 0，下方行跟着滑上来（原生补位逻辑）。
                            // 只把触摸/点击关掉，避免动画期间被点到。
                            row.setOnTouchListener(null);
                            row.setClickable(false);
                            if (counted) {
                                counted = false;
                                setRowBusy(-1);
                            }
                            if (dismissGroup) listener.onDismissPackage(item.pkg);
                            else listener.onDismiss(item);
                        }).start();
            } else {
                // 没滑够：SwipeHelper.snapChild → PhysicsAnimator δ
                // mSnapBackSpringConfig(stiffness 550, damping 0.52)；这里用同参数的 Miuix spring 等效步进。
                float startTranslation = row.getTranslationX();
                float startContentAlpha = row instanceof ListNotificationRow
                        ? ((ListNotificationRow) row).getSwipeContentAlpha() : row.getAlpha();
                MiuixSpringEase.Spring snapBack = MiuixSpringEase.swipeSnapBack(
                        startTranslation, MiuixSpringEase.MIN_VISIBLE_PIXELS);
                row.animate().translationX(0f).alpha(1f)
                        .setDuration(snapBack.durationMs())
                        .setInterpolator(snapBack)
                        .withEndAction(() -> {
                            if (counted) {
                                counted = false;
                                setRowBusy(-1);
                            }
                            setSwipeContentAlpha(row, 1f);
                        }).start();
                if (row instanceof ListNotificationRow) {
                    android.animation.ValueAnimator contentAlpha = android.animation.ValueAnimator
                            .ofFloat(startContentAlpha, 1f);
                    contentAlpha.setDuration(snapBack.durationMs());
                    contentAlpha.setInterpolator(snapBack);
                    contentAlpha.addUpdateListener(a -> setSwipeContentAlpha(
                            row, Math.max(0f, Math.min(1f, (float) a.getAnimatedValue()))));
                    contentAlpha.start();
                }
            }
        }

        private void resetPressScale() {
            row.animate().cancel();
            float scaleUpAmp = Math.max(Math.abs(1f - row.getScaleX()),
                    Math.abs(1f - row.getScaleY()));
            MiuixSpringEase.Spring pressUpEase = MiuixSpringEase.pressUp(
                    scaleUpAmp, MiuixSpringEase.MIN_VISIBLE_SCALE);
            row.animate().scaleX(1f).scaleY(1f).setDuration(pressUpEase.durationMs())
                    .setInterpolator(pressUpEase).start();
        }

        /** SwipeHelper.updateSwipeProgressFromOffset → ExpandableNotificationRow.setContentAlpha。 */
        private void setSwipeContentAlpha(View target, float alpha) {
            if (target instanceof ListNotificationRow) {
                ((ListNotificationRow) target).setSwipeContentAlpha(alpha);
            } else {
                target.setAlpha(alpha);
            }
        }

        /**
         * SwipeHelper 在 NotificationStackScrollLayout 的稳定坐标空间里喂 VelocityTracker。
         * 本工程的 OnTouchListener 挂在会被按下动画缩到 0.9 的行上，ev 是行局部坐标
         * （ViewGroup 会按行的 inverse matrix 变换）；直接喂给 VelocityTracker 会让速度
         * 随缩放动画畸变甚至反向。这里复制事件并把位置改成 raw（屏幕稳定坐标）后再采样。
         */
        private void trackVelocity(MotionEvent ev) {
            if (vt == null) return;
            try {
                MotionEvent stable = MotionEvent.obtain(ev);
                stable.setLocation(ev.getRawX(), ev.getRawY());
                vt.addMovement(stable);
                stable.recycle();
            } catch (Throwable t) {
                try {
                    vt.addMovement(ev);
                } catch (Throwable ignored) {
                }
            }
        }

        private void recycle() {
            if (vt != null) {
                vt.recycle();
                vt = null;
            }
        }
    }

    private void setRowBusy(int delta) {
        busyRows = Math.max(0, busyRows + delta);
    }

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
        // 旧的自绘媒体样式（小米原生/安卓原生/基本功能）：外观仍用原来的 createMediaCard /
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
                rowTouchMap.remove(inner);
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
        creatingModalCopy = true;
        View copy;
        try {
            copy = createRow(item, false);
        } finally {
            creatingModalCopy = false;
        }
        rowTouchMap.remove(copy);
        copy.setOnTouchListener(null);
        copy.setClickable(false);
        copy.setFocusable(false);
        return copy;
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
            if (source == null) return;
            // Clone from the original native background, exactly like an experimental list row:
            // cloning the already-glassed list clone loses the original gradient/state on re-apply.
            View wrapped = source.wrapWithNativeBackground(new View(sourceRow.getContext()));
            if (!(wrapped instanceof NativeRowBackgroundPort)) return;
            NativeRowBackgroundPort holder = (NativeRowBackgroundPort) wrapped;
            if (holder.background == null) return;
            View background = holder.background;
            // Group children's native source background is GONE while the local
            // group is expanded; the list path forces it visible for that case.
            source.syncNativeBackground(holder, true);
            if (!MiGlassCardPort.apply(holder)) {
                Log.w(MergeShadeModule.TAG, "modal glass background apply failed; keeping gradient");
                return;
            }
            row.setBackground(null);
            row.setGlassBackground(holder);
            Log.i(MergeShadeModule.TAG, "modal glass background attached class="
                    + background.getClass().getSimpleName());
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "modal glass background attach failed; keeping gradient", t);
        }
    }

    private void appendManageAppSuffix(View row, DataStore.Item item) {
        try {
            TextView tv = rowTitleViews.get(row);
            if (tv == null) return;
            String app = item != null && item.appLabel != null ? item.appLabel : "";
            if (app.isEmpty()) return;
            String base = item.title == null ? "" : item.title;
            tv.setText(base + " [" + app + "]");
            tv.setSingleLine(true);
        } catch (Throwable ignored) {
        }
    }

    private void restoreManageAppSuffix(View row) {
        try {
            TextView tv = rowTitleViews.get(row);
            DataStore.Item item = rowItems.get(row);
            if (tv == null || item == null) return;
            tv.setText(item.title == null ? "" : item.title);
        } catch (Throwable ignored) {
        }
    }

    private ModalWindowViewPort.MenuActionHandler newModalMenuHandler(final DataStore.Item item) {
        return new ModalWindowViewPort.MenuActionHandler() {
            @Override
            public void onMenuMoreSettings() {
                managedExitMode = "MORE"; // 原生 more → animExitModal(MORE) 用 quickExit(-2,0.95,0.05)
                exitManageMode(true);
                listener.onOpenNotificationSettings(item.pkg);
            }

            @Override
            public void onMenuDisableNotifications() {
                // 确认弹窗点击确定后走这里：与原生确认后的顺序一致，DISABLE 模式退场并关闭应用通知。
                managedExitMode = "DISABLE";
                exitManageModeAnimated(true);
                listener.onDisableApp(item.pkg);
            }

            @Override
            public void onMenuDisableChannel() {
                // 新增项：确认后关闭当前通知所属通道；使用同一 DISABLE（fade-only）退场模式。
                managedExitMode = "DISABLE";
                exitManageModeAnimated(true);
                listener.onDisableChannel(item);
            }

            @Override
            public void onMenuCustomFold(boolean unfold) {
                // TODO：customFold 持久化未搬；原生确认后 saveCustomFold(±1) 并以 FOLD 模式退出。
                managedExitMode = "FOLD";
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
    private final class ModalHost extends FrameLayout {
        ModalHost(Context context) {
            super(context);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            if (miniWindowMorphActive) return true;
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP && modalHost == this && !modalHostExiting) {
                    if (managedModalPort != null && managedModalPort.handleBackPressed()) {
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
            miniWindowMorphLastTouchX = ev.getRawX();
            miniWindowMorphLastTouchY = ev.getRawY();
            if (miniWindowMorphActive) {
                handleMiniWindowMorphTouch(ev);
                return true;
            }
            if (modalHost != this || modalHostWindowManager == null || managedModalPort == null) {
                return super.dispatchTouchEvent(ev);
            }
            if (managedModalPort.isMiniWindowTracking()) {
                managedModalPort.onMiniWindowTouchEvent(ev);
                if (!managedModalPort.isMiniWindowTracking() && !miniWindowMorphActive) {
                    // 未过阈值就松手：回到模态状态的固定 glass 颜色。
                    applyModalMiniBarColor(false);
                }
                TouchTrace.ev("MINI_WINDOW_TRACKING_TOUCH", TouchTrace.motion(ev));
                return true;
            }
            if (managedModalPort.onMiniWindowInterceptTouch(ev)) {
                MotionEvent cancel = MotionEvent.obtain(ev);
                try {
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                } finally {
                    cancel.recycle();
                }
                managedModalPort.onMiniWindowTouchEvent(ev);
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
        final FrameLayout host = modalHost;
        if (host == null || ev == null) return;
        final int action = ev.getActionMasked();
        if (miniWindowMorphActive) {
            // 形变开始后 helper 已 detach 并清掉 tracking；不能再按“候选为空”补一次合成 DOWN，
            // 否则会把拖过末段后的手指状态错误重置。原样把 MOVE/UP 交给形变末段拖拽处理。
            host.dispatchTouchEvent(ev);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                modalGestureDownInjected = false;
            }
            return;
        }
        // 模态刚打开时可能还没完成首帧 layout / 还在入场缩放，合成 DOWN 的 rowAtRaw 检查会失败；
        // 这时不能把 downInjected 永久置 true（否则后续 MOVE 永远没起点）。只有 helper 真正
        // 接受了候选（mTouchingMiniWindowRow=true，此时还没越过 slop）才停止补 DOWN。
        boolean needDown = !modalGestureDownInjected;
        if (!needDown && managedModalPort != null && !managedModalPort.hasMiniWindowTouchCandidate()
                && !managedModalPort.isMiniWindowTracking()) {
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
            modalGestureDownInjected = true;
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
            modalGestureDownInjected = false;
        }
    }

    /** 形变已到终点但手指未松：按手指相对末段触摸点的位移拖动当前矩形，并同步最终 launchBounds。 */
    private void handleMiniWindowMorphTouch(MotionEvent ev) {
        if (!miniWindowMorphActive || ev == null) return;
        final int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            miniWindowMorphTouchDown = false;
            if (miniWindowMorphAwaitingRelease) {
                miniWindowMorphAwaitingRelease = false;
                Log.i(MergeShadeModule.TAG, "modal miniWindow stretch end release; send at "
                        + miniWindowMorphLaunch.targetBounds);
                afterMiniWindowMorph(miniWindowMorphHost, miniWindowMorphRow,
                        miniWindowMorphItem, miniWindowMorphLaunch, miniWindowMorphToken);
            }
            return;
        }
        if (action == MotionEvent.ACTION_MOVE && miniWindowMorphReachedEnd
                && miniWindowMorphAwaitingRelease) {
            float rawX = ev.getRawX();
            float rawY = ev.getRawY();
            int dx = Math.round(rawX - miniWindowMorphDragLastX);
            int dy = Math.round(rawY - miniWindowMorphDragLastY);
            miniWindowMorphDragLastX = rawX;
            miniWindowMorphDragLastY = rawY;
            if (dx != 0 || dy != 0) moveMiniWindowMorphBy(dx, dy);
        }
    }

    /** 末段拖动：矩形与即将发送的 ActivityOptions 任务外框一起移动，并限制在屏幕内。 */
    private void moveMiniWindowMorphBy(int dx, int dy) {
        if (!miniWindowMorphActive || miniWindowMorphLaunch == null
                || miniWindowMorphRow == null) return;
        android.graphics.Rect b = miniWindowMorphLaunch.targetBounds;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int cdx = Math.max(-b.left, Math.min(dm.widthPixels - b.right, dx));
        int cdy = Math.max(-b.top, Math.min(dm.heightPixels - b.bottom, dy));
        if (cdx == 0 && cdy == 0) return;
        ViewGroup.LayoutParams raw = miniWindowMorphRow.getLayoutParams();
        if (raw instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
            lp.leftMargin += cdx;
            lp.topMargin += cdy;
            miniWindowMorphRow.setLayoutParams(lp);
        }
        miniWindowMorphLaunch.offsetTarget(cdx, cdy);
        Log.i(MergeShadeModule.TAG, "modal miniWindow end drag dx=" + cdx + " dy=" + cdy
                + " target=" + b);
    }

    /**
     * 创建并显示独立 ModalHost。
     * 窗口层级：WindowManager(独立全屏 type 2017 窗口)
     *            └─ ModalHost FrameLayout（全屏透明，可点击空白退出，承载 miniBar helper 分发）
     *                 └─ modalHostFrameLayer (FrameLayout, MATCH_PARENT, 透明，为 transitionAlpha 预留)
     *                      ├─ ModalNotificationRow
     *                      ├─ miniBar
     *                      └─ mMenuSlot → 原生 mMenuContainer
     * 只允许存在一个 host：重复调用返回现有实例；destroy 时 modalHost 置 null 后可再次创建。
     * 模态已经彻底从 NotificationOverlayView 的 View 树移除：WindowManager 添加失败也不再把
     * ModalHost addView 到通知列表，而是返回 null 让调用方清理并保持通知列表原状。
     */
    private FrameLayout showModalHost(Context ctx) {
        if (modalHost != null) {
            updateModalHostGeometry();
            return modalHost;
        }
        ModalHost host = new ModalHost(ctx);
        host.setClipChildren(false);
        host.setClickable(true);
        host.setFocusable(true);
        host.setOnClickListener(v -> {
            if (modalHost == v && !modalHostExiting && !miniWindowMorphActive) exitManageModeAnimated(true);
        });
        // 用户实测后要求新模态「先不要做遮罩」：不创建、不 addView 任何 scrim/遮罩；
        // modalHostScrim 保持 null（animateModalHostScrim 直接 no-op），host/frameLayer 全透明。
        FrameLayout frameLayer = new FrameLayout(ctx);
        frameLayer.setClipChildren(false);
        frameLayer.setClickable(false);
        host.addView(frameLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        modalHost = host;
        modalHostScrim = null;
        modalHostFrameLayer = frameLayer;
        modalHostExiting = false;
        miniWindowRefreshAfterExit = false;
        modalHostWindowManager = null;
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) throw new IllegalStateException("WindowManager unavailable");
            wm.addView(host, newModalWindowLayoutParams());
            modalHostWindowManager = wm;
        } catch (Throwable t) {
            modalHostWindowManager = null;
            modalHost = null;
            modalHostScrim = null;
            modalHostFrameLayer = null;
            modalHostExiting = false;
            Log.w(MergeShadeModule.TAG, "modalHost window add failed, aborted", t);
            return null;
        }
        return host;
    }

    /** host 级遮罩 alpha 动画：进入用 enter(-2,0.75,0.3)，退出按 mode 用 exit(-2,0.9,0.3)/quickExit(-2,0.95,0.05)。 */
    private void animateModalHostScrim(boolean visible, boolean quick) {
        final View scrim = modalHostScrim;
        if (scrim == null) return;
        if (modalHostScrimAnim != null) {
            ValueAnimator old = modalHostScrimAnim;
            modalHostScrimAnim = null;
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
            if (modalHostScrim != scrim) return;
            float f = (float) a.getAnimatedValue();
            float v = from + (to - from) * f;
            if (v < 0f) v = 0f; else if (v > 1f) v = 1f;
            scrim.setAlpha(v);
        });
        va.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (modalHostScrim == scrim && !visible) scrim.setAlpha(0f);
            }
        });
        modalHostScrimAnim = va;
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
        final FrameLayout host = modalHost;
        if (host == null || modalHostExiting) return;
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
        View row = managedRow;
        View source = managedSourceRow;
        int rowLeft = 0;
        int rowTop = 0;
        int rowW = modalHostCardW;
        if (row != null && row.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams rlp = (FrameLayout.LayoutParams) row.getLayoutParams();
            if (source != null && source.getWidth() > 0) {
                int[] sl = new int[2];
                // 独立顶层窗口：host 原点就是屏幕 (0,0)，直接使用屏幕坐标。
                source.getLocationOnScreen(sl);
                rowLeft = sl[0];
                rowTop = sl[1];
                rowW = source.getWidth();
            } else {
                rowLeft = rlp.leftMargin;
                rowTop = rlp.topMargin;
                rowW = rlp.width > 0 ? rlp.width : modalHostCardW;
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
        if (managedMiniBar != null && !(managedMiniBar.getParent() instanceof ModalNotificationRow)
                && managedMiniBar.getParent() != managedRow
                && managedMiniBar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) managedMiniBar.getLayoutParams();
            int barW = blp.width > 0 ? blp.width : dp(60);
            int barH = blp.height > 0 ? blp.height : Math.max(1, Math.round(dpF(3.5f)));
            int newLeft = rowLeft + (rowW - barW) / 2;
            int newTop = Math.round(rowTop + modalHostLayerH + modalHostMiniExtraH - dpF(7.5f) - barH);
            if (blp.leftMargin != newLeft || blp.topMargin != newTop) {
                blp.leftMargin = newLeft;
                blp.topMargin = newTop;
                managedMiniBar.requestLayout();
            }
        }
    }

    /** 屏幕尺寸/方向变化时同步 host/row/menu/miniBar 几何。 */
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (modalHost != null) updateModalHostGeometry();
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (modalHost != null && !modalHostExiting) updateModalHostGeometry();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (miniWindowMorphActive) return;
        if (newConfig != null && newConfig.orientation != modalHostOrientation) {
            if (modalHost != null) {
                Log.i(MergeShadeModule.TAG, "modal orientation changed "
                        + modalHostOrientation + "->" + newConfig.orientation + ", exit immediately");
                // 用户要求：模态期间屏幕旋转，直接退出模态显示通知列表，不播过渡动画。
                exitModalHostModeImmediate(true);
            } else if (manageLayer != null || managedRow != null) {
                // 旧 ManageLayer 处理路径（群组/富样式等）同样直接退出，不留半旋转的模态。
                exitManageMode(true);
            }
        }
    }

    private void enterModalHostMode(final View sourceRow, final DataStore.Item item,
                                    final ModalNotificationRow row, final boolean autoKeyboard) {
        // 每次进入新模态默认普通退出 OTHER（收缩+位移）；菜单点击才会临时改为 MORE/DISABLE/FOLD。
        managedExitMode = "OTHER";
        afterModalExitAction = null;
        modalGestureDownInjected = false;
        modalHostOrientation = getResources().getConfiguration().orientation;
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
        managedSourceRow = sourceRow;
        managedOriginParent = null;
        managedOriginIndex = -1;
        managedOriginLp = null;
        managedOriginTouch = null;
        managedOriginClickable = false;
        managedOriginFocusable = false;
        if (showAppNameOnLongPress) appendManageAppSuffix(row, item);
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
        managedBodyContentView = null;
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
                    managedBodyContentView = cv;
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
        managedLiftPx = dpF(34f);
        managedBaseRowTop = cardTop;
        managedCollapsedHeight = h;
        managedExpandedHeight = layerH;
        managedPills = null;
        managedBasePillsTop = 0;
        managedImeShift = 0;
        managedIsGroup = false;
        managedItem = item;
        managedDiscardRow = false;
        manageExiting = false;
        managingPending = false;
        modalHostExiting = false;

        // ModalHost：独立窗口，使用屏幕坐标。
        modalHostCardW = w;
        modalHostLayerH = layerH;
        modalHostMiniExtraH = miniExtraH;
        // 第1项：高度目标用 row.getIntrinsicHeight()；实际高度走 setActualHeight（MODAL_ROW_ACTUAL_HEIGHT）。
        row.setCollapsedHeight(h);
        row.setExpandedHeight(layerH + miniExtraH);
        int initialActualHeight = textGrow > 0 ? h + miniExtraH : layerH + miniExtraH;
        row.setActualHeight(initialActualHeight);
        final FrameLayout host = showModalHost(ctx);
        if (host == null) {
            // 窗口创建失败时不再回退到通知列表层：把源行恢复原状，保持列表可见。
            try {
                sourceRow.setVisibility(View.VISIBLE);
                sourceRow.setScaleX(1f);
                sourceRow.setScaleY(1f);
            } catch (Throwable ignored) {
            }
            busyRows = 0;
            managedSourceRow = null;
            managedItem = null;
            managedBodyContentView = null;
            managedMiniBar = null;
            modalHostCardW = 0;
            modalHostLayerH = 0;
            modalHostMiniExtraH = 0;
            resetManagedGeometry();
            Log.w(MergeShadeModule.TAG, "modalHost enter aborted: window add failed pkg=" + item.pkg);
            return;
        }
        final int hostCardLeft = cardLeft;
        final int hostCardTop = cardTop;
        final FrameLayout frameLayer = modalHostFrameLayer;
        if (frameLayer == null) throw new IllegalStateException("modalHost frameLayer missing");

        try {

        // 高度由 row.setActualHeight → ModalContentView.onMeasure(mActualHeight) 决定，LayoutParams 高度用 WRAP_CONTENT。
        // 首帧就固定为折叠后起始高度，避免 WRAP_CONTENT 第一轮测量先取 expanded 自然高度（下缘闪到目标高度）。
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(w, initialActualHeight);
        rlp.leftMargin = hostCardLeft;
        rlp.topMargin = hostCardTop;
        frameLayer.addView(row, rlp);

        // 阶段 1：直接 inflate 原生 heads_up_mini_window_bar（R.id.mini_window_bar / mini_window_icon），
        // 使用原生尺寸与 translationY 公式；颜色按用户要求覆盖为固定玻璃色，可见性仍由 canSmallWindow 决定。
        View bar = null;
        if (canSmallWindow) {
            bar = attachNativeMiniWindowBar(ctx, (ModalNotificationRow) row, item);
        }
        managedMiniBar = bar;

        // 其余通知元素淡出（保留 root/list 隐藏；token 用 modalHost，不触碰旧 manageLayer）。
        if (rootFadeAnim != null) rootFadeAnim.cancel();
        root.setVisibility(View.VISIBLE);
        root.setAlpha(1f);
        ValueAnimator fadeOut = ValueAnimator.ofFloat(0f, 1f);
        fadeOut.setDuration(150);
        fadeOut.setInterpolator(new DecelerateInterpolator(1.2f));
        fadeOut.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            if (modalHost != host) return;
            root.setAlpha(1f - f);
        });
        fadeOut.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (modalHost == host && !modalHostExiting) {
                    root.setVisibility(View.INVISIBLE);
                    root.setAlpha(0f);
                }
            }
        });
        rootFadeAnim = fadeOut;
        fadeOut.start();

        // 挂 ModalWindowViewPort（外框层作为其 layer/menu slot 父容器），再按真实条件建原生菜单。
        ModalWindowViewPort port = ModalWindowViewPort.attach(frameLayer, row, bar, sourceRow);
        managedModalPort = port;
        if (hasFreeFormReply(item)) startManagedImeTracking();
        port.setMiniWindowLaunchHandler((launchedItem, reason, velocity) ->
                onModalMiniWindowLaunchRequested(port, launchedItem, reason, velocity));
        port.setupNativeMenu(item, newModalMenuHandler(item));
        // 第1项：进入 targetTranslationY 切原生 ModalWindowView.startEnterModalAnimation 公式：
        // translationY - max(collapsedHeight/2, intrinsicHeight + translationY - mMaxModalBottom)。
        float nativeTargetTy = computeModalTargetTranslationY(ctx, rl[1], h, layerH + miniExtraH);
        Log.i(MergeShadeModule.TAG, "modalHost enter geom: rl1=" + rl[1]
                + " collapsedH=" + h + " layerH=" + layerH + " miniExtraH=" + miniExtraH
                + " textGrow=" + textGrow + " nativeTargetTy=" + nativeTargetTy
                + " screenH=" + getResources().getDisplayMetrics().heightPixels);
        managedExitMode = "OTHER";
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
        host.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                try {
                    host.getViewTreeObserver().removeOnPreDrawListener(this);
                } catch (Throwable ignored) {
                }
                if (modalHost != host || modalHostExiting) return true;
                try {
                    port.startEnterModalAnimation(enterTargetHeight, nativeTargetTy, enterAnimateContent);
                } catch (Throwable t) {
                    Log.w(MergeShadeModule.TAG, "deferred startEnterModalAnimation failed", t);
                }
                return true;
            }
        });
        animateModalHostScrim(true, false);
        updateModalHostGeometry();
        // WindowManager.addView 后新窗口的 Surface 至少需要一帧才 show/首绘。源行在这之前保持
        // 可见（长按后的 pressedScale 状态），等独立窗口已经画过之后才隐藏；否则会闪出空白帧。
        host.postOnAnimation(() -> {
            if (modalHost != host || managedSourceRow != sourceRow) return;
            sourceRow.setVisibility(View.INVISIBLE);
            sourceRow.setScaleX(1f);
            sourceRow.setScaleY(1f);
        });
        if (autoKeyboard) {
            final View replyWrap = modalReplyAction != null
                    ? modalReplyAction.wrap
                    : (row.findViewWithTag("reply_input") != null ? row : null);
            if (replyWrap != null) {
                host.postDelayed(() -> {
                    if (modalHost == host) showReplyKeyboard(replyWrap);
                }, 180);
            }
        }
        } catch (Throwable t) {
            // 添加窗口之后任何异常都要把独立窗口连同 port/dialog/菜单清掉，否则会留下
            // 全屏可拦截触摸的透明层。源行恢复为正常列表卡。
            Log.w(MergeShadeModule.TAG, "modalHost enter failed pkg=" + item.pkg, t);
            try {
                sourceRow.setVisibility(View.VISIBLE);
                sourceRow.setScaleX(1f);
                sourceRow.setScaleY(1f);
            } catch (Throwable ignored) {
            }
            try {
                if (modalHost == host) hideModalHost(host, false);
            } catch (Throwable ignored2) {
                Log.w(MergeShadeModule.TAG, "modalHost failed-entry cleanup failed", ignored2);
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
        View bar = managedMiniBar;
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
        if (miniWindowMorphActive) return;
        final FrameLayout host = modalHost;
        if (host == null || modalHostExiting) return;
        modalHostExiting = true;
        hideModalReplyKeyboardIfAny();
        stopManagedImeTracking();
        String exitMode = managedExitMode == null ? "OTHER" : managedExitMode;
        if ("DISABLE".equals(exitMode)) {
            // 用户要求：模态动画结束、通知列表重新露出前，被禁用的通知已经消失。
            // 列表源行改 GONE（不是只 INVISIBLE 留空位），并在随后刷新时跳过对它播
            // 外部删除/补位动画；效果等同于列表直接以最终内容出现。
            suppressRemovalAnimationKey = managedItem != null ? managedItem.key : null;
            if (managedSourceRow != null) managedSourceRow.setVisibility(View.GONE);
        }
        // 第2项：原生只有 OTHER（位移退出）才会改变内容布局；FOCUS/DISABLE/FOLD/MORE 只做 transitionAlpha 淡出。
        if (managedBodyContentView != null && "OTHER".equals(exitMode)) {
            managedBodyContentView.setExpandedSelected(false);
            managedBodyContentView.selectLayout(true, true);
        }
        if (rootFadeAnim != null) {
            rootFadeAnim.cancel();
            rootFadeAnim = null;
        }
        root.setVisibility(View.VISIBLE);
        root.setAlpha(0f);
        ValueAnimator fadeIn = ValueAnimator.ofFloat(0f, 1f);
        fadeIn.setDuration(180);
        fadeIn.setInterpolator(new DecelerateInterpolator(1.4f));
        fadeIn.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            if (modalHost != host) return;
            root.setAlpha(f);
        });
        fadeIn.start();
        rootFadeAnim = fadeIn;
        FrameLayout.LayoutParams erlp = managedRow != null && managedRow.getLayoutParams() instanceof FrameLayout.LayoutParams
                ? (FrameLayout.LayoutParams) managedRow.getLayoutParams() : null;
        final int targetH = managedCollapsedHeight > 0 ? managedCollapsedHeight
                : (erlp != null ? erlp.height : 0);
        final ModalWindowViewPort exitingPort = managedModalPort;
        if (exitingPort == null) {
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
            if (managedSourceRow != null) managedSourceRow.setVisibility(View.VISIBLE);
            host.setAlpha(0f);
            try {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) host.getLayoutParams();
                lp.alpha = 0f;
                WindowManager wm = modalHostWindowManager;
                if (wm != null) wm.updateViewLayout(host, lp);
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "modal host alpha0 handoff failed", t);
            }
        };
        exitingPort.exitModal(exitMode, 0f, targetH, new Runnable() {
            @Override
            public void run() {
                if ("DISABLE".equals(exitMode)) {
                    hideModalHost(host, requestRefresh);
                    return;
                }
                // 等一帧让底层列表真正画出源行（窗口内容已经在 beforeComplete 透明）；
                // 下一帧再销毁独立窗口，窗口旧缓冲不会再和源行重叠。
                host.postOnAnimation(() -> {
                    if (modalHost == host) hideModalHost(host, requestRefresh);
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
        if (port == null || port != managedModalPort || modalHost == null || modalHostExiting
                || miniWindowMorphActive || item == null || item != managedItem) {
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
        managedExitMode = "DOWNPULL";
        // 列表若在清除前刷新，也不要为被启动的通知播删除/补位动画。
        suppressRemovalAnimationKey = item.key;
        port.detachMiniWindowTouchForLaunch();
        // 与原生的 300ms 淡出边界一致：退场完成时不立即拿“当前还未取消”的旧数据刷新，
        // 等下面的延迟 dismiss 真正移除通知后再刷新；若那时退场还没结束，请求会攒到 hideModalHost。
        exitModalHostModeAnimated(false);
        // 原生 mCollapseRunnable：启动后收起整个通知面板（此时 modalHostExiting=true，不会被重复退出）。
        DataStore.collapsePanels();

        // 原生要等 RemoteAnimation 结束后再 300ms 淡出、dismiss、reset；阶段 3 没有该回调，
        // 先用同样 300ms 延迟作为临时边界，阶段 4 再换成动画结束回调驱动。
        final DataStore.Item dismissItem = item;
        main.postDelayed(() -> {
            Log.i(MergeShadeModule.TAG, "modal miniWindow dismiss pkg=" + dismissItem.pkg);
            // 中途若已刷新过一次，suppress key 会被消费；真正清除前再设一次，跳过补位动画。
            suppressRemovalAnimationKey = dismissItem.key;
            boolean stillExiting = modalHostExiting;
            if (stillExiting) miniWindowRefreshAfterExit = true;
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
        final FrameLayout host = modalHost;
        final ModalNotificationRow row = port == null ? null : port.getModalRowForMiniWindow();
        if (host == null || row == null || snap == null || launch == null
                || launch.targetBounds == null || snap.width() <= 1 || snap.height() <= 1) {
            return false;
        }
        final int token = ++miniWindowMorphToken;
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
        final View morphBar = managedMiniBar;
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

        miniWindowMorphActive = true;
        miniWindowMorphItem = item;
        miniWindowMorphTouchDown = true;
        miniWindowMorphReachedEnd = false;
        miniWindowMorphAwaitingRelease = false;
        applyModalMiniBarColor(true);
        miniWindowMorphHost = host;
        miniWindowMorphRow = row;
        miniWindowMorphLaunch = launch;
        miniWindowMorphSent = false;
        managedExitMode = "DOWNPULL";
        suppressRemovalAnimationKey = item.key;
        port.detachMiniWindowTouchForLaunch();

        final ValueAnimator morph = ValueAnimator.ofFloat(0f, 1f);
        morph.setDuration(300L);
        morph.setInterpolator(new DecelerateInterpolator(1.3f));
        morph.addUpdateListener(a -> {
            if (!miniWindowMorphActive || miniWindowMorphToken != token || modalHost != host) return;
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
            if (gradient != null) {
                gradient.setColors(new int[]{
                        blendArgb(0x40FFFFFF, opaqueTop, f),
                        blendArgb(0x1FFFFFFF, opaqueBottom, f)
                });
                gradient.setCornerRadius(startRadius + (targetRadius - startRadius) * f);
            }
            row.requestLayout();
        });
        morph.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (miniWindowMorphAnim == animation) miniWindowMorphAnim = null;
                if (!miniWindowMorphActive || miniWindowMorphToken != token || modalHost != host) return;
                afterMiniWindowMorph(host, row, item, launch, token);
            }
        });
        miniWindowMorphAnim = morph;

        // 原生 onStartMiniWindowExpandAnimation 的 mCollapseRunnable：控制中心先收起，ModalHost
        // 留在独立窗口上继续完成本地形变（cancelManageMode / setItems 会被 morphActive 拦住）。
        DataStore.collapsePanels();
        morph.start();
        final Runnable timeout = new Runnable() {
            @Override
            public void run() {
                if (!miniWindowMorphActive || miniWindowMorphToken != token) return;
                Log.w(MergeShadeModule.TAG, "modal miniWindow morph timeout token=" + token);
                if (miniWindowMorphSent) finishMiniWindowMorph(host, item);
                else abortMiniWindowMorph(item, "timeout");
            }
        };
        miniWindowMorphTimeout = timeout;
        main.postDelayed(timeout, 1500L);
        Log.i(MergeShadeModule.TAG, "modal miniWindow morph start from=" + startL + "," + startT
                + "," + startR + "," + startB + " to=" + launch.targetBounds);
        return true;
    }

    private void afterMiniWindowMorph(FrameLayout host, ModalNotificationRow row, DataStore.Item item,
                                      DataStore.MiniWindowLaunch launch, int token) {
        if (!miniWindowMorphActive || miniWindowMorphToken != token || modalHost != host) return;
        if (miniWindowMorphTouchDown) {
            // 拉伸已结束（背景完全不透明），但手指还没抬：停在终点等手指。
            // 不立刻启动；之后的 MOVE 会按相对此刻触摸点的位移搬运矩形/最终 launchBounds，
            // 松开时才真正 PendingIntent.send。
            miniWindowMorphReachedEnd = true;
            miniWindowMorphAwaitingRelease = true;
            miniWindowMorphDragLastX = miniWindowMorphLastTouchX;
            miniWindowMorphDragLastY = miniWindowMorphLastTouchY;
            if (miniWindowMorphTimeout != null) {
                main.removeCallbacks(miniWindowMorphTimeout);
                miniWindowMorphTimeout = null;
            }
            Log.i(MergeShadeModule.TAG, "modal miniWindow morph stretch end; waiting for finger release"
                    + " at=" + miniWindowMorphDragLastX + "," + miniWindowMorphDragLastY);
            return;
        }
        if (!launch.send()) {
            Log.w(MergeShadeModule.TAG, "modal miniWindow morph send failed; cleanup");
            abortMiniWindowMorph(item, "send failed");
            return;
        }
        miniWindowMorphSent = true;
        Log.i(MergeShadeModule.TAG, "modal miniWindow morph send ok token=" + token);
        if (miniWindowMorphTimeout != null) {
            main.removeCallbacks(miniWindowMorphTimeout);
            miniWindowMorphTimeout = null;
        }
        final Runnable safetyTimeout = new Runnable() {
            @Override
            public void run() {
                if (!miniWindowMorphActive || miniWindowMorphToken != token || modalHost != host) return;
                Log.w(MergeShadeModule.TAG, "modal miniWindow morph post-send timeout token=" + token);
                finishMiniWindowMorph(host, item);
            }
        };
        miniWindowMorphTimeout = safetyTimeout;
        main.postDelayed(safetyTimeout, 3000L);
        // 不再用 RemoteTransition 接管：原生 MiuiFreeformModeAnimation 必须在后台照常跑，
        // 它才会把 freeform caption（顶部三点、底部小横条）的 SurfaceControl 移到小窗上。
        // 占位停在 targetRect 继续盖住原生展开动画，等它跑完（实测约 580ms）再开始 300ms 淡出。
        final ValueAnimator fade = ValueAnimator.ofFloat(1f, 0f);
        fade.setDuration(300L);
        fade.setInterpolator(new DecelerateInterpolator(1.4f));
        fade.addUpdateListener(a -> {
            if (miniWindowMorphActive && miniWindowMorphToken == token) row.setAlpha((float) a.getAnimatedValue());
        });
        fade.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (miniWindowMorphAnim == animation) miniWindowMorphAnim = null;
                if (!miniWindowMorphActive || miniWindowMorphToken != token || modalHost != host) return;
                finishMiniWindowMorph(host, item);
            }
        });
        final Runnable startFade = new Runnable() {
            @Override
            public void run() {
                if (!miniWindowMorphActive || miniWindowMorphToken != token || modalHost != host) return;
                miniWindowMorphFadeStarter = null;
                miniWindowMorphAnim = fade;
                fade.start();
            }
        };
        miniWindowMorphFadeStarter = startFade;
        main.postDelayed(startFade, 650L);
    }

    private void finishMiniWindowMorph(FrameLayout host, DataStore.Item item) {
        if (!miniWindowMorphActive || modalHost != host) return;
        cancelMiniWindowMorphCallbacks();
        suppressRemovalAnimationKey = item.key;
        DataStore.cancel(item);
        miniWindowMorphActive = false;
        miniWindowMorphSent = false;
        miniWindowMorphLaunch = null;
        miniWindowMorphRow = null;
        miniWindowMorphHost = null;
        miniWindowMorphItem = null;
        miniWindowMorphTouchDown = false;
        miniWindowMorphReachedEnd = false;
        miniWindowMorphAwaitingRelease = false;
        Log.i(MergeShadeModule.TAG, "modal miniWindow morph finish pkg=" + item.pkg);
        hideModalHost(host, true);
    }

    private void abortMiniWindowMorph(DataStore.Item item, String reason) {
        if (!miniWindowMorphActive) return;
        cancelMiniWindowMorphCallbacks();
        FrameLayout host = miniWindowMorphHost;
        miniWindowMorphActive = false;
        boolean hadSent = miniWindowMorphSent;
        miniWindowMorphSent = false;
        miniWindowMorphLaunch = null;
        miniWindowMorphRow = null;
        miniWindowMorphHost = null;
        miniWindowMorphItem = null;
        miniWindowMorphTouchDown = false;
        miniWindowMorphReachedEnd = false;
        miniWindowMorphAwaitingRelease = false;
        Log.w(MergeShadeModule.TAG, "modal miniWindow morph abort reason=" + reason);
        if (host != null && modalHost == host) hideModalHost(host, true);
        if (item != null && !hadSent) {
            // 若最终启动失败，尽量退回已有小窗启动路径（重新走一次，失败最终回 launch fallback）。
            try {
                boolean launched = DataStore.launchMiniWindowFromGesture(item);
                Log.i(MergeShadeModule.TAG, "modal miniWindow morph fallback launched=" + launched);
                if (launched) {
                    suppressRemovalAnimationKey = item.key;
                    DataStore.collapsePanels();
                    final DataStore.Item dismissItem = item;
                    main.postDelayed(() -> {
                        suppressRemovalAnimationKey = dismissItem.key;
                        DataStore.cancel(dismissItem);
                        listener.onRefreshRequested();
                    }, 300L);
                }
            } catch (Throwable t) {
                Log.w(MergeShadeModule.TAG, "modal miniWindow morph fallback failed", t);
            }
        }
    }

    /** 取消 morph 的 ValueAnimator / 超时 RPC，不改 `miniWindowMorphActive`（由调用方负责）。 */
    private void cancelMiniWindowMorphCallbacks() {
        if (miniWindowMorphAnim != null) {
            ValueAnimator a = miniWindowMorphAnim;
            miniWindowMorphAnim = null;
            a.removeAllUpdateListeners();
            a.removeAllListeners();
            if (a.isStarted() || a.isRunning()) a.cancel();
        }
        if (miniWindowMorphTimeout != null) {
            main.removeCallbacks(miniWindowMorphTimeout);
            miniWindowMorphTimeout = null;
        }
        if (miniWindowMorphFadeStarter != null) {
            main.removeCallbacks(miniWindowMorphFadeStarter);
            miniWindowMorphFadeStarter = null;
        }
        miniWindowMorphToken++;
    }

    /** ModalHost 路径退出收尾：销毁 port（含 removeRow/menu/content）、清理 host/row/源行恢复/root。 */
    private void hideModalHost(FrameLayout host, boolean requestRefresh) {
        if (modalHost != host) return;
        modalGestureDownInjected = false;
        hideModalReplyKeyboardIfAny();
        final boolean refreshAfterHide = requestRefresh || miniWindowRefreshAfterExit;
        miniWindowRefreshAfterExit = false;
        stopManagedImeTracking();
        if (managedModalPort != null) {
            managedModalPort.destroy();
            managedModalPort = null;
        }
        View row = managedRow;
        if (row != null) {
            row.animate().cancel();
            setRowClipping(row, false);
            row.setScaleX(1f);
            row.setScaleY(1f);
            row.setTranslationX(0f);
            row.setTranslationY(0f);
            row.setAlpha(1f);
            if (row.getParent() instanceof ViewGroup) {
                ((ViewGroup) row.getParent()).removeView(row);
            }
            restoreRowInteraction(row);
            restoreManageAppSuffix(row);
        }
        if (managedBodyContentView != null) {
            managedBodyContentView.finishTransition();
        }
        managedBodyContentView = null;
        managedBodyCollapsedView = null;
        managedBodyExpandedView = null;
        if (modalHostScrimAnim != null) {
            modalHostScrimAnim.cancel();
            modalHostScrimAnim = null;
        }
        if (modalHostScrim != null) modalHostScrim.setAlpha(0f);
        WindowManager hostWm = modalHostWindowManager;
        try {
            if (hostWm != null) hostWm.removeViewImmediate(host);
        } catch (Throwable t) {
            Log.w(MergeShadeModule.TAG, "remove modalHost failed", t);
        }
        modalHostWindowManager = null;
        modalHostScrim = null;
        modalHostFrameLayer = null;
        modalHost = null;
        modalHostExiting = false;
        modalHostCardW = 0;
        modalHostLayerH = 0;
        modalHostMiniExtraH = 0;
        boolean keepSourceGone = "DISABLE".equals(managedExitMode);
        if (managedSourceRow != null) {
            if (managedSourceRow instanceof ModalNotificationRow) {
                ((ModalNotificationRow) managedSourceRow).setIsRowInModalState(false);
            }
            managedSourceRow.setVisibility(keepSourceGone ? View.GONE : View.VISIBLE);
            managedSourceRow = null;
        }
        managedMiniBar = null;
        managedRow = null;
        managedPills = null;
        managedItem = null;
        managedOriginParent = null;
        managedOriginLp = null;
        managedOriginTouch = null;
        managedOriginIndex = -1;
        managedIsGroup = false;
        manageGrowAnim = null;
        if (rootFadeAnim != null) {
            rootFadeAnim.cancel();
            rootFadeAnim = null;
        }
        resetManagedGeometry();
        root.setAlpha(1f);
        root.setVisibility(View.VISIBLE);
        if (refreshAfterHide) listener.onRefreshRequested();
        Runnable afterExit = afterModalExitAction;
        afterModalExitAction = null;
        if (afterExit != null) afterExit.run();
    }

    /** ModalHost 路径立即退出：统一走 hideModalHost（取消动画/port.destroy/row/menu/源行/root/remove host）。 */
    private void exitModalHostModeImmediate(boolean requestRefresh) {
        FrameLayout host = modalHost;
        if (host == null) return;
        hideModalHost(host, requestRefresh);
    }

    private void enterManageMode(View sourceRow, DataStore.Item item, boolean group, boolean expandAction,
                                  boolean autoKeyboard) {
        if (manageLayer != null || modalHost != null) return;
        managedExitMode = "OTHER";
        final View source = sourceRow;
        // 模态副本（对应原生 ModalRowInflater 的 modalRow）：重新构建一份同样的行，原列表行原封不动。
        // 原列表行留着不删、不占位、不搬走 -> 退出时不需要 addView 回去 -> 不会「完成后下跳」。
        final View row = createModalCopy(item, group);
        if (!group && row instanceof ModalNotificationRow) {
            attachModalGlassBackground((ModalNotificationRow) row, source);
        }
        final RowAction action = (!group && expandAction) ? rowActions.get(row) : null;
        final boolean doExpand = action != null;
        // Experimental-list modals reuse the list window's existing glass backdrop:
        // a new WindowManager window applies its own blur and darkness on top of
        // the already-blurred control-center window. Use the same-window
        // ManageLayer/ModalWindowViewPort path for rows coming from the
        // experimental TreeRow; legacy entry points keep the ModalHost path.
        boolean experimentalGlassSource =
                NotificationStackHostPort.nativeStateForSourceRow(sourceRow) != null;
        if (!group && row instanceof ModalNotificationRow && !experimentalGlassSource) {
            enterModalHostMode(sourceRow, item, (ModalNotificationRow) row, autoKeyboard);
            return;
        }
        final float pressedScale = Math.max(0.88f, Math.min(1f, source.getScaleX()));
        source.animate().cancel();
        source.setScaleX(1f);
        source.setScaleY(1f);
        row.animate().cancel();
        // 取未变换坐标：按压缩放会让 getLocationInWindow 返回缩放后的左边界，导致卡片横移
        row.setScaleX(1f);
        row.setScaleY(1f);
        int[] rl = new int[2];
        source.getLocationInWindow(rl);
        View parentView = getParent() instanceof View ? (View) getParent() : null;
        int pWinX = 0;
        int pWinY = 0;
        if (parentView != null) {
            int[] pw = new int[2];
            parentView.getLocationInWindow(pw);
            pWinX = pw[0];
            pWinY = pw[1];
        }
        int w = source.getWidth();
        if (w <= 0) return;
        row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int h = row.getMeasuredHeight();
        if (h <= 0) return;
        busyRows = 0;
        // 原列表行立刻隐藏（对齐原生 ModalWindowView.enterModal：isRowInModalState=true 后
        // setVisibility(INVISIBLE)，ExpandableNotificationRow.setVisibility 也会在 modal 态强制 INVISIBLE）。
        // 模态副本在 layer 里显示；退出动画结束才把原行还原 VISIBLE -> 不再「原通知与模态重叠」。
        managedSourceRow = source;
        source.setVisibility(View.INVISIBLE);

        final float startScale = pressedScale;
        // 模态副本没有原卡槽/原占位：清空 origin 字段，退出时就不会走「插回原 parent」分支。
        managedOriginParent = null;
        managedOriginIndex = -1;
        managedOriginLp = null;
        managedOriginTouch = null;
        managedOriginClickable = false;
        managedOriginFocusable = false;
        // 管理态：标题后追加 " [APP名]"（仅单条通知；分组管理标题不变；开关关闭时不做）
        if (!group && showAppNameOnLongPress) appendManageAppSuffix(row, item);
        row.setOnTouchListener(null);
        row.setClickable(false);
        row.setFocusable(false);
        row.setPivotX(w / 2f);
        row.setPivotY(h / 2f);
        row.setScaleX(startScale);
        row.setScaleY(startScale);
        row.setTranslationX(0f);
        row.setTranslationY(0f);
        row.setAlpha(1f);

        // 可交互卡片：在搬进管理图层前先切到展开态并测量“展开后的高度”，
        // 这样悬浮卡片不会沿用折叠高度，下方管理圆片也能直接放到展开卡片的下面。
        int layerH = h;
        if (doExpand) {
            action.apply(true);
            row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            layerH = Math.max(h, row.getMeasuredHeight());
        }
        // 复刻原生「普通通知长按管理态」：正文在折叠 2 行内没显示完，但字不多（提到 8 行内能放下，
        // 对应 MiuiNotificationBigTextViewWrapper.mBigText maxLines=8）时，向上拉长卡片显示完整。
        int textGrow = 0;
        TextView rowBody = rowBodyViews.get(row);
        TextView rowBodyExpanded = rowBodyExpandedViews.get(row);
        ModalContentView modalBodyCv = rowBodyExpanded != null
                && rowBodyExpanded.getParent() instanceof ModalContentView
                ? (ModalContentView) rowBodyExpanded.getParent() : null;
        if (!group && !doExpand && rowBody != null) {
            try {
                android.text.Layout lay = rowBody.getLayout();
                int oldMax = rowBody.getMaxLines();
                if (lay != null && oldMax > 0 && lay.getLineCount() >= oldMax
                        && lay.getEllipsisCount(lay.getLineCount() - 1) > 0) {
                    if (modalBodyCv != null) {
                        // 对应原生 tryAnimEnterModal：setUserExpanded(true) + selectLayout(false, true)
                        // —— 不带动画，直接切到 expanded child 再量高度；8 行放得下才展开。
                        modalBodyCv.setIsContentExpandable(true);
                        modalBodyCv.setExpandedSelected(true);
                        modalBodyCv.selectLayout(false, true);
                        row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                        int mh = row.getMeasuredHeight();
                        android.text.Layout lay2 = rowBodyExpanded.getLayout();
                        boolean fits = lay2 != null && lay2.getLineCount() <= 8
                                && lay2.getEllipsisCount(Math.max(0, lay2.getLineCount() - 1)) == 0;
                        if (fits && mh > h) {
                            textGrow = mh - h;
                            managedBodyContentView = modalBodyCv;
                            managedBodyCollapsedView = rowBody;
                            managedBodyExpandedView = rowBodyExpanded;
                        } else {
                            modalBodyCv.setExpandedSelected(false);
                            modalBodyCv.setIsContentExpandable(false);
                            modalBodyCv.selectLayout(false, true);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 原生模板模态副本（ModalNotificationRow）的展开：对应原生
        // tryAnimEnterModal 的 setUserExpanded(true) + selectLayout(false, true)，换成 expanded child。
        if (textGrow == 0 && !group && !doExpand && row instanceof ModalNotificationRow) {
            try {
                ModalContentView cv = ((ModalNotificationRow) row).getPrivateLayout();
                if (cv.getExpandedChild() != null) {
                    cv.setIsContentExpandable(true);
                    cv.setExpandedSelected(true);
                    cv.selectLayout(false, true);
                    row.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    int mh = row.getMeasuredHeight();
                    if (mh > h) {
                        textGrow = mh - h;
                        managedBodyContentView = cv;
                        // 观察到的原生顺序：展开模态时图标跟着标题+前两行先随卡片上浮，
                        // 高度展开接近结束时才做 contracted→expanded 切换（图标这时才回到中间高度）。
                        // 所以先把 visibleType 设回 contracted，末段由 grow animator 触发 selectLayout。
                        cv.setExpandedSelected(false);
                        cv.selectLayout(false, true);
                    } else {
                        cv.setExpandedSelected(false);
                        cv.setIsContentExpandable(false);
                        cv.selectLayout(false, true);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (textGrow > 0) {
            layerH += textGrow;
        }

        final Context ctx = getContext();
        final ManageLayer layer = new ManageLayer(ctx);
        layer.setClipChildren(false);
        // 取消压暗：管理态背景保持原样，图层自己消费空白处点击用于退出管理
        layer.setClickable(true);
        layer.setOnClickListener(v -> exitManageModeAnimated(true));

        final int cardLeft = rl[0] - pWinX;
        final int cardTop = rl[1] - pWinY;
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(w, layerH);
        rlp.gravity = Gravity.TOP | Gravity.START;
        rlp.leftMargin = cardLeft;
        rlp.topMargin = cardTop;
        layer.addView(row, rlp);

        // 卡片下方的操作圆片：与卡片同宽并水平居中在卡片正下方
        final float targetScale = 1.0f;
        managedLiftPx = dpF(34f);
        // 第3步：走 ModalWindowViewPort 的原生模板模态不再创建/显示旧的四粒胶囊与旧文字按钮；
        // 原生菜单由 ModalWindowViewPort 的 mMenuSlot 承载（miui_notification_modal_menu 的 1/3 个按钮）。
        // 其它 fallback 行（群组/自绘/媒体等）仍走旧 pills。
        final boolean useModalPort = !group && !doExpand && action == null && row instanceof ModalNotificationRow;
        final boolean canSmallWindow = !group && DataStore.canOpenInSmallWindow(item);
        final int miniExtraH = canSmallWindow ? Math.max(1, Math.round(dpF(3.5f))) : 0;
        if (miniExtraH > 0) {
            rlp.height = layerH + miniExtraH;
            row.requestLayout();
        }
        if (textGrow > 0) {
            // 进场动画：高度从折叠高 h 长到 layerH（上边沿升高）。
            rlp.height = h + miniExtraH;
            row.requestLayout();
        }
        LinearLayout pills = null;
        if (!useModalPort) {
            pills = new LinearLayout(ctx);
            pills.setOrientation(LinearLayout.HORIZONTAL);
            pills.setGravity(Gravity.CENTER);
            if (!group && DataStore.canDisableChannel(item)) {
                addPill(pills, "关闭频道通知", PillIconView.ICON_DISMISS, () -> {
                    exitManageMode(true);
                    listener.onDisableChannel(item);
                });
            }
            if (!group && DataStore.canDisableApp(item.pkg)) {
                addPill(pills, "关闭应用通知", PillIconView.ICON_DISMISS, () -> {
                    exitManageMode(true);
                    listener.onDisableApp(item.pkg);
                });
            }
            if (canSmallWindow) {
                addPill(pills, "小窗打开", PillIconView.ICON_SMALL_WINDOW, () -> {
                    exitManageMode(true);
                    listener.onOpenInSmallWindow(item);
                });
            }
            addPill(pills, "更多设置", PillIconView.ICON_MORE, () -> {
                exitManageMode(true);
                listener.onOpenNotificationSettings(item.pkg);
            });
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                    w, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.gravity = Gravity.TOP | Gravity.START;
            plp.leftMargin = cardLeft;
            float visualBottom = cardTop + layerH / 2f + (layerH / 2f) * targetScale - managedLiftPx;
            managedBasePillsTop = Math.round(visualBottom + dpF(34f));
            plp.topMargin = managedBasePillsTop;
            layer.addView(pills, plp);
            pills.setAlpha(0f);
        }
        managedBaseRowTop = cardTop;
        managedCollapsedHeight = h;
        managedExpandedHeight = layerH;
        managedImeShift = 0;

        // ---- 小窗手势（复刻原生 heads_up_mini_window_bar）：底部短横线 + 下拉
        // 原生：60dp×3.5dp、2dp 圆角、距底 7.5dp、颜色 #33000000；只有 canSlide 才显示。
        if (canSmallWindow) {
            View bar = new View(ctx);
            GradientDrawable barBg = new GradientDrawable();
            barBg.setShape(GradientDrawable.RECTANGLE);
            barBg.setCornerRadius(dpF(2f));
            // 原生 color/mini_window_bar_color：日间 #33000000，夜间 #33ffffff。
            // 注意不能在 SystemUI 进程里用 UiKit.DARK（只有 App 的 Activity 会 UiKit.configure）。
            boolean nightBar = (getContext().getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            barBg.setColor(nightBar ? 0x33FFFFFF : 0x33000000);
            bar.setBackground(barBg);
            int barH = Math.max(1, Math.round(dpF(3.5f)));
            int barW = dp(60);
            FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(barW, barH);
            barLp.gravity = Gravity.TOP | Gravity.START;
            // 水平对齐卡片中心（不能 CENTER_HORIZONTAL——那是整层屏幕中心）；
            // 垂直要减掉管理态的上浮 managedLiftPx（进管理态后 row translationY = -lift）。
            barLp.leftMargin = cardLeft + (w - barW) / 2;
            // 先用「未上浮」的卡片底边定位，随后与 row 的进场动画一起 translationY 到 -managedLiftPx，
            // 这样横线是跟着卡片一起浮上来的，而不是凭空在终点淡入（对齐原生 modal 起始时 alpha0→1 同 ease）。
            barLp.topMargin = Math.round(cardTop + layerH + miniExtraH - dpF(7.5f) - barH);
            layer.addView(bar, barLp);
            bar.setAlpha(0f);
            managedMiniBar = bar;
            miniWindowDrag = new MiniWindowDragController(ctx, row, bar, pills,
                    new MiniWindowDragController.Callback() {
                        @Override
                        public void onTrackingStart() {
                            stopManagedImeTracking();
                        }

                        @Override
                        public void onTrackingUpdate(float alpha) {
                        }

                        @Override
                        public void onTrackingEnd() {
                        }

                        @Override
                        public void onTriggered() {
                            miniWindowDrag = null;
                            exitManageMode(true);
                            listener.onOpenInSmallWindow(item);
                        }
                    });
        }

        // 其余通知元素：淡出隐藏（不做压暗、不做模糊）
        if (rootFadeAnim != null) rootFadeAnim.cancel();
        root.setVisibility(View.VISIBLE);
        root.setAlpha(1f);
        ValueAnimator fadeOut = ValueAnimator.ofFloat(0f, 1f);
        fadeOut.setDuration(150);
        fadeOut.setInterpolator(new DecelerateInterpolator(1.2f));
        fadeOut.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            if (manageLayer != layer) return;
            root.setAlpha(1f - f);
        });
        fadeOut.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (manageLayer == layer && !manageExiting) {
                    root.setVisibility(View.INVISIBLE);
                    root.setAlpha(0f);
                }
            }
        });
        rootFadeAnim = fadeOut;

        LayoutParams layerLp;
        if (parentView != null && parentView.getWidth() > 0 && parentView.getHeight() > 0) {
            layerLp = new LayoutParams(parentView.getWidth(), parentView.getHeight());
            layerLp.leftMargin = -getLeft();
            layerLp.topMargin = -getTop();
        } else {
            layerLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        addView(layer, layerLp);
        manageLayer = layer;
        managedRow = row;
        managedItem = item;
        managedPills = pills;
        managedIsGroup = group;
        manageExiting = false;
        managedDiscardRow = false;
        managingPending = false;

        fadeOut.start();

        // 按压缩小后回到原本大小（1.0）并略微上浮（无横向位移）
        // 原生是「下边界拉伸」：上边界不动，只把高度向下长（不额外减 translationY）。
        final float liftWithExtra = -managedLiftPx - miniExtraH;
        // 第1-2步：已走原生模板的 ModalNotificationRow 交给 ModalWindowViewPort（原生 ModalWindowView 壳层）；
        // 其它群组/QQ旧自绘/媒体/回复等行 managedModalPort=null，继续走下面的旧 ManageLayer 动画兜底。
        if (useModalPort) {
            ModalWindowViewPort port = ModalWindowViewPort.attach(layer, (ModalNotificationRow) row, managedMiniBar, source);
            managedModalPort = port;
            port.setupNativeMenu(item, new ModalWindowViewPort.MenuActionHandler() {
                @Override
                public void onMenuMoreSettings() {
                    managedExitMode = "MORE"; // 原生 more → animExitModal(MORE) 用 quickExit(-2,0.95,0.05)
                    exitManageMode(true);
                    listener.onOpenNotificationSettings(item.pkg);
                }
                @Override
                public void onMenuDisableNotifications() {
                    // 原生先弹 ModalDialog 确认后关闭通知；本工程暂无 ModalDialog 移植，直接执行同样的最终动作。
                    managedExitMode = "DISABLE";
                    exitManageMode(true);
                    listener.onDisableApp(item.pkg);
                }
                @Override
                public void onMenuCustomFold(boolean unfold) {
                    // TODO 第3步后续：原生会确认后 saveCustomFold(pkg+"_customFold", ±1) 并退出；本工程暂无 customFold 设置桥。
                    managedExitMode = "FOLD";
                    exitManageMode(true);
                }
            });            // 原生 startEnterModalAnimation：enter ease(-2,0.75,0.3) 驱动 translationY + MODAL_ROW_ACTUAL_HEIGHT + scale；
            // 目标 translationY 保持旧壳层的 liftWithExtra（pills 按它定位）；miniBar alpha→1 同 ease。
            port.startEnterModalAnimation(layerH + miniExtraH, liftWithExtra, textGrow > 0);
        } else {
            float enterScaleAmp = Math.max(Math.abs(targetScale - row.getScaleX()),
                    Math.abs(targetScale - row.getScaleY()));
            float enterTransAmp = Math.abs(liftWithExtra - row.getTranslationY());
            MiuixSpringEase.Spring enterEase = MiuixSpringEase.enter(
                    enterScaleAmp, MiuixSpringEase.MIN_VISIBLE_SCALE,
                    enterTransAmp, MiuixSpringEase.MIN_VISIBLE_PIXELS);
            row.animate().scaleX(targetScale).scaleY(targetScale).translationY(liftWithExtra)
                    .setDuration(enterEase.durationMs())
                    .setInterpolator(enterEase)
                    .start();
            if (textGrow > 0) {
                final int growFrom = h + miniExtraH;
                final int growTo = layerH + miniExtraH;
                manageBodyTransformStarted = false;
                // 原生 startEnterModalAnimation 一开始就 setUserExpanded(true)+selectLayout(true,false)；
                // 不能等高度 f>=0.82 才切，否则 expanded 独有的 actions 容器不参与 transformFrom 的
                // CrossFadeHelper 淡入，表现为按钮在卡片已经长到位置后才突然出现。
                if (managedBodyContentView != null) {
                    managedBodyContentView.setExpandedSelected(true);
                    managedBodyContentView.selectLayout(true, true);
                    manageBodyTransformStarted = true;
                }
                final ValueAnimator grow = ValueAnimator.ofFloat(0f, 1f);
                MiuixSpringEase.Spring growEase = MiuixSpringEase.enter(
                        Math.abs(growTo - growFrom), MiuixSpringEase.MIN_VISIBLE_PIXELS);
                grow.setDuration(growEase.durationMs());
                grow.setInterpolator(growEase);
                grow.addUpdateListener(a -> {
                    if (manageLayer != layer) return;
                    float f = (float) a.getAnimatedValue();
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) row.getLayoutParams();
                    lp.height = Math.round(growFrom + (growTo - growFrom) * f);
                    row.requestLayout();
                });
                manageGrowAnim = grow;
                grow.start();
            }
            if (managedMiniBar != null) {
                // 原生：startEnterModalAnimation() 里 miniWindowBar alpha 0→1 用与 modal 入场相同的 ease；
                // 且 bar 是 modalRow 的子 view，会跟着 row 的 translation/缩放一起动。
                MiuixSpringEase.Spring miniBarEase = MiuixSpringEase.enter(
                        Math.abs(1f - managedMiniBar.getAlpha()), MiuixSpringEase.MIN_VISIBLE_ALPHA,
                        Math.abs(liftWithExtra - managedMiniBar.getTranslationY()), MiuixSpringEase.MIN_VISIBLE_PIXELS);
                managedMiniBar.animate().alpha(1f).translationY(liftWithExtra)
                        .setDuration(miniBarEase.durationMs())
                        .setInterpolator(miniBarEase)
                        .start();
            }
        }
        if (pills != null) {
            pills.animate().alpha(1f).setDuration(180).setStartDelay(40).start();
        }
        if (doExpand && "r".equals(action.tag)) {
            startManagedImeTracking();
            if (autoKeyboard) {
                final View wrapForIme = action.wrap;
                wrapForIme.postDelayed(() -> {
                    if (manageLayer == layer && action.expanded) showReplyKeyboard(wrapForIme);
                }, 180);
            }
        } else if (hasFreeFormReply(item) && useModalPort) {
            startManagedImeTracking();
            if (autoKeyboard) {
                row.postDelayed(() -> {
                    if (manageLayer == layer && modalHost == null) showReplyKeyboard(row);
                }, 180);
            }
        }
    }

    /**
     * 管理态的全屏层。触摸先交给 MiniWindowDragController：
     * 没开始拖返回 false（原来的点击空白退出不受影响），进入 tracking 后返回 true 独占。
     */
    private final class ManageLayer extends FrameLayout {
        ManageLayer(Context context) {
            super(context);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            MiniWindowDragController d = miniWindowDrag;
            if (d != null && manageLayer == this && d.onTouchEvent(ev)) return true;
            return super.onTouchEvent(ev);
        }
    }

    private void cancelMiniWindowDrag() {
        MiniWindowDragController d = miniWindowDrag;
        if (d != null) d.cancel();
    }

    private void addPill(LinearLayout parent, String label, int iconType, Runnable action) {
        Context ctx = getContext();
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.VERTICAL);
        pill.setGravity(Gravity.CENTER_HORIZONTAL);
        pill.setClickable(true);
        pill.setFocusable(true);

        FrameLayout chip = new FrameLayout(ctx);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0x38FFFFFF);
        circle.setStroke(Math.max(1, dp(1)), 0x59FFFFFF);
        chip.setBackground(circle);
        View icon;
        if (iconType == PillIconView.ICON_SMALL_WINDOW) {
            // 小窗图标用 GradientDrawable 的透明填充 + 白色 stroke 绘制，避免 Canvas 描边在部分
            // HyperOS 图形栈上被栅格化成实心白块；边框粗细与其它圆片图标一致（1.9dp）。
            FrameLayout outlineBox = new FrameLayout(ctx);
            View outline = new View(ctx);
            GradientDrawable line = new GradientDrawable();
            line.setShape(GradientDrawable.RECTANGLE);
            line.setColor(0x00000000);
            line.setStroke(Math.max(1, Math.round(dpF(1.9f))), 0xFFFFFFFF);
            line.setCornerRadius(dpF(2.2f));
            outline.setBackground(line);
            FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(dp(13), dp(17));
            olp.gravity = Gravity.CENTER;
            outlineBox.addView(outline, olp);
            icon = outlineBox;
        } else {
            icon = new PillIconView(ctx, iconType);
        }
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(26), dp(26));
        ilp.gravity = Gravity.CENTER;
        chip.addView(icon, ilp);
        pill.addView(chip, new LinearLayout.LayoutParams(dp(52), dp(52)));

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xE6FFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(8);
        pill.addView(tv, tlp);

        pill.setOnClickListener(v -> action.run());
        // 所有圆片使用相同宽度，使圆形图标中心等间距（此前按文字宽度 wrap_content，文字长短不同会让间距不等）。
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                dp(92), ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(16);
        plp.rightMargin = dp(16);
        parent.addView(pill, plp);
    }

    private void resetManagedGeometry() {
        managedImeTracking = false;
        removeCallbacks(managedImeTracker);
        managedBaseRowTop = 0;
        managedBasePillsTop = 0;
        managedCollapsedHeight = 0;
        managedExpandedHeight = 0;
        managedImeShift = 0;
    }

    /**
     * 外部点击退出管理。普通通知：圆片淡出、卡片缩放/上浮恢复、其余通知淡入。
     * 可交互卡片（已展开输入框/按钮）：完整收起动画——从当前（可能因键盘上移的）位置和展开高度，
     * 同步把 topMargin 移回原卡槽、translationY 从 -lift 回到 0、卡片高度从展开高度缩回折叠高度，
     * 小圆片淡出、通知列表淡入；动画结束后才折回内容并插回原列表，不再出现“短动画后闪回”。
     */
    private void exitManageModeAnimated(final boolean requestRefresh) {
        if (miniWindowMorphActive) return;
        if (modalHost != null) {
            exitModalHostModeAnimated(requestRefresh);
            return;
        }
        final FrameLayout layer = manageLayer;
        if (layer == null || manageExiting) return;
        manageExiting = true;
        stopManagedImeTracking();
        cancelMiniWindowDrag();
        if (manageGrowAnim != null) {
            manageGrowAnim.cancel();
            manageGrowAnim = null;
        }
        if (managedBodyContentView != null) {
            managedBodyContentView.setExpandedSelected(false);
            managedBodyContentView.selectLayout(true, true);
        }
        if (managedMiniBar != null && managedModalPort == null) {
            managedMiniBar.animate().cancel();
            managedMiniBar.animate().alpha(0f).setDuration(80).start();
        }
        RowAction action = managedRow == null ? null : rowActions.get(managedRow);
        if (action != null && "r".equals(action.tag)) hideReplyKeyboard(action.wrap);
        if (rootFadeAnim != null) {
            rootFadeAnim.cancel();
            rootFadeAnim = null;
        }
        final View row = managedRow;
        final LinearLayout pills = managedPills;

        if (managedModalPort != null) {
            // 第1-2步：原生 ModalWindowView.exitModal(FOCUS) 壳层。FOCUS → mExitModalTranslationEase(-2,0.9,0.3)；
            // 目标 Exit ModalAnim=1、height=源行折叠高、translationY=0、scale=1。
            if (managedPills != null) {
                managedPills.animate().cancel();
                managedPills.animate().alpha(0f).setDuration(90).start();
            }
            root.setVisibility(View.VISIBLE);
            root.setAlpha(0f);
            ValueAnimator fadeIn = ValueAnimator.ofFloat(0f, 1f);
            fadeIn.setDuration(180);
            fadeIn.setInterpolator(new DecelerateInterpolator(1.4f));
            fadeIn.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                if (manageLayer != layer) return;
                root.setAlpha(f);
            });
            fadeIn.start();
            rootFadeAnim = fadeIn;
            FrameLayout.LayoutParams portLp = row != null && row.getLayoutParams() instanceof FrameLayout.LayoutParams
                    ? (FrameLayout.LayoutParams) row.getLayoutParams() : null;
            final int portTargetH = managedCollapsedHeight > 0 ? managedCollapsedHeight
                    : (portLp != null ? portLp.height : 0);
            final ModalWindowViewPort exitingPort = managedModalPort;
        String exitMode = managedExitMode == null ? "OTHER" : managedExitMode;
            exitingPort.exitModal(exitMode, 0f, portTargetH, new Runnable() {
                @Override
                public void run() {
                    if (manageLayer == layer) finishManageExit(layer, requestRefresh);
                }
            });
            return;
        }
        if (row != null && action != null && action.expanded
                && row.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            final FrameLayout.LayoutParams rlp = (FrameLayout.LayoutParams) row.getLayoutParams();
            final int startTop = rlp.topMargin;
            final int startHeight = rlp.height;
            final int endHeight = managedCollapsedHeight > 0 ? managedCollapsedHeight : startHeight;
            final int endTop = managedBaseRowTop;
            final float startTranslation = row.getTranslationY();

            if (pills != null) pills.setAlpha(1f);
            row.animate().cancel();
            root.setVisibility(View.VISIBLE);
            root.setAlpha(0f);

            // 两段式退场（不回依赖 clipChildren，避免输入框/按钮画到卡片外）：
            //  1) 前 ~28%：卡片保持展开高度与位置，只把输入区/按钮行 alpha 1→0；
            //  2) 后 ~72%：此时 wrap 已 GONE（不会溢出、也不会被压扁），再把卡片高度从展开值
            //     平滑缩到折叠值、topMargin 回原卡槽、translationY 回 0，同时列表淡入、圆片淡出。
            final float fadeEnd = 0.28f;
            final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(340);
            anim.setInterpolator(new DecelerateInterpolator(1.4f));
            anim.addUpdateListener(a -> {
                if (manageLayer != layer) return;
                float f = (float) a.getAnimatedValue();
                if (f < fadeEnd) {
                    float t = f / fadeEnd;
                    action.wrap.setAlpha(1f - t);
                    if (pills != null) pills.setAlpha(1f - t);
                    root.setAlpha(t * 0.35f);
                    return;
                }
                if (action.expanded) {
                    // 展开区已淡出为 0，再切回折叠内容；外层 row 仍保持 startHeight，不会跳高度。
                    action.apply(false);
                }
                float g = (f - fadeEnd) / (1f - fadeEnd);
                rlp.topMargin = Math.round(startTop + (endTop - startTop) * g);
                rlp.height = Math.round(startHeight + (endHeight - startHeight) * g);
                row.setTranslationY(startTranslation + (0f - startTranslation) * g);
                row.setScaleX(1f);
                row.setScaleY(1f);
                row.requestLayout();
                if (pills != null) pills.setAlpha(0f);
                root.setAlpha(0.35f + 0.65f * g);
            });
            anim.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override
                public void onAnimationCancel(Animator a) {
                    cancelled = true;
                }

                @Override
                public void onAnimationEnd(Animator a) {
                    if (manageExitAnim == anim) manageExitAnim = null;
                    if (cancelled || manageLayer != layer) return;
                    finishManageExit(layer, requestRefresh);
                }
            });
            manageExitAnim = anim;
            anim.start();
            return;
        }

        // 普通通知（无展开内容）的退出：保留原来的短上浮恢复 + 列表淡入。
        if (managedPills != null) {
            managedPills.animate().cancel();
            managedPills.animate().alpha(0f).setDuration(90).start();
        }
        // 背景通知淡入
        root.setVisibility(View.VISIBLE);
        root.setAlpha(0f);
        ValueAnimator fadeIn = ValueAnimator.ofFloat(0f, 1f);
        fadeIn.setDuration(180);
        fadeIn.setInterpolator(new DecelerateInterpolator(1.4f));
        fadeIn.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            if (manageLayer != layer) return;
            root.setAlpha(f);
        });
        fadeIn.start();
        rootFadeAnim = fadeIn;

        if (row != null) {
            row.animate().cancel();
            FrameLayout.LayoutParams erlp = row.getLayoutParams() instanceof FrameLayout.LayoutParams
                    ? (FrameLayout.LayoutParams) row.getLayoutParams() : null;
            final int fromH = erlp != null ? erlp.height : 0;
            final int toH = managedCollapsedHeight > 0 ? managedCollapsedHeight : fromH;
            final float fromTy = row.getTranslationY();
            if (fromH != toH) {
                // 进场时被拉长（textGrow/miniExtraH）的卡片，退出也要动画缩回折叠高度，
                // 顺带 translationY 回 0（不是一下子跳回去）。
                final ValueAnimator shrink = ValueAnimator.ofFloat(0f, 1f);
                MiuixSpringEase.Spring shrinkEase = MiuixSpringEase.exit(
                        Math.abs(fromH - toH), MiuixSpringEase.MIN_VISIBLE_PIXELS,
                        Math.abs(fromTy), MiuixSpringEase.MIN_VISIBLE_PIXELS);
                shrink.setDuration(shrinkEase.durationMs());
                shrink.setInterpolator(shrinkEase);
                shrink.addUpdateListener(a -> {
                    if (manageLayer != layer) return;
                    float f = (float) a.getAnimatedValue();
                    row.setScaleX(1f);
                    row.setScaleY(1f);
                    row.setTranslationX(0f);
                    row.setTranslationY(fromTy * (1f - f));
                    erlp.height = Math.round(fromH + (toH - fromH) * f);
                    row.requestLayout();
                });
                shrink.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (manageExitAnim == shrink) manageExitAnim = null;
                        // 先让模态停在最终 contracted 布局并经过一次 measure/layout 再切回源行；
                        // 之前 shrink 190ms 结束时文字 crossfade 仍差最后一帧，源行立刻显示会下跳。
                        if (managedBodyContentView != null) managedBodyContentView.finishTransition();
                        row.requestLayout();
                        row.postDelayed(() -> {
                            // 试验：退出后不再请求 refresh/rebuild，确认下跳是否来自后续列表重建。
                            if (manageLayer == layer) finishManageExit(layer, false);
                        }, 32);
                    }
                });
                manageExitAnim = shrink;
                shrink.start();
            } else {
                float exitScaleAmp = Math.max(Math.abs(1f - row.getScaleX()),
                        Math.abs(1f - row.getScaleY()));
                MiuixSpringEase.Spring exitEase = MiuixSpringEase.exit(
                        exitScaleAmp, MiuixSpringEase.MIN_VISIBLE_SCALE,
                        Math.abs(row.getTranslationX()), MiuixSpringEase.MIN_VISIBLE_PIXELS,
                        Math.abs(row.getTranslationY()), MiuixSpringEase.MIN_VISIBLE_PIXELS);
                row.animate().scaleX(1f).scaleY(1f).translationY(0f).translationX(0f)
                        .setDuration(exitEase.durationMs())
                        .setInterpolator(exitEase)
                        .withEndAction(() -> finishManageExit(layer, requestRefresh))
                        .start();
            }
        } else {
            finishManageExit(layer, requestRefresh);
        }
    }

    private void finishManageExit(FrameLayout layer, boolean requestRefresh) {
        if (manageLayer != layer) return;
        stopManagedImeTracking();
        if (manageExitAnim != null) {
            ValueAnimator a = manageExitAnim;
            manageExitAnim = null;
            a.cancel();
        }
        if (managedModalPort != null) {
            managedModalPort.destroy();
            managedModalPort = null;
        }
        manageLayer = null;
        manageExiting = false;
        View row = managedRow;
        if (row != null) {
            row.animate().cancel();
            setRowClipping(row, false);
            row.setScaleX(1f);
            row.setScaleY(1f);
            row.setTranslationX(0f);
            row.setTranslationY(0f);
            row.setAlpha(1f);
            restoreRowInteraction(row);
            collapseManagedAction(row);
            if (row.getParent() instanceof ViewGroup) {
                ((ViewGroup) row.getParent()).removeView(row);
            }
            removePlaceholder();
            if (managedOriginParent != null && managedOriginIndex >= 0) {
                try {
                    int idx = Math.min(managedOriginIndex, managedOriginParent.getChildCount());
                    managedOriginParent.addView(row, idx, managedOriginLp);
                } catch (Throwable ignored) {
                    if (requestRefresh) listener.onRefreshRequested();
                }
            }
        }
        removePlaceholder();
        removeView(layer);
        if (row != null) restoreManageAppSuffix(row);
        if (managedBodyExpandedView != null) {
            managedBodyExpandedView.setVisibility(View.GONE);
            managedBodyExpandedView.setAlpha(0f);
            managedBodyExpandedView = null;
        }
        managedBodyCollapsedView = null;
        if (managedBodyContentView != null) {
            managedBodyContentView.finishTransition();
            managedBodyContentView = null;
        }
        if (managedSourceRow != null) {
            managedSourceRow.setVisibility(View.VISIBLE);
            managedSourceRow = null;
        }
        manageGrowAnim = null;
        managedRow = null;
        managedOriginParent = null;
        managedOriginLp = null;
        managedOriginTouch = null;
        managedOriginIndex = -1;
        managedItem = null;
        managedPills = null;
        managedIsGroup = false;
        if (miniWindowDrag != null) {
            miniWindowDrag.destroy();
            miniWindowDrag = null;
        }
        managedMiniBar = null;
        resetManagedGeometry();
        if (rootFadeAnim != null) {
            rootFadeAnim.cancel();
            rootFadeAnim = null;
        }
        root.setAlpha(1f);
        root.setVisibility(View.VISIBLE);
        if (requestRefresh) listener.onRefreshRequested();
        Runnable afterExit = afterModalExitAction;
        afterModalExitAction = null;
        if (afterExit != null) afterExit.run();
    }

    /** 把管理态前记录的触摸监听与可点状态还给卡片。 */
    private void restoreRowInteraction(View row) {
        if (row == null) return;
        row.setOnTouchListener(managedOriginTouch);
        row.setClickable(managedOriginClickable);
        row.setFocusable(managedOriginFocusable);
        managedOriginTouch = null;
    }

    private void removePlaceholder() {
        View ph = managedPlaceholder;
        managedPlaceholder = null;
        if (ph != null && ph.getParent() instanceof ViewGroup) {
            try {
                ((ViewGroup) ph.getParent()).removeView(ph);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 管理退出时把可交互卡片恢复成折叠态（同时收起输入法并恢复宿主窗口的 IME 限制）。 */
    private void setRowClipping(final View row, boolean clip) {
        if (row instanceof ViewGroup) {
            ((ViewGroup) row).setClipChildren(clip);
            ((ViewGroup) row).setClipToPadding(clip);
        }
    }

    private void collapseManagedAction(final View row) {
        if (row == null) return;
        RowAction action = rowActions.get(row);
        if (action == null) return;
        if ("r".equals(action.tag)) hideReplyKeyboard(action.wrap);
        if (action.expanded) action.apply(false);
    }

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
        if (modalHost == null) setHostImeAllowed(false);
    }

    /** 新模态回复态退出时先清输入焦点/软键盘，再走模态动画。 */
    private void hideModalReplyKeyboardIfAny() {
        ModalWindowViewPort port = managedModalPort;
        ModalNotificationRow modalRow = port == null ? null : port.getModalRow();
        RowAction action = modalRow == null ? null : rowActions.get(modalRow);
        if (action != null && "r".equals(action.tag)) hideReplyKeyboard(action.wrap);
    }

    /** 立即退出管理（圆片操作 / 控制中心收起 / 列表重建时使用）。 */
    private void exitManageMode(boolean requestRefresh) {
        if (miniWindowMorphActive) return;
        if (modalHost != null) {
            // 已经进入退出动画（例如 miniBar 启动小窗后的 DOWNPULL）：控制中心收起触发的
            // cancelManageMode 不能再用 immediate 路径把正在跑的动画和独立窗口一起清掉。
            if (modalHostExiting) return;
            exitModalHostModeImmediate(requestRefresh);
            return;
        }
        boolean had = manageLayer != null || managedRow != null;
        stopManagedImeTracking();
        cancelMiniWindowDrag();
        if (managedModalPort != null) {
            managedModalPort.destroy();
            managedModalPort = null;
        }
        if (manageGrowAnim != null) {
            manageGrowAnim.cancel();
            manageGrowAnim = null;
        }
        if (managedBodyExpandedView != null) {
            managedBodyExpandedView.setVisibility(View.GONE);
            managedBodyExpandedView.setAlpha(0f);
            managedBodyExpandedView = null;
        }
        managedBodyCollapsedView = null;
        if (managedBodyContentView != null) {
            managedBodyContentView.finishTransition();
            managedBodyContentView = null;
        }
        if (managedSourceRow != null) {
            managedSourceRow.setVisibility(View.VISIBLE);
            managedSourceRow = null;
        }
        if (manageExitAnim != null) {
            ValueAnimator a = manageExitAnim;
            manageExitAnim = null;
            a.cancel();
        }
        if (managedRow != null) collapseManagedAction(managedRow);
        if (rootFadeAnim != null) {
            rootFadeAnim.cancel();
            rootFadeAnim = null;
        }
        if (manageLayer != null) {
            FrameLayout layer = manageLayer;
            manageLayer = null;
            if (managedRow != null) {
                managedRow.animate().cancel();
            }
            removeView(layer);
        }
        if (managedRow != null && managedOriginParent != null && managedOriginIndex >= 0
                && !managedDiscardRow) {
            View row = managedRow;
            // 立即退出（圆片操作/面板收起）时卡片可能还停留在管理态的缩放/上浮/透明状态，
            // 插回原位前必须还原，否则列表里会留下偏移或半透明（同一数据不重建时会一直保留）
            row.animate().cancel();
            setRowClipping(row, false);
            row.setScaleX(1f);
            row.setScaleY(1f);
            row.setTranslationX(0f);
            row.setTranslationY(0f);
            row.setAlpha(1f);
            restoreRowInteraction(row);
            if (row.getParent() instanceof ViewGroup) {
                ((ViewGroup) row.getParent()).removeView(row);
            }
            removePlaceholder();
            try {
                int idx = Math.min(managedOriginIndex, managedOriginParent.getChildCount());
                managedOriginParent.addView(row, idx, managedOriginLp);
            } catch (Throwable ignored) {
            }
        }
        if (managedDiscardRow && managedRow != null) {
            View row = managedRow;
            if (row.getParent() instanceof ViewGroup) {
                ((ViewGroup) row.getParent()).removeView(row);
            }
        }
        managedDiscardRow = false;
        if (managedRow != null) restoreManageAppSuffix(managedRow);
        removePlaceholder();
        managedRow = null;
        managedOriginParent = null;
        managedOriginLp = null;
        managedOriginTouch = null;
        managedOriginIndex = -1;
        managedItem = null;
        managedPills = null;
        managedIsGroup = false;
        if (miniWindowDrag != null) {
            miniWindowDrag.destroy();
            miniWindowDrag = null;
        }
        managedMiniBar = null;
        resetManagedGeometry();
        managingPending = false;
        manageExiting = false;
        if (root != null) {
            root.animate().cancel();
            root.setAlpha(1f);
            root.setVisibility(View.VISIBLE);
        }
        if (had && requestRefresh) {
            listener.onRefreshRequested();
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

    private int dp(float v) {
        return Math.round(v * density);
    }

    private float dpF(float v) {
        return v * density;
    }
}

package com.yxtomasz.mergeshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;

/**
 * 原生 com.android.systemui.statusbar.notification.modal.ModalWindowView 的模态壳层移植（第1-2步）。
 *
 * 原生结构（已对照 work/decompiled_miniwindow/sources/.../modal/ModalWindowView.java）：
 *   ModalWindowView extends FrameLayout
 *     ├─ mModalRow            ExpandableNotificationRow（模态副本；本工程 ModalNotificationRow）
 *     ├─ mMenuView            notificationEntry.row.getProvider().getMenuView()，居中 gravity 的菜单视图
 *     ├─ mMiniWindowBar       mModalRow.findViewById(R.id.mini_window_bar)
 *     └─ mContentView         ModalQSControlDetail（快速设置详情，当前未搬；本工程留空槽位）
 *   关键值属性：
 *     EXIT_MODAL_ANIM          ValueProperty("exit_modal_anim", 0.002f)
 *     MODAL_ROW_ACTUAL_HEIGHT  ValueProperty("modal_row_actual_height", 0.002f) -> row.setActualHeight(...)
 *   本工程没有 Folme 框架，所以以 ValueAnimator + MiuixSpringEase（真实 Folme -2 步进数学）等价驱动；
 *   高度属性用 ModalNotificationRow 的 FrameLayout.LayoutParams.height 实现（对应 actualHeight）。
 *
 * 已搬状态机：
 *  - startEnterModalAnimation：若 row 未 expanded → setUserExpanded(true) + privateLayout.selectLayout(true,false)；
 *    setTransitionAlpha(1)；row 目标 = mEnterState(SCALE_X/Y=1) + TRANSLATION_Y(target) +
 *    MODAL_ROW_ACTUAL_HEIGHT(intrinsicHeight)，ease = enter(-2,0.75,0.3)；miniBar alpha 0→1 同 ease；
 *    menu 槽位 translationY/scale(mEnterModalTranslationEase)+alpha(modalAlpha -2,0.95,0.15)。
 *  - exitModal(mode)：mode=="MORE" 用 quickExit(-2,0.95,0.05)，否则 exit(-2,0.9,0.3)；
 *    目标 EXIT_MODAL_ANIM=1、height=intrinsicHeight、scale=1、translationY=目标行 translationY；
 *    onUpdate 中非 FOLD/FOCUS/DISABLE/MORE 时 translationY = start + f*(target-start)；
 *    onComplete：removeRow → removeMenu → removeContentView → 源行 isRowInModalState=false +
 *    setVisibility(VISIBLE) → 宿主 finishManageExit。
 *    miniBar alpha→0 用 exitMiniBar(-2,0.9,0.2)（quick 时 quickExit）；menu alpha→0 用 modalAlpha/quickExit。
 *
 * 第3-5步暂未搬（预留接口）：
 *  - 真正的 modal menu provider/getMenuView 及菜单展开、点击、焦点切换(this.mMenuViewState)；
 *  - AppMiniWindowRowTouchHelper（下拉小窗/拖拽/关闭手势）；当前仍由 NotificationOverlayView 的
 *    ModalWindowHostView + MiniWindowDragController + pills 负责；
 *  - ModalQSControlDetail（mContentView）与 SurfaceSyncGroup、窗口 blur。
 * 因此本类目前作为「模态壳层动画/收尾控制器」嵌在旧 ModalWindowHostView 里：ModalWindowHostView 仍是全屏宿主/
 * 点击空白退出/pills 容器，但 native 模板行（ModalNotificationRow）的 row 进入/退出动画与收尾由本类接管。
 * TODO(step3-5): 将 ModalWindowHostView 整体替换为本类所对应的原生 ModalWindowView 根布局，把 menu/touch helper 搬入。
 */
final class ModalWindowViewPort {

    /** 原生 MiuiNotificationMenuRow.createMenuViews 的菜单项类型（顺序/条件按其反编译代码）。 */
    interface MenuActionHandler {
        void onMenuDisableNotifications();
        void onMenuMoreSettings();
        default void onMenuDisableChannel() {}
        default void onMenuCustomFold(boolean unfold) {}
        default void onMenuSnooze() {}
        default void onMenuFocus(boolean unfocus) {}
        default void onMenuStopLiveUpdates() {}
    }

    /** 阶段 3：helper 判定达到 DISTANCE/SPEED 后交给宿主启动小窗；返回 true 表示已接管。 */
    interface MiniWindowLaunchHandler {
        boolean onMiniWindowLaunchRequested(DataStore.Item item, int reason, float velocity);
    }

    private static final int ITEM_CLOSE = 1;
    private static final int ITEM_FOLD = 2;
    private static final int ITEM_UNFOLD = 3;
    private static final int ITEM_SNOOZE = 4;
    private static final int ITEM_MORE = 5;
    private static final int ITEM_FOCUS = 6;
    private static final int ITEM_UNFOCUS = 7;
    private static final int ITEM_LIVE = 8;
    private static final int ITEM_DISABLE_CHANNEL = 9;

    /** 原生 EXIT_MODAL_ANIM（ValueProperty 名 "exit_modal_anim"，minVisibleChange 0.002f）。 */
    private static final String EXIT_MODAL_ANIM = "exit_modal_anim";

    private final FrameLayout mLayer;
    private final ModalNotificationRow mFixedRowRef; // attach 时的 row；removeRow 后置 null 前保留用于状态回调
    private ModalNotificationRow mModalRow;
    private ModalNotificationRow mSourceRow;
    private final ModalContentView mModalContentView; // row.getPrivateLayout() 引用（row 被移除后仍可 finishTransition）
    /** 原生 mContentView（ModalQSControlDetail）槽位；当前未搬，恒 null。 */
    private View mContentView;
    /** 原生 mMiniWindowBar；本工程是 ModalWindowHostView 里的自绘短横线 View（不是 row 子 view）。 */
    private View mMiniWindowBar;
    /** true：miniBar 已像原生一样作为 ModalNotificationRow 的子 view（随 row 的 translation/scale/height 自动动），
     *  port 只驱动 alpha，绝不再额外驱动 translationY（否则会与 row 的 lift 重复）。 */
    private boolean mMiniBarInRow;
    /** 原生 mMenuView 槽位：保留 FrameLayout 容器，第3步接真实 menu provider。 */
    private FrameLayout mMenuSlot;
    /** 阶段 2：AppMiniWindowRowTouchHelper 的拉伸/回弹移植。 */
    private MiniWindowRowTouchHelperPort mMiniWindowTouch;
    private MiniWindowLaunchHandler mMiniWindowLaunchHandler;

    private boolean mIsExitAnimating;
    private boolean mIsEnterAnimating;
    private boolean mIsRowInModalState;
    private boolean mDestroyed;

    private ValueAnimator mRowAnimator;
    private ValueAnimator mBlurRatioAnimator;
    private boolean mEnterBlurRatioStarted;
    private ValueAnimator mMiniBarAnimator;
    private ValueAnimator mMenuAnimator;
    private ValueAnimator mMenuAlphaAnimator;
    private LinearLayout mMenuContainer;
    private DataStore.Item mMenuItem;
    private MenuActionHandler mMenuHandler;
    private Context mSysuiCtx;
    private int mMenuMargin;
    private int mMenuMarginTop;
    /** 原生 ModalWindowView.mDialogContainer / mModalDialog（确认弹窗）。 */
    private FrameLayout mDialogContainer;
    private View mDialogView;
    private boolean mDialogClosing;

    private ModalWindowViewPort(FrameLayout layer, FrameLayout menuSlot, ModalNotificationRow row,
            View miniBar, ModalNotificationRow sourceRow) {
        this.mLayer = layer;
        this.mModalRow = row;
        this.mFixedRowRef = row;
        this.mModalContentView = row != null ? row.getPrivateLayout() : null;
        this.mMiniWindowBar = miniBar;
        this.mMiniBarInRow = miniBar != null && row != null && miniBar.getParent() == row;
        this.mSourceRow = sourceRow;
        // The modal window host owns the menu slot view; this port binds the
        // native menu into that existing slot instead of creating a sibling.
        this.mMenuSlot = menuSlot;
    }

    /** 对一个原生模板模态副本（ModalNotificationRow）建立壳层控制器。 */
    static ModalWindowViewPort attach(FrameLayout layer, FrameLayout menuSlot,
            ModalNotificationRow row, View miniBar, View sourceRow) {
        ModalNotificationRow source = sourceRow instanceof ModalNotificationRow
                ? (ModalNotificationRow) sourceRow : null;
        return new ModalWindowViewPort(layer, menuSlot, row, miniBar, source);
    }

    boolean isExitAnimating() { return mIsExitAnimating; }
    boolean isEnterAnimating() { return mIsEnterAnimating; }

    boolean isRowInModalState() { return mIsRowInModalState; }

    /** 第3步接菜单用：返回 menu 槽位容器。 */
    FrameLayout getMenuSlot() { return mMenuSlot; }
    ModalNotificationRow getModalRow() { return mModalRow; }

    /** 第3步接菜单用：设置菜单视图并按原生 addMenu 初始化（alpha0、scale0.8、visibility VISIBLE）。 */
    void setMenuView(View menuView) {
        if (mMenuSlot == null || menuView == null) return;
        if (menuView.getParent() instanceof ViewGroup) {
            ((ViewGroup) menuView.getParent()).removeView(menuView);
        }
        mMenuSlot.removeAllViews();
        mMenuSlot.addView(menuView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        menuView.setAlpha(0f);
        menuView.setScaleX(0.8f);
        menuView.setScaleY(0.8f);
        menuView.setVisibility(View.VISIBLE);
        mMenuSlot.setVisibility(View.VISIBLE);
    }

    // =====================================================================
    // 第3步：原生模态菜单 MiuiNotificationMenuRow.createMenuViews 的移植
    // =====================================================================

    /**
     * 按 MiuiNotificationMenuRow.createMenuViews(boolean) 的真实条件/顺序建立菜单。
     *
     * 反编译事实（classes2.jar MiuiNotificationMenuRow + MiuiNotificationMenuItem）：
     *  - 菜单项视图 = inflate(R.layout.miui_notification_modal_menu)：纵向 LinearLayout，内含
     *    ImageView R.id.modal_menu_icon + TextView R.id.modal_menu_title；图标背景统一
     *    R.drawable.miui_notification_menu_ic_bg_inactive；标题/图标内容取对应 string/drawable。
     *  - 容器 mMenuContainer = 普通横向 LinearLayout；每项 LayoutParams(WRAP,WRAP)，
     *    left/rightMargin = R.dimen.miui_notification_modal_menu_margin_left_right：
     *    Title.maxWidth = (notification_panel_width - notification_side_paddings*2)/items
     *                    - menuMargin*2（flip/tiny 单按钮则用 modal_menu_flip_text_width）。
     *  - 普通通知（非 promoted ongoing、非 focus）：
     *      canClose = !NotificationSettingsHelper.isNonBlockable(pkg) && !MiuiBaseNotifUtil.isUidSystem(uid)
     *        → 1 个按钮：string.miui_notification_menu_title_not_allow + ic_close（"关闭通知/Turn off"）
     *      canCustomFold = !shouldSuppressFold() && NotificationUtil.canCustomFold(entry)
     *        （contentView!=null、非 system/媒体/focus/groupSummary/foldEntrance/高优先级等）
     *        → 追加 string.miui_notification_menu_custom_fold/unfold + ic_fold/ic_un_fold
     *      !FLAG_FOREGROUND_SERVICE && MiuiConfigs.IS_INTERNATIONAL_BUILD → snooze 项
     *      !isCallKit → 始终追加 string.miui_notification_menu_more_setting + ic_more_setting
     *      => 普通第三方应用（contentView 非空，如 MT 自定义通知）= 关闭通知 + 折叠/展开 + 更多 = 3 个；
     *         系统应用（uid system → canClose=false；canCustomFold=false；无 snooze）= 仅 更多 = 1 个。
     *  - promoted ongoing：仅 "停止实时更新"(unliveupdate, ic_focus) + 更多；
     *    focus 通知且允许：仅 "关闭小米妙享/焦点"(unfocus, ic_focus) + 更多。
     *  - tiny screen：清空所有项，只放 1 个无图标纯文字项 miui_notification_menu_title_no_drawable。
     *  - 点击：close → 确认后关闭通知；fold/unfold → 确认后 saveCustomFold(±1) 并 FOLD 退出；
     *    snooze → 稍后提醒对话框；more → 打开通知设置并 MORE 退出(quickExit)；focus/live 同上。
     */
    void setupNativeMenu(DataStore.Item item, MenuActionHandler handler) {
        if (mDestroyed || mModalRow == null || item == null || item.sbn == null) return;
        mMenuItem = item;
        mMenuHandler = handler;
        try {
            Context base = mMenuSlot != null ? mMenuSlot.getContext() : mModalRow.getContext();
            Context sysui = null;
            try {
                sysui = base.createPackageContext("com.android.systemui",
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            } catch (Throwable ignored) {
            }
            if (sysui == null) sysui = base;
            mSysuiCtx = sysui;
            if (mMiniWindowTouch == null) {
                mMiniWindowTouch = new MiniWindowRowTouchHelperPort(this, sysui);
            }
            Resources res = sysui.getResources();
            mMenuMargin = res.getDimensionPixelOffset(res.getIdentifier(
                    "miui_notification_modal_menu_margin_left_right", "dimen", "com.android.systemui"));
            mMenuMarginTop = res.getDimensionPixelOffset(res.getIdentifier(
                    "notification_modal_menu_margin_top", "dimen", "com.android.systemui"));

            Notification n = item.sbn.getNotification();
            if (n == null) return;
            int uid = item.sbn.getUid();
            boolean isUidSystem = uid < 10000; // MiuiBaseNotifUtil.isUidSystem(uid) 的公开等价判断
            boolean isNonBlockable = false;     // TODO: NotificationSettingsHelper.isNonBlockable(pkg) 列表未移植
            // TODO: MiuiBaseNotifUtil.isCallKit / MiuiConfigs.IS_INTERNATIONAL_BUILD 未移植。
            boolean isCallKit = false;
            boolean isInternational = false;
            boolean promotedOngoing = false;
            try {
                Object r = n.getClass().getMethod("isPromotedOngoing").invoke(n);
                promotedOngoing = r instanceof Boolean && (Boolean) r;
            } catch (Throwable ignored) {
            }
            // TODO: mIsFocusNotification / focus 权限判断未移植（Item 当前无此状态），按 false 处理。
            boolean isFocusNotification = false;
            boolean canShowFocus = false;
            boolean foregroundService = (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0;
            // NotificationUtil.canCustomFold 的公开等价近似（完整条件见上方注释）：
            // 必须有 contentView；排除系统应用/promoted/focus/groupSummary。（fold 白名单/媒体/高优先级未移植）
            boolean canCustomFold = n.contentView != null && !isUidSystem && !promotedOngoing
                    && !isFocusNotification && (n.flags & Notification.FLAG_GROUP_SUMMARY) == 0;

            ArrayList<View> itemViews = new ArrayList<>();
            if (promotedOngoing && !isUidSystem) {
                itemViews.add(createNativeMenuItem("miui_notification_menu_unliveupdate",
                        "miui_notification_menu_ic_focus", ITEM_LIVE));
            } else if (isFocusNotification && canShowFocus) {
                itemViews.add(createNativeMenuItem("miui_notification_menu_unfocus",
                        "miui_notification_menu_ic_focus", ITEM_UNFOCUS));
            } else {
                boolean canClose = !isNonBlockable && !isUidSystem;
                if (canClose) {
                    itemViews.add(createNativeMenuItemWithText("禁用应用通知",
                            "miui_notification_menu_ic_close", ITEM_CLOSE));
                }
                if (DataStore.canDisableChannel(item)) {
                    itemViews.add(createNativeMenuItemWithText("禁用频道通知",
                            "miui_notification_menu_ic_close", ITEM_DISABLE_CHANNEL));
                }
                if (canCustomFold) {
                    boolean folded = n.extras != null && n.extras.getBoolean("miui.fold", false);
                    if (folded) {
                        itemViews.add(createNativeMenuItem("miui_notification_menu_custom_unfold",
                                "miui_notification_menu_ic_un_fold", ITEM_UNFOLD));
                    } else {
                        itemViews.add(createNativeMenuItem("miui_notification_menu_custom_fold",
                                "miui_notification_menu_ic_fold", ITEM_FOLD));
                    }
                }
                if (!foregroundService && isInternational) {
                    itemViews.add(createNativeMenuItem("miui_notification_menu_snooze",
                            "miui_notification_menu_ic_snooze", ITEM_SNOOZE));
                }
                if (!isCallKit) {
                    itemViews.add(createNativeMenuItem("miui_notification_menu_more_setting",
                            "miui_notification_menu_ic_more_setting", ITEM_MORE));
                }
            }
            // TODO: tiny screen（MiuiConfigs.isTinyScreen）单按钮纯文字 miui_notification_menu_title_no_drawable 分支未移植。
            if (itemViews.isEmpty()) return;

            if (mMenuContainer == null) {
                mMenuContainer = new LinearLayout(sysui); // 原生 new LinearLayout(context)，默认 HORIZONTAL
                mMenuContainer.setOrientation(LinearLayout.HORIZONTAL);
            } else {
                mMenuContainer.removeAllViews();
            }
            int panelWidth = res.getDimensionPixelOffset(res.getIdentifier(
                    "notification_panel_width", "dimen", "com.android.systemui"));
            int sidePaddings = res.getDimensionPixelSize(res.getIdentifier(
                    "notification_side_paddings", "dimen", "com.android.systemui"));
            if (panelWidth <= 0) panelWidth = res.getDisplayMetrics().widthPixels;
            int maxWidth = (panelWidth - sidePaddings * 2) / itemViews.size() - mMenuMargin * 2;
            int titleId = res.getIdentifier("modal_menu_title", "id", "com.android.systemui");
            for (int i = 0; i < itemViews.size(); i++) {
                View itemView = itemViews.get(i);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.leftMargin = mMenuMargin;
                lp.rightMargin = mMenuMargin;
                TextView title = titleId != 0 ? itemView.findViewById(titleId) : null;
                if (title != null && maxWidth > 0) title.setMaxWidth(maxWidth);
                mMenuContainer.addView(itemView, lp);
            }
            if (mMenuSlot != null) {
                mMenuSlot.removeAllViews();
                // 原生菜单是加在靠左的 ModalWindowView 里并 gravity=CENTER_HORIZONTAL；
                // 我们挂在全屏 ModalWindowHostView 上，必须让菜单槽位与 modalRow 同宽、同 leftMargin，
                // 否则居中会相对全屏 → 跑到屏幕正中。槽位内再按 card 宽度居中。
                ViewGroup.LayoutParams rowRaw = mModalRow.getLayoutParams();
                if (rowRaw instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams rowLp = (FrameLayout.LayoutParams) rowRaw;
                    ViewGroup.LayoutParams slotRaw = mMenuSlot.getLayoutParams();
                    if (slotRaw instanceof FrameLayout.LayoutParams) {
                        FrameLayout.LayoutParams slotLp = (FrameLayout.LayoutParams) slotRaw;
                        slotLp.width = rowLp.width;
                        // 菜单的 translationY 由 mMenuContainer 承载并被动画到 row 下方。
                        // 槽位自身必须覆盖整个外框高度，否则父 FrameLayout 的命中测试只看
                        // 槽位未平移时的小 bounds，菜单虽然画得出来但所有点击都会落到 host。
                        slotLp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                        slotLp.leftMargin = rowLp.leftMargin;
                        slotLp.gravity = Gravity.TOP | Gravity.START;
                        mMenuSlot.setLayoutParams(slotLp);
                    }
                }
                FrameLayout.LayoutParams slotLp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slotLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                mMenuSlot.addView(mMenuContainer, slotLp);
                mMenuSlot.setVisibility(View.VISIBLE);
            }
            // 原生 addMenu 初始化：alpha0、scale0.8、VISIBLE；translationY 在 startEnter 里按 anchor 设。
            mMenuContainer.setAlpha(0f);
            mMenuContainer.setScaleX(0.8f);
            mMenuContainer.setScaleY(0.8f);
        } catch (Throwable t) {
            android.util.Log.w(MergeShadeModule.TAG, "native modal menu build failed", t);
        }
    }

    private View createNativeMenuItem(String titleResName, String iconResName, final int kind) {
        Resources res = mSysuiCtx.getResources();
        int titleRes = res.getIdentifier(titleResName, "string", "com.android.systemui");
        String titleText = titleRes != 0 ? res.getString(titleRes) : titleResName;
        return createNativeMenuItemWithText(titleText, iconResName, kind);
    }

    private View createNativeMenuItemWithText(String titleText, String iconResName, final int kind) {
        Resources res = mSysuiCtx.getResources();
        int layoutId = res.getIdentifier("miui_notification_modal_menu", "layout", "com.android.systemui");
        View item = LayoutInflater.from(mSysuiCtx).inflate(layoutId, null, false);
        int titleId = res.getIdentifier("modal_menu_title", "id", "com.android.systemui");
        int iconId = res.getIdentifier("modal_menu_icon", "id", "com.android.systemui");
        TextView title = item.findViewById(titleId);
        if (title != null) {
            title.setText(titleText);
            title.setOnClickListener(v -> dispatchNativeMenuClick(kind));
        }
        item.setOnClickListener(v -> dispatchNativeMenuClick(kind));
        ImageView icon = item.findViewById(iconId);
        if (icon != null && iconResName != null) {
            int bgId = res.getIdentifier("miui_notification_menu_ic_bg_inactive", "drawable", "com.android.systemui");
            int iconRes = res.getIdentifier(iconResName, "drawable", "com.android.systemui");
            if (bgId != 0) icon.setBackgroundResource(bgId);
            if (iconRes != 0) icon.setImageResource(iconRes);
            if (title != null) icon.setContentDescription(title.getText());
            MiGlassCardPort.applyToModalMenuItem(icon);
            icon.setOnClickListener(v -> dispatchNativeMenuClick(kind));
        }
        return item;
    }

    // ---------------------------------------------------------------- 阶段 2：miniBar 拉伸/回弹

    Context getMiniWindowContext() {
        return mSysuiCtx;
    }

    ModalNotificationRow getModalRowForMiniWindow() {
        return mModalRow;
    }

    void setMiniWindowLaunchHandler(MiniWindowLaunchHandler handler) {
        mMiniWindowLaunchHandler = handler;
    }

    boolean canStartMiniWindowDrag() {
        return !mDestroyed && !mIsExitAnimating && mDialogContainer == null
                && !mDialogClosing && mModalRow != null && mMenuItem != null
                && DataStore.canOpenInSmallWindow(mMenuItem);
    }

    /** 由宿主 dispatchTouchEvent 在 super 之前调用；开始进入原生 tracking 时返回 true。 */
    boolean onMiniWindowInterceptTouch(MotionEvent ev) {
        if (mMiniWindowTouch == null) return false;
        if (mDestroyed || mIsExitAnimating || mDialogContainer != null || mDialogClosing) {
            return false;
        }
        return mMiniWindowTouch.onInterceptTouchEvent(ev);
    }

    boolean isMiniWindowTracking() {
        return mMiniWindowTouch != null && mMiniWindowTouch.isTracking();
    }

    boolean hasMiniWindowTouchCandidate() {
        return mMiniWindowTouch != null && mMiniWindowTouch.isTouchingMiniWindowRow();
    }

    void onMiniWindowTouchEvent(MotionEvent ev) {
        if (mMiniWindowTouch != null) mMiniWindowTouch.onTouchEvent(ev);
    }

    /** 原生 ModalWindowView.updateMenuAlpha(alpha, false)：拖动中直接设置菜单 alpha。 */
    void onMiniWindowTrackingUpdate(float alpha) {
        if (mMenuContainer == null) return;
        cancelAnimator(mMenuAlphaAnimator);
        mMenuAlphaAnimator = null;
        mMenuContainer.setAlpha(Math.max(0f, Math.min(1f, alpha)));
    }

    /** 原生 onMiniWindowReset：从拖动回弹结束后恢复菜单 alpha 和 row scale。 */
    void onMiniWindowResetFromTouch() {
        if (mMenuContainer != null) {
            cancelAnimator(mMenuAlphaAnimator);
            mMenuAlphaAnimator = null;
            mMenuContainer.setAlpha(1f);
        }
        if (mModalRow != null) {
            mModalRow.setScaleX(1f);
            mModalRow.setScaleY(1f);
        }
    }

    /**
     * 阶段 3：helper 判定达到阈值后的回调。宿主负责真实启动以及失败时恢复菜单；
     * 返回 true 时 helper 已交还 row 状态（detachForLaunch 不恢复视觉，交给 DOWNPULL 退出动画）。
     */
    boolean onMiniWindowLaunchRequested(int reason, float velocity) {
        if (mDestroyed || mMenuItem == null || mMiniWindowLaunchHandler == null) return false;
        boolean accepted = mMiniWindowLaunchHandler.onMiniWindowLaunchRequested(
                mMenuItem, reason, velocity);
        android.util.Log.i(MergeShadeModule.TAG, "miniWindow gesture launch requested reason="
                + (reason == MiniWindowRowTouchHelperPort.REASON_SPEED ? "SPEED" : "DISTANCE")
                + " velocity=" + velocity + " accepted=" + accepted);
        return accepted;
    }

    /**
     * 原生 onStartMiniWindowExpandAnimation 的 mMenuView.setVisibility(INVISIBLE)。
     * 菜单槽位也要停掉正在进行的菜单动画，否则 alpha 动画仍会在不可见层继续跑。
     */
    void hideMenuForMiniWindowLaunch() {
        cancelAnimator(mMenuAnimator);
        cancelAnimator(mMenuAlphaAnimator);
        if (mMenuSlot != null) mMenuSlot.setVisibility(View.INVISIBLE);
    }

    /** 启动失败：恢复菜单可见性；之后的 spring 回弹由 helper 的 onMiniWindowResetFromTouch 把 alpha 恢复成 1。 */
    void restoreMenuAfterMiniWindowLaunchFailure() {
        if (mMenuSlot != null) mMenuSlot.setVisibility(View.VISIBLE);
    }

    /**
     * 接管已触发的拉伸手势：helper 清掉 pickedRow 和 tracking，但保留 row 当前高度/位移/alpha，
     * 使随后 exitModal(DOWNPULL) 从当前拉伸状态继续，而不是先被 cancel() snap 回原状。
     */
    void detachMiniWindowTouchForLaunch() {
        if (mMiniWindowTouch != null) mMiniWindowTouch.detachForLaunch();
    }

    /** 阶段 4：取冻结的拉伸矩形/alpha（调用方随后 detachMiniWindowTouchForLaunch）。 */
    MiniWindowRowTouchHelperPort.LaunchSnapshot snapshotMiniWindowLaunch() {
        return mMiniWindowTouch == null ? null : mMiniWindowTouch.snapshotForLaunch();
    }

    private void dispatchNativeMenuClick(int kind) {
        android.util.Log.i(MergeShadeModule.TAG, "modal menu click kind=" + kind);
        MenuActionHandler h = mMenuHandler;
        if (h == null) return;
        switch (kind) {
            case ITEM_CLOSE:
                showDisableAppConfirm();
                break;
            case ITEM_DISABLE_CHANNEL:
                showDisableChannelConfirm();
                break;
            case ITEM_FOLD:
                h.onMenuCustomFold(false);
                break;
            case ITEM_UNFOLD:
                h.onMenuCustomFold(true);
                break;
            case ITEM_SNOOZE:
                h.onMenuSnooze();
                break;
            case ITEM_MORE:
                h.onMenuMoreSettings();
                break;
            case ITEM_FOCUS:
                h.onMenuFocus(false);
                break;
            case ITEM_UNFOCUS:
                h.onMenuFocus(true);
                break;
            case ITEM_LIVE:
                h.onMenuStopLiveUpdates();
                break;
            default:
                break;
        }
    }

    /**
     * 原生 MiuiNotificationMenuRow 的「关闭通知」确认流程：
     * 点击菜单项先弹 miui_notification_modal_dialog；确认后才执行禁用应用通知并以 DISABLE 模式退场。
     */
    private void showDisableAppConfirm() {
        final MenuActionHandler h = mMenuHandler;
        if (h == null || mDialogContainer != null) return;
        android.util.Log.i(MergeShadeModule.TAG, "modal confirm app disable click pkg="
                + (mMenuItem != null ? mMenuItem.pkg : "null"));
        String appName = appNameForDialog();
        Resources res = mSysuiCtx.getResources();
        String message = null;
        int msgRes = res.getIdentifier("miui_notification_menu_msg_not_allow",
                "string", "com.android.systemui");
        if (msgRes != 0) {
            try {
                message = res.getString(msgRes, appName);
            } catch (Throwable ignored) {
            }
        }
        if (message == null) {
            message = "将关闭来自“" + appName + "”的所有通知提醒，是否继续设置？";
        }
        showConfirmDialog("禁用应用通知", message,
                "miui_notification_menu_ic_close", new Runnable() {
                    @Override
                    public void run() {
                        h.onMenuDisableNotifications();
                    }
                });
    }

    /** 「禁用频道通知」的确认流程；确认后由宿主执行通道级禁用。 */
    private void showDisableChannelConfirm() {
        final MenuActionHandler h = mMenuHandler;
        if (h == null || mDialogContainer != null) return;
        android.util.Log.i(MergeShadeModule.TAG, "modal confirm channel disable click pkg="
                + (mMenuItem != null ? mMenuItem.pkg : "null"));
        String appName = appNameForDialog();
        String channelName = DataStore.channelName(mMenuItem);
        if (channelName == null || channelName.isEmpty()) {
            Notification n = mMenuItem != null && mMenuItem.sbn != null
                    ? mMenuItem.sbn.getNotification() : null;
            channelName = n != null && n.getChannelId() != null ? n.getChannelId() : "";
        }
        String message = "将禁用来自“" + appName + "”的“" + channelName
                + "”频道通知，是否继续设置？";
        showConfirmDialog("禁用频道通知", message,
                "miui_notification_menu_ic_close", new Runnable() {
                    @Override
                    public void run() {
                        h.onMenuDisableChannel();
                    }
                });
    }

    private String appNameForDialog() {
        if (mMenuItem != null) {
            if (mMenuItem.appLabel != null && !mMenuItem.appLabel.isEmpty()
                    && !"null".equals(mMenuItem.appLabel)) {
                return mMenuItem.appLabel;
            }
            if (mMenuItem.pkg != null && !mMenuItem.pkg.isEmpty()) return mMenuItem.pkg;
        }
        return "";
    }

    /**
     * 移植 ModalDialog + ModalWindowView.showModalDialog 的最小确认弹窗：
     * 使用 SystemUI 的 miui_notification_modal_dialog 布局、Theme.Dialog.Alert 主题、
     * modal_dialog_bg 背景和 modal_dialog_button_margin_top_msg；按钮文案和取消/确认回调对应原生。
     * 弹窗容器覆盖整个 ModalHost，消费空白点击（原生容器点击为空操作，不退出模态）。
     */
    private void showConfirmDialog(String titleText, CharSequence message,
            String iconResName, final Runnable onConfirm) {
        if (mDestroyed || mDialogContainer != null || mLayer == null || mSysuiCtx == null) return;
        try {
            Resources res = mSysuiCtx.getResources();
            int layoutId = res.getIdentifier("miui_notification_modal_dialog",
                    "layout", "com.android.systemui");
            if (layoutId == 0) {
                android.util.Log.w(MergeShadeModule.TAG, "modal confirm layout missing");
                return;
            }
            int themeId = res.getIdentifier("Theme.Dialog.Alert",
                    "style", "com.android.systemui");
            Context dialogCtx = themeId != 0
                    ? new ContextThemeWrapper(mSysuiCtx, themeId) : mSysuiCtx;
            View dialog = LayoutInflater.from(dialogCtx).inflate(layoutId, null, false);

            // 用户要求确认弹窗与通知模态卡片外观一致：使用同一套半透明渐变、圆角和描边
            // （NotificationOverlayView.cardBackground 的 TL_BR 0x40FFFFFF→0x1FFFFFFF、
            // 24dp 圆角、1dp 0x4DFFFFFF 描边），不透明度由该渐变色自身携带。
            dialog.setBackground(modalCardDialogBackground(dialogCtx));

            int titleId = res.getIdentifier("modal_dialog_title",
                    "id", "com.android.systemui");
            int messageId = res.getIdentifier("modal_dialog_message",
                    "id", "com.android.systemui");
            int iconId = res.getIdentifier("modal_dialog_icon",
                    "id", "com.android.systemui");
            int listId = res.getIdentifier("modal_dialog_list",
                    "id", "com.android.systemui");
            int positiveId = res.getIdentifier("modal_dialog_positive_button",
                    "id", "com.android.systemui");
            int negativeId = res.getIdentifier("modal_dialog_negative_button",
                    "id", "com.android.systemui");
            int spaceId = res.getIdentifier("modal_dialog_button_space",
                    "id", "com.android.systemui");
            int buttonContainerId = res.getIdentifier("modal_dialog_button_container",
                    "id", "com.android.systemui");

            TextView title = dialog.findViewById(titleId);
            int titleTextColor = 0xFFFFFFFF;
            if (title != null) {
                title.setText(titleText);
                title.setVisibility(View.VISIBLE);
                titleTextColor = title.getCurrentTextColor();
            }
            TextView messageTv = dialog.findViewById(messageId);
            if (messageTv != null) {
                messageTv.setText(message);
                messageTv.setVisibility(View.VISIBLE);
                messageTv.setAlpha(0.6f);
            }
            ImageView icon = dialog.findViewById(iconId);
            if (icon != null) {
                int iconRes = res.getIdentifier(iconResName,
                        "drawable", "com.android.systemui");
                if (iconRes != 0) icon.setImageResource(iconRes);
                icon.setVisibility(View.VISIBLE);
                icon.setImageAlpha(0x99);
            }
            View list = dialog.findViewById(listId);
            if (list != null) list.setVisibility(View.GONE);
            View space = dialog.findViewById(spaceId);
            if (space != null) space.setVisibility(View.VISIBLE);

            int cancelRes = res.getIdentifier("cancel", "string", "com.android.systemui");
            int confirmRes = res.getIdentifier("confirm", "string", "com.android.systemui");
            TextView positive = dialog.findViewById(positiveId);
            if (positive != null) {
                positive.setText(confirmRes != 0 ? res.getString(confirmRes) : "确定");
                positive.setTextColor(titleTextColor);
                positive.setVisibility(View.VISIBLE);
                positive.setOnClickListener(v -> confirmDialog(onConfirm));
            }
            TextView negative = dialog.findViewById(negativeId);
            if (negative != null) {
                negative.setText(cancelRes != 0 ? res.getString(cancelRes) : "取消");
                negative.setTextColor(titleTextColor);
                negative.setVisibility(View.VISIBLE);
                negative.setOnClickListener(v -> cancelConfirmDialog());
            }
            View buttonContainer = dialog.findViewById(buttonContainerId);
            if (buttonContainer != null) {
                ViewGroup.LayoutParams lp = buttonContainer.getLayoutParams();
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    int marginId = res.getIdentifier("modal_dialog_button_margin_top_msg",
                            "dimen", "com.android.systemui");
                    if (marginId != 0) {
                        ((ViewGroup.MarginLayoutParams) lp).topMargin =
                                res.getDimensionPixelOffset(marginId);
                        buttonContainer.setLayoutParams(lp);
                    }
                }
            }

            int deltaId = res.getIdentifier("modal_dialog_d_margin_top",
                    "dimen", "com.android.systemui");
            float menuTy = mMenuContainer != null ? mMenuContainer.getTranslationY() : 0f;
            if (deltaId != 0) dialog.setTranslationY(menuTy - res.getDimensionPixelOffset(deltaId));

            final FrameLayout container = new FrameLayout(dialogCtx);
            container.setClickable(true);
            container.setFocusable(true);
            // 点击弹窗上下方/两侧的空白容器：关闭确认弹窗并恢复模态菜单（不退出模态）。
            container.setOnClickListener(v -> cancelConfirmDialog());
            // 弹窗自身消费点击，避免点标题/正文时冒泡到容器而误关闭。
            dialog.setClickable(true);
            dialog.setOnClickListener(v -> { });
            int sideId = res.getIdentifier("notification_side_paddings",
                    "dimen", "com.android.systemui");
            int side = sideId != 0 ? res.getDimensionPixelSize(sideId) : 0;
            container.setPadding(side, 0, side, 0);
            container.addView(dialog, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            // ModalHost 搬到全屏独立窗口后，mLayer 是整块屏幕。确认弹窗仍须和模态卡片同宽，
            // 并与卡片左缘对齐，不能横向铺满 3200px。
            int dialogWidth = ViewGroup.LayoutParams.MATCH_PARENT;
            int dialogLeft = 0;
            if (mModalRow != null) {
                FrameLayout.LayoutParams rowLp = mModalRow.getLayoutParams()
                        instanceof FrameLayout.LayoutParams
                        ? (FrameLayout.LayoutParams) mModalRow.getLayoutParams() : null;
                if (mModalRow.getWidth() > 0) dialogWidth = mModalRow.getWidth();
                else if (rowLp != null && rowLp.width > 0) dialogWidth = rowLp.width;
                if (rowLp != null) dialogLeft = Math.max(0, rowLp.leftMargin);
            }
            FrameLayout.LayoutParams dialogContainerLp = new FrameLayout.LayoutParams(
                    dialogWidth, ViewGroup.LayoutParams.MATCH_PARENT);
        dialogContainerLp.gravity = Gravity.TOP | Gravity.START;
        dialogContainerLp.leftMargin = dialogLeft;
        mLayer.addView(container, dialogContainerLp);
        if (!MiGlassCardPort.applyToModalDialog(dialog)) {
            dialog.setBackground(modalCardDialogBackground(dialogCtx));
        }
        mDialogContainer = container;
            mDialogView = dialog;
            mDialogClosing = false;
            if (mMenuContainer != null) mMenuContainer.setVisibility(View.INVISIBLE);
            android.util.Log.i(MergeShadeModule.TAG, "modal confirm dialog shown title="
                    + titleText);
            dialog.setAlpha(0f);
            dialog.animate().alpha(1f).setDuration(140).start();
        } catch (Throwable t) {
            android.util.Log.w(MergeShadeModule.TAG, "modal confirm dialog failed", t);
            removeModalDialogImmediately();
            if (mMenuContainer != null) mMenuContainer.setVisibility(View.VISIBLE);
        }
    }

    /**
     * 与 NotificationOverlayView.cardBackground() 相同的模态卡片绘制：
     * TL_BR 半透明白渐变 0x40FFFFFF → 0x1FFFFFFF，圆角 24dp，描边 1dp #4DFFFFFF。
     */
    private GradientDrawable modalCardDialogBackground(Context ctx) {
        float density = ctx.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{0x40FFFFFF, 0x1FFFFFFF});
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(24f * density);
        bg.setStroke(Math.max(1, Math.round(density)), 0x4DFFFFFF);
        return bg;
    }

    private void confirmDialog(Runnable onConfirm) {
        if (mDestroyed || mDialogContainer == null || mDialogClosing) return;
        mDialogClosing = true;
        fadeOutModalDialog(new Runnable() {
            @Override
            public void run() {
                if (onConfirm != null) onConfirm.run();
            }
        });
    }

    /** 点取消只关闭确认弹窗，恢复原菜单；不退出模态。 */
    private void cancelConfirmDialog() {
        if (mDestroyed || mDialogContainer == null || mDialogClosing) return;
        mDialogClosing = true;
        fadeOutModalDialog(new Runnable() {
            @Override
            public void run() {
                if (mMenuContainer != null && !mDestroyed && !mIsExitAnimating) {
                    mMenuContainer.setVisibility(View.VISIBLE);
                }
            }
        });
    }

    /**
     * 返回键先关确认弹窗；没有弹窗时返回 false 交给宿主退出模态。
     * 确认弹窗在最上层时不能直接退出整个模态。
     */
    boolean handleBackPressed() {
        if (mDialogContainer == null) return false;
        if (!mDialogClosing) cancelConfirmDialog();
        return true;
    }

    /** 与弹窗出现相同 140ms 的淡出；结束后移除容器并执行后续动作。 */
    private void fadeOutModalDialog(final Runnable afterFadeOut) {
        final View dialog = mDialogView;
        final FrameLayout container = mDialogContainer;
        if (dialog == null || container == null) {
            if (afterFadeOut != null) afterFadeOut.run();
            return;
        }
        dialog.animate().cancel();
        dialog.animate().alpha(0f).setDuration(140).withEndAction(new Runnable() {
            @Override
            public void run() {
                if (mDialogContainer != container) return;
                if (container.getParent() instanceof ViewGroup) {
                    ((ViewGroup) container.getParent()).removeView(container);
                }
                mDialogContainer = null;
                mDialogView = null;
                mDialogClosing = false;
                if (afterFadeOut != null) afterFadeOut.run();
            }
        }).start();
    }

    /** 原 ModalWindowView.removeModalDialogImmediately。 */
    private void removeModalDialogImmediately() {
        if (mDialogView != null) mDialogView.animate().cancel();
        if (mDialogContainer != null && mDialogContainer.getParent() instanceof ViewGroup) {
            ((ViewGroup) mDialogContainer.getParent()).removeView(mDialogContainer);
        }
        mDialogContainer = null;
        mDialogView = null;
        mDialogClosing = false;
    }

    private static float lerp(float from, float to, float f) {
        return from + (to - from) * f;
    }

    private void cancelAnimator(ValueAnimator a) {
        if (a != null) {
            a.removeAllUpdateListeners();
            a.removeAllListeners();
            if (a.isStarted() || a.isRunning()) a.cancel();
        }
    }

    /**
     * 原 ModalWindowView.startEnterModalAnimation（smali/recovered L924-966）的移植。
     *
     * @param targetTranslationY 原生公式为 translationY - max(collapsedHeight/2,
     *        (intrinsicHeight + translationY) - mMaxModalBottom)；本工程旧 ModalWindowHostView 的 pills 位置
     *        是按 liftWithExtra 排的，所以由宿主传入同一目标（-managedLiftPx - miniExtraH）保持对齐。
     * @param targetHeight       原生为 mModalRow.getIntrinsicHeight()（展开后完整高度）；本工程由宿主
     *        传入 layerH + miniExtraH（旧 grow animator 的 growTo）；若为 0 则不改高度。
     * @param animateContent     true 时按原生 setUserExpanded(true)+selectLayout(true,false) 展开内容。
     */
    /**
     * Native ModalControllerImpl.tryAnimEnterModal starts a 300ms ValueAnimator
     * (CubicEaseInOutInterpolator) mapping window blur ratio 0 -> 1. Without
     * this per-frame ramp MiViewBlurMode stays disabled while the content is
     * already expanding, which makes the glass card disappear.
     */
    boolean hasEnterBlurRatioStarted() {
        return mEnterBlurRatioStarted;
    }

    void startEnterBlurRatioAnimation() {
        if (mEnterBlurRatioStarted) return;
        mEnterBlurRatioStarted = true;
        cancelAnimator(mBlurRatioAnimator);
        mBlurRatioAnimator = null;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(300L);
        anim.setInterpolator(t -> {
            float x = t * 2f;
            if (x < 1f) return 0.5f * x * x * x;
            float y = x - 2f;
            return 0.5f * (y * y * y + 2f);
        });
        anim.addUpdateListener(a -> {
            if (mDestroyed) return;
            MiGlassCardPort.setModalWindowBlurRatio(mLayer,
                    (Float) a.getAnimatedValue(), true);
        });
        mBlurRatioAnimator = anim;
        anim.start();
    }

    void startEnterModalAnimation(int targetHeight, float targetTranslationY, boolean animateContent) {
        if (mDestroyed || mModalRow == null) return;
        mIsExitAnimating = false;
        mIsEnterAnimating = true;
        mIsRowInModalState = true;
        ModalNotificationRow row = mModalRow;
        // 原生：if (!row.isExpanded) { row.setUserExpanded(true); row.getShowingLayout().selectLayout(true,false); }
        row.setUserExpanded(true);
        if (animateContent && mModalContentView != null) {
            mModalContentView.setIsContentExpandable(true);
            mModalContentView.setExpandedSelected(true);
            mModalContentView.selectLayout(true, false);
        }
        row.setAlpha(1f);
        row.setGlassOutlineAnimating(true);

        ViewGroup.LayoutParams rawLp = row.getLayoutParams();
        // 第1项：MODAL_ROW_ACTUAL_HEIGHT 语义。高度走 row.setActualHeight()，不再写 LayoutParams.height。
        int startHeight = row.getActualHeight();
        if (startHeight <= 0) startHeight = rawLp != null && rawLp.height > 0 ? rawLp.height : row.getHeight();
        float startTy = row.getTranslationY();
        float startSx = row.getScaleX();
        float startSy = row.getScaleY();
        int intrinsicHeight = row.getIntrinsicHeight();
        int endHeight = intrinsicHeight > 0 ? intrinsicHeight : (targetHeight > 0 ? targetHeight : startHeight);
        // 进场动画里每次 setActualHeight 都改 SDF 最大尺寸会在高度变化那一帧掉玻璃；
        // 先把 SDF 锁到最终高度（View 本身仍按动画逐帧变高、由 View 边界裁剪），结束再恢复。
        android.util.Log.i(MergeShadeModule.TAG, "modalPort.enter targetTy=" + targetTranslationY
                + " startTy=" + startTy + " startH=" + startHeight + " endH=" + endHeight
                + " intrinsic=" + intrinsicHeight + " animateContent=" + animateContent);

        // 原生 AnimState("enter_modal") has SCALE_X=1, SCALE_Y=1；to(translationY, max, height, intrinsic)
        // 共用一个 AnimConfig.setEase(mEnterModalTranslationEase=enter(-2,0.75,0.3))。
        MiuixSpringEase.Spring ease = MiuixSpringEase.enter(
                Math.abs(1f - startSx), MiuixSpringEase.MIN_VISIBLE_SCALE,
                Math.abs(1f - startSy), MiuixSpringEase.MIN_VISIBLE_SCALE,
                Math.abs(targetTranslationY - startTy), MiuixSpringEase.MIN_VISIBLE_PIXELS,
                Math.abs(endHeight - startHeight), MiuixSpringEase.MIN_VISIBLE_PIXELS);
        cancelAnimator(mRowAnimator);
        final ValueAnimator rowAnim = ValueAnimator.ofFloat(0f, 1f);
        rowAnim.setDuration(ease.durationMs());
        rowAnim.setInterpolator(ease);
        final int fStartHeight = startHeight;
        final int fEndHeight = endHeight;
        final float fStartTy = startTy;
        final float fTargetTy = targetTranslationY;
        final float fStartSx = startSx;
        final float fStartSy = startSy;
        rowAnim.addUpdateListener(a -> {
            if (mDestroyed || mModalRow == null) return;
            float f = (float) a.getAnimatedValue();
            if (fEndHeight > 0) {
                mModalRow.setActualHeight(Math.round(lerp(fStartHeight, fEndHeight, f)));
            }
            mModalRow.setTranslationY(lerp(fStartTy, fTargetTy, f));
            mModalRow.setScaleX(lerp(fStartSx, 1f, f));
            mModalRow.setScaleY(lerp(fStartSy, 1f, f));
            mModalRow.requestLayout();
        });
        rowAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                mIsEnterAnimating = false;
                android.util.Log.i(MergeShadeModule.TAG, "modalPort.enter.cancel");
            }
            @Override
            public void onAnimationEnd(Animator animation) {
                mIsEnterAnimating = false;
                if (mDestroyed || mModalRow == null || mIsExitAnimating) return;
                android.util.Log.i(MergeShadeModule.TAG, "modalPort.enter.end h="
                        + mModalRow.getActualHeight() + " ty=" + mModalRow.getTranslationY()
                        + " sx=" + mModalRow.getScaleX());
                mModalRow.setTranslationY(fTargetTy);
                mModalRow.setScaleX(1f);
                mModalRow.setScaleY(1f);
                if (fEndHeight > 0) mModalRow.setActualHeight(fEndHeight);
                mModalRow.setGlassOutlineAnimating(false);
                MiGlassCardPort.setModalWindowBlurRatio(mLayer, 1f, true);
                mModalRow.requestLayout();
            }
        });
        mRowAnimator = rowAnim;
        rowAnim.start();

        // miniWindowBar：原生 mMiniWindowBarFolme.to(ALPHA, 1f, AnimConfig().setEase(mEnterModalTranslationEase))。
        // 现在新模态的 bar 是 ModalNotificationRow 子 view（BOTTOM|CENTER_HORIZONTAL），自动跟随 row 的
        // translationY/scale/高度增长；port 只驱动 alpha（真实原生行为）。只有旧式 host 外置 bar 才额外驱动 translationY。
        if (mMiniWindowBar != null) {
            final View bar = mMiniWindowBar;
            float fromAlpha = bar.getAlpha();
            float fromBarTy = bar.getTranslationY();
            final boolean driveTranslation = !mMiniBarInRow;
            MiuixSpringEase.Spring barEase = driveTranslation
                    ? MiuixSpringEase.enter(
                            Math.abs(1f - fromAlpha), MiuixSpringEase.MIN_VISIBLE_ALPHA,
                            Math.abs(targetTranslationY - fromBarTy), MiuixSpringEase.MIN_VISIBLE_PIXELS)
                    : MiuixSpringEase.enter(Math.abs(1f - fromAlpha), MiuixSpringEase.MIN_VISIBLE_ALPHA);
            cancelAnimator(mMiniBarAnimator);
            final ValueAnimator barAnim = ValueAnimator.ofFloat(0f, 1f);
            barAnim.setDuration(barEase.durationMs());
            barAnim.setInterpolator(barEase);
            barAnim.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                bar.setAlpha(lerp(fromAlpha, 1f, f));
                if (driveTranslation) bar.setTranslationY(lerp(fromBarTy, targetTranslationY, f));
            });
            mMiniBarAnimator = barAnim;
            barAnim.start();
        }
        // 原生 startEnterModalAnimation：menu translationY/scale 用 enter ease、
        // alpha 用 modalAlpha ease(-2,0.95,0.15) 动画到展开位置。
        //   addMenu 初始：translationY = 源行 translationY + actualHeight + mModalMenuMarginTop，alpha0、scale0.8；
        //   enter 目标：translationY = row target translationY + modalRow intrinsicHeight + marginTop，scale1，alpha1。
        if (mMenuContainer != null) {
            final View menu = mMenuContainer;
            int rowBaseTop = rawLp instanceof ViewGroup.MarginLayoutParams
                    ? ((ViewGroup.MarginLayoutParams) rawLp).topMargin : row.getTop();
            float startMenuTy = rowBaseTop + startTy + startHeight + mMenuMarginTop;
            float targetMenuTy = rowBaseTop + targetTranslationY + endHeight + mMenuMarginTop;
            menu.setTranslationY(startMenuTy);
            menu.setScaleX(0.8f);
            menu.setScaleY(0.8f);
            menu.setAlpha(0f);
            menu.setVisibility(View.VISIBLE);
            cancelAnimator(mMenuAnimator);
            cancelAnimator(mMenuAlphaAnimator);
            MiuixSpringEase.Spring menuEase = MiuixSpringEase.enter(
                    Math.abs(targetMenuTy - startMenuTy), MiuixSpringEase.MIN_VISIBLE_PIXELS,
                    0.2f, MiuixSpringEase.MIN_VISIBLE_SCALE);
            final ValueAnimator menuAnim = ValueAnimator.ofFloat(0f, 1f);
            menuAnim.setDuration(menuEase.durationMs());
            menuAnim.setInterpolator(menuEase);
            menuAnim.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                menu.setTranslationY(lerp(startMenuTy, targetMenuTy, f));
                menu.setScaleX(lerp(0.8f, 1f, f));
                menu.setScaleY(lerp(0.8f, 1f, f));
            });
            mMenuAnimator = menuAnim;
            menuAnim.start();
            MiuixSpringEase.Spring menuAlphaEase = MiuixSpringEase.modalAlpha(
                    1f, MiuixSpringEase.MIN_VISIBLE_ALPHA);
            final ValueAnimator menuAlphaAnim = ValueAnimator.ofFloat(0f, 1f);
            menuAlphaAnim.setDuration(menuAlphaEase.durationMs());
            menuAlphaAnim.setInterpolator(menuAlphaEase);
            menuAlphaAnim.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                menu.setAlpha(Math.min(1f, Math.max(0f, f)));
            });
            mMenuAlphaAnimator = menuAlphaAnim;
            menuAlphaAnim.start();
        }
    }

    /**
     * 原 ModalWindowView.exitModal(entry, mode, z) 的核心（L437-599）。
     *
     * @param mode                 ModalExitMode 名；"MORE" → quickExit，其余 → exit（FOCUS/DISABLE/FOLD/OTHER/...）
     * @param targetTranslationY   源行位置（native getRowTranslationY(sourceRow,true)；本工程旧 shrink 目标 0）
     * @param targetHeight         源行折叠高度（native sourceRow.getIntrinsicHeight()；本工程 managedCollapsedHeight）
     * @param onComplete           壳层 removeRow/removeMenu/removeContentView + 源行恢复后调用宿主 finishManageExit
     */
    void exitModal(final String mode, final float targetTranslationY, final int targetHeight,
            final Runnable onComplete) {
        exitModal(mode, targetTranslationY, targetHeight, onComplete, null);
    }

    /**
     * @param onBeforeComplete 动画到最终帧、但还没 removeRow/removeMenu 时回调。
     *                         原生 ModalWindowView.10.onUpdate 在 OTHER 退出接近目标时提前
     *                         isRowInModalState=false + 源行 setVisibility(VISIBLE)，让源行在
     *                         modal 行仍覆盖的最后一帧就出现；这里用同一时机恢复源行。
     */
    void exitModal(final String mode, final float targetTranslationY, final int targetHeight,
            final Runnable onComplete, final Runnable onBeforeComplete) {
        // 原生 exitModal 开始时先 removeModalDialogImmediately()；确认后不能把弹窗留在退场层上。
        if (mMiniWindowTouch != null) mMiniWindowTouch.cancel();
        removeModalDialogImmediately();
        if (mDestroyed || mModalRow == null || mIsExitAnimating) {
            return;
        }
        cancelAnimator(mBlurRatioAnimator);
        mBlurRatioAnimator = null;
        final boolean quick = "MORE".equals(mode);
        final boolean modeDisable = "DISABLE".equals(mode);
        final boolean modeFocusLike = "FOCUS".equals(mode) || "DISABLE".equals(mode) || "FOLD".equals(mode);
        final boolean modeFold = "FOLD".equals(mode);
        final boolean modeQuickOrOther = modeFocusLike || "MORE".equals(mode);
        // 第2项：原生 onUpdate 中 FOCUS/DISABLE/FOLD/MORE 只淡 transitionAlpha（不收缩高度/不位移）；
        // 只有 OTHER 等才做 height/translationY/scale 退出。本工程 transitionAlpha 层 = modalHostFrameLayer。
        final boolean focusFadeOnly = modeFocusLike || quick;
        mIsExitAnimating = true;

        final ModalNotificationRow row = mModalRow;
        row.setGlassOutlineAnimating(true);
        cancelAnimator(mRowAnimator);
        ViewGroup.LayoutParams rawLp = row.getLayoutParams();
        int startHeight = row.getActualHeight();
        if (startHeight <= 0) startHeight = rawLp != null && rawLp.height > 0 ? rawLp.height : row.getHeight();
        final int fStartHeight = startHeight;
        final int fTargetHeight = targetHeight > 0 ? targetHeight : startHeight;
        final float startTy = row.getTranslationY();
        final float startSx = row.getScaleX();
        final float startSy = row.getScaleY();
        // FX: native target AnimState("exit_modal_target") height=intrinsic, SCALE_X/Y=1, EXIT_MODAL_ANIM=1.
        // 原生 Folme 的 MODAL_ROW_ACTUAL_HEIGHT 是值属性：DISABLE 也把它从展开高度动画到
        // 源行 intrinsicHeight（底部向上收缩），只是不像 OTHER 那样再动画 translationY。
        float exitTyAmp = modeDisable ? 0f : Math.abs(targetTranslationY - startTy);
        MiuixSpringEase.Spring ease = quick
                ? MiuixSpringEase.quickExit(
                        Math.abs(fTargetHeight - fStartHeight), MiuixSpringEase.MIN_VISIBLE_PIXELS,
                        Math.abs(targetTranslationY - startTy), MiuixSpringEase.MIN_VISIBLE_PIXELS,
                        Math.abs(1f - startSx), MiuixSpringEase.MIN_VISIBLE_SCALE,
                        Math.abs(1f - startSy), MiuixSpringEase.MIN_VISIBLE_SCALE)
                : MiuixSpringEase.exit(
                        Math.abs(fTargetHeight - fStartHeight), MiuixSpringEase.MIN_VISIBLE_PIXELS,
                        exitTyAmp, MiuixSpringEase.MIN_VISIBLE_PIXELS,
                        Math.abs(1f - startSx), MiuixSpringEase.MIN_VISIBLE_SCALE,
                        Math.abs(1f - startSy), MiuixSpringEase.MIN_VISIBLE_SCALE);
        final ValueAnimator rowAnim = ValueAnimator.ofFloat(0f, 1f);
        rowAnim.setDuration(ease.durationMs());
        rowAnim.setInterpolator(ease);
        android.util.Log.i(MergeShadeModule.TAG, "modalPort.exit mode=" + mode
                + " fadeOnly=" + focusFadeOnly + " startH=" + fStartHeight
                + " targetH=" + fTargetHeight + " startTy=" + startTy
                + " targetTy=" + targetTranslationY + " dur=" + ease.durationMs()
                + " rowH=" + row.getHeight() + " lp=" + (rawLp != null ? rawLp.height : -99));
        rowAnim.addUpdateListener(a -> {
            if (mDestroyed) return;
            float f = (float) a.getAnimatedValue(); // EXIT_MODAL_ANIM 0→1
                MiGlassCardPort.setModalWindowBlurRatio(mLayer, 1f - f, true);
            if (modeDisable) {
                // 原生 DISABLE：onUpdate 中只设置 row.setTransitionAlpha(1-f)；高度/缩放仍由
                // MODAL_ROW_ACTUAL_HEIGHT / SCALE 属性动画驱动。保持当前位置，从底向上收缩并淡出。
                row.setActualHeight(Math.round(lerp(fStartHeight, fTargetHeight, f)));
                row.setScaleX(lerp(startSx, 1f, f));
                row.setScaleY(lerp(startSy, 1f, f));
                row.setAlpha(Math.max(1f - f, 0f));
                row.requestLayout();
                return;
            }
            if (focusFadeOnly) {
                // 原生：mModalRow.setTransitionAlpha(max(1 - f,0))。用独立外框层作为 transitionAlpha 层。
                if (mLayer != null) mLayer.setAlpha(Math.max(1f - f, 0f));
                return;
            }
            // OTHER：height 走 setActualHeight（MODAL_ROW_ACTUAL_HEIGHT），translationY/scale 插值。
            row.setActualHeight(Math.round(lerp(fStartHeight, fTargetHeight, f)));
            row.setTranslationY(lerp(startTy, targetTranslationY, f));
            row.setScaleX(lerp(startSx, 1f, f));
            row.setScaleY(lerp(startSy, 1f, f));
            row.requestLayout();
        });
        rowAnim.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;
            @Override
            public void onAnimationCancel(Animator animation) {
                mCancelled = true;
                mIsExitAnimating = false;
            }
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mRowAnimator == animation) mRowAnimator = null;
                if (mCancelled || mDestroyed) return;
                if (mLayer != null) mLayer.setAlpha(1f);
                MiGlassCardPort.setModalWindowBlurRatio(mLayer, 0f, true);
                row.setGlassOutlineAnimating(false);
                android.util.Log.i(MergeShadeModule.TAG, "modalPort.exit.end rowH="
                        + row.getHeight() + " actual=" + row.getActualHeight()
                        + " lp=" + (row.getLayoutParams() != null ? row.getLayoutParams().height : -99));
                if (onBeforeComplete != null) onBeforeComplete.run();
                completeExit(onComplete);
            }
        });
        mRowAnimator = rowAnim;
        rowAnim.start();

        // miniWindowBar：原生 alpha→0，ease = quick ? quickExit : exitMiniBar(-2,0.9,0.2)；
        // 完成后 Class6 case3: mMiniWindowBar.setVisibility(GONE)。
        if (mMiniWindowBar != null) {
            final View bar = mMiniWindowBar;
            float fromAlpha = bar.getAlpha();
            MiuixSpringEase.Spring barEase = quick
                    ? MiuixSpringEase.quickExit(Math.abs(fromAlpha), MiuixSpringEase.MIN_VISIBLE_ALPHA)
                    : MiuixSpringEase.exitMiniBar(Math.abs(fromAlpha), MiuixSpringEase.MIN_VISIBLE_ALPHA);
            cancelAnimator(mMiniBarAnimator);
            final ValueAnimator barAnim = ValueAnimator.ofFloat(0f, 1f);
            barAnim.setDuration(barEase.durationMs());
            barAnim.setInterpolator(barEase);
            barAnim.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                bar.setAlpha(lerp(fromAlpha, 0f, f));
            });
            barAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (mMiniBarAnimator == animation) mMiniBarAnimator = null;
                    if (bar.getAlpha() <= 0.001f) bar.setVisibility(View.GONE);
                }
            });
            mMiniBarAnimator = barAnim;
            barAnim.start();
        }
        // menu：原生 mModalMenuFolme.to(translationY, targetTy, SCALE_X/Y=0.8, ALPHA=0, ...)；
        // menu 槽位为空（第3步）；如已 setMenuView 则按原生参数走 exit/quick 与 modalAlpha ease。
        if (mMenuSlot != null && mMenuSlot.getChildCount() > 0) {
            final View menu = mMenuSlot.getChildAt(0);
            float fromAlpha = menu.getAlpha();
            MiuixSpringEase.Spring menuEase = quick
                    ? MiuixSpringEase.quickExit(Math.abs(fromAlpha), MiuixSpringEase.MIN_VISIBLE_ALPHA)
                    : MiuixSpringEase.modalAlpha(Math.abs(fromAlpha), MiuixSpringEase.MIN_VISIBLE_ALPHA);
            cancelAnimator(mMenuAnimator);
            cancelAnimator(mMenuAlphaAnimator);
            final ValueAnimator menuAnim = ValueAnimator.ofFloat(0f, 1f);
            menuAnim.setDuration(menuEase.durationMs());
            menuAnim.setInterpolator(menuEase);
            menuAnim.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                menu.setAlpha(lerp(fromAlpha, 0f, f));
                menu.setScaleX(lerp(menu.getScaleX(), 0.8f, f));
                menu.setScaleY(lerp(menu.getScaleY(), 0.8f, f));
            });
            mMenuAnimator = menuAnim;
            menuAnim.start();
        }
    }

    /** 原 ModalWindowView.exitModal onComplete（L506-526）。 */
    private void completeExit(Runnable onComplete) {
        mIsExitAnimating = false;
        ModalNotificationRow row = mModalRow;
        removeRow();
        removeMenu();
        removeContentView();
        if (row != null) {
            row.setIsRowInModalState(false);
        }
        mIsRowInModalState = false;
        // 原生：expandableNotificationRow.getInjector().isRowInModalState = false;
        //       expandableNotificationRow.setVisibility(VISIBLE);
        if (mSourceRow != null) {
            mSourceRow.setIsRowInModalState(false);
            mSourceRow.setVisibility(View.VISIBLE);
        }
        if (onComplete != null) onComplete.run();
    }

    /** 原 ModalWindowView.removeRow（L840-853）。 */
    void removeRow() {
        ModalNotificationRow row = mModalRow;
        if (row == null) return;
        if (row.getParent() instanceof ViewGroup) {
            ((ViewGroup) row.getParent()).removeView(row);
        }
        row.setIsRowInModalState(false);
        mModalRow = null;
        mMiniWindowBar = null;
    }

    /** 原 ModalWindowView.removeMenu（L818-826）。 */
    void removeMenu() {
        if (mMenuSlot != null) {
            mMenuSlot.removeAllViews();
            mMenuSlot.setVisibility(View.GONE);
        }
        cancelAnimator(mMenuAnimator);
        cancelAnimator(mMenuAlphaAnimator);
        mMenuAnimator = null;
        mMenuAlphaAnimator = null;
        mMenuContainer = null;
    }

    /** 原 ModalWindowView.removeContentView（L810-816）；本工程暂无 ModalQSControlDetail，仅清引用。 */
    void removeContentView() {
        if (mContentView != null) {
            if (mContentView.getParent() instanceof ViewGroup) {
                ((ViewGroup) mContentView.getParent()).removeView(mContentView);
            }
            mContentView = null;
        }
    }

    /** 立即退出/重建时取消动画并拆掉壳层状态（宿主随后移除 ModalWindowHostView）。 */
    void destroy() {
        if (mDestroyed) return;
        cancelAnimator(mBlurRatioAnimator);
        mBlurRatioAnimator = null;
        mIsEnterAnimating = false;
        mIsExitAnimating = false;
        if (mMiniWindowTouch != null) mMiniWindowTouch.cancel();
        mDestroyed = true;
        mIsExitAnimating = false;
        cancelAnimator(mRowAnimator);
        cancelAnimator(mMiniBarAnimator);
        cancelAnimator(mMenuAnimator);
        cancelAnimator(mMenuAlphaAnimator);
        mRowAnimator = null;
        mMiniBarAnimator = null;
        mMenuAnimator = null;
        mMenuAlphaAnimator = null;
        mMenuContainer = null;
        removeModalDialogImmediately();
        ModalNotificationRow row = mModalRow;
        if (row != null) {
            row.setIsRowInModalState(false);
            if (row.getParent() instanceof ViewGroup) {
                ((ViewGroup) row.getParent()).removeView(row);
            }
        }
        if (mSourceRow != null) {
            mSourceRow.setIsRowInModalState(false);
        }
        mModalRow = null;
        mSourceRow = null;
        removeMenu();
        removeContentView();
        if (mMenuSlot != null && mLayer != null && mMenuSlot.getParent() == mLayer) {
            mLayer.removeView(mMenuSlot);
        }
        mMenuSlot = null;
        mMiniWindowBar = null;
    }
}

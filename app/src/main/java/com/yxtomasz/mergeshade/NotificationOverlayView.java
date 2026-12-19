package com.yxtomasz.mergeshade;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.RemoteInput;
import android.os.Bundle;
import android.widget.EditText;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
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

        /** 长按管理菜单「关闭频道通知」：只禁用该通知所在通道。 */
        void onDisableChannel(DataStore.Item item);

        /** 长按管理菜单「关闭应用通知」：关闭该应用的全部通知。 */
        void onDisableApp(String pkg);

        /** 打开系统「历史通知」页面。 */
        void onOpenNotificationHistory();

        /** 点击/上滑列表下方空白区域：请求收起控制中心。 */
        void onCollapseRequested();

        /** 管理菜单关闭后需要重建列表。 */
        void onRefreshRequested();
    }

    private static final float DISMISS_FRACTION = 0.33f;
    private static final float DISMISS_VELOCITY = 2000f;

    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout root;
    private final LinearLayout header;
    private final TextView titleView;
    private final LinearLayout listContainer;
    private final BounceScrollView scrollView;
    private final TextView countView;
    private final TextView clearAllBtn;
    private final Map<String, Boolean> expandedGroups = new HashMap<>();
    /** row -> 标题 TextView / Item（管理态在标题后拼 [APP名] 时需要） */
    private final Map<View, TextView> rowTitleViews = new java.util.WeakHashMap<>();
    private final Map<View, DataStore.Item> rowItems = new java.util.WeakHashMap<>();
    /** 折叠通知：是否始终显示折叠标题栏（默认 true=现在效果；false=仅展开时显示，同原生）。 */
    private boolean showGroupHeaderAlways = true;
    /** 长按进入管理态时，标题后是否显示 " [APP名]"（配置项，启动时读一次，重启 SystemUI 才变）。 */
    private boolean showAppNameOnLongPress = true;

    void setShowAppNameOnLongPress(boolean show) {
        showAppNameOnLongPress = show;
    }

    void setShowGroupHeaderAlways(boolean show) {
        if (showGroupHeaderAlways == show) return;
        showGroupHeaderAlways = show;
        // 重建列表以应用新规则（展开状态保留在 expandedGroups）
        if (lastItems != null) {
            rebuildWithEnter(lastItems);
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
    private final Map<View, ValueAnimator> groupAnimators = new HashMap<>();
    private final float density;

    private GradientDrawable clearAllBg;
    private boolean clearAllEnabled;

    // 外部删除（非手势划掉）过渡动画：按 key 追踪当前界面上的行/分组
    private final Map<String, View> rowViews = new HashMap<>();
    private final LinkedHashMap<String, GroupNode> groupNodes = new LinkedHashMap<>();
    private List<DataStore.Item> lastItems;
    private final Map<View, ValueAnimator> exitAnimators = new HashMap<>();
    private int externalExiting;
    private List<DataStore.Item> pendingItems;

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
    private ViewGroup managedOriginParent;
    private int managedOriginIndex;
    private ViewGroup.LayoutParams managedOriginLp;
    private View.OnTouchListener managedOriginTouch;
    private final Map<View, View.OnTouchListener> rowTouchMap = new java.util.WeakHashMap<>();
    private boolean managedOriginClickable;
    private boolean managedOriginFocusable;
    private View managedPlaceholder;
    private float managedLiftPx;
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

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        // 不再绘制外层深色圆角底板，只保留内容本身
        root.setPadding(dp(2), dp(2), dp(2), dp(2));
        addView(root, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部：通知标题 + 数量 + 全部清除
        header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), 0, 0, dp(8));

        titleView = new TextView(context);
        titleView.setText("通知");
        titleView.setTextColor(0xFFFFFFFF);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setShadowLayer(Math.max(2f, dpF(5)), 0, dpF(1), 0x66000000);
        header.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        countView = new TextView(context);
        countView.setTextColor(0xCCFFFFFF);
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        countView.setPadding(0, dp(4), dp(10), 0);
        countView.setShadowLayer(Math.max(1f, dpF(3)), 0, dpF(1), 0x66000000);
        header.addView(countView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 历史通知入口：全部清除左边的小圆图标（系统保留原生历史通知页面）
        FrameLayout historyBtn = new FrameLayout(context);
        historyBtn.setClickable(true);
        historyBtn.setFocusable(true);
        historyBtn.setContentDescription("历史通知");
        GradientDrawable histBg = new GradientDrawable();
        histBg.setShape(GradientDrawable.OVAL);
        histBg.setColor(0x1FFFFFFF);
        histBg.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        historyBtn.setBackground(histBg);
        HistoryIconView histIcon = new HistoryIconView(context);
        FrameLayout.LayoutParams histIconLp = new FrameLayout.LayoutParams(dp(20), dp(20));
        histIconLp.gravity = Gravity.CENTER;
        historyBtn.addView(histIcon, histIconLp);
        historyBtn.setOnClickListener(v -> listener.onOpenNotificationHistory());
        LinearLayout.LayoutParams histBtnLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        histBtnLp.rightMargin = dp(5);
        header.addView(historyBtn, histBtnLp);

        // 全部清除：始终显示；没有可清除通知时置灰（偏淡、无点击效果）
        clearAllBtn = new TextView(context);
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
        header.addView(clearAllBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 列表
        scrollView = new BounceScrollView(context);
        scrollView.setPadding(0, dp(2), 0, dp(18));

        listContainer = new LinearLayout(context);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scrollView.addView(listContainer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(scrollView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    boolean isBusy() {
        return busyRows > 0 || externalExiting > 0;
    }

    boolean isManaging() {
        return manageLayer != null || managingPending;
    }

    // ---------------------------------------------------------------- 与右侧控制中心对齐用的测量/调节

    /** 标题「通知」文本在窗口坐标系里的中心 Y（0 表示尚未布局）。 */
    int getTitleCenterWindowY() {
        if (titleView == null || titleView.getHeight() <= 0) return -1;
        int[] l = new int[2];
        titleView.getLocationInWindow(l);
        return l[1] + titleView.getHeight() / 2;
    }

    /** 列表第一张卡片顶部 Y（以滚动内容坐标折算，不受当前滚动位置影响）。 */
    int getFirstCardTopContentWindowY() {
        if (listContainer.getChildCount() == 0) return -1;
        View first = listContainer.getChildAt(0);
        if (first == null || first.getHeight() <= 0) return -1;
        int[] l = new int[2];
        first.getLocationInWindow(l);
        return l[1] + scrollView.getScrollY();
    }

    int getListTopPadding() {
        return scrollView.getPaddingTop();
    }

    void setListTopPadding(int px) {
        scrollView.setPadding(scrollView.getPaddingLeft(), Math.max(0, px),
                scrollView.getPaddingRight(), scrollView.getPaddingBottom());
    }

    // ---------------------------------------------------------------- 面板展开/收起动画

    /** 立即回到「隐藏待展开」状态（从左上角缩小、透明）。 */
    void resetHiddenState() {
        animate().cancel();
        panelWantVisible = false;
        setPivotX(0f);
        setPivotY(0f);
        setAlpha(0f);
        setScaleX(0.84f);
        setScaleY(0.84f);
        setTranslationX(-dpF(56));
        setTranslationY(-dpF(36));
        setVisibility(INVISIBLE);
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
    }

    /** 触发一次收起动画：往左上角缩小、淡出至不可见。 */
    void animatePanelOut() {
        animate().cancel();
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
        if (manageLayer != null || manageExiting) {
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
        if (manageLayer == null) return;
        exitManageModeAnimated(true);
    }

    // ---------------------------------------------------------------- 数据刷新

    void setItems(List<DataStore.Item> items) {
        exitManageMode(false);
        if (items == null) items = new ArrayList<>();
        if (externalExiting > 0) {
            // 正在播放外部删除过渡动画：记下最新数据，等动画结束再重建列表
            pendingItems = new ArrayList<>(items);
            return;
        }
        if (lastItems != null && sameData(lastItems, items)) return;
        if (lastItems != null && !lastItems.isEmpty()
                && shouldAnimateRemoval(items) && startExternalExit(items)) {
            return;
        }
        rebuildWithEnter(items);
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
            Set<String> remainingOld = new HashSet<>(oldKeys);
            // 从后往前看：新 key 后面（索引更大）是否还有旧通知
            for (int i = items.size() - 1; i >= 0; i--) {
                DataStore.Item it = items.get(i);
                if (it == null || it.key == null) continue;
                boolean isNew = !oldKeys.contains(it.key);
                if (isNew) {
                    if (!remainingOld.isEmpty()) midEnterKeys.add(it.key);
                } else {
                    remainingOld.remove(it.key);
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
                    || !TextUtils.equals(x.styleSig, y.styleSig)
                    || !TextUtils.equals(x.expandedSig, y.expandedSig)) {
                return false;
            }
        }
        return true;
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

    /**
     * 非手势删除（App 自己取消、其他路径清除等）：先让被删的行/分组淡出并收起高度，
     * 其余通知随列表高度收缩平滑上移，动画结束后再用最新数据重建。
     */
    private boolean startExternalExit(List<DataStore.Item> items) {
        if (!groupAnimators.isEmpty()) return false; // 分组展开动画进行中，直接重建更稳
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
        v.animate().cancel();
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
        // 重建列表前停掉旧分组/退出/入场动画，避免旧动画继续驱动已移除的视图
        if (!groupAnimators.isEmpty()) {
            List<ValueAnimator> olds = new ArrayList<>(groupAnimators.values());
            groupAnimators.clear();
            for (ValueAnimator a : olds) {
                try {
                    a.cancel();
                } catch (Throwable ignored) {
                }
            }
        }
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
        rowItems.clear();
        groupNodes.clear();
        richRefs.clear();

        int n = items.size();
        countView.setText(n > 0 ? String.valueOf(n) : "");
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
            String key = item.pkg == null ? "" : item.pkg;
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
                lp.bottomMargin = dp(10);
                listContainer.addView(row, lp);
                if (it.key != null) rowViews.put(it.key, row);
                GroupNode node = new GroupNode();
                node.pkg = e.getKey();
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
    }

    /** 「全部清除」始终显示；没有可清除通知时置灰且点击无效。 */
    private void applyClearAllState(boolean enabled) {
        clearAllEnabled = enabled;
        clearAllBtn.setVisibility(View.VISIBLE);
        clearAllBtn.setTextColor(enabled ? 0xFFFFFFFF : 0x59FFFFFF);
        clearAllBg.setColor(enabled ? 0x2EFFFFFF : 0x0FFFFFFF);
        clearAllBg.setStroke(Math.max(1, dp(1)), enabled ? 0x59FFFFFF : 0x1FFFFFFF);
    }

    private void startEnterAnimations(final Set<String> enterKeys, final Set<String> enterPkgs,
                                      final Set<String> midEnterKeys) {
        if (getVisibility() != View.VISIBLE || getAlpha() < 0.05f) return;
        // rebuild 刚结束，子视图还没 measure/layout（height == 0）——等下一帧布局完成再启动动画
        post(() -> {
            if (getVisibility() != View.VISIBLE || getAlpha() < 0.05f) return;
            Set<View> animated = new HashSet<>();
            if (enterPkgs != null) {
                for (String pkg : enterPkgs) {
                    GroupNode node = groupNodes.get(pkg);
                    if (node == null || node.block == null) continue;
                    View block = node.block;
                    if (block.getParent() == null || block.getHeight() <= 0) continue;
                    if (animated.add(block)) animateEnter(block);
                }
            }
            // 新行：插入中间时延迟一点，让下方旧行（布局里已直接落到新位置）先被“看到”，
            // 然后卡片从 0.6 缩放到 1 并淡入（仿原生 newAddChildren 的 appear 动画）。
            List<View> entering = new ArrayList<>();
            if (enterKeys != null) {
                for (String key : enterKeys) {
                    View v = rowViews.get(key);
                    if (v == null || v.getParent() == null || v.getHeight() <= 0) continue;
                    if (!isShownUpTo(v)) continue; // 折叠分组里未显示的行不做入场动画
                    if (animated.add(v)) entering.add(v);
                }
            }
            for (View v : entering) {
                boolean inMiddle = midEnterKeys != null && midEnterKeys.contains(keyOfView(v));
                animateEnterScaled(v, inMiddle);
            }
        });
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
    private void animateEnterScaled(View v, final boolean inMiddle) {
        if (v.getWidth() <= 0 || v.getHeight() <= 0) return;
        v.animate().cancel();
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
                    sib.setTranslationY(-shift);   // 先停在旧位置（上方），再滑到新位置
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
            rlp.bottomMargin = dp(8);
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

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(8);
        listContainer.addView(block, blp);
        groupNodes.put(pkg, node);
    }

    /** 折叠分组摘要卡片：应用图标(+数量角标) + 最多两行「标题 正文」。 */
    private View createSummaryCard(final List<DataStore.Item> group) {
        final Context ctx = getContext();
        final LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(12), dp(16), dp(12));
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
        badge.setTextColor(0xFF1B1E29);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(0xF2FFFFFF);
        badge.setBackground(badgeBg);
        // 角标：18dp 圆圈，整体向右上偏移（负 margin），使小圆圈有部分在圆角矩形之外
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(18), dp(18));
        blp.gravity = Gravity.TOP | Gravity.END;
        blp.topMargin = -dp(9);
        blp.rightMargin = -dp(9);
        iconWrap.addView(badge, blp);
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
        ValueAnimator old = groupAnimators.remove(block);
        if (old != null) old.cancel();
        // 先把上一次可能被打断的动画归位到当前逻辑状态
        applyGroupState(header, summary, rowsWrap, chevron, cur);

        final boolean expand = !cur;
        expandedGroups.put(pkg, expand);
        GroupNode gn = groupNodes.get(pkg);
        if (gn != null) gn.expanded = expand;

        final int width = block.getWidth();
        if (width <= 0) {
            applyGroupState(header, summary, rowsWrap, chevron, expand);
            return;
        }

        // 两个状态都先可见，再测量目标高度，用高度 + 淡入淡出做交叉过渡。
        // 不用 RenderEffect 模糊：高度很小/缩放中的视图做 blur 会渲染出异常白条。
        summary.setVisibility(View.VISIBLE);
        rowsWrap.setVisibility(View.VISIBLE);
        header.setVisibility(View.VISIBLE);
        summary.setAlpha(1f);
        rowsWrap.setAlpha(1f);
        header.setAlpha(1f);
        summary.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
        rowsWrap.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
        header.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
        summary.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        rowsWrap.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        header.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final int sumH = Math.max(1, summary.getMeasuredHeight());
        final int rowsH = Math.max(1, rowsWrap.getMeasuredHeight());
        final int headH = Math.max(1, header.getMeasuredHeight());

        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(expand ? 230 : 180);
        anim.setInterpolator(new DecelerateInterpolator(expand ? 1.5f : 1.2f));
        anim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            float hSum, hRows, aSum, aRows, hHead = headH, aHead = 1f;
            if (expand) {
                hSum = sumH * (1f - f);
                hRows = rowsH * f;
                aSum = clamp01(1f - f * 1.5f);
                aRows = clamp01((f - 0.10f) / 0.90f);
                if (!showGroupHeaderAlways) {
                    // 折叠时没有标题栏，展开时标题栏从 0 淡入
                    hHead = headH * f;
                    aHead = clamp01(f / 0.6f);
                }
            } else {
                hSum = sumH * f;
                hRows = rowsH * (1f - f);
                aSum = clamp01((f - 0.10f) / 0.90f);
                aRows = clamp01(1f - f * 1.5f);
                if (!showGroupHeaderAlways) {
                    hHead = headH * (1f - f);
                    aHead = clamp01(1f - f * 1.5f);
                }
            }
            summary.getLayoutParams().height = Math.max(1, Math.round(hSum));
            rowsWrap.getLayoutParams().height = Math.max(1, Math.round(hRows));
            header.getLayoutParams().height = Math.max(1, Math.round(hHead));
            summary.setAlpha(aSum);
            rowsWrap.setAlpha(aRows);
            header.setAlpha(aHead);
            block.requestLayout();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                groupAnimators.remove(block);
                if (cancelled) return;
                applyGroupState(header, summary, rowsWrap, chevron,
                        Boolean.TRUE.equals(expandedGroups.get(pkg)));
            }
        });
        groupAnimators.put(block, anim);
        anim.start();

        chevron.animate().cancel();
        chevron.animate().rotation(expand ? 180f : 0f)
                .setDuration(expand ? 200 : 160).start();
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
        if (chevron != null) chevron.setRotation(expanded ? 180f : 0f);
        ViewParent p = summary.getParent();
        if (p instanceof View) ((View) p).requestLayout();
    }

    private float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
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
        // 富样式（实验性）：按需给卡片追加额外内容；不支持/关闭的样式走普通卡片
        final boolean rich = hasRichParts(item);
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

        ImageView icon = new ImageView(ctx);
        if (item.icon != null) {
            icon.setImageDrawable(item.icon);
        }
        top.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));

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
        } else {
            titleLine.addView(titleV, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView time = new TextView(ctx);
            time.setText(formatTime(item.time));
            time.setTextColor(0xB3FFFFFF);
            time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            time.setPadding(dp(8), 0, 0, 0);
            titleLine.addView(time, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        texts.addView(titleLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 正文：富样式（图片大图/进度/多行/消息/回复）另有内容时收起普通正文
        boolean richBody = rich && richHasOwnText(item);
        if (!richBody && item.text != null && !item.text.isEmpty()) {
            TextView textV = new TextView(ctx);
            textV.setText(item.text);
            textV.setTextColor(0xE6FFFFFF);
            textV.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            textV.setMaxLines(2);
            textV.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(2);
            texts.addView(textV, tlp);
        }

        top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (rich) {
            buildRichBody(item, row, titleV);
        }

        // 常驻/不可清除的通知也允许左右滑动，只是松手必定回弹
        RowTouch touch = new RowTouch(row, item, true);
        rowTouchMap.put(row, touch);
        row.setOnTouchListener(touch);
        return row;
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

    private static boolean hasRemoteInputs(DataStore.Item item) {
        if (item == null) return false;
        if (item.actions != null) {
            for (DataStore.Item.ActionInfo a : item.actions) {
                if (a != null && a.remoteInputs != null && a.remoteInputs.length > 0) return true;
            }
        }
        return false;
    }

    private static boolean isMsgStyle(DataStore.Item item) {
        return item != null && item.template != null && item.template.contains("MessagingStyle");
    }

    private static boolean isMediaStyle(DataStore.Item item) {
        return item != null && item.template != null && item.template.contains("MediaStyle");
    }

    private static boolean isInboxStyle(DataStore.Item item) {
        return item != null && item.template != null && item.template.contains("InboxStyle");
    }

    /** 是否启用「按钮」富样式（普通按钮或聊天的可回复按钮）。 */
    private boolean btnRichOn(DataStore.Item item) {
        if (item == null || item.actions == null || item.actions.isEmpty()) return false;
        if (hasRemoteInputs(item)) return richReply && richButtons;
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
        if (isMsgStyle(item) && richReply) return true;
        if (item.bigPicture != null && richPicture) return true;
        if (isMediaStyle(item) && richMedia) return true;
        if (isMediaStyle(item) && item.hasReply && richReply) return true;
        if (item.progress >= 0 && (item.progressMax > 0 || item.progressIndeterminate) && richProgress) return true;
        if (item.textLines != null && item.textLines.length > 0 && isInboxStyle(item) && richInbox) return true;
        return false;
    }

    /** 富样式卡片是否用自己的正文区（大图 / 多行 / 消息 / 回复 / 进度），普通 text 不再重复显示。 */
    private boolean richHasOwnText(DataStore.Item item) {
        if (item == null) return false;
        if (item.bigPicture != null && richPicture) return true;
        if (isMsgStyle(item) && (richMessaging || richReply)) return true;
        if (item.textLines != null && item.textLines.length > 0 && isInboxStyle(item) && richInbox) return true;
        if (item.progress >= 0 && (item.progressMax > 0 || item.progressIndeterminate) && richProgress) return true;
        if (hasRemoteInputs(item) && richReply && richButtons && (item.actions != null && item.actions.size() == 1)) return true;
        return false;
    }

    /** 卡片正文区：在头部行（top）下方追加图片/多行/消息/进度等行。 */
    private void buildRichBody(final DataStore.Item item, final LinearLayout card, final TextView titleV) {
        boolean mediaOn = isMediaStyle(item) && richMedia;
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

        // 2) 进度条
        if (item.progress >= 0 && (item.progressMax > 0 || item.progressIndeterminate) && richProgress) {
            LinearLayout pWrap = new LinearLayout(getContext());
            pWrap.setOrientation(LinearLayout.HORIZONTAL);
            pWrap.setGravity(Gravity.CENTER_VERTICAL);
            pWrap.setPadding(dp(15), 0, dp(15), dp(12));
            android.widget.ProgressBar pb = new android.widget.ProgressBar(getContext(), null,
                    android.R.attr.progressBarStyleHorizontal);
            pb.setMax(item.progressMax > 0 ? item.progressMax : 100);
            if (item.progressIndeterminate) pb.setIndeterminate(true);
            else pb.setProgress(Math.max(0, Math.min(item.progressMax, item.progress)));
            pb.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
            pb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x40FFFFFF));
            pb.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
            pWrap.addView(pb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (!item.progressIndeterminate && item.progressMax > 0) {
                TextView pct = new TextView(getContext());
                pct.setText(Math.round(item.progress * 100f / item.progressMax) + "%");
                pct.setTextColor(0xCCFFFFFF);
                pct.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                pct.setPadding(dp(10), 0, 0, 0);
                pWrap.addView(pct, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            card.addView(pWrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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
        if (actionCount > 0 || mediaOn || (isMsgStyle(item) && richReply)) {
            addActionsBlock(item, card, hasRemoteInputs(item) ? richReply && richButtons : richButtons);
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
     *  - 媒体通知（MediaStyle + 非回复按钮）：默认折叠成右侧小箭头（原生媒体通知在列表里是紧凑态），
     *    点箭头展开一行图标按钮（上一首/播放暂停/下一首等，按 actions 顺序）；
     *  - 回复通知（有 RemoteInput 的 action）：点展开输入框 + 发送/取消；单条消息也支持原地回复；
     *  - 普通按钮：展开态显示一行文字按钮（原生 buildBigBaseContent 的 actions 行），
     *    默认折叠为“展开”小箭头（本模块控制中心卡片按原生紧凑态呈现）。
     */
    private void addActionsBlock(final DataStore.Item item, final LinearLayout card, boolean enabled) {
        final List<DataStore.Item.ActionInfo> acts = item.actions == null
                ? new ArrayList<DataStore.Item.ActionInfo>() : item.actions;
        boolean replyOnly = hasRemoteInputs(item);
        boolean media = isMediaStyle(item) && !replyOnly;
        if (media) {
            if (!enabled && !replyOnly) return;
            if (acts.isEmpty() && !replyOnly) {
                // 媒体样式但没有任何可点的控件：只保留右上角小箭头（和原生紧凑态一致，点开为空）
                LinearLayout empty = new LinearLayout(getContext());
                addDisclosureToggle(item, card, empty, makePill(item, "m"), "m");
                return;
            }
        } else if (!enabled) {
            return;
        }
        if (acts.isEmpty() && !replyOnly) return;

        if (media && replyOnly) {
            // 媒体 + 回复混合：把非回复按钮和回复输入框都放在展开区
            LinearLayout wrap = new LinearLayout(getContext());
            wrap.setOrientation(LinearLayout.VERTICAL);
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(63), 0, dp(15), dp(10));
            for (int i = 0; i < acts.size(); i++) {
                final DataStore.Item.ActionInfo ai = acts.get(i);
                if (ai == null || ai.remoteInputs != null) continue;
                View btn = makeActionButton(item, ai, true);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (row.getChildCount() > 0) blp.leftMargin = dp(8);
                row.addView(btn, blp);
            }
            if (row.getChildCount() > 0) wrap.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            wrap.addView(buildReplyRow(item), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addDisclosureToggle(item, card, wrap, makePill(item, "m"), "m", true);
            return;
        }

        // ---- 媒体控件：收起时是右侧一个向下小箭头，点击展开图标按钮行
        if (media) {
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
                if (i > 0) blp.leftMargin = dp(8);
                row.addView(btn, blp);
            }
            wrap.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addDisclosureToggle(item, card, wrap, makePill(item, "m"), "m");
            return;
        }

        // ---- 回复（RemoteInput）：直接展开输入框 + 发送
        if (replyOnly && richReply) {
            final LinearLayout wrap = new LinearLayout(getContext());
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.addView(buildReplyRow(item), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addDisclosureToggle(item, card, wrap, makePill(item, "r"), "r", true);
            return;
        }

        // ---- 普通按钮：一行文字按钮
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
            if (i > 0) blp.leftMargin = dp(12);
            row.addView(btn, blp);
        }
        wrap.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addDisclosureToggle(item, card, wrap, makePill(item, "b"), "b");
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

    /** 回复输入框一行：输入框 + 「发送」。发送走 RemoteInput 结果回填 action 的 PendingIntent。 */
    private LinearLayout buildReplyRow(final DataStore.Item item) {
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
        GradientDrawable ibg = new GradientDrawable();
        ibg.setColor(0x22FFFFFF);
        ibg.setCornerRadius(dpF(18));
        ibg.setStroke(Math.max(1, dp(1)), 0x40FFFFFF);
        input.setBackground(ibg);
        input.setPadding(dp(14), dp(8), dp(14), dp(8));
        replyRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final DataStore.Item.ActionInfo replyAct = findReplyAction(item);
        TextView send = new TextView(getContext());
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
        send.setOnClickListener(v -> {
            String txt = input.getText() == null ? "" : input.getText().toString();
            if (txt.isEmpty()) return;
            DataStore.fireAction(item, replyAct, replyInputs(item), txt);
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
            if (a != null && a.remoteInputs != null && a.remoteInputs.length > 0) return a;
        }
        return null;
    }

    private RemoteInput[] replyInputs(DataStore.Item item) {
        DataStore.Item.ActionInfo a = findReplyAction(item);
        return a == null ? null : a.remoteInputs;
    }

    private CharSequence replyHint(DataStore.Item item) {
        RemoteInput[] ins = replyInputs(item);
        if (ins != null && ins.length > 0 && ins[0] != null && ins[0].getLabel() != null) {
            return ins[0].getLabel();
        }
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
        if (ai.remoteInputs != null && ai.remoteInputs.length > 0) {
            if (!richReply) return;
            final EditText input = new EditText(this.getContext());
            input.setHint(replyHint(item));
            input.setSingleLine(true);
            new AlertDialog.Builder(this.getContext())
                    .setTitle(ai.title == null || ai.title.isEmpty() ? "回复" : ai.title)
                    .setView(input)
                    .setPositiveButton("发送", (d, w) -> {
                        String t = input.getText() == null ? "" : input.getText().toString();
                        if (t.isEmpty()) return;
                        DataStore.fireAction(item, ai, ai.remoteInputs, t);
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        try {
            DataStore.fireAction(item, ai, null, null);
        } catch (Throwable t) {
            listener.onClick(item);
        }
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
     *  - 在底部越界拉过阈值或快速上甩松手 → 收起控制中心。
     * 这里不再做任何“方向/阶段判断”，全部交给子视图和 scrollView（和原生一样，别人只做自己的事）。
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev == null) return false;
        int action = ev.getActionMasked();
        if (isManaging()) {
            boolean r = super.dispatchTouchEvent(ev);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                // 长按进入管理态后的松手：UP 到达后松手，重置越界判定状态
                releaseGVt();
            }
            return r;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            if (!containsRawPoint(ev.getRawX(), ev.getRawY())) return false;
            releaseGVt();
            gVt = VelocityTracker.obtain();
            gVt.addMovement(ev);
        } else if (gVt != null) {
            gVt.addMovement(ev);
        }
        boolean handled = super.dispatchTouchEvent(ev);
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
                    if (dismiss) listener.onCollapseRequested();
                }
            }
        }
        return handled;
    }

    private VelocityTracker gVt;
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
        private final DataStore.Item item;
        private final boolean swipeEnabled;
        private final Runnable tapAction;
        private final Runnable longPressAction;
        private final boolean dismissGroup;
        private final float slop;
        private final int longPressTimeout;

        private float downX;
        private float downY;
        private boolean dragging;
        private boolean decided;
        private boolean counted;
        private boolean longPressed;
        private boolean cancelled;
        private VelocityTracker vt;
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
            this.slop = ViewConfiguration.get(ctx).getScaledTouchSlop() * 1.35f;
            this.longPressTimeout = ViewConfiguration.getLongPressTimeout();
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    dragging = false;
                    decided = false;
                    counted = false;
                    longPressed = false;
                    cancelled = false;
                    vDragging = false;
                    recycle();
                    vt = VelocityTracker.obtain();
                    vt.addMovement(ev);
                    // 按压缩小反馈从手指按下就开始
                    row.animate().cancel();
                    row.setTranslationX(0f);
                    row.animate().scaleX(0.94f).scaleY(0.94f)
                            .setDuration(380)
                            .setInterpolator(new DecelerateInterpolator(1.2f))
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
                    if (vt != null) vt.addMovement(ev);
                    if (!decided && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                        if (Math.abs(dy) >= Math.abs(dx)) {
                            // 纵向拖动（无论列表能否滚动、是否在边界）：交给 scrollView 处理。
                            // 注意：长按计时不清——按住不动超时仍进长按；长按后继续纵向拖动也走这里，
                            // 文档说“无缝衔接”：已进入管理态就先退出管理态，再把这段拖动交给列表。
                            vDragging = true;
                            decided = true;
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
                            row.animate().cancel();
                            row.setScaleX(1f);
                            row.setScaleY(1f);
                            setRowBusy(+1);
                            ViewGroup parent = (ViewGroup) row.getParent();
                            if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                        }
                    }
                    if (dragging) {
                        row.setTranslationX(dx);
                        float p = Math.min(1f, Math.abs(dx) / Math.max(1, row.getWidth()));
                        row.setAlpha(1f - 0.35f * p);
                        return true;
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP: {
                    row.removeCallbacks(longPressTask);
                    if (vDragging) {
                        vDragging = false;
                        longPressed = false;
                        recycle();
                        return true;
                    }
                    if (vt != null) vt.addMovement(ev);
                    if (dragging) {
                        float vx = vt != null ? vt.getXVelocity() : 0f;
                        finishSwipe(row.getTranslationX(), vx);
                    } else if (!longPressed && !cancelled) {
                        float dx = ev.getRawX() - downX;
                        float dy = ev.getRawY() - downY;
                        boolean tap = !decided
                                && Math.abs(dx) <= slop && Math.abs(dy) <= slop;
                        resetPressScale();
                        if (tap) {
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
                    if (vDragging) {
                        vDragging = false;
                        MotionEvent c = MotionEvent.obtain(ev);
                        scrollView.handleRowDragEvent(c);
                        c.recycle();
                        recycle();
                        return true;
                    }
                    try {
                        if (vt != null) vt.addMovement(ev);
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
            int w = row.getWidth();
            if (w <= 0) w = dp(320);
            float threshold = w * DISMISS_FRACTION;
            boolean dismiss = item.clearable
                    && (Math.abs(dx) > threshold || Math.abs(vx) > DISMISS_VELOCITY);
            if (dismiss) {
                float dir;
                if (Math.abs(dx) > threshold) {
                    dir = dx >= 0 ? 1f : -1f;
                } else {
                    dir = vx >= 0 ? 1f : -1f;
                }
                float target = dir * (w + dp(56));
                row.animate().translationX(target).alpha(0f)
                        .setDuration(180)
                        .setInterpolator(new DecelerateInterpolator(1.6f))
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
                // 没滑够：带回弹地缩回原位
                row.animate().translationX(0f).alpha(1f)
                        .setDuration(320)
                        .setInterpolator(new OvershootInterpolator(1.5f))
                        .withEndAction(() -> {
                            if (counted) {
                                counted = false;
                                setRowBusy(-1);
                            }
                        }).start();
            }
        }

        private void resetPressScale() {
            row.animate().cancel();
            row.animate().scaleX(1f).scaleY(1f).setDuration(130)
                    .setInterpolator(new DecelerateInterpolator(1.4f)).start();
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
        if (manageLayer != null || managingPending || manageExiting) return;
        enterManageMode(row, item, false);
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

    private void enterManageMode(View row, DataStore.Item item, boolean group) {
        if (manageLayer != null) return;
        final float pressedScale = Math.max(0.88f, Math.min(1f, row.getScaleX()));
        row.animate().cancel();
        // 取未变换坐标：按压缩放会让 getLocationInWindow 返回缩放后的左边界，导致卡片横移
        row.setScaleX(1f);
        row.setScaleY(1f);
        int[] rl = new int[2];
        row.getLocationInWindow(rl);
        View parentView = getParent() instanceof View ? (View) getParent() : null;
        int pWinX = 0;
        int pWinY = 0;
        if (parentView != null) {
            int[] pw = new int[2];
            parentView.getLocationInWindow(pw);
            pWinX = pw[0];
            pWinY = pw[1];
        }
        int w = row.getWidth();
        int h = row.getHeight();
        if (w <= 0 || h <= 0) return;
        busyRows = 0;

        final float startScale = pressedScale;
        managedOriginParent = row.getParent() instanceof ViewGroup ? (ViewGroup) row.getParent() : null;
        managedOriginIndex = managedOriginParent != null ? managedOriginParent.indexOfChild(row) : -1;
        managedOriginLp = row.getLayoutParams();
        if (managedOriginParent != null) managedOriginParent.removeView(row);
        // 原卡槽放一个同尺寸透明占位，管理态期间后面的卡片不顶上来
        if (managedOriginParent instanceof LinearLayout && managedOriginIndex >= 0) {
            View ph = new View(getContext());
            LinearLayout.LayoutParams php = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, h);
            if (managedOriginLp instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams olp = (LinearLayout.LayoutParams) managedOriginLp;
                php.topMargin = olp.topMargin;
                php.bottomMargin = olp.bottomMargin;
                php.leftMargin = olp.leftMargin;
                php.rightMargin = olp.rightMargin;
            }
            managedOriginParent.addView(ph,
                    Math.min(managedOriginIndex, managedOriginParent.getChildCount()), php);
            managedPlaceholder = ph;
        }
        // 记录原来的触摸/可点状态：退出管理插回原卡槽时必须恢复，
        // 否则同一份数据不重建列表时这张卡片会永久失去 RowTouch（长按失效、点击穿透到空白区收起控制中心）
        managedOriginTouch = rowTouchMap.get(row);
        managedOriginClickable = row.isClickable();
        managedOriginFocusable = row.isFocusable();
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

        final Context ctx = getContext();
        final FrameLayout layer = new FrameLayout(ctx);
        layer.setClipChildren(false);
        // 取消压暗：管理态背景保持原样，图层自己消费空白处点击用于退出管理
        layer.setClickable(true);
        layer.setOnClickListener(v -> exitManageModeAnimated(true));

        final int cardLeft = rl[0] - pWinX;
        final int cardTop = rl[1] - pWinY;
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(w, h);
        rlp.gravity = Gravity.TOP | Gravity.START;
        rlp.leftMargin = cardLeft;
        rlp.topMargin = cardTop;
        layer.addView(row, rlp);

        // 卡片下方的操作圆片：与卡片同宽并水平居中在卡片正下方
        final float targetScale = 1.0f;
        managedLiftPx = dpF(34f);
        LinearLayout pills = new LinearLayout(ctx);
        pills.setOrientation(LinearLayout.HORIZONTAL);
        pills.setGravity(Gravity.CENTER);
        // 圆片菜单：只有对应的系统设置真的能被修改时才显示对应的「关闭」按钮（系统/系统应用一律不显示）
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
        addPill(pills, "更多设置", PillIconView.ICON_MORE, () -> {
            exitManageMode(true);
            listener.onOpenNotificationSettings(item.pkg);
        });
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                w, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.TOP | Gravity.START;
        plp.leftMargin = cardLeft;
        float visualBottom = cardTop + h / 2f + (h / 2f) * targetScale - managedLiftPx;
        plp.topMargin = Math.round(visualBottom + dpF(34f));
        layer.addView(pills, plp);
        pills.setAlpha(0f);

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
        row.animate().scaleX(targetScale).scaleY(targetScale).translationY(-managedLiftPx)
                .setDuration(220)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
        pills.animate().alpha(1f).setDuration(180).setStartDelay(40).start();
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
        PillIconView icon = new PillIconView(ctx, iconType);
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
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(16);
        plp.rightMargin = dp(16);
        parent.addView(pill, plp);
    }

    /** 外部点击退出管理：圆片淡出，卡片平滑移动回原卡槽，同时其余通知从模糊淡入。 */
    private void exitManageModeAnimated(final boolean requestRefresh) {
        final FrameLayout layer = manageLayer;
        if (layer == null || manageExiting) return;
        manageExiting = true;
        if (managedPills != null) {
            managedPills.animate().cancel();
            managedPills.animate().alpha(0f).setDuration(90).start();
        }
        // 背景通知淡入
        if (rootFadeAnim != null) rootFadeAnim.cancel();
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

        final View row = managedRow;
        if (row != null) {
            row.animate().cancel();
            row.animate().scaleX(1f).scaleY(1f).translationY(0f).translationX(0f)
                    .setDuration(190)
                    .setInterpolator(new DecelerateInterpolator(1.5f))
                    .withEndAction(() -> finishManageExit(layer, requestRefresh))
                    .start();
        } else {
            finishManageExit(layer, requestRefresh);
        }
    }

    private void finishManageExit(FrameLayout layer, boolean requestRefresh) {
        if (manageLayer != layer) return;
        manageLayer = null;
        manageExiting = false;
        View row = managedRow;
        if (row != null) {
            row.animate().cancel();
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
        managedRow = null;
        managedOriginParent = null;
        managedOriginLp = null;
        managedOriginTouch = null;
        managedOriginIndex = -1;
        managedItem = null;
        managedPills = null;
        managedIsGroup = false;
        if (rootFadeAnim != null) {
            rootFadeAnim.cancel();
            rootFadeAnim = null;
        }
        root.setAlpha(1f);
        root.setVisibility(View.VISIBLE);
        if (requestRefresh) listener.onRefreshRequested();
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

    /** 立即退出管理（圆片操作 / 控制中心收起 / 列表重建时使用）。 */
    private void exitManageMode(boolean requestRefresh) {
        boolean had = manageLayer != null || managedRow != null;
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

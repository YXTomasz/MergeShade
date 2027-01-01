package com.yxtomasz.mergeshade;

import android.app.Notification;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 照抄 MIUI 的 MiuiNotificationTemplateViewWrapper / MiuiNotificationBigTextViewWrapper
 * 里与「白色文字、时间、正文行数、右侧图标」有关的逻辑。
 *
 * 原生 wrapper 的构造参数是 ExpandableNotificationRow；本工程用的是最小行的
 * ModalNotificationRow，不能直接 new 原生 wrapper，因此把用到的分支搬过来。
 * 资源仍全部从 SystemUI 的 context 读取，文字颜色用原生同名的 color 资源。
 */
final class NativeViewWrapperLite implements TransformableViewLite {
    private static final String TAG = MergeShadeModule.TAG;
    private static final String SYSTEMUI_PKG = "com.android.systemui";
    /** 模块卡片固定为深色；MIUI action 按钮按原生夜间资源着色。 */
    private static final int DARK_CARD_ACTION_BG = 0x1AFFFFFF;
    private static final int DARK_CARD_ACTION_TEXT = 0xE6FFFFFF;

    final View view;
    final Context ctx;
    final Notification notification;
    ViewTransformationHelperLite helper;
    TextView title;
    TextView text;
    TextView bigText;
    TextView subText;
    TextView time;
    View timeLine1;
    View rightIcon;
    /** resolve 时 right_icon 是否初始 VISIBLE（= 原生 showRightIcon 的 largeIcon 条件结果）。 */
    boolean rightIconVisibleInitially;
    View progress;
    View miuiAction;
    View mainColumn;
    View actionsContainer;
    ImageView appIcon;
    ImageView appImIcon;
    /** 原 actions_container 内部的 R.id.actions（NotificationActionListLayout）。 */
    View actionsList;
    boolean bigTemplate;
    /** InboxStyle 模板（miui_notification_template_material_inbox；有 inbox_text0..6）。 */
    boolean inboxTemplate;
    /** MessagingStyle：framework 的 2025 messaging 模板（根 view tag = "messaging"）。 */
    boolean messagingTemplate;
    /** 2025 media：根 MediaNotificationView tag "media" / "bigMediaNarrow"。 */
    boolean mediaTemplate;
    boolean hasActions;
    /** 原 MiuiNotificationTemplateViewWrapper/MiuiNotificationBigTextViewWrapper.mShowActions。 */
    boolean mShowActions;
    /**
     * 原 ExpandableNotificationRowInjector.miniBarVisible 在本工程 modal 场景的等价状态。
     * 原生 = canSlide && (isPinned || isInModal || headsUpDisappearing) && statusBarState==SHADE；
     * 本工程 modal 中 isInModal=true，由 Overlay 以 DataStore.canOpenInSmallWindow(item) 传入。
     */
    boolean mMiniBarVisible;

    private NativeViewWrapperLite(Context ctx, View view, Notification notification) {
        this.ctx = ctx;
        this.view = view;
        this.notification = notification;
    }

    static NativeViewWrapperLite wrap(View view, Notification notification) {
        if (view == null) return null;
        Context c = view.getContext();
        NativeViewWrapperLite w = new NativeViewWrapperLite(c, view, notification);
        w.resolve();
        w.helper = ViewTransformationHelperLite.fromRoot(c, view);
        w.registerCustomTransformations();
        w.onContentUpdated(true);
        return w;
    }

    /**
     * 原生 MiuiNotificationViewWrapper 在构造时还会执行 handleViews$1：
     * 对非 IM 通知把 app_im_icon 清空，再由 NotifImageUtil.applyAppIconAllowCustom 给 app_icon 设置图标。
     * NotificationRowContentBinderInjectorImpl.handleAppIconInternal 在 extras 带 target_package 时
     * 会主动跳过（如哔哩哔哩的 MiPush 通知），所以这一步不能省，否则模板 resetStandardTemplate
     * 清空 app_icon/app_im_icon 后会留下两个空 ImageView（表现为整条通知没有应用图标）。
     *
     * 这里不能直接调用 applyAppIconAllowCustom：它的第二个参数要求 SystemUI 内部的
     * ExpandedNotification，而 NotificationListenerService 给我们的 sbn 是普通
     * StatusBarNotification。下面按它相同的来源顺序补图标：custom app icon → AppIconsManager →
     * 已解析的 app icon → smallIcon。
     */
    private void fillMissingAppIcon(DataStore.Item item) {
        if (item == null || appIcon == null) return;
        try {
            if (appImIcon != null && appImIcon.getDrawable() != null) return;
            Drawable icon = nativeCustomAppIcon();
            if (icon == null) icon = appIconsManagerIcon(item);
            if (icon == null) icon = item.icon;
            if (icon == null && notification != null && notification.getSmallIcon() != null) {
                icon = notification.getSmallIcon().loadDrawable(ctx);
            }
            if (icon == null) {
                android.util.Log.w(TAG, "missing native app icon fallback failed pkg=" + item.pkg);
                return;
            }
            appIcon.setImageDrawable(icon);
            appIcon.setVisibility(View.VISIBLE);
            if (item.appLabel != null) appIcon.setContentDescription(item.appLabel);
            android.util.Log.i(TAG, "applied native app icon pkg=" + item.pkg);
        } catch (Throwable t) {
            android.util.Log.w(TAG, "fill native app icon failed pkg=" + item.pkg, t);
        }
    }

    /**
     * 2025 media 模板：framework Builder 往 android:id/icon 里写的不是应用图标（会被填成
     * 淡紫圆底+深色方块的占位图，且 drawable 非空 → fillMissingAppIcon 会早退）。这里用和
     * 普通通知 app icon 回填同一来源链（custom → AppIconsManager → item.icon → smallIcon）
     * 强制换成真正的应用图标。
     */
    private void forcePlatformAppIcon(DataStore.Item item) {
        if (item == null || appIcon == null) return;
        try {
            Drawable icon = nativeCustomAppIcon();
            if (icon == null) icon = appIconsManagerIcon(item);
            if (icon == null) icon = item.icon;
            if (icon == null && notification != null && notification.getSmallIcon() != null) {
                icon = notification.getSmallIcon().loadDrawable(ctx);
            }
            if (icon == null) return;
            appIcon.setImageDrawable(icon);
            appIcon.setVisibility(View.VISIBLE);
            if (item.appLabel != null) appIcon.setContentDescription(item.appLabel);
            android.util.Log.i(TAG, "forced platform app icon pkg=" + item.pkg
                    + " cls=" + icon.getClass().getSimpleName());
        } catch (Throwable t) {
            android.util.Log.w(TAG, "force platform app icon failed pkg=" + item.pkg, t);
        }
    }

    /**
     * 把 2025 messaging/media 模板的 NotificationRowIconView 改成 MIUI 普通通知
     * app_icon 的外观/位置：
     * 普通通知的 app_icon 来自 notification_template_part_app_icon（38dp 方形、无背景无圆角、
     * layout_gravity=START|CENTER_VERTICAL、marginStart=15dp，非 IM 时 setViewRoundCorner(0)）。
     * 2025 模板自带的是 48dp 圆形底+padding 的 NotificationRowIconView。
     */
    private void applyMiuiAppIconLook() {
        if (appIcon == null) return;
        try {
            android.content.res.Resources res = ctx.getResources();
            int sizeId = res.getIdentifier("notification_app_icon_size", "dimen", SYSTEMUI_PKG);
            int marginId = res.getIdentifier("notification_app_icon_margin", "dimen", SYSTEMUI_PKG);
            int size = sizeId != 0 ? res.getDimensionPixelSize(sizeId) : dp(38);
            int margin = marginId != 0 ? res.getDimensionPixelSize(marginId) : dp(15);
            // AOSP 折叠 messaging 模板的 headerless view row 在顶部预留 16dp 给
            // NotificationRowIconView；文字块从这段内缩之后开始。FrameLayout 的
            // CENTER_VERTICAL 会先按整行高度居中，再把 topMargin 直接作为下移量，
            // 所以只保留内缩的一半，图标中心才会落在文字块中心。展开态图标位于
            // NotificationHeaderView，不使用这个 FrameLayout 分支。
            int messagingTopInset = 0;
            if (messagingTemplate) {
                int insetId = res.getIdentifier("notification_2025_margin", "dimen", "android");
                messagingTopInset = insetId != 0
                        ? res.getDimensionPixelSize(insetId) : dp(16);
            }
            appIcon.setBackground(null);
            appIcon.setPadding(0, 0, 0, 0);
            setViewRoundCorner(0f, appIcon);
            ViewGroup.LayoutParams lp = appIcon.getLayoutParams();
            if (lp != null) {
                lp.width = size;
                lp.height = size;
                if (lp instanceof android.widget.FrameLayout.LayoutParams) {
                    android.widget.FrameLayout.LayoutParams flp =
                            (android.widget.FrameLayout.LayoutParams) lp;
                    flp.gravity = android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL;
                    flp.leftMargin = margin;
                    flp.rightMargin = 0;
                    flp.topMargin = messagingTopInset / 2;
                    flp.bottomMargin = 0;
                } else if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    mlp.leftMargin = margin;
                    mlp.rightMargin = 0;
                    // 不要清 top/bottom：expanded 的 icon 在 NotificationHeaderView（RelativeLayout
                    // 风格 LP）里，靠模板原来的 margin 16dp 让 icon 跟 “Salt Player” 那行对齐；
                    // 清成 0 会把 icon 顶到卡片上沿（用户反馈“展开状态图标偏上”）。
                }
                appIcon.setLayoutParams(lp);
            }
        } catch (Throwable t) {
            android.util.Log.w(TAG, "apply miui app icon look failed", t);
        }
    }

    /** NotifImageUtil.getCustomAppIcon(Notification, Context)（仅读 extras 的 miui.appIcon）。 */
    private Drawable nativeCustomAppIcon() {
        try {
            Class<?> c = Class.forName(
                    "com.android.systemui.statusbar.notification.utils.NotifImageUtil",
                    false, ctx.getClassLoader());
            Method m = c.getMethod("getCustomAppIcon", Notification.class, Context.class);
            Object r = m.invoke(null, notification, ctx);
            return r instanceof Drawable ? (Drawable) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 原生 applyAppIconAllowCustom 的 AppIconsManager.getAppIconInner 回退。 */
    private Drawable appIconsManagerIcon(DataStore.Item item) {
        try {
            ClassLoader cl = ctx.getClassLoader();
            Class<?> icons = Class.forName("com.miui.systemui.graphics.AppIconsManager", false, cl);
            Class<?> interfaces = Class.forName(
                    "com.miui.systemui.interfacesmanager.InterfacesImplManager", false, cl);
            Object manager = interfaces.getMethod("getImpl", Class.class).invoke(null, icons);
            if (manager == null) return null;
            Method m = icons.getMethod("getAppIconInner", String.class, int.class,
                    android.content.pm.ApplicationInfo.class, android.content.pm.PackageManager.class);
            Object r = m.invoke(manager, item.pkg, item.sbn.getUserId(), null, null);
            return r instanceof Drawable ? (Drawable) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static NativeViewWrapperLite wrap(View view, DataStore.Item item) {
        if (item == null || item.sbn == null || item.sbn.getNotification() == null) return null;
        android.app.Notification display = MiuiClassicTemplateFactory.displayNotification(item);
        NativeViewWrapperLite w = wrap(view, display != null
                ? display : item.sbn.getNotification());
        if (w != null) {
            w.fillMissingAppIcon(item);
            if (w.messagingTemplate || w.mediaTemplate) w.forcePlatformAppIcon(item);
        }
        return w;
    }

    /** 对应 MiuiNotificationViewWrapper.transformFrom(float, TransformableView) 的 modal 分支。 */
    @Override
    public void transformFrom(float f, TransformableViewLite notification) {
        if (helper != null) helper.transformFrom(f, notification);
    }

    /** 对应 MiuiNotificationViewWrapper.transformTo(float, TransformableView) 的 modal 分支。 */
    @Override
    public void transformTo(float f, TransformableViewLite notification) {
        if (helper != null) helper.transformTo(f, notification);
    }

    /**
     * 动画驱动版：对应 MiuiNotificationViewWrapper.transformFrom(TransformableView) 的 modal 分支。
     * helper 内部 360ms LINEAR ValueAnimator 逐帧调 float 版，正常结束 setVisible(true)，
     * 取消时 abortTransformations。
     */
    public void transformFrom(NativeViewWrapperLite notification) {
        if (helper != null) helper.transformFrom(notification == null ? null : notification.helper);
    }

    /**
     * 动画驱动版：对应 MiuiNotificationViewWrapper.transformTo(TransformableView, Runnable)。
     * helper 内部 360ms LINEAR ValueAnimator 逐帧调 float 版，正常结束先 endRunnable.run()
     * 再 setVisible(false)（MIUI 不判空，endRunnable 必须非空）；取消时 abortTransformations。
     */
    public void transformTo(NativeViewWrapperLite notification, Runnable endRunnable) {
        if (helper != null) {
            helper.transformTo(notification == null ? null : notification.helper, endRunnable);
        }
    }

    /** TransformableView 接口版 transformFrom(TransformableView)：转调 helper。 */
    @Override
    public void transformFrom(TransformableViewLite notification) {
        if (helper != null) helper.transformFrom(notification);
    }

    /** TransformableView 接口版 transformTo(TransformableView, Runnable)：转调 helper。 */
    @Override
    public void transformTo(TransformableViewLite notification, Runnable endRunnable) {
        if (helper != null) helper.transformTo(notification, endRunnable);
    }

    @Override
    public TransformState getCurrentState(int fadingView) {
        return helper == null ? null : helper.getCurrentState(fadingView);
    }

    @Override
    public void setVisible(boolean visible) {
        // 对应 MiuiNotificationViewWrapper.setVisible(boolean)（modal 分支）：
        //   if (z && mView.getAlpha() != 1f) mView.setAlpha(1f);
        //   super.setVisible(z);            // mView.animate().cancel(); mView.setVisibility(z ? VISIBLE : INVISIBLE)
        //   if (isInModal) mTransformationHelper.setVisible(z);
        if (view != null) {
            if (visible && view.getAlpha() != 1.0f) {
                view.setAlpha(1.0f);
            }
            view.animate().cancel();
            view.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
        }
        if (helper != null) helper.setVisible(visible);
        // helper.setVisible(false) 会把 mTransformedViews 里的 actions_container 设为 INVISIBLE/alpha0；
        // 该状态在 Visibility 切回本 wrapper 时一定要恢复，否则按钮整行不可见/不可点。
        if (visible) ensureActionsVisible();
    }

    /** 停止 helper 正在运行的 360ms 动画（ModalContentView.finishTransition 用）。 */
    void cancelTransformation() {
        if (helper != null) helper.cancelAnimation();
    }

    void resetTransformation() {
        if (helper != null) helper.reset();
        ensureActionsVisible();
    }

    /** Overlay 在创建 modal wrapper 时传入 DataStore.canOpenInSmallWindow(item)。 */
    void setMiniBarVisible(boolean visible) {
        mMiniBarVisible = visible;
        if (visible) handleActionsState();
    }

    /**
     * 接入 CustomTransformation 的注册点（helper.setCustomTransformation）。
     *
     * 已核对 recovered 的 MiuiNotificationViewWrapper / MiuiNotificationTemplateViewWrapper /
     * MiuiNotificationBigTextViewWrapper 源码及 smali_sysui2 对应 .smali：三者都没有
     * `mCustomTransformations.put(...)` / `setCustomTransformation(...)` /
     * `addViewTransformingToSimilar(...)` 调用（0 matches）。只有 AOSP 的
     * NotificationTemplateViewWrapper 会给 key 2（TRANSFORMING_VIEW_TEXT）注册一个仅在
     * otherView instanceof HybridNotificationView 时才生效的 CustomTransformation；MIUI 的
     * MiuiNotificationTemplateViewWrapper 并不继承它，本工程也未搬 Hybrid 通知。
     * 因此当前 MIUI 模板路径没有可注册的自定义变换，此处保留空实现 + 通用注册入口。
     */
    private void registerCustomTransformations() {
        // TODO: 若后续从 MIUI 其它版本/其它 wrapper 发现 CustomTransformation 注册，在此调用
        // registerCustomTransformation(viewType, new XxxCustomTransformation());
    }

    /** 通用注册入口：把自定义变换登记到 helper.mCustomTransformations（原生 put 的适配）。 */
    void registerCustomTransformation(int viewType, ViewTransformationHelperLite.CustomTransformation transformation) {
        if (helper != null) helper.setCustomTransformation(transformation, viewType);
    }

    private void resolve() {
        title = (TextView) find("title");
        text = (TextView) find("text");
        bigText = (TextView) find("big_text");
        subText = (TextView) find("text_line_1");
        time = (TextView) find("time");
        timeLine1 = find("time_line_1");
        rightIcon = find("right_icon");
        rightIconVisibleInitially = rightIcon != null && rightIcon.getVisibility() == View.VISIBLE;
        progress = find("progress");
        miuiAction = find("miui_action");
        mainColumn = find("notification_main_column");
        actionsContainer = find("actions_container");
        actionsList = find("actions");
        appIcon = (ImageView) find("app_icon");
        if (appIcon == null) {
            // 2025 平台模板（messaging / media）的 app 图标位是 android.R.id.icon（NotificationRowIconView），
            // 不是 MIUI 的 app_icon。没这个 fallback 时 fillMissingAppIcon 会因 appIcon==null 直接返回，
            // media 2025 的 app 图标就只剩一个圆形占位底。
            View a = view.findViewById(android.R.id.icon);
            if (a instanceof ImageView) appIcon = (ImageView) a;
        }
        appImIcon = (ImageView) find("app_im_icon");
        bigTemplate = bigText != null;
        inboxTemplate = find("inbox_text0") != null;
        Object rootTag = view.getTag();
        messagingTemplate = rootTag != null && String.valueOf(rootTag).contains("messaging");
        mediaTemplate = rootTag != null && !messagingTemplate
                && String.valueOf(rootTag).toLowerCase(java.util.Locale.ROOT).contains("media");
        View actions = actionsList;
        hasActions = actions instanceof ViewGroup && ((ViewGroup) actions).getChildCount() > 0;
    }

    private View find(String name) {
        try {
            int id = ctx.getResources().getIdentifier(name, "id", SYSTEMUI_PKG);
            if (id == 0) return null;
            return view.findViewById(id);
        } catch (Throwable t) {
            return null;
        }
    }

    private int color(String name, int fallback) {
        try {
            int id = ctx.getResources().getIdentifier(name, "color", SYSTEMUI_PKG);
            if (id != 0) return ctx.getColor(id);
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private int dimen(String name, int fallback) {
        try {
            int id = ctx.getResources().getIdentifier(name, "dimen", SYSTEMUI_PKG);
            if (id != 0) return ctx.getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private int dp(int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /**
     * 照抄 MiuiNotificationTemplateViewWrapper.handleTemplateViews 与
     * MiuiNotificationBigTextViewWrapper.handleBigTextViews 的 right_icon 布局分支：
     *  - 尺寸取 notification_right_icon_fix_size；
     *  - 显示时间时贴右上；否则贴右侧垂直居中，并让主列右边距为
     *    right_icon + content_margin + notification_main_column_right_margin。
     * 只在 right_icon 可见（非 IM 头像的大图标通知）时执行。
     */
    /**
     * 照抄 MiuiNotificationTemplateViewWrapper.handleTemplateViews 的 right_icon 布局分支：
     *  size=rightIconSize、showTime→topMargin=notification_right_icon_margin_top
     *  (+ “base” tag 时再加 miui_notification_content_margin_top) / gravity END|TOP；
     *  否则 topMargin=0 / gravity END|CENTER_VERTICAL；最后 setViewRoundCorner + time_line_1
     *  可见性 + text marginEnd。
     */
    private void layoutRightIconIfNeeded() {
        if (rightIcon == null) return;
        final boolean showTime = showTimeChronometerTemplate();
        if (showsRightIcon()) {
            ViewGroup.LayoutParams raw = rightIcon.getLayoutParams();
            if (raw instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
                lp.width = rightIconSize();
                lp.height = rightIconSize();
                if (showTime) {
                    int top = dimen("notification_right_icon_margin_top", dp(24));
                    Object tag = view.getTag();
                    if (tag != null && "base".equals(String.valueOf(tag))) {
                        top += dimen("miui_notification_content_margin_top", dp(16));
                    }
                    lp.topMargin = top;
                    lp.gravity = Gravity.END | Gravity.TOP;
                } else {
                    lp.topMargin = 0;
                    lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
                }
                rightIcon.setLayoutParams(lp);
            }
            rightIcon.setVisibility(View.VISIBLE);
        } else {
            rightIcon.setVisibility(View.GONE);
        }
        setViewRoundCorner(dimen("notification_right_icon_corner_radius", dp(12)), rightIcon);
        if (timeLine1 != null) timeLine1.setVisibility(showTime ? View.VISIBLE : View.GONE);
        if (showsRightIcon() && text != null) {
            setViewMarginEnd(showTime ? rightIconSize() + mainColumnRightMargin() : 0, text);
        }
    }

    /** Notification.showsTime()/showsChronometer() 是 @hide，编译期用反射调用。 */
    private static boolean showsTimeOrChronometer(Notification n) {
        if (n == null) return false;
        try {
            Object a = n.getClass().getMethod("showsTime").invoke(n);
            Object b = n.getClass().getMethod("showsChronometer").invoke(n);
            return (a instanceof Boolean && (Boolean) a) || (b instanceof Boolean && (Boolean) b);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 对应两个 wrapper 的 onContentUpdated：
     *  - BigText：title 可换行最多 3 行、big_text 最多 8 行、END ellipsize；
     *  - 文字颜色走 dark-bg 分支，但按本工程统一配色：
     *    标题 #e6ffffff、正文 #e6ffffff、时间 #b3ffffff、进度说明 #ccffffff。
     * 原生只在非 colorized 通知上覆盖这些颜色；colorized 通知由 binder 自己设置。
     */
    void onContentUpdated(boolean darkBackground) {
        if (messagingTemplate || mediaTemplate) {
            // framework messaging 模板：不走 MIUI 模板那套（id 都在 android 包里，find() 找不到）。
            // 走 AOSP NotificationTemplateViewWrapper / NotificationMessagingTemplateViewWrapper
            // 对 2025 messaging 模板的那套处理（android id 解析 / transformed types / image container）。
            applyMessagingWrapperUpdate();
            return;
        }
        if (bigTemplate) {
            if (title != null) {
                title.setSingleLine(false);
                title.setMaxLines(3);
                title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            }
            if (bigText != null) {
                bigText.setMaxLines(isTinyScreen() ? 5 : 8);
            }
        }
        applyDarkTextColors(darkBackground);
        if (inboxTemplate) applyInboxLineColors(darkBackground);
        applyMiuiRelativeTime();
        // 第4步补入：对应 MiuiNotificationBigTextViewWrapper.handleBigTextViews /
        // MiuiNotificationTemplateViewWrapper.handleTemplateViews 里其余布局分支。
        if (bigTemplate) {
            handleBigTextViews();
            // 原生 wrap() 在 handleBigTextViews 后给 mBigText post 一个 Runnable：布局后行数变了
            // 就再跑一次 handleBigTextViews（showTimeChronometer 依赖 getLineCount，布局前恒为 0）。
            if (bigText != null) {
                final int lineCountAtUpdate = bigText.getLineCount();
                bigText.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        try {
                            bigText.getViewTreeObserver().removeOnPreDrawListener(this);
                        } catch (Throwable ignored) {
                        }
                        if (bigText != null && bigText.getLineCount() != lineCountAtUpdate) {
                            handleBigTextViews();
                            return false; // 本轮不绘制，重新 layout 后下一帧用正确状态画
                        }
                        return true;
                    }
                });
            }
        } else {
            handleTemplateViews();
            // 同原生 wrap()：mText post → 行数变了再跑一次 handleTemplateViews（showTime 依赖
            // getLineCount，布局前恒为 0）。
            if (text != null) {
                final int lineCountAtUpdate = text.getLineCount();
                // 用 OnPreDraw（布局后、绘制前）而不是 post：post 已经画完一帧，会把
                // showTime 相关的 topMargin/gravity 改一次 → 头像「上跳一次」。
                text.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        try {
                            text.getViewTreeObserver().removeOnPreDrawListener(this);
                        } catch (Throwable ignored) {
                        }
                        if (text != null && text.getLineCount() != lineCountAtUpdate) {
                            handleTemplateViews();
                            return false; // 本轮不绘制，重新 layout 后下一帧用正确状态画
                        }
                        return true;
                    }
                });
            }
        }
    }

    /** 原 MiuiBaseNotifUtil.setViewRoundCorner：OutlineProvider roundRect + clipToOutline。 */
    static void setViewRoundCorner(final float radius, View view) {
        if (view == null) return;
        try {
            view.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
                }
            });
            view.setClipToOutline(true);
        } catch (Throwable ignored) {
        }
    }

    /** InboxStyle 模板的 inbox_text0..6 没被 applyDarkTextColors 覆盖（原生走 Miui.Notification.Text 浅色样式）。 */
    private void applyInboxLineColors(boolean darkBackground) {
        try {
            int cText = darkBackground ? 0xE6FFFFFF
                    : color("notification_secondary_text_color_light", Color.BLACK);
            for (int i = 0; i < 7; i++) {
                View v = find("inbox_text" + i);
                if (v instanceof TextView) ((TextView) v).setTextColor(cText);
            }
        } catch (Throwable t) {
            android.util.Log.w(TAG, "native inbox colors failed", t);
        }
    }

    /** framework messaging 模板：把所有 TextView 刷成白字（我们的深色卡片）。 */
    private void applyMessagingTextColors() {
        try {
            int c = color("notification_title_color_with_bg_dark", 0xe6ffffff);
            tintTextViews(view, c);
        } catch (Throwable t) {
            android.util.Log.w(TAG, "native messaging colors failed", t);
        }
    }

    // =====================================================================
    // NotificationTemplateViewWrapper / NotificationMessagingTemplateViewWrapper
    // 对 2025 messaging（tag "messaging"）模板的处理。id 都是 android.R.id.*，不能用 find()。
    // =====================================================================

    private static final int AID_RIGHT_ICON = 0x1020522;
    private static final int AID_LEFT_ICON = 0x10203f6;
    private static final int AID_TITLE = 0x1020016;
    private static final int AID_ALT_TITLE = 0x1020227;
    private static final int AID_TEXT = 0x10205c0;
    private static final int AID_TOP_LINE = 0x102048a;
    private static final int AID_MAIN_COLUMN = 0x102047b;
    private static final int AID_BUBBLE_BUTTON = 0x1020289;
    private static final int AID_ACTIONS_CONTAINER = 0x102020a;
    private static final int AID_SMART_REPLY = 0x102057a;
    private static final int AID_IMAGE_ICON_TAG = 0x7f0b0584;
    private static final int AID_ALIGN_END_TAG = 0x7f0b00ca;

    private View msgMessagingLinearLayout;
    private View msgImageMessageContainer;
    private View msgActionsContainer;
    private int msgMinHeightWithActions;
    private TextView msgTitle;
    private TextView msgAltTitle;
    private TextView msgText;
    private ImageView msgRightIcon;
    private ImageView msgLeftIcon;
    private View msgProgress;
    private View msgSmartReply;
    private View msgExpandButton;
    private View msgTitleInHeader;
    private View msgMediaActions;

    private void applyMessagingWrapperUpdate() {
        try {
            final android.graphics.drawable.Icon largeIcon = notification == null
                    ? null : notification.getLargeIcon();

            ImageView right = (ImageView) view.findViewById(AID_RIGHT_ICON);
            msgRightIcon = right;
            if (right != null) {
                right.setTag(AID_IMAGE_ICON_TAG, largeIcon);
                right.setTag(AID_ALIGN_END_TAG, Boolean.TRUE);
            }
            ImageView left = (ImageView) view.findViewById(AID_LEFT_ICON);
            msgLeftIcon = left;
            if (left != null) left.setTag(AID_IMAGE_ICON_TAG, largeIcon);

            TextView title = (TextView) view.findViewById(AID_TITLE);
            msgTitle = title;
            if (title != null) title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView text = (TextView) view.findViewById(AID_TEXT);
            msgText = text;
            if (text != null) {
                ViewGroup.LayoutParams lp = text.getLayoutParams();
                if (lp != null) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    text.setLayoutParams(lp);
                }
            }
            msgActionsContainer = view.findViewById(AID_ACTIONS_CONTAINER);
            msgMinHeightWithActions = MessagingMeasure.minHeightWithActions(view.getContext());
            msgAltTitle = (TextView) view.findViewById(AID_ALT_TITLE);
            msgProgress = view.findViewById(0x102000d);
            msgSmartReply = view.findViewById(AID_SMART_REPLY);
            msgExpandButton = view.findViewById(0x102032e);
            msgTitleInHeader = view.findViewById(0x102038d);
            if (mediaTemplate) {
                // NotificationMediaTemplateViewWrapper.onContentUpdated：mActions = 0x102041c
                msgMediaActions = view.findViewById(0x102041c);
            }
            if (messagingTemplate || mediaTemplate) {
                // app 图标外观不用 2025 模板那套（NotificationRowIconView 自带圆形底+padding+48dp），
                // 改成 MIUI 普通通知 app_icon 那套：38dp、无背景无圆角、start margin 15dp、
                // START|CENTER_VERTICAL 垂直居中（notification_template_part_app_icon）。
                applyMiuiAppIconLook();
            }
            // 原生折叠态展开按钮是半透明浅色胶囊；我们这边它渲染成黑色底。
            // 直接把 0x1020331（pill 的 LinearLayout）背景改成半透明白胶囊。
            View pill = view.findViewById(0x1020331);
            if (pill != null) {
                try {
                    float radius = view.getContext().getResources()
                            .getDimensionPixelSize(0x010502c3);
                    android.graphics.drawable.GradientDrawable gd =
                            new android.graphics.drawable.GradientDrawable();
                    gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
                    gd.setCornerRadius(radius);
                    gd.setColor(0x33FFFFFF);
                    pill.setBackground(gd);
                } catch (Throwable ignored) {
                }
            }

            // NotificationMessagingTemplateViewWrapper.onContentUpdated
            Object mll = callNoArg(view, "getMessagingLinearLayout");
            if (mll instanceof View) msgMessagingLinearLayout = (View) mll;
            Object imc = callNoArg(view, "getImageMessageContainer");
            if (imc instanceof View) msgImageMessageContainer = (View) imc;

            registerMessagingTransformedTypes();
            // 原生 NotificationHeaderViewWrapper.onContentUpdated 在 updateTransformedTypes()
            // 之后还会调 addRemainingTransformTypes(mView)：以已注册的 transformed views 的
            // 祖先为“含 transformed view”标记，再遍历补全其余带 id 的 view（time / app name 等）。
            helper.addRemainingTransformTypes(view);
            // 补 addRemaining 的漏：expanded 模板里 notification_top_line 先被按 id 注册后不再下钻，
            // 于是 time(0x10205e0) 没进 transformed views（contracted 因为 title 在 top line 内
            // 反而被下钻加到了）。两边都显式按同一个 id 注册 time，TextViewTransformState 就会
            // 像正文那样带着位置/大小插值移动（“消失→别处重现”改成直接移动）。
            View timeView = view.findViewById(0x10205e0);
            if (timeView != null) helper.addTransformedView(0x10205e0, timeView);
            // NotificationMessagingTemplateViewWrapper.updateTransformedTypes 的
            // CustomTransformation（mCustomTransformations.put(imageContainer.getId(), ...)）。
            if (msgImageMessageContainer != null) {
                registerCustomTransformation(msgImageMessageContainer.getId(),
                        new MessagingImageContainerTransformation());
            }

            applyMessagingTextColors();
        } catch (Throwable t) {
            android.util.Log.w(TAG, "messaging wrapper update failed", t);
        }
    }

    /**
     * AOSP NotificationHeaderViewWrapper.updateTransformedTypes +
     * NotificationTemplateViewWrapper.updateTransformedTypes +
     * NotificationMessagingTemplateViewWrapper.updateTransformedTypes。
     *
     * 我们 wrap() 里的 fromRoot() 只注册了 app 图标(0)和根 view；这里按原生的 type 编号
     * 重新注册，尤其 notification_messaging (0x1020483) 必须注册，createFrom 才会走
     * MessagingLayoutTransformState（否则气泡动画全是通用 TransformState）。
     */
    private void registerMessagingTransformedTypes() {
        if (helper == null) return;
        helper.mTransformedViews.clear();
        helper.mKeysTransformingToSimilar.clear();
        View icon = view.findViewById(0x1020006);
        if (icon != null) helper.addTransformedView(0, icon);
        if (msgExpandButton != null) helper.addTransformedView(6, msgExpandButton);
        if (msgTitle != null) {
            helper.addTransformedView(1, msgTitle);
        } else if (msgAltTitle != null && msgAltTitle.getVisibility() == View.VISIBLE) {
            helper.addTransformedView(1, msgAltTitle);
        }
        if (msgText != null) helper.addTransformedView(2, msgText);
        if (msgRightIcon != null) helper.addTransformedView(3, msgRightIcon);
        if (msgProgress != null) helper.addTransformedView(4, msgProgress);
        if (msgLeftIcon != null) helper.addViewTransformingToSimilar(msgLeftIcon);
        if (msgSmartReply != null) helper.addTransformedView(msgSmartReply);
        if (msgMessagingLinearLayout != null) helper.addTransformedView(msgMessagingLinearLayout);
        if (msgTitle == null && msgTitleInHeader != null) helper.addTransformedView(1, msgTitleInHeader);
        if (msgMediaActions != null) helper.addTransformedView(5, msgMediaActions);
    }

    private static Object callNoArg(Object o, String name) {
        try {
            Class<?> c = o.getClass();
            for (java.lang.reflect.Method m : c.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == 0) {
                    m.setAccessible(true);
                    return m.invoke(o);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** NotificationMessagingTemplateViewWrapper$1：ensureVisible 并返回 true（无 Hybrid 分支）。 */
    private static final class MessagingImageContainerTransformation
            extends ViewTransformationHelperLite.CustomTransformation {
        @Override
        public boolean transformTo(TransformState ownState,
                                   TransformableViewLite notification, float amount) {
            if (ownState != null) ownState.ensureVisible();
            return true;
        }

        @Override
        public boolean transformFrom(TransformState ownState,
                                     TransformableViewLite notification, float amount) {
            return transformTo(ownState, notification, amount);
        }
    }

    /** NotificationMessagingTemplateViewWrapper.getMinLayoutHeight()。 */
    int getMinLayoutHeight() {
        if (msgActionsContainer != null
                && msgActionsContainer.getVisibility() != View.GONE) {
            return msgMinHeightWithActions;
        }
        return 0;
    }

    /** NotificationMessagingTemplateViewWrapper.setRemoteInputVisible(z) → showHistoricMessages。 */
    void setRemoteInputVisible(boolean visible) {
        try {
            java.lang.reflect.Method m = view.getClass().getMethod(
                    "showHistoricMessages", boolean.class);
            m.setAccessible(true);
            m.invoke(view, visible);
        } catch (Throwable ignored) {
        }
    }

    /** NotificationMessagingTemplateViewWrapper.setAnimationsRunning(z)。 */
    void setAnimationsRunning(boolean running) {
        try {
            Object groups = callNoArg(view, "getMessagingGroups");
            if (!(groups instanceof java.util.List)) return;
            for (Object g : (java.util.List<?>) groups) {
                Object container = callNoArg(g, "getMessageContainer");
                if (!(container instanceof ViewGroup)) continue;
                ViewGroup vg = (ViewGroup) container;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View child = vg.getChildAt(i);
                    if (!child.getClass().getName().endsWith("MessagingImageMessage")) continue;
                    Object d = callNoArg(child, "getDrawable");
                    if (d instanceof android.graphics.drawable.AnimatedImageDrawable) {
                        if (running) {
                            ((android.graphics.drawable.AnimatedImageDrawable) d).start();
                        } else {
                            ((android.graphics.drawable.AnimatedImageDrawable) d).stop();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void tintTextViews(View v, int color) {
        if (v instanceof TextView) {
            ((TextView) v).setTextColor(color);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) tintTextViews(g.getChildAt(i), color);
        }
    }

    // =====================================================================
    // handleTemplateViews / handleBigTextViews 的 actions / 主列 margin / 标题正文 LayoutParams
    // =====================================================================

    /** 原 MiuiNotificationViewWrapper.getTextLineCount(TextView)：null -> 0。 */
    private static int getTextLineCount(TextView tv) {
        return tv != null ? tv.getLineCount() : 0;
    }

    /** 原 MiuiNotificationViewWrapper.getDimensionPixelSize 的资源别名。 */
    private int rightIconSize() {
        return dimen("notification_right_icon_fix_size", dp(38));
    }

    private int contentMarginEnd() {
        return dimen("miui_notification_content_margin_end", dp(15));
    }

    private int mainColumnRightMargin() {
        return dimen("notification_main_column_right_margin", dp(13));
    }

    /**
     * 原生 MiuiNotificationViewWrapper.showRightIcon() 依赖 NotificationEntry/Row/Injector 与
     * MiuiBaseNotifUtil.getNotificationTypeForIm；本工程沿用已验证的可见性代理：
     * 只有 right_icon 初始为 VISIBLE 时 layoutRightIconIfNeeded 才会去布局它。
     */
    private boolean showsRightIcon() {
        // 用 resolve 时记录的初始可见性（= build 阶段 handleLargeIcon 是否设置了 largeIcon），
        // 因为 layout 之后我们可能把 right_icon 设成 GONE。
        return rightIcon != null && rightIconVisibleInitially;
    }

    /** 原 handleTemplateViews 的 showProgressBar()：progress 是 ProgressBar 且 VISIBLE。 */
    private boolean showProgressBar() {
        return (progress instanceof ProgressBar) && progress.getVisibility() == View.VISIBLE;
    }

    /**
     * 搬 MiuiNotificationCompat.getMiuiAction(Notification) 的完整取值规则：
     *  1) extras["miui.contractedAction"] 是 Notification.Action → 用它；
     *  2) 否则 actions 非空且 extras["miui.showAction"] == true → 用 actions[0]；
     *  3) 否则 null。
     * 对应秒表/倒计时这类在折叠卡片右侧直接出现快捷动作的 MIUI 通知。
     */
    private static Notification.Action getMiuiAction(Notification n) {
        if (n == null || n.extras == null) return null;
        try {
            if (n.extras.containsKey("miui.contractedAction")) {
                Object p = n.extras.getParcelable("miui.contractedAction");
                if (p instanceof Notification.Action) return (Notification.Action) p;
            }
            Notification.Action[] actions = n.actions;
            if (actions == null || actions.length == 0
                    || !n.extras.getBoolean("miui.showAction", false)) return null;
            return actions[0];
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 原生 showMiuiAction() = miuiAction View != null
     *   && getMiuiAction(notification) != null
     *   && !MiuiConfigs.isTinyScreen(ctx,true)
     *   && row.getPublicLayout().getNotificationViewWrapper() != this。
     * tinyScreen 与 publicLayout 按用户指示暂搁置（当前平板非 tinyScreen，且无 publicLayout）；
     * 核心 miui.contractedAction / miui.showAction 判定已按原生搬入。
     */
    private boolean showMiuiAction() {
        if (miuiAction == null) return false;
        return getMiuiAction(notification) != null;
    }

    /**
     * 原 template wrapper 的 showTimeChronometer()：
     *   if (showMiuiAction() || showProgressBar()
     *       || (showRightIcon() && getTextLineCount(mText) < 2)) return false;
     *   return notification.showsTime() || notification.showsChronometer();
     */
    private boolean showTimeChronometerTemplate() {
        if (showMiuiAction() || showProgressBar()
                || (showsRightIcon() && getTextLineCount(text) < 2)) {
            return false;
        }
        return showsTimeOrChronometer(notification);
    }

    /**
     * 原 BigTextView wrapper 的 showTimeChronometer()：
     *   if (hasProgressbar(notification)) return false;
     *   if (showRightIcon() && lineCount(bigText) + lineCount(title) < 3) return false;
     *   return notification.showsTime() || notification.showsChronometer();
     * 这里 hasProgressbar(notification) 用 progress view 是否可见近似（MiuiBaseNotifUtil 未移植）。
     */
    /** MiuiBaseNotifUtil.hasProgressbar(notification) 的公开等价：extras progressMax !=0 或 indeterminate。 */
    private static boolean hasProgressbar(Notification n) {
        if (n == null || n.extras == null) return false;
        int max = n.extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        boolean indeterminate = n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
        return max != 0 || indeterminate;
    }

    /** MiuiConfigs.isTinyScreen 的近似：最小宽度 < 360dp。 */
    private boolean isTinyScreen() {
        try {
            return ctx.getResources().getConfiguration().smallestScreenWidthDp > 0
                    && ctx.getResources().getConfiguration().smallestScreenWidthDp < 360;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean showTimeChronometerBig() {
        if (hasProgressbar(notification)) return false;
        if (showsRightIcon() && getTextLineCount(bigText) + getTextLineCount(title) < 3) {
            return false;
        }
        return showsTimeOrChronometer(notification);
    }

    /** 原 MiuiNotificationViewWrapper.setViewMarginEnd(int, View)。 */
    private static void setViewMarginEnd(int marginEnd, View target) {
        if (target == null) return;
        ViewGroup.LayoutParams lp = target.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) lp).setMarginEnd(marginEnd);
            target.setLayoutParams(lp);
        }
    }

    /** 本工程目标 HyperOS 4 SystemUI 的 R.id.action0 = 0x7f0b0057（aapt2 dump resources）。 */
    private static final int SYSTEMUI_ACTION0_FALLBACK = 0x7f0b0057;

    /** 原生 R.id.action0；SystemUI 找不到时再查 android 包（com.android.internal.R.id.action0）。 */
    private int action0Id() {
        int id = ctx.getResources().getIdentifier("action0", "id", SYSTEMUI_PKG);
        if (id == 0) id = ctx.getResources().getIdentifier("action0", "id", "android");
        return id != 0 ? id : SYSTEMUI_ACTION0_FALLBACK;
    }

    private boolean hasAction0(View container) {
        int id = action0Id();
        return id != 0 && container.findViewById(id) != null;
    }

    /**
     * 本工程模板全部由 NotificationRowContentBinderInjectorImpl.handleActions 生成：
     * notifications.actions 存在时 actions_container/actions 已被 setViewVisibility(VISIBLE)，
     * 并为每个 action 添加 id=action0 的 TextView。这里在 findViewById(action0) 之外补一个
     * “actions 容器有子 view” 的等价比对，避免个别版本 id 解析失败导致 mShowActions 永不置位。
     */
    private boolean hasActionButtons() {
        if (actionsContainer == null) return false;
        if (hasAction0(actionsContainer)) return true;
        return actionsList instanceof ViewGroup && ((ViewGroup) actionsList).getChildCount() > 0;
    }

    /** 按钮行存在时确保 actions_container / actions 可见且 alpha=1（对抗 helper.setVisible(false) 的隐藏）。 */
    private void ensureActionsVisible() {
        if (actionsContainer == null || !(mShowActions || hasActionButtons())) return;
        actionsContainer.setAlpha(1.0f);
        if (actionsContainer.getVisibility() != View.VISIBLE) {
            actionsContainer.setVisibility(View.VISIBLE);
        }
        if (actionsList != null) {
            actionsList.setAlpha(1.0f);
            if (actionsList.getVisibility() != View.VISIBLE) {
                actionsList.setVisibility(View.VISIBLE);
            }
        }
    }

    /**
     * 原 handleTemplateViews / handleBigTextViews 末尾的 actions 判定：
     *   if (mActionsContainer != null && mActionsContainer.findViewById(R.id.action0) != null)
     *       mShowActions = true;
     * 前置的 `if (mRow.getInjector().miniBarVisible && mActionsContainer != null)
     * mActionsContainer.setVisibility(VISIBLE);` 用 mMiniBarVisible（Overlay 传入
     * canOpenInSmallWindow）实现。
     * 另外：builder 的 handleActions 已把 actions_container/actions 设为 VISIBLE；而 helper 的
     * setVisible(false) 会在折叠预测量阶段把它们设为 INVISIBLE+alpha0。这里在确实存在按钮时
     * 恢复 VISIBLE/alpha1（与 handleActions 的最终可见态一致），避免 helper 隐藏后不再恢复。
     */
    private void handleActionsState() {
        if (actionsContainer == null) return;
        if (mMiniBarVisible) {
            actionsContainer.setVisibility(View.VISIBLE);
        }
        if (hasActionButtons()) {
            mShowActions = true;
            ensureActionsVisible();
        }
    }

    /**
     * 按原生给 title/subText 设置 LinearLayout.LayoutParams：
     *   LinearLayout.LayoutParams pWeighted = new LinearLayout.LayoutParams(0, WRAP_CONTENT); weight=1f;
     *   LinearLayout.LayoutParams pWrap = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
     *   if (showTimeChronometer()) title<-pWeighted;
     *   else if (hasProgressBar) { title<-pWrap; subText<-pWeighted; }
     *   else title<-pWrap;
     * 原生不检查 parent 类型；本工程只在 parent 是 LinearLayout 时应用，避免非 LinearLayout
     * 模板（如普通/inbox 等）在 layout 时 ClassCastException。
     */
    private void applyTitleTextLayoutParams(boolean showTimeChronometer, boolean hasProgressBar) {
        LinearLayout.LayoutParams weighted = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT);
        weighted.weight = 1.0f;
        LinearLayout.LayoutParams wrap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (showTimeChronometer) {
            applyTitleLayoutParams(title, weighted);
        } else if (hasProgressBar) {
            applyTitleLayoutParams(title, wrap);
            applyTitleLayoutParams(subText, weighted);
        } else {
            applyTitleLayoutParams(title, wrap);
        }
    }

    private static void applyTitleLayoutParams(TextView tv, LinearLayout.LayoutParams lp) {
        if (tv == null) return;
        if (!(tv.getParent() instanceof LinearLayout)) return;
        tv.setLayoutParams(lp);
    }

    private void handleTemplateViews() {
        final boolean showTime = showTimeChronometerTemplate();

        // ---- mainColumn 的 marginEnd（原 handleTemplateViews 前三个分支） ----
        if (showMiuiAction()) {
            int unspecified = View.MeasureSpec.makeMeasureSpec(1073741823, View.MeasureSpec.AT_MOST);
            miuiAction.measure(unspecified, unspecified);
            setViewMarginEnd(contentMarginEnd() + miuiAction.getMeasuredWidth() + mainColumnRightMargin(),
                    mainColumn);
        } else if (!showsRightIcon() || showTime) {
            setViewMarginEnd(contentMarginEnd(), mainColumn);
        } else {
            setViewMarginEnd(rightIconSize() + contentMarginEnd() + mainColumnRightMargin(), mainColumn);
        }

        // ---- right_icon 布局（width/height/topMargin/gravity/圆角/time_line_1/text marginEnd） ----
        layoutRightIconIfNeeded();

        // ---- miui_action 可见性 ----
        if (miuiAction != null) {
            miuiAction.setVisibility(showMiuiAction() ? View.VISIBLE : View.GONE);
        }
        // ---- time_line_1 可见性 ----
        if (timeLine1 != null) {
            timeLine1.setVisibility(showTime ? View.VISIBLE : View.GONE);
        }
        // ---- title / text_line_1 LayoutParams ----
        applyTitleTextLayoutParams(showTime, showProgressBar());
        // ---- actions ----
        // 原生 TemplateViewWrapper 只在 mView.getTag()=="big"（miui_notification_template_material_big_base）
        // 时处理 actions；但 base 模板没有 actions_container（此处为 null），因此直接以
        // “解析到 actions_container” 为条件即可覆盖 big tag 缺失/大小写/版本差异，且不会误伤 base。
        if (actionsContainer != null) {
            handleActionsState();
        }
    }

    private void handleBigTextViews() {
        final boolean showTime = showTimeChronometerBig();
        if (showsRightIcon() && !showTime) {
            setViewMarginEnd(rightIconSize() + mainColumnRightMargin() + contentMarginEnd(), mainColumn);
        } else {
            setViewMarginEnd(contentMarginEnd(), mainColumn);
        }
        layoutBigTextRightIcon(showTime);
        if (timeLine1 != null) {
            timeLine1.setVisibility(showTime ? View.VISIBLE : View.GONE);
        }
        applyTitleTextLayoutParams(showTime, hasProgressbar(notification));
        if (showsRightIcon()) {
            setViewMarginEnd(showTime ? rightIconSize() + mainColumnRightMargin() : 0, bigText);
        }
        handleActionsState();
    }

    /**
     * 复刻 MiuiNotificationBigTextViewWrapper.handleBigTextViews 的 right_icon 布局分支
     * （smali 96-340）：width/height = mRightIconSize；按行数走三套 topMargin/gravity；
     * 末尾统一 setViewRoundCorner(notification_right_icon_corner_radius, rightIcon)。
     */
    private void layoutBigTextRightIcon(boolean showTime) {
        if (rightIcon == null) return;
        if (showsRightIcon()) {
            ViewGroup.LayoutParams raw = rightIcon.getLayoutParams();
            if (raw instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
                lp.width = rightIconSize();
                lp.height = rightIconSize();
                int lineSum = getTextLineCount(title) + getTextLineCount(bigText);
                if (lineSum < 3) {
                    lp.topMargin = 0;
                    lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
                } else if (getTextLineCount(bigText) <= 1) {
                    int top = dimen("miui_notification_content_margin_top", dp(16));
                    if (showTime) top += dimen("notification_right_icon_margin_top", dp(24));
                    lp.topMargin = top;
                    lp.gravity = Gravity.END | Gravity.TOP;
                } else {
                    int top = dimen("miui_notification_content_margin_top", dp(16));
                    View line1 = find("line1");
                    if (line1 != null && line1.getVisibility() != View.GONE) {
                        int h = line1.getHeight();
                        if (h <= 0) h = line1.getMeasuredHeight();
                        if (h <= 0) {
                            int w = line1.getWidth();
                            if (w <= 0 && line1.getParent() instanceof View) {
                                w = ((View) line1.getParent()).getWidth();
                            }
                            if (w > 0) {
                                line1.measure(View.MeasureSpec.makeMeasureSpec(w,
                                                View.MeasureSpec.AT_MOST),
                                        View.MeasureSpec.makeMeasureSpec(0,
                                                View.MeasureSpec.UNSPECIFIED));
                                h = line1.getMeasuredHeight();
                            }
                        }
                        top += h;
                    }
                    if (bigText != null && bigText.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                        top += ((ViewGroup.MarginLayoutParams) bigText.getLayoutParams()).topMargin;
                    }
                    top += Math.round(ctx.getResources().getDisplayMetrics().density); // convertDpToPx(1f)
                    lp.topMargin = top;
                    lp.gravity = Gravity.END | Gravity.TOP;
                }
                rightIcon.setLayoutParams(lp);
                rightIcon.setVisibility(View.VISIBLE);
            }
        } else {
            rightIcon.setVisibility(View.GONE);
        }
        setViewRoundCorner(dimen("notification_right_icon_corner_radius", dp(12)), rightIcon);
    }

    void applyDarkTextColors(boolean darkBackground) {
        try {
            Notification n = notification;
            boolean colorized = n != null && n.color != 0 && isColorized(n);
            if (colorized) return;
            int cTitle = darkBackground ? color("notification_title_color_with_bg_dark", 0xe6ffffff)
                    : color("notification_primary_text_color_light", Color.BLACK);
            int cText = darkBackground ? 0xE6FFFFFF
                    : color("notification_secondary_text_color_light", Color.BLACK);
            int cTime = darkBackground ? 0xB3FFFFFF
                    : color("notification_time_color", Color.BLACK);
            int cProgress = darkBackground ? 0xCCFFFFFF : cText;
            if (title != null) title.setTextColor(cTitle);
            if (text != null) text.setTextColor(cText);
            if (bigText != null) bigText.setTextColor(cText);
            if (subText != null) subText.setTextColor(
                    hasProgressbar(notification) ? cProgress : cTime);
            if (time != null) time.setTextColor(cTime);
            if (miuiAction instanceof TextView) {
                applyDarkCardActionStyle((TextView) miuiAction);
            }
            if (hasActions && actionsContainer != null) {
                View actions = find("actions");
                if (actions instanceof ViewGroup) {
                    ViewGroup g = (ViewGroup) actions;
                    for (int i = 0; i < g.getChildCount(); i++) {
                        View child = g.getChildAt(i);
                        if (child instanceof TextView) {
                            applyDarkCardActionStyle((TextView) child);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            android.util.Log.w(TAG, "native wrapper colors failed", t);
        }
    }

    /**
     * 原生 action 按钮的背景和文字会跟随系统日/夜资源；模块卡片固定为深色柔光玻璃，
     * 日间直接沿用原生资源会得到深色底、深色字。保留原生背景形状和 padding，只把颜色
     * 固定为原生夜间值。
     */
    private static void applyDarkCardActionStyle(TextView action) {
        if (action == null) return;
        int left = action.getPaddingLeft();
        int top = action.getPaddingTop();
        int right = action.getPaddingRight();
        int bottom = action.getPaddingBottom();
        try {
            Context context = action.getContext();
            Configuration config = new Configuration(
                    context.getResources().getConfiguration());
            config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                    | Configuration.UI_MODE_NIGHT_YES;
            Context night = context.createConfigurationContext(config);
            Resources resources = night.getResources();
            int textId = resources.getIdentifier(
                    "notification_action_text_color", "color", SYSTEMUI_PKG);
            action.setTextColor(textId != 0
                    ? resources.getColor(textId, night.getTheme())
                    : DARK_CARD_ACTION_TEXT);
            int bgId = resources.getIdentifier(
                    "notification_action_bg", "drawable", SYSTEMUI_PKG);
            Drawable bg = bgId != 0
                    ? resources.getDrawable(bgId, night.getTheme()) : null;
            if (bg == null) {
                GradientDrawable fallback = new GradientDrawable();
                fallback.setColor(DARK_CARD_ACTION_BG);
                fallback.setCornerRadius(
                        action.getResources().getDisplayMetrics().density * 20f);
                bg = fallback;
            }
            action.setBackground(bg);
            action.setPadding(left, top, right, bottom);
            android.util.Log.i(TAG, "dark action style id=" + action.getId()
                    + " bg=" + bg.getClass().getSimpleName()
                    + " padding=" + left + "," + top + "," + right + "," + bottom);
        } catch (Throwable t) {
            android.util.Log.w(TAG, "dark action style failed", t);
            action.setTextColor(DARK_CARD_ACTION_TEXT);
        }
    }

    /** Notification.isColorized() 是 @hide；照原生判断它，编译期用反射。 */
    private static boolean isColorized(Notification n) {
        try {
            Method m = n.getClass().getMethod("isColorized");
            Object r = m.invoke(n);
            return r instanceof Boolean && (Boolean) r;
        } catch (Throwable t) {
            return false;
        }
    }

    /** setDateTimeViewMiuiNotifStyle：原生把 mShowMiuiRelativeTime 置 true 并调用 update()。 */
    private void applyMiuiRelativeTime() {
        if (time == null) return;
        try {
            Field f = time.getClass().getDeclaredField("mShowMiuiRelativeTime");
            f.setAccessible(true);
            f.setBoolean(time, true);
            Method m = time.getClass().getDeclaredMethod("update");
            m.setAccessible(true);
            m.invoke(time);
        } catch (Throwable ignored) {
        }
    }

    static View findFirst(View root, String... ids) {
        try {
            Context c = root.getContext();
            for (String name : ids) {
                int id = c.getResources().getIdentifier(name, "id", SYSTEMUI_PKG);
                if (id != 0) {
                    View v = root.findViewById(id);
                    if (v != null) return v;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}

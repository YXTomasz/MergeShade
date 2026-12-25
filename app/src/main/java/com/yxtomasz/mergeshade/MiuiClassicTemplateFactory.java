package com.yxtomasz.mergeshade;

import android.app.Notification;
import android.content.Context;
import android.os.Parcel;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.RemoteViews;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 小米「经典样式」通知模板：不是 Android Notification.Builder 的模板，
 * 而是 SystemUI 里的 NotificationRowContentBinderInjectorImpl 用 miui_notification_template_material_* 布局构建的。
 *
 * 原生注入点：NotificationHeaderViewWrapperInjector.sNotificationRowContentBinderInjector = this;
 * 所以可以反射拿那个现成实例，直接调它的 buildBaseContent / buildBigTextContent / buildBigBaseContent。
 */
final class MiuiClassicTemplateFactory {
    private static final String TAG = MergeShadeModule.TAG;
    private static final String SYSTEMUI_PKG = "com.android.systemui";
    private static Object sInjector;
    private static Context sSystemUiContext;
    /** Standard classic template: the RemoteViews last applied to each content view. */
    private static final java.util.Map<View, RemoteViews> sBuiltRemoteViews
            = new java.util.WeakHashMap<>();

    private MiuiClassicTemplateFactory() {
    }

    /**
     * build*Content 是 SystemUI 的方法：它用 SystemUI 的 R 取资源，并直接拿 Context 的
     * ApplicationInfo / Resources / PackageManager。插件 Context 解析不了这些资源 ID，
     * 所以必须用 SystemUI 自己的包上下文去调用（同一进程内，无需跨进程）。
     */
    private static Context systemUiContext(Context pluginCtx) {
        if (sSystemUiContext != null) return sSystemUiContext;
        try {
            Context c = pluginCtx.createPackageContext(SYSTEMUI_PKG,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            sSystemUiContext = c;
        } catch (Throwable t) {
            Log.w(TAG, "miui classic sysui context failed", t);
        }
        return sSystemUiContext;
    }

    private static Class<?> loadClass(Context sysui, String name) throws Throwable {
        Throwable last = null;
        ClassLoader[] loaders = new ClassLoader[]{
                sysui == null ? null : sysui.getClassLoader(),
                MergeShadeModule.class.getClassLoader(),
                MiuiClassicTemplateFactory.class.getClassLoader(),
                MiuiClassicTemplateFactory.tryPluginLoader()
        };
        for (ClassLoader cl : loaders) {
            if (cl == null) continue;
            try {
                Class<?> c = Class.forName(name, false, cl);
                return c;
            } catch (Throwable t) {
                last = t;
            }
        }
        throw last != null ? last : new ClassNotFoundException(name);
    }

    private static ClassLoader tryPluginLoader() {
        try {
            java.lang.reflect.Method m = MergeShadeModule.class.getDeclaredMethod("pluginLoader");
            m.setAccessible(true);
            Object r = m.invoke(null);
            return r instanceof ClassLoader ? (ClassLoader) r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object injector() {
        if (sInjector != null) return sInjector;
        try {
            Class<?> c = loadClass(sSystemUiContext,
                    "com.android.systemui.statusbar.notification.row.wrapper.NotificationHeaderViewWrapperInjector");
            Field f = c.getDeclaredField("sNotificationRowContentBinderInjector");
            f.setAccessible(true);
            sInjector = f.get(null);
        } catch (Throwable t) {
            Log.w(TAG, "miui classic injector get failed", t);
        }
        return sInjector;
    }

    /** big=false → buildBaseContent；big=true → 有 android.bigText 用 buildBigTextContent，否则 buildBigBaseContent。 */
    static View build(Context ctx, DataStore.Item item, boolean big) {
        if (ctx == null || item == null || item.sbn == null) return null;
        try {
            Context sysui = systemUiContext(ctx);
            if (sysui == null) return null;
            Object inj = injector();
            if (inj == null) return null;
            Notification n = item.sbn.getNotification();
            if (n == null) return null;
            if (n.when == 0L) {
                // USB/系统常驻通知的 when 为 0；MIUI binder 会把这个 0 直接 setTime，
                // MiuiDateTimeView 就会显示 1970/1/1。用通知实际入队时间补齐，不改原 Notification。
                long t = item.sbn.getPostTime();
                if (t <= 0L) t = System.currentTimeMillis();
                Notification copy = n;
                try {
                    Parcel p = Parcel.obtain();
                    n.writeToParcel(p, 0);
                    p.setDataPosition(0);
                    copy = Notification.CREATOR.createFromParcel(p);
                    p.recycle();
                    copy.when = t;
                    n = copy;
                } catch (Throwable ignored) {
                }
            }
            String tpl = item.template;
            if (tpl == null && n.extras != null) {
                tpl = n.extras.getString("android.template");
            }
            boolean inbox = tpl != null && tpl.contains("InboxStyle");
            boolean messaging = tpl != null && tpl.contains("MessagingStyle");
            // MessagingStyle：MIUI 没有经典模板分支（showMiuiStyle 的 style 白名单只有
            // BigPicture/BigText/Inbox/Call/null），原生走 Notification.Builder 的
            // createContentView/createBigContentView（framework 的 2025 messaging 模板）。
            if (messaging) {
                return buildMessagingView(sysui, n, big, item);
            }
            // MediaStyle：同样不在 MIUI 经典模板白名单里 → framework 的 2025 media 模板
            // （notification_2025_template_collapsed_media / expanded_media，根是
            //  com.android.internal.widget.MediaNotificationView，tag "media" / "bigMediaNarrow"）。
            // 只在“媒体控件样式=系统模板”时 useNativeTemplateCard 才会放行到这里。
        boolean media = (tpl != null && tpl.contains("MediaStyle")) || item.isMedia;
        if (media) {
            return buildMessagingView(sysui, n, big, item);
        }
        // 可回复通知复用原生 miui_action 右侧按钮（与小米商店更新通知的快捷动作同一入口）。
        if (!big) n = withReplyRightAction(n);
        boolean bigPicture = tpl != null && tpl.contains("BigPictureStyle");
        if (bigPicture && big) {
            try {
                View pictureView = buildBigPictureView(sysui, inj, n, item);
                if (pictureView != null) return pictureView;
            } catch (Throwable t) {
                Log.w(TAG, "miui classic big picture build failed pkg=" + item.pkg, t);
            }
            Log.w(TAG, "miui classic big picture build null pkg=" + item.pkg
                    + "; fallback bigBase");
        }
        // InboxStyle：expanded 用 miui_notification_template_material_inbox（原生
            // NotificationRowContentBinderImpl$Companion 里内联构建，没有单独公开方法，这里
            // 按同一 smali 序列用反射重建）。contracted 仍是 buildBaseContent。
            if (big && inbox) {
                View inboxView = buildInboxView(sysui, inj, n, item);
                if (inboxView != null) return inboxView;
                Log.w(TAG, "miui classic inbox build failed pkg=" + item.pkg + "; fallback bigBase");
            }
            String method = "buildBaseContent";
            if (big) {
                CharSequence bt = n.extras == null ? null : n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
                method = (bt != null && bt.length() > 0) ? "buildBigTextContent" : "buildBigBaseContent";
            }
            Method m = inj.getClass().getMethod(method, Notification.class, Context.class);
            Object rv = m.invoke(inj, n, sysui);
            if (!(rv instanceof RemoteViews)) {
                Log.w(TAG, "miui classic rv type=" + (rv == null ? null : rv.getClass().getName()));
                return null;
            }
            FrameLayout parent = new FrameLayout(sysui);
            View v = ((RemoteViews) rv).apply(sysui, parent);
            sBuiltRemoteViews.put(v, (RemoteViews) rv);
            return v;
        } catch (Throwable t) {
            Log.w(TAG, "miui classic build failed pkg=" + item.pkg + " big=" + big, t);
        return null;
    }
}

    /**
     * 原生 NotificationRowContentBinderImpl.canReapplyRemoteView + applyRemoteView 的轻量对应：
     * 同样 package、同样 layoutId、且新 RemoteViews 未禁用 reapply 时，直接 reapply 旧 content view。
     */
    static boolean reapplyBuilt(View oldView, View newView) {
        if (oldView == null || newView == null || oldView == newView) return false;
        RemoteViews oldRv = sBuiltRemoteViews.get(oldView);
        RemoteViews newRv = sBuiltRemoteViews.get(newView);
        if (oldRv == null || newRv == null) return false;
        try {
            Object oldPkg = RemoteViews.class.getMethod("getPackage").invoke(oldRv);
            Object newPkg = RemoteViews.class.getMethod("getPackage").invoke(newRv);
            if (!java.util.Objects.equals(oldPkg, newPkg)) return false;
            Object oldLayout = RemoteViews.class.getMethod("getLayoutId").invoke(oldRv);
            Object newLayout = RemoteViews.class.getMethod("getLayoutId").invoke(newRv);
            if (!java.util.Objects.equals(oldLayout, newLayout)) return false;
            Object noReapply = RemoteViews.class.getMethod("hasFlags", int.class)
                    .invoke(newRv, 1);
            if (Boolean.TRUE.equals(noReapply)) return false;
            Context sysui = systemUiContext(oldView.getContext());
            if (sysui == null) return false;
            newRv.reapply(sysui, oldView);
            sBuiltRemoteViews.put(oldView, newRv);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "miui classic reapply failed", t);
            return false;
        }
    }

    /** 可回复通知的展示副本：把第一个自由输入回复 action 设成原生右侧 miui_action 的来源。 */
    static Notification displayNotification(DataStore.Item item) {
        if (item == null || item.sbn == null) return null;
        return withReplyRightAction(item.sbn.getNotification());
    }

    static boolean hasFreeFormReply(DataStore.Item item) {
        if (item == null || item.sbn == null) return false;
        return findFreeFormReplyAction(item.sbn.getNotification()) != null;
    }

    private static Notification.Action findFreeFormReplyAction(Notification n) {
        if (n == null || n.actions == null) return null;
        for (Notification.Action action : n.actions) {
            if (action == null) continue;
            try {
                android.app.RemoteInput[] inputs = action.getRemoteInputs();
                if (inputs == null) continue;
                for (android.app.RemoteInput input : inputs) {
                    if (input != null && input.getAllowFreeFormInput()) return action;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Notification withReplyRightAction(Notification n) {
        if (n == null) return null;
        Notification.Action reply = findFreeFormReplyAction(n);
        if (reply == null) return n;
        try {
            Notification copy = copyNotification(n);
            if (copy == null) return n;
            android.os.Bundle extras = copy.extras == null
                    ? new android.os.Bundle() : new android.os.Bundle(copy.extras);
            extras.putParcelable("miui.contractedAction", reply);
            copy.extras = extras;
            return copy;
        } catch (Throwable t) {
            Log.w(TAG, "reply right action display copy failed", t);
            return n;
        }
    }

    private static Notification copyNotification(Notification n) {
        Parcel parcel = Parcel.obtain();
        try {
            n.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            return Notification.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

// ------------------------------------------------------------------ BigPicture 模板

    /**
    * 复刻 NotificationRowContentBinderImpl$Companion 的 BigPictureStyle 分支：
    * BuilderRemoteViews(appInfo, miui_notification_template_material_big_picture)
    * -> resetStandardTemplateWithActions -> handleProgressBar
    * -> [无进度] handleChronometerAndTime -> handleBigContentTitle -> handleText
    * -> summaryText -> setImageViewIcon -> pictureContentDescription
    * -> handleActions -> handleAppIconInternal -> handleBackground。
    */
    private static View buildBigPictureView(Context sysui, Object inj, Notification n,
    DataStore.Item item) throws Throwable {
        Notification.Builder builder = Notification.Builder.recoverBuilder(sysui, n);
        Notification.Style style = builder.getStyle();
        if (!(style instanceof Notification.BigPictureStyle)) return null;
        android.graphics.drawable.Icon picture = null;
        try {
            Object value = style.getClass().getMethod("getBigPicture").invoke(style);
            if (value instanceof android.graphics.drawable.Icon) {
                picture = (android.graphics.drawable.Icon) value;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        if (picture == null && item.bigPicture == null) return null;

        ClassLoader cl = sysui.getClassLoader();
        Class<?> impl = Class.forName(
        "com.android.systemui.statusbar.notification.row.NotificationRowContentBinderInjectorImpl",
        false, cl);
        Class<?> brvCls = Class.forName(
        "com.android.systemui.statusbar.notification.row.NotificationRowContentBinderInjectorImpl$BuilderRemoteViews",
        false, cl);
        int layoutId = sysui.getResources().getIdentifier(
        "miui_notification_template_material_big_picture", "layout", "com.android.systemui");
        if (layoutId == 0) return null;
        java.lang.reflect.Constructor<?> ctor =
        brvCls.getDeclaredConstructor(android.content.pm.ApplicationInfo.class, int.class);
        ctor.setAccessible(true);
        Object brv = ctor.newInstance(sysui.getApplicationInfo(), layoutId);
        if (!(brv instanceof RemoteViews)) return null;
        RemoteViews rv = (RemoteViews) brv;

        callStatic(impl, "resetStandardTemplateWithActions", new Class<?>[]{brvCls}, brv);
        Object hp = callStatic(impl, "handleProgressBar",
        new Class<?>[]{Notification.class, brvCls}, n, brv);
        boolean hasProgress = Boolean.TRUE.equals(hp);
        if (!hasProgress) {
            callStatic(impl, "handleChronometerAndTime",
            new Class<?>[]{brvCls, Notification.class, Context.class}, brv, n, sysui);
        }
        callStatic(impl, "handleBigContentTitle",
        new Class<?>[]{brvCls, Notification.class, boolean.class, Context.class},
        brv, n, hasProgress, sysui);
        callStatic(impl, "handleText",
        new Class<?>[]{brvCls, Notification.class, boolean.class, Context.class},
        brv, n, hasProgress, sysui);

        if (n.extras != null && n.extras.containsKey("android.summaryText")) {
            CharSequence summary = n.extras.getCharSequence("android.summaryText");
            try {
                Object span = callStatic(impl, "processTextSpans",
                new Class<?>[]{Context.class, CharSequence.class}, sysui, summary);
                if (span instanceof CharSequence) summary = (CharSequence) span;
            } catch (Throwable ignored) {
            }
            int textId = sysui.getResources().getIdentifier("text", "id", "com.android.systemui");
            if (textId != 0 && summary != null) {
                rv.setTextViewText(textId, summary);
                rv.setViewVisibility(textId, View.VISIBLE);
            }
        }

        int pictureId = sysui.getResources().getIdentifier(
        "big_picture", "id", "com.android.systemui");
        if (pictureId == 0) return null;
        if (picture != null) {
            rv.setImageViewIcon(pictureId, picture);
        } else {
            rv.setImageViewBitmap(pictureId, item.bigPicture);
        }
        if (n.extras != null) {
            CharSequence desc = n.extras.getCharSequence("android.pictureContentDescription");
            if (desc != null && !android.text.TextUtils.isEmpty(desc)) {
                rv.setContentDescription(pictureId, desc);
            }
        }

        callStatic(impl, "handleActions",
        new Class<?>[]{brvCls, Notification.class, Context.class}, brv, n, sysui);
        Method appIcon = inj.getClass().getMethod("handleAppIconInternal",
        RemoteViews.class, Notification.class, Context.class, boolean.class);
        appIcon.setAccessible(true);
        appIcon.invoke(inj, rv, n, sysui, true);
        callStatic(impl, "handleBackground",
        new Class<?>[]{Notification.class, brvCls}, n, brv);

        FrameLayout parent = new FrameLayout(sysui);
        View v = rv.apply(sysui, parent);
        Log.i(TAG, "miui classic bigpicture built pkg=" + item.pkg);
        return v;
    }

// ------------------------------------------------------------------ Inbox 模板

    private static Object callStatic(Class<?> cls, String name, Class<?>[] types, Object... args)
            throws Throwable {
        Method m = cls.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(null, args);
    }

    /**
     * 复刻 NotificationRowContentBinderImpl$Companion.access$beginInflationAsync 的 InboxStyle 分支。
     * 全过程与原生一致：
     *  BuilderRemoteViews(appInfo, miui_notification_template_material_inbox)
     *  → resetStandardTemplateWithActions → handleProgressBar → [无进度] handleChronometerAndTime
     *  → handleBigContentTitle → 隐藏 inbox_text0..6 → 填 lines → handleActions
     *  → handleAppIconInternal → handleBackground。
     */
    private static View buildInboxView(Context sysui, Object inj, Notification n,
                                       DataStore.Item item) throws Throwable {
        if (n.extras == null) return null;
        CharSequence[] lines = n.extras.getCharSequenceArray("android.textLines");
        if (lines == null || lines.length == 0) return null;
        ClassLoader cl = sysui.getClassLoader();
        Class<?> impl = Class.forName(
                "com.android.systemui.statusbar.notification.row.NotificationRowContentBinderInjectorImpl",
                false, cl);
        Class<?> brvCls = Class.forName(
                "com.android.systemui.statusbar.notification.row.NotificationRowContentBinderInjectorImpl$BuilderRemoteViews",
                false, cl);
        int layoutId = sysui.getResources().getIdentifier(
                "miui_notification_template_material_inbox", "layout", "com.android.systemui");
        if (layoutId == 0) return null;
        java.lang.reflect.Constructor<?> ctor =
                brvCls.getDeclaredConstructor(android.content.pm.ApplicationInfo.class, int.class);
        ctor.setAccessible(true);
        Object brv = ctor.newInstance(sysui.getApplicationInfo(), layoutId);
        if (!(brv instanceof RemoteViews)) return null;

        callStatic(impl, "resetStandardTemplateWithActions", new Class<?>[]{brvCls}, brv);
        Object hp = callStatic(impl, "handleProgressBar",
                new Class<?>[]{Notification.class, brvCls}, n, brv);
        boolean hasProgress = Boolean.TRUE.equals(hp);
        if (!hasProgress) {
            callStatic(impl, "handleChronometerAndTime",
                    new Class<?>[]{brvCls, Notification.class, Context.class}, brv, n, sysui);
        }
        callStatic(impl, "handleBigContentTitle",
                new Class<?>[]{brvCls, Notification.class, boolean.class, Context.class},
                brv, n, hasProgress, sysui);

        int[] ids = new int[7];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = sysui.getResources().getIdentifier("inbox_text" + i, "id", "com.android.systemui");
        }
        RemoteViews rv = (RemoteViews) brv;
        for (int id : ids) if (id != 0) rv.setViewVisibility(id, android.view.View.GONE);
        int maxLines = (n.actions != null && n.actions.length > 0) ? 6 : 7;
        for (int i = 0; i < lines.length && i < maxLines; i++) {
            CharSequence line = lines[i];
            if (line == null || line.length() == 0 || ids[i] == 0) continue;
            rv.setViewVisibility(ids[i], android.view.View.VISIBLE);
            try {
                Object span = callStatic(impl, "processTextSpans",
                        new Class<?>[]{Context.class, CharSequence.class}, sysui, line);
                if (span instanceof CharSequence) line = (CharSequence) span;
            } catch (Throwable ignored) {
            }
            rv.setTextViewText(ids[i], line);
        }
        callStatic(impl, "handleActions",
                new Class<?>[]{brvCls, Notification.class, Context.class}, brv, n, sysui);
        Method appIcon = inj.getClass().getMethod("handleAppIconInternal",
                RemoteViews.class, Notification.class, Context.class, boolean.class);
        appIcon.setAccessible(true);
        appIcon.invoke(inj, rv, n, sysui, true);
        callStatic(impl, "handleBackground",
                new Class<?>[]{Notification.class, brvCls}, n, brv);
        FrameLayout parent = new FrameLayout(sysui);
        View v = rv.apply(sysui, parent);
        Log.i(TAG, "miui classic inbox built pkg=" + item.pkg + " lines=" + lines.length);
        return v;
    }

    // ------------------------------------------------------------------ Messaging 模板

    private static View buildMessagingView(Context sysui, Notification n, boolean big,
                                           DataStore.Item item) throws Throwable {
        Notification.Builder b = Notification.Builder.recoverBuilder(sysui, n);
        RemoteViews rv = big ? b.createBigContentView() : b.createContentView();
        if (rv == null && big) rv = b.createContentView();
        if (rv == null) {
            Log.w(TAG, "miui messaging rv null pkg=" + item.pkg + " big=" + big);
            return null;
        }
        FrameLayout parent = new FrameLayout(sysui);
        View v = rv.apply(sysui, parent);
        suppressFrameworkMessagingAnimations(v);
        Log.i(TAG, "miui messaging view built pkg=" + item.pkg + " big=" + big
                + " root=" + (v == null ? null : v.getClass().getName()));
        return v;
    }

    /**
     * framework 的 MessagingLayout/MessagingGroup 有一套“新消息淡入+上浮”的 onPreDraw 动画：
     * MessagingLayout.mAddedGroups / MessagingGroup.mAddedMessages 非空时，在下一帧对新增的
     * group / message 做 fadeIn + startLocalTranslationFrom。
     *
     * 我们每次列表 rebuild 都会重新 inflate 整棵 messaging 模板（原生只 rebind 同一棵 row，
     * 不会重跑到这个动画）→ 重建后所有消息都被当作“新增”，于是列表里补位动画结束后，
     * 只有正文又原地淡入+上浮了一次。这里把这两个“新增”列表清掉，抑制这次误触发的动画。
     */
    private static void suppressFrameworkMessagingAnimations(View root) {
        if (root == null) return;
        try {
            clearListField(root, "mAddedGroups");
            Object groups = root.getClass().getMethod("getMessagingGroups").invoke(root);
            if (groups instanceof java.util.List) {
                for (Object g : (java.util.List<?>) groups) {
                    clearListField(g, "mAddedMessages");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void clearListField(Object o, String name) {
        try {
            java.lang.reflect.Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            Object list = f.get(o);
            if (list instanceof java.util.List) ((java.util.List<?>) list).clear();
        } catch (Throwable ignored) {
        }
    }
}

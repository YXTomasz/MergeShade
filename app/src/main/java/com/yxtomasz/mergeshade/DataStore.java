package com.yxtomasz.mergeshade;

import android.app.Notification;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 通知数据源：通过 SystemUI 进程里已经注册的系统通知监听器（MiuiNotificationListener）
 * 直接读取活跃通知，并在原地执行点击 / 清除操作。
 */
final class DataStore {
    private static final String TAG = MergeShadeModule.TAG;

    // ---- 通知 extras 键（用字符串常量避免 compileSdk 里 @SystemApi 隐藏常量不可见的问题） ----
    private static final String EXTRA_TEMPLATE = "android.template";
    private static final String EXTRA_PROGRESS = "android.progress";
    private static final String EXTRA_PROGRESS_MAX = "android.progressMax";
    private static final String EXTRA_PROGRESS_INDETERMINATE = "android.progressIndeterminate";
    private static final String EXTRA_PICTURE = "android.picture";
    private static final String EXTRA_LARGE_ICON = "android.largeIcon";
    private static final String EXTRA_TEXT_LINES = "android.textLines";
    private static final String EXTRA_MESSAGES = "android.messages";
    private static final String EXTRA_HAS_REMOTE_INPUT = "android.hasRemoteInput";
    private static final String EXTRA_TITLE_BIG = "android.title.big";


    private static volatile NotificationListenerService listener;
    private static volatile Context context;

    static final class Item {
        StatusBarNotification sbn;
        String key;
        String pkg;
        String appLabel;
        String title;
        String text;
        long time;
        boolean clearable;
        boolean ongoing;
        Drawable icon;
        android.service.notification.NotificationListenerService.Ranking ranking;

        // ---- 富样式数据（从 Notification.extras / actions 读取，纯自绘用） ----
        /** 通知模板类名（如 android.app.Notification$BigPictureStyle / MediaStyle / MessagingStyle）。 */
        String template;
        /** 通知按钮：title + 对应 Action（点击走 PendingIntent / RemoteInput）。 */
        List<ActionInfo> actions;
        /** BigPictureStyle 的图片。 */
        android.graphics.Bitmap bigPicture;
        /** largeIcon（有的通知折叠/展开都显示右侧大图）。 */
        android.graphics.Bitmap largeIcon;
        /** 是否有 RemoteInput（可回复）。 */
        boolean hasReply;
        /** 通知的 RemoteInput（回复用）。 */
        android.app.RemoteInput[] remoteInputs;
        /** 进度：-1 表示没有进度。 */
        int progress, progressMax;
        boolean progressIndeterminate;
        /** InboxStyle 的多行文本。 */
        CharSequence[] textLines;
        /** MessagingStyle 的消息行（sender / text）。 */
        List<String[]> messages;
        /** 是否 MediaStyle 且带有 media session（播放控制）。 */
        boolean isMedia;
        /** 媒体标题（歌曲名）、副标题（歌手/专辑）。 */
        String mediaTitle, mediaText;
        /** 是否“可回复/可发送”的远程输入（MessagingStyle 快捷回复）。 */
        android.app.PendingIntent replyIntent;
        /** 通知自带的 RemoteViews（contentView / bigContentView），可按原生样式贴图渲染。 */
        android.widget.RemoteViews contentView;
        android.widget.RemoteViews bigContentView;
        /** InboxStyle 的标题行（EXTRA_TITLE_BIG）。 */
        String styleTitle;
        /** 样式版本标记：用于判断是否需要重建列表。 */
        String styleSig;
        /** 复刻卡片当前的展开态签名（key=row hash，value=已展开的富样式部分，如 "b,p,m"）。 */
        String expandedSig;

        static final class ActionInfo {
            String title;
            android.graphics.drawable.Icon icon;
            android.app.PendingIntent pi;
            android.app.RemoteInput[] remoteInputs;
            boolean isReply;
        }
    }

    private DataStore() {
    }

    static void setListener(NotificationListenerService l) {
        if (l == null) return;
        listener = l;
    }

    /** 使用插件窗口的 Context（它已正确 attach；监听器实例本身可能是延迟 attach，不能直接当 Context 用）。 */
    static void setContext(Context ctx) {
        if (ctx != null) context = ctx;
    }

    static boolean hasListener() {
        return listener != null;
    }

    static List<Item> snapshot() {
        List<Item> out = new ArrayList<>();
        NotificationListenerService l = listener;
        Context ctx = context;
        if (l == null || ctx == null) return out;

        StatusBarNotification[] arr;
        try {
            arr = l.getActiveNotifications();
        } catch (Throwable t) {
            Log.e(TAG, "getActiveNotifications failed", t);
            return out;
        }
        if (arr == null) return out;
        Log.i(TAG, "activeNotifications raw count=" + arr.length);

        PackageManager pm = null;
        if (ctx != null) {
            try {
                pm = ctx.getPackageManager();
            } catch (Throwable ignored) {
            }
        }
        for (StatusBarNotification sbn : arr) {
            try {
                if (sbn == null || sbn.getNotification() == null) continue;
                Notification n = sbn.getNotification();
                // 组摘要行（"N 条通知"）不单独显示
                if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;

                Item item = new Item();
                item.sbn = sbn;
                item.key = sbn.getKey();
                item.pkg = sbn.getPackageName();
                item.time = sbn.getPostTime();
                item.clearable = sbn.isClearable();
                item.ongoing = sbn.isOngoing();
                item.appLabel = pm != null ? resolveAppLabel(pm, item.pkg) : item.pkg;
                item.icon = pm != null ? resolveAppIcon(pm, item.pkg) : null;

                Bundle ex = n.extras;
                CharSequence title = ex.getCharSequence(Notification.EXTRA_TITLE);
                CharSequence text = ex.getCharSequence(Notification.EXTRA_TEXT);
                if (TextUtils.isEmpty(text)) {
                    text = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
                }
                if (TextUtils.isEmpty(text)) {
                    text = ex.getCharSequence(Notification.EXTRA_SUMMARY_TEXT);
                }
                if (TextUtils.isEmpty(title)) {
                    title = ex.getCharSequence(EXTRA_TITLE_BIG);
                }
                item.title = title == null ? "" : title.toString().trim();
                item.text = text == null ? "" : text.toString().trim();
                if (item.text.isEmpty()) {
                    CharSequence[] lines = ex.getCharSequenceArray(EXTRA_TEXT_LINES);
                    if (lines != null && lines.length > 0 && lines[0] != null) {
                        item.text = lines[0].toString().trim();
                    }
                }
                if (item.title.isEmpty()) item.title = item.appLabel;
                fillRich(item, n, ex);
                out.add(item);
            } catch (Throwable t) {
                Log.w(TAG, "skip broken notification", t);
            }
        }
        // 常驻通知（ongoing）始终置顶，同组内按时间倒序；避免删掉部分常驻通知后
        // 其余应用通知顶上来导致顺序跳动。
        Collections.sort(out, (a, b) -> {
            if (a.ongoing != b.ongoing) return a.ongoing ? -1 : 1;
            return Long.compare(b.time, a.time);
        });
        return out;
    }

    /** 从 Notification 里提取富样式数据（按钮/图片/回复/进度/媒体/多行）。 */
    private static void fillRich(Item item, Notification n, Bundle ex) {
        try {
            item.contentView = n.contentView;
            item.bigContentView = n.bigContentView;
            CharSequence bt = ex.getCharSequence(EXTRA_TITLE_BIG);
            item.styleTitle = bt == null ? null : bt.toString();
            {
                // 样式签名：模板 / 按钮 / 图片 / 进度 / 多行 / 消息 任一变化都要重建列表
                StringBuilder sig = new StringBuilder();
                CharSequence tpl0 = ex.getCharSequence(EXTRA_TEMPLATE);
                sig.append(tpl0).append('|');
                Notification.Action[] a0 = n.actions;
                if (a0 != null) {
                    for (Notification.Action a : a0) {
                        if (a == null) continue;
                        sig.append(a.title).append(':').append(a.actionIntent != null).append(';');
                        try {
                            sig.append(a.getRemoteInputs() != null && a.getRemoteInputs().length > 0).append(',');
                        } catch (Throwable ignored) {
                        }
                    }
                }
                sig.append('|').append(ex.getInt(EXTRA_PROGRESS, -1))
                        .append('/').append(ex.getInt(EXTRA_PROGRESS_MAX, -1))
                        .append('/').append(ex.getBoolean(EXTRA_PROGRESS_INDETERMINATE, false));
                CharSequence[] ls0 = ex.getCharSequenceArray(EXTRA_TEXT_LINES);
                sig.append('|').append(ls0 == null ? 0 : ls0.length);
                if (ls0 != null) for (CharSequence c : ls0) sig.append(c).append('\n');
                sig.append('|').append(ex.containsKey(EXTRA_PICTURE));
                sig.append('|').append(ex.get(EXTRA_MESSAGES) != null);
                Object p0 = ex.get(EXTRA_PICTURE);
                if (p0 instanceof android.graphics.Bitmap) sig.append(((android.graphics.Bitmap) p0).getGenerationId());
                item.styleSig = sig.toString();
            }
            CharSequence tpl = ex.getCharSequence(EXTRA_TEMPLATE);
            item.template = tpl != null ? tpl.toString() : "";
            item.progressMax = ex.getInt(EXTRA_PROGRESS_MAX, 0);
            item.progress = ex.getInt(EXTRA_PROGRESS, 0);
            item.progressIndeterminate = ex.getBoolean(EXTRA_PROGRESS_INDETERMINATE, false)
                    || (ex.containsKey(EXTRA_PROGRESS_MAX)
                        && item.progressMax == 0 && ex.containsKey(EXTRA_PROGRESS));
            if (!ex.containsKey(EXTRA_PROGRESS)) {
                item.progress = -1;
                item.progressMax = 0;
            }
            // 图片
            Object pic = ex.get(EXTRA_PICTURE);
            if (pic instanceof android.graphics.Bitmap) item.bigPicture = (android.graphics.Bitmap) pic;
            if (ex.containsKey(EXTRA_LARGE_ICON)) {
                Object li = ex.get(EXTRA_LARGE_ICON);
                if (li instanceof android.graphics.Bitmap) item.largeIcon = (android.graphics.Bitmap) li;
                else if (li instanceof android.graphics.drawable.Icon) {
                    try {
                        Context cx = context;
                        if (cx != null) item.largeIcon = ((android.graphics.drawable.Icon) li).loadDrawable(cx) instanceof
                                android.graphics.drawable.BitmapDrawable
                                ? ((android.graphics.drawable.BitmapDrawable) ((android.graphics.drawable.Icon) li).loadDrawable(cx)).getBitmap() : null;
                    } catch (Throwable ignored) {
                    }
                }
            }
            // 多行文本（InboxStyle）
            CharSequence[] lines = ex.getCharSequenceArray(EXTRA_TEXT_LINES);
            if (lines != null && lines.length > 0) item.textLines = lines;
            // MessagingStyle
            Object msgs = ex.get(EXTRA_MESSAGES);
            if (msgs instanceof android.os.Parcelable[]) {
                List<String[]> outMsgs = new ArrayList<>();
                for (android.os.Parcelable p : (android.os.Parcelable[]) msgs) {
                    if (!(p instanceof Bundle)) continue;
                    Bundle b = (Bundle) p;
                    String who = "";
                    Object sender = b.get("sender_person");
                    try {
                        if (sender != null) {
                            Object nm = sender.getClass().getMethod("getName").invoke(sender);
                            if (nm != null) who = nm.toString();
                        }
                    } catch (Throwable ignored) {
                    }
                    if (who.isEmpty()) {
                        CharSequence sn = b.getCharSequence("sender");
                        if (sn != null) who = sn.toString();
                    }
                    CharSequence mt = b.getCharSequence("text");
                    outMsgs.add(new String[]{ who, mt == null ? "" : mt.toString() });
                }
                if (!outMsgs.isEmpty()) item.messages = outMsgs;
            }
            // 远程输入标志
            item.hasReply = ex.getBoolean(EXTRA_HAS_REMOTE_INPUT, false);
            // actions
            Notification.Action[] acts = n.actions;
            if (acts != null && acts.length > 0) {
                List<Item.ActionInfo> list = new ArrayList<>();
                for (Notification.Action a : acts) {
                    if (a == null) continue;
                    Item.ActionInfo ai = new Item.ActionInfo();
                    ai.title = a.title == null ? "" : a.title.toString();
                    ai.icon = a.getIcon();
                    ai.pi = a.actionIntent;
                    try {
                        ai.remoteInputs = a.getRemoteInputs();
                    } catch (Throwable ignored) {
                    }
                    if (ai.remoteInputs != null && ai.remoteInputs.length > 0) {
                        ai.isReply = true;
                        item.hasReply = true;
                        if (item.remoteInputs == null) item.remoteInputs = ai.remoteInputs;
                        if (item.replyIntent == null) item.replyIntent = a.actionIntent;
                    }
                    list.add(ai);
                }
                if (!list.isEmpty()) item.actions = list;
            }
            // MediaStyle：模板 + 标题/文本（播放控件用 actions 渲染按钮）
            if (item.template != null && item.template.contains("MediaStyle")) {
                item.isMedia = true;
                item.mediaTitle = item.title;
                item.mediaText = item.text;
            }
            Log.i(TAG, "rich " + item.key + " tpl=" + item.template
                    + " actions=" + (item.actions == null ? 0 : item.actions.size())
                    + " reply=" + item.hasReply + " big=" + (item.bigPicture != null)
                    + " prog=" + item.progress + "/" + item.progressMax
                    + " lines=" + (item.textLines == null ? 0 : item.textLines.length)
                    + " msgs=" + (item.messages == null ? 0 : item.messages.size()));
        } catch (Throwable t) {
            Log.w(TAG, "fillRich failed", t);
        }
    }

    private static String resolveAppLabel(PackageManager pm, String pkg) {
        try {
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (Throwable t) {
            return pkg;
        }
    }

    private static Drawable resolveAppIcon(PackageManager pm, String pkg) {
        try {
            return pm.getApplicationIcon(pkg);
        } catch (Throwable t) {
            return null;
        }
    }

    static void open(Item item) {
        if (item == null || item.sbn == null) return;
        try {
            Notification n = item.sbn.getNotification();
            android.app.PendingIntent pi = n.contentIntent;
            if (pi != null) {
                // SystemUI 处于后台态直接 PendingIntent.send() 会被 Android 14+ 的
                // 后台 Activity 启动限制（BAL）拦截：需显式用 ActivityOptions 标记允许。
                Bundle opts = null;
                if (Build.VERSION.SDK_INT >= 34) {
                    try {
                        android.app.ActivityOptions ao = android.app.ActivityOptions.makeBasic();
                        ao.setPendingIntentBackgroundActivityStartMode(
                                android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                        opts = ao.toBundle();
                    } catch (Throwable t) {
                        Log.w(TAG, "build activity options failed", t);
                    }
                }
                Context ctx = context;
                if (opts != null && ctx != null) {
                    pi.send(ctx, 0, null, null, null, null, opts);
                } else if (ctx != null) {
                    pi.send(ctx, 0, null, null, null, null);
                } else {
                    pi.send();
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "contentIntent.send failed", t);
        }
        collapsePanels();
    }

    /** 点击通知按钮：有 RemoteInput 的走回复流程（由调用方弹输入框），否则直接发 action 的 PendingIntent。 */
    static void fireAction(Item item, Item.ActionInfo ai, android.app.RemoteInput[] inputs, String replyText) {
        if (item == null || ai == null) return;
        try {
            Log.i(TAG, "fireAction key=" + item.key + " title=" + ai.title + " reply=" + (inputs != null));
            if (inputs != null && inputs.length > 0) {
                android.content.Intent clip = new android.content.Intent();
                android.os.Bundle res = new android.os.Bundle();
                for (android.app.RemoteInput ri : inputs) {
                    if (ri == null) continue;
                    res.putCharSequence(ri.getResultKey(), replyText == null ? "" : replyText);
                }
                android.app.RemoteInput.addResultsToIntent(inputs, clip, res);
                // 先把结果放进 Intent 的 clipData 再发 PendingIntent（等效 RemoteInput.addResultsToIntent + send）
                Context ctx = context;
                if (ctx != null) ai.pi.send(ctx, 0, clip);
                else ai.pi.send();
            } else if (ai.pi != null) {
                Context ctx = context;
                if (ctx != null) ai.pi.send(ctx, 0, null, null, null, null, actionOptions());
                else ai.pi.send();
            }
        } catch (Throwable t) {
            Log.e(TAG, "fireAction failed", t);
        }
        collapsePanels();
    }

    /** 与点击通知一致：允许从后台启动 Activity（Android 14+ BAL），否则按钮跳转会被拦。 */
    private static Bundle actionOptions() {
        Bundle opts = null;
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                android.app.ActivityOptions ao = android.app.ActivityOptions.makeBasic();
                ao.setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                opts = ao.toBundle();
            } catch (Throwable ignored) {
            }
        }
        return opts;
    }

    static void cancel(Item item) {
        NotificationListenerService l = listener;
        if (l == null || item == null) return;
        try {
            l.cancelNotification(item.key);
        } catch (Throwable t) {
            Log.e(TAG, "cancelNotification failed", t);
        }
    }

    static void cancelAll() {
        NotificationListenerService l = listener;
        if (l == null) return;
        for (Item item : snapshot()) {
            if (!item.clearable) continue;
            try {
                l.cancelNotification(item.key);
            } catch (Throwable t) {
                Log.w(TAG, "cancelAll item failed", t);
            }
        }
    }

    /** 系统通知设置里该应用的总开关当前是否为「开启」。 */
    static boolean areNotificationsEnabled(String pkg) {
        try {
            Object nm = notifManager();
            if (nm == null) return true;
            Object r = invoke(nm, "areNotificationsEnabledForPackage", pkg,
                    Integer.valueOf(android.os.Process.myUid() / 100000));
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable t) {
            return true;
        }
    }

    static void cancelPackage(String pkg) {
        NotificationListenerService l = listener;
        if (l == null || pkg == null) return;
        for (Item item : snapshot()) {
            if (!pkg.equals(item.pkg) || !item.clearable) continue;
            try {
                l.cancelNotification(item.key);
            } catch (Throwable t) {
                Log.w(TAG, "cancelPackage item failed", t);
            }
        }
    }

    // ------------------------------------------------------------------ 关闭通知（频道级 / 应用级）

    /** 读取 INotificationManager 服务（android.os.ServiceManager.getService("notification")）。 */
    private static Object notifManager() throws Exception {
        Object svc = null;
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object binder = sm.getMethod("getService", String.class).invoke(null, "notification");
            Class<?> stub = Class.forName("android.app.INotificationManager$Stub");
            svc = stub.getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
        } catch (Throwable ignored) {
        }
        if (svc == null) {
            Context ctx = context;
            if (ctx != null) svc = ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        }
        return svc;
    }

    private static Object invoke(Object target, String name, Object... args) throws Exception {
        for (java.lang.reflect.Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(name)) continue;
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != args.length) continue;
            boolean ok = true;
            for (int i = 0; i < ps.length; i++) {
                if (args[i] == null) {
                    if (ps[i].isPrimitive()) { ok = false; break; }
                } else if (!ps[i].isInstance(args[i]) && !boxed(ps[i]).isInstance(args[i])) {
                    ok = false; break;
                }
            }
            if (ok) {
                m.setAccessible(true);
                return m.invoke(target, args);
            }
        }
        throw new NoSuchMethodException(target.getClass() + "." + name + "(" + args.length + " args)");
    }

    private static Class<?> boxed(Class<?> p) {
        if (!p.isPrimitive()) return p;
        if (p == int.class) return Integer.class;
        if (p == long.class) return Long.class;
        if (p == boolean.class) return Boolean.class;
        if (p == float.class) return Float.class;
        if (p == double.class) return Double.class;
        return p;
    }

    /** 是否为系统关键通知（android 系统 / SystemUI 自身 / 安装器包等）：这类不允许从通知栏关闭。 */
    static boolean isProtectedApp(String pkg) {
        if (pkg == null) return true;
        return "android".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || pkg.startsWith("com.android.systemui")
                || "com.android.settings".equals(pkg)
                || "com.android.providers.settings".equals(pkg)
                || "com.android.packageinstaller".equals(pkg)
                || "com.google.android.packageinstaller".equals(pkg)
                || "com.miui.securitycenter".equals(pkg)
                || "miui.systemui.plugin".equals(pkg)
                || pkg.startsWith("android.ext.");
    }

    /** 是否可以通过「关闭频道通知」修改该通知对应的通道：系统保护应用、默认/杂项固定通道不可改。 */
    static boolean canDisableChannel(Item item) {
        if (item == null || item.sbn == null) return false;
        Notification n = item.sbn.getNotification();
        if (n == null || Build.VERSION.SDK_INT < 26) return false;
        if (isProtectedApp(item.pkg)) return false;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return false;
        String channelId = n.getChannelId();
        if (TextUtils.isEmpty(channelId)) return false;
        // 系统固定通道（miscellaneous / default）用户不可改重要性
        if ("miscellaneous".equals(channelId) || "default".equals(channelId)) return false;
        // 固定重要性应用（fixedImportance=true）的通道不可改
        try {
            Object nm = context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && item.ranking != null) {
                Object imp = invoke(item.ranking, "getImportance");
                if (imp instanceof Integer && (Integer) imp == 0) return false;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    /** 是否可以通过「关闭应用通知」修改：系统保护应用或应用通知总开关已被用户固定时不可改。 */
    static boolean canDisableApp(String pkg) {
        if (pkg == null || isProtectedApp(pkg)) return false;
        // 查系统里该应用当前通知总开关：已是关闭状态就没必要再显示「关闭应用通知」
        return areNotificationsEnabled(pkg);
    }

    /**
     * 关闭单个通道的通知：等同系统通知设置页里把该通道设为「关闭通知」。
     * 优先 updateNotificationChannelForPackage(pkg, uid, IMPORTANCE_NONE) 真正改通道；
     * 失败则用系统公开的隐藏接口 snoozeNotification(key, Long.MAX_VALUE) 把这条通知静音移走。
     */
    static boolean disableChannel(Item item) {
        if (item == null || item.sbn == null) return false;
        boolean ok = false;
        String channelId = Build.VERSION.SDK_INT >= 26
                ? item.sbn.getNotification().getChannelId() : null;
        try {
            Object nm = notifManager();
            if (nm != null && !TextUtils.isEmpty(channelId)) {
                try {
                    android.app.NotificationChannel ch = new android.app.NotificationChannel(
                            channelId, item.appLabel != null ? item.appLabel : channelId,
                            android.app.NotificationManager.IMPORTANCE_NONE);
                    ch.setImportance(android.app.NotificationManager.IMPORTANCE_NONE);
                    invoke(nm, "updateNotificationChannelForPackage",
                            item.pkg, Integer.valueOf(item.sbn.getUid()), ch);
                    Log.i(TAG, "disableChannel channel none ok " + item.pkg + "/" + channelId);
                    ok = true;
                } catch (Throwable t) {
                    Log.w(TAG, "updateNotificationChannelForPackage failed: " + t);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "disableChannel failed", t);
        }
        if (!ok) {
            // 通道级改不动：把该通知 snooze 掉（系统会把这条移走并记录），至少让用户看到反馈
            try {
                NotificationListenerService l = listener;
                if (l != null) {
                    l.snoozeNotification(item.key, Long.MAX_VALUE);
                    Log.i(TAG, "disableChannel snooze ok key=" + item.key);
                    ok = true;
                }
            } catch (Throwable t) {
                Log.e(TAG, "snoozeNotification failed", t);
            }
        }
        return ok;
    }

    /** 关闭该应用的全部通知：等同系统通知设置页里把应用通知总开关设为「关闭」。 */
    static boolean disableApp(String pkg) {
        if (pkg == null) return false;
        try {
            Object nm = notifManager();
            if (nm == null) return false;
            int appUid = -1;
            try {
                appUid = context.getPackageManager().getApplicationInfo(pkg, 0).uid;
            } catch (Throwable ignored) {
            }
            if (appUid == -1) return false;
            invoke(nm, "setNotificationsEnabledForPackage", pkg, Integer.valueOf(appUid), Boolean.FALSE);
            Log.i(TAG, "disableApp ok pkg=" + pkg + " uid=" + appUid);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "disableApp failed pkg=" + pkg, t);
            return false;
        }
    }

    /** 打开该应用的系统通知设置页（等同原生通知长按菜单里的“更多设置”）。 */
    static void openNotificationSettings(String pkg) {
        Context ctx = context;
        if (ctx == null || pkg == null) return;
        try {
            android.content.Intent i = new android.content.Intent(
                    android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ctx.startActivity(i);
        } catch (Throwable t) {
            Log.e(TAG, "openNotificationSettings failed", t);
        }
        collapsePanels();
    }

    /** 打开系统「历史通知」页面（HyperOS 4 仍保留原生 NotificationHistoryActivity）。 */
    static void openNotificationHistory() {
        Context ctx = context;
        if (ctx == null) return;
        try {
            android.content.Intent i = new android.content.Intent(
                    "android.settings.NOTIFICATION_HISTORY");
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (i.resolveActivity(ctx.getPackageManager()) == null) {
                Log.w(TAG, "notification history activity not found");
                return;
            }
            ctx.startActivity(i);
        } catch (Throwable t) {
            Log.e(TAG, "openNotificationHistory failed", t);
            return;
        }
        collapsePanels();
    }

    static void collapsePanels() {
        Context ctx = context;
        if (ctx == null) return;
        try {
            Object sbm = ctx.getSystemService("statusbar");
            if (sbm != null) {
                sbm.getClass().getMethod("collapsePanels").invoke(sbm);
            }
        } catch (Throwable t) {
            Log.w(TAG, "collapsePanels failed", t);
        }
    }
}

package com.yxtomasz.mergeshade;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ApplicationInfo;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
    /** Android 15+ stores BigPictureStyle bitmap as an Icon here (android.picture is null). */
    private static final String EXTRA_PICTURE_ICON = "android.pictureIcon";
    private static final String EXTRA_LARGE_ICON = "android.largeIcon";
    private static final String EXTRA_LARGE_ICON_BIG = "android.largeIcon.big";
    private static final String EXTRA_TEXT_LINES = "android.textLines";
    private static final String EXTRA_MESSAGES = "android.messages";
    private static final String EXTRA_HAS_REMOTE_INPUT = "android.hasRemoteInput";
    private static final String EXTRA_TITLE_BIG = "android.title.big";
    private static final String EXTRA_MEDIA_SESSION = "android.mediaSession";


    private static volatile NotificationListenerService listener;
    private static volatile Context context;
    /** 应用图标/名称在一次 SystemUI 进程内不会变，缓存后避免每次通知快照重新向 PackageManager 取 Drawable。 */
    private static final int APP_LABEL_CACHE_MAX = 256;
    private static final int APP_ICON_CACHE_MAX = 128;
    /** Bounded LRU so package-name changes cannot grow these process-lifetime caches forever. */
    private static final Map<String, String> APP_LABEL_CACHE =
            new LinkedHashMap<String, String>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > APP_LABEL_CACHE_MAX;
                }
            };
    private static final Map<String, Drawable> APP_ICON_CACHE =
            new LinkedHashMap<String, Drawable>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Drawable> eldest) {
                    return size() > APP_ICON_CACHE_MAX;
                }
            };
    /** MediaSession 原图只在曲目变化时重新取；避免频繁快照通过 binder 重复搬运大 Bitmap。 */
    private static android.graphics.Bitmap cachedMediaArtwork;
    private static String cachedMediaArtworkSig;
    /** 上一次成功快照中的通知 key；用于过滤系统重复回调的“已不存在通知被移除”幽灵事件。 */
    private static volatile Set<String> lastSnapshotKeys = Collections.emptySet();

    static boolean isTrackedNotificationKey(String key) {
        return key != null && lastSnapshotKeys.contains(key);
    }

    /**
     * 插件窗口的 Context 包名是 miui.systemui.plugin，而实际调用 UID 是 com.android.systemui。
     * MediaController 的 TransportControls 会校验调用方包名必须属于该 UID，因此必须用 SystemUI
     * 包名的 Context；读取元数据不用校验，但统一使用可以避免两条路径行为不一致。
     */
    private static Context mediaControllerContext(Context ctx) {
        if (ctx == null) return null;
        final String systemUi = "com.android.systemui";
        try {
            if (systemUi.equals(ctx.getPackageName()) && systemUi.equals(ctx.getOpPackageName())) return ctx;
        } catch (Throwable ignored) {
        }
        return new ContextWrapper(ctx) {
            @Override
            public String getPackageName() {
                return systemUi;
            }

            @Override
            public String getOpPackageName() {
                return systemUi;
            }
        };
    }

    static final class Item {
        StatusBarNotification sbn;
        String key;
        String pkg;
        String appLabel;
        /** 通知 category（IM 消息通常为 android.category.msg）。 */
        String category;
        String title;
        String text;
        long time;
        boolean clearable;
        boolean ongoing;
        /** MIUI Fold: ExpandedNotification.mIsFold (also miui.unimportant extra when present). */
        boolean unimportant;
        /** SystemUI's synthetic "unimportant notifications" aggregate entry (miui_unimportant). */
        boolean unimportantEntrance;
        Drawable icon;
        android.service.notification.NotificationListenerService.Ranking ranking;
        /** 原生 Ranking.getRank() 的升序位置；无 ranking 或 rank<=0 时不算有效。 */
        int rank;
        boolean hasRanking;
        /** MIUI 排序 extra：true 时排到列表末尾。 */
        boolean showAtTail;
        /** 原生 miuiRankingComparator 的前置条件：系统应用 systemWarnings 或 focus 通知。 */
        boolean rankingWarning;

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
        String mediaAlbum;
        /** 捕获快照时的原生媒体会话状态（毫秒/倍率）；进度条在 UI 端按倍率本地推进。 */
        long mediaDurationMs;
        long mediaPositionMs;
        float mediaSpeed;
        long mediaUpdateRealtime;
        boolean mediaPlaying;
        boolean mediaStateKnown;
        MediaSession.Token mediaToken;
        /** PlaybackState 的自定义动作图标资源（图标 id，属于 item.pkg）；通知里的 Icon 包名会被监听服务清空。 */
        Map<String, Integer> mediaCustomActionIcons;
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

        /**
         * Stable identity of the notification's rendered content. This is a
         * grouping/diff input, not a serialized form of the whole Item: fields
         * such as the current SBN object pointer must not make an unchanged
         * notification look updated on every listener snapshot.
         */
        String contentSignature() {
            StringBuilder sig = new StringBuilder();
            appendSignature(sig, key);
            appendSignature(sig, title);
            appendSignature(sig, text);
            appendSignature(sig, styleTitle);
            appendSignature(sig, category);
            appendSignature(sig, template);
            appendSignature(sig, time);
            appendSignature(sig, progress);
            appendSignature(sig, progressMax);
            appendSignature(sig, progressIndeterminate);
            appendSignature(sig, styleSig);
            appendSignature(sig, isMedia);
            appendSignature(sig, mediaTitle);
            appendSignature(sig, mediaText);
            appendSignature(sig, mediaAlbum);
            appendSignature(sig, mediaDurationMs);
            appendSignature(sig, mediaPositionMs);
            appendSignature(sig, mediaSpeed);
            appendSignature(sig, mediaPlaying);
            appendSignature(sig, mediaStateKnown);
            appendSignature(sig, hasReply);
            if (actions != null) {
                sig.append(actions.size()).append('[');
                for (ActionInfo action : actions) {
                    if (action == null) continue;
                    appendSignature(sig, action.title);
                    appendSignature(sig, action.isReply);
                }
                sig.append(']');
            }
            if (sbn != null && sbn.getNotification() != null
                    && sbn.getNotification().extras != null) {
                Bundle extras = sbn.getNotification().extras;
                appendSignature(sig, extras.getCharSequence(Notification.EXTRA_TITLE_BIG));
                appendSignature(sig, extras.getCharSequence(Notification.EXTRA_TEXT));
                appendSignature(sig, extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
                appendSignature(sig, extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
                appendSignature(sig, extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
                appendSignature(sig, extras.getCharSequence(Notification.EXTRA_INFO_TEXT));
            }
            return sig.toString();
        }

        private static void appendSignature(StringBuilder sig, Object value) {
            if (value == null) {
                sig.append("-;");
                return;
            }
            String text = String.valueOf(value);
            sig.append(text.length()).append(':').append(text).append(';');
        }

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

        NotificationListenerService.RankingMap rankingMap = null;
        try {
            rankingMap = l.getCurrentRanking();
        } catch (Throwable t) {
            Log.w(TAG, "getCurrentRanking failed", t);
        }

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

                NotificationListenerService.Ranking ranking = null;
                if (rankingMap != null) {
                    try {
                        NotificationListenerService.Ranking candidate = new NotificationListenerService.Ranking();
                        if (rankingMap.getRanking(sbn.getKey(), candidate)) ranking = candidate;
                    } catch (Throwable t) {
                        Log.w(TAG, "getRanking failed key=" + sbn.getKey(), t);
                    }
                }
                Item item = parseItem(sbn, ranking, pm);
                if (item != null) out.add(item);
            } catch (Throwable t) {
                Log.w(TAG, "skip broken notification", t);
            }
        }
        // 原生 NotificationRankingManager 的顺序：
        //  1. miui.showAtTail=true 置尾；
        //  2. 系统警告（系统应用 miui.systemWarnings）或 focus 通知置前；
        //  3. 其余按 Ranking.getRank() 升序。
        // 拿不到 ranking 时本工程回退为时间倒序；有 ranking 的条目始终排在无 ranking 条目之前，
        // 避免混合比较时出现不满足传递性的 comparator。
        Collections.sort(out, DataStore::compareForShade);
        Set<String> keys = new HashSet<>();
        for (Item it : out) {
            if (it != null && it.key != null) keys.add(it.key);
        }
        lastSnapshotKeys = keys;
        return out;
    }

    /** Reuse the snapshot parser for an actual pipeline NotificationEntry, including summaries. */
    static Item itemFromNative(StatusBarNotification sbn, NotificationListenerService.Ranking ranking) {
        if (sbn == null) return null;
        try {
            Context ctx = context;
            PackageManager pm = ctx == null ? null : ctx.getPackageManager();
            return parseItem(sbn, ranking, pm);
        } catch (Throwable t) {
            Log.w(TAG, "native entry parse failed", t);
            return null;
        }
    }

    private static Item parseItem(StatusBarNotification sbn, NotificationListenerService.Ranking ranking,
                                  PackageManager pm) {
        if (sbn == null || sbn.getNotification() == null) return null;
        Notification n = sbn.getNotification();
        Item item = new Item();
        item.sbn = sbn;
        item.key = sbn.getKey();
        item.pkg = sbn.getPackageName();
        item.time = sbn.getPostTime();
        item.clearable = sbn.isClearable();
        item.ongoing = sbn.isOngoing();
        item.unimportant = getBooleanField(sbn, "mIsFold");
        item.appLabel = pm != null ? resolveAppLabel(pm, item.pkg) : item.pkg;
        item.icon = pm != null ? resolveAppIcon(pm, item.pkg) : null;

        Bundle ex = n.extras == null ? new Bundle() : n.extras;
        if (ex != null) {
            item.unimportantEntrance = ex.getBoolean("miui_unimportant", false);
            if (ex.getBoolean("miui.unimportant", false)) item.unimportant = true;
            item.showAtTail = ex.getBoolean("miui.showAtTail", false);
            item.rankingWarning = (isSystemApp(sbn)
                    && ex.getBoolean("miui.systemWarnings", false))
                    || getBooleanField(sbn, "mIsFocusNotification");
        }
        if (ranking != null) {
            item.ranking = ranking;
            item.rank = ranking.getRank();
            item.hasRanking = item.rank > 0;
        }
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
        return item;
    }

    private static int compareForShade(Item a, Item b) {
        if (a.showAtTail != b.showAtTail) return a.showAtTail ? 1 : -1;
        if (a.rankingWarning != b.rankingWarning) return a.rankingWarning ? -1 : 1;
        if (a.hasRanking != b.hasRanking) return a.hasRanking ? -1 : 1;
        if (a.hasRanking) {
            int c = Integer.compare(a.rank, b.rank);
            if (c != 0) return c;
        }
        int c = Long.compare(b.time, a.time);
        if (c != 0) return c;
        // 时间相同保持稳定排序即可；key 只作可重复的最终 tie-break。
        if (a.key == null) return b.key == null ? 0 : 1;
        if (b.key == null) return -1;
        return a.key.compareTo(b.key);
    }

    private static boolean getBooleanField(Object target, String name) {
        if (target == null) return false;
        try {
            java.lang.reflect.Field f = target.getClass().getField(name);
            return f.getBoolean(target);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 原比较器用的是 ExpandedNotification.mIsSystemApp；我们的监听器返回的可能是普通
     * StatusBarNotification，取不到该字段时退回 ApplicationInfo.FLAG_SYSTEM。
     */
    private static boolean isSystemApp(StatusBarNotification sbn) {
        if (getBooleanField(sbn, "mIsSystemApp")) return true;
        try {
            Bundle ex = sbn.getNotification() == null ? null : sbn.getNotification().extras;
            ApplicationInfo ai = ex == null ? null : ex.getParcelable("android.appInfo");
            return ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 跨快照稳定的 Bitmap 签名（不能用 getGenerationId：每次 getActiveNotifications 都是新 Bitmap 对象）。 */
    private static String stableBitmapSig(android.graphics.Bitmap b) {
        if (b == null) return "null";
        try {
            int w = b.getWidth(), h = b.getHeight();
            int px = (w > 0 && h > 0) ? b.getPixel(w / 2, h / 2) : 0;
            return w + "x" + h + ":" + b.getAllocationByteCount() + ":" + px;
        } catch (Throwable t) {
            return "err";
        }
    }

    /**
     * BigPictureStyle on current Android is serialized through android.pictureIcon
     * (an Icon), while older notifications use the android.picture bitmap extra.
     * Keep the old bitmap path and load the Icon in the SystemUI context.
     */
    private static android.graphics.Bitmap extractPicture(Bundle ex) {
        try {
            Object legacy = ex.get(EXTRA_PICTURE);
            if (legacy instanceof android.graphics.Bitmap) {
                return (android.graphics.Bitmap) legacy;
            }
            Object icon = ex.get(EXTRA_PICTURE_ICON);
            if (icon instanceof android.graphics.Bitmap) {
                return (android.graphics.Bitmap) icon;
            }
            if (icon instanceof android.graphics.drawable.Icon && context != null) {
                android.graphics.drawable.Drawable drawable =
                        ((android.graphics.drawable.Icon) icon).loadDrawable(context);
                if (drawable instanceof android.graphics.drawable.BitmapDrawable) {
                    return ((android.graphics.drawable.BitmapDrawable) drawable).getBitmap();
                }
                if (drawable != null) {
                    int width = drawable.getIntrinsicWidth();
                    int height = drawable.getIntrinsicHeight();
                    if (width > 0 && height > 0) {
                        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                                width, height, android.graphics.Bitmap.Config.ARGB_8888);
                        android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
                        drawable.setBounds(0, 0, width, height);
                        drawable.draw(canvas);
                        return bitmap;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "load notification picture icon failed", t);
        }
        return null;
    }

    /** 从 Notification 里提取富样式数据（按钮/图片/回复/进度/媒体/多行）。 */
    private static void fillRich(Item item, Notification n, Bundle ex) {
        try {
            item.category = n.category;
            item.contentView = n.contentView;
            item.bigContentView = n.bigContentView;
            CharSequence bt = ex.getCharSequence(EXTRA_TITLE_BIG);
            item.styleTitle = bt == null ? null : bt.toString();
            android.graphics.Bitmap picture0 = extractPicture(ex);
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
                // 只把“是否显示进度条”纳入结构签名；当前值/最大值/确定态属于实时内容，
                // 由 NotificationOverlayView 原位刷新，不能因为进度数字变化就重建整张列表。
                int pv0 = ex.getInt(EXTRA_PROGRESS, -1);
                int pm0 = ex.getInt(EXTRA_PROGRESS_MAX, 0);
                boolean ind0 = ex.getBoolean(EXTRA_PROGRESS_INDETERMINATE, false);
                sig.append("|prog=").append(pv0 >= 0 && (pm0 > 0 || ind0));
                CharSequence[] ls0 = ex.getCharSequenceArray(EXTRA_TEXT_LINES);
                sig.append('|').append(ls0 == null ? 0 : ls0.length);
                if (ls0 != null) for (CharSequence c : ls0) sig.append(c).append('\n');
                sig.append('|').append(picture0 != null);
                if (picture0 != null) sig.append(stableBitmapSig(picture0));
                sig.append('|').append(ex.get(EXTRA_MESSAGES) != null);
                // 头像（大图标）变化时需要重建，才能把新头像换到主图标位。
                // 不能用 getGenerationId()：getActiveNotifications() 每次返回的是新反序列化的 Bitmap 对象，
                // generationId/identityHashCode 每次都不同 → styleSig 永远不等于上一份 → 每次都误判为“结构变了”。
                Object li0 = ex.get(EXTRA_LARGE_ICON_BIG);
                if (li0 == null) li0 = ex.get(EXTRA_LARGE_ICON);
                sig.append("|li=");
                if (li0 instanceof android.graphics.Bitmap) {
                    sig.append(stableBitmapSig((android.graphics.Bitmap) li0));
                } else if (li0 != null) {
                    sig.append(li0.getClass().getName());
                }
                sig.append("|cat=").append(n.category);
            item.styleSig = sig.toString();
            }
            CharSequence tpl = ex.getCharSequence(EXTRA_TEMPLATE);
            item.template = tpl != null ? tpl.toString() : "";
            item.progressMax = ex.getInt(EXTRA_PROGRESS_MAX, 0);
            item.progress = ex.getInt(EXTRA_PROGRESS, 0);
            // 与原生 handleProgressBar 一致：hasProgress = progressMax != 0 || indeterminate。
            // 不少应用会带 progress=0/progressMax=0/indeterminate=false 的占位 extras，
            // 这种不能当成不确定进度条（否则 QQ 等普通通知底部会多出一根假进度条）。
            item.progressIndeterminate = ex.getBoolean(EXTRA_PROGRESS_INDETERMINATE, false);
            if (!ex.containsKey(EXTRA_PROGRESS)) {
                item.progress = -1;
                item.progressMax = 0;
            }
            // 图片
            item.bigPicture = picture0;
            // 优先取展开态大图标（android.largeIcon.big）；原生通知右侧头像/大图多来自这里。
            Object li = ex.get(EXTRA_LARGE_ICON_BIG);
            if (li == null) li = ex.get(EXTRA_LARGE_ICON);
            if (li != null) {
                if (li instanceof android.graphics.Bitmap) item.largeIcon = (android.graphics.Bitmap) li;
                else if (li instanceof android.graphics.drawable.Icon) {
                    try {
                        Context cx = context;
                        if (cx != null) {
                            Drawable dw = ((android.graphics.drawable.Icon) li).loadDrawable(cx);
                            if (dw instanceof android.graphics.drawable.BitmapDrawable) {
                                item.largeIcon = ((android.graphics.drawable.BitmapDrawable) dw).getBitmap();
                            }
                        }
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
            // 媒体通知：优先使用 MediaSession 的元数据/播放态/时长；无会话时退回通知文本与 actions。
            Object tokenObj = ex.get(EXTRA_MEDIA_SESSION);
            if (tokenObj instanceof MediaSession.Token) {
                item.mediaToken = (MediaSession.Token) tokenObj;
            }
            boolean mediaTemplate = item.template != null && item.template.contains("MediaStyle");
            item.isMedia = mediaTemplate || item.mediaToken != null;
            if (item.isMedia) {
                item.mediaTitle = item.title;
                item.mediaText = item.text;
                fillMediaSession(item);
                if (item.actions != null) {
                    for (Item.ActionInfo ai : item.actions) {
                        Log.i(TAG, "media action title=" + ai.title + " icon="
                                + (ai.icon == null ? "null" : ai.icon + " type=" + ai.icon.getType())
                                + " pi=" + (ai.pi != null));
                    }
                }
                if (TextUtils.isEmpty(item.mediaTitle)) item.mediaTitle = item.title;
                if (TextUtils.isEmpty(item.mediaText)) item.mediaText = item.text;
                item.styleSig = item.styleSig + "|media=" + item.mediaPlaying + ':' + item.mediaStateKnown
                        + '|' + item.mediaDurationMs + '|' + item.mediaTitle + '|' + item.mediaText
                        + '|' + item.mediaAlbum;
                if (item.mediaCustomActionIcons != null) {
                    for (Map.Entry<String, Integer> icon : item.mediaCustomActionIcons.entrySet()) {
                        item.styleSig += "|cai=" + icon.getKey() + ':' + icon.getValue();
                    }
                }
            }
            Log.i(TAG, "rich " + item.key + " tpl=" + item.template
                    + " cat=" + n.category + " largeIcon=" + (item.largeIcon != null)
                    + " actions=" + (item.actions == null ? 0 : item.actions.size())
                    + " reply=" + item.hasReply + " big=" + (item.bigPicture != null)
                    + " prog=" + item.progress + "/" + item.progressMax
                    + " lines=" + (item.textLines == null ? 0 : item.textLines.length)
                    + " msgs=" + (item.messages == null ? 0 : item.messages.size())
                    + " media=" + item.isMedia + " dur=" + item.mediaDurationMs
                    + " pos=" + item.mediaPositionMs + " speed=" + item.mediaSpeed
                    + " playing=" + item.mediaPlaying + " stateKnown=" + item.mediaStateKnown
                    + " token=" + (item.mediaToken != null)
                    + " mediaTitle=" + item.mediaTitle + " mediaText=" + item.mediaText
                    + " album=" + item.mediaAlbum);
        } catch (Throwable t) {
            Log.w(TAG, "fillRich failed", t);
        }
    }

    /** 读取媒体会话的歌曲信息、时长、当前播放位置与播放倍率（仅自绘进度/切歌按钮使用）。 */
    private static void fillMediaSession(Item item) {
        Context ctx = context;
        MediaSession.Token token = item.mediaToken;
        if (ctx == null || token == null) return;
        try {
            MediaController mc = new MediaController(mediaControllerContext(ctx), token);
            MediaMetadata md = mc.getMetadata();
            if (md != null) {
                CharSequence title = md.getText(MediaMetadata.METADATA_KEY_TITLE);
                if (TextUtils.isEmpty(title)) title = md.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
                if (!TextUtils.isEmpty(title)) item.mediaTitle = title.toString();

                CharSequence artist = md.getText(MediaMetadata.METADATA_KEY_ARTIST);
                if (TextUtils.isEmpty(artist)) artist = md.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
                if (TextUtils.isEmpty(artist)) artist = md.getText(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION);
                if (!TextUtils.isEmpty(artist)) item.mediaText = artist.toString();

                CharSequence album = md.getText(MediaMetadata.METADATA_KEY_ALBUM);
                if (!TextUtils.isEmpty(album)) item.mediaAlbum = album.toString();
                long duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
                if (duration > 0) item.mediaDurationMs = duration;
                // 通知的 largeIcon 经常被通知系统压成小图；安卓全卡片背景必须优先使用
                // MediaSession 提供的原始专辑图，只有拿不到或更小时才保留通知图标。
                String artSig = item.pkg + '\u0000' + item.mediaTitle + '\u0000'
                        + item.mediaText + '\u0000' + item.mediaDurationMs;
                android.graphics.Bitmap art = null;
                if (cachedMediaArtwork != null && !cachedMediaArtwork.isRecycled()
                        && artSig.equals(cachedMediaArtworkSig)) {
                    art = cachedMediaArtwork;
                } else {
                    art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                    if (art == null) art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                    if (art != null) {
                        cachedMediaArtwork = art;
                        cachedMediaArtworkSig = artSig;
                    }
                }
                if (art != null) {
                    int oldW = item.largeIcon == null ? 0 : item.largeIcon.getWidth();
                    int oldH = item.largeIcon == null ? 0 : item.largeIcon.getHeight();
                    Log.i(TAG, "media artwork pkg=" + item.pkg + " session=" + art.getWidth() + "x" + art.getHeight()
                            + " notificationLarge=" + oldW + "x" + oldH);
                    if (item.largeIcon == null || art.getWidth() > oldW * 3 / 2
                            || art.getHeight() > oldH * 3 / 2) {
                        item.largeIcon = art;
                    }
                }
            }
            PlaybackState ps = mc.getPlaybackState();
            if (ps != null) {
                item.mediaStateKnown = true;
                item.mediaPositionMs = Math.max(0, ps.getPosition());
                item.mediaSpeed = ps.getPlaybackSpeed();
                item.mediaUpdateRealtime = SystemClock.elapsedRealtime();
                // PlaybackState.state is authoritative. Apps may keep a stale
                // positive playbackSpeed while reporting STATE_PAUSED; using
                // speed as an OR branch made paused media look like it was
                // still playing and advancing its progress.
                item.mediaPlaying = ps.getState() == PlaybackState.STATE_PLAYING;
                try {
                    List<PlaybackState.CustomAction> cas = ps.getCustomActions();
                    if (cas != null) {
                        for (PlaybackState.CustomAction ca : cas) {
                            Log.i(TAG, "media session custom action name=" + ca.getName()
                                    + " icon=" + ca.getIcon() + " action=" + ca.getAction());
                            if (ca.getName() != null && ca.getIcon() != 0) {
                                if (item.mediaCustomActionIcons == null) {
                                    item.mediaCustomActionIcons = new HashMap<>();
                                }
                                item.mediaCustomActionIcons.put(ca.getName().toString(), ca.getIcon());
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "read media session failed pkg=" + item.pkg, t);
        }
        if (!item.mediaStateKnown && item.actions != null) {
            // 极少数应用不返回 PlaybackState：只作为图标判断的兜底。
            for (Item.ActionInfo ai : item.actions) {
                String t = ai == null || ai.title == null ? "" : ai.title.trim().toLowerCase();
                if (t.contains("暂停") || t.equals("pause")) {
                    item.mediaPlaying = true;
                    break;
                }
            }
        }
    }

    /** 当前媒体播放位置（毫秒）：快照位置 + 经过时间 × 播放倍率。 */
    static long currentMediaPosition(Item item) {
        if (item == null) return 0;
        long pos = item.mediaPositionMs;
        if (item.mediaPlaying && item.mediaUpdateRealtime > 0L) {
            long elapsed = Math.max(0L, SystemClock.elapsedRealtime() - item.mediaUpdateRealtime);
            float speed = item.mediaSpeed > 0f ? item.mediaSpeed : 1f;
            pos += (long) (elapsed * (double) speed);
        }
        if (item.mediaDurationMs > 0L) pos = Math.min(pos, item.mediaDurationMs);
        return Math.max(0L, pos);
    }

    /** 通知没有可点的播放/暂停动作时的会话兜底。 */
    static boolean mediaPlayPause(Item item) {
        Context ctx = context;
        if (ctx == null || item == null || item.mediaToken == null) return false;
        try {
            MediaController.TransportControls tc = new MediaController(
                    mediaControllerContext(ctx), item.mediaToken).getTransportControls();
            if (tc == null) return false;
            if (item.mediaPlaying) tc.pause();
            else tc.play();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "media play/pause failed", t);
            return false;
        }
    }

    static boolean mediaSkip(Item item, boolean next) {
        Context ctx = context;
        if (ctx == null || item == null || item.mediaToken == null) return false;
        try {
            MediaController.TransportControls tc = new MediaController(
                    mediaControllerContext(ctx), item.mediaToken).getTransportControls();
            if (tc == null) return false;
            if (next) tc.skipToNext();
            else tc.skipToPrevious();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "media skip failed", t);
            return false;
        }
    }

    static boolean mediaSeekTo(Item item, long positionMs) {
        Context ctx = context;
        if (ctx == null || item == null || item.mediaToken == null) return false;
        try {
            MediaController.TransportControls tc = new MediaController(
                    mediaControllerContext(ctx), item.mediaToken).getTransportControls();
            if (tc == null) return false;
            tc.seekTo(Math.max(0L, positionMs));
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "media seek failed", t);
            return false;
        }
    }

    private static String resolveAppLabel(PackageManager pm, String pkg) {
        String cached = APP_LABEL_CACHE.get(pkg);
        if (cached != null) return cached;
        try {
            String label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
            APP_LABEL_CACHE.put(pkg, label);
            return label;
        } catch (Throwable t) {
            return pkg;
        }
    }

    private static Drawable resolveAppIcon(PackageManager pm, String pkg) {
        Drawable cached = APP_ICON_CACHE.get(pkg);
        if (cached != null) return cached;
        try {
            Drawable icon = pm.getApplicationIcon(pkg);
            if (icon != null) APP_ICON_CACHE.put(pkg, icon);
            return icon;
        } catch (Throwable t) {
            return null;
        }
    }

    static void open(Item item) {
        if (item == null || item.sbn == null) return;
        try {
            Notification n = item.sbn.getNotification();
            android.app.PendingIntent pi = n.contentIntent;
            Log.i(TAG, "open notification key=" + item.key + " pkg=" + item.pkg
                    + " flags=0x" + Integer.toHexString(n.flags)
                    + " autoCancel=" + ((n.flags & Notification.FLAG_AUTO_CANCEL) != 0));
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
        // 复刻原生「点击自动清除」：直接 send contentIntent 绕过了系统通知点击处理，
        // 需要自己按 Notification.FLAG_AUTO_CANCEL 取消通知（如应用商店的下载/更新通知）。
        try {
            Notification n = item.sbn == null ? null : item.sbn.getNotification();
            if (n != null && (n.flags & Notification.FLAG_AUTO_CANCEL) != 0) cancel(item);
        } catch (Throwable t) {
            Log.w(TAG, "auto-cancel notification failed", t);
        }
        collapsePanels();
    }

    /**
     * 该通知的目标是否真的能用小窗打开。
     * 优先用 MIUI/HyperOS 框架的 {@code MiuiMultiWindowUtils.packageSupportFreeform(Context, pkg)}
     * （内部会检查 freeform 黑名单、Activity resizeable 能力、横屏游戏/异常窗口策略等）。
     * 关键：目标包要从 contentIntent 解析（比如 Android 系统通知虽然来自 "android"，
     * 但打开目标是 com.android.settings，设置并不支持小窗，不能按通知包名判断）。
     */
    static boolean canOpenInSmallWindow(Item item) {
        if (item == null) return false;
        // 可回复通知（含 RemoteInput 的回复动作）不提供小窗打开/下拉小窗手势，
        // 也不显示 miniBar。入口在能力判断处统一关闭，列表“小窗打开”和模态 host 都会遵循。
        if (item.hasReply) return false;
        Context ctx = context;
        if (ctx == null) return false;
        String targetPkg = resolveSmallWindowTargetPackage(ctx, item);
        if (targetPkg == null || targetPkg.isEmpty()) return false;
        // packageSupportFreeform 对 android/com.android.systemui/com.android.settings 也会返回 true，
        // 但这些包没有可展示的小窗 Activity（android 通知尤其如此），原生也不会显示小窗横条。
        if ("android".equals(targetPkg) || "com.android.systemui".equals(targetPkg)
                || "com.android.settings".equals(targetPkg)) return false;
        try {
            Class<?> cls = Class.forName("android.util.MiuiMultiWindowUtils");
            java.lang.reflect.Method m = cls.getMethod("packageSupportFreeform", Context.class, String.class);
            Object r = m.invoke(null, ctx, targetPkg);
            boolean ok = Boolean.TRUE.equals(r);
            Log.i(TAG, "smallWindow capability notifyPkg=" + item.pkg + " target=" + targetPkg + " support=" + ok);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "MiuiMultiWindowUtils capability check failed: " + t);
        }
        // 反射失败时的保守回退：解析目标 Activity 的 resizeable 标记，系统设置/SystemUI 一律不显示。
        try {
            Intent intent = smallWindowTargetIntent(ctx, item);
            android.content.pm.ResolveInfo ri = intent == null ? null
                    : ctx.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri == null || ri.activityInfo == null) return false;
            String apkg = ri.activityInfo.packageName;
            if ("com.android.settings".equals(apkg) || "com.android.systemui".equals(apkg)
                    || "android".equals(apkg)) return false;
            // ActivityInfo.FLAG_RESIZEABLE_FOR_SCREENS = 1 << 12（SDK 桩中未公开该常量）
            return (ri.activityInfo.flags & 0x00001000) != 0;
        } catch (Throwable t) {
            Log.w(TAG, "small window fallback capability check failed", t);
            return false;
        }
    }

    private static Intent smallWindowTargetIntent(Context ctx, Item item) {
        try {
            PendingIntent pi = item.sbn != null && item.sbn.getNotification() != null
                    ? item.sbn.getNotification().contentIntent : null;
            if (pi != null) {
                // PendingIntent.getIntent() 是 @SystemApi，SDK 桩不可见，反射读取基础 Intent。
                java.lang.reflect.Method gi = PendingIntent.class.getMethod("getIntent");
                Object intent = gi.invoke(pi);
                if (intent instanceof Intent) return (Intent) intent;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (item.pkg != null) return ctx.getPackageManager().getLaunchIntentForPackage(item.pkg);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String resolveSmallWindowTargetPackage(Context ctx, Item item) {
        try {
            Intent intent = smallWindowTargetIntent(ctx, item);
            if (intent != null) {
                android.content.pm.ResolveInfo ri = ctx.getPackageManager()
                        .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
                if (ri != null && ri.activityInfo != null) return ri.activityInfo.packageName;
                if (intent.getPackage() != null) return intent.getPackage();
                if (intent.getComponent() != null) return intent.getComponent().getPackageName();
            }
        } catch (Throwable t) {
            Log.w(TAG, "resolve small window target failed", t);
        }
        return item.pkg;
    }

    private static final int MINI_WINDOW_PENDING_INTENT_LAUNCH_FLAGS = 0x18000100;
    private static final int MIUI_INTENT_FLAG_MINI_WINDOW = 256;

    /**
     * 阶段 4 的最小本地形变：把原生 ActivityOptions 的启动矩形（或推导出的矩形）
     * 作为唯一 targetRect，形变完成后才调用 send()。启动参数和形变动画终点共用同一份。
     */
    static final class MiniWindowLaunch {
        final String targetPkg;
        final android.graphics.Rect targetBounds;
        private final Context ctx;
        private final PendingIntent pendingIntent;
        private final Intent fillIn;
        private final Bundle options;

        MiniWindowLaunch(Context ctx, String targetPkg, PendingIntent pendingIntent,
                         Intent fillIn, Bundle options, android.graphics.Rect targetBounds) {
            this.ctx = ctx;
            this.targetPkg = targetPkg;
            this.pendingIntent = pendingIntent;
            this.fillIn = fillIn;
            this.options = options;
            this.targetBounds = targetBounds;
        }

        /** 形变结束后才真正发出原生小窗启动。 */
        boolean send() {
            try {
                pendingIntent.send(ctx, 0, fillIn, null, null, null, options);
                Log.i(TAG, "gestureSmallWindow native launch sent target=" + targetPkg
                        + " bounds=" + targetBounds);
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "gestureSmallWindow native launch send failed target=" + targetPkg, t);
                return false;
            }
        }

        /** 形变过程中/结束后手指拖动：同步搬运可见 target 与 ActivityOptions 的任务外框。 */
        void offsetTarget(int dx, int dy) {
            if (dx == 0 && dy == 0) return;
            targetBounds.offset(dx, dy);
            try {
                android.graphics.Rect taskBounds = readLaunchBounds(options);
                if (taskBounds != null) {
                    taskBounds.offset(dx, dy);
                    options.putParcelable(LAUNCH_BOUNDS_KEY, taskBounds);
                }
            } catch (Throwable t) {
                Log.w(TAG, "gestureSmallWindow offset launch bounds failed", t);
            }
        }
    }

    private static final String LAUNCH_BOUNDS_KEY = "android:activity.launchBounds";

    private static android.graphics.Rect readLaunchBounds(Bundle opts) {
        if (opts == null) return null;
        try {
            Object value = opts.get(LAUNCH_BOUNDS_KEY);
            if (!(value instanceof android.graphics.Rect)) {
                for (String key : opts.keySet()) {
                    if (key != null && key.contains("launchBounds")) {
                        Object alt = opts.get(key);
                        if (alt instanceof android.graphics.Rect) { value = alt; break; }
                    }
                }
            }
            if (value instanceof android.graphics.Rect) {
                android.graphics.Rect r = (android.graphics.Rect) value;
                if (r.width() > 0 && r.height() > 0) return new android.graphics.Rect(r);
            }
        } catch (Throwable t) {
            Log.w(TAG, "read launchBounds from ActivityOptions failed", t);
        }
        return null;
    }

    /** getActivityOptions 没带 launchBounds 时的兜底（原生优先路径；能读到 bounds 时不会使用）。 */
    private static android.graphics.Rect deriveFallbackLaunchBounds(Context ctx, Item item) {
        android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int sw = Math.max(1, dm.widthPixels);
        int sh = Math.max(1, dm.heightPixels);
        int w = Math.round(sw * 0.42f);
        int h = Math.round(sh * 0.62f);
        boolean landscape = w >= h;
        try {
            Intent intent = smallWindowTargetIntent(ctx, item);
            android.content.pm.ResolveInfo ri = intent == null ? null
                    : ctx.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            int orientation = ri == null || ri.activityInfo == null
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    : ri.activityInfo.screenOrientation;
            if (orientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    || orientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    || orientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE) {
                landscape = true;
            } else if (orientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    || orientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    || orientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT) {
                landscape = false;
            }
        } catch (Throwable ignored) {
        }
        if (landscape != (w >= h)) {
            int tmp = w; w = h; h = tmp;
            w = Math.min(w, sw); h = Math.min(h, sh);
        }
        w = Math.max(1, Math.min(w, sw));
        h = Math.max(1, Math.min(h, sh));
        int left = (sw - w) / 2;
        int top = Math.round((sh - h) * 0.28f);
        return new android.graphics.Rect(left, top, left + w, top + h);
    }

    /**
     * 阶段 4：取得启动参数但不发送。成功时返回带 targetBounds 的 MiniWindowLaunch；
     * 失败返回 null，由调用方退回阶段 3 的 launchMiniWindowFromGesture（含它的旧小窗回退）。
     */
    static MiniWindowLaunch prepareMiniWindowLaunch(Item item) {
        if (item == null) return null;
        Context ctx = context;
        if (ctx == null) return null;
        String targetPkg = null;
        PendingIntent pi = null;
        try {
            targetPkg = resolveSmallWindowTargetPackage(ctx, item);
        } catch (Throwable t) {
            Log.w(TAG, "gestureSmallWindow target resolve failed", t);
        }
        try {
            if (item.sbn != null && item.sbn.getNotification() != null) {
                pi = item.sbn.getNotification().contentIntent;
            }
        } catch (Throwable t) {
            Log.w(TAG, "gestureSmallWindow contentIntent read failed", t);
        }
        if (targetPkg == null || targetPkg.isEmpty() || pi == null) {
            Log.w(TAG, "gestureSmallWindow native prerequisites missing target=" + targetPkg
                    + " hasContentIntent=" + (pi != null));
            return null;
        }
        try {
            return buildNativeMiniWindowLaunch(ctx, item, targetPkg, pi);
        } catch (Throwable t) {
            Log.w(TAG, "gestureSmallWindow prepare failed target=" + targetPkg, t);
            return null;
        }
    }

    /**
     * 原 launchNativeMiniWindow 的参数准备部分。先读 getActivityOptions bundle 里的 launchBounds；
     * 缺失时按目标方向推导并 setLaunchBounds 写回同一 ActivityOptions。末尾才交给 send()。
     */
    private static MiniWindowLaunch buildNativeMiniWindowLaunch(Context ctx, Item item,
            String targetPkg, PendingIntent pi) throws Throwable {
        Class<?> utils = Class.forName("android.util.MiuiMultiWindowUtils");
        Object raw = utils.getMethod("getActivityOptions", Context.class, String.class,
                boolean.class, boolean.class).invoke(null, ctx, targetPkg, true, false);
        if (!(raw instanceof android.app.ActivityOptions)) {
            Log.w(TAG, "gestureSmallWindow getActivityOptions returned null/non-ActivityOptions target="
                    + targetPkg + " value=" + raw);
            return null;
        }
        android.app.ActivityOptions ao = (android.app.ActivityOptions) raw;
        try {
            ao.getClass().getMethod("setFreeformAnimation", boolean.class).invoke(ao, false);
        } catch (Throwable t) {
            Log.w(TAG, "gestureSmallWindow setFreeformAnimation failed", t);
        }
        // 不用 RemoteTransition 强行跳过 OPEN transition：MIUI 的 MiuiFreeformModeAnimation
        // 除了做缩放，还负责把顶部三点/底部小横条等 freeform caption SurfaceControl 移到位。
        // 接管 transition 后 app 能直接显示，但这些 caption 会停在屏幕左上/左下且无控件可改。
        // 现在让原生过渡照常跑，在它后面用已经到达 targetBounds 的 ModalHost 占位罩住，
        // 等原生过渡完成后再淡出占位（见 afterMiniWindowMorph），用户看不到自带展开动画。
        if (!isTargetInSystemUiArray(ctx, "config_miniWindowActivityOptionsSpecialList", targetPkg)) {
            try {
                ao.getClass().getMethod("setPendingIntentLaunchFlags", int.class)
                        .invoke(ao, MINI_WINDOW_PENDING_INTENT_LAUNCH_FLAGS);
            } catch (Throwable t) {
                Log.w(TAG, "gestureSmallWindow setPendingIntentLaunchFlags failed", t);
            }
        }
        Bundle opts = ao.toBundle();
        if (opts == null) return null;
        android.graphics.Rect bounds = readLaunchBounds(opts);
        if (bounds == null) {
            bounds = deriveFallbackLaunchBounds(ctx, item);
            try {
                ao.setLaunchBounds(bounds);
                Bundle rebuilt = ao.toBundle();
                if (rebuilt != null) opts = rebuilt;
                android.graphics.Rect round = readLaunchBounds(opts);
                if (round != null) bounds = round;
                Log.i(TAG, "gestureSmallWindow launchBounds fallback set bounds=" + bounds);
            } catch (Throwable t) {
                Log.w(TAG, "gestureSmallWindow setLaunchBounds fallback failed", t);
            }
        } else {
            Log.i(TAG, "gestureSmallWindow launchBounds native=" + bounds);
        }
        // MIUI freeform 的 launchBounds 是任务外框（例如 1155x2063），实际小窗还会按
        // ActivityOptionsInjector.mFreeformScale（本机 0.8571055）从左上角缩成可见窗口
        // （约 990x1768）。本地形变的终点必须用同一可见 rect；若直接用任务外框会右/下偏大。
        try {
            Object injector = android.app.ActivityOptions.class
                    .getMethod("getActivityOptionsInjector").invoke(ao);
            if (injector != null) {
                Object scaleObj = injector.getClass().getMethod("getFreeformScale").invoke(injector);
                float scale = scaleObj instanceof Float ? (Float) scaleObj : 1f;
                if (scale > 0f && scale < 1f) {
                    int vw = Math.max(1, Math.round(bounds.width() * scale));
                    int vh = Math.max(1, Math.round(bounds.height() * scale));
                    bounds = new android.graphics.Rect(bounds.left, bounds.top,
                            bounds.left + vw, bounds.top + vh);
                    Log.i(TAG, "gestureSmallWindow freeformScale=" + scale
                            + " visibleTarget=" + bounds);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "gestureSmallWindow read freeformScale failed", t);
        }
        // 与原生 launchMiniWindowActivity 的 bundle.putInt 完全一致；Android 14+ 用它允许后台启动。
        opts.putInt("android.pendingIntent.backgroundActivityAllowed", 1);
        // MIUI 小窗自带的展开/缩放 transition 仍会由 WMC 默认跑；ActivityOptions.ANIM_NONE=0
        // 通过标准 bundle key 覆盖 mAnimationType，让 app 直接出现在我们已画好的 targetBounds。
        opts.putInt("android:activity.animType", 0);
        Intent fillIn = new Intent();
        if (!isTargetInSystemUiArray(ctx, "config_miniWindowIntentFlagsSpecialList", targetPkg)) {
            fillIn.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            try {
                Intent.class.getMethod("addMiuiFlags", int.class)
                        .invoke(fillIn, MIUI_INTENT_FLAG_MINI_WINDOW);
            } catch (Throwable t) {
                Log.w(TAG, "gestureSmallWindow addMiuiFlags failed", t);
            }
        }
        return new MiniWindowLaunch(ctx, targetPkg, pi, fillIn, opts, bounds);
    }

    /**
     * 阶段 3：下拉 miniBar 达到阈值后的原生小窗启动。
     *
     * 对应 AppMiniWindowManagerImpl$launchMiniWindowActivity$1 中与窗口打开有关的部分：
     * 反射 MiuiMultiWindowUtils.getActivityOptions → setFreeformAnimation(false) →
     * 按 SystemUI 的两个资源白名单决定是否设置 PendingIntent launch flags / MIUI intent flags →
     * contentIntent.send(..., ActivityOptions bundle)。远程窗口动画属于阶段 4，这里不创建。
     *
     * 原生路径不可用时回退到原来的「小窗打开」菜单路径，确保不会回归。
     */
    static boolean launchMiniWindowFromGesture(Item item) {
        if (item == null) return false;
        Context ctx = context;
        if (ctx == null) return false;
        String targetPkg = null;
        PendingIntent pi = null;
        try {
            targetPkg = resolveSmallWindowTargetPackage(ctx, item);
        } catch (Throwable t) {
            Log.w(TAG, "gestureSmallWindow target resolve failed", t);
        }
        try {
            if (item.sbn != null && item.sbn.getNotification() != null) {
                pi = item.sbn.getNotification().contentIntent;
            }
        } catch (Throwable t) {
            Log.w(TAG, "gestureSmallWindow contentIntent read failed", t);
        }
        boolean nativeLaunched = false;
        if (targetPkg != null && !targetPkg.isEmpty() && pi != null) {
            try {
                nativeLaunched = launchNativeMiniWindow(ctx, item, targetPkg, pi);
            } catch (Throwable t) {
                Log.w(TAG, "gestureSmallWindow native launch failed target=" + targetPkg, t);
            }
        } else {
            Log.w(TAG, "gestureSmallWindow native prerequisites missing target=" + targetPkg
                    + " hasContentIntent=" + (pi != null));
        }
        if (nativeLaunched) return true;
        Log.w(TAG, "gestureSmallWindow fallback to existing openInSmallWindow pkg=" + item.pkg);
        boolean fallbackLaunched = openInSmallWindowInternal(item, false);
        Log.i(TAG, "gestureSmallWindow fallback launched=" + fallbackLaunched + " pkg=" + item.pkg);
        return fallbackLaunched;
    }

    /**
     * 原生 launchMiniWindowActivity 的 ActivityOptions/PendingIntent 部分。
     * 本方法只负责“成功发出启动”；远程动画与动画结束后的收尾由调用方处理。
     */
    private static boolean launchNativeMiniWindow(Context ctx, Item item, String targetPkg,
            PendingIntent pi) throws Throwable {
        Class<?> utils = Class.forName("android.util.MiuiMultiWindowUtils");
        Object raw = utils.getMethod("getActivityOptions", Context.class, String.class,
                boolean.class, boolean.class).invoke(null, ctx, targetPkg, true, false);
        if (!(raw instanceof android.app.ActivityOptions)) {
            Log.w(TAG, "gestureSmallWindow getActivityOptions returned null/non-ActivityOptions target="
                    + targetPkg + " value=" + raw);
            return false;
        }
        android.app.ActivityOptions ao = (android.app.ActivityOptions) raw;
        try {
            ao.getClass().getMethod("setFreeformAnimation", boolean.class).invoke(ao, false);
        } catch (Throwable t) {
            Log.w(TAG, "gestureSmallWindow setFreeformAnimation failed", t);
        }
        if (!isTargetInSystemUiArray(ctx, "config_miniWindowActivityOptionsSpecialList", targetPkg)) {
            try {
                ao.getClass().getMethod("setPendingIntentLaunchFlags", int.class)
                        .invoke(ao, MINI_WINDOW_PENDING_INTENT_LAUNCH_FLAGS);
            } catch (Throwable t) {
                Log.w(TAG, "gestureSmallWindow setPendingIntentLaunchFlags failed", t);
            }
        }
        Bundle opts = ao.toBundle();
        if (opts == null) return false;
        // 与原生 launchMiniWindowActivity 的 bundle.putInt 完全一致；Android 14+ 用它允许后台启动。
        opts.putInt("android.pendingIntent.backgroundActivityAllowed", 1);

        Intent fillIn = new Intent();
        if (!isTargetInSystemUiArray(ctx, "config_miniWindowIntentFlagsSpecialList", targetPkg)) {
            fillIn.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            try {
                Intent.class.getMethod("addMiuiFlags", int.class)
                        .invoke(fillIn, MIUI_INTENT_FLAG_MINI_WINDOW);
            } catch (Throwable t) {
                Log.w(TAG, "gestureSmallWindow addMiuiFlags failed", t);
            }
        }
        pi.send(ctx, 0, fillIn, null, null, null, opts);
        Log.i(TAG, "gestureSmallWindow native launch sent target=" + targetPkg
                + " pkg=" + item.pkg + " flags=" + fillIn.getFlags());
        return true;
    }

    /**
     * 读取 SystemUI 的字符串数组资源（两个原生 ResourceCache 白名单同源）。
     * DataStore.context 未必持有 SystemUI 资源表，找不到时改用 SystemUI package context 再查。
     * 资源或数组不可读时按“不在列表”处理：更接近原生普通路径，并放弃设置这些附加 flags。
     */
    private static boolean isTargetInSystemUiArray(Context ctx, String name, String targetPkg) {
        if (ctx == null || targetPkg == null) return false;
        try {
            Resources res = ctx.getResources();
            int id = res.getIdentifier(name, "array", "com.android.systemui");
            if (id == 0) {
                Context sysui = ctx.createPackageContext("com.android.systemui",
                        Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
                res = sysui.getResources();
                id = res.getIdentifier(name, "array", "com.android.systemui");
            }
            if (id == 0) return false;
            String[] values = res.getStringArray(id);
            if (values == null) return false;
            for (String value : values) {
                if (targetPkg.equals(value)) return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "gestureSmallWindow resource array " + name + " failed", t);
        }
        return false;
    }

    /**
     * 管理菜单「小窗打开」：优先用通知 contentIntent，在 freeform/小窗窗口模式 + 指定 bounds 下启动；
     * 无 contentIntent 时回退为应用的 Launcher Intent。启动后收起控制中心。
     * setLaunchWindowingMode 是 @SystemApi（SDK 桩里没有），这里反射设置；即使失败，setLaunchBounds
     * 仍会让支持多窗口的应用以指定窗口尺寸打开。
     */
    static void openInSmallWindow(Item item) {
        openInSmallWindowInternal(item, true);
    }

    /** collapse 参数供 miniBar 手势路径复用；手势路径自己掌握收起面板时机。 */
    private static boolean openInSmallWindowInternal(Item item, boolean collapseAfter) {
        if (item == null) return false;
        Context ctx = context;
        Bundle opts = smallWindowOptions(ctx);
        Intent fillIn = new Intent();
        fillIn.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        boolean launched = false;
        try {
            PendingIntent pi = item.sbn != null && item.sbn.getNotification() != null
                    ? item.sbn.getNotification().contentIntent : null;
            if (pi != null && ctx != null) {
                if (opts != null) pi.send(ctx, 0, fillIn, null, null, null, opts);
                else pi.send(ctx, 0, fillIn, null, null, null);
                launched = true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "small window contentIntent failed", t);
        }
        if (!launched) {
            try {
                if (ctx != null && item.pkg != null) {
                    Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(item.pkg);
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
                        if (opts != null) ctx.startActivity(launch, opts);
                        else ctx.startActivity(launch);
                        launched = true;
                    }
                }
            } catch (Throwable t) {
                Log.e(TAG, "small window launcher fallback failed", t);
            }
        }
        Log.i(TAG, "openInSmallWindow pkg=" + item.pkg + " launched=" + launched);
        if (collapseAfter) collapsePanels();
        return launched;
    }

    private static Bundle smallWindowOptions(Context ctx) {
        if (ctx == null) return null;
        try {
            android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            int sw = Math.max(1, dm.widthPixels);
            int sh = Math.max(1, dm.heightPixels);
            int w = Math.round(sw * 0.42f);
            int h = Math.round(sh * 0.62f);
            int left = Math.round((sw - w) * 0.5f);
            int top = Math.round((sh - h) * 0.28f);
            android.app.ActivityOptions ao = android.app.ActivityOptions.makeBasic();
            if (Build.VERSION.SDK_INT >= 34) {
                ao.setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            }
            try {
                ao.setLaunchBounds(new android.graphics.Rect(left, top, left + w, top + h));
            } catch (Throwable t) {
                Log.w(TAG, "setLaunchBounds failed", t);
            }
            try {
                java.lang.reflect.Method m = android.app.ActivityOptions.class
                        .getMethod("setLaunchWindowingMode", int.class);
                m.invoke(ao, 5); // WindowConfiguration.WINDOWING_MODE_FREEFORM = 5
            } catch (Throwable t) {
                Log.w(TAG, "setLaunchWindowingMode reflection failed: " + t);
            }
            return ao.toBundle();
        } catch (Throwable t) {
            Log.w(TAG, "build small window options failed", t);
            return null;
        }
    }

    /**
     * 点击通知按钮。replyInput 非空 = 输入框发送的 RemoteInput 结果；否则是普通 action。
     * 流程对照原生 RemoteInputViewControllerImpl$onSendRemoteInputListener$1：
     * 新 Intent + FLAG_ACTIVITY_NEW_TASK → 只回填选中的 resultKey → RemoteInput.addResultsToIntent
     * → PendingIntent.send(..., ActivityOptions(BAL allowed))。
     */
    static void fireAction(Item item, Item.ActionInfo ai, android.app.RemoteInput replyInput, String replyText) {
        if (item == null || ai == null) return;
        try {
            Log.i(TAG, "fireAction key=" + item.key + " title=" + ai.title + " reply=" + (replyInput != null));
            if (ai.pi == null) {
                Log.w(TAG, "fireAction: action PendingIntent is null");
            } else if (replyInput != null) {
                android.content.Intent fillIn = new android.content.Intent();
                fillIn.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                android.os.Bundle res = new android.os.Bundle();
                res.putString(replyInput.getResultKey(), replyText == null ? "" : replyText);
                if (ai.remoteInputs != null && ai.remoteInputs.length > 0) {
                    android.app.RemoteInput.addResultsToIntent(ai.remoteInputs, fillIn, res);
                } else {
                    android.app.RemoteInput.addResultsToIntent(
                            new android.app.RemoteInput[]{replyInput}, fillIn, res);
                }
                android.app.RemoteInput.setResultsSource(fillIn, 0);
                Context ctx = context;
                if (ctx != null) {
                    ai.pi.send(ctx, 0, fillIn, null, null, null, actionOptions());
                } else {
                    ai.pi.send();
                }
            } else {
                Context ctx = context;
                if (ctx != null) ai.pi.send(ctx, 0, null, null, null, null, actionOptions());
                else ai.pi.send();
            }
        } catch (Throwable t) {
            Log.e(TAG, "fireAction failed", t);
        }
        // 点击通知按钮（普通 action 或 RemoteInput 回复）都不主动收起控制中心，
        // 由应用更新/清除通知后由列表刷新接管；避免用户点一下按钮面板就消失。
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

    /**
     * Cancel only notifications owned by one rendered group. A package may
     * contain several groups or unrelated notifications; group swipe must not
     * broaden into cancelPackage().
     */
    static void cancelKeys(java.util.Collection<String> keys) {
        NotificationListenerService l = listener;
        if (l == null || keys == null || keys.isEmpty()) return;
        for (String key : selectKeysForCancel(keys, snapshot())) {
            try {
                l.cancelNotification(key);
            } catch (Throwable t) {
                Log.w(TAG, "cancelKeys item failed key=" + key, t);
            }
        }
    }

    /** Pure key selection used by group-scoped cancel; app-wide actions bypass it. */
    static java.util.List<String> selectKeysForCancel(java.util.Collection<String> keys,
                                                     java.util.List<Item> items) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (keys == null || items == null) return out;
        java.util.Set<String> wanted = new java.util.HashSet<>(keys);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Item item : items) {
            if (item == null || !item.clearable || item.key == null
                    || !wanted.contains(item.key) || !seen.add(item.key)) continue;
            out.add(item.key);
        }
        return out;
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
                    android.app.NotificationChannel ch = null;
                    // 原生 NotificationInfo.UpdateImportanceRunnable 是读取已有 channel，
                    // setImportance(NONE) + lockFields(USER_LOCKED_IMPORTANCE=4) 后更新；
                    // 不能新建同名 channel，否则会把原通道的名称/描述/震动等配置一并覆盖掉。
                    try {
                        int userId = item.sbn.getUserId();
                        Object got = invoke(nm, "getNotificationChannel",
                                context.getPackageName(), Integer.valueOf(userId),
                                item.pkg, channelId);
                        if (got instanceof android.app.NotificationChannel) {
                            ch = (android.app.NotificationChannel) got;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "getNotificationChannel(INM) failed: " + t);
                    }
                    if (ch == null) {
                        try {
                            android.app.NotificationManager publicNm =
                                    (android.app.NotificationManager)
                                            context.getSystemService(Context.NOTIFICATION_SERVICE);
                            if (publicNm != null) {
                                ch = publicNm.getNotificationChannel(item.pkg, channelId);
                                if (ch == null) ch = publicNm.getNotificationChannel(channelId);
                            }
                        } catch (Throwable t) {
                            Log.w(TAG, "getNotificationChannel(public) failed: " + t);
                        }
                    }
                    if (ch == null) {
                        Log.w(TAG, "disableChannel channel not found " + item.pkg + "/" + channelId);
                        return false;
                    }
                    ch.setImportance(android.app.NotificationManager.IMPORTANCE_NONE);
                    try {
                        invoke(ch, "lockFields", Integer.valueOf(4));
                    } catch (Throwable t) {
                        Log.w(TAG, "NotificationChannel.lockFields failed: " + t);
                    }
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

    /** 当前通知所属通道的用户可见名称（用于「禁用频道通知」确认文案）。 */
    static String channelName(Item item) {
        if (item == null || item.sbn == null) return null;
        Notification n = item.sbn.getNotification();
        if (n == null) return null;
        String channelId = Build.VERSION.SDK_INT >= 26 ? n.getChannelId() : null;
        if (TextUtils.isEmpty(channelId)) return null;
        try {
            Object nm = notifManager();
            if (nm != null && context != null) {
                try {
                    Object got = invoke(nm, "getNotificationChannel",
                            context.getPackageName(), Integer.valueOf(item.sbn.getUserId()),
                            item.pkg, channelId);
                    if (got instanceof android.app.NotificationChannel) {
                        CharSequence name = ((android.app.NotificationChannel) got).getName();
                        if (!TextUtils.isEmpty(name)) return name.toString();
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "channelName(INM) failed: " + t);
                }
                try {
                    android.app.NotificationManager publicNm =
                            (android.app.NotificationManager)
                                    context.getSystemService(Context.NOTIFICATION_SERVICE);
                    if (publicNm != null) {
                        android.app.NotificationChannel ch =
                                publicNm.getNotificationChannel(item.pkg, channelId);
                        if (ch != null && !TextUtils.isEmpty(ch.getName())) {
                            return ch.getName().toString();
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "channelName(public) failed: " + t);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "channelName failed: " + t);
        }
        return null;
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

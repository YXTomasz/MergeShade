package com.yxtomasz.mergeshade;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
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
    private static final Map<String, String> APP_LABEL_CACHE = new HashMap<>();
    private static final Map<String, Drawable> APP_ICON_CACHE = new HashMap<>();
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
            // 媒体播放控件始终排在通知列表最上方，不被其他常驻/普通通知压到下面。
            if (a.isMedia != b.isMedia) return a.isMedia ? -1 : 1;
            if (a.ongoing != b.ongoing) return a.ongoing ? -1 : 1;
            return Long.compare(b.time, a.time);
        });
        Set<String> keys = new HashSet<>();
        for (Item it : out) {
            if (it != null && it.key != null) keys.add(it.key);
        }
        lastSnapshotKeys = keys;
        return out;
    }

    /** 从 Notification 里提取富样式数据（按钮/图片/回复/进度/媒体/多行）。 */
    private static void fillRich(Item item, Notification n, Bundle ex) {
        try {
            item.category = n.category;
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
                // 只把“是否显示进度条”纳入结构签名；当前值/最大值/确定态属于实时内容，
                // 由 NotificationOverlayView 原位刷新，不能因为进度数字变化就重建整张列表。
                int pv0 = ex.getInt(EXTRA_PROGRESS, -1);
                int pm0 = ex.getInt(EXTRA_PROGRESS_MAX, 0);
                boolean ind0 = ex.getBoolean(EXTRA_PROGRESS_INDETERMINATE, false);
                sig.append("|prog=").append(pv0 >= 0 && (pm0 > 0 || ind0));
                CharSequence[] ls0 = ex.getCharSequenceArray(EXTRA_TEXT_LINES);
                sig.append('|').append(ls0 == null ? 0 : ls0.length);
                if (ls0 != null) for (CharSequence c : ls0) sig.append(c).append('\n');
                sig.append('|').append(ex.containsKey(EXTRA_PICTURE));
                sig.append('|').append(ex.get(EXTRA_MESSAGES) != null);
                Object p0 = ex.get(EXTRA_PICTURE);
                if (p0 instanceof android.graphics.Bitmap) sig.append(((android.graphics.Bitmap) p0).getGenerationId());
                // 头像（大图标）变化时需要重建，才能把新头像换到主图标位；generationId 能感知 Bitmap 被改写。
                Object li0 = ex.get(EXTRA_LARGE_ICON_BIG);
                if (li0 == null) li0 = ex.get(EXTRA_LARGE_ICON);
                sig.append("|li=");
                if (li0 instanceof android.graphics.Bitmap) {
                    sig.append(((android.graphics.Bitmap) li0).getGenerationId());
                } else if (li0 != null) {
                    sig.append(li0.getClass().getName()).append('@').append(System.identityHashCode(li0));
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
            Object pic = ex.get(EXTRA_PICTURE);
            if (pic instanceof android.graphics.Bitmap) item.bigPicture = (android.graphics.Bitmap) pic;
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
                item.mediaPlaying = ps.getState() == PlaybackState.STATE_PLAYING
                        || ps.getPlaybackSpeed() > 0.01f;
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
        if (item.mediaSpeed > 0f && item.mediaUpdateRealtime > 0L) {
            long elapsed = Math.max(0L, SystemClock.elapsedRealtime() - item.mediaUpdateRealtime);
            pos += (long) (elapsed * (double) item.mediaSpeed);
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
        Context ctx = context;
        if (ctx == null) return false;
        String targetPkg = resolveSmallWindowTargetPackage(ctx, item);
        if (targetPkg == null || targetPkg.isEmpty()) return false;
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

    /**
     * 管理菜单「小窗打开」：优先用通知 contentIntent，在 freeform/小窗窗口模式 + 指定 bounds 下启动；
     * 无 contentIntent 时回退为应用的 Launcher Intent。启动后收起控制中心。
     * setLaunchWindowingMode 是 @SystemApi（SDK 桩里没有），这里反射设置；即使失败，setLaunchBounds
     * 仍会让支持多窗口的应用以指定窗口尺寸打开。
     */
    static void openInSmallWindow(Item item) {
        if (item == null) return;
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
        collapsePanels();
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

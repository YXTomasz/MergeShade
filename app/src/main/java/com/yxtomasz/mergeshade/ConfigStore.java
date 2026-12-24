package com.yxtomasz.mergeshade;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 用户 data 配置文件读写（App 进程内）：
 * /data/user/0/com.yxtomasz.mergeshade/files/mergeshade_config.json
 *
 * 字段：
 *   version                   配置版本
 *   app_started               App 是否启动过
 *   app_started_at            App 首次/最近启动时间
 *   detect_requested          首次启动 App 后置 true：请求 SystemUI 在横/竖屏各检测一次右边距
 *                             （检测结果只写回本文件，不实时改变当前布局；两次都记录后
 *                             清除该标记并自动重启 SystemUI，启动时读取固定值）
 *   right_margin_landscape    横屏时右侧控制中心卡片的右边距（px），-1 未记录
 *   right_margin_portrait     竖屏时同上，-1 未记录
 *   list_top_inset_portrait   竖屏通知列表顶部额外缩进（px，0 合法）；只增加左侧列表内部
 *                             scrollView.topPadding，右侧原生磁贴保持原位
 *   list_top_inset_landscape  横屏同上
 *   旧版 tile_top_margin_* 是“把右侧原生 main_panel 平移到左侧测量值”的绝对值；
 *   v4 起迁移为 0 并删除，绝不再用它移动右侧。
 *   updated_at                最近一次由控制中心写入的时间
 *
 * 后续若做自定义 UI，直接读写这个 JSON 即可。
 */
final class ConfigStore {
    private static final String TAG = "MergeShade";

    static final String FILE_NAME = "mergeshade_config.json";
    static final String KEY_LANDSCAPE = "right_margin_landscape";
    static final String KEY_PORTRAIT = "right_margin_portrait";
    static final String KEY_TOP_LANDSCAPE = "top_margin_landscape";
    static final String KEY_TOP_PORTRAIT = "top_margin_portrait";
    /** 通知列表内部顶部额外缩进（px）：让左侧第一个通知块对齐右侧原生第一块磁贴，横竖屏分开。 */
    static final String KEY_LIST_INSET_LANDSCAPE = "list_top_inset_landscape";
    static final String KEY_LIST_INSET_PORTRAIT = "list_top_inset_portrait";
    /** 是否已按右侧原生磁贴实测定准；false 时只在下次完全展开校准一次，之后尊重用户手动编辑。 */
    static final String KEY_LIST_INSET_CALIBRATED_LANDSCAPE = "list_top_inset_calibrated_landscape";
    static final String KEY_LIST_INSET_CALIBRATED_PORTRAIT = "list_top_inset_calibrated_portrait";
    /** v3 及更早的旧字段：仅用于迁移清理，绝不再读取/应用。 */
    static final String LEGACY_KEY_TILE_TOP_LANDSCAPE = "tile_top_margin_landscape";
    static final String LEGACY_KEY_TILE_TOP_PORTRAIT = "tile_top_margin_portrait";
    static final String KEY_DETECT_REQUESTED = "detect_requested";
    /** 折叠通知：是否始终显示折叠标题栏（true=现在效果；false=仅展开时显示，同原生）。 */
    static final String KEY_SHOW_GROUP_HEADER_ALWAYS = "show_group_header_always";
    /** 单条通知长按进入管理态时，标题后是否显示 " [APP名]"。 */
    static final String KEY_SHOW_APP_NAME_ON_LONG_PRESS = "show_app_name_on_long_press";
    /**
     * 底部上滑退出控制中心策略：true（默认新逻辑）= 手势开始时列表还能继续往下滚则本次手势不触发退出；
     * false = 原有逻辑（底部越界达到阈值即可退出，不区分手势开始是否已在底部）。
     */
    static final String KEY_BOTTOM_EXIT_ONLY_AT_BOTTOM = "bottom_exit_only_at_bottom";
    /** 状态栏下滑是否在整个状态栏宽度内都进入控制中心（true=接管整条状态栏；false=系统原生热区）。 */
    static final String KEY_CONTROL_CENTER_FULL_STATUSBAR = "control_center_full_statusbar";
    /** 通知页左上角时间右侧是否显示当前通知总数量（false 时隐藏）。 */
    static final String KEY_SHOW_NOTIFICATION_COUNT = "show_notification_count";
    static final String KEY_EXPERIMENTAL_STACK = "experimental_stack";
    /** 越界拖动阻尼系数：通知实际移动距离 = 手指越界距离 × 该值；系统原生 0.4（越大越跟手、抵抗越小）。 */
    static final String KEY_OVERSCROLL_DRAG_FACTOR = "overscroll_drag_factor";
    static final double DEFAULT_OVERSCROLL_DRAG_FACTOR = 0.4d;
    /** 新手引导是否已完成（权限检测 → 获取边距 → 开始使用）。 */
    static final String KEY_GUIDE_COMPLETED = "guide_completed";
    /** SystemUI 侧模块对 App 探测广播的最近一次回应时间（毫秒时间戳），用于检测 LSPosed 作用域。 */
    static final String KEY_MODULE_PONG_AT = "module_pong_at";
    /** 最近一次横屏 / 竖屏边距检测完成的时间戳（检测成功 Toast 与状态判断用）。 */
    static final String KEY_MARGIN_LANDSCAPE_AT = "margin_landscape_at";
    static final String KEY_MARGIN_PORTRAIT_AT = "margin_portrait_at";
    /** IM 头像显示方式：0=不显示头像（普通应用图标），1=APP 图标位置（大头像+右下角应用角标），2=右侧（时间下方圆角方形头像）。 */
    static final String KEY_AVATAR_DISPLAY_MODE = "avatar_display_mode";
    static final int AVATAR_MODE_NONE = 0;
    static final int AVATAR_MODE_ICON = 1;
    static final int AVATAR_MODE_RIGHT = 2;
    /** 富样式开关（实验性，各自独立；只在 SystemUI 启动时读取一次）。 */
    static final String KEY_RICH_BUTTON = "rich_buttons";
    static final String KEY_RICH_REPLY = "rich_reply";
    static final String KEY_RICH_PICTURE = "rich_picture";
    static final String KEY_RICH_MEDIA = "rich_media";
    static final String KEY_RICH_PROGRESS = "rich_progress";
    static final String KEY_RICH_INBOX = "rich_inbox";
    static final String KEY_RICH_MESSAGING = "rich_messaging";
    /** 媒体控件风格：0=小米原生(旧)、1=安卓原生(旧)、2=基本功能、3=无元素、4=AOSP 2025。 */
    static final String KEY_MEDIA_CONTROL_STYLE = "media_control_style";
    static final int MEDIA_STYLE_MIUI = 0;
    static final int MEDIA_STYLE_ANDROID = 1;
    static final int MEDIA_STYLE_MINIMAL = 2;
    static final int MEDIA_STYLE_NONE = 3;
    static final int MEDIA_STYLE_TEMPLATE = 4;
    static final int VERSION = 4;

    private ConfigStore() {
    }

    static File file(Context ctx) {
        if (ctx == null) return null;
        File dir = ctx.getFilesDir();
        return dir == null ? null : new File(dir, FILE_NAME);
    }

    static JSONObject defaults() {
        JSONObject o = new JSONObject();
        try {
            o.put("version", VERSION);
            o.put("app_started", false);
            o.put(KEY_DETECT_REQUESTED, false);
            o.put(KEY_SHOW_GROUP_HEADER_ALWAYS, false);
            o.put(KEY_SHOW_APP_NAME_ON_LONG_PRESS, false);
            o.put(KEY_BOTTOM_EXIT_ONLY_AT_BOTTOM, true);
            o.put(KEY_CONTROL_CENTER_FULL_STATUSBAR, false);
            o.put(KEY_SHOW_NOTIFICATION_COUNT, false);
            o.put(KEY_EXPERIMENTAL_STACK, false);
            o.put(KEY_OVERSCROLL_DRAG_FACTOR, DEFAULT_OVERSCROLL_DRAG_FACTOR);
            o.put(KEY_GUIDE_COMPLETED, false);
            o.put(KEY_MODULE_PONG_AT, 0L);
            o.put(KEY_MARGIN_LANDSCAPE_AT, 0L);
            o.put(KEY_MARGIN_PORTRAIT_AT, 0L);
            o.put(KEY_AVATAR_DISPLAY_MODE, AVATAR_MODE_ICON);
            o.put(KEY_RICH_BUTTON, true);
            o.put(KEY_RICH_REPLY, true);
        o.put(KEY_RICH_PICTURE, false);
        o.put(KEY_RICH_MEDIA, false);
            o.put(KEY_RICH_PROGRESS, true);
        o.put(KEY_RICH_INBOX, false);
        o.put(KEY_RICH_MESSAGING, false);
            o.put(KEY_MEDIA_CONTROL_STYLE, MEDIA_STYLE_MINIMAL);
            o.put(KEY_LANDSCAPE, -1);
            o.put(KEY_PORTRAIT, -1);
            o.put(KEY_TOP_LANDSCAPE, -1);
            o.put(KEY_TOP_PORTRAIT, -1);
            o.put(KEY_LIST_INSET_LANDSCAPE, -1);
            o.put(KEY_LIST_INSET_PORTRAIT, -1);
            o.put(KEY_LIST_INSET_CALIBRATED_LANDSCAPE, false);
            o.put(KEY_LIST_INSET_CALIBRATED_PORTRAIT, false);
        } catch (Throwable ignored) {
        }
        return o;
    }

    static synchronized JSONObject load(Context ctx) {
        JSONObject o = null;
        File f = file(ctx);
        if (f != null && f.exists()) {
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] b = new byte[(int) f.length()];
                int n = in.read(b);
                if (n > 0) {
                    o = new JSONObject(new String(b, 0, n, StandardCharsets.UTF_8));
                }
            } catch (Throwable t) {
                Log.w(TAG, "read config failed", t);
            }
        }
        if (o == null) o = defaults();
        try {
            if (!o.has("version")) o.put("version", 1);
            if (!o.has("app_started")) o.put("app_started", false);
            if (!o.has(KEY_DETECT_REQUESTED)) o.put(KEY_DETECT_REQUESTED, false);
            int loadedVersion = o.optInt("version", 1);
            boolean legacyTileAlignment = loadedVersion < VERSION
                    || o.has(LEGACY_KEY_TILE_TOP_LANDSCAPE)
                    || o.has(LEGACY_KEY_TILE_TOP_PORTRAIT);
            if (!o.has(KEY_LANDSCAPE)) o.put(KEY_LANDSCAPE, -1);
            if (!o.has(KEY_PORTRAIT)) o.put(KEY_PORTRAIT, -1);
            if (!o.has(KEY_TOP_LANDSCAPE)) o.put(KEY_TOP_LANDSCAPE, -1);
            if (!o.has(KEY_TOP_PORTRAIT)) o.put(KEY_TOP_PORTRAIT, -1);
            boolean hadListInset = o.has(KEY_LIST_INSET_LANDSCAPE) || o.has(KEY_LIST_INSET_PORTRAIT);
            if (!o.has(KEY_LIST_INSET_LANDSCAPE)) {
                // 旧用户不必重跑引导：先给 0，模块下次完全展开时按原生右侧实测并自动写入正确 inset。
                o.put(KEY_LIST_INSET_LANDSCAPE, legacyTileAlignment ? 0 : -1);
            }
            if (!o.has(KEY_LIST_INSET_PORTRAIT)) {
                o.put(KEY_LIST_INSET_PORTRAIT, legacyTileAlignment ? 0 : -1);
            }
            if (!o.has(KEY_LIST_INSET_CALIBRATED_LANDSCAPE)) {
                o.put(KEY_LIST_INSET_CALIBRATED_LANDSCAPE, !legacyTileAlignment && hadListInset);
            }
            if (!o.has(KEY_LIST_INSET_CALIBRATED_PORTRAIT)) {
                o.put(KEY_LIST_INSET_CALIBRATED_PORTRAIT, !legacyTileAlignment && hadListInset);
            }
            // 清掉旧语义的字段，防止导出/导入或旧逻辑再次把右侧原生磁贴当作可平移对象。
            o.remove(LEGACY_KEY_TILE_TOP_LANDSCAPE);
            o.remove(LEGACY_KEY_TILE_TOP_PORTRAIT);
            o.put("version", VERSION);
            if (!o.has(KEY_SHOW_GROUP_HEADER_ALWAYS)) o.put(KEY_SHOW_GROUP_HEADER_ALWAYS, false);
            if (!o.has(KEY_SHOW_APP_NAME_ON_LONG_PRESS)) o.put(KEY_SHOW_APP_NAME_ON_LONG_PRESS, false);
            // 边距锁定是每次打开 App 的会话内状态，不写入 JSON；清掉旧版本/测试写入的字段。
            o.remove("lock_margin_edits");
            if (!o.has(KEY_BOTTOM_EXIT_ONLY_AT_BOTTOM)) o.put(KEY_BOTTOM_EXIT_ONLY_AT_BOTTOM, true);
            if (!o.has(KEY_CONTROL_CENTER_FULL_STATUSBAR)) o.put(KEY_CONTROL_CENTER_FULL_STATUSBAR, false);
            if (!o.has(KEY_SHOW_NOTIFICATION_COUNT)) o.put(KEY_SHOW_NOTIFICATION_COUNT, false);
            if (!o.has(KEY_EXPERIMENTAL_STACK)) o.put(KEY_EXPERIMENTAL_STACK, false);
            if (!o.has(KEY_OVERSCROLL_DRAG_FACTOR)) {
                o.put(KEY_OVERSCROLL_DRAG_FACTOR, DEFAULT_OVERSCROLL_DRAG_FACTOR);
            }
            // 触摸记录按钮的显示状态是运行时 UI 开关（SharedPreferences + 广播实时生效），不再写入 JSON。
            o.remove("touch_log_enabled");
            if (!o.has(KEY_GUIDE_COMPLETED)) o.put(KEY_GUIDE_COMPLETED, false);
            if (!o.has(KEY_MODULE_PONG_AT)) o.put(KEY_MODULE_PONG_AT, 0L);
            if (!o.has(KEY_MARGIN_LANDSCAPE_AT)) o.put(KEY_MARGIN_LANDSCAPE_AT, 0L);
            if (!o.has(KEY_MARGIN_PORTRAIT_AT)) o.put(KEY_MARGIN_PORTRAIT_AT, 0L);
            // 清理已废弃的中间实验键（越界回弹曾用响应时间，后改为拖动阻尼 overscroll_drag_factor）。
            o.remove("overscroll_response_ms");
            if (!o.has(KEY_AVATAR_DISPLAY_MODE)) o.put(KEY_AVATAR_DISPLAY_MODE, AVATAR_MODE_ICON);
            if (!o.has(KEY_RICH_BUTTON)) o.put(KEY_RICH_BUTTON, true);
            if (!o.has(KEY_RICH_REPLY)) o.put(KEY_RICH_REPLY, true);
            if (!o.has(KEY_RICH_PICTURE)) o.put(KEY_RICH_PICTURE, false);
            if (!o.has(KEY_RICH_MEDIA)) o.put(KEY_RICH_MEDIA, false);
            if (!o.has(KEY_RICH_PROGRESS)) o.put(KEY_RICH_PROGRESS, true);
            if (!o.has(KEY_RICH_INBOX)) o.put(KEY_RICH_INBOX, false);
            if (!o.has(KEY_RICH_MESSAGING)) o.put(KEY_RICH_MESSAGING, false);
            int mediaStyle = o.optInt(KEY_MEDIA_CONTROL_STYLE, MEDIA_STYLE_MINIMAL);
            if (mediaStyle < MEDIA_STYLE_MIUI || mediaStyle > MEDIA_STYLE_TEMPLATE) {
                mediaStyle = MEDIA_STYLE_MINIMAL;
            }
            o.put(KEY_MEDIA_CONTROL_STYLE, mediaStyle);
            // 图片 / 播放控件 / Inbox / Messaging 尚未实现：强制关闭，旧配置里的 true 也不再生效。
            o.put(KEY_RICH_PICTURE, false);
            o.put(KEY_RICH_MEDIA, false);
            o.put(KEY_RICH_INBOX, false);
            o.put(KEY_RICH_MESSAGING, false);
        } catch (Throwable ignored) {
        }
        return o;
    }

    static String listInsetCalibratedKey(String insetKey) {
        if (KEY_LIST_INSET_LANDSCAPE.equals(insetKey)) {
            return KEY_LIST_INSET_CALIBRATED_LANDSCAPE;
        }
        if (KEY_LIST_INSET_PORTRAIT.equals(insetKey)) {
            return KEY_LIST_INSET_CALIBRATED_PORTRAIT;
        }
        return null;
    }

    static int normalizeMediaStyle(int style) {
        return style >= MEDIA_STYLE_MIUI && style <= MEDIA_STYLE_TEMPLATE ? style : MEDIA_STYLE_MINIMAL;
    }

    static synchronized boolean save(Context ctx, JSONObject o) {
        File f = file(ctx);
        if (f == null || o == null) return false;
        byte[] data;
        try {
            data = o.toString(2).getBytes(StandardCharsets.UTF_8);
        } catch (Throwable t) {
            data = o.toString().getBytes(StandardCharsets.UTF_8);
        }
        File tmp = new File(f.getParentFile(), FILE_NAME + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.getFD().sync();
            if (tmp.renameTo(f)) return true;
        } catch (Throwable t) {
            Log.w(TAG, "write config tmp failed", t);
        }
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
            out.getFD().sync();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "write config failed", t);
            return false;
        }
    }
}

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
 *   updated_at                最近一次由控制中心写入的时间
 *
 * 历史上的右边距 / 上边距 / 列表顶部缩进与边距检测字段已不再参与布局，
 * 加载时会被清理；通知层的实际位置直接读取原生控制中心布局。
 *
 * 后续若做自定义 UI，直接读写这个 JSON 即可。
 */
final class ConfigStore {
    private static final String TAG = "MergeShade";

    static final String FILE_NAME = "mergeshade_config.json";
    /** 已移除的边距检测 / 旧样式开关：加载或导入时统一清理，避免旧配置继续导出。 */
    private static final String[] OBSOLETE_KEYS = {
            "right_margin_landscape", "right_margin_portrait",
            "top_margin_landscape", "top_margin_portrait",
            "list_top_inset_landscape", "list_top_inset_portrait",
            "list_top_inset_calibrated_landscape", "list_top_inset_calibrated_portrait",
            "tile_top_margin_landscape", "tile_top_margin_portrait",
            "detect_requested", "margin_landscape_at", "margin_portrait_at",
            "lock_margin_edits",
            "show_group_header_always", "show_app_name_on_long_press" };
    /** 状态栏下滑是否在整个状态栏宽度内都进入控制中心（true=接管整条状态栏；false=系统原生热区）。 */
    static final String KEY_CONTROL_CENTER_FULL_STATUSBAR = "control_center_full_statusbar";
    /** 通知页左上角时间右侧是否显示当前通知总数量（false 时隐藏）。 */
    static final String KEY_SHOW_NOTIFICATION_COUNT = "show_notification_count";
    static final String KEY_DISABLE_SYSTEM_NOTIFICATION_COLLECTION =
            "disable_system_notification_collection";
    /** 越界拖动阻尼系数：通知实际移动距离 = 手指越界距离 × 该值；系统原生 0.4（越大越跟手、抵抗越小）。 */
    static final String KEY_OVERSCROLL_DRAG_FACTOR = "overscroll_drag_factor";
    static final double DEFAULT_OVERSCROLL_DRAG_FACTOR = 0.4d;
    /** 新手引导是否已完成（权限检测 → 开始使用）。 */
    static final String KEY_GUIDE_COMPLETED = "guide_completed";
    /** SystemUI 侧模块对 App 探测广播的最近一次回应时间（毫秒时间戳），用于检测 LSPosed 作用域。 */
    static final String KEY_MODULE_PONG_AT = "module_pong_at";
    /** IM 头像显示方式：0=不显示头像（普通应用图标），1=APP 图标位置（大头像+右下角应用角标），2=右侧（时间下方圆角方形头像）。 */
    static final String KEY_AVATAR_DISPLAY_MODE = "avatar_display_mode";
    static final int AVATAR_MODE_NONE = 0;
    static final int AVATAR_MODE_ICON = 1;
    static final int AVATAR_MODE_RIGHT = 2;
    /** 旧版富样式开关只用于清理旧配置；富样式现已全部固定启用。 */
    private static final String[] LEGACY_RICH_KEYS = {
            "rich_buttons", "rich_reply", "rich_picture", "rich_media",
            "rich_progress", "rich_inbox", "rich_messaging" };
    /** 媒体控件风格：0=小米原生、2=基本功能、4=AOSP 2025；旧值 1/3 已移除并回落基本功能。 */
    static final String KEY_MEDIA_CONTROL_STYLE = "media_control_style";
    static final int MEDIA_STYLE_MIUI = 0;
    static final int MEDIA_STYLE_MINIMAL = 2;
    static final int MEDIA_STYLE_TEMPLATE = 4;
    static final int VERSION = 6;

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
            o.put(KEY_CONTROL_CENTER_FULL_STATUSBAR, false);
            o.put(KEY_SHOW_NOTIFICATION_COUNT, false);
            o.put(KEY_DISABLE_SYSTEM_NOTIFICATION_COLLECTION, true);
            o.put(KEY_OVERSCROLL_DRAG_FACTOR, DEFAULT_OVERSCROLL_DRAG_FACTOR);
            o.put(KEY_GUIDE_COMPLETED, false);
            o.put(KEY_MODULE_PONG_AT, 0L);
            o.put(KEY_AVATAR_DISPLAY_MODE, AVATAR_MODE_ICON);
            o.put(KEY_MEDIA_CONTROL_STYLE, MEDIA_STYLE_MINIMAL);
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
            removeObsolete(o);
            o.put("version", VERSION);
            // 阶段 3+/6：是否已在底部是固定原生判定，旧开关不再读取；清掉历史配置键。
            o.remove("bottom_exit_only_at_bottom");
            if (!o.has(KEY_CONTROL_CENTER_FULL_STATUSBAR)) o.put(KEY_CONTROL_CENTER_FULL_STATUSBAR, false);
            if (!o.has(KEY_SHOW_NOTIFICATION_COUNT)) o.put(KEY_SHOW_NOTIFICATION_COUNT, false);
            if (!o.has(KEY_DISABLE_SYSTEM_NOTIFICATION_COLLECTION)) {
                o.put(KEY_DISABLE_SYSTEM_NOTIFICATION_COLLECTION, true);
            }
            if (!o.has(KEY_OVERSCROLL_DRAG_FACTOR)) {
                o.put(KEY_OVERSCROLL_DRAG_FACTOR, DEFAULT_OVERSCROLL_DRAG_FACTOR);
            }
            // 触摸记录按钮的显示状态是运行时 UI 开关（SharedPreferences + 广播实时生效），不再写入 JSON。
            o.remove("touch_log_enabled");
            if (!o.has(KEY_GUIDE_COMPLETED)) o.put(KEY_GUIDE_COMPLETED, false);
            if (!o.has(KEY_MODULE_PONG_AT)) o.put(KEY_MODULE_PONG_AT, 0L);
            // 清理已废弃的中间实验键（越界回弹曾用响应时间，后改为拖动阻尼 overscroll_drag_factor）。
            o.remove("overscroll_response_ms");
            if (!o.has(KEY_AVATAR_DISPLAY_MODE)) o.put(KEY_AVATAR_DISPLAY_MODE, AVATAR_MODE_ICON);
            for (String legacyRichKey : LEGACY_RICH_KEYS) o.remove(legacyRichKey);
            o.put(KEY_MEDIA_CONTROL_STYLE, normalizeMediaStyle(
                    o.optInt(KEY_MEDIA_CONTROL_STYLE, MEDIA_STYLE_MINIMAL)));
        } catch (Throwable ignored) {
        }
        return o;
    }

    /** 清理已移除的边距 / 检测字段（导入配置后也调用一次）。 */
    static void removeObsolete(JSONObject o) {
        if (o == null) return;
        for (String obsoleteKey : OBSOLETE_KEYS) o.remove(obsoleteKey);
    }

    static int normalizeMediaStyle(int style) {
        return style == MEDIA_STYLE_MIUI || style == MEDIA_STYLE_MINIMAL
                || style == MEDIA_STYLE_TEMPLATE ? style : MEDIA_STYLE_MINIMAL;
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

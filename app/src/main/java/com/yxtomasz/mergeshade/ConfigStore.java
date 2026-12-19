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
    static final String KEY_DETECT_REQUESTED = "detect_requested";
    /** 折叠通知：是否始终显示折叠标题栏（true=现在效果；false=仅展开时显示，同原生）。 */
    static final String KEY_SHOW_GROUP_HEADER_ALWAYS = "show_group_header_always";
    /** 单条通知长按进入管理态时，标题后是否显示 " [APP名]"。 */
    static final String KEY_SHOW_APP_NAME_ON_LONG_PRESS = "show_app_name_on_long_press";
    /** 富样式开关（实验性，各自独立；只在 SystemUI 启动时读取一次）。 */
    static final String KEY_RICH_BUTTON = "rich_buttons";
    static final String KEY_RICH_REPLY = "rich_reply";
    static final String KEY_RICH_PICTURE = "rich_picture";
    static final String KEY_RICH_MEDIA = "rich_media";
    static final String KEY_RICH_PROGRESS = "rich_progress";
    static final String KEY_RICH_INBOX = "rich_inbox";
    static final String KEY_RICH_MESSAGING = "rich_messaging";
    static final int VERSION = 2;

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
            o.put(KEY_SHOW_GROUP_HEADER_ALWAYS, true);
            o.put(KEY_SHOW_APP_NAME_ON_LONG_PRESS, true);
            o.put(KEY_RICH_BUTTON, true);
            o.put(KEY_RICH_REPLY, true);
            o.put(KEY_RICH_PICTURE, true);
            o.put(KEY_RICH_MEDIA, true);
            o.put(KEY_RICH_PROGRESS, true);
            o.put(KEY_RICH_INBOX, true);
            o.put(KEY_RICH_MESSAGING, true);
            o.put(KEY_LANDSCAPE, -1);
            o.put(KEY_PORTRAIT, -1);
            o.put(KEY_TOP_LANDSCAPE, -1);
            o.put(KEY_TOP_PORTRAIT, -1);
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
            if (!o.has(KEY_LANDSCAPE)) o.put(KEY_LANDSCAPE, -1);
            if (!o.has(KEY_PORTRAIT)) o.put(KEY_PORTRAIT, -1);
            if (!o.has(KEY_TOP_LANDSCAPE)) o.put(KEY_TOP_LANDSCAPE, -1);
            if (!o.has(KEY_TOP_PORTRAIT)) o.put(KEY_TOP_PORTRAIT, -1);
            if (!o.has(KEY_SHOW_GROUP_HEADER_ALWAYS)) o.put(KEY_SHOW_GROUP_HEADER_ALWAYS, true);
            if (!o.has(KEY_SHOW_APP_NAME_ON_LONG_PRESS)) o.put(KEY_SHOW_APP_NAME_ON_LONG_PRESS, true);
            if (!o.has(KEY_RICH_BUTTON)) o.put(KEY_RICH_BUTTON, true);
            if (!o.has(KEY_RICH_REPLY)) o.put(KEY_RICH_REPLY, true);
            if (!o.has(KEY_RICH_PICTURE)) o.put(KEY_RICH_PICTURE, true);
            if (!o.has(KEY_RICH_MEDIA)) o.put(KEY_RICH_MEDIA, true);
            if (!o.has(KEY_RICH_PROGRESS)) o.put(KEY_RICH_PROGRESS, true);
            if (!o.has(KEY_RICH_INBOX)) o.put(KEY_RICH_INBOX, true);
            if (!o.has(KEY_RICH_MESSAGING)) o.put(KEY_RICH_MESSAGING, true);
        } catch (Throwable ignored) {
        }
        return o;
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

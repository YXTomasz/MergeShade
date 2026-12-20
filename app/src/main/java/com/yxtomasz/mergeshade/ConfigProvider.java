package com.yxtomasz.mergeshade;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 给 SystemUI 进程（控制中心通知层）提供配置读写通道：
 *   call("get_config")                      -> Bundle{ json, ok }
 *   call("set_right_margin", null, extras)  extras: boolean landscape, int margin -> Bundle{ ok }
 *   call("set_list_inset", null, extras)    extras: boolean landscape, int inset -> Bundle{ ok }
 *   call("clear_detect_request")            清除 detect_requested 标记 -> Bundle{ ok }
 *
 * 配置最终落在 App 自己的 data 文件（ConfigStore），所以即使 SystemUI 进程
 * 没有权限直接读 /data/user/0/com.yxtomasz.mergeshade，也能通过这里读写。
 */
public class ConfigProvider extends ContentProvider {
    static final String AUTHORITY = "com.yxtomasz.mergeshade.config";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        try {
            android.content.Context ctx = getContext();
            if ("get_config".equals(method)) {
                out.putString("json", ConfigStore.load(ctx).toString());
                out.putBoolean("ok", true);
            } else if ("set_right_margin".equals(method)) {
                boolean landscape = extras != null && extras.getBoolean("landscape", false);
                int margin = extras != null ? extras.getInt("margin", -1) : -1;
                boolean clearDetect = extras != null && extras.getBoolean("clear_detect", false);
                JSONObject o = ConfigStore.load(ctx);
                o.put(landscape ? ConfigStore.KEY_LANDSCAPE : ConfigStore.KEY_PORTRAIT, margin);
                if (clearDetect) o.put(ConfigStore.KEY_DETECT_REQUESTED, false);
                o.put("version", ConfigStore.VERSION);
                o.put("updated_at", System.currentTimeMillis());
                out.putBoolean("ok", ConfigStore.save(ctx, o));
            } else if ("set_margins".equals(method)) {
                // 一次写入某个方向（横或竖）的 right/left margin + top margin
                boolean landscape = extras != null && extras.getBoolean("landscape", false);
                int left = extras != null ? extras.getInt("left", -1) : -1;
                int top = extras != null ? extras.getInt("top", -1) : -1;
                int listInset = extras != null ? extras.getInt("list_inset", -1) : -1;
                boolean clearDetect = extras != null && extras.getBoolean("clear_detect", false);
                JSONObject o = ConfigStore.load(ctx);
                if (left > 0) o.put(landscape ? ConfigStore.KEY_LANDSCAPE : ConfigStore.KEY_PORTRAIT, left);
                if (top > 0) o.put(landscape ? ConfigStore.KEY_TOP_LANDSCAPE : ConfigStore.KEY_TOP_PORTRAIT, top);
                if (listInset >= 0) {
                    o.put(landscape ? ConfigStore.KEY_LIST_INSET_LANDSCAPE
                            : ConfigStore.KEY_LIST_INSET_PORTRAIT, listInset);
                    o.put(landscape ? ConfigStore.KEY_LIST_INSET_CALIBRATED_LANDSCAPE
                            : ConfigStore.KEY_LIST_INSET_CALIBRATED_PORTRAIT, true);
                }
                if (clearDetect) o.put(ConfigStore.KEY_DETECT_REQUESTED, false);
                o.put(landscape ? ConfigStore.KEY_MARGIN_LANDSCAPE_AT
                        : ConfigStore.KEY_MARGIN_PORTRAIT_AT, System.currentTimeMillis());
                o.put("version", ConfigStore.VERSION);
                o.put("updated_at", System.currentTimeMillis());
                out.putBoolean("ok", ConfigStore.save(ctx, o));
            } else if ("set_list_inset".equals(method)) {
                boolean landscape = extras != null && extras.getBoolean("landscape", false);
                int inset = extras != null ? extras.getInt("inset", -1) : -1;
                if (inset < 0) {
                    out.putBoolean("ok", false);
                    return out;
                }
                JSONObject o = ConfigStore.load(ctx);
                o.put(landscape ? ConfigStore.KEY_LIST_INSET_LANDSCAPE
                        : ConfigStore.KEY_LIST_INSET_PORTRAIT, inset);
                o.put(landscape ? ConfigStore.KEY_LIST_INSET_CALIBRATED_LANDSCAPE
                        : ConfigStore.KEY_LIST_INSET_CALIBRATED_PORTRAIT, true);
                o.put("version", ConfigStore.VERSION);
                o.put("updated_at", System.currentTimeMillis());
                out.putBoolean("ok", ConfigStore.save(ctx, o));
            } else if ("set_top_margin".equals(method)) {
                boolean landscape = extras != null && extras.getBoolean("landscape", false);
                int top = extras != null ? extras.getInt("top", -1) : -1;
                JSONObject o = ConfigStore.load(ctx);
                o.put(landscape ? ConfigStore.KEY_TOP_LANDSCAPE : ConfigStore.KEY_TOP_PORTRAIT, top);
                o.put("version", ConfigStore.VERSION);
                o.put("updated_at", System.currentTimeMillis());
                out.putBoolean("ok", ConfigStore.save(ctx, o));
            } else if ("set_show_group_header_always".equals(method)) {
                boolean v = extras != null && extras.getBoolean("value", true);
                JSONObject o = ConfigStore.load(ctx);
                o.put(ConfigStore.KEY_SHOW_GROUP_HEADER_ALWAYS, v);
                o.put("updated_at", System.currentTimeMillis());
                out.putBoolean("ok", ConfigStore.save(ctx, o));
            } else if ("set_show_app_name_on_long_press".equals(method)) {
                boolean v = extras != null && extras.getBoolean("value", true);
                JSONObject o = ConfigStore.load(ctx);
                o.put(ConfigStore.KEY_SHOW_APP_NAME_ON_LONG_PRESS, v);
                o.put("updated_at", System.currentTimeMillis());
                out.putBoolean("ok", ConfigStore.save(ctx, o));
            } else if ("mark_module_pong".equals(method)) {
                JSONObject o = ConfigStore.load(ctx);
                o.put(ConfigStore.KEY_MODULE_PONG_AT,
                        extras != null ? extras.getLong("at", System.currentTimeMillis())
                                : System.currentTimeMillis());
                o.put("updated_at", System.currentTimeMillis());
                out.putBoolean("ok", ConfigStore.save(ctx, o));
            } else if ("clear_detect_request".equals(method)) {
                JSONObject o = ConfigStore.load(ctx);
                o.put(ConfigStore.KEY_DETECT_REQUESTED, false);
                o.put("updated_at", System.currentTimeMillis());
                out.putBoolean("ok", ConfigStore.save(ctx, o));
            } else if ("append_touch_log".equals(method)) {
                String name = extras != null ? extras.getString("name") : null;
                String text = extras != null ? extras.getString("text") : null;
                boolean reset = extras != null && extras.getBoolean("reset", false);
                if (name == null || !name.matches("[A-Za-z0-9_.-]+") || name.contains("..") || text == null) {
                    out.putBoolean("ok", false);
                } else {
                    File dir = new File(ctx.getFilesDir(), "touch_logs");
                    if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("mkdir touch_logs failed");
                    File file = new File(dir, name);
                    try (FileOutputStream fo = new FileOutputStream(file, !reset)) {
                        fo.write(text.getBytes(StandardCharsets.UTF_8));
                    }
                    out.putBoolean("ok", true);
                    out.putString("path", file.getAbsolutePath());
                }
            } else {
                out.putBoolean("ok", false);
            }
        } catch (Throwable t) {
            out.putBoolean("ok", false);
        }
        return out;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}

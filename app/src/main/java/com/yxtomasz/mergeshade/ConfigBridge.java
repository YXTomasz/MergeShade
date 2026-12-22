package com.yxtomasz.mergeshade;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import org.json.JSONObject;

/**
 * SystemUI 进程侧的配置访问（经 ContentProvider 走 App 的 data 配置文件）。
 * 读取只在 SystemUI 启动后第一次附加窗口时同步做一次，之后固定使用内存值；
 * 检测结果只写回文件，不影响当前进程的布局，直到 SystemUI 重启。
 */
final class ConfigBridge {
    private static final String TAG = MergeShadeModule.TAG;
    private static final String AUTHORITY = "com.yxtomasz.mergeshade.config";
    private static final Uri URI = Uri.parse("content://" + AUTHORITY);
    /** App 首次启动时广播给 SystemUI：请求在横竖屏各检测一次右边距。 */
    static final String ACTION_DETECT = "com.yxtomasz.mergeshade.ACTION_DETECT";
    /** App 取消尚未完成的边距检测（超时或用户改为手动填值）：SystemUI 立刻停止等待。 */
    static final String ACTION_CANCEL_DETECT = "com.yxtomasz.mergeshade.ACTION_CANCEL_DETECT";
    /** App 请求重启 SystemUI（模块侧收广播后自己结束 SystemUI 进程，系统会重新拉起来）。 */
    static final String ACTION_RESTART_SYSTEMUI = "com.yxtomasz.mergeshade.ACTION_RESTART_SYSTEMUI";
    /** App 权限/引导页探测 SystemUI 内模块是否已加载并勾选作用域。 */
    static final String ACTION_PING = "com.yxtomasz.mergeshade.ACTION_PING";
    /** 主设置页右上角菜单「重启系统」：由 SystemUI 进程执行 PowerManager.reboot（避免 App 需要 Root）。 */
    static final String ACTION_REBOOT_SYSTEM = "com.yxtomasz.mergeshade.ACTION_REBOOT_SYSTEM";
    /** 触摸测试记录按钮的显示状态：App 开关切换后立即广播给 SystemUI（不写入 JSON，无需重启）。 */
    static final String ACTION_TOUCH_LOG_VISIBILITY = "com.yxtomasz.mergeshade.ACTION_TOUCH_LOG_VISIBILITY";

    private ConfigBridge() {
    }

    private static Context appCtx(Context ctx) {
        try {
            Context app = ctx.getApplicationContext();
            return app != null ? app : ctx;
        } catch (Throwable t) {
            return ctx;
        }
    }

    /** 读取 App data 配置文件；App 未安装/未启动过/调用失败时返回 null。 */
    static JSONObject fetch(Context ctx) {
        if (ctx == null) return null;
        try {
            Bundle out = appCtx(ctx).getContentResolver()
                    .call(URI, "get_config", null, new Bundle());
            if (out == null) return null;
            String json = out.getString("json");
            if (json == null || json.isEmpty()) return null;
            return new JSONObject(json);
        } catch (Throwable t) {
            Log.w(TAG, "fetch config failed: " + t);
            return null;
        }
    }

    /** 一次写入某个方向（横/竖）的 left/right margin + top margin + 左侧列表顶部 inset。 */
    static boolean saveMargins(Context ctx, boolean landscape, int left, int top, int listInset,
                               boolean clearDetect) {
        if (ctx == null) return false;
        try {
            Bundle in = new Bundle();
            in.putBoolean("landscape", landscape);
            in.putInt("left", left);
            in.putInt("top", top);
            in.putInt("list_inset", listInset);
            in.putBoolean("clear_detect", clearDetect);
            Bundle out = appCtx(ctx).getContentResolver()
                    .call(URI, "set_margins", null, in);
            return out != null && out.getBoolean("ok", false);
        } catch (Throwable t) {
            Log.w(TAG, "save margins failed: " + t);
            return false;
        }
    }

    /** 只保存右侧实测后得到的左侧通知列表顶部额外缩进（不会触碰右侧原生磁贴）。 */
    static boolean saveListInset(Context ctx, boolean landscape, int inset) {
        if (ctx == null || inset < 0) return false;
        try {
            Bundle in = new Bundle();
            in.putBoolean("landscape", landscape);
            in.putInt("inset", inset);
            Bundle out = appCtx(ctx).getContentResolver()
                    .call(URI, "set_list_inset", null, in);
            return out != null && out.getBoolean("ok", false);
        } catch (Throwable t) {
            Log.w(TAG, "save list inset failed: " + t);
            return false;
        }
    }

    /** 把对齐后的上边距写回 App data 配置文件（保留其它字段）。 */
    static boolean saveTopMargin(Context ctx, boolean landscape, int top) {
        if (ctx == null) return false;
        try {
            Bundle in = new Bundle();
            in.putBoolean("landscape", landscape);
            in.putInt("top", top);
            Bundle out = appCtx(ctx).getContentResolver()
                    .call(URI, "set_top_margin", null, in);
            return out != null && out.getBoolean("ok", false);
        } catch (Throwable t) {
            Log.w(TAG, "save top margin failed: " + t);
            return false;
        }
    }

    /** 把检测到的右边距写回 App data 配置文件（保留其它字段）；clearDetect 时同一事务清除检测标记。 */
    static boolean saveRightMargin(Context ctx, boolean landscape, int margin, boolean clearDetect) {
        if (ctx == null) return false;
        try {
            Bundle in = new Bundle();
            in.putBoolean("landscape", landscape);
            in.putInt("margin", margin);
            in.putBoolean("clear_detect", clearDetect);
            Bundle out = appCtx(ctx).getContentResolver()
                    .call(URI, "set_right_margin", null, in);
            return out != null && out.getBoolean("ok", false);
        } catch (Throwable t) {
            Log.w(TAG, "save config failed: " + t);
            return false;
        }
    }

    /** 模块收到 App 的探测广播后写回 pong 时间戳，证明模块已在 SystemUI 进程生效（LSPosed 作用域已勾选）。 */
    static boolean markPong(Context ctx, long at) {
        if (ctx == null) return false;
        try {
            Bundle in = new Bundle();
            in.putLong("at", at);
            Bundle out = appCtx(ctx).getContentResolver()
                    .call(URI, "mark_module_pong", null, in);
            return out != null && out.getBoolean("ok", false);
        } catch (Throwable t) {
            Log.w(TAG, "mark pong failed: " + t);
            return false;
        }
    }

    /** 把一段触摸测试日志追加到 App data 的 files/touch_logs/ 下（SystemUI 进程没有直接写权限）。 */
    static String appendTouchLog(Context ctx, String name, String text, boolean reset) {
        if (ctx == null || name == null || text == null) return null;
        try {
            Bundle in = new Bundle();
            in.putString("name", name);
            in.putString("text", text);
            in.putBoolean("reset", reset);
            Bundle out = appCtx(ctx).getContentResolver().call(URI, "append_touch_log", null, in);
            return out != null && out.getBoolean("ok", false) ? out.getString("path") : null;
        } catch (Throwable t) {
            Log.w(TAG, "append touch log failed: " + t);
            return null;
        }
    }
}

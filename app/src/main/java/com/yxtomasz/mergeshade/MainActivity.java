package com.yxtomasz.mergeshade;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 模块启动入口：初始化用户 data 配置文件。
 *
 * 首次启动 App 时写入 detect_requested=true 并通知 SystemUI：在横屏、竖屏各展开一次
 * 控制中心时各检测一次右侧卡片右边距，结果写入配置文件（不实时改变当前布局）。
 * 两个方向都记录完成后清除该标记并自动重启 SystemUI；SystemUI 只在启动时读取
 * 一次边距值并固定使用，之后不再随任何配置变化而改变位置，除非重启 SystemUI。
 */
public class MainActivity extends Activity {
    private TextView tv;
    private TextView detectBtn;
    private android.widget.Switch headerToggle;
    private TextView restartBtn;
    private android.widget.Switch appNameToggle;
    private final java.util.List<android.widget.Switch> richToggles = new java.util.ArrayList<>();
    private boolean rendering;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        JSONObject cfg = ConfigStore.load(this);
        try {
            if (!cfg.optBoolean("app_started", false)) {
                cfg.put("app_started", true);
                cfg.put("app_started_at", System.currentTimeMillis());
                cfg.put("version", ConfigStore.VERSION);
            }
            ConfigStore.save(this, cfg);
        } catch (Throwable ignored) {
        }

        tv = new TextView(this);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        tv.setTextSize(15f);
        tv.setLineSpacing(0f, 1.2f);

        detectBtn = new TextView(this);
        detectBtn.setText("检测（在横屏/竖屏各展开一次控制中心）");
        detectBtn.setTextSize(15f);
        detectBtn.setPadding(pad, pad, pad, pad);
        detectBtn.setOnClickListener(v -> startDetect());

        headerToggle = new android.widget.Switch(this);
        headerToggle.setText("始终显示折叠通知标题栏");
        headerToggle.setTextSize(15f);
        headerToggle.setPadding(pad, pad, pad, pad);
        headerToggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            try {
                JSONObject cfg2 = ConfigStore.load(this);
                cfg2.put(ConfigStore.KEY_SHOW_GROUP_HEADER_ALWAYS, isChecked);
                ConfigStore.save(this, cfg2);
            } catch (Throwable ignored) {
            }
        });

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(headerToggle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(detectBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        appNameToggle = new android.widget.Switch(this);
        appNameToggle.setText("长按通知时显示 APP 名称");
        appNameToggle.setTextSize(15f);
        appNameToggle.setPadding(pad, pad, pad, pad);
        appNameToggle.setChecked(cfg.optBoolean(ConfigStore.KEY_SHOW_APP_NAME_ON_LONG_PRESS, true));
        appNameToggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
            try {
                JSONObject cfg3 = ConfigStore.load(this);
                cfg3.put(ConfigStore.KEY_SHOW_APP_NAME_ON_LONG_PRESS, isChecked);
                ConfigStore.save(this, cfg3);
            } catch (Throwable ignored) {
            }
        });
        box.addView(appNameToggle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 富样式（实验性）开关：每支持一种通知样式一个开关，开/关都只写 JSON，重启 SystemUI 生效
        addRichToggle(box, pad, "按钮通知的实现（实验性）", ConfigStore.KEY_RICH_BUTTON);
        addRichToggle(box, pad, "回复通知的实现（实验性）", ConfigStore.KEY_RICH_REPLY);
        addRichToggle(box, pad, "图片通知的实现（实验性）", ConfigStore.KEY_RICH_PICTURE);
        addRichToggle(box, pad, "播放控件通知的实现（实验性）", ConfigStore.KEY_RICH_MEDIA);
        addRichToggle(box, pad, "进度条通知的实现（实验性）", ConfigStore.KEY_RICH_PROGRESS);
        addRichToggle(box, pad, "多行通知（Inbox）的实现（实验性）", ConfigStore.KEY_RICH_INBOX);
        addRichToggle(box, pad, "聊天消息（Messaging）通知的实现（实验性）", ConfigStore.KEY_RICH_MESSAGING);

        restartBtn = new TextView(this);
        restartBtn.setText("重启 SystemUI");
        restartBtn.setTextSize(15f);
        restartBtn.setPadding(pad, pad, pad, pad);
        restartBtn.setOnClickListener(v -> restartSystemUi());
        box.addView(restartBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(box);
    }

    private void syncRichToggles(JSONObject cfg) {
        String[] keys = {
                ConfigStore.KEY_RICH_BUTTON, ConfigStore.KEY_RICH_REPLY, ConfigStore.KEY_RICH_PICTURE,
                ConfigStore.KEY_RICH_MEDIA, ConfigStore.KEY_RICH_PROGRESS, ConfigStore.KEY_RICH_INBOX,
                ConfigStore.KEY_RICH_MESSAGING };
        for (int i = 0; i < richToggles.size() && i < keys.length; i++) {
            android.widget.Switch sw = richToggles.get(i);
            boolean on = cfg.optBoolean(keys[i], true);
            if (sw.isChecked() != on) sw.setChecked(on);
        }
        rendering = false;
    }

    /** 重启 SystemUI：发广播给 SystemUI 侧（模块 hook 里注册的接收器）自己 kill 进程，系统会拉起。 */
    private void restartSystemUi() {
        try {
            Intent i = new Intent(ConfigBridge.ACTION_RESTART_SYSTEMUI);
            i.setPackage("com.android.systemui");
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    /** 用户主动点击「检测」：重置边距并广播 SystemUI 进入检测状态（横/竖各展开一次后写配置并重启 SystemUI）。 */
    private void startDetect() {
        try {
            JSONObject cfg = ConfigStore.load(this);
            cfg.put(ConfigStore.KEY_DETECT_REQUESTED, true);
            cfg.put(ConfigStore.KEY_LANDSCAPE, -1);
            cfg.put(ConfigStore.KEY_PORTRAIT, -1);
            cfg.put(ConfigStore.KEY_TOP_LANDSCAPE, -1);
            cfg.put(ConfigStore.KEY_TOP_PORTRAIT, -1);
            ConfigStore.save(this, cfg);
            Intent i = new Intent(ConfigBridge.ACTION_DETECT);
            i.setPackage("com.android.systemui");
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    private void addRichToggle(LinearLayout box, int pad, String label, String key) {
        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setText(label);
        sw.setTextSize(15f);
        sw.setPadding(pad, pad, pad, pad);
        sw.setChecked(ConfigStore.load(this).optBoolean(key, true));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (rendering) return;
            try {
                JSONObject c = ConfigStore.load(this);
                c.put(key, isChecked);
                ConfigStore.save(this, c);
            } catch (Throwable ignored) {
            }
        });
        box.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        richToggles.add(sw);
    }

    private void render() {
        rendering = true;
        JSONObject cfg = ConfigStore.load(this);
        int land = cfg.optInt(ConfigStore.KEY_LANDSCAPE, -1);
        int port = cfg.optInt(ConfigStore.KEY_PORTRAIT, -1);
        boolean pending = cfg.optBoolean(ConfigStore.KEY_DETECT_REQUESTED, false);
        java.io.File f = ConfigStore.file(this);
        String path = f != null ? f.getAbsolutePath() : "?";
        StringBuilder sb = new StringBuilder();
        sb.append("MergeShade 模块配置\n\n");
        sb.append("配置文件：\n").append(path).append("\n\n");
        int topLand = cfg.optInt(ConfigStore.KEY_TOP_LANDSCAPE, -1);
        int topPort = cfg.optInt(ConfigStore.KEY_TOP_PORTRAIT, -1);
        sb.append("横屏左边距：").append(land > 0 ? land + " px" : "未记录（默认值）").append("\n");
        sb.append("竖屏左边距：").append(port > 0 ? port + " px" : "未记录（默认值）").append("\n");
        sb.append("横屏上边距：").append(topLand > 0 ? topLand + " px" : "未记录（默认值）").append("\n");
        sb.append("竖屏上边距：").append(topPort > 0 ? topPort + " px" : "未记录（默认值）").append("\n");
        sb.append("检测状态：").append(pending
                ? "等待检测（请在横屏、竖屏各展开一次控制中心）"
                : "未在检测").append("\n\n");
        sb.append("说明：\n");
        sb.append("1. 复刻通知层的位置完全由上面四个配置值决定，SystemUI 启动时读取一次并固定；\n");
        sb.append("2. 只有点击下方「检测」并分别在横屏/竖屏各展开一次控制中心后，才会重新测量并写入配置；\n");
        sb.append("3. 两个方向都记录后自动重启 SystemUI，新位置才会生效；\n");
        sb.append("4. 「始终显示折叠通知标题栏」「长按通知时显示 APP 名称」以及各「……通知的实现（实验性）」开关都只写入配置文件，SystemUI 重启后生效。");
        tv.setText(sb.toString());
        if (appNameToggle != null) {
            boolean showApp = cfg.optBoolean(ConfigStore.KEY_SHOW_APP_NAME_ON_LONG_PRESS, true);
            if (appNameToggle.isChecked() != showApp) {
                appNameToggle.setOnCheckedChangeListener(null);
                appNameToggle.setChecked(showApp);
                appNameToggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
                    try {
                        JSONObject c3 = ConfigStore.load(this);
                        c3.put(ConfigStore.KEY_SHOW_APP_NAME_ON_LONG_PRESS, isChecked);
                        ConfigStore.save(this, c3);
                    } catch (Throwable ignored) {
                    }
                });
            }
        }
        syncRichToggles(cfg);
        if (headerToggle != null) {
            boolean always = cfg.optBoolean(ConfigStore.KEY_SHOW_GROUP_HEADER_ALWAYS, true);
            if (headerToggle.isChecked() != always) {
                headerToggle.setOnCheckedChangeListener(null);
                headerToggle.setChecked(always);
                headerToggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
                    try {
                        JSONObject c2 = ConfigStore.load(this);
                        c2.put(ConfigStore.KEY_SHOW_GROUP_HEADER_ALWAYS, isChecked);
                        ConfigStore.save(this, c2);
                    } catch (Throwable ignored) {
                    }
                });
            }
        }
    }
}

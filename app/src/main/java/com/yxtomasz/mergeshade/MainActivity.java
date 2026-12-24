package com.yxtomasz.mergeshade;

import android.app.Activity;
import android.animation.ValueAnimator;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Choreographer;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.animation.PathInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * MergeShade App 设置入口（HyperOS 风格）：
 *  1) 权限检测页：LSPosed 激活 / LSPosed 作用域（两项必选，无需 Root）；
 *  2) 引导页：01 非 Root 引导检测（用户按提示横竖屏各展开一次）、02 导入 JSON、03 当前配置+开始使用；
 *  3) 主设置页：保留并重新分组全部已有设置项。
 *
 * 所有可修改项写入用户配置文件（ConfigStore），重启 SystemUI 后由模块读取生效。
 */
public class MainActivity extends Activity {
    private static final int PAGE_PERMISSION = 0;
    private static final int PAGE_GUIDE = 1;
    private static final int PAGE_MAIN = 2;
    private static final int REQ_IMPORT_JSON = 4201;
    private static final long VERSION_CHECK_TTL_MS = 60_000L;
    private static final int VERSION_UPDATE_YELLOW_DARK = 0xFFFFD54F;
    private static final int VERSION_UPDATE_YELLOW_LIGHT = 0xFFC58A00;

    private static final String[] RICH_KEYS = {
            ConfigStore.KEY_RICH_BUTTON, ConfigStore.KEY_RICH_REPLY, ConfigStore.KEY_RICH_PICTURE,
            ConfigStore.KEY_RICH_PROGRESS, ConfigStore.KEY_RICH_INBOX, ConfigStore.KEY_RICH_MESSAGING };
    private static final String[] RICH_TITLES = {
            "按钮通知", "回复通知", "图片通知", "进度条通知",
            "多行通知（Inbox）", "聊天消息（Messaging）" };
    private static final String[] RICH_GLYPHS = { "▣", "↩", "▧", "║", "≡", "◌" };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int page = PAGE_PERMISSION;
    private boolean checking;
    private boolean lsposedActive;
    private boolean scopeChecked;
    private boolean autoRunning;
    private boolean startPending;
    private boolean detectionRestartScheduled;
    private String autoStatus = "";
    private String versionLabel = "";
    private String versionStatus = "未测试";
    private String versionDetail = "";
    private int versionLevel = 1;
    /** App 自身的版本与 GitHub Release 检测结果（与上面 HyperOS 版本检测是两套状态）。 */
    private VersionCheck.Info currentAppVersion;
    private VersionCheck.Info checkedLatestAppVersion;
    private String appVersionCheckError = "";
    private boolean appVersionCheckRunning;
    private long appVersionCheckFinishedAt;
    private int appVersionCheckGeneration;
    private TextView currentAppVersionView;
    private TextView latestAppVersionView;
    private FrameLayout pageShell;
    private ScrollView pageScroll;
    private View pageLargeTitleBlock;
    private final List<View> pageLargeTitleViews = new ArrayList<>();
    private TextView topBarTitleView;
    private GradientBlurView pageBlurView;
    private PopupWindow restartPopup;
    private LinearLayout restartMenu;
    private ValueAnimator restartMenuAnimator;
    private boolean restartMenuClosing;
    private float restartMenuStartTx;
    private float restartMenuStartTy;
    private static final float RESTART_MENU_START_SCALE = 0.16f;
    /** 整个二级卡片按需求缩小 30%（最终为原布局的 70%）。 */
    private static final float RESTART_MENU_FINAL_SCALE = 0.70f;
    private boolean topBarTitleVisible;
    private float topBarTitleAlpha;
    private float topBarTitleTrans;
    private float topBarTitleVelAlpha;
    private float topBarTitleVelTrans;
    private float topBarTitleTargetAlpha;
    private float topBarTitleTargetTrans;
    private float topBarTitleOmega;
    private long topBarTitleLastNanos;
    private boolean topBarTitleAnimRunning;

    /** 边距锁定的会话内状态：每次打开 App 默认开启，不写入 JSON。 */
    private boolean marginLocked = true;
    /** 主页手动检测的界面状态：未测出的方向清空六格并显示绿色呼吸边框。 */
    private final List<EditText> marginInputs = new ArrayList<>();
    private final List<View> marginLockedActionRows = new ArrayList<>();
    private HyperSwitch marginLockSwitch;
    private EditText[] marginLandscapeFields = new EditText[0];
    private EditText[] marginPortraitFields = new EditText[0];
    private boolean marginDetectRunning;
    private boolean marginDetectLandscapeDone;
    private boolean marginDetectPortraitDone;
    private ValueAnimator marginLandscapeBreath;
    private ValueAnimator marginPortraitBreath;
    /** 最近一次横竖屏切换的 onConfigurationChanged 时间：避免在旋转动画中途重启 SystemUI。 */
    private long lastConfigChangeAt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiKit.configure(this);
        try {
            getWindow().setStatusBarColor(UiKit.BG);
            getWindow().setNavigationBarColor(UiKit.BG);
            int uiVis = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if (!UiKit.DARK) uiVis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            getWindow().getDecorView().setSystemUiVisibility(uiVis);
        } catch (Throwable ignored) {
        }
        JSONObject cfg = ConfigStore.load(this);
        try {
            if (!cfg.optBoolean("app_started", false)) {
                cfg.put("app_started", true);
                cfg.put("app_started_at", System.currentTimeMillis());
            }
            cfg.put("version", ConfigStore.VERSION);
            ConfigStore.save(this, cfg);
        } catch (Throwable ignored) {
        }
        detectOsVersion();
        loadCurrentAppVersion();
        page = cfg.optBoolean(ConfigStore.KEY_GUIDE_COMPLETED, false) ? PAGE_MAIN : PAGE_PERMISSION;
        renderPage();
    }

    @Override
    protected void onResume() {
        super.onResume();
        UiKit.configure(this);
        maybeShowAppliedMarginToast();
        // 触摸记录按钮显示状态是运行时 UI 开关：每次回到 App 都同步一次（SystemUI 重启后也能恢复）。
        sendTouchLogVisibilityBroadcast(isTouchLogButtonVisible());
        if (page == PAGE_PERMISSION) {
            if (!checking) runPermissionChecks();
        } else {
            renderPage();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        lastConfigChangeAt = SystemClock.uptimeMillis();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) maybeShowAppliedMarginToast();
    }

    /** 手动检测完成并重启 SystemUI 后，用户回到 App 时的一次性成功提示（存 SharedPreferences，不写 JSON）。 */
    private void maybeShowAppliedMarginToast() {
        SharedPreferences p = getSharedPreferences("mergeshade_ui", MODE_PRIVATE);
        if (!p.getBoolean("pending_margin_applied_toast", false)) return;
        p.edit().remove("pending_margin_applied_toast").apply();
        Toast.makeText(this, "应用成功，边距修改已锁定", Toast.LENGTH_LONG).show();
    }

    private boolean isTouchLogButtonVisible() {
        return getSharedPreferences("mergeshade_ui", MODE_PRIVATE)
                .getBoolean("touch_log_button_visible", false);
    }

    private void sendTouchLogVisibilityBroadcast(boolean enabled) {
        try {
            Intent i = new Intent(ConfigBridge.ACTION_TOUCH_LOG_VISIBILITY);
            i.putExtra("enabled", enabled);
            i.setPackage("com.android.systemui");
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    /** 点击数字框以外的任何位置：先让当前数字框失焦（OnFocusChange 会保存），再执行点击。 */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        // 重启卡片是非焦点 PopupWindow：卡片外的触摸会回到 Activity，在这里播放收起动画并吃掉这次点击。
        if (restartPopup != null && restartPopup.isShowing()) {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) closeRestartMenu(null);
            return true;
        }
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            View focused = getCurrentFocus();
            if (focused instanceof EditText) {
                int[] loc = new int[2];
                focused.getLocationOnScreen(loc);
                float x = ev.getRawX(), y = ev.getRawY();
                boolean inside = x >= loc[0] && x < loc[0] + focused.getWidth()
                        && y >= loc[1] && y < loc[1] + focused.getHeight();
                if (!inside) {
                    focused.clearFocus();
                    hideKeyboard();
                }
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onPause() {
        if (restartPopup != null) {
            if (restartMenuAnimator != null) restartMenuAnimator.cancel();
            restartPopup.dismiss();
        }
        View focused = getCurrentFocus();
        if (focused instanceof EditText) {
            focused.clearFocus();
            hideKeyboard();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        appVersionCheckGeneration++;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (restartPopup != null && restartPopup.isShowing()) {
            closeRestartMenu(null);
            return;
        }
        super.onBackPressed();
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 复刻 Miuix TopAppBar 的折叠标题逻辑：
     * - largeTitleAlpha = 1 - clamp(collapsedFraction * 3, 0, 1)
     * - 当 collapsedFraction * 3 >= 1（大字完全消失）才显示中间小标题；
     * - 小标题显示用 damping=1.0 / response=0.30s 的弹簧淡入并从 20dp 上移到位；
     *   隐藏用 damping=1.0 / response=0.15s 的弹簧。
     */
    private final Choreographer.FrameCallback topBarTitleFrame = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!topBarTitleAnimRunning || topBarTitleView == null) return;
            if (topBarTitleLastNanos == 0L) {
                topBarTitleLastNanos = frameTimeNanos;
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }
            float dt = (frameTimeNanos - topBarTitleLastNanos) / 1_000_000_000f;
            topBarTitleLastNanos = frameTimeNanos;
            dt = Math.max(0.001f, Math.min(0.016f, dt));
            double w = topBarTitleOmega;
            double k = w * w;
            double c = 2.0 * w; // ζ = 1.0 critical damping
            topBarTitleVelAlpha += (float) ((-k * (topBarTitleAlpha - topBarTitleTargetAlpha)
                    - c * topBarTitleVelAlpha) * dt);
            topBarTitleAlpha += topBarTitleVelAlpha * dt;
            topBarTitleVelTrans += (float) ((-k * (topBarTitleTrans - topBarTitleTargetTrans)
                    - c * topBarTitleVelTrans) * dt);
            topBarTitleTrans += topBarTitleVelTrans * dt;
            topBarTitleView.setAlpha(Math.max(0f, Math.min(1f, topBarTitleAlpha)));
            topBarTitleView.setTranslationY(topBarTitleTrans);
            boolean settled = Math.abs(topBarTitleAlpha - topBarTitleTargetAlpha) < 0.001f
                    && Math.abs(topBarTitleVelAlpha) < 0.01f
                    && Math.abs(topBarTitleTrans - topBarTitleTargetTrans) < 0.05f
                    && Math.abs(topBarTitleVelTrans) < 0.5f;
            if (settled) {
                topBarTitleAlpha = topBarTitleTargetAlpha;
                topBarTitleTrans = topBarTitleTargetTrans;
                topBarTitleVelAlpha = 0f;
                topBarTitleVelTrans = 0f;
                topBarTitleAnimRunning = false;
                topBarTitleView.setAlpha(topBarTitleAlpha);
                topBarTitleView.setTranslationY(topBarTitleTrans);
            } else {
                Choreographer.getInstance().postFrameCallback(this);
            }
        }
    };

    private void startTopBarTitleSpring(boolean show) {
        if (topBarTitleView == null) return;
        topBarTitleTargetAlpha = show ? 1f : 0f;
        topBarTitleTargetTrans = show ? 0f : UiKit.dp(this, 20);
        topBarTitleOmega = (float) (2.0 * Math.PI / (show ? 0.30f : 0.15f));
        topBarTitleVelAlpha = 0f;
        topBarTitleVelTrans = 0f;
        topBarTitleAnimRunning = true;
        topBarTitleLastNanos = 0L;
        Choreographer.getInstance().removeFrameCallback(topBarTitleFrame);
        Choreographer.getInstance().postFrameCallback(topBarTitleFrame);
    }

    private void updateTopBarTitleForScroll() {
        if (topBarTitleView == null || pageLargeTitleBlock == null || pageLargeTitleViews.isEmpty()) return;
        int blockH = pageLargeTitleBlock.getHeight();
        if (blockH <= 0) {
            pageScroll.post(this::updateTopBarTitleForScroll);
            return;
        }
        int scrollY = pageScroll.getScrollY();
        float frac = Math.max(0f, Math.min(1f, scrollY / (float) blockH));
        float fade = Math.max(0f, Math.min(1f, frac * 3f));
        for (View v : pageLargeTitleViews) v.setAlpha(1f - fade);
        boolean show = frac * 3f >= 1f;
        if (show != topBarTitleVisible) {
            topBarTitleVisible = show;
            startTopBarTitleSpring(show);
        }
    }

    private void renderPage() {
        currentAppVersionView = null;
        latestAppVersionView = null;
        if (page == PAGE_PERMISSION) buildPermissionPage();
        else if (page == PAGE_GUIDE) buildGuidePage();
        else buildMainPage();
    }

    private GradientDrawable pageBackground() {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{ UiKit.BG, UiKit.BG });
        return g;
    }

    private LinearLayout pageFrame() {
        LinearLayout root = UiKit.vbox(this);
        root.setBackground(null);
        root.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 14), UiKit.dp(this, 20), 0);
        return root;
    }

    private int statusBarHeight() {
        int statusBar = 0;
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) statusBar = getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) {
        }
        return statusBar;
    }

    private static String sysProp(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            Method m = c.getMethod("get", String.class);
            Object v = m.invoke(null, key);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 版本适配说明：模块依赖小米专有类 MiuiNotificationListener、
     * miui.systemui.plugin.ControlCenterWindowViewImpl 和 MIUI 插件 ClassLoader，
     * 所以非小米系统不可用；HyperOS 4 是本机实机验证环境；HyperOS 1-3 未测试；
     * MIUI 的控制中心架构不同，保留「慎用」提醒。
     */
    private void detectOsVersion() {
        String maker = (String.valueOf(android.os.Build.MANUFACTURER) + " "
                + String.valueOf(android.os.Build.BRAND)).toLowerCase(Locale.US);
        boolean xiaomi = maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco");
        String osCode = sysProp("ro.mi.os.version.code");
        String osName = sysProp("ro.mi.os.version.name");
        String miuiName = sysProp("ro.miui.ui.version.name");
        if (!xiaomi) {
            versionLabel = "非小米系统";
            versionStatus = "不可用";
            versionDetail = "本模块依赖小米 SystemUI 的 MiuiNotificationListener 与 HyperOS 控制中心插件，非小米系统无法使用";
            versionLevel = 2;
            return;
        }
        if (!osCode.isEmpty()) {
            int major = -1;
            try {
                major = Integer.parseInt(osCode.trim());
            } catch (Throwable ignored) {
            }
            if (major == 4) {
                versionLabel = "HyperOS 4" + (osName.isEmpty() ? "" : "（" + osName + "）");
                versionStatus = "可用";
                versionDetail = "HyperOS 4 已在本机实机验证，模块所需的小米专有类与插件可用";
                versionLevel = 0;
            } else if (major >= 1 && major <= 3) {
                versionLabel = "HyperOS " + major + (osName.isEmpty() ? "" : "（" + osName + "）");
                versionStatus = "未测试";
                versionDetail = "HyperOS 1–3 未实机验证；小米插件类可能随版本不同而无法工作";
                versionLevel = 1;
            } else {
                versionLabel = "HyperOS " + (osCode.isEmpty() ? "?" : osCode)
                        + (osName.isEmpty() ? "" : "（" + osName + "）");
                versionStatus = "未测试";
                versionDetail = "高于已验证的 HyperOS 4，尚未测试；小米专有类或插件结构可能已变化";
                versionLevel = 1;
            }
        } else if (!miuiName.isEmpty()) {
            versionLabel = "MIUI " + miuiName;
            versionStatus = "慎用";
            versionDetail = "MIUI 控制中心与 HyperOS 插件结构不同，未经验证，可能无法工作";
            versionLevel = 1;
        } else {
            versionLabel = "无法识别的小米系统";
            versionStatus = "未测试";
            versionDetail = "未检测到 HyperOS / MIUI 版本属性，无法确认框架兼容性";
            versionLevel = 1;
        }
    }

    private ScrollView scrollContent(LinearLayout page) {
        // 整个 App 页面（检测页 / 引导页 / 主设置页）复刻 KernelSU 使用的 Miuix overScrollVertical：
        // 阻尼曲线 x-x²+x³/3（range=视口高度），临界阻尼弹簧 period=0.4s（高初速>5000 时 0.55s）。
        BounceScrollView sv = new BounceScrollView(this);
        sv.setMiuixOverscroll(true);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    /** 把内容放进单一页面：全屏 ScrollView 可滚到顶部毛玻璃标题栏下方；底部可选固定操作条。 */
    private void installPage(LinearLayout content, String barTitle, boolean showBack,
                             boolean showRestart, View bottomBar) {
        topBarTitleAnimRunning = false;
        Choreographer.getInstance().removeFrameCallback(topBarTitleFrame);
        topBarTitleView = null;
        pageBlurView = null;
        FrameLayout shell = new FrameLayout(this);
        shell.setBackground(pageBackground());
        int status = statusBarHeight();
        int barH = status + UiKit.dp(this, 56);
        boolean hasTitle = barTitle != null && !barTitle.isEmpty();
        boolean hasBar = showBack || showRestart || hasTitle;
        BounceScrollView sv = new BounceScrollView(this);
        sv.setMiuixOverscroll(true);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setPadding(0, hasBar ? barH + UiKit.dp(this, 6) : status + UiKit.dp(this, 14), 0,
                bottomBar != null ? UiKit.dp(this, 104) : UiKit.dp(this, 18));
        sv.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        shell.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageShell = shell;
        pageScroll = sv;

        if (hasBar) {
            // 顶部半透明、自上而下逐渐模糊消失的标题栏（渐变 scrim 覆盖在滚动内容上）。
            FrameLayout bar = new FrameLayout(this);
            pageBlurView = new GradientBlurView(this);
            bar.addView(pageBlurView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            GradientDrawable grad = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{ UiKit.BG, UiKit.alpha(UiKit.BG, 0.94f),
                            UiKit.alpha(UiKit.BG, 0.62f), UiKit.alpha(UiKit.BG, 0f) });
            bar.setBackground(grad);
            int titleH = UiKit.dp(this, 56);
            if (showBack) {
                TextView back = UiKit.tv(this, "‹", 30f, UiKit.TEXT, false);
                back.setGravity(Gravity.CENTER);
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(UiKit.dp(this, 46), titleH);
                blp.gravity = Gravity.TOP | Gravity.START;
                blp.topMargin = status;
                back.setOnClickListener(v -> {
                    page = PAGE_PERMISSION;
                    lsposedActive = false;
                    scopeChecked = false;
                    checking = false;
                    renderPage();
                    runPermissionChecks();
                });
                bar.addView(back, blp);
            }
            if (hasTitle) {
                TextView title = UiKit.tv(this, barTitle, 17f, UiKit.TEXT, true);
                title.setGravity(Gravity.CENTER);
                title.setAlpha(0f);
                title.setTranslationY(UiKit.dp(this, 20));
                topBarTitleView = title;
                FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, titleH);
                tlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                tlp.topMargin = status;
                bar.addView(title, tlp);
            }
            if (showRestart) {
                // 仅保留图标的右上角重启入口：使用 Android 自带的圆形刷新/重启图标，不再画灰色圆底。
                ImageView restart = new ImageView(this);
                restart.setImageResource(android.R.drawable.ic_popup_sync);
                restart.setImageTintList(ColorStateList.valueOf(UiKit.TEXT));
                restart.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                restart.setPadding(UiKit.dp(this, 6), UiKit.dp(this, 6),
                        UiKit.dp(this, 6), UiKit.dp(this, 6));
                restart.setBackground(null);
                restart.setContentDescription("重启菜单");
                FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                        UiKit.dp(this, 40), UiKit.dp(this, 40));
                rlp.gravity = Gravity.TOP | Gravity.END;
                rlp.topMargin = status + UiKit.dp(this, 8);
                rlp.rightMargin = UiKit.dp(this, 14);
                restart.setOnClickListener(this::showRestartMenu);
                bar.addView(restart, rlp);
            }
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, barH + UiKit.dp(this, 30));
            blp.gravity = Gravity.TOP;
            shell.addView(bar, blp);
        }

        if (bottomBar != null) {
            bottomBar.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 22),
                    UiKit.dp(this, 20), UiKit.dp(this, 22));
            bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{ UiKit.alpha(UiKit.BG, 0f), UiKit.alpha(UiKit.BG, 0.92f), UiKit.BG }));
            FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.gravity = Gravity.BOTTOM;
            shell.addView(bottomBar, olp);
        }
        setContentView(shell);
        if (pageBlurView != null) pageBlurView.attachSource(content, pageScroll);
        sv.setOnOverscrollChangedListener(() -> {
            if (pageBlurView != null) pageBlurView.requestUpdate();
        });
        if (topBarTitleView != null) {
            topBarTitleVisible = false;
            topBarTitleAlpha = 0f;
            topBarTitleTrans = UiKit.dp(this, 20);
        }
        pageScroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (topBarTitleView != null) updateTopBarTitleForScroll();
            if (pageBlurView != null) pageBlurView.requestUpdate();
        });
        pageScroll.post(() -> {
            if (pageBlurView != null) pageBlurView.requestUpdate();
            if (topBarTitleView != null) updateTopBarTitleForScroll();
        });
    }

    private void showRestartMenu(View anchor) {
        if (restartPopup != null && restartPopup.isShowing()) return;
        final int menuWidth = UiKit.dp(this, 300);
        final int shadowPad = UiKit.dp(this, 22);
        final int yOff = UiKit.dp(this, 2);
        final FrameLayout wrapper = new FrameLayout(this);
        wrapper.setPadding(shadowPad, shadowPad, shadowPad, shadowPad);
        wrapper.setClipToPadding(false);
        wrapper.setClipChildren(false);

        LinearLayout menu = UiKit.vbox(this);
        // 参考图片：大圆角浅色卡片、加亮描边、柔和阴影、图标+标题+副标题（无右侧箭头）。
        int border = UiKit.DARK ? UiKit.alpha(0xFFFFFFFF, 0.30f) : 0xFFFFFFFF;
        menu.setBackground(UiKit.roundStroke(UiKit.CARD, border, 1.4f, 26f, this));
        menu.setPadding(UiKit.dp(this, 8), UiKit.dp(this, 8), UiKit.dp(this, 8), UiKit.dp(this, 8));
        menu.setElevation(UiKit.dp(this, 12));
        wrapper.addView(menu, new FrameLayout.LayoutParams(
                menuWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 非焦点 Popup：卡片外触摸回到 Activity 的 dispatchTouchEvent，以便先播完收起动画再真正 dismiss；
        // 返回键由 Activity.onBackPressed 同样走收起动画。
        PopupWindow pop = new PopupWindow(wrapper, menuWidth + shadowPad * 2,
                ViewGroup.LayoutParams.WRAP_CONTENT, false);
        pop.setBackgroundDrawable(new ColorDrawable(0x00000000));
        pop.setOutsideTouchable(false);
        pop.setOnDismissListener(() -> {
            if (restartMenuAnimator != null) {
                restartMenuAnimator.cancel();
                restartMenuAnimator = null;
            }
            if (restartPopup == pop) {
                restartPopup = null;
                restartMenu = null;
                restartMenuClosing = false;
            }
        });
        restartPopup = pop;
        restartMenu = menu;
        restartMenuClosing = false;

        addRestartMenuItem(menu, android.R.drawable.ic_popup_sync, "重启 SystemUI",
                "仅重启控制中心与通知界面", menuWidth, 0);
        addRestartMenuItem(menu, android.R.drawable.ic_lock_power_off, "重启系统",
                "重启整台设备", menuWidth, 1);

        // 初始状态放在右上角图标位置：缩小、透明、平移到图标中心。
        restartMenuStartTx = -anchor.getWidth() / 2f;
        restartMenuStartTy = -anchor.getHeight() / 2f - yOff - shadowPad;
        menu.setPivotX(menuWidth);
        menu.setPivotY(0f);
        menu.setScaleX(RESTART_MENU_START_SCALE);
        menu.setScaleY(RESTART_MENU_START_SCALE);
        menu.setAlpha(0f);
        menu.setTranslationX(restartMenuStartTx);
        menu.setTranslationY(restartMenuStartTy);

        try {
            pop.showAsDropDown(anchor, anchor.getWidth() - menuWidth - shadowPad, yOff);
            // 从图标处展开，最终整张卡片缩为布局的 70%；cubic-bezier 非线性减速。
            menu.post(() -> {
                ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(320L);
                anim.setInterpolator(new PathInterpolator(0.16f, 0.92f, 0.24f, 1f));
                anim.addUpdateListener(a -> {
                    float t = (float) a.getAnimatedValue();
                    float sc = RESTART_MENU_START_SCALE
                            + (RESTART_MENU_FINAL_SCALE - RESTART_MENU_START_SCALE) * t;
                    menu.setScaleX(sc);
                    menu.setScaleY(sc);
                    menu.setAlpha(Math.min(1f, t / 0.55f));
                    menu.setTranslationX(restartMenuStartTx * (1f - t));
                    menu.setTranslationY(restartMenuStartTy * (1f - t));
                });
                anim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (restartMenuAnimator == animation) restartMenuAnimator = null;
                    }
                });
                restartMenuAnimator = anim;
                anim.start();
            });
        } catch (Throwable ignored) {
        }
    }

    /** 收起动画：卡片从当前位置缩回右上角图标中心并淡出，结束后再 dismiss；点击菜单项时在结束后执行动作。 */
    private void closeRestartMenu(Runnable afterClose) {
        if (restartPopup == null || !restartPopup.isShowing()) {
            if (afterClose != null) afterClose.run();
            return;
        }
        if (restartMenuClosing || restartMenu == null) return;
        restartMenuClosing = true;
        if (restartMenuAnimator != null) restartMenuAnimator.cancel();
        final LinearLayout menu = restartMenu;
        final PopupWindow pop = restartPopup;
        // 与展开完全同一条路径、同一条三次贝塞尔曲线的时间反演（0.16,0.92,0.24,1 → 0.76,0,0.84,0.08）。
        // 状态参数 u: 1=完全展开，0=回到图标原始位置；scale/alpha/translation 的公式与展开动画完全一致。
        ValueAnimator anim = ValueAnimator.ofFloat(1f, 0f);
        anim.setDuration(320L);
        anim.setInterpolator(new PathInterpolator(0.76f, 0f, 0.84f, 0.08f));
        anim.addUpdateListener(a -> {
            float u = (float) a.getAnimatedValue();
            float sc = RESTART_MENU_START_SCALE
                    + (RESTART_MENU_FINAL_SCALE - RESTART_MENU_START_SCALE) * u;
            menu.setScaleX(sc);
            menu.setScaleY(sc);
            menu.setAlpha(Math.min(1f, u / 0.55f));
            // 展开时 translation = startTx * (1 - u)，收起必须沿同一公式返回，否则首帧会先跳到 startTx。
            menu.setTranslationX(restartMenuStartTx * (1f - u));
            menu.setTranslationY(restartMenuStartTy * (1f - u));
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (restartMenuAnimator == animation) restartMenuAnimator = null;
                if (pop.isShowing()) pop.dismiss();
                if (afterClose != null) afterClose.run();
            }
        });
        restartMenuAnimator = anim;
        anim.start();
    }

    private void addRestartMenuItem(LinearLayout menu, int iconRes, String title, String subtitle,
                                    int menuWidth, int idx) {
        LinearLayout row = UiKit.hbox(this);
        row.setClickable(true);
        row.setFocusable(true);
        row.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 16),
                UiKit.dp(this, 18), UiKit.dp(this, 16));
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(UiKit.TEXT));
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        // 「重启 SystemUI」的圆形图标比原来缩小 10%（28dp → 25dp）。
        int iconSize = idx == 0 ? UiKit.dp(this, 25) : UiKit.dp(this, 28);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                iconSize, iconSize);
        ilp.rightMargin = UiKit.dp(this, 16);
        row.addView(icon, ilp);

        LinearLayout texts = UiKit.vbox(this);
        TextView t = UiKit.tv(this, title, 19f, UiKit.TEXT, true);
        texts.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView s = UiKit.tv(this, subtitle, 14.5f, UiKit.SUB, false);
        s.setPadding(0, UiKit.dp(this, 4), 0, 0);
        texts.addView(s, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnClickListener(v -> {
            closeRestartMenu(() -> {
                if (idx == 0) restartSystemUi();
                else restartEntireSystem();
            });
        });
        menu.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void restartEntireSystem() {
        try {
            Intent i = new Intent(ConfigBridge.ACTION_REBOOT_SYSTEM);
            i.setPackage("com.android.systemui");
            sendBroadcast(i);
            Toast.makeText(this, "正在重启系统…", Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private void addHeader(LinearLayout content, String eyebrow, String title, String subtitle) {
        if (eyebrow != null && !eyebrow.isEmpty()) {
            TextView e = UiKit.tv(this, eyebrow, 13f, UiKit.SUB, true);
            e.setLetterSpacing(0.06f);
            content.addView(e, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        TextView t = UiKit.tv(this, title, 30f, UiKit.TEXT, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = (eyebrow != null && !eyebrow.isEmpty()) ? UiKit.dp(this, 8) : 0;
        content.addView(t, tlp);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = UiKit.tv(this, subtitle, 13f, UiKit.SUB, false);
            s.setLineSpacing(0, 1.2f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = UiKit.dp(this, 8);
            content.addView(s, slp);
        }
    }

    /** 主设置页的大标题区域：折叠时随滚动淡出，顶部中间小标题在它完全消失后才出现。 */
    private void addMainHeader(LinearLayout content) {
        LinearLayout block = UiKit.vbox(this);
        TextView t = UiKit.tv(this, "MergeShade 设置", 30f, UiKit.TEXT, true);
        block.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        currentAppVersionView = UiKit.tv(this, "当前版本：…", 13f, UiKit.TEXT, false);
        LinearLayout.LayoutParams cvlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cvlp.topMargin = UiKit.dp(this, 10);
        block.addView(currentAppVersionView, cvlp);
        latestAppVersionView = UiKit.tv(this, "最新版本：检测中…", 13f, UiKit.SUB, false);
        LinearLayout.LayoutParams lvlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lvlp.topMargin = UiKit.dp(this, 3);
        block.addView(latestAppVersionView, lvlp);
        View.OnClickListener openRelease = v -> openReleasePage();
        currentAppVersionView.setOnClickListener(openRelease);
        latestAppVersionView.setOnClickListener(openRelease);
        TextView s = UiKit.tv(this,
                "控制中心通知层 · 所有修改都会写入用户配置文件，重启 SystemUI 后生效\n"
                        + "多次重启 System UI 后，可能会进入 LSPosed 安全模式，这是正常现象，重启系统即可",
                13f, UiKit.SUB, false);
        s.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = UiKit.dp(this, 8);
        block.addView(s, slp);
        content.addView(block, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pageLargeTitleBlock = block;
        pageLargeTitleViews.clear();
        pageLargeTitleViews.add(t);
        pageLargeTitleViews.add(currentAppVersionView);
        pageLargeTitleViews.add(latestAppVersionView);
        pageLargeTitleViews.add(s);
        refreshAppVersionViews();
    }

    private void loadCurrentAppVersion() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            currentAppVersion = VersionCheck.currentFromPackage(pi.versionName, (int) pi.getLongVersionCode());
        } catch (Throwable t) {
            currentAppVersion = null;
        }
    }

    private void refreshAppVersionViews() {
        if (currentAppVersionView == null || latestAppVersionView == null) return;
        if (currentAppVersion == null) loadCurrentAppVersion();
        if (currentAppVersion == null) {
            currentAppVersionView.setText("当前版本：未知");
        } else {
            currentAppVersionView.setText("当前版本：" + currentAppVersion.versionName
                    + "(" + currentAppVersion.num + ")");
        }
        currentAppVersionView.setTextColor(UiKit.TEXT);
        VersionCheck.Info latest = checkedLatestAppVersion;
        if (latest != null) {
            String text = "最新版本：" + latest.versionName + "(" + latest.num + ")";
            boolean newer = VersionCheck.isNewer(currentAppVersion, latest);
            if (newer) {
                text += "[新版本]";
                if (VersionCheck.isImportantUpdate(currentAppVersion, latest)) text += "[重要更新]";
                latestAppVersionView.setTextColor(UiKit.DARK ? VERSION_UPDATE_YELLOW_DARK
                        : VERSION_UPDATE_YELLOW_LIGHT);
            } else {
                latestAppVersionView.setTextColor(UiKit.TEXT);
            }
            latestAppVersionView.setText(text);
        } else if (appVersionCheckRunning) {
            latestAppVersionView.setText("最新版本：检测中…");
            latestAppVersionView.setTextColor(UiKit.SUB);
        } else if (!appVersionCheckError.isEmpty()) {
            latestAppVersionView.setText("最新版本：检测失败（点击打开 Release）");
            latestAppVersionView.setTextColor(UiKit.SUB);
        } else {
            latestAppVersionView.setText("最新版本：等待检测");
            latestAppVersionView.setTextColor(UiKit.SUB);
        }
    }

    /** 从 GitHub Release 读取最新版本；同一分钟内复用结果，避免每次 render/resume 都请求 API。 */
    private void ensureLatestAppVersionChecked(boolean force) {
        if (appVersionCheckRunning) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && appVersionCheckFinishedAt > 0
                && now - appVersionCheckFinishedAt < VERSION_CHECK_TTL_MS) {
            refreshAppVersionViews();
            return;
        }
        appVersionCheckRunning = true;
        appVersionCheckError = "";
        final int generation = ++appVersionCheckGeneration;
        refreshAppVersionViews();
        Thread t = new Thread(() -> {
            VersionCheck.Info result = null;
            String error = "";
            try {
                result = VersionCheck.fetchLatest();
            } catch (Throwable e) {
                error = String.valueOf(e.getMessage());
            }
            final VersionCheck.Info fetched = result;
            final String failure = error;
            handler.post(() -> {
                if (isDestroyed() || generation != appVersionCheckGeneration) return;
                appVersionCheckRunning = false;
                appVersionCheckFinishedAt = SystemClock.elapsedRealtime();
                if (fetched != null) {
                    checkedLatestAppVersion = fetched;
                    appVersionCheckError = "";
                } else {
                    appVersionCheckError = failure;
                    android.util.Log.w(MergeShadeModule.TAG, "GitHub release version check failed: " + failure);
                }
                refreshAppVersionViews();
            });
        }, "mergeshade-version-check");
        t.setDaemon(true);
        t.start();
    }

    /** 两行版本文字都可点击：优先打开最新 Release 页；尚未取到或失败时打开 Releases 列表。 */
    private void openReleasePage() {
        String url = checkedLatestAppVersion != null && checkedLatestAppVersion.releaseUrl != null
                ? checkedLatestAppVersion.releaseUrl : VersionCheck.RELEASES_PAGE;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    // ================================================================ 1. 权限检测页

    private void buildPermissionPage() {
        LinearLayout content = pageFrame();
        pageLargeTitleBlock = null;
        pageLargeTitleViews.clear();
        addHeader(content, null, "使用前准备", null);

        content.addView(UiKit.sectionLabel(this, "权限检测"));
        LinearLayout card = UiKit.card(this);

        card.addView(permissionRow("L", "LSPosed 激活检测", "模块必须运行在已激活的 LSPosed 环境",
                checking ? "检测中…" : lsposedActive ? "已激活" : "未激活",
                checking ? UiKit.SUB : lsposedActive ? UiKit.GREEN : UiKit.RED));

        card.addView(permissionRow("◎", "LSPosed 作用域勾选检测",
                "在 LSPosed 中把本模块作用域勾选为「系统界面 com.android.systemui」",
                checking ? "检测中…" : scopeChecked ? "已勾选" : "未勾选",
                checking ? UiKit.SUB : scopeChecked ? UiKit.GREEN : UiKit.RED));

        card.addView(permissionRow("M", "HyperOS / MIUI 版本",
                "当前系统：" + versionLabel + " · " + versionDetail, versionStatus,
                versionLevel == 0 ? UiKit.GREEN : versionLevel == 1 ? UiKit.AMBER : UiKit.RED));

        content.addView(card);

        boolean mandatoryOk = lsposedActive && scopeChecked && versionLevel != 2;
        if (!checking && !mandatoryOk) {
            TextView hint = UiKit.tv(this,
                    versionLevel == 2 ? "当前系统不是小米/HyperOS，本模块依赖小米专有组件，无法继续使用。"
                            : "完成两项必选检测后，底部会出现「继续」按钮。点击「重新检测」可再次探测。",
                    12.5f, UiKit.SUB, false);
            hint.setLineSpacing(0, 1.2f);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.topMargin = UiKit.dp(this, 14);
            content.addView(hint, hlp);
        }
        if (!checking) {
            TextView retry = UiKit.button(this, "重新检测", false, true);
            retry.setOnClickListener(v -> {
                checking = false;
                runPermissionChecks();
            });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = UiKit.dp(this, 16);
            content.addView(retry, rlp);
        }

        LinearLayout bottom = null;
        if (mandatoryOk) {
            bottom = UiKit.vbox(this);
            TextView next = UiKit.button(this, "继续", true, true);
            next.setOnClickListener(v -> {
                page = PAGE_GUIDE;
                renderPage();
            });
            bottom.addView(next, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        installPage(content, null, false, false, bottom);
    }

    private LinearLayout permissionRow(String glyph, String title, String subtitle,
                                       String status, int statusColor) {
        TextView badge = UiKit.badge(this, status, statusColor);
        return UiKit.row(this, glyph, title, subtitle, badge, false);
    }

    /** 在后台探测模块响应（证明 LSPosed 激活且 SystemUI 作用域已勾选）；不再申请或检测 root。 */
    private void runPermissionChecks() {
        if (checking) return;
        checking = true;
        buildPermissionPage();
        new Thread(() -> {
            boolean foundPong = false;
            long before = 0;
            try {
                before = ConfigStore.load(MainActivity.this).optLong(ConfigStore.KEY_MODULE_PONG_AT, 0L);
                Intent ping = new Intent(ConfigBridge.ACTION_PING);
                ping.setPackage("com.android.systemui");
                sendBroadcast(ping);
                for (int i = 0; i < 16; i++) {
                    Thread.sleep(100);
                    long now = ConfigStore.load(MainActivity.this).optLong(ConfigStore.KEY_MODULE_PONG_AT, 0L);
                    if (now > before) {
                        foundPong = true;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            final boolean fScope = foundPong;
            runOnUiThread(() -> {
                checking = false;
                lsposedActive = fScope;
                scopeChecked = fScope;
                if (page == PAGE_PERMISSION) buildPermissionPage();
            });
        }).start();
    }

    // ================================================================ 2. 边距引导页

    private void buildGuidePage() {
        JSONObject cfg = ConfigStore.load(this);
        LinearLayout content = pageFrame();
        pageLargeTitleBlock = null;
        pageLargeTitleViews.clear();
        addHeader(content, null, "获取控制中心边距", null);

        // 01 自动检测
        content.addView(UiKit.sectionLabel(this, "01  自动检测"));
        LinearLayout card1 = UiKit.card(this);
        TextView autoTitle = UiKit.tv(this, "自动检测边距", 15.5f, UiKit.TEXT, true);
        autoTitle.setPadding(0, UiKit.dp(this, 12), 0, 0);
        card1.addView(autoTitle);
        TextView autoDesc = UiKit.tv(this,
                "点击后 App 会通知 SystemUI 开始测量。请先横屏展开一次控制中心，再转为竖屏展开一次；测完自动写入用户配置 JSON。",
                12.5f, UiKit.SUB, false);
        autoDesc.setLineSpacing(0, 1.2f);
        autoDesc.setPadding(0, UiKit.dp(this, 6), 0, 0);
        card1.addView(autoDesc);
        if (autoStatus != null && !autoStatus.isEmpty()) {
            TextView status = UiKit.tv(this, autoStatus, 13f, UiKit.TEXT, true);
            status.setPadding(0, UiKit.dp(this, 9), 0, 0);
            card1.addView(status);
        }
        TextView autoBtn = UiKit.button(this,
                detectionRestartScheduled ? "即将重启 SystemUI…"
                        : autoRunning ? "正在等待检测…" : "开始检测边距",
                true, !autoRunning && !detectionRestartScheduled);
        autoBtn.setOnClickListener(v -> startAutoAcquire());
        LinearLayout.LayoutParams ablp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ablp.topMargin = UiKit.dp(this, 13);
        ablp.bottomMargin = UiKit.dp(this, 12);
        card1.addView(autoBtn, ablp);
        content.addView(card1);

        // 02 导入配置文件
        content.addView(UiKit.sectionLabel(this, "02  导入配置文件"));
        LinearLayout card2 = UiKit.card(this);
        TextView impTitle = UiKit.tv(this, "从已有 JSON 导入", 15.5f, UiKit.TEXT, true);
        impTitle.setPadding(0, UiKit.dp(this, 12), 0, 0);
        card2.addView(impTitle);
        TextView impDesc = UiKit.tv(this,
                "使用系统文件选择器选择已有的 mergeshade_config.json，导入其中的边距和全部可修改选项。",
                12.5f, UiKit.SUB, false);
        impDesc.setLineSpacing(0, 1.2f);
        impDesc.setPadding(0, UiKit.dp(this, 6), 0, 0);
        card2.addView(impDesc);
        TextView impBtn = UiKit.button(this, "选择 JSON 文件", false, true);
        impBtn.setOnClickListener(v -> pickConfigFile());
        LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iblp.topMargin = UiKit.dp(this, 13);
        iblp.bottomMargin = UiKit.dp(this, 12);
        card2.addView(impBtn, iblp);
        content.addView(card2);

        // 03 当前配置并开始使用
        content.addView(UiKit.sectionLabel(this, "03  当前配置并开始使用"));
        LinearLayout card3 = UiKit.card(this);
        TextView curTitle = UiKit.tv(this, "配置文件中的边距", 15.5f, UiKit.TEXT, true);
        curTitle.setPadding(0, UiKit.dp(this, 12), 0, 0);
        card3.addView(curTitle);
        TextView land = UiKit.tv(this, marginSummary(cfg, true), 13f, UiKit.SUB, false);
        land.setPadding(0, UiKit.dp(this, 9), 0, 0);
        card3.addView(land);
        TextView port = UiKit.tv(this, marginSummary(cfg, false), 13f, UiKit.SUB, false);
        port.setPadding(0, UiKit.dp(this, 5), 0, 0);
        card3.addView(port);

        boolean complete = marginsComplete(cfg);
        TextView ready = UiKit.tv(this,
                complete ? "横屏和竖屏边距均已就绪，可以开始使用。"
                        : "尚未获取完整边距：请使用上方「自动检测」或「选择 JSON 文件」。",
                12.5f, UiKit.SUB, false);
        ready.setPadding(0, UiKit.dp(this, 10), 0, 0);
        ready.setLineSpacing(0, 1.2f);
        card3.addView(ready);

        TextView start = UiKit.button(this, "开始使用",
                true, complete && !startPending && !autoRunning && !detectionRestartScheduled);
        start.setOnClickListener(v -> beginUse());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = UiKit.dp(this, 15);
        slp.bottomMargin = UiKit.dp(this, 12);
        card3.addView(start, slp);
        content.addView(card3);

        TextView foot = UiKit.tv(this,
                "所有可修改项保存在 /data/user/0/com.yxtomasz.mergeshade/files/mergeshade_config.json；SystemUI 重启后读取生效。",
                11.5f, UiKit.SUB, false);
        foot.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = UiKit.dp(this, 12);
        flp.bottomMargin = UiKit.dp(this, 28);
        content.addView(foot, flp);

        installPage(content, null, true, false, null);
    }

    private static final String[] MARGIN_KEYS = {
            ConfigStore.KEY_LANDSCAPE, ConfigStore.KEY_PORTRAIT,
            ConfigStore.KEY_TOP_LANDSCAPE, ConfigStore.KEY_TOP_PORTRAIT,
            ConfigStore.KEY_LIST_INSET_LANDSCAPE, ConfigStore.KEY_LIST_INSET_PORTRAIT };
    private static final String[] MARGIN_LANDSCAPE_KEYS = {
            ConfigStore.KEY_LANDSCAPE, ConfigStore.KEY_TOP_LANDSCAPE,
            ConfigStore.KEY_LIST_INSET_LANDSCAPE };
    private static final String[] MARGIN_PORTRAIT_KEYS = {
            ConfigStore.KEY_PORTRAIT, ConfigStore.KEY_TOP_PORTRAIT,
            ConfigStore.KEY_LIST_INSET_PORTRAIT };

    private boolean marginsComplete(JSONObject cfg) {
        for (String k : MARGIN_KEYS) {
            int min = isListInsetKey(k) ? 0 : 1;
            if (cfg.optInt(k, -1) < min) return false;
        }
        return true;
    }

    private boolean isListInsetKey(String key) {
        return ConfigStore.KEY_LIST_INSET_LANDSCAPE.equals(key)
                || ConfigStore.KEY_LIST_INSET_PORTRAIT.equals(key);
    }

    private String valueOrMissing(int v) {
        return v > 0 ? String.valueOf(v) : "--";
    }

    private String marginSummary(JSONObject cfg, boolean landscape) {
        int left = cfg.optInt(landscape ? ConfigStore.KEY_LANDSCAPE : ConfigStore.KEY_PORTRAIT, -1);
        int top = cfg.optInt(landscape ? ConfigStore.KEY_TOP_LANDSCAPE : ConfigStore.KEY_TOP_PORTRAIT, -1);
        String insetKey = landscape ? ConfigStore.KEY_LIST_INSET_LANDSCAPE
                : ConfigStore.KEY_LIST_INSET_PORTRAIT;
        int inset = cfg.optInt(insetKey, -1);
        boolean insetCalibrated = cfg.optBoolean(ConfigStore.listInsetCalibratedKey(insetKey), false);
        return (landscape ? "横屏" : "竖屏") + "　左边距 " + valueOrMissing(left)
                + " px　上边距 " + valueOrMissing(top) + " px　列表顶部缩进 "
                + (inset >= 0 ? String.valueOf(inset) : "--") + " px"
                + (insetCalibrated ? "" : "（待校准）");
    }

    /**
     * 六项边距的合理范围（按设备短边像素自适应）：
     * 左边距 1..短边/5；上边距 1..短边/2；列表顶部缩进 0..短边*3/4。
     * 例如本机 3200×2136 时分别为 1–427、1–1068、0–1602 px。
     */
    private int marginMaxFor(String key) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int shortSide = Math.min(dm.widthPixels, dm.heightPixels);
        if (ConfigStore.KEY_LANDSCAPE.equals(key) || ConfigStore.KEY_PORTRAIT.equals(key)) {
            return Math.max(1, Math.round(shortSide / 5f));
        }
        if (ConfigStore.KEY_TOP_LANDSCAPE.equals(key) || ConfigStore.KEY_TOP_PORTRAIT.equals(key)) {
            return Math.max(1, Math.round(shortSide / 2f));
        }
        return Math.max(1, Math.round(shortSide * 0.75f));
    }

    /** 一个方向一行：左边距 / 上边距 / 列表顶部缩进三个数字框并排。 */
    private void addMarginEditors(LinearLayout card, JSONObject cfg, String direction,
                                  String keyLeft, String keyTop, String keyListInset,
                                  List<EditText> inputs, EditText[] group) {
        LinearLayout row = UiKit.hbox(this);
        row.setPadding(0, UiKit.dp(this, 9), 0, UiKit.dp(this, 9));
        TextView dir = UiKit.tv(this, direction, 14f, UiKit.SUB, true);
        row.addView(dir, new LinearLayout.LayoutParams(
                UiKit.dp(this, 46), ViewGroup.LayoutParams.WRAP_CONTENT));
        addMarginField(row, "左边距", keyLeft, cfg, inputs, group, 0);
        addMarginField(row, "上边距", keyTop, cfg, inputs, group, 1);
        addMarginField(row, "列表顶部缩进", keyListInset, cfg, inputs, group, 2);
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 三个并排格中的一格：上面标签，下面数字框。 */
    private void addMarginField(LinearLayout row, String label, String key, JSONObject cfg,
                                List<EditText> inputs, EditText[] group, int groupIndex) {
        int value = cfg.optInt(key, -1);
        int max = marginMaxFor(key);
        int min = isListInsetKey(key) ? 0 : 1;
        TextView t = UiKit.tv(this, label + " (" + min + "–" + max + " px)", 12f, UiKit.SUB, true);
        t.setSingleLine(false);
        EditText input = new EditText(this);
        input.setText(value >= min ? String.valueOf(value) : "");
        input.setHint("--");
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(5) });
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setSingleLine(true);
        input.setSelectAllOnFocus(false);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        input.setTextColor(UiKit.TEXT);
        input.setHintTextColor(UiKit.SUB);
        input.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        input.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        input.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 7), UiKit.dp(this, 10), UiKit.dp(this, 7));
        input.setBackground(UiKit.roundStroke(UiKit.CARD_ELEV, UiKit.DIVIDER, 1f, 12f, this));
        input.setFocusable(true);
        input.setFocusableInTouchMode(true);
        input.setOnEditorActionListener((v, actionId, event) -> {
            v.clearFocus();
            hideKeyboard();
            return true;
        });
        input.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) commitMarginField((EditText) v, key);
        });
        LinearLayout col = UiKit.vbox(this);
        col.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 42));
        ilp.topMargin = UiKit.dp(this, 5);
        col.addView(input, ilp);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (row.getChildCount() > 1) clp.leftMargin = UiKit.dp(this, 12);
        row.addView(col, clp);
        if (inputs != null) inputs.add(input);
        if (group != null && groupIndex >= 0 && groupIndex < group.length) group[groupIndex] = input;
    }

    /** 边距锁定：数字框灰显禁改，手动检测 / 重新运行引导两行也灰显禁点。 */
    private void applyMarginLock(boolean locked, List<EditText> inputs, List<View> actionRows) {
        for (int i = 0; i < inputs.size(); i++) {
            EditText input = inputs.get(i);
            if (locked && input.isFocused()) input.clearFocus();
            input.setEnabled(!locked);
            input.setFocusable(!locked);
            input.setFocusableInTouchMode(!locked);
            input.setAlpha(locked ? 0.38f : 1f);
        }
        for (int i = 0; i < actionRows.size(); i++) {
            View row = actionRows.get(i);
            row.setEnabled(!locked);
            row.setClickable(!locked);
            row.setFocusable(!locked);
            row.setAlpha(locked ? 0.38f : 1f);
        }
    }

    /**
     * 与检测进度同步：未测出的方向清空三格并显示绿色呼吸边框，已经测出的方向填入配置值并停止呼吸。
     * 页面重建（onResume/renderPage）时也按当前检测状态重建，不会因为界面刷新丢失呼吸状态。
     */
    private void syncMarginDetectUi(JSONObject cfg) {
        if (marginLandscapeBreath != null) {
            marginLandscapeBreath.cancel();
            marginLandscapeBreath = null;
        }
        if (marginPortraitBreath != null) {
            marginPortraitBreath.cancel();
            marginPortraitBreath = null;
        }
        restoreMarginBoxBackground(marginLandscapeFields);
        restoreMarginBoxBackground(marginPortraitFields);
        if (!marginDetectRunning) return;
        if (marginDetectLandscapeDone) {
            fillMarginDirectionFromConfig(marginLandscapeFields, MARGIN_LANDSCAPE_KEYS);
        } else {
            clearMarginFields(marginLandscapeFields);
            marginLandscapeBreath = startMarginBreath(marginLandscapeFields);
        }
        if (marginDetectPortraitDone) {
            fillMarginDirectionFromConfig(marginPortraitFields, MARGIN_PORTRAIT_KEYS);
        } else {
            clearMarginFields(marginPortraitFields);
            marginPortraitBreath = startMarginBreath(marginPortraitFields);
        }
        // 检测期间不许改数字框（否则失焦校验会把清空的值又填回去），按钮也不可重复触发。
        for (int i = 0; i < marginInputs.size(); i++) {
            EditText input = marginInputs.get(i);
            input.setEnabled(false);
            input.setFocusable(false);
            input.setFocusableInTouchMode(false);
        }
        for (int i = 0; i < marginLockedActionRows.size(); i++) {
            View row = marginLockedActionRows.get(i);
            row.setEnabled(false);
            row.setClickable(false);
            row.setFocusable(false);
        }
    }

    private void clearMarginFields(EditText[] fields) {
        for (int i = 0; i < fields.length; i++) {
            if (fields[i] != null) fields[i].setText("");
        }
    }

    private void fillMarginDirectionFromConfig(EditText[] fields, String[] keys) {
        JSONObject c = ConfigStore.load(this);
        for (int i = 0; i < fields.length && i < keys.length; i++) {
            if (fields[i] == null) continue;
            int v = c.optInt(keys[i], -1);
            int min = isListInsetKey(keys[i]) ? 0 : 1;
            fields[i].setText(v >= min ? String.valueOf(v) : "");
        }
    }

    private void restoreMarginBoxBackground(EditText[] fields) {
        for (int i = 0; i < fields.length; i++) {
            if (fields[i] != null) {
                fields[i].setBackground(UiKit.roundStroke(
                        UiKit.CARD_ELEV, UiKit.DIVIDER, 1f, 12f, this));
            }
        }
    }

    /** 绿色渐变呼吸框：在深色输入框背景上用绿色描边做往复明暗呼吸。 */
    private ValueAnimator startMarginBreath(EditText[] fields) {
        final int green = 0xFF35D27D;
        final List<GradientDrawable> drawables = new ArrayList<>();
        for (int i = 0; i < fields.length; i++) {
            EditText input = fields[i];
            if (input == null) continue;
            GradientDrawable d = UiKit.roundStroke(UiKit.CARD_ELEV,
                    UiKit.alpha(green, 0.22f), 2.4f, 12f, this);
            input.setBackground(d);
            drawables.add(d);
        }
        ValueAnimator anim = ValueAnimator.ofArgb(UiKit.alpha(green, 0.22f), green);
        anim.setDuration(850L);
        anim.setRepeatMode(ValueAnimator.REVERSE);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        final int stroke = Math.max(2, UiKit.dp(this, 2.4f));
        anim.addUpdateListener(a -> {
            int color = (Integer) a.getAnimatedValue();
            for (int i = 0; i < drawables.size(); i++) drawables.get(i).setStroke(stroke, color);
        });
        anim.start();
        return anim;
    }

    /**
     * 通知中心可回复通知的发送按钮：31.33dp 蓝色圆 + 居中的原生同形白色箭头（已顺时针转 90°）。
     * 外层用固定尺寸容器，避免 UiKit.row 以 WRAP_CONTENT 覆盖 ImageView 的尺寸后把圆压成窄椭圆。
     */
    private View makeReplySendButton(String description) {
        int size = UiKit.dp(this, 31.33f);
        FrameLayout holder = new FrameLayout(this);
        ImageView button = new ImageView(this);
        button.setImageResource(R.drawable.ic_notification_reply_send);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xFF0D84FF);
        button.setBackground(bg);
        // CENTER（不缩放）：箭头保持原生 10.67×12.67dp（旋转后 12.67×10.67dp）大小，不随 31.33dp 圆放大。
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setPadding(0, 0, 0, 0);
        button.setContentDescription(description);
        button.setClickable(false);
        button.setFocusable(false);
        holder.addView(button, new FrameLayout.LayoutParams(size, size));
        return holder;
    }

    /** 数字框失焦时校验并保存；非法值恢复原值。空值也视为非法，不写配置。 */
    private void commitMarginField(EditText input, String key) {
        String raw = input.getText().toString().trim();
        JSONObject cfg = ConfigStore.load(this);
        int old = cfg.optInt(key, -1);
        int min = isListInsetKey(key) ? 0 : 1;
        int max = marginMaxFor(key);
        int rawValue = -1;
        boolean valid = false;
        try {
            rawValue = Integer.parseInt(raw);
            valid = true;
        } catch (Throwable ignored) {
        }
        if (!valid) {
            if (raw.length() > 0) {
                Toast.makeText(this, "请输入 " + min + "–" + max + " 之间的整数像素值",
                        Toast.LENGTH_SHORT).show();
            }
            input.setText(old >= min ? String.valueOf(old) : "");
            return;
        }
        int value = Math.max(min, Math.min(max, rawValue));
        if (value != rawValue) {
            Toast.makeText(this, "超出允许范围，已调整为 " + value + "（" + min + "–" + max + " px）",
                    Toast.LENGTH_SHORT).show();
        }
        if (value != old) {
            try {
                cfg.put(key, value);
                String calibratedKey = ConfigStore.listInsetCalibratedKey(key);
                if (calibratedKey != null) cfg.put(calibratedKey, true);
                if (!ConfigStore.save(this, cfg)) {
                    Toast.makeText(this, "保存失败，请重试", Toast.LENGTH_SHORT).show();
                    input.setText(old >= min ? String.valueOf(old) : "");
                    return;
                }
                // 用户手动改边距＝接管校准：取消还挂着的检测请求，避免之后的展开又把它改回去。
                cancelPendingDetectRequest();
            } catch (Throwable t) {
                Toast.makeText(this, "保存失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                input.setText(old >= min ? String.valueOf(old) : "");
                return;
            }
        }
        input.setText(String.valueOf(value));
    }

    /** 点击自动检测：写入测量请求并通知 SystemUI；用户按提示横/竖屏各展开一次，后台轮询配置直到测完。 */
    private void startAutoAcquire() {
        if (autoRunning || detectionRestartScheduled) return;
        autoRunning = true;
        autoStatus = "等待检测：请先横屏展开一次控制中心，再转为竖屏并展开一次…";
        buildGuidePage();
        final long detectStartAt = System.currentTimeMillis();
        try {
            JSONObject c = ConfigStore.load(this);
            // 不把已有边距清成 -1：SystemUI 控制中心首次 attach 时若读到 -1，会按 fallback 布局
            // 测量并保存错误的列表顶部缩进。已有值保留，模块内部会重新记录两个方向。
            c.put(ConfigStore.KEY_DETECT_REQUESTED, true);
            ConfigStore.save(this, c);
            Intent d = new Intent(ConfigBridge.ACTION_DETECT);
            d.setPackage("com.android.systemui");
            sendBroadcast(d);
            Toast.makeText(this, "已开始检测：请横屏展开一次控制中心，再竖屏展开一次", Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
        new Thread(() -> {
            boolean ok = false;
            boolean landToast = false;
            boolean portToast = false;
            try {
                // 最多等 3 分钟：横竖屏切换、等面板展开可能超过原来的 60 秒，超时太短会中途放弃检测。
                for (int i = 0; i < 600; i++) {
                    Thread.sleep(300);
                    JSONObject c = ConfigStore.load(MainActivity.this);
                    if (!landToast && c.optLong(ConfigStore.KEY_MARGIN_LANDSCAPE_AT, 0L) >= detectStartAt) {
                        landToast = true;
                        runOnUiThread(() -> Toast.makeText(MainActivity.this,
                                "横屏边距识别成功", Toast.LENGTH_SHORT).show());
                    }
                    if (!portToast && c.optLong(ConfigStore.KEY_MARGIN_PORTRAIT_AT, 0L) >= detectStartAt) {
                        portToast = true;
                        runOnUiThread(() -> Toast.makeText(MainActivity.this,
                                "竖屏边距识别成功", Toast.LENGTH_SHORT).show());
                    }
                    if (marginsComplete(c) && landToast && portToast) {
                        ok = true;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            final boolean done = ok;
            runOnUiThread(() -> {
                autoRunning = false;
                if (done) {
                    detectionRestartScheduled = true;
                    autoStatus = "检测完成，边距已保存；3s 后重启 SystemUI…";
                    if (page == PAGE_GUIDE) buildGuidePage();
                    scheduleDetectCompleteRestart(false);
                } else {
                    // 超时后必须撤回请求；否则残留的 detect_requested 会在以后某次展开时突然重新检测并改掉手填的值。
                    cancelPendingDetectRequest();
                    autoStatus = "等待超时，请点击「开始检测边距」后按提示完成横屏、竖屏各一次展开。";
                    if (page == PAGE_GUIDE) buildGuidePage();
                    Toast.makeText(MainActivity.this, autoStatus, Toast.LENGTH_SHORT).show();
                }
            });
        }, "mergeshade-wait-margins").start();
    }

    private void pickConfigFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{ "application/json", "text/json", "text/plain", "*/*" });
            startActivityForResult(i, REQ_IMPORT_JSON);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择器：" + t, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT_JSON || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("无法打开所选文件");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            String text = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            JSONObject imported = new JSONObject(text);
            JSONObject cfg = ConfigStore.load(this);
            Iterator<String> it = imported.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("version".equals(k) || "app_started".equals(k) || "app_started_at".equals(k)
                        || "detect_requested".equals(k) || "guide_completed".equals(k)
                        || "module_pong_at".equals(k) || "updated_at".equals(k)
                        || ConfigStore.LEGACY_KEY_TILE_TOP_LANDSCAPE.equals(k)
                        || ConfigStore.LEGACY_KEY_TILE_TOP_PORTRAIT.equals(k)) continue;
                cfg.put(k, imported.opt(k));
            }
            cfg.put(ConfigStore.KEY_DETECT_REQUESTED, false);
            ConfigStore.save(this, cfg);
            cancelPendingDetectRequest();
            autoStatus = "已导入配置文件：" + uri.getLastPathSegment();
            if (page == PAGE_GUIDE) buildGuidePage();
            else if (page == PAGE_MAIN) buildMainPage();
            Toast.makeText(this, "配置文件导入成功", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "导入失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void beginUse() {
        if (startPending || autoRunning || detectionRestartScheduled) return;
        JSONObject cfg = ConfigStore.load(this);
        if (!marginsComplete(cfg)) return;
        try {
            cfg.put(ConfigStore.KEY_GUIDE_COMPLETED, true);
            ConfigStore.save(this, cfg);
        } catch (Throwable ignored) {
        }
        // 「开始使用」只进入主设置页，不再自动重启 SystemUI；如修改了设置，由用户在右上角手动重启生效。
        Toast.makeText(this, "已进入设置；修改后可在右上角重启 SystemUI 使其生效", Toast.LENGTH_SHORT).show();
        page = PAGE_MAIN;
        renderPage();
    }

    // ================================================================ 3. 主设置页

    private void buildMainPage() {
        final JSONObject cfg = ConfigStore.load(this);
        LinearLayout content = pageFrame();
        addMainHeader(content);

        // ---- 控制中心与边距
        content.addView(UiKit.sectionLabel(this, "控制中心与边距"));
        LinearLayout marginCard = UiKit.card(this);
        marginInputs.clear();
        marginLockedActionRows.clear();
        final HyperSwitch lockSw = new HyperSwitch(this);
        marginLockSwitch = lockSw;
        lockSw.setChecked(marginLocked);
        lockSw.setOnCheckedChangeListener(checked -> {
            marginLocked = checked;
            applyMarginLock(checked, marginInputs, marginLockedActionRows);
            // 检测进行中即使关掉锁定，也不能放开输入框/两个入口，直到检测结束。
            if (marginDetectRunning) syncMarginDetectUi(ConfigStore.load(this));
        });
        LinearLayout lockRow = UiKit.row(this, null, "锁定边距修改项",
                "防止因误触导致边距修改", lockSw, false);
        marginCard.addView(lockRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        UiKit.addDivider(marginCard, this);
        marginLandscapeFields = new EditText[3];
        marginPortraitFields = new EditText[3];
        addMarginEditors(marginCard, cfg, "横屏", ConfigStore.KEY_LANDSCAPE,
                ConfigStore.KEY_TOP_LANDSCAPE, ConfigStore.KEY_LIST_INSET_LANDSCAPE,
                marginInputs, marginLandscapeFields);
        UiKit.addDivider(marginCard, this);
        addMarginEditors(marginCard, cfg, "竖屏", ConfigStore.KEY_PORTRAIT,
                ConfigStore.KEY_TOP_PORTRAIT, ConfigStore.KEY_LIST_INSET_PORTRAIT,
                marginInputs, marginPortraitFields);

        View manualTrail = makeReplySendButton("运行检测程序");
        LinearLayout manualRow = UiKit.row(this, null, "运行检测程序",
                "在横屏、竖屏各展开一次控制中心，测量六项边距并重启 SystemUI", manualTrail, true);
        manualRow.setOnClickListener(v -> {
            if (marginLocked) return;
            startManualDetect();
        });
        marginCard.addView(manualRow);

        View guideTrail = makeReplySendButton("重新运行引导");
        LinearLayout guideRow = UiKit.row(this, null, "重新运行引导",
                "权限检测 → 获取边距 → 开始使用", guideTrail, true);
        guideRow.setOnClickListener(v -> {
            if (marginLocked) return;
            try {
                JSONObject c = ConfigStore.load(this);
                c.put(ConfigStore.KEY_GUIDE_COMPLETED, false);
                ConfigStore.save(this, c);
            } catch (Throwable ignored) {
            }
            page = PAGE_PERMISSION;
            lsposedActive = false;
            scopeChecked = false;
            renderPage();
            runPermissionChecks();
        });
        marginCard.addView(guideRow);
        marginLockedActionRows.add(manualRow);
        marginLockedActionRows.add(guideRow);
        applyMarginLock(marginLocked, marginInputs, marginLockedActionRows);
        syncMarginDetectUi(cfg);
        content.addView(marginCard);

        // ---- 交互与外观
        content.addView(UiKit.sectionLabel(this, "交互与外观"));
        LinearLayout uiCard = UiKit.card(this);
        addSwitchRow(uiCard, "整个状态栏下滑打开控制中心",
                "开启后，从状态栏任意位置下滑都进入控制中心；关闭后恢复系统原生热区（仅右侧区域）。修改后重启 SystemUI 生效\n"
                        + "原本的通知中心仍然可由控制中心右滑进入。",
                ConfigStore.KEY_CONTROL_CENTER_FULL_STATUSBAR, false);
        addSwitchRow(uiCard, "始终显示折叠通知标题栏", "关闭后折叠分组不显示标题栏，与原生一致",
                ConfigStore.KEY_SHOW_GROUP_HEADER_ALWAYS, false);
        addSwitchRow(uiCard, "长按通知时显示 APP 名称", "长按进入的管理态标题后追加 [APP名]",
                ConfigStore.KEY_SHOW_APP_NAME_ON_LONG_PRESS, false);
        addSwitchRow(uiCard, "未滑到底时，上滑不退出控制中心", "手势开始时列表还能下滑则本次只滚动；已到底部时仍可按原逻辑越界退出",
                ConfigStore.KEY_BOTTOM_EXIT_ONLY_AT_BOTTOM, true);
        addAvatarRow(uiCard, cfg);
        content.addView(uiCard);

        // ---- 回弹预览（与通知界面共用同一个 BounceScrollView；拖动参数实时生效）
        content.addView(UiKit.sectionLabel(this, "回弹预览"));
        LinearLayout previewCard = UiKit.card(this);
        BounceScrollView preview = buildBouncePreviewView(cfg);
        addDragFactorRow(previewCard, cfg, preview);
        TextView previewHint = UiKit.tv(this,
                "在下方预览区上下拖动，到尽头后继续拖动即可体验越界回弹；与通知界面使用同一套弹簧与阻尼，调整上面的系数会立即生效，不必先重启。",
                12f, UiKit.SUB, false);
        previewHint.setLineSpacing(0, 1.2f);
        previewHint.setPadding(0, UiKit.dp(this, 11), 0, UiKit.dp(this, 8));
        previewCard.addView(previewHint);
        previewCard.addView(preview, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 230)));
        previewCard.addView(new View(this), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 10)));
        content.addView(previewCard);

        // ---- 通知样式
        content.addView(UiKit.sectionLabel(this, "通知样式"));
        LinearLayout richCard = UiKit.card(this);
        addMediaStyleRow(richCard, cfg);
        addSwitchRow(richCard, "实验性通知列表",
                "仅验证基础列表渲染。重启 SystemUI 生效；关闭后恢复现有完整列表。",
                ConfigStore.KEY_EXPERIMENTAL_STACK, false);
        addSwitchRow(richCard, "显示通知总数量",
                "开启后在左上角时间右侧显示当前通知条数；关闭后隐藏。修改后重启 SystemUI 生效",
                ConfigStore.KEY_SHOW_NOTIFICATION_COUNT, false);
        for (int i = 0; i < RICH_KEYS.length; i++) {
            // 已实现：按钮(0) / 回复(1) / 进度条(3)。
            // 未实现：图片(2) / Inbox(4) / Messaging(5) 强制关闭、灰色不可点击并标注（未实现）。
            boolean implemented = i == 0 || i == 1 || i == 3;
            addSwitchRow(richCard, RICH_TITLES[i], null, RICH_KEYS[i], true, implemented);
        }
        content.addView(richCard);

        // ---- 触摸测试记录（调试反馈）
        content.addView(UiKit.sectionLabel(this, "触摸测试记录"));
        LinearLayout touchLogCard = UiKit.card(this);
        SharedPreferences uiPrefs = getSharedPreferences("mergeshade_ui", MODE_PRIVATE);
        HyperSwitch touchSw = new HyperSwitch(this);
        touchSw.setChecked(uiPrefs.getBoolean("touch_log_button_visible", false));
        touchSw.setOnCheckedChangeListener(checked -> {
            uiPrefs.edit().putBoolean("touch_log_button_visible", checked).apply();
            sendTouchLogVisibilityBroadcast(checked);
        });
        LinearLayout touchLogRow = UiKit.row(this, null, "启用触摸测试记录",
                "实时生效，不写入 JSON：通知标题旁显示录制按钮（空闲三角形 / 录制中方块），开始/结束均有 Toast；日志保存到 App data 的 files/touch_logs 目录。",
                touchSw, false);
        touchLogCard.addView(touchLogRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(touchLogCard);

        // ---- 配置文件导入 / 导出
        content.addView(UiKit.sectionLabel(this, "配置文件"));
        LinearLayout fileCard = UiKit.card(this);
        TextView importTrail = UiKit.tv(this, "选择", 14f, UiKit.SUB, true);
        LinearLayout importRow = UiKit.row(this, "⇩", "导入配置文件",
                "使用系统文件选择器选择 JSON 文件并导入全部可修改项", importTrail, true);
        importRow.setOnClickListener(v -> pickConfigFile());
        fileCard.addView(importRow);
        TextView exportTrail = UiKit.tv(this, "导出", 14f, UiKit.SUB, true);
        LinearLayout exportRow = UiKit.row(this, "⇧", "导出配置文件",
                "直接保存到 Download 文件夹，文件名 mergeshade_config_时间.json", exportTrail, true);
        exportRow.setOnClickListener(v -> exportConfigToDownload());
        fileCard.addView(exportRow);
        content.addView(fileCard);

        TextView foot = UiKit.tv(this,
                "配置文件：/data/user/0/com.yxtomasz.mergeshade/files/mergeshade_config.json\n"
                        + "触摸测试日志：/data/user/0/com.yxtomasz.mergeshade/files/touch_logs/\n"
                        + "所有可修改项保存在用户配置中；SystemUI 启动时读取一次，修改后重启生效。",
                11.5f, UiKit.SUB, false);
        foot.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = UiKit.dp(this, 16);
        flp.bottomMargin = UiKit.dp(this, 30);
        content.addView(foot, flp);

        installPage(content, "MergeShade 设置", false, true, null);
        ensureLatestAppVersionChecked(false);
    }

    private void addSwitchRow(LinearLayout card, String title, String subtitle, String key,
                              boolean defaultValue) {
        addSwitchRow(card, title, subtitle, key, defaultValue, true, null);
    }

    private void addSwitchRow(LinearLayout card, String title, String subtitle, String key,
                              boolean defaultValue, boolean enabled) {
        addSwitchRow(card, title, subtitle, key, defaultValue, enabled, null);
    }

    private void addSwitchRow(LinearLayout card, String title, String subtitle, String key,
                              boolean defaultValue, boolean enabled,
                              HyperSwitch.OnCheckedChangeListener afterChange) {
        JSONObject cfg = ConfigStore.load(this);
        HyperSwitch sw = new HyperSwitch(this);
        String shownTitle = title;
        if (!enabled) {
            sw.setChecked(false);
            sw.setEnabled(false);
            shownTitle = title + "（未实现）";
        } else {
            sw.setChecked(cfg.optBoolean(key, defaultValue));
            sw.setOnCheckedChangeListener(checked -> {
                try {
                    JSONObject c = ConfigStore.load(this);
                    c.put(key, checked);
                    ConfigStore.save(this, c);
                } catch (Throwable ignored) {
                }
                if (afterChange != null) afterChange.onCheckedChanged(checked);
            });
        }
        LinearLayout row = UiKit.row(this, null, shownTitle, subtitle, sw, false);
        if (!enabled) row.setAlpha(0.45f);
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addDragFactorRow(LinearLayout card, JSONObject cfg, BounceScrollView preview) {
        LinearLayout row = UiKit.vbox(this);
        row.setPadding(0, UiKit.dp(this, 12), 0, UiKit.dp(this, 10));
        LinearLayout head = UiKit.hbox(this);
        TextView title = UiKit.tv(this, "越界拖动阻尼", 15.5f, UiKit.TEXT, true);
        float init = (float) Math.max(0.20, Math.min(0.80,
                cfg.optDouble(ConfigStore.KEY_OVERSCROLL_DRAG_FACTOR,
                        ConfigStore.DEFAULT_OVERSCROLL_DRAG_FACTOR)));
        if (preview != null) preview.setDragFactor(init);
        TextView value = UiKit.tv(this, String.format(java.util.Locale.US, "%.2f", init),
                13f, UiKit.SUB, true);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(value);
        row.addView(head);

        TextView desc = UiKit.tv(this,
                "通知移动 = 手指越界距离 × 系数；系统默认 0.40，越大越跟手、抵抗越小",
                12f, UiKit.SUB, false);
        desc.setPadding(0, UiKit.dp(this, 5), 0, UiKit.dp(this, 8));
        desc.setLineSpacing(0, 1.15f);
        row.addView(desc);

        SeekBar seek = new SeekBar(this);
        seek.setMax(30);
        seek.setPadding(0, 0, 0, UiKit.dp(this, 2));
        seek.setProgress(Math.round((init - 0.20f) / 0.02f));
        tintSeekBar(seek);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float factor = 0.20f + progress * 0.02f;
                value.setText(String.format(java.util.Locale.US, "%.2f", factor));
                if (preview != null) preview.setDragFactor(factor);
                if (!fromUser) return;
                try {
                    JSONObject c = ConfigStore.load(MainActivity.this);
                    c.put(ConfigStore.KEY_OVERSCROLL_DRAG_FACTOR, (double) factor);
                    ConfigStore.save(MainActivity.this, c);
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        row.addView(seek, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 56)));
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void tintSeekBar(SeekBar seek) {
        try {
            // 加粗轨道与滑块、同时把整条滑条的可触控高度提升到 56dp，便于手指点按/拖动。
            int trackH = UiKit.dp(this, 12);
            GradientDrawable bg = UiKit.round(UiKit.SWITCH_OFF, 6f, this);
            GradientDrawable fg = UiKit.round(UiKit.ACCENT, 6f, this);
            LayerDrawable ld = new LayerDrawable(new Drawable[]{ bg, fg });
            ld.setLayerHeight(0, trackH);
            ld.setLayerHeight(1, trackH);
            ld.setLayerGravity(0, Gravity.CENTER_VERTICAL);
            ld.setLayerGravity(1, Gravity.CENTER_VERTICAL);
            seek.setProgressDrawable(ld);
            GradientDrawable thumb = new GradientDrawable();
            thumb.setShape(GradientDrawable.OVAL);
            thumb.setColor(0xFFFFFFFF);
            thumb.setSize(UiKit.dp(this, 26), UiKit.dp(this, 26));
            thumb.setStroke(UiKit.dp(this, 2), UiKit.ACCENT);
            seek.setThumb(thumb);
            seek.setThumbOffset(0);
            seek.setSplitTrack(false);
            seek.setPadding(0, UiKit.dp(this, 12), 0, UiKit.dp(this, 12));
            seek.setMinimumHeight(UiKit.dp(this, 56));
        } catch (Throwable ignored) {
        }
    }

    private void addMediaStyleRow(LinearLayout card, JSONObject cfg) {
        LinearLayout row = UiKit.hbox(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, UiKit.dp(this, 12), 0, UiKit.dp(this, 12));
        TextView title = UiKit.tv(this, "媒体控件样式", 15.5f, UiKit.TEXT, true);
        title.setSingleLine(true);
        row.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        LinearLayout seg = UiKit.hbox(this);
        seg.setBackground(UiKit.round(UiKit.CARD_ELEV, 16f, this));
        seg.setPadding(UiKit.dp(this, 4), UiKit.dp(this, 4), UiKit.dp(this, 4), UiKit.dp(this, 4));
        final int[] modes = {
                ConfigStore.MEDIA_STYLE_MIUI, ConfigStore.MEDIA_STYLE_ANDROID,
                ConfigStore.MEDIA_STYLE_MINIMAL, ConfigStore.MEDIA_STYLE_TEMPLATE,
                ConfigStore.MEDIA_STYLE_NONE };
        final String[] labels = { "小米原生", "安卓原生", "基本功能", "AOSP 2025", "无元素" };
        final int current = ConfigStore.normalizeMediaStyle(
                cfg.optInt(ConfigStore.KEY_MEDIA_CONTROL_STYLE, ConfigStore.MEDIA_STYLE_MINIMAL));
        final TextView[] opts = new TextView[modes.length];
        for (int i = 0; i < modes.length; i++) {
            final int mode = modes[i];
            final int idx = i;
            boolean selected = current == mode;
            TextView o = UiKit.tv(this, labels[i], 12.5f,
                    selected ? 0xFFFFFFFF : UiKit.SUB, selected);
            o.setGravity(Gravity.CENTER);
            o.setSingleLine(true);
            o.setPadding(UiKit.dp(this, 8), UiKit.dp(this, 9), UiKit.dp(this, 8), UiKit.dp(this, 9));
            o.setBackground(selected ? UiKit.round(UiKit.ACCENT, 12f, this) : null);
            o.setOnClickListener(v -> {
                try {
                    JSONObject c = ConfigStore.load(MainActivity.this);
                    c.put(ConfigStore.KEY_MEDIA_CONTROL_STYLE, mode);
                    ConfigStore.save(MainActivity.this, c);
                } catch (Throwable ignored) {
                }
                for (int j = 0; j < modes.length; j++) {
                    boolean sel = j == idx;
                    opts[j].setTextColor(sel ? 0xFFFFFFFF : UiKit.SUB);
                    opts[j].setTypeface(Typeface.create("sans-serif-medium",
                            sel ? Typeface.BOLD : Typeface.NORMAL));
                    opts[j].setBackground(sel ? UiKit.round(UiKit.ACCENT, 12f, MainActivity.this) : null);
                }
            });
            opts[i] = o;
            seg.addView(o, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        row.addView(seg, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void addAvatarRow(LinearLayout card, JSONObject cfg) {
        LinearLayout row = UiKit.vbox(this);
        row.setPadding(0, UiKit.dp(this, 12), 0, UiKit.dp(this, 12));
        TextView title = UiKit.tv(this, "IM 头像显示方式", 15.5f, UiKit.TEXT, true);
        row.addView(title);
        TextView desc = UiKit.tv(this, "适用于带 largeIcon 的 QQ、微信、短信等消息通知；重启后生效",
                12f, UiKit.SUB, false);
        desc.setPadding(0, UiKit.dp(this, 4), 0, UiKit.dp(this, 10));
        row.addView(desc);

        LinearLayout seg = UiKit.hbox(this);
        seg.setBackground(UiKit.round(UiKit.CARD_ELEV, 16f, this));
        seg.setPadding(UiKit.dp(this, 4), UiKit.dp(this, 4), UiKit.dp(this, 4), UiKit.dp(this, 4));
        final int[] modes = { ConfigStore.AVATAR_MODE_NONE, ConfigStore.AVATAR_MODE_ICON, ConfigStore.AVATAR_MODE_RIGHT };
        final String[] labels = { "不显示", "APP图标位置", "右侧" };
        final int current = cfg.optInt(ConfigStore.KEY_AVATAR_DISPLAY_MODE, ConfigStore.AVATAR_MODE_ICON);
        final TextView[] opts = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int mode = modes[i];
            final int idx = i;
            TextView o = UiKit.tv(this, labels[i], 13.5f,
                    current == mode ? 0xFFFFFFFF : UiKit.SUB, current == mode);
            o.setGravity(Gravity.CENTER);
            o.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 9), UiKit.dp(this, 10), UiKit.dp(this, 9));
            o.setBackground(current == mode ? UiKit.round(UiKit.ACCENT, 12f, this) : null);
            o.setOnClickListener(v -> {
                try {
                    JSONObject c = ConfigStore.load(MainActivity.this);
                    c.put(ConfigStore.KEY_AVATAR_DISPLAY_MODE, mode);
                    ConfigStore.save(MainActivity.this, c);
                } catch (Throwable ignored) {
                }
                for (int j = 0; j < 3; j++) {
                    boolean sel = j == idx;
                    opts[j].setTextColor(sel ? 0xFFFFFFFF : UiKit.SUB);
                    opts[j].setTypeface(Typeface.create("sans-serif-medium", sel ? Typeface.BOLD : Typeface.NORMAL));
                    opts[j].setBackground(sel ? UiKit.round(UiKit.ACCENT, 12f, MainActivity.this) : null);
                }
            });
            opts[i] = o;
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            seg.addView(o, olp);
        }
        row.addView(seg, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 主设置页里的回弹预览：直接复用通知界面的 BounceScrollView，只提供演示内容。 */
    private BounceScrollView buildBouncePreviewView(JSONObject cfg) {
        BounceScrollView preview = new BounceScrollView(this);
        preview.setDisallowParentIntercept(true);
        preview.setDragFactor((float) Math.max(0.20, Math.min(0.80,
                cfg.optDouble(ConfigStore.KEY_OVERSCROLL_DRAG_FACTOR,
                        ConfigStore.DEFAULT_OVERSCROLL_DRAG_FACTOR))));
        preview.setBackground(UiKit.round(UiKit.BG, 18f, this));
        preview.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 10),
                UiKit.dp(this, 10), UiKit.dp(this, 10));
        LinearLayout list = UiKit.vbox(this);
        String[] titles = { "微信", "短信", "QQ", "邮件", "日历", "下载" };
        String[] bodies = { "预览通知 · 在尽头继续拖动体验回弹", "预览通知 · 松手查看弹簧回弹动画",
                "预览通知 · 与通知界面使用同一套参数", "预览通知 · 调整阻尼系数会立即生效",
                "预览通知 · 顶部与底部均可越界", "预览通知 · 此区域只用于预览效果" };
        for (int i = 0; i < titles.length; i++) {
            LinearLayout item = UiKit.vbox(this);
            item.setBackground(UiKit.round(UiKit.CARD_ELEV, 16f, this));
            item.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12),
                    UiKit.dp(this, 14), UiKit.dp(this, 12));
            TextView t = UiKit.tv(this, titles[i], 14f, UiKit.TEXT, true);
            item.addView(t, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView b = UiKit.tv(this, bodies[i], 12f, UiKit.SUB, false);
            b.setPadding(0, UiKit.dp(this, 5), 0, 0);
            item.addView(b, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) ilp.topMargin = UiKit.dp(this, 8);
            list.addView(item, ilp);
        }
        preview.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return preview;
    }

    /** 导出当前用户配置到系统 Download 文件夹（MediaStore，无需存储权限或 root）。 */
    private void exportConfigToDownload() {
        try {
            JSONObject cfg = ConfigStore.load(this);
            cfg.remove(ConfigStore.KEY_MODULE_PONG_AT);
            cfg.put("updated_at", System.currentTimeMillis());
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            String name = "mergeshade_config_" + stamp + ".json";
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, "application/json");
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IllegalStateException("无法创建 Download 文件");
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("无法写入 Download 文件");
                out.write(cfg.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.flush();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
            Toast.makeText(this, "已导出到 Download/" + name, Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "导出失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 取消尚未完成的边距检测：清掉配置里的请求标记，并通知 SystemUI 立刻停止等待。
     * 检测请求超时或用户改为手动填值时都要调用，否则这个一直为 true 的标记会在之后某次
     * 展开控制中心时重新启动测量，把用户已经手动设好的边距改掉。
     */
    private void cancelPendingDetectRequest() {
        try {
            JSONObject cfg = ConfigStore.load(this);
            if (cfg.optBoolean(ConfigStore.KEY_DETECT_REQUESTED, false)) {
                cfg.put(ConfigStore.KEY_DETECT_REQUESTED, false);
                ConfigStore.save(this, cfg);
            }
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(ConfigBridge.ACTION_CANCEL_DETECT);
            i.setPackage("com.android.systemui");
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    private void sendSystemUiRestartBroadcast() {
        try {
            Intent i = new Intent(ConfigBridge.ACTION_RESTART_SYSTEMUI);
            i.setPackage("com.android.systemui");
            sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    private void startManualDetect() {
        if (marginDetectRunning || detectionRestartScheduled) return;
        final long detectStartAt = System.currentTimeMillis();
        marginDetectRunning = true;
        marginDetectLandscapeDone = false;
        marginDetectPortraitDone = false;
        try {
            JSONObject cfg = ConfigStore.load(this);
            // 同自动检测：保留旧边距，只写检测请求。
            cfg.put(ConfigStore.KEY_DETECT_REQUESTED, true);
            ConfigStore.save(this, cfg);
            Intent i = new Intent(ConfigBridge.ACTION_DETECT);
            i.setPackage("com.android.systemui");
            sendBroadcast(i);
            Toast.makeText(this, "已开始检测：请在横屏、竖屏各展开一次控制中心", Toast.LENGTH_LONG).show();
            // 未测出的方向清空三格并开始绿色呼吸框，测出后逐方向填入并停止。
            buildMainPage();
            new Thread(() -> {
                boolean ok = false;
                boolean landDone = false;
                boolean portDone = false;
                try {
                    for (int n = 0; n < 600; n++) {
                        Thread.sleep(300);
                        JSONObject c = ConfigStore.load(MainActivity.this);
                        if (!landDone && c.optLong(ConfigStore.KEY_MARGIN_LANDSCAPE_AT, 0L) >= detectStartAt) {
                            landDone = true;
                            runOnUiThread(() -> {
                                marginDetectLandscapeDone = true;
                                syncMarginDetectUi(ConfigStore.load(MainActivity.this));
                                Toast.makeText(MainActivity.this, "横屏边距识别成功", Toast.LENGTH_SHORT).show();
                            });
                        }
                        if (!portDone && c.optLong(ConfigStore.KEY_MARGIN_PORTRAIT_AT, 0L) >= detectStartAt) {
                            portDone = true;
                            runOnUiThread(() -> {
                                marginDetectPortraitDone = true;
                                syncMarginDetectUi(ConfigStore.load(MainActivity.this));
                                Toast.makeText(MainActivity.this, "竖屏边距识别成功", Toast.LENGTH_SHORT).show();
                            });
                        }
                        if (marginsComplete(c) && landDone && portDone) {
                            ok = true;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (ok) {
                    runOnUiThread(() -> {
                        marginDetectRunning = false;
                        detectionRestartScheduled = true;
                        // 应用新边距后重新锁定，和成功提示“边距修改已锁定”一致；下次打开 App 仍默认锁定。
                        marginLocked = true;
                        if (marginLockSwitch != null) marginLockSwitch.setChecked(true);
                        applyMarginLock(true, marginInputs, marginLockedActionRows);
                        syncMarginDetectUi(ConfigStore.load(MainActivity.this));
                        scheduleDetectCompleteRestart(true);
                    });
                } else {
                    // 同自动检测：超时后撤回请求，避免残留的待检测状态之后突然生效。
                    runOnUiThread(() -> {
                        marginDetectRunning = false;
                        cancelPendingDetectRequest();
                        buildMainPage();
                    });
                }
            }, "mergeshade-manual-wait").start();
        } catch (Throwable t) {
            marginDetectRunning = false;
            buildMainPage();
        }
    }

    /**
     * 检测完成后的最后一个 toast 与重启时序：先等 3 秒避开上一条“识别成功”toast，
     * 再显示“检测完成，3s 后重启 SystemUI”；从它真正显示（onShown）起再等 3 秒才重启。
     * 这样不会出现 toast 被前一条挤着排队、显示不到一秒就被重启的情况。
     */
    private void scheduleDetectCompleteRestart(final boolean manual) {
        handler.postDelayed(() -> {
            final Toast t = Toast.makeText(this,
                    "检测完成，3s 后重启 SystemUI", Toast.LENGTH_SHORT);
            if (Build.VERSION.SDK_INT >= 30) {
                t.addCallback(new Toast.Callback() {
                    @Override
                    public void onToastShown() {
                        handler.postDelayed(() -> finishDetectRestart(manual), 3000);
                    }
                });
            }
            t.show();
            if (Build.VERSION.SDK_INT < 30) {
                handler.postDelayed(() -> finishDetectRestart(manual), 3000);
            }
        }, 3000);
    }

    private void finishDetectRestart(boolean manual) {
        // 旋转动画/横竖屏切换期间不要杀 SystemUI：曾在旋转刚开始 0.3 秒时被我们重启，
        // 系统模糊用的截图停留在旋转中间态，表现为模糊背景整体歪斜。等旋转后静置 1.5 秒再重启。
        long now = SystemClock.uptimeMillis();
        if (lastConfigChangeAt != 0 && now - lastConfigChangeAt < 1500L) {
            android.util.Log.i("MergeShade", "defer SystemUI restart: rotation settling, "
                    + (now - lastConfigChangeAt) + "ms since config change");
            handler.postDelayed(() -> finishDetectRestart(manual), 300L);
            return;
        }
        if (manual) {
            // 重启 SystemUI 后用户解锁回到 App 时显示一次成功 toast；SharedPreferences，不写用户 JSON。
            getSharedPreferences("mergeshade_ui", MODE_PRIVATE).edit()
                    .putBoolean("pending_margin_applied_toast", true).commit();
        }
        detectionRestartScheduled = false;
        sendSystemUiRestartBroadcast();
    }

    private void restartSystemUi() {
        sendSystemUiRestartBroadcast();
        Toast.makeText(this, "正在重启 SystemUI…", Toast.LENGTH_SHORT).show();
    }
}

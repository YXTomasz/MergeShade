# app/ — MergeShade 模块工程

MergeShade 唯一的 Gradle 子模块（`com.android.application`），同时包含：

- **LSPosed 模块本体**：注入 SystemUI，在控制中心左侧挂载通知层
- **设置 App**：权限检测、边距引导、全部功能配置与回弹预览

## 配置与产物

- `build.gradle`
  - namespace / applicationId：`com.yxtomasz.mergeshade`
  - minSdk 29 / compileSdk 36 / targetSdk 36
  - versionCode 1 / versionName 0.1.0
  - Java 17
  - 依赖只有编译期 `io.github.libxposed:api:102.0.0` 与 `androidx.annotation:annotation:1.8.2`，运行时不打包 Compose/Miuix
- 构建产物：`build/outputs/apk/debug/app-debug.apk`（`gradle assembleDebug`）
- 安装：`adb install -r app/build/outputs/apk/debug/app-debug.apk`，在 LSPosed 中启用模块并把作用域勾选为 `com.android.systemui`，然后重启 SystemUI

## 子目录

| 路径 | 内容 |
| --- | --- |
| `src/main/AndroidManifest.xml` | 声明入口 `MainActivity`（`configChanges` 包含 orientation/screenSize/screenLayout/smallestScreenSize/keyboardHidden/navigation，旋转不重建）和 ContentProvider `ConfigProvider`（authority `com.yxtomasz.mergeshade.config`） |
| `src/main/java/com/yxtomasz/mergeshade/` | 全部 26 个 Java 类 + 源码包 README；详见该目录 README 与根 README 的文件表 |
| `src/main/res/` | `values/strings.xml` 应用名与模块描述文案；`values/colors.xml`、`mipmap-anydpi-v26/`、`mipmap-xxxhdpi/` 与 `drawable-xxxhdpi/ic_launcher_foreground.png` 为自适应启动图标及栅格 fallback |
| `src/main/resources/META-INF/xposed/` | libxposed 元数据：`java_init.list`、`module.prop`、`scope.list` 与说明 README |

## 源码分层一览

- **Xposed/桥接层**：`MergeShadeModule`、`OverlayController`、`ConfigBridge`、`ConfigProvider`
- **通知数据与配置**：`DataStore`、`ConfigStore`
- **通知层 UI**：`NotificationOverlayView`、`BounceScrollView`、`AvatarView`、`ChevronView`、`ExpandArrowView`、`ReplyIconView`、`PillIconView`、`HistoryIconView`
- **媒体控件 UI**：`MediaGlyphView`（回退图标）、`MediaProgressDrawable`（小米圆角胶囊进度）、`SquigglyProgressDrawable`（AOSP 蛇形进度移植）、`MediaAlbumBackgroundDrawable`（安卓专辑图背景）
- **触摸测试记录**：`TouchTrace`、`TouchRecordIconView`（按钮显示状态走 SharedPreferences + 实时广播，日志写 App data/files/touch_logs）
- **设置 App UI**：`MainActivity`、`UiKit`、`HyperSwitch`、`GradientBlurView`

完整职责、功能说明、配置字段与构建方式见仓库根目录 [README](../README.md)。

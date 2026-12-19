# MergeShade（合并通知栏）

小米平板 **HyperOS 4** 的 LSPosed 模块：在控制中心页面左侧的空白区域，自绘一套通知列表，把「控制中心」和「通知中心」合并到同一页。

- 包名：`com.yxtomasz.mergeshade`
- 作用域：仅 `com.android.systemui`（见 `scope.list`）
- Xposed API：libxposed 102（`io.github.libxposed:api:102.0.0`）
- minSdk 29 / compileSdk 36 / Java 17

## 功能

- 控制中心左侧常驻通知列表：卡片、分组折叠、组合角标、入场动画
- 触摸交互：滚动与越界阻尼回弹（miuix Folme 弹簧）、滑删补位、卡片拖动
- 常驻通知长按菜单：关闭频道通知 / 关闭应用通知 / 更多设置（走系统隐藏 API 真正禁用）
- 标题栏「全部清除」、历史通知入口
- 富样式通知（实验性，可在 App 内逐项开关）：按钮、回复输入、大图、播放控件、进度条、多行（Inbox）、聊天消息（Messaging）
- 位置配置驱动（左/右边距、顶边距，横竖屏分开），App 可一键重启 SystemUI 生效

## 环境要求

- 小米平板 + HyperOS 4（控制中心为 `miui.systemui.plugin` 插件里的 `ControlCenterWindowViewImpl` 布局）
- 已安装 LSPosed（Zygisk），并把本模块作用域勾选 `com.android.systemui` 后重启 SystemUI

## 目录结构

```
MergeShade/
├── build.gradle              根构建脚本：只声明 Android Gradle Plugin 8.10.1
├── settings.gradle           工程设置：rootProject.name = MergeShade，包含 :app
├── gradle.properties         Gradle 属性：JVM 参数、JDK 17 路径、androidx 开关
├── .gitignore                忽略 build/、.gradle/、.idea/、local.properties 等
└── app/                      唯一的 Gradle 模块（LSPosed 模块本体）
    ├── build.gradle          应用配置：包名、SDK 版本、libxposed 编译依赖
    └── src/main/
        ├── AndroidManifest.xml               声明 MainActivity 与 ConfigProvider
        ├── java/com/yxtomasz/mergeshade/     全部 Java 源码（12 个类，见下表）
        ├── res/values/strings.xml            应用名与模块描述文案
        └── resources/META-INF/xposed/        Xposed 模块元数据（入口/属性/作用域）
```

### Java 源码（`app/src/main/java/com/yxtomasz/mergeshade/`）

| 文件 | 说明 |
| --- | --- |
| `MergeShadeModule.java` | Xposed 入口。Hook `MiuiNotificationListener` 拿通知监听器实例，监视插件 ClassLoader，在 `ControlCenterWindowViewImpl.onAttachedToWindow` 时挂载通知层 |
| `OverlayController.java` | 把通知列表挂进控制中心窗口左侧，跟随窗口尺寸更新宽高，定时从 DataStore 刷新数据 |
| `NotificationOverlayView.java` | 核心 UI（最大文件）：卡片渲染、分组折叠、触摸/滚动/拖拽/滑删、长按管理菜单、富样式正文与动作区 |
| `DataStore.java` | 通知数据源：经系统通知监听器读取活跃通知，执行点击/清除/忽略，`fireAction` 触发通知按钮与 RemoteInput 回复 |
| `BounceScrollView.java` | 通知列表滚动容器：越界跟手位移（阻尼饱和映射），松手用 miuix Folme 弹簧动画回弹 |
| `MainActivity.java` | App 设置界面：配置文件初始化、边距检测、折叠标题/应用名开关、7 个富样式实验开关、重启 SystemUI 按钮 |
| `ConfigStore.java` | App 进程内读写 `files/mergeshade_config.json`（版本 2，含边距与全部开关字段） |
| `ConfigProvider.java` | ContentProvider（`com.yxtomasz.mergeshade.config`）：给 SystemUI 进程提供配置读写与边距检测回写通道 |
| `ConfigBridge.java` | SystemUI 进程侧的配置访问封装：启动时读一次配置并固定使用；含「请求边距检测」「重启 SystemUI」广播 action |
| `ChevronView.java` | 分组折叠箭头（自绘，展开时旋转 180°） |
| `HistoryIconView.java` | 标题栏「历史通知」小图标（自绘） |
| `PillIconView.java` | 长按菜单圆片图标：铃铛带斜杠（关闭）、三点（更多设置）、铃铛+六边形（设置） |

### Xposed 元数据（`app/src/main/resources/META-INF/xposed/`）

| 文件 | 说明 |
| --- | --- |
| `java_init.list` | 模块入口类：`com.yxtomasz.mergeshade.MergeShadeModule` |
| `module.prop` | `minApiVersion/targetApiVersion=102`、`staticScope=false`、`exceptionMode=protective` |
| `scope.list` | 作用域：`com.android.systemui` |

## 构建与安装

```bash
# 需要 JDK 17 与 Gradle 8.11.x（本机路径写在 gradle.properties 的 org.gradle.java.home）
gradle assembleDebug

# 产物：app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
# LSPosed 勾选 com.android.systemui 作用域后，重启 SystemUI 生效
```

## 配置文件

路径：`/data/user/0/com.yxtomasz.mergeshade/files/mergeshade_config.json`（由 App 写入、SystemUI 经 ConfigProvider 读取，重启 SystemUI 后生效）。

| 字段 | 含义 |
| --- | --- |
| `right_margin_landscape` / `right_margin_portrait` | 横/竖屏时右侧控制中心卡片的右边距（px） |
| `top_margin_landscape` / `top_margin_portrait` | 横/竖屏时列表顶边距（px） |
| `detect_requested` | App 首启置 true，请求 SystemUI 横竖屏各检测一次边距后自动重启 |
| `show_group_header_always` | 分组标题栏是否常显（false = 仅展开时显示，同原生） |
| `show_app_name_on_long_press` | 长按管理态标题后是否追加 `[APP名]` |
| `rich_buttons` / `rich_reply` / `rich_picture` / `rich_media` / `rich_progress` / `rich_inbox` / `rich_messaging` | 富样式 7 个实验开关（按钮/回复/图片/播放控件/进度条/多行/聊天） |

## 已知问题

- 上下滑动动画逻辑仍有 bug（滚动惯性/回弹过渡），待排查。
- 富样式已实现但尚未用带 `Notification.Action` 的真实通知全面实测（`cmd notification` 发不出带按钮的通知）。

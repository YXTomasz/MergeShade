# MergeShade（合并通知栏）

小米平板 **HyperOS 4** 的 LSPosed 模块：在控制中心页面左侧的空白区域自绘一套通知列表，把「控制中心」和「通知中心」合并到同一页；同时提供一个原生 View 实现的 Miuix 风格设置 App，用于权限检测、边距测量和全部功能配置。

- 包名：`com.yxtomasz.mergeshade`
- 作用域：仅 `com.android.systemui`
- Xposed API：libxposed 102（`io.github.libxposed:api:102.0.0`）
- minSdk 29 / compileSdk 36 / targetSdk 36 / Java 17

## 兼容性

模块依赖小米 SystemUI 的 `MiuiNotificationListener`、HyperOS 控制中心插件 `miui.systemui.plugin` 中的 `ControlCenterWindowViewImpl`，以及 MIUI/HyperOS 的 `MiuiMultiWindowUtils.packageSupportFreeform` 等专有接口，因此仅适用于小米系统。

| 系统 | 状态 |
| --- | --- |
| HyperOS 4（本机小米平板实机验证） | 可用 |
| HyperOS 1–3 | 未测试 |
| MIUI | 慎用（控制中心插件结构不同，可能无法工作） |
| 非小米 / 非 HyperOS 系统 | 不可用 |

App「使用前准备」页会读取 `ro.mi.os.version.*` / `ro.miui.ui.version.*` 和品牌属性显示上述兼容性检测结果。

## 功能

### 控制中心通知层
- 控制中心左侧常驻通知列表：卡片、分组折叠、组合角标、入场动画、标题栏当前时间（HH:mm，按分钟刷新）、可选通知总数、「全部清除」、历史通知入口
- 触摸交互：滚动、越界拖动阻尼与带初速度的弹簧回弹、滑删补位、卡片拖动、长按管理菜单
- 顶部越界下拉/回弹时，列表上方的时间标题栏（时间、可选通知总数、历史通知图标、全部清除）与列表内容一起下移、一起回弹；底部越界不动标题栏
- 长按管理圆片（等宽等距）：
  - 关闭频道通知 / 关闭应用通知（走系统隐藏 API）
  - **小窗打开**：解析通知 contentIntent 目标包，通过 `MiuiMultiWindowUtils.packageSupportFreeform` 判断能力；只有目标确实支持 freeform 时才显示
  - 更多设置
- 点击通知：发送 `contentIntent`；带 `Notification.FLAG_AUTO_CANCEL` 的通知自动从列表清除
- 带按钮通知：真实 `PendingIntent`；点击普通按钮不收起控制中心，应用更新/清除通知后卡片原位刷新
- 回复通知：`RemoteInput` 输入框，真实通知实测可回复；由回复图标展开时自动弹软键盘，长按展开时不自动弹；键盘出现时卡片底边跟随，收起后回到原位置
- 实时进度条：同一通知进度更新原位刷新
- IM 头像消息（带 `largeIcon`）：支持三种显示方式——不显示（普通应用图标）/ APP 图标位置（圆形头像 + 右下角应用小图标）/ 右侧（左侧普通图标、时间下方圆角方形头像）
- 富样式开关现状：
  - 已实现并默认开启：**按钮通知、回复通知、进度条通知**
  - 未实现（App 内标注「（未实现）」、开关强制关闭并灰显不可修改）：图片通知、多行通知（Inbox）、聊天消息（Messaging）
- 底部上滑退出策略（`bottom_exit_only_at_bottom`，默认 true）：手势开始时列表未滑到底时本次不退出，只滚动；已在底部或列表本来就短时才执行原底部越界退出

### 越界回弹
- 通知列表（`BounceScrollView` 普通模式）：拖动位移 = 手指越界距离 × `overscroll_drag_factor`（默认系统原生 `rubberBandFactor = 0.40`，可在 App 调 0.20–0.80）；松手使用临界/近临界二阶弹簧，参数默认来自系统 `overScrollConfig`（damping 0.95 / response 0.35s）
- App 全部页面（权限检测 / 边距引导 / 主设置）复刻 KernelSU 管理器所用 Miuix `overScrollVertical` 物理：
  - 拖动阻尼曲线 `range × (x − x² + x³/3)`，`x = min(|越界距离| / 视口高度, 1)`，单侧最大约视口高度 1/3
  - 松手为临界阻尼弹簧（ζ=1），普通初速周期 0.4s，初速 `> 5000 px/s` 时 0.55s
  - 初速来自手指速度或惯性滚动撞边时的瞬时速度；帧步长限制 1–16ms
- 主设置页提供「回弹预览」：与通知列表同一套 `BounceScrollView` 和可调阻尼系数，拖动滑条立即生效，不必先重启

### HyperOS / Miuix 风格 App
- 原生 View 实现，无 Compose/Miuix 运行时依赖；按 Miuix 源码对齐交互和视觉
- 深色：黑底 + 深灰卡片；浅色：浅灰背景 + 白色卡片；仅控件使用蓝色，状态徽章用绿/黄/红，不出现彩色正文
- 顶部标题栏：
  - 半透明渐变 + 毛玻璃快照模糊：内容滚到标题栏下方时，顶部完整模糊并向下渐变恢复清晰；主题色 scrim 保证标题可读
  - 滚动联动折叠标题：大标题按 `1 − clamp(collapsedFraction × 3, 0, 1)` 淡出，完全消失后顶部居中小标题才以临界阻尼弹簧淡入/上移出现；收起沿同一路径反向返回
- 右上角重启入口：仅显示 Android 自带圆形刷新图标（`ic_popup_sync`），无圆形底色
  - 展开卡片为 Miuix 参考风格：大圆角、加亮描边、阴影、图标 + 标题 + 副标题，无右侧小箭头
  - 整张卡片缩小到 70% 显示；从右上角图标位置缩放、平移、渐显展开，320ms 三次贝塞尔非线性动画；点击外部 / 返回键 / 选项时沿原路径原速反向收起
  - 选项：重启 SystemUI / 重启系统（模块在 SystemUI 进程内处理，无需 App 端 root）
- 权限检测页（开始使用）：
  - 检测 LSPosed 激活、作用域勾选（通过 `ACTION_PING` 让 SystemUI 内模块回写 `module_pong_at` 验证）、HyperOS/MIUI 版本
  - **不再申请或检测 root**；全部检测通过后底部出现「继续」
- 边距引导页：
  - 01 自动检测边距：无需 root，点击后按提示横/竖屏各展开一次控制中心；每识别到一个方向分别弹出「横屏边距识别成功」/「竖屏边距识别成功」Toast；两个方向完成后延迟提示并 3 秒后自动重启 SystemUI
  - 旋转屏幕不会重置当前页面或中断检测（Activity 声明 `configChanges`）
  - 02 导入配置文件：系统文件选择器导入 JSON
  - 03 当前配置并开始使用：六项边距齐全后可点「开始使用」，**只进入主设置页，不再自动重启 SystemUI**
- 主设置页：
  - 六项边距为可编辑数字框，标题直接显示允许范围（按设备短边自适应）：左边距 `1–短边/5`、上边距 `1–短边/2`、列表顶部缩进 `0–短边×3/4`（本机短边 2136px 时为 1–427 / 1–1068 / 0–1602）
  - 失去输入焦点或点击其他位置时自动保存；超出范围自动钳制到最小/最大值；空值或非数字恢复旧值
  - 交互与外观：整个状态栏下滑打开控制中心（默认关闭，开启后接管整条状态栏；关闭时恢复系统原生热区）、折叠标题栏常显（默认关闭）、长按显示 APP 名（默认关闭）、底部上滑退出策略（默认开启）、越界拖动阻尼（12dp 加粗轨道 + 26dp 滑块，56dp 触控高度）、IM 头像显示方式分段选择（默认 APP 图标位置）
  - 通知样式：显示通知总数量（默认关闭；开启后显示时间右侧的数量）、3 个可用开关 + 3 个未实现灰显开关；媒体控件样式四档：小米原生 / 安卓原生 / 基本功能（默认）/ 无元素（标题与四段选项同一排）
  - 配置文件：导入 JSON / 导出 JSON 到系统 Download 文件夹（MediaStore，无需存储权限）
  - 所有可修改项保存在应用私有 `files/mergeshade_config.json`

### 媒体控件通知样式（`media_control_style`）

对带 `MediaStyle` 的通知读取 `MediaSession` 的歌曲/歌手/时长/播放态/专辑图及 `PlaybackState.CustomAction` 图标，播放/暂停、上一首/下一首、拖动跳转通过以 SystemUI 包名构造的 `MediaController.TransportControls` 直接控制会话；媒体通知始终排在通知列表最顶部，并独立于同 APP 的其他通知分组。

| 取值 | 风格 | 表现 |
| --- | --- | --- |
| `0` | 小米原生 | 玻璃卡片：左上专辑封面 + 封面右下 APP 角标，大号粗体歌曲名与歌手；一行五个等宽功能键（两侧 APP 自定义键 + 上一首/播放暂停/下一首），优先加载插件内 MIUI 圆角图标；进度条为「已播放时间—圆角胶囊—总时长」，已播放/未播放用两档浅灰。 |
| `1` | 安卓原生 | 与小米卡片相同的标题区、五按钮布局与小米传输图标；卡片背景为 MediaSession 原图铺满（优先 500×500 级原图，不显示大专辑图），左上角 12dp APP 图标独占一行；进度条为 AOSP `SquigglyProgress` 蛇形波浪 + 进度小圆点，播放时波形流动、暂停/拖动收为直线；文字、进度与自定义图标使用专辑取色派生的浅色强调色。 |
| `2` | 基本功能 | 与普通通知同高的两行卡片，保留标题和正文；不显示时间、进度、封面、播放/上一首/下一首，仅右侧保留 APP 自定义功能键（无底色、40dp 图标、整体左移）。 |
| `3` | 无元素 | 仍显示为普通通知，保留 APP 图标、标题与正文，可点击；不显示任何媒体控件、进度或传输按钮。 |

媒体按钮带按压缩放反馈：播放/暂停切换时旧图标缩小淡出、新图标淡入放大；自定义歌词键会按 APP 资源的成对图标（如 `_open` / 无后缀）即时切换。卡片重建时沿用平滑媒体时钟，避免媒体 APP 延迟快照造成播放位置回跳；用户拖动 seek 会立即重置到所选位置。配置仅在 SystemUI 重启后生效。

### 整个状态栏下滑进入控制中心（`control_center_full_statusbar`）

- 原生 HyperOS 在平板上的 `ControlCenterEventHandlerImpl.getCtrlHotZoneShare()` 返回右侧 25% 热区，只有该区域的状态栏下滑走控制中心事件链，其余区域进入原生通知中心。
- 开启该配置后，Hook 在上述热区计算处临时返回 `1.0`，让从状态栏任意位置开始的下滑都进入原生控制中心跟手事件链；不伪造触摸、不修改右侧原生面板，通知层继续跟随原展开回调。默认关闭，保持系统原生热区；开启后需重启 SystemUI。
- 原生通知中心仍可由控制中心向右滑进入。修改配置后需重启 SystemUI。

### 触摸测试记录（调试 / 反馈）
- 主设置页底部「触摸测试记录」开关控制通知标题旁是否显示录制按钮；**显示状态用 SharedPreferences（`mergeshade_ui`）保存，不写入配置 JSON**。切换时 App 直接广播 `ACTION_TOUCH_LOG_VISIBILITY`，SystemUI 实时显示/隐藏按钮，无需重启
- 开启后「通知」标题右侧出现圆形录制按钮：空闲为向右三角形，录制中为红色方块，点击切换开始/结束；开始与结束都会 Toast
- 日志由 SystemUI 模块缓冲后经 `ConfigProvider.append_touch_log` 写入 App data：
  `/data/user/0/com.yxtomasz.mergeshade/files/touch_logs/touch_yyyyMMdd_HHmmss_SSS.log`
- 记录内容：
  - 每个 `MotionEvent` 的 action、pointerId、raw/x/y 坐标、压力、size、toolType、edge/flags、downTime/eventTime
  - 逐层触摸传导：`OverlayController.interceptManageTouch` → `NotificationOverlayView.dispatchTouchEvent` → 子 View / `RowTouch.onTouch` → `BounceScrollView.onInterceptTouchEvent` → `onTouchEvent` / `handleMove`
  - 关键帧：每次拖动位移 `d`、scrollY、translationY、overTop/overBottom、overAccum、速度、弹簧位置/速度；展开/折叠动画、面板 expansion/appearance、列表缩进对齐事件。连续关键帧 `BSV_MOVE` / `BSV_DRAG` / `BSV_SPRING_FRAME` / `BSV_FLING_FRAME` 统一限流到 **约 15fps（66ms 间隔）**，离散的传导层/函数激活事件仍逐条保留
  - 函数激活点：`ROW_VERTICAL_START`、`BSV_ROW_DOWN`、`BSV_OVER_START`、`BSV_SPRING_BACK`、`GROUP_TOGGLE`、`GROUP_ANIM_END` 等，并附带触摸后的 `BounceScrollView.traceState()` 状态快照
- 日志读取：

```bash
adb shell run-as com.yxtomasz.mergeshade ls -lt files/touch_logs
adb exec-out run-as com.yxtomasz.mergeshade cat files/touch_logs/touch_xxxx.log > touch.log
```

### 边距检测与左侧列表缩进对齐（无需 Root）
App 发起检测后，SystemUI 模块在面板完全展开时测量：

| 项目 | 含义 |
| --- | --- |
| `right_margin_*` | 原生右侧控制中心卡片右边距，同时决定通知层左缘/宽度 |
| `top_margin_*` | 通知列表顶部 Y，使通知标题中心与原生日期文本中心对齐 |
| `list_top_inset_*` | 左侧通知列表顶部额外缩进（px，0 合法）；让第一个顶层通知块顶部对齐右侧原生第一块磁贴顶部 |

列表缩进对齐的规则：
- **右侧原生 `main_panel` 始终不动，代码不再调用 `main_panel.setTranslationY`。** 只写左侧通知列表的 `scrollView.topPadding`；标题栏不受影响。
- 以完全展开态右侧原生第一块磁贴的顶部为基准，仅在右侧 `RecyclerView` 位于顶部且处于 `SCROLL_STATE_IDLE`（不在拖动/顶部回弹）时读数；同一原生顶部连续两次（间隔 260ms）一致才应用。
- 右侧正在滚动或顶部回弹时跳过本次、稍后重试；绝不在瞬时状态计算或写入。
- 每次展开锁定后不再反复调整；应用后若数值变化，自动把新的 `list_top_inset_*` 写回配置。
- 旧配置的 `tile_top_margin_*` 在升级到 v4 时删除并迁移为 `list_top_inset_*=0`，由下次完全展开时自动按右侧原生实测校准；不再用旧值移动右侧。
- 校准成功后把 `list_top_inset_calibrated_*` 置 true；之后只按配置应用（尊重 App 手动编辑），不再在滚动/顶部回弹时读取原生位置。重新运行手动/自动检测会重新校准。

## 项目结构

```
MergeShade/
├── build.gradle              根构建脚本：Android Gradle Plugin 8.10.1
├── settings.gradle           工程设置：rootProject.name = MergeShade，包含 :app
├── gradle.properties         Gradle JVM 参数与 AndroidX 开关
├── .gitignore                忽略 build/、.gradle/、.idea/、local.properties
├── README.md                 项目说明、目录结构、文件职责、配置字段、构建方式
└── app/                      唯一的 Gradle 模块（LSPosed 模块本体 + 设置 App）
    ├── build.gradle          包名、SDK 版本、libxposed 编译依赖
    ├── README.md             app 模块目录与产物说明
    └── src/main/
        ├── AndroidManifest.xml               声明 MainActivity（含 configChanges）与 ConfigProvider
├── java/com/yxtomasz/mergeshade/     全部 Java 源码（26 个类，见下表）与源码包 README
        ├── res/values/strings.xml            应用名与模块描述文案
        └── resources/META-INF/xposed/        Xposed 元数据（入口/属性/作用域/说明）
```

### Java 源码（`app/src/main/java/com/yxtomasz/mergeshade/`）

| 文件 | 说明 |
| --- | --- |
| `MergeShadeModule.java` | Xposed 入口。Hook `MiuiNotificationListener`、监视插件 ClassLoader；在 `ControlCenterWindowViewImpl` 挂载时启动控制层；监听器连接时提前注册 `ACTION_PING`/重启广播接收器，使 SystemUI 重启后无需先展开控制中心即可完成权限探测；Hook `ControlCenterEventHandlerImpl.getCtrlHotZoneShare()` 支持整条状态栏下滑进入控制中心 |
| `OverlayController.java` | 控制中心通知层的挂载、布局跟随、启动配置固定、边距检测与 Toast 时间戳回写、磁贴稳定对齐、管理态外部触摸拦截、重启/探测广播处理 |
| `NotificationOverlayView.java` | 通知层核心 UI（最大文件）：卡片渲染、分组折叠、滚动/拖拽/滑删、长按管理菜单、富样式正文与动作区、回复键盘跟随；左上角 HH:mm 实时时钟与可选数量；四种媒体控件卡片、媒体按钮按压/图标切换动效、平滑媒体时钟、新通知入场与旧行让位动画；标题旁触摸记录按钮、RowTouch 手势日志 |
| `DataStore.java` | 通知数据源：经通知监听器读取活跃通知，点击/清除/忽略，`fireAction` 触发按钮与 RemoteInput 回复；读取 `MediaSession` 元数据/播放态/自定义动作图标，媒体通知置顶，发出播放、切歌与 seek 控制 |
| `BounceScrollView.java` | 滚动 & 越界回弹容器。普通模式：可调线性拖动阻尼 + 自写弹簧（原生 damping/response 参数，可调拖动系数）；Miuix 页面模式：`overScrollVertical` 阻尼曲线、临界阻尼弹簧（0.4s/高初速 0.55s）、初速处理，供 App 各页面使用。手动 RowTouch 转交期间禁止本层 intercept；`traceState()` 供触摸日志快照 |
| `MainActivity.java` | App 三页流程与全部设置：权限检测、非 root 边距引导（逐方向 Toast、自动重启）、可编辑边距框与范围钳制、导入/导出、媒体控件样式四段选择、Miuix 折叠标题与渐变模糊、重启菜单展开/收起动画、深色/浅色切换；触摸测试开关（SharedPreferences + 实时广播，不写 JSON） |
| `UiKit.java` | 原生 Miuix/HyperOS 风格基础：按系统深/浅色配置主题色、dp、圆角/描边 drawable、标题/副标题/卡片/按钮/徽章/配置行/分割线辅助 |
| `HyperSwitch.java` | 自绘胶囊开关（160ms 滑块动画，支持禁用灰显） |
| `GradientBlurView.java` | 顶部渐变模糊层：内容快照缩小、三次横纵盒式模糊、DST_IN 垂直 alpha 遮罩 + 主题 scrim；随滚动/回弹刷新，兼容 minSdk 29 |
| `ConfigStore.java` | App 进程内读写 `files/mergeshade_config.json`（默认值、合并加载、原子写入、未实现富样式强制关闭、`media_control_style` 规范化） |
| `ConfigProvider.java` | ContentProvider（authority `com.yxtomasz.mergeshade.config`）：get_config、set_margins（含方向完成时间戳）、mark_module_pong、append_touch_log（触摸日志写入 App data/files/touch_logs）等 |
| `ConfigBridge.java` | SystemUI 侧配置桥：启动 fetch、保存边距、markPong、appendTouchLog；广播 action：请求检测、重启 SystemUI、重启系统、PING、触摸记录按钮显示状态实时广播 |
| `AvatarView.java` | IM 通知头像自绘/裁剪视图（圆形与圆角方形两种，largeIcon 居中裁剪） |
| `MediaGlyphView.java` | 媒体按钮自绘回退图标（播放三角、暂停双竖条、上一首/下一首）；暂停为两根末端全圆角的胶囊竖条 |
| `MediaProgressDrawable.java` | 小米原生媒体进度条：底轨与已播放段均为圆角胶囊，已播放段末端随 level 保持半圆 |
| `SquigglyProgressDrawable.java` | 安卓原生媒体蛇形进度条，基于 AOSP SystemUI `SquigglyProgress`（Apache-2.0）的 Java 移植：贝塞尔正弦波、播放相位滚动、振幅生长/收束、进度点圆点 |
| `MediaAlbumBackgroundDrawable.java` | 安卓原生媒体卡片背景：专辑封面 center-crop、圆角裁切、可读性渐变 scrim、无图时主色渐变回退 |
| `ChevronView.java` | 分组折叠箭头（展开旋转 180°） |
| `ExpandArrowView.java` | 按钮通知卡片右下角展开 V 箭头 |
| `ReplyIconView.java` | 回复通知卡片右下角回复图标 |
| `PillIconView.java` | 长按管理圆片图标（关闭频道/关闭应用/更多设置等；小窗图标改由 `NotificationOverlayView` 用 GradientDrawable 绘制） |
| `HistoryIconView.java` | 标题栏历史通知图标 |
| `TouchTrace.java` | 触摸测试日志模块：会话文件、MotionEvent 全参数、逐层传导与关键帧事件、后台缓冲写盘（ConfigProvider）、状态快照 `traceState()` 附加 |
| `TouchRecordIconView.java` | 通知标题旁触摸记录按钮图标：空闲向右三角形 / 录制中红色圆角方块 |
| `README.md` | 本源码包的分层与类职责简表 |

### Xposed 元数据（`app/src/main/resources/META-INF/xposed/`）

| 文件 | 说明 |
| --- | --- |
| `java_init.list` | 模块入口类：`com.yxtomasz.mergeshade.MergeShadeModule` |
| `module.prop` | `minApiVersion/targetApiVersion=102`、`staticScope=false`、`exceptionMode=protective` |
| `scope.list` | 作用域：`com.android.systemui` |
| `README.md` | 上述元数据字段说明 |

## 构建与安装

需要 JDK 17、Android SDK 36、Gradle 8.11.x：

```bash
# 可通过 JAVA_HOME 或本机 ~/.gradle/gradle.properties 指定 JDK 17
gradle assembleDebug

# 产物：app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
# LSPosed 中启用模块并把作用域勾选为 com.android.systemui，然后重启 SystemUI
```

首次使用 App 的「使用前准备」页会确认 LSPosed 已激活、作用域已勾选；不需要 Root。检测边距时按提示在横屏、竖屏各展开一次控制中心即可。

## 配置文件

路径：`/data/user/0/com.yxtomasz.mergeshade/files/mergeshade_config.json`（App 写入，SystemUI 启动时经 ConfigProvider 读取并固定；修改后重启 SystemUI 生效）。

| 字段 | 含义 |
| --- | --- |
| `right_margin_landscape` / `right_margin_portrait` | 横/竖屏原生右侧控制中心卡片的右边距（px），同时决定通知层左缘与宽度 |
| `top_margin_landscape` / `top_margin_portrait` | 横/竖屏通知列表顶边距（px），标题中心对齐原生日期中心 |
| `list_top_inset_landscape` / `list_top_inset_portrait` | 横/竖屏左侧通知列表顶部额外缩进（px，0 合法）；只增加左侧 `scrollView.topPadding`，右侧原生磁贴保持原位。旧版 `tile_top_margin_*` 在 v4 迁移时删除并先置 0 |
| `list_top_inset_calibrated_landscape` / `list_top_inset_calibrated_portrait` | 是否已按右侧原生磁贴实测定准；旧配置迁移为 false，下次完全展开自动校准一次并写回；App 手动编辑缩进后也置 true，不再自动覆盖 |
| `overscroll_drag_factor` | 通知列表越界拖动阻尼系数：位移 = 手指越界距离 × 系数；默认 0.40，可调 0.20–0.80，越大越跟手。App 页面回弹使用固定 Miuix 物理，不受此值影响 |
| `avatar_display_mode` | IM 头像显示方式：0 不显示 / 1 APP图标位置 / 2 右侧（时间下方圆角方形头像） |
| `detect_requested` | 请求 SystemUI 检测横竖屏边距；App 发起检测时置 true，两个方向完成后模块清除 |
| `show_group_header_always` | 分组标题栏是否常显（默认 false = 仅展开时显示） |
| `show_app_name_on_long_press` | 长按管理态标题后是否追加 `[APP名]`（默认 false） |
| `bottom_exit_only_at_bottom` | 底部上滑退出策略：true=手势开始时列表未到底则本次不退出（默认）；false=旧逻辑 |
| `control_center_full_statusbar` | 整个状态栏下滑是否进入控制中心：true=接管整条状态栏宽度；false=恢复系统原生热区（默认）。修改后重启 SystemUI 生效 |
| `show_notification_count` | 通知页左上角时间右侧是否显示当前通知总数量：true=显示；false=隐藏（默认）。修改后重启 SystemUI 生效 |
| `guide_completed` | 新手指引完成后为 true，App 启动直接进主设置页 |
| `module_pong_at` | 权限页 PING 时 SystemUI 模块回写的时间戳；用于判断 LSPosed 激活 + 作用域勾选 |
| `margin_landscape_at` / `margin_portrait_at` | 最近一次横屏/竖屏边距识别成功的时间戳；App 用于逐方向 Toast 和完成判断 |
| `rich_buttons` / `rich_reply` / `rich_progress` | 已实现的富样式开关：按钮 / 回复 / 进度条（默认 true） |
| `rich_picture` / `rich_inbox` / `rich_messaging` | 未实现样式：图片 / Inbox / Messaging；`ConfigStore.load` 强制 false，App 开关灰显不可改并标注（未实现） |
| `media_control_style` | 媒体控件通知样式：0=小米原生、1=安卓原生、2=基本功能（默认）、3=无元素；缺失或非法值归 2，修改后重启 SystemUI 生效。旧的 `rich_media` 不再作为开关使用并被强制关闭 |
| **不写入 JSON：触摸记录按钮显示状态** | App `SharedPreferences("mergeshade_ui").getBoolean("touch_log_button_visible", false)`；切换后发 `ACTION_TOUCH_LOG_VISIBILITY` 实时生效；读取旧配置时会清理遗留的 `touch_log_enabled` 键 |
| `version` / `app_started` / `app_started_at` / `updated_at` | 配置版本、首次启动标记与时间戳（内部字段） |

**配置约定**：任何用户可改的选项/边距都必须写入上述用户配置文件（`ConfigStore`），App UI 只改 JSON；SystemUI 启动时经 `ConfigProvider`/`ConfigBridge` 读取一次并固定使用，修改后重启 SystemUI 生效（页面回弹预览/滑条为即时体验，其余重启生效）。新增选项要同步 `ConfigStore.defaults()/load()`、App 界面、`OverlayController` 启动读取及本 README 字段表。

## 参考与致谢
- 页面越界回弹与折叠标题行为参考 [compose-miuix-ui/miuix](https://github.com/compose-miuix-ui/miuix) 的 `Overscroll.kt`、`SpringUtils.kt`、`TopAppBar.kt`（Apache-2.0），本项目用 Java 原生 View 重写，不引入 Compose/Miuix 运行时依赖。
- 顶部重启入口和展开卡片使用 Android 框架自带 `android.R.drawable.ic_popup_sync`、`android.R.drawable.ic_lock_power_off` 图标与原生视图绘制。

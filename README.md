
# MergeShade（合并通知栏）

> **重要提示：** 当前版本仅支持高级材质的柔光玻璃效果，如果设备不支持或者不喜欢柔光玻璃请勿使用，其他材质正在加紧适配中。

小米平板 **HyperOS 4** 的 LSPosed 模块：在控制中心页面左侧的空白区域承载一套通知列表，把「控制中心」和「通知中心」合并到同一页。当前版本 **2.0.0**（versionCode `26123001`）。

2.0.0 起，通知列表层迁移到按原生通知堆栈逻辑重建的新架构：列表容器、分组与标题栏仍由模块本地承载，但间距、排序、裁剪、分组展开/收起、触摸归属与动画按原生结构移植；通知卡片主体与长按模态使用系统原生模板与原生过渡的逻辑复刻。旧版自绘通知列表已弃用。


- 作用域：`com.android.systemui`（通知列表）；`android`（系统框架，仅“停用系统通知收纳”功能需要）
- Xposed API：libxposed 102（`io.github.libxposed:api:102.0.0`）
- minSdk 29 / compileSdk 36 / targetSdk 36 / Java 17

## 兼容性

模块依赖小米 SystemUI 的 `MiuiNotificationListener`、HyperOS 控制中心插件 `miui.systemui.plugin` 中的 `ControlCenterWindowViewImpl`，以及 MIUI/HyperOS 的 `MiuiMultiWindowUtils.packageSupportFreeform` 等专有接口，因此仅适用于小米HyperOS系统。


## 柔光玻璃

当前版本的通知卡片与长按管理界面使用小米高级材质中的**柔光玻璃**：玻璃底色、模糊与高光由系统材质能力提供，会随卡片状态和下方内容变化，不是模块自绘的纯色背景。

- **支持范围**：当前仅适配高级材质中的柔光玻璃，覆盖普通通知卡片、折叠分组与展开子项、长按管理界面，以及通知标题栏右侧的部分玻璃按钮。
- **设备要求**：设备需支持小米高级材质柔光玻璃。若设备不支持，请勿使用当前版本；其他材质正在加紧适配中。
- **表现说明**：卡片展开、分组收起、通知删除和进入长按管理界面时，玻璃会随卡片尺寸、位置与状态更新；其他系统材质下的最终效果以系统实际支持为准。


## 样例
以下截图为早期版本示意，界面细节以当前 2.0.0 版本为准。
<img width="400" alt="Screenshot_2026-12-20-16-06-31-145_com miui home" src="https://github.com/user-attachments/assets/51a50858-c82d-476c-8ba2-8b986f74ff5e" />
  <br>
  <sub>基本界面</sub>
</p>

<img width="400" alt="Screenshot_2026-12-20-16-08-06-718_com miui home" src="https://github.com/user-attachments/assets/779a1686-e660-4080-8b06-7ddd960e88dd" />
  <br>
  <sub>顶部调用控制中心自带的渐变模糊</sub>
</p>

<img width="400" alt="Screenshot_2026-12-20-16-07-21-257_com android s" src="https://github.com/user-attachments/assets/eb2721b6-0143-45fa-8801-22eaf25987b6" />
  <br>
  <sub>特殊可交互通知：Shizuku ADB配对</sub>
</p>

<img width="400" alt="Screenshot_2026-12-20-16-07-50-418_com miui home" src="https://github.com/user-attachments/assets/314522cf-b135-4b93-b414-05c235db0664" />
  <br>
  <sub>多按钮的可交互通知</sub>
</p>

- 放心，竖屏也是能用的！
  
<img width="400"  alt="714f65df09110cfcec3a3fd0f630110b_720" src="https://github.com/user-attachments/assets/0cbb49af-e560-463e-8fe1-5170441be19d" />


## 功能

### 控制中心通知层
- 控制中心左侧常驻通知列表：分组折叠、组数量角标、多行折叠预览、入场动画、标题栏当前时间、可选通知总数、「全部清除」、历史通知入口；锁屏时隐藏，解锁后按原生面板状态恢复
- 2.0 通知列表层：按原生通知堆栈逻辑移植间距、排序、裁剪、分组、触摸与动画；按原生资源取间距，并按系统通知排序规则排列（置尾、系统警告/focus、rank；不再强制媒体或常驻置顶）；内容/结构/材质分开刷新，按通知标识对应，进度原位刷新，分组动画不被内容更新打断
- 通知卡片主体已接入系统原生模板与原生高度/展开/收起过渡：普通文字、BigText、普通按钮、进度条、Inbox、Messaging、IM 头像、BigPicture 大图、RemoteInput 回复；媒体另有 AOSP 2025 原生模板
- 面板展开时大时间从状态栏位置跟随下拉并放大，顶部控制项与通知列表依次出现；下拉越界时列表与标题跟随原生拉伸并回弹；标题栏日期/星期已移除，大时间数字底部对齐
- 长按管理态已迁入独立模态窗口：原生风格的模态层、高度/位移/淡出/弹簧节奏；原生菜单（禁用应用通知 / 禁用频道通知 / 小窗打开 / 更多设置）与确认弹窗
- 长按管理态底部短横线：下拉按距离/速度阈值进入小窗，未达阈值回弹、上拖取消；可继续按住拖动，模态直接形变为小窗（约 300ms）、居中、末段小窗可随手指移动
- 触摸交互：滚动、越界拖动阻尼与带初速度的弹簧回弹、滑删补位、卡片拖动、长按管理菜单；空区点击、顶部带、左侧扩展带和横向切页按原生归属规则处理；短快滑按原生 60% 宽度或轻甩速度判定，不可清除通知有原生 0.3× 宽度阻力并回弹，长按时间对齐原生 1.5× timeout
- 顶部越界下拉/回弹时，列表上方的时间标题栏（时间、可选通知总数、历史通知图标、全部清除）与列表内容一起下移、一起回弹；底部越界不动标题栏
- 长按管理圆片（等宽等距）：
  - 禁用频道通知 / 禁用应用通知（确认弹窗，走系统隐藏 API）
  - **小窗打开**：解析通知 contentIntent 目标包，通过 `MiuiMultiWindowUtils.packageSupportFreeform` 判断能力；只有目标确实支持自由窗口时才显示
  - 更多设置
- 点击通知：发送 `contentIntent`；带 `Notification.FLAG_AUTO_CANCEL` 的通知自动从列表清除
- 带按钮通知：真实 `PendingIntent`；点击普通按钮不收起控制中心，应用更新/清除通知后卡片原位刷新
- 回复通知：列表与模态使用原生模板，列表卡片右侧有原生“回复”按钮（点击进入回复并自动弹键盘）；`RemoteInput` 输入框仍沿用现有 `miui_remote_input` 实现，真实通知实测可回复；键盘出现时卡片底边跟随，收起后回到原位置（完整原生 RemoteInput 生命周期未搬）
- 回复发送后，标准 classic 模板同布局更新会原地 reapply 成结果通知卡，不再移除旧卡再添加新卡（其它模板/布局变化仍回退重建）
- 实时进度条：同一通知进度更新原位刷新，不整表重建
- 分组展开/收起使用按索引变化的弹簧：子卡从第一张背后依次浮现，结束回到铺满宽度；组后列表跟随同一条高度弹簧；子项裁剪、显示数量限制、分隔线、子项背景与内容交叉淡化向原生对齐；折叠组预览支持多行摘要文本与数量角标，数量角标位于组 APP 图标右上角，展开时随图标消失
- IM 头像消息（带 `largeIcon`）：迁移后恢复三种显示方式——不显示（普通应用图标）/ APP 图标位置（圆形头像 + 右下角应用小图标）/ 右侧（左侧普通图标、时间下方圆角方形头像）
- 富样式已全部实现并固定启用：按钮 / 回复 / 进度条 / 大图 / Inbox / Messaging，App 不再提供单独开关。

### 越界回弹
- 通知列表（`BounceScrollView` 普通模式）：拖动位移 = 手指越界距离 × `overscroll_drag_factor`（默认系统原生 `rubberBandFactor = 0.40`，可在 App 调 0.20–0.80）；松手使用临界/近临界二阶弹簧，参数默认来自系统 `overScrollConfig`（damping 0.95 / response 0.35s）
- App 全部页面（权限检测 / 主设置）复刻 KernelSU 管理器所用 Miuix `overScrollVertical` 物理：
  - 拖动阻尼曲线 `range × (x − x² + x³/3)`，`x = min(|越界距离| / 视口高度, 1)`，单侧最大约视口高度 1/3
  - 松手为临界阻尼弹簧（ζ=1），普通初速周期 0.4s，初速 `> 5000 px/s` 时 0.55s
  - 初速来自手指速度或惯性滚动撞边时的瞬时速度；帧步长限制 1–16ms
- 主设置页提供「回弹预览」：与通知列表同一套 `BounceScrollView` 和可调阻尼系数，拖动滑条立即生效，不必先重启

### 通知层位置（不再提供边距设置）
- 通知层左缘直接读取右侧原生控制中心卡片列的实际右边距；标题与列表顶部按原生标题高度和间距计算，不再保存或检测左右、顶部边距，也不提供手动边距输入。
- App 不再包含边距引导、边距检测程序和边距锁定开关；旧配置里的 `right_margin_*`、`top_margin_*`、`list_top_inset_*`、`detect_requested`、`margin_*_at` 等字段会在加载或导入时自动清理。

### 媒体控件通知样式（`media_control_style`）

对带 `MediaStyle` 的通知读取 `MediaSession` 的歌曲/歌手/时长/播放态/专辑图及 `PlaybackState.CustomAction` 图标，播放/暂停、上一首/下一首、拖动跳转通过以 SystemUI 包名构造的 `MediaController.TransportControls` 直接控制会话；媒体通知独立于同 APP 的其他通知分组，其排序同样遵循系统 ranking，不再强制置顶。

| 风格 | 表现 |
| --- | --- |
| 小米原生 | 玻璃卡片：左上专辑封面 + 封面右下 APP 角标，大号粗体歌曲名与歌手；一行五个等宽功能键（两侧 APP 自定义键 + 上一首/播放暂停/下一首），优先加载插件内 MIUI 圆角图标；进度条为「已播放时间—圆角胶囊—总时长」，已播放/未播放用两档浅灰。 |
| 基本功能 | 与普通通知同高的两行卡片，保留标题和正文；不显示时间、进度、封面、播放/上一首/下一首，仅右侧保留 APP 自定义功能键（无底色、40dp 图标、整体左移）。 |
| AOSP 2025 | 使用系统 2025 媒体通知模板（`MediaNotificationView`）的折叠/展开布局，保留原生媒体图标、按钮与进度；`media_control_style=4`。 |


### 整个状态栏下滑进入控制中心（`control_center_full_statusbar`）

- 原生 HyperOS 在平板上的 `ControlCenterEventHandlerImpl.getCtrlHotZoneShare()` 返回右侧 25% 热区，只有该区域的状态栏下滑走控制中心事件链，其余区域进入原生通知中心。
- 开启该配置后，除扩展状态栏热区外，状态栏手势（`source=status_bar`）会直接进入控制中心插件自己的展开入口；这样即使存在悬浮通知，也不会被原生 `isPanelEnabled` 的 HUN 门控挡回通知中心。
- 状态栏手势被接管后，第一次向下移动超过 touch slop 时会调用原生 `HeadsUpManager.unpinAll()` 收起悬浮通知；单纯点按状态栏不会收起；HUN 卡片主体的点按、横滑和自身下拉仍保持原生行为。
- 该入口仅在配置开启、设备已解锁且屏幕交互时生效；默认关闭，保持系统原生热区。关闭后状态栏行为恢复原生分流，开启/修改后需重启 SystemUI。
- 以防万一，原生通知中心仍可由控制中心向右滑进入。

### 触摸测试记录（调试 / 反馈）
- 主设置页底部「触摸测试记录」开关控制通知标题旁是否显示录制按钮；**显示状态用 SharedPreferences（`mergeshade_ui`）保存，不写入配置 JSON**。切换时 App 直接广播 `ACTION_TOUCH_LOG_VISIBILITY`，SystemUI 实时显示/隐藏按钮，无需重启
- 开启后通知标题栏右侧操作组出现圆形录制按钮（顺序：通知个数 → 录制 → 历史通知 → 全部清除）：空闲为向右三角形，录制中为红色方块，点击切换开始/结束；开始与结束都会 Toast
- 日志由 SystemUI 模块缓冲后经 `ConfigProvider.append_touch_log` 写入 App data：
  `/data/user/0/com.yxtomasz.mergeshade/files/touch_logs/touch_yyyyMMdd_HHmmss_SSS.log`
- 记录内容：
  - 每个 `MotionEvent` 的 action、pointerId、raw/x/y 坐标、压力、size、toolType、edge/flags、downTime/eventTime
  - 逐层触摸传导：`OverlayController.interceptManageTouch` → `NotificationOverlayView.dispatchTouchEvent` → 子 View / `TreeRow.onInterceptTouchEvent`/`onTouchEvent` → `BounceScrollView.onInterceptTouchEvent` → `onTouchEvent` / `handleMove`
  - 关键帧：每次拖动位移 `d`、scrollY、translationY、overTop/overBottom、overAccum、速度、弹簧位置/速度；展开/折叠动画、面板 expansion/appearance、列表缩进对齐事件。连续关键帧 `BSV_MOVE` / `BSV_DRAG` / `BSV_SPRING_FRAME` / `BSV_FLING_FRAME` 统一限流到 **约 15fps（66ms 间隔）**，离散的传导层/函数激活事件仍逐条保留
  - 函数激活点：`ROW_VERTICAL_START`、`BSV_ROW_DOWN`、`BSV_OVER_START`、`BSV_SPRING_BACK`、`GROUP_TOGGLE`、`GROUP_ANIM_END` 等，并附带触摸后的 `BounceScrollView.traceState()` 状态快照
- 日志读取：

```bash
adb shell run-as com.yxtomasz.mergeshade ls -lt files/touch_logs
adb exec-out run-as com.yxtomasz.mergeshade cat files/touch_logs/touch_xxxx.log > touch.log
```


### 配置文件
- 所有可修改项保存在应用私有 `files/mergeshade_config.json`，可导入/导出

### 大饼
- 小米焦点通知（不一定做）
- 不重要通知与其他（过时）通知的适配

## 项目结构

```
MergeShade/
├── build.gradle              根构建脚本：Android Gradle Plugin 8.10.1
├── settings.gradle           工程设置：rootProject.name = MergeShade，包含 :app
├── gradle.properties         Gradle JVM 参数与 AndroidX 开关
├── .gitignore                忽略 build/、.gradle/、.idea/、local.properties
├── README.md                 项目说明、目录结构、文件职责、配置字段、构建方式
├── CHANGELOG.md              更新日志
└── app/                      唯一的 Gradle 模块（LSPosed 模块本体 + 设置 App）
    ├── build.gradle          包名、SDK 版本、versionCode/versionName、libxposed 编译依赖
    ├── libs/hidden_transition_stubs.jar   编译期隐藏过渡 API 存根
    ├── README.md             app 模块目录与产物说明
    └── src/main/
        ├── AndroidManifest.xml             声明 MainActivity（含 configChanges）与 ConfigProvider
        ├── java/com/yxtomasz/mergeshade/   全部 Java 源码（95 个类）与源码包 README
        ├── res/drawable/ic_notification_reply_send.xml   蓝色发送箭头
        ├── res/drawable-xxxhdpi/ic_launcher_foreground.png
        ├── res/mipmap-anydpi-v26/、mipmap-xxxhdpi/       自适应与栅格启动图标
        ├── res/values/colors.xml、ids.xml、strings.xml   资源 ID 与文案
        └── resources/META-INF/xposed/       Xposed 元数据（入口/属性/作用域/说明）
```

### Java 源码（`app/src/main/java/com/yxtomasz/mergeshade/`）

| 文件 | 说明 |
| --- | --- |
| `MergeShadeModule.java` | Xposed 入口。Hook `MiuiNotificationListener`、监视插件 ClassLoader；在 `ControlCenterWindowViewImpl` 挂载时启动控制层；监听器连接时提前注册 `ACTION_PING`/重启广播接收器；Hook `getCtrlHotZoneShare()` 与 `StatusBarControlCenterEntry` 支持整条状态栏下滑进入控制中心并处理 HUN；在 `system_server` Hook 通知分组判定，配合“停用系统通知收纳” |
| `OverlayController.java` | 控制中心通知层的挂载、布局跟随（动态读取原生卡片列位置）、启动配置固定、面板宽度缓存、管理态外部触摸拦截、重启/探测广播处理 |
| `NotificationOverlayView.java` | 通知层核心 UI（最大文件）：模块本地列表容器/分组折叠/滚动/拖拽/滑删 + 原生模板卡片与过渡、长按管理模态、富样式正文与动作区、回复键盘跟随；大时间跟随展开、顶部操作组、组数量角标；三种媒体控件样式、媒体按钮动效、平滑媒体时钟、新通知入场与旧行让位动画；右侧操作组触摸记录按钮 |
| `DataStore.java` | 通知数据源：经通知监听器读取活跃通知，点击/清除/忽略，`fireAction` 触发按钮与 RemoteInput 回复；读取 `MediaSession` 元数据/播放态/自定义动作图标，按系统通知排序规则排列（媒体不再强制置顶），发出播放、切歌与 seek 控制 |
| `BounceScrollView.java` | 滚动 & 越界回弹容器。普通模式：可调线性拖动阻尼 + 自写弹簧（原生 damping/response 参数，可调拖动系数）；Miuix 页面模式：`overScrollVertical` 阻尼曲线、临界阻尼弹簧（0.4s/高初速 0.55s）、初速处理，供 App 各页面使用。TreeRow 手动纵向拖动转交期间禁止本层 intercept；`traceState()` 供触摸日志快照 |
| `MainActivity.java` | App 流程与全部设置：首次权限检测 → 主设置页，导入/导出、三种媒体控件样式、Miuix 折叠标题与渐变模糊、重启菜单动画、深色/浅色切换；触摸测试开关（会话内、不写 JSON）；已移除边距/引导重启/失效开关 |
| `UiKit.java` | 原生 Miuix/HyperOS 风格基础：按系统深/浅色配置主题色、dp、圆角/描边 drawable、标题/副标题/卡片/按钮/徽章/配置行/分割线辅助 |
| `HyperSwitch.java` | 自绘胶囊开关（160ms 滑块动画，支持禁用灰显） |
| `GradientBlurView.java` | 顶部渐变模糊层：内容快照缩小、三次横纵盒式模糊、DST_IN 垂直 alpha 遮罩 + 主题 scrim；随滚动/回弹刷新，兼容 minSdk 29 |
| `ConfigStore.java` | App 进程内读写 `files/mergeshade_config.json`（默认值、合并加载、原子写入、旧键清理、`media_control_style` 规范化；配置版本 6） |
| `ConfigProvider.java` | ContentProvider（authority `com.yxtomasz.mergeshade.config`）：get_config、mark_module_pong、append_touch_log（触摸日志写入 App data/files/touch_logs）等 |
| `ConfigBridge.java` | SystemUI 侧配置桥：启动 fetch、markPong、appendTouchLog；广播 action：重启 SystemUI、重启系统、PING、触摸记录按钮显示状态实时广播 |
| `AvatarView.java` | IM 通知头像自绘/裁剪视图（圆形与圆角方形两种，largeIcon 居中裁剪） |
| `MediaGlyphView.java` | 媒体按钮自绘回退图标（播放三角、暂停双竖条、上一首/下一首）；暂停为两根末端全圆角的胶囊竖条 |
| `MediaProgressDrawable.java` | 小米原生媒体进度条：底轨与已播放段均为圆角胶囊，已播放段末端随 level 保持半圆 |
| `ChevronView.java` | 分组折叠箭头（展开旋转 180°） |
| `ExpandArrowView.java` | 按钮通知卡片右下角展开 V 箭头 |
| `ReplyIconView.java` | 回复通知卡片右下角回复图标 |
| `PillIconView.java` | 长按管理圆片图标（关闭频道/关闭应用/更多设置等；小窗图标改由 `NotificationOverlayView` 用 GradientDrawable 绘制） |
| `HistoryIconView.java` | 标题栏历史通知图标 |
| `TouchTrace.java` | 触摸测试日志模块：会话文件、MotionEvent 全参数、逐层传导与关键帧事件、后台缓冲写盘（ConfigProvider）、状态快照 `traceState()` 附加 |
| `TouchRecordIconView.java` | 通知标题栏右侧操作组的触摸记录按钮图标：空闲向右三角形 / 录制中红色圆角方块 |
| `HeaderClipTrigger.java` | 把通知列表顶部滚动门控交给原生 `ShadeHeaderClipController` 的 clipAnimator，驱动顶部渐变裁剪 |
| `ControlCenterWindowTouchBridge.java` | 把空区/标题栏横向手势回放给控制中心窗口自己的触摸层级，不再直接调用切换控制器 |
| `VersionCheck.java` | App 侧 GitHub Release 最新版本检查（解析 tag/versionCode/html_url） |
| `CappedFrameLayout.java` | 给原生通知模板子视图做 AT_MOST 限高的容器 |
| `CrossFadeHelperPort.java` | 原生淡入淡出过渡辅助 |
| `ImageTransformState.java` | 图标/图片的过渡状态（几何、裁剪、透明度） |
| `ActionListTransformState.java` | 动作按钮列表的过渡状态 |
| `ProgressTransformState.java` | 进度条的过渡状态 |
| `TextViewTransformState.java` | 文本视图过渡状态（字号、行数、省略号、内容宽高） |
| `TransformState.java` | 原生通知视图变换状态基类（几何/透明度/裁剪/复用） |
| `TransformStatePool.java` | TransformState 对象池 |
| `TransformableViewLite.java` | 可变换视图轻量接口 |
| `ViewClippingUtilPort.java` | 过渡期间父容器裁剪处理 |
| `ViewTransformationHelperLite.java` | 视图变换登记与驱动辅助 |
| `MessagingImageTransformState.java` | Messaging 头像/图片的过渡状态 |
| `MessagingLayoutTransformState.java` | Messaging 布局（气泡、头像）的过渡状态 |
| `MessagingMeasure.java` | Messaging 模板高度测量约束（折叠/展开） |
| `MessagingPropertyAnimatorPort.java` | Messaging 属性动画端口 |
| `MiuiClassicTemplateFactory.java` | 构建 MIUI Classic 原生模板与 framework 2025 media 模板 |
| `MiuixSpringEase.java` | Miuix 页面越界回弹弹簧/缓动数学 |
| `ModalContentView.java` | 原生 NotificationContentView 等价的内容容器（contracted/expanded 切换） |
| `ModalNotificationRow.java` | 原生 ExpandableNotificationRow 等价的模态行容器（高度/展开/过渡/菜单/小窗） |
| `ModalWindowViewPort.java` | 长按模态的独立窗口/宿主：入场退场、菜单、旋转、小窗形变 |
| `NativeCardFactory.java` | 原生卡片入口：按通知类型创建默认/大型卡片 |
| `NativeViewWrapperLite.java` | 原生通知模板视图包装：背景、文本、图标、动作、进度、裁剪等 |
| `NoAnimationRemoteTransition.java` | 无动画的远程过渡占位，用于小窗形变衔接 |
| `MiniWindowDragController.java` | 短横线拖动 → 拉伸 → 小窗的触摸控制器 |
| `MiniWindowRowTouchHelperPort.java` | 下拉进小窗的原生阈值/位移/速度判断移植 |
| `README.md` | 本源码包的分层与类职责简表 |

### 2.0.0 新增的列表 / 动画 / 触摸移植层（主要类）

- **列表模型与栈状态**：`StackEntryModel`、`StackScrollAlgorithmPort`、`StackViewStatePort`、`ExpandableViewStatePort`、`StackAmbientStatePort`、`StackNodePort`、`StackStateAnimatorPort`、`AnimationEventPort`、`AnimationFilterPort`、`AnimationPropertiesPort`、`RefreshDispatchGate`、`NativeListBridge`
- **列表宿主与分组**：`NotificationStackHostPort`、`NotificationChildrenContainerPort`、`GroupExpansionManagerPort`、`GroupClipPort`、`GroupLimitPort`、`GroupContentFadePort`、`GroupPreviewMotionPort`、`PanelRowMotionPort`、`CollectedNotificationPreview`、`NativeSpecialNodePort`
- **触摸与滑删**：`NotificationStackTouchPort`、`NotificationStackTouchRouter`、`NotificationPanelHandoffPort`、`NotificationSwipeHelperPort`、`NotificationRowClickPort`、`NotificationRowTouchOrderPort`
- **行、内容与材质**：`ListNotificationRow`、`NotificationContentViewPort`、`NativeRowBackgroundPort`、`NativeRowStatePort`、`MiGlassCardPort`、`CustomViewNotificationContent`、`MinimalMediaContentView`、`ListMetrics`
- **控制中心交接**：`ControlCenterExpandHandoff`、`ControlCenterWindowTouchBridge`、`StatusBarControlCenterEntry`
- **系统通知收纳**：`SystemNotificationCollectionPolicy`
- **测试**：`app/src/test/java/com/yxtomasz/mergeshade/` 下 25 个测试类，覆盖栈状态、裁剪、分组、触摸、滑删、刷新、控制中心入口等纯 Java 逻辑

### Xposed 元数据（`app/src/main/resources/META-INF/xposed/`）

| 文件 | 说明 |
| --- | --- |
| `java_init.list` | 模块入口类：`com.yxtomasz.mergeshade.MergeShadeModule` |
| `module.prop` | `minApiVersion/targetApiVersion=102`、`staticScope=false`、`exceptionMode=protective` |
| `scope.list` | 作用域：`com.android.systemui`、`android`（系统框架，供“停用系统通知收纳”使用） |
| `README.md` | 上述元数据字段说明 |

## 构建与安装

需要 JDK 17、Android SDK 36、Gradle 8.11.x：

```bash
# 可通过 JAVA_HOME 或本机 ~/.gradle/gradle.properties 指定 JDK 17
gradle assembleDebug

# 产物：app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
# LSPosed 中启用模块并勾选 com.android.systemui；如需“停用系统通知收纳”，同时勾选 android（系统框架）
# 修改作用域后按 LSPosed 提示重启设备
```

首次使用 App 的「使用前准备」页会确认 LSPosed 已激活、作用域已勾选.

## 配置文件

路径：`/data/user/0/com.yxtomasz.mergeshade/files/mergeshade_config.json`（App 写入，SystemUI 启动时经 ConfigProvider 读取并固定；修改后重启 SystemUI 生效）。

| 字段 | 含义 |
| --- | --- |
| `overscroll_drag_factor` | 通知列表越界拖动阻尼系数：位移 = 手指越界距离 × 系数；默认 0.40，可调 0.20–0.80，越大越跟手。App 页面回弹使用固定 Miuix 物理，不受此值影响 |
| `avatar_display_mode` | IM 头像显示方式：0 不显示 / 1 APP图标位置 / 2 右侧（时间下方圆角方形头像） |
| `control_center_full_statusbar` | 整个状态栏下滑是否进入控制中心：true=接管整条状态栏宽度；false=恢复系统原生热区（默认）。修改后重启 SystemUI 生效 |
| `show_notification_count` | 通知页左上角时间右侧是否显示当前通知总数量：true=显示；false=隐藏（默认）。修改后重启 SystemUI 生效 |
| `guide_completed` | 新手指引完成后为 true，App 启动直接进主设置页 |
| `module_pong_at` | 权限页 PING 时 SystemUI 模块回写的时间戳；用于判断 LSPosed 激活 + 作用域勾选 |
| `disable_system_notification_collection` | 停用系统自带的“不重要通知”和“更多通知”自动收纳（默认 true）。需要 LSPosed 勾选系统框架（android）；修改后 system_server 侧随后续分组判定生效，已生成的原生分组需重启或等通知更新后重算 |
| `media_control_style` | 媒体控件通知样式：0=小米原生、2=基本功能（默认）、4=AOSP 2025 原生模板；旧值 1/3 或其它非法值归 2，修改后重启 SystemUI 生效。 |
| **不写入 JSON：触摸记录按钮显示状态** | App `SharedPreferences("mergeshade_ui").getBoolean("touch_log_button_visible", false)`；切换后发 `ACTION_TOUCH_LOG_VISIBILITY` 实时生效；读取旧配置时会清理遗留的 `touch_log_enabled` 键 |
| `version` / `app_started` / `app_started_at` / `updated_at` | 配置版本、首次启动标记与时间戳（内部字段） |

旧版边距 / 边距检测字段（`right_margin_*`、`top_margin_*`、`list_top_inset_*`、`tile_top_margin_*`、`detect_requested`、`margin_*_at`、`lock_margin_edits`）以及已失效的分组标题栏常显、长按追加 APP 名开关（`show_group_header_always`、`show_app_name_on_long_press`）已移除，加载或导入配置时会自动清理。


## 参考与致谢
- [compose-miuix-ui/miuix](https://github.com/compose-miuix-ui/miuix) 

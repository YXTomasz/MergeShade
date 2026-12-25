
# MergeShade（合并通知栏）

小米平板 **HyperOS 4** 的 LSPosed 模块：在控制中心页面左侧的空白区域承载一套通知列表，把「控制中心」和「通知中心」合并到同一页。通知卡片主体与长按模态使用系统原生模板与原生过渡，列表容器、分组与标题栏仍为自绘。


- 作用域：`com.android.systemui`
- Xposed API：libxposed 102（`io.github.libxposed:api:102.0.0`）
- minSdk 29 / compileSdk 36 / targetSdk 36 / Java 17

## 兼容性

模块依赖小米 SystemUI 的 `MiuiNotificationListener`、HyperOS 控制中心插件 `miui.systemui.plugin` 中的 `ControlCenterWindowViewImpl`，以及 MIUI/HyperOS 的 `MiuiMultiWindowUtils.packageSupportFreeform` 等专有接口，因此仅适用于小米HyperOS系统。


## 样例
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
- 控制中心左侧常驻通知列表：分组折叠、组合角标、入场动画、标题栏当前时间、可选通知总数、「全部清除」、历史通知入口
- 列表层按原生资源取间距，并按系统通知排序规则排列（置尾、系统警告/focus、rank；不再强制媒体或常驻置顶）
- 通知卡片主体已接入系统原生模板与原生高度/展开/收起过渡：普通文字、BigText、普通按钮、进度条、Inbox、Messaging、IM 头像、BigPicture 大图、RemoteInput 回复；媒体另有 AOSP 2025 原生模板
- 长按管理态已迁入独立模态窗口：原生风格的模态层、高度/位移/淡出/弹簧节奏；原生菜单（禁用应用通知 / 禁用频道通知 / 小窗打开 / 更多设置）与确认弹窗
- 长按管理态底部短横线：下拉按距离/速度阈值进入小窗，未达阈值回弹、上拖取消；可继续按住拖动，模态直接形变为小窗（约 300ms）、居中、末段小窗可随手指移动
- 触摸交互：滚动、越界拖动阻尼与带初速度的弹簧回弹、滑删补位、卡片拖动、长按管理菜单；短快滑按原生 60% 宽度或轻甩速度判定，不可清除通知有原生 0.3× 宽度阻力并回弹，长按时间对齐原生 1.5× timeout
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
- 分组展开/收起使用按索引变化的弹簧：子卡从第一张背后依次浮现，结束回到铺满宽度；组后列表跟随同一条高度弹簧
- IM 头像消息（带 `largeIcon`）：迁移后恢复三种显示方式——不显示（普通应用图标）/ APP 图标位置（圆形头像 + 右下角应用小图标）/ 右侧（左侧普通图标、时间下方圆角方形头像）
- 富样式开关现状：
  - 可调且默认开启：**按钮通知、回复通知、进度条通知**
  - Inbox / Messaging 现在走系统原生模板；旧的「多行/聊天消息」富样式开关仍灰显标注「未实现」且不生效
  - 图片通知仍未实现：`rich_picture` 强制关闭并灰显不可改
- 底部上滑退出策略（`bottom_exit_only_at_bottom`，默认 true）：手势开始时列表未滑到底时本次不退出，只滚动；已在底部或列表本来就短时才执行原底部越界退出
- **已知问题**：mipush 推送的 QQ 通知点击打开时，先在目标位置出现一个黑色 Activity，随后在右侧另开一个小窗，之后才进入真正的 QQ 界面

### 越界回弹
- 通知列表（`BounceScrollView` 普通模式）：拖动位移 = 手指越界距离 × `overscroll_drag_factor`（默认系统原生 `rubberBandFactor = 0.40`，可在 App 调 0.20–0.80）；松手使用临界/近临界二阶弹簧，参数默认来自系统 `overScrollConfig`（damping 0.95 / response 0.35s）
- App 全部页面（权限检测 / 边距引导 / 主设置）复刻 KernelSU 管理器所用 Miuix `overScrollVertical` 物理：
  - 拖动阻尼曲线 `range × (x − x² + x³/3)`，`x = min(|越界距离| / 视口高度, 1)`，单侧最大约视口高度 1/3
  - 松手为临界阻尼弹簧（ζ=1），普通初速周期 0.4s，初速 `> 5000 px/s` 时 0.55s
  - 初速来自手指速度或惯性滚动撞边时的瞬时速度；帧步长限制 1–16ms
- 主设置页提供「回弹预览」：与通知列表同一套 `BounceScrollView` 和可调阻尼系数，拖动滑条立即生效，不必先重启

### 自动检测边距
- 无需 root。主设置页点击「运行检测程序」后，横/竖屏六个边距输入框清空并显示绿色呼吸框；按提示横/竖屏各展开一次控制中心，测出一个方向就把数字填入该方向三格并停止该方向呼吸；每识别到一个方向分别弹出「横屏边距识别成功」/「竖屏边距识别成功」Toast
- 检测会持续轮询直到两个方向都完成（等待约 3 分钟）；超时、手动修改边距或导入配置会取消请求；检测中旋转/切换方向也能继续
- 两个方向完成后，从「检测完成，3s 后重启 SystemUI」toast 真正显示起再等 3 秒才重启 SystemUI；若刚发生横竖屏旋转，会先等旋转稳定 1.5 秒再重启，避免模糊渲染截图停在旋转中间态
- 「锁定边距修改项」开关（默认开启、不写入 JSON）：开启后六格与「运行检测程序」「重新运行引导」入口不可用，检测成功后会自动重新锁定
- 手动检测并重启后，回到 App 时会显示「应用成功，边距修改已锁定」提示

### 边距检测与左侧列表缩进对齐
App 每个方向一行三个输入框：左边距 / 上边距 / 列表顶部缩进。改完保存并重启 SystemUI 后生效。列表顶部缩进只在手动运行边距检测或手动填写时保存，展开控制中心不会自动改写。

App 发起检测后，SystemUI 模块在面板完全展开时测量：

| 项目 | 含义 |
| --- | --- |
| `right_margin_*` | 原生右侧控制中心卡片右边距，同时决定通知层左缘/宽度 |
| `top_margin_*` | 通知列表顶部 Y，使通知标题中心与原生日期文本中心对齐 |
| `list_top_inset_*` | 左侧通知列表顶部额外缩进（px，0 合法）；让第一个顶层通知块顶部对齐右侧原生第一块磁贴顶部 |

### 媒体控件通知样式（`media_control_style`）

对带 `MediaStyle` 的通知读取 `MediaSession` 的歌曲/歌手/时长/播放态/专辑图及 `PlaybackState.CustomAction` 图标，播放/暂停、上一首/下一首、拖动跳转通过以 SystemUI 包名构造的 `MediaController.TransportControls` 直接控制会话；媒体通知独立于同 APP 的其他通知分组，其排序同样遵循系统 ranking，不再强制置顶。

| 风格 | 表现 |
| --- | --- |
| 小米原生 | 玻璃卡片：左上专辑封面 + 封面右下 APP 角标，大号粗体歌曲名与歌手；一行五个等宽功能键（两侧 APP 自定义键 + 上一首/播放暂停/下一首），优先加载插件内 MIUI 圆角图标；进度条为「已播放时间—圆角胶囊—总时长」，已播放/未播放用两档浅灰。 |
| 安卓原生 | 与小米卡片相同的标题区、五按钮布局与小米传输图标；卡片背景为 MediaSession 原图铺满（优先 500×500 级原图，不显示大专辑图），左上角 12dp APP 图标独占一行；进度条为 AOSP `SquigglyProgress` 蛇形波浪 + 进度小圆点，播放时波形流动、暂停/拖动收为直线；文字、进度与自定义图标使用专辑取色派生的浅色强调色。 |
| 基本功能 | 与普通通知同高的两行卡片，保留标题和正文；不显示时间、进度、封面、播放/上一首/下一首，仅右侧保留 APP 自定义功能键（无底色、40dp 图标、整体左移）。 |
| AOSP 2025 | 使用系统 2025 媒体通知模板（`MediaNotificationView`）的折叠/展开布局，保留原生媒体图标、按钮与进度；`media_control_style=4`。 |
| 无元素 | 仍显示为普通通知，保留 APP 图标、标题与正文，可点击；不显示任何媒体控件、进度或传输按钮。 |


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
- 复刻高级材质，柔光玻璃
- 还有一些没咋用到的特殊通知样式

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
        ├── java/com/yxtomasz/mergeshade/   全部 Java 源码（52 个类，见下表）与源码包 README
        ├── res/drawable/ic_notification_reply_send.xml   蓝色发送箭头
        ├── res/drawable-xxxhdpi/ic_launcher_foreground.png
        ├── res/mipmap-anydpi-v26/、mipmap-xxxhdpi/       自适应与栅格启动图标
        ├── res/values/colors.xml、ids.xml、strings.xml   资源 ID 与文案
        └── resources/META-INF/xposed/       Xposed 元数据（入口/属性/作用域/说明）
```

### Java 源码（`app/src/main/java/com/yxtomasz/mergeshade/`）

| 文件 | 说明 |
| --- | --- |
| `MergeShadeModule.java` | Xposed 入口。Hook `MiuiNotificationListener`、监视插件 ClassLoader；在 `ControlCenterWindowViewImpl` 挂载时启动控制层；监听器连接时提前注册 `ACTION_PING`/重启广播接收器，使 SystemUI 重启后无需先展开控制中心即可完成权限探测；Hook `ControlCenterEventHandlerImpl.getCtrlHotZoneShare()` 支持整条状态栏下滑进入控制中心 |
| `OverlayController.java` | 控制中心通知层的挂载、布局跟随、启动配置固定、边距检测（持续轮询/稳定门/取消）与时间戳回写、磁贴稳定对齐、管理态外部触摸拦截、重启/探测广播处理 |
| `NotificationOverlayView.java` | 通知层核心 UI（最大文件）：自绘列表容器/分组折叠/滚动/拖拽/滑删 + 原生模板卡片与过渡、长按管理模态、富样式正文与动作区、回复键盘跟随；左上角 HH:mm 实时时钟与可选数量；五种媒体控件样式、媒体按钮动效、平滑媒体时钟、新通知入场与旧行让位动画；标题旁触摸记录按钮 |
| `DataStore.java` | 通知数据源：经通知监听器读取活跃通知，点击/清除/忽略，`fireAction` 触发按钮与 RemoteInput 回复；读取 `MediaSession` 元数据/播放态/自定义动作图标，媒体通知置顶，发出播放、切歌与 seek 控制 |
| `BounceScrollView.java` | 滚动 & 越界回弹容器。普通模式：可调线性拖动阻尼 + 自写弹簧（原生 damping/response 参数，可调拖动系数）；Miuix 页面模式：`overScrollVertical` 阻尼曲线、临界阻尼弹簧（0.4s/高初速 0.55s）、初速处理，供 App 各页面使用。TreeRow 手动纵向拖动转交期间禁止本层 intercept；`traceState()` 供触摸日志快照 |
| `MainActivity.java` | App 三页流程与全部设置：权限检测、边距引导/运行检测程序（三格并排、绿色呼吸框、锁定开关、逐方向填值/Toast/自动重启）、导入/导出、五种媒体控件样式、Miuix 折叠标题与渐变模糊、重启菜单动画、深色/浅色切换；触摸测试开关与边距锁（会话内、不写 JSON） |
| `UiKit.java` | 原生 Miuix/HyperOS 风格基础：按系统深/浅色配置主题色、dp、圆角/描边 drawable、标题/副标题/卡片/按钮/徽章/配置行/分割线辅助 |
| `HyperSwitch.java` | 自绘胶囊开关（160ms 滑块动画，支持禁用灰显） |
| `GradientBlurView.java` | 顶部渐变模糊层：内容快照缩小、三次横纵盒式模糊、DST_IN 垂直 alpha 遮罩 + 主题 scrim；随滚动/回弹刷新，兼容 minSdk 29 |
| `ConfigStore.java` | App 进程内读写 `files/mergeshade_config.json`（默认值、合并加载、原子写入、未实现富样式强制关闭、`media_control_style` 规范化） |
| `ConfigProvider.java` | ContentProvider（authority `com.yxtomasz.mergeshade.config`）：get_config、set_margins（含方向完成时间戳）、mark_module_pong、append_touch_log（触摸日志写入 App data/files/touch_logs）等 |
| `ConfigBridge.java` | SystemUI 侧配置桥：启动 fetch、保存边距、markPong、appendTouchLog；广播 action：请求/取消检测、重启 SystemUI、重启系统、PING、触摸记录按钮显示状态实时广播 |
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
| `HeaderClipTrigger.java` | 把通知列表顶部滚动门控交给原生 `ShadeHeaderClipController` 的 clipAnimator，驱动顶部渐变裁剪 |
| `ShadeSwitchTrigger.java` | 控制中心 ⇄ 原生通知中心横滑切换触发 |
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
| `list_top_inset_calibrated_landscape` / `list_top_inset_calibrated_portrait` | 是否已按右侧原生磁贴实测定准；未校准时提示「待校准」，需手动运行边距检测或手动填写缩进；展开控制中心不会自动改写 |
| `overscroll_drag_factor` | 通知列表越界拖动阻尼系数：位移 = 手指越界距离 × 系数；默认 0.40，可调 0.20–0.80，越大越跟手。App 页面回弹使用固定 Miuix 物理，不受此值影响 |
| `avatar_display_mode` | IM 头像显示方式：0 不显示 / 1 APP图标位置 / 2 右侧（时间下方圆角方形头像） |
| `detect_requested` | 请求 SystemUI 检测横竖屏边距；App 发起检测时置 true，两个方向完成后、超时或手动修改/导入配置时清除 |
| `show_group_header_always` | 分组标题栏是否常显（默认 false = 仅展开时显示） |
| `show_app_name_on_long_press` | 长按管理态标题后是否追加 `[APP名]`（默认 false） |
| `bottom_exit_only_at_bottom` | 底部上滑退出策略：true=手势开始时列表未到底则本次不退出（默认）；false=旧逻辑 |
| `control_center_full_statusbar` | 整个状态栏下滑是否进入控制中心：true=接管整条状态栏宽度；false=恢复系统原生热区（默认）。修改后重启 SystemUI 生效 |
| `show_notification_count` | 通知页左上角时间右侧是否显示当前通知总数量：true=显示；false=隐藏（默认）。修改后重启 SystemUI 生效 |
| `guide_completed` | 新手指引完成后为 true，App 启动直接进主设置页 |
| `module_pong_at` | 权限页 PING 时 SystemUI 模块回写的时间戳；用于判断 LSPosed 激活 + 作用域勾选 |
| `margin_landscape_at` / `margin_portrait_at` | 最近一次横屏/竖屏边距识别成功的时间戳；App 用于逐方向 Toast 和完成判断 |
| `rich_buttons` / `rich_reply` / `rich_progress` | 已实现的富样式开关：按钮 / 回复 / 进度条（默认 true） |
| `rich_picture` / `rich_inbox` / `rich_messaging` | 旧富样式开关：图片仍未实现（强制 false，App 灰显）；Inbox / Messaging 已改走原生模板路径，但旧开关仍灰显标注「未实现」且不生效 |
| `media_control_style` | 媒体控件通知样式：0=小米原生、1=安卓原生、2=基本功能（默认）、3=无元素、4=AOSP 2025 原生模板；缺失或非法值归 2，修改后重启 SystemUI 生效。 |
| **不写入 JSON：边距修改锁定** | App 会话内状态（每次打开 App 默认开启），不读写 `mergeshade_config.json`；检测成功后会重新锁定 |
| **不写入 JSON：触摸记录按钮显示状态** | App `SharedPreferences("mergeshade_ui").getBoolean("touch_log_button_visible", false)`；切换后发 `ACTION_TOUCH_LOG_VISIBILITY` 实时生效；读取旧配置时会清理遗留的 `touch_log_enabled` 键 |
| `version` / `app_started` / `app_started_at` / `updated_at` | 配置版本、首次启动标记与时间戳（内部字段） |


## 参考与致谢
- [compose-miuix-ui/miuix](https://github.com/compose-miuix-ui/miuix) 

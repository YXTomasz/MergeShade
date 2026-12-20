# com.yxtomasz.mergeshade — 源码

全部 Java 类都在这一个包里，按职责分为四层：

## 挂载、控制与配置桥
- `MergeShadeModule.java` — Xposed 入口（libxposed 102）；Hook `MiuiNotificationListener` 数据源、`ControlCenterWindowViewImpl` 生命周期与 `ControlCenterEventHandlerImpl.getCtrlHotZoneShare()`（按配置把控制中心状态栏热区扩为整条宽度），监视插件 ClassLoader；监听器连接时提前注册 PING/重启广播接收器，使 SystemUI 重启后无需先展开控制中心即可进行权限检测。
- `OverlayController.java` — 把通知层挂进控制中心窗口左侧；窗口尺寸/方向变化时更新布局；启动时经 ConfigBridge 读取并固定配置（含 `control_center_full_statusbar`、`show_notification_count`，供状态栏热区 Hook 与通知标题读取）；执行独立横/竖屏边距检测（无 Root）；每个方向完成后写入时间戳；以稳定锚点（第一个顶层通知块）和连续两次一致的 `baseTop` 计算一次 `main_panel.translationY`，并处理广播：请求检测、重启 SystemUI、PING 回写、重启系统。
- `ConfigBridge.java` — SystemUI 侧配置访问与广播 action 定义（请求检测 / 重启 SystemUI / PING / 重启系统）；`saveMargins` 经 Provider 写入左右、顶边距和左侧列表顶部缩进；`saveListInset` 单独保存自动校准后的缩进。
- `ConfigProvider.java` — authority `com.yxtomasz.mergeshade.config` 的 ContentProvider：get_config、set_margins（同时写 `margin_landscape_at` / `margin_portrait_at` 成功时间戳）、mark_module_pong 等。
- `ConfigStore.java` — App 进程内配置读写（`files/mergeshade_config.json`）：默认值、合并加载、临时文件 + 原子替换（失败回退直接写）；强制关闭未实现的富样式键（`rich_picture` / `rich_inbox` / `rich_messaging`），规范化 `media_control_style`（0 小米原生 / 1 安卓原生 / 2 基本功能 / 3 无元素；默认 2，缺失或非法归 2）。

## 通知数据
- `DataStore.java` — 通知数据源：从系统 `NotificationListenerService` 读取活跃通知、分组/排序信息，处理点击/清除/忽略，`fireAction` 触发按钮与 RemoteInput 回复，维护大图/头像等字段。媒体通知优先从 `MediaSession` 读取歌曲/歌手/专辑/时长/播放态/专辑原图及 `PlaybackState.CustomAction` 图标，媒体项始终置顶；播放、切歌、seek 通过 SystemUI 包名 Context 的 `MediaController.TransportControls` 调用。

## 通知层 UI（SystemUI 内）
- `NotificationOverlayView.java` — 核心视图（最大文件）：通知卡片、分组折叠摘要/展开、触摸滚动与越界透传、拖拽/滑删与补位、长按管理圆片、按钮/回复/进度条富样式正文与动作区、回复输入框与键盘高度跟随、小窗打开等。新增左上角 HH:mm 实时时钟（按分钟刷新，attach 启动 / detach 停表）和可由 `show_notification_count` 隐藏的通知总数；四种媒体样式渲染：小米原生玻璃卡片、安卓原生专辑图背景 + 蛇形进度、基本功能紧凑控件、无元素普通通知；媒体按钮按压反馈与图标切换动效、平滑媒体位置时钟、媒体 APP 活动期间的占位防闪烁、新通知入场和旧行让位动画。
- `MediaGlyphView.java` — 媒体传输键的自绘回退图标：播放三角、暂停两根全圆角胶囊竖条、上一首/下一首；用于 MIUI 图标资源缺失时。
- `MediaProgressDrawable.java` — 小米原生风格的进度条 drawable：底轨与已播放段都为胶囊圆角，按 `level` 裁剪且已播放段末端保持半圆。
- `SquigglyProgressDrawable.java` — 安卓原生蛇形进度条，依 AOSP SystemUI `SquigglyProgress` 移植为 Java：贝塞尔正弦波、播放相位连续滚动、振幅动画、进度小圆点，未播放段为低透明度直线。
- `MediaAlbumBackgroundDrawable.java` — 安卓原生媒体卡片动态背景：从 MediaSession 取专辑原图 center-crop 铺满圆角卡片，叠加渐变 scrim；无封面时回退到封面主色派生的深色渐变。
- `BounceScrollView.java` — 滚动与越界回弹容器：
  - 通知列表模式：线性拖动阻尼（`overscroll_drag_factor`，默认 0.4）+ 自写弹簧（默认系统原生 damping 0.95 / response 0.35s；禁用会残留位移的 Folme ValueProperty 路径）。
  - 页面模式（`setMiuixOverscroll(true)`）：复刻 Miuix `overScrollVertical` 阻尼 `range*(x-x²+x³/3)`、临界阻尼 ζ=1、普通周期 0.4s / 初速 >5000px/s 用 0.55s、接受手指/惯性撞边初速。
- `AvatarView.java` — IM 头像视图：largeIcon 居中裁剪，圆形（APP 图标位置）与圆角方形（右侧样式）。
- `ChevronView.java` — 分组标题折叠箭头（展开旋转 180°）。
- `ExpandArrowView.java` — 按钮通知卡片的展开 V 图标。
- `ReplyIconView.java` — 回复通知卡片右下角回复图标。
- `PillIconView.java` — 长按管理圆片图标（关闭频道/关闭应用/更多设置等）。
- `HistoryIconView.java` — 标题栏历史通知入口图标。

## 触摸测试记录（调试）
- `TouchTrace.java` — 触摸测试记录器：App 开关开启后由标题旁按钮控制会话；逐行记录 MotionEvent 全部关键参数、触摸传导层事件（OverlayController / Overlay dispatch / RowTouch / BounceScrollView intercept/touch/handleMove）、拖动与回弹关键帧、函数激活标记，并自动附加 `BounceScrollView.traceState()`；缓冲后后台线程经 ConfigProvider 写入 App data/files/touch_logs。
- `TouchRecordIconView.java` — 录制按钮图标（空闲向右三角形 / 录制中红色圆角方块）。
- `NotificationOverlayView.setTouchLogEnabled()` 响应 `ACTION_TOUCH_LOG_VISIBILITY` 实时显示/隐藏按钮（不读 JSON、不重启 SystemUI）；`BounceScrollView.onInterceptTouchEvent` 在 rowDragActive 时强制放行，避免 RowTouch 手动转交的纵向拖动被本层拦截后收到 CANCEL。

## 设置 App（原生 View 实现，无 Compose 依赖）
- `MainActivity.java` — 三页流程与全部设置：
  - 权限检测页：LSPosed 激活、作用域勾选（模块 PING/pong）、HyperOS/MIUI 版本兼容性；无 root 检测/申请。
  - 边距引导页：无需 Root 的逐方向检测（分别 Toast「横屏/竖屏边距识别成功」，完成后提示并 3s 自动重启 SystemUI）；导入 JSON；六项边距齐全后「开始使用」（仅进主页、不重启）。
  - 主设置页：六项可编辑边距（显示自适应范围，失焦保存，越界钳制、空/非法恢复旧值）、交互开关（含「整个状态栏下滑打开控制中心」默认关，说明中注明原通知中心仍可由控制中心右滑进入）、越界阻尼加粗滑条、IM 头像分段、通知样式（含「显示通知总数量」开关默认关；3 项可用 + 3 项未实现灰显不可改）、媒体控件样式四段选择（与标题同一排右侧：小米原生 / 安卓原生 / 基本功能 / 无元素，默认基本功能，写 `media_control_style`）、导入/导出 JSON 到 Download、重启菜单（从右上角图标展开/原路收起、二级卡片 70% 大小）。标题下描述包含多次重启 System UI 可能进入 LSPosed 安全模式的提示。
  - Miuix 顶部折叠标题与滚动监听（大标题淡出 ↔ 小标题弹簧出现）。
- `UiKit.java` — 原生 Miuix/HyperOS 风格主题与控件：按系统深/浅色切换背景/卡片/文字/蓝色控件/状态色；dp、圆角/描边 drawable、卡片、分组标题、按钮、徽章、行控件。
- `HyperSwitch.java` — 自绘胶囊开关（160ms 动画、禁用状态）。
- `GradientBlurView.java` — 顶部渐变模糊：内容顶部区域快照 → 缩小到 360px 宽 → 三次横向+三次纵向盒式模糊（近似高斯）→ DST_IN 垂直 alpha 渐变遮罩 → 主题色 scrim；随滚动、越界回弹刷新，支持深浅主题。

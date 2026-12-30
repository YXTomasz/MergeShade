# com.yxtomasz.mergeshade — 源码

全部 95 个 Java 类都在这一个包里，按职责分为以下几层。

## 挂载、控制与配置桥

- `MergeShadeModule.java` — Xposed 入口（libxposed 102）；Hook `MiuiNotificationListener` 数据源、`ControlCenterWindowViewImpl` 生命周期与 `ControlCenterEventHandlerImpl.getCtrlHotZoneShare()`，监视插件 ClassLoader；监听器连接时提前注册 PING/重启广播接收器。2.0 起同时安装 `StatusBarControlCenterEntry`，并在 `system_server` Hook 通知分组判定，配合“停用系统通知收纳”。
- `OverlayController.java` — 把通知层挂进控制中心窗口左侧；窗口尺寸/方向变化时按原生布局更新位置；启动时经 ConfigBridge 读取并固定配置；处理锁屏隐藏/解锁恢复、面板展开拉伸、通知刷新与系统广播；不再执行边距检测或写回边距。
- `ConfigBridge.java` — SystemUI 侧配置访问与广播 action 定义：启动 fetch、markPong、appendTouchLog；重启 SystemUI、重启系统、PING 与触摸记录按钮显示状态实时广播。边距检测与保存接口已移除。
- `ConfigProvider.java` — authority `com.yxtomasz.mergeshade.config` 的 ContentProvider：`get_config`、`mark_module_pong`、`append_touch_log` 等；边距写入方法已移除。
- `ConfigStore.java` — App 进程内配置读写（`files/mergeshade_config.json`）：默认值、合并加载、临时文件 + 原子替换；配置版本 6，加载/导入时清理旧版边距、检测、失效开关等字段；规范化 `media_control_style`（0 小米原生 / 2 基本功能 / 4 AOSP 2025，旧值 1/3 或非法值归 2）。

## 通知数据

- `DataStore.java` — 通知数据源：从 `NotificationListenerService` 读取活跃通知、分组/排序信息，处理点击/清除/忽略，`fireAction` 触发按钮与 RemoteInput 回复，维护大图/头像等字段。媒体通知优先从 `MediaSession` 读取歌曲/歌手/专辑/时长/播放态/专辑原图及 `PlaybackState.CustomAction` 图标；媒体不再强制置顶，排序遵循系统通知排序规则；播放、切歌、seek 通过 SystemUI 包名 Context 的 `MediaController.TransportControls` 调用。

## 列表、分组、动画与触摸移植层（2.0 新增）

- **列表与栈状态**：`NotificationStackHostPort`、`StackEntryModel`、`StackScrollAlgorithmPort`、`StackViewStatePort`、`ExpandableViewStatePort`、`StackAmbientStatePort`、`StackNodePort`、`StackStateAnimatorPort`、`AnimationEventPort`、`AnimationFilterPort`、`AnimationPropertiesPort`、`RefreshDispatchGate`、`NativeListBridge`。
- **分组与画面**：`NotificationChildrenContainerPort`、`NotificationStackHostPort`（分组宿主）、`GroupExpansionManagerPort`、`GroupClipPort`、`GroupLimitPort`、`GroupContentFadePort`、`GroupPreviewMotionPort`、`PanelRowMotionPort`、`CollectedNotificationPreview`、`NativeSpecialNodePort`、`MiGlassCardPort`、`NativeRowBackgroundPort`。
- **组数量角标**：`NotificationChildrenContainerPort` 在组 APP 图标右上角按原生 `mGroupNumberFl` 定位，`ListMetrics` 读取原生尺寸/颜色；`ChildDrawingOrderPort` 支持组图标、数量角标多个 overlay 的绘制顺序。
- **触摸与滑删**：`NotificationStackTouchPort`、`NotificationStackTouchRouter`、`NotificationPanelHandoffPort`、`NotificationSwipeHelperPort`、`NotificationRowClickPort`、`NotificationRowTouchOrderPort`。
- **行、内容与度量**：`ListNotificationRow`、`NotificationContentViewPort`、`NativeRowStatePort`、`CustomViewNotificationContent`、`MinimalMediaContentView`、`ListMetrics`、`NativeViewWrapperLite`。
- **控制中心交接**：`ControlCenterExpandHandoff`、`ControlCenterWindowTouchBridge`、`StatusBarControlCenterEntry`、`NotificationPanelHandoffPort`。
- **系统通知收纳**：`SystemNotificationCollectionPolicy`（SystemUI 与 `system_server` 共用，需要 LSPosed `android` 作用域）。

## 通知层 UI（SystemUI 内）

- `NotificationOverlayView.java` — 核心视图（最大文件）：模块本地通知列表容器、分组折叠/展开、滚动与越界回弹、拖拽/滑删与补位、长按管理圆片、按钮/回复/进度条等富样式正文与动作区、回复输入框与键盘高度跟随、小窗打开等。标题栏包含大时间（随展开从状态栏位置下拉）、可选通知总数、历史通知、全部清除；触摸记录按钮位于右侧操作组。媒体样式只保留小米原生玻璃卡片、基本功能紧凑控件、AOSP 2025 原生模板三种。
- `MediaGlyphView.java` — 媒体传输键的自绘回退图标。
- `MediaProgressDrawable.java` — 小米原生风格的圆角胶囊进度条。
- `BounceScrollView.java` — 滚动与越界回弹容器：通知列表模式使用线性拖动阻尼（`overscroll_drag_factor`，默认 0.4）与自写弹簧；页面模式（`setMiuixOverscroll(true)`）复刻 Miuix `overScrollVertical` 物理；`traceState()` 供触摸日志快照。
- `AvatarView.java` — IM 头像视图：largeIcon 居中裁剪，圆形（APP 图标位置）与圆角方形（右侧样式）。
- `ChevronView.java` — 分组标题折叠箭头。
- `ExpandArrowView.java` — 按钮通知卡片的展开 V 图标。
- `ReplyIconView.java` — 回复通知卡片右下角回复图标。
- `PillIconView.java` — 长按管理圆片图标。
- `HistoryIconView.java` — 标题栏历史通知入口图标。

## 触摸测试记录（调试）

- `TouchTrace.java` — 触摸测试记录器：App 开关开启后由标题栏右侧录制按钮控制会话；逐行记录 MotionEvent 关键参数、触摸传导层事件、拖动与回弹关键帧、函数激活标记，并自动附加 `BounceScrollView.traceState()`；缓冲后经 ConfigProvider 写入 App data/files/touch_logs。
- `TouchRecordIconView.java` — 录制按钮图标（空闲向右三角形 / 录制中红色圆角方块）。
- `NotificationOverlayView.setTouchLogEnabled()` 响应 `ACTION_TOUCH_LOG_VISIBILITY` 实时显示/隐藏按钮（不读 JSON、不重启 SystemUI）。

## 设置 App（原生 View 实现，无 Compose 依赖）

- `MainActivity.java` — 两段流程与全部设置：
  - 权限检测页：LSPosed 激活、作用域勾选（模块 PING/pong）、HyperOS/MIUI 版本兼容性；无 root 检测/申请。
  - 主设置页：交互与外观（整个状态栏下滑、IM 头像方式）、越界阻尼滑条；通知样式（媒体三种样式、停用系统通知收纳、显示通知总数量）；触摸测试开关、导入/导出 JSON、重启菜单。边距、检测、边距锁定、重新运行引导及失效的旧开关已移除。
  - 首次安装完成权限检测后直接进入主设置页，不再要求边距检测。
  - Miuix 顶部折叠标题与滚动监听（大标题淡出 ↔ 小标题弹簧出现）。
- `UiKit.java` — 原生 Miuix/HyperOS 风格主题与控件。
- `HyperSwitch.java` — 自绘胶囊开关（160ms 动画、禁用状态）。
- `GradientBlurView.java` — 顶部渐变模糊：内容顶部区域快照 → 缩小 → 三次横向+三次纵向盒式模糊 → DST_IN 垂直 alpha 渐变遮罩 → 主题色 scrim；支持深浅主题。

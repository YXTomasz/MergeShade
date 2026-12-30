# 通知列表统一迁移清单（旧列表 → 实验列表）

- 代码基线：`cbe4e69`
- 目标：停止为旧通知列表继续补适配；实验通知列表（`NotificationStackHostPort` + `TreeRow`）成为唯一通知列表实现。
- 原则：
  - 先保证实验列表为唯一入口，再逐类把旧行内容/旧工厂迁入新版卡片容器。
  - 最简媒体布局不再作为旧自包含卡片搬运；在新版 TreeRow 卡片内重绘正文（图标、标题、正文、操作键），容器负责背景、玻璃、圆角、裁剪、按压、滑动、长按。
  - 触摸/滑动/长按/录屏等真机手势由用户完成，不模拟触摸。
  - 不修改版本号 / CHANGELOG / Release；每阶段保持可编译、可安装、可回退。
  - 区分“原生已搬 / 按原生行为对齐的本地实现 / 未搬”。

## 阶段 0：回退失败的直接搬运试验

- [x] 回退“把旧 `createMinimalMediaCard` 原样塞进 TreeRow”的未提交尝试（`StackEntryModel` 保留媒体 nativeState、`TreeRow` 节点切换等）。
- [x] 保持上一提交 `cbe4e69` 的媒体图标修复与前面已验过的裁剪/触摸/越界修复不变。

## 阶段 1：实验列表成为唯一入口

- [x] 已删除 `experimental_stack` 开关（字段、ConfigStore 默认值/读取、`setExperimentalStack` 门控）；`OverlayController` 无条件初始化唯一通知栈，`setItems` 直接走 `notificationStack.submitTree`。
- [x] 设置页早已移除“实验性通知列表”开关；旧配置不再影响列表路径，整条旧列表路径也已删除。
- [x] 已删除旧列表 `rebuildWithEnter`、旧增量更新/退场/入场动画、旧分组构建与状态字段（`expandedGroups`、`groupNodes`、`rowViews`、`exitAnimators`、`pendingItems`、`externalExiting` 等）及 `suppressRemovalAnimationKey` 残留写入。
- [x] 真机确认：重启 SystemUI 后始终进入实验列表；普通通知、组、媒体、弹窗、列表触摸无回归。

## 阶段 2：最简媒体在新版 TreeRow 卡片内重绘

- [x] 媒体最简样式不再使用 `SpecialRow` 的旧 `createMinimalMediaCard` 自包含卡；新增独立正文类 `MinimalMediaContentView`（只负责 app 图标、标题/正文、自定义操作键），`TreeRow` 通过 `createMinimalMediaBody()` 直接返回该正文。（本地重绘，不是原生布局；旧 `createMinimalMediaCard` 也复用同一正文类）
- [x] body 不自带 `cardBackground()`、不自设 `RowTouch`/根 clickable；背景、玻璃、圆角、裁剪、按压、横滑、长按全部交给新版 TreeRow 容器。
- [x] 复用已验证的 `loadMediaActionIcon` 图标来源优先级/尺寸规则与 `makeMinimalMediaAction` 按钮逻辑。
- [x] 诊断确认 `module-media` 在 native tree 中没有 NotificationEntry/nativeState（spec 中 media 是 ignored 单独模块）。因此从当前列表第一条非 module 的 GLASS 通知借用 `NativeRowStatePort` 仅作背景模板（`borrowedNativeState`），clone 的 NotificationBackgroundView 有相同圆角/玻璃；媒体正文从不读取这个模板状态。真机日志确认 `experimental legacy row selected pkg=com.netease.cloudmusic ...` 与 MiGlass apply/SDF 正常。
- [x] 无模板兜底：`NativeRowStatePort.wrapWithFreshBackground` 用 SystemUI 资源创建 `NotificationBackgroundView`（`notification_material_bg` + `notification_corner_radius_small` 圆角）并交给 `MiGlassCardPort`，不再依赖某条通知的 `NativeRowStatePort`。`findMediaCardTemplate` 仍优先借用现有 GLASS 通知，没有模板时 minimal module-media 也进入 TreeRow + 通用玻璃背景（不再回退 `SpecialRow`）。验证：临时强制 `findMediaCardTemplate` 返回 null 实机走通该路径，截图与借用模板结果一致、无 `fresh media card background unavailable` 日志；随后恢复模板优先并最终安装（PID `20839`）。尚未用“实际只有媒体”的数据表单独特验证。
- [x] 媒体曲目切换更新：用户真机确认，切换曲目后媒体控件能及时跟随变化。
- [ ] 尚未单独验证：媒体操作图标变化、媒体删除后的释放，以及切换媒体样式后的重建。
- [x] 真机确认：最简媒体在视觉上进入新版卡片容器；图标大小、颜色、圆角、玻璃、点击、长按、滑动/删除均正常（PID `27105`）。
- [x] 最简媒体按钮筛选：网易云通知的 action 标题是 `like/pre/toggle/next/lyric`，原 `mediaActionRole` 只认 previous/prev 和 play/pause，导致 `pre`/`toggle` 被当成自定义键显示。已补 `pre`→上一曲、`toggle`→播放/暂停的别名；用户确认最简网易云只保留爱心/歌词两个自定义键（PID `4925`）。

## 阶段 3：其它旧列表行工厂迁入实验列表

- [x] 把目前实验列表仍通过 `MediaCards.create`/旧 `createRow` 回调的行类型（BigPicture、回复/富样式等）逐一迁入 TreeRow 新卡片正文。BigPicture、RemoteInput 回复、系统模板媒体均已迁；`SpecialRow` 已删除。
  - [x] BigPicture：`useNativeTemplateCard` 不再排除 `bigPicture`；`MiuiClassicTemplateFactory` 的 big 路径新增原生 BigPicture 构造（`miui_notification_template_material_big_picture`，按原生分支顺序处理 progress/title/text/summary/Icon/actions/appIcon/background）。日志 `miui classic bigpicture built pkg=com.yxtomasz.richnotiftest` 已确认走新路径，用户确认列表与模态均正常显示原生大图。
  - [x] RemoteInput 回复：`useNativeTemplateCard` 不再排除 `hasFreeFormReply`，列表与模态正文都改用 native template。回复模态 contracted=`buildContent`、expanded=`buildBigContent` + 现有 `buildReplyRow` 的 `miui_remote_input` 输入框（隐藏模板自身 actions 容器）；继续走 `textGrow`/`ModalWindowViewPort` 展开动画。用户确认列表与模态原生正文、回复输入、列表原生“回复”按钮均正常。
  - [x] 右侧回复按钮：构建 contracted 模板时使用仅用于展示的 Notification 副本，把第一个自由输入回复 Action 写入 `miui.contractedAction`；wrapper 通过同一副本走原生 `showMiuiAction` 的可见性/右边距/时间隐藏逻辑，TreeRow 把 `miui_action` 点击映射到回复模态并自动弹键盘。原通知对象不修改。用户确认卡片右侧出现“回复”，布局正常，点击可进入回复。
  - [x] 回复模态键盘跟随：ManageLayer + ModalWindowViewPort 回复模态启动 `managedImeTracking`；`updateManagedImePosition` 允许 `pills==null` 的 useModalPort 路径，按展开底边与 visible frame 移动 row topMargin（`managedExpandedHeight=layerH`）。用户确认键盘弹出上移、收起复位正常。
  - [x] 回复发送时序：ManageLayer 发送也设置 `afterModalExitAction` 并走 `exitManageModeAnimated`；`finishManageExit` 在退出动画完成并刷新后执行发送，避免应用提前更新通知打断模态退场。用户确认先播完模态退出动画、APP 后才收到内容。
  - [x] 回复后原地更新（轻量版）：TreeRow 记录标准 classic 模板最后应用的 RemoteViews；同 key 更新时若旧/新 RemoteViews package、layoutId 相同且新 RV 未禁用 reapply，就在旧 content view 上 `RemoteViews.reapply`，不 remove/add child；随后重挂 wrapper 与点击监听。只覆盖标准 classic contracted 模板（回复→结果场景命中）；布局不同/自定义 builder 仍走原重建 fallback。日志 `experimental native content reapply pkg=com.yxtomasz.richnotiftest`，用户确认发送回复后原地变成结果通知卡。未搬原生 `NotifRemoteViewCache` 完整绑定缓存、`ApplyCallback` 生命周期及更新动画，不能称为完整原生更新链路。
  - [ ] 回复交互保真缺口：输入框/发送/键盘逻辑仍沿用旧 `buildReplyRow` 手动 inflate `miui_remote_input` 的实现，未搬原生 `RemoteInputViewController`/NotificationRemoteInputManager 的完整 RemoteInput 生命周期；阶段3的行工厂/正文迁移完成，但不能称为完整原生 RemoteInput 复刻。
- [x] 接入 Android `RemoteViews` 应用自绘布局通知（基础）：按原生 `MiuiBaseNotifUtil.isCustomViewNotification` 同样条件（`contentView != null || bigContentView != null`）在 TreeRow 中原先于常规模板分支 apply 原始 RemoteViews（SystemUI 包 context），作为 `legacyFullContent` 交给 `showFullContent`，复用原生/通用玻璃背景与 TreeRow 触摸。代码已通过单测与构建并完成真机验证。
- [x] 临时不重要通知并回：原生 `Fold` 过滤后 listener 快照仍保留条目，且无 `mIsFold`（`getActiveNotifications()` 只给 `StatusBarNotification`）。用“listener 有、NativeListBridge 主树没有”的 key 差集把唯一 Fold 项插回顶层，过滤 `miui_unimportant` 聚合入口；无 `nativeState` 的普通模板也走通用玻璃背景。真机日志 `unimportant notifications merged back=1`，百度网盘 RemoteViews 已恢复显示。
- [x] RemoteViews 原生外边距：按 `MiuiNotificationCustomViewWrapper.getCustomViewMargin()`，给 applied RemoteView 外层加 `notification_custom_view_margin`（约 9.82dp）四边距；`miui.customHideBorder` / HighPriority whitelist 时为 0。用户确认百度网盘 RemoteViews 不再越出玻璃边框、布局/高度正常。
- [x] RemoteViews 模态：列表与模态共用 `CustomViewNotificationContent`（原 `MiuiBaseNotifUtil.isCustomViewNotification` 判据 + applied RemoteView + 原生外边距）；`createModalCopy` 为 contracted=`contentView`、expanded=`bigContentView` 建原生 `ModalNotificationRow/ModalContentView`。expanded 比 contracted 高时走既有 `textGrow` 预测量和增高动画。用户确认 RemoteViews 模态原布局与高度增加效果正常。
- [x] RemoteViews 交互已验证：点击按钮 PendingIntent、横滑、删除、更新、长按进入模态；并确认不误伤普通通知。
- [ ] 原生“不重要通知”独立页仍未实现：当前只是临时的并回主列表方案，非原生 Fold 页面/聚合入口；后续按 `FoldNotifManagerImpl.isShowingFold` + `FoldNotificationHeaderController` 迁。
- [ ] RemoteViews 目前只是基础接入，尚未搬 `MiuiNotificationCustomViewWrapper` 的完整 wrapper 逻辑（颜色、边界、布局更新等），不得称为完整原生复刻。
- [x] 旧 `RowTouch` 已移除：删除 `NotificationOverlayView` 中的 RowTouch 类、`rowTouchMap`、旧触摸挂接/清理与 `cancelRowPressForScroll`；活跃 TreeRow 路径不再依赖它。空区域滑动后首击无效是既有 BounceScrollView 问题，另行处理。
- [ ] 每种类型区分“原生已搬、近似、未搬”，不得以“看起来相似”代替完整结构复刻。

### 组内子通知玻璃背景缩放（2026-12-25 真机确认）

- [x] 问题：组展开/收起时，第二个子通知的图标/文字随缩放变窄，但玻璃卡片边界几乎不变。
- [x] 根因：`NotificationBackgroundView` 继承 `PropertiesFrameLayout`，它的 `setScaleX/Y` 只写逻辑 `_scaleX/_scaleY`，`onPropertiesUpdate()` 为空，未写回 super View 的 scale；`getScaleX()` 看似 .95，但实际绘制/矩阵仍是 1。content 是普通 View，所以缩放生效。
- [x] 修复：`applyContentLayerState` 在 `setScaleX/Y` 之后调用 `setSuperScaleX/Y`。用户用临时彩色层级边界线确认玻璃边界现在与 content 边界一起缩放；临时彩线/边界日志已删除。
- [ ] 该修复依赖本机 `PropertiesFrameLayout` 的 super setter；若设备无该方法会回退普通 View scale。未验证其他 ROM。

### 组收起时内容高度变化夹紧滚动（2026-12-25 真机确认）

- [x] 按原生 `onChildHeightChanged → updateContentHeight → clampScrollPosition → setOwnScrollY → 同一轮 StackStateAnimator` 的时序，在 `NotificationStackHostPort.onMeasure` 首次算完目标 `ambient.contentHeight` 后调用 `BounceScrollView.scrollRangeForContentHeight()`：若 `scrollY > 新 range`，同步 `scrollTo(range)`（此场景为 0），随后重新 `readViewport()` 并重算 `resetViewStates / calculateTargetClipping`。
- [x] 关键坐标修正：顶层行的 `viewState.yTranslation` 是内容绝对坐标（外层 ScrollView 负责减 scroll），必须把顶层 `motion.from` 的 `yTranslation` 平移 `newScroll - oldScroll`，动画首帧才保持旧屏幕位置；否则 scrollY 夹到 0 会瞬间跳顶。用户实测首版确认“瞬间回顶”，补上 from 平移后确认“平滑同步”。
- [x] 组内坐标修正：`NotificationChildrenContainerPort` 的子卡片 yTranslation 是相对组容器的坐标，不能吃滚动补偿；只平移顶层 `nodes` 的 from state。否则组内子卡片会在动画开始时瞬间上跳（组外正常）。用户复测确认跳动消失、回顶仍平滑。
- [x] 未改原生 NSSL 继承/字段、未引入父类冲突；未搬 QuickSettings 的 `mAnimateNextNotificationBounds` 360ms 裁剪 bounds 动画（本列表无 QS 部分）。

### 清理原生通知中心的动画追踪（2026-12-25）

- [x] 删除注入 SystemUI 的 `GroupTraceProbe`：GroupExpansion/StackStateAnimator/NotificationContentView/PropertyAnimator/ViewState/TransformState 上的只读拦截、Choreographer 逐帧采样与日志。
- [x] 删除 `MiGlassProbe`：MiGlass 参数/模糊/SDF/material type 的 4 个 Hook、Handler 几何采样，以及 `OverlayController` 中两处 `beginGeometrySampling()` 调用。
- [x] 删除未启用的一次性 `GroupCurveProbe.runOnce` 插值探针。
- [x] 真机确认：移除这些追踪后，原生通知中心的组展开/收起动画卡顿消失、恢复流畅。

### 当前仍需要 `SpecialRow` 的节点（2026-12-25 代码核对）

- [x] **媒体样式 = 小米原生 `MEDIA_STYLE_MIUI`（0）**：已迁入 TreeRow 新卡片正文（`createMiuiMediaBody`，内容沿用小米原生 builder 但不带旧卡片背景，由 TreeRow 的玻璃卡片容器包裹）。点击自定义键不再叠加自绘切换动画，交给既有调用链；自定义键基准尺寸为 25dp（40dp×图上约 63%），图标切换只由既有链路处理。用户确认大小与切换动画正常（PID 26141）。
- [x] **已移除媒体样式「安卓原生」`MEDIA_STYLE_ANDROID`（1）和「无元素」`MEDIA_STYLE_NONE`（3）**：App 入口、实现分支、对应专属绘制代码已删除；旧配置值回落为「基本功能」（2）。
- [x] **媒体样式 = 系统模板 `MEDIA_STYLE_TEMPLATE`（4）**：已接入 TreeRow 原生模板分支；临时把 `media_control_style` 设为 4 重启后，控制中心列表截图确认 2025 模板媒体卡进入新卡片容器。测试后已还原为原值 0。
- [x] **媒体样式 = 最简 `MEDIA_STYLE_MINIMAL`（2）**：已迁入 TreeRow（不再使用 `SpecialRow`）。

说明：**分区标题已放弃**——`NativeListBridge.mergeSpec` 现在直接忽略 `SectionHeaderNodeControllerImpl`，不再生成 section 节点，section 不迁移。`onboarding` / `unsupported` 的 special 快照固定 `visible=false`，当前不会进入列表；`SpecialRow` 类及其选择/切换/释放分支已全部删除。

## 阶段 4：NSSL 触摸容器迁移（现实路线）

目标：先统一纵向滚动 / 空区域 / 卡片触摸的 ownership 与状态入口，减少多入口状态机；本阶段不是一次搬完 NSSL 全部 17,909 行 smali（274 方法、198 字段）与全部 Shade/QS 依赖。

当前层级与原生差异：

- 原生 `NotificationStackScrollLayout`（NSSL）是纵向滚动、拦截决策和滚动状态的所有者；`NotificationStackScrollLayoutController$TouchHandler` 先处理面板级触摸，`NotificationSwipeHelper` 负责横向滑删，滚动状态进入 `AmbientState → StackScrollAlgorithm → StackStateAnimator`。NSSL 用 `isInScrollableRegion`、`mTouchBeyondStackingBottom`、`mIsBeingDragged` 等区分卡片/空区/滚动，二者仍是同一个 DOWN 入口。
- 本轮之前是 `NotificationOverlayView.dispatchTouchEvent` → `BounceScrollView` → `NotificationStackHostPort` → `TreeRow`：TreeRow `startRowDragHandoff` 合成 ACTION_DOWN 调 `BounceScrollView.handleRowDragDown/Event` 并维护 `rowDragHandoff`，BounceScrollView 另维护 `rowDragActive`/`ownFling`/`contentTranslationY`；空区域走 BounceScrollView 普通入口，`NotificationOverlayView.dispatchTouchEvent` 另有 blank tap 检测。本轮已让 BounceScrollView 直接接管纵向（nsslVerticalOwner，仅通知列表），删除 TreeRow handoff 和旧 GroupHeaderDragTouch；`ownFling`/super `mIsBeingDragged` 双状态、blank tap/短列表右侧滑仍是剩余项。
- 横向滑删、纵向滚动和动画状态目前分属 TreeRow、BounceScrollView 与 `StackMotionPort`，不是 NSSL 那样的单一状态源。

### 4.1 第一阶段：搬 NSSL 纵向滚动核心

- [x] 先将 `BounceScrollView` 改造为通知列表的唯一纵向 owner（`nsslVerticalOwner`，仅通知列表启用）：在 MOVE 自行判定并 `onInterceptTouchEvent`；纵向超过 paging slop 且 |dy|≥|dx| 时直接接管同一段原始事件流，不再依赖 TreeRow 的 handoff。
- [ ] 同一容器完整维护 NSSL 纵向状态：`activePointerId`/velocity/overscroll 已在本类，但仍使用 super ScrollView 的 `mIsBeingDragged` 与自有 `ownFling` 两套状态，边界与取消链尚未完全统一。
- [ ] 卡片与空区域不再有第二套 blank 手势入口：纵向路径已统一；`NotificationOverlayView.dispatchTouchEvent` 的 blank tap、短列表下方空白区右滑识别仍是独立一层，未改。
- [x] 删除 TreeRow 的 `startRowDragHandoff`、`rowDragHandoff`、`findBounceScrollView`，以及 BounceScrollView 的合成 ACTION_DOWN / `rowDragActive` 转交路径；同步删除旧列表 `GroupHeaderDragTouch` 及其 `handleRowDrag*` 调用。
- [ ] 去掉 `ownFling` 与 ScrollView 原生 scroller 并存的双滚动状态；fling 后点击的“停止滚动”语义也由同一状态机决定。
- [x] overscroll 的 UP/CANCEL 不再提前 return：先 `super.onTouchEvent(ev)` 让 ScrollView 清 `mIsBeingDragged`，再 `scStop()` 停掉它可能启动的原生 fling，最后 `springBack(...)`。修复了空区域越界回弹后第一次点击被 super 的 MOVE intercept 吃掉；用户确认首击正常、回弹正常。
- [x] 长按进入模态后不松手继续滑动：管理态 `nsslVerticalBlocked` gate 阻止 BounceScrollView 新开纵向拖动，列表不再移动；非分组的 TreeRow 模态统一走 ModalHost，`dispatchModalInjectedGesture` 将同一长按手势续接给模态。
- [x] 长按模态展开衔接：长按任务不再先启动列表卡 `resetPressScale()` 回到 1.0 的回弹，直接让 ModalHost 读取并接管当前按压比例作为起点；修正列表卡缩小过程中闪现一个正常大小副本的问题。用户确认不再闪现、动画正常（PID 31820）。
- [x] 长按缩小→模态展开首帧衔接：此前在 `enterModalHostMode` 里提前 `host.postOnAnimation` 隐藏源行，但 Choreographer 动画回调先于该帧 traversal/OnPreDraw，源行先消失、模态窗口还未首次绘制，出现一帧空档。改为在 OnPreDraw（已启动模态进场）后用 `host.post` 等首帧绘制完成再隐藏源行；源行与模态副本在相同 pressedScale 下重叠一帧后交接。用户确认已衔接、无空档、无副本闪现（PID 2748）。
- [x] ModalHost 复用现有 ModalNotificationRow + `attachModalGlassBackground`。补原生窗口玻璃：attach 后设置 pass-window blur/mode 1、`NotificationShade` 排除、MiGlass 半径，并在 enter/exit 动画驱动 blur ratio；用户要求不压暗，全屏 shade 保持透明。用户确认玻璃正常、控制中心保留、没有背景压暗（PID 22578→27234）。
- [x] 无 `nativeState` 的模态玻璃 fallback：`attachModalGlassBackground` 在 nativeState 为空时改用 `NativeRowStatePort.wrapWithFreshBackground(...)` + `MiGlassCardPort.apply(...)`（与列表 `nativeState == null` 通用玻璃同路），窗口 blur/shade 改为按 `row.hasGlassBackground()` 判断，不再只看 nativeState。百度网盘普通通知重试确认玻璃正常、无崩溃（PID 24530）；日志显示该条实际有 nativeState，走了 native 玻璃，null fallback 是同类通知的防御补齐。
- [x] 备注：上述重试前一次 SystemUI 被 `ActivityManager` 以 “Too many Binders sent to SYSTEM（6000 Binder proxies）” 为由 signal 9 杀掉（UID 10206 的 Binder proxy 上限；连续多次重启后触发），不是 fresh 玻璃代码异常；系统自动重启后同代码验证正常。
- [x] 玻璃行的 row background 改由 NotificationBackgroundView 子层承担后，原 morph 渐变遮罩 (`row.getBackground()`) 变 null。补一个位于玻璃之上、内容之下的 morph cover View，随进度从半透明白过渡到不透明日夜纯色并同步圆角；用户确认小窗后期纯色遮罩出现、完整 morph 正常（PID 29087）。
- [ ] 完成标准尚未达到：首击已修，但 `ownFling`/super `mIsBeingDragged` 双状态、blank tap/短列表右侧滑层级还没统一；本步只算“BounceScrollView 单一纵向 owner 已接管”，不能声称完整 NSSL 垂直核心。

### 4.2 第二阶段：横向滑删 helper

- [ ] 将 TreeRow 本地的横滑阈值、位移、速度判断、取消与回弹迁到与 `NotificationSwipeHelper` 对齐的共享 helper。
- [ ] TreeRow 只保留点击、长按、按压反馈和滑删检测回调；删除本地一整套 swipe 状态。

### 4.3 第三阶段：状态与动画统一

- [ ] 将 scrollY、velocity、isDragging、overscroll 写入 `StackAmbientStatePort`。
- [ ] 让 `StackScrollAlgorithmPort` / `StackStateAnimatorPort` 真正消费这些状态，逐步替换 `StackMotionPort` 的事后重算。
- [ ] 目标：滚动中展开、反向、松手继续 fling、删除补位与裁剪由同一状态链驱动。

### 4.4 第四阶段：完整 NSSL 容器

- [ ] 补齐 `NotificationStackScrollLayoutController$TouchHandler`、`NotificationSwipeHelper`、`ExpandHelper`、完整 `StackScrollAlgorithm`/`StackStateAnimator`/空 shade 等依赖。
- [ ] 若选择直接复用原生 NSSL 实例，需处理其与现有控制中心窗口、Controller、Panel、组状态的所有权冲突；风险和改造量最高。
- [ ] 只有完成本阶段，才能称为完整 NSSL 触摸/滚动容器移植。

## 阶段 5：删除旧列表路径

- [x] 删除旧列表 `listContainer` 行构建回退、`rebuildWithEnter`、旧进入/退出/删除动画、旧组展开 DOM 状态与 `experimental_stack` 开关。
- [x] 已删除 `MediaCards.create` 旧卡片回退和 `useLegacyRow` 旧判断；同名接口现在只保留 TreeRow 媒体正文、样式、原生模板后处理和释放回调。
- [ ] 更新迁移文档、README/设置文案（如仍提到旧列表）；本轮已更新主迁移清单。
- [ ] 全量单测 + 构建 + 真机触摸回归后提交。

### 5.1 模态旧 ManageLayer 路径清理（2026-12-25 代码核对）

现状：非分组 `ModalNotificationRow` 已统一走 ModalHost 的窗口级玻璃、长按续接与小窗 morph；`enterManageMode` 开头已把这类行早 return 到 `enterModalHostMode`。所有 `enterManageMode` 调用都传 `group=false`，`managedIsGroup` 只有赋值没有读取，`group=true` 没有入口；`useModalPort` 在 early return 之后恒为 false。

- [ ] 删除 `enterManageMode` 早退之后的 `useModalPort` 变量、恒 false 的 `if (useModalPort) { ModalWindowViewPort.attach/setupNativeMenu/startEnterModalAnimation ... }` 整块和 `hasFreeFormReply(item) && useModalPort` 等不可达分支；`if (!useModalPort)` 随之变成恒真。
- [ ] 删除 early return 之后仍判断 `row instanceof ModalNotificationRow` 的死块（如 `textGrow == 0 && ... && row instanceof ModalNotificationRow` 的模态展开块）。
- [ ] 删除 `dispatchTouchEvent` 的 managing 分支中 `if (modalHost != null && managedModalPort != null)`：方法开头的 `if (modalHost != null) { ...; return true; }` 已让该处不可达。
- [ ] 删除 `group` 参数、`managedIsGroup`（只写未读）、旧分组管理文案及 group 相关死分支。
- [ ] 处理 `createModalCopy` 最后兜底：正常 custom-view / reply / media / native-template 四类都返回 `ModalNotificationRow`；若构造失败 fallback 到 `createRow(item,false)` 的非 ModalNotificationRow 仍会落入 ManageLayer。确认后把 `enterManageMode` 收口为 ModalHost-only（无 ModalNotificationRow 时记录日志并返回，或另行定义兜底），再删 `ManageLayer` 类、`manageLayer`、`managedPills`、旧 grow/exit 动画状态以及随之失去调用方的 `MiniWindowDragController` 等。
- [ ] 全仓搜索 `useModalPort` / `manageLayer` / `MiniWindowDragController` / `managedIsGroup` 确认无残留；跑单测 + 构建 + 用户真机回归（长按、回复、媒体、小窗、退出）后提交。

## 阶段 6（最终）：取出 `SpecialRow`

- [x] 已放弃 section 分区标题：`NativeListBridge` 不再接纳 `SectionHeaderNodeControllerImpl`，`SpecialRow` 的 section/`sectionLabel` 分支已删除；不再迁移。
- [x] 小米原生 `MEDIA_STYLE_MIUI` 已迁入 TreeRow 新卡片正文并真机确认（PID 26141）；安卓原生 / 无元素两种样式已从入口和实现中删除；系统模板已迁入 TreeRow 并完成控制中心截图验证。
- [x] 删除 `submitTree` 中的 `SpecialRow` 选择与类型切换分支（`wantTreeRow` / `moduleMediaNewCard` / `instanceof SpecialRow` 的 release/remove 路径）。
- [x] 删除 `SpecialRow` 类及其 `mediaCard` / `boundMedia` / `boundStyle` / `sectionLabel` 字段与 `bind` / `release` 实现。
- [x] 全仓搜索 `SpecialRow` 代码引用已清零；`:app:testDebugUnitTest`、`:app:assembleDebug` 通过，临时 AOSP 2025 媒体样式设备验证通过后已还原配置。

### 6.1 待办：把组展开状态移到 View 外的模型（等旧列表代码清除后再做）

目前 `TreeRow.expanded` 是权威展开态，挂在 View 上。列表刷新按稳定 key 复用 `TreeRow` 时不会重置这个布尔值；面板收起时 `NotificationStackHostPort.collapseGroupsForReopen()` 是遍历当前 `nodes`，对 `expanded == true` 的组调用 `onGroupHeaderClick()`，也就是**模拟一次用户点击来播折叠动画**，而不是把状态清零。`NotificationOverlayView.animatePanelOut()` 和 `resetHiddenState()` 都会走这条路径。

这条路径的问题：

- `onGroupHeaderClick()` 在 `isLaidOut()` 不成立时会跳过 `motion.begin()`，只改布尔值，`StackMotionPort` 的旧 `from` / `pending` / 组背景和预览状态可能仍在；
- 多个组展开时逐个调用会反复 `motion.begin()`、取消上一段过渡；
- 收起、列表刷新、View 复用、动画结束回调交错时，偶尔会带着中间状态重新打开；
- 只把动画设为无动画不能清掉这些残留状态，所以仍可能偶发异常。

原生对照：`GroupExpansionManagerImpl` 用 `mExpandedCollections`（`Set<EntryAdapter>`）保存权威状态；`setGroupExpanded()` 只改集合并通知监听者。`NotificationStackScrollLayout.setIsExpanded(false)`（以及状态栏状态变化路径）会调用 `collapseGroups()` 清空集合。它不依赖某个 View 是否还在、是否已布局或动画是否播完，因此重新打开时一定从折叠态开始。

（`GroupExpansionManagerImpl.mExpandedGroups` 字段只在 dump 中读取，当前实现实际以 `mExpandedCollections` 为准。）

后续实现方向（在阶段 5 的旧列表路径和旧 `expandedGroups` 状态清理完成后再做）：

- [ ] 新增独立 `GroupExpansionStore`，以稳定组 key 保存展开集合；用户点击先更新 store，再由 store 驱动视图。
- [ ] `TreeRow.bind()` 每次从 store 读取展开态，不沿用 View 上次绑定留下的 `expanded`。
- [ ] 面板收起时只调用一次 `store.clear()`，并以幂等、非动画的方式直接提交折叠终态（清理 group motion 的 `pending` / `from` / owner，直落最终几何、标题层、背景层和预览状态），不再用 `onGroupHeaderClick()` 模拟用户收起。
- [ ] 面板隐藏期间的 `submitTree()` 不能重新带出已清空的展开态；组删除/重建时同步清理 store，避免旧 key 残留。
- [ ] 不要直接复用原生的 `mExpandedCollections` 共享状态，否则会同时影响原生通知中心；只复制其“模型持有状态”的结构。
- [ ] 单元测试覆盖 store 的展开/清空/重复清空/组删除；真机重复验证：展开多个组后快速关闭再打开、动画中关闭、隐藏期间刷新列表、组增删后重新展开。

## 阶段 7：我们列表会触发但尚未移植的触摸 / 动画

范围：只列我们这个通知列表实际会触发的触摸、动画；不把 HUN、Shelf、锁屏等无关部分算进来。

### 7.1 AnimationEvent / StackStateAnimator 仍只是最小子集

当前 host 只会生成：

- [ ] 已接：`REMOVE`
- [ ] 已接：`REMOVE_SWIPED_OUT`
- [ ] 已接：`HIDE_SENSITIVE`
- [ ] 已接：`VIEW_RESIZE`

还没接的原生事件 / 触发分支：

- [ ] 新通知出现的 `ADD` 动画。
- [ ] 更新通知引起的位置 / 高度 / 内容变化动画（`CHANGE_POSITION` 等）。
- [ ] 清除全部通知的原生 Clear All 动画。
- [ ] `GROUP_EXPANSION_CHANGED` 事件：目前组展开/收起走单独的本地 `StackMotionPort` 路径。
- [ ] `TOP_PADDING_CHANGED`（顶部 inset 变化）。
- [ ] `ACTIVATED_CHILD`、`DIM`、`GO_TO_FULL_SHADE`。
- [ ] 完整的 `AnimationEvent` 队列、filter 合并、delay 计算和原生调用顺序。
- [ ] 横滑删除后的退场仍是本地 `ValueAnimator`：没搬原生 `performRemoveAnimation` / transient view 机制；退场曲线是 `FAST_OUT_SLOW_IN` 的本地等价，不是原生完整动画链。

### 7.2 组展开/收起还有未搬的内部变换

已修复并真机确认：

- [x] 子卡玻璃背景的 super scale。
- [x] 组展开/收起时子卡背景与 content 同步缩放。
- [x] 组收起导致不可滚动时的同轮回顶。

还没有完全搬的：

- [ ] 预览 → full content 的 TransformState / ViewTransformationHelper 变换：目前 `GroupPreviewMotionPort` 还是本地逐帧改 alpha、translation；原生会话通知的 title `NotificationTopLineView.TextView ↔ HybridConversationNotificationView.title` 的 `TransformState.transformViewFrom/To` 还没接；当前会话 title 只是按实测位移 44px 的近似。
- [ ] 组根背景的完整 stacking 动画：现在用实测的 groupElement/group-default 曲线拟合 height/translation；未完整搬 `NotificationStackingInfoCalculator` 及各 stacking 分支；不同组大小、尾部数量/位置的处理仍不能说逐值原生。
- [ ] 组折叠态和收起态重叠阴影：之前用户反馈的“旧子卡边界透到下一张独立通知”仍未解决（曾暂搁置）。
- [ ] GroupHeader、组 APP 图标之外的组内元素：组数量角标等没有完整迁；组头一些颜色/布局仍是本地组合，不是完整原生 wrapper。

### 7.3 触摸手势归属还没完全原生

目前是：

- [ ] `TreeRow` 本地处理按压缩放、长按、横滑删除；
- [ ] `BounceScrollView` 本地处理滚动 / fling / overscroll；
- [ ] 最近补的越界拉伸、最小纵向手势转交也是本地实现。

还没有搬的：

- [ ] `NotificationStackScrollLayout` 的完整 `TouchHandler`。
- [ ] `NotificationSwipeHelper` 的完整拖拽判定 / 取消 / 速度计算。
- [ ] 原生 `customOverScrollBy` 的完整手势状态机。
- [ ] 原生触摸 ownership、取消链和滚动/拖拽/组展开之间的完整仲裁。

以上边界目前只能算“本地近似已覆盖”，不是完整原生：

- [ ] 多指触摸。
- [ ] 动画中途反向 / 连续点击。
- [ ] 拖动中途变成滚动或删除。
- [ ] fling 中途组收起 / 展开。
- [ ] 滚动中删除、补位与 clamp 的并发。
- [ ] 长按 / 按压缩放和组动画衔接的其它分支。

### 7.4 其它列表会触发的交互

- [x] RemoteViews 通知：布局显示、原生外边距、长按进入模态（包括模态原布局/增高）、按钮 PendingIntent、横滑、删除、更新均已真机验证；完整 `MiuiNotificationCustomViewWrapper` 仍未搬。
- [x] 系统模板媒体样式已迁入 TreeRow；`SpecialRow` 已删除，小米原生、最简、系统模板三种媒体样式都在新卡片容器中。媒体图标变化、删除释放、样式切换重建还未单独验证。
- [ ] “不重要通知”：当前是临时并回主列表，不是原生 Fold 页面；原生聚合入口 / `showingFold` 页面未实现，这部分不属于触摸动画，但会影响列表行为。
- [ ] QuickSettings 的 notification bounds 360ms 裁剪动画：尚未搬；我们左侧列表没有 QS 部分，所以之前没有做，但它不属于 NSSL 行动画本身。

### 阶段 7 优先级建议

1. [ ] 组预览 → 展开的 TransformState 内容变换（视觉差异最直接）。
2. [ ] 新通知 ADD、通知更新、Clear All 的 AnimationEvent 动画。
3. [ ] 完整 TouchHandler / SwipeHelper / customOverScrollBy 的手势归属。
4. [ ] 组 stacking / 收起叠影。
5. [ ] RemoteViews 完整 wrapper 补齐；剩余系统模板媒体样式迁入。

## 阶段 8：修改模态窗口结构，靠近原生方向，解决衔接式玻璃卡片短暂消失的问题

目标：从当前自建的 `ModalHost` 窗口和临时 View 包装，逐步靠近原生 `ModalWindowView` / `ModalWindowManager` 的窗口生命周期与状态组织，解决长按源卡片缩小 → 模态展开、以及模态收起 → 列表衔接过程中，玻璃卡片单帧或短时消失的问题。不再继续靠叠加延迟、alpha、blur 或动画 flag 应急。

此前排查已知：

- 五色层标确认缺玻璃时各层 View 仍在（ModalHost、frameLayer、ModalNotificationRow、ModalContentView、NotificationBackgroundView），并不是整张模态卡没出现；
- 问题 sporadic，同一套几何/层级下不同卡片都可能命中，现象更像是玻璃背景或窗口 Surface 的呈现时序，而不是固定布局缺失；
- 原生 `ModalWindowView.onWindowFocusChanged()` 在窗口聚焦后创建 `SurfaceSyncGroup`，把源通知行的 root Surface 和模态行的 root Surface 加入同步，并在事务应用回调里再隐藏源行、设置模态行 alpha 并启动入场动画；当前复刻路径走的是自建 `OnPreDraw → startEnterModalAnimation → host.post 隐藏源行`；
- 之前尝试过的 attach 前提前 blur、attach 回调再 blur、取消 outlineAnimating、把 startEnter 延后等均未稳定解决，不能把这些当结论。

后续工作：

- [ ] 对照原生 `ModalWindowView`、`ModalWindowManager`、`ModalControllerImpl`，重新梳理模态窗口生命周期、焦点门控、窗口 Surface 与源行/模态行的衔接顺序；确认哪些可以完整搬、哪些受当前控制中心窗口结构限制。
- [ ] 评估并接入 `SurfaceSyncGroup`：等待源行和模态行的 root Surface 就绪后，再执行源行隐藏、模态行显示和入场动画，而不是依赖 `OnPreDraw` / `post` 的帧猜测。
- [ ] 检查独立 `ModalHost` 的 attach/focus/首帧提交，以及收起时源行恢复与模态窗口移除的时序，覆盖进入和退出两个方向。
- [ ] 用同一套复现方式覆盖基本卡、Inbox、按钮、回复、进度、媒体、无 nativeState/RemoteViews 等模态类型，记录正常/掉玻璃时的同步回调时序差异。
- [x] 正式提交前清理本轮留下的诊断代码（五色层标、`modal enter frame` / blur environment 日志、SDF 高度锁定、`getGlassBackgroundView` 诊断 getter、无调用方的旧 `applyToModalRow` 等），不要把诊断当修复。
- [x] 旧列表路径已清；仍待清理的旧模态路径见 5.1，避免在旧模态生命周期未清时动模态结构。

### 阶段 8 实施步骤

目标是把“新模态”改成自己的窗口生命周期，而不是继续挂在 `NotificationOverlayView` 的 `managed*` / `manageLayer` 共用状态上。按 1→4 顺序做。

#### 第 1 步：斩断旧 ManageLayer 的出口

- [x] 删除 `createModalCopy()` 最后的 `createRow(item, false)` 兜底：拿不到 `ModalNotificationRow` 就记录日志并退出，不再落进 `ManageLayer`。
- [x] 删除 `enterManageMode()` 中 early-return 之后的旧分支：
  - `useModalPort` 已恒 false，整块删除；
  - 旧 grow、pills、layer 创建全部删除。
- [x] 删除 `ManageLayer`、`manageLayer`、`manageExiting`、`manageGrowAnim`、`manageExitAnim`、`managedRow`、`managedPills` 等旧字段和 `finishManageExit()` 旧路径。
- [x] 保留并改造成 modalHost-only 的入口：
  - `cancelManageMode()`、`dismissManageFromOutside()`、`completeManageExitForNewTouch()`；
  - `exitManageMode()` / `exitManageModeAnimated()` 的 `modalHost != null` 分支。
- [x] `isManaging()`、`isManageExitingNow()` 只检查 `modalHost` / `modalHostExiting`，不再看 `manageLayer`。
- [x] 做完这一步，新模态只剩一条创建路线。

#### 第 2 步：把共享状态收成一个独立的 Modal Session

- [x] 新增 `ModalHostSession`（或内部静态类）持有当前散在 `NotificationOverlayView` 里的状态：`item`、`sourceRow`、`modalRow`、`host`、`frameLayer`、`windowManager`、`port`（`ModalWindowViewPort`）、`exitMode`、`afterExitAction`、`orientation`、IME 跟踪与小窗 morph 状态。
- [x] 把 `managedModalPort`、`managedItem`、`managedMiniBar`、`managedBodyContentView` 等共享字段移进 session。
- [x] `NotificationOverlayView` 只保留 `modalSession` 一个入口；`OverlayController` 不再通过 `cancelManageMode()` 之类的旧语义操作模态，而是调用明确的 `dismissModalForPanelClose()`。
- [x] 每个新模态结束后 session 置空，不把上一次状态带给下一次。

#### 第 3 步：窗口结构向 `ModalWindowView` 靠拢

- [x] 当前结构是 `WindowManager 窗口 → ModalHost FrameLayout → modalHostFrameLayer → ModalNotificationRow + miniBar + menu slot`；原生 `ModalWindowView` 自己就是模态根布局，内部统一持有 `mModalRow`、`mMenuView`、`mMiniWindowBar`、`mContentView`，并负责 measure/layout、焦点、窗口生命周期和动画状态。
- [x] 已把 `ModalHost` 抽成专用于模态窗口的 `ModalWindowHostView`，由它自己持有 `contentLayer`、`modalRow`、`miniWindowBar`，窗口几何优先从根 View 取当前模态行；后续仍需按 `ModalWindowView` 把 menu/content/动画生命周期收进该根。
- [x] 先做结构镜像：字段、子层关系、onMeasure/onLayout、进入/退出状态机；已核对原生 `ModalWindowView` 没有覆写 onMeasure/onLayout，自身只用默认 FrameLayout 行为，根 View 的 focusable/focusableInTouchMode 已按原生 init 对齐；`ModalWindowViewPort` 现在仅作为根 View 持有的实现端口，菜单、小窗、进入/退出动画入口及生命周期调用都由 `ModalWindowHostView` 统一持有和转发。
- [x] 清掉 `ModalWindowViewPort` 里旧的 ManageLayer 注释依赖；菜单槽位由 `ModalWindowHostView` 创建并持有，进入/退出动画调用通过根 View 转发。

#### 第 4 步：用原生焦点 + SurfaceSyncGroup 解决阶段 8 的玻璃缺帧

- [x] 当前路径 `WindowManager.addView → OnPreDraw → applyModalWindowBlur → startEnterModalAnimation → host.post 隐藏源行` 只保证代码执行顺序，不保证源通知行和模态行的 Surface 已提交；五色层标已证明 View 层都在，缺的更像是 Surface 呈现时序。
- [x] 对齐原生 `ModalWindowView.onWindowFocusChanged(true)`：窗口获得焦点后请求焦点、做窗口切换 → 创建 `SurfaceSyncGroup("modal_shade_sync_group")` → 把源通知行 root Surface 和模态行 root Surface 加入同一同步组 → `markSyncReady()` → 等同步事务完成后再隐藏源行、显示模态行并启动入场动画。
- [x] 用窗口焦点而不是 `OnPreDraw` 作为入场门控；去掉 `host.post` 隐藏源行和 attach 前提前设置 blur 的兜底。
- [x] 给同步回调加超时兜底，避免极端情况下模态卡住。
- [x] 退出方向核对原生：`ModalWindowView` 只在进入的 `onWindowFocusChanged` 使用 `SurfaceSyncGroup`；退出保持 `exitModal` 动画完成 → `onBeforeComplete` 恢复源行 → 移除模态窗口，继续用 `modalSourceHidden` 防止列表状态提前显示源行。
- [x] 原生焦点 + SurfaceSyncGroup 已接入；测试确认模态进入正常，不再依赖 `OnPreDraw`/`host.post` 猜测时序。

#### 阶段 8 过程中发现并修复的回归

- [x] 模态初始位置偏右：`updateModalHostGeometry()` 改为读取按压缩放后的源行屏幕坐标；改用模态进入前保存的 `managedBaseRowLeft` / `managedBaseRowTop` 后修复。
- [x] 长按过渡闪现标准大小卡片：列表刷新时 `StackViewStatePort.applyToView()` 会把 TreeRow 的 press scale 写回 1；现在 state 应用不再写 scale，按压缩放始终由按压动画持有，模态接管时读到的是缩小后的比例。

## 验收清单（每阶段）

- [ ] `:app:testDebugUnitTest`、`:app:assembleDebug` 通过。
- [ ] ADB `install -r` 成功，重启 SystemUI 后 PID 正常。
- [ ] 普通通知点击/长按/横滑删除/纵向滚动/越界拉伸。
- [ ] 通知组展开收起、折叠预览、组标题栏/箭头/空隙带触摸。
- [ ] 收起组下方独立通知无截断；反向、滚动中、删除补位无回归。
- [ ] 最简媒体：图标来源/大小、点击、长按、切换歌曲更新、删除。
- [ ] 模态、回复、子通知菜单和模态不回归。

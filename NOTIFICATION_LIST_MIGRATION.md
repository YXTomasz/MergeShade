# 通知列表原生结构迁移任务

目标：以本设备 SystemUI / MIUI APK 反编译结果为依据，尽量完整接入或移植原生通知列表的结构、状态和行为；保留控制中心接入与已有用户功能。类的具体职责和可复用性须通过源码追踪确认。

- [ ] 1. 追踪 NotificationStackScrollLayout 的创建、依赖、控制器绑定、生命周期和通知子视图来源；对照控制中心窗口接入，评估实例复用或独立实例的可行性。
- [ ] 2. 追踪通知 collection、NotificationEntry、过滤、排序、分组、列表构建及 MIUI 介入点，明确数据到视图的接口。
- [ ] 3. 追踪 ExpandableNotificationRow、NotificationContentView、row/content binder、MIUI 模板和 wrapper，逐项对照已有移植。
- [ ] 4. 追踪 NotificationChildrenContainer 和 MIUI 扩展，迁移原生分组结构及展开、测量、裁剪、动画。
- [ ] 5. 追踪 StackScrollAlgorithm、ViewState、StackStateAnimator、AnimationFilter 及其依赖，迁移状态、布局和动画链。
- [ ] 6. 追踪滚动、滑动清除、展开、长按管理、RemoteInput、小窗、点击及控制中心触摸分发，保留对应功能和原生调用链。
- [ ] 7. 逐项衔接控制中心 attach/detach、面板状态、几何/裁剪、配置、通知操作、历史与通知中心切换；明确 DataStore.Item 与原生对象的映射及逐步退出方案。
- [ ] 8. 按原生类、字段、分支、资源和调用顺序核对已迁移、近似及未迁移部分；设备上的实际操作测试由用户执行。

阶段顺序：先完成第 1 项追踪并记录证据和依赖，再确定可行接入方式与后续迁移顺序。不要把单条通知模板的复用视为整套原生列表已经迁移。

## 第一项：宿主与渲染链静态追踪（进行中，2026-12-23）

以下路径均相对于工程根目录，行为 smali 静态证据，并非设备运行时验证。

1. `work/smali_sysui2/com/android/systemui/shade/ShadeViewProviderModule_Companion_ProvidesNotificationStackScrollLayoutFactory.smali:10` 从 `NotificationShadeWindowView.requireViewById(0x7f0b0877)` 取已有的 `NotificationStackScrollLayout`。资源转储中该 ID 为 `notification_stack_scroller`。这是从已有通知窗口查找视图，尚未追到该视图的 XML inflate 源及其所有父节点。
2. `shade/NotificationPanelViewController.smali:7869,7910` 的 `onFinishInflate()` 调用 `NotificationStackScrollLayoutController.setUpView()`。
3. `statusbar/notification/stack/NotificationStackScrollLayoutController.smali:218` 构造器接收列表 View、NotifPipeline、NotifCollection、GroupExpansionManagerImpl、NotificationSwipeHelper.Builder、隐私/锁屏/heads-up/配置等大量系统依赖；`setUpView()` 在 1735 绑定 controller，在 2103 调用 `initView`，在 2254 注册 attach 状态监听，在 2272 调用 `NotificationListViewBinder.bindWhileAttached`。具体监听器的注册和清理仍须继续追踪。
4. `statusbar/notification/init/NotificationsControllerImpl.smali:273-315` 将 MiuiNotificationListener 和 NotificationRowBinderImpl 接入 pipeline 初始化对象，以 NotificationListContainer 创建 ShadeViewManager，并把其 viewRenderer 赋给 RenderStageManager。
5. `statusbar/notification/collection/ShadeListBuilder.smali:3329-3388` 渲染阶段经 RenderStageManager 取 renderer，使用 NodeSpecBuilder.buildNodeSpec 和 ShadeViewDiffer.applySpec 更新视图树。
6. `statusbar/notification/collection/render/RootNodeController.smali:17,253,283` 提供添加、移动和删除子节点，移动调用 stack 的 changeViewPosition；`ShadeViewManager$viewRenderer$1.smali:11,53` 通过 NotifViewBarn.rowMap 按 key 查找 ExpandableNotificationRowController，组控制器使用 GroupEntry.mSummary。
7. 模块侧 `MergeShadeModule.java:31-34,64-75` 在 SystemUI Hook 监听器并观察控制中心插件；`OverlayController.java:236-319,649-674` 在插件窗口添加模块 NotificationOverlayView，刷新调用 DataStore.snapshot 和 setItems。此宿主与原生 NotificationShadeWindowView 是不同窗口树，互通细节仍需验证。

初步判断：原生列表 View 是现有通知窗口树及 controller、pipeline、row renderer 共同维护的对象；不能只调用其构造器就得到完整列表。将已有 View 换父容器可能影响原通知窗口、控制器、绑定和生命周期；独立实例则需解决控制器注入、renderer 单目标及 row 视图父子关系。两条方案均未验证，不能提前认定可行。

待完成：定位 XML 与实际父树；逐一追踪 attach/detach 和 binder 清理；沿初始化链确认 NotificationListContainer 来源及 renderer 所有权；核实 row inflate 与注册；分析控制中心宿主布局/触摸约束及两种接入方案的冲突。这些完成前第 1 项不打勾。

## 实验渲染阶段（2026-12-23）

- [x] 加入独立 stack 宿主及首批状态组件：StackAmbientStatePort、StackViewStatePort、StackScrollAlgorithmPort、StackNodePort、NotificationStackHostPort。
- [x] 以通知 key 保持节点和行对象，支持新增、移除、顺序调整、内容重绑；布局算法按测量高度计算纵坐标，状态对象应用到 View。
- [x] 利用现有 OverlayController / NotificationOverlayView 生命周期接入，复用 DataStore.snapshot、点击和顶部 header 的清除全部、历史等外部接口。
- [x] 添加默认关闭的「实验性通知列表」设置，重启 SystemUI 后选择此路径；关闭后走原路径。
- [x] 生成新 APK 并由用户在设备上验证基础渲染（已确认）。
- [ ] 完整追踪并接入原生数据管线、组节点、行绑定、状态算法、动画和交互。

依据：原生 stack/ViewState.smali、ExpandableViewState.smali、AmbientState.smali、StackScrollAlgorithm.smali 与 collection/render/RootNodeController、ShadeViewDiffer 的结构。当前仅实现独立宿主最低限度的几何状态和按 key 更新，非逐分支完整移植。原生状态字段、算法、资源及 binder 仍有大量缺失；目前内容仍来自 DataStore.Item，简单文本行是临时诊断界面，不替代最终通知行。原生通知窗口及现有列表的默认路径不被迁移操作改变。未操作设备。Java 全源编译通过；Gradle :app:assembleDebug 已成功，APK 位于 app/build/outputs/apk/debug/app-debug.apk。设备渲染仍未验证。

## 第二阶段：原生通知数据树与行内容绑定（2026-12-23）

- 用户已确认上一阶段的基础渲染正常。
- [x] 在 `NodeSpecBuilder.buildNodeSpec(NodeController,List)` 执行成功后读取它收到的实际列表。`NativeListBridge` 只读复制 NotificationEntry（mSbn、mRanking、key）、GroupEntry（mSummary、mUnmodifiableChildren）和 BundleEntry（children）的结构，不持有原生 row View。捕获失败会清除旧快照，实验路径改用备用列表，标题明确显示来源。
- [x] `DataStore.parseItem` 提取为原有 snapshot 与原生 Entry 共用的解析函数；实验列表由实际 pipeline SBN/ranking 构造 Item，保留 summary 和原生顺序，不再按包名重组或自行排序。现有默认路径仍沿用原来的快照、排序及 summary 过滤。
- [x] `StackEntryModel` 表达根节点和子节点；`NotificationStackHostPort` 按稳定 key 更新根节点与组内子节点，保留组展开状态。Group/Bundle 暂时用诊断组容器表示，未移植 NotificationChildrenContainer 状态和动画。
- [x] 通知内容复用现有 `NativeCardFactory -> MiuiClassicTemplateFactory` 的 contracted 内容绑定路径，以及 `NativeViewWrapperLite`、`ListNotificationRow`。工厂失败继续使用基础文本行。尚未移植原生 RowBinder 的完整生命周期、所有通知类型及其交互。
- [ ] 用户在设备验证「原生列表」来源、实际分组关系、增删更新、内容绑定及旧路径回退。

当前未接入最终 NodeSpec 的非通知节点（原生媒体控制器、section header、onboarding 节点），也未接入 native row 的隐私状态、展开/滑动/管理控制器、StackStateAnimator。原生源是进入 NodeSpecBuilder 的通知数据树，不是最终绘制的完整视图树；诊断组容器仅用于验证数据结构，后续需替换。

构建与安装：Gradle :app:assembleDebug 成功；ADB install -r 已返回 Success。尚未重启 SystemUI 或进行设备交互验证。

设备静态调试：root shell 已确认，实验开关为 true。已重启 SystemUI（PID 4703 -> 19865）；新进程日志确认 native list hook installed、native list capture active: roots=0（首次空数据树）、captured listener、overlay attached、refresh: 4 items。未见捕获失败日志；实际显示的原生节点数量、卡片和组交互仍需用户验证，现有 refresh 数量是监听器快照数量。

## 当前执行计划（2026-12-23，滚动更新）

已完成：实验宿主和基础渲染（用户验证）；原生通知数据树 Hook 与已有 contracted 内容绑定接入（构建、安装、SystemUI 初始化已验证）。后者的组、排序及实际界面仍待设备交互验收。

| 顺序 | 状态 | 剩余任务 | 验收证据 |
|---|---|---|---|
| P1 | 进行中 | NotificationChildrenContainer 的子行状态、可见数量、测量、布局、展开比例、裁剪与 MIUI 扩展；替换临时组容器，保留原生组关系 | 折叠/展开、添加删除组内通知时，高度、可见项、位置与原生规则对应 |
| P2 | 进行中 | 补全 ViewState / ExpandableViewState / AmbientState、StackScrollAlgorithm 与 MIUI injector；滚动、间距、Z、可见区域及原生 section 节点 | 布局和可见性由状态链驱动，比较原生分支及滚动表现 |
| P3 | 进行中（前置接口） | StackStateAnimator、AnimationFilter、AnimationProperties、动画事件与状态过渡；组动画、单条进出、移位 | 插入、删除、重排、组展开的动画终点与状态正确，无残留 |
| P4 | 待做 | 完善原生 row/content binder 的生命周期、展开内容、wrapper，媒体及 section/其他节点 | 普通、进度、富通知、媒体等分类按实际绑定路径工作 |
| P5 | 待做 | 对接原生 swipe、滚动、展开、长按管理、RemoteInput、点击、小窗及隐私状态 | 每项操作有对应原生接口和设备验收，控制中心联动无冲突 |
| P6 | 待做 | 数据及节点渲染所有权、attach/detach、配置/尺寸、旧路径替换及兼容性 | 全流程稳定、原生缺口逐项核对，旧实现退出须有证据 |
| P7 | 待做 | 原生逐类逐分支核验、回归和已知差异清单 | 列出已移植、部分、未移植；构建安装后按用户实际交互验证 |

实施决策：用户已授权继续实施、复用经核对的现有实现。每一阶段先读本设备反编译证据，完成可运行的独立增量，构建、ADB 安装、重启 SystemUI 并查 logcat；用户提供触摸/滑动等实际操作反馈。P1 的具体资源、状态和测量分支以本设备 smali 为准，后续若实际结构差异出现则修订计划。禁止把诊断行或局部实现标为完整原生移植。
### P1 第一批：独立子通知状态容器

- [x] 将临时组内 LinearLayout 替换为 NotificationChildrenContainerPort；子节点按 key 保持，折叠超出限制的子行 INVISIBLE/alpha=0（保留附着），展开继续复用原有卡片内容绑定。
- [x] 普通组折叠/展开 3/10，bundled 普通组折叠 5，Bundle 折叠/展开 0/50。依据 NotificationChildrenContainer.smali:392-465、1454-1573；普通组的 bundled 标志借助 NotificationEntry.isBundled()（NotificationEntry.smali:246-305）。debug bundle、低优先级、锁屏/heads-up、手势展开分支待接入。
- [x] 子行位置、测量高度、透明度和底部裁剪由各自 StackViewStatePort 描述；间距资源来自 initDimens$3、getIntrinsicHeightAosp、updateState、updateChildrenClipping。4dp 子行间距、8dp 普通 divider、2dp bundle divider、MIUI 13dp 展开顶部和 26dp 折叠底部为本设备资源转储值，运行时优先查资源。
- [x] 摘要 Entry 保留组身份和标题，存在子行时不再生成独立 contracted 摘要卡片；折叠子行显示单行诊断预览（依据 ExpandableNotificationRow.getIntrinsicHeightAosp / NotificationContentView.getMinHeight(false) 的 HybridNotificationView 最小高度分支）。
- [ ] 真正 HybridNotificationView、原生组头/资源绑定、MIUI 展开比例与动画、过渡堆叠、父行 actualHeight/clip 驱动、低优先级/锁屏/heads-up 及 debug 子行上限均未完成。当前诊断单行的实测高度不是原生 HybridNotificationView 的精确值；组头仍为调试 UI。
- [ ] 用户设备验收：普通组折叠保留最多三条单行预览、展开最多十条完整内容、组内增删时无重复/残留/空白空位，Bundle 若存在，折叠无子行、展开恢复子行。

证据：work/smali_sysui2/com/android/systemui/statusbar/notification/stack/NotificationChildrenContainer.smali:392,430,1143,1215,1454,2231,5215,6210；NotificationChildrenContainerInjectorImpl.smali:236,304；同目录上级 row/ExpandableNotificationRow.smali:4438,4704；row/NotificationContentView.smali:2447。P1 尚未结项。

P1 本轮部署：Gradle assembleDebug 成功，ADB install -r Success，SystemUI PID 19865 -> 24278；新进程日志显示 native list hook installed、首次捕获 roots=0、overlay attached、refresh: 3 items，未在筛选日志中发现 native list capture failed 或 FATAL EXCEPTION。实际分组与渲染尚待用户测试。

### P1 第二批：对接原生分组展开控制器与折叠子行数据（2026-12-23）

- [x] NativeListBridge 在 Entry/StackEntryModel 中追加 NativeRowStatePort，弱引用 NotificationEntry 或 BundleEntry，按需经 mRowController.getView() 或 BundleEntry.row 获取原生行，不移动/挂载原生 View。
- [x] 展开状态经 ExpandableNotificationRow.isGroupExpanded() 读取 GroupExpansionManagerImpl；点击组头通过真实 EntryAdapter 调用 setGroupExpanded(adapter, boolean)，检查 row/parent 有效性，之后重读原生状态。Hook setGroupExpanded 原方法执行完成后触发模块列表刷新；原生与实验列表共享展开状态。原生 row/adapter 尚不可用时保留临时本地展开状态，不能视为完整原生结构。
- [x] 折叠子行经 shouldShowPublic()/getShowingLayout().getSingleLineView() 读取实际 HybridNotificationView 已绑定标题/正文，采用 getViewHeight(3,false) 或 mMinSingleLineHeight 作为诊断行最小高度。Hook HybridNotificationView.bind 后经已有防抖调度刷新。公开内容分支无单行 View 时不退回私有正文；未绑定且不需要公开内容时继续沿用原实验预览。现阶段不搬移原生 View，不复制其图标、样式、文本 span 和变换。
- [ ] 原生组头/真实 HybridNotificationView 结构及 Binder、MIUI 展开动画、实际高度/裁剪过渡、优先级/heads-up/锁屏/敏感内容和 debug bundle 分支仍未迁完；P1 保持进行中。整个列表的隐私处理在后续 P5 继续补齐，不把单行读取当成完整隐私实现。

静态证据：row/ExpandableNotificationRow.smali:4234,5130,6261,15501；collection/render/GroupExpansionManagerImpl.smali:402,461；row/NotificationContentView.smali:2447,2591；row/HybridNotificationView.smali:111,336,344；collection/EntryAdapter.smali 的 getParent/getRow 接口。

设备验证：Gradle :app:assembleDebug BUILD SUCCESSFUL（31s），ADB install -r Success；SystemUI PID 24278 -> 29825。新进程日志确认 native list hook、native group expansion hook、native single-line bind hook 全部安装；overlay attached、native single-line preview active: height=55、refresh: 9 items。日志观察到 native group expansion: requested=true actual=true 与 requested=false actual=false，两次均随后刷新。所筛选的日志未见 FATAL EXCEPTION 或 hook 失败。以上证明接口在当前设备已实际运行，画面、行数、交互及原生状态同步的最终验收仍由用户操作确认。
### P1 第三批：容器自身组头、资源参数与父行裁剪接口（2026-12-23）

上一批用户反馈“检测正常”，原生组控制器/折叠子行接口基础交互通过。P1 仍未整体完成。

- [x] NotificationChildrenContainerPort 自己持有 header 与 attachedChildren，头和子行分开管理，消除 TreeRow 外置组头与子容器的结构割裂。
- [x] NativeRowStatePort.GroupLayout 从真实 NotificationChildrenContainer/MIUI injector 读取 mChildPadding、mDividerHeight、mCollapsedHeaderMargin、mAdditionalExpandedHeaderMargin、mCollapsedBottomPadding，读取稳定展开态 getMaxAllowedVisibleChildren()、showingAsLowPriority()、原生 MIUI mGroupInfo 及可用头部区域高度。原生状态不稳定或容器未就绪时仅使用对应的本地稳定上限/资源回退；低优先级展开交互尚未移植。
- [x] 分离 intrinsicHeight 与 actualHeight；更新所有 attachedChildren 的位置状态（包括超出可见范围的子行），仅可见项计入内在高度；加入稳定折叠低优先级 header-only 分支。组头与 MIUI 展开头区域只计一次，实际模块行的测量高度仍由原有内容渲染决定。
- [x] StackViewStatePort.HeightTarget -> TreeRow.applyHeightAndClip -> NotificationChildrenContainerPort.setParentHeight，按父行实际高度减去子容器上方内容及底部裁剪确定子行可见底边，部分可见行更新 clipBottomAmount，嵌套组继续传递；不读取原生通知面板的视口高度。当前只接通稳定状态的裁剪接口，后续 StackScrollAlgorithm/StackStateAnimator 需驱动动态值。
- [ ] 真实原生组头 View/Binder（含 Compose bundle header）、完整 HybridNotificationView、精确原生 intrinsic height 各类型、拖拽展开 fraction、过渡态可见性/MIUI 背景和图标动画、低优先级交互、锁屏/heads-up 分支尚未完整迁移；诊断头部 UI 继续保留且原生头部空间只在可读取时作为参考值。
- [ ] 用户设备回归：普通组折叠/展开，组头数量/文字、组内末行与下一根节点间距、超限项隐藏、连续收展、嵌套或 Bundle（若存在）、折叠后删除/新增通知，确认无截断、覆盖和空白。低优先级或特殊组的实际原生行为仍待验证。

静态证据：NotificationChildrenContainer.smali:340,348,369,1143,1215,1454,4168,4564,5165,5215,6210；NotificationChildrenContainerInjectorImpl.smali:236,304,796,985。仅迁移已接入的稳定状态逻辑，不宣称完整等价。

构建/设备：Gradle :app:assembleDebug BUILD SUCCESSFUL（29s），ADB install -r Success；SystemUI PID 29825 -> 1773，native list/group/single-line hook 已初始化，captured listener，当前筛选的日志无 FATAL EXCEPTION 或 hook failed。新版本实际组头、子行绘制和 parent clip 仍待用户打开控制中心后验证。
### P1 第四批 / P3 动画前置接口（2026-12-23）

用户明确要求：因触摸行为尚未迁移，涉及通知数量增减的操作验收先搁置，不阻塞结构迁移。该部分转入 P5 手势及清除接口完成后的 P7 联合回归；不把未测试项目标为通过。上一批设备日志（PID 1773）确认 native group layout active: divider=22 padding=11 limit=3，4 次原生展开/折叠请求与实际状态一致，单行高度 55，9 items 刷新；没有看到筛选范围内的 FATAL EXCEPTION。

- [x] StackAnimationEventPort 按设备原生 NSSL 事件产生分支接入 Google 样式 group expansion changed (type=10, 360ms) 与 MIUI GroupExpandingEvent (0x2725, 550ms)、GroupCollapseEvent (0x2726, 550ms)。AnimationFilterPort 保存原生事件的 alpha/height/topInset/Y/Z/scale 标志，MIUI 展开不设置通用 height 标志。
- [x] AnimationPropertiesPort 合并当前事件 filter 及最大 duration；StackStateAnimatorPort 持有 pending events/当前动画/当前显示状态，计算目标和显示状态独立；原生组状态改变时触发事件，动画从当前帧开始，刷新目标变化时重定向，detach 时取消。
- [x] StackViewStatePort 支持复制状态与真实显示边界；StackStateAnimatorPort 通过模块本地帧时钟驱动 Y/alpha/height/topInset 状态，NotificationStackHostPort 与 NotificationChildrenContainerPort 共用该状态驱动。根行和子行布局保留动画需要的边界，实际高度传至子容器裁剪；动画结束收敛至目标值。MIUI 展开事件的组容器 actualHeight 使用单独本地插值适配，未当作普通 height filter。
- [ ] 此次只是动画事件和几何接口的初步实现，不是完整 StackStateAnimator/MIUI PhysicsPropertyAnimator：当前使用 ValueAnimator 与原生 FAST_OUT_SLOW_IN（无法读取时用等价路径插值）驱动已接入的通用几何，未移植 MIUI 逐属性物理参数、Z/scale 驱动、组背景/图标与 contracted/hybrid 内容变换、延迟/中断的原生属性标签、增删节点动画、用户拖动 fraction。每帧本地 requestLayout 的成本和动画实际效果尚未验收。
- [ ] P1 仍未完成，P2/P3 需要继续迁移完整 ViewState/AmbientState/StackScrollAlgorithm、动画事件处理及原生物理动画；P5 保留触摸、拖拽、清除、增减通知交互。P7 回归补测此次搁置的卡片增减、连续中途反转、动画期间通知更新、嵌套组及裁剪。

静态证据：NotificationStackScrollLayout$1.smali:1054-1153（事件及分支）；NotificationStackScrollLayout$AnimationEvent.smali LENGTHS/FILTERS；AnimationFilter.smali combineFilter/reset；StackStateAnimatorInjector.smali:1263-1452（groupExpand/collapse events/容器集合）；ExpandableViewState.smali:27、521；ViewState.smali:541、1833、2268；NotificationChildrenContainer.smali:5215、6210；NotificationChildrenContainerInjectorImpl.smali:405（背景动画仍待迁移）。

构建/设备：Gradle :app:assembleDebug BUILD SUCCESSFUL（26s），ADB install -r Success；SystemUI PID 1773 -> 10918，native list/group/single-line hook 初始化成功、初次 list capture；筛选日志无 FATAL EXCEPTION。本版本动画运行及画面尚未由用户确认，用户要求暂缓依赖触摸的验收。
### P2 第一批：ViewState / ExpandableViewState 分离与真实滚动视口适配（2026-12-23）

上一版本 PID 10918 日志确认 GroupExpandingEvent 10021 与 GroupCollapseEvent 10022 均实际开始、结束（550ms），组状态同步及刷新继续正常；日志不是动画视觉或物理参数验收。

- [x] StackViewStatePort 仅保存基础 x/y/z、scale、alpha、gone/hidden；新增 ExpandableViewStatePort 保存行 height、clipTopAmount、notGoneIndex、location、headsUpIsVisible、hideSensitive、inShelf 与模块 bottom clip，明确 resetViewState、copy、applyToView 的职责。动画 driver 已改用 ExpandableViewStatePort，接入 Z/scale 值的通用插值（尚无对应原生特殊状态驱动）。
- [x] StackAmbientStatePort 增加 scrollY、viewport 高度、topPadding、stackY、stackTranslation、contentHeight、正常非 doze getInnerHeight 计算，以及后续 HUN/keyguard/privacy 的状态边界；真实输入由现有 BounceScrollView/host 读取，不借用原 shade 窗口高度或重复平移。
- [x] StackScrollAlgorithmPort 改为 resetViewStates -> 收集非 GONE 根节点 -> 全树 notGoneIndex -> currentY/currentExpandedY -> stable clipping。通知组的 attached child（含 INVISIBLE）按原递归逻辑编号；位置保留 host content 坐标，显示裁剪时转换至实际 viewport 坐标，避免与 ScrollView 重复扣 scrollY。
- [x] 从本机资源转储核实并接入 bundle_divider_height=2dp、bundle_expanded_divider_height=6dp、notification_divider_height=8dp、config_clipNotificationScrollToTop=true；相邻 Bundle 任一展开时采用 expanded gap。section/footer 节点还未接入，不虚构该类节点。
- [x] host 在 ScrollView 滚动/overScroll 回调重算 display-frame clipTopAmount/location，稳定不透明且未 pin 行使用 running clip boundary；部分显示的行局部裁剪，完全高于视口的行 hidden。底部由现有 ScrollView 裁剪，现有外部 header clip 保持独立，防止重复 inset。根行的高度、裁剪、location、inShelf/hideSensitive 标志与普通 Z 边界接到 group container 子行。
- [ ] 完整 P2 尚未实现：Shelf、Heads-up/动态岛/pulse、keyguard/doze/敏感通知的实际状态输入及 alpha/Z/位置分支、MIUI spring/folme、分区/媒体/footer 节点、真实 native intrinsic height/width 与滚动控制器所有权均待迁移。hideSensitive 仅保留状态接口，不能声称实际遮盖。当前几何以模块测量高度为准；视口为现有 ScrollView 的物理边界，非原生 NSSL stack/scrim/padding 控制器。
- [ ] 后续 P7 验收追加滚动经过视口顶部的隐藏/局部裁剪与返回、首尾可见通知、Bundle 边界间距、嵌套全树索引与动画过程中滚动。用户要求继续搁置依赖触摸/增删卡片的测试。

静态证据：ExpandableView.resetViewState$1.smali:1613；StackScrollAlgorithm.smali:375,565,704,1581,2213,4061,4131,4168,4213；StackScrollAlgorithm$StackScrollAlgorithmState.smali；AmbientState.smali:664；NotificationStackScrollLayout.smali:7862,7878,7940,7950；NotificationChildrenContainer.updateState:6210（parent hideSensitive/location/inShelf）；miuisysui_res_dump_now.txt:9016,15296,15298,29713。未将仅建立字段的分支标记为已实现。

构建/设备：Gradle :app:assembleDebug BUILD SUCCESSFUL（26s），ADB install -r Success；SystemUI PID 10918 -> 16612，native list/group/single-line hooks 已初始化、captured listener，当前筛选日志无 FATAL EXCEPTION。新版本尚未打开控制中心，viewport 日志和实际画面待后续验收。
### P2 第二批 / P4 特殊根节点前置（2026-12-23）

用户反馈：展开的完整卡片在半透明收起时切换为不同的折叠子行内容。根据 TreeRow.updateGroupVisibility -> setGroupPreview -> bindContent，当前在几何动画开始前就切换 contracted/compact 内容，属于已知未迁移的内容变换缺口，而非最终目标。上传的录像读取接口返回授权错误，本轮依据代码和 logcat 判断，未声称观看录像。后续 P1/P3/P4 必须补原生 HybridNotificationView/contracted wrapper 内容变换、保留旧内容直到正确过渡时机、alpha 与真实子行状态动画联动，回归快速收展与中断时内容一致性。根据用户要求本轮继续其他结构，不阻塞。

- [x] NativeListBridge 从 NodeSpecBuilder.buildNodeSpec 的实际返回 NodeSpecImpl.children 捕获根节点顺序；对普通通知/组/Bundle 逐层比较实际 native row 与 NodeController.getView() 身份和子节点数量，匹配成功才合并非通知根节点；不匹配保留已验证的 pipeline-only 树，不丢弃通知。
- [x] NativeSpecialNodePort 弱引用真实非通知 NodeController，类型区分 section/media/onboarding/unsupported；读取实际原生 View 可见性而非人工按通知类别推断。StackEntryModel 保留特殊节点与顺序，特殊节点不计入普通通知数量和清除计数。
- [x] SectionHeaderNodeControllerImpl/SectionHeaderView.mLabelView 已绑标签接入独立诊断 section 行；算法中 section 作为 transparent 边界，不占据普通卡片裁剪遮挡边界，并接入 Bundle 紧邻 section 的 native gap 例外。section header 实际设备是否启用取决于原生 NodeSpecBuilder，不额外虚构分区。
- [x] MiuiMediaNotificationControllerImpl.topMediaData 的 notificationKey/token 对接本模块 existing DataStore listener snapshot；仅在原生媒体节点 visible 且真实媒体通知 key/token 匹配时，按真实节点位置复用原有媒体卡片（MIUI/Android/minimal 配置），清除旧卡根 RowTouch，保留媒体专用操作，媒体进度 ticker 接入 lastItems，删除/替换卡释放 mediaRefs。hook setVisibility/access$setTopMediaData 调用完成后触发防抖刷新。
- [ ] onboarding/unknown 节点已识别但暂不渲染（无伪造操作）；section 点击/清除，原生 Compose/section Binder、实际 MiuiMediaHeaderView 与 MediaData-only/无匹配通知分支、媒体滑动/暂停恢复等原生控制器逻辑、真实 Shelf/Footer 与 MIUI 历史/折叠入口还需迁移。当前媒体卡片为模块已有实现，非完整原生媒体视图；未声称视觉或交互等价。
- [ ] P7 后续测试：原生媒体出现/消失、同包多会话切换、无媒体状态无空节点、section 可见开关及顺序、普通组未受特殊节点影响、媒体播放进度/操作及触摸分发。用户暂缓依赖触摸及增删通知的验收。

原生证据：NodeSpecBuilder.smali:23,68,88,198,277,315,396（实际 Spec 根/子节点）；NodeSpecImpl.smali controller/children；ExpandableNotificationRowController.smali:451 getView；SectionHeaderNodeControllerImpl.smali:31,39；SectionHeaderView.smali mLabelView、161 isTransparent；MiuiMediaNotificationControllerImpl.smali:494,502,572、access$setTopMediaData；MediaData.smali notificationKey/token；StackScrollAlgorithm.smali:565,4213。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL（26s），ADB install -r Success；SystemUI PID 16612 -> 24408。启动日志 native media state hooks installed、native node spec active: special=1 sections=0 media=1、overlay attached、stack viewport active: height=2136 topPadding=244 bundleGap=5 expandedGap=15 clipTop=true、native single-line preview active: height=55、native group layout active: divider=22 padding=11 limit=3、refresh: 11 items。筛选范围内未发现 native spec validation/初始化失败或 FATAL EXCEPTION。证明节点捕获和列表初始化运行，本设备当前 Spec 无 section，媒体实际可见/操作未验收。

### P2/P4 范围修正及 P1/P3 内容过渡（2026-12-23）

用户明确：HyperOS 媒体卡片属于独立专属模块，不纳入通知列表迁移；保留 MergeShade 原有媒体卡片效果。此前 P2/P4 的原生媒体节点绑定及相关待办、验收要求作废，下面的范围优先。

- [x] 移除 MiuiMediaNotificationControllerImpl/topMediaData 专属控制器读取、hook、原生媒体会话匹配；NativeListBridge 只接受普通通知和通知列表自有 section/affordance 节点，其他控制器直接忽略。
- [x] StackEntryModel.withModuleMedia 从模块既有 listener 数据和媒体 pin 顺序独立插入模块自有媒体节点，避免普通通知叶节点重复。NotificationOverlayView 的既有 createRow 路径保留各媒体样式、播放控件和进度 ticker；不迁移 HyperOS 专属媒体布局/绑定。新 host 的通知根手势尚未对接，实验路径下不启用旧 RowTouch，按钮及进度的实机回归仍待验收。
- [x] NotificationContentViewPort 分离当前 content type 和 transformation-start type；组展开/收起期间保留旧内容，按 StackStateAnimatorPort 的 generation/progress 过渡。隐藏目标行在收起时仍显示原展开内容而非马上换成单行预览，动画端点才清理旧内容；目标测量高度排除保留的旧 View。对已知 public 或无法确认原生行私密状态的内容不保留旧 View。
- [ ] Native NotificationContentView 的 wrapper transformTo/From、真实 Hybrid 结构、图标文字几何变换、完整公共内容绑定及 MIUI 弹簧分支仍待迁移。当前内容切换为本地双内容透明度过渡，并非原生 wrapper 动画一比一实现；需实机检查快速反转/裁剪/收起内容一致性。
- [ ] 下一批继续通知列表自有节点（section/footer/shelf）和状态分支；不追踪 HyperOS 独立媒体模块。后续 P7 仅回归模块既有媒体样式、媒体去重及通知列表互不干扰。组折叠/展开及通知增删等手势测试继续按用户要求暂缓。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL (28s)，ADB install -r Success，SystemUI PID 24408 -> 1076。新进程日志 native list/group/single-line hooks installed、native node spec active: special=0 sections=0 ignored=1（独立节点已排除）、native list capture active、captured listener、plugin hooks installed。筛选未见 FATAL EXCEPTION；有 System resource release 警告，未确认与模块有关。新版控制中心尚未执行实际打开/组过渡/媒体操作验收，不能据此认定视觉正确。

### P1 第五批：独立原生 HybridNotificationView 单行预览（2026-12-23）

- [x] 增加 `SingleLineViewBinder.bind(SingleLineViewModel, HybridNotificationView)` 的只读观察 hook：将原生实际下发的 `SingleLineViewModel` 以弱引用 key 关联到原通知行自己的 `HybridNotificationView`，并在 bind 完成后安排列表刷新。没有把原生行 view 从原父容器拿走。
- [x] `NativeRowStatePort` 可按当前显示 layout 的 `getSingleLineView()` 取得同一原生 view 对应的模型；`NotificationStackHostPort` 的折叠组子行预览优先用 `nativeSingle.getContext()` 按原生实际 Hybrid 类型选择 layout（`notification_2025_hybrid`、`notification_2025_hybrid_conversation`、`notification_2025_hybrid_metric`），新 inflate 独立 view，再调用本机 `SingleLineViewBinder.bind` 完整绑定模型。文字/会话/度量各分支由原生 binder 处理，不再手填原生 preview 的 title/body，也不移动原 notification row 的 view。
- [x] 仅在模型、inflate、绑定均成功且即将显示的内容类型匹配时把该 view 当作 `SINGLE_LINE` 选择；测量高度仍读原 `NotificationContentView.getViewHeight(3,false)`。若模型尚未被 hook 捕获、资源/绑定失败，则显式退回原来的诊断 TextView（不是原生 Hybrid），并保留原有空文本处理及 privacy 边界。
- [ ] 本批只覆盖“组折叠子行的单行预览”独立视图；没有迁入 `NotificationRowContentBinderImpl` 的完整生命周期、view 缓存/复用，也没有把 `NotificationContentView` 的原生 wrapper Transform 或组展开/收起的 Hybrid 内容切换补完。根通知、展开后的完整卡片仍是模块内容工厂/诊断行；组头仍为诊断 TextView。本批不能视为 P1 或整个 Hybrid 结构完成。
- [ ] 需用户实机验证：展开控制中心后看普通组折叠子行的真实 Hybrid 布局、标题/正文、间距及点击；再展开/收起、切换含会话或 Metric 的通知。筛选日志 `MergeShade`，成功应出现 `native single-line view active: ...`，失败为 `native single-line view unavailable`（堆栈），同时确认没有重复/错位/复用残留。

证据：`SingleLineViewInflater.inflateSingleLineView` 使用 0x7f150202/0x7f150203 主题和 0x7f0e034d/034e/034f 三种 layout；`NotificationRowContentBinderImpl$Companion.smali:4920-4928` 调用 `SingleLineViewBinder.bind`；`SingleLineViewBinder.smali:7-17,384-490` 对 Metric/Conversation/普通 `HybridNotificationView` 分别绑定，普通/会话不经过旧的三参数 `bind` 分支时仍会进入本批新增的 `SingleLineViewBinder` hook。模型只来自已经存在于本机进程的原生对象，未反推或复制私有文案。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL (7s)，ADB install -r Success，SystemUI PID 8725 -> 20378。新进程日志 `native single-line bind hook installed`、`native single-line view-model hook installed`，其余 native list/group hook 已初始化；当前筛选未见 FATAL EXCEPTION。安装后控制中心未打开，日志只有 `native list capture active: roots=0`，因此新 inflate/native bind 的实际执行和视觉尚未验证，不能把 hook 安装成功当成功能通过。

实机核对（2026-12-23 21:53，用户已打开控制中心并多次展开/收起；adb 截图 `../work/mergeshade-native-hybrid.png`、`../work/mergeshade-native-hybrid-2.png`）：日志 21:49:09 先出现 `native single-line preview active: height=55`，随即出现 `native single-line view active: HybridNotificationView`，后续多次 `native group expansion requested=... actual=...` 和 `stack group animation start/end` 成功，未见 `native single-line view unavailable` 或 FATAL。证明独立 Hybrid 的 inflate 与原生 `SingleLineViewBinder` 绑定在本机执行；普通 Hybrid 分支得到的是 `HybridNotificationView`。截图可见 `Android 系统(2)` 组头的两条预览文字确实分成原生 title/text 两个 TextView，UI dump 中资源 id 为 `notification_title` / `notification_text`、高度 55。  
**但这还不是应完成的结果**：两条预览只有透明背景上的白字，没有原生通知行的卡片/圆角/背景与正确容器 clipping；原因可从截图直接看出，也对应原生 `NotificationChildrenContainerInjectorImpl.groupChildBackgroundViews` 与 `ExpandableNotificationRowInjector.getAnimatedBackground()` 那一整条背景状态链尚未搬。组头仍是诊断 TextView（深色直角条），整组没有原生卡片轮廓。因此本批只能记为“Hybrid 内容 view 已执行的原生中间态”，绝不能记为组视觉通过；下一批需要从原生子行背景视图/状态及其测量、裁剪接入，而不是继续给预览文字调颜色或间距。

### 独立通知列表与 SystemUI 结构一致性核对（2026-12-23）

结论：**当前独立列表不是 SystemUI 的同构实现，只是“模块自建宿主/行/容器外壳 + 已捕获原生数据 + 部分原生状态、事件、资源与内容 binder 的混合中间态”。** 不能把已接入若干同名状态或已调用原生内容 binder 当作结构、逻辑已与 SystemUI 一样。

- 宿主和行：`NotificationStackHostPort extends ViewGroup`、`TreeRow extends LinearLayout` 是模块自己的 view；没有实例化/绑定原生 `NotificationStackScrollLayout`、`NotificationStackScrollLayoutController`、`ExpandableNotificationRow`、`ExpandableNotificationRowController`，也没有原生 row 的 attach/detach、内容生命周期和子 view 所有权。
- 内容 view：`NotificationContentViewPort extends FrameLayout` 是模块选择器，只在模块 view 之间切换及做本地 alpha 过渡；它不是 `NotificationContentView`。折叠组预览已能 inflate 独立 `HybridNotificationView` 并调用 `SingleLineViewBinder.bind`；其他内容仍经 `NativeCardFactory` / `NativeViewWrapperLite` / `ListNotificationRow`，并非原生 `NotificationContentView` 的完整 child/wrapper/transform 链。组头仍是诊断 `TextView`。
- 组容器：`NotificationChildrenContainerPort extends ViewGroup` 只有模块 header、模块 `TreeRow` 子行、部分稳定布局/裁剪计算和原生组事件参数；不是 `NotificationChildrenContainer` 加 MIUI injector 的完整背景、header、divider、可见数量、测量、过渡和动画链。
- 状态/布局：`StackViewStatePort` / `ExpandableViewStatePort` / `StackAmbientStatePort` 只覆盖已选字段；`StackScrollAlgorithmPort` 只有简化 reset/位置/顶部 clipping 分支，缺原生 `StackScrollAlgorithm` 的 shelf、HUN、keyguard/doze/敏感、section/footer 与完整可见性/几何分支。没有搬原生 `ViewState` 的全部字段、订阅和 apply 行为。
- 动画：`StackStateAnimatorPort` 是单个模块 `ValueAnimator` 驱动部分几何属性的简化实现，不是原生 `StackStateAnimator` 的事件队列、属性标签、取消/重定向、wrapper/背景/图标动画及 MIUI 物理动画；`NotificationContentViewPort.applyContentState` 是本地透明度过渡，不是原生 `TransformableView.transformTo/From`。
- 数据与交互：原生 `NodeSpecBuilder` 和 `NotificationEntry` 数据已只读捕获，但列表由模块 `StackEntryModel` + `DataStore.Item` 重建；原生 collection/render 所有权、行 controller 生命周期、触摸分发、滑动清除、展开、长按管理、RemoteInput、小窗及控制中心事件链尚未迁移。`NotificationStackHostPort` 目前不是、也不能称为原生列表本身。

因此按用户“完整复刻的完成标准”：P1、P2、P3 仍是进行中且不少只是部分移植；P4 的完整 row/content binder、P5 的交互控制器、P6 的主数据/生命周期和旧路径退出仍未完成。当前可保留为独立实验列表的增量开发基线，但任何“与 SystemUI 一样/已完整复刻”的说法都不成立。

### 对路线与 todo 的核对（2026-12-23）

用户已确认继续 Codex 的“独立于旧实验列表”的实现路线。独立 host 本身可以作为迁移载体，但不能因为叫“原生列表”就视为原生结构已经复刻；判断仍以最终接入/搬运了哪些原生类、状态、分支、生命周期为准。当前 todo 的**方向**与“尽量原生复刻”一致：P1 指名 `NotificationChildrenContainer`，P2 指名 ViewState/算法，P3 指名 StackStateAnimator/AnimationFilter，P4–P6 保留 row binder、交互 controller、数据/生命周期。这是正确方向，比旧 `toggleGroup`/自绘动画强。

但 todo 目前还不是一份足够可靠的“原生复刻验收清单”，风险有三点：

1. 顶层第 1 项（复用原实例 / 创建独立原生实例 / 按原生结构移植的可行性）仍没有结论；当前选了独立 host 的自建外壳后继续做 P1–P3。作为实验载体无可厚非，但必须把原生 NSSL/row controller/数据所有权的去向保留为必须回答的前置项；否则容易长期停留在“更精致的自建列表”。
2. 有两套并行状态：文件开头的第 1–8 项仍全部 `[ ]`，下面的 P1–P7 有 `[x]`/进行中且不断滚动。二者没有统一映射，容易将“接口完成”误读为“复刻完成”。每个完成项都应绑定原生类/字段/分支证据和剩余缺口。
3. P1 当前清单低估了已经实机暴露的缺口：只接入原生 Hybrid 内容 view 不够，`groupChildBackgroundViews`、`getAnimatedBackground()`、背景状态/裁剪和原生组头仍决定画面是否成立。它们应作为 P1 的强制剩余项，不能继续以“视觉近似/已知问题”关闭。

建议把每个 P 项的完成闸门统一为：**原生来源（类、方法、字段）→ 已搬分支 → 仍未搬分支 → 可复现验证证据**；并增加“路线/实例所有权”前置闸门。只有原生状态/布局/动画/交互链已经接入或完整搬运，才能勾选；没有证据时只可标“进行中/部分”。在用户还没有明确选择“永久独立 host + 逐类搬运”并接受它与原生 NSSL 实例的差异前，不应把自建 Port 结构称为最终目标实现。

### “视觉和触控一模一样”的可行性边界（2026-12-23）

不能承诺按当前独立 host 路线继续就能做到与原生视觉、触控一模一样。理论上若把原生 `NotificationStackScrollLayout` 及其 `StackScrollAlgorithm`、`StackStateAnimator`、`ExpandableNotificationRow`/content wrapper、组成、输入分发控制器、数据生命周期、测量和裁剪全量按同一调用顺序移植，可能达到很接近甚至等价；但那已接近重写整个原生列表，而不是当前“独立宿主 + Port 类”的轻量接入。当前宿主改变了父容器、测量/布局所有者、动画驱动和事件分发入口；这些会改变坐标、裁剪、动画时序、触摸命中/拦截和状态中断行为，仅靠相同的资源值和部分状态字段无法保证像素和触控等价。

要“一模一样”，最稳妥的是实际取得并复用原生 NSSL/row controller 及其原生事件链，让原生类自己负责测量、布局、动画和触摸；独立 host 只能保留为实验/过渡实现。若坚持独立 host，则最多以“完整移植后的高保真实现”为目标，不能预先声称像素级和触控级完全一致，必须逐场景和原生对照验证。当前连背景都没有成立、P5 触摸也尚未接入，离这个目标很远。

### P1 第六批：原生 NotificationBackgroundView 背景尝试与回退（部分结论被第七批纠正，2026-12-23）

上一批实机截图显示只有原生 Hybrid 内容、没有卡片背景。本批先按原生状态来源补背景，随后被运行时证据否定，不能把尝试记为完成：

- [x] 从原生子行读取 `ActivatableNotificationView.mBackgroundNormal`，用其 context 新建独立 `NotificationBackgroundView`，复制实际 `mBackground` 的 ConstantState 并调用 `setCustomBackground`，再同步 tint、圆角、alpha、可见性、裁剪与重叠字段。`NativeRowBackgroundPort` 只给背景 view 和内容 view 提供 bounds，不移动原 row 的 view。
- [x] **运行时核查发现子行背景当前不可见**：日志 `native row background active ... content=HybridNotificationView ... visibility=8 alpha=0.0/1.0`；即原行 `mBackgroundNormal` 是 GONE，透明克隆也被设为 GONE，前面的“补背景”没有产生可见卡片。  
- [x] 转而尝试组 summary 行的 `mBackgroundNormal` 包住整个 `NotificationChildrenContainerPort`（组头+子行）。日志显示该对象 `visibility=0 alpha=1.0 tint=0 drawableAlpha=255 corner=11.0/11.0 drawable=GradientDrawable`，但它的 `GradientDrawable.getColor()` 为 `ColorStateList{mColors=[0]...}`、`getColors()=null`，且原生 row 的根 `getBackground()=null`。即本机此刻读到的这个背景 drawable 本身完全透明；包上它并去掉诊断组头背景后（截图 22:09–22:11，`../work/mergeshade-groupbg5.png`、`../work/mergeshade-groupbg6.png`），画面只是组头深色底消失，仍没有卡片，属于视觉回退。
- [x] **已回退组级包裹与组头透明改动**：`NotificationStackHostPort` 再次直接把 `childContainer` 加回 TreeRow，诊断组头保留深色底；仅保留折叠子预览的 `NativeRowBackgroundPort` 实验包装（其源背景为 GONE，不产生可见效果）及诊断日志。不得把该回退称为背景迁移完成。
- [ ] 说明：上述只证明独立 host 从原 native row 读到的 `mBackgroundNormal` 是隐藏/透明，不能据此断言原生最终 UI 没有卡片；下一批必须继续从 `mShowNoBackground`、`getShowChildBackground()`、`updateBackgroundForGroupState()`、`updateBackgroundTint()` 及 `NotificationChildrenContainerInjectorImpl.groupChildBackgroundViews/groupChildBackgroundViewStates` 的真实调用顺序确认背景由哪个 view 哪一层绘制，再搬那一条，不要用猜的颜色补。
- [ ] 本批未完成原生组背景、背景动画、组头或背景生命周期迁移；P1 仍进行中。临时禁用模块试图取原生对照截图时，`cmd statusbar expand-settings` 未展示出原生通知控制中心；随后已 `pm enable` 恢复模块并重启。该尝试没有取得可用的原生对照截图。

设备/日志：经系统命令 `cmd statusbar expand-settings`（不是触摸手势测试）打开列表，日志确认 `native single-line view active`、子行/组 summary 的背景状态与截图；`refresh: 12 items` 持续出现且无 FATAL。回退并重新 `assembleDebug`、`install -r` 后，重启过程中 adb 连接反复丢失；设备最后一次可见时新 PID 19554 没有产生新的 MergeShade hook 日志，因此回退构建的最终加载/截图未验证。当前文档状态优先于任何“已通过”的推断，下一步需恢复连接后重开控制中心确认诊断组头回到旧状态，再继续定位真正绘制背景的那层。

静态证据：`ActivatableNotificationView.smali:21,720-773,147-165,1568-1688`；`ExpandableNotificationRowInjector.smali:1158-1167`；`NotificationBackgroundView.smali:58-180,510-724,937-987,1084-1155,1211-1239`；`ExpandableNotificationRow.smali:16056-16323`（`mShowNoBackground` / `updateBackgroundForGroupState`）、`:16210-16321`（按 group 状态隐藏/显示背景）；`NotificationChildrenContainer.smali:7836-7901`；`ExpandableNotificationRow$NotificationViewState.smali:1311-1470`。

### P1 第七批：确认 blur 分支并从原生初始化入口重建背景（2026-12-23）

第六批的“没有填充卡片就是不对/视觉回退”判断没有先检查原生 blur 分支，现予纠正：

- [x] 静态核对 `ActivatableNotificationViewInjector.initBackground()`：`MiuiBaseNotifUtil.isBackgroundBlurOpened(context)` 为 true 时调用 `setCustomBackground(0x7f08184c)`（`notification_heads_up_transparent_bg`），false 时才用 `0x7f08184f`（`notification_material_bg`）。本机运行时查到 `blur=true`，且 `notification_heads_up_transparent_bg` 的 shape solid 指向 `@color/transparent`。因此 `mBackground` 的 GradientDrawable `mColors=[0]`、画面没有实心卡片，是这条原生分支会产生的状态；它本身不能被当作“缺背景”。之前的“应该是卡片”判断撤回。
- [x] `NativeRowStatePort.wrapGroupWithInitializedBackground` 现在按原生 `initBackground` 的同一资源选择重建 `NotificationBackgroundView`（调用 `isBackgroundBlurOpened`，按名称解析 drawable，fallback 本机 0x7f08184c/0x7f08184f），不再直接复制隐藏态 row 已变成零色的 drawable，也不再用 `calculateBgColor` 手涂颜色。新背景再通过 `syncNativeBackgroundView` 同步源 row 的 `mTintColor`（当前为 0）、圆角、alpha/visibility、clip/overlap 等状态。
- [x] 重新接入组级包裹：`groupSurface` 包住 `NotificationChildrenContainerPort`；背景源可见时移除诊断组头的深色底（让它露出原生背景/透明状态），源隐藏时恢复诊断深色底。刷新时同步源状态。此前第六批的“已回退组级包裹”已被本批取代。
- [ ] 真机日志 `native group background initialized: resource=notification_heads_up_transparent_bg blur=true color=#0 drawable=GradientDrawable sourceVisible=0 drawableAlpha=1.0`，截图 `../work/mergeshade-groupbg9.png` 显示组头深色直条已消失、无实心背景，这与当前 blur 分支的状态一致。但没有取得未修改 SystemUI 的实际截图对照，不能据此宣布视觉通过。仍需补原生 blur 效果/outline/阴影和原生组头（当前仍是诊断 `TextView`），以及组展开状态下的完整背景/透明度链；`NotificationChildrenContainerInjectorImpl.groupChildBackgroundViews/groupChildBackgroundViewStates` 动画状态也未迁。P1 仍未完成。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 15778；日志 `refresh: 4 items`，无 FATAL。以上是通过系统命令 `cmd statusbar expand-settings` 打开后的截图/日志验证，未使用触摸手势测试。

### P1 第八批：组头改为原生 NotificationGroupHeader layout（2026-12-23）

- [x] 按 `NotificationChildrenContainerInjectorImpl.updateMiuiHeader` 的布局入口（`notification_group_header`，本机 0x7f0e035b）用 native 行的 context inflate 独立 `NotificationGroupHeader`；不再使用自绘 TextView 作为可见组头。`NotificationChildrenContainerPort.setHeader` 以同一个索引替换 header，旧 TextView 只留作 inflate 失败的回退。日志 `native group header active: NotificationGroupHeader`。
- [x] 组头 `group_info`（本机 `group_info` id 0x7f0b04f0）文案改为原生 `mGroupInfo` 的当前文本（如 `Android 系统(2)`），不再拼接本模块的“· 展开通知组 / 折叠通知组”后缀；原生 layout 自带右侧 `collapse_button`（0x7f0b0291）。原生只在按钮上设置 `mHeaderClickListener`，因此移除了先前设置在整块组头上的模块监听，仅 `collapse_button` 调用 `EntryAdapter`/GroupExpansionManager 的 `setGroupExpanded`，随后按原生状态刷新并让本 host 的动画事件生效（这部分点击路径仍属适配层，需再次实机点击箭头验证）。
- [ ] 没有调用/搬运原生 `GroupCollapseButtonViewBinder` 和 `GroupHeaderTextViewBinder` 的 MaterialState/ViewEffect 订阅；箭头旋转、视觉状态绑定、可见性/透明度过渡仍是布局默认态。没有迁移 bundle 的 Compose header；没有搬 `NotificationGroupHeader` 的 stacking/value 状态。它们是下一批仍需补的原生结构，不能宣称组头完整复刻。
- [x] 实机验证：ADB 截图 `../work/mergeshade-groupheader.png` 已看到原生组头文案与箭头图标，原诊断后缀不再出现。用户随后在 22:20:41–22:20:49 实际点击/触控多次，日志出现三组 `native group expansion: requested=true/false actual=true/false`、`stack group animation start/end: type=10021/10022 duration=550`，没有 FATAL；证明新组头的点击路由到原生组展开状态并完成刷新。只有折叠态截图，展开态视觉和箭头旋转仍未被截图验证。
- [x] UI dump `../work/mergeshade-ui7.xml` 曾确认实际节点为 `group_header`（当时 clickable=true）、`group_info` 文本 `Android 系统(2)`、`collapse_button`（clickable=true）；随后按 `updateMiuiHeader` 只在按钮设置 `mHeaderClickListener` 的逻辑移除了整块组头监听。新安装 PID 19073 的 UI dump `../work/mergeshade-ui8.xml` 为 `group_header clickable=false`、`group_info clickable=false`、`collapse_button clickable=true`，与原生点击目标一致。content-desc 未做展开态动态校验，仍不能当作原生 binder 的所有 MaterialState/ViewEffect 已迁。
- [x] 仅箭头点击的再次实机验证（22:22:52–22:22:54，PID 19073）：`native group expansion requested=true/false/true actual=true/false/true`，三次 `stack group animation` 均完整结束（最后状态 expanded=true）。展开态截图 `../work/mergeshade-arrow-expanded.png` 显示原生组头（`Android 系统(2)` + collapse_button）与两个完整子通知行；组头在折叠和展开截图里都是同一向上箭头，未观察到旋转（原生 binder 的动态 effect 仍未接，不能据此判定原生展开态是否应旋转）。展开后的子行仍是模块 `ListNotificationRow` 内容/背景（深色直角块），不是原生 `ExpandableNotificationRow` 的完整背景与过渡；背景状态链仍未完成。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 17241；日志确认 `native group header active: NotificationGroupHeader`、background 初始化及 `refresh: 4 items`，无 FATAL。截图和日志仅证明 view/布局和初始文案已接入，不证明点击行为、展开态视觉或完整组头状态链通过。

### P1 第九批：调用原生组头 MaterialState ViewBinder（2026-12-23）

- [x] 在独立 inflate 的 `NotificationGroupHeader` 上，按原生 `updateMiuiHeader` 的同一调用方式绑定 `GroupCollapseButtonViewBinder.bind(ImageView, ExpandableNotificationRow, NotificationMaterialStateInteractor)` 与 `GroupHeaderTextViewBinder.bind(TextView, ExpandableNotificationRow, NotificationMaterialStateInteractor)`；`ExpandableNotificationRow` 和 `notificationMaterialStateInteractor` 都是当前 native row/injector 的实例，不复制状态算法。
- [x] `NativeRowStatePort.bindNativeGroupHeaderBinders` 按三个参数的方法签名反射调用这两个原生 binder，并保留本 host 自己安装的 collapse_button 点击监听。未出现 `native group header binder unavailable`；新截图 `../work/mergeshade-headerbinder.png` 中，原生箭头周围已出现原生 binder 产生的胶囊/背景效果（此前只是裸箭头图标），说明 binder 的附加 view-effect 已作用到新 header。
- [ ] 这不等于组头所有状态已完整验证：`repeatWhenAttached` 在模块窗口里的长期订阅、展开/收起时的颜色/透明度/箭头状态变化还需要实机点击确认；bundle 的 Compose header、header stacking/value 及系统返回/锁屏等其他样式仍未覆盖。组展开后的完整子行仍走模块内容/背景，不属于本批完成范围。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 23630；初始 `refresh: 4 items`、`native group header active: NotificationGroupHeader`，无 FATAL。以上仅验证本机当前普通组头的初始绑定与截图，不等于完整组头像原生一样。

绑定后的稳定性核对（2026-12-23 22:31–22:33）：系统命令折叠控制中心再打开，组头仍为原生 `NotificationGroupHeader`，binder 胶囊效果仍在，未出现 `native group header binder unavailable` 或 FATAL。22:31:43 曾在重新打开后记录到一次无前置 `native group expansion` 日志的 `stack group animation start: type=10022 duration=550`；随后 22:33 用系统命令再次折叠/打开没有复现。该次动画的调用来源尚未定位（可能是隐藏期间原生展开状态变化后由 `bind` 的 `setExpanded` 触发），不能当作已解决，也不等同于原生动画链已完整。

绑定后用户实际点击（22:33:23，PID 23630）：`native group expansion: requested=true actual=true`，随后 `stack group animation start/end: type=10021 duration=550` 正常完成；截图 `../work/mergeshade-binder-expanded.png` 显示暗色主题下组头原生文字、带胶囊效果的原生箭头和展开后的两个子行。证明两个 MaterialState binder 没有破坏 collapse_button 点击或原生组展开状态；但这只是展开动作成功，不证明所有 MaterialState/ViewEffect 状态分支已正确。展开展示的两个子行仍为模块 `ListNotificationRow` 内容与直角深色背景，原生 `ExpandableNotificationRow` 的内容/背景/过渡链仍未迁。

### P1 第十批：读取原生背景/可见性状态（诊断，2026-12-23）

- [x] `NativeRowStatePort.logBackgroundState()` 只在状态变化时记录 `mBackgroundNormal` 的 visibility/alpha/tint、`mNormalColor`、`mShowNoBackground`、`mIsSummaryWithChildren`，用于确定展开后子行背景是否应显示。
- [x] 新安装 PID 27964、折叠态日志（22:34:34）：`showNoBackground=false visibility=0 alpha=1.0` 的组 summary 背景；两个折叠子行分别是 `showNoBackground=true visibility=8 alpha=0.0/1.0`。这确认折叠时显示的是 summary 背景，子行背景被 `mShowNoBackground` 链隐藏；不是“两个子行各自有一块卡片”。
- [ ] 还没有在展开态抓到上述诊断日志：需要用户在新构建里点一次 group header 的 collapse_button 展开并保持展开，再检查子行的 `mShowNoBackground/visibility` 是否由 native 状态变为可见，据此决定是否把 `NativeRowBackgroundPort` 套到展开子行。当前不能根据猜测去改展开子行的背景可见性。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 27964；22:34 折叠/展开测试后仍为折叠态，截图 `../work/mergeshade-bgdiag.png`，未见 FATAL。此批仅为诊断，未修改可见行为，也未完成 P1。

### P1 第十一批：展开组子行接入原生背景状态（2026-12-23）

- [x] 依据原生 `ExpandableNotificationRowInjector.getShowChildBackground()`（MIUI 样式下 `isGroupExpanded() || isGroupExpansionChanging()` 为 true 才显示）和 `ExpandableNotificationRow.updateBackgroundForGroupState()` 的子行分支，展开时子行 `mShowNoBackground` 应变为 false、背景可见。现在在 `TreeRow` 的展开/完整内容路径（`isGroupChild` 且不是折叠单行预览）首次显示时，把 `ListNotificationRow` 用 `NativeRowBackgroundPort` 包住并调用 `syncNativeBackground` 跟原生背景 visibility/alpha/tint 同步；仅包原生子行，不改变顶层行和组 summary 路径。
- [x] 为让原生背景透出，包装后把原有模块 `nativeRow` 的 `0xff26323d` 背景清零；若 native background 包装失败则恢复原深色底。折叠态仍走原有 `HybridNotificationView` 单行预览路径；未创建新 inflate/未改文字内容。保留 `fullSurface/fullSurfaceBase` 缓存，避免刷新时重复包 view/争抢父容器。
- [x] 展开态验证（构建 30648，22:37:33）：折叠时子行 `visibility=8`、`showNoBackground=true`，组 summary `visibility=0`、`showNoBackground=false`；通过一次性、非触摸的调试探针（`/data/local/tmp/mergeshade_expand_probe`，测试后删除并根据源码移除探针逻辑）调用现有 `onGroupHeaderClick` 后，原生日志为 `native group expansion: requested=true actual=true`。随后两个子行日志都变为 `visibility=0 alpha=1.0 showNoBackground=false summary=false`，组 summary 变为 `visibility=8 alpha=1.0 showNoBackground=true summary=true`。截图 `../work/mergeshade-childbg-expanded.png` 中组已展开，两个子行的模块深色直角底已经消失，文字落在原生 blur 分支的透明背景上。结合此前 `blur=true`/`notification_heads_up_transparent_bg` 分支，说明子行原生背景状态和 `mShowNoBackground` 门槛确已接通；这不是对展开动画的验证（首次 bind 时由探针触发，未产生完整 `stack group animation` 日志）。
- [ ] 即使通过，展开子行的内容仍是 `NativeCardFactory` + `NativeViewWrapperLite` + `ListNotificationRow`，不是原生 `ExpandableNotificationRow`/`NotificationContentView` 的完整 binder 和 wrapper；本轮不包含该迁移。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 29538 -> 30648（探针构建）-> 31663（移除探针后的干净构建）。干净构建安装并重新打开后为折叠态（子行 `visibility=8`, `showNoBackground=true`），`refresh: 5 items`，无 FATAL。展开态截图来自探针构建；实际用户触摸展开后的背景切换仍需复测。

干净构建的真实触摸复测（22:39:24，PID 31663，用户用 `ask_user_question` 确认“已展开并保持”）：日志 `native group expansion: requested=true actual=true`，`stack group animation start/end: type=10021 duration=550` 完整结束；两个子行的 background state 变为 `visibility=0 alpha=1.0 showNoBackground=false summary=false`，组 summary 变为 `visibility=8 showNoBackground=true summary=true`。截图 `../work/mergeshade-expanded-clean.png` 显示真实触摸展开后，子行已不再有模块深色直角底，而是当前原生 blur/透明背景分支，且无 FATAL。该结果验证了 P1 第十一批的展开子行背景状态路径；子行内容仍是模块 NativeCardFactory 路径，原生 `ExpandableNotificationRow`/`NotificationContentView` 完整 binder 仍未迁。

### P1 第十二批：顶层叶子行也接入 NativeRowBackgroundPort（2026-12-23）

- [x] 折叠日志中顶层叶子通知同样是 `visibility=0 alpha=1.0 showNoBackground=false summary=false`（例如「热点已启用」「Xposed 模块已更新」），说明此前只在展开组子行包 `NativeRowBackgroundPort` 不够一致。现在 `showFullContent()` 对所有非 group 的完整叶子行（顶层通知与展开组子行）统一用 `NativeRowBackgroundPort` 包住 `ListNotificationRow`、调用 `syncNativeBackground` 并透出原生背景；fallback 行仍保持模块外观；组 summary 仍使用自己的 group surface。
- [x] 新构建 PID 1178 截图 `../work/mergeshade-topbg.png` 显示顶层行的深色模块块已消失，文字显示在原生的透明 blur 背景上，组头/组 summary 状态正常；日志无 FATAL。用户在之后实机观察同一整体界面并反馈折叠/展开“正常”，未报告顶层行可读性、间距或层级异常；这作为用户对当前顶层透明背景的观察通过记录，但不是对所有主题/通知类型的视觉验收。
- [ ] 此改动尚未覆盖通知数量增减时的完整过渡（`mShowNoBackground` 的重算时机、折叠/展开动画期间的 alpha/transition、通知移除/重排）；当前只是静态/刷新/展开测试路径。子行内容仍是 `NativeCardFactory`/`NativeViewWrapperLite`，不是原生 `NotificationContentView` 完整 binder，故不能称 P1/P2 完成。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 1178；日志确认顶层及组 summary 的 native 背景状态被读取，refreshes 正常，无 FATAL。

### P1 第十三批：纠正折叠态组头可见性与展开点击（2026-12-23，用户反馈驱动）

用户先前的实际观察：折叠组展开前不应有“标题栏”和右边的小按钮；点击折叠状态的通知应直接展开。回查 `NotificationChildrenContainer.updateState`：`mGroupHeaderViewState` 的 `alpha` 由 `mChildrenExpanded ? 1 : 0` 决定（smali 7217–7233），折叠时 `mMiuiGroupHeader` 透明隐藏；用户描述与原生分支一致。

- [x] 修正 `TreeRow.updateGroupVisibility()`：只有 `expanded`（或没有可点击折叠预览的退化情形）才显示 native `NotificationGroupHeader`/旧 TextView；正常折叠且有子行预览时隐藏 header。折叠态不再保留标题文字、右侧箭头或为其预留头部空间。
- [x] 折叠态点击现在走展开：子行 `collapsedGroupAction` 指向父组的 `onGroupHeaderClick()`，折叠单行预览的 click 不再直接打开那条通知而是展开组；`childContainer` 自身在折叠态也接同一展开 click（空白区域），展开态移除其监听，完整子行仍可按原点击动作打开通知。展开后原生 header 才出现，`collapse_button` 仍负责收起。
- [x] 设备 `assembleDebug`、安装成功，PID 6023。22:43:59 起日志出现 `native group expansion: requested=true actual=true`，随后 `requested=false actual=false`，两条子行/组 summary 背景状态按折叠切换；截图 `../work/mergeshade-collapsed-noheader.png`（22:44，折叠态）确认 `Android 系统(2)` 标题与箭头已消失，只剩折叠子行预览文字，且无 FATAL。折叠态组头的旧截图/旧实现已于本轮纠正。
- [ ] 点击语义仍未逐分支照搬原生：目前“点折叠预览/childContainer 空白展开”是适配层接到 `GroupExpansionManager`，没有找到并调用原生 NSSL 的完整点击分发控制器；需真实触摸确认点击预览直接展开、展开后 child 点击、空白点击和返回/手势冲突都符合预期。截图只能证明折叠态头部隐藏，不能反过来证明所有触摸路径。
- [ ] 组头仅展开态显示、binder 在折叠/展开间隐藏恢复及扩展/收起动画暂未全面回归；上一批 top-level 行透明背景的观察仍需用户确认，其它 P1/P2 缺口不变。
- [x] 用户经 `ask_user_question` 实机确认（PID 6023）：“折叠无标题，点预览可直接展开，正常”。对应的 22:43:59 / 22:44:00 日志也记录 `stack group animation start/end: type=10021/10022 duration=550` 均正常结束。折叠态无标题栏/右侧按钮和点击折叠通知直接展开这两项由用户验收；这不是说所有触摸路径已完成，下面的逐分支触摸结构核对仍未做。

静态证据：`NotificationChildrenContainer.smali:7126-7233`（`mGroupHeaderViewState` alpha）、`:6013-6207`（updateHeaderVisibility 的 native header 切换语义）；`ExpandableNotificationRow.smali` 的组展开点击调用点 15033/15397 仅作定位线索，当前 host 使用 `EntryAdapter`/`GroupExpansionManager` 的已存在适配，不宣称完整事件分发已迁。

### P1 第十四批：折叠可见项判定顺序修正（2026-12-23）

- [x] 评审 `TreeRow.updateGroupVisibility()` 发现 `hasCollapsedPreview` 在 `childContainer.setChildrenExpanded(expanded)` 和 `setNativeLayout(...)` 之前计算，会读取上一状态的 `getMaxAllowedVisibleChildren()`；对低优先级折叠组（折叠 limit=0、仅原生 header-only 分支）可能错误隐藏 header 又没有可见预览。已改为先设置本轮的 native layout 和 childrenExpanded，再读取新的可见上限；同时要求 `children` 非空才视为有折叠预览。
- [ ] 本机当前通知列表没有可确认的低优先级组样本，未做低优先级实操验收；这次只纠正状态读取顺序，不声明低优先级交互已迁。普通折叠/展开路径重装后在 PID 8817 打开正常，日志无 FATAL，截图 `../work/mergeshade-lowpri.png` 证明普通折叠态仍为无标题；未重新做用户触摸回归。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success；新进程 PID 8817 启动、打开控制中心、refresh 正常，未发现异常。

### P1 第十五批：回退错误组头淡出，恢复折叠高度（2026-12-23，用户反馈驱动）

用户指出：收起组头时，折叠通知没有立刻回到原位置，标题栏在收起动画期间仍占位，动画结束后折叠通知突然上移填补。这是我们上一轮自创的“按动画进度淡入/淡出 header”改动造成的：为了淡出一直把 native header 设为 VISIBLE，而 `NotificationChildrenContainerPort` 的测量把可见 header 的高度算入了 headerRegion。

回查原生 `NotificationChildrenContainer.getIntrinsicHeight()`（smali 1143–1213）：只有 MIUI 样式且 `mChildrenExpanded == true` 时才把 `getGroupHeaderHeight() - mAdditionalExpandedHeaderMargin` 加到高度；折叠态根本不加组头高度。因而正确做法是收起开始时立刻不占高度，不能用“淡出期间仍占位”的本地猜测替代原生测量分支。

- [x] 回退组头 alpha 过渡代码（删除 headerFadeActive / headerFadeGeneration / applyNativeHeaderTransition 及其在 applyStackState 的调用）。`updateGroupVisibility()` 重新按 `expanded` 立即设置 native/fallback header 的 VISIBLE/GONE；折叠时有折叠预览则不占标题栏高度。保留此前确认的折叠隐藏标题、点击预览展开、展开后显示 header 的原生结构。
- [x] 重新构建安装，SystemUI PID 10149 -> 13741。用户用 `ask_user_question` 实际点箭头展开再点收起后确认：“已正常回位，没有跳动”。这次回滚修复了“动画结束后突然上移/标题栏占位”的回退；无新 FATAL。
- [ ] 这说明精确复刻不能用本地自创的淡出来覆盖原生高度/可见性分支；若要迁移原生 header 的 alpha/y 过渡，必须同时迁入原生 `ViewState` 的 alpha、translation、hidden 与 height 约束并验证收起全程，而不是让 header 继续占位。原生 ViewState/StackStateAnimator 仍未迁，P1 未完成。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success；PID 13741 新进程打开正常、refresh 正常，用户实机确认收起回位无跳动。

进一步静态核对：`NotificationChildrenContainerPort.onMeasure` 仍把 `header.getVisibility()` 的测量高度并入 `headerRegion`，这正是上一轮“淡出时占位”的来源；原生的 `getIntrinsicHeight()` 只看 `mChildrenExpanded`。后续若再做组头 alpha/translation 过渡，必须先让高度分支按 `childrenExpanded`（并保留低优先级/空组分支）而不是按 header 可见性计算，再迁 ViewState；在此之前不要重新启用本地淡出。

### P1 第十六批：组头高度所有权按原生 childrenExpanded（2026-12-23）

- [x] `NotificationChildrenContainerPort.onMeasure` 不再用 `header.getVisibility()` 无条件给普通组占 headerRegion：有 native layout 时以 `layout.headerRegion` 为基准，只有 `childrenExpanded`（以及低优先级 header-only 分支）才把测量 header 高度加入；这样即使未来按原生 ViewState 做 alpha 过渡，也不会因为组头淡出时仍可见而多占高度。此改动遵循 `NotificationChildrenContainer.getIntrinsicHeight()` 的 `mChildrenExpanded` 分支，静态行为对当前折叠/展开状态保持一致。
- [ ] 没有重新启用本地组头 alpha 淡出；要等 ViewState alpha/translation/height 一起迁完并从头到尾验收。低优先级 header-only 的情况只保留了条件分支，未取得可操作样本验证。当前普通折叠态截图 `../work/mergeshade-heightfix.png` 保持无标题、折叠预览正常；新 PID 15392，无 FATAL。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 15392；控制中心打开正常、刷新 6 items，无异常。

### P1 第十七批：在 childrenExpanded 高度归属上恢复组头淡入/淡出（2026-12-23）

- [x] 在第十六批高度归属修正后，重新启用组头 alpha 过渡：仅当本次组展开/收起事件的 `StackStateAnimatorPort.generation()` 匹配时，按共享 550ms 动画进度设置 native header 的 alpha（展开 `0→1`、收起 `1→0`）；不匹配则按 expanded 恢复最终可见性。普通折叠在动画结束后把 native header 设为 GONE，且 `onMeasure` 已不再由 header 可见性撑高。
- [x] 重新构建安装 PID 16423。用户通过 `ask_user_question` 实际展开/收起后确认：“淡出正常且收起回位无跳动”。这说明第三批尝试的原始问题（标题栏淡出期间仍占折叠高度）已用第十六批高度归属修正解决，而不是靠放弃 alpha；本轮保留该修正。
- [ ] alpha 仍由本 host 的 `StackStateAnimatorPort` 总进度驱动，不是原生 `ViewState` 的按属性/延迟/中断 Tag 驱动；`header.getAlpha` 已由该共享进度控制，但原生 `mGroupHeaderViewState` 的字段、y translation 和完整属性集尚未迁。组头低优先级 header-only 分支未实操验收；P1 仍未完整。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 16423；日志 `native group header active: NotificationGroupHeader`、refresh 正常，无 FATAL。用户完成真实触摸验收。

路线调整（2026-12-23 用户经 `ask_user_question` 选择）：当前组头/背景这条 P1 缺口阶段收束，下一阶段优先 **P4 原生 row/content binder**（继续把完整卡片的 `ExpandableNotificationRow` / `NotificationContentView` 结构、内容生命周期接入），之后再做 P2/P3 的 ViewState/StackStateAnimator 和 P1 的 overflow/bundle/低优先级等剩余特殊分支。P1 仍未标记完成；这只是下一步优先级。

### P4 第一批：row/content binder 现状核对（2026-12-23）

按用户选择开始 P4，先做源码/当前实现对照，不将已有模板复用当成完整 row/content binder：

- `ExpandableNotificationRow` 在当前独立 host 中仍由 `ListNotificationRow extends ModalNotificationRow` 承担，只是一个模块 view；没有原生 row 的 `mPrivateLayout` / `mPublicLayout`、`mContractedChild` / `mExpandedChild`、wrapper 设置及 row/content 生命周期。
- `NotificationContentViewPort` 是自定义 `FrameLayout`，只保存 selected/transformationStart view 和 type/generation；它不是原生 `NotificationContentView`。原生字段包括 `mContractedChild/mContractedWrapper`、`mExpandedChild/mExpandedWrapper`、`mHeadsUpChild`、`mSingleLineView`、`mCurrentVisibleType` / `mAnimationStartVisibleType`、public layout、wrapper transform 等（`NotificationContentView.smali:16-90`）。
- 当前 `NativeCardFactory.buildContent(ctx,item)` 确实调本机 `NotificationRowContentBinderInjectorImpl.buildBaseContent` 并 apply 返回的 RemoteViews，但只生成/挂载 **一个 contracted 模板 View**；`buildBigContent` 尚未接入独立 host。没有调用原生 `NotificationRowContentBinderImpl` 做异步 inflation、结果提交、取消/过期结果处理、view 缓存、wrapper 创建和 child 生命周期；`NativeViewWrapperLite` 仍是模块侧的轻量包装。
- 当前 `NotificationContentViewPort` 的组展开/收起过渡仍是本地双内容 alpha 过渡，不是原生 `NotificationContentView` 的 wrapper `transformTo/From` 或 `ViewState` alpha/animationStartVisibleType 流程。组行展开后显示的完整子行仍只是“模块 row + 原生 contracted 模板内容”。

下一步 P4 候选切入点（按依赖顺序）：先确定如何接入原生 `NotificationContentView` 的 contracted child/wrapper 结构和本地 row 的挂载关系；再迁 `NotificationRowContentBinderImpl` 的结果/缓存/取消生命周期、expanded child 与 wrapper transition；最后处理 public/heads-up/privacy 及 MIUI 模板分型。当前只完成审计，未新增代码；P4 仍待做。

### P4 第二批：原生 NotificationContentView / wrapper 依赖核对（2026-12-23）

- 原生 `NotificationContentView(Context, AttributeSet)` 可在构造器中建立 `NotificationContentViewInjectorImpl`、`HybridGroupManager` 等字段，但它需要 `setContainingNotification(ExpandableNotificationRow)`；它的大部分测量、可见性、`onContentUpdated` 和 wrapper transform 行为都回调这个原生 row。当前 `ListNotificationRow` 不是 `ExpandableNotificationRow`，不能直接作为依赖注入给它。
- 原生 `NotificationViewWrapper.wrap(Context, View, ExpandableNotificationRow)` 创建模板 wrapper；wrapper 的 `setHeaderVisibleAmount`、`setNotificationFaded`、`setContentHeight`、`transformFrom/To`、`updateExpandability` 等均继续依赖原生 row 或原生内容状态。现有 `NativeViewWrapperLite` 只是模块侧适配，不能等同于这个 wrapper。
- 因此 P4 的首个阻塞点不是 RemoteViews 模板本身（`NativeCardFactory` 已调用本机 `NotificationRowContentBinderInjectorImpl` 的 contracted 构建），而是：`NotificationContentView`/wrapper 要求一个真正的 `ExpandableNotificationRow` 和它的 `EntryAdapter`/layout state。下一步需要在“以真实原生行为契约实现一个原生 row 承载层”与“把原生 content view 挂到已存在 row 的受控实例”之间做设计选择；在此之前不能靠换一个 View 类型冒充完整 binder，也不能把 `NativeViewWrapperLite` 称作原生 wrapper。

本轮只补充依赖核对，没有修改代码；P4 仍未完成。

### P4 第三批：两条原生 row 路线的实现差别（2026-12-23，用户要求说明）

- **A 独立原生 row 路线**：用 `ExpandableNotificationRow(Context, AttributeSet, UserHandle)` 新建独立实例，按原生 `RowInflaterTask$RowAsyncLayoutFactory` / `setEntryAdapter(EntryAdapter)` / `setPrivateLayout` / `setPublicLayout` / `setChildrenContainer` 的路径补齐 `EntryAdapter`、`ExpandableNotificationRowController`、`NotificationRowContentBinderImpl` 与 dependency callbacks，再用原生 binder 绑定 contracted/expanded/heads-up，最后把它接入现有 Stack host/animator。构造器本身公开可行，但初始化后的树仍要注入原生 controller；否则 view 存在也只是一棵“空原生壳”。优点是原 NSSL 行不被移动、可回退、独立实例可只保留可见窗口；缺点是工作量大，而且 EntryAdapter 仍指向原行/原控制器，group expansion、通知增删等状态需要注册到同一回调，否则会与原 NSSL 状态分叉。
- **B 复用原原生 row/content view 路线**：直接把 NSSL 里原来的 `ExpandableNotificationRow` 或其 `NotificationContentView` 从原父布局移到独立 host。若只移 content view，`NotificationContentView.mContainingNotification`、contracted/expanded wrapper 仍指向原 row，binder/controller 也会继续更新它；原 row 失去 child 后 `onMeasure`/state/clipping 与 NSSL 的预期不一致。若移整条 row，行只允许一个 parent，必须同时处理原 NSSL `mChildren`/group containers/child 排序、点击与展开 controller 的 owner。优点是若成功就立刻拿到现有 wrapper/binder 的真实内容与绑定状态；缺点是强侵入、更新可能被原 controller 覆盖或空指针、移除后原通知列表的状态需要恢复，几乎等于把原生列表行层接管。
- 共同限制：两条路线都不会自动补齐原生 `NotificationStackScrollLayout` 的滑动、ambient state、StackStateAnimator；P4 解决 row/content 所有权，P5/P2/P3 仍需按目录继续。A 更符合已确定的独立 host 路线和可回退要求；B 适合作为受控实验，不应在不能完整恢复原行树前直接替换。

用户经 `ask_user_question` 在听完两条路线的实现/效果说明后选择：**A 独立原生 row 路线**。后续 P4 在独立 host 内新建并绑定原生 `ExpandableNotificationRow`，不移动原通知中心的 row；先做最小可行实验（构造、EntryAdapter/controller、一条普通通知的 contract 内容），逐步接入 private/public layout、binder、wrapper、group 和生命周期。当前尚未写 A 路线代码，不能视为 P4 已开始实现。

### P4 第四批：A 路线第一步——独立构造 ExpandableNotificationRow（2026-12-23）

- [x] 新增 `NativeRowConstructionProbe`：对一条普通（非 group）native leaf 的原生 row 只读取出 SystemUI `Context`，用原生公开构造器 `ExpandableNotificationRow(Context, AttributeSet, UserHandle)` 新建独立实例，并用原 row 宽度对它做 `measure(EXACTLY, UNSPECIFIED)`；没有移动原 row，也不把它加入窗口。异常全部捕获并写日志，不影响列表。
- [x] 设备日志（PID 20288，23:04:12）：
  `native independent row probe: constructed class=com.android.systemui.statusbar.notification.row.ExpandableNotificationRow width=1440 measuredHeight=0 privateLayout=null publicLayout=null entryAdapter=null childrenContainer=null attached=false`
- 结论：原生 row 构造器确实能创建独立实例，但构造后只是空壳——没有 private/public `NotificationContentView`、EntryAdapter、childrenContainer，measure 高度为 0，未 attached。下一步必须按原生路径设置 EntryAdapter、controller、layout/children container 并 inflate 内容，不能把 `new` 成功当作 P4 完成。
- [ ] 当前未设置 EntryAdapter、controller、content binder、private/public layout 或窗口附加；测量为 0 符合“空壳”，未作任何 UI 替换。仅 `!group && nativeState != null` 的第一次 bind 执行一次探针。

设备：Gradle :app:assembleDebug BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 20288；控制中心打开后日志出现上述探针结果，无 FATAL。

### P4 第五批：按 RowInflaterTask 的 Factory2 方式真正 inflate 原生 row 布局（2026-12-23）

- [x] 直接用 `LayoutInflater.inflate(0x7f0e0474,...)` 首次失败，日志给出根因：`java.lang.UnsupportedOperationException: Insecure constructor`。反查 `ExpandableNotificationRow(Context, AttributeSet)` 2 参构造器（smali 2065–2079）会调用 3 参构造器后**故意抛错**；原生由 `RowInflaterTask$RowAsyncLayoutFactory` 的 Factory2 调 `(Context, AttributeSet, UserHandle)`，不能直接用默认 LayoutInflater。
- [x] 在探针中按 `RowInflaterTask` 的方式给原 SystemUI Context 的 LayoutInflater 安装 Factory2：只替换 `ExpandableNotificationRow` 标签，用 `getDeclaredConstructor(Context, AttributeSet, UserHandle)` 反射调用构造器；其余标签返回 null 走默认。再 inflate 原生 `status_bar_notification_row`（layout 0x7f0e0474）。**成功**。
- [x] 新日志（PID 13936，23:06:39）：`native independent row probe: constructed class=com.android.systemui.statusbar.notification.row.ExpandableNotificationRow width=1440 measuredHeight=10 construction=layoutInflate(0x7f0e0474) privateLayout=NotificationContentView publicLayout=NotificationContentView entryAdapter=null childrenContainer=null attached=false`。说明 privateLayout/publicLayout 已经由原生 XML 真正创建；但 measuredHeight=10 仍为空行，EntryAdapter/controller/content binder/childrenContainer 尚未设置，未 attached。
- [ ] 下一步：给独立 row 设置 EntryAdapter/controller，并尝试用原生 binder 绑定原条目的 Entry；然后再验证 measure/attach。当前未改 UI，未把探测 row 加入任何父容器，也仍没有 `NotificationChildrenContainer` 或内容。

设备：Gradle BUILD SUCCESSFUL，ADB install -r Success，SystemUI PID 13936。构建期间 USB 两次断开，等待重连后重做了 install/systemui 重启和打开；最终日志成功且无 FATAL。

### P4 第六批：独立 row 的 EntryAdapter 代理实验与 LSPosed 安全模式恢复（2026-12-23）

- [x] 给独立 row 设置 EntryAdapter 的最小实验：取原 row 的 `mEntryAdapter`（原类型 `NotificationEntryAdapter`）做 Java `Proxy`，所有方法先委托给原 adapter，只有无参 `getRow()` 改为返回我们新建的独立 row；通过 `setEntryAdapter(EntryAdapter)` 反射注入。不是自写假数据 adapter，未修改原 row 的 adapter/字段。
- [x] 成功后日志（PID 14653，23:11:52）：`native independent row probe: constructed class=com.android.systemui.statusbar.notification.row.ExpandableNotificationRow width=1065 measuredHeight=10 construction=layoutInflate(0x7f0e0474) privateLayout=NotificationContentView publicLayout=NotificationContentView entryAdapter=$Proxy17 childrenContainer=null attached=false adapterSetup=original=NotificationEntryAdapter proxyInstalled=true`。可见 adapter 已写入 row，但仍然 measuredHeight=10、无 childrenContainer/未 attached；`getRow` 代理不是独立 entry 所有权（其余状态仍来自原 row/entry adapter），且没有调用原生 `ExpandableNotificationRowController` 或 `NotificationRowContentBinderImpl`，不能视为内容绑定。
- 过程中 LSPosed 在 23:07:22 报 `System UI crashed too many times, stop all modules and enter safe mode`：这是此前反复 `killall com.android.systemui` 让 SafeMode 计数达到阈值（日志记录 2→3→阈值），新代理代码尚未在该进程运行，不能据此归因于代理。安全模式下重启 SystemUI 不会载入 MergeShade。执行设备重启后（不是反复 killall），解锁并使 native list capture 重新生效，随后 PID 14653 正常加载新的探针并显示上面日志；没有新 FATAL、没有再次进入 SafeMode。以后避免连续重启 SystemUI 以触发安全模式。
- [ ] 仍需设置 controller/content binder，或直接调用原生 binder 组装 privateLayout 的 contracted child；当前 `entryAdapter` 被代理填上只证明 setter 可写。

设备：Gradle BUILD SUCCESSFUL，ADB install -r Success；重启后 SystemUI PID 14653，原生 host 已生效（capture active，在 23:11:52 运行 probe）；控制中心打开/刷新正常，无 FATAL。

### P4 第七批：原生 NotificationContentView.setContractedChild + 原生 wrapper 成功（2026-12-23）

- [x] 先尝试把 EntryAdapter 的 Java Proxy 写成 `setContractedChild` 时的适配；失败根因来自原生 `ExpandableNotificationRowInjector.getLegacyEntry()`：`instanceof NotificationEntryAdapter` 检查失败，抛 `IllegalStateException: should never happen. getLegacyEnty for ...`。**Proxy 不是 NotificationEntryAdapter 的实例，不能作为行 adapter**。已撤掉代理并改用原 row 的 **实际 NotificationEntryAdapter**（`setEntryAdapter`），没有创建假数据。
- [x] 这次走真正原生内容链：`NativeCardFactory.buildContent(systemUiContext,item)` 构建 contracted 模板，再对新建 row 的 `mPrivateLayout` 调用原生 `setContractedChild(View)`；原生内部调用 `NotificationViewWrapper.wrap(...)` 成功生成 `MiuiNotificationTemplateViewWrapper`，而非模块 `NativeViewWrapperLite`。
- [x] 成功日志（PID 16602，23:13:48）：`... width=1065 measuredHeight=188 construction=layoutInflate(0x7f0e0474) privateLayout=NotificationContentView publicLayout=NotificationContentView entryAdapter=NotificationEntryAdapter ... attached=false adapterSetup=original=NotificationEntryAdapter concreteAdapterInstalled=true contentSetup=contracted=FrameLayout wrapper=MiuiNotificationTemplateViewWrapper`。原来 empty row 的 measuredHeight=10，挂了 contracted child 后变 188。
- [ ] 仍没有 attach 到窗口、没有 `ExpandableNotificationRowController`、没有调用 `NotificationRowContentBinderImpl` 的完整异步生命周期，没有 childrenContainer；content 是这次探针临时用 `NativeCardFactory` 构建后通过原生 setter/wrapper 接上的。`mEntryAdapter` 仍是原 row 的 adapter（内含原 entry/row 回调），不可声称 entry ownership 独立。下一步是找一个可 attach 的宿主并验证 measure/layout、再补 controller/binder。

设备：Gradle成功、安装成功，SystemUI PID 16602；本次只重启一次（23:13:39 SafeMode 计数 2，未达阈值），没有再次进入安全模式。日志有上面的成功结果，无 FATAL。用户补充规则：若进安全模式直接重启，重启后要喊用户解锁平板。

### P4 第八批：独立 row 在真实 host 挂载后的 attach 探针（2026-12-23）

- [x] `TreeRow.bind` 时 host 尚 attached=false（第一次挂到 host 后的即时日志），因此在探针里把独立 row 设 GONE 加入当前 TreeRow 作为隐藏子 view，再通过 `host.post` 等宿主挂载；`host.post` 的延迟任务在 23:17:11.622 执行（同一轮后续），日志：`native independent row attach probe after post: attached=true measuredHeight=188 height=0 visibility=8`。`attached=true` 证明独立 native row 的 main thread attach 路径可走通；`height=0` 是因为 GONE 隐藏，不是内容为空；measuredHeight 仍 188。任务后立即从 host 移除这个隐藏 row。
- [ ] 目前仅以 GONE 隐藏子 view 验证 attached 事件，没有可见显示、没有把 host/state 交给原生 controller；隐藏行可能会触发原生 onAttachedToWindow 中的初始化，本轮只是探针。下一步需要决定是否将这个独立行可见地替换普通叶子行，并检查滚动/布局/点击/绑定是否正常。

设备：Gradle + adb install成功，重启后 PID 19144；本轮等待安全模式计数窗口后再重启一次，没有新的 SafeMode 记录、无 FATAL。`host.post attached=true` 后已移除，不改变当前 UI。

### P4 第九批：可见原生 row 首次 layout 的 NPE / 回退与安全模式恢复（2026-12-23）

- 尝试把隐藏探针改为在 attach 后将独立 row 设 VISIBLE。首次可见 layout 立刻在 SystemUI 崩溃（PID 20191、20527 各一次；23:18:40 / 23:18:43），并触发 LSPosed SafeMode。崩溃栈：
  `java.lang.NullPointerException: ... GroupExpansionManagerImpl.isGroupExpanded(...) on null` ← `ExpandableNotificationRow.isGroupExpanded` ← `NotificationContentView.getVisualTypeForHeight` ← `calculateVisibleType` ← `selectLayout` ← `NotificationContentView.onLayout` ← ... ← `ExpandableNotificationRow.onLayout`。
  根因：独立 row 的 `mGroupExpansionManager` 为 null；它本应由 `ExpandableNotificationRow.initialize(...)` 注入（smali 5747 参数的 GroupExpansionManagerImpl，5816 iput `mGroupExpansionManager`）。construct+inflate+contractedChild 不会设置它。
- 已立即回退 VISIBLE 试验，恢复“只在 host attach 后挂 GONE row 验证、立即移除”的安全探针；回退构建已安装，随后重启并喊用户解锁（用户已确认“已解锁”）。解锁后 PID 4681：原生清单生效，`attach probe after post: attached=true measuredHeight=188 height=0 visibility=8`，无 FATAL，证明未再崩溃。
- [ ] 下一次可见/布局试验前，必须先从原 row 注入 `mGroupExpansionManager`（并核对其他 initialize 依赖），并在探针 try 内直接调用 `row.layout(...)` 让 onLayout 异常被捕获而不崩 SystemUI。不能再次直接 set VISIBLE 触发未补齐依赖的 layout。
- [ ] 未重新尝试可见显示；目前是安全的隐藏 attach 探针。用户已要求“若进安全模式直接重启，重启后喊我解锁平板”；本轮已按此执行。

设备：回退后 Gradle + install 成功，重启后 PID 4681，用户已解锁；隐藏 attach 探针成功，无 FATAL / SafeMode。

### P4 第十批：复用 initialize 依赖并补齐 NotificationContentView entry 字段，layout 通过（2026-12-23）

- [x] 按 `ExpandableNotificationRow.initialize(...)`（28 个参数）从原 row/其 private layout 取同一批 DI 依赖对象（EntryAdapter、GroupMembership/GroupExpansion manager、HeadsUpManager、RowContentBindStage、FalsingManager、StatusBarStateController、PeopleNotificationIdentifier、…、SmartReplyConstants/Controller、UiEventLogger 等）反射调用新 row 的 initialize。日志：`initializeSetup=ok manager=true`。没有自造 manager；是复用原 row 已绑好的原生依赖，仍属于借用原实例。
- [x] 之后直接 `row.layout(0,0,width,height)`（在 try 内）仍 NPE：`NotificationContentView.getMinContentHeightHint()` 读 `NotificationContentView.mNotificationEntry.mSbn` 时 mNotificationEntry 为 null（原生 binder 才会填这个字段）。已从原 private/public layout 分别复制 `mNotificationEntry` 与 `mSbn` 到新 layout 的对应字段（仍是原 entry 的同一引用）。
- [x] 再次探针：PID 15499，23:22:48，`initializeSetup=ok manager=true contentSetup=contracted=FrameLayout wrapper=MiuiNotificationTemplateViewWrapper layoutSetup=ok width=1440 height=188`。直接 layout 已不再 NPE，过程被 catch 保护，无 FATAL / 无 SafeMode。这是原生 onLayout 的首个完整通过；但还没把 row 设回 VISIBLE 放进父布局，不能保证宿主 layout 路径（上一层 measure/scroll 等）没有其它缺失依赖。
- [ ] 祖先/父布局 + state 链仍未整合：下一步才可试重新 VISIBLE，同一次先跑直接 layout 通过、确认没有异常再挂。需要继续注意原 entry/adapter 被旧 row 共享，不能把这一轮探针说成真正的独立 content binder。

设备：Gradle + install成功，重启后 PID 15499；本轮只重启一次且等待了安全模式窗口，无新 SafeMode、无 FATAL。用户已解锁。

### P4 第十一批：补齐 initialize + entry 字段后重新做可见探针（2026-12-23）

- [x] 在直接 layout 通过的前提下，把探针重新设为 attach 后 VISIBLE，20 秒后移除。PID 16225，23:23:30.928：`native independent row visible probe: made visible after successful direct layout`；23:23:50.933：`attached=true measuredHeight=188 width=1332 height=188 visibility=0`，随后 removed。期间无 FATAL / SafeMode，所以补齐 GroupExpansionManager 与 content entry 字段后，原生 row 已不再在 onLayout 崩溃。
- [ ] **不能据上述日志宣称视觉上显示成功**：`native-row-visible-ok.png`（23:23，attach 后约 2 秒截图）裁切 `native-row-visible-ok-crop.png` 显示折叠组仍只有原来的两行 USB 预览，没有明显的第三条原生 row 复制行。原因是探针在 `TreeRow.bind` 的“第一个非 group”触发，该行属于折叠组子行；它的 188px 子树可能被折叠组 clip/旧 state height 限制。目前仅证明可见尺寸/attach 不崩，未证明自己作为独立列表行呈现。
- [ ] 下一步：将探针限制在顶层非 group leaf（例如 `!group && collapsedGroupAction == null`，避免在 group 子行 TreeRow 里面触发），再检查截图是否出现可区分的原生行、并调查为何当前子树没有画出。没有迁移 list state/scroll 整合，也没有 controller/binder 完整生命周期。

设备：Gradle + install成功，PID 16225；本轮只 killall 一次（重启后 SafeMode 计数仅 1，未达阈值），无新安全模式；截图见 `../work/native-row-visible-ok.png`。

### P4 第十二批：仅在顶层非 group leaf 触发可见探针（2026-12-23）

- [x] 把 probe 条件从 `!group` 改为 `!group && collapsedGroupAction == null`：group 的 child 在 bind 前会设置 collapsedGroupAction，故现在第一个顶层普通叶子（本轮为 Xposed）才触发，不再在折叠组子行里触发。PID 17278，23:24:52：`width=1440 measuredHeight=202 ... initializeSetup=ok manager=true layoutSetup=ok width=1440 height=202`；attach 后同样 `attached=true measuredHeight=202 height=202 visibility=8`，再成功设 VISIBLE；23:25:12 仍 `attached=true width=1332 height=202 visibility=0`，之后 removed。无 FATAL / SafeMode。
- 截图 `../work/native-row-top-visible.png`（23:24，设为可见约 2 秒后）：Xposed 模块行后面、下一组“更新失败”前出现了一段约一行高的空白区，未看到原生文字/图标；此前该位置没有同样明显的大段空白。因此可以确认这个顶层独立 row 占到了 202px 高的布局空间，但**原生 contracted 内容尚未被绘制出来**（与上一批的 group child 情况不同，这一批位置确定了是顶层，不是被 group clip 掉的）。
- [ ] 接下来要看原生 `NotificationContentView.mVisibleType`、contracted child visibility/alpha、content view 自身 alpha/visibility 等状态（直接 layout 可能选中子内容后又被 visibility 或 view state 关掉）。不能把“占位 202px”当成渲染成功，也不能宣称 UI 已经换成独立原生行。

设备：Gradle + install 成功，PID 17278；仅一次 killall，无新 SafeMode，无 FATAL。

### P4 第十三批：定位空白为 NotificationContentView clipping，并补 setContentHeight（2026-12-23）

- [x] 顶层可见探针的空白定位：新日志（PID 18874/19586）在 setContentHeight 前显示 `visibleType=0,animStartType=-1,contentVis=0,contentAlpha=1.0,childVis=0,childAlpha=1.0,childSize=1332x202,rowAlpha=1.0,rowVisibility=0`。View 本身是可见/alpha1，但源 `NotificationContentView.updateClipping$1()` 的裁剪上界依赖 `mUnrestrictedContentHeight`（默认 0），所以 content 被空 clipBounds 裁掉；这与截图只占位 202px 但无字一致。
- [x] 在 `row.measure` 后通过反射调用原生 `NotificationContentView.setContentHeight(row.getMeasuredHeight())`：`contentHeightSetup=set=188`；之后 `contentStateAfterLayout=visibleType=0,... unrestricted=188,contentVis=0,childVis=0,childSize=1440x188`，`visible probe after 700ms...unrestricted=188,childSize=1332x188`。这修的是 clipping 依赖的状态，不是换色或自绘。
- [x] 过程：安全模式计数达到阈值（23:27:40）后按用户要求重启并 `ask_user_question` 让用户解锁（已解锁）。重启后系统把前一次展开组恢复为展开态，但本机此时没有顶层非 group leaf，所以只允许顶层 leaf 的 probe 没触发；为验证 clip 又临时把条件改回 `!group`（临时日志），killall 之后该组又变回折叠态，probe 在折叠组子行触发并给出上面 unrestricted=188 的结果。**这一轮仍没有拿到“可见且有字”的截图**，折叠态组子行被分组 clip 限制；不能把日志或占位当成视觉验收。现已把 probe 门恢复为 `!group && collapsedGroupAction == null`（顶层 leaf），并构建安装但没有再次重启；当前运行 PID 15389 持有已用过的一次探针。
- [ ] 待真实可用的顶层 leaf 时复测：在 setContentHeight+unrestricted 已生效后截图，确认原生文字/图标出现；若仍空白，继续查 wrapper/content 或 alpha 路径。没有迁移 binder 的 setContentHeight 调用链（当前探针手动调用）；没有 Controller。  

设备：本轮因连续多次 SystemUI 重启曾进入 SafeMode，已重启并让用户解锁；之后 PID 15389；无新 FATAL。最后构建已恢复顶层 leaf 门并 install 成功。

### 路线调整：采纳《MergeShade_Migration_Notes.md》（2026-12-24）

已读用户提供的 `C:\Users\31864\Downloads\MergeShade_Migration_Notes.md`，按它调整后续顺序，不再继续逐项追 P4 的共享依赖：

- P4 独立原生 row 探针封存为对照实验；后续只在出现明确视觉差异、且能隔离状态时再恢复。之后曾再次尝试顶层 setContentHeight 可见探针：日志可见 `setContentHeight=202`、`unrestricted=202`、`childSize=1332x202`，但未在 20 秒可见窗口内取得带内容的截图，不能写成视觉通过（这也是笔记所述“顶层仍缺修复后可见截图”的后续事实）。
- 下一阶段先检查 v1.1.5-beta 普通卡片（CappedFrameLayout + NativeCardFactory 内容 + NativeViewWrapperLite + 模块 cardBackground），让实验列表静态显示完整旧版卡片和展开内容；再处理 P1/P2/P3 的分组、几何、动画。保留已确认的组头淡显/回位结果及隔离原通知中心状态的原则。
- 按笔记列出的执行顺序做：静态卡片 → 依赖边界 → 整合 P1/P2 → 分组动画 → 多卡片联动 → 交互回归；把构建、日志、截图验收、交互验收分开记录，注意减少重启次数避免 SafeMode。

### 第34轮：关闭 P4 自动探针，补实验树形统计（2026-12-24）

本轮开始读取了 `AGENTS.md` 和《MergeShade_Migration_Notes.md》，对照当前 `NotificationOverlayView.createRow` 与 `NotificationStackHostPort.TreeRow.bindContent`：旧列表普通模板卡当前也已是 `ListNotificationRow` + `NativeCardFactory.buildContent` + `NativeViewWrapperLite` + 模块 `cardBackground()`；实验列表用的是同一模板内容的 `ListNotificationRow`，但外层改走 `NativeRowBackgroundPort`，且旧列表的 `useNativeTemplateCard` 分支、IM 头像样式后处理和 `RowTouch` 尚未在实验 host 对齐。这里只记录差异，本轮未改这些路径。

- [x] 从 `NotificationStackHostPort.TreeRow.bind` 删除 `NativeRowConstructionProbe.probeOnce(...)` 自动调用；保留 `NativeRowConstructionProbe.java` 作对照实验，不再在首个顶层叶子出现时自动插入临时原生行。构建成功，安装成功，仅重启 SystemUI 一次：PID 23716 → 8108；重启后无 FATAL EXCEPTION，日志未见 LSPosed SafeMode。
- [x] 构建前（08:32，PID 23716）截图 `../work/round34_before.png` 中实验列表已能看到普通卡片的标题/图标/正文/时间及 QQ 分组摘要，说明“实验列表完全空白”不能作为当前前提；此截图不能替代展开组、按钮、背景/间距和交互的逐项验收。
- [x] 探针关闭后的 08:35 截图 `../work/round34_after_probe_off.png` 只显示“已连接到无线调试”、QQ 摘要和 InstallerX 两行；此前曾把它列为待查的“树是否少根”。**用户随后确认这是锁屏界面隐藏了涉及隐私的通知，3 个块是正常结果**，不是 `submitTree` 丢节点。此项撤销，不再为它重启或安装诊断构建。
- [x] 在 `submitTree` 增加按“树形变化才打印”的紧凑日志：`stack tree: roots=… nodes=… branches=… childLinks=… rootKinds=…`，不记录通知正文。此日志改动已构建成功，但**未安装/未重启激活**；用户确认 3 块是锁屏隐私限制、当前无需再安装重启，设备上运行的是前一次构建（仅移除自动探针）。
- [ ] 下一轮仍需在非锁屏/合适的通知样本上按路线验证普通通知、折叠组、展开组的静态标题/图标/正文/按钮/背景/间距/高度/裁剪；并继续区分旧列表的 `useNativeTemplateCard` 分支、IM 头像样式后处理与 `RowTouch` 在实验 host 是否对齐。仍没有声称 P1/P2/P3 或 P4 已完成。

**组头收起按钮的柔光玻璃定位（回答用户询问）：** 不是本工程自绘的胶囊，也不是本工程给 `collapse_button` 上的 blur。P1 第九批 inflate 了原生 `NotificationGroupHeader`，并按原生 `NotificationChildrenContainerInjectorImpl.updateMiuiHeader()` 调用 `GroupCollapseButtonViewBinder.bind(ImageView, ExpandableNotificationRow, NotificationMaterialStateInteractor)` 与 `GroupHeaderTextViewBinder.bind(...)`。Binder 的 `repeatWhenAttached` 状态流订阅 `notifStyle`、`isOnKeyguard`、`isLightWallPaper`，再看 `NotificationMaterialStateInteractor.materialType`。用户确认当时处于锁屏：若 materialType 为 `GLASS`，它选择 `GLASS_GROUP_BUTTON_ON_KEYGUARD` 或 `..._LIGHT_WALL_PAPER` 效果类，最终执行 `GroupCollapseButtonGlassOnKeyguardEffect` / `...LightWallPaperEffect`：给按钮设 `notification_heads_up_transparent_bg`，调用 `NotificationUtil.applyElementViewBlend`（颜色 `collapse_group_notification_button_notification_center_color_1/2`，mode 100/106），并用 `MiGlassCompat.setMiViewMaterialTypeCompat(1, view)` + `setMiGlassCompat(view, 8项参数)` 交给小米原生玻璃渲染。非锁屏的 `GLASS` 映射到 `GroupCollapseButtonGlassEffect`，参数为 42 项。  
这意味着玻璃效果由**借用的原 row 的原生 material interactor 和 MIUI 原生 ViewEffect/MiGlassCompat** 驱动，并非本 host 独立材质状态；只有 materialType 为 GLASS 且命中相应状态分支时才会出现，不能写成“所有组头按钮已自研高级材质”。生命周期也仍是借用原 row/interactor，未做独立释放与所有状态的实机验收。

设备：最终 APK 构建成功；设备上运行的是前一次构建（仅移除探针，不含 `stack tree` 日志）。本轮没有改版本号、没有发布/提交。

### 第36轮：激活树形统计，静态列表根数与实际块数对上（2026-12-24）

- [x] 本轮重读 `AGENTS.md`。用户上一轮已明确授权可在 Moonlight 使用期间安装并重启 SystemUI；本轮安装第34轮已构建的 `stack tree` 诊断 APK 并只重启一次：PID 8108 → 16449。安装后无 FATAL EXCEPTION，日志没有 `native independent row probe`，`SysUISafemode` 级别 0（不是 LSPosed 安全模式）。
- [x] 08:46:25 日志：`stack tree: roots=8 nodes=12 branches=2 childLinks=4 rootKinds=notification,notification,notification,notification,notification,group,notification,group`。监听器 `refresh: 10 items` 是通知快照条数，原生树是 8 个根、其中 2 个组各含子行，共 12 节点（含摘要身份）与 4 条子边；因此“10 items 但只看到 8 个根块”不是丢节点。上一轮锁屏只显示 3 块也由用户确认为隐私限制，不需要再追。
- [x] 08:46 截图 `../work/round36_after_diag.png` 的 8 个块依次为：已连接无线调试、Xposed、QQ 聚合、已配置物理键盘、B 站、InstallerX 两行组、WorkBuddy、更新失败两行组。普通顶层卡片能看到标题、左侧图标、正文、时间；两个折叠组显示两条单行预览、没有展开态组头和收起按钮，与 P1 已确认的折叠分支一致。`stack viewport active: height=2136 topPadding=244 bundleGap=5 expandedGap=15 clipTop=true` 也在本次日志出现。
- [x] 用户按约定实际触摸点开 InstallerX 两行组的折叠预览（08:53:21.435）：日志 `native group expansion: requested=true actual=true`，随后 `stack group animation start: type=10021 duration=550`、08:53:22.017 `stack group animation end: type=10021`。截图 `../work/round36_expanded.png` 可见展开态：原生组头文字 `InstallerX(2)`、右侧收起按钮、子行 Moonlight V+（标题/图标/正文/右侧大图标）和 InstallerX（标题/图标/正文/时间）。UI dump `../work/round36_expanded_ui.xml`：组头文字 bounds `[111,1455][388,1523]` clickable=false；`收起` ImageView bounds `[1238,1448][1387,1531]` clickable=true；两个子行的标题/正文边界都落在可见区域内。展开态截图没有看到与这两行的重叠、明显裁掉正文或大空白。这是本机两个样本的视觉观察，不是逐像素/全通知类型验收；普通 action 按钮没有样本被验证。
- [x] 用户点收起按钮（08:57:11.205）：日志 `native group expansion: requested=false actual=false`、`stack group animation start: type=10022 duration=550`，08:57:11.773 动画结束；截图 `../work/round36_collapsed_after.png` 回到折叠态，组头与两个完整子行消失、两行单行预览回来，下面列表正常接续。用户确认“已收起，回位正常”。本轮只证明这个组的展开/收起初始静态与动画结束回位；不证明 `reverse`、连续打断、组内增删、滚动中展开、独立状态等完整 P1/P3 行为。
- [ ] 依赖边界（静态阶段）：`NativeCardFactory` + `NativeViewWrapperLite` + 模块 `ListNotificationRow` 可以生成并显示普通文本/图标；原生 `NotificationGroupHeader` + 两个原生 ViewBinder 可以作用到独立 inflate 的 header；`NativeRowBackgroundPort` 能展示本机 blur=true 的原生透明背景。下列仍未迁：真正的原生 `NotificationContentView` contracted/expanded 子内容与 `NotificationRowContentBinderImpl` 生命周期、原生 `ExpandableNotificationRow` 的 ViewState/clip 链（现由 `ModalContentView` 做近似）；`useNativeTemplateCard` 的 BigPicture/回复/媒体旧路径和 IM 头像样式后处理没有在 host 对齐；`RowTouch` 没有迁到 host。因此 P4 探针仍封存，不能从“静态可见”推断必须或已经走通独立原生 Row。

### 第37轮：组展开状态改为本地维护，并修正本地展开的组头高度（2026-12-24）

- [x] 本轮重读 `AGENTS.md`。根因对照：`NotificationStackHostPort.TreeRow.bind` 原先把 `nativeState.isGroupExpanded()` 抄进本地 `expanded`，点击又调用 `nativeState.setGroupExpanded()` 写原通知中心的 `GroupExpansionManager`；这违反笔记“分组展开用稳定分组标识本地维护、原中心状态独立”。现在 `bind` 不再读取原展开态，`onGroupHeaderClick()` 只切换本 `TreeRow.expanded` 并走本地 `setExpanded` / `updateGroupVisibility`，日志改为 `local group expansion: requested=… actual=…`。全工程 Java 已无对 `setGroupExpanded/isGroupExpanded` 的调用；`NativeRowStatePort` 仍保留这两个诊断方法（未使用），原生 manager hook 也仍在，用于其他原生变化。
- [x] 本地展开时原 `NotificationChildrenContainer.mChildrenExpanded` 仍是折叠值，`groupLayout(expanded)` 的 stable 检查返回 false：`visibleLimit` 回退为模块常量（普通组 10 / bundle 50），`headerRegion` 取不到原生组头的完整高度。先在 `NotificationChildrenContainerPort.onMeasure` 用“我们的 header 测量值 + 原生 `notification_group_header_top_padding_miui`(16dp) + `notification_group_header_bottom_padding_miui`(4dp)”重建组头区域，并让 `headerIncludesMargin` 依据本地算出的 headerRegion；两项间距由新增的 `ListMetrics.groupHeaderTopPadding/groupHeaderBottomPadding` 按资源名读取。
- [x] 第一次本地展开实测（构建 PID 23899）：用户点开 QQ(2) 和 应用商店(2)，09:02:06.429 / 09:02:08.793 各一次 `local group expansion: requested=true actual=true`；两次 `stack group animation start: type=10021 duration=550` 后分别在 09:02:06.989 / 09:02:09.355 结束；无 `native group expansion` 事件。截图 `../work/round37_local_expanded.png` 和 `../work/round37_local_ui.xml` 确认组头、收起按钮、两个子行，且应用商店子行“立刻升级”按钮可见/clickable。第一次实测发现组头文字上沿到第一子行标题上沿为 **221px**；上一轮原 Manager 展开的 InstallerX 样本同口径约 **189px**，多约 32px。
- [x] 原因：原生 `NotificationChildrenContainerInjectorImpl.getGroupHeaderHeight()` 的**展开分支**返回 `header.measuredHeight + top padding + bottom padding`，不会再加 `mAdditionalExpandedHeaderMargin`。第一次本地重建误加了 `layout.expandedHeaderMargin`，故多出约 32px。已删除该加法并重新构建安装；SystemUI PID 23899 → 26474，仅一次重启；无 FATAL。
- [x] 第二次实测（PID 26474）：用户点开 应用商店(2)，09:03:39.079 `local group expansion: requested=true actual=true`，type=10021 / 550ms，09:03:39.641 结束。截图 `../work/round37_local_expanded2.png`、UI dump `../work/round37_local_ui2.xml`：组头文字 `[111,1042][372,1110]`，第一子行标题 `[245,1227][655,1282]`，上沿差 **185px**，回到上一轮原生样本的紧凑量级；`收起` ImageView `[1238,1035][1387,1118]` clickable=true；`立刻升级` `[1143,1241][1363,1328]` clickable=true；两子行的图标/标题/正文都完整显示。用户 09:04:30.206 点击收起：`local group expansion: requested=false actual=false`，type=10022 / 550ms，09:04:30.774 结束；用户确认“已收起，回位正常”。收起后面板被用户切回 Moonlight（未取得可用的收起截图，本次以用户反馈+日志为准）。
- [ ] 这轮仅把**展开状态所有权**改为本地，尚未把组相关的所有原生状态独立：`groupLayout()` 在本地展开且原容器折叠时不报告 stable 的 `visibleLimit/lowPriority`，当前回退为普通组 10 / bundle 50；低优先级组等分支未验。原 row 的 child background state 仍按原通知中心的折叠态，日志里的 `native row background active ... visibility=8 alpha=0.0` 表明展开子行没有拿到展开时的原生背景可见性；本机 blur=true 的透明分支看不出差异，blur=false/主题变化时仍需再处理。原生组头 ViewBinder 用的仍是原 row 的 material interactor（外观仍正常显示柔光“收起”按钮），其生命周期未独立。原通知中心的实际展开状态没有直接切换到原列表复核，但代码路径已不再写原 Manager，且本次点击未能触发原生展开事件。

### 第39轮：本地展开子行恢复原生背景可见性并直接验证原中心未展开（2026-12-24）

- [x] 本轮重读 `AGENTS.md`。原生 `ExpandableNotificationRowInjector.getShowChildBackground()`（非 Google 样式）要求 `isGroupExpanded() || isGroupExpansionChanging()`；展开后 `ExpandableNotificationRow.updateBackgroundForGroupState()` 会把子行 `mShowNoBackground` 置 false，使 `mBackgroundNormal.visibility=0 alpha=1.0`。当前 host 的展开状态是本地值，原 row 仍折叠，所以上一轮展开子行日志出现 `visibility=8 alpha=0.0`。现在 `NativeRowStatePort.syncNativeBackground(View, boolean forceChildVisible)` 在复制源背景后，仅当 `TreeRow.showFullContent` 判断 `collapsedGroupAction != null && !groupPreview`（本地已展开的组子行）时把克隆背景设为 `VISIBLE` 和 `alpha=1.0`；顶层行、折叠单行预览、组 surface 的同步逻辑不变。日志：`native child background local expanded: visibility=0 alpha=1.0`。
- [x] `local group expansion` 日志追加对原通知中心状态的一次只读读取：`original=…`。点击后本地切到 true 时 `original=false`，直接说明本 host 的展开没有写回原 `GroupExpansionManager`（`NativeRowStatePort.setGroupExpanded/isGroupExpanded` 目前仍只有诊断用途，工程内已无调用写回）。
- [x] 构建安装并只重启一次：PID 26474 → 29503，无 FATAL。用户 09:08:59.101 与 09:08:59.597 连续展开两个组：两条 `local group expansion: requested=true actual=true original=false`；每个组各两条 `native child background local expanded: visibility=0 alpha=1.0`；两次 `stack group animation start: type=10021 duration=550`，09:09:00.161 统一结束（第二次在同一动画时钟内重新入队）。09:08 的即时截图 `../work/round39_local_bg.png` 落在动画起始过程中、组头 alpha 未到终值，不能作静态截图；稳定后 `../work/round39_local_bg_settled.png` 可见 `应用商店(2)` 完整展开（原生组头、收起按钮、两个子行及“立刻升级”按钮）和底部 `InstallerX(2)` 组头；`round39_ui.xml` 记录 UI 节点。
- [x] 用户 09:11:20.528 与 09:11:21.444 分别收起两组：各 `local group expansion: requested=false actual=false original=false`，各 `stack group animation start: type=10022 duration=550`，分别在 09:11:21.095、09:11:22.011 结束；用户确认两组已收起、回位正常。收起后截图 `../work/round39_local_collapsed.png` 回到折叠预览态，无新空白或错位；无 FATAL。
- [ ] 背景覆盖只作用在本 host 克隆的原生 `NotificationBackgroundView` 上，原 `ExpandableNotificationRow.mShowNoBackground` 仍是折叠态的 true；本机 blur=true 的透明 drawable 上看不出差异，blur=false 的实心背景外观/主题切换仍未实机验证。`groupLayout` 的 `visibleLimit/lowPriority` 回退问题仍在；组头 ViewBinder 仍借用原 material interactor；P1/P2/P3 未完成，不把本轮写成全部独立或完成复刻。

### 第41轮：实验列表恢复 v1.1.5 的旧版分支门控，并补 IM 头像原生装饰（2026-12-24）

- [x] 本轮重读 `AGENTS.md`。核对发现实验 host 之前无条件对非组通知走 `NativeCardFactory`，而 v1.1.5 的 `createRow` 只在 `useNativeTemplateCard(item)` 为 true 时走原生模板；`BigPicture`、自由回复、非“系统模板”媒体样式在旧版保留模块自绘。现在 `NotificationStackHostPort.MediaCards` 增加 `useLegacyRow(item)` 与 `decorateNativeContent(content,item)`：前者在 `NotificationOverlayView.setExperimentalStack` 里实现为 `!useNativeTemplateCard(item)`，host 命中时调用既有 `createRow(item,false)` 视图作为 `fullContent`（仍剥掉实验 host 不支持的 `RowTouch`）；后者调用旧列表同一 `applyImAvatarDisplayModeToNative(content,item)`，补上实验 host 原来漏掉的 IM 头像后处理。
- [x] 构建成功；`adb install -r` 成功并只重启一次 SystemUI：PID 29503 → 1840；无 FATAL。native 模板项的 `NativeCardFactory`/`NativeViewWrapperLite`/`ListNotificationRow` 路径未改；自定义回复项的旧背景是模块 `cardBackground()`，与本机 blur=true 的原生透明模板背景不同，这是旧路径的既有外观。
- [x] 用 `com.yxtomasz.richnotiftest` 的导出 `TestReceiver` 通过 adb 广播造样本，没有用触摸。`POST_REPLY` 在测试 App 处于前台后成功（前两次后台广播未送达，日志无 `onReceive`，不能据此判断通知逻辑）：09:16:20.586 出现 `experimental legacy row selected pkg=com.yxtomasz.richnotiftest bigPicture=false`；09:16:20.590 `stack tree: roots=9 nodes=17 …`。截图 `../work/round41_reply_single2.png` 显示独立旧版回复卡：24dp 模块圆角背景、标题/正文/时间、右侧“回复”按钮；之后通过 `CLEAR_ALL` 清理测试通知，刷新回 8 根 12 项。仅验证了“旧版回复行被选中且静态能显示”，没有验证回复输入、发送、按钮触碰和 RowTouch 手势。
- [x] 发送 `POST_PICTURE`（09:14:55）验证 BigPicture 样本。`dumpsys notification` 显示本机该通知把新系统图片放在 `android.pictureIcon`，`android.picture=null`；MergeShade 当前 `DataStore` 只读 `EXTRA_PICTURE`，所以 `rich … tpl=BigPictureStyle … big=false` 且仍走原生模板。截图 `../work/round41_picture.png` 只显示标题/正文/时间/空白图标，不显示大图；未触发 `useLegacyRow` 日志。**这是 DataStore 读取新 BigPicture extra 的缺口，旧列表原样也有，不是本轮门控回归**；本轮没有改 DataStore，不能宣称 BigPicture 旧自绘已恢复。
- [ ] `decorateNativeContent` 已按旧列表调用，但本机 `avatar_display_mode=2`（右侧头像）时该原生后处理方法会提前返回，未获得实际改变像素的证据；其它头像模式仍需验证。`createRow(item,false)` 新 legacy 分支只清掉了 RowTouch，未补 removed-row 时 `rowTitleViews/rowItems` 等旧表清理，生命周期仍待收口；后续继续 P1/P2 与依赖边界，不把本轮写成完全静态等价。

### 第42轮：读取 Android 15 的 `android.pictureIcon`，恢复 BigPicture 旧版静态分支（2026-12-24）

- [x] 本轮重读 `AGENTS.md`。上一轮 `dumpsys notification` 的证据显示该 BigPicture 通知的 `android.picture=null`、`android.pictureIcon=Icon(typ=URI uri=content://com.android.bitmapoffload/bitmaps/1)`。`DataStore.fillRich` 原来只读 `EXTRA_PICTURE`；本轮新增 `EXTRA_PICTURE_ICON = "android.pictureIcon"` 与 `extractPicture(Bundle)`：先返回 `android.picture` 的 Bitmap，再读 `android.pictureIcon`（Bitmap 或 `Icon`），对 Icon 用当前 SystemUI `context.loadDrawable`，支持 `BitmapDrawable` 或把普通 Drawable 画到 ARGB_8888 Bitmap。继续保留旧 `android.picture` 路径，读取失败只记 `load notification picture icon failed` 并返回 null。
- [x] `fillRich` 把 `picture0 = extractPicture(ex)` 提前到样式签名之前；`styleSig` 现在带 `picture0 != null` 和 `stableBitmapSig(picture0)`，因此同 ID 的图片内容变化也能触发重绑，不依赖不稳定的对象身份。原先的 `EXTRA_PICTURE`/Bitmap 分支被同一个 helper 取代，`item.bigPicture` 写入 `picture0`。
- [x] 构建成功，安装并只重启一次 SystemUI：PID 1840 → 6853，无 FATAL。SystemUI 初始化完成前发出的广播没有被当前进程处理；待 `expand-settings` 后 09:17:44 日志出现 `rich … |2001… tpl=BigPictureStyle … big=true`（两次），随后 `experimental legacy row selected pkg=com.yxtomasz.richnotiftest bigPicture=true`，09:17:44.973 `stack tree: roots=9 nodes=17 …`，09:17:44.974 / 45.204 `refresh: 13 items`。这两次 rich 日志说明 `android.pictureIcon` 被成功解成 Bitmap，`big=true` 使 `useNativeTemplateCard=false`，走到上一轮新增的 legacy 行。
- [x] 截图 `../work/round42_bigpicture_legacy.png` 中顶部 BigPicture 通知变成旧自绘的模块圆角卡片，标题“图片通知测试（BigPicture）”、正文/时间显示正常；没有再走原生模板的透明背景。当前配置文件 `rich_picture=false`、`rich_reply=true`、`avatar_display_mode=2`，所以旧 `buildRichBody` 的 `if (item.bigPicture != null && richPicture)` 图片视图不会加入；截图无双图是用户配置关闭富图片，不是 `bigPicture` 仍为 null（日志已证实 big=true）。未改用户配置。要验证 160dp 图片视图本身，需要用户把“富图片”开关打开后再看图。
- [x] 通过前台测试 App + `CLEAR_ALL` 清理测试通知（后台广播无效，前台收到后 09:18:10.564 回到 `stack tree: roots=8 nodes=16`、`refresh: 12 items`）；当前无测试通知。该清理流程的说明仅记录，不改变模块行为。
- [ ] 本轮只修 DataStore 新 extra 和走回旧 BigPicture 静态分支；未验证 `rich_picture=true` 时图片大小/圆角/伸缩效果，也没有操作“点开查看大图”的模态。`android.pictureIcon` 的 `Icon.loadDrawable` 需要 SystemUI 上下文且只在本机 Android 15 URI 形状样本验证；旧 API 的 Bitmap 路径静态保留但未实测。P1/P2/P3/P4 仍未完成。

### 第43轮：评估把“高级材质/柔光玻璃”用于通知卡片（2026-12-24，尚未改代码）

用户问现在能否模仿收起按钮给通知卡片加柔光玻璃。结论：**可以做，而且现有 host 已具备几个关键前置，但不能把收起按钮的 binder 原样套到卡片上。** 收起按钮是 `ImageView`，走 `GroupCollapseButtonViewBinder` → `GroupCollapseButtonGlassEffect`（8 项 keyguard 参数）；卡片走的是另一条链 `ExpandableNotificationRowViewBinder` / `notificationRowEffectsMap` → `NotificationRowGlassEffect` 或 `OnKeyguard`/`OnKeyguardLightWallPaper`/`FullAod`，参数来自 `array/notification_glass_params_normal`（0x7f0300ce，42 项）、`on_keyguard`（0x7f0300cf，42 项）、`full_aod`（0x7f0300cd，42 项）。直接把按钮 8 项参数套到卡片不符合原生设置。

当前可行的基础：`NativeRowBackgroundPort.background` 是独立克隆的真实 `NotificationBackgroundView`，可直接作为 `MiGlassCompat.setMiGlassCompat(view,float[])` 与 `setMiViewMaterialTypeCompat(1,view)` 的宿主；`NativeRowStatePort` 已经拿到原生 `notificationMaterialStateInteractor`（其 `materialType/notifStyle/isOnKeyguard/isLightWallPaper` 也是组头 binder 在用）。缺口是行级适配：

1. 不能直接调 `NotificationRowGlassEffect.apply(Object,Context)`：它 `check-cast p1` 为真正的 `ExpandableNotificationRow`，并通过 `row.getInjector().getBackgroundNormal()` 修改**原通知中心的背景**。我们的 `ListNotificationRow`/`NotificationBackgroundPort` 不是该类型；传原 row 只会给原中心加玻璃，不能作用到克隆背景。
2. 原生 `NotificationRowBlurEffect.apply(row,ctx)` 除最后设 MiGlass 外，还先调 `NotificationUtil.updateRowBackgroundForEffect(row)`（shadow/miniBar 更新）、把背景的 custom drawable 设为 `notification_heads_up_transparent_bg`、读取 `notification_element_blend_shade_color_1/2`（#ff818181/#ffb3ff00）和 `mode_1/2`（107/106）调 `applyElementViewBlend`，并根据 `expandedParamsUpdating`/`viewState.injector.animatingMiniWindowEnter`/`isGroupExpansionChanging` 传布尔参数。适配克隆背景时要逐项照搬这些步骤或确认何者可跳过，不能只补最后一行 setMiGlass。
3. 原生是按 `materialType` + `notifStyle` + keyguard/lightwallpaper/headsUp/focus 及 `NotificationViewType` 选择 effect 的订阅链。当前 host 只对组头的两个 binder 做了订阅；若做卡片，需要让每个 `NativeRowBackgroundPort` 跟同一真实 interactor 的材质状态联动，并在非 GLASS 时 clear；本地组展开状态也必须映射到 effect 条件（原 row 仍折叠）。否则只能在首次绑定时上色，锁屏/解锁、样式切换或变更时不更新。

最小可行切入点：先针对 NORMAL 列表的 GLASS 分支，在 `NativeRowStatePort` 增加对克隆 `NotificationBackgroundView` 的 `applyRowGlass/clear`，按真实 interactor 状态选 `notification_glass_params_normal` 或 `on_keyguard`，复现 `NotificationRowBlurEffect` 的背景准备和 `applyElementViewBlend`，然后对 `NativeRowBackgroundPort.background` 调用 `MiGlassCompat`；组 surface、顶层和展开子行的 background 都要覆盖。当前状态可实现的是这条“原生背景 View + 原生 MiGlass 参数/渲染”的适配，而非现有的原生 row binder 原样复用；未改代码、未实机验证、未改变展开展示。

用户随后明确实验目标：先在**普通 View**上验证 `notification_glass_params_normal` 42 项参数，按原生顺序复刻背景/混色/玻璃；不处理主题切换、锁屏、AOD，只做通知列表；只有普通 View 不能承载材质/圆角/裁剪时才试真正的 `NotificationBackgroundView`。复查 `MiGlassCompat.smali` 后确认这个方向成立：`setMiGlassCompat`/`setMiViewMaterialTypeCompat` 最终都反射 `android.view.View` 的 `setMiGlass(float[])`、`setMiViewMaterialType(int)`，没有要求 `NotificationBackgroundView`；`setMiGlassBlurRadius`/`setMiGlassSdfMaxSize` 也是 View 方法。`NotificationUtil.setRoundRect` 还对非 `NotificationBackgroundView` 设置 `NotificationUtil$1` outline provider（圆角来自通知卡片半径资源）——普通 View 有原生圆角路径。`setMiViewMaterialTypeCompat(1, view)` 只在视图已 laid out 且未 requestLayout 时立即用宽高调 `setMiGlassSdfMaxSize`，否则只装一个一次性 OnLayoutChangeListener，之后尺寸变化不会自动重新设；这需要实验时额外处理并在高/矮卡片上记录。故后续应先做普通背景 View 的 NORMAL/GLASS 实验，保留非 GLASS clear，而不是先上 `NotificationBackgroundView`。

### 第44轮：建立原通知中心 MiGlass 42 项参数只读采样（2026-12-24）

- [x] 本轮按用户要求新增 `MiGlassProbe.java` 与只读 Hook：在 `MiGlassCompat.setMiGlassCompat(View,float[])` 原生调用完成后记录 `MiGlass42 ...`，包含通知 key、background/row 宽高、屏幕坐标、left/top、translation、scale、alpha、visibility、global visible rect、`actualHeight` 和完整 42 浮点数组；不记录正文，不调用或改变玻璃。初次把 hook 装在插件 loader 失败（`ClassNotFoundException`，日志表明 plugin APK 不含该类）；在 `miuisysui.apk` 的 dex 中确认类存在后改到 `installSystemHooks` 的 SystemUI classloader，探针安装成功。
- [x] 为观察**原通知中心**，备份配置后临时将 `experimental_stack` 置 false（SystemUI PID 24036 → 25097）；用户按说明在原列表滚动、展开 QQ 组并收起；采样后已恢复原配置（`experimental_stack=true`），重启至 PID 26760，探针仍安装，最终无 FATAL。采样期间共 43 条（PID 25097）；另有 PID 24036 的 36 条，去重后都只有两种值。
- [x] 结论数据：实际只出现 2 套 42 项，分别**逐值等于**资源 `array/notification_glass_params_normal` 和 `array/notification_glass_params_on_keyguard`（18 个下标不同：0,1,2,3,4,6,7,14,15,16,17,22,23,24,28,29,32,33；34..41 都是 0）。on-keyguard 集合只在 09:47:08.107–.391 启动早期出现 18 次；09:47:08.589 起 25 次一直 normal。未记录 `isOnKeyguard` 本身，故“为什么选择 keyguard 集合”不作断言。
- [x] 几何相关性：normal 数组出现在 `rowH=189/244/299/336/688/706/752/835`、`actualHeight=55/188/193/243/259` 等不同高度，值完全一致；用户滚动期间没有新的 setMiGlassCompat 调用；09:47:48 用户展开 QQ 组时新增 5 次调用（摘要 + 3 子行 + 新 child 514）仍全为 normal。摘要 rowTy/screenY=351、visible=[880,351,2320,610]；子行调用时 `bgW=bgH=0`（尚未测量/布局）、row 1440×189、actualHeight=55，之后没有再次 MiGlass42。所有采样 `rowSX/rowSY/bgSX/bgSY` 都是 1.0，未采到非 1 缩放。完整记录见 `../work/round44_glass_param_analysis.md`、原始日志 `../work/round44_user_capture.log`。
- [ ] 因此当前证据更支持“42 项是静态样式数组（normal/keyguard 二选一），高度/位置动态部分在后面的 SDF/布局步骤”；但还没 Hook `MiGlassCompat.setMiGlassSdfMaxSizeCompat`（或 `View.setMiGlassSdfMaxSize`），展开子行调用时 bgW=0，最终 SDF 尺寸没有采样；缩放非 1 的样本也没采到。下一步需补这层只读采样，本轮未把任何 42 项参数应用到实验卡片，也未修改原中心实例。

**补充：用户报告滚动中列表过短，2–3 次上滑触发了通知中心半退出（有横向位移和卡片缩放）。** 日志中 09:47:31.274 与 09:48:09.188 各有一条 `native expansion dropped 1.0 -> 0.0`；从 09:47:48.531 到 09:48:09 整个窗口没有新的 `MiGlass42`。所以对这些半退出过程也有“没有再调用 setMiGlassCompat，只有现有 normal 数组”的证据，**不失为一次缩放/横移状态下的 no-reapply 样本**；但没有在那一刻记录几何（scale/translation）的逐帧值，也没有记录 SDF/blur 函数。下一步先 Hook `MiGlassCompat.setMiGlassSdfMaxSizeCompat(View,float,float)`（以及确认是否用 `setMiGlassBlurRadius`）并在同一窗口用低频率只读采样记录可见卡片的 row/background 屏幕位置、尺寸、scale、translation；为减少半退出干扰，先用测试 App 多造一些通知把列表变长，再分步滚动并在不同位置停住，最后专门做一次轻微越界后返回的半退出动作。当前数据不能证明 42 项随缩放改变，也不足以做逐项语义分析。

### 第45轮：补齐 SDF/材质/blur 与 100ms 几何采样，长列表复测（2026-12-24）

- [x] 本轮重读 `AGENTS.md`。`MiGlassProbe` 新增 `MiGlassSdf`（`setMiGlassSdfMaxSizeCompat(View,float,float)`）、`MiGlassBlur`（`setMiGlassBlurRadius`）、`MiGlassType`（`setMiViewMaterialTypeCompat`）；`OverlayController.onPanelVisibleChanged(true)` / `onAppearanceChanged(true)` 调 `MiGlassProbe.beginGeometrySampling()`，在主线程每约 100ms 只记录几何变化（最多 5 分钟、6000 行）。`MiGlassGeom` 含 key、bg/row 屏幕坐标、宽高、translation、scale、alpha、可见区域、actualHeight。Hook 仍全部在 SystemUI classloader 上，原中心实例只读。
- [x] 用测试 App `POST_BULK bulk_count=10` 将原通知列表加长，重新临时置 `experimental_stack=false` 后，SystemUI PID 26760 → 31464；在面板已打开时 `MiGlass geometry sampling start: cards=26` 于 09:57:51.197；实测覆盖 18 个 key、`rowScreenY` -1155..1911，`rowSX/rowSY` 最低 0.6003869、`bgSX/bgSY` 最低 0.9000967，65 个非单位 scale 的几何变化样本。用户确认完成滚动、展开、收起、半退出；日志两次 `native expansion dropped` 在 09:57:53.502 / 09:58:59.927。
- [x] **42 项**：本轮 99 条 `MiGlass42` 全在 09:57:33.825–09:57:50.131（采样开始前）；采样开始后 0 条。出现 3 套数组：normal 64 次、on_keyguard 25 次、第三套 10 次。第三套逐值等于 `HeadsUpNotificationGlassDarkEffect` 的内联 42 项（0.8,1.0,0.0,1.0,0.2,2.0,…,600.0,1.0,0.8…），时间是 POST_BULK 的 09:57:43.578–.883、所有 bg/row 仍是 0x0；这是 heads-up 创建时样式，不是滚动/高度变化。故 42 项在本次滚动/展开/半退出中保持静态。
- [x] **SDF**：198 条，`sdfH` 55..2513；会话开始后 120 条（09:59:11.175–09:59:20.710），其中 12 条在 `rowSX!=1` 时仍为 `1440 x actualHeight`，不乘行缩放。同一 test child 3009 有 59 个不同 SDF 尺寸（55→…→243→…→55），与展开/收起阶段重合；`sdfW` 保持 1440。`MiGlassType` 198 条全是 type 0/1 各 99 条且都在会话开始前，之后的 SDF 是由先前 `setMiViewMaterialTypeCompat(1)` 的一次性布局回调触发。`MiGlassBlur` 0 条。
- [x] 本轮判定：**42 项是静态样式常量（normal / on_keyguard / heads-up-dark 三类）；实际的动态尺寸走 `MiGlassSdf` 的宽×actualHeight 更新，位置/缩放由父 View 的 transform 产生，不改这 42 项。** 复用卡片玻璃时应使用 normal 的 42 项，并在高度变化后调/等效 `setMiGlassSdfMaxSizeCompat(width, actualHeight)`；当前采样未见 blurRadius。结果仅来自正常列表、可见性/几何采样，没把数组应用至实验普通 View，也未做视觉验收。
- [x] 用户测试后已用前台 `CLEAR_ALL` 清理测试通知，恢复 `experimental_stack=true` 并重启到 PID 2565（探针仍安装，无 FATAL）。完整原始日志 `../work/round45_user_capture.log`、分析 `../work/round45_glass_geometry_analysis.md`。

**第45轮补充评估：实验列表调用条件（用户问“现在实验测试列表能否满足调用条件，还缺什么底层”）**：底层能力已具备：普通顶层行与本地展开子行已有 `NativeRowBackgroundPort.background`（克隆的真实 `NotificationBackgroundView`）；MiGlassCompat 只需要普通 View；normal 42 项与 `MiGlassSdf(width, actualHeight)` 均已实测。还没满足的是接入层，不是渲染底层：① 目前没有对卡片 background 调 `setMiGlassCompat` / `setMiViewMaterialTypeCompat` 的 apply/clear 方法；② 需从原 row 的 `notificationMaterialStateInteractor` 只读确认 `materialType==GLASS`（当前 host 尚未暴露该读取），固定实验可只做 normal，不必订阅主题；③ 高度/展开动画中要用 host 当前的 `actualHeight/state.height` 在布局后更新 SDF 尺寸（原生样本中 SDF 随 55→243→55 变化）；④ 非 GLASS、移除/折叠/回到普通背景时按原生 clear 顺序（blur mode 0、clear blend、42 项清零、materialType 0）恢复；⑤ legacy BigPicture/RemoteInput/媒体卡片没有 `NativeRowBackgroundPort`（是模块 drawable 背景），不能按同一入口加玻璃，需单独加普通背景 View 或暂不做；折叠组单行预览由 group surface/Hybrid 背景管理，也不能再叠一层卡片玻璃。结论：普通原生模板的顶层行/展开子行可先直接做 NORMAL/GLASS 实验，无需再换底层 `NotificationBackgroundView`；上述接入与状态生命周期仍是缺口。

### 第46轮：实验列表普通卡片首次接入高级材质（2026-12-24）

- [x] 新增 `MiGlassCardPort`：对已有的 `NativeRowBackgroundPort.background`（真实 `NotificationBackgroundView` 克隆）复刻已确认的原生顺序：`setMiViewMaterialTypeCompat(0,bg)` → `setCustomBackground(notification_heads_up_transparent_bg)` → 从 `notification_element_blend_shade_color_1/2` 和 `mode_1/2` 取色/模式并反射 `NotificationUtil.applyElementViewBlend` → 读取 `array/notification_glass_params_normal` 42 项并 `setMiGlassCompat` → `setMiViewMaterialTypeCompat(1,bg)`。保存原 `mBackground` Drawable，clear 时按 `MiBlurCompat.setMiViewBlurModeCompat(0)`、`clearMiBackgroundBlendColorCompat`、42 项全零、type0 的顺序清理后恢复 Drawable。全部只作用于克隆背景，不传原 `ExpandableNotificationRow`，不修改原中心。
- [x] `NativeRowStatePort.isGlassMaterial()` 只读获取 `row.getInjector().notificationMaterialStateInteractor.materialType` 并比较 `GLASS`；`TreeRow.showFullContent` 在 `fullSurface instanceof NativeRowBackgroundPort` 时只有 GLASS 才 apply，否则对已激活 wrapper 调 clear。`TreeRow.applyStackState` 的非组路径调用 `MiGlassCardPort.updateHeight(wrapper,state.height)`，按当前（含动画裁剪的）行高度调用 `setMiGlassSdfMaxSizeCompat(width,state.height)`；宽度使用背景 View 的布局宽度（本机为 1332），不是已废弃的 1440。
- [x] 第一次安装玻璃卡片构建后重启一次，SystemUI 被 `ActivityManager: Too many Binders sent to SYSTEM` 杀死，LSPosed 记录 `System UI crashed too many times, stop all modules and enter safe mode`（之前本轮和上一轮多次重启的累计也到阈值）。按用户规则已直接 `adb reboot`，等用户解锁并重新配对无线 ADB（新端口 `10.40.46.146:37537`）后继续。**这次崩溃尚不能归因于某个 API；只确认 reboot 后同一玻璃逻辑能应用且不再立即死亡。**
- [x] 重启后 PID 4797 应用 2 条 `MiGlass card apply`，当时宽高 0；首次截图出现过大的深色块/灰底等视觉异常（`../work/round46_glass.png`、`round46_glass2.png`），未能确定原因。加入 SDF 尺寸日志后重启至 PID 18025，10:17:12 三张普通卡应用成功：`MiGlass card apply ... params=42` ×3，随后 `MiGlass card SDF w=1332 h=188/243 bg=...`。截图 `../work/round46_glass3.png` 三张普通卡片出现正常圆角、浅色描边与半透明玻璃底，用户确认“玻璃卡片正常”。该轮没有再次出现大块暗区；异常原因仍未查明，不作为已解决。
- [x] 后续窗口内通知变为 4 根、其中一组 6 children；用户又实际点开组并收起（`stack group animation type=10021/10022 duration=550`），期间新增 5 次 `MiGlass card apply`、SDF 随动画从 188/243 降到约 56（group child 的 state.height）再恢复；没有新的 FATAL。未在用户操作时截到组展开的玻璃截图，不能仅凭操作日志声称展开态玻璃视觉也通过。最终 PID 18025 稳定，无 FATAL。
- [ ] 当前已验证的是：普通顶层全卡（native template 行）在 GLASS 状态下有玻璃静态观感，且按 state.height 更新 SDF。未验证：非 GLASS clear / fallback 实际走查、组 surface 和折叠单行预览的玻璃（本入口不覆盖）、展开态玻璃专门截图、快速滚动/半退出中玻璃、通知移除后的材质清理与 detach。BigPicture/RemoteInput/媒体 legacy 行仍不算覆盖。`isGlassMaterial()` 只是读取原互动器，不订阅主题切换（用户已说不做主题切换）；状态在最终版本间变化时不会自动 reapply。P1/P2/P3/P4 仍未完成。

### 第47轮：删掉展开态整组玻璃、补 legacy 回复卡玻璃（2026-12-24，用户反馈驱动）

- [x] 尝试在 `updateGroupBackground` 给折叠/展开组 surface 都加玻璃后，用户展开「MergeShade 测试通知(6)」报告：展开后整组一层大圆角玻璃、每个子卡又一层，和原生只有子通知卡玻璃不一致；同时折叠组预览三行/两行在玻璃框里不居中、组内第一子行离组标题远；可回复卡仍是描边。已确认这是上一版把组 surface 也当普通卡片造成的首项视觉差异。
- [x] 改为**仅折叠态组 surface 使用玻璃**；`expanded=true` 时对 `groupSurface` 调 `MiGlassCardPort.clear`，展开后只保留子通知自己的玻璃。用户复测确认“组底已消失，子行玻璃正常”（截图见用户 QQ 10:30 图片及 `../work/round47_group_expanded_bug2.png` 修复前对照）。
- [x] 给 legacy 回复卡的 `fullContent`（`NotificationOverlayView.createRow` 的 LinearLayout）增加的普通 `NativeRowBackgroundPort` 包裹第一版在组子行上仍无背景：原因是 `syncNativeBackground(fullSurface)` 没传 `forceChildVisible`；原 native center 中该回复 row 还是折叠态（`mShowNoBackground=true`），克隆背景被同步成 visibility=8。改为与 native 模板子行相同的 `syncNativeBackground(fullSurface, collapsedGroupAction != null && !groupPreview)`，安装到 PID 31607 后用户复测确认“回复卡现在已有玻璃背景”。legacy 结构、回复按钮和原模态交互保持；回复交互未在本轮重新操作。
- [ ] 两个仍被用户指出的布局观感未改：①折叠组两/三行的上下留白不居中；②展开后首个子行离组标题过远。对照原生 `getIntrinsicHeightAosp`：折叠 branch 从 `collapsedHeaderMargin + currentHeaderTranslation` 起，child 高度/间距后 `+ mCollapsedBottomPadding(26dp)`；原生 09:47:08 QQ 组 actualH=259、child actualH=55，和 3×55 + 2×11 + 26dp 的数值一致，**当前 top=0 + bottom=26dp 的“上紧下空”是原生公式的结果，不是本轮玻璃独有**。展开 branch：`getGroupHeaderHeight()` 展开值=header measured + top16dp+bottom4dp，且不再加 additionalExpandedHeaderMargin；此前原生 manager 展开样本文字上沿到第一子行标题上沿约189px，本轮本地展开实测193px（差约4px）。因此暂不擅自改布局，以免偏离原生；若用户仍有同组 native 对照，需再比对。
- [ ] 未验证：组 surface 折叠玻璃展开/收起时的视觉过渡是否会出现一帧残留、回复卡清除回退；`clear` 非 GLASS 路径；legacy 回复卡在非组顶层是否有玻璃（同代码分支应覆盖，但未单独验证）。此轮无 SystemUI FATAL；日志中唯一 FATAL 是 10:28:25 的 `com.android.shell`（LSPosed Manager 启动异常，PID 25212），不是 SystemUI。当前 PID 31607，experimental_stack=true。

### 第48轮更正：`experimental_stack=false` 显示的是 v1.1.5 旧列表，不是系统原生通知中心

用户指出：把 `experimental_stack` 改为 false 后屏幕上的是**原有 v1.1.5 notice list（模块的 NotificationOverlayView 旧列表）**，不是 SystemUI 原通知中心。这个纠正成立。我曾把 `round48_native_collapsed.png`、`round48_native_group_crop.png` 和其上的“原生组折叠只显示 2 行、徽标数量、布局间距”当作原生对照，属于错误证据，全部作废；也不能据此断言实验列表和原生在折叠行数/居中/组头间距上一致。

- 配置已恢复 `experimental_stack=true`，重启系统 UI 回到实验列表。以后不能把关闭实验开关当作原生 SystemUI 界面；真正原生界面的截图需要在模块覆盖层之外取得，或者仅使用源码/运行时 hook 证据。
- **仍然有效的证据**：`MiGlassProbe` 只记录祖先为真实 `ExpandableNotificationRow` 的 `NotificationBackgroundView`。旧模块列表的 `ListNotificationRow`/`NativeRowBackgroundPort` 没有该祖先，因此那些 `MiGlass42`/`MiGlassSdf`/`MiGlassGeom` 记录来自后面真正的 SystemUI native rows，而不是旧列表自己的背景。42 项等于 `notification_glass_params_normal`/`on_keyguard`/heads-up dark、以及 SDF 随 actualHeight 变化这些调用参数数据仍成立。
- **被削弱的结论**：采样时用户操作的是旧模块列表，不是在原生中心上滚动/展开；“用户滚原生列表时没有新的 MiGlass42 / 几何来自滚动位置”这类因果推断不可靠。`MiGlassGeom` 中的 rowSX 0.6–1 等变化仍说明原生行确实被控制中心展开/退出过程缩放，但不是从原生滚动得到的；SDF 变化时段也可能来自旧列表的组展开通过共享 manager 带动了原 row。第45/47轮中拿旧列表截图与实验列表比的“原生间距 189/259”仅可看作实验 host 之前由 native manager 展开时的基线，不是原生 UI 截图证据。
- 第47轮“折叠 top=0+bottom26dp、展开 header 16+4dp、因此两项观感与原生公式一致”的结论仅来自反编译公式/运行参数，不能再由 `round48` 的截图支持；是否与真实原生 UI 一致仍需独立的原生对照。当前的实验玻璃卡片、组底仅在折叠态、回复卡玻璃这几项功能不受此更正影响：它们在本轮用户操作里已被确认。

### 第49轮（分析）：折叠组预览为什么偏上——漏了 native 折叠态 `getGroupHeaderHeight()` 的 top inset

- 重新以 **真实 SystemUI native row 的 MiGlassGeom 数据**（不是旧 v1.1.5 截图）对照：09:57:52.901 的 `com.yxtomasz.richnotiftest` 组 `rowScreenY=347, actualH=259`，组内四行 child 的 `rowScreenY=383,449,515,581`，即首个预览相对组顶 **+36px**（13dp），行距66=55+11。可见 native 折叠预览不是从组顶 y=0 开始。
- 原生 `NotificationChildrenContainer.updateState()` 开头 (smali 6225-6239) 为：
  `v3 = getCollapsedHeaderMargin() + mCurrentHeaderTranslation`；`v4 = getGroupHeaderHeight() + v3`。
  `NotificationChildrenContainerInjectorImpl.getGroupHeaderHeight()` 在 **mChildrenExpanded=false** 时仍然返回 `mAdditionalExpandedHeaderMargin`（MIUI 普通样式 = `notification_children_container_top_padding_miui` 13dp ≈36px），只有 expanded 才返回 header measured + top/bottom。也就是说 native 折叠态也会先给 children 一个 13dp 的顶部 inset。
- 当前实验 `NotificationChildrenContainerPort.onMeasure()`：折叠态 `layout.headerRegion=0`（`groupLayout()` 只在 expanded 时读取 getGroupHeaderHeight），`y = headerRegion + collapsedMargin`，因此首个子行 y=0；再用 `lastVisibleBottom+bottomPadding(26dp≈72px)` 得到高度。结果是顶部0、内容187px、底部72px，即视觉上贴顶偏上。native 同样是259px高，但首行从36开始，能放下3行(187px)，组底到570只剩36px，恰好上下各36px 居中——native 并不是缩小 bottomPadding，而是 **top inset 吃掉了部分保留的 bottom 空间**。
- 所以根因不是圆角/玻璃绘制，不是单个 preview 的 `minimumHeight`，也不是 native 的 bottomPadding 本身；是实验 port 在折叠态漏了 native `updateState` 的 `getGroupHeaderHeight()` 初始 Y（13dp）。另 `mCurrentHeaderTranslation` 也尚未从原生字段进入 `GroupLayout`；稳态折叠实测为0（36px=13dp），但动画中间值需要后续一起核对。
- 修复方向（未在本轮改码）：折叠态给 children 起点加 `mAdditionalExpandedHeaderMargin`（13dp），但**不能直接把 intrinsicHeight 也 +36**；native `getIntrinsicHeightAosp()` 的折叠高度仍按 collapsedMargin+children+childPadding+bottomPadding=259 算，36px top inset 是额外吃在底部留白里，否则会变成295px。需要把“可见子行位置”与“组测量高度”分别按 native 两个公式实现，并保留 expanded 时已对照的 headerHeight 分支。展开态首行偏移问题另按 `updateState` 的 additionalExpandedHeaderMargin/divider 与 `getIntrinsicHeight` 的相互抵消逐项核对（还没得出结论，不能用旧列表截图）。

### 第50轮：把 native group 的两个纵向公式接进 `NotificationChildrenContainerPort.onMeasure`（2026-12-24）

- [x] `GroupLayout` 新增读取原生 `mCurrentHeaderTranslation`；`onMeasure` 不再让 “child y” 与 “总高度” 共用一个累加器，分别按原生：
  - `updateState` 的起点 `collapsedHeaderMargin + mCurrentHeaderTranslation + getGroupHeaderHeight()`；折叠 MIUI 的 `getGroupHeaderHeight()` 用 `mAdditionalExpandedHeaderMargin`（13dp，不是0）；展开用 header measured + top16dp+bottom4dp，首子行再加 divider（MIUI不再加 additional），后续子行展开加 divider、折叠加 childPadding。
  - `getIntrinsicHeightAosp` 的起点只算 `collapsedHeaderMargin + mCurrentHeaderTranslation`，折叠循环后加 `mCollapsedBottomPadding`；展开循环首子行才把 `mAdditionalExpandedHeaderMargin+divider` 算进去，最后按 `getIntrinsicHeight()` 加 `getGroupHeaderHeight()-mAdditionalExpandedHeaderMargin`。两者数值抵消后总高度保持原生值（不是把顶层 13dp 再加进整组高度）。
- [x] 安装重启后 PID10483/`experimental_stack=true`；`round49_group_center.png` 中折叠组仍高256px。UI dump：组 surface y1294..1550（256），首行文本 y1330（+36），末行文本 bottom1514（+36），上下各36px对称；旧代码是该为 top0、底部72px。用户复测：“折叠已居中”。这证明漏掉的 top inset 就是根因，而不是玻璃/圆角或单独 preview 的最小高度。
- [ ] 用户仍反馈“展开的首行通知与标题栏距离依然偏远”。本轮展开公式没有改：本地展开时 `headerRegion` 仍等于 header measured + top16dp 44px + bottom4dp 11px，再按 native updateState 加 divider22，实测组顶1239、header [1239..1322]、第一个 child outer top1395（156px差）。原生公式本身如此；我当前缺少真正 SystemUI 原生展开的同组截图作 UI 对照（`round48` 是 v1.1.5旧列表，不能作证）。需向用户确认是否要牺牲 native 距离做视觉微调，或拿真实原生截图/值再比对；不能把“看起来近”当作 native。
- [ ] 尚未重新验证：展开后组头部渐变、SDF updateHeight 序列、折叠后再次居中（用户已确认折叠居中；展开后未截到新的示意图）。当前构建无 compile error，启动后 PID10483 且 `experimental_stack=true`。

### 第51轮：对照真实原生截图定位展开 header 间距——top padding 应在 header 上方，而不是 measurements 下方

- 用户提供真正 SystemUI 原生截图和实验列表同组截图（QQ 文件 `a31d0840..._720.jpg` / `2786d3f3..._720.jpg`，已裁图 `../work/round50_native_header_crop.png`、`round50_exp_header_crop.png`）。同为1280宽截图：原生 title 字形 top187→首个child卡片 top226（约39px），实验 title top222→child top278（约56px），差约16-17px（按0.4缩放≈40-44设备px=约16dp）。组总高/卡片缩放基本同档，不是整屏缩放差。
- 根因是上一轮 `NotificationChildrenContainerPort.onMeasure` 虽算对 `headerRegion = header measured + top16dp + bottom4dp`，但 `onLayout` 仍把 header 放在 `y=0`。于是 header measured 后的全部 top+bottom padding 都留在 header 下方；原生截图表明 top16dp 位于 header 文字上方，header 下方只应到 bottomPadding+divider。**child Y / intrinsicHeight 数值不变**，只移动 header 在 header region 内的位置。
- 修复：`NotificationChildrenContainerPort` 在展开、MIUI、非 bundle 时计算 `headerTopInset = ListMetrics.groupHeaderTopPadding(context)`，`onLayout` 改为 `header.layout(0, headerTopInset, ..., headerTopInset+measuredHeight)`。安装重启 PID17189 后用户确认“展开状态时正常了”（首子通知距离与原生截图一致；组 header 未裁）。
- 随后用户发现**收起动画的第一帧标题栏跳到旧位置**。原因：`childrenExpanded` 在收起一开始变 false，`onMeasure` 立即把 headerTopInset 归0，但 `headerFadeActive` 仍让 header 以 alpha 1→0 淡出，因此跳回后才淡出。原生是渐隐而非瞬间跳位。加入 `NotificationChildrenContainerPort.setHeaderFadeActive(boolean)`（由 host 在 updateGroupVisibility / applyStackState 同步），判断 `headerUsesExpandedInset = childrenExpanded || headerFadeActive`；fade 结束、`applyNativeHeaderTransition` 置 header GONE 后才撤回 top0。port setter 在折叠中变化时 requestLayout。
- 安装重启 PID21680，用户复测选择“收起淡出稳定，折叠仍居中”；日志可见 11:07:19–22 反复 expand→collapse `requested=true/false actual` 与 original=false（本地状态，未写原生 manager）。当前无 SystemUI FATAL；日志中唯一 FATAL 仍是 10:28:25 `com.android.shell`（LSPosed Manager，PID25212）旧记录，不是本轮 SystemUI。
- 当前已通过：折叠三行上下对称36/36、展开 header top padding 位置与原生截图相符、收起 header 渐隐不跳位、子行玻璃/回复玻璃保持。仍未做完整 stack 动画指标（如 native currentHeaderTranslation 的渐变动画、group 高度/子行高度 animator 参数本身仍为模块近似），以后动画细节轮继续。

### 第52轮（对表）：按《动画列表.txt》与旧线路 Folme 经验，动画还缺哪些底层

- 已有可复用底座：`MiuixSpringEase` 已按 Folme `SpringOperator.updateValues` 的解析传播搬过数学（w0/c/wd、首帧双更新、平衡阈值、按幅度算时长），并有 `groupAlpha/groupTranslation/groupScale/groupExpand/groupCollapse` 的 per-index 参数；旧线路也有 `RowTouch`、`swipeSnapBack`、`TransformState` 等经验。**不缺少“弹簧公式”本体，缺的是把它变成当前 host 的逐属性、可中断状态机。**
- 最大缺口 1：**有状态逐属性物理驱动**。`MiuixSpringEase` 仍是 Interpolator(0→1)，没有每个属性的 current value / velocity，不能中途改目标并继承当前速度；`StackStateAnimatorPort` 是一整个 `ValueAnimator` 的单一全局 fraction + FAST_OUT_SLOW_IN，且所有属性共速。这是“惯性传导、中断、反向、速度衔接”的硬前置。需移植/自建类似原生 PhysicsPropertyAnimator 的 property runner（每属性阻尼/响应、初速度、延时、可重定向、每个属性独立 snap/结束），或至少一个可持续步进的 velocity-aware Spring 状态机。
- 最大缺口 2：**动画事件调度/延迟**。`AnimationFilterPort` 只有 animateAlpha/Height/TopInset/Y/Z/Scale 六个布尔，`AnimationPropertiesPort` 只做 duration 取最大 + filter OR，`delay` 恒为0；没有原生 `AnimationFilter` 的属性 tag 判定、每属性时长、每 view delay、取消/重入/结束回调的完整调度。`StackAnimationEventPort` 目前主要只有组展开/收起的两个事件，增删/重排/内容更新的 event 生产还没接。没有这个层，动画列表中的“逐张推动/补位”的相位差和连续事件重定向无法实现。
- 最大缺口 3：**完整目标状态源**。`StackScrollAlgorithmPort` 还是稳定场景的简化版（y/gap/height 为主，z 固定0；没有 shelf/headsUp/AmbientState 全字段）；`NotificationChildrenContainerPort` 现在只保证普通 MIUI 组稳定折叠/展开的纵向几何，没有 `getGroupExpandFraction`、逐子行 alpha/scale/translation/z 的目标值生成，也没有把旧线路已实现的 group per-index 函数接回。动画前必须先由 P2 状态算出目标；不是仅靠调插值器。
- 最大缺口 4：**内容变换/异步内容生命周期**。`NotificationContentViewPort.applyContentState` 还是本地透明度过渡；原生 `TransformableView.transformTo/From`、CrossFadeHelper、icon/title/body/background 的 TransformState 方案还没用于实验 host。旧线路的 TransformState 经验可复用，但需要接到新 host 的 native template/单卡展开路径。
- 最大缺口 5：**手势→速度→动画的桥**。旧线路的 RowTouch/MiuixSpringEase.swipeSnapBack 已验证；实验 host 没有拖拽中的 fraction/velocity 输入，也不能把手势当前速度交给下一段 spring。当前 `StackStateAnimatorPort.resolve` 的 retarget 是从上一帧值线性开始，不保留速度。要覆盖“跟手、松手、中途反向、取消回弹”，需先建立 gesture state/velocity 接口并共享同一份物理状态。
- 可立即开始的切片：**组展开/收起 per-index 动画**。静态目标值已有，MiuixSpringEase 的 groupAlpha/groupTranslation/groupScale 也已存在；可在不动 P4 的前提下先把这些曲线接到 `NotificationChildrenContainerPort` 子行并把 header fade 交给同一套状态机。其后若要继续通知增删/重排或中断反向，必须补缺口1–3；单条展开与内容高度/文字变换还依赖缺口4。此对表尚未改代码。

### 第53轮：把动画/触摸后续计划落到独立文档并建立 DSH 目标

- 新建 `ANIMATION_TOUCH_MIGRATION_PLAN.md`：以当前静态/玻璃/组纵向结果为新起点，明确「先触摸产生的共享交互状态，再动画消费；先做组展开/收起一条垂直切片」的决策，并列出后续共享属性所有权、有状态逐属性 runner、事件调度/delay、ViewState 目标值、TransformState 内容变换、gesture→velocity 桥的顺序与验收要求；同时保留 AGENTS 的触摸测试、SafeMode、无线 ADB、每轮写本 md 约束。
- 已建立 DSH goal：`goal-278cb57b-e226-4b8e-b080-9d9cac9bd9f6`（objective 引用 MergeShade_Migration_Notes.md、本 md 和新计划文档；最大轮数256）。新计划文件、文档与本轮日志都已写入；设备状态未改（上次 PID21680，`experimental_stack=true`）。下一轮按计划从共享交互状态和属性所有权接口开始。

### 第54轮（动画/触摸目标第1轮）：共享交互状态 + 有状态逐属性 spring 驱动底座

- 新增 `InteractivePropertyPort`：单标量属性共享状态（value/target/velocity/owner=NONE/TOUCH/ANIMATOR），复用 Folme `SpringOperator.updateValues` 的阻尼谐振子解析传播（含首帧双更新、dt封顶1/60s、0.75×minVisible 阈值、600帧上限、终点 snap）。支持 `beginTouch` / `setByTouch` / `releaseToSpring(target,damping,response,initialVelocity)` / `retarget`；重定向保留当前 value/velocity，不重置 frameCount。它是有状态属性 runner，不是 TimeInterpolator；本次未接入现有 `StackStateAnimatorPort.resolve` 的渲染路径，原全局 fraction 暂时保留以保持已验收静态/展开行为不变。
- 新增 `InteractiveViewStatePort`：每个 View 共享的 translationY / height / scaleX / scaleY / alpha / expandedFraction 六个 `InteractivePropertyPort`；`userLocked`、`dragging`、`gestureSequence`、`setTouchFraction`、`releaseTouchToSpring`、`captureFrom(view)`、`advance(dt)`。该契约明确触摸写入 fraction，状态层产生其它目标，动画消费，避免触摸/动画双写。
- `StackStateAnimatorPort` 新增 `WeakHashMap<View, InteractiveViewStatePort> interactions` 与 `interactionState(view)` 访问器（单所有者），`cancel()` 清理。当前尚未有调用者驱动它，**不改变当前 UI 行为，无需用户触摸测试**。
- 纯 Java 自测（work/spring_selftest，离线 javac）通过：0→100(damping .99 response .4) 25帧 snap；20帧后 value=97.476 时 retarget 到0不跳值，45帧 snap到0；touch 40 -> velocity+1200 -> target100，17帧 snap；dt=1s 被 cap 后首帧6.9679不冲飞。这证明底座状态/速度连续性；未证明真实触摸表现。
- 构建 `/app:assembleDebug -q` 无输出成功；安装成功并重启 SystemUI PID21680→6820，`onPackageReady` 与 native list hook installed 正常，`experimental_stack=true`，无 SystemUI FATAL（日志中的 10:28:25 com.android.shell FATAL 仍是旧 LSPosed Manager 记录）。本轮只落底座和存储入口，下一步接 `StackStateAnimatorPort` 的逐属性 runner、组展开 per-index 目标和 gesture→状态接口；目前与原生 PhysicsPropertyAnimator 的完整属性/调度仍有差距。

### 第55轮（动画/触摸目标第2轮）：把逐属性 spring 接进 resolve；用户确认平滑后，源码核对发现“继续到平衡”不是原生 group 逻辑

- 将 `InteractiveViewStatePort` 接入 `StackStateAnimatorPort.resolve`：group 事件期间 y/z/scaleX/scaleY/alpha/height/clipTop 逐 View、逐属性用 `InteractivePropertyPort` 的 value/velocity 状态替代单一 fraction 的 lerp；`StackStateAnimatorPort` 每帧按真实 System.nanoTime dt 推进，新事件/新 target 走 retarget（保留当前 value/velocity），550ms ValueAnimator 只保留作事件 clock/header fade progress。当前组事件统一用 `.99/.4`（展开）和 `.99/.7`（收起）；per-index 曲线尚未接。
- 首次安装 PID9257 后用户实测：收起最后有 7px 级跳帧（文字快到位时直接跳到目标）。原因：`InteractivePropertyPort`/Folme `SpringOperator` 的 .99/.7 用平衡阈值算，200px 需约817ms，而 ValueAnimator 在550ms `onAnimationEnd` 调用 `settleInteractionAnimations()` 直接 snap。已加 `startPhysicsContinuation()`：550ms主事件结束若仍有 active spring，则继续以同一逐属性状态推进到平衡，期间 fraction=1。PID24518 用户复测“动画正常了”，并要求核对原生是否这样。
- **源码核对结论：不是。** `StackStateAnimatorInjector` 把 `mCurrentLength` 设为事件长度（GroupExpanding/Collapse 是550ms），`StackStateAnimator.initAnimationProperties` 把 `AnimationProperties.duration = mCurrentLength`；`StackStateAnimator$1.getCustomInterpolator` 对 group expanding/collapse 的 alpha/y/scale 等返回 `GroupExpandingEvent.GROUP_EXPAND_INTERPOLATOR` / `GroupCollapseEvent.GROUP_COLLAPSE_INTERPOLATOR` 或 `getInterpolatorForIndex`，这些类里面的常量是 `PhysicBasedInterpolator`（不是 Folme `SpringOperator`）：展开 `.99/.4`、收起 `.99/.7`。`miui.utils.animation.PhysicBasedInterpolator` 的归一化 t=1 返回1，且 `.7` 在 t=.99 约为1.00096、t=.9约1.002，在550ms事件内已到位，没有“再继续到平衡”的阶段。当前 `startPhysicsContinuation` 使数值平滑但不是 native，**下一轮必须改为原生 PhysicBasedInterpolator 固定550ms/per-index 曲线，并撤掉该延续补偿**；`InteractivePropertyPort` 可作为触摸中断的状态层保留，但不能拿 Folme `.99/.7` spring 当 group 高度动画。

### 第56轮（动画/触摸目标第3轮）：撤掉 Folme continuation，改回 PhysicBased 550ms 并接 per-index；用户仍觉得“特别快”

- `StackStateAnimatorPort` 已移除 round2 的 `InteractivePropertyPort` 对 resolve 的接管、`advanceInteractionProperties`、`startPhysicsContinuation` 和 550ms末额外 settle 的路径（这些不是 native group 动画）。`InteractivePropertyPort/InteractiveViewStatePort` 保留为之后触摸状态用。
- 现在 group 事件：`ValueAnimator.duration=mCurrentLength=550`、内部用线性 clock，`interpolatorForEvent` 展开 `PhysicBasedInterpolator(.99/.4)`/收起`.99/.7`；`resolve` 每个属性用该曲线 `getInterpolation(local)` 的 f 做 lerp（不把过冲钳掉），`progress()` 仍给 header/content 一个钳到0..1的同一曲线值。无 continuation；终点在550ms到达。
- 已按原生 Companion 公式接 per-index：`NotificationChildrenContainerPort.attachedChildIndex/Count` 取真实子行 index/size；expand 的 alpha damping .9→.99 / response .2→1.0（index1..size-1），translationY damping .9→.99 / response .4→.66，scale damping .9→.99（i/7封顶）/response .8→1.0（i/(size-1)）；index0和未支持属性用 event default；collapse alpha .99→.9、.6→.2，translation/scale 统一 .99/.7。**注意只换了 index 曲线选择，collapsed初始scale/translation目标等 per-index ViewState target 仍沿用上一状态，不等于完整 group per-index state。**
- 安装重启 PID 2006→5800；用户先反馈纯默认 PhysicBased 后“动画特别快，看不出来”。接入 per-index 后再测仍反馈“仍然特别快 / 几乎瞬间”。日志中 group start→end 仍为约 565–566ms（例如 12:32:50.607→51.172），说明不是因为 duration 错；根高度在 `12:32:50.608 h=1551 → .623 1247 → .631 969 → .639 770 → .648 609 → .656 465 → .664...`，约 50–70ms内已完成大部分，是 `.99/.7` 曲线在归一化550ms下前段极快的固有形状：该曲线在 t=.1 已0.957、t=.2约1.12（过冲）。`PhysicBasedInterpolator` 并非慢阻尼的 Folme spring。
- 但这不等同于“已有完整原生速度验收”：原生 group 的 per-index **初始 scale/translation/alpha target**（如折叠态 children 的 scale）以及 `getGroupExpandFraction` 等尚未搬，待后续按原 `updateState` 完整目标值核对；目前只能确认所走 interpolation/duration 与源一致。用户觉得过快暂时没有进一步偏离原生曲线去调参。

### 第57轮：复核“仍然特别快”的时长/缩放因素，保持源曲线不调参

- 再次核对设备：`animator_duration_scale` 为 null（默认1），window/transition=1.0；日志里 group start→end 约565–566ms，`mCurrentLength=550ms` 一致，ValueAnimator 没有被截短。按原生 `StackStateAnimator$1.getCustomInterpolator` 逐分支，组容器/子行确实使用 `PhysicBasedInterpolator`，没有发现需要额外乘 duration scale 或延迟才能到的 native 路径；`mCurrentAdditionalDelay` 也不是能给550ms补出数百ms的依据（当前组事件 delay=0）。
- 从日志 `h=1551→1247→969→770→609→465…` 的时序看，约50–70ms已经过了大部分位移；这来自 `.99/.7`（以及展开 `.99/.4`）物理曲线在归一化0..1时间轴上的前段速度：`t=.1` 约.957、`t=.2` 约1.12过冲等。之前“感觉正常”的版本是因为误接了 Folme SpringOperator（约817ms）与 continuity；那不是 native。现在改为源曲线后，压到源定的550ms，不应再用调参掩盖。
- 但仍不能确认真实原生体感完全一致：本轮没有原生 group 动画的帧时间/录屏，只按反编译插值与实际时长核对。仍需用户提供原生录屏（或明确接受源推导）来判定“快”是否是原生本来的观感；同时把未搬的 per-index 初始 target（折叠子行 scale/translation/alpha）补完整，不能用它们替代插值器。当前代码未再改曲线参数。

**第57轮补：用户给出原生录屏 `...Video\2026-12\Ori\ef1f21df6c35e1f36e970e1a2b12bc59.mp4`。** 1920x1282、89.77fps、6.83s；用户标：展开约2.1–2.7s、收起约4.1–4.7s。抽帧（`../work/native_anim_measure`）做全帧差对最终帧的变化趋势：展开在约2.24s开始明显变化，2.35约33%、2.46约70%、2.57约89%、2.68约94%，随后少量尾段到约3.0；总体与用户所说约0.6s一致。**原生并非“几乎瞬间”，也并非<100ms 就到位**；当前我们日志的系统事件仍565ms，但折叠组高度在前约50–70ms已从1551降到约465（约84%），比录屏观测的推进明显更前倾。故“按源使用 PhysicBasedInterpolator 就必然同等快”的断言没有被录屏支持：要么该曲线经原生其他时间/属性路径处理（如不同属性/延迟/插值器只有部分是 .99/.4），要么我们应用 `getInterpolation(local)` 的时间轴/初始状态仍不对。下一步必须以录屏逐帧为基准复现进度曲线（先从视频量取准确 progress/time，不要先改 .99 或 550 参数）；此补记只分析，本轮未再改代码。

### 第58轮：用 ffprobe 精确帧时间校正录屏测量；`getCustomInterpolator` 不是所有属性共用 PhysicBased

- 用 ffprobe 全帧时间（608帧）映射之前抽出的帧：expand 的首/末实际时间约 1.9067…3.0440（103–104帧），collapse 3.9026…5.0446（104帧）。全帧差（对最终帧）的连续变化：expand 主段约 2.245→2.602（约0.36s；2.62后只剩很小尾差，3.0可能有另一动作）；collapse 主段约 4.134→4.557（约0.42s；4.99后另有变化）。因此“2.1→2.7”的目测含点击延迟/尾段；主运动并非近即时。我们现在把物理曲线从 `local=0` 立即推到 `.99/.4` 前段极大值（t=.1 已1.12）导致日志高度变化约50–70ms走80%，仍比录屏主段快得多。
- 源中另一关键条件：`StackStateAnimator$1.getCustomInterpolator` 只有在 view 是 Expansion-changing ExpandableNotificationRow 时对各种 property 调用 Group…Companion.getInterpolatorForIndex；该 Companion 只对 **ALPHA、TRANSLATION_Y、SCALE_X/Y** 返回 PhysicBased；对其他 property（height、translationZ、clip 等）返回 **null**，于是 PropertyAnimator 回退 **FAST_OUT_SLOW_IN**。还有 NotificationBackgroundView / NotificationContentView / top-level translationY 的独立分支。我们目前把 group event 的默认 PhysicBased 应用于所有属性，这是没按分支来的；且根 group row 的方向分支 (`isGroupExpanded` / `isChildInGroup`) 需要照原样接。
- 下一轮应做：按 property 类型选 native 曲线（alpha/translation/scale per-index 的 PhysicBased，其余 group 子行 property 回退 FAST_OUT_SLOW_IN；根 group row 与背景/内容按原分支）；再用录屏逐帧 progress 比对，而不是统一用 `.99/.4`。暂未再改代码。

### 第59轮：在真实 SystemUI 加只读 `GX` trace，用户触发展开/收起，发现缺失的初态 scale/alpha 与更多属性分支

- 新增 `GroupAnimationTraceProbe` 并在 SystemUI classloader 安装 3 个只读 hook（新 PID18293）：`StackStateAnimatorInjector.startAnimationForEvents(ArrayList,long)` 入参/事件列表、`StackStateAnimator$1.getCustomInterpolator(View,Property)` 的返回 interpolation 参数、`PropertyAnimator.startAnimation(View,AnimatableProperty,float,AnimationProperties)` 的实际目标/时长/delay/current view 值。只在事件含 `0x2725/0x2726` 时开5秒窗，`GX` 前缀，不改参数不记通知正文。用户已在原生通知中心触发展开+收起；原始日志 `../work/round59_gx_trace.log`（74行 GX）。
- trace 结论 1：expand `12:46:41.365 GX t=0 events n=1 delay=0 types=10021/550`；collapse `12:46:44.247 ...types=10022/550`。`additionalDelay=0`，各 PropertyAnimator 的 duration=550、delay=0，确认没有额外 delay 或隐藏倍速。也看到 trace 里 expand 的 child scale property 从 current `scaleX=0.95/0.9` 动画到1.0；collapse 反向到0.95/0.9。**这说明 native 折叠态子树已有不同层的缩小初值，expand 是 0.95/0.9→1，collapse 是1→0.95/0.9；我们当前 collapsed child state scale 仍是1，这是用户看到“点击先有卡片缩小、再展开”的结构缺口之一。** 对应背景 `NotificationBackgroundView` 和内容容器 `FrameLayout` 都各自在动画 scaleX/scaleY。
- trace 结论 2：getCustomInterpolator 不是统一 `.99/.4`；expand 的 child `ExpandableNotificationRow.translationY` 解码 r/w 近似 damping/response = .900/.400、.945/.530、.990/.400（三个 child row）；NotificationBackgroundView alpha 的 ~damping .900/resp .200、.945/.600；GroupHeader alpha .990/.200；背景/内容 scale 有 .900/.800、.913/.900 等；collapse 的 child translationY 为 .99/.7，BackgroundView alpha .99/.6/.945/.4，scale .99/.7 等。`AlphaOptimizedView`、`NotificationTopLineView`、`NotificationGroupHeader.translationY` 等大量 return null（会走 property 原来的 FAST_OUT_SLOW_IN）。这证明 native 的分支依赖 view 角色 + property + index，不能对整棵 view 树统一用默认 PhysicBased；当前我们的 groupChildInterpolator 还缺背景/内容 view/index 的真实公式。
- trace 结论 3：本轮 `PropertyAnimator.startAnimation` 只记到了 scaleX/scaleY；alpha/translationY/height 等在这个 window 中没有走这个入口（或走了其它 ViewState/动画路径），不能把‘没记到’当没有。下一次若仍需，补 hook `ViewState` 的 alpha/translation/height 动画入口（只读），并记录 child index/size（GX 的 t 与 view key 可关联）。当前已证明上述缺口，足以先补静态 collapsed scale/alpha 和目标属性分支。
- 用户问题“是不是还缺一些逻辑”：是，至少缺：折叠态每层子卡 scale=0.95/0.9 等初值、alpha/背景按层状态、group header 单独 .99/.2 alpha、背景/内容角色的 interpolation/目标、以及若干属性返回 null 时用 FAST_OUT_SLOW_IN 的正确分支。下一轮依据 GX 逐项补这些，不调参。

### 第60轮：扩展 GX hook（ViewState/实际高度/setGroupExpansionChanging）后第二次原生 trace

- 在 PID20866 新增 hook：`ExpandableNotificationRow.setGroupExpansionChanging(Z)`、`ViewState.startAlphaAnimation/startX/Y/ZTranslationAnimation(View,AnimationProperties)`、`ExpandableNotificationRow.setActualHeight(int,boolean)`；都挂 `GX` 同会话门控。用户再次在原生通知中心点击预览展开+收起，新日志 `../work/round60_gx_trace.log`（PID20866 的 GX 253行；其余是上一轮旧行）。
- **事件/高度**：expand `GX t=0 events n=1 delay=0 types=10021/550`。同一t=0 `height` root group `ExpandableNotificationRow@ea1175c ... child=false expanded=true ... h=878`（随后2.5秒没有 root height变化）。3个child的高度也在t=0–2立即为243/243/188。collapse `t=2523 types=10022/550` 后才看到 height `877→875→…` 的逐帧下降。由此证实 `GroupExpandingEvent` **filter 无 animateHeight**，展开不是靠 group actualHeight 动画，而是child translation/alpha/scale 露出；`GroupCollapseEvent` 有 height 动画。我们在PID21998前一直用 `groupGeometry` 强制对 expand 的 height 也 lerp，是多余逻辑（本轮已去掉 `|| groupGeometry`，只 `filter.animateHeight` 时 height 动画）。
- **展开实际 ViewState**（t=0..7、duration=550、delay=0）：
  - child `ExpandableNotificationRow.translationY` from→to：1002 `168→635`，1004 `102→370`，2002 `36→160`（key对应aggregate组的3个child）。
  - 这些行的内部 `AlphaOptimizedView` 还有 `translationY 146→613 / 80→348 / 14→138` 与 `alpha 0→1`。
  - `NotificationTopLineView.translationY 0→26`；`NotificationGroupHeader.translationY 119→44`、alpha0→1；`ImageView.alpha 1→0`、`FrameLayout.alpha 1→0`（折叠内容退出的分支）。
  - `NotificationBackgroundView` alpha0→1；`AlphaOptimizedView` alpha0→1；等。
  - t=10..11 再次出现同一批 vstate 调用但 `AnimationProperties.duration=0`（native内部二次 application，不是另一个50ms动画；最终真实视觉由第一次550ms的 ObjectAnimator 决定）。
- **scale 来源**：只有 `PropertyAnimator.startAnimation` 记到了 scaleX/Y，view 是 `NotificationBackgroundView` 和少量 `FrameLayout`（不是 `ExpandableNotificationRow` 本身）：expand current0.95/0.9→1.0；collapse 1.0→0.95/0.9。`getCustomInterpolator` 参数与上一轮一致（child 的 translationY：.900/.400、.945/.530、.990/.400；background alpha .900/.200、.945/.600；GroupHeader alpha .990/.200；scale .900/.800、.913/.900；当前我们 `groupChildInterpolator` 的 index0 scale 返回 null 与 GX 不符——GX显示index0也有 .900/.800）。
- **没有捕获 `setGroupExpansionChanging(true)`**：新 hook 只记录到 t=3089（collapse结束后）的 groupChanging=false，arm 是 `startAnimationForEvents`；说明此方法不是展开前的前置 point，之前“点击先缩再展开”的 press 阶段仍未被 trace 捕获，不代表没有。

### 第61轮：试加 collapsed scale 导致实验折叠预览被缩小 → 按用户要求立即回退

- 依据第60轮 GX，本轮曾把 `NotificationChildrenContainerPort.onMeasure` 的 child target scale 设为折叠 `1-0.05i`（1/0.95/0.9），并让 groupChildInterpolator 的 scale index0 也用公式。用户复测后明确：**“折叠态预览通知被修改了：逐层缩小并缩进（不应该）。回归上一版，停下来。”**
- 原因结构上：GX里的 scale 仅作用在 `NotificationBackgroundView`/内部 `FrameLayout` 子层（expand 从.95/.9到1，collapse反向），不是 `ExpandableNotificationRow` 整行；我们把 scale 设到自建 `TreeRow` 整行/折叠预览上，把图标文字一起缩了。native 的折叠可见预览是独立 Hybrid/single-line 内容，与 full row 的内部 layer 不是同一状态目标。**已回退**：删除 `NotificationChildrenContainerPort` 里的 `state.scaleX/scaleY` 折叠赋值；恢复 groupChildInterpolator 的 index0 scale `return null`；保留前一轮已经单独验证的 `height` 仅 filter.animateHeight 的修正与所有 GX trace hooks。重新构建/安装后 SystemUI PID23530→26064。按用户要求不再改动画代码。
- 当前待办：区分 native 的 full child 内部层状态（GX观）与 collapsed preview 的独立 Hybrid 路径，不能把前者直接套整行；补 trace 补全 click→press→expand 的 pre-event 段（setGroupExpansionChanging 未捕获到 true）；按照 GX 的真实属性角色校准 alpha/translation/scale，而不是用统一 state。

### 第62轮（P0）：给实验 host `StackStateAnimatorPort.resolve()` 加逐帧 `GR` 日志并确认没有重入/重建

- `experimental_stack=true`=true（重新查过 config），日志出现 `local group expansion` 与 `stack group animation start: type=10021/10022`，当前走实验 host，不是旧 `NotificationOverlayView.toggleGroup()`（旧 toggleGroup 仍在源码，但没有参与本次展开）；没有改550/曲线。
- 新增 `GR` 帧日志（仅 group 事件生效、封顶3000行）记录每次 `resolve`：t ms、generation、view class+identity，childIndex/size、fraction（linear)、local、fY/fA/fS、from/to y/alpha/scale、outS/outH、filterY/A/S；另记录 `GR restart`（旧 animation 仍在时 startPending）、`GR end`（lines count）、`NEWTRACK`/`RETARGET`。日志 `../work/round62_p0_gr.log`（PID10392，GX/GR 约969行）。
- P0 结论（一次展开一次收起）：
  - 仅 2 个 event：gen1 `10021/550`、gen2 `10022/550`；没有 `GR restart`；`RETARGET=0`；`NEWTRACK` 14=每次渲染的 7 个 view×2，都是该端的首个 track，没有同一动画内 target 重建。**排除重复启动、提前取消和 target state 重建**；当前就是单次正常 event。
  - expand t0 时 top-level rows/组根 y/alpha/scale 的 from==to（它们本来就目标不变），3个 child：`ci0 y36→156`、`ci1 102→366`、`ci2 168→631`；所有 child `fromA=toA=1`,`fromS=toS=1`（因为上一轮回退了 collapsed scale 和 alpha）。所以即使 f 产生中间值，**alpha/scale 实际没有任何可见变化**，就只剩 y 在动；这解释了为什么看起来“瞬间跳完/没有层级”。
  - 14ms 时 `frac=0.014545->local=0.014545`，但 `.99/.4` 的 f 已是 **0.383**；约前几帧 f 很快推进（与视频主段0.36s不同）。在没有分层（只有y）情况下更显瞬间。需按 P1/P2 先有独立层，再看曲线与时长；不能把继续加大 duration 当修复。
  - 逐帧日志显示 number：expand 482行、collapse479行，fraction 0→1，confirm `duration=550`。没观测到 retarget；约t=0帧重复7 view×2次是 layout 中两次 resolve，同fraction同target，不是多次 event。

### 第63轮（P1/P2）：拆出 background/content/header 动画层 + 逐层曲线；用户反馈“层级有但展开仍然过快”

- P1 结构：`ExpandableViewStatePort` 新增 layer 字段（bgScaleX/Y、bgAlpha、contentAlpha、headerAlpha、headerTranslationY，均进 copy/reset/sameGeometry）。`NotificationChildrenContainerPort.onMeasure` 只给 collapsed child 的 layer target：bgScale=`max(.5,1-.05i)`、bgAlpha=0、contentAlpha=0，**不写 state.scale**（TreeRow外层仍1）。`TreeRow.applyLayerState` 只作用 `NativeRowBackgroundPort.background`（scale/alpha）和 `fullSurface.content`（alpha）；`compactPreview` 和整行不缩放。group header 的 target 由 host onMeasure 的 `primeGroupLayerTargets` 注入（collapsed `alpha0, y=headerCollapsedOffset；expanded alpha1,y0`），`applyNativeHeaderTransition(state)` 用 layer 值，不再用统一 progress；pre-layout 的 no-arg 调用仍作可见性准备。新增 GR 字段 bgS/bgA/contentA/hdrA/hdrY 验证应用值。
- P2 曲线：header alpha 用独立 PhysicBased(.99/.2)；content alpha 与 header translationY 用 GX null 分支 FAST_OUT_SLOW_IN；background alpha 用 per-index fA；background scale 用 per-index fS，并恢复 `groupChildInterpolator` scale index0 走公式（GX .9/.8；不再 null）；原有 child translationY fY 不动。P1首次装PID14829用户“太快了看不出来”；P2装PID16600后用户反馈“层级有但展开仍然过快”。
- P2 GR（`../work/round64_p2_gr.log`，PID16600，gen15 干净展开 13:30:45.081→.647）：
  - child 0：fY 到.99约49ms、peak1.137@74ms；fA同；fS to.99@83ms；**fCont（FASTOUT）到.99@491ms，max1@558**；fHeaderA（.99/.2）to.99@33ms、peak1.137@41ms。
  - child1：fY .99@49ms，fA .99@33ms，fS .99@91ms；child2 fY .99@58，fA@66，fS@99；fCont同所有 child（fastout）0.001@16ms、0.107@108ms、0.532@208ms、0.901@358ms、.99@491ms。header target同。
  - 结论：内容 alpha 确实延续到约500ms，但**主位移/background scale/header alpha 按 GX 曲线前50–100ms已基本到位**。用户仍主观判定过快；这不能靠把550ms改长，下一步必须 P3 content transform（目前 `NotificationContentViewPort.applyContentState` 仍只是 alpha crossfade，未接 TransformState），并补回 readback 日志确认 fullSurface.content/surface.background 的 alpha/scale 真的落在可见对象上（GR 仅算出的 state值）。
- 状态：P1/P2 代码已装 PID16600；height 展开不插值的保留；未改550或damping。未通过验收前不进入调参。

### 第64轮：核验当前方向，P1/P2 为正确的结构性过渡，但尚未达到原生复刻条件

- 当前设备仍为 `experimental_stack=true`、SystemUI PID16600；P1/P2 代码已安装。用户反馈“层级有但展开仍然过快”。
- **方向正确的部分**：保留 expand 不插值 height；TreeRow 外层没有重新应用 scale；background/content/header 已分出独立 layer 状态；content 使用 FAST_OUT_SLOW_IN、header alpha 使用 `.99/.2`、child y 使用 per-index；P0 日志没有把问题归因到重复启动或 duration 被截断。
- **仍不等价的部分**：当前 layer 曲线是从 child index 曲线推导出来的，未按 native `getCustomInterpolator(View, Property)` 的 view-role 分支完整实现。GX 证据中的 `NotificationBackgroundView`/内部 `FrameLayout` scale、background alpha、`AlphaOptimizedView` alpha 与 `ExpandableNotificationRow` 的曲线不是同一个属性状态，不能只用 `groupChildInterpolator` 的 `fS/fA` 代替。
- **关键风险 1**：P1 用 `NotificationChildrenContainerPort.onMeasure` 的 `1-0.05i` 生成 background layer target，虽避免了整行缩放，但仍是从 GX 观察值推导的 host target，不是从原生 `NotificationChildrenContainer.updateState`/`NotificationBackgroundView` 的真实字段和调用顺序搬来；必须继续反编译/trace 验证 index 与具体背景 View 的映射。
- **关键风险 2**：header collapsed source 使用硬编码 `119px - groupHeaderTopPadding`。GX 的119→44是一次设备/布局实例的绝对坐标，不能直接作为通用资源值；应从 header 的 native layout bounds/currentHeaderTranslation/expanded margin 推导。
- **关键风险 3**：`PhysicBasedInterpolator.groupScale()` 的旧 helper 仍写着 index0 返回 null，而 `StackStateAnimatorPort.groupChildInterpolator()` 已改成 index0走公式；实现和辅助数学 API不一致，不能把当前 P2称为稳定实现。
- **关键风险 4**：`NotificationContentViewPort.applyContentState()` 仍只是 alpha crossfade，没有真正调用已有 `TransformState`/`ViewTransformationHelperLite` 的 transformFrom/transformTo；因此 P3 前置结构仍缺失。当前“仍然过快”不能用 P3 已完成来解释。
- 结论：当前方向是**P1/P2 的正确探路方向，但实现仍是近似层**。下一步不应调550/damping，也不应直接继续堆 layer 字段；应先补 native view-role/property 分支和 layer readback，再基于已有 TransformState 组件接 P3。验收标准尚未满足，尤其是“前150–200ms不能全部稳定”和“反向收起连续”尚未验证。

### 第65轮：按 GX 角色分支拆背景曲线，并接入 P3 内容 TransformState 路径（进行中）

- 继续反编译 `NotificationChildrenContainer.updateState`、`NotificationContentView.selectLayout` 和 `NotificationChildrenContainerInjectorImpl`。确认 native `NotificationBackgroundView` 由独立 background-view map 驱动，不能复用 child row 的 alpha/scale 曲线；GX 中前两组可见背景角色分别记录到 alpha `.90/.2`、`.945/.6`，scale `.90/.8`、`.913/.9`。`ExpandableNotificationRow.translationY`、`AlphaOptimizedView.alpha`、`NotificationGroupHeader.alpha/translationY` 仍按各自原生分支处理。
- `StackStateAnimatorPort` 新增 `groupBackgroundInterpolator()` 和独立 role 计算：background alpha/scale 不再直接使用 `fA/fS`；child row 的 translationY/alpha/scale 分支保持原路径。未观测到的更高背景 index 暂回退 event/fallback，当前仍标记为待补全，不宣称全部背景角色已搬完。
- 删除 group header 的固定 `119px - padding` 逻辑。`NotificationChildrenContainerPort.nativeHeaderTranslation(expanded)` 读取 `NativeRowStatePort.GroupLayout.currentHeaderTranslation`，按 host 的 expanded top inset 转成相对 translation；若 native layout 不可用暂回退0，仍需真实设备日志验证 expanded/collapsed 两个 target 均能稳定读取。
- P3 开始接入：`NotificationContentViewPort` 新增 contracted/single-line 对应的 `NativeViewWrapperLite`，按原生顺序调用 `transformFrom(0, old)`、`transformTo(0, new)`，逐帧调用两者的 float `transformFrom/transformTo`；有 native wrapper 时不再手算 alpha，legacy/fallback 仍保留 alpha fallback。新增 start/target height 记录，优先按原生 `abs(contentHeight-start)/abs(end-start)` 计算转换量；generation 变化时重新捕获当前高度和视觉起点。
- `NotificationStackHostPort.TreeRow` 保存 compact/full wrapper，并在 native preview/full content 创建处传入 Port。该接入仍是 P3 进行中：当前 wrapper root 与 `NativeRowBackgroundPort` 外壳的关系、反向切换时的 identity-safe 收尾，以及 content-height 与 row-height 的适配仍需用户设备测试和下一轮修正。
- 本轮已完成 Debug build、工程 adb `install -r`，并重启 SystemUI；未代替用户执行触摸。当前必须由用户在实验通知列表点击同一通知组展开、再收起，并在展开中途立即反向收起，观察 full child 的背景/内容是否逐层变换、是否出现跳帧/旧内容误隐藏；如能回传 logcat，建议保存为 `work/round65_p3_role_transform.log`。

### 第66轮：按用户要求停止堆叠展开/收起动画，改回只显示首尾最终状态，并梳理原生依赖

- **已停止并删除**：删除 `StackStateAnimatorPort`、`StackAnimationEventPort`、`AnimationPropertiesPort`、`AnimationFilterPort`、`GroupAnimationTraceProbe`、`InteractiveViewStatePort`、`InteractivePropertyPort` 及仅供这些路径使用的 `PhysicBasedInterpolator`。删除 `MergeShadeModule` 中的 GX/事件/插值器/ViewState/高度/分组状态追踪 Hook；保留 `MiGlassProbe` 等其他无关探针。
- **实验堆叠宿主**：`NotificationStackHostPort` 不再创建 animator、事件队列、displayFrames 或逐帧 `resolve()`；`onMeasure/onLayout` 只使用 `StackScrollAlgorithmPort` 的最终几何，`applyViewportStates()` 直接应用静态状态。`setExpanded()` 只切换布尔值并请求重新测量/更新分组可见性，不再入队 `550ms` 事件。保留静态布局算法、`StackNodePort`、`StackAmbientStatePort` 和 `ExpandableViewStatePort` 的几何/裁剪字段，用于算首尾位置。
- **P1/P2 相关代码删除**：`ExpandableViewStatePort` 删除全部 `layerBackground/Content/Header*` 字段、copy/sameGeometry；`NotificationChildrenContainerPort` 删除 animator、headerFade 状态、nativeHeaderTranslation、layer target 与 `resolve()`；`onMeasure` 只设最终 child 高度/位置/显隐，`updateChildrenClipping` 直接应用该目标。`TreeRow` 删除 layer apply、逐层 target priming 和动画头部位移。
- **P3 相关代码删除**：`NotificationContentViewPort` 改为只持有单个 `selected` 视图，`select(View)` 立即移除旧内容并显示目标；删除 wrapper 对 `transformFrom/transformTo` 的逐帧驱动、transformationStart、alpha crossfade、起始/目标高度插值。`TreeRow` 删除 compact/full wrapper 保存字段。模态窗口原有的 `TransformState`/`ViewTransformationHelperLite` 未删，它属于另一条非堆叠动画路径。
- **旧通知列表路径同样关闭**：`NotificationOverlayView.toggleGroup()` 删除高度、子行 alpha/translation/scale、chevron 旋转的 ValueAnimator 及 `groupAnimators/groupChildAnimators`、550ms 常量、相关重建取消逻辑；现在直接 `applyGroupState()`。`applyGroupState()` 的子项恢复统一 scale=1/alpha=1/translation=0，只保留展开/折叠两种最终可见性。其他退出/入场动画未动。
- **构建/安装**：Debug build成功；工程 adb `install -r` 成功并重启 SystemUI，检查 PID 6417。未代替用户触摸；预期实验通知列表点击组头/预览时直接出现最终展开或折叠布局，没有中间过渡。

#### 只读依赖分析：SystemUI 堆叠展开动画实际依赖（下一步实现前的清单，不是本轮实现）

1. **输入与分组真相源**：点击/组按钮走 `GroupExpansionManagerImpl.setGroupExpanded(EntryAdapter, boolean)`，它更新 `mExpandedCollections` 并通知 `OnGroupExpansionChangeListener`（另有 tracker 维护 `mExpandedGroups`）。NSSL 注册的监听实现（`NotificationStackScrollLayoutController$$ExternalSyntheticLambda2`）检查 `mAnimationsEnabled/isExpanded/pinned`，写 `mExpandedGroupView`、`mNeedsAnimation`、`NSSLInjector.groupExpanded`，调用 `row.setChildrenExpanded()`、`onChildHeightChanged()`，并登记 `mAnimationFinishedRunnables`。没有这个状态链和真实 `ExpandableNotificationRow`/`EntryAdapter` 实例，单点按钮自绘 state 无法产生正确的原生动画上下文。
2. **分组布局目标**：`ExpandableNotificationRow.setChildrenExpanded → NotificationChildrenContainer.setChildrenExpanded`；`NotificationChildrenContainer.updateState` 负责 child height/y、visible limit、overflow、clip、z/位点等。MIUI injector 还单独维护低优先级/展开区域、`mGroupHeaderViewState/mTopLineViewState/mExpandButtonViewState`、背景/内容 map、header/background/content 子层状态。首尾静态布局已经有部分指标，但原生动画需要每帧从真实 View 角色和当前布局目标推导。
3. **事件生成与调度**：NSSL 在 `mNeedsAnimation` 后把 `mExpandedGroupView` 转为事件：非 Google 样式的 `GroupExpandingEvent(0x2725)` 或 `GroupCollapseEvent(0x2726)`，事件长度 `0x226=550ms`；展开 filter 包含 alpha/topInset/y/z/scale 但不含 animateHeight，收起另含 animateHeight。NSSL 调用 `StackStateAnimatorInjector.startAnimationForEvents(events, goToFullShadeDelay)`；该 injector 组合 filter，记录 `groupExpandingViews/groupCollapseViews`，遍历真实 child 调 `StackStateAnimator.initAnimationProperties` 与 `ExpandableViewState.animateTo`。其依赖 `AnimationProperties/AnimationFilter/AnimationEvent`、`mCurrentLength/AdditionalDelay`、新增/移除视图列表、结束回调/重入排队；这不是一个简单 duration 参数。
4. **属性动画执行器**：核心依赖 `ViewState` 的 alpha/x/y/z、height/clip 等 start*Animation，`ExpandableViewState.animateTo` 的 height ValueAnimator（`FAST_OUT_SLOW_IN`，展开遇到 GroupExpandingEvent 会跳过 height 插值）与 clip 动画，`PropertyAnimator.startAnimation`、`AnimatableProperty`、真实 `View`/`ExpandableView`/`ExpandableNotificationRow` 的 getter/setter 与动画 tag；`StackStateAnimator` 还合并 `mAnimatorSet` 和 finish listener。继续用自绘 row 的普通 View 属性，只能做外观近似，不能替代这些状态写入顺序。
5. **插值器与角色映射**：`StackStateAnimator$1.getCustomInterpolator(View, Property)` 先看 `hasGroupExpandCollapseEvent` 和 view 父级是否为 NSSL host，再按 `groupExpandingViews/groupCollapseViews`、`NotificationBackgroundView`、背景 index、`NotificationContentView` 子级、`Group...Event$Companion.getInterpolatorForIndex(index,total,property)` 分支；同一 index 的 alpha、translationY、scale 公式不同，scale 只对背景等特定角色返回，无法统一套一个曲线。`PhysicBasedInterpolator.Builder` 来自原生 MIUI，属性分支还包括 `AnimationFilterInjectorImpl`、`AnimationProperties.mInterpolatorMap`、`SpringAnimationEvent` 等其他事件共存条件。
6. **P3 内容形态变换**：原生 `NotificationContentView.selectLayout/updateState` 需要 `mVisibleType/mTransformationStartVisibleType`、contentHeight、真实 contracted/expanded/singleLine child 与 wrapper、`ViewTransformationHelper`/`TransformState` 的 view key 映射、actions/messaging 等自定义 Transformation。它依赖真实 row 的 layout/binder 高度与 wrapper identity；`NativeRowBackgroundPort` 外壳不能直接充当原生 wrapper root。之前只在宿主 `NotificationContentViewPort` 里接 float transform，仍缺真实 wrapper/visibleType/height 链，所以不能把那次接入当作完整 P3。
7. **交互与中途反向（若包含手势路径）**：完整的跟手展开还要 NSSL/StackScrollAlgorithm 的 `mIsUserSwipingToExpandRow`、gesture fraction、ExpansionManager 改变状态、`mGroupExpansionChanging`、`onChildHeightChanged`、`AnimationFilter.hasDelays` 和结束/重入队列。仅点击按钮的最短路径可先不接拖动手势，但 `hasGroupExpandCollapseEvent`、`isGroupExpansionChanging` 等分支仍会影响目标状态与角色插值。
8. **结论**：真正原生复刻的最小完整前置是“真实 Native row + EntryAdapter + GroupExpansionManager 状态 + NSSL 事件生成/调度 + ExpandableViewState/ViewState + PropertyAnimator + group injector 的 view-role/属性分支 + 原生 wrapper/ContentTransform”。本轮只删除动画实现、保留静态布局；未重新接入任何动画，也不声称上述依赖已经迁移完成。

### 第67轮：独立本地化堆叠动画的可行性分析（只读，未重新接入动画）

- 用户更新目标：后续不再以运行完整原生动画调用链为目标，必须保持独立通知列表的视图所有权、分组状态和布局控制权。评估对象是上述依赖的“最简独立本地化”，不是重新启动 Native Row/NSSL 调用链。
- **总体可行，且当前代码已有第一批本地骨架**：`NotificationStackHostPort`（独立宿主）、`StackNodePort`/`TreeRow`（本地节点与行）、`NotificationChildrenContainerPort`（本地分组测量/裁剪）、`ExpandableViewStatePort`/`StackViewStatePort`（本地几何状态）、`NotificationContentViewPort`（单一内容选择）均已存在；`NativeViewWrapperLite`、`TransformState`、`ViewTransformationHelperLite` 已用于模块自己的内容视图。无需实例化原生 `ExpandableNotificationRow`、`EntryAdapter`、`GroupExpansionManagerImpl` 或 `NotificationStackScrollLayout`，只需在本地实现它们与分组展开有关的状态与行为子集。
- **必须补的核心区别：逻辑目标与屏幕上一次显示状态分离**。点击后本地组先写新的逻辑 `expanded` 并算出最终布局 target；动画期间屏幕仍保留旧显示状态，由本地 transition 保存 `FromState`（点击前的可见几何/alpha/scale/height/clip 快照）和 `ToState`（最终本地布局目标），调度器每帧只写本地 View。当前静态代码每次都直接把 target 应用上去，没有保留起点的过渡状态；这是重新实现动画前首先要建立的状态。中途反向从“当前帧实际写入后的快照”重新发起，不对上一段曲线做反向播放。
- **最简本地拆分**：
  1. 本地分组控制器：保留现有 `TreeRow.expanded`/`children`/本地 child 顺序，写逻辑状态、目标布局和变更事件；不需要原生 EntryAdapter/GroupExpansionManager。只实现点击切换、展开中状态、一次一个组 transition；数据刷新/滚动等无关心跳先强制落最终状态。
  2. 本地布局状态：在现有 `TreeRow`/`NotificationChildrenContainerPort` 上明确计算每个本地行的 height/y/clip/alpha，以及 header/子行背景/content 的角色目标；不要把一个 index 的 child 曲线套到所有层。现有 `NativeRowStatePort.GroupLayout` 只能作为绑定阶段的只读尺寸/模板数据源并缓存，动画不能每帧读原生 Row 状态。最终目标应以本地测量和本地 metrics 为准。
  3. 本地事件与调度：最小只需本地 `Expanded`/`Collapsed` 两种事件、启停条件和 filter（展开无 animateHeight；收起有；alpha/y/z/topInset/scale），550ms 固定时钟；无需 NSSL 的 HeadsUp、shelf、添加/移除、面板切换、滚动延迟等全套事件。可由模块自己的 `ValueAnimator`/Choreographer 驱动，保证暂停可见值、retarget 和结束回调不依赖原生 animator。
  4. 本地属性轨道：只需模块实际会动的属性（row 的 translationY、alpha、必要时 scale/height/clip，背景 scale/alpha，content alpha/scale/translation，header alpha/translation）。每帧从 saved `From` 到 `To` 按角色求值，直接写模块自己的 View；不再做通用 `AnimatableProperty`/反射/原生 ObjectAnimator tag 机制。
  5. 本地插值表：按原生反编译公式本地实现 group expand/collapse 及 role/property/index 选择（展开/收起的 Companion 公式不同）；同一 index 的 alpha、translation、scale 不是一条曲线。可只移植分组用到的 `PhysicBasedInterpolator` 数学公式和常数，不调用原生实例；没有对应角色时明确使用 fallback，而不是静默套 child 曲线。
  6. 本地内容变换：复用 `NativeViewWrapperLite`/`TransformState`/`ViewTransformationHelperLite`，但它们必须绑定模块拥有的 content/preview 根与子视图；`NotificationContentViewPort` 需要扩展为本地 `visibleType`、旧/新内容、start/target height、当前帧变换量的状态。原先前尝试的问题是 wrapper root 与 `NativeRowBackgroundPort` 若即若离、start/target 相对高度导致 P3 没真正按高度变换推进；本地化可以明确由本地 transition 快照驱动 float transform，不启动 helper 的独立 360ms animator。需要先支持当前已能显示的 compact/single-line → full 内容，其他模板另行明确标记未支持。
- **可暂不搬的部分（新目标下的最小取舍）**：完整 NSSL 状态机、其它动画事件、HUN/bundle/shelf、手势跟手展开、多组并发、跨滚动/添加删除动画、所有通知类型的 wrapper 变换。首版可限定为“静止列表中点击组头/预览 → 展开/收起，动画中再次点击可反向”。这些不是隐藏缺失：与原生在不同触发路径上的行为差异必须写明。
- **边界**：继续复用原生模板、资源、字体、尺寸快照、实际 content binder 产出的静态内容属于模板渲染复用，不等于转移控制权；不得让原生 row/manager 接管本地 View 的 parent、测量、点击回调或动画调度。若发现某项内容 binder 必须依赖原生 row 身份，应改为绑定阶段适配/拷贝成模块拥有的 View，而不是把真实 Row 放回宿主。
- **分阶段可行性**：第一阶段“本地分组状态 + saved-start/target 快照 + 单组本地调度 + row/background/header 角色轨道”复杂度中低、现有静态布局可复用，最适合先验证；第二阶段资源指标纯本地化、背景/header 精确角色与反向修正复杂度中；第三阶段本地 wrapper/content 高度与 TransformState 变换复杂度最高，但逻辑不依赖原生实例，仍可实现。不能把第三阶段之前的结果称为完整动画复刻；本轮的判断是架构与依赖上可行，不是已经实现或已验证视觉等价。

### 第68轮：独立本地化阶段一——快照、统一坐标约定、唯一写入者与 View 生命周期（代码已安装，待真机触摸验证）

- 先保存阶段前工作树基线提交 `6a9c44b`（不包含未跟踪的临时 `mergeshade.zip`）。本轮 Stage 1 独立成一次提交，不混入后续分层/物理曲线。
- 新增 `StackMotionPort`：阶段一只用 `ValueAnimator + LinearInterpolator`，临时长度 `240ms`，不代表原生 550ms 或最终物理插值。`begin(expanded, visibleContentHeight)` 在逻辑组状态改变前把最后一次实际写入的 `presented` 状态逐一 `copy()` 成 `from` 快照；之后每帧由 `resolve(view,target)` 从快照到新本地目标做线性几何计算，不修改 target 对象。
- **统一坐标约定**：动画几何统一使用所属容器内容区顶部向下的局部布局坐标（顶层的 y 为 host 内容坐标，组子行为 `NotificationChildrenContainerPort` 内容坐标）；动画、快照和裁剪都使用这一约定，不混入窗口绝对坐标/屏幕坐标。后续 header/背景分层也必须从本地布局坐标推导。
- **唯一属性写入者**：顶层 host 和组子行都在 `NotificationStackHostPort.layoutAndApply()` 取得显示状态后，仅通过 `StackMotionPort.layoutAndApply()/apply()` 写 `layout`、translation、alpha/scale、visibility 和 clip；`ExpandableViewStatePort/StackViewStatePort` 不再被调用者直接应用。`reset()` 不再继承 View 上残留的动画 x/scale，避免目标值反向污染。
- **几何连续性**：顶层行和组内子行都沿同一过渡量更新 y/height；`layoutAndApply` 先按目标几何安排内部子内容，再把实际 layout bounds（同时是触摸命中/无障碍边界）设为当前显示高度；展开时目标高于显示高度，额外设置 clip bounds 限制绘制。不要用“目标高度布局 + 只做绘制裁剪”冒充完整布局。
- **视口与过渡分离**：`clipTop/Bottom` 和视口隐藏不参与 240ms 插值。静态审查先指出“不能直接取目标位置的视口裁剪”，最终实现为：先由 `StackMotionPort.resolve` 算出当前显示的 y/height，再由 `StackScrollAlgorithmPort.updateClipping` 用当前 `ambient` 重投影到显示几何，立即得到裁剪/视口隐藏；每一遍先清空旧裁剪，避免滚动后保留旧 hidden。`excludedByLimit` 与视口/几何 hidden 分离：超过折叠可见数量只是目标 alpha=0 并继续线性几何，过渡期间仅当当前显示 y 超出可见边界才立即隐藏，结束后再按 excludedByLimit 设 INVISIBLE。组过渡只负责 y/height（基础 alpha/scale 随线性量同步，尚未分层）。
- **View 生命周期**：`NotificationContentViewPort` 在过渡中保留 outgoing View（阶段一保持 attached+INVISIBLE），selected 切换为目标的现成 View，不立即 remove；`settleTransition()` 只在运动结束时释放 outgoing，selected 恢复最终可见性。`StackMotionPort` 在 `submitTree` 前无条件清空 presented/animator/from（即使未在动画，也防止数据刷新删除行后强引旧 View 树），`onDetachedFromWindow` 同样取消并清理；重建后下一静态 layout 重新记录显示快照。`onMotionSettled` 递归收尾所有本地行内容。
- **编译/安装**：Stage 1 代码 `assembleDebug` 成功；工程 adb `install -r` 成功并重启 SystemUI，当前 PID `28292`。只读静态审查先发现 presented 泄漏、假高度命中区、视口裁剪被插值/套用目标位置、limit 隐藏与视口隐藏混用，以及 host 误保留第二次 `resolve()` 导致 `f²` 与清掉 clip 等问题，均已修正：重建无条件清理 presented、实际 bounds=display.height、每帧仅 resolve 显示几何一次后用当前显示几何重投影视口、拆分 `excludedByLimit`。修正后的最终 Stage 1 内容合并回本阶段提交；随后等待用户真机触摸验证。
- **当前未实现/仍近似**：只有整行线性几何，未移植原生 GroupExpanding/Collapse 物理曲线、事件 filter/delay、背景/header/内容分层、本地 wrapper P3 变换；header 显隐/内容从 compact 到 full 的切换仍有阶段一的即时跳变；只支持静止列表点击触发和动画中再次点击重定向，数据刷新/滚动会立即落最终状态。尚未由用户真机触摸确认，不能称为验收通过。

### 第69轮：采用“调用链追踪 + 动画输入状态重建 + 同输入差分验证”路线；先验证分组曲线纯函数

- 路线调整：不再以运行完整原生调用链或先猜视觉参数为目标。把可独立计算的数学/角色选择先本地化，用官方 smali 公式实现并以设备原生同输入输出做差分；依赖原生对象的状态读取另建只读追踪。本地运行时当前仍是 Stage 1 的 240ms 线性几何，不把本轮纯函数验证说成动画已完成。
- **原生只读采样**：新增临时 `GroupCurveProbe`，SystemUI hook 安装时反射调用官方静态
  `GroupExpandingEvent$Companion.getInterpolatorForIndex(index,total,property)` 与
  `GroupCollapseEvent$Companion...`，不调用动画执行器、不写任何 View/分组状态。固定输入域为 EXPAND/COLLAPSE × total=1..8 × 合法 index × ALPHA/TRANSLATION_Y/SCALE_X/SCALE_Y/TRANSLATION_Z；对返回对象读取 public `r,w,c2` 并采样 `f(t)`，t=i/16(i=0..16)，以 raw float bits（hex）记录。原始日志 `../work/round69_native_curve_matrix.log`（PID31199，GC 行360+complete）。测试 fixture 固化在 `app/src/test/resources/group_curve_native_matrix.txt`。
- **本地纯数学**：新增无 Android/原生对象依赖的 `GroupMotionCurvePort`：`Curve(damping,response)` 按官方 `PhysicBasedInterpolator` Builder/ `getInterpolation` 的 float/double 顺序实现（`w0^2=(2π/response)^2`，`r=-damping*2*w0/2`，`c2=r/w`，`f(t)=[ -cos(wt)+c2*sin(wt)]*e^{rt}+1`）；`expand/collapse(property,index,total)` 按官方 Companion 的 alpha/translationY/scale 分支与 index 归一化实现。注意 expand 的 scale index0 返回 null、collapse 的 scale/translationY 使用 .99/.7，未被 companion 选择的属性返回 null，不伪造成 group 曲线。
- **差分结果**：第一次测试立刻抓到本地 c2 写成 `-r/w`（符号错误）；r/w 位模式均已与原生一致。对照 smali helper `m(r,-1,0,w)=(0-(r*-1))/w` 改为 `r/w` 后，JUnit `GroupMotionCurvePortTest` 全通过：360 组输入、272 条非空曲线、88 条 null，合计 **4624 个 sampled float 全部 IEEE-754 位一致**（`r/w/c2` 也逐位一致）。运行命令 `gradle :app:testDebugUnitTest --tests com.yxtomasz.mergeshade.GroupMotionCurvePortTest --no-daemon`；因本机 PATH 中无关目录带空格会导致 Gradle Test Executor 类路径解析问题，命令在清理 PATH 后运行成功，与工程代码无关。
- 当前新增研究文件：`GroupMotionCurvePort.java`、临时 `GroupCurveProbe.java` 及 `app/build.gradle` 的 JUnit 测试依赖；本轮 Debug 构建成功并安装重启 SystemUI（最终 PID `32465`）。**尚未做**：真实 `StackStateAnimator$1.getCustomInterpolator` 的 View 角色→index/property 映射追踪、`initAnimationProperties`/`animateTo`/`PropertyAnimator` 的实时输入输出/写入闭环、TransformState 对应关系差分、把验证后的曲线接入本地过渡。下一步应先补实时角色选择和写入追踪，再用本地状态重建与曲线做端到端差分，不能直接宣称整个动画复刻通过。

### 第70轮：建立实时只读调用链探针，用户触发原生组展开/收起/反向，完成首轮真实数据采样

- 新增临时只读探针 `GroupTraceProbe` 并在 `MergeShadeModule` 安装 hooks：`GroupExpansionManagerImpl.setGroupExpanded(EntryAdapter, boolean)`（在事件生成前开启会话，捕获 layout/content 选择）、`StackStateAnimatorInjector.startAnimationForEvents`（事件列表+additionalDelay）、`NotificationContentView.selectLayout(boolean,boolean)`、`StackStateAnimator$1.getCustomInterpolator`、`StackStateAnimator.initAnimationProperties`、`ExpandableViewState.animateTo`、`PropertyAnimator.startAnimation`、`ViewState.startAlpha/X/Y/ZTranslationAnimation`、`TransformState.transformViewFrom/To(TransformState,float)`。回调只写结构化 `GT` 日志，不改返回值/状态；先只在真实 0x2725/0x2726 事件窗口内记录，不记录通知正文。`GroupCurveProbe` 已禁用自动采样（fixture 已固化），仅保留手动重新生成入口。
- 用户第一次在**原生通知中心**对 3 子通知分组执行展开→收起→展开→动画中再次收起，原始日志 `../work/round70_native_group_trace.log`（PID7034，GT 3210 行，无异常/无 Hook failed）。首版仅从事件生成起追踪，没有 `additionalDelay` 与事件前 `selectLayout`。随后补：manager hook 在点击状态入口即开启会话，增加 `EVENTS delay`、`SELECT_BEGIN/END`，用户重复同一操作得到 `../work/round70_native_group_trace_extended.log`（PID9902，GT 4322 行，无异常）。最终构建 PID9902，调试日志路径均在 `work/`，未提交日志原文（体积大）。
- **确认的输入/调度**：4 个独立会话均由 `MANAGER expanded=true/false` 开启，约 6–10ms 后 `EVENTS delay=0 count=1`。事件类型 `10021`（展开）/`10022`（收起），每次 `len=550`、`additionalDelay=0`；事件自身 filter 展开 `A1 H0 T1 X0 Y1 Z1 S0 DS0 D0 G0`，收起 `A1 H1 T1 X0 Y1 Z1 S0 DS0 D0 G0`（H 为 animateHeight），合并后的初始化 filter 在 INIT/VSTATE 中 `GE1` 且展开仍 H0、收起 H1。每会话 INIT/ANIMATE 覆盖 6 个真实行的主要动画，`INTERP=112/VSTATE=112`（扩展版），`PROP=32` 仅见 scaleX/scaleY。**重要发现**：alpha 与 translationY 的 ViewState 走 `ObjectAnimator.ofFloat`，不经过 `PropertyAnimator.startAnimation`；scale 及部分属性走 `PropertyAnimator`。因此只 hook `PropertyAnimator` 不能算完整写入链，必须同时覆盖 ViewState 的 ObjectAnimator 入口（已覆盖请求分支）；最终实际值用帧回读验证。
- **已捕获的真实角色→曲线证据（3子组）**：展开 child row translationY 按 `EX idx0/1/2,total3` 分别返回 r/w/c2 `c178d06b/400dd0fc/c0e092d8`、`c16231d5/40db1a29/c00424b8`、`c1333fa4/407827fb/c038ea14`；它们与第69轮 Companion 矩阵中同 index/total 的 TRANSLATION_Y 行逐位一致。`NotificationBackgroundView` 与 `FrameLayout parent=NotificationContentView` 由 `role=background/contentChild` 映射到同一 idx/total 的 scaleX/Y或alpha companion 行（如 EX bg idx1 scale = `c0e231d5/405b1a29/c00424b8`，等于矩阵 EXPAND total3 idx1 SCALE_X；CO bg/content alpha 等也匹配对应矩阵）。`NotificationGroupHeader` alpha 为 `.99/.2` 的物理曲线，其 translationY 返回 null（FAST_OUT_SLOW_IN）；`AlphaOptimizedView` 的 alpha/translationY 返回 null；`NotificationTopLineView.translationY` null；`ImageView/FrameLayout` 某些子层返回 `.99/.4`（展开）/`.99/.7`（收起）group element 分支。`parent=NSSL` 的非子项行仍可在 hasGroupExpandCollapseEvent 下拿到 group fallback 曲线，因此映射不能只看 View 类，需要看 Parent/list/tag/事件方向；当前 role helper 已覆盖 row child/root、background、contentChild，对额外 tag 角色仍靠曲线和反编译判断，待本地 resolver 完整固化。
- **逐帧实际显示回读**：每会话 1200ms 窗口约 135 帧（120Hz，未在 native 上写任何属性，仅 getter）。展开时根行 `rah=878` 从首帧即最终值，header translationY `119→…→44.0`、alpha `0→…→1`（约550ms到位）；子行 translationY `36/102/168` 向 `160/370/635` 变化并有阻尼过冲（如后段 635.0252），背景/content scale 从 `.95/.9@index1/.9@index2` 到1，背景 alpha 从0到1，`AlphaOptimizedView` 初始 alpha0/ty146等。收起时根行 `rah 878→873→783→455→264→259`（550ms 尾段/结束稳定 `259`），子行 actualHeight `188→…→55`，header `44→119`、alpha1→0；收起背景/content scale1→`.95/.9`，正文子层 translation/alpha同步变化。反向会话4从会话3尚未完成的当前值接续：例如 bg/content scale 起点为 `1.0000683/1.0000403`，而非从1重新开始；header y约44.04而不是44，显示 native `cancelAnimatorAndGetNewDuration/getCurrentPlayTime` 类续接路径确实保留中途值。
- **仍缺闭环的部分**：`TransformState.transformViewFrom/To` 两版均 0 命中；扩展版已在 manager 入口开启并记录到 `selectLayout animate=1 vt3→0`，但没有捕获到 TransformState 调用。因此不能据此断言没有内容形变，只能说明该次 3 子文本组的这条 native 路径没有调用已 hook 的 TransformState 重载，需继续查 wrapper/MIUI ViewTransformationHelper 实际分支，不能把 P3 变换记为已捕获。`PropertyAnimator` 仅捕获 scale；ObjectAnimator 内部每次 setter 写入顺序未 hook（帧回读确认实际值而非写入顺序）。只测了一个设备、一个3子组、点击展开/收起/立即反向；不同通知模板、嵌套组、滚动中触发、多组事件、HUN/shelf 未验证。完成标准仍是逐项差分，不把“有调用日志”称为整条原生动画复刻完成。

### 第71轮：用户澄清“末端下沉”是展开组最后1–2条子项；校正解释并回查第70轮已有证据

- 用户指出：展开时，展开组的**最后一两条子通知**会在列表末尾下沉/缩小，并可能有额外调用。最初误解为组外兄弟行，用户再次纠正：不是外部通知，是同一展开组内靠后的子项；并说明之前的数据里最后一条卡片一定有该效果，可用已有日志回查。
- 重新对照第70轮 extended 日志，该3子组本身就是尾部组（NSSL第6/6个顶层项），c2 就是最后一条，确有尾部证据，不能再说本轮未覆盖：
  - 展开 c2（idx=2,total=3）：row actualHeight=243 不变、外层 row scale=1.0；translationY 从168向635移动（约63ms=168、132ms≈371.95、215ms≈568.83、340ms≈630.97、590ms≈635.025、稳定635），位移量比 c0/c1 更大；背景 alpha 对应 idx2 的 Companion 分支（约0.375@132ms→0.98@340ms→1）；背景 scale 由0.90向1。
  - c1/c2 是额外缩放的两条：展开/收起的 `PropertyAnimator.startAnimation` 各8次，仅覆盖 c1/c2 的 background（NotificationBackgroundView）scaleX/Y（0.95/0.90→1，反向1→0.95/0.90）和各自 content 内层 FrameLayout scaleX/Y（同样0.95/0.90）；c0 没有 scale 调用。角色日志确认 `background,list=EX/CO,idx=1/2,total=3` 和 `contentChild,...idx=1/2`。这对应“最后1–2条”的缩小层；0.90 最大缩放作用于最后一条 c2，0.95 作用于 c1。收起时 c2 translationY 635→168，背景/content scale 1→0.90，背景 alpha→0，末尾子项反向保留同样分支。
  - 已测实际帧值：background scale/alpha 和外层 row 的 translationY/height/scale/alpha 是逐帧 getter 读回；content 内层 FrameLayout 只有 PropertyAnimator 起止值/曲线/角色，尚未在帧回读中采样它的实际 scale 值（当前 `ROW` 里的 `cvSX=1` 是 NotificationContentView 外壳，不是这个内层 FrameLayout）；因此“内容层实际缩放”仍需补一个针对内层 FrameLayout 的帧回读。
- 采样修正：撤销“采样 NSSL 组外兄弟行”的误解性扩展（未用于结论）；`GroupTraceProbe.sampleFrame()` 仍按 focus 组 attached children 采样，前8个全采，若数量>8 额外采样最后2个 `c<i>`，日志上限20000；每个子项仍记录 outer actualHeight/translationY/alpha/scale/visibility、background state 与 showing layout 可见类型，后续多子组可覆盖到末尾子项。`MANAGER/EVENTS/ALL EVENTS/INIT/ANIMATE/INTERP/...` hooks不变。恢复后的 `testDebugUnitTest` 与 `assembleDebug` 成功并安装重启 SystemUI（PID17524），提交为 `06c937f`。
- 当前证据已经确认尾端最后1–2条走的是与普通子项相同的 per-index 角色曲线和属性轨道（不是组外事件）；日志里 event list 只有1个 group event，未见 `MaxAllowedKeyguardDisappearEvent(0x272d,250ms)` 或 outer row 额外 scale。用户所述“额外调用”可对应 c1/c2 独有的 `PropertyAnimator` scale 启动。其他更大组/不同滚动位置下是否还会触发 `childrenToOutOfMaxDisplayedAnimated` 额外事件仍未验证，需要时再用更长子组和尾部状态追踪。

### 第72轮：尝试把已验证的曲线与分层目标接入本地列表（本地实现，待真机验证）

- 按第70轮真实数据和第69轮数学基准接入：新增 `GroupMotionRolePort`，把 child row / background / content / group header 的角色、属性和 idx/total 映射为第70轮录得的 Companion 或 `GROUP_ELEMENT_INTERPOLATOR`；无专属分支明确返回 null 让调用方走 `FAST_OUT_SLOW_IN` 等价 fallback。新增 `GroupMotionRolePortTest` 用第70轮逐位曲线值验证 mapping（包括尾条 c1=.95/c2=.90 的 background/content scale、c0 背景 alpha 用 group element、header alpha 等）。
- `StackMotionPort` 从阶段一 240ms 线性升级为本地 **550ms** 总时钟，逐属性/角色求值：
  - child row translationY 用 Companion 展开/收起 per-index 曲线；顶层普通行/group root 的 translationY 取 group event default（展开 .99/.4、收起 .99/.7），这是对未直接覆盖场景的事件级适配，尚非逐角色验证；
  - 展开时高度与 `displayContentHeight()` 立即到最终值（复现 trace 的 `animateHeight=false`/根高度即时到位），只有高度缩小时才用本地 `PathInterpolator(.4,0,.2,1)`（FAST_OUT_SLOW_IN 等价）插值；未使用原生对象；
  - child row/背景/content/header 的 alpha、scale 独立计算；`GroupMotionRolePort` 对背景 idx0 alpha 用 .99/.2、对 idx>=1 按 Companion；content idx0 无数据则 fallback，idx>=1 按 Companion；
  - `ExpandableViewStatePort` 重新引入本地 layer 目标字段（background scale/alpha、content scale/alpha、header alpha/y），`NotificationChildrenContainerPort.onMeasure` 给折叠目标设置 `1-0.05*i` scale/alpha0（c1=.95,c2=.90），展开目标为1；`TreeRow.applyStackState` 把状态写到模块 own 的 `NativeRowBackgroundPort.background/content`。这些值来源于本轮 trace 的实际显示数据，不读取原生当前动画状态。
- **本轮为局部匹配，不是完整复刻**：分层写值目前主要作用于 fullSurface（展开时选中的 full 内容），收起时 `NotificationContentViewPort` 仍把 full surface 设为 outgoing/INVISIBLE并显示 compact preview，因此收起过程中背景/content 收缩可能看不到，尾端 c1/c2 的缩放目前只在展开进入 full surface 时可见；compactPreview 自身的层变换尚未接入。另外 c0 content alpha（无对应 Companion/未回读）、顶层普通行 y 曲线、深层通知模板的内容内部变换仍是适配/未验证；未接入 TransformState P3。GroupTraceProbe 仍在 debug 构建中，可继续采集原生；本地 LS logs 仍使用 `LS ...` 前缀。
- `testDebugUnitTest` 全通过（原曲线矩阵 + 新角色/索引测试）并 `assembleDebug` 成功；工程 adb `install -r` 成功，重启 SystemUI PID `22510`。下一步需用户在使用 `experimental_stack=true` 的通知列表（不是原生通知中心）点击 3 子或更多子通知组的展开/收起，观察：主位移是否按 550ms 先快/过冲后稳定、尾条 c1/c2 的缩放是否出现，以及收起和反向是否连续；同时明确记录上述 full/compact 分层未接通造成的差异。在用户反馈前不宣称与原生一致。

### 第72轮补充：用户真机反馈与修复

- 用户实测 PID22510：主位移“明显更接近原生了”，但指出收起时展开的子卡片全部瞬间消失，动画路径不完整。根因在本地 `NotificationContentViewPort.select`：展开转收起时把旧 fullSurface 立即设 INVISIBLE、选中 compactPreview，只有父容器高度在缩，展开内容层没有继续参与；这是本地生命周期错误，不应归因原生。
- 第一轮修复：收起时旧 fullSurface 保留 VISIBLE 并放到前景，compactPreview 选中留在下层；fullSurface 的 background/content 继续由本地 layer state 做 alpha/scale 淡出，结束后 `settleTransition()` 再移除旧 surface。展开仍选中 full。反馈：收起有改善，但展开时旧折叠预览仍瞬间消失，且子卡片绘制层级“反了”（应越靠下的子卡片越靠后）。随后改为过渡期间两侧内容都保持可见、按方向决定谁在前景（展开选中 full 在前，收起 outgoing full 在前）——这也是基于观察的本地适配，**用户要求折叠预览需要重新记录 native 数值/逻辑再单独复刻，因此不再凭当前结果继续猜预览行为**。
- 第二处修复：用户截图显示展开后 header 与第一张子卡片之间明显空位；排查不是布局高度变化，而是新加的 `getChildDrawingOrder()` 索引映射错误：header 移到最后绘制后仍 `drawingPosition > headerIndex ? slot--`，导致 5 个子项实际绘制序列首项重复、c0 未绘制，空白就是漏画的第一张卡。改为纯函数 `ChildDrawingOrderPort.order(childCount,headerIndex,attachedViewIndexes,position)`：子项从下到上反转绘制（c4,c3,c2,c1,c0），header 最后，并新增单测验证恰好六个索引全部出现、首张子卡不被漏。`testDebugUnitTest`+`assembleDebug` 通过，安装重启当前 PID30640。待用户再次确认空位消失；随后按新要求单独追踪折叠预览（compact preview）的原生状态/数值/生命周期，再考虑其复刻，不能把当前保留旧预览的适配当作原生等价。

### 第73轮：按用户要求单独记录原生 GroupHeader 与折叠预览（只读追踪，不改本地动画）

- 用户确认绘制顺序修复生效：“空位消失了，子卡片动画正常”；随后要求单独重新记录原生组标题栏和折叠预览通知的值/逻辑。扩展 `GroupTraceProbe`：manager 入口先 `sampleFrame(0)` 抓折叠前快照；逐帧新增 `PREVIEW`（NotificationContentView 的 visible/target/animation-start type、contentHeight、contentHeightAtAnimationStart、mSingleLineView/mContractedChild/mExpandedChild/mHeadsUpChild 的 class/id/vis/alpha/translation/scale/top/left/w/h/measuredH，以及 Hybrid 的 title/text/conversation sender/icon/facepile 几何；不记录文字）；新增 `HEADER` 的 top/left/w/t/h/translationX/Z/stackingDistance、`mGroupHeaderViewState` 的 y/alpha/z/scale、容器 `mChildrenExpanded/mCurrentHeaderTranslation/mHeaderVisibleAmount`；TXFROM/TXTO 增加 5 层 View 父子链以确认配对归属。两次用户原生采样：`../work/round73_native_header_preview_trace.log`（GT9396行）和 `../work/round73_native_header_preview_transform.log`（GT4888行，增加祖先链/会话子项字段）。无 crash/Hook failed。
- **原生 GroupHeader 初态（管理器点击前）**：`NotificationGroupHeader` 宽1440px、高83px、layout top0、translationX0、translationY119、alpha0、visibility=4(INVISIBLE)、translationZ=-1、scale1、stackingDistance0；同一时刻容器 `mGroupHeaderViewState = {y119,alpha0,z-1,hidden0,gone0}`，`mChildrenExpanded=0,mCurrentHeaderTranslation=0,mHeaderVisibleAmount=1`。展开点击后 viewState 立即改成 `{y44,alpha1}`，但 View 实际仍从 y119/alpha0 开始，约 ms82 仍为119/0，ms116变为约118.28/.582，后经 `.99/.2` 物理曲线到44/1（550ms窗口）；visibility持续0。收起时 viewState→`{y119,alpha0}`，实际从44/1移动淡出，约321ms仍亮(alpha~1.2e-5,y93.28)，最终回到y119/alpha0/visibility4。`mCurrentHeaderTranslation`本轮程序化点击中保持0、`mHeaderVisibleAmount`保持1，不能把它们当本路径的动画目标；header无scale变化，主要目标就是 ViewState y/alpha，且收起结束前保持可见。
- **原生折叠预览初态**：5个 attached child 的 `NotificationContentView` 初始 `mVisibleType=3`（映射 `mSingleLineView`），`mContractedChild`/`mExpandedChild` 大多 visibility4；c0 是 `HybridConversationNotificationView@1e2204a`（h52、alpha1、y0、scale1；title `TextView@51bb1c` left264/w622/h52，mTextView left886/w521/h52，sender vis8/GONE，icon44px），c1..c4 是 `HybridNotificationView` h55（各自 title/text view 可见、alpha1、y0、scale1）。行本身 c0 高52、c1..c4实际高55；在折叠窗口只有前 c0/c1/c2 的 row alpha=1/可见，c3/c4 row alpha0/INVISIBLE（但 attached 且其内部 singleLine view 仍为 vis0）；这与 getMaxAllowedVisibleChildren=3 对应。原生折叠态不是移除后3条，而是保留所有 attached rows、部分 row 隐藏。
- **原生内容切换/TransformState**：展开后 c0..c4 的 `mVisibleType` 从3切到0，同时 `mAnimationStartVisibleType=3`（一段时间后回-1），`mTransformationStartVisibleType` 本轮始终-1。旧 `mSingleLineView` 不会立刻隐藏：展开约ms82新 `mContractedChild` 已可见，c1 old singleLine 到约ms426才变INVISIBLE，c0到约ms459；旧/新层的 alpha、translation同帧运行。收起同样先 vt3、`mAnimationStartVisibleType=0`，旧 contracted 保持可见并 alpha渐降（约313ms→0，随后约321ms visibility4），新 singleLine持续可见并做变换；不能把收起简单实现为隐藏旧full。新增祖先链后确认本设备 c0 的 TransformState 配对：新 `NotificationTopLineView` 内 `TextView@3703f77` ↔ 折叠预览 `HybridConversationNotificationView` 内 title `TextView@51bb1c`；展开TXFROM amount0→1（新从旧变），TXTO反向同amount直到1；收起反向。本轮仅此一对TXFROM/TXTO命中（约每次43–46对，覆盖0..1），其他 Hybrid 的 title/text 未见TransformState调用，不能擅自假设所有预览都有同形变。`result=false`为原生transformViewTo返回观察值。
- 当前只用这份新数据记录，不修改本地折叠预览实现；现有本地 `NotificationContentViewPort` 的 full/compact 可见性逻辑仍是上一轮反馈驱动适配、并非从此追踪得出的完整复刻。下一步可用这些输入重建本地预览的 state：折叠态创建/保留 HybridConversationNotificationView 或 HybridNotificationView（按内容类型），singleLine 原尺寸/位置；展开时让旧 preview 与新内容两种视图共存，按 native TX 的 view 配对、amount 和实际 alpha/visibility时点复刻；收起反向；header 单独使用 y119/alpha0↔y44/alpha1（本地按布局坐标换算）及在收尾才隐藏。

### 第74–75轮：把 Header、折叠预览和根背景的实测规律接入本地

- **GroupHeader 坐标/曲线的修正过程**：先按 trace 的 `hty` 把 header 从 layout top 41 改为 layout top0 + `setTranslationY(41)`，用户指出 16dp 被移到 header 下方。根因是 `NotificationGroupHeader` 继承 `PropertiesFrameLayout`：普通 `setTranslationY` 只更新逻辑字段 `_translationY`，实际可见位置要看 super translation。补采 `getY()`/`getSuperTranslationY()` 的 round75 trace 证实真实位置：折叠隐藏 rest `y0`（后续由 super 走到119）、展开过程中 `y119→116.77→109.2→…→44`，alpha `.99/.2` `0→1`。本地最终改回 layout top0，并同时调用逻辑 `setTranslationY` 与 native `setSuperTranslationY`（`applySuperTranslationY`）；位移使用本地 `.GroupMotionRolePort` 的 group-root header/fallback 路线，alpha `.99/.2`。这样 16dp 的实际上垫恢复在 header 上方，并向原生 y44 目标靠拢（本地密度换算为41px）。
- **折叠预览文字/图标真实动效**：用户反馈内部文字没有真正渐变。用 `LP` 本地日志确认 `HybridNotificationView` 的 title/text alpha 确实按 `CrossFadeHelper` 变化（如 `1→.878→.731→.56…`，会话 text 还 `translationY 0→44`）。这轮改为把 **single-line 预览层置于 fullSurface 之上**（`NotificationContentViewPort.select`），避免 full 的新背景先盖住旧预览；`GroupPreviewMotionPort` 用 360ms LINEAR 的变换时钟（`fraction*550/360`）驱动标题/正文/图标的 CrossFade；当前设备 `Interpolators.ALPHA_OUT` 依字节码修正为 `(0,0,.8,1)`，`ALPHA_IN=(.4,0,1,1)`，端点 `.5833333`。会话通知使用原生 `HybridConversationNotificationView` 的 title/message/icon 字段：展开时 title 退出、message/icon 淡出且 message 下移；收起反向渐入并回到 0。
- **根组背景卡片的真实路径（纠正此前漏看/误判）**：`mBackgroundNormal.getHeight()` 始终是 2270，不能拿它当可见高度；`getActualHeight()` 从 `256→223→216→…→199`（第一子项目标高度）约200ms 内收缩，`getY()`/`getSuperTranslationY()` 从 `0→50.6→…→160`（第一子项目标 y），`bga=1/bgsx=1/bgsy=1`，直到动画结束约642ms 才 `visibility=8`；收起时从 `(actual199,y160,visible)` 反向回到 `(256,0,visible)`。`ExpandableViewInjector.updateGroupBackgroundStackingInfo()` 通过 `setSuperTranslationY` 写入真实位移，round75 trace 的 `bgY==bgTrueTY==bgty` 证实它不是只读/逻辑值（round75 新字段 `getSuperTranslationY/getSuperScaleX/getSuperScaleY/getY/getActualWidth`）。本地现在：`NativeRowBackgroundPort.setNativeActualHeight()` 调用 clone 的 native `setActualHeight`；`TreeRow` 以第一子项 `firstChildTargetHeight()/firstChildTargetY()` 为目标，使用真实 `setSuperTranslationY` 做 y 位移，height 用 group-element 曲线、translation 用 group-default 曲线（收起反向）；`updateGroupBackground()` 在过渡中保持可见，`settleTransitionViews()` 后置 GONE，收起开始立即恢复可见。此前“保留整组大卡片并随 layout 增长”和只改 layout height 的版本均已废弃。
- 用户真机复测（PID32635）最终反馈：“明显改善，接近原生”。`:app:testDebugUnitTest` 全通过（含 `GroupMotionRolePortTest`、`GroupPreviewMotionPortTest`、`ChildDrawingOrderPortTest` 与原曲线矩阵）；Debug `assembleDebug`、adb `install -r` 成功。
- **仍未完全原生 / 尚未搬的部分**：预览的 CrossFade 是按原生 `HybridNotificationView` 指针字段在本地每帧应用（不是调用 native `ViewTransformationHelper` 的 TransformState 对象）；会话预览到展开标题的 `TransformState.transformViewFrom/To`（round73 捕获的 `NotificationTopLineView.TextView ↔ HybridConversationNotificationView.TextView` 配对）仍未搬到本地，会话 title 目前直接按 trace 隐藏/移动44px近似；非会话 Hybrid 的内部形变/图标原机制也未全部复现。根背景的 height/translation 动画用了本地 groupElement/group-default 曲线拟合原生 `stackingInfo` 的最终值和方向，尚未逐位复刻 `NotificationStackingInfoCalculator`/所有 stacking 分支；该设备、该组的参数来自 round75 trace，不保证所有 group 类型/大小的每一帧逐值一致。旧 `GroupTraceProbe`/本地诊断日志仍在 debug 构建内。

### 第76–80轮：折叠组 APP 图标、收起叠影排查，以及删除/上部变短补位

- **折叠通知组的 APP 图标已接入**：`NotificationChildrenContainerPort` 新增 `groupAppIcon` overlay。图标来源不是自绘，而是从原组 `NotificationChildrenContainerInjectorImpl.mAppIcon` 复制已由 `NotifImageUtil` 绑定的 drawable、scaleType、tint/filter、background、padding、outline clipping 与 contentDescription；折叠态按原生 `notification_app_icon_size`（38dp）和 `notification_app_icon_margin`（15dp）放到左侧垂直居中。展开时用 round75 INTERP 的 ImageView 曲线：展开 `.99/.4`、收起 `.99/.7`，`translationY 0→firstChildTargetY` 且 alpha 1→0（反向恢复）。`ChildDrawingOrderPort.orderWithOverlay()` 把它放最后绘制，并新增单测；组数量角标未搬。用户确认“图标修复完成”。
- **收起时叠影尚未解决（用户暂搁置）**：用户反馈组从展开收起时背景/旧子卡边界会透到下一张独立通知；已按 native trace 修了子行自身 alpha 的 companion 曲线、c1–c4 收起持有展开高度、c3/c4 收起时 target y 对齐 index2 等真实差异，也试过组根裁剪、临时隐藏背景等诊断，均未解决并已撤销临时裁剪/隐藏。当前不能宣称收起层叠完全原生；此事不再阻塞补位动画任务。
- **round79 原生删除 trace**：`../work/round79_native_remove_trace.log` 显示这版 ROM 的普通删除（快速滑出时）走 `AnimationEvent type=2 REMOVE_SWIPED_OUT`、`type=8 HIDE_SENSITIVE`，长度都是 `360ms`；合并 filter 为 `A0H1T1X0Y1Z1S0DS1D0G0GE0`，所有受影响行 `duration=360, delay=0`，translationY 自定义插值器返回 `null` → 默认 `FAST_OUT_SLOW_IN`，没有逐行延迟/过冲。非滑出 `REMOVE` 为 `464ms`；`VIEW_RESIZE`/`CHANGE_POSITION` 长度为360ms。
- **补位最初是本地定制，已改为事件状态驱动**：先用过 `650ms / damping .82 / response .62 / 每行 40ms` 的欠阻尼弹簧+错峰，这只是本地定制，不是原生；后按 round79 trace 移除。`StackMotionPort` 现在有独立 `reflow` 周期：`submitTree` 前快照 `presented`，重绑后用 `StackScrollAlgorithmPort` 目标位置/高度做 from→target；每帧由 `AnimationFilterPort` 的 animateY/Height/Alpha/X/Z/Scale 位决定是否插值，默认用本地 `PathInterpolator(.4,0,.2,1)` 等价的 FAST_OUT_SLOW_IN，无过冲、无逐行 delay。补位总高度按事件 duration 同步插值；filter 不允许 alpha 时不再动 alpha。
- **新增最小原生状态依赖**：`AnimationEventPort`（0–17 类型常量、本机 `LENGTHS`、事件 filter）、`AnimationFilterPort`（本机 18 组 filter 布尔位、合并规则、hasDelays/customDelay）、`AnimationPropertiesPort`（duration/delay/filter；removal 的 custom interpolator 为 null）、`StackStateAnimatorPort`（合并 filter、取最大 duration、calculateChildAnimationDelay 当前移除分支为0）。`StackStateAnimatorPortTest` 用 round79 黄金值锁定 `type2+hideSensitive → 360ms/A0H1T1X0Y1Z1S0DS1D0G0GE0`、`REMOVE →464ms + alpha`、`VIEW_RESIZE →360ms` 等。
- **`submitTree` 事件生成**：删除条目时根据来源生成 `REMOVE_SWIPED_OUT` 或 `REMOVE`，并加 `HIDE_SENSITIVE`；没有删除但现有列表可能变高/变短时生成 `VIEW_RESIZE`。由于 `StackEntryModel.key` 与 `DataStore.Item.key` 不同，最初被误判为 type1/464ms；现同时记录被滑行的 View 身份做匹配，真机日志已确认快速短滑为 `events=2 removed=1 type=2 filter=A0H1T1X0Y1Z1S0DS1D0G0GE0 duration=360 delay=0`。
- **实验列表横滑删除触摸**：`TreeRow` 新增水平拦截与跟手 `translationX`（组内子行不截获；纵向交给 ScrollView）。判定使用与旧列表一致的原生语义：`|dx|>60%宽`（`DISMISS_FRACTION`）或 `|vx|>500*density`（`DISMISS_ESCAPE_VELOCITY`）且方向一致；快速轻甩走180ms、慢速拖远走剩余距离/速度计算。UP 不再用零位移样本覆盖速度，并保留本次手势同方向最大瞬时速度，解决了快速短滑不触发。滑出后调用现有 `onDismiss`/组根 `onDismissPackage`，并标记 View 供事件生产识别为 `REMOVE_SWIPED_OUT`。
- **验证**：`:app:testDebugUnitTest` 与 `:app:assembleDebug` 通过；工程 adb `install -r` 成功。用户在 PID17519 确认快速短滑能删且“补位正常”；round80 日志显示删除走 type2/360ms/filter 正确。未替代用户执行任何触摸。
- **仍未搬 / 不是原生完整**：只覆盖 `REMOVE_SWIPED_OUT` / `REMOVE` / `HIDE_SENSITIVE` / `VIEW_RESIZE` 的最小 removal–refill 子集，未接 HUN、shelf、面板、添加、清除全部、分组事件等；没有完整 `AnimationEvent` 队列/NSSL 调用链，没有真实的 `performRemoveAnimation`/transient-view 删行退场（当前横滑动画后直接从树中移除），`hideSensitive` 只进 filter 状态但本地敏感内容层未接；`calculateChildAnimationDelay` 的 hasDelays/goToFullShade 分支未实现。当前可称为“原生事件语义驱动的最小补位子集”，不能称为完整原生补位动画。

### 第81轮：触摸状态机补全、被删行 transient 退场与按压缩放衔接

- **触摸状态机补全**：`TreeRow` 在按下时用 `MiuixSpringEase.pressDown` 将缩放到 0.9，松手用 `pressUp` 回弹；水平拖动时按宽度比例降低内容 alpha（旧列表通用行同款 `row.setAlpha(1-p)`），不可删除项拖动按旧 `RowTouch` 的 `0.3*width*sin(...)` 阻力约束，不再拒绝拖动；未达删除条件回弹改用 `MiuixSpringEase.swipeSnapBack`（与旧 `RowTouch` 同一 `stiffness=550,damping=.52` 的弹簧等效）并在回弹时恢复 alpha；成功滑出走180ms/慢滑用距离速度算时长，且加 `alpha(0)`。长按计时采用旧 `ViewConfiguration.getLongPressTimeout()*1.5`：折叠组预览长按直接 `onGroupHeaderClick()` 展开组，普通通知长按沿用旧 `beginManagePress` 入口，非长按普通点击仍走内容 OnClick。
- **按压缩放与组展开衔接**：用户反馈长按组预览时卡片先跳回原大小再组展开。根因是按压直接改 View scale，而 `StackMotionPort.begin()` 从 `presented`（上次写入值为1）快照。现在 `onGroupHeaderClick()` 先取消按压动画，再用 `StackMotionPort.captureLiveScale()` 把当前真实 scale 写入 `presented` 后 begin；`from` 记录约0.9，组展开动画从0.9→1衔接。普通点击组预览同样经过该 capture。用户真机确认“已衔接，触摸状态机正常”。
- **被删行 transient 退场**：`submitTree` 不再立刻移除被删 `TreeRow`。先从 `motion.reflowStartState()` 取旧显示 y/height，把旧 View 从原节点位置摘出后添加到宿主末尾，按对应 `AnimationEventPort.length` 和 filter 动画：`animateHeight` 时逐帧缩小 view layout/clip height；`animateAlpha` 时淡出；`REMOVE_SWIPED_OUT` 保持 alpha0（滑出已到0）；完成后 `removeView` 并 `motion.forgetView`。补位仍同时进行；`empty` 在有 transient 时不显示，最后一个退出后才恢复。特殊行（Section 等）仍立即移除。退场曲线的本地实现使用 `FAST_OUT_SLOW_IN` 等价 PathInterpolator，是按事件语义的近似，不是调用原生 `performRemoveAnimation` / transient container。
- **P1 已核实（`../work/round81_native_height_trace.log`）**：用 UID2000 的 `cmd notification post -S messaging` 发可展开测试通知，在原生通知中心展开→收起后，S17/S18 的 `EVENTS` 都是 `AnimationEvent type=9 VIEW_RESIZE length=360 filter=A0H1T1X0Y1Z1S0DS0D0G0GE0 delay=0`；所有受影响行 `INIT/ANIMATE dur=360 delay=0`，translationY 自定义插值器为 `null` → 默认 FAST_OUT_SLOW_IN。于是本地无删除变化时生成 `VIEW_RESIZE`（type=9, 360ms，同 filter）不再是假设，已与原生实测对齐；删除后的补位（`REMOVE_SWIPED_OUT` / `REMOVE`）另有 round79 trace 证据。
- **验证与状态**：`:app:testDebugUnitTest`、`:app:assembleDebug` 通过；安装真机验证的中间 PID 有28115/30864/1095。用户确认按压缩放/滑动删除/回弹/滚动/长按逻辑正常，最终确认点击或长按组预览衔接自然。`GroupTraceProbe` 仍仅作 debug 只读采集；触摸测试均由用户完成。

### 第82轮：组根与组内子通知的长按/横滑归属修正

- **展开态组根长按收起**：上一轮长按分支只处理 `group && !expanded`，展开态组头/收起按钮长按会走普通通知的 `actions.manage` 进入模态。现改为带子项的组根不论展开/折叠，长按都走同一个 `onGroupHeaderClick()`（折叠→展开、展开→收起）；普通通知仍走管理。
- **组内子通知触摸归属**：父组根 `onInterceptTouchEvent` 原本对整块区域都安排按压和长按计时器，子行虽可视，父计时器仍会触发并收起整组；同时父级也可能把子行横滑误当成整组滑动。现在在组根 `ACTION_DOWN` 时检测落点：若 `expanded` 且触摸落在任一 attached child 的屏幕矩形内，父组根不缩放、不排长按、不拦截，交给子行。另将 `TreeRow` 的适用条件从“仅父=宿主”放宽为“顶层行或 `NotificationChildrenContainerPort` 的子行”，子行自己的长按管理/横滑删除才真正执行。
- **验证**：用户真机确认长按收起按钮直接收起、组内子通知长按进入管理、横滑只删该子通知、折叠组长按展开和普通通知长按管理均正常；PID `12338`。`:app:testDebugUnitTest`、`:app:assembleDebug` 通过；未改原生事件/曲线。

### 第83轮：messaging 通知右侧展开按钮映射到既有管理模态

- **问题**：新 `TreeRow` 绑定原生 contracted 模板后未给 2025 messaging 模板自带的 `android:id/expand_button`（0x102032e）设置 listener，所以点击右侧箭头无反应。用户明确选择“映射到模态就行，不用重新做原位展开”。
- **修复**：`attachExpandButtonToManage(nativeContent)` 对该按钮设置点击，非分组行且当前有 Item、动画空闲时调用既有 `actions.manage(currentItem, TreeRow.this)`（与旧列表 `attachNativeExpandButtonClick` 的进入 `beginManagePress` 映射一致）。其余按钮/父级手势不改变。
- **验证**：用户真机确认点击 messaging 展开按钮进入既有通知管理模态，其他点击/长按/滑动正常；PID `14487`。`:app:testDebugUnitTest`、`:app:assembleDebug` 通过。原位展开未做（按用户要求）。

### 第85–86轮：独立模态玻璃偏暗，控制变量实机验证（2026-12-24）

- 将模态宿主双玻璃半径从额外覆盖的 40/500 恢复为容器参数 110/110；构建、ADB 安装、重启 SystemUI 后，卡片仍偏暗。半径不等于亮度；该差异不能解释当前现象。
- 加入仅由 `debug.mergeshade.modalglass` 属性控制的临时实验入口，使用静态 Settings 背景、同一通知、固定取样点。`round85_static_{baseline,shade,contain,exclude,passoff}.png` 和 `round85_ab_static.log`：基线三个卡片内部 RGB 为 (52,52,52)/(54,54,53)/(63,63,63)；shade/contain/exclude 完全相同。shade 将卡片外部 (23,62,115) 改为 (23,32,59)，但不改变玻璃内部，故不采用全屏遮罩。passoff 内部降至 (44,44,44)/(44,44,44)/(51,51,51)，说明 pass-window 采样正在起作用，禁用更暗。
- `round86_{baseline,wide,raw,noradius}.png`、`round86_ab.log`：同一静态背景下，基线内部 (51,57,65)/(57,57,57)/(63,63,63)；wide= (52,56,62)/(57,57,57)/(63,63,63)，改变半径效果极小；raw= (31,41,56)/(38,38,38)/(35,36,36)，设置宿主背景模式 0 更暗；noradius 与基线相同。三轮 assembleDebug、安装、SystemUI 重启均通过，测试后清空实验属性。未发现采样日志对应的崩溃。尚未修复偏暗；下一轮优先隔离卡片玻璃所在窗口与材质初始化时序，不用额外颜色补偿掩盖问题。
### 第87–89轮：同窗口采样实验及回退

- 第87轮在静态背景下验证材质重新同步无改善；700ms 延迟将玻璃背景移动到列表窗口的实验（`../work/round88_samewindow.png`）由用户明确确认：模态展开稳定后玻璃亮度与列表一致，但展开过程中仍偏暗。该延迟是实验实现，说明窗口采样路径显著影响亮度；不能仅凭这一结果断言具体 GPU 重复混色次数。
- 第89轮尝试自第一帧将玻璃背景放在列表窗口，结合行位置、缩放、透明度、实际高度同步。构建及安装成功，用户实测玻璃背景发生明显位置偏移，拒绝该方案。
- 按用户要求回退到第85轮前的初始实现：移除同窗口背景搬移、几何监听、延迟实验、属性分支和混色实验调用；恢复宿主双半径覆盖 40/500，保留此前已有的模态背景子 View、玻璃材质和列表逻辑。不再继续试验。研究结论保留；初版玻璃偏暗问题仍存在。
- 回退版本 `:app:assembleDebug` 成功，ADB install -r 成功，SystemUI PID 14321 → 17251。未再次执行触屏实验，等待用户确认位置恢复。

### 第90轮（收口）：实验列表模态改为同窗口渲染，玻璃与列表一致

- 用户提供的结论：模态玻璃偏暗是“二次模糊”的结果；原生模态不会在已经模糊的界面上再叠一次窗口级模糊。前几轮把玻璃背景搬到列表窗口/调 radius 都是在采样结果上试参数，未触及根因。
- **根因与最终路径**：实验列表来源的 `TreeRow` 模态（`NotificationStackHostPort.nativeStateForSourceRow(sourceRow) != null`）不再走独立 `ModalHost`（新 WindowManager 窗口自带 backdrop，叠在已模糊的控制中心窗口上会二次模糊并变暗），改走 `NotificationOverlayView` 同一窗口内的 `ManageLayer + ModalWindowViewPort` 路径；模态卡的 `ModalNotificationRow` 仍保留从源行原生状态克隆、应用 MiGlass 的 `NotificationBackgroundView` 子层。玻璃因此直接复用列表窗口已有的 backdrop，和列表/原生模态是同一套混色。旧列表入口仍走原 `ModalHost`，未改动其路径。
- 其他随同修正：`ModalNotificationRow.setGlassBackground` 把原生背景子 View 加到 `ModalContentView` 之前；`setActualHeight`/`onLayout` 同步原生背景 actualHeight 与 MiGlass SDF；进入/退出动画期间通过 `MiGlassCardPort.setOutlineAnimating` 设置 `outlineIsAnimating=true`（原生展开参数），结束恢复 false。全屏 `shade_background`、窗口级 `applyContainerViewBlur`/复制 blur 环境等实验调用已从实验列表模态路径移除。
- **验证**：用户真机确认“玻璃一致，模态功能正常”（PID `19988`）；普通模态、展开组内子模态、菜单、展开/收起、退出均无回归。`:app:testDebugUnitTest`、`:app:assembleDebug` 通过；`../work/round84_*` 保留参数/采样日志证据。

### 第91轮：Android 系统通知 app 图标方形修复

- 设备上 3 条 Android 系统通知（id 62/32/26，BigTextStyle）`miui.appIcon = 0x010805b8 (ic_miui_usb)`；`NotifImageUtil.getCustomAppIcon` 经 `AppIconsManager.getIconStyleDrawable` 出来的应是圆角样式。原生 `MiuiNotificationViewWrapper.handleViews$1` 会无条件执行 `applyAppIconAllowCustom`，覆盖内容绑定阶段已写入的图标。
- 根因：我们 `NativeViewWrapperLite.fillMissingAppIcon` 在 `appIcon.getDrawable() != null` 时提前 return，导致这三条通知保留了模板/内容绑定阶段的未圆角方形 app_icon，没有像原生 wrapper 那样再用 AppIconsManager 的样式化结果覆盖。
- 修复：去掉该早退（仍保留 IM `appImIcon` 已有 drawable 时不覆盖），按原生顺序重新 custom → AppIconsManager → item icon → smallIcon 取图。用户真机确认三个 Android 系统通知 app 图标已为圆角矩形，其他通知正常；PID `24015`。`:app:testDebugUnitTest`、`:app:assembleDebug` 通过。

### 第92轮：堆叠组大背景迁移尝试与完整回退

- 按“每个子卡独立拥有原生背景”方向试验：删除 `groupSurface` 包装/独立高度位移动画，给折叠 compactPreview 补各子卡自己的 MiGlass。真机反馈：挡住了下方独立通知的层级仍在，反而把折叠预览的玻璃删掉。用户要求回退到修改初版。
- 已还原 `NotificationStackHostPort` 到 `b81ec40`，未提交任何失败改动；随后用不同颜色水平线（根/包装/背景 actual/childContainer/各 child/下一行 top）做了边界对照，确认可见截断线与 `TreeRow`（组根）和 childContainer 的下边界重合，`G.bgActual`/子卡下边界不重合。该轮结论：先撤销大背景结构试验，转查顶层裁剪。

### 第93轮：方案 B 阶段 1（裁剪控制变量实验）与正式裁剪拆分

- 依 `../work/../MergeShade-Group-Clipping-Plan.md`（用户提供的方案 B）先做最小实验：在 `StackScrollAlgorithmPort.updateClipping` 临时忽略正在收起的组根的临时显示矩形对后续行 `clipStart` 的贡献，并记录 `originalClipTop/experimentClipTop`、组根/下一行 Y/H、bounds。
- 第一次用户反馈“不变”，已回退实验；随后用户提供的中间帧截图显示白 `next.top` 在截断线上方、截断线对齐 root 下边界，证明该段下一行顶部确实被 clipTop 裁掉。重新启用实验并加亮绿色 `next.clipTop` 线后用户确认“截断现象消失了（正常了）”。日志：`f=0.045/# originalClipTop=8→0`、`f=0.15/144→0`，应用后下一行 bounds 为完整高度。
- 正式拆分（本地状态职责拆分，不是完整原生 StackStateAnimator 搬运）：
  - `ExpandableViewStatePort` 新增 `stackClipTopAmount`（通知间目标/动画裁剪）与 `viewportClipTopAmount`（当帧视口顶部裁剪）；`clipTopAmount` 只作为 `max(stack, viewport)` 后 clamp 到 `[0,height]` 的输出，reset/copy/apply 全覆盖。
  - `StackScrollAlgorithmPort.calculateTargetClipping(nodes, ambient)` 只在 `resetViewStates` 后按目标 Y/height 求 precedingEnd-start，传播给 `stackClipTopAmount`；`updateViewportClipping(states, ambient)` 只按当帧显示的 `contentToViewport(y)<0` 求 viewport 量，不再跨行动画累积高度、也不覆盖 stack 量。`NotificationStackHostPort.onMeasure` 增加目标裁剪调用，`layoutAndApply` 改用视口阶段。
  - `StackMotionPort`：组过渡/补位把 `stackClipTopAmount` 作为独立属性插值（组用 FOSI，补位按 `AnimationFilterPort.animateTopInset` + 已有事件时长/delay）；`resolveReflow` 的 `changed` 判断加入裁剪变化，早退/中断从 `from` 当前显示值开始。未改组内子行的 bottom clip、visible-limit、组几何曲线、玻璃。
  - 新增 `StackClippingModelTest` 7 项：无重叠目标=0；动画当前高度临时重叠不传播；目标真实重叠仍裁；stack/viewport 取最大并 clamp；视口独立；clip 起止/中断；copy 携带字段。`testDebugUnitTest` 通过。
- 用户真机确认正式方案 B 核心场景：“截断消失，绿线靠近白 next.top”。`testDebugUnitTest`、`assembleDebug` 通过。

### 第94–96轮：组标题栏/折叠预览的触控与按压缩放回归

- 回归中用户连续反馈：折叠预览短按后缩放卡住不回、展开标题栏短按要等待后才收起/异常缓慢缩小；静态看 smali 曾误判“标题文字没有 click、长按菜单”，随后以用户实测为准纠正。最终实测原生契约：
  - 折叠预览短按：短暂缩小，恢复同时展开；长按：按住随按压进度缩到 0.9，或提前抬手；最终恢复同时展开。一直按着到按满 0.9 会不等抬手自动触发恢复+展开。
  - 展开标题栏短按整组短暂缩放后收起；长按同样按住缩到 0.9/提前抬手后，恢复同时收起。
  - 收起箭头短按/长按：直接收起，无缩放；展开后子卡片滑动/长按/点击与独立卡片一致。
  - 原生 smali 核对：`ExpandableNotificationRowInjector` 的 touchDown/touchUp ease 配置为 {1.0,1.0}/{.95,.35}；`ExpandableNotificationRow.onTouchEvent` DOWN/UP 调 `startTouchScaleAnimateIfNeed(0.9f/1f)`；MIUI `NotificationGroupHeader` 由 injector 给 `mCollapsedButton` 绑 click；`ExpandableNotificationRow$1.onClick → toggleExpansionState`。用户实测表明标题区同样触发组切换，实际行为以用户观察为准。
- 修复：
  - `TreeRow` 回到“组根独立 press 状态”：`groupPressAnimator/groupPressScale/groupPressArmed` 与 `StackMotionPort` 的 550ms 几何分离，不再 `captureLiveScale`、不再把按压缩放并入 group from 快照；`applyStackState` 对组根重新应用独立 pressScale。
  - 按下：`groupPressArmed=true`，1→0.9 用原 `MiuixSpringEase.pressDown` 参数；不启动组长按任务。
  - 提前抬手：`onInterceptTouchEvent` UP/CANCEL 先 `resetPressScale()`（取消向下动画→pressUp），正常 click 触发 `onGroupHeaderClick()`；按满 0.9 由 `groupPressAnimator.onAnimationEnd` 自动 `resetPressScale()+onGroupHeaderClick()`，并置 `swipeLongPressed` 吞掉后续事件，防二次切换。取消/替换动画不触发切换。
  - 展开态标题 `nativeGroupHeader` 本体设置 `OnClickListener → onGroupHeaderClick()`，让标题文字短按即时触发；`nativeGroupButton` 保留自己的 click。
  - 仅对 `nativeGroupButton` 的触摸跳过整组 press-scale；收起箭头列的命中 y 拓展到整条 header 带。
  - 折叠态子行 `!group && groupPreview` 在 `onInterceptTouchEvent` 直接 return false，不再启动子行自己的 press/longpress，避免抢在父组长按之前进入普通管理；短按仍由 compactPreview 的 click 回 `collapsedGroupAction`。展开后 `groupPreview=false`，子行恢复独立触摸。
  - 用户标记图反馈：橙色 header 与蓝色按钮已正常，但二者上下的绿色空隙仍走旧路径。新增 `isInsideExpandedHeaderBand`：`[TreeRow top, 第一条 child top)` 整宽为 header 触摸带；左/中（含绿色空隙）走标题语义，右端与 `nativeGroupButton` 同列延伸整条带仍走按钮语义（无缩放直收）。绿色区无子 click，在 `TreeRow.onTouchEvent` 补 UP→reset+onGroupHeaderClick、CANCEL→只 reset；DOWN 消费、MOVE 留给 ScrollView 拦截。
  - 临时用于对比的边界彩线、`LS clip experiment`/`LS group press`/`LS group click` 日志及 `GROUP_BOUNDARY_DEBUG` 在最终前已全部移除；之前的临时 `captureLiveScale` 调用/方法已删除。
- 真机验证（用户操作）：
  - PID `15054`：方案 B 核心“截断消失，绿色 next.clipTop 靠近白 next.top”。
  - 过程中发现“短按标题栏仍像长按继续缩”，日志确认 850ms pressDown + 450ms `swipeLongPressTimeout` 的 `LS group click`；根因是我们以长按超时触发组切换且标题无即时 click（还曾错误地只对整条 header 跳过 press-scale，已按最终契约修正）。
  - PID `8462`：六项基础触摸按模型修正；用户反馈绿色 header 带仍走旧路径。
  - PID `20067`：header 触摸带扩展后，用户确认“绿色上下空隙及右侧箭头列、橙色标题、蓝色按钮、子卡片全部正常”。
  - 回归时用户发现“组收起/展开后任一卡片无法上下滑”。首次查日志时只剩 5–6 项，viewport height=2136、组展开 contentHeight=1424、折叠=919，均小于视口，无滚动范围；`cmd notification post` 临时加通知未进入实验列表（refresh 不增长）。随后用可恢复的 `adb shell wm size 1200x3200` 临时把视口压到 1200（应用代码未改）：诊断日志先出现一次收起后的 range=0（此时 content=710，自然不可滚）及 BSV intercept=false；用户按“保持组展开、从子卡片文字区域起手”重测后确认“这次能滚动”（展开时 range=363，ScrollView intercepted 正常），说明不是触摸拦截回归，之前的失败是收起后内容不足/起手落在了别处。临时 BSV intercept 与 TreeRow DOWN 日志已删除，显示尺寸已恢复 2136x3200。
- 本轮状态：裁剪修复与组触控状态机均为本地实现；未宣称已搬完整原生 `StackStateAnimator` 裁剪动画/完整原生触控类。测试需 `wm size` 时已恢复；未使用 adb/模拟触摸代替用户操作。

### 第97轮：无滚动范围时的上下越界拉伸——最小纵向手势转交

- 用户实测：长度够滚动时无异常；长度不足一屏时，展开/收起组后在卡片内起手上下拖只有按压缩放/回弹，不能触发列表整体越界拉伸。
- 根因：新 `TreeRow` 的纵向过 slop 分支只 `swipeTracking=false; swipeLastVx=0; resetPressScale(); return false`，随后依赖 Android `ScrollView` 自行 intercept；内容不足一屏时 `range=0`，ScrollView 不 intercept，`BounceScrollView.onTouchEvent/handleMove()` 收不到 MOVE，已有的 self-managed overscroll（overTop/overBottom/overAccum→setContentTranslationY→springBack）不会启动。旧列表的 RowTouch 有显式 `scrollView.handleRowDragDown(); scrollView.handleRowDragEvent(ev)` 转交（“无论列表能否滚动、是否在边界”），新 TreeRow 没接。
- 最小修复（仅 `NotificationStackHostPort.TreeRow`，不改 ScrollView 越界物理）：
  - 新增 `rowDragHandoff` 状态及 `startRowDragHandoff`/`findBounceScrollView`；纵向拖动超过 slop 时立即取消按压缩放（组根 `cancelGroupPressScale()`，普通行 `animate().cancel()+setScale1`），调用 `BounceScrollView.handleRowDragDown()` / `handleRowDragEvent(ev)`，并让 TreeRow intercept 本次手势。
  - 此后 TreeRow.onTouchEvent 的 MOVE/UP/CANCEL 全部转发给 `handleRowDragEvent(ev)`，UP/CANCEL 清 `rowDragHandoff`；新手势 ACTION_DOWN 也重置该状态。
  - header 空隙带（无子 click 消费、走 `TreeRow.onTouchEvent` 的 `groupPressArmed` 分支）也补 MOVE 超 slop 的方向判定：纵向执行同样 handoff，横向恢复原有 `swipeDragging` 横滑逻辑并请求父级不拦截。
- 真机验证：原尺寸 `2136x3200`、内容不足一屏（range=0）下，用户确认展开组子卡片内起手上下拖“有越界拉伸，正常”；临时 `wm size 1200x3200` 使内容超过一屏后，用户确认滚动、越界拉伸和其他触摸“全部正常”；随后已恢复 `wm size` 为 `2136x3200`。`:app:testDebugUnitTest`、`:app:assembleDebug` 通过。
- 结构边界：这只是把新 TreeRow 接回已有的本地 BounceScrollView self-managed overscroll，是用户要求的最小修复；尚未搬原生 `NotificationStackScrollLayout`/`TouchHandler`/`NotificationSwipeHelper` 的完整 gesture ownership 与 `customOverScrollBy`，不能称为完整原生触控结构复刻。

### 第98轮：最简媒体通知自定义按钮图标缺失/尺寸异常

- 用户反馈最简媒体通知的按钮图标异常：网易云喜欢/歌词有图标，`pr`/`to` 成了文字；B 站 `li`/`cl` 成了文字（此前正常）。日志确认 `item.actions` 的 `Notification.Action.icon` 是 `TYPE_RESOURCE`，但 `Icon` 的 `resPackage` 为空：`Icon(typ=RESOURCE pkg= id=0x7f081e4a)`。`loadMediaActionIcon` 只在 resPackage 非空时 `loadDrawable`，失败后只按 `actionTitle` 查 `PlaybackState.CustomAction` 的 `mediaCustomActionIcons` map；网易云只登记了 like/lyric，`pre/toggle` 与 B 站 like/close 不在 map，所以回退为文字。
- 修复一（图标来源）：`loadMediaActionIcon` 的优先级改为 **Notification.Action 自己的资源**（resPackage 非空可直接 loadDrawable；resPackage 为空时用 `item.pkg` 的 `Resources.getDrawable(action.icon.getResId())`，复用 `loadMediaActionIconById`）→ PlaybackState custom-action map 兜底 → 文字。日志中网易云 `note_btn_pre/note_btn_play_ms` 等与 B 站 `ic_notification_action_*` 图标成功加载，无 icon unavailable。
- 修复二（尺寸）：全部改用 Notification.Action 资源后网易云四个图标（源 intrinsic 46px）在旧 40dp 布局里被放大到110px，用户确认四个都异常大。截图量得旧规则下 map 图标可见约40–48px，40dp 会放大到84–88px；改为可见图像尺寸 `min(dp(40), max(intrinsicWidth, intrinsicHeight))`（无 intrinsic 时仍40dp），48dp 触摸容器不变。即尊重源图标自身密度/留白，只把40dp作上限；网易云 46px 图标回到原心形可见大小，B 站77px按自身 intrinsic 尺寸。
- 真机验证：用户确认网易云四个图标大小自然一致，B站正常，点击也正常。`:app:testDebugUnitTest`、`:app:assembleDebug` 通过，最终 PID `13196`；临时 intrinsic 日志已删除。
- 说明：根因来自 `fb5f34e` 引入“最简媒体按钮 + mediaCustomActionIcons 兜底”时对空 resPackage 的 Notification.Action icon 没有解析方案（更早版本直接 `ai.icon.loadDrawable(ctx)`，那时部分通知可能仍有 resPackage）；不是最近组触摸/裁剪提交引入。此修复不切换到完整原生媒体控件移植，仍是本地最简媒体控件的资源加载与尺寸修正。
- 2026-12-30 补记：第76–80轮记录的“组数量角标未搬”现已由 r67 补上。按原生 `NotificationChildrenContainerInjectorImpl.mGroupNumberFl`/`notification_template_part_group_number` 在 `NotificationChildrenContainerPort` 的组 APP 图标右上角加 34dp 定位框、18dp 圆底数字，显示折叠组子项数；展开/收起随组图标动画，和已删除的 AOSP `+N` overflow 不是同一元素。验证与后续触摸项见 BUG/PANEL 两文档。

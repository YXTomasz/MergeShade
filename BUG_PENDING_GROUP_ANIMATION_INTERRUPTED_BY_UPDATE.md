# Bug 与原生对齐改造：分组通知状态、刷新与结构协调

更新：2026-12-29  
状态：进行中（持续实现，完成一项勾选一项；真机触摸与视觉验收集中放在文末）  
范围：MergeShade 通知列表的分组、刷新、结构协调与相关触摸/动画  
明确不做的范围：关闭列表内单条通知的卡片展开，单条通知展开统一使用模态。分组自身的展开/收起仍在本改造范围内。

## 已经确认的问题

### 1. 进度更新期间模块列表停在旧快照

测试通知按“按钮 → 可回复 → 实时进度”依次发布时，原生通知中心能立即看到三条；模块列表只看到旧快照里的“按钮”，直到进度结束才显示三条所在的分组。

实际日志结论：

- 进度期间 `onNotificationPosted` 约每 250ms 到达一次；
- `NativeListBridge` 捕获、`SingleLineViewBinder.bind()`、`HybridNotificationView.bind()` 等 hook 也都会调用刷新；
- 每个进度周期约产生 8～10 次 `scheduleRefresh()`，集中在几十毫秒内；
- 当前 `scheduleRefresh()` 每次都 `removeCallbacks(refreshTask)` 后重新延迟 220ms；
- 上一次 220ms 任务尚未执行，下一次进度更新的请求又把它取消并重新计时；
- 因此整个进度周期内 `refreshTask` 一次都没有真正执行；进度结束、刷新请求停止后，任务才执行并提交最新快照；
- 临时对照中只限制“同一窗口最多投递一次刷新”后，进度 38% 时模块就能显示“进度 + 可回复 + 按钮”的完整分组，证明原生树和监听快照中并没有缺项。

因此：`withCollectedGroup()` 不是这次缺项的原因；它只在 `setItems()` 内执行，而 `setItems()` 根本没有被调用。`DataStore.snapshot()` 与 `NativeListBridge` 的数据是完整的，问题是刷新任务被反复重置而饿死。

### 2. 内容更新、结构变化、材质/呈现变化仍混在同一条绑定路径

当前已有局部修复：

- `StackEntryModel.structureSignature()` 区分结构；
- 顶层结构相同走 `updateContentOnly()`，防止进度内容更新取消正在播放的分组动画；
- 分组动画期间 `showFullContent(preserveGroupTransition)` 不重写背景 alpha/可见性/材质。

但仍未解决：

- 结构变化时 `submitTree()` 仍会整树重建并 `cancelImmediate()`；
- `TreeRow.bind()` 同时承担身份、内容、子项、背景、组头、图标和可见性；
- 子项增删、移动时仍会递归 `bind()` 所有子行；
- `NotificationChildrenContainerPort.setAttachedChildren()` 仍按目标列表删除/重新挂载，不是最小 keyed reconcile；
- 材质/呈现没有独立签名与更新入口；分组动画期间跳过的材质变化没有“动画结束后补应用”的记录。

### 3. 分组状态归属仍主要在 View 上

`TreeRow.expanded` 仍是主要展开状态。虽然已有 `GroupExpansionManagerPort`，目前它只同步到 `setChildrenExpanded()`，没有作为唯一的模型状态驱动所有组视图。

因此存在：

- 面板关闭时 `collapseGroupsForReopen()` 通过逐个调用 `onGroupHeaderClick()` 模拟用户点击收起；
- 多个展开组逐个收起会反复调用 `StackMotionPort.begin()`，上一段过渡被取消；
- 组删除/重建、View 复用、动画结束交错时，展开状态可能残留在 View 上；
- `StackMotionPort` 当前只有一个 `groupTransitionOwner`，多个组动画不能像原生状态一样独立并存。

### 4. 组删除语义不是按组删除

组行横滑删除会调用：

- `TreeRow`：`actions.dismiss(item, group=true)`；
- `NotificationOverlayView`：`listener.onDismissPackage(item.pkg)`；
- `DataStore.cancelPackage(pkg)`：遍历快照，取消该包下所有 clearable 通知。

这会把同包的其他组或组外通知一起删掉，不是只删当前组。应改为按当前组的实际通知 key 集合删除。

### 5. 当前组与原生组的主要差异

按“已搬 / 近似 / 未搬”分类：

**已搬或已有主要基础**

- 从原生树识别普通组、bundle 组和聚合组；
- 组 key、摘要项、子项关系；
- 克隆原生组头主体、组 APP 图标；
- 当前普通 MIUI 组的主要布局常量、折叠预览子项的原生单行绑定；
- 550ms 展开/收起弹簧、主要曲线、背景/内容分层缩放；
- 点击组头和折叠预览切换展开/收起；
- 组玻璃背景、按压缩放、组内子项模板与简单滑动删除；
- 同结构内容更新的原位路径。

**仍是本地近似**

- `TreeRow` / `NotificationChildrenContainerPort` / `StackMotionPort` 是自建 host/port，不是原生 `NotificationStackScrollLayout` / `ExpandableNotificationRow` / `NotificationChildrenContainer`；
- 组根背景 stacking 用实测曲线拟合，未完整搬 `NotificationStackingInfoCalculator`；
- 折叠预览到完整内容用 `GroupPreviewMotionPort` 的逐帧 alpha/translation，不是 `TransformState` / `ViewTransformationHelper`；
- 会话标题位移等是实测近似；
- 组头部分文字、动作说明、颜色/布局仍是本地组合；
- 组按压和滑动状态机仍是本地实现。

**尚未完整搬或缺失**

- 展开状态由模型单一持有、面板关闭幂等直落折叠态、多组状态生命周期；
- 结构变化不取消无关组动画；
- 按 key 的最小子项增删/移动协调；
- 真正的分隔线 View、子项 removal transient/overlay、完整圆角/clip/叠影；
- 原生低优先级、bundle、系统展开分支；overflow/`+N` 属 Google/AOSP 样式，经典样式没有，已从代码删除且不纳入目标；
- 经典组头分组信息与数量文本（不是 AOSP 溢出数量角标）；
- 组跟手拖拽展开、反向、松手速度 settle、完整触摸归属仲裁；
- 原生 `GROUP_EXPANSION_CHANGED` 事件链及完整 `AnimationEvent` 队列；
- “更多通知”补偿组与原生 AOSP Fold/overflow 页面不是同一结构；不移植 AOSP 页面；
- 顶层排序会按模块媒体/进行中/进度/补偿组规则移动组，可能偏离原生分组顺序。

**明确排除、无需为列表搬运**

- `ExpandableNotificationRow` 单行展开状态；
- public/private 布局切换；
- 单行 big/contracted 内容展开；
- 单行展开时标题/正文/图标/背景内部变换；
- 单条通知的跟手展开和折叠其他通知；
- Modal 的展开逻辑不在本次列表改造中重写，只保留现有调用边界。

## 目标架构

```text
原生通知集合 / NodeSpecBuilder 捕获
        ↓
统一的一版数据：原生树（成员/顺序/组）+ 监听快照内容
        ↓
主线程 applyLatest()：单个 pending，只处理最新版本
        ↓
按 key 比较上一棵已应用树与当前树
   ├─ 内容签名变化 → 仅原位重绑该行内容
   ├─ 结构签名变化 → 仅新增/删除/移动受影响节点
   ├─ 材质/呈现签名变化 → 仅重做背景/玻璃/裁剪
   └─ 分组几何/动画 → StackMotionPort 持有并更新目标
```

约束：

- 合并刷新只能是性能优化，不能成为正确性的前置条件；
- 纯视图绑定 hook 不应反复重置用户可见刷新的 deadline；
- 内容更新不重建行，不取消分组动画；
- 结构变化尽量保留未受影响行和未受影响组动画；
- 状态（展开集合、组 key、已应用结构）由模型持有，View 只投影；
- 材质绑定是独立维度，不并进结构协调；
- 每一层只处理真正变化的节点，未变化的行/子项/背景/动画不得被重新写回静态值。

## 详细修改方案与任务清单

### A. 刷新调度与触发源（P0，先止血）

方案：

1. `scheduleRefresh()` 使用已有 `refreshScheduled` 作为“有一个待执行任务”的标记。
2. 任务未执行期间再次请求，不删除、不重新 `postDelayed`；只说明“有更新”，真正执行时读取最新树/快照。
3. `refreshTask` 开始时清空 pending；正常执行结束后，如果期间又有请求，再投递下一轮。
4. `refreshNow()` 因 `ov.isBusy()` 暂缓时，80ms 重排必须继续保持 pending，不能把标记清掉后丢失更新。
5. 快速删除后的 16ms polling 同样维持 pending，并在读取到最新快照后结束。
6. 管理态期间保留现有的模态进度原位更新，不触发列表结构重建。
7. 限制刷新周期后，再逐步收窄触发源：捕获只更新最新数据；纯视图绑定 hook 不再单独驱动整表提交；所有请求统一进入同一个 pending 调度器。
8. 增加刷新调度单元测试，至少覆盖：连续请求不会重排、忙碌暂缓保持 pending、执行中再次请求会再跑一次、执行时取最新版本。

- [x] A1 `scheduleRefresh()` 改为单 pending，重复请求不再重置计时
- [x] A2 忙碌暂缓与快速删除 polling 路径保持 pending
- [x] A3 收窄 `SingleLineViewBinder` / `HybridNotificationView` 等纯绑定 hook 的重建触发
- [x] A4 增加刷新调度纯逻辑测试并通过
- [x] A5 进度期间无触摸日志确认刷新按时执行（测试应用广播，2026-12-29 真机确认）

### B. 分组展开状态改为模型持有（P0）

方案：

1. 以 `GroupExpansionManagerPort` 的 expanded key 集合作为唯一权威状态；新增 `clearAll()`，返回被清空的 key 或通知所有监听者。
2. 新增 host 级监听消费：组 key 变化时，只同步 key 对应的组行，不依赖某个 View 自己保存状态。
3. `TreeRow` 的 `expanded` 只作为渲染缓存；新增/重绑组时从模型读取，不能在 `bind()` 中把 View 旧值写回模型。
4. 用户点击只更新模型；由模型监听驱动 `childrenExpanded`、预览/完整内容选择、组头可见性和背景状态。
5. 面板关闭时不再模拟用户点击：一次性收集并清空展开集合，取消进行中的组过渡，幂等直落折叠终态，清掉背景/预览/子项几何残留，再请求布局。
6. 删除组/替换组 key 时清理模型中的失效 key；隐藏期间的刷新不得把旧状态重新投影出来。
7. 多组展开时保持每个组独立的模型状态；新动画只能影响对应组的过渡，不能把其他已展开组的状态改掉。当前单 owner 的动画能力不足时，先保证其他组静态终态不被破坏，并把并发动画差异记入剩余缺口。

- [x] B1 `GroupExpansionManagerPort` 增加清空、快照与变更结果接口及单元测试
- [x] B2 `TreeRow` 的展开状态改为从模型读取，禁止 `bind()` 回写旧状态
- [x] B3 点击/收起/重绑统一由模型监听驱动组视图
- [x] B4 面板关闭改为一次清空并幂等直落折叠终态
- [x] B5 组删除/重建/隐藏期间清理失效展开 key
- [ ] B6 多组展开状态与单组过渡的报告/日志验证，记录剩余并发动画差异

### C. 组删除改为按当前组成员删除（P0）

方案：

1. 在 `StackEntryModel` / `TreeRow` 上维护当前组的实际通知 key 集合，包含嵌套子项和模块补偿组子项，排除摘要/合成 key。
2. `NotificationStackHostPort.Actions` 增加 `dismissGroup(List<String>)`，不再把组删除降级成 `onDismissPackage(pkg)`。
3. `NotificationOverlayView` / `OverlayController` 增加组 key 集合的取消入口。
4. `DataStore` 增加按 key 集合取消的方法，只对存在且 clearable 的通知调用取消。
5. 组内单条通知删除仍只删除该条；如果该组已空，由下一次树刷新按原生树删除整组。
6. 保留应用级“关闭该应用所有通知”的管理动作，不把它和组滑动删除混用。

- [x] C1 组模型保存当前成员通知 key 集合
- [x] C2 组横滑删除改走 `dismissGroup(keys)` 链路
- [x] C3 `DataStore` 增加按 key 集合取消并测试
- [x] C4 保留管理态应用级取消语义；按 key 取消增加 clearable/组成员/同包其他通知回归测试
- [x] C5 更新组删除相关注释与日志，移除 `wholeGroup -> pkg` 的旧说明

### D. 内容、结构、材质/呈现拆成独立更新维度（P1）

方案：

1. 为每个已绑定行保存三个签名：
   - 内容签名：标题、正文、进度、模板/样式、媒体、动作、图标相关值；
   - 结构签名：key、kind、bundled、父子成员与顺序；
   - 呈现/材质签名：原生 materialType、GLASS/BLUR/NON、背景来源、全卡/折叠预览、当前容器状态。
2. `TreeRow.bind()` 只用于新行或必须重建的行；已有行分拆为：
   - `updateContentOnly()`：只重绑内容/点击目标/组头文字；
   - `reconcileStructure()`：只处理身份、子项增删移动和几何；
   - `applyPresentation()`：只处理背景克隆/玻璃 apply-clear、裁剪、圆角、全卡/预览选择。
3. 材质模式仍从原生 `notificationMaterialStateInteractor.materialType` 读取，不另造模块模式：
   - GLASS 才 `MiGlassCardPort.apply()`；
   - 离开 GLASS 时 `clear()` 恢复原背景；
   - BLUR/NON 保留克隆原生背景和原生模糊状态。
4. 分组动画期间不重写 `StackMotionPort` 拥有的 alpha/可见性；材质/呈现变化写 pending，动画 settle 后补应用。
5. 组背景、普通背景、折叠预览背景分别由各自呈现入口处理，不因某条普通通知内容变化而全部重做。
6. 保留并扩展现有结构签名测试，增加内容/材质签名与延迟呈现测试。

- [x] D1 定义并测试内容/结构/材质三类签名
- [x] D2 拆分 `TreeRow.bind()` 为内容、身份、子项、呈现路径
- [x] D3 `updateContentOnly()` 仅对内容和点击目标变化生效
- [x] D4 材质变化独立触发 GLASS/BLUR/NON 的 apply/clear
- [x] D5 分组动画期间延迟材质/呈现变化并在 settle 后补应用
- [x] D6 组背景、普通卡、折叠预览背景的更新隔离

### E. 顶层与组内按 key 协调（P1）

方案：

1. 顶层不再对结构变化的整棵树无条件 `bind()`：按 key 复用已有 `StackNodePort`，仅新建缺失行、移除消失行、调整顺序与受影响行。
2. `TreeRow` 子项按 key 递归协调：已有子行复用，新增创建，删除进入退出/transient 路径，移动只更新顺序与目标位置。
3. 协调前捕获旧结构/旧位置，协调后只给真正变化的节点生成结构动画事件；未变化节点保持 `ViewState` 和动画快照。
4. 正在播放的分组动画：
   - 不因内容更新取消；
   - 不因无关组的结构变化取消；
   - 当前动画组自身发生增删移动时，优先保留未受影响子项和当前 owner，必要时只在原生确实无法继续时才结束该组动画，并记录剩余差异。
5. 新增/删除/移动先用现有 `AnimationEventPort` 与 `beginReflow` 能力；不足的事件类型逐项补进 `StackStateAnimatorPort`，不做无记录的自定义动画替代。
6. 保持退出 View 的父级转换、坐标修正和动画完成清理；移除时优先用子容器的 transient/exit 语义，而不是重新挂载已有子项。

- [x] E1 顶层 `submitTree()` 改为 keyed reconcile，保留未变化行
- [x] E2 组子项递归 keyed reconcile，未变化子项不重新 bind
- [x] E3 子项重排不 remove/re-add 未变化 View
- [x] E4 结构变化只给受影响节点生成动画事件
- [x] E5 无关组动画在结构协调期间保持；当前组的结构冲突走明确策略并记录
- [x] E6 组删除/新增/重排/刷新交错时的 JVM 结构模型测试（结构签名、通知 key 集合、LIS 最小移动）

### F. 子容器结构补齐（P1/P2）

方案：

1. `NotificationChildrenContainerPort` 不只是列表容器：补上被当前普通 MIUI 分支省略的原生状态。
2. 子项增删移动走最小协调；对应分隔线使用原生 inflate 的分隔线 View，并随子项增删移动。
3. 子项删除的 divider 使用原生 overlay/transient 退出流程，或在本项目中按原生调用顺序实现等价结构，不能用立即消失代替。
4. 补低优先级折叠、bundle、经典样式的系统展开态判定与布局分支；AOSP Google 样式独有的 overflow/`+N` 不移植。能直接从原生 `GroupLayout` 读取的值继续读取，不能读取的值按反编译公式实现。
5. 补圆角/裁剪/overlap 逻辑，优先复刻原生 `updateChildrenClipping`、`applyRoundness`、`childNeedsExpandedClipPath` 等分支。
6. 保持当前已验证的普通 MIUI 折叠/展开坐标与 header inset，不回退。
7. 对无法在本地容器拿到原生 View 引用的状态，明确读取来源；不得用外观近似冒充完整分支。

- [x] F1 子容器按 key attach/move，不重挂未变化子项
- [x] F2 原生分隔线 View 与子项绑定，并遵守原生 `mShowDividersWhenExpanded` 开关
- [x] F3 子项删除的 divider overlay 淡出与清理结构
- [x] F4 低优先级、bundle 分支核对与补齐；AOSP-only overflow/`+N` 已删除，系统展开属于已排除路径，不另造
- [ ] F5 圆角、clip path、重叠与裁剪补齐
- [ ] F6 普通 MIUI 组几何回归保护（公式与实测值测试）

### G. 组手势与点击生命周期（P1）

方案：

1. 从原生 `NotificationStackScrollLayout.TouchHandler` / `ExpandHelper` / 组头点击分支核对实际展开手势，不自行发明手势。
2. 补齐跟手展开/收起所需的 fraction、位置、速度和中途反向信息；复用现有原生曲线与 `StackMotionPort` 状态，不新建另一套弹簧。
3. 松手按位移/速度决定 settle 或 revert；动画进行中连续点击/反向要从中途值继续。
4. 组头/折叠预览点击、下压、取消、滚动抢占、横滑删除的触摸归属按原生顺序处理。
5. 补多指、滚动/fling 中触发组变化、动画中滚动等并发组合的明确行为，至少不崩溃、不残留翻译/缩放/alpha。
6. 保持长按单条非组通知进入模态的现有路径，不把卡片内展开搬回来。

核对结论：原生纵向拖拽展开由 `ExpandHelper` 驱动 `ExpandableNotificationRow.isExpandable()`，不是独立的组拖动状态机。该路径会同时进入单行通知展开，属于本改造明确排除的“列表内卡片展开”。因此本次不另造一个只展开组的拖动手势；保留点击展开、按压/取消、滚动抢占和横滑删除的既有组路径。

- [x] G1 反编译核对组展开手势入口和状态字段
- [x] G2 确认拖拽属于 ExpandHelper 行展开；按排除范围不新增独立组拖拽状态机
- [ ] G3 点击触发的 settle/revert 与连续点击衔接验证
- [ ] G4 组头、预览、滚动、横滑的触摸仲裁补齐
- [ ] G5 手势取消/多指/fling 交错清理测试

### H. 组头、预览、背景与原生视觉（P2）

方案：

1. `GroupPreviewMotionPort` 从本地逐帧属性能做的部分，逐步改为原生 `TransformState` / `ViewTransformationHelper` 结构；不把当前 44px 位移近似称为完成。
2. 组根背景按原生 `NotificationStackingInfoCalculator` 分支驱动高度/位移/圆角，补齐不同组大小与尾部数量。
3. 补组数量角标与组头其他原生元素，优先克隆原生 wrapper/View，避免自绘新增。
4. 处理折叠/收起态子卡叠影，补顶部/底部圆角与背景层级。
5. 组排序继续使用原生树顺序；模块自己的媒体/进度/补偿组排序只作为明确记录的本地策略，避免误认为原生顺序。

- [ ] H1 经典样式组预览到完整内容的过渡（进行中）：AOSP/Google 样式使用的 `ViewTransformationHelper`/`TransformState` 浮点路径不适用于经典样式，之前的 `NativePreviewTransformPort` 已撤销；经 smali 确认经典 `HybridNotificationViewInjectorImpl` 正常展开走 `MiuiCrossFadeHelper.fadeOut`（210ms、`GROUP_ELEMENT_INTERPOLATOR`），收起走 `fadeIn`（210ms、`GROUP_ELEMENT_COLLAPSE_INTERPOLATOR`）。模块现按此 210ms 一次性动画淡出/淡入预览标题与正文；组内所有子通知的完整内容另按原生 `NotificationContentView.selectLayout(animate=true)` 的 one-shot 过渡做 210ms `ALPHA_OUT`/`ALPHA_IN` 交叉淡化；组根玻璃背景在展开/收起 owner 期间保留并按 `GROUP_ELEMENT_INTERPOLATOR` 与首条子卡背景交叉淡化。用户已触摸确认预览文字淡出、首条/后两条完整内容淡出、展开玻璃卡平滑过渡；其余预览/完整内容几何与背景细节继续按经典源码核对。
- [ ] H2 组背景 stacking 按原生 calculator 分支补齐
- [x] H3 经 smali 核对并删除：`NotificationChildrenContainer.updateGroupOverflow()` 在 `showMiuiStyle()==true` 时直接移除 `mOverflowNumber` 并返回，经典样式没有 `+N`；只有 Google/AOSP 样式才创建。模块已彻底删除 overflow `+N` 的生产代码、绘制/布局支持与测试，不再保留 Google 分支。
- [ ] H4 折叠/收起叠影与圆角/层级
- [x] H5 组排序与补偿组边界审计（确认顶层媒体/进行中/进度/补偿组排序是模块本地策略并在代码注释与本文记录）
- [x] H6 组预览数量角标（2026-12-30，用户已确认）：按原生 `NotificationChildrenContainerInjectorImpl.mGroupNumberFl` 补上经典 MIUI 组数量角标（不是已删除的 AOSP `mOverflowNumber`/`+N`）。使用原生 `notification_group_number_fl_size`=34dp 定位框、`notification_group_number_size`=18dp 圆、`miui_group_number_bg_color`/`text_color`、12dp 粗体数字和 `notification_group_number_fl_margin_end/top`=-11dp；定位框挂在 `NotificationChildrenContainerPort` 的组 APP 图标右上角，显示 `attachedChildren.size()`，仅折叠且子项数 >1 时可见，随组图标使用同一展开/收起 alpha、Y 动画，角标位于图标之上、组头之下。新增 `ChildDrawingOrderPort` 多 overlay 顺序单测。构建 `work/group_number_badge_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 3259），无 FATAL；adb 打开面板后的无障碍树已看到数量为 3、2 的新角标节点（50×50px）；用户已触摸确认折叠态数字正确、位置合适，展开时角标随组图标消失、收起后恢复。该功能完成。

## 验证规则

- 每个完成项先在本文勾选，再继续下一项。
- 构建环境使用工程现有 Gradle/JDK，不改版本号、CHANGELOG、Release。
- 所有 JVM 测试、Debug 构建、安装、SystemUI 重启和无触摸冒烟由实现侧完成。
- 真实触摸、长按、拖动、反向、旋转、录屏和视觉节奏验收全部保留到用户打断后统一测试，不用 ADB/CUA 模拟。
- 测试前应先说明界面、起点/动作、预期和需要回传的日志；测试结果再写入对应条目的验收记录。

## 待用户打断后统一测试（设备触摸/视觉）

以下项目在实现过程中不等待用户，不断追加；用户打断后统一验收。

### T1 进度期间通知不丢项（已通过）

- 测试应用按“按钮 → 可回复 → 实时进度”顺序发布；
- 打开控制中心后观察进度期间是否同时看到三条；
- 预期：进度更新期间列表持续刷新，不再等 100% 后才出现组。

验证结果（2026-12-29）：进度 4%→100% 期间 `MergeShade refresh: 9 items` 每约 220ms 持续执行；21% 时模块列表已显示进度卡、可回复卡、按钮卡三张折叠预览，无缺项。证据：`work/t1_mid.png` 及对应 logcat。

### T2 分组展开/收起期间进度持续更新（已通过，H1 中途视觉仍为近似）

- 展开一个包含实时进度通知的组；
- 在 550ms 展开过程中让进度继续更新；再在收起过程中更新；
- 预期：动画连续走完，进度条/文字仍更新，分组状态最终正确。

验证结果（2026-12-29）：展开 `gen=224 expand=true` 约 563ms 走完，收起 `gen=226 expand=false` 约 567ms 走完；期间 progress tick 与 refresh 持续，没有新的 `cancelImmediate`。截图显示进度 12%→33% 的展开中间帧和 25%→46% 的收起中间帧，最终折叠态正确。证据：`work/t2_c.png`、`work/t2_d.png`、`work/t2_g.png`、`work/t2_h.png` 及 logcat。收起中间帧仍有预览/完整内容标题重叠，属于 H1 未搬完的原生 TransformState 视觉差异。

### T3 结构变化与分组动画（本轮已验证组内新增）

- 在组展开动画中增删或移动一条通知；
- 在另一个组展开时让当前组发生结构变化；
- 预期：未受影响的分组动画不被取消；受影响组出现正确的增删/移动过渡和最终几何。

验证结果（2026-12-29）：先发布新的带头像通知，立即点击组头展开。日志显示 `gen=382 expand=true` 于 21:23:20.367 启动；新通知捕获/结构刷新于 20.774 到达（roots=6、nodes=13、refresh: 10 items），即动画进行到约 407ms 时发生子项新增；动画仍在 20.925 自然结束（约 558ms），没有 cancel。最终截图显示新头像子卡进入组，标题数量从 (4) 正确变为 (5)。证据：`work/t3_e.png`、`work/t3_f.png` 及 logcat。跨另一个组的结构变化和移动/删除场景尚未单独构造。

### T4 模型持有展开状态（关闭于展开动画中途已验证）

- 同时展开多个组，再快速关闭控制中心后重新打开；
- 在展开动画中关闭面板/隐藏列表；
- 删除一个展开组、重建同 key 组、隐藏期间刷新；
- 预期：重新打开一定全部折叠；无残留背景/预览/子项；组删除后不会重新带出旧状态。

验证结果（2026-12-29）：在实时进度触发的组展开过程中，`gen=254 expand=true` 于 21:21:19.823 启动；约 205ms 后执行 `stack reopen reset: collapsedGroups=1`。重新打开后截图显示组为折叠预览、没有残留完整子卡/背景，进度仍在更新。证据：`work/t4_reopen.png` 及 logcat。多组同时展开、删除后重建同 key 组尚未单独验证。

### T5 按组删除

- 同一应用准备两个组或组外通知；
- 横滑其中一个组；
- 预期：只删除该组的通知，其他同包通知保留；管理态“关闭应用所有通知”仍保持原语义。

### T6 材质/呈现变化

- 在列表包含普通卡、组卡、折叠预览时切换系统 GLASS/BLUR/NON；
- 在分组动画进行时切换模式；
- 预期：模式切换后背景正确 apply/clear；动画不被静态材质写回打断；动画结束后补上最新材质。

### T7 组手势

- 点击组头/预览、下压取消、动画中反向/连续点击；
- 按原生支持的方式跟手拖动展开/收起并按速度松手；
- 滚动、fling、横滑删除、多指与组展开交错；
- 预期：无跳变、无残留 translation/scale/alpha、状态和滚动位置正确。

验证尝试（2026-12-29）：T2 已验证展开/收起单次点击与进度并发；T7 的快速反向点击脚本首次运行时控制中心已切到测试 App，匹配到测试页文案并误点，未形成有效组手势证据，保持待测。

### T8 子容器与视觉

- 低优先级、bundle、超过经典可见子项数量、系统展开等组类型；不测 AOSP 样式独有的 overflow/`+N`；
- 分隔线增删移动、收起叠影、圆角、经典组头的分组数量文本；
- 折叠预览到完整内容的 icon/title/body/background 变换；
- 不同组大小与尾部位置的分组 stacking；
- 预期：与原生逐项对照，记录仍存的纯视觉差异，不能只以截图相似判完成。

## 变更记录

### 2026-12-29 已完成

- [x] 源码链路定位到 `submitTree()` 的 `cancelImmediate()`。
- [x] 对照原生行更新与分组动画归属，确认内容更新不应取消分组动画。
- [x] 实现顶层结构签名和结构不变时的原位内容更新。
- [x] 分组动画期间不把背景 alpha/可见性/材质写回静态值。
- [x] 新增 5 项结构签名 JVM 测试并全部通过。
- [x] 诊断日志确认进度期间监听回调持续到达、多个 hook 反复重置 220ms 任务，导致刷新饿死。
- [x] 临时“同一窗口只投递一次”对照确认：进度进行中模块快照/原生树包含完整三条通知。
- [x] 全部诊断与实验改动已移除，源码恢复干净构建并安装验证。
- [x] A：刷新门改为单 pending；忙碌暂缓/快速删除轮询保留 pending；移除纯视图绑定 hook 的刷新触发；3 项调度测试通过。
- [x] B：`GroupExpansionManagerPort` 增加清空与失效清理；`TreeRow.expanded` 由模型投影；关闭面板一次清空并直落折叠终态；组删除/隐藏清理失效 key。
- [x] C：组行保存实际成员通知 key；横滑组走 `dismissGroup(keys)`，不再按包取消；保留管理态应用级取消。
- [x] D：内容签名、材质状态签名、分组动画期间 pending 呈现与 settle 补应用；GLASS 仅走 MiGlass，BLUR/NON 走原生背景克隆。
- [x] E：顶层与组内递归 keyed reconcile；未变化行/子项不重新 bind；LIS 最小移动；结构变化时若当前组动画 owner 仍在则保留动画继续。
- [x] F1/F2：子项最小移动协调；原生 `inflateDivider()` 分隔线 View 按子项状态定位并使用原生 dividerAlpha。
- [x] F4（部分）：低优先级折叠状态直接读取原生 `mIsMinimized`，不再只在 native 容器 stable 时才识别；bundle 继续核对；overflow 属 AOSP 样式已删除。
- [x] H3 过程记录（已废弃实现）：曾按 Google 样式创建 `+N` overflow 角标，随后确认经典样式没有该元素；最终已把该生产路径全部删除，不保留 Google 分支。
- [x] H3 历史纠正记录：先加 `showMiuiStyle` 门控，再按用户要求改为彻底删除 AOSP-only overflow 生产代码、绘制顺序支持与测试。
- [x] H3 设备核对：安装后通过状态栏命令打开控制中心并 dump 无障碍树，`^\\+\\d+$` 文本/描述节点数量为 0；测试组“实时进度完成 100%”折叠预览仍在，确认 `+N` 角标已不再出现。
- [x] F3：子项删除时对应原生 divider 移入 `ViewGroupOverlay`，210ms ALPHA_OUT 淡出后移除；成员变化后重新对齐 divider 索引。
- [x] F5（部分）：非组动画期间被限制/越界的子项按原生规则设为 INVISIBLE（仍保留布局），组动画 owner 期间保持 VISIBLE 让 alpha/translation 完成；完整圆角与 clip path 仍待搬。
- [x] C4：抽出 `selectKeysForCancel()` 纯筛选并新增测试，验证只取消传入 key 中 clearable 的通知，不按包扩大范围。
- [x] H4 尝试与回退：复制源背景 `outlineProvider/clipToOutline/elevation/translationZ` 会让克隆背景按源尺寸轮廓裁剪，导致玻璃高度异常；已全部撤销，H4 仍未完成。
- [x] AOSP-only 清理（2026-12-29）：全部删除 `GroupOverflowPort` 及其测试、`createGroupOverflowNumber/groupOverflowMarginEnd`、容器 overflow 字段/测量/布局/绘制支持、宿主 badge 更新和多 overlay 测试；`orderAll` 只保留经典图标单 overlay。移除上一轮临时图标诊断日志。全部 JVM 测试与 Debug 构建通过，APK 已安装重启；无障碍树 `+N` 节点为 0，展开组子项图标正常。
- [ ] 组预览图标暂时消失现象：用户后续未能稳定复现；已检查图标创建、alpha/visible、owner/expanded、重挂与绘制顺序，日志显示最终态可回到 `alpha=1/own=false`。临时诊断日志已移除，不把一次无法复现当作根因确认；当前重点清理 AOSP/经典样式冲突来源。
- [x] 状态边界清理：删除已无调用的 `NativeRowStatePort.setGroupExpanded()`，避免未来误写原生通知中心组状态；全仓刷新触发审计确认纯视图 binder 与原生组展开 hook 已不再直接驱动列表刷新。
- [ ] A5 验证尝试记录：尝试通过测试应用 START_PROGRESS 广播与状态栏命令做无触摸验证，但测试接收器在后台被系统冻结，广播未真正启动进度，截图仍是旧的 100% 状态；该次未作为验收证据，A5 保持未勾选。
- [x] 绘制顺序清理：删除已无生产调用的旧 `order()/orderWithOverlay()`，旧测试迁移到完整 `orderAll()`；新增图标+溢出双 overlay 的绘制顺序测试。
- [x] F5 回归保护：抽出 `GroupClipPort` 并测试越界/可见上限隐藏、组动画 owner 保留、底部裁剪范围；容器继续使用同一计算路径。
- [x] F4 回归保护：抽出 `GroupLimitPort` 并测试原生稳定 limit 优先、bundle 折叠 0/展开 50、普通组/ bundled 组展开与折叠计数常量。
- [x] 回归修复：divider 现在遵守原生 `mShowDividersWhenExpanded`（本机实测为 false），MIUI 展开组不再显示多余灰条；撤销 outline/clipToOutline/elevation 复制，恢复玻璃卡片完整高度。
- [x] H1 错误路线撤销（2026-12-29）：曾新增 `NativePreviewTransformPort`，把经典预览的 float transform 接到 AOSP `ViewTransformationHelper`/`TransformState`；经典样式实际由 `HybridNotificationViewInjectorImpl` 在 `showMiuiStyle` 分支提前返回，根本不走该 helper。该文件已删除，不再保留 AOSP 配对。
- [x] H1 经典淡出修复（2026-12-29）：`GroupPreviewMotionPort` 改为调用经典 MIUI 的 210ms ViewPropertyAnimator：展开对标题/正文使用设备上的 `GROUP_ELEMENT_INTERPOLATOR` 淡出，收起使用 `GROUP_ELEMENT_COLLAPSE_INTERPOLATOR` 淡入；同一预览同一方向只启动一次，反向时保留当前 alpha 续接。旧 360ms float 时间映射及测试已删除。全部 JVM 测试与 Debug 构建通过，APK 已安装重启；日志多次出现 `classic preview fade out/in duration=210ms` 且无 interpolator fallback；用户触摸确认“已经逐渐变淡，正常”。
- [x] 首条子通知收起裁剪修复（2026-12-29）：原生 `NCC.updateState` 只对索引 1 之后的子项覆盖 `height=getShowingLayout().getMinHeight(true)`，首条 c0 保持 `getIntrinsicHeight()`，组收起后为单行高度，所以只有 c0 的整卡随高度收缩。原生 `TransformState$1.onClippingStateChanged` 对 child-in-group 调 `setClipToActualHeight(false)` 且 `ViewClippingUtil` 向上关闭父容器 clip；模块补 `ExpandableViewStatePort.clipToActualHeight` 和 `GroupClipPort.clipsToActualHeight()`，在 owning group transition 期间关闭子行自身 clip 与 `NotificationChildrenContainerPort.clipChildren`，settle 后恢复。用户触摸确认首条整卡不再被截断。
- [x] 组子项完整内容淡化对齐（2026-12-29）：smali 确认原生组动画结尾对每个 attached child 调 `NotificationContentView.selectLayout(true,false)`，触发经典 `MiuiNotificationViewWrapper` 的 210ms `ALPHA_OUT`/`ALPHA_IN` one-shot；组 child-layer 的 550ms 按索引曲线用于背景/缩放状态。新增 `GroupContentFadePort`，对组内所有子项完整内容做 210ms one-shot 交叉淡化；`TreeRow.applyContentLayerState` 在 owning transition 期间不再用 `layerContentAlpha` 覆盖该 alpha，但继续应用内容缩放和背景 alpha；背景仍按原组曲线。日志每次过渡出现 3 条 `classic child full content fade out/in duration=210ms`；用户触摸确认“正常了”。
- [x] 展开组玻璃卡淡出修复（2026-12-29）：`TreeRow.updateGroupBackground()` 不再在 `expanded` 变 true 的第一帧把组根玻璃背景 `GONE`；扩展 `NotificationChildrenContainerInjectorImpl.startBackgroundAnimation` 的窗口语义，owner 过渡期间保持组根背景可见，并在 `applyStackState` 中按 `GROUP_ELEMENT_INTERPOLATOR` 做展开 1→0、收起 0→1 的 alpha 交叉淡化（与首条子卡背景反向），settle 后按展开/折叠态显示或隐藏，玻璃效果在过渡期间保持激活。用户触摸确认“玻璃卡平滑淡出/过渡”。
- [x] 本轮构建验证：`group_r19_child_clip_build.log`、`group_r20_container_clip_build.log`、`group_r21_child_fade_build.log`、`group_r22_child_fade_build.log`、`group_r23_all_child_fade_build.log`、`group_r24_group_glass_fade_build.log` 均为 JVM 测试与 Debug 构建通过；最新 APK 已安装重启（SystemUI PID 28997），触摸复验由用户完成。
- [x] 新通知末尾占位玻璃框修复（2026-12-29）：根因是 DataStore 的 NotificationListener 快照会早于 SystemUI `NodeSpecBuilder` 捕获新增原生节点到达；`OverlayController.setItems()` 在该窗口调用 `StackEntryModel.withCollectedGroup()`，把尚不在原生树里的新通知临时塞进末尾“更多通知”折叠组，于是先出现一个很小的折叠玻璃框；下一帧原生捕获完成后该占位消失，通知才在正确位置做 ADD 入场动画。修复：`StackEntryModel.pendingNativeCaptureKey()` 检测“重要、非媒体、未 unimportant、刚发布且尚不在原生树”的新通知，`OverlayController.refreshNow()` 在 1.2s 宽限内每 32ms 延后刷新等待原生捕获，而不是立即渲染 collected 占位；超时仍按 collected 兜底，媒体/unimportant 不等待。新增 `StackEntryModelNativeLagTest`（fresh 缺失延后、已捕获/超时不延后、unimportant/media 不延后）。`group_r25_new_notification_capture_build.log` JVM 测试与 Debug 构建通过，APK 已安装重启（SystemUI PID 1926）；用户用真实新通知确认“末尾占位消失了，只在正确位置入场”。
- [x] 面板未完全展开时列表刷新落定修复（2026-12-29）：用户反馈通知列表变动后打开控制中心，展开过程中仍出现列表动画。根因是列表刷新可能在面板隐藏、正在展开或刷新被触摸门延后时到达，`NotificationStackHostPort.submitTree()` 仍按可见状态启动 ADD/reflow 动画；展开后的首次重建也会把延迟到达的变动以动画形式显示。修复：`OverlayController` 增加 `isPanelFullyExpanded()`（`panelExpanded && panelAppearance && lastExpansion>=0.999 && !keyguardLocked`）与 `suppressNextRowAnimation`，`scheduleRefresh()` 在未完全展开时标记下一次刷新必须静态落定；`refreshNow()` 把 `animateRows` 传入 `NotificationOverlayView.setItems()`/`NotificationStackHostPort.submitTree()`；宿主在 `!animateRows || !isShown()` 时取消在途 motion，跳过 reflow 与退场/ADD 动画，直接按最终树布局，完全展开后仍保留原有新通知/高度变动动画。设备验证：关闭时新增通知后打开，展开窗口内无 `LS reflow/LS start/LS frame`，UI 树中已直接出现新通知标题；关闭时删除通知后打开，同样无列表动画且已移除；完全展开后新增通知仍出现 `LS reflow` 与逐帧 `LS frame` 动画。`group_r26_settled_on_open_build.log` JVM 测试与 Debug 构建通过，APK 已安装重启（SystemUI PID 18409）；用户触摸复验确认新增后打开、删除后打开、完全展开后新通知动画三种情况均符合预期。
- [x] 展开时列表基准跟随大时钟（T1，2026-12-29，已实现）：用户要求先做基准跟随，再逐行动画。`NotificationOverlayView` 新增 `listFollowLayer`（root → listFollowLayer → listLayer → scrollView），`applyHeaderClockExpansion()` 把 `followDeltaY = (headerClockStatusBarY - titleCenterY) * (1 - progress)` 同时写给 `listFollowLayer.translationY`；`listLayer` 仍独立拥有 scale/alpha/pivot，overlay 外层继续独立拥有 T2 native stretch；`resetHeaderClockAppearance()` 将 follow Y 清零。首次触摸反馈“收起动画并没有跟随时间文本”：竖直收起在 `appearance=false` 启动模块 220ms `animatePanelOut()`，列表在控制中心继续收时已淡出；r31 曾改为进度驱动但用户要求先撤销它，改为隔离观察状态——r32 移除 `collapsingListWithPanel`/`beginPanelCollapseFromProgress()`，并取消通知列表自己的缩放和透明度变化：`listLayer` 固定 `alpha=1/scale=1`，`resetListAppearanceHidden()`、`animatePanelIn()`、`setPanelExpansionFromNative()` 不再写列表 alpha/scale 动画，`animatePanelOut()` 不再播放 220ms 网格淡出，只保留头部控制项退场/停止媒体 ticker；控制中心可见期间列表只由 `listFollowLayer` 跟随时钟，`onExpansionChanged(0)`/`panelVisible=false` 时先隐藏列表再重置组。用户进一步指出出现/消失位置不一致；核对原生 `expandHeight→clamp/thresh` 与 `appearance=expandHeight>=thresh` 后确认两者应在同一 appearance 阈值，r33 在 `animatePanelOut()` 直接 `listLayer.setVisibility(INVISIBLE)`，不再留到展开 0；`appearance=true` 时重新显示。构建 `group_r30_list_clock_follow_build.log`、`group_r31_collapse_progress_follow_build.log`、`group_r32_list_follow_only_build.log`、`group_r33_symmetric_appearance_visibility_build.log` 通过，最新 APK 已安装重启（SystemUI PID 21671）；等待用户观察出现/消失是否在同一位置。
  - 2026-12-30 状态同步：T1 已实现，后续触摸迭代未再报告跟随问题，最终随 r53 逐行动画一并确认；`listFollowLayer` 保留在 `NotificationOverlayView`。
- [x] 越界拉伸未回弹时快速上滑跳变修复（2026-12-29）：用户反馈先越界拉伸再迅速上滑时，列表和时间文本都会瞬间跳到未拉伸位置再继续收起。原生 `ControlCenterExpandController` 在反向/松手时继续通过 `SpreadRowsAnimator.changeExpand` 平滑驱动 stretch，回调 `notifyStretchHeightChanged` 不因 appearance 翻转而归零（`onExpandFinish` 在 appearance=true 时仍以 `expandHeight=threshold` 让行动画回弹）。模块此前在 `onExpansionChanged` 用 `expandHandoff.stretch()` 覆盖、并在 `appearance=false` 时 `applyNativeStretch(0)` 硬清零，导致跳变。r34 移除 getter 回读覆写与 appearance=false 清零，`onStretchHeightChanged` 不再受 `panelAppearance` 限制（仅锁屏/窗口不可见时复位），stretch 只信原生逐帧回调。构建 `group_r34_stretch_stream_only_build.log` 通过，APK 已安装重启（SystemUI PID 26349）；用户触摸确认“不再跳变，头部/时间文本平滑回弹”。
- [x] 逐行展开动画 V1-alpha（2026-12-29，已确认）：按 `MiuiPanelAnimValueObjectImpl.setIndex$1` 的 `delayPer=index/10` 及 spring 参数（出现 `showScaleAlphaEase=damping lerp(.8,.9), response lerp(.4,.6)`；消失 `hideExpandEase=damping lerp(.8,.9), response lerp(.25,.2)`）在 `MiuixSpringEase` 新增逐行 alpha 工厂。`NotificationStackHostPort.TreeRow` 新增 `rowExpandAlpha`，在 `applyStackState` 统一乘入 `state.alpha * rowExpandAlpha`；`animateRowsAppear()/animateRowsDisappear()` 按顶层 nodes 顺序逐行动画，`resetAllRowAppearancesHidden()` 在 resetHiddenState、隐藏态 submitTree、`setPanelExpansionFromNative(0)` 置 0。`NotificationOverlayView.animatePanelIn()` 启动逐行淡入，`animatePanelOut()` 等所有行淡出结束再隐藏 listLayer（外层在 hidePanelAfterListOut 时隐藏）。当前只实现 expandAlpha，scale/transX/transY 与跟手展开未接，不能算完整复刻。构建 `group_r35_row_alpha_visible_build.log` 通过，APK 已安装重启（SystemUI PID 28862）；命令展开/收起无异常，待用户触摸观察逐行淡入淡出。
- [x] 逐行展开动画 V1-alpha/scale（2026-12-29，已确认）：用户确认逐行 alpha “正常，反向无残留”。r36 加入与 alpha 同一 spring 参数的 `expandScale`：`MiuixSpringEase.panelRowAppear/Hide(index, alphaAmp, scaleAmp)` 用 alpha/scale 的 minVisibleChange 计算时长；`TreeRow.rowExpandScale` 由同一逐行动画驱动，缩放写行内包装层（非组 `fullSurface`、组 `groupSurface`），避免覆盖 TreeRow 根的长按/按压缩放；`applyRowExpandState()` 统一写 `state.alpha*rowExpandAlpha` 与包装层 scale；`resetRowAppearanceHidden()` 同时清零两者。构建 `group_r36_row_alpha_scale_build.log` 通过，APK 已安装重启（SystemUI PID 30068）；未接 expandTransX/Y、跟手展开和低端/滚动分支，待用户触摸观察逐行淡入+缩放。
- [x] 逐行缩放玻璃裁剪边界（2026-12-29）：用户反馈逐行缩放时玻璃卡片部分超出渲染边界。r37 将 `BounceScrollView` 和 `listContainer` 的 `clipChildren` 设为 false，并对 listContainer 关闭 `clipToPadding`，让行卡片 spring 放大时不被内容边界裁掉（窗口/屏幕仍裁剪）；未改 MiGlass SDF 或 spring 参数。构建 `group_r37_row_scale_clip_bounds_build.log` 通过，APK 已安装重启（SystemUI PID 32168）；用户确认“裁剪消失了，缩放正常”。
- [x] 逐行展开动画 V1-translation（2026-12-29，r48 已纠正公式）：r38 接入 `expandTransX/Y`。X 偏移 `±rowWidth/4*(1-expandTransX)`（LTR 为负，RTL 为正）；当时把 Y 误写成 `-rowHeight/2*(1-expandTransY)`，导致初始行间距不变，r48 已改为原生 `scheduleUpdate` 非 scrolled-to-top 完整公式。`MiuixSpringEase` 新增 `panelRowTranslateAppear/Hide(index,xAmp,yAmp)`（出现 showExpandEase=damping lerp(.8,.95)/response **lerp(.3,.35)**，r38 误记 .35→.45；消失 hideExpandEase=damping lerp(.8,.9)/response lerp(.25,.2)）。`TreeRow` 新增 `rowExpandTransX/Y`、`rowExpandTranslateAnimator` 和 appearance token；`applyRowExpandState()` 写 X=`lastStackX + xBase*(1-Tx)`（横滑 gesture-owned X 时让出）；alpha/scale 与 translation 两组动画均结束才回调隐藏列表。r48 后仍只覆盖普通顶层行 appearance 路径，低端/镜像/锁屏/summary 子行等未接，不能算完整复刻。构建 `group_r38_row_translation_build.log` 通过，APK 已安装重启（SystemUI PID 2717）；命令展开/收起无 fatal，待用户触摸观察。
- [x] 逐行 V1 首次打开无位移修复（2026-12-29）：用户反馈 r38 没有位移。诊断日志确认第二次打开时 translation 从 0 起步（w=1332,h=243,startX/Y=0,target=1,xBase=333,yBase=121.5）；首次打开因行在 appearance 之后才由 DataStore 建出，`animateRowsAppear()` 为空，新建 TreeRow 初始 alpha/scale/transX/transY=1，直接出现。修复：`animatePanelIn()` 若 `listLayer` 此前不可见，先 `resetAllRowAppearancesHidden()` 再逐行出现（可见中反向则从当前值续接）；`NotificationStackHostPort` 增加 `rowAppearPending`，appearance 时无行则等首批行建出并 `post` 布局后补播逐行出现。构建 `group_r41_first_open_pending_build.log`、`group_r42_row_translation_final_build.log` 通过，最新 APK 已安装重启（SystemUI PID 8310）；临时翻译日志已移除，待用户复验。
- [x] 逐行 translation 实机帧验证（2026-12-29）：用户仍称看不到水平位移。r43 仅首行逐帧日志显示实际 View 值 `f=0 tx=-333.0 ty=-121.5` → `f=0.2456 tx=-251.2 ty=-91.7` → `f=0.6090 tx=-130.2 ty=-47.5` → `f=0.9691 tx=-10.3 ty=-3.76` → `f=1.0093 tx=3.10 ty=1.13` → 0；证明位移已在 View 层生效。原生预期（LTR）为从左侧 `width/4` 与上方 `height/2` 处 spring 归位（RTL 水平取反）。临时诊断已移除，构建 `group_r44_row_translation_final_build.log` 通过，APK 已安装重启（SystemUI PID 10535）；待用户再次体验。
- [x] 逐行 stretch 索引差值（2026-12-29，待触摸复验）：原生 `changeExpand` 在越界区间 `bigTransY = 0.6*afterFriction(delta) + 0.5*(index/10)^1.5*afterFriction(delta)`。模块 overlay 已用原生控制中心 stretch 承担公共位移（≈0.4*afterFriction），r45 只额外加索引项 `1.25*(index/10)^1.5*nativeStretchPx`。`NotificationStackHostPort.setRowStretchExtra()` 每帧写顶层 `TreeRow.rowStretchOffsetY`，`applyRowExpandState()` 将其加入 translationY，`resetRowAppearanceHidden()` 清零，`NotificationOverlayView.setPanelStretchTranslationY()` 在 stretch 回调更新时同步。构建 `group_r45_row_stretch_index_build.log` 通过，APK 已安装重启（SystemUI PID 12640）；待用户观察越界时下方行是否比上方行多移动一点、随回弹恢复。
- [x] 逐行 changeExpand raw expandHeight 接入（2026-12-29，已实现；越界间距项已由 r49 撤回）：用户选择严格按原生，并指出只在越界时有 index 幅度（横向无 index 振幅）。r46 在 `ControlCenterExpandHandoff` 新增 raw `expandHeight()/expandThresh()`；`OverlayController.onExpansionChanged` 与 `onStretchHeightChanged` 每帧传 raw 值给 overlay/host；`NotificationStackHostPort.setRowExpandInputs()` 用 `delta=max(0, expandHeight-expandThresh)` 与 `MiniWindowRowTouchHelperPort.afterFriction(delta, screenHeight)` 计算 `0.5*(index/10)^1.5*friction` 目标；`TreeRow.setRowStretchTarget()` 用 `EXPAND_TRANS_Y_EASE` = spring(0.9,0.3) 逐行平滑重定目标；`resetRowAppearanceHidden()` 取消并清零。公共 stretch 仍由 overlay 原生控制中心 stretch 承担，此层只加 index 差值。横向严格保持 `±rowWidth/4*(1-expandTransX)` 无 index 振幅。构建 `group_r46_raw_expand_row_index_build.log` 通过，APK 已安装重启（SystemUI PID 16823）；命令路径无 fatal，待用户观察越界/回弹时行间纵向差值。
- [x] 撤回 r45/r46 越界 index 行间差值（2026-12-29）：用户表示其意思不是“行间距变化”，要求先撤回并**不要覆盖安装**，将提供效果截图。已移除 `rowStretchOffsetY`/`rowStretchTargetY`/`rowStretchAnimator`、`setRowStretchExtra`、`setRowExpandInputs`、`setRowStretchTarget`、raw `expandHeight()/expandThresh()` 接入和 `MiuixSpringEase.panelRowExpandExtra`；保留逐行 appearance（alpha/scale/transX/transY）、原生 stretch 公共平移和对称 appearance 可见窗口。`group_r47_revert_row_stretch_index_build.log` 本地编译通过；未重新安装，设备仍是 r46（用于用户截图）。
- [x] r48 行展开初始压缩修复（2026-12-30）：用户给出 4 张原生连续截图，指出原生出现时行靠上靠左、初始间距小，随后才展开；当前模块初始间距与目标相同。重新核对原生 `scheduleUpdate()` 非 scrolled-to-top 分支，正确 Y 为 `smallTransY - h/2 + expandTransY*(rowY + h/2 + bigTransY - smallTransY)`：T=0 所有行收拢到 `small-h/2`，T→1 才按各行 `rowY` 展开，越靠下行程越大。r38 的 `rowY - h/2*(1-T)` 少了 `T*rowY`，已纠正；横向仍是所有行相同的 `±width/4*(1-T)`，并修正 `showExpandEase` response 为 lerp(.3,.35)。实现：新增 `PanelRowMotionPort` 照搬 `afterFriction/smallTransY/bigTransY/translationY`；raw `expandHeight` 经 `ControlCenterExpandHandoff.expandHeight()` → `OverlayController.onExpansionChanged/onStretchHeightChanged` → `NotificationOverlayView.setRowExpandInputs` → `NotificationStackHostPort.setRowExpandInputs`；`TreeRow.setRowExpandTargets` 用 spring(0.9,.3) 平滑 small/big；`applyRowExpandState` 写完整 Y。新增 `PanelRowMotionPortTest`。构建 `group_r48_native_row_spread_build.log` 通过（testDebugUnitTest+assembleDebug），已安装重启（SystemUI PID 30800）；非触摸 expand/collapse 路径无 fatal，待用户触摸复验“初始收拢、逐行展开”。仍未接：低端 scale、summary/children、非顶层子行、镜像/锁屏等分支。
- [x] r49 去掉越界间距变化（2026-12-30）：用户要求先把越界拉伸造成的间距变化去掉。已撤回 r48 中 raw `expandHeight` 驱动的 `smallTransY/bigTransY` 及逐行目标弹簧（`ControlCenterExpandHandoff` raw getter 接入、`OverlayController.syncRowExpandInputs`、`NotificationOverlayView.setRowExpandInputs`、host 的 `setRowExpandInputs`、`TreeRow.setRowExpandTargets`、`panelRowExpandExtra` 及相关字段/复位）。保留出现收拢公式的阈值简化版 `Y = -h/2 + expandTransY*(rowY+h/2)`：T=1 时 Y=rowY，越界只保留外层面板 stretch 公共平移，不再改变行间距；初始收拢、逐行展开和关闭反向收拢仍有效。`PanelRowMotionPort` 收敛为该公式，测试覆盖 T=0/T=1/中间压缩/稳定无 stretch 项。构建 `group_r49_spread_only_remove_overscroll_spacing_build.log` 通过（testDebugUnitTest+assembleDebug），已安装重启（SystemUI PID 1730），命令路径无 fatal，待用户触摸复验。
- [x] r50–r53 初始左上收拢/缩放过弹修复（2026-12-30，用户已确认）：r49 后用户仍反馈初始间距偏大、缺少所有卡片从左上一同出现的效果、结束缩放太弹。临时开启原生 `debug.sysui.panel.anim` 并用用户触摸抓包（`work/group_r50_native_debug_touch.log`）定位：① 原生卡片实际 scale 是 `0.5+0.5*expandScale`（首帧≈0.511，alpha≈0.022），即0.5→1，模块从0开始导致行程/过冲翻倍；② 原生 `changeExpand.smallTransY` 在下拉阶段就开始弹簧跟随，appearance 时约 -47px 的公共偏移把整组卡片顶到左上；它不改变行间距，但模块在 appearance 清零丢失该效果；③ 可见属性 spring 使用归一化幅度与原生 minVisibleChange（transX .004、transY .001、alpha/scale .004），r50 已由像素幅度改为归一化。实现：`PanelRowMotionPort.cardScale()` 输出0.5+0.5T；恢复 raw expandHeight→公共 smallTransY 弹簧（仅公共项，`bigTransY` 的 index 项继续不接），appearance 重置不再清 small，直到完全收起才 `resetAllRowSmallOffsets()`；行公式 `Y=small*(1-T)-h/2+T*(rowY+h/2)`，T=1严格rowY，越界行间距不变。最终 r53 删除临时日志，构建 `group_r53_final_half_scale_prepull_small_build.log` 通过，已安装重启（SystemUI PID 21303），无 fatal；用户确认三项均改善并符合预期。仍未接：低端 scale、summary/children、非顶层子行、镜像/锁屏等。
- [x] 展开组收起控制中心时大玻璃卡残留修复（2026-12-29，待触摸复验）：用户报告在组展开状态收起控制中心时，组整体尺寸未减小、子通知消失并变成很大的玻璃卡片。日志（`work/group_collapse_bug_logcat2.txt`）显示收起时 `collapseGroupsForReopen()` 先 `groupExpansion.clearAll()`，监听器把 `expanded` 置 false 并 `updateGroupVisibility()/updateGroupBackground()`，此时组行仍是展开测量高度（`expanded=false busy=false glass=true bgVis=0 bgH=874 groupH=874`），下一趟 layout 才把背景/组高度缩到 `259`，导致面板退场开始的首帧出现一张旧高度的大玻璃卡。修复分三步：① `NotificationStackHostPort.collapseGroupsForReopen()` 在 `settleTransitionViews()` 与 `requestLayout()` 后新增 `settleLayoutImmediately()`（用当前宿主宽度同步 `measure` + `layout`），使组行、子容器与玻璃 SDF 高度在同一主线程消息内落定；② 对齐原生时机——`NotificationStackScrollLayout.setExpandedHeight()` 只在展开高度降到 `0` 时调用 `setIsExpanded(false)`，后者才 `collapseGroups()`；因此把 `NotificationOverlayView.animatePanelOut()` 内的 `resetStackForReopen()` 完全移除，不再绑定模块列表 220ms 退场结束；③ `OverlayController` 新增 `panelCollapseResetDone`，只在控制中心自己的 `onExpansionChanged(0)`（或 `onPanelVisibleChanged(false)` 兜底）调用 `NotificationOverlayView.onPanelFullyCollapsed()` → `resetStackForReopen()`；展开高度 >0 时重置标志，全程未降到 0 的反向拖回/重开不重置，组保持展开。构建 `group_r27_reopen_sync_layout_build.log`、`group_r28_deferred_collapse_build.log`、`group_r29_panel_bound_collapse_build.log` 均通过，最新 APK 已安装重启（SystemUI PID 10178）；命令收起日志确认顺序为 `panel appearance=false` → `stack reopen reset` → `panel collapsed reset: expansion=0.0 visible=true` → `panel visible=false`。实际组收起、完整重开及中途反向重开待用户复验。
- [x] r54 折叠组预览 Messaging 小头像消失时机修复（2026-12-30，待触摸复验）：用户指出普通展开态无头像、折叠预览有小头像，组展开时头像不随预览文字消失而原地停留后突然消失。反编译确认头像为 `HybridConversationNotificationView.mConversationIconView`；原生 `HybridNotificationViewInjectorImpl.transformTo` 仅对 title/text 做 `MiuiCrossFadeHelper.fadeOut`（210ms），不处理头像；`MiuiCrossFadeHelper$fadeOut$1` 在结束回调里执行 `NotificationContentView$2`，后者在 hiddenView 不是当前视图时调用 `setVisible(false)`，`HybridNotificationView.setVisible(false)` 将整个 Hybrid 预览（含头像）设为 INVISIBLE。模块此前只复制 210ms 文字淡出，缺少该结束动作，并保留整个 preview 到 550ms `settleTransition()` 才移除，所以头像额外停留约340ms。r54 在 `GroupPreviewMotionPort` 的淡出动画 `withEndAction` 中按方向检查后隐藏整个 Hybrid 根；反向淡入时先恢复 Hybrid 根可见，对应原生 selectLayout 显示新视图。构建 `work/group_r54_conversation_avatar_native_hide_build.log` 通过，APK 已安装重启（SystemUI PID 27238），无 fatal；待用户触摸复验组展开/收起（尤其 210ms 文字淡出结束时头像应随整个预览消失）与反向操作。
- [x] r56 预览小头像跟随透明度修复（2026-12-30，用户已确认）：用户更正原生结构——原生是把 Messaging 的预览内容（含小头像和预览文本）继承到子通知，再在子通知内处理头像消失，和模块不同；模块不复刻该结构。用户接受“让头像跟随预览透明度”或“不显示预览里的小头像”。r56 在 `GroupPreviewMotionPort` 中取 `mConversationIconView`，与 title/text 使用相同 210ms fadeOut/fadeIn：展开 1→0，收起/反转从当前 alpha 继续到 1，新预览从 0 淡入；保留 r54 的淡出结束隐藏整个 Hybrid 根。构建 `work/group_r56_preview_avatar_follow_fade_build.log` 通过，APK 安装重启（SystemUI PID 8791），无 fatal；用户已确认头像跟随预览透明度变化。注意这是模块结构上的视觉适配，不是原生“继承到子通知”结构的复刻。
- [x] r57 Messaging 卡片 app 图标改为普通圆角矩形样式（2026-12-30，待触摸复验）：用户反馈 Messaging 通知卡片 app 图标是 AOSP 样式。`NativeViewWrapperLite` 原仅在 `mediaTemplate` 分支调用 `applyMiuiAppIconLook()`/`forcePlatformAppIcon()`，Messaging 模板没有接入，保留 AOSP `NotificationRowIconView` 的圆形底、padding 和 48dp 尺寸。r57 把 `messagingTemplate || mediaTemplate` 一起接入 `forcePlatformAppIcon()` 和 `applyMiuiAppIconLook()`，复用 MIUI 普通 app_icon：38dp、背景/圆角清零、padding 0、start margin 15dp、START|CENTER_VERTICAL。构建 `work/group_r57_messaging_app_icon_style_build.log` 通过，APK 安装重启（SystemUI PID 10888），无 fatal；待用户复验图标是否已变为普通圆角矩形应用图标。
- [x] r58–r59 Messaging 折叠卡片图标垂直对齐（2026-12-30，用户已确认）：用户反馈 r57 后普通/折叠态图标偏上、展开模态正常。查 `notification_2025_template_collapsed_messaging.xml` 与 UI dump：折叠模板 `notification_headerless_view_row` 顶部给图标预留 16dp（44px），文字块从该内缩后开始；r57 清零 topMargin 并整行 CENTER_VERTICAL，使图标中心比文字块中心高约 23px。r58 保留 16dp，但 FrameLayout 的居中会把 topMargin 当作额外下移量，结果又偏低约 22px（UI dump [128,1043][231,1124]）。r59 只保留半段内缩（notification_2025_margin / 2），UI dump 实测折叠 Messaging 图标 [113,1019][218,1124]，标题 [270,1020][875,1072]、消息 [632,1072][1360,1124]，中心与文字块一致；展开态图标位于 NotificationHeaderView，不受该分支影响。构建 `work/group_r59_messaging_icon_center_fix_build.log` 通过，APK 安装重启（SystemUI PID 15129），无 FATAL；用户已确认折叠/普通态与展开模态图标位置均正常，Messaging 卡片 app 图标已为普通圆角矩形样式。
- [ ] r60 悬浮通知存在时下拉进入原生通知中心（2026-12-30，尝试修复后已撤回，问题仍在）：用户报告有悬浮通知时从状态栏其他位置或悬浮通知横幅下拉均进入原生通知中心。日志 `work/hun_repro_logcat.txt` 两次下拉均出现 `ControlCenterControllerImpl: isPanelEnabled ... disableWhenHeadsUpShowing: true`，随即进入 `NPVCInjector: handleMiuiTouch` 原生面板拖动，且无 MergeShade 面板事件。反编译确认原生 `ControlCenterControllerImpl.isPanelEnabled()` 在 `hasPinnedRows || expandingFromHeadsUpState` 时返回 false；状态栏路径 `ControlCenterEventHandlerImpl.handleExpandEvent` 据此返回 false 后回退 `notificationTouchHandler.handleExternalTouch`，HUN 横幅下拉则由 `HeadsUpTouchHelper.onInterceptTouchEvent` 直接调用 `NotificationPanelViewController.-$$Nest$mstartExpandMotion`，绕开控制中心。r60 新增 `HeadsUpPullGate` 与 `HeadsUpPullRouter`：仅在全状态栏控制中心开启且 `handleExpandEvent` 作用域内忽略 HUN 因子（其余原生条件保留）；识别 HUN 行上真正的竖直向下拖拽后抑制原生 `startExpandMotion`，回放 DOWN/MOVE 给 `ControlCenterEventHandlerImpl`，后续事件经 `NotificationPanelViewController$TouchHandler.onTouchEvent` 转发给控制中心并在 UP/CANCEL 调 `endMotion` 与 `setTrackingHeadsUp(...,false)`；点按/横滑/上滑保持原生。构建 `work/hun_pull_route_r60_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`（新增 `HeadsUpPullGateTest`）；APK 安装重启（SystemUI PID 1503），无 FATAL；启动日志确认四组 heads-up hook installed。待用户复验：悬浮通知时状态栏其他位置/横幅下拉应打开模块控制中心面板；点按与横滑 HUN 仍走原生。
  - 回退（2026-12-30）：用户复验 r60 后反馈“拉悬浮通知无反应；拉有悬浮通知时的状态栏会卡在有模糊没有任何元素的界面”。直接覆盖 `isPanelEnabled` 与抑制原生 `startExpandMotion` 破坏了 HUN 拖动/原生交互，按用户要求“先关掉这个 hook不管”。已完整撤回 r60（删除新增类/单测，移除 install 与 captureHandler 调用），恢复 r59 行为。回退构建 `work/hun_pull_route_r60_revert_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 5802），无 FATAL，启动日志无 `heads-up pull` hook。该问题保留未完成。
- [ ] r61 仅状态栏路径接管（2026-12-30，尝试后已撤回，问题仍在）：按用户“只接管状态栏的下滑，不更改悬浮通知本身的逻辑”要求，新增 `StatusBarHeadsUpGate`/`StatusBarHeadsUpRoute`，只在 `ControlCenterEventHandlerImpl.handleExpandEvent`（状态栏转发调用）作用域内允许 `ControlCenterControllerImpl.isPanelEnabled()` 忽略 HUN 因子；其余原生条件保留，仅全状态栏控制中心开启时生效。不 hook `HeadsUpTouchHelper`、原生 `startExpandMotion` 或 shade `TouchHandler`，HUN 横幅/点按/横滑保持原生。构建 `work/statusbar_hun_gate_r61_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`（新增 `StatusBarHeadsUpGateTest`）；APK 安装重启（SystemUI PID 9075），无 FATAL，启动日志确认两个状态栏 heads-up hook installed。待用户复验：悬浮通知时从状态栏其他位置下拉应打开模块面板；悬浮通知本身拖动/点按/横滑应保持原样。
  - 结果与回退（2026-12-30）：用户复验仍进入原生通知中心。第一次复验日志显示确实进入了 `handleExpandEvent` 作用域，但 `dagger.Lazy.get()` 为接口默认方法导致反射查找失败；补上接口查找后再次复验，原生 `isPanelEnabled ... disableWhenHeadsUpShowing: true` 仍出现，而模块作用域日志完全未出现，说明该次状态栏区域下滑未进入 `handleExpandEvent`，而是被 `NotificationShadeWindowView` 的 HUN/通知栏触摸路径处理（HUN 命中区在原生 `getChildAtPosition` 中全宽参与判定并覆盖状态栏区域）。因此仅放行 `handleExpandEvent` 内的 `isPanelEnabled` 无法覆盖用户实际触摸的状态栏区域；要继续只能同时按起点是否在状态栏范围接管 `NotificationShadeWindowView` 的拦截，而 HUN 命中区与状态栏重叠，不能既“完全不动 HUN 触摸”又接管整个状态栏。为避免不一致行为已完整撤回 r61，恢复 r59 行为。回退构建 `work/statusbar_hun_gate_r61_revert_build.log` 通过，APK 安装重启（SystemUI PID 12855），无 FATAL，启动日志无 `status-bar heads-up` hook。问题仍未修复。
- [ ] r62 状态栏区域优先（2026-12-30，尝试后撤回，实验停止）：用户接受“状态栏区域优先（含 HUN 与状态栏重叠顶部窄条）”后，新增 `StatusBarHeadsUpRoute`/`StatusBarHeadsUpGate`：状态栏高度内命中 HUN 行时在 `NotificationShadeWindowView.dispatchTouchEvent` 直接喂 `ControlCenterEventHandlerImpl.handleExpandEvent`，同时放行该调用内 `isPanelEnabled`。日志确认 `MiuiShadeTouchHandlerImpl.handleExternalTouch DOWN source=status_bar rawY≈16–27` 且原生 `isPanelEnabled ... disableWhenHeadsUpShowing: true` 拒绝；但还暴露了 `OverlayController` full-status-bar 配置在窗口未 attach 时为默认 false、以及运行时混淆导致 `dagger.Lazy.get()` 反射不可用的问题。用户质疑“思路是不是不对”后停止，完整撤回（删除新增类/单测，移除 install 调用），恢复 r59 行为。回退构建 `work/statusbar_hun_priority_r62_revert_build.log` 通过，APK 安装重启（SystemUI PID 26616），无 FATAL，启动日志无 `status-bar heads-up` hook。问题仍未修复。
- [x] r63 复刻控制中心展开入口修复（2026-12-30，用户已确认）：新增 `StatusBarControlCenterEntry`，只 hook `MiuiShadeTouchHandlerImpl.handleExternalTouch`；当 `source=="status_bar"`、模块 full-status-bar 配置开启、设备解锁且屏幕交互时，把整段状态栏手势直接转发给插件内容 `ControlCenterContent.handleExpandTouchEvent(MotionEvent)`（即原生 `ControlCenterWindowViewImpl.handleExpandTouchEvent` 使用的同一展开入口，避免 `handleExpandEvent`/`isPanelEnabled` 的 HUN 门控）。配置按需 `ConfigBridge.fetch` 懒加载；不 hook 任何 HUN 类/`startExpandMotion`/shade TouchHandler，HUN 卡片主体点按/横滑/下拉保持原生。新增 `StatusBarControlCenterEntryTest` 覆盖政策条件。构建 `work/statusbar_cc_entry_r63_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 30368），无 FATAL。日志出现 `status-bar control-center entry hooks installed`、`direct expand touch event`；用户实测悬浮通知时状态栏下拉后日志 `panel visible=true` / `panel appearance=true`，并确认“状态栏下拉打开模块面板，HUN 主体正常”。该问题修复完成。
- [x] r64–r65 控制中心打开后 HUN 未收起修复（2026-12-30，用户已确认）：用户反馈 r63 后模块面板能打开但悬浮通知仍停留在顶部。原因是直接调用插件展开入口绕过了原生 HUN 流程，没有调用 `HeadsUpManager.unpinAll()`。r64 在状态栏 touch handler 上取 `notificationTouchHandler.headsUpManager`，在第一次向下拖动超过 touch slop 时调用 `unpinAll()`（点按状态栏不触发）；但 r64 在接口类上反射 `unpinAll()` 找不到、静默未执行。r65 改为拿到实际 manager 后按运行时类 `HeadsUpManagerImpl` 查找并调用。构建 `work/statusbar_cc_entry_r65_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 994），无 FATAL。日志顺序 `direct expand touch event` → `unpin heads-up on downward pull` → `panel visible=true` → `panel appearance=true`；用户确认“面板打开且 HUN 收起”。修复完成。
- [x] r66 移除失效边距检测与自定义（2026-12-30）：当前通知层左缘直接读取原生 `main_panel` 实际右边距，标题/列表顶部偏移固定为 0；设置页“左边距 / 上边距 / 列表顶部缩进”、边距锁定、自动/手动检测与 `right_margin_* / top_margin_* / list_top_inset_* / detect_requested / margin_*_at` 配置及回写协议均已失效。已从 App 设置页与引导页、`ConfigStore`（加载/导入清理旧键，配置版本 5）、`ConfigProvider` / `ConfigBridge`、`OverlayController`（检测轮询/测量/回写及调试状态）与 `NotificationOverlayView`（未使用的偏移字段与测量 getter/setter）中删除；保留原生 `main_panel` 动态定位与 `leftEdgeExtension`。构建 `work/remove_margin_detection_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 27792），无 FATAL；App 打开后设置页无边距输入/检测文案，配置确认为 `version: 5` 且旧边距字段已清理。
- [x] r68 移除失效的设置项与重新运行引导入口（2026-12-30）：`show_group_header_always` 在当前列表层已无读取方；`show_app_name_on_long_press` 依赖旧自绘行的 `rowTitleViews`，新原生模态副本不会填充该表，开启后实际不会追加 APP 名；主设置页“重新运行引导”入口按要求移除。已删除设置页两个开关、“引导/重新运行引导”整块与 `makeReplySendButton`，删除 `ConfigStore` 两个键及默认/读取、`ConfigProvider` 两个写入分支、`OverlayController` 字段/读取/传递、`NotificationOverlayView` 两个字段/setter/`appendManageAppSuffix` 与 `rowTitleViews`；两个旧键加入 `OBSOLETE_KEYS`，配置版本升至 6。首次安装仍保留“权限检测 → 主设置页”的首次流程，但不再提供重新运行入口。构建 `work/remove_dead_settings_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 9811），无 FATAL；重启 App 后顶部无障碍树确认“交互与外观”、头像方式、整个状态栏开关仍在，三个已删文案为 0 个；配置确认 `version: 6` 且两个旧键已清除。
- [x] r69 更新发布版本号（2026-12-30）：`app/build.gradle` 改为 `versionName = 2.0.0`、`versionCode = 26123001`，`app/README.md` 同步版本，`CHANGELOG.md` 新增 2026-12-30 的 2.0.0 更新条目及版本行。构建 `work/version_2_0_0_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`；APK badging 确认 `2.0.0 / 26123001`，安装后设备确认同版本，SystemUI 重启 PID 13778，无 FATAL。

# MergeShade 动画与触摸迁移计划

日期：2026-12-24
权威输入：
- `AGENTS.md`（每轮开始先读）
- `C:\Users\31864\Downloads\MergeShade_Migration_Notes.md`
- `NOTIFICATION_LIST_MIGRATION.md`（每轮结束补日志；本轮及之后的进度都写这里）
- `F:\Desktop\动画列表.txt`
- 旧线路物理动画经验：`C:\Users\31864\Documents\deepseek-harness\default-workspace\list_layer_rewrite_tasks.md`、`after_release_segments\seg_06.md`、`seg_09.md` 等（Folme `SpringOperator.updateValues` 数学、`MiuixSpringEase`、`RowTouch`、slice 的 `swipeSnapBack`）。

## 当前状态（作为本计划起点）

已验证：
- 实验通知列表、普通原生模板卡、折叠组和展开子行的玻璃材质已接入并用用户测试确认；展开态不再给整个组 surface 加玻璃，只有折叠态组 surface 有玻璃；legacy 回复卡包了原生背景克隆，用户确认有玻璃。
- 普通 MIUI 组的静态纵向几何已按原生 `NotificationChildrenContainer.updateState` / `getIntrinsicHeightAosp` 公式接入：
  - 折叠态子行起点有 `getGroupHeaderHeight()` 折叠返回值 13dp inset；组 intrinsicHeight 不加该值（top inset 消耗底部留白），上下各约 36px，用户确认居中。
  - 展开态 header 的 top16dp padding 位于 header 上方；header 到首个子通知的距离用户对照真正原生截图确认正常。
  - 收起时 header 在 fade 期间保持 top inset，用户确认淡出稳定、不再跳位。
- 当前 `experimental_stack=true`；截至本计划编写时 SystemUI PID 21680。

仍然存在：
- 列表、行、容器仍是自建 host/port，不是原生 `NotificationStackScrollLayout` / 独立 `ExpandableNotificationRow` / 真正 `NotificationChildrenContainer`；P4 原生 Row 探针此前已封存，暂不重开。
- P1 的组容器只剩普通 MIUI 稳定分支完成；低优先级、bundle、overflow、逐项动画 fraction、divider alpha、完整 clip、手势展开、组内增删、中断反向等未完成。
- P2 的 `StackScrollAlgorithmPort` / state 只是稳定场景简化版，缺完整 ViewState / AmbientState 的 scale/Z/alpha/clip/位置目标来源。
- P3 仍是 `StackStateAnimatorPort` 单个 `ValueAnimator` 的全局 fraction + 统一插值；`AnimationFilterPort` 只有 6 个布尔，`AnimationPropertiesPort` 只有 max duration/OR filter，delay 恒 0，没有逐属性/逐 view 时长、取消重入、事件来源（增删重排）、速度保持。
- 内容变换仍是本地 alpha 切换；旧线路的 TransformState 经验未接入新 host。
- 实验 host 还没有拖拽 fraction / 手势速度输入；旧线路 RowTouch/swipeSnapBack 不能直接作用在它上面。
- 材质方面未验证：非 GLASS clear、通知移除/detach 后清理、快速滚动/半退出中的 reapply；用户已说不做主题切换。
- 媒体沿用独立模块；锁屏/AOD/heads-up 暂不在本轮范围。

## 既有可复用资产（不要重写）

- `MiuixSpringEase`：已按 Folme `SpringOperator.updateValues` 的解析传播数学移植（w0/c/wd、首帧双更新、平衡阈值、按幅度算真实时长）；已有 `groupAlpha` / `groupTranslation` / `groupScale` / `groupExpand` / `groupCollapse` per-index 公式。**不缺少弹簧数学本体。**
- 旧线路的 `RowTouch`、`VelocityTracker` 稳定屏幕坐标经验、`swipeSnapBack`、`TransformState` / `ViewTransformationHelper` 经验。
- 新 host 的 `ExpandableViewStatePort`、`StackViewStatePort`、`StackAmbientStatePort`、`StackScrollAlgorithmPort`、`StackStateAnimatorPort`、`NotificationChildrenContainerPort`。
- 现有构建/安装/日志/用户测试工作流。

## 决策：先触摸产生的共享状态，再做动画消费；先做一条垂直切片

原生顺序是：

```text
触摸/手势
  → 写入交互状态（userLocked、拖动 fraction、velocity、目标 expanded/height）
  → updateState 得到目标 ViewState
  → 松手后从当前值/当前速度过渡到目标
```

因此不先铺满全部动画，也不先做全部触摸。先把共享状态、属性所有权和有状态物理驱动做好，再打通一条“组展开/收起”的垂直切片，最后推广到增删/重排、滑动删除、内容展开等。

`StackStateAnimatorPort` 现在的全局 fraction 模型只能作为临时占位，不能继续在这里堆特例；`MiuixSpringEase` 是 0→1 Interpolator，没有 current value/velocity，不能直接承担中断重定向。需要围绕它加有状态 runner，而不是改坏旧线路公式。

## 分阶段计划

### 第 0 阶段：基线确认（每轮开始）
1. 读 `AGENTS.md`。
2. 读本计划、`NOTIFICATION_LIST_MIGRATION.md` 最近记录、`MergeShade_Migration_Notes.md` 中动画/触摸相关部分。
3. 查设备状态（无线 ADB、SystemUI PID、`experimental_stack`），不自行模拟触摸。
4. 把本轮改动/验证写回 `NOTIFICATION_LIST_MIGRATION.md`（文档轮次接续，下一轮写第53轮）。

### 第 1 阶段：共享交互状态与属性所有权
目标：定义触摸和动画都读写的唯一状态，禁止两边同时直接改同一属性。
- 为一条通知/组维护：目标值、当前显示值、每属性 velocity（至少 y、height、scale、alpha；手势扩展时 expanded fraction）。
- 明确控制权：`userLocked` / `dragging` / `settling` / `idle`；DOWN 取消正在进行的属性动画并记录当前值；UP 依距离/速度决定继续或反向；新事件可 retarget。
- 接入 state target 计算（`updateState` 的模型）而不是直接在触摸回调里 set view 属性。
- 交付：状态契约、必要的 port 字段/方法；不改变当前视觉；无 crash。

### 第 2 阶段：有状态逐属性物理驱动
目标：复用 Folme 数学，补出能接收初速度和改目标的属性 runner。
- 每属性独立 current/target/velocity、阻尼/响应、独立 duration 与结束坐标；支持中途重定向保留当前速度。
- 优先复用 `MiuixSpringEase` 的解析传播公式；可新建 runner，不把旧线路 `MiuixSpringEase` 的函数删掉。
- 先替换/包住 `StackStateAnimatorPort` 对 y/scale/alpha/height 的全局 fraction 路径（至少为切片涉及的属性）。
- 至少支持：DOWN 打断、SetTarget 改目标、velocity 续接、cancel/完成回调。
- 验收：用户拖动松手/动画中再次操作时没有跳值或停住；帧内值单调/不回退错误（除非弹簧过冲）。

### 第 3 阶段：垂直切片——组展开/收起
这是下一项优先实现。
- 先用原生源码确认实际手势入口：组头/折叠预览的点击或拖拽展开分支（不要自行发明手势）。从折叠→展开→松手→中途反向→收起的完整闭环。
- DOWN：取消属性动画、锁定展开属性；MOVE：按 native `GroupExpansionFraction`/userLocked 等语义更新 fraction，子行高度、alpha、translation、scale 由目标状态计算；UP：按 distance/velocity 决定 settle 或 revert，速度交给 runner。
- 复用已有 `MiuixSpringEase.groupAlpha/groupTranslation/groupScale/groupExpand/groupCollapse` 的 per-index 参数；不要另调一套自定义弹簧。
- 展开态 header top inset、折叠态居中、header fade 等已经通过的行为必须保持。
- 验收（需用户 `ask_user_question` 暂停目标流）：
  - 展开/收起最终位置、子行数量、标题栏都正确；
  - 拖动跟手，松手自然完成/回弹；
  - 展开途中反向能从中途值和速度连续衔接；
  - 反复开关、动画中按回不崩、不残留；
  - 不修改原通知中心。
- 这一步通过前，不扩大做全量动画列表。

### 第 4 阶段：事件调度与完整目标值
切片通过后，补动画列表里的其他 S 项：
1. 原生事件来源：从通知树增删/重排/更新差分产生 add/remove/reorder/update 事件（当前只有手动组展开/收起）。
2. 补全 `AnimationFilter`：逐属性 tag/target 判定、各属性时长、逐 view delay；替换 `AnimationPropertiesPort` 的 duration取最大+delay0。
3. 补全 ViewState/AmbientState 的目标值：滚动堆叠的 scale/Z、clip、位置等，不再只用 y/gap/height。
4. 增删/重排的逐项延迟、连续到达的重定向，再做来回插入/移除/组↔单条转换/一键清除。
5. 之后是滑动删除、列表惯性滚动/边界回弹（先有 gesture→velocity 桥）。

### 第 5 阶段：内容变换及其他 A/B 项
- 单条通知展开：接入原生 `TransformableView`/`TransformState`/wrapper 内容选择与 icon/title/body/background 变换；旧线路 TransformState 经验可搬。
- 实时更新、面板进入退出、按压/长按、管理态小窗等按 `动画列表.txt` 优先级继续；媒体继续独立。
- P4 原生 Row 仅在明确需要原生结构和生命周期时才重开；不能为了动画细节回到频繁探针重启。

## 每个交付的验收与记录

- 每次改动：Gradle `:app:assembleDebug` → adb install → 告知用户测试入口；只有用户测试/观察确认后才记为通过。
- 每轮结束：在 `NOTIFICATION_LIST_MIGRATION.md` 追加“第 N 轮”记录，区分：
  - 原生已搬（类/字段/分支/证据）
  - 只借参数或视觉近似
  - 未迁移/未验证
- 用户要做的触摸、滑动、长按、拖动、录屏测试一律用户操作，用 `ask_user_question` 暂停目标自动流；不自行模拟。
- LSPosed SafeMode：直接重启，重启后喊用户解锁平板；无线 ADB 重启后须等用户重新配对。只用工程 adb。
- 不提交、不发布、不改版本号。

## 下一轮立即动作（第53轮）

1. 重读 AGENTS、本计划、`NOTIFICATION_LIST_MIGRATION.md` 第51–52轮，确认 `MiuixSpringEase` 和旧线路经验。
2. 检查 `StackStateAnimatorPort` / `ExpandableViewStatePort` / `NotificationChildrenContainerPort` / 现有触摸入口，列出需要新增的共享交互状态字段和方法（先做到可编译的接口层）。
3. 开始第1阶段：共享交互状态 + 属性所有权；随后第2阶段 runner，优先服务第3阶段 group slice。
4. 安装后需用户操作验证的部分，用 ask 暂停，不自行触摸。

## 目标描述（DSH goal 用，只作记录）

继续跟进 `C:\Users\31864\Downloads\MergeShade_Migration_Notes.md`、`F:\Desktop\Android\controlcenter project\MergeShade\NOTIFICATION_LIST_MIGRATION.md` 和 `F:\Desktop\Android\controlcenter project\MergeShade\ANIMATION_TOUCH_MIGRATION_PLAN.md`；每轮开始先读 AGENTS.md，每轮结束补充迁移 md；按本计划优先建立共享交互状态与有状态逐属性物理驱动，打通组展开/收起/中断反向切片；需要用户测试/观察/操作时用 ask_user_question 暂停自动流；无线 ADB 重启后等用户重新配对，进 SafeMode 直接重启并喊用户解锁。

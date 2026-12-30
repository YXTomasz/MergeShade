# MergeShade 长期 TODO：通知面板动画、越界与宽度

更新：2026-12-30  
状态：T2 越界拉伸已确认；T1 列表跟随已实现并随 r53 最终版确认；L1–L6 的 V1 视觉版逐行动画已实现至 r53 并获触摸确认；L7（V2/V3）与 T3 未开始  
关联：[NSSL_TOUCH_REPLICATION_PLAN.md](NSSL_TOUCH_REPLICATION_PLAN.md)、[AGENTS.md](AGENTS.md)

> **当前执行任务**：T1、T2 与 L1–L7 的详细内容已集中到
> [PANEL_EXPAND_ANIMATION_TASK.md](PANEL_EXPAND_ANIMATION_TASK.md)。本文件保留长期
> 来源记录；本次实现状态以该任务文档为准。2026-12-29 新确认：控制中心窗口直接
> 公开 `ControlCenterExpandController.getStretchHeight()`（返回
> `SpreadRowsAnimator.getExpandValues()[0]`），并每帧调用
> `notifyStretchHeightChanged(float)`；应先迁移这个原生值，而不是先自造弹簧。
>
> 2026-12-30 状态同步：T1、T2 已实现并获触摸确认；当前置顶需求只剩 T3（自定义
> 横屏/竖屏通知宽度）未开始。逐行动画已按 V1 视觉版实现至 r53 并确认，V2/V3
> （L7）未开始，详见任务文档第 6 节进度表。

## 0. 置顶 TODO（2026-12-26 新增，优先于下方 L1–L7）

以下三项是用户新增的近期需求。**2026-12-30 状态**：T1、T2 已实现并获触摸确认；
**只有 T3 尚未开始**。原来的逐行出现/消失动画路线从第 1 节“背景”继续保留，其中
V1 视觉版已实现至 r53 并确认（见任务文档），V2/V3 未开始；开工前先按下面列出的
反编译/代码入口核对，不把“可能办法”当成已确认的原生结构。

### T1：通知列表整体展开动画跟随大时钟文字的 Y 轴

> 状态（2026-12-30）：已实现（r30–r34：`listFollowLayer` + `followDeltaY`），后续触摸迭代未再报告跟随问题，最终随 r53 逐行动画一并确认。

**需求**

- 通知列表的整体展开/收起动画在播放自身 scale/alpha 的同时，整层 Y 跟随时钟文字的
  展开进度移动，保持与时钟文字可见中心的相对 Y（和现在右侧“通知个数/录制/历史/
  全部清除”按钮一样）。

**当前代码事实**

- `NotificationOverlayView.applyHeaderClockExpansion()` 已计算
  `titleCenterY = target[1] + titleTextCenterOffsetY()` 和
  `deltaY = (headerClockStatusBarY - titleCenterY) * (1 - progress)`；
  目前只有 `setHeaderActionTranslationY(deltaY)` 把它加在右侧控制项上。
- 列表层 `listLayer` 当前只有 0.84↔1 的 scale 与 alpha（`animatePanelIn()` /
  `animatePanelOut()` / `setPanelExpansionFromNative()` 仍会写
  `listLayer.translationY = 0`），所以它的 Y 不跟随时钟进度。
- `applyListAppearancePivot()` 把 `listLayer` 的 pivot 固定在列表左上角
  （`x=0, y=scrollView.getPaddingTop()`）；不能把列表的普通 translationY 当成
  “只给展开动画加的位移”直接覆盖，因为现有阈值/原生进度路径会重复清零。

**可能的实现办法**

1. **推荐：新增一个只负责随时钟移动的外层 `listFollowLayer`**
   - 结构变为 `root → listFollowLayer → listLayer → scrollView`；
     `listFollowLayer` 全屏、透明、不参与触摸处理，内层 `listLayer` 继续负责现有
     scale/alpha/pivot。
   - `applyHeaderClockExpansion()` 把同一个 `deltaY` 写给 `listFollowLayer.translationY`；
     内层的 `animatePanelIn/Out`、`setPanelExpansionFromNative` 不改，因此不会和其
     `translationY=0` 的复位打架。整体移动不改 pivot，不缩放文字。
   - 需核对 wrapper 加入后触摸分发、`scrollView` 的坐标、顶部裁剪判断
     `refreshTopClipRequest()`、标题栏前景层 `headerLayer` 的层级均不改变；在
     `resetHiddenState()` 中把 follow Y 清零，避免关闭后残留。
   - 建议把时钟当前 `deltaY` 存成一个字段，供按钮组和列表 follow 层共用，避免两处
     公式或进度值漂移。
2. **备选：直接复用 `listLayer.translationY`，把自身位移和 delta 合成一个值**
   - 必须同步改 `resetListAppearanceHidden()`、`setPanelExpansionFromNative()`、
     `animatePanelIn()` 等所有写入点，计算 `ownTranslationY + deltaY`；
     风险高（漏一处就会被清零），且和 scale pivot 叠在同一 View 上，不推荐作为首选。

**验收重点**

- 慢速从状态栏下拉，到 appearance 阈值列表开始出现后，列表顶/中心相对时钟中心的
  Y 差应与完全展开态保持相同，而不是只在最终停住。
- 中途反向拖动、松手收起时跟随连续；进度 0 时重置完整，重新打开不残留偏移。
- 不改变列表自身 scale/alpha 的曲线、锚点和横向动画；实际触摸由用户验收。

### T2：下拉展开控制中心时的越界拉伸和回弹

> 状态（2026-12-30）：已实现并触摸确认（2026-12-29）：用户确认拉伸方向/幅度/回弹正常，列表内部越界不冲突。

**需求**

- 下拉展开控制中心时，在展开末端继续下拉应有越界拉伸；松手后回弹，而不是被
  `progress=1` 硬钳住。

**当前代码事实**

- 大时钟 `setHeaderClockExpansion()` 对 progress 做 `[0,1]` 钳制；当前 host 没有
  控制中心整体的“过展开 stretch”状态。
- 已有 `BounceScrollView` 的 top overscroll 只属于**已展开的通知列表滚动**；
  `syncHeaderWithTopOverscroll()` 随 `listContainer.translationY` 移动 header，
  不是控制中心拖动展开阶段的整体 stretch。不能把两者混用，否则会出现双重弹簧。
- 已反编译到原生相关结构：
  `work/smali_sysui2/com/android/systemui/shade/NotificationPanelStretchAnimator.smali`
  ——有 `stretch` StateFlow、`friction=2000`，`STRETCH_EASE` 为 spring(0.9, 0.3)、
  `RELEASE_EASE` 为 spring(0.7, 0.4)；`NotificationPanelExpandController` 调用
  `updateStretch(expandHeight, expandThresh, ..., ...)` 并将 `stretchHeightState`
  传给 `ControlCenterExpandControllerDelegate` / `MiuiQSController` 的 qsTranslation。
  还需继续反编译确认 `stretch` 的实际单位、输入公式与它最终驱动的具体 View 属性。

**可能的实现办法**

1. **首选：读取原生 stretch 状态，不自己重写物理**
   - 用 Xposed 从原生 `NotificationPanelExpandController` 的 `stretchHeightState`
     （或 `PanelExpandControllerExt.getStretchHeight*` 可取得的值）读取每一帧的
     stretch，按相同帧调用 host 的 follow/stretch 应用函数；
   - 如果原生右侧控制中心已经消费同一 stretch，则只让左侧 host 内容镜像它，
     不另设阈值、不另起弹簧；释放时由原生 `RELEASE_EASE` 驱动，host 只跟随。
   - 先在原生日志/`dumpsys` 里核对 `stretch` 是否是 px、作用于 translation 还是
     scale/布局，再选取 host 的“整体容器”进行变换（应先改外层，不能逐行处理）。
2. **保底但近似：本地从 expandHeight 超出 expandThresh 的量构造 stretch**
   - 只在确认无法取得原生状态时考虑；复用 `NotificationPanelStretchAnimator` 的
     参数（friction=2000、0.9/0.3、0.7/0.4），明确标记为视觉近似。
   - 需要在 `onExpansionChanged` 之外拿到未钳制的 `expandHeight` / 速度，且要处理
     低端动画、反向拖动、取消和松手；不能简单给 `progress=1` 加固定额外位移。
3. **渲染落点候选**
   - 与 T1 类似，优先放在列表+header 的公共外层包装器，整体移动/拉伸；避免改变
     `listLayer` 的现有 scale/alpha 所有权，也避免与 `BounceScrollView` 的
     `listContainer.translationY` / `header.translationY` 相互覆盖；
   - 若原生 stretch 实际只作用于右侧 QS 内容，需先和用户确认“整体”是否需要标题栏
     与大时钟一起拉伸，再确定是否对公共外层应用。

**验收重点**

- 从关闭状态下拉并超过展开末端后继续拖：有连续 stretch，不是到 1 直接停；
  松手回弹到最终展开态，不累计偏移。
- 拖动中途反向、跨 appearance 阈值、完全展开后再拉动列表时，不应两套越界同时触发。
- 右侧原生控制中心保持正常、左右不脱节；实际触摸由用户验收。

### T3：自定义横屏/竖屏通知宽度，顶部按钮跟随列表右边缘

> 状态（2026-12-30）：未开始。代码中没有横/竖屏通知宽度配置、设置项或布局分支，`buildLayoutParams()` 仍是自动公式。

**需求**

- 横屏、竖屏分别可调通知列表宽度；调整后顶部通知个数/录制/历史/全部清除的位置
  跟随列表右侧边缘移动，而不是固定在旧位置。

**当前代码事实**

- `OverlayController.buildLayoutParams()` 当前自动计算宽度：
  `panelLeft = w - margin - fixedPanelWidth`；
  `available = max(220dp, panelLeft - margin*2)`；
  `contentWidth = min(available, 520dp)`；
  `leftExtension = max(0, margin - 2dp)`；
  `lp.width = contentWidth + leftExtension`，`leftMargin = 0`。
- `NotificationOverlayView.setLeftEdgeExtension()` 用
  `root.setPadding(2dp + leftExtension, 0, 2dp, 0)` 把 overflow 的左侧 padding
  抵回；宽度调整必须保住“左边固定、右边界移动”的坐标系。
- 顶部标题在独立 `headerLayer` 上：`headerLayerParams()` /
  `updateHeaderLayerLayout()` 以 overlay 的 `lp.width`、相同左 padding 同步宽度；
  `header` 内用 spacer 把右侧控制组推到最右，所以只要重算 overlay 宽并更新
  headerLayer，顶部按钮会跟到新的列表右边缘。
- `loadConfigAtStartup()` 只在 SystemUI 第一次附加窗口读一次配置；当前宽度没有
  独立配置项，也没有自动在旋转时读新值。

**可能的实现办法**

1. **配置**
   - 在 `ConfigStore` 增加 `notification_width_landscape` /
     `notification_width_portrait`（建议 dp 或明确的 px；缺省 `-1` 表示沿用当前自动
     公式），在 `loadConfigAtStartup()` 按横竖屏分别读到两个字段，并写日志。
   - 在 `MainActivity` 增加横屏/竖屏两个取值控件（滑块或数值输入）；保存走现有
     `ConfigBridge` / `ConfigProvider` 配置路径，文案标明单位与允许范围。
2. **宽度计算与边界**
   - `buildLayoutParams()` 中：若当前方向配置值 >= 0，则
     `contentWidth = clamp(配置宽度, 最小宽度, available)`；否则继续旧公式。保持
     `leftExtension` 与左边缘公式不变，只动 contentWidth / lp.width。
   - 最小宽度建议复用 220dp；最大宽度不让列表压到右侧原生控制中心（`available`），
     以防与右侧磁贴重叠。无效/越界配置自动 clamp 并打日志。
3. **应用方式**
   - 修改配置后重建 `buildLayoutParams()`，执行现有 `updateLayout()` 和
     `updateHeaderLayerLayout()`；旋转时由现有窗口 layout/尺寸监听重新计算，按方向
     切换使用不同字段。
   - 若沿用当前“启动时固定”配置模型，保存后按边距路径提示重启 SystemUI；若做即时
     生效，需复用现有配置广播刷新路径重新读字段 + `updateLayout()`，避免只改字段
     不刷新布局。
4. **顶部按钮**
   - 重点验证 headerLayer 宽度/padding 同步时右侧控制组真的是极右对齐；不要直接
     移动单个按钮。修改 `headerLayerParams` 宽度或遗漏 `updateHeaderLayerLayout`
     都会导致旧坐标残留。

**验收重点**

- 横屏、竖屏分别保存不同宽度并重启/旋转后保持；不会超出右边界或压到控制中心。
- 列表左边界不动、右边界按配置移动；顶部四个控制项随右边缘移动并保持原右侧内边距。
- 小宽度、大宽度非法值会被合理 clamp；宽度变化后通知文本、图标、滚动和点击区域不
  裁切、不错位。实际调整和触摸由用户验收。

建议落地顺序：原为 **T1 → T3 → T2**。截至 2026-12-30，T1、T2 已完成并获触摸确认，
置顶需求中只剩 **T3**（主要是布局参数与配置项）；T3 完成后按需评估 L7（V2/V3）。

## 1. 背景

- 当前通知列表在控制中心跨过原生 appearance 阈值时，使用 `NotificationOverlayView.animatePanelIn()` /
  `animatePanelOut()` 播放**整个叠加层**的位移、缩放、透明度动画（300ms / 220ms）。
- 该动画的触发时机已经接回原生 `ControlCenterExpandController.notifyAppearanceChanged`，
  空区上滑收起的阈值动画已由用户验收通过。
- 但它只是整层外壳动画，并不等同于原生
  `MiuiNotificationPanelAnimControllerImpl.startPanelVisibleAnimation()` 的逐行、
  逐属性、错峰动画。本文件记录把后者按“视觉优先”路线逐步实现的长远计划。

> 本文件是分阶段落地路线，不是把“完整复刻原生结构”的目标改成仅做视觉。
> V1/V2 只属于视觉近似；只有按原生类、状态、调用顺序接入后，才能在文档中称为完整复刻。

## 2. 目标与范围

### 最终目标

在控制中心出现/消失阈值处，通知行按原生
`MiuiNotificationPanelAnimControllerImpl` 的选择范围、顺序、延迟、时长、ease 和属性
（alpha、scale、translationX/Y 等）逐行播放动画；反向、松手、列表重建时能从当前值
取消或重定向，不残留属性，不与现有 StackMotion 打架。

### V1 仅视觉范围（建议先做）

- 只处理**纵向控制中心跨过 appearance 阈值**时已存在顶层行的出现/消失；
- 沿用现有原生 appearance 触发时机，不新增阈值；
- 只实现可见性动画所需参数，不搬完整控制器、不实现跟手展开；
- 顶层单行优先；分组作为整体还是逐子行单独确认，未确认前不纳入承诺；
- 标题栏前景层、玻璃背景、顶部裁剪仍按当前实现保持不破，需单独核对视觉；
- 横向切往原生通知中心、滑动手势、NSSL 布局与触控逻辑均不改。

### V1 明确不做

- 完整 `MiuiNotificationPanelAnimControllerImpl` / `MiuiPanelAnimValueObjectImpl`
  源码级搬运；
- `startPanelExpandAnimation` 跟手展开/松手收尾；
- `startSlideNotificationAnimation` 滑向通知中心；
- 焦点通知、媒体、低端动画、特殊分组子行的全部原生分支；
- 原生 Folme 状态引擎的完整生命周期与硬件层管理。

## 3. 原生参考

反编译文件位于：

`work/smali_sysui2/com/android/systemui/shade/`

| 类 | 作用 |
| --- | --- |
| `MiuiNotificationPanelAnimControllerImpl` | 选出参与动画的行，调度可见性/展开/滑动动画，处理索引、延迟、计数和回调 |
| `MiuiPanelAnimValueObjectImpl` | 为每行维护独立动画状态与属性，包括可见、展开、滑动位移、ease、开始/更新/结束、取消 |
| `MiuiNotificationAnimLayerController` | 动画硬件层的申请、归属与释放 |
| `ExpandableViewInjector.animator` | 原生每行动画器的挂载位置；host 的 `TreeRow` 没有对应层，需要适配 |
| `AmbientState` / NSSL injector | 提供 `expandingVisibleFromHeadsUp`、`isScrolledToTop`、可见通知数、分组状态等条件 |

关键方法：

- `startPanelVisibleAnimation(...)`：出现/消失阈值动画；
- `startPanelExpandAnimation(...)`：跟手展开与收尾；
- `startSlideNotificationAnimation(...)`：滑向通知中心的位移；
- `MiuiPanelAnimValueObjectImpl.changeVisible(...)` /
  `changeExpand(...)` / `slideNotificationCenter(...)`；
- `createVisibleAppearConfig()` / `createVisibleHiddenConfig()`。

这些类仅主类与内部类就约有 30 万字节 smali，不能当作几个时长常量处理。

## 4. 难度判断

| 范围 | 难度 | 说明 |
| --- | --- | --- |
| V1：顶层普通行，阈值出现/消失，视觉优先 | 中 | 不需要完整状态机，但必须处理逐行参数、属性所有权、取消和复位 |
| V2：补分组、焦点、媒体、低端等特殊行 | 中高 | 选择范围和分支明显增多 |
| V3：跟手展开、松手收尾、滑动切页的逐行连续动画 | 高 | 主要是连续状态、速度、取消/重入和属性所有权，不是单纯复制参数 |

视觉简化版能降低的主要是原生控制器的分支和生命周期搬运；不能省掉：

1. 逐行动画参数必须从原生反编译取值，不能靠看效果猜；
2. 行级动画与 `StackMotionPort` 会同时写 alpha/translation/scale，必须确定所有权；
3. 反向、列表重建、行复用、ADD/REMOVE 时要从当前值处理，不能直接跳回终点；
4. 整层动画拆成逐行动画后，标题栏、背景和顶部裁剪需要重新衔接；
5. 在用户实际触摸验收之前，不得把视觉近似写成“原生逐行动画已恢复”。

## 5. TODO

- [x] **L1：确认 V1 边界**
  - 状态（2026-12-30）：已完成——按 V1 视觉范围落地：只处理纵向 appearance 阈值的顶层行（分组作为整体行），标题栏/玻璃背景/顶部裁剪沿用现有实现；横向 handoff、NSSL 布局与触控逻辑不改。
  - 确认是否只做顶层普通行；分组整体/逐子行是否纳入 V1。
  - 确认标题栏、背景仍沿用当前动画，还是 V1 暂时不动。
  - 完成条件：边界写入本文件，避免实现中扩大范围。

- [x] **L2：反编译取参**
  - 状态（2026-12-30）：已完成 V1 所需参数（r35–r53）：alpha/scale 的 `showScaleAlphaEase`/`hideExpandEase`、`expandTransX/Y`、公共 `smallTransY`、索引延迟与 spring 参数均取自反编译；`bigTransY` index 间距项按用户 r49 要求暂不接入；低端/summary/children 等分支未取。
  - 从 `startPanelVisibleAnimation` 确认参与行筛选、顺序、索引延迟、行数上限/提前结束条件。
  - 从 `createVisibleAppearConfig` / `createVisibleHiddenConfig` 和
    `changeVisible` 提取每行 alpha、scale、translationX/Y 的起止值、时长、ease、
    from/to 状态及中断行为。
  - 核对低端动画之外的默认路径；记录哪些条件在 host 中可取得、哪些暂以默认值处理。
  - 完成条件：形成“参数/条件来源 → host 可用状态”对照表，不以猜测补值。

- [ ] **L3：纯 JVM 时序模型**
  - 状态（2026-12-30）：部分——`PanelRowMotionPort`/`PanelRowMotionPortTest` 已覆盖展开几何、弹簧阈值与 `smallTransY` 行为；完整行排序/延迟/取消重算的独立时序 port 未做。
  - 把行排序、索引延迟、动画顺序、是否并发等纯逻辑做成可测试 port。
  - 用 JVM 测试覆盖：多行顺序/延迟、空列表、单行、重复触发、取消后重算。
  - 完成条件：全量 JVM 测试通过；视觉参数仍保持原生来源注释。

- [x] **L4：host 逐行动画执行器**
  - 状态（2026-12-30）：已完成 V1 视觉版（r35–r53）：`TreeRow` 逐行 alpha/scale/translation 动画，经多轮触摸迭代；不是完整 `MiuiPanelAnimValueObjectImpl`。
  - 为 `TreeRow`（以及该阶段纳入的视觉层）建立可启动、取消、重定向的逐行属性动画。
  - 只使用 V1 需要的属性；明确 alpha/scale/translation 的起始快照与最终复位。
  - 处理 `StackMotionPort` 写入冲突：动画期间逐行视觉层拥有对应属性，结束后交还。
  - 完成条件：单元测试 + 构建通过，代码中标明“视觉近似，不是完整
    `MiuiPanelAnimValueObjectImpl`”。

- [x] **L5：接回 appearance 阈值**
  - 状态（2026-12-30）：已完成（r35 接入，r50–r53 最终版）；整层 scale/alpha 已由逐行 appearance 接管。
  - 仅替换纵向 appearance 的整层入场/离场；保留横向 `touchExpandMirroring`
    路径、锁屏隐藏、管理态等已有逻辑。
  - 处理动画中再次跨阈值、松手前回调晚到、列表重建/行复用。
  - 确认不会与现有 ADD、VIEW_RESIZE、组展开、横划删除等动画互相覆盖。
  - 完成条件：安装重启后，由用户实际触摸确认触发时机和视觉。

- [x] **L6：V1 用户触摸验收**
  - 状态（2026-12-30）：V1 视觉版已通过——r37 确认裁剪消失/缩放正常，r52/r53 确认最终版三项改善；V2/V3 不在本次验收范围。
  - 用户从通知列表下方空区上滑，跨过阈值后松手；确认逐行动画出现，而非整层一起缩放。
  - 在动画未结束时反向拖动；确认取消/反向无残留、无跳帧。
  - 有普通单行、多个单行、分组时分别确认当前承诺范围。
  - 回归：正常下拉展开、滑到列表底部上滑、横向切页、锁屏/解锁、ADD/reflow。
  - 需要日志时先请用户开启触摸记录，重点核对 `PANEL_APPEARANCE`、`NSSL_EXPAND_*`、
    逐行动画 begin/cancel/end trace。
  - 完成条件：用户明确确认 V1 通过后，才能把状态改为“V1 已完成（视觉近似）”。

- [ ] **L7：后续扩展**
  - 状态（2026-12-30）：未开始。V2 特殊行分支与 V3 跟手展开/滑向通知中心均未搬。
  - V2：按反编译结果加入分组、焦点、媒体等特殊行，不与 V1 混在一个验收范围。
  - V3：如用户要求完整跟手，继续移植 `startPanelExpandAnimation` /
    `startSlideNotificationAnimation` 及连续状态；届时重新评估是否需要完整
    `MiuiPanelAnimValueObjectImpl` 与 Folme 状态层。
  - 若用户改为要求完整原生结构，停止把视觉近似继续扩展，转回按原生类逐项接入。

## 6. 属性与交互原则

- 触发点：只跟原生 `notifyAppearanceChanged` 阈值同步，不新建本地阈值或弹簧。
- 取消：新状态开始时取消旧动画，从当前显示值反向，不先跳到旧终点。
- 复位：动画完成必须恢复基准属性，避免整行长期保留缩放/位移；行复用和 detach 必须清理。
- 所有权：同帧只能有一个动画器写 alpha/translation/scale；逐行动画结束后交还
  `StackMotionPort` / `ExpandableViewStatePort`。
- 视觉外壳：标题栏是独立前景层，不自动继承列表行逐行属性；是否跟随需要明确实现与验收。
- 测试：构建可以自动化；实际触摸、滑动、跨阈值、反向与视觉观感一律交用户测试，
  不自行用 adb 或 CUA 模拟。

## 7. 当前状态记录

| 日期 | 状态 | 说明 |
| --- | --- | --- |
| 2026-12-26 | 已记录，未开工 | 本文档建立；V1 为建议起点，尚未实现逐行动画 |
| 2026-12-30 | V1 视觉版逐行动画已确认；r54–r59 修复组预览头像与 Messaging 图标 | T1/T2 与 L1–L6 的 V1 视觉版实现至 r53（原生参数驱动，非完整结构复刻）；r54–r59 完成组预览小头像跟随透明度、Messaging 卡片图标普通圆角矩形及折叠态垂直居中；T3 与 L7（V2/V3）未开始 |

后续每轮完成后在此追加：修改范围、原生依据、构建/JVM 测试、安装 PID、用户验收结论。

# MergeShade 展开动画任务：原生越界拉伸 → 基准跟随 → 逐行动画

更新：2026-12-30  
状态：第 1 步 T2、第 2 步 T1、第 3 步 V1 视觉版逐行动画均已实现并确认（至 r53）；r54–r59 为组预览头像与 Messaging 图标修复；T3 自定义横/竖屏通知宽度与 L7（V2/V3）未开始  
来源：[LongTermTodoPlan.md](LongTermTodoPlan.md) 的 T1、T2、L1–L7；本文件把与本次实现相关的详细记录集中到当前任务。  
关联：[NotificationOverlayView.java](app/src/main/java/com/yxtomasz/mergeshade/NotificationOverlayView.java)、[OverlayController.java](app/src/main/java/com/yxtomasz/mergeshade/OverlayController.java)、[ControlCenterExpandHandoff.java](app/src/main/java/com/yxtomasz/mergeshade/ControlCenterExpandHandoff.java)、[AGENTS.md](AGENTS.md)

## 1. 本次范围与顺序

用户确认的顺序：

1. **原生越界拉伸（T2）**：先读取原生 stretch 状态并镜像到模块，完成回弹/复位；
2. **列表基准跟随时间文本（T1）**：普通展开区间内，通知列表整层 Y 跟随大时钟文字；
3. **逐行展开动画（L1–L7）**：在基准与拉伸之后，按原生逐行 alpha/scale/translation/索引错峰接入。

这三步分开验收；不能把第 3 步的逐行动画混进第 1 步。当前代码改动只做第 1 步，并保留已有的展开/收起整层 scale/alpha 动画；第 2 步再评估替换整层动画。

**状态同步（2026-12-30）**：以上为原始分期记录。三步均已落地到 r53 并经用户触摸确认：T2 越界拉伸见第 1 步记录（用户确认“拉伸方向/幅度/回弹都正常，列表内部越界不冲突”）；T1 列表跟随见第 2 步记录（r30–r34，`listFollowLayer` 保留在 `NotificationOverlayView`）；第 3 步为 V1 视觉版逐行 appearance（r35–r53，经 r37、r50–r53 多轮触摸确认），由原生参数驱动，**不是**完整 `MiuiPanelAnimValueObjectImpl`/Folme 结构复刻。当前置顶项中只剩 T3（自定义横/竖屏通知宽度）未开始，L7（V2/V3）未开始。

## 2. 已确认的原生事实

### 2.1 当前模块的展开驱动

- 模块挂载在插件 `miui.systemui.controlcenter.windowview.ControlCenterWindowViewImpl` 窗口上；
- [MergeShadeModule.java](app/src/main/java/com/yxtomasz/mergeshade/MergeShadeModule.java) hook 了 `ControlCenterExpandController.notifyExpansionChanged(float)`，经 [OverlayController.onExpansionChanged](app/src/main/java/com/yxtomasz/mergeshade/OverlayController.java) 驱动头部时钟；
- [ControlCenterExpandHandoff.java](app/src/main/java/com/yxtomasz/mergeshade/ControlCenterExpandHandoff.java) 已绑定 `getExpandHeight()`、`getExpandThresh()`，但尚未读取 stretch。

### 2.2 原生 stretch 的两个来源（不能混用）

**控制中心窗口路径（当前窗口优先确认）**

- `miui.systemui.controlcenter.windowview.ControlCenterExpandController.getStretchHeight()` 返回 `SpreadRowsAnimator.getExpandValues()[0]`；
- `SpreadRowsAnimator.onFrameCallback(...)` 会调用 `notifyStretchHeightChanged(expandValues[0])`；
- `notifyStretchHeightChanged(float)` 对回调参数先做 `max(0, value)`；
- `CombinedHeaderExpandController.controlCenterCallback.onStretchHeightChanged(stretch)` 对 `controlCenterHeaderView.setTranslationY(stretch)`；
- 结论：这是当前控制中心窗口可以直接读取/ hook 的原生 stretch，单位为 px，对应整体头的位移。

**通知面板路径（通知 shade 独立窗口）**

- `NotificationPanelExpandController` 调用 `NotificationPanelStretchAnimator.updateStretch(expandHeight, expandThresh, ...)`；
- `stretch` 在 `expandHeight > expandThresh` 时按 `afterFrictionValue(...) * 0.6` 增长，否则为 0；
- `STRETCH_EASE = spring(0.9, 0.3)`，`RELEASE_EASE = spring(0.7, 0.4)`，`friction=2000`；
- 该路径与通知 shade 的 `NotificationPanelExpandController` 绑定，不等同于控制中心插件窗口的 `ControlCenterExpandController.getStretchHeight()`。

本次先做控制中心窗口路径；若日志证明当前左侧列表实际由通知 shade 路径驱动，再按该路径补迁移。

### 2.3 不能混淆的已有越界

[BounceScrollView.java](app/src/main/java/com/yxtomasz/mergeshade/BounceScrollView.java) 的 top/bottom overscroll 是**已展开列表内部滚动**的越界，走 `listContainer.translationY` 和 `syncHeaderWithTopOverscroll()`；它不是面板展开超过阈值的整体 stretch。两套值不能同时累加到同一位移。

## 3. 第 1 步：原生越界拉伸（当前实现）

### 实现选择

- 优先读取原生状态，不本地重写 stretch 物理：
  - 在模块原有 `ControlCenterExpandController` hook 处新增 `notifyStretchHeightChanged(float)` hook；
  - hook 参数按原生语义 clamp 为 `>= 0` 后通知 `OverlayController`；
  - `OverlayController` 传给 `NotificationOverlayView` 的外层整体 translationY；
  - 同时保留 `getStretchHeight()` 作为展开回调上的补齐/状态核对来源。
- 外层整体位移而不是逐行：与原生头部 stretch 对齐，也避免和列表行自身的 `StackMotionPort` 争夺 translationY。
- 当前 `listLayer` 的 0.84↔1 scale/alpha 暂不删除；它属于第 2 步基准替换范围。

### 约束

- stretch 只能加在整体容器外层；不能写入 `BounceScrollView.listContainer.translationY` 或行 `ViewState`；
- 面板出现态关闭、可见性关闭、窗口分离、resetHiddenState 时清零，避免下次打开残留；
- 头部前景层继续通过 `syncHeaderLayerState()` 继承外层 translationY；
- 横向 `touchExpandMirroring` 路径不新增第二套弹簧；
- 用户触摸测试前不以日志/截图代替视觉确认。

### 验收

- 从关闭状态拉下并超过展开阈值后继续拖：有连续 stretch，松手回弹，不累计偏移；
- 拖到阈值前 stretch 为 0；越过阈值才出现；
- 拖动中反向、取消、松手、收起、重开无 translationY 残留；
- 与列表内部顶部越界不同时触发；
- `:app:testDebugUnitTest :app:assembleDebug` 通过，安装重启后由用户触摸验收。

## 4. 第 2 步：列表基准跟随大时钟（T1）

- 需求：通知列表整层 Y 跟随时钟文字可见中心的展开进度移动，保持现有相对 Y；
- 现有代码事实：`applyHeaderClockExpansion()` 已算 `deltaY = (headerClockStatusBarY - titleCenterY) * (1 - progress)`，目前只给右侧控制项；`listLayer` 只有 scale/alpha，`translationY` 会被 `normalizeOuterAppearance()`/`setPanelExpansionFromNative()` 等写成 0；
- 长期 TODO 的方案：增加独立 `listFollowLayer` 或等效外层，只承担跟随位移，避免覆盖 `listLayer` 自身 scale/alpha；第 1 步的 stretch 也应接入同一外层并相加；
- 风险：触摸分发、滚动坐标、顶部裁剪、header 前景层层级、横屏/竖屏、管理态/模态；
- 验收：慢速下拉、反向、松手收起连续；进度 0 完整复位；不改变既有横向 handoff。

**状态（2026-12-30）**：已实现（r30–r34），`listFollowLayer`（`root → listFollowLayer → listLayer → scrollView`）保留在 `NotificationOverlayView`；后续触摸迭代未再报告跟随问题，最终随 r53 逐行动画一并确认。

## 5. 第 3 步：逐行动画（L1–L7 摘要）

- 原生入口：`MiuiNotificationPanelAnimControllerImpl.startPanelVisibleAnimation(...)`（阈值出现/消失）与 `startPanelExpandAnimation(...)`（跟手展开/收尾）；逐行状态在 `MiuiPanelAnimValueObjectImpl`；
- 属性：`expandAlpha`、`expandScale`、`expandTransX`、`expandTransY`、`smallTransY`、`bigTransY`、索引延迟；
- 实现边界：先确认 V1（顶层普通行、阈值动画、视觉优先）还是完整原生结构；不把 V1 的近似写成“完整复刻”；
- 核心风险：与 `StackMotionPort`、ADD/REMOVE/VIEW_RESIZE、组动画、横滑、按压缩放的属性所有权；取消/反向必须从当前显示值处理；
- 完成标准：按原生参数/状态/调用顺序接入，JVM 测试与 Debug 构建通过，用户触摸确认。长期 TODO 中的 L1–L7 详细步骤继续有效。

**状态（2026-12-30）**：L1–L6 的 V1 视觉版已实现至 r53 并经触摸确认（r37 确认裁剪消失/缩放正常；r52/r53 确认最终版三项改善）。仍缺：低端 `scaleLowEndEase`、summary/children 分支、非顶层子行、镜像/锁屏、跟手 `startPanelExpandAnimation`、滑向通知中心 `startSlideNotificationAnimation`、完整 `MiuiPanelAnimValueObjectImpl`/Folme 状态层；`bigTransY` index 间距项按用户 r49 要求暂不接入。L7（V2/V3）未开始，长期 TODO 中的 L1–L7 详细步骤继续有效。

## 6. 当前进度

| 日期 | 步骤 | 状态 |
| --- | --- | --- |
| 2026-12-29 | 任务文档建立；确认控制中心 stretch 来源与两阶段顺序 | 已完成 |
| 2026-12-29 | 第 1 步（T2）：hook 原生 stretch（`notifyStretchHeightChanged`）+ `getStretchHeight()` 兜底 + 外层跟随 + 关闭/隐藏/分离复位 | 已完成；用户已触摸确认方向/幅度/回弹正常，列表内部越界不冲突（记录见第 1 步） |
| 2026-12-29 | 第 2 步（T1）：`listFollowLayer` 跟随大时钟文本 + 同一 appearance 阈值显示/隐藏 + 越界拉伸不硬切 | 已实现（r30–r34）；后续触摸迭代未再报告跟随问题，随 r53 最终版确认 |
| 2026-12-29 | 第 3 步（L1–L6 的 V1 视觉版）：逐行 appearance alpha/scale/expandTransX/Y、0.5→1 缩放、公共 `smallTransY` pre-pull | 已完成并确认（r35–r53；r37 确认裁剪/缩放，r52/r53 确认最终版）；`bigTransY` index 间距项按 r49 要求暂不接入；非完整原生结构 |
| 2026-12-30 | r54–r59：组预览 Messaging 小头像跟随淡入淡出、Messaging 卡片 app 图标改普通圆角矩形并修正折叠态垂直位置 | 已完成并获用户确认（r56 头像、r59 两种状态均正常） |
| 未开始 | T3：自定义横屏/竖屏通知宽度，顶部按钮跟随列表右边缘 | 未开始（代码中无宽度配置、设置项或布局分支） |
| 未开始 | L7：V2 特殊行/焦点/媒体分支、V3 跟手展开/滑向通知中心 | 未开始 |

### 第 1 步实现记录（2026-12-29）

- `MergeShadeModule` 在现有 `ControlCenterExpandController` hook 处新增
  `notifyStretchHeightChanged(float)`：
  - 直接读取 plugin 的 `SpreadRowsAnimator` 每帧送入的原生 stretch；
  - `OverlayController.onStretchHeightChanged()` 按原生回调语义钳制到 `>=0`。
- `ControlCenterExpandHandoff` 补绑定 `getStretchHeight()`，作为展开回调中的兜底读取；
  `state()` 同时输出 `stretch=...` 便于日志核对。
- `OverlayController`：
  - 新增 `applyNativeStretch()`，把 stretch 传给当前 overlay；
  - `onExpansionChanged()` 用 `getStretchHeight()` 补齐；`onAppearanceChanged(false)`、
    `onPanelVisibleChanged(false)`、锁屏、窗口分离时归零；
  - 日志仅在 active 状态变化时输出 `native stretch active=... value=...`，避免逐帧刷屏。
- `NotificationOverlayView`：
  - 新增 `panelStretchTranslationY`，由 `setPanelStretchTranslationY()` 写外层
    `translationY`；
  - `normalizeOuterAppearance()` 保留该值，`resetHiddenState()` 清零；
  - 头部为独立前景层，但 `syncHeaderLayerState()` 会复制外层 translationY，因此头部
    与列表随同一整体 stretch 移动；
  - 不修改 `BounceScrollView` 的列表内部越界，不与 `listContainer.translationY`
    混用。
- 构建：`:app:testDebugUnitTest :app:assembleDebug` 通过，日志
  `work/panel_r1_native_stretch_build.log`。
- 安装重启：APK 已安装，SystemUI PID 32177；日志已确认
  `expansion/visible hooks installed`，`ControlCenterExpandController handoff bound`
  状态包含 `stretch=0.0`。
- 当前只验证了 hook 安装与非越界状态；越界 stretch 的实际手感、回弹和反向取消待用户
  触摸验收，不能提前标记完成。

### 暂停记录（2026-12-29）

- 用户报告一个与 stretch 无关的组动画/渲染问题：组展开时收起控制中心，组尺寸未缩小、
  子通知消失、变成很大的玻璃卡片；因此暂停 stretch 触摸验收，先修该问题。
- 已定位并修复：`collapseGroupsForReopen()` 清空展开状态后，组仍以展开高度应用玻璃背景，
  下一趟 layout 才收缩。现于同一主线程消息内同步 `measure`/`layout` 宿主后再开始退场动画
  （见 `BUG_PENDING_GROUP_ANIMATION_INTERRUPTED_BY_UPDATE.md` 第 410 行记录）。
- 构建 `work/group_r27_reopen_sync_layout_build.log` 通过，APK 已安装重启（SystemUI PID 6134）。
- 待用户确认组收起/重开不再闪出大玻璃卡后，再继续第 1 步原生越界 stretch 的触摸验收。
- 对齐原生时机：原生 `NotificationStackScrollLayout.setExpandedHeight()` 仅在展开高度为 0 时
  `setIsExpanded(false)` → `collapseGroups()`；模块改为在 `animatePanelOut()` 的退场动画
 结束且 `listLayer` 已 `INVISIBLE` 后才 `resetStackForReopen()`，中途取消/反向重开保留
  组展开。构建 `work/group_r28_deferred_collapse_build.log` 通过，最新 APK 已安装重启
  （SystemUI PID 8429）；待用户确认。
- 进一步按用户要求“把收齐时机跟控制中心绑定，而不是列表绑定”：移除 `animatePanelOut()`
  内的 reset；`OverlayController` 用 `panelCollapseResetDone` 去重，只在控制中心
  `onExpansionChanged(0)`（或 `onPanelVisibleChanged(false)` 兜底）调用
  `NotificationOverlayView.onPanelFullyCollapsed()`。日志确认顺序；构建
  `work/group_r29_panel_bound_collapse_build.log` 通过，APK 已安装重启（SystemUI PID 10178）。
  待用户确认组收起/重开行为后，再继续第 1 步原生越界 stretch 的触摸验收。
- 组收起问题已获用户触摸确认（三种情况均符合预期）。随后设备日志首次实际记录到
  `native stretch active=true value=6.6796856`、`3.6341786`、`1.1353922`，并各自回到
  `active=false`；证明 `notifyStretchHeightChanged` hook 已触发、stretch 值非零、回弹归零
  路径已走过。
- **第 1 步触摸验收通过（2026-12-29）**：用户确认“拉伸方向/幅度/回弹都正常，列表内部
  越界不冲突”。T2 原生越界拉伸完成，进入第 2 步。
- **第 2 步实现（T1）**：`NotificationOverlayView` 新增 `listFollowLayer`（root →
  listFollowLayer → listLayer → scrollView），`applyHeaderClockExpansion()` 把与
  右侧控制项共用的 `followDeltaY = (headerClockStatusBarY - titleCenterY) * (1 - progress)`
  同时写给 `listFollowLayer.translationY`；`listLayer` 继续独立拥有 scale/alpha/pivot，
  overlay 外层继续独立拥有原生 stretch。`resetHeaderClockAppearance()` 将 follow Y 清零。
  构建 `work/group_r30_list_clock_follow_build.log` 通过，APK 已安装重启（SystemUI PID
  12672）；待用户触摸确认列表与时钟的纵向跟随。
- T1 首次触摸反馈：展开方向跟随正常，但**收起动画时列表没有跟随时间文本**。原因是竖直
  收起仍在 `appearance=false` 时启动模块自己的 220ms `animatePanelOut()` 整层淡出，控制
  中心继续收时列表已不可见；follow 值本身仍每帧写入。修复：`OverlayController` 增加
  `collapsingListWithPanel`：竖直 `appearance=false` 不再调用 `animatePanelOut()`，改调
  `NotificationOverlayView.beginPanelCollapseFromProgress()` 取消 appearance 定时动画，
  之后每帧 `onExpansionChanged` 调 `setPanelExpansionFromNative(expansion)`，让列表
  alpha/scale 持续随控制中心自身展开值变化并保持可见；直到展开高度到 0 才隐藏。列表
  Y 继续由 `listFollowLayer` 跟随时钟，`setPanelExpansionFromNative(0)` 在组重置之前
  先隐藏列表，避免最后一帧旧高度玻璃。中途反向/重开由 `onAppearanceChanged(true)` 清
  `collapsingListWithPanel` 并恢复 `animatePanelIn`。构建
  `work/group_r31_collapse_progress_follow_build.log` 通过，APK 已安装重启（SystemUI
  PID 15095）；非触摸命令收起流程无异常，触摸复验待用户完成。
- 用户澄清：先撤销 r31 的控制中心进度驱动收起改动，然后**取消通知列表自己的缩放动画和
  透明度变化**，让列表整体只剩“跟随时钟 Y 位移”这一个效果，由用户观察。因此：
  - 已撤销 `collapsingListWithPanel`、`beginPanelCollapseFromProgress()` 以及竖直收起时
    每帧 `setPanelExpansionFromNative(expansion)` 的进度驱动 alpha/scale；
  - `listLayer` 现在固定 `alpha=1 / scale=1`：`resetListAppearanceHidden()`、
    `animatePanelIn()`、`setPanelExpansionFromNative()` 都只控制可见性/位置，不写缩放或
    透明度动画；`animatePanelOut()` 不再播放 220ms 列表缩放淡出，只保留头部控制项退场、
    停止媒体 ticker 等；
  - 控制中心可见期间列表保持可见并只通过 `listFollowLayer` 跟随时钟；仍在控制中心
    `onExpansionChanged(0)`/`panelVisible=false` 时隐藏列表并重置组（隐藏先于组重置）；
  - 构建 `work/group_r32_list_follow_only_build.log` 通过，APK 已安装重启（SystemUI
    PID 19170）；非触摸收起流程无异常。此构建是“只观察列表跟随时钟”的临时隔离状态，
    后续逐行动画阶段会重新引入列表行的独立出现属性。
- 用户进一步指出：列表出现是在固定位置一次性触发，但消失位置与出现位置不同。核对原生
  `ControlCenterExpandController` 后确认：`expandHeight` 归一化为
  `clamp(expandHeight, 0, expandThresh) / expandThresh`，`appearance` 是
  `expandHeight >= expandThresh`，因此 `appearance=true` 对应归一化 progress=1；
  原生的“可见/不可见”动画由 appearance 阈值驱动，而不是展开归零。用户确认选择：
  **出现和消失都使用同一个 appearance 阈值**。r33 在 `animatePanelOut()` 中直接
  `listLayer.setVisibility(INVISIBLE)`（保持 alpha=1/scale=1，无淡化/缩放）；低于
  appearance 阈值后仅头部时钟继续运动，列表不再留在屏幕上延伸到展开 0；`appearance=true`
  时 `animatePanelIn()` 重新显示列表。构建
  `work/group_r33_symmetric_appearance_visibility_build.log` 通过，APK 已安装重启
  （SystemUI PID 21671）；待用户观察出现/消失是否在同一位置。
- 用户反馈越界拉伸后的快速上滑场景：越界还没回弹就向上滑，列表和时间文本瞬间跳回未拉伸
  位置。根因是模块的 stretch 驱动多了一条 `onExpansionChanged` 里的
  `expandHandoff.stretch()` 回读覆盖，并在 `onAppearanceChanged(false)`/非 appearing
  时直接 `applyNativeStretch(0f)`；原生的头部只消费 `notifyStretchHeightChanged` 动画
  流，`ControlCenterExpandController` 在反向/松手时通过 `SpreadRowsAnimator.changeExpand`
  继续把 stretch 目标平滑带回（`onExpandFinish` 在 appearance 为真时仍保留
  `expandHeight=threshold`，由行动画回到 0），不会在 appearance 翻转时硬切 0。
  r34 修复：移除 `onExpansionChanged` 的 getter 回读覆写，移除 `onAppearanceChanged(false)`
  的清零，`onStretchHeightChanged` 不再要求 `panelAppearance` 为真，只保留锁屏/窗口不可见时
  的复位；stretch 只信原生逐帧回调。构建
  `work/group_r34_stretch_stream_only_build.log` 通过，APK 已安装重启（SystemUI PID
  26349）；用户已复验确认“不再跳变，头部/时间文本平滑回弹”。
- 第 3 步 V1（逐行可见动画，alpha 分支）：
  - 原生参数：`MiuiPanelAnimValueObjectImpl.setIndex$1` 中 `delayPer=index/10`；
    `showScaleAlphaEase = spring(lerp(.8,.9,delayPer), lerp(.4,.6,delayPer))`，
    `hideExpandEase = spring(lerp(.8,.9,delayPer), lerp(.25,.2,delayPer))`；
    可见动画目标为 `STATE_PANEL_HIDDEN`/`STATE_PANEL_APPEARED`（expandAlpha/Scale/TransX/Y
    从 0 到 1）。`MiuiSpringEase` 新增 `panelRowAlphaAppear/Hide(index, amplitude)`，
    只使用 alpha 的 minVisibleChange 计算时长。
  - host：`TreeRow` 新增 `rowExpandAlpha`、`rowExpandAlphaAnimator`、
    `lastStackAlpha`；`applyStackState` 末尾统一写 `alpha = state.alpha * rowExpandAlpha`。
    `NotificationStackHostPort.animateRowsAppear()/animateRowsDisappear()` 按顶层 `nodes`
    顺序驱动每行；`resetAllRowAppearancesHidden()` 在 `resetHiddenState`、隐藏状态下的
    `submitTree`、以及 `setPanelExpansionFromNative(0)` 把行 alpha 置 0，保证首次和再次出现
    都从隐藏值淡入。
  - overlay：`animatePanelIn()` 在显示 `listLayer` 后启动逐行淡入；`animatePanelOut()` 不再
    立即隐藏列表，而是启动逐行淡出，并在所有行动画结束后隐藏 `listLayer`（若面板已不可见
    则会同时隐藏外层容器）；中途反向由下一次 `animatePanelIn()` 取消旧动画并重新淡入。
  - 当前**仅实现 expandAlpha**；scale、transX、transY 和跟手 `startPanelExpandAnimation`
    尚未接入，不能把 V1 记为完整逐行动画。构建
    `work/group_r35_row_alpha_visible_build.log` 通过，APK 已安装重启（SystemUI PID 28862）；
    命令展开/收起无异常，逐行淡入淡出待用户触摸观察。
- 逐行 alpha 已获用户确认（“逐行淡入淡出正常，反向无残留”）。r36 继续接入与 alpha
  同一条 `showScaleAlphaEase`/`hideExpandEase` 的 **expandScale**：
  - `MiuixSpringEase.panelRowAppear/Hide(index, alphaAmp, scaleAmp)` 同时用
    MIN_VISIBLE_ALPHA / MIN_VISIBLE_SCALE 计算平衡时长；
  - `TreeRow.rowExpandScale` 与 alpha 一起由同一个逐行 ValueAnimator 驱动；
  - 缩放作用在行内卡片包装层（非组用 `fullSurface`、组用 `groupSurface`），不写
    TreeRow 根 scale，避免覆盖长按/组按压缩放；`applyRowExpandState()` 统一写
    `alpha=state.alpha*rowExpandAlpha` 和包装层 scale；
  - `resetRowAppearanceHidden()` 同时把 alpha/scale 置 0，隐藏态新增行也从 0 开始。
  - 尚未接：expandTransX/expandTransY、跟手 `startPanelExpandAnimation`、滚动到顶/低端等
    分支。构建 `work/group_r36_row_alpha_scale_build.log` 通过，APK 已安装重启
    （SystemUI PID 30068）；命令展开/收起无 fatal，待用户观察逐行淡入+缩放。
- 用户反馈逐行缩放时“玻璃卡片有部分超出了渲染边界”。r37 先扩展父容器裁剪边界：
  `BounceScrollView`（scrollView）与 `listContainer` 均设 `clipChildren=false`、
  `listContainer.setClipToPadding(false)`（窗口/屏幕仍裁剪），不改玻璃 SDF 尺寸，
  不改 spring 参数。构建 `work/group_r37_row_scale_clip_bounds_build.log` 通过，APK 已安装
  重启（SystemUI PID 32168）；待用户确认缩放时的裁剪是否消失。若仍被裁，则下一步才
  检查/扩展 `MiGlassCardPort.updateHeight()` 的 SDF 最大尺寸，不预先改原生 SDF 参数。
- 用户已确认 r37：“裁剪消失了，缩放正常”。逐行 V1 的 alpha+scale 已完成并获确认；
  尚未接入：expandTransX/expandTransY 的行位置过渡、`startPanelExpandAnimation` 的跟手
  展开/松手收尾、低端/滚动位置/滚动到顶等原生分支。下一步应继续按
  `MiuiPanelAnimValueObjectImpl.scheduleUpdate()` 的 expandTransX/Y 与
  `smallTransY/bigTransY` 计算接入逐行位移，或先向用户确认是否直接转向跟手展开。
- r38 接入逐行 `expandTransX/expandTransY`（当时误用 scrolled-to-top 简化式）：
  - 原生 `scheduleUpdate()` 的非 scrolled-to-top 分支中，`expandTransX` 产生
    `±rowWidth/4 * (1-expandTransX)` 的横向偏移（RTL 取正，LTR 取负）；纵向不是
    固定的 `-rowHeight/2*(1-T)`，完整公式见 r48。r38 当时的简化式导致初始行间距与
    目标行间距相同，r48 已纠正；
  - `MiuixSpringEase` 新增 `panelRowTranslateAppear/Hide(index,xAmp,yAmp)`：
    出现用 `showExpandEase`（damping lerp(.8,.95), response lerp(.3,.35)），
    消失用 `hideExpandEase`（damping lerp(.8,.9), response lerp(.25,.2)）；
  - `TreeRow` 新增 `rowExpandTransX/Y`、独立 `rowExpandTranslateAnimator` 与 per-row
    appearance token；`applyRowExpandState()` 写 X=`lastStackX + xBase*(1-Tx)`
    （gesture-owned X 时让出给横滑）；r38 当时纵向误写为
    `lastStackTranslationY - height/2*(1-Ty)`，r48 改为原生完整公式；
    alpha/scale 与 translation 两组动画都结束后才触发列表隐藏完成回调；
  - 当时尚未接：raw `expandHeight` 驱动的 `smallTransY/bigTransY`、低端/镜像/锁屏等
    原生分支；这些不能标完整复刻。
  - 构建 `work/group_r38_row_translation_build.log` 通过，APK 已安装重启（SystemUI PID
    2717）；命令展开/收起无 fatal，待用户触摸观察逐行侧向/纵向归位。
- 用户反馈 r38 “没有位移，跟上一步没区别”。诊断日志显示：第二次打开时
  `row appearance translate show=true w=1332 h=243 startX=0 startY=0 target=1
  xBase=333 yBase=121.5`，动画确实从 0 起步；但首次打开时行在 appearance 之后才由
  DataStore 建出，`animateRowsAppear()` 当时没有行可动画，新建行初始值为 1，于是直接
  出现。修复：
  - `NotificationOverlayView.animatePanelIn()` 记录 `listWasHidden`；若为此前不可见的
    新 appearance，先 `resetAllRowAppearancesHidden()` 再 `animateRowsAppear()`，反向
    （listLayer 仍可见）则保留当前值续接；
  - `NotificationStackHostPort` 新增 `rowAppearPending`：appearance 时若还没有任何行，
    等首批顶层行建出并 `post` 到布局完成后，从隐藏起点补播逐行动画。
  - 构建 `work/group_r41_first_open_pending_build.log`、`group_r42_row_translation_final_build.log`
    通过，最新 APK 已安装重启（SystemUI PID 8310）；已删除临时首行翻译日志。待用户
    再次体验逐行侧向/纵向归位。
- 用户再次反馈看不到水平位移。r43 加首行实际 View `getTranslationX/Y` 帧诊断，实测
  first open（PID 9709）：
  `f=0 tx=-333.0 ty=-121.5` → `f=0.2456 tx=-251.2 ty=-91.7` →
  `f=0.6090 tx=-130.2 ty=-47.5` → `f=0.9691 tx=-10.3 ty=-3.76` →
  `f=1.0093 tx=3.10 ty=1.13`（spring 轻微过冲）→ 回到 0。说明 r38 的位移在 View 上确实
  生效；看不到是首次建行时序问题，r41/r42 已补齐。r43 诊断日志已删除，最终构建
  `work/group_r44_row_translation_final_build.log` 通过，APK 已安装重启（SystemUI PID
  10535）。原生预期：LTR 行从最终位置左侧 `width/4`、上方 `height/2`（同时
  alpha/scale=0）逐行 spring 到最终位置；RTL 水平方向取反。
- 用户问“现在是否应该有逐条的区别的效果”。核对
  `MiuiNotificationPanelAnimControllerImpl$startPanelVisibleAnimation$1$1`：
  `beginAnimator()/completeAnimator()` 只维护计数、panelAnimVisibleCount 与
  forceSDFT2，不逐行延迟启动。可见动画的逐行差异来自 `setIndex$1` 的
  `delayPer=index/10` 对 spring damping/response 的插值（showScaleAlphaEase、
  hideExpandEase、showExpandEase），所有行动画同时开始但轨迹/稳定时间略有不同，没有
  固定 40/80ms 的显式 stagger。更明显的索引错峰来自
  `startPanelExpandAnimation/changeExpand` 的 `delayPer^1.5` 与
  smallTransY/bigTransY，这一层尚未接。当前 V1 实现只覆盖可见动画的 index 参数差异，
  不额外制造非原生延迟。
- r45 接入 `changeExpand` 的索引项（V1 越界区间）：
  - 原生：`bigTransY = 0.6*afterFriction(delta) + 0.5*delayPer^1.5*afterFriction(delta)`，
    `smallTransY = 0.6*afterFriction(delta)`；模块 overlay 已用原生控制中心 stretch
    承担公共位移（该 stretch ≈0.4*afterFriction），因此只额外叠加逐行索引项
    `1.25 * (index/10)^1.5 * nativeStretchPx`（等价于
    `0.5*(index/10)^1.5*afterFriction` 且不重复加公共项）。
  - `NotificationStackHostPort.setRowStretchExtra(nativeStretchPx)` 每帧按顶层 nodes
    顺序写 `TreeRow.rowStretchOffsetY`；`applyRowExpandState()` 的 translationY 加上该值；
    `resetRowAppearanceHidden()` 清零；`NotificationOverlayView.setPanelStretchTranslationY()`
    在更新外层 stretch 时同步调用它（`notifyStretchHeightChanged` 动画流）。
  - 原生预期：index=0 行没有额外索引位移；index 越大，越界时比上方行多下移一点；该差值
    随 stretch 回弹同步减小。构建 `work/group_r45_row_stretch_index_build.log` 通过，
    APK 已安装重启（SystemUI PID 12640）；待用户观察越界时行间差值和回弹。
- 用户反馈“只有出现动画的时间区别，没有位置移动区别”。再次核对原生
  `MiuiPanelAnimValueObjectImpl.scheduleUpdate()`：
  - 横向偏移 `v11 = lerp(v13, screenWidth/2, expandTransX) - screenWidth/2`，
    `v13 = screenWidth/2 ± rowWidth/4`，**不依赖 index 的幅度**；index 只让 spring
    damping/response 不同（`showExpandEase` 随 index/10 插值），所以同一时刻低行会滞后
    一点，但起点振幅相同。
  - 纵向的 `index` 位移幅度项只在 `changeExpand` 的 `bigTransY` 中出现：
    `0.5*(index/10)^1.5*afterFriction(expandHeight-expandThresh, screenHeight)`，
    仅在 `expandHeight > expandThresh` 的越界区间非零；在 appearance 阈值为 0。
  - 因此 appearance 阈值动画本身应有的是“并行开始、spring 略有差异”，不是明显的排队
    或按 index 递增的振幅；越界 stretch 时才有 index 递增的纵向差值（r45 已接入）。
- 用户确认选择**严格按已读原生**。r46 把纵向 index 项改为原始 `expandHeight/expandThresh`
  驱动：
  - `ControlCenterExpandHandoff` 新增 `expandHeight()`/`expandThresh()`（反射读取 plugin
    raw 值，非 0..1 归一化）；
  - `OverlayController.onExpansionChanged()` 和 `onStretchHeightChanged()` 每帧调用
    `NotificationOverlayView.setRowExpandInputs(rawHeight, thresh)`；
  - host 按 `delta=max(0, expandHeight-expandThresh)`、
    `afterFriction(delta, displayMetrics.heightPixels)` 和
    `0.5*(index/10)^1.5*friction` 计算每行目标，`TreeRow.setRowStretchTarget()` 用
    `MiuixSpringEase.panelRowExpandExtra`（`EXPAND_TRANS_Y_EASE` = spring(0.9,0.3)）
    平滑重定目标；释放时 raw expandHeight 回 threshold、目标归零，spring 回收，不瞬间跳 0；
    `resetRowAppearanceHidden()` 取消该动画并清零。
  - 公共 panel stretch 仍由 overlay 的原生控制中心 stretch 承担；此层只加
    index-dependent 差值。横向仍严格按原生公式 `±rowWidth/4*(1-expandTransX)`，没有
  index 振幅。构建 `work/group_r46_raw_expand_row_index_build.log` 通过，APK 已安装重启
    （SystemUI PID 16823）；命令展开/收起无 fatal，待用户观察越界时逐行纵向差值。
- 用户澄清：其所说不是“行间距变化”，要求先撤回 r45/r46 的越界 index 行间差值，且**不要
  覆盖安装**，将提供效果截图再定位原生行为。已撤回 `rowStretchOffsetY`/
  `setRowStretchExtra`/`setRowExpandInputs`/`setRowStretchTarget` 及 raw
  `expandHeight/expandThresh` 接入、`panelRowExpandExtra`；保留逐行 appearance 的
  alpha/scale/transX/transY、原生 stretch 公共平移、对称 appearance 可见窗口。
  本地编译 `work/group_r47_revert_row_stretch_index_build.log` 通过；**未重新安装**，设备
  仍是 r46 构建（用于截图/观察）。等用户截图后再分析原生目标。
- 用户提供 4 张原生通知中心连续截图并澄清：原生出现时行**靠上、靠左、初始间距更小**，
  随后间距逐渐展开到目标；此前模块的初始间距与目标间距相同。据此重新核对
  `MiuiPanelAnimValueObjectImpl.scheduleUpdate()` 的完整分支：
  - 截图里横向窄且整体左移、向右下方展开，对应非 scrolled-to-top 分支：
    `translationX = slideTransX + lerp(screenW/2 ± rowWidth/4, screenW/2, expandTransX) -
    screenW/2`；这层横向振幅仍是所有行相同的 `rowWidth/4`，index 只改变 spring 参数。
  - 纵向（`scheduleUpdate` 非 scrolled-to-top，v13=notifHeaderHeight 与 base 中的 H 相消）：
    `Y = smallTransY - h/2 + expandTransY * (rowY + h/2 + bigTransY - smallTransY)`。
    其中 `rowY = view.getTranslationY()` 是 NSSL StackScrollAlgorithm 给该行的目标
    `yTranslation`（各行不同），`h = cachedIntrinsicHeight`；因此 `expandTransY=0` 时
    所有行收拢到列表顶部同一区域（`small-h/2`），随 T→1 才按各自 `rowY` 展开，越靠下的
    行纵向行程越大。r38 的 `rowY - h/2*(1-T)` 少了 `T*rowY`，所以初始间距不变，已纠正。
  - `changeExpand`：`smallTransY = expand<=200 ? expand-200 :
    0.6*afterFriction(expand-200, screenH)`；
    `bigTransY = smallTransY + 0.5*(index/10)^1.5*afterFriction(max(0,expand-200), screenH)`。
    阈值固定 200；`expandTransY` 的 spring 为 `showExpandEase`（damping lerp(.8,.95)，
    response **lerp(.3,.35)**；r38 曾误记为 .35→.45，已更正）。
  - r48 实现：
    - `ControlCenterExpandHandoff` 重新提供 raw `expandHeight()`/`expandThresh()`；
      `OverlayController.onExpansionChanged` 与 `onStretchHeightChanged` 每帧调用
      `NotificationOverlayView.setRowExpandInputs(rawExpandHeight)`；
    - 新增 `PanelRowMotionPort` 纯几何，照搬 `afterFriction/smallTransY/bigTransY/
      translationY` 公式；`NotificationStackHostPort.setRowExpandInputs` 为每个顶层行
      计算 small/big 目标；`TreeRow.setRowExpandTargets` 用 `panelRowExpandExtra`
      （EXPAND_TRANS_Y_EASE=spring(0.9,0.3)）让当前 small/big 弹簧跟到目标；按下拉
      松手/收尾时 raw 回落到阈值，目标回 0，不瞬跳；
    - `TreeRow.applyRowExpandState` 改用完整 Y 公式；横向保持原生 uniform
      `±width/4*(1-T)`，scale/alpha 仍由原 `showScaleAlphaEase/hideExpandEase` 驱动；
    - 新增 `PanelRowMotionPortTest`：覆盖 T=0 全部收拢、T=1 回到各自 rowY、
      中间间距按 T 压缩、small/big 阈值与 index^1.5 关系。
  - 构建 `work/group_r48_native_row_spread_build.log`：`:app:testDebugUnitTest
    :app:assembleDebug` 通过，APK 已安装重启（SystemUI PID 30800）；非触摸
    expand-settings/collapse 命令路径无 fatal，待用户触摸复验原生截图这种“初始靠上靠左、
    间距较小，再向下逐行展开”的效果。
  - 仍未复刻的边界：低端动画（scaleLowEndEase）、summary/children 分支、
    非顶层子行、镜像/锁屏等；当前只改通知中心顶层行的 appearance 路径，不能标完整复刻。
- 用户要求“先把越界的间距变化去掉”。r49 撤回 r48 中 raw `expandHeight` 驱动的
  `changeExpand.smallTransY/bigTransY` 及逐行目标弹簧（删除 `ControlCenterExpandHandoff`
  的 raw getter 接入、`OverlayController.syncRowExpandInputs`、
  `NotificationOverlayView.setRowExpandInputs`、host 的 `setRowExpandInputs`、
  `TreeRow.setRowExpandTargets`、`panelRowExpandExtra` 和相关字段/复位），避免越界拉伸
  时改变行间距。保留 r48 的初始收拢展开公式（此时 small=big=0）：
  `Y = -h/2 + expandTransY*(rowY + h/2)`；T=1 时 Y 严格等于 rowY，因此越界时行间距
  不变，只有外层面板 stretch 公共平移生效。`PanelRowMotionPort` 收敛为这一个公式，
  `PanelRowMotionPortTest` 覆盖 T=0 收拢、T=1 归位、中间间距按 T 压缩、稳定后不含
  stretch 间距项。构建 `work/group_r49_spread_only_remove_overscroll_spacing_build.log`
  通过，APK 已安装重启（SystemUI PID 1730），命令路径无 fatal；待用户复验初始收拢
  展开与越界不再改变行间距。
- 用户复验 r49：初始间距仍偏大，所有卡片还没有“从左上角大约同一位置出现”的效果，
  且结束缩放太弹。r50 先发现并修正了可见动画的 spring 属性语义：
  `MiuiPanelAnimValueObjectImpl` 的 `EXPAND_TRANS_X/EXPAND_TRANS_Y` 是归一化属性，
  `minVisibleChange` 分别为 0.004/0.001；`EXPAND_ALPHA/EXPAND_SCALE` 用 0.004。
  模块之前把 translation spring 幅度按像素 `width/4`、`height/2` 传入，时长被缩短；
  r50 改为归一化幅度，`MiuixSpringEase.panelRowTranslateAppear/Hide` 使用
  0.004/0.001。实测 translation 时长 433–450ms，alpha 500ms，T 略领先 alpha；
  用户反馈“有改进但仍不够”，说明不是时序本身。
- 为定位剩余差异，临时开启原生 `debug.sysui.panel.anim=true`，请用户触摸打开/关闭
  通知中心各一次，抓到 `work/group_r50_native_debug_touch.log`（原生每行
  `expandAlpha/expandScale/expandTransX/expandTransY/smallTransY/bigTransY` 等）。
  关键证据：
  - 原生通知中心 `expandScale` 实际值首帧约 **0.511**，alpha≈0.022，说明卡片缩放是
    `actualScale = 0.5 + 0.5*expandScaleRaw`（日志打印的是 scheduleUpdate 计算后的
    实际 scale），即 **0.5→1**，不是模块的 0→1。这解释了模块卡片更小、行程和过冲翻倍。
    配合横向 `-width/4*(1-T)`，scale=0.5+0.5T 时左边缘保持 `center-width/2` 不变，
    就是原生卡片“从同一左边缘一起出现”的效果。r51 将卡片 scale 改为
    `PanelRowMotionPort.cardScale(rowExpandScale)=0.5+0.5*rowExpandScale`。
  - 原生 `changeExpand` 在手指下拉阶段（甚至 expandHeight 只有 31/101px、appearance
    尚未触发时）就以 `animate=true` 追赶 `smallTransY/bigTransY`，所以出现时
    `smallTransY` 是此前弹簧滞后的负值：抓包中首帧 alpha≈0.02 时 small≈-47.2，
    随后 -33.5 → -15.8 → +2.6 → 回到 0。它是**所有行的公共位移**，不改变行间距，
    但把整组卡片进一步顶到列表上方，形成原生左上收拢。模块此前在 appearance 时把
    small 清零，丢掉了这个效果。r51/r52 恢复 raw `expandHeight` → `smallTransY` 的
    公共偏移弹簧，并且 `resetRowAppearanceHidden()` **不再清 small**（appearance 只重置
    alpha/scale/transX/transY）；直到完全收起 `resetAllRowSmallOffsets()` 才清零，
    这样 pre-pull 的负偏移能延续到出现动画。`changeExpand` 的 index 项 `bigTransY`
    继续不接入，避免越界时改变行间距；模块行坐标相对列表原点，公式写为
    `Y = small*(1-T) - h/2 + T*(rowY+h/2)`，其中 small 用 (1-T) 淡出保证 T=1 时严格
    `Y=rowY`，越界只保留外层 stretch 公共平移，行间距不变。
  - 原生 debug 日志同时确认 `notifyStretchHeightChanged` 等路径的系统属性已恢复
    `debug.sysui.panel.anim=false`，不留在用户设备上。
- r53 最终构建：删除 r50 临时逐行日志（`row alpha spring`/`row translate spring`/
  `row spread frame`），保留 `PanelRowMotionPortTest`（T=0 收拢、T=1 归位、公共
  small 不影响行间距、0.5→1 缩放映射）。构建
  `work/group_r53_final_half_scale_prepull_small_build.log` 通过，
  `testDebugUnitTest`+`assembleDebug` 成功；APK 已安装重启（SystemUI PID 21303），
  无 fatal，临时诊断日志计数 0。用户已确认 r52 三项均改善并符合预期：
  初始左上收拢/间距变小、所有卡片更接近同一左上区域出现、缩放不再明显过弹、越界不改变
  行间距。
- 仍未复刻的边界：低端 scaleLowEndEase、summary/children 分支、非顶层子行、镜像/锁屏
  等；`bigTransY` 的 index 间距项按用户要求暂不接入。当前是原生通知中心顶层行 appearance
  路径的近似，不能标完整复刻。
- r54（2026-12-30）折叠组预览 Messaging 小头像消失时机：用户指出 Messaging 普通展开态
  没有头像，折叠预览的预览内容有小头像，组展开时头像不随预览内容消失而原地停留后突然
  消失。原生证据：小头像是 `HybridConversationNotificationView.mConversationIconView`，
  与标题/正文同属单行 Hybrid 预览（`HybridConversationNotificationView.onFinishInflate`/
  `setAvatar`）。`HybridNotificationViewInjectorImpl.transformTo` 只对
  `getTitleView()/getTextView()` 调用 `MiuiCrossFadeHelper.fadeOut(interpolator)`；
  `MiuiCrossFadeHelper.fadeOut` 为 210ms ViewPropertyAnimator，结束回调
  `MiuiCrossFadeHelper$fadeOut$1` 先执行 `NotificationContentView$2`，后者检查 hiddenView
  不是当前视图后调用 `setVisible(false)`；`HybridNotificationView.setVisible(false)`
  把整个 Hybrid 视图设为 INVISIBLE（包含头像）。原生不对头像做 alpha 动画，头像保持
  不透明直到 210ms 文本淡出结束，再随整个预览一起消失。模块 `GroupPreviewMotionPort`
  之前只复制标题/正文 210ms 淡出，缺少原生结束动作；而
  `NotificationContentViewPort` 要到 550ms 组动画 `settleTransition()` 才移除预览，
  头像因此多停留约 340ms。r54 在 fadeOut 的 title/text 动画 `withEndAction` 中执行
  `finishFadeOut(preview)`：方向仍为 fade-out 时把整个 Hybrid 根设 INVISIBLE；反向
  收起进入 fade-in 时先恢复 Hybrid 根 VISIBLE（对应原生 selectLayout 先显示新视图），
  再执行标题/正文 210ms 淡入，头像本身仍不做淡入淡出。构建
  `work/group_r54_conversation_avatar_native_hide_build.log` 通过
  `:app:testDebugUnitTest :app:assembleDebug`；APK 已安装重启（SystemUI PID 27238），
  无 fatal，`debug.sysui.panel.anim=false`。仍待用户触摸复验折叠组展开/收起时头像
  是否在 210ms 文本淡出结束时随整个预览消失、反向收起时正常恢复。
- r56 更正与实现（2026-12-30）：用户确认**原生是把 Messaging 的预览内容（包括小头像
  和预览文本）继承到子通知，再在子通知内处理头像消失**，和模块当前结构不同；r54 只
  记录了 `HybridNotificationViewInjectorImpl` 这层不处理头像的局部事实，不能代表原生
  整体路径。模块不复刻该“预览内容继承到子通知”的结构。用户要求二选一：让头像跟随
  预览透明度，或直接不显示预览里的小头像。r56 选择前者：`GroupPreviewMotionPort`
  取得 `HybridConversationNotificationView.mConversationIconView`，与 title/text
  共用同一 210ms `fadeOut`/`fadeIn` 插值器：展开时 alpha 1→0，收起/反转时若从
  淡出态返回则从当前 alpha 继续到 1，新预览从 0 开始淡入；`reset()` 仍统一复位。
  r54 的“淡出结束后隐藏整个 Hybrid 根”保留，因此预览文字、头像和整行在同一透明度
  淡出结束时一起消失。构建 `work/group_r56_preview_avatar_follow_fade_build.log`
  通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 8025），
  无 fatal；用户已触摸确认头像与预览文字同步淡出、淡入，符合预期。该实现是模块
  现有结构上的视觉适配，不是原生结构的完整复刻。
- r57（2026-12-30）Messaging 通知卡片 app 图标样式：用户要求把 Messaging 通知卡片
  的应用图标从 AOSP 样式改成普通图标（圆角矩形）样式。根因是 `NativeViewWrapperLite`
  对 2025 平台模板只在 `mediaTemplate` 分支调用 `applyMiuiAppIconLook()`，Messaging
  模板没有走该路径，保留了 `NotificationRowIconView` 的 AOSP 圆形底、padding、48dp
  尺寸；同时 `forcePlatformAppIcon()` 也只在 media 分支执行。r57 将
  `messagingTemplate || mediaTemplate` 一起接入：强制使用普通应用图标来源
  （custom → AppIconsManager → item.icon → smallIcon），并复用 MIUI 普通 app_icon
  外观：38dp、无背景/无圆角、padding 0、start margin 15dp、START|CENTER_VERTICAL。
  构建 `work/group_r57_messaging_app_icon_style_build.log` 通过
  `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 10888），
  无 fatal；待用户触摸复验 Messaging 通知卡片图标是否为普通圆角矩形样式。
- r58–r59（2026-12-30）Messaging 卡片图标垂直位置：用户反馈 r57 后折叠/普通态
  app 图标偏上、展开模态正常。读取 `notification_2025_template_collapsed_messaging`
  布局和 UI dump 后确认：AOSP 折叠模板的 `notification_headerless_view_row` 顶部
  为图标预留 16dp（44px），文字块从内缩后开始；r57 将 topMargin 清零并整行
  CENTER_VERTICAL，导致图标中心比文字块中心高约 23px。r58 保留完整 16dp 后，
  FrameLayout 的居中公式把 topMargin 作为居中后的额外下移量，图标又偏低约
  22px（实测 bounds [128,1043][231,1124]）。r59 改为保留半段内缩
  （`notification_2025_margin / 2`），并以 `CENTER_VERTICAL + START` 定位；
  UI dump 实测折叠 Messaging 图标 `[113,1019][218,1124]`，标题
  `[270,1020][875,1072]`、消息 `[632,1072][1360,1124]`，图标中心与文字块中心
  基本一致。展开态图标父布局是 `NotificationHeaderView`，不走该 FrameLayout
  分支，位置保持正常。构建 `work/group_r59_messaging_icon_center_fix_build.log`
  通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 已安装重启（SystemUI
  PID 15129），无 FATAL；用户已触摸确认折叠/普通态与展开模态的图标位置均正常，
  Messaging 卡片 app 图标已为普通圆角矩形样式。
- r60（2026-12-30）悬浮通知存在时下拉进入原生通知中心（已尝试修复并撤回，问题仍在）：用户报告有悬浮通知时，
  从状态栏其他位置或悬浮通知横幅向下拉都会进入原生通知中心。复现日志
  `work/hun_repro_logcat.txt` 两次下拉（01:41:03.728、01:41:08.954）均先出现
  `ControlCenterControllerImpl: isPanelEnabled: true, disableWhenHeadsUpShowing: true,
  expandableInKeyguard: true, keyguardShowing: false, keyguardFadingAway: false,
  chargeAnimShowing: false, isDeviceInteractive: true`，随后立即是
  `NPVCInjector: handleMiuiTouch ...` 的原生通知面板拖动，全程没有模块
  `panel visible/appearance` 事件。反编译确认 `ControlCenterControllerImpl.isPanelEnabled()`
  在 `hasPinnedRows || expandingFromHeadsUpState` 时返回 false；状态栏路径的
  `ControlCenterEventHandlerImpl.handleExpandEvent` 因此返回 false 并回退到
  `notificationTouchHandler.handleExternalTouch`，而悬浮通知横幅上的向下拖拽由
  `HeadsUpTouchHelper.onInterceptTouchEvent` 直接调用
  `NotificationPanelViewController.-$$Nest$mstartExpandMotion` 展开原生通知面板。
  模块此前只 hook 状态栏热区与控制中心插件窗口，没有处理这一 HUN 专用 gate。
  r60 新增 `HeadsUpPullGate`（纯条件 + 原生状态只读反射）与 `HeadsUpPullRouter`：
  - 仅在模块“全状态栏控制中心”配置开启时，在 `handleExpandEvent` 调用作用域内
    让 `isPanelEnabled()` 忽略 HUN 因子，保留 panelEnabled、keyguard/可展开、
    fading、充电动画、屏幕交互等其余原生条件；新增 `HeadsUpPullGateTest`
    覆盖这些条件；
  - hook `HeadsUpTouchHelper.onInterceptTouchEvent/onTouchEvent` 与原生
    `startExpandMotion`：只在 HUN 行上识别到竖直向下拖拽且 `HeadsUpTouchHelper`
    原本会 intercept 时，阻止原生 `startExpandMotion`，把原始 DOWN 与触发 MOVE
    交给 `ControlCenterEventHandlerImpl.handleExpandEvent`，此后 MOVE/UP/CANCEL
    由 `NotificationPanelViewController$TouchHandler.onTouchEvent` hook 转发给
    控制中心并结束原生 HUN tracking（`endMotion` + `setTrackingHeadsUp(...,false)`）；
    点按、横向/向上滑动仍走原生 HUN；
  - 构建 `work/hun_pull_route_r60_build.log` 通过 `:app:testDebugUnitTest
    :app:assembleDebug`（含新增门控单测）；APK 安装重启（SystemUI PID 1503），
    无 FATAL；启动日志确认 `heads-up pull handler/gate/drag/touch handler` 四组
    hook 均 installed。待用户触摸复验。
- r60 回退（2026-12-30）：用户复验 r60（PID 1503）结果——从悬浮通知横幅向下拉无反应；
  悬浮通知存在时从状态栏下拉会停在有模糊但没有元素的界面。说明直接覆盖 `isPanelEnabled`
  与抑制原生 `startExpandMotion` 会破坏 HUN 拖动/展开原生交互，不能保留。已完整撤回
  r60：删除 `HeadsUpPullGate`、`HeadsUpPullRouter`、`HeadsUpPullGateTest`，并移除
  `MergeShadeModule` 中的 `HeadsUpPullRouter.install(...)` 与 `captureHandler(...)` 调用；
  代码恢复到 r59 行为。回退构建 `work/hun_pull_route_r60_revert_build.log` 通过
  `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 5802），
  无 FATAL，启动日志中 `heads-up pull` hook 数为 0。**该问题仍未修复**，复现日志为
  临时诊断产物，已清理；后续若再处理，需先解决 HUN 拖动与 `isPanelEnabled` 的耦合，
  不能直接覆盖原生 gate。
- r61（2026-12-30）按用户要求改为只接管状态栏下滑、不碰悬浮通知本身（已尝试并撤回，问题仍在）：新增
  `StatusBarHeadsUpGate` 与 `StatusBarHeadsUpRoute`，仅 hook
  `ControlCenterEventHandlerImpl.handleExpandEvent`（状态栏转发路径）在该次调用
  作用域内允许 `ControlCenterControllerImpl.isPanelEnabled()` 忽略 HUN 因子；
  保留 panelEnabled、keyguard/可展开、fading、充电动画、屏幕交互等其余原生条件。
  不 hook `HeadsUpTouchHelper`、不抑制 `startExpandMotion`、不 hook
  `NotificationPanelViewController$TouchHandler.onTouchEvent`，悬浮通知横幅、点按、
  横滑/上滑完全走原生逻辑。仅在“全状态栏控制中心”配置开启时生效。新增
  `StatusBarHeadsUpGateTest` 覆盖非 HUN 门控条件。构建
  `work/statusbar_hun_gate_r61_build.log` 通过 `:app:testDebugUnitTest
  :app:assembleDebug`；APK 安装重启（SystemUI PID 9075），无 FATAL，启动日志确认
  `status-bar heads-up expand hook installed` 与 `status-bar heads-up gate hook installed`，
  无任何 `heads-up pull` / HUN helper hook。待用户触摸复验。
- r61 结果与回退（2026-12-30）：用户复验仍进入原生通知中心。排查日志（临时，已清理）
  显示：第一次复验时 `MiuiShadeTouchHandlerImpl.handleExternalTouch` 确实进入
  `ControlCenterEventHandlerImpl.handleExpandEvent` 作用域，但 `dagger.Lazy.get()`
  为接口默认方法，反射查找失败（`NoSuchMethodException: get`）；补上接口查找后再次
  复验，`isPanelEnabled ... disableWhenHeadsUpShowing: true` 的原生日志仍出现，
  但模块作用域日志完全未出现，说明该次状态栏区域下滑没有进入 `handleExpandEvent`，
  而是被 `NotificationShadeWindowView` 的悬浮通知/通知栏触摸路径直接处理
  （HUN 行的触摸命中区在原生 `getChildAtPosition` 中以全宽参与判定，覆盖状态栏区域）。
  因此仅放行 `handleExpandEvent` 里的 `isPanelEnabled` 无法覆盖用户实际摸到的
  状态栏区域；要接管必须连 `NotificationShadeWindowView` 的触摸拦截也按起点是否在
  状态栏范围内分流，而 HUN 的命中区与状态栏区域重叠，无法做到严格“完全不碰 HUN
  触摸逻辑”同时接管整个状态栏。为避免只对少数位置生效的不一致行为，已完整撤回
  r61（删除 `StatusBarHeadsUpRoute`、`StatusBarHeadsUpGate`、其单测并移除 install
  调用），代码恢复 r59 行为。回退构建 `work/statusbar_hun_gate_r61_revert_build.log`
  通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 12855），
  无 FATAL，启动日志无 `status-bar heads-up` hook。**该问题仍未修复**；下一步若继续，
  需要用户确认接受“按状态栏区域分流、HUN 顶部与状态栏重叠的窄条归状态栏”的边界。
- r62（2026-12-30）用户接受“状态栏区域优先（含 HUN 重叠顶部窄条）”后再次尝试，随后
  用户质疑思路并决定停下，已完整撤回：方案为 `NotificationShadeWindowView.dispatchTouchEvent`
  状态栏高度内命中 HUN 行时直接喂 `ControlCenterEventHandlerImpl.handleExpandEvent`，
  同时放行该调用内 `isPanelEnabled`。调试日志确认用户下拉确实走
  `MiuiShadeTouchHandlerImpl.handleExternalTouch DOWN source=status_bar rawY≈16–27`，
  原生 `isPanelEnabled ... disableWhenHeadsUpShowing: true` 拒绝且本应可放行，但门控读取
  HUN 状态的反射遇到运行时混淆（`dagger.Lazy.get()` 找不到、运行期类名随机变化），
  还发现 `OverlayController` 的 full-status-bar 配置在窗口未 attach 时为默认 false。
  这些补丁是在对抗原生状态机而非接入它，多次出现门控放行/空白模糊/HUN 交互异常的风险。
  已删除 `StatusBarHeadsUpRoute`、`StatusBarHeadsUpGate` 及其单测、移除 install 调用，
  代码恢复 r59 行为。回退构建 `work/statusbar_hun_priority_r62_revert_build.log` 通过
  `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 26616），
  无 FATAL，启动日志无 `status-bar heads-up` hook。**问题未修复，实验停止**；后续若再做，
  应先确定单一触摸/状态所有权，不在原生 gate 上继续逐个打补丁。
- r63（2026-12-30）最终方案：复刻控制中心展开入口，直接走插件内容不碰 `isPanelEnabled` /
  HUN：新增 `StatusBarControlCenterEntry`，只 hook `MiuiShadeTouchHandlerImpl.handleExternalTouch`。
  当事件来源 `source == "status_bar"`、模块 `control_center_full_statusbar` 开启、设备已解锁且
  屏幕交互时，把整段状态栏手势（DOWN/MOVE/UP/CANCEL）直接转发给
  `ControlCenterContent.handleExpandTouchEvent(MotionEvent)`；这与原生
  `ControlCenterWindowViewImpl.handleExpandTouchEvent` 使用的插件展开入口一致
  （`handleMotionEvent(event, true)` → 主面板 TouchController），不经过原生
  `ControlCenterEventHandlerImpl.handleExpandEvent` 的 hot zone / `isPanelEnabled()` 门控，
  因此 HUN pinned 时依然能展开。配置通过 `ConfigBridge.fetch` 懒加载一次，避免 SystemUI
  重启后窗口未 attach 时 `OverlayController` 缓存仍为 false。没有 hook 任何
  `HeadsUpTouchHelper`、`startExpandMotion` 或 shade `TouchHandler`，悬浮通知卡片主体/
  点按/横滑仍是原生逻辑；HUN 与状态栏重叠的顶部区域按用户确认归状态栏。
  新增 `StatusBarControlCenterEntryTest` 覆盖 source/配置/锁屏/息屏条件。构建
  `work/statusbar_cc_entry_r63_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`；
  APK 安装重启（SystemUI PID 30368），无 FATAL。启动日志出现
  `status-bar control-center entry hooks installed`、`config fullStatusBar=true`、
  `direct expand touch event`；用户实测有悬浮通知时状态栏下拉后日志为
  `panel visible=true`、`panel appearance=true`，且用户确认“状态栏下拉打开模块面板，HUN 主体正常”。
  该问题修复完成。
- r64–r65（2026-12-30）控制中心打开后悬浮通知未收起：用户反馈 r63 后模块面板能打开，但 HUN 仍
  停留，因为直接走插件展开入口绕过了原生 HUN 流程，没有执行 `HeadsUpManager.unpinAll()`。
  r64 在 `StatusBarControlCenterEntry` 中取得状态栏 touch handler 的 `notificationTouchHandler.
  headsUpManager`，于第一次向下拖动超过 touch slop 时调用 `unpinAll()`，避免单纯点按状态栏误收起；
  但 r64 按接口类查找 `unpinAll()` 未找到，静默未执行。r65 改为在拿到实际 manager 实例后按运行时
  实现类查找并调用（`HeadsUpManagerImpl.unpinAll`）。构建 `work/statusbar_cc_entry_r65_build.log`
  通过 `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 994），无 FATAL。
  实测日志序：`direct expand touch event` → `unpin heads-up on downward pull` → `panel visible=true`
  → `panel appearance=true`；用户已确认“面板打开且 HUN 收起”。修复完成。
- r66（2026-12-30）移除失效边距检测与自定义：当前通知层左缘直接读取原生 `main_panel` 的实际右边距，
  标题/列表顶部偏移固定为 0，设置页“左边距 / 上边距 / 列表顶部缩进”、边距锁定、自动/手动检测与
  `right_margin_* / top_margin_* / list_top_inset_* / detect_requested / margin_*_at` 配置及回写协议
  均已不参与布局。已从 App 界面与引导页、`ConfigStore`（加载/导入时清理旧键，配置版本升至 5）、
  `ConfigProvider` / `ConfigBridge`、`OverlayController`（检测轮询、测量、回写及相关调试状态）与
  `NotificationOverlayView`（未再使用的偏移字段和测量 getter/setter）中删除；保留原生 `main_panel`
  动态定位与 `leftEdgeExtension`。构建 `work/remove_margin_detection_build.log` 通过
  `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 27792），无 FATAL；
  App 打开后设置页无任何边距输入/检测文案，配置文件确认为 `version: 5` 且旧边距字段已清理。
- r67（2026-12-30）组预览数量角标：按原生
  `NotificationChildrenContainerInjectorImpl.mGroupNumberFl` 补上经典 MIUI 组数量角标（不是已删除的
  AOSP `mOverflowNumber`/`+N`）。`ListMetrics` 从 SystemUI 读取原生尺寸/颜色
  （`notification_group_number_fl_size`=34dp、`notification_group_number_size`=18dp、
  数字 12dp、`notification_group_number_fl_margin_end/top`=-11dp）；`NotificationChildrenContainerPort`
  在组 APP 图标右上角增加定位框和数字 TextView，显示 `attachedChildren.size()`，仅在折叠且子项数 >1
  时可见，并随组图标共用展开/收起 alpha 与 Y 动画。`ChildDrawingOrderPort` 支持多个 overlay，
  角标绘制在组图标之上、组头之下。构建 `work/group_number_badge_build.log` 通过
  `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 3259），无 FATAL；
  无障碍树确认出现数量为 3、2 的 50×50px 角标节点；用户已确认折叠态数字正确、位置合适，
  展开时角标随组图标消失、收起后恢复。该功能完成。
- r68（2026-12-30）移除失效设置项与“重新运行引导”入口：`show_group_header_always` 当前无读取方；
  `show_app_name_on_long_press` 只写旧自绘行的 `rowTitleViews`，新原生模态副本不填充该表，开启后
  不会实际追加 APP 名；按用户要求删除两者及主设置页“引导/重新运行引导”整块。已同步删除
  `ConfigStore` 两个键及默认/读取、`ConfigProvider` 写入分支、`OverlayController` 读取与传递、
  `NotificationOverlayView` 字段/setter/`appendManageAppSuffix`/`rowTitleViews` 及未再使用的
  `makeReplySendButton`；旧键加入清理列表，配置版本升至 6。首次安装仍保留“权限检测 → 主设置页”
  流程，但无重新运行入口。构建 `work/remove_dead_settings_build.log` 通过
  `:app:testDebugUnitTest :app:assembleDebug`；APK 安装重启（SystemUI PID 9811），无 FATAL；
  App 重启后无障碍树确认其余设置正常、三个已删文案不存在，配置为 `version: 6` 且旧键已清除。
- r69（2026-12-30）发布版本更新：将 `app/build.gradle` 的版本改为 `versionName = 2.0.0`、
  `versionCode = 26123001`，`app/README.md` 同步版本；`CHANGELOG.md` 顶部新增 2026-12-30 的
  2.0.0 条目与 `versionName: 2.0.0` / `versionCode: 26123001` 版本行。构建
  `work/version_2_0_0_build.log` 通过 `:app:testDebugUnitTest :app:assembleDebug`；
  `aapt2 dump badging` 确认 APK 为 `2.0.0 / 26123001`，已安装并重启（SystemUI PID 13778），
  设备包信息确认 `versionCode=26123001`、`versionName=2.0.0`，无 FATAL。

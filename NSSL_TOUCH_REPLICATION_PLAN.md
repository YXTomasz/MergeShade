# NSSL 触控结构复刻计划

日期：2026-12-26

状态：**阶段 6 清理完成并通过用户最终触摸验收（含组展开触摸/玻璃修正）**
（2026-12-26）。本文件整理原生 `NotificationStackScrollLayout`（下称 NSSL）
触控部分的反编译结论、目标范围、当前实现与原生之间尚未消除的差异，以及分步实施计划。

权威依据：
- `AGENTS.md`
- 设备 `MiuiSystemUI.apk` 反编译（`work/notif_center_decomp/` 下的
  `NotificationStackScrollLayout.java`、
  `NotificationStackScrollLayoutController_bad.java`、
  `NotificationStackScrollLayoutInjector.java`、
  `NotificationPanelViewController_bad.java`、
  `NotificationShadeWindowView_bad.java`、
  `QuickSettingsControllerImpl.java`、
  `ShadeSwitchControllerImpl.java` 等）
- 2026-12-26 的设备 UI dump 及实际 `NotificationOverlayView` / `BounceScrollView` /
  `NotificationStackHostPort` 代码

## 1. 目标与边界

目标不是继续给 `NotificationOverlayView.dispatchTouchEvent` 增加特例，而是把 NSSL 的：

- 触控状态字段；
- 事件拦截/消费顺序；
- 空区点击、侧边空区、列表滚动、越界；
- 手势归属锁；
- 必要时向 Panel 层传导空区拖动/横向切页；

按原生分支和调用顺序移植进 MergeShade，接到当前已有的通知树和布局 port 上。

约束：

- 不改变当前通知列表、标题栏和右侧控制中心的布局位置与视觉结果。
- “复刻完成”以原生字段、分支、顺序和状态含义已接入为准，不以截图看起来相似为准。
- 不直接实例化原生 NSSL：它的子项要求是原生 `ExpandableView`/`ExpandableNotificationRow`；
  MergeShade 的子项是 `TreeRow`。应移植原生逻辑，不能为了省事退回自绘近似。
- 所有实际触摸/滑动测试由用户完成，不接受用 adb 模拟手势作为验证。
- 不修改版本号、CHANGELOG、Release。

### 1.1 旧触控逻辑的处理原则

结论：**不先裸删，但也不长期保留双轨；在新结构接管的同一个改动里删除旧分支。**

- 旧逻辑在迁移期间是行为对照物，也是尚未完成的新结构缺失时的唯一工作实现；
  一开始就删掉会让滚动、空区点击、滑删等多项功能在整个迁移期间不可用，无法逐项回归。
- `BounceScrollView` 不是 NSSL 专用类：`MainActivity` 的设置页/预览也用它。
  只能删除/停用它在通知列表上为 NSSL 所有权写的分支
  （如 `nsslVerticalOwner` 的裁决职责），不能删通用滚动/越界能力。
- 采用垂直切片替换：
  1. 新 port 先独立完成，单测覆盖；
  2. 接上真实事件路由；
  3. **同一个改动中**删掉被替换的旧判定分支，确认没有第二个地方仍在修改同一状态；
  4. 构建、安装、用户测试。
- 完成后的默认代码路径中不保留“新失败就自动回退旧实现”的双轨开关；
  需要回退时使用版本控制/备份，而不是运行时保留两套触控状态机。
- 优先删除的旧入口是：`NotificationOverlayView.dispatchTouchEvent` 中
  `isShortListBlankArea` / `blankTapCandidate` / `blankRightSwipeCaptured` 的空区判定，
  `BounceScrollView.onInterceptTouchEvent` 的 `nsslVerticalOwner` 纵向 owner 判定，
  以及 `TreeRow` 中与迁移目标重叠的 swipe/press 状态；删除必须等对应新路径接管。

## 2. 原生结构

原生通知中心（普通展开态）的大致层级：

```text
NotificationShadeWindowView（legacy_window_root）
├─ scrim_behind / scrim_notifications / scrim_front 等
├─ shared_notification_container
│  ├─ shade_background
│  └─ notification_stack_scroller   → NotificationStackScrollLayout
│     ├─ 通知行、分组行、HeadsUp 行（ExpandableView）
│     ├─ mEmptyShadeView
│     └─ mFooterView
├─ notification_panel
│  └─ notification_container_parent → QS frame / NotificationPanelView 内容
├─ shade_header_container
└─ keyguard 相关容器
```

实际触摸相关层次不是只有 NSSL：

| 层级 | 主要类 | 作用 |
|---|---|---|
| 窗口根 | `NotificationShadeWindowView` / `NotificationShadeWindowViewController` | 状态栏热区、AOD、DynamicIsland、快捷方式、bouncer、DragDown、控制中心热区等最外层拦截；先于普通子 View 分发 |
| 页面 | `NotificationPanelView` / `NotificationPanelViewController.TouchHandler` | 整页展开/收起的拖动、QS 拦截、顶部区域、空区拖动、横向切页交接 |
| 通知列表 | `NotificationStackScrollLayout` + `NotificationStackScrollLayoutController.TouchHandler` | 列表滚动、越界、空区点击、列表子项手势的拦截顺序 |
| 列表 helper | `NotificationStackScrollLayoutInjector` | `sideEmptySpaceClicked`、`isInScrollableRegion`、MIUI 的滑动状态 |
| 横向切页 | `ShadeSwitchControllerImpl` / `NotificationShadeWrapper` | 通知中心 ⇄ 控制中心的左右切页 |
| 顶部 QS | `QuickSettingsControllerImpl` | QS 展开区域及从顶部起手的手势归属 |

`SharedNotificationContainer` 本身没有触控方法；它只是视觉容器。  
`NotificationStackScrollLayout` 是 `ScrollView` 子类，但它的滚动、越界、回弹和点击状态机几乎全是
原生自己接管，不应按普通 `ScrollView` 的默认行为理解。

## 3. 原生触控逻辑

### 3.1 NSSL 的触控入口和状态

入口：

```text
NotificationStackScrollLayout.onInterceptTouchEvent(ev)
  → NotificationStackScrollLayoutController.TouchHandler.onInterceptTouchEvent(ev)

NotificationStackScrollLayout.onTouchEvent(ev)
  → NotificationStackScrollLayoutController.TouchHandler.onTouchEvent(ev)
```

`TouchHandler.onInterceptTouchEvent` 在 DOWN 时重置本手势状态，然后：

1. 先调用 `NSSL.handleEmptySpaceClick(ev)`；
2. 再看 `NotificationGuts` / 长按视图 / `NotificationSwipeHelper`；
3. 再看 `ExpandHelper`（通知行下拉展开）；
4. 再看 `NSSL.onInterceptTouchEventScroll(ev)`（列表纵向拖动）；
5. 最后再根据 `SwipeHelper` 的结果决定是否 intercept。

`TouchHandler.onTouchEvent` 的顺序也是：

```text
handleEmptySpaceClick
→ 长按/菜单/权限行为
→ ExpandHelper
→ SwipeHelper
→ onScrollTouch
```

NSSL 与它相关的状态至少包括：

- `mTouchIsClick`
- `mIsDownInPanel`
- `mIsBeingDragged`
- `mActivePointerId`
- `mInitialTouchX/Y`、`mLastMotionY`、`mDownX`
- `mExpandedInThisMotion`
- `mOnlyScrollingInThisMotion`
- `mDisallowScrollingInThisMotion`
- `mDisallowDismissInThisMotion`
- `mScrolledToTopOnFirstDown`
- `mTouchSlopExceeded`
- `mTouchBeyondStackingBottom`
- `mTouchDiscardedByNumState`
- over-scroll 的 top/bottom amount 与 `customOverScrollBy`

Panel 层另外使用：

- `mTouchStartedInEmptyArea`
- `mInitialExpandX/Y`
- `mInitialOffsetOnTouch`
- `mExpandedHeight`
- `mTouchSlopExceeded`
- `mPanelClosedOnDown`、`mCollapsedAndHeadsUpOnDown`
- `mAnimatingOnDown`
- `mIsPanelCollapseOnQQS`
- `mTouchHeaderArea`、`mDismissViewArea`
- `allowParentInterceptSwitchEvent`

### 3.2 卡片外点击：`handleEmptySpaceClick`

NSSL 的 `TouchHandler.onInterceptTouchEvent` 和 `onTouchEvent` 都会调用
`NotificationStackScrollLayout.handleEmptySpaceClick(ev)`。

它区分：

**A. `isBelowLastNotification(x, y)`**

- 从底向上遍历可见子 View；
- 用 `actualHeight - max(clipBottomAmount, bottomOverlap)` 算可见底边；
- `mFooterView` 有单独的 `mContent` 可点击矩形；
- `mEmptyShadeView` 按空区间处理；
- 最后兜底判断 `y > getStackTranslation() + getTopPadding()`。

**B. `sideEmptySpaceClicked(rawX, initialY)`**（`NotificationStackScrollLayoutInjector`）

在 `y > topPadding + stackTranslation` 的前提下，x 满足以下任一条件即算侧边空区：

- `x < NSSL.getX() + getSidePadding()`
- `x > NSSL.getX() + getWidth() - getSidePadding()`

所以“卡片外”不仅包括最后一条通知下方，也包括 NSSL 内部的左右侧边留白。  
**卡片之间的 y 方向间隙仍算内容区间**：因为下面还有子项，`isBelowLastNotification` 会返回 false。
注意区分：侧边留白会被 `sideEmptySpaceClicked` 判为**点击空区**，但下面 Panel 层的
`isInContentBounds` 用的是 NSSL 完整宽度（包含 `sidePadding`），不会扣除侧边留白。

`handleEmptySpaceClick` 的状态规则：

- DOWN：若 start 在空区，不设置 `mIsDownInPanel`；否则 `mIsDownInPanel=true`。
- MOVE：若位移超过 touchSlop，`mTouchIsClick=false`（回到原位也不算点击）。
- UP：只有同时满足下列条件才回调 `mOnEmptySpaceClickListener`：
  - 不是 `KEYGUARD`；
  - `mTouchIsClick` 仍为 true；
  - `mIsDownInPanel` 为 false；
  - 起手点仍在最后一条通知之下或侧边留白。

回调落到 `NotificationPanelViewController.onEmptySpaceClick(x, y)`：

- 普通通知状态（`SHADE`）下，在没有 fold 页面时通过 `boostRunnable(1)` 调
  `getPanelViewController().collapse(1.0f, false)`；
- `SHADE_LOCKED` 下先关 QS 再转 `KEYGUARD`；
- `KEYGUARD` 下走人脸认证/锁屏点击相关逻辑，不按普通收起处理。

`isInContentBounds` 是 Panel 层用的“是否在内容矩形内”版本，大致为：

- x 在 NSSL 水平范围内（**包含 sidePadding**，侧边留白不算这里的空区）；
- y 不超过 `stackingBottom`；
- `!isBelowLastNotification(x, y)`；
- KEYGUARD 时还要求 y 不小于 `scrollableRegion` 的起始值。

Panel 在 DOWN 时用 `mTouchStartedInEmptyArea = !isInContentBounds(x, y)` 记录手势起手区域。

### 3.3 列表滚动入口

`NotificationStackScrollLayout.onInterceptTouchEventScroll`：

- 需要 `mScrollingEnabled`（或 fold 页面显示）；
- DOWN 时缓存 `isDownInScrollableRegion = isInScrollableRegion(ev)`；
- `isInScrollableRegion` 先判断 `scrollableRegion.first + scrimTopPadding < scrollableRegion.second`，
  再判断 y 是否落在 `[scrollableRegion.first, scrollableRegion.second]`（`scrimTopPadding`
  只参与前一个“区间是否够高”的判断，不加到最终阈值上）；
- 另外要求 `getChildAtPosition(x, y) != null` 才设置 active pointer 和拖动候选；
- DOWN 不在可滚动区或没命中子项时，不启动 NSSL 滚动；
- MOVE 时纵向位移超过 touchSlop 且 `|dy| > |dx|`，经
  `setIsBeingDragged(true)` 进入拖动；`onScrollTouch` 负责具体滚动和越界。

`onScrollTouch` 中：

- 通过 `getOwnScrollY()`、`getScrollRange()` 更新滚动；
- 前面是 overScroll/回弹；顶部越界的 fling 有 `mScrolledToTopOnFirstDown` 门槛；
- 底部越界通过 `overScrollUp()` / `customOverScrollBy()` /
  `setOverScrollAmount(..., bottom)` 进入底部 over-scroll 和回弹；
- UP 时根据速度、当前位置、overScroll 状态做 fling 或 springBack。

### 3.4 手势归属锁：本段最关键的结构

这是“同一手指连续上滑/拉回”行为的核心。
以下先限定为**从列表内容区域起手**（`mTouchStartedInEmptyArea == false`）的情况；
从空区/标题区起手走 3.5、3.6 的 Panel 层路径。

NSSL 开始拖动时会调用：

```java
setIsBeingDragged(true)
  → requestDisallowInterceptTouchEvent(true)
```

`setIsBeingDragged(true)` 同时会 `cancelLongPress()` 和清理已展开菜单。
`requestDisallowInterceptTouchEvent(true)` 使父层在本段手势剩余期间不能再 intercept，
直到本次 UP/CANCEL。

事件顺序的关键：

1. DOWN 之后，父层 `TouchHandler.onInterceptTouchEvent` 先于 NSSL 的 MOVE 处理。
2. 第一次超过 touchSlop 的 MOVE：
   - 若 **DOWN 时列表已在底部，并且首个有效纵向位移是向上**
     → `canCollapsePanelOnTouch()` 成立（或 MIUI
     `NotificationPanelViewControllerInjector.handleCollapseState()` 返回 true）
     → 父层 `startExpandMotion(...)`，进入 Panel/ExpandController 路径；
   - 否则 → 父层不 intercept，NSSL 处理 MOVE 并 `setIsBeingDragged(true)`，
     从此 `requestDisallowInterceptTouchEvent(true)` 锁住本段手势。
3. NSSL 已取得所有权后，即使之后滚到列表底部，父层也收不到 intercept 机会；
   多出的上移量留在 NSSL 的 `onScrollTouch` → **底部 over-scroll**，
   不会转交 ExpandController。

由此得到精确规则：

> **只有 NSSL 尚未取得本次手势纵向拖动所有权之前，若列表已经在底部且首个有效位移向上，
> 才把这次手势交给 Panel/ExpandController。  
> 一旦 NSSL 已 setIsBeingDragged(true) 并 disallow intercept，本段手势直到 UP/CANCEL 都属于 NSSL；
> 到列表底部后的多余上移走底部 over-scroll，不再转成收起。**

补充：

- DOWN 时在底部，但第一次有效位移是向下（滚回列表上方）或横向：
  NSSL/卡片先取得手势，之后即使同一手势里反向向上到列表底部，也只是 NSSL 的底部 over-scroll，
  不会触发收起；
- 需要下一次新的 DOWN（并满足底部 + 向上起拖）才会再有机会进入收起；
- 所以“DOWN 时在底部”是行为上的必要条件，但实际实现不是单独存一个
  `scrolledToBottomOnFirstDown` 布尔值，而是通过 `requestDisallowInterceptTouchEvent`
  让父层之后真的没有机会 intercept。
- 当前原生实现只有顶部用的 `mScrolledToTopOnFirstDown`；没有对应的底部 first-down 字段，
  不要凭空制造一个。

### 3.5 向上收起与进度

父层决定从底部向上收起后：

```text
NotificationPanelViewController.TouchHandler.onInterceptTouchEvent
  → startExpandMotion(...)
```

进入 Panel 的 `onTouchEvent` 后，每个 MOVE 会更新展开高度，并驱动：

- `NotificationPanelExpandController.expandHeight`
- `trackingInternal`
- `appearance`（跨过阈值时）
- `MiuiNotificationPanelAnimControllerImpl` 的展开/可见动画
- `NotificationPanelExpansionAnimator` / `NotificationPanelStretchAnimator`
- `NotificationPanelBlurAnimator`
- `notifyExpandHeightChanged(...)`

不是只在 UP 时发一个 collapse 命令。UP 时按速度进入收尾（fling/回弹/保持）。

插件控制中心（`ControlCenterWindowViewImpl`）对应的是：

```text
MainPanelTouchController.handleMotionEvent(...)
  MOVE → ControlCenterExpandController.onExpandChange(deltaY, ...)
  UP   → onExpandFinish(velocityY)
```

因此 MergeShade 不应再写一套收起高度/阈值/弹簧；应把连续进度交给当前页面已有的
ExpandController。根据挂载位置，可能是：

- 系统原生通知中心页：`NotificationPanelExpandController`
- 当前插件的 `ControlCenterWindowViewImpl`：`ControlCenterExpandController`

不能二选一混淆，也不能在 hold/finish 时再新建一个。

### 3.6 横向切页和顶部区域

卡片外横向拖动还有单独通道：

- 读手势起手区域：`mTouchStartedInEmptyArea`、`touchHeaderArea`、`dismissViewArea`；
- 横向位移超过 touchSlop 且大于纵向位移时，`allowParentInterceptSwitchEvent=true`；
- `ShadeSwitchControllerImpl` 依据 `NotificationShadeWrapper`
  的允许标记切换通知中心 ⇄ 控制中心。

顶部 QS 区域在 Panel 的 TouchHandler 中先由
`QuickSettingsControllerImpl.shouldQuickSettingsIntercept(...)` 判断；
QS 展开时 QS 区域和 QS 起手拖动优先归 QS。

根 `NotificationShadeWindowView` 还会在普通子 View 分发前做窗口级拦截
（AOD、DynamicIsland、快捷方式、bouncer、控制中心热区、DragDownHelper 等）。

### 3.7 其它 NSSL 门控

- `NotificationStackScrollLayout.dispatchTouchEvent` 开头：
  `mTouchBeyondStackingBottom`（DOWN 在 stackingBottom 之下时丢弃整段手势）；
- NumState 下 `mTouchDiscardedByNumState`：只有焦点通知/媒体 header 范围可触；
- `NotificationGutsManager` / `NotificationGuts`、长按视图可能先于滚动消费事件；
- `ExpandHelper`、`NotificationSwipeHelper` 是原生列表内卡片手势路径；
- `NotificationDismissViewController` 的 dismiss 区域也会参与 Panel 层的
  `dismissViewArea` / 横向切页逻辑。

这些不是“空白区域”的替代实现，必须在 TouchHandler 的分支顺序中保留位置。

### 3.8 堆叠组（group）的触控归属

堆叠组不是 NSSL 里的一个“特殊空白区域”，也不是由 `NotificationChildrenContainer` 自己处理触摸。
原生 `NotificationChildrenContainer` 没有 `onInterceptTouchEvent` / `onTouchEvent` 触控实现；
它负责子行的添加、布局、展开分数和变换，触摸由行与 NSSL 外层处理。

原生堆叠组的交互入口是 `ExpandableNotificationRow`：

- 顶层摘要行仍是 `ExpandableNotificationRow`，点击由 `ExpandableNotificationRow$1.onClick(View)` 处理；
- `mIsBundle` 分组分支会：
  - 标记 `groupExpansionChangingPending`；
  - 添加 pre-draw 检查；
  - 设置 `mGroupExpansionChanging = true`；
  - 调用 `onGroupExpansionAnimationChanged(true)`；
  - 通过 `GroupExpansionManagerImpl.isGroupExpanded(entry)` 判断当前分组是否展开；
  - 调 `StatusBarNotificationPresenter.onExpandClicked(row, entry, !expanded)`；
  - 调 `setUserExpanded(!expanded, true)`；
- `GroupExpansionManagerImpl.setGroupExpanded(entry, ...)` 更新 expanded groups，并通知
  `OnGroupExpansionChangeListener`；监听方再触发 `setChildrenExpanded(...)`、布局/动画状态更新；
- 分组内的子行同样是 `ExpandableNotificationRow`，有自己的
  `isChildInGroup()` / `isGroupExpanded()` 判断和行触摸；
- NSSL 的 `NotificationSwipeHelper` / `ExpandHelper` 仍把“整条分组行”当作一个
  `ExpandableView` 子项；分组内部是展开还是收起，不等于 NSSL 的滚动/空区判定。

因此：

- 只迁移 NSSL 外层 TouchHandler，**不包含堆叠组内部触控**；
- 堆叠组的点击展开/收起、组头点击、展开子行点击、组内按压/长按/横滑都必须按行级结构另行迁移；
- `TreeRow` 当前的 `onGroupHeaderClick`、`isTouchInsideExpandedChild`、
  `isTouchInsideGroupCollapseButton`、`isInsideExpandedHeaderBand`、组 press 状态等
  都属于自写行级触控，不能算作已复刻；
- 在堆叠组迁移前，不能把当前 NSSL 移植称为“通知中心触控完整复刻”。

## 4. MergeShade 当前实现与原生差异

当前实现尚未搬运 NSSL 的 TouchHandler；下列差异都是待消除项，除非明确标为“适配差异”。

| 项目 | 原生 | 当前 MergeShade | 处理方向 |
|---|---|---|---|
| 触控归属 | NSSL `TouchHandler` + Panel `TouchHandler` 的 intercept 顺序 | `NotificationOverlayView.dispatchTouchEvent`、`BounceScrollView.onInterceptTouchEvent`、`TreeRow.onInterceptTouchEvent/onTouchEvent` 三处各自判断 | 合并为 NSSL 端口的状态机，其他层只提供受控回调 |
| 触控状态字段 | `mTouchIsClick`、`mIsDownInPanel`、`mIsBeingDragged` 等 | 不存在，只有 `blankTapCandidate`、`blankGestureCandidate`、`swipeTracking` 等局部字段 | 新增统一 NSSL 状态；移除对应旧局部判定 |
| 空区判定 | `isBelowLastNotification` + `sideEmptySpaceClicked`，看实际最后可见子项和侧边留白 | `isShortListBlankArea(rawY)`：只适用于列表无滚动余量；不识别 NSSL 侧边留白 | 改为原生两个 helper |
| 空区点击门 | DOWN 在空区、MOVE 未超 slop、UP 才触发；`mIsDownInPanel` 区分内容内起手 | DOWN 在区域内、`scrollView.canScrollVertically(1)` 等限制；`blankTapCandidate` 在 UP 时收起 | 由 NSSL `handleEmptySpaceClick` 统一管理 |
| 纵向滚动入口 | `onInterceptTouchEventScroll`：起手必须在 `scrollableRegion`，每个 DOWN 缓存；还要命中子项；`onScrollTouch` 滚动/越界 | `BounceScrollView.onInterceptTouchEvent`：`nsslVerticalOwner` + `super` + 自己的 slop 判断；`onTouchEvent` 自行 fling/overscroll | 保留 `BounceScrollView` 只作滚动执行器，纵向 owner/门槛移到 NSSL port |
| 手势归属锁 | `setIsBeingDragged(true)` 时 `requestDisallowInterceptTouchEvent(true)` | `BounceScrollView` 在 MOVE slop 过了后自行 intercept；`TreeRow` 也会 requestDisallow | 引入 NSSL owner 锁；与父层 handoff 互斥 |
| 从列表到收起 | 起点底部 + 首次有效上移 → Panel 层 intercept → ExpandController 进度 | 当前 UP 后 `DataStore.collapsePanels()`；没有随手指的 progress | 由 NSSL 决定是否交给现有 ExpandController，MOVE 连续传增量 |
| 底部 over-scroll | NSSL 已取得所有权后，到列表底部多出的上移走 `customOverScrollBy` / bottom over-scroll | `BounceScrollView` 自己一套 `overScroll`、fling 弹簧与 `customOverScrollBy` 语义近似 | 用 NSSL 的滚动/越界状态机替换；不能再“滚到底就收起” |
| 横向切页 | `mTouchStartedInEmptyArea`/header/dismiss + `allowParentInterceptSwitchEvent` → `ShadeSwitchControllerImpl` | `blankRightSwipeCaptured` 只从 `isShortListBlankArea` 起手，UP 后 `onSwitchToNotificationCenterRequested` | 按原生空区/header/dismiss 起手 + 横向 slop 规则，再接原生 ShadeSwitch |
| 卡片/堆叠组手势 | 行级 `ExpandableNotificationRow`（组点击/`toggleExpansionState`、`GroupExpansionManager`）、`NotificationSwipeHelper`、`ExpandHelper`、`NotificationGutsManager` 等 | `TreeRow` 自写按压/长按/横滑删除、`onGroupHeaderClick`、组内展开子行触摸判断 | NSSL 外层稳定后按行级搬；未搬之前必须标为差异，不能称为完整复刻 |
| 顶部/QS | `QuickSettingsControllerImpl.shouldQuickSettingsIntercept` 等优先 | overlay 全区域自行分发，顶部 QS 边界不清 | 接回原生 Panel/QS 的优先级；至少不能抢 QS 区域 |
| 根窗口门控 | `NotificationShadeWindowView` 多层拦截 | `MergeShadeModule` hook 对 overlay 内触摸绕过原生 intercept | 保持外层既有路径，但在 handoff 时不能在 `shouldBypassNativeIntercept` 上重复拦截 |
| 类型来源 | 原生 `ExpandableNotificationRow`/`NotificationEntry` | `TreeRow`/`DataStore.Item`/`StackNodePort` | 允许的类型适配；只改类型绑定，不能改分支语义 |
| 布局引擎 | NSSL + `StackScrollAlgorithm` | `StackScrollAlgorithmPort` / `StackViewStatePort` / `StackAmbientStatePort` / `NotificationStackHostPort` | 保留已有 port；为其提供原生判定所需的当前几何数据 |
| 左侧扩展区域 | 原生侧边留白在 NSSL 内部（约 14dp）；不存在额外屏幕最左带 | overlay 已扩到 x=0，root 左 padding 维持内容 x=72；新建 0..72 带位于 `BounceScrollView` 之外 | NSSL port 的空区/侧边判据必须覆盖该带；之前明确“暂不加逻辑”，开始实施时需同步调整 |

## 5. 要复刻的逻辑（按优先级）

### R1：NSSL 状态与谓词

- `isBelowLastNotification(x, y)`
- `sideEmptySpaceClicked(rawX, y)`
- `isInContentBounds(x, y)`（Panel 使用）
- `isInScrollableRegion(ev)` / `isDownInScrollableRegion`
- `handleEmptySpaceClick(ev)`
- `mTouchIsClick`、`mIsDownInPanel` 生命周期
- `mExpandedInThisMotion`、`mOnlyScrollingInThisMotion`、
  `mDisallowScrollingInThisMotion`、`mDisallowDismissInThisMotion`
- `mScrolledToTopOnFirstDown`（只用于顶部 over-scroll 门槛，不用于底部）

### R2：NSSL TouchHandler 的顺序

按原生优先级接入：

1. `handleEmptySpaceClick`
2. Guts / 长按视图 / `NotificationSwipeHelper` 的 intercept / touch
3. `ExpandHelper`
4. `onInterceptTouchEventScroll` / `onScrollTouch`
5. swipe helper 后续判定

不能因为当前只跑通知列表就先把空区点击放到最后，也不能让 `BounceScrollView` 抢在它之前改状态。

### R3：滚动/越界

- DOWN 缓存 scrollable region；
- 命中子项才允许开始滚动；
- MOVE 过 slop 后进入 `mIsBeingDragged`；
- `onScrollTouch` 更新 `mOwnScrollY`、range、top/bottom over-scroll；
- `overScrollUp` / `customOverScrollBy` / `setOverScrollAmount` 的回弹；
- UP 按速度进行 fling/springBack；
- 用 `mScrolledToTopOnFirstDown` 保留顶部 QS over-scroll 门槛。

### R4：手势归属与 ExpandController 交接

必须实现原生 `requestDisallowInterceptTouchEvent(true)` 的等价语义：

- `nssOwnsGesture` 或等价 owner 锁；
- 一旦 NSSL 取得手势，本次手势直到 UP/CANCEL 都不允许再切换到 Panel collapse；
- 起手在底部且首个有效上移由 Panel 层在 NSSL 取得拖动前接管；
- 接管后每个 MOVE 的增量交给当前页已有 ExpandController；UP 用
  `onExpandFinish(velocityY)`，CANCEL 走取消/回弹；
- 不在本流程内自写新的阈值、弹簧、进度曲线或 `ValueAnimator`。

### R5：Panel 层的空区拖动

- `mTouchStartedInEmptyArea = !isInContentBounds(x, y)`；
- 纵向超过 slop 且大于横向位移；
- `canCollapsePanelOnTouch()` 或空区起手等条件成立时进入 `startExpandMotion`；
- 从卡片内容上起手时不抢 NSSL 的滚动/行手势。

### R6：横向切页与顶部优先级

- 空区/标题/dismiss 区域起手横向拖动时，`allowParentInterceptSwitchEvent` 语义；
- 接 `ShadeSwitchControllerImpl` 的切换逻辑；
- QS 顶部区域仍优先由 `QuickSettingsControllerImpl.shouldQuickSettingsIntercept` 判定。

### R7：卡片/堆叠组内的其它触摸

- `NotificationSwipeHelper` 的横向滑删；
- `ExpandHelper` 的行展开；
- `NotificationGutsManager` 的菜单/长按路径；
- 堆叠组：`ExpandableNotificationRow` 点击 → `toggleExpansionState` /
  `GroupExpansionManagerImpl.setGroupExpanded` → 通知监听方更新
  `NotificationChildrenContainer` 与子行状态；组内子行仍按 `ExpandableNotificationRow` 行级触控处理。

这些必须排在原生顺序里；未搬前只能标记为“未复刻”。不能把现在 `TreeRow` 的自写手势
称为原生 NSSL 触控已完整复刻。

## 6. 分步骤计划

### 阶段 0：基线与边界（当前）

交付：
- 本文件；
- 原生反编译文件和关键方法路径列表；
- 当前 MergeShade 触控入口与旧实现清单。

验收：
- 明确 R1–R7、已知差异和保留的适配差异；
- 未改任何运行行为，不重新安装。

### 阶段 1：新建 NSSL 触控状态/谓词 port

建议新建 `NotificationStackTouchPort`（名字可调整，语义必须是 NSSL TouchHandler 的 port）。

工作：
- 从 `NotificationStackScrollLayout` / `NotificationStackScrollLayoutInjector` 逐项搬：
  - `mTouchIsClick`、`mIsDownInPanel` 等状态字段；
  - `handleEmptySpaceClick`；
  - `isBelowLastNotification`；
  - `sideEmptySpaceClicked`；
  - `isInContentBounds`、`isInScrollableRegion`；
  - `onInterceptTouchEventScroll` 的判定；
- 通过当前节点树接口取得：实际 y、高度、clip 信息、可见性、`topPadding`、
  `stackTranslation`、`stackingBottom`、`scrollRange`、`mOwnScrollY`、`scrollableRegion`。
- 为纯函数写 JVM 单元测试：
  - 最后一条通知之下 / 之间 / 之上；
  - 左右 side gutter；
  - DOWN 在内容内时不应触发空区点击；
  - 超过 slop 不算点击；
  - `isInContentBounds` 与 `isBelowLastNotification` 的关系。

验收：
- 单测通过；
- 新 port 未接管真实触摸前，不改变现有行为；
- 不依赖 Reflection 以外的新原生对象；不实例化原生 NSSL。

### 阶段 2：替换旧空区点击与滚动入口

工作：
- `NotificationOverlayView.dispatchTouchEvent` 不再自行计算
  `isShortListBlankArea` / `blankTapCandidate` / `blankRightSwipeCaptured`，
  改为把事件交给 NSSL 触控 port；
- `BounceScrollView.onInterceptTouchEvent` 的 `nsslVerticalOwner` 判定退出所有权决策，
  只保留滚动执行、动画和 layout 所需能力；
- 先接：
  - `handleEmptySpaceClick`；
  - `onInterceptTouchEventScroll` / `onScrollTouch` 的纵向 owner 入口；
  - `BounceScrollView` 的滚动/越界被 NSSL port 状态驱动；
- 对齐原顺序，但阶段 2 可先保留现有的 swipe/expand 触发点，明确标为临时适配。

验收（用户实际操作）：
- 短列表/长列表下方或侧边留白单击 → 收起（与原生空区点击门一致）；
- 顶部 QS / 标题按钮点击不受影响；
- 普通列表拖动滚动正常，松手 fling 正常；
- 到边界 over-scroll 回弹仍在；
- 当前布局位置、视觉不变化。

### 阶段 3：手势归属锁、底部 over-scroll、向 ExpandController 交接

工作：
- 实现 `nssOwnsGesture` 等价的锁：
  - NSSL 开始拖动后，后续 MOVE 不能再转给 Panel；
  - `requestDisallowInterceptTouchEvent(true)` 的父层语义要在当前宿主内等价实现；
- 实现“底部 + 首次有效上移”进入 Panel/ExpandController 的条件；
- 把 MOVE / UP / CANCEL 连续传给当前页面已有的 ExpandController；
- 保证：
  - 起手不在底部 → 滚到底后的多余上移只走底部 over-scroll；
  - 起点底部 + 首个有效方向向下/横向 → NSSL/卡片取得手势，之后反向不回收起；
  - 已交给 ExpandController 的本段手势不还给 NSSL；
  - 底部 over-scroll 的回弹和 NSSL 的 fling 未被旧 `BounceScrollView` 同时处理。

验收（用户实际操作）：
- 列表在底部时向上滑：开始有收起进度，随手指变化，松手按速度收尾；
- 列表在中间开始向下滑到底后继续上滑：先列表滚动，到底后是底部越界拉伸，不收起；
- 底部起手先往下再反向向上：仍属于列表手势，不收起；
- 反向时没有跳变、双动画或两套 over-scroll 叠加。
- 记录 `MergeShade` 日志与用户操作时间，确认无重复事件处理。

### 阶段 4：Panel 级空区拖动、顶部/QS、横向切页

工作：
- 搬 `NotificationPanelViewController.TouchHandler` 中与空区拖动相关的：
  `mTouchStartedInEmptyArea`、`canCollapsePanelOnTouch`、slop/方向、
  `startExpandMotion` 前置状态；
- 空区/header/dismiss 的横向切页交接；
- 接 `QuickSettingsControllerImpl.shouldQuickSettingsIntercept` 和
  `ShadeSwitchControllerImpl`，不得让 overlay 吞掉顶部 QS 区域；
- 校验 `shouldBypassNativeIntercept` 与 `containsRawPoint`（现在包含新增左带）的交互；
  不能在交接后重复拦截或漏放。

验收（用户实际操作）：
- 空白处/侧边留白/未覆盖的顶部区域行为与原生一致；
- 横向空白滑动可以切到通知中心/控制中心，卡片横滑仍只是行手势；
- 顶部 QS 和状态栏手势不被异常抢走；
- 新增 0..72 左侧带的行为明确（是侧边空区，或显式标注被保留的差异）。

### 阶段 5：卡片/堆叠组手势并入同一 TouchHandler 顺序

工作：
- 将 `TreeRow` 现有按压/长按/横滑删除接到 NSSL TouchHandler 的顺序里；
- 堆叠组另行按行级结构搬：
  - `ExpandableNotificationRow$1.onClick` 的 `mIsBundle` 分支；
  - `toggleExpansionState` / `setUserExpanded` / `GroupExpansionManagerImpl.setGroupExpanded`；
  - `GroupExpansionManagerImpl` 的 `OnGroupExpansionChangeListener` →
    `setChildrenExpanded`、`NotificationChildrenContainer` 布局/展开更新；
  - 组内子行的 `ExpandableNotificationRow` 按压、长按、点击与横滑；
- 对照 `NotificationSwipeHelper`、`ExpandHelper`、`NotificationGutsManager`
  的原生 intercept/touch 顺序与先决条件；
- 若某分支依赖原生对象过重（如通知菜单、HeadsUp、Modal），先记录具体缺口，
  不自行用近似代码替代；未迁移前不能宣称本阶段完成。

验收：
- 横滑/长按/菜单/点击在切换后的优先级下不互相抢；
- 堆叠组点击/组头/子行/收起按钮的触控与展开状态同原生：组点击切换展开；
  子行点击不进整个组的展开切换；横滑组行是整组行手势；
- 原列表动画、组展开和 modal 保持通过；
- 本阶段未迁分支明确列入“未复刻”。

### 阶段 6：清理旧实现并收尾

工作：
- 删除或停用被淘汰的旧状态/分支：
  `isShortListBlankArea`、`blankTapCandidate`、`blankRightSwipeCaptured`、
  `nsslVerticalOwner` 等——只有确认新路径完全接管后才能删；
- 检查 `TreeRow`、`BounceScrollView`、`NotificationStackHostPort` 中是否仍在改
  同一状态（滚动、越界、owner、slop）；
- 更新 `AGENTS.md` 之外的迁移记录/文档；
- 完整构建：`:app:testDebugUnitTest :app:assembleDebug`；
- 安装、重启 SystemUI（按现有授权流程），由用户完成最终触摸验收。

最终通过条件：
- R1–R6 的 NSSL / Panel 触控顺序、状态字段和归属锁已经由代码验证；
- R7 的每一未迁分支都在汇报中明确列为差异，不能隐藏；
- 布局位置不变；
- 用户实际测试通过。

## 7. 验收场景（交给用户操作）

1. **底部上滑收起**
   - 控制中心/通知中心已展开，列表已滚到底；
   - 在卡片内容上向上拖：应直接进入收起，进度跟随手指；松手按速度完成/回弹。

2. **中途开始滑到底再继续上滑**
   - 列表停在中间；一次手势向上滚到底并继续上推；
   - 到列表底部后多余位移应为底部 over-scroll（拉伸/回弹），**不能**转成收起。

3. **底部先下滑再反向上滑**
   - 列表在底部，先往下拖（列表往上方滚动），不要松手；
   - 再反向向上到列表底部：同一手势仍归列表，不应进入收起。

4. **空区点击/侧边空区**
   - 列表最后一条通知下方、NSSL 左右侧边留白、以及新增 0..72 左侧带；
   - 单击 vs 拖动 vs 起手内容内后拖到空区，结果应区分。

5. **滚动/over-scroll/fling**
   - 长列表可滚动；短列表可过拉；到上下边界松手有 fling/回弹；
   - 不能出现 NSSL 与旧 `BounceScrollView` 双重处理。

6. **顶部与切页**
   - 顶部 QS 区域拖动优先归 QS；
   - 空区/标题区域的横向拖动可切通知中心/控制中心；
   - 卡片上横滑仍是滑删。

7. **回归**
   - 卡片点击、长按、组展开/收起、横滑删除、一键清除、媒体卡进度、模态、亮度条 mirror、已有布局位置全部不退步。

## 8. 需持续标记的差异 / 未决问题

- 新 0..72 左侧带在原生没有一一对应的“NSSL 外额外带”；实现侧边空区判定时要验证它与
  `sidePadding` / `isInContentBounds` / `isBelowLastNotification` 的关系，并决定是否按 NSSL 侧边空区处理。
- 当前 overlay 由 `MergeShadeModule` hook 绕过原生 `ControlCenterWindowViewImpl.onInterceptTouchEvent`；
  接入 ExpandController 时要在 hook 层正确处理 handoff，避免父层收不到、或被重复处理。
- `scrollableRegion` 的确切来源与更新时机在该还原版本里尚未逐字段追完；
  阶段 2 前必须补齐，不能只按 NSSL 的 y 范围猜。
- 现有 `TreeRow` 子手势是自写实现；在阶段 5 之前，不能把 NSSL 触控称为“完整复刻”。
- `NotificationChildrenContainer` 本身没有触控实现；堆叠组的点击/展开触控属于
  `ExpandableNotificationRow` + `GroupExpansionManagerImpl` 这一层。只迁移 NSSL 外层时，
  堆叠组触控明确仍属于未复刻范围。
- 叶子分支如 HeadsUp、NumState、fold、锁屏、模态、QS 展开等是否全部属于本次范围，
  需在阶段 4/5 逐项对照后再定；本文件要求的是不把它们误称为已移植。
- 原生的 `NotificationPanelExpandController` 与插件 `ControlCenterExpandController`
  是两条宿主路径；必须使用当前页面真正的那一个，不能新建/混用。

## 9. 下一个实施动作（状态／谓词 port 之后）

1. 读本文件、`AGENTS.md`，从第 1 轮实施日志确认阶段 1 已交付的内容。
2. 完成剩余几何数据对接：从当前通知节点/滚动容器抓取 `ChildGeometry` 与 `Geometry`，
   并补齐 `scrollableRegion`、`stackingBottom` 等原生字段的来源（不能凭 y 猜）。
3. 再进入阶段 2，同一步接上真实事件路由并删除被替换的旧空区/纵向 owner 分支；
   保留旧分支作为未接入时的现状实现，但不要与新逻辑同时运行。
4. 每次改动按 `AGENTS.md` 构建、安装并由用户验证；阶段 2 起需要实际触摸测试。

## 10. 实施日志

### 2026-12-26 第 1 轮 — 阶段 1（状态／谓词）：已完成

本轮完成：

- 新增 `app/src/main/java/com/yxtomasz/mergeshade/NotificationStackTouchPort.java`：
  - 搬运 NSSL 触控状态字段：`mTouchIsClick`、`mIsDownInPanel`、`mInitialTouchX/Y`、
    `mActivePointerId`、`mLastMotionY`、`mDownX`、`mIsBeingDragged`、
    `mExpandedInThisMotion`、`mOnlyScrollingInThisMotion`、
    `mDisallowScrollingInThisMotion`、`mDisallowDismissInThisMotion`、
    `mScrolledToTopOnFirstDown`、`mTouchSlopExceeded`、
    `mTouchBeyondStackingBottom`、`mTouchDiscardedByNumState`；
  - `isBelowLastNotification`（包含 clipBottom/bottomOverlap、footer content 特殊矩形、
    emptyShade、stackTranslation+topPadding 兜底）；
  - `sideEmptySpaceClicked`（y 门槛、左右 sidePadding、严格边界）；
  - `isInContentBounds`（KEYGUARD 的 scrollableRegion 起点、stackingBottom、
    NSSL 完整宽度包含 sidePadding、`!isBelowLastNotification`）；
  - `isInScrollableRegion`（`first + scrimTopPadding >= second` 时返回 false，
    实际 y 判断使用 `[first, second]`）；
  - `handleEmptySpaceClick` 的 DOWN / MOVE / UP 点击门与 callback（不接真实事件）。
- 新增 `app/src/test/java/com/yxtomasz/mergeshade/NotificationStackTouchPortTest.java`：
  11 个 JVM 单测，覆盖行内/间隙/底部、clipBottom/bottomOverlap、footer content、
  emptyShade、side gutter、scrollableRegion、isInContentBounds、点击门、
  slop 取消防点击、KEYGUARD 不触发、侧边空区点击。
- 修正文档中两处与原生细节不一致的描述：
  - `isInContentBounds` 使用 NSSL 完整宽度，**不排除 sidePadding**；
    side gutter 只属于 `sideEmptySpaceClicked` 的点击空区；
  - `isInScrollableRegion` 的 `scrimTopPadding` 只用于
    `first + scrimTopPadding < second` 的区间有效性判断，不加到 y 阈值上。

验证：

- `:app:testDebugUnitTest`：全量通过（43 个测试，新增 11 个，0 failures / 0 errors）。
- `:app:assembleDebug`：通过。
- 已用 `work/adb/adb.exe`（serial `1f67a9c8`）安装 debug APK；本轮未改运行事件路由，
  未重启 SystemUI，仍为 PID `22889`。
- 本轮没有接入真实触摸分发，因此没有用户触摸测试项，也没有可观察的 UI 行为变化。

尚未完成 / 明确差异：

- `NotificationStackTouchPort` 尚未被 `NotificationOverlayView.dispatchTouchEvent` /
  `BounceScrollView` 的真实事件路径调用；旧逻辑仍是当前唯一工作实现。
- 还没有把 `NotificationStackHostPort` 的当前节点/滚动几何转换为 `ChildGeometry` /
  `Geometry`；`scrollableRegion`、`stackingBottom` 等数据来源待阶段 2 前补齐。
- 未实现 `TouchHandler` 的 swipe/expand 顺序、手势归属锁、ExpandController 交接、
  Panel 空区拖动和堆叠组行级触控；堆叠组仍按阶段 5 处理。
- 未接 `shouldBypassNativeIntercept` handoff、横向切页、QS/根层门控。

下一步：

1. 补 `NotificationStackHostPort` 几何快照和 `scrollableRegion` / `stackingBottom` 来源。
2. 进入阶段 2：把 `NotificationStackTouchPort.handleEmptySpaceClick` 和
   `onInterceptTouchEventScroll` 的入口接上真实事件；
3. 同一步移除被替换的 `isShortListBlankArea` / `blankTapCandidate` /
   `blankRightSwipeCaptured` 等旧空区判定，确保同一状态只有一个 owner。

### 2026-12-26 第 2 轮 — 阶段 2（空区点击与纵向 owner 入口）：已接线并通过用户触摸验收

本轮完成：

- 新增 `app/src/main/java/com/yxtomasz/mergeshade/NotificationStackTouchRouter.java`：
  - 每个事件从当前真实视图抓取 `NotificationStackTouchPort.Geometry` /
    `List<ChildGeometry>`；几何不是按 y 估算；
  - 在 `NotificationOverlayView` 把事件交给子 view 前，先调用
    `NotificationStackTouchPort.handleEmptySpaceClick`，与原生顺序一致；
  - 只在触摸起手为原生空区（`isBelowLastNotification` 或 `sideEmptySpaceClicked`）时
    挂接原有“短列表右滑切页”触发点；这是阶段 4 前的明确临时适配，阈值/方向沿用旧实现，
    不是原生 `mTouchStartedInEmptyArea` / `ShadeSwitchController` 实现；
  - 输出 `NSSL_EMPTY_GATE` / `NSSL_SCROLL_GATE` 触摸记录，便于验收时区分点击门与滚动门。
- `NotificationStackTouchPort` 增加：
  - `mIsDownInScrollableRegion`；
  - `wasInitialTouchInEmptySpace()`；
  - `hasChildAtPosition(...)`（对应原生 `getChildAtPosition(x, y, false, false, true)`，
    检查可见、交互、有效 clip top/bottom）；
  - `onInterceptTouchEventScroll(...)`（DOWN 缓存 scrollable region，命中子项才初始化
    pointer，MOVE 超过有效 slop 且纵向位移严格大于横向才 `setIsBeingDragged(true)`，
    UP/CANCEL/指针抬起复位）；
  - `endScrollGesture()`。
- 几何来源对接完成到当前宿主：
  - `nsslX/nsslY/nsslWidth` 来自 `BounceScrollView` 的屏幕位置与宽度；
  - `sidePadding` 从原生资源名 `notification_side_paddings` 按当前 `Context` 读取
    （回退 14dp），对应 NSSL `mMinimumPaddings` / `getSidePadding()`；
  - `topPadding` 使用 `scrollView.getPaddingTop()`，`stackingBottom` 与
    `scrollableRegionSecond` 使用实际滚动视口底（`scrollView.getHeight()`），
    `scrollableRegionFirst = 0`，`scrimTopPadding = 0`；
  - 子项 `actualHeight` 用实际 `View.getHeight()`；`clipBottomAmount` / `clipTopAmount`
    取 `StackMotionPort.displayedState(view)` 的当前显示值，不取尚未显示的动画目标；
    `topOverlap` / `bottomOverlap = 0`（当前宿主没有 shelf 重叠模型），本宿主没有
    `Footer` / `emptyShade` 行；
  - 新增 `ChildGeometry.interactive` 区分 `isBelowLastNotification` 的 `!=GONE`
    与 `getChildAtPosition` 的 `==VISIBLE`。
- 原生来源核查（本轮从 `work/ncri.txt` dexdump 读到的 `NotificationContainerViewBinder`）：
  - `scrollableRegion` 由 `isShowingKeyguardNotification`、`NotificationContainerBounds`
    与通知顶部合并生成：普通状态为 `Pair(bounds.top, bounds.bottom)`，显示锁屏通知时为
    `Pair(notificationTop, bounds.bottom)`；它不是按可见行 y 计算。
  - `stackingBottom` 由 `NotificationStackScrollLayoutControllerInjectorImpl
    .updateStackingBottomForMiui(...)` 根据锁屏通知、全面屏手势、导航栏 inset 等状态更新。
  - MergeShade 当前宿主没有 keyguard / NumState / fold / 手势等 `NotificationContainerBounds`
    数据流；本轮用**实际滚动视口**作为当前宿主可用的等价输入，`scrimTopPadding=0`。
    这是宿主适配，不能当成原生完整状态机；这些状态若后续接入，应替换快照来源而不是改谓词。
- `NotificationOverlayView.dispatchTouchEvent`：
  - 删除 `isShortListBlankArea`、`blankTapCandidate`、旧 `blankGestureCandidate` /
    `blankRightSwipeCaptured` / `blankMaxDx` 等字段与分支；
  - 空区点击由 NSSL port 的 `handleEmptySpaceClick` 判定，callback 统一走
    `listener.onCollapseRequested()`；
  - 保留底部 over-scroll 阈值/速度在 UP 时收起触发点，标为阶段 3 前的临时旧通道。
- `BounceScrollView`：
  - 删除 `nsslVerticalOwner` 自行比较 slop/方向的所有权分支、`verticalOwner*` 与
    `verticalSlop`；改为 `setNsslTouchRouter(...)`，在 `onInterceptTouchEvent`
    只调用 NSSL port 的 `onInterceptTouchEventScroll` 决定 `mIsBeingDragged`；
  - 本类仍执行 ScrollView 滚动、`handleMove`、over-scroll、fling/回弹等现有物理逻辑
    （`onScrollTouch` 的 NSSL 状态机留给阶段 3，不能宣称已搬）；
  - 滚动开始后按原生 `setIsBeingDragged(true)` 语义调用父层
    `requestDisallowInterceptTouchEvent(true)`；onTouch UP/CANCEL 结束 port 手势。
- 新增 5 个 JVM 单测，覆盖 scrollable region / 子项命中 / 有效 clip / 水平移动不抢纵向 /
  DOWN 初始空区分类。

验证：

- `:app:testDebugUnitTest :app:assembleDebug` 通过；全量 48 个测试（新增 5 个），
  0 failures / 0 errors。
- debug APK 已安装（serial `1f67a9c8`）。
- 已重启 SystemUI 加载新类：旧 PID `3238` → 新 PID `5680`（之后可再用 `pidof` 核对）。
- 通过 `cmd statusbar expand-settings` 重新展开截图，MergeShade 覆盖层正常显示；
  本轮没有用 adb/CUA 模拟用户触摸。

尚未完成 / 明确差异（本轮不能称为完整复刻）：

- 用户实际触摸验收已通过（见本节末尾“验收结果”）；当前只是空区点击与纵向 owner
  入口接线完成，并不代表阶段 3 以后的工作完成。
- `scrollableRegion` 目前是宿主的实际滚动视口，不是原生 `NotificationContainerBounds`
  的完整数据流（keyguard / NumState / fold / QS 等状态未搬）；`scrimTopPadding=0`。
- `onScrollTouch` 的 NSSL 滚动/越界状态机尚未 port，BounceScrollView 仍是实际滚动执行器；
  阶段 2 只替换了纵向 owner 门槛。底部 over-scroll 在 UP 时收起的旧回调仍存在（阶段 3）。
- 尚未实现阶段 3 的底部 + 首个有效上移 → ExpandController 交接，也未实现已接管手势的
  完整归属锁/连续进度；旧的 `suppressBottomExitForGesture` 仍在本轮临时保留。
- 原生 Panel 空区拖动、QS 优先级、横向切页和 `shouldBypassNativeIntercept` handoff
  尚未搬（阶段 4）；短列表右滑只是临时旧触发点。
- `TreeRow` / 堆叠组的按压、长按、横滑、组展开触控仍是自写实现（阶段 5）。

验收前请打开「触摸测试记录」。测试项：

1. **短列表下方空白**：展开通知中心（短列表），单击最后一条通知下方的真空白，应收起；
   从卡片内起手滑到空白后松手，不应收起。
2. **长列表底部/间隙**：滚动到列表最后，单击最后一条下方空白，应走同一空区点击门；
   横向滑动不应触发空区点击。
3. **侧边留白**：左右卡片侧边留白/最左新增带单击，应走 sideEmptySpaceClicked；顶部标题栏按钮
   点击不应触发空区点击。
4. **普通滚动/fling/overscroll**：在长列表卡片上纵向滚动、松手 fling；短列表顶部下拉 / 底部
   上拉 over-scroll 回弹；左右横滑卡片仍应是滑删。
5. **回归**：卡片点击/长按/组展开/一键清除/媒体卡/亮度条 mirror；右侧控制中心布局不变。

触摸日志位置：`/data/data/com.yxtomasz.mergeshade/files/touch_logs/`；记录时请重点留意
`NSSL_EMPTY_GATE`、`NSSL_SCROLL_GATE`、`BSV_INTERCEPT`、`BSV_MOVE` 等事件。

验收结果 / 反馈修复：

- 用户首轮实际触摸反馈：卡片横向滑到有位移后按住不动，会周期性闪回原位又回来；
  其余空区、滚动/over-scroll、回归项通过。
- 用户提供的日志：`touch_20261226_140328_184.log`（约 307 KB 旧文件不纳入版本库）显示
  横划期间 175 次连续坐标/177 条 overlay dispatch，`TreeRow` 持续处于横划；该手势没有
  进入 BounceScrollView 的纵向滚动。代码核查发现并定位到并发重排路径：
  `NotificationOverlayView.MediaUi.refresh()` 的媒体进度 ticker 约每 250ms 更新进度/时间，
  会触发列表重新布局；`StackMotionPort.apply` → `ExpandableViewStatePort.applyToView`
  把行的 `translationX` 重新写成 stack 的 0；TreeRow 只在下一个 MOVE 才重新写回横划位移，
  因而出现周期性“回到原位又回来”。
- 修复（属于触摸/布局并发所有权修复，不改变横划手势语义）：
  - `ExpandableViewStatePort.StateTarget` 新增默认 `ownsGestureTransform()`；
  - `TreeRow` 在 `swipeDragging || swipeSettling` 时返回 true；
  - `StackMotionPort.apply` 在应用 stack state 前保存横划动画拥有的 translationX/alpha，
    状态应用后恢复，避免媒体 ticker 重排把横划/松手回弹的位移和 alpha 清零；
  - 保留 `ROW_SWIPE_MOVE` / `ROW_STACK_APPLY` 触摸记录（只在 TouchTrace 记录开启时写入）
    以便以后排查同类竞争。
- 复测前为定位问题曾加日志并按序重启两次：旧 PID `5680` → `17402`（诊断版）→
  `18788`（修复版）。最终 debug APK 已重新安装（serial `1f67a9c8`），全量 48 个 JVM 测试
  与 `:app:assembleDebug` 通过；未改版本号/CHANGELOG/Release。
- 用户复测结论：**横划已正常，其余阶段 2 触摸验收项也通过**。
- 到此阶段 2 的空区点击和纵向 owner 入口已通过用户实际验收；阶段 3 的手势归属锁、
  MOVE/UP/CANCEL → ExpandController 连续交接和底部 NSSL over-scroll 仍未实现。

### 2026-12-26 第 3 轮 — 阶段 3（底部上移交接、归属锁、间隙触控）：行为验收通过

本轮完成：

- 新增 `NotificationPanelHandoffPort`（纯 JVM 状态）：
  - DOWN 记录是否卡在列表底部、是否从卡片内容（而不是空区）开始；
  - 第一次有效位移 `|dy|>touchSlop && |dy|>|dx|` 才分胜负；
  - 只有“DOWN 已在底部 + 首次有效位移向上 + 起手在内容”返回 `DECISION_PANEL`；
  - 最先有效的是向下或横向、起手不在底部、起手在空区，或本次已决定后反向，
    都不再有机会转交 Panel/ExpandController；必须下一次新的 DOWN。
- `NotificationStackTouchRouter`：
  - 每个手势带 `VelocityTracker`，宽度使用当前窗口的 `ControlCenterWindowViewController
    .getMaxVelocity()`；
  - 首次有效方向判定为 PANEL 时，在 NSSL 设置 `mIsBeingDragged` 前由 overlay 层捕获，
    向已收到 DOWN/MOVE 的子 view 发 CANCEL，后续 MOVE/UP/CANCEL 只走交接路径，不再进入
    BounceScrollView / TreeRow；
  - MOVE → `ControlCenterExpandController.onExpandChange(deltaY, 0, false)`；
    UP → 末次 `onExpandChange(deltaY, totalY, true)` 后 `onExpandFinish(velocityY)`；
    CANCEL → `onExpandFinish(velocityY)`（与原生 MainPanelTouchController 的 CANCEL 分支一致）；
  - 记录 `NSSL_PANEL_HANDOFF_START` / `NSSL_PANEL_HANDOFF_DECLINED` /
    `NSSL_PANEL_HANDOFF_END`；未绑定控制器时记录
    `NSSL_PANEL_HANDOFF_UNAVAILABLE` 并让 NSSL 保留本段手势。
- 新增 `ControlCenterExpandHandoff`（只反射绑定当前页面已有的
  `ControlCenterExpandController`，不新建控制器、不写 expandHeight）：
  - 从 `windowView.getWindowViewController().getExpandController()` 以及
    `notifyExpansionChanged` hook 的 thisObject 两条路径取得真实实例；
  - 调用 `onExpandChange(float,float,boolean)`、`onExpandFinish(float)`、
    `getAppearance()`、`getMaxVelocity()`，并记录 expandHeight / threshold；
  - `MergeShadeModule` 的 `notifyExpansionChanged` hook 先绑定控制器再转发 expansion。
- `NotificationOverlayView`：
  - 删除阶段 2 临时保留的旧底部退出：`gVt`、`suppressBottomExitForGesture`、
    `PULL_TO_DISMISS_FRACTION` 与 UP 时按 over-scroll 阈值/速度调用
    `onCollapseRequested()` 的分支；底部 NSSL 起手不再先走 Bounce over-scroll；
  - 新增 `setPanelExpansionFromNative(float)`：交接期间直接用真实 controller 的 expansion
    值驱动浮层进度（沿用既有 0.84 scale、-56/-36dp、alpha 端点，无本地阈值/弹簧）；
  - 交接期间 `isBusy()==true`，避免数据刷新在拖动中重建列表；`NSSL_EXPAND_BEGIN/MOVE/END`
    写入触摸记录。
- `OverlayController`：
  - 交接期间 `onExpansionChanged` 把 expansion 连续映射到 overlay；
  - 交接期间不让 `onAppearanceChanged` / `onPanelVisibleChanged` 另起独立
    animatePanelIn/Out；UP/CANCEL 后按 native `getAppearance()` 的最终结果调用既有
    `animatePanelIn()` / `animatePanelOut()` 从当前进度收尾（既有 300ms/220ms 视觉外壳，
    不是原生 ExpandController 的动画曲线；见“尚存差异”）；
  - 旧配置 `bottomExitOnlyAtBottom` 字段/设置页暂时保留但不参与判定，阶段 6 再清理，
    已在源码注释与本节标注。
- **用户反馈的间隙触控**（以下属于宿主补齐，不是伪造原生 `getChildAtPosition`）：
  - 用户确认：间隙单击无效果正常；间隙应能滚动/越界，并应按离上/下卡片的实际距离
    触发最近卡片的横滑。
  - `NotificationStackTouchPort.hasTouchTargetAt(...)`：在字面 `hasChildAtPosition`
    之外，把相邻可交互行之间的视觉间隙也算作列表内容触点（首行之上、末行之下仍为空区）；
    `onInterceptTouchEventScroll` 与底部 handoff 的 `startedOnContent` 均改用该入口。
  - 修复根因：间隙没有子 view 接收 DOWN 时，ScrollView 自己成为触摸目标，ViewGroup
    后续 MOVE 不会再调用 `onInterceptTouchEvent`，导致 NSSL 门从未跑到；现在
    `BounceScrollView.onTouchEvent` 在尚未 `mIsBeingDragged` 的 MOVE 上补跑同一个
    `onInterceptTouchEventScroll`，通过后才进入滚动执行，并记录
    `BSV_TOUCH_SCROLL_START`。
  - `NotificationStackHostPort.dispatchTouchEvent`：间隙 DOWN 时按显示边界（含
    clipTop/clipBottom）找最近顶层卡片；等距取上方。只调用新增的
    `beginGapSwipeTouch` / `handleGapSwipeMove` 进入原有横滑状态，不执行按压动画、
    长按计时器或点击；横滑过 slop 后交给原 `TreeRow.onTouchEvent` 的 `swipeDragging`
    路径。未过 slop 的 UP/CANCEL 用 `cancelGapSwipeTouch` 丢弃。记录
    `GAP_TOUCH_TARGET`。间隙单击仍无行为；间隙纵向仍走 NSSL 滚动门。
- 新增 `NotificationPanelHandoffPortTest` 7 个 JVM 测试与 1 个间隙滚动命中测试；
  覆盖底部上移交接、向下/横向先取得、非底部起手、空区起手、slop 严格边界、新 DOWN
  重置以及间隙命中/拖动入口。

验证与用户验收：

- `:app:testDebugUnitTest :app:assembleDebug` 通过；全量 56 个测试，
  0 failures / 0 errors。
- 本轮依次安装/重启：阶段 3 初版 PID `28561`（用户报告间隙无响应）→ 间隙纵向门初修
  PID `3173`（用户确认间隙仍不能滚动、也不能按最近卡片横滑）→ 最终间隙纵向 + 最近卡片
  横滑修复 PID `11696`。最终 debug APK 已安装，serial `1f67a9c8`，未改版本号 /
  CHANGELOG / Release。
- 用户最终实际触摸复测结论：**间隙纵向滚动/fling/over-scroll、间隙最近卡片横滑、
  底部上拖连续收起、中途到底只越界不收起、底部先下后上不收起、先横向不收起及回归项
  全部通过，阶段 3 通过。**

尚存差异（不能把本轮称为完整 NSSL 触控复刻）：

- 原生 `onScrollTouch` 的滚动/越界/fling 状态机及 `customOverScrollBy` /
  `setOverScrollAmount` / `overScrollUp` 仍未逐项搬入 port；BounceScrollView 的
  over-scroll 弹簧、fling、`handleMove` 仍是执行器。本轮只保证归属锁后该执行器是唯一
  over-scroll 处理者，旧的 UP 阈值收起路径已删除；完整物理状态机留给后续阶段。
- 浮层在手指跟随阶段使用真实 controller 的 expansion 数值，但视觉端点沿用既有
  0.84 / -56dp / -36dp 外壳；松手后使用既有 300ms/220ms `animatePanelIn/Out`，没有
  直接复刻原生 `SpreadRowsAnimator` / `expansionAnimator` 曲线与 spring。
- 交接只在卡片内容/间隙起手的底部上拖路径启用；空区、Header、QS、DismissView 的
  Panel 级手势以及横向 `ShadeSwitchController` 仍是阶段 4 的缺口。
- 间隙“最近行横滑”是按用户确认的宿主适配，未在原生找到同名 `nearestRow` 方法；
  原生字面 `getChildAtPosition` 仍保留在 port 中，宿主只对间隙补充内容命中与最近行代理。
- 旧 `bottomExitOnlyAtBottom` 配置的 UI 尚未移除，当前不影响阶段 3 的固定底部判定。

### 2026-12-26 第 4 轮 — 阶段 4（空区/顶部手势、横向层级回放）：行为验收通过

本轮范围与用户最终确认的边界：

- 用户确认：阶段 4 的**横向**手势不直接调用 ShadeSwitch 触发类，而是把从 DOWN 起的
  位移交给控制中心窗口已有的触摸层级，由它决定效果；**纵向**仍由本工程的 NSSL/Panel
  port 处理，并继续使用当前页面已有的 `ControlCenterExpandController`。
- 新增 `ControlCenterWindowTouchBridge`：反射调用 `ControlCenterWindowViewImpl
  .handleExternalTouchEvent(MotionEvent)`（其内部 `handleMotionEvent(event,false)`），
  不新建控制器、不调用 `ShadeSwitchTrigger`。横向方向确定时把缓冲的
  DOWN + 方向确定前的所有 MOVE + 当前 MOVE 按原序回放，后续事件逐个转发；在
  `CC_PANEL_FORWARD` 里记录 `handled` 与 `allowInterceptSwitchEvent`。
- 删除已无调用者的 `ShadeSwitchTrigger.java` 及 `MergeShadeModule` 中其安装 hook。
  overlay 不再有 `onSwitchToNotificationCenterRequested` 分支。
- `NotificationPanelHandoffPort` 增加 `panelArea`（原生 `mTouchStartedInEmptyArea`）、
  `headerArea`（原生 `touchHeaderArea`）与横向决策
  `DECISION_PANEL_HORIZONTAL`。规则按反编译结果改为：
  - `mTouchStartedInEmptyArea = !isInContentBounds(x,y)`；顶部标题带、间隙、行的
    左右 side padding **不算空区**，最后一条下方（整宽，含 side padding）和 NSSL
    宽度外算空区；顶部带单独记为 `touchHeaderArea = y < topPadding`。
  - 空区：累计 `dy < -touchSlop`、`|dy| > |dx|` 才 `DECISION_PANEL`（不要求
    `isScrolledToBottom`）；空区向下先不决定，留待同一手势后续判断（但一旦下方
    NSSL onTouchEvent 已把 `mIsBeingDragged` 置 true，本段手势由 NSSL 锁住）。
  - `canCollapsePanelOnTouch` 的底部条件：列表已经到底时，从顶部标题带或 NSSL
    侧边留白起手的向上过 slop 也交 Panel/ExpandController（不再只认 `startedOnContent`）。
  - 顶部标题带横向 → `DECISION_PANEL_HORIZONTAL`；空区横向同理；侧边留白横向仍归
    NSSL/空区点击路径；卡片/间隙横向仍归卡片滑删/最近行代理。
- 修正上一份口头报告中遗漏的原生路径：`TouchHandler.onTouchEvent` 仍调用
  `NSSL.onScrollTouch`。`onInterceptTouchEventScroll` 因空区 `getChildAtPosition==null`
  拒绝拦截后，只要 NSSL/ScrollView 自己成为触摸目标，`onScrollTouch` 的 DOWN 分支
  仍会初始化活动指针；MOVE 过 slop 后 `mIsBeingDragged=true`，进入
  `customOverScrollBy`/top over-scroll/springBack。因此空区“向下拉”不是 Panel
  收起，而是 NSSL 的越界拉动。
  - `NotificationStackTouchPort` 新增 `onScrollTouchDown(...)` 对应上述 DOWN 分支：
    在 scrollableRegion 内、有可见交互行时记录 `mLastMotionY`/`mDownX`/pointer，
    `mIsBeingDragged=false`；MOVE 继续走已移植的 `onInterceptTouchEventScroll` 判定，
    过 slop 后由 BounceScrollView 执行滚动和 top over-scroll。
  - `BounceScrollView.onTouchEvent(ACTION_DOWN)` 在自身成为 target 时调用
    `router.onScrollTouchDown(ev)`；Router 在 `port.mIsBeingDragged==true` 时跳过
    Panel handoff 判断，实现 NSSL 所有者锁。日志 `NSSL_SCROLL_TOUCH_DOWN`。
- 用户复测过程与修正顺序：
  1. 初版把 top band 当 Panel 空区/纵向一并委托原层级，用户否决“纵向仍需自己做”；改为纵向走
     ExpandController、横向才回放原生层级。
  2. 用户要求核查原生空区上下滑；报告给出 `mTouchStartedInEmptyArea` 与
     `canCollapsePanelOnTouch` 的真实判定，并把顶部带从空区标志中剔除。
  3. 用户复测发现空区向下无越界 → 补上上述 `onScrollTouch` DOWN fallback（PID 32669）。
  4. 用户复测发现顶部带上下都无响应 → 删除把 top band 排除在 `onScrollTouchDown` 外的
     误加限制；`canCollapsePanelOnTouch` 的底部条件改为通用 `downAtBottom && up`（PID 7292）。
  5. 用户要求代码自查 → 补上 `touchHeaderArea` 的横向回放（此前顶部带横向仍无路径），
     删除死 `ShadeSwitchTrigger`；最终 PID `20516`。
- 自查后剩余差异 / 缺失（不能把本轮称为完整 NSSL 触控复刻）：
  - `onScrollTouch` 仍只搬了本轮的 DOWN fallback；其完整 MOVE/UP/fling/
    `customOverScrollBy`/`setOverScrollAmount`/`overScrollUp` 状态机与 BounceScrollView
    物理参数仍未逐项 port。`emptyBottomMargin` / `additionalInsetBottom` 未建模：
    当前 `onScrollTouchDown` 只要在 scrollableRegion 且有可见行就接受，未实现 native
    `y < height-emptyBottomMargin || emptyBottomMargin <= additionalInsetBottom` 的边界。
  - `scrollableRegion` 仍取宿主实际滚动视口（first=0 到 height），不是原生
    `NotificationContainerBounds`（keyguard/NumState/fold/QS 状态未搬）；
    `scrimTopPadding=0`。本轮据此把 top band 视为 scrollableRegion 内，再由
    `touchHeaderArea`/Panel 条件分流，不能当作原值证明。
  - `QuickSettingsControllerImpl.shouldQuickSettingsIntercept` 的 QS 优先级没有端口化；
    当前顶部带走 NSSL/`canCollapsePanelOnTouch`/`onScrollTouch` 规则，不能称为原生 QS
    与 header 的完整优先级。`dismissViewArea` 也未建模（当前宿主无对应视图）。
  - `ControlCenterWindowTouchBridge` 固定走 `handleExternalTouchEvent`；没有按
    `ControlCenterEventHandlerImpl.interactiveOnDown` 在 `handleExpandTouchEvent` 与
    external 入口间切换，次面板/非交互态行为未验证。它不产生新触摸事件，只转发已有
    MotionEvent 的副本。
  - ExpandController handoff 期间未处理多指 pointer up/down 的 activePointer 切换；
    第二阶段以后若需要严格多指需补齐。
  - gap 最近行横滑仍是宿主适配（原生无同名 nearestRow）；`bottomExitOnlyAtBottom`
    旧设置仍存在但已失效（阶段 6 清理）。旧 `onScrollTouch` 的 `mTouchBeyondStackingBottom`
    / `mTouchDiscardedByNumState` 门控仍未接入（当前宿主无对应状态）。

验证与验收：

- `:app:testDebugUnitTest :app:assembleDebug` 通过；全量 **58 个 JVM 测试**（本轮新增
  Handoff 裁决用例及 onScrollTouch 空区 fallback 用例），0 failures / 0 errors。
- 本轮安装/重启链：`14929`（初版全转发）→ `20783`（纵向自管/横向层级）→
  `27955`（按原生报告修改）→ `32669`（onScrollTouch 空区下滑）→ `7292`（top band
  上下滑）→ `20516`（touchHeaderArea 横向 + 删除死 ShadeSwitch）。最终 debug APK 已安装
  （serial `1f67a9c8`）；未改版本号 / CHANGELOG / Release。
- **用户最终复测：自查修复项通过**（顶部带横向、顶部带上下滑、到底侧边上滑收起、
  按钮与阶段 3/间隙回归）。

### 2026-12-26 第 5 轮 — 阶段 5 开始：GroupExpansionManager 与组点击第一切片

本轮仅开始阶段 5，**不是阶段 5 完成**。先做组展开管理/组点击状态路径，保留现有树形
motion 与所有行手势视觉；没有宣称已把 Guts/SwipeHelper/ExpandHelper 收进原生统一顺序。

已完成：

- 新增 `GroupExpansionManagerPort`（纯 JVM）：
  - 对应 `GroupExpansionManagerImpl` 的核心 `mExpandedCollections` 与
    `mOnGroupChangeListeners`；
  - `setGroupExpanded(key, expanded)` 只在集合 add/remove 真正改变时遍历 listener；
    `isGroupExpanded`、add/remove listener 与 `size`；
  - 新增 `GroupExpansionManagerPortTest` 2 个测试（成员变化才通知、重复状态 no-op、
    多组/移除 listener 语义）。
- 接入 `NotificationStackHostPort`：
  - 字段 `groupExpansion`；在构造时注册 host 的
    `onGroupExpansionChangedFromManager(expanded,key)`，按 key 找到顶层 TreeRow 并调用
    `TreeRow.setChildrenExpanded(expanded)`（对应
    `GroupExpansionManagerImpl.OnGroupExpansionChangeListener` 的消费方最后一步
    `setChildrenExpanded`）。
  - `TreeRow` 增加 `groupKey`；`bind(entry)` 给 group 设置 key 并以当前 `expanded`
    同步 manager（使新绑定或重开的组状态一致；非组清掉旧 key）。
  - 原 `onGroupHeaderClick` 改为转发到 `toggleExpansionState(View, boolean)`；
    `toggleExpansionState` 从 manager 的 `isGroupExpanded(groupKey)` 读取旧状态再
    调用 `setUserExpanded(!old, animate)`（`setUserExpanded` 是 bundle 分支的 host port）。
  - `setExpanded(value)` 现在同步更新 manager；`toggleExpansionState` 在设置前仍保留
    原 `motion.begin(...)`、`groupBackground...` 捕获和 `requestLayout`；
    `updateGroupVisibility` 的对子容器调用收口到 `setChildrenExpanded`。
  - **未改** TreeRow 原按压缩放/长按 timer/横滑动画/组点击压力动画的时序，避免本切片
    与后续触控顺序迁移混在一起；本轮是“状态与监听路径接上 native 结构”，不是完整手势顺序搬运。

验证：

- `:app:testDebugUnitTest :app:assembleDebug` 通过；全量 **60 个 JVM 测试**（新增 2 个），
  0 failures / 0 errors。
- 已安装并重启 SystemUI：旧 PID `20516` → 新 PID `30688`（debug APK，serial `1f67a9c8`）。
- 用户实际回归结论：**组展开回归通过**——组头/折叠预览/箭头展开折叠、展开后子行独立、
  组行整组横滑、关闭重开复位以及普通通知与阶段 3/4 回归均正常。

尚未完成 / 阶段 5 继续项（明确不能算完成）：

- 还没有把 Guts/长按视图、`NotificationSwipeHelper` intercept/touch、
  `ExpandHelper` 的顺序真正接进同一 `TouchHandler`；当前 `TreeRow` 的按压缩放、
  长按 timer、横向 swipe 动画、gap 最近行代理仍是自写逻辑，且仍由 Android 的
  ViewGroup/ScrollView 层级触发。
- 非 bundle 的 `ExpandableNotificationRow` 展开分支未迁移：普通通知 click 仍主要是
  `actions.open(item)`，没有真正的 `setUserExpanded` / `ExpandHelper` 行展开。
- `NotificationGutsManager` 未 port；长按仍走现有 `actions.manage` 模态路径，不是原生
  Guts menu。
- 组点击的 `mGroupExpansionChanging` / pending / `onGroupExpansionAnimationChanged`、
  `notifyHeightChanged`、`onExpandClicked` presenter 调用等尚未按原生完整搬；
  当前只把 manager 成员变化→listener→children 展开以及
  `toggleExpansionState`/`setUserExpanded`/`setChildrenExpanded` 入口接上。
- 组内子行仍靠 `TreeRow.isTouchInsideExpandedChild` 等自写判定，`NotificationSwipeHelper`
  把整组当行的展开状态先决条件（mSwipeHelper / ExpandHelper / Guts）未完整对照。
- 阶段 4 残留的 `emptyBottomMargin`/scrollableRegion/QS 等缺口仍未消除（见上节）。

### 2026-12-26 第 5 轮（续）— SwipeHelper 终点判定 port 与划删时序修复

本轮在阶段 5 第一切片之后继续做横滑终点与划删收尾；仍是阶段 5 的一部分，**不是阶段 5 完成**。

- 新增 `NotificationSwipeHelperPort`（纯 JVM）：
  - 搬 `NotificationSwipeHelper.swipedFarEnough`：严格 `|translation| > 0.60 *
    measuredWidth`；
  - 搬 `swipedFastEnough`：`|vx| > escapeVelocity` 且比较的是
    `(vx > 0) == (translation > 0)` 两个布尔值（不是 `signum` 相等；因此
    translation 为 0 时左向逃逸速度同样满足 native 条件）；
  - `shouldDismiss = clearable && (far || fast)`；
  - 非 clearable 的 30% 正弦橡胶带换算 `translation(rawDx,width,clearable)`。
  - 新增 `NotificationSwipeHelperPortTest` 4 个测试（60%/逃逸速度严格边界、方向布尔、
    clearable 组合、橡胶带）。
- `TreeRow` 的 `onTouchEvent` UP 分支与 `swipeTranslation` 改为调用该 port；
  原 TreeRow 的 swipeTracking/swipeDragging/按压/长按 timer/动画仍保留（这些是
  后续 Guts/SwipeHelper/ExpandHelper 统一顺序的迁移对象）。
- 用户实测回归发现划出后“短暂回到原位再接消失/补位”，原因不是新阈值，而是
  `finishSwipe` dismiss 动画的 `withEndAction` 提前把 `swipeSettling=false`；
  DataStore 删除刷新有异步/防抖窗口，期间 stack 重排会把已隐藏的行重新写成
  `translationX=0, alpha=1`。修复：dismiss 路径保持 `swipeSettling=true`，由现有的
  `ownsGestureTransform()` 保护 transform 直到刷新真的移除/替换行；snap-back 路径仍在
  动画结束时清 `swipeSettling`。
- 用户继续追问“划掉后为何要等一会才补位”：根因是滑动动画完成后才 `DataStore.cancel`，
  真正 removal 回调（`onNotificationRemoved` hook）到来后 `scheduleRefresh()` 仍统一走
  220ms 防抖，补位动画必须等防抖结束才启动。修复：
  - `OverlayController.onDismiss` 在调用 cancel **之前** 写入 `fastDismissKey` 和 1.2s
    截止时间；
  - `scheduleRefresh()` 在 fast key 未过期时用 16ms 延迟；`refreshNow()` 拿到新快照后若
    该 key 已不在 `lastSnapshotKeys` 就清标记并停止快刷，否则最多自行重试 6 次（约
    96ms，防止无界快照/binder 压力），之后只等 1.2s 恢复兜底；
  - 超时未收到移除回调时先 `overlay.recoverPendingSwipeDismiss(key)` 把隐藏行恢复
    （`swipeSettling=false, translationX=0, alpha=1`）再普通刷新，避免卡死；
  - 用户复测结论：**补位已及时且无闪回**。

验证 / 用户反馈链：

- `:app:testDebugUnitTest :app:assembleDebug` 通过；全量 **64 个 JVM 测试**（新增 4 个），
  0 failures / 0 errors。
- 本轮 PID：组 manager 回归 `30688` → Swipe port `8124`（用户报划删闪回）→
  dismiss 保持 owner `12893`（用户问为何补位慢）→ fast dismiss refresh `20695`
  → 该新进程 3 秒后被系统以 “Too many Binders sent to SYSTEM” 结束并自动重启为 `21133`
  （当时尚未输出 MergeShade 日志，插件未完成启动；不能据此归因循环刷新）；
  → 有界 6 次快刷 `27966`。最终 debug APK 已安装（serial `1f67a9c8`），
  用户确认“有界快刷复测通过”：及时补位、无闪回、连续划删与其它回归正常。
- 组展开回归已通过；当前横滑删除/回弹/方向测试已由用户复测通过。

阶段 5 尚未完成：

- 仍未把 Guts/长按视图、`NotificationSwipeHelper` 的完整 intercept/touch 生命周期、
  `ExpandHelper` 接进同一 NSSL `TouchHandler` 顺序；当前 TreeRow 的按压缩放/长按 timer、
  swipeTracking/swipeDragging、gap 最近行代理仍是自写实现。
- 非 bundle 的 `ExpandableNotificationRow` 展开、原生 `NotificationGutsManager` 菜单、
  `mGroupExpansionChanging`/pending/`onGroupExpansionAnimationChanged`/`notifyHeightChanged`/
  `onExpandClicked` 的完整状态流、组内子行的原生 SwipeHelper 先决条件仍未迁移。
- 阶段 4 的 `emptyBottomMargin`/scrollableRegion/QS 缺口仍存在。

### 2026-12-26 第 5 轮（续二）— 组展开 changing 状态流

- `TreeRow` 增加 `groupExpansionChanging` 与 `groupExpansionChangingPending`，
  对应 `ExpandableNotificationRow.mGroupExpansionChanging` / injector 的
  `groupExpansionChangingPending`。
- `toggleExpansionState` 入口先置 pending、登记 pre-draw listener、置
  `groupExpansionChanging=true`；pre-draw 清 pending（若此时 motion 已结束也清
  changing）；`setGroupExpansionChanging(false)` 在 pending 期间被阻止，与原生
  `setGroupExpansionChanging` 的 pending guard 一致。`onMotionSettled` 对所有 TreeRow
  调 `setGroupExpansionChanging(false)`，替代原生 `ExpandableViewState` 收尾。
- 未搬/仍缺：`onGroupExpansionAnimationChanged`/`notifyHeightChanged`/`onExpandClicked`
  的 presenter/统计调用未原样接；`NotificationGutsManager`、`ExpandHelper` 及完整的
  `NotificationSwipeHelper` intercept/touch 生命周期仍未并入同一 TouchHandler。
- 本轮仅构建验证（64 个 JVM 测试通过）；按用户要求“阶段 5 做完再测试”，尚未安装，
  未要求用户触摸验收。阶段 5 仍不能宣称完成。
- 本轮继续补 `NotificationStackTouchPort.handleEmptySpaceClick` DOWN 的 native
  TouchHandler reset：除原有的 mTouchIsClick/mIsDownInPanel/mInitialTouchX/Y 外，
  现在也重置 mExpandedInThisMotion/mOnlyScrollingInThisMotion/
  mDisallowScrollingInThisMotion/mDisallowDismissInThisMotion（本轮这些标志仍只有
  DOWN reset 接入；`setIsExpandingNotification`、滚动中设置
  mDisallowScrollingInThisMotion、disallow-dismiss 的写入点、mCheckForLeavebehind/
  Guts close 分支还未接）。构建通过（64 tests）。
- 为上述 DOWN reset 增加 `NotificationStackTouchPortTest.touchHandlerDownResetsPerGesturePolicyFlags`；
  全量 **65 个 JVM 测试**通过。仍只有构建，未安装/未交付用户测试。
- 接入 `mOnlyScrollingInThisMotion` 的实际来源：BounceScrollView 在 DOWN 取消动画前读取
  `ownFling || flingOverscrolling`，用 `NotificationStackTouchRouter.onDownWasScrolling`
  转入 `NotificationStackHostPort.onlyScrollingInThisMotion`；TreeRow 的
  ExpandHelper/SwipeHelper 等价 intercept 在 onlyScrolling 时返回 false（NSSL scroll gate
  仍可走），下一次 DOWN 的 TouchHandler reset 清除。对应原生 `TouchHandler`
  z2/z4 对 `getOnlyScrollingInThisMotion()` 的门控；目前只有 fling 中断来源，
  `mScroller` 的其它状态映射与 ExpandHelper 本体仍未迁移。构建通过（65 tests）。
- 新增 `NotificationRowTouchOrderPort`（纯 JVM）逐项搬
  `TouchHandler.onInterceptTouchEvent` 的 z/z2/z3/z4 布尔项（decompiled lines 935-960）：
  long-pressed SwipeHelper、ExpandHelper（Guts/onlyScrolling/长按/swiping 门控）、
  NSSL scroll（expandController.visible/expanding 等门控）、SwipeHelper（dragged/
  expandedInThisMotion/onlyScrolling/disallowDismiss 门控）及最终 OR；新增 4 个测试。
  该 port 目前只作为原生顺序的可测试参考，真实分发仍是 Android 层级回调，尚未把
  callback 结果喂给它/由它统一路由。全量 **69 个 JVM 测试**通过。仍未安装/未用户测试。
- 新增 `NotificationRowClickPort`：搬 `ExpandableNotificationRow$1.onClick` 的早退
  click-to-list 条件（`!isChildInGroup && !isGroupExpanded && !isExpanded &&
  shouldClickToList` 才返回 click-to-list，否则 toggleExpansionState）以及
  `toggleExpansionState` 开头的 `shouldShowPublic` return gate；新增 2 个测试。
  该端口目前也尚未接到 TreeRow 的普通通知点击（普通通知仍 `actions.open`，没有
  host expanded-view/`shouldClickToList` 数据），因此只是可测试的条件 port。
  全量 **71 个 JVM 测试**通过；仍未安装/未用户测试。
- 将组点击 `TreeRow.onGroupHeaderClick` 接入 `NotificationRowClickPort` 的早退/
  TOGGLE 判定（组无 shouldClickToList 分支，点击结果必须为 TOGGLE_EXPANSION 再进入
  `toggleExpansionState`）；普通行仍 `actions.open`，没有 expanded-view 数据未接。
  构建通过（71 tests），仍未安装/未用户测试。
- 新增 `NotificationGutsManagerPort`（state-only）：对应 `mNotificationGutsExposed`
  的身份/exposed/替换/关闭与 listener 通知（同 key idempotent、null 不暴露）；2 个测试。
  **尚未接线到 NotificationOverlayView 的 manage 模态**，也未搬原生 GutsContent
  menu/NotificationGuts view；仅状态边界。全量 **73 个 JVM 测试**通过；
  仍未安装/未用户测试。
- 将 Guts 状态接到现有 manage 模态生命周期：`showModalHost` 成功之后
  `gutsState.openGuts(item.key)`，`hideModalHost` 把 modalHost 清空时
  `closeGuts()`，`isManaging()` 也纳入 `gutsState.isExposed()`。这只把 host 的模态
  当作 NotificationGutsManager.mNotificationGutsExposed 的生命周期边界，**不是**
  原生 NotificationGuts/GutsContent 菜单，也没有把 Guts listener 接回
  NotificationRowTouchOrderPort 的真实 routing；构建通过（73 tests）。
- 新增 `NotificationStackTouchPort.setIsExpandingNotification` / `mExpandingNotification`
  的纯 port（首次调用置 mExpandedInThisMotion、后续只更新 expanding），1 个测试；
  但没有 ExpandHelper 调用者，是未接线状态。全量 **74 个 JVM 测试**通过。

**阶段 5 当前结构性阻塞（第 9 轮）**：原生 `ExpandHelper` 依赖
`ExpandableNotificationRow` 的 collapsed/expanded child、ExpandableView 固有高度/
最大内容高度与 `canChildBeExpanded`/`setUserExpandedChild`/`setUserSwipingToExpand`
回调；原生 `NotificationGutsManager` 依赖 NotificationGuts/GutsContent 视图。
当前 host 的 NotificationContentViewPort 只有单一 full 内容（无 collapsed/expanded
pair），也没有 GutsContent 菜单模型；TreeRow 自写 modal 只是通知管理界面。
若不能用近似阈值/假 expanded 状态，必须把这一层原生内容与菜单视图模型另行迁入
（阶段级的新增工作），本轮不能继续只加未接线的布尔 port 并宣称 stage5 完成。

### 2026-12-26 用户缩减阶段 5 范围

用户明确选择不做以下两项：

1. **非分组通知在列表内的 collapsed/expanded 展开状态**：不迁
   `ExpandableNotificationRow` expanded-view 内容模型、`ExpandHelper`、非 bundle
   `setUserExpanded`。图片/长文本/Messaging 的条目自身展开状态明确列为未复刻；
   当前普通通知点击仍走 `actions.open`，可回复通知仍走现有 manage modal。
2. **原生 NotificationGutsManager / NotificationGuts / GutsContent 菜单**：不迁，
   保留现有 `ModalNotificationRow` manage modal，并明确它是 host 自写替代，
   不等同原生 Guts。`NotificationGutsManagerPort` 对 modal 的包装仅作为状态记录，
   不能称为原生 Guts 菜单已完成。

因此上文第 9 轮的结构性阻塞被用户缩范围解除；按缩减后的范围继续，不再把这两项
作为阶段 5 完成门槛，但在任何完成汇报中仍列为“未复刻”。

缩减范围后，阶段 5 还剩：

- **真实统一 TouchHandler 路由**：`NotificationRowTouchOrderPort` 目前未接线；
  z2 ExpandHelper 分支按范围排除、恒不成立。仍需让 long-press/现有 manage、NSSL
  scroll、SwipeHelper 的 callback 结果经过统一顺序（现在仍靠 Android 父/子层级
  回调顺序），而不是仅测试布尔公式。
- **NotificationSwipeHelper 完整生命周期**：目前只搬了 `far/fast/shouldDismiss/
  translation` 纯判定；TreeRow 的 swipeTracking/swipeDragging/每行 VelocityTracker/
  长按 timer/横滑起手/回弹/滑出仍自写，需收进共享 helper 并接回现有执行器；
  onlyScrollingFromFling 与 z4 状态门控继续保留。
- **组展开剩余状态流**：`groupExpansionChanging`/pending、manager/listener、
  setChildrenExpanded 已接；剩余 `onGroupExpansionAnimationChanged`、
  `notifyHeightChanged`、`onExpandClicked` presenter 等按 host 能力补等效回调或明确
  无宿主语义（不可假称原生 presenter 已搬）。
- **清理超出范围的 port/包装**：需要回退/下线 `gutsState` 以 Guts 命名的模态绑定
  与 `isManaging()` 的 Guts 包装（或改名说明为 host modal 状态）；删除/停用无调用
  者的 `setIsExpandingNotification`、`mExpandedInThisMotion` 相关 expand 假定。
  `NotificationRowClickPort` 只保留组 toggle 使用部分，普通通知 click-to-list 不在范围。
- 以上完成后做全量单元测试、`assembleDebug`、安装/重启 SystemUI，交付用户触摸验收；
  在计划中记录缩减范围与未复刻项。当前 74 个 JVM 测试通过，但缩减后仍未重新安装。
- **缩减范围清理（第 10 轮）**：删除不在范围的原生 Guts 状态包装
  `NotificationGutsManagerPort` 及其测试，移除 `NotificationOverlayView.gutsState`
  field/open/close/`isManaging` 的 Guts 纳入（恢复 manage modal 原有判断）；
  删除不含调用者的 `NotificationStackTouchPort.setIsExpandingNotification`、
  `mExpandingNotification` 及其测试（`mExpandedInThisMotion` 仅保留 DOWN reset 的
  port 字段，范围外无写入来源）。全量 **71 个 JVM 测试**通过，未安装/未测试。
- 组展开状态流补 host 边界（第 11 轮）：`beginGroupExpansionChanging` 改调
  `onGroupExpansionAnimationChanged(true)` 设置 changing；`toggleExpansionState`
  在 setUserExpanded 前调用 `onExpandClicked(requested)` host 边界
  （`ROW_EXPAND_CLICKED` trace；host 无 presenter collapse-others，不假称原生 presenter）；
  末尾 `requestLayout` 改为 `notifyHeightChanged()` host 边界。`onMotionSettled` 仍用
  `setGroupExpansionChanging(false)`。构建通过（71 tests），未安装/未测试。
- 第 12 轮开始真实接线 `NotificationRowTouchOrderPort` 的 z4：HostPort 保存
  Router 引用；`NotificationStackTouchRouter.canTreeRowBeginSwipe()` 用
  onlyScrolling/expandedInThisMotion/disallowDismiss/isBeingDragged 等共享 port 状态
  走 `NotificationRowTouchOrderPort.evaluate(...).swipe`；TreeRow 三个 horizontal
  swipe 起手点（普通行、groupPress、gap 代理）从此 gate 通过才置 swipeDragging。
  z3 NSSL scroll 仍由 Bounce 调用 Router.onInterceptTouchEventScroll；z1 longpress
  仍走既有 manage 路径（Guts 按范围排除）；z2 ExpandHelper 按范围恒不成立。
  这还不是把所有层合成一个 TouchHandler 对象，truth: z4 已被 OrderPort 实际门控。
- 第 13 轮补 z3 的 swipe 门控：HostPort 增加 `hasRowSwipeInProgress()`（递归扫描
  TreeRow.swipeDragging），`NotificationStackTouchRouter.onInterceptTouchEventScroll`
  开头若该手势已有行 swiping 则拒绝 NSSL scroll 接管（对应 z3 的
  `!mSwipeHelper.mIsSwiping`）。构建通过（71 tests），未安装/未测试。
- 第 14 轮（缩减范围合并验收）：已重新构建并安装 DEBUG APK，旧 PID 27966 →
  PID 28771；71 JVM tests 通过。用户实际触摸验收结论：**缩减范围阶段 5 验收通过**。
  覆盖：横滑删除/快甩/回弹/不可删除橡胶带、连续划删补位无闪回、整组/子行/gap 横滑、
  fling 中断后本次手势被 onlyScrolling 门控、组展开与重开复位、普通点击与 manage modal、
  阶段 3 底部上滑/越界、阶段 4 空区/顶部/横向层级回放等回归。
- 阶段 5 的明确未复刻项（用户确认不做）：非分组通知列表内 collapsed/expanded
  （ExpandHelper、非 bundle setUserExpanded、expanded 内容模型）、原生
   NotificationGuts/GutsContent 菜单（继续使用现有 manage modal）。缩减范围后的
  stage5 可验收；原始“完整 NSSL 行级触控复刻”不能称为完成。

### 2026-12-26 后续修正：左侧扩展带也纳入空区域逻辑

- 用户要求把 overlay 向左扩到屏幕边缘后新增的、位于滚动内容左侧的无逻辑带
  （原 root 左 padding，0..scrollView 左缘）也作为空区域逻辑部分。
- 原因：此前 `isInContentBounds` 虽会把该带判为空、`beforeSuperDispatch` 也会收
  DOWN，但该处没有 child 命中，DOWN 最终返回 false，overlay 收不到后续 MOVE/UP，
  所以空区点击/拖动实际不会完成。
- 实现：`NotificationStackTouchRouter.isLeftOfNssl(rawX)` 判断左侧扩展带；
  `NotificationOverlayView` 增加 `leftEdgeForwarding`，把该带起手的 MotionEvent
  转换为 ScrollView 坐标后投给同一个 `BounceScrollView.dispatchTouchEvent`，
  后续事件继续转发，于是走与下方空区同一套 `onScrollTouch`/handleEmptySpaceClick/
  Panel handoff 路径；若 NSSL 空区 gate 捕获（上拖收起/横向层级回放），对已投递的
  ScrollView 补发 CANCEL 并停止转发；UP/CANCEL 清标志。
- 构建通过（71 JVM tests），已安装并重启：旧 PID 28771 → 最终 PID 6740。
  用户实际触摸验收结论：**左侧空区触控通过**（点击收起、上下拖、横拖与其它空区一致，
  其它区域无回归）。

### 2026-12-26 阶段 6：清理旧实现并收尾（待最终验收）

- 删除已无读取方的 `bottomExitOnlyAtBottom` 旧配置链路：
  `NotificationOverlayView` 字段/setter、`OverlayController` 字段/加载/传递、
  `MainActivity` 设置页开关、`ConfigStore.KEY_BOTTOM_EXIT_ONLY_AT_BOTTOM` 与默认值；
  `ConfigStore` 加载时 `remove("bottom_exit_only_at_bottom")` 清历史键。
  `README.md` 同步移除配置行并把底部上滑规则写成固定行为。底部判定仍保持阶段 3
  已验收的固定规则（起手时已到底部才进入 Panel 上滑收起）。
- 删除旧自写触控遗留：
  - `NotificationOverlayView.hitsVisibleContent(...)`（无外部调用者，只有自身递归；
    旧“空白区域”触摸判定残留）及对应过时注释块；
  - `DISMISS_FRACTION` / `DISMISS_ESCAPE_VELOCITY` / `SWIPE_MAX_VELOCITY` 常量
    （旧手写 swipe 阈值，已被 `NotificationSwipeHelperPort` 取代且无引用）；
  - 更新 `dispatchTouchEvent` 的旧 Javadoc（仍写 ShadeSwitch 临时适配）为当前
    空区/Top/左侧带/ControlCenterWindow 回放语义。
- 修复阶段 5 引入的重复状态：`onlyScrollingInThisMotion` 曾在 HostPort 与
  NotificationStackTouchPort 各存一份，导致 OrderPort z4 看不到 fling gate 的真实值。
  现在只保留 `port.mOnlyScrollingInThisMotion`，Router.onDownWasScrolling 写它，
  TreeRow 通过 Router.isOnlyScrollingInThisMotion() 读它，HostPort 重复字段/方法删除。
- 确认旧状态引用为 0：`isShortListBlankArea`、`blankTapCandidate`、
  `blankRightSwipeCaptured`、`nsslVerticalOwner`。当前 owner 状态分工：
  `NotificationStackTouchPort.mIsBeingDragged` 是 NSSL scroll owner；
  TreeRow.swipeDragging/swipeTracking 是行级 swipe 状态；Bounce 的 ownFling/over*
  只负责物理滚动执行，不再自判 NSSL slop/owner。
- `:app:testDebugUnitTest :app:assembleDebug` 通过，71 个 JVM 测试通过。
- 尚未安装本轮清理后的 APK、尚未要求用户最终触摸验收；完成后再更新最终结果。

### 2026-12-26 阶段 6 验收中修正：组展开动画中的触摸与玻璃背景

阶段 6 第一次验收发现“展开组后无法立即长按”; 后续手机触发原生日志后又发现展开中按子卡的
双层玻璃与“是否等待展开结束”的误判，最终按原生反编译改正：

- 先按错误的“等待”假设把 `motion.isGroupTransition()` 期间的子卡 press-scale 和长按 modal
  延后，用户指出原厂长按/缩小可在展开过程中并行。重新查源码后撤回该假设：
  - `ExpandableNotificationRow.onTouchEvent` 的 DOWN 在 `viewState.mScaleX != 0.9` 且
    `!isFolmeOwnerActive(0x2b1b,1)` 时直接调 `startTouchScaleAnimateIfNeed(0.9f)`；
    没有 `isGroupExpansionChanging()`/`isGroupExpanded()` 的触摸门控。
  - 长按走 `LongClickEvent` → `NotificationRowViewBinder` lambda → 直接
    `modalController.tryAnimEnterModal(row)`；`tryAnimEnterModal` 不检查组展开动画，
    没有“展开结束后重试”的 pending 队列。
  - 因而恢复：展开过渡中允许 GROUP 与 CHILD 行立即按压缩放/长按/按钮；
    `rowTouchBlockedByMotion()` 只保留 `motion.isBusy() && !motion.isGroupTransition()`，
    并移除 reply/expand 按钮的旧 `!motion.isBusy()` 门控。其它 reflow/dismiss 动画不受影响。
- 双层玻璃的根因不是动画先后，而是 host 的背景归属错：之前
  `keepGroupBackground = !expanded || motion.isGroupTransitionOwner(this)` 把组共享玻璃
  留到了展开结束。原生 `ExpandableNotificationRow.updateBackgroundForGroupState()`
  在 `isGroupExpanded()==true`（MIUI 风格且不强制展开组背景）时设置 `mShowNoBackground=true`
  并隐藏组背景；展开是“组背景立即隐藏，子卡片自己的背景显示并缩放”，不是两层一起缩。
  已改为 `keepGroupBackground = !expanded`。同组 `getShowChildBackground()` 在
  `isGroupExpanded || isGroupExpansionChanging` 时返回 true，与“展开中由子卡背景承载”一致。
- 保留阶段 6 的旧配置/死状态清理，以及 onlyScrolling 单状态等修正。
- 复测安装 PID：15036（背景归属修正）→ 18335（清掉剩余 group/button 的 motion-busy 门控）。
  最终用户触摸验收：**残留门控已清除，全部正常**（展开中组头/子卡/按钮可操作、无双玻璃，
  其它回归通过）。71 个 JVM 测试通过。
- 原生日志追踪文件保存于 work：`native_usb_trace_20261226_170326.*`（logcat/getevent/mp4）。

### 2026-12-26 锁屏时不显示自绘通知列表

- `OverlayController` 通过 `KeyguardManager.isKeyguardLocked()` 读取锁屏状态；状态变化在
  窗口 attach、`onAppearanceChanged` / `onPanelVisibleChanged` / `onExpansionChanged`
  以及动态广播 `ACTION_SCREEN_OFF` / `ACTION_SCREEN_ON` / `ACTION_USER_PRESENT`
  时刷新（复用 `registerDetectReceiver` 的 receiver/filter）。
- 锁屏后：取消当前 panel 动画并 `NotificationOverlayView.resetHiddenState()` 隐藏自绘
  列；会退出 manage modal；`panelExpanded=false`。锁屏期间 native 的 appearing/visible/
  expansion 回调不再把自绘列表动画出来（expansion mirror 也跳过），但 native 自己的
  锁屏通知界面完全不动。
- 解锁后若 native 仍报告 `panelAppearance && panelVisibleFlag`，调用 `animatePanelIn()`
  恢复；否则等待下一次正常展开。`onWindowAttached` 的初展开也以 `!keyguardLocked` 门控。
- 构建通过（71 JVM tests）；安装重启 PID 22090。用户触摸验收：**锁屏隐藏和正常解锁恢复
  都通过**。

### 2026-12-26 锁屏状态后续修正与 ADD 出现动画

- 锁屏测试后用户截图显示解锁后列表卡片下界逐步裁剪：最初加了 stale flag 清理并在锁屏
  reset 时 `cancelMotionForReset() → motion.cancelImmediate()`；进一步发现
  `onExpansionChanged` 每帧调用 `refreshKeyguardVisibility()`，其中
  `KeyguardManager.isKeyguardLocked()` 是 binder 调用，会导致 SystemUI 被
  “Too many Binders sent to SYSTEM” 杀死。已移除每帧查询，只在屏幕广播 +
  `onAppearanceChanged` / `onPanelVisibleChanged` / attach 时查。
- 同时发现 17:46 的 `LS reflow events gen=14 views=8 content=671 duration=360
  type=9 filter=A0H1T1X0Y1Z1...`：最后一张“屏幕录制已保存”卡片的裁剪来自
  `submitTree → beginReflow(VIEW_RESIZE)` 的 height 动画（锁屏期间新通知到达导致
  刷新）。这段 reflow 本身是 host 近似，不等同原生 StackStateAnimator 完整时序。
- 用户要求补卡片出现动画。初版实现：
  - `AnimationEventPort.add(view)` 使用已有 ADD(type0, 464ms, filter
    alpha/height/topInset/Y/Z)；
  - `NotificationStackHostPort.submitTree` 检测新建顶层 `TreeRow`，在 reflow events
    中加入 ADD 事件（仅列表已有节点且可 reflow 的路径）；
  - `StackMotionPort.beginReflow` 收集 ADD 事件视图；`resolveReflow` 对首次出现
    无 `from` 快照的 ADD 行构造合成起始状态：`height=0`、`alpha=0`、
    topClip/bottomClip=0，其余为 target；464ms 合并 filter 从目标位置/高度淡入展开，
    邻居按 viewResize 推挤。
  - 已知近似：当前仍用一个合并的 `StackStateAnimatorPort.Transition`/fallback 插值
    驱动所有受影响视图，还没有逐事件独立的 viewAfterChangingView/child delay/完全
    原生 StackStateAnimator 曲线；`HEADS_UP_APPEAR` 等未接。
- 最终安装 PID 18197，71 JVM 测试通过；用户触摸验收：**新通知 ADD 出现动画正常**。

### 2026-12-26 修复：空区上滑收起的阈值出现/消失动画被进度缩放覆盖

- 用户反馈：从空区上滑收起控制中心时，通知列表原先“与控制中心同步、在某个
  展开/收起程度触发”的出现/消失动画消失，变成按滑动进度连续缩放。
- 根因：阶段 3/4 为纵向 Panel handoff 设置了 `touchExpandMirroring=true`。
  该标志会让 `onAppearanceChanged` / `onPanelVisibleChanged` 在跨过出现态阈值时
  直接返回，同时 `onExpansionChanged` 每帧调用 `setPanelExpansionFromNative`
  （0.84–1.0 缩放、alpha、位移）覆盖列表。于是原生阈值回调仍在触发，却被本工程
  的连续进度映射取代；`finishExpandDrag` 又把收尾动画推迟到松手后。
- 修复：
  - 纵向 `beginExpandDrag` 不再设置 `touchExpandMirroring`，`onExpansionChanged`
    不再为纵向拖动逐帧写入 `setPanelExpansionFromNative`；列表重新由原生
    `notifyAppearanceChanged` 阈值回调驱动。
  - `onAppearanceChanged` 的入场/离场沿用既有 `animatePanelIn()` /
    `animatePanelOut()`（300ms / 220ms、scale 0.84、左上位移、alpha）；离场动画只在
    `panelExpanded` 仍为 true 时启动，避免 appearance 与 visible 两次回调重复重启。
  - `finishExpandDrag` 仅在最终 appearance 与 `panelExpanded` 不一致时补一次收尾；
    松手时已有阈值回调已启动动画则不再重启。
  - 横向转发到 `ControlCenterWindowViewImpl` / ShadeSwitch 的路径仍保留
    `touchExpandMirroring` 的抑制和逐帧祖先变换同步，不受本次修改影响。
- 仍需区分：阈值触发时机来自原生 `ControlCenterExpandController` 的 appearance
  回调，但真正播放的仍是本工程既有的整层 300ms/220ms 入场/离场外壳，并非原生
  `MiuiNotificationPanelAnimControllerImpl.startPanelVisibleAnimation`
  的逐行/逐属性动画；后者尚未搬入。
- `:app:testDebugUnitTest :app:assembleDebug` 通过（71 JVM tests）；安装重启
  PID 18197 → 28453。用户实际触摸验收结果：**已恢复**（空区上滑收起时恢复为
  控制中心跨过阈值触发原有出现/消失动画，不再按滑动进度缩放）。

### 2026-12-26 标题栏视觉与时间区域手势

- 标题栏：
  - 移除日期/星期文本、对应点击入口和更新逻辑；保留大时间的 64dp 高与 -6dp
    bottom margin，使整列继续靠 header 底部锚定并下移补进日期原来的空位；
  - 删除大时间文字的 `setShadowLayer`；
  - 「全部清除」「历史通知」整体 `translationY += 6dp`，让图标/文字底部对齐到原按钮
    底部高度（下移后按钮背景底部为 304，图标/文字可见底部约 289）；因按钮背景越出
    header 的底部 padding，`header.setClipChildren(false); header.setClipToPadding(false);`
    防止两个按钮底部圆弧被切平。
- 时间区域手势（解决时间 TextView 吞掉滑动）：
  - 点击时间仍打开时钟，并调用既有 `listener.onCollapseRequested()` 主动收起控制中心；
  - 给 `titleView` 挂 `HeaderTimeTouchForwarder`：DOWN 先缓冲，位移超过 touch slop 后
    把从 DOWN 起的整段事件（含当前 MOVE）转交 `NotificationOverlayView.dispatchTouchEvent`，
    从而走与顶部空白区相同的 `NotificationStackTouchRouter`、NSSL 滚动/Panel handoff
    与横向 ControlCenterWindowView 回放；未过 slop 的 UP 才执行原点击；
  - 转交前把事件坐标从 titleView 本地坐标换算到通知叠加层本地坐标：
    `copy.offsetLocation(titleScreen[0] - overlayScreen[0], titleScreen[1] - overlayScreen[1])`。
    首版换算方向写反，用户复测“上下滑动没传过去”；修正后重装 PID 23190 → 25593。
  - 增加仅在 TouchTrace 时写入的 `HEADER_TIME_FORWARD_START`、`HEADER_TIME_CLICK`。
- 验证：71 JVM tests 与 `:app:assembleDebug` 通过；用户实际触摸验收：**已正常**
  （时间区域上下滑动可传至列表/Panel，横向与点击收起也正常，不误触发时钟）。

### 2026-12-26 阈值动画收窄到通知列表并固定缩放锚点

- 用户要求：`onAppearanceChanged` 触发的入场/离场动画只应用到通知列表，不要带动整个
  模块层（标题栏、历史/清除按钮等不应一起缩放/淡出）。
- 实现：
  - 在 `NotificationOverlayView` 中新增只包住 `scrollView` 的 `listLayer`，原来的
    外层 overlay 仅作为透明容器；管理态的 `root.alpha`/`root.visibility` 逻辑不变。
  - `animatePanelIn()` / `animatePanelOut()` / `setPanelExpansionFromNative()` /
    `resetHiddenState()` 的 alpha/scale 改写到 `listLayer`；外层 overlay 在可见时
    规范为 alpha=1、scale=1、translation=0，标题前景层只继承祖先（ShadeSwitch）
    的 translation/alpha，不再继承阈值动画。
  - 完整关闭时通过 `hidePanelContainerWhenListGone()` 在列表退场动画结束后隐藏外层
    容器（`onPanelVisibleChanged(false)`、布局高度归零、横向转发最终 appearance=false
    分支会调用）；`onAppearanceChanged(false)` 本身只启动列表退场，不立刻藏标题层。
  - 缩放锚点：初版仍是旧 `(leftEdgeExtension, 0)`；用户给出橙点截图指明“列表区域左上角”
    后，`applyListAppearancePivot()` 改为列表层本地 `x=0`、`y=scrollView.getPaddingTop()`
    （当前本机约屏幕 `(72, 347)`），并在 header 高度/顶部 padding 变化时同步。
  - 用户追问“动画时左边界是否应该出现在 x=0 左侧”：确认旧的
    `translationX=-56dp / translationY=-36dp` 仍在，只改 pivot 会被平移掩盖而看似无效；
    已同时移除列表 appearance 的平移，只保留 `alpha 0↔1` 与 `scale 0.84↔1`。
    因此动画中列表左边界固定在锚点，不再向左漂移。
  - `hidePanelAfterListOut` 防止列表退场动画被容器提前隐藏；`listLayer.setClipChildren(false)`
    与 root 不裁剪，保证列表绕左上角缩放时不被容器切边。
- 验证：71 JVM tests 与 `:app:assembleDebug` 通过；安装重启期间 PID 30690 → 7379 →
  10827（中间一次系统自身 “Too many Binders sent to SYSTEM” 后重启，之后正常安装）。
  用系统展开/收起命令确认列表正常显示、收起后无残留标题。用户实际触摸验收：
  **已符合**（阈值动画只作用于列表，固定绕列表左上角橙点缩放，左边界不再向 x=0 左侧移动）。

### 2026-12-26 大时钟跟随展开进度下拉动画

- 用户要求：模仿原生大时钟出现动画，从状态栏左侧顶部位置开始，跟随展开进度拉下来。
  反编译依据：`NotificationHeaderExpandController.onExpansionChanged` /
  `notificationCallback$1.onExpansionChanged` 及 `updateTranslationY/X`。
- 原生公式要点：
  - `smallScale = statusBarClockSize / bigTimeSize`，有效字号随 expansion 从
    `scale=smallScale` 线性长到 1；原生在 expansion=0.5 处切换
    `statusBarClockSize/bigTimeSize` 并调整高度，两个分支的有效字号等价于这同一段线性插值；
  - 时钟从 `realClockLocation`（状态栏时钟）平移到最终大时钟位置，位移乘以 `(1-expansion)`；
  - 原生在横屏把 `notificationTranslationX` 置 0，因为原生布局下横屏状态栏时钟与最终
    大时钟的水平位置一致；本工程自绘标题最终 x 与原生/状态栏布局不同，不能直接套用 0。
- 本工程实现：
  - `OverlayController.onExpansionChanged` 逐帧调用
    `NotificationOverlayView.setHeaderClockExpansion(expansion, statusBarX, statusBarCenterY,
    statusBarWidth)`；`setPanelExpansionFromNative` 仍只驱动列表层（横向手势）。
  - `OverlayController` 通过 `WindowManagerGlobal.mViews` 在所有 SystemUI 窗口中查找
    `StatusBarWindowView` 内的 `MiuiClock`（`id=clock`，当前 `x=52,y=10,w=101,h=80`），
    动态缓存其实时位置/中心/宽度；另一个 `NotificationShadeWindowView` 下同名
    `Clock` 为高度 0 的无关节点，拒绝使用并打候选日志。
  - `NotificationOverlayView.applyHeaderClockExpansion`：
    - 缩放大时钟标题：`scale = smallScale + (1-smallScale)*expansion`，pivotY 为标题高度中心；
    - 纵向位移：`(statusBarClockCenterY - titleCenterY) * (1-expansion)`；
    - 横屏：独立取状态栏时钟实际水平中心，以标题中心为 pivot，使展开前字形中心落在
      状态栏小时间中心上，随 progress 移到大时钟最终中心；竖屏继续沿用已验证的
      “标题左边缘对齐状态栏时钟左边缘”逻辑；
    - 用户确认不要透明度渐变动画，因此标题 alpha 始终为 1（不再随 expansion 淡入）；
    - expansion>0 时提前显示外层容器以露出标题，但 `listLayer` 仍保持 appearance 阈值
      才入场，不改变已验收的列表阈值动画；
    - `resetHiddenState` 和 `animatePanelIn` 的 fallback 会把时钟复位为最终完整态，
      防止无中间 expansion 回调的启动路径留下透明/缩小的标题；
    - `titleLayoutLocationOnScreen()` 用 `getLeft/getTop` 累加，忽略标题自身及祖先的动画
      translation/scale，目标是布局最终位置。
  - 用户复测反馈与修正过程：
    1. 首版把横屏也做了状态栏到最终位置的水平位移，用户反馈“横屏起点不对，竖屏正常”；
    2. 改成横屏 x 位移 0 后用户反馈“偏右了，刚才偏左”；
    3. 最终横屏单独用状态栏时钟实际水平中心对齐；用户确认 **符合预期**。
    4. 同一轮用户要求“不需要透明度渐变”，已移除标题 alpha 随 progress 的变化。
- 验证：71 JVM tests 与 `:app:assembleDebug` 通过；安装重启最终 PID `32447`。
  用户实际触摸验收：**符合预期**（横屏起点正确、竖屏正常、无透明度渐变、列表阈值动画
  未受影响）。仍属 host 整段标题的视觉近似，不是原生 `MiuiNotificationHeaderClock`
  / `NotificationHeaderExpandController` 的完整类结构移植。

### 2026-12-26 原状态栏时钟在自绘时钟出现时立即单独隐藏

- 用户要求：自绘画大时钟创建/出现时，让原状态栏时钟立即单独消失，不要继续跟随
  状态栏的整体渐变动画。
- 实现（`OverlayController`）：
  - 在原有时钟展开同步中，`expansion > 0.0001` 时调用
    `setOriginalStatusBarClockHidden(true)`：立即设置状态栏 `MiuiClock`
    `visibility=INVISIBLE`、`alpha=0`，并在后续每个 expansion 回调里继续维持，
    避免原生自己的淡出/恢复动画把它重新显示；
  - 仅在 `expansion <= 0.0001`、`onPanelVisibleChanged(false)`、锁屏
    `refreshKeyguardVisibility()` 或 `onWindowDetached()` 时恢复
    `VISIBLE`/`alpha=1`；实现里用 `statusBarClockSuppressed` 记录“确实由本模块
    隐藏过”，p=0 的正常收起状态不强行改动系统可见性；
  - 恢复时清理缓存引用，让下次重新从 `StatusBarWindowView` 取 `MiuiClock`；
  - 自绘大时钟本身仍无透明度渐变、仍按展开进度缩放与下拉，列表 appearance 阈值
    动画不变。
- 验证：71 JVM tests 与 `:app:assembleDebug` 通过；安装后 SystemUI PID `9908`，
  用 `cmd statusbar expand-settings/collapse` 做一次展开/收起冒烟无崩溃。
  用户实际触摸验收：**符合预期**（大时钟出现时原状态栏时钟立即消失，收起后恢复，
  无残留或双时钟）。

### 2026-12-26 大时钟数字底边贴容器底部（容器不动）

- 用户要求：不移动大时钟容器，只让大时钟文字底边贴住容器底部。
- 实现（`NotificationOverlayView`）：
  - 大时钟 `TextView` 仍使用原布局高度/位置，`titleView` 的容器 bounds 保持
    `[104,129][428,289]`；不改 LayoutParams、margin 或容器 top；
  - 竖直 gravity 从 `CENTER_VERTICAL` 改为 `BOTTOM`，并关闭
    `setIncludeFontPadding(false)`；否则固定 64dp 行高时底部 gravity 看不到下移；
  - `Gravity.BOTTOM` 只能把字体完整行高（含数字下方 descent）贴到底部，数字可见
    底边仍与容器底有一段空隙；新增 `BottomAlignedClockTextView.onDraw` 仅在画布上
    `translate(0, shift)` 把数字基线向下移，shift =
    `viewHeight - (totalPaddingTop + lineBaseline)`（减去安全余量），不改 View bounds；
  - 首版把基线恰好贴到底部，用户反馈数字「3」底部被略微裁切（圆弧 overshoot），
    改为保留 2dp 安全余量（`2 * density` px）；用户确认既完整又贴底；
  - `titleTextCenterOffsetY()` 把该绘制位移计入动画中点中心，继续用
    `titleLayoutLocationOnScreen` 的最终 TextView 位置；展开动画起点/缩放仍与
    状态栏时钟中心对齐，`includeFontPadding=false` 后不破坏此前的起点位置。
- 验证：71 JVM tests 与 `:app:assembleDebug` 通过；安装重启期间 PID
  `29192 → 9151 → 10806`。用户实际触摸验收：**符合预期**（容器未移动、数字 3
  不再被裁切、数字底边完整且贴近容器底部、动画正常）。

### 2026-12-26 右侧控制项尺寸、录制按钮位置与出入场动画

- 布局调整：
  - 历史通知圆按钮直径不再固定 32dp；布局完成后取「全部清除」按钮的实际高度
    （本机 79px，对应约 31.6dp）作为同一个值，历史通知和录制按钮都设为该直径；
    `clearAllBtn` 高度变化时才同步一次。用户询问“为什么是测量高度”：因为
    `clearAllBtn` 是 `wrap_content`（13sp 文本行高 + 上下各 6dp padding），
    没有现成固定 dp 常量可直接引用；当前实际布局验证历史 79×79、清除高度 79。
  - 录制按钮从左侧时间旁移到右侧操作组、历史通知左边；改用与历史通知相同的
    圆形玻璃按钮（同一 `topGlassContext`、背景/玻璃材质、直径、20dp 图标和
    `MediaPressFeedback`）。顺序：`通知个数 → 录制 → 历史通知 → 全部清除`。
    触摸记录关闭时仍为 GONE。
  - 三个圆形/胶囊按钮仍整体 `translationY += 6dp`（视觉底边对齐），历史通知在
    `[1078,225][1157,304]`、全部清除在 `[1170,225][1372,304]`。
- 出入场动画（`NotificationOverlayView.headerActionViews`）：
  - 首版使用 24dp X 位移 + 300ms DecelerateInterpolator(1.8)，只有入场；用户反馈
    “左侧移动效果不明显、没有消失动画”。
  - 反编译 `ControlCenterHeaderExpandController.onAppearanceChanged` 与
    `ControlCenterHeaderExpandController` 的日期动画：
    - alpha 目标 0 ↔ 1；
    - translationX 从 `normalControlDateTranslationX` → 0（出现），0 → 该值（消失）；
    - `normalControlDateTranslationX` 是 `min(abs(状态栏图标与日期边缘差值),
      header_control_offset)`，`header_control_offset` 资源为 72dp（本机约 180px）；
    - alpha 与 translationX 都用 Folme 的 `setEase(-2, {0.9f, 0.25f})`，无固定
      300ms 参数。
  - 改为：控制项从 `-72dp` 出发，`alpha 0↔1`、`translationX 0↔-72dp`（方向取左，
    与需求“从左侧移出”一致），两者用同一 spring 数学（在 `MiuixSpringEase` 新增
    `headerControl()` = spring(0.9,0.25)），逐控件独立创建 `Spring` 实例；
  - 在 `animatePanelIn` 播放出现、`animatePanelOut` 播放反向消失（`animateHeaderActionsOut`）；
    从当前值动画，支持中途反向；被配置 GONE 的项不强行 VISIBLE；`resetHeaderActionAppearance`
    复位 alpha=0、X=-72dp、Y=静态 optical 值。
  - **Y 跟随**：用户指出这一行的 Y 未跟随时钟展开进度。修正为在
    `applyHeaderClockExpansion` 里使用
    `deltaY = (statusBarClockCenterY - titleCenterY) * (1 - progress)`，对四个控制项
    统一叠加到各自 `headerActionBaseTranslationY`（count 0，其余 6dp）上；这样任意
    progress 下与时钟文字可见中心的纵向差保持最终态；p=1 归 0。只改 translationY，
    不改容器高度/位置。
- 验证：71 JVM tests 与 `:app:assembleDebug` 通过；安装 PID 变化
  `24074 → 28921 → 13327`。用户实际触摸验收：**符合预期**（整行 Y 跟随大时钟
  展开进度并保持相对位置）。控制项 72dp spring 入场与反向离场也按用户对原生日期
  动画的反馈实现；单独动画验收仍可继续微调。

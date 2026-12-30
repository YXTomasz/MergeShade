# MergeShade 静态内存滞留扫描

- 日期：2026-12-26
- 范围：`app/src/main/java/com/yxtomasz/mergeshade/` 下全部 88 个 Java 文件
- 类型：**源码级静态扫描**，不是堆快照或 OOM 复现证明
- 结论：发现 1 个确定的持续累积泄漏，以及 2 个静态缓存风险；已修复其中 2 处。
  运行时 HPROF 基线对比、反复展开/收起压力测试尚未执行。

## 扫描方法

1. 枚举所有非基本类型的 `static` 字段，重点检查：
   - 静态 `HashMap` / `IdentityHashMap` / `List` / 池化对象；
   - 持有 `View`、`Context`、`Drawable`、`Bitmap`、Listener、Animator 的字段。
2. 对每个静态集合沿“写入 → 删除/清理 → 生命周期结束”追踪；
   对静态池检查 `reset()` / `recycle()` 是否清空 View 引用。
3. 检查单例 `OverlayController.INSTANCE` 在窗口 detach 时是否清理窗口、View、监听器。
4. 对 `WeakHashMap` 判断弱键是否会被 value 反向强引用（没有被反向引用才有效）。
5. 尝试执行 `:app:lintDebug`：Gradle 需要下载 `lint-gradle:31.10.1`，
   `dl.google.com:443` 连接超时，未得到 Android Lint 报告；以下结果来自手工源码扫描。

## 发现

### P1 — 确定泄漏：分组预览日志去重表强引用 View

- 位置：`GroupPreviewMotionPort.java` 的 `lastLoggedBucket`
- 原实现：`private static final IdentityHashMap<View, Integer>`；`logBucket()` 只做
  `put(preview, bucket)`，整个工程没有对应的 `remove/clear`。
- 后果：每个经过分组展开/收起的 preview View 都被静态 Map 强引用，连带其整棵
  View 子树、Drawable、Context 永远不能回收；通知分组反复展开会持续增长。
- 处理：**已修复**。改为 `WeakHashMap<View, Integer>`，仅保留日志节流语义，
  View 不再被静态表强引用；加入注释说明只用弱键。原字段在 24 行，修复后 28 行。

### P2 — 潜在无界：应用名称/图标静态缓存没有上限

- 位置：`DataStore.java` 的 `APP_LABEL_CACHE`、`APP_ICON_CACHE`
- 原实现：普通 `static HashMap<String, ...>`；只有 `get/put`，没有 `clear` 或淘汰。
- 后果：`APP_ICON_CACHE` 每个包名保存一个 `Drawable`，包名/系统应用长期变化时会一直
  累积；属于“潜在无界”，不是已经证实的每帧泄漏。
- 处理：**已修复**。改为 access-order `LinkedHashMap`，`removeEldestEntry` 限制
  `APP_LABEL_CACHE <= 256` 项、`APP_ICON_CACHE <= 128` 项；仍保持按包名缓存复用。

### P3 — 观察项：缓存一张 MediaSession 原始专辑 Bitmap

- 位置：`DataStore.java` `cachedMediaArtwork` / `cachedMediaArtworkSig`
- 事实：只有单个 static 槽位，不同曲目会覆盖旧值，属于**单张大图峰值**而不是无界
  累积；原图取 `MediaMetadata.getBitmap(...)`，未见缩放或清空。
- 未改动：影响媒体封面显示路径，需结合运行时 Graphics/Bitmap dumps 再判断；
  后续可在无媒体播放时清空该槽位，或按当前视图尺寸降采样。

## 复查后未见持续增长的静态对象

| 对象 | 依据 | 结论 |
|---|---|---|
| `OverlayController.INSTANCE` | `onWindowDetached()` 清 `overlay`、`windowView`、`panelContainer`、`expandHandoff`、`controlCenterTouchBridge`、`statusBarClockView` 等，并 remove headerLayer/监听器 | 未发现窗口残留；继续以 detach 路径为准 |
| `MiGlassCardPort.MODAL_SHADES` | 虽是 `static HashMap<View, ModalShadeState>`，但 `removeModalWindowShade()` 在 `hideModalHost()` 调用 `remove` | 有明确清理路径；需运行时验证所有退出分支都会走 |
| `MiGlassCardPort.ACTIVE/...` 等 | 使用 `WeakHashMap<View, ...>`，value 为 Boolean/int[]/Drawable，未见 value 强引用 key | 设计为弱键缓存 |
| `NativeRowStatePort.singleLineModels` | `WeakHashMap<View, Object>`，注释说明模型不持有原 View | 弱键缓存，未见反向强引用 |
| `MergeShadeModule.NATIVE_MODAL_ROWS` | `WeakHashMap<Object, String>` | 弱键缓存 |
| `TransformState` 系列静态池 | 每个池容量 <= 40；`TransformState.reset()` 清 `mTransformedView` / `mTransformInfo`，子类 reset 清 `mImageMessage` / `mMessagingLayout` 等 | 容量有界，未发现池残留 View |
| `TouchTrace.BUFFER` | 初始 128KB；达到 64KB 时转存并 `setLength(0)`，另有 `clear` 路径 | 有界 |
| `TouchTrace.scrollRef` | `WeakReference<BounceScrollView>` | 弱引用 |
| `NativeListBridge.latest` | 每次 capture 替换为最新一份；`MergeShadeModule` 第 238 行调用 `invalidate()` | 单快照、可失效；非累积集合 |
| `HeaderClipTrigger.targetAnimator` | 单个 native animator 引用，每次 controller created 覆盖 | 无增长集合；属于 SystemUI 生命周期内的单对象捕获 |
| `BounceScrollView` 的 Folme 反射字段 | 全局复用一份 style/config/proxy，不按 View 新建 | 非每 View 引用泄漏 |

## 修复清单

1. `GroupPreviewMotionPort.java`
   - `IdentityHashMap<View, Integer>` → `WeakHashMap<View, Integer>`；
   - 去掉仅用于日志节流的静态 View 强引用。
2. `DataStore.java`
   - `APP_LABEL_CACHE` / `APP_ICON_CACHE` 改为有上限的 access-order
     `LinkedHashMap`（256 / 128 项）。

## 复扫结果

- 全文搜索已无 `GroupPreviewMotionPort` 的 `IdentityHashMap`；
  `lastLoggedBucket` 为 `WeakHashMap`。
- `APP_LABEL_CACHE` / `APP_ICON_CACHE` 的声明与 `removeEldestEntry` 已限制容量。
- 其它静态集合/池/单例的清理路径见上表。
- 复扫没有发现新的“static 强引用 View、只增不减”集合。
- `:app:testDebugUnitTest :app:assembleDebug` 通过：14 个测试文件、71 tests、0 failures、0 errors。
- 已安装并重启 SystemUI：`13327 → 24194`；用 `cmd statusbar expand-settings` /
  `collapse` 各一次冒烟后 PID 仍为 `24194`，crash buffer 无新增崩溃。

## 仍需运行时验证

静态扫描只能证明“代码里不存在某个强引用累积形态”，不能证明没有 OOM 风险。
后续应做 `dumpsys meminfo com.android.systemui` 基线对比，以及 50～100 次展开/收起后的
HPROF：关注 `NotificationOverlayView`、分组 preview View、`lastLoggedBucket` 的 key 数、
`cachedMediaArtwork`、Graphics/Native Heap。需要实际拖动/旋转的测试按工程约定交给用户。

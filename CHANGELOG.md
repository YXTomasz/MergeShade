# MergeShade 更新日志

## 2026-12-20

### 新功能：主设置页 GitHub Release 版本检测（1.0.0 / Num 26122001）

- 在「MergeShade 设置」大标题下增加两行可点击文字：`当前版本：X.Y.Z(Num)`、`最新版本：X.Y.Z(Num)`；点击任一行用系统默认浏览器打开最新 Release 页面（失败时回退 Releases 列表）。
- 打开主设置页时请求 `https://api.github.com/repos/YXTomasz/MergeShade/releases/latest`，以 release 正文的 `versionCode`（Num）与当前 App 的 `PackageInfo.getLongVersionCode()` 比较，不依赖版本名称比较。
- 当前 Num 大于等于最新 Num：两行都用主题普通文字色（浅色主题即黑色）。
- 最新 Num 大于当前 Num：第二行变黄并在版本后追加 `[新版本]`；再按用户指定伪代码追加 `[重要更新]`：最新主版本 X 大于当前 X 时为重要更新，否则最新次版本 Y 大于当前 Y 时为重要更新；仅 Z 增大不算重要更新。
- `VersionCheck.java` 解析 tag 的 `vX.Y.Z`、release 正文的 `versionCode`（兼容 `Num` 字段）和 `html_url`；新增 `INTERNET` 权限，后台线程请求、主线程刷新，结果缓存约 60 秒并在 Activity 销毁时丢弃回调。
- 新版本号：`versionName = 1.0.0`，`versionCode = 26122001`。
- 以后发布 Release 时正文必须保留 `versionName`: `X.Y.Z` 与 `versionCode`: `Num` 字段，供 App 检测最新 Num；Num 使用 `yymmddnn`，版本名称使用 `X.Y.Z`，小修 Z+=1、大更新/重要修复 Y+=1、除非用户声明 X 不变，三个数字不进位，前一位 +1 后后一位清零。

### 修复：SystemUI Java 堆泄漏导致 OOM（rowTouchMap 反向引用 + 幽灵删除回调刷新风暴）

- **崩溃表象**：正常使用且未展开控制中心时 SystemUI 被杀，crash buffer 为 `OutOfMemoryError`（目标堆 256MB，仅约 1% 空闲），最后一个失败分配点在 MIUI 动态岛 `MiPaletteUtils.getMainColorHCTSafely`；该处只是压垮堆的最后一次分配。
- **根因一：rowTouchMap 反向引用**
  - 旧实现用 `WeakHashMap<View, OnTouchListener>` 保存每一代通知行的触摸监听；value `RowTouch` 强引用作为 key 的整行 View，形成 value→key 的反向强引用，弱 key 永远无法回收。
  - `rebuild()` 清空了多个映射却漏了 `rowTouchMap`；每次重建都把整棵旧卡片 View 树留在堆中。
  - 修复：改用 `IdentityHashMap` 表示“当前这一代行”的强映射，并在 rebuild 清理阶段 `rowTouchMap.clear()`；同样清理其他以 View 为 key 的映射。HPROF 中泄漏的 `ExpandArrowView` 从 393 降至当前代水平，`ChevronView` 从 320 降至当前代水平。
- **根因二：取消动画时为所有 View 懒创建 Animator**
  - `cancelViewAnimations()` 递归对每个旧 View 调用 `animate().cancel()`，即使该 View 从未做动画也会创建 `ViewPropertyAnimator`；HPROF 中数量高达 15621。
  - 改为先检查 alpha / scale / translation / rotation 是否偏离静止值，只取消真正动过的 View。实测该数量降至约 47。
- **根因三：MIUI 重复幽灵 onNotificationRemoved 放大刷新**
  - 系统会针对已不存在的 `com.xiaomi.mi_connect_service` 通知持续回调 `onNotificationRemoved`（伴随 “Got bad rankingMap … reason 0”），约每 220ms 一次；旧逻辑每次都安排快照/重建。
  - 为 `DataStore` 记录上一份成功快照的 active key；`MergeShadeModule` 仅在被移除的 key 确实属于上一份快照时安排刷新，并首次记录被忽略的幽灵 key。另将 `scheduleRefresh()` 的尾部防抖从 120ms 调到 220ms，合并真正的通知更新风暴。
- **减少重复分配**
  - `DataStore` 缓存应用 label / 图标 Drawable（SystemUI 进程生命周期内有效）及当前曲目对应的 MediaSession 原图 Bitmap，避免每次快照重复向 PackageManager / MediaSession 取大对象。
- **验证**
  - 修复后控制中心保持展开：约 220ms 一次的连续刷新风暴消失；观察期间 MergeShade 仅执行 1 次初始快照，`ignore phantom onNotificationRemoved` 记录了被过滤的 key。
  - 多次刷新压力下 Dalvik Heap Alloc 稳定在约 31–35MB（修复前 OOM 时已达 253MB / 256MB）。
  - 堆转储中旧通知 View / RowTouch / ViewPropertyAnimator 不再随重建次数线性增长。

### 界面：App 更换为用户提供的图标

- `AndroidManifest.xml` 设置 `android:icon` / `android:roundIcon`，改用新增的自适应启动图标与旧版栅格 fallback。
- 使用用户提供的双卡片手绘图片生成 `ic_launcher_foreground.png`（432×432），原图等比缩至自适应安全区内，边缘按原图边界颜色延展到全出血，不添加文字或额外底框。
- 新增 `mipmap-anydpi-v26/ic_launcher.xml`、`ic_launcher_round.xml` 与对应 `mipmap-xxxhdpi` PNG；自适应背景使用原图主蓝色 `#3B94F4`。
- 按反馈继续拓宽图标留白：手绘图案由 330px 缩至 280px，外围按原图边缘颜色向外延展并柔化过渡，使图案与 HyperOS 自适应图标蒙版边缘保持更充足的距离。

### 界面：优化折叠通知数量角标与 IM 应用角标

- 折叠分组摘要的数量角标保持 18dp 圆形，从原右上角向外位置向图标内侧的左下方向各移动半径的一半（4.5dp）；角标数字颜色改为深灰色 `#4A4D52`，白色半透明圆形底保持不变。
- 折叠数量角标与 IM 头像右下角 APP 角标均添加 2.5dp elevation 投影；数量角标轮廓为圆形，APP 角标轮廓跟随图标 Drawable 自身的形状（无法提供 Outline 时回退圆角方形）。
- IM 右下角 APP 角标去掉原先的白色圆底、描边和内边距，直接以 20dp FIT_CENTER 显示 APP 原始图标形状。

### 调整：默认配置值

- `show_group_header_always`：`true` → `false`（默认仅在展开分组时显示标题栏）。
- `show_app_name_on_long_press`：`true` → `false`（长按管理态默认不追加 APP 名）。
- `control_center_full_statusbar`：`true` → `false`（默认不接管状态栏热区，保持仅右侧进入控制中心；可在 App 开启整条状态栏接管）。
- `show_notification_count`：`true` → `false`（左上角时间右侧默认隐藏通知总数）。
- `media_control_style`：`0`（小米原生）→ `2`（基本功能）；缺失或非法值也回退到 `2`。
- `ConfigStore.defaults()/load()`、`OverlayController` 启动回退、各 App 开关默认显示与 `NotificationOverlayView` 字段初始值同步调整；已保存的用户配置仍优先。

### 功能：配置化接管整条状态栏下滑进入控制中心

- 新增用户配置 `control_center_full_statusbar`（默认 `true`）。
- 原生平板状态栏下滑由 `ControlCenterEventHandlerImpl.getCtrlHotZoneShare()` 决定热区（原生仅右侧 25% 进入控制中心，其余进入通知中心）。新 Hook 在该方法返回时按配置改为 `1.0`，让状态栏左侧/中间/右侧开始的下滑都进入原生控制中心跟手事件链；不伪造触摸或位移，关闭开关并重启后恢复原生热区。
- App「交互与外观」新增「整个状态栏下滑打开控制中心」开关，其说明补充「原本的通知中心仍然可由控制中心右滑进入。」。
- 用户实机确认：状态栏左中右下滑均进入控制中心，关闭开关后恢复原逻辑，右滑进入原生通知中心仍正常。

### 功能：通知页左上角改为时间，通知总数量可配置

- 将通知列表左上角标题从「通知」改为当前时间 `HH:MM`，在附加到窗口时启动 minute 定时并在 detach 时解除；到下一分钟自动刷新。
- 新增用户配置 `show_notification_count`（默认 `true`）；App「通知样式」中新增「显示通知总数量」开关。开启时时间右侧显示当前通知条数，关闭并重启 SystemUI 后隐藏，其他标题栏按钮（触摸记录、历史、全部清除）不变。
- 用户实机确认：时间标题、数量显示与开关、说明文案均正常。

### 界面：App 设置页标题提示与媒体控件样式排布调整

- 主设置页标题下描述追加「多次重启 System UI 后，可能会进入 LSPosed 安全模式，这是正常现象，重启系统即可」。
- 删除媒体控件样式说明文字；四段选择器移到「媒体控件样式」标题同一排的最右侧。
- 媒体样式选项改名：「最简」→「基本功能」，「不显示」→「无元素」；配置值 0–3 的语义不变。

### 功能：媒体控件通知支持四种可选风格

- **配置与设置**
  - 新增 `media_control_style`：0 小米原生（默认）/ 1 安卓原生 / 2 基本功能 / 3 无元素；缺失或非法归 0，SystemUI 启动时读取并固定。
  - App「通知样式」卡片新增四段媒体控件样式选择并写入用户 JSON；保留的富样式开关为按钮/回复/进度条 3 个，图片/Inbox/Messaging 仍未实现灰显。
- **数据源与可靠性**
  - `DataStore` 读取 `MediaSession` 的标题、歌手、专辑、时长、播放态/倍率、`PlaybackState.CustomAction` 图标；优先取媒体会话的 500×500 级专辑原图而不是通知的 132×132 largeIcon。
  - 媒体通知在排序中始终置顶，且不进同 APP 其他通知的分组；SystemUI 重启后自动恢复。
  - 播放/暂停、上一首/下一首、seek 改用 SystemUI 包名 Context 构造的 `MediaController.TransportControls`，修复插件包名导致 seek 抛 `packageName does not belong to the calling uid` 的问题；保留通知 PendingIntent 回退。
- **小米原生**
  - 玻璃卡片：专辑封面 + 右下角 APP 小图标（27% 封面），大号粗体歌名/歌手；一行五个等宽功能键（两侧 APP 自定义、中央上一首/播放暂停/下一首），优先插件内 MIUI 圆角矢量图标，缺失回退自绘。
  - 自定义键优先经媒体会话取 APP 图标；桌面歌词按钮按 APP 成对资源 `_open`/无后缀即时切换图标，并占位 1.8s 防止切换期间卡片闪烁。
  - 进度行「已播放时间—圆角胶囊进度—总时长」，已播放末端半圆；暂停重建仍保留已播放段。
- **安卓原生**
  - 沿用小米的标题/五按钮布局与三枚传输图标；不显示大专辑封面和 APP 角标，左上角 12dp APP 图标独占一行，歌名 17sp / 歌手 13sp。
  - 卡片以专辑封面原图圆角铺底并叠加可读性 scrim；无图时回退封面主色派生的深色渐变。
  - 进度条移植 AOSP SystemUI `SquigglyProgress`（Apache-2.0，见该类注释）：贝塞尔正弦波、播放相位滚动、振幅渐起/收束、进度位置小圆点；暂停/拖动退化为直线。已知不足：部分场景持续播放时波形/圆点仍有短幅横向跳动，待后续优化。
- **基本功能与无元素**
  - 基本功能：与普通通知同高，保留标题/正文，无时间/进度/传输键，仅右侧 APP 自定义键（无底色、40dp 图标、48dp 点击区、右内边距 18dp 整体左移）。
  - 无元素：仍作为普通通知显示并保持媒体置顶，但不渲染任何媒体控制。
- **设置页界面**
  - 主设置页标题下的描述新增提示：“多次重启 System UI 后，可能会进入 LSPosed 安全模式，这是正常现象，重启系统即可”。
  - 删除「媒体控件样式」的说明文字；四段选择器移到标题同一排的最右侧，选项改名为「小米原生 / 安卓原生 / 基本功能 / 无元素」。
- **交互与动画**
  - 媒体按钮统一按压缩放反馈；播放↔暂停在按钮缩小时旧图标缩小淡出、新图标淡入放大；按钮文字图标切换即时反馈。
  - 进度 UI 使用独立平滑媒体时钟：APP 快照位置延迟时不回拉圆点，超前时平滑追赶；卡片重建保留位置；单曲循环/大幅外部 seek 立即校正，用户拖动 seek 立即重置。

### 修复：新通知入场时下方旧通知缺少让位动画

- 旧逻辑对新包名单条通知先走 `enterPkgs` 的淡入/上移并标记 `animated`，随后 `enterKeys` 中带 sibling 让位的路径被去重跳过；已有 APP 的新通知不受影响。
- 现在新包名单条通知交给新行入场路径，新卡片缩放淡入时下方旧行先按插入高度上移，再平滑归位到新布局；新包名分组的出现也执行同样让位，并用累计位移支持同帧插入多条。
- 让位初始位移改为 `ViewTreeObserver.OnPreDrawListener` 在首帧绘制前设置，不再用 `post()` 等首帧先闪到目标位置再移回上方；再次 rebuild 时取消未执行的预绘制监听。
- 修正多通知同帧插入时的卡片重叠：同一批新出现的单行/分组块先收集为集合，计算旧行让位时跳过这些新视图；每个新视图开始自身动画前清零 `translationY`，避免先前作为 sibling 被平移后又被 `animate().cancel()` 遗留偏移、与上方卡片重叠。
- 修正“是否需要让下方旧行腾位”的判断方向：从列表末尾向前记录下方是否仍存在旧通知，新通知位于列表最顶部时也能触发让位。

### 功能：短通知列表下方空白区支持点击收起和右滑进入原生通知中心

- **短列表空白区判定**
  - 仅当通知列表没有纵向滚动余量（内容较短、整份内容可显示完），且手势初始触点位于 `listContainer` 内容底边以下时，才进入空白区手势识别。
  - 触点落在通知卡片、标题栏或长列表上时不参与，不影响卡片点击、左右滑删和列表滚动。
- **点击收起**
  - 从空白区按下、移动不超过系统触摸阈值并抬起时，调用 `DataStore.collapsePanels()` 收起控制中心。
- **向右滑进入原生通知中心**
  - 从空白区起手、水平向右超过触摸阈值后，由叠加层接管整段手势，并向 ScrollView 发送 `ACTION_CANCEL` 清理原触摸状态；松手且滑动仍保持向右时，调用已捕获的原生 `ShadeSwitchControllerImpl.switchToNotification()`。
  - 新增 `ShadeSwitchTrigger` 在 SystemUI 侧捕获原生 `ShadeSwitchControllerImpl`，走系统已有的控制中心 → 通知中心切换流程，不模拟触摸或操作页面位移。
- **回归与验证**
  - 空白区上下拖动和列表底部越界/上甩退出逻辑保持不变；原生右侧磁贴、通知卡片滑删不受影响。
  - 用户实机测试确认：短列表空白区点击可收起控制中心，向右滑可进入原生通知中心，长列表卡片横滑仍为原通知滑删逻辑。

### 功能：通知列表接入原生顶部渐变模糊与压暗，并将标题栏提升到前景层

- **原生渐变裁剪触发**
  - 新增 `HeaderClipTrigger`：捕获原生 `ShadeHeaderClipController` 的 `clipAnimator`，只在“原生想关闭、通知列表仍需要顶部裁剪”时接管；原生右侧磁贴仍按原逻辑触发，二者为 OR 关系，不新建渐变节点，也不调用私有模糊 setter。
  - 通知列表门控与原生 `clipHeader` 的普通滚动条件对应：列表已离开顶部（`scrollY > 0`）或底部向上越界/回弹（内容负向位移）时开启；顶部向下回弹不开启。
  - 门控只在控制中心完整展开、主面板可见且叠加层存在时生效；面板隐藏、进入二级面板或 overlay detach 时清零，避免残留。
  - 补充驱动使用面板可见态的 `force=true` 参数，不再复用启动/隐藏时保存的旧参数；左侧进入与退出均与原生一样使用同一个 `clipAnimator` 的渐变过渡，且结果不再依赖是否先滚动过右侧磁贴。
  - 原生右侧单独滚动时的更新仍完全透传，并取消该路径上的额外诊断日志。
- **标题栏独立前景层**
  - 将「通知 / 数量 / 历史 / 全部清除」从 `NotificationOverlayView` 移到 `NotificationShadeWindowView` 的最后前景子层，层级高于原生 `header_clip` 与顶部压暗 `headerForeground`；标题不再被模糊和压暗，只是普通透明宿主，没有新增模糊接口调用。
  - 每帧同步叠加层的入场/退场透明度、缩放和位移，以及管理态 `root` 的淡出；并合并通知列表到窗口根之间祖先的 `translationX/Y` 与 `alpha`，使控制中心 ⇄ 原生通知中心横滑切换时标题与列表、磁贴一起跟手、淡出和恢复。
  - 标题栏仍保留原配置高度与顶部越界跟随：列表下拉越界/回弹时，标题栏随列表内容一起下移并回弹；收起/展开和管理态淡出行为保持。
- **列表全高可见范围**
  - 左侧叠加层改为从窗口顶边一直铺到窗口底边，标题栏通过内部顶部偏移保持原位置，列表内容可滚到标题栏上方并一直显示到屏幕底部，不再被顶部或底部截断。
- **手势修复**
  - 分组标题栏补充与通知卡片相同的纵向拖动转交路径，修复折叠后从分组标题栏起手无法拖动列表；同时在新手势开始时清理可能残留的 `rowDragActive`。
- **验证**
  - 用户实机确认：短列表底部上拉回弹和长列表离开顶部均触发原生顶部渐变模糊与压暗，顶部向下回弹不触发；进入/退出过渡与原生一致。
  - 用户实机确认：标题栏与右侧日期/状态栏同处原生模糊之上的前景层级，不被模糊或压暗；顶部回弹跟随、控制中心入场/退场、按钮点击和管理态淡出均正常。
  - 用户实机确认：控制中心向右滑向原生通知中心及取消/返回切换时，标题栏与通知列表、右侧磁贴同步移动与淡出；折叠分组标题栏拖动及右侧模糊切换卡顿问题均正常。

### 修复：控制中心磁贴对齐不再移动右侧原生面板

- **问题**
  - 旧实现为了让左侧通知块与右侧第一块磁贴同高，会把配置的左侧目标 Y 当作基准，写入原生 `main_panel.setTranslationY(target - baseTop)`。
  - 正常展开（本机 `baseTop=348`、目标 `331`）会把右侧磁贴上移 `17px`。
  - 若展开后很快触发顶部越界/回弹，测量可能读到瞬时 `baseTop=216`，写入 `+115px` 的异常位移；本次展开期间又因 `tileAlignDone` 锁定而不会纠正，表现为顶部回弹后偶发落点不一致。
- **修复**
  - 完全删除对右侧原生 `main_panel` 的 `translationY` 写入；右侧状态栏、磁贴、滚动和顶部回弹归原生所有。
  - 右侧原生第一块磁贴顶部仅作只读基准；只有在面板完全展开、右侧 RecyclerView 位于顶部且处于 `SCROLL_STATE_IDLE` 时才测量，连续两次（间隔 260ms）一致才应用。
  - 改为只给左侧通知列表 `scrollView` 增加顶部 inset，不改变左侧标题栏的 `topMargin`。本机横屏校准结果：`nativeTileTop=348`、`leftBlockTop=331`、`inset=17px`。
- **配置 v4 / 迁移**
  - 删除旧字段 `tile_top_margin_landscape/portrait`；不再用旧绝对目标移动右侧。
  - 新增 `list_top_inset_landscape/portrait` 与 `list_top_inset_calibrated_landscape/portrait`。
  - 旧配置加载时：缩进先置 `0`、校准标志置 `false`，下次横/竖屏完整展开时按右侧原生磁贴自动校准一次并写回；不再触发引导重跑。
  - 校准或用户手动编辑之后不再自动覆盖；重新运行自动/手动边距检测会重新校准。
- **APP**
  - 原“磁贴上边距”字段调整为“列表顶部缩进（0–1602 px）”，允许输入 `0`。
  - 未校准时摘要显示“待校准”；手动修改缩进会同时标记为已校准。
  - 导入旧配置时跳过已废弃的 `tile_top_margin_*` 字段。
- **验证**
  - 设备日志：启动 `listInset=0/0 calibrated=false/false` → 首次展开 `nativeTileTop=348 leftBlockTop=331 fromInset=0 toInset=17` → 配置写回成功。
  - 设备配置已升级为 `version: 4`，横屏 `list_top_inset_landscape=17`、已校准；旧 `tile_top_margin_*` 已删除。
  - 用户实机测试确认：左右高度对齐正常，顶部回弹及重复展开稳定，无原生崩溃。

### 合并记录

- 分支 `fix/list-inset-align` 经 `--no-ff` 合并进本地 `main`。
- 修复提交：`c039fe6`（`fix: align tile top by insetting left notification list`）
- 合并提交：`aaa9a67`

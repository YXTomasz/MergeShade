# com.yxtomasz.mergeshade — 源码

全部 Java 类都在这一个包里，分三层：

**挂载层（怎么把列表塞进控制中心）**

- `MergeShadeModule.java` — Xposed 入口；Hook `MiuiNotificationListener`（数据源）、监视插件 ClassLoader，在 `ControlCenterWindowViewImpl.onAttachedToWindow` 时挂载。
- `OverlayController.java` — 控制中心窗口里的挂载与布局跟随、定时刷新。
- `ConfigBridge.java` — SystemUI 侧读配置（启动时读一次固定使用）、检测边距/重启 SystemUI 的广播。

**UI 层（列表长什么样、怎么交互）**

- `NotificationOverlayView.java` — 核心视图：卡片、分组、滚动/拖拽/滑删、长按菜单、富样式正文与动作区。
- `BounceScrollView.java` — 越界阻尼 + miuix Folme 弹簧回弹的滚动容器。
- `ChevronView.java` / `HistoryIconView.java` / `PillIconView.java` — 自绘小图标（折叠箭头、历史入口、长按菜单图标）。

**数据与配置层**

- `DataStore.java` — 读系统通知监听器的活跃通知，点击/清除/忽略、`fireAction` 触发按钮与 RemoteInput 回复。
- `ConfigStore.java` — 读写 `mergeshade_config.json`。
- `ConfigProvider.java` — 给 SystemUI 进程的配置读写 ContentProvider。
- `MainActivity.java` — App 设置界面（边距检测、各类开关、重启 SystemUI）。

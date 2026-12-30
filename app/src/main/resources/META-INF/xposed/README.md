# META-INF/xposed — Xposed 模块元数据

libxposed（API 102）约定的模块描述文件：

- `java_init.list` — 模块入口类列表，这里是 `com.yxtomasz.mergeshade.MergeShadeModule`。
- `module.prop` — 模块属性：`minApiVersion=102` / `targetApiVersion=102`、`staticScope=false`（作用域由 LSPosed 勾选）、`exceptionMode=protective`（异常保护，不拖垮宿主）。
- `scope.list` — 声明作用域：`com.android.systemui` 与系统框架 `android`（system_server）。

# MergeShade 更新日志

## 2026-12-20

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

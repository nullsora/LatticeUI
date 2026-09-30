# 随身容器命名整理（2026-09-30）

用户授权的独立纯命名任务；固定比较基线 `1fa3e50563c6d3042a9c11935b1daac74c95bf81`。前台实施子代理直接在当前 `main` 改名，主代理完成最终全量验证并交付；不建 worktree，不推送。仅重命名内部文件、类型、函数、变量、bridge 与非持久化通用翻译键，不改变 Issue 10 库存、授权、交互或持久化行为；不增加旧名 alias／迁移层，不处理 STD-1 或 Issue 11／13。

## 映射

同名文件随声明改名，所有 Kotlin／Java 调用、注册及测试同步：

| 原名 | 当前名 |
| --- | --- |
| `ShulkerAccess`／`ShulkerPackets`／`ShulkerConfig`／`ShulkerLifecycle` | `CarriedContainerAccess`／`CarriedContainerPackets`／`CarriedContainerConfig`／`CarriedContainerLifecycle` |
| `ShulkerClientState`／`ShulkerClientConfig` | `CarriedContainerClientState`／`CarriedContainerClientConfig` |
| `ShulkerClientOptions` | `CarriedContainerKeyMappings`（仅按键映射） |
| `ShulkerClientStateTest` | `CarriedContainerClientStateTest` |
| `ShulkerSlots`／`InventoryShulkerMixin` | `CarriedContainerSlots`／`InventoryCarriedContainerMixin`（同步 mixins.json） |
| 嵌套 `ShulkerInventory`／`latticeui$boxInventory`／getter `inventory(menu)` | `CarriedContainerInventory`／`latticeui$carriedInventory`／`carriedInventory(menu)` |
| bank `prepare`／`load`／`quickMoveFromBox` | `prepareSession`／`bindSession`／`quickMoveFromContainer`；共用 `box`／bank 型 `contents` 改为 `bank` |
| Session `source`／`stack`／`count`／`contents`／`save` | `sourceInventoryIndex`／`sourceStack`／`sourceCount`／`shulkerContents`／`saveShulkerContents` |
| Open／State／client state 的 `source`、服务端 `source(player)` | `sourceInventoryIndex`；来源库存索引与菜单槽号局部分别明确命名 |
| 客户端 `SHOW_TITLE`／`ENDER_SHOW_TITLE`、`showTitle`／`toggleTitle` | `SHULKER_SHOW_TITLE_BY_DEFAULT`／`ENDER_SHOW_TITLE_BY_DEFAULT`、`showTitleByDefault`／`toggleDefaultTitle` |
| 服务端 `ENABLED`／`ENDER_ENABLED` | `SHULKER_ACCESS_ENABLED`／`ENDER_ACCESS_ENABLED` |
| `ShulkerPosition`／`ShulkerPlacement` | `CarriedContainerPosition`／`CarriedContainerPlacement` |
| `planShulkerOpen`／`activateShulker`／`endShulker`／`collapsedShulkerIds` | `planCarriedContainerOpen`／`activateCarriedContainer`／`endCarriedContainer`／`collapsedCarriedContainerIds` |
| `clearShulkerPositions` | `clearCarriedContainerPositionHistory`（清两类历史，STD-2） |
| UI `activeShulkerId`／`pendingShulker` | `activeCarriedContainerInstanceId`／`pendingCarriedContainerOpen` |
| UI 状态接收、悬停切换、请求计数、提示与管理结束回调 | `acceptCarriedContainerState`／`toggleCarriedContainerAtHover`／`nextCarriedContainerRequest`／`showCarriedContainerNotice`、`carriedContainerNotice`／`endCarriedContainer` |

潜影专用私有历史及 checkpoint／store 字段明确为 `shulkerPositionHistory`；公共 `shulkerPositions`／`loadShulkerPositions` 和 `enderPosition`／`loadEnderPosition` 保留。

通用翻译键 `screen.latticeui.shulker.{titled,untitled,end,no_room,pending,closing,finish_drag,illegal_source,already_open,unavailable}` 改为 `screen.latticeui.carried_container.*`；两份 lang 与全部引用同步，显示文案不变。

## 保留名称与机械性证据

- 外部稳定标识不改：六个 `shulker_open/close/ready/closed/click/state` wire ID、registrar 版本 `1`、可改绑 `key.latticeui.shulker`、`carriedShulkerAccess`／`carriedEnderAccess`、`shulker.showTitleByDefault`／`ender.showTitleByDefault`、`carried_shulker`／`carried_ender`、布局 `shulkerPositions`／`enderPosition`。wire 及按键的历史命名以一条精简代码说明保留，不用于掩盖内部漏改。
- 剩余 Shulker：`CarriedKind.SHULKER`／`CARRIED_SHULKER`、两种明确的潜影配置常量、`isShulker`、潜影组件快照／写回与 loot 规则、`shulkerColor` 染色、潜影位置池及专用测试／fixture；原版 `ShulkerBoxSlot/Block/Menu/BlockEntity`；上述稳定 ID 和潜影专用 `disabled/unmaterialized_loot/default_title_*` 文案。`CarriedKind` 不作无必要改名。
- `src` 剩余 **224** 处大小写不敏感 Shulker 匹配已核对分类；旧共享类型／方法／变量／通用翻译键 **0 匹配**。KFF `EventBusSubscriber` 声明随 `CarriedContainerLifecycle`／`CarriedContainerKeyMappings` 改名，主注册、客户端登录退出、创造槽范围与 Java bridge 均同步。
- 基线对照 **33/33** 受影响源码／资源／测试文件通过显式、作用域限定的名称映射后的可执行 token／JSON 比较；操作符、常量、调用顺序、nullable 绑定、操作深度及测试断言不变。除授权翻译键和一处测试失败提示词外，字符串不变；协议写入／读取顺序与布局编码形状未改。此为实现自检，不是独立复审或全量运行证明。
- 证据：`/tmp/opencode/carried-container-naming-{equivalence,identifiers,remaining-shulker}-2026-09-30.log`。自检脚本初次错误泛化 `player.inventory`、shell 缺少 rg 的问题均已修正自检方式并留明记录，无需修改生产代码。

## 实际定向验证

```sh
winpwsh -NoProfile -Command './gradlew.bat compileKotlin compileJava compileTestKotlin compileTestJava processResources test --tests com.nullsora.latticeui.client.CarriedContainerClientStateTest --tests com.nullsora.latticeui.layout.ShulkerLayoutTest --tests com.nullsora.latticeui.layout.EnderLayoutTest --tests com.nullsora.latticeui.client.ManagementPanelTest --tests com.nullsora.latticeui.client.InventorySlotDisplayTest --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

日志 `/tmp/opencode/carried-container-naming-targeted-2026-09-30.log`，退出 0、BUILD SUCCESSFUL。编译 Kotlin／Java／测试 Kotlin 与 processResources 实际执行，compileTestJava NO-SOURCE。XML：**44 项，失败 0、错误 0、跳过 0**，时间 `2026-09-30T06:23:44.703Z`～`06:23:45.769Z`；ClientState 5、ShulkerLayout 13、EnderLayout 7、ManagementPanel 7、SlotDisplay 12。`git diff --check` 通过。

本次无新增行为，沿用既有 seams／断言，不伪造 RED。按用户最新明确要求，**本任务不复审**，不重复 Issue 10 广度复审。执行 checkpoint：`/tmp/opencode/carried-container-naming-implementation-2026-09-30.md`。

## 主代理最终验证

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 本次改名后实际重新执行，日志 `/tmp/opencode/carried-container-naming-final-2026-09-30.log`，退出 0，**BUILD SUCCESSFUL**。
- 全量 JUnit XML：**150 项，失败 0、错误 0、跳过 2**，时间 `2026-09-30T06:48:56.281Z`～`06:49:02.485Z`。两项跳过仍为既有 Windows 符号链接权限用例，不宣称其已通过。
- 专用 GameTest Server **52/52**；日志确认 KFF 自动订阅新的 `CarriedContainerLifecycle`。这是本次新运行，不复用 Issue 10 改名前结果。
- `src` 旧共享类型／函数／变量零匹配；构建产物 `build/libs/latticeui-1.0.0.jar` 包含新共享类、无旧共享类残留；`git diff --check` 通过。
- 仅更新验证记录后提交，未安排复审；Issue 10 原有真实客户端、实际方块及双玩家待验收项仍保留，不因此结案。

## 后续玩家确认

2026-09-30 用户随后反馈“验收无问题，可标记完成”，Issue 10 已按该整体确认结案；此前待验收表述为命名任务交付时的历史状态。结案详见 [Issue 10 验收记录](issue-10-carried-ender-access.md)；没有追加代码变更、测试或命名复审。

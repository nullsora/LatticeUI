# Issue 12：多容器高级生存操作与最小维护性整理

日期：2026-10-02。状态：代理实现、一次独立复审及最终全套自动化验证完成；玩家最终反馈“无问题，可标记完成”。**Issue 12 已结案，无未解决阻塞或待玩家复验。**任务保留 `Status: ready-for-human` 仅表示最后 triage 分类，完成字段为 `Completion: completed`。

任务：[12](../../.scratch/latticeui-core/issues/12-multi-container-advanced-interactions.md)。规格：[v0.6](../../.scratch/latticeui-core/spec.md)。固定基线：`3b799c0f518a1095d12de76452c9a16ad9cafb3d`（已结案 Issue 11）。

## 用户确认与实际范围

用户先要求前台子代理实施，随后要求先全库架构审视与计划；报告位于 `/tmp/opencode/architecture-review-20261001-153230.html`，未放入仓库。通过提问工具确认后才改代码：

1. 普通双击保留原版两轮，每轮先基础 `InventoryMenu` 编号顺序，再按随身容器接受打开顺序、内部 `0～26`；隐藏基础槽位合法参与，失效随身容器不参与。保留原版结果槽排除、取出检查、持有量上限和回调。
2. Shift＋双击保留原版同一真实库存范围，不批量搬空其他容器；原 Shift 路线不改变。
3. 两个全局标题默认值从 E 管理面板移至 NeoForge Mods 中 LatticeUI 的原生 CLIENT 配置。原生 CLIENT／SERVER 导航及权限保留；当前实例标题仍在管理面板。
4. Java→Kotlin 仅转换两个布局连接端点文件；保留入口、事件桥接、薄 Mixin 和既有 Java GameTest。不重写物品操作，不拆大文件，不实现后续 Issue 13／14。

测试 seam 仍为已确认的布局会话、真实服务端物品交互会话，以及本轮明确确认的现有连接端点行为入口。真实配置导航、手势、显示和快速连续输入不能用服务端测试代替。

## 实现概要

| 改动 | 说明 |
| --- | --- |
| `MenuClickGuardMixin` | 操作内建立并在 `finally` 恢复扫描视图；只拦截 `PICKUP_ALL` 候选查找和两处扫描长度。实际点击目标 ordinal 0 保持原样，匹配数限定为 1／2。 |
| `CarriedContainerAccess` | 基础槽位加按 token 打开顺序的有效 bank；保留真实 Slot，按对象身份避免重复视图处理。已授权 finishing bank 沿用既有操作内生命周期。 |
| `CarriedContainerClientState` | 镜像绑定保存实际接受的 token；清除 bank 时清除其顺序身份，预测不依赖复用 bank 编号。 |
| `LatticeUIConfigScreen` | CLIENT 限定的 MOD 总线 setup 注册原生配置工厂；common 入口不引用 `Screen`。 |
| 客户端／服务端配置、语言资源 | 原配置键、默认 true 与权限不变，增加唯一名称与说明翻译，删除面板全局开关和旧文案。 |
| `ClientTransferLayoutScope`／`TransferLayoutEndpoints` | Kotlin 保留静态调用 owner、可空连接、同连接重入和引用身份比较；状态策略为 internal，未新增抽象框架。 |
| `MultiContainerInteractionGameTests` | 新文件集中七个多容器行为矩阵，保留已有测试文件，只更新旧预测测试的实际 token 绑定。 |

没有重排真实槽位、修改槽位编号或复制整份原版点击算法；菜单持有物仍是唯一鼠标持有物。原版 `mayPlace`／`mayPickup`、`canTakeItemForPickAll`、`safeTake`、合成回调和剩余物路径继续执行。此 slice 对当前固定 Minecraft 1.21.1 源码核验；将来升级需重新核对注入点。

## 自动化证据

### RED→GREEN 与定向集成

- 配置代理记录：管理面板新行为用例先 RED（9 个测试、1 个预期失败），移除全局按钮后 GREEN。配置工厂实际编译通过。原临时日志在恢复时已不可读取，不将其冒充主代理保存的原始日志。
- Kotlin 代理记录：原 Java 端点 5 个用例通过，新引用身份用例在 Java 上亦通过，再转 Kotlin。它是行为保持回归，不声称伪造 RED。最终六个端点用例由主代理重新执行。
- 收集顺序稳定 RED：64 个 GameTest 中仅 `doubleCollectUsesBaseThenOpenOrderAfterEarlierBankIsReused` 失败。A 关闭后 C 复用 A 的 bank，旧实现按 C→B 取物，与用户确认的 B→C 不一致。
  - 原始日志：`/tmp/opencode/issue12-red-gametest.log`。
- 最小局部接入 GREEN：`/tmp/opencode/issue12-green-order.log`。
- 七个多容器矩阵完成后，70/70 required GameTest 通过、构建成功：`/tmp/opencode/issue12-matrix-prediction.log`。
- 主代理重新执行 Kotlin／Java 编译及七个相关 JUnit 文件：65 个测试，0 失败／错误，1 个既有 Windows 符号链接权限跳过；`/tmp/opencode/issue12-main-targeted-2026-10-02.log`。编译产物当时为 up-to-date，测试任务实际执行。

主代理定向命令：

```sh
winpwsh -NoProfile -Command './gradlew.bat compileKotlin compileJava test --tests com.nullsora.latticeui.client.ManagementPanelTest --tests com.nullsora.latticeui.client.ManagementPanelWarningTest --tests com.nullsora.latticeui.client.TransferLayoutEndpointsTest --tests com.nullsora.latticeui.client.CarriedContainerClientStateTest --tests com.nullsora.latticeui.layout.ShulkerLayoutTest --tests com.nullsora.latticeui.layout.EnderLayoutTest --tests com.nullsora.latticeui.layout.LayoutTransferTest --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

### 服务端行为矩阵

| 新 GameTest | 已观察结果 |
| --- | --- |
| `doubleCollectUsesBaseThenOpenOrderAfterEarlierBankIsReused` | 基础提供 3、先开的 B 提供 8、后开的 C 仅提供 1，持有量 64；关闭的 A 不参与，两个来源写回正确，真实槽位不变。 |
| `nativeCollectRetainsTwoPassesAndReversesBanksAndLocalCellsForButtonOne` | 未满堆先于满堆；原版 button 1 反转容器及本地槽位序列，不新增客户端手势。 |
| `nativeLeftAndRightDragRespectPartialLimitsAndIllegalTargetsAcrossThreeBanks` | 主物品栏＋两个潜影盒＋末影箱分配；部分堆上限、重复目标、装备／结果槽拒绝、潜影盒禁止嵌套及独立写回。 |
| `interruptedMultiBankDragKeepsFullCursorAndSiblingsRejectLateOperations` | 来源替换、末影来源纳入拖拽、数量变化均取消未提交分配，持有 17 不变；旧 Click／Ready 拒绝，兄弟访问可继续操作。 |
| `nativeSourceHotbarOffhandThrowAndShiftKeepCommittedContentsAndSiblingAccess` | 数字键／副手交换、丢弃一个／全部、Shift 来源移动后内容保留；只结束对应访问，真实掉落实体数量与剩余来源守恒。 |
| `activeMultiBankCollectExcludesResultAndNativeCraftCallbacksRemaindersAndArmorRestrictionsRemain` | 收集不消费匹配合成结果；正常取出触发真实合成回调、蜂蜜瓶剩余物保留；绑定诅咒阻止取出、Shift、交换和丢弃。 |
| `realNativePredictionMatchesServerOpenTokensAfterBankReuseInBothCollectDirections` | 使用真实预测菜单与实际同步 deltas；复用 bank 后正反向预测库存／持有物一致，服务端写回的来源组件经实际同步一致，清除 bank 后不再参与。 |

此外保留并执行原 63 个 GameTest，包括操作内间接来源失效仍完成已授权扫描、普通菜单收集结果限制、原生装备／合成、来源安全、36 个直接来源及多玩家隔离。隐藏基础槽位服务端不持有显示过滤信息；下方真实客户端清单独立于“等价槽位”自动化测试，最终以玩家整体接受结案，不将自动化冒充隐藏模块演示。

### 中断命令恢复

配置代理最后尝试通过 Python 读取 `runServer` 输出，等待 `Done` 后发送 `stop`；用户指出卡住并中断。该命令没有可确认的启动、退出或原始日志，**不计为专用服务器验收成功**。恢复时子会话 idle，未发现本次构建遗留进程，没有回滚改动。后续仅运行有限时的 `runGameTestServer`，不重启交互式等待脚本。

### 最终全套验证

修复 S12-01 并完成同代理限定核验后，主代理执行一次最终全套验证：

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 原始日志：`/tmp/opencode/issue12-final-build-2026-10-02.log`。
- `BUILD SUCCESSFUL in 30s`；`test` 实际执行，覆盖全部 14 个 JUnit 文件。
- JUnit XML 汇总：166 个测试，0 failures／errors，2 个既有 Windows 符号链接权限跳过（`LayoutPersistenceTest`／`LayoutTransferTest`）。
- `All 70 required tests passed :)`；服务端 GameTest 运行覆盖服务端模组加载与实际库存操作，不能替代客户端专用注册或 GUI 验收。
- 配置修复编译日志：`/tmp/opencode/issue12-kff-fix-compile-2026-10-02.log`，`compileKotlin` 实际执行成功；最终全套里的 Kotlin／Java 编译为 up-to-date，不重复宣称二次编译。
- 实际字节码：`/tmp/opencode/issue12-kff-fix-javap-2026-10-02.log`，`clientSetup` 为 `ACC_PUBLIC, ACC_FINAL`、不含 `ACC_STATIC`，保留 SubscribeEvent／CLIENT／MOD。
- `git diff --check` 通过；两份语言 JSON 解析正常，146 个键集合一致。
- 产物：`build/libs/latticeui-1.0.0.jar`，514718 字节。没有推送；此后记录更新不改生产／测试代码，不需要重复全套构建。

## 一次独立广度复审与发现清单

2026-10-02 已完成一次独立 Standards／Spec 双轴广度复审，比较命令为 `git diff 3b799c0f518a1095d12de76452c9a16ad9cafb3d...HEAD`，当时候选提交 `6ce0fbd`。审查为只读静态核验，不冒充新运行或真实客户端验收；后续只复用同一审查代理定向核验，不重新扫描已结案 Issue 10／11。发现分别保持所属轴，不相互抵消。

### Standards

独立代理 `ses_f0301d5feffe3Hq7IAr2HcD191`：0 个硬性违规、0 个有依据的 smell 发现。检查了限定 Mixin、真实 Slot 保留、客户端隔离、引用身份、行为测试 seam 和未冒充人工完成的任务记录。

### Spec

独立代理 `ses_f0301d5f6ffepT1Zg3eg2HuF2s`：1 个错误实现发现，无另列范围扩张或缺失要求。

| 编号 | 原发现与证据 | 主代理裁定 | 处理与限定核验 |
| --- | --- | --- | --- |
| S12-01 | `LatticeUIConfigScreen` Kotlin object 的 `@SubscribeEvent clientSetup` 带 `@JvmStatic`。KFF 5.12 把 object 实例交给 event bus，bus 8.0.5 拒绝实例中的 static handler，会阻止客户端模组加载，违反规格的原生配置入口要求。 | `BLOCKER`（已解决）：在本轮完成前修复；不是虚构已观察客户端崩溃，证据为固定依赖源码及已编译字节码。 | 已移除该 handler 的 `@JvmStatic`，编译及字节码核对通过。同一 Spec 审查代理第 1 轮确认实例方法与 KFF／event bus 匹配，原拒绝路径消除；没有修复引入的新阻塞。连接端点 Java bridge 静态方法保持。 |

本轮使用广度预算 1 次，修复与同代理定向核验 1 轮，保留 S12-01 历史记录。Standards：0 发现；Spec：1 个原阻塞已解决、0 个未解决阻塞。主代理此前接受代码交付，随后收到下文玩家整体接受并结案；不重新开启复审。

## 真实客户端验收清单（已获玩家整体接受）

本轮交付产物为 `build/libs/latticeui-1.0.0.jar`，验收要求客户端／服务端均安装。以下是当时交给玩家的清单，未通过脚本操作或截图代验。现已收到玩家对本次交付的整体接受，保留清单作为验收范围，不声称获得逐项原始操作记录：

1. `Mods → LatticeUI → 配置 → 客户端设置` 下两项默认值存在、中英文正确；原生 Undo／Reset／Done 与持久化正常。多人环境 SERVER 不能编辑；本地世界遵循原生加载与权限规则。
2. E 管理面板不再有两个全局默认按钮；当前活动潜影盒／末影箱仍能切换标题。修改默认后仅后续显式新开读取，当前实例不变；导入／重置布局不改全局默认。小窗口分页、滚动、底部入口可达且不穿透。
3. 打开两个潜影盒＋末影箱，左右键跨模块拖拽，覆盖未满堆、上限和非法目标；屏幕预测、松手后服务端与鼠标持有物一致。
4. 普通双击先背包、再打开顺序。关闭较早容器再开新容器，确认不按复用位置优先；隐藏基础模块仍合法参与，合成结果不被收集。
5. Shift＋双击只处理所在真实库存；其他潜影盒／末影箱不一起搬空。装备限制、正常合成取出与剩余物正确。
6. 数字键／副手交换、Q／Ctrl＋Q、Shift 移动来源，访问先结束，其他模块可继续；被移动潜影盒保留刚编辑的内容。
7. 快速连续拖拽／双击／交换／关闭；拖拽途中来源失效，后续旧操作不生效、持有物不丢不重。可用的延迟场景也记录实际结果，不补造网络延迟或操作计数。

## 玩家最终反馈与结案

2026-10-02 用户指示：`/handoff 无问题，可标记完成`。主代理依据已记录的自动化、独立复审／限定核验和这次整体接受，将 Issue 12 标记 `Completion: completed`，完成日期为 `2026-10-02`。本次反馈同时接受已确认的配置入口迁移与两份连接状态 Kotlin 转换，不扩大到报告中的其他架构建议。

用户没有提供逐项手势演示、快速连续操作计数、实际网络延迟值或原始多人日志；这里只记录整体反馈，不补造数据，不把原先中断的 `runServer` 命令改写成成功，也不重新要求已接受范围的人工验收。以上“待验收”历史文字只描述当时状态，最新状态以本节和任务完成字段为准。

本次结案只改记录，不改生产／测试代码，不重复构建或再开广度复审。后续依赖按任务完成字段解除，但恢复／公共层及独立维护性工作尚未启动，等待用户指定下一步。

## 架构审视的非阻塞后续

- `LayoutSession`／`LayoutStore`／绘制计划具有有效 depth，不按行数拆分。
- 宿主随身访问协作、布局传输回调在出现真实公共层宿主后再评估；保留跨屏幕回执的独立生命周期。
- 双端传输定义与处理职责有依赖摩擦，但未证明加载故障；不在本轮扩展重构。
- CI 当前只跑 build，后续评估 GameTest 的 CI 执行和日志；README 模板、格式工具、共享 GameTest 模板所有权可独立处理。
- 其他 Java 可转换不等于现在值得转换；薄 Mixin 保留，Java GameTest 迁移须独立验证 20 个测试发现及共享模板初始化。

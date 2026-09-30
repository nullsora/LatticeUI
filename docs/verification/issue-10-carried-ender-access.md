# Issue 10：随身末影箱访问——验收记录

任务：[10 随身末影箱访问](../../.scratch/latticeui-core/issues/10-carried-ender-access.md)；依据：[本体规格](../../.scratch/latticeui-core/spec.md)、[ADR 0004](../adr/0004-separate-carried-container-position-history-from-access.md)。固定基线：`c934ce00c59b195f1cbce4ae676683d081247662`。

**2026-09-30：实现、阻塞修复、定向核验及命名整理后的全量自动化均已通过；用户反馈“验收无问题，可标记完成”，主代理按整体验收确认关闭 Issue 10。** 后文开发阶段的“待验收”表述保留为历史，当前状态以本段及末尾玩家确认为准。

## 实现证据

- 共享访问当前命名为 `CarriedContainerAccess`／`CarriedContainerPackets`／`CarriedContainerClientState`，以 `CarriedKind` 区分两种来源，保留一份玩家 `InventoryMenu`、一份 cursor、一组稳定的 `46..72` 槽。潜影盒与末影箱二选一，多个末影箱来源不能增加模块或容量；不实现 Issue 11 并行或 Issue 13 自动恢复。
- 服务端末影箱槽 bank 的读、写、移除及变更直接委托请求发送者的 `player.enderChestInventory`，不复制后写回，不读取或写回末影箱来源的 `CONTAINER`。关闭仅撤权并解绑视图，真实末影库不清空；潜影盒继续即时组件写回、禁止套娃，末影箱遵循普通槽放入规则，允许潜影盒。
- Open 仅预留原槽／原引用／原数量及 token。客户端补槽、成功激活可见模块后才 Ready；Ready 前原生完整快照最多 46 槽，包含已经扩展过的菜单。迟到 Ready、旧／伪造／跨玩家 token 不授权。
- 仅登记活动或 pending 的服务端末影箱来源引用；薄 `ItemStack.setCount` Mixin 在实际数量变更前转发撤权规则，关闭时注销引用。菜单内撤权立即取消后续授权，但已通过验证的原版操作在同一 backing 上稳定完成，退出操作后才解绑和重置 quick-craft；不递归调用 `menu.clicked`。真实菜单验证覆盖直接拆分、间接 Shift 合入、双击扫描、原版自动拾取及 `ContainerHelper` 部分清除。
- 末影箱来源加入拖拽分配时结束访问、取消未提交分配并保留整个 cursor；客户端在原版拖拽预览纳入来源前取消，提示重拖。潜影盒既有不可堆叠来源特例保留。普通拿起、Shift、数字键和单个丢弃先关闭再正常移动。
- 保留 `carriedShulkerAccess`，新增独立默认 true 的 `carriedEnderAccess`，不更改服务端配置注册文件。保留可改绑 V 键的 `key.latticeui.shulker` ID，显示名改为随身容器；新增独立默认 true 的 `ender.showTitleByDefault`，每次新开读取。
- `CARRIED_ENDER` 单实例，27 格，带／不带标题 `162×63`／`162×54`；固定本地化末影箱标题、白字、中性已有材质、浅绿来源标记。显示与命中共用变体几何，活动管理／编辑／收起／结束路径复用，不手动添加或 hide/restore；创造物品栏仍只包装原生 46 槽。
- 本地 JSON 仅保存最后一个 `enderPosition`（锚点和网格偏移），与潜影盒八候选池独立，不含来源、token、变体、库存或授权。不导出两类位置；活动模块从保存、导出、导入和本地载入中排除。成功导入／重置清两类位置，失败导入回滚保留；无空间或迟到布局确认不能留下隐形活动模块。

## 已执行自动化

以下阶段记录均在 Windows 环境前台执行，使用已有离线 Gradle 缓存。日志保存在 `/tmp/opencode/`；最终主代理完整构建结果见本文末节，阶段记录不替代最终结果。

### 真实菜单行为 RED → GREEN

命令：

```sh
winpwsh -NoProfile -Command './gradlew.bat runGameTestServer --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

| 切片 | RED 证据 | GREEN 证据 |
| --- | --- | --- |
| 直接堆叠末影箱来源及真实库取放 | `issue10-gametest-red-entry.log`：编译成功后行为断言失败 `direct stacked ender source must authorize` | `issue10-gametest-green-entry.log`：39/39 |
| 来源数量先变更再恢复仍必须撤权 | `issue10-gametest-red-count.log`：行为断言失败 `any actual count mutation must revoke immediately, even before a restoring merge` | `issue10-gametest-green-count.log`：40/40 |

后续测试逐项加入、验证已有实现，不将直接通过的回归测试宣称为新 RED。命令同上；`stable-shift` 轮还在同一调用加入 `compileKotlin compileJava compileTestKotlin compileTestJava processResources`。

| 日志文件 | 结果／新增行为 |
| --- | --- |
| `issue10-gametest-stable-shift.log` | 41/41；间接合入期间真实 backing 稳定，外部数量修改前撤权同步 |
| `issue10-gametest-pickup-clear.log` | 42/42；原版 Inventory 自动拾取、部分 clear、拆分 |
| `issue10-gametest-drag-cancel.log` | 43/43；来源纳入拖拽取消全部未提交分配，后续普通点击正常 |
| `issue10-gametest-switches.log` | 44/44；开关四组合，pending／active 分别关闭 |
| `issue10-gametest-player-isolation.log` | 45/45；两个真实 ServerPlayer 各自末影库，跨玩家 Ready／Click／Close 拒绝 |
| `issue10-gametest-chest-alternating.log` | 46/46；原版 ChestMenu 同库往返、交替两种容器、27 容量、末影库允许潜影盒、持有物关闭 |
| `issue10-gametest-source-moves.log` | 47/47；普通拿起、Shift、数字键、单个丢弃及物品守恒 |
| `issue10-gametest-collect.log` | 48/48；双击间接撤权仍完成本次真实库存扫描 |
| `issue10-gametest-normal-drag.log` | 49/49；玩家格与末影格间正常拖拽，共用 cursor |
| `issue10-gametest-sources-ready-creative.log` | **50/50**；非直接来源拒绝、关闭／替换后的迟到 Ready、创造模式原生包装；包含既有 38 项回归 |

最后一轮 50/50 在布局补充测试和记录收尾之前执行；收尾没有更改生产实现，也没有重跑 GameTest。上述自动化 ServerPlayer 和 ChestMenu 测试不等于真实客户端双玩家或实际放置方块验收。

### 布局／客户端测试

单类 RED/GREEN 日志为 `issue10-layout-{red,green}-{activity,position,persistence}.log` 和 `issue10-client-{red,green}-{kind,geometry,management}.log`，分别验证活动创建、独立最后位置、本地保存、种类及关闭屏障、27 格显示／命中、活动管理按钮。使用 `test --tests <对应类> --offline --no-daemon --console=plain`；RED 均为行为断言失败，不是编译错误。

收尾按顺序运行 `EnderLayoutTest --rerun`：

- `issue10-layout-space-check.log`：无空间／迟到确认／收起测试通过。
- `issue10-layout-import-success.log`：导入成功同时清两类位置，内存及磁盘一致。
- `issue10-layout-import-rollback.log`：真实文件锁 I/O 失败后恢复布局、两类位置及原磁盘内容。
- `issue10-layout-import-filter.log`：活动末影模块不导出；导入及手工编辑本地文件不能重建两种授权视图。

最后一次编译检查及指定五类定向回归：

```sh
winpwsh -NoProfile -Command './gradlew.bat compileKotlin compileJava compileTestKotlin compileTestJava processResources test --tests com.nullsora.latticeui.layout.EnderLayoutTest --tests com.nullsora.latticeui.layout.ShulkerLayoutTest --tests com.nullsora.latticeui.client.ShulkerClientStateTest --tests com.nullsora.latticeui.client.InventorySlotDisplayTest --tests com.nullsora.latticeui.client.ManagementPanelTest --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

`issue10-targeted-final.log`：BUILD SUCCESSFUL；编译／资源任务为 UP-TO-DATE（生产代码先前已编译），test 重新执行。读取本轮 `build/test-results/test/TEST-*.xml`：**44 项，失败 0、错误 0、跳过 0**；EnderLayout 7、ShulkerLayout 13、ClientState 5、SlotDisplay 12、ManagementPanel 7。不是全量 JUnit。`git diff --check` 通过。

## 固定基线复审发现及裁定

比较命令：`git diff c934ce00c59b195f1cbce4ae676683d081247662...HEAD`；广度复审候选提交 `0d5159d`。2026-09-30 前台独立 Standards／Spec 各完成一次广度复审；后续仅复用同一审查代理定向核验，不清除历史发现。

| ID／轴 | 发现 | 主代理裁定及处理 |
| --- | --- | --- |
| STD-1／Standards | 末影 bank 继承 `SimpleContainer.removeAllItems()`；该辅助方法读取空的本地列表再调用已委托的 `clearContent()`，若未来调用会返回空列表却清真实末影库。当前仓库无调用。 | **FOLLOW_UP**：潜在继承契约问题有效，但不在当前可达取放路径；后续整理 bank 的 `Container` 边界时处理，不扩展本票。 |
| STD-2／Standards | `clearShulkerPositions()` 实际同时清潜影池和末影最后位置，名称不能体现破坏性操作的完整语义。 | **FOLLOW_UP → 用户授权此次任务已修**：原裁定为有效的通用命名改进，所有调用均要求清两类历史，未违反当时行为，故当时不扩大修复。2026-09-30 独立命名任务改为 `clearCarriedContainerPositionHistory()` 并同步全部调用；本次用户明确不复审，定向 44/44，改名后完整构建成功、全量 JUnit 150 项 0 失败 2 跳过、GameTest 52/52。 |
| SPEC-1／Spec | 来源在快捷栏时，用数字键交换到末影模块空格／有物格：服务端在稳定操作前结束并解绑，随后拒绝附加槽操作；客户端已预测移动而服务端返回成功，仅差量同步可能残留来源显示错误。 | **BLOCKER → 已修、定向核验通过**：round1 将已通过 token／Ready 校验的 click 稳定区前移到 HEAD 守卫之前；只允许末影来源交换入当前附加槽在撤权后完成本次操作，再解绑并发送最终完整快照。真实菜单 RED→GREEN、拒绝路径与既有回归 52/52；原 Spec 审查代理确认已解决且未发现新阻塞／权限扩大，主代理解除阻塞。 |
| TEST-1／最终验证 | 全量 JUnit 的两项旧默认模块期望只排除潜影盒，误把新增末影活动模块当作默认基础模块。 | **BLOCKER → 已修、定向核验通过**：仅将测试期望改为规格独立七基础模块清单，保留 shared 全类型拒绝断言；单类 21/21，原 Spec 审查代理第 2 轮确认未掩盖产品错误或削弱边界，生产代码未再变更。 |

本轮 Standards 未发现硬标准违规，两项判断项均为非阻塞；Spec 的一项阻塞及最终验证的测试期望阻塞均已解除。玩家尚未执行真实验收，不据此结案。

### SPEC-1 round1 定向修复证据

- 仅修改 `ShulkerAccess.kt` 的当前操作稳定区、末影来源交换例外及最终完整同步，未修改客户端预测路径或两个 Standards FOLLOW_UP。
- `click` 在全部 token／Ready／玩家／动作校验成功后才建立外层稳定区；原版 HEAD 来源守卫先撤权，随后仅允许已授权的末影来源 `SWAP` 到 `46..72` 继续原版操作。原有 doClick 包装和外部／原版入口守卫保留，try/finally 在整个操作结束后解绑。
- 此例外结束时发送完整最终快照，既修正玩家栏，也清空预测镜像的附加 bank；不能只依赖原本为空的槽在解绑后的差量。潜影盒换入自身盒仍取消，普通玩家格来源交换和取消来源拖拽规则不变。
- 新增两个 GameTest：一个表驱动空格／有物格的交换、真实库与来源组件／cursor 守恒，以及真实原版预测菜单经公开同步边界更新后全部 73 槽的一致性；另一个验证未授权原版附加槽、pending／迟到／旧／伪造／跨玩家请求仍拒绝，并保留潜影盒禁套娃与普通玩家槽交换。预测菜单不是真实客户端 Screen，实际客户端时序仍待玩家验收。
- 首次测试夹具运行 `issue10-fix-round1-red.log` 因预测菜单在 ServerLevel 写入空合成槽触发非 ServerPlayer 类型转换失败，**不是行为 RED**。仅修正同步夹具为应用变化值后，`issue10-fix-round1-red-behavior.log` 编译成功，51 项中唯一失败为 `tokened hotbar source swap must complete against the real ender backing before detach`，明确复现 SPEC-1。
- 修复后 `issue10-fix-round1-green-swap.log` **51/51**；补拒绝路径回归后 `issue10-fix-round1-green-regression.log` **52/52**（比候选新增 2 项，含既有 50 项）。两轮绿色均同时完成 Windows 离线编译检查；没有运行完整 build 或全量 JUnit。命令、关键行及全部日志见 `/tmp/opencode/issue10-fix-round1-2026-09-30.md`。
- 命令（行为 RED 轮只运行 `runGameTestServer`，其余轮包含下面编译任务）：

```sh
winpwsh -NoProfile -Command './gradlew.bat compileKotlin compileJava compileTestKotlin compileTestJava processResources runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

本节为实现者修复及自动化证据。主代理随后复用原 Spec 审查代理做第 1 轮定向核验：授权与稳定区正确收束、空／有物交换实际完成、完整最终快照修正预测、cursor／来源组件守恒；旧／未授权／跨玩家及潜影盒规则未扩大。审查代理确认 SPEC-1 已解决、无新的可证实阻塞，主代理采纳并解除。

## 玩家验收步骤（已获玩家整体确认）

由玩家自行操作真实 Minecraft 客户端；不通过脚本操作或截图代替验收。准备一堆末影箱、另一个末影箱来源、普通／染色潜影盒、可核对数量的物品，以及实际放置的末影箱。

用户于 2026-09-30 整体确认“验收无问题，可标记完成”。下表保留验收操作与预期；未收到逐项客户端／方块／双玩家操作日志，不虚构分项细节。

| 编号 | 操作 | 预期 |
| --- | --- | --- |
| E1 | 生存主栏／快捷栏悬停末影箱按可改绑 V；副手、cursor、容器内部来源尝试；同时再开另一个来源或潜影盒 | 有效来源展开一份 27 格；非法来源拒绝；第二访问明确拒绝，不增加容量。 |
| E2 | 随身取放、左右键、Shift、数字键、丢弃、普通跨格拖拽与双击；特别核对快捷栏末影来源数字键交换入末影空格／有物格；放入潜影盒；持有物结束访问／关闭 GUI | 真实库与 cursor 守恒；来源交换先结束访问再正常完成，玩家栏显示与服务器一致；Shift 只回玩家栏；末影库可放潜影盒；潜影盒仍不能套娃。 |
| E3 | 随身关闭后打开实际放置的末影箱取放，再回随身入口 | 两条入口内容一致，关闭不清库；末影箱来源物品不承担库存写回。 |
| E4 | 移动来源；拆分、合并、单个丢弃、自动拾取合入、指令部分 clear；替换同类同数量来源 | 每次数量或引用变化先结束访问，正常操作不锁死；须显式重开，旧来源不续绑。 |
| E5 | cursor 持有末影箱，拖拽先经过普通／末影格，再将来源纳入；结束后重新拖拽 | 原分配取消，cursor 全部保留，提示重拖；后续首个普通点击正常，无未提交操作残留。 |
| E6 | 分别开关两种服务器功能，覆盖四组合及 pending／活动时关开；交替潜影盒→末影箱→潜影盒 | 只影响对应功能；显示反馈正确，旧 token 不生效，内容与放入限制不串库。 |
| E7 | 重命名来源、切换带／不带标题、分别修改两种默认标题设置；不同 GUI 缩放及奇数窗口 | 末影标题固定本地化且白字，中性材质，浅绿来源标记；潜影盒视觉不变；尺寸与命中一致，每次新开读取独立默认值。 |
| E8 | 管理结束／编辑移除／收起、重开；移动位置；成功／失败导入、重置及无空间 | 不 hide/restore 或自动恢复授权；末影箱仅记最后位置，潜影池独立；成功清两类、失败保留，无隐形可操作库存。 |
| E9 | 生存访问后切创造物品栏标签；关闭、断线及高延迟连续输入 | 快捷栏只出现原生包装与正常 tooltip；无不可见访问或物品重复／丢失，关闭屏障正常。 |
| E10 | 专用服务器两位真实客户端玩家同时访问各自不同的末影库，互相核对实际方块及随身结果 | 各自库存／cursor／授权完全隔离；不因相同来源槽或来源堆数串库。 |

## 当前验收状态与后续边界

- 一次独立广度复审与同一原 Spec 审查代理两轮有限定向核验已完成，当前无未解决阻塞。STD-2 已在用户另行授权的纯命名任务中修复；STD-1 仍为非阻塞 `FOLLOW_UP`，未擅自展开后续工作。
- 真实客户端及实际方块／多人验收由玩家承担；玩家已给出整体通过确认，代理未操作客户端或代造分项日志。客户端状态／几何与 GameTest 证据仍与玩家反馈分别记录。
- 双端需使用本次相同实现；开发阶段按当前协议实现，不提供旧协议迁移。并行访问及 GUI 自动恢复明确不属于本票。

## 第二轮有限收尾：默认模块测试期望修正（2026-09-30）

- 保留前述实现、复审及修复历史。本轮只修改 `InventoryLayoutTest.kt` 和记录，不修改生产代码，也不重新处理 SPEC-1 或 FOLLOW_UP。
- 主代理首次完整 `build runGameTestServer --rerun --offline --no-daemon --console=plain` 日志 `/tmp/opencode/issue10-final-build-2026-09-30.log`：GameTest **52/52**，JUnit **150 项、失败 2、跳过 2**，整体 BUILD FAILED。两项失败均在 `InventoryLayoutTest` 原 187／301 行：旧期望 `ModuleType.entries.filter { it != CARRIED_SHULKER }` 把新增 `CARRIED_ENDER` 算入默认模块，实际只有规格要求的七基础模块。该次全量失败不是最终通过结果。
- 最小反馈命令：

```sh
winpwsh -NoProfile -Command './gradlew.bat test --tests com.nullsora.latticeui.layout.InventoryLayoutTest --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- `/tmp/opencode/issue10-defaults-red.log`：退出 1，XML **21 项、失败 2、错误 0、跳过 0**，复现同两处旧期望；shared overlay 遍历全部类型并拒绝实例化的前置断言已经通过。
- 按证据排序诊断：①旧期望过时；②默认创建错误（明确规格清单后仍会失败）；③shared overlay 边界回归（其拒绝／空集合断言会失败）。仅把三处默认类型期望改为独立列举的七基础模块：主物品栏、快捷栏、控制、装备、副手、玩家预览、合成。未用 `entries.filter { !it.isCarried }` 重算生产定义；因此仍能捕获错误创建任何活动模块。shared 全类型遍历、空集合及其余断言不变。
- `/tmp/opencode/issue10-defaults-green.log`：同一命令退出 0，**21/21**；XML 时间 `2026-09-30T05:10:24.870Z`，失败／错误／跳过均 0。`compileTestKotlin` 实际执行成功，生产编译任务 UP-TO-DATE，`compileTestJava` NO-SOURCE；无需改产品，确认假说①。
- 实现者本轮没有重新运行全量 JUnit、build 或 GameTest；详细 checkpoint 为 `/tmp/opencode/issue10-defaults-fix-2026-09-30.md`。主代理随后复用原 Spec 审查代理第 2 轮仅核验测试修正：确认独立七模块清单仍能捕获误创建／缺失／重复，shared 全类型拒绝及空集合断言保留，未掩盖产品错误或削弱验收；SPEC-1 生产修复未再改变。真实客户端及双玩家待验收项保持不变。

## 主代理最终全量验证（2026-09-30）

修复和定向核验后，在当前主目录 `main` 重新执行完整命令：

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 日志：`/tmp/opencode/issue10-final-build-green-2026-09-30.log`，退出 0，**BUILD SUCCESSFUL**。`--rerun` 使全量 `test` 和 GameTest 实际重新执行，未使用上轮定向结果冒充全量。
- 读取本轮 `build/test-results/test/TEST-*.xml`：14 个测试套件，**150 项，失败 0、错误 0、跳过 2**；XML 时间 `2026-09-30T05:14:32.047Z`～`05:14:35.429Z`。
- 两项跳过为既有 Windows 符号链接权限用例：`LayoutPersistenceTest.reader rejects symbolic layout path without touching target`、`LayoutTransferTest.mode missing file and symlink protections do not mutate layout`；不宣称这两项已通过。
- 专用 GameTest Server：**52/52 required tests passed**，包含原有潜影盒／原生背包回归、末影真实库、来源变化、独立配置、多人 token 隔离及数字键交换完整同步。
- 构建产物：`build/libs/latticeui-1.0.0.jar`。本轮之后仅更新验收记录，不修改已验证生产代码。
- 主代理接受代码候选：当前无未解决阻塞，保留两项 Standards FOLLOW_UP；仍需玩家按 E1～E10 验收真实客户端、实际方块入口及两位真实客户端的专用服务器场景，不填 `Completion: completed`。

## 用户授权命名整理（2026-09-30）

在用户确认的新固定基线 `1fa3e50563c6d3042a9c11935b1daac74c95bf81` 后，独立完成随身容器共享文件、类型、函数、变量、bridge 及通用翻译键语义改名，未改变库存／授权／交互／持久化行为或外部稳定标识。STD-2 按此次授权改名已修，STD-1 保留不处理；前述 Issue 10 复审、旧名称、行号和日志均为历史证据，不回写旧结果。

指定五类定向 JUnit **44/44**、编译／资源检查及 diff 检查通过；基线可执行内容的显式名称映射自检 **33/33**，旧共享名称／通用翻译键在 src 无匹配。按用户最新明确要求，**此次不复审**。

主代理随后在改名后的当前目录重新运行完整 Windows 离线 `build runGameTestServer --rerun --offline --no-daemon --console=plain`：**BUILD SUCCESSFUL**；全量 JUnit **150 项、失败／错误 0、跳过 2**（既有 Windows 符号链接权限用例），专用 GameTest **52/52**。日志 `/tmp/opencode/carried-container-naming-final-2026-09-30.log`；确认 KFF 新生命周期类已订阅，产物 `build/libs/latticeui-1.0.0.jar` 不残留旧共享类。并非复用改名前结果，人工待验收项仍保留，不结案。

完整映射、稳定标识及剩余 Shulker 的专用含义见 [命名整理验证记录](carried-container-naming.md)；执行结果与日志索引 `/tmp/opencode/carried-container-naming-implementation-2026-09-30.md`。

## 玩家最终确认与完成判断（2026-09-30）

- 用户在完成代码与命名整理后反馈原文：**“验收无问题，可标记完成。”** 主代理据此接受 E1～E10 所列范围的整体玩家验收，并将本地 Issue 10 标为完成；未收到单独的逐项操作／多人日志，不扩写具体细节。
- 结案依据为玩家整体确认、命名整理后完整构建与全量 JUnit／GameTest、已保留的广度复审和阻塞定向核验记录。最新自动化及命名范围见 [命名整理验证记录](carried-container-naming.md)，不是再次运行或新增复审。
- 结案只更新文档，生产代码仍为 `248f550` 验证过的实现，未重新运行测试、不推送。无待处理阻塞，STD-1 保留为非阻塞后续建议。
- 后续 [Issue 11](../../.scratch/latticeui-core/issues/11-parallel-container-management.md) 可以在用户明确启动后实现多容器并行；[Issue 13](../../.scratch/latticeui-core/issues/13-source-validation-access-restore.md) 再处理 GUI 重开恢复，不因本票结案而自动实施。

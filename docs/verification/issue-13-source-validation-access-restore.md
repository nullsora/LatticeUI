# Issue 13：来源核验与访问恢复

实施开始：2026-10-02；本记录更新：2026-10-04。首轮来源恢复与 v0.7 批量修正已交付；用户另授权 v0.8 跨重连／重生等价来源恢复。状态：实现、复审修复与最终完整验证完成，**用户于 2026-10-04 明确反馈“无问题，可标记完成”，Issue 13 已结案**。反馈为整体验收，未提供逐项操作记录；代理未代执行客户端操作或网络计时。

任务：[13](../../.scratch/latticeui-core/issues/13-source-validation-access-restore.md)。当前规格：[v0.8](../../.scratch/latticeui-core/spec.md)。首轮固定基线：`0808dd226a7dc2f9226e1c05a2a234a423ba3f4b`（已结案 Issue 12）；批量修正基线：`fc25b91a1091ca561b5c035d9c3f2b32a6a2300c`；跨生命周期修正基线：`a6d5eb6e93b2d4f76f1ecc6362636ebb8b532292`。依赖 Issue 11 已完成。以下保留 v0.6／v0.7 完整证据与裁定，新修正单独记录。

## 范围与来源身份依据

本轮按用户要求由前台 subagent 实施，未使用 background、未创建 worktree、未推送。只处理背包 GUI 的来源与恢复生命周期；不实现 Issue 14 原 GUI 共存，不重开已接受 Issue 10～12 或架构报告的非阻塞后续。

- 服务端恢复意图保存原物品引用及原直接槽位，正常关闭撤销旧访问，重开核验后创建新 pending token，成功展开才 Ready。意图不是可继续操作的隐藏会话。
- 替换为同种、同名、同数量及相同内容的复制品仍不满足引用身份；移动前来源守卫不可逆地取消意图，因此同物品原路返回也不自动恢复。
- 意图只存在于当前玩家的服务端生命周期中。没有物品 UUID、磁盘来源绑定、客户端快照授权或未知来源降级重绑；普通 Close、显式重新打开、来源失效、死亡及断线取消相应意图。
- 展示快照与位置池分离，重开保留各模块提交的位置和标题。客户端作用域为连接引用＋既有布局范围；维度不另建布局范围，每个活动 Screen 仍拒绝世界／菜单已替换后的迟到回执。
- 关闭中只保存实际已激活的模块。未收到成功或尚未 Ready 的请求不参与恢复；再次关闭时取消尚未展开的恢复队列，迟到成功普通关闭，绝不自动 Ready。
- 实现与固定 1.21.1 原生关闭顺序详见 [技术设计第 14 节](../gui-technical-design.md#14-issue-13来源核验与-gui-重开恢复)。不修改真实槽位、物品数量规则、36-bank 容量及 Issue 12 原生收集顺序。

## 定向自动化证据

测试 seam 沿用已确认的布局会话与真实服务端物品交互会话。新增测试断言恢复结果、来源身份、真实库存、鼠标持有物和对外同步；没有新建内部类模拟测试 seam。

### 服务端 RED→GREEN

原始日志前缀均为 `/tmp/opencode/issue13-server-`。下列每个 RED 仅一个 required GameTest 失败，GREEN 通过对应切片及既有回归：

| 日志后缀 `red-*.log`／`green-*.log` | 行为 | GREEN 总数 |
| --- | --- | ---: |
| `restore` | 两盒＋末影正常关闭后新 token 恢复，旧来源已提交内容不变 | 71 |
| `source-roundtrip` | 原引用移出／替换／移除后放回仍不能恢复 | 72 |
| `count-roundtrip` | 两种来源数量变化再还原仍不能恢复 | 73 |
| `prune` | tick 清理关闭的开关和不合格玩家；未移动来源可经过其他菜单 | 74 |
| `lifecycle` | 真实死亡（含 keepInventory）及原生 logout 清理 | 75 |
| `explicit-open` | 显式新开取代旧意图，取消 pending 也不恢复旧意图 | 76 |
| `direct-inventory` | `pickSlot`／`clearContent`／`load` 的直接列表改写守卫 | 80 |

补充回归日志后缀：

| `regression-*.log` | required GameTest |
| --- | ---: |
| `packet-order` | 77 |
| `source-constraints` | 78 |
| `native-movement` | 79 |
| `capacity-isolation` | 81 |
| `restore-sync` | 82 |
| `restore-codecs` | 83 |
| `repeated-native-close` | 84 |
| `terminal-native-cursor` | 85 |

最新服务端定向运行编译 Kotlin／Java 并实际执行 85/85 required GameTest（15 个新增来源恢复用例＋70 个既有用例），`BUILD SUCCESSFUL`。命令均以前台、240000 ms 明确超时执行：

```sh
winpwsh -NoProfile -Command './gradlew.bat compileKotlin compileJava runGameTestServer --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

覆盖真实主物品栏鼠标移动、快捷栏数字键与副手交换、丢弃、原生箱子 Shift 往返；同外观复制品、特殊 loot／组件变化；两个玩家各 36 个来源及旧／交叉 token；未 Ready bank 的完整与增量同步遮蔽；生产 Close／Restore codec；重复菜单移除后持有物只归还一次；原生死亡／断线移除后鼠标物只掉落一次。共享配置和 GameRules 在 `finally` 恢复。

### 客户端展示边界 RED→GREEN

原始日志前缀为 `/tmp/opencode/issue13-client-`：

- `red-01-corrected.log → green-01.log`：16 个测试，先 1 失败再全通过，验证两模块新会话恢复不互换位置／标题。初始 `red-01.log` 是测试夹具自身碰撞，不当成有效产品 RED。
- `red-02.log → green-02.log`：17 个测试，先 1 失败再全通过，验证碰撞、越界和旧 placement owner 拒绝。
- `red-03.log → green-03.log`：8 个测试，先 1 失败再全通过，验证末影单实例。
- `red-04.log → green-04.log`：18 个测试、1 失败；两份布局文件最终 26 个测试全通过，验证展示暂存不进入保存／导入导出，编辑与不可用布局不能激活。
- `targeted-01.log`／`targeted-02.log`／`targeted-03.log`／`targeted-04.log`：分别 33／111／33／33 个相关 JUnit 通过；最终 `targeted-scope.log` Kotlin／Java 编译通过，33 个相关 JUnit 通过。
- 原生关闭顺序源码证据：`targeted-close-order.log`。静态调用链证明发送位置，不冒充客户端实操。

主代理定向日志：`/tmp/opencode/issue13-main-targeted-2026-10-03.log`；`BUILD SUCCESSFUL in 13s`，Kotlin／Java 编译为 up-to-date，`test` 实际执行。潜影／末影布局、现有客户端回执屏障、布局保存／导入导出五份 JUnit XML 共 72 个测试，0 failures／errors，2 个既有 Windows 符号链接权限跳过；不声称跳过项已验证。

## 一次独立广度复审与发现清单

2026-10-03 对候选 `e29e9d1` 完成一次 Standards／Spec 双轴前台并行广度复审，命令为 `git diff 0808dd226a7dc2f9226e1c05a2a234a423ba3f4b...HEAD`。两轴均为只读静态审查，不冒充运行或真实客户端操作。主代理逐条裁定如下；后续只复用同一 Spec 审查代理定向核验，不另开广度扫描，不清空发现。默认修复与定向核验最多 2 轮。

### Standards

代理 `ses_f0293002bffemBzZnYuC0lpspI`：0 个文档规则硬性违规，2 个重复逻辑 heuristic（判断性建议）。

| 编号 | 原发现 | 主代理裁定 |
| --- | --- | --- |
| STD13-01 | `CarriedContainerAccess.valid(ticket)` 与活动 session 的来源引用、数量、种类、组件核验重复，后续规则变更须同步维护。 | `FOLLOW_UP`：有效维护性建议；本轮两种生命周期刻意分别核验，无已证明行为错误。将来修改来源规则时考虑局部共享谓词，不扩大本轮修复。 |
| STD13-02 | `LayoutSession.planCarriedContainerRestore` 与显式新开／最终激活重复类型资格和位置验证。 | `FOLLOW_UP`：有效维护性建议；最终激活必须重新验证，当前行为测试通过。可后续整理小型共享资格／位置辅助函数，不取消两次校验，不按文件大小拆分。 |

### Spec

代理 `ses_f0293002affeLCQBM5lwgvT16u`：1 个来源正确性发现，0 个额外范围扩张发现。

| 编号 | 原发现与规格依据 | 主代理裁定 | 修复及限定核验 |
| --- | --- | --- | --- |
| S13-01 | 正常关闭后，在下个 player tick 前连续两次游戏内 F 交换：原生包经 `LivingEntity.setItemInHand → Player.setItemSlot(MAINHAND)` 直接写 `inventory.items`，绕过当前 `Inventory` 守卫；原引用回到原槽后 ticket 核验通过。违反任务第 12 行“已移动来源不自动重新绑定”和规格第 151 行；不是外部模组任意改 backing list 的限制。 | `BLOCKER`（已解决）：须补原生主手写入前的守卫，并在真实服务端包入口覆盖同引用两次交换的 RED→GREEN。 | 修复提交 `ea7e13c` 增加公共 `PlayerSourceGuardMixin`，限定 `ServerPlayer` 的主手写入，在 HEAD 复用已有来源守卫；新增真实 `handlePlayerAction` 两次 F 交换及两种来源 active／pending 回归。已通过 RED→GREEN 和 87/87 GameTest；同一 Spec 代理第 1 轮限定核验确认原阻塞解决，无修复引入的新正确性／安全回归或新发现。 |

广度预算使用 1 次，修复与同代理定向核验使用 1 轮，保留全部发现历史。Standards：0 个硬性违规、2 个非阻塞 FOLLOW_UP；Spec：1 个原阻塞已解决、0 个未解决阻塞、0 个新发现。两轴不合并或抵消。主代理接受代码交付，玩家 GUI／网络场景仍待验收。

S13-01 修复日志均在 `/tmp/opencode/`：`issue13-fswap-red.log`（86 个测试仅新 F 往返用例失败）、`issue13-fswap-green.log`（86/86 通过，Kotlin／Java 实际编译）、`issue13-fswap-regression.log`（87/87 通过，17 个新增恢复用例＋70 个既有用例）；`issue13-fswap-source.log` 为固定 1.21.1 原生调用链证据。守卫在选中快捷栏实际替换前撤销访问与意图，不影响兄弟容器、主副手最终内容或唯一鼠标持有物。没有以菜单 SWAP 测试替代游戏内 F 包，也没有新增独立审查代理。

## 首轮最终全套验证（v0.6）

独立复审及限定核验收敛后，2026-10-03 主代理执行一次最终全套验证，覆盖候选 `e29e9d1` 和修复 `ea7e13c`：

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 前台运行，240000 ms 明确超时。原始日志：`/tmp/opencode/issue13-final-build-2026-10-03.log`；`BUILD SUCCESSFUL in 24s`。
- JUnit `test` 实际执行，14 份 XML：170 个测试，0 failures／errors，2 个既有 Windows symlink privilege 跳过（`LayoutPersistenceTest`／`LayoutTransferTest`），即 168 个通过，不宣称跳过项通过。
- `All 87 required tests passed :)`：17 个新增来源恢复用例与原 70 个 GameTest 全部通过，包含真实专用服务端模组加载、库存／来源／鼠标物／同步行为。不能替代客户端视觉与输入验收。
- Kotlin／Java 编译在最终运行中为 up-to-date；此前 F 修复 GREEN 已实际编译，最终 `compileTestKotlin`、`jar` 与 `test` 实际执行，不冒充第二次生产编译。
- `git diff --check 0808dd2...HEAD` 通过。两份语言 JSON 可解析、146 个键集合一致；Mixin JSON 可解析，新守卫在 common 列表，所有注册类存在。
- 产物：`build/libs/latticeui-1.0.0.jar`，566852 字节。当前 `main`，未推送；之后仅更新本记录与任务状态，不修改生产／测试代码，不重复全套构建。

## v0.7 批量恢复修正（2026-10-03）

用户反馈恢复所有潜影盒的延迟可感知，先要求只评估下一 tick 批量核验及带宽，随后明确授权“可行，那就按一次性同步改”。服务端、客户端由前台 subagent 顺序实施，无后台、无新 worktree。仅改 Issue 13 重开路径；不启动 Issue 14，不扩大到批量自动打开未曾展开的来源。

### 当前流程

- 下一客户端 tick 一次发送已有恢复意图；尚未结束的 Close／in-flight 屏障保留整批，解除后整批发送，不再每盒等一轮回执。
- 一次服务端主线程处理逐项核验，结果保持旧 token 原序。一次客户端回执任务准备槽表、逐项恢复合法位置并展开、建立全部绑定与镜像，再发送一次批量 Ready；无空间或失效项独立普通关闭。
- 每菜单仅一个有界、一次性的批次确认账本；Ready 只接受同批次发出的 token 子集，消费整个阶段并撤销遗漏项，空集取消全部。重复／旧 ID、跨玩家 token、单项 Ready 不能绕过批次授权或误操作复用 bank。
- Ready 再次逐项核验来源后，正常有效批次只发一次完整库存同步；全部失败不发恢复全量。保留原来源引用与直接槽约束、原生鼠标持有物、pending 内容遮蔽和逐项失效规则。显式单个新开仍走原 Open／Ready。
- 内部协议升级至版本 `5`，双端须同时更新；按预发布规则不兼容旧线协议。详细时序见 [技术设计第 14 节](../gui-technical-design.md#14-issue-13来源核验与-gui-重开恢复)。

### 服务端行为证据

新增 `BatchRestoreGameTests` 8 个用例，直接观察真实 `InventoryMenu` 对外 `ContainerSynchronizer` 的完整快照，而非只统计调用一个内部 helper。日志前缀为 `/tmp/opencode/issue13-batch-server-`：

| RED／GREEN 日志后缀 | 行为与实际 RED 信号 | GREEN required 数 |
| --- | --- | ---: |
| `01-sync` | 两潜影盒＋末影箱恢复：期望 1 次对外全量，RED 实际 3 次；GREEN 为 1 次 | 88 |
| `02-scope` | 旧批次不能 Ready 独立手动 pending；匹配子集只同步一次，遗漏项撤销，重复阶段拒绝 | 89 |
| `03-shape` | 重复旧 token 请求不能部分授予（RED 在重复形状失败）；空／非法 Ready 消费取消阶段 | 90 |
| `06-codecs` | 生产 codec 双向限制长度／形状；RED 在编码 37 项未拒绝处失败，GREEN 同时验证解码前限长和真实库存回执 | 93 |

每个 RED 只有新增的对应 required 用例失败，不把编译失败当成行为 RED。其余增量回归日志：`regression-04-capacity.log`（91）、`regression-05-mixed.log`（92）、`regression-07-revalidate.log`（94）、`regression-08-supersede.log`（95）。最后一份日志 `BUILD SUCCESSFUL in 33s`，95/95 required 通过：

- 两个玩家各 36 个来源均只发一次完整同步，互不混用；真实最后一个 bank 点击、原生 Slot 引用、来源及鼠标物总量保持正确。
- 来源移出再还原、缺失／伪造 ticket 与正常兄弟混合时逐项失败，旧 token 原序保留，合法兄弟独立恢复。
- Ready 前实际 F 交换、同外观替换、数量往返、loot／内容变更、配置、死亡、logout、原生关闭均再核验；pending 的实际 bank 与同步内容仍遮蔽。
- 新鲜 Open／单项 Restore／批量 Restore 取消旧 pending 批次；旧确认不能触及新的复用 bank，独立手动 pending 不被撤销；畸形匹配子集不能部分 Ready 其他访问。

### 客户端与布局证据

`/tmp/opencode/issue13-batch-client-targeted-01.log`／`-02.log`／`-03.log` 为前台定向编译及 JUnit 验证。最终 `-03.log`：`BUILD SUCCESSFUL in 19s`，Kotlin 实际编译；三份 JUnit 共 35 个测试，0 failures／errors。

新增两个 `ShulkerLayoutTest` 公共布局会话用例：36 个展示快照按原序保留位置／标题变体，以及混合碰撞／越界拒绝不扰动已激活兄弟。这两项在修改宿主前就通过，证明既有布局接口足以支持整批回执；**不将其宣称为客户端 tick／网络排队的 RED→GREEN 或玩家性能实测**。下一 tick 发起、关闭及迟到回执处理依靠宿主代码定向审查，仍须玩家复验。

### 复用原代理的定向核验与裁定

在批量候选完整后，对 `git diff fc25b91a1091ca561b5c035d9c3f2b32a6a2300c --` 及未跟踪的新 GameTest 文件，复用原 Standards／Spec 代理前台并行、只读定向核验；没有重新广度扫描，不清空历史。此前 S13-01 与本次修正合计使用 2 轮 Spec 定向核验，广度预算仍为 1 次。

#### Standards

代理 `ses_f0293002bffemBzZnYuC0lpspI`：0 个新增文档规则硬性违规，1 个新增 heuristic。保留 STD13-01／02 原 `FOLLOW_UP`。

| 编号 | 新发现 | 主代理裁定 |
| --- | --- | --- |
| STD13-B01 | Possible Duplicated Code：Open／单项 Restore／BatchRestore 三处重复更新单调请求 ID 并取消旧 pending 批次，后续变更须同步维护。 | `FOLLOW_UP`：有效维护性建议，没有已证明的行为错误；本次只改批量同步，不为去重扩大修复范围。后续可提取小型共同请求转换辅助函数，保留相同的拒绝与取消语义。 |

#### Spec

代理 `ses_f0293002affeLCQBM5lwgvT16u`：0 个新增发现，0 个范围扩张；确认 v0.7 的整批 tick 发起、关闭屏障、原序关联、先展开后一次 Ready、逐项再核验、批次授权及一次同步实现成立。S13-01 保持已解决；自动化与静态证据不等同玩家客户端时序／延迟验收。

两轴保持分开：Standards 0 个硬性违规、1 个新增非阻塞后续（共保留 3 个）；Spec 0 个未解决阻塞、0 个新发现。主代理接受批量代码交付；玩家验收未据此结案。

### 批量修正最终全套验证

定向复审后，主代理执行本修正的一次最终全套验证：

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 前台、240000 ms 明确超时；原始日志 `/tmp/opencode/issue13-batch-final-build-2026-10-03.log`，`BUILD SUCCESSFUL in 24s`。
- JUnit `test` 实际执行，14 份 XML 共 172 个测试：0 failures／errors、170 个通过、2 个既有 Windows symlink privilege 跳过（`LayoutPersistenceTest`／`LayoutTransferTest`），不将跳过项当作通过。
- `All 95 required tests passed :)`：本次新增 8 个批量恢复用例＋87 个既有用例全部通过，真实服务端加载及同步观察通过。没有执行玩家客户端或网络计时验收。
- 最终 Kotlin／Java／测试编译与 `jar` 为 up-to-date；服务端 GREEN 与客户端 `targeted-03.log` 此前实际编译，不能冒充最终运行重新编译。产物已比对全部 184 个当前 Kotlin／Java 编译类字节一致。
- `git diff --check` 通过。双端产物为 `build/libs/latticeui-1.0.0.jar`，631579 字节；SHA-256：`9b4eec149356e3c3e49630137ce43622ca9d87a2a1fb3cb1cbb18fe917da3dfb`。
- 本次将代码、规格与验证记录一并提交至现有 `main`，未推送。验证后仅更新记录，不修改生产／测试代码，不为记录变化再跑全套；Issue 13 转回 `ready-for-human`，未填写完成字段。

## v0.8 等价来源跨生命周期修正（2026-10-03）

用户确认完整数据相同的潜影盒无需区分物理原件，授权不添加物品 UUID 的跨正常退出／重连及保留库存重生恢复。依据 [ADR 0005](../adr/0005-resume-equivalent-sources-across-player-lifecycles.md)，在线引用、移动／替换守卫继续成立；仅受控存档加载／实际重生交接允许原槽完整可保存物品数据等价的来源续接恢复意图。旧 token／玩家实体仍撤销，快照不会写回库存。首轮“不持久化／终止生命周期一律清意图”的取舍在此范围被新版契约取代，不删除历史证据。

### 当前存储与时序

- 服务端将已 Ready 来源与最新提交内容记入原生玩家库存同档的 `NeoForgeData["latticeui:restore"]`：版本、已有玩家 UUID、原槽／种类、完整原生 ItemStack 序列化快照。有序且最多 36 项，单来源 1 MiB、整记录 8 MiB，写读同限；不保存授权 token，不新增物品 UUID／DataComponent。
- 原生 Entity 保存先复制 persistent data、原生保存事件又晚于文件落盘，故用限定 ServerPlayer 的薄 save/load Mixin：save HEAD 在原生复制前更新，load HEAD 清旧模组 key 并暂停普通守卫、RETURN 在真实库存载入后逐项等价核验；普通 Inventory.load 不享有豁免。记录仅作比较，永不把快照写回物品。
- 正常退出前已 Ready 的模块无须额外 Close 就可保存；实际 Clone 在库存交接之后重新核验。死亡后未重生即退出、再登录时 Health=0 只保留冻结意图，旧／死实体没有资格；来源丢失后再拾回不自动恢复。冻结期间仍守护引用／数量，使用最多 36 个 owner-local 守卫及弱玩家临时回调，无全局旧玩家强引用或可保存物品标识。
- 客户端展示在 `restore-<SHA256(scope＋已有玩家 UUID)>.json` sidecar 保存，普通布局范围不改。仅原来源槽、类型、锚点、整数偏移、标题变体，最多 36 项／64 KiB／深度 64；不保存库存或 token，不进入位置池／导入导出。原子替换、锁和外部修改检查，损坏／未知格式／只读／符号链接或非普通文件不覆盖。激活先保存再 Ready，提交后的布局修改更新、预览和未变化不写盘。
- 下一可用客户端 tick 一次 `SavedRestore(requestId)` 查询服务端自己的有序记录，不上传槽或物品内容；响应保留失败项的原槽／种类。一次槽表准备、按原序逐项激活、全部绑定／镜像完成后一次 BatchReady，正常有效批次仍一次完整同步。旧关闭屏障保留；缺失展示、无空间或坏来源单项拒绝，不暗中换位置、不打开未记录来源。

### 服务端 RED→GREEN 与回归

新增 `LifecycleRestoreGameTests` 12 个真实服务端行为用例，观察实际 PlayerList 保存／登录／重生、物品组件、原生鼠标物及对外 ContainerSynchronizer。日志前缀 `/tmp/opencode/issue13-lifecycle-server-`：

| RED／GREEN 后缀 | 信号与行为 | GREEN required 数 |
| --- | --- | ---: |
| `01` | GUI 仍展开时原生 logout／落盘／新玩家 login，记录此前已展开来源及最新内容，新 token 一次同步 | 96 |
| `02` | 原槽完整物品数据不等价逐项拒绝，合法兄弟继续；拒绝回执仍保留原槽键 | 97 |
| `04 → 04b` | 在线等价复制、F 往返、数量、内容与普通 Inventory.load 取消，不能借重新加载复活 | 99 |
| `05 → 05b` | 原空 wire 壳拒绝成功目录的行为 RED；有界生产 codec 及真实解码后的批量确认 | 100（该次测试通过但退出超时，见下文） |
| `06` | 保留库存死亡后退出／死玩家登录只冻结，实际新实体 respawn 才恢复；旧 token 不授权 | 101 |
| `07` | 缺失、外来 owner、重复、损坏／超限存档拒绝，缺失 NeoForgeData 不沿用旧记录 | 102 |
| `08` | 载入目录与新合格意图合并，不包含 pending／显式结束／已被新开取代历史 | 103 |
| `09` | 冻结后的原生引用／数量往返不可在 Clone 时被“等价”原谅 | 104 |
| `11` | 保存原首次打开顺序，不按 Ready 到达或 bank 分配排序；旧／伪造批次与确认拒绝 | 106 |
| `12` | 较早真实 Clone 回调产生的等价复制仅交给新合法玩家，配置及来源逐项核验 | 107 |

另有 `regression-03b.log`（98，实际原生 keepInventory／非保留重生及唯一鼠标物掉落）、`regression-10.log`（105，两个玩家各 36 来源实际保存／登录后原序与一次同步）。`red-handoff-boundary.log` 有两处真实生命周期回归失败，修复后 `green-handoff-boundary.log` 为 107/107；`red-save-handoff.log` 指出首次保存观察到终止玩家时覆盖冻结记录，最终 `regression-final.log` 修复并 107/107，通过实际 Kotlin／Java 编译，`BUILD SUCCESSFUL in 28s`。

真实性说明：`green-04.log` 最初暴露一个既有来源移动回归，直到 `green-04b.log` 才全通过；`green-05.log` 的失败来自 Capture 安装快照未清除，不当作产品 RED。`green-05b.log` 已记录 100 个 required 通过，但原生服务器退出超时，不能宣称该命令成功；只清理该运行所属进程后，后续定向命令正常结束，最终服务端回归为 107/107 和 BUILD SUCCESSFUL。没有删除失败证据或把编译失败替代行为 RED。

### 客户端／公共持久化会话证据

- `/tmp/opencode/issue13-lifecycle-client-red-01.log → green-01.log`：75 个测试，先仅新增展示持久化用例失败，再全套切片通过；`red-02.log → green-02.log`：76 个测试，先仅新增重置隔离用例失败，再通过。
- 公共 LayoutStore／LayoutSession 新用例验证 36 个来源展示跨新 store 载入、不同世界／玩家隔离、提交的锚点／标题变更而非预览、清除／导入／重置、不写入普通布局及导出、坏形状／超限／外部变更／只读文件保护。新增符号链接用例受同一 Windows 权限限制而跳过，不当成通过。
- 初始 `targeted-final.log` 为 82 个测试（79 通过、3 个权限跳过）；S13-L01 修复后的 `death-fix.log` 与最终 `respawn-fix.log` 均为实际 Kotlin／Java 编译，83 个测试（80 通过、3 个权限跳过），0 failures／errors。两份修复日志均为 `BUILD SUCCESSFUL in 12s`，不用测试时间代表恢复延迟。
- 新增“本地活动已结束，但单独保存的提交展示仍可载入，显式清除另行取消”用例在宿主修复前就通过，证明公共持久化语义；**不声称它覆盖真实 CombatKill／Health 包时序的 RED→GREEN**。该回归日志为 `death-persistence-regression.log`，原生时序／字节码证据为 `death-order.log`，客户端真实操作仍待验收。

### 候选复审与发现清单

对 `git diff a6d5eb6e93b2d4f76f1ecc6362636ebb8b532292 --` 及未跟踪的新 ADR、PlayerRestoreArchiveMixin、FrozenSourceCarrier、LifecycleRestoreGameTests，复用原双轴代理前台并行只读核验。主代理已在任务评论重新评估新契约的审查预算：这是无遗留阻塞的 v0.7 交付后新增要求，不是原修复不收敛；不重开广度扫描、不新增审查代理，保留全部历史发现。

#### Standards

代理 `ses_f0293002bffemBzZnYuC0lpspI`：0 个新增文档规则硬性违规，1 个新增 heuristic；STD13-01／02／B01 保留 `FOLLOW_UP`。

| 编号 | 新发现 | 主代理裁定 |
| --- | --- | --- |
| STD13-L01 | Possible Duplicated Code：SavedState codec 与客户端回执各自实现同样的结果形状、唯一来源／bank／token、末影单实例校验。 | `FOLLOW_UP`：有效维护性建议；边界两侧都须验证，没有已证明行为缺陷。未来可共享小型形状谓词，不借本次修复扩大去重范围。 |

#### Spec

代理 `ses_f0293002affeLCQBM5lwgvT16u`：1 个死亡恢复时序发现，0 个范围扩张；S13-01 保持解决。

| 编号 | 原发现与依据 | 主代理裁定及处理 |
| --- | --- | --- |
| S13-L01 | 原生 ServerPlayer 死亡发送 CombatKill，客户端 handler 立即切换 DeathScreen，Health(0) 可后到；LatticeInventoryScreen.removed 的 hasLifecycleLoss 只检查当下生命／实体／连接，可能仍视为存活而清除展示缓存。State(0) 虽保留展示但未标记死亡，重生后的合法 SavedState 会因展示缺失全部拒绝。违反 v0.8“重连和重生后位置、锚点、标题变体与原打开顺序可恢复”。 | `BLOCKER`（已解决）：DeathScreen 的 ScreenEvent.Opening 在原 Screen.removed 前标记生命周期撤销，保存展示并清理旧镜像／pending，不发普通取消 Close。补齐同一缺口的自动重生路径：原生 startWaitingForNewLevel 在新玩家赋值前换屏，故以 client-only Respawn Mixin 在主线程 guard 后、任何世界／屏幕／玩家修改前做同一撤销。复用原 Spec 代理第 1 轮限定核验确认两条路径解决，无修复引入的新发现。 |

同一 Spec 代理限定核验为只读静态检查：原生源码与 javap 的 handleRespawn 精确 selector／thread-guard descriptor 匹配，Mixin 仅 client 注册，require／allow=1；客户端 Clone 事件发生在换屏之后，不依赖它补救。实际客户端 Mixin 转换及 DeathScreen／自动重生／死亡后退出再登录仍未代玩家执行。普通非生命周期替换和显式取消不改变。

两轴分开保留：Standards 0 个新增硬性违规、1 个新增 heuristic 为 `FOLLOW_UP`（含旧项共 4）；Spec 1 个新阻塞已解决、0 个未解决阻塞、0 个修复新发现。本新增契约定向审查 1 次、阻塞修复及限定核验 1 轮；广度扫描仍未重开。主代理接受 v0.8 代码交付，玩家验收不据此结案。

### v0.8 最终完整验证

限定核验收敛后，主代理执行本修正的一次完整验证：

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 前台、240000 ms 明确超时；日志 `/tmp/opencode/issue13-lifecycle-final-build-2026-10-03.log`，`BUILD SUCCESSFUL in 25s`。
- JUnit `test` 实际执行，14 份 XML 共 181 个测试：178 通过、0 failures／errors、3 个 Windows symlink privilege 跳过（LayoutPersistenceTest 两项、LayoutTransferTest 一项），不将跳过项当作已验证。
- `All 107 required tests passed :)`：12 个新增生命周期用例与全部 95 个既有 GameTest 通过；真实服务端加载、原生存档／交接、物品／鼠标物及同步行为均有证据。不会代替玩家客户端重连、DeathScreen、自动重生或专用服务器进程重启实测。
- 最终 Kotlin／Java／测试编译及 jar 为 up-to-date；此前 server regression-final 与 client respawn-fix 日志已实际编译，不能声称最终又重新编译。产物与全部 201 个当前编译 LatticeUI 类字节一致，所有 Mixin 注册类在 jar 内，新 Respawn Mixin 仅 client 注册。
- `git diff --check` 通过。产物 `build/libs/latticeui-1.0.0.jar`，719173 字节；SHA-256 `530953524e3b47d16b1f54c2ac00ebd0459386c56ace467cce4a14b04fcf7893`。双端协议 `6`，不兼容先前开发线协议，须同时更新。
- 验证后仅更新记录，不修改生产／测试代码，不因记录再次跑全套。代码、规格、ADR 与验证记录提交当前 main，未推送；Issue 13 转回 ready-for-human，原两项真人流程验收仍未勾选，不写 Completion／Completed。

## 技术边界与真实性限制

- 功能开关在每 tick、关闭及恢复／Ready／点击校验时生效；disable→enable 全部发生在两次 tick 间、且没有在禁用期间进入任何校验的瞬态不被观察。没有配置事件监听，不宣称检验过这种瞬态；持续禁用或禁用期间请求会拒绝并清理。
- 原生 API 来源移动有即时守卫。外部模组任意绕过这些 API 暂改库存 backing list 再还原，不在本轮承诺的观察范围；不会以未知身份猜测绑定。引用被合法系统重新构造时也会安全拒绝，玩家须显式新开。
- GameTest 中快速请求顺序是确定性服务端操作序列，不等于真实网络延迟、多人客户端输入或视觉预测验收。没有实际毫秒延迟、FPS 或操作次数数据。
- 批量化消除容器数量对应的串行往返和重复恢复全量，但旧关闭屏障、网络往返、服务端调度和原有逐项布局计算仍存在；不承诺联网下一 tick 全部显示完成。带宽估算不是抓包结果，“一次完整同步”限制本次恢复确认，不禁止后续必要的原生／纠正同步。
- v0.8 不引入物品 UUID，跨受控加载／交接只比较原槽完整持久数据。完整数据相同的离线替换视为等价；物品附属模组不可保存的瞬态外部状态不在等价承诺内。在线实际替换仍即时取消，不以加载后的等价性豁免已经观察到的移动。
- 服务端比较记录有 1 MiB 单来源／8 MiB 总量上限，超限来源不持久保存；客户端展示缺失、坏文件、只读／符号链接或无空间时不给不可见库存 Ready，需要玩家修复文件或显式重新打开。缓存只保存显示，不是授权，不能让客户端上传库存证明自己可访问。
- 正常原生存档保证库存与恢复记录同档；强制崩溃前尚未落盘的最终操作／展示不承诺恢复。自动化覆盖原生保存／加载与真实重生交接，但没有真实客户端进程退出／重启或独立专用服务器进程重启测量。

## 玩家真实客户端验收清单（历史交付清单）

以下为交付时提供的验收建议，由玩家自主操作，不通过脚本截图或控制电脑代验。最终整体接受见下节；不据此补录每一项均已逐项实测的结果：

1. 两个不同潜影盒＋末影箱分别调整位置／锚点／标题，测试 E、Esc、面板关闭后重开。仍未移动的来源自动恢复，各自位置与标题不互换；改变新开默认标题不改恢复快照。
2. 通过鼠标、数字键／副手、Shift、Q／Ctrl＋Q 移动活动来源；结束访问后移回／重新拾取也不自动恢复，显式按快捷键可新开。关闭期间通过箱子移动来源后再返回，以及选中来源后游戏内 F 交换往返，同样不自动重绑。
3. 用同种、同名、同内容的另一个来源替换原槽，重开不能误绑定。功能开关持续关闭、来源消失／末影堆数变化后重开拒绝。
4. 从容器拿起部分物品后关闭，恢复后核对来源、背包与鼠标总量；拖拽未结束时关闭、基础／合成模块隐藏后关闭，均不重复归还或丢失。死亡（含 keepInventory）、断线重连不沿用旧访问。
5. 快速 E／Esc 重开、打开回执前关闭、恢复队列途中再次关闭；可用的延迟环境中核对最终库存，无不可见可操作模块或迟到 Ready。队列等待时编辑／导入／重置不穿透，关闭键仍可用。
6. 缩小窗口／改变 GUI 缩放使原位置越界或冲突时不偷偷换位置，给出反馈并结束该次恢复；手动结束／移除、临时收起、导入／重置不自动重新恢复来源。
7. 两个实际客户端玩家各自恢复与整理，库存、末影箱与来源资格互不混用；同连接维度切换不另建布局文件，未移动来源的恢复仍以服务端核验为准。
8. 更新双端为批量版本后，多盒关闭／重开不再逐盒等待回执；下一 tick 发起仍可能先等旧关闭屏障，不能以网络延迟认定为保证一 tick 完成。组合有效与已移动来源、窗口缩小导致无空间时，有效兄弟仍恢复；批量回执前快速关闭也不出现迟到授权或库存变化。真实体感／延迟结果由玩家反馈，不以单元测试代替。
9. 双端更新 v0.8 后，在 GUI 仍展开且已整理内容／提交位置与标题时正常退服、断线再连、退出游戏进程再进入；下一次打开背包恢复仍等价来源与各自展示，原槽物品内容／鼠标物总量无回滚。另一玩家／另一世界不能借用本玩家恢复记录；专用服务器正常重启后的恢复由玩家另行实测。
10. `keepInventory=true`，背包多模块仍展开时死亡：既测显示 DeathScreen、点击重生，也测 `doImmediateRespawn=true` 自动重生。再测死亡界面上先退出、重新进入后才重生；来源、位置／锚点／标题及顺序可恢复，无旧界面授权或迟到操作。保存客户端日志以确认新 client-only Respawn Mixin 正常加载。
11. 非保留库存死亡、在线同数据复制替换、F 往返／数量还原后退出重进，不能因为数据等价而复活已取消意图；原槽名称、颜色、数量、组件或内容不等价时该项拒绝，合法兄弟仍恢复。末影来源不会自动换到其他槽／另一个末影箱。

## 2026-10-04：玩家最终接受与结案

- 用户在 v0.8 代码交付后明确反馈“/handoff 无问题，可标记完成”。主代理以该最终整体验收、上述自动化证据及无未解决复审阻塞作为结案依据；任务剩余两项按整体接受勾选，不伪造逐项双客户端操作、进程重启、Mixin 运行日志或延迟／带宽测量记录。
- [任务 13](../../.scratch/latticeui-core/issues/13-source-validation-access-restore.md) 已填写 `Completion: completed`、`Completed: 2026-10-04`。按本地跟踪规则保留 `Status: ready-for-human` 为最后分类，完成状态以 Completion 字段为准。
- 结案代码提交 `2868a41`；协议 `6`、产物及最终完整验证结果沿用上文。本次仅更新文档，没有生产／测试代码变更，不重复构建或另开复审；3 个权限跳过仍记为跳过。
- 全部历史发现与技术边界保留。STD13-01／02／B01／L01 为非阻塞 `FOLLOW_UP`，S13-01／S13-L01 已解决；整体接受不把这些后续改判为已修复。
- Issue 14 的 Issue 13 依赖已解除，尚未授权启动下一任务；不重开已接受的 Issue 12，不推送。交接文档保存在 `/tmp/opencode/`。

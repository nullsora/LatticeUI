# Issue 13：来源核验与访问恢复

实施开始：2026-10-02；本记录更新：2026-10-03。状态：代理实现、一次独立广度复审、同代理限定核验及最终全套自动化验证完成，**等待玩家真实客户端验收，尚未结案**。没有宣称实际客户端操作或网络延迟测试已完成。

任务：[13](../../.scratch/latticeui-core/issues/13-source-validation-access-restore.md)。规格：[v0.6](../../.scratch/latticeui-core/spec.md)。固定基线：`0808dd226a7dc2f9226e1c05a2a234a423ba3f4b`（已结案 Issue 12）。依赖 Issue 11 已完成。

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

## 最终全套验证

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

## 技术边界与真实性限制

- 功能开关在每 tick、关闭及恢复／Ready／点击校验时生效；disable→enable 全部发生在两次 tick 间、且没有在禁用期间进入任何校验的瞬态不被观察。没有配置事件监听，不宣称检验过这种瞬态；持续禁用或禁用期间请求会拒绝并清理。
- 原生 API 来源移动有即时守卫。外部模组任意绕过这些 API 暂改库存 backing list 再还原，不在本轮承诺的观察范围；不会以未知身份猜测绑定。引用被合法系统重新构造时也会安全拒绝，玩家须显式新开。
- GameTest 中快速请求顺序是确定性服务端操作序列，不等于真实网络延迟、多人客户端输入或视觉预测验收。没有实际毫秒延迟、FPS 或操作次数数据。

## 玩家真实客户端验收清单（待执行）

双端安装 `build/libs/latticeui-1.0.0.jar`，由玩家自主操作，不通过脚本截图或控制电脑代验：

1. 两个不同潜影盒＋末影箱分别调整位置／锚点／标题，测试 E、Esc、面板关闭后重开。仍未移动的来源自动恢复，各自位置与标题不互换；改变新开默认标题不改恢复快照。
2. 通过鼠标、数字键／副手、Shift、Q／Ctrl＋Q 移动活动来源；结束访问后移回／重新拾取也不自动恢复，显式按快捷键可新开。关闭期间通过箱子移动来源后再返回，以及选中来源后游戏内 F 交换往返，同样不自动重绑。
3. 用同种、同名、同内容的另一个来源替换原槽，重开不能误绑定。功能开关持续关闭、来源消失／末影堆数变化后重开拒绝。
4. 从容器拿起部分物品后关闭，恢复后核对来源、背包与鼠标总量；拖拽未结束时关闭、基础／合成模块隐藏后关闭，均不重复归还或丢失。死亡（含 keepInventory）、断线重连不沿用旧访问。
5. 快速 E／Esc 重开、打开回执前关闭、恢复队列途中再次关闭；可用的延迟环境中核对最终库存，无不可见可操作模块或迟到 Ready。队列等待时编辑／导入／重置不穿透，关闭键仍可用。
6. 缩小窗口／改变 GUI 缩放使原位置越界或冲突时不偷偷换位置，给出反馈并结束该次恢复；手动结束／移除、临时收起、导入／重置不自动重新恢复来源。
7. 两个实际客户端玩家各自恢复与整理，库存、末影箱与来源资格互不混用；同连接维度切换不另建布局文件，未移动来源的恢复仍以服务端核验为准。

未获玩家反馈前不写 `Completion: completed`。

# Issue 18：原 GUI 与公共层完整物品交互验证

日期：2026-10-16。状态：**用户确认“无问题，可标记完成”，Issue 18 已结案**。验收实现为 `c61a444e0b33a3d8dd522d6f29345035da47ad5a`，任务完成字段为准，`ready-for-human` 保留 triage 历史。最终产物见下方“最终产物”；首次失败、候选待验和中间核验文字按时间顺序保留，不作为当前未完成状态。

基线：`1c1a8830f83eada4981fbeccfe43f4b4ff8a77ce`，干净 `main`，相对 `origin/main` ahead 9。[任务](../../.scratch/latticeui-core/issues/18-overlay-complete-item-interactions.md)、[本体规格](../../.scratch/latticeui-core/spec.md)、[ADR 0002](../adr/0002-separate-slot-display-mapping.md)／[ADR 0006](../adr/0006-independent-carried-slots-and-managed-authority.md)为依据。

## 范围与执行约定

- 用户授权先做 18；17／19 暂不继续，不自动结案。不增加管理列表避让、公共性能采样或公共来源自动恢复。
- 沿用已确认的布局编辑／命中和服务端物品交互会话 seam，以及现有客户端授权／输入 FIFO 验证；不复制库存算法、不用内部私有状态拼出假成功。
- 原生 Screen 手势、真实客户端焦点／GPU／实际网络和独立服务器双客户端验收交由用户；GameTest 的真实菜单与生产处理器证据不等同于这些验收。
- 前台子代理开发，Gradle 通过 Windows `pwsh`、同一命名 mutex 串行运行，日志保存在 `/tmp/opencode/`；定向编译／测试后执行最终完整 JUnit、build、required GameTest。
- 候选完成后一次独立 Standards／Spec 广度复审，发现逐条裁定并保留历史；最多两轮原代理定向核验。历史 G-01 保持未定位 FOLLOW_UP，不以本票通过替代根因定位。
- 本地 Markdown 任务无已知在线地址，不把本地编号当 GitHub 编号。开工检查工作树干净；本会话的远端 PR 查询缺少认证，未据此宣称远端无开放 PR。

## 实施记录

- 前台只读探索确认现有生产 Intent／真实菜单已承接大部分箱子、熔炉跨区操作及来源撤权；首先检查装饰／空白位置的界面外丢弃归属风险，并补齐服务端矩阵的真实缺口。探索不作为新测试运行或实机结果。
- 客户端实施代理 `ses_ebd3a5538ffeuUwGrPDsClPZrE`：实际绘制片段提供 inside 表面，不扩大布局或 Slot 命中；公共宿主的装饰位置保留原槽／子控件优先。三类新增行为与固定平台 outside 调用契约覆盖边角、标题空白、共边、半像素、半开边界、剔除和预览。`/tmp/opencode/latticeui-issue18-client-01-red.log` 17 项中 1 个真实断言失败、退出 1，证明原生产布局查询不覆盖已绘制外沿；最终改用独立绘制表面，原布局查询仍为 false。`02-green.log` 72 项通过，`03/04-green.log` 最终八类 129 项通过、退出 0；编译及定向测试均为 Windows，未运行 woven Screen／真实手势。
- 服务端实施代理 `ses_ebd3a5536ffeiK1LJ5GuF0Zodt`：仅新增 `OverlayCompleteInteractionGameTests` 五项，通过真实菜单和生产 Intent 入口补齐高级熔炉交互、机器回调、中断守恒和双玩家交错／回执隔离。`/tmp/opencode/latticeui-issue18-server-{1,2,3,4}.log` 四轮 `compileKotlin compileJava --offline --no-daemon --console=plain` 均退出 0；此时尚未运行 GameTest，不将编译当测试通过。

## 候选复审

固定起点使用交接对应的开工 HEAD `1c1a8830f83eada4981fbeccfe43f4b4ff8a77ce`。实现尚未提交，提交列表 `git log <基线>..HEAD --oneline` 为空；审查使用包含全部新增文件的 `git diff --cached <基线> --`，不使用空的三点差异。一次 Standards／Spec 两轴前台独立广度复审，发现及主代理裁定在此追加，随后只复用原代理定向核验。

### 广度发现与主代理裁定

Standards 代理 `ses_ebd2e274effeIRjcpX6kQwxfpc`，Spec 代理 `ses_ebd2e274cfferg0Vner84KqFlI`。两轴均为只读前台独立审查，没有执行游戏或 Gradle。

| 编号 | 发现／依据 | 主代理裁定 |
| --- | --- | --- |
| ST18-01 | 装饰处仅向真实槽和 Screen children 让行；固定 1.21.1 熔炉配方书标签不属于这些直接子控件，工作台的配方书 `isMouseOver` 也不能代表内部目标。合法贴近保护区的外沿会截走标签点击。违反 ADR 0001 保留原生交互及本票原目标让行要求。 | `BLOCKER`，接受；须纳入已知原生配方书目标并补优先级行为回归。 |
| SP18-01 | 与 ST18-01 同一根因；违反 Issue 18 唯一正确目标、本体 spec 保留原 GUI 规则／输入归属，以及装饰只承担外观的约定。 | `BLOCKER`，接受；同一最小修复覆盖两轴，不清除独立发现编号。 |

### Standards

广度报告 1 项，最高 P2：ST18-01 为装饰外沿截走原生配方书标签输入，依据 ADR 0001 保留原生交互；没有可行动的独立 smell。上表保留当时的接受裁定，最终解决状态见第 1 轮核验。

### Spec

广度报告 1 项，最高 P2：SP18-01 为同一触发条件，依据本票唯一正确目标、spec 原 GUI／输入归属及装饰外沿术语；没有其他明确遗漏或范围扩张。两轴独立编号与报告不合并，主代理用同一最小修复处理。

广度报告时两项未解决，下一步复用原客户端实施代理修复，再由上述原两代理第 1 轮定向核验；不新增广度审查。

### 第 1 轮集中修复（待原代理核验）

- 原客户端实施代理将已知原生主体／配方书／标签区域加入装饰处的让行策略；保留实际 footprint 独占、真实槽／原子控件补充判定，并把 pointer／tooltip 归属与 inside 防丢弃分开。原生几何独立于手动保护数据，关闭／移动后不留旧目标，区域间空隙和右下半开边界不扩张。
- 使用真实布局、保护会话、`RecipeBookComponent`／`RecipeBookTabButton`／原生按钮及宿主实际消费的生产归属查询。`/tmp/opencode/latticeui-issue18-fix1-client-01-red.log` 20 项中 1 项真实断言失败、退出 1；同一标签断言保留到 GREEN。`02-green.log` 三类 77 通过，`03-green.log` 七类 132 通过、退出 0。没有执行 woven Screen 或真实配方书 `mouseClicked` 派发。
- ST18-01／SP18-01 保持原编号，等待原两轴第 1 轮定向核验；没有更改服务端 GameTest／库存实现／Mixin／协议。

### 第 1 轮定向核验

原 Standards／Spec 两代理均确认原标签问题 resolved，指针／tooltip 统一归属、独立 inside 防丢弃、手动保护删除及几何更新的修复在限定范围内无新增阻塞或回归。主代理接受 **ST18-01／SP18-01：BLOCKER → resolved**，保留上表原始发现与失败记录。

当前预算为一次广度、一次原代理定向核验；没有追加广度代理。下一步主代理执行完整 JUnit／build／required GameTest，之后才作候选交付判断。此次静态核验及既有 JUnit 均不代表已运行真实 Screen 派发。

## 完整回归与失败诊断

- 首次工具调用中 Windows wrapper 相对路径被转义为 `.gradlew.bat`，未启动 Gradle、未生成日志；改用 `./gradlew.bat` 及正斜杠 UNC 日志路径后运行实际命令。工具调用失败不计测试运行。
- 实际完整命令：`test --rerun build runGameTestServer --rerun --no-build-cache --offline --no-daemon --console=plain`，Windows `pwsh`、同一 `Local\LatticeUI-Gradle` mutex。日志 `/tmp/opencode/latticeui-issue18-final-full.log`，退出 **1**，`BUILD FAILED in 37s`；required GameTest 报告后正常保存全部维度并关服。
- JUnit 22 份 XML、333 项：**329 通过／0 失败错误／4 既有 Windows symlink 权限 skip**。原始 XML／jar 汇总保存 `/tmp/opencode/latticeui-issue18-full-results/summary.json`，不会由后续运行覆盖。
- required GameTest **164/166**，9.540 秒；新增 `furnaceCollectKeepsTwoPassesAndBothDirectionsIncludingItsLegalOutputOnTake` 报 `Slot 26 not in valid range - [0,0)`，新增 `furnaceOutputSwapAndThrowKeepNativePermissionsCallbacksAndSiblingStockAfterSourceSwap` 报 `Slot 1 not in valid range - [0,1)`。其余含原有 161 项通过，G-01 本次未复现，不改其未定位结论。
- **T18-01：BLOCKER**，接受两项新增测试的观察越界失败，根因尚待确认。按顺序区分：①原生紧凑容器组件读取假定 27 格；②真实操作写回结果错误；③批次／fixture 干扰。保持所有物品／回调／同步断言，不为消异常修改生产库存行为或过滤 required 场景。

### T18-01 诊断与第 2 轮限定修复

- 原服务端实施代理核对固定原生源码，确认假设①解释这两条异常：`ItemContainerContents.fromItems` 截去尾部空格，`getStackInSlot` 按压缩后的 `getSlots()` 校验，空组件第 26 格及仅含第 0 格组件的第 1 格都会直接越界。源码摘录／调用点对应见 `/tmp/opencode/latticeui-issue18-component-read-evidence.txt`；这属于静态确定性证据，不冒称已动态重现第二次或排除所有潜在库存错误。既有 37 秒 required 场景是实际 RED，固定索引异常不需要随机压力或二分才能区分。
- 只改新增 GameTest 的组件观察：原生 `copyInto` 填充至真实 27 格，仍要求组件存在；全部操作、预期数值、两轮／正反向顺序、机器回调、实体掉落、cursor、同步和双玩家断言不变。没有更改生产行为、skip 或 required 集合。
- Windows 定向 `compileKotlin compileJava --offline --no-daemon --console=plain` 退出 0，日志 `/tmp/opencode/latticeui-issue18-fix2-server-01-compile.log`；本轮尚未重跑 GameTest。T18-01 待原两轴第 2 轮限定核验和实际重跑，先前 ST18-01／SP18-01 保持 resolved。

### 第 2 轮限定核验

原两轴均接受 T18-01 的观察修正，确认原生 `copyInto` 不修改来源、不伪造预期，组件存在与全部原场景／断言保留；静态结论为 resolved pending runtime，未报告新增阻塞。ST18-01／SP18-01 保持 resolved。本票预算已用完：广度一次、原代理定向两轮，没有追加广度或清空发现清单。

## 最终完整验证与主代理判断

- 主代理重跑相同完整命令 `test --rerun build runGameTestServer --rerun --no-build-cache --offline --no-daemon --console=plain`，仍为 Windows `pwsh` 和同一 mutex，日志 `/tmp/opencode/latticeui-issue18-final-verified-full.log`。实际退出 **0**，`BUILD SUCCESSFUL in 31s`。
- JUnit 实际执行：22 份 XML、333 项，**329 通过／0 失败错误／4 个既有 symlink 权限 skip**。skip 分别为布局文件路径／来源展示祖先、布局传输及保护侧车／锁／祖先符号链接；不计通过。
- required GameTest 实际执行：**166/166**，10.32 秒，包含新增五项，全部维度保存并正常关服。T18-01 的两项原失败及其后续正反向／回调断言均通过，主代理据此接受 **T18-01：BLOCKER → resolved**。首次联合退出 1 与原始结果保留，不用最终成功覆盖。
- 编译为 UP-TO-DATE（此前最新修复已编译）；jar 和测试 Kotlin 本次重建，`test` 与 GameTest 本次重跑。`testJunit`／测试 Java 的 NO-SOURCE、`jarJar` 的 SKIPPED 不与 JUnit 权限 skip 混淆。
- 最新 XML、GameTest 原始日志和汇总：`/tmp/opencode/latticeui-issue18-final-results/summary.json`。G-01 两次均未复现，但根因仍未定位，继续 FOLLOW_UP。
- 主代理判断：本票实现、自动化和预算内复审已收敛，无未解决本票代码阻塞；转 `ready-for-human`，不填 `Completion: completed`。真实客户端焦点／手势及独立服务器双客户端仍须用户验收，不扩大到 17／19。

## 最终产物

- jar：`build/libs/latticeui-1.0.0.jar`（Windows：`D:\Codes\Projects\MinecraftMod\LatticeUI\latticeui-1.21.1\build\libs\latticeui-1.0.0.jar`）。
- 大小：**1,265,164 bytes**。
- SHA-256：`10860e5f44c9e42d243725f1a3d3bd7c7e0bbb38f0e214988ccc4aafda1d228c`。
- 协议及布局格式未变；双端使用相同候选验证。不推送、不发布在线 issue／PR、不复制到用户 mods 目录、不脚本操作 Minecraft。

## 用户实机验收清单（交付时记录）

用户后续已总体确认通过，见文末；未提供逐项真实客户端或双客户端日志，代理也未代操作。

生存模式、两个内容不同的潜影盒及一个末影箱直接放主物品栏／快捷栏，先选有足够逻辑空间的 GUI 缩放。以下箱子、熔炉均执行；独立服务器用两个真实客户端复核玩家隔离。

| 场景 | 操作与预期 |
| --- | --- |
| 普通取放与唯一 cursor | 原机器／原玩家槽／两盒／末影箱之间左右键取放；数量守恒、无第二份持有物，右键仍是原操作。 |
| 空白／外沿／原目标 | 手持物品点标题、模块空白、可见边角不误丢；真正界面外仍按原版丢弃。模块外沿靠近配方书标签／内部按钮时，原控件正常响应；模块实际槽／就地面板等仍独占覆盖目标。奇数视口及不同 GUI 缩放复核。 |
| Shift 与机器权限 | 原箱子、熔炉 input／fuel／result Shift 保持原路线，不溢入公共盒；盒内 Shift 回玩家库存。非法燃料／输出放入拒绝，合法取结果与奖励不丢不重复。 |
| 拖拽与收集 | 跨原区域及多容器左／右拖拽分配、普通双击收集，数量与容量正确；Shift＋双击维持同一真实库存范围，不扩为跨盒搬空。 |
| 数字键／丢弃 | 原槽及公共槽悬停后数字键、Q／Ctrl-Q 操作；取熔炉结果仍正常触发原回调，手持物品时不执行非法 throw。 |
| 中断／焦点 | 拖拽途中移动／替换来源、改变末影来源数量或关闭 GUI，不部分提交、不复活旧访问、不丢持有物；编辑时库存输入隔离，退出后重新获取悬停。面板及配方书焦点、快速输入／网络等待、匹配释放无穿透。 |
| 双客户端 | 两玩家同时打开同类机器并各开随身容器，交错整理、关闭和重新显式打开；物品、cursor、末影库存及回执只属于各自玩家。自动化两个 ServerPlayer 不代替此项。 |

跨不同 GUI 的公共来源自动恢复、17 的列表避让／采样不在本票；本清单不表示已经代操作或用户逐项确认。

## 2026-10-16 用户验收确认，结案

- 用户对候选明确回复“无问题，可标记完成”，并请求生成交接。主代理接受本票整体验收；任务记录 `Completion: completed`／`Completed: 2026-10-16`，保留最后 triage `ready-for-human`。
- 验收实现：`c61a444e0b33a3d8dd522d6f29345035da47ad5a`。本轮只更新结案／规格／验证记录，无生产或测试代码变化，没有重新构建；jar、哈希及最终完整结果沿上节原证据。
- 用户总体确认是结案依据；不冒称代理执行了 woven Screen／GPU／实际网络或独立服务器双客户端操作，不补造各人工矩阵项独立日志。
- 保留 ST18-01／SP18-01／T18-01 的历史裁定及首次失败、四个权限 skip 和 G-01 未定位 FOLLOW_UP。不由本票结案宣布 P4 全部完成；本轮未实施或结案 17／19。

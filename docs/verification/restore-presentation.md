# 02 恢复展示统一保存：实施验证

日期：2026-10-18。实现、一次双轴广度复审／两次原代理定向核验及最终干净完整回归已完成，代码候选交用户实机验收；不等于用户已确认完成。规格：[统一恢复展示保存行为](../../.scratch/restore-presentation/spec.md)。用户已授权提交当前分支，不推送。

## 基线与授权

用户先确认统一保存、成功后清理、关闭失败仍退出、两布局全量取消与单独固定 01，再通过 `$implement 开始吧` 授权实施／复审／提交，不推送。

代码基线 `a0dffa424ac1ca8a46afbda201fa09e3b83de030`，02 术语未混入该提交。实际新基线 `clean fullCheck --offline --no-build-cache --no-daemon --console=plain` 退出 0（2m5s）：JUnit 305 项，301 通过／4 个既有 Windows symlink 权限 skip／0 失败错误；122/122 required GameTest（8.163s），发布 jar 无开发测试类。原始日志、XML、jar 与摘要在 `/tmp/opencode/latticeui-presentation/baseline-20261018-115957/`。

## RED/GREEN 与整合记录

Windows Gradle 使用 `Local\LatticeUI-Gradle` mutex，wrapper 为 `./gradlew.bat`。构建及测试日志独立命名，保留所有失败；编译失败、测试设置错误不计为行为 RED。原始日志在 `D:/Temp/latticeui-presentation-*.log` 并归档到 `/tmp/opencode/latticeui-presentation/logs/`。

实现代理：取消层 `ses_eb6be9fb1ffeACMXyFESQPZ7W9`，展示与宿主 `ses_eb2825401ffecKZQZDgc59oyNX`。两者均前台分阶段实施，不由子代理提交或推送。

| 切片 | 实际 RED | 实际 GREEN |
| --- | --- | --- |
| 取消 pending／回执按布局隔离 | `cancel-01-red`：16 项中 1 条行为失败 | `cancel-01-green`：16/16 |
| 背包未显示 catalog／pending 全取消 | `cancel-02-red`：123 项 GameTest 中 1 条行为失败 | `cancel-02-green`：123/123 |
| codec 固定目标与跨 GUI 不误清／同步 | `cancel-03-red`：124 项 GameTest 中 1 条行为失败 | `cancel-03-green`：124/124 |
| 导入成功前不得清活动 | `display-01-red`：提取后的生产提交路径提前清理，行为失败 | `display-01-green`：13/13 |
| 末影去重兄弟记录的候选回退 | `display-03-red`：回退行为失败 | `display-03-green`：14/14 |
| 独立兄弟退场不妨碍候选回退 | `display-04-red`：回退行为失败 | `display-04-green`：14/14 |
| 恢复裁剪不重新捕获被排除来源 | `display-08-red`：排除来源被重新捕获，行为失败 | `display-08-green`：16/16 |

取消层后续扩展既有断线／重试、真实 clone／logout 到两范围：`cancel-04-client` 16/16、`cancel-04-server` 124/124，`cancel-05-verify` GameTest 编译＋定点 JUnit 16/16。宿主迁移后 `display-02-migration` 13/13；`display-05-guards` 因测试仍处 EDIT 不能规划新打开而失败，**不是行为 RED**，修正设置后 `display-05-guards-green` 15/15。`display-06-related`／`07-related` 均成功（126 项，123 通过／3 个既有 symlink skip），但早于最后裁剪修正，不当作最终相关回归。

主代理在最后修正后实际执行：

```powershell
./gradlew.bat compileGameTestKotlin test --tests '*HostInPlaceEditingTest' --tests '*InPlaceEditingTest' --tests '*Management*Test' --tests '*LayoutPersistenceTest' --tests '*LayoutTransferTest' --tests '*CarriedContainerClientStateTest' --tests '*Native*ContractTest' --rerun --offline --no-daemon --console=plain
```

`integrate-01-related` 退出 0（23s）：153 项，150 通过／3 个既有 Windows symlink skip／0 失败错误；GameTest Kotlin 编译实际执行，服务端未在该命令执行。原始 XML 位于 `/tmp/opencode/latticeui-presentation/integrate-01-related/`。当前源码静态数 310 JUnit／124 GameTest，不将静态数冒充最终通过数。

## 责任迁移与取舍

- 初始候选 `LayoutEditPersistence` 从 98→221 行，背包 host 1132→1103、公共 host 1148→1106 行；最终含安全结算修复分别为 265、1103、1177 行。收益是共同保存知识、私有记录与基线的 locality／leverage，不承诺本任务生产代码净减少。
- 两 host 删除自己的可变展示缓存、成功保存基线、末影去重及序列化维护，真实调用同一生产 module；候选回退只处理记录记账，不接管真实布局与授权。
- 背包导入／重置从提前结束活动改为本地联合提交成功后清理；公共层也接入同一成功清理协作。属性保存不发送取消；退出仍尽力保存，保留 warning，不因写盘失败困住 GUI。
- 取消泛化到明确布局范围，协议 **15**；为宿主迁移暂留的三个内部 shared 包装已删除，旧 wire 无兼容空实现。现有存储格式和文件提交机制不重写。
- 复用既有测试文件和真实依赖，没有加框架或测试专用注册过滤。原生启动器仅支持 namespace，服务端 RED/GREEN 用现有服务端集合，不冒称按方法执行，也不是全 JUnit＋GameTest 最终入口。

## 复审发现与裁定

一次并行双轴广度复审，固定用户确认的代码基线 `a0dffa424ac1ca8a46afbda201fa09e3b83de030`。为在正式提交前使用真实非空三点 diff，主代理从包含全部新增文件的 index 生成不可变候选快照 `0151d2aa8e8737afa1d216ff8a7efbc34abdc8fc`，在只读审查 worktree 上比较 `git diff a0dffa424ac1ca8a46afbda201fa09e3b83de030...HEAD --`。快照不是提前提交到 main 的 02 成果；审查时原 main 仍在基线，正式提交安排在修复和完整验证之后。

### Standards

审查代理 `ses_eb2699f29ffeHQ6RLSc9s7G2cA`：文档硬规则 0、Fowler 判断性发现 0。确认记录／基线集中、两真实 adapter 的职责保留、直接复用现有文件提交、版本／代次机制有真实候选回退用途；不将主代理测试记录当作自己执行。

### Spec

审查代理 `ses_eb2699e98ffeuAcBPFbdJmATkH`：1 个 BLOCKER 候选，独立 FOLLOW_UP 0。主代理逐条裁定如下，不与 Standards 发现合并或重排。

| ID | 发现与依据 | 裁定／状态 |
| --- | --- | --- |
| SP02-01 | RP-8 未全部落实：公共层 beginRender → synchronizeGeometry → endAccess → forgetPresentation 可写展示文件，rebuildWidgets → savePending 还可写位置池；背包 resize/init 收起活动也会经 endCarriedContainer 写文件。候选中的退出后 resize 测试没有覆盖活动 bindings。 | **BLOCKER，接受；最终定向核验已解决**。它是本轮明确契约下遗留接线未清完，不伪称新增库存回归。立即撤权／内存清理保留，落盘移出几何／绘制链，相关真实行为证据及修复历史见下。 |

修复复用原展示代理；之后仅复用原 Spec 审查代理定向核验既有阻塞及修复回归，不增加第二次广度审查。所有原发现与中间失败记录保留。

### SP02-01 第一次修复，待定向核验

原展示代理将 capture／forget 改为纯内存处理，删除 shared rebuild 内保存，由既有安全 tick 结算展示与位置池。相同完整待保存状态的失败被抑制；显式编辑、联合导入／reset 和退出仍可尝试保存。几何 relinquish／init 强制退场仅把原 host 的一次退出保存延后到既有 Post tick，尝试前清引用、失败不重新入列，不是跨宿主失败重试队列；提醒只在原玩家／世界／连接仍匹配时显示。

- `display-fix1-01-red` → `01-green`：活动来源几何收起时触发真实文件保存失败 → 持锁期间无文件 I/O，17/17。
- `display-fix1-02-red` → `02-green`：安全结算遗漏展示清理 → 17/17。
- `display-fix1-03-green`：18/18，补失败不逐 tick 重试与迟到退出不覆盖新 host 文件。
- `display-fix1-04-related`：155 项，152 通过／3 个既有 symlink skip／0 失败错误；Test／GameTest Kotlin 编译成功。XML `/tmp/opencode/latticeui-presentation/fix1-related/`。

以上是原实现代理的实际定点证据，尚不表示 SP02-01 经独立核验解决；定向核验还需检查真实 render／resize 及几何退场链、一次延后退出与新 host 的记录／基线一致性。

### 第一次定向核验与新增修复回归

原 Spec 代理在修复快照 `b097bcc27288c30f68792f4d311fc6f29f448e0c` 上只读核验，未运行测试。确认 SP02-01 的原直接 I/O 链已解决：capture／forget 纯内存、重建不保存，立即撤权保留，重复失败受抑制。原发现保留并标记此部分已解决。

| ID | 发现与依据 | 裁定／状态 |
| --- | --- | --- |
| SP02-02 | 第一次修复引入“自身外部变更”：旧 shared host 退出延后保存，却立即创建新 host/store；新 store 先捕获旧文件基线，旧退出随后修改同路径，导致新 host 下一次保存被判 EXTERNAL_CHANGE 并禁写。新 host 只先写一个文件时也可使另一基线失效；原测试仅覆盖新 host 两文件均先写的方向。违反 RP-2／RP-6／RP-8。 | **BLOCKER，接受；最终定向核验已解决**。属于本轮修复引入，不是第二次广度发现。现已协调旧结算先于新加载，不改真实外部冲突保护，也不回到绘制链写盘。 |

第二次修复继续复用原展示代理，随后复用原 Spec 代理作预算内第二次定向核验；若仍不收敛，主代理重新评估，不追加广度代理。Standards 轴仍为 0，不将两轴发现混合重排。

### SP02-02 第二次修复，待最终定向核验

生产 `LayoutEditPersistence.openAfterExits` 先完成旧退出的一次保存尝试，再打开新 session，加载两个文件的实际结果；不修改 `LayoutStore` 冲突保护，不重试旧退出。Shared 有待结算退出时不立即创建新 host/store，而在既有 Post tick 先消费旧退出、再验证精确 Screen/menu/player/world/connection/environment 并创建仍有效的 host。removed／后续初始化清掉 pending，已退场 actor 不在以后被构造。

- `display-fix2-01-red` 是类型推断编译失败，修正后继续，**不计行为 RED**。
- `display-fix2-02-red`：生产转换协作复现新 session 首次保存被旧退出误伤；`02-green`／`03-green` 18/18。
- 原单向冲突用例被替换，覆盖新布局先保存任一文件、旧退出任一文件失败，以及旧状态不再次保存。
- `display-fix2-04-related`：155 项，152 通过／3 个既有 symlink skip／0 失败错误，Test／GameTest Kotlin 编译成功；XML `/tmp/opencode/latticeui-presentation/fix2-related/`。
- 主代理另外发现 pending 捕获调用 clientLayoutScope 在单机路径会 toRealPath，属于几何边界上的元数据 I/O。原实现代理改为仅捕获／验证内存身份、单机 server 引用及多人 requested/transfer endpoint，canonicalization 留到安全创建阶段；未改 ClientLayoutScope。`display-fix2-05-green` 编译成功、Host 18/18＋TransferLayoutEndpoints 6/6。该直接调用链修正不伪称行为 RED。

待原 Spec 代理在最终修复快照上核验 SP02-01／SP02-02 及修复引入回归；本节绿色定点证据不替代该独立核验或最终完整入口。

### 最后一次定向核验：已收敛

原 Spec 代理 `ses_eb2699e98ffeuAcBPFbdJmATkH` 在固定修复快照 `ed35db236fe7c38d09ef2a648b1bdf817fb9f33f` 完成第二次只读定向核验：

- SP02-01 已解决：capture／forget 纯内存，真实 host 立即移除 binding／撤权，shared 重建不保存，几何退出只在 Post tick 结算，pending 环境捕获／校验无文件 I/O，相同失败受抑制。
- SP02-02 已解决：有待退出实例时不立即加载新文件；Post tick 消费引用、验证精确 actor，生产构造实际调用 `openAfterExits`，旧退出一次尝试后新 session 才读取两文件。部分失败加载实际落盘结果；removed／后续初始化清理 pending，失败不入列，真实外部冲突保护不变。
- 未发现符合预算内阻塞条件的新增修复回归；未运行 Gradle／游戏，不把主代理绿色记录当作自己执行。Standards 0；Spec 累计 2 个 P2 BLOCKER，均已解决，独立 FOLLOW_UP 0。无额外广度审查或超预算定向轮次。

审查快照、每轮父子关系和差异命令保存在 `/tmp/opencode/latticeui-presentation/review-*.json`；三个审查快照另存于经 verify 通过的 `review-snapshots.bundle`（以代码基线为 prerequisite），清理临时审查 worktree 不丢复核证据。它们仅用于不可变审查，不是 main 上提前提交的实现。

## 最终完整回归与产物

最后代码与已核验快照 `ed35db2` 的 `src`／构建配置差异为空。Windows pwsh 持同一 mutex 实际执行一次最终完整命令：

```powershell
./gradlew.bat clean fullCheck --offline --no-build-cache --no-daemon --console=plain
```

`final-clean-full` 退出 **0**（2m20s），configuration cache **reused**；clean 后生产 Java／Kotlin、JUnit Kotlin、GameTest Java／Kotlin 均实际编译，JUnit 与 GameTest 均实际执行；`compileTestJava` 为 NO-SOURCE，不冒称编译了不存在的 Java 测试：

- JUnit **24 份 XML、312 项：308 通过、4 个既有 Windows symlink 权限 skip、0 失败错误**。skip 仍是 LayoutPersistence 路径／祖先两项、LayoutTransfer 一项、ScreenProtection 侧车／锁一项，不计为通过。
- **124/124 required GameTest**（9.066s），required／optional 失败均 0，正常保存关服。
- 发布 jar 隔离守卫通过；主代理另查实际 jar 与 test／gameTest 编译类集合交集为空，gametest／JUnit 类未进入产物。
- 相对新基线，源码仍为 76 个生产文件、27 个 JUnit／support、13 个 GameTest／helper；方法 305→312、122→124，新增／替换聚焦本任务契约，没有新增框架或注册过滤。

正式产物：`build/libs/latticeui-1.0.0.jar`，**890,464 字节**、294 个 class，SHA-256 **`7b036304000a503492b663964d6e61037c9085ba548477146d903ad7cb91f362`**。协议 **15**，客户端与服务端使用同一版本／同批更新；未改已有物品、布局或恢复存档格式。

最终原始日志、XML、GameTest 日志、摘要、jar／哈希及已测源码指纹：`/tmp/opencode/latticeui-presentation/final-20261018-190113/summary.json`；全部 RED、设置／编译失败、GREEN 与整合日志：同归档根目录 `logs/`。完整验证后只追加结果／状态文档，不修改已测实现。

主代理判断：代码与自动化验收满足，无未解决本任务阻塞，提交当前分支后交用户实机验收。不将提交／自动化通过冒充用户逐项实机确认，不推送或触发远端 CI。

## 用户实机走查（未由代理执行）

1. 背包与公共层保存不同来源／位置／变体，分别关闭重开，确认集合和显示独立。
2. 分别导入／重置其中一种布局，确认该范围不再恢复旧来源，另一布局保持；手动打开仍正常。
3. 有活动来源时缩小窗口、切配方书或触发几何收起，确认立即退场、恢复空间不误复活；随后新 GUI 仍能编辑并保存，不出现本进程旧退出造成的外部修改告警。
4. 普通关闭、重连／重生的针对性回归与唯一 cursor 处理交用户完成；真实失败提示／网络延迟／双客户端没有本轮独立日志，不能扩写为已验。

## 证据限制

未操作 Minecraft、窗口、GPU 或真实双客户端。服务端 GameTest 及编译结构证据不等于实机手势／网络。G-01 仍为历史未定位事项，未复现不表示修复；不继续 17／P5。

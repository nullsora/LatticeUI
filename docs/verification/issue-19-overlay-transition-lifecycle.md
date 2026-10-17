# Issue 19：跨界面切换与编辑生命周期

实施／验证日期：2026-10-16；结案日期：2026-10-17。状态：**用户已确认“无问题，可标记完成”，Issue 19 已结案**。验收实现 `ecc5d9351b6096d465b8d8751c0ae859a8ca3f4a`，协议 **13**。任务完成字段为当前状态，triage `ready-for-human` 保留最后分类；下文候选待验文字和逐项证据边界保留历史，用户确认见文末。

## 范围与边界

- 任务：[Issue 19](../../.scratch/latticeui-core/issues/19-overlay-transition-lifecycle.md)；固定基线 `d2a65fb3bd6cc67b33e00dc03f30170f730410e2`，`main`，开工工作区干净，较 `origin/main` ahead 11。远端查询缺少认证，未声称没有开放 PR。本地任务无已知在线 URL。
- 用户选择完整公共来源恢复生命周期，且公共层与背包的意图、顺序及展示独立。普通关闭保留，显式取消、来源失效、停用、导入／重置及临时收起取消；旧授权绝不复用。
- 保留 Issue 17 正式依赖；用户授权基于现有收起机制聚焦本票，不补做 17 列表避让／性能采样、不结案 17、不宣告 P4 完成。Issue 18 已结案。
- 沿用已确认的布局编辑会话、真实服务端物品交互会话两个高层 seam；前台子代理、Windows `pwsh` 验证、`Local\LatticeUI-Gradle` mutex 串行构建。
- 候选完成后一次 Standards／Spec 独立广度复审，最多两轮原代理修复定向核验；逐条保留 `BLOCKER`／`FOLLOW_UP`／`REJECTED` 裁定。
- 真实 Minecraft／双客户端验收交由用户自主完成；自动化不等于实机手势、焦点、绘制或真实网络证据。G-01 仍为历史未定位 FOLLOW_UP。

## 实施与自动化证据

### 前台服务端实施

代理 `ses_ebc35441cffe4NDuOlCgh3gTgO` 实现双范围意图、存档、等价载入／重生、来源守卫、合法双向写回接续、新公共宿主批量恢复及纯取消协议。没有编辑客户端主体、布局或本文。所有命令为前台 Windows `pwsh`、同一 mutex。

- GameTest 命令：`./gradlew.bat runGameTestServer --offline --no-daemon --console=plain`。
- `/tmp/opencode/issue19-server-01-red.log` 退出 1（166/167），`01-green.log` 退出 1（165/167），`01b-green.log` 退出 0（167/167）。首次实现缺失 scope 存档 namespace，修复后通过。
- `issue19-server-02-red.log` 退出 1（167/168），`02-green.log` 退出 1（166/168）。中间错误把非库存 metadata 变化扩大为活动授权失效，违反已有活动会话契约；撤回该扩张，再以 `02b-red.log` 退出 1（167/168）→`02b-green.log` 退出 0（168/168）验证两范围意图取消，不删除历史失败。
- `issue19-server-03-scope-regression.log` 退出 0（169/169）；`04-lifecycle.log` 退出 1（169/170，既有死亡 cursor 失败），`04b-lifecycle.log` 退出 0（170/170）；`05-capacity-cancel.log` 与 `06-final-gametest.log` 退出 0（172/172）。
- `issue19-server-compile-01.log` 为 `compileKotlin compileJava --offline --no-daemon --console=plain`，退出 0；`compile-02.log` 加各任务 `--rerun`，两种生产编译实际执行，退出 0。
- 客户端接入后暴露“取消被旧库存屏障延迟，退出进程后可能保留旧意图”的实现缺口。主代理接受其为本票待修缺口，原服务端代理增加不依赖当前 host 的 `CancelSharedRestore`／`SharedRestoreCancelled`，协议 12→13。该纯取消仅影响公共范围，单调 ID／当前真实玩家限制及连接限定回执保护新意图；不改变背包授权、库存、cursor 或原生菜单结构。
- `issue19-server-cancel-01-red.log` 退出 1（172/173）→`01-green.log` 退出 0（173/173）；`02-red.log` 退出 1（173/174）→`02-green.log` 退出 0（174/174）。`03-lifecycle-wire.log`、`03b-lifecycle-wire.log` 各退出 1（174/175），新增取消测试通过但既有死亡 cursor 场景失败；最后 `04-reconnect-final.log` 退出 0，**176/176**。
- `issue19-server-cancel-compile-01.log` 为两种生产编译各 `--rerun`、退出 0；`compile-02.log` 退出 0，Kotlin 执行／Java UP-TO-DATE。以上并非最终全量联合构建。

### 前台客户端／布局实施

代理 `ses_ebc2079a0ffeAUxLZupB6rThz3` 实现公共宿主 tick 批量恢复、真实 containerId／owner 回执路由、布局范围展示持久化与保存失败回退、关闭保留和取消、旧输入清理。中途用户要求继续时复用原会话，没有新增实施或审查代理。

- 普通命令为 `./gradlew.bat test --tests '*<TestClass>' --console=plain`；编译为 `compileKotlin compileJava`。定向集合为 `CarriedContainerClientStateTest`、`HostInPlaceEditingTest`、`ShulkerLayoutTest`、`LayoutTransferTest`、`LayoutPersistenceTest`、`SharedOverlayHostRoutingTest`。日志均在 `/tmp/opencode/`。
- `issue19-client-red1.log` 观察到 LayoutTransfer 20 项中失败 1／skip 1，但第一次工具超时无可靠 Gradle 退出码；`green1.log` 退出 0（19 通过／1 skip）。`red2→green2`（HostInPlaceEditing 10 项）、`red3→green3`（ShulkerLayout 21 项）、`red5→green5`（ClientState 14 项）、`red6→green6`（LayoutTransfer 21 项／1 skip）均有退出 1→0 的真实行为循环。
- `issue19-client-compile4.log` 调用中断，没有退出码或完成标记，当时 XML 10 通过不冒称构建成功。`targeted7.log` 退出 1（137 项，失败 1／skip 3，旧“公共 GUI-lifetime”断言），按新确认规格更新后 `targeted8/9/11/12.log` 均退出 0，134 通过／3 skip。`red10→green10` ClientState 14 项为 1→0。最终该轮 XML 在 `/tmp/opencode/issue19-client-targeted12-results/`。
- 原代理报告上述取消延迟缺口，未掩盖为已支持。服务端纯取消协议补齐后，原客户端代理接入立即发送及匹配 ack；拒绝最多自动 fresh 重试一次，不逐 tick 洪泛，旧 saved reply 不激活。单来源结束／收起仍用精确 token-qualified Close，不清空整个公共来源集合。
- `issue19-client-cancel-red1→green1.log` ClientState 15 项、`red2→green2.log` 16 项、`red3→green3.log` 17 项均退出 1→0；`integration4.log` 双编译＋17 项退出 0；`red5→green5.log` HostInPlaceEditing 11 项退出 1→0，覆盖 reset 原子失败回退。
- `issue19-client-cancel-targeted6.log`／`targeted7.log` 双编译和六类回归均退出 0，**141 项：138 通过、3 个既有 Windows symlink 权限 skip、0 失败／错误**。最终 XML 在 `/tmp/opencode/issue19-client-cancel-targeted7-results/`。这不是完整 JUnit，也不是 woven Screen／GL／实际网络验证。

### 历史守恒失败保留

本轮服务端多个中间运行重现既有 `deathAndDisconnectNativeRemovalDropTheSoleCursorOnceAndClearAllAuthority` path 0；另有既有 `actualPlayerListRespawnUsesHandedOffInventoryAndNativeCursorIsNeverCopied` path 0，日志报告 cursor 掉落查询为空。它们不是新取消断言失败；原样后续运行通过。既有 G-01 与本轮现象继续按未定位 `FOLLOW_UP` 保留，不宣称共同根因、纯环境问题或已经修复；没有改断言、过滤或 skip 掩盖。当前未扩大到历史 G-01 专题定位，最终全量仍须包含这些 required 用例。

## 复审发现与主代理裁定

用户已确认以开工 `d2a65fb3bd6cc67b33e00dc03f30170f730410e2` 为固定基线。实现候选 `7449587b055af953ac7264597dd6aae31859e0df`；真实非空命令 `git diff d2a65fb3bd6cc67b33e00dc03f30170f730410e2...7449587b055af953ac7264597dd6aae31859e0df`，21 文件，包含全部新增文件。提交列表为 `7449587 feat: restore shared overlay sources across GUI lifecycles`。

一次前台并行双轴广度复审：Standards `ses_ebbb7a8d2ffe8NtpbtzrjPZh4g`；Spec `ses_ebbb7a8c7ffeTquA3QYttGZQyO`。两者只读静态核对，未运行 Gradle／客户端。主代理逐项核对生产路径后裁定：

| ID／轴 | 原发现与依据 | 主代理裁定 | 状态 |
| --- | --- | --- | --- |
| ST19-01／Standards，P2 | 新重置事务失败后 checkpoint 不恢复 `restoreResetRevision`，随后 `savePending`／关闭会误清展示文件；违反技术设计“失败不消费 reset 代次”。 | `BLOCKER`，有效；修复整个失败→重建／关闭序列，不只立即返回值。 | 第 1 轮 `ecc5d93` 修复，原 Standards 确认 resolved |
| ST19-02／Standards，P2 | `LayoutStore.resetLayout` 新增 EDIT 限定，而公共管理面板使用态仍提供二次确认重置；实际调用恒 false，违反既有使用态重置契约。 | `BLOCKER`，有效；保留宿主 cursor／手势／等待安全检查，不要求仅为重置自动进入编辑。 | 第 1 轮 `ecc5d93` 修复，原 Standards 确认 resolved |
| ST19-03／Standards，P2 | 新纯取消 pending 表强持有旧 Screen／Menu／Player／world／Connection，断线未清理；旧回执拒绝后可永久保留旧世界。 | `BLOCKER`，有效；生命周期结束释放环境对象，只保留按 scope／玩家限定的最小取消标记。 | 第 1 轮 `ecc5d93` 修复，原 Standards 确认 resolved |
| SP19-01／Spec，P2 | 与 ST19-01 同源：布局文件被锁时 reset 返回失败，管理面板重建触发 passive save 后仍清空来源展示；违反 spec 失败保留 live／文件。 | `BLOCKER`，有效，保留本轴独立编号，以同一最小回退修复。 | 第 1 轮 `ecc5d93` 修复，原 Spec 确认 resolved |

Standards 共 3 项／最高 P2，Spec 共 1 项／最高 P2，无独立范围扩张发现。主代理批量交回原客户端实施代理修复，再由原两轴限定定向核验；不清空历史、不新增广度审查。

### 第 1 轮集中修复与原两轴核验

- 复用客户端实施代理 `ses_ebc2079a0ffeAUxLZupB6rThz3`，checkpoint 同时保存／恢复 reset 代次；验证失败 reset/import 后仍持有布局锁的面板重建、passive save、关闭／重开，不仅检查立即返回。
- 使用态重置不再受 EDIT 限定；宿主保留保护、cursor 为空、手势结束及等待门禁。真实 `LayoutEditPersistence` 回调的面板二次确认测试验证成功且 mode 不变。
- 纯取消请求在确切连接登出、生命周期 reset 或环境失效时剥离旧 identity，仅保留最小 scope／玩家取消标记；新环境重新绑定，旧／null 回执不能误清新请求，不使用 GC 时序断言。
- `/tmp/opencode/issue19-fix1-client-red1→green1.log` Host 12 项、`red2→green2.log` Host 13 项、`red3→green3.log` ClientState 18 项、`red4→green4.log` ClientState 19 项，均为 Gradle 退出 1→0。`green2`／`green4` 命令显式包含双编译；`panel5.log` ManagementPanelWarning 3/3、退出 0。
- `issue19-fix1-client-targeted6.log` 双编译（UP-TO-DATE）＋六类 JUnit 实际执行，退出 0，**145 项：142 通过／3 个既有权限 skip／0 失败错误**，XML `/tmp/opencode/issue19-fix1-client-targeted6-results/`。`git diff --check` 通过。尚未执行最终全量；修复通过不替代独立核验。

两位原审查代理限定 `git diff 7449587b055af953ac7264597dd6aae31859e0df...ecc5d93` 核验，没有重新扫描整票或运行游戏。主代理接受以下定向结论：

### Standards

历史 ST19-01／02／03 全部 resolved。checkpoint 回退覆盖失败后的完整保存／关闭序列；使用态面板重置恢复且宿主门禁仍在；旧取消 identity 沿确切连接、环境失效及 reset 生产路径释放，仅留下最小取消标记。无修复引入的新阻塞。历史 3 项／最高 P2，当前未解决 0／严重度 NONE。

### Spec

历史 SP19-01 resolved，新增完整面板序列覆盖失败后 live、位置池与两份文件不变。使用态重置和取消环境释放未引入本票规格回归。历史 1 项／最高 P2，当前未解决 0／严重度 NONE。

预算实际使用：一次并行双轴广度、一次同代理定向核验；没有清空发现或增加审查代理。两轴报告独立保留，不因同源修复合并编号。

## 最终完整验证与玩家验收

### 主代理最终完整验证

在 `ecc5d9351b6096d465b8d8751c0ae859a8ca3f4a` 上仅执行一次真正启动的完整命令：

```powershell
./gradlew.bat test --rerun build runGameTestServer --rerun --no-build-cache --offline --no-daemon --console=plain
```

- 前台 Windows `pwsh`，`Local\LatticeUI-Gradle` mutex。日志 `/tmp/opencode/latticeui-issue19-final-full.log`；Gradle 退出 **0**，`BUILD SUCCESSFUL in 42s`。生产编译／jar为 UP-TO-DATE，对应同一最终实现；普通 `test` 和 `runGameTestServer` 均实际执行，不冒称重编译全部源。
- 首次工具尝试使用 WSL UNC 日志路径时在 Out-File 路径解析阶段失败，Gradle 未启动，没有测试结果，不能记为失败构建或完整回归。改用 `D:/Temp/latticeui-issue19-final-full.log` 后再复制证据至上述路径；mutex 名用 `[char]92` 构造以避免工具的反斜杠转义。
- **JUnit 22 份 XML、345 项：341 通过、0 失败／错误、4 个既有 Windows symlink 权限 skip**。skip 为 LayoutPersistence 路径／祖先两项、LayoutTransfer 一项、ScreenProtection 侧车／锁一项；不将 skip 计为通过。
- **176/176 required GameTest**，12.82 秒；全部维度保存、正常关服。历史 G-01／本轮死亡 cursor 现象此次未复现，仍未定位／未宣称修复，不曾过滤 required 或放宽守恒断言。
- 最终 **`build/libs/latticeui-1.0.0.jar`**：**1,326,130 字节**，SHA-256 **`bfaa665340e77a71df04cbf1f0a484a3fa6c82967e63689c199d9ef01129c0fc`**。344 个编译 class 与 jar 逐字节一致，无差异／缺失／多余 class；Mixin JSON 可解析，中英语言键集合一致。协议 **13**，双端一起更新。存档 version 2、展示文件按 kind 隔离，不迁移旧开发格式，旧恢复偏好可能需显式重开。
- 原始最终 XML、GameTest 日志及汇总在 **`/tmp/opencode/latticeui-issue19-final-results/summary.json`**；收集脚本 `/tmp/opencode/latticeui-issue19-collect-results.py` 仅整理已有产物，未启动客户端或改源码。所有中间失败证据保留。

主代理判断：本票代码／自动化／预算内复审可交付，无未解决本票代码阻塞；转 `ready-for-human`。以下真实客户端及独立服务器双客户端综合场景**尚未执行**，不填写完成字段、不解除本票完成依赖，不结案 17 或宣告 P4 完成。

### 玩家验收步骤与待验矩阵

准备：客户端与独立服务器同时换协议 13 同一 jar；生存模式，主物品栏／快捷栏直接携带两个内容不同的潜影盒 A/B 和一个末影箱来源。选择足够摆放的 GUI 缩放，记录初始来源槽、容器内容及 cursor 物品数。验收由用户自主完成，代理不操作电脑／Minecraft、不生成虚构实机结果。

| 场景 | 用户操作与预期 | 当前证据边界 |
| --- | --- | --- |
| 背包／公共独立与正常切换 | 背包打开 A，公共箱子打开 B／末影箱并改位置／锚点／标题。箱子→熔炉→箱子时自动恢复公共集合和展示；回背包只恢复背包集合／展示。再在两布局访问 A 合法改内容，应读到最新内容且不互相改位置／复活已取消集合。 | 自动化覆盖双范围／新 token／合法写回，真实连续 Screen 切换待验。 |
| 来源失效与显式取消 | 正常关闭后移动或用数据相同新物品替换原来源，移回也不自动恢复；单个显式结束／移除后切换不恢复该来源，不影响兄弟。保留原 Shift／数字键／丢弃和数量变化撤权语义。 | 服务端真实菜单覆盖，真实手势／网络待验。 |
| 退出／重连／重生 | 公共展开 A/B／末影箱，正常退出重进、断线重连、实际保留库存的死亡重生后打开新公共 GUI：原槽等价来源恢复、新授权、最新真实库存。非保留库存／非等价来源不误恢复；背包自身记录独立。 | 原生保存／连接／Clone GameTest 覆盖，真实新进程／实际客户端重生待验。 |
| 保护／收起／停用 | 熔炉配方书开关、缩放／窗口缩小再恢复；冲突来源结束访问、位置不漂移、空间恢复不复活。界面停用后立刻关闭／重连，重新启用仍不重开旧来源，管理入口可达。 | 几何／精确关闭／纯取消自动化覆盖，实际几何事件／绘制待验；17列表避让／性能仍排除。 |
| 编辑／焦点／导入重置 | cursor 非空或拖拽中进入编辑被拒绝；编辑态原槽／公共槽不操作。结束编辑／关闭／切换后旧 hover、焦点、下拉及捕获不复用。USE 下二次确认可重置；成功导入／重置取消公共恢复，失败保存保持 live／文件／意图。 | 布局与真实文件回退测试覆盖，实际焦点／匹配释放／原控件待验。 |
| 持有物关闭与延迟 | 从原 GUI／公共容器拿起物品后关闭，原菜单处置唯一 cursor，无重复丢弃／遗留；人为延迟下快速开关 GUI、开请求／恢复未完即关闭／停用，迟到回执不在新界面激活旧模块。 | 原菜单守恒、旧 token／epoch、客户端协调器测试覆盖；真实延迟网络待验，G-01 保留。 |
| 两玩家隔离及完整交互回归 | 独立服务器两个真实客户端交错切换／重连，各自末影箱／来源／同步互不串用；保留 Issue 18 原 Shift 路线、跨区拖拽、双击、机器结果回调及唯一 cursor 矩阵，不以普通点击成功代替。 | 独立服务端 GameTest／既有166项回归保留，真实双客户端及完整手势矩阵待验。 |

未通过的场景必须记录具体操作、来源槽、库存与 cursor 前后结果后再裁定；用户总体确认前不勾选任务人工清单。此候选不是 P4 全面完成声明。

### 2026-10-17：用户验收确认，结案

- 用户对上述候选明确反馈“无问题，可标记完成”，并请求生成交接文档。主代理接受本票整体验收，更新任务完成字段，保留 triage `ready-for-human` 作为最后分类。
- 验收实现及 jar 仍为上方最终完整验证对应版本；本次结案仅修改文档，没有生产／测试变更，没有新构建、不同产物或额外实机操作。
- 用户总体确认是结案依据；未提供每项真实客户端、独立服务器双客户端或延迟矩阵的独立日志，代理也未代操作，因此不倒填各行“当前证据边界”。这些历史待验文字不推翻本次整体验收状态，也不表示每项已有独立自动化／实机证据。
- 一次广度／一次原代理定向核验的发现及裁定、失败日志、四项权限 skip、G-01 和本轮死亡 cursor 查询未定位 FOLLOW_UP 全部保留；不因用户接受宣称根因已修复。
- 本票完成仅解除相应的 19 完成依赖，不结案 17、不宣告 P4 全部完成，也不自动启动后续任务。

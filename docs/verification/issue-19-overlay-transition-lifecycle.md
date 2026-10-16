# Issue 19：跨界面切换与编辑生命周期

日期：2026-10-16。状态：实现候选已齐备，待独立复审、最终完整回归及人工验收，未结案。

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
| ST19-01／Standards，P2 | 新重置事务失败后 checkpoint 不恢复 `restoreResetRevision`，随后 `savePending`／关闭会误清展示文件；违反技术设计“失败不消费 reset 代次”。 | `BLOCKER`，有效；修复整个失败→重建／关闭序列，不只立即返回值。 | 第 1 轮待修 |
| ST19-02／Standards，P2 | `LayoutStore.resetLayout` 新增 EDIT 限定，而公共管理面板使用态仍提供二次确认重置；实际调用恒 false，违反既有使用态重置契约。 | `BLOCKER`，有效；保留宿主 cursor／手势／等待安全检查，不要求仅为重置自动进入编辑。 | 第 1 轮待修 |
| ST19-03／Standards，P2 | 新纯取消 pending 表强持有旧 Screen／Menu／Player／world／Connection，断线未清理；旧回执拒绝后可永久保留旧世界。 | `BLOCKER`，有效；生命周期结束释放环境对象，只保留按 scope／玩家限定的最小取消标记。 | 第 1 轮待修 |
| SP19-01／Spec，P2 | 与 ST19-01 同源：布局文件被锁时 reset 返回失败，管理面板重建触发 passive save 后仍清空来源展示；违反 spec 失败保留 live／文件。 | `BLOCKER`，有效，保留本轴独立编号，以同一最小回退修复。 | 第 1 轮待修 |

Standards 共 3 项／最高 P2，Spec 共 1 项／最高 P2，无独立范围扩张发现。主代理批量交回原客户端实施代理修复，再由原两轴限定定向核验；不清空历史、不新增广度审查。

### 第 1 轮集中修复（待原两轴核验）

- 复用客户端实施代理 `ses_ebc2079a0ffeAUxLZupB6rThz3`，checkpoint 同时保存／恢复 reset 代次；验证失败 reset/import 后仍持有布局锁的面板重建、passive save、关闭／重开，不仅检查立即返回。
- 使用态重置不再受 EDIT 限定；宿主保留保护、cursor 为空、手势结束及等待门禁。真实 `LayoutEditPersistence` 回调的面板二次确认测试验证成功且 mode 不变。
- 纯取消请求在确切连接登出、生命周期 reset 或环境失效时剥离旧 identity，仅保留最小 scope／玩家取消标记；新环境重新绑定，旧／null 回执不能误清新请求，不使用 GC 时序断言。
- `/tmp/opencode/issue19-fix1-client-red1→green1.log` Host 12 项、`red2→green2.log` Host 13 项、`red3→green3.log` ClientState 18 项、`red4→green4.log` ClientState 19 项，均为 Gradle 退出 1→0。`green2`／`green4` 命令显式包含双编译；`panel5.log` ManagementPanelWarning 3/3、退出 0。
- `issue19-fix1-client-targeted6.log` 双编译（UP-TO-DATE）＋六类 JUnit 实际执行，退出 0，**145 项：142 通过／3 个既有权限 skip／0 失败错误**，XML `/tmp/opencode/issue19-fix1-client-targeted6-results/`。`git diff --check` 通过。尚未执行最终全量；修复通过不替代独立核验。

## 最终完整验证与玩家验收

尚未执行本轮完整回归或玩家验收。不得据历史 Issue 18 的结果填写本票通过。

# Issue 15：标准容器上的独立公共布局

历史验证日期：2026-10-05。用户于 2026-10-08 确认整体接受并指定本票结案，完成字段见[Issue 15](../../.scratch/latticeui-core/issues/15-shared-overlay-layout.md)。下文限定宿主、协议 8 与产物均为历史；当前生产实现、协议 10 和产物以 [Issue 24 验证记录](issue-24-generic-shared-overlay.md)为准。

## 范围与测试边界

- 固定基线：`f1678ee839c26496aa38f41d02d6a02d12759276`，`main`。
- 宿主：精确原版箱子 `ContainerScreen`／`ChestMenu` 与熔炉 `FurnaceScreen`／`FurnaceMenu`；不替换原 Screen 或菜单，不改原 Slot 坐标。
- 公共布局：复用 P1 布局会话、管理面板、网格／锚点及环境隔离持久化；采用独立 `SHARED_OVERLAY` 布局，仅额外随身容器与编辑／管理功能模块，不含玩家基础库存、装备或合成模块。
- 已确认自动化 seams：布局编辑会话、真实服务端物品交互会话。单元测试不模拟 Minecraft 绘制；GameTest 检查真实菜单、库存结果、来源失效与关闭生命周期。
- 本票不自动创建公共层来源恢复意图，也不更改已验收的背包恢复归属；自动公共来源恢复与组合生命周期按 Issue 19 收敛。布局位置偏好与真实访问授权保持分离。
- 默认原 GUI 主体矩形用于拒绝非法摆放；Issue 16 的外伸／手动区域、Issue 17 的完整空间冲突与恢复、Issue 18～19 的完整交互和组合验收不在本次完成声明内。
- 子代理前台串行实施，避免同一 Windows Gradle 工作目录的并发构建；独立广度复审仅一次，随后只复用原审查代理定向核验，按 `AGENTS.md` 保留发现与裁定。

## 实施与自动化证据

- 前台布局代理 `ses_ef5d2f88cffeudNTE0WBUmbi4m`：复用布局持久化，公共层默认控制功能模块、禁止基础库存，多个潜影盒与单末影箱、默认矩形约束、锚点／变体／非法落点不修改保存值。`/tmp/opencode/issue15-layout-01-{red,green}.log`～`05-{red,green}.log` 各组 RED 退出 1、GREEN 退出 0；位置池／scope／kind 隔离及导入导出沿用原实现，`issue15-layout-06-reuse-green.log` 退出 0。六个布局测试类逐个前台回归通过；不把复用验证冒称新增生产改动的 RED。
- 前台服务端代理 `ses_ef5c0c42effe252bZxYB6dvtVQ`：箱子与熔炉 36 bank，原 Slot 固定身份、保留原 Shift 与熔炉产物回调，合法写回保持已有背包恢复记录／原存档数据，取消后不复活。新 `SharedOverlayContainerGameTests` 11 项，既有共存测试新增箱子并行场景并更新槽表长度；普通库存结果、两类宿主全来源容量、pending／Ready、真实燃料／结果限制与回调、关闭唯一 cursor、来源失效／非法来源／配置／异玩家及旧对象／旧 token 有真实菜单证据。
  - `/tmp/opencode/issue15-server-red-01-chest-parallel.log` → `green-01b-chest-parallel.log`、`red-02-furnace.log` → `green-02-furnace.log`、`red-05-activation.log` → `green-05-activation.log`、`red-10-native-slot-identity.log` → `green-10c-native-slot-identity.log` 均有真实行为失败到成功的证据。
  - 初次 Slot 固定身份修复遗漏构造重载，两个中间 GREEN 命名日志实际失败，修正全部构造后 139/139 正常通过；两次测试错误分别把石头误认为不可烧炼、要求原版搬移后仍保持 ItemStack 引用，已按原语义纠正。若干中间运行断言通过后原生关服保存超时，另一次 launcher 参数覆盖导致未启动；这些均不计为完整成功，不声称原生卸载问题已修复。最终 `issue15-server-green-12d-shared-overlay-batch.log` 正常退出，141/141。
- 前台客户端代理 `ses_ef583ac06ffe7t7zdIzMNA8nW3`：`SharedOverlayHost` 复用现有管理／绘制／显示映射与 `SHARED_OVERLAY` 存储；多 bank 回执按具体宿主隔离，编辑门槛与全屏库存防穿透，临时控制入口、banner 输入优先级、熔炉延后绘制与 tooltip 限定接入。`/tmp/opencode/issue15-client-01-red.log`～`05-red.log` 与对应 GREEN 记录实际行为循环；首轮客户端逐类回归 75/75，收尾受影响五类 64/64（含 LayoutSession）。准确调用点核对见 `issue15-client-furnace-bytecode.log`、`issue15-client-resume-mixin-targets.log`。这些不是实际 GL 绘制或真人手势证据。

### 主代理候选完整验证

前台 Windows 命令（仓库目录）：

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 日志 `/tmp/opencode/issue15-candidate-build-2026-10-05.log`：退出 0，`BUILD SUCCESSFUL in 31s`，JUnit 和专用 GameTest 实际执行，正常关服。
- 14 份 JUnit XML：196 项，193 通过、0 失败／错误、3 个既有 Windows 符号链接权限跳过；时间 `2026-10-05T05:55:55.956Z`～`05:56:00.003Z`。跳过为 LayoutPersistence 两项符号链接路径／祖先保护、LayoutTransfer 一项符号链接保护，不声称通过。
- 141/141 required GameTest（原有 129＋本票 12）通过，不代表实际双客户端登录、真实启动或完整原 GUI 手势验收。
- 候选 `build/libs/latticeui-1.0.0.jar`：860975 字节，SHA-256 `fc3ddc061f0eb616d5c830d9e0a8f61827f2fb6231f301a719ed2e589033f495`。全部 221 个编译 class 与 jar 字节一致，无多余／缺失／差异，无旧原型宿主与桥接类；Mixin 与双语 JSON 可解析。协议 **8**，客户端与服务端必须一起更新。后续复审如修改产物，以最终完整验证节为准。

## 独立复审发现与主代理裁定

候选提交 `3f68723`，固定 diff `git diff f1678ee839c26496aa38f41d02d6a02d12759276...3f68723`。一次前台并行双轴广度复审：Standards 代理 `ses_ef559af14ffeDJuM1t6w9oxV9s`，Spec 代理 `ses_ef559aefdffeyM1qpKFFY6zqtG`。两轴分别保留发现，主代理裁定如下，不因修复删除历史或再开广度扫描。

| ID／轴 | 发现与依据 | 主代理裁定 | 修复／核验状态 |
| --- | --- | --- | --- |
| S15-01／Standards，P2 | 公共控制模块窗口越界会走背包永久找回逻辑并保存新位置；违反技术设计第 16 节临时入口、不搬保存位置约定。现持久化测试反而锁定这种公共迁移。 | `BLOCKER`，有效。保留背包已验收找回行为，只取消公共层隐式迁移。 | 第 1 轮 RED→GREEN 和原 Standards 核验确认解决。 |
| P15-01／Spec，P2 | 同一控制位置漂移：800×600 下 `TOP_LEFT/(41,1)` 缩到320×240、熔炉主体 `(72,37,176,166)` 时保存成 `(1,1)`，再放大不恢复；违反 spec:131。 | `BLOCKER`，与 S15-01 同源，保留本轴独立发现，由同一最小修复解决。 | 第 1 轮同源修复和原 Spec 核验确认解决。 |
| P15-02／Spec，P2 | Init 后未打开来源，外部追加 Slot 使形状失配，客户端 Pre 与 slotClicked 一律阻断；服务端 `ownsInteractions=false` 仍允许原生。违反 Issue15 普通原 GUI 输入不劫持和 ADR0001 限定接管。 | `BLOCKER`，有效。按真实库存接管状态区分：未接管退出公共宿主、原生处理当前输入；已接管异常保持 fail-closed。 | 第 1 轮 RED→GREEN 和原 Spec 核验确认原复现场景解决；回调内命中回归另记 P15-03。 |
| P15-03／Spec 第 1 轮定向新增，P2 | 未接管宿主在 native callback 内、原生 findSlot 之前追加外部槽，slotHit 仍按 bank 空映射漏掉该槽，直到 slotClicked 才撤出并放行 `-999`，持有物可能误丢。原生目标解析前未做同一撤出判断，违反 Issue15 普通原界面不劫持与原容器规则。 | `BLOCKER`，接受。这是第 1 轮回退引入的具体物品正确性回归，符合定向新增阻塞条件；不能仅以原 P15-02 已解而忽略。 | 第 2 轮 RED→GREEN 和原双轴最终定向核验确认解决，无新增阻塞。 |

Standards 无其他可行动 smell；Spec 无独立需求遗漏／scope creep。主代理保留所有发现和裁定，实际使用一次广度复审、两轮修复与同代理定向核验收敛；未重新审查已接受 Issue 14 历史。

### 第 1 轮集中修复证据

- 原布局代理修复公共层永久回迁，仅 `SHARED_OVERLAY` 跳过保存位置找回，背包行为不变。`/tmp/opencode/issue15-fix1-layout-red.log` 真实复现 `(41,1)→(1,1)`；`green.log` 成功。`persistence.log` 30 通过、2 既有权限跳过；`backpack-regression.log` 21/21，`session-regression.log` 22/22，`compile.log` 编译通过。新测试覆盖存在空闲位置的真实熔炉矩形、缩小／放大／关闭／重开，保存字段和文件字节均不变。
- 原客户端代理修复未接管形变：最小屏幕独立 `SharedOverlayHostRouting` 观察真实宿主身份、槽表、库存接管与 pending 屏障，撤出时清本体控件／捕获／待绘 tooltip，当前输入直接交原生。已获得库存接管的宿主保持安全拒绝，迟到 grant 不 Ready，不附表；同帧熔炉延后绘制及 cursor 回退也按是否仍附着处理。`/tmp/opencode/issue15-fix1-client-01-red.log` → `01b-green.log` 有真实回调序列 RED→GREEN；最终五个受影响类共 46/46（Routing 4、State 13、Panel 12、SlotDisplay 14、PanelWarning 3），日志 `issue15-fix1-client-final-<TestClass>.log`。实际生产调用点／编译字节码核对见 `issue15-fix1-client-call-sites.log`、`issue15-fix1-client-mixin-targets.log`。普通 tooltip 桥接仍在 client 包；测试不声称实际 GUI 已运行。
- 原 Standards 定向确认 S15-01 解决且修复范围无新增规范／关键正确性发现；原 Spec 确认 P15-01、P15-02 原场景解决，但发现回调内目标解析晚于撤出的 P15-03。主代理接受此修复引入的回归为 `BLOCKER`，进入第 2 轮，不新开广度扫描、不增加审查代理。
- 修复提交 `3aa5123` 的主代理前台完整构建 `/tmp/opencode/issue15-final-build-2026-10-05.log` 退出 0，`BUILD SUCCESSFUL in 30s`，141/141 GameTest；此时尚有新接受 P15-03，因此是修复中间证据，不代表最终无阻塞交付。

### 第 2 轮命中解析修复证据

- 复用原客户端代理，仅改 Host／Routing／槽位显示 Mixin 与高层路由测试。私有 `findSlot(DD)` 的限定入口在原生 hover 遍历前核验宿主：未接管失配先撤出再运行原生命中，nullable hover 不再覆盖原函数，原 outside 判定和真实外部槽编号保留；已接管或 pending 异常仍拒绝，不放行伪造目标。
- 完整表校验在目标／帧入口；逐槽 hover／render 做 O(1) 槽数检查，数量变化才重验，不在 972 个附加槽上逐个完整扫描。不据此宣称实际帧率改善。
- `/tmp/opencode/issue15-fix2-client-01-red.log` 实际记录目标“预期63，实际-999”；`01-green.log` 验证箱子／熔炉 callback 内追加外部槽后仍是原生放置目标，不误变外丢。四类最终回归 44/44（Routing 5、State 13、SlotDisplay 14、Panel 12），日志 `issue15-fix2-client-final-<TestClass>.log`；源码／字节码核对见 `issue15-fix2-client-call-sites.log`、`issue15-fix2-client-mixin-targets.log`。不是实际游戏操作结果。
- 本轮提交 `666b8f9`，原双轴代理限定 `git diff 3aa5123...666b8f9` 核验，确认 P15-03 真正先撤出再解析原生目标、原阻塞不回归，无新 `BLOCKER`／`FOLLOW_UP`；没有重新扫描全票或新增审查代理。Standards 历史 1 项解决、0 未解决，当前最严重 `NONE`；Spec 历史 3 项解决、0 未解决，当前最严重 `NONE`。主代理接受两轴结论；所有旧失败与裁定保留。

## 最终完整验证与交付

- 代码：`3f68723` 实现候选、`3aa5123` 第 1 轮修复、`666b8f9` 第 2 轮命中修复，均提交在当前 `main`；未推送。
- 最后一轮完整命令沿用上方 Windows `build runGameTestServer --rerun --offline --no-daemon --console=plain`。`/tmp/opencode/issue15-final-verified-build-2026-10-05.log` 虽 141/141 断言通过，但关服保存超过 300 秒，**不算构建成功**。线程证据 `issue15-final-shutdown-threads-2026-10-05.log`：Server thread 在原生 `CompletableFuture.postComplete → ChunkMap.processUnloads → MinecraftServer.stopServer` 高 CPU 执行，未定位完整根因；不是本体测试失败，也不声称已修复原生卸载问题。
- 仅终止经 PID／父 PID／项目路径和 GameTest 参数核实的本次超时测试子进程，未终止其他 Java 或客户端、未删除测试世界／用户文件；清理日志 `issue15-final-shutdown-cleanup-2026-10-05.log`。不修改功能代码、测试断言或运行参数掩盖超时，同一完整命令重跑：`/tmp/opencode/issue15-final-retry-build-2026-10-05.log` 退出 **0**，`BUILD SUCCESSFUL in 27s`，**141/141 required GameTest**，正常关服。
- 该重跑的生产编译／jar／JUnit 为 UP-TO-DATE；它们对应同一最终代码，不冒称 JUnit 再执行。因此另前台执行 `winpwsh -NoProfile -Command './gradlew.bat test --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'`：`/tmp/opencode/issue15-final-junit-2026-10-05.log` 退出 **0**，`BUILD SUCCESSFUL in 14s`，普通 test 实际执行。
- 最终 15 份 JUnit XML：**202 项、199 通过、0 失败／错误、3 既有 Windows 符号链接权限跳过**，时间 `2026-10-05T11:17:38.906Z`～`11:17:41Z`；跳过边界仍为上方两项 LayoutPersistence／一项 LayoutTransfer，未转为通过。
- 最终 **`build/libs/latticeui-1.0.0.jar`**：**875306 字节**，SHA-256 **`6dd04bc6272465fe667fcaf6b1530f931820531749e68c45576f77c50177ff9c`**。全部 **229** 个编译 class 与 jar 字节一致，无缺失／差异／多余类，无旧原型类；两个普通桥接都在 client 包，Mixin 和双语 JSON 可解析。协议 **8**，须双端同时换 jar。
- 主代理最终判断：本票代码、自动化和预算内复审完成，无未解决代码阻塞；**原生 GameTest 关服偶发超时记为运行环境 `FOLLOW_UP`，根因未确定**，保留失败证据而不因此伪造成功。尚无真实客户端启动／GL／命中／完整手势证据，故仅转 `ready-for-human`，不填 `Completion: completed`、不解除本票完成依赖、不启动 Issue 16～19，也不宣称 P4 整体完成。

## 玩家验收

真实客户端验收由玩家自主完成；未运行客户端、截图或代操作。

1. 双端更新协议 8 的同一最终 jar；生存模式，主物品栏／快捷栏直接携带两个有不同内容的潜影盒和一个末影箱物品，选有充足 GUI 逻辑空间的缩放。
2. 打开箱子，在来源槽悬停按 V 分别展开三个容器；普通左右键在原箱子／原玩家槽／附加容器间取放，原右键与无关原控件正常，无重复物品、第二份鼠标持有物或模块空白意外丢弃。关闭应结束所有公共访问。
3. 在箱子编辑公共模块的位置、标题变体与九宫格锚点；改动原 GUI 主体内的落点应拒绝、保存位置不变。关闭后打开熔炉，V 显式重新打开来源，应采用同一公共布局的位置偏好；本票不承诺自动恢复来源。
4. 在熔炉普通投料／燃料／取产物并在模块之间取放；原 GUI 主体、槽位与燃料／结果规则保持。原 Shift 路线不走公共容器，公共容器 Shift 返回玩家库存。配方书按钮继续可用，外伸区域避让／完整冲突恢复仍待 Issue 16～17，不以本票接受它们。
5. 鼠标拿着物品或正在拖拽时点击编辑：明确拒绝，物品不被归还或丢弃；空手完成拖拽后可编辑。在编辑模式点击原槽／附加槽、Q／数字键／V、拖拽与双击均不改变物品；控制／管理操作只处理一次，E／Esc 可关闭。退出编辑后正常取放，不沿用旧 hover／capture。
6. 单独修改 E 背包布局，再箱子↔熔炉切换：背包与公共层的控制位置、布局和位置池互不覆盖；公共层管理／导出／导入／重置不修改背包布局或来源展示。跨另一世界／服务器也保持原有隔离。
7. 测试实际两种界面的槽位高亮、标题／控件 tooltip、管理浮层、唯一 cursor、奇数视口和 GUI 缩放后的点击一致性。尤其核对熔炉配方书窄屏分支与保存告警 banner 覆盖控件时不穿透；管理入口收起／越界时仍可达且不为宿主改写保存值。完整收起恢复的组合验收仍属 Issue 17／19。
8. 保留 v0.9 回归：背包先打开 A/B，设置展示并关闭；在任一公共宿主打开 A 并合法改内容后关闭，再 E 应以背包原位置／标题／锚点读取最新内容。仅公共层首次打开的 C 不加入背包恢复；移动／替换来源、显式取消后移回或仅在公共层重开，不复活已取消的背包意图。

### 2026-10-08：用户验收接受

用户反馈“无问题”并明确确认结案 15、23、24。本票由整体玩家接受结案，代理未代跑客户端或记录逐步操作。原复审及运行环境 FOLLOW_UP 历史保留；其他 P4／P5 任务不自动结案。

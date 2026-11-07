# 12: 多容器高级生存操作

**What to build:** 玩家在多个随身容器与背包模块间执行拖拽分配、双击收集、数字键交换和丢弃，结果遵守原有槽位规则。

Blocked by: 11 — 多个容器并行整理。
Status: ready-for-human
Completion: completed
Completed: 2026-10-02
Phase: P3

依据：[本体规格](../spec.md)、[GUI 技术设计](../../../../docs/gui-technical-design.md)。覆盖用户故事 21、22、28～30、36；验证 I2、I3、I5、I7。

- [x] 左右键拖拽分配跨多个可操作模块工作，鼠标持有量、槽位上限和最终服务端结果一致（自动化通过，玩家整体接受本次交付）。
- [x] 双击收集的跨模块范围与顺序在实施前明确；涉及用户行为的未决选择通过提问工具确认并记录。
- [x] 同一真实槽位只处理一次；隐藏基础模块仍可按原菜单合法规则参与，失效随身容器不能参与（自动化与玩家整体接受，未补造逐项演示记录）。
- [x] 数字键交换、丢弃和相关 Shift 操作不绕过来源移动前结束访问的规则。
- [x] 装备限制、禁止放入、合成输出回调和结果槽收集限制保持正确，不能以普通库存改写替代特殊行为。
- [x] 拖拽过程中来源或访问失效时正确结束／拒绝后续操作，保持库存及持有物一致。
- [x] 集成测试验证有上限、部分填满、非法目标与失效会话；真实客户端完成完整生存交互演示并记录快速连续操作结果（玩家最终反馈为“无问题，可标记完成”，作为整体验收记录；未提供逐项操作计数或延迟日志）。

本任务覆盖本体模块之间的高级操作，原方块 GUI 的通用接入在 14 验证、18 完成。

## Comments

### 2026-10-01～02：用户确认最小实施组合

- Issue 11 已以 `Completion: completed` 解除依赖；本轮基线为 `3b799c0f518a1095d12de76452c9a16ad9cafb3d`，仍在 `main`，未开 worktree／推送。
- 用户判断现有操作整体可用，不授权重写物品引擎；通过提问工具确认普通双击每轮先基础背包，再按随身容器打开顺序（内部 `0～26`），保留原版未满堆／满堆两轮、特殊槽位检查与取出回调。Shift＋双击保留原版同一真实库存范围和原 Shift 路线。
- 用户要求先审视全库可维护性并给出计划，再确认采用最小组合：配置入口迁移、本票收集顺序小修与验证、两个连接端点状态 Java 文件转 Kotlin。架构报告在 `/tmp/opencode/architecture-review-20261001-153230.html`；关键契约已同步规格 v0.6，报告不是额外必改清单。
- 两个全局标题默认值从 E 键管理面板移至 NeoForge `Mods → LatticeUI → 配置` 的 CLIENT 栏目，复用原生 CLIENT／SERVER 导航与权限；当前活动模块标题设置仍在 E 面板。现有 TOML 键与默认值不变，无迁移或自绘配置页。
- Java 清理只包括 `ClientTransferLayoutScope`／`TransferLayoutEndpoints`；保留薄 Java Mixin、入口、事件桥接及既有 Java GameTest。宿主协作重构、传输定义双端划分、CI／README／lint 分别留作后续，不阻塞本票。
- 用户再次确认后开始前台子代理实施；沿用布局会话、真实服务端物品交互和现有端点行为测试入口。期间子代理服务器启动等待命令被用户中断，未计为专用服务器验收；已有改动保留，改用有限时的 GameTest 运行。
- 当前候选通过普通双击顺序 RED→GREEN、70/70 GameTest 及主代理 65 个定向 JUnit（0 失败／错误，1 个既有 Windows 权限跳过）。最终全套验证与一次独立双轴复审结果见[本票验证记录](../../../../docs/verification/issue-12-multi-container-advanced-interactions.md)。真实客户端操作尚未提供反馈，暂不记 `Completion: completed`。

### 2026-10-02：代理交付完成，等待真实客户端验收

- 实现候选提交 `6ce0fbd`。一次独立广度复审：Standards 0 发现；Spec 1 个客户端 Kotlin object 注册阻塞（S12-01），已移除配置处理器的 `@JvmStatic`、实际编译及字节码核对，由同一 Spec 审查代理第 1 轮限定核验确认解决，无新阻塞；历史发现保留在验证记录。
- 主代理最终执行 Windows `build runGameTestServer --rerun --offline --no-daemon --console=plain` 成功：166 个 JUnit，0 失败／错误，2 个既有 Windows 权限跳过；70/70 required GameTest 通过。原始日志 `/tmp/opencode/issue12-final-build-2026-10-02.log`。
- 玩家产物 `build/libs/latticeui-1.0.0.jar`；验收步骤见验证记录的“待玩家真实客户端验收”。`Status: ready-for-human` 表示等待玩家验证配置入口、真实手势和连续操作，不代表已结案；没有 `Completion: completed`，不自动解除后续依赖。

### 2026-10-02：玩家整体接受，Issue 12 结案

- 用户最终指示：`/handoff 无问题，可标记完成`。主代理将其记录为对 Issue 12 及已确认最小实施组合的整体接受，标记 `Completion: completed`／`Completed: 2026-10-02`。
- 结案依据为已有最终自动化、独立复审与限定核验，以及本次玩家整体反馈；详细证据和保留发现见[验证记录](../../../../docs/verification/issue-12-multi-container-advanced-interactions.md)。用户未提供逐项操作、快速连续操作计数、网络延迟值或原始多人日志，不据此补造数据或声称额外测试运行。
- 本次只更新结案记录与交接文档，不改生产／测试代码，不重复构建或新增复审。保留 `Status: ready-for-human` 作为最后 triage 分类，完成字段表示已结案，并非仍等待玩家处理。
- 后续任务通过本票完成字段解除依赖，但没有授权自动开工。宿主／传输架构、其余 Java 迁移、CI／README／lint 等非阻塞后续仍未实现，不并入本次结案范围。

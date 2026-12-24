# 跨仓任务队列：首版收尾

## 2026-12-24：模块窗口实机验收中

[模块窗口 01～07](../module-windows/spec.md) 与[实机反馈修复 09](../module-windows/issues/09-window-trim-and-taskbar.md) 已通过两仓完整检查和独立复审。用户确认标题侧边拼接和齐边裁切修复，其他场景见 [08](../module-windows/issues/08-minecraft-acceptance.md)。[本体 22](issues/22-extension-regions-complete-example.md) 仍跟踪首版组合验收。

## 2026-12-18：首版收尾快照

[本体 22：首版四目标共存与交付验收](issues/22-extension-regions-complete-example.md) 的前置已满足。附属 [11](../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/11-protected-regions-and-coexistence.md) 和 [12](../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/12-first-batch-verification-and-guide.md) 已并入本体 22，仅保留合并说明。所有新结果回填主票，实机和双玩家确认前保持开放。

同日用户确认结案：[图集清理](../latticeui-tile-rendering/issues/03-atlas-only-resources.md)、[展示保存](../restore-presentation/issues/01-unify-display-save.md)、[测试精简](../test-suite-cleanup/issues/01-risk-based-cleanup.md)、[面板工作流](../ui-workflow/issues/01-panel-actions-and-structure.md)、[紧凑操作区](../ui-workflow/issues/02-compact-module-actions.md)。下文保留历次排期快照。

## 2026-12-15：结案与依赖快照

- [本体 21](issues/21-extension-inventory-lifecycle.md) 已结案。核对本体 25～28 的 `Completion` 字段，原结案日期分别为 2026-10-15、2026-11-24、2026-11-25、2026-11-28。
- 下表八张任务及附属 08～10 均已完成。[本体 22](issues/22-extension-regions-complete-example.md) 和[附属 11](../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/11-protected-regions-and-coexistence.md) 的前置均已满足；[附属 12](../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/12-first-batch-verification-and-guide.md) 仍依赖附属 11。

## 2026-11-16：原始编排快照

确认日期：2026-11-16。用户批准合并后的五张新票及其阻塞边，仅授权发布本地Markdown，不启动实现、构建、客户端、提交或推送。

本体沿原编号追加26～28，附属沿原编号追加13～14；复用附属05／06／07，不重编号、不复制票据，不修改或关闭父票21／22及已有任务。`ready-for-agent` 是triage，不等于已完成或本次获得实施授权。

## 建议资源顺序（不是额外阻塞边）

| 顺序 | 票据 | 真正Blocked by | 发布时说明 |
| --- | --- | --- | --- |
| 1 | [附属13：JEI显隐与独立书签](../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/13-jei-host-visibility-and-bookmarks.md) | 无 | 设计已确认，未实施 |
| 2 | [本体26：潜影盒标签交互／批量范围](issues/26-carried-container-tabs-and-operation-scopes.md) | 无 | 含必要prefactor，本次GUI完整闭环 |
| 3 | [本体27：组恢复／空间生命周期](issues/27-tab-group-restore-and-collapse.md) | 本体26 | 与26组成内建潜影盒完整标签交付 |
| 4 | [本体28：携带位置提供者](issues/28-carried-location-providers.md) | 无 | 首个原版来源闭环，外部契约随真实案例收敛 |
| 5 | [附属05：Curios真实动态槽](../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/05-curios-dynamic-inventory.md) | 附属01，已完成 | 复用旧票；已有显示／控制不等于真实库存结案 |
| 6 | [附属06：背包真实库存](../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/06-backpack-inventory.md) | 附属05 | 复用旧票 |
| 7 | [附属07：升级管理](../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/07-backpack-upgrade-management.md) | 附属06 | 复用旧票 |
| 8 | [附属14：背包滚动视口／标签联动](../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/14-backpack-scrollable-tabs.md) | 本体27、28及附属07 | 消费来源、标签与真实背包，验证最终动态视口 |

本体28不依赖标签完成，附属05也不等待本体21；上表是降低交叉修改与先交付价值的建议顺序，不能改写为一条串行阻塞链。并行工作仍须用户授权并处理同文件冲突，不因队列显示可执行而自动开代理或实施。

## 发布时的可执行任务

截至本次发布，无完成字段的新票均未实施。新票中附属13、本体26、本体28无票据阻塞；旧附属05的唯一硬前置01已有完成字段，也在可执行前沿。本体27、附属06／07／14按其实际前置完成字段解锁。开始时重新读取票据和完成记录，不把本文静态快照当作永久状态。

## 本轮收口与明确不做

- 左栏纳入附属13：独立可调尺寸书签模块，两布局各一个，包含材料及配方书签、共享原生增删／顺序及原生页入口；不搬历史／设置控件，不加跨模块书签拖入、原生配方浮层预览或transfer。
- 目标未加载不注册／不展示对应模块；旧本地记录仅休眠、不占位，导入忽略缺失模块。已加载但未就绪或桥失败用等待／不可用诊断，不假装缺目标。现有JEI／Curios已有条件注册入口，不为此重复新造一张实现票；新增票分别验证该契约。
- REI／EMI本轮**不成票、不占编号**。仅保留已确认的REI独立平铺目录、EMI受控INDEX范围及安全门槛；模块类型组织等未选择内容仍留待以后设计，不把研究建议当成用户决定。
- 原P5的BD、填充、自动材料源及组合／交付任务继续按原文件和依赖推进；本轮不新增其结案门槛，不因五票发布改写父票21／22的验收或完成状态。
- 当前待办不包含已交付的格数文案、右键面板、紧凑下拉及背包三按钮；它们原有客户端待验边界仍保留。

## 执行共识

各票为跨显示／输入、真实数据或授权、持久化及测试的行为切片；prefactor先在对应票内保持旧行为，再接新功能，不单独铺空Interface。开发期按当前契约原子演进，不加旧格式迁移、转发壳或双份状态机。

实施另行授权。验证按[测试入口](../../../docs/testing.md)及根AGENTS复审协议，Windows Gradle顺序执行、保留失败与skip边界；真实Minecraft验收由用户完成。不得把规划、静态研究或已发布任务说成实现或运行通过。

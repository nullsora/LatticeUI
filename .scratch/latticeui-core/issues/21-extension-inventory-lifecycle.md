# 21: 动态库存、生命周期与通用配方填充

**What to build:** 将真实槽组、来源／生命周期和不依赖 JEI 的配方填充协调能力提炼为公开 Interface，以 Curios、精妙背包和 BD 真实切片验证。材料源与填充目标分离，继续使用唯一 cursor、权威队列与关联回执。

Blocked by: 20 — 公开模块接入与真实显示／命令联动。
Status: ready-for-agent
Phase: P5

依据：[本体规格](../spec.md)、[附属规格](../../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/spec.md)、[ADR 0008](../../../../docs/adr/0008-generic-recipe-fill-and-jei-entry.md)。覆盖故事 51、53～60、63，验证 E2～E4／S1。

## 验收

- [ ] 定义与玩家运行期槽组分离；可变槽数、类型、实际限额和可用性更新，语义地址与请求代次稳定，旧结构请求被拒绝。
- [ ] 原 Menu／Slot 和原生同步表保持，不追加／重排；动态访问独立登记、撤销，真实 handler／Slot 规则和必要副作用不丢失，不以客户端副本作为权威。
- [ ] 两布局完整物品交互、唯一 cursor、原 Shift 路线、拖放／收集去重、特殊结果回调与来源移动前撤权成立；不可用时明确拒绝而非静默只读。
- [ ] 兼容来源支持主栏／快捷栏／Curios 功能槽／副手／胸槽并遵守上游规则；本体潜影盒／末影箱范围不变，不锁来源，不恢复旧 token。
- [ ] Curios 动态功能／外观槽、渲染状态和结构缩减，以及 SB 动态容量／大堆叠／升级管理通过真实契约验证；不根据显示缓存发物品。
- [ ] 本体通用填充不依赖 JEI 或第三方类型；目标与材料源 Adapter 保留真实授权、槽规则、配方形状、数量、回调和余物处理。
- [ ] 正式目标本体 2×2 与 BD 独立 3×3，分别通过单份／最大填充、替代材料、组件、旧预览／重复／失效请求和部分状态测试；原生“＋”不被覆盖。
- [ ] 额外来源仅有效展开的潜影盒／末影箱／SB 普通库存，按原池优先、额外打开顺序取材；不使用装备／升级／ghost／结果槽或其他 BD 网络，物理来源不重复计量。
- [ ] 显式填充和持续补料共享合法取材能力但保留目标差别，不把填格当拿结果，不给 2×2 新增持续补料。
- [ ] 执行经过现有权威序列和完整状态／关联回执；模拟无副作用，原生配方路径并发／外部变更不导致旧回执覆盖新库存。
- [ ] 原生配方页往返仍有真实有效宿主／目标，或按契约重新授权；父 Screen 引用和后台 new Menu 不能证明权限。
- [ ] 新增一个真实验证用目标 Adapter，在不修改本体 Interface 前提下通过集成契约；验证 fixture 不进入发布 jar，不据此扩大正式目标名单。
- [ ] 关闭、死亡、断线、能力变更、结构重建与玩家隔离通过真实服务端测试；GUI、手势和双客户端由用户完成相应走查。

## 联动任务与依赖

配套：[05 Curios 库存](../../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/05-curios-dynamic-inventory.md)、[06 背包库存](../../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/06-backpack-inventory.md)、[07 升级管理](../../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/07-backpack-upgrade-management.md)、[08 网络存储](../../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/08-bd-network-storage.md)、[09 填充目标](../../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/09-recipe-targets-and-jei-action.md)、[10 自动材料源](../../../../latticeui-compat-1.21.1/.scratch/latticeui-compat/issues/10-automatic-material-sources.md)。

共同开发 21 候选接口；附属不以 21 结案为启动条件，21 以本票约定真实证据结案，不在 22 才补验。Interface 参数由真实案例收敛，不为了示例新增私有旁路或巨型通用框架。

## Comments

### 2026-10-21：P5 同步开发重规划

扩充原库存／生命周期票，纳入用户确认的通用填充与自动材料源 B；没有执行实现或验证。

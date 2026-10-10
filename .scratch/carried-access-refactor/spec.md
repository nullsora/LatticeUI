# 随身容器访问：独立动态槽与统一托管交互

Status: ready-for-agent
Version: 0.1
Baseline: 5b77b31dc1350e918a8f68c0afec5cf65fb3cc93

## 授权与范围

用户于 2026-10-09 要求使用 implement skill、基于子代理开始落实已交付的完整重构方案。按推荐路线实施：受管理阶段统一权威 Intent／关联回执，普通未受管理背包保持原生预测。来源权限、原生库存规则、恢复语义与双布局隔离不改变。

完整设计依据：`/tmp/opencode/latticeui-refactoring-plan-20261009-143111.md`。本文件记录可在仓库内持久使用的实现规格，临时报告不作为唯一规格来源。现有未跟踪 `docs/research/` 属用户材料，禁止纳入本任务提交。

不扩大到公共恢复、未知自绘兼容、对外 UI 模块注册框架或发布兼容迁移。最终 Minecraft 客户端验收由用户完成。

## 库存与权限契约

- 保留真实原 Menu、原 Slot 对象／编号／坐标和唯一 `menu.carried`；原生槽表及原生 remote table 不添加随身槽。原版背包基础 46 槽保留。
- bank／backing／Slot 稀疏按需建立；Open 预留来源与 token、不物化访问库存、不创建 Slot，Ready 核验后建立 27 个真实 Slot。最多 36 个直接来源，末影单实例。
- 逻辑地址为 `nativeSlotCount + bankId * 27 + local`，不代表原槽表下标。关闭释放本组，其他组引用与地址稳定；复用使用新 token、新 Slot。
- bank 撤权阻断新请求；已进入原生操作作用域的 finishing backing 安全收尾后释放。释放之前不可复用 bankId。
- 原槽点击虚派发原 `clicked`，原 Shift 走原 `quickMoveStack`；随身 Shift 回真实玩家主物品栏／快捷栏。收集候选保持顺序、原规则及真实 alias 去重。
- 来源移动、替换、数量变化先撤权；未知 clicked 权限覆写的混合批量操作继续安全拒绝，禁止私有扫描绕权限。

## 会话与同步

- Menu 对象与一次托管 epoch 分离；首次访问开始新代次，最后一个 bank 关闭仍维持本轮门禁，GUI 原生关闭结束代次。
- InventoryMenu 可重用：下一次托管访问获得新 epoch／sequence；玩家退休状态不与本轮托管结束共用。
- 受管理背包与公共层使用同一版本化 Intent、输入 FIFO 和权威回执，不执行客户端库存预测；未受管理背包仍原生交互。
- 协议双端同批升级；旧 token／epoch／sequence／Close／Snapshot 不得影响新绑定。实际当前 Menu、玩家、原槽形状、revision／nativeStateId 与完整 Ready token 集均校验。
- 观察／revision 更新不得递归发送。Ready、Close、Intent、tick 共用安全提交路径；一次正常本体提交仅一次原生完整校正和一个关联独立回执。保留机器自身必要广播。
- 独立回执包含活动 banks、真实玩家 41 格库存、owner 与 cursor；旧回执不倒灌较新原生库存，但匹配的在途请求仍结算 FIFO。

## 客户端与恢复

- pending、grant／镜像、closing 与环境失效由一个客户端 module 持有；宿主提供本地展示 adapter，不双向重置授权。
- 激活依序准备可见位置、提交展示／镜像、最终重验、发送一次 Ready；失败统一回退。库存关联回执到达前仍阻断操作。
- Owner 固定实际 Screen／Menu／玩家／世界／连接与本地 generation；旧宿主不能清理新宿主。
- 两宿主不合并为共同 Screen；独立槽须接通绘制、hover、tooltip、键盘、拖拽、Shift 双击、snapback 与界面外判断。
- 玩家级恢复意图独立持有，遵守 ADR 0005；恢复建立新授权、读取最新服务端库存，公共访问不新建背包恢复意图。布局、位置池与恢复展示分离。

## 测试与清理

沿用已交付方案、用户批准实施的 seam：生产处理器／真实 Menu、客户端授权与输入 FIFO、原生同步出口。测试不复制库存算法、不以内部私有状态构造假成功。

- 删恒真 bank 尾段断言，观察 external Slot／独立 Snapshot；公共正例走实际 Intent 处理入口，保留旧路径拒绝。
- 合并 Screen 字符串重复执行，收窄替代 callback 与服务端 mirror 的验证声明；真实客户端范围明确保留未验收。
- 玩家 fixture 集中资源清理；异常也清理，重连／clone 的同 UUID 实例不能互相误删；不添加生产全局 test reset。
- 固定 1018 槽断言与生产动态实现同时替换，保留 36 来源、地址复用／隔离、物品守恒和原生副作用。
- 删除三份确认死源码与两条无消费者语言键；保留有效配方书、来源与原生生命周期 adapter。固定池 creative 修补仅在实际不再需要时删除。

## 验收

- Windows 编译、定向 JUnit 与真实 GameTest 定期执行；最终完整 JUnit、build 和 required GameTest，记录退出码、跳过与关服状态。
- 未扩展 native 表；pending 无 Slot，Ready 每组 27，关闭释放且其他组稳定。
- 背包重用、新代次、旧消息、来源失效、唯一 cursor、原生 Slot 副作用、玩家隔离及恢复均通过。
- 独立一次广度复审，保留 BLOCKER／FOLLOW_UP／REJECTED 历史；同代理最多两轮定向核验。
- 更新当前技术设计、必要 ADR 与验证记录；提交仅本任务改动到当前分支，不推送。
- 客户端手感、配方书／缩放／实际快速输入与网络等待由用户验收，不冒称自动化覆盖。

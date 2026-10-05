# Issue 15：标准容器上的独立公共布局

日期：2026-10-05。当前为代码候选，完整自动化通过，待独立复审和玩家客户端验收；未结案。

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

尚未达到候选状态；未开始广度复审。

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

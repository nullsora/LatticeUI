# Tile rendering Issue 01：变体槽位几何——验证记录

任务：[01 统一装备与合成变体的槽位格位](../../.scratch/latticeui-tile-rendering/issues/01-variant-slot-geometry.md)；规格：[背包 UI 模块材质拼接](../../.scratch/latticeui-tile-rendering/spec.md)。本票只收束现有格位的单位，**不接入材质**；真实客户端验收由玩家进行。

## 代码与自动化

- `ModuleVariant.slotOffsets` 统一记录模块局部 GUI 逻辑像素偏移，装备三个变体为 0／18／36／54 的 18 像素间距，合成结果分别为横向 `(54, 9)`、纵向 `(9, 54)`。装备真实菜单槽仍为 5–8，合成结果为 0、输入为 1–4；合成箭头由相同的结果和输入格位推得，间隔不增加命中区域。
- 类型定义核对预期真实槽数，变体构造拒绝错误数量、负坐标及超出占位的完整 18×18 格位。`InventorySlotDisplay` 与 `LatticeModuleRenderer` 仍共用 `InventorySlotGeometry`；没有修改 `Slot`、变体稳定 ID、占位尺寸、布局文件格式或菜单语义。
- 前台开发代理依次运行针对性 `LayoutSessionTest` 红绿循环、`compileKotlin compileTestKotlin` 加 `InventorySlotDisplayTest`／`LayoutSessionTest`／`LayoutPersistenceTest`／`LayoutTransferTest`，以及完整 `test`，均最终通过。主代理复跑 `winpwsh -NoProfile -Command './gradlew.bat build --offline --no-daemon --console=plain'` 成功；JUnit XML 总计 **104 项、失败 0、错误 0、跳过 2**（既有 Windows 符号链接权限用例，不算通过）。本票未修改服务端菜单行为，也未复跑 `runGameTestServer`；现有 GameTest 记录不能证明这次客户端视觉与输入表现。

## 一次独立广度复审

以 `b6e6989` 为固定基线，审查提交 `537e2cf`（Standards／Spec 两轴）。主代理逐项裁定如下；没有 `BLOCKER`，无需修复轮次或定向复审。

| 编号／轴 | 裁定 | 发现与处理 |
| --- | --- | --- |
| S01／Standards | FOLLOW_UP | 类型的 `nativeSlotCount` 与每个变体的 `expectedSlotCount` 有重复声明；两层约束仍能在当前定义时拒绝不符数量，现有菜单槽位行为测试锁定实际 4／5 格。不是本票阻塞，今后增添类型时再考虑简化。文档规范未见明确违例。 |
| H01／Spec | FOLLOW_UP（人工验收） | 自动化测试覆盖显示映射和箭头间隔，但不能证明新代码在玩家客户端实际呈现／点击位置；Issue 08 的历史客户端反馈也不能代替本次确认。待玩家按下列要点核对；不是代码缺陷。 |

## 玩家客户端待验收

请玩家自行打开生存背包，不由代理自动控制 Minecraft 或截图代验。建议在测试存档中依次将装备切到竖排、横排、方阵，将合成切到横向、纵向；每次确认四个装备图标或四个输入格与结果格的底纹、高亮、提示和点击位置一致，旧位置不响应，横／纵箭头间隔不会误触结果。再改变 GUI 缩放／窗口尺寸（若得到奇数逻辑视口，重点看半像素对齐），保存并重开，导出、导入一次布局，确认变体标识、尺寸和命中仍正确。无需为此票检查尚未接入的三张新材质。

候选交付时，玩家反馈前任务保持 `ready-for-human` 且不记 `Completion: completed`；当时 Issue 02 仍依赖本票。反馈时记录实测现象与环境，不用单测结果冒充真实客户端验收。

## 2026-09-29：玩家反馈与结案

玩家反馈“验收无误，可以标记完成”，据此接受本票的客户端总体验收，H01 已收到人工反馈。没有各变体、缩放或导入导出的逐项实测环境和结果，不声称这些步骤分别有独立记录。结合上述自动化结果及无 `BLOCKER` 的复审，任务标记 `Completion: completed`；S01 继续作为非阻塞 `FOLLOW_UP`。Issue 02 的依赖解除，但本票没有接入材质或替 Issue 02 完成其验收。

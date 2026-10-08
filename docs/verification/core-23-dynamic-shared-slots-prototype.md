# Core 23：动态独立 Slot 的真实菜单原型

日期：2026-10-07。起点 `db94ada`，原型分支 `prototype/shared-overlay-dynamic-slots`。

后续更新：用户继续授权的生产通用接入由 [Issue 24](issue-24-generic-shared-overlay.md) 记录。下文最终 main／jar 状态是 Core 23 结束时的历史，不是 Issue 24 交付后的当前状态；原型权限反例与 `NO_GO` 裁定保留。

2026-10-08 用户明确批准本票按“原型已得出结论”结案，完成字段及 Answer 见[Core 23](../../.scratch/latticeui-core/issues/23-dynamic-shared-slots-prototype.md)。研究完成不代表下文正面 guard 探针转绿或 `NO_GO` 路径获准推广。

## 当前结论

**基础动态登记成立；当前跨机器批量交互路径为 `NO_GO`，不能接入生产公共 GUI。**

本结论只否定本次“bank 直接进入宿主私有点击算法并扫描原槽”的实现，不证明通用公共叠加层不可能，也不证明所有模组机器都需要逐台注册。

目标仍是标准机器默认接入的公共叠加层。本轮按用户接受的推荐先验证库存核心，未修改现有公共 GUI、背包布局、生产协议 8 或恢复意图。原型代码仅由测试显式建立会话；没有自动为玩家创建会话。

## 实验与证据

测试使用真实 `ServerPlayer`、`AbstractContainerMenu`、`Slot`、`SlotItemHandler`、原 `doClick` 和菜单 cursor，不模拟 Minecraft 库存算法。GameTest 的原型 `Open/Ready/interact` 是本轮会话接口，不是已经接入的网络 payload／客户端协议。

### 正面切片

- 未注册机器菜单只有三个原槽，玩家来源槽不在机器槽表里；不假设表尾 36 格。
- Open 时没有建立 bank Slot；Ready 后创建 27 个真实独立 Slot，不追加、暂换或重排 `menu.slots`。
- 七个钻石按真实路径经过机器、潜影盒、`SlotItemHandler`、原菜单唯一 cursor 和机器自定义 Shift；原 Slot 身份／编号／坐标保留，`onTake` 回调观察到原槽表且可正常广播。
- 原生全量同步只看到原三个槽，没有附加 bank 编号；当前测试没有单独证明变化包确实发生。该证据**不等于独立 bank 快照／组合回执已实现**。变化包断言的缺口保留为 R23-01。
- 关闭原型后，普通机器点击仍运行原路径。
- `/tmp/opencode/core23-slice1-red-2026-10-07.log` 实际在“Open 接受未注册机器”失败，退出 1；`core23-slice1-green-2026-10-07.log` 1/1 通过、正常关服、退出 0。

### 必须保留的负面切片

夹具 `PrototypeLockedMachine` 在实际 `clicked` 覆写中拒绝全部操作，Slot 的取出／收集条件仍为允许。普通原生点击以及原型中的原槽点击都经过这一拒绝入口；bank 点击未把虚编号传给机器。

但是从 bank 发起 `PICKUP_ALL` 时，原型直接调用宿主的私有 `doClick`。算法扫描原机器槽，**没有调用实际 `clicked` guard**：机器中 5 个钻石被取空、cursor 从 1 变为 6、真实 `onTake` 执行，guard 调用次数不增加。

- `core23-slice2-guard-red-2026-10-07.log` 保留初始 guard 失败。
- **required 正面验收探针仍 RED**：`core23-slice2-unmet-acceptance-red-2026-10-07.log`，1/1 失败、退出 1，实际观测 `machineCount=0, cursorCount=6, takes=1, denials=2`。
- `core23-final-prototype-2026-10-07.log` 的 2/2、退出 0，仅代表“一个正面基础实验＋一个断言反例确实发生的诊断实验”正常执行。**不能算 guard 已修复、完整交互通过或生产验收成功。**
- `core23-targeted-unit-2026-10-07.log` 编译及既有客户端状态单类 13/13 通过，不是新客户端实现证据。

## 可复现命令

Windows 前台运行，不操作 Minecraft 客户端。**两个原型命令须在 `prototype/shared-overlay-dynamic-slots` 分支运行**；main 只保留验证结论，不包含原型脚本或实验代码。两个 init script 随原型分支保存，仅改变当前命令启用的 GameTest namespace，不改默认 Gradle 运行配置。

基础实验＋负面诊断（应正常退出 0）：

```sh
winpwsh -NoProfile -Command './gradlew.bat runGameTestServer -I scripts/prototype/core23-diagnostic.gradle --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

required guard 验收探针（当前应失败、退出 1，不能标成成功）：

```sh
winpwsh -NoProfile -Command './gradlew.bat runGameTestServer -I scripts/prototype/core23-guard-probe.gradle --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

原实现回归（默认 `latticeui` namespace；不包含上述原型探针）：

```sh
winpwsh -NoProfile -Command './gradlew.bat test --rerun build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

不能将默认 namespace 通过说成排除在该 namespace 外的 guard 探针通过。关服保存超时也不能计完整运行成功。

## 尚未证明

- bank 的 Shift／SWAP／THROW、跨区拖拽与单候选递归、原槽／bank 的完整收集序列及真实库存别名去重。
- 36 来源容量、多个容器／末影箱及两玩家隔离。
- 宿主 epoch／拓扑修订、重复／迟到意图、bank 复用和独立快照 codec。
- 来源移动／数量改变／外部写入前撤权、合法写回与替换互斥、死亡／断线／换菜单及异常重入的完整生命周期。
- 客户端预测、网络延迟、绘制、命中、焦点及公共 GUI 自动接入。

原型只检查当前来源引用和数量以避免写入另一件来源；不是上述安全生命周期的替代。没有配置开关／创造权限等生产授权完整性声明。

## 发现清单与主代理裁定

| ID | 发现 | 裁定 | 状态 |
| --- | --- | --- | --- |
| P23-01／实现实验 | bank 私有算法扫描原槽绕过只在 `clicked` 表达的机器操作 guard。真实 GameTest 已复现未经许可取物。 | `BLOCKER`，接受；阻塞当前实现推广到生产，不以诊断 GREEN 取消。保留原型反例，不强行猜测机器权限或静默禁高级交互。 | 未解决；当前路径 `NO_GO`。 |
| R23-01／独立复审 | 基础测试先 full 刷新 remote 基线，再调用 changes；`deltaIds.allMatch` 可能在空集合通过，不能证明变化包实际发生。 | `FOLLOW_UP`，接受。全量同步和原槽身份仍有真实证据，不推翻基础纵切或反例；已收窄本报告措辞，不把空集合断言当 delta 验证通过。 | 变化包非空及范围验证未完成；历史发现保留。 |

## 独立复审及主代理复现

- 候选 `2501a73`，独立 reviewer `ses_eeac8d1c0ffeZlpaaCx93acuBD` 限定 `db94ada→2501a73` 完成一次广度复审。确认基础有限成立，guard 反例真实，原型无 scope 时未发现原路径回归，允许仅在原型分支捕获；不允许生产推广。新增 0 `BLOCKER`、1 `FOLLOW_UP`（R23-01），最严重未解仍为 P23-01。主代理接受结论；未增加审查代理或重扫 Issue 15。
- 主代理用随分支保存的脚本独立复现：`/tmp/opencode/core23-main-diagnostic-2026-10-07.log`，2/2、正常关服、退出 0，`BUILD SUCCESSFUL in 24s`；仍是一个基础实验＋一个负面诊断。
- 主代理独立 required probe：`core23-main-guard-red-2026-10-07.log`，1/1 失败，退出 **1**，`BUILD FAILED in 23s`，同一观测 `machineCount=0, cursorCount=6, takes=1, denials=2`。不是构建环境错误，不以排除 namespace 隐藏这项失败。
- 带原型桥接但未建立原型会话时的完整既有实现回归：`core23-main-baseline-regression-2026-10-07.log`，退出 **0**，`BUILD SUCCESSFUL in 33s`，默认 namespace **141/141 required GameTest** 正常关服。普通 JUnit 实际强制执行，15 份 XML：**202 项、199 通过、0 失败／错误、3 既有 Windows 符号链接权限跳过**，时间 `2026-10-07T07:23:44.365Z`～`07:23:48.263Z`。
- 本轮没有修复 P23-01，不消除该阻塞、不开启生产 GUI、不发布原型 jar，也不填产品完成字段。允许捕获的成果是“真实基础证据＋可复现反例＋当前实现 NO_GO 的设计结论”。后续必须调整混合操作的宿主权限衔接，而不是把此原型直接扩大到所有机器。

## 最终工作目录与验收包

- 原型代码、两个 namespace 探针、复现脚本与复审记录保存在分支 `prototype/shared-overlay-dynamic-slots`，提交 `2501a73`／`2006ef3`，未推送。工作目录已返回 `main`；只带回本报告和 Core 23 任务记录，`src`／`build.gradle` 相对 `db94ada` 无差异，没有合并原型或删除实验历史。
- 返回 `main` 后再次实际强制执行 JUnit 与默认 GameTest，日志 `/tmp/opencode/core23-main-restored-regression-2026-10-07.log`：**退出 0、`BUILD SUCCESSFUL in 29s`、141/141 GameTest**，正常关服。JUnit **202 项、199 通过、0 失败／错误、3 既有 Windows 符号链接权限跳过**，15 份 XML 的时间 `2026-10-07T07:34:22.265Z`～`07:34:26.116Z`。
- 重建的 `build/libs/latticeui-1.0.0.jar` 仍是 Issue 15 现有实现：**875306 字节、229 个 class**，没有 Prototype 类或 Mixin 注册，全部编译 class 与 jar 一致；SHA-256 `6dd04bc6272465fe667fcaf6b1530f931820531749e68c45576f77c50177ff9c`，与此前 Issue 15 验收包完全相同。此包不包含通用机器接入。
- JEI 调研文件保留为未提交用户工作，内容未变。Issue 15 继续等待用户真实 Minecraft 验收，不因本轮自动化回归提前结案。

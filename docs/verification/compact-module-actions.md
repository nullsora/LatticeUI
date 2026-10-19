# 紧凑目标动作：验证记录

日期：2026-10-19。状态：实现、独立复审和最终干净完整回归完成，交用户实机验收。基线 `7bf0db685d01ef89bc6a485682c0dfdb414cad31`，规格：[后续任务 02](../../.scratch/ui-workflow/issues/02-compact-module-actions.md)。提交当前分支，不推送；不将自动化通过当作用户已确认完成。

用户要求随身容器只留结束访问，普通模块隐藏／移除并排。沿既有真实 Panel／session／store seam 改既有用例，不新增测试框架或库存授权 seam；原任务 01 的验证与提交不改写。

## RED/GREEN

Windows pwsh＋`Local\LatticeUI-Gradle` mutex；独立日志 `D:/Temp/latticeui-compact-actions-*.log`，失败和 skip 单列。

- `01-carried-red`：真实 ManagementPanelTest 14 项中 1 条失败，随身面板仍出现移除；保存 XML／日志后才实施。
- `02-carried-green`：能力列表仅 END_ACCESS，直接随身 REMOVE 在共同执行入口拒绝，14/14。测试验证两布局、两种随身容器、兄弟实例不动及位置保留。
- `03-row-red`：真实 HostInPlaceEditingTest 23 项中 1 条失败，普通隐藏／移除的 Y 坐标不同。旧随身移除的文件失败排列按新需求退役，保留结束访问的两布局／类型、锁失败、反馈、旧回调不复活及退出重试。
- `04-row-green`：共用动作行参与高度／滚动计算，按钮并排并分配整数余数宽度，现有指针／保存路径未重写。5 类相关 **77/77 JUnit、0 skip**，生产 Kotlin／Java、Test Kotlin 与 GameTest Kotlin 编译通过。此后只整理测试循环括号／缩进，不改变执行集合。

两次 RED 都是已编译并实际执行后的行为失败，不是编译／fixture 错误。每轮 XML／日志在 `/tmp/opencode/latticeui-compact-actions/{01-carried-red,02-carried-green,03-row-red,04-row-green}/`；没有新增测试方法或测试 framework，未修改服务端／格式／协议。

## 复审与完整回归

实现候选快照 `04f3358f339b31fc2b7ab70bb11f4bb99a811ecd` 完整包含新增任务／结果文档，与固定基线的非空三点 diff `git diff 7bf0db685d01ef89bc6a485682c0dfdb414cad31...HEAD --` 经主代理核对。快照仅供不可变审查，没有提前提交到 main；另存于已 verify 的 `/tmp/opencode/latticeui-compact-actions/review-snapshot.bundle`。

### Standards

原独立代理 `ses_eabfc1c66ffeN2kV4SMpLMdMhT` 对本任务作一次新的广度复审：文档硬规则 **0**，判断性 smell **0**。动作能力与执行 guard 一致，单行动作高度／滚动及按钮余数分配集中，不删仍有生命周期用途的底层能力。

### Spec

原独立代理 `ses_eabfc1a6bffe80u317zfkMLD1H` 并行核对本任务：BLOCKER 候选 **0**，FOLLOW_UP **0**。随身仅 END_ACCESS、直接 REMOVE 拒绝、结束固定记位置；普通按钮同一行，空动作不占行、单结束占整行，保存回滚和失效目标保护保留。未发现 scope creep。

两轴为本后续任务的一次广度，不重审任务 01，不合并／重排发现。主代理接受，无待修发现，不追加核验；审查代理未运行测试或游戏，绿色反馈不计作代理自身执行。

### 最终完整入口

复审后主代理在 Windows mutex 下实际执行一次：

```powershell
./gradlew.bat clean fullCheck --offline --no-build-cache --no-daemon --console=plain
```

退出 **0**，2m24s，configuration cache reused。clean 后 Java／Kotlin 编译及 JUnit／GameTest 均实际运行；JUnit Java 为 NO-SOURCE，不冒称执行不存在的测试。

- JUnit **318 项：314 通过／4 个既有 Windows symlink 权限 skip／0 失败错误**，24 份 XML。skip 仍为布局路径／祖先两项、导入一项、保护侧车／锁一项，不计通过。
- **127/127 required GameTest**（9.087s），required／optional 失败均 0。
- 发布 jar 隔离守卫通过；主代理另查与实际 test／gameTest 编译 class 交集为空，无 gametest／JUnit 类。
- 最后 `src`／构建配置与已审查快照一致，完整回归后只更新结果／状态文档；没有新增测试方法、源码结构移动、wire／存档格式变更，协议仍为 **15**。

产物 `build/libs/latticeui-1.0.0.jar`：**901,935 字节**，298 class，SHA-256 **`751b6a81a153a48b101e040334f8ebcc3d9b7abc553b1556015152da35c30ce9`**。原始日志、XML、GameTest 日志、jar 副本及源码指纹在 `/tmp/opencode/latticeui-compact-actions/final-20261019-210134/summary.json`。

主代理接受代码／自动化候选，任务 ready-for-human。用户实机走查：两布局分别选潜影盒／末影箱只见结束访问；普通模块隐藏／移除同行且可点，小视口仍可滚到动作行；控制模块与保护属性不变。未操作 Minecraft 或截图代验，不将本任务当作 G-01／17／P5 完成。

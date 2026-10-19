# 面板工作流与客户端结构整理：验证记录

日期：2026-10-19。状态：实现、结构整理、一次独立双轴复审及最终干净完整回归完成；代码候选交用户实机验收，不等于用户已确认完成。规格：[验收契约 UI-1～UI-8](../../.scratch/ui-workflow/spec.md)。用户授权提交当前分支，不推送。

## 授权与固定基线

用户在只读调查后授权 `$implement`，要求结构整理先于最后完整回归与复审。基线 `70b80d18960c5a78691425a4a7e557523a207063`；先前完整证据在 `/tmp/opencode/latticeui-presentation/final-20261018-190113/`，312 JUnit（308 pass／4 权限 skip）及 124 required GameTest 是**继承基线记录，不冒充本轮新执行**。

## RED/GREEN 与定点整合

Windows Gradle 通过 pwsh，使用 `Local\LatticeUI-Gradle` mutex，日志独立命名为 `D:/Temp/latticeui-ui-workflow-*.log`；保留行为失败、编译／fixture 失败及实际 GREEN。Minecraft 当前启动器只有 namespace 过滤，服务端 RED/GREEN 使用既有 GameTest 集合，不新造注册过滤框架；最终统一完整入口只在候选源码结构完成后执行。

### UI-2 原生界面外空操作

实现代理 `ses_eac319366ffep3hI8hsevChsPH`，仅改服务端 `click` 的 `-999` 合法动作集合以及既有 `OriginalGuiCoexistenceGameTests`。没有静音客户端错误或绕开库存回执；仍经过真实原生点击和所有资格／顺序检查。

实际命令 `./gradlew.bat runGameTestServer --rerun`（Windows mutex 串行）：

| 日志 | 实际反馈 |
| --- | --- |
| `outside-01-red` | 125 项，新 tracer 唯一失败：空手界面外 THROW 返回 status=4，而不是成功关联回执。 |
| `outside-02-green` | 最小校验修改后 125/125 required。 |
| `outside-03-fifo` | 126/126，扩展真实两宿主、左右键、关联 FIFO、持物外丢／拖分配和空 bank 托管阶段。 |
| `outside-04-guards` | 127/127（8.390s），补未知负槽号／非法按钮、错误 host／epoch／token／stock／sequence、直接调用和重入拒绝；构建退出 0。 |

原始 Gradle 与逐轮服务端日志已存 `/tmp/opencode/latticeui-ui-workflow/latticeui-ui-workflow-outside-{01-red,02-green,03-fifo,04-guards}{,-latest}.log`。这些是服务端集合，不冒称真实鼠标／网络运行，也不是最后整套 JUnit＋GameTest 完整回归。

### UI-1／UI-3～UI-7 面板与动作

实现代理 `ses_eac312251ffeA2qP5iXEZK5k69`，按既有 UI／真实 session／store seam 逐切片运行：

| 日志 | 反馈与裁定 |
| --- | --- |
| `panels-01-red` → `02-green` | 模式切换保留普通管理驻留／显隐的行为 RED／GREEN，定点 14 项最终通过。 |
| `panels-03-red` → `04-green` | USE 的实际可见文件选择／确认，经生产 persistence＋store 导入；包含锁失败和另一布局隔离。 |
| `panels-05-red` | 网格夹具坐标失败，**不是行为 RED**。 |
| `panels-06-red` → `07-green` | 模块占位贴边的实际面板几何 RED／GREEN，保护间距保持。 |
| `panels-08-red` → `10-green` | 普通隐藏／移除、真实锁失败回滚与显式重试；`09-green` 名称不代表成功，实际因 Mojang 下载配置失败，改离线后才 GREEN。 |
| `panels-11-red` → `12-green` | 恢复清单、USE 禁止恢复、锁失败／无空间保持及真实落盘。 |
| `panels-13-red` → `14-green` | 两布局共用随身就地动作、兄弟实例和位置池隔离。 |
| `panels-15-regression` | 两 Kotlin compilation 成功；相关 100 项 92 pass／7 fail／1 skip。7 个旧页面／settings 入口契约失败，**不是全绿**。 |
| `panels-16-regression`／`17-transfer` | 修正旧测试后再运行；生产 Panel＋store 覆盖第二页选择／滚动、切模式取消确认、已收起和安全拒绝，不发生误导入。 |
| `panels-18-actions-fixture` | 测试夹具失败，**不是行为 RED**。 |
| `panels-19-actions-red` → `20-actions-green` | 随身结束／移除后写盘失败反馈缺口的真实 RED／GREEN；撤权与目标退场不可回滚，旧 activation rollback／capture 不复活展示，退出仍可重试保存。 |
| `panels-21-related-regression` | 旧 ControlModuleVariants 列表 settings 入口失败，保留原始反馈后迁移到真实控制占位点击。 |
| `panels-22-related-green` | 11 类 **168 项，165 pass／3 个既有 Windows symlink 权限 skip／0 fail**；Test／GameTest Kotlin 编译成功。此结果早于最后纯目录移动，不冒充最终完整入口。 |

原始 01～22 日志位于 `/tmp/opencode/latticeui-ui-workflow/panels-logs/`；16～22 每轮实际 XML 和日志另存同根目录 `panels-*`。旧测试不是删掉：六处主列表 settings／分页适配为实际模块点击、ADD 滚动及真正隐藏实例，保留属性冲突、目标身份、旧控件失效、释放屏障；保护退出改为保留面板，控制四变体／落盘验证保留并断言不可隐藏／移除。

主代理检查实现后删除已无生产返回方的 `LayoutTransferFailure.EDIT_REQUIRED` 及其死消息分支，整理一处缩进；将由结构移动后的编译和相关回归一起验证，不把此收尾冒充新增行为 RED。

## 职责与路径迁移

用户要求的结构整理已完成，发生在最后完整回归与独立复审之前。执行代理 `ses_eac0a375fffe1MAqdUUSKAGxJG`。旧路径均为对应源码集的 `com/nullsora/latticeui/client/<文件>`，主要迁移如下（文件名省略扩展名）：

| 新 package／目录 | 从平铺 client 移入的生产文件 |
| --- | --- |
| `client.host` | LatticeInventoryScreen、SharedOverlayHost、SharedOverlayHostRouting、InventoryEditWarning、UiPerformanceMeasurement；Java CarriedScreenAccess、SharedOverlayTooltipAccess |
| `client.carried` | CarriedContainerClientState、ClientCarriedSession、CarriedInteractionSession、CarriedContainerKeyMappings |
| `client.editing` | LayoutUiSession、LayoutEditPersistence、ManagementPanel、ManagementSurface、ManagementListContent、ManagementAddContent、ManagementTransferContent、ScreenProtectionContent、InPlacePanel、InPlacePlacement、InPlaceDropdown、NumericEditBox |
| `client.rendering` | InventorySlotDisplay、InventorySlotGeometry、ControlModuleGeometry、ModuleDrawingPlan、LatticeModuleRenderer、UiLayers、ClientText |

生产 **30 个文件移动**（28 Kotlin＋2 Java），client 根保留环境／连接范围、配置与 Java 事件接入；Mixin 固定包未移动。两个 server packet 的 import、Java events／Mixin 引用、GameTest FIFO helper、必要原生契约的类 owner 字符串同步更新，不创建兼容转发壳，不新增 Gradle 产品 module／依赖。

测试 **14 个文件移动**：host 2、carried 2、editing 5、rendering 5；TransferLayoutEndpointsTest 仍在 client 根。support 三文件路径不变，但 package 对齐 `client.support`；nativecontract 两文件仍独立，只更新真实新类路径／必要 imports，不削减断言。

主代理在移动前固定包含未跟踪文件的不可变源码快照 `71971116b603d21edf4fbea22c7e23c0831aedfb`（不是 main 上提前提交的实现）。移动代理严格归一化：只去 package／import／空行，反向替换已列出的精确 FQN 和必要动态 ASM 路径；**116/116 源文件一致，生产 76/76**，其他函数体／可见性／注释／断言保留，额外／缺失文件、旧移动路径与旧 FQN 命中均为 0。主代理独立复算生产 76/76 一致。逐文件映射／摘要在 `/tmp/opencode/latticeui-ui-workflow/relocation-{moves,map,normalization}.json`。资源、Gradle 配置、Mixin 注册未因纯移动改变。

实际迁移后编译：`compileTestKotlin`、`compileJava`、`compileGameTestKotlin`、`compileGameTestJava` 四项均重跑通过（`structure-01-compile`）；迁移后定点 **19 类 235 项，232 pass／3 既有 symlink skip／0 fail/error**（`structure-02-tests`）。XML／摘要在 `/tmp/opencode/latticeui-ui-workflow/structure-02-test-results/`、`structure-02-test-summary.json`，原始 Windows 日志已归档。

纯移动证明完成后，主代理单独删除已经无任何 caller 的旧列表 `LayoutUiSession.openModule` 入口及 `navigate` 旧选目标参数（旧 settings 已退休，不留死 interface）；这项收尾**不计入上述纯移动等价声明**。随后实际运行：

```powershell
./gradlew.bat compileJava compileGameTestKotlin compileGameTestJava test --tests '*ManagementPanelTest' --tests '*InPlaceEditingTest' --tests '*ScreenProtectionManagementTest' --tests '*Native*ContractTest' --rerun --offline --no-daemon --console=plain
```

`integrate-01-post-structure` 退出 0（33s），**82/82 JUnit、0 skip**，生产 Kotlin／Java、Test／GameTest Kotlin 实际编译，GameTest Java 为 UP-TO-DATE。原始 XML 与日志位于 `/tmp/opencode/latticeui-ui-workflow/integrate-01-post-structure/`。这也验证了主代理先前删除死 EDIT_REQUIRED 分支的收尾。静态当前 318 JUnit／127 GameTest，静态数不是最终通过数。

目录移动的收益是可定位性，不冒称其本身增加 depth；共同 UI 动作／模式状态与真实 host／授权／文件事务的职责继续各自集中。当前导航见[源码结构](../code-structure.md)。

## 一次独立复审与裁定

结构迁移及收尾完成后才安排本次**一次并行双轴广度复审**。固定基线 `70b80d18960c5a78691425a4a7e557523a207063`，包含所有新增文件的不可变候选快照 `24420aa5dfb443eb3fa944049c0e755d595c0138`；其父为功能／移动前快照 `71971116b603d21edf4fbea22c7e23c0831aedfb`。三点 diff `git diff 70b80d18960c5a78691425a4a7e557523a207063...HEAD --` 已在候选 worktree 核对非空，提交列表为两份审查快照，不是在 main 提前提交功能。

### Standards

代理 `ses_eabfc1c66ffeN2kV4SMpLMdMhT`：**文档硬规则 0、判断性 smell 0**。共同动作有实际能力限制／事务回滚／不可逆随身分支，不是 Middle Man；两 host 仍拥有真实资格判断与撤权；package／Java／Kotlin／nativecontract 引用同步，固定 Mixin 注册保留。测试仍沿真实既有 seam，不把用户授权的纯移动 import hunks 判为 Shotgun Surgery。

### Spec

代理 `ses_eabfc1a6bffe80u317zfkMLD1H`：**BLOCKER 候选 0、FOLLOW_UP 0**。核对 UI-1 的导航／显隐／浏览保留和释放隔离，UI-3 两真实 host 安全导入／联合提交，UI-5/6 恢复清单与消失目标保存／不可逆撤权及失败反馈，UI-2 仍鉴权并沿原生执行；未发现有充分依据的缺失、错误实现或 scope creep。

主代理接受两轴结论，不合并重排轴内发现；本次无待修发现，未追加广度审查／定向核验。两代理均只读，未运行 Gradle／客户端，不把提供的绿色记录当自己执行。最后完整入口仍由主代理实际执行；静态／headless 证据不替代用户实机验收。

快照／父子关系／原命令在 `/tmp/opencode/latticeui-ui-workflow/{pre-relocation,review-candidate}.json`；两份快照另存于经 `git bundle verify` 通过的 `review-snapshots.bundle`（以任务基线为 prerequisite），清理临时审查 worktree 不丢复核证据。临时快照不作为 main 上提前提交的实现。

## 最终干净完整回归

主代理在结构整理及独立复审完成后，持 Windows mutex **实际执行一次最终完整入口**：

```powershell
./gradlew.bat clean fullCheck --offline --no-build-cache --no-daemon --console=plain
```

`final-clean-full` 退出 **0**，2m8s，configuration cache **reused**。clean 后生产 Kotlin／Java、Test Kotlin、GameTest Kotlin／Java 均实际编译并执行测试；不存在的 Test Java 为 NO-SOURCE，不冒称运行。最后源码／资源与已审查快照 `24420aa5dfb443eb3fa944049c0e755d595c0138` 完全一致，完整验证后只更新结果／状态文档。

- **JUnit：24 份 XML，318 项，314 通过／4 个既有 Windows symlink 权限 skip／0 失败错误**。skip 是 LayoutPersistence 路径／祖先两项、LayoutTransfer 一项、ScreenProtection 侧车／锁一项，仍单列，不计为通过；没有新增 skip。
- **127/127 required GameTest**，8.524s，required／optional 失败均 0，正常保存关服。包括本轮新增 3 项原生界面外 handler 行为；不当作真实鼠标／网络运行。
- 发布 jar 隔离守卫通过。主代理另查 jar 与实际 JUnit／GameTest 编译输出的交集为空，没有 gametest／JUnit 类；所有已迁移的旧 package class 及其旧嵌套 class 均未残留。
- 文件数仍为生产 76、JUnit／support 27、GameTest／helper 13；方法数 312→318、124→127，没有新增测试框架、产品 module、依赖或运行过滤器。

本次产物 `build/libs/latticeui-1.0.0.jar`：**901,662 字节**，298 个 class，SHA-256 **`24378547b5a7daea3a2cf9e6fb3fc2f603136f3db1c94d1806dac34716dd71e4`**。开发协议仍为 **15**，无 wire／布局／物品／恢复存档格式变更。

原始 Gradle／服务端日志、完整 XML、入口摘要、产物副本／哈希和已测源码指纹在 `/tmp/opencode/latticeui-ui-workflow/final-20261019-200210/summary.json`；前述 RED／fixture／下载配置失败及各轮 GREEN 仍保留，不用最终通过覆盖历史。

主代理判断：UI-1～UI-8 的代码／自动化验收满足，无未解决本任务阻塞。按授权提交当前分支、不推送，任务转 ready-for-human 等用户实机验收；不填用户完成字段，不宣称远端 CI／真实双客户端已运行。

## 用户实机走查（代理未执行）

1. 背包与公共层分别在添加、导入导出页开关编辑：页面／面板保持，选择和滚动仍有效；危险二次确认取消。保护工具切模块仍正确返回一级，收起／Esc／GUI 关闭不混淆。
2. 开随身容器后空手左右点模块／面板以外背景：不再提示访问失败；用少量普通物品检查持物外丢与拖分配未改变，不用贵重物品作首次测试。
3. 使用态直接选文件、二次确认导入；有持有物／未完成手势时明确拒绝。确认导入失败不提前清活动，成功只替换所属布局，另一布局保持。
4. 编辑态点普通模块，在附加面板隐藏／移除；主页仅恢复条目、单行名称／原编号／显示或找回。缩放、长名称、小视口及控制模块兜底入口可达。
5. 模块附加面板贴实际占位、允许盖外沿；保护面板仍保留原间距。两宿主同模式下随身动作一致，使用态来源槽快捷键仍能结束访问；文件失败提示不声称授权复活。

这些是交给用户的建议走查，不是已运行截图或真实客户端结果；源码结构与测试导航见[说明](../code-structure.md)。

## 证据边界

不操作 Minecraft／窗口，不冒称真实网络、GPU、两客户端或实际缩放已验收。G-01 仍是历史未定位事项，不以本任务通过宣称修复；不推进 17／P5 或候选 03 的文件机制集中。

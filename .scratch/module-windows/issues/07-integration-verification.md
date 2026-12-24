# 07 统一验证与独立复审

Status: ready-for-agent
Completion: completed
Completed: 2026-12-23
Blocked by: 无

规格：[模块窗口 §1～8](../spec.md)；[测试入口与证据边界](../../../../docs/testing.md)；[复审协议](../../../../AGENTS.md)。

## 验收

- [x] 核对 01～06 的集成版本、受影响文件和测试覆盖，把几何、文件往返、标题标签、任务栏、两宿主输入及库存与兼容测试对应到具体任务，列出只能由用户实机确认的项目。
- [x] 在 Windows 通过 `pwsh` 按本体、附属顺序串行运行各自的 `.\gradlew.bat fullCheck --offline`，记录实际命令、版本、退出结果、JUnit、跳过项、GameTest 与产物检查依据。失败或跳过单列原因与复验结果，不计为通过。
- [x] 集成达到候选状态后安排一次独立广度复审，主代理逐项记录 `BLOCKER`、`FOLLOW_UP` 或 `REJECTED` 及理由。若有阻塞，批量修复、重跑受影响验证并由同一审查代理定向核验，保留发现历史，最多两轮后重新评估。
- [x] 对照最终候选记录仍未解决的问题、证据位置与待用户走查的组合。由主代理逐票裁定，不用构建或复审结果代替实机验收。

## Comments

2026-12-21：代码正在集成，统一 Gradle 验证与独立复审均未完成。本票为 01～06 收集验收证据，以集成候选就绪为执行条件，不反向依赖这些任务先结案。

### 2026-12-22 首次集成验证

Minecraft 1.21.1、NeoForge 21.1.264，本体及附属均为 1.0.0。Windows 下通过 `pwsh` 先后在本体、附属目录运行 `.\gradlew.bat fullCheck --offline --console=plain`。附属通过 `settings.gradle` 的 `includeBuild` 使用同级本体源码，日志包含 `:latticeui-1.21.1:jar`。本次只做本地验证。

- 初次本体 JUnit 出现两项失败。`DevModeTest` 发现关闭诊断后仍先访问管理面板，已恢复诊断开关优先短路。`CarriedContainerClientStateTest` 沿用禁止重叠假设，现用真实视口缩小触发移回和收起，并核对原记忆不变。另补 Esc、提示替换或失效后填充回执不抢焦点的回归测试。
- 修复后本体 Gradle 日志以 `BUILD SUCCESSFUL in 1m 39s` 结束，外层 PowerShell 工具随后报告超时。已核对本次日志和三份验证摘要：JUnit 发现 782、通过 778、失败 0；Windows 无符号链接权限，跳过 `LayoutPersistenceTest` 两项、`LayoutTransferTest` 和 `ScreenProtectionSessionTest` 各一项。GameTest 启动及完成 185，必选及可选失败均为 0。发布 JAR 不含测试类。
- 附属退出码 0，JUnit 151 项全部通过，GameTest 启动及完成 42，必选及可选失败均为 0。发布 JAR 未混入开发类。
- 各仓本地证据：`build/module-windows-full.log`、`build/reports/verification/`、`build/test-results/test/`、`run/gameTestServer/logs/latest.log`。产物为各自 `build/libs/` 下的 `latticeui-1.0.0.jar` 和 `latticeui_compat-1.0.0.jar`。网站 `pnpm build`（Vue 类型检查及 VitePress）通过。

### 自动化覆盖

1. `LayoutSessionTest`、`LayoutPersistenceTest`、`LayoutTransferTest`、`ShulkerLayoutTest`：叠放、回退、临时位置、个人顺序与分享边界。
2. `PaletteLibraryTest`、`PaletteStoreTest`、`ManagementPanelTest`、`ScreenProtectionSessionTest`：预设、预览、文件、入口及按界面停用。
3. `ModuleTitleBarsTest`、`CarriedTabRendererTest`、`CarriedTabControlsTest`、`CarriedTabHostTest`：标题展开、遮挡、图钉、拖动停留与拆并。
4. `TaskbarStripTest`、`CarriedTabHostTest`、`HostViewportTest`：溢出、任务栏菜单、临时隐藏的两种恢复方式、视口预留。
5. `ModuleRenderingTest`、`ModuleAppearanceTest`、`InventorySlotDisplayTest`、`ClientModuleRuntimeRoutingTest`、`NativeCarriedInputContractTest`：逐窗提交顺序、材质、半格命中、扩展与原生接线。绘制计划与输入契约不能验证实际 GPU 混合和第三方原生控件。
6. `HostActionQueueTest`、`CarriedPresentationTransactionTest`、`CarriedContainerClientStateTest`、附属 `JeiExtraAreasTest`、`JeiFillSessionTest`、`JeiStorageReturnTest` 及两仓 GameTest：迟到回执、逐页访问、侧栏占位、订阅和真实库存操作。

需用户操作 Minecraft 的场景集中记录在 [08](08-minecraft-acceptance.md)，尚未验收。

### 2026-12-22 独立广度复审（一次）

- R1 `BLOCKER`：附魔台、切石机、织布机可在 `AbstractContainerScreen.mouseClicked` 之前处理原生按钮。公共层真实槽位与这些按钮重叠时可能误发原生操作，违反 §2 的唯一命中要求。须验证前窗接收一次操作、露出按钮仍可用。
- R2 `BLOCKER`：背包左键拖分期间右键面板或中键标题可截走左键释放，造成手势残留。须在上层控件捕获前保护原生手势，覆盖不同释放顺序。
- R3 `BLOCKER`：Minecraft `Font` 将透明度 0～3 补为 255，部分标题、任务栏和标签文字反而完全可见。须统一保护主题文字，保留原生与第三方色值并验证边界。
- R4 `BLOCKER`（验收证据）：布局模型能保留恢复期间的显式焦点，但两宿主有库存等待屏障，恢复又按批次提交。须核实 §8 场景 4 在实际协议中的可执行时点，验证迟到恢复不会抢焦点；不得为复现而绕过 §2 的库存结算限制。

### 2026-12-23 修复与定向核验（第 1 轮）

原审查代理逐项核验，未发现新阻塞或回归。主代理裁定四项均解除，01～07 结案。客户端实机部分由 [08](08-minecraft-acceptance.md) 继续跟踪。

- R1 已解除：`SharedOverlaySlotPressMixins` 在附魔台、切石机、织布机、村民交易界面的按钮操作前分派前窗真实槽位，保留滚动状态重置，补齐织布机释放保护。`NativeCarriedInputContractTest` 核对父类调用、放行路径和注入位置。
- R2 已解除：`HostPointerRoute` 在上层控件捕获前保护原生手势。`CarriedContainerClientStateTest` 与 `CarriedTabHostTest` 覆盖两种释放顺序、数量守恒及后续操作。
- R3 已解除：`UiColors` 在主题文字透明度为 0～3 时跳过字形绘制。`CarriedTabRendererTest` 覆盖 `00/01/03/04/80/FF`，保留原生 RGB、图标、警告色和输入区域。
- R4 已解除：协议用单次 `SavedState` 返回一批结果。仅在请求已发、尚未进入回执处理且队列空闲时允许左键激活已展开后台窗口。`CarriedContainerClientStateTest` 通过背包宿主验证批内逆序恢复、焦点与任务栏顺序及 `BatchReady` 后的库存等待；`CarriedTabHostTest` 验证两种布局的共用路由。

两仓按上次顺序重跑 `.\gradlew.bat fullCheck --offline --console=plain`，两次退出码均为 0。最终日志在各仓 `build/module-windows-review1.log`，报告路径同上。两仓 `git diff --check` 均通过。

- 本体：JUnit 发现 789、通过 785、失败 0，仍因 Windows 符号链接权限跳过上列 4 项；GameTest 完成 185，无失败。发布 JAR 隔离通过。`latticeui-1.0.0.jar` SHA-256：`27b2180f19d999c39a88d6305f8c7ebd08d33253e6ce6b4718ed75e5cc3b529c`。
- 附属：JUnit 151 项全过；GameTest 完成 42，无失败。发布 JAR 隔离通过。`latticeui_compat-1.0.0.jar` SHA-256：`33ba4490fb9710ceff2c2c8c1a84e10bcf4b9ef1e945764d7bcd2337ccf015d3`。

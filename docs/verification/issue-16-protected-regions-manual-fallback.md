# Issue 16：保护区域与手动兜底验证

原实现：2026-10-11，固定基线 `e2a4e168b7eff5690b65003d6466c085fd7e72ca`。UI 修订交付：2026-10-14，固定基线 `836531853578806b16498d99d694d985d216aea3`。最新分层修订：2026-10-15，基线 `48c5386ad1e45db08dd5de09d00a5610b33f968f`。
任务：[Core Issue 16](../../.scratch/latticeui-core/issues/16-protected-regions-manual-fallback.md)。
规格：[本体规格](../../.scratch/latticeui-core/spec.md)，用户本次确认见任务 Comments。

状态：**2026-10-15 用户明确确认“无问题，可标记完成”，Issue 16 已结案**。验收对应实现提交 `98ee1fbd0c1cf7c2b9fe14613d00255821d671c6`；任务记录 `Completion: completed`，triage `ready-for-human` 保留历史分类。一次完整联合回归退出 0，JUnit 278 实际通过／4 权限 skip，GameTest 161/161；用户验收确认单独记录，不冒称代理操作过 Minecraft 或逐项执行全部 GPU 场景。各轮历史及裁定保留，尤其 G-01 尚未定位，不因结案宣称已修复或稳定全绿。最新证据、产物与结案边界见文末 2026-10-15 节；本地 Markdown 无在线 issue／PR 地址，不虚构关联。

## 交付与证据边界（2026-10-11 旧候选）

- 独立保护矩形贯穿布局编辑会话，不以包围框保护空隙，不改公共布局保存坐标。保护默认主体、工作台／熔炉家族配方书与实际可见标签；配方书开关／主体移动动态更新。
- 具体 Screen + Menu 类组合、世界／服务器隔离；相对主体 GUI 像素坐标；自动区域也可修改／删除，固定风险提示，可恢复默认。默认区域更新无磁盘 IO；修改即时安全保存到独立侧车，失败保留原 live 设置和用户文件。
- ⚙ → 界面保护 → 安全编辑，编号／预览与 x/y/w/h ±1／±9，显式保存／取消。停用隐藏公共模块、结束随身访问、取消旧坐标输入，保留最小 ⚙ 与公共布局；重新启用不重开访问、不提前终止托管 epoch。
- 不扩展 Issue 17 的完整收起恢复，不改服务端协议（仍为 11）。不宣称自动发现任意自绘控件。
- 布局／真实文件／管理按钮验证是高层行为证据。真实 Slot 与 FIFO 原语、必要的原生 Mixin 注入点／配置静态契约是独立的限定证据；没有运行 woven Screen、GPU、真实网络或玩家操作，不能互相替代。第一轮复审后移除 Host 私有调用存在性断言，不把它计为停用生产行为覆盖。

所有 Gradle 均在 Windows，经 `winpwsh` 执行，使用 `/tmp/opencode/latticeui-issue16-gradle.lock` 串行化。日志在 `/tmp/opencode/`，均记录实际失败或退出，不通过过滤 namespace／弱化断言制造 GREEN。

## 定向 RED／GREEN 与编译

| 范围 | 日志（前缀 `latticeui-issue16-`） | 结果 |
| --- | --- | --- |
| 保护集合初始接口、设置初始接口／自动覆盖／校验接口 | `layout`、`settings`、`automatic`、`validation` 的 `-red.log` | 缺新接口导致的编译失败；不是行为 RED。相应 GREEN 实际通过。 |
| 有界输入、文件／锁保护、集合更新取消捕获 | `bounded`、`safe`、`refresh` 的 `-red.log`／`-green.log` | 每次 RED 为真实行为失败、退出 1；逐片修复后 GREEN 退出 0。 |
| 不安全锁保留已保存 disabled | `readonly-disabled-red.log`／`-green.log` | RED 1 项失败；GREEN 7 项、6 通过／1 Windows symlink 权限 skip。 |
| 布局／设置持久化最终定向回归 | `layout-store-final.log`，XML 在同名 `-xml/` 目录 | 退出 0；LayoutSession 25/25，ScreenProtectionSession 8 项／7 通过／1 skip，LayoutPersistence 32 项／30 通过／2 skip，LayoutTransfer 19 项／18 通过／1 skip；零失败／错误。 |
| 布局侧强制四项编译 | `typecheck-final.log` | 退出 0，`--rerun-tasks` 实际重编译 Kotlin／Java／测试 Kotlin，测试 Java `NO-SOURCE`。 |
| 自动独立集合、管理动作、停用／退出编辑、放弃预览、风险提示、无效原生几何 | `client-regions`、`client-management`、`client-disable`、`client-edit-disable`、`client-preview-lifecycle`、`client-risk-warning`、`client-geometry` 的 `-red.log` 与对应后续 GREEN／最终单文件 | 真实行为 RED 保留，均由后续定向 GREEN 覆盖。撤权测试早期 fixture／静态匹配错误不是行为 RED。 |
| 客户端最终四项编译与单文件 | `client-final2-compile.log`；`client-final2-<Test>.log/.xml` | 全部退出 0。ManagementPanel 12/12、ScreenProtectionManagement 9/9、SharedOverlayHostRouting 22/22、InventoryEditWarning 1/1、CarriedInteractionSession 10/10、ManagementPanelWarning 3/3；无跳过。 |

四项布局侧 skip 均为 Windows 符号链接权限不足：3 项既有布局／传输测试、1 项新增保护侧车／锁／祖先符号链接用例。不跳过其他新测试，也不把未执行的 symlink 情形说成 Windows 运行时通过。

配方书坐标取自实际 patched 1.21.1 `RecipeBookComponent` 与 `RecipeBookTabButton`，源码位于 `build/neoForm/neoFormJoined1.21.1-20240808.144430/steps/transformSource/transformed/net/minecraft/client/gui/screens/recipebook/`；Accessor 只在 client mixin 列表注册。源码核对不代表实际客户端 Mixin weaving 已验收。

## 独立复审与发现裁定

一次 Standards／Spec 两轴前台广度复审已完成；先复审后提交，审查完整 staged WIP：`git diff --cached e2a4e168b7eff5690b65003d6466c085fd7e72ca --`，24 文件，包含新增文件。基线之后尚无新提交，未以空三点 HEAD diff 冒充审查范围。Standards 代理 `ses_ed6a1757affe3eZpgfOuicaOrB`；Spec 代理 `ses_ed6a174f5ffeeMj0iEtO63oUD6`。历史发现及裁定保留，接受阻塞后复用原审查代理，最多两轮定向核验。

### Standards

| ID | 发现及依据 | 主代理裁定／状态 |
| --- | --- | --- |
| ST-01 | 停用时原 cursor 提前绘制，Post 设置层仍为较高 Z，却不在末尾画唯一 cursor；持有物在最小入口／面板下被遮挡。违反唯一 cursor 最上层契约。 | `BLOCKER → resolved`；停用也使用末尾单通道，保持原坐标／零小数偏移；未知／非法宿主保持完整原生绘制。原代理第 1 轮定向通过。 |
| ST-02 | 新测试按 Host 私有方法名／调用存在性绑定 `protectionChanged → endAll → endAccess`；内联／改名误报，错误分支仍可能通过。违反行为测试不锁内部结构的规格。 | `BLOCKER → resolved`；移除私有调用链断言，保留必要原生注入点静态契约与真实 Slot／FIFO／管理会话行为，明确不代验实际 Screen。原代理第 1 轮定向通过。 |
| ST-03 | Session、UI、Host guard 重复完整矩形校验和上限；调整限制可能分歧，但当前值一致。Fowler possible Duplicated Code，仅 heuristic。 | `FOLLOW_UP`；当前无具体契约失败，不为本票扩大重构。 |

### Spec

| ID | 发现及依据 | 主代理裁定／状态 |
| --- | --- | --- |
| SP-01 | 删除主体默认保护后，可见公共槽位覆盖原配方按钮；放行原生容器点击时，`Screen.mouseClicked` 先派发底层子控件，公共槽的可见点击反而切换配方书。违反单一正确目标及绘制／输入层级契约。 | `BLOCKER → resolved`；只对已确认可见公共槽的点击绕过底层原控件派发，仍使用原生槽位手势算法，不复制物品操作。原代理第 1 轮定向通过。 |
| SP-02 | 停用后 Host 在判断 disabled 前无条件处理 E／Esc 关闭 Screen；窄配方书 Esc／搜索框 E 原生语义丢失。违反停用后原 GUI 继续操作。 | `BLOCKER → resolved`；无等待屏障的 disabled 路径交还真实原生 keyPressed，不提前 onClose。原代理第 1 轮定向通过。 |

### 第 1 轮修复证据

- 修复 diff：`/tmp/opencode/latticeui-issue16-review-round1-fixes.patch`。`review1-cursor-*`、`review1-bank-target-*`、`review1-native-key-*` 日志保留行为 RED→GREEN；前置 fixture 失败不计行为 RED。`review1-final-*` 记录四项编译和单文件 GREEN。
- 主代理在最后测试 fixture 调整后重新确认：`latticeui-issue16-review1-main-confirm.log`，退出 0，`BUILD SUCCESSFUL in 23s`。实际执行测试 Kotlin 编译与 test；生产 Kotlin／Java 已编译、此轮 UP-TO-DATE，测试 Java `NO-SOURCE`。
- ScreenProtectionManagement 11/11、SharedOverlayHostRouting 23/23、ManagementPanel 12/12、CarriedInteractionSession 10/10、InventorySlotDisplay 16/16，全部零失败／错误／跳过。
- 新按钮目标用例运行真实布局映射与可见 Button 点击动作，EditBox 用例只证明字符续行，不运行完整 RecipeBook E／Esc 派发；渲染 plan 只证明最后单通道资格，不运行 GPU。上述边界不扩写为完整 Screen／Owner／网络操作验收。

### 第 1 轮定向结论

Standards 原代理确认 ST-01、ST-02 均解决，ST-03 维持 FOLLOW_UP；Spec 原代理确认 SP-01、SP-02 均解决。两轴各自的有限回归检查均无新增 finding，当时未追加第 2 轮或广度审查。Standards 共 3 项（2 个阻塞已解决、1 个维护性后续）；Spec 共 2 项（2 个阻塞已解决）。主代理结合下面完整自动化接受代码交付，实际客户端仍待用户。后续启动反馈与第 2 轮另记，不覆盖本轮历史。

### 2026-10-12：用户启动反馈与第 2 轮最小修复

- **U-01：`BLOCKER → resolved`（签名修复，第 2 轮定向确认；实际启动待重试）。** 用户执行 `./gradlew.bat runClient --console=plain`，在真实 CLIENT 的 Mixin APPLY 阶段失败，Java／Gradle 退出 1。错误精确指向第 1 轮 SP-01 新增的 `latticeui$nativeWidgets`：接收者参数为 `Screen`，MixinExtras 对该 `INVOKESPECIAL` 父类调用要求当前目标类 `AbstractContainerScreen`。并非配置缓存、GL 或原物品逻辑失败。
- 修改仅为 handler 的首参数改成 `AbstractContainerScreen<?>`；`@At` 调用 owner 仍为 `Screen`，保留原 `require=1/allow=1`、可见 bank 优先及未覆盖原控件路径，没有删除注入或用泛化强转逃避校验。
- 之前的单元／GameTest 不运行此客户端类的真实 weaving；原静态注入测试只验证目标和调用次数，漏了 handler 接收者 descriptor。此次在同一必要平台契约边界补完整签名断言。用户运行日志已提供明确原因，无需清缓存／制造无依据多假设；没有把新增签名静态断言当作实际启动测试。
- RED：`/tmp/opencode/latticeui-issue16-startup-signature-red.log`，退出 1，单项签名断言失败（不是编译失败），expected 为 `AbstractContainerScreen` 的完整 descriptor，actual 为 `Screen`。GREEN：`latticeui-issue16-startup-signature-green.log/.xml`，退出 0，SharedOverlayHostRouting 23/23，零失败／错误／跳过。
- `latticeui-issue16-startup-signature-build.log`：四项编译及 `build -x test` 退出 0，测试 Java `NO-SOURCE`；该步骤未执行完整回归。修复遵守原代理最多两轮定向协议，不新增广度审查代理。原运行时启动反馈作为真实复现，修复后的 CLIENT 启动及游戏操作仍由用户执行，不伪造代理启动记录。
- 原 Standards／Spec 代理第 2 轮分别核对 MixinExtras 0.5.3 对 `INVOKESPECIAL` receiver 使用当前目标类的规则，确认 U-01 修复，原 SP-01 输入优先和原生操作回调未改变，均无新增 finding。审查预算两轮已用完；未开启第三轮或新增广度代理。

## 2026-10-11 完整自动化与产物（原提交）

最终仅运行一次完整命令：`test --rerun build runGameTestServer --rerun --offline --no-daemon --console=plain`，日志 `/tmp/opencode/latticeui-issue16-main-final-full.log`。

- Windows Gradle 退出 0，`BUILD SUCCESSFUL in 32s`。test 与 GameTest 实际重新执行；生产／测试编译和 jar 输入未变，为 UP-TO-DATE；`testJunit`／测试 Java 为 NO-SOURCE，`jarJar` SKIPPED，不与 JUnit 行为用例跳过混淆。
- JUnit 18 份 XML，254 项：250 实际通过、0 失败、0 错误、4 个上文说明的 Windows 符号链接权限 skip。最终新增管理 11/11、路由 23/23、槽位显示 16/16、保护设置 8 项／7 实际通过／1 skip。
- required GameTest 161/161，9.340 秒。原生服务端保存玩家、三个维度全部 chunk，`All dimensions are saved` 与 `Game test server shutting down`，正常关服退出；没有过滤 required namespace。
- 产物 `build/libs/latticeui-1.0.0.jar`，1,103,970 字节、292 个 class，SHA-256 `9d2939ed1e84fc3a04a203f449e751d4cf1f30fcefe9a68ed8be90c01fcd2791`。已检查 jar 中新增保护类与 client-only Accessor 注册，全部 292 个编译 class 与 jar 字节一致。中英语言键集合一致，新增保护相关键 30 个。协议仍为 **11**（本票不改服务端）；两端安装同一新 jar，不沿用旧产物哈希。

## 2026-10-12 修复后回归与当时产物

- 完整命令同上，日志 `/tmp/opencode/latticeui-issue16-startup-final-full.log`：退出 **1**。JUnit 18 份 XML、254 项，250 通过／4 个权限 skip／零失败错误；required GameTest **160/161**。既有 `deathAndDisconnectNativeRemovalDropTheSoleCursorOnceAndClearAllAuthority` 在 path 0 的“恰好一组 3 苹果 cursor 掉落”合取断言失败，日志未打印实际失败分支。正常保存并关服不改变此失败结论。
- **G-01：`FOLLOW_UP`，未定位的守恒测试失败。** 新 handler 仅在 client mixin 列表注册，本轮 GameTest 为 `Env=SERVER`，测试源与服务端逻辑未改；这排除该签名的直接服务端 weaving 路径，但不证明失败仅是 flake。有限调查发现 fixture 共用 level、掉落未清理，实体查询还取决于 section 可见性；具体原因未确认，也不能据此断言真实物品逻辑无问题。
- 只做一次诊断性 GameTest 运行：临时添加前后掉落 UUID／数量／位置、cursor／库存总数等观察，保留原断言和全部 required 测试。`latticeui-issue16-startup-probe-observed.log` 退出 **0**，required **161/161**、8.501 秒；path 0 前无掉落、后恰好一个 3 苹果实体，cursor 和玩家苹果总数均为零，另两条路径也通过。此运行没有复现首次失败，**不是失败原因已定位或修复的证据**。未继续重复直到通过，未过滤／放宽／跳过该用例。
- 主代理按最小 CLIENT 启动修复范围停止扩大调查，保留 G-01 与两次相反结果；不改服务端算法或既有测试条件，不提前结案 Issue 16。临时诊断全部用 patch 移除，`SourceRestoreGameTests.kt` 与 HEAD 无差异，生产源码中无诊断标签。
- 清理后 `compileKotlin compileJava compileTestKotlin compileTestJava build -x test --offline --no-daemon --console=plain`，日志 `latticeui-issue16-startup-clean-build.log`，退出 **0**，`BUILD SUCCESSFUL in 10s`。生产 Kotlin／Java 从缓存恢复，测试 Kotlin／jar UP-TO-DATE，测试 Java `NO-SOURCE`；此命令不声称重新运行 JUnit／GameTest。
- **当时修复产物（历史）**：`build/libs/latticeui-1.0.0.jar`，1,103,969 字节，SHA-256 `1ceecdcfa1a3128ccb328e351fda9f8ffb949478b9bf18b7c40c9501dbc3699b`。292 个编译 class 与 jar 字节一致，jar 无临时诊断标签；协议仍为 **11**。此哈希已被下文 UI 修订候选替代。修复后的真实 CLIENT 启动当时尚未由代理执行，仍不推断用户所有游戏操作已通过。

## 2026-10-13 UI 反馈与后续验收修订

用户提供实机保护页截图，显示页面冗余、区域操作埋得深及 `#1` 编号覆盖管理内容；这是用户的 UI 反馈，不是代理操作记录，也不推断所有原库存／网络路径已验证。

- 用户确认[管理导航与统一就地编辑设计](../ui-editing-design.md)及 [ADR 0007](../adr/0007-owned-ui-navigation-and-layer-bands.md)。Issue 16 新增导航、精简、层级与保护拖动验收，改 `ready-for-agent`；[Issue 25](../../.scratch/latticeui-core/issues/25-unified-in-place-editing.md) 依赖 16，实施统一就地面板／数字／下拉与旧属性页替换。
- 本轮只有文档／任务和已确认术语更新，没有生产／测试代码改动，没有重跑 Gradle或生成新 jar。上节产物和所有复审记录仍是旧候选证据，不证明新 UI 已通过。
- 新验收必须覆盖管理子页收起恢复／返回、保护工具页面绑定、模式按钮切换、停用／只读一级入口、保护拖动／出屏移回、编号遮挡与最高目标命中。详细矩阵见设计第 6 节，不能用旧测试结果替代。
- 历史 ST／SP／U-01／G-01 裁定保留，不清空发现或把设计访谈当新增实现复审。原预算已使用的两轮核验不改写；新 UI 开工时主代理须按新增范围重新评估审查安排，不通过不断新开广度代理掩盖未收敛问题。

## 2026-10-13：UI 修订实施与新范围复审

- 用户重新授权实施，明确继续当前 `main`，保留并接续 8 份交接设计文档。新范围固定基线 `836531853578806b16498d99d694d985d216aea3`；不实施 Issue 25、不重开库存协议／已接受的随身访问重构。
- 前台实施代理：会话／管理／保护 `ses_ecc47a08bffeS3r6a7EXXrxb1t`，两宿主／原生适配／层带 `ses_ecc12bbd5ffe60vgBk0HzchOZ2`。采用已确认布局编辑会话 seam 的逐片 RED→GREEN，含可达原生 Button、取消释放及真实文件失败；固定平台注入点和 PoseStack 仅为限定契约证据。
- 本轮按新增范围重新设定审查预算：一次 Standards／Spec 广度复审，最多两轮同代理定向核验；历史 ST／SP／U-01／G-01 不清空、不重写。审查完整 staged WIP：`git diff --cached 836531853578806b16498d99d694d985d216aea3 --`，36 文件（包含新文件及接续设计文档）；HEAD 与基线相同、commit list 为空，不以空三点 diff 代审。
- Standards 代理 `ses_ecbc86055ffejRWA0ilTptRLVi`；Spec 代理 `ses_ecbc8604bffeoAW3CV5Xdzu67b`。广度发现如下，主代理接受三个不同根因的阻塞，批量修复后复用原代理核验；候选未据此通过最终验收。

### Standards（新范围）

| ID | 发现及依据 | 主代理裁定／状态 |
| --- | --- | --- |
| STUI-01 | 公共层原生来源槽标记抬到 L10，原槽物品仍在原生深度，背景深度写入遮挡图标／数量。违反来源背景契约及集中原生偏移／批次约束。 | `BLOCKER → resolved`；与 SPUI-01 同根因，原代理第 1 轮确认 L00 背景及 flush 修复。 |
| STUI-02 | 原槽 tooltip 后无条件排入配方书回调，关闭／无命中时空回调替换唯一 pending，吞掉有效槽位提示。违反有效命中目标 tooltip 归属。 | `BLOCKER → resolved`；与 SPUI-02 同根因，原代理第 1 轮确认实际提交点入队／空候选拒绝。 |
| STUI-03 | 两宿主重复 tooltip owner／身份匹配／二次有效性检查，存在 possible Duplicated Code。 | `FOLLOW_UP`；heuristic，当前不因维护性偏好扩大本票。 |

### Spec（新范围）

| ID | 发现及依据 | 主代理裁定／状态 |
| --- | --- | --- |
| SPUI-01 | L10 来源标记遮住 L00 原槽物品／数量，违背本体规格的来源背景和原生槽位显示语义。 | `BLOCKER → resolved`；与 STUI-01 同根因，原代理第 1 轮确认。 |
| SPUI-02 | 配方书关闭的 tooltip 无操作回调覆盖原槽 tooltip，停用公共层也受影响。 | `BLOCKER → resolved`；与 STUI-02 同根因，原代理第 1 轮确认。 |
| SPUI-03 | 工作台／炉类 key wrapper 在公共槽悬停时调用父类，跳过原配方书搜索 E／窄书 Esc 的优先级。违反设计第 4.3 节的原键盘语义。 | `BLOCKER → resolved`；原代理第 1 轮确认 Esc／配置的库存关闭键保留原 Screen 入口，其他 bank 热键沿原父类算法。 |

### 第 1 轮修复与定向结论

- 来源背景使用集中 `NATIVE_SOURCE_BACKGROUND` 保留 L00 caller origin，不重绘原物品、不提升全部原 GUI。`RecipeBookPageTooltipMixin`／`RecipeBookGhostTooltipMixin` 只截获原生实际 tooltip 内容提交，均仅注册于 client；空候选不替换有效提示。`NativeRecipeKeys` 让关闭键继续走原配方 Screen，其他公共槽键保留父类算法。
- `/tmp/opencode/latticeui-issue16-ui-review1-fixes.patch` 保存已跟踪文件修复；两个新 Mixin 及其 client 注册也在复审 staged 范围内。`ui-review1-native-*`、`tooltip-*`、`key-*` 保存 RED／GREEN；`final-<TestClass>.log/.xml` 汇总六文件 105 项零失败／错误／跳过，但部分执行为 UP-TO-DATE／FROM-CACHE，不称全部重新运行。
- 两核心实际强制重跑：`latticeui-issue16-ui-review1-rerun-SharedOverlayHostRoutingTest.log/.xml`（30/30）、`...rerun-ScreenProtectionManagementTest.log/.xml`（14/14），`test --rerun --no-build-cache` 退出 0。两轴原代理第 1 轮均确认所有既有生产阻塞解决，无新增 finding；STUI-03 仍 FOLLOW_UP。

### 联合回归发现与第 2 轮最小测试修正

| ID | 发现 | 主代理裁定／结果 |
| --- | --- | --- |
| TUI-01 | 全 JUnit 中 `CarriedInteractionSessionTest` 旧编译契约只认识 `nativeInput/nativePress/nativeRelease`，未识别新增公共层键盘入口 `nativeKeyInput`。 | `BLOCKER → resolved`；单文件实际 RED 后，只改该既有测试，逐宿主／事件精确校验入口及 descriptor，比旧名称集合更严格。生产入口仍接原 FIFO，无生产修改；两位原代理第 2 轮均确认，无新增 finding。 |

- RED：`latticeui-issue16-ui-final-adapter-red.log`，单文件重现旧断言。GREEN：`...final-adapter-green.log/.xml`，10/10 实际通过，测试 Kotlin 实际编译；生产编译 UP-TO-DATE，测试 Java NO-SOURCE。
- 新范围预算至此用完：一次两轴广度、两轮原代理定向，没有第三轮／新增广度。Standards 3 个发现（2 阻塞已解决、1 维护性后续），Spec 3 个阻塞均已解决；联合回归 TUI-01 也已解决。历史裁定不变，均不是 woven Screen／GPU 验收记录。

## 2026-10-14：最终自动化与当前 UI 候选

本节为 `86f307d` 首轮 UI 交付历史，产物已由下方“控制模块中间 tile 与四变体补丁”的最新候选替代；不覆盖初次失败及修复记录。

1. 一次完整联合命令：`test --rerun build runGameTestServer --rerun --no-build-cache --offline --no-daemon --console=plain`，`/tmp/opencode/latticeui-issue16-ui-main-final-full.log`，退出 **1**，`BUILD FAILED in 38s`。
   - JUnit 18 份 XML、270 项：265 通过／1 个 TUI-01 失败／4 Windows 符号链接权限 skip／零错误；原 XML 保存在 `/tmp/opencode/latticeui-issue16-ui-main-final-full-xml/`，没有用后续 GREEN 覆盖。
   - required GameTest **161/161**；所有维度保存并正常关服。G-01 这次未复现，**不表示原因已定位、已修复或稳定全绿**。未过滤测试、不改服务端、不放宽守恒断言。
2. TUI-01 只改测试后，最终全 JUnit＋build：`test --rerun build --no-build-cache --offline --no-daemon --console=plain`，`/tmp/opencode/latticeui-issue16-ui-main-final-junit-build.log`，退出 **0**，`BUILD SUCCESSFUL in 19s`。
   - 18 份 XML、270 项：**266 实际通过／4 skip／零失败错误**；最终 XML 独立保存在 `...ui-main-final-junit-build-xml/`。test 实际执行；生产编译、jar 输入未变，为 UP-TO-DATE，未声称再次编译或重新生成不同产物。
   - skip 仍为既有四项 Windows 符号链接权限限制（布局 2、传输 1、保护侧车 1），不算实际通过。不因测试修正再次跑 GameTest 凑全绿；上次 GameTest 与当前候选的生产代码／资源相同。
3. **当前候选**：`build/libs/latticeui-1.0.0.jar`，**1,155,044 字节**，SHA-256 **`91b6e926363afeb629d6a37623cdac21bd758b692a3517343d1c78adc9e8e404`**。
   - 309 个 class 与 Kotlin／Java 编译输出逐字节一致，无多余／缺失 class；新增两个 tooltip Mixin 及原保护 Accessor 只在 client 列表。
   - 中英语言键各 187 个、集合一致；协议仍为 **11**。双端使用同一 jar。

其他定向证据位于 `/tmp/opencode/latticeui-issue16-ui-*.log`：导航、工具切换、紧凑操作、可用性、拖动、取消、移回、失效目标、非有限指针和真实文件冲突逐片 RED→GREEN。部分早期 RED 为新增适配接口未编译，不冒称行为断言 RED。在线 metadata 下载失败、音频 fixture 初始化失败也保留，不伪装为业务失败；后续使用既有离线缓存及仅音频边界替身。

## 2026-10-14：控制模块中间 tile 与四变体补丁

补丁基线 `86f307d8659d9c4c8af1390bf40b6d1f5ba4e12e`。用户明确保留原大竖款并新增三款，最终为标准竖向 `36×63`（默认）、标准横向 `63×36`、紧凑横向 `36×18`、紧凑竖向 `18×36` GUI 像素；不是中间问答中的“总计三款”。

### 复现、实现及测试边界

- 原前台实施代理 `ses_ecc12bbd5ffe60vgBk0HzchOZ2` 建立最小行为 RED，并完成真实 tile、变体及几何纵向片；多次工具中断后主代理接续已落盘成果，补齐公共兜底、管理动作、回归 fixture 与后续拖动修复，未丢弃子代理成果。
- `ControlModuleRenderingTest` 实际执行 `LatticeModuleRenderer → GuiGraphics → VertexConsumer` 提交，只在测试端替换 GPU 上传及 flush／scissor 边界。真实 atlas texel 为 `#FFD8D8D8`，原 L10 提交正确，却被随后 L40 的 `#FF141B2A` 无纹理 fill 盖住。`latticeui-controls-tile-minimal-red.log/.xml` 记录稳定单项行为失败；`...tile-green.log` 记录修复通过。
- 保留 L40 不透明遮挡基底，在其上复用同一中心 tile 生成器／atlas 提交，并按宽高缓存；不降回 L10、不让 L20 编辑辅助透出。四尺寸切换及绘制输出回归通过；该证据不执行 GPU shader／深度测试／真实 scissor，也不声称 Minecraft 画面已验收。
- 控制模块注册四个零库存槽变体，其他已有模块仍遵守自身原生槽数约束。`ControlModuleGeometry` 按实际占位提供 24 像素标准／18 像素紧凑按钮，沿奇数视口与九锚点对齐绘制／命中；公共层折叠兜底保留所选尺寸，不写回布局。
- 用户确认的布局编辑会话 seam 覆盖真实文件保存／重开、使用态拒绝切换、必需控制模块唯一／不可隐藏删除、可见管理变体按钮、两按钮操作和兜底。手动旧 fixture 更新为明确的默认变体，导出断言显式加入控制变体；没有删除无效变体拒绝检查。
- 布局文件新增控制变体字段，遵循 `AGENTS.md` 开发期不迁移／不向后兼容策略；旧无变体控制记录按已有无效布局恢复及原文件保护流程处理，建议更新前备份。未改库存协议或 Issue 25。

### 限定补丁核验及裁定

首轮 UI 审查预算已结束；本次用户追加渲染反馈与四变体是新的有限补丁范围。主代理明确复用原 Standards／Spec 代理做一次限定补丁核验、一次同根因修复后的定向确认，未新增广度代理，也不把它冒充旧预算的第三轮。历史 ST／SP／STUI／SPUI／TUI／G-01 不重置。

#### Standards（控制补丁）

| ID | 发现 | 主代理裁定／结果 |
| --- | --- | --- |
| CST-01 | 两个 18×18 按钮铺满紧凑款，宿主先派发按钮，原空白拖动入口消失；不能靠扩大装饰命中补救。 | `BLOCKER → resolved`；编辑态紧凑左键借原 MODULE capture，3 GUI 像素阈值区分拖动与短按，拖动不触发按钮。原代理定向确认，无新增 finding。 |

#### Spec（控制补丁）

| ID | 发现 | 主代理裁定／结果 |
| --- | --- | --- |
| CSP-01 | 与 CST-01 同根因，新增紧凑款不能保持规格要求的模块直接拖动。 | `BLOCKER → resolved`；两宿主均先接统一紧凑手势入口，原 9 像素模块拖动／保存路径保留；原代理定向确认，无新增 finding。 |

短按松开时先退休捕获、取消布局预览，再执行当前有效原生按钮。跨过阈值后本次不再点击；即使没有 drag 回调，远处释放也不误触按钮。Esc、几何／变体变化、真实导入复用 ID 和关闭取消候选，匹配释放仍被吞掉。标准款、使用态、保护工具与运行时兜底保留原按钮路径，紧凑编辑态 tooltip 提示短按／拖动。

两轴各一项阻塞，均已解决，最严重项分别为 CST-01／CSP-01；无新增维护性发现，既有 STUI-03 继续 FOLLOW_UP。

### 定向及最终验证

- `latticeui-controls-variants-red/green.log`、`...geometry-red/green.log` 留存变体／几何纵向证据。`...fallback-red.log` 最初为 fixture 未实际存文件，不算行为 RED；修正 fixture 后 `...fallback-behavior-red.log` 明确为所选 `63×36` 被兜底成 `36×63`，`...fallback-green.log` 修复通过。
- `...targeted-confirm.log` 的两项失败是旧序列化断言假定控制模块无变体；修正为显式变体契约后，`...targeted-green.log` 实际通过九文件 147 项：144 通过／3 权限 skip／零失败错误，XML 独立保存在同名 `-xml/`。
- `...drag-entry-red.log` 为新增手势接口不存在导致编译失败，不冒称行为 RED。`...drag-entry-green.log` 及 `...drag-cancel-green.log` 实际通过真实 Button／布局／文件回归；覆盖横竖紧凑款、两按钮、两布局作用域、短按／拖动、无 drag 回调的释放及失效取消。原生宿主路由另经源码核对，不把组合测试当成 woven Screen。
- 最后**一次完整联合命令**：`test --rerun build runGameTestServer --rerun --no-build-cache --offline --no-daemon --console=plain`，`/tmp/opencode/latticeui-controls-main-final-full.log`，退出 **0**，`BUILD SUCCESSFUL in 37s`。
  - JUnit 20 份 XML、278 项：**274 实际通过／4 Windows 符号链接权限 skip／零失败错误**。XML 保存在 `/tmp/opencode/latticeui-controls-main-final-full-xml/`；test 实际执行。编译及 jar 在此前定向步骤已更新，最终为 UP-TO-DATE，不称重新编译。
  - required GameTest **161/161**，全部维度保存并正常关服；未过滤／放宽原守恒测试。G-01 此次未复现，不表示已定位或修复。
- **2026-10-14 控制补丁产物（历史）**：`build/libs/latticeui-1.0.0.jar`，**1,160,834 字节**，SHA-256 **`0a59bb2090104e786463b923664cc67ccffd0e9cc343c0c8d9e7f9e2f2090b24`**；310 个 class 与编译输出逐字节一致，无多余／缺失类。中英键各 192 个、集合一致；协议仍为 **11**。汇总在 `/tmp/opencode/latticeui-controls-final-summary.json`。已被下文 2026-10-15 候选替代，不用旧哈希验新包。

### 控制补丁待用户 Minecraft 验收

1. 双端使用最新 jar；更新前备份布局。确认原竖款与同面积横款的按钮间隙显示真实中间 tile，而非深色纯色板；编辑辅助不从入口底下透出，管理面板及唯一 cursor 的层级不倒退。
2. 两宿主分别在模块编辑下经 ⚙ → 界面控制“设置”选择四款，确认占位／按钮／原位置、保存重开及窗口缩放命中一致。公共层冲突折叠时入口仍采用所选尺寸、不漂移保存位置；停用的最小 ⚙ 保持原语义。
3. 紧凑编辑态短按松开 E／⚙ 执行对应动作，拖任一按钮只移动模块、松手不误切模式／面板；Esc、切模式、收起、关闭及几何变化取消旧操作，释放不穿透原 GUI。标准款外沿拖动及使用态按钮仍正常。

以下保留首轮 UI 候选完整验收矩阵；本补丁画面通过前仍不结案 Issue 16、不解锁 Issue 25。

## 当前 UI 候选待用户 Minecraft 验收

以下优先于末尾旧候选清单；没有代理脚本操作、截图或 GPU 验收记录。

1. 双端安装上节 jar，确认客户端正常启动。背包及箱子／工作台／炉类分别检查模块、原槽图标／数量、来源浅绿背景、tooltip、鼠标持有物和触屏 snapback；打开／关闭配方书时，原槽提示不能消失。
2. 所有现有子页（添加、模块设置、导入导出、界面保护）滚动后收起／重开，页面、有效选中目标与滚动保持；隐藏旧控件不接收输入／tooltip。唯一右下“返回”退一级，一级“收起”不关闭 GUI。
3. 使用态不能打开模块属性页；模块编辑中的移动、尺寸、变体／锚点仍共用编辑。结束模块编辑关闭所有面板，下一次 ⚙ 从一级开始。
4. 空 cursor、无原物品手势／等待时打开界面保护，立即进入互斥保护工具；失败留原页面。返回恢复有效入口模式；保护中按编辑按钮直接切模块编辑，旧返回记录不覆盖最新选择。
5. 保护页仅一份紧凑风险与短作用范围；无伪路径／进入编辑／x/y／整页保存按钮。小窗口滚动可达添加、删除、恢复默认、选中信息、宽高步进及固定返回；步进 tooltip 说明 ±1／±9 GUI 像素。
6. 拖主体／配方默认框与手动框，不跳中心、保持抓取偏移，允许重叠／部分出屏；列表可选择被覆盖区域，选中框只在编辑层内提升。拖动经过模块不提前结束访问；松开保存成功才约束、冲突模块位置不漂移。
7. Esc、返回、收起、切工具、GUI 关闭、窗口／原主体变化取消未提交拖动；后续匹配释放不穿透。完全出屏区域仅点“移回视口”才恢复可抓部分，尺寸与其他区域不改；保存失败保留旧坐标／文件并明确状态。
8. 配方区域消失不留框／命中，重新出现继续使用保存覆盖。区域编号／边界／拖动预览在各种缩放与奇数视口中均被管理背景遮住，面板空白不点击／提示下层；cursor 始终唯一且在最上。
9. 停用／只读在一级说明，最小 ⚙ 回同一级；停用隐藏模块／结束访问但不删除设置／位置，不提前结束 Owner／epoch。重新启用不自动重开访问、不直接进保护。原生搜索 E／窄配方书 Esc 在公共槽悬停时仍有原优先级；等待屏障仍能安全关闭。
10. 按旧库存矩阵验证实际物品操作、两布局作用域与导入导出隔离。Issue 25 的统一数字输入／下拉／八加一就地面板不在本候选，Issue 16 人工通过前不写完成字段。

## 待用户 Minecraft 验收

下列保留原候选的清单及原链接锚点；新 UI 另按上节和已确认设计验收，不把旧操作入口当作新规范。

1. 双端安装同一新 jar。箱子主体保护不变；工作台、熔炉、烟熏炉、高炉分别开关配方书，宽／窄窗口、奇数视口和 GUI 缩放下检查主体、书体与各可见标签边界，空隙不是包围框保护。
2. ⚙ → 界面保护：确认类组合／作用范围及风险提示；cursor 非空或原生拖拽未结束不能安全进入编辑。EDIT 下点击、拖拽、数字键／丢弃及原配方控件均不操作库存／穿透。
3. 选择主体或配方区域，调整 x/y/w/h、取消或保存；添加补充范围；非法宽高不得保存。删除自动区域有风险提示，恢复默认重新约束；调整导致冲突时沿用当前关闭／收起语义，不改保存模块位置。
4. 关闭配方书，已修改的书／标签区域消失；再开重新参与保护。调整窗口或 GUI 缩放使主体移动时，手动范围跟随；重开界面设置仍在。
5. 在公共层打开潜影盒／末影箱，然后按界面停用：模块和来源标记消失，旧访问不可操作，只留最小 ⚙；关闭回执期间不造成重复／丢失，之后原 GUI 点击、控件、tooltip、唯一 cursor／触屏 snapback 正常。
6. 最小 ⚙ 重新启用，公共布局和位置偏好仍在但旧随身访问不自动重开；再次显式打开来源。另一同类组合的方块实例共享设置，不同 Screen/Menu 组合和其他世界／服务器不共享。
7. 小窗口用面板滚轮找到区域动作与启用按钮，风险提示保持可见；设置失败明确提示且旧保护不变。布局导入／导出／恢复默认不清除保护策略。
8. 自动识别未覆盖的自绘界面，补充范围或停用；不以本票验收推断其所有库存策略或自绘控件已自动兼容。

以上是待执行清单，不是玩家操作记录；本票人工验收前维持未结案。

## 2026-10-15：网格底层与控制模块统一绘制（当前候选）

用户提供实机截图后，明确要求“将网格的层数调到底层，撤回对控制模块的分层绘制修改”。新补丁基线 `48c5386ad1e45db08dd5de09d00a5610b33f968f`，并未授权撤回四款变体、紧凑拖动或库存安全。旧网格 L20、控制入口 L40 以及 10-14 特殊背景补画不再是当前契约；设计／ADR／规格已同步修订。

### 实施与限定证据

- 原前台实施代理 `ses_ecc12bbd5ffe60vgBk0HzchOZ2` 完成有限补丁和修复。两宿主实际先提交 L05/1000 网格，再画模块；不是只改常量却仍晚补网格。
- 控制模块的完整底图、边沿及拖动几何由同一普通 tile／edge／corner 生成器产出，全部进入 `plan.controls`，排除于普通 2000 内容和 L20 preview。槽位／标题之后仅一次提交到 L10/2600，与原生 E／⚙ 按钮同深度；不保留低层副本。
- 旧 L40 纯色底板、中心 tile 补画、尺寸缓存及其调用已删除。编辑指示改为空心边框，避免实心绿色填色从 L20 盖住按钮。管理仍为 L40，tooltip／唯一 cursor 的末尾路径不变。
- 公共层折叠入口通过只读显示投影使用所选变体尺寸，原模块及保存位置不变；停用时的 20 像素 ⚙ 保留原生按钮。指针按实际 Z 而非枚举 ordinal 判断；保护工具 L20 覆盖控制模块时先处理保护目标，不让下层按钮产生 tooltip。
- `/tmp/opencode/latticeui-grid-underlay-output-red/green.log/.xml`、`...fallback-red/green.log/.xml` 留存真实 renderer／GuiGraphics／vertex 输出的行为 RED→GREEN。七个文件最终限定回归为 112/112；修复 GSP-01 后为 114/114，均实际执行、无失败／错误／跳过。固定编译任务也通过。
- 绘制测试核对真实 atlas 像素、实际提交深度／顺序、四款中心与拖动纹理单次提交，以及普通模块网格交点。测试替换 GPU 上传／scissor 边界，不执行 shader／深度缓冲或 woven Screen；原生物品／数量阶段采用明确的受控输出标记，不把它写成实际物品 GPU 验收。

### 本次限定契约回归核验

主代理根据用户新确认的层级契约，安排一次限定核验和一次批量修复后的原代理定向确认；不新增广度代理、不重置首轮及控制补丁的历史预算／裁定。

#### Standards

原代理 `ses_ecbc86055ffejRWA0ilTptRLVi` 初次核验无新增 GST finding；定向确认修复后也未发现相关回归。历史 STUI-03 继续 FOLLOW_UP。

#### Spec

| ID | 发现 | 主代理裁定／结果 |
| --- | --- | --- |
| GSP-01 | 兜底控制背景最初仍在 2000，而活动随身槽／物品／数量在更高深度；整个控制占位却按 2600 命中，按钮空隙会露出不可点击的库存。 | `BLOCKER → resolved`；完整控制底图／外沿／按钮统一 L10/2600，正常与拖动状态都仅提交一次。原 Spec 代理 `ses_ecbc8604bffeoAW3CV5Xdzu67b` 定向确认，Standards 也确认无相关回归。 |

`latticeui-grid-underlay-review1-overlap-red.log/.xml` 在真实布局中产生 fallback＋活动 bank 重叠，记录前景为 2400 的数量阶段标记、命中却为控制入口；GREEN 记录真实 atlas 在 2600 覆盖该位置，文件字节、模块位置与访问不变。没有通过挪动／关闭其他模块、提高到 L40 或重复补画回避问题。修复回归日志为 `latticeui-grid-underlay-review1-<TestClass>-green.log/.xml`，七文件 114/114。

两轴结论分别为 Standards 0 项、Spec 1 个阻塞已解决，无新增 finding；不把有限输出证据扩写成实机证明。

### 最终完整回归与产物

- 最后**一次完整联合命令**：`test --rerun build runGameTestServer --rerun --no-build-cache --offline --no-daemon --console=plain`，`/tmp/opencode/latticeui-grid-underlay-main-final-full.log`，退出 **0**，`BUILD SUCCESSFUL in 36s`。
- JUnit 20 份 XML、282 项：**278 实际通过／4 Windows 符号链接权限 skip／零失败错误**；XML 独立保存在 `/tmp/opencode/latticeui-grid-underlay-main-final-full-xml/`。test 实际执行；此前定向已完成编译／jar 更新，最终编译及 jar 为 UP-TO-DATE，测试 Java NO-SOURCE，不宣称重新编译。
- required GameTest **161/161**，全部维度保存并正常关服。未过滤／放宽守恒用例；历史 G-01 此次未复现，不表示已定位或修复。
- **当前 jar**：`build/libs/latticeui-1.0.0.jar`，**1,161,994 字节**，SHA-256 **`f65fc77db766f7f4fa800ba7c9aac214666b6dfa12d3fae90515c33d3c1d0ea0`**。310 个 class 与 Kotlin／Java 编译输出逐字节一致，无多余／缺失类；协议仍为 **11**，未改 Mixin 注册或布局文件格式。汇总 `/tmp/opencode/latticeui-grid-underlay-final-summary.json`。

### Minecraft 验收清单（已获用户结案确认）

1. 双端使用当前 jar，按用户截图的背包布局检查网格位于普通模块、槽位／物品、标题和四款控制模块下方；管理面板、tooltip 与唯一 cursor 仍正确覆盖下层。透明材质的透视效果不等于网格被画到模块上面。
2. 确认控制底图／外沿／按钮不再跨 L10／L40，编辑时 E 按钮不被绿色实心块盖住；四款切换、紧凑短按／拖动与取消仍正常。
3. 公共层使控制保存位置受保护区遮挡，检查兜底入口与活动随身模块重叠时，入口整个占位的显示和点击一致，没有露出不能点击的物品；保存位置不变。停用最小 ⚙、恢复启用及原 GUI 操作仍按既有语义。
4. 保护工具框覆盖控制按钮时，确认选择／拖动的是上层保护目标；通过管理返回或 Esc 可退出保护编辑。测试窗口缩放、奇数视口、悬停提示及拖动后释放不穿透。

以上保留交付时的验收清单，不是代理客户端操作记录；用户后续确认结案如下，不据一句确认虚构每项步骤的执行日志。

### 用户验收确认与结案

2026-10-15，用户在最新代码交付后明确回复：

> 无问题，可标记完成

- 主代理结合本记录中的实现、复审与自动化证据，接受 Issue 16 人工验收，写入任务的 `Completion: completed`／`Completed: 2026-10-15` 并补齐剩余验收勾选；`Status: ready-for-human` 不当作未完成生命周期。
- 17／18／25 对本票的完成依赖由该字段解除；未启动任何后续任务，Issue 25 仍没有实现或完成字段。
- 用户确认不清除 G-01、历史失败、权限 skip、维护性 FOLLOW_UP 或必要的证据边界；不宣称每个既有人工矩阵场景均有独立操作记录。
- 本次只更新结案记录与交接文档，不改生产／测试代码，不重新运行 Gradle或生成新 jar；沿用上节最新产物及日志。未发布在线 issue／PR 或推送提交。

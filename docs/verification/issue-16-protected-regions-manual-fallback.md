# Issue 16：保护区域与手动兜底验证

日期：2026-10-11。固定基线：`e2a4e168b7eff5690b65003d6466c085fd7e72ca`。
任务：[Core Issue 16](../../.scratch/latticeui-core/issues/16-protected-regions-manual-fallback.md)。
规格：[本体规格](../../.scratch/latticeui-core/spec.md)，用户本次确认见任务 Comments。

状态：实现、完整自动化及一次独立复审／第 1 轮定向核验通过，任务转 `ready-for-human`。Minecraft 客户端由用户验收，不提前写任务完成字段。此票为本地 Markdown，无在线 issue／PR 地址，不虚构会话关联。

## 交付与证据边界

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

Standards 原代理确认 ST-01、ST-02 均解决，ST-03 维持 FOLLOW_UP；Spec 原代理确认 SP-01、SP-02 均解决。两轴各自的有限回归检查均无新增 finding，不追加第 2 轮或广度审查。Standards 共 3 项（2 个阻塞已解决、1 个维护性后续）；Spec 共 2 项（2 个阻塞已解决）。主代理结合下面完整自动化接受代码交付，实际客户端仍待用户。

## 最终完整自动化与产物

最终仅运行一次完整命令：`test --rerun build runGameTestServer --rerun --offline --no-daemon --console=plain`，日志 `/tmp/opencode/latticeui-issue16-main-final-full.log`。

- Windows Gradle 退出 0，`BUILD SUCCESSFUL in 32s`。test 与 GameTest 实际重新执行；生产／测试编译和 jar 输入未变，为 UP-TO-DATE；`testJunit`／测试 Java 为 NO-SOURCE，`jarJar` SKIPPED，不与 JUnit 行为用例跳过混淆。
- JUnit 18 份 XML，254 项：250 实际通过、0 失败、0 错误、4 个上文说明的 Windows 符号链接权限 skip。最终新增管理 11/11、路由 23/23、槽位显示 16/16、保护设置 8 项／7 实际通过／1 skip。
- required GameTest 161/161，9.340 秒。原生服务端保存玩家、三个维度全部 chunk，`All dimensions are saved` 与 `Game test server shutting down`，正常关服退出；没有过滤 required namespace。
- 产物 `build/libs/latticeui-1.0.0.jar`，1,103,970 字节、292 个 class，SHA-256 `9d2939ed1e84fc3a04a203f449e751d4cf1f30fcefe9a68ed8be90c01fcd2791`。已检查 jar 中新增保护类与 client-only Accessor 注册，全部 292 个编译 class 与 jar 字节一致。中英语言键集合一致，新增保护相关键 30 个。协议仍为 **11**（本票不改服务端）；两端安装同一新 jar，不沿用旧产物哈希。

## 待用户 Minecraft 验收

1. 双端安装同一新 jar。箱子主体保护不变；工作台、熔炉、烟熏炉、高炉分别开关配方书，宽／窄窗口、奇数视口和 GUI 缩放下检查主体、书体与各可见标签边界，空隙不是包围框保护。
2. ⚙ → 界面保护：确认类组合／作用范围及风险提示；cursor 非空或原生拖拽未结束不能安全进入编辑。EDIT 下点击、拖拽、数字键／丢弃及原配方控件均不操作库存／穿透。
3. 选择主体或配方区域，调整 x/y/w/h、取消或保存；添加补充范围；非法宽高不得保存。删除自动区域有风险提示，恢复默认重新约束；调整导致冲突时沿用当前关闭／收起语义，不改保存模块位置。
4. 关闭配方书，已修改的书／标签区域消失；再开重新参与保护。调整窗口或 GUI 缩放使主体移动时，手动范围跟随；重开界面设置仍在。
5. 在公共层打开潜影盒／末影箱，然后按界面停用：模块和来源标记消失，旧访问不可操作，只留最小 ⚙；关闭回执期间不造成重复／丢失，之后原 GUI 点击、控件、tooltip、唯一 cursor／触屏 snapback 正常。
6. 最小 ⚙ 重新启用，公共布局和位置偏好仍在但旧随身访问不自动重开；再次显式打开来源。另一同类组合的方块实例共享设置，不同 Screen/Menu 组合和其他世界／服务器不共享。
7. 小窗口用面板滚轮找到区域动作与启用按钮，风险提示保持可见；设置失败明确提示且旧保护不变。布局导入／导出／恢复默认不清除保护策略。
8. 自动识别未覆盖的自绘界面，补充范围或停用；不以本票验收推断其所有库存策略或自绘控件已自动兼容。

以上是待执行清单，不是玩家操作记录；本票人工验收前维持未结案。

# Issue 20：公开模块接入与真实显示／命令联动

日期：2026-10-25；更新：2026-10-26。状态：**实现候选已通过最终自动化与代码复审；真实客户端待用户自主验收，未结案。**

2026-10-27：用户提供GUI截图并反馈关闭／hover问题，另授权变体、namespace tab和JEI避让改进；新的工作树状态与证据集中在[本轮UI改进](issue-20-ui-polish.md)。下文为`bee645d`候选历史，不能将其测试数字或“复审通过”沿用到新改动。

## 当前汇总

- 公开定义／设置、两宿主内容与输入、生命周期、休眠反馈、原生页面转场及命令协调已有候选接线；附属 JEI 浏览与 Curios 显示／渲染控制已走公开入口。Curios 不含真实 Slot 取放、材料源或填充，附属05不结案。
- 最终本体完整入口退出0：JUnit **362 discovered／358 passed／0 failures/errors／4既有symlink skip**，GameTest **139 started/completed／0 required/optional failures**，发行jar检查通过，日志 `D:\Temp\latticeui-issue20-core-final-full-check.log`。更早355／360项成功记录及首次中断日志仍保留，不追认中断调用成功。
- 最终附属统一验证退出0：**16 JUnit全通过、11 required GameTest全通过**，日志 `D:\Temp\latticeui-issue20-compat-final-full-check.log`。固定全量12-mod专服、发行审计、原样独立作者例子编译也已在第二轮修复后重新通过，详见下节。
- 真实客户端未由代理启动或操作：JEI反射合法性／完整查询对照与侧栏隔离、实际注册非物品ingredient、GL状态、改键／缩放、双宿主页往返及双客户端仍待用户自主验收。独立查询正式运行支持名单仍为空；不能以自动化或旧01启动记录代验。
- 下文为逐片历史证据，诸如“尚未实现”只描述当时阶段；当前剩余条件以本节及末尾验收门槛为准。独立广度复审已执行，发现与裁定历史保留，不清空后重审。
- 广度复审两轴各报告2项，归并为2个独立 **BLOCKER**：真实鼠标修饰键丢失、resize未完整取消焦点／捕获。第一轮两轴确认R01收敛；R02无焦点捕获通知残留在第二轮补RED→GREEN后，两轴均确认收敛。原发现与两轮裁定见[实现复审记录](issue-20-implementation-review.md)；未清空历史或另开广度扫描。
- 用户自主操作清单见[附属客户端验收清单](../../../latticeui-compat-1.21.1/docs/verification/issue-20-client-checklist.md)；这不是已执行记录。

## 最终自动化与产物

2026-10-26，第二轮修复后，Windows Gradle串行执行并取得实际退出0：

1. 本体 `fullCheck test --rerun --offline --no-daemon --console=plain`：362 discovered／358 passed／4既有skip；139 GameTest完整结束，required／optional failures均0，`verifyReleaseJar`通过。
2. 附属 `clean build test --rerun runGameTestServer writeCompatRuntimeArtifacts generatePomFileForMavenJavaPublication --offline --no-daemon --console=plain`：16 JUnit全通过；11 required GameTest完整结束。
3. 附属 `runServer -Pcompat_load_check=true --no-configuration-cache --offline --no-daemon --console=plain`：固定12-mod全量组合在`127.0.0.1:0`启动，取得Done并正常停止；没有操作图形客户端／生产存档。日志 `D:\Temp\latticeui-issue20-compat-final-server-loadcheck.log`。
4. 发行jar／POM／common API与附属public引用只读审计通过；没有打包目标库、GameTest或fixture输出。原样[作者指南](../extension-author-guide.md)两份Kotlin文件只依赖实际jar、无friend／源码或class目录依赖，独立编译退出0，日志 `D:\Temp\latticeui-issue20-author-example\compile-final.log`。

4项skip均来自既有Windows symlink权限assumption，不计通过，也不声称本机已取得这些文件系统分支的运行证据。没有新增skip。

- 本体 `build/libs/latticeui-1.0.0.jar`：1,251,600 bytes，SHA-256 `f0c2930b813be66594572779d9889ac762424e966572b21ca1bfa27c0053a275`。
- 附属 `build/libs/latticeui_compat-1.0.0.jar`：176,255 bytes，SHA-256 `3d7f9c0f430c3aec63238045b3f0d98146e6fc50eb8a4aace196aa1fb5e6d573`。
- 本机证据分层保存在 `/tmp/opencode/latticeui-issue20-20261026/` 的`candidate-verification`、`round-1-verification`与`final-verification`，保留中断、首轮成功及后续补测历史；最终结果不沿用修复前数字。
- 缺目标装载矩阵未在本轮扩做；独立查询正式运行支持名单仍为空。所有客户端待验能力见末尾门槛，不由上述自动化代验。

## 范围与授权

- 用户授权按[接口草案](../extension-display-jei-interface-design.md)开始本体 20，基于子代理协作，原地 `main` 开发。本体起点 `487db60640e16290cca14e852c53556488d36a2a`；附属起点 `db34b9aa3427eaeafd5951db21c8b82dd174151e`。
- 同步推进本体与必要附属联动，不以玩具扩展代替 JEI／Curios 的真实证据；不自动结案附属 05，不扩做本体 21 的动态库存／填充。
- 用户确认 query 原文随布局保存／分享，Enter 或普通失焦提交；页码、焦点和未提交输入状态仅运行期。
- 公开能力面向任意独立模组作者，官方兼容附属没有 namespace 特权、内部对象或私有反射旁路。JEI 引擎桥仅在附属客户端。
- 保留本体既有未提交规划、领域文档、ADR 0008 和研究文件，不混入本轮实现提交。任务状态不因某个分片通过而自动完成。
- 测试沿已确认的布局编辑会话／存取、真实服务端物品交互会话；Windows Gradle 互斥串行，缓存 `D:\Temp\gradle`。用户另外确认 EULA 并授权附属独立 `run/gameTestServer` 开发目录，不操作现有存档或图形客户端。

## 已有验证记录

### 起点快检

`quickCheck --offline --console=plain` 的 Gradle 日志为 `D:\Temp\latticeui-issue20-baseline-20261025.log`：`BUILD SUCCESSFUL`，测试与结果任务均 `UP-TO-DATE`。工具末尾另报调用超时；不以此声称拿到新的进程退出证据或实际重跑 JUnit。原有 317 项／313 passed／4 skipped 是已有报告，不作本轮新测试计数。

### 分片一：公开定义、布局与设置

实施代理 `ses_e8e8481f3ffefzkP0LDa8MnhI1`。公开定义与冻结注册目录、布局／存取注入、声明设置及绑定实例的设置端口已落代码；真实宿主完整目录、客户端工厂和运行期可用性还未在本分片接线。

- 首个外部 namespace 的行为测试后，逐片执行 RED→GREEN；`red1.log` 至 `red8.log` 均为实际失败。GREEN1 初次存在类型推断编译错误，修复后 `green1-retry.log` 成功，不抹去首次失败；GREEN2～8 通过。
- 初次布局回归唯一失败是旧测试仍期望添加第 1025 项后才保存失败。现改为添加时拒绝超限，随后回归通过；命令参数位置错误的 `regression.log` 亦保留为配置失败，不记通过。
- 新增设置端口跨线程拒绝的 RED9，确认线程外不能读取 live 快照、不能写文件或改变 revision，owner 随后仍可提交；GREEN9 通过。
- 最终命令 `test --tests 'com.nullsora.latticeui.layout.*' compileKotlin compileJava --offline --rerun-tasks`：退出 0，**152 项发现、148 passed、0 failed、4 skipped**；编译实际重新执行。4 个 skip 是既有 Windows symlink 权限限制，不算通过。
- 对应日志均为 `D:\Temp\latticeui-issue20-layout-*.log`，最终为 `latticeui-issue20-layout-final-regression.log`。这是布局测试子集，不是本体完整测试或外部 GUI 验收。

### 分片二：宿主命令、H／E／S 与真实库存回执

- 原命令代理完成公共 `api.commands`、有界 typed codec／能力目录与协议16。H 为轻量宿主资格，库存 E 仅在需要时晋升；Click／Command 共用 S、单一生产 FIFO 与 in-flight，不为 command-only 创建库存 bank。
- RED／GREEN 迭代覆盖命令超车、Sync 不作为终态、宿主退休／迟到回执、未发送 Open 退休、菜单替换，以及读模型映射异常隔离。最后定点命令退出0；carried JUnit **33 passed**、GameTest **134 started/completed，0 failures**。日志 `D:\Temp\latticeui-issue20-command-read-model-green.log`；这些不是全部 JUnit 或客户端实机验收。
- 真实物品改名 fixture 经生产 handler／codec／权威同步；它证明通用协调通路，不替代附属 Curios 的真实目标证据。两个宿主只有最小资格／退休接线，公开内容 Runtime 仍在开发。

### 附属真实消费者的阶段证据

- 已为附属配置独立 GameTest 源集与已有版本的 JUnit 5；normal／GameTest runtime 均保留 Compixel 的单一 annotations provider，独立 legacy classpath 过滤不撤回。GameTest fixture／数据放在 `src/gameTest`，不进入 main 发行物。
- `CompatLayoutTest` 已取得设置提交断言 RED（日志 `D:\Temp\latticeui-issue20-compat-layout-red.log`）；给浏览定义接入 query schema 后 GREEN：**1 passed，0 failed/errors/skipped**，退出0，日志 `D:\Temp\latticeui-issue20-compat-layout-green.log`。导出后在另一环境的同类背包布局导入，不放宽既有布局种类检查；公共层仍保持独立默认值。
- Curios 初次测试是泛型参数编译失败，第二次是 fixture 未声明模组网络通道，均**不算行为 RED**。fixture 改用 NeoForge 官方 `NetworkRegistry.configureMockConnection` 后，真实玩家／原生 handler 初始化成功，1个 required GameTest 在“真实玩家控制状态可读取”处失败，退出1；真实 RED 日志 `D:\Temp\latticeui-issue20-curios-control-behavior-red.log`。
- Curios 首片已重跑 GREEN：真实 `renders` 设为显式期望值，经上游 `SPacketSyncRender` 同步；原功能／外观物品、Menu及cursor均保留。**1 required GameTest passed**、退出0，日志 `D:\Temp\latticeui-issue20-curios-control-green.log`。随后同尺寸同内容handler替换取得下一条RED（`curios-replacement-red.log`）；弱身份修复后 **2 required GameTests passed**、退出0（`compat-provider-green.log`）。本段日志公共前缀为 `D:\Temp\latticeui-issue20-`。
- JEI浏览首条真实RED编译成功、1 test／1 failed于Enter提交原文query（`D:\Temp\latticeui-issue20-jei-browser-behavior-red.log`）；最小输入／tick实现已在上述 `compat-provider-green.log` 中重跑成功。它覆盖两实例草稿和Enter／普通失焦保存，不是引擎／绘制／页面运行证据。
- Curios fixture 使用真实 ServerPlayer、上游 `ICuriosItemHandler`／`CurioStacksHandler` 和仅 GameTest 的槽类型数据，不模拟平行库存；只验证显示／控制所需目标语义，不把它写成完整 05 取放验收或真实 GUI 端到端。
- 固定 Curios commit `6b122c8a7e2b514fd94197459ade11f19a0bfb09` 的 `CuriosConfig.Server` 将原生每页上限定为 48（默认48），最小列数为1～8。读模型应分页而非硬砍整个玩家的槽类型／总格数；渲染修改遵循真实组内位置和 `canToggleRendering`，不更改功能／外观库存。
- JEI `.456` 的固定启动／重启源码没有对所有 runtime 回调保证 player／connection 已就绪；查询候选已补“等待客户端环境”与真实桥失败的区分。该结论是静态核对与防御性接线，未复现启动失败、未证明运行兼容。

### 客户端 Runtime 首批纵向行为

原客户端代理取得6片行为RED→GREEN：两布局外部实例的空白消费／局部坐标／EDIT隔离、实例隐藏寿命撤销、取消后匹配释放、TEXT独占键／字符、增量可用性休眠恢复，以及分享省略类型报告。日志前缀 `D:\Temp\latticeui-issue20-client-`，逐片记录见本机 `/tmp/opencode/issue20-client-vertical-slices-handoff.md`。

受影响范围最终回归（layout、SharedOverlayHostRouting、ClientModuleRuntimeRouting、ClientModuleAvailability）：**169 discovered／165 passed／0 failed/errors／4既有symlink skip**，退出0，日志 `latticeui-issue20-client-slice-regression.log`。这不是完整JUnit；当时尚未接入生产host，render、完整capture／tooltip、原生页仍未完成。共享dispatcher只在测试seam推进，暂停客户端事件尚未验收。

后续片7～14已闭合RED→GREEN：capture／drag／scroll、借用绘制与只读phase、提供者故障隔离、真实host内容Adapter、环境结束、裁剪、高层release及render中失效。GREEN14为14项通过；日志沿同一前缀。两个真实host现已接 `ClientModuleHostContent` 和完整目录，双host HIGHEST Pre及 `ClientTickEvent.Post` dispatcher均已落接线。新增KeyPressed当次局部pointer、availability非render advanceTick，以及tooltip屏幕坐标契约。

首次availability读取抛错影响host打开的RED15已由主代理修复，逐类型隔离、保留fatal抛出并限频记录；`test --tests '*ClientModule*Test'` 退出0，日志 `D:\Temp\latticeui-issue20-client-green15-cold-availability.log`。原生页面片仍在开发，GPU／Mixin实际应用与图形运行尚无新证据。

### 2026-10-26 补充证据

- 原生页面客户端片16～19已RED→GREEN，真实两host接入同步转场、installed-Screen hook、新host与新H输入屏障。无窗口回归 **184 discovered／180 passed／0 failures／4既有skip**，日志 `D:\Temp\latticeui-issue20-client-native-page-final.log`。不是Mixin实际运行、网络往返或GUI证据。
- 客户端片暴露的共享Menu服务端阻塞已用真实GameTest复现：旧H Retire误走真正Menu close，导致closed标记不可再绑定。修复为独立 `retireClientHost`，不移除closed检查、不重置真正关闭的Menu；同一有效Menu须正常新attach／新H。RED135项中新增回归失败，首次GREEN135通过，最终 **33 carried JUnit＋139 GameTest全通过**，日志 `D:\Temp\latticeui-issue20-host-retire-{red,green,regression}.log`。真实双宿主J2仍需用户验收。
- 独立作者例子已从非friend独立编译模块原样通过，实际发行jar及平台依赖全为jar，不引用本体源码／class目录或internal。日志 `D:\Temp\latticeui-issue20-author-example\compile-green.log`；只证明公开编译接入，不替代真实附属／GUI。
- JEI当次pointer／动态动作／host页面作用域测试 **2项通过**，日志 `D:\Temp\latticeui-issue20-jei-pointer-green.log`；没有真实JEI引擎或改键证据。
- Curios显式公共命令刷新／本地拒绝不自动重试 **2项通过**，日志 `D:\Temp\latticeui-issue20-curios-command-consumer-green.log`。原生只读展示目标的下一片已有4项／1 required failed行为RED；管理页可用性原因也有1项／1failed行为RED，均尚待GREEN。不能把这些准备中的切片计为全套通过。

## 尚未验收的门槛

- 两个真实宿主的实际客户端绘制、局部输入、焦点／捕获、tooltip、编辑隔离、运行期可用性及原生页面往返；无窗口测试与源代码接线不能证明实际Mixin／GL／网络运行。
- 命令与Curios目标自动化已有真实证据，仍需游戏内完整core-host→网络→目标→回执走查，不把command-only资格等同于库存访问。
- 附属 JEI `.456` 桥已在上述附属定点测试中实际编译；未启动图形客户端。反射合法性、原生查询对照／隔离／变更更新、typed renderer／改键及真实宿主往返仍待验证。装载或编译完成不等于这些功能通过。
- Curios显示／渲染控制已有真实目标／原生同步／codec证据，实际GUI仍待验证；不把只读显示与渲染控制当完整05已完成。
- 一次广度复审、两轮原代理定向核验及第二轮修复后的最终完整自动化／发布物／专服检查均已通过；代码候选完成不等于下列客户端验收完成或任务结案。
- GUI、缩放、焦点／改键及双客户端由用户自主验收，代理不截图或操作游戏代验；没有运行的版本／组合不入支持名单。

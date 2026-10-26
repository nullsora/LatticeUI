# Issue 20 实现复审与裁定

日期：2026-10-26。状态：**一次广度复审＋两轮同代理定向核验完成，两个代码阻塞均已修复；真实客户端待用户验收，未结案。**

## 输入与预算

- 本体固定点 `487db60640e16290cca14e852c53556488d36a2a`；附属固定点 `db34b9aa3427eaeafd5951db21c8b82dd174151e`。审查时HEAD仍为固定点，本轮实现全为WIP；审查输入包含tracked diff与untracked新增文件，不把空的三点HEAD差异当作已审。
- 冻结输入与hash清单：本机 `/tmp/opencode/latticeui-issue20-implementation-review/`，本体63文件、附属31文件。用户既有8份规划／领域改动、ADR0008和研究文件不属于本轮实现diff，保持原样。
- 一次广度复审由两独立轴并行组成：Standards `ses_e8902cbe4ffeawTR50TC7ic6ao`；Spec `ses_e8902cbd9ffe048ozS5XgO4CfB`。Standards按文档规则及12项smell baseline核查；Spec核查注册／设置／输入／生命周期／命令／JEI／Curios主路径，因步骤上限未完成逐项全部diff核对，不宣称逐行全覆盖。
- 后续仅复用同两位代理定向核验，最多两轮；保留以下原发现与裁定，不因修复清空后重审。

## Standards 原发现

- **S1／P2**：`ClientModuleHostContent` 的press/release/drag/scroll未传modifiers，runtime默认为0；真实Shift＋点击等操作不能抵达提供者。违反设计稿原始输入保留契约（广度时 `docs/extension-display-jei-interface-design.md:192`）。
- **S2／P2**：runtime只在模块bounds改变时退休按压，未可靠撤焦；窗口resize且左上锚定模块bounds不变时可保留捕获。违反设计稿及作者指南的resize取消规则（广度时设计稿`:199`、指南`:179`）。
- 无足证额外smell发现；未发现本体目标专用逻辑、附属私有旁路或第二库存FIFO。

## Spec 原发现

- **P1／P2**：resize后TEXT焦点存续，后续E等键仍进入旧搜索实例，违反设计稿`:199`的取消焦点／tooltip／按压／捕获要求。
- **P2／P2**：真实鼠标输入modifiers恒为0，搜索框Shift＋点击无法扩展选择，违反设计稿`:192`。
- 未确认额外范围扩张；真实GUI／JEI人工验收门槛属于已记录待验项，不作为新推断代码缺陷。

## 主代理裁定（保留历史）

| ID | 对应原发现 | 裁定 | 理由 | 修复／定向核验 |
| --- | --- | --- | --- | --- |
| I20-R01 | S1、P2 | **BLOCKER → 代码层已修复** | 复核真实host共用适配器后确认四类指针事件未传修饰键；是公开Interface实际行为缺陷，不是仅测试fixture缺项。 | 第一轮两轴均确认收敛；实际平台窗口输入仍待用户验收。 |
| I20-R02 | S2、P1 | **BLOCKER → 代码层已修复** | 复核runtime后确认几何差异只退休按压、未撤焦；相同bounds无法识别resize。必须在实际resize边界取消输入且保留实例寿命。 | 第一轮Spec确认无焦点捕获通知残留；第二轮补通知与副作用守卫，两轴均确认收敛，保留人工门槛。 |

目前是2个独立阻塞（两轴各报告2项，指向相同两处问题），不是4个不同缺陷。此记录不替代用户真实客户端验收，也不自动结案20／05。

## 第一轮修复与定向核验

原客户端实现代理 `ses_e8e678405ffeWyKbklYa40Qbdb` 完成首轮修复：共同adapter逐事件采样左右Shift／Ctrl／Alt／Super；Screen init／resize HEAD及两host几何入口显式取消，不依赖bounds变化。保留实例、退休匹配释放，以CANCELLED撤焦。未将macOS Super改写为Ctrl，也未凭物理键臆造Caps／Num切换态。

- 行为RED：6 discovered／4 failed（两LayoutKind各两条失败），日志 `D:\Temp\latticeui-issue20-client-review-r01-r02-red.log`。
- GREEN：16／16；受影响回归252 discovered／248 passed／0 failures/errors／4既有symlink skip，日志同前缀 `green.log`、`regression.log`。
- 原冻结广度输入保留；精确增量与当前hash另存 `/tmp/opencode/latticeui-issue20-implementation-review/targeted-round-1/`，不覆盖旧发现。

### Standards 第1轮

同代理确认R01、R02代码层通过，新增findings为0。四类pointer逐事件mask及两布局、左右键解码有覆盖；真实init／resize与两host边界有接线。只读核对增量与日志，未运行真实客户端，不证明weaving／窗口／GL。

### Spec 第1轮

同代理确认R01收敛，R02部分收敛，但保留残留P2：`ClientModuleHostContent.geometryChanged()`只调用`cancelInput()`，后者不发送`invalidated`；不请求焦点的捕获者收不到FocusChanged，bounds不变时也收不到GEOMETRY_CHANGED，而匹配释放被宿主消费。遵循作者指南用失效回调清理局部`pressed`的提供者因此可能永远保留旧按压。当前TEXT测试未覆盖此分支。

### 主代理第1轮裁定

- 接受R01修复，保留人工输入验收门槛。
- 接受Spec所述R02残留为**原BLOCKER未解决**，不另增独立发现数量，不以Standards无发现覆盖Spec发现。已复核公开`invalidated`与取消契约；交原实现代理补无焦点捕获的真实host-content RED→GREEN，随后复用原两轴做第2轮定向核验。
- 首轮修复后完整验证曾退出0：本体360 discovered／356 passed／4既有skip＋139 GameTest；附属16 JUnit＋11 GameTest；固定12-mod专服正常启动／停止；发行与独立作者编译通过。这些是**第二轮修复前**证据，不代表残留分支已被验证。

## 第二轮修复与定向核验

仍由原客户端代理修改3份文件：`ClientModuleHostContent`、`ClientModuleRuntime`与对应host-content测试。显式几何边界先撤输入窗口／按压／捕获／焦点／tooltip，再向存活实例发送`GEOMETRY_CHANGED`，不依赖焦点或bounds变化。通知期间禁止保存、命令、开页、排队新能力探测及递归内容失效；取消防重入，异常走既有provider隔离。普通frame／wait取消不反复发送失效，不重建实例。

- RED：8 discovered／2 failed，新增两LayoutKind无焦点捕获用例均失败。GREEN：18／18；核心定点254 discovered／250 passed／4既有skip；JEI直接消费者10／10。日志前缀 `D:\Temp\latticeui-issue20-client-review-r02-round2-`，后缀为`red.log`、`green.log`、`regression.log`及`regression-jei.log`。
- 第二轮精确增量与hash另存 `/tmp/opencode/latticeui-issue20-implementation-review/targeted-round-2/`；所有早期冻结输入、失败、报告与裁定保留。

### Standards 第2轮

R01保持通过；R02残留已解决，新增findings为0。本轴明确承认第一轮遗漏KEEP无焦点捕获分支，不撤销Spec有效发现。确认取消通知顺序、回调副作用守卫、防重入、异常隔离及两布局回归覆盖。

### Spec 第2轮

R02代码层收敛，残留／新增阻塞为0。确认无焦点捕获者得到通知、不变bounds亦清局部输入、匹配释放仍消费、实例代次不变；新通知不能授权保存／命令／开页或重新取得旧捕获。

### 主代理最终代码裁定

- 接受两条代码修复；本轮实现已无已知未解决的代码BLOCKER。预算止于一次广度复审、两轮原代理定向核验，未另开全面扫描，亦不宣称全部diff逐行覆盖。
- 两轴均只读审查定向增量和日志，未自行运行真实客户端；主代理实际重跑[最终完整验证](issue-20-extension-display-actions.md#最终自动化与产物)，本体362 discovered／358 passed／4既有skip＋139 GameTest，附属16 JUnit＋11 GameTest均通过，专服／发行审计／原样独立作者编译通过。
- 源码、无窗口／ASM契约及专服测试不证明客户端Mixin weaving、GL、窗口输入、实际JEI引擎或网络页面往返。用户验收与正式支持名单仍保持未验，不自动结案20、附属02／03或完整05。

# Issue 20：公开模块接入、显示／命令联动与客户端改进

记录范围：2026-10-25～2026-10-31。**本体20、附属02／03按用户2026-10-31的明确决定结案。** 本文合并原公开接入验证、实现复审与UI改进三份记录；以下历史测试数字、候选hash与阶段限制均保留其原始时间含义，不冒充当前产物。

## 结案范围与保留边界

- 交付公开模块定义／声明设置、两宿主显示与局部输入、生命周期、原生页面转场、服务端命令协调，以及真实附属JEI浏览与Curios显示／允许的渲染控制；关闭、hover、四款变体、namespace tab和公开占用避让已落实现。
- 用户已自主使用独立客户端比较本体、本体＋附属、再加入MezzConfig＋JEI的组合，并操作两侧翻页条避让。代理没有启动或操纵图形客户端，也没有将用户未逐项回报的改键、非物品ingredient、GL或双客户端检查补写为已通过。
- 本轮结案是用户接受上述功能交付的决定；[客户端清单](../../../latticeui-compat-1.21.1/docs/verification/issue-20-client-checklist.md)保留未逐项记录的项目作为回归参考，不伪造执行记录，不扩大独立查询的版本／平台支持声明。01已确认的缺目标组合验收调整仍有效。
- 附属04已经合并到05，不单独标完成。完整05包含真实功能／外观Slot取放、缩减物品处理、来源及库存生命周期，仍未完成；本体21／22不随本票结案。
- JEI翻页条受阻后的重排性能问题单独交给用户在JEI上游修复并提PR，不作为本轮已解决能力。左右侧共用同一备用搜索，先前左侧样本不代表右侧不会慢。交接文件为本机`/tmp/opencode/latticeui-jei-upstream-handoff-20261031.md`；定位证据见[固定JEI研究](../research/jei-native-render-and-layout-cost-20261028.md)及该交接引用的独立回放。
- 本体F8、占用缓存和附属自身extra-areas计时保留；注入JEI内部的五个性能Mixin、插件、包装器、专用测试及八个stage已删除，不为删除另加测试。未实施附属性能算法替换，也没有恢复外部性能探针。

## 交付的Interface与交互契约

### 公开模块与真实消费者

- 公开类型标识、布局上下文、实例数量规则、每变体尺寸规则、声明设置及绑定实例的设置端口。外部namespace没有特权，不取得本体内部布局会话、私有反射或第二套库存授权。
- 实例query原文随布局保存／分享；Enter或普通失焦提交。页码、焦点、caret、选区和未提交草稿只属于运行期。背包与公共叠加层独立，多实例不串状态；导入仍校验布局种类。
- 两宿主经共同host-content／runtime接入模块绘制、局部命中、焦点／捕获、tooltip、编辑隔离、可用性休眠与恢复。首个availability异常逐类型隔离；隐藏、退休、几何变化和环境结束撤销旧输入，不回放迟到结果。
- H为轻量宿主资格，需要库存时才晋升E；Click与Command共用S及唯一生产FIFO／in-flight。command-only不创建平行库存bank。服务端检查真实发送者、Menu、目标和参数，客户端显示不代表权限。
- 原生页面返回必须绑定新的有效host／H，不能仅凭旧parent Screen延长访问。旧H退休不再误走真正Menu close；真正关闭的Menu仍不可重新绑定。
- Curios复用真实玩家的原生handler、类型顺序与每页最多48的组织，不截断整个玩家总槽数；功能／外观fallback及active/render/toggle状态分开。SET只设置明确期望renders并走上游同步，可能已应用的异常要求刷新、不自动重试，不包含真实Slot取放。
- 附属只消费本体公开Interface。JEI固定版本的独立查询桥仅位于附属客户端，不改原侧栏文本／分页／焦点，不复制搜索引擎；等待客户端环境与真实桥失败分开，失败不每帧重试。

### UI改进

- 普通USE态没有有效局部操作时，同一次Esc／库存关闭键交给原生onClose，不额外吞键，不合成第二次输入，也不用setScreen(null)绕过Menu关闭。
- 搜索框Esc撤焦但保留文本，Enter提交并撤焦；TEXT态库存E按文本编辑规则处理。默认右键须在完整搜索栏内按下并合法释放才清空、取得焦点并归零caret／选区，移出或owner取消不得复活旧clear。
- clear通过平台公开Options／KeyMapping读取当前唯一`key.jei.clearSearchBar`绑定，保留KEYSYM／SCANCODE／MOUSE、解绑和modifier语义。缺失／重复不回退默认右键；Mac Control使用Super，其他平台使用Ctrl，不OR混用，不凭Windows测试声明Mac已验。
- 每个DisplayVariant拥有Fixed或Resizable规则，不再二选一。单一形态隐藏chooser；同规则切换保持外框，不同规则先clamp、按step对齐并整体校验，失败原子保留，不偷偷移位。同bounds变体变化也撤旧输入／tooltip，不重建实例冒充取消。
- JEI四款为compact_top／compact_bottom／roomy_top／roomy_bottom，默认compact_top。宽松导航行贴外沿、搜索独占内侧行；绘制、分页、滚轮、hover、tooltip与命中共享布局，保留真实ingredient尺寸，不强制16px或缩放renderer。容量变化clamp页码，不改query。
- namespace按公开definition id分组，只读固定`screen.<namespace>.module_tab`翻译键，缺失回退namespace；不增标题注册、不读取ModList显示名。tab／滚动状态不持久化，不重建模块，整组不可用仍显示原因。
- 本体被动发布当前Screen／owner thread／live host的不可变占用，含真实外沿、管理／就地面板及确定性弹层，不含隐藏记录、tooltip或cursor。附属经公开IGlobalGuiHandler追加向外取整的新Rect2i，不复用可变原生对象、不查询引擎或扩反射桥。
- 占用避让不承诺原JEI搜索栏、配置按钮、滚动条任意位置都能搬移；空间不足遵循原生规则。拖动期间发布已提交区域，真实变化仍刷新，不延迟授权、恢复或业务库存操作。

## 最终自动化与产物

2026-10-31结案前按当前源码串行重新验证，均取得真实退出0：

- 本体`clean fullCheck test --rerun --offline --no-daemon --console=plain`：446 discovered／442 passed／0 failures/errors／4既有Windows symlink skip；139 GameTest started／complete，required／optional failures均0，发行隔离检查通过。
- 附属`clean build test --rerun runGameTestServer writeCompatRuntimeArtifacts generatePomFileForMavenJavaPublication --offline --no-daemon --console=plain`：38 JUnit通过、无failure/error/skip；11 GameTest started／complete且全部通过。
- 实际jar的目标／测试／fixture隔离、common-client链接、附属仅消费public Interface、POM及runtime-artifacts hash核对通过。已删除的JEI内部探针、插件、包装器和stage未进入发行物；没有新增“删除守卫”测试。
- 本轮日志：`D:\Temp\latticeui-issue20-close-core-20261031.log`、`D:\Temp\latticeui-issue20-close-compat-20261031.log`。报告、GameTest新日志、发行审计与hash清单在本机`/tmp/opencode/latticeui-issue20-close-20261031/`的`final/`、`final-validation.json`、`release-audit.log`及`runtime-artifacts.json`。没有启动图形客户端或把旧专服／作者示例编译算作本轮重跑。

本轮产物SHA-256：

- `latticeui-1.21.1/build/libs/latticeui-1.0.0.jar`：`c2da46169d6521e4da6a57d0fc95589c1d7c23b9558a8f4fbd6231be10e950ab`。
- `latticeui-compat-1.21.1/build/libs/latticeui_compat-1.0.0.jar`：`aba55b65315e2089fb6ac8bd5ada48acd0db4357770ad11d874405bd3f9777a6`。

已有最近证据：2026-10-30删除外部探针后，两仓`clean build --offline --no-daemon --console=plain`成功；本体446 discovered／442 passed／0 failures/errors／4既有Windows symlink权限skip，附属38 JUnit全通过。实际jar无旧探针、插件、包装器或八个旧stage。证据在本机`/tmp/opencode/latticeui-remove-external-probes-20261030/final-summary.json`。

### 历史完整验证（各阶段单独解释）

| 阶段 | 本体JUnit（发现／通过／skip） | 附属JUnit | GameTest | 证据目录／日志 |
| --- | --- | --- | --- | --- |
| 2026-10-26公开接入第二轮修复后 | 362／358／4 | 16通过 | 139／11通过 | `/tmp/opencode/latticeui-issue20-20261026/final-verification/`；`latticeui-issue20-{core,compat}-final-full-check.log` |
| 2026-10-26客户端订阅器修复 | 本体产物未变，不重计 | 17通过 | 附属11通过 | `/tmp/opencode/latticeui-issue20-client-subscriber-20261026/`；`latticeui-issue20-client-subscriber-full-check.log` |
| 2026-10-27 UI首轮候选 | 393／389／4 | 22通过 | 139／11通过 | `/tmp/opencode/latticeui-ui-polish-20261027/final-{core,compat}/` |
| 2026-10-28 UI三条阻塞修复后 | 393／389／4 | 38通过 | 139／11通过 | 同目录`final-reviewed-{core,compat}/`及`final-reviewed-validation.json` |
| 2026-10-29完整F8候选（外部探针删除前） | 446／442／4 | 46通过 | 139／11通过 | `/tmp/opencode/latticeui-f8-events-20261029/final-validation.json`；此处46项不代表当前数量 |

四项skip均为已有Windows symlink权限assumption，不计通过；未将中断、环境失败、编译错误或解析脚本失败算作行为RED或完整成功。GameTest须有真实started／complete及required／optional零失败，不用退出0或旧latest.log替代。

- 历史最终本体`fullCheck test --rerun --offline --no-daemon --console=plain`与附属`clean build test --rerun runGameTestServer writeCompatRuntimeArtifacts generatePomFileForMavenJavaPublication --offline --no-daemon --console=plain`均在对应阶段取得真实退出0。
- 2026-10-26及UI修复后的固定全量专服`runServer -Pcompat_load_check=true --no-configuration-cache --offline --no-daemon --console=plain`有12个正确mod身份、localhost随机端口、Done及正常停止。四条既有BD loot缺失物品错误与旧记录一致，不声称零日志错误、已修上游或完成缺目标矩阵。
- 发行jar／POM／common-client隔离、附属public引用、runtime hash以及未打包目标类／JUnit／GameTest／fixture均已在相应阶段核对。Fixed／Resizable、variantId、四变体和module_tab资源存在，旧FootprintSpec.Variants不在UI候选jar中。
- [作者指南](../extension-author-guide.md)两份原样Kotlin示例以实际jar独立编译，无friend、本体源码或class目录依赖。日志为`D:\Temp\latticeui-issue20-author-example\compile-final.log`、`compile-ui-polish.log`及`compile-ui-polish-post-review.log`，分别对应不同候选，不重复算运行验收。
- 历史产物hash：公开接入本体`f0c2930b…`／附属`3d7f9c0f…`；客户端订阅器修复附属`8d103be2…`；UI修复后本体`9819c0da…`／附属`a3484bdf…`。完整hash与大小保存在上述原始验证目录及附属历史记录，不作本轮发行身份。

## 实现复审与裁定历史

### 公开接入轮：一次广度、两轮原代理定向核验

固定点为本体`487db606…`、附属`db34b9a…`。审查输入包含WIP与新增文件，排除原八份规划／领域、ADR0008及原研究；冻结文件／hash在`/tmp/opencode/latticeui-issue20-implementation-review/`。Standards与Spec独立审查，后者受步骤上限未逐行覆盖全部diff，不宣称全面覆盖。

| 裁定ID | 原发现 | 根因与裁定 | 收敛过程 |
| --- | --- | --- | --- |
| I20-R01 | Standards S1、Spec P2 | 实际host指针事件未传modifiers，BLOCKER | 第一轮逐事件保留真实左右修饰键，两轴确认解决；不改写Mac Super或臆造锁定状态 |
| I20-R02 | Standards S2、Spec P1 | resize只依赖bounds差异，焦点／捕获残留，BLOCKER | 第一轮取消后仍漏无焦点capture失效通知；第二轮先撤输入窗口再发GEOMETRY_CHANGED，两轴确认解决 |

- 第一轮行为RED为6发现／4失败，GREEN16／16；回归252／248／4skip。Standards曾认为R02收敛，Spec指出KEEP无焦点capture收不到取消通知；主代理接受为原BLOCKER未解决，没有删除发现或增算独立根因。
- 第二轮只改host-content／runtime及相应测试：RED8／2失败，GREEN18／18，核心回归254／250／4skip，JEI消费者10／10。取消防重入，通知期间不允许保存、命令、开页、重新探测或取得旧捕获，不重建实例。
- 两轮冻结增量、hash、失败与报告分别在`targeted-round-1/`和`targeted-round-2/`；日志前缀为`D:\Temp\latticeui-issue20-client-review-`。Standards承认第一轮遗漏，不以某轴无发现覆盖另一轴有效发现。最终代码阻塞为0，不把审查本身说成客户端运行证明。
- 用户随后报告真实KFF订阅器装载异常C20-R01，附属仅移除Kotlin object订阅函数的`@JvmStatic`，真实EventBus注册RED→GREEN，订阅与enqueueWork时序保留；复用原Spec作单条定向核验，未重开广度。原始崩溃、回归和17项完整结果见[附属记录](../../../latticeui-compat-1.21.1/docs/verification/issue-20-display-actions.md#客户端实测装载崩溃与修复)。

### UI改进轮：独立复审发现与主代理裁定

固定点为本体`bee645d9…`、附属`098c100…`。冻结本体40／附属17个文件于`/tmp/opencode/latticeui-ui-polish-20261027/candidate-review/`；两轴独立审查全部57份文件。修复后`targeted-1/`为本体40／附属19文件；本体源码未变，附属增加真实共同host-routing回归。

| 原ID | 裁定与根因 | 修复／保留记录 |
| --- | --- | --- |
| STD-01、SPEC-01 | 同一BLOCKER：同步invalidateContent使真实runtime丢弃焦点回复 | Enter经宿主确认撤焦后提交一次；clear确认取焦后再失效内容，不放宽权限屏障 |
| STD-02、SPEC-02 | 同一BLOCKER：翻页按压持有每tick过期的Ready身份 | 改用稳定UI手势资格，正常跨tick释放有效；query／几何／variant／runtime失效仍取消，不复用旧typed条目 |
| SPEC-03 | BLOCKER：owner取消并消费release后残留clear意图 | 新press先退休旧意图；实际host取消与后续无关手势不拼成旧clear，不按tick清账 |
| STD-03 | 非阻塞维护建议：draw与tooltip重复寿命校验 | 局部复用currentDrawing校验闭包，不扩通用框架；同批已处理 |

共三条阻塞根因，不把跨轴重复算成五条。focus RED8／8失败→8通过，navigation RED12／4失败→12通过，cancellation RED16／4失败→16通过；含中断前日志均保留在`review1-before-quota-resume/`和`review1-final/`，没有追认中断成功。

修复经真实`ClientModuleHostContent/Runtime`验证，test-only RealClientHost与JeiBrowserHostRoutingTest不进入发行物，不作为作者SDK。主代理批量修复后复用原两轴第一轮定向核验，均确认原阻塞解决、无相关新阻塞；报告为`review-{standards,spec}-targeted-1.md`。未再开广度，也未宣称纯fixture证明GL／织入或窗口输入。

## 分片证据索引与失败记录

- 公开定义／设置：`D:\Temp\latticeui-issue20-layout-*.log`及`/tmp/opencode/latticeui-issue20-20261026/`。RED1～9、泛型编译错误、参数错误和旧1025项上限测试纠正均保留；最终布局子集152／148／4skip，不混作完整JUnit。
- 客户端Runtime片1～19：`/tmp/opencode/issue20-client-vertical-slices-handoff.md`及`latticeui-issue20-client-*.log`；局部输入、TEXT独占、capture／clip／tooltip、availability及原生页转场逐片RED→GREEN。169／165／4skip与184／180／4skip均为子集。
- 旧H误关Menu的真实GameTest：`latticeui-issue20-host-retire-{red,green,regression}.log`；新增回归先失败，后33 carried JUnit＋139 GameTest通过，未撤真正关闭检查。
- 附属query设置、Curios真实handler／renders／分页与命令：见[附属阶段记录](../../../latticeui-compat-1.21.1/docs/verification/issue-20-display-actions.md)。泛型及fixture未声明网络通道不是行为RED；采用官方mock连接后才取得真实目标断言失败，不改上游检查。
- UI变体片A：`phase-a/`及`latticeui-ui-polish-variants-*.log`；可调尺寸与跨规则变体两个真实RED→GREEN，临时settings revision测试错误单列；157／153／4skip与附属17项仅为当时子集。
- 客户端片B：`phase-b-before-quota-resume/`、`phase-b-final/`及`latticeui-ui-polish-client-*.log`。名为geometry-green的第一次运行实际28／3失败，未按文件名认成功；后28项通过。EDIT／USE前提、Kotlin默认参数ASM与release lambda调用图检查纠正保留原失败。namespace tab为4项RED后GREEN22项；最后client/layout393／389／4skip不是GT运行。
- JEI片C：`phase-c-final/`及`latticeui-ui-polish-jei-*.log`；hover、variants、layout、search、clear、extraareas、lifecycle均有编译成功后的断言RED与GREEN，最终22项通过。固定行为核对在`/tmp/opencode/latticeui-ui-polish-20261027/jei-pinned-semantics.md`，静态主源不当作实机证据。
- 完整验证、专服清单解析曾误匹配后续(server)行或要求零ERROR；解析失败保留，后仅只读核对原成功日志与既有BD错误，没有重跑成功服务端冒充新构建。首轮、修复后及F8阶段证据各自分目录保存。

## 结案后的跟踪

本体20与附属02／03完成字段以2026-10-31用户决定为准，Status保留原triage分类；不自动启动依赖票。Curios完整05、本体21／22和额外版本／平台矩阵继续独立跟踪。未逐项回报的客户端清单保留为回归参考，不能据本票完成扩大运行白名单。

JEI上游性能修复与PR由用户另行推进；不在本模组恢复诊断Mixin或实施此前附属算法补丁。后续以交接中引用的固定原版jar、独立回放及左右导航受阻对照继续，不能把重建输入或独立JFR写成用户客户端现场栈。

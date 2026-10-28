# Issue 20：客户端反馈与显示变体／目录改进

日期：2026-10-27；更新：2026-10-28。状态：**本轮实现候选、完整自动化及独立复审已通过；3项阻塞已修复并经原审查者定向确认，真实客户端待用户验收，未结案。**

## 授权与固定点

- 用户反馈两项问题：普通GUI叠加关闭需多按一次Esc／物品栏键；JEI浏览缺少白色半透明悬停反馈。
- 用户授权三项改进：原JEI侧栏主动避让LatticeUI模块；浏览模块四个可调尺寸变体；添加模块按namespace分tab。
- 继续原地`main`，本体起点`bee645d9e7d38e8dfaf9268e1be0a5cc142d4ccb`，附属起点`098c100f1dd3f18a9875569a00fe87be5e631147`；复用原实现代理，Windows Gradle互斥。图形客户端仍由用户自主验收。
- 保留本体原8份规划／领域tracked改动，以及未跟踪ADR0008和研究文档，不混入本轮提交。原tracked diff SHA-256为`d6e8183dae84aa10369264460e4f10c9dd3953990038c43ff51afc4d2b84a3e3`；完整基线记录在本机`/tmp/opencode/latticeui-ui-polish-20261027/baseline.json`。
- 不扩做真实Slot、Curios取放、材料源或配方填充；不改变服务端库存授权／FIFO。当前候选开发期允许更新公开声明，不建立旧接口或旧布局迁移层。

## 已确认的交互与Interface约束

### 关闭与搜索

用户要求按固定JEI行为核对，而非直接采用“搜索Esc全局关闭”。固定19.69.0.456源码／字节码核对结果：聚焦搜索框时Esc先关闭补全或撤焦，不清文本、不调用Screen.onClose；库存键按文本编辑规则处理。默认右键清空（绑定可改），完整搜索框内按压、捕获、范围内释放才执行；清空后取得／保持焦点，caret和选区归零。静态证据见本机`jei-pinned-semantics.md`，不是运行通过声明。

本轮只去除无有效局部操作时的额外吞键，不破坏真实焦点／弹层／编辑取消。原生onClose仍拥有Menu关闭，禁止合成第二次按键或以setScreen(null)绕过生命周期。附属没有现成补全UI，不借本片扩做补全系统。

原JEI公开`IJeiKeyMappings`虽不提供clear-search getter，但固定平台公开`Options.keyMappings`与`KeyMapping.getName/getKey/getKeyModifier/isUnbound`可读真实`key.jei.clearSearchBar`绑定。本轮采用此窄Adapter：每次输入读取当前唯一绑定，本模块检查完整search hover；缺失／重复／解绑不匹配、不偷偷回退默认右键，不修改原绑定/context。保留KEYSYM／SCANCODE／MOUSE类别；CONTROL在Mac使用Super、其他平台使用Ctrl，不能OR混用。指定modifier允许额外修饰键，NONE按平台Control／Shift／Alt检查而忽略锁定键。上述是pinned公开方法的静态可行性，仍需行为RED／GREEN和用户实机改键验收；不借JEI原生hover context或扩查询反射桥。

### 四变体与尺寸共存

- 每个`DisplayVariant`拥有一个`Fixed`或`Resizable`尺寸规则；模块声明变体列表与默认变体，移除旧的“可调尺寸／固定变体二选一”。单一形态只有一个默认变体，不显示无用选择器。
- JEI类型仍为一个：`compact_top`、`compact_bottom`、`roomy_top`、`roomy_bottom`，默认`compact_top`，共用当前可调范围。同规则切换保持外框；不同规则先计算合法候选尺寸并整体校验冲突，失败原子保留旧状态，不偷偷移位。
- 宽松型翻页行贴最外侧边界、搜索独占内侧一行。绘制、搜索框选择、分页、滚轮、hover、tooltip和动作命中共用一份布局计划；不固定16px ingredient、不缩放原生renderer。页码按新容量clamp，query不因变体切换改写。
- 客户端公开当前variantId；同bounds变体切换也撤销旧输入和tooltip，保持同实例，不通过重建冒充取消。复用布局variant／width／height字段并更新校验。

### namespace tab

- 用户最终简化：只读取固定`screen.<namespace>.module_tab`翻译键，不新增namespace标题注册、不自动对应ModList显示名；缺翻译回退namespace。
- 分组依据公开`ModuleDefinition.id`，不是旧built-in stableId或翻译后的显示名。其他namespace自动形成tab，不硬编码两类；元数据可见但不可用的整组保留tab与原因。
- tab／滚动位置只属于管理页面运行期；切换不重建模块或改布局设置，标题切换语言不改变分组身份。

### 原JEI避让

本体只提供当前有效Screen的只读占用几何，包含可见模块外沿、管理／就地面板及确定性弹层，不含隐藏／收起记录、tooltip或cursor；不泄露内部布局会话、不查询提供者或授予权限。附属通过公开`IGlobalGuiHandler.getGuiExtraAreas`追加区域，不扩查询反射桥、不反射本体内部。

固定JEI会比较extra-area集合并更新网格；搜索栏、配置按钮、滚动条不保证任意位置完全避让，不承诺整块侧栏自由搬移。空间不足遵循原JEI规则，不修改玩家保存的模块位置或侧栏query／焦点。

## TDD与复审

用户已确认测试路径：公开定义→真实布局会话／存取／分享；两宿主共用输入／管理面板；公开几何快照→真实JEI extra-areas Adapter；JEI绘制／输入同一布局计划。每片先实际行为RED，再最小GREEN；编译失败不当作行为RED。

实现候选完成后执行本轮一次独立广度复审，逐项保留发现／裁定，再至多两轮同代理定向核验；不沿用上一轮候选的“无阻塞”作为本轮复审结果。完整自动化、发行审计、独立作者例子编译及用户客户端清单将按新产物更新；未执行项目保持未验。

## 当前证据

- 固定JEI语义静态核对与资源键准备已完成；布局、客户端及附属JEI分片均已取得实际行为RED／GREEN。其后完整验证、复审发现与修复收敛记录依次列于下文。
- 以前362项本体JUnit、17项附属JUnit、139／11 GameTest属于旧候选，不计为本轮重跑结果。

### 分片A：可调尺寸显示变体

原布局代理`ses_e8e8481f3ffefzkP0LDa8MnhI1`交还候选。公开声明已改为每变体`Fixed／Resizable`，默认变体及namespace/tab-key只读属性已接入；按当前变体验证尺寸。同规则切换保持尺寸；不同规则先逐轴clamp，再以目标minimum为起点向下按step对齐，Fixed取固定尺寸；碰撞和保存仍走既有事务。

- 第一片实际RED为会话仍拒绝带变体的resize；第二片实际RED为跨规则切换没有保留合法候选尺寸。两片最小GREEN后，事务／注册／分享恢复继续回归。日志前缀`D:\Temp\latticeui-ui-polish-variants-`。
- scaffold首次编译失败／重试不计行为RED。第5片首次失败是测试错误地把临时settings revision当持久值，纠正后重跑，不把它改记为产品行为RED。
- `final-core-green.log`：157 discovered／153 passed／0 failures/errors／4既有symlink skip；main与GameTest源码编译通过，未启动GT。`final-compat-green.log`：17 JUnit全通过与main／GameTest编译通过。
- 证据另存本机`phase-a/`，不覆盖后续报告。客户端snapshot／属性UI／关闭／几何／tabs和附属四款仍待接线；旧客户端“所有非controls变体都含真实槽位”的断言需要按新增纯显示default变体更新，不宣称本阶段全客户端已过。

### 分片B：客户端接线（额度中断后继续）

原客户端代理`ses_e8e678405ffeWyKbklYa40Qbdb`在额度中断前已留下关闭、属性、同尺寸变体失效与几何切片。用户明确额度恢复后继续同代理，保留全部未提交源码和日志；恢复前核对无相关Java／Gradle进程，再授予该代理唯一构建令牌。

- 既有`client-close-red.log`为8 tests／8 failed，随后GREEN有成功终态；`client-properties-red.log`为4／4 failed，随后GREEN成功；`client-variant-red.log`为6／6 failed，随后GREEN成功。它们不是本轮最终全量结果。
- `client-geometry-red.log`为2／2 failed；名为`client-geometry-green.log`的首轮运行实际为28 tests／3 failed、BUILD FAILED，**没有因文件名是green就记为成功**。保留该失败，恢复后继续收敛，不覆盖或丢弃已有实现。
- 上述日志统一前缀`D:\Temp\latticeui-ui-polish-`，原样另存本机`phase-b-before-quota-resume/`；当时namespace tabs、几何剩余失败及客户端全回归仍待原代理交还。

额度恢复后的候选已交还：关闭GREEN45项、属性75项、same-bounds变体32项、占用几何`geometry-green-retry2.log`为28项、namespace tabs在4项行为RED后GREEN22项。几何中间失败分别为补充测试的EDIT／USE前提和Kotlin默认参数ASM调用路径，修正测试前提后通过，未弱化实际外沿或动态carried断言；另一次raw-key契约补测失败是Java编译后release lambda调用图检查未跟进，失败及重试保留，不追认为产品行为RED。

- 最后`client-regression-retry2.log`：393 discovered／389 passed／0 failures/errors／4既有skip，覆盖client与layout；附属`client-compat-regression-retry.log`为17 JUnit通过。它们不是fullCheck或真实GT运行。
- 生产installed-screen tracker实际接入全局raw RELEASE，GUI匹配释放先由Screen Pre消费，游戏内无Screen释放补清账；PRESS／REPEAT不清账。隐藏Add／Transfer不再吃不可见Esc，但有效保护编辑／局部操作仍保留；KEYBOARD未处理关闭键留给原生同一次事件，TEXT局部规则未改。
- 属性面板按当前变体同时提供chooser／尺寸，单变体隐藏chooser；snapshot发布`variantId`，同bounds变更经原有只读取消通知失效旧输入，factory／generation不重建。
- 公开`ClientHostGeometry.occupiedAreas(screen): List<HostGuiRect>`已接两host；数据是限定当前Screen／owner thread／live host的不可变缓存，getter不重算。细节与文件见本机`client-implementation-handoff.md`；结果存`phase-b-final/`，不覆盖额度中断前失败记录。
- namespace tabs固定读取module_tab键，无ModList／元数据注册；固定tab行与窄屏分页、每组runtime滚动均已接入。主代理补齐`client_missing`／`client_waiting`中英翻译。附属真实消费仍在下一片，未启动GUI或GT，未提交。

### 分片C：JEI四款布局、hover、搜索与extra areas

原JEI代理`ses_e8e811469ffeWVQHDDxLoIyyaU`交还候选并释放唯一Windows Gradle令牌；未改本体或Curios业务，未启动GUI／GT／fullCheck或提交。

- `JeiBrowserLayout`统一四款搜索、导航、目录与原生尺寸几何；宽松翻页按钮有实际press／release、取消及disabled处理，半透明白hover与tooltip／命中使用相同cell。未知variant不生成默认几何。
- Esc保留当前文本并撤焦；Enter提交后撤焦，失败不因随后失焦自动重试。clear每次输入读取平台公开真实绑定，保留扫描码／鼠标／modifier及Mac Super语义，缺失／重复／解绑不回退右键。原文query保存／分享规则不变。
- `LatticeUIJeiPlugin.registerGuiHandlers`登记公开`IGlobalGuiHandler`；`JeiExtraAreas`读取本体当前几何并向外取整，不依赖独立query可用性、不扩反射。搜索栏／配置按钮／滚动条仍受原JEI布局限制。
- slice行为RED（总数／失败）：hover9／1、variants1／1、layout10／1、search11／1、clear12／1、extraareas1／1、lifecycle12／1；均为编译成功后的实际断言失败，随后各片GREEN。layout首轮green失败与`green-retry`均保留。日志前缀`D:\Temp\latticeui-ui-polish-jei-`。
- `regression.log`及实际XML：22 discovered／22 passed／0 failures/errors/skipped；main及GameTest源码编译通过。原Curios、布局、KFF接线回归保留。新结果与全部失败／重试日志已存本机`phase-c-final/`；不是本轮GT、专服或图形客户端证据。

## 本轮完整自动化（候选冻结后）

候选冻结为本机`candidate-review/`：本体40文件、diff SHA-256 `299c36393b24877ffd95a98701fe0b51ccc64ed313a2afb705d74ff15fcba97f`；附属17文件、diff SHA-256 `b337f97841890d7276c849a085ef50d780f1296ff63e5686361d7f47d06a68fa`。包含本轮新文件，排除用户保护项；两仓固定点至HEAD没有新提交，因此审查使用固定点到允许WIP文件的diff，不使用空的三点HEAD diff。Standards与Spec独立并行只读审查，主代理串行持有Windows Gradle令牌；未并发构建。

- 本体`clean fullCheck test --rerun --offline --no-daemon --console=plain`，退出0。实际JUnit XML为393 discovered／389 passed／0 failures/errors／4 skipped，四项均为既有Windows symlink权限／Developer Mode assumption，不计通过。真实GameTest新日志有139 started／139 complete／全部required passed，required／optional failure均0；`verifyReleaseJar`通过。日志`D:\Temp\latticeui-ui-polish-final-core.log`。
- 附属`clean build test --rerun runGameTestServer writeCompatRuntimeArtifacts generatePomFileForMavenJavaPublication --offline --no-daemon --console=plain`，退出0。实际22 JUnit全部通过，无skip；真实GameTest为11 started／11 complete／全部required passed，无required／optional failure。Curios故障注入用例仍按设计记录`fixture readback failed after native setter`，不是未处理测试失败。日志`D:\Temp\latticeui-ui-polish-final-compat.log`。
- 固定全量专服`runServer -Pcompat_load_check=true --no-configuration-cache --offline --no-daemon --console=plain`，退出0。使用忽略的`run/loadcheck`开发世界，`127.0.0.1:0`，12个mod ID／版本匹配，有Done及正常停止；未操作生产存档。四条BD loot缺失物品错误与旧日志逐条一致（`rs_net_pathway`、`mana_pool_pathway`、`ars_source_pathway`、`schematicannon_pathway`），并未修复上游、也不宣称零日志错误。日志`D:\Temp\latticeui-ui-polish-final-loadcheck.log`。
- 本轮`audit-release.py`通过：无target／JUnit／GameTest／fixture打入发行物，common API不链接客户端或可选目标；附属仅引用本体公共Interface，POM不引入目标依赖；新Fixed／Resizable、当前variantId、四JEI变体及module_tab中英资源存在，旧FootprintSpec.Variants不在jar中。runtime-artifacts所记两jar hash与实际发行物相同。
- 独立非friend、仅jar作者探针`compileAuthorExample`原样编译两段当前指南示例，退出0。新日志`D:\Temp\latticeui-issue20-author-example\compile-ui-polish.log`及`probe-inputs-used.txt`记录实际jar和源hash，不读取本体源码／class目录、不设置friend paths，不沿用旧`compile-final.log`。
- 证据原样存本机`final-core/`、`final-compat/`、`final-loadcheck/`、`final-release-audit.log`、`compile-ui-polish.log`和`final-validation.json`。归档解析脚本首次误把后续`(server)`日志识别为mod，第二次又错误要求零ERROR；两次解析失败记录保留，改为仅解析Mod List并核对上述既有上游错误后通过，未重新启动成功的服务端冒充重试构建。

首轮未修复候选jar SHA-256（历史，不作为最终交付hash）：

- `latticeui-1.0.0.jar`：`9819c0daa9ee9ffef6bc605c33d3a4a0d71890b3ce1df0f4d1ca2f9906085138`。
- `latticeui_compat-1.0.0.jar`：`834bae26e64be963d67f520c04fbd151f99d97701a3e6899f3d3e624b220db01`。

上述不证明真实窗口输入、Mixin weaving、GL／改键、两宿主页往返／网络或完整JEI查询／侧栏隔离；这些继续按附属[客户端清单](../../../latticeui-compat-1.21.1/docs/verification/issue-20-client-checklist.md)由用户自主执行，正式独立查询运行支持名单仍为空。

## 独立复审发现与主代理裁定

本轮一次广度复审已结束，两轴分别独立审查全部57份冻结文件，不互读报告。Standards代理`ses_e82a9fef8ffedtPdXFVw7J1dFt`报告为本机`review-standards.md`，Spec代理`ses_e82a9fef5ffe2fmhLDr62TcUMj`报告为`review-spec.md`。下表保留原ID，不将两轴重复发现算成不同根因；首轮完整自动化并未覆盖这些实际宿主整合边界，不能用全绿拒绝发现。

### Standards

- **STD-01／原BLOCKER，第一轮已解决**：Enter／非空clear同步`invalidateContent()`撤销真实runtime的当前输入窗口，后续CLEAR／TEXT回复被丢弃；直接模块测试手动改焦点漏掉此问题。现以真实host dispatch/reply覆盖，不放宽失效后的命令／原生页面权限。
- **STD-02／原BLOCKER，第一轮已解决**：宽松翻页press持有每tick重建的typed result身份，正常跨tick release不翻页；现按稳定UI手势资格处理，仍取消query／几何／runtime真失效，不复用旧typed条目。
- **STD-03／原FOLLOW_UP，非阻塞，已局部处理**：draw与延后tooltip重复寿命校验，属Duplicated Code启发而非硬违规。已自然复用同一校验闭包，不扩建通用框架或新增验收。

### Spec

- **SPEC-01／原BLOCKER，第一轮已解决**：与STD-01同根因；真实host测试确认失败Enter经tick后不因普通失焦再次提交，未聚焦非空clear真正取得TEXT焦点。
- **SPEC-02／原BLOCKER，第一轮已解决**：与STD-02同根因；跨1～2个普通tick的合法prev／next成功，移出／disabled／resize／variant／runtime失效仍取消。
- **SPEC-03／原BLOCKER，第一轮已解决**：高层owner取消并消费release时，无焦点capture没有失焦通知，模块残留clear按压；曾使后续目录空白press→search release回放旧清空。现经真实host cancellation确认取消后新手势不清空，新的合法search手势仍可执行，不以每tick清账兜底。

三条根因交回原JEI实现代理分片RED→GREEN；完成后冻结修复增量，只复用上述同两轴代理定向核验，最多两轮，不增加新广度审查。修复涉及的最终自动化和发行物将重新验证；上一节hash仍标识首轮候选，不在代码变化后继续当最终结果。

### 第一轮修复额度中断与恢复

2026-10-28用户明确额度恢复后继续原JEI代理。恢复前确认无相关Windows Java／Gradle进程，未重复启动构建；保护项hash、两仓HEAD及空staging均与基线一致，再把唯一Gradle令牌交回原代理。

- 中断前`review1-focus-red.log`为8 tests／8 failed；`focus-green.log`及`focus-green-regression.log`有成功终态。`review1-navigation-red.log`为12 tests／4 failed，随后`navigation-green.log`成功。
- 当时尚无cancellation slice日志或第一轮最终全回归交还；不能凭前两片成功宣称3条阻塞已全部解决。既有test-only真实host适配器、测试与业务改动均保留，从原中断处继续。
- 上述日志前缀为`D:\Temp\latticeui-ui-polish-`，原样另存本机`review1-before-quota-resume/`；失败与成功日志不覆盖，后续重试另命名。

### 第一轮修复候选交还

原代理于恢复后交还候选并释放Gradle令牌。实际行为RED→GREEN：focus8／8 failed→8 passed；navigation12／4 failed→12 passed；cancellation16／4 failed→16 passed。`review1-regression.log`及实际XML为38 JUnit全通过，无failure/error/skip，main与GameTest编译通过，未启动GT。完整日志及XML另存本机`review1-final/`。

- Enter改为请求真实撤焦，由宿主确认的普通失焦通知提交一次；未聚焦clear在取焦确认后通知内容失效，不改core权限屏障。新增test-only Java `RealClientHost`直接组合生产`ClientModuleHostContent/Runtime`，两种LayoutKind观察真实live snapshot焦点和owner取消，不复制dispatcher、不反射、不增加friend paths，不作为作者SDK依赖。
- 导航不再持有短命Ready身份；按稳定query／几何／variant／runtime等UI资格处理当前有效结果，普通跨tick手势保留，真失效／范围外释放仍取消。
- 新PointerPressed先退休旧局部意图，不把取消clear与后续无关release拼接，不按tick清账。
- STD-03非阻塞重复也在同一局部自然消除：tooltip复用现有`currentDrawing()`校验，不新增框架。

以上是修复候选证据，原发现及BLOCKER裁定历史保留；接下来仅由原Standards／Spec代理定向核验，并重跑完整验证。此前首轮发行hash不因编译切片成功而自动成为修复后的最终hash。

### 修复后完整验证（2026-10-28）

第一轮修复冻结为本机`targeted-1/`，附带相对`candidate-review/`的repair diff：本体40文件、diff SHA-256 `e8efb02387b554977bfb1e32f90bdf760e9f61bb26bb8dd87910d7747551afbd`，生产／测试未变，仅两份文档更新；附属19文件、diff SHA-256 `441b32577c4d1bad7031a988b8b6e72e862b6da02911fe493a633510becbd3e2`，业务修复集中于JEI模块，新增共同host routing测试及test-only适配器。用户保护项仍未变。

- 本体再次串行执行同一`clean fullCheck test --rerun --offline --no-daemon --console=plain`，退出0；新XML为393 discovered／389 passed／0 failures/errors／4既有symlink权限skip，真实139 GameTest全通过且required／optional failure均0，发行包隔离通过。日志`D:\Temp\latticeui-ui-polish-final-reviewed-core.log`。
- 附属再次执行同一`clean build test --rerun runGameTestServer writeCompatRuntimeArtifacts generatePomFileForMavenJavaPublication --offline --no-daemon --console=plain`，退出0；新XML为38 JUnit全通过、无skip，真实11 GameTest完整通过、required／optional failure均0。日志`D:\Temp\latticeui-ui-polish-final-reviewed-compat.log`；历史22项结果保留，不与新增16项真实host routing混淆。
- 再次执行固定全量专服loadcheck，退出0；12个mod ID／版本与首轮完全一致，仍为`127.0.0.1:0`、Done、正常停止。四条既有BD loot错误逐条一致，无新增ERROR／FATAL。日志`D:\Temp\latticeui-ui-polish-final-reviewed-loadcheck.log`。
- 重新执行发行审计通过，额外确认公开HostGeometry在jar中且`RealClientHost`／`JeiBrowserHostRoutingTest`未进入发行物；附属main仍仅引用本体公共Interface。新runtime-artifacts hash与实际两jar一致。
- `compileAuthorExample`依重新生成的本体jar再次原样编译通过，日志`D:\Temp\latticeui-issue20-author-example\compile-ui-polish-post-review.log`，仍为独立非friend、仅jar、无本体源码／class目录；两段示例与指南逐字一致。
- 新证据独立保存于本机`final-reviewed-core/`、`final-reviewed-compat/`、`final-reviewed-loadcheck/`、`final-reviewed-release-audit.log`、`compile-ui-polish-post-review.log`、`final-reviewed-validation.json`，不覆盖首轮日志。验证结束时两仓所有实际文件与`targeted-1`逐项hash一致。

修复后发行jar SHA-256：

- 本体`latticeui-1.0.0.jar`：`9819c0daa9ee9ffef6bc605c33d3a4a0d71890b3ce1df0f4d1ca2f9906085138`，与首轮一致（本体源码未改）。
- 附属`latticeui_compat-1.0.0.jar`：`a3484bdfd2bc6a00e0d4f1c389ab8da75945869a81fbfdb180db5cd8bc4a0c1f`，取代首轮`834bae26…`作为修复候选。

Standards原审查者第一轮定向报告`review-standards-targeted-1.md`确认STD-01／STD-02解决，STD-03局部重复消除，同批取消修复无相关新阻塞；Spec原审查者`review-spec-targeted-1.md`确认SPEC-01／02／03全部解决，无相关新增阻塞。上述自动化是主代理实际重跑结果，不追记成审查代理自行运行，也不证明真实客户端通过。

### 主代理最终判断

本轮维持一次广度、一次批量修复及同两轴第一轮定向核验，未增加审查代理或重开广度。Standards为2项正确性发现＋1项非阻塞维护建议，Spec为3项发现；前两项跨轴重复，合计3条阻塞根因均已解决。原报告、裁定ID、失败和重试日志全部保留，无未解决BLOCKER或新增遗留维护项。

结合修复后真实host routing、完整JUnit／GameTest、固定全量专服、发行审计、独立作者编译及最终source/hash核对，主代理接受本轮自动化候选。提交仅纳入允许的本体40项／附属19项文件；原8份规划／领域tracked差异及ADR0008／research保留不混入，不推送。真实客户端验收仍未执行，不自动结案本体20、附属02／03或完整05，不扩做21、真实Slot取放或配方填充。

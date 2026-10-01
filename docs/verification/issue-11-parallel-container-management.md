# Issue 11：多个容器并行整理——已完成验收记录

任务：[11 多个容器并行整理](../../.scratch/latticeui-core/issues/11-parallel-container-management.md)；依据：[本体规格](../../.scratch/latticeui-core/spec.md)、ADR 0001～0004。固定基线：`2bd352ca00001ab6f356df4e63fcf8c8fbdd22bf`。

**2026-10-01：Issue 11 已完成。玩家先反馈原范围“验收项均无问题”，在角片修复及位置池 16 交付后又确认“无问题，可标记完成”；主代理接受最终人工验收，SPEC-1／SPEC-3 门槛均解除。既有限定核验及完整构建通过：JUnit 164 项（0 失败／错误、2 项既有权限跳过），GameTest 63/63。未提供的逐项操作、F8 数值或多人日志不补造；历史候选／待验收状态保留，不代表当前仍未完成。**

2026-09-30 的来源容量纠正已完成：删除人为 cap=3，覆盖全部 36 个直接来源槽，协议版本 3；当时最终 JUnit 156 项（0 失败／错误、2 项权限跳过）、GameTest 63/63。下文保留此前实施、复审及待验收状态的历史，不作为本轮新修复的验证结果。

## 已交付行为

- 复用同一个真实 `InventoryMenu`／鼠标持有物。不设独立人为并行配额，稳定 bank 池容量从原版 `Inventory.INVENTORY_SIZE` 推导，覆盖全部 36 个主物品栏／快捷栏直接来源槽。36 组 27 槽加原生 46 槽，共 1018 槽；末组首槽 991、末槽 1017，与模块排列和几何独立。关闭／复用不删除或重编号兄弟槽。
- 两个不同潜影盒和一个末影箱可同时 Ready；末影仍单实例，直接访问当前服务端玩家真实末影库。潜影各自写回绑定来源，潜影盒禁套娃规则及特殊 loot 来源拒绝不变。
- 菜单级 `MenuAccessController` 与逐 bank `BankSession` 分工。首次槽表确认独立于逐 bank Ready；pending、空及撤权 bank 不能取放，完整／差量／拒绝 resync 不泄露其内容，也不截断 Ready 兄弟。
- 每次 Click 使用有界、无重复、精确匹配全部 Ready 会话的完整 token 集合，涵盖原生槽、拖拽及扫描；集合的安全编码边界来自全部合法来源槽数，允许完整 36 token，不是独立产品配额。Ready／Close 单 token；State 携带被撤旧 token，Closed 仅 ack 指定 token。协议 registrar 为破坏式版本 `3`，拒绝旧三 bank 构建，双端必须使用相同实现，无旧协议兼容层。
- 来源按原槽／引用／数量核验；移动、替换或数量变化只撤相关访问，整体关闭／死亡／断线／资格失效撤全部。已授权原版操作在稳定 backing 上完成再解绑；一次操作可同时撤两个来源，不错误写回另一盒。
- 任一附加 bank 的 Shift 只回玩家 `9..<45` 原槽；原玩家 Shift／自动装备／合成回调保持，不猜测随身容器目标。
- 客户端保留全部活动 token及准确 pending／closing 屏障，一次一个 Open in-flight。Screen 用 `instanceId -> token／bank／kind／source` 显式绑定；重排不重建库存，结束／移除／收起只关闭所选模块，reset／import／removed 关闭全部。不自动恢复来源。
- 逐实例潜影标题／颜色／tooltip／绿来源标记；末影固定本地化标题和中性材质，物品图标仍由原版绘制，不染色。绘制几何只缓存实例色源，不缓存唯一全局颜色。
- Screen／服务端的人为数量拦截、status 8 和中英文 cap 提示已删除。非法来源、重复来源／已有末影、开关关闭、loot、不可用及布局无空间等真实拒绝原因仍明确反馈，Open 拒绝不携带兄弟 token。空闲位置池容量是本地位置偏好，不限制访问数量。
- 装饰角片仅裁剪侵入其他已提交可见模块占位的部分，包含仅对角接触或有正间隙的标题区域；不靠打开身份／绘制排序遮盖。非共享外沿、局部 UV／小数相位、槽材质与命中／碰撞不变；拖拽仍按已提交占位影响邻居，预览自身保持既有重叠语义。
- 潜影盒空闲位置池容量为 **16**，内存 MRU、载入和本地文件校验共用同一常量；超限只淘汰最旧位置，末影仍独立保留最后一个位置。位置池只含锚点与网格偏移，不授予访问、不生成活动模块、不随布局导出。

## 初次实施自动化证据（容量纠正前历史）

实施者全程前台 Windows 离线 Gradle，不建 worktree、不自行提交／推送；主代理在当前 `main` 提交代码候选和后续修复，不推送。日志在 `/tmp/opencode/`，实施记录为 `/tmp/opencode/issue11-implementation-2026-09-30.md`。下面定向测试是实施阶段历史，最终全量结果另见文末。

### 真实服务端物品交互会话

```sh
winpwsh -NoProfile -Command './gradlew.bat runGameTestServer --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

| 日志（前缀 `issue11-`） | 实际结果及覆盖 |
| --- | --- |
| `gametest-red-open.log` | 编译成功后的行为 RED：第二潜影来源 10 被拒绝。 |
| `gametest-green-open-regression.log` | 53/53；双潜影＋末影打开及原有安全／交互回归。 |
| `gametest-transfer-reuse-green.log` | 跨 bank 左右键、各来源组件及 cursor 守恒；关闭／复用第一 bank、兄弟 token／槽对象／内容保持；无 token 扫描拒绝。 |
| `gametest-pending-sync.log` | A Ready B pending 的完整／差量／拒绝 resync、空 bank 不可存储、替换 pending B／迟到 Ready 不影响 A。 |
| `gametest-token-isolation.log` | 两个真实 ServerPlayer 各开三访问；旧／部分／伪造／重复／过界／跨玩家集合拒绝，cap 与重复来源反馈不同。 |
| `gametest-shift-craft.log` | 各附加 Shift 只回玩家；原主栏／快捷栏 Shift、自动装备、真实合成材料／产物／回调保持。 |
| `gametest-source-isolation-green.log` | 58/58；来源拿取／Shift／数字／丢弃、同内容引用替换、末影数量变化及独立配置只撤相关。 |
| `gametest-two-source-swap.log` | 59/59；同次数字交换两个活动来源，两个撤权完成，第三 bank／cursor／槽对象及各组件保持。新增回归直接通过，不伪称 RED。 |
| `gametest-sibling-ender-swap.log` | 60/60；潜影来源数字交换入兄弟末影 bank 空格／有物格，真实物品守恒、兄弟 token 保持、最终 127 槽完整出站快照与原版预测菜单一致。新增回归直接通过。 |
| `gametest-candidate.log` | **60/60，BUILD SUCCESSFUL**；语义命名、注释／槽表测试机械收尾之后重新执行，包含既有 52 项。 |

两次早期测试夹具失败（EMPTY 组件访问不存在的槽、把原版拿取误写为保留原引用）已按真实物品语义修正，不计行为 RED；日志及说明保留在实施记录。预测菜单为真实原版 `InventoryMenu` 的本地镜像，不是实际客户端 Screen；GameTest 也不替代两位真实客户端专服验收。

### 已确认布局／客户端衔接回归

```sh
winpwsh -NoProfile -Command './gradlew.bat compileKotlin compileJava compileTestKotlin compileTestJava processResources test --tests com.nullsora.latticeui.client.CarriedContainerClientStateTest --tests com.nullsora.latticeui.client.InventorySlotDisplayTest --tests com.nullsora.latticeui.client.ModuleDrawingPlanTest --tests com.nullsora.latticeui.layout.ShulkerLayoutTest --tests com.nullsora.latticeui.layout.EnderLayoutTest --tests com.nullsora.latticeui.client.ManagementPanelTest --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

`issue11-targeted-candidate.log`：BUILD SUCCESSFUL，生产 Kotlin／Java、测试 Kotlin 实际编译；资源 UP-TO-DATE、测试 Java NO-SOURCE、指定 test 实际重新执行。读取本轮 XML：**65 项，失败 0、错误 0、跳过 0**，时间 `2026-09-30T10:09:17.899Z`～`2026-09-30T10:09:18.986Z`。

| 测试类 | 数量 | 重点 |
| --- | ---: | --- |
| CarriedContainerClientStateTest | 6 | 全部活动 token，多个 closing 准确 ack、失效不是 ack、旧 token 不删除新复用 bank、兄弟活动时不回无 token 点击。 |
| InventorySlotDisplayTest | 13 | 三模块显式首槽绑定全部 27 格，反序／拖动／变体／指定关闭／复用不串地址，标题不命中，未绑定视图不能发明库存。 |
| ModuleDrawingPlanTest | 18 | 两潜影 title／cell／border／drag preview 各自实例色源，末影中性，几何缓存与色源分离，原装饰边回归。 |
| ShulkerLayoutTest | 13 | 活动管理、本地位置池／持久化／无空间／导入授权边界。 |
| EnderLayoutTest | 7 | 单实例、独立最后位置／导入／reset／collapse 边界。 |
| ManagementPanelTest | 8 | 指定模块结束／编辑移除不关闭或移动兄弟，位置记忆规则保持。 |

新增绘制测试曾错误把相邻模块的中性侧边切片归入当前潜影顶边，`issue11-client-parallel-tint{,-diagnostic}.log` 保留诊断；只将断言筛选修正为真正的顶边 atlas 切片。`issue11-client-parallel-tint-green.log` 通过，未以修改产品代码掩盖失败。真实色彩、图标、tooltip、Screen 时序仍待玩家验收。`git diff --check` 已通过；本轮不是完整 build 或全 JUnit。

## 原玩家检查步骤（玩家已整体反馈通过，保留检查表）

2026-10-01 收到“验收项均无问题”及两张多模块截图；主代理按整体反馈接受原范围。下表保留原验收流程，不把这一反馈扩写成逐项操作、独立专服日志或性能数值。

准备生存玩家，携带分别重命名的红／蓝潜影盒及一堆末影箱；两个盒内放不同可核对数量的物品，真实末影库也放已知内容。准备第四个潜影来源、第二堆末影箱、可自动装备的装备和可合成材料。记录开始／结束的玩家物品、两盒组件内容、真实末影库和鼠标持有物；切勿只凭模块画面判断守恒。

| 编号 | 操作 | 预期／需要记录 |
| --- | --- | --- |
| P1 | 悬停直接主栏／快捷栏来源，逐次按可改绑 V 打开两盒＋末影；布局有空间时继续打开第四个及更多不同潜影来源，再尝试第二末影来源 | 每次分别显示正确 27 格与内容；没有三访问或其他独立数量拦截，容量覆盖全部 36 个直接来源槽。末影不复制，第二末影提示已有访问；空间不足明确提示布局无空间，不能伪称数量达到上限，兄弟保持。 |
| P2 | 左／右键在 A、B、末影及玩家栏往返，含半堆拿起、单个放置；持有物时结束一个模块 | 始终只有一个 cursor，总量守恒；各盒写回自身，结束 A 不归还／复制 cursor，也不影响 B／末影。 |
| P3 | 分别从三个附加模块 Shift；原主栏↔快捷栏 Shift、装备 Shift、合成 Shift | 附加 Shift 只回玩家，兄弟不接收；原路线、装备限制、材料消费／产物／余物保持。 |
| P4 | 将 A 移到快捷栏显式重新打开；数字键交换 A 来源与 B 来源；另一次交换 A 来源入末影空格／有物格 | 第一场景只撤 A／B，末影保持；第二场景只撤 A，末影及 B 保持，来源与交换出物品均守恒，预测画面最终正确，无串组件。 |
| P5 | A／B 来源分别拿取、Shift、数字交换、丢弃，换入同内容同类型物品；拆分／合并末影来源数量，或自动拾取合入 | 每次只撤相关访问，物品操作正常；不自动改绑或复活旧 token，兄弟可继续整理。保留末影来源拖拽取消／cursor 全保留并提示重拖的既有行为。 |
| P6 | 编辑拖动、变体切换、改变模块顺序，反复使用不同 GUI 缩放／奇数窗口；管理结束 B、编辑移除 A，再显式打开复用 | 源绑定不随顺序改变；全部 27 格绘制／悬停／点击／键盘目标一致，标题行不当槽；选定关闭／收起不扫兄弟，复用旧位置／bank 不操作旧来源。 |
| P7 | 红／蓝盒长名称 tooltip、带／不带标题；隐藏来源所属基础模块，再恢复 | 两盒标题／槽线／外沿各自原色，文字白色、物品图标不染色；末影中性固定标题；各来源绿背景绑定真实槽，隐藏来源无旧坐标标记。 |
| P8 | 高延迟下快速 Open／Close，关闭两个模块后开新盒；reset／import／整个 GUI 关闭，断线／死亡／切创造；缩窗使一个模块收起 | pending／closing 时输入屏障准确；迟到回执不关闭兄弟或新复用访问，无隐形可操作库存；整体生命周期结束全部；重开 GUI 仍须显式打开，不自动恢复。 |
| P9 | 独立开关两种服务端访问；两个真实客户端玩家在专用服务器各开两盒＋末影并同时整理 | 只撤对应类型；六访问、两份真实末影库、两份 cursor 和各来源完全隔离。提供客户端／服务端日志及实际操作结果。 |

上述手工场景不扩展为 Issue 12 的完整跨库存高级操作矩阵或 Issue 14 原 GUI 共存验收；保留已存在的拖拽／双击／非法来源／loot／未 Ready／预测同步回归。

## F8 实际客户端采样步骤与提交材料

玩家已整体反馈验收无问题，但未提交本票 F8 原始数值日志。以下保留采样说明，不代造样本，也不据此重新阻塞已接受的整体反馈。F8 记录完整宿主绘制 **CPU submission** 平均／最大值，以及已提交布局解析与位置候选评估各自次数／耗时及不重叠总和；不是 GPU 时间、FPS 或输入总延迟。

1. 固定设备、Java／模组构建、资源包／shader、GUI scale、帧率限制及物理窗口／GUI 尺寸；记录这些条件。管理面板状态、pointer／tooltip、玩家预览及物品内容也尽量保持一致。
2. 预热至少约 10 秒，先采基础背包稳定使用模式：F8 开始，保持窗口和布局不变约 20～30 秒，再 F8 停止。保存整行 `LatticeUI UI measurement [F8]`。
3. 打开两盒＋末影，确认三模块全部展开并真正可取放。两盒分别不同颜色／内容；注明每个容器非空堆数量和玩家栏内容。相同条件预热后，再采三容器**稳定使用**约 20～30 秒，cursor 尽量为空，不编辑／缩窗。
4. 单独采三容器**连续普通整理**约 20～30 秒：在模块间左右键拿取／放置及附加 Shift，记录大致操作序列及守恒结果。cursor 可有物，切勿把 cursor 图标并入库存堆数；不混入布局编辑或来源失效。
5. 如需评估重排，另录编辑模式拖动／变体样本，明确模式与操作；发生关闭／收起、窗口改变或面板打开的样本另记，不能冒充稳定画面。
6. 保存各段日志中的 `visible real slots`、`non-empty item stacks`、`cursor stacks (separate)`、`carried containers` 范围。最低三容器样本应确认实际展开数 `carried containers=3..3`；它不是配额。也可另录布局空间允许的更多容器样本，并注明实际数量。F8 已删除 `parallel candidate limit` 字段；库存槽数与非空物品堆数不同，cursor 单独记录。这些统计只在录制时执行一次可见槽扫描，不是默认多次全表扫描。
7. 对每段提供：客户端 `logs/latest.log` 的原始 measurement 行、采样时长／场景、硬件与上述显示条件、模块排列／物品堆数、是否打开面板／tooltip及是否存在卡顿／错误；必要时由玩家自行提供截图或录屏。多人验收另提供两客户端与服务器日志的相关时段。

稳定场景通常应复用布局几何，普通整理不应仅因物品变化不断重算布局；若布局 delta 增加，结合窗口／收起／编辑事件解释。不得把旧 Issue 06／材质票样本当作三容器性能，也不由 CPU 平均值推算 FPS。**性能记录用于发现绘制／布局开销，不用于未经用户同意重新设置低于来源容量的人为上限；本记录不宣称已测 36 容器真实性能。**

## 当前交付边界

- 独立广度复审、STD-3 修复及原代理第 1 轮定向核验、用户纠正的 SPEC-2 修复及原 Standards／Spec 代理第 2 轮限定核验均已完成；保留全部发现及裁定。不增加广度复审或重审已结案 Issue 10／旧 STD-1。
- 初次实施完整 build／全 JUnit／GameTest 结果作为历史保留；容量纠正后主代理已在协议版本 3 上重新最终全量验证通过。
- 主代理已接受玩家对原范围及追加修复的两阶段最终反馈；SPEC-1／SPEC-3 均不再阻塞，本票已 `Completion: completed`。不代填分项及 F8／多人日志；后续任务仅解除本票依赖，未自动启动。

## 固定基线复审发现及主代理裁定

比较命令：`git diff 2bd352ca00001ab6f356df4e63fcf8c8fbdd22bf...HEAD`；候选提交 `579b869`。2026-09-30 Standards／Spec 前台独立代理并行完成各一次广度复审，后续仅原代理定向核验。两轴结果分别记录，不把未发现代码问题等同于玩家验收完成。

| ID／轴 | 发现 | 主代理裁定及处理 |
| --- | --- | --- |
| STD-3／Standards | 新增 `onlyAccessToken()` 用 `singleOrNull()?.token ?: 0L` 将“没有访问”和“多个访问”混为同一零值，撤权断言因而不能排除多访问残留；旧单 token 点击拒绝也不能补足。非硬标准违规，属于具体测试风险判断。 | **BLOCKER → 已修，第 1 轮定向核验通过**：删除两份模糊 helper；21 处无访问直接断言集合为空，6 处单访问严格 `single().token`。不改变生产实现、夹具、操作、token 拒绝或库存断言。原 Standards 代理确认全部解决、无修复回归，主代理解除代码阻塞。 |
| SPEC-1／Spec | 本票第 16～18 项真实客户端、双真实客户端专服及绘制／布局测量未执行，最终 cap=3 尚无真实场景验收依据；GameTest 不能替代。未发现可证实的新代码错误或范围扩张。 | **BLOCKER（原结案门槛）→ 2026-10-01 主代理接受玩家整体反馈，解除**：先前要求玩家执行 P1～P9 与 F8；现玩家明确“验收项均无问题”。不把整体反馈写成逐项／数值日志，不以自动化代替该反馈；新增角片问题另记 SPEC-3，修复复验前仍不填 Completion。 |
| SPEC-2／用户纠正、主代理 | 初次实现错误地把最低三容器验收组合作为人为 cap。用户明确不允许该限制，容量至少须覆盖 36 个来源；规格 v0.4 已纠正，原代理初次复审所用规格不再作为 cap 的依据。 | **BLOCKER → 已修，第 2 轮限定核验及最终全量通过**：删除人为数量拦截、限制提示及 F8 candidate-limit 字段，bank／token 安全边界从 36 个合法直接来源槽推导。原 Standards 代理确认 STD-3 保持解决、命名和断言未退化；原 Spec 代理确认 SPEC-2 全部解决、无容量修复引入的可证实阻塞。主代理解除代码阻塞，保留 SPEC-1 玩家验收门槛。 |
| SPEC-3／玩家渲染反馈、主代理 | 带标题潜影模块的装饰角片会进入对角模块标题，出现与打开身份顺序有关；最小双模块及原 3×3 真实 plan／atlas 像素路径已重复行为 RED。 | **BLOCKER → 已修，限定核验、全量及玩家最终反馈通过**：角片避让全部已提交可见邻居占位，非共享边段、UV、色源及预览语义保持。两原代理未发现新增代码／安全阻塞；2026-10-01 玩家交付后确认“无问题，可标记完成”，主代理解除最终人工门槛，不以像素测试替代该反馈或虚构其操作细节。 |

广度复审汇总：Standards 1 项（最严重为撤权断言退化），Spec 1 项（最严重为尚未完成真实验收）。编号 STD-3 避开 Issue 10 的历史 STD-1／STD-2，不重新开启其后续建议。

SPEC-1 的 cap=3 描述保留为当时历史；用户纠正后不再等待“是否维持 cap=3”的裁定，2026-10-01 主代理依据玩家整体验收解除原门槛。SPEC-2 来自用户纠正，SPEC-3 来自玩家新发现，均不是新增广度复审发现。主代理对新发现／新授权重评已收敛的复审预算，本轮只复用原 Standards／Spec 代理对 `00f5fb0` 后的新角片／位置池增量做限定核验，不清空旧发现重审。

### STD-3 定向修复与核验

- 修复仅限 `gametest/EnderAccessGameTests.kt`、`gametest/ShulkerAccessGameTests.kt`；严格单访问断言同样适用于对应唯一 pending／Ready 夹具，无访问不再借单 token 拒绝推断。
- Windows 前台执行 `compileKotlin compileJava runGameTestServer --offline --no-daemon --console=plain`：`/tmp/opencode/issue11-fix-std3-gametest.log` 退出 0、**60/60，BUILD SUCCESSFUL**；`git diff --check` 通过。
- 原 Standards 审查 session 第 1 轮仅核验 STD-3、修复影响及撤权条件，确认操作／fixture／测试数量和其他断言未变、生产代码未变，没有新增问题。没有增加广度审查代理或消耗第 2 轮预算。
- 详细修复记录 `/tmp/opencode/issue11-fix-std3-2026-09-30.md`；SPEC-1 玩家验收门槛仍保留。

## 初次实施最终全量验证与候选交付（容量纠正前历史，2026-09-30）

修复及定向核验之后，在当前 `main`／主目录前台执行一次完整命令：

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 日志 `/tmp/opencode/issue11-final-build-2026-09-30.log`，退出 0、**BUILD SUCCESSFUL**；`test`、GameTest 与 jar 实际执行，不以定向结果代替全量。生产 Kotlin／Java 已在修复反馈轮编译，本轮 UP-TO-DATE；测试 Kotlin 实际编译，测试 Java NO-SOURCE。
- 本轮 JUnit XML 为 14 个套件、**154 项，失败 0、错误 0、跳过 2**；时间 `2026-09-30T10:50:14.097Z`～`2026-09-30T10:50:17.960Z`。
- 两项跳过仍为既有 Windows 符号链接权限场景：`LayoutPersistenceTest.reader rejects symbolic layout path without touching target`、`LayoutTransferTest.mode missing file and symlink protections do not mutate layout`，不宣称其已通过。
- 专用 GameTest Server **60/60 required tests passed**，包含既有 52 项与本票 8 项新增真实物品交互序列；两个自动化真实 `ServerPlayer` 各开三访问已验证，不等同于双真实客户端验收。
- 构建产物 `build/libs/latticeui-1.0.0.jar`（470121 字节）；`git diff --check` 通过。随后仅更新验收及 issue 记录，不修改已验证代码。
- 主代理接受代码候选，转为 `ready-for-human`；**没有填写 `Completion: completed`**。请玩家执行 P1～P9 和 F8 采样并提供结果后，再裁定最终 cap 与 Issue 结案。未建 worktree、未推送。

## 用户纠正后的来源容量实施证据（2026-09-30）

- 用户指出 cap=3 无设计依据。主代理承认误把最低验收组合当上限，更新规格为不设置独立人为并行配额；旧 cap3 设计及日志保留为历史，不代表当前目标。
- `SOURCE_SLOT_COUNT = Inventory.INVENTORY_SIZE`；bank 池、合法来源范围、bank 标识及 Click 集合编码自然边界均从来源数推导。36 个不同潜影盒，或 35 个潜影盒加一个末影箱，可全部授权；不增加副手／嵌套来源，末影单实例、布局空间及其他安全规则保持。
- 第四来源行为 RED：`/tmp/opencode/issue11-source-capacity-open-red.log`，编译成功后 source 3 返回旧 status 8；修复后全来源打开通过。早期末影来源默认 EMPTY 组件断言错误只修测试假设，诊断历史保留，不计产品 RED。
- 最新 GameTest `/tmp/opencode/issue11-source-capacity-gametest-candidate.log` **63/63，BUILD SUCCESSFUL**；新增三项覆盖两个真实玩家分别全来源组合、最后 bank 991..1017 取放及跨玩家 36 token 拒绝、Click／State／原版 1018 项全量与 1017 末槽同步 codec、关闭／Shift／复用／来源替换保持其他 35 访问、末 bank pending 的首次表屏障与完整／差量／拒绝同步遮蔽。
- 最新指定六类 JUnit `/tmp/opencode/issue11-source-capacity-targeted-candidate.log` **67/67，0 失败／错误／跳过**；XML 时间 `2026-09-30T11:34:58.314Z`～`2026-09-30T11:35:00.162Z`。ClientState 7、SlotDisplay 14、ManagementPanel 8、DrawingPlan 18、EnderLayout 7、ShulkerLayout 13。新增 36 活动访问／bank35 精确关闭复用、大视口全 1018 槽映射与空间不足收起行为；三容器可见槽总数仍为 127，不盲改为全表大小。
- 实施阶段反馈后，主代理将 registrar 升为 **3**，使旧三 bank 构建明确无法匹配新全来源槽表；Click／State 字段顺序未变，但容量约定已不兼容。不增加旧协议迁移。最后限定核验及全量将覆盖版本 3，之前定向日志仍对应当时执行的版本 2。
- `git diff --check` 通过；两份语言 JSON 可解析，src 无人为 cap 常量／数量提示／candidate-limit 字段或模糊唯一访问测试 helper。详细命令与证据 `/tmp/opencode/issue11-source-capacity-correction-2026-09-30.md`。
- 原审查代理第 2 轮限定核验已通过：Standard 轴没有新发现且 STD-3 保持解决；Spec 轴确认 SPEC-2 解决、原授权／库存／同步／布局规则未因扩容退化。不增加广度复审，不把未测性能作为重新增加数量配额的依据。

## 来源容量纠正后的主代理最终全量验证（2026-09-30）

原代理限定核验之后，主代理在当前 `main`／主目录、最终协议 registrar 版本 3 上前台执行：

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 日志 `/tmp/opencode/issue11-source-capacity-final-build-2026-09-30.log`，退出 0，**BUILD SUCCESSFUL**。生产 Kotlin 实际编译，生产 Java／测试 Kotlin UP-TO-DATE，测试 Java NO-SOURCE；jar、全量 `test`、GameTest 实际执行，覆盖主代理的 registrar=3 集成补充。
- JUnit 为 14 个套件、**156 项，失败 0、错误 0、跳过 2**，时间 `2026-09-30T11:54:28.144Z`～`2026-09-30T11:54:35.660Z`。两项跳过仍为前述既有 Windows 符号链接权限场景，不宣称其通过。
- 专用 GameTest **63/63 required tests passed**，在既有 60 项之上新增全部 36 来源访问、实际网络编码／关闭复用及末 bank pending 同步遮蔽三项序列。不以首次 cap3 测试或定向结果替代本轮全量。
- 更新产物 `build/libs/latticeui-1.0.0.jar`（483395 字节）；`git diff --check` 通过。之后仅更新记录，不修改已验证生产／测试代码。
- 主代理接受容量纠正后的代码候选，恢复 `ready-for-human`，无未解决代码阻塞。SPEC-1 的真实 Minecraft Screen、双真实客户端专服及 F8 仍待玩家；没有 `Completion: completed`，不从自动化全来源授权推断真实性能或结案。未推送。

## 玩家反馈后的角片诊断与位置池 16 候选（2026-10-01）

- 原玩家报告及两张多模块截图记录在 Issue 最新评论；主代理接受原范围整体反馈，不伪造 F8、逐项或专服日志。本次只修角片侵入与位置池扩容，不扩展 Issue 12／13／14、旧 STD-1 或库存／协议行为。
- 反馈 seam 为真实 `LayoutSession` 变体、`ModuleDrawingPlan.create`／Cache 与发布 atlas 的完整 background→slots→arrows 像素贡献。3×3 同几何／色源、反向打开身份稳定产生 8 处异色角片见证；最小化为先浅蓝右下、后棕色左上的两个对角点接触模块，重复 RED 点 `(263,164)` 的棕色贡献为 RGB `[61,39,23]`，省略该外来角片则为浅蓝 `[49,151,184]`。
- 已执行的最小反馈命令：

```sh
winpwsh -NoProfile -Command './gradlew.bat test --tests com.nullsora.latticeui.client.ModuleDrawingPlanTest.diagonalTitledShulkersDoNotShowForeignCornerPixelsInTitle --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- `/tmp/opencode/issue11-title-corner-minimal-red-repeat.log`：编译成功后 **1 项／1 失败**，非编译错误；原 3×3 与删减／对照证据亦保留。逐个删除任一模块、交换先后、去标题或隔开 9px 的对照不复现可见侵入。详细过程 `/tmp/opencode/issue11-title-corner-diagnosis-2026-10-01.md`。
- 已先向玩家展示三项可证伪假设再验证。根因为角片遮挡只检查正长度共边的 attached 邻居，漏掉对角占位；单变量纳入全部已提交邻居占位后，原 3×3、最小及对照立即 GREEN。角片 tint／atlas UV 本来正确，未改排序、renderer、槽覆盖阶段或材质来掩盖问题。
- 两项旧 point-contact 测试要求角片完整占据对角模块内部，与玩家新验收冲突；保留并定向改为“侵入部分裁剪、非共享外沿保留”。新增部分小数间隙 UV、相反身份、带／不带标题与末影混排、hidden／collapsed、committed 拖拽及 preview 重叠回归。原用户症状和完整绘制类 **24/24**，无临时 DEBUG／减法探针。
- 位置池独立行为 RED：关闭第 9 个真实位置时旧内存 cap=8，期望 9 实际 8；内存改为 16 后，真实写入 16 条又被旧 decode=8 拒绝（`saveIfChanged=false`／`Too many position preferences`），不是编译 RED。end／load／decode 共用 `SHULKER_POSITION_HISTORY_CAPACITY=16` 后，17 淘汰最旧、16 保存重开不截断、17 条非法文件拒绝并保留有效备份、满池导入失败回滚、成功导入／reset 清池及末影独立一个位置均通过。
- 最后指定七类命令和逐片日志见 `/tmp/opencode/issue11-title-corner-and-pool16-implementation-2026-10-01.md`。`issue11-title-corner-targeted-candidate.log` 为 **BUILD SUCCESSFUL，107 项、0 失败／错误、2 跳过**，不是 107 项全通过；XML 时间 `2026-10-01T03:42:04.713Z`～`2026-10-01T03:42:07.203Z`。两项仍为既有 Windows 符号链接权限场景。
- `git diff --check` 通过，36 来源容量／协议版本 3／服务端库存生产和测试代码未改。实施者未执行最终全量／新 Minecraft 画面；随后原代理限定核验与主代理最终全量结果见下节，不以像素 seam 替代玩家自主画面复验。

## 新角片／位置池候选限定核验与最终全量（2026-10-01）

- 仅复用原 Standards／Spec 审查 session，针对 `00f5fb0` 后的角片／位置池新增量做一次限定核验；不增加广度复审，不清空历史发现。Standards 确认两项旧点接触期望更新符合玩家新要求，非断言退化；STD-3 强断言保持解决。Spec 确认角片修复与位置池 16 满足受影响契约，无可证实的新安全／正确性阻塞。两原代理均未运行 Gradle 或 Minecraft。
- 主代理在限定核验后于当前 `main`／主目录前台执行：

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- `/tmp/opencode/issue11-title-corner-pool16-final-build-2026-10-01.log`，退出 0，**BUILD SUCCESSFUL in 23s**。生产 Kotlin／Java、测试 Kotlin及 jar 本轮 UP-TO-DATE（此前逐片已编译）；测试 Java NO-SOURCE，全量 `test` 与 GameTest 实际执行。不将 UP-TO-DATE 写成重新编译或重新打包。
- JUnit **14 个套件、164 项，失败 0、错误 0、跳过 2**；XML 时间 `2026-10-01T04:03:50.470Z`～`2026-10-01T04:03:53.840Z`。实际 162 项通过，两项仍为既有 Windows 符号链接权限场景，不宣称其通过。绘制 24 项和潜影布局 15 项均无失败／跳过。
- 专用 GameTest **63/63 required tests passed**；库存／授权代码和 GameTest 未因本轮客户端修复改变，既有全来源／多库存回归重新执行通过。
- 当前产物 `build/libs/latticeui-1.0.0.jar` 为 **483894 字节**。额外逐字节核对 jar 中 `ModuleDrawingPlan`／`ModuleDrawingPlan$Companion`／`LayoutSession`／`LayoutSessionKt`／`LayoutStore` 与当前编译类均一致，排除旧产物；`git diff --check` 通过。随后仅更新记录，不改已验证生产／测试代码。
- 主代理接受本次代码候选，恢复 `ready-for-human`。SPEC-1 已按玩家整体反馈解除，SPEC-3 仅保留新画面人工复验，不要求重做原验收或补造性能数据；末影位置仍一个，16 是位置偏好容量而非访问配额。复验前没有 `Completion: completed`；未推送。

## 玩家最终反馈与结案（2026-10-01）

- 在 `c8b4ddf` 角片修复及位置池 16 交付后，玩家明确反馈“无问题，可标记完成”，并要求 handoff。主代理据此接受新增修复的最终人工验收，解除 SPEC-3 剩余画面门槛；此前 SPEC-1 整体验收继续有效，不重做原验收。
- Issue 11 已记 `Completion: completed`、`Completed: 2026-10-01`；最后 triage `Status: ready-for-human` 按 tracker 保留，不表示仍待处理。STD-3、SPEC-1、SPEC-2、SPEC-3 历史和裁定全部保留，无本票未解决阻塞。
- 本次结案只更新文档，不改已验证代码、不重跑构建。最终自动化仍为上节实际全量结果，玩家反馈不扩写成未交付的 F8 数值、多人日志、截图或操作细节。
- 依赖本票完成的后续任务按 tracker 解除该依赖，但没有启动 Issue 12／13／14，也没有重开旧 STD-1。交接文件 `/tmp/opencode/issue11-completed-handoff-2026-10-01.md`，未推送。

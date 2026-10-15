# Issue 25：统一就地编辑验证记录

日期：2026-10-15。状态：**用户确认“无问题，可标记完成”，Issue 25 已结案**。验收对应紧凑实现 `476d9f5dbce61c0694951b30e06c3e6f30611f1d`；任务完成字段为准，`ready-for-human` 保留 triage 历史。候选待验及失败记录按时间顺序保留，不作为当前未完成状态。

当前 jar 与验证结果见文末“紧凑版最终验证与产物”；前述首轮结果按历史保留。

基线：`15296e143168d919e8e3c5516f9140a354b13aba`（干净 `main`）。用户授权前台子代理开发。[任务](../../.scratch/latticeui-core/issues/25-unified-in-place-editing.md)、[规范设计](../ui-editing-design.md)、[ADR 0007](../adr/0007-owned-ui-navigation-and-layer-bands.md)为依据，不复制另一份规格。

## 实施与测试边界

- 分批实现：模块原地冲突拒绝／失败回退；共享就地面板、数字／步进／下拉与导航；两宿主原生输入、集中层级和安全保存适配。
- 使用 spec 已经确认的**布局编辑会话**高层 seam，观察真实操作后的布局、区域、文件、命中及隔离；原生控件测试使用可见真实字段／按钮及字符／键盘动作，不以私有方法或不可见 `onPress` 代验。
- Gradle 执行遵循 `AGENTS.md`，本票串行验证、日志保存 `/tmp/opencode/`；具体工具、锁和命令见各轮实际记录。实施中运行定向测试／编译，候选完成后执行一次完整回归。
- 候选完成后一次独立广度复审；逐条裁定 `BLOCKER`／`FOLLOW_UP`／`REJECTED`，最多两轮同审查代理定向核验，保留全部历史。
- Minecraft 两宿主的 GPU／woven Screen／焦点／cursor／真实物品操作由用户验收；自动化不代替实机。Issue 16 的 G-01 尚未定位，仍为 FOLLOW_UP，本票不宣称修复。

## 实际执行记录

- 开工检查：工作树干净、`main` 相对 `origin/main` ahead 6；本地任务暂无在线 issue／PR 地址，不虚构关联。环境无 `gh`，匿名 GitHub PR 查询返回 404，未据此宣称已经验证远端 PR 状态。
- 前台只读探索完成，确认当前 L30／L50 仅预留、模块旧属性子页仍存在，现有变体会自动找位及布局保存先改 live 的路径需要按本票收敛。

### 前台子代理实施

- 模块批次：`LayoutSession.commitEdit` 保留原实例身份并在失败时回填旧值／revision；变体原地冲突拒绝；Store 提供明确的编辑保存结果。最终六类定向测试 131 项：128 通过／3 项 Windows symlink 权限 skip，日志 `/tmp/opencode/latticeui-issue25-module-14-final-targeted.log`。真实 red→green 日志 02→03、05→06、07→08、09→10；01／04／12 编译失败与 11 的旧自动找位预期失败均保留并已处理。
- 共用 UI 批次：删除重复属性子页，新增单目标面板、原生数字／步进／下拉与八加一选位；保护管理页不再重复数值编辑。复用同一前台代理补齐返回取消／收起保留、小视口滚动、离散归整和旧捕获失效。四类最终 55 通过／零失败 skip，日志 `/tmp/opencode/latticeui-issue25-ui-finish-5.log`；保留首轮三项失败、`finish-2-red` 两项预期失败与 `finish-4` 一项陈旧几何失败及对应修复，不将中间通过冒充最新验证。
- 两宿主批次：复用原 UI 代理接入 L30／L50、真实字符／修饰键、最高表面命中与唯一 tooltip／cursor 路径。`LayoutEditPersistence` 按普通布局／背包来源展示／公共层 GUI-lifetime 展示选择单一保存目的，成功才更新来源展示缓存；不改库存协议或 Slot。最终七类定向 98 通过／零失败 skip，日志 `/tmp/opencode/latticeui-issue25-host-tests-2.log`；`host-compile-1` 的私有 kind 访问编译失败已修复并保留。
- 所有以上 Gradle 经 Windows、同一 flock 串行执行，均未运行完整回归或游戏。最新宿主与控件补丁均含于最后一次定向编译／测试；`git diff --check` 通过。

## 复审发现

一次 Standards／Spec 两轴独立广度复审，真实固定起点为上述 HEAD。提交列表 `git log 15296e143168d919e8e3c5516f9140a354b13aba..HEAD --oneline` 为空；实施尚未提交，审查命令使用完整 staged WIP：`git diff --cached 15296e143168d919e8e3c5516f9140a354b13aba --`（包括新增文件），不以空三点差异代审。发现待两轴报告后逐条裁定。

### 广度发现与主代理裁定

Standards 代理 `ses_ec1ba9fc7fferpsn0MLtJpsdcr`，Spec 代理 `ses_ec1ba9fc2ffePGLIUJTTnZ2PH6`。两轴前台并行、只读；以下五项均接受为本票 `BLOCKER`，尚未修复，不清空发现清单。

| 编号 | 发现／依据 | 裁定理由 |
| --- | --- | --- |
| ST25-01 | 被动保存改用 `saveEdit`，未及时消费恢复意图展示重置代次；背包重置后新开来源再关闭，旧 reset 可在 close-save 清掉新展示记录。 | 正确性回归；须覆盖重置→新来源展示→关闭→重开，并保留单目的编辑保存／失败回退。 |
| ST25-02 | 新增 `InPlaceEditingTest` 用 `checkpoint().instances`／`assertSame` 绑定内部实例结构。 | spec 223–228 明确要求高层行为；改用有效目标、失败后重试／继续编辑与释放隔离证明，不锁私有表示。 |
| SP25-01 | 数字草稿失焦确认会同步重建，命中旧步进按钮随后失效，直接点击 `+` 只确认而未步进。 | 设计 163／165 的普通失焦与明确步进操作未同时满足；须有真实同步 rebuild fixture。 |
| SP25-02 | 下拉复用 owner 的闭包保留旧 viewportHeight，窗口变小但字段位置不变时列表越屏。 | 设计 153–154／172；须按最新尺寸定位和滚动，测试真实 resize/rebuild 序列。 |
| SP25-03 | 管理列表设置自动收起时 `surface.resetScroll()`，再次 ⚙ 丢失列表滚动。 | 设计 39／139；设置只选目标／收起，须恢复原列表滚动。 |

未报告未授权范围扩展；没有将判断性代码味道算成阻塞。修复批次后复用上述两代理执行第 1 轮定向核验，不新增广度审查。

### 第 1 轮修复（待原审查代理核验）

- ST25-01：Store 显式处理待消费展示重置，失败不消费代次；成功的新展示保存确认当前 reset，避免 close 延迟清除。背包明确 reset 先安全清理文件，失败不结束访问或重置 live。被动保存独立记录 base／reset，不逐帧重试失败。普通属性仍单目的保存。真实 red 日志 `latticeui-issue25-fix1-reset-01-red.log`、`02-clear-retry-red.log`；最终 `04-targeted.log` 49 项：47 通过／2 个既有 symlink skip。
- ST25-02：移除新增测试中 `checkpoint().instances`／`assertSame`，换保存失败后的有效目标继续操作、匹配释放隔离、成功重试与实际文件重开。
- SP25-01：确认草稿后保留字段／增量意图，再检验同一仍有效目标、字段及当前可见可用步进，不调用隐藏旧按钮、不回放旧坐标；确认失败停止后续步进。
- SP25-02：下拉 owner 每次 bind 更新最新视口高度；尺寸变化先关闭旧列表。SP25-03：设置入口收起不再重置列表滚动。
- UI 最终四类 60 通过／零失败 skip，`latticeui-issue25-fix1-ui-green-3.log`。保留 `ui-red` 的五项失败、`green-1` 的 resize fixture 一项失败；修正 fixture 后 `ui-resize-red` 真实复现旧高度越屏，`green-2/3` 均通过。上述日志均在 `/tmp/opencode/`。
- 两原实施代理前台并行、文件所有权分开，Gradle 由同一锁串行；未提交、未运行完整回归或游戏。五项仍保留原编号，等待两轴第 1 轮定向确认。

### 第 1 轮定向核验

- 原 Standards 代理确认 ST25-01／02 resolved；原 Spec 代理确认 SP25-01／02／03 resolved。主代理接受五项均 `BLOCKER → resolved`；两轴未发现本轮修复引入的新阻塞。均为只读核验，不当作实际 woven Screen／GPU 运行。

## 完整回归及后续诊断

- 主代理执行一次完整联合命令：`test --rerun build runGameTestServer --rerun --no-build-cache --offline --no-daemon --console=plain`，日志 `/tmp/opencode/latticeui-issue25-final-full.log`，实际退出 **1**，`BUILD FAILED in 1m 6s`。
- JUnit：22 份 XML、322 项，**313 通过／5 失败／4 权限 skip**。失败为 `InventorySlotDisplayTest` 三项及 `ModuleDrawingPlanTest` 两项，均在变体切换 `assertTrue(setVariant(...))`，尚未运行其后绘制／槽位断言。skip 为布局持久化 2、传输 1、保护侧车 1。原始 XML 及汇总保存在 `/tmp/opencode/latticeui-issue25-full-results/`，不被后续测试覆盖。
- required GameTest **161/161**，全部维度保存并正常关服。G-01 本次未复现，仍未定位／未宣称修复；没有过滤、放宽或 skip required 测试。
- **T25-01：BLOCKER**，完整回归五个变体切换 fixture 失败。窄化 `InventorySlotDisplayTest`／`ModuleDrawingPlanTest` 再跑 40 项，稳定复现相同 5 失败，日志 `/tmp/opencode/latticeui-issue25-regression-repro.log`。初步假设：①旧 fixture 依赖被本票撤回的自动找位（显式空位应通过全部原绘制断言）；②原地校验本身误拒绝（合法空位仍失败）；③更广的布局／映射回归（摆放后下游断言仍失败）。先以真实会话摆放区分，不改生产行为凑绿。
- T25-01 根因确认为①：默认合成的竖式候选 `(400.5,219.5,36,72)` 与主物品栏交叠 `36×18`；装备横式 `(274.5,264.5,72,18)` 与主物品栏交叠 `27×9`。两个 fixture 通过真实按下／拖动／松开将装备放到 `(112.5,111.5)`、合成放到 `(625.5,111.5)`，再测原全部变体；所有默认兄弟、3×2 矩阵、原槽／半像素／箭头／cache 断言保留，补充原地切换与兄弟不变断言。没有改生产或资源。
- 定向 40 项全部通过，`/tmp/opencode/latticeui-issue25-regression-fix-1.log`；T25-01 待原两审查代理第 2 轮限定核验。接下来仅重跑完整 JUnit＋build，不为凑联合退出 0 重跑已通过的 GameTest；两次之间生产／资源相同，原完整退出 1 与 161/161 证据并列保留。

### 第 2 轮限定核验与最终结果

- 原 Standards／Spec 代理均接受 T25-01 fixture 修正，确认保留原矩阵／断言、使用真实会话拖动且符合原地冲突拒绝契约。主代理裁定 **T25-01：BLOCKER → resolved**；此前五项维持 resolved，没有新增阻塞。
- 本票审查预算已用：广度 1 次、原代理定向 2 轮，未新增广度代理。历史 G-01 仍为未定位 FOLLOW_UP，没有将其移除或标已修复。
- 主代理最终运行 `test --rerun build --no-build-cache --offline --no-daemon --console=plain`，日志 `/tmp/opencode/latticeui-issue25-final-junit-build.log`，退出 **0**，`BUILD SUCCESSFUL in 43s`。JUnit 22 份 XML、322 项，**318 通过／0 失败错误／4 权限 skip**。四项为布局符号链接路径、来源展示祖先符号链接、传输符号链接、保护侧车／锁／祖先符号链接；Windows 无符号链接权限，不计通过。
- 最终 XML 及 jar 汇总保存 `/tmp/opencode/latticeui-issue25-final-results/summary.json`；原失败 XML 仍独立保留。`test` 实际重跑；生产 Kotlin／Java／jar 和测试 Kotlin 为 UP-TO-DATE（最新测试已在前述定向运行编译），`testJunit`／测试 Java 为 NO-SOURCE、`jarJar` 为 SKIPPED，不与 JUnit 权限 skip 混淆。
- required GameTest 沿前述相同生产候选的 **161/161** 结果，完整联合日志保留退出 1；未在测试 fixture 修正后重跑 GameTest 或伪称联合命令退出 0。两次间生产／资源／jar 不变，jar SHA-256 一致。

## 首轮交付产物（91eacbf，已被文末紧凑版替代）

- jar：`build/libs/latticeui-1.0.0.jar`（Windows：`D:\Codes\Projects\MinecraftMod\LatticeUI\latticeui-1.21.1\build\libs\latticeui-1.0.0.jar`）。
- 大小：1,229,967 bytes。
- SHA-256：`ae0cc672ea4b1394b65ebbcc2ac05e66ea95ed6cb3a3eeac6d804a43945c0648`。
- 不推送、不发布在线 issue／PR、不复制 jar 到用户 mods 目录、不脚本操作 Minecraft。候选完成判断由主代理作出，最终实机验收由用户完成。

## 用户 Minecraft 验收清单（交付时记录）

两宿主分别验证背包与箱子／熔炉公共叠加层，保护工具只需公共层。用户已总体确认通过；没有每一项独立实机日志，自动化未操作 woven Screen、GPU 或真实网络。

| 范围 | 操作与预期 |
| --- | --- |
| 模式／导航 | 使用态设置不可开只读属性；进入模块编辑，列表设置选中并收起为一个就地面板；再次 ⚙ 恢复同一列表滚动。保护页收起保留工具，返回／切模式按既定作用域退出。 |
| 单目标／拖动 | 短按松开展开／收起，点击另一目标切换；拖动暂隐、松开恢复原展开态且不误点按钮；模块仍吸附 9 网格，保护 1 像素增量保留小数。 |
| 浮动／缩放 | 各屏幕边、奇数窗口及多种 GUI 缩放，观察八外部回退／内部右上覆盖；目标不移动、不变大，小视口可滚动，太小时有缩放反馈。缩小窗口后下拉仍在屏内。 |
| 数字／反馈 | 保护 x/y/w/h 输入空／负号／未完成小数、非法字符及整次非法粘贴；Enter／普通失焦确认，红／橙反馈可读，直接点击步进既确认又执行一步，边界禁用及 tooltip 正确。收起保留草稿不保存，返回／模式退出取消。 |
| 下拉／Esc／输入归属 | 变体／锚点点击与 Enter 提交，上下只定位，Esc 单层取消；隐藏／滚出／目标消失不留焦点或弹层。字段焦点不被库存关闭键抢走，无焦点原 GUI 配方书／搜索保留；面板盖住控制入口时上层唯一接收点击。 |
| 几何／保存／库存 | 冲突变体拒绝且不挪目标／兄弟，锚点尽量保位置；成功重开保留结果。重置→新开随身来源→关闭／重开不丢新展示。管理编号遮挡、tooltip 最高目标、唯一 cursor 最后，编辑操作不穿透原 GUI；完整随身／原生库存动作仍由用户确认。 |

上表提交时任务仅转 `ready-for-human`；当前已按文末用户确认记录结案，不自动开始 17／18。

## 用户追加：紧凑单行属性面板（实现历史）

- 用户截图指出候选面板占用过大、标签／控件分两行，要求缩小面板并改为每项单行、标签左对齐／控件组右对齐；原控件字体／操作和八加一位置等契约保留。此要求已追加到权威设计第 5.1 节。
- 有限补丁基线为干净 `main` 的 `91eacbf`；继续复用原前台 UI 实施代理，不重新审查已完成历史。原审查预算已经结束；本次用户新增视觉反馈单独进行一次限定补丁核验，复用原两轴审查代理，最多一次必要修复后的定向确认，不新增广度代理。
- 本补丁开工时尚未生成新候选／测试结果；上节 jar 与自动化属于上一候选，不当作紧凑面板验证。

### 实施候选

- 原 UI 代理 `ses_ec1f5c399ffega595XbK1PKYTi` 前台完成补丁，仅改三份共用 UI 实现与两份几何受影响测试；没有宿主、存储、库存协议改动。
- 双下拉模块从 208×114 缩为 **160×67**，仅锚点模块 160×45；保护四项从 208×184 缩为 **178×111**。每项 22 高、原生控件 20 高，左标签／右控件组共用同一行几何。保护输入默认 60 宽，四个步进各 16 宽、间隔 2；窄至 170 宽仍留 52 宽输入。字体未缩放，状态／滚动需要时才增加 12 高区域。
- 下拉关闭态随紧凑右列排布，展开列表仍提供至少 150 宽（视口不足则约束屏内），不为缩面板丧失可读选项。
- `latticeui-issue25-compact-red.log` 24 项中三项新的紧凑布局要求真实失败；`compact-green-1.log`／`compact-green-2.log` 五类最终 **73 通过／零失败 skip**。保留八外部候选和第九位置全矩阵，单行更紧凑后的 owner 滚出测试改用实际 58 高小视口，没有删除取消／持久化断言。日志均位于 `/tmp/opencode/`。
- 本次限定核验基线 `91eacbf`，候选未提交，准确差异使用 `git diff --cached 91eacbf --`，不重审上一候选完整实现。

### 限定核验与工具更新

- 原 Standards／Spec 审查代理均确认紧凑布局补丁无新阻塞，原 ST25／SP25／T25 与 G-01 的历史裁定保留；没有新增广度代理。静态核验不等于用户截图中的 GPU／真实控件效果已经代验。
- 用户新增 `pwsh` 工具后要求先更新 `AGENTS.md`。已核对本地插件声明并实测：省略 `workdir` 使用当前会话目录，`workdir: "docs"` 使用其子目录；参数为 `command`／`workdir`／`timeout`。根说明已改为使用该工具与可选工作目录；无需命令内重复切目录。`AGENTS.md` 沿既有 `.git/info/exclude` 保持本地文件，不强制纳入版本控制。
- 紧凑补丁前述定向测试仍为旧 `winpwsh`＋flock 的真实历史。之后完整验证改由主代理独占调用新 `pwsh` 工具，以 Windows 命名 mutex `Local\LatticeUI-Issue25-Gradle` 防并发；没有其他运行中的 Gradle 或子代理。

### 紧凑版最终验证与产物

- 使用新 `pwsh` 工具、默认项目工作目录，执行一次完整 `test --rerun build runGameTestServer --rerun --no-build-cache --offline --no-daemon --console=plain`；完整日志 `/tmp/opencode/latticeui-issue25-compact-final-full.log`，实际退出 **0**，`BUILD SUCCESSFUL in 39s`。
- JUnit 22 份 XML、325 项，**321 通过／0 失败错误／4 个既有 Windows symlink 权限 skip**（布局持久化 2、传输 1、保护侧车 1）。required GameTest **161/161**，9.963 秒，全部维度保存并正常关服；G-01 本次未复现，不改其未定位结论。
- `test`／GameTest 实际重跑；生产／测试编译与 jar 为 UP-TO-DATE，所用文件已在此前紧凑定向验证编译；`jarJar` SKIPPED、`testJunit`／测试 Java NO-SOURCE 不算 JUnit 行为 skip。原失败日志／上一候选 XML 均保留，最新 XML 与汇总另存 `/tmp/opencode/latticeui-issue25-compact-results/summary.json`。
- 新 jar：`build/libs/latticeui-1.0.0.jar`，**1,233,784 bytes**，SHA-256 `ec451ce898c4c202947e36ff0c05a71acf97845e40963fef28ff2fcf2e7e00a4`。
- 此候选交付时待用户在两宿主确认单行对齐、紧凑尺寸、数字／步进及下拉等效果；当时尚未记录完成字段。未脚本操作 Minecraft，随后用户确认另记如下。

## 2026-10-15 用户验收确认，结案

- 用户对最新紧凑单行版本回复“无问题，可标记完成”，同时请求生成交接。主代理据此接受 Issue 25 验收并结案；任务记录 `Completion: completed`／`Completed: 2026-10-15`，保留最后 triage `ready-for-human`。
- 验收对应生产实现为 `476d9f5dbce61c0694951b30e06c3e6f30611f1d`，其上一提交 `91eacbf` 为统一就地编辑主体。最新自动化／jar 仍为上节紧凑版结果；本轮只有结案文档，无新构建、无不同产物。
- 用户总体确认是结案依据，不冒称代理执行了实际客户端、逐项 GPU／woven Screen／网络操作，亦不补造每个人工矩阵项的日志。
- 保留全部复审裁定、失败历史、四个权限 skip 和 G-01 未定位 FOLLOW_UP。Issue 25 完成不等于 G-01 修复，不扩展 17／18 或库存协议，也不自动开工后续票。

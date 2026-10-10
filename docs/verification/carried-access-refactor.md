# 独立动态随身访问重构：验证记录

日期：2026-10-09～2026-10-10。基线：`5b77b31dc1350e918a8f68c0afec5cf65fb3cc93`。
规格：[随身访问重构](../../.scratch/carried-access-refactor/spec.md)。
状态：实现完成，完整自动化及独立复审通过；真实 Minecraft 客户端验收待用户。旧 Issue 15／23／24 的结案与验收记录不变。

早期临时目录中的日志在环境恢复后已不可读取；其当时核对记录保留为历史，不伪造文件重建。以下新的主代理／前台代理日志作为当前候选的可复核证据。

## 执行约束

- Windows Gradle，由 `winpwsh` 执行，使用 `/tmp/opencode/latticeui-refactor-gradle.lock` 串行化。
- 自动化覆盖生产处理器／真实 Menu、授权与 FIFO、同步出口；不将标签、替代 callback 或菜单镜像当实际 Screen／传输验收。
- 不过滤 required namespace、忽略库存断言或增加生产全局测试 reset 来制造成功。
- Minecraft 客户端验收由用户自主完成，代理不操作游戏。
- 所有执行均保留退出码、实际执行／UP-TO-DATE、跳过及 GameTest 正常关服信息。

## 当前执行记录

| 阶段 | 命令／日志 | 结果与范围 |
| --- | --- | --- |
| 初始环境检查 | `compileKotlin compileJava compileTestKotlin compileTestJava --offline --no-daemon --console=plain`；`/tmp/opencode/latticeui-refactor-initial-compile.log` | Windows Gradle 退出 0；`BUILD SUCCESSFUL in 11s`。编译任务为 UP-TO-DATE，确认现有构建环境可用，不作为新代码重编译或测试通过证据。 |
| 动态槽行为 RED | 完整 required GameTest；`/tmp/opencode/latticeui-server-dynamic-red-2.log` | 真实 GameTest JVM 退出 1；唯一 required 失败为 `readyusesindependentslotsandclosereleasesonlyitsbank`，`Ready preserves the exact native 46-Slot table`。所有维度保存并正常关服，`BUILD FAILED in 55s`。这是有效行为 RED，不是编译错误。 |
| 主整合行为 RED | `/tmp/opencode/latticeui-main-integration-red.log` | 实际编译、完整 required 执行、31 项失败，JVM 退出 31／Gradle 退出 1，正常关服。包括已新增的保留关闭后显式取消回归，确认 I01 生产缺口。 |
| 迁移及同步门槛 RED | `/tmp/opencode/latticeui-test-migration-stock-3.log` | 唯一 required 失败：当前 epoch 的 pending Intent 拒绝未关联 native full；status 4、fulls 为空，JVM／Gradle 退出 1，正常关服。未弱化原断言。 |
| 夹具／时点与迁移 GREEN | `/tmp/opencode/latticeui-test-migration-routing-final-2.log`；`latticeui-test-migration-required-final-2.log`／`-3.log` | Routing 17/17；完整 required 连续两次 161/161，JVM／Gradle 退出 0且正常关服。80 个 fixture 入口在 teardown 完成后才 succeed；字段赋值前时点仅静态 HEAD 证据。 |
| 共同命名收尾 | `/tmp/opencode/latticeui-naming-compile-final.log` 及四个 `latticeui-naming-<Test>.log` | 实际生产／测试编译成功；FIFO 4/4、ClientState 11/11、Display 15/15、Routing 17/17，均退出 0。未改 wire ID 或 FIFO 行为。 |
| 删除旧测试专用 Click | `/tmp/opencode/latticeui-remove-legacy-click-junit.log`；`latticeui-remove-legacy-click-gametest.log` | 删除未注册 DTO／codec／恒假 stub。单文件 4/4、required 161/161，退出 0且正常关服；旧 wire ID 观察 NeoForge 实际注册表，不宣称实际客户端握手。 |
| 主代理完整候选验证 | `/tmp/opencode/latticeui-main-candidate-full.log`；`test --rerun build runGameTestServer --rerun --offline --no-daemon --console=plain` | 退出 0，`BUILD SUCCESSFUL in 32s`；JUnit 16 份 XML／217 项／0 失败／0 错误／3 既有 Windows 符号链接权限跳过，214 实际通过；required 161/161且正常关服。 |
| 复审空连接登出 RED→GREEN | `/tmp/opencode/latticeui-client-blocker-null-red.log`；`latticeui-client-blocker-CarriedContainerClientStateTest-final.log` | RED 为 12 项／1失败、退出1，真实 Java LoggingOut callback 抛 NPE；最终 State 13/13、退出0，空通知不抛错／不清理无关 owner，旧连接仍隔离。 |
| 复审输入冻结与触屏 RED→GREEN | `/tmp/opencode/latticeui-client-blocker-hover-red.log`／`-touch-red.log`；`latticeui-client-blocker-CarriedInteractionSessionTest-final.log` | hover 5项／1失败、touch 6项／1失败，均退出1，分别为生产委托／注入契约 RED。最终 FIFO 10/10、退出0；真实 FIFO／Slot 原语覆盖失败归还、成功无第三次 PICKUP、几何／来源／owner 取消，不代验 woven Screen。 |
| 复审修复定向编译／回归 | `/tmp/opencode/latticeui-client-blocker-compile-final.log` 及 Display／Routing `-final.log`；`latticeui-review-ST03-SP02-required-1.log` | 实际重编译退出0；Display 15/15、Routing 17/17、required 161/161，均退出0且服务端正常关服。四处恒真 all 与一处弱过滤已换真实外部库存观察。 |
| 主代理最终完整验证 | `/tmp/opencode/latticeui-main-final-full.log`；`test --rerun build runGameTestServer --rerun --offline --no-daemon --console=plain` | 退出0，`BUILD SUCCESSFUL in 30s`；JUnit 16份 XML／225项／0失败／0错误／3既有 Windows 符号链接权限跳过，222实际通过；required 161/161且正常关服。test 与 GameTest 实际重新执行，编译输入未变为 UP-TO-DATE。 |

完整候选产物为 `build/libs/latticeui-1.0.0.jar`，1,035,671 字节、275 个 class，SHA-256 `3406bcd03e4931ecf8d30ba69dfefb5cfd7a2bd6b70d021557bdd4ea1cabf713`。已扫描 jar，不残留删除的旧 accessor／Chest／Furnace 菜单 Mixin、creative 固定池规避、旧公共协议名称或旧 Click class。该值仅对应复审前候选，若后续有修复将另记最终产物。

最终产物同路径，1,046,212 字节、275 个 class，SHA-256 `3616638ac2e850188aa613545a4ae63bf8806f0b23e9dd1afe13a4b31daa07cf`；再次扫描无旧 class，jar 的客户端 Mixin 注册已使用 `CarriedScreenIntegrationMixin`。两端必须使用协议11的同一产物。

三个跳过均为既有布局文件符号链接权限用例：`LayoutPersistenceTest` 的 reader 路径与 restore 文件／祖先路径保护两项，以及 `LayoutTransferTest` 的模式／缺失文件／symlink 保护一项。未跳过新随身访问测试。触屏中间 `touch-green-1.log` 的四项失败源于 headless bootstrap fixture 缺初始化；修正后重跑通过，该中间失败不计生产行为 RED。

服务端第一次运行受并行测试所需 `clickOnServer` 入口尚未就绪而编译失败，不计行为 RED。上述第二次已经调用实际游戏测试；旧协议明确拒绝入口补齐后仍因原生槽表被扩大失败。记录保留，不以之后的 GREEN 覆盖历史。

## 客户端覆盖迁移

| 移除／收窄内容 | 当前生产行为的覆盖去向 |
| --- | --- |
| 无生产 producer 的 `withNativeInput / sourceMovedWithinInput / mayContinueNativeClick` 旧预测续接 frame；对应四个 ClientState 测试 | 不保留测试专用生产 interface。其余授权测试保留，增加 owner 引用身份／epoch 资格观察；当前手势续接改由共同权威 FIFO 覆盖。 |
| RoutingTest 中无实际 Close 的旧 wrapper | 迁移为现行路径，保留原槽 shape 观察，不把替代 wrapper 当网络关闭验证。 |
| 背包与公共层分离的预测／回执路线 | 共同 `CarriedInteractionSessionTest` 观察 release 命令尾段、事件时状态、旧原生 stock 的 ACK 与回执应用期间重入。早期重入 RED 日志当时已核对（3 tests／1 failure），现命名后单文件 4/4 GREEN；早期临时路径不可读取，不将缺失文件伪造为新证据。 |
| 全局登录／登出 reset | `connectionOpened / connectionClosed` 按实际 Connection 清理；旧连接 logout 不得清除新 owner，空通知为 noop。真实 Java listener 与 State seam 回归已通过。 |

客户端最后定向 JUnit 若受旧 creative 测试引用编译阻塞，属于并行整合失败，不计行为 RED。上述迁移不表示实际 Screen、网络传输或游戏手感已验收。

## 主整合发现与裁定

| ID | 发现与裁定 | 修复／核验 |
| --- | --- | --- |
| I01 | 保留关闭后 false Close 因 hasToken／当前 epoch 门槛不能取消旧意图。`BLOCKER`，范围内恢复取消语义。 | ticket 保存原在线 grant 资格；精确取消不依赖当前代次、不发新库存、不触及新授权／加载目录。真实 Dynamic 回归及后续 required 已通过。 |
| I02 | 合格当前 epoch 的 pending Intent 被 stockEstablished 阻止关联纠正。`BLOCKER`，回执完整性。 | 带意图序号的合格提交允许原生纠正＋空 bank stock，未关联 tick 仍受门槛限制，未资格拒绝仍不向当前宿主广播。原失败测试不弱化，后续 required 已通过。 |
| I03 | 未注册旧 Click 的 DTO／codec／恒假 handler 只为测试存在。`BLOCKER`，死路径与假覆盖。 | 删除生产残留，保留真正 Intent 与 vanilla listener 拒绝场景，旧 wire ID 改观察真实注册表；编译／定向／required 已通过。 |

## 验收矩阵

| 能力 | 需要的真实观察 | 状态 |
| --- | --- | --- |
| 原生槽表不变 | 原 Slot 身份／编号／坐标、native 同步长度和范围 | GameTest 通过 |
| 动态 bank | pending 无 Slot，Ready 27 格，关闭释放、兄弟稳定、复用新 token | GameTest 通过 |
| 背包管理代次 | 同 InventoryMenu 关闭重用新 epoch，最后一组关闭仍保留本轮门禁，旧回执拒绝 | Dynamic／原生关服测试通过 |
| 原生交互与副作用 | clicked／Shift／拖拽／两轮收集、Slot 限制与 onTake／合成／奖励 | 服务端真实菜单通过，实际客户端待验 |
| 权限拒绝 | no-super、未知 clicked 混合批量拒绝、重入门禁、真实 handler alias | GameTest 通过 |
| 撤权与收尾 | 来源移动／替换／计数变化先撤权，finishing 不授权新操作，cursor 与来源守恒 | Runtime 同步撤权／守恒通过；字段赋值前时点仅静态 HEAD 契约 |
| 权威同步 | Ready／Close／Intent／tick 配对；41 格玩家库存；正常一次完整校正；旧原生 state 不倒灌 | GameTest／FIFO seam 通过，不代验真实传输 |
| 客户端 FIFO | 回执先应用，事件时修饰键／时间／热键目标，release 命令完整，坐标失效取消，旧 owner 不影响新 owner | JUnit seam 与生产调用链定向复审通过；实际宿主／网络仍待客户端验收 |
| 恢复与玩家生命周期 | 新 token／最新服务端库存、部分批量接受、保存／重连／clone／死亡、公共写回既有意图 | 服务端 GameTest 通过，实际客户端待验 |
| 玩家测试 fixture | 正常／断言异常清理，重复执行、同 UUID 新旧实例不误删 | 真实玩家／transport 回归通过，先清理再 succeed |
| 实际画面与输入 | 背包外部 Slot／hover／tooltip／键盘／snapback，配方书与缩放，快速手势及网络等待 | 待用户客户端验收 |

## 独立复审

使用 code-review skill 完成一次 Standards／Spec 两轴独立前台广度复审。固定基线 `5b77b31dc1350e918a8f68c0afec5cf65fb3cc93`；为遵守先复审后提交，审查完整 staged WIP：`git diff --cached <baseline> --`，50 文件及所有新增文件；此时尚无新提交。Standards 代理 `ses_eded4678cffetHOZjFheZlgQej`，Spec 代理 `ses_eded46783ffe4Dr82kHreevj0t`。Spec 因额度／步骤中断后仅由同一代理补完本次，不增加广度审查。

两轴报告独立保留，不将一轴通过掩盖另一轴；同一缺陷跨轴出现也不删除原发现。2026-10-10 主代理接受以下全部为 BLOCKER，批量修复后复用原审查代理定向核验，最多两轮。

### Standards

| ID | 原发现／静态证据 | 裁定与当前状态 |
| --- | --- | --- |
| ST-01 | `CarriedScreenIntegrationMixin` 鼠标按下只捕获坐标／按钮，热键路径仍读取后来变化的 hoveredSlot。原生 `checkHotbarMouseClicked` 读取 hover，而非按下坐标。 | `BLOCKER → resolved`；冻结目标，核验引用与 active；第1轮原代理定向通过。 |
| ST-02 | Managed 背包触屏释放完整 callback 仍根据尚未应用回执的空 cursor 决定返回来源／snapback，失败放置后物品留在 cursor。原生源码 `mouseReleased:576–586`。 | `BLOCKER → resolved`；精确原生分支在权威回执后条件归还，再结算 snapback／尾段；第1轮原代理定向通过。 |
| ST-03 | `SourceRestoreGameTests.kt` 残留 `menu.slots.drop(46).all { it.item.isEmpty }`，新表恒为46，观察恒真。 | `BLOCKER → resolved`；换真实 external Slot／Snapshot，保留兄弟与守恒，兼修 BatchRestore 弱过滤；第1轮原代理定向通过。 |

无额外 Fowler heuristic smell；上述是具体正确性／测试契约发现，不因文件长度或 adapter 薄而判缺陷。

### Spec

| ID | 原发现／规格 | 裁定与当前状态 |
| --- | --- | --- |
| SP-01 | 触屏返回来源／snapback 分支仍依赖即时预测，违反 spec 28、38；与 ST-02 同修复点，但保留本轴发现。 | `BLOCKER → resolved`；等待回执续接，成功不多 PICKUP，失效取消；第1轮原代理定向通过。 |
| SP-02 | 固定46表的空尾段断言不能观察动态 bank，违反 spec 45、48；与 ST-03 同修复点。 | `BLOCKER → resolved`；真实库存观察与来源／cursor 守恒取代空尾段；第1轮原代理定向通过。 |
| SP-03 | NeoForge LoggingOut 允许 null Connection，首次 ConnectScreen 经 Minecraft.disconnect 可发空登出；Java listener 传给 Kotlin 非空 `connectionClosed`，入口 checkNotNullParameter 抛 NPE。违反 spec 35、37。 | `BLOCKER → resolved`；空通知 noop，非空按引用资格清理，真实 Java callback RED→GREEN；第1轮原代理定向通过。 |

Spec 已核对 fixture 异常／同 UUID、真实 codec／stale 输入与实际注册表，五回调 Connection 传参；无额外缺失／范围扩张发现。以上均静态复审证据，不声称运行了真实 Minecraft 客户端。

### 第1轮定向结论与主代理验收

2026-10-10 批量修复后，前台并行复用上述两位原审查代理。精确修复 diff 留在 `/tmp/opencode/latticeui-review-round1-fixes.patch`，全部源重新 stage 后核验。

- **Standards：** ST-01～03 均已解决；同时核验空登出、未托管输入与测试证据边界，无新增 finding。
- **Spec：** SP-01～03 均已解决；同批 ST-01 通过，spec 28／35／37／38／45／48 受影响验收条件满足，无新增 finding。

未启用第2轮，也未追加广度审查。主代理结合定向结论与修复后的最终完整 JUnit／build／required GameTest 接受实现完成；仅提交本任务，保留用户 `docs/research/` 未跟踪材料，不推送。实际 Screen、传输、配方书／缩放和网络等待手感仍为下述用户待验范围。

## 待用户 Minecraft 验收

1. 双端安装同一新版协议产物；普通无随身访问背包保持原生操作，打开随身模块后体验权威等待。
2. 背包及公共箱子／熔炉／工作台／标准机器均验证左右键、数字／F、Q／Ctrl+Q、Shift、混合拖拽和双击收集；合成产物与装备规则不变。
3. 网络延迟下快速拿起／放下／再拿起、按下与释放修饰键，避免误双击、丢弃数量漂移或永久等待。
4. 关闭再开背包、手动关闭最后 bank 后继续原槽操作、立即重开同来源；旧操作不得影响新访问。
5. 原 GUI 控件、四种配方书窄宽屏、奇数视口与 GUI 缩放、隐藏与编辑；cursor 只出现一份，未绘制库存不能命中。
6. 来源移动／替换、切 Menu／连接／世界、死亡／重连／保留库存重生及创造切换；物品守恒，恢复展示不复活无权来源。
7. 把快捷栏／副手交换绑定到鼠标按钮，在网络等待时点击槽 A 再移向 B，回放目标仍为 A；触屏把 bank 物品拖到不允许放入的槽，归还来源并 snapback，合法放置不重新拿起来源。
8. 从主菜单首次连接、正常退出再连接，以及快速切换服务器；无空登出异常，旧连接通知不清理新界面。

以上为待验清单，不是已执行记录。

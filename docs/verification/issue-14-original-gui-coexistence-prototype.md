# Issue 14：原 GUI 共存的最小验证

日期：2026-10-04。代码基线：`cc33b52011b5d04d2bda39dbdba7613c0480b50e`。

## 结果与证据边界

本票实现真实原版 `ContainerScreen`／`ChestMenu` 旁的一个随身潜影盒，不替换原 Screen、不使用假槽位或第二份鼠标物。自动化已证明服务端的共享交互状态、真实写回、原 Shift 路线与关闭语义；**2026-10-05 用户整体确认“无问题，可标记完成”，本票已结案**。玩家确认与自动化证据分开记录，限定场景的共存可行结论通过；不自动启动 Issue 15／P4。

玩家随后实际启动暴露的桥接接口保留包错误已定向修复；用户另授权叠加合法写回接续已有背包恢复意图。**最新产物／验证以“v0.9 增量：叠加写回接续已有背包恢复”节为准**，前文 jar 哈希保留交付历史，不再代表最新文件。

原型只在精确的原版箱子 Screen／菜单和原生槽表上启用，校验箱子行数 `1～6`；最低演示用三行普通箱子。一次仅支持一个潜影盒，不接入末影箱、编辑器、公共布局持久化、自动避让或第三方 GUI。模块固定放在原 GUI 右侧，约需至少 `522` GUI 逻辑像素宽度；空间不足明确拒绝。resize／GUI 缩放会结束本次访问，需重新悬停来源按已配置的随身容器键（默认 V）。这不是 P4 临时收起／自动恢复的完整交付。

## 实际接入方案

- 真实原槽位对象、索引与 `Slot.x/y` 保留；箱子自己的控制器只附加一个 `27` 槽 bank，三行菜单由 `63` 变为 `90` 槽。附加槽由 `InventorySlotDisplay` 映射至暂态 `LayoutSession(SHARED_OVERLAY)` 的潜影盒模块。原版 Screen 绘制、处理且拥有唯一的 `ChestMenu.carried`。
- 会话绑定玩家、原来源引用／数量／内容和**具体菜单对象**；来源槽按真实 `Slot.container === player.inventory` 识别，不沿用背包固定槽编号。背包仍有 `36` 个 bank，Issue 13 的持久恢复只属于背包；箱子原型不创建或消费背包恢复意图，v0.9 只在同一有效来源合法写回后更新已有背包记录的核验数据。
- 协议版本由 `6` 升为 **`7`**：Open／State／Click 携带实际 `containerId`，服务端另核验当前菜单对象、Ready token 集和原生槽表，编号不是授权。State 被活动宿主接受且模块可见后，客户端准备本菜单的 27 槽镜像，再唯一 Ready；服务端随后才附加槽、绑定真实内容并发送当前菜单完整同步。原生全量／差量同步保留容器编号；pending 内容不暴露。
- 原 `slotClicked` 被限定宿主消费，执行一次当前菜单预测与一次 token Click，不再另发原版点击包。普通拿放、拖拽、收集、数字键、丢弃和 Shift 手势仍由原 Screen／菜单算法产生；pending Open／Close 阻断库存输入，允许关闭。显示、悬停、高亮、界面外判断、浮动物及 snapback 共用附加显示映射。
- `MenuClickGuardMixin` 为支持的原生菜单维护一次操作内的稳定访问。普通收集保留原版两轮，按箱子菜单原槽编号（箱子、玩家）再潜影盒 `0～26` 扫描；按钮 `1` 反转整个序列。Shift＋双击保持同一真实库存范围，不跨区域批量清空。
- `ChestCarriedContainerMixin` 仅截获附加槽 Shift（目标为玩家主物品栏／快捷栏），并将原箱子 `quickMoveStack` 使用的 `slots.size` 上界限定为原生槽数；不复制原转移算法，原箱子 ↔ 玩家路线不把潜影盒当回退目标。菜单 `removed` 在原 cursor 处置前撤销访问；来源移动前守卫复用既有原生库存路径。
- 客户端 Mixin 集中在 `AbstractContainerScreen` 的私有命中、附加槽绘制／高亮、界面外判断、`slotClicked`、手势结束与关闭，以及浮动物／snapback 坐标；通过精确 `ContainerScreen` 与活动 overlay 身份限域。初始化、背景、提示与输入预事件使用 NeoForge。Mixin JSON 将客户端钩子仅注册在 `client`。

P4 可复用菜单绑定／token 授权、同步握手、源守卫、共享 cursor、附加槽显示映射与原 Shift 路线保护；固定右侧摆放、单盒限制和箱子专用形状校验是本票原型范围，不等于通用 GUI、熔炉输出或配方书扩展区域已验证。

## 增量自动化

测试沿用规格已确认的布局会话和真实服务端物品交互会话，不模拟另一套物品规则。

- 前台服务端代理：`/tmp/opencode/issue14-server/`。`red-01.log`／`red-02.log`／`red-04-restore-scope.log` 分别捕获真实菜单共存、未授权源槽隐式扫描和背包恢复范围的行为失败；后续修复。`matrix-03.log` 为 116 required 通过；`green-04-restore-scope.log` 实际为 **117**（纠正代理简述沿用旧计数），构建成功。`remaining-matrix-05.log` 为 **121/121** required 通过，`BUILD SUCCESSFUL in 28s`；之后 `remaining-compile-06.log` 收紧 codec helper 非空类型并编译成功。
- 服务端新增 `OriginalGuiCoexistenceGameTests` 共 14 项：原 Slot 对象／坐标、共享 cursor 与组件写回、pending／Ready／容器编号同步、原／附加 Shift 及满库存、左右拖拽和重复目标／堆叠上限／非法嵌套、两轮双击顺序、同库存 Shift＋双击意图、数字键／丢弃／来源移动前撤销、关闭唯一 cursor 清理、异玩家／旧菜单同 ID／配置失效／迟到 Ready、无关背包恢复保持、`stillValid=false`／坏原槽表、拖拽中同数据替换来源、非零 ID codec 与非法输入。
- 早期 `green-01.log`／`green-02.log` 在原生服务器保存／chunk 卸载阶段超时；前者还包含行为失败，不能称命令成功，保留线程记录 `green-01-shutdown-threads.log`。仅停止了对应运行进程，后续有限时运行正常退出；未将超时改写成通过。
- 前台客户端代理：`/tmp/opencode/issue14-client/`。`layout-red.log` → `layout-green.log` 验证原型摆放／命中与布局不拥有库存输入；`receipts-red.log` → `receipts-green.log` 验证按宿主编号隔离 bank 回执和旧失效拒绝。`client-green.log` 曾有一个既有恢复边界回归，修复后 `client-green-2.log` 成功；其 client/layout 14 份 XML 合计 **183 项，180 通过、3 个既有 Windows 符号链接权限跳过，0 失败／错误**。不宣称跳过项通过或真人客户端已运行。

## 独立复审与最终完整验证

达到候选后按 `AGENTS.md` 做一次 Standards／Spec 双轴广度复审。发现清单、主代理裁定、必要的同代理限定核验，以及主代理最终完整构建结果追加于本节；不以增量结果代替最终验证。

候选实现提交 `bffddfb`；固定复审命令为 `git diff cc33b52011b5d04d2bda39dbdba7613c0480b50e...bffddfb`。Standards 代理 `ses_efaa84357ffeKrGrrJJuLkvYq3` 和 Spec 代理 `ses_efaa84335ffeFXWKsWyBA5aNVT` 前台并行独立只读审查；各报告 2 项，主代理如下裁定，保留原发现历史：

| ID／轴 | 原发现 | 主代理裁定 | 修复／核验状态 |
| --- | --- | --- | --- |
| STD14-01／Standards | 未接管的精确 ChestMenu 即使被第三方追加槽，也因按原生边界守卫而拒绝其普通操作；违反 ADR 0001 的限定作用范围 | `BLOCKER`：须以真实本体访问／已附加 bank 身份启用守卫，未接管菜单保持原样 | 第 1 轮修复，同 Standards 代理限定核验确认解决 |
| STD14-02／Standards | 附加槽／高亮 pose 在 HEAD push、RETURN pop，不满足异常情况下的 `finally` 清理 | `BLOCKER`：薄注入需包围原调用并确保附加平移清理 | 第 1 轮修复，同 Standards 代理确认结构性解决；真人客户端仍待验收 |
| S14-01／Spec | 触屏移动来源在一次原生 release 中发出 pickup、destination、可选 return；第一次后立即 Close 屏障吞掉剩余合法步骤 | `BLOCKER`：同一原生输入调用内须完成剩余原槽操作，访问仍在源移动前撤销；新增连续意图回归，不以独立点击测试代替 | 第 1 轮修复，同 Spec 代理确认实现层面解决；真实手势仍待验收 |
| S14-02／Spec | 来源数字键／Q 操作留下延迟清理，但只在下一次鼠标方法 RETURN 清理，破坏下一手势的双击状态 | `BLOCKER`：清理必须属于发起操作的键盘边界，不污染后续鼠标输入 | 第 1 轮修复，同 Spec 代理确认实现层面解决；真实手势仍待验收 |
| M14-01／主代理 | 已接管菜单被追加未知槽后，拒绝操作产生完整同步时按未知下标访问 bank，实际触发越界异常 | `BLOCKER`：关键拒绝／同步正确性；完整快照限定为已确认表容量，不能暴露未知槽或越界 | 主代理 RED→GREEN 修复，两轴限定核验检查通过 |
| S14-R01／玩家运行反馈 | 普通桥接接口放在 Mixin 配置保留包，真实 runClient 启动触发 `IllegalClassLoadError` | `BLOCKER`：客户端不能启动，直接违反本票真实 GUI 验收；移出保留包，不关闭 Mixin 检查 | 第 2 轮定向修复／原双轴代理核验确认特定类加载缺陷解决；真实客户端重试待玩家 |

主代理在候选提交前额外本地化原型拒绝提示、为标题 pose 增加 `finally`。前台定向命令 `compileKotlin compileJava test --tests ...LayoutSessionTest --tests ...CarriedContainerClientStateTest` 已成功，日志 `/tmp/opencode/issue14-main-targeted-2026-10-04.log`；这不覆盖上述原生客户端手势缺口。

第 1 轮修复：`ownsInteractions` 区分能力与实际接管；未接管箱子不改变点击／收集，已确认的 bank 保持守卫身份，表变形先撤销并拒绝。原 render-loop 中的槽位／高亮调用采用限定 `WrapOperation`＋`try/finally`，render 的渲染态也在 `WrapMethod` finally 清理。鼠标 press／drag／release 和键盘 `keyPressed` 各自进入原生输入边界；源 token Click 先执行，本地授权立即撤销并建立 Close 屏障，仅该 callback 的合法原槽续操作允许走原版包。包顺序为源 token Click → 原槽 destination／可选 return → Close；旧附加槽、其他菜单、嵌套或后续 callback 不获例外，关闭回执屏障不被放宽，清理不再等下一次鼠标输入。

客户端日志 `repair-01-red.log` → `repair-01-green.log` 为真实断言 RED→GREEN，`repair-01-targeted.log` 为 11/11 ClientState JUnit，0 失败／跳过；新增 3 项覆盖连续原槽意图及关闭时序、键盘所属边界、异常／嵌套输入的例外隔离。它们验证生产回执／输入协调公共入口，不宣称已执行真实 Screen 手势。服务端新增未接管追加槽与 compound 来源转移两项，主代理前台 `repair-01-main.log` 123/123 required 通过；服务端代理修复时按构建互斥约定仅编辑，未声称执行了 RED。

主代理进一步在追加槽回归中通过真实 `ContainerSynchronizer` 请求完整同步：`repair-01-sync-bound-red.log` 仅该项失败，错误 `Index 1 out of bounds for length 1`；限定快照容量后 `repair-01-sync-bound-green.log` 123/123 通过。日志均位于 `/tmp/opencode/issue14-server/`；这项不是删除失败证据或扩大第三方适配范围。

### Standards

同 Standards 代理对 `git diff bffddfb...98deddc` 的第 1 轮限定核验：STD14-01 的两条点击守卫已按实际接管身份限域，未接管追加槽的原生 pickup／place 回归与已接管表变形失效通过；STD14-02 在实际 render-loop 调用外以 `finally` 包围附加平移，隐藏槽不 push，原槽直接调用，符合绘制清理约定。检查 M14-01 容量限定，无修复引入的新发现。原报告 2 项均已解决，0 新发现／0 未解决阻塞；不声称客户端渲染异常或 Mixin 真实运行已实测。

### Spec

同 Spec 代理第 1 轮限定核验：对照原生 `mouseReleased` 连续 pickup／destination／return，S14-01 已在本次 callback 保留合法原槽续操作，旧 token 不继续授权、source 移动前仍撤销；S14-02 的 `keyPressed(int,int,int)` 原生边界有本次 finally 清理，不留下一手势。渲染描述符与调用数量、同菜单续操作和同步容量亦检查，无新增阻塞。原报告 2 项在实现层面解决，0 新发现／0 未解决阻塞；实际 Screen 手势仍保留玩家验收。

双轴摘要：Standards 原 2 项／Spec 原 2 项各自解决，主代理 M14-01 亦解决；各轴均无当前最严重的未解决问题。只做广度复审 1 次、修复与同代理限定核验 1 轮，没有增加审查代理或清空发现清单。

### 主代理最终完整验证

```sh
winpwsh -NoProfile -Command './gradlew.bat build runGameTestServer --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

- 前台、明确 `240000 ms` 超时，退出码 0，**BUILD SUCCESSFUL in 27s**。原始日志 `/tmp/opencode/issue14-final-build-2026-10-04.log`。
- `test`、`jar` 和 GameTest 实际执行；生产 Kotlin／Java与测试 Kotlin此前增量已编译，本轮 `UP-TO-DATE`，测试 Java `NO-SOURCE`，`testJunit NO-SOURCE` 不代表普通 `test` 未运行。
- 14 份 JUnit XML：**186 项，183 通过、失败／错误 0、跳过 3**，时间 `2026-10-04T05:50:57.726Z`～`05:51:01.212Z`。跳过项为既有 Windows 符号链接权限场景：LayoutPersistence 的 layout path／restore ancestor 两项，LayoutTransfer 的 mode／missing file／symlink 一项；不是通过或取消测试。
- 专用 GameTest **123/123 required** 通过（107 个既有＋16 个本票真实菜单场景）；覆盖双玩家、既有背包恢复等回归。不是实际双客户端登录或完整客户端 Mixin 应用验收。
- 产物 **`build/libs/latticeui-1.0.0.jar`**：`786387` 字节，SHA-256 `a203ee5b5a44aa42e343accc4b2303d36cd6dd7ba68f9940b3d12ba338c231e3`。比对全部 `210` 个当前 Kotlin／Java 编译类与 jar 字节一致，无缺失／差异；Mixin 与双语 JSON 可解析，箱子 Screen 钩子只注册 client。双端协议 **7**，须同时更新。
- 本轮未运行真实 Minecraft 客户端、脚本截图／操作电脑、RTT／带宽／性能计时；最终真实客户端验收仍交玩家。任务转 `ready-for-human`，未写完成字段，未启动 Issue 15／P4，未推送。

### 玩家启动反馈：桥接接口类加载修复

玩家在上一交付后实际运行 `runClient`，提供启动堆栈，其最内层异常为：

```text
IllegalClassLoadError: com.nullsora.latticeui.mixin.ChestScreenInputAccess is in a defined mixin package com.nullsora.latticeui.mixin.* owned by latticeui.mixins.json and cannot be referenced directly
```

S14-R01 为真实阻塞，不能将上一轮自动化／静态审查改写为客户端已通过。堆栈已精确指出 Mixin 保留包规则，因此无需宽泛猜测或 3～5 个替代假说；先用最小真实类加载回路确认，再移动唯一变量。

- 临时 `MixinBridgeLoadDiagnostic` GameTest 以 ASM 读取实际编译的 `ChestScreenIntegrationMixin.class` 接口名，再通过真实 NeoForge `TransformingClassLoader` 加载该接口；不直接加载 Mixin 类自身，不启动客户端／屏幕／GL，不操作电脑或截图。`/tmp/opencode/issue14-client/bridge-load-red.log` 完整复现同一异常，1 个探针失败、原有场景保持通过；`bridge-load-green.log` 明确记录新接口成功加载，124/124 required 通过（123 既有＋1 临时探针）。
- 仅将普通 `ChestScreenInputAccess.java` 从 `mixin` 移至 `client` 包，更新薄 Mixin 导入、去除 Kotlin 旧导入。两个桥接方法不变；不伪装成 Mixin、不把普通接口追加到 Mixin JSON、不放宽配置包检查，也不修改协议 7 或库存／输入行为。普通类型不应放入 Mixin 保留包；该包剩余类型均为实际 `@Mixin`。
- 临时探针已删除，随后执行清理编译／打包，日志 `bridge-load-cleanup.log`；`bridge-load-artifacts.log` 记录新类存在、旧类及诊断类不存在。没有加入未经确认的内部模拟测试 seam，也没有永久客户端启动／全类转换自动化边界；这是保留的验证限制，不声称这次修复已锁定所有未来客户端启动缺陷。
- 同一 Standards／Spec 代理第 **2** 轮限定核验：新桥接接口在普通 client 包；Mixin 实现与 Kotlin cast 的编译字节码均指向新类型，无 common/server 新引用，旧守卫和 finally 修复不受影响，产物无旧／探针类。Spec 确认 S14-R01 在实现与实际 transforming-classloader 边界解决；两轴无新阻塞。广度审查仍只有 1 次，已使用 2 轮集中修复／定向核验，不增派审查代理。
- 主代理最终再次前台执行同一完整 Windows 命令，日志 **`/tmp/opencode/issue14-bridge-fix-final-build-2026-10-04.log`**：退出 0，**BUILD SUCCESSFUL in 28s**；JUnit **186 项（183 通过、3 个既有 Windows 权限跳过，0 失败／错误）**，XML 时间 `2026-10-04T06:06:12.621Z`～`06:06:16.275Z`；正式 GameTest **123/123 required**（探针已删除，不将 124 当正式数量）。普通 `test` 和 GameTest 实际执行；生产／测试编译及 `jar` 本轮 UP-TO-DATE，jar 已在清理验证中重新打包。
- **桥接修复时的 `build/libs/latticeui-1.0.0.jar`：786376 字节，SHA-256 `b630f6ba4d2288ee8f3189cf04f2eb2634651d2866a70b03d3c2e78bad9ea0c2`**。与当时全部 210 个编译类字节一致；仅有 `client/ChestScreenInputAccess.class`，无旧 `mixin/ChestScreenInputAccess.class`／临时诊断类。协议仍为 7。
- 该回路验证**用户报告的特定类加载错误**，不是完整客户端启动／客户端 Mixin 应用或共存游戏交互。仍由玩家重新 `runClient` 确认启动，再按下方清单验收；`ready-for-human` 保持、不写完成字段，不启动 P4，不推送。

### v0.9 增量：叠加写回接续已有背包恢复

用户接受“只保留已有背包意图，不为叠加首次打开的盒创建背包记录”的方案后明确授权实施。固定增量基线 `a6da40b6d8869ab91dc8933aa79721f5f318d103`，不是此前阻塞修复的追加广度扫描；原发现清单及解决历史保持。

- 原前台服务端代理仅修改 `CarriedContainerAccess.kt` 和 `OriginalGuiCoexistenceGameTests.kt`。`supersedeRestoreSource` 仅在玩家实际背包菜单中替换历史，两个既有调用点共用该策略；箱子合法写回在改变 `CONTAINER` **之前**筛选同玩家／原槽／原引用／种类／数量、合格且完整原生数据匹配的既有记录，再更新其核验与保存数据。没有创建叠加恢复记录、改变背包顺序、放宽移动守卫、修改客户端展示文件或增加协议字段。
- 真实菜单 RED：`/tmp/opencode/issue14-overlay-restore/red-01-same-source.log` 中同来源叠加写回并关闭后，背包 A/B 原序恢复断言失败，命令失败。最小修复后的 `green-01-same-source.log` 124/124 required 通过、正常退出；后续逐组添加保护场景，最终 `green-06-native-archive.log` **129/129 required**、`BUILD SUCCESSFUL in 39s`。`green-04-prewrite-validation.log` 虽 127 项断言通过，但在原生世界保存阶段超时，不计为命令成功；代理仅停止该次自有进程，后续第 5／6 次增量验证及主代理最终运行正常退出。
- 新增 **6 个分组 GameTest**（本票现为 22 个真实菜单场景）：重复合法写回后的 A/B 原顺序与最新库存、新 token／一次 BatchReady 完整同步；结束叠加与 pending Close 保留已有意图、叠加首次打开无意图、背包已主动取消不复活；鼠标／Shift／数字键／丢弃和同数据替换后移回并立即重开不复活；外部内容／元数据、数量还原及禁用能力不刷新失效历史；异玩家、迟到／重复 Close／Ready／Click 不跨来源；实际 `Entity.saveWithoutId`／`Entity.load` 受控原生存档重载保留最新内容、名称／自定义数据及原序，旧 token 仍无效。最后一项不是实际退出重连或真人客户端证据。
- 主代理定向客户端回归 `compileKotlin compileJava test --tests ...CarriedContainerClientStateTest --tests ...ShulkerLayoutTest --tests ...LayoutPersistenceTest` 成功，日志 `/tmp/opencode/issue14-overlay-restore-main-targeted-2026-10-04.log`。客户端生产代码与布局数据格式未改；既有展示／状态测试通过不等于真实 Screen 已恢复原位置。
- 复用原 Standards／Spec 代理对 **v0.9 增量**做一次前台并行独立审查。Standards：**NONE，0 新硬性违反／0 可执行维护性发现**；Spec：**NONE，0 可执行契约发现**。核对 Open／Close、写回前后的核验、原生存档、来源／数量失效、重新授权、客户端展示与导入／重置路径。主代理接受两轴无新发现的结论；当前增量无 `BLOCKER`／`FOLLOW_UP`／`REJECTED` 条目，无须修复／再核验，未重开整票广度审查或增派审查代理。
- 主代理前台完整 Windows 验证沿用上方命令，退出 0，**BUILD SUCCESSFUL in 29s**；日志 **`/tmp/opencode/issue14-overlay-restore-final-build-2026-10-04.log`**。普通 `test` 与 GameTest 实际执行；编译及 `jar` UP-TO-DATE（此前增量已重新打包）。14 份 JUnit XML：**186 项，183 通过、3 个既有 Windows 符号链接权限跳过，0 失败／错误**，时间 `2026-10-04T11:33:50.405Z`～`11:33:54.308Z`；正式 GameTest **129/129 required**（107 既有＋22 本票）。
- **最新 `build/libs/latticeui-1.0.0.jar`：797197 字节，SHA-256 `ba38cad566ab6ece6370810235e72d160aacaf9441c4246fda93573b30f04f6a`**，与全部 210 个当前编译类字节一致。Mixin／双语 JSON 可解析，只有新 client 桥接类、无旧桥接或临时探针类；协议仍为 **7**。
- 实现和自动化已交付，转回 `ready-for-human`；背包原位置／锚点／标题、实际客户端启动及原生完整手势仍由玩家按下方步骤验收。未运行真实客户端、脚本截图／操作电脑或性能／网络计时；不写完成字段、不启动 Issue 15／P4、不推送。

## 2026-10-05 玩家确认与结案

- 最新代码交付 `f74e999` 后，用户明确反馈“无问题，可标记完成”并请求交接。主代理据此接受当前原型与 v0.9 恢复接续增量，Issue 14 记录 `Completion: completed`、`Completed: 2026-10-05`，保留 `Status: ready-for-human` 作为最后 triage 分类。
- 确认是用户对当前交付的整体验收，不是代理执行 Minecraft 客户端，不补写未提供的逐手势结果、截图、双客户端测试或网络／性能计时。上文“待验收”及发现清单保持当时证据边界，不能据结案抹去启动失败或中间超时历史。
- 本票限定的箱子／单潜影盒共存可行结论通过，Issue 15 的完成依赖解除；尚未交付的公共布局编辑／持久化、熔炉、保护区域、自动避让及第三方适配仍按后续票执行。本次未启动后续任务、未改代码或重跑构建，最新产物及自动化仍以上方 v0.9 节为准。

## 玩家验收参考清单（整体确认已接受）

1. 客户端与服务端同时换为本次协议 7 的 jar。在生存模式放置普通箱子；潜影盒直接放在主物品栏／快捷栏并预置不同数量物品。GUI 缩放选能提供至少约 522 逻辑宽度的值。
2. 打开箱子，悬停玩家库存中的潜影盒并按 V（或改绑键）；确认原箱子背景、标签与槽位位置不动，右侧模块有真实内容、来源浅绿。右键仍为原物品操作；不显示第二份玩家库存或鼠标物。
3. 在箱子、玩家库存和潜影盒三区域左右键取放、左右拖拽、普通双击收集；试部分满堆、重复经过同槽与嵌套潜影盒拒绝。核对持有量、全部库存及潜影盒放置后内容，无重复／丢失、无旧坐标命中或输入穿透。
4. 检查原箱子 ↔ 玩家 Shift、潜影盒 → 玩家 Shift，尤其玩家库存满时不会改转潜影盒／箱子；各区域的 Shift＋双击不扫另一真实库存。检查数字键、丢弃与快速连续操作。
5. 操作内容后立即通过鼠标、Shift、数字键或丢弃移动来源；模块先结束，物品可自由移动且已写回内容不丢，旧输入无效。取回后不会自行打开，需要重新 V。
6. 手持物关闭箱子，检查原生只归还／掉落一次；快速开关、pending 时关闭、结束访问再重开、切到另一箱子都没有不可见可操作 bank、旧回执误绑或鼠标物丢失。背包 Issue 13 已有恢复不受无关箱子访问影响。
7. 窗口／GUI 缩放变化、奇数逻辑视口及缩小至不足空间，确认提示可读、显示和命中一致、访问结束且无不可见槽位操作；恢复空间后重新 V。再试不同箱子行数（如大箱子）。
8. 服务端关闭潜影盒能力、来源只在副手／箱子内部、尝试第二盒或末影箱均明确拒绝。若任意完整生存交互、原菜单规则或无重复输入不能成立，记录阻塞并重新讨论，不以普通点击成功缩减目标结案。
9. v0.9：先在背包打开 A/B 两个盒，设置并记下不同位置、锚点和标题变体，正常 E／Esc 关闭。打开箱子，在叠加层打开 **同一个 A** 并取放物品，关闭箱子后再 E：A/B 按原顺序与原展示恢复，A 显示最新真实内容。再重复一次，改为 V 结束叠加后关闭箱子；快速 pending 关闭也不能抹掉既有背包意图。
10. 只在叠加首次打开另一个 C，关闭箱子后 E，C 不应自动加入背包。移动 A 来源再放回原槽、甚至立即 V 重开并改内容，随后 E 仍不自动恢复 A，B 保持；在背包主动结束／移除 A 或导入／重置后，也不能仅靠叠加打开来恢复 A 的旧记录。
11. A 有有效背包意图时在叠加改内容，再正常退出重进／重连后 E，核对原展示及最新库存不回退。此项真人生命周期验证仍依赖原 Issue 13 环境与存档规则，服务端原生 save/load 测试不能代验。

以上清单在 2026-10-04 交付时用于玩家验收，2026-10-05 已收到用户整体接受；用户未提供逐条结果、截图或网络计时。GameTest 的服务端输入序列（含 Shift＋双击意图）仍不等于实际客户端手势证据。

复审修复额外建议：开启原版触屏模式，将活动潜影盒**来源物品**从玩家库存拖到空箱子槽及不能接收的目标（应退回来源）；再用数字键／Q 移动来源、等待 Close 后马上普通双击箱子堆叠，确认下一手势不被旧清理打断。复审与公共协调入口测试不代替这两条真实 Screen 流程。

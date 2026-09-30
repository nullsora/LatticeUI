# Issue 10：随身末影箱访问——候选实现验证记录

任务：[10 随身末影箱访问](../../.scratch/latticeui-core/issues/10-carried-ender-access.md)；依据：[本体规格](../../.scratch/latticeui-core/spec.md)、[ADR 0004](../adr/0004-separate-carried-container-position-history-from-access.md)。固定基线：`c934ce00c59b195f1cbce4ae676683d081247662`。

**2026-09-30：候选实现及定向自动化已完成；主代理独立复审、最终完整构建／GameTest 和玩家验收仍待执行，不作为结案记录。**

## 实现证据

- 小范围泛化既有 `ShulkerAccess`／`ShulkerPackets`／`ShulkerClientState`，以 `CarriedKind` 区分两种来源，保留一份玩家 `InventoryMenu`、一份 cursor、一组稳定的 `46..72` 槽。潜影盒与末影箱二选一，多个末影箱来源不能增加模块或容量；不实现 Issue 11 并行或 Issue 13 自动恢复。
- 服务端末影箱槽 bank 的读、写、移除及变更直接委托请求发送者的 `player.enderChestInventory`，不复制后写回，不读取或写回末影箱来源的 `CONTAINER`。关闭仅撤权并解绑视图，真实末影库不清空；潜影盒继续即时组件写回、禁止套娃，末影箱遵循普通槽放入规则，允许潜影盒。
- Open 仅预留原槽／原引用／原数量及 token。客户端补槽、成功激活可见模块后才 Ready；Ready 前原生完整快照最多 46 槽，包含已经扩展过的菜单。迟到 Ready、旧／伪造／跨玩家 token 不授权。
- 仅登记活动或 pending 的服务端末影箱来源引用；薄 `ItemStack.setCount` Mixin 在实际数量变更前转发撤权规则，关闭时注销引用。菜单内撤权立即取消后续授权，但已通过验证的原版操作在同一 backing 上稳定完成，退出操作后才解绑和重置 quick-craft；不递归调用 `menu.clicked`。真实菜单验证覆盖直接拆分、间接 Shift 合入、双击扫描、原版自动拾取及 `ContainerHelper` 部分清除。
- 末影箱来源加入拖拽分配时结束访问、取消未提交分配并保留整个 cursor；客户端在原版拖拽预览纳入来源前取消，提示重拖。潜影盒既有不可堆叠来源特例保留。普通拿起、Shift、数字键和单个丢弃先关闭再正常移动。
- 保留 `carriedShulkerAccess`，新增独立默认 true 的 `carriedEnderAccess`，不更改服务端配置注册文件。保留可改绑 V 键的 `key.latticeui.shulker` ID，显示名改为随身容器；新增独立默认 true 的 `ender.showTitleByDefault`，每次新开读取。
- `CARRIED_ENDER` 单实例，27 格，带／不带标题 `162×63`／`162×54`；固定本地化末影箱标题、白字、中性已有材质、浅绿来源标记。显示与命中共用变体几何，活动管理／编辑／收起／结束路径复用，不手动添加或 hide/restore；创造物品栏仍只包装原生 46 槽。
- 本地 JSON 仅保存最后一个 `enderPosition`（锚点和网格偏移），与潜影盒八候选池独立，不含来源、token、变体、库存或授权。不导出两类位置；活动模块从保存、导出、导入和本地载入中排除。成功导入／重置清两类位置，失败导入回滚保留；无空间或迟到布局确认不能留下隐形活动模块。

## 已执行自动化

以下均在 Windows 环境前台执行，使用已有离线 Gradle 缓存。日志保存在 `/tmp/opencode/`；最终主代理完整构建结果**尚未执行，不预填**。

### 真实菜单行为 RED → GREEN

命令：

```sh
winpwsh -NoProfile -Command './gradlew.bat runGameTestServer --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

| 切片 | RED 证据 | GREEN 证据 |
| --- | --- | --- |
| 直接堆叠末影箱来源及真实库取放 | `issue10-gametest-red-entry.log`：编译成功后行为断言失败 `direct stacked ender source must authorize` | `issue10-gametest-green-entry.log`：39/39 |
| 来源数量先变更再恢复仍必须撤权 | `issue10-gametest-red-count.log`：行为断言失败 `any actual count mutation must revoke immediately, even before a restoring merge` | `issue10-gametest-green-count.log`：40/40 |

后续测试逐项加入、验证已有实现，不将直接通过的回归测试宣称为新 RED。命令同上；`stable-shift` 轮还在同一调用加入 `compileKotlin compileJava compileTestKotlin compileTestJava processResources`。

| 日志文件 | 结果／新增行为 |
| --- | --- |
| `issue10-gametest-stable-shift.log` | 41/41；间接合入期间真实 backing 稳定，外部数量修改前撤权同步 |
| `issue10-gametest-pickup-clear.log` | 42/42；原版 Inventory 自动拾取、部分 clear、拆分 |
| `issue10-gametest-drag-cancel.log` | 43/43；来源纳入拖拽取消全部未提交分配，后续普通点击正常 |
| `issue10-gametest-switches.log` | 44/44；开关四组合，pending／active 分别关闭 |
| `issue10-gametest-player-isolation.log` | 45/45；两个真实 ServerPlayer 各自末影库，跨玩家 Ready／Click／Close 拒绝 |
| `issue10-gametest-chest-alternating.log` | 46/46；原版 ChestMenu 同库往返、交替两种容器、27 容量、末影库允许潜影盒、持有物关闭 |
| `issue10-gametest-source-moves.log` | 47/47；普通拿起、Shift、数字键、单个丢弃及物品守恒 |
| `issue10-gametest-collect.log` | 48/48；双击间接撤权仍完成本次真实库存扫描 |
| `issue10-gametest-normal-drag.log` | 49/49；玩家格与末影格间正常拖拽，共用 cursor |
| `issue10-gametest-sources-ready-creative.log` | **50/50**；非直接来源拒绝、关闭／替换后的迟到 Ready、创造模式原生包装；包含既有 38 项回归 |

最后一轮 50/50 在布局补充测试和记录收尾之前执行；收尾没有更改生产实现，也没有重跑 GameTest。上述自动化 ServerPlayer 和 ChestMenu 测试不等于真实客户端双玩家或实际放置方块验收。

### 布局／客户端测试

单类 RED/GREEN 日志为 `issue10-layout-{red,green}-{activity,position,persistence}.log` 和 `issue10-client-{red,green}-{kind,geometry,management}.log`，分别验证活动创建、独立最后位置、本地保存、种类及关闭屏障、27 格显示／命中、活动管理按钮。使用 `test --tests <对应类> --offline --no-daemon --console=plain`；RED 均为行为断言失败，不是编译错误。

收尾按顺序运行 `EnderLayoutTest --rerun`：

- `issue10-layout-space-check.log`：无空间／迟到确认／收起测试通过。
- `issue10-layout-import-success.log`：导入成功同时清两类位置，内存及磁盘一致。
- `issue10-layout-import-rollback.log`：真实文件锁 I/O 失败后恢复布局、两类位置及原磁盘内容。
- `issue10-layout-import-filter.log`：活动末影模块不导出；导入及手工编辑本地文件不能重建两种授权视图。

最后一次编译检查及指定五类定向回归：

```sh
winpwsh -NoProfile -Command './gradlew.bat compileKotlin compileJava compileTestKotlin compileTestJava processResources test --tests com.nullsora.latticeui.layout.EnderLayoutTest --tests com.nullsora.latticeui.layout.ShulkerLayoutTest --tests com.nullsora.latticeui.client.ShulkerClientStateTest --tests com.nullsora.latticeui.client.InventorySlotDisplayTest --tests com.nullsora.latticeui.client.ManagementPanelTest --rerun --offline --no-daemon --console=plain; exit $LASTEXITCODE'
```

`issue10-targeted-final.log`：BUILD SUCCESSFUL；编译／资源任务为 UP-TO-DATE（生产代码先前已编译），test 重新执行。读取本轮 `build/test-results/test/TEST-*.xml`：**44 项，失败 0、错误 0、跳过 0**；EnderLayout 7、ShulkerLayout 13、ClientState 5、SlotDisplay 12、ManagementPanel 7。不是全量 JUnit。`git diff --check` 通过。

## 玩家验收步骤（全部待验收）

由玩家自行操作真实 Minecraft 客户端；不通过脚本操作或截图代替验收。准备一堆末影箱、另一个末影箱来源、普通／染色潜影盒、可核对数量的物品，以及实际放置的末影箱。

| 编号 | 操作 | 预期 |
| --- | --- | --- |
| E1 | 生存主栏／快捷栏悬停末影箱按可改绑 V；副手、cursor、容器内部来源尝试；同时再开另一个来源或潜影盒 | 有效来源展开一份 27 格；非法来源拒绝；第二访问明确拒绝，不增加容量。 |
| E2 | 随身取放、左右键、Shift、数字键、丢弃、普通跨格拖拽与双击；放入潜影盒；持有物结束访问／关闭 GUI | 真实库与 cursor 守恒；Shift 只回玩家栏；末影库可放潜影盒；潜影盒仍不能套娃。 |
| E3 | 随身关闭后打开实际放置的末影箱取放，再回随身入口 | 两条入口内容一致，关闭不清库；末影箱来源物品不承担库存写回。 |
| E4 | 移动来源；拆分、合并、单个丢弃、自动拾取合入、指令部分 clear；替换同类同数量来源 | 每次数量或引用变化先结束访问，正常操作不锁死；须显式重开，旧来源不续绑。 |
| E5 | cursor 持有末影箱，拖拽先经过普通／末影格，再将来源纳入；结束后重新拖拽 | 原分配取消，cursor 全部保留，提示重拖；后续首个普通点击正常，无未提交操作残留。 |
| E6 | 分别开关两种服务器功能，覆盖四组合及 pending／活动时关开；交替潜影盒→末影箱→潜影盒 | 只影响对应功能；显示反馈正确，旧 token 不生效，内容与放入限制不串库。 |
| E7 | 重命名来源、切换带／不带标题、分别修改两种默认标题设置；不同 GUI 缩放及奇数窗口 | 末影标题固定本地化且白字，中性材质，浅绿来源标记；潜影盒视觉不变；尺寸与命中一致，每次新开读取独立默认值。 |
| E8 | 管理结束／编辑移除／收起、重开；移动位置；成功／失败导入、重置及无空间 | 不 hide/restore 或自动恢复授权；末影箱仅记最后位置，潜影池独立；成功清两类、失败保留，无隐形可操作库存。 |
| E9 | 生存访问后切创造物品栏标签；关闭、断线及高延迟连续输入 | 快捷栏只出现原生包装与正常 tooltip；无不可见访问或物品重复／丢失，关闭屏障正常。 |
| E10 | 专用服务器两位真实客户端玩家同时访问各自不同的末影库，互相核对实际方块及随身结果 | 各自库存／cursor／授权完全隔离；不因相同来源槽或来源堆数串库。 |

## 剩余验收与风险边界

- 主代理尚需一次独立广度复审及最终完整 `build + runGameTestServer`；不在此记录预填结果。
- 客户端实际绘制、鼠标拖拽取消、提示、开关反馈、缩放与延迟时序未运行；既有客户端状态 seam 和几何测试不能替代这些验收。
- GameTest 使用真实 ServerPlayer／InventoryMenu／ChestMenu，但尚无实际方块入口及两位真实客户端玩家实操反馈。
- 双端需使用本次相同实现；开发阶段按当前协议实现，不提供旧协议迁移。并行访问及 GUI 自动恢复明确不属于本票。

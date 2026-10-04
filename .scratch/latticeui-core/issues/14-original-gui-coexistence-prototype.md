# 14: 原 GUI 共存的最小验证

**What to build:** 在一个原版箱子或熔炉 GUI 旁操作一个随身潜影盒，获得原菜单与附加容器共享交互状态的实际证据，为公共叠加层选择可行接入方式。

Blocked by: 12 — 多容器高级生存操作；13 — 来源核验与访问恢复。
Status: ready-for-human
Phase: P3

依据：[本体规格](../spec.md)、[GUI 技术设计](../../../docs/gui-technical-design.md)。覆盖用户故事 38、41、42、47；验证 O1，作为进入 P4 的阶段检查。

- [ ] 使用真实原版容器 GUI、原菜单和随身潜影盒，不以假槽位或单纯绘制演示代替。
- [x] 原 GUI 的槽位坐标与主体结构保持，附加模块使用自己的显示映射（原 Slot 对象／坐标的真实菜单自动化与限定注入核对；实际客户端画面仍待玩家验收）。
- [ ] 演示原槽位、玩家物品栏和潜影盒间普通取放与共享鼠标持有物，原 Shift 路线不被改变。
- [ ] 验证跨区域拖拽／收集的关键接入路径和来源移动失效；若选择熔炉，包含至少一个输出槽副作用检查。
- [x] 记录实际采用的会话、同步与输入协调方案，以及必要注入的作用范围，说明哪些机制可复用到 P4（技术设计第 15 节与本票验证记录）。
- [ ] 服务端核对物品结果，客户端验证命中与输入不重复消费，关闭原菜单能正确清理附加访问。
- [ ] 形成明确可行结论后才算完成；若完整生存交互或原菜单语义无法可靠保留，记录阻塞并提问，不以缩减目标的成功演示结案。

这是限定场景的技术验证，不提前实现完整公共布局编辑器、自动避让或第三方适配。

## Comments

### 2026-10-04：开始实施

- 用户明确授权 `/implement` core Issue 14，要求基于 subagent 开发、尽量使用前台。Issue 12／13 均已 `Completion: completed`，依赖解除；固定代码基线 `cc33b52011b5d04d2bda39dbdba7613c0480b50e`，当前 `main` 工作树干净。
- 选择真实原版箱子 `ContainerScreen`／`ChestMenu`，保留原 Screen、原槽位坐标与菜单语义，仅在旁边显示一个真实随身潜影盒；不提前实现 P4 编辑、独立布局持久化、自动避让或第三方适配。
- 测试沿用规格中已确认的布局会话与真实服务端物品交互会话，纵向 RED→GREEN；服务端结果及同步可自动核验，真实客户端命中、完整手势与不重复消费由玩家最终验收。不能以服务端自动化代替共存可行结论或直接结案。

### 2026-10-04：代码与自动化交付，转玩家验收

- 候选提交 `bffddfb`，集中修复提交 `98deddc`；前台服务端与客户端 subagent 实现，未使用 background。复用既有 9px 网格／LayoutSession，但只提供箱子右侧固定单潜影盒，不接入公共编辑／保存／自动避让；约 522 GUI 逻辑宽度以下无空间时明确拒绝，resize 后显式重新打开。用户关于网格与避让的询问已按当前原型范围解释，没有据此追加 P4 功能。
- 一次独立 Standards／Spec 广度复审各发现 2 个阻塞，主代理全部接受；第 1 轮修复后，同一批审查代理限定核验确认解决，无新阻塞。主代理额外同步越界发现 M14-01 有真实 RED→GREEN 及限定核验依据。全部原发现与裁定保留在[验证记录](../../../docs/verification/issue-14-original-gui-coexistence-prototype.md)，未重开广度扫描。
- 最终 Windows 前台 `build runGameTestServer --rerun --offline --no-daemon --console=plain` 成功：186 个 JUnit（183 通过、3 个既有 Windows 符号链接权限跳过，0 失败／错误），123/123 required GameTest 通过。日志 `/tmp/opencode/issue14-final-build-2026-10-04.log`；与产物全部 210 个当前编译类一致。
- 玩家产物 `build/libs/latticeui-1.0.0.jar`，协议版本 **7**，须同时替换客户端与服务端。真实客户端 Mixin、命中、触屏连续来源移动／键盘来源操作后双击、跨三区域完整生存手势与快速关闭仍待玩家自行执行；具体步骤及证据边界见验证记录。
- 当前只有自动化／实现层面的共存可行证据，尚未获得真人共存可行结论；因此 `Status: ready-for-human`，不填写 `Completion: completed`，不解除 P4 阶段检查，也不自动启动 Issue 15。未推送。

### 2026-10-04：玩家启动崩溃反馈与桥接接口修复

- 玩家实际 `runClient` 启动报 `IllegalClassLoadError`：普通接口 `com.nullsora.latticeui.mixin.ChestScreenInputAccess` 位于 Mixin 专用包，不能直接引用。这是本票代码缺陷，不是玩家配置问题，记为 S14-R01 `BLOCKER`；旧服务端／普通单元测试通过并未覆盖该客户端接口的实际加载。
- 前台原客户端代理只将接口移至 `com.nullsora.latticeui.client` 并调整引用，方法、GUI 行为、Mixin 配置和协议 7 不变。临时真实 NeoForge 类加载探针准确复现相同异常，修复后 124/124 GameTest（含 1 个临时探针）通过；探针已删除，产物不含旧桥接类或临时类。复用原双轴审查代理第 2 轮定向核验确认此缺陷解决、既有修复不回归，未重开广度扫描。
- 主代理最终完整验证再次成功：JUnit 186 项（183 通过、3 既有权限跳过），123/123 required GameTest，`BUILD SUCCESSFUL in 28s`；日志 `/tmp/opencode/issue14-bridge-fix-final-build-2026-10-04.log`。更新的 `build/libs/latticeui-1.0.0.jar` 为 786376 字节，SHA-256 `b630f6ba4d2288ee8f3189cf04f2eb2634651d2866a70b03d3c2e78bad9ea0c2`。
- 已验证特定保留包加载缺陷消除，但未代玩家执行真实客户端启动或交互；任务仍为 `ready-for-human`，待重新 `runClient` 与原验收清单确认。详细失败／通过、当前产物及边界追加于验证记录；未结案、未启动 P4、未推送。

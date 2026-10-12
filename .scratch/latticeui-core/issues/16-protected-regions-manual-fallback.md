# 16: 保护区域与手动兜底

**What to build:** 公共层识别并避让标准容器主体与已知原版扩展区域，玩家能补充范围或按界面停用，处理自动识别不完整的 GUI。

Blocked by: 15 — 标准容器上的独立公共布局。
Status: ready-for-human
Phase: P4

依据：[本体规格](../spec.md)、[GUI 技术设计](../../../docs/gui-technical-design.md)。覆盖用户故事 38、43、46、47；验证 O2、L3。

- [ ] 标准 AbstractContainerScreen 的主体位置与尺寸形成默认保护矩形，不把整张屏幕当成默认保护区域。
- [ ] 已知原版配方书等外伸区域可补充到保护集合，打开、关闭或移动相关区域后更新布局约束。
- [ ] 编辑时保护区域可理解且不可非法落位，原 GUI 的点击和槽位命中保持正确。
- [ ] 提供手动调整／补充保护范围和按界面停用入口，设置可保存，并明确界面识别键的适用范围。
- [ ] 按界面停用不删除玩家公共布局；恢复启用后仍可继续调整。
- [ ] 不宣称完整识别任意自绘控件；未知界面可使用明确的兜底方式，而非自动拆解它的内部结构。
- [ ] 通过客户端验证配方书开关、手动范围、停用／启用及原控件操作，并通过布局会话测试区域变化和非法落点。

## Comments

### 2026-10-11：开始实施与兜底契约确认

- 用户授权 `/implement` core Issue 16，要求基于子代理开发、尽量不用 background；采用前台子代理。Issue 15 已 `Completion: completed`，依赖解除。固定基线 `e2a4e168b7eff5690b65003d6466c085fd7e72ca`，开始时 `main` 工作树干净；提交本票，不推送，不重开已接受的随身访问重构。
- 沿用本体 spec 已确认的高层测试边界：布局编辑会话（含管理、保护约束和持久化）；既有真实服务端交互测试作回归。不以内部调用计数／替代 callback 代验实际客户端。
- 用户确认界面识别键为**具体 Screen 类 + Menu 类组合**，按既有世界／服务器 `LayoutScope` 隔离。同一组合的不同方块实例共享设置，不按标题、方块位置、尺寸或维度区分；同类自绘 GUI 的差异仍须玩家兜底，不能声称自动识别任意控件。
- 手动矩形保存相对原容器主体左上角的 GUI 逻辑像素坐标，随主体移动；默认保护为主体与已知配方书外伸区域的独立矩形集合，不用其包围框扩大到空隙或整张屏幕。
- 用户明确要求：**所有保护区域等同，自动生成区域也可修改或删除，需显示警告**。保留可恢复默认的入口；未修改的自动区域动态更新，配方书区域的修改仍只在对应原生区域出现时生效，关闭配方书不遗留幽灵保护。
- 按界面停用隐藏公共模块、结束现有随身访问并取消旧输入，保留最小设置入口；不删除公共布局、保护设置或位置偏好。重新启用不自行重开旧访问。保护设置独立于布局导入导出／恢复默认布局，避免分享布局改变接收者的 GUI 兜底策略。
- Windows Gradle 定期编译与单文件 RED→GREEN，最后一次完整 JUnit／build／required GameTest；候选完成后一次 Standards／Spec 广度复审，接受阻塞后复用原审查代理定向核验。真实 Minecraft 客户端验收由用户执行，本票在人工验收前不写完成字段。

### 2026-10-11：实现、复审与自动化完成，转用户验收

- 前台布局／存储及客户端子代理完成独立矩形集合、动态配方书／标签范围、自动与手动区域编辑、即时侧车保存与按界面停用。入口为公共层 ⚙ → 界面保护；停用只留左上角最小 ⚙，重新启用不重开旧随身访问，不改公共布局保存位置。
- 一次 Standards／Spec 前台独立广度复审，接受并修复 4 个阻塞：停用 cursor 层级、新增私有调用链测试、删除默认区域后可见槽位被底层按钮抢点击、停用 E／Esc 原生语义。原两位审查代理第 1 轮定向均确认解决，无新增 finding；Standards 的重复几何校验记录为 `FOLLOW_UP`。完整历史与裁定见[验证记录](../../../docs/verification/issue-16-protected-regions-manual-fallback.md)。未增加第 2 轮或其他广度审查。
- 最终完整 Windows Gradle 退出 0：`/tmp/opencode/latticeui-issue16-main-final-full.log`，`BUILD SUCCESSFUL in 32s`。JUnit 254 项／250 实际通过／4 Windows 符号链接权限跳过／零失败错误；required GameTest 161/161，全部维度保存并正常关服。测试与 GameTest 实际重新执行，编译和 jar 输入未变为 UP-TO-DATE，不据此声称重新编译。
- 产物 `build/libs/latticeui-1.0.0.jar`，1,103,970 字节，SHA-256 `9d2939ed1e84fc3a04a203f449e751d4cf1f30fcefe9a68ed8be90c01fcd2791`；协议仍为 11，双端使用同一新 jar。新配方书 Accessor 仅注册在 client mixin 列表。
- 代码及自动化交付完成，`Status: ready-for-human`。上方实际客户端验收项仍待用户，未写 `Completion: completed`，不解除后续任务完成依赖、不启动 Issue 17、不推送。客户端验收步骤见验证记录末节；不把真实 Slot／FIFO 原语、Button／EditBox、静态注入点契约或服务端 GameTest 扩写为完整 Screen／网络／GPU 操作记录。

### 2026-10-12：用户无法启动，最小签名修复

- 用户真实 `runClient` 日志显示 CLIENT APPLY 失败：第 1 轮修复新增的 `CarriedScreenIntegrationMixin.latticeui$nativeWidgets` 的 `INVOKESPECIAL` wrapper 接收者应为 `AbstractContainerScreen`，实现误写 `Screen`。主代理接受为本票启动 `BLOCKER U-01`，不是缓存／显卡问题；历史自动化通过不代表客户端 weaving 已执行。
- 前台原实施代理先补完整 descriptor 的必要注入契约，RED 为单项断言失败、退出 1；最小修改 handler 首参数后整文件 23/23 GREEN，编译及 build 退出 0。不删注入、不降低 required 次数，不改原控件／槽位操作算法。
- 原 Standards／Spec 代理第 2 轮定向均确认 U-01 签名修复，无新增 finding，原输入保护不回退；不增加广度审查、不改已记录历史。实际启动需用户再次执行，不宣称代理已代跑客户端。本票依旧未结案。
- 修复后完整回归 `/tmp/opencode/latticeui-issue16-startup-final-full.log` 退出 1：JUnit 250 通过／4 个权限 skip／零失败；GameTest 160/161，既有死亡／退出 cursor 守恒用例 path 0 失败。保留为 `FOLLOW_UP G-01`：原因未定位，不因 CLIENT 签名不在服务端加载就声称是 flake。
- 单次临时诊断运行 `latticeui-issue16-startup-probe-observed.log` 退出 0，GameTest 161/161；path 0 实际一组 3 苹果掉落、cursor／库存苹果零。未复现不是已修复；未重复直到通过、不改断言、不扩展服务端任务。临时诊断已全部移除，既有测试与 HEAD 一致，两次结果及限定调查见验证记录。
- 干净产物重新构建退出 0：`build/libs/latticeui-1.0.0.jar`，1,103,969 字节，SHA-256 `1ceecdcfa1a3128ccb328e351fda9f8ffb949478b9bf18b7c40c9501dbc3699b`。全部 292 个 class 与编译输出相同、无诊断标签，协议仍为 11；实际 CLIENT 启动与 Issue 16 操作清单继续由用户验收。

# 09 实机反馈：窗口接缝、悬浮标题与任务栏

Status: ready-for-agent
Completion: completed
Completed: 2026-12-23
Blocked by: 03, 04, 05

规格：[模块窗口 §2～3](../spec.md)。用户确认按五项截图反馈和依附边三态方案调整，复测见 [08](08-minecraft-acceptance.md)。

## 验收

- [x] 同层贴合窗之间存在跨缝的中间窗时，恢复受影响共边及转角；中间窗调至最前或最后时恢复拼接，单纯调整层级不改变侧栏占用。
- [x] 快捷栏即使下方空闲、上方有模块也优先向上展开，仅上方视口空间不足时切换方向。
- [x] 人物与合成模块贴合时，悬浮标题及必要外沿完整显示；依附边部分遮挡时留在原层级，仅对前窗占位越过依附边的区间投影裁切，完全遮挡时不展开。装饰外沿不截断标题或接管按钮命中。
- [x] 物品图标居中缩至 14×14，保留 18×18 按钮、齿轮与状态线。
- [x] 随身容器提示使用当前页来源名和样式；单页无副标题，多页显示含当前页的总数。覆盖切换、最小化、临时隐藏、拆分与合并。

## Comments

2026-12-23：原候选的 07 验证记录保留，本轮另行验证。用户截图显示跨缝残边、标题朝下或缺外沿、任务栏物品拥挤和容器通用名难以区分。贴合与重叠的判断以常态占位为准。

2026-12-23：首次本体检查中 `NativeScreenContractTest` 仍查找宿主直接调用 `WindowComposition.draw`，已改为验证两宿主通过 `ModuleTitlePresentation.renderWindows` 分层提交的实际顺序。两仓串行复跑 `fullCheck --offline --console=plain` 均退出 0，本体 JUnit 795 通过、4 跳过，附属 151 通过，GameTest 185+42 通过。网站 `pnpm build` 通过。

### 独立广度复审（一次）

- R1 `BLOCKER`：快捷栏标题跨过贴合的主库存时，如果置顶窗只盖住标题且半透明，按输入可见区提升会导致标题和外沿缺口。须分离提升绘制范围与命中范围，保留置顶窗最后合成和输入优先权。
- R2 `BLOCKER`：标签和标题分段绘制使用整数 GUI 坐标裁剪。奇数视口、GUI 缩放 2 时，半像素坐标取整会造成裁切与命中相差一列物理像素。须保持边界精度并检查嵌套裁剪恢复。

### 2026-12-23 修复与定向核验（第 1 轮）

原审查代理定向核验通过，无新增阻塞。主代理裁定 R1、R2 均已解除。上述勾选限于实现与自动化证据，实际渲染和操作转 [08](08-minecraft-acceptance.md) 复测。

- R1：`ModuleTitleBars` 分开计算提升绘制与输入区域，`ModuleTitlePresentation` 在允许越过的邻窗之后、置顶窗之前提交标题和外沿。三窗回归验证置顶窗下方的标题仍完整提交，前窗保留命中。
- R2：`TitleScissor` 先换算物理像素再取整，嵌套裁剪取交集并在异常时恢复。`CarriedTabRendererTest` 覆盖缩放 2 下穿过标签内部的半像素区间及命中边界。
- 另由 `ModuleDrawingPlanTest`、`ModuleAppearanceTest` 覆盖横纵向接缝和层级变化，`ModuleTitleBarsTest` 覆盖方向及三态，`CarriedTabHostTest` 覆盖图标矩阵、来源名称和组内数量。

Windows 下在本体、附属目录串行运行 `.\gradlew.bat fullCheck --offline --console=plain`，均退出 0，发布 JAR 隔离和两仓 `git diff --check` 通过。证据见各仓 `build/module-windows-09-review1.log` 和 `build/reports/verification/`。以下为本次复测候选，版本号沿用 1.0.0。

- 本体：JUnit 799 通过、0 失败、4 项因 Windows 符号链接权限不足跳过；GameTest 185 通过。`latticeui-1.0.0.jar` SHA-256：`8cb8dfd36bdfba3297351731bf8fdbf9f135bc5e287b127c671dc45a10086dd9`。
- 附属：JUnit 151 通过、GameTest 42 通过，无失败或跳过。`latticeui_compat-1.0.0.jar` SHA-256：`33ba4490fb9710ceff2c2c8c1a84e10bcf4b9ef1e945764d7bcd2337ccf015d3`，与 07 候选相同。

### 2026-12-24 追加实机反馈：悬浮标题侧边拼接

标题展开时沿用常态左右接缝，在生成转角前消除共享竖边，并裁掉贴合邻窗侵入标题的装饰。实际重叠窗口的外沿、依附边投影和点击范围保持原规则。`ModuleTitleBarsTest` 覆盖双侧接壤、左侧真实遮挡与右侧关闭按钮、方向切换和收起恢复。`ModuleRenderingTest` 原先在接缝处要求竖边像素，改为验证扩宽标题底沿和下一行透明，保留独立悬浮库存边框与提交顺序检查。

两仓按本体、附属顺序执行 `.\gradlew.bat fullCheck --offline --console=plain`，均退出 0，发布 JAR 隔离通过。见各仓 `build/module-windows-side-trim-verify.log`。本体 JUnit 801 通过，4 项因 Windows 符号链接权限跳过，GameTest 185 通过；附属 JUnit 151、GameTest 42 全部通过。

本次独立复审未发现阻塞。`FOLLOW_UP`：可在标题层单独补一个没有中间窗的跨置顶层用例；底层 `ModuleDrawingPlanTest` 已单独覆盖该规则。实机视觉复测留在 [08](08-minecraft-acceptance.md)。

最新本体 `latticeui-1.0.0.jar` SHA-256：`51cfc8d2ab65b7199589a040b8fe6697da9e30751792cdbdfd2d80284f259d1d`，附属包不变。

### 2026-12-24 追加实机反馈：前窗齐边时保留完整悬浮标题

用户确认前两项侧面接缝问题已解决。剩余截图中，绿色潜影盒的常态上沿与主物品栏上沿齐平，只有装饰外沿伸入悬浮标题。原实现将本体遮住的区间全部向上投影，误裁掉右侧标题及按钮。

`ModuleTitleBars` 分开计算依附边覆盖和标题裁切。部分齐平时保持原层级，保留标题、按钮命中与前窗外沿；前窗占位真正进入标题区域时才投影裁切。整条依附边被遮挡时仍不展开。`ModuleTitleBarsTest` 和 `CarriedTabRendererTest` 覆盖截图场景、上下方向、混合遮挡与越界后的半像素裁剪。独立复审未发现阻塞，主代理验收通过，实机观感待 [08](08-minecraft-acceptance.md) 复测。

两仓串行执行 `.\gradlew.bat fullCheck --offline --console=plain`，均退出 0，JAR 隔离通过。见各仓 `build/module-windows-flush-edge.log`。本体 JUnit 803 通过，4 项因 Windows 符号链接权限跳过，GameTest 185 通过；附属 JUnit 151、GameTest 42 全部通过。

本轮复测用本体 `latticeui-1.0.0.jar` SHA-256：`396802ef7928654c018951944fc0190534f805e8d512c98bda7217f5578e143a`，附属包不变。

2026-12-24：用户复测后确认齐边误裁已解决。连同此前确认的两处侧边拼接修复，本轮截图反馈已处理完毕。

# F8 分段诊断：背包与公共叠加层

日期：2026-10-28。状态：**诊断工具已通过完整自动化；待用户采集新版F8日志，未定位或修复本轮性能下降，未运行图形客户端。**

后续：已收到2437帧的新版背包日志，用户随后授权尝试缓存／拖放后更新。本文保留原诊断工具的交付记录；当前占用发布策略及候选验证见[占用区域缓存试修](occupied-area-cache-20261028.md)，不再把下文“未改变发布策略”当作试修后的现状。

2026-10-29新增的开屏前预备、schema=3有界时间线及固定JEI实际重排探针另见[F8事件关联诊断](f8-event-diagnostics-20261029.md)；下文schema=2是前一轮记录，不代表新版覆盖范围。

## 范围与授权

- 用户报告背包拖动模块时明显卡顿，公共叠加层相对较轻。已有F8样本为1241帧，宿主render提交平均约1.63ms、最大约2.97ms，布局计算及放置评估全段累计约1.41ms，混合USE／EDIT。旧计时不含Render.Pre占用发布，不能用该样本认定或排除它是根因。
- 用户先考虑占用缓存，随后明确**先不修性能／不改占用更新策略，只增强F8以排查**；再确认两个宿主共用录制逻辑，并明确本轮无需复审。没有启动独立审查或实现子代理。
- 固定点：本体`6bedad75ba5b67bb17e998a6b4e037bb910ca2f2`，附属`4f98dec528c955c4a16acb15fc92692d16b83e70`。保护原8份规划／领域tracked改动、ADR0008与研究文件；原tracked diff SHA-256仍为`d6e8183dae84aa10369264460e4f10c9dd3953990038c43ff51afc4d2b84a3e3`。基线及日志归档位于本机`/tmp/opencode/latticeui-f8-diagnostics-20261028/`。
- 用户确认测试路径为可控时钟的统计汇总，以及真实宿主帧／输入／占用发布接线。不启动Minecraft图形客户端，不操作生产存档，不把headless／编译契约当作实机性能证据。

## 使用方法

背包与已支持的公共容器均使用**F8开始，再按F8停止**；长按重复不反复切换，文本框聚焦时也可使用。录制中显示REC，宿主结束时自动输出。共享逻辑集中在`UiPerformanceMeasurement`；宿主只提供自身状态和真实接线。

停止后从游戏运行目录`logs/latest.log`复制**该次录制所有`LatticeUI UI measurement`行**，不再只复制第一行。首行含`schema=2`及`host=BACKPACK`／`SHARED_OVERLAY`；后续行按phase和stage拆分。

建议预热后分别录制，保持物理窗口、GUI缩放、帧率上限／VSync、资源包、物品及已展开模块不变：

1. 背包USE静止约10～15秒。
2. 背包EDIT静止约10～15秒。
3. 背包EDIT连续拖动、放下同一模块约10～15秒，包含几次明确放下；注明模块名称，尤其是否为E／设置按钮所在的控制模块。先开始F8再开始手势。
4. 在公共容器中做对应的静止与拖动采样，注明容器类型及实际模块数量；两个不同宿主画面不能直接当成完全同条件的性能对照。

这些步骤由用户自主执行；还未收到增强版F8的实际数据，不宣称卡顿改善。

## phase 与 stage

phase为`USE`、`EDIT_IDLE`、`MODULE_DRAG`、`PROTECTION_DRAG`。模块拖动段依据真实模块输入capture，包含按住尚未移动的部分；放下回调按进入时的拖动状态归类，不能被释放后的EDIT_IDLE掩盖。帧间隔归给前一帧phase。

| stage | 实际范围 |
| --- | --- |
| `screen_pre` | 宿主Render.Pre处理，包含本帧占用发布 |
| `geometry_publish` | 本体占用发布：读取当前视图、绘制计划、投影与缓存复制 |
| `geometry_project` | 发布内部的矩形收集、裁剪及去重 |
| `drawing_plan_build` | 仅绘制计划cache miss时的真实创建，不计cache hit为重建 |
| `widget_rebuild` | 宿主控件／管理面板重建，包含其内部占用发布 |
| `input_press`／`input_drag`／`input_release` | 实际受测输入route；放下中的编辑保存和重建耗时包含在release内 |
| `host_render` | 背包原有render区段；公共层为既有原生AbstractContainerScreen render wrapper的同步区段，不包含外层所有mod／配方页代码 |
| `overlay_render` | 公共层Post中的模块／bank／管理UI绘制区段 |
| `screen_tail` | 两宿主最终tooltip与唯一cursor通道 |
| `screen_pre_to_post` | 从该宿主Pre入口到LOWEST Post尾部，包含区间内其他监听器及等待，不是本体独占CPU时间或整个客户端帧 |
| `frame_start_interval` | 相邻宿主Pre入口的墙钟间隔，包含帧率限制、VSync、其他游戏工作等；不是纯CPU耗时或FPS测量 |

各项给出calls、total、avg、max、`p95Upper`、超过16.7ms及50ms的次数。P95为固定256个0.1ms桶得出的**上界**，不是精确百分位；超过25.5ms的尾桶以实际max作为上界。阈值只是参考，不代表玩家的目标帧率预算。保留max及慢回调次数，不能只看P95或平均。

**父子stage是包含关系，不能相加求总耗时。** 例如screen_pre含geometry_publish，后者可能同时含drawing_plan_build和geometry_project。相同stage的嵌套route只计最外层一次，但顺序分派的route仍分别计数；calls不等同物理鼠标事件数。原有layout两阶段delta仍互不重叠，但也不能再与输入／绘制parent相加。

首行另记frame starts／completed／unfinished，native render被取消或省略时不会假装存在完整render样本。缺失Post不会把下一帧变成一个超长包络。录制保留可见模块、真实槽位、物品堆及占用矩形／绘制quad数量范围，便于核对场景。

计时为渲染线程上的经过时间，包含同步提交或driver等待，不是线程独占CPU时间、GPU完成耗时、内存分配分析或整客户端FPS。JEI自身转换／重排没有单独插桩，可能落在包络或帧间隔内，不能将其剩余差值直接归因于JEI。

## 默认开销与行为保持

- 只有显式F8录制时读取新增时钟、累积桶、采集可见槽位计数；不逐帧写日志，不无限保存逐帧或输入payload。共享层只扫描原生槽与实际可见bank，不为计数遍历全部隐藏bank。
- 两宿主共用统计器、按键去重、phase分类、native render作用域计时、作用域寿命与绘制计划采样工厂；原有几何cache命中规则不变。无录制时计时入口直接返回，不读取时钟。
- **占用仍按原Render.Pre及控件重建时机发布，拖动预览仍发布。** 没有加入dirty cache、仅drop发布、节流或JEI矩形缓存，没有改变查询或避让结果。
- 普通按键、原生Menu／Slot、唯一cursor、授权／FIFO、关闭生命周期保持；新增F8旁路只控制本地诊断，不用于业务授权。公开几何getter与附属源代码未改。

## 当前验证

- 已取得编译成功后的行为RED→GREEN：phase拆分2项；嵌套stage与未录制无时钟4项中2项RED；Pre包络／帧间隔6项中2项RED；慢release尾部统计8项中2项RED；统一按键／跨录制寿命10项中2项RED。
- 实际绘制cache miss观测另有2项行为RED，随后接线；真实宿主接线另外3项ASM契约RED单独标识，**不冒充绘制或输入实机行为RED**。
- 日志前缀`D:\Temp\latticeui-f8-`，失败与成功分开保存。首次构建前发现的是一个IDLE Gradle daemon，`--status`确认无活动构建后才串行测试，未停止用户进程。
- 本轮按用户要求不复审、未自动提交／推送，性能问题仍待实际新日志定位。

### 最终自动化与产物

所有Gradle均经Windows PowerShell串行执行，未启动图形客户端。行为slice、编译契约及完整回归的日志各自保留，没有覆盖失败记录。

- 本体`clean fullCheck test --rerun --offline --no-daemon --console=plain`最终退出0；实际JUnit为410 discovered／406 passed／0 failures/errors／4既有Windows symlink权限skip。新增14项可控时钟／真实cache行为与3项接线契约均通过。真实GameTest新日志139 started／139 complete／全部required通过，required／optional failure均0；发行物隔离检查通过。
- 附属`clean build test --rerun runGameTestServer writeCompatRuntimeArtifacts generatePomFileForMavenJavaPublication --offline --no-daemon --console=plain`最终退出0；实际38 JUnit无failure/error/skip，真实11 GameTest完整通过、required／optional failure均0。附属源码没有变化。
- 首次完整回归成功后，将背包原有手写render计时也收拢到同一作用域实现；再次完整验证的最终日志为`D:\Temp\latticeui-f8-final-cohesive-core.log`及`latticeui-f8-final-cohesive-compat.log`。首次成功的`final-core.log`／`final-compat.log`与报告保留为中间记录，不充当清理后最终证据。
- 重新核对实际jar、POM及runtime-artifacts：无target／JUnit／GameTest／fixture或新诊断测试打入发行物，common Interface不链接客户端或可选目标，附属保持公共Interface消费；新增F8 stage／phase类存在，runtime manifest两jar hash与实际产物一致。
- 最终本体`build/libs/latticeui-1.0.0.jar` SHA-256为`3eb52d08d0f5db03f15c5adff645d4d3ce642eed6b8e0d7a6be416a6e4de538f`；附属`latticeui_compat-1.0.0.jar`为`a3484bdfd2bc6a00e0d4f1c389ab8da75945869a81fbfdb180db5cd8bc4a0c1f`，与上轮一致。
- 归档位于本机`final-cohesive-core/`、`final-cohesive-compat/`、`artifact-audit.log`、`runtime-artifacts.json`和`final-validation.json`；原输入／控件／overlay绘制方法提取前后文本核对一致，公开几何getter、投影器及LayoutSession保持原字节，保护文件hash仍匹配。

这些结果验证诊断统计与接线，不是实际woven事件、GL或新客户端性能测量。请重启客户端后按上方步骤录制；卡顿根因和缓存／更新策略是否需要修改仍待这些数据，不在本轮冒称解决。

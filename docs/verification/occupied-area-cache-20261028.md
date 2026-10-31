# 占用区域缓存与模块拖放后更新试修

日期：2026-10-28。状态：**候选试修已通过完整自动化与产物核对，待用户同场景F8验收；不宣称卡顿已修复或根因已确认。**

## 授权与依据

- 增强F8后的BACKPACK实际样本共2437帧／40.43秒。MODULE_DRAG共662帧，Pre→Post均值31.456ms、最大743.767ms、40次超过50ms；宿主render均值1.912ms，占用发布均值0.053ms、最大0.759ms。USE／EDIT_IDLE包络均值1.524／2.032ms，均无超过16.7ms样本。
- 这些数据缩小了慢区间，但没有单独测到JEI比较／重排，也没有证明JEI是根因。用户随后明确要求“试一下按之前那个方案修复”，允许从只诊断转为**缓存占用区域、模块拖放结束后更新**的候选修复。
- 用户确认测试seam：真实布局会话→占用投影→公开几何快照，覆盖两宿主的拖动稳定、放下／取消、缩放、隐藏、面板、关闭／切屏；不启动图形客户端，实际卡顿由用户用F8验证。沿用此前无需独立复审的要求，未启动子代理。
- 本轮固定点不变：本体`6bedad75ba5b67bb17e998a6b4e037bb910ca2f2`、附属`4f98dec528c955c4a16acb15fc92692d16b83e70`。既有规划／领域／ADR／研究与F8改动在`/tmp/opencode/latticeui-area-cache-20261028/before/`及`baseline.json`保留，不提交或推送。

## 实际策略

两个宿主的原Render.Pre和控件重建入口仍检查占用，但共同交给`HostAreaPublication`：

1. 比较实际几何输入：GUI宽高、模块身份／类型／变体／可见性／收起状态／边界、管理／就地编辑／弹出面板边界、控制入口及公共层开关。不用持续变化的布局计算计数作为缓存失效条件。
2. 模块拖动期间，对外投影使用`ModuleView.committedBounds`，以不拖动的几何生成同样裁剪的外沿。预览offset、有效性及offscreen标志不使占用变化。首次发布刚好处于拖动中时也能从已提交边界构造，不依赖先录到一帧静止。
3. 可见控制模块自身的最终／已提交边界优先于另行传入的controls；后者只用于没有可见控制模块时的宿主fallback。这样既阻止拖动时按钮重建发布预览，也防止取消后尚未重建的旧按钮边界再次发布预览。
4. 没有几何变化时，既不重新投影，也不复制／发布新的公开快照。面板或裁剪变化只重新投影，模块几何不变时重用已提交绘制计划；投影结果值相同时也不重发。
5. 放下、取消、resize、隐藏／恢复、变体、原生保护区域或界面开关变化后，下一次既有发布入口使用最终状态；不引入新tick、延迟队列或保存动作。**不是冻结所有UI**：拖动期间真实面板的打开／关闭仍刷新自身区域。
6. 每个宿主寿命各有缓存；关闭释放缓存并撤销原发布者。拒绝非创建线程的更新，避免目录拒绝该更新后，缓存却错误地把它记为已发布；旧宿主不能撤销新宿主。

实际绘制、命中和原生库存仍读取原先的实时视图及绘制计划。拖动预览照常移动，JEI避让只在已提交位置变化后跟进，因此**编辑拖动时允许预览暂时经过JEI原侧栏，不要求侧栏实时追着预览重排**。

公开getter、几何目录、原投影算法、布局会话、输入／唯一cursor／授权与FIFO没有改动。附属源码保持不变：`JeiExtraAreas`仍被动读取公开快照，并且每次返回新的可变`Rect2i`副本，不缓存可被其他调用方修改的原生矩形，也不改变查询runtime。

## 自动化证据与限制

- 真实布局／管理面板／公开快照的行为RED→GREEN：模块拖动提交位置2项、静态／取消复用2项、紧凑控制模块旁路2项、非宿主线程缓存污染2项、关闭寿命2项、取消控制拖动后的旧widget边界2项。失败均为编译成功后的断言失败。
- 新增行为共18项，另包括尺寸取消offscreen拖动、面板／变体／隐藏／保护／开关失效、冷缓存拖动。原有精确外沿／弹出面板／公开寿命测试也接入相同生产发布模块。
- 1000次静态检查与10次移动预览加取消，在可控时钟的实际F8输出中只产生1次`geometry_project`和1次发布计划创建；同时公开快照保持同一不可变对象。此处证明重复工作消除，不是客户端耗时或帧率提升。
- 真实两宿主调用共同发布模块、撤销与F8计时另有ASM接线契约；其RED单独记录，不冒充woven事件或GL行为。
- 首次扩展矩阵有2项测试fixture错误：选择的面板消失检查点落在原有控制模块内，修正为远离模块的坐标后通过；未为此更改生产代码。原失败日志仍保存，不当作缺陷RED。
- Windows Gradle日志前缀为`D:\Temp\latticeui-area-cache-`；完整验证前归档全部slice日志及报告。未运行图形客户端、不操作生产存档，不将候选机制或自动化通过说成根因已确认／卡顿已解决。

### 最终验证与产物

- 本体Windows `clean fullCheck test --rerun --offline --no-daemon --console=plain`退出0；JUnit实际428 discovered／424 passed／0 failures/errors／4既有Windows symlink权限skip。新18项行为测试全部通过。GameTest新日志139 started／139 complete／required和optional失败均0。
- 附属Windows `clean build test --rerun runGameTestServer writeCompatRuntimeArtifacts generatePomFileForMavenJavaPublication --offline --no-daemon --console=plain`退出0；38 JUnit及11 GameTest完整通过，无failure/error/skip。附属源码及发行jar未改变。
- 发行物隔离、common/client链接、公开Interface消费、POM与runtime-artifacts hash核对通过。两真实宿主均引用`HostAreaPublication`，新缓存测试未打入jar，原F8类与计时仍在。
- 本体`build/libs/latticeui-1.0.0.jar` SHA-256：`e23c1ad508412f20d4abd06f0fa9c7ae91c5969fb641341b4542510d29336d4f`。附属`latticeui_compat-1.0.0.jar`：`a3484bdfd2bc6a00e0d4f1c389ab8da75945869a81fbfdb180db5cd8bc4a0c1f`。
- 日志／报告归档于本机`/tmp/opencode/latticeui-area-cache-20261028/slices/`、`final-core/`、`final-compat/`、`final-validation.json`、`artifact-audit.log`及`runtime-artifacts.json`。本轮10个路径相对原F8基线发生变化；原输入、原生绘制、唯一cursor、控件重建、dispose方法体逐字一致，公开几何目录／原投影算法／LayoutSession及附属源码未改。
- 原8份规划／领域tracked diff SHA-256仍为`d6e8183dae84aa10369264460e4f10c9dd3953990038c43ff51afc4d2b84a3e3`，原ADR／研究hash匹配；两个HEAD及空暂存区保留。未复审、未提交／推送，未自动关闭任何客户端验收或性能排查事项。

## 客户端对照

替换本体jar并重启客户端；附属无需代码更新。保持此前窗口`2560×1351`、GUI`640×338`／scale=4及帧率上限／VSync、模块、物品、JEI配置一致，先预热。

1. 背包分别录USE静止、EDIT静止、连续拖动并放下；再拖动E／设置控制模块，包含紧凑款。
2. 对照`MODULE_DRAG screen_pre_to_post`及`frame_start_interval`的均值、max及超过50ms次数，不只看`geometry_publish`。若尖峰转移到放下，明确记录，而不是以拖动平均下降宣告成功。
3. 检查放下后JEI避让更新；取消后回到原位置；管理面板／弹出面板、resize、隐藏、开关及关闭／重开后不残留避让区域。
4. 公共容器做同样检查，注明容器与模块数。给出同次全部`LatticeUI UI measurement`行，保留未试修的原样本作对照。

F8保留原schema和phase。`geometry_publish`现在包含轻量缓存检查，`geometry_project`只记录真正投影；录制在缓存预热后开始时，该stage可能完全没有行，不代表漏接线。`drawing_plan_build`包括真正创建的渲染计划和占用发布计划；`drawing quads`范围指用于公开占用的已提交计划，不用它判断拖动预览是否绘制。父子stage不可相加，P95仍是直方图上界。

若同场景长尖峰仍在，或仅转移到放下，本次机制不能作为完整性能修复结案；继续针对JEI消费后的比较／重排及其他Pre/Post监听器建立取样。

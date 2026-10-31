# F8 事件关联诊断：开屏、随身恢复与模块放下

日期：2026-10-29；范围更新：2026-10-30。**按用户要求，已移除注入JEI内部的性能探针、插件、包装器及专用测试；保留本模组自身F8、初始化／恢复／拖放及extra-areas适配计时。本次是清理，不是性能修复。** 下文最终验证与交付是10月29日的历史记录，其jar哈希不代表清理后的产物。

## 授权与边界

用户确认占用缓存试修明显改善持续拖动，但界面打开、稍后增补潜影盒／末影箱模块、停止拖动仍有独立短卡；“重绘”指怀疑JEI避让重排，而非普通逐帧绘制。用户要求修改测试录制、开子代理实施，并明确选择**完整诊断，无需复审**。

本轮只增强诊断，不修改已提交几何缓存、随身容器恢复／保存、原生库存授权与FIFO、查询stamp、绘制／flush或唯一cursor策略。最终图形客户端操作由用户自主执行，不启动GUI、不操作生产存档。未经新的真实录制，不能认定JEI根因或宣布短卡修复。

保留的测试覆盖可控时钟的共用统计／生命周期、两真实宿主的初始化／恢复／输入／占用接线及公开Scope行为；不为测试增加生产启动／时钟后门。JEI内部探针及其专用测试现已删除。

本轮基线与原改动副本在`/tmp/opencode/latticeui-f8-events-20261029/baseline.json`及`before/`。原本体候选为`e23c1ad508412f20d4abd06f0fa9c7ae91c5969fb641341b4542510d29336d4f`；原附属为`a3484bdfd2bc6a00e0d4f1c389ab8da75945869a81fbfdb180db5cd8bc4a0c1f`。两仓库HEAD、空暂存区及既有规划／领域／ADR／研究工作须保留，不自动提交或推送。

## 使用方式与覆盖起点

1. 更新**本体和附属两个jar**并重启客户端。当前不向JEI内部织入性能探针。
2. 在已连接游戏、**没有打开任何Screen时按F8并松开**，看到预备提示。
3. 打开生存背包，或本体支持的公共容器；录制从本体的**LOWEST `ScreenEvent.Opening` hook**开始，先于随后Init。
4. 保持录制，等待随身容器恢复；再进入编辑模式，移动／放下模块，包含原位放下和取消。复现后再按F8停止，或关闭宿主自动输出。
5. 对另一个宿主重新预备并重复；每个录制拥有独立编号，不把两宿主拼成一个连续会话。
6. 从`logs/latest.log`提供该次**全部`LatticeUI UI measurement`行**，包括聚合、probe声明和时间线，而非只有首行。

屏内直接按F8仍可即时开始／停止、文本框聚焦时仍可使用、长按不重复翻转，录制中保留REC。再次在游戏中按F8可取消预备；不支持的GUI会消耗并取消预备，而不是静默延续到下一张界面。断线、环境改变、替换、初始化失败和退休宿主均不得把录制带到后继界面。

**不是完整的开屏请求计时。** LOWEST Opening之前的Screen构造与其他监听器已发生，均不包含；更早的游戏逻辑、服务器打开容器等待也不包含。若第一次卡顿落在这个起点之前，仍需用户在开屏前开启JFR／其他采样。日志`origin`与`coverage`明确区分预备开屏与屏内F8；预备时初始尺寸／可见数量尚未知，0值不是一次真实的窗口缩小或模块消失。

## 三类事件及后续帧

共用录制器输出`schema=3`，保留既有phase和inclusive stage统计，并增加本地`recording`、事件`id/parent`、帧编号及占用值变更`geometry` revision。编号仅用于这次采集，不记录玩家、世界、物品payload、服务端token或文件路径。

| 范围 | 主要标记／stage | 解释 |
| --- | --- | --- |
| 开屏／宿主初始化 | `opening`、`host_init`、`host_attach_work`、`host_attach` | 事件hook后的初始化与真实宿主创建／接管；父子区段可能重叠 |
| 随身恢复 | `restore_request`、`restore_sent`、`restore_wait`、`restore_reply`、`restore_grant`、`restore_grant_committed`、`restore_complete/rejected` | 请求和发送是不同时间点；wait含网络及主线程调度等待，不是渲染线程独占耗时；reply/grant记录真实调用，不从模块数推算JEI调用 |
| 模块放下／取消 | `module_drop/module_cancel`、`input_release` | 标记真实布局capture结束；后续帧即使phase已回到EDIT_IDLE，仍保留最近里程碑关联 |
| 占用改变 | `geometry_changed`、`geometry` revision | 仅实际公开占用值变化递增，不把缓存检查次数当作发布／JEI重排次数 |
| 后续渲染 | `timeline=frame`、`afterEvent/afterMilestone`、`frameState`、`duration/interval` | 关联最近事件、前一帧phase与帧间等待；只是有序上下文，不证明某事件导致该帧变慢 |

同一个恢复回包中，多个grant的激活／控件重建／占用发布是同步主线程操作，JEI可以只在下一次render轮询读到最终集合。必须观察实际probe调用，不能根据`restore_grant`或`geometry_changed`次数认定JEI重排了同样次数。

## 容量、默认开销与统计限制

- 只有显式录制读取新增时钟、记录事件与采集库存计数；预备不启动逐帧计时。非录制scope返回空，不读时钟。可选探针不得在getter中启动查询、probe或业务保存。
- 停止时一次输出，不逐帧写日志。一般事件保留512个（最初64和最近448）；另保留最近64个核心触发／几何anchor，去重后最多576个事件。高频JEI调用不能仅凭一般环形池覆盖而抹掉恢复／放下anchor；超过anchor自身容量仍可能遗失，需看`anchorOverflow`。
- 帧最多128个（最初16和最近112）。只保留事件后8帧窗口或达到16.7ms参考阈值的包络／帧间隔，不无限保存所有原始帧。
- `eventOverflow`指一般事件池覆盖次数，可能被覆盖的同一事件仍由anchor池保留；`frameOverflow`和`anchorOverflow`分别标记对应池覆盖。不把这些数直接解释为丢掉的独立物理事件数。
- 日志`frame_id=latest_core_Pre`：帧外回调对应最近一次本体Pre，而不是凭空创建新帧。`frameState`区分包络内与包络间事件；`afterMilestone`不会被JEI轮询改写为新的核心触发。
- 时间是渲染线程经过时间或墙钟间隔，包含同步等待，不是独占CPU、GPU完成时间或FPS。父子stage不能相加；P95仍是固定直方图的保守上界。
- 插桩本身会增加计时及有界事件构造的开销，尤其候选搜索频繁时；采样结果不等同无录制运行成本。需要同条件复现与栈证据交叉判断。

## 附属自身适配计时的边界

仅保留`jei_extra_areas`：测量本附属公开handler中的占用读取／转换，不测量JEI内部消费、重排或绘制。它直接使用本体client-only公开`ClientUiDiagnostics`并在finally关闭Scope，不经过Mixin或通用包装器；无当前Screen时直接返回空。

公开诊断stage仅剩`JEI_EXTRA_AREAS`、`RESTORE_REPLY`和`RESTORE_GRANT`，后两者用于本体随身恢复。`support`声明与实际调用分别输出，未观察不表示0成本。不扩张查询反射桥、不新增探针。

## 当前自动化证据

- 本体初始事件／后续帧、开屏控制器、几何值变更、真实放下／取消、恢复等待／处理均保留定向RED→GREEN。ASM方法描述符与Kotlin internal编译名问题另行修正，静态接线失败不冒充性能行为RED。
- 本体阶段最终`quickCheck`为445 discovered／441 passed／0 failures/errors／4既有Windows symlink权限skip，已归档`core-stage-final/`。
- 主代理另补“恢复／放下之后继续大量JEI调用”的真实可控时钟回归，先断言失败，再修复anchor独立保留及外层duration完成；随后48项定向测试无failure/error/skip，证据在`core-anchor-retention/`。
- 部分早期运行遇Mojang元数据下载错误，保留原日志并离线重跑；不将环境失败算作行为RED。日志使用唯一`D:\Temp\latticeui-f8-events-*.log`，不覆盖失败记录。
- 已完成下文最终完整矩阵。按用户要求未启动复审或图形客户端，未确认卡顿根因。

## 2026-10-29历史验证与交付（清理前）

主代理保留所有子代理／本代理中间成功、失败与测试接入裁定证据后，串行经Windows PowerShell执行：

- 本体`clean fullCheck test --rerun --offline --no-daemon --console=plain`退出0。JUnit实际**446 discovered／442 passed／0 failures/errors／4既有Windows symlink权限skip**；GameTest新日志139 started／139 complete，required／optional失败均0。最终日志`D:\Temp\latticeui-f8-events-final-core.log`。
- 附属`clean build test --rerun runGameTestServer writeCompatRuntimeArtifacts generatePomFileForMavenJavaPublication --offline --no-daemon --console=plain`退出0。JUnit实际**46 passed／0 failures/errors/skips**；GameTest新日志11 started／11 complete，required／optional失败均0。最终日志`D:\Temp\latticeui-f8-events-final-compat.log`。
- 相对本轮基线，本体新增18个测试结果、附属新增8个；没有将4项既有skip算作通过。静态接线、scope包装行为及真实本体Scope测试仍按各自证据层级解释，不把GameTest服务端通过当作可选JEI客户端织入成功。
- 发行物隔离、common/client链接、附属只消费本体公开Interface、POM及runtime-artifacts hash均核对通过。schema3、公开诊断seam及五个可选固定JEI探针／配置在实际jar中；新测试／fixture／目标模组类未打包。插件gate本身不链接Minecraft客户端或JEI方法类型。

| 需更新的产物 | SHA-256 |
| --- | --- |
| `latticeui-1.21.1/build/libs/latticeui-1.0.0.jar` | `6332f6aa0098eb1ada60be7f9d94e6b0101db61fef2731f25ca9c926d44b1213` |
| `latticeui-compat-1.21.1/build/libs/latticeui_compat-1.0.0.jar` | `bb7c802d62b80f03f5449389655357e326e1225bd084b2700baa1ce565bce43d` |

完整最终证据位于本机`/tmp/opencode/latticeui-f8-events-20261029/final-core/`、`final-compat/`、`final-validation.json`、`artifact-audit.log`及`runtime-artifacts.json`。`pre-final/`保留clean前的各轮日志及测试报告，不能拿中间候选替代最终jar。

本轮诊断变更共本体18个路径、附属14个路径；既有规划／领域／ADR／研究、原几何目录／投影／绘制计划缓存、附属查询／其他目标集成和依赖保持本轮基线内容。`LayoutSession`及随身协调器仅增加事件观察／finally计时；不提前授予库存、不延后或合并业务恢复，不改变几何缓存策略。两个HEAD及空暂存区保留，未提交或推送，未自动结案性能问题或其他客户端验收。

当前录制只反映本模组自身stage与随后帧，不再包含JEI内部布局scope。以上10月29日的测试数量、产物哈希和打包说明仅对应清理前候选，不作为当前产物或性能修复证明。

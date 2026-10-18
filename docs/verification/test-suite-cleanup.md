# 测试体系精简与开发测试隔离

实施／验证日期：2026-10-17；独立基线提交授权：2026-10-18。规格：[已确认范围](../../.scratch/test-suite-cleanup/spec.md)。实现、一次独立广度复审及最终干净完整回归均已完成；用户启动 02 实施时授权先将 01 单独提交固定基线，未授权推送。不冒称远端 CI 或真实客户端已验收，不借本任务重开已结案的 Issue 19。

## 用户决定与基线

用户明确允许按风险适当大胆删减测试，不保留旧方法数／行数指标，允许清除确认废弃的生产路径；本地快检与完整两种入口，CI 复用完整入口。确认共同理解后授权实施。未授权提交或推送。

基线 `941044b72516413ad39c5c85bdb0ac7343347115`：本轮通过 Windows pwsh 与 `Local\LatticeUI-Gradle` mutex 实际执行 `./gradlew.bat test --rerun build runGameTestServer --rerun --no-build-cache --offline --no-daemon --console=plain`，退出 0。JUnit 345 项：341 通过、4 个既有 Windows symlink 权限 skip、0 失败错误；176/176 required GameTest。原始 XML、jar、日志和摘要在 `/tmp/opencode/latticeui-test-cleanup/baseline-20261017-174350/`。不把历史 Issue 19 验证替代本轮新基线。

## 实现与删并映射

实现代理：构建 `ses_eb6be9fb3ffeQPXST0CiTlyKqI`、协议／GameTest `ses_eb6be9fb1ffeACMXyFESQPZ7W9`、JUnit `ses_eb6be9fa9ffevUyLupQaQVIjdY`；均前台实施，修复复用原代理。Scout `ses_eb7004e71ffeWiUXYnHMVDGIKK` 的建议经实现核对，未把建议直接当测试结果。

| 范围 | 删除／合并 | 存活的独立契约与证据 |
| --- | --- | --- |
| 旧恢复协议 | 删除 Restore、BatchRestore、BatchState 的 codec／注册／handler、acceptBatch 与不再使用的 prepareRestore／prepareRestoreBatch；协议 13→14 | SavedRestore／SavedState／BatchReady、prepareScopedRestore、readyBatch、原生存档及双布局隔离保留，双端同批更新 |
| BatchRestoreGameTests | 删除 8 项及文件，弃用旧 wire 专属 codec | 批阶段取代、空／部分／非法／外玩家确认及一次消费迁入 SourceRestore 的 saved-batch 测试；现行 codec 限制迁入 LifecycleRestore |
| SourceRestoreGameTests | 17→5，旧单 token 操作排列改为当前来源目录恢复 | onlineSourceRoundTripsDiscardSavedIntentBeforeTickWithoutTouchingEnderSibling 覆盖来源移出／移回／替换／数量变化及兄弟隔离；savedBatchEmptyOrForeignReadyConsumesOnlyItsPhaseAndPartialReadySyncsCurrentStockOnce 覆盖确认与实时库存；死亡 cursor／重复关闭原守恒断言保留 |
| Ender／Shulker | 26→13、18→5，共通 Ready／权限／普通交互集中到 Dynamic、Multi 与 Source；单独排列缩减 | 真实玩家末影库存、不写回物品、单实例／玩家隔离，潜影嵌套／loot／组件写回，独立开关与模式转换，原生来源交换／拖拽撤权继续存在 |
| Original／Shared／Generic | 23→19、17→14、12→11；减少普通转移与容量重复 | 各宿主真实 dispatch、未知 override 拒绝、真实炉子 onTake／奖励／燃料／Shift／掉落保留；OverlayComplete 五项全部保留 |
| JUnit native contract | 删除硬编码 GameTest 类名 static／void／finally 顺序及服务端 count 扫描；合并重复 floating ordinals | NativeScreenContractTest 与 NativeCarriedInputContractTest 保留关键客户端注入／触屏延续／cursor／descriptor；不宣称执行 woven Screen |
| JUnit 状态／管理／绘制 | 去重复 36-bank 变体、低价值坐标／定义表／纹理组合／端点排列、手写假原生流程与替代订阅 | bank35／非法36、token／epoch／复用／并行关闭；目标身份、焦点退休、匹配释放、失败 edit/import/reset 后重建与 close；分数 UV、稀疏映射、真实图集取样及缓存失效保留 |
| 文件事务与安全 | 不将不同事务仅按文件操作相似而合并 | LayoutPersistence 39、LayoutTransfer 21、ScreenProtectionSession 8 项独立合同保留，包括 symlink／输入限制／外部修改／失败重试／导入回滚 |
| fixture／源码归属 | 共享真实 Button/audio/font／布局／class reader 从 Test.kt 尾部移出；GameTest 复用现有生产 handler／真实 Furnace fixture | 不新增测试框架或复制库存算法；gameTest 独立 Kotlin compilation 通过 associateWith(main) 访问 internal；发布 jar 只来自 main |

最终静态统计与实际发现一致：JUnit 345→305，10,409→9,251 行；GameTest 176→122，8,370→5,676 行；测试源合计净减 3,852 行（20.5%），方法净减 94。生产源码仅删除旧路径 135 行，76 个源文件共 12,433 行。JUnit 当前 24 个测试文件＋3 个 support，GameTest 11 个测试文件＋2 个 helper；fixture 分离导致源码文件数可以增加，不把搬文件误计为删减。

## 实际整合反馈与失败历史

所有日志均使用独立名称，保留在 `D:/Temp/latticeui-test-cleanup-*.log`，后续最终归档不会覆盖本节历史。

- `01-quick`：配置失败，Kotlin compiler-plugin 配置被 NeoGradle 提前解析；测试未执行。原构建代理用配置级最小循环排除缓存因素并定位 afterEvaluate 顺序，调整为 Kotlin 先于 NeoGradle 应用，保留 friend compilation。
- `02-quick`：任务依赖解析失败，JUnit report output provider 无关联 task；改为测试输出与守卫共用显式 buildDirectory provider。fullCheck dry-run 同时暴露可选 primary SourceSet 捕获破坏配置缓存，移除该可选设置，不取消 main＋gameTest 加载。
- 构建代理独立 `build-config-01`～`19` 日志保留；03 捕获截断不作为结论；13、15 是任务图失败；16～19 为两种入口 dry-run 及缓存复用 GREEN，不代表实际测试执行。
- `03-quick`：生产编译和 jar 成功，JUnit 编译失败于新增 class reader 的 requireNotNull 消息参数类型；原 JUnit 代理改为 lazy message，未修改任何行为断言。
- `04-quick`：实际 JUnit 305 项，301 通过／4 个既有 symlink skip／0 失败，退出 0；没有 GameTest 运行任务，configuration cache reused。
- `05-full`：开发 GameTest 真实编译、发现并执行 122/122 required；JUnit 复用上一轮结果，发布产物检查成功，退出 0；configuration cache reused。不是最终干净回归。

G-01／既有死亡 cursor 查询仍是未定位历史事项；本轮未复现不等于根因已定位或修复。没有实际 Minecraft 客户端／双客户端／网络手感操作，不扩写逐项实机结果。CI 仅修改配置，未触发远端运行。

## 复审发现与裁定

固定基线为 `941044b72516413ad39c5c85bdb0ac7343347115`。独立 reviewer `ses_eb69f554effeRk3zyr6IEx8iVz` 完成一次广度复审，纳入全部未跟踪新文件及 main→gameTest 搬迁，覆盖规范／规格、授权输入、删测后的关键契约、构建／CI／产物与缓存。只读静态审查，未把主代理执行记录当作自己执行。

- BLOCKER：0，FOLLOW_UP：0；没有待修复发现，无需额外定向核验或第二次广度审查。
- 主代理接受其裁定：退役协议没有误删当前范围恢复，真实机器回调、来源／批确认与文件安全证据仍在；方法减少本身不是缺陷。
- 无旧发现被清空。测试整合中的配置及编译失败是上节保留的实施反馈，不写成复审代理发现或伪造 RED 行为测试。

## 守卫负面验证

真实执行各守卫，临时 fixture 与 init 脚本只在 `D:/Temp/latticeui-test-cleanup-guards/`，不进入仓库或正常入口。探针为替换 typed task 输入而关闭自身配置缓存；正常快检／完整入口的缓存保持开启并实际复用。

| 探针 | 预期与实际 |
| --- | --- |
| JUnit 空 XML | discovered=0／passed=0，守卫退出 1 |
| JUnit 全 skip XML | discovered=1／passed=0／skipped=1，守卫退出 1，不算通过 |
| GameTest 缺少完成记录 | started／completed 均空，守卫退出 1 |
| jar 注入 gametest/LeakProbe.class | `guard-jar-02` 明确报发布产物泄漏并退出 1 |

首次 jar 探针误用 `-x jar`，导致 friend compilation 的生产任务 provider 无法查询，在守卫执行前失败；`guard-jar.log` 保留，**不计为产物守卫验证成功**。第二次允许正常依赖执行，使用隔离的污染 jar 输入，得到预期泄漏拒绝。未修改正式发布 jar，没有保留调试钩子到项目配置。

## 最终完整验证与产物

Windows pwsh，持同一 Gradle mutex；所有日志独立命名、旧失败证据保留。

1. `06-clean-full`：`./gradlew.bat clean fullCheck --offline --no-build-cache --no-daemon --console=plain`，退出 0，2m8s。main／test／gameTest 双语言编译实际执行；JUnit 305 项，301 通过／4 个既有 Windows symlink 权限 skip／0 失败错误；122/122 required GameTest（8.713s），无 optional 失败；实际 jar 隔离检查通过。
2. `07-full-cache`：`./gradlew.bat fullCheck --offline --no-build-cache --no-daemon --console=plain`，退出 0，28s，configuration cache reused。JUnit／jar 检查复用 06 的有效输出；prepareGameTestRun 清旧日志后再次真实运行 122/122 GameTest，不称为重新执行全部 JUnit 或重新编译。
3. `git diff --check` 通过。源码静态注解数与 06 的 JUnit XML／GameTest 发现数一致；发布 jar 与 test／gameTest 编译类集合交集为空，gametest／JUnit 包类均未进入产物。

正式产物：`build/libs/latticeui-1.0.0.jar`，**875,264 字节**，291 个 class，SHA-256 **`2bd8f7bf7c2c16260cf6c2a67eaf05fb13ee66175b41c881c417ab8e6a95c63c`**。相对基线 1,326,130 字节减少约 34%；协议 **14**，客户端与服务端需同批更新。

干净回归的 24 份 JUnit XML、GameTest 日志、摘要、正式 jar／哈希及静态计数：`/tmp/opencode/latticeui-test-cleanup/final-clean-20261017-182854/summary.json`；全部实施／配置／负面探针日志：`/tmp/opencode/latticeui-test-cleanup/logs/`。临时探针 fixture 保留于同归档的 `guard-fixtures/` 以便复核，不参与项目运行。

主代理判断：本次测试清理／隔离的实现与自动化验收条件满足，无本任务已知阻塞，交用户验收。未运行远端 CI、Minecraft 客户端或双客户端矩阵；不凭此次通过宣称 G-01 根因已定位或已修复，不结案 17／P5，也不倒填 Issue 19 的历史逐项证据。

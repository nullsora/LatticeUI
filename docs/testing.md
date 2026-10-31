# 测试入口

## 环境与命令

使用 JDK 21 和仓库 Gradle Wrapper，不新增测试依赖或独立产品 module。本机 Gradle 必须通过 Windows PowerShell（代理使用 `pwsh` 工具）运行；缓存为 `D:\Temp\gradle`，不要改用 WSL Gradle 或与其他验证并发运行。

```powershell
.\gradlew.bat quickCheck --offline
.\gradlew.bat fullCheck --offline
```

`--offline` 要求依赖和 Minecraft 开发产物已缓存；首次准备环境可去掉该参数。默认启用 configuration cache；验证缓存复用时重复同一命令。

完整验证会启动真实 NeoForge GameTest 专用服务端。先阅读并同意 [Minecraft EULA](https://aka.ms/MinecraftEULA)，再准备其开发工作目录：

```powershell
New-Item -ItemType Directory -Force run/gameTestServer | Out-Null
Set-Content -Encoding ascii run/gameTestServer/eula.txt 'eula=true'
```

CI 使用 Ubuntu／JDK 21，准备一次性 GameTest 工作目录后调用同一个 `fullCheck`，不另写测试流程。

## 分类与边界

| 入口／源码 | 用途 |
| --- | --- |
| `quickCheck`：`src/test/{java,kotlin}` | JUnit 无窗口布局／编辑行为、存储事务和必要的编译／结构契约；部分 fixture 会初始化原生注册，不启动 Minecraft 进程或窗口。 |
| `fullCheck`：快检＋`src/gameTest/{java,kotlin}`＋jar 检查 | 真实服务端原生 Menu／Slot、库存守恒、授权／恢复协议和宿主回调；核验发布产物隔离。 |
| 用户客户端验收 | 真实绘制、输入、手势延续、手感及双客户端隔离；不能用服务端测试或编译结构检查代替。 |

`test` 仍可用于 JUnit 定点筛选（如 `--tests '*LayoutPersistenceTest'`）；正式快检用 `quickCheck`，它额外检查发现结果。普通 `build`／`check` 运行快检侧检查，但不会启动 GameTest；发布前必须另跑 `fullCheck`。

GameTest 与共享 fixture 只放在 `gameTest` 源码集。该 Kotlin compilation 通过 `associateWith(main)` 访问生产 `internal`，不为测试放宽生产 interface。只有 `runGameTestServer` 同时加载 main 与 gameTest；普通客户端、服务端、JUnit 和发布 Java 构建产物均不引入 GameTest 输出。

客户端行为测试按 host／carried／editing／rendering 分组，`support` 与必要的 `nativecontract` 独立；package 与目录一致，仍属于同一个测试 compilation，不增加 Gradle 产品 module。具体职责及结构迁移状态见[源码导航](code-structure.md)；定点筛选可继续使用类名通配符，不依赖旧的平铺 package。

## 结果与产物

- 测试数量随用例调整，不固定旧方法数。JUnit 零发现／全 skip、GameTest 零发现／未完整结束均失败；GameTest 启动前清除旧 `latest.log`，缺少 EULA 等零退出也不能冒充成功。
- JUnit 的 passed、failed、skipped 分开汇总；文件系统 symlink 权限不足可由 assumption 明确 skip，必须在证据中注明，不能计为通过。新增或异常 skip 须调查；需要完整权限证据时换到支持 symlink 的环境重跑。失败仍阻断验证，绝不通过忽略 required GameTest 解决；optional GameTest 失败也阻断完整入口。
- JUnit：`build/reports/tests/test/index.html`、`build/test-results/test/`；摘要：`build/reports/verification/`。GameTest 原始日志：`run/gameTestServer/logs/latest.log`。非零退出时后续摘要可能不会生成，以原始失败日志为准。
- 发布文件仅取完整验证成功后本次 `jar` 任务生成的 `build/libs/latticeui-<mod_version>.jar`，不用旧版本或其他目录中的 jar。默认 jar 只来自 main；`verifyReleaseJar` 读取实际 jar，拒绝 GameTest 包及 JUnit／GameTest 编译输出（含 fixture），不靠打包时静默排除掩盖污染。
- CI 即使失败也保存报告和服务端日志；测试报告、fixture、运行目录不作为 mod 发布。建立新基线前用 `clean fullCheck` 重新验证，先归档中间失败证据再清理；历史记录不等于本轮验证。

## 客户端 F8 诊断

背包与公共叠加层共用F8录制，按phase／stage输出帧前占用发布、绘制计划、拖放输入和控件重建等计时。请复制同次录制的全部`LatticeUI UI measurement`行；父子stage有包含关系，不可相加，也不是GPU时间或FPS。采样步骤、字段及证据边界见[F8分段诊断](verification/f8-diagnostics-20261028.md)。工具回归不等于性能问题已经定位或修复。

两宿主占用发布缓存、拖动期间保留已提交区域及其真实布局／公开快照回归见[占用区域缓存试修](verification/occupied-area-cache-20261028.md)。客户端仍需对照拖动与放下的长尖峰，不能只以缓存命中作为性能验收。

开屏前F8预备、随身恢复／放下关联帧及附属自身extra-areas适配计时见[F8事件关联诊断](verification/f8-event-diagnostics-20261029.md)。2026-10-30已按用户要求移除注入JEI内部的性能探针；保留本模组自身计时，不替代实际客户端性能验收。

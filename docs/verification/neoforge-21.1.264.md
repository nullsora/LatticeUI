# NeoForge 21.1.264 与统一 Wrapper 的回归

日期：2026-10-22。起点 `d291366d815de604d96114ce7a41ddc6e3245d5b`，在用户确认的当前 `main` 原地工作；不推送。用户要求本体和兼容附属统一 NeoForge **21.1.264**、Wrapper **9.7.1**，并明确本轮不复审。

## 范围

- 本体 `neo_version` 从 21.1.251 更新到 **21.1.264**。
- 使用 Gradle **9.7.1** 的 wrapper 任务重新生成脚本、wrapper jar 与属性；与同级附属的四个 wrapper 文件逐字节一致。原本本体仅 distribution URL 已为 9.7.1，本轮不把 URL 相同误作生成文件已经一致。
- 两边 `.gitattributes` 明确 shell wrapper 使用 LF、Windows batch wrapper 使用 CRLF，保留 Gradle 生成的 Windows 行尾并避免跨平台误报。
- Java **21**、NeoGradle **7.1.39**、Kotlin JVM 插件 **2.4.0**、KFF **5.12.0**、Parchment **2024.11.17** 保持。
- 按交接约定携带用户已经实机确认的 `module_atlas.png`，没有再次改图。其 SHA-256 为 `97e132de311f501eb22d7a7df87dbc42e6be1c848b1b382bc2f0fd0bf31477d1`。
- 原有未提交的规格／领域／规划文档保留，不混入本轮提交；未实现 P5 功能。

这是工具链／依赖接线，不新增物品交互或布局行为，没有为凑 RED 新造元测试；使用既有相关用例与完整套件验证升级。按用户最新指示跳过复审，不记录为审查通过。

## 环境与网络

Windows PowerShell、Temurin **21.0.4**，Gradle 缓存 `D:\Temp\gradle`。所有 Gradle 调用以 `Local\LatticeUI-Gradle` mutex 串行运行。

首次直连官方 Maven 超时，独立 HEAD 请求也在 5 秒超时；用户随后提供 Clash `127.0.0.1:7890`。仅在本轮 Gradle 命令设置 `http(s).proxyHost/proxyPort` 后下载与编译成功，没有改变系统代理、仓库网络配置、证书验证或上游包。一个重试的 `nonProxyHosts` 参数被 Windows batch 的管道符解释而失败，移除该额外参数后继续；没有通过修改产品代码规避环境问题。

用户明确确认已经阅读并接受 Minecraft EULA 后，才在忽略的 `run/gameTestServer/eula.txt` 写入 `eula=true`。未操作真实客户端或用户已有存档。

## 本轮验证

以下均通过 Windows pwsh 执行，带上述临时代理参数、`--no-daemon --console=plain`：

1. 附属 composite build 中的本体 `compileKotlin`／`compileJava` 成功，未发现此次升级所需的源码迁移。
2. 定点：`test --tests '*ModuleDrawingPlanTest' --tests '*ControlModuleRenderingTest'`，**23/23 通过，0 skip**。
3. 完整：`clean fullCheck`，退出 **0**（1m 16s）：
   - JUnit：发现 **317**，通过 **313**，失败 **0**，跳过 **4**。
   - 四项跳过均由 Windows 符号链接权限／Developer Mode 不可用的既有 assumption 触发，已读取实际 XML 核对；不能计入通过。
   - GameTest：启动并完成 **127** 项，required／optional failure 均 **0**。
   - 发布 jar 隔离检查通过，无 GameTest、fixture 或 JUnit 类。

原始日志为 `D:\Temp\latticeui-compat-20261022-*.log`；本轮定点 XML、完整 XML／摘要、GameTest 日志和产物审计已归档至 `/tmp/opencode/latticeui-compat-config-20261022/`。持久摘要不替代今后的新运行证据。

## 实际产物

本轮干净构建的 `build/libs/latticeui-1.0.0.jar`：**900,189 字节**，SHA-256：

```text
976c748571aaf120875da714ae060b1985686f7cceff1941bfcdcf2a5334677e
```

已读取 jar 内实际 `neoforge.mods.toml`：要求 NeoForge `[21.1.264,)`、MC `[1.21.1]`。包内图集与用户工作树图集的上述 SHA-256 一致，不再是交接中旧 jar 的图集。

这只验证本体在新基线下的自动化回归，不代表附属目标发行组合、真实 GUI 或多人验收已通过。附属的配置证据在同级工程 `docs/verification/issue-01-project-configuration.md`。

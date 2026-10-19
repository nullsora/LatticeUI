# 仅保留运行时图集

日期：2026-10-19。状态：清理及定点测试／干净打包核对完成。基线 `36d7ba7e819c845e16d34c9dc7d00ea1e8258456`。规格：[任务 03](../../.scratch/latticeui-tile-rendering/issues/03-atlas-only-resources.md)。提交当前分支，不推送。

用户授权移除模组资源内的三张源图副本及其对应测试，保留唯一运行时图集。删除 `gui_tile.png`、`slot.png`、`arrow.png`，删除 `published atlas preserves source pixel colors and alpha including the translucent arrow` 整个测试方法；其他图集行为测试保留，运行时与图集内容不改。仓库外玩家原始素材未动，历史验证不追溯重写。

这是清理而非新行为，不构造人为 RED 或新增资源路径元测试。Windows Gradle 使用 pwsh 与 `Local\LatticeUI-Gradle` mutex，日志 `D:/Temp/latticeui-atlas-only-*.log`。用户后续明确“这玩意就别审了”，因此取消本片复审，不报告审查通过；验证范围为既有相关测试和干净打包，不额外启动 fullCheck／GameTest。

## 定点与资源核对

`./gradlew.bat test --tests '*ModuleDrawingPlanTest' --tests '*ControlModuleRenderingTest' --rerun --offline --no-daemon --console=plain` 实际退出 0（27s），**23/23、0 skip**。Test Kotlin 实际编译，原有非空断言／Gradle 弃用 warning 不在本清理扩大修复。

资源目录已仅剩图集；主代理与基线逐字节比较相同，尺寸仍 63×27，SHA-256 `3b7c1da95a2e140a24988af4a6ec73e9784ecc1940d87fa0adbb878576fc4da1`。生产 Java／Kotlin、渲染 UV 及构建配置差异为空。原始 XML／日志在 `/tmp/opencode/latticeui-atlas-only/01-targeted/`，核对摘要 `targeted-summary.json`。最终 jar 核对必须在 clean 后进行，不用可能保留旧 processResources 结果的定点产物冒充发布结果。

## 干净打包结果

`./gradlew.bat clean jar --offline --no-daemon --console=plain` 实际退出 **0**（33s），编译输出复用缓存，资源处理／jar 任务执行。主代理读取实际 jar：GUI PNG 唯一条目是 `assets/latticeui/textures/gui/module_atlas.png`，其字节与基线相同；三张已删源图不残留，gametest／JUnit 包不在产物中。

产物 `build/libs/latticeui-1.0.0.jar`：**899,408 字节**，SHA-256 `5242f72de360a57b1d92d2c3b4a689412bf74f10a123e91824725bc6505c0f50`。原始日志、产物副本与摘要在 `/tmp/opencode/latticeui-atlas-only/02-clean-jar/`。本轮未执行完整 JUnit／服务端 GameTest 或真实客户端，不借用前一任务结果当本次执行证据。

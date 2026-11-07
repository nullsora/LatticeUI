# LatticeUI

Minecraft 1.21.1／NeoForge 的模块化背包界面与公共叠加层。本体和 [LatticeUI Compat](../latticeui-compat-1.21.1/README.md) 分别构建、发布；开发阶段内部 API 与持久格式仍可破坏式更新。

## 开发与测试

使用 JDK 21 和仓库 Gradle Wrapper。本机在本仓库目录通过 Windows PowerShell 执行：

```powershell
.\gradlew.bat quickCheck --offline
.\gradlew.bat fullCheck --offline
```

`quickCheck` 运行 JUnit 及结果检查；`fullCheck` 另外运行真实 GameTest 服务端并检查发布 JAR 隔离，CI 使用同一入口。离线执行要求依赖已缓存；GameTest 运行前须由使用者接受 Minecraft EULA。需要验证附属时，本体完成后再进入同级附属仓库运行其 `fullCheck`，不并发两个 Gradle。

完整命令、权限说明与证据边界见[测试文档](../docs/testing.md)。产物为 `build/libs/latticeui-1.0.0.jar`；真实 Minecraft 绘制、输入与手感由用户自主验收。

## 外观、默认设置与诊断

- 客户端 skin 描述位于 `assets/<namespace>/latticeui/module_skins/*.json`，可由资源包覆盖；扩展内容仍严格裁剪到模块占位。
- 客户端启动时按已注册目录生成 `config/latticeui/module-defaults.json`。原生配置页的“客户端设置 → 模块默认设置”按模块与允许布局动态生成字段；编辑使用同一 JSON，保存后重启生效，不热注册模块，也不重写已有布局或恢复展示记录。
- DevMode 默认关闭。显式启用 `config/latticeui-client.toml` 的 `[development] enabled = true` 并重启后，F8 才可录制；启用不会自动录制或改变库存权限。

详见[作者与配置指南](../docs/extension-author-guide.md)、[完整默认设置示例](../latticeui-compat-1.21.1/src/test/resources/examples/module-defaults.json)及[配置页验收记录](../docs/verification/configuration-ui.md)。

## 文档与任务

共享文档集中在工作区根的 [docs/](../docs/README.md)，领域术语见 [CONTEXT.md](../CONTEXT.md)，职责与源码入口见[源码导航](../docs/code-structure.md)及[架构导航](../arch/README.md)。本仓库的规格和任务仍在 [.scratch/](.scratch/)。

工作区根不是 Git 仓库，共享文档不属于本仓库提交；这些链接面向本体／附属并排的本地工作区，单独检出不包含共享文档。构建与测试不依赖 `docs/`。

## 许可

模组许可证为 `All Rights Reserved`，模板许可保留在 `TEMPLATE_LICENSE.txt`。Mojang 映射名遵守其[独立许可](https://github.com/NeoForged/NeoForm/blob/main/Mojang.md)。

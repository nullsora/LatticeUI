# LatticeUI

Minecraft 1.21.1／NeoForge 的模块化背包界面与公共叠加层。本体和 [LatticeUI Compat](../latticeui-compat-1.21.1/README.md) 分别构建、发布；开发阶段内部 API 与持久格式仍可破坏式更新。

## 安装与第一次使用

1. 准备 Java 21、Minecraft 1.21.1 和 NeoForge 21.1.264。备份存档和 `config/latticeui/`，在客户端和独立服务器的 `mods/` 各放一份 `kotlinforforge-5.12.0-all.jar` 和 `latticeui-1.0.0.jar`；单人游戏只需安装到游戏实例。删除重复版本再启动。
2. 本体可以单独运行。要接入 JEI、Curios、精妙背包或超越维度，按[附属安装清单](../latticeui-compat-1.21.1/README.md#安装组合)配齐两端。相同文件名可能对应不同构建，请核对[候选包 SHA-256 与验收进度](../docs/verification/core-22-20261218.md)。
3. 进入生存模式，按背包键打开界面。点右下齿轮 →「添加模块…」，拖动标题栏摆放，右键标题栏调整尺寸、变体、锚点或标题显示。编辑前先放下持有物并结束拖动。标题 `×` 关闭整个窗口，标签上的 `×` 只关一页。
4. 打开箱子等标准容器，另行设置公共叠加层。原界面保留自己的玩家槽和 Shift 转移路线；公共层不再加一套玩家物品栏或背包 2×2。两种布局分别保存，可从管理面板导入／导出；导入会替换对应布局，先导出备份。分享文件位于 `config/latticeui/exports/`。

### 随身容器与物品操作

将潜影盒或末影箱直接放在主物品栏或快捷栏，悬停后按「打开随身容器」（默认 `V`，可在按键设置中改键）。末影箱访问本人库存。服务器可在 `config/latticeui-server.toml` 分别设置 `carriedShulkerAccess`、`carriedEnderAccess`，默认均开启。移动或替换来源会结束该页访问，放回后需重新打开。

把兼容的容器标签拖到另一组的标签栏即可合组。持物切页后可放入另一页；随身槽 Shift 点击转回玩家库存。后台页默认不参加双击收集或取材；可在客户端设置中分别开启 `containerTabs.collectBackgroundPages` 和 `containerTabs.supplyBackgroundPages`，仅影响展开的组。最小化基础装备窗口仍保留原版 Shift 自动装备规则。

### 容器界面被遮挡时

从齿轮进入「界面保护」，为外伸控件添加或调整矩形，返回上一级结束保护编辑。仅收起面板仍会暂停物品操作。缩小或删除默认保护区可能误点原控件，可恢复默认。设置按当前世界／服务器和具体界面类、菜单类的组合保存，会影响同类容器。

空间不足时模块临时收起，保留位置且不会进入任务栏。随身组此时结束访问，空间恢复后需重新打开。遇到无法适配的自绘界面，可在「界面保护」停用该界面的公共层；从左上角入口恢复，布局和保护设置保留，旧访问不会自动恢复。

## 任务栏与最小化

点击标题栏的 `−` 收起整个窗口，左键点击底栏图标还原；右键图标可以手动放置或关闭。还原优先使用原位，其次寻找附近空位，不会挤走其他窗口。手动放置需空手，按 Esc 或右键取消。底栏放不下时，用滚轮或两端箭头浏览。右端齿轮始终是管理入口。

背包和公共叠加层默认预留底部 18 个 GUI 像素。开启客户端设置中的「自动隐藏任务栏」后，鼠标在屏幕底边短暂停留即可唤出。原容器或配方书与固定栏冲突时，本次界面会临时使用自动隐藏。

持物且没有拖动或等待结算时可以切换窗口。最小化的随身容器整组都不参与收集、取材和补料；对有效来源按 `V` 可还原并选中该页。最小化顺序按玩家、环境和布局保存在本地，不随布局分享。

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

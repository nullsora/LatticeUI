# LatticeUI

简体中文 · [English](README.en.md) · [官网指南](https://latticeui.nullsora.com/guide/)

把物品栏、装备和合成格拆成独立窗口，按自己的习惯摆放。你可以把装备排在物品栏左侧，把合成格放在右侧，再打开随身的潜影盒，直接在几个窗口之间整理物品。

LatticeUI 为生存背包和容器界面分别保存布局。打开箱子、熔炉或工作台时，可以在原界面旁添加常用模块，继续使用原来的玩家槽和 Shift 转移规则。

## 安装

公开预发布版 [0.1.0-beta.1](https://github.com/nullsora/LatticeUI/releases/tag/v0.1.0-beta.1) 适用于 **Minecraft 1.21.1 · NeoForge 21.1.264 或更高版本 · Java 21**。

将以下文件放入游戏实例的 `mods/` 目录。多人游戏还需在服务端安装相同版本。

- Kotlin for Forge：`kotlinforforge-5.12.0-all.jar`
- LatticeUI：`latticeui-0.1.0-beta.1.jar`

本体可以独立使用。要在布局里加入 JEI、Curios、精妙背包或超越维度，请按 [LatticeUI Compat 安装清单](https://latticeui.nullsora.com/guide/compat) 选装附属、目标模组和配套依赖。使用 Curios `9.6.0` 或 `9.6.1` 时，NeoForge 至少需要 `21.1.265`。

升级前请备份存档和 `config/latticeui/`。开发期间布局格式和扩展 API 可能变化，本体与附属请使用同一批次的构建。

## 第一次整理背包

进入生存模式，按背包键（默认 `E`）。窗口可以并排，也可以完全重叠。点击窗口会把它移到同层最前面。槽位只露出一部分时，点露出的部分即可操作；前窗的透明和空白区域都不能点穿。

| 想做什么 | 操作 |
| --- | --- |
| 添加模块 | 点击右下角齿轮 →「添加模块…」 |
| 移动窗口 | 拖动标题栏，窗口按 9 个 GUI 像素吸附。松手确定，`Esc` 取消 |
| 始终置顶 | 点标题栏图钉。普通窗口即使激活也不会盖住置顶窗口 |
| 调整大小或排列 | 空手右键标题栏，选择该模块支持的尺寸、变体、锚点和标题显示方式 |
| 暂时腾出空间 | 点击标题栏的 `−`，再点任务栏图标还原 |
| 关闭窗口或标签页 | 空手点标题栏的 `×` 关闭整窗并清除置顶，点标签上的 `×` 只关闭该页 |

开启「悬浮标题」后，移入窗口即可看到操作按钮。标题优先向上展开，上方空间不足时向下展开。两窗上沿齐平、前窗只盖住后窗一部分时，后窗的标题仍可完整展开，压在按钮上的装饰边不会拦截点击。

打开箱子后，再用齿轮设置**公共叠加层**。这套布局由标准容器共用。新窗口优先使用记忆位置，否则尽量避开原生容器、配方书和已有窗口。手动摆放时可以盖住原界面。

在「齿轮 → 导入／导出布局」分享当前布局，文件位于 `config/latticeui/exports/`。普通模块的初始前后顺序和置顶设置随布局分享，个人最小化状态、任务栏排序、随身容器恢复记录和配色不随布局分享。导入会替换当前布局，建议先导出备份。

## 随身容器

把潜影盒或末影箱放在主物品栏或快捷栏，悬停物品并按 `V`。潜影盒打开自己的库存，末影箱打开你本人的末影库存。按键可在游戏设置中修改。

- **合并或拆分标签页**：空手拖动单个标签到兼容窗口露出的标签栏即可合组，拖到空白处可拆出一页。拖整组抓手只移动窗口。拿起物品后可以切页放下，Shift 点击随身槽可将物品移回玩家库存。
- **选择取材范围**：默认每个展开组的当前页都参与双击收集和取材，即使窗口被完全盖住。可在客户端设置中分别允许后台页参与。最小化或临时隐藏保留仍有效的访问，但整组暂停收集、取材和补料。最小化装备窗口不影响 Shift 自动装备。
- **重新打开**：移动或替换来源物品会结束该页访问。对仍有效的来源按 `V`，可还原已最小化的窗口并选中对应页。

服务器可在 `config/latticeui-server.toml` 中分别设置 `carriedShulkerAccess` 和 `carriedEnderAccess`。两项默认开启。

## 任务栏与窗口找回

每个展开或最小化的窗口都有一个图标，容器标签组共用一个。拖动图标排序，不影响窗口前后顺序。图标较多时用滚轮或两端箭头浏览。

- **左键**：点短线图标激活后台窗口，点高亮长线图标最小化活动窗口，点没有底线的图标还原并激活。还原优先回到原位，即使那里已有其他窗口。
- **右键**：可置顶、取消置顶、最小化、还原或关闭。标题栏被挡住时，选「移动到…」并左键指定新位置，按 `Esc` 或右键取消。
- **点齿轮右侧的空白窄条**：临时隐藏全部展开窗口，包括置顶窗口，露出原生容器或背包背后的游戏画面。再点窄条按原顺序恢复，或点任务栏图标恢复全部临时隐藏的窗口并激活所选窗口。原先最小化的窗口只有被选中时才会还原。

持物时也能移动、切换、最小化和还原窗口，但请先完成物品拖分或等待操作结算。正常关闭整个界面会记住窗口顺序、置顶、最小化和图标排序，不记住临时隐藏。

开启「自动隐藏任务栏」后，将鼠标停在屏幕底边即可唤出。原界面或配方书与固定任务栏冲突时，当前界面也会临时启用自动隐藏。

**窗口不在任务栏里？** 缩放后仍放得下的窗口会临时移回屏幕内，保留原位置。只有窗口本身太大才会临时收起，不显示图标。调小 GUI 缩放或放大游戏窗口后，重新打开被收起的随身容器。

## 界面与配置

- **按界面停用**：进入「齿轮 → 在此界面停用公共层」。当前世界或服务器中的同类界面共用此开关。用左上角齿轮重新启用，保留布局，不恢复旧的容器访问。
- **界面配色**：进入「齿轮 → 界面配色」，预览预设或调整五个基础色和不透明度。确认保存，修改预设后可另存为自定义方案，按 `Esc` 放弃预览。配色跨世界和服务器生效，不改变模块材质、物品或原生界面的颜色。单独导入、导出的配色 JSON 位于 `config/latticeui/palettes/`。
- **修改新模块的默认值**：进入「模组 → LatticeUI → 配置 → 客户端设置 → 模块默认设置」。配置保存在 `config/latticeui/module-defaults.json`，重启后生效，已有布局保持原样。
- **自定义外观**：资源包可覆盖 `assets/<namespace>/latticeui/module_skins/*.json` 中的皮肤描述。

## 开发

扩展作者可从[公开 API](src/main/kotlin/com/nullsora/latticeui/api/) 开始。先在公共初始化中用 [ModuleRegistries](src/main/kotlin/com/nullsora/latticeui/api/ModuleRegistry.kt) 注册模块定义，再在客户端用 [ClientModules](src/main/kotlin/com/nullsora/latticeui/api/client/ClientModules.kt) 注册工厂。涉及真实库存的操作由[服务端](src/main/kotlin/com/nullsora/latticeui/api/server/)核验。

使用 JDK 21，在仓库根目录执行以下 PowerShell 命令。macOS / Linux 将 `.\gradlew.bat` 换成 `sh ./gradlew`。

```powershell
.\gradlew.bat build       # 生成 build/libs/latticeui-0.1.0-beta.1.jar
.\gradlew.bat runClient   # 启动开发客户端
.\gradlew.bat quickCheck  # 运行 JUnit 并检查测试结果
.\gradlew.bat fullCheck   # 另运行服务端 GameTest，检查发布包内容
```

`fullCheck` 会启动 Minecraft 服务端。请先阅读并同意 [Minecraft EULA](https://aka.ms/MinecraftEULA)，在 `run/gameTestServer/eula.txt` 中设置 `eula=true`。

## 许可

本项目采用 [MIT 许可证](LICENSE)。另见 [NeoForged 模板许可](TEMPLATE_LICENSE.txt)和 [Mojang 映射许可](https://github.com/NeoForged/NeoForm/blob/main/Mojang.md)。

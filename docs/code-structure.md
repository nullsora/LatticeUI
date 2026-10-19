# 源码导航

本轮按已有职责整理客户端 package，不新增 Gradle 产品 module，不把目录移动当作行为深化。结构迁移已在行为修改后、最终完整回归与独立复审前完成；实际移动、编译及最终验收状态见[记录](verification/ui-workflow.md)。

## 产品源码

路径以 `src/main/{kotlin,java}/com/nullsora/latticeui/` 为根：

| 路径 | 职责／主要入口 |
| --- | --- |
| `client/` | 客户端事件接入、环境／连接布局范围、客户端配置；`LatticeUIClientEvents`、`ClientLayoutScope`、`ClientTransferLayoutScope`、`LatticeUIConfigScreen` |
| `client/host/` | 两个真实宿主及固定版本原生衔接；`LatticeInventoryScreen`、`SharedOverlayHost`、`SharedOverlayHostRouting`、原生 Screen access interfaces、宿主告警／性能记录 |
| `client/carried/` | 客户端随身访问 owner、授权／恢复协调、范围取消、权威 FIFO 与快捷键；`CarriedContainerClientState`、`ClientCarriedSession`、`CarriedInteractionSession` |
| `client/editing/` | 管理导航、就地面板、动作／恢复清单、输入控件、编辑保存；`LayoutUiSession`、`ManagementPanel`、`InPlacePanel`、`LayoutEditPersistence` |
| `client/rendering/` | 槽位显示投影、绘制计划、层带／tooltip、控制几何与绘制文字；`InventorySlotDisplay`、`ModuleDrawingPlan`、`UiLayers`、`LatticeModuleRenderer` |
| `layout/` | 布局实例与几何、文件事务／导入导出、保护区域及作用域；保留现有 domain module |
| `server/` | 真实来源核验、访问撤权、恢复意图与库存 Intent／回执；保留现有权威 module |
| `mixin/` | 固定 Minecraft 版本的原生适配与注入；**不因客户端分组移动 Mixin 包** |

分组显露 locality，不是互不依赖的独立产品。宿主可以组合 editing／rendering／carried；编辑 UI 不拥有服务端库存授权，绘制几何不修改真实 Slot，配置不授予服务器能力。

GUI 材质只发布 `src/main/resources/assets/latticeui/textures/gui/module_atlas.png`；它是运行时直接读取的单一图集。不再发布三张拼合前的素材副本，也不要求它们参与测试。相关清理及产物核对见[验证记录](verification/atlas-only-resources.md)。

## 测试源码

- `src/test/kotlin/.../client/{host,carried,editing,rendering}`：尽量镜像生产职责，保留既有高层行为 seam，不为每个新目录添加一套测试框架。
- `src/test/kotlin/.../client/support`：仅供测试的真实布局 fixture、原生 widget 音频适配及编译类读取辅助，package 与路径对齐。
- `src/test/kotlin/.../client/nativecontract`：必要的固定版本描述符／注入契约，路径移动后同步新类名；不冒称真实 woven Screen 或 GPU。
- `src/test/kotlin/.../layout`：真实 session／store、临时文件、事务／导入安全回归，继续通过领域 interface 验证。
- `src/gameTest/{java,kotlin}`：只在开发 GameTest 服务器加载的真实 Menu／Slot／ServerPlayer 行为与共享 fixture，不进入发布产物。

运行入口与证据限制见[测试文档](testing.md)。历史验证文档保留当时路径／哈希，不因本轮移动追溯改写；本轮记录另列迁移映射。

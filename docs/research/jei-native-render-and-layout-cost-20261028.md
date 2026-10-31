# 固定 JEI 的原生绘制、开屏初始化与避让重排成本

日期：2026-10-28。性质：**只读源码／发行 jar 研究，不是性能根因确认或新一轮实现。**

## 1. 结论与证据边界

1. **原生稳定帧不重新搜索全部材料，也不重新布置全部槽位。** 原生筛选结果、当前槽及按 ingredient type 分组的绘制元素列表可以跨帧复用；每帧仍绘制可见物品、装饰、控件、文字、hover／tooltip。快的是重复使用 CPU 侧结果，不是把全部物品预渲染成一张 GPU 图片。[筛选缓存][J-filter]、[网格脏标记][J-grid-nav]、[绘制列表][J-list-renderer]
2. **确实有 batch，但不能推广为“所有界面／所有物品一次提交”。** 原生材料网格调用公开 `IIngredientRenderer.renderBatch`；ItemStack 实现缓存模型分组并按光照分组提交，custom renderer 仍逐个调用。原生配方主体的 `RecipeSlot` 则走单个 `render`，并非同一批处理路径。[batch API][J-renderer-api]、[ItemStack batch][J-batch]、[配方槽][J-recipe-slot-draw]
3. **GUI init、同值轮询、实际变化不是同一条工作路径。** JEI overlay／RecipesGui 对象与搜索引擎在 JEI runtime 启动时创建，不随每次打开背包重建；但首次需要的筛选结果、首次 bounds、配方 layout／extras，以及新 Screen 的 init 仍可能产生同步工作。同值 exclusions 不触发该项重排，但读取、转换、集合构建和比较仍发生；其他 dirty／`forceUpdate` 入口也能重排。[runtime 创建][J-start]、[事件链][J-events]、[比较器][J-cache]
4. **复杂避让的消费成本不能只测 getter。** 一次集合变化会通知 ingredient 与 bookmark 两侧，条件满足时还重排其 lookup history。RECTANGULAR 初始布局失败后，备用搜索按列数、矩形边缘产生的 Y 和 X 位置组合候选；候选又逐槽检查 exclusions。正常初始布局成功会提前返回，因此不是每次变化都走最重分支。[重排入口][J-controller]、[书签重排][J-bookmark-bounds]、[候选循环][J-rect-search]
5. **现象与“把变化成本集中到开屏／放下”相符，但未证明 JEI 是根因。** 当前本体试修拖动时发布已提交边界，放下后才可能产生新的占用集合；这减少连续重排机会，却不消除一次真实变化的消费成本。放下还有本体输入、保存、控件重建等路径，开屏还有宿主创建／恢复等工作；需要试修后的新 F8／JFR 将它们分开。不能把原包络减去本体 render 的剩余时间直接归给 JEI。[当前试修源码][L-publication]、[既有诊断范围][L-f8]

### 固定对象

| 对象 | 本轮使用的证据 |
| --- | --- |
| JEI | `19.69.0.456`，MC `1.21.1` NeoForge 发行 |
| 指定第一方源码 | commit [`c35dd12f6cb9b89ed803c621c879d382c67bca80`](https://github.com/mezz/JustEnoughItems/tree/c35dd12f6cb9b89ed803c621c879d382c67bca80)，下文所有 JEI 链接均固定到它 |
| 实际 jar | `/mnt/d/Temp/gradle/caches/modules-2/files-2.1/mezz.jei/jei-1.21.1-neoforge/19.69.0.456/a5d3f2fcd38d27fcfd0b68034693ad043c00e5a2/jei-1.21.1-neoforge-19.69.0.456.jar` |
| 本轮实际核对的 SHA-256 | `fa5c05991b793149db702898b2e44b39b9b32db182de6aa7ff5bae66d7e149c6`，Windows `Get-FileHash` |
| 第一方源码归档 | `/tmp/opencode/latticeui-jei-native-research-20261028/source/`；固定 commit ZIP 的 SHA-256 为 `64841a3edc4340b4742026a6feef55099d9aa2f54f0f63324dadf2bbcc72feff` |
| 字节码证据 | 同一临时目录的 `bytecode/*.javap.txt`；所有 `javap` 均经 `execute -> tools.pwsh`，使用 Windows JDK 21 的 `javap.exe -c -p` |
| 宿主补充证据 | 已存在的 `latticeui-compat-1.21.1/build/neoForm/neoFormJoined1.21.1-20240808.144430/steps/recompile/outputs.jar` 中的 `Minecraft.setScreen`；不是 JEI 自带类，也不是客户端运行轨迹 |

源码版本对应关系采用任务指定的固定点，并对关键控制流抽样核对实际 jar；不声称逐类证明源码与 jar 完全相同。历史 `/tmp/opencode/latticeui-ui-polish-20261027/jei-pinned-semantics.md` 仅作导航，本报告的关键链路已重新读取固定源码／字节码。

本轮没有运行 Gradle、Minecraft、GUI、客户端采样或性能基准，没有提交、推送、切分支、清理或另起代理。没有能对“短暂卡顿”作红／绿判定的新反馈循环，因此本轮不进入根因确认与修复验收；下文候选只是下一次测量要区分的方向。

本地源码引用以本轮工作树为准：`core` 指 `latticeui-1.21.1`，`compat` 指 `latticeui-compat-1.21.1`；其中 core 包含用户未提交候选。文件内容校验基线存于临时目录 `repository-content-baseline.json`，不是新的发布版本证明。遵循 ADR [0001](../adr/0001-native-gui-and-scoped-integration.md)／[0007](../adr/0007-owned-ui-navigation-and-layer-bands.md)：维持原生绘制与输入、集中层级、公开 Interface 边界。

## 2. 必须分开的四种阶段

| 阶段 | 实际主要路径 | 不应混淆的事情 |
| --- | --- | --- |
| JEI runtime 首次启动／重启 | 建立 ingredient base list、搜索结构、overlay、RecipesGui、事件处理器 | 不是每次按 E 都重做整个 JEI 搜索引擎。[J-start] |
| Screen 首次打开／重新 init | `onGuiOpen -> updateScreen`；`onGuiInit -> getGuiExclusionAreas -> updateScreen + updateExclusionAreas -> update` | init 本身不是无条件 `forceUpdate`；是否重排仍看状态，但未初始化／无效到有效的过渡会产生工作。[J-events] [J-cache] |
| 稳定帧，同值 geometry／exclusions，且没有其他 dirty | 重新读取与构建集合，比较；复用已建立的 bounds、槽、当前页绘制元素，继续绘制 | “不重排”不等于“getter 不再调用”或“本帧无 CPU／GPU 工作”。[J-events] [J-list-renderer] |
| exclusions 值变化／其他失效 | 两 overlay 回调，重算网格／导航、槽、分页锚点与绘制列表，条件性重排 history；下一次绘制也可能建立新的 ItemStack batch 数据 | 不是仅拷贝一份矩形，也不必然重新执行全文搜索。[J-controller] [J-grid-nav] [J-bookmark-bounds] |

### 2.1 原生事件调用链

```text
ScreenEvent.Opening
  -> GuiEventHandler.onGuiOpen(screen)
  -> 两侧各自 updateScreen(screen).update()

ScreenEvent.Init.Post
  -> GuiEventHandler.onGuiInit(screen)
  -> ScreenHelper.getGuiExclusionAreas(screen)
  -> 每个 Rect2i 转 ImmutableRect2i -> toUnmodifiableSet
  -> ingredient / bookmark 各自 updateScreen + updateExclusionAreas + update

ScreenEvent.Render.Pre（JEI: HIGHEST）
  -> updateForScreenRender
  -> getGuiProperties + updateOverlayProperties（再次收集／比较 exclusions）
  -> inputLayers.update

容器 Background（JEI: HIGHEST）
  -> drawForScreenBackground
  -> updateOverlayProperties（再次收集／比较）
  -> drawOverlayBackgrounds
容器 Foreground（JEI: LOWEST）
  -> drawOnScreenForeground -> drawOverlayContents -> tooltip / input layers
```

非容器使用 BackgroundRendered 和 Render.Post；缺少 background 时 foreground 有更新／绘制 fallback。故不能说“每 tick 读一次”或“一帧严格一次”；两个正常 render 入口可重复读取，但若第一次之后值稳定，第二次比较可以跳过重排。事件接线与执行主体分别见 [NeoForge EventRegistration L100–162][J-nf-events]、[GuiEventHandler L50–153][J-events]。本轮未证明 LatticeUI 与其他 mod 在相同优先级中的实际先后顺序。

`ScreenHelper.getGuiExclusionAreas` 枚举全部 global handlers；容器还合并 container handlers。`JeiExtraAreas` 只是其中一个来源。JEI 每次收集都创建 immutable 矩形值及去重 set，再分别与两个 overlay 内的上次 set 比较。**稳定的本体快照不会自动免去 JEI 的这次转换／集合比较。** 集合相等后不更新旧 set；改顺序或增加完全同值的重复矩形不构成此项变化。[J-screen-helper] [J-events] [J-cache]

`GuiProperties.areEqual` 在此固定版只比较 `screenClass、guiLeft、guiXSize、screenWidth、screenHeight`，并不比较 Screen 对象身份，也没有比较 `guiTop／guiYSize`。本文的“同值 geometry 路径”特指这个实现采用的相等关系，不是对全部 geometry 字段的完整相等承诺；不要把它推广为公共 API 规格。[J-properties]

同值 exclusions 也不是唯一 gate：原生筛选源、history 源和配置 listener 会设置 `screenPropertiesDirty` 或 `layoutDirty`；`updateScreenPropertiesIfDirty` 使用 `forceUpdate`，资源 reload 还会重建筛选器。这些入口可能在随后 `isListDisplayed／hasRoom／draw` 中执行，不能只盯 `updateExclusionAreas`。[J-overlay-dirty] [J-grid-nav] [J-bookmark-dirty] [J-reload]

## 3. 稳定帧到底复用什么，仍绘制什么

### 3.1 原生 ingredient 侧栏

| 复用对象 | 何时建立／更新 | 稳定帧的边界 |
| --- | --- | --- |
| `IngredientFilter.ingredientListCached` | `getElements` 先处理 dirty；缓存为空才 tokenize、搜索／可见过滤、排序并包装为 `IngredientElement` 列表；文本或原生数据／配置／可见性失效后再建 | 通常不对全部结果每帧重搜／重排；`getElements` 仍可能被调用，不能说“从不访问源”。[J-filter] |
| 网格 bounds、`IngredientListSlot` 及 blocked 状态 | `IngredientGridWithNavigation.updateBounds -> applyLayout -> IngredientGrid.updateBounds/updateSlots` | 几何不变且无 dirty 时不每帧重新调用 `calculateSlots`；平滑滚动的 row pixel offset 变化也可重建槽。[J-grid-nav] [J-grid] |
| 当前页映射／按 type 分组的 `BatchRenderElement` 与 overlays | `IngredientListRenderer.set(startIndex, ingredientList)` 遍历槽，从当前起始项填可见元素，重建 `renderElementsByType／renderOverlays` | `render` 直接遍历已建立的分组／overlays，不扫描筛选结果全量来决定本帧画什么。[J-list-renderer] |
| 页锚点、首项、页码字符串、导航 bounds | bounds／源变化时保留锚点并 `set` 当前页；`onLayoutChanged -> PageNavigation.updatePageNumber` | draw 仍计算文字的居中范围及绘制按钮／文字，不等于导航完全没工作。[J-grid-controller] [J-page-nav] |
| 已注册 renderer 对象 | `IngredientManager.getIngredientRenderer(type)` 从注册信息取得已有对象 | 查询 getter 不代表每格创建 renderer；但每格原生物品绘制、tooltip／custom renderer 仍可能有工作。[J-manager] |
| ItemStack batch 的模型与光照分类数据 | `ItemStackBatchRendererCache` 以 `List<BatchRenderElement<ItemStack>>` 为 key，上限 6 个批次 key，miss 才建立模型分类 | 缓存的是模型／stack／位置等 CPU 数据，不是6个物品／6张纹理，也不是帧缓冲图像。[J-batch-cache] [J-batch] |

网格每帧仍会绘制：可选槽背景、当前可见物品、数量／耐久等 item decorations、元素 overlay、hover highlight；外层另绘制搜索框、配置按钮、导航、scrollbar、history，鼠标需要时构建／绘制 tooltip。tick 对可见元素执行 `IElement.tick`，不应与 render 的频率混同。[J-grid-draw] [J-grid] [J-overlay-draw] [J-grid-nav]

**避让也仍有稳定帧成本：**

- `IngredientGrid.isMouseOver`、外层 `IngredientGridWithNavigation.isMouseOver` 会检查 exclusions 是否包含指针；不是所有矩形检查都被 layout cache 吞掉。[J-grid-hit] [J-grid-nav]
- 启用完整背景时，`IngredientGridBackgroundRenderer.draw -> GuiExclusionAreaShadow.calculateShadowAreas` 每帧逐矩形找与 panel 相交的 shadow，建立列表再绘制；未见该路径按 geometry 记忆结果。NONE 直接返回，BORDER_ONLY 走边框，不执行完整 shadow 路径。[J-background] [J-shadow]
- history 可见且自身背景关闭时，分隔线每次 draw 都通过 `calculateLineSegments` 过滤相交矩形、投影到 X 区间、排序、合并，之后画虚线；这也是稳定帧中的消费，不是仅变化时发生。[J-history]

所以，“通常能快画”可由复用筛选／布局／可见页和有限绘制工作解释；不能据此断言任何 E 数量、背景配置或第三方 renderer 下原生稳定帧都便宜。

### 3.2 batch 的精确含义

链路是 `IngredientListRenderer.render -> 按 IIngredientType 的列表 -> SafeIngredientUtil.renderBatch -> IIngredientRenderer.renderBatch`。接口默认实现仍逐元素调 `render`；若某 renderer 的 batch 曾抛错，SafeIngredientUtil 后续也会退回单个调用。因此“调用了 batch API”不等于所有类型都有专门优化。[J-list-renderer] [J-safe] [J-renderer-api]

ItemStack 专门实现的行为：[J-item-renderer] [J-batch-cache] [J-batch]

1. batch cache miss：逐元素取 `BakedModel`，分为 `noBlockLight／useBlockLight／customRender`；非 GUI 3D 的模型还经过 platform 的 limited-quad 适配。
2. 每帧：分别设置 flat／3D 光照，各组逐元素调用 `ItemRenderer.render(..., guiGraphics.bufferSource(), ..., bakedModel)`，组后 `flush`。
3. 逐元素调用 `renderItemDecorations`；customRender 列表逐元素回退 `ItemStackRenderer.render`，后者使用 `renderFakeItem + renderItemDecorations`。

这能减少模型准备和逐物品光照切换／flush 的重复机会，但源码没有证明“一张纹理、一个 draw call”。底层 RenderType、foil、custom renderer、缓冲与驱动提交仍可能拆分工作。坐标也在 batch key 的 `BatchRenderElement(ingredient,x,y)` 内；布局变化可能需要新的批次准备，不能假定位置变了仍然命中同一 key。[J-batch-element] [J-batch-cache]

### 3.3 原生配方界面不是材料侧栏的批处理复制品

- `IngredientLookupState` 缓存当前 category 的 `IFocusedRecipes`，`FocusedRecipes.getRecipes` 第一次才查询并物化 recipes。`RecipeGuiLogic` 按选中类别、container id、sorter stages 等保存 layout-list；bounds／分页变化取得当前页或滚动可见段，不在稳定 render 重新做 category lookup。[J-lookup-state] [J-focused] [J-recipe-logic] [J-visible-recipes]
- 非 craftable 排序路径使用 `LazyMappedList`，按需创建 layout 并保留最近 128 个索引的结果；BOOKMARKED 可先对 recipe 引用排序而不建立全部屏外 layout。**有 CRAFTABLE 且存在相应 transfer handler 时不是同一轻路径**：`ensureResults`／`calculateNextResult` 可能循环建立并检查多个 recipe，直到找到可用结果或耗尽，不能概括为“一 tick 只算一个配方”。[J-lazy-layout] [J-lazy-map]
- `RecipeGuiLayouts` 持有当前显示的 layout-with-buttons，稳定 draw 遍历它们；输入 handler 也有惰性 cache，在更换可见 layout 列表时失效。[J-recipe-layouts]
- `RecipeLayout.create` 执行 category 的 `setRecipe` 建槽；`ensureRecipeExtrasAreCreated` 为每个 layout 一次性调用 `createRecipeExtras`。稳定 draw 仍运行 category draw、slot draw、widgets、额外 drawable／decorator；tick 更新轮播和 widgets，不是静态截图。[J-recipe-layout-create] [J-recipe-layout-draw] [J-recipe-layout-tick]
- `RecipeSlot.draw -> drawIngredient -> SafeIngredientUtil.render` 是单物品 renderer 路径，不是材料网格的 `renderBatch`。tag／tooltip 候选与 tooltip data 有局部惰性缓存，显示 override 改变时失效，不能推广为所有 tooltip 或配方动画均被缓存。[J-recipe-slot-draw] [J-recipe-slot-cache] [J-recipe-slot-invalidate]

原生配方界面的候选布局与显示数量控制，使稳定帧通常不重复建立全部 recipe layouts；但新 focus、首次显示某 layout、craftable 排序和模组 category 自身 draw 都可以有额外成本。`RecipesGui.updateLayout` 的输入没有此 extra-areas set；此次避让集合变化的直接回调链是两侧 overlay，不是让配方主体跟着重新搜索所有 recipes。[J-recipes-update] [J-controller] [J-bookmark-bounds]

## 4. 对象寿命、首次打开与同值路径

### 4.1 原生 JEI

`JeiGuiStarter.start` 建一次 `FilterTextSource／IngredientFilter／IngredientListOverlay／BookmarkOverlay／RecipesGui／GuiEventHandler` 并交给 runtime。普通 Screen Init/Open 只是给这些已有对象更新属性；资源 reload 或 runtime 重启另算。首次 `getElements` 若尚未物化仍要搜索／排序；不能承诺这必定发生在首次背包打开，因为其他消费者（含 compat 的绑定 probe）也可能提前触达它。[J-start] [J-filter] [J-reload] [L-adapter]

要区分两种“再次打开”：[J-properties] [J-events] [J-cache]

1. **已有、有效且按 JEI 比较器相等的 Screen 属性 + 同值 set**：新的 Updater 没有 changed，`update()` 不回调。新 Screen 身份本身不是强制失效条件。
2. **Opening 时 Screen 尚未具备有效宽高，之后 init 才有效**：默认容器 handler 用 `GuiProperties.create`，width／height 非正就返回 null。若经历“上次有效 -> 当前无效 -> init 后有效”，即使最终几何与上次一样，也已经跨过失效／重新 bounds 路径。不能把稳定帧的同值优化直接等同于整个开屏无重建。默认 handler 注册见 [J-gui-plugin]。

`onGuiPropertiesChanged` 发现无效 properties 时，ingredient 侧 `clearScreen` 关闭 contents／history 并撤搜索焦点；bookmark 侧关闭 contents／history。`IngredientGridWithNavigation.close` 清可见网格、导航、resize 状态并停止 ghost drag，**不销毁 IngredientFilter 或整套 runtime**。[J-controller] [J-bookmark-bounds] [J-grid-nav]

**普通关屏不宜描述为“JEI 必定清空全部布局缓存”。** 固定 NeoForge 接线对 Closing 注册的是输入 `onGuiChanged`，未见在该事件直接调用 overlay `clearScreen`；宿主 mapped `Minecraft.setScreen` 字节码中，仅目标非 null 时派发 Opening（offsets 147–184），关旧屏派发 Closing／removed（185–212），随后非 null 目标才 `Screen.init`（237–267）。所以回到游戏且没有新 Screen 时，不等于一定执行一次 `updateScreen(null)`。下一次遇到无效／变化 properties 才会触发相应清屏／重排。此处是已有宿主字节码与 JEI 接线的静态事实，不是所有 mod 改写后的实机顺序保证。[J-nf-events]；字节码文件见第8节。

原生 `RecipesGui` 对象也由 runtime 持有，`show -> logic.showFocus -> open -> minecraft.setScreen(this)` 使用这个对象；但每次 show 新 lookup state 会清 `cachedRecipeLayoutsWithButtons` 等，`init -> updateSize -> updateLayout` 仍执行。`removed` 重置输入／tooltip；`onClose` 返回 parent 并清导航历史，不销毁 runtime。**对象复用不等于每次打开不做查询／布局。**[J-recipes-init] [J-recipes-life] [J-recipe-state]

### 4.2 原生侧栏与 LatticeUI 自有 JEI 模块：共享与不共享

| 项目 | 是否共享／差异 | 本地及上游主来源 |
| --- | --- | --- |
| 真正 JEI ingredient manager、搜索后端、typed ingredients、helper／renderer 注册 | compat adapter unwrap 当前 runtime 的同一 `IngredientFilter`，使用其 dirty、搜索、可见性及排序逻辑，不建立第二套索引；renderer 从同一 runtime manager 取得 | `JeiQueryAdapter456.kt` L43–69、75–125；`JeiQueries.kt` L440–460；[J-manager] |
| 原生当前文本与结果列表 cache | **不共享自有模块的 UI 文本／结果 cache。** 自有查询调用 `getIngredientListUncached` 并物化；不修改原生 filterText，不把自有结果写入 `ingredientListCached` | [L-adapter]；原生 cache [J-filter] |
| 自有查询寿命 | 每次 active client tick token 变化清旧 result cache／推进 revision；同 tick 同 raw query 可共享最多32个缓存 query。首次未缓存 query 还作一次该 tick 的原生 visibility sweep；不是原生稳定筛选列表那种跨 tick 复用策略 | `JeiQueries.kt` L107–126、278–325；[L-queries] |
| 自有模块的页码、文字编辑、cells／布局 | 每实例维护 draft、caret、page 等；render `view/cells/layout` 生成本地展示几何，不复用原生网格的槽／分页／导航布局。tick 对该结果逐项读取 type，尺寸 helper 每种 type 一次，不等于只循环 type 数次 | `JeiBrowserModule.kt` L35–97、151–171、409–410、460–508；`JeiBrowserLayout.kt` L25–52；[L-browser] [L-browser-layout] |
| 实际物品绘制 | renderer 对象可相同，但自有 helper 调单个 `renderer.render`；`NativeJeiBrowserSurface.ingredient` 每 cell 做前后 `gui.flush` 与 pose guard。**没有使用原生材料侧栏的按 type batch 列表和 ItemStack batch 入口** | `JeiQueries.kt` L446–448、`JeiBrowserSurface.kt` L87–95；[L-queries] [L-surface]；原生 [J-list-renderer] |
| 原生配方页面 | 自有模块经授权的 `context.openNativePage`，最终 public focus factory + 同一 `runtime.recipesGui.show`。真正打开的是原生 RecipesGui，不是另造 recipe renderer | `JeiBrowserModule.kt` L423–452、`JeiQueries.kt` L457–460；[L-browser] [L-queries] |
| extra areas | 独立的公开 presentation 接线：plugin 一次注册 global handler；每次读取当前 Screen 的 `ClientHostGeometry.occupiedAreas`，floor／ceil 后创建新的 Rect2i，不查询搜索引擎 | [L-plugin] [L-extra]；上游契约 [J-extra-api] |

本体两个宿主各自创建 `ClientModuleHostContent`，关闭／dispose 时释放它和占用发布者；runtime 在 tick 中按可见实例调用 factory，retire 时 `invalidated(RETIRED)` 与 `close`，不会把原生 sidebar 对象作为自有模块实例借来用。自有 `JeiBrowserModule.close` 清自身结果／文本／维度等，但不是 `JeiQueries.unbind`；共享查询绑定由 JEI runtime callback 管理。创建及关闭：[L-hosts] [L-shared-host] [L-host-close] [L-shared-close] [L-content-close] [L-module-runtime] [L-module-close]；模块与绑定：[L-browser] [L-plugin]。

这提供了“开屏首次本地实例／首次 active tick”和“JEI runtime 首次启动”的实际区别。**不能仅因共享引擎，就认为自有模块享有原生筛选结果跨 tick cache、可见槽 cache 或 batch 成本。反过来，这些差异也不能直接解释编辑拖放尖峰：自有 browser 在非 USE 模式的 tick 会清结果后返回，不发起查询。**[L-browser] L65–81。若放下后仍在 EDIT_IDLE，应优先测真实执行链，而不是先归因于自有全文查询。

## 5. 占用变化后的完整消费与循环成本

以下记号只描述源码循环，不是本机耗时估计：

- `E`：JEI 收集去重后的全部 exclusions 数，来自全部 global／container handlers。
- `S`：某次 `calculateSlots` 真正枚举的网格槽数，不是 Minecraft 容器真实槽数。
- `K`：RECTANGULAR 备用搜索中，通过边界检查、实际调用 `createRectangularLayout` 的候选数。
- `N`：当前 ingredient／bookmark／history 源结果数；`M`：导航条与矩形相交后得到的区间数。

### 5.1 一次变化会重新算哪些部分

```text
updateOverlayProperties
  -> ingredient cache update -> onGuiPropertiesChanged -> updateBounds
       IngredientListOverlayLayout.calculate（右侧可用区／history预留）
       contents.getPageAnchorElement
       contents.updateBounds
         calculateLayout（button 或 scrollbar） -> applyLayout
         IngredientGrid.updateBounds -> calculateAvailableSlotCount -> updateSlots
       contents.updateLayoutKeepingPageAnchorVisible
         查锚点／页首或scroll state -> grid.set -> renderer.set
       [若右侧history有预留区域] history.updateBounds + updateLayout + resize bounds
       searchField.setValue/updateBounds + configButton.updateBounds
  -> bookmark cache update -> onGuiPropertiesChanged -> updateBounds
       BookmarkOverlayLayout.calculateDisplayArea（左侧逐矩形裁剪）
       contents.updateBounds + updateLayoutKeepingPageAnchorVisible
       [若左侧history有预留区域] history.updateBounds + updateLayout + resize bounds
       bookmarkButton/historyButton.updateBounds
```

来源：[J-controller] [J-grid-nav] [J-grid] [J-grid-controller] [J-bookmark-bounds] [J-bookmark-layout] [J-history]。两边各持自己的 geometry cache，得到同一个新 set 不代表只算一次网格。history 的数据源共享，左右 history view 各有自己的 grid；是否执行其更新取决于启用、显示侧、高度等条件，不能说每次一定重排四个可见网格。[J-overlay-helper] [J-history-config]

bookmark 的 `onGuiPropertiesChanged/updateBounds` 不是先检查“是否有书签、toggle是否显示”再决定是否重排 contents；`isListDisplayed` 是显示 gate。不能因左侧看起来没有物品，就凭视觉排除其 bounds 计算。[J-bookmark-dirty] [J-bookmark-bounds]

单纯 geometry 变化不直接调用 `IngredientFilter.invalidateCache`。`contents.updateBounds` 会读 `source.getElements().size()`，若源刚好 dirty／cache为空，则这次也可能承接搜索／排序；若缓存有效，只读原列表。需要在 profiler 中把布局与恰好被其触发的源刷新分开。[J-grid-nav] [J-filter]

### 5.2 逐槽避让：计数阶段本身会建立槽描述

`calculateAvailableSlotCount` 不是常数的行列乘法：它先 `calculateSlots` 建立列表，再遍历列表数 blocked。`calculateSlots` 的双层 Y／X 循环为每槽建立矩形及 `SlotLayout`；每槽将 slot rect 扩2像素，用 `MathUtil.intersects -> stream.anyMatch` 检查 exclusions，相交可短路，不相交则可能检查到最后一个。[J-slots] [J-intersects]

因此，一次这种调用中，逐槽矩形相交检查的上界是 `S × E` 次，实际取决于相交顺序和短路；还存在槽描述／列表分配及计数遍历。此处只是直接由两层槽循环和每槽 anyMatch 得出的次数界，不是微秒／毫秒结论。

同一最终布局不只检查一遍：布局候选先计算容量；`IngredientGrid.updateBounds` 又计算可见容量，随后 `updateSlots(0)` 再建实际 `IngredientListSlot`；平滑滚动 offset 改变时 `set` 还可能更新槽。不能只采样最终绘制的槽数或单个 getter，就视作所有消费。[J-grid] [J-grid-nav]

### 5.3 RECTANGULAR 的快路径与候选搜索

此分支仅在 **button 导航开启且 layoutMode=RECTANGULAR** 时进入；scrollbar 走另一实现，button 的 AUTO_HIDE 可先算无导航布局，再决定要不要重算有导航布局。[J-button-entry] [J-scrollbar]

1. **先尝试初始布局。** 计算初始 grid 的可用槽数和默认导航条；导航条与任一 exclusion 相交就视为导航无 room。只要初始 `hasRoom`，或 grid 本身为空，就立即返回，完全不构造下面的备用候选。[J-rect-search] [J-rect-create]
2. **失败才构造坐标集合。** Y set 有3次基础插入，并为每个 exclusion 插入2个边缘派生位置。每个可尝试列数重新构造 X set，有4次基础插入，并为每个 exclusion 插入2个派生位置。全部使用 LinkedHashSet 去重；循环取的是整个 exclusion set，不是先建立空间索引只留下当前侧边相交项。[J-rect-search]
3. **列数 -> Y -> X 的嵌套遍历。** Y 决定能放的行数，小于最少行数就跳过；X/Y 形成 grid rect，不在 availableGridArea 内则跳过；其余每个候选都执行 `createRectangularLayout`，其中先逐槽计数，然后才检查导航条是否与 exclusions 相交。[J-rect-search] [J-rect-create]
4. **不是找到第一个可行候选就结束。** 会比较可用槽数、原始槽数、位移、宽度、Y/X 等次序选 best；循环之后返回 best 或 initial。[J-rect-search] [J-rect-rank]

据插入和循环代码，可以精确表述规模关系：若实际尝试的列数种类为 `C`，唯一坐标数满足 `Y ≤ 3+2E`、每列的 `Xc ≤ 4+2E`；边界／最少行数检查前至多尝试 `Σc(Y × Xc)` 个位置组合。真正付出完整候选成本的是其中 `K` 个，槽相交测试的次数界为 `Σk(Sk × E)`，每候选还有导航 `anyMatch`。**这些是条件性的循环次数界，不是声称会全部达到、更不是把矩形数直接换算成卡顿时长。** 重复边缘会大幅减少唯一坐标，越界位置也会跳过，而初始成功时整个 `K=0` 备用搜索不执行。[J-rect-search] [J-rect-create]

这解释了为何“复杂避让”不仅取决于矩形数，还取决于独立边缘数、导航条是否受阻、可尝试列数、边界过滤后的候选数、每候选槽数和相交短路。简单容器没有这类复杂占用时可以直接命中初始布局；但本轮没有采样用户实际的初始 `hasRoom` 或 `K`，不能宣告已走此慢分支。

### 5.4 所谓“切割／避让”在这个固定实现里是什么

- **非上述 RECTANGULAR 导航分支：** 先取 grid，逐槽判断 blocked；默认导航冲突时，`calculateNavigationAreaAvoidingExclusions` 遍历 E，取与导航 strip 相交的 X 区间，对其中 M 个区间排序，线性扫出 gaps，再遍历 gaps 选满足最小宽度且位移较小的位置。若导航完全没地方，另遍历 E 求一次下移量，重新计算网格／导航。这里是**一维区间切分／合并**，不是将全屏递归切成所有空矩形。[J-button-entry] [J-nav-gaps]
- **shrinkToFit：** 当配置启用、有 room、结果量不超过容量，按候选行数循环；每个行数重新对 exclusions 数槽，还可能检查移动后的导航相交，找到满足条件的行数才返回。history／bookmark 的结果量较少时也可能进入；结果少不保证完全免除重算。[J-shrink]
- **scrollbar：** 根据尺寸／配置留滚动条位置，数 grid 槽；AUTO_HIDE 可能先无 scrollbar 再有 scrollbar，平滑滚动还可能对 fully-visible area 再数一次。未见 RECTANGULAR 那套边缘候选搜索，也未见滚动条自身像 button 导航一样择 gaps；这不等于改用它必定不卡或绝不遮挡。[J-scrollbar]
- **bookmark 的左侧显示区：** `calculateDisplayArea` 遍历 E，检查与 GUI 竖向重叠且贴 GUI 左侧的矩形，取可用右边界；随后再走其 grid 逻辑，不是全屏任意自由窗口摆放。[J-bookmark-layout]
- **search/config：** `IngredientListOverlayLayout` 没有 exclusions 参数，按屏幕／容器边界及 contents 背景推导。不能把公开 extra areas 解释为搜索栏、配置按钮与任意矩形都能自动完美避让。[J-overlay-layout]

这里没有依据把该链描述成“通用二维递归切割导致指数爆炸”；实际可证的是坐标候选组合、槽×矩形遍历、一维区间排序／gap，以及候选行数循环。

### 5.5 分页／锚点不是完全无关的尾部

几何改变容量后，`updateLayoutKeepingPageAnchorVisible` 会取源列表，再查锚点／重算页首或 scroll state，调用 `grid.set -> IngredientListRenderer.set` 重建当前页元素分组，最后更新导航页码。`IngredientGridPageState.findIndexOfIngredientElement` 明确从0循环扫描结果，找到同内存 ingredient 即停止；它不调用全量 UID／subtype 比较，但在锚点靠后／不存在时仍可能扫过许多 N 项。[J-grid-controller] [J-page-state] [J-list-renderer]

此项与 E 无直接乘法关系，却可能与布局重排同帧发生。测量时也要包括 current page／anchor／renderer.set，而不止 `calculateBounds`。

原生书签自己的拖动还会更新 `mouseExclusionArea`，停止时设 null，从而触发 bookmark 重排；它是 JEI 书签手势，不应拿来替代 LatticeUI 模块编辑拖放的调用链证据。[J-bookmark-drag]

## 6. 对当前症状的分级解释

### A. 源码可以证明的事实

- 当前本体 `HostAreaPublication` 拖动时取 `committedBounds`，同值 projection 不重投影／发布；放下后最终边界若变了，后续入口可以发布新的快照。`JeiExtraAreas` 仍会转换快照，JEI 仍会收集／比较，并在实际变化时执行第5节链路。[L-publication] [L-extra] [J-events]
- 本体缓存只消除了重复生产／重复变值机会，**没有修改 JEI 比较器、候选搜索、槽遍历或渲染实现**。因此拖动改善和放下一次短停顿在机制上并不矛盾；但这句话不是停顿归因。[L-publication] [J-rect-search]
- 开屏至少可能涉及宿主／模块初始化、公开占用首次发布、JEI 属性有效化与 bounds、首次可见页绘制准备；它与一个已经稳定的 Screen 连续 render 不同。[L-hosts] [L-shared-host] [L-module-runtime] [J-events] [J-filter] [J-batch]
- 本体已有 F8 的 `geometry_publish／geometry_project` 不包含 JEI 将矩形消费后的全链；`screen_pre_to_post` 是墙钟包络，不是本体独占 CPU，也不含所有开屏／帧外工作。看 getter 很小不能排除消费端，看包络很大也不能锁定消费端。[L-f8]

### B. 与症状相符、但未测的候选（作为下一次采样优先级，不是根因排名）

| 候选 | 若参与当前停顿，下一次应看到什么 | 如何反证／区分 |
| --- | --- | --- |
| 一次真实 geometry 变化后的 JEI 重排，尤其 RECTANGULAR 备用搜索 | 放下／开屏后 `onGuiPropertiesChanged -> updateBounds` 同时出现；若是备用搜索，应有 initial 无 room、非零 K 及槽遍历热点 | 停顿帧没有相应 callback，或耗时很小；初始始终成功则排除“备用搜索”这一子项，不排除其他重排 |
| 开屏阶段多份不同的中间属性／占用快照被依次消费 | 同次开屏出现多次不同 set／properties 和多次布局，不能只看到多次 getter 就算成立 | 多次读取值完全相同、没有额外 dirty 时应只比较；记录回调次数区分 |
| 本体放下事务：保存／刷新／控件重建，或开屏创建／恢复 | 慢点位于 `input_release／widget_rebuild` 或 init／store／恢复链，JEI回调另在后续渲染 | 用输入回调、布局保存、widget、JEI边界的同步时序分开；不要把“下个render慢”误记为release体本身 |
| 首次可见材料批次准备／原生绘制、custom renderer 或驱动等待 | 布局结束后 `ItemStackBatchRenderer` 构造／渲染或 native render／flush 出现尖峰；同输入预热后变化可帮助判断 | 若 CPU 栈集中在布局、保存或 GC，则不能拿 batch 缓存解释全部停顿；JFR单独也不提供完整GPU耗时 |
| 自有 JEI 模块首次 active query／tick／布局 | USE 模式并有该模块时，query materialization／visibility sweep／metadata／单格绘制可见 | 持续 EDIT 的模块拖放不经过其查询路径，不能用这个候选包办放下问题；无该模块场景也要对照 |

候选依据是前文已引源码及本体实际 release／init 接线：[L-release] [L-shared-release] [L-hosts] [L-shared-host] [L-queries] [L-browser]。F8 对 release 内保存／重建的测量范围见 [L-f8]；未对保存链作本轮实测。其他 mod 监听器、JIT／类加载、GC、资源／驱动等待是否发生，当前均没有试修后证据，不能凭一次视觉短停顿排除或确认。

### C. 尚缺证据

任务给定的旧真实 F8 场景为 **124..206 个占用矩形、7个模块、46个真实槽，GUI 640×338**。它只能提示比较输入规模：矩形统计来自本体发布侧，不必等于 JEI 合并所有 handler 并去重后的 E；46 是宿主真实槽数，不是 JEI 候选网格的 S；7个模块也不能推导唯一 X/Y 边缘数或 K。试修前样本不能冒充试修后新测量。[L-f8] [L-cache-verification]；上述具体规模由本次研究任务提供。

当前仍缺：试修后背包／公共叠加层各自的完整 F8、首次打开前已启动的采样、JEI实际导航／layout／history／背景配置、消费set及候选计数、慢release与随后帧的关联、CPU／分配／GC栈，以及GPU／driver等待证据。**本报告没有测得新的真实耗时，没有定位 JEI 根因。**

## 7. 针对性测量与低风险后续方向（均为建议，未实施）

### 7.1 测量点：要覆盖生产、比较、重排与绘制

| 边界 | 建议记录的量 | 要区分的问题 |
| --- | --- | --- |
| 本体 init／attach、`HostAreaPublication.publish`、release／widget rebuild | Screen／host寿命标识，事件／帧序号，phase，实际投影／发布次数与值变更，输入回调起止 | 开屏初始化、放下事务、首次新集合各占多少；不记录物品payload／凭据 |
| compat `JeiExtraAreas.getGuiExtraAreas` | 调用次数、输入／输出矩形数、转换时间 | 本体缓存命中仍有多少公开适配工作；不把此点命名为“JEI总耗时” |
| JEI `updateOverlayProperties` 与两 `Updater` | 整体收集转换、set大小／值变化、properties有效性／比较结果、`forceUpdate`来源 | 多次poll vs 多次实际回调；哪些是 init 的无效->有效过渡 |
| 两侧 `onGuiPropertiesChanged/updateBounds`，history | 各自inclusive时间／调用次数、source是否dirty、具体哪一侧history参与 | 不因bookmark不显示就漏记，也不把父子时间相加 |
| `calculateRectangularLayout` | initial hasRoom、C、唯一Y/X数量、越界／行数跳过数、K、每候选槽数／相交测试次数 | 是否真进入候选搜索，E如何转为实际工作，避免仅凭矩形数推算 |
| 其他布局与最终应用 | AUTO_HIDE几次计算、shrink行尝试、gap区间数／排序、`calculateAvailableSlotCount/calculateSlots`次数、实际槽对象数 | 重复数槽、候选被导航否决前已付出的成本、scrollbar与button差异 |
| 页与绘制准备 | anchor扫描步数、`renderer.set`、type分组数量、ItemStack batch miss／构造 | 布局容量变化后的尾部成本，而非误判为每帧全量搜索 |
| 稳定render与首次可见render | grid／history／背景shadow／分隔线、batch render、custom renderer、tooltip、flush | 变更帧CPU工作和稳定帧提交／驱动等待是否为不同问题 |
| 自有查询模块（仅USE时） | 原有 `JeiQueries.metrics` 的 materializations、cacheHits、materializationNanos；独立记录metadata、cells、per-cell render | 查询策略与原生缓存不是同一机制，但不要改变保守stamp语义来制造对照 |

方法优先为用户自行在 Windows 客户端打开前启动的 JFR／采样 profiler，再按边界补少量聚合计数。F8 目前通常在 Screen 内开启，不能单凭开屏后的录制宣称测到了此前 init；也不能以 tick phase替代实际release前后时间线。插桩JEI内部若需要额外适配，应另获授权，不因诊断扩张公开query反射桥。任何方法均不自动获得操作游戏／GUI的授权。

建议对照流程：保留旧样本；固定窗口、GUI缩放、资源、JEI配置、物品和模块集合，分别观察两宿主的首次打开／预热重开、USE静止、EDIT静止、拖动、实际改变位置后放下、取消／原位放下。先用原配置测事实，再由用户单变量试验history开关或导航／layout模式；配置变化本身是对照变量，不当作修复。保留慢帧／慢输入尾部而不只看均值；父子计时是包含关系。

### 7.2 保持边界的后续方向

1. **先确认一次重排的触发与成本，不继续盲目冻结／节流。** 保持当前 committed-during-drag 约定、关闭撤销和快照寿命。若证实开屏同一事务发布多个不完整的中间集合，可研究只在该事务内发布最终完整快照；不能以跨帧延迟或屏蔽失效换取“快”。同值已经有 cache，不能重复添加一层后就宣称消除了真实变值的JEI成本。[L-publication] [J-cache]
2. **保留公开 Interface 与轻量 getter。** 继续只读 `ClientHostGeometry`；`JeiExtraAreas` 每次交付新的可变 `Rect2i`，不泄露可被JEI／其他调用方改写的缓存对象，不在 getter 查询／probe／保存。不要把布局适配纳入现有独立查询反射桥。[L-extra] [L-plugin]
3. **若要减少矩形，先做真实消费结果的差分，而非只比较并集。** 完全重复矩形已由JEI set去重；生产侧去重只能减少传输／转换，不必然减少E。即使矩形合并前后的覆盖并集相同，RECTANGULAR 候选边缘、bookmark贴边裁剪、逐矩形shadow也可能变化；直接换成模块大外框还会填掉原可用空隙。只有连slot blocked、导航位置、bookmark／history布局与视觉避让都证明满足既定语义后，才讨论表示简化，不预设它低风险。[J-rect-search] [J-bookmark-layout] [J-shadow]
4. **自有模块先考虑纯展示几何复用，而不是改变查询安全语义。** 若测得 `view/cells/layout` 分配明显，可在正确的尺寸／变体／native-size／当前结果stamp与page键下复用布局数据；仍须失效hover、capture与tooltip，不能跨tick继续使用过期typed snapshot。不要为了模仿原生cache而改原生文本、偷用其当前查询结果，或省略约定的dirty／visibility处理。[L-browser] [L-queries] [L-adapter]
5. **公开 batch 只作为测量支持后的单独候选，不直接删每格flush。** 可研究在当前绑定／当前帧内按真实type调用公开 `renderBatch`，不长期持renderer、不强制ItemStack、不跨模块／层带合批；继续处理custom renderer异常、clip、pose、Z与唯一tooltip。`BatchRenderElement` 契约是GUI屏幕坐标，JEI调用前不平移pose，现有模块使用局部绘制frame，不能把局部cell坐标原样套入原生batch并声称语义相同。坐标与guard边界未证明前，不应实施。[J-renderer-api] [J-batch-element] [L-surface]；ADR0007仍有效。

若确证热点在JEI候选算法本身，可另向上游提出保持候选选择语义的优化／计数报告；不以新增JEI内部反射、替换原生输入、修改原生搜索状态或fork一套recipe GUI作为本轮“低风险修复”。本轮只给建议，所有实现与实机验收需下一次明确授权。

## 8. 实际 jar 静态复核与本轮文件范围

已保留的反汇编文件均位于 `/tmp/opencode/latticeui-jei-native-research-20261028/bytecode/`。关键交叉核对：

| 类／方法 | 真实字节码对应信号 |
| --- | --- |
| `GuiPropertiesCache$Updater.updateExclusionAreas` | offsets 0–29 调 `Set.equals`，不等才赋旧set并置changed；`update` 0–11 按changed调用通知，`forceUpdate`直达通知 |
| `IngredientGridButtonNavigationLayout.calculateRectangularLayout` | offsets 23–41 为 initial提前返回；182–322建Y；325–749为列数、Y、X循环；650–676检查边界后调用create并测room；不是getter内工作 |
| 同类 `createRectangularLayout` | offsets 0–5先调用`calculateAvailableSlotCount`，21–44再导航`anyMatch`；与固定源码先数槽后判断导航一致 |
| `IngredientGridLayout.calculateSlots/isSlotBlocked` | 双层坐标循环建`SlotLayout`；isSlotBlocked offsets 0–9为`expandBy(2) -> MathUtil.intersects` |
| `IngredientGridWithNavigation.applyLayout` | 有room才`IngredientGrid.updateBounds`，然后导航／scrollbar／background；无room转clearLayout |
| `ItemStackBatchRendererCache` | constructor调用`CacheBuilder.maximumSize(6)`；`renderBatch`用`getUnchecked(elements)`后执行batch render |
| `ItemStackBatchRenderer.render/renderItem` | 两光照组逐项调用renderItem、组后flush；随后逐项decorations和customRender；renderItem调用`ItemRenderer.render`与当前bufferSource，无整页预渲染图片路径 |
| `RecipeGuiLogic`、`RecipeGuiLayouts`、`RecipeSlot`、`LazyRecipeLayoutList` | 已导出供复查；主文的可见layout、惰性列表与单槽render判断以固定源码行范围为主，不声称逐条反汇编验收了全部配方／模组路径 |
| 宿主 `net.minecraft.client.Minecraft.setScreen` | 非null目标才Opening，旧屏Closing/removed后替换screen，再非null目标init；证据来自既有mapped宿主jar，非JEIjar |

此外保留了 `GuiEventHandler`、`IngredientGridScrollbarLayout`、`IngredientGridBackgroundRenderer`、`GuiExclusionAreaShadow`、`IngredientListRenderer`、`GuiProperties` 的反汇编及第一方源码，便于下一轮对照；这些是静态证据，不是执行次数／真实耗时。

**本轮唯一新增的仓库文件：本报告。** 未修改 `docs/research/first-batch-compatibility-1.21.1.md` 或任何实现、测试、既有规划／领域／ADR／F8／缓存候选文件。源码下载与字节码只写入上述新临时目录，无凭据。现有候选和用户工作全部保留。

## 来源索引

以下 JEI 来源均为第一方固定 commit，链接包含用于本报告的行范围；本地来源仅支持“当前接线／试修”的判断，不充当JEI上游规格。

[J-start]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/startup/JeiGuiStarter.java#L98-L260
[J-events]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/events/GuiEventHandler.java#L50-L153
[J-nf-events]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/NeoForge/src/main/java/mezz/jei/neoforge/startup/EventRegistration.java#L31-L162
[J-cache]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/GuiPropertiesCache.java#L48-L104
[J-properties]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Common/src/main/java/mezz/jei/common/gui/GuiProperties.java#L20-L64
[J-screen-helper]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/gui/helpers/ScreenHelper.java#L55-L75
[J-gui-plugin]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/plugins/JeiGuiPlugin.java#L30-L40
[J-controller]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/IngredientListOverlayController.java#L128-L204
[J-overlay-dirty]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/IngredientListOverlay.java#L82-L179
[J-overlay-draw]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/IngredientListOverlay.java#L186-L265
[J-filter]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/ingredients/IngredientFilter.java#L119-L345
[J-grid-nav]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridWithNavigation.java#L110-L421
[J-grid]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGrid.java#L99-L321
[J-grid-draw]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGrid.java#L143-L229
[J-grid-hit]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGrid.java#L253-L321
[J-list-renderer]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientListRenderer.java#L29-L132
[J-grid-controller]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridWithNavigationController.java#L79-L147
[J-page-state]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridPageState.java#L33-L89
[J-page-nav]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/PageNavigation.java#L74-L117
[J-manager]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/ingredients/IngredientManager.java#L79-L102
[J-item-renderer]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/render/ItemStackRenderer.java#L22-L46
[J-renderer-api]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Common/src/api/java/mezz/jei/api/ingredients/IIngredientRenderer.java#L25-L67
[J-safe]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Common/src/main/java/mezz/jei/common/util/SafeIngredientUtil.java#L144-L215
[J-batch-cache]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/render/batch/ItemStackBatchRendererCache.java#L15-L32
[J-batch]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/render/batch/ItemStackBatchRenderer.java#L26-L131
[J-batch-element]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Common/src/api/java/mezz/jei/api/ingredients/rendering/BatchRenderElement.java#L8-L19
[J-background]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridBackgroundRenderer.java#L33-L79
[J-shadow]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/GuiExclusionAreaShadow.java#L20-L69
[J-history]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/bookmarks/history/LookupHistoryOverlay.java#L61-L228
[J-bookmark-dirty]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/bookmarks/BookmarkOverlay.java#L112-L180
[J-bookmark-bounds]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/bookmarks/BookmarkOverlay.java#L168-L232
[J-bookmark-layout]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/bookmarks/BookmarkOverlayLayout.java#L12-L31
[J-overlay-helper]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/startup/OverlayHelper.java#L84-L221
[J-history-config]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/history/LookupHistoryGridConfig.java#L23-L75
[J-overlay-layout]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/IngredientListOverlayLayout.java#L15-L109
[J-slots]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridLayout.java#L54-L95
[J-intersects]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Common/src/main/java/mezz/jei/common/util/MathUtil.java#L24-L27
[J-button-entry]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridButtonNavigationLayout.java#L22-L128
[J-rect-search]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridButtonNavigationLayout.java#L130-L234
[J-rect-create]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridButtonNavigationLayout.java#L236-L263
[J-rect-rank]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridButtonNavigationLayout.java#L272-L311
[J-nav-gaps]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridButtonNavigationLayout.java#L314-L459
[J-shrink]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridWithNavigationLayout.java#L114-L179
[J-scrollbar]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/ingredients/IngredientGridScrollbarLayout.java#L15-L180
[J-bookmark-drag]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/overlay/bookmarks/BookmarkDrag.java#L76-L136
[J-reload]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/startup/ResourceReloadHandler.java#L19-L29
[J-extra-api]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Common/src/api/java/mezz/jei/api/gui/handlers/IGlobalGuiHandler.java#L14-L32
[J-lookup-state]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/lookups/IngredientLookupState.java#L162-L168
[J-focused]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/lookups/FocusedRecipes.java#L38-L47
[J-visible-recipes]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/lookups/ILookupState.java#L42-L49
[J-recipe-logic]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/RecipeGuiLogic.java#L260-L322
[J-recipe-state]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/RecipeGuiLogic.java#L182-L198
[J-lazy-layout]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/layouts/LazyRecipeLayoutList.java#L33-L208
[J-lazy-map]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Common/src/main/java/mezz/jei/common/util/LazyMappedList.java#L14-L45
[J-recipe-layouts]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/RecipeGuiLayouts.java#L30-L220
[J-recipe-layout-create]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/gui/recipes/RecipeLayout.java#L106-L185
[J-recipe-layout-draw]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/gui/recipes/RecipeLayout.java#L192-L269
[J-recipe-layout-tick]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/gui/recipes/RecipeLayout.java#L426-L458
[J-recipe-slot-draw]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/gui/ingredients/RecipeSlot.java#L302-L378
[J-recipe-slot-cache]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/gui/ingredients/RecipeSlot.java#L264-L281
[J-recipe-slot-invalidate]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Library/src/main/java/mezz/jei/library/gui/ingredients/RecipeSlot.java#L430-L452
[J-recipes-init]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/RecipesGui.java#L310-L338
[J-recipes-life]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/RecipesGui.java#L653-L723
[J-recipes-update]: https://github.com/mezz/JustEnoughItems/blob/c35dd12f6cb9b89ed803c621c879d382c67bca80/Gui/src/main/java/mezz/jei/gui/recipes/RecipesGui.java#L774-L828

[L-publication]: ../../src/main/kotlin/com/nullsora/latticeui/client/host/HostAreaPublication.kt#L29-L76
[L-f8]: ../verification/f8-diagnostics-20261028.md#L29-L53
[L-cache-verification]: ../verification/occupied-area-cache-20261028.md#L5-L25
[L-adapter]: ../../../latticeui-compat-1.21.1/src/main/kotlin/com/nullsora/latticeui_compat/integration/jei/JeiQueryAdapter456.kt#L43-L143
[L-queries]: ../../../latticeui-compat-1.21.1/src/main/kotlin/com/nullsora/latticeui_compat/integration/jei/JeiQueries.kt#L278-L460
[L-browser]: ../../../latticeui-compat-1.21.1/src/main/kotlin/com/nullsora/latticeui_compat/integration/jei/JeiBrowserModule.kt#L65-L614
[L-browser-layout]: ../../../latticeui-compat-1.21.1/src/main/kotlin/com/nullsora/latticeui_compat/integration/jei/JeiBrowserLayout.kt#L25-L52
[L-surface]: ../../../latticeui-compat-1.21.1/src/main/kotlin/com/nullsora/latticeui_compat/integration/jei/JeiBrowserSurface.kt#L87-L103
[L-plugin]: ../../../latticeui-compat-1.21.1/src/main/kotlin/com/nullsora/latticeui_compat/integration/jei/LatticeUIJeiPlugin.kt#L12-L26
[L-extra]: ../../../latticeui-compat-1.21.1/src/main/kotlin/com/nullsora/latticeui_compat/integration/jei/JeiExtraAreas.kt#L12-L30
[L-hosts]: ../../src/main/kotlin/com/nullsora/latticeui/client/host/LatticeInventoryScreen.kt#L196-L255
[L-shared-host]: ../../src/main/kotlin/com/nullsora/latticeui/client/host/SharedOverlayHost.kt#L83-L96
[L-host-close]: ../../src/main/kotlin/com/nullsora/latticeui/client/host/LatticeInventoryScreen.kt#L1136-L1172
[L-shared-close]: ../../src/main/kotlin/com/nullsora/latticeui/client/host/SharedOverlayHost.kt#L1268-L1270
[L-content-close]: ../../src/main/kotlin/com/nullsora/latticeui/client/modules/ClientModuleHostContent.kt#L113-L123
[L-module-runtime]: ../../src/main/kotlin/com/nullsora/latticeui/client/modules/ClientModuleRuntime.kt#L287-L323
[L-module-close]: ../../src/main/kotlin/com/nullsora/latticeui/client/modules/ClientModuleRuntime.kt#L484-L497
[L-release]: ../../src/main/kotlin/com/nullsora/latticeui/client/host/LatticeInventoryScreen.kt#L787-L842
[L-shared-release]: ../../src/main/kotlin/com/nullsora/latticeui/client/host/SharedOverlayHost.kt#L650-L692

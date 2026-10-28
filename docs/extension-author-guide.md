# 独立模组作者接入指南（开发候选）

**开发候选，2026-10-28完整自动化、原样作者示例编译及独立复审已通过，真实客户端未验。** 本文同步当前变体／尺寸声明，本轮修复、验证与限制见[UI改进记录](verification/issue-20-ui-polish.md)，不沿用旧候选结果。不是已发布SDK、二进制稳定承诺或旧布局格式迁移保证。下文例子不进入发布源码或fixture，不替代JEI／Curios的真实接入门槛，代理不启动游戏代验。

任意独立模组都可使用自己的 namespace，仅依赖 LatticeUI 接入；不要求依赖官方 Compat、使用其 package，或获得 friend compilation、反射本体私有对象的权限。本文中的 `examplemod` 是作者自己的模组，不是本体白名单。

## 1. 当前入口与注册时序

| 公共入口 | 当前边界 |
| --- | --- |
| [`ModuleDefinition`](../src/main/kotlin/com/nullsora/latticeui/api/ModuleDefinition.kt)、[`ModuleRegistries`](../src/main/kotlin/com/nullsora/latticeui/api/ModuleRegistry.kt)、[`ModuleSettingsPort`](../src/main/kotlin/com/nullsora/latticeui/api/ModuleSettings.kt) | 定义／冻结目录、布局会话与真实文件设置切片已有实现；作者不直接持有或写入 LayoutSession／LayoutStore。 |
| [`ClientModules`](../src/main/kotlin/com/nullsora/latticeui/api/client/ClientModules.kt)、[`ClientModule`](../src/main/kotlin/com/nullsora/latticeui/api/client/ClientModule.kt) | 已接两类真实宿主、HIGHEST Pre、客户端tick及原生页面生命周期，原始pointer修饰键与resize取消已有两布局自动化及定向核验；**实际页面往返／图形运行未验收**。注册成功不等于所有客户端能力已通过。 |
| [`ClientHostGeometry`](../src/main/kotlin/com/nullsora/latticeui/api/client/ClientHostGeometry.kt) | `occupiedAreas(screen): List<HostGuiRect>`只读当前既有宿主的已发布缓存；附属已接公开JEI extra-areas Adapter并通过无窗口行为验证，不创建宿主或授予库存权限，真实JEI视觉仍待验。 |
| [`CommandDefinition`／`HostCommandPort`](../src/main/kotlin/com/nullsora/latticeui/api/commands/Commands.kt)、[`CommandCodecs`](../src/main/kotlin/com/nullsora/latticeui/api/commands/CommandCodec.kt)、[`ServerCommands`](../src/main/kotlin/com/nullsora/latticeui/api/commands/ServerCommands.kt) | 公共声明、服务端注册、公开上下文消费及宿主资格／同序权威通路已有实现；真实Curios目标／同步有GameTest证据，完整游戏内host→网络→目标→回执仍未验收。 |

注册顺序：

1. 在自己模组的 common 初始化中创建不可变定义／设置键，调用 `ModuleRegistries.register(definition)`。若只需客户端目录，也可以只在客户端接线元数据；有服务端命令的模块必须在服务端有对应定义。
2. **元数据注册成功之后**，仅从 client-only 初始化调用 `ClientModules.register(typeId, factory, availability)`。它不会提前冻结 common 目录，缺定义的工厂会被拒绝。
3. 需要游戏状态操作时，另在服务端初始化注册 handler；不要从渲染类或工厂静态初始化服务端实现。
4. 所有提供者完成注册后才允许首次布局打开。`ModuleRegistries.snapshot()` 会冻结 common 目录；`ClientModules.snapshot()` 会冻结 common 与 client 目录。它们是本体打开布局用的入口，**不要为查询自己的条目而提前调用**；注册期间可用 `ModuleRegistries.find(id)`。

当前没有专用“提供者注册事件”；使用上述初始化顺序，在首次真实宿主打开冻结目录之前完成。附属候选使用平台标准的client-only `FMLClientSetupEvent.enqueueWork`，在common定义完成后注册客户端工厂；它不是LatticeUI专用事件。不要虚构事件名称或用首次render懒注册代替初始化。重复ID、非法定义、缺定义工厂及冻结后注册均须处理，不能覆盖旧条目；可选集成失败应明确停用该集成，不反复重试注册。

common 文件的字段、父类、方法签名和静态初始化均不得引用 `api.client`／`net.minecraft.client` 或可选目标类。client-only／可选目标实现应放在隔离类中，仅由对应端侧和目标存在性分支进入；不能只保护方法体、却把目标类留在会提前解析的字段或签名里。仍须实际专服装载与产物审计，不能以一个条件判断代替验证。

## 2. 定义：布局能力不是库存授权

- `ModuleDefinition(id, titleTranslationKey, contexts, instances, variants, defaultVariantId, settings)` 是**非泛型**声明。ID 是稳定namespaced字符串，例如`examplemod:status`；变体ID在类型内稳定，默认ID必须属于声明列表。不要把实例编号、翻页索引或翻译文本用作类型ID。
- `contexts` 使用 `LayoutKind.BACKPACK`／`SHARED_OVERLAY`。`InstancePolicy.SINGLE` 按布局限制一个，隐藏及临时收起的活动实例仍计数；`MULTIPLE` 也受全局有界容量约束。休眠模块记录不创建活动实例，重新激活仍需校验。
- 每个`DisplayVariant(id, titleTranslationKey, footprint)`分别声明`FootprintSpec.Fixed(size)`或`Resizable(minimum, maximum, step, default)`；变体与可调尺寸可以共存，尺寸规则不重复放在模块顶层。单形态声明一个`default`变体即可。尺寸使用`ModuleGridSize`，一格为9 GUI逻辑像素，不是物品槽数；实际调整／切换仍通过本体的视口、占位与保护校验，失败不暗中移动模块。
- 外部显示变体不声明 native slot count、来源或 bank；不要通过内建 `ModuleType` 常量借用库存特权。定义／实例身份、`generation`、设置值和 namespace 都不是服务端权限。

添加页按定义ID的namespace形成tab，固定读取`screen.<namespace>.module_tab`。例如作者在自己的`assets/examplemod/lang/zh_cn.json`中提供`"screen.examplemod.module_tab": "示例模组"`；缺翻译时直接显示`examplemod`，不自动匹配mod显示名，也无需登记另一份namespace元数据。分组身份不取翻译文本，tab／滚动不会进入布局分享。

## 3. 最小纯展示例子：common 与 client 分开

例子只显示标题，左键切换本地淡化效果；不需要命令、真实Slot或库存访问。标题可分享，淡化偏好仅本地保存。没有搜索引擎、文字编辑器或自动生成属性面板的实现。以下两段是完整文件，**本轮声明调整后已重新原样独立编译，尚无游戏内运行证据**；调用两个注册函数仍由作者自己的初始化负责。

### common：`ExampleModules.kt`

```kotlin
package examplemod.integration.latticeui

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.ModuleGridSize

object ExampleModules {
    val CAPTION = StringSetting("caption", "Status", 64, SettingSharing.SHARED_DISPLAY)
    val SUBDUED = BooleanSetting("subdued", false, SettingSharing.LOCAL_DISPLAY)
    val SCHEMA = SettingsSchema(1, listOf(CAPTION, SUBDUED))
    val STATUS = ModuleDefinition(
        id = "examplemod:status",
        titleTranslationKey = "examplemod.module.status",
        contexts = setOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY),
        instances = InstancePolicy.MULTIPLE,
        variants = listOf(DisplayVariant(
            id = "default",
            titleTranslationKey = "examplemod.module.status",
            footprint = FootprintSpec.Resizable(
                minimum = ModuleGridSize(6, 4), maximum = ModuleGridSize(24, 12),
                step = ModuleGridSize(2, 2), default = ModuleGridSize(12, 6),
            ),
        )),
        defaultVariantId = "default",
        settings = SCHEMA,
    )

    fun registerCommon() {
        val result = ModuleRegistries.register(STATUS)
        check(result is ModuleRegistrationResult.Registered) { "Status definition: $result" }
    }
}
```

### client-only：`ExampleClientModules.kt`

```kotlin
package examplemod.integration.latticeui.client

import com.nullsora.latticeui.api.SettingsCommitResult
import com.nullsora.latticeui.api.SettingsFailure
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.layout.LayoutMode
import examplemod.integration.latticeui.ExampleModules
import net.minecraft.client.Minecraft

object ExampleClientModules {
    fun registerClient() {
        val result = ClientModules.register(
            ExampleModules.STATUS.id,
            ClientModuleFactory { context -> StatusDisplay(context) },
        )
        check(result is ClientModuleRegistrationResult.Registered) { "Status factory: $result" }
    }
}

private class StatusDisplay(private val context: ModuleClientContext) : ClientModule {
    private var closed = false
    private var pendingSubdued: Boolean? = null
    private var failure: SettingsFailure? = null

    override fun render(frame: ModuleRenderFrame) {
        if (closed) return
        val saved = frame.state.settings.settings
        val color = if (saved[ExampleModules.SUBDUED]) 0x999999 else 0xFFFFFF
        val font = Minecraft.getInstance().font
        frame.gui.drawString(font, saved[ExampleModules.CAPTION], 2, 2, color, false)
        failure?.let { frame.gui.drawString(font, "Unsaved: $it", 2, 14, 0xFF5555, false) }
    }

    override fun input(event: ModuleInput): ModuleInputReply {
        if (closed || event !is ModuleInput.PointerPressed || event.button != 0) {
            return ModuleInputReply()
        }
        val state = context.snapshot() ?: return ModuleInputReply(consumed = true)
        if (state.mode != LayoutMode.USE) return ModuleInputReply(consumed = true)
        val before = state.settings
        // 失败后的再次点击重试该草稿；不把失败值伪装成 live 设置。
        val desired = pendingSubdued ?: !before.settings[ExampleModules.SUBDUED]
        val result = context.settings.submit(
            expectedRevision = before.revision,
            schemaVersion = ExampleModules.SCHEMA.version,
            values = mapOf(
                ExampleModules.CAPTION.id to before.settings[ExampleModules.CAPTION],
                ExampleModules.SUBDUED.id to desired,
            ),
        )
        when (result) {
            is SettingsCommitResult.Applied, is SettingsCommitResult.Unchanged -> {
                pendingSubdued = null
                failure = null
            }
            is SettingsCommitResult.Rejected -> {
                // 陈旧草稿取消；下次实际点击基于新的 live 值发起新意图。
                pendingSubdued = if (result.error.reason == SettingsFailure.STALE_INSTANCE) null else desired
                failure = result.error.reason
            }
        }
        return ModuleInputReply(consumed = true)
    }

    override fun close() {
        closed = true
        pendingSubdued = null
        failure = null
    }
}
```

作者还需提供翻译资源。显示内容只用传入的局部绘制能力；例子不申请焦点／捕获，也不调用 `context.commands`。这里的 `check` 用于突出必需注册失败；正式可选适配应记录明确错误并停用自身。不要为这个例子向本体增加 `examplemod` 分支。

## 4. 设置：提交完整集合，成功才算已保存

| 状态 | 放在哪里 |
| --- | --- |
| `SHARED_DISPLAY` | 本地持久化，并允许布局分享编码；只声明适合公开的展示值。 |
| `LOCAL_DISPLAY` | 本地展示偏好；不通过分享恢复。不是秘密保险箱，也不是来源授权。 |
| 临时状态 | 每实例对象中的草稿、页码、滚动、caret、焦点、结果引用、等待反馈；不写布局设置，不从旧宿主对象恢复。 |

`SettingsSchema` 支持有界字符串、Boolean、Int、有限 Double 及字符串枚举，分别使用 `StringSetting`、`BooleanSetting`、`IntSetting`、`DecimalSetting`、`EnumSetting`。用定义原来的 typed key 读取不可变 `ModuleSettings`；不要重新造一个同名 key。schema／键／默认值不是客户端可变状态。

`ModuleSettingsPort.submit(expectedRevision, schemaVersion, values)` 接收 `Map<String, *>`，**不是部分 patch**：遗漏字段会取默认值，修改一个字段时也应提交完整集合。未知键、错误 scalar 类型（例如用 Long 代替 Int）、越界值和未知 schema 版本均拒绝，不静默截断。`SettingsCommitResult.Applied`／`Unchanged` 携带 `ModuleSettingsSnapshot(settings, revision)`；`Rejected` 携带 `SettingsError(reason, field)`。

- 使用编辑草稿所依据的 revision；遇到 `STALE_INSTANCE` 结束旧编辑或重新获取有效上下文，不盲目换成新 revision 覆盖别人已提交的值。设置 revision 与几何／内容代次不同，纯设置更新不要求全局几何重算。
- 本体校验、原子保存成功后才发布 live。`SAVE_FAILED`／`READ_ONLY` 时保留旧 live 与原文件；作者保留草稿并提示未保存，不能假报恢复／分享成功，也不能自行提供 persist 回调或写 `config/latticeui`。
- 端口绑定创建它的宿主线程和确切实例生命周期。越线程 `snapshot()` 为 null，`submit()` 返回 `WRONG_THREAD`；导入重建、移除或关闭后旧端口不能继续写。后台结果必须经作者自己的线程调度回到有效客户端宿主再处理，不能在后台更新 UI／文件。
- 当前布局层支持缺定义的有界原始记录本地休眠、不占位／命中，分享忽略它们；已知设置非法的导入原子拒绝。已注册runtime的增量休眠／恢复及分享过滤已有自动化，具体管理反馈与真实目标仍需验收。不要绕过schema或手改JSON“恢复”权限；未知版本拒绝并保护文件，不承诺迁移。

## 5. 实例生命周期、查询与可用性

以下是公共客户端契约及宿主接入约束，不是两宿主已完成真实客户端验收的声明。

- `ClientModuleFactory.create(context: ModuleClientContext): ClientModule` 为一个宿主生命周期中的一个展开实例创建对象；不要把类型 ID 当全局可变实例状态键。`context` 只提供实例／类型 ID、布局种类、`generation`、设置／命令端口及受控能力。`snapshot()` 为 null 时停止使用该上下文；隐藏后恢复也不能复用之前的端口。
- `ClientModule.tick(state: ModuleClientSnapshot)` 执行查询／刷新调度，每实例每客户端 tick 至多查询最后一个有效草稿；`render(frame)` 只读已准备结果，不查询索引、不发命令、不保存。这个例子不需要查询，因此沿用默认空 tick。
- 多实例可共享查询引擎，**不共享可变 query／页码／焦点**。`state.clientTick` 是同一客户端 tick 的共享调度 token，暂停时也应推进；用它去重共享引擎一次性的刷新，再读取各实例结果。它不是世界 gameTime、结果 revision 或权限，也不替代上游实际失效检测。
- 当前变体和局部宽高共同决定内容几何；同尺寸切换也不得沿用旧目标／捕获／tooltip。变体属于本体布局状态，不要在声明设置中另存一份私有显示模式来绕过几何校验。
- `state.variantId`为当前实例值，不是定义默认值；与局部宽高一起派生绘制／输入计划。收到`GEOMETRY_CHANGED`后取消旧目标和局部输入，但无须因此重建整个实例或把未改变的数据当作新查询。
- 数据变化时在宿主线程调用 `context.invalidateContent()`，撤销旧内容的 hover／按压／tooltip 再发布新快照；若返回 false，停止使用旧 context。runtime 引用与查询结果必须检查自身有效代次，不能跨 runtime／宿主保留。
- 工厂第三个参数为 `ClientModuleAvailability`，默认 `ALWAYS_AVAILABLE`；`read(kind)` 返回 `Available`、`Waiting(reason: Component)` 或 `Unavailable(reason: Component)`，`listen(changed: Runnable)` 返回可关闭订阅。`advanceTick(clientTick)` 由本体在非render阶段推进，同一来源每tick一次，全部实例休眠也会推进；在这里观察环境／更新轻量状态，`read`不应查询索引或进行重型探针。变化在客户端线程发布，不反复注册／注销定义。
- `invalidated(reason)` 清除失效的局部输入／派生结果；`close()` 幂等释放每实例订阅和引用。不要在 render 或失效回调里补发旧动作。工厂异常、停用与重建策略仍需真实宿主验证，不能只靠吞异常声称隔离安全。

## 6. 输入、tooltip 与原生页面

- `ModuleInput` 的指针坐标是模块局部 GUI 坐标，右／下边界排除；键盘保留 keyCode／scanCode／修饰键，另有字符输入。`KeyPressed.pointer: ModulePointer?` 是当次当前有效的局部指针，区域外或被覆盖时为null；不要以旧render hover代替它。不要读真实 `Slot.x/y` 猜位置，不自行覆盖全局 Z 或创建第二套 cursor。
- 返回 `ModuleInputReply(consumed, focus, capturePointer)`：焦点请求用 `ModuleFocusRequest`，捕获仅针对当前真实 `PointerPressed` 按钮。宿主拥有最高有效输入归属；未消费模块内空白也不应穿透模块占位到下层控件。不要自行向原 GUI 回放事件。
- `invalidateContent()`也撤销当前事件的输入窗口；同一回调中先同步失效、再返回的焦点／捕获请求不会被采纳。将焦点确认与内容发布的顺序分开，不为恢复焦点而请求本体重新授权旧命令或原生页面动作；普通文本提交可由宿主确认的`FocusChanged(ORDINARY)`处理。
- 文本控件请求 `TEXT` 焦点；有文本焦点时，配方／用途快捷键不得绕过它作用于 hover 内容。`FocusChanged(ORDINARY)` 可触发普通失焦的设置提交；`CANCELLED` 要取消操作，不自动执行旧业务。焦点通知本身不是新用户动作，不能用于发命令或开页面。EDIT 中不执行浏览／库存业务输入，只走本体编辑工具及声明属性编辑。
- resize、模式切换、导入／重置、隐藏／休眠、内容失效、宿主结束时，丢弃旧焦点、按压、捕获与 tooltip；匹配释放由宿主消费，不透传或合成为新点击。
- 新的`PointerPressed`必须替换该按钮的旧局部意图。高层owner可以取消捕获并由宿主消费release，无焦点模块不一定另收到失焦通知；不要将后续无关手势的释放与历史按压拼成操作。分页这类UI控件应校验当前语义和几何，不能仅因普通tick重新物化查询对象就取消，也不能因此放宽旧typed条目的renderer／动作代次检查。
- `ModuleRenderFrame` 中 `gui`、鼠标坐标和 `frame.tooltip(ModuleTooltip { gui -> ... })` 仅借用当前帧。内容绘制使用模块局部坐标；延后tooltip回调则使用**屏幕GUI坐标**，没有模块平移或内容裁剪，位置用 `frame.screenMouseX/Y`。宿主重验owner／内容后只执行一次；不要跨帧缓存frame／graphics／回调。render不得提交设置、发命令或启动查询，命令availability仅读缓存、由tick预热。布局裁剪、层级与异常后GPU状态恢复仍须真实渲染验收，API不是恶意模组沙箱。
- 原生页面通过 `context.openNativePage(open: Runnable): PageOpenResult`，只在有效实际用户输入回调内同步调用。区分 `Opened`、`NotOpened`、`Rejected(reason)`、`Failed`，不得在 render／tick／失效通知中启动或重试。该入口的宿主联动和真实往返尚未验收；不要自行保存旧 Screen／Menu、无限延长资格或伪造新 Menu。返回页面须由本体重新验证真实宿主并建立新生命周期，旧 parent 引用不授予库存权限。

目标GUI需要避让LatticeUI时，客户端可读取`ClientHostGeometry.occupiedAreas(screen)`。返回`HostGuiRect(x, y, width, height)`的不可修改列表，全部是GUI缩放后的屏幕绝对Double坐标，已按viewport裁剪。只对当前Screen、既有live host及owner thread有效；旧／关闭／替换／跨线程查询为空。数据来自已发布的可见模块外沿、管理／就地面板与确定性弹层，不含隐藏／休眠记录、tooltip或cursor。读取不触发布局求解、提供者probe、命令、注册冻结或文件访问；不要把纯几何或缓存寿命当作库存资格。需要整数外包的Adapter应向外取整，不能丢失小数边缘，也不能反向移动玩家保存布局。

## 7. 需要改变游戏状态时：语义命令，不是任意 RPC

纯显示、查询、翻页与 tooltip 不需要服务端 handler。需要操作真实目标时，使用 `api.commands` 当前入口：

- 声明真实的 `CommandDefinition<P : Any, R : Any>(id, moduleType, schemaVersion, parameters, reply, hosts)`；这里的参数／回执泛型是命令 API 本身，模块定义／工厂／设置不使用草案中的泛型 `S`。`moduleType` 对应你的 namespaced 定义，hosts 必须受其上下文限制。
- 使用 `CommandCodecs.boolean`、`int(minimum, maximum)`、`long(minimum, maximum)`、`text(maximumUtf8Bytes)`、`pair`、`list(element, maximumCount)` 组合有界载荷，必要时用 `.map(decode, encode)` 映射作者自己的不可变值。单 codec 上限目前为 16 KiB，列表上限 256；`CommandCodec` 构造是 internal，不开放任意 NBT／无界 packet decoder。字节合法不等于语义获准。
- 在服务端初始化调用 `ServerCommands.register(definition, handler: ServerCommandHandler<P, R>)`。`execute(context, parameters)` 通过 `ServerCommandContext.sender / menu / host` 重新查找**当前真实目标**，校验发送者权限、语义地址、预期目标 revision 和允许状态，修改前拒绝无权／缺失／陈旧目标。不要信任客户端传来的玩家身份或布局 instanceId 作为权限。

作者必须实现自己的目标规则；这里没有对应游戏领域实现，以下只是**伪代码，不是新增 API 或可运行 handler**：

```text
execute(context, parameters):
    从 context.sender 和当前真实环境重新解析作者的目标
    若目标不存在／发送者无权／目标 revision 不符，返回相应 Rejected
    核对参数语义，调用目标模组的合法操作机制设置期望状态
    根据真实结果返回 Completed(作者声明的回执)，不靠乐观按钮颜色报成功
```

客户端仅通过当前 `ModuleClientContext.commands: HostCommandPort` 的 `availability(command)` 与 `submit(command, parameters, result)` 使用能力，不根据“模组已安装”推断已协商可调用。`CommandSubmission.LocalRejected` 是本地拒绝；`Queued(requestId)` **仅表示入队**，最终回调才是 `CommandFinal.Completed(reply)` 或 `Rejected(reason, mayHaveApplied)`。需要刷新或可能已产生副作用时，不自动重试。

宿主关闭后旧回调不应投影到新实例，**不代表已经发出的动作被撤销**；真实权威状态仍按实际执行结果同步。命令结果、等待反馈与 requestId 不写入布局。作者不手工构造 wire、FIFO、epoch、sequence、cursor 或库存同步，不另建会超车的库存命令队列；这些由本体协调。已有协议定点测试不替代公开上下文、真实目标和客户端生命周期验收。

## 8. 尚未开放与最终校正

- Issue 21 的真实库存槽组、材料源／来源访问及填充契约尚未交付。显示定义、设置或语义命令不允许绕过它，不能访问本体内部 bank、复制库存算法、替换原 Menu／Slot、另造 cursor 或擅自供料。
- 两宿主的工厂生命周期、availability→休眠、共享clientTick、输入／绘制包围与原生页面生命周期已有候选接线及自动化。已修复原始pointer修饰键与resize取消，包括无焦点捕获者的失效通知；GPU恢复、真实第三方绘制／输入、页面网络往返与命令端到端仍需验收。
- 此例不替代JEI独立查询、typed显示／输入和Curios真实目标／命令门槛；也不表示本体20或库存21完成。真实GUI、缩放、改键及双客户端由用户走查，文档示例仅独立编译、未在游戏内运行。

上一候选独立编译证据：`D:\Temp\latticeui-issue20-author-example\compile-final.log`，退出0，针对当时原样示例与本体jar `f0c2930b813be66594572779d9889ac762424e966572b21ca1bfa27c0053a275`。编译器仅使用发行jar及平台依赖jar，不读取本体源码／class目录、不设置friend paths；旧完整验证见[记录](verification/issue-20-extension-display-actions.md)。该次成功不替代本轮依新jar的重新编译，新结果如下。

本轮已重新编译：`D:\Temp\latticeui-issue20-author-example\compile-ui-polish.log`退出0，`AUTHOR_EXAMPLE_COMPILED_NON_FRIEND`确认两段源与当前指南逐字一致；输入本体jar SHA-256为`9819c0daa9ee9ffef6bc605c33d3a4a0d71890b3ce1df0f4d1ca2f9906085138`，`probe-inputs-used.txt`记录仅jar classpath及`friendPaths=NONE`。这不证明示例已在游戏内运行。

2026-10-28修复候选完整验证后又执行同一独立编译，`compile-ui-polish-post-review.log`退出0，实际本体jar hash仍为上述值；本体生产声明及两段示例未变，未借附属test-only内部host适配器作为SDK依赖。

历史保留：首个`compile-green.log`针对当时jar `35e1aec5def20bb938d33a5f9a3b872eb51e4c8909dd2409d7778cd692ab5d26`成功，之后候选及第一轮修复亦重跑；前两次探针自身Groovy插值错误日志保留，不算API失败或通过。修复的是独立临时探针，未为例子放宽internal。

设计背景及更完整的约束见[显示／命令 Interface 草案](extension-display-jei-interface-design.md)；其中泛型 `S` 片段是历史示意，当前方法签名以本文链接的公共源码为准。

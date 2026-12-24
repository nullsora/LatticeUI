package com.nullsora.latticeui.client.extensions
import com.nullsora.latticeui.client.extensions.settings.settingsPort
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.host.openTitleProperties
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.client.session.NativePageLifecycle
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.api.DisplayVariant
import com.nullsora.latticeui.api.FootprintSpec
import com.nullsora.latticeui.api.InstancePolicy
import com.nullsora.latticeui.api.ModuleDefinition
import com.nullsora.latticeui.api.ModuleRegistrationResult
import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.api.SettingSharing
import com.nullsora.latticeui.api.SettingsSchema
import com.nullsora.latticeui.api.StringSetting
import com.nullsora.latticeui.api.SettingsCommitResult
import com.nullsora.latticeui.api.SettingsError
import com.nullsora.latticeui.api.SettingsFailure
import com.nullsora.latticeui.api.client.ModuleClientContext
import com.nullsora.latticeui.api.client.ModuleFocus
import com.nullsora.latticeui.api.client.ModuleFocusRequest
import com.nullsora.latticeui.api.client.ModulePointer
import com.nullsora.latticeui.api.client.ClientModule
import com.nullsora.latticeui.api.client.ClientModuleFactory
import com.nullsora.latticeui.api.client.ClientModuleRegistrationResult
import com.nullsora.latticeui.api.client.ClientModuleRegistry
import com.nullsora.latticeui.api.client.ModuleClientSnapshot
import com.nullsora.latticeui.api.client.ModuleInput
import com.nullsora.latticeui.api.client.ModuleInputReply
import com.nullsora.latticeui.api.client.ModuleMinimizedState
import com.nullsora.latticeui.api.client.ModuleRenderFrame
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryAxis
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryHoverArea
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryHoverPart
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryStatus
import com.nullsora.latticeui.api.client.inventory.ModuleSlotAppearance
import com.nullsora.latticeui.api.client.inventory.ModuleSlotControl
import com.nullsora.latticeui.api.client.inventory.ModuleSlotPlacement
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlots
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupStock
import com.nullsora.latticeui.shared.actions.DynamicSlotStock
import com.nullsora.latticeui.api.commands.CommandAvailability
import com.nullsora.latticeui.api.commands.CommandDefinition
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.CommandRejection
import com.nullsora.latticeui.api.client.commands.CommandSubmission
import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.api.commands.CommandCodecs
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.SharedConstants
import net.minecraft.network.chat.Component
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.ItemStack
import net.neoforged.fml.loading.LoadingModList
import com.nullsora.latticeui.client.rendering.ModuleHoverFrame
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.client.rendering.WindowComposition
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.api.ModuleGridSize
import com.nullsora.latticeui.layout.UiRect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Files

/** Agreed seam: real layout editing/storage and the production runtime, not a woven Screen. */
class ClientModuleRuntimeRoutingTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `composed instances keep one tooltip per frame and only the exposed instance receives input`() {
        val ticks = mutableListOf<String>()
        val draws = mutableListOf<Pair<String, Boolean>>()
        val widgetHovers = mutableListOf<String>()
        val events = mutableListOf<Pair<String, ModuleInput>>()
        var hints = 0
        val target = object : ModuleRenderTarget {
            override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) { draw { error("no GPU") } }
            override fun tooltip(draw: (() -> GuiGraphics) -> Unit) { hints++ }
        }
        openInputRuntime { context ->
            object : ClientModule {
                override fun tick(state: ModuleClientSnapshot) { ticks += context.instanceId }
                override fun render(frame: ModuleRenderFrame) {
                    draws += context.instanceId to frame.hovered
                    if (frame.mouseX >= 0 && frame.mouseX < frame.state.width &&
                        frame.mouseY >= 0 && frame.mouseY < frame.state.height) widgetHovers += context.instanceId
                    frame.tooltip { error("headless target") }
                }
                override fun input(event: ModuleInput): ModuleInputReply {
                    events += context.instanceId to event
                    return if (event is ModuleInput.PointerPressed)
                        ModuleInputReply(focus = ModuleFocusRequest.KEYBOARD, capturePointer = true)
                    else ModuleInputReply()
                }
            }
        }.use { (runtime, session, back) ->
            val first = requireNotNull(session.visibleModuleView(back))
            val bounds = requireNotNull(first.displayBounds)
            val x = bounds.left + 2
            val y = requireNotNull(first.contentBounds).top + 2
            session.setMode(LayoutMode.EDIT)
            val front = requireNotNull(session.addModule(first.type)).instanceId
            assertTrue(session.beginEditPreview(front))
            assertTrue(session.commitEditPreview(bounds.left + 9, bounds.top))
            session.setMode(LayoutMode.USE)
            ClientModuleDispatcher.tick(listOf(runtime))
            fun compose(mouseX: Double) {
                runtime.beginFrame()
                draws.clear()
                widgetHovers.clear()
                WindowComposition.compose(session.visibleModuleViews, {}) { view ->
                    runtime.render(target, mouseX, y, 0f, onlyWindow = view.instanceId)
                }
            }
            compose(x)
            assertEquals(listOf(back to true, front to false), draws)
            runtime.renderTooltips()
            runtime.renderTooltips()
            assertEquals(1, hints, "a later window must neither reset nor duplicate the first window's hint")
            compose(x + 9)
            assertEquals(listOf(back to false, front to true), draws)
            assertEquals(listOf(front), widgetHovers)
            assertTrue(session.activateWindow(back))
            runtime.renderTooltips()
            assertEquals(1, hints, "the queued owner was covered before the tooltip stage")
            assertTrue(session.activateWindow(front))

            assertTrue(runtime.mousePressed(x, y, 0))
            assertTrue(runtime.mouseReleased(x, y, 0))
            events.clear()
            assertTrue(runtime.keyPressed(82, 19, 0, x + 9, y))
            assertEquals(front to ModuleInput.KeyPressed(82, 19, 0, ModulePointer(2.0, 2.0)), events.single())
            assertTrue(runtime.keyReleased(82, 19, 0))
            assertTrue(runtime.mouseScrolled(x + 9, y, 0.0, -1.0))
            assertEquals(front to ModuleInput.Scrolled(2.0, 2.0, 0.0, -1.0, 0), events.last())
            assertTrue(runtime.mousePressed(x, y, 0))
            assertTrue(runtime.mouseReleased(x + 9, y, 0))
            assertFalse(events.any { it.second is ModuleInput.PointerReleased }, "no click through the front window")
            assertTrue(runtime.mousePressed(x + 9, y, 0))
            assertTrue(runtime.mouseReleased(x + 9, y, 0))
            assertEquals(listOf(back, front), events.filter { it.second is ModuleInput.PointerPressed }.map { it.first })

            session.setMode(LayoutMode.EDIT)
            assertTrue(session.beginEditPreview(front))
            assertTrue(session.commitEditPreview(bounds.left, bounds.top))
            session.setMode(LayoutMode.USE)
            ClientModuleDispatcher.tick(listOf(runtime))
            compose(x)
            assertEquals(listOf(back to false, front to true), draws)
            assertEquals(listOf(back, front, back, front), ticks, "full coverage must not suspend either instance")
        }
    }

    @Test
    fun `temporary edit keeps the content and real slot display but cancels input authority`() {
        val inventory = InventoryHostFixture()
        var temporary = false
        lateinit var context: ModuleClientContext
        val events = mutableListOf<ModuleInput>()
        val renders = mutableListOf<ModuleClientSnapshot>()
        openInputRuntime(inventoryHost = inventory, keepContentInEdit = { temporary }) {
            context = it
            object : ClientModule {
                override fun render(frame: ModuleRenderFrame) { renders += frame.state; assertFalse(frame.hovered) }
                override fun input(event: ModuleInput): ModuleInputReply {
                    events += event
                    return ModuleInputReply(capturePointer = event is ModuleInput.PointerPressed)
                }
            }
        }.use { (runtime, session, id) ->
            ClientModuleDispatcher.tick(listOf(runtime))
            val view = session.visibleModuleViews.single { it.instanceId == id }
            val bounds = requireNotNull(view.contentBounds)
            assertEquals(requireNotNull(view.displayBounds).top + 9.0, bounds.top)
            val stock = DynamicSlotStock("ring/0", ItemStack.EMPTY, 1, true, true, false, 0)
            inventory.offer(DynamicSlotGroupStock(context.typeId, 1, listOf(stock)))
            runtime.inventoryChanged()
            assertTrue(requireNotNull(context.inventory).place(1, listOf(ModuleSlotPlacement(stock.key, 1, 1))))
            val slot = requireNotNull(runtime.inventorySlotAt(bounds.left + 2, bounds.top + 2))
            val x = bounds.left + 22
            val y = bounds.top + 3
            assertTrue(runtime.mousePressed(x, y, 0))
            assertEquals(listOf(ModuleInput.PointerPressed(22.0, 3.0, 0, 0)), events)
            temporary = true
            session.setMode(LayoutMode.EDIT)
            val target = object : ModuleRenderTarget {
                override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) {
                    assertEquals(view.contentBounds, bounds)
                    draw { error("no GPU") }
                }
                override fun tooltip(draw: (() -> GuiGraphics) -> Unit) = error("EDIT cannot draw provider hover tooltips")
            }
            runtime.render(target, x, y, 0f)
            assertEquals(LayoutMode.EDIT, renders.single().mode)
            assertTrue(renders.single().contentVisible)
            assertEquals(listOf(slot), runtime.inventorySlots(), "the native display adapter can still draw the base stock")
            assertNull(runtime.inventorySlotAt(bounds.left + 2, bounds.top + 2))
            assertTrue(runtime.inventoryCollectionScope().isEmpty())
            assertFalse(runtime.mouseScrolled(x, y, 0.0, 1.0))
            assertTrue(runtime.mouseReleased(x, y, 0))
            assertEquals(1, events.size, "the retired provider gesture never receives a release")
            temporary = false
            runtime.render(target, x, y, 0f)
            assertFalse(renders.last().contentVisible, "protection EDIT retains the placeholder")
        }
    }

    @TestFactory
    fun `both layouts keep native slot hits and control releases bound to the current structure`(): List<DynamicTest> =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val host = InventoryHostFixture()
            var releaseCount = 0
            var pointer: ModuleInventoryHoverHost? = null
            lateinit var context: ModuleClientContext
            openInputRuntime(inventoryHost = host, kind = kind, cursorHeld = { true }, hoverHost = { pointer }) { created ->
                context = created
                object : ClientModule {
                    override fun render(frame: ModuleRenderFrame) {}
                    override fun input(event: ModuleInput): ModuleInputReply {
                        if (event is ModuleInput.PointerReleased) releaseCount++
                        return ModuleInputReply(capturePointer = true)
                    }
                }
            }.use { (runtime, session, first) ->
                session.resize(801, 601)
                ClientModuleDispatcher.tick(listOf(runtime))
                val port = requireNotNull(context.inventory)
                val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == first }.contentBounds)
                val stock = DynamicSlotStock("ring/0", ItemStack.EMPTY, 1, true, true, false, 0)
                val inactive = stock.copy(key = "ring/1", active = false, mayPickup = false, cellGroup = 1)
                fun offer(generation: Long) {
                    host.offer(DynamicSlotGroupStock(context.typeId, generation, listOf(stock, inactive)))
                    runtime.inventoryChanged()
                }
                val placements = listOf(ModuleSlotPlacement(stock.key, 2, 2), ModuleSlotPlacement(inactive.key, 20, 20))
                assertEquals(ModuleInventoryStatus.WAITING, port.status)
                offer(12)
                assertEquals(ModuleInventoryStatus.READY, port.status)
                assertFalse(port.place(12, listOf(ModuleSlotPlacement(stock.key, 21, 1))), "16px cell must fit the 36px footprint")
                assertTrue(port.place(12, placements))
                val slotX = bounds.left + 2
                val slotY = bounds.top + 3
                val earlier = requireNotNull(runtime.inventorySlotAt(slotX, slotY))
                assertNull(runtime.inventorySlotAt(slotX - 0.25, slotY), "native targets are clipped at the fractional cell edge")
                val center = ModuleInventoryHoverHost(UiRect(0.0, 0.0, 801.0, 601.0), emptyList(),
                    slotX + 8, slotY + 7, gesture = false)
                pointer = center
                assertEquals(stock.key, port.hoveredSlotKey())
                pointer = center.copy(mouseX = slotX - 0.25)
                assertNull(port.hoveredSlotKey(), "the decorative rim does not activate a real slot")
                pointer = null
                assertNull(port.hoveredSlotKey(), "an overlay suppressing the host pointer clears the marker")
                assertEquals(listOf(stock.key), runtime.inventoryCollectionScope().single().keys,
                    "inactive display cells cannot invalidate an otherwise legal double-collect")
                assertFalse(runtime.mousePressed(slotX, slotY, 0), "real cells yield the event to the native inventory")
                val controlX = bounds.left + 25
                assertTrue(runtime.mousePressed(controlX, slotY, 0), "page controls own presses even with the native cursor stocked")
                offer(13)
                assertFalse(earlier.isActive)
                assertFalse(port.place(12, listOf(ModuleSlotPlacement(stock.key, 2, 2))))
                assertNull(runtime.inventorySlotAt(slotX, slotY))
                assertTrue(runtime.mouseReleased(controlX, slotY, 0), "the retired control still consumes its own release")
                assertEquals(0, releaseCount)
                assertTrue(port.place(13, placements))
                assertEquals(13L, runtime.inventorySlotAt(slotX, slotY)?.target?.generation)
                session.setMode(LayoutMode.EDIT)
                assertTrue(session.minimizeModule(first))
                assertNull(port.snapshot())
                assertNull(runtime.inventorySlotAt(slotX, slotY))
            }
        } }

    @Test
    fun `temporarily resized geometry cannot free a collection allowance that would revive above the wire limit`() {
        val host = InventoryHostFixture()
        val kind = LayoutKind.BACKPACK
        val ids = listOf("examplemod:inventory_a", "examplemod:inventory_b")
        val fixedSize = ModuleGridSize(18, 18)
        val footprint = FootprintSpec.Resizable(ModuleGridSize(17, 18), fixedSize, ModuleGridSize(1, 1), fixedSize)
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        ids.forEach { id ->
            builder.register(ModuleDefinition(id, id, setOf(kind), InstancePolicy.SINGLE,
                listOf(DisplayVariant("stock", id, footprint))))
        }
        val registry = builder.freeze()
        val clients = ClientModuleRegistry.Builder(registry)
        val ports = mutableMapOf<String, com.nullsora.latticeui.api.client.inventory.ModuleInventoryPort>()
        ids.forEach { id ->
            clients.register(id, ClientModuleFactory { context ->
                ports[id] = requireNotNull(context.inventory)
                object : ClientModule { override fun render(frame: ModuleRenderFrame) {} }
            }, inventory = true)
        }
        val session = LayoutSession(kind, availableTypes = registry.types)
        try {
            session.resize(1201, 901)
            session.setMode(LayoutMode.EDIT)
            val first = requireNotNull(session.addModule(requireNotNull(registry.find(ids[0])))).instanceId
            checkNotNull(session.addModule(requireNotNull(registry.find(ids[1]))))
            session.setMode(LayoutMode.USE)
            ClientModuleRuntime(session, kind, clients.freeze(), { null }, { _, _ -> error("no commands") },
                { true }, { _, _ -> UiSurface.MODULE }, inventoryHost = host).use { runtime ->
                ClientModuleDispatcher.tick(listOf(runtime))
                fun offer(id: String, count: Int): List<ModuleSlotPlacement> {
                    val stock = List(count) { i -> DynamicSlotStock("$i", ItemStack.EMPTY, 1, true, true, false, 0, cellGroup = i) }
                    host.offer(DynamicSlotGroupStock(id, 21, stock))
                    return stock.mapIndexed { i, slot -> ModuleSlotPlacement(slot.key, (i % 10) * 16, (i / 10) * 16) }
                }
                val a = offer(ids[0], 80)
                val b = offer(ids[1], 49)
                assertTrue(ports.getValue(ids[0]).place(21, a))
                fun resizeFirst(width: Int) {
                    session.setMode(LayoutMode.EDIT)
                    assertTrue(session.resizeModule(first, width, 162))
                    session.setMode(LayoutMode.USE)
                }
                resizeFirst(153)
                assertTrue(runtime.inventoryCollectionScope().isEmpty())
                assertFalse(ports.getValue(ids[1]).place(21, b), "the temporarily invalid placement still reserves its allowance")
                resizeFirst(162)
                assertTrue(ports.getValue(ids[1]).place(21, b.take(48)))
                assertEquals(128, runtime.inventoryCollectionScope().sumOf { it.keys.size })
            }
        } finally { session.close() }
    }

    private class InventoryHostFixture : ClientModuleInventoryHost {
        init {
            if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }
        private val mirror = ClientDynamicSlots(1100)
        private val stock = linkedMapOf<String, DynamicSlotGroupStock>()
        private var owners = emptyMap<String, Any>()
        fun offer(group: DynamicSlotGroupStock) {
            stock[group.moduleType] = group
            mirror.apply(stock.values.toList(), ItemStack.EMPTY)
        }
        fun withdraw(type: String) {
            stock.remove(type)
            mirror.apply(stock.values.toList(), ItemStack.EMPTY)
        }
        override fun synchronize(expanded: Map<String, Any>) { owners = expanded }
        override fun group(type: String, owner: Any) = mirror.group(type)?.takeIf { owners[type] === owner }
        override fun status(type: String, owner: Any) = if (group(type, owner) != null)
            ModuleInventoryStatus.READY else ModuleInventoryStatus.WAITING
        override fun geometryChanged() {}
    }

    @TestFactory
    fun `a raised inventory belongs to its window for painting and hits but never clips collection`(): List<DynamicTest> =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val inventory = InventoryHostFixture()
            val back = "examplemod:strip"
            val front = "examplemod:stock"
            val registry = ModuleRegistry.Builder(includeBuiltIns = false).apply {
                for (id in listOf(back, front)) {
                    val size = ModuleGridSize(4, if (id == back) 2 else 4)
                    register(ModuleDefinition(id, id, setOf(kind), InstancePolicy.SINGLE,
                        listOf(DisplayVariant("stock", id, FootprintSpec.Fixed(size))),
                        supportsHoverTitle = true, defaultTitleDisplay = ModuleTitleDisplay.ON_HOVER))
                }
            }.freeze()
            val contexts = mutableMapOf<String, ModuleClientContext>()
            val paint = mutableListOf<String>()
            val clients = ClientModuleRegistry.Builder(registry).apply {
                for (id in listOf(back, front)) register(id, ClientModuleFactory { context ->
                    contexts[id] = context
                    object : ClientModule {
                        override fun render(frame: ModuleRenderFrame) { paint += id }
                    }
                }, inventory = true)
            }.freeze()
            val session = LayoutSession(kind, registry)
            try {
                session.resize(801, 601)
                session.setMode(LayoutMode.EDIT)
                val strip = requireNotNull(session.addModule(requireNotNull(registry.find(back))))
                val bounds = requireNotNull(strip.contentBounds)
                val top = requireNotNull(session.addModule(requireNotNull(registry.find(front))))
                assertTrue(session.beginEditPreview(top.instanceId))
                assertTrue(session.commitEditPreview(bounds.left + 9, bounds.top))
                session.setMode(LayoutMode.USE)
                val x = bounds.left + 11
                val y = bounds.top + 2
                var host = ModuleInventoryHoverHost(UiRect(0.0, 0.0, 801.0, 601.0), emptyList(), x, y, false)
                lateinit var runtime: ClientModuleRuntime
                val content = ClientModuleHostContent(session, kind, registry, clients, null, { _, _ -> error("no commands") },
                    { true }, { true }, { true }, { false }, { px, py ->
                        if (runtime.hoverSurface()?.bounds?.contains(px, py) == true &&
                            WindowComposition.exposed(session.visibleModuleViews, strip.instanceId, px, py)) UiSurface.MODULE_HOVER
                        else session.windowAt(px, py)?.let { UiSurface.MODULE }
                    }, pointerModifiers = { 0 }, inventoryHost = inventory, hoverHost = { host })
                content.use {
                    runtime = content.runtime
                    ClientModuleDispatcher.tick(listOf(runtime))
                    val stock = DynamicSlotStock("cell", ItemStack.EMPTY, 1, true, true, false, 0)
                    inventory.offer(DynamicSlotGroupStock(back, 4, listOf(stock, stock.copy(key = "extra", cellGroup = 1))))
                    inventory.offer(DynamicSlotGroupStock(front, 5, listOf(stock)))
                    runtime.inventoryChanged()
                    val a = requireNotNull(contexts.getValue(back).inventory)
                    val b = requireNotNull(contexts.getValue(front).inventory)
                    fun cell(id: String) = ModuleSlotPlacement("cell", 1, 1,
                        control = ModuleSlotControl(null, -1, Component.literal(id)))
                    assertTrue(a.place(4, listOf(cell(back))))
                    assertTrue(b.place(5, listOf(cell(front))))
                    val target = object : ModuleRenderTarget {
                        override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) { draw { error("no GPU") } }
                        override fun inventoryHover(bounds: UiRect, anchor: UiRect, surface: UiSurface,
                                                    draw: (() -> GuiGraphics) -> Unit) { draw { error("no GPU") } }
                        override fun inventorySlotControl(graphics: () -> GuiGraphics, x: Int, y: Int, control: ModuleSlotControl) {
                            paint += "control:${control.tooltip.string}"
                        }
                        override fun tooltip(draw: (() -> GuiGraphics) -> Unit) = Unit
                    }
                    fun compose() {
                        runtime.beginFrame()
                        paint.clear()
                        WindowComposition.compose(session.visibleModuleViews, {}) { window ->
                            val id = window.instanceId
                            content.render(target, host.mouseX, host.mouseY, 0f, onlyWindow = id)
                            runtime.renderBaseSlotControls(target, host.mouseX, host.mouseY, onlyWindow = id)
                            if (runtime.raisedModule() == id) {
                                runtime.renderInventoryHover(target, ModuleInventoryHoverPart.BACKGROUND, host.mouseX, host.mouseY, 0f)
                                runtime.renderInventoryHover(target, ModuleInventoryHoverPart.CONTROLS, host.mouseX, host.mouseY, 0f)
                            }
                        }
                    }
                    compose()
                    val expected = listOf(back, "control:$back", front, "control:$front")
                    assertEquals(expected, paint)
                    assertEquals(front, runtime.inventorySlotAt(x, y)?.target?.moduleType)
                    assertEquals(back, runtime.inventorySlotAt(x - 9, y)?.target?.moduleType)
                    assertFalse(runtime.isSlotControlAt(x, y), "the covered control cannot steal the front slot")
                    assertNull(a.hoveredSlotKey())
                    assertEquals("cell", b.hoveredSlotKey())
                    assertNull(a.hoverArea(ModuleInventoryAxis.HORIZONTAL, 1, false))
                    host = host.copy(mouseX = x - 9)
                    val pane = requireNotNull(a.hoverArea(ModuleInventoryAxis.HORIZONTAL, 1, false))
                    assertTrue(pane.forward)
                    assertTrue(a.place(4, listOf(cell(back), ModuleSlotPlacement("extra", 1, 19)), pane))
                    compose()
                    assertEquals(expected, paint, "raised strip and controls draw only once, before the front content")
                    assertEquals("extra", runtime.hoverSlotAt(x - 9, y + 18)?.target?.key)
                    assertNull(runtime.inventorySlotAt(x, y + 18), "front blank space hides the overflow")
                    assertFalse(runtime.hoverOwnsPointer(x, y + 18))
                    assertEquals(front, runtime.inventorySlotAt(x, y)?.target?.moduleType)
                    host = host.copy(mouseX = x, mouseY = y + 18)
                    assertNull(a.hoverArea(ModuleInventoryAxis.HORIZONTAL, 1, false), "a covered overflow cannot hold itself open")
                    assertEquals(3, runtime.inventoryCollectionScope().sumOf { it.keys.size })
                    assertTrue(session.activateWindow(strip.instanceId))
                    assertEquals("extra", a.hoveredSlotKey())
                    assertTrue(runtime.isSlotControlAt(x, y))
                    assertNull(b.hoveredSlotKey())
                    assertEquals(3, runtime.inventoryCollectionScope().sumOf { it.keys.size })
                    compose()
                    assertEquals(listOf(front, "control:$front", back, "control:$back"), paint)
                }
            } finally { session.close() }
        } }

    @Test
    fun `slot controls own only a matched empty-handed left press on the current cell`() {
        val host = InventoryHostFixture()
        val activations = mutableListOf<ModuleInput.SlotControlActivated>()
        var held = false
        var stockSurface = ModuleInventoryHoverHost(UiRect(0.0, 0.0, 800.0, 600.0), emptyList(), 0.0, 0.0, false)
        var nativeStockVisible = true
        lateinit var context: ModuleClientContext
        openInputRuntime(inventoryHost = host, cursorHeld = { held },
            hoverHost = { stockSurface.takeIf { nativeStockVisible } }) { created ->
            context = created
            object : ClientModule {
                override fun render(frame: ModuleRenderFrame) {}
                override fun input(event: ModuleInput): ModuleInputReply {
                    if (event is ModuleInput.SlotControlActivated) activations += event
                    return ModuleInputReply()
                }
            }
        }.use { (runtime, session, first) ->
            ClientModuleDispatcher.tick(listOf(runtime))
            val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == first }.contentBounds)
            val port = requireNotNull(context.inventory)
            val stock = DynamicSlotStock("ring/0", ItemStack.EMPTY, 1, true, true, false, 0)
            val decoration = ModuleSlotControl(null, -1, Component.literal("Toggle"))
            val placements = listOf(ModuleSlotPlacement(stock.key, 1, 1, control = decoration),
                ModuleSlotPlacement("ring/1", 19, 1, control = decoration))
            fun publish(generation: Long) {
                host.offer(DynamicSlotGroupStock(context.typeId, generation, listOf(stock, stock.copy(key = "ring/1", cellGroup = 1))))
                runtime.inventoryChanged()
                assertTrue(port.place(generation, placements))
            }
            publish(6)
            val x = bounds.left + 11
            val y = bounds.top + 1
            assertTrue(runtime.isSlotControlAt(x, y))
            assertFalse(runtime.isSlotControlAt(x - 0.25, y))
            assertFalse(runtime.isSlotControlAt(x + 6, y))
            assertFalse(runtime.mousePressed(x, y, 1), "right click still goes to native stock")
            assertFalse(runtime.keyPressed(49, 0, 0, x, y), "number keys still target the real slot")
            held = true
            assertFalse(runtime.mousePressed(x, y, 0), "stock carried by the cursor still goes to the real slot")
            held = false
            stockSurface = stockSurface.copy(gesture = true)
            assertFalse(runtime.isSlotControlAt(x, y), "a native gesture retains the entire slot")
            stockSurface = stockSurface.copy(gesture = false)
            nativeStockVisible = false
            assertFalse(runtime.isSlotControlAt(x, y), "a modal or skipped native render withdraws slot controls")
            nativeStockVisible = true

            assertTrue(runtime.mousePressed(x, y, 0))
            assertTrue(runtime.mouseReleased(x + 18, y, 0), "a release on the adjacent dot goes nowhere")
            assertTrue(runtime.mousePressed(x, y, 0))
            runtime.mouseScrolled(x, y, 0.0, -1.0)
            assertTrue(runtime.mouseReleased(x, y, 0), "a scroll retires the left release")
            assertTrue(runtime.mousePressed(x, y, 0))
            runtime.retireSlotControlForScroll(0.0, 1.0)
            assertTrue(runtime.mouseReleased(x, y, 0), "a wheel consumed before module dispatch also retires the release")
            assertTrue(runtime.mousePressed(x, y, 0))
            publish(7)
            assertTrue(runtime.mouseReleased(x, y, 0), "the same key in a new generation does not revive a press")
            assertTrue(runtime.mousePressed(x, y, 0))
            assertTrue(port.place(7, listOf(placements[0].copy(control = null), placements[1])))
            assertFalse(runtime.isSlotControlAt(x, y))
            assertEquals(stock.key, runtime.inventorySlotAt(x, y)?.target?.key, "removing a control leaves the real slot")
            assertTrue(port.place(7, placements))
            assertTrue(runtime.mouseReleased(x, y, 0), "restoring a removed control cannot revive its press")
            assertTrue(activations.isEmpty())
            assertTrue(runtime.mousePressed(x, y, 0))
            runtime.retireSlotControlForScroll(0.0, 0.0)
            assertTrue(runtime.mouseReleased(x, y, 0))
            assertEquals(listOf(ModuleInput.SlotControlActivated(7, stock.key)), activations)
        }
    }

    @TestFactory
    fun `hover slots use one effective surface and survive a scroll-window refresh without keeping stale hits`(): List<DynamicTest> =
        LayoutKind.entries.flatMap { kind -> ModuleInventoryAxis.entries.map { axis ->
            DynamicTest.dynamicTest("$kind $axis") {
                val horizontal = axis == ModuleInventoryAxis.HORIZONTAL
                val id = "examplemod:inventory_strip"
                val size = if (horizontal) ModuleGridSize(4, 2) else ModuleGridSize(2, 4)
                val definitions = ModuleRegistry.Builder(includeBuiltIns = false)
                definitions.register(ModuleDefinition(id, id, setOf(kind), InstancePolicy.SINGLE,
                    listOf(DisplayVariant("strip", id, FootprintSpec.Fixed(size))),
                    supportsHoverTitle = true, defaultTitleDisplay = ModuleTitleDisplay.ON_HOVER))
                val registry = definitions.freeze()
                val clients = ClientModuleRegistry.Builder(registry)
                lateinit var context: ModuleClientContext
                val presses = mutableListOf<ModuleInput.PointerPressed>()
                val paint = mutableListOf<String>()
                clients.register(id, ClientModuleFactory {
                    context = it
                    object : ClientModule {
                        override fun render(frame: ModuleRenderFrame) { paint += "strip" }
                        override fun renderInventoryHover(frame: ModuleRenderFrame, area: ModuleInventoryHoverArea,
                                                          part: ModuleInventoryHoverPart) {
                            paint += part.name
                        }
                        override fun input(event: ModuleInput): ModuleInputReply {
                            if (event is ModuleInput.PointerPressed) presses += event
                            return ModuleInputReply()
                        }
                    }
                }, inventory = true)
                val session = LayoutSession(kind, availableTypes = registry.types)
                try {
                    session.resize(801, 601)
                    session.setMode(LayoutMode.EDIT)
                    val module = requireNotNull(session.addModule(requireNotNull(registry.find(id))))
                    session.setMode(LayoutMode.USE)
                    val strip = requireNotNull(session.visibleModuleViews.single { it.instanceId == module.instanceId }.contentBounds)
                    val obstacle = if (horizontal) strip.translated(0.0, 18.0) else strip.translated(18.0, 0.0)
                    var hoverHost = ModuleInventoryHoverHost(UiRect(0.0, 0.0, 801.0, 601.0), listOf(obstacle),
                        strip.left + 2, strip.top + 2, gesture = false)
                    val underlay = if (horizontal) strip.translated(0.0, -18.0) else strip.translated(-18.0, 0.0)
                    var managementVisible = false
                    var title: UiRect? = null
                    var titleOwner = module.instanceId
                    hoverHost = hoverHost.copy(titleBounds = { id -> title.takeIf { id == titleOwner } })
                    val inventoryHost = InventoryHostFixture()
                    val initial = DynamicSlotStock("first", ItemStack.EMPTY, 1, true, true, false, 0)
                    fun offer(generation: Long, key: String) {
                        inventoryHost.offer(DynamicSlotGroupStock(id, generation, listOf(initial, initial.copy(key = key, cellGroup = 1))))
                    }
                    offer(10, "overflow")
                    lateinit var runtime: ClientModuleRuntime
                    runtime = ClientModuleRuntime(session, kind, clients.freeze(), { null }, { _, _ -> error("no commands") },
                        { true }, { x, y -> UiSurfaceOrder.pointerOwner(x, y, buildList {
                            add(UiSurfaceHit(UiSurface.MODULE, strip))
                            add(UiSurfaceHit(UiSurface.CONTROLS, underlay))
                            runtime.hoverSurface()?.let(::add)
                            title?.let { add(UiSurfaceHit(UiSurface.HOVER_TITLE, it)) }
                            if (managementVisible) add(UiSurfaceHit(UiSurface.MANAGEMENT, underlay))
                         }) }, inventoryHost = inventoryHost, hoverHost = { hoverHost },
                         keepContentInEdit = { hoverHost.pinnedInstance != null })
                    runtime.use {
                        ClientModuleDispatcher.tick(listOf(runtime))
                        val port = requireNotNull(context.inventory)
                        val standard = ModuleSlotAppearance(standardBackground = true)
                        val base = ModuleSlotPlacement("first", 1, 1, standard)
                        val control = ModuleSlotControl(null, -1, Component.literal("Toggle"))
                        val extra = if (horizontal) ModuleSlotPlacement("overflow", 1, -17, standard, control)
                            else ModuleSlotPlacement("overflow", -17, 1, standard, control)
                        assertFalse(port.place(10, listOf(base, extra)), "ordinary placement cannot escape its footprint")
                        val area = requireNotNull(port.hoverArea(axis, lines = 1, controls = true))
                        assertFalse(area.forward, "the next forward track is protected")
                        assertEquals(1, area.lines)
                        assertTrue(port.place(10, listOf(base, extra), area))
                        val x = strip.left + extra.x
                        val y = strip.top + extra.y
                        val first = requireNotNull(runtime.inventorySlotAt(strip.left + base.x, strip.top + base.y))
                        val overflow = requireNotNull(runtime.hoverSlotAt(x, y))
                        assertTrue(runtime.isHoverSlot(first), "the anchored cell renders above the combined backdrop too")
                        assertEquals(module.instanceId, runtime.raisedModule())
                        val frames = mutableListOf<Pair<ModuleHoverFrame, List<UiRect>>>()
                        val target = object : ModuleRenderTarget {
                            override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) =
                                error("the ordinary pass must not repaint the raised strip")
                            override fun inventoryFrame(frame: ModuleHoverFrame, viewport: UiRect, slotBackgrounds: List<UiRect>) {
                                assertEquals(runtime.hoverSurface()?.bounds, frame.bounds)
                                frames += frame to slotBackgrounds
                                paint += "frame"
                            }
                            override fun inventorySlotBackgrounds(graphics: () -> GuiGraphics, cells: List<UiRect>) =
                                error("raised backgrounds must not be painted in the separate provider scissors")
                            override fun inventoryHover(bounds: UiRect, anchor: UiRect, surface: UiSurface,
                                                        draw: (() -> GuiGraphics) -> Unit) {
                                assertEquals(strip, anchor, "the provider keeps its original local origin")
                                draw { error("no graphics needed for this fixture") }
                            }
                            override fun tooltip(draw: (() -> GuiGraphics) -> Unit) = Unit
                        }
                        runtime.render(target, x, y, 0f)
                        runtime.renderInventoryHover(target, ModuleInventoryHoverPart.BACKGROUND, x, y, 0f)
                        runtime.renderInventoryHover(target, ModuleInventoryHoverPart.CONTROLS, x, y, 0f)
                        assertEquals(listOf("frame", "strip", "BACKGROUND", "CONTROLS"), paint)
                        assertEquals(listOf(strip.copy(width = 18.0, height = 18.0),
                            underlay.copy(width = 18.0, height = 18.0)), frames.single().second)
                        assertEquals("overflow", runtime.inventorySlotAt(x, y)?.target?.key)
                        assertTrue(runtime.isSlotControlAt(x + 10, y))
                        assertNull(runtime.inventorySlotAt(x - 0.25, y), "fractional edges do not borrow an underlying hit")
                        assertFalse(runtime.mousePressed(x, y, 0), "real covered stock follows native press routing")
                        hoverHost = hoverHost.copy(protectedAreas = listOf(obstacle, underlay))
                        assertNull(runtime.hoverSurface())
                        assertNull(runtime.inventoryRect(overflow))
                        assertEquals(listOf(first), runtime.inventorySlots())
                        assertEquals(listOf("first"), runtime.inventoryCollectionScope().single().keys)
                        hoverHost = hoverHost.copy(protectedAreas = listOf(obstacle))
                        managementVisible = true
                        assertNull(runtime.inventorySlotAt(x, y))
                        assertFalse(runtime.mousePressed(x, y, 0))
                        managementVisible = false
                        val blankX = x - 0.25
                        assertTrue(runtime.mousePressed(blankX, y, 0))
                        assertEquals(listOf(ModuleInput.PointerPressed(blankX - strip.left, y - strip.top, 0, 0)), presses)

                        hoverHost = hoverHost.copy(mouseX = x, mouseY = y)
                        offer(11, "next")
                        runtime.inventoryChanged()
                        assertNull(runtime.inventorySlotAt(x, y), "the old projection retires immediately")
                        assertNull(runtime.inventoryRect(first))
                        assertTrue(runtime.inventorySlots().isEmpty())
                        assertTrue(runtime.inventoryCollectionScope().isEmpty())
                        assertFalse(runtime.isSlotControlAt(x + 10, y))
                        assertEquals(UiSurface.MODULE_HOVER, runtime.hoverSurface()?.surface,
                            "the open pane still owns input before the new projection is published")
                        paint.clear()
                        runtime.renderInventoryHover(target, ModuleInventoryHoverPart.BACKGROUND, x, y, 0f)
                        runtime.renderInventoryHover(target, ModuleInventoryHoverPart.CONTROLS, x, y, 0f)
                        assertEquals(listOf("frame"), paint)
                        assertEquals(frames.first().first.quads, frames.last().first.quads, "the cover uses the same decoration geometry")
                        assertTrue(frames.last().second.isEmpty(), "the cover has no old slot backgrounds")
                        assertTrue(runtime.mousePressed(x, y, 1), "a receipt gap cannot click the covered control")
                        assertEquals(1, presses.size, "the refresh gap cannot dispatch a stale module control")
                        val restored = requireNotNull(port.hoverArea(axis, 1, true))
                        assertTrue(port.place(11, listOf(base, extra.copy(key = "next")), restored),
                            "the pointer can stay in the pane through a refresh")
                        assertEquals("next", runtime.inventorySlotAt(x, y)?.target?.key)
                        assertTrue(runtime.mouseReleased(blankX, y, 0), "a retired press never reaches the covered control")
                        assertTrue(runtime.mouseReleased(x, y, 1), "the refresh-gap press consumes its own release")
                        val body = requireNotNull(runtime.hoverSurface()).bounds
                        title = UiRect(body.left, body.top - 9, body.width + 18, 9.0)
                        val titleX = body.right + 11
                        val titleY = body.top - 4
                        hoverHost = hoverHost.copy(mouseX = titleX, mouseY = titleY)
                        assertEquals(restored, port.hoverArea(axis, 0, false), "moving onto the title keeps the old pane without refitting")
                        assertNull(runtime.inventorySlotAt(titleX, titleY), "raised title overhang is not native stock")
                        assertTrue(runtime.hoverFrameContains(titleX, titleY))
                        titleOwner = "another-module"
                        assertNull(port.hoverArea(axis, 1, true), "another module's title cannot hold this pane")
                        title = null
                        hoverHost = hoverHost.copy(mouseX = 0.0, mouseY = 0.0, gesture = true)
                        assertEquals(restored, port.hoverArea(axis, 1, true), "the pane holds its geometry during native drag")
                        assertFalse(port.place(11, listOf(base), null), "a drag also holds its actual slot projection")
                        assertEquals(listOf("first", "next"), runtime.inventoryCollectionScope().single().keys)
                        hoverHost = hoverHost.copy(gesture = false)
                        assertNull(port.hoverArea(axis, 1, true))
                        assertTrue(port.place(11, listOf(base), null))
                        assertNull(runtime.hoverSurface())
                        assertFalse(runtime.isHoverSlot(requireNotNull(runtime.inventorySlotAt(strip.left + base.x, strip.top + base.y))))
                        assertEquals(listOf("first"), runtime.inventoryCollectionScope().single().keys)
                        assertNull(runtime.inventorySlotAt(x, y))

                        hoverHost = hoverHost.copy(mouseX = strip.left + 2, mouseY = strip.top + 2)
                        val reopened = requireNotNull(port.hoverArea(axis, 1, true))
                        assertTrue(port.place(11, listOf(base, extra.copy(key = "next")), reopened))
                        hoverHost = hoverHost.copy(mouseX = x, mouseY = y)
                        inventoryHost.withdraw(id)
                        runtime.inventoryChanged()
                        assertNull(port.snapshot(), "the whole mirror group is absent")
                        assertTrue(runtime.hoverOwnsPointer(x, y), "the cover still preempts native findSlot")
                        assertNull(runtime.hoverSlotAt(x, y))
                        assertTrue(runtime.inventorySlots().isEmpty())
                        assertTrue(runtime.inventoryCollectionScope().isEmpty())
                        assertFalse(runtime.isSlotControlAt(x + 10, y))
                        paint.clear()
                        runtime.renderInventoryHover(target, ModuleInventoryHoverPart.BACKGROUND, x, y, 0f)
                        runtime.renderInventoryHover(target, ModuleInventoryHoverPart.CONTROLS, x, y, 0f)
                        assertEquals(listOf("frame"), paint)
                        assertTrue(frames.last().second.isEmpty())
                        assertTrue(runtime.mousePressed(x, y, 0), "must not reach the covered native control")
                        assertTrue(runtime.mouseReleased(x, y, 0))
                        hoverHost = hoverHost.copy(mouseX = 0.0, mouseY = 0.0, gesture = true)
                        assertNotNull(runtime.hoverSurface(), "pointer exit cannot remove the cover during a native gesture")
                        hoverHost = hoverHost.copy(gesture = false)
                        assertNull(runtime.hoverSurface(), "without a group, exit retires the cover even without a new publication")
                        hoverHost = hoverHost.copy(mouseX = x, mouseY = y)
                        assertFalse(runtime.hoverOwnsPointer(x, y), "native routing may resume without reviving the cover")
                        assertFalse(runtime.mousePressed(x, y, 0))
                        offer(12, "returned")
                        runtime.inventoryChanged()
                        hoverHost = hoverHost.copy(mouseX = strip.left + 2, mouseY = strip.top + 2)
                        val fresh = requireNotNull(port.hoverArea(axis, 1, true))
                         assertTrue(port.place(12, listOf(base, extra.copy(key = "returned")), fresh))
                         assertEquals("returned", runtime.hoverSlotAt(x, y)?.target?.key)
                         val pane = requireNotNull(runtime.hoverSurface()).bounds
                         hoverHost = hoverHost.copy(pinnedInstance = module.instanceId, protectedAreas = emptyList())
                         session.setMode(LayoutMode.EDIT)
                         assertTrue(session.beginEditPreview(module.instanceId))
                         assertTrue(session.moveEditPreview(strip.left + 9, strip.top + 9))
                         ClientModuleDispatcher.tick(listOf(runtime))
                         assertEquals(fresh, port.hoverArea(axis, 0, false), "editing keeps the already-visible pane geometry")
                         assertEquals(pane.translated(9.0, 9.0), runtime.hoverSurface()?.bounds)
                         assertEquals(2, runtime.inventorySlots().size, "items remain visible during title editing")
                         assertNull(runtime.hoverSlotAt(x + 9, y + 9), "visible preview items cannot receive inventory input")
                         assertTrue(runtime.inventoryCollectionScope().isEmpty())
                    }
                } finally { session.close() }
            }
        } }

    @Test
    fun `native page bracket cancels input but preserves an unchanged host and retires only on actual replacement`() {
        val parent = Any()
        val page = Any()
        var current: Any? = parent
        val lifecycle = NativePageLifecycle { current }
        lateinit var context: ModuleClientContext
        lateinit var callback: Runnable
        val results = mutableListOf<com.nullsora.latticeui.api.client.PageOpenResult>()
        var closes = 0
        var calls = 0
        openInputRuntime(nativePage = { lifecycle.open(parent, it) }) { supplied ->
            context = supplied
            object : ClientModule {
                override fun render(frame: ModuleRenderFrame) {}
                override fun input(event: ModuleInput): ModuleInputReply {
                    if (event is ModuleInput.PointerPressed) results += context.openNativePage(callback)
                    return ModuleInputReply(capturePointer = true)
                }
                override fun close() { closes++ }
            }
        }.use { (runtime, session, first) ->
            lifecycle.register(parent, NativePageLifecycle.ReturnTarget({ true }, { Any() }, {})) { departure ->
                assertEquals(NativePageLifecycle.Departure.NATIVE_PAGE, departure)
                runtime.close()
            }
            ClientModuleDispatcher.tick(listOf(runtime))
            val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == first }.contentBounds)
            callback = Runnable {
                calls++
                assertNull(context.settings.snapshot(), "old business capability is suspended before upstream can setScreen")
            }
            assertTrue(runtime.mousePressed(bounds.left + 2, bounds.top + 3, 0))
            assertEquals(listOf(com.nullsora.latticeui.api.client.PageOpenResult.NotOpened), results)
            assertEquals(1, calls)
            assertEquals(0, closes)
            assertTrue(context.snapshot() != null)
            assertFalse(runtime.mouseDragged(bounds.right + 4, bounds.bottom + 4, 0, 1.0, 1.0),
                "a reply after NotOpened must not recreate the canceled capture")
            assertTrue(runtime.mouseReleased(bounds.left + 2, bounds.top + 3, 0))
            assertEquals(com.nullsora.latticeui.api.client.PageOpenResult.Rejected(com.nullsora.latticeui.api.client.PageOpenRejection.NOT_USER_INPUT),
                context.openNativePage(Runnable { calls++ }))
            assertEquals(1, calls)
            java.util.concurrent.Executors.newSingleThreadExecutor().use { worker ->
                assertEquals(com.nullsora.latticeui.api.client.PageOpenResult.Rejected(com.nullsora.latticeui.api.client.PageOpenRejection.WRONG_THREAD),
                    worker.submit(java.util.concurrent.Callable { context.openNativePage(Runnable { calls++ }) }).get(5, java.util.concurrent.TimeUnit.SECONDS))
            }
            session.setMode(LayoutMode.EDIT)
            assertEquals(com.nullsora.latticeui.api.client.PageOpenResult.Rejected(com.nullsora.latticeui.api.client.PageOpenRejection.EDIT),
                context.openNativePage(Runnable { calls++ }))
            session.setMode(LayoutMode.USE)
            assertEquals(1, calls)
            callback = Runnable { error("upstream did not open a page") }
            runtime.mousePressed(bounds.left + 2, bounds.top + 3, 0)
            assertEquals(com.nullsora.latticeui.api.client.PageOpenResult.Failed, results.last())
            assertEquals(0, closes)
            runtime.mouseReleased(bounds.left + 2, bounds.top + 3, 0)
            callback = Runnable {
                lifecycle.removing(parent, page) {
                    assertNull(context.snapshot(), "Removal retires the old host before calling native cleanup")
                }
                current = page
                lifecycle.installed(page)
            }
            runtime.mousePressed(bounds.left + 2, bounds.top + 3, 0)
            assertEquals(com.nullsora.latticeui.api.client.PageOpenResult.Opened, results.last())
            assertEquals(1, closes)
            assertNull(context.settings.snapshot())
            assertTrue(runtime.mouseReleased(1.0, 1.0, 0))
        }
    }

    @Test
    fun `two cursor views restore in turn without tick permission for stock mutations`() {
        val host = InventoryHostFixture()
        val type = "examplemod:input"
        val select = CommandDefinition("examplemod:select", type, 1, CommandCodecs.boolean, CommandCodecs.boolean,
            LayoutKind.entries.toSet(), viewBinding = true)
        val transfer = CommandDefinition("examplemod:transfer", type, 1, CommandCodecs.boolean, CommandCodecs.boolean,
            LayoutKind.entries.toSet())
        val restored = mutableListOf<String>()
        val attempts = mutableListOf<CommandSubmission>()
        var busy = false
        val port = object : HostCommandPort {
            override fun <P : Any, R : Any> availability(command: CommandDefinition<P, R>) = CommandAvailability.Available
            override fun <P : Any, R : Any> submit(command: CommandDefinition<P, R>, parameters: P,
                result: (CommandFinal<R>) -> Unit): CommandSubmission {
                check(command === select && !busy)
                busy = true
                return CommandSubmission.Queued(com.nullsora.latticeui.api.client.commands.CommandRequestId())
            }
        }
        openInputRuntime(ports = { _, _ -> port }, inventoryHost = host, cursorOnly = true,
            cursorHeld = { true }, inputAllowed = { !busy }) { context ->
            object : ClientModule {
                override fun tick(state: ModuleClientSnapshot) {
                    if (context.instanceId in restored || context.inventory?.status != ModuleInventoryStatus.READY ||
                        context.commands.availability(select) != CommandAvailability.Available) return
                    attempts += context.commands.submit(transfer, true) {}
                    attempts += context.commands.submit(select, true) {}
                    restored += context.instanceId
                }
                override fun render(frame: ModuleRenderFrame) {}
            }
        }.use { (runtime, session, first) ->
            session.setMode(LayoutMode.EDIT)
            val second = requireNotNull(session.addModule(session.visibleModuleViews.single().type)).instanceId
            session.setMode(LayoutMode.USE)
            host.offer(DynamicSlotGroupStock(type, 1, emptyList()))
            repeat(3) { ClientModuleDispatcher.tick(listOf(runtime)) }
            assertEquals(1, restored.size)
            busy = false
            ClientModuleDispatcher.tick(listOf(runtime))
            assertEquals(setOf(first, second), restored.toSet())
            assertTrue(runtime.inventoryCollectionScope().isEmpty())
            assertEquals(2, attempts.count { it is CommandSubmission.Queued })
            assertEquals(2, attempts.count { it == CommandSubmission.LocalRejected(CommandRejection.UNAUTHORIZED) })
        }
    }

    @Test
    fun `command catalog warms on tick not render and asynchronous final survives the input window but not instance retirement`() {
        val command = CommandDefinition("examplemod:toggle", "examplemod:input", 1, CommandCodecs.boolean, CommandCodecs.boolean, LayoutKind.entries.toSet())
        var probes = 0
        var liveGuard: (() -> Boolean)? = null
        val callbacks = mutableListOf<() -> Unit>()
        val finals = mutableListOf<CommandFinal<Boolean>>()
        val submissions = mutableListOf<CommandSubmission>()
        val displayed = mutableListOf<CommandAvailability>()
        lateinit var context: ModuleClientContext
        openInputRuntime(ports = { type, lifetime ->
            assertEquals("examplemod:input", type)
            liveGuard = lifetime
            object : HostCommandPort {
                override fun <P : Any, R : Any> availability(command: CommandDefinition<P, R>): CommandAvailability { probes++; return CommandAvailability.Available }
                override fun <P : Any, R : Any> submit(command: CommandDefinition<P, R>, parameters: P,
                    result: (CommandFinal<R>) -> Unit): CommandSubmission {
                    callbacks += { result(CommandFinal.Completed(command.reply.decode(byteArrayOf(1)))) }
                    return CommandSubmission.Queued(com.nullsora.latticeui.api.client.commands.CommandRequestId())
                }
            }
        }) { supplied ->
            context = supplied
            object : ClientModule {
                override fun tick(state: ModuleClientSnapshot) { context.commands.availability(command) }
                override fun render(frame: ModuleRenderFrame) {
                    displayed += context.commands.availability(command)
                    submissions += context.commands.submit(command, true) { finals += it }
                }
                override fun input(event: ModuleInput): ModuleInputReply {
                    if (event is ModuleInput.PointerPressed) submissions += context.commands.submit(command, true) { finals += it }
                    return ModuleInputReply()
                }
            }
        }.use { (runtime, session, first) ->
            ClientModuleDispatcher.tick(listOf(runtime))
            assertTrue(probes > 0)
            val beforeRender = probes
            val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == first }.contentBounds)
            runtime.render(object : ModuleRenderTarget {
                override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) { draw { error("no GPU") } }
                override fun tooltip(draw: (() -> GuiGraphics) -> Unit) {}
            }, bounds.left + 3, bounds.top + 4, 0f)
            assertEquals(beforeRender, probes)
            assertEquals(listOf(CommandAvailability.Available), displayed)
            assertEquals(listOf(CommandSubmission.LocalRejected(CommandRejection.UNAUTHORIZED)), submissions)
            assertTrue(callbacks.isEmpty())
            assertTrue(runtime.mousePressed(bounds.left + 3, bounds.top + 4, 0))
            runtime.mouseReleased(bounds.left + 3, bounds.top + 4, 0)
            assertTrue(submissions.last() is CommandSubmission.Queued)
            assertTrue(requireNotNull(liveGuard).invoke(), "continuous lifetime must not be the now-closed input window")
            session.setMode(LayoutMode.EDIT)
            callbacks.single().invoke()
            assertEquals(listOf(CommandFinal.Completed(true)), finals)
            session.setMode(LayoutMode.USE)
            runtime.mousePressed(bounds.left + 3, bounds.top + 4, 0)
            runtime.mouseReleased(bounds.left + 3, bounds.top + 4, 0)
            session.setMode(LayoutMode.EDIT)
            session.minimizeModule(first); session.restoreModule(first)
            session.setMode(LayoutMode.USE)
            assertFalse(requireNotNull(liveGuard).invoke())
            callbacks.last().invoke()
            assertEquals(1, finals.size, "old terminal must not project into a new visible lifetime")
        }
    }

    @Test
    fun `one failing provider is retired once without breaking another instance or exposing its blank footprint`() {
        val contexts = mutableListOf<ModuleClientContext>()
        val closed = mutableListOf<ModuleClientContext>()
        var goodTicks = 0
        openInputRuntime { context ->
            val bad = contexts.isEmpty()
            contexts += context
            object : ClientModule {
                override fun tick(state: ModuleClientSnapshot) { if (bad) error("provider tick failed") else goodTicks++ }
                override fun render(frame: ModuleRenderFrame) {}
                override fun close() { closed += context; if (bad) error("provider close failed") }
            }
        }.use { (runtime, session, first) ->
            session.setMode(LayoutMode.EDIT)
            assertTrue(session.addModule(session.moduleTypes.single()) != null)
            session.setMode(LayoutMode.USE)
            assertDoesNotThrow { ClientModuleDispatcher.tick(listOf(runtime)) }
            assertEquals(1, goodTicks)
            assertEquals(listOf(contexts.first()), closed)
            assertNull(contexts.first().snapshot())
            ClientModuleDispatcher.tick(listOf(runtime))
            assertEquals(2, contexts.size, "same failed lifetime must not recreate every tick")
            assertEquals(2, goodTicks)
            val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == first }.contentBounds)
            assertTrue(runtime.mousePressed(bounds.left + 2, bounds.top + 3, 0), "faulted content still blocks covered native controls")
            assertTrue(runtime.mouseReleased(bounds.left + 2, bounds.top + 3, 0))
        }
    }

    @Test
    fun `factory failure respects rollback visibility lifetimes and deletion and close release its records`() {
        var attempts = 0
        openInputRuntime { _ -> attempts++; error("factory failed") }.use { (runtime, session, first) ->
            ClientModuleDispatcher.tick(listOf(runtime))
            val instance = requireNotNull(session.instanceById(first))
            val failures = failureRecords(runtime)
            assertTrue(failures is java.util.WeakHashMap<*, *>, "failure keys must not retain retired layout instances")
            assertEquals(setOf(instance), failures.keys)
            repeat(3) { ClientModuleDispatcher.tick(listOf(runtime)) }
            runtime.suspendContents()
            assertEquals(1, attempts)

            session.setMode(LayoutMode.EDIT)
            val visibility = instance.visibilityToken
            assertFalse(session.commitEdit({ false }) {
                session.setAnchor(first, com.nullsora.latticeui.layout.LayoutAnchor.TOP_LEFT)
            })
            assertTrue(instance.visibilityToken === visibility)
            session.setMode(LayoutMode.USE)
            ClientModuleDispatcher.tick(listOf(runtime))
            assertEquals(1, attempts, "failed same-lifetime edit cannot forget the provider failure")

            val checkpoint = session.checkpoint()
            session.setMode(LayoutMode.EDIT)
            assertTrue(session.removeModule(first))
            assertEquals(setOf(instance), failures.keys, "do not forget a failure inside a synchronous replacement")
            session.restore(checkpoint)
            assertTrue(session.instanceById(first) === instance)
            assertTrue(instance.visibilityToken !== visibility, "checkpoint must not revive a retired visibility capability")
            session.setMode(LayoutMode.USE)
            ClientModuleDispatcher.tick(listOf(runtime))
            assertEquals(2, attempts, "restored geometry with a retired visibility token is a new provider lifetime")

            session.setMode(LayoutMode.EDIT)
            assertTrue(session.removeModule(first))
            session.setMode(LayoutMode.USE)
            ClientModuleDispatcher.tick(listOf(runtime))
            assertTrue(failures.isEmpty(), "safe tick releases deletion records even while a checkpoint retains the instance")
            session.setMode(LayoutMode.EDIT)
            requireNotNull(session.addModule(session.moduleTypes.single()))
            session.setMode(LayoutMode.USE)
            ClientModuleDispatcher.tick(listOf(runtime))
            assertEquals(3, attempts, "same type, different instance is isolated from the old failure")
            assertEquals(1, failures.size)
            runtime.close()
            assertTrue(failures.isEmpty(), "close clears failures without waiting for GC or another tick")
            assertFalse(session.isClosed, "the still-retained layout is not responsible for runtime cleanup")
        }
    }

    @Test
    fun `failed instance retries only after a new visibility or availability lifetime not an unchanged notification`() {
        val listeners = mutableListOf<Runnable>()
        var state: com.nullsora.latticeui.api.client.ModuleAvailability = com.nullsora.latticeui.api.client.ModuleAvailability.Available
        val source = object : com.nullsora.latticeui.api.client.ClientModuleAvailability {
            override fun read(kind: LayoutKind) = state
            override fun listen(changed: Runnable): AutoCloseable {
                listeners += changed
                return AutoCloseable { listeners -= changed }
            }
        }
        val contexts = mutableListOf<ModuleClientContext>()
        var closes = 0
        openInputRuntime(availability = source) { context ->
            contexts += context
            object : ClientModule {
                override fun tick(state: ModuleClientSnapshot) { error("provider tick failed") }
                override fun render(frame: ModuleRenderFrame) {}
                override fun close() { closes++ }
            }
        }.use { (runtime, session, first) ->
            ClientModuleDispatcher.tick(listOf(runtime))
            repeat(3) {
                listeners.toList().forEach(Runnable::run)
                ClientModuleDispatcher.tick(listOf(runtime))
            }
            assertEquals(1, contexts.size)
            assertEquals(1, closes)
            assertNull(contexts.single().snapshot())
            val instance = requireNotNull(session.instanceById(first))
            val visibility = instance.visibilityToken
            state = com.nullsora.latticeui.api.client.ModuleAvailability.Waiting(net.minecraft.network.chat.Component.literal("waiting"))
            listeners.toList().forEach(Runnable::run)
            ClientModuleDispatcher.tick(listOf(runtime))
            assertTrue(failureRecords(runtime).isEmpty(), "superseded availability releases the old failure")
            state = com.nullsora.latticeui.api.client.ModuleAvailability.Available
            listeners.toList().forEach(Runnable::run)
            ClientModuleDispatcher.tick(listOf(runtime))
            assertTrue(instance.visibilityToken === visibility, "availability alone must establish a new lifetime")
            assertEquals(2, contexts.size)
            session.setMode(LayoutMode.EDIT)
            assertTrue(session.minimizeModule(first))
            assertTrue(session.restoreModule(first))
            session.setMode(LayoutMode.USE)
            ClientModuleDispatcher.tick(listOf(runtime))
            assertEquals(3, contexts.size)
            assertEquals(3, closes)
            repeat(2) { ClientModuleDispatcher.tick(listOf(runtime)) }
            assertEquals(3, contexts.size)
        }
        assertTrue(listeners.isEmpty())
    }

    // Deterministic retention evidence: no GC timing or production test-only diagnostics API.
    private fun failureRecords(runtime: ClientModuleRuntime): Map<*, *> =
        ClientModuleRuntime::class.java.getDeclaredField("failedInstances").apply { isAccessible = true }.get(runtime) as Map<*, *>

    @Test
    fun `render is read only and current tooltip is consumed once without availability or network probes`() {
        lateinit var context: ModuleClientContext
        val renders = mutableListOf<ModuleRenderFrame>()
        val settingsResults = mutableListOf<SettingsCommitResult>()
        openInputRuntime { supplied ->
            context = supplied
            object : ClientModule {
                override fun invalidated(reason: com.nullsora.latticeui.api.client.ModuleInvalidation) {
                    if (reason == com.nullsora.latticeui.api.client.ModuleInvalidation.GEOMETRY_CHANGED) {
                        val snapshot = requireNotNull(context.settings.snapshot())
                        settingsResults += context.settings.submit(snapshot.revision, 1, emptyMap<String, Any>())
                    }
                }
                override fun render(frame: ModuleRenderFrame) {
                    renders += frame
                    settingsResults += context.settings.submit(frame.state.settings.revision, 1, emptyMap<String, Any>())
                    frame.tooltip { error("headless target never executes GPU tooltip") }
                }
            }
        }.use { (runtime, session, first) ->
            ClientModuleDispatcher.tick(listOf(runtime))
            var contents = 0
            var tooltips = 0
            val target = object : ModuleRenderTarget {
                override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) { contents++; draw { error("headless provider does not access GPU") } }
                override fun tooltip(draw: (() -> GuiGraphics) -> Unit) { tooltips++ }
            }
            val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == first }.contentBounds)
            runtime.render(target, bounds.left + 2, bounds.top + 3, 0.5f)
            assertEquals(1, renders.size, "the real render callback must execute through the runtime")
            assertEquals(1, contents)
            assertEquals(listOf(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.READ_ONLY))), settingsResults)
            assertEquals(bounds.left + 2, renders.single().screenMouseX)
            assertEquals(2.0, renders.single().mouseX)
            runtime.renderTooltips()
            runtime.renderTooltips()
            assertEquals(1, tooltips)
            runtime.render(target, bounds.left + 2, bounds.top + 3, 0.5f)
            context.invalidateContent()
            runtime.renderTooltips()
            assertEquals(1, tooltips, "invalid content cannot execute a previously queued tooltip")
            session.resize(820, 620)
            runtime.render(target, bounds.left + 2, bounds.top + 3, 0.5f)
            assertTrue(settingsResults.all { it == SettingsCommitResult.Rejected(SettingsError(SettingsFailure.READ_ONLY)) },
                "geometry invalidation invoked by render is also inside the read-only phase")
        }
    }

    @Test
    fun `capture routes outside drag only to pressed owner and keyboard carries fresh local pointer without rendering`() {
        val events = mutableListOf<ModuleInput>()
        openInputRuntime { _ -> object : ClientModule {
            override fun render(frame: ModuleRenderFrame) {}
            override fun input(event: ModuleInput): ModuleInputReply {
                events += event
                return ModuleInputReply(capturePointer = event is ModuleInput.PointerPressed)
            }
        } }.use { (runtime, session, first) ->
            ClientModuleDispatcher.tick(listOf(runtime))
            val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == first }.contentBounds)
            assertTrue(runtime.mousePressed(bounds.left + 2, bounds.top + 3, 0))
            assertFalse(runtime.mouseDragged(1.0, 1.0, 1, 2.0, 3.0))
            assertTrue(runtime.mouseDragged(bounds.right + 8, bounds.bottom + 9, 0, 2.5, 3.5))
            assertEquals(ModuleInput.PointerDragged(bounds.width + 8, bounds.height + 9, 0, 2.5, 3.5, 0), events.last())
            assertFalse(runtime.hasFocus)
            assertFalse(runtime.ownsPointer(bounds.right + 8, bounds.bottom + 9))
            assertTrue(runtime.hasPointerCapture, "a host shortcut must yield even outside the module's footprint")
            assertTrue(runtime.mouseReleased(bounds.right + 8, bounds.bottom + 9, 0))
            assertFalse(runtime.hasPointerCapture)
            assertTrue(runtime.mouseScrolled(bounds.left + 7, bounds.top + 8, 1.5, -2.5))
            assertEquals(ModuleInput.Scrolled(7.0, 8.0, 1.5, -2.5, 0), events.last())
            assertTrue(runtime.keyPressed(82, 19, 0, bounds.left + 12.25, bounds.top + 13.5))
            assertEquals(ModuleInput.KeyPressed(82, 19, 0, ModulePointer(12.25, 13.5)), events.last())
            runtime.keyReleased(82, 19, 0)
        }
    }

    @Test
    fun `text focus owns E and query keys even when unhandled and cancellation retires matching key release`() {
        val contexts = mutableMapOf<String, ModuleClientContext>()
        val events = mutableMapOf<String, MutableList<ModuleInput>>()
        openInputRuntime { context ->
            contexts[context.instanceId] = context
            events[context.instanceId] = mutableListOf()
            object : ClientModule {
                override fun render(frame: ModuleRenderFrame) {}
                override fun input(event: ModuleInput): ModuleInputReply {
                    events.getValue(context.instanceId) += event
                    return if (event is ModuleInput.PointerPressed) ModuleInputReply(focus = ModuleFocusRequest.TEXT)
                    else ModuleInputReply()
                }
            }
        }.use { fixture ->
            val (runtime, session, first) = fixture
            ClientModuleDispatcher.tick(listOf(runtime))
            val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == first }.contentBounds)
            assertTrue(runtime.mousePressed(bounds.left + 4, bounds.top + 4, 0))
            runtime.mouseReleased(bounds.left + 4, bounds.top + 4, 0)
            assertTrue(runtime.keyPressed(69, 18, 0), "text E cannot fall through to inventory close")
            assertTrue(runtime.keyPressed(82, 19, 0), "text R cannot fall through to a hovered recipe action")
            assertTrue(runtime.keyPressed(85, 22, 0), "text U and remapped keys keep raw codes but exclusive ownership")
            assertTrue(runtime.charTyped('e', 0))
            assertEquals(ModuleFocus.TEXT, requireNotNull(contexts.getValue(first).snapshot()).focus)
            runtime.cancelInput()
            val cancelled = events.getValue(first).toList()
            assertTrue(runtime.keyPressed(69, 18, 0), "held repeat after cancellation cannot become a fresh action")
            assertFalse(runtime.keyReleased(70, 33, 0), "unobserved releases must not be invented")
            assertTrue(runtime.keyReleased(69, 18, 0))
            assertTrue(runtime.keyReleased(82, 19, 0))
            assertTrue(runtime.keyReleased(85, 22, 0))
            assertEquals(cancelled, events.getValue(first), "retired releases are consumed without dispatch")
            assertFalse(runtime.keyReleased(69, 18, 0))
            assertFalse(runtime.keyPressed(69, 18, 0), "without focus or module hover, a fresh native key remains native")
            assertEquals(ModuleFocus.NONE, requireNotNull(contexts.getValue(first).snapshot()).focus)
        }
    }

    @Test
    fun `content cancellation consumes only the matching release without delivering an old click`() {
        val contexts = mutableMapOf<String, ModuleClientContext>()
        val events = mutableMapOf<String, MutableList<ModuleInput>>()
        openInputRuntime { context ->
            contexts[context.instanceId] = context
            events[context.instanceId] = mutableListOf()
            object : ClientModule {
                override fun render(frame: ModuleRenderFrame) {}
                override fun input(event: ModuleInput): ModuleInputReply {
                    events.getValue(context.instanceId) += event
                    return ModuleInputReply(capturePointer = event is ModuleInput.PointerPressed)
                }
            }
        }.use { fixture ->
            val (runtime, session, first) = fixture
            ClientModuleDispatcher.tick(listOf(runtime))
            val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == first }.contentBounds)
            assertTrue(runtime.mousePressed(bounds.left + 4, bounds.top + 4, 0))
            assertTrue(contexts.getValue(first).invalidateContent())
            assertFalse(runtime.mouseReleased(1.0, 1.0, 1), "an unrelated release stays native")
            assertTrue(runtime.mouseReleased(1.0, 1.0, 0), "the retired press still owns its matching release")
            assertFalse(runtime.mouseReleased(1.0, 1.0, 0), "retirement consumes once, not every later release")
            assertTrue(events.getValue(first).none { it is ModuleInput.PointerReleased })
            assertTrue(runtime.mousePressed(bounds.left + 4, bounds.top + 4, 0))
            runtime.cancelInput()
            assertTrue(runtime.mouseReleased(1.0, 1.0, 0))
            assertTrue(events.getValue(first).none { it is ModuleInput.PointerReleased })
        }
    }

    private data class InputFixture(val runtime: ClientModuleRuntime, val session: com.nullsora.latticeui.layout.LayoutSession,
        val first: String) : AutoCloseable {
        override fun close() { runtime.close(); session.close() }
    }

    private fun openInputRuntime(ports: (String, () -> Boolean) -> HostCommandPort = { _, _ -> error("display-only content must not acquire command port") },
        nativePage: (Runnable) -> com.nullsora.latticeui.api.client.PageOpenResult = {
            com.nullsora.latticeui.api.client.PageOpenResult.Rejected(com.nullsora.latticeui.api.client.PageOpenRejection.HOST_BUSY)
        },
        availability: com.nullsora.latticeui.api.client.ClientModuleAvailability = com.nullsora.latticeui.api.client.ClientModuleAvailability.ALWAYS_AVAILABLE,
        inventoryHost: ClientModuleInventoryHost? = null,
        cursorOnly: Boolean = false,
        inputAllowed: () -> Boolean = { true },
        kind: LayoutKind = LayoutKind.BACKPACK,
        cursorHeld: () -> Boolean = { false },
        hoverHost: () -> ModuleInventoryHoverHost? = { null },
        keepContentInEdit: () -> Boolean = { false },
        factory: (ModuleClientContext) -> ClientModule): InputFixture {
        val common = ModuleRegistry.Builder(includeBuiltIns = false)
        val instances = if (inventoryHost != null && !cursorOnly) InstancePolicy.SINGLE else InstancePolicy.MULTIPLE
        common.register(ModuleDefinition("examplemod:input", "examplemod.input", LayoutKind.entries.toSet(), instances,
            listOf(DisplayVariant("fixed", "examplemod.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
        val registry = common.freeze()
        val store = LayoutStore(directory, registry = registry)
        val session = store.open(LayoutEnvironment.singleplayer(directory.resolve("world")), kind)
            .also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val first = requireNotNull(session.addModule(requireNotNull(registry.find("examplemod:input")))).instanceId
        assertTrue(store.saveEdit(session))
        session.setMode(LayoutMode.USE)
        val clients = ClientModuleRegistry.Builder(registry)
        clients.register("examplemod:input", ClientModuleFactory(factory), availability,
            inventory = inventoryHost != null && !cursorOnly, cursorOnly = cursorOnly)
        val runtime = ClientModuleRuntime(session, kind, clients.freeze(), { store.settingsPort(session, it) },
            ports, { true }, { x, y ->
                UiSurfaceOrder.pointerOwner(x, y, session.visibleModuleViews.mapNotNull { view ->
                    view.contentBounds?.let { UiSurfaceHit(UiSurface.MODULE, it) }
                })
              }, nativePage = nativePage, inventoryHost = inventoryHost, cursorHeld = cursorHeld, hoverHost = hoverHost, inputAllowed = inputAllowed,
            keepContentInEdit = keepContentInEdit)
        return InputFixture(runtime, session, first)
    }

    @Test
    fun `minimizing transfers only local presentation to a fresh lifetime and retires input immediately`() {
        val clients = mutableListOf<ModuleClientContext>()
        val events = mutableListOf<String>()
        val browsing = object : ModuleMinimizedState { override val taskbarLabel = "#12" }
        openInputRuntime { context ->
            clients += context
            object : ClientModule {
                override fun render(frame: ModuleRenderFrame) {}
                override fun input(event: ModuleInput) =
                    ModuleInputReply(consumed = true, capturePointer = true, focus = ModuleFocusRequest.TEXT)
                override fun saveMinimizedState(): ModuleMinimizedState {
                    assertNull(context.snapshot())
                    events += "save"
                    return browsing
                }
                override fun restoreMinimizedState(state: ModuleMinimizedState) {
                    assertTrue(state === browsing)
                    assertEquals(ModuleFocus.NONE, context.snapshot()?.focus)
                    events += "restore"
                }
                override fun tick(state: ModuleClientSnapshot) { events += "tick" }
                override fun close() { events += "close" }
            }
        }.use { (runtime, session, id) ->
            runtime.tick(1)
            val old = clients.single()
            val bounds = requireNotNull(session.visibleModuleView(id)?.contentBounds)
            assertTrue(runtime.mousePressed(bounds.left + 2, bounds.top + 2, 0))
            assertTrue(runtime.hasTextFocus && runtime.hasPointerCapture)
            assertTrue(session.minimizeModule(id))
            runtime.synchronizeVisibility()
            assertNull(old.snapshot())
            assertFalse(runtime.hasFocus || runtime.hasPointerCapture)
            assertEquals("#12", runtime.taskbarLabel(id))
            assertTrue(runtime.mouseReleased(bounds.left + 2, bounds.top + 2, 0))
            runtime.tick(2)
            assertEquals(listOf("tick", "save", "close"), events)
            assertTrue(session.restoreModule(id))
            assertNull(runtime.taskbarLabel(id))
            runtime.tick(3)
            assertEquals(listOf("tick", "save", "close", "restore", "tick"), events)
            assertTrue(old.generation != clients.last().generation)
            assertNull(old.snapshot())
            assertFalse(runtime.hasFocus || runtime.hasPointerGesture)

            val beforeFailure = clients.last()
            events.clear()
            val panel = ManagementPanel(session, {}, {}, saveModuleAction = { false })
            panel.openTitleProperties(session, id, 800, 600)
            val minimize = panel.inPlaceWidgets.filterIsInstance<Button>().single {
                it.message == Component.translatable("screen.latticeui.manage.minimize")
            }
            val x = minimize.x + 1.0
            val y = minimize.y + 1.0
            assertTrue(withNativeWidgetAudio { panel.mouseClicked(x, y, 0) })
            assertTrue(panel.mouseReleased(x, y, 0))
            assertEquals(Component.translatable("screen.latticeui.inplace.save_failed"), panel.inPlaceStatus)
            assertTrue(session.isModuleExpanded(id))
            runtime.synchronizeVisibility()
            assertNull(beforeFailure.snapshot())
            assertNull(runtime.taskbarLabel(id))
            runtime.tick(4)
            assertEquals(listOf("save", "close", "restore", "tick"), events)
            assertTrue(beforeFailure.generation != clients.last().generation)
        }
    }

    @Test
    fun `minimize then restore before a tick cannot revive old context or writer and does not rebuild another instance`() {
        val text = StringSetting("text", "", 32, SettingSharing.SHARED_DISPLAY)
        val common = ModuleRegistry.Builder(includeBuiltIns = false)
        common.register(ModuleDefinition("examplemod:lifetime", "examplemod.lifetime", setOf(LayoutKind.BACKPACK), InstancePolicy.MULTIPLE,
            listOf(DisplayVariant("fixed", "examplemod.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))), settings = SettingsSchema(1, listOf(text))))
        val registry = common.freeze()
        val store = LayoutStore(directory, registry = registry)
        val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val type = requireNotNull(registry.find("examplemod:lifetime"))
        val a = requireNotNull(session.addModule(type))
        val b = requireNotNull(session.addModule(type))
        assertTrue(store.saveEdit(session))
        val contexts = mutableMapOf<String, MutableList<ModuleClientContext>>()
        val closed = mutableListOf<ModuleClientContext>()
        val clients = ClientModuleRegistry.Builder(registry)
        clients.register(type.definition.id, ClientModuleFactory { context ->
            contexts.getOrPut(context.instanceId) { mutableListOf() }.add(context)
            object : ClientModule {
                override fun render(frame: ModuleRenderFrame) {}
                override fun close() { closed += context }
            }
        })
        val runtime = ClientModuleRuntime(session, LayoutKind.BACKPACK, clients.freeze(), { store.settingsPort(session, it) },
            { _, _ -> error("display-only content must not acquire command port") }, { true }, { _, _ -> UiSurface.MODULE })
        try {
            session.setMode(LayoutMode.USE)
            ClientModuleDispatcher.tick(listOf(runtime))
            val old = contexts.getValue(a.instanceId).single()
            val other = contexts.getValue(b.instanceId).single()
            assertTrue(old.settings.submit(0, 1, mapOf("text" to "kept")) is SettingsCommitResult.Applied)
            session.setMode(LayoutMode.EDIT)
            assertTrue(session.minimizeModule(a.instanceId))
            assertTrue(session.restoreModule(a.instanceId))
            session.setMode(LayoutMode.USE)
            val bytes = Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK))
            assertNull(old.snapshot(), "a hidden-then-restored instance must not revive a retained context between ticks")
            assertNull(old.settings.snapshot())
            assertEquals(SettingsCommitResult.Rejected(SettingsError(SettingsFailure.STALE_INSTANCE)),
                old.settings.submit(1, 1, mapOf("text" to "late")))
            assertTrue(bytes.contentEquals(Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK))))
            ClientModuleDispatcher.tick(listOf(runtime))
            assertEquals(listOf(old), closed)
            assertEquals(2, contexts.getValue(a.instanceId).size)
            assertEquals(listOf(other), contexts.getValue(b.instanceId))
            assertEquals("kept", requireNotNull(contexts.getValue(a.instanceId).last().settings.snapshot()).settings[text])
            runtime.close()
            assertNull(other.snapshot())
            assertNull(other.settings.snapshot())
        } finally { runtime.close(); session.close() }
    }

    @TestFactory
    fun `external blank content owns one input while editing and higher surfaces exclude business input`(): List<DynamicTest> =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val common = ModuleRegistry.Builder(includeBuiltIns = false)
            val definition = ModuleDefinition(
                "examplemod:player_status", "examplemod.status", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("fixed", "examplemod.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))),
            )
            assertTrue(common.register(definition) is ModuleRegistrationResult.Registered)
            val created = mutableListOf<String>()
            val events = mutableMapOf<String, MutableList<ModuleInput>>()
            val ticks = mutableMapOf<String, MutableList<Long>>()
            val clients = ClientModuleRegistry.Builder(common::find)
            assertTrue(clients.register(definition.id, ClientModuleFactory { context ->
                created += context.instanceId
                events[context.instanceId] = mutableListOf()
                ticks[context.instanceId] = mutableListOf()
                object : ClientModule {
                    override fun tick(state: ModuleClientSnapshot) { ticks.getValue(context.instanceId) += state.clientTick }
                    override fun render(frame: ModuleRenderFrame) {}
                    override fun input(event: ModuleInput): ModuleInputReply {
                        events.getValue(context.instanceId) += event
                        return ModuleInputReply() // Entire content is deliberately unhandled blank space.
                    }
                }
            }) is ClientModuleRegistrationResult.Registered)
            val registry = common.freeze()
            val store = LayoutStore(directory.resolve(kind.fileId), registry = registry)
            val scope = LayoutEnvironment.singleplayer(directory.resolve("world"))
            val session = store.open(scope, kind).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            val type = requireNotNull(registry.find(definition.id))
            val a = requireNotNull(session.addModule(type))
            val b = requireNotNull(session.addModule(type))
            assertTrue(store.saveEdit(session))
            session.setMode(LayoutMode.USE)
            var management: UiRect? = null
            val commands = object : HostCommandPort {
                override fun <P : Any, R : Any> availability(command: CommandDefinition<P, R>): CommandAvailability =
                    CommandAvailability.Unavailable(CommandRejection.UNAVAILABLE)
                override fun <P : Any, R : Any> submit(
                    command: CommandDefinition<P, R>, parameters: P, result: (CommandFinal<R>) -> Unit,
                ): CommandSubmission = CommandSubmission.LocalRejected(CommandRejection.UNAVAILABLE)
            }
            val runtime = ClientModuleRuntime(
                session, kind, clients.freeze(), { id -> store.settingsPort(session, id) }, { _, _ -> commands }, { true },
                { x, y -> UiSurfaceOrder.pointerOwner(x, y, buildList {
                    session.visibleModuleViews.forEach { view ->
                        view.contentBounds?.let { add(UiSurfaceHit(UiSurface.MODULE, it)) }
                    }
                    management?.let { add(UiSurfaceHit(UiSurface.MANAGEMENT, it)) }
                }) },
            )
            try {
                ClientModuleDispatcher.tick(listOf(runtime))
                val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == a.instanceId }.contentBounds)
                val x = bounds.left + 4.25
                val y = bounds.top + 5.5
                var nativePresses = 0
                val consumed = runtime.mousePressed(x, y, 0)
                if (!consumed) nativePresses++
                assertTrue(consumed, "effective module blank space must consume before the native Screen")
                assertEquals(0, nativePresses)
                assertEquals(listOf(ModuleInput.PointerPressed(4.25, 5.5, 0, 0)), events.getValue(a.instanceId))
                assertTrue(events.getValue(b.instanceId).isEmpty(), "another instance cannot receive A's press")
                assertTrue(runtime.mouseReleased(x, y, 0))
                assertEquals(1, events.getValue(a.instanceId).count { it is ModuleInput.PointerPressed })

                if (!runtime.mousePressed(1.0, 1.0, 0)) nativePresses++
                assertEquals(1, nativePresses, "uncovered native input must remain available")
                runtime.mouseReleased(1.0, 1.0, 0)

                val beforeOverlay = events.mapValues { it.value.toList() }
                management = bounds
                assertFalse(runtime.mousePressed(x, y, 0), "higher surface is handled by its host, not module business")
                assertEquals(beforeOverlay, events.mapValues { it.value.toList() })
                management = null

                session.setMode(LayoutMode.EDIT)
                val beforeEdit = events.mapValues { it.value.toList() }
                assertFalse(runtime.mousePressed(x, y, 0), "EDIT must leave module gestures to the existing layout editor")
                assertTrue(session.beginEditPreview(a.instanceId))
                val footprint = requireNotNull(session.visibleModuleViews.single { it.instanceId == a.instanceId }.displayBounds)
                assertTrue(session.commitEditPreview(footprint.left, footprint.top))
                assertEquals(beforeEdit, events.mapValues { it.value.toList() }, "editing cannot execute provider business")
                session.setMode(LayoutMode.USE)
                session.resize(820, 620)
                // Core dispatch has no game clock or pause predicate: the next client tick advances.
                ClientModuleDispatcher.tick(listOf(runtime))
                assertEquals(setOf(a.instanceId, b.instanceId), created.toSet())
                assertEquals(2, created.size, "ordinary frames, mode changes and resize must not recreate instances")
                assertEquals(ticks.getValue(a.instanceId), ticks.getValue(b.instanceId), "all instances share the core tick token")
                assertEquals(2, ticks.getValue(a.instanceId).size)
                assertTrue(ticks.getValue(a.instanceId)[1] > ticks.getValue(a.instanceId)[0])
            } finally {
                runtime.close()
                session.close()
            }
        } }
}

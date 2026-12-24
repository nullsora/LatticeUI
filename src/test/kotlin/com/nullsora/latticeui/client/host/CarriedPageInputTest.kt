package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.api.client.carried.*
import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.api.commands.CommandDefinition
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlots
import com.nullsora.latticeui.client.extensions.ClientModuleDispatcher
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.interaction.ClientModuleHostContent
import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.client.rendering.CarriedTabRow
import com.nullsora.latticeui.client.rendering.ModuleTitlePresentation
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedUpgradeRail
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.actions.DynamicSlotStock
import com.nullsora.latticeui.shared.carried.*
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import net.minecraft.resources.ResourceLocation
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class CarriedPageInputTest {
    @TempDir lateinit var root: Path

    @Test fun `tight upgrade row leaves a draggable single page beside the sort button`() = withNativeWidgetAudio {
        val page = ResourceLocation.parse("test:compact_page_title")
        val kind = LayoutKind.SHARED_OVERLAY
        val definitions = ModuleRegistry.Builder().apply {
            register(ModuleDefinition(page.toString(), "page", setOf(kind), InstancePolicy.MULTIPLE, listOf(
                DisplayVariant("grid", "page", FootprintSpec.Fixed(ModuleGridSize(13, 10)))),
                supportsHoverTitle = true, defaultTitleDisplay = ModuleTitleDisplay.ON_HOVER, carried = true))
        }.freeze()
        ClientCarriedContainers.register(page, page.toString(), { _, _ -> false },
            mapOf(page to ClientCarriedPresentation(setOf("grid")) { null }))
        val session = LayoutSession(kind, definitions).also { it.resize(901, 601) }
        try {
            val tabs = CarriedContainerTabs(session)
            val placement = session.planCarriedContainerOpen(type = definitions.find(page.toString())!!)!!
            val view = session.activateCarriedContainer(placement)!!
            val descriptor = CarriedDescriptor(page, page)
            val id = tabs.activate(view.instanceId, CarriedAccessModel.State(1, 1, CarriedLocations.playerMain(0), 0,
                CarriedKind.EXTENSION, descriptor = descriptor))!!
            assertTrue(tabs.updateViewport(id, descriptor, 1, 27, 3))
            val area = view.contentBounds!!
            val viewport = area.copy(height = area.height + 18)
            val rail = CarriedUpgradeRail.fit(area, 3, viewport, emptyList())!!
            assertEquals(39.0, area.right - rail.bounds.right)
            val titles = ModuleTitlePresentation()
            titles.update(listOf(view), viewport, listOf(rail.bounds), area.right - 4, area.top + 4, true, null, null, null)
            val title = requireNotNull(titles.title(view.instanceId))
            val cell = CarriedTabRow.at(title, 1)!!.cells.single()
            assertTrue(cell.close.left - cell.bounds.left >= 8.0)
            assertFalse(title.contains(area.right - 4, area.top + 4))
            val host = CarriedTabHost(session, tabs, { LayoutPresentationPersistence(session, { null }, tabs) },
                { viewport }, { true }, { false }, { false }, { 0L }, { true },
                { x, y -> UiSurfaceOrder.pointerOwner(x, y, titles.hits) }, {}, { error("unexpected close") }, {}, {},
                title = titles::title, canOrganize = { true })
            val x = cell.bounds.left + 4
            val y = cell.bounds.top + 4
            assertTrue(host.controls.press(x, y, 0))
            titles.update(listOf(view), viewport, emptyList(), x, y, false, null, null, host.controls.pinnedTitle)
            assertTrue(host.controls.drag(x, y + 6, 0))
            assertTrue(host.organizing)
            host.controls.retire()
            assertTrue(host.controls.release(x, y + 6, 0))
        } finally {
            session.close()
        }
    }

    @Test fun `page press blurs text and a rebuild or close fences the old release in both hosts`() = withNativeWidgetAudio {
        val page = ResourceLocation.parse("test:page_input")
        val search = "test:page_search"
        val kinds = LayoutKind.entries.toSet()
        val definitions = ModuleRegistry.Builder().apply {
            register(ModuleDefinition(page.toString(), "page", kinds, InstancePolicy.MULTIPLE, listOf(
                DisplayVariant("grid", "page", FootprintSpec.Fixed(ModuleGridSize(23, 10)))),
                supportsHoverTitle = true, defaultTitleDisplay = ModuleTitleDisplay.ON_HOVER, carried = true))
            register(ModuleDefinition(search, "search", kinds, InstancePolicy.SINGLE, listOf(
                DisplayVariant("field", "search", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
        }.freeze()
        val sprite = ClientCarriedSprite(page, 0, 0, 12, 12)
        val skin = ClientCarriedSkin(sprite, sprite, sprite, sprite, sprite, sprite)
        val submitted = mutableListOf<String>()
        val port = object : HostCommandPort {
            override fun <P : Any, R : Any> availability(command: CommandDefinition<P, R>) = error("unexpected probe")
            override fun <P : Any, R : Any> submit(command: CommandDefinition<P, R>, parameters: P,
                result: (CommandFinal<R>) -> Unit) = error("unexpected command")
        }
        val actions = listOf("sort", "open", "toggle").map { name ->
            ClientCarriedAction(Component.literal(name), sprite, "upgrade0".takeIf { name == "toggle" }) { submitted += name }
        }
        ClientCarriedContainers.register(page, page.toString(), { _, _ -> false },
            mapOf(page to ClientCarriedPresentation(setOf("grid")) { ClientCarriedView(skin, actions) }))
        val descriptor = CarriedDescriptor(page, page)
        val stock = CarriedExtensionStock(descriptor, 1, List(81) { i ->
            CarriedSlotStock(DynamicSlotStock("$i", ItemStack.EMPTY, 64, true, true, false, 0, cellGroup = i),
                CarriedSlotRole.STORAGE)
        } + List(6) { i ->
            CarriedSlotStock(DynamicSlotStock("upgrade$i", ItemStack.EMPTY, 1, true, true, false, 0, cellGroup = 81 + i),
                CarriedSlotRole.UPGRADE)
        }, byteArrayOf())
        for (kind in kinds) {
            submitted.clear()
            val focus = mutableListOf<ModuleInput.FocusChanged>()
            val clients = ClientModuleRegistry.Builder(definitions).apply {
                register(search, ClientModuleFactory {
                    object : ClientModule {
                        override fun render(frame: ModuleRenderFrame) {}
                        override fun input(event: ModuleInput): ModuleInputReply {
                            if (event is ModuleInput.FocusChanged) focus += event
                            return if (event is ModuleInput.PointerPressed) ModuleInputReply(focus = ModuleFocusRequest.TEXT)
                            else ModuleInputReply()
                        }
                    }
                })
            }.freeze()
            val session = LayoutSession(kind, definitions).also { it.resize(901, 601); it.setMode(LayoutMode.EDIT) }
            val field = session.addModule(definitions.find(search)!!)!!.contentBounds!!
            session.setMode(LayoutMode.USE)
            val tabs = CarriedContainerTabs(session)
            val placement = session.planCarriedContainerOpen(type = definitions.find(page.toString())!!)!!
            val view = session.activateCarriedContainer(placement)!!
            val id = tabs.activate(view.instanceId, CarriedAccessModel.State(1, 1, CarriedLocations.playerMain(0), 0,
                CarriedKind.EXTENSION, descriptor = descriptor))!!
            val store = LayoutStore(root.resolve(kind.name), registry = definitions)
            val content = ClientModuleHostContent(session, kind, definitions, clients, store,
                { _, _ -> error("no command") }, { true }, { true }, { true }, { false }, { _, _ -> UiSurface.MODULE })
            try {
                ClientModuleDispatcher.tick(listOf(content.runtime))
                lateinit var host: CarriedTabHost
                val titles = ModuleTitlePresentation()
                var withdrawals = 0
                fun owner(x: Double, y: Double) = UiSurfaceOrder.pointerOwner(x, y, buildList {
                    session.windowAt(x, y)?.displayBounds?.let { add(UiSurfaceHit(UiSurface.MODULE, it)) }
                    host.pageSurface.hoverSurface?.let(::add)
                    addAll(titles.hits)
                })
                host = CarriedTabHost(session, tabs, { LayoutPresentationPersistence(session, { null }, tabs) },
                    { UiRect(0.0, 0.0, 901.0, 601.0) }, { true }, { false }, { false }, { 0L }, { true },
                    ::owner, {}, {}, {}, {}, title = titles::title, onPagePress = content.runtime::blurOrdinary,
                    onHoverWithdrawn = { withdrawals++ })
                val surface = host.pageSurface
                val mirror = ClientDynamicSlots(1100)
                mirror.applyCarried(mapOf(id.token to stock), ItemStack.EMPTY)
                surface.reconcile(mirror, { _, reason -> error(reason.name) }, { _, _ -> error("unexpected relocation") })
                val area = view.contentBounds!!
                val x = area.right - 4
                val y = area.top + 6
                val base = surface.slots().associateWith(surface::rect)
                assertEquals(55, base.size)
                assertEquals("sort", surface.tooltip(x, y)?.string)
                assertEquals("open", surface.tooltip(x, y + 9)?.string)
                val viewport = area.copy(left = area.left - 26, width = area.width + 26)
                fun hover(px: Double, py: Double, gesture: Boolean = false, obstacles: List<UiRect> = emptyList(),
                          screen: UiRect = viewport, allowed: Boolean = true) {
                    surface.updateHover(px, py, screen, obstacles, allowed, gesture) { titles.title(it)?.bounds }
                    titles.update(listOf(view), screen, obstacles, px, py, !gesture, null, null, null, surface.frameExtension)
                }
                val tight = area.copy(height = area.height + 18)
                // Limit the lower rail to five cells, leaving 77 pixels for a usable outer title.
                hover(x, y, screen = tight, obstacles = listOf(UiRect(area.left + 130, area.bottom + 12, 1.0, 1.0)))
                assertEquals(area.bottom, surface.hoverSurface!!.bounds.top)
                assertEquals(area.bottom, titles.title(view.instanceId)!!.bounds.top)
                assertEquals(UiSurface.MODULE, owner(x, y))
                assertEquals("sort", surface.tooltip(x, y)?.string)
                // A narrow protection cut puts two opposing atlas strips in the same gap.
                // Each inner edge must use its own opaque texel, not the other's transparent fringe.
                val gap = UiRect(area.left + 130, area.bottom, 7.0, 4.0)
                hover(x, y, screen = tight, obstacles = listOf(gap))
                assertEquals(gap.left, surface.frameExtension!!.bounds.right)
                assertEquals(gap.right, titles.title(view.instanceId)!!.bounds.left)
                val trim = titles.replacementTrim(null)
                fun texel(px: Double): Pair<Int, Int> {
                    val py = area.bottom + 7.5
                    val tile = trim.single { it.rect.contains(px, py) }
                    return (tile.source.left + px - tile.rect.left).toInt() to
                        (tile.source.top + py - tile.rect.top).toInt()
                }
                assertEquals(18 to 16, texel(gap.left + 0.5))
                assertEquals(8 to 16, texel(gap.right - 0.5))
                assertTrue(trim.none { it.rect.intersects(gap) })
                hover(x, y, screen = area)
                assertNotNull(titles.title(view.instanceId)?.close)
                assertEquals("sort", surface.tooltip(x, y)?.string)
                hover(0.0, 0.0)
                withdrawals = 0
                hover(area.left + 3, y)
                val pane = requireNotNull(surface.hoverSurface).bounds
                assertEquals("toggle", surface.tooltip(pane.left + 4, y)?.string)
                hover(pane.left + 12, y)
                val upgrade = requireNotNull(surface.hoverSlotAt(pane.left + 12, y))
                assertEquals("upgrade0", upgrade.target.key)
                assertTrue(surface.isHoverSlot(upgrade))
                assertEquals(base, base.keys.associateWith(surface::rect))
                fun release(x: Double, y: Double) = surface.release(x, y, 0) { _, live ->
                    assertTrue(live())
                    port
                } || host.controls.release(x, y, 0)
                assertTrue(surface.press(pane.left + 4, y, 0))
                hover(0.0, 0.0)
                assertTrue(surface.wheel(pane.left + 12, y, -1.0))
                assertSame(upgrade, surface.hoverSlotAt(pane.left + 12, y))
                assertTrue(release(pane.left + 4, y))
                assertEquals(listOf("toggle"), submitted)
                assertTrue(surface.wheel(pane.left + 12, y, -1.0))
                assertEquals("upgrade1", surface.hoverSlotAt(pane.left + 12, y)?.target?.key)
                assertNull(surface.rect(upgrade))
                assertEquals(0, tabs.viewport(id)!!.row)
                assertTrue(surface.wheel(pane.left + 12, y, 1.0))
                val banner = pane.copy(top = pane.bottom - 14, height = 14.0)
                hover(pane.left + 12, y, gesture = true, obstacles = listOf(banner))
                assertEquals(view.instanceId, titles.redrawnTitleOwner)
                assertTrue(titles.replacementTrim(null).none { it.rect.intersects(pane) || it.rect.intersects(banner) })
                assertSame(upgrade, surface.hoverSlotAt(pane.left + 12, y))
                assertEquals(UiSurface.MODULE_HOVER, owner(pane.left + 12, y))
                hover(0.0, 0.0, gesture = true)
                assertTrue(upgrade in surface.slots())
                assertEquals(0, withdrawals)
                hover(pane.left + 12, y, gesture = true, allowed = false)
                assertEquals(1, withdrawals)
                assertNull(surface.rect(upgrade))
                hover(area.left + 3, y)
                hover(0.0, 0.0)
                assertNull(surface.hoverSurface)
                assertNull(titles.redrawnTitleOwner)
                assertNull(surface.rect(upgrade))
                assertEquals(base.keys, surface.slots())
                hover(area.left + 3, y)
                assertTrue(surface.press(pane.left + 4, y, 0))
                mirror.applyCarried(mapOf(id.token to stock.copy(generation = 2)), ItemStack.EMPTY)
                assertTrue(surface.reconcile(mirror, { _, reason -> error(reason.name) }, { _, _ -> error("unexpected relocation") }))
                assertTrue(release(pane.left + 4, y))
                assertFalse(upgrade.isActive)
                assertEquals(listOf("toggle"), submitted)
                assertTrue(content.press(field.left + 2, field.top + 2, 0) { false })
                content.release(field.left + 2, field.top + 2, 0, false, false) { false }
                assertTrue(content.runtime.hasTextFocus)
                assertTrue(surface.press(x, y, 0))
                assertFalse(content.runtime.hasTextFocus)
                assertEquals(ModuleInput.FocusChanged(ModuleFocus.NONE, ModuleFocusChange.ORDINARY), focus.last())
                host.controls.retire()
                session.resize(901, 601)
                surface.project()
                assertFalse(surface.hasCapture)
                assertTrue(release(x, y))
                assertNull(surface.hoverSurface)
                assertFalse(release(x, y))
                val track = area.right - 4
                assertTrue(surface.press(track, area.top + 34, 0))
                assertTrue(release(track, area.top + 34))
                assertEquals(0, tabs.viewport(id)!!.row, "clicking inside the thumb must not jump")
                assertTrue(surface.press(track, area.bottom - 1, 0))
                assertTrue(release(track, area.bottom - 1))
                assertEquals(3, tabs.viewport(id)!!.row)
                // The two projections share coordinates, never a real Slot, button or scroll position.
                val behind = requireNotNull(surface.slotAt(area.left + 9, area.top + 9))
                val second = session.activateCarriedContainer(session.planCarriedContainerOpen(type = view.type)!!)!!
                assertTrue(session.restoreModuleAt(second.instanceId, view.displayBounds!!.left, view.displayBounds!!.top))
                val secondPage = tabs.activate(second.instanceId, CarriedAccessModel.State(2, 2, CarriedLocations.playerMain(1), 0,
                    CarriedKind.EXTENSION, descriptor = descriptor))!!
                mirror.applyCarried(mapOf(id.token to stock.copy(generation = 2), secondPage.token to stock), ItemStack.EMPTY)
                surface.reconcile(mirror, { _, reason -> error(reason.name) }, { _, _ -> error("unexpected relocation") })
                val front = requireNotNull(surface.slotAt(area.left + 9, area.top + 9))
                assertNotSame(behind, front)
                assertEquals(second.instanceId, surface.windowOf(front))
                assertEquals(view.instanceId, surface.windowOf(behind))
                assertTrue(surface.wheel(area.left + 9, area.top + 9, -1.0))
                assertEquals(1, tabs.viewport(secondPage)!!.row)
                assertEquals(3, tabs.viewport(id)!!.row)
                assertTrue(surface.press(x, y, 0))
                assertTrue(session.activateWindow(view.instanceId))
                assertTrue(release(x, y), "the covered button must retire its own release")
                assertEquals(listOf("toggle"), submitted)
                assertSame(behind, surface.slotAt(area.left + 9, area.top + 9))
                assertTrue(session.setWindowPinned(second.instanceId, true))
                assertTrue(session.activateWindow(view.instanceId))
                val pinned = requireNotNull(surface.slotAt(area.left + 9, area.top + 9))
                assertEquals(second.instanceId, surface.windowOf(pinned))
                session.toggleWindowsHidden()
                assertNull(surface.slotAt(area.left + 9, area.top + 9))
                assertNull(surface.tooltip(x, y))
                assertFalse(surface.wheel(area.left + 9, area.top + 9, -1.0))
                session.toggleWindowsHidden()
                assertSame(pinned, surface.slotAt(area.left + 9, area.top + 9))
                assertTrue(surface.press(x, y, 0))
                host.controls.retireForHostClose()
                assertFalse(surface.hasCapture)
                assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0))
                assertFalse(ClientModuleInputRetirement.consumeMouseRelease(0))
                assertEquals(listOf("toggle"), submitted)
            } finally {
                content.close()
                session.close()
                ClientModuleInputRetirement.clear()
            }
        }
    }
}

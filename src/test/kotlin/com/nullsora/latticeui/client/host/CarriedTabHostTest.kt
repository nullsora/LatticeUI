package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.DisplayVariant
import com.nullsora.latticeui.api.FootprintSpec
import com.nullsora.latticeui.api.InstancePolicy
import com.nullsora.latticeui.api.ModuleDefinition
import com.nullsora.latticeui.api.ModuleGridSize
import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.client.carried.ClientCarriedContainers
import com.nullsora.latticeui.api.client.carried.ClientCarriedPresentation
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.client.rendering.InventorySlotDisplay
import com.nullsora.latticeui.client.rendering.ModuleTitleBars
import com.nullsora.latticeui.client.rendering.SharedOverlayRenderFrame
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction.OpenRequest
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.support.readCompiledClass
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerChest
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerOffhand
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import net.minecraft.core.component.DataComponents
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.DyeColor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW.*
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID
import sun.misc.Unsafe

/** Shared production host adapter and management/slot display seams, without a window or simulated stock. */
class CarriedTabHostTest {
    @TempDir lateinit var root: Path

    @Test fun `a source shortcut restores the original group and page atomically without ever toggling it`() = withNativeWidgetAudio {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
        val player = LocalPlayer::class.java.cast(unsafe.allocateInstance(LocalPlayer::class.java))
        val inventory = Inventory(player)
        Player::class.java.getDeclaredField("inventory").also { it.isAccessible = true }.set(player, inventory)
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val blue = ItemStack(Items.BLUE_SHULKER_BOX)
            screen.sources[playerMain(10)] = blue
            inventory.setItem(10, blue)
            val (_, second, target) = screen.openPair()
            val first = CarriedPageId(3, 101)
            val layout = screen.layout
            val tabs = screen.tabs
            layout.setMode(LayoutMode.EDIT)
            val plan = tabs.previewMove(CarriedContainerTabs.MoveSource.Page(first),
                CarriedContainerTabs.MoveDestination.Insert(target, 1))!!
            assertTrue(tabs.commitMove(plan, screen.persistence::saveCarriedTabEdit))
            layout.setMode(LayoutMode.USE)
            fun minimize() = assertTrue(layout.commitEdit({ screen.persistence.saveTarget(target) }) {
                layout.minimizeModule(target)
            })
            minimize()
            val host = screen.host
            val bar = HostTaskbar(layout, screen.panel, host, screen.persistence, { null }, { true },
                { true }, { true }, {}, {}, { error("unexpected close") }, { error(it) })
            bar.resize(1200, 818, true)
            val title = Component.translatable(layout.minimizedModuleViews.single().type.titleTranslationKey)
            assertEquals(title, bar.tooltip(9.0, 809.0), "no window number or page count on a multi-page group")
            assertEquals(first, tabs.group(target)?.current)
            assertEquals(Items.SHULKER_BOX, host.taskbarStack(target)?.item)
            assertTrue(host.firstSlots(46).isEmpty())
            assertTrue(host.collectionTokens().isEmpty())
            assertTrue(host.recipeMaterialTokens().isEmpty())
            val notices = mutableListOf<String>()
            fun shortcut(slot: Slot? = Slot(inventory, 10, 0, 0)) = host.sourceKey(player, slot, 40.0, 40.0, { true },
                { fail<Unit>("a minimized source must never be opened or closed here") }, { notices.add(it) })

            screen.busy = true
            assertFalse(shortcut())
            screen.busy = false
            screen.invalid = second.token
            assertTrue(shortcut())
            assertEquals("screen.latticeui.carried_tabs.source_changed", notices.single())
            screen.invalid = null
            layout.resize(40, 40)
            assertTrue(shortcut())
            assertEquals("screen.latticeui.carried_container.no_room", notices.last())
            layout.resize(1200, 800)
            val file = screen.store.presentationPath(screen.scope, screen.player, kind)
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { assertTrue(shortcut()) }
            }
            assertEquals(1, screen.failedEdits)
            assertEquals(target, layout.minimizedModuleViews.single().instanceId)
            assertEquals(first, tabs.group(target)?.current)
            assertEquals(2, tabs.accesses.size)
            screen.holding = true
            assertTrue(shortcut())
            assertTrue(layout.isModuleExpanded(target))
            assertEquals(second, tabs.group(target)?.current)
            assertEquals(playerMain(10), screen.persistence.presentations.single().selectedSource)
            assertEquals(0L, screen.persistence.presentations.single().minimizedOrder)
            assertEquals(listOf(102L), host.recipeMaterialTokens())
            assertEquals(73, host.firstSlots(46)[target])
            screen.invalid = second.token
            assertTrue(host.collectionTokens().isEmpty())
            assertTrue(host.recipeMaterialTokens().isEmpty())
            screen.invalid = null

            minimize()
            assertEquals(title, bar.tooltip(9.0, 809.0))
            assertEquals(second, tabs.group(target)?.current)
            assertEquals(Items.BLUE_SHULKER_BOX, host.taskbarStack(target)?.item)
            assertTrue(shortcut(null))
            val row = host.controls.popupView!!.rows.single().bounds
            assertTrue(host.controls.press(row.left + 1, row.top + 1, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(host.controls.release(row.left + 1, row.top + 1, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(layout.isModuleExpanded(target))
            assertEquals(listOf(second, first), tabs.groups.single().pages)
        }
    }

    @Test fun `both hosts can choose real chest and offhand sources with no menu slot and reject a changed source`() = withNativeWidgetAudio {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
        val player = LocalPlayer::class.java.cast(unsafe.allocateInstance(LocalPlayer::class.java))
        val inventory = Inventory(player)
        Player::class.java.getDeclaredField("inventory").also { it.isAccessible = true }.set(player, inventory)
        val module = "test:equipment_carried"
        val presentation = ResourceLocation.parse(module)
        val kinds = LayoutKind.entries.toSet()
        val builder = ModuleRegistry.Builder().apply {
            register(ModuleDefinition(module, module, kinds, InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("default", module, FootprintSpec.Fixed(ModuleGridSize(19, 8)))), carried = true))
        }
        ClientCarriedContainers.register(presentation, module, { address, stack ->
            (address == playerOffhand() && stack.`is`(Items.SHIELD)) ||
                (address == playerChest() && stack.`is`(Items.LEATHER_CHESTPLATE))
        }, mapOf(presentation to ClientCarriedPresentation(setOf("default")) { null }))
        for (kind in kinds) {
            inventory.setItem(40, ItemStack(Items.SHIELD))
            inventory.setItem(38, ItemStack(Items.LEATHER_CHESTPLATE))
            val layout = LayoutSession(kind, builder.freeze()).also { it.resize(900, 600) }
            val tabs = CarriedContainerTabs(layout)
            val store = LayoutPresentationPersistence(layout, { null }, tabs)
            val frame = SharedOverlayRenderFrame().takeIf { kind == LayoutKind.SHARED_OVERLAY }
            frame?.apply { begin(false); nativeSurface(); paintOverlay() }
            lateinit var host: CarriedTabHost
            host = CarriedTabHost(layout, tabs, { store }, { UiRect(0.0, 0.0, 900.0, 600.0) },
                enabled = { true }, editing = { false }, busy = { frame?.stockInputAllowed == false },
                retainPressDuringPaint = { frame?.awaitingPaint == true }, inputRevision = { 0L }, valid = { true },
                pointerOwner = { x, y -> UiSurface.POPUP.takeIf { host.controls.popupBounds?.contains(x, y) == true } },
                focus = { it.setFocused(true) }, close = {}, selected = {}, organized = {})
            val selected = mutableListOf<SourceAddress>()
            val notices = mutableListOf<String>()
            fun sourceKey(slot: Slot? = null) = host.sourceKey(player, slot, 200.0, 40.0, { true }, { selected += it }, { notices += it })
            fun choose(index: Int, paint: Boolean = true) {
                val bounds = host.controls.popupView!!.rows[index].bounds
                assertTrue(host.controls.press(bounds.left + 1, bounds.top + 1, GLFW_MOUSE_BUTTON_LEFT))
                frame?.apply {
                    begin(false)
                    nativeSurface()
                    assertNotNull(host.controls.popupBounds, "title geometry reads the popup before paintOverlay")
                    assertTrue(host.controls.hasPointerCapture)
                    if (paint) paintOverlay()
                }
                assertTrue(host.controls.release(bounds.left + 1, bounds.top + 1, GLFW_MOUSE_BUTTON_LEFT))
            }
            assertTrue(sourceKey())
            assertEquals(2, host.controls.popupView!!.rows.size)
            if (frame != null) {
                choose(0, paint = false)
                assertTrue(selected.isEmpty(), "release before the overlay is painted cannot open a source")
                frame.paintOverlay()
            }
            choose(0)
            assertEquals(listOf(playerOffhand()), selected)
            assertTrue(sourceKey())
            inventory.setItem(38, ItemStack(Items.LEATHER_CHESTPLATE)) // equal stack, different live source
            choose(1)
            assertEquals(listOf(playerOffhand()), selected)
            assertEquals(listOf("screen.latticeui.carried_tabs.source_changed"), notices)
            assertTrue(sourceKey())
            choose(1)
            assertEquals(listOf(playerOffhand(), playerChest()), selected)
            assertTrue(sourceKey(Slot(inventory, 40, 0, 0)), "a directly hovered source still bypasses the picker")
            assertNull(host.controls.popupBounds)
            assertEquals(playerOffhand(), selected.last())
        }
    }

    @Test fun `both layouts keep each opened or restored tab's own source appearance until retirement`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val red = ItemStack(Items.RED_SHULKER_BOX).apply { set(DataComponents.CUSTOM_NAME, Component.literal("红色物品")) }
            val blue = ItemStack(Items.BLUE_SHULKER_BOX)
            val redTint = DyeColor.RED.textureDiffuseColor or 0xFF000000.toInt()
            screen.sources[playerMain(9)] = red
            screen.sources[playerMain(10)] = blue
            val (box, _, target) = screen.openPair()
            // A new native slot update can arrive before the access invalidation, even before the first render.
            screen.sources[playerMain(9)] = ItemStack(Items.GREEN_SHULKER_BOX)
            val from = screen.bounds(box)
            val into = screen.bounds(target)
            val controls = screen.host.controls
            assertTrue(controls.press(from.left + 12, from.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controls.drag(into.left + 12, into.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controls.release(into.left + 12, into.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            fun pages(fixture: Fixture) = fixture.host.controls.rowsAt(-1.0, -1.0).single().tabs.map { it.page }
            val expectedItems = listOf(Items.RED_SHULKER_BOX, Items.BLUE_SHULKER_BOX)
            assertEquals(expectedItems, pages(screen).map { it.icon?.item })
            assertEquals(Component.literal("红色物品"), pages(screen).first().name)
            assertEquals(redTint, screen.host.shulkerColors()[target])
            assertEquals(listOf(Component.literal("红色物品"), Component.translatable("screen.latticeui.carried_tabs.close_hint")),
                controls.tooltipAt(into.left + 12, into.top + 4))

            val reopened = Fixture(kind)
            reopened.sources[playerMain(9)] = red.copy()
            reopened.sources[playerMain(10)] = blue.copy()
            val grants = listOf(State(110, 201, playerMain(9), 0, bankId = 0, epoch = 4),
                State(110, 202, playerMain(10), 0, bankId = 1, epoch = 4))
            val restored = reopened.transaction.prepareRestore(grants, reopened.sources::get, { true }).commit()
            assertEquals(grants, restored.grants)
            reopened.sources[playerMain(9)] = ItemStack(Items.GREEN_SHULKER_BOX)
            assertEquals(expectedItems, pages(reopened).map { it.icon?.item }, "a restored tab is not rebound to a replacement")
            assertEquals(redTint, reopened.host.shulkerColors().values.single())
        }
    }

    @Test fun `both layouts append through the single page gap and rebind display and collection only to the selected page`() {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val (box, red, target) = screen.openPair()
            val first = screen.bounds(box)
            val into = screen.bounds(target)
            val targetTitle = requireNotNull(screen.title(target))
            val appendX = targetTitle.tabBounds.right - 1
            val rowY = into.top + 4
            val controls = screen.host.controls
            assertEquals(listOf(101L, 102L), screen.host.collectionTokens())

            assertFalse(controls.ownsRow(appendX, rowY), "blank title space is not an existing tab")
            assertFalse(controls.press(appendX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertFalse(controls.release(appendX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            val groupCloseX = requireNotNull(targetTitle.close).left + 1
            assertFalse(controls.press(groupCloseX, rowY, GLFW_MOUSE_BUTTON_LEFT), "the whole-group close is not a page close")
            assertEquals(0, screen.savedCloses)
            assertEquals(LayoutMode.USE, screen.layout.mode)
            assertTrue(controls.press(first.left + 12, first.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            assertEquals(LayoutMode.USE, screen.layout.mode)
            assertTrue(controls.drag(appendX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertEquals(LayoutMode.EDIT, screen.layout.mode)
            assertEquals(box, screen.host.capturedGroupId)
            assertNotNull(controls.dropPreview)
            assertTrue(controls.release(appendX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertEquals(LayoutMode.USE, screen.layout.mode)
            assertFalse(screen.host.organizing)
            assertEquals(listOf(red, CarriedPageId(3, 101)), screen.tabs.groups.single().pages)
            assertEquals(listOf(101L), screen.host.collectionTokens())
            assertEquals(46, screen.host.firstSlots(46).getValue(target))

            val redCell = controls.rowsAt(-1.0, -1.0).single().tabs.single { it.page.id == red }.cell
            val redTabX = redCell.bounds.left + 4
            fun switch() {
                assertTrue(controls.press(redTabX, rowY, GLFW_MOUSE_BUTTON_LEFT))
                assertTrue(controls.release(redTabX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            }
            screen.busy = true
            switch()
            screen.busy = false
            screen.holding = true // Admission forbids organization, not a matching short page press.
            assertEquals(listOf(101L), screen.host.collectionTokens(), "a busy selection was consumed, not deferred")
            val displayFile = screen.store.presentationPath(screen.scope, screen.player, kind)
            FileChannel.open(displayFile.resolveSibling("${displayFile.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { switch() }
            }
            assertEquals(1, screen.failedEdits)
            assertEquals(listOf(101L), screen.host.collectionTokens(), "failed selection leaves the committed page active")
            assertEquals(playerMain(9), screen.store.carriedContainerPresentations(screen.layout).single().selectedSource)

            switch()
            assertEquals(LayoutMode.USE, screen.layout.mode)
            screen.holding = false
            val slots = InventorySlotDisplay(screen.layout.visibleModuleViews, screen.host.firstSlots(46))
            assertEquals(listOf(102L), screen.host.collectionTokens())
            assertNull(slots.rect(46))
            assertNotNull(slots.rect(46 + 27 + 26), "all 27 slots of the selected bank are presented")
            assertEquals(2, screen.tabs.accesses.size, "selection itself never revokes either access")
            assertEquals(playerMain(10), screen.store.carriedContainerPresentations(screen.layout).single().selectedSource)

            val closeX = redCell.close.left + 1
            assertTrue(controls.press(closeX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controls.release(redTabX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertNotNull(screen.tabs.page(red), "releasing outside the page X cannot close it")
            assertEquals(0, screen.savedCloses)
            assertTrue(controls.press(closeX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controls.release(closeX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertFalse(controls.release(closeX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertEquals(1, screen.savedCloses, "the host retires the access and saves exactly once")
            assertNull(screen.tabs.page(red))
            assertEquals(listOf(101L), screen.host.collectionTokens())
            assertEquals(into, screen.bounds(target))
            assertEquals(listOf(playerMain(9)), screen.store.carriedContainerPresentations(screen.layout).single().sources,
                "a closed member is no longer eligible for automatic presentation")
        }
    }

    @Test fun `both layouts move the whole group from the empty tail without capturing tabs or page closes`() {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val (box, _, target) = screen.openPair()
            val panel = screen.panel
            panel.syncGeometry(1200, 800)
            val from = screen.bounds(box)
            val into = screen.bounds(target)
            val title = requireNotNull(screen.title(target))
            val x = title.tabBounds.right - 1
            val y = title.bounds.top + 4
            val controls = screen.host.controls
            assertTrue(panel.pressTitle(title, x, y, 0))
            assertTrue(panel.mouseReleased(x, y, 0, title))
            assertEquals(LayoutMode.USE, screen.layout.mode)
            assertTrue(controls.press(from.left + 12, from.top + 4, 0))
            assertTrue(controls.drag(x, y, 0))
            assertTrue(controls.release(x, y, 0))
            val group = screen.tabs.groups.single()
            val cells = controls.rowsAt(-1.0, -1.0).single().tabs.map { it.cell }
            assertEquals(2, cells.size)
            for (cell in cells) {
                assertFalse(panel.pressTitle(title, cell.bounds.left + 1, y, 0))
                assertFalse(panel.pressTitle(title, cell.close.left + 1, y, 0))
            }
            assertTrue(panel.pressTitle(title, x, y, 0))
            val dx = from.left - into.left
            val dy = from.top - into.top
            assertTrue(panel.mouseDragged(x + dx, y + dy, 0))
            assertTrue(panel.ui.draggingModule)
            assertFalse(screen.host.organizing)
            assertTrue(panel.mouseReleased(x + dx, y + dy, 0))
            assertEquals(from, screen.bounds(target))
            assertEquals(group, screen.tabs.groups.single())
            assertEquals(LayoutMode.USE, screen.layout.mode)
        }
    }

    @Test fun `keyboard can open the shulker auxiliary panel from the real property editor after layout sync`() {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val (box) = screen.openPair()
            screen.panel.syncGeometry(1200, 800)
            val bounds = screen.bounds(box)
            val title = requireNotNull(screen.title(box))
            assertTrue(screen.panel.pressTitle(title, bounds.left + 3, bounds.top + 2, GLFW_MOUSE_BUTTON_RIGHT))
            assertTrue(screen.panel.mouseReleased(bounds.left + 3, bounds.top + 2, GLFW_MOUSE_BUTTON_RIGHT, title))
            screen.panel.syncGeometry(1200, 800)
            val organize = Component.translatable("screen.latticeui.carried_tabs.manage")
            repeat(screen.panel.inPlaceWidgets.size) {
                if (screen.panel.inPlaceWidgets.none { it.isFocused && it.message == organize }) {
                    assertTrue(screen.panel.keyPressed(GLFW_KEY_TAB, 0, GLFW_MOD_SHIFT))
                }
            }
            assertTrue(screen.panel.inPlaceWidgets.any { it.isFocused && it.message == organize })
            withNativeWidgetAudio { assertTrue(screen.panel.keyPressed(GLFW_KEY_ENTER, 0, 0)) }
            assertNotNull(screen.host.controls.popupBounds, "$kind Organize tabs button must have usable keyboard focus")
            assertTrue(screen.host.controls.narration.isFocused)
            assertTrue(screen.host.controls.keyPressed(GLFW_KEY_ESCAPE, 0, 0))
            assertNull(screen.host.controls.popupBounds)
            assertEquals(LayoutMode.USE, screen.layout.mode)
        }
    }

    @Test fun `both hosts dismiss properties on the first bar press without acting on entries blank space or gear`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val (first, _, second) = f.openPair()
            val bar = HostTaskbar(f.layout, f.panel, f.host, f.persistence, { null }, { true },
                { true }, { true }, {}, {}, { error("unexpected close") }, { error(it) })
            val route = HostPointerRoute(bar, f.panel, f.host, { _, _, _ -> false }, { _, _, _ -> false },
                { _, _, _ -> false })
            bar.resize(1200, 818, true)
            bar.minimize(second)
            for ((x, button) in listOf(9.0 to 0, 9.0 to 1, 600.0 to 0, 1191.0 to 0)) {
                f.panel.syncGeometry(1200, 800)
                val title = requireNotNull(f.title(first))
                val b = f.bounds(first)
                assertTrue(f.panel.pressTitle(title, b.left + 3, b.top + 2, 1))
                assertTrue(f.panel.mouseReleased(b.left + 3, b.top + 2, 1, title))
                assertTrue(f.panel.modulePanelOpen)
                ClientModuleInputRetirement.newMousePress(button)
                assertTrue(route.press(x, 809.0, button))
                assertFalse(f.panel.modulePanelOpen || f.panel.isOpen || bar.modal)
                assertEquals(LayoutMode.USE, f.layout.mode)
                assertEquals(second, f.layout.minimizedModuleViews.single().instanceId)
                assertTrue(route.release(10.0, 20.0, button) { assertTrue(f.panel.mouseReleased(10.0, 20.0, button)) })
                assertFalse(f.panel.hasPointerCapture || f.panel.awaitingRelease(button))
            }
        }
    }

    @Test fun `both hosts can switch carried windows with a held stack and retire the release outside the bar`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val (first, _, second) = f.openPair()
            val notices = mutableListOf<String>()
            val bar = HostTaskbar(f.layout, f.panel, f.host, f.persistence, { null }, { true },
                { !f.busy }, { !f.holding }, {}, {}, { error("unexpected close") }, notices::add)
            val route = HostPointerRoute(bar, f.panel, f.host, { _, _, _ -> false }, { _, _, _ -> false },
                { _, _, _ -> false })
            bar.resize(1200, 818, true)
            fun click(x: Double, y: Double, button: Int = 0) {
                ClientModuleInputRetirement.newMousePress(button)
                assertTrue(route.press(x, y, button))
                assertTrue(route.drag(10.0, 20.0, button) { error("not a panel drag") })
                assertTrue(route.release(10.0, 20.0, button) { error("not a panel release") })
                assertFalse(ClientModuleInputRetirement.isRetiredMouse(button))
            }
            try {
                f.holding = true
                bar.minimize(second)
                bar.minimize(first)
                assertEquals(listOf(second, first), f.layout.minimizedModuleViews.map { it.instanceId })
                assertTrue(f.host.collectionTokens().isEmpty())
                click(500.0, 809.0)
                f.busy = true
                click(9.0, 809.0)
                assertEquals(2, f.layout.minimizedModuleViews.size)
                f.busy = false
                click(9.0, 809.0)
                assertTrue(f.layout.isModuleExpanded(second))
                assertFalse(f.layout.isModuleExpanded(first))
                assertEquals(listOf(102L), f.host.collectionTokens())
                click(9.0, 809.0, 1)
                click(9.0, 770.0)
                assertEquals(listOf("screen.latticeui.taskbar.empty_hand"), notices)
                f.holding = false
                click(9.0, 809.0, 1)
                click(9.0, 770.0)
                assertTrue(bar.modal)
                assertTrue(bar.key(GLFW_KEY_ESCAPE, 1))
                assertTrue(ClientModuleInputRetirement.consumeKeyRelease(GLFW_KEY_ESCAPE, 1))
                assertFalse(bar.modal)
                assertEquals(first, f.layout.minimizedModuleViews.single().instanceId)
                click(9.0, 809.0, 1)
                click(9.0, 770.0)
                click(100.0, 100.0)
                assertFalse(bar.modal)
                assertTrue(f.layout.isModuleExpanded(first))
                assertEquals(listOf(101L, 102L), f.host.collectionTokens())
            } finally { ClientModuleInputRetirement.clear() }
        }
    }

    @Test fun `actual native hosts use the tested adapter for slots collection and matching release`() {
        val client = "com/nullsora/latticeui/client/"
        val host = "${client}host/CarriedTabHost"
        val controls = "${client}host/HostPointerRoute"
        assertTrue(readCompiledClass(controls).methods.single { it.name == "release" }
            .instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == "${client}interaction/CarriedTabControls" && it.name == "release"
            })
        for ((type, release) in listOf("LatticeInventoryScreen" to "preModuleRelease", "SharedOverlayHost" to "mouseReleased")) {
            val screen = readCompiledClass("${client}host/$type")
            val calls = screen.methods.associate { it.name to it.instructions.filterIsInstance<MethodInsnNode>() }
            assertTrue(calls.getValue("refreshDisplay").any { it.owner == host && it.name == "firstSlots" })
            assertTrue(calls.values.flatten().any { it.owner == host && it.name == "collectionTokens" })
            val releaseCalls = calls.filterKeys { it.startsWith(release) }.values.single { calls ->
                calls.any { it.owner == controls && it.name == "release" }
            }
            val tabRelease = releaseCalls.indexOfFirst { it.owner == controls && it.name == "release" }
            val geometry = releaseCalls.indexOfFirst { it.name.startsWith(if (type == "SharedOverlayHost") "synchronizeGeometry" else "syncGeometry") }
            assertTrue(geometry in 0 until tabRelease, "$type must reconcile geometry before consuming a tab release")
            if (type == "LatticeInventoryScreen") {
                val refresh = calls.getValue("refreshDisplay")
                val retire = refresh.indexOfFirst { it.name == "cancelNativeGesture" }
                val discard = refresh.indexOfFirst { it.name == "cancelNativeCallbacks" }
                assertTrue(retire in 0 until discard, "Retire the busy press before discarding its deferred native release")
            } else {
                assertTrue(calls.getValue("carriedTabKeyboardAvailable").any { it.name == "nativeRecipeSearchFocused" })
                assertTrue(calls.getValue("nativeRecipeKeyRoute").any { it.name == "nativeRecipeSearchFocused" })
                val keyRoute = calls.getValue("keyPressedAttached")
                assertTrue(keyRoute.indexOfFirst { it.name == "nativeRecipeSearchFocused" } in
                    0 until keyRoute.indexOfFirst { it.name == "carriedTabKey" })
                assertTrue(calls.getValue("pressCarriedTab").any { it.name == "clearNativeRecipeSearchFocus" })
                assertTrue(calls.getValue("mousePressedAttached").any { it.name == "clearNativeRecipeSearchFocus" })
            }
        }
    }

    private inner class Fixture(kind: LayoutKind) {
        val store = LayoutStore(root)
        val scope = LayoutEnvironment.multiplayer("${kind.name.lowercase()}.example")
        val player = UUID(0, 26)
        val layout = store.open(scope, kind, playerId = player)
            .also { it.resize(1200, 800) }
        val tabs = CarriedContainerTabs(layout)
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
        val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
        var busy = false
        var invalid: Long? = null
        var holding = false
        var failedEdits = 0
        var savedCloses = 0
        val sources = mutableMapOf<SourceAddress, ItemStack>()
        val panel: ManagementPanel = ManagementPanel(layout, {}, {}, inputFont = { null },
            carriedPageCount = { tabs.group(it)?.pages?.size ?: 0 },
            organizeCarriedTabs = { host.controls.openAuxiliary(it) })
        val host: CarriedTabHost = CarriedTabHost(layout, tabs, { persistence },
            viewport = { UiRect(0.0, 0.0, 1200.0, 800.0) },
            enabled = { true }, editing = { panel.modulesEditable },
            busy = { busy || panel.hasPointerCapture || layout.hasInputConsumption },
            inputRevision = { panel.ui.inputRevision }, valid = { it.token != invalid },
            pointerOwner = ::owner, focus = { it.setFocused(true) },
            close = ::closePage, selected = {}, organized = { if (!it) failedEdits++ }, title = ::title,
            canOrganize = { !busy && !holding }, organizingChanged = panel.ui::tabOrganization)

        private fun closePage(page: CarriedPageId) {
            assertTrue(transaction.retire(listOf(page), true) { _, _ -> false })
            host.controls.retire() // Mirrors the real hosts' synchronous display retirement.
            assertTrue(persistence.saveAfterCarriedAction())
            savedCloses++
        }

        fun bounds(id: String) = layout.visibleModuleViews.single { it.instanceId == id }.displayBounds!!

        private fun titles() = ModuleTitleBars.project(layout.visibleModuleViews, UiRect(0.0, 0.0, 1200.0, 800.0),
            emptyList(), -1.0, -1.0, canHover = false).titles
        fun title(id: String) = titles().firstOrNull { it.instanceId == id }

        private fun owner(x: Double, y: Double): UiSurface? = UiSurfaceOrder.pointerOwner(x, y,
            layout.visibleModuleViews.mapNotNull { it.displayBounds?.let { bounds -> UiSurfaceHit(UiSurface.MODULE, bounds) } } +
                titles().flatMap { it.hits() } +
                panel.surfaceHits + listOfNotNull(host.controls.popupBounds?.let { UiSurfaceHit(UiSurface.POPUP, it) }))

        fun openPair(): Triple<String, CarriedPageId, String> = withNativeWidgetAudio {
            fun open(token: Long, bank: Int): String {
                val grant = State(token, token, playerMain(bank + 9), 0, bankId = bank, epoch = 3)
                val source = sources.getOrPut(grant.source) { ItemStack(Items.SHULKER_BOX) }
                val request = OpenRequest(token, grant.source, source.copy(), grant.kind,
                    requireNotNull(layout.planCarriedContainerOpen(true)))
                val prepared = requireNotNull(transaction.prepareOpen(grant, sources::get, { request }, { true }) {
                    fail<Unit>("opening a tab fixture should fit")
                })
                assertTrue(prepared.commit())
                assertTrue(persistence.rememberOpen(grant))
                return requireNotNull(tabs.groupForPage(CarriedPageId(grant.epoch, grant.token))).instanceId
            }
            val first = open(101, 0)
            Triple(first, CarriedPageId(3, 102), open(102, 1))
        }
    }
}

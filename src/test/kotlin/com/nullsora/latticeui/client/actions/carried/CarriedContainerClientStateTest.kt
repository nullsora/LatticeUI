package com.nullsora.latticeui.client.actions.carried

import com.nullsora.latticeui.client.actions.HostActionQueue
import com.nullsora.latticeui.client.actions.HostOwnerIdentity
import com.nullsora.latticeui.client.actions.ClientHostInteraction
import com.nullsora.latticeui.client.actions.ClientActionTransport
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.host.CarriedScreenAccess
import com.nullsora.latticeui.client.host.HostTaskbar
import com.nullsora.latticeui.client.host.LatticeInventoryScreen
import com.nullsora.latticeui.client.rendering.ModuleTitleBars
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.client.support.withReadOnlyFile

import com.nullsora.latticeui.client.LatticeUIClientEvents
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.layout.CarriedContainerPosition
import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.layout.CarriedContainerPlacement
import com.nullsora.latticeui.layout.GridOffset
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModulePresentation
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.layout.WindowOrder
import com.nullsora.latticeui.mixin.MenuSlotAccess
import com.nullsora.latticeui.shared.actions.ActionRequest
import com.nullsora.latticeui.shared.actions.CarriedBankSnapshot
import com.nullsora.latticeui.shared.actions.CarriedStockSnapshot
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import com.nullsora.latticeui.shared.actions.HostCommandModel
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import com.nullsora.latticeui.shared.carried.RestoreScope
import com.nullsora.latticeui.shared.carried.RestoreScope.SHARED_OVERLAY
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.menu.CarriedContainerSlots
import com.nullsora.latticeui.shared.menu.MenuState
import com.nullsora.latticeui.shared.menu.NativeMenuAccess
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertNotSame
import net.minecraft.client.ClientRecipeBook
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.chat.Component
import net.minecraft.stats.StatsCounter
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Abilities
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerListener
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.GameType
import net.minecraft.world.level.Level
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.minecraft.network.Connection
import net.minecraft.network.protocol.PacketFlow
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import sun.misc.Unsafe
import java.lang.reflect.Proxy
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID

class CarriedContainerClientStateTest {
    @TempDir lateinit var root: Path

    /** Real backpack, menu, request binding and pointer routes. JUnit has no native Screen mixin. */
    private class Backpack(host: ReadyHost, layout: LayoutSession) {
        private val client = Minecraft.getInstance()
        val player = requireNotNull(client.player)
        val menu: InventoryMenu = object : InventoryMenu(player.inventory, false, player), CarriedContainerSlots, MenuSlotAccess by host.menu {
            val state = MenuState()
            override fun `latticeui$carriedAccess`() = state
        }
        val screen: LatticeInventoryScreen
        var dragging = false
        fun set(field: String, value: Any) =
            LatticeInventoryScreen::class.java.getDeclaredField(field).apply { isAccessible = true }.set(screen, value)
        fun call(name: String): Any? =
            LatticeInventoryScreen::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(screen)
        val bar get() = call("getTaskbar") as HostTaskbar

        init {
            Player::class.java.getDeclaredField("inventoryMenu").apply { isAccessible = true }.set(player, menu)
            player.containerMenu = menu
            screen = LatticeInventoryScreen(player)
            client.screen = screen
            Screen::class.java.getDeclaredField("minecraft").apply { isAccessible = true }.set(screen, client)
            screen.width = 900
            screen.height = 600
            set("session", layout)
            set("store", host.store)
            set("layoutScope", host.scope)
            set("openedConnection", host.connection)
            set("openedPlayerId", player.uuid)
            set("stockSurfaceVisible", true)
            val bridge = CarriedScreenAccess::class.java
            set("nativeBridge\$delegate", lazyOf(Proxy.newProxyInstance(bridge.classLoader, arrayOf(bridge)) { _, method, _ ->
                when (method.name) {
                    "latticeui\$sharedGestureActive" -> dragging
                    "latticeui\$cancelSharedGesture" -> { dragging = false; null }
                    else -> error("unexpected native call: ${method.name}")
                }
            }))
            CarriedContainerClientState.enterLayoutScope(host.scope)
            CarriedContainerClientState.attach(screen.carriedView)
        }
    }

    @Test
    fun `real backpack preserves native quick craft through panel and middle title presses in either release order`() =
        readyFixture(seed = false) { host ->
            val layout = host.openBackpackLayout()
            val id = layout.visibleModuleViews.first { ModuleTitleDisplay.ALWAYS in layout.titleDisplays(it.instanceId) }.instanceId
            layout.setMode(LayoutMode.EDIT)
            layout.setTitleDisplay(id, ModuleTitleDisplay.ALWAYS)
            layout.setMode(LayoutMode.USE)
            val backpack = Backpack(host, layout)
            val screen = backpack.screen
            backpack.set("savedRestoreQueried", true)
            val panel = backpack.call("getPanel") as ManagementPanel
            panel.toggleOpen()
            panel.rebuild(900, 600) { it }
            val blank = requireNotNull(panel.pointerBounds)
            val title = ModuleTitleBars.project(layout.visibleModuleViews, UiRect(0.0, 0.0, 900.0, 600.0),
                panel.surfaceHits.map { it.bounds }, -1.0, -1.0, canHover = false).titles
                .first { it.instanceId == id }.visibleBounds.first()
            screen.menu.carried = ItemStack(Items.STONE, 8)
            for ((target, button) in listOf(blank to 1, title to 2)) {
                val x = target.left + 0.5
                val y = target.top + 0.5
                for (first in listOf(true, false)) {
                    ClientModuleInputRetirement.newMousePress(0)
                    assertTrue(screen.nativePress(0) { backpack.dragging = true; true })
                    ClientModuleInputRetirement.newMousePress(button)
                    assertTrue(screen.preModulePress(x, y, button))
                    assertTrue(ClientModuleInputRetirement.isRetiredMouse(button))
                    assertFalse(panel.hasPointerCapture)
                    var releases = 0
                    for (released in if (first) listOf(0, button) else listOf(button, 0)) {
                        if (released == button) assertTrue(screen.preModuleRelease(x, y, button))
                        else {
                            assertFalse(screen.preModuleRelease(x, y, 0))
                            assertTrue(screen.nativeRelease(0) { backpack.dragging = false; releases++; true })
                        }
                    }
                    assertEquals(1, releases)
                    assertTrue(screen.carriedView.maySubmitCommand())
                    assertEquals(8, screen.menu.carried.count)
                }
            }
            assertTrue(screen.preModulePress(blank.left + 1, blank.top + 1, 1))
            assertTrue(panel.hasPointerCapture)
            assertTrue(screen.preModuleRelease(blank.left + 1, blank.top + 1, 1))
            assertFalse(panel.hasPointerCapture)
        }

    @Test
    fun `real backpack focuses only an expanded background icon before reversed SavedState and blocks through BatchReady stock`() =
        readyFixture(seed = false) { host ->
            val records = (0..1).map { i ->
                CarriedGroupPresentation(playerMain(9 + i), CarriedContainerPresentation(host.type,
                    CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(2 + 24 * i, 4)), "default",
                    window = WindowOrder(40L + i, 50L + i)))
            }
            assertTrue(host.store.saveCarriedContainerPresentations(host.openBackpackLayout(), records))
            val layout = host.openBackpackLayout()
            val minimized = layout.visibleModuleViews.first().instanceId
            assertTrue(layout.minimizeModule(minimized))
            val initial = requireNotNull(layout.activeWindowId)
            val target = layout.visibleModuleViews.first { it.instanceId != initial }.instanceId
            val backpack = Backpack(host, layout)
            val screen = backpack.screen
            val view = screen.carriedView
            val bar = backpack.bar
            val menu = screen.menu
            val cursor = ItemStack(Items.STONE, 8)
            menu.carried = cursor
            fun icons() = layout.taskbarModuleViews.map { it.instanceId }
            fun press(id: String, button: Int = 0) {
                bar.resize(900, 618, true)
                val order = icons()
                val index = order.indexOf(id)
                require(index >= 0)
                val x = 450.0 - 9 * order.size + 18 * index + 9
                ClientModuleInputRetirement.newMousePress(button)
                assertTrue(screen.preModulePress(x, 609.0, button))
                assertFalse(bar.modal)
                assertTrue(screen.preModuleRelease(x, 609.0, button))
            }
            val originalIcons = icons()
            backpack.call("restoreSavedContainers")
            val binding = host.wire.filterIsInstance<HostCommandModel.Bind>().single()
            assertTrue(view.interactions.busy)
            press(target)
            assertEquals(initial, layout.activeWindowId)
            CarriedContainerClientState.acceptCommandBinding(HostCommandModel.Bound(binding.attach, 91, 0), host.connection)
            val request = host.wire.filterIsInstance<CarriedAccessModel.SavedRestore>().single()
            assertTrue(CarriedContainerClientState.awaitingSavedCatalog(view, request.requestId))
            assertFalse(CarriedContainerClientState.awaitingSavedCatalog(view, request.requestId + 1))
            assertFalse(view.interactions.busy || view.interactions.waitingStock)
            assertTrue(CarriedContainerClientState.awaitingOpen && CarriedContainerClientState.awaitingRestore)
            assertFalse(CarriedContainerClientState.maySendVanillaClick || view.maySubmitCommand())
            assertTrue(screen.nativeInput { error("inventory must remain blocked") })
            view.interactions.afterIntents {
                assertTrue(view.interactions.busy)
                press(target)
                assertEquals(initial, layout.activeWindowId, "even a draining FIFO blocks focus")
            }
            backpack.dragging = true
            press(target)
            assertEquals(initial, layout.activeWindowId)
            backpack.dragging = false
            assertTrue(CarriedContainerClientState.beginClosing(887))
            press(target)
            assertEquals(initial, layout.activeWindowId)
            CarriedContainerClientState.closed(887)
            press(target, 1)
            assertEquals(initial, layout.activeWindowId)
            press(initial)
            press(minimized)
            assertEquals(initial, layout.activeWindowId)
            assertEquals(listOf(minimized), layout.minimizedModuleViews.map { it.instanceId })
            press(target)
            assertEquals(target, layout.activeWindowId)
            assertEquals(originalIcons, icons())
            assertTrue(menu.carried === cursor)
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            assertFalse(view.maySubmitCommand())

            // The wire has a single atomic catalog, not one delivery per restored group.
            val results = records.mapIndexed { i, record ->
                backpack.player.inventory.setItem(record.selectedSource.position, ItemStack(Items.SHULKER_BOX))
                CarriedAccessModel.SavedRestoreResult(record.selectedSource, 901L + i, 0, CarriedKind.SHULKER, i)
            }.reversed()
            val reply = CarriedAccessModel.SavedState(request.requestId, results, 92, menu.containerId)
            CarriedContainerClientState.acceptSaved(reply, host.connection)
            val groups = backpack.call("getPageGroups") as CarriedContainerTabs
            val restored = records.map { record ->
                requireNotNull(groups.groupForPage(requireNotNull(groups.pageForSource(record.selectedSource)))).instanceId
            }
            assertEquals(originalIcons + restored, icons())
            assertEquals(restored + target, layout.visibleModuleViews.takeLast(3).map { it.instanceId })
            assertEquals(target, layout.activeWindowId)
            assertEquals(CarriedAccessModel.BatchReady(request.requestId, results.map { it.token }, menu.containerId, reply.epoch),
                host.wire.filterIsInstance<CarriedAccessModel.BatchReady>().single())
            assertFalse(CarriedContainerClientState.awaitingSavedCatalog(view, request.requestId))
            assertFalse(CarriedContainerClientState.awaitingRestore)
            assertTrue(view.interactions.waitingStock)
            press(initial)
            assertEquals(target, layout.activeWindowId)
            assertFalse(view.maySubmitCommand())
            val stock = CarriedStockSnapshot(reply.epoch, 1, cursor, results.map {
                CarriedBankSnapshot(it.token, it.bankId, List(27) { ItemStack.EMPTY })
            }, List(41) { backpack.player.inventory.getItem(it).copy() }, backpack.player.uuid)
            CarriedContainerClientState.acceptSnapshot(HostStockReceipt(menu.containerId, 0, 0, menu.stateId, stock), host.connection)
            assertFalse(view.interactions.busy || view.interactions.waitingStock)
            assertTrue(view.maySubmitCommand())
            assertEquals(target, layout.activeWindowId)
        }

    @Test
    fun `native menu replacement retains displayed inventory pages without accepting old receipts`() {
        for (matchingDestination in listOf(true, false)) readyFixture(seed = false) { host ->
            val client = Minecraft.getInstance()
            val backpack = Backpack(host, host.layout)
            val player = backpack.player
            val screen = backpack.screen
            val grants = (0..2).map { i ->
                val grant = host.grant.copy(containerId = screen.menu.containerId, source = playerMain(9 + i),
                    requestId = host.grant.requestId + i, token = host.grant.token + i, bankId = i)
                val source = ItemStack(Items.SHULKER_BOX)
                player.inventory.setItem(grant.source.position, source)
                backpack.set("pendingCarriedContainerOpen", CarriedPresentationTransaction.OpenRequest(grant.requestId,
                    grant.source, source.copy(), grant.kind, requireNotNull(host.layout.planCarriedContainerOpen(type = host.type))))
                assertTrue(CarriedContainerClientState.openRequested(grant.requestId))
                assertTrue(CarriedContainerClientState.hostRequestSent(screen.carriedView, grant.requestId))
                CarriedContainerClientState.accept(grant, host.connection)
                assertTrue(CarriedContainerClientState.isReadyPage(grant))
                grant
            }
            player.inventory.setItem(11, ItemStack.EMPTY)
            val next = object : AbstractContainerScreen<FixtureMenu>(host.menu, player.inventory, Component.empty()) {
                override fun renderBg(gui: GuiGraphics, partialTick: Float, mouseX: Int, mouseY: Int) = Unit
            }
            // NeoForge installs the destination Menu before calling setScreen.
            player.containerMenu = if (matchingDestination) next.menu else FixtureMenu() // same ID, different Menu
            val window = Minecraft::class.java.getDeclaredField("window").apply { isAccessible = true }
            val previous = window.get(client)
            window.set(client, host.unsafe.allocateInstance(window.type))
            try {
                NativeScreenLifecycle.removing(screen, next) {
                    assertFalse(screen.mayAcceptCarriedContainerState())
                    screen.removed()
                }
            } finally { window.set(client, previous) }
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            val retained = if (matchingDestination) grants.take(2) else emptyList()
            assertEquals(grants.map { CarriedAccessModel.Close(it.token, it in retained, it.containerId, it.epoch) },
                host.wire.filterIsInstance<CarriedAccessModel.Close>())
            assertEquals(retained.map { it.source }.toSet(),
                host.store.carriedContainerPresentations(host.openLayout()).flatMap { it.sources }.toSet())
        }
    }

    @Test
    fun `mode views share the native crafting result without any carried grant or resync`() = readyFixture(seed = false) {
        val client = Minecraft.getInstance()
        val player = client.player as FixturePlayer
        val mode = requireNotNull(client.gameMode)
        val menu = player.inventoryMenu
        val result = menu.getSlot(0)
        result.set(ItemStack(Items.OAK_PLANKS, 4))
        val thread = Minecraft::class.java.getDeclaredField("gameThread").also { it.isAccessible = true }
        val previous = thread.get(client)
        thread.set(client, Thread.currentThread())
        try {
            // Use real menus and the production removal guard, without initializing the GPU screens.
            val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
            fun <T : AbstractContainerScreen<*>> view(type: Class<T>, native: AbstractContainerMenu) =
                type.cast(unsafe.allocateInstance(type)).also { screen ->
                    AbstractContainerScreen::class.java.getDeclaredField("menu").apply { isAccessible = true }.set(screen, native)
                }
            val host = view(LatticeInventoryScreen::class.java, menu)
            val vanilla = view(InventoryScreen::class.java, menu)
            val fresh = view(LatticeInventoryScreen::class.java, menu)
            val picker = view(CreativeModeInventoryScreen::class.java, CreativeModeInventoryScreen.ItemPickerMenu(player))
            fun leave(from: AbstractContainerScreen<*>, to: AbstractContainerScreen<*>?) {
                client.screen = from
                NativeScreenLifecycle.removing(from, to) {
                    if (!NativeScreenLifecycle.preservesMenuOnRemoval(from, menu, player)) menu.removed(player)
                }
                assertFalse(NativeScreenLifecycle.preservesMenuOnRemoval(from, menu, player))
            }
            for (splitPackets in listOf(false, true)) {
                player.spectatorInfo = true
                if (!splitPackets) mode.setLocalMode(GameType.SPECTATOR)
                else assertEquals(GameType.SURVIVAL, mode.playerMode)
                leave(host, vanilla)
                assertEquals(4, result.item.count, "PlayerInfo can precede the local mode packet")
                if (splitPackets) mode.setLocalMode(GameType.SPECTATOR)
                player.spectatorInfo = false
                mode.setLocalMode(GameType.SURVIVAL)
                leave(vanilla, fresh)
                assertEquals(4, result.item.count)
            }
            mode.setLocalMode(GameType.CREATIVE)
            mode.setLocalMode(GameType.SURVIVAL)
            leave(host, fresh)
            assertEquals(4, result.item.count)
            mode.setLocalMode(GameType.CREATIVE)
            player.containerMenu = picker.menu
            leave(host, picker)
            assertEquals(4, result.item.count)
            player.containerMenu = menu
            leave(host, null)
            assertTrue(result.item.isEmpty)
        } finally { thread.set(client, previous) }
    }

    @Test
    fun `only watched creative attachment echoes are skipped while other listeners and later edits see native deltas`() =
        readyFixture(seed = false) { host ->
            val player = requireNotNull(Minecraft.getInstance().player)
            val menu = player.inventoryMenu
            val other = mutableListOf<Int>()
            val creative = mutableListOf<Int>()
            fun observer(events: MutableList<Int>) = object : ContainerListener {
                override fun slotChanged(menu: AbstractContainerMenu, index: Int, stack: ItemStack) {
                    if (!CreativeSourceBaseline.initialEcho(this, menu, index)) events += index
                }
                override fun dataChanged(menu: AbstractContainerMenu, index: Int, value: Int) = Unit
            }
            menu.addSlotListener(observer(other))
            val picker = observer(creative)
            fun attach() = CreativeSourceBaseline.attach(menu, picker) { menu.addSlotListener(picker) }
            player.inventory.setItem(9, ItemStack(Items.SHULKER_BOX))
            attach()
            assertEquals(listOf(9), creative, "no previous access: unchanged native listener attachment")
            menu.removeSlotListener(picker)
            CreativeSourceBaseline.accept(1L shl 9, host.connection)
            player.inventory.setItem(9, ItemStack(Items.BLUE_SHULKER_BOX))
            player.inventory.setItem(10, ItemStack(Items.STONE))
            attach()
            assertEquals(listOf(9, 9, 10), other)
            assertEquals(listOf(9, 10), creative)
            player.inventory.setItem(9, ItemStack.EMPTY)
            menu.broadcastChanges()
            assertEquals(listOf(9, 10, 9), creative)
            menu.removeSlotListener(picker)
            CreativeSourceBaseline.accept(0, host.connection)
            player.inventory.setItem(9, ItemStack(Items.SHULKER_BOX))
            attach()
            assertEquals(listOf(9, 10, 9, 9), creative)
        }

    @Test
    fun `mode packet retires displayed mirrors without sending an explicit preference cancellation`() {
        for (mode in listOf(GameType.CREATIVE, GameType.SPECTATOR)) readyFixture { host ->
            host.open()
            host.stock()
            if (mode == GameType.SPECTATOR) assertTrue(host.layout.minimizeModule(host.tabs.groups.single().instanceId))
            val gameMode = requireNotNull(Minecraft.getInstance().gameMode)
            gameMode.setLocalMode(mode)
            NativeScreenLifecycle.gameModeChanged(host.connection)
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            assertTrue(host.layout.minimizedModuleViews.isEmpty())
            assertTrue(NativeMenuAccess.externalSlots(host.menu).isEmpty())
            assertFalse(NativeMenuAccess.ownsInteractions(host.menu))
            assertTrue(host.wire.none { it is CarriedAccessModel.Close || it is CarriedAccessModel.CancelRestore })
            gameMode.setLocalMode(GameType.SURVIVAL)
            host.stock(revision = 2)
            assertFalse(CarriedContainerClientState.ownsPage(host.grant))
            assertEquals(listOf(host.grant.source), host.persistence.presentations.single().sources)
        }
    }

    @Test
    fun `a tentative manual Open cannot settle as an offscreen restore`() = readyFixture { host ->
        host.open()
        // Simulate an unexpected layout change despite the host's pending input barrier.
        assertTrue(host.layout.minimizeModule(host.tabs.groups.single().instanceId))
        host.stock()
        assertEquals(1, host.failed)
        assertEquals(0, host.resolved)
        assertTrue(host.layout.minimizedModuleViews.isEmpty())
        assertTrue(host.tabs.accesses.isEmpty())
        assertFalse(CarriedContainerClientState.ownsPage(host.grant))
        assertEquals(host.preference, host.persistence.recentlyClosed(host.type))
    }

    @Test
    fun `minimized pages retain exact authorization but never participate before Ready or after revocation`() = readyFixture { host ->
        host.open()
        val id = host.tabs.groups.single().instanceId
        fun scope() = host.tabs.eligibleTokens(true, CarriedContainerClientState::isReadyPage)
        assertTrue(scope().isEmpty())
        assertFalse(CarriedContainerClientState.isReadyPage(host.grant))
        host.stock()
        assertFalse(CarriedContainerClientState.isReadyPage(host.grant.copy()))
        assertEquals(listOf(host.grant.token), scope())
        assertTrue(host.layout.minimizeModule(id))
        assertTrue(scope().isEmpty())
        assertEquals(listOf(host.grant.token), CarriedContainerClientState.readyTokens(host.grant.containerId))
        assertTrue(CarriedContainerClientState.isReadyPage(host.grant))
        assertFalse(CarriedContainerClientState.mayActivateBatchGrant(host.grant.copy(token = 9876L, bankId = 2)))
        assertTrue(host.layout.restoreModule(id))
        assertEquals(listOf(host.grant.token), scope())
        assertTrue(host.layout.minimizeModule(id))
        assertTrue(host.wire.none { it is CarriedAccessModel.Close })
        CarriedContainerClientState.accept(host.grant.copy(requestId = 0, status = 5), host.connection)
        assertFalse(CarriedContainerClientState.isReadyPage(host.grant))
        assertTrue(host.layout.minimizedModuleViews.isEmpty())
        assertTrue(host.tabs.accesses.isEmpty())
        assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
    }

    @Test
    fun `preferred Open commits once after exact authoritative stock and before the FIFO releases input`() = readyFixture { host ->
        host.open()
        assertTrue(CarriedContainerClientState.ownsPage(host.grant))
        assertFalse(CarriedContainerClientState.ownsPage(host.grant.copy()))
        var ran = 0
        host.interactions.afterIntents {
            assertNull(host.persistence.recentlyClosed(host.type))
            assertEquals(listOf(host.grant.token), CarriedContainerClientState.readyTokens)
            assertEquals(1, host.resolved)
            assertTrue(NativeMenuAccess.externalSlots(host.menu).first().item.`is`(Items.STONE))
            ran++
        }
        host.stock(bankId = host.grant.bankId + 1)
        host.stock(bankId = null)
        host.stock(epoch = host.grant.epoch + 1)
        host.stock(revision = 0, sequence = 1)
        assertEquals(0, ran)
        assertEquals(host.preference, host.persistence.recentlyClosed(host.type))
        assertTrue(CarriedContainerClientState.awaitingOpen)
        host.stock()
        host.stock()
        assertEquals(1, ran)
        assertEquals(1, host.resolved)
        assertEquals(listOf(host.grant.source), host.persistence.presentations.single().sources)
        assertFalse(CarriedContainerClientState.awaitingOpen)
        assertFalse(host.interactions.waitingStock)
    }

    @Test
    fun `Ready rejection rolls back the original presentation without consuming preference or remembering idle`() = readyFixture { host ->
        host.open()
        var replayed = false
        host.interactions.afterIntents { replayed = true }
        host.stock(bankId = null)
        CarriedContainerClientState.accept(host.grant.copy(requestId = 0, status = 5, epoch = host.grant.epoch + 1), host.connection)
        assertTrue(CarriedContainerClientState.awaitingOpen, "a stale invalidation cannot release the current Ready")
        CarriedContainerClientState.accept(host.grant.copy(requestId = 0, status = 5), host.connection)
        host.stock(bankId = null, revision = 2)
        assertEquals(host.preference, host.persistence.recentlyClosed(host.type))
        assertTrue(host.persistence.presentations.isEmpty())
        assertTrue(host.layout.shulkerPositions.isEmpty())
        assertTrue(host.tabs.groups.isEmpty())
        assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
        assertFalse(CarriedContainerClientState.awaitingOpen)
        assertFalse(host.interactions.waitingStock)
        assertFalse(replayed)
        assertEquals(0, host.resolved)
        assertEquals(1, host.failed)
        assertTrue(host.wire.filterIsInstance<CarriedAccessModel.Close>().isEmpty(), "server already revoked the bank")
    }

    @Test
    fun `geometry collapse retires a pending preferred page without leaving its request open`() = readyFixture { host ->
        host.open()
        host.collapse()
        host.stock() // A Ready snapshot already in flight cannot acknowledge the retired page.
        assertTrue(host.interactions.waitingStock)
        assertEquals(host.preference, host.persistence.recentlyClosed(host.type))
        assertFalse(CarriedContainerClientState.ownsPage(host.grant))
        assertFalse(CarriedContainerClientState.awaitingOpen)
        assertEquals(0, host.resolved)
        assertTrue(host.layout.shulkerPositions.isEmpty())
        assertEquals(listOf(CarriedAccessModel.Close(host.grant.token, false, host.grant.containerId, host.grant.epoch)),
            host.wire.filterIsInstance<CarriedAccessModel.Close>())
        host.stock(bankId = null, revision = 2)
        CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(host.grant.token, host.grant.containerId, host.grant.epoch), host.connection)
        assertFalse(host.interactions.waitingStock)
        assertFalse(CarriedContainerClientState.awaitingClose)
    }

    @Test
    fun `a sidecar read only before loading still gates preferred Open on a successful write`() = readyFixture(readOnly = true) { host ->
        assertEquals(host.preference, host.persistence.recentlyClosed(host.type))
        val previous = Files.readAllBytes(host.sidecar)
        withReadOnlyFile(host.sidecar) {
            host.open()
            assertTrue(CarriedContainerClientState.awaitingOpen)
            host.stock()
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            assertEquals(0, host.resolved)
            assertEquals(1, host.failed)
            assertEquals(listOf(CarriedAccessModel.Close(host.grant.token, false, host.grant.containerId, host.grant.epoch)),
                host.wire.filterIsInstance<CarriedAccessModel.Close>())
            assertEquals(host.preference, host.persistence.recentlyClosed(host.type))
            assertTrue(previous.contentEquals(Files.readAllBytes(host.sidecar)))
        }
    }

    @Test
    fun `collapsing both groups remembers the older group and keeps the uncommitted preferred Open idle history`() {
        for (retireBoth in listOf(true, false)) readyFixture(seed = false) { host ->
            val olderDisplay = host.preference.copy(
                position = CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(72, 12)),
                titleDisplay = ModuleTitleDisplay.ALWAYS,
            )
            val older = host.openSibling(olderDisplay)
            val olderId = host.tabs.groups.single().instanceId
            val olderPosition = requireNotNull(host.layout.captureCarriedContainerPresentation(olderId)).position
            val stale = host.preference.copy(variantId = "unavailable")
            host.savePreference(stale)
            val chosen = host.preference.position
            val untouched = chosen.copy(gridOffset = GridOffset(0, 120))
            host.layout.loadPositionPools(mapOf(host.type.stableId to listOf(olderPosition, chosen, untouched).map {
                host.preference.copy(position = it).preference()
            }))
            // Overlap is legal. Only the narrower viewport makes the first idle position unusable.
            assertEquals(olderPosition, host.layout.planCarriedContainerOpen(type = host.type, preferred = stale)?.position)
            host.layout.resize(600, 600)
            assertEquals(olderDisplay, host.layout.captureModulePresentation(olderId))
            host.open()
            val pendingId = host.tabs.groups.last().instanceId
            assertEquals(chosen, host.layout.captureCarriedContainerPresentation(pendingId)?.position)
            assertEquals(listOf(olderPosition, chosen, untouched), host.layout.shulkerPositions,
                "fallback may neither prune an offscreen entry nor claim the chosen one before Ready")

            // At content height only the older group's always-visible title no longer fits.
            if (retireBoth) host.layout.resize(80, 80)
            else host.layout.resize(600, host.preference.size.height)
            assertEquals(if (retireBoth) 2 else 1, host.layout.collapsedCarriedContainerIds.size)
            host.retireCollapsed()
            assertFalse(CarriedContainerClientState.ownsPage(older))
            assertEquals(listOf(olderPosition, chosen, untouched), host.layout.shulkerPositions,
                "retiring the older group changes the layout revision, but the pending candidate never touched idle history")
            assertNotSame(olderPosition, host.layout.shulkerPositions.first(), "the older group actually remembered its position anew")
            assertEquals(!retireBoth, CarriedContainerClientState.ownsPage(host.grant))
            if (retireBoth) {
                host.stock(revision = 2) // Late stock cannot commit either retired page.
                assertEquals(stale, host.persistence.recentlyClosed(host.type))
                assertEquals(listOf(olderPosition, chosen, untouched), host.layout.shulkerPositions)
                assertEquals(1, host.resolved)
            } else {
                host.stock(revision = 2)
                assertNull(host.persistence.recentlyClosed(host.type))
                assertEquals(chosen, host.layout.captureCarriedContainerPresentation(pendingId)?.position)
                assertEquals(listOf(olderPosition, untouched), host.layout.shulkerPositions,
                    "success claims only captured entries, not an equal position since re-remembered by the older group")
                assertEquals(2, host.resolved)
            }
        }
    }

    @Test
    fun `failed preferred Open write retires only its grant and waits for corrected stock without replay`() = readyFixture { host ->
        host.open()
        var replayed = false
        host.interactions.afterIntents { replayed = true }
        val before = Files.readAllBytes(host.sidecar)
        val lock = host.sidecar.resolveSibling("${host.sidecar.fileName}.lock")
        FileChannel.open(lock, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { host.stock() }
        }
        assertFalse(replayed)
        assertEquals(host.preference, host.persistence.recentlyClosed(host.type))
        assertTrue(before.contentEquals(Files.readAllBytes(host.sidecar)))
        assertTrue(host.persistence.presentations.isEmpty())
        assertTrue(host.tabs.groups.isEmpty())
        assertTrue(NativeMenuAccess.externalSlots(host.menu).isEmpty())
        assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
        assertEquals(0, host.resolved)
        assertEquals(1, host.failed)
        assertEquals(listOf(CarriedAccessModel.Close(host.grant.token, false, host.grant.containerId, host.grant.epoch)),
            host.wire.filterIsInstance<CarriedAccessModel.Close>())
        assertTrue(CarriedContainerClientState.awaitingClose)
        host.stock(revision = 2) // An already-sent refresh can still describe the exact retired bank.
        assertTrue(host.interactions.waitingStock)
        host.stock(bankId = null, revision = 3)
        CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(host.grant.token, host.grant.containerId, host.grant.epoch), host.connection)
        assertFalse(host.interactions.waitingStock)
        assertFalse(CarriedContainerClientState.awaitingClose)
        assertFalse(replayed)
    }

    @Test
    fun `a preferred Open cannot settle across explicit close or owner replacement`() {
        for (replaceHost in listOf(false, true)) readyFixture { host ->
            host.open()
            if (replaceHost) host.replaceOwner()
            else assertFalse(CarriedContainerClientState.retirePage(host.grant, notifyServer = true, restore = true),
                "an uncommitted bank must never be retained for restore")
            host.stock()
            assertEquals(host.preference, host.persistence.recentlyClosed(host.type))
            assertTrue(host.persistence.presentations.isEmpty())
            assertTrue(host.tabs.groups.isEmpty())
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            assertEquals(0, host.resolved)
            assertEquals(listOf(CarriedAccessModel.Close(host.grant.token, false, host.grant.containerId, host.grant.epoch)),
                host.wire.filterIsInstance<CarriedAccessModel.Close>())
        }
    }

    @Test
    fun `Open without a close preference still resolves immediately and awaits bank stock as before`() = readyFixture(seed = false) { host ->
        host.open()
        assertEquals(1, host.resolved)
        assertEquals(listOf(host.grant.token), CarriedContainerClientState.readyTokens)
        assertEquals(listOf(host.grant.source), host.persistence.presentations.single().sources)
        assertFalse(CarriedContainerClientState.awaitingOpen)
        host.stock()
        assertEquals(1, host.resolved)
        assertFalse(host.interactions.waitingStock)
    }

    private fun readyFixture(seed: Boolean = true, readOnly: Boolean = false, test: (ReadyHost) -> Unit) = withNativeWidgetAudio {
        val minecraft = Minecraft.getInstance()
        val transport = ClientActionTransport.Companion::class.java.getDeclaredField("current")
        val previousTransport = transport.get(null)
        CarriedContainerClientState.reset()
        try { test(ReadyHost(minecraft, seed, readOnly)) }
        finally {
            CarriedContainerClientState.reset()
            minecraft.screen = null
            minecraft.player = null
            minecraft.gameMode = null
            transport.set(null, previousTransport)
        }
    }

    /** Only native construction and transport are substituted; the real owner, FIFO, bank and files run. */
    private inner class ReadyHost(private val minecraft: Minecraft, seed: Boolean, readOnly: Boolean) {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
        val type = ModuleType.CARRIED_SHULKER
        private val playerId = UUID(0, 411)
        val scope = LayoutEnvironment.multiplayer("ready-preference.example")
        val store = LayoutStore(Files.createTempDirectory(root, "ready-"))
        val sidecar = store.presentationPath(scope, playerId)
        val preference = ModulePresentation(type, CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(12, 12)),
            type.defaultSize, "default", ModuleTitleDisplay.ON_HOVER)
        fun openLayout() = store.open(scope, LayoutKind.BACKPACK, listOf(type), playerId).also { it.resize(900, 600) }
        fun openBackpackLayout() = store.open(scope, LayoutKind.BACKPACK, playerId = playerId).also { it.resize(900, 600) }
        val layout = if (seed) {
            assertTrue(store.saveRecentlyClosed(openLayout(), type, preference))
            if (readOnly) withReadOnlyFile(sidecar, ::openLayout) else openLayout()
        } else openLayout()
        val tabs = CarriedContainerTabs(layout)
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
        private val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
        val wire = mutableListOf<ActionRequest>()
        val connection: Connection = object : Connection(PacketFlow.CLIENTBOUND) { override fun isConnected() = true }
        private val listener = ClientPacketListener::class.java.cast(unsafe.allocateInstance(ClientPacketListener::class.java))
        private val player = FixturePlayer::class.java.cast(unsafe.allocateInstance(FixturePlayer::class.java))
        val menu = FixtureMenu()
        val grant = CarriedAccessModel.State(410, 412, playerMain(4), 0, bankId = 0, containerId = menu.containerId, epoch = 413)
        var resolved = 0; private set
        var failed = 0; private set
        private var opening: CarriedPresentationTransaction.OpenRequest? = null

        init {
            fun set(owner: Class<*>, target: Any, field: String, value: Any) =
                owner.getDeclaredField(field).also { it.isAccessible = true }.set(target, value)
            set(Entity::class.java, player, "uuid", playerId)
            set(Player::class.java, player, "inventory", Inventory(player))
            val level = unsafe.allocateInstance(ClientLevel::class.java)
            set(Level::class.java, level, "isClientSide", true)
            set(Entity::class.java, player, "level", level)
            set(Player::class.java, player, "inventoryMenu", InventoryMenu(player.inventory, false, player))
            player.containerMenu = player.inventoryMenu
            set(Player::class.java, player, "abilities", Abilities())
            set(LocalPlayer::class.java, player, "connection", listener)
            set(ClientCommonPacketListenerImpl::class.java, listener, "connection", connection)
            minecraft.player = player
            minecraft.gameMode = MultiPlayerGameMode(minecraft, listener)
            ClientActionTransport.current = object : ClientActionTransport {
                override fun supports(request: ActionRequest) = true
                override fun send(request: ActionRequest) { wire += request }
            }
        }

        private val view = ownerView(menu)
        val interactions get() = view.interactions

        private fun ownerView(native: FixtureMenu): CarriedHostView {
            val surface = object : AbstractContainerScreen<FixtureMenu>(native, player.inventory, Component.empty()) {
                override fun renderBg(gui: GuiGraphics, partialTick: Float, mouseX: Int, mouseY: Int) = Unit
            }
            val interaction = ClientHostInteraction(native, player, { minecraft.screen === surface }, {}, denied = {})
            return object : CarriedHostView {
                override val screen = surface
                override val interactions = interaction
                override fun mayAccept(requestId: Long, restoring: Boolean) = !restoring && opening?.requestId == requestId
                override fun prepareOpen(grant: CarriedAccessModel.State) =
                    transaction.prepareOpen(grant, { player.inventory.getItem(it.position) }, { opening }, { minecraft.screen === surface }, {})
                override fun prepareRestore(grants: List<CarriedAccessModel.State>) = error("not a restore request")
                override fun reject(requestId: Long) { if (opening?.requestId == requestId) opening = null }
                override fun preferredOpenFailed(grant: CarriedAccessModel.State) { failed++; reject(grant.requestId) }
                override fun resolvedOpen(grant: CarriedAccessModel.State) {
                    resolved++
                    reject(grant.requestId)
                    assertTrue(persistence.rememberOpen(grant))
                }
                override fun resolvedRestore(restored: RestoredCarriedViews) = error("not a restore request")
                override fun invalidated(grant: CarriedAccessModel.State) {
                    check(resolved > 0) { "preferred candidate must never enter the normal invalidation path" }
                    val id = requireNotNull(tabs.pageForSource(grant.source))
                    assertTrue(transaction.retire(listOf(id), true, preserveDisplay = true) { _, _ -> false })
                }
                override fun lifecycleEnded(lifecycleLoss: Boolean) {
                    if (resolved == 0) assertTrue(tabs.groups.isEmpty(), "retire tentative candidates before capturing host display")
                    tabs.accesses.keys.forEach { tabs.remove(it, rememberPosition = false) }
                    opening = null
                }
            }
        }

        fun open() {
            val preferred = persistence.recentlyClosed(type)
            val before = resolved
            val placement = requireNotNull(layout.planCarriedContainerOpen(type = type, preferred = preferred))
            requestOpen(grant, placement)
            assertEquals(CarriedAccessModel.Ready(grant.token, grant.containerId, grant.epoch), wire.last())
            if (preferred != null) assertFalse(grant.token in CarriedContainerClientState.readyTokens)
            assertTrue(interactions.waitingStock)
            assertEquals(before + if (preferred == null) 1 else 0, resolved)
        }

        fun savePreference(value: ModulePresentation) { assertTrue(store.saveRecentlyClosed(layout, type, value)) }

        fun openSibling(display: ModulePresentation): CarriedAccessModel.State {
            val sibling = grant.copy(requestId = grant.requestId - 1, token = grant.token - 1, source = playerMain(9), bankId = 1)
            requestOpen(sibling, requireNotNull(layout.planCarriedContainerOpen(type = type, preferred = display)))
            stock(bankId = sibling.bankId, token = sibling.token)
            assertTrue(sibling.token in CarriedContainerClientState.readyTokens)
            return sibling
        }

        private fun requestOpen(state: CarriedAccessModel.State, placement: CarriedContainerPlacement) {
            minecraft.screen = view.screen
            player.containerMenu = menu
            CarriedContainerClientState.attach(view)
            val source = ItemStack(Items.SHULKER_BOX)
            player.inventory.setItem(state.source.position, source)
            opening = CarriedPresentationTransaction.OpenRequest(state.requestId, state.source, source.copy(), state.kind, placement)
            assertTrue(CarriedContainerClientState.openRequested(state.requestId))
            assertTrue(CarriedContainerClientState.hostRequestSent(view, state.requestId))
            CarriedContainerClientState.accept(state, connection)
        }

        fun replaceOwner() {
            val native = FixtureMenu()
            val next = ownerView(native)
            player.containerMenu = native
            minecraft.screen = next.screen
            CarriedContainerClientState.attach(next)
        }

        fun collapse() {
            layout.resize(80, 80)
            retireCollapsed()
            assertNull(opening)
        }

        fun retireCollapsed() {
            assertTrue(transaction.collapse { page, _ ->
                CarriedContainerClientState.retirePage(page, notifyServer = true, restore = true)
            })
        }

        fun stock(bankId: Int? = grant.bankId, epoch: Long = grant.epoch, revision: Long = 1, sequence: Long = 0, token: Long = grant.token) {
            val banks = bankId?.let { listOf(CarriedBankSnapshot(token, it, List(27) { ItemStack(Items.STONE) })) }.orEmpty()
            val stock = CarriedStockSnapshot(epoch, revision, ItemStack.EMPTY, banks,
                List(41) { player.inventory.getItem(it).copy() }, playerId)
            CarriedContainerClientState.acceptSnapshot(HostStockReceipt(menu.containerId, sequence, 0, menu.stateId, stock), connection)
        }
    }

    private class FixtureMenu : AbstractContainerMenu(null, 7), CarriedContainerSlots, MenuSlotAccess {
        private val access = MenuState()
        init { addSlot(Slot(SimpleContainer(1), 0, 8, 8)) }
        override fun `latticeui$carriedAccess`() = access
        override fun `latticeui$resetQuickCraft`() = Unit
        override fun `latticeui$addSlot`(slot: Slot): Slot = error("test uses the real native table")
        override fun `latticeui$moveItemStackTo`(stack: ItemStack, start: Int, end: Int, reverse: Boolean) = error("not a native click")
        override fun `latticeui$doClick`(index: Int, button: Int, type: ClickType, player: Player) = error("not a native click")
        override fun quickMoveStack(player: Player, slot: Int) = ItemStack.EMPTY
        override fun stillValid(player: Player) = true
    }

    private class FixturePlayer(client: Minecraft, level: ClientLevel, listener: ClientPacketListener,
        stats: StatsCounter, recipes: ClientRecipeBook) : LocalPlayer(client, level, listener, stats, recipes, false, false) {
        override fun isAlive() = true
        var spectatorInfo = false
        override fun isSpectator() = spectatorInfo
    }

    @Test
    fun `retiring before host binding does not await a grant for an Open that never reached the wire`() {
        CarriedContainerClientState.reset()
        try {
            assertTrue(CarriedContainerClientState.openRequested(6200))
            CarriedContainerClientState.retirePendingRequest(6200)
            assertFalse(CarriedContainerClientState.awaitingOpen, "unsent Open cannot leave an abandoned server-grant barrier")
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
            assertTrue(CarriedContainerClientState.openRequested(6201), "a fresh host is not stuck behind the retired binding")
            assertTrue(CarriedContainerClientState.hostRequestSent(null, 6201))
            CarriedContainerClientState.retirePendingRequest(6201)
            assertTrue(CarriedContainerClientState.awaitingOpen, "an actually sent Open still awaits its exact old grant/denial")
            assertFalse(CarriedContainerClientState.openRequested(6202), "do not erase the real in-flight authority barrier")
        } finally { CarriedContainerClientState.reset() }
    }
    @Test
    fun `layout cancellations coexist and only matching scope receipt removes its marker without releasing stock`() {
        val layout = LayoutEnvironment.multiplayer("two-layout-cancel.example")
        val identity = HostOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), Any(), 1)
        var sequence = 100L
        val sent = mutableListOf<CarriedAccessModel.CancelRestore>()
        val cancellation = RestoreCancellation({ ++sequence }, { it.sameEnvironment(identity) }, { _, request -> sent += request; true })
        val stock = HostActionQueue<String>({ 0 }, {}, {})
        stock.bind(40)
        cancellation.cancel(layout, identity, LayoutKind.BACKPACK)
        cancellation.cancel(layout, identity, LayoutKind.SHARED_OVERLAY)
        cancellation.accept(CarriedAccessModel.RestoreCancelled(102, true, RestoreScope.SHARED_OVERLAY), identity.connection)
        assertFalse(cancellation.awaiting(layout, identity.playerId, LayoutKind.SHARED_OVERLAY))
        assertTrue(cancellation.awaiting(layout, identity.playerId, LayoutKind.BACKPACK), "shared acknowledgement must not erase backpack cancellation")
        cancellation.accept(CarriedAccessModel.RestoreCancelled(101, true, RestoreScope.SHARED_OVERLAY), identity.connection)
        cancellation.accept(CarriedAccessModel.RestoreCancelled(101, false, RestoreScope.SHARED_OVERLAY), identity.connection)
        assertTrue(cancellation.awaiting(layout, identity.playerId, LayoutKind.BACKPACK), "right ID with wrong scope is not an acknowledgement")
        assertEquals(2, sent.size, "wrong-scope rejection must not trigger a retry either")
        cancellation.accept(CarriedAccessModel.RestoreCancelled(101, true, RestoreScope.BACKPACK), identity.connection)
        assertFalse(cancellation.awaiting(layout, identity.playerId, LayoutKind.BACKPACK))
        assertEquals(listOf(RestoreScope.BACKPACK, RestoreScope.SHARED_OVERLAY), sent.map { it.scope })
        assertTrue(stock.waitingStock, "preference acknowledgements never settle inventory FIFO")
    }

    @Test
    fun `lifecycle and invalid environment detach cancellation until a fresh same connection player resumes it`() {
        for (kind in LayoutKind.entries) for (reason in listOf("lifecycle", "invalid-environment")) {
            val wireScope = RestoreScope.valueOf(kind.name)
            val scope = LayoutEnvironment.multiplayer("lifecycle-cancel.example")
            val old = HostOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), Any(), 1)
            var current = old
            var sendingAllowed = true
            var sequence = 1000L
            val sent = mutableListOf<Long>()
            val cancellation = RestoreCancellation({ ++sequence }, { sendingAllowed && it.sameEnvironment(current) }, { _, request -> sent += request.requestId; true })
            cancellation.cancel(scope, old, kind)
            if (reason == "lifecycle") cancellation.resetEnvironment()
            else {
                sendingAllowed = false
                cancellation.releaseInactive()
                sendingAllowed = true
            }
            cancellation.accept(CarriedAccessModel.RestoreCancelled(1001, true, wireScope), old.connection)
            assertTrue(cancellation.awaiting(scope, old.playerId, kind), "a retired binding cannot become valid again without resume")
            current = HostOwnerIdentity(Any(), Any(), Any(), old.playerId, old.world, old.connection, 2)
            cancellation.resume(scope, current, kind)
            assertEquals(listOf(1001L, 1002L), sent)
            cancellation.accept(CarriedAccessModel.RestoreCancelled(1001, true, wireScope), current.connection)
            assertTrue(cancellation.awaiting(scope, current.playerId, kind))
            cancellation.accept(CarriedAccessModel.RestoreCancelled(1002, true, wireScope), current.connection)
            assertFalse(cancellation.awaiting(scope, current.playerId, kind))
        }
    }

    @Test
    fun `disconnected public cancellation cannot accept its old receipt and resumes fresh without null or old logout detaching the new request`() {
        val scope = LayoutEnvironment.multiplayer("detach-cancel.example")
        val old = HostOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), Any(), 1)
        var current = old
        val sent = mutableListOf<Pair<Any?, Long>>()
        var sequence = 900L
        val cancellation = RestoreCancellation({ ++sequence }, { it.sameEnvironment(current) }, { identity, request -> sent += identity.connection to request.requestId; true })
        cancellation.cancel(scope, old, LayoutKind.SHARED_OVERLAY)
        cancellation.connectionClosed(old.connection)
        // Even before the environment supplier changes, logout retires this binding.
        cancellation.accept(CarriedAccessModel.RestoreCancelled(901, true, SHARED_OVERLAY), old.connection)
        assertTrue(cancellation.awaiting(scope, old.playerId, LayoutKind.SHARED_OVERLAY))
        cancellation.resume(scope, old, LayoutKind.SHARED_OVERLAY)
        assertEquals(listOf(old.connection to 901L, old.connection to 902L), sent)
        cancellation.connectionClosed(old.connection)
        current = HostOwnerIdentity(Any(), Any(), Any(), old.playerId, Any(), Any(), 2)
        cancellation.resume(scope, current, LayoutKind.SHARED_OVERLAY)
        assertEquals(current.connection to 903L, sent.last())
        cancellation.accept(CarriedAccessModel.RestoreCancelled(902, true, SHARED_OVERLAY), old.connection)
        assertTrue(cancellation.awaiting(scope, current.playerId, LayoutKind.SHARED_OVERLAY))
        cancellation.connectionClosed(null)
        cancellation.connectionClosed(old.connection)
        cancellation.accept(CarriedAccessModel.RestoreCancelled(903, true, SHARED_OVERLAY), current.connection)
        assertFalse(cancellation.awaiting(scope, current.playerId, LayoutKind.SHARED_OVERLAY))
    }

    @Test
    fun `public cancellation follows a replacement connection but neither an old owner nor host resize can resend it`() {
        val scope = LayoutEnvironment.multiplayer("reconnect-cancel.example")
        val old = HostOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), Any(), 1)
        var current = old
        val sent = mutableListOf<Pair<Any?, Long>>()
        var sequence = 700L
        val cancellation = RestoreCancellation({ ++sequence }, { it.sameEnvironment(current) }, { identity, request -> sent += identity.connection to request.requestId; true })
        cancellation.cancel(scope, old, LayoutKind.SHARED_OVERLAY)
        current = HostOwnerIdentity(Any(), Any(), Any(), old.playerId, Any(), Any(), 2)
        cancellation.resume(scope, current, LayoutKind.SHARED_OVERLAY)
        assertEquals(listOf(old.connection to 701L, current.connection to 702L), sent)
        cancellation.cancel(scope, old, LayoutKind.SHARED_OVERLAY)
        cancellation.accept(CarriedAccessModel.RestoreCancelled(701, true, SHARED_OVERLAY), old.connection)
        assertEquals(2, sent.size)
        assertTrue(cancellation.awaiting(scope, current.playerId, LayoutKind.SHARED_OVERLAY))
        cancellation.accept(CarriedAccessModel.RestoreCancelled(702, false, SHARED_OVERLAY), current.connection)
        cancellation.accept(CarriedAccessModel.RestoreCancelled(703, false, SHARED_OVERLAY), current.connection)
        repeat(5) { cancellation.resume(scope, current, LayoutKind.SHARED_OVERLAY) }
        assertEquals(3, sent.size)
        current = HostOwnerIdentity(Any(), Any(), current.player, current.playerId, current.world, current.connection, 3)
        cancellation.resume(scope, current, LayoutKind.SHARED_OVERLAY)
        assertEquals(current.connection to 704L, sent.last())
        cancellation.accept(CarriedAccessModel.RestoreCancelled(703, true, SHARED_OVERLAY), current.connection)
        assertTrue(cancellation.awaiting(scope, current.playerId, LayoutKind.SHARED_OVERLAY))
        cancellation.accept(CarriedAccessModel.RestoreCancelled(704, true, SHARED_OVERLAY), current.connection)
        assertFalse(cancellation.awaiting(scope, current.playerId, LayoutKind.SHARED_OVERLAY))
    }

    @Test
    fun `each layout retries a rejection once and an old receipt cannot clear a later cancellation`() {
        for (kind in LayoutKind.entries) {
            val wireScope = RestoreScope.valueOf(kind.name)
            val scope = LayoutEnvironment.multiplayer("retry-cancel.example")
            val connection = Any()
            val identity = HostOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), connection, 1)
            val sent = mutableListOf<CarriedAccessModel.CancelRestore>()
            var sequence = 600L
            val cancellation = RestoreCancellation({ ++sequence }, { it.sameEnvironment(identity) }, { _, request -> sent += request; true })
            cancellation.cancel(scope, identity, kind)
            cancellation.accept(CarriedAccessModel.RestoreCancelled(601, false, wireScope), connection)
            assertEquals(listOf(601L, 602L), sent.map { it.requestId })
            repeat(4) { cancellation.accept(CarriedAccessModel.RestoreCancelled(601, false, wireScope), connection) }
            cancellation.accept(CarriedAccessModel.RestoreCancelled(602, false, wireScope), connection)
            assertEquals(2, sent.size, "rejection is not an unlimited resend loop")
            assertTrue(cancellation.awaiting(scope, identity.playerId, kind))
            cancellation.cancel(scope, identity, kind)
            cancellation.accept(CarriedAccessModel.RestoreCancelled(602, true, wireScope), connection)
            assertTrue(cancellation.awaiting(scope, identity.playerId, kind))
            cancellation.accept(CarriedAccessModel.RestoreCancelled(603, true, wireScope), connection)
            assertFalse(cancellation.awaiting(scope, identity.playerId, kind))
        }
    }

    @Test
    fun `public cancellation sends immediately through a stock wait and only its exact accepted receipt permits a new open`() {
        val scope = LayoutEnvironment.multiplayer("cancel.example")
        val connection = Any()
        val identity = HostOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), connection, 1)
        val sent = mutableListOf<CarriedAccessModel.CancelRestore>()
        var sequence = 500L
        val cancellation = RestoreCancellation({ ++sequence }, { it.sameEnvironment(identity) }, { _, request -> sent += request; true })
        val stock = HostActionQueue<String>({ 0 }, {}, {})
        stock.bind(40)
        cancellation.cancel(scope, identity, LayoutKind.SHARED_OVERLAY)
        assertEquals(listOf(CarriedAccessModel.CancelRestore(501, SHARED_OVERLAY)), sent)
        assertTrue(cancellation.awaiting(scope, identity.playerId, LayoutKind.SHARED_OVERLAY))
        cancellation.accept(CarriedAccessModel.RestoreCancelled(500, true, SHARED_OVERLAY), connection)
        cancellation.accept(CarriedAccessModel.RestoreCancelled(501, true, SHARED_OVERLAY), Any())
        assertTrue(cancellation.awaiting(scope, identity.playerId, LayoutKind.SHARED_OVERLAY))
        cancellation.accept(CarriedAccessModel.RestoreCancelled(501, true, SHARED_OVERLAY), connection)
        assertFalse(cancellation.awaiting(scope, identity.playerId, LayoutKind.SHARED_OVERLAY))
        assertTrue(stock.waitingStock, "a preference acknowledgement is not an inventory receipt")
    }

    @Test
    fun `saved catalog cannot answer an explicit open or release its layout input barrier`() {
        CarriedContainerClientState.reset()
        try {
            assertTrue(CarriedContainerClientState.openRequested(4000))
            CarriedContainerClientState.acceptSaved(CarriedAccessModel.SavedState(4000, emptyList(), containerId = 7))
            assertTrue(CarriedContainerClientState.awaitingOpen)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.accept(CarriedAccessModel.State(4000, 0, playerMain(9), 4, containerId = 7))
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.opened(CarriedAccessModel.State(4000, 4001, playerMain(9), 0, bankId = 0, containerId = 7))
            assertTrue(CarriedContainerClientState.beginClosing(4001))
            CarriedContainerClientState.acceptSaved(CarriedAccessModel.SavedState(4000, emptyList(), containerId = 7))
            assertTrue(CarriedContainerClientState.awaitingClose)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.closed(4001)
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `unrelated and unqualified real logout notifications cannot release a closing barrier`() {
        CarriedContainerClientState.reset()
        try {
            val old = Connection(PacketFlow.CLIENTBOUND)
            val current = Connection(PacketFlow.CLIENTBOUND)
            val identity = HostOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), current, 1)
            assertFalse(identity.sameEnvironment(HostOwnerIdentity(identity.screen, identity.menu, identity.player,
                identity.playerId, identity.world, old, 1)))
            val grant = CarriedAccessModel.State(3100, 3101, playerMain(9), 0, bankId = 0, containerId = 7, epoch = 41)
            CarriedContainerClientState.opened(grant)
            assertTrue(CarriedContainerClientState.beginClosing(grant.token))
            assertDoesNotThrow { LatticeUIClientEvents.loggedOut(ClientPlayerNetworkEvent.LoggingOut(null, null, null)) }
            assertTrue(CarriedContainerClientState.awaitingClose, "an unqualified logout cannot identify any grant owner")
            assertDoesNotThrow { LatticeUIClientEvents.loggedOut(ClientPlayerNetworkEvent.LoggingOut(null, null, old)) }
            assertTrue(CarriedContainerClientState.awaitingClose)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `owner identity never adopts replacement screen menu player world connection or generation`() {
        val screen = Any(); val menu = Any(); val player = Any(); val world = Any(); val connection = Any()
        val playerId = java.util.UUID.randomUUID()
        val identity = HostOwnerIdentity(screen, menu, player, playerId, world, connection, 1)
        fun candidate(s: Any = screen, m: Any = menu, p: Any = player, w: Any = world, c: Any = connection, generation: Long = 1) =
            HostOwnerIdentity(s, m, p, playerId, w, c, generation)
        assertTrue(identity.sameHost(candidate()))
        assertFalse(identity.sameHost(candidate(s = Any())))
        assertFalse(identity.sameHost(candidate(m = Any())))
        assertFalse(identity.sameHost(candidate(generation = 2)))
        assertFalse(identity.sameEnvironment(candidate(p = Any()))) // Same UUID, different actual player.
        assertFalse(identity.sameEnvironment(candidate(w = Any())))
        assertFalse(identity.sameEnvironment(candidate(c = Any())))
        assertTrue(identity.sameEnvironment(candidate(s = Any(), m = Any(), generation = 2)))
    }

    @Test
    fun `Close acknowledgement and invalidation qualify the exact grant epoch not just container or token`() {
        CarriedContainerClientState.reset()
        try {
            val grant = CarriedAccessModel.State(2000, 2001, playerMain(9), 0, bankId = 0, containerId = 7, epoch = 30)
            CarriedContainerClientState.opened(grant)
            assertFalse(CarriedContainerClientState.invalidated(grant.copy(requestId = 0, status = 5, epoch = 29)))
            assertEquals(listOf(grant), CarriedContainerClientState.accesses)
            assertTrue(CarriedContainerClientState.beginClosing(grant.token))
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(grant.token, 7, 29))
            assertTrue(CarriedContainerClientState.awaitingClose)
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(grant.token, 8, 30))
            assertTrue(CarriedContainerClientState.awaitingClose)
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(grant.token, 7, 30))
            assertFalse(CarriedContainerClientState.awaitingClose)
            val next = grant.copy(requestId = 2002, token = 2003, epoch = 31)
            CarriedContainerClientState.opened(next)
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(grant.token, 7, 30))
            assertFalse(CarriedContainerClientState.invalidated(grant.copy(requestId = 0, status = 5)))
            assertEquals(listOf(next), CarriedContainerClientState.accesses)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `shared host accepts separate shulker banks and one ender but cannot grant a duplicate ender view`() {
        CarriedContainerClientState.reset()
        try {
            val a = CarriedAccessModel.State(1000, 1001, playerMain(9), 0, CarriedKind.SHULKER, 0, 7)
            val b = CarriedAccessModel.State(1002, 1003, playerMain(10), 0, CarriedKind.SHULKER, 35, 7)
            val ender = CarriedAccessModel.State(1004, 1005, playerMain(11), 0, CarriedKind.ENDER, 2, 7)
            for (grant in listOf(a, b, ender)) {
                assertTrue(CarriedContainerClientState.mayActivateBatchGrant(grant))
                CarriedContainerClientState.opened(grant)
            }
            assertEquals(listOf(1001L, 1003L, 1005L), CarriedContainerClientState.readyTokens(7))
            assertThrows(IllegalStateException::class.java) {
                CarriedContainerClientState.opened(b.copy(requestId = 1008, token = 1009, bankId = 36))
            }
            assertFalse(CarriedContainerClientState.mayActivateBatchGrant(ender.copy(requestId = 1006, token = 1007,
                source = playerMain(12), bankId = 3)))
            assertTrue(CarriedContainerClientState.mayActivateBatchGrant(ender.copy(requestId = 1006, token = 1007,
                source = playerMain(12), bankId = 3, containerId = 8)))
            assertTrue(CarriedContainerClientState.beginClosing(ender.token))
            assertEquals(listOf(a.token, b.token), CarriedContainerClientState.readyTokens(7))

            val independent = b.copy(requestId = 1008, token = 1009, source = playerMain(13), bankId = 36)
            assertThrows(IllegalStateException::class.java) {
                CarriedContainerClientState.opened(independent.copy(bankId = MAX_CARRIED_BANKS))
            }
            CarriedContainerClientState.opened(independent)
            assertEquals(listOf(a.token, b.token, independent.token), CarriedContainerClientState.readyTokens(7))
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `chest and inventory banks keep separate receipts and stale host invalidation cannot revoke either`() {
        CarriedContainerClientState.reset()
        try {
            val inventory = CarriedAccessModel.State(800, 801, playerMain(9), 0, bankId = 0)
            val chest = CarriedAccessModel.State(802, 803, playerMain(10), 0, bankId = 0, containerId = 7)
            CarriedContainerClientState.opened(inventory)
            CarriedContainerClientState.opened(chest)
            assertEquals(listOf(803L), CarriedContainerClientState.readyTokens(7))
            assertFalse(CarriedContainerClientState.invalidated(chest.copy(requestId = 0, status = 5, containerId = 8)))
            assertFalse(CarriedContainerClientState.invalidated(chest.copy(requestId = 0, status = 5, bankId = 1)))
            assertFalse(CarriedContainerClientState.invalidated(chest.copy(requestId = 0, status = 5, source = playerMain(9))))
            assertEquals(listOf(inventory, chest), CarriedContainerClientState.accesses)
            assertTrue(CarriedContainerClientState.invalidated(chest.copy(requestId = 0, status = 5)))
            val reused = chest.copy(requestId = 804, token = 805)
            CarriedContainerClientState.opened(reused)
            assertFalse(CarriedContainerClientState.invalidated(chest.copy(requestId = 0, status = 5)))
            assertEquals(listOf(inventory, reused), CarriedContainerClientState.accesses)
        } finally { CarriedContainerClientState.reset() }
    }
    @Test
    fun `parallel accesses keep siblings through exact multiple Close receipts and stale invalidation after bank reuse`() {
        CarriedContainerClientState.reset()
        try {
            val a = CarriedAccessModel.State(201, 301, playerMain(9), 0, CarriedKind.SHULKER, 0)
            val b = CarriedAccessModel.State(202, 302, playerMain(10), 0, CarriedKind.SHULKER, 1)
            val ender = CarriedAccessModel.State(203, 303, playerMain(11), 0, CarriedKind.ENDER, 2)
            for (state in listOf(a, b, ender)) {
                assertTrue(CarriedContainerClientState.openRequested(state.requestId))
                assertFalse(CarriedContainerClientState.openRequested(state.requestId + 10))
                assertTrue(CarriedContainerClientState.awaitingOpen)
                CarriedContainerClientState.accept(state.copy(requestId = state.requestId - 1))
                assertTrue(CarriedContainerClientState.awaitingOpen)
                CarriedContainerClientState.accept(state)
                CarriedContainerClientState.opened(state)
            }
            assertEquals(listOf(a, b, ender), CarriedContainerClientState.accesses)
            assertTrue(CarriedContainerClientState.beginClosing(a.token))
            assertEquals(listOf(b.token, ender.token), CarriedContainerClientState.readyTokens)
            assertTrue(CarriedContainerClientState.beginClosing(b.token))
            assertFalse(CarriedContainerClientState.beginClosing(a.token))
            assertFalse(CarriedContainerClientState.openRequested(204))
            assertEquals(listOf(ender), CarriedContainerClientState.accesses)
            CarriedContainerClientState.invalidated(a.token)
            CarriedContainerClientState.invalidated(b.token)
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(999))
            assertTrue(CarriedContainerClientState.awaitingClose)
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(b.token))
            assertTrue(CarriedContainerClientState.awaitingClose)
            assertEquals(listOf(ender.token), CarriedContainerClientState.readyTokens)
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(a.token))
            assertFalse(CarriedContainerClientState.awaitingClose)
            assertFalse(CarriedContainerClientState.maySendVanillaClick) // ender still authorizes the whole menu

            val reused = CarriedAccessModel.State(204, 304, playerMain(12), 0, CarriedKind.SHULKER, 0)
            assertTrue(CarriedContainerClientState.openRequested(reused.requestId))
            CarriedContainerClientState.accept(reused)
            CarriedContainerClientState.opened(reused)
            CarriedContainerClientState.invalidated(a.token) // delayed State for the old bank occupant
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(a.token))
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(b.token))
            assertEquals(listOf(ender, reused), CarriedContainerClientState.accesses)
            assertEquals(listOf(ender.token, reused.token), CarriedContainerClientState.readyTokens)
            assertTrue(CarriedContainerClientState.beginClosing(reused.token))
            assertTrue(CarriedContainerClientState.beginClosing(ender.token))
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(a.token))
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(ender.token))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            assertTrue(CarriedContainerClientState.awaitingClose)
            CarriedContainerClientState.acceptClosed(CarriedAccessModel.Closed(reused.token))
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
            assertFalse(CarriedContainerClientState.awaitingClose)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `server invalidation without a requested close can release input immediately`() {
        CarriedContainerClientState.reset()
        try {
            CarriedContainerClientState.opened(CarriedAccessModel.State(41, 92, playerMain(8), 0, bankId = 0))
            CarriedContainerClientState.invalidated(92)
            assertTrue(CarriedContainerClientState.accesses.isEmpty())
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `unanswered open keeps vanilla clicks blocked even across a screen replacement`() {
        CarriedContainerClientState.reset()
        try {
            assertTrue(CarriedContainerClientState.openRequested(123))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.invalidated(91) // unrelated server invalidation cannot release an in-flight Open
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.accept(CarriedAccessModel.State(122, 0, playerMain(9), 4))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.accept(CarriedAccessModel.State(123, 0, playerMain(9), 4))
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `incompatible client menu closes the successful server token without stranding pending open`() {
        CarriedContainerClientState.reset()
        try {
            assertTrue(CarriedContainerClientState.openRequested(124))
            // The State has arrived: even if local slot attachment fails, this Open is answered.
            CarriedContainerClientState.accept(CarriedAccessModel.State(124, 93, playerMain(9), 0, bankId = 0))
            assertTrue(CarriedContainerClientState.beginClosing(93))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.closed(93)
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }
}

package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState
import com.nullsora.latticeui.client.actions.HostActionQueue
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.rendering.NativeUiPath
import com.nullsora.latticeui.client.rendering.SharedOverlayRenderFrame
import com.nullsora.latticeui.client.host.NativeProtectionRegions.supportedSharedOverlayGeometry
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.layout.CarriedContainerPosition
import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.layout.GridOffset
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.nullsora.latticeui.shared.menu.NativeMenuAccess as CarriedContainerAccess
import com.nullsora.latticeui.shared.menu.CarriedContainerSlots
import com.nullsora.latticeui.shared.menu.MenuState
import com.nullsora.latticeui.client.actions.carried.ClientBankMirror
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.catalog.ModuleType
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.neoforged.fml.loading.LoadingModList
import com.mojang.blaze3d.vertex.PoseStack
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class SharedOverlayHostRoutingTest {
    @Test fun `an unsupported unowned menu can relinquish without erasing a different menu's dormant group`(@TempDir root: Path) {
        val scope = LayoutEnvironment.multiplayer("relinquish.example")
        val player = UUID(0, 27)
        val kind = LayoutKind.SHARED_OVERLAY
        val store = LayoutStore(root)
        val earlier = store.open(scope, kind, playerId = player)
        val dormant = CarriedGroupPresentation(listOf(playerMain(9), playerMain(11)), playerMain(11), CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
             CarriedContainerPosition(LayoutAnchor.TOP_RIGHT, GridOffset(-1, 10)), "default"))
        assertTrue(store.saveCarriedContainerPresentationsEdit(earlier, listOf(dormant)))
        val foreign = store.open(scope, kind, playerId = player)
        val tabs = CarriedContainerTabs(foreign)
        val persistence = LayoutPresentationPersistence(foreign, { store }, tabs)
        val presentation = CarriedPresentationTransaction(foreign, persistence, tabs)
        var validShape = true
        var relinquished = false
        val routing = SharedOverlayHostRouting({ SharedOverlayHostRouting.Context(true, validShape, false, false) }, {
            relinquished = true
            assertFalse(presentation.retire(tabs.accesses.keys, true) { _, _ -> error("this host has no grants") })
            assertTrue(persistence.saveOnExit())
        })
        assertTrue(routing.attachedFrame())
        validShape = false
        assertFalse(routing.attachedFrame())
        assertTrue(relinquished)
        val newStore = LayoutStore(root)
        assertEquals(listOf(dormant), newStore.carriedContainerPresentations(newStore.open(scope, kind, playerId = player)))
    }

    @Test
    fun `native source background preserves native origin below item and count without lowering module stages`() {
        // Real PoseStack / pinned native offsets, not GPU pixels or a woven Screen.
        val pose = PoseStack()
        pose.translate(17.0f, 23.0f, 1000.0f)
        UiLayers.place(pose, UiSurface.NATIVE_SOURCE_BACKGROUND, NativeUiPath.NONE)
        val sourceDepth = pose.last().pose().m32()
        assertEquals(1000.0f, sourceDepth, "L00 keeps the original native origin")
        pose.pushPose()
        pose.translate(0.0f, 0.0f, 100.0f) // AbstractContainerScreen.renderSlot.
        pose.translate(0.0f, 0.0f, 150.0f) // GuiGraphics.renderItem.
        assertEquals(1250.0f, pose.last().pose().m32())
        assertTrue(sourceDepth < pose.last().pose().m32())
        pose.popPose()
        pose.pushPose()
        pose.translate(0.0f, 0.0f, 100.0f)
        pose.translate(0.0f, 0.0f, 200.0f) // Native item-count decorations.
        assertEquals(1300.0f, pose.last().pose().m32())
        pose.popPose()
        assertEquals(sourceDepth, pose.last().pose().m32(), "native highlight uses this depth after the background flush")
        UiLayers.place(pose, UiSurface.MODULE, NativeUiPath.NONE)
        assertEquals(2000.0f, pose.last().pose().m32())
        UiLayers.place(pose, UiSurface.MANAGEMENT, NativeUiPath.NONE)
        assertEquals(5200.0f, pose.last().pose().m32())
    }

    @Test
    fun `visible surface backgrounds own covered pointers while hidden surfaces tooltip and cursor cannot intercept`() {
        val hits = listOf(
            UiSurfaceHit(UiSurface.MODULE, UiRect(0.0, 0.0, 80.0, 80.0)),
            UiSurfaceHit(UiSurface.PROTECTION, UiRect(0.0, 0.0, 80.0, 80.0)),
            UiSurfaceHit(UiSurface.CONTROLS, UiRect(0.0, 0.0, 36.0, 63.0)),
            UiSurfaceHit(UiSurface.MANAGEMENT, UiRect(10.0, 10.0, 60.0, 60.0)),
            UiSurfaceHit(UiSurface.BANNER, UiRect(0.0, 60.0, 80.0, 10.0)),
            UiSurfaceHit(UiSurface.POPUP, UiRect(0.0, 0.0, 80.0, 80.0), visible = false),
            UiSurfaceHit(UiSurface.TOOLTIP, UiRect(0.0, 0.0, 80.0, 80.0)),
            UiSurfaceHit(UiSurface.CURSOR, UiRect(0.0, 0.0, 80.0, 80.0)),
        )
        assertEquals(UiSurface.MANAGEMENT, UiSurfaceOrder.pointerOwner(20.0, 20.0, hits), "management background covers controls and edit labels")
        assertEquals(UiSurface.BANNER, UiSurfaceOrder.pointerOwner(20.0, 65.0, hits))
        assertEquals(UiSurface.PROTECTION, UiSurfaceOrder.pointerOwner(5.0, 5.0, hits), "active L20 protection is above L10 controls")
        assertEquals(UiSurface.PROTECTION, UiSurfaceOrder.pointerOwner(75.0, 75.0, hits))
        assertNull(UiSurfaceOrder.pointerOwner(90.0, 90.0, hits))
        assertEquals(UiSurface.PROTECTION, UiSurfaceOrder.pointerOwner(20.0, 20.0, hits.map {
            if (it.surface == UiSurface.MANAGEMENT) it.copy(visible = false) else it
        }), "a collapsed management page exposes the active protection surface")
        assertEquals(UiSurface.CONTROLS, UiSurfaceOrder.pointerOwner(5.0, 5.0, hits.filter { it.surface != UiSurface.PROTECTION }),
            "without an overlying protection tool, the entire entry background owns input")
    }

    @Test
    fun `absolute UI stages discard inherited Z and pin native text and floating item inside their bands`() {
        val pose = PoseStack()
        pose.translate(10.0f, 20.0f, 2350.0f)
        UiLayers.place(pose, UiSurface.MANAGEMENT, NativeUiPath.NONE)
        assertEquals(5200.0f, pose.last().pose().m32(), "management must cover native button text/shadow offsets, not share the controls' depth")
        assertEquals(10.0f, pose.last().pose().m30())
        assertEquals(20.0f, pose.last().pose().m31())
        UiLayers.place(pose, UiSurface.TOOLTIP, NativeUiPath.TOOLTIP)
        pose.translate(0.0f, 0.0f, 400.0f) // Actual 1.21.1 tooltip background/text offset.
        assertEquals(7000.0f, pose.last().pose().m32())
        UiLayers.place(pose, UiSurface.CURSOR, NativeUiPath.FLOATING)
        pose.translate(0.0f, 0.0f, 232.0f) // Native floating origin, not the old outer +600.
        assertEquals(8200.0f, pose.last().pose().m32())
        pose.translate(0.0f, 0.0f, 200.0f) // Native count decorations stay in L70.
        assertEquals(8400.0f, pose.last().pose().m32())
        UiLayers.place(pose, UiSurface.SLOT, NativeUiPath.SLOT)
        pose.translate(0.0f, 0.0f, 100.0f)
        assertEquals(2200.0f, pose.last().pose().m32())
        pose.translate(0.0f, 0.0f, 200.0f)
        assertEquals(2400.0f, pose.last().pose().m32())
        UiLayers.place(pose, UiSurface.HOVER_SLOT, NativeUiPath.SLOT)
        pose.translate(0.0f, 0.0f, 100.0f)
        assertEquals(2720.0f, pose.last().pose().m32())
        pose.translate(0.0f, 0.0f, 200.0f)
        assertEquals(2920.0f, pose.last().pose().m32())
        assertTrue(pose.last().pose().m32() < UiSurface.HOVER_SLOT_HIGHLIGHT.z)
        assertTrue(UiSurface.HOVER_SLOT_HIGHLIGHT.z < UiSurface.HOVER_TITLE.z)
        assertTrue(UiSurface.HOVER_TITLE.z < UiSurface.HOVER_CONTROLS.z)
        assertTrue(UiSurface.HOVER_CONTROLS.z < UiSurface.MODULE_PREVIEW.z)
    }

    @Test
    fun `a painted known native frame owns exactly one final cursor channel including disabled settings`() {
        val frame = SharedOverlayRenderFrame()
        frame.begin(false)
        assertFalse(frame.claimCursor(), "no cursor before a proven native surface and its UI pass")
        frame.nativeSurface()
        assertFalse(frame.claimCursor(), "native render must not steal the tail before management and tooltips")
        assertTrue(frame.paintOverlay())
        assertTrue(frame.claimCursor())
        assertFalse(frame.claimCursor(), "another Post or tail cannot draw a second cursor")
        frame.begin(false)
        assertTrue(frame.paintOverlay())
        assertFalse(frame.claimCursor(), "unknown self-drawn surfaces keep their original cursor algorithm")
        frame.begin(false)
        frame.recipeSurface()
        assertTrue(frame.paintOverlay())
        assertFalse(frame.presentation(false).drawModules)
        assertTrue(frame.claimCursor(), "surviving disabled settings still require the sole final cursor")
        assertFalse(frame.claimCursor())
    }

    @Test
    fun `unsupported native geometry is rejected before protection persistence preconditions can throw`() {
        val body = UiRect(30.0, 20.0, 176.0, 166.0)
        assertTrue(supportedSharedOverlayGeometry(body, mapOf("body" to body)))
        assertFalse(supportedSharedOverlayGeometry(body.copy(width = 0.0)))
        assertFalse(supportedSharedOverlayGeometry(body.copy(height = 5000.0)))
        assertFalse(supportedSharedOverlayGeometry(body.copy(left = Double.NaN)))
        assertFalse(supportedSharedOverlayGeometry(body, mapOf("recipe_book" to UiRect(2_000_000.0, 0.0, 147.0, 166.0))))
        assertFalse(supportedSharedOverlayGeometry(body, (0..128).associate { "recipe_tabs:$it" to UiRect(10.0, 10.0, 35.0, 27.0) }))
    }

    @Test
    fun `geometry retirement owns exactly the matching observed release and never invents or permanently retains a press`() {
        val routing = SharedOverlayHostRouting({ SharedOverlayHostRouting.Context(true, true, false, false) }, {})
        routing.retirePointerInput(capturedButton = 0, nativePressedButton = null) // settings press, rebuilt controls
        assertFalse(routing.consumeRetiredRelease(1), "unrelated release is still native")
        assertTrue(routing.consumeRetiredRelease(0), "settings mutation cannot pass its matching release through")
        assertFalse(routing.consumeRetiredRelease(0), "later native release is not permanently blocked without a new press")
        routing.retirePointerInput(null, null) // Resize when a native callback has not run, or idle geometry change.
        assertFalse(routing.consumeRetiredRelease(0), "resize must not invent native mouse input")
        routing.retirePointerInput(null, 1) // Only an actually executed nativePress can supply this button.
        routing.newPointerPress(1)
        assertFalse(routing.consumeRetiredRelease(1), "new native gesture replaces the retired one")
    }

    @Test
    fun `policy withdrawal primitives retire real bank slots and old coordinates but retain native epoch FIFO`() {
        // Real bank/native Slot primitives and production FIFO at the agreed session seam.
        // These are withdrawal primitives, not execution of the Host/Owner close path.
        // No woven Screen, transport or GameTest authority is exercised here.
        if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        val menu = object : AbstractContainerMenu(null, 7), CarriedContainerSlots {
            private val access = MenuState()
            init { addSlot(Slot(SimpleContainer(1), 0, 8, 8)) }
            override fun `latticeui$carriedAccess`() = access
            override fun quickMoveStack(player: Player, slot: Int): ItemStack = ItemStack.EMPTY
            override fun stillValid(player: Player) = true
        }
        CarriedContainerClientState.reset()
        try {
            val native = menu.slots.single()
            native.set(ItemStack(Items.STONE, 4))
            ClientBankMirror.confirmClientHost(menu, 61)
            ClientBankMirror.setClientBank(menu, 0, CarriedKind.SHULKER, 62)
            assertTrue(ClientBankMirror.ensureSlots(menu))
            val bank = CarriedContainerAccess.externalSlots(menu).first()
            assertTrue(bank.mayPlace(ItemStack(Items.STONE)))
            CarriedContainerClientState.opened(CarriedAccessModel.State(63, 62, playerMain(9), 0, bankId = 0, epoch = 61, containerId = 7))
            val sent = mutableListOf<HostActionQueue.Command<Slot>>()
            val fifo = HostActionQueue<Slot>({ menu.stateId }, { sent += it }, {})
            fifo.bind(61)
            fifo.receive(HostActionQueue.Receipt(61, 1, 0, menu.stateId, 0)) {}
            fifo.nativeCallback { fifo.submit(native); true }
            fifo.nativeCallback { bank.safeInsert(native.item.copy()); error("retired coordinate must never operate the hidden bank") }
            fifo.cancelNativeCallbacks()
            assertTrue(CarriedContainerClientState.beginClosing(62))
            // This is the actual mirror-withdrawal primitive called by Owner.invalidated.
            ClientBankMirror.setClientBank(menu, 0, null)
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            assertTrue(CarriedContainerClientState.awaitingClose)
            assertFalse(bank.mayPlace(ItemStack(Items.STONE)))
            assertEquals(1, bank.safeInsert(ItemStack(Items.STONE)).count, "stale real Slot reference rejects new placement")
            assertNull(CarriedContainerAccess.interactionSlot(menu, bank.index))
            assertTrue(CarriedContainerAccess.externalSlots(menu).isEmpty())
            assertTrue(CarriedContainerAccess.ownsInteractions(menu), "last bank close is not Screen/epoch close")
            assertEquals(native, CarriedContainerAccess.interactionSlot(menu, 0))
            CarriedContainerClientState.closed(62)
            assertFalse(CarriedContainerClientState.awaitingClose)
            assertTrue(fifo.receive(HostActionQueue.Receipt(61, 2, 1, menu.stateId, 0)) {})
            fifo.nativeCallback { fifo.submit(native); true }
            assertEquals(2, sent.size)
            assertEquals(61L, sent.last().epoch)
            assertEquals(2L, sent.last().sequence)
            assertEquals(native, sent.last().intent)
            assertFalse(fifo.receive(HostActionQueue.Receipt(61, 1, 0, menu.stateId, 0)) { native.set(ItemStack.EMPTY) })
            assertEquals(4, native.item.count, "stale pre-close snapshot cannot overwrite native stock")
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `recipe native and unknown frame states paint once and deny unpainted stock`() {
        run {
            val frame = SharedOverlayRenderFrame()
            frame.begin(recipeScreen = false)
            frame.recipeSurface() // Model the recipe-render notification, not an actual Screen render.
            assertFalse(frame.stockInputAllowed, "before overlay painting")
            assertTrue(frame.paintOverlay(), "recipe-only surface authorizes the painted bank panel and cursor")
            assertTrue(frame.stockInputAllowed)
            assertFalse(frame.nativeStockVisible, "narrow book skipped the native body: its invisible original slots cannot be hit")
            assertTrue(frame.drawsCursor)
            assertFalse(frame.paintOverlay(), "post and explicit recipe paths cannot duplicate bank or cursor")
            frame.begin(recipeScreen = true)
            frame.nativeSurface()
            assertTrue(frame.nativeStockVisible)
            assertFalse(frame.stockInputAllowed, "previous frame cannot authorize this frame's unpainted bank")
            assertTrue(frame.paintOverlay())
            assertFalse(frame.paintOverlay())
        }
        val unknown = SharedOverlayRenderFrame()
        unknown.begin(recipeScreen = false)
        assertTrue(unknown.paintOverlay(), "unknown no-base screen still gets management fallback")
        assertFalse(unknown.stockInputAllowed, "unknown self-drawing native gesture path must not route invisible/unproven stock")
        assertFalse(unknown.drawsCursor, "unknown screen may already draw its cursor: fallback must not duplicate it")
        unknown.begin(recipeScreen = false)
        unknown.nativeSurface()
        assertTrue(unknown.paintOverlay())
        assertTrue(unknown.stockInputAllowed, "standard unregistered base-render screen remains automatic")
        assertTrue(unknown.drawsCursor)
    }
    @Test
    fun `shape change inside native callback keeps current original slot and ends revoked overlay frame`() {
        var shapeValid = true
        var live = true
        val calls = mutableListOf<String>()
        val routing = SharedOverlayHostRouting(
            observe = { SharedOverlayHostRouting.Context(live, shapeValid, false, false) },
            relinquish = { calls += "cleanup and save" },
        )
        assertTrue(routing.attachedFrame())
        assertTrue(routing.nativeCallback(
            native = {
                calls += "native press"
                shapeValid = false
                if (!routing.preInput { calls += "overlay slot"; true }) calls += "native slot"
                true
            },
            scoped = { native ->
                try { native() } finally { calls += "native callback finally" }
            },
        ))
        assertFalse(routing.attachedFrame())
        assertFalse(routing.grant { calls += "stale Ready"; true })
        assertEquals(listOf("native press", "cleanup and save", "native slot", "native callback finally"), calls)
        live = false // The old reference cannot operate a different screen/menu after relinquishing.
        assertTrue(routing.nativeCallback({ calls += "other screen input"; false }, { it() }))
        assertEquals(4, calls.size)
    }

    @Test
    fun `confirmed inventory ownership never relinquishes malformed table even after the active mirror closes`() {
        var shapeValid = true
        var owned = true
        val calls = mutableListOf<String>()
        val routing = SharedOverlayHostRouting(
            observe = { SharedOverlayHostRouting.Context(true, shapeValid, owned, false) },
            relinquish = { calls += "relinquish" },
        )
        assertTrue(routing.attachedFrame()) // An actual accepted/attached inventory table, not Init.
        shapeValid = false
        assertNull(routing.resolveTarget { calls += "native owned target"; 63 })
        assertTrue(routing.preInput { calls += "overlay input"; false })
        assertTrue(routing.nativeCallback({ calls += "native input"; false }, { it() }))
        assertFalse(routing.grant { calls += "append and Ready"; true })
        owned = false // Sticky confirmation remains for this same host, not a new capability guess.
        assertNull(routing.resolveTarget { calls += "native target after close"; 63 })
        assertTrue(routing.preInput { calls += "native after close"; false })
        assertTrue(routing.attachedFrame())
        assertTrue(calls.isEmpty())
        assertTrue(routing.preInput(allowBlocked = true) { calls += "cancel release capture"; true })
        assertTrue(routing.preInput(allowBlocked = true) { calls += "normal E close"; routing.close(); true })
        assertFalse(routing.attachedFrame())
        assertTrue(routing.nativeCallback({ calls += "stale native"; false }, { it() }))
        assertEquals(listOf("cancel release capture", "normal E close"), calls)
    }

    @Test
    fun `unowned pending shape change denies late grant and retains exact open close barriers before current native callback`() {
        CarriedContainerClientState.reset()
        try {
            var shapeValid = true
            val calls = mutableListOf<String>()
            val routing = SharedOverlayHostRouting(
                observe = { SharedOverlayHostRouting.Context(true, shapeValid, false,
                    CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose) },
                relinquish = { calls += "cleanup and save" },
            )
            assertTrue(routing.attachedFrame())
            assertTrue(CarriedContainerClientState.openRequested(2001))
            shapeValid = false
            assertNull(routing.resolveTarget { calls += "native pending target"; 63 })
            assertTrue(routing.preInput { calls += "overlay press"; false })
            assertTrue(routing.nativeCallback({ calls += "native press"; false }, { it() }))
            assertTrue(routing.attachedFrame())
            val late = CarriedAccessModel.State(2001, 2002, playerMain(9), 0, bankId = 0, containerId = 7)
            val accepted = routing.grant {
                calls += "append bank"
                CarriedContainerClientState.opened(late)
                calls += "Ready"
                true
            }
            assertFalse(accepted)
            // Same public receipt/barrier operations as acceptShared's denied-success path.
            CarriedContainerClientState.accept(late)
            assertTrue(CarriedContainerClientState.beginClosing(late.token))
            calls += "Close ${late.token}"
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            assertNull(routing.resolveTarget { calls += "native closing target"; 63 })
            assertTrue(routing.preInput { calls += "native while closing"; false })
            CarriedContainerClientState.closed(late.token - 1)
            assertNull(routing.resolveTarget { calls += "native target wrong Closed"; 63 })
            assertTrue(routing.preInput { calls += "native wrong Closed"; false })
            assertEquals(listOf("Close 2002"), calls)
            CarriedContainerClientState.closed(late.token)
            assertFalse(routing.preInput { calls += "stale overlay key"; true })
            routing.nativeCallback({ calls += "native key"; true }, { calls += "overlay scope"; it() })
            assertEquals(listOf("Close 2002", "cleanup and save", "native key"), calls)
            assertFalse(routing.grant { calls += "duplicate Ready"; true })
            assertFalse(routing.attachedFrame())
        } finally { CarriedContainerClientState.reset() }
    }

}

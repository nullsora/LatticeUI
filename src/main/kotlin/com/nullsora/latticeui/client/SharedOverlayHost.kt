package com.nullsora.latticeui.client

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.logging.LogUtils
import com.nullsora.latticeui.layout.CarriedContainerPlacement
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutStore
import com.nullsora.latticeui.layout.LayoutTransferFailure
import com.nullsora.latticeui.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedKind
import com.nullsora.latticeui.server.SharedOverlayPackets
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.AbstractFurnaceScreen
import net.minecraft.client.gui.screens.inventory.CraftingScreen
import net.minecraft.client.gui.screens.recipebook.RecipeUpdateListener
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.neoforged.neoforge.network.PacketDistributor
import org.lwjgl.glfw.GLFW
import java.util.function.BooleanSupplier
import java.util.function.Supplier
import kotlin.math.round

/** Additional layout only. The exact native Screen/menu still own slots, widgets and the sole cursor. */
class SharedOverlayHost private constructor(val screen: AbstractContainerScreen<*>) {
    private val client = Minecraft.getInstance()
    private val player = requireNotNull(client.player)
    private val connection = client.connection?.connection
    private val world = client.level
    val menu = screen.menu
    // Capture the environment once; do not adopt another environment during resize/removal.
    private val scope = clientLayoutScope(client)
    private val store = scope?.let { LayoutStore(client.gameDirectory.toPath().resolve("config/latticeui/layouts")) }
    private val session = scope?.let { store!!.open(it, LayoutKind.SHARED_OVERLAY) }
        ?: LayoutSession(LayoutKind.SHARED_OVERLAY)
    private val drawingPlan = ModuleDrawingPlanCache()
    private data class Pending(val requestId: Long, val source: Int, val stack: ItemStack,
        val kind: CarriedKind, val placement: CarriedContainerPlacement)
    private var pending: Pending? = null
    private val bindings = linkedMapOf<String, CarriedContainerPackets.State>()
    private var display = InventorySlotDisplay(emptyList())
    private var displayRevision = -1L
    private var bindingRevision = 0L
    private var displayBindingRevision = -1L
    private var lastAttemptedRevision = session.layoutRevision
    private var disposed = false
    private var serverEpoch = 0L
    private var nativeEventFrame: SharedOverlayInputFrame? = null
    private data class QueuedIntent(val tokens: List<Long>, val slot: Int, val button: Int, val type: ClickType)
    private val interactions = SharedOverlayInteractionSession<QueuedIntent>({ menu.stateId }, { command ->
        val next = command.intent
        PacketDistributor.sendToServer(SharedOverlayPackets.Intent(menu.containerId, command.epoch, command.revision, command.sequence,
            if (next.slot < firstSlot) next.tokens.filter { it in CarriedContainerClientState.readyTokens(menu.containerId) } else next.tokens,
            next.slot, next.button, next.type, command.nativeStateId))
    }, ::cancelGesture)
    private var rendering = false
    private var renderingDeferredSlots = false
    private val renderFrame = SharedOverlayRenderFrame()
    private var partialTick = 0f
    private var pointerX = 0.0
    private var pointerY = 0.0
    private var notice: Component? = null
    private var noticeUntil = 0L
    private var viewportWidth = -1
    private var viewportHeight = -1
    private var nativeBounds: UiRect? = null
    private var nativeShapeValid = true
    private var validatedSlotCount = -1
    private var nativePressedButton: Int? = null
    private var capturedButton: Int? = null
    private var controlsBounds: UiRect? = null
    private var controlGeometry: ControlModuleGeometry? = null
    private val controlButtons = mutableListOf<Button>()
    private val panelButtons = mutableListOf<Button>()
    private val bridge get() = screen as SharedOverlayScreenAccess
    private val panel = ManagementPanel(session, ::rebuildWidgets, ::clearNativeFocus,
        closeScreen = screen::onClose, resetLayout = ::resetLayout,
        exportFileName = { store?.exportPath(session)?.fileName?.toString() },
        listTransferFiles = { store?.listTransferFiles() ?: emptyList() },
        exportLayout = { store?.exportLayout(session) ?: LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
        importLayout = { name ->
            if (inputBlocked() || session.mode != LayoutMode.EDIT) LayoutTransferResult.Failed(LayoutTransferFailure.EDIT_REQUIRED)
            else if (store == null) LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION)
            else {
                endAll(false)
                store.importLayout(session, name)
            }
        },
        openExportDirectory = { path ->
            try { Util.getPlatform().openPath(path); true }
            catch (exception: Exception) { LogUtils.getLogger().warn("Could not open LatticeUI exports directory", exception); false }
        },
        endCarriedContainer = { id, remember -> endAccess(id, remember, true) },
    )
    private val routing = SharedOverlayHostRouting(::routingContext, ::relinquishHost)

    private fun routingContext(): SharedOverlayHostRouting.Context {
        nativeShapeValid = CarriedContainerAccess.hasNativeShape(menu, player.inventory)
        validatedSlotCount = menu.slots.size
        return SharedOverlayHostRouting.Context(sameNativeHost(), nativeShapeValid,
            CarriedContainerAccess.ownsInteractions(menu),
            pending != null || CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose)
    }

    private fun relinquishHost() {
        dispose(notifyServer = true)
        if (current === this) current = null
    }

    private fun live(): Boolean = !disposed && sameNativeHost()

    private fun sameNativeHost(): Boolean = client.screen === screen && client.player === player &&
        client.level === world && client.connection?.connection === connection && connection?.isConnected == true &&
        player.containerMenu === menu && player.isAlive && !player.isRemoved && !player.isSpectator &&
        client.gameMode?.hasInfiniteItems() == false

    private fun lifecycleLost(): Boolean = client.player !== player || client.level !== world ||
        client.connection?.connection !== connection || connection?.isConnected != true || !player.isAlive ||
        player.isRemoved || player.isSpectator || client.gameMode?.hasInfiniteItems() != false

    fun inputBlocked(): Boolean = !live() || !nativeShapeValid ||
        pending != null || interactions.waitingStock || CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose

    fun auxiliaryInputBlocked(): Boolean = routing.preInput { auxiliaryInputBlockedAttached() }

    private fun auxiliaryInputBlockedAttached(): Boolean {
        if (!synchronizeGeometry()) return false
        updatePointer()
        return inputBlocked() || session.mode == LayoutMode.EDIT || panel.hasPointerCapture || overlayAt(pointerX, pointerY)
    }

    private fun nativeGestureActive(): Boolean = nativePressedButton != null || bridge.`latticeui$sharedGestureActive`()
    private fun clearNativeFocus() { bridge.`latticeui$clearSharedFocus`() }
    private fun cancelGesture() {
        nativePressedButton = null
        bridge.`latticeui$cancelSharedGesture`()
        clearNativeFocus()
    }

    /** Recipe-book movement changes the body rectangle without necessarily calling Screen.init. */
    private fun synchronizeGeometry(force: Boolean = false): Boolean {
        // Validate scope at the callback/frame boundary, not per appended slot's hover query.
        if (!routing.attachedFrame()) return false
        val body = UiRect(screen.guiLeft.toDouble(), screen.guiTop.toDouble(), screen.xSize.toDouble(), screen.ySize.toDouble())
        val book = if (recipeScreen()) (screen as RecipeUpdateListener).recipeBookComponent else null
        val bounds = sharedOverlayProtectedBounds(body, screen.width, screen.height, book?.isVisible == true)
        if (!force && viewportWidth == screen.width && viewportHeight == screen.height && nativeBounds == bounds) return true
        pending = null // A pre-change grant must never activate against a stale placement.
        interactions.cancelNativeCallbacks()
        capturedButton = null
        panel.cancelInput()
        cancelGesture()
        // Resolve the new protection BEFORE resize and BEFORE any bank can be rendered/hit.
        session.setProtectedBounds(bounds)
        session.resize(screen.width, screen.height)
        nativeBounds = bounds
        viewportWidth = screen.width
        viewportHeight = screen.height
        session.collapsedCarriedContainerIds.toList().forEach { endAccess(it, true, true, rebuild = false) }
        refreshDisplay()
        rebuildWidgets()
        return true
    }

    private fun refreshDisplay() {
        val revision = session.layoutMetrics.calculationCount
        if (displayRevision == revision && displayBindingRevision == bindingRevision) return
        display = InventorySlotDisplay(session.visibleModuleViews, bindings.mapValues { (_, state) ->
            firstSlot + state.bankId * CarriedContainerAccess.SLOT_COUNT
        })
        displayRevision = revision
        displayBindingRevision = bindingRevision
        bridge.`latticeui$clearSharedHover`()
    }

    private fun persistCommitted(): Boolean {
        if (session.hasInputConsumption || session.layoutRevision == lastAttemptedRevision) return false
        lastAttemptedRevision = session.layoutRevision
        val previousWarning = warningKey()
        store?.saveIfChanged(session)
        return previousWarning != warningKey()
    }

    private fun warningKey(): String? = if (scope == null) "screen.latticeui.layout.no_scope" else store?.warning(session)?.translationKey

    private fun resetLayout(): Boolean {
        if (inputBlocked() || interactions.busy) return false
        if (nativeGestureActive()) {
            panel.showNotice(Component.translatable("screen.latticeui.reset.finish_drag")); return false
        }
        endAll(false)
        return session.resetToDefaultLayout()
    }

    private fun endAll(remember: Boolean, notifyServer: Boolean = true) {
        pending = null
        session.cancelInput()
        bindings.keys.toList().forEach { endAccess(it, remember, notifyServer, rebuild = false) }
    }

    private fun endAccess(id: String, remember: Boolean, notifyServer: Boolean, cancelNative: Boolean = true, rebuild: Boolean = true) {
        val old = bindings.remove(id) ?: return
        // Authorization is revoked before the module becomes an idle position preference.
        if (notifyServer) CarriedContainerClientState.closeWithoutRestore(old.token)
        else CarriedContainerClientState.invalidated(old.token)
        CarriedContainerAccess.setClientBank(menu, old.bankId, null)
        if (cancelNative) cancelGesture()
        session.endCarriedContainer(id, remember)
        bindingRevision++
        refreshDisplay()
        if (rebuild) rebuildWidgets()
    }

    fun keyPressed(keyCode: Int, scanCode: Int): Boolean = routing.preInput(
        allowBlocked = keyCode == GLFW.GLFW_KEY_ESCAPE || client.options.keyInventory.isActiveAndMatches(InputConstants.getKey(keyCode, scanCode)),
    ) { keyPressedAttached(keyCode, scanCode) }

    private fun keyPressedAttached(keyCode: Int, scanCode: Int): Boolean {
        if (!synchronizeGeometry()) return false
        val key = InputConstants.getKey(keyCode, scanCode)
        if (keyCode == GLFW.GLFW_KEY_ESCAPE || client.options.keyInventory.isActiveAndMatches(key)) {
            screen.onClose(); return true
        }
        if (inputBlocked()) {
            if (CarriedContainerKeyMappings.OPEN_KEY.isActiveAndMatches(key)) showNotice(
                if (CarriedContainerClientState.awaitingClose) "screen.latticeui.carried_container.closing"
                else "screen.latticeui.carried_container.pending")
            return true
        }
        if (session.mode == LayoutMode.EDIT) return true
        updatePointer()
        if (overlayAt(pointerX, pointerY)) { bridge.`latticeui$clearSharedHover`(); return true }
        if (!CarriedContainerKeyMappings.OPEN_KEY.isActiveAndMatches(key)) return false
        if (!renderFrame.stockInputAllowed) { showNotice("screen.latticeui.shared.unavailable_surface"); return true }
        if (interactions.busy) { showNotice("screen.latticeui.carried_container.pending"); return true }
        if (nativeGestureActive() || capturedButton != null || panel.hasPointerCapture) {
            showNotice("screen.latticeui.carried_container.finish_drag"); return true
        }
        val slot = menu.slots.firstOrNull { it.isActive && slotHit(it, pointerX, pointerY) } ?: return true
        val sourceIndex = CarriedContainerAccess.sourceInventoryIndex(slot, player.inventory)
        if (sourceIndex == null) {
            if (CarriedKind.of(slot.item) != null) showNotice("screen.latticeui.carried_container.illegal_source")
            return true
        }
        bindings.entries.firstOrNull { it.value.sourceInventoryIndex == sourceIndex }?.let {
            endAccess(it.key, true, true); return true
        }
        val sourceStack = player.inventory.getItem(sourceIndex)
        val kind = CarriedKind.of(sourceStack) ?: return true
        if (kind == CarriedKind.ENDER && bindings.values.any { it.kind == kind }) {
            showNotice("screen.latticeui.carried_container.already_open"); return true
        }
        val type = if (kind == CarriedKind.ENDER) ModuleType.CARRIED_ENDER else ModuleType.CARRIED_SHULKER
        val placement = session.planCarriedContainerOpen(CarriedContainerClientConfig.showTitleByDefault(kind), type)
        // The position pool can discard an occupied preference during preflight. A save failure
        // can introduce a warning, whose inset must be resolved before the next input/render.
        if (persistCommitted()) rebuildWidgets()
        if (placement == null) { showNotice("screen.latticeui.carried_container.no_room"); return true }
        val requestId = CarriedContainerClientState.nextRequestId()
        if (!CarriedContainerClientState.openSharedRequested(requestId, this)) return true
        pending = Pending(requestId, sourceIndex, sourceStack.copy(), kind, placement)
        cancelGesture()
        PacketDistributor.sendToServer(CarriedContainerPackets.Open(sourceIndex, requestId, menu.containerId))
        return true
    }

    fun mousePressed(x: Double, y: Double, button: Int): Boolean = routing.preInput { mousePressedAttached(x, y, button) }

    private fun mousePressedAttached(x: Double, y: Double, button: Int): Boolean {
        if (!synchronizeGeometry()) return false
        if (inputBlocked()) return true
        if (session.hasInputConsumption || panel.hasPointerCapture || capturedButton != null) return true
        // Banners paint above panel/widgets, so they must own the press before either target.
        if (bannerAt(x, y)) {
            capturedButton = button
            clearNativeFocus()
            return true
        }
        if (panel.capturePointerIfInside(x, y, button)) {
            capturedButton = button
            panelButtons.firstOrNull { it.isMouseOver(x, y) }?.mouseClicked(x, y, button)
            clearNativeFocus()
            return true
        }
        val geometry = controlGeometry
        if (geometry != null && geometry.buttons.indices.any { geometry.visibleButton(it).contains(x, y) }) {
            capturedButton = button
            val widgetX = geometry.widgetMouseX(x)
            val widgetY = geometry.widgetMouseY(y)
            controlButtons.firstOrNull { it.isMouseOver(widgetX, widgetY) }?.mouseClicked(widgetX, widgetY, button)
            clearNativeFocus()
            return true
        }
        if (session.mode == LayoutMode.EDIT) {
            session.mouseClicked(x, y, button)
            clearNativeFocus()
            return true
        }
        if (overlayAt(x, y) || moduleAt(x, y) && !display.visibleSlotIndices.any { display.hits(it, x, y) }) {
            capturedButton = button
            clearNativeFocus()
            return true
        }
        if (button == 0 || button == 1) nativePressedButton = button
        return false // In particular: original furnace widgets/recipe-book input remain original.
    }

    fun mouseDragged(x: Double, y: Double, button: Int): Boolean = routing.preInput { mouseDraggedAttached(x, y, button) }

    private fun mouseDraggedAttached(x: Double, y: Double, button: Int): Boolean {
        if (!synchronizeGeometry()) return false
        if (inputBlocked()) return true
        if (session.mode == LayoutMode.EDIT || session.hasInputConsumption) {
            session.mouseDragged(x, y, button)
            refreshDisplay()
            if (session.visibleModuleViews.firstOrNull { it.type == ModuleType.INVENTORY_CONTROLS }?.displayBounds != controlsBounds)
                rebuildWidgets()
            return true
        }
        if (capturedButton != null || panel.hasPointerCapture || overlayAt(x, y)) return true
        if (interactions.busy) return false // Defer the complete native callback, not its item commands alone.
        val ender = bindings.entries.firstOrNull { it.value.kind == CarriedKind.ENDER }
        val source = ender?.let { sourceSlot(it.value) }
        if (ender != null && source != null && slotHit(source, x, y) && bridge.`latticeui$sharedMayEnroll`(source)) {
            endAccess(ender.key, true, true)
            showNotice("screen.latticeui.ender.redrag")
            return true
        }
        return moduleAt(x, y) && !display.visibleSlotIndices.any { display.hits(it, x, y) }
    }

    fun mouseReleased(x: Double, y: Double, button: Int): Boolean = routing.preInput(allowBlocked = true) { mouseReleasedAttached(x, y, button) }

    private fun mouseReleasedAttached(x: Double, y: Double, button: Int): Boolean {
        if (!synchronizeGeometry()) return false
        if (inputBlocked()) {
            capturedButton = null
            panel.cancelInput()
            cancelGesture()
            return true
        }
        if (capturedButton != null || panel.hasPointerCapture) {
            if (capturedButton == button) capturedButton = null
            panel.releasePointerCapture(button)
            clearNativeFocus()
            return true
        }
        if (session.mode == LayoutMode.EDIT || session.hasInputConsumption) {
            session.mouseReleased(x, y, button)
            rebuildWidgets()
            return true
        }
        if (interactions.busy) return false // Preserve release/double-click bookkeeping in the same FIFO.
        val ender = bindings.entries.firstOrNull { it.value.kind == CarriedKind.ENDER }
        if (ender != null && sourceSlot(ender.value)?.let { bridge.`latticeui$sharedEnrolled`(it) } == true) {
            endAccess(ender.key, true, true)
            showNotice("screen.latticeui.ender.redrag")
            return true
        }
        // A native drag must finish on its slotless inside target, not be stranded by the panel.
        if (nativePressedButton == button || bridge.`latticeui$sharedGestureActive`()) return false
        if (overlayAt(x, y) || moduleAt(x, y) && !display.visibleSlotIndices.any { display.hits(it, x, y) }) return true
        return false
    }

    fun mouseScrolled(x: Double, y: Double, amount: Double): Boolean = routing.preInput { mouseScrolledAttached(x, y, amount) }

    private fun mouseScrolledAttached(x: Double, y: Double, amount: Double): Boolean {
        if (!synchronizeGeometry()) return false
        if (inputBlocked() || bannerAt(x, y)) return true
        if (panel.mouseScrolled(x, y, amount)) return true
        return session.mode == LayoutMode.EDIT || overlayAt(x, y) || moduleAt(x, y)
    }

    internal fun mayAccept(state: CarriedContainerPackets.State): Boolean = routing.grant { live() &&
        state.requestId == pending?.requestId && state.containerId == menu.containerId &&
        CarriedContainerAccess.hasNativeShape(menu, player.inventory) }

    internal fun rejectRequest(requestId: Long) {
        if (pending?.requestId != requestId) return
        pending = null
        showNotice("screen.latticeui.carried_container.unavailable")
    }

    internal fun acceptState(state: CarriedContainerPackets.State): Boolean {
        if (!synchronizeGeometry()) return false
        val request = pending ?: return false
        if (!mayAccept(state)) return false
        pending = null
        if (state.status != 0 || state.token <= 0) {
            showNotice(when (state.status) {
                1 -> if (state.kind == CarriedKind.ENDER) "screen.latticeui.ender.disabled" else "screen.latticeui.shulker.disabled"
                2 -> "screen.latticeui.carried_container.illegal_source"
                3 -> "screen.latticeui.carried_container.already_open"
                6 -> "screen.latticeui.shulker.unmaterialized_loot"
                else -> "screen.latticeui.carried_container.unavailable"
            })
            return false
        }
        if (state.epoch <= 0 || serverEpoch != 0L && state.epoch != serverEpoch) return false
        val source = player.inventory.getItem(request.source)
        if (state.sourceInventoryIndex != request.source || state.kind != request.kind || source.count < 1 ||
            CarriedKind.of(source) != request.kind || !ItemStack.matches(request.stack, source) ||
            request.kind == CarriedKind.SHULKER && (source.count != 1 || CarriedContainerAccess.hasUnmaterializedLoot(source))) {
            showNotice("screen.latticeui.carried_container.unavailable"); return false
        }
        val view = session.activateCarriedContainer(request.placement)
        if (view == null) { showNotice("screen.latticeui.carried_container.no_room"); return false }
        // Exact State, live host and visible geometry came first. Transient menus require the
        // validated client bank BEFORE ensureSlots; failure must remove that mirror again.
        CarriedContainerAccess.setClientBank(menu, state.bankId, state.kind, state.token)
        if (!CarriedContainerAccess.ensureSlots(menu)) {
            CarriedContainerAccess.setClientBank(menu, state.bankId, null)
            session.endCarriedContainer(view.instanceId, false)
            showNotice("screen.latticeui.carried_container.unavailable"); return false
        }
        // Pin actual ownership for this exact host before a later Close can clear its mirror.
        // Never infer it merely from supportsMenu or the presence of layout controls.
        routing.attachedFrame()
        bindings[view.instanceId] = state
        serverEpoch = state.epoch
        CarriedContainerAccess.confirmClientHost(menu)
        interactions.bind(serverEpoch)
        bindingRevision++
        rebuildWidgets()
        return true
    }

    internal fun invalidated(state: CarriedContainerPackets.State) {
        val id = bindings.entries.firstOrNull {
            it.value.token == state.token && it.value.containerId == state.containerId && it.value.bankId == state.bankId
        }?.key ?: return
        endAccess(id, true, false)
        showNotice(if (state.status == 7) "screen.latticeui.ender.redrag" else "screen.latticeui.carried_container.unavailable")
    }

    /** Return true to suppress vanilla. Only the original Screen generates inventory gestures. */
    fun slotClicked(slot: Slot?, slotId: Int, button: Int, type: ClickType): Boolean = routing.preInput { slotClickedAttached(slot, slotId, button, type) }

    private fun slotClickedAttached(slot: Slot?, slotId: Int, button: Int, type: ClickType): Boolean {
        val index = slot?.index ?: slotId
        if (session.mode == LayoutMode.EDIT || !live() || !CarriedContainerAccess.hasNativeShape(menu, player.inventory)) return true
        val continuation = CarriedContainerClientState.mayContinueNativeClick(menu.containerId, index, firstSlot)
        if (inputBlocked() && !continuation) return true
        val tokens = CarriedContainerClientState.readyTokens(menu.containerId)
        if (serverEpoch == 0L) return index >= firstSlot
        if (!renderFrame.stockInputAllowed) { showNotice("screen.latticeui.shared.unavailable_surface"); return true }
        if (type == ClickType.CLONE) return true
        val touched = bindings.filterValues { state ->
            slot?.let { CarriedContainerAccess.sourceInventoryIndex(it, player.inventory) == state.sourceInventoryIndex } == true ||
                type == ClickType.SWAP && button == state.sourceInventoryIndex
        }
        if (type == ClickType.QUICK_CRAFT && AbstractContainerMenu.getQuickcraftHeader(button) == 1 &&
            touched.values.any { it.kind == CarriedKind.SHULKER }) return true
        // Both native and external intents are authoritative once this exact host is confirmed.
        // Never hand a bank index to machine prediction, and never predict newer native cursor
        // changes while an older bank snapshot can still arrive. One wire intent at a time.
        interactions.submit(QueuedIntent(tokens, index, button, type))
        return true
    }

    private fun acceptStock(snapshot: SharedOverlayPackets.Snapshot) {
        if (!live() || snapshot.containerId != menu.containerId || snapshot.stock.epoch != serverEpoch || snapshot.stock.owner != player.uuid) return
        // A tick snapshot sent after Open but before Ready can contain only the earlier
        // ready banks. It is not a Ready acknowledgement or a denial of our pending grant.
        if (interactions.waitingStock && bindings.values.any { binding -> snapshot.stock.banks.none { it.token == binding.token } }) return
        interactions.receive(SharedOverlayInteractionSession.Receipt(snapshot.stock.epoch, snapshot.stock.revision,
            snapshot.sequence, snapshot.nativeStateId, snapshot.status)) { applyCursor ->
            val incoming = snapshot.stock.banks.associateBy { it.token }
            snapshot.stock.banks.forEach { bank ->
                val binding = bindings.values.firstOrNull { it.token == bank.token && it.bankId == bank.bankId } ?: return@forEach
                bank.items.forEachIndexed { local, item ->
                    CarriedContainerAccess.interactionSlot(menu, firstSlot + binding.bankId * 27 + local)?.set(item.copy())
                }
            }
            bindings.toMap().forEach { (id, state) -> if (state.token !in incoming) endAccess(id, true, false, cancelNative = false) }
            if (applyCursor) {
                // Host snapshots do not cover missing main/hotbar, armor or offhand cells.
                // Apply the associated REAL player indices, never InventoryMenu slot IDs.
                snapshot.stock.playerInventory.forEachIndexed { index, item -> player.inventory.setItem(index, item.copy()) }
                menu.carried = snapshot.stock.cursor.copy()
            }
            if (snapshot.status != 0) {
                showNotice(if (snapshot.status == 8) "screen.latticeui.shared.special_click_policy" else "screen.latticeui.carried_container.unavailable")
            }
        }
    }

    fun nativeInput(input: BooleanSupplier): Boolean {
        val frame = SharedOverlayInputFrame(Util.getMillis(), Screen.hasShiftDown(), Screen.hasControlDown(), Screen.hasAltDown())
        return routing.nativeCallback({ input.asBoolean }) { native ->
            interactions.nativeEvent(frame) { event ->
                if (!live() || inputBlocked()) { cancelGesture(); return@nativeEvent true }
                val previous = nativeEventFrame
                nativeEventFrame = event
                try { CarriedContainerClientState.withNativeInput(menu.containerId, { token ->
                    try { if (!lifecycleLost()) PacketDistributor.sendToServer(CarriedContainerPackets.Close(token)) }
                    finally { cancelGesture() }
                }, native) } finally { nativeEventFrame = previous }
            }
        }
    }
    fun eventTime(): Long? = nativeEventFrame?.time
    fun eventShift(): Boolean? = nativeEventFrame?.shift
    fun eventControl(): Boolean? = nativeEventFrame?.control
    fun eventAlt(): Boolean? = nativeEventFrame?.alt
    fun deferReleaseCursorCheck(): Boolean {
        if (serverEpoch == 0L) return false
        interactions.afterIntents { if (live()) bridge.`latticeui$sharedReleaseCursorSettled`() }
        return true
    }

    fun nativeRelease(button: Int, input: BooleanSupplier): Boolean = nativeInput {
        try { input.asBoolean } finally { if (nativePressedButton == button) nativePressedButton = null }
    }

    fun resolveSlotTarget(resolve: Supplier<Slot?>): Slot? = routing.resolveTarget { resolve.get() }

    /** findSlot and frame entry validate the complete table once. Its per-slot hover/render
     * callbacks only check the count, so an append during that callback is noticed without
     * scanning all 972 appended slots again for each individual slot. */
    private fun slotTargetsAttached(): Boolean {
        if (disposed) return false
        return menu.slots.size == validatedSlotCount || routing.attachedFrame()
    }

    /** null means no overlay override: the private native isHovering must run unchanged.
     * A still-owned/pending malformed table returns false, never a fabricated hit. */
    fun slotHitOverride(slot: Slot, mouseX: Double, mouseY: Double): Boolean? =
        if (!isBankSlot(slot) && !renderFrame.nativeStockVisible && !recipeScreen() && !CarriedContainerAccess.ownsInteractions(menu)) null
        else if (slotTargetsAttached()) slotHit(slot, mouseX, mouseY) else null

    private val firstSlot: Int get() = CarriedContainerAccess.nativeSlotCount(menu)
    fun isBankSlot(slot: Slot): Boolean = slot.index >= firstSlot
    fun externalSlots(): List<Slot> = CarriedContainerAccess.externalSlots(menu)
    fun externalSlotAt(x: Double, y: Double): Slot? = externalSlots().firstOrNull { it.isActive && slotHit(it, x, y) }
    private fun sourceSlot(state: CarriedContainerPackets.State): Slot? = menu.slots.firstOrNull {
        it.index < firstSlot && CarriedContainerAccess.sourceInventoryIndex(it, player.inventory) == state.sourceInventoryIndex
    }
    fun slotRect(slot: Slot): UiRect? = if (isBankSlot(slot)) display.rect(slot.index) else
        UiRect((screen.guiLeft + slot.x).toDouble(), (screen.guiTop + slot.y).toDouble(), 16.0, 16.0)

    fun slotHit(slot: Slot, mouseX: Double, mouseY: Double): Boolean {
        if (!slotTargetsAttached()) return false
        val x = if (rendering) pointerX else mouseX
        val y = if (rendering) pointerY else mouseY
        if (panel.blocksInventoryInput(x, y) || inputBlocked() || overlayAt(x, y)) return false
        if (isBankSlot(slot)) return renderFrame.stockInputAllowed && display.hits(slot.index, x, y)
        if (nativeBodyHidden() || !renderFrame.nativeStockVisible) return false
        val rect = slotRect(slot) ?: return false
        return x >= rect.left - 1 && x < rect.right + 1 && y >= rect.top - 1 && y < rect.bottom + 1
    }

    fun moduleAt(x: Double, y: Double): Boolean = !disposed && (session.hasVisibleModuleAt(x, y) || overlayAt(x, y))
    fun bankSlotAt(x: Double, y: Double): Boolean = !inputBlocked() && session.mode == LayoutMode.USE &&
        renderFrame.stockInputAllowed && !overlayAt(x, y) && display.visibleSlotIndices.any { display.hits(it, x, y) }
    fun bankAtPointer(): Boolean { updatePointer(); return bankSlotAt(pointerX, pointerY) }
    fun blocksNativeTooltip(): Boolean = !disposed && (session.mode == LayoutMode.EDIT || inputBlocked() || moduleAt(pointerX, pointerY))
    fun suppressSlotTooltip(): Boolean = !disposed && (session.mode == LayoutMode.EDIT || inputBlocked() || overlayAt(pointerX, pointerY) ||
        !renderingDeferredSlots && (nativeBodyHidden() || session.hasVisibleModuleAt(pointerX, pointerY)))
    private fun recipeScreen() = screen is AbstractFurnaceScreen<*> || screen is CraftingScreen
    fun nativeBodyHidden(): Boolean = recipeScreen() && screen.width < 379 && (screen as RecipeUpdateListener).recipeBookComponent.isVisible
    fun defersOverlayRender(): Boolean = !disposed
    fun deferNativeCursor(): Boolean = synchronizeGeometry() && defersOverlayRender()
    private val overlayRenderZ: Float get() = if (defersOverlayRender()) 2000f else 0f

    /** Screen.Post always exists even when a narrow recipe book skips the base render.
     * One final overlay pass owns our bank/widgets and the deferred native cursor. */
    private fun renderOverlay(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (!beginRender(partialTick)) return
        if (!renderFrame.paintOverlay()) { endRender(); return }
        gui.flush()
        gui.pose().pushPose()
        renderingDeferredSlots = true
        try {
            // Above native recipe alternatives (z=1000), but still below our sole native cursor.
            gui.pose().translate(0f, 0f, overlayRenderZ)
            renderModules(gui)
            bridge.`latticeui$renderSharedSlotsAndCursor`(gui, mouseX, mouseY, partialTick, { renderForeground(gui, mouseX, mouseY) }, renderFrame.drawsCursor)
        } finally { renderingDeferredSlots = false; gui.pose().popPose(); endRender() }
    }
    private fun overlayAt(x: Double, y: Double): Boolean = panel.blocksPointer(x, y) ||
        controlsBounds?.contains(x, y) == true || bannerAt(x, y)
    private fun bannerAt(x: Double, y: Double): Boolean = warningKey() != null && warningBounds().contains(x, y) ||
        Util.getMillis() < noticeUntil && noticeBounds().contains(x, y)
    private fun warningBounds() = UiRect(0.0, (screen.height - 19).coerceAtLeast(0).toDouble(), screen.width.toDouble(), 19.0)
    private fun noticeBounds() = UiRect(0.0, (screen.height - 38).coerceAtLeast(0).toDouble(), screen.width.toDouble(), 19.0)

    fun renderSlot(gui: GuiGraphics, slot: Slot, render: Runnable) {
        if (!slotTargetsAttached()) { render.run(); return }
        if (!isBankSlot(slot)) { render.run(); return }
        if (!nativeShapeValid) return
        if (defersOverlayRender() && !renderingDeferredSlots) return
        val rect = display.rect(slot.index) ?: return
        gui.pose().pushPose()
        try {
            gui.pose().translate((rect.left - screen.guiLeft - slot.x).toFloat(), (rect.top - screen.guiTop - slot.y).toFloat(), 0f)
            render.run()
        } finally { gui.pose().popPose() }
    }

    fun snapbackCoordinate(slot: Slot, x: Boolean): Int = display.rect(slot.index)?.let {
        round(if (x) it.left - screen.guiLeft else it.top - screen.guiTop).toInt()
    } ?: if (x) slot.x else slot.y
    fun snapbackFraction(slot: Slot?, x: Boolean): Float {
        val rect = slot?.let { display.rect(it.index) } ?: return 0f
        val coordinate = if (x) rect.left - screen.guiLeft else rect.top - screen.guiTop
        return (coordinate - round(coordinate)).toFloat()
    }
    private fun updatePointer() {
        val window = client.window
        pointerX = client.mouseHandler.xpos() * window.guiScaledWidth.toDouble() / window.screenWidth.coerceAtLeast(1)
        pointerY = client.mouseHandler.ypos() * window.guiScaledHeight.toDouble() / window.screenHeight.coerceAtLeast(1)
    }
    fun beginRender(partialTick: Float): Boolean {
        if (!synchronizeGeometry()) return false
        refreshDisplay(); updatePointer(); this.partialTick = partialTick; rendering = true
        return true
    }
    fun beginScreenFrame(partialTick: Float) { renderFrame.begin(false); this.partialTick = partialTick; updatePointer() }
    fun nativeSurfaceRendered() { renderFrame.nativeSurface() }
    fun recipeSurfaceRendered() { renderFrame.recipeSurface() }
    fun endRender() { rendering = false }
    fun cursorFraction(x: Boolean, integerMouse: Int): Float = ((if (x) pointerX else pointerY) - integerMouse).toFloat()

    fun renderBackground(gui: GuiGraphics) {
        if (disposed) return
        if (!defersOverlayRender()) renderModules(gui)
        // Native source markers remain in the background, underneath native item icons.
        bindings.values.forEach { state ->
            sourceSlot(state)?.takeUnless { nativeBodyHidden() }?.let { slot -> slotRect(slot)?.let { rect ->
                gui.pose().pushPose()
                try { gui.pose().translate((rect.left - 1).toFloat(), (rect.top - 1).toFloat(), 0f); gui.fill(0, 0, 18, 18, 0xA080D998.toInt()) }
                finally { gui.pose().popPose() }
            } }
        }
    }

    private fun renderModules(gui: GuiGraphics) {
        if (disposed) return
        val modules = session.visibleModuleViews
        LatticeModuleRenderer.render(gui, screen.width, screen.height, session.mode,
            if (session.mode == LayoutMode.EDIT) session.editGridGuide(panel.gridReferenceInstanceId) else null,
            modules, drawingPlan.forLayout(session.layoutMetrics.calculationCount, modules),
            bindings.filterValues { it.kind == CarriedKind.SHULKER }.mapValues { (_, state) ->
                (ShulkerBoxBlock.getColorFromItem(player.inventory.getItem(state.sourceInventoryIndex).item)
                    ?.textureDiffuseColor ?: 0x9966B3) or 0xFF000000.toInt()
            })
        bindings.forEach { (id, state) ->
            modules.firstOrNull { it.instanceId == id && it.variantId == "titled" }?.displayBounds?.let { bounds ->
                val name = title(state) ?: return@let
                val font = client.font
                val clipped = if (font.width(name) <= 156) name else Component.literal(font.substrByWidth(name, 156 - font.width("…")).string + "…")
                gui.pose().pushPose()
                try { gui.pose().translate(bounds.left.toFloat(), bounds.top.toFloat(), 0f); ClientText.draw(gui, font, clipped, 3, 0, 156, -1) }
                finally { gui.pose().popPose() }
            }
        }
    }

    /** Native foreground event: local pose, after slots/labels but BEFORE the original cursor. */
    fun renderForeground(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        if (disposed) return
        if (defersOverlayRender() && !renderingDeferredSlots) return
        if (!defersOverlayRender()) bridge.`latticeui$renderExternalSlots`(gui, mouseX, mouseY, partialTick)
        gui.flush()
        gui.pose().pushPose()
        try {
            gui.pose().translate(-screen.guiLeft.toFloat(), -screen.guiTop.toFloat(), 350f)
            panel.render(gui, client.font, mouseX, mouseY, partialTick)
            controlGeometry?.let { geometry ->
                gui.pose().pushPose()
                try {
                    gui.pose().translate(geometry.fractionX, geometry.fractionY, 0f)
                    controlButtons.forEach { it.render(gui, geometry.renderMouseX(pointerX), geometry.renderMouseY(pointerY), partialTick) }
                } finally { gui.pose().popPose() }
            }
            gui.flush() // Covered widget text/decorations must not be batched after the banners.
            fun banner(rect: UiRect, text: Component) {
                gui.fill(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt(), 0xE0982929.toInt())
                ClientText.draw(gui, client.font, text, 6, rect.top.toInt() + 4, (screen.width - 12).coerceAtLeast(0), -1)
            }
            if (Util.getMillis() < noticeUntil) notice?.let { banner(noticeBounds(), it) }
            warningKey()?.let { banner(warningBounds(), Component.translatable(it)) }
        } finally { gui.pose().popPose() }
        gui.flush()
    }

    fun renderPost(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        if (disposed) return
        renderOverlay(gui, mouseX, mouseY, partialTick)
        if (session.mode != LayoutMode.USE || overlayAt(pointerX, pointerY) || !menu.carried.isEmpty) return
        gui.pose().pushPose()
        try {
            gui.pose().translate(0f, 0f, overlayRenderZ)
            bindings.forEach { (id, state) ->
                session.visibleModuleViews.firstOrNull { it.instanceId == id && it.variantId == "titled" }?.displayBounds?.let { bounds ->
                    if (bounds.contains(pointerX, pointerY) && pointerY < bounds.top + 9)
                        title(state)?.let { gui.renderTooltip(client.font, it, mouseX, mouseY) }
                }
            }
        } finally { gui.pose().popPose() }
    }

    /** Screen renders a deferred widget tooltip once, after its render callback. Keep that native
     * path/positioner, but elevate only our hovered widget and discard covered native tooltips.
     * Tooltip z=400 stays above controls z=350 and below the native cursor's additional z=600. */
    fun renderDeferredTooltip(gui: GuiGraphics, lines: List<FormattedCharSequence>, render: Runnable) {
        if (disposed) { render.run(); return }
        val widgets = when {
            bannerAt(pointerX, pointerY) -> emptyList()
            panel.blocksPointer(pointerX, pointerY) -> panelButtons
            controlsBounds?.contains(pointerX, pointerY) == true -> controlButtons
            else -> emptyList()
        }
        // Native render hover includes scissoring and disabled-widget hints; isMouseOver also
        // requires active=true and would incorrectly discard those native queued tooltips.
        val ours = widgets.any { it.visible && it.isHovered && it.tooltip?.toCharSequence(client) === lines }
        if (!ours && (session.mode == LayoutMode.EDIT || inputBlocked() || moduleAt(pointerX, pointerY))) return
        if (!ours) { render.run(); return }
        gui.pose().pushPose()
        try {
            gui.pose().translate(0f, 0f, overlayRenderZ)
            render.run()
        } finally { gui.pose().popPose() }
    }

    private fun title(state: CarriedContainerPackets.State): Component? = if (state.kind == CarriedKind.ENDER)
        Component.translatable("container.enderchest") else player.inventory.getItem(state.sourceInventoryIndex).takeUnless { it.isEmpty }?.hoverName
    private fun showNotice(key: String) { notice = Component.translatable(key); noticeUntil = Util.getMillis() + 4000 }

    private fun rebuildWidgets() {
        if (disposed) return
        clearNativeFocus()
        refreshDisplay()
        controlButtons.forEach { bridge.`latticeui$removeSharedWidget`(it) }
        panelButtons.forEach { bridge.`latticeui$removeSharedWidget`(it) }
        controlButtons.clear(); panelButtons.clear()
        // Fallback is runtime-only; never relocate the saved control module to evade a host.
        controlsBounds = panel.sharedControlsBounds()
        controlGeometry = ControlModuleGeometry(controlsBounds!!)
        persistCommitted() // Any newly raised disk warning must affect this very rebuild's inset.
        fun addControl(index: Int, label: String, tooltip: String, action: () -> Unit) {
            val rect = controlGeometry!!.widgetButton(index)
            val button = Button.builder(Component.literal(label)) { action() }
                .bounds(rect.left.toInt(), rect.top.toInt(), rect.width.toInt(), rect.height.toInt())
                .tooltip(Tooltip.create(Component.translatable(tooltip))).build()
            bridge.`latticeui$addSharedWidget`(button)
            controlButtons += button
        }
        addControl(0, "E", if (session.mode == LayoutMode.USE) "screen.latticeui.mode.switch_to_edit" else "screen.latticeui.mode.switch_to_use") {
            if (!inputBlocked() && !interactions.busy) {
                if (panel.toggleEditMode(menu.carried.isEmpty, nativeGestureActive())) {
                    cancelGesture()
                    rebuildWidgets()
                } else showNotice("screen.latticeui.inventory.edit_requires_empty_cursor")
            }
        }
        addControl(1, "⚙", if (panel.isOpen) "screen.latticeui.manage.close" else "screen.latticeui.manage.open") {
            if (!inputBlocked() && !interactions.busy) { panel.toggleOpen(); clearNativeFocus(); rebuildWidgets() }
        }
        panel.rebuild(screen.width, screen.height, if (warningKey() != null) 19 else 0, controlsBounds) { button ->
            bridge.`latticeui$addSharedWidget`(button)
            button.also(panelButtons::add)
        }
    }

    private fun dispose(notifyServer: Boolean) {
        if (disposed) return
        routing.close()
        capturedButton = null
        panel.cancelInput()
        endAll(true, notifyServer)
        session.close()
        persistCommitted()
        // Unowned relinquishment must not reset the native gesture/hover: this same key or
        // release may still need its original native target. Remove ONLY our widgets/focus.
        (controlButtons + panelButtons).forEach { button ->
            button.tooltip?.toCharSequence(client)?.let { (screen as SharedOverlayTooltipAccess).`latticeui$discardSharedTooltip`(it) }
            button.setTooltip(null)
            bridge.`latticeui$removeSharedWidget`(button)
        }
        controlButtons.clear(); panelButtons.clear()
        controlsBounds = null; controlGeometry = null; nativePressedButton = null
        rendering = false; renderingDeferredSlots = false
        display = InventorySlotDisplay(emptyList())
        warningKey()?.let { client.gui.setOverlayMessage(Component.translatable(it), false) }
        disposed = true
        interactions.close()
    }

    companion object {
        private var current: SharedOverlayHost? = null
        @JvmStatic fun find(screen: Screen): SharedOverlayHost? = current?.takeIf { !it.disposed && it.screen === screen }
        @JvmStatic fun initialized(screen: Screen) {
            val client = Minecraft.getInstance()
            val exactHost = screen is AbstractContainerScreen<*> && screen.menu !is net.minecraft.world.inventory.InventoryMenu &&
                screen !is LatticeInventoryScreen && screen !is net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
            if (!exactHost || client.player == null || client.gameMode?.hasInfiniteItems() != false) return
            if (client.player?.containerMenu !== screen.menu || !CarriedContainerAccess.hasNativeShape(screen.menu, client.player!!.inventory)) return
            if (current?.screen !== screen) { current?.dispose(true); current = SharedOverlayHost(screen) }
            current?.synchronizeGeometry(force = true)
        }
        @JvmStatic fun removed(screen: Screen) {
            find(screen)?.let { it.dispose(!it.lifecycleLost()) }
            if (current?.screen === screen) current = null
        }
        @JvmStatic fun checkLifecycle() {
            current?.let {
                if (it.lifecycleLost()) CarriedContainerClientState.resetForLifecycle()
                else if (!it.live()) { it.dispose(true); current = null }
                else it.synchronizeGeometry()
            }
        }
        @JvmStatic fun reset() { current?.dispose(false); current = null }
        @JvmStatic fun acceptSnapshot(snapshot: SharedOverlayPackets.Snapshot) { current?.acceptStock(snapshot) }
    }
}

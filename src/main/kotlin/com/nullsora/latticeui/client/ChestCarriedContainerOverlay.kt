package com.nullsora.latticeui.client

import com.mojang.blaze3d.platform.InputConstants
import com.nullsora.latticeui.layout.CarriedContainerPlacement
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.mixin.ChestScreenInputAccess
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedKind
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.network.chat.Component
import net.neoforged.neoforge.network.PacketDistributor
import org.lwjgl.glfw.GLFW
import java.util.function.BooleanSupplier
import kotlin.math.round

/** Issue 14 only: one transient shulker beside the exact vanilla chest screen and menu. */
class ChestCarriedContainerOverlay private constructor(val screen: ContainerScreen) {
    private val client = Minecraft.getInstance()
    private val player = requireNotNull(client.player)
    private val connection = client.connection?.connection
    private val world = client.level
    val menu = screen.menu
    private val session = LayoutSession(LayoutKind.SHARED_OVERLAY, listOf(ModuleType.CARRIED_SHULKER))
    private val drawingPlan = ModuleDrawingPlanCache()
    private data class Pending(val requestId: Long, val source: Int, val stack: ItemStack, val placement: CarriedContainerPlacement)
    private var pending: Pending? = null
    private var binding: CarriedContainerPackets.State? = null
    private var moduleId: String? = null
    private var display = InventorySlotDisplay(emptyList())
    private var disposed = false
    private var rendering = false
    private var pointerX = 0.0
    private var pointerY = 0.0
    private var notice: Component? = null
    private var noticeUntil = 0L
    private var viewportWidth = -1
    private var viewportHeight = -1

    private fun live(): Boolean = !disposed && client.screen === screen && client.player === player &&
        client.level === world && client.connection?.connection === connection && connection?.isConnected == true &&
        player.containerMenu === menu && player.isAlive && !player.isRemoved && !player.isSpectator &&
        client.gameMode?.hasInfiniteItems() == false

    private fun lifecycleLost(): Boolean = client.player !== player || client.level !== world ||
        client.connection?.connection !== connection || connection?.isConnected != true || !player.isAlive ||
        player.isRemoved || player.isSpectator || client.gameMode?.hasInfiniteItems() != false

    fun inputBlocked(): Boolean = !live() || pending != null || CarriedContainerClientState.awaitingOpen ||
        CarriedContainerClientState.awaitingClose

    private fun cancelGesture() { (screen as ChestScreenInputAccess).`latticeui$cancelChestGesture`() }

    private fun resized() {
        if (viewportWidth == screen.width && viewportHeight == screen.height) return
        val hadAccess = binding != null || pending != null
        // Do not let a pre-resize press or receipt operate at old coordinates.
        pending = null
        endAccess(notifyServer = true)
        session.resize(screen.width, screen.height)
        viewportWidth = screen.width; viewportHeight = screen.height
        cancelGesture()
        if (hadAccess) showNotice(if (planPlacement() == null) "screen.latticeui.carried_container.no_room"
            else "screen.latticeui.carried_container.unavailable")
    }

    private fun planPlacement(): CarriedContainerPlacement? {
        // Fixed right-hand prototype position. No saved public layout or automatic avoidance.
        return session.planChestPrototypeShulker(UiRect(screen.guiLeft.toDouble(), screen.guiTop.toDouble(),
            screen.xSize.toDouble(), screen.ySize.toDouble()), CarriedContainerClientConfig.showTitleByDefault(CarriedKind.SHULKER))
    }

    fun keyPressed(keyCode: Int, scanCode: Int): Boolean {
        val key = InputConstants.getKey(keyCode, scanCode)
        // Escape / inventory-close remain available even while a receipt is pending.
        if (keyCode == GLFW.GLFW_KEY_ESCAPE || client.options.keyInventory.isActiveAndMatches(key)) return false
        if (!CarriedContainerKeyMappings.OPEN_KEY.isActiveAndMatches(key)) return inputBlocked()
        if (inputBlocked()) {
            showNotice(if (CarriedContainerClientState.awaitingClose) "screen.latticeui.carried_container.closing"
                else "screen.latticeui.carried_container.pending")
            return true
        }
        if ((screen as ChestScreenInputAccess).`latticeui$chestGestureActive`()) {
            showNotice("screen.latticeui.carried_container.finish_drag"); return true
        }
        updatePointer()
        val slot = menu.slots.firstOrNull { it.index < firstSlot && it.isActive && slotHit(it, pointerX, pointerY) } ?: return true
        if (slot.container !== player.inventory || slot.containerSlot !in 0..35) {
            showNotice("screen.latticeui.carried_container.illegal_source"); return true
        }
        val kind = CarriedKind.of(slot.item) ?: return true
        if (kind == CarriedKind.ENDER) {
            showNotice("screen.latticeui.chest_prototype.shulker_only"); return true
        }
        if (binding?.sourceInventoryIndex == slot.containerSlot) { endAccess(true); return true }
        if (binding != null) { showNotice("screen.latticeui.chest_prototype.one_shulker"); return true }
        val placement = planPlacement()
        if (placement == null) { showNotice("screen.latticeui.carried_container.no_room"); return true }
        val requestId = CarriedContainerClientState.nextRequestId()
        if (!CarriedContainerClientState.openChestRequested(requestId, this)) return true
        pending = Pending(requestId, slot.containerSlot, slot.item.copy(), placement)
        cancelGesture()
        PacketDistributor.sendToServer(CarriedContainerPackets.Open(slot.containerSlot, requestId, menu.containerId))
        return true
    }

    internal fun mayAccept(state: CarriedContainerPackets.State): Boolean = live() &&
        state.requestId == pending?.requestId && state.containerId == menu.containerId &&
        CarriedContainerAccess.hasNativeShape(menu, player.inventory)

    internal fun rejectRequest(requestId: Long) {
        if (pending?.requestId != requestId) return
        pending = null
        showNotice("screen.latticeui.carried_container.unavailable")
    }

    internal fun acceptState(state: CarriedContainerPackets.State): Boolean {
        val request = pending ?: return false
        if (!mayAccept(state)) return false
        pending = null
        if (state.status != 0 || state.token <= 0) {
            showNotice(when (state.status) {
                1 -> "screen.latticeui.shulker.disabled"
                2 -> "screen.latticeui.carried_container.illegal_source"
                3 -> "screen.latticeui.carried_container.already_open"
                6 -> "screen.latticeui.shulker.unmaterialized_loot"
                else -> "screen.latticeui.carried_container.unavailable"
            })
            return false
        }
        val source = player.inventory.getItem(request.source)
        if (binding != null || state.sourceInventoryIndex != request.source || source.count != 1 ||
            CarriedKind.of(source) != CarriedKind.SHULKER || CarriedContainerAccess.hasUnmaterializedLoot(source) ||
            !ItemStack.matches(request.stack, source)) {
            showNotice("screen.latticeui.carried_container.unavailable"); return false
        }
        val view = session.activateCarriedContainer(request.placement)
        if (view == null) { showNotice("screen.latticeui.carried_container.no_room"); return false }
        // No stale/pending/hidden response may append slots. Activation and exact host checks came first.
        if (!CarriedContainerAccess.ensureSlots(menu)) {
            session.endCarriedContainer(view.instanceId, false)
            showNotice("screen.latticeui.carried_container.unavailable"); return false
        }
        binding = state; moduleId = view.instanceId
        display = InventorySlotDisplay(session.visibleModuleViews, mapOf(view.instanceId to firstSlot))
        return true
    }

    internal fun invalidated(state: CarriedContainerPackets.State) {
        if (binding?.token != state.token || binding?.containerId != state.containerId || binding?.bankId != state.bankId) return
        endAccess(false)
        showNotice("screen.latticeui.carried_container.unavailable")
    }

    private fun endAccess(notifyServer: Boolean, cancelNativeGesture: Boolean = true) {
        val old = binding
        binding = null
        if (cancelNativeGesture) cancelGesture()
        session.cancelInput()
        moduleId?.let { session.endCarriedContainer(it, false) }; moduleId = null
        display = InventorySlotDisplay(emptyList())
        if (old != null) {
            if (notifyServer) CarriedContainerClientState.closeWithoutRestore(old.token)
            else CarriedContainerClientState.invalidated(old.token)
            CarriedContainerAccess.setClientBank(menu, 0, null)
        }
    }

    /** Return true to suppress vanilla. The original screen still owns every gesture. */
    fun slotClicked(slot: Slot?, slotId: Int, button: Int, type: ClickType): Boolean {
        val index = slot?.index ?: slotId
        if (binding == null && live() && pending == null &&
            CarriedContainerClientState.mayContinueNativeClick(menu.containerId, index, firstSlot)) return false
        if (inputBlocked()) return true
        val state = binding
        if (state == null) return index >= firstSlot
        if (type == ClickType.CLONE) return true
        val sourceTouched = slot?.container === player.inventory && slot.containerSlot == state.sourceInventoryIndex ||
            type == ClickType.SWAP && button == state.sourceInventoryIndex
        if (type == ClickType.QUICK_CRAFT && AbstractContainerMenu.getQuickcraftHeader(button) == 1 && sourceTouched) return true
        // One prediction in the actual ChestMenu and one tokened packet, NEVER also a vanilla click.
        menu.clicked(index, button, type, player)
        PacketDistributor.sendToServer(CarriedContainerPackets.Click(listOf(state.token), index, button, type, menu.containerId))
        if (sourceTouched && type != ClickType.QUICK_CRAFT) {
            val deferred = CarriedContainerClientState.sourceMovedWithinInput(menu.containerId, state.token)
            endAccess(notifyServer = !deferred, cancelNativeGesture = !deferred)
        }
        return true
    }

    /** Mouse and keyboard cleanup runs at the originating native callback, including exceptional exits. */
    fun nativeInput(input: BooleanSupplier): Boolean = CarriedContainerClientState.withNativeInput(menu.containerId, { token ->
        try {
            // The source token Click and any native continuation packets are already ordered ahead.
            if (!lifecycleLost()) PacketDistributor.sendToServer(CarriedContainerPackets.Close(token))
        } finally { cancelGesture() }
    }) { input.asBoolean }

    private val firstSlot: Int get() = CarriedContainerAccess.nativeSlotCount(menu)
    fun isBankSlot(slot: Slot): Boolean = slot.index >= firstSlot
    fun slotRect(slot: Slot): UiRect? = if (isBankSlot(slot)) display.rect(slot.index) else
        UiRect((screen.guiLeft + slot.x).toDouble(), (screen.guiTop + slot.y).toDouble(), 16.0, 16.0)

    fun slotHit(slot: Slot, mouseX: Double, mouseY: Double): Boolean {
        val x = if (rendering) pointerX else mouseX
        val y = if (rendering) pointerY else mouseY
        if (isBankSlot(slot)) return binding != null && display.hits(slot.index, x, y)
        val rect = slotRect(slot) ?: return false
        return x >= rect.left - 1 && x < rect.right + 1 && y >= rect.top - 1 && y < rect.bottom + 1
    }

    fun moduleAt(x: Double, y: Double): Boolean = session.hasVisibleModuleAt(x, y)

    fun renderSlot(gui: GuiGraphics, slot: Slot, render: Runnable) {
        if (!isBankSlot(slot)) { render.run(); return }
        val rect = display.rect(slot.index) ?: return // hidden: no invocation, no push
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

    fun beginRender() { updatePointer(); rendering = true }
    fun endRender() { rendering = false }
    fun cursorFraction(x: Boolean, integerMouse: Int): Float = ((if (x) pointerX else pointerY) - integerMouse).toFloat()

    fun renderBackground(gui: GuiGraphics) {
        val state = binding ?: return
        val modules = session.visibleModuleViews
        val color = (ShulkerBoxBlock.getColorFromItem(player.inventory.getItem(state.sourceInventoryIndex).item)
            ?.textureDiffuseColor ?: 0x9966B3) or 0xFF000000.toInt()
        LatticeModuleRenderer.render(gui, screen.width, screen.height, LayoutMode.USE, null, modules,
            drawingPlan.forLayout(session.layoutMetrics.calculationCount, modules), mapOf(moduleId!! to color))
        modules.singleOrNull()?.takeIf { it.variantId == "titled" }?.displayBounds?.let { bounds ->
            val name = title() ?: return@let
            val font = client.font
            val clipped = if (font.width(name) <= 156) name else Component.literal(font.substrByWidth(name, 156 - font.width("…")).string + "…")
            gui.pose().pushPose()
            try {
                gui.pose().translate(bounds.left.toFloat(), bounds.top.toFloat(), 0f)
                ClientText.draw(gui, font, clipped, 3, 0, 156, -1)
            } finally { gui.pose().popPose() }
        }
        menu.slots.firstOrNull { it.index < firstSlot && it.container === player.inventory && it.containerSlot == state.sourceInventoryIndex }
            ?.let { slot -> slotRect(slot)?.let { rect ->
                gui.fill(rect.left.toInt() - 1, rect.top.toInt() - 1, rect.right.toInt() + 1, rect.bottom.toInt() + 1, 0xA080D998.toInt())
            } }
    }

    fun renderPost(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        if (Util.getMillis() < noticeUntil) notice?.let {
            val lines = client.font.split(it, (screen.width - 16).coerceAtLeast(1))
            val top = (screen.height - 12 - lines.size * 9).coerceAtLeast(0)
            gui.fill(4, top - 3, screen.width - 4, top + lines.size * 9 + 3, 0xE0202020.toInt())
            lines.forEachIndexed { i, line -> gui.drawString(client.font, line, 8, top + i * 9, -1) }
        }
        session.visibleModuleViews.singleOrNull()?.takeIf { it.variantId == "titled" }?.displayBounds?.let { bounds ->
            if (bounds.contains(pointerX, pointerY) && pointerY < bounds.top + 9)
                title()?.let { gui.renderTooltip(client.font, it, mouseX, mouseY) }
        }
    }

    private fun title(): Component? = binding?.let { player.inventory.getItem(it.sourceInventoryIndex).takeUnless { stack -> stack.isEmpty }?.hoverName }
    private fun showNotice(key: String) { notice = Component.translatable(key); noticeUntil = Util.getMillis() + 4000 }

    private fun dispose(notifyServer: Boolean) {
        if (disposed) return
        pending = null
        endAccess(notifyServer)
        session.close()
        disposed = true
    }

    companion object {
        private var current: ChestCarriedContainerOverlay? = null
        @JvmStatic fun find(screen: Screen): ChestCarriedContainerOverlay? = current?.takeIf { it.screen === screen }
        @JvmStatic fun initialized(screen: Screen) {
            val client = Minecraft.getInstance()
            if (screen.javaClass != ContainerScreen::class.java || client.player == null || client.gameMode?.hasInfiniteItems() != false) return
            screen as ContainerScreen
            if (screen.menu.javaClass != net.minecraft.world.inventory.ChestMenu::class.java ||
                client.player?.containerMenu !== screen.menu || !CarriedContainerAccess.hasNativeShape(screen.menu, client.player!!.inventory)) return
            if (current?.screen !== screen) {
                current?.dispose(true)
                current = ChestCarriedContainerOverlay(screen)
            }
            current?.resized()
        }
        @JvmStatic fun removed(screen: Screen) {
            find(screen)?.dispose(true)
            if (current?.screen === screen) current = null
        }
        @JvmStatic fun checkLifecycle() {
            current?.let {
                if (it.lifecycleLost()) CarriedContainerClientState.resetForLifecycle()
                else if (!it.live()) { it.dispose(true); current = null }
            }
        }
        @JvmStatic fun reset() { current?.dispose(false); current = null }
    }
}

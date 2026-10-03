package com.nullsora.latticeui.client

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.logging.LogUtils
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutScope
import com.nullsora.latticeui.layout.LayoutStore
import com.nullsora.latticeui.layout.LayoutTransferFailure
import com.nullsora.latticeui.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.CarriedContainerPlacement
import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.layout.CarriedContainerSourcePresentation
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedKind
import java.nio.file.Path
import net.minecraft.Util
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.Connection
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.neoforged.neoforge.network.PacketDistributor
import java.util.concurrent.atomic.AtomicLong
import java.util.UUID
import org.lwjgl.glfw.GLFW
import kotlin.math.floor

/** Survival inventory host with the original InventoryMenu and native menu close path. */
class LatticeInventoryScreen(player: Player) : AbstractContainerScreen<InventoryMenu>(
    player.inventoryMenu, player.inventory, Component.translatable("container.crafting"),
) {
    private lateinit var session: LayoutSession
    private var store: LayoutStore? = null
    private var missingScope = false
    private var lastAttemptedRevision = 0L
    private var removedOnce = false
    private var closeRequested = false
    private var lifecycleRevoked = false
    private var layoutScope: LayoutScope? = null
    private var openedConnection: Connection? = null
    private var openedWorld: ClientLevel? = null
    private val openedPlayer = player
    private var openedPlayerId: UUID? = null
    private var inventoryDragButton: Int? = null
    private var cancelledInventoryDragButton: Int? = null
    private var overlayCapturedButton: Int? = null
    private var renderingSlots = false
    private var renderPartialTick = 0f
    private var editWarningUntil = 0L
    private var carriedContainerNotice: Component? = null
    private var carriedContainerNoticeUntil = 0L
    private var pendingCarriedContainerOpen: Pair<Long, CarriedContainerPlacement>? = null
    private var pendingSavedRestore = 0L
    private var savedRestoreQueried = false
    private val savedPresentations = linkedMapOf<Int, CarriedContainerPresentation>()
    private var lastAttemptedPresentations: List<CarriedContainerSourcePresentation> = emptyList()
    private val carriedInputBlocked: Boolean get() = closeRequested || removedOnce || !savedRestoreQueried || pendingCarriedContainerOpen != null || pendingSavedRestore != 0L ||
        CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose || CarriedContainerClientState.awaitingRestore
    private val carriedBindings = linkedMapOf<String, CarriedContainerPackets.State>()
    private var bindingRevision = 0L
    private var displayBindingRevision = -1L
    private val performance = UiPerformanceMeasurement()
    private var performanceToggleHeld = false
    private var pointerX = 0.0
    private var pointerY = 0.0
    private var display = InventorySlotDisplay(emptyList())
    private var displayRevision = -1L
    private var displayMode: LayoutMode? = null
    private val drawingPlanCache = ModuleDrawingPlanCache()
    private val controlButtons = mutableListOf<Button>()
    private val panelButtons = mutableListOf<Button>()
    private val controlButtonBounds = mutableListOf<UiRect>()
    private var controlsBounds: UiRect? = null
    private var controlGeometry: ControlModuleGeometry? = null
    private val panel by lazy { ManagementPanel(
        session, ::rebuildInventoryWidgets, ::clearNativeWidgetInput,
        closeScreen = ::onClose, resetLayout = ::resetInventoryLayout,
        exportFileName = { store?.exportPath(session)?.fileName?.toString() },
        listTransferFiles = { store?.listTransferFiles() ?: emptyList() },
        exportLayout = { store?.exportLayout(session) ?: LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
        importLayout = { name ->
            if (carriedInputBlocked) LayoutTransferResult.Failed(LayoutTransferFailure.EDIT_REQUIRED)
            else {
                CarriedContainerClientState.discardRestoreIntents()
                endAllCarriedContainers(false)
                clearSavedPresentations()
                store?.importLayout(session, name) ?: LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION)
            }
        },
        openExportDirectory = ::openExportDirectory,
        endCarriedContainer = { id, remember -> endCarriedContainer(id, remember) },
    ) }

    private fun openExportDirectory(path: Path): Boolean = try {
        Util.getPlatform().openPath(path)
        true
    } catch (exception: Exception) {
        LogUtils.getLogger().warn("Could not open LatticeUI exports directory", exception)
        false
    }

    override fun init() {
        super.init()
        // Creative's picker replaces the client's active menu. Returning to survival must
        // restore the inventory menu before any clicks are dispatched by MultiPlayerGameMode.
        val player = minecraft!!.player
        if (minecraft!!.gameMode?.hasInfiniteItems() == false &&
            player?.containerMenu is CreativeModeInventoryScreen.ItemPickerMenu
        ) {
            player.containerMenu = player.inventoryMenu
        }
        if (!this::session.isInitialized) {
            val scope = clientLayoutScope(minecraft!!)
            layoutScope = scope
            openedConnection = minecraft!!.connection?.connection
            openedWorld = minecraft!!.level
            openedPlayerId = player?.uuid
            if (CarriedContainerClientState.enterLayoutScope(scope))
                showCarriedContainerNotice("screen.latticeui.carried_container.unavailable")
            if (scope != null) {
                store = LayoutStore(minecraft!!.gameDirectory.toPath().resolve("config/latticeui/layouts"))
                session = store!!.open(scope, LayoutKind.BACKPACK, ModuleType.entries, openedPlayerId)
                store!!.carriedContainerPresentations(session).forEach { savedPresentations[it.sourceInventoryIndex] = it.presentation }
                lastAttemptedPresentations = presentationRecords()
            } else {
                missingScope = true
                session = LayoutSession(LayoutKind.BACKPACK, ModuleType.entries)
                savedRestoreQueried = true // No durable display scope: manual opens still work.
            }
        }
        panel.cancelInput()
        session.resize(width, height)
        session.collapsedCarriedContainerIds.toList().forEach { endCarriedContainer(it, true) }
        refreshDisplay()
        rebuildInventoryWidgets()
    }

    private fun refreshDisplay() {
        val revision = session.layoutMetrics.calculationCount
        if (displayRevision == revision && displayMode == session.mode && displayBindingRevision == bindingRevision) return
        display = InventorySlotDisplay(session.visibleModuleViews, carriedBindings.mapValues { (_, state) ->
            CarriedContainerAccess.FIRST_SLOT + state.bankId * CarriedContainerAccess.SLOT_COUNT
        })
        displayBindingRevision = bindingRevision
        displayRevision = revision
        displayMode = session.mode
        hoveredSlot = null // A moved/hidden slot must not remain the keyboard target.
    }

    override fun containerTick() {
        if (minecraft?.gameMode?.hasInfiniteItems() == true) {
            val player = minecraft!!.player ?: return
            minecraft!!.setScreen(CreativeModeInventoryScreen(
                player, player.connection.enabledFeatures(), minecraft!!.options.operatorItemsTab().get(),
            ))
            return
        }
        super.containerTick()
        carriedBindings.toMap().forEach { (id, state) ->
            if (id in session.collapsedCarriedContainerIds) endCarriedContainer(id, true)
            else if (state.token !in CarriedContainerClientState.readyTokens)
                endCarriedContainer(id, true, notifyServer = false, preservePresentation = true)
        }
        restoreSavedContainers()
        if (editWarningUntil != 0L && Util.getMillis() >= editWarningUntil) {
            editWarningUntil = 0L
            rebuildInventoryWidgets()
        }
        if (!session.hasInputConsumption && !panel.hasPointerCapture) persistLayout()
    }

    override fun render(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val drawStartedAt = if (performance.isRecording) System.nanoTime() else 0L
        renderPartialTick = partialTick
        val window = minecraft!!.window
        pointerX = minecraft!!.mouseHandler.xpos() * window.guiScaledWidth.toDouble() / window.screenWidth.coerceAtLeast(1)
        pointerY = minecraft!!.mouseHandler.ypos() * window.guiScaledHeight.toDouble() / window.screenHeight.coerceAtLeast(1)
        refreshDisplay()
        renderingSlots = true
        try {
            super.render(gui, mouseX, mouseY, partialTick)
        } finally {
            renderingSlots = false
        }
        renderTooltip(gui, mouseX, mouseY)
        carriedBindings.forEach { (id, state) ->
            val title = session.visibleModuleViews.firstOrNull { it.instanceId == id && it.variantId == "titled" }?.displayBounds
            if (title != null && pointerX >= title.left && pointerX < title.right &&
                pointerY >= title.top && pointerY < title.top + 9 && !isOverlayAt(pointerX, pointerY)) {
                carriedContainerTitle(state)?.let { gui.renderTooltip(font, it, mouseX, mouseY) }
            }
        }
        if (drawStartedAt != 0L) {
            val drawNanos = System.nanoTime() - drawStartedAt
            // Only recording scans the visible real slots, once per frame. Cursor is not
            // included in the non-empty inventory stack count or the measured draw interval.
            var visibleSlots = 0
            var nonEmptyStacks = 0
            display.visibleSlotIndices.forEach { index ->
                if (index < menu.slots.size) {
                    visibleSlots++
                    if (!menu.getSlot(index).item.isEmpty) nonEmptyStacks++
                }
            }
            performance.recordInventory(visibleSlots, nonEmptyStacks, if (menu.carried.isEmpty) 0 else 1,
                session.visibleModuleViews.count { it.instanceId in carriedBindings })
            performance.recordFrame(drawNanos, measurementDimensions(), session.visibleModuleViews.size, session.mode)
        }
    }

    override fun renderBg(gui: GuiGraphics, partialTick: Float, mouseX: Int, mouseY: Int) {
        // The original 176x166 crafting texture does not describe this modular layout.
        val modules = session.visibleModuleViews
        LatticeModuleRenderer.render(gui, width, height, session.mode,
            if (session.mode == LayoutMode.EDIT) session.editGridGuide(panel.gridReferenceInstanceId) else null,
            modules, drawingPlanCache.forLayout(session.layoutMetrics.calculationCount, modules),
            carriedBindings.filterValues { it.kind == CarriedKind.SHULKER }.mapValues { shulkerColor(it.value) })
        carriedBindings.forEach { (id, state) ->
            modules.firstOrNull { it.instanceId == id && it.variantId == "titled" }?.displayBounds?.let { bounds ->
                val text = carriedContainerTitle(state)
                if (text != null) {
                    val width = 156
                    val clipped = if (font.width(text) <= width) text else Component.literal(
                        font.substrByWidth(text, width - font.width("…")).string + "…")
                    val pose = gui.pose()
                    pose.pushPose()
                    try {
                        pose.translate(bounds.left.toFloat(), bounds.top.toFloat(), 0f)
                        ClientText.draw(gui, font, clipped, 3, 0, width, -1)
                    } finally { pose.popPose() }
                }
            }
        }
        carriedBindings.values.forEach { state ->
            val sourceInventoryIndex = state.sourceInventoryIndex
            val index = if (sourceInventoryIndex < 9) sourceInventoryIndex + 36 else sourceInventoryIndex
            display.rect(index)?.let { rect ->
                val pose = gui.pose()
                pose.pushPose()
                try {
                    pose.translate((rect.left - 1).toFloat(), (rect.top - 1).toFloat(), 0f)
                    gui.fill(0, 0, 18, 18, 0xA080D998.toInt())
                } finally { pose.popPose() }
            }
        }
        val bounds = modules.firstOrNull { it.type == ModuleType.PLAYER_PREVIEW }?.displayBounds ?: return
        val player = minecraft?.player ?: return
        // Keep half-pixel layout origins in the pose; vanilla's integer scissor is inset from the frame.
        val baseX = floor(bounds.left).toInt()
        val baseY = floor(bounds.top).toInt()
        val fractionX = (bounds.left - baseX).toFloat()
        val fractionY = (bounds.top - baseY).toFloat()
        val pose = gui.pose()
        pose.pushPose()
        try {
            pose.translate(fractionX, fractionY, 0f)
            InventoryScreen.renderEntityInInventoryFollowsMouse(gui,
                baseX + 2, baseY + 2, baseX + bounds.width.toInt() - 2, baseY + bounds.height.toInt() - 2,
                30, 0.0625f, pointerX.toFloat() - fractionX, pointerY.toFloat() - fractionY, player)
        } finally {
            pose.popPose()
        }
    }

    override fun renderLabels(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        // Vanilla calls this after all slots, but before rendering the cursor-held item.
        // Draw controls here rather than after super.render, so the cursor stays on top
        // even when GUI batching or disabled depth testing changes the effective z order.
        gui.flush() // Submit pending slot decorations before the opaque panel and its buttons.
        val pose = gui.pose()
        pose.pushPose()
        try {
            pose.translate(-leftPos.toFloat(), -topPos.toFloat(), 350f)
            panel.render(gui, font, mouseX, mouseY, renderPartialTick)
            controlGeometry?.let { geometry ->
                pose.pushPose()
                try {
                    pose.translate(geometry.fractionX, geometry.fractionY, 0f)
                    val widgetMouseX = geometry.renderMouseX(pointerX)
                    val widgetMouseY = geometry.renderMouseY(pointerY)
                    controlButtons.forEach { it.render(gui, widgetMouseX, widgetMouseY, renderPartialTick) }
                } finally {
                    pose.popPose()
                }
            }
            if (performance.isRecording) {
                gui.fill(4, height - 17, 22, height - 3, 0xD0802424.toInt())
                gui.drawString(font, "REC", 5, height - 15, -1)
            }
            if (Util.getMillis() < editWarningUntil) {
                val message = Component.translatable("screen.latticeui.inventory.edit_requires_empty_cursor")
                val warning = editWarningBounds()
                gui.fill(warning.left.toInt(), warning.top.toInt(), warning.right.toInt(), warning.bottom.toInt(), 0xE0982929.toInt())
                ClientText.draw(gui, font, message, 6, warning.top.toInt() + 3, (width - 12).coerceAtLeast(0), -1)
            }
            if (Util.getMillis() < carriedContainerNoticeUntil) {
                carriedContainerNotice?.let { message ->
                    val top = (height - 38).coerceAtLeast(0)
                    gui.fill(0, top, width, top + 19, 0xE0982929.toInt())
                    ClientText.draw(gui, font, message, 6, top + 4, (width - 12).coerceAtLeast(0), -1)
                }
            }
            warningKey()?.let { key ->
                val top = (height - 19).coerceAtLeast(0)
                gui.fill(0, top, width, height, 0xE0982929.toInt())
                ClientText.draw(gui, font, Component.translatable(key), 6, top + 4, (width - 12).coerceAtLeast(0), -1)
            }
        } finally {
            pose.popPose()
        }
        gui.flush() // Submit controls before vanilla draws the floating cursor item.
    }

    override fun renderSlot(gui: GuiGraphics, slot: Slot) {
        val rect = display.rect(slot.index) ?: return
        val pose = gui.pose()
        pose.pushPose()
        try {
            pose.translate((rect.left - leftPos - slot.x).toFloat(), (rect.top - topPos - slot.y).toFloat(), 0f)
            super.renderSlot(gui, slot) // Includes vanilla item, count, quick-craft preview and decoration.
        } finally {
            pose.popPose()
        }
    }

    override fun renderSlotHighlight(gui: GuiGraphics, slot: Slot, mouseX: Int, mouseY: Int, partialTick: Float) {
        val rect = display.rect(slot.index) ?: return
        val pose = gui.pose()
        pose.pushPose()
        try {
            pose.translate((rect.left - leftPos - slot.x).toFloat(), (rect.top - topPos - slot.y).toFloat(), 0f)
            super.renderSlotHighlight(gui, slot, mouseX, mouseY, partialTick)
        } finally {
            pose.popPose()
        }
    }

    /** Called only by the scoped slot-hover mixin for this particular screen. */
    fun latticeuiSlotHit(slot: Slot, mouseX: Double, mouseY: Double): Boolean {
        if (!this::session.isInitialized || session.mode != LayoutMode.USE || isOverlayAt(mouseX, mouseY)) return false
        val actualX = if (renderingSlots) pointerX else mouseX
        val actualY = if (renderingSlots) pointerY else mouseY
        return display.hits(slot.index, actualX, actualY)
    }

    /** Vanilla snapback uses slot-local integer endpoints; this is its target in GUI-local space. */
    fun latticeuiSnapbackCoordinate(slot: Slot, x: Boolean): Int = display.rect(slot.index)?.let { rect ->
        kotlin.math.round(if (x) rect.left - leftPos else rect.top - topPos).toInt()
    } ?: if (x) slot.x else slot.y

    fun latticeuiSnapbackFraction(slot: Slot?, x: Boolean): Float {
        val rect = slot?.let { display.rect(it.index) } ?: return 0f
        val coordinate = if (x) rect.left - leftPos else rect.top - topPos
        return (coordinate - kotlin.math.round(coordinate)).toFloat()
    }

    override fun hasClickedOutside(mouseX: Double, mouseY: Double, guiLeft: Int, guiTop: Int, mouseButton: Int): Boolean =
        !session.hasVisibleModuleAt(mouseX, mouseY) && !isOverlayAt(mouseX, mouseY)

    private fun editWarningBounds(): UiRect {
        val bottomInset = if (warningKey() != null) 19 else 0
        return inventoryEditWarningBounds(width, height, bottomInset, controlsBounds)
    }

    private fun isWarningAt(x: Double, y: Double): Boolean =
        (Util.getMillis() < editWarningUntil && editWarningBounds().contains(x, y)) ||
        (warningKey() != null && y >= (height - 19).coerceAtLeast(0) && y < height && x >= 0 && x < width)

    private fun isOverlayAt(x: Double, y: Double): Boolean = isWarningAt(x, y) ||
        panel.blocksPointer(x, y) || controlButtonBounds.any { it.contains(x, y) }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (carriedInputBlocked) return true
        if (session.hasInputConsumption || panel.hasPointerCapture || overlayCapturedButton != null) return true
        if (isWarningAt(mouseX, mouseY)) {
            overlayCapturedButton = button
            hoveredSlot = null
            return true
        }
        if (isOverlayAt(mouseX, mouseY)) {
            if (panel.capturePointerIfInside(mouseX, mouseY, button)) {
                overlayCapturedButton = button
                // Calling AbstractContainerScreen.mouseClicked for an empty panel area would invoke
                // AbstractContainerScreen's outside-click path. Dispatch only actual widgets.
                panelButtons.firstOrNull { it.isMouseOver(mouseX, mouseY) }?.mouseClicked(mouseX, mouseY, button)
            } else if (controlButtonBounds.any { it.contains(mouseX, mouseY) }) {
                overlayCapturedButton = button
                controlGeometry?.let { geometry ->
                    val widgetX = geometry.widgetMouseX(mouseX)
                    val widgetY = geometry.widgetMouseY(mouseY)
                    controlButtons.firstOrNull { it.isMouseOver(widgetX, widgetY) }?.mouseClicked(widgetX, widgetY, button)
                }
            }
            hoveredSlot = null
            return true
        }
        if (session.mode == LayoutMode.USE && controlsBounds?.contains(mouseX, mouseY) == true) {
            overlayCapturedButton = button
            hoveredSlot = null
            return true
        }
        if (session.mode == LayoutMode.EDIT) {
            session.mouseClicked(mouseX, mouseY, button)
            clearNativeWidgetInput()
            return true
        }
        if (button == 0 || button == 1) {
            inventoryDragButton = button
        }
        return super.mouseClicked(mouseX, mouseY, button)
    }

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double): Boolean {
        if (carriedInputBlocked) return true
        if (session.mode == LayoutMode.EDIT || session.hasInputConsumption) {
            session.mouseDragged(mouseX, mouseY, button)
            refreshDisplay()
            if (session.visibleModuleViews.firstOrNull { it.type == ModuleType.INVENTORY_CONTROLS }?.displayBounds != controlsBounds) {
                rebuildInventoryWidgets()
            }
            return true
        }
        if (overlayCapturedButton != null || panel.hasPointerCapture || isOverlayAt(mouseX, mouseY)) return true
        // Vanilla enrolls its drag preview here, before emitting the batched protocol on release.
        // Cancel before enrollment, so the entire cursor survives and no selected slot is written.
        val ender = carriedBindings.entries.firstOrNull { it.value.kind == CarriedKind.ENDER }
        val sourceInventoryIndex = ender?.value?.sourceInventoryIndex ?: -1
        val sourceMenuSlot = if (sourceInventoryIndex < 9) sourceInventoryIndex + 36 else sourceInventoryIndex
        if (ender != null && isQuickCrafting &&
            sourceInventoryIndex in 0..35 && display.hits(sourceMenuSlot, mouseX, mouseY) && !menu.carried.isEmpty &&
            menu.carried.count > quickCraftSlots.size &&
            AbstractContainerMenu.canItemQuickReplace(menu.getSlot(sourceMenuSlot), menu.carried, true) &&
            menu.getSlot(sourceMenuSlot).mayPlace(menu.carried) && menu.canDragTo(menu.getSlot(sourceMenuSlot))) {
            endCarriedContainer(ender.key, true)
            showCarriedContainerNotice("screen.latticeui.ender.redrag")
            return true
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
    }

    override fun mouseMoved(mouseX: Double, mouseY: Double) {
        hoveredSlot = null // Never retain a slot keyboard target after the pointer enters a widget.
        super.mouseMoved(mouseX, mouseY)
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        val ender = carriedBindings.entries.firstOrNull { it.value.kind == CarriedKind.ENDER }
        if (ender != null && isQuickCrafting) {
            val sourceInventoryIndex = ender.value.sourceInventoryIndex
            val sourceMenuSlot = if (sourceInventoryIndex < 9) sourceInventoryIndex + 36 else sourceInventoryIndex
            if (quickCraftSlots.any { it.index == sourceMenuSlot }) {
                endCarriedContainer(ender.key, true)
                showCarriedContainerNotice("screen.latticeui.ender.redrag")
            }
        }
        if (cancelledInventoryDragButton == button) {
            cancelledInventoryDragButton = null
            return true
        }
        if (carriedInputBlocked) {
            if (overlayCapturedButton == button) overlayCapturedButton = null
            panel.releasePointerCapture(button)
            if (inventoryDragButton == button) inventoryDragButton = null
            clearNativeWidgetInput()
            return true
        }
        if (overlayCapturedButton == button) {
            overlayCapturedButton = null
            panel.releasePointerCapture(button)
            if (inventoryDragButton == button || isQuickCrafting) {
                super.mouseReleased(mouseX, mouseY, button)
                inventoryDragButton = null
            }
            clearNativeWidgetInput()
            return true
        }
        if (session.mode == LayoutMode.EDIT || session.hasInputConsumption) {
            val captured = session.hasInputCapture
            session.mouseReleased(mouseX, mouseY, button)
            refreshDisplay()
            if (captured && !session.hasInputCapture) rebuildInventoryWidgets()
            return true
        }
        val panelConsumed = panel.releasePointerCapture(button)
        if ((inventoryDragButton == button || isQuickCrafting) && (panelConsumed || isOverlayAt(mouseX, mouseY))) {
            // Finish vanilla QUICK_CRAFT rather than stranding its private drag state. The
            // overlay is an inside, slotless target, not an outside drop.
            val result = super.mouseReleased(mouseX, mouseY, button)
            inventoryDragButton = null
            return result
        }
        if (panelConsumed) {
            clearNativeWidgetInput()
            return true
        }
        if (isOverlayAt(mouseX, mouseY)) {
            clearNativeWidgetInput()
            return true
        }
        val result = super.mouseReleased(mouseX, mouseY, button)
        if (inventoryDragButton == button) inventoryDragButton = null
        return result
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (carriedInputBlocked) return true
        if (session.mode == LayoutMode.EDIT && !panel.blocksPointer(mouseX, mouseY)) return true
        if (panel.mouseScrolled(mouseX, mouseY, scrollY)) return true
        return if (isOverlayAt(mouseX, mouseY)) true else super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_F8) {
            if (!performanceToggleHeld) {
                performanceToggleHeld = true
                if (performance.isRecording) stopPerformance("F8")
                else {
                    performance.start(measurementDimensions(), session.layoutMetrics, session.visibleModuleViews.size, session.mode)
                    panel.showNotice(Component.translatable("screen.latticeui.performance.started"))
                }
            }
            return true
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE || minecraft!!.options.keyInventory.isActiveAndMatches(InputConstants.getKey(keyCode, scanCode))) {
            onClose()
            return true
        }
        if (CarriedContainerKeyMappings.OPEN_KEY.isActiveAndMatches(InputConstants.getKey(keyCode, scanCode))) {
            if (carriedInputBlocked) showCarriedContainerNotice(if (CarriedContainerClientState.awaitingClose)
                "screen.latticeui.carried_container.closing" else "screen.latticeui.carried_container.pending")
            else if (session.mode == LayoutMode.USE) toggleCarriedContainerAtHover()
            return true
        }
        if (carriedInputBlocked) return true
        if (session.mode == LayoutMode.EDIT) return true
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    private fun toggleCarriedContainerAtHover() {
        if (carriedInputBlocked) return
        if (isQuickCrafting || inventoryDragButton != null || overlayCapturedButton != null || panel.hasPointerCapture) {
            showCarriedContainerNotice("screen.latticeui.carried_container.finish_drag")
            return
        }
        if (CarriedContainerClientState.awaitingClose) { showCarriedContainerNotice("screen.latticeui.carried_container.closing"); return }
        val slot = hoveredSlot ?: return
        if (display.rect(slot.index) == null) return
        val kind = CarriedKind.of(slot.item) ?: return
        val sourceInventoryIndex = when (slot.index) {
            in 9 until CarriedContainerAccess.SOURCE_SLOT_COUNT -> slot.index
            in 36..44 -> slot.index - 36
            else -> {
                showCarriedContainerNotice("screen.latticeui.carried_container.illegal_source")
                return
            }
        }
        carriedBindings.entries.firstOrNull { it.value.sourceInventoryIndex == sourceInventoryIndex }?.let {
            endCarriedContainer(it.key, true)
            return
        }
        if (pendingCarriedContainerOpen != null || CarriedContainerClientState.awaitingOpen) {
            showCarriedContainerNotice("screen.latticeui.carried_container.pending"); return
        }
        if (kind == CarriedKind.ENDER && carriedBindings.values.any { it.kind == kind }) {
            showCarriedContainerNotice("screen.latticeui.carried_container.already_open"); return
        }
        val type = if (kind == CarriedKind.ENDER) ModuleType.CARRIED_ENDER else ModuleType.CARRIED_SHULKER
        val placement = session.planCarriedContainerOpen(CarriedContainerClientConfig.showTitleByDefault(kind), type)
        if (placement == null) { showCarriedContainerNotice("screen.latticeui.carried_container.no_room"); return }
        val request = nextCarriedContainerRequest.incrementAndGet()
        if (!CarriedContainerClientState.openRequested(request)) return
        pendingCarriedContainerOpen = request to placement
        CarriedContainerClientState.ownOpen(request, this)
        PacketDistributor.sendToServer(CarriedContainerPackets.Open(sourceInventoryIndex, request))
    }

    /** Receipts may outlive a Screen or arrive before the next tick observes death/menu replacement. */
    internal fun mayAcceptCarriedContainerState(requestId: Long = 0L): Boolean {
        val client = minecraft ?: return false
        val player = client.player ?: return false
        return (requestId == 0L || pendingCarriedContainerOpen?.first == requestId) &&
            !closeRequested && !removedOnce && client.screen === this && player.isAlive && !player.isRemoved &&
            !player.isSpectator && client.gameMode?.hasInfiniteItems() == false && player.containerMenu === menu &&
            openedConnection === client.connection?.connection && openedWorld === client.level &&
            player === openedPlayer && player.uuid == openedPlayerId &&
            (layoutScope == null || CarriedContainerClientState.matchesRestoreScope(layoutScope))
    }

    private fun restoreSavedContainers() {
        if (savedRestoreQueried || !mayAcceptCarriedContainerState() || pendingCarriedContainerOpen != null || pendingSavedRestore != 0L) return
        if (!CarriedContainerClientState.matchesRestoreScope(layoutScope)) return
        if (CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose) return
        val request = nextCarriedContainerRequest.incrementAndGet()
        if (!CarriedContainerClientState.beginSavedRestore(request, this)) return
        savedRestoreQueried = true
        pendingSavedRestore = request
        PacketDistributor.sendToServer(CarriedContainerPackets.SavedRestore(request))
    }

    internal fun mayAcceptSavedRestore(requestId: Long): Boolean =
        pendingSavedRestore == requestId && mayAcceptCarriedContainerState() &&
            CarriedContainerClientState.matchesRestoreScope(layoutScope)

    internal fun rejectCarriedContainerRequest(requestId: Long) {
        if (pendingCarriedContainerOpen?.first != requestId && pendingSavedRestore != requestId) return
        if (pendingCarriedContainerOpen?.first == requestId) pendingCarriedContainerOpen = null
        if (pendingSavedRestore == requestId) pendingSavedRestore = 0L
        showCarriedContainerNotice("screen.latticeui.carried_container.unavailable")
    }

    /** Only the server's ordered catalog is considered; local cache cannot authorize extra boxes. */
    internal fun acceptSavedRestore(state: CarriedContainerPackets.SavedState): List<CarriedContainerPackets.State> {
        if (!mayAcceptSavedRestore(state.requestId)) return emptyList()
        pendingSavedRestore = 0L
        val accepted = mutableListOf<CarriedContainerPackets.State>()
        val retained = linkedMapOf<Int, CarriedContainerPresentation>()
        state.results.forEach { result ->
            val presentation = savedPresentations[result.sourceInventoryIndex]
            val grant = CarriedContainerPackets.State(state.requestId, result.token, result.sourceInventoryIndex,
                result.status, result.kind, result.bankId)
            val type = if (grant.kind == CarriedKind.ENDER) ModuleType.CARRIED_ENDER else ModuleType.CARRIED_SHULKER
            if (!mayAcceptCarriedContainerState() || !CarriedContainerClientState.mayActivateBatchGrant(grant) ||
                presentation?.type != type || !validLocalSource(grant) ||
                carriedBindings.values.any { it.token == grant.token || it.bankId == grant.bankId || it.sourceInventoryIndex == grant.sourceInventoryIndex }) {
                showCarriedContainerNotice("screen.latticeui.carried_container.unavailable")
                return@forEach
            }
            // Plan AFTER earlier siblings activated, and activate revalidates the placement again.
            val placement = session.planCarriedContainerRestore(presentation)
            val view = placement?.let { session.activateCarriedContainer(it) }
            if (view == null) {
                showCarriedContainerNotice("screen.latticeui.carried_container.no_room")
                return@forEach
            }
            carriedBindings[view.instanceId] = grant
            bindingRevision++
            accepted += grant
            retained[result.sourceInventoryIndex] = session.captureCarriedContainerPresentation(view.instanceId)!!
        }
        // An owned authoritative empty/denied catalog prunes stale preferences, not a stale reply.
        savedPresentations.clear()
        savedPresentations.putAll(retained)
        persistPresentations()
        if (accepted.isNotEmpty()) rebuildInventoryWidgets()
        return accepted
    }

    private fun validLocalSource(state: CarriedContainerPackets.State): Boolean {
        if (state.sourceInventoryIndex !in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT) return false
        val source = minecraft?.player?.inventory?.getItem(state.sourceInventoryIndex) ?: return false
        return CarriedKind.of(source) == state.kind && source.count > 0 &&
            (state.kind != CarriedKind.SHULKER || source.count == 1 && !CarriedContainerAccess.hasUnmaterializedLoot(source))
    }

    /** Called on the client network handler thread's main-thread task; a stale success is explicitly closed. */
    fun acceptCarriedContainerState(state: CarriedContainerPackets.State): Boolean {
        if (state.requestId == 0L) {
            val id = carriedBindings.entries.firstOrNull { it.value.token == state.token && it.value.bankId == state.bankId }?.key ?: return false
            // State(0) does not distinguish death from online source failure. Keep non-authoritative
            // display preferences; the next server catalog prunes entries it cannot resume.
            endCarriedContainer(id, true, notifyServer = false, preservePresentation = true)
            if (state.status == 7) showCarriedContainerNotice("screen.latticeui.ender.redrag")
            return true
        }
        if (!mayAcceptCarriedContainerState(state.requestId)) return false
        val pending = pendingCarriedContainerOpen
        if (pending == null || state.requestId != pending.first) {
            return false
        }
        pendingCarriedContainerOpen = null
        if (state.status != 0 || state.token == 0L) {
            showCarriedContainerNotice(when (state.status) {
                1 -> if (state.kind == CarriedKind.ENDER) "screen.latticeui.ender.disabled" else "screen.latticeui.shulker.disabled"
                2 -> "screen.latticeui.carried_container.illegal_source"
                3 -> "screen.latticeui.carried_container.already_open"
                6 -> "screen.latticeui.shulker.unmaterialized_loot"
                else -> "screen.latticeui.carried_container.unavailable"
            })
            return false
        }
        if ((state.kind == CarriedKind.ENDER) != (pending.second.type == ModuleType.CARRIED_ENDER) || !validLocalSource(state)) {
            showCarriedContainerNotice("screen.latticeui.carried_container.unavailable")
            return false
        }
        val view = session.activateCarriedContainer(pending.second)
        if (view == null) {
            showCarriedContainerNotice("screen.latticeui.carried_container.no_room")
            return false
        }
        carriedBindings[view.instanceId] = state
        bindingRevision++
        captureCommittedPresentations()
        persistPresentations() // Durable display precedes Ready, including abrupt disconnects.
        refreshDisplay()
        rebuildInventoryWidgets()
        return true
    }

    private fun showCarriedContainerNotice(key: String) {
        carriedContainerNotice = Component.translatable(key)
        carriedContainerNoticeUntil = Util.getMillis() + 3000L
    }

    private fun endAllCarriedContainers(rememberPosition: Boolean) {
        carriedBindings.keys.toList().forEach { endCarriedContainer(it, rememberPosition) }
        // A late Open cannot activate a module after import/reset/removal. Its receipt is
        // still tracked globally until it arrives and is explicitly closed without Ready.
        pendingCarriedContainerOpen = null
        pendingSavedRestore = 0L
    }

    private fun endCarriedContainer(instanceId: String, rememberPosition: Boolean, notifyServer: Boolean = true,
        restorePresentation: CarriedContainerPresentation? = null, preservePresentation: Boolean = false) {
        if (preservePresentation) captureCommittedPresentations()
        val state = carriedBindings.remove(instanceId) ?: return
        val token = state.token
        if (!preservePresentation && restorePresentation == null) savedPresentations.remove(state.sourceInventoryIndex)
        if (notifyServer && (restorePresentation == null || !CarriedContainerClientState.retainForRestore(token, restorePresentation)))
            CarriedContainerClientState.closeWithoutRestore(token)
        if (isQuickCrafting) {
            cancelledInventoryDragButton = inventoryDragButton
            isQuickCrafting = false
            quickCraftSlots.clear()
            inventoryDragButton = null
        }
        session.endCarriedContainer(instanceId, rememberPosition)
        CarriedContainerClientState.invalidated(token)
        if (CarriedContainerClientState.accesses.none { it.bankId == state.bankId })
            CarriedContainerAccess.setClientBank(menu, state.bankId, null)
        bindingRevision++
        refreshDisplay()
        rebuildInventoryWidgets()
        store?.saveIfChanged(session)
        persistPresentations()
    }

    private fun shulkerColor(state: CarriedContainerPackets.State): Int {
        val sourceInventoryIndex = state.sourceInventoryIndex
        val item = if (sourceInventoryIndex in 0..35) minecraft?.player?.inventory?.getItem(sourceInventoryIndex) else null
        return (item?.let { ShulkerBoxBlock.getColorFromItem(it.item) }?.textureDiffuseColor ?: 0x9966B3) or 0xFF000000.toInt()
    }

    private fun carriedContainerTitle(state: CarriedContainerPackets.State): Component? = if (state.kind == CarriedKind.ENDER)
        Component.translatable("container.enderchest") else
        minecraft?.player?.inventory?.getItem(state.sourceInventoryIndex)?.takeUnless { it.isEmpty }?.hoverName

    override fun slotClicked(slot: Slot?, slotId: Int, mouseButton: Int, type: ClickType) {
        if (session.mode == LayoutMode.EDIT || carriedInputBlocked || !mayAcceptCarriedContainerState()) return
        val tokens = CarriedContainerClientState.readyTokens
        if (tokens.isEmpty()) {
            if (!CarriedContainerClientState.maySendVanillaClick || slotId >= 46) return
            super.slotClicked(slot, slotId, mouseButton, type)
            return
        }
        val index = slot?.index ?: slotId
        if (type == ClickType.CLONE) return
        val sources = carriedBindings.filterValues { state ->
            val sourceMenuSlot = if (state.sourceInventoryIndex < 9) state.sourceInventoryIndex + 36 else state.sourceInventoryIndex
            index == sourceMenuSlot || type == ClickType.SWAP && mouseButton == state.sourceInventoryIndex
        }
        if (type == ClickType.QUICK_CRAFT && AbstractContainerMenu.getQuickcraftHeader(mouseButton) == 1 &&
            sources.values.any { it.kind == CarriedKind.SHULKER }) {
            // The source is full (a shulker cannot stack); omit it from both drag previews.
            // Sending its stage-1 enrollment would make the server invalidate mid-batch.
            return
        }
        // Predict through the same InventoryMenu; only the outbound packet differs from vanilla.
        menu.clicked(index, mouseButton, type, minecraft!!.player!!)
        PacketDistributor.sendToServer(CarriedContainerPackets.Click(tokens, index, mouseButton, type))
        sources.keys.toList().forEach { endCarriedContainer(it, true) }
    }

    private companion object { val nextCarriedContainerRequest = AtomicLong(System.currentTimeMillis() * 1000) }

    override fun charTyped(codePoint: Char, modifiers: Int): Boolean =
        if (carriedInputBlocked || session.mode == LayoutMode.EDIT) true else super.charTyped(codePoint, modifiers)

    override fun keyReleased(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_F8) {
            performanceToggleHeld = false
            return true
        }
        return if (carriedInputBlocked) true else super.keyReleased(keyCode, scanCode, modifiers)
    }

    private fun measurementDimensions(): UiMeasurementDimensions {
        val window = minecraft!!.window
        return UiMeasurementDimensions(width, height, window.screenWidth, window.screenHeight, window.guiScale)
    }

    private fun stopPerformance(reason: String) {
        if (performance.stop(reason, measurementDimensions(), session.layoutMetrics, session.visibleModuleViews.size, session.mode)) {
            panel.showNotice(Component.translatable("screen.latticeui.performance.stopped"))
        }
    }

    override fun onClose() {
        if (closeRequested || removedOnce) return
        val normalClose = mayAcceptCarriedContainerState()
        val lifecycleLoss = hasLifecycleLoss()
        if (this::session.isInitialized) {
            captureCommittedPresentations()
            if (!lifecycleLoss && (pendingSavedRestore != 0L || !savedRestoreQueried)) clearSavedPresentations()
            persistPresentations()
        }
        closeRequested = true
        // Closing mid-restore preserves only modules actually active now, never queued/pending ones.
        if (!lifecycleLoss) CarriedContainerClientState.discardRestoreIntents()
        pendingCarriedContainerOpen = null
        pendingSavedRestore = 0L
        if (this::session.isInitialized) {
            session.cancelInput()
            panel.cancelInput()
            carriedBindings.keys.toList().forEach { id ->
                val presentation = if (normalClose) session.captureCarriedContainerPresentation(id) else null
                endCarriedContainer(id, true, notifyServer = !lifecycleLoss,
                    restorePresentation = presentation, preservePresentation = lifecycleLoss)
            }
        }
        // AbstractContainerScreen.onClose -> LocalPlayer.closeContainer sends the vanilla Close
        // BEFORE setScreen(null)/removed(). All restore=true revocations must precede that packet.
        super.onClose()
    }

    override fun removed() {
        if (removedOnce) return
        removedOnce = true
        val lifecycleLoss = hasLifecycleLoss()
        if (!closeRequested && !lifecycleLoss) CarriedContainerClientState.discardRestoreIntents()
        if (this::session.isInitialized) {
            stopPerformance("inventory screen removed")
            captureCommittedPresentations()
            if (!closeRequested && !lifecycleLoss) clearSavedPresentations()
            carriedBindings.keys.toList().forEach {
                endCarriedContainer(it, true, notifyServer = !lifecycleLoss, preservePresentation = lifecycleLoss)
            }
            pendingCarriedContainerOpen = null
            pendingSavedRestore = 0L
            session.close()
            store?.saveIfChanged(session)
            warningKey()?.let { minecraft?.gui?.setOverlayMessage(Component.translatable(it), false) }
        }
        super.removed() // Vanilla container removal handles the carried stack and menu lifecycle.
    }

    private fun persistLayout() {
        if (session.layoutRevision == lastAttemptedRevision) return
        lastAttemptedRevision = session.layoutRevision
        val previous = warningKey()
        captureCommittedPresentations()
        persistPresentations()
        store?.saveIfChanged(session)
        if (previous != warningKey()) rebuildInventoryWidgets()
    }

    private fun presentationRecords(): List<CarriedContainerSourcePresentation> =
        savedPresentations.map { (source, presentation) -> CarriedContainerSourcePresentation(source, presentation) }

    private fun captureCommittedPresentations() {
        carriedBindings.forEach { (id, state) ->
            session.captureCarriedContainerPresentation(id)?.let { presentation ->
                if (presentation.type == ModuleType.CARRIED_ENDER) savedPresentations.entries.removeIf {
                    it.key != state.sourceInventoryIndex && it.value.type == ModuleType.CARRIED_ENDER
                }
                savedPresentations[state.sourceInventoryIndex] = presentation
            }
        }
    }

    private fun persistPresentations() {
        val records = presentationRecords()
        if (records == lastAttemptedPresentations) return
        lastAttemptedPresentations = records
        store?.saveCarriedContainerPresentations(session, records)
    }

    private fun clearSavedPresentations() {
        savedPresentations.clear()
        persistPresentations()
    }

    private fun hasLifecycleLoss(): Boolean {
        val client = minecraft ?: return true
        val player = client.player
        return lifecycleRevoked || player == null || player !== openedPlayer || !player.isAlive || player.isRemoved ||
            openedConnection !== client.connection?.connection || openedConnection?.isConnected != true || openedWorld !== client.level
    }

    internal fun revokeForLifecycle() {
        lifecycleRevoked = true
        if (!this::session.isInitialized) return
        captureCommittedPresentations()
        persistPresentations()
        carriedBindings.keys.toList().forEach {
            endCarriedContainer(it, true, notifyServer = false, preservePresentation = true)
        }
        pendingCarriedContainerOpen = null
        pendingSavedRestore = 0L
    }

    private fun warningKey(): String? = when {
        missingScope -> "screen.latticeui.layout.no_scope"
        else -> store?.warning(session)?.translationKey
    }

    private fun resetInventoryLayout(): Boolean {
        if (carriedInputBlocked) return false
        if (isQuickCrafting || inventoryDragButton != null) {
            panel.showNotice(Component.translatable("screen.latticeui.reset.finish_drag"))
            return false
        }
        CarriedContainerClientState.discardRestoreIntents()
        endAllCarriedContainers(false)
        clearSavedPresentations()
        session.resetToDefaultLayout()
        refreshDisplay()
        return true
    }

    private fun rebuildInventoryWidgets() {
        // Management changes and completed drags persist committed display immediately. A preview
        // captures the unchanged committed snapshot; the comparison prevents render/resize writes.
        captureCommittedPresentations()
        persistPresentations()
        // Rebuild only LatticeUI widgets; the real menu and slots remain untouched.
        refreshDisplay()
        controlButtons.forEach(::removeWidget)
        panelButtons.forEach(::removeWidget)
        controlButtons.clear()
        panelButtons.clear()
        controlButtonBounds.clear()
        controlsBounds = session.visibleModuleViews.firstOrNull { it.type == ModuleType.INVENTORY_CONTROLS }?.displayBounds
        controlGeometry = controlsBounds?.let(::ControlModuleGeometry)
        fun addControl(index: Int, label: String, tooltipKey: String, action: () -> Unit) {
            val geometry = controlGeometry ?: return
            val widget = geometry.widgetButton(index)
            // Render once on the elevated overlay plane; register only for narration and focus.
            val button = addWidget(Button.builder(Component.literal(label)) { action() }
                .bounds(widget.left.toInt(), widget.top.toInt(), widget.width.toInt(), widget.height.toInt())
                .tooltip(Tooltip.create(Component.translatable(tooltipKey))).build())
            controlButtons += button
            controlButtonBounds += geometry.visibleButton(index)
        }
        addControl(0, "E", if (session.mode == LayoutMode.USE) "screen.latticeui.mode.switch_to_edit" else "screen.latticeui.mode.switch_to_use") {
            if (carriedInputBlocked) return@addControl
            if (session.mode == LayoutMode.USE && (!menu.carried.isEmpty || isQuickCrafting || inventoryDragButton != null)) {
                panel.showNotice(Component.translatable("screen.latticeui.inventory.edit_requires_empty_cursor"))
                editWarningUntil = Util.getMillis() + 3000L
            } else {
                session.toggleMode()
                panel.cancelInput()
                panel.clearNotice()
                editWarningUntil = 0L
            }
            clearNativeWidgetInput()
            rebuildInventoryWidgets()
        }
        addControl(1, "⚙", if (panel.isOpen) "screen.latticeui.manage.close" else "screen.latticeui.manage.open") {
            if (carriedInputBlocked) return@addControl
            panel.toggleOpen()
            clearNativeWidgetInput()
            rebuildInventoryWidgets()
        }
        val warningInset = (if (warningKey() != null) 19 else 0) +
            (if (Util.getMillis() < editWarningUntil) 38 else 0)
        panel.rebuild(width, height, warningInset, controlsBounds) { button ->
            addWidget(button).also(panelButtons::add)
        }
    }

    private fun clearNativeWidgetInput() {
        clearFocus()
        setDragging(false)
    }
}

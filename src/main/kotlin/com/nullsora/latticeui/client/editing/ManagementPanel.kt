package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.ModuleAvailability
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.rendering.ClientText
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.client.rendering.NativeUiPath
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.client.theme.PaletteEditor
import com.nullsora.latticeui.client.theme.UiColors
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleAddition
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.protection.ScreenProtectionSession
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.navigation.CommonInputs
import net.minecraft.network.chat.Component
import java.nio.file.Path

/** Frames one management content at a time; input capture belongs to the panel, not its widgets. */
internal class ManagementPanel(
    private val session: LayoutSession,
    private val requestRebuild: () -> Unit,
    private val clearNativeInput: () -> Unit,
    private val closeScreen: () -> Unit = {},
    private val resetLayout: () -> Boolean = { session.resetToDefaultLayout() },
    private val nowMillis: () -> Long = Util::getMillis,
    private val exportFileName: () -> String? = { null },
    private val listTransferFiles: () -> List<String> = { emptyList() },
    private val exportLayout: () -> LayoutTransferResult = { LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
    private val importLayout: (String) -> LayoutTransferResult = { LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
    private val openExportDirectory: (Path) -> Boolean = { false },
    private val endCarriedContainer: (String, Boolean) -> Boolean = { _, _ -> false },
    private val protection: ScreenProtectionSession? = null,
    private val protectionEditAllowed: () -> Boolean = { true },
    private val protectionChanged: () -> Unit = {},
    private val protectionTextHeight: (Component, Int) -> Int = { _, _ -> 96 },
    private val saveLayoutEdit: (String) -> Boolean = { true },
    private val inputFont: () -> Font? = { Minecraft.getInstance()?.font },
    private val moduleAvailability: () -> Map<ModuleType, ModuleAvailability> = { emptyMap() },
    private val knownModuleTypes: () -> List<ModuleType> = { session.moduleTypes },
    private val saveModuleAction: (ModuleView) -> Boolean = { true },
    organizeCarriedTabs: ((String) -> Boolean)? = null,
    private val carriedPageCount: (String) -> Int = { 0 },
    closeModule: (String) -> Boolean = { false },
    addModule: (ModuleType) -> ModuleView? = { session.addModule(it) },
    planModuleAddition: (ModuleType) -> ModuleAddition = { session.planModuleAddition(it) },
    openVanillaInventory: (() -> Unit)? = null,
    minimizeAllowed: () -> Boolean = protectionEditAllowed,
    minimizeModule: (String) -> Unit = {},
) {
    private val surface = ManagementSurface()
    val ui = LayoutUiSession(session, protection, protectionEditAllowed, protectionChanged, saveLayoutEdit, saveModuleAction,
        endCarriedContainer, organizeCarriedTabs, closeModule, minimizeAllowed, minimizeModule)
    private val inPlace = InPlacePanel(ui, inputFont, requestRebuild, ::showDetachedSaveFailure)
    val modulesEditable get() = ui.modulesEditable
    val page get() = ui.page
    private val add = ManagementAddContent(session, surface, ::showNotice, requestRebuild, moduleAvailability,
        textHeight = { text, width -> inputFont()?.let { font -> font.split(text, width.coerceAtLeast(1)).size * font.lineHeight }
            ?: PANEL_NOTICE_HEIGHT }, knownModuleTypes = knownModuleTypes, editAllowed = protectionEditAllowed,
        addModule = addModule, planModuleAddition = planModuleAddition)
    private val list = ManagementListContent(ui, surface, ::showNotice, ::openAdd, ::openTransfer, requestRebuild,
        ::openPalette, protection, ::setProtectionEnabled, protectionTextHeight,
        hasRegisteredTypes = add::hasCatalog, openVanillaInventory = openVanillaInventory.takeIf { session.kind == LayoutKind.BACKPACK })
    private val transfer = ManagementTransferContent(surface, ::showNotice,
        exportFileName, listTransferFiles, exportLayout, importLayout, openExportDirectory, requestRebuild)
    private val palette = PaletteEditor()
    private var viewport = UiRect(0.0, 0.0, 0.0, 0.0)
    val paletteOpen get() = palette.isOpen
    private var content: ManagementContent? = null
    private val footerButtons = mutableListOf<Button>()
    private var bounds: UiRect? = null
    private var notice: Component? = null
    private var resetConfirmationUntil = 0L
    private val heldEditKeys = mutableSetOf<Pair<Int, Int>>()

    val isOpen: Boolean get() = ui.visible
    val pointerBounds: UiRect? get() = bounds?.takeIf { isOpen }
    val inPlacePointerBounds: UiRect? get() = inPlace.bounds
    // The modal owns the entire viewport, even before its first draw and outside its card.
    val popupPointerBounds: UiRect? get() = if (paletteOpen) viewport else inPlace.popupBounds
    val surfaceHits: List<UiSurfaceHit> get() = listOfNotNull(
        pointerBounds?.let { UiSurfaceHit(UiSurface.MANAGEMENT, it) },
        inPlacePointerBounds?.let { UiSurfaceHit(UiSurface.IN_PLACE, it) },
        popupPointerBounds?.let { UiSurfaceHit(UiSurface.POPUP, it) })
    /** Do not publish the modal input shield or transient module properties as occupied space. */
    val externalOccupiedBounds: List<UiRect> get() = listOfNotNull(pointerBounds, palette.bounds)
    /** Real visible native widgets; owned/routed here, not registered again with the host Screen. */
    val inPlaceWidgets get() = inPlace.widgets
    val inPlaceNarration get() = inPlace.narration
    val inPlaceNumberFields get() = inPlace.numberFields
    val inPlaceStatus get() = inPlace.status
    val managementStatus: Component? get() = content?.takeIf { isOpen }?.let(::panelNotice)
    val hasPointerCapture: Boolean get() = ui.capturedButton != null
    fun awaitingRelease(button: Int): Boolean = ui.awaitingRelease(button)
    val gridReferenceInstanceId: String? get() = ui.moduleTarget
    val modulePanelOpen get() = ui.modulesEditable && ui.inPlaceExpanded
    val showGrid get() = ui.draggingModule || ui.organizingTabs

    fun blurModuleProperties() = inPlace.blur(false)

    fun pressTitle(title: ModuleTitle, x: Double, y: Double, button: Int) =
        paletteOpen || ui.pressTitle(title, x, y, button, carriedPageCount(title.instanceId))

    fun sharedDisplayModules(): List<ModuleView> =
        if (protection?.enabled == false) emptyList() else session.visibleModuleViews

    fun toggleOpen() {
        if (paletteOpen) palette.cancel()
        cancelInput()
        ui.toggleVisible()
        retireWidgets()
        clearNativeInput()
    }

    fun resetAfterLayoutReset() {
        if (paletteOpen) palette.cancel()
        resetConfirmationUntil = 0L
        list.resetPage()
        inPlace.clear()
        ui.navigate(ManagementPage.MAIN)
        surface.resetScroll()
        notice = Component.translatable("screen.latticeui.manage.reset_complete")
    }

    fun showNotice(message: Component?) { notice = message }
    fun clearNotice() { notice = null }

    fun refreshAddPage(rebuild: () -> Unit = requestRebuild) {
        if (isOpen && page == ManagementPage.ADD && !hasPointerCapture && !session.hasInputConsumption && add.needsRefresh()) {
            rebuild()
        }
    }

    fun addRowTooltipAt(x: Double, y: Double): Tooltip? =
        if (content === add && pointerBounds?.contains(x, y) == true) add.tooltipAt(x, y) else null

    private fun showDetachedSaveFailure() {
        // The revoked target has no property panel left to carry an error. Show the shared
        // management notice, never retain its widgets or suggest that access was rolled back.
        ui.back()
        if (!isOpen) ui.toggleVisible()
        transfer.reset()
        cancelInput()
        retireWidgets()
        surface.resetScroll()
        notice = Component.translatable("screen.latticeui.carried_container.end_save_failed")
        clearNativeInput()
    }
    private fun retireWidgets() {
        bounds = null
        content = null
        footerButtons.forEach { it.visible = false; it.setFocused(false); it.setTooltip(null) }
        footerButtons.clear()
        surface.clearWidgets()
    }

    fun cancelInput() {
        surface.cancelPress()
        ui.cancelInput()
        retireEditKeys()
        inPlace.hide()
        val hadTransferConfirmation = transfer.hasConfirmation
        transfer.cancelConfirmation()
        if (resetConfirmationUntil != 0L || hadTransferConfirmation) notice = null
        resetConfirmationUntil = 0L
    }

    fun validation() {
        val previousPage = page
        if (ui.validate()) {
            inPlace.sync()
            if (page != ManagementPage.TRANSFER) transfer.reset()
            if (page != previousPage) surface.resetScroll()
            cancelInput()
            retireWidgets()
            clearNativeInput()
        }
        if (session.mode != LayoutMode.EDIT && !paletteOpen) retireEditKeys()
        inPlace.sync(management = pointerBounds)
    }

    fun syncGeometry(screenWidth: Int, screenHeight: Int) {
        if (viewport.width != screenWidth.toDouble() || viewport.height != screenHeight.toDouble())
            viewport = UiRect(0.0, 0.0, screenWidth.toDouble(), screenHeight.toDouble())
        ui.syncGeometry(screenWidth, screenHeight)
        validation()
        inPlace.sync(screenWidth, screenHeight, pointerBounds)
    }

    fun syncGeometry(body: UiRect, automatic: Map<String, UiRect>, screenWidth: Int, screenHeight: Int) {
        protection?.updateGeometry(body, automatic)
        syncGeometry(screenWidth, screenHeight)
    }

    /** Esc retreats one UI layer; false preserves native escape/search/close semantics. */
    fun handleEscape(): Boolean {
        validation()
        if (paletteOpen) {
            palette.cancel()
            finishPalette()
            return true
        }
        if (inPlace.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0, 0)) return true
        if (hasPointerCapture || resetConfirmationUntil != 0L || transfer.hasConfirmation) {
            cancelInput()
            clearNativeInput()
            requestRebuild()
            return true
        }
        if (ui.inPlaceExpanded) {
            ui.collapseInPlace()
            inPlace.sync()
            requestRebuild()
            return true
        }
        if (page != ManagementPage.MAIN && isOpen) {
            backToList()
            return true
        }
        if (!isOpen) return false
        toggleOpen()
        requestRebuild()
        return true
    }

    fun close(clearHostFocus: Boolean = true) {
        if (paletteOpen) palette.cancel()
        ui.close()
        inPlace.clear()
        transfer.reset()
        list.resetPage()
        cancelInput()
        retireWidgets()
        surface.resetScroll()
        notice = null
        if (clearHostFocus) clearNativeInput()
    }

    fun setProtectionEnabled(enabled: Boolean): Boolean {
        if (paletteOpen) return false
        val saved = ui.setProtectionEnabled(enabled)
        validation()
        if (saved) {
            cancelInput()
            inPlace.clear()
            surface.resetScroll()
            clearNativeInput()
        }
        showNotice(protection?.warning?.let { Component.translatable("screen.latticeui.protection.warning.${it.name.lowercase()}") })
        requestRebuild()
        return saved
    }

    fun blocksPointer(mouseX: Double, mouseY: Double): Boolean = paletteOpen || surfaceHits.any { it.bounds.contains(mouseX, mouseY) }

    fun blocksInventoryInput(mouseX: Double, mouseY: Double): Boolean = session.mode == LayoutMode.EDIT || blocksPointer(mouseX, mouseY)

    fun capturePointerIfInside(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (!blocksPointer(mouseX, mouseY)) return false
        ui.capture(button)
        return true
    }

    fun releasePointerCapture(button: Int): Boolean {
        return ui.release(button)
    }

    /** An outside press dismisses only; the panel keeps the release even over the taskbar. */
    fun dismissModulePanel(button: Int) {
        inPlace.clear()
        ui.dismissModuleProperties(button)
        clearNativeInput()
        requestRebuild()
    }

    /** Hosts dispatch this before native widgets/slots; blank panel space is also an owner. */
    fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        validation()
        if (hasPointerCapture || ui.awaitingRelease(button)) return ui.mouseClicked(mouseX, mouseY, button)
        surface.cancelPress()
        if (paletteOpen) {
            ui.capture(button)
            palette.press(mouseX, mouseY, button)
            // Apply and cancel can close on press. The matching release still belongs to us.
            if (!paletteOpen) finishPalette()
            return true
        }
        if (modulePanelOpen) {
            if (popupPointerBounds?.contains(mouseX, mouseY) == true || inPlacePointerBounds?.contains(mouseX, mouseY) == true) {
                ui.capture(button)
                inPlace.click(mouseX, mouseY, button)
            } else dismissModulePanel(button)
            return true
        }
        if (pointerBounds?.contains(mouseX, mouseY) == true) {
            ui.capture(button)
            val footer = footerButtons.asReversed().firstOrNull { it.visible && it.active && it.isMouseOver(mouseX, mouseY) }
            if (footer != null) footer.mouseClicked(mouseX, mouseY, button)
            else surface.click(mouseX, mouseY, button)
            return true
        }
        return ui.mouseClicked(mouseX, mouseY, button).also { if (it) requestRebuild() }
    }

    fun mouseDragged(mouseX: Double, mouseY: Double, button: Int): Boolean {
        validation()
        if (paletteOpen) {
            if (ui.capturedButton == button) palette.drag(mouseX, mouseY, button)
            return true
        }
        if (inPlace.mouseDragged(mouseX, mouseY, button)) return true
        val mode = session.mode
        return ui.mouseDragged(mouseX, mouseY, button).also {
            if (mode != session.mode) clearNativeInput()
            inPlace.sync()
        }
    }

    @JvmOverloads
    fun mouseReleased(mouseX: Double, mouseY: Double, button: Int, title: ModuleTitle? = null): Boolean {
        validation()
        if (paletteOpen) {
            ui.release(button)
            palette.release(mouseX, mouseY, button)
            return true
        }
        inPlace.mouseReleased(mouseX, mouseY, button)
        val action = surface.takeRelease(mouseX, mouseY, button).takeIf { ui.capturedButton == button }
        val mode = session.mode
        return ui.mouseReleased(mouseX, mouseY, button, title).also {
            if (mode != session.mode) clearNativeInput()
            validation()
            if (it && action != null && action.visible && action.active) {
                // The panel no longer owns a down button when the new Screen is installed.
                action.playDownSound(Minecraft.getInstance().soundManager)
                action.onPress()
            } else if (it && !hasPointerCapture) requestRebuild()
        }
    }

    fun mouseScrolled(mouseX: Double, mouseY: Double, scrollY: Double): Boolean {
        validation()
        if (paletteOpen) return palette.scroll(mouseX, mouseY, scrollY)
        if (modulePanelOpen) {
            if (inPlacePointerBounds?.contains(mouseX, mouseY) == true || popupPointerBounds?.contains(mouseX, mouseY) == true)
                inPlace.scroll(mouseX, mouseY, scrollY)
            return true
        }
        if (!blocksPointer(mouseX, mouseY)) return false
        if (surface.contains(mouseX, mouseY) && scrollY != 0.0 && surface.scrollBy(scrollY)) {
            requestRebuild()
        }
        return true
    }

    /** Must precede inventory close-key handling. false leaves native recipe/search semantics intact. */
    fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        validation()
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) return handleEscape()
        if (paletteOpen) return palette.key(keyCode, scanCode, modifiers)
        return inPlace.keyPressed(keyCode, scanCode, modifiers).also { if (it) validation() }
    }

    fun routeKey(keyCode: Int, scanCode: Int, modifiers: Int, closeKey: Boolean, nativeFocus: GuiEventListener? = null): Boolean {
        val editing = session.mode == LayoutMode.EDIT || paletteOpen
        if (!editing) retireEditKeys()
        if (ClientModuleInputRetirement.isRetiredKey(keyCode, scanCode)) return true
        if (keyPressed(keyCode, scanCode, modifiers)) {
            if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE || editing && session.mode != LayoutMode.EDIT && !paletteOpen)
                retireKey(keyCode, scanCode)
            else if (editing && !ClientModuleInputRetirement.isRetiredKey(keyCode, scanCode)) heldEditKeys += keyCode to scanCode
            return true
        }
        if (ClientModuleInputRetirement.isRetiredKey(keyCode, scanCode)) return true
        if (CommonInputs.selected(keyCode)) {
            val action = surface.focusedReleaseAction(nativeFocus)
            if (action != null) {
                // A focused menu action isn't an inventory callback. Consume this physical
                // activation before the native queue, even if its guard rejects or changes Screen.
                retireKey(keyCode, scanCode)
                if (isOpen && !editing && !hasPointerCapture && popupPointerBounds == null)
                    action.keyPressed(keyCode, scanCode, modifiers)
                return true
            }
        }
        if (closeKey || !editing && !hasPointerCapture && popupPointerBounds == null) return false
        retireKey(keyCode, scanCode)
        return true
    }

    fun releaseKey(key: Int, scan: Int): Boolean = heldEditKeys.remove(key to scan) || paletteOpen

    private fun retireKey(key: Int, scan: Int) {
        releaseKey(key, scan)
        ClientModuleInputRetirement.retireKey(key, scan)
    }

    private fun retireEditKeys() {
        // Focused fields may repeat during editing. Their held keys cannot repeat into stock.
        heldEditKeys.forEach { (key, scan) -> ClientModuleInputRetirement.retireKey(key, scan) }
        heldEditKeys.clear()
    }

    fun charTyped(char: Char, modifiers: Int): Boolean {
        validation()
        return if (paletteOpen) palette.charTyped(char, modifiers) else inPlace.charTyped(char, modifiers)
    }

    /** L30 before management, L50 after management, L60 before the sole host cursor tail. */
    fun renderInPlace(gui: GuiGraphics, font: Font, mouseX: Int, mouseY: Int, partialTick: Float) {
        validation(); inPlace.render(gui, font, mouseX, mouseY, partialTick)
    }
    fun renderPopup(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        validation()
        if (!paletteOpen) return inPlace.renderPopup(gui, mouseX, mouseY, partialTick)
        val font = inputFont() ?: return
        UiLayers.render(gui, UiSurface.POPUP, NativeUiPath.NONE) {
            palette.render(gui, font, viewport.width.toInt(), viewport.height.toInt(), mouseX.toDouble(), mouseY.toDouble())
        }
    }
    fun inPlaceTooltip(mouseX: Double, mouseY: Double): Component? { validation(); return inPlace.tooltip(mouseX, mouseY) }

    /** Called during rendering so an idle confirmation expires visibly, without waiting for input. */
    fun updateConfirmation() {
        if (resetConfirmationUntil == 0L || nowMillis() < resetConfirmationUntil) return
        resetConfirmationUntil = 0L
        if (notice == Component.translatable("screen.latticeui.reset.confirm_notice")) notice = null
        footerButtons.firstOrNull()?.setMessage(Component.translatable("screen.latticeui.reset"))
    }

    fun rebuild(screenWidth: Int, screenHeight: Int, warningInset: Int = 0,
        controls: UiRect? = null, addWidget: (Button) -> Button) {
        syncGeometry(screenWidth, screenHeight)
        validation()
        // Keep the original press even if its button disappears during navigation/mutation.
        // Only a matching release, explicit cancellation, or Screen.init resize clears it.
        retireWidgets()
        if (!isOpen) { inPlace.sync(screenWidth, screenHeight, null); return }

        val panel = panelBounds(screenWidth, screenHeight, warningInset, controls)
        bounds = panel
        surface.prepare(contentBoundsFor(panel))
        inPlace.sync(screenWidth, screenHeight, panel)
        val selected = when {
            ui.page == ManagementPage.TRANSFER -> transfer
            ui.page == ManagementPage.ADD -> add
            else -> list
        }
        selected.prepare()
        surface.bind(selected.height, addWidget, selected.headerHeight)
        content = selected
        selected.build()
        if (panel.width >= 64 && panel.height >= HEADER_HEIGHT + FOOTER_HEIGHT) {
            val left = panel.left.toInt() + PADDING
            val right = panel.right.toInt() - PADDING
            val top = panel.bottom.toInt() - FOOTER_HEIGHT + 2
            val controlWidth = ((right - left - PANEL_GAP) / 2).coerceAtLeast(1)
            val reset = PanelButton(Button.builder(Component.translatable(if (nowMillis() < resetConfirmationUntil)
                "screen.latticeui.reset.confirm" else "screen.latticeui.reset")) {
                val now = nowMillis()
                if (now >= resetConfirmationUntil) {
                    resetConfirmationUntil = now + RESET_CONFIRM_MILLIS
                    notice = Component.translatable("screen.latticeui.reset.confirm_notice")
                } else {
                    resetConfirmationUntil = 0L
                    if (resetLayout()) {
                        resetAfterLayoutReset()
                        clearNativeInput()
                    }
                }
                requestRebuild()
            }.bounds(left, top, controlWidth, PANEL_CONTROL_HEIGHT))
            if (protection?.enabled != false) {
                addWidget(reset).also(footerButtons::add)
            }
            addWidget(PanelButton(Button.builder(Component.translatable(if (ui.page == ManagementPage.MAIN)
                "screen.latticeui.manage.close" else "screen.latticeui.manage.back")) {
                if (ui.page == ManagementPage.MAIN) toggleOpen() else backToList()
                requestRebuild()
            }.bounds(right - controlWidth, top, controlWidth, PANEL_CONTROL_HEIGHT))).also(footerButtons::add)
        }
    }

    fun render(gui: GuiGraphics, font: Font, mouseX: Int, mouseY: Int, partialTick: Float, hostAddTooltips: Boolean = false) {
        validation()
        updateConfirmation()
        val panel = bounds ?: return
        val selected = content ?: return
        UiLayers.render(gui, UiSurface.MANAGEMENT, NativeUiPath.NONE) {
            val left = panel.left.toInt()
            val top = panel.top.toInt()
            val right = panel.right.toInt()
            val bottom = panel.bottom.toInt()
            gui.fill(left, top, right, bottom, UiColors.panel)
            gui.renderOutline(left, top, right - left, bottom - top, UiColors.border)
            gui.flush()
            val scrollHint = if (surface.maxScroll > 0) Component.translatable("screen.latticeui.manage.scroll_hint") else null
            val hintWidth = scrollHint?.let { font.width(ClientText.clipped(font, it, HINT_WIDTH)) } ?: 0
            ClientText.draw(gui, font, selected.header, surface.left, top + 6,
                surface.width - hintWidth - if (scrollHint == null) 0 else PANEL_GAP, UiColors.fontText)
            if (scrollHint != null) {
                ClientText.draw(gui, font, scrollHint, surface.right - hintWidth, top + 6, hintWidth, UiColors.fontMuted)
            }
            surface.renderClipped(gui, mouseX, mouseY, partialTick, if (hostAddTooltips && selected === add) add.rowButtons else emptySet()) {
                selected.render(gui, font)
                val color = UiColors.fontMuted ?: return@renderClipped
                val status = managementStatus
                if (selected === add && add.availabilityNotice != null && status != null && surface.width > 0) {
                    // Provider recovery instructions are not limited to the usual two-line notice.
                    font.split(status, surface.width).forEachIndexed { index, line ->
                        gui.drawString(font, line, surface.left, surface.y(selected.noticeTop) + 1 + index * font.lineHeight, color)
                    }
                } else ClientText.wrapped(gui, font, status,
                    surface.left, surface.y(selected.noticeTop) + 1, surface.width, color)
            }
            footerButtons.forEach { it.render(gui, mouseX, mouseY, partialTick) }
        }
    }

    private fun openPalette() {
        if (!isOpen || page != ManagementPage.MAIN || session.mode != LayoutMode.USE || paletteOpen) return
        cancelInput()
        clearNativeInput()
        palette.open()
        requestRebuild()
    }

    private fun finishPalette() {
        cancelInput()
        clearNativeInput()
        requestRebuild()
    }

    private fun openAdd() {
        resetConfirmationUntil = 0L
        clearNativeInput()
        inPlace.clear()
        ui.navigate(ManagementPage.ADD)
        notice = null
        surface.resetScroll()
        add.restoreScroll()
        requestRebuild()
    }

    private fun openTransfer() {
        resetConfirmationUntil = 0L
        clearNativeInput()
        inPlace.clear()
        ui.navigate(ManagementPage.TRANSFER)
        notice = null
        transfer.reset()
        surface.resetScroll()
        requestRebuild()
    }

    private fun backToList() {
        if (page == ManagementPage.ADD) add.rememberScroll()
        resetConfirmationUntil = 0L
        clearNativeInput()
        inPlace.clear()
        ui.back()
        transfer.reset()
        notice = null
        surface.resetScroll()
        requestRebuild()
    }

    private fun panelNotice(selected: ManagementContent): Component? {
        val message = notice
        val availability = if (selected === add) add.availabilityNotice else null
        return when {
            availability == null -> message
            message == null -> availability
            else -> Component.empty().append(message).append("\n").append(availability)
        }
    }

    private fun panelBounds(screenWidth: Int, screenHeight: Int, warningInset: Int, gear: UiRect?): UiRect {
        // The disabled overlay has only a top-left re-enable button. Otherwise open upwards
        // from the taskbar, whether its height is already reserved or it floats over content.
        val compact = gear?.takeIf { it.top == 0.0 && it.left == 0.0 }
        val margin = (screenWidth - PANEL_MARGIN).coerceAtLeast(0)
        val leftLimit = compact?.let { it.right.toInt() + PANEL_GAP } ?: PANEL_MARGIN
        val panelWidth = (margin - leftLimit).coerceIn(0, PANEL_WIDTH)
        val right = when {
            compact != null -> (leftLimit + panelWidth).coerceAtMost(margin)
            gear != null -> gear.right.toInt().coerceIn(panelWidth, margin)
            else -> margin
        }
        val bottomLimit = if (gear != null && compact == null) minOf(screenHeight, gear.top.toInt()) else screenHeight
        val bottom = (bottomLimit - PANEL_MARGIN - warningInset).coerceAtLeast(0)
        val top = PANEL_MARGIN.coerceAtMost(bottom)
        return UiRect((right - panelWidth).coerceAtLeast(0).toDouble(), top.toDouble(),
            panelWidth.toDouble(), (bottom - top).coerceAtLeast(0).toDouble())
    }

    private fun contentBoundsFor(panel: UiRect): UiRect {
        val left = (panel.left.toInt() + PADDING).coerceAtMost(panel.right.toInt())
        val right = (panel.right.toInt() - PADDING).coerceAtLeast(left)
        val top = (panel.top.toInt() + HEADER_HEIGHT).coerceAtMost(panel.bottom.toInt())
        val bottom = (panel.bottom.toInt() - BOTTOM_INSET - FOOTER_HEIGHT).coerceAtLeast(top)
        return UiRect(left.toDouble(), top.toDouble(), (right - left).toDouble(), (bottom - top).toDouble())
    }

    private companion object {
        const val PANEL_MARGIN = 8
        const val PANEL_WIDTH = 288
        const val FOOTER_HEIGHT = 27
        const val RESET_CONFIRM_MILLIS = 5000L
        const val PADDING = 6
        const val HEADER_HEIGHT = 20
        const val BOTTOM_INSET = 3
        const val HINT_WIDTH = 36
    }
}

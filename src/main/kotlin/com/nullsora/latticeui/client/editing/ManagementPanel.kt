package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.ModuleAvailability
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.rendering.ClientText
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.client.rendering.NativeUiPath
import com.nullsora.latticeui.client.rendering.UiLayers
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
import com.nullsora.latticeui.protection.ScreenProtectionKey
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
    private val protectionKey: ScreenProtectionKey? = null,
    private val protectionScope: Component = Component.empty(),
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
) {
    private val surface = ManagementSurface()
    val ui = LayoutUiSession(session, protection, protectionEditAllowed, protectionChanged, saveLayoutEdit, saveModuleAction,
        endCarriedContainer, organizeCarriedTabs, closeModule)
    private val inPlace = InPlacePanel(ui, inputFont, requestRebuild, ::showDetachedSaveFailure)
    val tool get() = ui.tool
    val modulesEditable get() = ui.modulesEditable
    val protectionEditable get() = ui.protectionEditable
    val page get() = ui.page
    private val add = ManagementAddContent(session, surface, ::showNotice, requestRebuild, moduleAvailability,
        textHeight = { text, width -> inputFont()?.let { font -> font.split(text, width.coerceAtLeast(1)).size * font.lineHeight }
            ?: PANEL_NOTICE_HEIGHT }, knownModuleTypes = knownModuleTypes, editAllowed = protectionEditAllowed,
        addModule = addModule, planModuleAddition = planModuleAddition)
    private val list = ManagementListContent(ui, surface, ::showNotice, ::openAdd, ::openTransfer, requestRebuild,
        if (protection == null) null else ::openProtection, protection, ::setProtectionEnabled, protectionTextHeight,
        hasRegisteredTypes = add::hasCatalog, openVanillaInventory = openVanillaInventory.takeIf { session.kind == LayoutKind.BACKPACK })
    private val transfer = ManagementTransferContent(surface, ::showNotice,
        exportFileName, listTransferFiles, exportLayout, importLayout, openExportDirectory, requestRebuild)
    private val showingProtection get() = ui.page == ManagementPage.PROTECTION
    private val protectionContent = protection?.let { ScreenProtectionContent(ui, surface, requestRebuild, protectionTextHeight) }
    private var content: ManagementContent? = null
    private val footerButtons = mutableListOf<Button>()
    private var bounds: UiRect? = null
    private var notice: Component? = null
    private var resetConfirmationUntil = 0L
    private val heldEditKeys = mutableSetOf<Pair<Int, Int>>()

    val isOpen: Boolean get() = ui.visible
    val pointerBounds: UiRect? get() = bounds?.takeIf { isOpen }
    val inPlacePointerBounds: UiRect? get() = inPlace.bounds
    val popupPointerBounds: UiRect? get() = inPlace.popupBounds
    val surfaceHits: List<UiSurfaceHit> get() = listOfNotNull(
        pointerBounds?.let { UiSurfaceHit(UiSurface.MANAGEMENT, it) },
        inPlacePointerBounds?.let { UiSurfaceHit(UiSurface.IN_PLACE, it) },
        popupPointerBounds?.let { UiSurfaceHit(UiSurface.POPUP, it) })
    /** External avoidance is independent of pointer/focus ownership. Protection keeps its panels. */
    val externalOccupiedBounds: List<UiRect> get() = surfaceHits.filterNot {
        tool == UiEditTool.MODULE && (it.surface == UiSurface.IN_PLACE || it.surface == UiSurface.POPUP)
    }.map { it.bounds }
    /** Real visible native widgets; owned/routed here, not registered again with the host Screen. */
    val inPlaceWidgets get() = inPlace.widgets
    val inPlaceNarration get() = inPlace.narration
    val inPlaceNumberFields get() = inPlace.numberFields
    val inPlaceStatus get() = inPlace.status
    val managementStatus: Component? get() = content?.takeIf { isOpen }?.let(::panelNotice)
    val hasPointerCapture: Boolean get() = ui.capturedButton != null
    fun awaitingRelease(button: Int): Boolean = ui.awaitingRelease(button)
    val isProtectionOpen: Boolean get() = showingProtection
    val gridReferenceInstanceId: String? get() = ui.moduleTarget
    val modulePanelOpen get() = ui.modulesEditable && ui.inPlaceExpanded
    val showGrid get() = ui.draggingModule || ui.organizingTabs

    fun blurModuleProperties() = inPlace.blur(false)

    fun pressTitle(title: ModuleTitle, x: Double, y: Double, button: Int) =
        ui.pressTitle(title, x, y, button, carriedPageCount(title.instanceId))

    /** Runtime fallback only; the collapsed control's saved anchor/offset are not relocated. */
    fun sharedControlsBounds(): UiRect {
        if (protection?.enabled == false) return UiRect(0.0, 0.0, 20.0, 20.0)
        val controls = session.moduleViews.firstOrNull { it.type == ModuleType.INVENTORY_CONTROLS }
        val size = controls?.size ?: ModuleType.INVENTORY_CONTROLS.defaultSize
        return controls?.displayBounds ?: session.sharedFallbackControlBounds()
            ?: UiRect(0.0, 0.0, size.width.toDouble(), size.height.toDouble())
    }

    /** GUI-only display projection; never changes a required control's saved placement. */
    fun sharedDisplayModules(): List<ModuleView> {
        if (protection?.enabled == false) return emptyList() // The surviving 20px gear is a native button, not a module variant.
        val visible = session.visibleModuleViews
        if (visible.any { it.type == ModuleType.INVENTORY_CONTROLS }) return visible
        val controls = session.moduleViews.firstOrNull { it.type == ModuleType.INVENTORY_CONTROLS } ?: return visible
        val bounds = sharedControlsBounds()
        return visible + controls.copy(displayBounds = bounds, committedBounds = bounds, isVisible = true,
            isOffscreen = false, isTemporarilyCollapsed = false, isDragging = false, isDragPreviewValid = true, dragPreviewOffset = null)
    }

    fun toggleOpen() {
        cancelInput()
        ui.toggleVisible()
        retireWidgets()
        clearNativeInput()
    }

    fun resetAfterLayoutReset() {
        resetConfirmationUntil = 0L
        list.resetPage()
        inPlace.clear()
        ui.navigate(ManagementPage.MAIN)
        protectionContent?.cancelDraft()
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
        if (session.mode != LayoutMode.EDIT) retireEditKeys()
        inPlace.sync(management = pointerBounds)
    }

    fun syncGeometry(screenWidth: Int, screenHeight: Int) {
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
        if (page != ManagementPage.MAIN && (isOpen || isProtectionOpen)) {
            backToList()
            return true
        }
        if (!isOpen) return false
        toggleOpen()
        requestRebuild()
        return true
    }

    fun close(clearHostFocus: Boolean = true) {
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

    fun blocksPointer(mouseX: Double, mouseY: Double): Boolean = surfaceHits.any { it.bounds.contains(mouseX, mouseY) }

    fun blocksInventoryInput(mouseX: Double, mouseY: Double): Boolean = session.mode == LayoutMode.EDIT || blocksPointer(mouseX, mouseY)

    fun capturePointerIfInside(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (!blocksPointer(mouseX, mouseY)) return false
        ui.capture(button)
        return true
    }

    fun releasePointerCapture(button: Int): Boolean {
        return ui.release(button)
    }

    /** Hosts dispatch this before native widgets/slots; blank panel space is also an owner. */
    fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        validation()
        if (hasPointerCapture || ui.awaitingRelease(button)) return ui.mouseClicked(mouseX, mouseY, button)
        surface.cancelPress()
        if (modulePanelOpen) {
            if (popupPointerBounds?.contains(mouseX, mouseY) == true || inPlacePointerBounds?.contains(mouseX, mouseY) == true) {
                ui.capture(button)
                inPlace.click(mouseX, mouseY, button)
            } else {
                inPlace.clear()
                ui.dismissModuleProperties(button)
                clearNativeInput()
                requestRebuild()
            }
            return true
        }
        if (popupPointerBounds != null) {
            ui.capture(button)
            inPlace.click(mouseX, mouseY, button)
            return true
        }
        if (pointerBounds?.contains(mouseX, mouseY) == true) {
            ui.capture(button)
            val footer = footerButtons.asReversed().firstOrNull { it.visible && it.active && it.isMouseOver(mouseX, mouseY) }
            // Navigation decides whether drafts survive (collapse) or are cancelled (return).
            // Neither is an ordinary field blur, including the first reset-confirmation press.
            inPlace.blur(footer == null && surface.confirmsDraftAt(mouseX, mouseY))
            if (footer != null) footer.mouseClicked(mouseX, mouseY, button)
            else surface.click(mouseX, mouseY, button)
            return true
        }
        if (inPlacePointerBounds?.contains(mouseX, mouseY) == true) {
            ui.capture(button)
            inPlace.click(mouseX, mouseY, button)
            return true
        }
        inPlace.blur(ui.targetBounds?.contains(mouseX, mouseY) != true)
        return ui.mouseClicked(mouseX, mouseY, button).also { if (it) requestRebuild() }
    }

    fun mouseDragged(mouseX: Double, mouseY: Double, button: Int): Boolean {
        validation()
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
        if (modulePanelOpen) {
            if (inPlacePointerBounds?.contains(mouseX, mouseY) == true || popupPointerBounds?.contains(mouseX, mouseY) == true)
                inPlace.scroll(mouseX, mouseY, scrollY)
            return true
        }
        if (popupPointerBounds?.contains(mouseX, mouseY) == true)
            return inPlace.scroll(mouseX, mouseY, scrollY)
        if (popupPointerBounds != null && pointerBounds?.contains(mouseX, mouseY) == true) inPlace.closePopup()
        else if (popupPointerBounds != null || inPlacePointerBounds?.contains(mouseX, mouseY) == true && pointerBounds?.contains(mouseX, mouseY) != true)
            return inPlace.scroll(mouseX, mouseY, scrollY)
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
        return inPlace.keyPressed(keyCode, scanCode, modifiers).also { if (it) validation() }
    }

    fun routeKey(keyCode: Int, scanCode: Int, modifiers: Int, closeKey: Boolean, nativeFocus: GuiEventListener? = null): Boolean {
        if (session.mode != LayoutMode.EDIT) retireEditKeys()
        if (ClientModuleInputRetirement.isRetiredKey(keyCode, scanCode)) return true
        val editing = session.mode == LayoutMode.EDIT
        if (keyPressed(keyCode, scanCode, modifiers)) {
            if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE || editing && session.mode != LayoutMode.EDIT)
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

    fun releaseKey(key: Int, scan: Int): Boolean = heldEditKeys.remove(key to scan)

    private fun retireKey(key: Int, scan: Int) {
        releaseKey(key, scan)
        ClientModuleInputRetirement.retireKey(key, scan)
    }

    private fun retireEditKeys() {
        // Focused fields may repeat during editing. Their held keys cannot repeat into stock.
        heldEditKeys.forEach { (key, scan) -> ClientModuleInputRetirement.retireKey(key, scan) }
        heldEditKeys.clear()
    }

    fun charTyped(char: Char, modifiers: Int): Boolean { validation(); return inPlace.charTyped(char, modifiers) }

    /** L30 before management, L50 after management, L60 before the sole host cursor tail. */
    fun renderInPlace(gui: GuiGraphics, font: Font, mouseX: Int, mouseY: Int, partialTick: Float) {
        validation(); inPlace.render(gui, font, mouseX, mouseY, partialTick)
    }
    fun renderPopup(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        validation(); inPlace.renderPopup(gui, mouseX, mouseY, partialTick)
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

        val committedControls = if (ui.draggingModule)
            session.visibleModuleViews.firstOrNull { it.type == ModuleType.INVENTORY_CONTROLS }?.committedBounds else null
        val panel = panelBounds(screenWidth, screenHeight, warningInset, committedControls ?: controls)
        bounds = panel
        surface.prepare(contentBoundsFor(panel))
        inPlace.sync(screenWidth, screenHeight, panel)
        val selected = when {
            ui.page == ManagementPage.TRANSFER -> transfer
            ui.page == ManagementPage.ADD -> add
            showingProtection -> requireNotNull(protectionContent)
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
            val reset = Button.builder(Component.translatable(if (nowMillis() < resetConfirmationUntil)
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
            }.bounds(left, top, controlWidth, PANEL_CONTROL_HEIGHT).build()
            if (!showingProtection && protection?.enabled != false) {
                addWidget(reset).also(footerButtons::add)
                reset.active = protection?.enabled != false
            }
            addWidget(Button.builder(Component.translatable(if (ui.page == ManagementPage.MAIN)
                "screen.latticeui.manage.close" else "screen.latticeui.manage.back")) {
                if (ui.page == ManagementPage.MAIN) toggleOpen() else backToList()
                requestRebuild()
            }.bounds(right - controlWidth, top, controlWidth, PANEL_CONTROL_HEIGHT).build()).also(footerButtons::add)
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
            gui.fill(left, top, right, bottom, BACKGROUND)
            gui.renderOutline(left, top, right - left, bottom - top, OUTLINE)
            gui.flush() // Opaque occluding surface before labels, widgets and their scissor.
            val scrollHint = if (surface.maxScroll > 0) Component.translatable("screen.latticeui.manage.scroll_hint") else null
            val hintWidth = scrollHint?.let { font.width(ClientText.clipped(font, it, HINT_WIDTH)) } ?: 0
            ClientText.draw(gui, font, selected.header, surface.left, top + 6,
                surface.width - hintWidth - if (scrollHint == null) 0 else PANEL_GAP, TEXT_COLOR)
            if (scrollHint != null) {
                ClientText.draw(gui, font, scrollHint, surface.right - hintWidth, top + 6, hintWidth, STATUS_COLOR)
            }
            surface.renderClipped(gui, mouseX, mouseY, partialTick, if (hostAddTooltips && selected === add) add.rowButtons else emptySet()) {
                selected.render(gui, font)
                val status = managementStatus
                if (selected === add && add.availabilityNotice != null && status != null && surface.width > 0) {
                    // Provider recovery instructions are not limited to the usual two-line notice.
                    font.split(status, surface.width).forEachIndexed { index, line ->
                        gui.drawString(font, line, surface.left, surface.y(selected.noticeTop) + 1 + index * font.lineHeight, STATUS_COLOR)
                    }
                } else ClientText.wrapped(gui, font, status,
                    surface.left, surface.y(selected.noticeTop) + 1, surface.width, STATUS_COLOR)
            }
            footerButtons.forEach { it.render(gui, mouseX, mouseY, partialTick) }
        }
    }

    fun openProtection() {
        if (protectionContent == null) return
        if (!ui.openProtection()) {
            showNotice(protection?.warning?.let { Component.translatable("screen.latticeui.protection.warning.${it.name.lowercase()}") }
                ?: Component.translatable("screen.latticeui.inventory.edit_requires_empty_cursor"))
            requestRebuild()
            return
        }
        resetConfirmationUntil = 0L
        inPlace.clear()
        notice = null
        clearNativeInput()
        surface.resetScroll()
        requestRebuild()
    }

    fun renderProtectionRegions(gui: GuiGraphics, font: Font, body: UiRect) {
        validation()
        if (isProtectionOpen) protectionContent?.renderRegions(gui, font, body)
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
        protectionContent?.cancelDraft()
        notice = null
        surface.resetScroll()
        requestRebuild()
    }

    private fun panelNotice(selected: ManagementContent): Component? {
        val message = when {
            notice != null -> notice
            selected === list && list.protectionExplanation != null -> null
            selected === protectionContent -> notice
            selected === transfer -> notice
            selected.selectedModule == null -> null
            else -> moduleNotice(selected.selectedModule!!)
        }
        val availability = if (selected === add) add.availabilityNotice else null
        return when {
            availability == null -> message
            message == null -> availability
            else -> Component.empty().append(message).append("\n").append(availability)
        }
    }

    private fun moduleNotice(module: ModuleView): Component? = when {
        !module.isVisible -> Component.translatable("screen.latticeui.manage.state.hidden")
        module.isTemporarilyCollapsed && module.isOffscreen -> Component.translatable("screen.latticeui.manage.state.collapsed_out_of_bounds")
        module.isTemporarilyCollapsed -> Component.translatable("screen.latticeui.manage.state.collapsed_conflict")
        module.type.minSize == module.type.maxSize -> Component.translatable("screen.latticeui.manage.size_fixed")
        else -> null
    }

    private fun panelBounds(screenWidth: Int, screenHeight: Int, warningInset: Int, controls: UiRect?): UiRect {
        val leftSpace = controls?.let { (it.left.toInt() - PANEL_GAP - PANEL_MARGIN).coerceAtLeast(0) } ?: 0
        val rightSpace = controls?.let { (screenWidth - it.right.toInt() - PANEL_GAP - PANEL_MARGIN).coerceAtLeast(0) } ?: 0
        val placeLeft = controls != null && leftSpace > rightSpace
        val panelWidth = (if (controls == null) screenWidth - PANEL_MARGIN * 2
            else if (placeLeft) leftSpace else rightSpace).coerceAtMost(PANEL_WIDTH).coerceAtLeast(0)
        val right = if (placeLeft) (controls.left.toInt() - PANEL_GAP).coerceAtLeast(0)
            else if (controls != null) (controls.right.toInt() + PANEL_GAP + panelWidth).coerceAtMost(screenWidth)
            else (screenWidth - PANEL_MARGIN).coerceAtLeast(0)
        val bottom = (screenHeight - PANEL_MARGIN - warningInset).coerceAtLeast(0)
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
        val BACKGROUND = 0xFF141B2A.toInt()
        val OUTLINE = 0xFFB4C7E8.toInt()
        val TEXT_COLOR = 0xFFFFFFFF.toInt()
        val STATUS_COLOR = 0xFFB9C8DD.toInt()
    }
}

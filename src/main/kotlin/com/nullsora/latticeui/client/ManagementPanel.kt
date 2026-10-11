package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutTransferFailure
import com.nullsora.latticeui.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.layout.ScreenProtectionKey
import com.nullsora.latticeui.layout.ScreenProtectionSession
import net.minecraft.Util
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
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
    private val endCarriedContainer: (String, Boolean) -> Unit = { _, _ -> },
    private val protection: ScreenProtectionSession? = null,
    private val protectionKey: ScreenProtectionKey? = null,
    private val protectionScope: Component = Component.empty(),
    private val protectionEditAllowed: () -> Boolean = { true },
    private val protectionChanged: () -> Unit = {},
    private val protectionTextHeight: (Component, Int) -> Int = { _, _ -> 96 },
) {
    private val surface = ManagementSurface()
    private val list = ManagementListContent(session, surface, ::showNotice, ::openSettings, ::openAdd, ::openTransfer, requestRebuild, endCarriedContainer,
        if (protection == null) null else ::openProtection)
    private val add = ManagementAddContent(session, surface, ::showNotice, ::backToList, requestRebuild)
    private val transfer = ManagementTransferContent(session, surface, ::showNotice, ::backToList,
        exportFileName, listTransferFiles, exportLayout, importLayout, openExportDirectory, requestRebuild)
    private var settings: ModuleSettingsContent? = null
    private var showingAdd = false
    private var showingTransfer = false
    private var showingProtection = false
    private val protectionContent = protection?.let { settings -> ScreenProtectionContent(session, settings,
        requireNotNull(protectionKey), protectionScope, surface, {
            if (protectionEditAllowed()) toggleEditMode(true, false)
            else showNotice(Component.translatable("screen.latticeui.inventory.edit_requires_empty_cursor"))
            requestRebuild()
        }, protectionChanged, requestRebuild, ::backToList, protectionTextHeight) }
    private var content: ManagementContent? = null
    private val footerButtons = mutableListOf<Button>()
    private var protectionRiskButton: Button? = null
    private var open = false
    private var bounds: UiRect? = null
    private var notice: Component? = null
    private var capturedButton: Int? = null
    private var resetConfirmationUntil = 0L

    val isOpen: Boolean get() = open
    val hasPointerCapture: Boolean get() = capturedButton != null
    val isProtectionOpen: Boolean get() = open && showingProtection
    val gridReferenceInstanceId: String? get() = if (open) settings?.selectedModule?.instanceId else null

    /** Runtime fallback only; the collapsed control's saved anchor/offset are not relocated. */
    fun sharedControlsBounds(): UiRect = if (protection?.enabled == false) UiRect(0.0, 0.0, 20.0, 20.0)
        else session.visibleModuleViews.firstOrNull { it.type == ModuleType.INVENTORY_CONTROLS }?.displayBounds
        ?: UiRect(0.0, 0.0, ModuleType.INVENTORY_CONTROLS.defaultSize.width.toDouble(), ModuleType.INVENTORY_CONTROLS.defaultSize.height.toDouble())

    fun toggleEditMode(cursorEmpty: Boolean, nativeGestureActive: Boolean): Boolean {
        if (protection?.enabled == false) return false
        if (session.mode == LayoutMode.USE && (!cursorEmpty || nativeGestureActive)) {
            showNotice(Component.translatable("screen.latticeui.inventory.edit_requires_empty_cursor"))
            return false
        }
        session.toggleMode()
        if (session.mode == LayoutMode.USE) protectionContent?.cancelDraft()
        cancelInput()
        clearNotice()
        clearNativeInput()
        requestRebuild()
        return true
    }

    fun toggleOpen() {
        cancelInput() // The control module cancels input before changing surfaces.
        open = !open
        notice = null
        if (!open) {
            settings = null
            showingAdd = false
            showingTransfer = false
            showingProtection = false
            protectionContent?.cancelDraft()
            surface.resetScroll()
        }
    }

    fun resetAfterLayoutReset() {
        resetConfirmationUntil = 0L
        list.resetPage()
        settings = null
        showingAdd = false
        showingTransfer = false
        showingProtection = false
        protectionContent?.cancelDraft()
        surface.resetScroll()
        notice = Component.translatable("screen.latticeui.manage.reset_complete")
    }

    fun showNotice(message: Component?) { notice = message }
    fun clearNotice() { notice = null }
    fun cancelInput() {
        capturedButton = null
        if (resetConfirmationUntil != 0L) notice = null
        resetConfirmationUntil = 0L
    }

    fun blocksPointer(mouseX: Double, mouseY: Double): Boolean = bounds?.contains(mouseX, mouseY) == true

    fun blocksInventoryInput(mouseX: Double, mouseY: Double): Boolean = session.mode == LayoutMode.EDIT || blocksPointer(mouseX, mouseY)

    fun capturePointerIfInside(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (!blocksPointer(mouseX, mouseY)) return false
        capturedButton = button
        return true
    }

    fun releasePointerCapture(button: Int): Boolean {
        val captured = capturedButton ?: return false
        if (captured == button) capturedButton = null
        return true
    }

    fun mouseScrolled(mouseX: Double, mouseY: Double, scrollY: Double): Boolean {
        if (!blocksPointer(mouseX, mouseY)) return false
        if (surface.contains(mouseX, mouseY) && scrollY != 0.0 && surface.scrollBy(scrollY)) {
            requestRebuild()
        }
        return true
    }

    /** Called during rendering so an idle confirmation expires visibly, without waiting for input. */
    fun updateConfirmation() {
        if (resetConfirmationUntil == 0L || nowMillis() < resetConfirmationUntil) return
        resetConfirmationUntil = 0L
        if (notice == Component.translatable("screen.latticeui.reset.confirm_notice")) notice = null
        footerButtons.firstOrNull()?.setMessage(Component.translatable("screen.latticeui.reset"))
    }

    fun rebuild(screenWidth: Int, screenHeight: Int, warningInset: Int = 0,
        controls: UiRect? = null, addWidget: (Button) -> Button) {
        // Keep the original press even if its button disappears during navigation/mutation.
        // Only a matching release, explicit cancellation, or Screen.init resize clears it.
        bounds = null
        content = null
        footerButtons.clear()
        protectionRiskButton = null
        surface.clearWidgets()
        if (!open) return

        val panel = panelBounds(screenWidth, screenHeight, warningInset, controls)
        bounds = panel
        surface.prepare(contentBoundsFor(panel))
        if (settings != null && settings?.exists() != true) {
            settings = null
            surface.resetScroll()
        }
        val selected = when {
            showingTransfer -> transfer
            showingAdd -> add
            showingProtection -> requireNotNull(protectionContent)
            else -> settings ?: list
        }
        selected.prepare()
        surface.bind(selected.height, addWidget)
        content = selected
        selected.build()
        if (showingProtection) {
            val risk = Button.builder(Component.translatable("screen.latticeui.protection.risk_short")) {}
                .bounds(surface.left, panel.top.toInt() + HEADER_HEIGHT, surface.width.coerceAtLeast(1), PANEL_CONTROL_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("screen.latticeui.protection.warning"))).build()
            risk.visible = panel.width > PADDING * 2 && panel.height >= HEADER_HEIGHT + FOOTER_HEIGHT + PROTECTION_RISK_HEIGHT
            protectionRiskButton = addWidget(risk)
        }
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
            addWidget(reset).also(footerButtons::add)
            reset.active = protection?.enabled != false && !showingProtection
            addWidget(Button.builder(Component.translatable("screen.latticeui.close")) {
                closeScreen()
            }.bounds(right - controlWidth, top, controlWidth, PANEL_CONTROL_HEIGHT).build()).also(footerButtons::add)
        }
    }

    fun render(gui: GuiGraphics, font: Font, mouseX: Int, mouseY: Int, partialTick: Float) {
        updateConfirmation()
        val panel = bounds ?: return
        val selected = content ?: return
        val left = panel.left.toInt()
        val top = panel.top.toInt()
        val right = panel.right.toInt()
        val bottom = panel.bottom.toInt()
        gui.fill(left, top, right, bottom, BACKGROUND)
        gui.renderOutline(left, top, right - left, bottom - top, OUTLINE)
        val scrollHint = if (surface.maxScroll > 0) Component.translatable("screen.latticeui.manage.scroll_hint") else null
        val hintWidth = scrollHint?.let { font.width(ClientText.clipped(font, it, HINT_WIDTH)) } ?: 0
        ClientText.draw(gui, font, selected.header, surface.left, top + 6,
            surface.width - hintWidth - if (scrollHint == null) 0 else PANEL_GAP, TEXT_COLOR)
        if (scrollHint != null) {
            ClientText.draw(gui, font, scrollHint, surface.right - hintWidth, top + 6, hintWidth, STATUS_COLOR)
        }
        surface.renderClipped(gui, mouseX, mouseY, partialTick) {
            selected.render(gui, font)
            ClientText.wrapped(gui, font, panelNotice(selected),
                surface.left, surface.y(selected.noticeTop) + 1, surface.width, STATUS_COLOR)
        }
        footerButtons.forEach { it.render(gui, mouseX, mouseY, partialTick) }
        protectionRiskButton?.render(gui, mouseX, mouseY, partialTick)
    }

    private fun openSettings(instanceId: String) {
        resetConfirmationUntil = 0L
        // Do not cancel capture here: the press that opened settings still owns its release.
        clearNativeInput()
        settings = ModuleSettingsContent(session, surface, instanceId, ::showNotice, ::backToList, requestRebuild)
        showingAdd = false
        notice = null
        surface.resetScroll()
        requestRebuild()
    }

    fun openProtection() {
        if (protectionContent == null) return
        resetConfirmationUntil = 0L
        open = true
        settings = null
        showingAdd = false
        showingTransfer = false
        showingProtection = true
        notice = null
        clearNativeInput()
        surface.resetScroll()
        requestRebuild()
    }

    fun renderProtectionRegions(gui: GuiGraphics, font: Font, body: UiRect) {
        if (isProtectionOpen) protectionContent?.renderRegions(gui, font, body)
    }

    private fun openAdd() {
        resetConfirmationUntil = 0L
        clearNativeInput()
        settings = null
        showingTransfer = false
        showingAdd = true
        notice = null
        surface.resetScroll()
        requestRebuild()
    }

    private fun openTransfer() {
        resetConfirmationUntil = 0L
        clearNativeInput()
        settings = null
        showingAdd = false
        showingTransfer = true
        notice = null
        transfer.reset()
        surface.resetScroll()
        requestRebuild()
    }

    private fun backToList() {
        resetConfirmationUntil = 0L
        clearNativeInput()
        settings = null
        showingAdd = false
        showingTransfer = false
        showingProtection = false
        if (protection?.enabled == false) open = false
        notice = null
        surface.resetScroll()
        requestRebuild()
    }

    private fun panelNotice(selected: ManagementContent): Component? = when {
        selected === protectionContent -> notice
        selected === transfer -> notice ?: if (session.mode == LayoutMode.USE) {
            Component.translatable("screen.latticeui.manage.edit_required")
        } else null
        notice != null -> notice
        session.mode == LayoutMode.USE -> Component.translatable("screen.latticeui.manage.edit_required")
        selected.selectedModule == null -> null
        else -> moduleNotice(selected.selectedModule!!)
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
        val top = (panel.top.toInt() + HEADER_HEIGHT + if (showingProtection) PROTECTION_RISK_HEIGHT else 0).coerceAtMost(panel.bottom.toInt())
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
        const val PROTECTION_RISK_HEIGHT = PANEL_CONTROL_HEIGHT + PANEL_GAP
        const val BOTTOM_INSET = 3
        const val HINT_WIDTH = 36
        val BACKGROUND = 0xFF141B2A.toInt()
        val OUTLINE = 0xFFB4C7E8.toInt()
        val TEXT_COLOR = 0xFFFFFFFF.toInt()
        val STATUS_COLOR = 0xFFB9C8DD.toInt()
    }
}

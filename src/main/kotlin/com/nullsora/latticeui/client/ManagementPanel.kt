package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutTransferFailure
import com.nullsora.latticeui.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import java.nio.file.Path

/** Frames one management content at a time; input capture belongs to the panel, not its widgets. */
internal class ManagementPanel(
    private val session: LayoutSession,
    private val requestRebuild: () -> Unit,
    private val clearNativeInput: () -> Unit,
    private val exportFileName: () -> String? = { null },
    private val listTransferFiles: () -> List<String> = { emptyList() },
    private val exportLayout: () -> LayoutTransferResult = { LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
    private val importLayout: (String) -> LayoutTransferResult = { LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
    private val openExportDirectory: (Path) -> Boolean = { false },
) {
    private val surface = ManagementSurface()
    private val list = ManagementListContent(session, surface, ::showNotice, ::openSettings, ::openTransfer, requestRebuild)
    private val transfer = ManagementTransferContent(session, surface, ::showNotice, ::backToList,
        exportFileName, listTransferFiles, exportLayout, importLayout, openExportDirectory, requestRebuild)
    private var settings: ModuleSettingsContent? = null
    private var showingTransfer = false
    private var content: ManagementContent? = null
    private var open = false
    private var bounds: UiRect? = null
    private var notice: Component? = null
    private var capturedButton: Int? = null

    val isOpen: Boolean get() = open
    val hasPointerCapture: Boolean get() = capturedButton != null
    val gridReferenceInstanceId: String? get() = if (open) settings?.selectedModule?.instanceId else null

    fun toggleOpen() {
        cancelInput() // Toolbar explicitly cancels input before changing surfaces.
        open = !open
        notice = null
        if (!open) {
            settings = null
            showingTransfer = false
            surface.resetScroll()
        }
    }

    fun resetAfterLayoutReset() {
        list.resetPage()
        settings = null
        showingTransfer = false
        surface.resetScroll()
        notice = Component.translatable("screen.latticeui.manage.reset_complete")
    }

    fun showNotice(message: Component?) { notice = message }
    fun clearNotice() { notice = null }
    fun cancelInput() { capturedButton = null }

    fun blocksPointer(mouseX: Double, mouseY: Double): Boolean = bounds?.contains(mouseX, mouseY) == true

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

    fun rebuild(screenWidth: Int, screenHeight: Int, warningInset: Int = 0, addWidget: (Button) -> Button) {
        // Keep the original press even if its button disappears during navigation/mutation.
        // Only a matching release, explicit cancellation, or Screen.init resize clears it.
        bounds = null
        content = null
        surface.clearWidgets()
        if (!open) return

        val panel = panelBounds(screenWidth, screenHeight, warningInset)
        bounds = panel
        surface.prepare(contentBoundsFor(panel))
        if (settings != null && settings?.exists() != true) {
            settings = null
            surface.resetScroll()
        }
        val selected = if (showingTransfer) transfer else settings ?: list
        selected.prepare()
        surface.bind(selected.height, addWidget)
        content = selected
        selected.build()
    }

    fun render(gui: GuiGraphics, font: Font, mouseX: Int, mouseY: Int, partialTick: Float) {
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
    }

    private fun openSettings(instanceId: String) {
        // Do not cancel capture here: the press that opened settings still owns its release.
        clearNativeInput()
        settings = ModuleSettingsContent(session, surface, instanceId, ::showNotice, ::backToList, requestRebuild)
        notice = null
        surface.resetScroll()
        requestRebuild()
    }

    private fun openTransfer() {
        clearNativeInput()
        settings = null
        showingTransfer = true
        notice = null
        transfer.reset()
        surface.resetScroll()
        requestRebuild()
    }

    private fun backToList() {
        clearNativeInput()
        settings = null
        showingTransfer = false
        notice = null
        surface.resetScroll()
        requestRebuild()
    }

    private fun panelNotice(selected: ManagementContent): Component? = when {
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

    private fun panelBounds(screenWidth: Int, screenHeight: Int, warningInset: Int): UiRect {
        val panelWidth = (screenWidth - PANEL_MARGIN * 2).coerceAtMost(PANEL_WIDTH).coerceAtLeast(0)
        val right = (screenWidth - PANEL_MARGIN).coerceAtLeast(0)
        val bottom = (screenHeight - PANEL_MARGIN - warningInset).coerceAtLeast(0)
        val top = PANEL_TOP.coerceAtMost(bottom).coerceAtLeast((TOOLBAR_BOTTOM + PANEL_GAP).coerceAtMost(bottom))
        return UiRect((right - panelWidth).coerceAtLeast(0).toDouble(), top.toDouble(),
            panelWidth.toDouble(), (bottom - top).coerceAtLeast(0).toDouble())
    }

    private fun contentBoundsFor(panel: UiRect): UiRect {
        val left = (panel.left.toInt() + PADDING).coerceAtMost(panel.right.toInt())
        val right = (panel.right.toInt() - PADDING).coerceAtLeast(left)
        val top = (panel.top.toInt() + HEADER_HEIGHT).coerceAtMost(panel.bottom.toInt())
        val bottom = (panel.bottom.toInt() - BOTTOM_INSET).coerceAtLeast(top)
        return UiRect(left.toDouble(), top.toDouble(), (right - left).toDouble(), (bottom - top).toDouble())
    }

    private companion object {
        const val PANEL_MARGIN = 8
        const val PANEL_WIDTH = 288
        const val PANEL_TOP = 38
        const val TOOLBAR_BOTTOM = 30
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

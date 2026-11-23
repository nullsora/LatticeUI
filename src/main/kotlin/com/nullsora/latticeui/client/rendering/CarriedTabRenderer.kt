package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.RenderType
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import kotlin.math.ceil
import kotlin.math.floor

/** Draws the same screen-space cells that own input; no independently rounded native button geometry. */
internal object CarriedTabRenderer {
    fun render(gui: GuiGraphics, font: Font, controls: CarriedTabControls, x: Double, y: Double) {
        val rows = controls.rowsAt(x, y)
        if (rows.isEmpty()) return
        UiLayers.render(gui, UiSurface.MODULE_LABEL, NativeUiPath.NONE) {
            rows.forEach { row ->
                row.tabs.forEach { drawTab(gui, font, it, multiPage = row.tabs.size > 1) }
            }
        }
    }

    fun renderPreview(gui: GuiGraphics, controls: CarriedTabControls) {
        val preview = controls.dropPreview ?: return
        UiLayers.render(gui, UiSurface.EDIT_OUTLINE, NativeUiPath.NONE) {
            val row = preview.titlePreview?.row
            row?.let {
                fill(gui, it.bounds, PREVIEW_TITLE)
                it.cells.forEach { cell ->
                    fill(gui, cell.bounds, if (preview.titlePreview.selected == preview.titlePreview.pages[cell.index].id)
                        PREVIEW_SELECTED else PREVIEW_TAB)
                    fill(gui, cell.bounds.copy(top = cell.bounds.bottom - 1.0, height = 1.0), ACTIVE_LINE)
                }
            }
            outline(gui, preview.bounds, PREVIEW_OUTLINE)
            preview.marker?.let { fill(gui, it, INSERT_MARKER) }
        }
    }

    fun renderPopup(gui: GuiGraphics, font: Font, controls: CarriedTabControls, x: Double, y: Double) {
        val popup = controls.popupView ?: return
        UiLayers.render(gui, UiSurface.POPUP, NativeUiPath.NONE) {
            fill(gui, popup.bounds, POPUP)
            outline(gui, popup.bounds, ACTIVE_LINE)
            val header = popup.bounds.copy(left = popup.bounds.left + 4.0, top = popup.bounds.top + 3.0,
                width = popup.bounds.width - 8.0, height = 9.0)
            drawName(gui, font, popup.label, header, ACTIVE_TEXT)
            popup.rows.forEach { row ->
                val hovered = row.bounds.contains(x, y)
                if (row.enabled && (row.focused || hovered)) fill(gui, row.bounds, HOVER_TAB)
                else if (row.selected) fill(gui, row.bounds, SELECTED)
                if (row.focused) outline(gui, row.bounds, FOCUS_LINE)
                val text = row.bounds.copy(left = row.bounds.left + 3.0, top = row.bounds.top + 2.0,
                    width = row.bounds.width - 8.0, height = 9.0)
                drawName(gui, font, row.label, text, if (row.enabled) ACTIVE_TEXT else MUTED_TEXT)
            }
            if (popup.rows.isNotEmpty() && popup.rows.size < popup.totalRows) {
                val top = popup.rows.first().bounds.top
                val height = popup.rows.last().bounds.bottom - top
                val unit = height / popup.totalRows
                fill(gui, UiRect(popup.bounds.right - 3.0, top + popup.scroll * unit, 1.0, popup.rows.size * unit), ACTIVE_LINE)
            }
        }
    }

    private fun drawTab(gui: GuiGraphics, font: Font, tab: CarriedTabControls.TabView, multiPage: Boolean) {
        val cell = tab.cell
        if (multiPage) {
            fill(gui, cell.bounds, when {
                tab.selected -> SELECTED
                tab.hovered -> HOVER_TAB
                else -> INACTIVE_TAB
            })
            fill(gui, cell.bounds.copy(top = cell.bounds.bottom - 1.0, height = 1.0),
                if (tab.selected) ACTIVE_LINE else INACTIVE_LINE)
            if (cell.index != 0) fill(gui, cell.bounds.copy(width = 1.0), INACTIVE_LINE)
        }
        if (tab.focused) outline(gui, if (tab.closeFocused) cell.close else cell.bounds,
            FOCUS_LINE)
        drawName(gui, font, tab.page.name, cell.text, if (tab.selected || tab.hovered || !multiPage) ACTIVE_TEXT else INACTIVE_TEXT)
        if ((tab.hovered || tab.focused) && cell.close.width >= font.width(CLOSE_TEXT)) {
            val x = cell.close.left + (cell.close.width - font.width(CLOSE_TEXT)) / 2.0
            gui.drawString(font, CLOSE_TEXT, x.toFloat(), cell.close.top.toFloat(), if (tab.closeFocused) ACTIVE_TEXT else CLOSE_COLOR, false)
        }
    }

    private fun drawName(gui: GuiGraphics, font: Font, label: Component, text: UiRect, color: Int) {
        val budget = floor(text.width).toInt()
        if (budget <= 0) return
        val clipped: FormattedText = if (font.width(label) <= budget) label else {
            val ellipsis = font.width(ELLIPSIS)
            if (ellipsis > budget) return
            FormattedText.composite(font.substrByWidth(label, budget - ellipsis), ELLIPSIS)
        }
        // Vanilla accepts integer GUI scissors only. This envelope rounds just the already
        // inset text region (not the hit/cell bounds), and the glyph budget never rounds up.
        gui.enableScissor(floor(text.left).toInt(), floor(text.top).toInt(), ceil(text.right).toInt(), ceil(text.bottom).toInt())
        try {
            gui.drawString(font, Language.getInstance().getVisualOrder(clipped), text.left.toFloat(), text.top.toFloat(), color, false)
        } finally {
            gui.disableScissor()
        }
    }

    private fun outline(gui: GuiGraphics, bounds: UiRect, color: Int) {
        if (bounds.width < 2.0 || bounds.height < 2.0) return
        fill(gui, bounds.copy(height = 1.0), color)
        fill(gui, bounds.copy(top = bounds.bottom - 1.0, height = 1.0), color)
        fill(gui, bounds.copy(top = bounds.top + 1.0, width = 1.0, height = bounds.height - 2.0), color)
        fill(gui, UiRect(bounds.right - 1.0, bounds.top + 1.0, 1.0, bounds.height - 2.0), color)
    }

    private fun fill(gui: GuiGraphics, bounds: UiRect, color: Int) {
        if (bounds.width <= 0.0 || bounds.height <= 0.0) return
        val matrix = gui.pose().last().pose()
        val buffer = gui.bufferSource().getBuffer(RenderType.gui())
        val x0 = bounds.left.toFloat()
        val x1 = bounds.right.toFloat()
        val y0 = bounds.top.toFloat()
        val y1 = bounds.bottom.toFloat()
        buffer.addVertex(matrix, x1, y1, 0.0f).setColor(color)
        buffer.addVertex(matrix, x1, y0, 0.0f).setColor(color)
        buffer.addVertex(matrix, x0, y0, 0.0f).setColor(color)
        buffer.addVertex(matrix, x0, y1, 0.0f).setColor(color)
    }

    private val SELECTED = 0xFF3B526A.toInt()
    private val ACTIVE_LINE = 0xFF9DB8D4.toInt()
    private val INACTIVE_LINE = 0xFF25303C.toInt()
    private val FOCUS_LINE = 0xFFA4CDFF.toInt()
    private val INACTIVE_TAB = 0xFF303942.toInt()
    private val HOVER_TAB = 0xFF4E626F.toInt()
    private const val ACTIVE_TEXT = -1
    private val INACTIVE_TEXT = 0xFFD9E1EC.toInt()
    private val MUTED_TEXT = 0xFF8A94A1.toInt()
    private val CLOSE_COLOR = 0xFFFFD5D5.toInt()
    private val PREVIEW_OUTLINE = 0xFF83E09B.toInt()
    private val PREVIEW_TITLE = 0xAB26394B.toInt()
    private val PREVIEW_TAB = 0xE92B3C49.toInt()
    private val PREVIEW_SELECTED = 0xFF497863.toInt()
    private val INSERT_MARKER = 0xFFB4FFC6.toInt()
    private val POPUP = 0xFF232C36.toInt()
    private val ELLIPSIS = Component.literal("…")
    private const val CLOSE_TEXT = "×"
}

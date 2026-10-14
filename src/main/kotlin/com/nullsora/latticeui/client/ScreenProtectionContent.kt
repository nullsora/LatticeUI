package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.ScreenProtectionSource
import com.nullsora.latticeui.layout.ScreenProtectionRegion
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.network.chat.Component

/** Compact management actions; every explicit operation goes through safe immediate persistence. */
internal class ScreenProtectionContent(
    private val ui: LayoutUiSession,
    private val surface: ManagementSurface,
    private val rebuild: () -> Unit,
    private val textHeight: (Component, Int) -> Int,
) : ManagementContent {
    private val settings get() = requireNotNull(ui.protection)
    private var riskHeight = 0
    private var scopeHeight = 0
    private var warningHeight = 0
    private var actionTop = 0
    private var listTop = 0
    private var selectedTop = 0
    private var selectedHeight = 0
    private var sizeTop = 0
    private val compact get() = surface.width < 180
    private val sizeRowHeight get() = if (compact) 35 else 23
    override val header get() = text("open")
    override val noticeTop get() = sizeTop + (if (ui.selectedRegion == null) 0 else 2 * sizeRowHeight) +
        if (ui.selectedRegionOffscreen) 23 else 0
    override val height get() = noticeTop + PANEL_NOTICE_HEIGHT
    private fun text(name: String) = Component.translatable("screen.latticeui.protection.$name")

    override fun prepare() {
        riskHeight = textHeight(text("risk_short"), surface.width).coerceAtLeast(9)
        scopeHeight = textHeight(text("scope_short"), surface.width).coerceAtLeast(18)
        warningHeight = settings.warning?.let { textHeight(text("warning.${it.name.lowercase()}"), surface.width) + PANEL_GAP } ?: 0
        actionTop = riskHeight + scopeHeight + warningHeight + 2 * PANEL_GAP
        listTop = actionTop + 2 * (PANEL_CONTROL_HEIGHT + PANEL_GAP)
        selectedTop = listTop + settings.regions.size * 23 + PANEL_GAP
        selectedHeight = selectedLabel()?.let { textHeight(it, surface.width).coerceAtLeast(9) + PANEL_GAP } ?: 0
        sizeTop = selectedTop + selectedHeight
    }

    fun cancelDraft() = Unit // Gestures and targets are owned by the GUI-lifetime UI session.

    override fun build() {
        val half = ((surface.width - PANEL_GAP) / 2).coerceAtLeast(1)
        surface.button(surface.left, actionTop, half, text("add")) { attempt { ui.addRegion() } }.active = ui.protectionEditable
        surface.button(surface.right - half, actionTop, half, text("delete")) { attempt { ui.deleteRegion() } }.active = ui.protectionEditable && ui.selectedRegion != null
        surface.button(surface.left, actionTop + 23, surface.width, text("defaults")) { attempt { ui.restoreProtectionDefaults() } }
            .active = ui.protectionEditable && settings.regions.any { it.modified }
        settings.regions.forEachIndexed { index, region ->
            val name = Component.literal("#${index + 1} ").append(regionName(region)).append(" / ").append(regionStatus(region))
            if (region.id == ui.regionTarget) name.append(" ✓")
            surface.button(surface.left, listTop + index * 23, surface.width, name) {
                ui.selectRegion(region.id); rebuild()
            }.active = ui.protectionEditable && region.active && !region.deleted
        }
        if (ui.selectedRegion != null) {
            listOf("width", "height").forEachIndexed { row, field ->
                val buttonWidth = minOf(20, ((surface.width - 3 * PANEL_GAP) / 4).coerceAtLeast(1))
                val buttonsLeft = if (compact) surface.left else surface.right - 4 * buttonWidth - 3 * PANEL_GAP
                listOf(-9, -1, 1, 9).forEachIndexed { column, delta ->
                    val dw = if (row == 0) delta else 0
                    val dh = if (row == 1) delta else 0
                    surface.button(buttonsLeft + column * (buttonWidth + PANEL_GAP), sizeTop + row * sizeRowHeight + if (compact) 12 else 0,
                        buttonWidth, Component.literal(when (delta) { -9 -> "--"; -1 -> "-"; 1 -> "+"; else -> "++" }),
                        Tooltip.create(Component.translatable("screen.latticeui.protection.step", text("field.$field"), if (delta > 0) "+$delta" else "$delta"))) {
                        attempt { ui.resizeRegion(dw, dh) }
                    }.active = ui.canResizeRegion(dw, dh)
                }
            }
            if (ui.selectedRegionOffscreen) {
                surface.button(surface.left, sizeTop + 2 * sizeRowHeight, surface.width, text("recover")) {
                    attempt { ui.recoverRegion() }
                }.active = ui.protectionEditable
            }
        }
    }

    private fun attempt(action: () -> Boolean) {
        if (!action() && settings.warning != null) surface.resetScroll()
        rebuild()
    }

    private fun regionName(region: ScreenProtectionRegion): Component = if (region.source == ScreenProtectionSource.AUTOMATIC)
        text("region.${region.id.substringBefore(':')}") else text("manual")

    private fun regionStatus(region: ScreenProtectionRegion): Component = text(when {
        region.deleted -> "deleted"
        !region.active -> "inactive"
        region.modified -> "modified"
        else -> "automatic"
    })

    private fun selectedLabel(): Component? = ui.selectedRegion?.let { region ->
        Component.translatable("screen.latticeui.protection.selected", settings.regions.indexOfFirst { it.id == region.id } + 1,
            regionName(region), regionStatus(region))
    }

    override fun render(gui: GuiGraphics, font: Font) {
        fun paragraph(message: Component, top: Int, color: Int) {
            if (surface.width <= 0) return
            font.split(message, surface.width).forEachIndexed { index, line -> gui.drawString(font, line, surface.left, surface.y(top) + index * 9, color) }
        }
        paragraph(text("risk_short"), 0, 0xFFFFC777.toInt())
        paragraph(text("scope_short"), riskHeight + PANEL_GAP, 0xFFB9C8DD.toInt())
        settings.warning?.let { paragraph(text("warning.${it.name.lowercase()}"), riskHeight + scopeHeight + 2 * PANEL_GAP, 0xFFFF7777.toInt()) }
        selectedLabel()?.let { paragraph(it, selectedTop, 0xFFFFD477.toInt()) }
        ui.selectedRegion?.relativeBounds?.let { rect ->
            val labelWidth = if (compact) surface.width else (surface.width - 4 * 20 - 4 * PANEL_GAP).coerceAtLeast(0)
            listOf(rect.width, rect.height).forEachIndexed { row, value ->
                ClientText.draw(gui, font, Component.translatable("screen.latticeui.protection.${if (row == 0) "width" else "height"}", value),
                    surface.left, surface.y(sizeTop + row * sizeRowHeight) + if (compact) 1 else 6, labelWidth, -1)
            }
        }
    }

    fun renderRegions(gui: GuiGraphics, font: Font, body: UiRect) {
        ui.protectionOverlays.forEach { region ->
            UiLayers.render(gui, UiSurface.PROTECTION, NativeUiPath.NONE) {
                val rect = region.bounds
                val color = if (!region.valid) 0xFFFF6666.toInt() else if (region.selected) 0xFFFFD477.toInt() else 0x886BAAFF.toInt()
                gui.fill(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt(), if (region.selected) 0x18FFD477 else 0x086BAAFF)
                gui.renderOutline(rect.left.toInt(), rect.top.toInt(), rect.width.toInt().coerceAtLeast(1), rect.height.toInt().coerceAtLeast(1), color)
                gui.drawString(font, "#${region.number}", rect.left.toInt() + 2, rect.top.toInt() + 2, color)
            }
        }
    }
}

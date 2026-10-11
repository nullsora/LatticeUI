package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ScreenProtectionKey
import com.nullsora.latticeui.layout.ScreenProtectionSession
import com.nullsora.latticeui.layout.ScreenProtectionSource
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.network.chat.Component

/** Native buttons, relative GUI-pixel drafts, explicit commit. No text focus or native key forwarding. */
internal class ScreenProtectionContent(
    private val layout: LayoutSession,
    private val settings: ScreenProtectionSession,
    private val key: ScreenProtectionKey,
    private val scope: Component,
    private val surface: ManagementSurface,
    private val enterEdit: () -> Unit,
    private val changed: () -> Unit,
    private val rebuild: () -> Unit,
    private val back: () -> Unit,
    private val textHeight: (Component, Int) -> Int,
) : ManagementContent {
    private var selected: String? = null
    private var adding = false
    private var draft: UiRect? = null
    private var listTop = 0
    private var actionTop = 0
    private var cautionHeight = 0
    private var storageWarningHeight = 0
    private var identityTop = 0
    override val header get() = text("open")
    override val noticeTop get() = buttonsEnd()
    override val height get() = noticeTop + 30
    private val editable get() = layout.mode == LayoutMode.EDIT && settings.enabled && settings.writable
    private fun text(name: String) = Component.translatable("screen.latticeui.protection.$name")

    override fun prepare() {
        if (layout.mode == LayoutMode.USE && draft != null) cancelDraft()
        cautionHeight = textHeight(text("warning"), surface.width).coerceAtLeast(18)
        storageWarningHeight = settings.warning?.let { textHeight(text("warning.${it.name.lowercase()}"), surface.width) + PANEL_GAP } ?: 0
        identityTop = cautionHeight + PANEL_GAP + storageWarningHeight
        listTop = identityTop + 4 * 23
        actionTop = listTop + settings.regions.size * 23 + 57
    }

    fun cancelDraft() { selected = null; adding = false; draft = null }

    override fun build() {
        surface.button(surface.left, identityTop, surface.width, Component.literal("Screen + Menu"),
            Tooltip.create(Component.translatable("screen.latticeui.protection.identity", key.screenClass, key.menuClass))) {}
        surface.button(surface.left, identityTop + 23, surface.width, scope, Tooltip.create(scope)) {}
        surface.button(surface.left, identityTop + 46, surface.width, text(if (settings.enabled) "disable" else "enable")) {
            val saved = settings.setEnabled(!settings.enabled)
            if (saved) {
                if (!settings.enabled) layout.setMode(LayoutMode.USE)
                cancelDraft()
                changed()
            }
            rebuildAfterSettingAttempt(saved)
        }.active = settings.writable
        surface.button(surface.left, identityTop + 69, surface.width, text("edit")) { enterEdit() }
            .active = settings.enabled && settings.writable && layout.mode == LayoutMode.USE
        settings.regions.forEachIndexed { index, region ->
            val name = Component.literal("#${index + 1} ").append(Component.translatable("screen.latticeui.protection.region.${region.id.substringBefore(':')}")
                .takeIf { region.source == ScreenProtectionSource.AUTOMATIC } ?: text("manual"))
                .append(" ").append(text(when { region.deleted -> "deleted"; !region.active -> "inactive"; region.modified -> "modified"; else -> "automatic" }))
            surface.button(surface.left, listTop + index * 23, surface.width, name, Tooltip.create(Component.literal(region.id))) {
                selected = region.id; adding = false; draft = if (editable) region.relativeBounds else null
                rebuild()
            }
        }
        val fields = listOf("x", "y", "w", "h")
        val half = ((surface.width - PANEL_GAP) / 2).coerceAtLeast(1)
        fields.forEachIndexed { row, field ->
            // Two rows per field make all four step choices readable on narrow viewports.
            listOf(-9, -1, 1, 9).forEachIndexed { column, delta ->
                val left = if (column % 2 == 0) surface.left else surface.right - half
                surface.button(left, actionTop + row * 46 + column / 2 * 23, half,
                    Component.literal("$field ${if (delta > 0) "+" else ""}$delta")) {
                    draft = draft?.let { when (field) {
                        "x" -> it.copy(left = it.left + delta)
                        "y" -> it.copy(top = it.top + delta)
                        "w" -> it.copy(width = it.width + delta)
                        else -> it.copy(height = it.height + delta)
                    } }
                    rebuild()
                }.active = editable && draft != null
            }
        }
        val buttonsTop = actionTop + 184
        fun button(row: Int, right: Boolean, name: String, active: Boolean, action: () -> Unit) {
            surface.button(if (right) surface.right - half else surface.left, buttonsTop + row * 23, half, text(name)) {
                if (active) action()
            }.active = active
        }
        button(0, false, "save", editable && draft?.let(::validDraft) == true) {
            val rect = requireNotNull(draft)
            val saved = if (adding) settings.add(rect) != null else selected?.let { settings.update(it, rect) } == true
            if (saved) { cancelDraft(); changed() }
            rebuildAfterSettingAttempt(saved)
        }
        button(0, true, "cancel", draft != null) { cancelDraft(); rebuild() }
        button(1, false, "add", editable) { selected = null; adding = true; draft = UiRect(0.0, 0.0, 18.0, 18.0); rebuild() }
        button(1, true, "delete", editable && selected != null) {
            val saved = settings.remove(requireNotNull(selected))
            if (saved) { cancelDraft(); changed() }
            rebuildAfterSettingAttempt(saved)
        }
        button(2, false, "defaults", editable) {
            val saved = settings.restoreDefaults()
            if (saved) { cancelDraft(); changed() }
            rebuildAfterSettingAttempt(saved)
        }
        surface.button(surface.left, buttonsTop + 69, surface.width, Component.translatable("screen.latticeui.manage.back")) {
            cancelDraft(); back()
        }
    }

    private fun rebuildAfterSettingAttempt(saved: Boolean) {
        // A rejected action must surface its storage warning, not leave it above a scrolled
        // Save button. The separate fixed risk hint remains visible even while reading it.
        if (!saved && settings.warning != null) surface.resetScroll()
        rebuild()
    }

    // Same public persistence bounds, checked before enabling commit; no invalid preview is saved.
    private fun validDraft(rect: UiRect) = rect.left.isFinite() && rect.top.isFinite() &&
        rect.left in -1_000_000.0..1_000_000.0 && rect.top in -1_000_000.0..1_000_000.0 &&
        rect.width > 0 && rect.width <= 4096 && rect.height > 0 && rect.height <= 4096 && rect.right.isFinite() && rect.bottom.isFinite()

    override fun render(gui: GuiGraphics, font: Font) {
        // Protection explanations are not the usual two-line panel notice: draw every measured
        // line, and let the surface scroll/scissor it instead of silently dropping the warning.
        fun paragraph(message: Component, top: Int, color: Int) {
            if (surface.width <= 0) return
            font.split(message, surface.width).forEachIndexed { index, line ->
                gui.drawString(font, line, surface.left, surface.y(top) + index * 9, color)
            }
        }
        paragraph(text("warning"), storageWarningHeight, 0xFFFFC777.toInt())
        draft?.let {
            val color = if (validDraft(it)) -1 else 0xFFFF7777.toInt()
            ClientText.draw(gui, font, text("preview"), surface.left, surface.y(actionTop - 49), surface.width, color)
            listOf("x=${it.left}", "y=${it.top}", "w=${it.width}", "h=${it.height}").forEachIndexed { index, value ->
                ClientText.draw(gui, font, Component.literal(value), surface.left, surface.y(actionTop - 40 + index * 9), surface.width, color)
            }
        }
        settings.warning?.let { paragraph(text("warning.${it.name.lowercase()}"), 0, 0xFFFF7777.toInt()) }
    }

    private fun buttonsEnd() = actionTop + 276

    fun renderRegions(gui: GuiGraphics, font: Font, body: UiRect) {
        settings.regions.forEachIndexed { index, region ->
            if (region.active && !region.deleted) region.bounds?.let { outline(gui, font, it, "#${index + 1}", selected == region.id) }
        }
        draft?.translated(body.left, body.top)?.let { outline(gui, font, it, if (adding) "+" else "*", true, validDraft(draft!!)) }
    }

    private fun outline(gui: GuiGraphics, font: Font, rect: UiRect, label: String, selected: Boolean, valid: Boolean = true) {
        if (rect.width <= 0 || rect.height <= 0) return
        val color = if (!valid) 0xFFFF6666.toInt() else if (selected) 0xFFFFD477.toInt() else 0x886BAAFF.toInt()
        gui.fill(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt(), if (selected) 0x18FFD477 else 0x086BAAFF)
        gui.renderOutline(rect.left.toInt(), rect.top.toInt(), rect.width.toInt().coerceAtLeast(1), rect.height.toInt().coerceAtLeast(1), color)
        gui.drawString(font, label, rect.left.toInt() + 2, rect.top.toInt() + 2, color)
    }
}

package com.nullsora.latticeui.client.rendering

import com.mojang.datafixers.util.Either
import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.client.theme.UiColors
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTextTooltip
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.inventory.tooltip.TooltipComponent
import net.minecraft.world.item.ItemStack
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RegisterClientTooltipComponentFactoriesEvent
import org.joml.Matrix4f
import kotlin.math.ceil
import kotlin.math.floor

/** Draws the same screen-space cells that own input; no independently rounded native button geometry. */
@EventBusSubscriber(modid = LatticeUI.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
internal object CarriedTabRenderer {
    fun render(gui: GuiGraphics, font: Font, rows: List<CarriedTabControls.RowView>, scissor: TitleScissor? = null) {
        val stages = rows.groupBy { requireNotNull(it.group.title).surface }
        for ((surface, stage) in stages.entries.sortedBy { it.key.z }) {
            UiLayers.render(gui, surface, NativeUiPath.NONE) {
                stage.forEach { row ->
                    val title = requireNotNull(row.group.title)
                    fun draw(visible: UiRect, clips: TitleScissor?) {
                        for (tab in row.tabs) {
                            if (tab.cell.bounds.intersects(visible)) drawTab(gui, font, tab, surface, clips)
                        }
                    }
                    if (title.paintBounds.singleOrNull() == title.bounds) {
                        draw(title.bounds, scissor)
                    } else if (title.paintBounds.isNotEmpty()) {
                        val clips = scissor ?: TitleScissor(gui)
                        for (piece in title.paintBounds) clips.clip(piece) { draw(piece, clips) }
                    }
                }
            }
        }
    }

    fun renderPreview(gui: GuiGraphics, controls: CarriedTabControls) {
        val preview = controls.dropPreview ?: return
        UiLayers.render(gui, UiSurface.EDIT_OUTLINE, NativeUiPath.NONE) {
            if (preview.marker == null) outline(gui, preview.bounds, PREVIEW_OUTLINE)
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
            drawName(gui, font, popup.label, header, UiColors.fontText)
            popup.rows.forEach { row ->
                val hovered = row.bounds.contains(x, y)
                if (row.enabled && (row.focused || hovered)) fill(gui, row.bounds, HOVER_TAB)
                else if (row.selected) fill(gui, row.bounds, SELECTED)
                if (row.focused) outline(gui, row.bounds, FOCUS_LINE)
                val text = row.bounds.copy(left = row.bounds.left + 3.0, top = row.bounds.top + 2.0,
                    width = row.bounds.width - 8.0, height = 9.0)
                drawName(gui, font, row.label, text, if (row.enabled) UiColors.fontText else UiColors.fontMuted)
            }
            if (popup.rows.isNotEmpty() && popup.rows.size < popup.totalRows) {
                val top = popup.rows.first().bounds.top
                val height = popup.rows.last().bounds.bottom - top
                val unit = height / popup.totalRows
                fill(gui, UiRect(popup.bounds.right - 3.0, top + popup.scroll * unit, 1.0, popup.rows.size * unit), ACTIVE_LINE)
            }
        }
    }

    /** Called in the host's deferred tooltip pass. The name stays native text, including wrapping. */
    fun renderTooltip(gui: GuiGraphics, font: Font, lines: List<Component>, x: Int, y: Int) {
        val elements = lines.mapIndexed { index, line ->
            if (index == 1) Either.right<FormattedText, TooltipComponent>(CloseHint(line))
            else Either.left<FormattedText, TooltipComponent>(line)
        }
        gui.renderComponentTooltipFromElements(font, elements, x, y, ItemStack.EMPTY)
    }

    @SubscribeEvent
    fun registerTooltipComponents(event: RegisterClientTooltipComponentFactoriesEvent) {
        event.register(CloseHint::class.java) { SmallCloseHint(it.text.visualOrderText) }
    }

    private class CloseHint(val text: Component) : TooltipComponent

    private class SmallCloseHint(private val text: FormattedCharSequence) : ClientTextTooltip(text) {
        override fun getHeight(): Int = super.getHeight() - CLOSE_HINT_REDUCTION

        override fun getWidth(font: Font): Int =
            Math.ceilDiv(super.getWidth(font) * (font.lineHeight - CLOSE_HINT_REDUCTION), font.lineHeight)

        override fun renderText(font: Font, x: Int, y: Int, matrix: Matrix4f, buffer: MultiBufferSource.BufferSource) {
            val color = UiColors.fontMuted ?: return
            val scale = (font.lineHeight - CLOSE_HINT_REDUCTION).toFloat() / font.lineHeight
            val local = Matrix4f(matrix).translate(x.toFloat(), y.toFloat(), 0f).scale(scale, scale, 1f)
            font.drawInBatch(text, 0f, 0f, color, true, local, buffer, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT)
        }
    }

    private fun drawTab(gui: GuiGraphics, font: Font, tab: CarriedTabControls.TabView, surface: UiSurface, scissor: TitleScissor?) {
        val cell = tab.cell
        fill(gui, cell.bounds, when {
            tab.selected -> SELECTED
            tab.hovered -> HOVER_TAB
            else -> INACTIVE_TAB
        })
        fill(gui, cell.bounds.copy(top = cell.bounds.bottom - 1.0, height = 1.0),
            if (tab.selected) ACTIVE_LINE else INACTIVE_LINE)
        if (cell.index != 0) fill(gui, cell.bounds.copy(width = 1.0), INACTIVE_LINE)
        if (tab.focused) outline(gui, if (tab.closeFocused) cell.close else cell.bounds,
            FOCUS_LINE)
        val stack = tab.page.icon?.takeUnless { it.isEmpty }
        val layout = cell.label(tab.showClose, hasIcon = stack != null)
        val icon = layout.icon
        if (stack != null && icon != null) drawItem(gui, stack, icon, surface, scissor)
        drawName(gui, font, tab.page.name, layout.text,
            if (tab.selected || tab.hovered) UiColors.fontText else UiColors.fontMuted,
            (layout.text.height / font.lineHeight).toFloat(), allowIconOnly = icon != null, scissor = scissor)
        val closeColor = UiColors.fontText ?: return
        if (tab.showClose && cell.close.width >= font.width(CLOSE_TEXT)) {
            val x = cell.close.left + (cell.close.width - font.width(CLOSE_TEXT)) / 2.0
            gui.drawString(font, CLOSE_TEXT, x.toFloat(), cell.close.top.toFloat(), closeColor, false)
        }
    }

    private fun drawItem(gui: GuiGraphics, stack: ItemStack, bounds: UiRect, surface: UiSurface,
        scissor: TitleScissor?) = clippedTo(gui, bounds, scissor) {
        val pose = gui.pose()
        pose.pushPose()
        try {
            pose.translate(bounds.left.toFloat(), bounds.top.toFloat(), 0f)
            UiLayers.placeTitleItem(pose, surface, (bounds.width / 16.0).toFloat())
            gui.renderItem(stack, 0, 0) // No count, durability bar or other slot decorations.
        } finally {
            pose.popPose()
        }
    }

    private fun drawName(gui: GuiGraphics, font: Font, label: Component, text: UiRect, color: Int?,
        scale: Float = 1f, allowIconOnly: Boolean = false, scissor: TitleScissor? = null) {
        if (color == null) return
        val budget = floor(text.width / scale).toInt()
        val clipped = ModuleTitleBars.ellipsizedName(font, label, budget, allowIconOnly) ?: return
        clippedTo(gui, text, scissor) {
            val pose = gui.pose()
            pose.pushPose()
            try {
                pose.translate(text.left.toFloat(), text.top.toFloat(), 0f)
                pose.scale(scale, scale, 1f)
                gui.drawString(font, Language.getInstance().getVisualOrder(clipped), 0f, 0f, color, false)
            } finally {
                pose.popPose()
            }
        }
    }

    private fun clippedTo(gui: GuiGraphics, bounds: UiRect, scissor: TitleScissor?, draw: () -> Unit) {
        // Keep the existing outward inset rounding, but never replace a fractional title clip
        // with GuiGraphics' whole-GUI-pixel scissor.
        val left = floor(bounds.left)
        val top = floor(bounds.top)
        val right = ceil(bounds.right)
        val bottom = ceil(bounds.bottom)
        if (scissor != null) return scissor.clip(UiRect(left, top, right - left, bottom - top), draw)
        gui.flush()
        gui.enableScissor(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
        try { draw() }
        finally { try { gui.flush() } finally { gui.disableScissor() } }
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

    private val SELECTED get() = UiColors.active
    private val ACTIVE_LINE get() = UiColors.accent
    private val INACTIVE_LINE get() = UiColors.border
    private val FOCUS_LINE get() = UiColors.outline
    private val INACTIVE_TAB get() = UiColors.control
    private val HOVER_TAB get() = UiColors.hover
    private val PREVIEW_OUTLINE get() = UiColors.outline
    private val INSERT_MARKER get() = UiColors.accent
    private val POPUP get() = UiColors.panel
    private const val CLOSE_TEXT = "×"
    private const val CLOSE_HINT_REDUCTION = 4
}

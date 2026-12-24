package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.client.theme.UiColors
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.client.gui.narration.NarratedElementType
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import org.lwjgl.glfw.GLFW.*

/** A single painted list with native focus, input and narration; only explicit activation saves. */
internal class InPlaceDropdown(
    private val labels: () -> List<Pair<String, Component>>,
    private val current: () -> String,
    private val valid: () -> Boolean,
    private val font: () -> Font?,
    private val submit: (String) -> EditResult,
) {
    val options get() = labels()
    var feedback = EditFeedback.NONE
        private set
    var failure: EditResult? = null
        private set
    private var highlighted = 0
    private var scroll = 0
    private var rows = 1
    private var rowHeight = ROW_HEIGHT
    private var viewportHeight = 0
    private var viewportWidth = 0
    private var owner: Field? = null
    private val items = mutableListOf<Item>()
    var popupBounds: UiRect? = null
        private set
    val open get() = popupBounds != null && valid() && owner?.visible == true
    val widgets get() = listOfNotNull(owner) + items

    internal abstract inner class Control(x: Int, y: Int, width: Int, height: Int, label: Component,
        private val leftInset: Int, private val rightInset: Int) : AbstractButton(x, y, width, height, label) {
        val textLeft get() = x + leftInset
        val textWidth get() = (width - leftInset - rightInset).coerceAtLeast(0)
        val truncated get() = font()?.let { it.width(message) > textWidth } == true
        val displayText: FormattedText get() {
            val font = font() ?: return message
            if (!truncated) return message
            val ellipsis = Component.literal("…")
            if (font.width(ellipsis) > textWidth) return Component.empty()
            return FormattedText.composite(font.substrByWidth(message, textWidth - font.width(ellipsis)), ellipsis)
        }
        override fun updateWidgetNarration(output: NarrationElementOutput) = defaultButtonNarrationText(output)
        protected fun drawText(gui: GuiGraphics, font: Font) {
            val color = UiColors.fontText ?: return
            if (textWidth > 0)
                gui.drawString(font, Language.getInstance().getVisualOrder(displayText), textLeft, y + (height - 8) / 2, color)
        }
    }

    internal inner class Field(x: Int, y: Int, width: Int, label: Component) : Control(x, y, width, 20, label, 5, 17) {
        override fun onPress() { if (valid() && owner === this && visible) toggle() }
        override fun updateWidgetNarration(output: NarrationElementOutput) {
            super.updateWidgetNarration(output)
            output.add(NarratedElementType.USAGE, Component.translatable("screen.latticeui.inplace.dropdown_open"))
        }
        override fun renderWidget(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
            val font = font() ?: return
            gui.fill(x, y, x + width, y + height, if (open) UiColors.active else if (isHovered) UiColors.hover else UiColors.control)
            gui.renderOutline(x, y, width, height, if (isHoveredOrFocused) UiColors.outline else UiColors.border)
            drawText(gui, font)
            val arrow = x + width - 9
            gui.fill(x + width - 17, y + 3, x + width - 16, y + height - 3, UiColors.border)
            for (line in 0..2) {
                val dy = if (open) 2 - line else line
                gui.fill(arrow - 3 + line, y + 8 + dy, arrow + 4 - line, y + 9 + dy, UiColors.text)
            }
        }
    }

    internal inner class Item(val optionId: String, private val index: Int, x: Int, y: Int, width: Int, label: Component) :
        Control(x, y, width, rowHeight, label, 10, 4) {
        val selected get() = current() == optionId
        val candidate get() = highlighted == index
        override fun onPress() { if (visible && this in items) commit(index) }
        override fun updateWidgetNarration(output: NarrationElementOutput) {
            super.updateWidgetNarration(output)
            output.add(NarratedElementType.POSITION, Component.translatable("narrator.position.list", index + 1, options.size))
            if (selected) output.add(NarratedElementType.HINT, Component.translatable("screen.latticeui.inplace.dropdown_current"))
            output.add(NarratedElementType.USAGE, Component.translatable("screen.latticeui.inplace.dropdown_choose"))
        }
        override fun renderWidget(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
            val font = font() ?: return
            if (candidate || isHovered) gui.fill(x, y, x + width, y + height, if (isHovered) UiColors.hover else UiColors.active)
            // The committed value has its own persistent marker, independent of the candidate fill.
            if (selected) gui.fill(x + 3, y + 4, x + 5, y + height - 4, UiColors.accent)
            drawText(gui, font)
        }
    }

    fun bind(x: Int, y: Int, width: Int, viewportWidth: Int, viewportHeight: Int, ownerVisible: Boolean): Field {
        if (this.viewportHeight != viewportHeight || this.viewportWidth != viewportWidth) close()
        this.viewportHeight = viewportHeight
        this.viewportWidth = viewportWidth
        val label = options.firstOrNull { it.first == current() }?.second ?: Component.literal("?")
        owner?.takeIf { it.x == x && it.y == y && it.width == width && it.visible == ownerVisible }?.let {
            it.message = label
            if (open) layoutPopup()
            refreshItemLabels()
            return it
        }
        hide()
        return Field(x, y, width, label).also { it.visible = ownerVisible; owner = it }
    }

    private fun toggle() {
        if (open) { close(); return }
        if (owner == null) return
        if (options.isEmpty() || viewportWidth < 3 || viewportHeight < 3) return
        highlighted = options.indexOfFirst { it.first == current() }.coerceAtLeast(0)
        layoutPopup()
        scroll = (highlighted - rows + 1).coerceAtLeast(0)
        rebuildItems()
    }

    private fun layoutPopup() {
        val field = owner ?: return
        val below = (viewportHeight - field.y - field.height).coerceAtLeast(0)
        val above = field.y.coerceAtLeast(0)
        rowHeight = minOf(ROW_HEIGHT, viewportHeight - 2)
        val desired = minOf(MAX_ROWS, options.size)
        val available = maxOf(below, above)
        rows = ((available - 2) / rowHeight).coerceIn(1, desired)
        val height = rows * rowHeight + 2
        val top = (if (below >= height) field.y + field.height else field.y - height)
            .coerceIn(0, viewportHeight - height)
        val textWidth = font()?.let { font -> options.maxOfOrNull { font.width(it.second) } } ?: 0
        val listWidth = maxOf(field.width, textWidth + 16 + if (options.size > rows) 6 else 0).coerceAtMost(viewportWidth)
        val left = (field.x + field.width - listWidth).coerceIn(0, viewportWidth - listWidth)
        val next = UiRect(left.toDouble(), top.toDouble(), listWidth.toDouble(), height.toDouble())
        if (next != popupBounds) {
            popupBounds = next
            scroll = scroll.coerceIn(0, (options.size - rows).coerceAtLeast(0))
            rebuildItems()
        }
    }

    private fun rebuildItems() {
        items.forEach { it.visible = false; it.setFocused(false); it.setTooltip(null) }
        items.clear()
        val rect = popupBounds ?: return
        val gutter = if (options.size > rows) 6 else 0
        options.drop(scroll).take(rows).forEachIndexed { row, option ->
            items += Item(option.first, scroll + row, rect.left.toInt() + 1, rect.top.toInt() + 1 + row * rowHeight,
                (rect.width.toInt() - 2 - gutter).coerceAtLeast(1), option.second).also { it.setFocused(it.candidate) }
        }
    }

    private fun refreshItemLabels() {
        val labels = options
        if (items.withIndex().any { (row, item) -> labels.getOrNull(scroll + row)?.first != item.optionId }) { close(); return }
        items.forEachIndexed { row, widget -> widget.message = labels[scroll + row].second }
    }

    private fun commit(index: Int) {
        if (!open) { close(); return }
        val option = options.getOrNull(index) ?: run { close(); return }
        val result = if (option.first == current()) EditResult.SAVED else submit(option.first)
        feedback = if (result == EditResult.SAVED) EditFeedback.NONE else EditFeedback.ERROR
        failure = result.takeUnless { it == EditResult.SAVED }
        if (result == EditResult.SAVED) owner?.message = options.firstOrNull { it.first == current() }?.second ?: Component.literal("?")
        close()
    }

    fun click(x: Double, y: Double, button: Int): Boolean {
        if (!open) return false
        val item = items.firstOrNull { it.visible && it.isMouseOver(x, y) }
        if (item != null) item.mouseClicked(x, y, button)
        else if (popupBounds?.contains(x, y) != true) close()
        return true
    }

    fun keyPressed(key: Int): Boolean {
        if (!open) return false
        when (key) {
            GLFW_KEY_TAB -> { close(); owner?.setFocused(true); return false }
            GLFW_KEY_ESCAPE -> close()
            GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> commit(highlighted)
            GLFW_KEY_UP, GLFW_KEY_DOWN -> {
                highlighted = (highlighted + if (key == GLFW_KEY_UP) -1 else 1).coerceIn(0, options.lastIndex)
                scroll = scroll.coerceIn((highlighted - rows + 1).coerceAtLeast(0), highlighted)
                rebuildItems()
            }
        }
        return true
    }

    fun scroll(delta: Double): Boolean {
        if (!open) return false
        if (delta != 0.0) {
            scroll = (scroll + if (delta > 0) -1 else 1).coerceIn(0, (options.size - rows).coerceAtLeast(0))
            rebuildItems()
        }
        return true
    }

    fun close() {
        popupBounds = null
        owner?.setFocused(false)
        items.forEach { it.visible = false; it.setFocused(false); it.setTooltip(null) }
        items.clear()
    }
    fun hide() { close(); owner?.let { it.visible = false; it.setFocused(false); it.setTooltip(null) } }
    fun tooltip(x: Double, y: Double): Component? {
        val widget = if (open) items.firstOrNull { it.visible && it.isMouseOver(x, y) }
            else owner?.takeIf { valid() && it.visible && it.isMouseOver(x, y) }
        return widget?.takeIf { it.truncated }?.message
    }
    fun renderPopup(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (!open) return
        layoutPopup()
        refreshItemLabels()
        val rect = popupBounds ?: return
        gui.fill(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt(), UiColors.panel)
        gui.renderOutline(rect.left.toInt(), rect.top.toInt(), rect.width.toInt(), rect.height.toInt(), UiColors.border)
        gui.enableScissor(rect.left.toInt() + 1, rect.top.toInt() + 1, rect.right.toInt() - 1, rect.bottom.toInt() - 1)
        try {
            items.forEach { it.render(gui, mouseX, mouseY, partialTick) }
            if (options.size > rows && rect.width >= 8) {
                val track = rect.height.toInt() - 2
                val thumb = (track * rows / options.size).coerceAtLeast(3).coerceAtMost(track)
                val top = rect.top.toInt() + 1 + (track - thumb) * scroll / (options.size - rows)
                gui.fill(rect.right.toInt() - 5, rect.top.toInt() + 1, rect.right.toInt() - 2, rect.bottom.toInt() - 1, UiColors.control)
                gui.fill(rect.right.toInt() - 5, top, rect.right.toInt() - 2, top + thumb, UiColors.accent)
            }
        } finally { gui.disableScissor() }
    }

    private companion object {
        const val ROW_HEIGHT = 16
        const val MAX_ROWS = 6
    }
}

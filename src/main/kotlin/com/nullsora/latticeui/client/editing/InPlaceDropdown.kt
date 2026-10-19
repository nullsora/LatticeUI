package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW.*

/** One finite native-button list, owned by a still-visible field. Arrow navigation never commits. */
internal class InPlaceDropdown(
    val options: List<Pair<String, Component>>,
    private val current: () -> String,
    private val valid: () -> Boolean,
    private val submit: (String) -> EditResult,
) {
    var feedback = EditFeedback.NONE
        private set
    var failure: EditResult? = null
        private set
    private var highlighted = 0
    private var scroll = 0
    private var rows = 1
    private var viewportHeight = 0
    private var viewportWidth = 0
    private var owner: Button? = null
    private val items = mutableListOf<Button>()
    var popupBounds: UiRect? = null
        private set
    val open get() = popupBounds != null && valid() && owner?.visible == true
    val widgets get() = listOfNotNull(owner) + items

    fun bind(x: Int, y: Int, width: Int, viewportWidth: Int, viewportHeight: Int, ownerVisible: Boolean): Button {
        if (this.viewportHeight != viewportHeight || this.viewportWidth != viewportWidth) close()
        this.viewportHeight = viewportHeight
        this.viewportWidth = viewportWidth
        val label = options.firstOrNull { it.first == current() }?.second ?: Component.literal("?")
        owner?.takeIf { it.x == x && it.y == y && it.width == width && it.visible == ownerVisible }?.let {
            it.message = label.copy().append(" ▾")
            return it
        }
        hide()
        lateinit var widget: Button
        widget = Button.builder(label.copy().append(" ▾")) {
            if (valid() && owner === widget && widget.visible) toggle()
        }.bounds(x, y, width, 20).build()
        widget.visible = ownerVisible
        owner = widget
        return widget
    }

    private fun toggle() {
        if (open) { close(); return }
        val field = owner ?: return
        highlighted = options.indexOfFirst { it.first == current() }.coerceAtLeast(0)
        val below = viewportHeight - field.y - field.height
        val above = field.y
        rows = (maxOf(below, above) / 20).coerceIn(1, options.size)
        val height = rows * 20
        val top = if (below >= height) field.y + field.height else (field.y - height).coerceAtLeast(0)
        // A compact closed field need not squeeze the finite option list. Keep its right edge
        // aligned to the owner where possible, while constraining the whole list to the viewport.
        val listWidth = maxOf(field.width, 150).coerceAtMost(viewportWidth)
        val left = (field.x + field.width - listWidth).coerceIn(0, (viewportWidth - listWidth).coerceAtLeast(0))
        popupBounds = UiRect(left.toDouble(), top.toDouble(), listWidth.toDouble(), height.toDouble())
        scroll = (highlighted - rows + 1).coerceAtLeast(0)
        rebuildItems()
    }

    private fun rebuildItems() {
        items.forEach { it.visible = false; it.setFocused(false) }
        items.clear()
        val rect = popupBounds ?: return
        options.drop(scroll).take(rows).forEachIndexed { row, option ->
            val index = scroll + row
            lateinit var widget: Button
            widget = Button.builder(option.second.copy().let { if (index == highlighted) it.append(" ◂") else it }) {
                if (widget.visible && widget in items) commit(index)
            }.bounds(rect.left.toInt(), rect.top.toInt() + row * 20, rect.width.toInt(), 20).build()
            items += widget
        }
    }

    private fun commit(index: Int) {
        if (!open) { close(); return }
        val result = if (options[index].first == current()) EditResult.SAVED else submit(options[index].first)
        feedback = if (result == EditResult.SAVED) EditFeedback.NONE else EditFeedback.ERROR
        failure = result.takeUnless { it == EditResult.SAVED }
        if (result == EditResult.SAVED) owner?.message = options.first { it.first == current() }.second.copy().append(" ▾")
        close()
    }

    fun click(x: Double, y: Double, button: Int): Boolean {
        if (!open) return false
        val item = items.firstOrNull { it.visible && it.isMouseOver(x, y) }
        if (item != null) item.mouseClicked(x, y, button) else close()
        return true
    }

    fun keyPressed(key: Int): Boolean {
        if (!open) return false
        when (key) {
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
    fun renderPopup(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (open) items.forEach { it.render(gui, mouseX, mouseY, partialTick) }
    }
}

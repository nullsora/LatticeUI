package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.client.theme.UiColors
import com.nullsora.latticeui.layout.UiRect
import kotlin.math.roundToInt
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT

internal const val PANEL_GAP = 3
internal const val PANEL_CONTROL_HEIGHT = 20
internal const val PANEL_NOTICE_HEIGHT = 20

/** Keep native activation, narration, focus and scrolling labels, replacing only our button skin. */
internal class PanelButton(builder: Button.Builder) : Button(builder) {
    var pressed = false
    override fun renderWidget(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val fill = when {
            !active -> UiColors.disabled
            pressed && isHovered -> UiColors.pressed
            isHoveredOrFocused -> UiColors.hover
            else -> UiColors.control
        }
        gui.fill(x, y, x + width, y + height, fill)
        gui.renderOutline(x, y, width, height, if (active && isHoveredOrFocused) UiColors.outline else UiColors.border)
        val color = (if (active) UiColors.fontText else UiColors.fontMuted) ?: return
        renderString(gui, Minecraft.getInstance().font, color)
    }
}

/** Only the two panel views use this surface: clipped content, scrolling and native widget registration. */
internal class ManagementSurface {
    private var viewport = UiRect(0.0, 0.0, 0.0, 0.0)
    private var contentHeight = 0
    private var scroll = 0
    private var addWidget: ((Button) -> Button)? = null
    private val widgets = mutableListOf<Button>()
    private val fixedWidgets = mutableSetOf<Button>()
    private val releaseWidgets = mutableSetOf<Button>()
    private var pressedWidget: Button? = null
    private var headerHeight = 0

    val left: Int get() = viewport.left.toInt()
    val right: Int get() = viewport.right.toInt()
    val width: Int get() = (right - left).coerceAtLeast(0)
    val maxScroll: Int get() = (contentHeight - viewport.height.roundToInt()).coerceAtLeast(0)
    val scrollOffset: Int get() = scroll

    fun clearWidgets() {
        widgets.forEach { it.visible = false; it.setFocused(false); it.setTooltip(null) }
        widgets.clear()
        fixedWidgets.clear()
        releaseWidgets.clear()
        cancelPress()
        addWidget = null
    }

    fun prepare(bounds: UiRect) { viewport = bounds }

    fun bind(height: Int, register: (Button) -> Button, fixedHeaderHeight: Int = 0) {
        contentHeight = height
        headerHeight = fixedHeaderHeight.coerceIn(0, viewport.height.roundToInt().coerceAtLeast(0))
        scroll = scroll.coerceIn(0, maxScroll)
        clearWidgets()
        addWidget = register
    }

    fun resetScroll() { scroll = 0 }
    /** Bind clamps against the newly selected content, not the previous tab's height. */
    fun restoreScroll(value: Int) { scroll = value.coerceAtLeast(0) }

    fun y(relative: Int): Int = viewport.top.toInt() + relative - scroll

    fun contains(x: Double, y: Double): Boolean = viewport.contains(x, y)

    /** Caller has already assigned the visible panel surface as the pointer owner. */
    fun click(x: Double, y: Double, button: Int): Boolean {
        if (!contains(x, y)) return false
        val target = widgets.asReversed().firstOrNull { it.visible && it.active && it.isMouseOver(x, y) } ?: return false
        if (button == GLFW_MOUSE_BUTTON_LEFT) {
            pressedWidget = target
            (target as? PanelButton)?.pressed = true
            if (target in releaseWidgets) return true
        }
        return target.mouseClicked(x, y, button)
    }

    fun takeRelease(x: Double, y: Double, button: Int): Button? {
        if (button != GLFW_MOUSE_BUTTON_LEFT) return null
        val target = pressedWidget
        cancelPress()
        return target?.takeIf { it in releaseWidgets && contains(x, y) && it.isMouseOver(x, y) }
    }

    fun cancelPress() {
        (pressedWidget as? PanelButton)?.pressed = false
        pressedWidget = null
    }

    fun focusedReleaseAction(focus: GuiEventListener?): Button? =
        (focus as? Button)?.takeIf { it in releaseWidgets && it.isFocused && it.visible && it.active }

    fun scrollBy(delta: Double): Boolean {
        val step = if (delta > 0) -23 else 23
        val next = (scroll + step).coerceIn(0, maxScroll)
        if (next == scroll) return false
        scroll = next
        return true
    }

    fun button(
        left: Int,
        relativeTop: Int,
        width: Int,
        message: Component,
        tooltip: Tooltip? = null,
        fixed: Boolean = false,
        activateOnRelease: Boolean = false,
        onPress: () -> Unit,
    ): Button {
        val top = if (fixed) viewport.top.toInt() + relativeTop else y(relativeTop)
        val builder = Button.builder(message) { onPress() }.bounds(left, top, width.coerceAtLeast(1), PANEL_CONTROL_HEIGHT)
        builder.tooltip(tooltip)
        val register = checkNotNull(addWidget) { "ManagementSurface must be bound before adding widgets" }
        val widget = register(PanelButton(builder))
        // AbstractWidget checks visible in click, hover, and focus navigation. Scissor alone
        // only affects rendering; a partially clipped button must not still activate by keyboard.
        widget.visible = viewport.width > 0 && viewport.height > 0 &&
            left >= viewport.left && top >= viewport.top + (if (fixed) 0 else headerHeight) &&
            left + widget.width <= viewport.right && top + PANEL_CONTROL_HEIGHT <= (if (fixed) viewport.top + headerHeight else viewport.bottom)
        widgets += widget
        if (fixed) fixedWidgets += widget
        if (activateOnRelease) releaseWidgets += widget
        return widget
    }

    fun renderClipped(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float,
        hostTooltipWidgets: Set<Button>, drawContent: () -> Unit) {
        val region = viewport
        if (region.width <= 0 || region.height <= 0) return
        fun draw(widget: Button) {
            val tooltip = widget.tooltip
            if (tooltip == null || widget !in hostTooltipWidgets) {
                widget.render(gui, mouseX, mouseY, partialTick)
                return
            }
            // Keep native hover and narration, but don't leave a reason in Screen's deferred
            // slot when this host paints its panel after the native tooltip pass.
            widget.setTooltip(null)
            try { widget.render(gui, mouseX, mouseY, partialTick) }
            finally { widget.setTooltip(tooltip) }
        }
        gui.flush()
        gui.enableScissor(region.left.toInt(), region.top.toInt(), region.right.toInt(), region.bottom.toInt())
        try {
            if (headerHeight > 0) {
                gui.enableScissor(region.left.toInt(), region.top.toInt() + headerHeight, region.right.toInt(), region.bottom.toInt())
                try {
                    drawContent()
                    widgets.filterNot { it in fixedWidgets }.forEach(::draw)
                } finally { try { gui.flush() } finally { gui.disableScissor() } }
                fixedWidgets.forEach(::draw)
            } else {
                drawContent()
                widgets.forEach(::draw)
            }
        } finally {
            try { gui.flush() } finally { gui.disableScissor() }
        }
    }
}

internal interface ManagementContent {
    val header: Component
    val height: Int
    val noticeTop: Int
    val headerHeight: Int get() = 0
    fun prepare()
    fun build()
    fun render(gui: GuiGraphics, font: Font)
}

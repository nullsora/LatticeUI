package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.catalog.ControlModuleLayout
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.network.chat.Component
import kotlin.math.floor

/** The gear's painted cell and native integer widget coordinates share this layout. */
internal class ControlModuleGeometry(val bounds: UiRect, val layout: ControlModuleLayout) {
    private val size = layout.buttonSize.toDouble()
    private val cell = UiRect(floor((bounds.width - size) / 2), floor((bounds.height - size) / 2), size, size)
    val visibleButton: UiRect = cell.translated(bounds.left, bounds.top)
    val widgetButton: UiRect = cell.translated(floor(bounds.left), floor(bounds.top))

    fun createButton(managementOpen: Boolean, activate: () -> Unit): Button =
        Button.builder(Component.literal("⚙")) { activate() }
            .bounds(widgetButton.left.toInt(), widgetButton.top.toInt(), layout.buttonSize, layout.buttonSize)
            .tooltip(Tooltip.create(Component.translatable(if (managementOpen)
                "screen.latticeui.manage.close" else "screen.latticeui.manage.open"))).build()

    val fractionX: Float get() = (bounds.left - floor(bounds.left)).toFloat()
    val fractionY: Float get() = (bounds.top - floor(bounds.top)).toFloat()
    fun widgetMouseX(screenX: Double): Double = screenX - fractionX
    fun widgetMouseY(screenY: Double): Double = screenY - fractionY
    fun renderMouseX(screenX: Double): Int = floor(widgetMouseX(screenX)).toInt()
    fun renderMouseY(screenY: Double): Int = floor(widgetMouseY(screenY)).toInt()
}

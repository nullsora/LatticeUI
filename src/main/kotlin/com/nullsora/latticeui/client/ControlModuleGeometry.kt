package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import kotlin.math.floor

/** The controls' painted cells and native integer widget coordinates share this layout. */
internal class ControlModuleGeometry(val bounds: UiRect) {
    private val size = ModuleType.INVENTORY_CONTROLS.defaultSize
    private val buttonSize = 24
    private val marginX = (size.width - buttonSize) / 2
    private val marginY = (size.height - 2 * buttonSize) / 3

    val buttons: List<UiRect> = listOf(
        UiRect(marginX.toDouble(), marginY.toDouble(), buttonSize.toDouble(), buttonSize.toDouble()),
        UiRect(marginX.toDouble(), (2 * marginY + buttonSize).toDouble(), buttonSize.toDouble(), buttonSize.toDouble()),
    )
    val editHighlight: UiRect = buttons.first().let { UiRect(it.left - 1, it.top - 1, it.width + 2, it.height + 2) }

    fun visibleButton(index: Int): UiRect = buttons[index].translated(bounds.left, bounds.top)

    fun widgetButton(index: Int): UiRect = buttons[index].translated(floor(bounds.left), floor(bounds.top))

    val fractionX: Float get() = (bounds.left - floor(bounds.left)).toFloat()
    val fractionY: Float get() = (bounds.top - floor(bounds.top)).toFloat()
    fun widgetMouseX(screenX: Double): Double = screenX - fractionX
    fun widgetMouseY(screenY: Double): Double = screenY - fractionY
    fun renderMouseX(screenX: Double): Int = floor(widgetMouseX(screenX)).toInt()
    fun renderMouseY(screenY: Double): Int = floor(widgetMouseY(screenY)).toInt()
}

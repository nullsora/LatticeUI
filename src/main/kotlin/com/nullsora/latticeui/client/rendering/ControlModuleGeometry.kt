package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.UiRect
import kotlin.math.floor

/** The controls' painted cells and native integer widget coordinates share this layout. */
internal class ControlModuleGeometry(val bounds: UiRect) {
    val compact: Boolean = minOf(bounds.width, bounds.height) == 18.0
    private val horizontal = bounds.width > bounds.height
    private val buttonSize = if (compact) 18 else 24
    private val along = if (horizontal) bounds.width else bounds.height
    private val across = if (horizontal) bounds.height else bounds.width
    private val marginAlong = (along - 2 * buttonSize) / 3
    private val marginAcross = (across - buttonSize) / 2

    val buttons: List<UiRect> = (0..1).map { index ->
        val start = marginAlong + index * (marginAlong + buttonSize)
        UiRect(if (horizontal) start else marginAcross, if (horizontal) marginAcross else start,
            buttonSize.toDouble(), buttonSize.toDouble())
    }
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

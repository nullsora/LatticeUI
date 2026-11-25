package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.catalog.ControlAction
import com.nullsora.latticeui.shared.catalog.ControlModuleLayout
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.network.chat.Component
import kotlin.math.floor

/** The controls' painted cells and native integer widget coordinates share this layout. */
internal class ControlModuleGeometry(val bounds: UiRect, val layout: ControlModuleLayout) {
    val compact: Boolean get() = layout.compact
    val actions get() = layout.actions
    private val horizontal = layout.horizontal
    private val buttonSize = layout.buttonSize
    private val along = if (horizontal) bounds.width else bounds.height
    private val across = if (horizontal) bounds.height else bounds.width
    private val freeAlong = along.toInt() - actions.size * buttonSize
    private val marginAcross = (across.toInt() - buttonSize) / 2

    val buttons: List<UiRect> = actions.indices.map { index ->
        // Distribute remainders across the gaps instead of giving widgets fractional local origins.
        val start = index * buttonSize + (index + 1) * freeAlong / (actions.size + 1)
        UiRect((if (horizontal) start else marginAcross).toDouble(), (if (horizontal) marginAcross else start).toDouble(),
            buttonSize.toDouble(), buttonSize.toDouble())
    }
    val editHighlight: UiRect = buttons[actions.indexOf(ControlAction.EDIT)].let { UiRect(it.left - 1, it.top - 1, it.width + 2, it.height + 2) }

    fun visibleButton(index: Int): UiRect = buttons[index].translated(bounds.left, bounds.top)

    fun widgetButton(index: Int): UiRect = buttons[index].translated(floor(bounds.left), floor(bounds.top))
    fun visibleButton(action: ControlAction): UiRect = visibleButton(actions.indexOf(action))
    fun widgetButton(action: ControlAction): UiRect = widgetButton(actions.indexOf(action))

    /** The actual native widgets use the same action ordering as painting and hit geometry. */
    fun createButtons(editing: Boolean, managementOpen: Boolean, modulesEditable: Boolean,
        activate: (ControlAction) -> Unit): List<Button> = actions.map { action ->
        val label = when (action) {
            ControlAction.EDIT -> Component.literal("E")
            ControlAction.MANAGEMENT -> Component.literal("⚙")
            ControlAction.VANILLA_INVENTORY -> Component.translatable(if (compact)
                "screen.latticeui.controls.vanilla_inventory_compact" else "screen.latticeui.controls.vanilla_inventory")
        }
        val tooltip = Component.translatable(when (action) {
            ControlAction.EDIT -> if (editing) "screen.latticeui.mode.switch_to_use" else "screen.latticeui.mode.switch_to_edit"
            ControlAction.MANAGEMENT -> if (managementOpen) "screen.latticeui.manage.close" else "screen.latticeui.manage.open"
            ControlAction.VANILLA_INVENTORY -> "screen.latticeui.controls.show_vanilla_inventory"
        })
        if (compact && modulesEditable) tooltip.append("\n").append(Component.translatable("screen.latticeui.controls.compact_drag"))
        val rect = widgetButton(action)
        Button.builder(label) { activate(action) }
            .bounds(rect.left.toInt(), rect.top.toInt(), rect.width.toInt(), rect.height.toInt())
            .tooltip(Tooltip.create(tooltip)).build()
    }

    val fractionX: Float get() = (bounds.left - floor(bounds.left)).toFloat()
    val fractionY: Float get() = (bounds.top - floor(bounds.top)).toFloat()
    fun widgetMouseX(screenX: Double): Double = screenX - fractionX
    fun widgetMouseY(screenY: Double): Double = screenY - fractionY
    fun renderMouseX(screenX: Double): Int = floor(widgetMouseX(screenX)).toInt()
    fun renderMouseY(screenY: Double): Int = floor(widgetMouseY(screenY)).toInt()
}

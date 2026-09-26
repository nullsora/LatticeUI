package com.nullsora.latticeui.layout

internal sealed class ModuleInstance(
    val instanceId: String,
    val instanceNumber: Int,
    val type: ModuleType,
    var gridOffset: GridOffset,
    var size: ModuleSize = type.defaultSize,
    var anchor: LayoutAnchor = LayoutAnchor.CENTER,
    var hidden: Boolean = false,
) {
    open fun mouseClicked(localX: Double, localY: Double, button: Int): Boolean = false

    open fun mouseReleased(localX: Double, localY: Double, button: Int): Boolean = false

    open fun cancelInput() = Unit

    open fun actionBounds(): UiRect? = null

    open fun counterCount(): Int? = null

    open fun isActionPressed(): Boolean = false
}

internal fun createModuleInstance(
    type: ModuleType,
    instanceId: String,
    instanceNumber: Int,
    gridOffset: GridOffset,
): ModuleInstance = when (type) {
    ModuleType.EXAMPLE_COUNTER -> CounterInstance(instanceId, instanceNumber, gridOffset)
    ModuleType.EXAMPLE_CARD -> CardInstance(instanceId, instanceNumber, gridOffset)
    ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR ->
        InventoryInstance(instanceId, instanceNumber, type, gridOffset)
}

internal fun createModulePreview(type: ModuleType): ModuleInstance =
    createModuleInstance(type, instanceId = "preview", instanceNumber = 0, gridOffset = GridOffset(0, 0))

private class CounterInstance(
    instanceId: String,
    instanceNumber: Int,
    gridOffset: GridOffset,
) : ModuleInstance(instanceId, instanceNumber, ModuleType.EXAMPLE_COUNTER, gridOffset) {
    private val counter = ExampleCounterModule()

    override fun mouseClicked(localX: Double, localY: Double, button: Int): Boolean =
        counter.mouseClicked(localX, localY, button)

    override fun mouseReleased(localX: Double, localY: Double, button: Int): Boolean =
        counter.mouseReleased(localX, localY, button)

    override fun cancelInput() {
        counter.cancelInput()
    }

    override fun actionBounds(): UiRect = counter.actionBounds

    override fun counterCount(): Int = counter.count

    override fun isActionPressed(): Boolean = counter.isActionPressed
}

private class CardInstance(
    instanceId: String,
    instanceNumber: Int,
    gridOffset: GridOffset,
) : ModuleInstance(instanceId, instanceNumber, ModuleType.EXAMPLE_CARD, gridOffset)

/** Inventory input/rendering belongs to the native container host, not the demo counter. */
private class InventoryInstance(
    instanceId: String,
    instanceNumber: Int,
    type: ModuleType,
    gridOffset: GridOffset,
) : ModuleInstance(instanceId, instanceNumber, type, gridOffset)

/** The P1 counter's local behavior. It has no knowledge of layout or screen-space coordinates. */
private class ExampleCounterModule {
    val actionBounds: UiRect = UiRect(left = 12.0, top = 64.0, width = 156.0, height = 20.0)

    var count: Int = 0
        private set

    private var actionPressed = false

    val isActionPressed: Boolean
        get() = actionPressed

    fun mouseClicked(localX: Double, localY: Double, button: Int): Boolean {
        if (button != PRIMARY_BUTTON || !actionBounds.contains(localX, localY)) {
            return false
        }

        actionPressed = true
        return true
    }

    fun mouseReleased(localX: Double, localY: Double, button: Int): Boolean {
        if (button != PRIMARY_BUTTON || !actionPressed) {
            return false
        }

        actionPressed = false
        if (!actionBounds.contains(localX, localY)) {
            return false
        }

        count += 1
        return true
    }

    fun cancelInput() {
        actionPressed = false
    }

    private companion object {
        const val PRIMARY_BUTTON = 0
    }
}

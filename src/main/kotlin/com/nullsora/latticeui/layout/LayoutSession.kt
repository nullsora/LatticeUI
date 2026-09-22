package com.nullsora.latticeui.layout

import kotlin.math.ceil
import kotlin.math.roundToInt

/** One layout-grid unit, expressed in GUI logical pixels. */
const val GRID_SIZE = 4.5

enum class LayoutMode {
    USE,
    EDIT,
}

/** A GUI-space rectangle whose right and bottom edges are exclusive. */
data class UiRect(
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
) {
    val right: Double
        get() = left + width

    val bottom: Double
        get() = top + height

    fun contains(x: Double, y: Double): Boolean = x >= left && x < right && y >= top && y < bottom

    fun intersects(other: UiRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun translated(x: Double, y: Double): UiRect = copy(left = left + x, top = top + y)
}

/** A saved displacement from the screen-centre layout anchor, measured in layout-grid units. */
data class GridOffset(
    val x: Int,
    val y: Int,
)

/**
 * Module definitions are deliberately separate from layout instances. A singleton definition may
 * have at most one instance, while ordinary definitions may be added more than once.
 */
enum class ModuleType(
    val stableId: String,
    val titleTranslationKey: String,
    val addTranslationKey: String,
    val singleton: Boolean,
    internal val width: Double,
    internal val height: Double,
) {
    EXAMPLE_COUNTER(
        stableId = "example_counter",
        titleTranslationKey = "screen.latticeui.module.example_counter",
        addTranslationKey = "screen.latticeui.manage.add_counter",
        singleton = true,
        width = 180.0,
        height = 100.0,
    ),
    EXAMPLE_CARD(
        stableId = "example_card",
        titleTranslationKey = "screen.latticeui.module.example_card",
        addTranslationKey = "screen.latticeui.manage.add_card",
        singleton = false,
        width = 108.0,
        height = 56.0,
    ),
}

/**
 * The layout-session view of an instance. Display bounds are generated once by the session and
 * are the rectangles consumers use for rendering, highlighting, and hit testing.
 */
data class ModuleView(
    val instanceId: String,
    val instanceNumber: Int,
    val type: ModuleType,
    val gridOffset: GridOffset,
    val isVisible: Boolean,
    val isOffscreen: Boolean,
    val displayBounds: UiRect?,
    val isDragging: Boolean,
    val isDragPreviewValid: Boolean,
    val dragPreviewOffset: GridOffset?,
    val actionBounds: UiRect?,
    val counterCount: Int?,
    val isActionPressed: Boolean,
)

/**
 * The P1 counter's local behavior. It has no knowledge of its layout instance or screen-space
 * coordinates.
 */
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

/**
 * Owns layout-module instances, resolves their display rectangles, and routes input. Positions
 * are retained as integer grid offsets from the centre anchor; this slice intentionally rejects
 * drag destinations that would put a complete ordinary module outside the viewport.
 */
class LayoutSession {
    private sealed class ModuleInstance(
        val instanceId: String,
        val instanceNumber: Int,
        val type: ModuleType,
        var gridOffset: GridOffset,
        var hidden: Boolean = false,
    ) {
        open fun mouseClicked(localX: Double, localY: Double, button: Int): Boolean = false

        open fun mouseReleased(localX: Double, localY: Double, button: Int): Boolean = false

        open fun cancelInput() = Unit

        open fun actionBounds(): UiRect? = null

        open fun counterCount(): Int? = null

        open fun isActionPressed(): Boolean = false
    }

    private class CounterInstance(
        instanceId: String,
        instanceNumber: Int,
        gridOffset: GridOffset,
    ) : ModuleInstance(instanceId, instanceNumber, ModuleType.EXAMPLE_COUNTER, gridOffset) {
        val counter = ExampleCounterModule()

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

    private data class ResolvedModule(
        val instance: ModuleInstance,
        val bounds: UiRect,
        val isDragging: Boolean,
        val isDragPreviewValid: Boolean,
        val dragPreviewOffset: GridOffset?,
    )

    private sealed class InputCapture(
        open val instance: ModuleInstance,
        open val button: Int,
    ) {
        data class Use(
            override val instance: ModuleInstance,
            override val button: Int,
        ) : InputCapture(instance, button)

        data class Edit(
            override val instance: ModuleInstance,
            override val button: Int,
            val grabOffsetX: Double,
            val grabOffsetY: Double,
            var previewOffset: GridOffset,
            var lastValidOffset: GridOffset,
            var isPreviewValid: Boolean,
        ) : InputCapture(instance, button)
    }

    private val moduleInstances = mutableListOf<ModuleInstance>()
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var nextInstanceNumber = 1
    private var inputCapture: InputCapture? = null
    private var consumedEditButton: Int? = null
    private var resolvedModules: List<ResolvedModule> = emptyList()

    var mode: LayoutMode = LayoutMode.USE
        private set

    init {
        installDefaultModules()
    }

    /** All definitions available to the P1 example screen. */
    val moduleTypes: List<ModuleType>
        get() = ModuleType.entries

    /** All instances, including hidden and offscreen ones, for module management. */
    val moduleViews: List<ModuleView>
        get() = moduleInstances.map(::toView)

    /** Visible instances in their rendering order. */
    val visibleModuleViews: List<ModuleView>
        get() = resolvedModules.map { resolved -> toView(resolved.instance) }

    val hasInputCapture: Boolean
        get() = inputCapture != null

    /** True while a captured or deliberately consumed module press still owns mouse input. */
    val hasInputConsumption: Boolean
        get() = inputCapture != null || consumedEditButton != null

    fun resize(width: Int, height: Int) {
        require(width >= 0) { "width must not be negative" }
        require(height >= 0) { "height must not be negative" }

        cancelInput()
        viewportWidth = width
        viewportHeight = height
        recalculateLayout()
    }

    fun setMode(mode: LayoutMode) {
        cancelInput()
        this.mode = mode
    }

    fun toggleMode() {
        setMode(if (mode == LayoutMode.USE) LayoutMode.EDIT else LayoutMode.USE)
    }

    /** Adds a new visible instance at the first valid grid location, if the type permits it. */
    fun addModule(type: ModuleType): ModuleView? {
        if (mode != LayoutMode.EDIT) {
            return null
        }

        cancelInput()
        if (type.singleton && moduleInstances.any { it.type == type }) {
            return null
        }

        val placement = findAvailablePlacement(createPreviewInstance(type)) ?: return null
        val instance = createInstance(type, placement)
        moduleInstances += instance
        recalculateLayout()
        return toView(instance)
    }

    fun canAdd(type: ModuleType): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        if (type.singleton && moduleInstances.any { it.type == type }) {
            return false
        }

        return findAvailablePlacement(createPreviewInstance(type)) != null
    }

    /** Hiding changes presentation only; the instance and its module-local state remain intact. */
    fun hideModule(instanceId: String): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        cancelInput()
        val instance = moduleInstances.firstOrNull { it.instanceId == instanceId } ?: return false
        if (instance.hidden) {
            return false
        }

        instance.hidden = true
        recalculateLayout()
        return true
    }

    /**
     * Restores a hidden instance instead of creating another one. If a resize made its saved
     * position unavailable, the explicit restore action finds a valid on-screen grid location.
     */
    fun restoreModule(instanceId: String): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        cancelInput()
        val instance = moduleInstances.firstOrNull { it.instanceId == instanceId } ?: return false
        if (!instance.hidden) {
            return false
        }

        val placement = validOrAvailablePlacement(instance) ?: return false
        instance.gridOffset = placement
        instance.hidden = false
        recalculateLayout()
        return true
    }

    /** Brings a visible offscreen instance, or a hidden instance, back to a valid grid location. */
    fun recoverModule(instanceId: String): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        cancelInput()
        val instance = moduleInstances.firstOrNull { it.instanceId == instanceId } ?: return false

        val placement = validOrAvailablePlacement(instance) ?: return false
        instance.gridOffset = placement
        instance.hidden = false
        recalculateLayout()
        return true
    }

    fun removeModule(instanceId: String): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        cancelInput()
        val instance = moduleInstances.firstOrNull { it.instanceId == instanceId } ?: return false

        moduleInstances.remove(instance)
        recalculateLayout()
        return true
    }

    /** Replaces the current collection with the one-counter default layout in edit mode. */
    fun resetToDefaultLayout(): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        cancelInput()
        installDefaultModules()
        recalculateLayout()
        return true
    }

    fun mouseClicked(screenX: Double, screenY: Double, button: Int): Boolean {
        if (hasInputConsumption) {
            return true
        }

        val target = hitModule(screenX, screenY) ?: return false
        if (mode == LayoutMode.EDIT) {
            if (button != PRIMARY_BUTTON) {
                consumedEditButton = button
                return true
            }

            inputCapture = InputCapture.Edit(
                instance = target.instance,
                button = button,
                grabOffsetX = screenX - target.bounds.left,
                grabOffsetY = screenY - target.bounds.top,
                previewOffset = target.instance.gridOffset,
                lastValidOffset = target.instance.gridOffset,
                isPreviewValid = true,
            )
            recalculateLayout()
            return true
        }

        if (!target.instance.mouseClicked(screenX - target.bounds.left, screenY - target.bounds.top, button)) {
            return false
        }

        inputCapture = InputCapture.Use(target.instance, button)
        recalculateLayout()
        return true
    }

    fun mouseDragged(screenX: Double, screenY: Double, button: Int): Boolean {
        if (consumedEditButton != null) {
            return true
        }

        val capture = inputCapture ?: return false
        if (capture is InputCapture.Edit && capture.button == button && button == PRIMARY_BUTTON) {
            updateDragPreview(capture, screenX, screenY)
        }
        return true
    }

    fun mouseReleased(screenX: Double, screenY: Double, button: Int): Boolean {
        if (consumedEditButton != null) {
            if (consumedEditButton == button) {
                consumedEditButton = null
            }
            return true
        }

        val capture = inputCapture ?: return false
        if (capture.button != button) {
            return true
        }

        when (capture) {
            is InputCapture.Use -> {
                inputCapture = null
                val bounds = resolvedModules.firstOrNull { it.instance === capture.instance }?.bounds
                    ?: boundsFor(capture.instance, capture.instance.gridOffset)
                capture.instance.mouseReleased(screenX - bounds.left, screenY - bounds.top, button)
            }

            is InputCapture.Edit -> {
                if (button == PRIMARY_BUTTON) {
                    updateDragPreview(capture, screenX, screenY)
                    capture.instance.gridOffset = capture.lastValidOffset
                }
                inputCapture = null
            }
        }

        recalculateLayout()
        return true
    }

    /** Cancels module-local presses and any session-wide capture without changing saved layout. */
    fun cancelInput() {
        inputCapture = null
        consumedEditButton = null
        moduleInstances.forEach(ModuleInstance::cancelInput)
        recalculateLayout()
    }

    fun close() {
        cancelInput()
    }

    /** Lets a native host consume clicks over a module even when no module-local action handled it. */
    fun hasVisibleModuleAt(screenX: Double, screenY: Double): Boolean = hitModule(screenX, screenY) != null

    private fun updateDragPreview(capture: InputCapture.Edit, screenX: Double, screenY: Double) {
        val targetOffset = gridOffsetForPointer(capture, screenX, screenY)
        capture.previewOffset = targetOffset
        capture.isPreviewValid = isValidPlacement(capture.instance, targetOffset)
        if (capture.isPreviewValid) {
            capture.lastValidOffset = targetOffset
        }
        recalculateLayout()
    }

    private fun gridOffsetForPointer(capture: InputCapture.Edit, screenX: Double, screenY: Double): GridOffset {
        val moduleCenterX = screenX - capture.grabOffsetX + capture.instance.type.width / 2.0
        val moduleCenterY = screenY - capture.grabOffsetY + capture.instance.type.height / 2.0
        return GridOffset(
            x = ((moduleCenterX - viewportWidth / 2.0) / GRID_SIZE).roundToInt(),
            y = ((moduleCenterY - viewportHeight / 2.0) / GRID_SIZE).roundToInt(),
        )
    }

    private fun validOrAvailablePlacement(instance: ModuleInstance): GridOffset? =
        instance.gridOffset.takeIf { isValidPlacement(instance, it) } ?: findAvailablePlacement(instance)

    private fun findAvailablePlacement(instance: ModuleInstance): GridOffset? {
        val maximumRadius = maxOf(
            ceil(viewportWidth / GRID_SIZE).toInt(),
            ceil(viewportHeight / GRID_SIZE).toInt(),
        ) + 2

        for (radius in 0..maximumRadius) {
            for (candidate in candidatesAtRadius(radius)) {
                if (isValidPlacement(instance, candidate)) {
                    return candidate
                }
            }
        }
        return null
    }

    private fun candidatesAtRadius(radius: Int): List<GridOffset> {
        if (radius == 0) {
            return listOf(GridOffset(0, 0))
        }

        val candidates = linkedSetOf(
            GridOffset(0, -radius),
            GridOffset(radius, 0),
            GridOffset(0, radius),
            GridOffset(-radius, 0),
        )
        for (coordinate in -radius..radius) {
            candidates += GridOffset(coordinate, -radius)
            candidates += GridOffset(coordinate, radius)
            candidates += GridOffset(-radius, coordinate)
            candidates += GridOffset(radius, coordinate)
        }
        return candidates.toList()
    }

    private fun isValidPlacement(instance: ModuleInstance, gridOffset: GridOffset): Boolean {
        val candidateBounds = boundsFor(instance, gridOffset)
        if (!isFullyInViewport(candidateBounds)) {
            return false
        }

        return moduleInstances.none { other ->
            other !== instance && !other.hidden && candidateBounds.intersects(boundsFor(other, other.gridOffset))
        }
    }

    private fun hitModule(screenX: Double, screenY: Double): ResolvedModule? =
        resolvedModules.asReversed().firstOrNull { it.bounds.contains(screenX, screenY) }

    private fun recalculateLayout() {
        val dragging = inputCapture as? InputCapture.Edit
        resolvedModules = moduleInstances.asSequence()
            .filterNot { it.hidden }
            .map { instance ->
                val preview = dragging?.takeIf { it.instance === instance }
                val gridOffset = preview?.previewOffset ?: instance.gridOffset
                ResolvedModule(
                    instance = instance,
                    bounds = boundsFor(instance, gridOffset),
                    isDragging = preview != null,
                    isDragPreviewValid = preview?.isPreviewValid ?: true,
                    dragPreviewOffset = preview?.previewOffset,
                )
            }
            .toList()
    }

    private fun toView(instance: ModuleInstance): ModuleView {
        val resolved = resolvedModules.firstOrNull { it.instance === instance }
        val bounds = resolved?.bounds
        return ModuleView(
            instanceId = instance.instanceId,
            instanceNumber = instance.instanceNumber,
            type = instance.type,
            gridOffset = instance.gridOffset,
            isVisible = !instance.hidden,
            isOffscreen = !isFullyInViewport(bounds ?: boundsFor(instance, instance.gridOffset)),
            displayBounds = bounds,
            isDragging = resolved?.isDragging ?: false,
            isDragPreviewValid = resolved?.isDragPreviewValid ?: true,
            dragPreviewOffset = resolved?.dragPreviewOffset,
            actionBounds = instance.actionBounds()?.let { localBounds ->
                bounds?.let { displayBounds -> localBounds.translated(displayBounds.left, displayBounds.top) }
            },
            counterCount = instance.counterCount(),
            isActionPressed = instance.isActionPressed(),
        )
    }

    private fun boundsFor(instance: ModuleInstance, gridOffset: GridOffset): UiRect = UiRect(
        left = viewportWidth / 2.0 + gridOffset.x * GRID_SIZE - instance.type.width / 2.0,
        top = viewportHeight / 2.0 + gridOffset.y * GRID_SIZE - instance.type.height / 2.0,
        width = instance.type.width,
        height = instance.type.height,
    )

    private fun isFullyInViewport(bounds: UiRect): Boolean =
        bounds.left >= 0.0 && bounds.top >= 0.0 && bounds.right <= viewportWidth && bounds.bottom <= viewportHeight

    private fun installDefaultModules() {
        moduleInstances.clear()
        nextInstanceNumber = 1
        moduleInstances += createInstance(ModuleType.EXAMPLE_COUNTER, GridOffset(0, 0))
    }

    private fun createInstance(type: ModuleType, gridOffset: GridOffset): ModuleInstance {
        val instanceNumber = nextInstanceNumber++
        val instanceId = "${type.stableId}-$instanceNumber"
        return when (type) {
            ModuleType.EXAMPLE_COUNTER -> CounterInstance(instanceId, instanceNumber, gridOffset)
            ModuleType.EXAMPLE_CARD -> CardInstance(instanceId, instanceNumber, gridOffset)
        }
    }

    private fun createPreviewInstance(type: ModuleType): ModuleInstance = when (type) {
        ModuleType.EXAMPLE_COUNTER -> CounterInstance("preview", 0, GridOffset(0, 0))
        ModuleType.EXAMPLE_CARD -> CardInstance("preview", 0, GridOffset(0, 0))
    }

    private companion object {
        const val PRIMARY_BUTTON = 0
    }
}

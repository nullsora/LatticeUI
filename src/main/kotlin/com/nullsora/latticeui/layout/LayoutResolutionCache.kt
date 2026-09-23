package com.nullsora.latticeui.layout

internal data class DragPreview(
    val instance: ModuleInstance,
    val gridOffset: GridOffset,
    val isValid: Boolean,
)

internal data class ResolvedModule(
    val instance: ModuleInstance,
    val bounds: UiRect,
    val isDragging: Boolean,
    val isDragPreviewValid: Boolean,
    val dragPreviewOffset: GridOffset?,
)

/** Caches one committed geometry resolution and projects it into host-facing module views. */
internal class LayoutResolutionCache {
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var resolvedModules: List<ResolvedModule> = emptyList()
    private var calculationCount = 0L
    private var totalNanos = 0L
    private var lastNanos = 0L

    var committedResolution: GeometryResolution = GeometryResolution.empty()
        private set

    val metrics: LayoutMetrics
        get() = LayoutMetrics(calculationCount, totalNanos, lastNanos)

    fun recalculate(
        viewportWidth: Int,
        viewportHeight: Int,
        instances: List<ModuleInstance>,
        dragPreview: DragPreview?,
    ) {
        val startedAt = System.nanoTime()
        this.viewportWidth = viewportWidth
        this.viewportHeight = viewportHeight
        committedResolution = LayoutGeometry.resolve(
            viewportWidth,
            viewportHeight,
            instances.map { it.toLayoutParticipant() },
        )
        val instancesById = instances.associateBy(ModuleInstance::instanceId)
        resolvedModules = committedResolution.accepted.mapNotNull { placement ->
            val instance = instancesById[placement.instanceId] ?: return@mapNotNull null
            val preview = dragPreview?.takeIf { it.instance === instance }
            ResolvedModule(
                instance = instance,
                bounds = preview?.let { boundsFor(instance, it.gridOffset) } ?: placement.bounds,
                isDragging = preview != null,
                isDragPreviewValid = preview?.isValid ?: true,
                dragPreviewOffset = preview?.gridOffset,
            )
        }
        lastNanos = System.nanoTime() - startedAt
        totalNanos += lastNanos
        calculationCount += 1
    }

    fun moduleViews(instances: List<ModuleInstance>): List<ModuleView> = instances.map(::toView)

    fun viewFor(instance: ModuleInstance): ModuleView = toView(instance)

    fun visibleModuleViews(): List<ModuleView> = resolvedModules.map { toView(it.instance) }

    fun editGridReference(preferredInstanceId: String?, lastEditedInstanceId: String?): ModuleInstance? =
        resolvedModules.firstOrNull { it.isDragging }?.instance
            ?: resolvedModules.firstOrNull { it.instance.instanceId == preferredInstanceId }?.instance
            ?: resolvedModules.firstOrNull { it.instance.instanceId == lastEditedInstanceId }?.instance
            ?: resolvedModules.firstOrNull()?.instance

    fun hit(screenX: Double, screenY: Double): ResolvedModule? =
        resolvedModules.asReversed().firstOrNull { it.bounds.contains(screenX, screenY) }

    fun resolvedBoundsFor(instance: ModuleInstance): UiRect? =
        resolvedModules.firstOrNull { it.instance === instance }?.bounds

    fun boundsFor(instance: ModuleInstance, gridOffset: GridOffset): UiRect = LayoutGeometry.bounds(
        viewportWidth,
        viewportHeight,
        gridOffset,
        instance.size,
        instance.anchor,
    )

    private fun toView(instance: ModuleInstance): ModuleView {
        val resolved = resolvedModules.firstOrNull { it.instance === instance }
        val bounds = resolved?.bounds
        val savedBounds = boundsFor(instance, instance.gridOffset)
        return ModuleView(
            instanceId = instance.instanceId,
            instanceNumber = instance.instanceNumber,
            type = instance.type,
            gridOffset = instance.gridOffset,
            size = instance.size,
            anchor = instance.anchor,
            isVisible = !instance.hidden,
            isOffscreen = !LayoutGeometry.isFullyInViewport(bounds ?: savedBounds, viewportWidth, viewportHeight),
            isTemporarilyCollapsed = !instance.hidden && instance.instanceId in committedResolution.collapsedInstanceIds,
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
}

internal fun ModuleInstance.toLayoutParticipant(): LayoutParticipant = LayoutParticipant(
    instanceId = instanceId,
    gridOffset = gridOffset,
    size = size,
    anchor = anchor,
    hidden = hidden,
)

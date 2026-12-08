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
internal class LayoutResolutionCache(private val measurement: LayoutMeasurementPolicy = LayoutMeasurementPolicy.NONE) {
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var resolvedModules: List<ResolvedModule> = emptyList()
    private var displayNumbers: Map<String, Int> = emptyMap()
    private var calculationCount = 0L
    private var totalNanos: Long? = null
    private var lastNanos: Long? = null

    var committedResolution: GeometryResolution = GeometryResolution.empty()
        private set

    val metrics: LayoutMetrics
        get() = LayoutMetrics(calculationCount, totalNanos, lastNanos)

    fun recalculate(
        viewportWidth: Int,
        viewportHeight: Int,
        instances: List<ModuleInstance>,
        dragPreview: DragPreview?,
        protectedRegions: List<UiRect> = emptyList(),
    ) {
        val clock = measurement.clock()
        val startedAt = clock?.invoke()
        this.viewportWidth = viewportWidth
        this.viewportHeight = viewportHeight
        // Display numbers describe the current management list (hidden instances included),
        // not the immutable IDs or the persisted allocation history.
        displayNumbers = instances.mapIndexed { index, instance -> instance.instanceId to index + 1 }.toMap()
        committedResolution = LayoutGeometry.resolve(
            viewportWidth,
            viewportHeight,
            instances.map { it.toLayoutParticipant() },
            protectedRegions,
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
        lastNanos = if (clock != null && startedAt != null) (clock() - startedAt).coerceAtLeast(0) else null
        lastNanos?.let { totalNanos = (totalNanos ?: 0L) + it }
        calculationCount += 1
    }

    fun moduleViews(instances: List<ModuleInstance>): List<ModuleView> =
        instances.mapIndexed { index, instance -> toView(instance, index + 1) }

    fun viewFor(instance: ModuleInstance): ModuleView = toView(instance, displayNumbers.getValue(instance.instanceId))

    fun visibleModuleViews(): List<ModuleView> = resolvedModules.map { toView(it.instance, displayNumbers.getValue(it.instance.instanceId)) }

    fun editGridReference(preferredInstanceId: String?, lastEditedInstanceId: String?): ResolvedModule? =
        resolvedModules.firstOrNull { it.isDragging }
            ?: resolvedModules.firstOrNull { it.instance.instanceId == preferredInstanceId }
            ?: resolvedModules.firstOrNull { it.instance.instanceId == lastEditedInstanceId }
            ?: resolvedModules.firstOrNull()

    fun hit(screenX: Double, screenY: Double): ResolvedModule? =
        resolvedModules.asReversed().firstOrNull { it.bounds.contains(screenX, screenY) }

    fun resolvedBoundsFor(instance: ModuleInstance): UiRect? =
        resolvedModules.firstOrNull { it.instance === instance }?.bounds

    fun boundsFor(instance: ModuleInstance, gridOffset: GridOffset): UiRect = LayoutGeometry.bounds(
        viewportWidth,
        viewportHeight,
        gridOffset,
        instance.size.withTitle(instance.titleDisplay),
        instance.anchor,
    )

    private fun toView(instance: ModuleInstance, displayNumber: Int): ModuleView {
        val resolved = resolvedModules.firstOrNull { it.instance === instance }
        val bounds = resolved?.bounds
        val savedBounds = boundsFor(instance, instance.gridOffset)
        return ModuleView(
            instanceId = instance.instanceId,
            instanceNumber = displayNumber,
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
            variantId = instance.variantId,
            committedBounds = if (resolved != null) savedBounds else null,
            settings = instance.settings,
            settingsRevision = instance.settingsRevision,
            titleDisplay = instance.titleDisplay,
        )
    }
}

internal fun ModuleInstance.toLayoutParticipant(): LayoutParticipant = LayoutParticipant(
    instanceId = instanceId,
    gridOffset = gridOffset,
    size = size,
    anchor = anchor,
    hidden = hidden,
    titleDisplay = titleDisplay,
)

package com.nullsora.latticeui.layout

internal data class DragPreview(
    val instance: ModuleInstance,
    val gridOffset: GridOffset,
    val isValid: Boolean,
)

internal data class ResolvedModule(
    val instance: ModuleInstance,
    val bounds: UiRect,
    val committedBounds: UiRect,
    val isDragging: Boolean,
    val isDragPreviewValid: Boolean,
    val dragPreviewOffset: GridOffset?,
)

/** Caches one committed geometry resolution and projects it into host-facing module views. */
internal class LayoutResolutionCache(private val measurement: LayoutMeasurementPolicy = LayoutMeasurementPolicy.NONE) {
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var resolvedModules: List<ResolvedModule> = emptyList()
    private var instancesById: Map<String, ModuleInstance> = emptyMap()
    private var resolvedById: Map<String, ResolvedModule> = emptyMap()
    private var minimized: List<ModuleInstance> = emptyList()
    private var taskbar: List<ModuleInstance> = emptyList()
    private val views = mutableMapOf<String, ModuleView>()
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
        windows: Map<String, WindowOrder>,
    ) {
        val clock = measurement.clock()
        val startedAt = clock?.invoke()
        this.viewportWidth = viewportWidth
        this.viewportHeight = viewportHeight
        instancesById = instances.associateBy(ModuleInstance::instanceId)
        minimized = instances.filter { it.isMinimized }.sortedBy { it.minimizedOrder }
        committedResolution = LayoutGeometry.resolve(
            viewportWidth,
            viewportHeight,
            instances.map { it.toLayoutParticipant() },
        )
        resolvedModules = committedResolution.accepted.mapNotNull { placement ->
            val instance = instancesById[placement.instanceId] ?: return@mapNotNull null
            val preview = dragPreview?.takeIf { it.instance === instance }
            ResolvedModule(
                instance = instance,
                bounds = preview?.let { boundsFor(instance, it.gridOffset) } ?: placement.bounds,
                committedBounds = placement.bounds,
                isDragging = preview != null,
                isDragPreviewValid = preview?.isValid ?: true,
                dragPreviewOffset = preview?.gridOffset,
            )
        }
        resolvedById = resolvedModules.associateBy { it.instance.instanceId }
        // Rebuild together, including on previews and rollbacks that do not advance layoutRevision.
        // Numbers follow the management list (minimized instances included), not allocation history.
        views.clear()
        instances.forEachIndexed { index, instance ->
            views[instance.instanceId] = toView(instance, index + 1)
        }
        reorder(windows)
        lastNanos = if (clock != null && startedAt != null) (clock() - startedAt).coerceAtLeast(0) else null
        lastNanos?.let { totalNanos = (totalNanos ?: 0L) + it }
        calculationCount += 1
    }

    fun instanceById(id: String): ModuleInstance? = instancesById[id]

    /** Reorder only the projections; geometry, management numbers and visibility lifetimes stay put. */
    fun reorder(windows: Map<String, WindowOrder>) {
        resolvedModules = resolvedById.values.sortedWith(compareBy(
            { windows.getValue(it.instance.instanceId).alwaysOnTop },
            { windows.getValue(it.instance.instanceId).stack },
        ))
        taskbar = instancesById.values.filter { it.isMinimized || isExpanded(it.instanceId) }
            .sortedBy { windows.getValue(it.instanceId).taskbar }
        for ((id, view) in views) {
            val pinned = windows.getValue(id).alwaysOnTop
            if (pinned != view.alwaysOnTop) views[id] = view.copy(alwaysOnTop = pinned)
        }
    }

    fun taskbarModuleViews(): List<ModuleView> = taskbar.map(::viewFor)

    fun frontWindowId(): String? = resolvedModules.lastOrNull()?.instance?.instanceId

    fun moduleViews(): List<ModuleView> = instancesById.values.map(::viewFor)

    fun viewFor(instance: ModuleInstance): ModuleView {
        val view = views.getValue(instance.instanceId)
        // Settings ports publish without a geometry pass.
        if (view.settingsRevision == instance.settingsRevision && view.settings === instance.settings) return view
        return view.copy(settings = instance.settings, settingsRevision = instance.settingsRevision)
            .also { views[instance.instanceId] = it }
    }

    fun visibleModuleViews(): List<ModuleView> = resolvedModules.map { viewFor(it.instance) }

    fun minimizedModuleViews(): List<ModuleView> = minimized.map(::viewFor)

    fun visibleModuleView(id: String): ModuleView? = resolvedById[id]?.let { viewFor(it.instance) }

    fun isExpanded(id: String): Boolean = id in resolvedById

    fun editGridReference(preferredInstanceId: String?, lastEditedInstanceId: String?): ResolvedModule? =
        resolvedModules.firstOrNull { it.isDragging }
            ?: preferredInstanceId?.let(resolvedById::get)
            ?: lastEditedInstanceId?.let(resolvedById::get)
            ?: resolvedModules.firstOrNull()

    fun hit(screenX: Double, screenY: Double): ResolvedModule? =
        resolvedModules.asReversed().firstOrNull { it.bounds.contains(screenX, screenY) }

    fun boundsFor(instance: ModuleInstance, gridOffset: GridOffset): UiRect = LayoutGeometry.bounds(
        viewportWidth,
        viewportHeight,
        gridOffset,
        instance.size.withTitle(instance.titleDisplay),
        instance.anchor,
    )

    private fun toView(instance: ModuleInstance, displayNumber: Int): ModuleView {
        val resolved = resolvedById[instance.instanceId]
        val bounds = resolved?.bounds
        val savedBounds = boundsFor(instance, instance.gridOffset)
        return ModuleView(
            instanceId = instance.instanceId,
            instanceNumber = displayNumber,
            type = instance.type,
            gridOffset = instance.gridOffset,
            size = instance.size,
            anchor = instance.anchor,
            isVisible = !instance.isMinimized,
            isOffscreen = !LayoutGeometry.isFullyInViewport(bounds ?: savedBounds, viewportWidth, viewportHeight),
            isTemporarilyCollapsed = instance.instanceId in committedResolution.collapsedInstanceIds,
            displayBounds = bounds,
            isDragging = resolved?.isDragging ?: false,
            isDragPreviewValid = resolved?.isDragPreviewValid ?: true,
            dragPreviewOffset = resolved?.dragPreviewOffset,
            variantId = instance.variantId,
            committedBounds = resolved?.committedBounds,
            settings = instance.settings,
            settingsRevision = instance.settingsRevision,
            titleDisplay = instance.titleDisplay,
            minimizedOrder = instance.minimizedOrder,
        )
    }
}

internal fun ModuleInstance.toLayoutParticipant(): LayoutParticipant = LayoutParticipant(
    instanceId = instanceId,
    gridOffset = gridOffset,
    size = size,
    anchor = anchor,
    minimized = isMinimized,
    titleDisplay = titleDisplay,
)

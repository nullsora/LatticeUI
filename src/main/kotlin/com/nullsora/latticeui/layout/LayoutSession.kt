package com.nullsora.latticeui.layout
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.sizeForSwitch
import com.nullsora.latticeui.shared.catalog.supports

import com.nullsora.latticeui.api.ModuleRegistries
import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.LayoutKind

internal const val SHULKER_POSITION_HISTORY_CAPACITY = 16

/** A location preference only; neither this nor a preflight grants inventory access. */
data class CarriedContainerPosition(val anchor: LayoutAnchor, val gridOffset: GridOffset)

/** Presentation only: no session owner, inventory contents, or inventory authorization. */
data class CarriedContainerPresentation(
    val type: ModuleType,
    val position: CarriedContainerPosition,
    val variantId: String,
)

/** Original direct slot mapping; never an authorization or an item identity. */
data class CarriedContainerSourcePresentation(
    val sourceInventoryIndex: Int,
    val presentation: CarriedContainerPresentation,
)

class CarriedContainerPlacement internal constructor(
    val position: CarriedContainerPosition,
    val variantId: String,
    internal val session: LayoutSession,
    val type: ModuleType = ModuleType.CARRIED_SHULKER,
)

/**
 * Owns module instances, editing transactions and resolved display state. Geometry
 * is calculated by [LayoutGeometry] so the session can retain one cached committed resolution.
 */
class LayoutSession(
    private val kind: LayoutKind = LayoutKind.BACKPACK,
    availableTypes: List<ModuleType> = ModuleRegistries.snapshot().types,
    private val measurement: LayoutMeasurementPolicy = LayoutMeasurementPolicy.NONE,
    private val defaults: ModuleDefaults = ModuleDefaults.AUTHOR,
) {
    constructor(kind: LayoutKind = LayoutKind.BACKPACK, registry: ModuleRegistry) : this(kind, registry.types)
    private var availableTypes = availableTypes.toList()
    private data class EditPreview(val instance: ModuleInstance, var previewOffset: GridOffset,
        var lastValidOffset: GridOffset, var isPreviewValid: Boolean)

    private val moduleInstances = mutableListOf<ModuleInstance>()
    private val savedOrder = mutableListOf<String>()
    private val dormantModules = mutableMapOf<String, SavedModule>()
    private val hasModuleCapacity: Boolean get() = moduleInstances.size + dormantModules.size < MAX_LAYOUT_MODULES
    private val shulkerPositionHistory = mutableListOf<CarriedContainerPosition>() // newest first
    val shulkerPositions: List<CarriedContainerPosition> get() = shulkerPositionHistory.toList()
    private val enderPositionHistory = mutableListOf<CarriedContainerPosition>() // at most the last location
    val enderPosition: CarriedContainerPosition? get() = enderPositionHistory.singleOrNull()
    private fun positionPool(type: ModuleType) = if (type == ModuleType.CARRIED_ENDER) enderPositionHistory else shulkerPositionHistory
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var protectedRegions: List<UiRect> = emptyList()
    private var nextInstanceNumber = 1
    internal var layoutRevision = 0L
        private set
    internal var restoreResetRevision = 0L
        private set
    private var carriedGeometryVersion = 0L
    internal var carriedDisplayAllowed: ((String, String?, ModuleSize) -> Boolean)? = null

    internal val nextSavedInstanceNumber: Int
        get() = nextInstanceNumber
    private var editPreview: EditPreview? = null
    internal var editLease: LayoutEditLease? = null
    /** Installed only by an opt-in client recording; observes outcomes without changing layout policy. */
    internal var editDiagnostic: ((Boolean) -> Unit)? = null
    private var lastEditedInstanceId: String? = null
    private val layoutCache = LayoutResolutionCache(measurement)
    private var expandedInstances: Set<ModuleInstance> = emptySet()
    private var placementEvaluationCount = 0L
    private var placementEvaluationNanos: Long? = null

    var mode: LayoutMode = LayoutMode.USE
        private set

    internal var isClosed: Boolean = false
        private set

    init {
        installDefaultModules()
    }

    /** Definitions available in this layout context. */
    val moduleTypes: List<ModuleType>
        get() = availableTypes.filter { kind in it.allowedKinds && it != ModuleType.INVENTORY_CONTROLS && !it.isCarried }

    /** All instances, including hidden and temporarily collapsed ones, for module management. */
    val moduleViews: List<ModuleView>
        get() = layoutCache.moduleViews(moduleInstances)

    /** Expanded instances in their stable rendering order. */
    val visibleModuleViews: List<ModuleView>
        get() = layoutCache.visibleModuleViews()

    /** Shared hosts draw collapsed controls here without moving the saved instance. */
    internal fun sharedFallbackControlBounds(): UiRect? {
        if (kind != LayoutKind.SHARED_OVERLAY) return null
        val control = moduleInstances.firstOrNull(::isRequiredControl) ?: return null
        if (layoutCache.committedResolution.isAccepted(control.instanceId)) return null
        return UiRect(0.0, 0.0, control.size.width.toDouble(), control.size.height.toDouble())
    }

    /** Local preservation identities only; dormant records have no geometry, content or access. */
    val dormantModuleTypeIds: Map<String, String>
        get() = dormantModules.mapValues { it.value.typeId }

    /** Incremental directory changes never rebuild unrelated instances or authorized activities. */
    internal fun refreshAvailableTypes(types: List<ModuleType>, validate: (SavedModule) -> SavedModule?): Boolean {
        if (isClosed || availableTypes == types) return false
        val previous = savedModules().associateBy { it.instanceId }
        availableTypes = types.toList()
        val removed = moduleInstances.filter { !it.type.isCarried && it.type !in availableTypes }
        removed.forEach { instance -> previous[instance.instanceId]?.let { dormantModules[instance.instanceId] = it } }
        moduleInstances.removeAll(removed.toSet())
        savedOrder.forEach { id ->
            val record = dormantModules[id] ?: return@forEach
            val type = availableTypes.firstOrNull { it.stableId == record.typeId && kind in it.allowedKinds && !it.isCarried }
                ?: return@forEach
            if (type.singleton && moduleInstances.any { it.type == type }) return@forEach
            val checked = validate(record) ?: return@forEach
            if (!type.supports(checked.variantId, checked.size)) return@forEach
            val usedNumbers = moduleInstances.map { it.instanceNumber }.toSet()
            val suffix = id.substringAfterLast('-').toIntOrNull()?.takeIf { it > 0 && it !in usedNumbers }
            val number = suffix ?: generateSequence(1) { it + 1 }.first { it !in usedNumbers }
            val instance = createModuleInstance(type, id, number, checked.offset).apply {
                anchor = checked.anchor
                size = checked.size
                variantId = checked.variantId
                hidden = checked.hidden
                settings = checked.settings ?: type.definition.settings.defaults
            }
            moduleInstances += instance
            dormantModules.remove(id)
        }
        moduleInstances.sortBy { savedOrder.indexOf(it.instanceId) }
        clearInput()
        recalculateLayout()
        return true
    }

    /** Describes the edit grid for the dragged, selected, last edited, or first expanded module. */
    fun editGridGuide(preferredInstanceId: String? = null): EditGridGuide {
        val reference = layoutCache.editGridReference(preferredInstanceId, lastEditedInstanceId)
        val anchor = reference?.instance?.anchor ?: LayoutAnchor.CENTER
        val anchorX = viewportWidth * anchor.horizontalFactor
        val anchorY = viewportHeight * anchor.verticalFactor
        if (reference == null) {
            return EditGridGuide(anchorX, anchorY, anchorX, anchorY)
        }
        // Reuse the resolved (or drag-preview) bounds; subtract the matching integer grid offset.
        val offset = reference.dragPreviewOffset ?: reference.instance.gridOffset
        return EditGridGuide(
            reference.bounds.left - offset.x * GRID_SIZE,
            reference.bounds.top - offset.y * GRID_SIZE,
            anchorX,
            anchorY,
        )
    }

    val hasInputCapture: Boolean
        get() = editPreview != null

    /** True while a captured or deliberately consumed module press still owns mouse input. */
    val hasInputConsumption: Boolean
        get() = editPreview != null || editLease?.pending == true

    val layoutMetrics: LayoutMetrics
        get() = layoutCache.metrics.copy(
            placementEvaluationCount = placementEvaluationCount,
            placementEvaluationNanos = placementEvaluationNanos,
        )

    fun resize(width: Int, height: Int) {
        require(width >= 0) { "width must not be negative" }
        require(height >= 0) { "height must not be negative" }

        val hadDragPreview = clearInput()
        if (viewportWidth == width && viewportHeight == height && !hadDragPreview) {
            return
        }

        viewportWidth = width
        viewportHeight = height
        ensureControlOnScreen()
        recalculateLayout()
    }

    fun setMode(mode: LayoutMode) {
        val hadDragPreview = clearInput()
        if (this.mode != mode) carriedGeometryVersion++
        this.mode = mode
        recalculateWhenPreviewCleared(hadDragPreview)
    }

    /** Runtime native-GUI rectangles only; gaps remain usable and saved offsets never change. */
    fun setProtectedRegions(regions: List<UiRect>) {
        require(regions.all { it.left.isFinite() && it.top.isFinite() && it.width > 0.0 &&
            it.height > 0.0 && it.right.isFinite() && it.bottom.isFinite() }) {
            "Protected regions must be finite positive rectangles"
        }
        val copy = regions.toList()
        if (protectedRegions == copy) return
        clearInput()
        protectedRegions = copy
        recalculateLayout()
    }

    fun setProtectedBounds(bounds: UiRect?) = setProtectedRegions(listOfNotNull(bounds))

    fun toggleMode() {
        setMode(if (mode == LayoutMode.USE) LayoutMode.EDIT else LayoutMode.USE)
    }

    /** Call in USE before requesting server access. No module, inventory, or authorization is created. */
    fun planCarriedContainerOpen(showTitle: Boolean? = null, type: ModuleType = ModuleType.CARRIED_SHULKER): CarriedContainerPlacement? {
        if (mode != LayoutMode.USE || !hasModuleCapacity || !permitsCarried(type) || !type.isCarried || type !in availableTypes ||
            type.singleton && moduleInstances.any { it.type == type }) return null
        val variant = if (showTitle != null) type.variants[if (showTitle) 0 else 1]
            else type.variants.single { it.stableId == defaults.forModule(type, kind).variantId }
        val preview = creationPreview(type).apply {
            size = variant.size
            variantId = variant.stableId
        }
        // An occupied preference is stale; a merely offscreen one can work again at another GUI scale.
        val blockers = layoutCache.committedResolution.accepted
        val positionHistory = positionPool(type)
        val iterator = positionHistory.iterator()
        while (iterator.hasNext()) {
            val position = iterator.next()
            val candidate = preview.toLayoutParticipant().copy(anchor = position.anchor, gridOffset = position.gridOffset)
            val bounds = LayoutGeometry.bounds(viewportWidth, viewportHeight, position.gridOffset, variant.size, position.anchor)
            if (LayoutGeometry.isFullyInViewport(bounds, viewportWidth, viewportHeight)) {
                if (blockers.any { it.bounds.intersects(bounds) }) {
                    iterator.remove()
                    layoutRevision++
                } else if (evaluatePlacement { isStablePlacement(preview, candidate, isNew = true) }) {
                    return CarriedContainerPlacement(position, variant.stableId, this, type)
                }
            }
        }
        val offset = evaluatePlacement { findInitialPlacement(preview) }
            ?: return null
        return CarriedContainerPlacement(CarriedContainerPosition(preview.anchor, offset), variant.stableId, this, type)
    }

    /** Snapshot only an expanded activity's committed presentation, not its edit preview. */
    fun captureCarriedContainerPresentation(instanceId: String): CarriedContainerPresentation? {
        val instance = instanceById(instanceId)?.takeIf {
            it.type.isCarried && layoutCache.committedResolution.isAccepted(it.instanceId)
        } ?: return null
        return CarriedContainerPresentation(instance.type,
            CarriedContainerPosition(instance.anchor, instance.gridOffset), instance.variantId ?: return null)
    }

    internal fun isCarriedExpanded(instanceId: String): Boolean =
        instanceById(instanceId)?.type?.isCarried == true && layoutCache.committedResolution.isAccepted(instanceId)

    internal fun carriedTitledBounds(instanceId: String): UiRect? {
        val instance = instanceById(instanceId)?.takeIf { it.type.isCarried } ?: return null
        val titled = instance.type.variants.firstOrNull { it.stableId == "titled" } ?: return null
        return LayoutGeometry.bounds(viewportWidth, viewportHeight, instance.gridOffset, titled.size, instance.anchor)
    }

    /**
     * Validate possible independent next-screen slots without reserving space or creating modules.
     * Ignore this screen's carried groups, which won't exist when restoration starts.
     */
    internal fun independentCarriedPresentations(
        candidates: List<CarriedContainerSourcePresentation>,
    ): List<CarriedContainerSourcePresentation> {
        val base = moduleInstances.filterNot { it.type.isCarried }.map { it.toLayoutParticipant() }
        val expanded = LayoutGeometry.resolve(viewportWidth, viewportHeight, base, protectedRegions)
        val blockers = expanded.accepted.mapTo(mutableListOf()) { it.bounds }
        if (kind == LayoutKind.SHARED_OVERLAY) base.firstOrNull { participant ->
            !expanded.isAccepted(participant.instanceId) &&
                instanceById(participant.instanceId)?.let(::isRequiredControl) == true
        }?.let { blockers += UiRect(0.0, 0.0, it.size.width.toDouble(), it.size.height.toDouble()) }
        val sources = mutableSetOf<Int>()
        val singletons = mutableSetOf<ModuleType>()
        val capacity = MAX_LAYOUT_MODULES - base.size - dormantModules.size
        return buildList {
            for (candidate in candidates) {
                if (size >= capacity) break
                val presentation = candidate.presentation
                val type = presentation.type
                if (!type.isCarried || type !in availableTypes || !permitsCarried(type) ||
                    candidate.sourceInventoryIndex in sources || type in singletons) continue
                val variant = type.variants.firstOrNull { it.stableId == presentation.variantId } ?: continue
                val (anchor, offset) = presentation.position
                val bounds = LayoutGeometry.bounds(viewportWidth, viewportHeight, offset, variant.size, anchor)
                if (!LayoutGeometry.isFullyInViewport(bounds, viewportWidth, viewportHeight) ||
                    protectedRegions.any(bounds::intersects) || blockers.any(bounds::intersects)) continue
                add(candidate)
                sources += candidate.sourceInventoryIndex
                if (type.singleton) singletons += type
                blockers += bounds
            }
        }
    }

    /** An opaque edit of committed carried-module geometry, separate from tab membership. */
    internal class CarriedLayoutEdit internal constructor(
        internal val session: LayoutSession,
        internal val version: Long,
        internal val instance: ModuleInstance,
        internal val state: LayoutParticipant,
        internal val variantId: String,
        internal val remove: ModuleInstance?,
        internal val create: Boolean,
        val bounds: UiRect,
    ) {
        val changesGeometry: Boolean
            get() = create || remove != null || state != instance.toLayoutParticipant() || variantId != instance.variantId
    }

    internal fun previewCarriedPlacement(
        sourceId: String, left: Double?, top: Double?, split: Boolean,
    ): CarriedLayoutEdit? {
        if (mode != LayoutMode.EDIT || isClosed || split && !hasModuleCapacity) return null
        val source = instanceById(sourceId)?.takeIf { isCarriedExpanded(sourceId) } ?: return null
        val variantId = source.variantId ?: return null
        val instance = if (split) creationPreview(source.type) else source
        val state = source.toLayoutParticipant().copy(instanceId = instance.instanceId)
        val offset = if (left == null && top == null && split) {
            val committed = layoutCache.committedResolution.accepted.map { it.bounds }
            val blockers = committed + protectedRegions + listOfNotNull(sharedFallbackControlBounds())
            evaluatePlacement {
                LayoutGeometry.candidateOffsets(viewportWidth, viewportHeight)
                    .map { GridOffset(state.gridOffset.x + it.x, state.gridOffset.y + it.y) }.firstOrNull { candidate ->
                    val bounds = LayoutGeometry.bounds(viewportWidth, viewportHeight, candidate, state.size, state.anchor)
                    LayoutGeometry.isFullyInViewport(bounds, viewportWidth, viewportHeight) &&
                        blockers.none(bounds::intersects)
                }
            } ?: return null
        } else {
            if (left == null || top == null || !left.isFinite() || !top.isFinite()) return null
            LayoutGeometry.gridOffsetForTopLeft(viewportWidth, viewportHeight, left, top, state.size, state.anchor)
        }
        return previewCarriedLayoutEdit(instance, state.copy(gridOffset = offset), variantId, null, split)
    }

    internal fun previewCarriedInsertion(
        sourceId: String, targetId: String, variantId: String, removeSource: Boolean,
    ): CarriedLayoutEdit? {
        if (mode != LayoutMode.EDIT || isClosed || !isCarriedExpanded(sourceId) || !isCarriedExpanded(targetId)) return null
        val target = instanceById(targetId) ?: return null
        val variant = target.type.variants.firstOrNull { it.stableId == variantId } ?: return null
        val removed = if (removeSource) instanceById(sourceId) else null
        return previewCarriedLayoutEdit(target, target.toLayoutParticipant().copy(size = variant.size), variantId, removed, false)
    }

    private fun previewCarriedLayoutEdit(
        instance: ModuleInstance, proposed: LayoutParticipant, variantId: String, remove: ModuleInstance?, create: Boolean,
    ): CarriedLayoutEdit? {
        val bounds = LayoutGeometry.bounds(viewportWidth, viewportHeight, proposed.gridOffset, proposed.size, proposed.anchor)
        if (sharedFallbackControlBounds()?.intersects(bounds) == true) return null
        val valid = evaluatePlacement {
            val committed = layoutCache.committedResolution
            val blockers = committed.accepted.filter { it.instanceId != proposed.instanceId && it.instanceId != remove?.instanceId }
            if (!LayoutGeometry.isPlacementValid(viewportWidth, viewportHeight, proposed, blockers, protectedRegions))
                return@evaluatePlacement false
            val candidates = moduleInstances.filter { it !== remove }.map {
                if (it === instance) proposed else it.toLayoutParticipant()
            } + if (create) listOf(proposed) else emptyList()
            val resolved = LayoutGeometry.resolve(viewportWidth, viewportHeight, candidates, protectedRegions)
            LayoutGeometry.preservesAccepted(committed, resolved, remove?.instanceId) && resolved.isAccepted(proposed.instanceId)
        }
        return if (valid) CarriedLayoutEdit(this, carriedGeometryVersion, instance, proposed, variantId, remove, create, bounds)
        else null
    }

    /** Apply only within commitEdit so caller membership and layout can both roll back. */
    internal fun applyCarriedLayoutEdit(edit: CarriedLayoutEdit): String? {
        if (mode != LayoutMode.EDIT || isClosed || edit.session !== this || edit.version != carriedGeometryVersion) return null
        if (!edit.changesGeometry) return edit.instance.instanceId
        if (edit.create && !hasModuleCapacity) return null
        clearInput()
        edit.remove?.let {
            moduleInstances.remove(it)
            savedOrder.remove(it.instanceId)
        }
        val state = edit.state
        val target = if (edit.create) createInstance(edit.instance.type, state.gridOffset).also { moduleInstances += it }
            else edit.instance
        target.gridOffset = state.gridOffset
        target.anchor = state.anchor
        target.size = state.size
        target.variantId = edit.variantId
        target.hidden = false
        lastEditedInstanceId = target.instanceId
        layoutRevision++
        recalculateLayout()
        return target.instanceId
    }

    internal fun isCurrent(edit: CarriedLayoutEdit): Boolean =
        mode == LayoutMode.EDIT && !isClosed && edit.session === this && edit.version == carriedGeometryVersion

    /** Exact placement only, independent of the position pool. Activation revalidates after the reply. */
    fun planCarriedContainerRestore(presentation: CarriedContainerPresentation): CarriedContainerPlacement? {
        return planExactCarriedContainer(presentation)
    }

    private fun planExactCarriedContainer(presentation: CarriedContainerPresentation): CarriedContainerPlacement? {
        val type = presentation.type
        if (mode != LayoutMode.USE || !hasModuleCapacity || !permitsCarried(type) || !type.isCarried || type !in availableTypes ||
            type.singleton && moduleInstances.any { it.type == type }) return null
        val variant = type.variants.firstOrNull { it.stableId == presentation.variantId } ?: return null
        val preview = creationPreview(type)
        val candidate = preview.toLayoutParticipant().copy(anchor = presentation.position.anchor,
            gridOffset = presentation.position.gridOffset, size = variant.size)
        if (!evaluatePlacement { isStablePlacement(preview, candidate, isNew = true) }) return null
        return CarriedContainerPlacement(presentation.position, presentation.variantId, this, type)
    }

    /** Invoke only on a matching server success. A stale/invalid placement fails closed: end the server access. */
    fun activateCarriedContainer(placement: CarriedContainerPlacement): ModuleView? {
        val type = placement.type
        if (placement.session !== this || mode != LayoutMode.USE || !hasModuleCapacity || !permitsCarried(type) ||
            !type.isCarried || type !in availableTypes || type.singleton && moduleInstances.any { it.type == type }) return null
        val variant = type.variants.firstOrNull { it.stableId == placement.variantId } ?: return null
        val preview = creationPreview(type)
        val participant = preview.toLayoutParticipant().copy(
            anchor = placement.position.anchor, gridOffset = placement.position.gridOffset, size = variant.size)
        if (!evaluatePlacement { isStablePlacement(preview, participant, isNew = true) }) return null
        clearInput()
        positionPool(type).remove(placement.position)
        val instance = createInstance(type, placement.position.gridOffset)
        instance.anchor = placement.position.anchor
        instance.size = variant.size
        instance.variantId = variant.stableId
        moduleInstances += instance
        layoutRevision++
        recalculateLayout()
        return layoutCache.viewFor(instance)
    }

    private fun permitsCarried(type: ModuleType): Boolean = kind in type.allowedKinds

    /** Normal close/invalidity/collapse remembers a location; explicit removal does not. */
    fun endCarriedContainer(instanceId: String, rememberPosition: Boolean = true): Boolean {
        val instance = instanceById(instanceId)?.takeIf { it.type.isCarried } ?: return false
        clearInput()
        moduleInstances.remove(instance)
        savedOrder.remove(instanceId)
        if (rememberPosition) {
            val positionHistory = positionPool(instance.type)
            val position = CarriedContainerPosition(instance.anchor, instance.gridOffset)
            positionHistory.remove(position)
            positionHistory.add(0, position)
            val capacity = if (instance.type == ModuleType.CARRIED_ENDER) 1 else SHULKER_POSITION_HISTORY_CAPACITY
            while (positionHistory.size > capacity) positionHistory.removeAt(capacity)
        }
        layoutRevision++
        recalculateLayout()
        return true
    }

    /** Host must end corresponding server access before removing each collapsed activity. */
    val collapsedCarriedContainerIds: List<String>
        get() = moduleViews.filter { it.type.isCarried && it.isTemporarilyCollapsed }.map { it.instanceId }

    internal fun loadShulkerPositions(saved: List<CarriedContainerPosition>) {
        shulkerPositionHistory.clear()
        shulkerPositionHistory.addAll(saved.distinct().take(SHULKER_POSITION_HISTORY_CAPACITY))
    }

    internal fun loadEnderPosition(saved: CarriedContainerPosition?) {
        enderPositionHistory.clear()
        if (saved != null) enderPositionHistory.add(saved)
    }

    internal fun clearCarriedContainerPositionHistory() { shulkerPositionHistory.clear(); enderPositionHistory.clear() }

    /** Adds a new instance at the first stable grid location, if the type permits it. */
    fun addModule(type: ModuleType): ModuleView? {
        if (mode != LayoutMode.EDIT || !hasModuleCapacity || type !in moduleTypes) {
            return null
        }

        val hadDragPreview = clearInput()
        if (type.singleton && moduleInstances.any { it.type == type }) {
            recalculateWhenPreviewCleared(hadDragPreview)
            return null
        }

        val preview = creationPreview(type)
        val placement = evaluatePlacement {
            findInitialPlacement(preview)
        } ?: run {
            recalculateWhenPreviewCleared(hadDragPreview)
            return null
        }
        val instance = createInstance(type, placement)
        moduleInstances += instance
        layoutRevision++
        lastEditedInstanceId = instance.instanceId
        recalculateLayout()
        return layoutCache.viewFor(instance)
    }

    fun canAdd(type: ModuleType): Boolean {
        if (mode != LayoutMode.EDIT || !hasModuleCapacity || type !in moduleTypes || (type.singleton && moduleInstances.any { it.type == type })) {
            return false
        }

        val preview = creationPreview(type)
        return evaluatePlacement { findInitialPlacement(preview) } != null
    }

    /**
     * Synchronous edit boundary for resize, variant, anchor and drag-release operations. The host
     * chooses an atomic persistence callback: true means saved (or verified already saved), false
     * or an exception means the destination was not replaced. Raw edit APIs remain disk-free.
     */
    internal fun commitEdit(persist: () -> Boolean, edit: () -> Boolean): Boolean {
        if (mode != LayoutMode.EDIT) return false
        val checkpoint = checkpoint()
        val values = moduleInstances.map(::ModuleEditState)
        try {
            if (edit() && persist()) return true
        } catch (_: Exception) {
            // Persistence adapters may throw; no failed edit may remain live.
        }
        values.forEach { it.restore() }
        restore(checkpoint)
        return false
    }

    /** Copy values, not instances: an active inventory host may still hold the original object. */
    private class ModuleEditState(private val instance: ModuleInstance) {
        private val offset = instance.gridOffset
        private val size = instance.size
        private val variant = instance.variantId
        private val anchor = instance.anchor
        private val hidden = instance.hidden

        fun restore() {
            instance.gridOffset = offset
            instance.size = size
            instance.variantId = variant
            instance.anchor = anchor
            instance.hidden = hidden
        }
    }

    fun resizeModule(instanceId: String, width: Int, height: Int): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        val hadDragPreview = clearInput()
        val instance = instanceById(instanceId) ?: return failedMutation(hadDragPreview)
        val size = ModuleSize(width, height)
        val proposed = instance.toLayoutParticipant().copy(size = size)
        if (instance.size == size || !instance.type.supports(instance.variantId, size) ||
            instance.type.isCarried && carriedDisplayAllowed?.invoke(instanceId, instance.variantId, size) == false ||
            (!instance.hidden && !evaluatePlacement { canResize(instance, proposed) })
        ) {
            return failedMutation(hadDragPreview)
        }

        instance.size = size
        layoutRevision++
        lastEditedInstanceId = instanceId
        recalculateLayout()
        return true
    }

    /** Switches a named arrangement in place; a conflicting footprint leaves the layout unchanged. */
    fun setVariant(instanceId: String, variantId: String): Boolean {
        if (mode != LayoutMode.EDIT) return false
        val hadDragPreview = clearInput()
        val instance = instanceById(instanceId) ?: return failedMutation(hadDragPreview)
        val variant = instance.type.variants.firstOrNull { it.stableId == variantId }
            ?: return failedMutation(hadDragPreview)
        if (instance.variantId == variantId) return failedMutation(hadDragPreview)
        val size = variant.sizeForSwitch(instance.size)
        if (instance.type.isCarried && carriedDisplayAllowed?.invoke(instanceId, variantId, size) == false)
            return failedMutation(hadDragPreview)
        val proposed = instance.toLayoutParticipant().copy(size = size)
        if (!instance.hidden && !evaluatePlacement { isStablePlacement(instance, proposed) }) {
            return failedMutation(hadDragPreview)
        }
        instance.size = size
        instance.variantId = variantId
        layoutRevision++
        lastEditedInstanceId = instanceId
        recalculateLayout()
        return true
    }

    fun setAnchor(instanceId: String, anchor: LayoutAnchor): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        val hadDragPreview = clearInput()
        val instance = instanceById(instanceId) ?: return failedMutation(hadDragPreview)
        if (instance.anchor == anchor) {
            return failedMutation(hadDragPreview)
        }

        val previousBounds = layoutCache.boundsFor(instance, instance.gridOffset)
        val proposed = instance.toLayoutParticipant().copy(
            gridOffset = LayoutGeometry.gridOffsetForTopLeft(
                viewportWidth,
                viewportHeight,
                previousBounds.left,
                previousBounds.top,
                instance.size,
                anchor,
            ),
            anchor = anchor,
        )
        if (intersectsProtectedBounds(proposed)) return failedMutation(hadDragPreview)
        if (!instance.hidden) {
            val accepted = evaluatePlacement {
                val resolution = LayoutGeometry.resolve(viewportWidth, viewportHeight, participantsWith(instance, proposed), protectedRegions)
                LayoutGeometry.preservesAccepted(layoutCache.committedResolution, resolution, instance.instanceId) &&
                    (!layoutCache.committedResolution.isAccepted(instance.instanceId) || resolution.isAccepted(instance.instanceId))
            }
            if (!accepted) {
                return failedMutation(hadDragPreview)
            }
        }

        instance.gridOffset = proposed.gridOffset
        instance.anchor = anchor
        layoutRevision++
        lastEditedInstanceId = instanceId
        recalculateLayout()
        return true
    }

    /** Hiding changes presentation only; the instance and its module-local state remain intact. */
    fun hideModule(instanceId: String): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        val hadDragPreview = clearInput()
        val instance = instanceById(instanceId) ?: return failedMutation(hadDragPreview)
        if (instance.hidden || isRequiredControl(instance) || instance.type.isCarried) {
            return failedMutation(hadDragPreview)
        }

        instance.hidden = true
        layoutRevision++
        recalculateLayout()
        return true
    }

    /** Restores a hidden instance at its saved location or the first stable replacement location. */
    fun restoreModule(instanceId: String): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        val hadDragPreview = clearInput()
        val instance = instanceById(instanceId) ?: return failedMutation(hadDragPreview)
        if (!instance.hidden) {
            return failedMutation(hadDragPreview)
        }

        val restoredState = instance.toLayoutParticipant().copy(hidden = false)
        val placement = evaluatePlacement { validOrAvailablePlacement(instance, restoredState) }
            ?: return failedMutation(hadDragPreview)
        instance.gridOffset = placement
        instance.hidden = false
        layoutRevision++
        lastEditedInstanceId = instanceId
        recalculateLayout()
        return true
    }

    /** Brings a hidden or temporarily collapsed instance to a stable on-screen grid location. */
    fun recoverModule(instanceId: String): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        val hadDragPreview = clearInput()
        val instance = instanceById(instanceId) ?: return failedMutation(hadDragPreview)
        val recoveredState = instance.toLayoutParticipant().copy(hidden = false)
        val placement = evaluatePlacement { validOrAvailablePlacement(instance, recoveredState) }
            ?: return failedMutation(hadDragPreview)
        val changed = instance.gridOffset != placement || instance.hidden
        instance.gridOffset = placement
        instance.hidden = false
        lastEditedInstanceId = instanceId
        if (changed) {
            layoutRevision++
            recalculateLayout()
        } else {
            recalculateWhenPreviewCleared(hadDragPreview)
        }
        return true
    }

    fun removeModule(instanceId: String): Boolean {
        if (mode != LayoutMode.EDIT) {
            return false
        }

        val hadDragPreview = clearInput()
        val instance = instanceById(instanceId) ?: return failedMutation(hadDragPreview)
        if (isRequiredControl(instance)) return failedMutation(hadDragPreview)
        if (instance.type.isCarried) return endCarriedContainer(instanceId, rememberPosition = false)
        moduleInstances.remove(instance)
        savedOrder.remove(instanceId)
        layoutRevision++
        recalculateLayout()
        return true
    }

    /** Replaces the current collection with context-appropriate defaults without changing mode. */
    fun resetToDefaultLayout(): Boolean {
        clearInput()
        installDefaultModules()
        clearCarriedContainerPositionHistory()
        restoreResetRevision++
        layoutRevision++
        lastEditedInstanceId = null
        ensureControlOnScreen()
        recalculateLayout()
        return true
    }

    internal fun editTargetAt(x: Double, y: Double): ResolvedModule? = hitModule(x, y)

    /** Geometry transaction only; the interaction owner interprets pointer/buttons. */
    internal fun beginEditPreview(instanceId: String): Boolean {
        if (isClosed || mode != LayoutMode.EDIT || editPreview != null) return false
        val instance = instanceById(instanceId) ?: return false
        editPreview = EditPreview(instance, instance.gridOffset, instance.gridOffset, true)
        lastEditedInstanceId = instanceId
        recalculateLayout()
        return true
    }

    internal fun moveEditPreview(left: Double, top: Double): Boolean {
        val preview = editPreview ?: return false
        if (updateDragPreview(preview, left, top)) recalculateLayout()
        return true
    }

    internal fun commitEditPreview(left: Double, top: Double): Boolean {
        val preview = editPreview ?: return false
        editDiagnostic?.invoke(true)
        updateDragPreview(preview, left, top)
        if (preview.instance.gridOffset != preview.lastValidOffset) layoutRevision++
        preview.instance.gridOffset = preview.lastValidOffset
        editPreview = null
        recalculateLayout()
        return true
    }

    /** Cancels module-local presses and any session-wide capture without changing saved layout. */
    fun cancelInput() {
        if (clearInput()) {
            recalculateLayout()
        }
    }

    fun close() {
        isClosed = true
        cancelInput()
        moduleInstances.filter { it.type.isCarried }.map { it.instanceId }
            .forEach { endCarriedContainer(it) }
    }

    /** Only committed layout fields cross the persistence boundary. Dormant types keep their original record. */
    internal fun savedModules(): List<SavedModule> {
        val active = moduleInstances.associateBy { it.instanceId }
        return savedOrder.mapNotNull { id ->
            dormantModules[id] ?: active[id]?.let { instance ->
                if (instance.type.isCarried) return@mapNotNull null
                SavedModule(
                    typeId = instance.type.stableId,
                    instanceId = id,
                    offset = instance.gridOffset,
                    anchor = instance.anchor,
                    size = instance.size,
                    hidden = instance.hidden,
                    variantId = instance.variantId,
                    settings = instance.settings,
                )
            }
        }
    }

    /** A transfer can stage new instances for save, then restore these exact instances on failure. */
    internal fun checkpoint(): TransferCheckpoint = TransferCheckpoint(
        moduleInstances.toList(), savedOrder.toList(), dormantModules.toMap(),
        nextInstanceNumber, layoutRevision, lastEditedInstanceId, shulkerPositionHistory.toList(), enderPosition,
        restoreResetRevision,
    )

    internal class TransferCheckpoint internal constructor(
        internal val instances: List<ModuleInstance>,
        internal val order: List<String>,
        internal val dormant: Map<String, SavedModule>,
        internal val nextNumber: Int,
        internal val revision: Long,
        internal val lastEdited: String?,
        internal val shulkerPositionHistory: List<CarriedContainerPosition>,
        internal val enderPosition: CarriedContainerPosition?,
        internal val restoreResetRevision: Long,
    )

    internal fun restore(checkpoint: TransferCheckpoint) {
        clearInput()
        moduleInstances.clear()
        moduleInstances.addAll(checkpoint.instances)
        savedOrder.clear()
        savedOrder.addAll(checkpoint.order)
        dormantModules.clear()
        dormantModules.putAll(checkpoint.dormant)
        nextInstanceNumber = checkpoint.nextNumber
        layoutRevision = checkpoint.revision
        restoreResetRevision = checkpoint.restoreResetRevision
        lastEditedInstanceId = checkpoint.lastEdited
        loadShulkerPositions(checkpoint.shulkerPositionHistory)
        loadEnderPosition(checkpoint.enderPosition)
        recalculateLayout()
    }

    internal fun markTransferred(previousRevision: Long) {
        layoutRevision = if (previousRevision == Long.MAX_VALUE) previousRevision else previousRevision + 1
    }

    /** Called only after the complete file has been parsed and validated. Never merges partial input. */
    internal fun loadSaved(modules: List<SavedModule>, savedNextNumber: Int? = null) {
        val carriedIds = ModuleType.entries.filter { it.isCarried }.map { it.stableId }.toSet()
        val needsControl = ModuleType.INVENTORY_CONTROLS in availableTypes && modules.none { it.typeId == ModuleType.INVENTORY_CONTROLS.stableId }
        require(modules.count { it.typeId !in carriedIds } + (if (needsControl) 1 else 0) <= MAX_LAYOUT_MODULES) { "Too many modules" }
        clearInput()
        // A layout transfer/local load cannot recreate an authorized container session.
        moduleInstances.clear()
        dormantModules.clear()
        savedOrder.clear()
        val reserved = modules.mapNotNull { record ->
            record.instanceId.substringAfterLast('-').toIntOrNull()?.takeIf { it > 0 }
        }.toSet()
        val usedNumbers = mutableSetOf<Int>()
        var fallback = 1
        nextInstanceNumber = maxOf(savedNextNumber ?: 1, (reserved.maxOrNull() ?: 0).let {
            if (it == Int.MAX_VALUE) Int.MAX_VALUE else it + 1
        })
        modules.forEach { record ->
            if (ModuleType.entries.any { it.isCarried && it.stableId == record.typeId }) return@forEach
            savedOrder += record.instanceId
            val type = availableTypes.firstOrNull { it.stableId == record.typeId && kind in it.allowedKinds }
            if (type == null || !type.supports(record.variantId, record.size)) {
                dormantModules[record.instanceId] = record
            } else {
                val suffix = record.instanceId.substringAfterLast('-').toIntOrNull()?.takeIf { it > 0 }
                val number = if (suffix != null && suffix !in usedNumbers) suffix else {
                    while (fallback in reserved || fallback in usedNumbers) fallback++
                    fallback++
                    fallback - 1
                }
                usedNumbers += number
                val instance = createModuleInstance(type, record.instanceId, number, record.offset)
                instance.anchor = record.anchor
                instance.size = record.size
                instance.variantId = record.variantId
                instance.hidden = record.hidden && !isRequiredControl(instance)
                instance.settings = record.settings ?: type.definition.settings.defaults
                moduleInstances += instance
            }
        }
        // A custom ID may need a fallback display number above every generated ID suffix.
        // Reserve that number too, so the next added module cannot share its label.
        nextInstanceNumber = maxOf(nextInstanceNumber, (usedNumbers.maxOrNull() ?: 0).let {
            if (it == Int.MAX_VALUE) Int.MAX_VALUE else it + 1
        })
        ensureControlPresent()
        ensureControlOnScreen()
        lastEditedInstanceId = null
        layoutRevision = 0
        recalculateLayout()
    }

    /** Lets a native host consume clicks over an expanded module without invoking local actions. */
    fun hasVisibleModuleAt(screenX: Double, screenY: Double): Boolean = hitModule(screenX, screenY) != null

    private fun clearInput(): Boolean {
        val hadDragPreview = editPreview != null
        if (hadDragPreview) editDiagnostic?.invoke(false)
        editPreview = null
        editLease?.retire()
        return hadDragPreview
    }

    private fun failedMutation(hadDragPreview: Boolean): Boolean {
        recalculateWhenPreviewCleared(hadDragPreview)
        return false
    }

    private fun recalculateWhenPreviewCleared(hadDragPreview: Boolean) {
        if (hadDragPreview) {
            recalculateLayout()
        }
    }

    private fun updateDragPreview(capture: EditPreview, left: Double, top: Double): Boolean {
        val targetOffset = LayoutGeometry.gridOffsetForTopLeft(
            viewportWidth,
            viewportHeight,
            left,
            top,
            capture.instance.size,
            capture.instance.anchor,
        )
        if (targetOffset == capture.previewOffset) {
            return false
        }
        val isPreviewValid = evaluatePlacement {
            isStablePlacement(capture.instance, capture.instance.toLayoutParticipant().copy(gridOffset = targetOffset))
        }

        capture.previewOffset = targetOffset
        capture.isPreviewValid = isPreviewValid
        if (isPreviewValid) {
            capture.lastValidOffset = targetOffset
        }
        return true
    }

    private fun validOrAvailablePlacement(
        instance: ModuleInstance,
        target: LayoutParticipant,
    ): GridOffset? =
        target.gridOffset.takeIf { isStablePlacement(instance, target) }
            ?: findAvailablePlacement(instance, target)

    private fun canResize(instance: ModuleInstance, proposed: LayoutParticipant): Boolean = when {
        layoutCache.committedResolution.isAccepted(instance.instanceId) -> isStablePlacement(instance, proposed)
        else -> {
            // A collapsed module may still be outside the viewport after this step. Only
            // already expanded modules need protection until it can fit again.
            val resolution = LayoutGeometry.resolve(viewportWidth, viewportHeight, participantsWith(instance, proposed), protectedRegions)
            !intersectsProtectedBounds(proposed) && LayoutGeometry.preservesAccepted(layoutCache.committedResolution, resolution)
        }
    }

    private fun intersectsProtectedBounds(participant: LayoutParticipant): Boolean {
        val bounds = LayoutGeometry.bounds(viewportWidth, viewportHeight, participant.gridOffset, participant.size, participant.anchor)
        return protectedRegions.any { it.intersects(bounds) }
    }

    private inline fun <T> evaluatePlacement(block: () -> T): T {
        val clock = measurement.clock()
        val startedAt = clock?.invoke()
        try {
            return block()
        } finally {
            if (clock != null && startedAt != null)
                placementEvaluationNanos = (placementEvaluationNanos ?: 0L) + (clock() - startedAt).coerceAtLeast(0)
            placementEvaluationCount += 1
        }
    }

    private fun findAvailablePlacement(
        instance: ModuleInstance,
        target: LayoutParticipant,
        isNew: Boolean = false,
    ): GridOffset? {
        for (candidate in LayoutGeometry.candidateOffsets(viewportWidth, viewportHeight)) {
            val candidateState = target.copy(gridOffset = candidate)
            if (isStablePlacement(instance, candidateState, isNew)) {
                return candidate
            }
        }
        return null
    }

    /**
     * Validates a direct candidate against current expanded blockers, then confirms the complete
     * stable resolution would retain every currently expanded module and accept the target.
     */
    private fun isStablePlacement(
        instance: ModuleInstance,
        target: LayoutParticipant,
        isNew: Boolean = false,
    ): Boolean {
        if (instance.type.isCarried) sharedFallbackControlBounds()?.let { fallback ->
            val bounds = LayoutGeometry.bounds(viewportWidth, viewportHeight, target.gridOffset, target.size, target.anchor)
            if (bounds.intersects(fallback)) return false
        }
        val blockers = layoutCache.committedResolution.accepted.filter { it.instanceId != instance.instanceId }
        val participants = if (isNew) {
            participantsWithAdded(target)
        } else {
            participantsWith(instance, target)
        }
        return LayoutGeometry.isStablePlacement(
            viewportWidth,
            viewportHeight,
            target,
            blockers,
            layoutCache.committedResolution,
            participants,
            requireCandidateAccepted = !target.hidden,
            protectedRegions = protectedRegions,
        )
    }

    private fun hitModule(screenX: Double, screenY: Double): ResolvedModule? =
        layoutCache.hit(screenX, screenY)

    private fun recalculateLayout() {
        carriedGeometryVersion++
        layoutCache.recalculate(viewportWidth, viewportHeight, moduleInstances, currentDragPreview(), protectedRegions)
        val expanded = moduleInstances.filter { layoutCache.committedResolution.isAccepted(it.instanceId) }.toSet()
        // Retire synchronously: hide/restore or collapse/recover can both happen before host tick.
        // A rolled-back edit may restore its geometry, never an already-issued runtime capability.
        (expandedInstances - expanded).forEach { it.visibilityToken = Any() }
        expandedInstances = expanded
    }

    private fun currentDragPreview(): DragPreview? = editPreview?.let { capture ->
        DragPreview(capture.instance, capture.previewOffset, capture.isPreviewValid)
    }

    private fun participants(): List<LayoutParticipant> = moduleInstances.map { it.toLayoutParticipant() }

    private fun participantsWith(instance: ModuleInstance, state: LayoutParticipant): List<LayoutParticipant> =
        moduleInstances.map { current -> if (current === instance) state else current.toLayoutParticipant() }

    private fun participantsWithAdded(state: LayoutParticipant): List<LayoutParticipant> =
        participants() + state

    internal fun instanceById(instanceId: String): ModuleInstance? =
        moduleInstances.firstOrNull { it.instanceId == instanceId }

    private fun installDefaultModules() {
        moduleInstances.clear()
        dormantModules.clear()
        savedOrder.clear()
        // A reset replaces modules, not the allocation history (including removed instance IDs).
        ensureControlPresent()
        availableTypes.filter { kind in it.allowedKinds && !it.isCarried && it != ModuleType.INVENTORY_CONTROLS }
            .filter { defaults.forModule(it, kind).present }
            .sortedBy { defaults.forModule(it, kind).order }
            .take((MAX_LAYOUT_MODULES - moduleInstances.size).coerceAtLeast(0))
            .forEach { type -> moduleInstances += createInstance(type, defaults.forModule(type, kind).gridOffset) }
    }

    private fun isRequiredControl(instance: ModuleInstance): Boolean =
        instance.type == ModuleType.INVENTORY_CONTROLS

    private fun ensureControlPresent() {
        if (kind !in ModuleType.INVENTORY_CONTROLS.allowedKinds || ModuleType.INVENTORY_CONTROLS !in availableTypes) return
        val control = moduleInstances.firstOrNull(::isRequiredControl)
            ?: createInstance(ModuleType.INVENTORY_CONTROLS, defaults.forModule(ModuleType.INVENTORY_CONTROLS, kind).gridOffset).also {
                moduleInstances.add(0, it)
            }
        control.hidden = false
        // A settings entry point must win collision resolution over optional inventory views.
        moduleInstances.remove(control)
        moduleInstances.add(0, control)
    }

    private fun ensureControlOnScreen() {
        // Public hosts provide a runtime fallback; only backpack recovery rewrites saved placement.
        if (kind == LayoutKind.SHARED_OVERLAY) return
        val control = moduleInstances.firstOrNull(::isRequiredControl) ?: return
        if (viewportWidth < control.size.width || viewportHeight < control.size.height) return
        val bounds = LayoutGeometry.bounds(viewportWidth, viewportHeight, control.gridOffset, control.size, control.anchor)
        if (LayoutGeometry.isFullyInViewport(bounds, viewportWidth, viewportHeight)) return
        // Preserve the user's position on normal resizes; only recover an unreachable control.
        val preferredOffset = if (viewportWidth >= control.size.width + GRID_SIZE && viewportHeight >= control.size.height + GRID_SIZE) {
            GridOffset(1, 1)
        } else GridOffset(0, 0)
        val proposed = control.toLayoutParticipant().copy(anchor = LayoutAnchor.TOP_LEFT)
        val placement = (sequenceOf(preferredOffset) + LayoutGeometry.candidateOffsets(viewportWidth, viewportHeight))
            .firstOrNull { offset -> LayoutGeometry.isPlacementValid(viewportWidth, viewportHeight,
                proposed.copy(gridOffset = offset), emptyList(), protectedRegions) } ?: return
        control.anchor = LayoutAnchor.TOP_LEFT
        control.gridOffset = placement
        layoutRevision++
    }

    private fun createInstance(type: ModuleType, gridOffset: GridOffset): ModuleInstance {
        val instanceNumber = nextInstanceNumber
        if (nextInstanceNumber < Int.MAX_VALUE) nextInstanceNumber++
        // A definition ID may have a ResourceLocation path; instance IDs are opaque, path-free labels.
        val idPrefix = type.stableId.replace('/', '_')
        var id = "$idPrefix-$instanceNumber"
        while (id in savedOrder) {
            id = "${idPrefix.take(90)}-${java.util.UUID.randomUUID()}"
        }
        savedOrder += id
        return applyCreation(createModuleInstance(type, id, instanceNumber, gridOffset))
    }

    private fun applyCreation(instance: ModuleInstance): ModuleInstance = instance.apply {
        val initial = defaults.forModule(type, kind)
        variantId = initial.variantId; size = initial.size; anchor = initial.anchor
        hidden = initial.hidden; settings = initial.settings
    }

    private fun creationPreview(type: ModuleType): ModuleInstance = applyCreation(createModulePreview(type)).apply {
        gridOffset = defaults.forModule(type, kind).gridOffset
    }

    private fun findInitialPlacement(preview: ModuleInstance): GridOffset? =
        if (isStablePlacement(preview, preview.toLayoutParticipant(), isNew = true)) preview.gridOffset
        else findAvailablePlacement(preview, preview.toLayoutParticipant(), isNew = true)

    private companion object {
    }
}

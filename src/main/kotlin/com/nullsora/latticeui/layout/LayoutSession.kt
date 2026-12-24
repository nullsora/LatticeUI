package com.nullsora.latticeui.layout

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleRegistries
import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.sizeForSwitch
import com.nullsora.latticeui.shared.catalog.supports

/** A location preference only; neither this nor a preflight grants inventory access. */
data class CarriedContainerPosition(val anchor: LayoutAnchor, val gridOffset: GridOffset)

/** Presentation only: no session owner, inventory contents, or inventory authorization. */
data class CarriedContainerPresentation(
    val type: ModuleType,
    val position: CarriedContainerPosition,
    val variantId: String,
    val titleDisplay: ModuleTitleDisplay = type.defaultTitleDisplay,
    val size: ModuleSize = type.variants.first { it.stableId == variantId }.size,
    val window: WindowOrder? = null,
)

class CarriedContainerPlacement internal constructor(
    val position: CarriedContainerPosition,
    val variantId: String,
    internal val session: LayoutSession,
    val type: ModuleType = ModuleType.CARRIED_SHULKER,
    val titleDisplay: ModuleTitleDisplay = type.defaultTitleDisplay,
    val size: ModuleSize = type.variants.first { it.stableId == variantId }.size,
    internal val restoring: Boolean = false,
    internal val window: WindowOrder? = null,
)

/**
 * Owns module instances, editing transactions and resolved display state. Geometry
 * is calculated by [LayoutGeometry] so the session can retain one cached committed resolution.
 */
class LayoutSession(
    val kind: LayoutKind = LayoutKind.BACKPACK,
    availableTypes: List<ModuleType> = ModuleRegistries.snapshot().types,
    private val measurement: LayoutMeasurementPolicy = LayoutMeasurementPolicy.NONE,
    private val defaults: ModuleDefaults = ModuleDefaults.AUTHOR,
) {
    constructor(kind: LayoutKind = LayoutKind.BACKPACK, registry: ModuleRegistry) : this(kind, registry.types)
    private var availableTypes = availableTypes.toList()
    private data class EditPreview(val instance: ModuleInstance, var previewOffset: GridOffset, var isPreviewValid: Boolean)

    private val moduleInstances = mutableListOf<ModuleInstance>()
    private val savedOrder = mutableListOf<String>()
    private val windows = mutableMapOf<String, WindowOrder>()
    private var lastStack = 0L
    private var lastTaskbar = 0L
    private var focusedWindow: String? = null
    var windowsHidden: Boolean = false
        private set
    internal var windowRevision = 0L
        private set
    private val dormantModules = mutableMapOf<String, SavedModule>()
    private val dormantMinimizedOrders = mutableMapOf<String, Long>()
    private var lastMinimizedOrder = 0L
    private val hasModuleCapacity: Boolean get() = moduleInstances.size + dormantModules.size < MAX_LAYOUT_MODULES
    // Copy on write: save baselines and edit checkpoints retain their exact snapshot.
    internal var positionPools: PositionPools = emptyMap()
        private set
    private fun positionPool(type: ModuleType) = positionPools[type.stableId].orEmpty()
    val shulkerPositions get() = positionPool(ModuleType.CARRIED_SHULKER).map { it.position }
    val enderPosition get() = positionPool(ModuleType.CARRIED_ENDER).singleOrNull()?.position
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var protectedRegions: List<UiRect> = emptyList()
    private var nextInstanceNumber = 1
    internal var layoutRevision = 0L
        private set
    internal var restoreResetRevision = 0L
        private set
    private var carriedGeometryVersion = 0L
    internal var carriedDisplayAllowed: ((String, String?, ModuleSize, ModuleTitleDisplay) -> Boolean)? = null

    internal val nextSavedInstanceNumber: Int
        get() = nextInstanceNumber
    private var editPreview: EditPreview? = null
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
        recalculateLayout()
    }

    /** Definitions that can be listed for manual addition, even while their provider is unavailable. */
    internal fun listsForManualAdd(type: ModuleType): Boolean =
        kind in type.allowedKinds && !type.isCarried

    /** Definitions currently available for manual addition. */
    val moduleTypes: List<ModuleType>
        get() = availableTypes.filter(::listsForManualAdd)

    internal fun carriedType(id: String): ModuleType? =
        availableTypes.firstOrNull { it.isCarried && kind in it.allowedKinds && it.definition.id == id }

    /** All instances, including minimized and temporarily collapsed ones, for module management. */
    val moduleViews: List<ModuleView>
        get() = layoutCache.moduleViews()

    /** Expanded instances in their stable rendering order. */
    val visibleModuleViews: List<ModuleView>
        get() = if (windowsHidden) emptyList() else layoutCache.visibleModuleViews()

    val taskbarModuleViews: List<ModuleView>
        get() = layoutCache.taskbarModuleViews()

    val activeWindowId: String?
        get() = if (windowsHidden) null else focusedWindow ?: layoutCache.frontWindowId()

    val minimizedModuleViews: List<ModuleView>
        get() = layoutCache.minimizedModuleViews()

    fun visibleModuleView(id: String): ModuleView? = if (windowsHidden) null else layoutCache.visibleModuleView(id)

    fun isModuleExpanded(id: String): Boolean = !windowsHidden && layoutCache.isExpanded(id)

    internal fun isOpenWindow(id: String): Boolean =
        layoutCache.isExpanded(id) || instanceById(id)?.isMinimized == true

    fun windowAt(x: Double, y: Double): ModuleView? =
        if (windowsHidden) null else layoutCache.hit(x, y)?.let { layoutCache.viewFor(it.instance) }

    fun activateWindow(id: String): Boolean {
        if (isClosed || hasInputCapture || !isOpenWindow(id)) return false
        if (instanceById(id)?.isMinimized == true) return restoreModule(id)
        val hidden = windowsHidden
        windowsHidden = false
        val order = windows.getValue(id)
        if (order.stack < lastStack && (focusedWindow != id ||
                windows.values.any { it.alwaysOnTop == order.alwaysOnTop && it.stack > order.stack })) {
            windows[id] = order.copy(stack = ++lastStack)
            windowRevision++
            layoutCache.reorder(windows)
        }
        focusedWindow = id
        if (hidden) {
            carriedGeometryVersion++
            updateVisibility()
        }
        return true
    }

    fun toggleWindowPin(id: String): Boolean = setWindowPinned(id, windows[id]?.alwaysOnTop != true)

    fun setWindowPinned(id: String, pinned: Boolean): Boolean {
        if (isClosed || hasInputCapture || !isOpenWindow(id)) return false
        val order = windows.getValue(id)
        if (order.alwaysOnTop == pinned) return false
        windows[id] = order.copy(stack = ++lastStack, alwaysOnTop = pinned)
        if (isModuleExpanded(id)) focusedWindow = id
        carriedGeometryVersion++ // A pending split must not inherit a stale pin.
        windowRevision++
        layoutCache.reorder(windows)
        return true
    }

    /** Rotate existing ranks so an unconfirmed group or temporarily collapsed window keeps its slot. */
    fun moveTaskbarEntry(id: String, index: Int): Boolean {
        if (isClosed || hasInputCapture) return false
        val ids = taskbarModuleViews.map { it.instanceId }.toMutableList()
        val from = ids.indexOf(id)
        if (from < 0 || index !in ids.indices || from == index) return false
        val ranks = ids.map { windows.getValue(it).taskbar }
        ids.add(index, ids.removeAt(from))
        ids.forEachIndexed { i, key -> windows[key] = windows.getValue(key).copy(taskbar = ranks[i]) }
        windowRevision++
        layoutCache.reorder(windows)
        return true
    }

    fun toggleWindowsHidden() {
        if (isClosed || hasInputCapture) return
        windowsHidden = !windowsHidden
        carriedGeometryVersion++
        updateVisibility()
    }

    internal fun windowOrder(id: String): WindowOrder = windows.getValue(id)

    /** Reserve the entire catalog before input, not as asynchronous grants arrive. */
    internal fun loadWindowOrders(ordinary: Map<String, WindowOrder>, carried: List<WindowOrder>) {
        (ordinary.values + carried).forEach(::reserveWindow)
        if (ordinary.isNotEmpty()) {
            for (id in savedOrder) {
                windows[id] = ordinary[id] ?: WindowOrder(++lastStack, ++lastTaskbar, windows.getValue(id).alwaysOnTop)
            }
            layoutCache.reorder(windows)
        }
    }

    private fun reserveWindow(order: WindowOrder) {
        lastStack = maxOf(lastStack, order.stack)
        lastTaskbar = maxOf(lastTaskbar, order.taskbar)
    }

    private fun restoredOrder(order: WindowOrder): WindowOrder {
        reserveWindow(order)
        // Another player may have added a shared module since this local catalog was saved.
        // A rank collision must not leave two taskbar entries that cannot move past each other.
        val restored = WindowOrder(
            if (windows.values.any { it.stack == order.stack }) ++lastStack else order.stack,
            if (windows.values.any { it.taskbar == order.taskbar }) ++lastTaskbar else order.taskbar,
            order.alwaysOnTop,
        )
        // Normally the catalog was reserved before activation. Directly supplied presentations
        // can also arrive later; keep an explicitly activated peer in front within its layer.
        val focus = focusedWindow ?: return restored
        val active = windows[focus] ?: return restored
        if (active.alwaysOnTop == restored.alwaysOnTop && active.stack < restored.stack) {
            windows[focus] = active.copy(stack = ++lastStack)
            windowRevision++
        }
        return restored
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
        removed.forEach { instance ->
            previous[instance.instanceId]?.let { dormantModules[instance.instanceId] = it }
            if (instance.isMinimized) dormantMinimizedOrders[instance.instanceId] = instance.minimizedOrder
        }
        moduleInstances.removeAll(removed.toSet())
        savedOrder.forEach { id ->
            val record = dormantModules[id] ?: return@forEach
            val type = availableTypes.firstOrNull { it.stableId == record.typeId && kind in it.allowedKinds && !it.isCarried }
                ?: return@forEach
            if (type.singleton && moduleInstances.any { it.type == type }) return@forEach
            val checked = validate(record) ?: return@forEach
            if (!type.supports(kind, checked.variantId, checked.size)) return@forEach
            val usedNumbers = moduleInstances.map { it.instanceNumber }.toSet()
            val suffix = id.substringAfterLast('-').toIntOrNull()?.takeIf { it > 0 && it !in usedNumbers }
            val number = suffix ?: generateSequence(1) { it + 1 }.first { it !in usedNumbers }
            val instance = createModuleInstance(type, id, number, checked.offset, checked).apply {
                anchor = checked.anchor
                size = checked.size
                variantId = checked.variantId
                titleDisplay = checked.titleDisplay?.takeIf(type::supports) ?: type.defaultTitleDisplay
                minimizedOrder = dormantMinimizedOrders.remove(id) ?: 0L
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

    /** A preview owns layout input until commit or cancellation. */
    val hasInputConsumption: Boolean
        get() = hasInputCapture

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
        protectedRegions = regions.toList()
    }

    fun setProtectedBounds(bounds: UiRect?) = setProtectedRegions(listOfNotNull(bounds))

    fun toggleMode() {
        setMode(if (mode == LayoutMode.USE) LayoutMode.EDIT else LayoutMode.USE)
    }

    /** Call in USE before requesting server access. No module, inventory, or authorization is created. */
    fun planCarriedContainerOpen(showTitle: Boolean? = null, type: ModuleType = ModuleType.CARRIED_SHULKER): CarriedContainerPlacement? =
        planCarriedContainerOpen(showTitle, type, preferred = null)

    internal fun planCarriedContainerOpen(
        showTitle: Boolean? = null,
        type: ModuleType = ModuleType.CARRIED_SHULKER,
        preferred: ModulePresentation?,
        supportsDisplay: (String, ModuleSize) -> Boolean = { _, _ -> true },
    ): CarriedContainerPlacement? {
        if (!canOpenCarried(type)) return null
        val initial = defaults.forModule(type, kind)
        return evaluatePlacement {
            val blockers = additionBlockers()
            val qualified = preferred?.takeIf { supportsDisplay(it.variantId, it.size) }
            preferredPlacement(type, qualified, blockers)?.let {
                return@evaluatePlacement it.carriedPlacement()
            }
            val title = when (showTitle) {
                true -> ModuleTitleDisplay.ALWAYS
                false -> ModuleTitleDisplay.ON_HOVER
                null -> initial.titleDisplay
            }
            val pool = positionPool(type)
            for (entry in pool) {
                val display = entry.forType(type).let { if (showTitle == null) it else it.copy(titleDisplay = title) }
                if (type.supports(kind, display.variantId, display.size) && type.supports(display.titleDisplay) &&
                    supportsDisplay(display.variantId, display.size) && fitsAddition(display))
                    return@evaluatePlacement display.carriedPlacement()
            }
            for (variant in type.variantsFor(kind).sortedBy { it.stableId != initial.variantId }) {
                val size = if (variant.stableId == initial.variantId) initial.size else variant.size
                if (!supportsDisplay(variant.stableId, size)) continue
                val display = initial.presentation(type).copy(titleDisplay = title, variantId = variant.stableId, size = size)
                val reused = pool.firstNotNullOfOrNull { entry ->
                    display.copy(position = entry.position).takeIf(::fitsAddition)
                }
                val placement = reused ?: LayoutGeometry.findModuleAddition(
                    viewportWidth, viewportHeight, display, variant.minSize, variant.sizeStep, blockers, protectedRegions,
                )
                if (placement != null && supportsDisplay(placement.variantId, placement.size))
                    return@evaluatePlacement placement.carriedPlacement()
            }
            null
        }
    }

    private fun canOpenCarried(type: ModuleType): Boolean =
        !isClosed && mode == LayoutMode.USE && hasModuleCapacity && kind in type.allowedKinds && type.isCarried &&
            type in availableTypes && (!type.singleton || moduleInstances.none { it.type == type })

    private fun ModulePresentation.carriedPlacement() =
        CarriedContainerPlacement(position, variantId, this@LayoutSession, type, titleDisplay, size)

    /** Snapshot committed fields, never a preview or startup preferences. */
    internal fun captureModulePresentation(id: String): ModulePresentation? =
        instanceById(id)?.let { instance ->
            ModulePresentation(instance.type, CarriedContainerPosition(instance.anchor, instance.gridOffset),
                instance.size, instance.variantId ?: return null, instance.titleDisplay)
        }

    /** Minimized activities retain their presentation; space-collapsed activities lose access. */
    fun captureCarriedContainerPresentation(instanceId: String): CarriedContainerPresentation? {
        val instance = instanceById(instanceId)?.takeIf {
            it.type.isCarried && isOpenWindow(it.instanceId)
        } ?: return null
        return CarriedContainerPresentation(instance.type,
            CarriedContainerPosition(instance.anchor, instance.gridOffset), instance.variantId ?: return null,
            instance.titleDisplay, instance.size, windows.getValue(instanceId))
    }

    internal fun isCarriedExpanded(instanceId: String): Boolean =
        instanceById(instanceId)?.type?.isCarried == true && isModuleExpanded(instanceId)

    internal fun carriedTitledBounds(instanceId: String): UiRect? {
        val content = visibleModuleView(instanceId)?.takeIf { it.type.isCarried }?.contentBounds ?: return null
        return content.copy(top = content.top - MODULE_TITLE_HEIGHT, height = content.height + MODULE_TITLE_HEIGHT)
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
        internal val inheritPin: Boolean,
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
            val display = captureModulePresentation(sourceId) ?: return null
            evaluatePlacement {
                LayoutGeometry.findModuleAddition(viewportWidth, viewportHeight, display, display.size,
                    blockers = additionBlockers(), protectedRegions = protectedRegions)?.position?.gridOffset
            } ?: return null
        } else {
            if (left == null || top == null || !left.isFinite() || !top.isFinite()) return null
            LayoutGeometry.gridOffsetForTopLeft(viewportWidth, viewportHeight, left, top, state.occupiedSize, state.anchor)
        }
        return previewCarriedLayoutEdit(instance, state.copy(gridOffset = offset), variantId, null, split,
            windows.getValue(sourceId).alwaysOnTop)
    }

    internal fun previewCarriedInsertion(
        sourceId: String, targetId: String, titleDisplay: ModuleTitleDisplay, removeSource: Boolean,
    ): CarriedLayoutEdit? {
        if (mode != LayoutMode.EDIT || isClosed || !isCarriedExpanded(sourceId) || !isCarriedExpanded(targetId)) return null
        val target = instanceById(targetId) ?: return null
        val variantId = target.variantId ?: return null
        val removed = if (removeSource) instanceById(sourceId) else null
        val current = target.toLayoutParticipant()
        val proposed = LayoutGeometry.withTitleDisplay(current, titleDisplay)
        return previewCarriedLayoutEdit(target, proposed, variantId, removed, false,
            temporarilyMoved = !fitsViewport(current))
    }

    private fun previewCarriedLayoutEdit(
        instance: ModuleInstance, proposed: LayoutParticipant, variantId: String, remove: ModuleInstance?, create: Boolean,
        inheritPin: Boolean = false,
        temporarilyMoved: Boolean = false,
    ): CarriedLayoutEdit? {
        val projected = if (temporarilyMoved) proposed.copy(gridOffset =
            LayoutGeometry.nearestFreeOffset(viewportWidth, viewportHeight, proposed) ?: return null) else proposed
        val bounds = LayoutGeometry.bounds(viewportWidth, viewportHeight, projected)
        val valid = proposed.minimized || evaluatePlacement { LayoutGeometry.isFullyInViewport(bounds, viewportWidth, viewportHeight) }
        return if (valid) CarriedLayoutEdit(this, carriedGeometryVersion, instance, proposed, variantId, remove, create, bounds, inheritPin)
        else null
    }

    /** Apply only within commitEdit so caller membership and layout can both roll back. */
    internal fun applyCarriedLayoutEdit(edit: CarriedLayoutEdit): String? {
        if (mode != LayoutMode.EDIT || isClosed || edit.session !== this || edit.version != carriedGeometryVersion) return null
        return applyCarriedGeometry(edit, authored = true)
    }

    private fun applyCarriedGeometry(edit: CarriedLayoutEdit, authored: Boolean): String? {
        if (!edit.changesGeometry) {
            if (authored) activateWindow(edit.instance.instanceId)
            return edit.instance.instanceId
        }
        if (edit.create && (!hasModuleCapacity || edit.state.minimized && !availableMinimizedOrder(lastMinimizedOrder + 1)))
            return null
        clearInput()
        edit.remove?.let {
            moduleInstances.remove(it)
            savedOrder.remove(it.instanceId)
            windows.remove(it.instanceId)
        }
        val state = edit.state
        val target = if (edit.create) createInstance(edit.instance.type, state.gridOffset).also { moduleInstances += it }
            else edit.instance
        target.gridOffset = state.gridOffset
        target.anchor = state.anchor
        target.size = state.size
        target.variantId = edit.variantId
        target.titleDisplay = state.titleDisplay
        if (edit.create && state.minimized) target.minimizedOrder = ++lastMinimizedOrder
        if (edit.create && edit.inheritPin) {
            windows[target.instanceId] = windows.getValue(target.instanceId).copy(alwaysOnTop = true)
        }
        if (authored) lastEditedInstanceId = target.instanceId
        layoutRevision++
        recalculateLayout()
        if (authored) activateWindow(target.instanceId)
        return target.instanceId
    }

    internal fun isCurrent(edit: CarriedLayoutEdit): Boolean =
        mode == LayoutMode.EDIT && !isClosed && edit.session === this && edit.version == carriedGeometryVersion

    /** Upstream changed one page's supported display. Only that page may move, even in USE. */
    internal fun relocateCarriedPage(
        sourceId: String, split: Boolean, candidates: List<Pair<String, ModuleSize>>,
    ): String? {
        if (isClosed || split && !hasModuleCapacity) return null
        val source = instanceById(sourceId)?.takeIf { it.type.isCarried && isOpenWindow(sourceId) } ?: return null
        val current = captureModulePresentation(sourceId) ?: return null
        val blockers = layoutCache.committedResolution.accepted.filter { split || it.instanceId != sourceId }.map { it.bounds }
        val instance = if (split) creationPreview(source.type) else source
        for ((id, size) in candidates) {
            if (!source.type.supports(kind, id, size)) continue
            val preferred = current.copy(variantId = id, size = size)
            val placement = evaluatePlacement {
                if (source.isMinimized || !split && fitsAddition(preferred)) preferred else
                    LayoutGeometry.findModuleAddition(viewportWidth, viewportHeight, preferred, size,
                        blockers = blockers, protectedRegions = protectedRegions)
            } ?: continue
            val state = source.toLayoutParticipant().copy(instanceId = instance.instanceId,
                gridOffset = placement.position.gridOffset, anchor = placement.position.anchor, size = size)
            val edit = previewCarriedLayoutEdit(instance, state, id, remove = null, create = split,
                inheritPin = windows.getValue(sourceId).alwaysOnTop) ?: continue
            return applyCarriedGeometry(edit, authored = false)
        }
        return null
    }

    /** Preserve the saved offset even if the viewport requires a temporary on-screen projection. */
    fun planCarriedContainerRestore(presentation: CarriedContainerPresentation): CarriedContainerPlacement? {
        val type = presentation.type
        if (!canOpenCarried(type) || !type.supports(presentation.titleDisplay)) return null
        if (!type.supports(kind, presentation.variantId, presentation.size)) return null
        val display = ModulePresentation(type, presentation.position, presentation.size, presentation.variantId, presentation.titleDisplay)
        if (!evaluatePlacement { canResolve(display) }) return null
        return CarriedContainerPlacement(display.position, display.variantId, this, type, display.titleDisplay,
            size = display.size, restoring = true, window = presentation.window)
    }

    /** Invoke only on a matching server success. A stale/invalid placement fails closed: end the server access. */
    fun activateCarriedContainer(placement: CarriedContainerPlacement): ModuleView? =
        activateCarriedContainer(placement, deferPositionConsumption = null)

    /** After reauthorization, restore a taskbar group without occupying or consuming an idle position. */
    fun activateMinimizedCarriedContainer(display: CarriedContainerPresentation, order: Long): ModuleView? {
        val type = display.type
        if (!canOpenCarried(type) || !type.supports(display.titleDisplay) ||
            !type.supports(kind, display.variantId, display.size) || !availableMinimizedOrder(order)) return null
        val instance = createInstance(ModulePresentation(type, display.position, display.size, display.variantId, display.titleDisplay),
            display.window)
        instance.minimizedOrder = order
        reserveMinimizedOrder(order)
        moduleInstances += instance
        layoutRevision++
        recalculateLayout()
        return layoutCache.viewFor(instance)
    }

    /** A preferred Open stages its idle-history delta until Ready and preference persistence succeed. */
    internal fun activateCarriedContainer(
        placement: CarriedContainerPlacement,
        deferPositionConsumption: ((() -> Unit) -> Unit)?,
    ): ModuleView? {
        val type = placement.type
        if (placement.session !== this || !canOpenCarried(type) || !type.supports(placement.titleDisplay)) return null
        if (!type.supports(kind, placement.variantId, placement.size)) return null
        val display = ModulePresentation(type, placement.position, placement.size, placement.variantId, placement.titleDisplay)
        if (!evaluatePlacement { if (placement.restoring) canResolve(display) else fitsAddition(display) }) return null
        clearInput()
        val consumed = positionPool(type).filter { it.position == placement.position }
        fun consumePositions(): Boolean {
            val current = positionPool(type)
            val remaining = current.filterNot { entry -> consumed.any { it === entry } }
            if (remaining.size == current.size) return false
            positionPools = if (remaining.isEmpty()) positionPools - type.stableId
                else positionPools + (type.stableId to remaining)
            return true
        }
        if (deferPositionConsumption == null) consumePositions()
        else deferPositionConsumption {
            // Match the captured entries, not new position values remembered by another group.
            if (consumePositions()) layoutRevision++
        }
        val instance = createInstance(display, placement.window)
        moduleInstances += instance
        layoutRevision++
        recalculateLayout()
        if (!placement.restoring) activateWindow(instance.instanceId)
        return layoutCache.viewFor(instance)
    }

    /** Normal close/invalidity/collapse remembers committed geometry; explicit removal does not. */
    fun endCarriedContainer(instanceId: String, rememberPosition: Boolean = true): Boolean {
        val instance = instanceById(instanceId)?.takeIf { it.type.isCarried } ?: return false
        clearInput()
        moduleInstances.remove(instance)
        savedOrder.remove(instanceId)
        windows.remove(instanceId)
        if (rememberPosition) {
            val id = instance.type.stableId
            val entry = DisplayPreference(CarriedContainerPosition(instance.anchor, instance.gridOffset),
                instance.size, requireNotNull(instance.variantId), instance.titleDisplay)
            val history = listOf(entry) + positionPool(instance.type).filterNot { it.position == entry.position }
            positionPools = positionPools + (id to history.take(positionCapacity(id)))
        }
        layoutRevision++
        recalculateLayout()
        return true
    }

    /** Host must end corresponding server access before removing each collapsed activity. */
    val collapsedCarriedContainerIds: List<String>
        get() = moduleViews.filter { it.type.isCarried && it.isTemporarilyCollapsed }.map { it.instanceId }

    internal fun loadPositionPools(saved: PositionPools) {
        positionPools = saved
    }

    internal fun clearCarriedContainerPositionHistory() {
        positionPools = emptyMap()
    }

    /** Adds a new instance using the best supported footprint at a stable grid location. */
    fun addModule(type: ModuleType): ModuleView? = addModule(type, preferred = null)

    internal fun addModule(type: ModuleType, preferred: ModulePresentation?): ModuleView? {
        val placement = planModuleAddition(type, preferred) as? ModuleAddition.Ready ?: return null
        clearInput()
        val instance = createInstance(placement.presentation)
        moduleInstances += instance
        layoutRevision++
        lastEditedInstanceId = instance.instanceId
        recalculateLayout()
        activateWindow(instance.instanceId)
        return layoutCache.viewFor(instance)
    }

    fun canAdd(type: ModuleType): Boolean = planModuleAddition(type) is ModuleAddition.Ready

    internal fun planModuleAddition(type: ModuleType, preferred: ModulePresentation? = null): ModuleAddition {
        when {
            !listsForManualAdd(type) -> return ModuleAddition.Unavailable.UNSUPPORTED
            isClosed -> return ModuleAddition.Unavailable.SESSION_CLOSED
            type !in availableTypes -> return ModuleAddition.Unavailable.TYPE_UNAVAILABLE
        }
        if (type.singleton) moduleInstances.firstOrNull { it.type == type }?.let { instance ->
            return if (instance.instanceId in layoutCache.committedResolution.collapsedInstanceIds)
                ModuleAddition.AlreadyPresent.NEEDS_RECOVERY else ModuleAddition.AlreadyPresent.EXPANDED
        }
        if (!hasModuleCapacity) return ModuleAddition.Unavailable.LAYOUT_FULL
        val initial = defaults.forModule(type, kind)
        val variant = type.variantsFor(kind).single { it.stableId == initial.variantId }
        val minimum = variant.minSize
        return evaluatePlacement {
            val blockers = additionBlockers()
            preferredPlacement(type, preferred, blockers)?.let { return@evaluatePlacement ModuleAddition.Ready(it, it.size) }
            val found = LayoutGeometry.findModuleAddition(
                viewportWidth, viewportHeight, initial.presentation(type), minimum, variant.sizeStep, blockers, protectedRegions,
            )
            found?.let { ModuleAddition.Ready(it, initial.size) } ?: ModuleAddition.NoSpace(minimum)
        }
    }

    private fun ModuleInitialState.presentation(type: ModuleType) = ModulePresentation(
        type, CarriedContainerPosition(anchor, gridOffset), size, requireNotNull(variantId), titleDisplay,
    )

    private fun additionBlockers(): List<UiRect> =
        layoutCache.committedResolution.accepted.map { it.bounds }

    private fun additionBounds(display: ModulePresentation): UiRect = LayoutGeometry.bounds(
        viewportWidth, viewportHeight, display.position.gridOffset, display.size.withTitle(display.titleDisplay), display.position.anchor,
    )

    private fun fitsAddition(display: ModulePresentation): Boolean =
        LayoutGeometry.isFullyInViewport(additionBounds(display), viewportWidth, viewportHeight)

    private fun canResolve(display: ModulePresentation): Boolean =
        LayoutGeometry.nearestFreeOffset(viewportWidth, viewportHeight, LayoutParticipant("restore",
            display.position.gridOffset, display.size, display.position.anchor, false, display.titleDisplay)) != null

    private fun preferredPlacement(
        type: ModuleType,
        preferred: ModulePresentation?,
        blockers: List<UiRect>,
    ): ModulePresentation? {
        if (preferred == null || preferred.type != type || !type.supports(kind, preferred.variantId, preferred.size) ||
            !type.supports(preferred.titleDisplay)) return null
        if (fitsAddition(preferred)) return preferred
        return LayoutGeometry.findModuleAddition(viewportWidth, viewportHeight, preferred, preferred.size,
            blockers = blockers, protectedRegions = protectedRegions)
    }

    /**
     * Synchronous save boundary for management mutations and temporary property/drag edits. The host
     * chooses an atomic persistence callback: true means saved (or verified already saved), false
     * or an exception means the destination was not replaced. Raw edit APIs remain disk-free.
     */
    internal fun commitEdit(persist: () -> Boolean, edit: () -> Boolean): Boolean {
        if (isClosed) return false
        val checkpoint = checkpoint()
        try {
            if (edit() && persist()) return true
        } catch (_: Exception) {
            // Persistence adapters may throw; no failed edit may remain live.
        }
        restore(checkpoint)
        return false
    }

    /** Copy values, not instances: an active inventory host may still hold the original object. */
    private class ModuleEditState(private val instance: ModuleInstance) {
        private val offset = instance.gridOffset
        private val size = instance.size
        private val variant = instance.variantId
        private val titleDisplay = instance.titleDisplay
        private val anchor = instance.anchor
        private val minimizedOrder = instance.minimizedOrder

        fun restore() {
            instance.gridOffset = offset
            instance.size = size
            instance.variantId = variant
            instance.titleDisplay = titleDisplay
            instance.anchor = anchor
            instance.minimizedOrder = minimizedOrder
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
        if (instance.size == size || !instance.type.supports(kind, instance.variantId, size) ||
            !allowsCarriedDisplay(instance, instance.variantId, size, instance.titleDisplay) ||
            !evaluatePlacement { !layoutCache.isExpanded(instanceId) || fitsViewport(proposed) }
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
        val variant = instance.type.variantsFor(kind).firstOrNull { it.stableId == variantId }
            ?: return failedMutation(hadDragPreview)
        if (instance.variantId == variantId) return failedMutation(hadDragPreview)
        val size = variant.sizeForSwitch(instance.size)
        if (!allowsCarriedDisplay(instance, variantId, size, instance.titleDisplay))
            return failedMutation(hadDragPreview)
        val proposed = instance.toLayoutParticipant().copy(size = size)
        if (!evaluatePlacement { fitsViewport(proposed) }) {
            return failedMutation(hadDragPreview)
        }
        instance.size = size
        instance.variantId = variantId
        layoutRevision++
        lastEditedInstanceId = instanceId
        recalculateLayout()
        return true
    }

    private fun allowsCarriedDisplay(instance: ModuleInstance, variantId: String?, size: ModuleSize, display: ModuleTitleDisplay): Boolean =
        !instance.type.isCarried || carriedDisplayAllowed?.invoke(instance.instanceId, variantId, size, display) != false

    /** Available choices describe capabilities, not whether the new footprint currently fits. */
    fun titleDisplays(instanceId: String): List<ModuleTitleDisplay> {
        val instance = instanceById(instanceId) ?: return emptyList()
        return ModuleTitleDisplay.entries.filter {
            instance.type.supports(it) && allowsCarriedDisplay(instance, instance.variantId, instance.size, it)
        }
    }

    /** Changing only the title never moves content or displaces another expanded module. */
    fun setTitleDisplay(instanceId: String, titleDisplay: ModuleTitleDisplay): Boolean {
        if (isClosed || mode != LayoutMode.EDIT) return false
        val hadDragPreview = clearInput()
        val instance = instanceById(instanceId) ?: return failedMutation(hadDragPreview)
        if (instance.titleDisplay == titleDisplay || titleDisplay !in titleDisplays(instanceId)) return failedMutation(hadDragPreview)
        val proposed = LayoutGeometry.withTitleDisplay(instance.toLayoutParticipant(), titleDisplay)
        if (!evaluatePlacement { fitsViewport(proposed) }) return failedMutation(hadDragPreview)
        instance.gridOffset = proposed.gridOffset
        instance.titleDisplay = titleDisplay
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

        val previousBounds = layoutCache.visibleModuleView(instanceId)?.committedBounds
            ?: layoutCache.boundsFor(instance, instance.gridOffset)
        val proposed = instance.toLayoutParticipant().copy(
            gridOffset = LayoutGeometry.gridOffsetForTopLeft(
                viewportWidth,
                viewportHeight,
                previousBounds.left,
                previousBounds.top,
                instance.size.withTitle(instance.titleDisplay),
                anchor,
            ),
            anchor = anchor,
        )
        if (layoutCache.isExpanded(instanceId) && !evaluatePlacement { fitsViewport(proposed) })
            return failedMutation(hadDragPreview)

        instance.gridOffset = proposed.gridOffset
        instance.anchor = anchor
        layoutRevision++
        lastEditedInstanceId = instanceId
        recalculateLayout()
        return true
    }

    /** Reserve sequence numbers for groups whose reauthorization may complete later. */
    fun reserveMinimizedOrder(order: Long) {
        if (order in 1L until Long.MAX_VALUE) lastMinimizedOrder = maxOf(lastMinimizedOrder, order)
    }

    private fun availableMinimizedOrder(order: Long): Boolean =
        order in 1L until Long.MAX_VALUE && moduleInstances.none { it.minimizedOrder == order } &&
            order !in dormantMinimizedOrders.values

    /** Apply player-local presentation before a viewport (or even a provider) is available. */
    fun applyMinimized(id: String, order: Long): Boolean {
        if (isClosed || hasInputCapture || !availableMinimizedOrder(order)) return false
        val instance = instanceById(id)
        if (instance == null) {
            if (id !in dormantModules || id in dormantMinimizedOrders) return false
            dormantMinimizedOrders[id] = order
        } else {
            if (instance.isMinimized) return false
            instance.minimizedOrder = order
            recalculateLayout()
        }
        reserveMinimizedOrder(order)
        return true
    }

    /** Release only the footprint. The original instance, including a whole carried group, survives. */
    fun minimizeModule(id: String): Boolean {
        if (!layoutCache.isExpanded(id) || !applyMinimized(id, lastMinimizedOrder + 1)) return false
        layoutRevision++
        return true
    }

    fun restoreModule(id: String): Boolean {
        val instance = instanceById(id)?.takeIf { it.isMinimized } ?: return false
        return expandAtNearestPosition(instance)
    }

    /** Management recovery is distinct from taskbar restoration. */
    fun recoverModule(instanceId: String): Boolean {
        if (instanceId !in layoutCache.committedResolution.collapsedInstanceIds) return false
        return expandAtNearestPosition(instanceById(instanceId) ?: return false)
    }

    private fun expandAtNearestPosition(instance: ModuleInstance): Boolean {
        if (isClosed || hasInputCapture) return false
        val target = instance.toLayoutParticipant().copy(minimized = false)
        if (!evaluatePlacement { LayoutGeometry.nearestFreeOffset(viewportWidth, viewportHeight, target) != null })
            return false
        return expand(instance, target.gridOffset)
    }

    internal fun restoreGridGuide(id: String): EditGridGuide? {
        val instance = instanceById(id)?.takeIf { isOpenWindow(id) } ?: return null
        val anchor = instance.anchor
        val origin = LayoutGeometry.bounds(viewportWidth, viewportHeight,
            instance.toLayoutParticipant().copy(gridOffset = GridOffset(0, 0)))
        return EditGridGuide(origin.left, origin.top, viewportWidth * anchor.horizontalFactor, viewportHeight * anchor.verticalFactor)
    }

    /** Pointer, grid, preview and commit all refer to the actual footprint. A hover title
     * has no reserved row and must not move the first legal content position offscreen. */
    fun restorePreview(id: String, left: Double, top: Double): Pair<UiRect, Boolean>? {
        val instance = instanceById(id) ?: return null
        val target = manualRestoreTarget(instance, left, top) ?: return null
        return LayoutGeometry.bounds(viewportWidth, viewportHeight, target) to
            evaluatePlacement { fitsViewport(target) }
    }

    fun restoreModuleAt(id: String, left: Double, top: Double): Boolean {
        val instance = instanceById(id) ?: return false
        val target = manualRestoreTarget(instance, left, top) ?: return false
        if (!evaluatePlacement { fitsViewport(target) }) return false
        return expand(instance, target.gridOffset)
    }

    private fun manualRestoreTarget(instance: ModuleInstance, left: Double, top: Double): LayoutParticipant? {
        if (isClosed || hasInputCapture || !isOpenWindow(instance.instanceId) || !left.isFinite() || !top.isFinite()) return null
        val target = instance.toLayoutParticipant().copy(minimized = false)
        return target.copy(gridOffset = LayoutGeometry.gridOffsetForTopLeft(
            viewportWidth, viewportHeight, left, top, target.occupiedSize, target.anchor))
    }

    private fun expand(instance: ModuleInstance, placement: GridOffset): Boolean {
        instance.gridOffset = placement
        instance.minimizedOrder = 0
        lastEditedInstanceId = instance.instanceId
        layoutRevision++
        recalculateLayout()
        return activateWindow(instance.instanceId)
    }

    fun removeModule(instanceId: String): Boolean {
        if (isClosed || mode != LayoutMode.EDIT) return false
        return removeModuleInstance(instanceId)
    }

    /** Title or taskbar close on an ordinary module; carried closes must retire access first. */
    internal fun closeModule(instanceId: String): Boolean {
        val instance = instanceById(instanceId) ?: return false
        if (isClosed || instance.type.isCarried || !isOpenWindow(instanceId)) return false
        return removeModuleInstance(instanceId)
    }

    private fun removeModuleInstance(instanceId: String): Boolean {
        val hadDragPreview = clearInput()
        val instance = instanceById(instanceId) ?: return failedMutation(hadDragPreview)
        if (instance.type.isCarried) return endCarriedContainer(instanceId, rememberPosition = false)
        moduleInstances.remove(instance)
        savedOrder.remove(instanceId)
        windows.remove(instanceId)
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
        recalculateLayout()
        return true
    }

    /** Geometry transaction only; the interaction owner interprets pointer/buttons. */
    internal fun beginEditPreview(instanceId: String): Boolean {
        if (isClosed || mode != LayoutMode.EDIT || editPreview != null) return false
        val instance = instanceById(instanceId)?.takeIf { isModuleExpanded(instanceId) } ?: return false
        val offset = LayoutGeometry.nearestFreeOffset(viewportWidth, viewportHeight, instance.toLayoutParticipant()) ?: return false
        editPreview = EditPreview(instance, offset, true)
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
        updateDragPreview(preview, left, top, revalidate = true)
        val valid = preview.isPreviewValid
        editDiagnostic?.invoke(valid)
        if (valid && preview.instance.gridOffset != preview.previewOffset) {
            layoutRevision++
            preview.instance.gridOffset = preview.previewOffset
        }
        editPreview = null
        recalculateLayout()
        return valid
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
                    variantId = instance.variantId,
                    settings = instance.settings,
                    titleDisplay = instance.titleDisplay,
                    initialStack = instance.initialStack,
                    alwaysOnTop = instance.initiallyPinned,
                )
            }
        }
    }

    /** A transfer can stage new instances for save, then restore these exact instances on failure. */
    internal fun checkpoint(): TransferCheckpoint = TransferCheckpoint(
        moduleInstances.toList(), savedOrder.toList(), dormantModules.toMap(),
        nextInstanceNumber, layoutRevision, lastEditedInstanceId, restoreResetRevision, positionPools,
        lastMinimizedOrder, dormantMinimizedOrders.toMap(),
        windows.toMap(), lastStack, lastTaskbar, focusedWindow, windowsHidden, windowRevision,
    )

    internal class TransferCheckpoint internal constructor(
        internal val instances: List<ModuleInstance>,
        internal val order: List<String>,
        internal val dormant: Map<String, SavedModule>,
        internal val nextNumber: Int,
        internal val revision: Long,
        internal val lastEdited: String?,
        internal val restoreResetRevision: Long,
        internal val positionPools: PositionPools,
        internal val lastMinimizedOrder: Long,
        internal val dormantMinimizedOrders: Map<String, Long>,
        internal val windows: Map<String, WindowOrder>,
        internal val lastStack: Long,
        internal val lastTaskbar: Long,
        internal val focusedWindow: String?,
        internal val windowsHidden: Boolean,
        internal val windowRevision: Long,
    ) {
        private val values = instances.map(::ModuleEditState)
        internal fun restoreValues() = values.forEach { it.restore() }
    }

    internal fun restore(checkpoint: TransferCheckpoint) {
        clearInput()
        checkpoint.restoreValues()
        moduleInstances.clear()
        moduleInstances.addAll(checkpoint.instances)
        savedOrder.clear()
        savedOrder.addAll(checkpoint.order)
        dormantModules.clear()
        dormantModules.putAll(checkpoint.dormant)
        dormantMinimizedOrders.clear()
        dormantMinimizedOrders.putAll(checkpoint.dormantMinimizedOrders)
        lastMinimizedOrder = checkpoint.lastMinimizedOrder
        windows.clear()
        windows.putAll(checkpoint.windows)
        lastStack = checkpoint.lastStack
        lastTaskbar = checkpoint.lastTaskbar
        focusedWindow = checkpoint.focusedWindow
        windowsHidden = checkpoint.windowsHidden
        windowRevision = checkpoint.windowRevision
        nextInstanceNumber = checkpoint.nextNumber
        layoutRevision = checkpoint.revision
        restoreResetRevision = checkpoint.restoreResetRevision
        lastEditedInstanceId = checkpoint.lastEdited
        positionPools = checkpoint.positionPools
        recalculateLayout()
    }

    internal fun markTransferred(previousRevision: Long) {
        layoutRevision = if (previousRevision == Long.MAX_VALUE) previousRevision else previousRevision + 1
    }

    /** Called only after the complete file has been parsed and validated. Never merges partial input. */
    internal fun loadSaved(modules: List<SavedModule>, savedNextNumber: Int? = null) {
        val carriedIds = availableTypes.filter { it.isCarried }.map { it.stableId }.toSet()
        require(modules.count { it.typeId !in carriedIds } <= MAX_LAYOUT_MODULES) { "Too many modules" }
        clearInput()
        // A layout transfer/local load cannot recreate an authorized container session.
        clearModules()
        val reserved = modules.mapNotNull { record ->
            record.instanceId.substringAfterLast('-').toIntOrNull()?.takeIf { it > 0 }
        }.toSet()
        val usedNumbers = mutableSetOf<Int>()
        var fallback = 1
        nextInstanceNumber = maxOf(savedNextNumber ?: 1, (reserved.maxOrNull() ?: 0).let {
            if (it == Int.MAX_VALUE) Int.MAX_VALUE else it + 1
        })
        modules.forEach { record ->
            if (availableTypes.any { it.isCarried && it.stableId == record.typeId }) return@forEach
            savedOrder += record.instanceId
            val order = WindowOrder(record.initialStack?.toLong() ?: (lastStack + 1), ++lastTaskbar, record.alwaysOnTop)
            windows[record.instanceId] = order
            reserveWindow(order)
            val type = availableTypes.firstOrNull { it.stableId == record.typeId && kind in it.allowedKinds }
            if (type == null || !type.supports(kind, record.variantId, record.size)) {
                dormantModules[record.instanceId] = record
            } else {
                val suffix = record.instanceId.substringAfterLast('-').toIntOrNull()?.takeIf { it > 0 }
                val number = if (suffix != null && suffix !in usedNumbers) suffix else {
                    while (fallback in reserved || fallback in usedNumbers) fallback++
                    fallback++
                    fallback - 1
                }
                usedNumbers += number
                val instance = createModuleInstance(type, record.instanceId, number, record.offset, record)
                instance.anchor = record.anchor
                instance.size = record.size
                instance.variantId = record.variantId
                instance.titleDisplay = record.titleDisplay?.takeIf(type::supports) ?: type.defaultTitleDisplay
                instance.settings = record.settings ?: type.definition.settings.defaults
                moduleInstances += instance
            }
        }
        // A custom ID may need a fallback display number above every generated ID suffix.
        // Reserve that number too, so the next added module cannot share its label.
        nextInstanceNumber = maxOf(nextInstanceNumber, (usedNumbers.maxOrNull() ?: 0).let {
            if (it == Int.MAX_VALUE) Int.MAX_VALUE else it + 1
        })
        lastEditedInstanceId = null
        layoutRevision = 0
        recalculateLayout()
    }

    /** Lets a native host consume clicks over an expanded module without invoking local actions. */
    fun hasVisibleModuleAt(screenX: Double, screenY: Double): Boolean = windowAt(screenX, screenY) != null

    private fun clearInput(): Boolean {
        val hadDragPreview = editPreview != null
        if (hadDragPreview) editDiagnostic?.invoke(false)
        editPreview = null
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

    private fun updateDragPreview(capture: EditPreview, left: Double, top: Double, revalidate: Boolean = false): Boolean {
        if (!left.isFinite() || !top.isFinite()) {
            val changed = capture.isPreviewValid
            capture.isPreviewValid = false
            return changed
        }
        val targetOffset = LayoutGeometry.gridOffsetForTopLeft(
            viewportWidth,
            viewportHeight,
            left,
            top,
            capture.instance.size.withTitle(capture.instance.titleDisplay),
            capture.instance.anchor,
        )
        if (!revalidate && targetOffset == capture.previewOffset && capture.isPreviewValid) return false
        val isPreviewValid = evaluatePlacement {
            fitsViewport(capture.instance.toLayoutParticipant().copy(gridOffset = targetOffset))
        }
        val changed = targetOffset != capture.previewOffset || isPreviewValid != capture.isPreviewValid
        capture.previewOffset = targetOffset
        capture.isPreviewValid = isPreviewValid
        return changed
    }

    private fun fitsViewport(target: LayoutParticipant): Boolean =
        LayoutGeometry.isPlacementValid(viewportWidth, viewportHeight, target)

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

    private fun recalculateLayout() {
        carriedGeometryVersion++
        layoutCache.recalculate(viewportWidth, viewportHeight, moduleInstances, currentDragPreview(), windows)
        if (focusedWindow?.let(layoutCache::isExpanded) == false) focusedWindow = null
        updateVisibility()
    }

    private fun updateVisibility() {
        val expanded = moduleInstances.filter { isModuleExpanded(it.instanceId) }.toSet()
        // Retire synchronously: minimize/restore or collapse/recover can both happen before host tick.
        // A rolled-back edit may restore its geometry, never an already-issued runtime capability.
        (expandedInstances - expanded).forEach { it.retireVisibility(windowsHidden && layoutCache.isExpanded(it.instanceId)) }
        expandedInstances = expanded
    }

    private fun currentDragPreview(): DragPreview? = editPreview?.let { capture ->
        DragPreview(capture.instance, capture.previewOffset, capture.isPreviewValid)
    }

    internal fun instanceById(instanceId: String): ModuleInstance? =
        layoutCache.instanceById(instanceId)

    private fun clearModules() {
        moduleInstances.clear()
        dormantModules.clear()
        dormantMinimizedOrders.clear()
        lastMinimizedOrder = 0
        savedOrder.clear()
        windows.clear()
        lastStack = 0
        lastTaskbar = 0
        focusedWindow = null
        windowsHidden = false
        windowRevision++
    }

    private fun installDefaultModules() {
        clearModules()
        // A reset replaces modules, not the allocation history (including removed instance IDs).
        availableTypes.filter(::listsForManualAdd)
            .filter { defaults.forModule(it, kind).present }
            .sortedBy { defaults.forModule(it, kind).order }
            .take(MAX_LAYOUT_MODULES)
            .forEach { type -> moduleInstances += createInstance(type, defaults.forModule(type, kind).gridOffset) }
    }

    private fun createInstance(type: ModuleType, gridOffset: GridOffset, restored: WindowOrder? = null): ModuleInstance {
        val instanceNumber = nextInstanceNumber
        if (nextInstanceNumber < Int.MAX_VALUE) nextInstanceNumber++
        // A definition ID may have a ResourceLocation path; instance IDs are opaque, path-free labels.
        val idPrefix = type.stableId.replace('/', '_')
        var id = "$idPrefix-$instanceNumber"
        while (id in savedOrder) {
            id = "${idPrefix.take(90)}-${java.util.UUID.randomUUID()}"
        }
        savedOrder += id
        windows[id] = restored?.let(::restoredOrder) ?: WindowOrder(++lastStack, ++lastTaskbar)
        return applyCreation(createModuleInstance(type, id, instanceNumber, gridOffset))
    }

    private fun applyCreation(instance: ModuleInstance): ModuleInstance = instance.apply {
        val initial = defaults.forModule(type, kind)
        variantId = initial.variantId; size = initial.size; anchor = initial.anchor
        titleDisplay = initial.titleDisplay
        settings = initial.settings
    }

    private fun creationPreview(type: ModuleType): ModuleInstance = applyCreation(createModulePreview(type)).apply {
        gridOffset = defaults.forModule(type, kind).gridOffset
    }

    private fun createInstance(display: ModulePresentation, restored: WindowOrder? = null): ModuleInstance =
        createInstance(display.type, display.position.gridOffset, restored).apply {
            anchor = display.position.anchor
            size = display.size
            variantId = display.variantId
            titleDisplay = display.titleDisplay
        }
}

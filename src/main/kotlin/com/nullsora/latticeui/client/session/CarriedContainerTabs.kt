package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutSession.CarriedLayoutEdit
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.supports

/** A page names an access, not its module, slot index, bank index or position within a group. */
internal data class CarriedPageId(val epoch: Long, val token: Long)

internal const val MAX_CARRIED_TAB_PAGES = 5

internal class CarriedContainerTabs(private val session: LayoutSession) {
    data class Group(val instanceId: String, val pages: List<CarriedPageId>, val current: CarriedPageId)

    sealed interface MoveSource {
        data class Page(val pageId: CarriedPageId) : MoveSource
        data class Module(val instanceId: String) : MoveSource
    }

    sealed interface MoveDestination {
        /** Index is the insertion boundary before the source page is removed. */
        data class Insert(val targetInstanceId: String, val index: Int) : MoveDestination
        data class Place(val left: Double, val top: Double) : MoveDestination
        data object DetachNearby : MoveDestination
    }

    class MovePlan internal constructor(
        internal val owner: CarriedContainerTabs,
        internal val revision: Long,
        internal val originalSource: Group,
        internal val originalTarget: Group?,
        internal val remainingSource: Group?,
        internal val insertedTarget: Group?,
        internal val detachedPage: CarriedPageId?,
        internal val layout: CarriedLayoutEdit,
        val addsTitle: Boolean,
    ) {
        val bounds: UiRect get() = layout.bounds
    }

    private val pages = linkedMapOf<CarriedPageId, State>() // access opening order, never tab order
    private val groupByPage = mutableMapOf<CarriedPageId, String>()
    private val groupByInstance = linkedMapOf<String, Group>()
    var revision: Long = 0
        private set

    init {
        session.carriedDisplayAllowed = { id, variant, size ->
            val group = groupByInstance[id]
            group == null || supportsDisplay(group.pages, variant, size)
        }
    }

    val accesses: Map<CarriedPageId, State> get() = pages.toMap()
    val groups: List<Group> get() = groupByInstance.values.toList()
    val currentAccesses: Map<String, State>
        get() = groupByInstance.values.mapNotNull { group ->
            if (session.isCarriedExpanded(group.instanceId)) group.instanceId to pages.getValue(group.current) else null
        }.toMap()

    fun page(id: CarriedPageId): State? = pages[id]
    fun pageForSource(source: Int): CarriedPageId? = pages.entries.firstOrNull { it.value.sourceInventoryIndex == source }?.key
    fun group(instanceId: String): Group? = groupByInstance[instanceId]
    fun groupForPage(id: CarriedPageId): Group? = groupByPage[id]?.let(::group)

    fun eligibleTokens(includeBackground: Boolean): List<Long> = pages.keys.mapNotNull { id ->
        val group = groupForPage(id) ?: return@mapNotNull null
        id.token.takeIf { (includeBackground || group.current == id) && session.isCarriedExpanded(group.instanceId) }
    }

    fun select(id: CarriedPageId): Boolean {
        val group = groupForPage(id) ?: return false
        if (session.isClosed || !session.isCarriedExpanded(group.instanceId)) return false
        if (group.current != id) {
            groupByInstance[group.instanceId] = group.copy(current = id)
            revision++
        }
        return true
    }

    fun canActivate(grant: State): Boolean =
        !session.isClosed && CarriedPageId(grant.epoch, grant.token) !in pages &&
            (pages.isEmpty() || pages.keys.first().epoch == grant.epoch) &&
            pageForSource(grant.sourceInventoryIndex) == null &&
            (grant.kind != CarriedKind.ENDER || pages.values.none { it.kind == CarriedKind.ENDER })

    fun activate(instanceId: String, grant: State): CarriedPageId? {
        if (!canActivate(grant) || instanceId in groupByInstance ||
            session.captureCarriedContainerPresentation(instanceId)?.type != grant.kind.moduleType()) return null
        val id = CarriedPageId(grant.epoch, grant.token)
        pages[id] = grant
        groupByInstance[instanceId] = Group(instanceId, listOf(id), id)
        groupByPage[id] = instanceId
        revision++
        return id
    }

    fun remove(pageId: CarriedPageId, rememberPosition: Boolean = true): State? {
        val group = groupForPage(pageId) ?: return null
        val grant = pages.remove(pageId) ?: return null
        groupByPage.remove(pageId)
        val remaining = withoutPage(group, pageId)
        if (remaining == null) {
            groupByInstance.remove(group.instanceId)
            session.endCarriedContainer(group.instanceId, rememberPosition)
        } else {
            groupByInstance[group.instanceId] = remaining
        }
        revision++
        return grant
    }

    /**
     * The host owns pointer hit/occlusion and access liveness; this module owns group and
     * geometry legality. Use the same live visibility gate on both preview and release.
     */
    fun previewMove(
        source: MoveSource, destination: MoveDestination, isVisible: (String) -> Boolean = { true },
    ): MovePlan? {
        val from = when (source) {
            is MoveSource.Page -> groupForPage(source.pageId)
            is MoveSource.Module -> group(source.instanceId)
        } ?: return null
        if (!isVisible(from.instanceId)) return null
        val sourceView = session.captureCarriedContainerPresentation(from.instanceId) ?: return null
        return when (destination) {
            is MoveDestination.Insert -> {
                val into = group(destination.targetInstanceId) ?: return null
                if (!isVisible(into.instanceId) || destination.index !in 0..into.pages.size) return null
                val pageId = when (source) {
                    is MoveSource.Page -> source.pageId
                    is MoveSource.Module -> from.pages.singleOrNull()?.takeIf { sourceView.variantId == "untitled" }
                } ?: return null
                if (from.instanceId == into.instanceId) {
                    if (source !is MoveSource.Page || sourceView.variantId != "titled") return null
                    val sourceIndex = from.pages.indexOf(pageId)
                    val index = destination.index - if (sourceIndex < destination.index) 1 else 0
                    val order = (from.pages - pageId).toMutableList().apply { add(index, pageId) }.toList()
                    val layout = session.previewCarriedInsertion(from.instanceId, into.instanceId, "titled", false) ?: return null
                    MovePlan(this, revision, from, null, from.copy(pages = order), null, null, layout, addsTitle = false)
                } else {
                    if (into.pages.size >= MAX_CARRIED_TAB_PAGES || (into.pages + pageId).any { pages[it]?.kind != CarriedKind.SHULKER })
                        return null
                    val targetView = session.captureCarriedContainerPresentation(into.instanceId) ?: return null
                    val insert = if (source is MoveSource.Module) into.pages.size else destination.index
                    val order = into.pages.toMutableList().apply { add(insert, pageId) }.toList()
                    val footprint = ModuleType.CARRIED_SHULKER.variants.firstOrNull { it.stableId == "titled" }
                        ?: return null
                    if (!supportsDisplay(order, "titled", footprint.size)) return null
                    val remaining = withoutPage(from, pageId)
                    val layout = session.previewCarriedInsertion(from.instanceId, into.instanceId, "titled", remaining == null)
                        ?: return null
                    MovePlan(this, revision, from, into, remaining, into.copy(pages = order, current = pageId),
                        null, layout, addsTitle = targetView.variantId != "titled")
                }
            }
            is MoveDestination.Place, MoveDestination.DetachNearby -> {
                val detached = (source as? MoveSource.Page)?.pageId?.takeIf { from.pages.size > 1 }
                if (destination is MoveDestination.DetachNearby && detached == null) return null
                val placement = destination as? MoveDestination.Place
                val layout = session.previewCarriedPlacement(from.instanceId, placement?.left, placement?.top, detached != null)
                    ?: return null
                val remaining = if (detached == null) from else withoutPage(from, detached)
                MovePlan(this, revision, from, null, remaining, null, detached, layout, addsTitle = false)
            }
        }
    }

    /** One synchronous save boundary. No operation in here changes inventory authorization. */
    fun commitMove(
        plan: MovePlan, persist: () -> Boolean, isVisible: (String) -> Boolean = { true },
    ): Boolean {
        if (plan.owner !== this || plan.revision != revision || !session.isCurrent(plan.layout) ||
            !isVisible(plan.originalSource.instanceId) || plan.originalTarget?.let { !isVisible(it.instanceId) } == true)
            return false
        if (!plan.layout.changesGeometry && plan.remainingSource == plan.originalSource && plan.insertedTarget == null)
            return true
        val previousGroups = LinkedHashMap(groupByInstance)
        val committed = session.commitEdit(persist) {
            val placed = session.applyCarriedLayoutEdit(plan.layout) ?: return@commitEdit false
            if (plan.remainingSource == null) groupByInstance.remove(plan.originalSource.instanceId)
            else groupByInstance[plan.remainingSource.instanceId] = plan.remainingSource
            plan.insertedTarget?.let { groupByInstance[it.instanceId] = it }
            plan.detachedPage?.let { groupByInstance[placed] = Group(placed, listOf(it), it) }
            indexGroups()
            true
        }
        if (committed) revision++ else {
            groupByInstance.clear()
            groupByInstance.putAll(previousGroups)
            indexGroups()
        }
        return committed
    }

    private fun indexGroups() {
        groupByPage.clear()
        groupByInstance.values.forEach { group -> group.pages.forEach { groupByPage[it] = group.instanceId } }
    }

    private fun supportsDisplay(members: List<CarriedPageId>, variant: String?, size: ModuleSize): Boolean =
        (members.size <= 1 || variant == "titled") &&
            members.all { id ->
                pages[id]?.kind?.moduleType()?.variants?.any { it.stableId == variant && it.supports(size) } == true
            }

    private fun withoutPage(group: Group, pageId: CarriedPageId): Group? {
        val index = group.pages.indexOf(pageId)
        val remaining = group.pages - pageId
        if (remaining.isEmpty()) return null
        return group.copy(
            pages = remaining,
            current = if (group.current == pageId) remaining[minOf(index, remaining.lastIndex)] else group.current,
        )
    }
}

internal fun CarriedKind.moduleType(): ModuleType = when (this) {
    CarriedKind.SHULKER -> ModuleType.CARRIED_SHULKER
    CarriedKind.ENDER -> ModuleType.CARRIED_ENDER
}

package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutSession.CarriedLayoutEdit
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.client.storage.layout.MAX_CARRIED_TAB_PAGES
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.supports
import net.minecraft.world.item.ItemStack

/** A page names an access, not its module, slot index, bank index or position within a group. */
internal data class CarriedPageId(val epoch: Long, val token: Long)

internal class CarriedContainerTabs(private val session: LayoutSession) {
    data class Group(val instanceId: String, val pages: List<CarriedPageId>, val current: CarriedPageId)

    /** Client-only appearance of the source matched when this access was placed. */
    data class Page(val access: State, val sourceAppearance: ItemStack?) {
        val id = CarriedPageId(access.epoch, access.token)
    }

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

    private val pages = linkedMapOf<CarriedPageId, Page>() // access opening order, never tab order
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

    val accesses: Map<CarriedPageId, State> get() = pages.mapValues { it.value.access }
    val groups: List<Group> get() = groupByInstance.values.toList()
    val currentAccesses: Map<String, State>
        get() = groupByInstance.values.mapNotNull { group ->
            if (session.isCarriedExpanded(group.instanceId)) group.instanceId to pages.getValue(group.current).access else null
        }.toMap()

    fun page(id: CarriedPageId): State? = pages[id]?.access
    fun sourceAppearance(id: CarriedPageId): ItemStack? = pages[id]?.sourceAppearance
    fun pageForSource(source: Int): CarriedPageId? =
        pages.entries.firstOrNull { it.value.access.sourceInventoryIndex == source }?.key
    fun group(instanceId: String): Group? = groupByInstance[instanceId]
    fun groupForPage(id: CarriedPageId): Group? = groupByPage[id]?.let(::group)

    fun eligibleTokens(includeBackground: Boolean): List<Long> = pages.keys.mapNotNull { id ->
        val group = groupForPage(id) ?: return@mapNotNull null
        id.token.takeIf { (includeBackground || group.current == id) && session.isCarriedExpanded(group.instanceId) }
    }

    fun select(id: CarriedPageId, persist: () -> Boolean): Boolean {
        val group = groupForPage(id) ?: return false
        if (session.isClosed || !session.isCarriedExpanded(group.instanceId)) return false
        if (group.current != id) {
            groupByInstance[group.instanceId] = group.copy(current = id)
            if (!persist()) {
                groupByInstance[group.instanceId] = group
                return false
            }
            revision++
        }
        return true
    }

    fun canActivate(grant: State): Boolean =
        !session.isClosed && CarriedPageId(grant.epoch, grant.token) !in pages &&
            (pages.isEmpty() || pages.keys.first().epoch == grant.epoch) &&
            pageForSource(grant.sourceInventoryIndex) == null &&
            (grant.kind != CarriedKind.ENDER || pages.values.none { it.access.kind == CarriedKind.ENDER })

    fun activate(instanceId: String, grant: State, sourceAppearance: ItemStack? = null): CarriedPageId? {
        if (!canActivate(grant) || instanceId in groupByInstance ||
            session.captureCarriedContainerPresentation(instanceId)?.type != grant.kind.moduleType()) return null
        return bindGroup(instanceId, listOf(Page(grant, sourceAppearance)), grant.sourceInventoryIndex).current
    }

    /** Try each matching group once, without moving old modules or publishing independent fallback boxes. */
    fun restore(records: List<CarriedGroupPresentation>, candidates: List<Page>, noRoom: () -> Unit): List<State> {
        val pagesBySource = candidates.associateBy { it.access.sourceInventoryIndex }
        val recordsBySource = records.filter { it.validMembers() }
            .flatMap { group -> group.sources.map { it to group } }.toMap()
        val restored = mutableSetOf<CarriedPageId>()
        for (record in candidates.mapNotNull { recordsBySource[it.access.sourceInventoryIndex] }.distinct()) {
            val display = record.presentation
            val variant = display.type.variants.firstOrNull { it.stableId == display.variantId } ?: continue
            val group = record.retaining { source ->
                pagesBySource[source]?.access?.let { grant ->
                    grant.kind.moduleType() == display.type && canActivate(grant) &&
                        supportsDisplay(grant, display.variantId, variant.size)
                } == true
            } ?: continue
            val placement = session.planCarriedContainerRestore(display)
            val view = placement?.let(session::activateCarriedContainer)
            if (view == null) {
                noRoom()
                continue
            }
            restored += bindGroup(view.instanceId, group.sources.map(pagesBySource::getValue), group.selectedSource).pages
        }
        // Registration above follows layout priority and tab order, not bank opening order.
        // Append the new grants in their original catalog order for native batch operations.
        val ordered = candidates.filter { it.id in restored }
        restored.forEach(pages::remove)
        ordered.forEach { pages[it.id] = it }
        return ordered.map(Page::access)
    }

    private fun bindGroup(instanceId: String, members: List<Page>, selectedSource: Int): Group {
        val ids = members.map { page ->
            pages[page.id] = page
            groupByPage[page.id] = instanceId
            page.id
        }
        val group = Group(instanceId, ids, ids[members.indexOfFirst { it.access.sourceInventoryIndex == selectedSource }])
        groupByInstance[instanceId] = group
        revision++
        return group
    }

    fun remove(pageId: CarriedPageId, rememberPosition: Boolean = true): State? {
        val group = groupForPage(pageId) ?: return null
        val grant = pages.remove(pageId)?.access ?: return null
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
                    if (into.pages.size >= MAX_CARRIED_TAB_PAGES || (into.pages + pageId).any { page(it)?.kind != CarriedKind.SHULKER })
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
            members.all { id -> page(id)?.let { supportsDisplay(it, variant, size) } == true }

    private fun supportsDisplay(grant: State, variant: String?, size: ModuleSize): Boolean =
        grant.kind.moduleType().variants.any { it.stableId == variant && it.supports(size) }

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

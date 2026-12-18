package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.api.client.carried.ClientCarriedContainers
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutSession.CarriedLayoutEdit
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.client.storage.layout.MAX_CARRIED_TAB_PAGES
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedDescriptor
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_EXTENSION_SLOTS
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.sizeForSwitch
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

    data class Viewport(val descriptor: CarriedDescriptor, val generation: Long,
        val total: Int, val upgradeSlots: Int, val row: Int = 0) {
        fun grid(size: ModuleSize) = CarriedGrid(size)
        fun maxRow(size: ModuleSize) = grid(size).maxRow(total)
        fun fits(size: ModuleSize) = grid(size).fits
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
    private val pageBySource = mutableMapOf<SourceAddress, CarriedPageId>()
    private var accessSnapshot: Map<CarriedPageId, State>? = null
    private val groupByPage = mutableMapOf<CarriedPageId, String>()
    private val groupByInstance = linkedMapOf<String, Group>()
    private val viewports = mutableMapOf<CarriedPageId, Viewport>()
    private val unavailableViewports = mutableSetOf<CarriedPageId>()
    var revision: Long = 0
        private set
    var displayRevision: Long = 0
        private set

    init {
        session.carriedDisplayAllowed = { id, variant, size, titleDisplay ->
            val group = groupByInstance[id]
            group == null || (group.pages.size <= 1 || titleDisplay == ModuleTitleDisplay.ALWAYS) &&
                supportsDisplay(group.pages, variant, size)
        }
    }

    /** Includes minimized and tentative pages. Retirement may remove pages while traversing this snapshot. */
    val accesses: Map<CarriedPageId, State>
        get() = accessSnapshot ?: pages.mapValues { it.value.access }.also { accessSnapshot = it }
    val sources: Set<SourceAddress> get() = pageBySource.keys
    val groups: List<Group> get() = groupByInstance.values.toList()
    val currentAccesses: Map<String, State>
        get() = groupByInstance.values.mapNotNull { group ->
            if (session.isModuleExpanded(group.instanceId)) group.instanceId to pages.getValue(group.current).access else null
        }.toMap()

    fun page(id: CarriedPageId): State? = pages[id]?.access
    fun sourceAppearance(id: CarriedPageId): ItemStack? = pages[id]?.sourceAppearance
    fun pageForSource(source: SourceAddress): CarriedPageId? = pageBySource[source]
    fun group(instanceId: String): Group? = groupByInstance[instanceId]
    fun groupForPage(id: CarriedPageId): Group? = groupByPage[id]?.let(::group)
    fun viewport(id: CarriedPageId): Viewport? {
        val group = groupForPage(id) ?: return null
        if (group.current != id || id in unavailableViewports || !session.isCarriedExpanded(group.instanceId)) return null
        val size = session.captureModulePresentation(group.instanceId)?.size ?: return null
        val view = viewports[id]?.takeIf { it.fits(size) } ?: return null
        val row = view.row.coerceAtMost(view.maxRow(size))
        return if (row == view.row) view else view.copy(row = row).also { viewports[id] = it }
    }

    /** Scope is captured per action, never used as the full ready-token authorization set. */
    fun eligibleTokens(includeBackground: Boolean, valid: (State) -> Boolean = { true }): List<Long> =
        pages.mapNotNull { (id, page) ->
            val group = groupForPage(id) ?: return@mapNotNull null
            id.token.takeIf { (includeBackground || group.current == id) &&
                session.isModuleExpanded(group.instanceId) && valid(page.access) }
        }

    /** The shortcut restores the window and changes its selection in the same sidecar write. */
    fun restoreAndSelect(id: CarriedPageId, persist: () -> Boolean): Boolean {
        val group = groupForPage(id) ?: return false
        val restored = session.commitEdit(persist) {
            if (!session.restoreModule(group.instanceId)) return@commitEdit false
            groupByInstance[group.instanceId] = group.copy(current = id)
            true
        }
        if (!restored) groupByInstance[group.instanceId] = group
        else if (group.current != id) {
            resetViewport(id)
            organizationChanged()
        }
        return restored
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
            resetViewport(id)
            organizationChanged()
        }
        return true
    }

    fun canActivate(grant: State): Boolean =
        !session.isClosed && CarriedPageId(grant.epoch, grant.token) !in pages &&
            (pages.isEmpty() || pages.keys.first().epoch == grant.epoch) &&
            pageForSource(grant.source) == null &&
            typeFor(grant)?.let { !it.singleton || pages.values.none { page -> typeFor(page.access) == it } } == true

    fun activate(instanceId: String, grant: State, sourceAppearance: ItemStack? = null): CarriedPageId? {
        if (!session.isModuleExpanded(instanceId)) return null
        val display = session.captureCarriedContainerPresentation(instanceId) ?: return null
        if (!canActivate(grant) || instanceId in groupByInstance || display.type != typeFor(grant) ||
            !supportsDisplay(grant, display.variantId, display.size)) return null
        return bindGroup(instanceId, listOf(Page(grant, sourceAppearance)), grant.source).current
    }

    /** Try each matching group once, without moving old modules or publishing independent fallback boxes. */
    fun restore(records: List<CarriedGroupPresentation>, candidates: List<Page>, noRoom: () -> Unit): List<State> {
        val pagesBySource = candidates.associateBy { it.access.source }
        val recordsBySource = records.filter { it.validMembers() }
            .flatMap { group -> group.sources.map { it to group } }.toMap()
        val restored = mutableSetOf<CarriedPageId>()
        for (record in candidates.mapNotNull { recordsBySource[it.access.source] }.distinct()) {
            val display = record.presentation
            fun eligible(source: SourceAddress): State? = pagesBySource[source]?.access?.takeIf { grant ->
                typeFor(grant) == display.type && canActivate(grant) && supportsDisplay(grant, display.variantId, display.size)
            }
            val seed = eligible(record.selectedSource) ?: record.sources.firstNotNullOfOrNull(::eligible) ?: continue
            val group = record.retaining { source -> eligible(source)?.sameFamily(seed) == true } ?: continue
            val view = if (group.minimizedOrder > 0) {
                session.activateMinimizedCarriedContainer(display, group.minimizedOrder)
            } else session.planCarriedContainerRestore(display)?.let(session::activateCarriedContainer)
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
        accessSnapshot = null
        return ordered.map(Page::access)
    }

    private fun bindGroup(instanceId: String, members: List<Page>, selectedSource: SourceAddress): Group {
        accessSnapshot = null
        val ids = members.map { page ->
            pages[page.id] = page
            pageBySource[page.access.source] = page.id
            groupByPage[page.id] = instanceId
            page.id
        }
        val group = Group(instanceId, ids, ids[members.indexOfFirst { it.access.source == selectedSource }])
        groupByInstance[instanceId] = group
        organizationChanged()
        return group
    }

    fun remove(pageId: CarriedPageId, rememberPosition: Boolean = true): State? {
        val group = groupForPage(pageId) ?: return null
        val grant = pages.remove(pageId)?.access ?: return null
        accessSnapshot = null
        pageBySource.remove(grant.source)
        groupByPage.remove(pageId)
        viewports.remove(pageId)
        unavailableViewports.remove(pageId)
        val remaining = withoutPage(group, pageId)
        if (remaining == null) {
            groupByInstance.remove(group.instanceId)
            session.endCarriedContainer(group.instanceId, rememberPosition)
        } else {
            groupByInstance[group.instanceId] = remaining
            if (group.current != remaining.current) resetViewport(remaining.current)
        }
        organizationChanged()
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
        if (!session.isCarriedExpanded(from.instanceId)) return null
        return when (destination) {
            is MoveDestination.Insert -> {
                val into = group(destination.targetInstanceId) ?: return null
                if (!isVisible(into.instanceId) || destination.index !in 0..into.pages.size) return null
                val pageId = (source as? MoveSource.Page)?.pageId ?: return null
                if (from.instanceId == into.instanceId) {
                    if (from.pages.size < 2) return null
                    val sourceIndex = from.pages.indexOf(pageId)
                    val index = destination.index - if (sourceIndex < destination.index) 1 else 0
                    val order = (from.pages - pageId).toMutableList().apply { add(index, pageId) }.toList()
                    val layout = session.previewCarriedInsertion(from.instanceId, into.instanceId, ModuleTitleDisplay.ALWAYS, false)
                        ?: return null
                    MovePlan(this, revision, from, null, from.copy(pages = order), null, null, layout, addsTitle = false)
                } else {
                    val moving = page(pageId) ?: return null
                    if (into.pages.size >= MAX_CARRIED_TAB_PAGES ||
                        into.pages.any { candidate -> page(candidate)?.sameFamily(moving) != true }) return null
                    val target = session.captureModulePresentation(into.instanceId) ?: return null
                    if (target.type != typeFor(moving)) return null
                    val order = into.pages.toMutableList().apply { add(destination.index, pageId) }.toList()
                    if (!supportsDisplay(order, target.variantId, target.size)) return null
                    val remaining = withoutPage(from, pageId)
                    val layout = session.previewCarriedInsertion(from.instanceId, into.instanceId, ModuleTitleDisplay.ALWAYS, remaining == null)
                        ?: return null
                    MovePlan(this, revision, from, into, remaining, into.copy(pages = order, current = pageId),
                        null, layout, addsTitle = target.titleDisplay != ModuleTitleDisplay.ALWAYS)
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
        if (committed) {
            groupByInstance.values.forEach { new ->
                if (previousGroups[new.instanceId]?.current != new.current) resetViewport(new.current)
            }
            organizationChanged()
        } else {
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
        members.all { id -> page(id)?.let {
            (it.kind != CarriedKind.EXTENSION || id in viewports && id !in unavailableViewports) &&
                supportsDisplay(it, variant, size)
        } == true }

    internal fun typeFor(grant: State): ModuleType? = when (grant.kind) {
        CarriedKind.SHULKER -> ModuleType.CARRIED_SHULKER
        CarriedKind.ENDER -> ModuleType.CARRIED_ENDER
        CarriedKind.EXTENSION -> grant.descriptor?.let { ClientCarriedContainers.binding(it.family) }
            ?.let { session.carriedType(it.moduleType) }
    }

    internal fun supportsDisplay(grant: State, variant: String?, size: ModuleSize): Boolean {
        val type = typeFor(grant) ?: return false
        if (!type.supports(session.kind, variant, size)) return false
        if (grant.kind != CarriedKind.EXTENSION) return true
        val live = viewports[CarriedPageId(grant.epoch, grant.token)]
        val descriptor = live?.descriptor ?: grant.descriptor ?: return false
        val presentation = ClientCarriedContainers.binding(descriptor.family)?.presentations?.get(descriptor.presentation)
        return presentation != null && variant in presentation.variants && live?.fits(size) != false
    }

    /** Applies one qualified bank generation; a detached page keeps its access and opening order. */
    fun updateViewport(
        id: CarriedPageId, descriptor: CarriedDescriptor, generation: Long, total: Int, upgradeSlots: Int,
        unplaceable: () -> Unit = {},
    ): Boolean {
        val grant = page(id) ?: return false
        val group = groupForPage(id) ?: return false
        if (grant.kind != CarriedKind.EXTENSION || descriptor.family != grant.descriptor?.family || generation <= 0) return false
        if (total !in 0..MAX_CARRIED_EXTENSION_SLOTS ||
            upgradeSlots !in 0..MAX_CARRIED_EXTENSION_SLOTS || total + upgradeSlots > MAX_CARRIED_EXTENSION_SLOTS) return false
        val previous = viewports[id]
        val next = Viewport(descriptor, generation, total, upgradeSlots, previous?.row ?: 0)
        if (previous != null && (generation < previous.generation ||
                generation == previous.generation && (next != previous || id in unavailableViewports))) return false
        val wasUnavailable = unavailableViewports.remove(id)
        viewports[id] = next
        val display = session.captureModulePresentation(group.instanceId) ?: return false
        if (supportsDisplay(grant, display.variantId, display.size)) {
            viewports[id] = next.copy(row = next.row.coerceAtMost(next.maxRow(display.size)))
            if (next != previous || wasUnavailable) revision++
            return true
        }
        val candidates = display.type.variantsFor(session.kind).flatMap { variant ->
            val preferred = variant.sizeForSwitch(display.size)
            listOf(preferred, variant.size, variant.minSize).distinct().filter { supportsDisplay(grant, variant.stableId, it) }
                .map { variant.stableId to it }
        }
        val remaining = withoutPage(group, id)
        val placed = session.relocateCarriedPage(group.instanceId, remaining != null, candidates)
        if (placed == null) {
            revision++
            unplaceable()
            return false
        }
        if (remaining != null) {
            groupByInstance[group.instanceId] = remaining
            if (remaining.current != group.current) resetViewport(remaining.current)
        }
        groupByInstance[placed] = Group(placed, listOf(id), id)
        groupByPage[id] = placed
        resetViewport(id)
        organizationChanged()
        return true
    }

    fun scroll(instanceId: String, amount: Double, busy: Boolean): Boolean {
        if (busy || session.mode != com.nullsora.latticeui.layout.LayoutMode.USE ||
            !session.isCarriedExpanded(instanceId) || !amount.isFinite() || amount == 0.0) return false
        val page = group(instanceId)?.current ?: return false
        val view = viewport(page) ?: return false
        val size = session.captureModulePresentation(instanceId)?.size ?: return false
        val steps = kotlin.math.ceil(kotlin.math.abs(amount)).coerceAtMost(MAX_CARRIED_EXTENSION_SLOTS.toDouble()).toInt()
        val row = (view.row + if (amount < 0) steps else -steps).coerceIn(0, view.maxRow(size))
        if (row == view.row) return false
        viewports[page] = view.copy(row = row)
        return true
    }

    fun markViewportUnavailable(id: CarriedPageId) {
        if (id in viewports && unavailableViewports.add(id)) revision++
    }

    private fun resetViewport(id: CarriedPageId) {
        viewports[id]?.let { viewports[id] = it.copy(row = 0) }
    }

    private fun organizationChanged() {
        revision++
        displayRevision++
    }

    private fun State.sameFamily(other: State): Boolean = kind == other.kind &&
        (kind != CarriedKind.EXTENSION || descriptor?.family == other.descriptor?.family)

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

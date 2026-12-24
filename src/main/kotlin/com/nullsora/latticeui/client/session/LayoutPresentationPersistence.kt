package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.layout.PositionPools
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.ModulePresentation
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.SavedModule
import com.nullsora.latticeui.layout.WindowOrder
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.SourceAddress
import java.util.UUID

/** One layout/player's display records. Hosts retain bindings and all access/visibility gates.
 * Capture uses committed layout geometry, independently of live property-edit authorization. */
internal class LayoutPresentationPersistence(
    private val session: LayoutSession,
    private val store: () -> LayoutStore?,
    private val tabs: CarriedContainerTabs,
    // Called only after the store's joint layout/display replacement has committed.
    private val replaceActivities: () -> Unit = {},
    private val canSavePage: (CarriedAccessModel.State) -> Boolean = { true },
) {
    private var records = store()?.carriedContainerPresentations(session).orEmpty()
    val presentations: List<CarriedGroupPresentation>
        get() {
            synchronizeReset()
            return records
        }
    fun groupForSource(source: SourceAddress): CarriedGroupPresentation? = presentations.firstOrNull { source in it.sources }
    fun presentation(source: SourceAddress): CarriedContainerPresentation? {
        // Retirement asks for this display before removing the page binding. Exit may be
        // deferred until after *all* bindings and their module instances have gone away.
        stageWindowOrders()
        return groupForSource(source)?.presentation
    }
    private var savedPresentations = records
    private var recordResetRevision = session.restoreResetRevision
    var savedRevision = session.layoutRevision
        private set
    private data class BaseState(val modules: List<SavedModule>, val pools: PositionPools, val minimized: Map<String, Long>,
        val windows: Map<String, WindowOrder>)
    private fun baseState(): BaseState {
        val modules = session.savedModules()
        return BaseState(modules, session.positionPools,
            session.minimizedModuleViews.filterNot { it.type.isCarried }.associate { it.instanceId to it.minimizedOrder },
            modules.associate { it.instanceId to session.windowOrder(it.instanceId) })
    }
    private var savedBase = baseState()
    private var savedBaseRevision = session.layoutRevision
    private var stagedWindowRevision = session.windowRevision
    private var savedWindowRevision = session.windowRevision
    private var savedResetRevision = session.restoreResetRevision
    private data class PendingState(val base: BaseState, val resetRevision: Long,
        val presentations: List<CarriedGroupPresentation>)
    private fun pendingState() = PendingState(baseState(), session.restoreResetRevision, presentations)
    private var failedPassiveState: PendingState? = null

    /** Only update existing records. Neither a tentative Open nor an expired page can enter
     * the catalog through activation. Geometry, tab selection and authorization are separate. */
    private fun stageWindowOrders() {
        if (stagedWindowRevision == session.windowRevision) return
        records = presentations.map { record ->
            val group = record.sources.firstNotNullOfOrNull { source ->
                tabs.pageForSource(source)?.let(tabs::groupForPage)
            } ?: return@map record
            val instance = session.instanceById(group.instanceId) ?: return@map record
            if (instance.type != record.presentation.type) return@map record
            val order = session.windowOrder(group.instanceId)
            if (record.presentation.window == order) record
            else record.copy(presentation = record.presentation.copy(window = order))
        }
        stagedWindowRevision = session.windowRevision
    }

    /** Publish only the baselines covered by the successful write. A display-only edit must
     * neither flush nor acknowledge an unrelated layout change (and vice versa). */
    private fun commit(
        base: BaseState? = null,
        groups: List<CarriedGroupPresentation>? = null,
        closed: Pair<ModuleType, ModulePresentation?>? = null,
        replacement: Boolean = false,
    ): Boolean {
        val destination = store() ?: return false
        if (base != null && base.minimized != savedBase.minimized && !destination.hasPlayerRecords(session)) return false
        val saved = when {
            replacement -> destination.commitReplacement(session, requireNotNull(groups))
            closed != null -> destination.saveRecentlyClosed(session, closed.first, closed.second,
                groups ?: destination.carriedContainerPresentations(session), commitLayout = base != null)
            base != null -> destination.saveLayout(session, groups)
            else -> destination.saveCarriedContainerPresentationsEdit(session, requireNotNull(groups))
        }
        if (!saved) return false
        if (base != null) {
            savedBase = base
            savedBaseRevision = session.layoutRevision
        }
        if (groups != null) {
            records = groups
            savedPresentations = groups
        }
        if (replacement) savedResetRevision = session.restoreResetRevision
        savedRevision = session.layoutRevision
        failedPassiveState = null
        return true
    }

    /** Called inside LayoutSession.commitEdit, after candidate geometry has been validated. */
    fun saveTarget(id: String): Boolean {
        val target = session.instanceById(id) ?: return false
        if (!session.isOpenWindow(id)) return false
        if (!target.type.isCarried) return commit(base = baseState())
        val group = tabs.group(id) ?: return false
        if (group.pages.any { tabs.page(it)?.let(canSavePage) != true }) return false
        val candidate = capture(group) ?: return false
        return commit(groups = merge(listOf(candidate)))
    }

    /** Save the candidate created by CarriedContainerTabs.commitMove; false rolls back live organization. */
    fun saveCarriedTabEdit(): Boolean {
        val changed = tabs.groups.filter { group -> group.pages.all { tabs.page(it)?.let(canSavePage) == true } }
            .mapNotNull(::capture)
        return commit(groups = merge(changed))
    }

    private fun capture(group: CarriedContainerTabs.Group): CarriedGroupPresentation? {
        val display = session.captureCarriedContainerPresentation(group.instanceId) ?: return null
        val sources = group.pages.map { tabs.page(it)?.source ?: return null }
        val selected = tabs.page(group.current)?.source ?: return null
        val order = session.instanceById(group.instanceId)?.minimizedOrder ?: return null
        return CarriedGroupPresentation(sources, selected, display, order).takeIf { it.validMembers() }
    }

    fun recentlyClosed(type: ModuleType): ModulePresentation? = store()?.recentlyClosed(session, type)

    /** The management action is discrete; it leaves no layout edit mode behind. */
    fun addModule(type: ModuleType): ModuleView? {
        val destination = store() ?: return null
        val preference = destination.recentlyClosed(session, type)
        var added: ModuleView? = null
        val saved = session.commitEdit(persist = {
            commit(base = baseState(), closed = preference?.let { type to null })
        }) {
            added = session.addModule(type, preference)
            added != null
        }
        if (!saved) return null
        return added
    }

    /** The caller owns input gates and must synchronously retire the exact group without remembering
     * idle position or server restore intent. A rejected disk write cannot resurrect its pages. */
    fun closeModule(id: String, endCarried: (String) -> Unit): Boolean {
        if (session.isClosed) return false
        val target = session.instanceById(id) ?: return false
        if (!session.isOpenWindow(id)) return false
        val display = session.captureModulePresentation(id) ?: return false
        if (!target.type.isCarried) {
            return session.commitEdit({
                commit(base = baseState(), closed = target.type to display)
            }) { session.closeModule(id) }
        }
        val group = tabs.group(id) ?: return false
        val sources = group.pages.map { tabs.page(it)?.source ?: return false }.toSet()
        endCarried(id)
        if (tabs.group(id) != null || session.instanceById(id) != null) return false
        records = presentations.mapNotNull { it.retaining { source -> source !in sources } }
        if (!commit(groups = records, closed = target.type to display)) {
            failedPassiveState = pendingState()
            return false
        }
        return true
    }

    /** Replace affected records, preserving dormant members not involved in this edit or Open. */
    private fun merge(updated: List<CarriedGroupPresentation>): List<CarriedGroupPresentation> {
        val bySource = updated.flatMap { group -> group.sources.map { it to group } }.toMap()
        val claimedOrders = updated.mapTo(hashSetOf()) { it.minimizedOrder }
        val replacesEnder = updated.any { it.presentation.type == ModuleType.CARRIED_ENDER }
        return buildSet {
            for (old in presentations) {
                if (!replacesEnder || old.presentation.type != ModuleType.CARRIED_ENDER) {
                    old.retaining { it !in bySource }?.let { remaining ->
                        // A partially reauthorized group owns its old order only once.
                        val split = remaining !== old
                        add(remaining.copy(
                            minimizedOrder = if (remaining.minimizedOrder in claimedOrders) 0 else remaining.minimizedOrder,
                            presentation = if (split) remaining.presentation.copy(window = null) else remaining.presentation,
                        ))
                    }
                }
                old.sources.mapNotNullTo(this) { bySource[it] }
            }
            addAll(updated)
        }.toList()
    }

    /** Once an Open has passed final owner and source checks, remember it as its own group. */
    fun rememberOpen(grant: CarriedAccessModel.State): Boolean {
        val page = CarriedPageId(grant.epoch, grant.token)
        if (tabs.page(page) !== grant) return false
        val record = tabs.groupForPage(page)?.let(::capture) ?: return false
        records = merge(listOf(record))
        return persistPresentations()
    }

    /** Preferred manual Open only, after its Ready bank stock has been applied by the owner.
     * Replace the separate restore group and consume the preference in the same sidecar write. */
    fun settlePreferredOpen(grant: CarriedAccessModel.State, preference: ModulePresentation): Boolean {
        val destination = store() ?: return false
        val type = tabs.typeFor(grant) ?: return false
        if (destination.recentlyClosed(session, type) != preference) return false
        val page = CarriedPageId(grant.epoch, grant.token)
        if (tabs.page(page) !== grant) return false
        val record = tabs.groupForPage(page)?.let(::capture) ?: return false
        val candidate = merge(listOf(record))
        return commit(groups = candidate, closed = type to null)
    }

    /** Only a settled, owned batch may prune the catalog. Never reconstruct it from unaccepted pages. */
    fun finishRestore(acceptedSources: Set<SourceAddress>): Boolean {
        records = presentations.mapNotNull { it.retaining(acceptedSources::contains) }
        return persistPresentations()
    }

    fun clearPresentations() {
        synchronizeReset()
        records = emptyList()
    }

    /** Structural actions use the validated pre-edit identity, including after removal/minimization. */
    fun saveModuleAction(target: ModuleView): Boolean {
        if (target.type.isCarried) return saveTarget(target.instanceId)
        val current = session.instanceById(target.instanceId)
        if (current != null && target.type != current.type) return false
        return commit(base = baseState())
    }

    private fun synchronizeReset() {
        if (recordResetRevision == session.restoreResetRevision) return
        records = emptyList()
        recordResetRevision = session.restoreResetRevision
    }

    /** Geometry can retire a source during resize/render. Revoke its record immediately, but
     * leave file IO to the host's safe tick, explicit save or exit boundary. */
    fun forgetPresentation(source: SourceAddress) {
        records = presentations.mapNotNull { it.retaining { member -> member != source } }
    }

    /** Authoritative shape changes cannot be rolled back on disk failure. Stage the two affected groups. */
    fun rememberReshaped(vararg ids: String) {
        val updated = ids.distinct().mapNotNull(tabs::group).mapNotNull(::capture)
        if (updated.isNotEmpty()) records = merge(updated)
    }

    private fun persistPresentations(): Boolean {
        val snapshot = presentations
        if (snapshot == savedPresentations) return true
        if (!commit(groups = snapshot)) {
            failedPassiveState = pendingState()
            return false
        }
        return true
    }

    fun resetLayout(): Boolean {
        if (store()?.resetLayout(session) != true) return false
        replacementSaved()
        return true
    }

    private fun replacementSaved() {
        records = emptyList()
        recordResetRevision = session.restoreResetRevision
        savedPresentations = emptyList()
        savedRevision = session.layoutRevision
        savedBase = baseState()
        savedBaseRevision = session.layoutRevision
        savedWindowRevision = session.windowRevision
        stagedWindowRevision = session.windowRevision
        savedResetRevision = session.restoreResetRevision
        failedPassiveState = null
        replaceActivities()
    }

    fun importLayout(name: String): LayoutTransferResult {
        val result = store()?.importLayout(session, name) ?: LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION)
        if (result is LayoutTransferResult.Imported) replacementSaved()
        return result
    }

    /** Safe host tick or explicit event only, never widget rebuilding or rendering. A failed unchanged state is
     * not retried every tick; explicit property edits and exit remain independently retryable. */
    fun savePending(): Boolean = persistPending(Boundary.TICK)

    /** The host has already revoked access. Report a failed write without rolling back live state;
     * a clean no-op is success, and a new explicit action may retry an earlier failed candidate. */
    fun saveAfterCarriedAction(): Boolean = persistPending(Boundary.ACTION)

    /** Exit always verifies the base and retries a failed candidate, without reviving retired access. */
    fun saveOnExit(): Boolean = persistPending(Boundary.EXIT)

    private enum class Boundary { TICK, ACTION, EXIT }

    private fun persistPending(boundary: Boundary): Boolean {
        if (boundary != Boundary.EXIT && session.hasInputConsumption) return false
        synchronizeReset()
        stageWindowOrders()
        val replacing = session.restoreResetRevision != savedResetRevision
        val saveGroups = replacing || records != savedPresentations
        // In the steady state a host tick needs no allocation or traversal of the base layout.
        if (boundary == Boundary.TICK && !saveGroups && session.layoutRevision == savedBaseRevision &&
            session.windowRevision == savedWindowRevision) return false
        val pending = pendingState()
        savedWindowRevision = session.windowRevision
        val saveBase = replacing || boundary == Boundary.EXIT || pending.base != savedBase
        if (!saveBase) savedBaseRevision = session.layoutRevision
        if (!saveBase && !saveGroups) return boundary != Boundary.TICK
        if (boundary == Boundary.TICK && pending == failedPassiveState) return false
        val saved = when {
            replacing -> commit(pending.base, pending.presentations, replacement = true)
            // An irrevocable retirement has independent cleanup and idle-position destinations.
            // On exit try both even when one is unavailable. Base/taskbar changes stay joint in LayoutStore.
            boundary == Boundary.EXIT && pending.base.windows == savedBase.windows -> {
                val displaysSaved = !saveGroups || commit(groups = pending.presentations)
                commit(base = pending.base) && displaysSaved
            }
            else -> commit(pending.base.takeIf { saveBase }, pending.presentations.takeIf { saveGroups })
        }
        if (saved) return true
        failedPassiveState = pending
        return false
    }

    companion object {
        /** The same one-shot exit settlement is used with or without a replacement layout. */
        fun settleExits(exiting: List<LayoutPresentationPersistence>) {
            exiting.forEach { it.saveOnExit() }
        }

        fun openAfterExits(exiting: List<LayoutPresentationPersistence>, store: LayoutStore?, scope: LayoutScope?,
            kind: LayoutKind, playerId: UUID?, availableTypes: List<ModuleType> = ModuleType.entries,
            measurement: com.nullsora.latticeui.layout.LayoutMeasurementPolicy = com.nullsora.latticeui.layout.LayoutMeasurementPolicy.NONE,
            defaults: com.nullsora.latticeui.layout.ModuleDefaults = com.nullsora.latticeui.layout.ModuleDefaults.AUTHOR): LayoutSession {
            // Do not capture file baselines while a predecessor can still save either file.
            // Failure is a completed best-effort attempt too; the replacement loads its actual result.
            settleExits(exiting)
            return if (store != null && scope != null) store.open(scope, kind, availableTypes, playerId)
                else LayoutSession(kind, availableTypes, measurement, defaults)
        }
    }
}

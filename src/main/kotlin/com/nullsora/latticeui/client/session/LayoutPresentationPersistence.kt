package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.layout.CarriedContainerPosition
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
    fun presentation(source: SourceAddress): CarriedContainerPresentation? = groupForSource(source)?.presentation
    private var savedPresentations = records
    private var recordResetRevision = session.restoreResetRevision
    var savedRevision = session.layoutRevision
        private set
    private data class BaseState(val modules: List<SavedModule>, val shulkers: List<CarriedContainerPosition>, val ender: CarriedContainerPosition?)
    private fun baseState() = BaseState(session.savedModules(), session.shulkerPositions, session.enderPosition)
    private var savedBase = baseState()
    private var savedResetRevision = session.restoreResetRevision
    private data class PendingState(val base: BaseState, val resetRevision: Long,
        val presentations: List<CarriedGroupPresentation>)
    private fun pendingState() = PendingState(baseState(), session.restoreResetRevision, presentations)
    private var failedPassiveState: PendingState? = null

    /** Called inside LayoutSession.commitEdit, after candidate geometry has been validated. */
    fun saveTarget(id: String): Boolean {
        val target = session.visibleModuleViews.firstOrNull { it.instanceId == id && !it.isTemporarilyCollapsed } ?: return false
        val saved = if (!target.type.isCarried) store()?.saveEdit(session) == true else {
            val group = tabs.group(id) ?: return false
            if (group.pages.any { tabs.page(it)?.let(canSavePage) != true }) return false
            val candidate = capture(group) ?: return false
            saveRecordEdit(merge(listOf(candidate)))
        }
        if (saved) {
            savedRevision = session.layoutRevision
            if (!target.type.isCarried) savedBase = baseState()
            failedPassiveState = null
        }
        return saved
    }

    /** Save the candidate created by CarriedContainerTabs.commitMove; false rolls back live organization. */
    fun saveCarriedTabEdit(): Boolean {
        val changed = tabs.groups.filter { group -> group.pages.all { tabs.page(it)?.let(canSavePage) == true } }
            .mapNotNull(::capture)
        if (!saveRecordEdit(merge(changed))) return false
        savedRevision = session.layoutRevision
        failedPassiveState = null
        return true
    }

    private fun saveRecordEdit(candidate: List<CarriedGroupPresentation>): Boolean {
        if (store()?.saveCarriedContainerPresentationsEdit(session, candidate) != true) return false
        records = candidate
        savedPresentations = candidate
        return true
    }

    private fun capture(group: CarriedContainerTabs.Group): CarriedGroupPresentation? {
        val display = session.captureCarriedContainerPresentation(group.instanceId) ?: return null
        val sources = group.pages.map { tabs.page(it)?.source ?: return null }
        val selected = tabs.page(group.current)?.source ?: return null
        return CarriedGroupPresentation(sources, selected, display).takeIf { it.validMembers() }
    }

    fun recentlyClosed(type: ModuleType): ModulePresentation? = store()?.recentlyClosed(session, type)

    /** The management action is discrete; it leaves no layout edit mode behind. */
    fun addModule(type: ModuleType): ModuleView? {
        val destination = store() ?: return null
        val preference = destination.recentlyClosed(session, type)
        var added: ModuleView? = null
        val saved = session.commitEdit(persist = {
            if (preference == null) destination.saveEdit(session)
            else destination.saveRecentlyClosed(session, type, null, commitLayout = true)
        }) {
            added = session.addModule(type, preference)
            added != null
        }
        if (!saved) return null
        baseSaved()
        return added
    }

    /** The caller owns input gates and must synchronously retire the exact group without remembering
     * idle position or server restore intent. A rejected disk write cannot resurrect its pages. */
    fun closeModule(id: String, endCarried: (String) -> Unit): Boolean {
        if (session.isClosed) return false
        val target = session.visibleModuleViews.firstOrNull { it.instanceId == id && !it.isTemporarilyCollapsed } ?: return false
        if (target.type == ModuleType.INVENTORY_CONTROLS) return false
        val display = session.captureModulePresentation(id) ?: return false
        if (!target.type.isCarried) {
            val destination = store() ?: return false
            val saved = session.commitEdit({
                destination.saveRecentlyClosed(session, target.type, display, commitLayout = true)
            }) { session.closeModule(id) }
            if (saved) baseSaved()
            return saved
        }
        val group = tabs.group(id) ?: return false
        val sources = group.pages.map { tabs.page(it)?.source ?: return false }.toSet()
        endCarried(id)
        if (tabs.group(id) != null || session.moduleViews.any { it.instanceId == id }) return false
        records = presentations.mapNotNull { it.retaining { source -> source !in sources } }
        if (store()?.saveRecentlyClosed(session, target.type, display, records) != true) {
            failedPassiveState = pendingState()
            return false
        }
        savedPresentations = records
        savedRevision = session.layoutRevision
        failedPassiveState = null
        return true
    }

    private fun baseSaved() {
        savedRevision = session.layoutRevision
        savedBase = baseState()
        failedPassiveState = null
    }

    /** Replace affected records, preserving dormant members not involved in this edit or Open. */
    private fun merge(updated: List<CarriedGroupPresentation>): List<CarriedGroupPresentation> {
        val bySource = updated.flatMap { group -> group.sources.map { it to group } }.toMap()
        val replacesEnder = updated.any { it.presentation.type == ModuleType.CARRIED_ENDER }
        return buildSet {
            for (old in presentations) {
                if (!replacesEnder || old.presentation.type != ModuleType.CARRIED_ENDER)
                    old.retaining { it !in bySource }?.let(::add)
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
        if (!destination.saveRecentlyClosed(session, type, null, candidate)) return false
        records = candidate
        savedPresentations = candidate
        failedPassiveState = null
        return true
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

    /** Structural actions use the validated pre-edit identity, including after removal/hiding. */
    fun saveModuleAction(target: ModuleView): Boolean {
        if (target.type.isCarried) return saveTarget(target.instanceId)
        if (store()?.saveEdit(session) != true) return false
        baseSaved()
        return true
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
        if (store()?.saveCarriedContainerPresentationsEdit(session, snapshot) != true) {
            failedPassiveState = pendingState()
            return false
        }
        savedPresentations = snapshot
        failedPassiveState = null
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
    fun savePending(): Boolean = persistPending(explicit = false)

    /** The host has already revoked access. Report a failed write without rolling back live state;
     * a clean no-op is success, and a new explicit action may retry an earlier failed candidate. */
    fun saveAfterCarriedAction(): Boolean = persistPending(explicit = true)

    private fun persistPending(explicit: Boolean): Boolean {
        if (session.hasInputConsumption) return false
        synchronizeReset()
        val pending = pendingState()
        if (pending.base == savedBase && pending.resetRevision == savedResetRevision && pending.presentations == savedPresentations) return explicit
        if (!explicit && pending == failedPassiveState) return false
        val destination = store()
        if (destination == null) {
            failedPassiveState = pending
            return false
        }
        val saved = if (pending.resetRevision != savedResetRevision) destination.commitReplacement(session, pending.presentations) else
            persistPresentations() && (pending.base == savedBase || destination.saveEdit(session))
        if (!saved) {
            failedPassiveState = pending
            return false
        }
        savedRevision = session.layoutRevision
        savedBase = pending.base
        savedResetRevision = pending.resetRevision
        synchronizeReset()
        savedPresentations = store()?.carriedContainerPresentations(session) ?: savedPresentations
        failedPassiveState = null
        return true
    }

    /** Best effort exit: failure never undoes committed live edits or blocks Screen removal. */
    fun saveOnExit(): Boolean {
        synchronizeReset()
        val pending = pendingState()
        val destination = store()
        if (destination == null) {
            failedPassiveState = pending
            return false
        }
        val replacing = pending.resetRevision != savedResetRevision
        val displaysSaved = if (replacing) destination.commitReplacement(session, pending.presentations) else persistPresentations()
        val baseSaved = if (replacing) displaysSaved else destination.saveEdit(session)
        if (baseSaved) {
            savedBase = baseState()
            savedResetRevision = session.restoreResetRevision
            savedRevision = session.layoutRevision
            if (replacing) savedPresentations = pending.presentations
        }
        failedPassiveState = if (displaysSaved && baseSaved) null else pending
        return displaysSaved && baseSaved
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

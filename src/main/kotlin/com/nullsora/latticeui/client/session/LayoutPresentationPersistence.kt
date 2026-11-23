package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.layout.CarriedContainerSourcePresentation
import com.nullsora.latticeui.layout.CarriedContainerPosition
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.SavedModule
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import java.util.UUID

/** One layout/player's display records. Hosts retain bindings and all access/visibility gates.
 * Capture uses committed layout geometry, independently of live property-edit authorization. */
internal class LayoutPresentationPersistence(
    private val session: LayoutSession,
    private val store: () -> LayoutStore?,
    private val carriedSource: (String) -> Int?,
    // Called only after the store's joint layout/display replacement has committed.
    private val replaceActivities: () -> Unit = {},
    private val tabs: CarriedContainerTabs? = null,
    private val canSavePage: (CarriedAccessModel.State) -> Boolean = { true },
) {
    private val records = linkedMapOf<Int, CarriedContainerPresentation>().apply {
        store()?.carriedContainerPresentations(session)?.forEach { put(it.sourceInventoryIndex, it.presentation) }
    }
    val presentations: List<CarriedContainerSourcePresentation>
        get() = records.map { CarriedContainerSourcePresentation(it.key, it.value) }
    fun presentation(source: Int): CarriedContainerPresentation? = records[source]
    private var savedPresentations = presentations
    private var recordResetRevision = session.restoreResetRevision
    private var recordGeneration = 0L
    private var nextRecordVersion = 0L
    private val recordVersions = mutableMapOf<Int, Long>()
    private var enderVersion = 0L
    var savedRevision = session.layoutRevision
        private set
    private data class BaseState(val modules: List<SavedModule>, val shulkers: List<CarriedContainerPosition>, val ender: CarriedContainerPosition?)
    private fun baseState() = BaseState(session.savedModules(), session.shulkerPositions, session.enderPosition)
    private var savedBase = baseState()
    private var savedResetRevision = session.restoreResetRevision
    private data class PendingState(val base: BaseState, val resetRevision: Long,
        val presentations: List<CarriedContainerSourcePresentation>)
    private fun pendingState() = PendingState(baseState(), session.restoreResetRevision, presentations)
    private var failedPassiveState: PendingState? = null

    /** Called inside LayoutSession.commitEdit, after candidate geometry has been validated. */
    fun saveTarget(id: String): Boolean {
        val target = session.visibleModuleViews.firstOrNull { it.instanceId == id && !it.isTemporarilyCollapsed } ?: return false
        val saved = if (!target.type.isCarried) store()?.saveEdit(session) == true else {
            synchronizeReset()
            val candidate = if (tabs != null) {
                val group = tabs.group(id) ?: return false
                if (group.pages.any { tabs.page(it)?.let(canSavePage) != true }) return false
                independentTabRecords(records, include = canSavePage)
            } else {
                val source = carriedSource(id)?.takeIf { it in 0..35 } ?: return false
                val presentation = session.captureCarriedContainerPresentation(id) ?: return false
                LinkedHashMap(records).apply { putPresentation(source, presentation) }
            }
            saveRecordEdit(candidate)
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
        if (tabs == null) return false
        synchronizeReset()
        if (!saveRecordEdit(independentTabRecords(records, include = canSavePage))) return false
        savedRevision = session.layoutRevision
        failedPassiveState = null
        return true
    }

    private fun saveRecordEdit(candidate: Map<Int, CarriedContainerPresentation>): Boolean {
        val snapshot = candidate.map { CarriedContainerSourcePresentation(it.key, it.value) }
        if (store()?.saveCarriedContainerPresentationsEdit(session, snapshot) != true) return false
        replaceRecords(candidate)
        savedPresentations = snapshot
        return true
    }

    /**
     * Issue 26 stores independent restoration hints, never the live tab arrangement. Preserve
     * unchanged single-page geometry and prefer a grouped page's previous exact placement to its
     * shared placement. If choices collide, keep only the independently restorable subset.
     */
    private fun independentTabRecords(
        previous: Map<Int, CarriedContainerPresentation>,
        retainSources: Set<Int>? = null,
        include: (CarriedAccessModel.State) -> Boolean = { true },
    ): Map<Int, CarriedContainerPresentation> {
        val retained = previous.filterKeys { retainSources == null || it in retainSources }
        val tabs = tabs ?: return retained
        val singlePages = mutableListOf<CarriedContainerSourcePresentation>()
        val groupedFallbacks = mutableListOf<CarriedContainerSourcePresentation>()
        val activeTypes = mutableMapOf<Int, ModuleType>()
        for (group in tabs.groups) {
            val shared = session.captureCarriedContainerPresentation(group.instanceId) ?: continue
            // Shared geometry is a last resort for only one page. Favor the current page.
            for (id in listOf(group.current) + (group.pages - group.current)) {
                val grant = tabs.page(id)?.takeIf(include) ?: continue
                val source = grant.sourceInventoryIndex
                if (source !in 0..35 || retainSources != null && source !in retainSources) continue
                activeTypes[source] = shared.type
                val entry = CarriedContainerSourcePresentation(source, shared)
                if (group.pages.size == 1) singlePages += entry else groupedFallbacks += entry
            }
        }
        if (activeTypes.isEmpty()) return retained
        val originals = retained.mapNotNull { (source, presentation) ->
            if (activeTypes[source]?.let { it != presentation.type } == true) null
            else CarriedContainerSourcePresentation(source, presentation)
        }
        val accepted = session.independentCarriedPresentations(singlePages + originals + groupedFallbacks)
            .associate { it.sourceInventoryIndex to it.presentation }
        // Keep pre-existing order; it has never encoded tab order or which page was selected.
        return (retained.keys + accepted.keys).mapNotNull { source -> accepted[source]?.let { source to it } }.toMap()
    }

    /** Memory-only capture used during teardown, lifecycle changes and geometry-driven retirement. */
    fun captureCarriedPages(retainSources: Set<Int>? = null) {
        synchronizeReset()
        if (retainSources != null) recordGeneration++
        replaceRecords(independentTabRecords(records, retainSources))
    }

    fun saveCarriedPages(retainSources: Set<Int>? = null): Boolean {
        captureCarriedPages(retainSources)
        return persistPresentations()
    }

    /** Structural actions use the validated pre-edit identity, including after removal/hiding. */
    fun saveModuleAction(target: ModuleView): Boolean {
        if (target.type.isCarried) return saveTarget(target.instanceId)
        if (store()?.saveEdit(session) != true) return false
        savedRevision = session.layoutRevision
        savedBase = baseState()
        failedPassiveState = null
        return true
    }

    private fun MutableMap<Int, CarriedContainerPresentation>.putPresentation(source: Int, presentation: CarriedContainerPresentation) {
        if (presentation.type == ModuleType.CARRIED_ENDER) entries.removeIf {
            it.key != source && it.value.type == ModuleType.CARRIED_ENDER
        }
        put(source, presentation)
    }

    private fun replaceRecords(candidate: Map<Int, CarriedContainerPresentation>) {
        val changed = (records.keys + candidate.keys).filter { records[it] != candidate[it] }
        if (changed.isNotEmpty()) {
            val version = ++nextRecordVersion
            if (changed.any { records[it]?.type == ModuleType.CARRIED_ENDER || candidate[it]?.type == ModuleType.CARRIED_ENDER })
                enderVersion = version
            changed.forEach { recordVersions[it] = version }
        }
        records.clear()
        records.putAll(candidate)
    }

    private fun synchronizeReset() {
        if (recordResetRevision == session.restoreResetRevision) return
        replaceRecords(emptyMap())
        recordGeneration++
        recordResetRevision = session.restoreResetRevision
    }

    /** Pure memory capture, including during a geometry-triggered exit. Never captures preview. */
    fun capturePresentations(bindings: Map<String, Int> = emptyMap(), retainSources: Set<Int>? = null) {
        synchronizeReset()
        val candidate = LinkedHashMap(records)
        if (retainSources != null) {
            recordGeneration++
            candidate.keys.retainAll(retainSources)
        }
        bindings.forEach { (id, source) ->
            if (retainSources == null || source in retainSources)
                session.captureCarriedContainerPresentation(id)?.let { candidate.putPresentation(source, it) }
        }
        replaceRecords(candidate)
    }

    /** A safe explicit/network event may capture and save synchronously. */
    fun savePresentations(bindings: Map<String, Int> = emptyMap(), retainSources: Set<Int>? = null): Boolean {
        capturePresentations(bindings, retainSources)
        return persistPresentations()
    }

    /** Geometry can retire a source during resize/render. Revoke its record immediately, but
     * leave file IO to the host's safe tick, explicit save or exit boundary. */
    fun forgetPresentation(source: Int) {
        synchronizeReset()
        replaceRecords(LinkedHashMap(records).apply { remove(source) })
        // A removed deduplicated sibling can already be absent; retain its tombstone so an
        // older candidate's rollback cannot bring that explicitly forgotten source back.
        recordVersions[source] = ++nextRecordVersion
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

    /** Record bookkeeping only; the host owns activation and removal of the candidate. */
    fun recordActivation(id: String, source: Int): () -> Unit {
        synchronizeReset()
        val previous = LinkedHashMap(records)
        val previousVersions = recordVersions.toMap()
        val previousEnderVersion = enderVersion
        val generation = recordGeneration
        val candidate = LinkedHashMap(records)
        session.captureCarriedContainerPresentation(id)?.let { candidate.putPresentation(source, it) }
        replaceRecords(independentTabRecords(candidate))
        // A later grant owns this write even when its display value is identical. Without
        // an activation version, an older failed candidate could delete that newer record.
        if (source in candidate) {
            val version = ++nextRecordVersion
            recordVersions[source] = version
            if (candidate[source]?.type == ModuleType.CARRIED_ENDER) enderVersion = version
        }
        val affected = (previous.keys + records.keys).filter { previous[it] != records[it] || it == source }
        val affectsEnder = affected.any { previous[it]?.type == ModuleType.CARRIED_ENDER || records[it]?.type == ModuleType.CARRIED_ENDER }
        val versions = recordVersions.toMap()
        val appliedEnderVersion = enderVersion
        var pending = true
        persistPresentations()
        return {
            synchronizeReset()
            if (pending && generation == recordGeneration && (!affectsEnder || enderVersion == appliedEnderVersion)) {
                val restored = LinkedHashMap(records)
                affected.filter { recordVersions[it] == versions[it] }.forEach { key ->
                    previous[key]?.let { restored[key] = it } ?: restored.remove(key)
                    previousVersions[key]?.let { recordVersions[key] = it } ?: recordVersions.remove(key)
                }
                // Restore former sibling order, but retain records from later successful grants.
                records.clear()
                (previous.keys + restored.keys).forEach { key -> restored[key]?.let { records[key] = it } }
                if (appliedEnderVersion != previousEnderVersion) enderVersion = previousEnderVersion
                persistPresentations()
            }
            pending = false
        }
    }

    fun resetLayout(): Boolean {
        if (store()?.resetLayout(session) != true) return false
        replacementSaved()
        return true
    }

    private fun replacementSaved() {
        replaceRecords(emptyMap())
        recordGeneration++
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
        val displaysSaved = if (pending.presentations != savedPresentations)
            persistPresentations() else destination.saveResetPresentations(session)
        if (!displaysSaved ||
            (pending.base != savedBase || pending.resetRevision != savedResetRevision) && !destination.saveEdit(session)) {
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
        val displaysSaved = persistPresentations()
        val baseSaved = destination.saveEdit(session)
        if (baseSaved) {
            savedBase = baseState()
            savedResetRevision = session.restoreResetRevision
            savedRevision = session.layoutRevision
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

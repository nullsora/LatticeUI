package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.layout.CarriedContainerSourcePresentation
import com.nullsora.latticeui.layout.CarriedContainerPosition
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutStore
import com.nullsora.latticeui.layout.SavedModule

/** Host display persistence only. The binding lookup validates the host's existing live binding;
 * this adapter neither grants inventory access nor writes both destinations for a single edit. */
internal class LayoutEditPersistence(
    private val session: LayoutSession,
    private val kind: LayoutKind,
    private val store: () -> LayoutStore?,
    private val carriedSource: (String) -> Int?,
    private val savedPresentations: MutableMap<Int, CarriedContainerPresentation>? = null,
    private val presentationsSaved: (List<CarriedContainerSourcePresentation>) -> Unit = {},
) {
    var savedRevision = session.layoutRevision
        private set
    private data class BaseState(val modules: List<SavedModule>, val shulkers: List<CarriedContainerPosition>, val ender: CarriedContainerPosition?)
    private fun baseState() = BaseState(session.savedModules(), session.shulkerPositions, session.enderPosition)
    private var savedBase = baseState()
    private var savedResetRevision = session.restoreResetRevision
    private data class PendingState(val base: BaseState, val resetRevision: Long)
    private var failedPassiveState: PendingState? = null

    /** Called inside LayoutSession.commitEdit, after candidate geometry has been validated. */
    fun saveTarget(id: String): Boolean {
        val target = session.visibleModuleViews.firstOrNull { it.instanceId == id && !it.isTemporarilyCollapsed } ?: return false
        val saved = if (!target.type.isCarried) store()?.saveEdit(session) == true else {
            val source = carriedSource(id)?.takeIf { it in 0..35 } ?: return false
            run {
                val cache = savedPresentations ?: return false
                val presentation = session.captureCarriedContainerPresentation(id) ?: return false
                // Replacing an existing source preserves its position and every sibling record.
                val candidate = LinkedHashMap(cache).apply { put(source, presentation) }
                val records = candidate.map { CarriedContainerSourcePresentation(it.key, it.value) }
                if (store()?.saveCarriedContainerPresentationsEdit(session, records) != true) false
                else {
                    cache.clear()
                    cache.putAll(candidate)
                    presentationsSaved(records)
                    true
                }
            }
        }
        if (saved) {
            savedRevision = session.layoutRevision
            if (!target.type.isCarried) savedBase = baseState()
            failedPassiveState = null
        }
        return saved
    }

    /** Clear disk before the host ends activities or resets live layout. Cache equality cannot
     * skip this explicit action: a previous failed clear may have left old records on disk. */
    fun clearPresentationsForReset(): Boolean {
        val cache = savedPresentations ?: return false
        if (store()?.saveCarriedContainerPresentationsEdit(session, emptyList()) != true) return false
        cache.clear()
        presentationsSaved(emptyList())
        failedPassiveState = null
        return true
    }

    fun resetLayout(): Boolean {
        if (store()?.resetLayout(session) != true) return false
        savedPresentations?.clear()
        presentationsSaved(emptyList())
        savedRevision = session.layoutRevision
        savedBase = baseState()
        savedResetRevision = session.restoreResetRevision
        failedPassiveState = null
        return true
    }

    /** Existing structural management operations still have a passive save boundary. A failed
     * revision is not retried every tick/rebuild; explicit property edits always remain retryable. */
    fun savePending(): Boolean {
        val state = baseState()
        val pending = PendingState(state, session.restoreResetRevision)
        if (session.hasInputConsumption || state == savedBase && pending.resetRevision == savedResetRevision ||
            pending == failedPassiveState) return false
        val destination = store()
        if (destination == null || !destination.saveResetPresentations(session) || !destination.saveEdit(session)) {
            failedPassiveState = pending
            return false
        }
        savedRevision = session.layoutRevision
        savedBase = state
        savedResetRevision = pending.resetRevision
        failedPassiveState = null
        return true
    }
}

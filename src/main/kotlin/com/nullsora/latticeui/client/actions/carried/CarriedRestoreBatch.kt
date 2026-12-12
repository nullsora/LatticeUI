package com.nullsora.latticeui.client.actions.carried

import com.nullsora.latticeui.shared.carried.CarriedAccessModel.BatchReady
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.SavedState
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State

/** Presentation and mirror commit for a qualified reply. The request barrier owns exactly-once delivery. */
internal class CarriedRestoreBatch(private val reply: SavedState) {
    sealed interface Settlement {
        /** Authoritative catalog processed, including empty or out-of-space placement. */
        data class Placed(val views: RestoredCarriedViews) : Settlement
        /** This same host could not use its current geometry. Do not prune its preferences. */
        data object Declined : Settlement
    }

    val grants = reply.results.map { result ->
        State(reply.requestId, result.token, result.source, result.status,
            result.kind, result.bankId, reply.containerId, reply.epoch, result.descriptor)
    }

    fun commit(
        eligible: List<State>,
        current: () -> Boolean,
        prepare: (List<State>) -> PreparedCarriedRestore?,
        install: (State) -> Unit,
        discard: (State) -> Unit,
    ): Settlement? {
        if (!current()) return null
        val candidate = prepare(eligible)
        val installed = mutableListOf<State>()
        var settled = false
        try {
            if (!current()) return null
            if (candidate == null) return Settlement.Declined
            val result = candidate.commit()
            if (!current()) return null
            // Keep the server's original opening order, independent of group and tab order.
            val accepted = eligible.filter { grant -> result.grants.any { it === grant } }
            for (grant in accepted) {
                if (!current()) return null
                installed += grant
                install(grant)
            }
            if (!current()) return null
            settled = true
            return Settlement.Placed(result.copy(grants = accepted))
        } finally {
            if (!settled) {
                try { installed.forEach(discard) }
                finally { candidate?.rollback?.invoke() }
            }
        }
    }

    /** A managed reply needs exactly one confirmation even when no group fits. */
    fun confirmation(settlement: Settlement): BatchReady? {
        if (reply.epoch == 0L) return null
        val tokens = (settlement as? Settlement.Placed)?.views?.grants.orEmpty().map { it.token }
        return BatchReady(reply.requestId, tokens, reply.containerId, reply.epoch)
    }
}

package com.nullsora.latticeui.server.actions


import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.server.carried.enabled
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.Open
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.Close
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.Ready
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.Closed
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.BatchReady
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.SavedRestore
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.SavedState
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.CancelRestore
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.RestoreCancelled
import net.minecraft.server.level.ServerPlayer

/** Authority entry, shared by transport and real-player tests. No client inventory input. */
internal object CarriedRequests {
    fun openOnServer(player: ServerPlayer, request: Open): State {
        val menu = player.containerMenu
        val matchingHost = HostCommands.acceptsHostRequest(player, request.containerId, request.epoch, request.host)
        val fresh = matchingHost && CarriedContainerAccess.acceptRequest(player, request.requestId)
        if (fresh && matchingHost) CarriedContainerAccess.cancelRestoreBatch(menu)
        if (fresh && matchingHost) CarriedContainerAccess.supersedeRestoreSource(player, request.sourceInventoryIndex)
        val accesses = CarriedContainerAccess.accesses(player)
        val kind = if (request.sourceInventoryIndex in 0 until CarriedContainerAccess.SOURCE_SLOT_COUNT)
            CarriedKind.of(player.inventory.getItem(request.sourceInventoryIndex)) else null
        var status = when {
            !fresh -> 4
            kind != null && !kind.enabled() -> 1
            player.isSpectator -> 4
            !matchingHost -> 4
            kind == null -> 2
            kind == CarriedKind.SHULKER && CarriedContainerAccess.hasUnmaterializedLoot(player.inventory.getItem(request.sourceInventoryIndex)) -> 6
            accesses.any { it.sourceInventoryIndex == request.sourceInventoryIndex || kind == CarriedKind.ENDER && it.kind == kind } -> 3
            else -> 0
        }
        val token = if (status == 0) CarriedContainerAccess.prepareOpen(player, request.sourceInventoryIndex) else 0L
        if (status == 0 && token == 0L) status = 4
        val opened = CarriedContainerAccess.accesses(player).firstOrNull { it.token == token }
        return State(request.requestId, token, opened?.sourceInventoryIndex ?: -1, status,
            kind ?: CarriedKind.SHULKER, opened?.bankId ?: -1, request.containerId,
            if (opened != null) CarriedContainerAccess.controller(menu).epoch else 0)
    }

    fun readyOnServer(player: ServerPlayer, ready: Ready): Boolean {
        if (!CarriedContainerAccess.acceptsEpoch(player, ready.containerId, ready.epoch) ||
            !CarriedContainerAccess.hasPendingToken(player, ready.token)) return false
        val accepted = CarriedContainerAccess.ready(player, ready.token)
        HostInventoryActions.sendSnapshot(player)
        return accepted
    }

    fun closeOnServer(player: ServerPlayer, request: Close): Closed {
        if (CarriedContainerAccess.acceptsEpoch(player, request.containerId, request.epoch) &&
            CarriedContainerAccess.hasToken(player, request.token)) {
            CarriedContainerAccess.close(player, request.token, request.restore)
            HostInventoryActions.sendSnapshot(player)
        } else if (!request.restore) {
            // Preference cancellation qualifies its original grant, not an unrelated host.
            CarriedContainerAccess.cancelRetainedIntent(player, request.token, request.containerId, request.epoch)
        }
        return Closed(request.token, request.containerId, request.epoch)
    }

    fun batchReadyOnServer(player: ServerPlayer, request: BatchReady): Boolean {
        if (!CarriedContainerAccess.acceptsEpoch(player, request.containerId, request.epoch) ||
            !CarriedContainerAccess.matchesRestoreBatch(player, request.requestId)) return false
        val accepted = CarriedContainerAccess.readyBatch(player, request.requestId, request.tokens)
        HostInventoryActions.sendSnapshot(player)
        return accepted
    }

    fun savedRestoreOnServer(player: ServerPlayer, request: SavedRestore): SavedState {
        val menu = player.containerMenu
        if (!HostCommands.acceptsHostRequest(player, request.containerId, request.epoch, request.host) ||
            !CarriedContainerAccess.acceptRequest(player, request.requestId))
            return SavedState(request.requestId, emptyList(), containerId = request.containerId)
        CarriedContainerAccess.cancelRestoreBatch(menu)
        CarriedContainerAccess.check(player)
        if (!CarriedContainerAccess.mayRestoreSaved(player)) return SavedState(request.requestId, emptyList(), containerId = menu.containerId)
        val results = CarriedContainerAccess.prepareSavedRestoreBatch(player, request.requestId)
        return SavedState(request.requestId, results, if (results.any { it.token > 0 }) CarriedContainerAccess.controller(menu).epoch else 0, menu.containerId)
    }

    fun cancelRestoreOnServer(player: ServerPlayer, request: CancelRestore): RestoreCancelled {
        val menu = player.containerMenu
        val hadCurrentBanks = CarriedContainerAccess.scope(menu) == request.scope && CarriedContainerAccess.supportsMenu(menu) &&
            CarriedContainerAccess.controller(menu).banks.values.any { it.session?.player === player }
        val accepted = CarriedContainerAccess.cancelRestore(player, request.requestId, request.scope)
        if (accepted && hadCurrentBanks && player.containerMenu === menu) {
            HostInventoryActions.sendSnapshot(player)
            CarriedContainerAccess.flushInvalidations(player)
        }
        return RestoreCancelled(request.requestId, accepted, request.scope)
    }
}

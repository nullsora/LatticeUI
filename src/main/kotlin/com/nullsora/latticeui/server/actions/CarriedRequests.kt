package com.nullsora.latticeui.server.actions


import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.server.carried.enabled
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations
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
        fun denied(status: Int = 4, kind: CarriedKind = CarriedKind.SHULKER) =
            State(request.requestId, 0, request.source, status, kind, containerId = request.containerId)
        fun matchingHost() = player.containerMenu === menu &&
            HostCommands.acceptsHostRequest(player, request.containerId, request.epoch, request.host) && player.containerMenu === menu

        // An unrelated host must not consume freshness, inspect a source, or supersede restore.
        if (!matchingHost() || !CarriedContainerAccess.acceptRequest(player, request.requestId)) return denied()
        if (!CarriedLocations.isKnown(request.source)) return denied(2)
        CarriedContainerAccess.check(player)
        if (!matchingHost()) return denied()
        val located = CarriedLocations.resolve(player, request.source) ?: return denied()

        // A deliberate Open supersedes this host's pending restore and the matching eligible
        // intent; it never supersedes an already active grant or alters another scope's intent.
        CarriedContainerAccess.cancelRestoreBatch(menu)
        CarriedContainerAccess.supersedeRestoreSource(player, menu, located)
        val kind = CarriedKind.of(located.stack) ?: CarriedKind.EXTENSION
        when {
            kind != CarriedKind.EXTENSION && !kind.allowsSource(located.address) -> return denied(2, kind)
            !kind.enabled() -> return denied(1, kind)
            kind == CarriedKind.SHULKER && CarriedKind.hasUnmaterializedLoot(located.stack) -> return denied(6, kind)
            CarriedContainerAccess.sourceInUse(menu, located, kind) -> return denied(3, kind)
            kind != CarriedKind.EXTENSION && !kind.acceptsSource(located.address, located.stack) -> return denied(kind = kind)
        }
        val token = CarriedContainerAccess.reserveOpen(player, menu, located)
        val opened = CarriedContainerAccess.controller(menu).banks.values.firstNotNullOfOrNull {
            it.session?.takeIf { session -> session.token == token }
        } ?: return denied(status = if (kind == CarriedKind.EXTENSION) 2 else 4, kind = kind)
        return State(request.requestId, token, opened.source, 0, opened.kind, opened.bankId, request.containerId, opened.epoch, opened.descriptor)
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
        fun denied() = SavedState(request.requestId, emptyList(), containerId = request.containerId)
        fun matchingHost() = player.containerMenu === menu &&
            HostCommands.acceptsHostRequest(player, request.containerId, request.epoch, request.host) && player.containerMenu === menu
        if (!matchingHost() || !CarriedContainerAccess.acceptRequest(player, request.requestId)) return denied()
        CarriedContainerAccess.check(player)
        if (!matchingHost()) return denied()
        CarriedContainerAccess.cancelRestoreBatch(menu)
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

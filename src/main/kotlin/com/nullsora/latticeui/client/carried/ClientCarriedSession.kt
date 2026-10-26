package com.nullsora.latticeui.client.carried

import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedInteractionPackets
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.server.HostCommandPackets
import com.nullsora.latticeui.api.commands.*
import net.minecraft.client.Minecraft
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutScope
import net.minecraft.Util
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.neoforged.neoforge.network.PacketDistributor
import java.util.UUID

/** Reference-qualified identity: equal container IDs/UUIDs never adopt another live instance. */
internal class CarriedOwnerIdentity(
    val screen: Any, val menu: Any, val player: Any, val playerId: UUID,
    val world: Any?, val connection: Any?, val generation: Long,
) {
    fun sameEnvironment(other: CarriedOwnerIdentity): Boolean = player === other.player && playerId == other.playerId &&
        world === other.world && connection === other.connection
    fun sameHost(other: CarriedOwnerIdentity): Boolean = sameEnvironment(other) &&
        screen === other.screen && menu === other.menu && generation == other.generation
}

/** Layout-qualified preference cancellation, independent of inventory epochs/FIFO. */
internal class RestoreCancellation(
    private val nextRequest: () -> Long,
    private val maySend: (CarriedOwnerIdentity) -> Boolean,
    private val send: (CarriedOwnerIdentity, CarriedContainerPackets.CancelRestore) -> Boolean,
) {
    private data class Scope(val layout: LayoutScope?, val playerId: UUID, val kind: LayoutKind)
    private data class Request(var identity: CarriedOwnerIdentity?, val id: Long, val retries: Int, var sent: Boolean = false, var rejected: Boolean = false)
    private val pending = mutableMapOf<Scope, Request>()
    fun cancel(layout: LayoutScope?, identity: CarriedOwnerIdentity, kind: LayoutKind) {
        if (!maySend(identity)) return
        issue(Scope(layout, identity.playerId, kind), identity, 0)
    }
    private fun issue(scope: Scope, identity: CarriedOwnerIdentity, retries: Int) {
        val request = Request(identity, nextRequest(), retries)
        pending[scope] = request
        if (maySend(identity)) request.sent = send(identity, CarriedContainerPackets.CancelRestore(request.id,
            CarriedContainerAccess.RestoreScope.valueOf(scope.kind.name)))
    }
    fun awaiting(layout: LayoutScope?, playerId: UUID, kind: LayoutKind) = Scope(layout, playerId, kind) in pending
    /** Preserve only the scope/player cancellation marker, not a retired client's objects. */
    fun connectionClosed(connection: Any?) {
        if (connection == null) return
        pending.values.forEach { if (it.identity?.connection === connection) it.identity = null }
    }
    fun resetEnvironment() { pending.values.forEach { it.identity = null } }
    fun releaseInactive() {
        pending.values.forEach { request ->
            request.identity?.let { if (!maySend(it)) request.identity = null }
        }
    }
    /** Called on a new host, never on its tick/rebuild. At most one rejection retry per
     * owner environment; a changed player/connection can send its own fresh cancellation. */
    fun resume(layout: LayoutScope?, identity: CarriedOwnerIdentity, kind: LayoutKind) {
        val scope = Scope(layout, identity.playerId, kind)
        val request = pending[scope] ?: return
        if (!maySend(identity)) return
        val previous = request.identity
        if (previous == null || !previous.sameEnvironment(identity) ||
            !previous.sameHost(identity) && (!request.sent || request.rejected)) issue(scope, identity, 0)
    }
    fun accept(receipt: CarriedContainerPackets.RestoreCancelled, connection: Any?) {
        if (connection == null) return
        val entry = pending.entries.firstOrNull { it.value.id == receipt.requestId && it.key.kind.name == receipt.scope.name &&
            it.value.identity?.connection === connection } ?: return
        val request = entry.value
        val identity = request.identity ?: return
        if (!request.sent || !maySend(identity)) return
        if (receipt.accepted) pending.remove(entry.key, request)
        else {
            request.rejected = true
            if (request.retries == 0) issue(entry.key, identity, 1)
        }
    }
}

/** The two layouts prepare/commit their own presentation; only ClientState owns authority. */
internal interface CarriedHostView {
    fun maySubmitCommand(): Boolean = false
    val layoutKind: LayoutKind get() = LayoutKind.BACKPACK
    val layoutScope: LayoutScope? get() = null
    val screen: AbstractContainerScreen<*>
    val menu: AbstractContainerMenu get() = screen.menu
    val interactions: ClientCarriedInteraction
    fun mayAccept(requestId: Long, restoring: Boolean): Boolean
    fun prepare(grant: CarriedContainerPackets.State, restoring: Boolean): PreparedCarriedView?
    fun reject(requestId: Long)
    fun denied(grant: CarriedContainerPackets.State) { reject(grant.requestId) }
    fun resolvedRestore(accepted: List<CarriedContainerPackets.State>) {}
    fun invalidated(grant: CarriedContainerPackets.State)
    fun lifecycleEnded(lifecycleLoss: Boolean)
}

/** One-use, rollback-capable layout transaction. Preparation never expands a module. */
internal class PreparedCarriedView(
    val commit: () -> Boolean,
    val visible: () -> Boolean,
    val rollback: () -> Unit,
)

internal fun carriedGrantFailureKey(grant: CarriedContainerPackets.State): String = when (grant.status) {
    1 -> if (grant.kind == com.nullsora.latticeui.server.CarriedKind.ENDER) "screen.latticeui.ender.disabled" else "screen.latticeui.shulker.disabled"
    2 -> "screen.latticeui.carried_container.illegal_source"
    3 -> "screen.latticeui.carried_container.already_open"
    6 -> "screen.latticeui.shulker.unmaterialized_loot"
    else -> "screen.latticeui.carried_container.unavailable"
}

/** Shared authority/input seam. Screens still run the original native gesture algorithms. */
internal class ClientCarriedInteraction(
    private val menu: AbstractContainerMenu,
    private val player: Player,
    private val live: () -> Boolean,
    cancelGesture: () -> Unit,
    private val denied: (Int) -> Unit,
) {
    private val connection = Minecraft.getInstance().connection?.connection
    private val attach = CarriedContainerClientState.nextRequestId()
    private var host = 0L
    private var binding = false
    private var bindingDenied = false
    private var boundInventoryRequest: ((Long) -> Unit)? = null
    private val actions = HostActionSession({ menu.stateId }, { command ->
        when (val intent = command.intent) {
            is HostAction.Click -> {
                val current = CarriedContainerClientState.readyTokens(menu.containerId)
                PacketDistributor.sendToServer(CarriedInteractionPackets.Intent(menu.containerId, command.epoch, command.revision,
                    command.sequence, if (intent.slot < CarriedContainerAccess.nativeSlotCount(menu)) intent.tokens.filter { it in current }
                    else intent.tokens, intent.slot, intent.button, intent.type, command.nativeStateId))
            }
            is HostAction.Semantic -> {
                PacketDistributor.sendToServer(HostCommandPackets.Request(HostCommands.Request(menu.containerId, host, epoch,
                    command.revision, command.sequence, command.nativeStateId, intent.id, intent.schema, intent.parameters)))
            }
        }
    }, cancelGesture)
    private val fifo: CarriedInteractionSession<HostAction> get() = actions.fifo
    var epoch = 0L; private set
    private var event: CarriedInputFrame? = null
    val waitingStock get() = fifo.waitingStock
    val busy get() = fifo.busy

    fun bind(epoch: Long) {
        if (this.epoch == 0L && host > 0) fifo.promote(epoch) else fifo.bind(epoch)
        this.epoch = epoch
    }
    fun submit(slot: Int, button: Int, type: ClickType) {
        fifo.submit(HostAction.Click(CarriedContainerClientState.readyTokens(menu.containerId), slot, button, type))
    }
    fun nativeInput(input: () -> Boolean): Boolean {
        if (epoch == 0L) return input()
        val frame = CarriedInputFrame(Util.getMillis(), Screen.hasShiftDown(), Screen.hasControlDown(), Screen.hasAltDown())
        return fifo.nativeEvent(frame) { captured ->
            if (!live()) return@nativeEvent true
            val previous = event
            event = captured
            try { input() } finally { event = previous }
        }
    }
    fun eventTime(): Long? = event?.time
    fun eventShift(): Boolean? = event?.shift
    fun eventControl(): Boolean? = event?.control
    fun eventAlt(): Boolean? = event?.alt
    fun cancelNativeCallbacks() = fifo.cancelNativeCallbacks()
    fun afterIntents(settle: () -> Unit) = fifo.afterIntents(settle)
    fun deferTouchscreenRelease(valid: () -> Boolean, returnSource: () -> Unit, snapback: (Boolean) -> Unit): Boolean {
        val captured = event ?: return false // Only inside an actual managed native callback.
        if (epoch == 0L) return false
        fun scoped(input: () -> Unit) {
            val previous = event
            event = captured
            try { input() } finally { event = previous }
        }
        fifo.finishTouchscreenRelease({ live() && valid() }, { menu.carried.isEmpty },
            { scoped(returnSource) }, { returning -> scoped { snapback(returning) } })
        return true
    }
    fun commandPort(moduleType: String, kind: LayoutKind, maySubmit: () -> Boolean): HostCommandPort =
        actions.port(moduleType, { live() && maySubmit() }, {
            if (!HostCommands.supportsCommands(menu)) CommandAvailability.Unavailable(CommandRejection.UNAVAILABLE)
            else ClientHostCommands.availability(it, kind)
        }, { ensureBinding() })

    private fun ensureBinding(): Boolean =
            when {
                bindingDenied || fifo.isClosed -> false
                host > 0 || binding -> true
                fifo.busy -> false
                else -> {
                    val listener = Minecraft.getInstance().connection
                    if (listener == null || listener.connection !== connection || !listener.hasChannel(HostCommandPackets.Bind.TYPE)) false
                    else {
                        binding = true; fifo.holdBinding()
                        PacketDistributor.sendToServer(HostCommandPackets.Bind(menu.containerId, attach)); true
                    }
                }
            }

    /** Caller has already installed its Open/restore input barrier, before network binding. */
    fun inventoryRequest(send: (Long) -> Unit, rejected: () -> Unit) {
        if (!live() || fifo.busy || bindingDenied || fifo.isClosed) { rejected(); return }
        if (host > 0) { send(host); return }
        boundInventoryRequest = { bound -> if (bound > 0 && live()) send(bound) else rejected() }
        if (!ensureBinding()) { boundInventoryRequest = null; rejected() }
    }

    fun acceptBinding(bound: HostCommands.Bound) {
        if (!live() || !binding || bound.attach != attach) return
        binding = false
        if (bound.host <= 0 || bound.sequence != fifo.lastSequence) {
            bindingDenied = true
            actions.cancelSemantics(CommandRejection.UNAVAILABLE)
        } else {
            host = bound.host
            if (epoch == 0L) fifo.bind(host, stockRequired = false)
        }
        fifo.releaseBinding()
        boundInventoryRequest?.also { boundInventoryRequest = null }?.invoke(if (bindingDenied) 0 else host)
    }

    fun acceptResult(result: HostCommands.Result) {
        val action = actions.semanticInFlight ?: return
        if (!live() || result.host != host || result.sequence != actions.activeSequence) return
        val snapshot = result.stock
        if (epoch > 0 && snapshot == null) {
            action.complete(result.result)
            close() // No qualified stock: never release queued managed gestures speculatively.
        } else if (snapshot != null) {
            acceptStock(snapshot, result.result)
        } else actions.receiveSemantic(CarriedInteractionSession.Receipt(host, 0, result.sequence, menu.stateId, 0), result.result) {}
    }

    fun close() {
        if (fifo.isClosed) return
        actions.close()
        if ((host > 0 || binding) && connection?.isConnected == true && Minecraft.getInstance().connection?.connection === connection)
            PacketDistributor.sendToServer(HostCommandPackets.Retire(attach, host))
        binding = false
        boundInventoryRequest = null
    }

    fun accept(snapshot: CarriedInteractionPackets.Snapshot) {
        acceptStock(snapshot)
    }
    private fun acceptStock(snapshot: CarriedInteractionPackets.Snapshot, result: CommandFinal<ByteArray>? = null) {
        if (!live() || snapshot.containerId != menu.containerId || snapshot.stock.epoch != epoch || snapshot.stock.owner != player.uuid) return
        val bindings = CarriedContainerClientState.accesses.filter { it.containerId == menu.containerId && it.epoch == epoch }
        // A pre-Ready tick is not the associated stock receipt for the new bank.
        if (waitingStock && bindings.any { binding -> snapshot.stock.banks.none { it.token == binding.token } }) return
        val receipt = CarriedInteractionSession.Receipt(snapshot.stock.epoch, snapshot.stock.revision,
            snapshot.sequence, snapshot.nativeStateId, snapshot.status)
        val apply: (Boolean) -> Unit = { applyNative ->
            val incoming = snapshot.stock.banks.associateBy { it.token }
            snapshot.stock.banks.forEach { bank ->
                val binding = bindings.firstOrNull { it.token == bank.token && it.bankId == bank.bankId } ?: return@forEach
                bank.items.forEachIndexed { local, item ->
                    CarriedContainerAccess.interactionSlot(menu, CarriedContainerAccess.nativeSlotCount(menu) + binding.bankId * 27 + local)?.set(item.copy())
                }
            }
            bindings.filter { it.token !in incoming }.forEach {
                CarriedContainerClientState.accept(it.copy(requestId = 0, status = 5))
            }
            if (applyNative) {
                snapshot.stock.playerInventory.forEachIndexed { index, item -> player.inventory.setItem(index, item.copy()) }
                menu.carried = snapshot.stock.cursor.copy()
            }
            if (snapshot.status != 0) denied(snapshot.status)
        }
        if (result == null) actions.receiveStock(receipt, apply) else actions.receiveSemantic(receipt, result, apply)
    }
}

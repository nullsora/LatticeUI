package com.nullsora.latticeui.client.actions

import com.nullsora.latticeui.api.client.commands.HostCommandPort

import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState

import com.nullsora.latticeui.shared.menu.NativeMenuAccess as CarriedContainerAccess
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.actions.HostInventoryIntent
import com.nullsora.latticeui.shared.actions.HostCommandModel as HostCommands
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import com.nullsora.latticeui.api.commands.*
import net.minecraft.client.Minecraft
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.shared.carried.RestoreScope
import com.nullsora.latticeui.shared.layout.LayoutScope
import net.minecraft.Util
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import java.util.UUID

/** Shared authority/input seam. Screens still run the original native gesture algorithms. */
internal class ClientHostInteraction(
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
                ClientActionTransport.current.send(HostInventoryIntent(menu.containerId, command.epoch, command.revision,
                    command.sequence, if (intent.slot < CarriedContainerAccess.nativeSlotCount(menu)) intent.tokens.filter { it in current }
                    else intent.tokens, intent.slot, intent.button, intent.type, command.nativeStateId))
            }
            is HostAction.Semantic -> {
                ClientActionTransport.current.send(HostCommands.Request(menu.containerId, host, epoch,
                    command.revision, command.sequence, command.nativeStateId, intent.id, intent.schema, intent.parameters))
            }
        }
    }, cancelGesture)
    private val fifo: HostActionQueue<HostAction> get() = actions.fifo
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
            if (!CarriedContainerAccess.supportsCommands(menu)) CommandAvailability.Unavailable(CommandRejection.UNAVAILABLE)
            else ClientHostCommands.availability(it, kind)
        }, { ensureBinding() })

    private fun ensureBinding(): Boolean =
            when {
                bindingDenied || fifo.isClosed -> false
                host > 0 || binding -> true
                fifo.busy -> false
                else -> {
                    val listener = Minecraft.getInstance().connection
                    if (listener == null || listener.connection !== connection || !ClientActionTransport.current.supports(HostCommands.Bind(menu.containerId, attach))) false
                    else {
                        binding = true; fifo.holdBinding()
                        ClientActionTransport.current.send(HostCommands.Bind(menu.containerId, attach)); true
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
        } else actions.receiveSemantic(HostActionQueue.Receipt(host, 0, result.sequence, menu.stateId, 0), result.result) {}
    }

    fun close() {
        if (fifo.isClosed) return
        actions.close()
        if ((host > 0 || binding) && connection?.isConnected == true && Minecraft.getInstance().connection?.connection === connection)
            ClientActionTransport.current.send(HostCommands.Retire(attach, host))
        binding = false
        boundInventoryRequest = null
    }

    fun accept(snapshot: HostStockReceipt) {
        acceptStock(snapshot)
    }
    private fun acceptStock(snapshot: HostStockReceipt, result: CommandFinal<ByteArray>? = null) {
        if (!live() || snapshot.containerId != menu.containerId || snapshot.stock.epoch != epoch || snapshot.stock.owner != player.uuid) return
        val bindings = CarriedContainerClientState.accesses.filter { it.containerId == menu.containerId && it.epoch == epoch }
        // A pre-Ready tick is not the associated stock receipt for the new bank.
        if (waitingStock && bindings.any { binding -> snapshot.stock.banks.none { it.token == binding.token } }) return
        val receipt = HostActionQueue.Receipt(snapshot.stock.epoch, snapshot.stock.revision,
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

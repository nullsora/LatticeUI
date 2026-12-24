package com.nullsora.latticeui.client.actions

import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryStatus

import com.nullsora.latticeui.client.actions.carried.ClientBankMirror
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlot
import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState
import com.nullsora.latticeui.client.actions.carried.matchesGrant
import com.nullsora.latticeui.client.extensions.ClientModuleInventoryHost

import com.nullsora.latticeui.shared.menu.NativeMenuAccess as CarriedContainerAccess
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.HostCommandModel as HostCommands
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.api.commands.*
import net.minecraft.client.Minecraft
import com.nullsora.latticeui.api.LayoutKind
import net.minecraft.Util
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** Shared authority/input seam. Screens still run the original native gesture algorithms. */
internal class ClientHostInteraction(
    private val menu: AbstractContainerMenu,
    private val player: Player,
    private val live: () -> Boolean,
    private val cancelGesture: () -> Unit,
    private val collectionScope: () -> List<Long> = { emptyList() },
    private val materialScope: () -> List<Long> = { emptyList() },
    private val dynamicScope: () -> List<DynamicSlotGroupRef> = { emptyList() },
    private val maySynchronizeInventory: () -> Boolean = { false },
    private val inventoryChanged: () -> Unit = {},
    private val carriedStockChanged: () -> Unit = {},
    private val denied: (Int) -> Unit,
) {
    private val connection = Minecraft.getInstance().connection?.connection
    private val attach = CarriedContainerClientState.nextRequestId()
    private var host = 0L
    private var binding = false
    private var bindingDenied = false
    private val requestedModules = linkedMapOf<String, Any>()
    private val unavailableModules = mutableMapOf<String, Any>()
    private var changingModule: String? = null
    private var promotingInventory = false
    private var boundInventoryRequest: ((Long) -> Unit)? = null
    private var retiringPreferredBank: CarriedAccessModel.State? = null
    private val actions = HostActionSession({ menu.stateId }, { command ->
        when (val intent = command.intent) {
            is HostAction.Click -> {
                val current = CarriedContainerClientState.readyTokens(menu.containerId)
                ClientActionTransport.current.send(intent.toIntent(command, menu.containerId, CarriedContainerAccess.nativeSlotCount(menu), current))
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
    val waitingStock get() = fifo.waitingStock || promotingInventory
    val busy get() = fifo.busy
    val deliveringCurrentReceipt get() = actions.deliveringCurrentReceipt

    val moduleInventory: ClientModuleInventoryHost = object : ClientModuleInventoryHost {
        override fun synchronize(expanded: Map<String, Any>) {
            if (!live() || !maySynchronizeInventory() || busy || changingModule != null || fifo.isClosed) return
            unavailableModules.entries.removeIf { (type, owner) -> expanded[type] !== owner }
            val removed = requestedModules.entries.firstOrNull { (type, owner) -> expanded[type] !== owner }
            val added = expanded.entries.firstOrNull { (type, owner) ->
                requestedModules[type] !== owner && unavailableModules[type] !== owner
            }
            val change = removed ?: added ?: return
            val expanding = removed == null
            val type = change.key
            val owner = change.value
            if (expanding && !CarriedContainerAccess.hasStandardClickPolicy(menu)) {
                unavailableModules[type] = owner
                return
            }
            if (!ensureBinding()) {
                if (expanding) unavailableModules[type] = owner
                return
            }
            changingModule = type
            promotingInventory = expanding && epoch == 0L
            actions.expandInventory(type, expanding, live) { result ->
                changingModule = null
                promotingInventory = false
                when (result) {
                    is CommandFinal.Completed -> if (expanding) requestedModules[type] = owner else requestedModules.remove(type)
                    is CommandFinal.Rejected -> {
                        // A changed native state has already been corrected. Qualify again on
                        // the next tick; in particular, don't silently lose a necessary collapse.
                        if (result.reason != CommandRejection.REFRESH_REQUIRED) {
                            if (expanding) unavailableModules[type] = owner
                            else close()
                        }
                    }
                }
            }
        }

        override fun group(type: String, owner: Any) = ClientBankMirror.dynamicSlots(menu)?.group(type)
            ?.takeIf { requestedModules[type] === owner }

        override fun status(type: String, owner: Any): ModuleInventoryStatus = when {
            group(type, owner) != null -> ModuleInventoryStatus.READY
            fifo.isClosed || requestedModules[type] === owner || unavailableModules[type] === owner -> ModuleInventoryStatus.UNAVAILABLE
            else -> ModuleInventoryStatus.WAITING
        }

        override fun geometryChanged() {
            cancelNativeCallbacks()
            cancelGesture()
        }
    }

    fun bind(epoch: Long) {
        if (this.epoch == 0L && host > 0) fifo.promote(epoch) else fifo.bind(epoch)
        this.epoch = epoch
    }
    fun awaitRetiredBankStock(grant: CarriedAccessModel.State) {
        retiringPreferredBank = grant
        fifo.awaitCorrectedStock()
    }
    fun submit(slot: Slot?, index: Int, button: Int, type: ClickType) {
        val dynamic = (slot as? ClientDynamicSlot)?.target
        // A removed projection must not turn into a native outside click or another slot.
        if (dynamic != null && CarriedContainerAccess.interactionSlot(menu, index) !== slot) return
        actions.submitClick(CarriedContainerClientState.readyTokens(menu.containerId), index, button, type,
            collectionScope, dynamic, dynamicScope, materialScope)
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
    fun commandPort(moduleType: String, kind: LayoutKind, carried: Boolean = false, maySubmit: () -> Boolean): HostCommandPort =
        actions.port(moduleType, { live() && maySubmit() }, {
            val dynamic = (carried || moduleType in requestedModules) && CarriedContainerAccess.hasStandardClickPolicy(menu)
            if (CarriedContainerAccess.supportsCommands(menu) || dynamic) ClientHostCommands.availability(it, kind)
            else CommandAvailability.Unavailable(CommandRejection.UNAVAILABLE)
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
        val uncertainExpansion = action.promotesInventory && (result.result as? CommandFinal.Rejected)?.mayHaveApplied == true
        if (snapshot == null && (epoch > 0 || uncertainExpansion)) {
            action.complete(result.result)
            close() // No qualified stock: never release queued managed gestures speculatively.
        } else if (snapshot != null) {
            val promote = epoch == 0L && action.promotesInventory && snapshot.sequence == result.sequence && snapshot.stock.epoch > 0
            acceptStock(snapshot, result.result, promote)
        } else actions.receiveSemantic(HostActionQueue.Receipt(host, 0, result.sequence, menu.stateId, 0), result.result) {}
    }

    fun close() {
        if (fifo.isClosed) return
        actions.close()
        if ((host > 0 || binding) && connection?.isConnected == true && Minecraft.getInstance().connection?.connection === connection)
            ClientActionTransport.current.send(HostCommands.Retire(attach, host))
        binding = false
        requestedModules.clear()
        unavailableModules.clear()
        changingModule = null
        promotingInventory = false
        boundInventoryRequest = null
        retiringPreferredBank = null
    }

    fun accept(snapshot: HostStockReceipt) {
        acceptStock(snapshot)
    }
    private fun acceptStock(snapshot: HostStockReceipt, result: CommandFinal<ByteArray>? = null, promote: Boolean = false) {
        val stock = snapshot.stock
        if (!live() || snapshot.containerId != menu.containerId || stock.owner != player.uuid ||
            !promote && stock.epoch != epoch) return
        val bindings = CarriedContainerClientState.stockBindings(this, menu.containerId, stock.epoch)
        val retired = retiringPreferredBank
        if (retired != null && (snapshot.status != 0 || stock.banks.any { it.token == retired.token })) return
        // A pre-Ready tick is not the associated stock receipt for the new bank.
        if (waitingStock && bindings.any { binding ->
                stock.banks.none { it.matchesGrant(binding) }
            }) return
        val receipt = HostActionQueue.Receipt(snapshot.stock.epoch, snapshot.stock.revision,
            snapshot.sequence, snapshot.nativeStateId, snapshot.status)
        val apply: (Boolean) -> Unit = { applyNative ->
            if (retiringPreferredBank === retired) retiringPreferredBank = null
            if (promote) {
                epoch = stock.epoch
                ClientBankMirror.confirmClientHost(menu, epoch)
            }
            val incoming = stock.banks.filter { bank -> bindings.any(bank::matchesGrant) }.associateBy { it.token }
            incoming.values.forEach { bank ->
                if (bank.extension != null) return@forEach
                val binding = bindings.first { bank.matchesGrant(it) }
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
            val appliedCursor = if (applyNative) stock.cursor else ItemStack.EMPTY
            ClientBankMirror.dynamicSlots(menu)?.let { mirror ->
                val changedDynamic = mirror.apply(stock.dynamicGroups, appliedCursor)
                val changedCarried = mirror.applyCarried(incoming.mapNotNull { (token, bank) ->
                    bank.extension?.let { token to it }
                }.toMap(), appliedCursor)
                if (changedDynamic) {
                    moduleInventory.geometryChanged()
                    inventoryChanged()
                }
                if (changedCarried) carriedStockChanged()
            }
            if (snapshot.status != 0) denied(snapshot.status)
            if (result == null) CarriedContainerClientState.appliedStock(this, snapshot)
        }
        if (result == null) actions.receiveStock(receipt, apply) else actions.receiveSemantic(receipt, result, promote, apply)
    }
}

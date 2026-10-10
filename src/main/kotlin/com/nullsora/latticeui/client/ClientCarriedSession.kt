package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedInteractionPackets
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

/** The two layouts prepare/commit their own presentation; only ClientState owns authority. */
internal interface CarriedHostView {
    val screen: AbstractContainerScreen<*>
    val menu: AbstractContainerMenu get() = screen.menu
    val interactions: ClientCarriedInteraction
    fun mayAccept(requestId: Long, restoring: Boolean): Boolean
    fun prepare(grant: CarriedContainerPackets.State, restoring: Boolean): PreparedCarriedView?
    fun reject(requestId: Long)
    fun denied(grant: CarriedContainerPackets.State) { reject(grant.requestId) }
    fun resolvedRestore(accepted: List<CarriedContainerPackets.State>) {}
    fun invalidated(grant: CarriedContainerPackets.State)
    fun lifecycleEnded()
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
    private data class Intent(val tokens: List<Long>, val slot: Int, val button: Int, val type: ClickType)
    private val fifo = CarriedInteractionSession<Intent>({ menu.stateId }, { command ->
        val intent = command.intent
        val current = CarriedContainerClientState.readyTokens(menu.containerId)
        PacketDistributor.sendToServer(CarriedInteractionPackets.Intent(menu.containerId, command.epoch, command.revision,
            command.sequence, if (intent.slot < CarriedContainerAccess.nativeSlotCount(menu)) intent.tokens.filter { it in current }
            else intent.tokens, intent.slot, intent.button, intent.type, command.nativeStateId))
    }, cancelGesture)
    var epoch = 0L; private set
    private var event: CarriedInputFrame? = null
    val waitingStock get() = fifo.waitingStock
    val busy get() = fifo.busy

    fun bind(epoch: Long) { fifo.bind(epoch); this.epoch = epoch }
    fun submit(slot: Int, button: Int, type: ClickType) {
        fifo.submit(Intent(CarriedContainerClientState.readyTokens(menu.containerId), slot, button, type))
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
    fun close() = fifo.close()

    fun accept(snapshot: CarriedInteractionPackets.Snapshot) {
        if (!live() || snapshot.containerId != menu.containerId || snapshot.stock.epoch != epoch || snapshot.stock.owner != player.uuid) return
        val bindings = CarriedContainerClientState.accesses.filter { it.containerId == menu.containerId && it.epoch == epoch }
        // A pre-Ready tick is not the associated stock receipt for the new bank.
        if (waitingStock && bindings.any { binding -> snapshot.stock.banks.none { it.token == binding.token } }) return
        fifo.receive(CarriedInteractionSession.Receipt(snapshot.stock.epoch, snapshot.stock.revision,
            snapshot.sequence, snapshot.nativeStateId, snapshot.status)) { applyNative ->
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
    }
}

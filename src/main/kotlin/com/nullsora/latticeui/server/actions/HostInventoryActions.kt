package com.nullsora.latticeui.server.actions


import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.carried.ServerReplyPort
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.shared.actions.CarriedStockSnapshot
import com.nullsora.latticeui.shared.actions.HostStockReceipt as Snapshot
import com.nullsora.latticeui.shared.actions.HostInventoryIntent as Intent

import com.nullsora.latticeui.LatticeUI
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.ItemStack

/** Serial authoritative intents for both managed hosts. No virtual address enters native client prediction. */
internal object HostInventoryActions {
    fun intentOnServer(player: ServerPlayer, intent: Intent): Snapshot {
        val menu = player.containerMenu
        val access = CarriedContainerAccess.controller(menu)
        // Do not observe, broadcast or consume sequence on a different owner/stage.
        if (!CarriedContainerAccess.acceptsEpoch(player, intent.containerId, intent.epoch) || access.operationDepth != 0 || access.actions.executing)
            return rejected(player, intent)
        return access.actions.dispatch(player, menu, intent.sequence, { completion ->
            completion.associate { commit(player, intent.sequence, 4) } ?: rejected(player, intent)
        }) { completion ->
            var status = 4
            carriedStockSnapshot(player) // External stock is refreshed before validating its version.
            if (CarriedContainerAccess.acceptsEpoch(player, intent.containerId, intent.epoch) &&
                intent.revision == access.revision && intent.nativeStateId == menu.stateId) {
                access.intentDispatch = true
                try {
                    status = if ((intent.slot >= CarriedContainerAccess.nativeSlotCount(menu) || intent.dynamicTarget != null) &&
                        !CarriedContainerAccess.hasStandardClickPolicy(menu) && intent.action in listOf(ClickType.PICKUP_ALL, ClickType.QUICK_CRAFT)) 8
                    else if (CarriedContainerAccess.click(player, intent.tokens, intent.slot, intent.button, intent.action,
                            intent.containerId, intent.collectionScope, intent.dynamicTarget, intent.dynamicCollectionScope,
                            intent.materialScope)) 0 else 4
                } catch (failure: Throwable) {
                    CarriedContainerAccess.nativeInventory.resetQuickCraft(menu)
                    completion.associate { commit(player, intent.sequence, 4) }?.let { receipt ->
                        ServerReplyPort.current.send(player, receipt)
                    }
                    throw failure
                } finally {
                    access.intentDispatch = false
                }
            }
            if (status != 0) CarriedContainerAccess.nativeInventory.resetQuickCraft(menu)
            completion.associate { commit(player, intent.sequence, status) } ?: rejected(player, intent)
        } ?: rejected(player, intent)
    }

    // No associated native full exists for an unqualified request. Never let this empty
    // denial claim the client's current state and overwrite its inventory/cursor.
    private fun rejected(player: ServerPlayer, intent: Intent) = Snapshot(intent.containerId, intent.sequence, 4, -1,
        CarriedStockSnapshot(intent.epoch, intent.revision, ItemStack.EMPTY, emptyList(), List(41) { ItemStack.EMPTY }, player.uuid))

    fun sendSnapshot(player: ServerPlayer, onlyChanged: Boolean = false) {
        if (player.hasDisconnected()) return
        synchronizeOnServer(player, onlyChanged)?.let { receipt ->
            ServerReplyPort.current.send(player, receipt)
        }
    }
    /** Same synchronization boundary used by ticks and Ready/Close; reads never send recursively. */
    fun synchronizeOnServer(player: ServerPlayer, onlyChanged: Boolean = false): Snapshot? {
        return commit(player, null, 0, onlyChanged)
    }

    fun associateCommandOnServer(player: ServerPlayer, sequence: Long): Snapshot? = commit(player, sequence, 0)

    /** One owner for native full + associated custom stock. Observation itself never sends. */
    private fun commit(player: ServerPlayer, sequence: Long?, status: Int, onlyChanged: Boolean = false): Snapshot? {
        val menu = player.containerMenu
        val access = CarriedContainerAccess.controller(menu)
        if (!CarriedContainerAccess.acceptsEpoch(player, menu.containerId, access.epoch) ||
            access.operationDepth != 0 || sequence == null && !access.stockEstablished) return null
        // A qualified Intent needs an associated native correction even before the first
        // Ready. Its independent stock is still empty; unsolicited pending ticks stay silent.
        val stock = carriedStockSnapshot(player)
        if (player.containerMenu !== menu || !CarriedContainerAccess.acceptsEpoch(player, menu.containerId, stock.epoch)) return null
        if (onlyChanged && stock.revision == access.sentStockRevision) return null
        CarriedContainerAccess.nativeInventory.fullState(menu) // Associated vanilla contents/cursor precede the custom receipt on the same connection.
        if (player.containerMenu !== menu || !CarriedContainerAccess.acceptsEpoch(player, menu.containerId, stock.epoch) ||
            access.revision != stock.revision) return null
        access.sentStockRevision = stock.revision
        CarriedContainerAccess.flushInvalidations(player)
        return Snapshot(menu.containerId, sequence ?: access.lastIntentSequence, status, menu.stateId, stock)
    }
}

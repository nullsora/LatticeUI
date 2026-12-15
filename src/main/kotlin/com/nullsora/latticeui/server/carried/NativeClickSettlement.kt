package com.nullsora.latticeui.server.carried

import com.nullsora.latticeui.api.server.inventory.ModuleSlotIdentity
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerAccess.BankSession
import com.nullsora.latticeui.server.CarriedContainerAccess.CarriedContainerInventory
import com.nullsora.latticeui.server.CarriedContainerAccess.CarriedMenuSession
import com.nullsora.latticeui.server.CarriedContainerAccess.SLOT_COUNT
import com.nullsora.latticeui.server.CarriedContainerAccess.SOURCE_SLOT_COUNT
import com.nullsora.latticeui.server.CarriedContainerAccess.nativeInventory
import com.nullsora.latticeui.server.recipe.RecipeMaterials
import com.nullsora.latticeui.shared.menu.CarriedContainerSlots
import com.nullsora.latticeui.shared.carried.CarriedSlotRole
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import com.nullsora.latticeui.shared.carried.carriedDynamicGroup
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ResultSlot
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.neoforged.neoforge.items.SlotItemHandler
import net.neoforged.neoforge.items.wrapper.InvWrapper
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper
import java.util.function.BooleanSupplier
import java.util.function.Supplier

/** One authorized invocation of native click. Enrollment and distribution remain in the Menu;
 * this scope lends it real targets and accounts for any effects that can outlive a callback. */
internal class NativeClickSettlement(
    private val menu: AbstractContainerMenu,
    private val owner: ServerPlayer,
    private val access: CarriedMenuSession,
    private val dynamicCells: DynamicModuleInventory.Operation?,
) {
    companion object {
        @JvmStatic fun active(menu: AbstractContainerMenu): NativeClickSettlement? =
            ((menu as? CarriedContainerSlots)?.`latticeui$carriedAccess`()?.authority as? CarriedMenuSession)?.activeClick

        fun firstDynamicSlot(menu: AbstractContainerMenu) =
            CarriedContainerAccess.nativeSlotCount(menu) + MAX_CARRIED_BANKS * SLOT_COUNT
    }

    private val epoch = access.epoch
    private val host = access.commandHost
    private val connection = owner.connection
    private val firstExternal = CarriedContainerAccess.nativeSlotCount(menu)
    private val firstDynamic = firstDynamicSlot(menu)
    private var pickupRejected = false
    private var drag: Drag? = null
    private var cursorDeferred = false
    private var collection: Collection? = null
    val collectionCandidates get() = collection?.candidates

    private var refill: RecipeMaterials.Refill? = null

    fun takeMaterial(player: ServerPlayer, template: ItemStack): ItemStack =
        if (player === owner && stageUsable()) refill?.takeOne(template) ?: ItemStack.EMPTY else ItemStack.EMPTY

    internal fun run(slot: Int, button: Int, type: ClickType, bankCollection: Set<Long>, dynamicCollection: List<Slot>,
                     materialScope: List<Long>): Boolean {
        val targetCell = dynamicCell(slot)
        val dynamicTarget = targetCell?.entry?.slot
        val carriedTarget = targetCell?.carried
        val management = carriedTarget?.role == CarriedSlotRole.UPGRADE
        if (management && (carriedTarget?.beforeClick == null || type != ClickType.PICKUP && type != ClickType.QUICK_MOVE)) return false
        access.activeClick = this
        access.authorized = true
        CarriedContainerAccess.beginOperation(menu)
        var restores = emptyMap<BankSession, List<CarriedContainerAccess.RestoreTicket>>()
        try {
            if (!CarriedContainerAccess.beforeClick(owner, menu, slot, button, type)) return false
            if (dynamicTarget != null && !isSlotUsable(dynamicTarget)) return false
            if (dynamicTarget is ResultSlot && materialScope.isNotEmpty()) {
                val pages = RecipeMaterials.pages(owner, materialScope) ?: return false
                refill = RecipeMaterials.Refill(owner, pages) { isSlotUsable(dynamicTarget) }
            }
            restores = access.banks.values.mapNotNull { bank ->
                bank.session?.takeIf { session ->
                    session.extension != null && session.ready && (refill != null && session.token in materialScope || when (type) {
                        ClickType.PICKUP_ALL -> session.token in bankCollection
                        ClickType.QUICK_CRAFT -> AbstractContainerMenu.getQuickcraftHeader(button) == 2
                        else -> targetCell?.module == carriedDynamicGroup(session.token)
                    })
                }
            }.associateWith(CarriedContainerAccess::extensionTickets)
            if (dynamicTarget != null && carriedTarget != null) {
                val explicit = type != ClickType.QUICK_CRAFT && type != ClickType.PICKUP_ALL
                if (explicit && carriedTarget.beforeClick?.beforeClick(menu, type, button) { isSlotUsable(dynamicTarget) } == true) {
                    nativeInventory.resetQuickCraft(menu)
                    return true
                }
                if (management || !isSlotUsable(dynamicTarget)) return false
            }
            if (type == ClickType.PICKUP_ALL) collection = collectView(bankCollection, dynamicCollection)
            nativeInventory.click(menu, slot >= firstExternal, slot, button, type, owner)
            return !pickupRejected
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath ||
                dynamicTarget == null && dynamicCollection.isEmpty() && drag == null) throw failure
            access.dynamic.invalidateFailedAction(dynamicCells, failure)
            return false
        } finally {
            access.activeClick = null
            try {
                restores.forEach { (session, tickets) -> CarriedContainerAccess.refreshExtensionTickets(session, tickets) }
            } finally {
                try {
                    CarriedContainerAccess.endOperation(menu)
                } finally {
                    try {
                        if (cursorDeferred) nativeInventory.finishRemovedCursor(menu, owner)
                    } finally {
                        access.authorized = false
                        access.revision++
                    }
                }
            }
        }
    }

    /** Close retires the lease immediately but returns the cursor only after writes settle. */
    fun deferRemovedCursor(player: Player): Boolean {
        if (player !== owner || player.containerMenu !== menu || dynamicCells == null || access.operationDepth == 0) return false
        cursorDeferred = true
        return true
    }

    internal fun dynamicCell(index: Int) = dynamicCells?.cells?.getOrNull(index - firstDynamic)

    fun resolveTarget(index: Int): Slot? = if (index < firstExternal) null
        else dynamicCell(index)?.entry?.slot ?: access.banks[(index - firstExternal) / SLOT_COUNT]
            ?.takeIf { it.usable }?.slots?.getOrNull((index - firstExternal) % SLOT_COUNT)

    /** The native one-cell drag recurses using Slot.index; the original wrapper is unchanged. */
    fun nativeIndex(slot: Slot, index: Int): Int {
        val current = dynamicCells ?: return index
        if (!isSlotUsable(slot)) return -1
        return current.indexBySlot[slot]?.let { firstDynamic + it } ?: index
    }

    private fun ownsStage() = access.activeClick === this && access.owner === owner && access.epoch == epoch &&
        access.commandHost === host && owner.containerMenu === menu && owner.connection === connection

    private fun stageUsable() =
        ownsStage() && CarriedContainerAccess.acceptsEpoch(owner, menu.containerId, epoch) && ownsStage()

    fun isSlotUsable(slot: Slot): Boolean {
        val current = dynamicCells ?: return true
        if (!stageUsable()) return false
        val cell = current.cell(slot)
        return (cell == null || access.dynamic.stillValid(cell)) && ownsStage()
    }

    /** Only an unhandled callback can fall through to the next native branch. The native
     * code keeps its hand reference, so even an equal replacement cannot be used by it. */
    fun handlePickupHook(slot: Slot, clicked: ItemStack, cursor: ItemStack, invoke: BooleanSupplier): Boolean {
        val cell = dynamicCells?.cell(slot) ?: return invoke.asBoolean
        val expectedClicked = clicked.copy()
        val expectedCursor = cursor.copy()
        if (invoke.asBoolean) return true
        val live = isSlotUsable(slot) && access.dynamic.cellItemSafely(cell)?.let { ItemStack.matches(expectedClicked, it) } == true &&
            ownsStage() && menu.carried === cursor && ItemStack.matches(expectedCursor, cursor)
        if (!live) pickupRejected = true
        return !live
    }

    fun mayNotifyPickupSlot(slot: Slot): Boolean = !pickupRejected && isSlotUsable(slot)

    private class Drag(val cursor: ItemStack, val allocation: ItemStack) {
        val startCount = allocation.count
        fun matches(live: ItemStack) = live === cursor && ItemStack.isSameItemSameComponents(live, allocation)
    }

    fun beginDrag(cursor: ItemStack, allocation: ItemStack) {
        if (dynamicCells != null) drag = Drag(cursor, allocation)
    }

    fun dragEnrollmentCount(count: Int): Int = drag?.startCount ?: count

    fun isCarriedStorage(slot: Slot): Boolean = dynamicCells?.cell(slot)?.carried?.role == CarriedSlotRole.STORAGE

    fun canContinueDrag(slot: Slot, cursor: ItemStack): Boolean =
        dynamicCells?.cell(slot)?.carried?.role != CarriedSlotRole.UPGRADE &&
            isSlotUsable(slot) && drag?.let { it.matches(cursor) && cursor === menu.carried } != false

    fun dragRemainder(proposed: ItemStack): ItemStack = if (drag == null) proposed else menu.carried

    private class DragWrite(val previous: ItemStack, val proposed: ItemStack, val reserved: Int)

    fun writeDragCell(slot: Slot, proposed: ItemStack, write: Runnable) {
        val current = drag ?: return write.run()
        if (!isSlotUsable(slot)) return
        val cell = dynamicCells?.cell(slot)
        val previous = if (cell == null) slot.item.copy() else access.dynamic.cellItemSafely(cell) ?: return
        if (!ownsStage() || !current.matches(menu.carried) || !ItemStack.isSameItemSameComponents(current.cursor, proposed) ||
            !previous.isEmpty && !ItemStack.isSameItemSameComponents(previous, proposed)) return
        val amount = proposed.count - previous.count
        if (amount !in 0..current.cursor.count) return
        // The setter can mutate its input or close the Menu. Commit the debit before
        // calling it and keep independent evidence for a possible failure.
        val reservation = DragWrite(previous, proposed.copy(), amount)
        if (amount > 0) current.cursor.shrink(amount)
        try {
            write.run() // A normally returning native setter has accepted the write.
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            refundFailedWrite(current, slot, cell, reservation)
            throw failure
        }
    }

    private fun refundFailedWrite(drag: Drag, slot: Slot, cell: DynamicModuleInventory.Cell?, write: DragWrite) {
        if (write.reserved == 0) return
        // Inspect the wrapper that actually received the write, even if it is now retired.
        // Never resolve the address against a successor group or refund unreadable stock.
        val actual = if (cell == null) {
            try {
                slot.item.copy()
            } catch (failure: Throwable) {
                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                return
            }
        } else access.dynamic.cellItemSafely(cell) ?: return
        val committed = when {
            ItemStack.matches(actual, write.previous) -> 0
            actual.isEmpty || ItemStack.isSameItemSameComponents(actual, write.proposed) ->
                (actual.count - write.previous.count).coerceIn(0, write.reserved)
            else -> write.reserved // Callback may have transformed the accepted contents.
        }
        val refund = write.reserved - committed
        if (refund == 0) return
        val cursor = menu.carried
        when {
            cursor === drag.cursor && cursor.isEmpty -> menu.carried = write.proposed.copyWithCount(refund)
            cursor === drag.cursor && ItemStack.isSameItemSameComponents(cursor, write.proposed) -> cursor.grow(refund)
            else -> nativeInventory.returnToPlayer(owner, write.proposed.copyWithCount(refund))
        }
    }

    fun canEnroll(slots: Set<Slot>, candidate: Slot): Boolean {
        if (dynamicCells?.cell(candidate)?.carried?.role == CarriedSlotRole.UPGRADE || !isSlotUsable(candidate)) return false
        if (slots.isEmpty()) return true
        val cell = stockCell(candidate)
        return slots.none { stockCell(it) == cell }
    }

    private class Collection(val candidates: List<Slot>, val banks: Map<CarriedContainerInventory, BankSession>) {
        private var cursor: ItemStack? = null
        private var sample = ItemStack.EMPTY

        fun capture(stack: ItemStack) {
            cursor = stack
            sample = stack.copy()
        }

        fun matches(stack: ItemStack) = stack === cursor && ItemStack.isSameItemSameComponents(stack, sample)
    }

    fun captureCollectionCursor(cursor: ItemStack) {
        collection?.capture(cursor)
    }

    fun canScanCollectionCell(slot: Slot): Boolean =
        collection?.let { ownsStage() && it.matches(menu.carried) && isSlotUsable(slot) } ?: true

    fun takeCollectionCell(slot: Slot, take: Supplier<ItemStack>): ItemStack {
        val scan = collection ?: return take.get()
        if (!scan.matches(menu.carried) || !stageUsable()) return ItemStack.EMPTY
        val bank = slot.container as? CarriedContainerInventory
        val cell = dynamicCells?.cell(slot)
        if (bank != null && scan.banks[bank]?.let(bank::canCollect) != true) return ItemStack.EMPTY
        if (cell != null && !access.dynamic.stillValid(cell)) return ItemStack.EMPTY
        if (!ownsStage() || !scan.matches(menu.carried)) return ItemStack.EMPTY

        // safeTake owns extraction and onTake. Its returned stack is the only evidence of
        // an outstanding transfer: never infer a refund from count arguments or a thrown callback.
        val taken = take.get()
        if (taken.isEmpty) return taken
        val live = menu.carried
        if (taken === live) return ItemStack.EMPTY // The callback already installed this exact transfer.
        val compatible = ownsStage() && !live.isEmpty && ItemStack.isSameItemSameComponents(live, taken)
        val count = taken.count
        val credit = if (compatible) minOf(count, (live.maxStackSize - live.count).coerceAtLeast(0)) else 0
        if (scan.matches(live) && credit == count) return taken // Normal native grow.

        // Never grow the scan's retired reference or overwrite a callback's different variant.
        // Returning EMPTY suppresses only vanilla's grow; the native scan still controls order.
        val remainder = taken.copyWithCount(count - credit)
        if (credit > 0) live.grow(credit)
        if (!remainder.isEmpty) nativeInventory.returnToPlayer(owner, remainder)
        return ItemStack.EMPTY
    }

    /** Keep the native scan order, then authorized banks by token, then dynamic cells in provider order. */
    private fun collectView(scope: Set<Long>, dynamic: List<Slot>): Collection {
        val seen = hashSetOf<ModuleSlotIdentity>()
        val banks = access.banks.values.mapNotNull { bank ->
            (bank.session ?: bank.finishing)?.takeIf { bank.usable && it.token in scope }?.let { bank to it }
        }.sortedBy { it.second.token }
        val candidates = (menu.slots.toList() + banks.flatMap { (bank, session) ->
            if (session.extension != null) access.dynamic.carriedCollection(session.token) else bank.slots
        } + dynamic.filterNot { it is ResultSlot }).filter { seen.add(stockCell(it)) }
        return Collection(candidates, banks.toMap())
    }

    private fun stockCell(slot: Slot): ModuleSlotIdentity =
        dynamicCells?.cell(slot)?.entry?.identity ?: ModuleSlotIdentity(stockIdentity(slot), slot.containerSlot)

    private fun stockIdentity(slot: Slot): Any = when (slot.javaClass.getMethod("getItem").declaringClass) {
        SlotItemHandler::class.java -> {
            val handler = (slot as SlotItemHandler).itemHandler
            when (handler.javaClass) {
                InvWrapper::class.java -> (handler as InvWrapper).inv
                PlayerMainInvWrapper::class.java -> (handler as PlayerMainInvWrapper).inventoryPlayer
                else -> handler // Same handler aliases known; arbitrary wrapper relationships are unknown.
            }
        }
        Slot::class.java -> (slot.container as? CarriedContainerInventory)?.stockIdentity ?: slot.container
        else -> slot
    }

    /** External Shift only reaches the real player range. Native targets keep native Shift. */
    fun quickMove(index: Int, player: Player, original: Supplier<ItemStack>): ItemStack {
        val slot = resolveTarget(index) ?: return original.get()
        if (!isSlotUsable(slot) || !slot.hasItem() || !slot.mayPickup(player) || player is ServerPlayer &&
            (menu !== player.containerMenu || !access.authorized)) return ItemStack.EMPTY
        // The shared host borrows the backpack's native Shift range, not its authority.
        if (menu !== player.inventoryMenu && !CarriedContainerAccess.hasNativeShape(player.inventoryMenu)) return ItemStack.EMPTY
        val dynamic = dynamicCell(index)
        if (dynamic != null) {
            if (dynamic.carried?.role == CarriedSlotRole.UPGRADE || !isSlotUsable(slot)) return ItemStack.EMPTY
            val identity = dynamic.entry.identity
            if (identity.storage === player.inventory && identity.cell in 0 until SOURCE_SLOT_COUNT) return ItemStack.EMPTY
            // Loop against current authority, not vanilla's unqualified getItem after onTake.
            do {
                val moved = nativeInventory.moveDynamicToPlayer(menu, player, slot)
            } while (!moved.isEmpty && isSlotUsable(slot) && ItemStack.isSameItem(slot.item, moved))
            return ItemStack.EMPTY
        }
        val item = slot.item
        val before = item.copy()
        if (!nativeInventory.moveToPlayer(menu, player, item)) return ItemStack.EMPTY
        if (item.isEmpty) slot.setByPlayer(ItemStack.EMPTY, before) else slot.setChanged()
        slot.onTake(player, item)
        return before
    }
}

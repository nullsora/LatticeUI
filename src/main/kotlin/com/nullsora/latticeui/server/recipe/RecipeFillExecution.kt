package com.nullsora.latticeui.server.recipe

import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.CommandRejection
import com.nullsora.latticeui.api.commands.recipe.RecipeFillReport
import com.nullsora.latticeui.api.server.commands.ServerCommandContext
import com.nullsora.latticeui.api.server.recipe.RecipeFillTarget
import com.nullsora.latticeui.api.server.recipe.RecipeFillTargetAdapter
import com.nullsora.latticeui.api.server.recipe.RecipeInputChange
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialCell
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialStorage
import com.nullsora.latticeui.api.server.recipe.StorageSource
import com.nullsora.latticeui.server.CarriedContainerAccess
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** Settles one ticket-authorized plan. Only this execution owns the in-flight writes and recovery. */
internal class RecipeFillExecution private constructor(
    private val context: ServerCommandContext,
    private val adapter: RecipeFillTargetAdapter,
    private val snapshot: RecipeFillSnapshot,
    private val plan: RecipeFillPlanner.Plan,
) {
    companion object {
        fun execute(context: ServerCommandContext, adapter: RecipeFillTargetAdapter, snapshot: RecipeFillSnapshot,
                    result: RecipeFillPlanner.Result): CommandFinal<RecipeFillReport> {
            val (player, menu) = context.sender to context.menu
            if (player.containerMenu !== menu || !menu.stillValid(player) || !CarriedContainerAccess.hasNativeShape(menu) ||
                player.server.recipeManager.byKey(snapshot.recipe.id()).orElse(null) !== snapshot.recipe ||
                !snapshot.cells().all { ItemStack.matches(it.before, it.slot.item) })
                return CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED)
            return RecipeFillExecution(context, adapter, snapshot, requireNotNull(result.plan)).settle(result.report)
        }
    }

    private val player = context.sender
    private val menu = context.menu
    private val authority = CarriedContainerAccess.controller(menu)
    private val host = authority.commandHost
    private val returnKeys = snapshot.returns.map { it.key }.toSet()
    private val observed = snapshot.cells().distinctBy { it.key }.toList()
    // Preserve the source which won physical deduplication; never substitute another tier.
    private val selectedBanks = snapshot.extras.flatMap { bank -> bank.cells.map { it.key to bank } }.toMap()

    private class Held(val donor: RecipeStock, val stack: ItemStack, val after: ItemStack)
    private class Credit(val stack: ItemStack, var count: Long = 0)
    private val held = linkedMapOf<PhysicalCell, Held>()
    private var withdrawalAttempted = false
    private var refundsAttempted = false
    private var targetStarted = false
    private var routed = false
    private var failedReturn: PhysicalCell? = null

    private fun settle(report: RecipeFillReport): CommandFinal<RecipeFillReport> {
        CarriedContainerAccess.beginOperation(menu)
        val loans = linkedMapOf<CarriedContainerAccess.BankSession, List<CarriedContainerAccess.RestoreTicket>>()
        try {
            // Recipe cells are row-major, not an order for invoking donor callbacks.
            val pending = plan.takes.associateBy { it.cell.key }
            val donors = snapshot.original.asSequence() + snapshot.extras.asSequence().flatMap { it.cells.asSequence() }
            for (take in donors.mapNotNull { pending[it.key] }) {
                selectedBanks[take.cell.key]?.page?.session?.takeIf { it.extension != null }?.let {
                    loans.getOrPut(it) { CarriedContainerAccess.extensionTickets(it) }
                }
                if (!stillOwnsMenu() || !withdraw(take)) return rejectBeforePlacement()
            }
            // A real donor's remove/onTake can change an otherwise live target's capability.
            val target = liveTarget() ?: return rejectBeforePlacement()
            val changes = revalidateInputs(target) ?: return rejectBeforePlacement()
            if (!returnsAreReady(target) || !stillOwnsMenu()) return rejectBeforePlacement()
            if (changes.isNotEmpty()) {
                targetStarted = true
                target.applyInputs(context, snapshot.recipe, changes)
            }
            check(inputGridIsCurrent()) { "Recipe fill target changed during input placement" }
            if (plan.routed.isNotEmpty()) {
                // An insertion may legitimately consume an item without increasing any
                // observable stock. Never infer or compensate it from slot deltas.
                routed = true
                plan.routed.forEach(::route)
                check(inputGridIsCurrent()) { "Recipe fill target changed during routed material returns" }
            }
            plan.returns.forEach(::deposit)
            if (plan.returns.isNotEmpty())
                check(inputGridIsCurrent()) { "Recipe fill target changed during material returns" }
            return CommandFinal.Completed(report)
        } catch (failure: Throwable) {
            failure.rethrowIfFatal()
            if (routed) throw failure
            try { refundUncredited() }
            catch (compensation: Throwable) { failure.suppressCompensation(compensation) }
            if (targetStarted) {
                try { recoverDisplaced(failure) }
                catch (compensation: Throwable) { failure.suppressCompensation(compensation) }
            }
            throw failure
        } finally {
            try {
                loans.forEach { (session, tickets) -> CarriedContainerAccess.refreshExtensionTickets(session, tickets) }
            } finally {
                CarriedContainerAccess.endOperation(menu)
                if (authority.epoch > 0) authority.revision++
            }
        }
    }

    private fun rejectBeforePlacement(): CommandFinal.Rejected {
        refundUncredited()
        return CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = withdrawalAttempted)
    }

    private fun stillOwnsMenu(): Boolean = player.containerMenu === menu && authority.commandHost === host &&
        menu.stillValid(player) && CarriedContainerAccess.hasNativeShape(menu)

    private fun liveTarget(): RecipeFillTarget? {
        if (!stillOwnsMenu()) return null
        val live = adapter.resolve(context) ?: return null
        return live.takeIf { matchesTarget(it, it.inputs) && stillOwnsMenu() }
    }

    private fun matchesTarget(target: RecipeFillTarget, inputs: List<RecipeMaterialCell>): Boolean =
        target.generation == snapshot.generation && target.width == snapshot.width && target.height == snapshot.height &&
            target.returnStorage?.inventoryIdentity === snapshot.returnStorage && target.returnStorageFirst == snapshot.returnStorageFirst &&
            inputs.size == snapshot.inputs.size && inputs.indices.all { index ->
                val cell = inputs[index]
                snapshot.inputs[index].key == cell.identity
            }

    private fun inputGridIsCurrent(): Boolean {
        val target = liveTarget() ?: return false
        val inputs = target.inputs
        return matchesTarget(target, inputs) && inputs.indices.all {
            ItemStack.matches(inputs[it].slot.item, plan.grid[it])
        } && stillOwnsMenu()
    }

    private fun revalidateInputs(target: RecipeFillTarget): List<RecipeInputChange>? {
        val inputs = target.inputs
        if (!matchesTarget(target, inputs) ||
            player.server.recipeManager.byKey(snapshot.recipe.id()).orElse(null) !== snapshot.recipe ||
            !recipeAllowed(player, snapshot.recipe)) return null
        val changes = mutableListOf<RecipeInputChange>()
        for ((index, cell) in inputs.withIndex()) {
            val before = snapshot.inputs[index].before
            val slot = cell.slot
            val desired = plan.grid[index]
            if (!ItemStack.matches(before, slot.item)) return null
            if (!desired.isEmpty && (!slot.isActive || !slot.mayPlace(desired) || slot.getMaxStackSize(desired) < desired.count))
                return null
            if (ItemStack.matches(before, desired)) continue
            if (!before.isEmpty && (!slot.isActive || !slot.allowModification(player))) return null
            changes += RecipeInputChange(slot, before.copy(), desired.copy())
        }
        return changes
    }

    private fun qualifiedReturns(target: RecipeFillTarget): Map<PhysicalCell, Slot>? {
        val legal = target.returns
        if (legal.size > MAX_ORIGINAL_CELLS) return null
        val proofs = authority.banks.values.mapNotNull { it.session?.sourceStack }
        val qualified = linkedMapOf<PhysicalCell, Slot>()
        for (fresh in legal) {
            val key = fresh.identity
            if (key in returnKeys && proofs.none { it === fresh.slot.item }) qualified.putIfAbsent(key, fresh.slot)
        }
        return qualified.takeIf { stillOwnsMenu() }
    }

    private fun liveReturns(): Map<PhysicalCell, Slot>? = liveTarget()?.let(::qualifiedReturns)

    private fun route(stack: ItemStack) {
        var remainder = stack.copy()
        fun storage() {
            if (remainder.isEmpty) return
            val store = liveTarget()?.returnStorage ?: return
            if (store.inventoryIdentity === snapshot.returnStorage && stillOwnsMenu())
                remainder = store.refund(remainder)
        }
        if (snapshot.returnStorageFirst) storage()
        if (!remainder.isEmpty && player.isAlive && !player.hasDisconnected()) {
            // Use the native inventory's ordinary cells only, never the extra pages.
            for (empty in listOf(false, true)) for (cell in snapshot.returns) {
                if (remainder.isEmpty) return
                val slot = cell.slot
                if (slot.container !== player.inventory || slot.item.isEmpty != empty ||
                    !empty && !same(slot.item, remainder)) continue
                val live = liveReturns()?.get(cell.key) ?: continue
                if (live.container === player.inventory && live.isActive && live.mayPlace(remainder) && stillOwnsMenu())
                    remainder = live.safeInsert(remainder)
            }
            if (!snapshot.returnStorageFirst) storage()
        }
        if (!remainder.isEmpty) player.drop(remainder, false)
    }

    private fun returnsAreReady(target: RecipeFillTarget): Boolean {
        if (plan.returns.isEmpty()) return true
        val qualified = qualifiedReturns(target) ?: return false
        return plan.returns.all { deposit -> qualified[deposit.cell.key]?.let { canDeposit(it, deposit) } == true }
    }

    private fun deposit(deposit: RecipeFillPlanner.Deposit) {
        failedReturn = deposit.cell.key
        // Input setters and earlier returns are effectful. A still-empty native cell
        // is not proof that the target continues to authorize a return there.
        val slot = checkNotNull(liveReturns()?.get(deposit.cell.key))
        check(canDeposit(slot, deposit) && stillOwnsMenu())
        slot.setByPlayer(deposit.stack.copy(), deposit.afterExtraction.copy())
        check(ItemStack.matches(deposit.stack, slot.item))
        failedReturn = null
    }

    private fun canDeposit(slot: Slot, deposit: RecipeFillPlanner.Deposit): Boolean =
        ItemStack.matches(deposit.afterExtraction, slot.item) && slot.isActive && slot.mayPlace(deposit.stack) &&
            slot.getMaxStackSize(deposit.stack) >= deposit.stack.count

    private fun liveDonor(key: PhysicalCell): Slot? {
        val target = liveTarget() ?: return null
        val selectedBank = selectedBanks[key]
        val slot = if (selectedBank == null) {
            var count = 0
            var match: Slot? = null
            for (source in target.materials(snapshot.recipe)) for (cell in source.resolve(context)) {
                if (++count > MAX_ORIGINAL_CELLS) return null
                if (match == null && cell.identity == key) match = cell.slot
            }
            match
        } else {
            if (!selectedBank.page.current()) return null
            selectedBank.page.slots.firstOrNull { it.first == key }?.second
        } ?: return null
        return slot.takeIf { stillOwnsMenu() }
    }

    private fun liveStorage(stock: RecipeStock): RecipeMaterialStorage? = liveTarget()?.materials(snapshot.recipe)
        ?.filterIsInstance<StorageSource>()?.firstOrNull { it.storage.inventoryIdentity === stock.key.storage }
        ?.storage?.takeIf { stillOwnsMenu() }

    private fun withdraw(withdrawal: RecipeFillPlanner.Withdrawal): Boolean {
        val (stock, count) = withdrawal
        if (stock.storage != null) {
            val store = liveStorage(stock) ?: return false
            val template = stock.before.copyWithCount(1)
            if (store.available(template) != stock.before.count || !stillOwnsMenu()) return false
            withdrawalAttempted = true
            val taken = store.extract(template, count)
            if (taken.isEmpty) return false
            held[stock.key] = Held(stock, taken.copy(), ItemStack.EMPTY)
            return taken.count == count && same(taken, stock.before)
        }
        // Large inventories can expose hundreds of items but cap a real removal to
        // one normal stack. Requalify every chunk; do not retry a short extraction.
        var removed = 0
        while (removed < count) {
            val slot = liveDonor(stock.key) ?: return false
            val chunk = minOf(count - removed, stock.before.maxStackSize)
            val expected = stock.before.copyWithCount(stock.before.count - removed)
            withdrawalAttempted = true
            val accepted = RecipeMaterials.withdraw(player, slot, expected, chunk, {
                stillOwnsMenu() && selectedBanks[stock.key]?.page?.current() != false
            }) { taken, after -> held[stock.key] = Held(stock, taken.copyWithCount(removed + taken.count), after) }
            if (!accepted) return false
            removed += chunk
        }
        return true
    }

    /** Never refund what an observed cell may already have received. */
    private fun refundUncredited() {
        if (refundsAttempted || held.isEmpty()) return
        refundsAttempted = true
        if (!stillOwnsMenu()) {
            // A donor callback can close the Menu after removal. Before placement
            // these measured withdrawals are still ours; no old Slot is safe to read.
            if (!targetStarted) held.values.forEach {
                CarriedContainerAccess.nativeInventory.returnToPlayer(player, it.stack.copy())
            }
            return
        }
        val credits = hashMapOf<Int, MutableList<Credit>>()
        for (entry in held.values) {
            val group = credits.getOrPut(ItemStack.hashItemAndComponents(entry.stack)) { mutableListOf() }
            if (group.none { same(it.stack, entry.stack) }) group += Credit(entry.stack)
        }
        fun credit(stack: ItemStack): Credit? =
            credits[ItemStack.hashItemAndComponents(stack)]?.firstOrNull { same(it.stack, stack) }
        // Observe each physical cell once. Increases are conservatively treated as credited
        // even if they were moved from another input. Ambiguous contents are never minted.
        for (cell in observed) {
            val current = cell.slot.item
            if (current.isEmpty) continue
            val baseline = held[cell.key]?.after ?: cell.before
            val increase = current.count - if (same(current, baseline)) baseline.count else 0
            if (increase > 0) credit(current)?.let { it.count += increase.toLong() }
        }
        for (entry in held.values) {
            val credit = requireNotNull(credit(entry.stack))
            val used = credit.count.coerceAtMost(entry.stack.count.toLong()).toInt()
            credit.count -= used
            val uncredited = entry.stack.count - used
            if (uncredited == 0) continue
            var remainder = entry.stack.copyWithCount(uncredited)
            if (!stillOwnsMenu()) {
                if (targetStarted) return
                CarriedContainerAccess.nativeInventory.returnToPlayer(player, remainder)
                continue
            }
            if (entry.donor.storage != null) {
                liveStorage(entry.donor)?.let { remainder = it.refund(remainder) }
            } else {
                val slot = liveDonor(entry.donor.key)
                if (slot != null && slot.isActive && slot.mayPlace(remainder) &&
                    ItemStack.matches(slot.item, entry.after) && stillOwnsMenu()) {
                    val count = minOf(uncredited, slot.getMaxStackSize(remainder) - entry.after.count)
                    if (count > 0) {
                        slot.setByPlayer(remainder.copyWithCount(entry.after.count + count), entry.after.copy())
                        remainder.shrink(count)
                    }
                }
            }
            if (!remainder.isEmpty) CarriedContainerAccess.nativeInventory.returnToPlayer(player, remainder)
        }
    }

    /** Recover exact native replacements, not arbitrary writes by target callbacks. */
    private fun recoverDisplaced(primaryFailure: Throwable) {
        val candidates = liveReturns()?.keys ?: return
        val replaced = mutableListOf<ItemStack>()
        for ((i, cell) in snapshot.inputs.withIndex()) {
            val live = cell.slot.item
            val before = cell.before
            if (ItemStack.matches(before, live)) continue
            // A different write is not proof that we own the old stack or that it did not travel elsewhere.
            if (!ItemStack.matches(plan.grid[i], live)) return
            if (!before.isEmpty) {
                val displaced = before.count - (if (same(before, live)) live.count else 0)
                if (displaced > 0) replaced += before.copyWithCount(displaced)
            }
        }
        if (replaced.isEmpty()) return

        fun present(stack: ItemStack): Long =
            observed.sumOf { cell -> cell.slot.item.let { if (same(stack, it)) it.count.toLong() else 0L } }
        val refused = mutableSetOf(failedReturn)
        for (stack in replaced) {
            val expected = observed.sumOf { if (same(stack, it.before)) it.before.count.toLong() else 0L }
            var remaining = (expected - present(stack)).coerceIn(0L, stack.count.toLong()).toInt()
            // Existing matching stacks before empty cells, as with the normal planned return.
            for (empty in listOf(false, true)) for (key in candidates) {
                if (remaining == 0) break
                if (key in refused) continue
                // A previous recovery setter can revoke another cell without replacing the Menu.
                val live = liveReturns() ?: return
                val slot = live[key] ?: continue
                val prior = slot.item.copy()
                if (prior.isEmpty != empty || !empty && !same(stack, prior)) continue
                if (!slot.isActive || !slot.mayPlace(stack)) continue
                val toReturn = minOf(remaining, slot.getMaxStackSize(stack) - prior.count)
                if (toReturn <= 0) continue
                val oldTotal = present(stack)
                try {
                    slot.setByPlayer(stack.copyWithCount(prior.count + toReturn), prior)
                } catch (failure: Throwable) {
                    failure.rethrowIfFatal()
                    refused += key
                    primaryFailure.suppressCompensation(failure)
                }
                // A setter may reject after crediting a visible cell. Do not retry it or
                // count a credit unless it can be seen in the real destinations.
                val added = (present(stack) - oldTotal).coerceIn(0L, toReturn.toLong()).toInt()
                remaining -= added
                if (added != toReturn) refused += key
            }
        }
    }

    private fun Throwable.suppressCompensation(compensation: Throwable) {
        compensation.rethrowIfFatal()
        if (compensation !== this) addSuppressed(compensation)
    }

    private fun Throwable.rethrowIfFatal() {
        if (this is VirtualMachineError || this is ThreadDeath) throw this
    }

    private fun same(a: ItemStack, b: ItemStack): Boolean =
        !a.isEmpty && !b.isEmpty && ItemStack.isSameItemSameComponents(a, b)
}

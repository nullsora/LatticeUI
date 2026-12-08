package com.nullsora.latticeui.server.recipe

import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.CommandRejection
import com.nullsora.latticeui.api.commands.recipe.RecipeFillReport
import com.nullsora.latticeui.api.server.commands.ServerCommandContext
import com.nullsora.latticeui.api.server.recipe.RecipeFillTarget
import com.nullsora.latticeui.api.server.recipe.RecipeFillTargetAdapter
import com.nullsora.latticeui.api.server.recipe.RecipeInputChange
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialCell
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.shared.carried.CarriedKind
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

    private class Held(val slot: Slot, val stack: ItemStack, val after: ItemStack)
    private class Credit(val stack: ItemStack, var count: Long = 0)
    private val held = linkedMapOf<PhysicalCell, Held>()
    private var withdrawalAttempted = false
    private var refundsAttempted = false
    private var targetStarted = false
    private var failedReturn: PhysicalCell? = null

    private fun settle(report: RecipeFillReport): CommandFinal<RecipeFillReport> {
        CarriedContainerAccess.beginOperation(menu)
        try {
            for (take in plan.takes) {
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
            plan.returns.forEach(::deposit)
            if (plan.returns.isNotEmpty())
                check(inputGridIsCurrent()) { "Recipe fill target changed during material returns" }
            return CommandFinal.Completed(report)
        } catch (failure: Throwable) {
            failure.rethrowIfFatal()
            try { refundUncredited() }
            catch (compensation: Throwable) { failure.suppressCompensation(compensation) }
            if (targetStarted) {
                try { recoverDisplaced(failure) }
                catch (compensation: Throwable) { failure.suppressCompensation(compensation) }
            }
            throw failure
        } finally {
            CarriedContainerAccess.endOperation(menu)
            if (authority.epoch > 0) authority.revision++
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
            inputs.size == snapshot.inputs.size && inputs.indices.all { index ->
                val cell = inputs[index]
                snapshot.inputs[index].key == PhysicalCell(cell.inventoryIdentity, cell.cellIndex)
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
            val key = PhysicalCell(fresh.inventoryIdentity, fresh.cellIndex)
            if (key in returnKeys && proofs.none { it === fresh.slot.item }) qualified.putIfAbsent(key, fresh.slot)
        }
        return qualified.takeIf { stillOwnsMenu() }
    }

    private fun liveReturns(): Map<PhysicalCell, Slot>? = liveTarget()?.let(::qualifiedReturns)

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
            for (source in target.originalMaterials) for (cell in source.resolve(context)) {
                if (++count > MAX_ORIGINAL_CELLS) return null
                if (match == null && PhysicalCell(cell.inventoryIdentity, cell.cellIndex) == key) match = cell.slot
            }
            match
        } else {
            val access = CarriedContainerAccess.accesses(player).firstOrNull {
                it.menu === menu && it.ready && it.token == selectedBank.token && it.bankId == selectedBank.bankId &&
                    (it.kind == CarriedKind.SHULKER || it.kind == CarriedKind.ENDER)
            } ?: return null
            val bank = authority.banks[access.bankId] ?: return null
            if (bank.stockIdentity !== key.inventory || bank.session?.token != access.token || bank.session?.ready != true)
                return null
            bank.slots.firstOrNull { it.containerSlot == key.index }
        } ?: return null
        val current = slot.item
        return slot.takeIf { stillOwnsMenu() && authority.banks.values.none { it.session?.sourceStack === current } }
    }

    private fun withdraw(withdrawal: RecipeFillPlanner.Withdrawal): Boolean {
        val (stock, count) = withdrawal
        val slot = liveDonor(stock.key) ?: return false
        if (!ItemStack.matches(stock.before, slot.item) || !slot.isActive ||
            !slot.mayPickup(player) || !slot.allowModification(player) || !stillOwnsMenu()) return false

        // Split Slot.safeTake at its native remove/onTake boundary. Record only actual
        // stacks backed by a measured deficit, before the empty-cell setter or onTake.
        withdrawalAttempted = true
        val taken = slot.remove(count)
        val after = slot.item.copy()
        val delta = if (after.isEmpty || same(stock.before, after)) stock.before.count - after.count else 0
        if (delta > 0 && same(taken, stock.before))
            held[stock.key] = Held(slot, taken.copyWithCount(minOf(taken.count, delta)), after)
        if (delta != count || !ItemStack.matches(taken, stock.before.copyWithCount(count))) return false
        if (after.isEmpty) slot.setByPlayer(ItemStack.EMPTY, taken)
        slot.onTake(player, taken)
        return ItemStack.matches(after, slot.item)
    }

    /** Never refund what an observed cell may already have received. */
    private fun refundUncredited() {
        if (refundsAttempted || held.isEmpty() || !stillOwnsMenu()) return
        refundsAttempted = true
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
            if (!stillOwnsMenu()) return
            val slot = entry.slot
            val current = slot.item
            if (!ItemStack.matches(current, entry.after) || !slot.isActive || !slot.mayPlace(entry.stack)) continue
            val count = minOf(uncredited, slot.getMaxStackSize(entry.stack) - current.count)
            if (count > 0) slot.setByPlayer(entry.stack.copyWithCount(current.count + count), current.copy())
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

package com.nullsora.latticeui.server.recipe

import net.minecraft.world.item.ItemStack
import net.minecraft.world.inventory.Slot

/** Recovery for exact native input replacements, not a rollback of target callbacks. */
internal class RecipeFillDisplacedInputs(
    private val originalGrid: List<RecipeStock>,
    private val plannedGrid: List<ItemStack>,
    private val observed: List<RecipeStock>,
) {
    fun restore(failedReturn: PhysicalCell?, qualifiedReturns: () -> Map<PhysicalCell, Slot>?, recordFailure: (Throwable) -> Unit) {
        val candidates = qualifiedReturns()?.keys ?: return
        val replaced = mutableListOf<ItemStack>()
        for ((i, cell) in originalGrid.withIndex()) {
            val live = cell.slot.item
            val before = cell.before
            if (ItemStack.matches(before, live)) continue
            // An adapter may stop between declared cell writes; a different write is not
            // proof that we own the old stack or that it did not travel elsewhere.
            if (!ItemStack.matches(plannedGrid[i], live)) return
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
                val live = qualifiedReturns() ?: return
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
                    if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                    refused += key
                    recordFailure(failure)
                }
                // A setter may reject *after* it credited a visible cell; do not retry it
                // and do not count a credit unless it can be seen in the real destinations.
                val added = (present(stack) - oldTotal).coerceIn(0L, toReturn.toLong()).toInt()
                remaining -= added
                if (added != toReturn) refused += key
            }
        }
    }

    private fun same(a: ItemStack, b: ItemStack): Boolean =
        !a.isEmpty && !b.isEmpty && ItemStack.isSameItemSameComponents(a, b)
}

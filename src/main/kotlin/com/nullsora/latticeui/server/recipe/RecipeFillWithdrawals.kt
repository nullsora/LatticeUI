package com.nullsora.latticeui.server.recipe

import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack

/** Only actual stacks returned by Slot.remove, backed by a measured deficit, can be returned. */
internal class RecipeFillWithdrawals(private val observed: List<RecipeStock>) {
    private class Held(val stock: RecipeStock, val stack: ItemStack, val after: ItemStack)
    private class Credit(val stack: ItemStack, var count: Long = 0)
    private val held = linkedMapOf<PhysicalCell, Held>()
    private var restorationAttempted = false
    var attempted = false
        private set

    fun take(player: ServerPlayer, withdrawal: RecipeFillPlanner.Withdrawal): Boolean {
        val (stock, count) = withdrawal
        val slot = stock.slot
        if (!ItemStack.matches(stock.before, slot.item) || !slot.isActive ||
            !slot.mayPickup(player) || !slot.allowModification(player)) return false

        // Split Slot.safeTake at its native remove/onTake boundary: do not let a failing
        // empty-cell setter or onTake discard a returned stack before it can be accounted for.
        attempted = true
        val taken = slot.remove(count)
        val after = slot.item.copy()
        val delta = if (after.isEmpty || same(stock.before, after)) stock.before.count - after.count else 0
        if (delta > 0 && same(taken, stock.before))
            held[stock.key] = Held(stock, taken.copyWithCount(minOf(taken.count, delta)), after)
        if (delta != count || !ItemStack.matches(taken, stock.before.copyWithCount(count))) return false
        if (after.isEmpty) slot.setByPlayer(ItemStack.EMPTY, taken)
        slot.onTake(player, taken)
        return ItemStack.matches(after, slot.item)
    }

    /** Never reconstruct replaced grid inputs or assume what an out-of-contract callback did. */
    fun restoreUncredited(stillOwnsMenu: () -> Boolean) {
        if (restorationAttempted || held.isEmpty() || !stillOwnsMenu()) return
        restorationAttempted = true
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
            val slot = entry.stock.slot
            val current = slot.item
            if (!ItemStack.matches(current, entry.after) || !slot.isActive || !slot.mayPlace(entry.stack)) continue
            val count = minOf(uncredited, slot.getMaxStackSize(entry.stack) - current.count)
            if (count > 0) slot.setByPlayer(entry.stack.copyWithCount(current.count + count), current.copy())
        }
    }

    private fun same(a: ItemStack, b: ItemStack): Boolean =
        !a.isEmpty && !b.isEmpty && ItemStack.isSameItemSameComponents(a, b)
}

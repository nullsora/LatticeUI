package com.nullsora.latticeui.server.recipe

import com.nullsora.latticeui.api.commands.recipe.RecipeFillAmount
import com.nullsora.latticeui.api.commands.recipe.RecipeFillCommands.Companion.MAX_COPIES
import com.nullsora.latticeui.api.commands.recipe.RecipeFillReport
import com.nullsora.latticeui.api.commands.recipe.RecipeFillStatus
import com.nullsora.latticeui.api.server.commands.ServerCommandContext
import com.nullsora.latticeui.api.server.recipe.RecipeFillTarget
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.CraftingInput
import net.minecraft.world.item.crafting.CraftingRecipe
import net.minecraft.world.item.crafting.Ingredient
import net.minecraft.world.item.crafting.ShapedRecipe
import net.minecraft.world.item.crafting.ShapelessRecipe

internal object RecipeFillPlanner {
    data class Plan(val grid: List<ItemStack>, val takes: List<Withdrawal>, val returns: List<Deposit>,
                    val routed: List<ItemStack> = emptyList())
    data class Withdrawal(val cell: RecipeStock, val count: Int)
    data class Deposit(val cell: RecipeStock, val afterExtraction: ItemStack, val stack: ItemStack)
    data class Result(val report: RecipeFillReport, val plan: Plan? = null)
    data class Need(val cell: Int, val ingredient: Ingredient)

    fun shape(recipe: CraftingRecipe, width: Int, height: Int): List<Need>? {
        if (width !in 1..3 || height !in 1..3 || !recipe.canCraftInDimensions(width, height)) return null
        return when (recipe) {
            is ShapedRecipe -> {
                if (recipe.width !in 1..width || recipe.height !in 1..height || recipe.ingredients.size != recipe.width * recipe.height) return null
                val left = if (recipe.width * 2 < width) (width - recipe.width) / 2 else 0
                val top = if (recipe.height * 2 < height) (height - recipe.height) / 2 else 0
                recipe.ingredients.mapIndexedNotNull { index, ingredient ->
                    if (ingredient.isEmpty) null
                    else Need((top + index / recipe.width) * width + left + index % recipe.width, ingredient)
                }
            }
            is ShapelessRecipe ->
                if (recipe.ingredients.size > width * height || recipe.ingredients.any { it.isEmpty }) null
                else recipe.ingredients.mapIndexed(::Need)
            else -> null
        }?.takeIf { it.isNotEmpty() }
    }

    fun plan(context: ServerCommandContext, target: RecipeFillTarget, recipe: CraftingRecipe, needs: List<Need>,
             amount: RecipeFillAmount, old: List<RecipeStock>, original: List<RecipeStock>,
             extras: List<List<RecipeStock>>, returns: List<RecipeStock>): Result {
        val minimumPresent = (old.filter { !it.before.isEmpty }.minOfOrNull { it.before.count } ?: 0).coerceAtMost(MAX_COPIES)
        val alreadyMatches = minimumPresent > 0 && recipe.matches(
            CraftingInput.of(target.width, target.height, old.map { it.before.copy() }), context.sender.level())
        val requested = if (amount == RecipeFillAmount.SINGLE) {
            if (alreadyMatches) minimumPresent + 1 else 1
        } else MAX_COPIES
        val minimum = if (amount == RecipeFillAmount.SINGLE) requested else if (alreadyMatches) minimumPresent + 1 else 1
        fun report(status: RecipeFillStatus, copies: Int = 0, filled: Int = 0, plan: Plan? = null) =
            Result(RecipeFillReport(status, copies, filled, needs.size), plan)

        val pool = group(old + original, extras)
        val candidates = pool.groups
        val upper = minOf(requested, MAX_COPIES, needs.minOf { need ->
            candidates.maxOfOrNull { candidate ->
                if (need.ingredient.test(candidate.stack) && accepts(old[need.cell].slot, candidate.stack))
                    minOf(old[need.cell].slot.getMaxStackSize(candidate.stack), candidate.total)
                else 0
            } ?: 0
        })
        var blockedReturns = false
        for (copies in upper downTo minimum) {
            val options = options(old, needs, candidates, copies)
            if (options.any { it.isEmpty() }) continue
            // Exhaust the target's own pool before adding the oldest eligible page, then the next.
            val (assignment, frontier) = assign(options, pool, copies)
            if (assignment.any { it < 0 }) continue
            val next = placeAndReturn(target, old, returns, needs, pool, options, assignment, copies, frontier)
            if (next == null) { blockedReturns = true; continue }
            if (!recipe.matches(CraftingInput.of(target.width, target.height, next.grid.map { it.copy() }), context.sender.level()))
                continue
            if (unchanged(old, next))
                return report(RecipeFillStatus.UNCHANGED, copies, needs.size)
            return report(RecipeFillStatus.COMPLETE, copies, needs.size, next)
        }
        if (alreadyMatches) return report(RecipeFillStatus.UNCHANGED, minimumPresent, needs.size)
        if (blockedReturns) return report(RecipeFillStatus.NO_RETURN_SPACE)
        if (target.allowsPartialFill) {
            val partial = options(old, needs, candidates, 1)
            val (assignment, frontier) = assign(partial, pool, 1)
            val filled = assignment.count { it >= 0 }
            if (filled in 1 until needs.size) {
                val next = placeAndReturn(target, old, returns, needs, pool, partial, assignment, 1, frontier)
                    ?: return report(RecipeFillStatus.NO_RETURN_SPACE)
                if (unchanged(old, next)) return report(RecipeFillStatus.UNCHANGED, filled = filled)
                return report(RecipeFillStatus.PARTIAL, filled = filled, plan = next)
            }
        }
        return report(RecipeFillStatus.MISSING_MATERIALS)
    }

    private fun accepts(slot: Slot, stack: ItemStack): Boolean = slot.isActive && slot.mayPlace(stack)

    private fun unchanged(old: List<RecipeStock>, next: Plan): Boolean = next.takes.isEmpty() && next.returns.isEmpty() && next.routed.isEmpty() &&
        old.indices.all { ItemStack.matches(old[it].before, next.grid[it]) }

    private class Group(val stack: ItemStack) {
        val stock = mutableListOf<Supply>()
        var total = 0
        fun copies(copies: Int, frontier: Int): Int = stock.sumOf { (tier, cell) ->
            if (tier <= frontier) cell.before.count.toLong() else 0L
        }.div(copies).coerceAtMost(9).toInt()
    }

    private data class Supply(val tier: Int, val cell: RecipeStock, val group: Int)
    private data class Pool(val groups: List<Group>, val supply: List<Supply>)

    private fun group(original: List<RecipeStock>, extras: List<List<RecipeStock>>): Pool {
        val byHash = hashMapOf<Int, MutableList<Int>>()
        val ordered = mutableListOf<Group>()
        val supply = mutableListOf<Supply>()
        (listOf(original) + extras).forEachIndexed { tier, cells ->
            cells.forEach { cell ->
                if (!cell.delegates || cell.before.isEmpty) return@forEach
                val matching = byHash.getOrPut(ItemStack.hashItemAndComponents(cell.before)) { mutableListOf() }
                val index = matching.firstOrNull { ItemStack.isSameItemSameComponents(ordered[it].stack, cell.before) }
                    ?: ordered.size.also { matching += it; ordered += Group(cell.before.copyWithCount(1)) }
                val group = ordered[index]
                val donor = Supply(tier, cell, index)
                group.stock += donor
                supply += donor
                group.total += cell.before.count.coerceAtMost(9 * MAX_COPIES)
            }
        }
        return Pool(ordered, supply)
    }

    private fun options(old: List<RecipeStock>, needs: List<Need>, groups: List<Group>, copies: Int): List<List<Int>> =
        needs.map { need ->
            val slot = old[need.cell].slot
            groups.indices.filter { index ->
                val group = groups[index]
                if (group.total < copies) return@filter false
                val stack = group.stack.copyWithCount(copies)
                need.ingredient.test(stack) && accepts(slot, stack) && slot.getMaxStackSize(stack) >= copies
            }
        }

    /** Offer each additional stack-sized lot in physical source order. Grouping by variant
     * alone would jump from an exhausted player stack to a matching late page even while
     * a different legal player variant was still available. Move an earlier lot only to
     * accommodate another input; never evict it in favour of a later source. */
    private fun assign(options: List<List<Int>>, pool: Pool, copies: Int, limit: Int = Int.MAX_VALUE,
                       reserve: Int = -1, minimumUses: Int = 0): Pair<IntArray, Int> {
        val assignment = IntArray(options.size) { -1 }
        val compatible = IntArray(pool.groups.size)
        options.forEachIndexed { index, possible ->
            possible.forEach { compatible[it] = compatible[it] or (1 shl index) }
        }
        fun place(group: Int, seen: BooleanArray): Boolean {
            for (empty in listOf(true, false)) for (cell in options.indices) {
                if (seen[cell] || compatible[group] and (1 shl cell) == 0 || (assignment[cell] < 0) != empty) continue
                seen[cell] = true
                if (empty || place(assignment[cell], seen)) {
                    assignment[cell] = group
                    return true
                }
            }
            return false
        }
        val counts = IntArray(pool.groups.size)
        repeat(minimumUses) {
            if (!place(reserve, BooleanArray(options.size))) return assignment to limit
            counts[reserve] -= copies
        }
        var frontier = 0
        var filled = minimumUses
        for ((tier, cell, group) in pool.supply) {
            if (tier > limit || filled == options.size) break
            if (compatible[group] == 0) continue
            counts[group] += cell.before.count.coerceAtMost(options.size * copies)
            while (counts[group] >= copies && filled < options.size) {
                if (!place(group, BooleanArray(options.size))) {
                    compatible[group] = 0 // Further identical lots cannot enlarge this matching.
                    break
                }
                counts[group] -= copies
                filled++
                frontier = tier
            }
        }
        return assignment to frontier
    }

    private fun placeAndReturn(target: RecipeFillTarget, old: List<RecipeStock>, returns: List<RecipeStock>,
                               needs: List<Need>, pool: Pool, options: List<List<Int>>, assignment: IntArray,
                               copies: Int, frontier: Int): Plan? {
        val groups = pool.groups
        val preferred = materialize(target, old, returns, needs, groups, assignment, copies, frontier)
        if (preferred != null) return preferred
        // Keep the current donor tier. When FIFO leaves no return space, first try draining
        // one legal return cell with the same assignment, then allow a compatible substitution.
        val returnCells = returns.associateBy { it.key }
        val displaced = old.filter { !it.before.isEmpty }
        for ((group, assigned) in assignment.filter { it >= 0 }.groupingBy { it }.eachCount()) {
            for ((tier, donor) in groups[group].stock) {
                if (tier > frontier || donor.before.count > assigned * copies) continue
                val slot = returnCells[donor.key]?.slot ?: continue
                if (displaced.none { accepts(slot, it.before) }) continue
                val alternative = materialize(target, old, returns, needs, groups, assignment, copies, frontier, group to donor)
                if (alternative != null) return alternative
            }
        }
        if (assignment.any { it < 0 }) return null
        val capacity = groups.map { it.copies(copies, frontier) }.toIntArray()
        for ((group, available) in groups.withIndex()) {
            for ((tier, donor) in available.stock) {
                if (tier > frontier || donor.before.count > options.size * copies) continue
                val slot = returnCells[donor.key]?.slot ?: continue
                if (displaced.none { accepts(slot, it.before) }) continue
                val needed = (donor.before.count + copies - 1) / copies
                if (assignment.count { it == group } >= needed || capacity[group] < needed) continue
                val (substitute, _) = assign(options, pool, copies, frontier, reserve = group, minimumUses = needed)
                if (substitute.any { it < 0 }) continue
                val alternative = materialize(target, old, returns, needs, groups, substitute, copies, frontier, group to donor)
                if (alternative != null) return alternative
            }
        }
        return null
    }

    private fun materialize(target: RecipeFillTarget, old: List<RecipeStock>, returns: List<RecipeStock>,
                            needs: List<Need>, groups: List<Group>, assignment: IntArray, copies: Int, frontier: Int,
                            drain: Pair<Int, RecipeStock>? = null): Plan? {
        val grid = List(old.size) { ItemStack.EMPTY }.toMutableList()
        val withdrawals = linkedMapOf<PhysicalCell, Withdrawal>()
        var reserved = drain?.second?.before?.count ?: 0
        for ((index, group) in assignment.withIndex()) {
            if (group < 0) continue
            grid[needs[index].cell] = groups[group].stack.copyWithCount(copies)
            var pending = copies
            if (drain != null && group == drain.first && reserved > 0) {
                val donor = drain.second
                val take = minOf(pending, reserved)
                pending -= take
                reserved -= take
                withdrawals[donor.key] = Withdrawal(donor, donor.before.count - reserved)
            }
            for ((tier, stock) in groups[group].stock) {
                if (tier > frontier || pending == 0) break
                if (stock == drain?.second) continue
                val used = withdrawals[stock.key]?.count ?: 0
                val take = minOf(pending, stock.before.count - used)
                if (take > 0) withdrawals[stock.key] = Withdrawal(stock, used + take)
                pending -= take
                if (pending == 0) break
            }
            check(pending == 0)
        }
        check(reserved == 0)

        // Return replaced inputs to the original, explicitly legal destinations after accounting for withdrawals.
        fun left(stock: RecipeStock) = stock.before.copyWithCount(stock.before.count - (withdrawals[stock.key]?.count ?: 0))
        val inputKeys = old.map { it.key }.toSet()
        val takes = withdrawals.filterKeys { it !in inputKeys }.values.toList()
        if (old.any { !it.before.isEmpty && !it.delegates }) return null
        if (target.returnStorage != null)
            return Plan(grid, takes, emptyList(), old.map(::left).filterNot { it.isEmpty })
        val projected = returns.map(::left).toMutableList()
        for ((index, cell) in old.withIndex()) {
            var left = left(cell).count
            if (left == 0) continue
            for (empty in listOf(false, true)) for ((slotIndex, material) in returns.withIndex()) {
                val current = projected[slotIndex]
                if (current.isEmpty != empty || !empty && !ItemStack.isSameItemSameComponents(current, cell.before) ||
                    !accepts(material.slot, cell.before)) continue
                val add = minOf(left, material.slot.getMaxStackSize(cell.before) - current.count)
                if (add <= 0) continue
                projected[slotIndex] = cell.before.copyWithCount(current.count + add)
                left -= add
                if (left == 0) break
            }
            if (left > 0) return null
        }
        val deposits = returns.mapIndexedNotNull { index, stock ->
            val remaining = left(stock)
            if (ItemStack.matches(remaining, projected[index])) null else Deposit(stock, remaining, projected[index])
        }
        check(grid.size == target.width * target.height)
        return Plan(grid, takes, deposits)
    }
}

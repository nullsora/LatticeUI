package com.nullsora.latticeui.server.recipe

import com.nullsora.latticeui.api.commands.recipe.RecipeFillAmount
import com.nullsora.latticeui.api.commands.recipe.RecipeFillCommands.Companion.MAX_COPIES
import com.nullsora.latticeui.api.commands.recipe.RecipeFillReport
import com.nullsora.latticeui.api.commands.recipe.RecipeFillStatus
import com.nullsora.latticeui.api.server.commands.ServerCommandContext
import com.nullsora.latticeui.api.server.recipe.RecipeFillTarget
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialCell
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.CraftingInput
import net.minecraft.world.item.crafting.CraftingRecipe
import net.minecraft.world.item.crafting.Ingredient
import net.minecraft.world.item.crafting.ShapedRecipe
import net.minecraft.world.item.crafting.ShapelessRecipe

internal class PhysicalCell(val inventory: Any, val index: Int) {
    override fun equals(other: Any?): Boolean = other is PhysicalCell && inventory === other.inventory && index == other.index
    override fun hashCode(): Int = System.identityHashCode(inventory) * 31 + index
}

internal class RecipeStock(val material: RecipeMaterialCell, val before: ItemStack, val delegates: Boolean) {
    val key = PhysicalCell(material.inventoryIdentity, material.cellIndex)
    val slot get() = material.slot
}

internal object RecipeFillPlanner {
    data class Plan(val grid: List<ItemStack>, val takes: List<Withdrawal>, val returns: List<Deposit>)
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

        val candidates = group(old + original, extras)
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
            val frontier = firstFrontier(options, candidates, copies, extras.size) ?: continue
            val assignment = assign(options, candidates, copies, frontier)
            val next = placeAndReturn(target, old, returns, needs, candidates, options, assignment, copies, frontier)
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
            val assignment = assign(partial, candidates, 1, extras.size, incomplete = true)
            val filled = assignment.count { it >= 0 }
            if (filled in 1 until needs.size) {
                val next = placeAndReturn(target, old, returns, needs, candidates, partial, assignment, 1, extras.size)
                    ?: return report(RecipeFillStatus.NO_RETURN_SPACE)
                if (unchanged(old, next)) return report(RecipeFillStatus.UNCHANGED, filled = filled)
                return report(RecipeFillStatus.PARTIAL, filled = filled, plan = next)
            }
        }
        return report(RecipeFillStatus.MISSING_MATERIALS)
    }

    private fun accepts(slot: Slot, stack: ItemStack): Boolean = slot.isActive && slot.mayPlace(stack)

    private fun unchanged(old: List<RecipeStock>, next: Plan): Boolean = next.takes.isEmpty() && next.returns.isEmpty() &&
        old.indices.all { ItemStack.matches(old[it].before, next.grid[it]) }

    private class Group(val stack: ItemStack) {
        val stock = mutableListOf<Pair<Int, RecipeStock>>()
        var total = 0
        fun copies(copies: Int, frontier: Int): Int = stock.sumOf { (tier, cell) ->
            if (tier <= frontier) cell.before.count.toLong() else 0L
        }.div(copies).coerceAtMost(9).toInt()
    }

    private fun group(original: List<RecipeStock>, extras: List<List<RecipeStock>>): List<Group> {
        val byHash = hashMapOf<Int, MutableList<Group>>()
        val ordered = mutableListOf<Group>()
        (listOf(original) + extras).forEachIndexed { tier, cells ->
            cells.forEach { cell ->
                if (!cell.delegates || cell.before.isEmpty) return@forEach
                val matching = byHash.getOrPut(ItemStack.hashItemAndComponents(cell.before)) { mutableListOf() }
                val group = matching.firstOrNull { ItemStack.isSameItemSameComponents(it.stack, cell.before) }
                    ?: Group(cell.before.copyWithCount(1)).also { matching += it; ordered += it }
                group.stock += tier to cell
                group.total += cell.before.count.coerceAtMost(9 * MAX_COPIES)
            }
        }
        return ordered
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

    private fun firstFrontier(options: List<List<Int>>, groups: List<Group>, copies: Int, extras: Int): Int? {
        fun feasible(frontier: Int): Boolean = match(options, groups.map { it.copies(copies, frontier) }.toIntArray()).none { it < 0 }
        if (!feasible(extras)) return null
        var left = 0
        var right = extras
        while (left < right) {
            val mid = (left + right) / 2
            if (feasible(mid)) right = mid else left = mid + 1
        }
        return left
    }

    private fun assign(options: List<List<Int>>, groups: List<Group>, copies: Int, frontier: Int, incomplete: Boolean = false,
                       reserve: Int = -1, minimumUses: Int = 0): IntArray {
        val capacity = groups.map { it.copies(copies, frontier) }.toIntArray()
        if (incomplete) return match(options, capacity)
        var needed = minimumUses
        // Keep the earliest eligible substitution in each cell unless it would starve a later ingredient.
        return IntArray(options.size) { cell ->
            options[cell].first { group ->
                if (capacity[group] == 0) false
                else {
                    capacity[group]--
                    val stillNeeded = needed - if (group == reserve && needed > 0) 1 else 0
                    val possible = canAssign(options.subList(cell + 1, options.size), capacity, reserve, stillNeeded)
                    if (possible) needed = stillNeeded else capacity[group]++
                    possible
                }
            }
        }
    }

    private fun canAssign(options: List<List<Int>>, capacity: IntArray, reserve: Int, needed: Int): Boolean {
        if (needed == 0) return match(options, capacity).none { it < 0 }
        if (capacity[reserve] < needed || options.count { reserve in it } < needed) return false
        // At most nine inputs: reserve the required uses by selecting only the cells for
        // this one group, then match all other cells with the remaining capacity.
        val reduced = capacity.copyOf().also { it[reserve] -= needed }
        val reserved = BooleanArray(options.size)
        fun choose(start: Int, remaining: Int): Boolean {
            if (remaining == 0) return match(options.filterIndexed { cell, _ -> !reserved[cell] }, reduced).none { it < 0 }
            for (cell in start..options.size - remaining) {
                if (reserve !in options[cell]) continue
                reserved[cell] = true
                if (choose(cell + 1, remaining - 1)) return true
                reserved[cell] = false
            }
            return false
        }
        return choose(0, needed)
    }

    /** Augment in a bounded (at most 9 inputs) capacitated bipartite graph. */
    private fun match(options: List<List<Int>>, capacity: IntArray): IntArray {
        val assignment = IntArray(options.size) { -1 }
        val used = IntArray(capacity.size)
        fun place(cell: Int, seen: BooleanArray): Boolean {
            for (group in options[cell]) {
                if (seen[group] || capacity[group] == 0) continue
                seen[group] = true
                if (used[group] < capacity[group]) {
                    assignment[cell] = group
                    used[group]++
                    return true
                }
                for (other in assignment.indices) {
                    if (assignment[other] == group && place(other, seen)) {
                        assignment[cell] = group
                        return true
                    }
                }
            }
            return false
        }
        for (cell in options.indices) place(cell, BooleanArray(capacity.size))
        return assignment
    }

    private fun placeAndReturn(target: RecipeFillTarget, old: List<RecipeStock>, returns: List<RecipeStock>,
                               needs: List<Need>, groups: List<Group>, options: List<List<Int>>, assignment: IntArray,
                               copies: Int, frontier: Int): Plan? {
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
                if (assignment.count { it == group } >= needed || !canAssign(options, capacity, group, needed)) continue
                val substitute = assign(options, groups, copies, frontier, reserve = group, minimumUses = needed)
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
        val projected = returns.map(::left).toMutableList()
        for ((index, cell) in old.withIndex()) {
            if (!cell.before.isEmpty && !cell.delegates) return null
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
        val inputKeys = old.map { it.key }.toSet()
        val takes = withdrawals.filterKeys { it !in inputKeys }.values.toList()
        val deposits = returns.mapIndexedNotNull { index, stock ->
            val remaining = left(stock)
            if (ItemStack.matches(remaining, projected[index])) null else Deposit(stock, remaining, projected[index])
        }
        check(grid.size == target.width * target.height)
        return Plan(grid, takes, deposits)
    }
}

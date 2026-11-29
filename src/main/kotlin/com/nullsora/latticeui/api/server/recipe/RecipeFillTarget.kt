package com.nullsora.latticeui.api.server.recipe

import com.nullsora.latticeui.api.commands.recipe.RecipeFillCommands
import com.nullsora.latticeui.api.server.commands.ServerCommandContext
import com.nullsora.latticeui.server.recipe.RecipeFillCoordinator
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.CraftingRecipe
import net.minecraft.world.item.crafting.RecipeHolder

/**
 * A currently accessible physical cell. Aliases must supply the same referential inventory identity and index.
 * Only ordinary storage is eligible as a donor; result, equipment, upgrades and ghost cells are excluded.
 * Slots must honor their vanilla contracts for side-effect-free reads, `remove` (return the
 * actual extracted stack), `onTake`, and `setByPlayer`. Do not move items to unreported cells.
 */
class RecipeMaterialCell @JvmOverloads constructor(
    val slot: Slot,
    val inventoryIdentity: Any = slot.container,
    val cellIndex: Int = slot.containerSlot,
)

fun interface RecipeMaterialSource {
    /** Resolve legal, ordinary live cells in preference order. No writes or grants during resolution. */
    fun resolve(context: ServerCommandContext): List<RecipeMaterialCell>
}

fun interface RecipeFillTargetAdapter {
    /** Observe this exact target in the current Menu without side effects. Null never falls back to another target. */
    fun resolve(context: ServerCommandContext): RecipeFillTarget?
}

data class RecipeInputChange(val slot: Slot, val before: ItemStack, val after: ItemStack)

interface RecipeFillTarget {
    /** Changes when a target endpoint/structure is rebound, even if it reuses physical input slots. */
    val generation: Long
    val width: Int
    val height: Int
    /** Row-major genuine input cells, never the result cell. */
    val inputs: List<RecipeMaterialCell>
    val originalMaterials: List<RecipeMaterialSource>
    /** Observe currently authorized return cells without side effects. Unrelated extra material sources are never return destinations. */
    val returns: List<RecipeMaterialCell>

    /** Opt in to coordinated placement of a single incomplete layer when no complete layer is possible. */
    val allowsPartialFill: Boolean get() = false

    /**
     * Apply exactly these qualified replacements with the target's native input callbacks.
     * Do not take/craft the result, retain the request or change other inventory cells. If a callback
     * fails, HostCommands sends correction and reports uncertain effects; it does not retry or roll back.
     * Leave each input either unchanged or at its exact requested value, even if only some writes finish.
     * Recovery can return proven uncredited withdrawals to unchanged donors and proven displaced input
     * stacks to legal return cells. Changes outside declared cells, unexpected values and a lack of legal
     * return space prevent a general recovery guarantee.
     */
    fun applyInputs(context: ServerCommandContext, recipe: RecipeHolder<CraftingRecipe>, changes: List<RecipeInputChange>) {
        changes.forEach { it.slot.setByPlayer(it.after.copy(), it.before.copy()) }
    }
}

object ServerRecipeFills {
    /** Register during setup with the same target/module/host descriptor exposed to its client. */
    @JvmStatic fun register(commands: RecipeFillCommands, adapter: RecipeFillTargetAdapter) {
        RecipeFillCoordinator.register(commands, adapter)
    }
}

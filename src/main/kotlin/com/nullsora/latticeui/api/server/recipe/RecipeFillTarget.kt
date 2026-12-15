package com.nullsora.latticeui.api.server.recipe

import com.nullsora.latticeui.api.commands.recipe.RecipeFillCommands
import com.nullsora.latticeui.api.server.commands.ServerCommandContext
import com.nullsora.latticeui.api.server.inventory.ModuleSlotIdentity
import com.nullsora.latticeui.server.recipe.RecipeFillCoordinator
import com.nullsora.latticeui.server.recipe.RecipeMaterials
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.CraftingRecipe
import net.minecraft.world.item.crafting.RecipeHolder

/**
 * A currently accessible physical cell. Aliases must supply the same identity as their
 * other views, including a logical [ModuleSlotIdentity] when handlers differ.
 * Only ordinary storage is eligible as a donor; result, equipment, upgrades and ghost cells are excluded.
 * Slots must honor their vanilla contracts for side-effect-free reads, `remove` (return the
 * actual extracted stack), `onTake`, and `setByPlayer`. Do not move items to unreported cells.
 */
class RecipeMaterialCell(val slot: Slot, val identity: ModuleSlotIdentity) {
    @JvmOverloads constructor(slot: Slot, inventoryIdentity: Any = slot.container, cellIndex: Int = slot.containerSlot) :
        this(slot, ModuleSlotIdentity(inventoryIdentity, cellIndex))
    val inventoryIdentity get() = identity.storage
    val cellIndex get() = identity.cell
}

fun interface RecipeMaterialSource {
    /** Resolve legal, ordinary live cells in preference order. No writes or grants during resolution. */
    fun resolve(context: ServerCommandContext): List<RecipeMaterialCell>

    companion object {
        /** A non-slot pool in the target's own order. Never registers it as an extra donor. */
        @JvmStatic fun storage(storage: RecipeMaterialStorage): RecipeMaterialSource = StorageSource(storage)
    }
}

internal class StorageSource(val storage: RecipeMaterialStorage) : RecipeMaterialSource {
    override fun resolve(context: ServerCommandContext) = emptyList<RecipeMaterialCell>()
}

/** A live, target-bound store, not an inventory of invented Slots. All operations must
 * check the bound endpoint and its authority. Observations must not reserve or mutate. */
interface RecipeMaterialStorage {
    /** Same reference across observations and aliases of this store. */
    val inventoryIdentity: Any
    /** Recipe-filtered, ordered, one stack per exact component variant with its
     * extractable count (saturate at Int.MAX_VALUE). Never enumerate individual items. */
    fun candidates(): Sequence<ItemStack>
    fun available(template: ItemStack): Int
    /** Return only real withdrawals; empty and partial withdrawals are legal. */
    fun extract(template: ItemStack, count: Int): ItemStack
    /** Real insertion, including legitimate consumption. Return only the unaccepted remainder. */
    fun refund(stack: ItemStack): ItemStack
}

object ServerRecipeMaterials {
    /** During an authorized result click only. After the target's own refill pool,
     * take one component-exact item from this action's eligible extra storage pages. */
    @JvmStatic fun takeOne(player: ServerPlayer, template: ItemStack): ItemStack = RecipeMaterials.takeOne(player, template)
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
    val originalMaterials: List<RecipeMaterialSource> get() = emptyList()
    /** Original sources in target order. Large stores can filter to this recipe's ingredients. */
    fun materials(recipe: RecipeHolder<CraftingRecipe>): List<RecipeMaterialSource> = originalMaterials
    /** Observe currently authorized return cells without side effects. Unrelated extra material sources are never return destinations. */
    val returns: List<RecipeMaterialCell>
    /** Non-null opts into native storage/player return with overflow dropped, rather
     * than requiring guaranteed room in [returns]. Never redirects to a new binding. */
    val returnStorage: RecipeMaterialStorage? get() = null
    val returnStorageFirst: Boolean get() = true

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

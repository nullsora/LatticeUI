package com.nullsora.latticeui.server.recipe

import com.nullsora.latticeui.api.server.inventory.ModuleSlotIdentity
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialCell
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialStorage
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.carried.NativeClickSettlement
import com.nullsora.latticeui.shared.carried.CarriedKind
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

internal typealias PhysicalCell = ModuleSlotIdentity

internal class RecipeStock(val key: PhysicalCell, val before: ItemStack, val delegates: Boolean,
                           private val source: Slot? = null, val storage: RecipeMaterialStorage? = null) {
    val slot get() = checkNotNull(source)
}

/** An operation borrows one specific page generation. A later view of the same stock
 * can neither supply a missing withdrawal nor receive a stale compensation. */
internal class MaterialPage(val session: CarriedContainerAccess.BankSession, val generation: Long,
                            val slots: List<Pair<PhysicalCell, Slot>>) {
    fun current(): Boolean = CarriedContainerAccess.currentDonor(session) &&
        (generation == 0L || CarriedContainerAccess.controller(session.menu).dynamic
            .carriedGenerationIsCurrent(session.token, generation) && CarriedContainerAccess.currentDonor(session))
}

internal object RecipeMaterials {
    fun pages(player: ServerPlayer, tokens: Collection<Long>): List<MaterialPage>? {
        val menu = player.containerMenu
        val access = CarriedContainerAccess.controller(menu)
        val banks = access.banks.values.mapNotNull { bank -> bank.session?.let { it.token to bank } }.toMap()
        // Server-issued monotone open tokens, not reusable bank IDs or client tab order.
        return tokens.sorted().map { token ->
            val bank = banks[token] ?: return null
            val session = bank.session ?: return null
            if (session.player !== player || session.menu !== menu || session.token != token) return null
            val page = when (session.kind) {
                CarriedKind.SHULKER, CarriedKind.ENDER -> MaterialPage(session, 0, bank.slots.map {
                    PhysicalCell(bank.stockIdentity, it.containerSlot) to it
                })
                CarriedKind.EXTENSION -> {
                    val (generation, slots) = access.dynamic.carriedMaterials(token) ?: return null
                    MaterialPage(session, generation, slots.map { it.identity to it.slot })
                }
            }
            if (!page.current()) return null
            page
        }
    }

    fun stock(player: ServerPlayer, cell: RecipeMaterialCell) = stock(player, cell.identity, cell.slot)

    fun stock(player: ServerPlayer, key: PhysicalCell, slot: Slot): RecipeStock {
        val before = slot.item.copy()
        val delegates = !before.isEmpty && slot.isActive && slot.mayPickup(player) && slot.allowModification(player)
        return RecipeStock(key, before, delegates, slot)
    }

    /** Keep the native extraction boundary, including partial withdrawals and onTake.
     * Record an actual, measured withdrawal before calling effectful post-take hooks. */
    fun withdraw(player: ServerPlayer, slot: Slot, before: ItemStack, count: Int, current: () -> Boolean,
                 record: (ItemStack, ItemStack) -> Unit): Boolean {
        if (!slot.isActive || !slot.mayPickup(player) || !slot.allowModification(player) ||
            !current() || !ItemStack.matches(before, slot.item)) return false
        val taken = slot.remove(count)
        if (taken.isEmpty) return false
        val after = slot.item.copy()
        val delta = if (after.isEmpty || ItemStack.isSameItemSameComponents(before, after)) before.count - after.count else 0
        if (delta > 0 && ItemStack.isSameItemSameComponents(taken, before))
            record(taken.copyWithCount(minOf(taken.count, delta)), after)
        if (after.isEmpty && slot.isActive) slot.setByPlayer(ItemStack.EMPTY, taken)
        slot.onTake(player, taken)
        return delta == count && ItemStack.matches(taken, before.copyWithCount(count)) && ItemStack.matches(after, slot.item)
    }

    fun takeOne(player: ServerPlayer, template: ItemStack): ItemStack {
        if (template.isEmpty || !player.server.isSameThread || player.isCreative) return ItemStack.EMPTY
        return NativeClickSettlement.active(player.containerMenu)?.takeMaterial(player, template) ?: ItemStack.EMPTY
    }

    class Refill(private val player: ServerPlayer, private val pages: List<MaterialPage>, private val current: () -> Boolean) {
        private var withdrawing = false

        fun takeOne(template: ItemStack): ItemStack {
            if (withdrawing || !current()) return ItemStack.EMPTY
            withdrawing = true
            var extracted = ItemStack.EMPTY
            try {
                val seen = hashSetOf<PhysicalCell>()
                for (page in pages) {
                    if (!page.current()) continue
                    for ((key, slot) in page.slots) {
                        if (!seen.add(key)) continue
                        val before = slot.item.copy()
                        if (before.isEmpty || !ItemStack.isSameItemSameComponents(template, before)) continue
                        if (withdraw(player, slot, before, 1, { page.current() && current() }) { stack, _ -> extracted = stack } &&
                            current()) return extracted.also { extracted = ItemStack.EMPTY }
                        if (!extracted.isEmpty || !current()) return ItemStack.EMPTY
                    }
                }
                return ItemStack.EMPTY
            } finally {
                if (!extracted.isEmpty) CarriedContainerAccess.nativeInventory.returnToPlayer(player, extracted)
                withdrawing = false
            }
        }
    }
}

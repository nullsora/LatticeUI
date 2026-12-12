package com.nullsora.latticeui.client.actions.carried

import com.nullsora.latticeui.api.client.inventory.ModuleInventorySlot
import com.nullsora.latticeui.api.client.inventory.ModuleInventorySnapshot
import com.nullsora.latticeui.api.client.inventory.ModuleSlotAppearance
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupStock
import com.nullsora.latticeui.shared.actions.DynamicSlotStock
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import com.nullsora.latticeui.shared.carried.CarriedExtensionStock
import com.nullsora.latticeui.shared.carried.CarriedSlotRole
import com.nullsora.latticeui.shared.menu.ProjectedStockCell
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** Receipt-backed slot objects, outside both the real Menu and its original synchronization tables. */
internal class ClientDynamicSlots(firstIndex: Int) {
    private val groups = linkedMapOf<String, Group>()
    private val carried = linkedMapOf<Long, CarriedGroup>()
    private val carriedGenerations = mutableMapOf<Long, Long>()
    private val indices = mutableMapOf<Int, ClientDynamicSlot>()
    private var nextIndex = firstIndex

    internal class Group(val generation: Long, val slots: Map<String, ClientDynamicSlot>) {
        var metadata = byteArrayOf()
        fun snapshot() = ModuleInventorySnapshot(generation, slots.values.map(ClientDynamicSlot::snapshot), metadata.copyOf())
    }
    internal class CarriedGroup(val stock: CarriedExtensionStock, val group: Group)

    fun group(type: String) = groups[type]
    fun carried(token: Long) = carried[token]
    fun slot(index: Int) = indices[index]

    fun clear() {
        indices.values.forEach(ClientDynamicSlot::retire)
        indices.clear()
        groups.clear()
        carried.clear()
        carriedGenerations.clear()
    }

    private fun retire(group: Group?) {
        group?.slots?.values?.forEach { slot ->
            slot.retire()
            indices.remove(slot.index)
        }
    }
    private fun remove(type: String) = retire(groups.remove(type))
    fun removeCarried(token: Long) {
        carriedGenerations.remove(token)
        retire(carried.remove(token)?.group)
    }

    private fun create(generation: Long, stocks: List<DynamicSlotStock>, carriedStorage: Set<String> = emptySet(),
                       target: (String) -> DynamicSlotTarget): Group {
        val inventories = mutableMapOf<Int, SimpleContainer>()
        return Group(generation, stocks.associate { stock ->
            val container = inventories.getOrPut(stock.inventoryGroup) { SimpleContainer(0) }
            val slot = ClientDynamicSlot(container, target(stock.key), stock, stock.key in carriedStorage).also { it.index = nextIndex++ }
            indices[slot.index] = slot
            stock.key to slot
        })
    }

    private fun Group.hasStructure(stocks: List<DynamicSlotStock>): Boolean =
        slots.values.map { listOf(it.target.key, it.inventoryGroup, it.containerSlot, it.source) } ==
            stocks.map { listOf(it.key, it.inventoryGroup, it.cellGroup, it.source) }

    fun applyCarried(incoming: Map<Long, CarriedExtensionStock>, cursor: ItemStack): Boolean {
        val removed = carriedGenerations.keys - incoming.keys
        var changed = removed.any { it in carried }
        removed.forEach(::removeCarried)
        for ((token, stock) in incoming) {
            val previous = carried[token]
            val knownGeneration = carriedGenerations[token] ?: 0
            if (stock.generation == 0L) {
                if (previous != null) {
                    retire(carried.remove(token)?.group)
                    changed = true
                }
                continue
            }
            if (stock.generation < knownGeneration || stock.generation == knownGeneration && previous == null) continue
            val slots = stock.slots.map { it.slot }
            val group = if (previous == null || previous.stock.generation != stock.generation) {
                changed = true
                retire(carried.remove(token)?.group)
                carriedGenerations[token] = stock.generation
                val storage = stock.slots.filter { it.role == CarriedSlotRole.STORAGE }.mapTo(hashSetOf()) { it.slot.key }
                create(stock.generation, slots, storage) { stock.target(token, it) }
            } else {
                if (previous.stock.descriptor != stock.descriptor || !previous.group.hasStructure(slots) ||
                    previous.stock.slots.map { it.role } != stock.slots.map { it.role }) {
                    retire(carried.remove(token)?.group)
                    changed = true
                    continue
                }
                previous.group
            }
            if (previous == null || !previous.stock.metadata.contentEquals(stock.metadata)) changed = true
            slots.forEach { if (group.slots.getValue(it.key).apply(it, cursor)) changed = true }
            carried[token] = CarriedGroup(stock, group)
        }
        return changed
    }

    /** True if old hit targets or native gesture eligibility must be invalidated. */
    fun apply(incoming: List<DynamicSlotGroupStock>, cursor: ItemStack): Boolean {
        val previousTypes = groups.keys.toSet()
        val present = incoming.mapTo(hashSetOf()) { it.moduleType }
        var changed = previousTypes != present
        (previousTypes - present).forEach(::remove)
        incoming.forEach { group ->
            val previous = groups[group.moduleType]
            val current = if (previous?.generation != group.generation) {
                changed = true
                remove(group.moduleType)
                create(group.generation, group.slots) { DynamicSlotTarget(group.moduleType, group.generation, it) }
                    .also { groups[group.moduleType] = it }
            } else {
                // A different structure must get a new generation. Do not pair by an index.
                if (!previous.hasStructure(group.slots)) {
                    remove(group.moduleType)
                    changed = true
                    return@forEach
                }
                previous
            }
            current.metadata = group.metadata.copyOf()
            group.slots.forEach { stock ->
                if (current.slots.getValue(stock.key).apply(stock, cursor)) changed = true
            }
        }
        return changed
    }
}

/** Native previews consult these read-only hints. The service still rechecks all actual Slot rules. */
internal class ClientDynamicSlot(container: SimpleContainer, val target: DynamicSlotTarget, initial: DynamicSlotStock,
                                 val carriedStorage: Boolean = false) :
    Slot(container, initial.cellGroup, 0, 0), ProjectedStockCell {
    private var stock = initial.copy(item = initial.item.copy())
    private var cursor = ItemStack.EMPTY
    private var retired = false
    private var appearance: ModuleSlotAppearance? = null
    private var appearanceItem = ItemStack.EMPTY
    val inventoryGroup get() = stock.inventoryGroup
    val source get() = stock.source

    fun snapshot() = ModuleInventorySlot(target.key, stock.item.copy(), stock.maxStackSize, isActive, stock.mayPickup)
    fun retire() { retired = true; appearance = null }
    fun apply(next: DynamicSlotStock, cursor: ItemStack): Boolean {
        val activeChanged = next.active != stock.active
        stock = next.copy(item = next.item.copy())
        this.cursor = cursor
        if (!ItemStack.matches(appearanceItem, stock.item)) appearance = null
        return activeChanged
    }
    fun decorate(value: ModuleSlotAppearance?) {
        appearance = value?.copy(displayStack = value.displayStack?.copy(),
            emptyTooltip = value.emptyTooltip.map(Component::copy),
            tooltipSuffix = value.tooltipSuffix.map(Component::copy))
        if (value != null) appearanceItem = stock.item.copy()
    }
    fun displayStack(fallback: ItemStack): ItemStack = appearance?.displayStack ?: fallback
    fun hasAppearance() = appearance != null
    fun renderDecoratedTooltip(gui: GuiGraphics, font: Font, lines: (ItemStack) -> List<Component>, x: Int, y: Int) {
        val stack = displayStack(item)
        val decoration = appearance
        if (stack.isEmpty) {
            val emptyLines = decoration?.emptyTooltip.orEmpty()
            if (emptyLines.isNotEmpty()) gui.renderComponentTooltip(font, emptyLines, x, y)
        } else {
            gui.renderTooltip(font, lines(stack) + decoration?.tooltipSuffix.orEmpty(), stack.tooltipImage, stack, x, y)
        }
    }
    override fun getItem(): ItemStack = if (retired) ItemStack.EMPTY else stock.item
    override fun getNoItemIcon() = appearance?.emptyIcon
    override fun isActive() = !retired && stock.active
    override fun mayPickup(player: Player) = isActive && stock.mayPickup
    override fun mayPlace(stack: ItemStack) =
        isActive && stock.mayPlaceCursor && !cursor.isEmpty && ItemStack.isSameItemSameComponents(stack, cursor)
    override fun getMaxStackSize() = stock.maxStackSize
    override fun getMaxStackSize(stack: ItemStack) = if (mayPlace(stack)) stock.cursorLimit else super.getMaxStackSize(stack)
}

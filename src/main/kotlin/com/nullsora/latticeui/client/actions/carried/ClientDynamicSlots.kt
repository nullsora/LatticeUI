package com.nullsora.latticeui.client.actions.carried

import com.nullsora.latticeui.api.client.inventory.ModuleInventorySlot
import com.nullsora.latticeui.api.client.inventory.ModuleInventorySnapshot
import com.nullsora.latticeui.api.client.inventory.ModuleSlotAppearance
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupStock
import com.nullsora.latticeui.shared.actions.DynamicSlotStock
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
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
    private val indices = mutableMapOf<Int, ClientDynamicSlot>()
    private var nextIndex = firstIndex

    internal class Group(val generation: Long, val slots: Map<String, ClientDynamicSlot>) {
        var metadata = byteArrayOf()
        fun snapshot() = ModuleInventorySnapshot(generation, slots.values.map(ClientDynamicSlot::snapshot), metadata.copyOf())
    }

    fun group(type: String) = groups[type]
    fun slot(index: Int) = indices[index]

    fun clear() {
        indices.values.forEach(ClientDynamicSlot::retire)
        indices.clear()
        groups.clear()
    }

    private fun remove(type: String) {
        groups.remove(type)?.slots?.values?.forEach { slot ->
            slot.retire()
            indices.remove(slot.index)
        }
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
                val inventories = mutableMapOf<Int, SimpleContainer>()
                val slots = group.slots.associate { stock ->
                    val target = DynamicSlotTarget(group.moduleType, group.generation, stock.key)
                    val container = inventories.getOrPut(stock.inventoryGroup) { SimpleContainer(0) }
                    val slot = ClientDynamicSlot(container, target, stock).also { it.index = nextIndex++ }
                    indices[slot.index] = slot
                    stock.key to slot
                }
                Group(group.generation, slots).also { groups[group.moduleType] = it }
            } else {
                // A different structure must get a new generation. Do not pair by an index.
                if (previous.slots.values.map { Triple(it.target.key, it.inventoryGroup, it.containerSlot) } !=
                    group.slots.map { Triple(it.key, it.inventoryGroup, it.cellGroup) }) {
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
internal class ClientDynamicSlot(container: SimpleContainer, val target: DynamicSlotTarget, initial: DynamicSlotStock) :
    Slot(container, initial.cellGroup, 0, 0), ProjectedStockCell {
    private var stock = initial.copy(item = initial.item.copy())
    private var cursor = ItemStack.EMPTY
    private var retired = false
    private var appearance: ModuleSlotAppearance? = null
    private var appearanceItem = ItemStack.EMPTY
    val inventoryGroup get() = stock.inventoryGroup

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

package com.nullsora.latticeui.server.carried

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.server.carried.ServerCarriedContainerView
import com.nullsora.latticeui.api.server.carried.ServerCarriedSlot
import com.nullsora.latticeui.api.server.inventory.ModuleSlotIdentity
import com.nullsora.latticeui.api.server.inventory.ServerCommandModuleInventory
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlot
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlotContext
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlotGroup
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlotProvider
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlots
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupStock
import com.nullsora.latticeui.shared.actions.DynamicSlotStock
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import com.nullsora.latticeui.shared.actions.MAX_DYNAMIC_COLLECTION_CELLS
import com.nullsora.latticeui.shared.actions.validDynamicSlotKey
import com.nullsora.latticeui.shared.carried.CarriedDescriptor
import com.nullsora.latticeui.shared.carried.CarriedExtensionStock
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.CarriedSlotRole
import com.nullsora.latticeui.shared.carried.CarriedSlotStock
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_EXTENSION_SLOTS
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.carried.carriedDynamicGroup
import com.nullsora.latticeui.shared.carried.CARRIED_DYNAMIC_PREFIX
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong

/** Independent Slots only. The owning Menu session still owns its epoch, native cursor and FIFO. */
internal class DynamicModuleInventory {
    private companion object { val identities = AtomicLong() }

    private class Expansion(val context: ServerModuleSlotContext, val provider: ServerModuleSlotProvider) {
        var live: Group? = null
        var observationFailed = false
    }
    private class Group(val structure: Any, val generation: Long, val slots: List<ServerModuleSlot>,
        val active: List<Boolean>, val sources: List<SourceAddress?>) {
        val carried get() = structure as? CarriedStructure
        val byKey = slots.associateBy { it.key }
        val enabled = slots.indices.filter { active[it] }.mapTo(hashSetOf()) { slots[it].key }
        fun matches(view: ServerModuleSlotGroup) = structure == view.structure && slots.size == view.slots.size &&
            slots.indices.all { index ->
                val a = slots[index]; val b = view.slots[index]
                a.key == b.key && a.identity == b.identity && a.source == b.source && a.slot.javaClass == b.slot.javaClass
            }
    }
    private class CarriedStructure(val descriptor: CarriedDescriptor, val upstream: Any, val slots: List<ServerCarriedSlot>) {
        private val policies = slots.map { Triple(it.role, it.suppliesMaterials, it.beforeClick != null) }
        override fun equals(other: Any?) =
            other is CarriedStructure && descriptor == other.descriptor && upstream == other.upstream && policies == other.policies
        override fun hashCode() = 31 * (31 * descriptor.hashCode() + upstream.hashCode()) + policies.hashCode()
    }
    internal class Cell(val module: String, val generation: Long, val entry: ServerModuleSlot, val carried: ServerCarriedSlot? = null)
    internal class Operation(val cells: List<Cell>) {
        val indexBySlot = IdentityHashMap<Slot, Int>().apply {
            cells.forEachIndexed { index, cell -> putIfAbsent(cell.entry.slot, index) }
        }
        fun cell(slot: Slot) = indexBySlot[slot]?.let(cells::get)
    }

    private val expanded = linkedMapOf<String, Expansion>()
    val hasExpansions get() = expanded.isNotEmpty()
    fun hasExpansion(module: String) = module in expanded

    /** An expansion request enrolls the provider, never a cached slot. A null observation
     * has no live group and may recover later within this same expansion. */
    fun expand(module: String, player: ServerPlayer, host: LayoutKind, provider: ServerModuleSlotProvider): Boolean {
        if (module in expanded) return true
        if (module.startsWith(CARRIED_DYNAMIC_PREFIX) || expanded.keys.count { !it.startsWith(CARRIED_DYNAMIC_PREFIX) } >= ServerModuleSlots.MAX_GROUPS)
            return false
        expanded[module] = Expansion(ServerModuleSlotContext(player, host, identities.incrementAndGet()), provider)
        return true
    }

    fun expandCarried(token: Long, player: ServerPlayer, host: LayoutKind, family: ResourceLocation,
        view: () -> ServerCarriedContainerView?) {
        val module = carriedDynamicGroup(token)
        check(module !in expanded)
        expanded[module] = Expansion(ServerModuleSlotContext(player, host, identities.incrementAndGet()), ServerModuleSlotProvider {
            view()?.let { fresh ->
                ServerModuleSlotGroup(CarriedStructure(CarriedDescriptor(family, fresh.descriptor), fresh.structure, fresh.slots.toList()),
                    fresh.slots.map { it.entry }, fresh.metadata)
            }
        })
    }

    fun collapse(module: String): Boolean {
        val expansion = expanded.remove(module) ?: return false
        expansion.context.retire()
        return true
    }

    fun clear(): Boolean {
        if (expanded.isEmpty()) return false
        expanded.values.forEach { it.context.retire() }
        expanded.clear()
        return true
    }

    /** Existing expansions may report unavailable. If the same expansion becomes available
     * later, it gets a fresh generation; an old Slot address never becomes live again. */
    fun refresh(player: ServerPlayer, cursor: ItemStack): Pair<Boolean, List<DynamicSlotGroupStock>> {
        if (expanded.isEmpty()) return false to emptyList()
        var invalidated = false
        val stock = mutableListOf<DynamicSlotGroupStock>()
        val wrappers = IdentityHashMap<Slot, Unit>()
        player.containerMenu.slots.forEach { wrappers[it] = Unit }
        expanded.entries.toList().forEach { (module, expansion) ->
            val old = expansion.live
            val group = observe(module, expansion) { view ->
                val active = view.slots.map { it.slot.isActive }
                val sources = view.slots.mapIndexed { index, entry -> if (active[index]) observedSource(player, entry) else null }
                val current = if (old == null || !old.matches(view) || active != old.active || sources != old.sources)
                    newGroup(view, active, sources) else old
                require(current.slots.none { it.slot in wrappers }) { "Slot wrapper reused by another group or the native host" }
                val observed = stock(module, current, player, cursor, view.metadata)
                current to observed
            }
            if (expanded[module] !== expansion) return@forEach
            val live = group?.first
            if (live !== old) {
                invalidated = true
            }
            expansion.live = live
            if (group != null && live != null) {
                live.slots.forEach { wrappers[it.slot] = Unit }
                stock += group.second
            }
        }
        return invalidated to stock
    }

    private fun stock(module: String, group: Group, player: ServerPlayer, cursor: ItemStack, metadata: ByteArray): DynamicSlotGroupStock {
        val inventories = mutableMapOf<Any, Int>()
        val cells = mutableMapOf<ModuleSlotIdentity, Int>()
        return DynamicSlotGroupStock(module, group.generation, group.slots.mapIndexed { index, entry ->
            val slot = entry.slot
            val active = group.active[index]
            val item = slot.item.copy()
            DynamicSlotStock(entry.key, item, (if (item.isEmpty) slot.maxStackSize else slot.getMaxStackSize(item)).coerceAtLeast(0), active,
                active && slot.mayPickup(player),
                active && !cursor.isEmpty && slot.mayPlace(cursor.copy()),
                if (cursor.isEmpty || !active) 0 else slot.getMaxStackSize(cursor.copy()).coerceAtLeast(0),
                inventories.getOrPut(entry.identity.storageGroup()) { inventories.size },
                cells.getOrPut(entry.identity) { cells.size },
                group.sources[index])
        }, metadata.copyOf())
    }

    fun operation() = Operation(expanded.flatMap { (module, expansion) ->
        expansion.live?.let { group -> group.slots.mapIndexed { index, entry ->
            Cell(module, group.generation, entry, group.carried?.slots?.get(index))
        } }.orEmpty()
    })

    fun target(target: DynamicSlotTarget): ServerModuleSlot? = expanded[target.moduleType]?.live
        ?.takeIf { it.generation == target.generation && target.key in it.enabled }?.byKey?.get(target.key)

    fun collection(scope: List<DynamicSlotGroupRef>): List<Slot>? {
        if (scope.size > ServerModuleSlots.MAX_GROUPS || scope.any { it.moduleType.startsWith(CARRIED_DYNAMIC_PREFIX) } ||
            scope.map { it.moduleType }.toSet().size != scope.size ||
            scope.sumOf { it.keys.size.toLong() } > MAX_DYNAMIC_COLLECTION_CELLS) return null
        val byModule = scope.associateBy { it.moduleType }
        if (byModule.keys.any { it !in expanded }) return null
        return buildList {
            for ((module, expansion) in expanded) {
                val ref = byModule[module] ?: continue
                val group = expansion.live?.takeIf { it.generation == ref.generation } ?: return null
                val selected = ref.keys.toHashSet()
                if (selected.isEmpty() || selected.size != ref.keys.size || !group.enabled.containsAll(selected)) return null
                // Client chooses the subset, not candidate order.
                group.slots.filter { it.key in selected }.forEach { add(it.slot) }
            }
        }
    }

    fun carriedCollection(token: Long): List<Slot> {
        val group = expanded[carriedDynamicGroup(token)]?.live ?: return emptyList()
        val carried = group.carried ?: return emptyList()
        return group.slots.mapIndexedNotNull { index, entry ->
            entry.slot.takeIf { group.active[index] && carried.slots[index].role == CarriedSlotRole.STORAGE }
        }
    }

    fun carriedMaterials(token: Long): Pair<Long, List<ServerModuleSlot>>? {
        val group = expanded[carriedDynamicGroup(token)]?.live ?: return null
        val carried = group.carried ?: return null
        return group.generation to group.slots.filterIndexed { index, _ ->
            val cell = carried.slots[index]
            group.active[index] && cell.role == CarriedSlotRole.STORAGE && cell.suppliesMaterials
        }
    }

    fun carriedStock(stock: DynamicSlotGroupStock): CarriedExtensionStock? {
        val carried = expanded[stock.moduleType]?.live?.takeIf { it.generation == stock.generation }?.carried ?: return null
        return CarriedExtensionStock(carried.descriptor, stock.generation, stock.slots.mapIndexed { index, slot ->
            CarriedSlotStock(slot, carried.slots[index].role)
        }, stock.metadata)
    }

    fun carriedGenerationIsCurrent(token: Long, generation: Long): Boolean {
        val module = carriedDynamicGroup(token)
        val expansion = expanded[module] ?: return false
        val group = expansion.live?.takeIf { it.generation == generation } ?: return false
        val matches = observe(module, expansion) { view ->
            expanded[module] === expansion && group.matches(view) && group.active == view.slots.map { it.slot.isActive }
        } == true
        if (!matches && expansion.live === group) expansion.live = null
        return matches
    }

    fun commandInventory(module: String, ownsHost: () -> Boolean): ServerCommandModuleInventory? = expanded[module]?.let { expansion ->
        expansion.live?.let { group ->
            ServerCommandModuleInventory(expansion.context.accessId, group.generation) { key ->
                group.byKey[key]?.let { entry ->
                    entry.slot.takeIf { ownsHost() && stillValid(Cell(module, group.generation, entry)) && ownsHost() }
                }
            }
        }
    }

    /** Slot callbacks can change upstream structure halfway through a native multi-cell
     * click. Requalify before further writes; don't rebuild the set vanilla is iterating. */
    fun stillValid(cell: Cell): Boolean {
        val expansion = expanded[cell.module] ?: return false
        val group = expansion.live?.takeIf { it.generation == cell.generation } ?: return false
        return observe(cell.module, expansion) { view ->
            expanded[cell.module] === expansion && group.matches(view) &&
                view.slots.withIndex().any { (index, entry) ->
                    entry.key == cell.entry.key && entry.slot.isActive &&
                        observedSource(expansion.context.player, entry) == group.sources[index]
                }
        }.also { valid -> if (valid != true && expansion.live === group) expansion.live = null } == true
    }

    fun cellItemSafely(cell: Cell): ItemStack? = try {
        cell.entry.slot.item.copy()
    } catch (failure: Throwable) {
        if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
        expanded[cell.module]?.let { expansion ->
            if (expansion.live?.generation == cell.generation) expansion.live = null
            failObservation(cell.module, expansion, failure)
        }
        null
    }

    fun invalidateFailedAction(operation: Operation?, failure: Throwable) {
        operation?.cells?.distinctBy { it.module }?.forEach { cell ->
            val expansion = expanded[cell.module] ?: return@forEach
            if (expansion.live?.generation == cell.generation) {
                expansion.live = null
                failObservation(cell.module, expansion, failure)
            }
        }
    }

    private fun newGroup(view: ServerModuleSlotGroup, active: List<Boolean>, sources: List<SourceAddress?>) =
        Group(view.structure, identities.incrementAndGet(), view.slots, active, sources)

    private fun observedSource(player: ServerPlayer, entry: ServerModuleSlot): SourceAddress? =
        entry.source?.takeIf { CarriedLocations.resolve(player, it)?.stack === entry.slot.item }

    private fun <T> observe(module: String, expansion: Expansion, inspect: (ServerModuleSlotGroup) -> T): T? = try {
        expansion.context.takeIf { it.isCurrent() }?.let(expansion.provider::slots)?.takeIf { expansion.context.isCurrent() }?.let { result ->
            val max = if (module.startsWith(CARRIED_DYNAMIC_PREFIX)) MAX_CARRIED_EXTENSION_SLOTS else ServerModuleSlots.MAX_SLOTS_PER_GROUP
            require(result.slots.size <= max && result.metadata.size <= ServerModuleSlots.MAX_METADATA_BYTES)
            val keys = hashSetOf<String>()
            val wrappers = IdentityHashMap<Slot, Unit>()
            require(result.slots.all { keys.add(it.key) && validDynamicSlotKey(it.key) && wrappers.put(it.slot, Unit) == null })
            inspect(result.copy(slots = result.slots.toList(), metadata = result.metadata.copyOf()))
        }.also { expansion.observationFailed = false }
    } catch (failure: Throwable) {
        if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
        failObservation(module, expansion, failure)
        null
    }

    private fun failObservation(module: String, expansion: Expansion, failure: Throwable) {
        if (!expansion.observationFailed)
            LatticeUI.LOGGER.warn("Dynamic inventory provider {} could not supply a valid real group", module, failure)
        expansion.observationFailed = true
    }
}

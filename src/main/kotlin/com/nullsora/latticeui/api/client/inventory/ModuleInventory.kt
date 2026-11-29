package com.nullsora.latticeui.api.client.inventory

import com.mojang.datafixers.util.Pair
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.ItemStack

/** The server owns the inventory. This port only reads stock and places native hit targets. */
interface ModuleInventoryPort {
    val status: ModuleInventoryStatus
    fun snapshot(): ModuleInventorySnapshot?

    /**
     * Replaces this module's visible cells. Coordinates are the local upper-left corners
     * of 16×16 native slots. Unknown, overlapping, out-of-bounds, and old-generation
     * placements are rejected. At most 128 external cells may be placed across the
     * host, so their complete collection scope fits in one request. Call during tick
     * or input, never during rendering.
     */
    fun place(generation: Long, slots: List<ModuleSlotPlacement>): Boolean
}

enum class ModuleInventoryStatus { WAITING, UNAVAILABLE, READY }

/** All items and metadata are detached from the host's stock. */
data class ModuleInventorySnapshot(
    val generation: Long,
    val slots: List<ModuleInventorySlot>,
    val metadata: ByteArray,
)

data class ModuleInventorySlot(
    val key: String,
    val stack: ItemStack,
    val limit: Int,
    val active: Boolean,
    val mayPickup: Boolean,
)

data class ModuleSlotPlacement(
    val key: String,
    val x: Int,
    val y: Int,
    val appearance: ModuleSlotAppearance? = null,
)

/** Optional decoration. It never changes the item used by the host's native gestures. */
data class ModuleSlotAppearance(
    val displayStack: ItemStack? = null,
    val emptyIcon: Pair<ResourceLocation, ResourceLocation>? = null,
    val emptyTooltip: List<Component> = emptyList(),
    val tooltipSuffix: List<Component> = emptyList(),
)

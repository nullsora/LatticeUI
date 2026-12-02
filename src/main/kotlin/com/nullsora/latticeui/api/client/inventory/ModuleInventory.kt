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

    /**
     * During tick or input, ask the host for the open area attached to an 18 px-thick strip.
     * The returned area can have fewer lines or omit its far-edge control track. Null means
     * no area is open. All coordinates, including reverse expansion, are module-local.
     */
    fun hoverArea(axis: ModuleInventoryAxis, lines: Int, controls: Boolean): ModuleInventoryHoverArea? = null

    /** Effective pointer target of this module, including its open area. */
    fun hoveredSlotKey(): String? = null

    /** Publish both the strip and its visible overflow using the area offered in the same callback. */
    fun place(generation: Long, slots: List<ModuleSlotPlacement>, hover: ModuleInventoryHoverArea?): Boolean =
        hover == null && place(generation, slots)
}

enum class ModuleInventoryAxis { HORIZONTAL, VERTICAL }

enum class ModuleInventoryHoverPart { BACKGROUND, CONTROLS }

/** Overflow tracks start at the edge touching the strip; an optional control track comes last. */
data class ModuleInventoryHoverArea(
    val axis: ModuleInventoryAxis,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val lines: Int,
    val forward: Boolean,
    val controls: Boolean,
)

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
    val control: ModuleSlotControl? = null,
)

/** Small control drawn in the upper-right corner. It accepts a matched left click only
 * when the cursor is empty and no native gesture owns the pointer. See SlotControlActivated. */
data class ModuleSlotControl(
    val texture: ModuleSlotControlTexture?,
    val fallbackColor: Int,
    val tooltip: Component,
    val enabled: Boolean = true,
)

/** An 8×8 logical crop of a texture managed by the Minecraft resource manager. */
data class ModuleSlotControlTexture(
    val id: ResourceLocation,
    val u: Int,
    val v: Int,
    val textureWidth: Int,
    val textureHeight: Int,
)

/** Optional decoration. It never changes the item used by the host's native gestures. */
data class ModuleSlotAppearance(
    val displayStack: ItemStack? = null,
    val emptyIcon: Pair<ResourceLocation, ResourceLocation>? = null,
    val emptyTooltip: List<Component> = emptyList(),
    val tooltipSuffix: List<Component> = emptyList(),
    val standardBackground: Boolean = false,
)

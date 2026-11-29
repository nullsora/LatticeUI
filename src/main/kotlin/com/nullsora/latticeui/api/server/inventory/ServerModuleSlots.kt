package com.nullsora.latticeui.api.server.inventory

import com.nullsora.latticeui.api.LayoutKind
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot

/** A physical cell, independent of Slot wrapper and display order. Use the same storage
 * object and cell for every view of a real slot. Storage equality is reference identity. */
class ModuleSlotIdentity(val storage: Any, val cell: Int) {
    override fun equals(other: Any?) = other is ModuleSlotIdentity && storage === other.storage && cell == other.cell
    override fun hashCode() = 31 * System.identityHashCode(storage) + cell
}

/** key is a stable semantic address, not a display index. Use ASCII letters, digits or `_.:/-`.
 * Supply independent Slot wrappers, never entries from the host's native slot table.
 * For aliases use separate wrappers and the same physical identity. Match native Slot's
 * synchronous contract: after a positive permission check, a normally returning setter
 * has accepted the legal write (its callbacks may then transform or consume the item). */
data class ServerModuleSlot(val key: String, val slot: Slot, val identity: ModuleSlotIdentity)

/** structure is compared by equality: supply an immutable value that changes on structural
 * rebuilds (including an upstream handler replacement, even at the same capacity).
 * Slot wrappers may be recreated; physical identity, structure and keys must not change
 * merely because of a query. The host may retain a Slot through that generation to preserve
 * native drag membership, so its item and permission/limit reads must use live backing. */
data class ServerModuleSlotGroup(val structure: Any, val slots: List<ServerModuleSlot>, val metadata: ByteArray = byteArrayOf())

/** A fresh accessId for every expansion in an exact host stage, not a persistent player ID. */
class ServerModuleSlotContext internal constructor(val player: ServerPlayer, val host: LayoutKind, val accessId: Long) {
    private var menu: AbstractContainerMenu? = player.containerMenu
    private val connection = player.connection

    /** Server-thread-only lease check. Use it again after callbacks before mutating a Slot.
     * A current lease is not proof that the provider's backing or structure is unchanged. */
    fun isCurrent(): Boolean = player.server.isSameThread && menu?.let {
        player.containerMenu === it && player.connection === connection && player.isAlive &&
            !player.isRemoved && !player.hasDisconnected()
    } == true

    internal fun retire() { menu = null }
}

/** Current authorization of the receiving command's own module only. Check generation
 * against the request before applying a page/mode/slot command. Do not retain the context
 * or any borrowed Slot beyond the synchronous command. */
class ServerCommandModuleInventory internal constructor(val accessId: Long, val generation: Long,
    private var resolve: ((String) -> Slot?)?) {
    fun slot(key: String): Slot? = resolve?.invoke(key)
    internal fun end() { resolve = null }
}

fun interface ServerModuleSlotProvider {
    /** Server thread, for the real current player and layout. Return null when unavailable.
     * This is an observation, not an open/close callback: do not mutate or stage inventory here.
     * Slot queries (getItem, isActive, limits, mayPlace and mayPickup) must also be inert.
     * Module cells are not automatically registered as carried sources. */
    fun slots(context: ServerModuleSlotContext): ServerModuleSlotGroup?
}

/** One ordered real slot group per module type and host. The host grants access only for an
 * explicitly expanded module; no provider is evaluated for an unexpanded module. */
object ServerModuleSlots {
    const val MAX_GROUPS = 8
    const val MAX_SLOTS_PER_GROUP = 128
    const val MAX_KEY_LENGTH = 128
    const val MAX_METADATA_BYTES = 4096

    private val providers = mutableMapOf<String, ServerModuleSlotProvider>()

    @Synchronized
    fun register(moduleType: String, provider: ServerModuleSlotProvider) {
        require(moduleType !in providers) { "Duplicate dynamic slot provider for $moduleType" }
        providers[moduleType] = provider
    }

    @Synchronized
    internal fun find(moduleType: String): ServerModuleSlotProvider? = providers[moduleType]
}

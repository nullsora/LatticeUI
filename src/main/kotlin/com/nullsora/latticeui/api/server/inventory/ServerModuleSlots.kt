package com.nullsora.latticeui.api.server.inventory

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.carried.CARRIED_DYNAMIC_PREFIX
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot

/** A physical cell, independent of Slot wrapper and display order. Use the same storage
 * object and cell for every view of a real slot. Storage equality is reference identity. */
class ModuleSlotIdentity private constructor(val storage: Any, val cell: Int, private val logical: Boolean) {
    constructor(storage: Any, cell: Int) : this(storage, cell, false)

    companion object {
        /** Use a namespaced immutable upstream ID when different live handler objects
         * expose the same physical inventory. Do not use source position as this ID. */
        @JvmStatic fun logical(storageKey: Any, cell: Int) = ModuleSlotIdentity(storageKey, cell, true)
    }

    internal fun storageGroup(): Any = if (logical) LogicalStorage(storage) else ReferenceStorage(storage)
    private data class LogicalStorage(val key: Any)
    private class ReferenceStorage(val value: Any) {
        override fun equals(other: Any?) = other is ReferenceStorage && value === other.value
        override fun hashCode() = System.identityHashCode(value)
    }

    override fun equals(other: Any?) = other is ModuleSlotIdentity && logical == other.logical && cell == other.cell &&
        if (logical) storage == other.storage else storage === other.storage
    override fun hashCode() = 31 * (if (logical) storage.hashCode() else System.identityHashCode(storage)) + cell
}

/** key is a stable semantic address, not a display index. Use ASCII letters, digits or `_.:/-`.
 * Supply independent Slot wrappers, never entries from the host's native slot table.
 * For aliases use separate wrappers and the same physical identity. Match native Slot's
 * synchronous contract: after a positive permission check, a normally returning setter
 * has accepted the legal write (its callbacks may then transform or consume the item).
 * Optional source only advertises the position of this real cell; the independently
 * registered location provider must resolve its exact backing reference to grant access. */
data class ServerModuleSlot(val key: String, val slot: Slot, val identity: ModuleSlotIdentity,
    val source: SourceAddress? = null)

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
    private val cursorOnly = ServerModuleSlotProvider { ServerModuleSlotGroup(Unit, emptyList()) }

    /** One shared managed cursor stage, no inventory cells. Each view must still independently
     * qualify its resource endpoint inside its commands. */
    fun registerCursorOnly(moduleType: String) = register(moduleType, cursorOnly)

    internal fun cursorOnly(provider: ServerModuleSlotProvider) = provider === cursorOnly

    @Synchronized
    fun register(moduleType: String, provider: ServerModuleSlotProvider) {
        require(!moduleType.startsWith(CARRIED_DYNAMIC_PREFIX)) { "Reserved carried inventory address" }
        require(moduleType !in providers) { "Duplicate dynamic slot provider for $moduleType" }
        providers[moduleType] = provider
    }

    @Synchronized
    internal fun find(moduleType: String): ServerModuleSlotProvider? = providers[moduleType]
}

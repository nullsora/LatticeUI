package com.nullsora.latticeui.api.server.carried

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlot
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.shared.carried.CarriedSlotRole
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_RESOURCE_LENGTH
import com.nullsora.latticeui.shared.carried.SourceAddress
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** Borrowed exact source, never obtained from client item data. The provider still decides
 * whether the item and its actual carrying position qualify for this family. */
class ServerCarriedSource internal constructor(val player: ServerPlayer, val address: SourceAddress,
    val stack: ItemStack, val host: LayoutKind, val currentMenu: AbstractContainerMenu,
    private val current: () -> Boolean) {
    /** Checks the source/host lease, not that a particular upstream handler is still current. */
    fun isCurrent(): Boolean = current()
}

data class ServerCarriedSlot(val entry: ServerModuleSlot, val role: CarriedSlotRole = CarriedSlotRole.STORAGE,
    val suppliesMaterials: Boolean = role == CarriedSlotRole.STORAGE, val beforeClick: ServerCarriedSlotClick? = null)

fun interface ServerCarriedSlotClick {
    /** Called once for the current explicit target, with the live host cursor. True means
     * handled (including an upstream rejection); false requests the normal storage click,
     * subject to revalidation. UPGRADE does not fall through to vanilla inventory operations. */
    fun beforeClick(menu: AbstractContainerMenu, type: ClickType, button: Int, isCurrent: () -> Boolean): Boolean
}

/** Borrow real independent Slot wrappers, not a content copy and never the native host's
 * Slot objects. Use stable keys and physical identities; structure must change when a
 * handler/role/order or active-cell layout changes in a way that makes a formerly borrowed Slot unsafe.
 * Different views of one cell must report the same identity. Metadata is presentation-only. */
data class ServerCarriedContainerView(val descriptor: ResourceLocation, val structure: Any,
    val slots: List<ServerCarriedSlot>, val metadata: ByteArray = byteArrayOf())

fun interface ServerCarriedContainerProvider {
    /** Pure server-thread observation (including Slot getters/rule queries), null denies.
     * No tick, open, write, or cursor simulation here. Recheck upstream state in mutating
     * callbacks as appropriate; the host does not know upstream upgrade identities. */
    fun view(source: ServerCarriedSource): ServerCarriedContainerView?

    /** Pure preflight; new sources whose upstream handler needs initialization must
     * override this without allocating persistent storage or opening a native GUI. */
    fun presentation(source: ServerCarriedSource): ResourceLocation? = view(source)?.descriptor

    /** Stable value identity of the real upstream stock, if already assigned. Pure:
     * return null rather than assigning an ID during a preflight or restore check. */
    fun inventoryIdentity(source: ServerCarriedSource): Any? = null

    /** Called once on accepted Ready in the real current host, with source guards
     * installed. Initialize genuine upstream state here if needed. */
    fun prepare(source: ServerCarriedSource): Boolean = true
}

object ServerCarriedContainers {
    private val providers = linkedMapOf<ResourceLocation, ServerCarriedContainerProvider>()

    @Synchronized
    fun register(family: ResourceLocation, provider: ServerCarriedContainerProvider) {
        require(family.toString().length <= MAX_CARRIED_RESOURCE_LENGTH && family !in providers)
        providers[family] = provider
    }

    @Synchronized
    internal fun providers() = providers.toMap()
}

/** Only live during the receiving, FIFO-qualified Host Command. Never retain the lease or
 * its Slots. Recheck after upstream callbacks and before further writes. */
class ServerCarriedCommandAccess internal constructor(val source: ServerCarriedSource,
    private val current: () -> Boolean, private val resolve: (String) -> Slot?,
    private val retireHost: () -> Boolean) {
    fun isCurrent(): Boolean = current()
    fun slot(key: String): Slot? = if (isCurrent()) resolve(key) else null

    /** Before a native opener takes over. Retires the old authority and settles the
     * InventoryMenu cursor that the native transition would otherwise skip. It neither
     * closes a Menu nor clears crafting inputs. Foreign Menus are settled by the real opener. */
    fun endHostAccess(): Boolean = isCurrent() && retireHost()
}

object ServerCarriedLocations {
    /** Report before the real cell write (including when the destination is written first). */
    @JvmStatic fun beforeWrite(player: ServerPlayer, address: SourceAddress, replacement: ItemStack) =
        CarriedContainerAccess.beforeSourceWrite(player, address, replacement)

    /** Report before a cell disappears, is replaced or aliases a different backing cell. */
    @JvmStatic fun beforeChange(player: ServerPlayer, address: SourceAddress) =
        CarriedContainerAccess.beforeSourceChange(player, address)
}

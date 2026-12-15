package com.nullsora.latticeui.client.actions.carried

import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerListener
import net.minecraft.world.inventory.InventoryMenu
import java.lang.ref.WeakReference

/** Only the initial creative listener would turn existing slot deltas into server writes.
 * Never advance the native baseline early or suppress other listeners and subsequent edits. */
internal object CreativeSourceBaseline {
    private var inventory: WeakReference<InventoryMenu>? = null
    private var slots = 0L
    private var attaching: ContainerListener? = null

    fun accept(mask: Long, connection: Connection) {
        val client = Minecraft.getInstance()
        if (client.connection?.connection !== connection || !connection.isConnected) return
        val menu = client.player?.inventoryMenu ?: return
        inventory = if (mask == 0L) null else WeakReference(menu)
        slots = mask
    }

    @JvmStatic fun attach(menu: InventoryMenu, listener: ContainerListener, install: Runnable) {
        val previous = attaching
        attaching = if (inventory?.get() === menu && Minecraft.getInstance().player?.inventoryMenu === menu) listener else null
        try { install.run() } finally { attaching = previous }
    }

    @JvmStatic fun initialEcho(listener: Any, menu: AbstractContainerMenu, index: Int): Boolean =
        listener === attaching && inventory?.get() === menu && index in 5..45 && slots and (1L shl index) != 0L
}

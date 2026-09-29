package com.nullsora.latticeui.server

import com.nullsora.latticeui.server.ShulkerPackets.State
import com.nullsora.latticeui.mixin.MenuSlotAccess
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.ShulkerBoxSlot
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.level.block.ShulkerBoxBlock
import java.util.concurrent.atomic.AtomicLong

/** Server-authoritative access lives on each player's existing InventoryMenu, including its cursor. */
object ShulkerAccess {
    const val FIRST_SLOT = 46
    const val SLOT_COUNT = 27
    private val nextToken = AtomicLong()

    private fun inventory(menu: InventoryMenu) = (menu as ShulkerSlots).`latticeui$boxInventory`()

    /** Only an authorized open (or its confirmed client State) may change this menu's shape.
     * Slots survive module close so the same menu retains stable indices on later opens. */
    @JvmStatic fun ensureSlots(menu: InventoryMenu): Boolean {
        if (menu.slots.size == FIRST_SLOT) {
            val contents = inventory(menu)
            repeat(SLOT_COUNT) { index ->
                (menu as MenuSlotAccess).`latticeui$addSlot`(ShulkerBoxSlot(contents, index,
                    8 + index % 9 * 18, 18 + index / 9 * 18))
            }
        }
        return hasAttachedSlots(menu)
    }

    @JvmStatic fun hasAttachedSlots(menu: InventoryMenu): Boolean =
        menu.slots.size >= FIRST_SLOT + SLOT_COUNT && (0 until SLOT_COUNT).all { index ->
            val slot = menu.getSlot(FIRST_SLOT + index)
            slot is ShulkerBoxSlot && slot.container === inventory(menu) && slot.containerSlot == index
        }

    private fun usableWithoutSession(menu: InventoryMenu, slot: Int): Boolean =
        !hasAttachedSlots(menu) || slot !in FIRST_SLOT until FIRST_SLOT + SLOT_COUNT

    @JvmStatic fun isShulker(item: ItemStack): Boolean =
        (item.item as? BlockItem)?.block is ShulkerBoxBlock

    /** Placed shulkers unpack CONTAINER_LOOT on first use. Never overwrite it with a partial CONTAINER. */
    @JvmStatic fun hasUnmaterializedLoot(item: ItemStack): Boolean = item.has(DataComponents.CONTAINER_LOOT)

    private fun mayInteract(player: ServerPlayer, menu: InventoryMenu): Boolean =
        !player.isSpectator && !player.gameMode.isCreative && player.isAlive && !player.hasDisconnected() &&
            player.containerMenu === menu && menu.stillValid(player)

    /** Vanilla may send a full menu snapshot on an unrelated click or a state-id mismatch.
     * An already-expanded menu must still expose at most its 46 original slots until Ready. */
    private class PendingAwareSynchronizer(
        private val delegate: ContainerSynchronizer,
        private val contents: ShulkerInventory,
    ) : ContainerSynchronizer {
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            if (contents.clientReady) {
                delegate.sendInitialData(menu, items, carried, data)
            } else {
                val native = NonNullList.create<ItemStack>()
                for (index in 0 until minOf(FIRST_SLOT, items.size)) native.add(items[index])
                delegate.sendInitialData(menu, native, carried, data)
            }
        }

        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) {
            if (contents.clientReady || slot < FIRST_SLOT) delegate.sendSlotChange(menu, slot, item)
        }

        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) =
            delegate.sendCarriedChange(menu, item)

        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) =
            delegate.sendDataChange(menu, id, value)
    }

    private fun ensureSyncBarrier(menu: InventoryMenu, contents: ShulkerInventory) {
        val access = menu as MenuSlotAccess
        val synchronizer = access.`latticeui$getSynchronizer`() ?: return
        if (synchronizer !is PendingAwareSynchronizer)
            access.`latticeui$setSynchronizer`(PendingAwareSynchronizer(synchronizer, contents))
    }

    /** Only direct inventory indices 0..35; zero is denial, never a client-owned item snapshot. */
    @JvmStatic fun open(player: ServerPlayer, source: Int): Long {
        val menu = player.inventoryMenu
        val box = inventory(menu)
        if (!ShulkerConfig.ENABLED.get() || !mayInteract(player, menu) ||
            source !in 0..35 || box.session != null) return 0
        val stack = player.inventory.getItem(source)
        if (!isShulker(stack) || stack.count != 1 || hasUnmaterializedLoot(stack)) return 0
        if (!ensureSlots(menu)) return 0
        val session = Session(player, source, stack, nextToken.incrementAndGet(), ready = true)
        box.load(session)
        box.clientReady = true // Direct GameTest entry; network Open uses prepareOpen + Ready instead.
        return session.token
    }

    /** Network Open only reserves the source and token. Do not append slots or read its contents. */
    fun prepareOpen(player: ServerPlayer, source: Int): Long {
        val menu = player.inventoryMenu
        val box = inventory(menu)
        if (!ShulkerConfig.ENABLED.get() || !mayInteract(player, menu) ||
            source !in 0..35 || box.session != null ||
            menu.slots.size != FIRST_SLOT && !hasAttachedSlots(menu)) return 0
        val stack = player.inventory.getItem(source)
        if (!isShulker(stack) || stack.count != 1 || hasUnmaterializedLoot(stack)) return 0
        ensureSyncBarrier(menu, box)
        val session = Session(player, source, stack, nextToken.incrementAndGet())
        box.prepare(session)
        return session.token
    }

    /** A Ready is useful only for this player's current pending source and token. */
    fun ready(player: ServerPlayer, token: Long): Boolean {
        val menu = player.inventoryMenu
        val box = inventory(menu)
        val session = box.session ?: return false
        if (token == 0L || session.token != token || session.player !== player || session.ready) return false
        if (!valid(session)) {
            closeMenu(menu)
            return false
        }
        if (!ensureSlots(menu)) {
            closeMenu(menu)
            return false
        }
        session.ready = true
        box.load(session)
        box.clientReady = true
        return true
    }

    @JvmStatic fun token(player: ServerPlayer): Long {
        val session = inventory(player.inventoryMenu).session ?: return 0
        if (!valid(session)) {
            closeMenu(player.inventoryMenu)
            return 0
        }
        return session.token
    }

    @JvmStatic fun source(player: ServerPlayer): Int =
        if (token(player) == 0L) -1 else inventory(player.inventoryMenu).session!!.source

    @JvmStatic fun close(player: ServerPlayer, token: Long) {
        if (token != 0L && token == token(player)) closeMenu(player.inventoryMenu)
    }

    @JvmStatic fun closeMenu(menu: InventoryMenu) {
        val box = inventory(menu)
        val session = box.session ?: return
        box.load(null)
        // If invalidation interrupts a native drag, reset its private quick-craft phase
        // without touching the cursor or a slot. Otherwise the first later vanilla click
        // merely resets the server drag while the client predicts a real inventory action.
        menu.clicked(-1, 0, ClickType.PICKUP, session.player)
        menu.broadcastChanges()
        if (!session.player.hasDisconnected() && session.player.connection.hasChannel(State.TYPE))
            session.player.connection.send(State(0, 0, -1, 5))
    }

    @JvmStatic fun check(player: ServerPlayer) {
        val session = inventory(player.inventoryMenu).session ?: return
        if (!valid(session)) closeMenu(player.inventoryMenu)
    }

    @JvmStatic fun beforeInventoryWrite(player: ServerPlayer, source: Int, replacement: ItemStack) {
        val session = inventory(player.inventoryMenu).session
        if (session != null && session.source == source && session.stack !== replacement) closeMenu(player.inventoryMenu)
    }

    @JvmStatic fun beforeInventoryRemoval(player: ServerPlayer, source: Int) {
        val session = inventory(player.inventoryMenu).session
        if (session != null && (source == -1 || session.source == source)) closeMenu(player.inventoryMenu)
    }

    @JvmStatic fun beforeInventoryReferenceRemoval(player: ServerPlayer, stack: ItemStack) {
        val session = inventory(player.inventoryMenu).session
        if (session != null && session.stack === stack) closeMenu(player.inventoryMenu)
    }

    private fun valid(session: Session): Boolean =
        ShulkerConfig.ENABLED.get() && session.player.inventoryMenu === session.player.containerMenu &&
            mayInteract(session.player, session.player.inventoryMenu) &&
            session.player.inventory.getItem(session.source) === session.stack &&
            session.stack.count == 1 && isShulker(session.stack) && !hasUnmaterializedLoot(session.stack) &&
            session.stack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) == session.contents

    /** At the vanilla click boundary; source movement closes before pickup/shift/swap/throw executes. */
    @JvmStatic fun beforeClick(player: ServerPlayer, slot: Int, button: Int, type: ClickType): Boolean {
        val menu = player.inventoryMenu
        val box = inventory(menu)
        val session = box.session ?: return usableWithoutSession(menu, slot)
        if (!valid(session)) {
            closeMenu(menu)
            return usableWithoutSession(menu, slot)
        }
        val sourceSlot = if (session.source < 9) session.source + 36 else session.source
        if (slot == sourceSlot || type == ClickType.SWAP && button == session.source) {
            closeMenu(menu)
            return usableWithoutSession(menu, slot)
        }
        // During access no unversioned vanilla packet can touch ANY slot: double-collect and drag
        // can scan slots beyond the clicked one. The tokened payload must route the entire sequence.
        return box.authorized
    }

    @JvmStatic fun click(player: ServerPlayer, token: Long, slot: Int, button: Int, type: ClickType?): Boolean {
        if (token == 0L || token != token(player) || inventory(player.inventoryMenu).session?.ready != true ||
            !mayInteract(player, player.inventoryMenu) ||
            type == null || type == ClickType.CLONE ||
            slot < -999 || slot >= FIRST_SLOT + SLOT_COUNT || slot < 0 && slot != -999 ||
            slot == -999 && type != ClickType.PICKUP && type != ClickType.QUICK_CRAFT ||
            type == ClickType.QUICK_CRAFT &&
                (AbstractContainerMenu.getQuickcraftHeader(button) > 2 ||
                    AbstractContainerMenu.getQuickcraftHeader(button) == 1 && slot < 0) ||
            type == ClickType.SWAP && button !in 0..8 && button != 40 ||
            type in listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.THROW, ClickType.PICKUP_ALL) && button !in 0..1
        ) return false
        val menu = player.inventoryMenu
        val box = inventory(menu)
        box.authorized = true
        try {
            menu.clicked(slot, button, type, player)
            menu.broadcastChanges()
            return true
        } finally {
            box.authorized = false
        }
    }

    /** InventoryMenu's normal shift rules auto-equip and do not cover appended slots. Box -> inventory only. */
    @JvmStatic fun quickMoveFromBox(menu: InventoryMenu, player: Player, index: Int): ItemStack {
        val slot = menu.getSlot(index)
        if (!slot.hasItem() || player is ServerPlayer &&
            (menu !== player.inventoryMenu || token(player) == 0L || inventory(menu).session?.ready != true)) return ItemStack.EMPTY
        val item = slot.item
        val before = item.copy()
        if (!(menu as MenuSlotAccess).`latticeui$moveItemStackTo`(item, 9, 45, true)) return ItemStack.EMPTY
        if (item.isEmpty) slot.setByPlayer(ItemStack.EMPTY, before) else slot.setChanged()
        slot.onTake(player, item)
        return before
    }

    class ShulkerInventory : SimpleContainer(SLOT_COUNT) {
        internal var session: Session? = null
            private set
        internal var clientReady = false
        internal fun prepare(next: Session) {
            session = next
            clientReady = false
        }
        internal var authorized = false
        internal var lastRequestId = 0L
        private var loading = false

        internal fun load(next: Session?) {
            loading = true
            try {
                session = next
                for (i in 0 until SLOT_COUNT) super.setItem(i,
                    if (next == null || i >= next.contents.slots) ItemStack.EMPTY else next.contents.getStackInSlot(i))
            } finally {
                loading = false
            }
        }

        override fun setChanged() {
            if (!loading) session?.takeIf { it.ready }?.save(this)
            super.setChanged()
        }
    }

    internal class Session(val player: ServerPlayer, val source: Int, val stack: ItemStack, val token: Long,
                           var ready: Boolean = false) {
        var contents: ItemContainerContents = stack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
            private set

        fun save(inventory: ShulkerInventory) {
            if (!valid(this)) {
                closeMenu(player.inventoryMenu)
                return
            }
            val items = NonNullList.withSize(SLOT_COUNT, ItemStack.EMPTY)
            for (i in 0 until SLOT_COUNT) items[i] = inventory.getItem(i).copy()
            contents = ItemContainerContents.fromItems(items)
            stack.set(DataComponents.CONTAINER, contents)
            player.inventory.setItem(source, stack)
            player.inventoryMenu.broadcastChanges()
        }
    }
}

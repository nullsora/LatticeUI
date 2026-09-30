package com.nullsora.latticeui.server

import com.nullsora.latticeui.server.CarriedContainerPackets.State
import com.nullsora.latticeui.mixin.MenuSlotAccess
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.SimpleContainer
import net.minecraft.world.Container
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
import java.util.IdentityHashMap
import java.util.Collections

/** Server-authoritative access lives on each player's existing InventoryMenu, including its cursor. */
object CarriedContainerAccess {
    const val FIRST_SLOT = 46
    const val SLOT_COUNT = 27
    private val nextToken = AtomicLong()
    // Server-thread registrations only, removed at revocation (including pending/quit).
    private val enderSources = Collections.synchronizedMap(IdentityHashMap<ItemStack, Session>())

    @JvmStatic fun beforeSourceCountChange(stack: ItemStack, count: Int) {
        val session = enderSources[stack] ?: return
        if (count != stack.count) closeMenu(session.player.inventoryMenu)
    }

    @JvmStatic fun beginOperation(menu: InventoryMenu) { carriedInventory(menu).operationDepth++ }
    @JvmStatic fun endOperation(menu: InventoryMenu) {
        val bank = carriedInventory(menu)
        check(bank.operationDepth > 0)
        bank.operationDepth--
        if (bank.operationDepth == 0) bank.finishing?.let { finishClose(menu, it) }
    }

    private fun carriedInventory(menu: InventoryMenu) = (menu as CarriedContainerSlots).`latticeui$carriedInventory`()

    /** Only an authorized open (or its confirmed client State) may change this menu's shape.
     * Slots survive module close so the same menu retains stable indices on later opens. */
    @JvmStatic fun ensureSlots(menu: InventoryMenu): Boolean {
        if (menu.slots.size == FIRST_SLOT) {
            val bank = carriedInventory(menu)
            repeat(SLOT_COUNT) { index ->
                (menu as MenuSlotAccess).`latticeui$addSlot`(CarriedSlot(bank, index,
                    8 + index % 9 * 18, 18 + index / 9 * 18))
            }
        }
        return hasAttachedSlots(menu)
    }

    @JvmStatic fun hasAttachedSlots(menu: InventoryMenu): Boolean =
        menu.slots.size >= FIRST_SLOT + SLOT_COUNT && (0 until SLOT_COUNT).all { index ->
            val slot = menu.getSlot(FIRST_SLOT + index)
            slot is ShulkerBoxSlot && slot.container === carriedInventory(menu) && slot.containerSlot == index
        }

    private fun usableWithoutSession(menu: InventoryMenu, slot: Int): Boolean =
        !hasAttachedSlots(menu) || slot !in FIRST_SLOT until FIRST_SLOT + SLOT_COUNT

    @JvmStatic fun isShulker(item: ItemStack): Boolean =
        (item.item as? BlockItem)?.block is ShulkerBoxBlock

    /** Placed shulkers unpack CONTAINER_LOOT on first use. Never overwrite it with a partial CONTAINER. */
    @JvmStatic fun hasUnmaterializedLoot(item: ItemStack): Boolean = item.has(DataComponents.CONTAINER_LOOT)

    private fun legalSource(stack: ItemStack, kind: CarriedKind): Boolean =
        CarriedKind.of(stack) == kind && stack.count > 0 &&
            (kind == CarriedKind.ENDER || stack.count == 1 && !hasUnmaterializedLoot(stack))

    private fun mayInteract(player: ServerPlayer, menu: InventoryMenu): Boolean =
        !player.isSpectator && !player.gameMode.isCreative && player.isAlive && !player.hasDisconnected() &&
            player.containerMenu === menu && menu.stillValid(player)

    /** Vanilla may send a full menu snapshot on an unrelated click or a state-id mismatch.
     * An already-expanded menu must still expose at most its 46 original slots until Ready. */
    private class PendingAwareSynchronizer(
        private val delegate: ContainerSynchronizer,
        private val bank: CarriedContainerInventory,
    ) : ContainerSynchronizer {
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            if (bank.clientReady) {
                delegate.sendInitialData(menu, items, carried, data)
            } else {
                val native = NonNullList.create<ItemStack>()
                for (index in 0 until minOf(FIRST_SLOT, items.size)) native.add(items[index])
                delegate.sendInitialData(menu, native, carried, data)
            }
        }

        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) {
            if (bank.clientReady || slot < FIRST_SLOT) delegate.sendSlotChange(menu, slot, item)
        }

        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) =
            delegate.sendCarriedChange(menu, item)

        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) =
            delegate.sendDataChange(menu, id, value)
    }

    private fun ensureSyncBarrier(menu: InventoryMenu, bank: CarriedContainerInventory) {
        val access = menu as MenuSlotAccess
        val synchronizer = access.`latticeui$getSynchronizer`() ?: return
        if (synchronizer !is PendingAwareSynchronizer)
            access.`latticeui$setSynchronizer`(PendingAwareSynchronizer(synchronizer, bank))
    }

    /** Only direct inventory indices 0..35; zero is denial, never a client-owned item snapshot. */
    @JvmStatic fun open(player: ServerPlayer, sourceInventoryIndex: Int): Long {
        val menu = player.inventoryMenu
        val bank = carriedInventory(menu)
        if (!mayInteract(player, menu) ||
            sourceInventoryIndex !in 0..35 || bank.session != null || bank.finishing != null) return 0
        val sourceStack = player.inventory.getItem(sourceInventoryIndex)
        val kind = CarriedKind.of(sourceStack) ?: return 0
        if (!kind.enabled() || !legalSource(sourceStack, kind)) return 0
        if (!ensureSlots(menu)) return 0
        val session = Session(player, sourceInventoryIndex, sourceStack, nextToken.incrementAndGet(), kind, ready = true)
        bank.bindSession(session)
        if (kind == CarriedKind.ENDER) enderSources[sourceStack] = session
        bank.clientReady = true // Direct GameTest entry; network Open uses prepareOpen + Ready instead.
        return session.token
    }

    /** Network Open only reserves the source and token. Do not append slots or read its contents. */
    fun prepareOpen(player: ServerPlayer, sourceInventoryIndex: Int): Long {
        val menu = player.inventoryMenu
        val bank = carriedInventory(menu)
        if (!mayInteract(player, menu) ||
            sourceInventoryIndex !in 0..35 || bank.session != null || bank.finishing != null ||
            menu.slots.size != FIRST_SLOT && !hasAttachedSlots(menu)) return 0
        val sourceStack = player.inventory.getItem(sourceInventoryIndex)
        val kind = CarriedKind.of(sourceStack) ?: return 0
        if (!kind.enabled() || !legalSource(sourceStack, kind)) return 0
        ensureSyncBarrier(menu, bank)
        val session = Session(player, sourceInventoryIndex, sourceStack, nextToken.incrementAndGet(), kind)
        bank.prepareSession(session)
        if (kind == CarriedKind.ENDER) enderSources[sourceStack] = session
        return session.token
    }

    /** A Ready is useful only for this player's current pending source and token. */
    fun ready(player: ServerPlayer, token: Long): Boolean {
        val menu = player.inventoryMenu
        val bank = carriedInventory(menu)
        val session = bank.session ?: return false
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
        bank.bindSession(session)
        bank.clientReady = true
        return true
    }

    @JvmStatic fun token(player: ServerPlayer): Long {
        val session = carriedInventory(player.inventoryMenu).session ?: return 0
        if (!valid(session)) {
            closeMenu(player.inventoryMenu)
            return 0
        }
        return session.token
    }

    @JvmStatic fun sourceInventoryIndex(player: ServerPlayer): Int =
        if (token(player) == 0L) -1 else carriedInventory(player.inventoryMenu).session!!.sourceInventoryIndex

    fun kind(player: ServerPlayer): CarriedKind? =
        if (token(player) == 0L) null else carriedInventory(player.inventoryMenu).session?.kind

    /** Client slots are a synchronized mirror, never the client's ender inventory. */
    fun setClientKind(menu: InventoryMenu, kind: CarriedKind) { carriedInventory(menu).clientKind = kind }

    @JvmStatic fun close(player: ServerPlayer, token: Long) {
        if (token != 0L && token == token(player)) closeMenu(player.inventoryMenu)
    }

    @JvmStatic fun closeMenu(menu: InventoryMenu) = closeMenu(menu, 5)

    private fun closeMenu(menu: InventoryMenu, status: Int) {
        val bank = carriedInventory(menu)
        val session = bank.session ?: return
        enderSources.remove(session.sourceStack)
        session.closeStatus = status
        bank.revoke(session)
        // Revoke authority now, but an already-authorized native click must finish against
        // the same backing. Do not reset a quick-craft set while vanilla is iterating it.
        if (bank.operationDepth == 0) finishClose(menu, session)
    }

    private fun finishClose(menu: InventoryMenu, session: Session) {
        val bank = carriedInventory(menu)
        bank.bindSession(null)
        // If invalidation interrupts a native drag, reset its private quick-craft phase
        // without touching the cursor or a slot. Otherwise the first later vanilla click
        // merely resets the server drag while the client predicts a real inventory action.
        (menu as MenuSlotAccess).`latticeui$resetQuickCraft`()
        if (session.resyncOnClose) menu.broadcastFullState() else menu.broadcastChanges()
        if (!session.player.hasDisconnected() && session.player.connection.hasChannel(State.TYPE))
            session.player.connection.send(State(0, 0, -1, session.closeStatus, session.kind))
    }

    @JvmStatic fun check(player: ServerPlayer) {
        val session = carriedInventory(player.inventoryMenu).session ?: return
        if (!valid(session)) closeMenu(player.inventoryMenu)
    }

    @JvmStatic fun beforeInventoryWrite(player: ServerPlayer, sourceInventoryIndex: Int, replacement: ItemStack) {
        val session = carriedInventory(player.inventoryMenu).session
        if (session != null && session.sourceInventoryIndex == sourceInventoryIndex && session.sourceStack !== replacement) closeMenu(player.inventoryMenu)
    }

    @JvmStatic fun beforeInventoryRemoval(player: ServerPlayer, sourceInventoryIndex: Int) {
        val session = carriedInventory(player.inventoryMenu).session
        if (session != null && (sourceInventoryIndex == -1 || session.sourceInventoryIndex == sourceInventoryIndex)) closeMenu(player.inventoryMenu)
    }

    @JvmStatic fun beforeInventoryReferenceRemoval(player: ServerPlayer, stack: ItemStack) {
        val session = carriedInventory(player.inventoryMenu).session
        if (session != null && session.sourceStack === stack) closeMenu(player.inventoryMenu)
    }

    private fun valid(session: Session): Boolean =
        session.kind.enabled() && session.player.inventoryMenu === session.player.containerMenu &&
            mayInteract(session.player, session.player.inventoryMenu) &&
            session.player.inventory.getItem(session.sourceInventoryIndex) === session.sourceStack &&
            session.sourceStack.count == session.sourceCount && legalSource(session.sourceStack, session.kind) &&
            (session.kind == CarriedKind.ENDER ||
                session.sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) == session.shulkerContents)

    /** At the vanilla click boundary; source movement closes before pickup/shift/swap/throw executes. */
    @JvmStatic fun beforeClick(player: ServerPlayer, slot: Int, button: Int, type: ClickType): Boolean {
        val menu = player.inventoryMenu
        val bank = carriedInventory(menu)
        val session = bank.session ?: return usableWithoutSession(menu, slot)
        if (!valid(session)) {
            closeMenu(menu)
            return usableWithoutSession(menu, slot)
        }
        val sourceMenuSlot = if (session.sourceInventoryIndex < 9) session.sourceInventoryIndex + 36 else session.sourceInventoryIndex
        if (slot == sourceMenuSlot || type == ClickType.SWAP && button == session.sourceInventoryIndex) {
            val cancelDrag = session.kind == CarriedKind.ENDER && type == ClickType.QUICK_CRAFT
            val sourceSwapIntoEnder = session.kind == CarriedKind.ENDER && session.ready && bank.authorized &&
                bank.operationDepth > 0 && type == ClickType.SWAP && button == session.sourceInventoryIndex &&
                slot in FIRST_SLOT until FIRST_SLOT + SLOT_COUNT
            // Only this already-token-validated exchange may use the backing after revocation.
            // A full final snapshot also clears a client-predicted item in a formerly empty cell.
            session.resyncOnClose = sourceSwapIntoEnder
            closeMenu(menu, if (cancelDrag) 7 else 5)
            if (cancelDrag) return false
            return sourceSwapIntoEnder || usableWithoutSession(menu, slot)
        }
        // During access no unversioned vanilla packet can touch ANY slot: double-collect and drag
        // can scan slots beyond the clicked one. The tokened payload must route the entire sequence.
        return bank.authorized
    }

    @JvmStatic fun click(player: ServerPlayer, token: Long, slot: Int, button: Int, type: ClickType?): Boolean {
        if (token == 0L || token != token(player) || carriedInventory(player.inventoryMenu).session?.ready != true ||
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
        val bank = carriedInventory(menu)
        bank.authorized = true
        // The HEAD source guard runs before the doClick wrapper. Keep its revocation
        // inside the same stable operation, but only after all token/Ready checks passed.
        beginOperation(menu)
        try {
            menu.clicked(slot, button, type, player)
        } finally {
            bank.authorized = false
            endOperation(menu)
        }
        menu.broadcastChanges()
        return true
    }

    /** InventoryMenu's normal shift rules auto-equip and do not cover appended slots. Container -> inventory only. */
    @JvmStatic fun quickMoveFromContainer(menu: InventoryMenu, player: Player, index: Int): ItemStack {
        val slot = menu.getSlot(index)
        if (!slot.hasItem() || player is ServerPlayer &&
            (menu !== player.inventoryMenu ||
                !(carriedInventory(menu).authorized && carriedInventory(menu).operationDepth > 0 && carriedInventory(menu).finishing?.ready == true) &&
                (token(player) == 0L || carriedInventory(menu).session?.ready != true))) return ItemStack.EMPTY
        val item = slot.item
        val before = item.copy()
        if (!(menu as MenuSlotAccess).`latticeui$moveItemStackTo`(item, 9, 45, true)) return ItemStack.EMPTY
        if (item.isEmpty) slot.setByPlayer(ItemStack.EMPTY, before) else slot.setChanged()
        slot.onTake(player, item)
        return before
    }

    private class CarriedSlot(private val bank: CarriedContainerInventory, index: Int, x: Int, y: Int) :
        ShulkerBoxSlot(bank, index, x, y) {
        override fun mayPlace(stack: ItemStack): Boolean =
            if (bank.kind == CarriedKind.ENDER) true else super.mayPlace(stack)
    }

    /** One stable slot bank. Ender reads and mutations delegate directly; detach never clears it. */
    class CarriedContainerInventory : SimpleContainer(SLOT_COUNT) {
        internal var session: Session? = null
            private set
        internal var clientReady = false
        internal var clientKind = CarriedKind.SHULKER
        internal val kind get() = (session ?: finishing)?.kind ?: clientKind
        internal var operationDepth = 0
        internal var finishing: Session? = null
            private set
        private var backing: Container? = null
        internal fun prepareSession(next: Session) {
            session = next
            clientReady = false
        }
        internal var authorized = false
        internal var lastRequestId = 0L
        private var loading = false

        internal fun revoke(previous: Session) {
            session = null
            finishing = previous
        }

        internal fun bindSession(next: Session?) {
            loading = true
            try {
                session = next
                finishing = null
                backing = next?.takeIf { it.ready && it.kind == CarriedKind.ENDER }?.player?.enderChestInventory
                for (i in 0 until SLOT_COUNT) super.setItem(i,
                    if (next == null || next.kind == CarriedKind.ENDER || i >= next.shulkerContents.slots) ItemStack.EMPTY
                    else next.shulkerContents.getStackInSlot(i))
            } finally {
                loading = false
            }
        }

        override fun getItem(index: Int): ItemStack = backing?.getItem(index) ?: super.getItem(index)
        override fun removeItem(index: Int, amount: Int): ItemStack =
            backing?.removeItem(index, amount) ?: super.removeItem(index, amount)
        override fun removeItemNoUpdate(index: Int): ItemStack =
            backing?.removeItemNoUpdate(index) ?: super.removeItemNoUpdate(index)
        override fun setItem(index: Int, stack: ItemStack) {
            if (!loading && backing != null) backing!!.setItem(index, stack) else super.setItem(index, stack)
        }
        override fun isEmpty(): Boolean = backing?.isEmpty ?: super.isEmpty()
        override fun clearContent() {
            if (backing != null) backing!!.clearContent() else super.clearContent()
        }
        override fun setChanged() {
            if (!loading) {
                backing?.setChanged()
                session?.takeIf { it.ready && it.kind == CarriedKind.SHULKER }?.saveShulkerContents(this)
            }
            super.setChanged()
        }
    }

    internal class Session(val player: ServerPlayer, val sourceInventoryIndex: Int, val sourceStack: ItemStack, val token: Long,
                            val kind: CarriedKind,
                            var ready: Boolean = false) {
        val sourceCount = sourceStack.count
        var closeStatus = 5
        var resyncOnClose = false
        var shulkerContents: ItemContainerContents = if (kind == CarriedKind.SHULKER)
            sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) else ItemContainerContents.EMPTY
            private set

        fun saveShulkerContents(bank: CarriedContainerInventory) {
            if (!valid(this)) {
                closeMenu(player.inventoryMenu)
                return
            }
            val items = NonNullList.withSize(SLOT_COUNT, ItemStack.EMPTY)
            for (i in 0 until SLOT_COUNT) items[i] = bank.getItem(i).copy()
            shulkerContents = ItemContainerContents.fromItems(items)
            sourceStack.set(DataComponents.CONTAINER, shulkerContents)
            player.inventory.setItem(sourceInventoryIndex, sourceStack)
            player.inventoryMenu.broadcastChanges()
        }
    }
}

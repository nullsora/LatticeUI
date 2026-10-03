package com.nullsora.latticeui.server

import com.nullsora.latticeui.server.CarriedContainerPackets.State
import com.nullsora.latticeui.mixin.MenuSlotAccess
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.SimpleContainer
import net.minecraft.world.Container
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.ShulkerBoxSlot
import net.minecraft.world.inventory.Slot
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
    // Every direct main/hotbar source can own a bank; this is not a product parallel cap.
    const val SOURCE_SLOT_COUNT = Inventory.INVENTORY_SIZE
    const val TOTAL_SLOTS = FIRST_SLOT + SLOT_COUNT * SOURCE_SLOT_COUNT
    private val nextToken = AtomicLong()
    // Server-thread registrations only, removed at revocation (including pending/quit).
    private val enderSources = Collections.synchronizedMap(IdentityHashMap<ItemStack, BankSession>())
    private val restoreSources = Collections.synchronizedMap(IdentityHashMap<ItemStack, RestoreTicket>())

    @JvmStatic fun beforeSourceCountChange(stack: ItemStack, count: Int) {
        if (count == stack.count) return
        restoreSources[stack]?.let { removeTicket(controller(it.player.inventoryMenu), it.previousToken) }
        val session = enderSources[stack] ?: return
        revoke(session.player.inventoryMenu, session)
    }

    @JvmStatic fun beginOperation(menu: InventoryMenu) { controller(menu).operationDepth++ }
    @JvmStatic fun endOperation(menu: InventoryMenu) {
        val access = controller(menu)
        check(access.operationDepth > 0)
        access.operationDepth--
        if (access.operationDepth == 0) access.banks.mapNotNull { it.finishing }.forEach { finishClose(menu, it) }
    }

    internal fun controller(menu: InventoryMenu) = (menu as CarriedContainerSlots).`latticeui$carriedAccess`()

    /** Only an authorized open (or its confirmed client State) may change this menu's shape.
     * Slots survive module close so the same menu retains stable indices on later opens. */
    @JvmStatic fun ensureSlots(menu: InventoryMenu): Boolean {
        if (menu.slots.size == FIRST_SLOT) {
            controller(menu).banks.forEach { bank ->
                repeat(SLOT_COUNT) { index ->
                    (menu as MenuSlotAccess).`latticeui$addSlot`(CarriedSlot(bank, index,
                        8 + index % 9 * 18, 18 + index / 9 * 18))
                }
            }
        }
        return hasAttachedSlots(menu)
    }

    @JvmStatic fun hasAttachedSlots(menu: InventoryMenu): Boolean =
        menu.slots.size == TOTAL_SLOTS && (0 until SLOT_COUNT * SOURCE_SLOT_COUNT).all { index ->
            val slot = menu.getSlot(FIRST_SLOT + index)
            slot is CarriedSlot && slot.container === controller(menu).banks[index / SLOT_COUNT] && slot.containerSlot == index % SLOT_COUNT
        }

    private fun nativeSlot(slot: Int): Boolean = slot < FIRST_SLOT

    @JvmStatic fun isShulker(item: ItemStack): Boolean =
        (item.item as? BlockItem)?.block is ShulkerBoxBlock

    /** Placed shulkers unpack CONTAINER_LOOT on first use. Never overwrite it with a partial CONTAINER. */
    @JvmStatic fun hasUnmaterializedLoot(item: ItemStack): Boolean = item.has(DataComponents.CONTAINER_LOOT)

    private fun legalSource(stack: ItemStack, kind: CarriedKind): Boolean =
        CarriedKind.of(stack) == kind && stack.count > 0 &&
            (kind == CarriedKind.ENDER || stack.count == 1 && !hasUnmaterializedLoot(stack))

    private fun mayRetainSource(player: ServerPlayer): Boolean =
        !player.isSpectator && !player.gameMode.isCreative && player.isAlive && !player.hasDisconnected()

    private fun mayInteract(player: ServerPlayer, menu: InventoryMenu): Boolean =
        mayRetainSource(player) && player.containerMenu === menu && menu.stillValid(player)

    /** Until the first Ready, vanilla snapshots expose only the 46 native slots.
     * Once the table is confirmed, each bank independently redacts non-Ready contents. */
    private class PendingAwareSynchronizer(
        private val delegate: ContainerSynchronizer,
        private val access: MenuAccessController,
    ) : ContainerSynchronizer {
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            val visible = NonNullList.create<ItemStack>()
            val count = if (access.tableConfirmed) items.size else minOf(FIRST_SLOT, items.size)
            for (index in 0 until count) visible.add(if (index < FIRST_SLOT || access.banks[(index - FIRST_SLOT) / SLOT_COUNT].session?.ready == true)
                items[index] else ItemStack.EMPTY)
            delegate.sendInitialData(menu, visible, carried, data)
        }

        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) {
            if (slot < FIRST_SLOT) delegate.sendSlotChange(menu, slot, item)
            else if (access.tableConfirmed && slot < TOTAL_SLOTS) delegate.sendSlotChange(menu, slot,
                if (access.banks[(slot - FIRST_SLOT) / SLOT_COUNT].session?.ready == true) item else ItemStack.EMPTY)
        }

        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) =
            delegate.sendCarriedChange(menu, item)

        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) =
            delegate.sendDataChange(menu, id, value)
    }

    private fun ensureSyncBarrier(menu: InventoryMenu, controller: MenuAccessController) {
        val access = menu as MenuSlotAccess
        val synchronizer = access.`latticeui$getSynchronizer`() ?: return
        if (synchronizer !is PendingAwareSynchronizer)
            access.`latticeui$setSynchronizer`(PendingAwareSynchronizer(synchronizer, controller))
    }

    /** Only direct inventory indices 0..35; zero is denial, never a client-owned item snapshot. */
    @JvmStatic fun open(player: ServerPlayer, sourceInventoryIndex: Int): Long {
        val token = prepareOpen(player, sourceInventoryIndex)
        return if (ready(player, token)) token else 0
    }

    /** Network Open only reserves the source and token. Do not append slots or read its contents. */
    fun prepareOpen(player: ServerPlayer, sourceInventoryIndex: Int): Long {
        val menu = player.inventoryMenu
        val access = controller(menu)
        check(player)
        if (!mayInteract(player, menu) ||
            sourceInventoryIndex !in 0 until SOURCE_SLOT_COUNT ||
            menu.slots.size != FIRST_SLOT && !hasAttachedSlots(menu)) return 0
        supersedeRestoreSource(player, sourceInventoryIndex)
        val sourceStack = player.inventory.getItem(sourceInventoryIndex)
        val kind = CarriedKind.of(sourceStack) ?: return 0
        if (!kind.enabled() || !legalSource(sourceStack, kind)) return 0
        if (access.banks.any { bank -> (bank.session ?: bank.finishing)?.let {
                it.sourceInventoryIndex == sourceInventoryIndex || it.sourceStack === sourceStack || kind == CarriedKind.ENDER && it.kind == kind
            } == true }) return 0
        val bank = access.banks.firstOrNull { it.session == null && it.finishing == null } ?: return 0
        ensureSyncBarrier(menu, access)
        val session = BankSession(player, bank.bankId, sourceInventoryIndex, sourceStack, nextToken.incrementAndGet(), kind)
        bank.session = session
        if (kind == CarriedKind.ENDER) enderSources[sourceStack] = session
        return session.token
    }

    /** A Ready is useful only for this player's current pending source and token. */
    fun ready(player: ServerPlayer, token: Long): Boolean = readySession(player, token, 0)

    private fun readySession(player: ServerPlayer, token: Long, batchRequestId: Long): Boolean {
        val menu = player.inventoryMenu
        val access = controller(menu)
        val bank = access.banks.firstOrNull { it.session?.token == token } ?: return false
        val session = bank.session ?: return false
        if (token == 0L || session.token != token || session.player !== player || session.ready ||
            session.batchRequestId != batchRequestId) return false
        if (!valid(session)) {
            revoke(menu, session)
            return false
        }
        if (!ensureSlots(menu)) {
            revoke(menu, session)
            return false
        }
        session.ready = true
        bank.bindSession(session)
        access.tableConfirmed = true
        return true
    }

    data class Access(val token: Long, val bankId: Int, val sourceInventoryIndex: Int, val kind: CarriedKind, val ready: Boolean) {
        val firstSlot: Int get() = FIRST_SLOT + bankId * SLOT_COUNT
    }

    @JvmStatic fun accesses(player: ServerPlayer): List<Access> {
        check(player)
        return controller(player.inventoryMenu).banks.mapNotNull { it.session?.let { session ->
            Access(session.token, session.bankId, session.sourceInventoryIndex, session.kind, session.ready)
        } }
    }

    /** Client slots are a synchronized mirror, never the client's ender inventory. */
    fun setClientBank(menu: InventoryMenu, bankId: Int, kind: CarriedKind?, token: Long = 0) {
        if (bankId !in 0 until SOURCE_SLOT_COUNT) return
        require(kind == null || token > 0) { "A client bank requires its accepted Open token" }
        val bank = controller(menu).banks[bankId]
        bank.clientKind = kind
        bank.clientToken = if (kind == null) 0 else token
        if (kind == null) bank.bindSession(null)
    }

    /** A single native PICKUP_ALL operation scans a virtual view, never a reordered slot table.
     * Retain authorized finishing banks: indirect source removal can revoke during this scan. */
    @JvmStatic fun pickupAllSlots(menu: InventoryMenu): List<Slot>? {
        val banks = controller(menu).banks.filter { it.usable }.sortedBy {
            (it.session ?: it.finishing)?.token ?: it.clientToken
        }
        if (banks.isEmpty() || !hasAttachedSlots(menu)) return null
        val seen = Collections.newSetFromMap(IdentityHashMap<Slot, Boolean>())
        return buildList {
            fun include(slot: Slot) { if (seen.add(slot)) add(slot) }
            for (index in 0 until FIRST_SLOT) include(menu.getSlot(index))
            for (bank in banks) for (local in 0 until SLOT_COUNT)
                include(menu.getSlot(FIRST_SLOT + bank.bankId * SLOT_COUNT + local))
        }
    }

    @JvmStatic @JvmOverloads fun close(player: ServerPlayer, token: Long, restore: Boolean = false) {
        val menu = player.inventoryMenu
        val access = controller(menu)
        if (!restore) removeTicket(access, token)
        val session = access.banks.firstOrNull { it.session?.token == token }?.session ?: return
        // Capture only an actually displayed, currently eligible source, never a pending Open.
        if (restore && session.ready && valid(session)) {
            val ticket = RestoreTicket(session)
            access.restoreTickets[token] = ticket
            restoreSources[ticket.sourceStack] = ticket
        }
        revoke(menu, session)
    }

    /** A ticket is consumed once even if revalidation fails; only its server-owned slot is used. */
    fun prepareRestore(player: ServerPlayer, previousToken: Long): Long {
        val ticket = removeTicket(controller(player.inventoryMenu), previousToken) ?: return 0
        if (!mayInteract(player, player.inventoryMenu) || !valid(ticket)) return 0
        return prepareOpen(player, ticket.sourceInventoryIndex)
    }

    /** Only one outstanding batch per menu; its bounded issued set survives individual revocations. */
    internal fun prepareRestoreBatch(player: ServerPlayer, previousTokens: List<Long>, requestId: Long): List<Long> {
        val access = controller(player.inventoryMenu)
        val tokens = previousTokens.map { previous ->
            prepareRestore(player, previous).also { token ->
                access.banks.firstOrNull { it.session?.token == token }?.session?.batchRequestId = requestId
            }
        }
        access.pendingRestoreBatch = PendingRestoreBatch(requestId, tokens.filter { it > 0 })
        return tokens
    }

    /** A matching Ready consumes the whole phase, including an empty/partial accepted subset.
     * Unknown IDs never touch unrelated or newer authority. No per-request history is retained. */
    internal fun readyBatch(player: ServerPlayer, requestId: Long, tokens: List<Long>): Boolean {
        val menu = player.inventoryMenu
        val access = controller(menu)
        val batch = access.pendingRestoreBatch?.takeIf { it.requestId == requestId } ?: return false
        access.pendingRestoreBatch = null
        val legal = tokens.size <= SOURCE_SLOT_COUNT && tokens.all { it > 0 && it in batch.tokens } &&
            tokens.toSet().size == tokens.size
        val selected = if (legal) tokens.toSet() else emptySet()
        batch.tokens.filter { it !in selected }.forEach { token ->
            access.banks.firstOrNull { it.session?.token == token }?.session?.let { revoke(menu, it) }
        }
        var accepted = false
        if (legal) tokens.forEach { if (readySession(player, it, requestId)) accepted = true }
        return accepted
    }

    internal fun cancelRestoreBatch(menu: InventoryMenu) {
        val access = controller(menu)
        val batch = access.pendingRestoreBatch ?: return
        access.pendingRestoreBatch = null
        batch.tokens.forEach { token ->
            access.banks.firstOrNull { it.session?.token == token }?.session?.let { revoke(menu, it) }
        }
    }

    private fun removeTicket(access: MenuAccessController, token: Long): RestoreTicket? {
        val ticket = access.restoreTickets.remove(token) ?: return null
        if (restoreSources[ticket.sourceStack] === ticket) restoreSources.remove(ticket.sourceStack)
        return ticket
    }

    private fun discardTickets(access: MenuAccessController, matches: (RestoreTicket) -> Boolean) {
        access.restoreTickets.filterValues(matches).keys.toList().forEach { removeTicket(access, it) }
    }

    /** Fresh explicit intent replaces history for this source; at most one ticket per direct slot. */
    internal fun supersedeRestoreSource(player: ServerPlayer, sourceInventoryIndex: Int) {
        if (sourceInventoryIndex !in 0 until SOURCE_SLOT_COUNT) return
        val stack = player.inventory.getItem(sourceInventoryIndex)
        discardTickets(controller(player.inventoryMenu)) {
            it.sourceInventoryIndex == sourceInventoryIndex || it.sourceStack === stack
        }
    }

    @JvmStatic fun closeMenu(menu: InventoryMenu) {
        cancelRestoreBatch(menu)
        controller(menu).banks.mapNotNull { it.session }.forEach { revoke(menu, it) }
    }

    /** Terminal player lifecycle, unlike ordinary native menu removal, also cancels all tickets. */
    @JvmStatic fun clearPlayer(player: ServerPlayer) {
        discardTickets(controller(player.inventoryMenu)) { true }
        closeMenu(player.inventoryMenu)
    }

    private fun revoke(menu: InventoryMenu, session: BankSession, status: Int = 5) {
        val access = controller(menu)
        val bank = access.banks[session.bankId]
        if (bank.session !== session) return
        enderSources.remove(session.sourceStack)
        session.closeStatus = status
        bank.session = null
        bank.finishing = session
        // Revoke authority now, but an already-authorized native click must finish against
        // the same backing. Do not reset a quick-craft set while vanilla is iterating it.
        if (access.operationDepth == 0) finishClose(menu, session)
    }

    private fun finishClose(menu: InventoryMenu, session: BankSession) {
        val bank = controller(menu).banks[session.bankId]
        bank.bindSession(null)
        // If invalidation interrupts a native drag, reset its private quick-craft phase
        // without touching the cursor or a slot. Otherwise the first later vanilla click
        // merely resets the server drag while the client predicts a real inventory action.
        (menu as MenuSlotAccess).`latticeui$resetQuickCraft`()
        if (session.resyncOnClose) menu.broadcastFullState() else menu.broadcastChanges()
        if (!session.player.hasDisconnected() && session.player.connection.hasChannel(State.TYPE))
            session.player.connection.send(State(0, session.token, session.sourceInventoryIndex, session.closeStatus, session.kind, session.bankId))
    }

    @JvmStatic fun check(player: ServerPlayer) {
        discardTickets(controller(player.inventoryMenu)) { !valid(it) }
        controller(player.inventoryMenu).banks.mapNotNull { it.session }.forEach {
            if (!valid(it)) revoke(player.inventoryMenu, it)
        }
    }

    @JvmStatic fun beforeInventoryWrite(player: ServerPlayer, sourceInventoryIndex: Int, replacement: ItemStack) {
        discardTickets(controller(player.inventoryMenu)) {
            it.sourceInventoryIndex == sourceInventoryIndex && it.sourceStack !== replacement
        }
        controller(player.inventoryMenu).banks.mapNotNull { it.session }.filter {
            it.sourceInventoryIndex == sourceInventoryIndex && it.sourceStack !== replacement
        }.forEach { revoke(player.inventoryMenu, it) }
    }

    @JvmStatic fun beforeInventoryRemoval(player: ServerPlayer, sourceInventoryIndex: Int) {
        discardTickets(controller(player.inventoryMenu)) {
            sourceInventoryIndex == -1 || it.sourceInventoryIndex == sourceInventoryIndex
        }
        controller(player.inventoryMenu).banks.mapNotNull { it.session }.filter {
            sourceInventoryIndex == -1 || it.sourceInventoryIndex == sourceInventoryIndex
        }.forEach { revoke(player.inventoryMenu, it) }
    }

    @JvmStatic fun beforeInventoryReferenceRemoval(player: ServerPlayer, stack: ItemStack) {
        discardTickets(controller(player.inventoryMenu)) { it.sourceStack === stack }
        controller(player.inventoryMenu).banks.mapNotNull { it.session }.filter { it.sourceStack === stack }
            .forEach { revoke(player.inventoryMenu, it) }
    }

    private fun valid(session: BankSession): Boolean =
        session.kind.enabled() && session.player.inventoryMenu === session.player.containerMenu &&
            mayInteract(session.player, session.player.inventoryMenu) &&
            session.player.inventory.getItem(session.sourceInventoryIndex) === session.sourceStack &&
            session.sourceStack.count == session.sourceCount && legalSource(session.sourceStack, session.kind) &&
            (session.kind == CarriedKind.ENDER ||
                 session.sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) == session.shulkerContents)

    private fun valid(ticket: RestoreTicket): Boolean =
        mayRetainSource(ticket.player) && ticket.kind.enabled() &&
            ticket.player.inventory.getItem(ticket.sourceInventoryIndex) === ticket.sourceStack &&
            ticket.sourceStack.count == ticket.sourceCount && legalSource(ticket.sourceStack, ticket.kind) &&
            (ticket.kind == CarriedKind.ENDER ||
                ticket.sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) == ticket.shulkerContents)

    /** At the vanilla click boundary; source movement closes before pickup/shift/swap/throw executes. */
    @JvmStatic fun beforeClick(player: ServerPlayer, slot: Int, button: Int, type: ClickType): Boolean {
        val menu = player.inventoryMenu
        val access = controller(menu)
        check(player)
        var cancel = false
        access.banks.mapNotNull { it.session }.forEach { session ->
            val sourceMenuSlot = if (session.sourceInventoryIndex < 9) session.sourceInventoryIndex + 36 else session.sourceInventoryIndex
            if (slot != sourceMenuSlot && !(type == ClickType.SWAP && button == session.sourceInventoryIndex)) return@forEach
            val cancelDrag = session.kind == CarriedKind.ENDER && type == ClickType.QUICK_CRAFT
            val target = access.banks.getOrNull((slot - FIRST_SLOT) / SLOT_COUNT)?.takeIf { slot >= FIRST_SLOT }
            val sourceSwapIntoEnder = session.ready && access.authorized && access.operationDepth > 0 &&
                type == ClickType.SWAP && button == session.sourceInventoryIndex && target?.kind == CarriedKind.ENDER && target.usable
            // Only this already-token-validated exchange may use the backing after revocation.
            // A full final snapshot also clears a client-predicted item in a formerly empty cell.
            session.resyncOnClose = sourceSwapIntoEnder
            revoke(menu, session, if (cancelDrag) 7 else 5)
            if (cancelDrag || !nativeSlot(slot) && !sourceSwapIntoEnder && target?.usable != true) cancel = true
        }
        // During access no unversioned vanilla packet can touch ANY slot: double-collect and drag
        // can scan slots beyond the clicked one. The tokened payload must route the entire sequence.
        if (cancel) return false
        return if (access.authorized) nativeSlot(slot) || access.banks.getOrNull((slot - FIRST_SLOT) / SLOT_COUNT)?.usable == true
        else access.banks.none { it.session != null } && nativeSlot(slot)
    }

    @JvmStatic fun click(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int, type: ClickType?): Boolean {
        val readyTokens = accesses(player).filter { it.ready }.map { it.token }.toSet()
        if (tokens.isEmpty() || tokens.size > SOURCE_SLOT_COUNT || tokens.any { it == 0L } || tokens.toSet().size != tokens.size || tokens.toSet() != readyTokens ||
            !mayInteract(player, player.inventoryMenu) ||
            type == null || type == ClickType.CLONE ||
            slot < -999 || slot >= TOTAL_SLOTS || slot < 0 && slot != -999 ||
            slot == -999 && type != ClickType.PICKUP && type != ClickType.QUICK_CRAFT ||
            type == ClickType.QUICK_CRAFT &&
                (AbstractContainerMenu.getQuickcraftHeader(button) > 2 ||
                    AbstractContainerMenu.getQuickcraftHeader(button) == 1 && slot < 0) ||
            type == ClickType.SWAP && button !in 0..8 && button != 40 ||
            type in listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.THROW, ClickType.PICKUP_ALL) && button !in 0..1
        ) return false
        val menu = player.inventoryMenu
        val access = controller(menu)
        if (slot >= FIRST_SLOT && access.banks[(slot - FIRST_SLOT) / SLOT_COUNT].session?.ready != true) return false
        access.authorized = true
        // The HEAD source guard runs before the doClick wrapper. Keep its revocation
        // inside the same stable operation, but only after all token/Ready checks passed.
        beginOperation(menu)
        try {
            menu.clicked(slot, button, type, player)
        } finally {
            access.authorized = false
            endOperation(menu)
        }
        menu.broadcastChanges()
        return true
    }

    /** InventoryMenu's normal shift rules auto-equip and do not cover appended slots. Container -> inventory only. */
    @JvmStatic fun quickMoveFromContainer(menu: InventoryMenu, player: Player, index: Int): ItemStack {
        val slot = menu.getSlot(index)
        if (!slot.hasItem() || !slot.mayPickup(player) || player is ServerPlayer &&
            (menu !== player.inventoryMenu || !controller(menu).authorized)) return ItemStack.EMPTY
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
            bank.usable && (if (bank.kind == CarriedKind.ENDER) true else super.mayPlace(stack))
        override fun mayPickup(player: Player): Boolean = bank.usable && super.mayPickup(player)
    }

    class MenuAccessController {
        internal val banks = List(SOURCE_SLOT_COUNT) { CarriedContainerInventory(this, it) }
        internal var tableConfirmed = false
        internal var operationDepth = 0
        internal var authorized = false
        internal var lastRequestId = 0L
        internal val restoreTickets = linkedMapOf<Long, RestoreTicket>()
        internal var pendingRestoreBatch: PendingRestoreBatch? = null
    }

    internal data class PendingRestoreBatch(val requestId: Long, val tokens: List<Long>)

    internal class RestoreTicket(session: BankSession) {
        val previousToken = session.token
        val player = session.player
        val sourceInventoryIndex = session.sourceInventoryIndex
        val sourceStack = session.sourceStack
        val sourceCount = session.sourceCount
        val kind = session.kind
        val shulkerContents = session.shulkerContents
    }

    /** One stable bank per independent source. Its menu owns authorization and operation lifetime. */
    class CarriedContainerInventory internal constructor(private val access: MenuAccessController, internal val bankId: Int) : SimpleContainer(SLOT_COUNT) {
        internal var session: BankSession? = null
        internal var clientKind: CarriedKind? = null
        internal var clientToken = 0L
        internal val kind get() = (session ?: finishing)?.kind ?: clientKind
        internal var finishing: BankSession? = null
        internal val usable get() = session?.ready == true || finishing?.ready == true && access.authorized && access.operationDepth > 0 || clientKind != null
        private var backing: Container? = null
        private var loading = false

        internal fun bindSession(next: BankSession?) {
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

    internal class BankSession(val player: ServerPlayer, val bankId: Int, val sourceInventoryIndex: Int, val sourceStack: ItemStack, val token: Long,
                               val kind: CarriedKind,
                               var ready: Boolean = false) {
        val sourceCount = sourceStack.count
        var closeStatus = 5
        var resyncOnClose = false
        var batchRequestId = 0L
        var shulkerContents: ItemContainerContents = if (kind == CarriedKind.SHULKER)
            sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) else ItemContainerContents.EMPTY
            private set

        fun saveShulkerContents(bank: CarriedContainerInventory) {
            if (!valid(this)) {
                revoke(player.inventoryMenu, this)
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

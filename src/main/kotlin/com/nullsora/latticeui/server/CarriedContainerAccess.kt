package com.nullsora.latticeui.server

import com.nullsora.latticeui.server.CarriedContainerPackets.State
import com.nullsora.latticeui.mixin.MenuSlotAccess
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.SimpleContainer
import net.minecraft.world.Container
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.FurnaceMenu
import net.minecraft.world.inventory.FurnaceFuelSlot
import net.minecraft.world.inventory.FurnaceResultSlot
import net.minecraft.world.inventory.ShulkerBoxSlot
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.level.block.ShulkerBoxBlock
import java.util.concurrent.atomic.AtomicLong
import java.util.IdentityHashMap
import java.util.Collections
import java.lang.ref.WeakReference

/** Access is bound to the exact native host menu; vanilla owns that menu's only cursor. */
object CarriedContainerAccess {
    const val RESTORE_DATA_KEY = "latticeui:restore"
    private const val MAX_SAVED_SOURCE_BYTES = 1024 * 1024
    private const val MAX_SAVED_RECORD_BYTES = 8 * 1024 * 1024
    const val FIRST_SLOT = 46
    const val SLOT_COUNT = 27
    // Every direct main/hotbar source can own a bank; this is not a product parallel cap.
    const val SOURCE_SLOT_COUNT = Inventory.INVENTORY_SIZE
    const val TOTAL_SLOTS = FIRST_SLOT + SLOT_COUNT * SOURCE_SLOT_COUNT
    private val nextToken = AtomicLong()
    // Server-thread registrations only, removed at revocation (including pending/quit).
    private val sessionSources = Collections.synchronizedMap(IdentityHashMap<ItemStack, BankSession>())
    private val restoreSources = Collections.synchronizedMap(IdentityHashMap<ItemStack, RestoreTicket>())

    @JvmStatic fun beforeSourceCountChange(stack: ItemStack, count: Int) {
        if (count == stack.count) return
        restoreSources[stack]?.let { removeTicket(controller(it.player.inventoryMenu), it.previousToken) }
        val session = sessionSources[stack] ?: return
        revoke(session.menu, session)
    }

    @JvmStatic fun beginOperation(menu: AbstractContainerMenu) { controller(menu).operationDepth++ }
    @JvmStatic fun endOperation(menu: AbstractContainerMenu) {
        val access = controller(menu)
        check(access.operationDepth > 0)
        access.operationDepth--
        if (access.operationDepth == 0) access.banks.mapNotNull { it.finishing }.forEach { finishClose(menu, it) }
    }

    internal fun controller(menu: AbstractContainerMenu) = (menu as CarriedContainerSlots).`latticeui$carriedAccess`()

    @JvmStatic fun supportsMenu(menu: AbstractContainerMenu): Boolean =
        menu is InventoryMenu || menu.javaClass == ChestMenu::class.java && (menu as ChestMenu).rowCount in 1..6 ||
            menu.javaClass == FurnaceMenu::class.java

    /** Capability is not ownership: rejected/unopened host integrations keep vanilla clicks.
     * Confirmation stays sticky for this exact host, so malformed or closed banks cannot
     * fall back to unguarded native interaction. Client mirrors own their appended table too. */
    @JvmStatic fun ownsInteractions(menu: AbstractContainerMenu): Boolean {
        if (menu is InventoryMenu) return true
        if (!supportsMenu(menu)) return false
        val access = controller(menu)
        return access.tableConfirmed || access.banks.any {
            it.session != null || it.finishing != null || it.clientKind != null
        } || hasAttachedSlots(menu)
    }

    @JvmStatic fun nativeSlotCount(menu: AbstractContainerMenu): Int = when {
        menu is InventoryMenu -> FIRST_SLOT
        menu.javaClass == ChestMenu::class.java && (menu as ChestMenu).rowCount in 1..6 -> menu.rowCount * 9 + SOURCE_SLOT_COUNT
        menu.javaClass == FurnaceMenu::class.java -> 3 + SOURCE_SLOT_COUNT
        else -> -1
    }

    private fun liveSessions(player: ServerPlayer): List<BankSession> {
        val inventory = controller(player.inventoryMenu)
        return inventory.banks.mapNotNull { it.session } +
            (inventory.transientHost?.let { controller(it).banks.mapNotNull { bank -> bank.session } } ?: emptyList())
    }

    /** Constructor completion only: never adopt replacement Slots during a later Open. */
    @JvmStatic fun pinNativeSlots(menu: AbstractContainerMenu) {
        if (!supportsMenu(menu) || menu is InventoryMenu) return
        val access = controller(menu)
        if (access.nativeSlots == null && menu.slots.size == nativeSlotCount(menu))
            access.nativeSlots = menu.slots.toList()
    }

    /** Validate the pinned vanilla table, including inventory identity, without moving/replacing slots. */
    @JvmStatic fun hasNativeShape(menu: AbstractContainerMenu, inventory: Inventory): Boolean {
        if (!supportsMenu(menu)) return false
        val first = nativeSlotCount(menu)
        if (menu.slots.size != first && !hasAttachedSlots(menu)) return false
        if (menu is InventoryMenu) return true
        val original = controller(menu).nativeSlots ?: return false
        if (original.size != first || original.indices.any { menu.getSlot(it) !== original[it] }) return false
        if (menu is FurnaceMenu) {
            val backing = (menu as FurnaceContainerAccess).`latticeui$furnaceContainer`()
            return (0 until first).all { index ->
                val slot = menu.getSlot(index)
                val local = index - 3
                val expectedClass = when (index) { 1 -> FurnaceFuelSlot::class.java; 2 -> FurnaceResultSlot::class.java; else -> Slot::class.java }
                slot.javaClass == expectedClass && slot.index == index &&
                    if (index < 3) slot.container === backing && slot.containerSlot == index &&
                        slot.x == (if (index == 2) 116 else 56) && slot.y == when (index) { 0 -> 17; 1 -> 53; else -> 35 }
                    else slot.container === inventory && slot.containerSlot == (if (local < 27) local + 9 else local - 27) &&
                        slot.x == 8 + local % 9 * 18 && slot.y == (if (local < 27) 84 + local / 9 * 18 else 142)
            }
        }
        menu as ChestMenu
        val chestCount = menu.rowCount * 9
        val offset = (menu.rowCount - 4) * 18
        return (0 until first).all { index ->
            val slot = menu.getSlot(index)
            val local = index - chestCount
            val expectedInventoryIndex = if (local < 27) local + 9 else local - 27
            slot.javaClass == Slot::class.java && slot.index == index &&
                if (index < chestCount) slot.container === menu.container && slot.containerSlot == index &&
                    slot.x == 8 + index % 9 * 18 && slot.y == 18 + index / 9 * 18
                else slot.container === inventory && slot.containerSlot == expectedInventoryIndex &&
                    slot.x == 8 + local % 9 * 18 && slot.y == (if (local < 27) 103 + local / 9 * 18 else 161) + offset
        }
    }

    /** Only an authorized open (or its confirmed client State) may change this menu's shape.
     * Clients install the accepted token/kind with setClientBank before activating this table.
     * Slots survive module close so the same menu retains stable indices on later opens. */
    @JvmStatic fun ensureSlots(menu: AbstractContainerMenu): Boolean {
        if (!supportsMenu(menu)) return false
        if (menu !is InventoryMenu) {
            val inventory = menu.slots.getOrNull(nativeSlotCount(menu) - 1)?.container as? Inventory ?: return false
            if (!hasNativeShape(menu, inventory)) return false
            if (menu.slots.size == nativeSlotCount(menu) && controller(menu).banks.none {
                it.session?.let(::valid) == true || it.clientKind != null && it.clientToken > 0
            }) return false
        }
        if (menu.slots.size == nativeSlotCount(menu)) {
            controller(menu).banks.forEach { bank ->
                repeat(SLOT_COUNT) { index ->
                    (menu as MenuSlotAccess).`latticeui$addSlot`(CarriedSlot(bank, index,
                        8 + index % 9 * 18, 18 + index / 9 * 18))
                }
            }
        }
        return hasAttachedSlots(menu)
    }

    @JvmStatic fun hasAttachedSlots(menu: AbstractContainerMenu): Boolean =
        supportsMenu(menu) && menu.slots.size == nativeSlotCount(menu) + SLOT_COUNT * controller(menu).banks.size &&
            (0 until SLOT_COUNT * controller(menu).banks.size).all { index ->
            val slot = menu.getSlot(nativeSlotCount(menu) + index)
            slot is CarriedSlot && slot.container === controller(menu).banks[index / SLOT_COUNT] && slot.containerSlot == index % SLOT_COUNT
        }

    private fun nativeSlot(menu: AbstractContainerMenu, slot: Int): Boolean = slot < nativeSlotCount(menu)

    @JvmStatic fun isShulker(item: ItemStack): Boolean =
        (item.item as? BlockItem)?.block is ShulkerBoxBlock

    /** Placed shulkers unpack CONTAINER_LOOT on first use. Never overwrite it with a partial CONTAINER. */
    @JvmStatic fun hasUnmaterializedLoot(item: ItemStack): Boolean = item.has(DataComponents.CONTAINER_LOOT)

    private fun legalSource(stack: ItemStack, kind: CarriedKind): Boolean =
        CarriedKind.of(stack) == kind && stack.count > 0 &&
            (kind == CarriedKind.ENDER || stack.count == 1 && !hasUnmaterializedLoot(stack))

    private fun mayRetainSource(player: ServerPlayer): Boolean =
        !controller(player.inventoryMenu).retired && !player.isSpectator && !player.gameMode.isCreative &&
            player.isAlive && !player.isRemoved && !player.hasDisconnected()

    private fun mayInteract(player: ServerPlayer, menu: AbstractContainerMenu): Boolean =
        mayRetainSource(player) && supportsMenu(menu) && !controller(menu).retired &&
            player.containerMenu === menu && menu.stillValid(player) && hasNativeShape(menu, player.inventory)

    internal fun mayRestoreSaved(player: ServerPlayer): Boolean = mayInteract(player, player.inventoryMenu)

    /** Until the first Ready, vanilla snapshots expose only the host's native slots.
     * Once the table is confirmed, each bank independently redacts non-Ready contents. */
    private class PendingAwareSynchronizer(
        private val delegate: ContainerSynchronizer,
        private val access: MenuAccessController,
        private val firstSlot: Int,
    ) : ContainerSynchronizer {
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            val visible = NonNullList.create<ItemStack>()
            // A later unsupported host mutation must not expose an unconfirmed table or
            // index beyond this controller's banks when rejection sends a full snapshot.
            val count = minOf(items.size, firstSlot + if (access.tableConfirmed) SLOT_COUNT * access.banks.size else 0)
            for (index in 0 until count) visible.add(if (index < firstSlot || access.banks[(index - firstSlot) / SLOT_COUNT].session?.ready == true)
                items[index] else ItemStack.EMPTY)
            delegate.sendInitialData(menu, visible, carried, data)
        }

        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) {
            if (slot < firstSlot) delegate.sendSlotChange(menu, slot, item)
            else if (access.tableConfirmed && slot < firstSlot + SLOT_COUNT * access.banks.size) delegate.sendSlotChange(menu, slot,
                if (access.banks[(slot - firstSlot) / SLOT_COUNT].session?.ready == true) item else ItemStack.EMPTY)
        }

        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) =
            delegate.sendCarriedChange(menu, item)

        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) =
            delegate.sendDataChange(menu, id, value)
    }

    private fun ensureSyncBarrier(menu: AbstractContainerMenu, controller: MenuAccessController) {
        val access = menu as MenuSlotAccess
        val synchronizer = access.`latticeui$getSynchronizer`() ?: return
        if (synchronizer !is PendingAwareSynchronizer)
            access.`latticeui$setSynchronizer`(PendingAwareSynchronizer(synchronizer, controller, nativeSlotCount(menu)))
    }

    /** Only direct inventory indices 0..35; zero is denial, never a client-owned item snapshot. */
    @JvmStatic fun open(player: ServerPlayer, sourceInventoryIndex: Int): Long {
        val token = prepareOpen(player, sourceInventoryIndex)
        return if (ready(player, token)) token else 0
    }

    /** Network Open only reserves the source and token. Do not append slots or read its contents. */
    fun prepareOpen(player: ServerPlayer, sourceInventoryIndex: Int): Long {
        val menu = player.containerMenu
        check(player)
        if (!mayInteract(player, menu) || sourceInventoryIndex !in 0 until SOURCE_SLOT_COUNT) return 0
        val access = controller(menu)
        supersedeRestoreSource(player, sourceInventoryIndex)
        val sourceStack = player.inventory.getItem(sourceInventoryIndex)
        val kind = CarriedKind.of(sourceStack) ?: return 0
        if (!kind.enabled() || !legalSource(sourceStack, kind)) return 0
        if (access.banks.any { bank -> (bank.session ?: bank.finishing)?.let {
                it.sourceInventoryIndex == sourceInventoryIndex || it.sourceStack === sourceStack || kind == CarriedKind.ENDER && it.kind == kind
            } == true }) return 0
        val bank = access.banks.firstOrNull { it.session == null && it.finishing == null } ?: return 0
        ensureSyncBarrier(menu, access)
        val session = BankSession(player, menu, bank.bankId, sourceInventoryIndex, sourceStack, nextToken.incrementAndGet(), kind)
        if (menu !is InventoryMenu) controller(player.inventoryMenu).transientHost = menu
        bank.session = session
        sessionSources[sourceStack] = session
        return session.token
    }

    /** A Ready is useful only for this player's current pending source and token. */
    fun ready(player: ServerPlayer, token: Long): Boolean = readySession(player, token, 0)

    private fun readySession(player: ServerPlayer, token: Long, batchRequestId: Long): Boolean {
        val menu = player.containerMenu
        if (!supportsMenu(menu)) return false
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
        if (menu is InventoryMenu) {
            val ticket = RestoreTicket(session)
            access.restoreTickets[token] = ticket
            restoreSources[ticket.sourceStack] = ticket
            writePersistedRecord(player)
        }
        return true
    }

    data class Access(val token: Long, val bankId: Int, val sourceInventoryIndex: Int, val kind: CarriedKind, val ready: Boolean,
                      val menu: AbstractContainerMenu) {
        val containerId: Int get() = menu.containerId
        val firstSlot: Int get() = nativeSlotCount(menu) + bankId * SLOT_COUNT
    }

    @JvmStatic fun accesses(player: ServerPlayer): List<Access> {
        check(player)
        if (!supportsMenu(player.containerMenu)) return emptyList()
        return controller(player.containerMenu).banks.mapNotNull { it.session?.let { session ->
            Access(session.token, session.bankId, session.sourceInventoryIndex, session.kind, session.ready, session.menu)
        } }
    }

    /** Client slots are a synchronized mirror, never the client's ender inventory. */
    @JvmStatic @JvmOverloads fun setClientBank(menu: AbstractContainerMenu, bankId: Int, kind: CarriedKind?, token: Long = 0) {
        if (!supportsMenu(menu) || bankId !in controller(menu).banks.indices) return
        require(kind == null || token > 0) { "A client bank requires its accepted Open token" }
        val bank = controller(menu).banks[bankId]
        bank.clientKind = kind
        bank.clientToken = if (kind == null) 0 else token
        if (kind == null) bank.bindSession(null)
    }

    /** A single native PICKUP_ALL operation scans a virtual view, never a reordered slot table.
     * Retain authorized finishing banks: indirect source removal can revoke during this scan. */
    @JvmStatic fun pickupAllSlots(menu: AbstractContainerMenu): List<Slot>? {
        val banks = controller(menu).banks.filter { it.usable }.sortedBy {
            (it.session ?: it.finishing)?.token ?: it.clientToken
        }
        if (banks.isEmpty() || !hasAttachedSlots(menu)) return null
        val seen = Collections.newSetFromMap(IdentityHashMap<Slot, Boolean>())
        return buildList {
            fun include(slot: Slot) { if (seen.add(slot)) add(slot) }
            for (index in 0 until nativeSlotCount(menu)) include(menu.getSlot(index))
            for (bank in banks) for (local in 0 until SLOT_COUNT)
                include(menu.getSlot(nativeSlotCount(menu) + bank.bankId * SLOT_COUNT + local))
        }
    }

    @JvmStatic @JvmOverloads fun close(player: ServerPlayer, token: Long, restore: Boolean = false) {
        if (!restore) removeTicket(controller(player.inventoryMenu), token)
        val session = liveSessions(player).firstOrNull { it.token == token } ?: return
        val menu = session.menu
        val access = controller(menu)
        // Ready already recorded the displayed intent; Close cannot fabricate one from pending.
        val retain = menu is InventoryMenu && restore && session.ready && valid(session)
        if (retain) access.restoreTickets[token]?.eligible = true
        revoke(menu, session, retain = retain)
    }

    /** A ticket is consumed once even if revalidation fails; only its server-owned slot is used. */
    fun prepareRestore(player: ServerPlayer, previousToken: Long): Long {
        // Desktop restore is inventory-only. A delayed request on a transient host is
        // not a new source intent and must not consume an unrelated desktop preference.
        if (player.containerMenu !== player.inventoryMenu) return 0
        val ticket = removeTicket(controller(player.inventoryMenu), previousToken) ?: return 0
        if (!ticket.eligible || !mayInteract(player, player.inventoryMenu) || !valid(ticket)) return 0
        return prepareOpen(player, ticket.sourceInventoryIndex)
    }

    internal fun prepareSavedRestoreBatch(player: ServerPlayer, requestId: Long): List<CarriedContainerPackets.SavedRestoreResult> {
        val access = controller(player.inventoryMenu)
        val candidates = ((access.savedCatalog ?: emptyList()) + access.restoreTickets.values.filter { it.eligible }.sortedBy { it.order }
            .map { SavedSourceKey(it.sourceInventoryIndex, it.kind) }).distinctBy { it.slot }
        access.savedCatalog = null
        val results = candidates.map { key ->
            val ticket = access.restoreTickets.values.firstOrNull { it.eligible && it.sourceInventoryIndex == key.slot && it.kind == key.kind }
            val token = if (ticket == null) 0L else prepareRestore(player, ticket.previousToken)
            val session = access.banks.firstOrNull { it.session?.token == token }?.session
            session?.batchRequestId = requestId
            CarriedContainerPackets.SavedRestoreResult(key.slot, token, if (token > 0) 0 else 4,
                key.kind, session?.bankId ?: -1)
        }
        access.pendingRestoreBatch = PendingRestoreBatch(requestId, results.map { it.token }.filter { it > 0 })
        return results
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
        if (!access.loading && !access.retired) writePersistedRecord(ticket.player)
        return ticket
    }

    private fun discardTickets(access: MenuAccessController, matches: (RestoreTicket) -> Boolean) {
        access.restoreTickets.filterValues(matches).keys.toList().forEach { removeTicket(access, it) }
    }

    /** Only a fresh backpack intent replaces its history; transient overlays do not own that preference. */
    internal fun supersedeRestoreSource(player: ServerPlayer, sourceInventoryIndex: Int) {
        if (player.containerMenu !== player.inventoryMenu || sourceInventoryIndex !in 0 until SOURCE_SLOT_COUNT) return
        val stack = player.inventory.getItem(sourceInventoryIndex)
        val access = controller(player.inventoryMenu)
        val ender = CarriedKind.of(stack) == CarriedKind.ENDER
        access.savedCatalog = access.savedCatalog?.filter { it.slot != sourceInventoryIndex && !(ender && it.kind == CarriedKind.ENDER) }
        discardTickets(access) {
            it.eligible && (it.sourceInventoryIndex == sourceInventoryIndex || it.sourceStack === stack || ender && it.kind == CarriedKind.ENDER)
        }
    }

    @JvmStatic fun closeMenu(menu: InventoryMenu) {
        cancelRestoreBatch(menu)
        val access = controller(menu)
        access.banks.mapNotNull { it.session }.forEach {
            val retain = it.ready && valid(it)
            if (retain) access.restoreTickets[it.token]?.eligible = true
            revoke(menu, it, retain = retain)
        }
    }

    @JvmStatic fun closeNativeMenu(player: ServerPlayer) {
        // Player.remove marks the entity removed BEFORE InventoryMenu.removed (also alive End respawns).
        if (!player.isAlive || player.isRemoved || player.hasDisconnected()) clearPlayer(player)
        else closeMenu(player.inventoryMenu)
    }

    /** Transient host access never creates/restores desktop intent. Vanilla cleans its cursor next. */
    @JvmStatic fun closeHostMenu(player: ServerPlayer, menu: AbstractContainerMenu) {
        if (menu is InventoryMenu) { closeNativeMenu(player); return }
        if (!supportsMenu(menu)) return
        val access = controller(menu)
        access.retired = true
        access.banks.mapNotNull { it.session }.filter { it.player === player }.forEach { revoke(menu, it) }
        if (controller(player.inventoryMenu).transientHost === menu) controller(player.inventoryMenu).transientHost = null
    }

    /** Lifecycle handoff freezes preferences, not old authority or old object references. */
    @JvmStatic fun clearPlayer(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        if (!access.retired) persistIntents(player, handoff = true)
        access.retired = true
        bindFrozenSources(player)
        access.savedCatalog = null
        liveSessions(player).forEach { revoke(it.menu, it) }
        access.transientHost = null
        cancelRestoreBatch(player.inventoryMenu)
        discardTickets(access) { true }
    }

    private fun revoke(menu: AbstractContainerMenu, session: BankSession, status: Int = 5, retain: Boolean = false) {
        val access = controller(menu)
        val bank = access.banks[session.bankId]
        if (bank.session !== session) return
        if (!retain) removeTicket(access, session.token)
        sessionSources.remove(session.sourceStack)
        session.closeStatus = status
        bank.session = null
        bank.finishing = session
        // Revoke authority now, but an already-authorized native click must finish against
        // the same backing. Do not reset a quick-craft set while vanilla is iterating it.
        if (access.operationDepth == 0) finishClose(menu, session)
    }

    private fun finishClose(menu: AbstractContainerMenu, session: BankSession) {
        val bank = controller(menu).banks[session.bankId]
        bank.bindSession(null)
        // If invalidation interrupts a native drag, reset its private quick-craft phase
        // without touching the cursor or a slot. Otherwise the first later vanilla click
        // merely resets the server drag while the client predicts a real inventory action.
        (menu as MenuSlotAccess).`latticeui$resetQuickCraft`()
        if (session.resyncOnClose) menu.broadcastFullState() else menu.broadcastChanges()
        if (!session.player.hasDisconnected() && session.player.connection.hasChannel(State.TYPE))
            session.player.connection.send(State(0, session.token, session.sourceInventoryIndex, session.closeStatus, session.kind, session.bankId, menu.containerId))
    }

    @JvmStatic fun check(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        if (access.loading) return
        if (access.retired) {
            pruneFrozen(player)
            return
        }
        if (!player.isAlive || player.isRemoved || player.hasDisconnected()) {
            clearPlayer(player)
            pruneFrozen(player)
            return
        }
        discardTickets(controller(player.inventoryMenu)) { !valid(it) }
        liveSessions(player).forEach {
            if (!valid(it)) revoke(it.menu, it)
        }
    }

    @JvmStatic fun beforeInventoryWrite(player: ServerPlayer, sourceInventoryIndex: Int, replacement: ItemStack) {
        val access = controller(player.inventoryMenu)
        if (access.loading) return
        access.frozenSources[sourceInventoryIndex]?.takeIf { it.stack !== replacement }?.let { cancelFrozen(player, it) }
        discardTickets(controller(player.inventoryMenu)) {
            it.sourceInventoryIndex == sourceInventoryIndex && it.sourceStack !== replacement
        }
        liveSessions(player).filter {
            it.sourceInventoryIndex == sourceInventoryIndex && it.sourceStack !== replacement
        }.forEach { revoke(it.menu, it) }
    }

    @JvmStatic fun beforeInventoryRemoval(player: ServerPlayer, sourceInventoryIndex: Int) {
        val access = controller(player.inventoryMenu)
        if (access.loading) return
        if (access.retired) {
            // Native non-keep death drops clear the frozen record before a later pickup can revive it.
            access.frozenSources.values.filter { sourceInventoryIndex == -1 || it.slot == sourceInventoryIndex }
                .toList().forEach { cancelFrozen(player, it) }
        }
        discardTickets(controller(player.inventoryMenu)) {
            sourceInventoryIndex == -1 || it.sourceInventoryIndex == sourceInventoryIndex
        }
        liveSessions(player).filter {
            sourceInventoryIndex == -1 || it.sourceInventoryIndex == sourceInventoryIndex
        }.forEach { revoke(it.menu, it) }
    }

    @JvmStatic fun beforeInventoryReferenceRemoval(player: ServerPlayer, stack: ItemStack) {
        controller(player.inventoryMenu).frozenSources.values.filter { it.stack === stack }.toList()
            .forEach { cancelFrozen(player, it) }
        discardTickets(controller(player.inventoryMenu)) { it.sourceStack === stack }
        liveSessions(player).filter { it.sourceStack === stack }
            .forEach { revoke(it.menu, it) }
    }

    private fun valid(session: BankSession): Boolean =
        session.kind.enabled() && mayInteract(session.player, session.menu) &&
            session.sourceSlot.container === session.player.inventory &&
            session.sourceSlot.containerSlot == session.sourceInventoryIndex &&
            session.sourceSlot.item === session.sourceStack &&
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

    /** Runs before Entity copies NeoForgeData into the SAME native inventory archive. */
    @JvmStatic fun saveNative(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        if (access.loading) return
        if (access.retired) {
            pruneFrozen(player)
            return
        }
        persistIntents(player, handoff = false)
    }

    private fun persistIntents(player: ServerPlayer, handoff: Boolean) {
        val access = controller(player.inventoryMenu)
        if (handoff) discardTickets(access) { ticket ->
            !ticket.kind.enabled() || player.isSpectator || player.gameMode.isCreative ||
                player.inventory.getItem(ticket.sourceInventoryIndex) !== ticket.sourceStack ||
                !legalSource(ticket.sourceStack, ticket.kind) || ticket.sourceStack.count != ticket.sourceCount ||
                ticket.kind == CarriedKind.SHULKER && ticket.sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) != ticket.shulkerContents
        } else {
            check(player)
            // check can freeze a newly terminal owner. Never overwrite that handoff with an empty live table.
            if (access.retired) return
        }
        access.restoreTickets.values.forEach { it.expected = it.sourceStack.save(player.registryAccess()) }
        writePersistedRecord(player)
    }

    private fun writePersistedRecord(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        val entries = ListTag()
        val data = CompoundTag().apply {
            putInt("version", 1); putUUID("owner", player.uuid); put("sources", entries)
        }
        access.restoreTickets.values.sortedBy { it.order }.forEach { ticket ->
            if (ticket.expected.sizeInBytes() > MAX_SAVED_SOURCE_BYTES) return@forEach
            entries.add(CompoundTag().apply {
                putInt("slot", ticket.sourceInventoryIndex)
                putString("kind", ticket.kind.name)
                put("expected", ticket.expected.copy())
            })
            if (data.sizeInBytes() > MAX_SAVED_RECORD_BYTES) entries.removeAt(entries.size - 1)
        }
        player.persistentData.put(RESTORE_DATA_KEY, data)
    }

    private fun savedEntries(player: ServerPlayer): List<CompoundTag> {
        val data = player.persistentData.getCompound(RESTORE_DATA_KEY)
        if (data.getInt("version") != 1 || !data.hasUUID("owner") || data.getUUID("owner") != player.uuid ||
            data.get("sources") !is ListTag) return emptyList()
        val entries = data.getList("sources", Tag.TAG_COMPOUND.toInt())
        if (entries.size > SOURCE_SLOT_COUNT || data.sizeInBytes() > MAX_SAVED_RECORD_BYTES) return emptyList()
        val raw = (0 until entries.size).map { entries.getCompound(it) }
        // Even a corrupt expected value cannot hide a duplicate of an otherwise valid slot/kind.
        val slots = raw.filter { it.contains("slot", Tag.TAG_INT.toInt()) }.groupingBy { it.getInt("slot") }.eachCount()
        val enders = raw.count { it.getString("kind") == CarriedKind.ENDER.name }
        val shaped = raw.filter {
            it.contains("slot", Tag.TAG_INT.toInt()) && it.getInt("slot") in 0 until SOURCE_SLOT_COUNT &&
                it.get("expected") is CompoundTag && it.getCompound("expected").sizeInBytes() <= MAX_SAVED_SOURCE_BYTES &&
                CarriedKind.entries.any { kind -> kind.name == it.getString("kind") }
        }
        return shaped.filter { slots[it.getInt("slot")] == 1 && (it.getString("kind") != CarriedKind.ENDER.name || enders == 1) }
    }

    private fun equivalent(player: ServerPlayer, entry: CompoundTag): Boolean {
        val stack = player.inventory.getItem(entry.getInt("slot"))
        val kind = CarriedKind.valueOf(entry.getString("kind"))
        return !player.isSpectator && !player.gameMode.isCreative && kind.enabled() && legalSource(stack, kind) &&
            stack.save(player.registryAccess()) == entry.get("expected")
    }

    private fun pruneFrozen(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        val entries = ListTag()
        savedEntries(player).filter { entry ->
            equivalent(player, entry) && access.frozenSources[entry.getInt("slot")]?.let {
                player.inventory.getItem(it.slot) === it.stack
            } != false
        }.forEach { entries.add(it.copy()) }
        player.persistentData.getCompound(RESTORE_DATA_KEY).put("sources", entries)
        val retained = (0 until entries.size).map { entries.getCompound(it).getInt("slot") }.toSet()
        access.frozenSources.values.filter { it.slot !in retained }.toList().forEach { releaseFrozen(access, it) }
    }

    /** No global retired-player registrations: the owner's menu holds at most 36 guards.
     * The stack's ephemeral callback references its owner weakly and is not copied/saved. */
    class FrozenSourceGuard internal constructor(player: ServerPlayer, internal val slot: Int, internal val stack: ItemStack) {
        private val owner = WeakReference(player)
        fun beforeCount(count: Int) {
            if (count != stack.count) owner.get()?.let { cancelFrozen(it, this) }
        }
    }

    private fun bindFrozenSources(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        savedEntries(player).forEach { entry ->
            val slot = entry.getInt("slot")
            if (slot !in access.frozenSources && equivalent(player, entry)) {
                val stack = player.inventory.getItem(slot)
                val guard = FrozenSourceGuard(player, slot, stack)
                access.frozenSources[slot] = guard
                (stack as FrozenSourceCarrier).`latticeui$setFrozenSource`(guard)
            }
        }
    }

    private fun releaseFrozen(access: MenuAccessController, guard: FrozenSourceGuard) {
        access.frozenSources.remove(guard.slot)
        val carrier = guard.stack as FrozenSourceCarrier
        if (carrier.`latticeui$getFrozenSource`() === guard) carrier.`latticeui$setFrozenSource`(null)
    }

    private fun cancelFrozen(player: ServerPlayer, guard: FrozenSourceGuard) {
        val access = controller(player.inventoryMenu)
        if (access.frozenSources[guard.slot] !== guard) return
        releaseFrozen(access, guard)
        val entries = player.persistentData.getCompound(RESTORE_DATA_KEY).getList("sources", Tag.TAG_COMPOUND.toInt())
        for (index in entries.size - 1 downTo 0) if (entries.getCompound(index).getInt("slot") == guard.slot) entries.removeAt(index)
    }

    /** Controlled Entity.load only; ordinary Inventory.load still cancels sources. */
    @JvmStatic fun beginNativeLoad(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        access.loading = true
        access.retired = true
        access.frozenSources.values.toList().forEach { releaseFrozen(access, it) }
        access.savedCatalog = null
        // Entity.load leaves existing NeoForgeData untouched when absent from the archive.
        // Clear only OUR old key before the incoming data is installed; Inventory.load is later.
        player.persistentData.remove(RESTORE_DATA_KEY)
        cancelRestoreBatch(player.inventoryMenu)
        liveSessions(player).forEach { revoke(it.menu, it) }
        access.transientHost = null
        discardTickets(access) { true }
    }

    @JvmStatic fun finishNativeLoad(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        access.loading = false
        access.retired = !player.isAlive || player.isRemoved || player.hasDisconnected()
        if (access.retired) {
            // Dead native login keeps preferences for an actual Clone, never live tickets.
            access.savedCatalog = null
            pruneFrozen(player)
            bindFrozenSources(player)
            return
        }
        val saved = savedEntries(player)
        access.savedCatalog = saved.map { SavedSourceKey(it.getInt("slot"), CarriedKind.valueOf(it.getString("kind"))) }
        saved.filter { player.isAlive && equivalent(player, it) }.forEach { entry ->
            val slot = entry.getInt("slot")
            val ticket = RestoreTicket(player, slot, player.inventory.getItem(slot), -nextToken.incrementAndGet(),
                CarriedKind.valueOf(entry.getString("kind")), entry.getCompound("expected").copy(), true)
            access.restoreTickets[ticket.previousToken] = ticket
            restoreSources[ticket.sourceStack] = ticket
        }
        saveNative(player)
    }

    /** Clone event follows the actual native inventory handoff (including mods' earlier event copies). */
    fun clonePlayer(old: ServerPlayer, next: ServerPlayer) {
        clearPlayer(old)
        val catalog = savedEntries(old).map { SavedSourceKey(it.getInt("slot"), CarriedKind.valueOf(it.getString("kind"))) }
        pruneFrozen(old)
        next.persistentData.put(RESTORE_DATA_KEY, old.persistentData.getCompound(RESTORE_DATA_KEY).copy())
        finishNativeLoad(next)
        if (!controller(next.inventoryMenu).retired) controller(next.inventoryMenu).savedCatalog = catalog
        val access = controller(old.inventoryMenu)
        access.frozenSources.values.toList().forEach { releaseFrozen(access, it) }
        old.persistentData.remove(RESTORE_DATA_KEY)
    }

    /** At the vanilla click boundary; source movement closes before pickup/shift/swap/throw executes. */
    @JvmStatic fun beforeClick(player: ServerPlayer, menu: AbstractContainerMenu, slot: Int, button: Int, type: ClickType): Boolean {
        if (!ownsInteractions(menu)) return true
        val access = controller(menu)
        check(player)
        if (player.containerMenu !== menu || access.retired || menu !is InventoryMenu && !hasNativeShape(menu, player.inventory)) return false
        // Reject before source revocation: an unversioned source-target implicit scan must
        // not remove the last session and then pass as an ordinary native packet.
        if (menu !is InventoryMenu && !access.authorized && access.banks.any { it.session != null }) return false
        val first = nativeSlotCount(menu)
        var cancel = false
        access.banks.mapNotNull { it.session }.forEach { session ->
            val sourceMenuSlot = session.sourceSlot.index
            if (slot != sourceMenuSlot && !(type == ClickType.SWAP && button == session.sourceInventoryIndex)) return@forEach
            val cancelDrag = session.kind == CarriedKind.ENDER && type == ClickType.QUICK_CRAFT
            val target = access.banks.getOrNull((slot - first) / SLOT_COUNT)?.takeIf { slot >= first }
            val sourceSwapIntoEnder = session.ready && access.authorized && access.operationDepth > 0 &&
                type == ClickType.SWAP && button == session.sourceInventoryIndex && target?.kind == CarriedKind.ENDER && target.usable
            // Only this already-token-validated exchange may use the backing after revocation.
            // A full final snapshot also clears a client-predicted item in a formerly empty cell.
            session.resyncOnClose = sourceSwapIntoEnder
            revoke(menu, session, if (cancelDrag) 7 else 5)
            if (cancelDrag || !nativeSlot(menu, slot) && !sourceSwapIntoEnder && target?.usable != true) cancel = true
        }
        // During access no unversioned vanilla packet can touch ANY slot: double-collect and drag
        // can scan slots beyond the clicked one. The tokened payload must route the entire sequence.
        if (cancel) return false
        return if (access.authorized) nativeSlot(menu, slot) || access.banks.getOrNull((slot - first) / SLOT_COUNT)?.usable == true
        else access.banks.none { it.session != null } && nativeSlot(menu, slot)
    }

    @JvmStatic @JvmOverloads fun click(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int, type: ClickType?, containerId: Int = 0): Boolean {
        val readyTokens = accesses(player).filter { it.ready }.map { it.token }.toSet()
        val menu = player.containerMenu
        if (!supportsMenu(menu) || menu.containerId != containerId) return false
        val first = nativeSlotCount(menu)
        if (tokens.isEmpty() || tokens.size > SOURCE_SLOT_COUNT || tokens.any { it == 0L } || tokens.toSet().size != tokens.size || tokens.toSet() != readyTokens ||
            !mayInteract(player, menu) ||
            type == null || type == ClickType.CLONE ||
            slot < -999 || slot >= first + controller(menu).banks.size * SLOT_COUNT || slot < 0 && slot != -999 ||
            slot == -999 && type != ClickType.PICKUP && type != ClickType.QUICK_CRAFT ||
            type == ClickType.QUICK_CRAFT &&
                (AbstractContainerMenu.getQuickcraftHeader(button) > 2 ||
                    AbstractContainerMenu.getQuickcraftHeader(button) == 1 && slot < 0) ||
            type == ClickType.SWAP && button !in 0..8 && button != 40 ||
            type in listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.THROW, ClickType.PICKUP_ALL) && button !in 0..1
        ) return false
        val access = controller(menu)
        if (slot >= first && access.banks[(slot - first) / SLOT_COUNT].session?.ready != true) return false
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
    @JvmStatic fun quickMoveFromContainer(menu: AbstractContainerMenu, player: Player, index: Int): ItemStack {
        val slot = menu.getSlot(index)
        if (!slot.hasItem() || !slot.mayPickup(player) || player is ServerPlayer &&
            (menu !== player.containerMenu || !controller(menu).authorized)) return ItemStack.EMPTY
        val item = slot.item
        val before = item.copy()
        val start = if (menu is InventoryMenu) 9 else nativeSlotCount(menu) - SOURCE_SLOT_COUNT
        val end = if (menu is InventoryMenu) 45 else nativeSlotCount(menu)
        if (!(menu as MenuSlotAccess).`latticeui$moveItemStackTo`(item, start, end, true)) return ItemStack.EMPTY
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

    class MenuAccessController @JvmOverloads constructor(bankCount: Int = SOURCE_SLOT_COUNT) {
        internal val banks = List(bankCount) { CarriedContainerInventory(this, it) }
        internal var nativeSlots: List<Slot>? = null
        internal var transientHost: AbstractContainerMenu? = null
        internal var tableConfirmed = false
        internal var operationDepth = 0
        internal var authorized = false
        internal var lastRequestId = 0L
        internal val restoreTickets = linkedMapOf<Long, RestoreTicket>()
        internal var pendingRestoreBatch: PendingRestoreBatch? = null
        internal var retired = false
        internal var loading = false
        internal var savedCatalog: List<SavedSourceKey>? = null
        internal val frozenSources = linkedMapOf<Int, FrozenSourceGuard>()
    }

    internal data class PendingRestoreBatch(val requestId: Long, val tokens: List<Long>)
    internal data class SavedSourceKey(val slot: Int, val kind: CarriedKind)

    internal class RestoreTicket(val player: ServerPlayer, val sourceInventoryIndex: Int, val sourceStack: ItemStack,
                                 val previousToken: Long, val kind: CarriedKind, var expected: Tag, var eligible: Boolean) {
        constructor(session: BankSession) : this(session.player, session.sourceInventoryIndex, session.sourceStack,
            session.token, session.kind, session.sourceStack.save(session.player.registryAccess()), false)
        val sourceCount = sourceStack.count
        val order = if (previousToken < 0) -previousToken else previousToken
        var shulkerContents = sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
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

    internal class BankSession(val player: ServerPlayer, val menu: AbstractContainerMenu, val bankId: Int, val sourceInventoryIndex: Int, val sourceStack: ItemStack, val token: Long,
                               val kind: CarriedKind,
                                var ready: Boolean = false) {
        val sourceSlot: Slot = menu.slots.first { it.container === player.inventory && it.containerSlot == sourceInventoryIndex }
        val sourceCount = sourceStack.count
        var closeStatus = 5
        var resyncOnClose = false
        var batchRequestId = 0L
        var shulkerContents: ItemContainerContents = if (kind == CarriedKind.SHULKER)
            sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) else ItemContainerContents.EMPTY
            private set

        fun saveShulkerContents(bank: CarriedContainerInventory) {
            if (!valid(this)) {
                revoke(menu, this)
                return
            }
            // Select before changing CONTAINER: the retained backpack ticket must still
            // describe this exact legal source, not just share a slot/type with this overlay.
            val ticket = if (menu is InventoryMenu) controller(player.inventoryMenu).restoreTickets[token]
                else restoreSources[sourceStack]?.takeIf {
                    it.player === player && it.eligible && it.sourceInventoryIndex == sourceInventoryIndex &&
                        it.sourceStack === sourceStack && it.kind == kind && it.sourceCount == sourceCount &&
                        valid(it) && it.expected == sourceStack.save(player.registryAccess())
                }
            val items = NonNullList.withSize(SLOT_COUNT, ItemStack.EMPTY)
            for (i in 0 until SLOT_COUNT) items[i] = bank.getItem(i).copy()
            shulkerContents = ItemContainerContents.fromItems(items)
            sourceStack.set(DataComponents.CONTAINER, shulkerContents)
            ticket?.let {
                it.expected = sourceStack.save(player.registryAccess())
                it.shulkerContents = shulkerContents
                writePersistedRecord(player)
            }
            player.inventory.setItem(sourceInventoryIndex, sourceStack)
            menu.broadcastChanges()
        }
    }
}

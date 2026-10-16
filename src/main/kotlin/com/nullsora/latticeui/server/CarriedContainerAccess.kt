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
import java.lang.ref.WeakReference
import net.neoforged.neoforge.items.SlotItemHandler
import net.neoforged.neoforge.items.wrapper.InvWrapper
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper

/** Access is bound to the exact native host menu; vanilla owns that menu's only cursor. */
object CarriedContainerAccess {
    const val RESTORE_DATA_KEY = "latticeui:restore"
    private const val MAX_SAVED_SOURCE_BYTES = 1024 * 1024
    private const val MAX_SAVED_RECORD_BYTES = 8 * 1024 * 1024
    const val VANILLA_INVENTORY_SLOT_COUNT = 46
    const val SLOT_COUNT = 27
    // Every direct main/hotbar source can own a bank; this is not a product parallel cap.
    const val SOURCE_SLOT_COUNT = Inventory.INVENTORY_SIZE
    private val nextToken = AtomicLong()
    // Server-thread registrations only, removed at revocation (including pending/quit).
    private val sessionSources = Collections.synchronizedMap(IdentityHashMap<ItemStack, BankSession>())
    private val restoreSources = Collections.synchronizedMap(IdentityHashMap<ItemStack, MutableList<RestoreTicket>>())

    internal enum class RestoreScope { BACKPACK, SHARED_OVERLAY }
    private fun scope(menu: AbstractContainerMenu) = if (menu is InventoryMenu) RestoreScope.BACKPACK else RestoreScope.SHARED_OVERLAY

    private fun registerTicket(ticket: RestoreTicket) {
        restore(ticket.player).restoreTickets[ticket.previousToken] = ticket
        restoreSources.getOrPut(ticket.sourceStack) { mutableListOf() }.add(ticket)
    }

    @JvmStatic fun beforeSourceCountChange(stack: ItemStack, count: Int) {
        if (count == stack.count) return
        restoreSources[stack]?.toList()?.forEach { removeTicket(restore(it.player), it.previousToken) }
        val session = sessionSources[stack] ?: return
        revoke(session.menu, session)
    }

    @JvmStatic fun beginOperation(menu: AbstractContainerMenu) { controller(menu).operationDepth++ }
    @JvmStatic fun endOperation(menu: AbstractContainerMenu) {
        val access = controller(menu)
        check(access.operationDepth > 0)
        access.operationDepth--
        if (access.operationDepth == 0) {
            access.banks.values.mapNotNull { it.finishing }.forEach { finishClose(menu, it) }
            if (access.resetAfterOperation) {
                access.resetAfterOperation = false
                (menu as MenuSlotAccess).`latticeui$resetQuickCraft`()
            }
        }
    }

    private fun endManaged(menu: AbstractContainerMenu) {
        val access = controller(menu)
        access.endEpoch()
        // InventoryMenu is reused even when only native cells were enrolled in a drag.
        if (access.operationDepth == 0) (menu as MenuSlotAccess).`latticeui$resetQuickCraft`()
        else access.resetAfterOperation = true
    }

    internal fun controller(menu: AbstractContainerMenu) = (menu as CarriedContainerSlots).`latticeui$carriedAccess`()

    /** Player lifecycle/archive qualifications are not the Menu's managed epoch. */
    private fun restore(player: ServerPlayer): PlayerRestoreIntents {
        val access = controller(player.inventoryMenu)
        return access.restoreIntents ?: PlayerRestoreIntents().also { access.restoreIntents = it }
    }

    internal fun acceptRequest(player: ServerPlayer, requestId: Long): Boolean {
        val intents = restore(player)
        if (requestId <= 0 || requestId <= intents.lastRequestId) return false
        intents.lastRequestId = requestId
        return true
    }

    /** Preference revocation is deliberately independent of the current GUI and its inventory FIFO. */
    internal fun cancelSharedRestore(player: ServerPlayer, requestId: Long): Boolean {
        val intents = restore(player)
        if (intents.loading || intents.retired || !player.isAlive || player.isRemoved || player.hasDisconnected() ||
            player.server.playerList.getPlayer(player.uuid) !== player || !acceptRequest(player, requestId)) return false
        intents.savedCatalog = intents.savedCatalog?.filter { it.scope != RestoreScope.SHARED_OVERLAY }
        val sharedHosts = listOfNotNull(controller(player.inventoryMenu).transientHost,
            player.containerMenu.takeIf { supportsMenu(it) && scope(it) == RestoreScope.SHARED_OVERLAY }).distinct()
        sharedHosts.filter { controller(it).owner === player }.forEach { menu ->
            cancelRestoreBatch(menu)
            controller(menu).banks.values.mapNotNull { it.session }.filter { it.player === player }
                .forEach { revoke(menu, it) }
        }
        discardTickets(intents) { it.scope == RestoreScope.SHARED_OVERLAY }
        writePersistedRecord(player)
        return true
    }

    @JvmStatic fun supportsMenu(menu: AbstractContainerMenu): Boolean = menu is CarriedContainerSlots

    /** Management survives the last bank, but ends with this GUI stage, not this player. */
    @JvmStatic fun ownsInteractions(menu: AbstractContainerMenu): Boolean {
        return supportsMenu(menu) && controller(menu).epoch > 0
    }

    @JvmStatic fun nativeSlotCount(menu: AbstractContainerMenu): Int =
        controller(menu).nativeSlots?.size ?: menu.slots.size

    private fun liveSessions(player: ServerPlayer): List<BankSession> {
        val inventory = controller(player.inventoryMenu)
        return inventory.banks.values.mapNotNull { it.session } +
            (inventory.transientHost?.let { controller(it).banks.values.mapNotNull { bank -> bank.session } } ?: emptyList())
    }

    /** First validated completed host: never adopt replacement Slots during a later Open. */
    @JvmStatic fun pinNativeSlots(menu: AbstractContainerMenu) {
        if (!supportsMenu(menu)) return
        val access = controller(menu)
        if (access.nativeSlots == null)
            access.nativeSlots = menu.slots.toList().also { access.nativeCoordinates = it.map { s -> Triple(s.index, s.x, s.y) } }
    }

    /** Validate the original host table without moving/replacing slots or assuming player-tail shape. */
    @JvmStatic fun hasNativeShape(menu: AbstractContainerMenu): Boolean {
        if (!supportsMenu(menu)) return false
        pinNativeSlots(menu)
        val access = controller(menu)
        val original = access.nativeSlots ?: return false
        return (menu !is InventoryMenu || original.size == VANILLA_INVENTORY_SLOT_COUNT) && menu.slots.size == original.size && original.indices.all {
            menu.slots[it] === original[it] && Triple(original[it].index, original[it].x, original[it].y) == access.nativeCoordinates!![it]
        }
    }

    /** Reserved banks hold only source proof. Ready/accepted client grants allocate real Slots. */
    @JvmStatic fun ensureSlots(menu: AbstractContainerMenu): Boolean {
        if (!supportsMenu(menu)) return false
        val access = controller(menu)
        pinNativeSlots(menu)
        access.banks.values.filter { it.session?.ready == true || it.clientKind != null }.forEach { bank ->
            if (bank.slots.isEmpty()) bank.slots = List(SLOT_COUNT) { local ->
                CarriedSlot(bank, local, 8 + local % 9 * 18, 18 + local / 9 * 18).also {
                    it.index = nativeSlotCount(menu) + bank.bankId * SLOT_COUNT + local
                }
            }
        }
        return access.banks.values.any { it.slots.isNotEmpty() }
    }

    private fun nativeSlot(menu: AbstractContainerMenu, slot: Int): Boolean = slot < nativeSlotCount(menu)

    @JvmStatic fun externalSlots(menu: AbstractContainerMenu): List<Slot> =
        controller(menu).banks.values.filter { it.session?.ready == true || it.clientKind != null }.flatMap { it.slots }

    fun confirmClientHost(menu: AbstractContainerMenu, epoch: Long) {
        require(epoch > 0)
        val access = controller(menu)
        pinNativeSlots(menu)
        if (access.epoch != epoch) {
            access.banks.values.forEach { it.releaseClient() }
            access.banks.clear()
            access.startEpoch(epoch)
        }
    }

    fun endClientHost(menu: AbstractContainerMenu) {
        val access = controller(menu)
        access.banks.values.forEach { it.releaseClient() }
        access.banks.clear()
        endManaged(menu)
    }

    @JvmStatic fun interactionSlot(menu: AbstractContainerMenu, index: Int): Slot? =
        if (index < 0) null else if (index < nativeSlotCount(menu)) menu.slots.getOrNull(index)
        else controller(menu).banks[(index - nativeSlotCount(menu)) / SLOT_COUNT]
            ?.takeIf { it.session?.ready == true || it.clientKind != null }
            ?.slots?.getOrNull((index - nativeSlotCount(menu)) % SLOT_COUNT)

    @JvmStatic fun operationTarget(menu: AbstractContainerMenu, index: Int): Slot? =
        if (!authorizedOperationActive(menu) || index < nativeSlotCount(menu)) null
        else controller(menu).banks[(index - nativeSlotCount(menu)) / SLOT_COUNT]?.takeIf { it.usable }
            ?.slots?.getOrNull((index - nativeSlotCount(menu)) % SLOT_COUNT)

    @JvmStatic fun authorizedOperationActive(menu: AbstractContainerMenu): Boolean =
        controller(menu).authorized && controller(menu).operationDepth > 0

    /** Declaration-owner inspection only; never execute a fake native click to probe permission. */
    @JvmStatic fun hasStandardClickPolicy(menu: AbstractContainerMenu): Boolean =
        menu.javaClass.getMethod("clicked", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, ClickType::class.java, Player::class.java)
            .declaringClass == AbstractContainerMenu::class.java

    private fun stockIdentity(slot: Slot): Any {
        val owner = slot.javaClass.getMethod("getItem").declaringClass
        return when (owner) {
            SlotItemHandler::class.java -> {
                val handler = (slot as SlotItemHandler).itemHandler
                when (handler.javaClass) {
                    InvWrapper::class.java -> (handler as InvWrapper).inv
                    PlayerMainInvWrapper::class.java -> (handler as PlayerMainInvWrapper).inventoryPlayer
                    else -> handler // Same handler aliases known; arbitrary wrapper relationships are unknown.
                }
            }
            Slot::class.java -> (slot.container as? CarriedContainerInventory)?.stockIdentity ?: slot.container
            else -> slot
        }
    }
    @JvmStatic fun sameStockCell(a: Slot, b: Slot): Boolean = stockIdentity(a) === stockIdentity(b) && a.containerSlot == b.containerSlot

    /** Only proven direct real player cells, never SlotItemHandler's placeholder Container. */
    @JvmStatic fun sourceInventoryIndex(slot: Slot, inventory: Inventory): Int? =
        slot.containerSlot.takeIf { it in 0 until SOURCE_SLOT_COUNT && stockIdentity(slot) === inventory }

    private fun collectView(menu: AbstractContainerMenu): List<Slot> {
        val seen = IdentityHashMap<Any, MutableSet<Int>>()
        val banks = controller(menu).banks.values.filter { it.usable }.sortedBy { (it.session ?: it.finishing)?.token ?: it.clientToken }
        return (menu.slots.toList() + banks.flatMap { it.slots }).filter { slot ->
            val identity = stockIdentity(slot)
            seen.getOrPut(identity) { mutableSetOf() }.add(slot.containerSlot)
        }
    }

    @JvmStatic fun isShulker(item: ItemStack): Boolean =
        (item.item as? BlockItem)?.block is ShulkerBoxBlock

    /** Placed shulkers unpack CONTAINER_LOOT on first use. Never overwrite it with a partial CONTAINER. */
    @JvmStatic fun hasUnmaterializedLoot(item: ItemStack): Boolean = item.has(DataComponents.CONTAINER_LOOT)

    private fun legalSource(stack: ItemStack, kind: CarriedKind): Boolean =
        CarriedKind.of(stack) == kind && stack.count > 0 &&
            (kind == CarriedKind.ENDER || stack.count == 1 && !hasUnmaterializedLoot(stack))

    private fun mayRetainSource(player: ServerPlayer): Boolean =
        !restore(player).retired && !player.isSpectator && !player.gameMode.isCreative &&
            player.isAlive && !player.isRemoved && !player.hasDisconnected()

    private fun mayInteract(player: ServerPlayer, menu: AbstractContainerMenu): Boolean =
        mayRetainSource(player) && supportsMenu(menu) && !controller(menu).closed &&
            player.containerMenu === menu && menu.stillValid(player) && hasNativeShape(menu)

    internal fun mayRestoreSaved(player: ServerPlayer): Boolean = mayInteract(player, player.containerMenu)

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
        if (access.operationDepth != 0 || access.epoch > 0 && access.owner !== player) return 0
        supersedeRestoreSource(player, sourceInventoryIndex)
        val sourceStack = player.inventory.getItem(sourceInventoryIndex)
        val kind = CarriedKind.of(sourceStack) ?: return 0
        if (!kind.enabled() || !legalSource(sourceStack, kind)) return 0
        if (access.banks.values.any { bank -> (bank.session ?: bank.finishing)?.let {
                it.sourceInventoryIndex == sourceInventoryIndex || it.sourceStack === sourceStack || kind == CarriedKind.ENDER && it.kind == kind
            } == true }) return 0
        val bankId = (0 until SOURCE_SLOT_COUNT).firstOrNull { it !in access.banks } ?: return 0
        val bank = CarriedContainerInventory(access, bankId)
        if (access.epoch == 0L) access.startEpoch(nextToken.incrementAndGet())
        access.owner = player
        val session = BankSession(player, menu, bank.bankId, sourceInventoryIndex, sourceStack, nextToken.incrementAndGet(), kind)
        access.banks[bankId] = bank
        if (menu !is InventoryMenu) {
            controller(player.inventoryMenu).transientHost = menu
        }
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
        val bank = access.banks.values.firstOrNull { it.session?.token == token } ?: return false
        val session = bank.session ?: return false
        if (access.operationDepth != 0 || token == 0L || session.token != token || session.player !== player || session.ready ||
            session.batchRequestId != batchRequestId) return false
        if (!valid(session)) {
            revoke(menu, session)
            return false
        }
        session.ready = true
        bank.bindSession(session)
        if (!ensureSlots(menu)) {
            revoke(menu, session)
            return false
        }
        access.revision++
        access.stockEstablished = true
        registerTicket(RestoreTicket(session))
        writePersistedRecord(player)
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
        return controller(player.containerMenu).banks.values.mapNotNull { it.session?.let { session ->
            Access(session.token, session.bankId, session.sourceInventoryIndex, session.kind, session.ready, session.menu)
        } }
    }

    internal fun acceptsEpoch(player: ServerPlayer, containerId: Int, epoch: Long): Boolean {
        val menu = player.containerMenu
        if (epoch <= 0 || !supportsMenu(menu) || menu.containerId != containerId) return false
        val access = controller(menu)
        return access.epoch == epoch && access.owner === player && mayInteract(player, menu)
    }

    internal fun acceptsHostRequest(player: ServerPlayer, containerId: Int, epoch: Long): Boolean {
        val menu = player.containerMenu
        return menu.containerId == containerId && mayInteract(player, menu) &&
            if (ownsInteractions(menu)) acceptsEpoch(player, containerId, epoch) else epoch == 0L
    }

    internal fun hasToken(player: ServerPlayer, token: Long): Boolean =
        controller(player.containerMenu).banks.values.any { it.session?.let { session -> session.token == token && session.player === player } == true }

    internal fun hasPendingToken(player: ServerPlayer, token: Long): Boolean =
        controller(player.containerMenu).banks.values.any { it.session?.let { session -> session.token == token && session.player === player && !session.ready && session.batchRequestId == 0L } == true }

    internal fun flushInvalidations(player: ServerPlayer) {
        val access = controller(player.containerMenu)
        val invalidations = access.invalidations.filter { it.epoch == access.epoch && it.containerId == player.containerMenu.containerId }
        access.invalidations.clear()
        if (!player.hasDisconnected() && player.connection.hasChannel(State.TYPE))
            invalidations.forEach(player.connection::send)
    }

    /** Client slots are a synchronized mirror, never the client's ender inventory. */
    @JvmStatic @JvmOverloads fun setClientBank(menu: AbstractContainerMenu, bankId: Int, kind: CarriedKind?, token: Long = 0) {
        if (!supportsMenu(menu) || bankId !in 0 until SOURCE_SLOT_COUNT) return
        require(kind == null || token > 0) { "A client bank requires its accepted Open token" }
        val access = controller(menu)
        if (kind == null) {
            access.banks.remove(bankId)?.releaseClient()
            return
        }
        val bank = access.banks[bankId]?.takeIf { it.clientToken == token }
            ?: CarriedContainerInventory(access, bankId).also {
                access.banks[bankId]?.releaseClient()
                access.banks[bankId] = it
            }
        bank.clientKind = kind
        bank.clientToken = token
        bank.initializeClient()
    }

    /** A single native PICKUP_ALL operation scans a virtual view, never a reordered slot table.
     * Retain authorized finishing banks: indirect source removal can revoke during this scan. */
    @JvmStatic fun pickupAllSlots(menu: AbstractContainerMenu): List<Slot>? {
        return controller(menu).operationCandidates
    }

    @JvmStatic @JvmOverloads fun close(player: ServerPlayer, token: Long, restore: Boolean = false) {
        if (!restore) removeTicket(restore(player), token)
        val session = liveSessions(player).firstOrNull { it.token == token } ?: return
        val menu = session.menu
        // Ready already recorded the displayed intent; Close cannot fabricate one from pending.
        val retain = restore && session.ready && valid(session)
        if (retain) restore(player).restoreTickets[token]?.eligible = true
        revoke(menu, session, retain = retain)
    }

    /** Cancels only the retained intent of this exact online grant, not current authority.
     * Its original managed stage may already have ended. Loaded/catalog tickets have no grant. */
    internal fun cancelRetainedIntent(player: ServerPlayer, token: Long, containerId: Int, epoch: Long): Boolean {
        val intents = restore(player)
        val ticket = intents.restoreTickets[token] ?: return false
        if (intents.loading || intents.retired || token <= 0 || epoch <= 0 || !ticket.eligible ||
            ticket.player !== player || ticket.grantMenu == null ||
            ticket.grantContainerId != containerId || ticket.grantEpoch != epoch) return false
        removeTicket(intents, token)
        return true
    }

    /** A ticket is consumed once even if revalidation fails; only its server-owned slot is used. */
    fun prepareRestore(player: ServerPlayer, previousToken: Long): Long {
        // Desktop restore is inventory-only. A delayed request on a transient host is
        // not a new source intent and must not consume an unrelated desktop preference.
        if (player.containerMenu !== player.inventoryMenu) return 0
        return prepareScopedRestore(player, previousToken)
    }

    private fun prepareScopedRestore(player: ServerPlayer, previousToken: Long): Long {
        val intents = restore(player)
        if (intents.restoreTickets[previousToken]?.scope != scope(player.containerMenu)) return 0
        val ticket = removeTicket(restore(player), previousToken) ?: return 0
        if (!ticket.eligible || !mayInteract(player, player.containerMenu) || !valid(ticket)) return 0
        return prepareOpen(player, ticket.sourceInventoryIndex)
    }

    internal fun prepareSavedRestoreBatch(player: ServerPlayer, requestId: Long): List<CarriedContainerPackets.SavedRestoreResult> {
        val access = controller(player.containerMenu)
        val intents = restore(player)
        val currentScope = scope(player.containerMenu)
        val candidates = ((intents.savedCatalog?.filter { it.scope == currentScope } ?: emptyList()) + intents.restoreTickets.values.filter { it.eligible && it.scope == currentScope }.sortedBy { it.order }
            .map { SavedSourceKey(it.sourceInventoryIndex, it.kind, it.scope) }).distinctBy { it.slot }
        intents.savedCatalog = intents.savedCatalog?.filter { it.scope != currentScope }
        val results = candidates.map { key ->
            val ticket = intents.restoreTickets.values.firstOrNull { it.eligible && it.scope == currentScope && it.sourceInventoryIndex == key.slot && it.kind == key.kind }
            val token = if (ticket == null) 0L else prepareScopedRestore(player, ticket.previousToken)
            val session = access.banks.values.firstOrNull { it.session?.token == token }?.session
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
                access.banks.values.firstOrNull { it.session?.token == token }?.session?.batchRequestId = requestId
            }
        }
        access.pendingRestoreBatch = PendingRestoreBatch(requestId, tokens.filter { it > 0 })
        return tokens
    }

    /** A matching Ready consumes the whole phase, including an empty/partial accepted subset.
     * Unknown IDs never touch unrelated or newer authority. No per-request history is retained. */
    internal fun readyBatch(player: ServerPlayer, requestId: Long, tokens: List<Long>): Boolean {
        val menu = player.containerMenu
        val access = controller(menu)
        val batch = access.pendingRestoreBatch?.takeIf { it.requestId == requestId } ?: return false
        access.pendingRestoreBatch = null
        val legal = tokens.size <= SOURCE_SLOT_COUNT && tokens.all { it > 0 && it in batch.tokens } &&
            tokens.toSet().size == tokens.size
        val selected = if (legal) tokens.toSet() else emptySet()
        batch.tokens.filter { it !in selected }.forEach { token ->
            access.banks.values.firstOrNull { it.session?.token == token }?.session?.let { revoke(menu, it) }
        }
        var accepted = false
        if (legal) tokens.forEach { if (readySession(player, it, requestId)) accepted = true }
        return accepted
    }

    internal fun matchesRestoreBatch(player: ServerPlayer, requestId: Long): Boolean =
        controller(player.containerMenu).pendingRestoreBatch?.requestId == requestId

    internal fun cancelRestoreBatch(menu: AbstractContainerMenu) {
        val access = controller(menu)
        val batch = access.pendingRestoreBatch ?: return
        access.pendingRestoreBatch = null
        batch.tokens.forEach { token ->
            access.banks.values.firstOrNull { it.session?.token == token }?.session?.let { revoke(menu, it) }
        }
    }

    private fun removeTicket(access: PlayerRestoreIntents, token: Long): RestoreTicket? {
        val ticket = access.restoreTickets.remove(token) ?: return null
        restoreSources[ticket.sourceStack]?.let {
            it.remove(ticket)
            if (it.isEmpty()) restoreSources.remove(ticket.sourceStack)
        }
        if (!access.loading && !access.retired) writePersistedRecord(ticket.player)
        return ticket
    }

    private fun discardTickets(access: PlayerRestoreIntents, matches: (RestoreTicket) -> Boolean) {
        access.restoreTickets.filterValues(matches).keys.toList().forEach { removeTicket(access, it) }
    }

    /** Explicit Open supersedes history only in the current host's layout namespace. */
    internal fun supersedeRestoreSource(player: ServerPlayer, sourceInventoryIndex: Int) {
        if (sourceInventoryIndex !in 0 until SOURCE_SLOT_COUNT) return
        val currentScope = scope(player.containerMenu)
        val stack = player.inventory.getItem(sourceInventoryIndex)
        val access = restore(player)
        val ender = CarriedKind.of(stack) == CarriedKind.ENDER
        access.savedCatalog = access.savedCatalog?.filter { it.scope != currentScope || it.slot != sourceInventoryIndex && !(ender && it.kind == CarriedKind.ENDER) }
        discardTickets(access) {
            it.scope == currentScope && it.eligible && (it.sourceInventoryIndex == sourceInventoryIndex || it.sourceStack === stack || ender && it.kind == CarriedKind.ENDER)
        }
    }

    @JvmStatic fun closeMenu(menu: InventoryMenu) {
        cancelRestoreBatch(menu)
        val access = controller(menu)
        access.banks.values.mapNotNull { it.session }.forEach {
            val retain = it.ready && mayRetainSource(it.player) && hasNativeShape(menu) && validSource(it)
            if (retain) restore(it.player).restoreTickets[it.token]?.eligible = true
            revoke(menu, it, retain = retain)
        }
        endManaged(menu)
    }

    @JvmStatic fun closeNativeMenu(player: ServerPlayer) {
        // Player.remove marks the entity removed BEFORE InventoryMenu.removed (also alive End respawns).
        if (!player.isAlive || player.isRemoved || player.hasDisconnected()) clearPlayer(player)
        else closeMenu(player.inventoryMenu)
    }

    /** Normal host close retains that layout's displayed intent; vanilla cleans its cursor next. */
    @JvmStatic fun closeHostMenu(player: ServerPlayer, menu: AbstractContainerMenu) {
        if (menu is InventoryMenu) { closeNativeMenu(player); return }
        if (!supportsMenu(menu)) return
        val access = controller(menu)
        if (access.owner != null && access.owner !== player) return
        cancelRestoreBatch(menu)
        access.banks.values.mapNotNull { it.session }.filter { it.player === player }.forEach {
            val retain = it.ready && mayRetainSource(player) && hasNativeShape(menu) && validSource(it)
            if (retain) restore(player).restoreTickets[it.token]?.eligible = true
            revoke(menu, it, retain = retain)
        }
        access.closed = true
        endManaged(menu)
        if (controller(player.inventoryMenu).transientHost === menu) controller(player.inventoryMenu).transientHost = null
    }

    /** Lifecycle handoff freezes preferences, not old authority or old object references. */
    @JvmStatic fun clearPlayer(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        val intents = restore(player)
        if (!intents.retired) persistIntents(player, handoff = true)
        intents.retired = true
        bindFrozenSources(player)
        intents.savedCatalog = null
        liveSessions(player).forEach { revoke(it.menu, it) }
        access.transientHost?.let {
            controller(it).closed = true
            endManaged(it)
        }
        access.transientHost = null
        cancelRestoreBatch(player.inventoryMenu)
        discardTickets(intents) { true }
        endManaged(player.inventoryMenu)
    }

    private fun revoke(menu: AbstractContainerMenu, session: BankSession, status: Int = 5, retain: Boolean = false) {
        val access = controller(menu)
        val bank = access.banks[session.bankId] ?: return
        if (bank.session !== session) return
        if (!retain) removeTicket(restore(session.player), session.token)
        sessionSources.remove(session.sourceStack)
        session.closeStatus = status
        bank.session = null
        bank.finishing = session
        // Revoke authority now, but an already-authorized native click must finish against
        // the same backing. Do not reset a quick-craft set while vanilla is iterating it.
        if (access.operationDepth == 0) finishClose(menu, session)
    }

    private fun finishClose(menu: AbstractContainerMenu, session: BankSession) {
        val access = controller(menu)
        val bank = access.banks[session.bankId] ?: return
        if (bank.finishing !== session) return
        bank.bindSession(null)
        bank.slots = emptyList()
        access.banks.remove(session.bankId)
        access.revision++
        // If invalidation interrupts a native drag, reset its private quick-craft phase
        // without touching the cursor or a slot. Otherwise the first later vanilla click
        // merely resets the server drag while the client predicts a real inventory action.
        (menu as MenuSlotAccess).`latticeui$resetQuickCraft`()
        access.invalidations += State(0, session.token, session.sourceInventoryIndex, session.closeStatus, session.kind,
            session.bankId, menu.containerId, session.epoch)
        access.stockEstablished = true
    }

    @JvmStatic fun check(player: ServerPlayer) {
        val access = restore(player)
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
        val inventoryAccess = controller(player.inventoryMenu)
        if (player.containerMenu !== player.inventoryMenu && inventoryAccess.epoch > 0 && inventoryAccess.operationDepth == 0)
            closeMenu(player.inventoryMenu)
        inventoryAccess.transientHost?.takeIf { it !== player.containerMenu }?.let { closeHostMenu(player, it) }
        discardTickets(access) { !valid(it) }
        liveSessions(player).forEach {
            if (!valid(it)) revoke(it.menu, it)
        }
    }

    @JvmStatic fun beforeInventoryWrite(player: ServerPlayer, sourceInventoryIndex: Int, replacement: ItemStack) {
        val access = restore(player)
        if (access.loading) return
        access.frozenSources[sourceInventoryIndex]?.takeIf { it.stack !== replacement }?.let { cancelFrozen(player, it) }
        discardTickets(access) {
            it.sourceInventoryIndex == sourceInventoryIndex && it.sourceStack !== replacement
        }
        liveSessions(player).filter {
            it.sourceInventoryIndex == sourceInventoryIndex && it.sourceStack !== replacement
        }.forEach { revoke(it.menu, it) }
    }

    @JvmStatic fun beforeInventoryRemoval(player: ServerPlayer, sourceInventoryIndex: Int) {
        val access = restore(player)
        if (access.loading) return
        if (access.retired) {
            // Native non-keep death drops clear the frozen record before a later pickup can revive it.
            access.frozenSources.values.filter { sourceInventoryIndex == -1 || it.slot == sourceInventoryIndex }
                .toList().forEach { cancelFrozen(player, it) }
        }
        discardTickets(access) {
            sourceInventoryIndex == -1 || it.sourceInventoryIndex == sourceInventoryIndex
        }
        liveSessions(player).filter {
            sourceInventoryIndex == -1 || it.sourceInventoryIndex == sourceInventoryIndex
        }.forEach { revoke(it.menu, it) }
    }

    @JvmStatic fun beforeInventoryReferenceRemoval(player: ServerPlayer, stack: ItemStack) {
        restore(player).frozenSources.values.filter { it.stack === stack }.toList()
            .forEach { cancelFrozen(player, it) }
        discardTickets(restore(player)) { it.sourceStack === stack }
        liveSessions(player).filter { it.sourceStack === stack }
            .forEach { revoke(it.menu, it) }
    }

    private fun valid(session: BankSession): Boolean =
        session.kind.enabled() && mayInteract(session.player, session.menu) &&
            controller(session.menu).epoch == session.epoch && controller(session.menu).owner === session.player &&
            validSource(session)

    private fun validSource(session: BankSession): Boolean =
        session.kind.enabled() &&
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
            ticket.sourceStack.save(ticket.player.registryAccess()) == ticket.expected &&
            (ticket.kind == CarriedKind.ENDER ||
                ticket.sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) == ticket.shulkerContents)

    /** Runs before Entity copies NeoForgeData into the SAME native inventory archive. */
    @JvmStatic fun saveNative(player: ServerPlayer) {
        val access = restore(player)
        if (access.loading) return
        if (access.retired) {
            pruneFrozen(player)
            return
        }
        persistIntents(player, handoff = false)
    }

    private fun persistIntents(player: ServerPlayer, handoff: Boolean) {
        val access = restore(player)
        if (handoff) discardTickets(access) { ticket ->
            !ticket.kind.enabled() || player.isSpectator || player.gameMode.isCreative ||
                player.inventory.getItem(ticket.sourceInventoryIndex) !== ticket.sourceStack ||
                !legalSource(ticket.sourceStack, ticket.kind) || ticket.sourceStack.count != ticket.sourceCount ||
                ticket.sourceStack.save(player.registryAccess()) != ticket.expected ||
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
        val access = restore(player)
        val entries = ListTag()
        val data = CompoundTag().apply {
            putInt("version", 2); putUUID("owner", player.uuid); put("sources", entries)
        }
        access.restoreTickets.values.sortedBy { it.order }.forEach { ticket ->
            if (ticket.expected.sizeInBytes() > MAX_SAVED_SOURCE_BYTES) return@forEach
            entries.add(CompoundTag().apply {
                putInt("slot", ticket.sourceInventoryIndex)
                putString("kind", ticket.kind.name)
                putString("scope", ticket.scope.name)
                put("expected", ticket.expected.copy())
            })
            if (data.sizeInBytes() > MAX_SAVED_RECORD_BYTES) entries.removeAt(entries.size - 1)
        }
        player.persistentData.put(RESTORE_DATA_KEY, data)
    }

    private fun savedEntries(player: ServerPlayer): List<CompoundTag> {
        val data = player.persistentData.getCompound(RESTORE_DATA_KEY)
        if (data.getInt("version") != 2 || !data.hasUUID("owner") || data.getUUID("owner") != player.uuid ||
            data.get("sources") !is ListTag) return emptyList()
        val entries = data.getList("sources", Tag.TAG_COMPOUND.toInt())
        if (entries.size > SOURCE_SLOT_COUNT * RestoreScope.entries.size || data.sizeInBytes() > MAX_SAVED_RECORD_BYTES) return emptyList()
        val raw = (0 until entries.size).map { entries.getCompound(it) }
        // Even a corrupt expected value cannot hide a duplicate of an otherwise valid slot/kind.
        val slots = raw.filter { it.contains("slot", Tag.TAG_INT.toInt()) }.groupingBy { it.getString("scope") to it.getInt("slot") }.eachCount()
        val enders = raw.filter { it.getString("kind") == CarriedKind.ENDER.name }.groupingBy { it.getString("scope") }.eachCount()
        val counts = raw.groupingBy { it.getString("scope") }.eachCount()
        val shaped = raw.filter {
            it.contains("slot", Tag.TAG_INT.toInt()) && it.getInt("slot") in 0 until SOURCE_SLOT_COUNT &&
                it.get("expected") is CompoundTag && it.getCompound("expected").sizeInBytes() <= MAX_SAVED_SOURCE_BYTES &&
                RestoreScope.entries.any { scope -> scope.name == it.getString("scope") } &&
                (counts[it.getString("scope")] ?: 0) <= SOURCE_SLOT_COUNT &&
                CarriedKind.entries.any { kind -> kind.name == it.getString("kind") }
        }
        return shaped.filter { slots[it.getString("scope") to it.getInt("slot")] == 1 &&
            (it.getString("kind") != CarriedKind.ENDER.name || enders[it.getString("scope")] == 1) }
    }

    private fun equivalent(player: ServerPlayer, entry: CompoundTag): Boolean {
        val stack = player.inventory.getItem(entry.getInt("slot"))
        val kind = CarriedKind.valueOf(entry.getString("kind"))
        return !player.isSpectator && !player.gameMode.isCreative && kind.enabled() && legalSource(stack, kind) &&
            stack.save(player.registryAccess()) == entry.get("expected")
    }

    private fun pruneFrozen(player: ServerPlayer) {
        val access = restore(player)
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
        val access = restore(player)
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

    private fun releaseFrozen(access: PlayerRestoreIntents, guard: FrozenSourceGuard) {
        access.frozenSources.remove(guard.slot)
        val carrier = guard.stack as FrozenSourceCarrier
        if (carrier.`latticeui$getFrozenSource`() === guard) carrier.`latticeui$setFrozenSource`(null)
    }

    private fun cancelFrozen(player: ServerPlayer, guard: FrozenSourceGuard) {
        val access = restore(player)
        if (access.frozenSources[guard.slot] !== guard) return
        releaseFrozen(access, guard)
        val entries = player.persistentData.getCompound(RESTORE_DATA_KEY).getList("sources", Tag.TAG_COMPOUND.toInt())
        for (index in entries.size - 1 downTo 0) if (entries.getCompound(index).getInt("slot") == guard.slot) entries.removeAt(index)
    }

    /** Controlled Entity.load only; ordinary Inventory.load still cancels sources. */
    @JvmStatic fun beginNativeLoad(player: ServerPlayer) {
        val access = restore(player)
        access.loading = true
        access.retired = true
        access.frozenSources.values.toList().forEach { releaseFrozen(access, it) }
        access.savedCatalog = null
        // Entity.load leaves existing NeoForgeData untouched when absent from the archive.
        // Clear only OUR old key before the incoming data is installed; Inventory.load is later.
        player.persistentData.remove(RESTORE_DATA_KEY)
        cancelRestoreBatch(player.inventoryMenu)
        liveSessions(player).forEach { revoke(it.menu, it) }
        controller(player.inventoryMenu).transientHost?.let {
            controller(it).closed = true
            endManaged(it)
        }
        controller(player.inventoryMenu).transientHost = null
        discardTickets(access) { true }
        endManaged(player.inventoryMenu)
    }

    @JvmStatic fun finishNativeLoad(player: ServerPlayer) {
        val access = restore(player)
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
        access.savedCatalog = saved.map { SavedSourceKey(it.getInt("slot"), CarriedKind.valueOf(it.getString("kind")), RestoreScope.valueOf(it.getString("scope"))) }
        saved.filter { player.isAlive && equivalent(player, it) }.forEach { entry ->
            val slot = entry.getInt("slot")
            val ticket = RestoreTicket(player, slot, player.inventory.getItem(slot), -nextToken.incrementAndGet(),
                CarriedKind.valueOf(entry.getString("kind")), entry.getCompound("expected").copy(), true,
                scope = RestoreScope.valueOf(entry.getString("scope")))
            registerTicket(ticket)
        }
        saveNative(player)
    }

    /** Clone event follows the actual native inventory handoff (including mods' earlier event copies). */
    fun clonePlayer(old: ServerPlayer, next: ServerPlayer) {
        clearPlayer(old)
        val catalog = savedEntries(old).map { SavedSourceKey(it.getInt("slot"), CarriedKind.valueOf(it.getString("kind")), RestoreScope.valueOf(it.getString("scope"))) }
        pruneFrozen(old)
        next.persistentData.put(RESTORE_DATA_KEY, old.persistentData.getCompound(RESTORE_DATA_KEY).copy())
        finishNativeLoad(next)
        if (!restore(next).retired) restore(next).savedCatalog = catalog
        val access = restore(old)
        access.frozenSources.values.toList().forEach { releaseFrozen(access, it) }
        old.persistentData.remove(RESTORE_DATA_KEY)
    }

    /** At the vanilla click boundary; source movement closes before pickup/shift/swap/throw executes. */
    @JvmStatic fun beforeClick(player: ServerPlayer, menu: AbstractContainerMenu, slot: Int, button: Int, type: ClickType): Boolean {
        if (!ownsInteractions(menu)) return true
        val access = controller(menu)
        check(player)
        if (player.containerMenu !== menu || access.closed || !hasNativeShape(menu)) return false
        // Reject before source revocation: an unversioned source-target implicit scan must
        // not remove the last session and then pass as an ordinary native packet.
        if (!access.authorized) return false
        val first = nativeSlotCount(menu)
        var cancel = false
        access.banks.values.mapNotNull { it.session }.forEach { session ->
            val touched = interactionSlot(menu, slot)?.let { sourceInventoryIndex(it, player.inventory) == session.sourceInventoryIndex } == true
            if (!touched && !(type == ClickType.SWAP && button == session.sourceInventoryIndex)) return@forEach
            val cancelDrag = session.kind == CarriedKind.ENDER && type == ClickType.QUICK_CRAFT
            val target = access.banks[(slot - first) / SLOT_COUNT]?.takeIf { slot >= first }
            val sourceSwapIntoEnder = session.ready && access.authorized && access.operationDepth > 0 &&
                type == ClickType.SWAP && button == session.sourceInventoryIndex && target?.kind == CarriedKind.ENDER && target.usable
            // Only this already-token-validated exchange may use the backing after revocation.
            revoke(menu, session, if (cancelDrag) 7 else 5)
            if (cancelDrag || !nativeSlot(menu, slot) && !sourceSwapIntoEnder && target?.usable != true) cancel = true
        }
        // During access no unversioned vanilla packet can touch ANY slot: double-collect and drag
        // can scan slots beyond the clicked one. The tokened payload must route the entire sequence.
        if (cancel) return false
        return nativeSlot(menu, slot) || access.banks[(slot - first) / SLOT_COUNT]?.usable == true
    }

    /** Execution is available only inside the versioned production Intent handler. */
    @JvmStatic @JvmOverloads fun click(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int, type: ClickType?, containerId: Int = 0): Boolean {
        val menu = player.containerMenu
        if (!supportsMenu(menu)) return false
        val access = controller(menu)
        val ready = accesses(player).filter { it.ready }.map { it.token }.toSet()
        if (!access.intentDispatch || !mayInteract(player, menu) || access.operationDepth != 0 || containerId != menu.containerId || access.epoch <= 0 ||
            ready.isEmpty() && access.banks.values.any { it.session?.ready == false } ||
            tokens.size > SOURCE_SLOT_COUNT || tokens.toSet().size != tokens.size || tokens.toSet() != ready ||
            type == null || type == ClickType.CLONE || slot < 0 && slot != -999 ||
            slot == -999 && type != ClickType.PICKUP && type != ClickType.QUICK_CRAFT ||
            slot >= 0 && interactionSlot(menu, slot) == null ||
            type == ClickType.SWAP && button !in 0..8 && button != 40 ||
            type in listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.THROW, ClickType.PICKUP_ALL) && button !in 0..1 ||
            type == ClickType.QUICK_CRAFT && (AbstractContainerMenu.getQuickcraftHeader(button) > 2 || AbstractContainerMenu.getQuickcraftHeader(button) == 1 && slot < 0)) return false
        val bankTarget = slot >= nativeSlotCount(menu)
        if (bankTarget && access.banks[(slot - nativeSlotCount(menu)) / SLOT_COUNT]?.session?.ready != true) return false
        if (bankTarget && !hasStandardClickPolicy(menu) && type in listOf(ClickType.PICKUP_ALL, ClickType.QUICK_CRAFT)) {
            (menu as MenuSlotAccess).`latticeui$resetQuickCraft`()
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable("screen.latticeui.shared.special_click_policy"), true)
            return false
        }
        access.authorized = true
        beginOperation(menu)
        try {
            if (!beforeClick(player, menu, slot, button, type)) return false
            access.operationCandidates = if (type == ClickType.PICKUP_ALL) collectView(menu) else null
            if (bankTarget) (menu as MenuSlotAccess).`latticeui$doClick`(slot, button, type, player)
            else menu.clicked(slot, button, type, player)
        } finally {
            access.operationCandidates = null
            endOperation(menu)
            access.authorized = false
            access.revision++
        }
        return true
    }

    /** Bank Shift reaches only the real player's main/hotbar; original targets keep native Shift. */
    @JvmStatic fun quickMoveFromContainer(menu: AbstractContainerMenu, player: Player, index: Int): ItemStack {
        val slot = operationTarget(menu, index) ?: return ItemStack.EMPTY
        if (!slot.hasItem() || !slot.mayPickup(player) || player is ServerPlayer &&
            (menu !== player.containerMenu || !controller(menu).authorized)) return ItemStack.EMPTY
        val item = slot.item
        val before = item.copy()
        if (!(if (menu is InventoryMenu) menu else player.inventoryMenu as AbstractContainerMenu).let {
                (it as MenuSlotAccess).`latticeui$moveItemStackTo`(item, 9, 45, true)
            }) return ItemStack.EMPTY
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

    class CarriedMenuSession {
        internal val banks = sortedMapOf<Int, CarriedContainerInventory>()
        internal var nativeSlots: List<Slot>? = null
        internal var nativeCoordinates: List<Triple<Int, Int, Int>>? = null
        internal var epoch = 0L
        internal var owner: ServerPlayer? = null
        internal var stockEstablished = false
        internal var revision = 0L
        internal var observedStock: CarriedStockSnapshot? = null
        internal var sentStockRevision = -1L
        internal var lastIntentSequence = 0L
        internal var operationCandidates: List<Slot>? = null
        internal var transientHost: AbstractContainerMenu? = null
        internal var closed = false
        internal var intentDispatch = false
        internal val invalidations = mutableListOf<State>()
        internal var operationDepth = 0
        internal var resetAfterOperation = false
        internal var authorized = false
        internal var pendingRestoreBatch: PendingRestoreBatch? = null
        internal var restoreIntents: PlayerRestoreIntents? = null

        internal fun startEpoch(value: Long) {
            check(epoch == 0L || banks.isEmpty())
            epoch = value
            revision = 0
            lastIntentSequence = 0
            observedStock = null
            sentStockRevision = -1
            stockEstablished = false
            invalidations.clear()
        }

        internal fun endEpoch() {
            epoch = 0
            lastIntentSequence = 0
            observedStock = null
            sentStockRevision = -1
            invalidations.clear()
            owner = null
            stockEstablished = false
        }
    }

    /** One owner per real player inventory. It survives menu stages, never their authority. */
    internal class PlayerRestoreIntents {
        var lastRequestId = 0L
        val restoreTickets = linkedMapOf<Long, RestoreTicket>()
        var retired = false
        var loading = false
        var savedCatalog: List<SavedSourceKey>? = null
        val frozenSources = linkedMapOf<Int, FrozenSourceGuard>()
    }

    internal data class PendingRestoreBatch(val requestId: Long, val tokens: List<Long>)
    internal data class SavedSourceKey(val slot: Int, val kind: CarriedKind, val scope: RestoreScope)

    internal class RestoreTicket(val player: ServerPlayer, val sourceInventoryIndex: Int, val sourceStack: ItemStack,
                                 val previousToken: Long, val kind: CarriedKind, var expected: Tag, var eligible: Boolean,
                                 val grantMenu: AbstractContainerMenu? = null, val grantEpoch: Long = 0,
                                 val scope: RestoreScope = grantMenu?.let { scope(it) } ?: RestoreScope.BACKPACK) {
        constructor(session: BankSession) : this(session.player, session.sourceInventoryIndex, session.sourceStack,
            session.token, session.kind, session.sourceStack.save(session.player.registryAccess()), false, session.menu, session.epoch)
        val grantContainerId = grantMenu?.containerId ?: -1
        val sourceCount = sourceStack.count
        val order = if (previousToken < 0) -previousToken else previousToken
        var shulkerContents = sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
    }

    /** One stable bank per independent source. Its menu owns authorization and operation lifetime. */
    class CarriedContainerInventory internal constructor(private val access: CarriedMenuSession, internal val bankId: Int) : Container {
        internal var session: BankSession? = null
        internal var slots: List<Slot> = emptyList()
        internal var clientKind: CarriedKind? = null
        internal var clientToken = 0L
        internal val kind get() = (session ?: finishing)?.kind ?: clientKind
        internal var finishing: BankSession? = null
        internal val usable get() = session?.ready == true || finishing?.ready == true && access.authorized && access.operationDepth > 0 || clientKind != null
        private var backing: Container? = null
        internal val stockIdentity: Any get() = backing ?: this
        private var loading = false

        internal fun initializeClient() {
            if (backing == null) backing = SimpleContainer(SLOT_COUNT)
        }

        internal fun releaseClient() {
            clientKind = null
            clientToken = 0
            slots = emptyList()
            bindSession(null)
        }

        internal fun bindSession(next: BankSession?) {
            loading = true
            try {
                session = next
                finishing = null
                backing = when {
                    next == null || !next.ready -> null
                    next.kind == CarriedKind.ENDER -> next.player.enderChestInventory
                    else -> SimpleContainer(SLOT_COUNT).also { inventory ->
                        for (i in 0 until minOf(SLOT_COUNT, next.shulkerContents.slots))
                            inventory.setItem(i, next.shulkerContents.getStackInSlot(i).copy())
                    }
                }
            } finally {
                loading = false
            }
        }

        override fun getContainerSize() = SLOT_COUNT
        override fun getItem(index: Int): ItemStack = backing?.getItem(index) ?: ItemStack.EMPTY
        override fun removeItem(index: Int, amount: Int): ItemStack =
            (backing?.removeItem(index, amount) ?: ItemStack.EMPTY).also { setChanged() }
        override fun removeItemNoUpdate(index: Int): ItemStack =
            backing?.removeItemNoUpdate(index) ?: ItemStack.EMPTY
        override fun setItem(index: Int, stack: ItemStack) {
            backing?.setItem(index, stack)
            setChanged()
        }
        override fun isEmpty(): Boolean = backing?.isEmpty ?: true
        override fun stillValid(player: Player) = usable
        override fun clearContent() {
            backing?.clearContent()
            setChanged()
        }
        override fun setChanged() {
            if (!loading) {
                backing?.setChanged()
                session?.takeIf { it.ready && it.kind == CarriedKind.SHULKER }?.saveShulkerContents(this)
            }
        }
    }

    internal class BankSession(val player: ServerPlayer, val menu: AbstractContainerMenu, val bankId: Int, val sourceInventoryIndex: Int, val sourceStack: ItemStack, val token: Long,
                               val kind: CarriedKind,
                                var ready: Boolean = false) {
        val sourceSlot: Slot = player.inventoryMenu.slots.first { it.container === player.inventory && it.containerSlot == sourceInventoryIndex }
        val sourceCount = sourceStack.count
        val epoch = controller(menu).epoch
        var closeStatus = 5
        var batchRequestId = 0L
        var shulkerContents: ItemContainerContents = if (kind == CarriedKind.SHULKER)
            sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) else ItemContainerContents.EMPTY
            private set

        fun saveShulkerContents(bank: CarriedContainerInventory) {
            if (!valid(this)) {
                revoke(menu, this)
                return
            }
            // Select before changing CONTAINER: either layout's existing intent must still
            // describe this exact legal source, not merely share a slot/type with this access.
            val tickets = restoreSources[sourceStack]?.filter {
                    it.player === player && (it.previousToken == token || it.eligible) && it.sourceInventoryIndex == sourceInventoryIndex &&
                        it.sourceStack === sourceStack && it.kind == kind && it.sourceCount == sourceCount &&
                        valid(it) && it.expected == sourceStack.save(player.registryAccess())
                } ?: emptyList()
            val items = NonNullList.withSize(SLOT_COUNT, ItemStack.EMPTY)
            for (i in 0 until SLOT_COUNT) items[i] = bank.getItem(i).copy()
            shulkerContents = ItemContainerContents.fromItems(items)
            sourceStack.set(DataComponents.CONTAINER, shulkerContents)
            tickets.forEach {
                it.expected = sourceStack.save(player.registryAccess())
                it.shulkerContents = shulkerContents
            }
            if (tickets.isNotEmpty()) writePersistedRecord(player)
            player.inventory.setItem(sourceInventoryIndex, sourceStack)
        }
    }
}

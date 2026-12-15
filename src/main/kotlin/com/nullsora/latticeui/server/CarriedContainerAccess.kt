package com.nullsora.latticeui.server

import com.nullsora.latticeui.api.server.carried.ServerSourceProof

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.server.carried.ServerCarriedCommandAccess
import com.nullsora.latticeui.api.server.carried.ServerCarriedSource
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlotProvider
import com.nullsora.latticeui.server.carried.DynamicModuleInventory
import com.nullsora.latticeui.server.carried.ExtensionAuthority
import com.nullsora.latticeui.server.carried.HostStage
import com.nullsora.latticeui.server.carried.NativeClickSettlement
import com.nullsora.latticeui.server.carried.NativeInventoryPort
import com.nullsora.latticeui.server.carried.ServerReplyPort
import com.nullsora.latticeui.server.carried.enabled
import com.nullsora.latticeui.shared.actions.CarriedStockSnapshot
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupStock
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedDescriptor
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.LocatedSource
import com.nullsora.latticeui.shared.carried.RestoreScope
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_RESOURCE_LENGTH
import com.nullsora.latticeui.shared.carried.carriedDynamicGroup
import com.nullsora.latticeui.shared.carried.CARRIED_DYNAMIC_PREFIX
import com.nullsora.latticeui.shared.menu.CarriedContainerSlots
import com.nullsora.latticeui.shared.menu.FrozenSourceCarrier
import com.nullsora.latticeui.shared.menu.MenuBank
import com.nullsora.latticeui.shared.menu.MenuState
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.Container
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ItemContainerContents
import java.util.concurrent.atomic.AtomicLong
import java.util.IdentityHashMap
import java.util.Collections
import java.lang.ref.WeakReference

/** Access is bound to the exact native host menu; vanilla owns that menu's only cursor. */
object CarriedContainerAccess {
    internal lateinit var nativeInventory: NativeInventoryPort
        private set
    @JvmStatic fun installNativeInventory(port: NativeInventoryPort) { nativeInventory = port }
    const val RESTORE_DATA_KEY = "latticeui:restore"
    private const val RESTORE_DATA_VERSION = 4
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

    internal fun scope(menu: AbstractContainerMenu) = if (menu is InventoryMenu) RestoreScope.BACKPACK else RestoreScope.SHARED_OVERLAY

    private fun registerTicket(ticket: RestoreTicket): Boolean {
        ticket.watch = watchSource(ticket.player, ticket.source, ticket.sourceStack) ?: return false
        restore(ticket.player).restoreTickets[ticket.previousToken] = ticket
        restoreSources.getOrPut(ticket.sourceStack) { mutableListOf() }.add(ticket)
        return true
    }

    private fun watchSource(player: ServerPlayer, address: SourceAddress, stack: ItemStack): AutoCloseable? {
        var changed = false
        val owner = WeakReference(player)
        val watch = CarriedLocations.watch(player, address, stack) {
            changed = true
            owner.get()?.let { beforeSourceChange(it, address) }
        }
        if (changed || CarriedLocations.resolve(player, address)?.stack !== stack) {
            CarriedLocations.unwatch(watch)
            return null
        }
        return watch
    }

    @JvmStatic fun beforeSourceCountChange(stack: ItemStack, count: Int) {
        if (count == stack.count) return
        ServerSourceProof.changing(stack)
        restoreSources[stack]?.toList()?.forEach { ticket ->
            val access = restore(ticket.player)
            forgetCatalogSource(access, ticket.source, ticket.scope)
            removeTicket(access, ticket.previousToken)
        }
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
                nativeInventory.resetQuickCraft(menu)
            }
        }
    }

    private fun endManaged(menu: AbstractContainerMenu, normal: Boolean = true, nativeMenuClosed: Boolean = true) {
        val access = controller(menu)
        val stage = access.commandHost
        access.commandHost = null
        val retiring = if (nativeMenuClosed) access.menuLifetime.also { access.menuLifetime = null } else null
        val release = stage?.lifetime?.retire(normal && stage.player.isAlive &&
            !stage.player.isRemoved && !stage.player.hasDisconnected())
        val settle = retiring?.retire(normal)
        access.endEpoch()
        // InventoryMenu is reused even when only native cells were enrolled in a drag.
        if (access.operationDepth == 0) nativeInventory.resetQuickCraft(menu)
        else access.resetAfterOperation = true
        release?.let(access.actions::afterAction)
        settle?.let(access.actions::afterAction)
    }

    internal fun controller(menu: AbstractContainerMenu): CarriedMenuSession {
        val shared = (menu as CarriedContainerSlots).`latticeui$carriedAccess`()
        return shared.authority as? CarriedMenuSession ?: CarriedMenuSession(shared).also { shared.authority = it }
    }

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
    internal fun cancelRestore(player: ServerPlayer, requestId: Long, target: RestoreScope): Boolean {
        val intents = restore(player)
        if (intents.loading || intents.retired || !player.isAlive || player.isRemoved || player.hasDisconnected() ||
            player.server.playerList.getPlayer(player.uuid) !== player || !acceptRequest(player, requestId)) return false
        intents.savedCatalog = intents.savedCatalog?.filter { it.scope != target }
        intents.deferredSources.keys.removeIf { it.scope == target }
        val hosts = listOfNotNull(player.inventoryMenu, controller(player.inventoryMenu).transientHost,
            player.containerMenu.takeIf(::supportsMenu)).distinct()
        hosts.filter { scope(it) == target && controller(it).owner === player }.forEach { menu ->
            cancelRestoreBatch(menu)
            controller(menu).banks.values.mapNotNull { it.session }.filter { it.player === player }
                .forEach { revoke(menu, it) }
        }
        discardTickets(intents) { it.scope == target }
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
        if (!access.nativeTableGuarded) {
            access.nativeTableGuarded = nativeInventory.guardSlotTable(menu) {
                // The Menu shape qualifies a host, not a source address. A structural edit
                // retires its grants before that shape changes, even if later restored.
                cancelRestoreBatch(menu)
                access.banks.values.mapNotNull { it.session }.forEach { revoke(menu, it) }
                clearDynamicSlots(menu, access)
            }
        }
    }

    /** Validate the original host table without moving/replacing slots or assuming player-tail shape. */
    @JvmStatic fun hasNativeShape(menu: AbstractContainerMenu): Boolean {
        if (!supportsMenu(menu)) return false
        pinNativeSlots(menu)
        val access = controller(menu)
        val original = access.nativeSlots ?: return false
        return access.nativeTableGuarded && (menu !is InventoryMenu || original.size == VANILLA_INVENTORY_SLOT_COUNT) &&
            menu.slots.size == original.size && original.indices.all {
            menu.slots[it] === original[it] && Triple(original[it].index, original[it].x, original[it].y) == access.nativeCoordinates!![it]
        }
    }

    /** Reserved banks hold only source proof. Ready/accepted client grants allocate real Slots. */
    @JvmStatic fun ensureSlots(menu: AbstractContainerMenu): Boolean {
        if (!supportsMenu(menu)) return false
        val access = controller(menu)
        pinNativeSlots(menu)
        access.banks.values.filter { it.session?.ready == true && it.kind != CarriedKind.EXTENSION }.forEach { bank ->
            if (bank.slots.isEmpty()) bank.slots = nativeInventory.slots(bank, { bank.kind }, { bank.usable },
                nativeSlotCount(menu) + bank.bankId * SLOT_COUNT)
        }
        return access.banks.values.any { it.slots.isNotEmpty() }
    }

    private fun nativeSlot(menu: AbstractContainerMenu, slot: Int): Boolean = slot < nativeSlotCount(menu)

    @JvmStatic fun externalSlots(menu: AbstractContainerMenu): List<Slot> =
        controller(menu).banks.values.filter { it.session?.ready == true }.flatMap { it.slots }

    @JvmStatic fun interactionSlot(menu: AbstractContainerMenu, index: Int): Slot? =
        if (index < 0) null else if (index < nativeSlotCount(menu)) menu.slots.getOrNull(index)
        else controller(menu).banks[(index - nativeSlotCount(menu)) / SLOT_COUNT]
            ?.takeIf { it.session?.ready == true }
            ?.slots?.getOrNull((index - nativeSlotCount(menu)) % SLOT_COUNT)

    @JvmStatic fun authorizedOperationActive(menu: AbstractContainerMenu): Boolean =
        controller(menu).authorized && controller(menu).operationDepth > 0

    /** Declaration-owner inspection only; never execute a fake native click to probe permission. */
    @JvmStatic fun hasStandardClickPolicy(menu: AbstractContainerMenu): Boolean =
        menu.javaClass.getMethod("clicked", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, ClickType::class.java, Player::class.java)
            .declaringClass == AbstractContainerMenu::class.java

    // A mode change ends the host, not the player's watched source references.
    private fun mayRetainSource(player: ServerPlayer): Boolean =
        restore(player).let { !it.loading && !it.retired } &&
            player.isAlive && !player.isRemoved && !player.hasDisconnected()

    internal fun allowsAccessMode(player: ServerPlayer): Boolean = !player.isSpectator && !player.gameMode.isCreative

    private fun mayAccess(player: ServerPlayer): Boolean = allowsAccessMode(player) && mayRetainSource(player)

    private fun mayInteract(player: ServerPlayer, menu: AbstractContainerMenu): Boolean =
        mayAccess(player) && supportsMenu(menu) && !controller(menu).closed &&
            player.containerMenu === menu && menu.stillValid(player) && hasNativeShape(menu) && player.containerMenu === menu

    internal fun expandDynamicSlots(player: ServerPlayer, menu: AbstractContainerMenu, host: LayoutKind,
                                    module: String, provider: ServerModuleSlotProvider): Boolean {
        if (!mayInteract(player, menu) || !canReserve(player, menu)) return false
        val access = controller(menu)
        if (!access.dynamic.expand(module, player, host, provider)) return false
        if (access.epoch == 0L) access.startEpoch(nextToken.incrementAndGet())
        access.owner = player
        access.stockEstablished = true
        access.revision++
        resetDynamicDrag(menu, access)
        return true
    }

    internal fun collapseDynamicSlots(menu: AbstractContainerMenu, module: String) {
        val access = controller(menu)
        if (!access.dynamic.collapse(module)) return
        access.revision++
        resetDynamicDrag(menu, access)
    }

    private fun clearDynamicSlots(menu: AbstractContainerMenu, access: CarriedMenuSession) {
        if (!access.dynamic.clear()) return
        access.revision++
        resetDynamicDrag(menu, access)
    }

    internal fun observeDynamicSlots(player: ServerPlayer, menu: AbstractContainerMenu, access: CarriedMenuSession,
                                     cursor: ItemStack): List<DynamicSlotGroupStock> {
        if (access.operationDepth != 0) return access.observedStock?.dynamicGroups.orEmpty()
        val (invalidated, stock) = access.dynamic.refresh(player, cursor)
        if (invalidated) {
            access.revision++
            resetDynamicDrag(menu, access)
        }
        return stock
    }

    private fun resetDynamicDrag(menu: AbstractContainerMenu, access: CarriedMenuSession) {
        if (access.operationDepth == 0) nativeInventory.resetQuickCraft(menu)
        else access.resetAfterOperation = true
    }

    /** The address is only a locator; zero is denial. */
    @JvmStatic fun open(player: ServerPlayer, source: SourceAddress): Long {
        val token = prepareOpen(player, source)
        return if (ready(player, token)) token else 0
    }

    /** Open only reserves the source and token. It does not allocate bank Slots. */
    fun prepareOpen(player: ServerPlayer, source: SourceAddress): Long {
        val menu = player.containerMenu
        check(player)
        if (!mayInteract(player, menu) || !canReserve(player, menu)) return 0
        val located = CarriedLocations.resolve(player, source) ?: return 0
        supersedeRestoreSource(player, menu, located)
        return reserveOpen(player, menu, located)
    }

    private fun canReserve(player: ServerPlayer, menu: AbstractContainerMenu): Boolean {
        if (player.containerMenu !== menu || !mayAccess(player)) return false
        val access = controller(menu)
        return !access.closed && access.operationDepth == 0 && (access.epoch == 0L || access.owner === player)
    }

    /** Called after host qualification. Re-resolve after any restore supersession effects. */
    internal fun reserveOpen(player: ServerPlayer, menu: AbstractContainerMenu, expected: LocatedSource,
                             expectedFamily: ResourceLocation? = null): Long {
        if (!canReserve(player, menu)) return 0
        val located = CarriedLocations.resolve(player, expected.address) ?: return 0
        if (located.stack !== expected.stack) return 0
        val access = controller(menu)
        val source = located.address
        val sourceStack = located.stack
        if (restore(player).deferredSources.keys.any { it.source == source } ||
            CarriedLocations.isAwaitingRestore(player, source)) return 0
        val kind = CarriedKind.of(sourceStack) ?: CarriedKind.EXTENSION
        if (!kind.enabled() || kind != CarriedKind.EXTENSION && (expectedFamily != null || !kind.acceptsSource(source, sourceStack)) ||
            sourceInUse(menu, located, kind)) return 0
        val bankId = (0 until MAX_CARRIED_BANKS).firstOrNull { it !in access.banks } ?: return 0
        val candidate = sourceContext(player, menu, located, scope(menu)) {
            canReserve(player, menu) && mayInteract(player, menu)
        }
        val extension = if (kind == CarriedKind.EXTENSION)
            ExtensionAuthority.qualify(candidate, expectedFamily) ?: return 0 else null
        val identity = if (extension == null) null else extension.identity(candidate) ?: return 0
        if (extension != null && stockInUse(player, extension.descriptor.family, identity?.value)) return 0
        val watch = watchSource(player, source, sourceStack) ?: return 0
        if (!canReserve(player, menu) || !mayInteract(player, menu) || bankId in access.banks || sourceInUse(menu, located, kind) ||
            extension != null && stockInUse(player, extension.descriptor.family, identity?.value)) {
            CarriedLocations.unwatch(watch)
            return 0
        }
        val bank = CarriedContainerInventory(access, bankId)
        if (access.epoch == 0L) access.startEpoch(nextToken.incrementAndGet())
        access.owner = player
        val session = BankSession(player, menu, bank.bankId, source, sourceStack, nextToken.incrementAndGet(), kind,
            extension, watch, identity?.value)
        access.banks[bankId] = bank
        if (menu !is InventoryMenu) {
            controller(player.inventoryMenu).transientHost = menu
        }
        bank.session = session
        sessionSources[sourceStack] = session
        return session.token
    }

    private fun stockInUse(player: ServerPlayer, family: ResourceLocation, identity: Any?, except: BankSession? = null): Boolean =
        identity != null && synchronized(sessionSources) {
            sessionSources.values.any {
                it !== except && it.player.server === player.server && it.descriptor?.family == family && it.inventoryIdentity == identity
            }
        }

    private fun sourceContext(player: ServerPlayer, menu: AbstractContainerMenu, source: LocatedSource,
                              scope: RestoreScope, live: () -> Boolean): ServerCarriedSource {
        val count = source.stack.count
        val connection = player.connection
        val host = if (scope == RestoreScope.BACKPACK) LayoutKind.BACKPACK else LayoutKind.SHARED_OVERLAY
        return ServerCarriedSource(player, source.address, source.stack, host, menu) {
            player.server.isSameThread && player.connection === connection && player.containerMenu === menu &&
                !source.stack.isEmpty && source.stack.count == count &&
                CarriedLocations.resolve(player, source.address)?.stack === source.stack && live()
        }
    }

    private fun sourceContext(session: BankSession, ownsLease: () -> Boolean = { true }) =
        sourceContext(session.player, session.menu, LocatedSource(session.source, session.sourceStack), scope(session.menu)) {
            ownsLease() && resolveSessionSource(session) != null
        }

    internal fun sourceInUse(menu: AbstractContainerMenu, source: LocatedSource, kind: CarriedKind): Boolean =
        sessionSources.containsKey(source.stack) || controller(menu).banks.values.any { bank ->
            (bank.session ?: bank.finishing)?.let {
                it.source == source.address || it.sourceStack === source.stack || kind == CarriedKind.ENDER && it.kind == kind
            } == true
        }

    /** A Ready is useful only for this player's current pending source and token. */
    fun ready(player: ServerPlayer, token: Long): Boolean = readySession(player, token, 0)

    private fun readySession(player: ServerPlayer, token: Long, batchRequestId: Long): Boolean {
        val menu = player.containerMenu
        if (!supportsMenu(menu)) return false
        val access = controller(menu)
        val bank = access.banks.values.firstOrNull { it.session?.token == token } ?: return false
        val session = bank.session ?: return false
        if (access.operationDepth != 0 || access.actions.executing || token == 0L || session.token != token ||
            session.player !== player || session.ready || session.preparing ||
            session.batchRequestId != batchRequestId) return false
        if (!valid(session)) {
            revoke(menu, session)
            return false
        }
        val extension = session.extension
        if (extension != null) {
            val source = sourceContext(session)
            val before = extension.identity(source)
            if (before == null || session.inventoryIdentity != null && session.inventoryIdentity != before.value ||
                stockInUse(player, extension.descriptor.family, before.value, session)) {
                revoke(menu, session)
                return false
            }
            val tickets = extensionTickets(session)
            session.preparing = true
            beginOperation(menu)
            val prepared = try {
                extension.prepare(source)
            } finally {
                session.preparing = false
                endOperation(menu)
            }
            val after = if (prepared) extension.identity(source) else null
            if (after == null || before.value != null && before.value != after.value ||
                stockInUse(player, extension.descriptor.family, after.value, session)) {
                revoke(menu, session)
                return false
            }
            session.inventoryIdentity = after.value
            if (extension.view(source)?.descriptor != extension.descriptor.presentation || !source.isCurrent()) {
                revoke(menu, session)
                return false
            }
            refreshExtensionTickets(session, tickets)
            session.ready = true
            access.dynamic.expandCarried(token, player, source.host, extension.descriptor.family) {
                val current = sourceContext(session)
                val observed = extension.identity(current)
                if (observed != null && observed.value == session.inventoryIdentity) extension.view(current) else null
            }
        } else {
            session.ready = true
            bank.bindSession(session)
            if (!ensureSlots(menu)) {
                revoke(menu, session)
                return false
            }
        }
        access.revision++
        access.stockEstablished = true
        if (!registerTicket(RestoreTicket(session))) {
            revoke(menu, session)
            return false
        }
        session.restoreOrigin = null
        writePersistedRecord(player)
        return true
    }

    data class Access(val token: Long, val bankId: Int, val source: SourceAddress, val kind: CarriedKind, val ready: Boolean,
                      val menu: AbstractContainerMenu, val descriptor: CarriedDescriptor? = null) {
        val containerId: Int get() = menu.containerId
        val firstSlot: Int get() = nativeSlotCount(menu) + bankId * SLOT_COUNT
    }

    @JvmStatic fun accesses(player: ServerPlayer): List<Access> {
        check(player)
        if (!supportsMenu(player.containerMenu)) return emptyList()
        return controller(player.containerMenu).banks.values.mapNotNull { it.session?.let { session ->
            Access(session.token, session.bankId, session.source, session.kind, session.ready, session.menu, session.descriptor)
        } }
    }

    internal fun acceptsEpoch(player: ServerPlayer, containerId: Int, epoch: Long): Boolean {
        val menu = player.containerMenu
        if (epoch <= 0 || !supportsMenu(menu) || menu.containerId != containerId) return false
        val access = controller(menu)
        return access.epoch == epoch && access.owner === player && mayInteract(player, menu) &&
            (access.commandHost?.let {
                it.player === player && it.menu === menu && it.connection === player.connection &&
                    player.server.playerList.getPlayer(player.uuid) === player
            } ?: true)
    }

    internal fun acceptsAccessRequest(player: ServerPlayer, containerId: Int, epoch: Long): Boolean {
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
        invalidations.forEach { ServerReplyPort.current.send(player, it) }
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

    /** A ticket is consumed once even if revalidation fails; only its server-owned address is used. */
    private fun prepareScopedRestore(player: ServerPlayer, menu: AbstractContainerMenu, previousToken: Long): Long {
        val intents = restore(player)
        if (intents.restoreTickets[previousToken]?.scope != scope(menu) || !canReserve(player, menu)) return 0
        val ticket = removeTicket(intents, previousToken) ?: return 0
        if (!ticket.eligible) return 0
        val source = CarriedLocations.resolve(player, ticket.source) ?: return 0
        if (!validSource(ticket, source)) return 0
        return reserveOpen(player, menu, source, ticket.extensionFamily)
    }

    internal fun prepareSavedRestoreBatch(player: ServerPlayer, requestId: Long): List<CarriedAccessModel.SavedRestoreResult> {
        val menu = player.containerMenu
        val access = controller(menu)
        val intents = restore(player)
        val currentScope = scope(menu)
        val candidates = (intents.savedCatalog.orEmpty().filter { it.scope == currentScope } +
            intents.restoreTickets.values.filter { it.eligible && it.scope == currentScope }
                .sortedBy { it.order }.map { SavedSourceKey(it.source, it.kind, it.scope, it.extensionFamily) })
            .filterNot { it in intents.deferredSources }.distinctBy { it.source }.take(MAX_CARRIED_BANKS)
        intents.savedCatalog = intents.savedCatalog?.filter { it.scope != currentScope || it in intents.deferredSources }
        val results = candidates.map { key ->
            val ticket = intents.restoreTickets.values.firstOrNull {
                it.eligible && it.scope == currentScope && it.source == key.source && it.kind == key.kind &&
                    it.extensionFamily == key.family
            }
            val token = if (ticket == null) 0L else prepareScopedRestore(player, menu, ticket.previousToken)
            val session = access.banks.values.firstOrNull { it.session?.token == token }?.session
            session?.batchRequestId = requestId
            session?.restoreOrigin = ticket
            CarriedAccessModel.SavedRestoreResult(key.source, token, if (token > 0) 0 else 4,
                key.kind, session?.bankId ?: -1, session?.descriptor)
        }
        access.pendingRestoreBatch = PendingRestoreBatch(requestId, results.map { it.token }.filter { it > 0 })
        return results
    }

    /** A matching Ready consumes the whole phase, including an empty/partial accepted subset.
     * Unknown IDs never touch unrelated or newer authority. No per-request history is retained. */
    internal fun readyBatch(player: ServerPlayer, requestId: Long, tokens: List<Long>): Boolean {
        val menu = player.containerMenu
        val access = controller(menu)
        val batch = access.pendingRestoreBatch?.takeIf { it.requestId == requestId } ?: return false
        access.pendingRestoreBatch = null
        val legal = tokens.size <= MAX_CARRIED_BANKS && tokens.all { it > 0 && it in batch.tokens } &&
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
        if (access.creativeBaseline != 0L) access.baselineDirty = true
        CarriedLocations.unwatch(ticket.watch)
        ticket.watch = null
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

    private fun forgetCatalogSource(access: PlayerRestoreIntents, source: SourceAddress, scope: RestoreScope? = null) {
        access.savedCatalog = access.savedCatalog?.filterNot { it.source == source && (scope == null || it.scope == scope) }
    }

    /** Explicit Open supersedes history only in the current host's layout namespace. */
    internal fun supersedeRestoreSource(player: ServerPlayer, menu: AbstractContainerMenu, source: LocatedSource) {
        val currentScope = scope(menu)
        val stack = source.stack
        val access = restore(player)
        val ender = CarriedKind.of(stack) == CarriedKind.ENDER
        access.savedCatalog = access.savedCatalog?.filterNot {
            it !in access.deferredSources && it.scope == currentScope &&
                (it.source == source.address || ender && it.kind == CarriedKind.ENDER)
        }
        discardTickets(access) {
            it.scope == currentScope && it.eligible &&
                (it.source == source.address || it.sourceStack === stack || ender && it.kind == CarriedKind.ENDER)
        }
    }

    @JvmStatic fun closeMenu(menu: InventoryMenu) = endInventoryStage(menu, nativeMenuClosed = true)

    private fun endInventoryStage(menu: InventoryMenu, nativeMenuClosed: Boolean) {
        val access = controller(menu)
        access.dynamic.clear() // Revoke the lease before any carried-close callbacks, even though this Menu is reused.
        cancelRestoreBatch(menu)
        access.banks.values.mapNotNull { it.session }.forEach {
            val retain = it.ready && mayRetainSource(it.player) && hasNativeShape(menu) && validSource(it)
            if (retain) restore(it.player).restoreTickets[it.token]?.eligible = true
            revoke(menu, it, retain = retain)
        }
        endManaged(menu, nativeMenuClosed = nativeMenuClosed)
    }

    @JvmStatic fun closeNativeMenu(player: ServerPlayer) {
        // Player.remove marks the entity removed BEFORE InventoryMenu.removed (also alive End respawns).
        if (!player.isAlive || player.isRemoved || player.hasDisconnected()) clearPlayer(player)
        else closeMenu(player.inventoryMenu)
    }

    /** Client presentation ended, not necessarily the actual native Menu. Revoke its H/E,
     * but keep watching this Menu for a later real close/replacement. Never clean its cursor. */
    internal fun retireClientHost(player: ServerPlayer, menu: AbstractContainerMenu) {
        endHostStage(player, menu, nativeMenuClosed = false)
    }

    /** Native Menu close retains that layout's displayed intent; vanilla cleans its cursor next. */
    @JvmStatic fun closeHostMenu(player: ServerPlayer, menu: AbstractContainerMenu) {
        endHostStage(player, menu, nativeMenuClosed = true)
    }

    private fun endHostStage(player: ServerPlayer, menu: AbstractContainerMenu, nativeMenuClosed: Boolean) {
        if (menu is InventoryMenu) {
            if (nativeMenuClosed) closeNativeMenu(player) else endInventoryStage(menu, nativeMenuClosed = false)
            return
        }
        if (!supportsMenu(menu)) return
        val access = controller(menu)
        if (access.owner != null && access.owner !== player) return
        access.dynamic.clear()
        cancelRestoreBatch(menu)
        access.banks.values.mapNotNull { it.session }.filter { it.player === player }.forEach {
            val retain = it.ready && mayRetainSource(player) && hasNativeShape(menu) && validSource(it)
            if (retain) restore(player).restoreTickets[it.token]?.eligible = true
            revoke(menu, it, retain = retain)
        }
        if (nativeMenuClosed) access.closed = true
        endManaged(menu, nativeMenuClosed = nativeMenuClosed)
        if (nativeMenuClosed && controller(player.inventoryMenu).transientHost === menu)
            controller(player.inventoryMenu).transientHost = null
    }

    /** Lifecycle handoff freezes preferences, not old authority or old object references. */
    @JvmStatic fun clearPlayer(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        access.dynamic.clear()
        access.transientHost?.let { controller(it).dynamic.clear() }
        val intents = restore(player)
        if (!intents.retired) {
            settleDeferredRestore(player, deadline = true)
            persistIntents(player, handoff = true)
        }
        intents.retired = true
        bindFrozenSources(player)
        intents.savedCatalog = null
        liveSessions(player).forEach { revoke(it.menu, it) }
        access.transientHost?.let {
            controller(it).closed = true
            endManaged(it, normal = false)
        }
        access.transientHost = null
        cancelRestoreBatch(player.inventoryMenu)
        discardTickets(intents) { true }
        endManaged(player.inventoryMenu, normal = false)
    }

    private fun revoke(menu: AbstractContainerMenu, session: BankSession, status: Int = 5, retain: Boolean = false) {
        val access = controller(menu)
        val bank = access.banks[session.bankId] ?: return
        if (bank.session !== session) return
        if (session.extension == null) sessionSources.remove(session.sourceStack)
        session.closeStatus = status
        bank.session = null
        bank.finishing = session
        CarriedLocations.unwatch(session.watch)
        if (session.extension != null) access.dynamic.collapse(carriedDynamicGroup(session.token))
        if (!retain) removeTicket(restore(session.player), session.token)
        // Revoke authority now, but keep the backing until the active native operation
        // settles. Keeping it alive is not permission for a later collect extraction.
        if (access.operationDepth == 0) finishClose(menu, session)
    }

    private fun finishClose(menu: AbstractContainerMenu, session: BankSession) {
        val access = controller(menu)
        val bank = access.banks[session.bankId] ?: return
        if (bank.finishing !== session) return
        if (session.extension != null) sessionSources.remove(session.sourceStack)
        bank.bindSession(null)
        bank.slots = emptyList()
        access.banks.remove(session.bankId)
        access.revision++
        // If invalidation interrupts a native drag, reset its private quick-craft phase
        // without touching the cursor or a slot. Otherwise the first later vanilla click
        // merely resets the server drag while the client predicts a real inventory action.
        nativeInventory.resetQuickCraft(menu)
        access.invalidations += State(0, session.token, session.source, session.closeStatus, session.kind,
            session.bankId, menu.containerId, session.epoch, session.descriptor)
        access.stockEstablished = true
    }

    @JvmStatic fun gameModeChanged(player: ServerPlayer) {
        val access = controller(player.inventoryMenu).restoreIntents ?: return
        if (!allowsAccessMode(player)) check(player)
        updateCreativeBaseline(player, access)
    }

    /** Respawn packets replace the client's InventoryMenu even for a dimension transfer. */
    internal fun creativeInventoryReplaced(player: ServerPlayer) {
        if (!player.gameMode.isCreative) return
        val access = controller(player.inventoryMenu).restoreIntents ?: return
        access.creativeBaseline = 0L
        updateCreativeBaseline(player, access)
    }

    /** Only the native slots that would echo a watched source on listener attachment.
     * No client-side layout record is needed, including on a creative login. */
    private fun updateCreativeBaseline(player: ServerPlayer, access: PlayerRestoreIntents) {
        access.baselineDirty = false
        var mask = 0L
        if (player.gameMode.isCreative && !access.retired && access.restoreTickets.isNotEmpty()) {
            for (slot in player.inventoryMenu.slots) {
                if (slot.index !in 5 until VANILLA_INVENTORY_SLOT_COUNT || slot.container !== player.inventory) continue
                val stack = slot.item
                if (!stack.isEmpty && access.restoreTickets.values.any { it.eligible && it.sourceStack === stack })
                    mask = mask or (1L shl slot.index)
            }
        }
        if (access.creativeBaseline == mask) return
        access.creativeBaseline = mask
        ServerReplyPort.current.send(player, CarriedAccessModel.CreativeBaseline(mask))
    }

    @JvmStatic fun check(player: ServerPlayer) {
        val access = restore(player)
        if (access.loading) return
        if (access.retired) {
            settleDeferredRestore(player, deadline = false)
            pruneFrozen(player)
            return
        }
        if (!player.isAlive || player.isRemoved || player.hasDisconnected()) {
            clearPlayer(player)
            pruneFrozen(player)
            return
        }
        settleDeferredRestore(player, deadline = false)
        val inventoryAccess = controller(player.inventoryMenu)
        if (player.containerMenu !== player.inventoryMenu && (inventoryAccess.epoch > 0 || inventoryAccess.menuLifetime != null) && inventoryAccess.operationDepth == 0)
            closeMenu(player.inventoryMenu)
        inventoryAccess.transientHost?.takeIf { it !== player.containerMenu }?.let { closeHostMenu(player, it) }
        access.restoreTickets.values.filterNot(::valid).forEach { ticket ->
            // A live proof that becomes invalid is cancelled, not a handoff mismatch to report.
            forgetCatalogSource(access, ticket.source, ticket.scope)
            removeTicket(access, ticket.previousToken)
        }
        if (!allowsAccessMode(player)) suspendHost(player)
        liveSessions(player).forEach {
            if (!valid(it)) revoke(it.menu, it)
        }
        val menu = player.containerMenu
        if (supportsMenu(menu)) {
            val current = controller(menu)
            if (current.owner === player && current.dynamic.hasExpansions && !mayInteract(player, menu))
                clearDynamicSlots(menu, current)
        }
        if (access.archiveDirty) writePersistedRecord(player)
        if (access.baselineDirty) updateCreativeBaseline(player, access)
    }

    private fun suspendHost(player: ServerPlayer) {
        val menu = player.containerMenu
        if (!supportsMenu(menu)) return
        val current = controller(menu)
        if (current.owner !== player && current.commandHost?.player !== player) return
        // A mode switch between SavedRestore and BatchReady interrupts an existing
        // intent, unlike a pending manual Open. Its session has guarded the same stack
        // since the ticket was consumed. Never promote a new or invalid source here.
        current.banks.values.mapNotNull { it.session?.restoreOrigin }.forEach { ticket ->
            if (valid(ticket) && registerTicket(ticket)) restore(player).archiveDirty = true
        }
        retireClientHost(player, menu)
    }

    /** Called by a guarded provider on its actual backing write, while the old reference is still installed. */
    @JvmStatic fun beforeSourceWrite(player: ServerPlayer, source: SourceAddress, replacement: ItemStack) {
        val menu = player.inventoryMenu ?: return
        ServerSourceProof.writing(player, source, replacement)
        val access = controller(menu).restoreIntents ?: return
        if (access.loading || CarriedLocations.resolve(player, source)?.stack === replacement) return
        beforeSourcePlacement(player, access, source, replacement)
        beforeSourceChange(player, source)
    }

    @JvmStatic fun beforeSourceChange(player: ServerPlayer, source: SourceAddress) {
        ServerSourceProof.writing(player, source, null)
        val menu = player.inventoryMenu ?: return
        val access = controller(menu).restoreIntents ?: return
        if (access.loading) return
        forgetCatalogSource(access, source)
        val cancelledDeferred = access.deferredSources.keys.filter { it.source == source }
        cancelledDeferred.forEach { access.deferredSources.remove(it) }
        if (cancelledDeferred.isNotEmpty()) {
            if (access.retired) removeArchivedSources(player) { it == source }
            else writePersistedRecord(player)
        }
        access.frozenSources[source]?.let { cancelFrozen(player, it) }
        discardTickets(access) { it.source == source }
        liveSessions(player).filter { it.source == source }.forEach { revoke(it.menu, it) }
    }

    /** The destination is outside the provider; only moved tracked stacks matter here. */
    @JvmStatic fun beforeNonSourceWrite(player: ServerPlayer, replacement: ItemStack) {
        ServerSourceProof.writing(player, null, replacement)
        val menu = player.inventoryMenu ?: return
        val access = controller(menu).restoreIntents ?: return
        if (!access.loading) beforeSourcePlacement(player, access, null, replacement)
    }

    private fun beforeSourcePlacement(player: ServerPlayer, access: PlayerRestoreIntents, destination: SourceAddress?, stack: ItemStack) {
        if (stack.isEmpty) return
        // A destination-first move must revoke before the second write. Match only this
        // inventory owner: a controlled native clone may copy the old owner's exact stack.
        restoreSources[stack]?.toList()?.filter { it.player === player && it.source != destination }?.forEach {
            forgetCatalogSource(access, it.source, it.scope)
            removeTicket(access, it.previousToken)
        }
        sessionSources[stack]?.takeIf { it.player === player && it.source != destination }?.let { revoke(it.menu, it) }
        access.frozenSources.values.filter { it.stack === stack && it.source != destination }
            .forEach { cancelFrozen(player, it) }
    }

    private fun valid(session: BankSession): Boolean {
        if (resolveSessionSource(session) == null) return false
        val extension = session.extension ?: return true
        val source = sourceContext(session)
        if (!extension.eligible(source)) return false
        if (session.preparing) return true
        val identity = extension.identity(source) ?: return false
        return (!session.ready && session.inventoryIdentity == null || identity.value == session.inventoryIdentity) &&
            !stockInUse(session.player, extension.descriptor.family, identity.value, session)
    }

    internal fun currentDonor(session: BankSession): Boolean = session.ready && valid(session) &&
        controller(session.menu).banks[session.bankId]?.session === session

    private fun resolveSessionSource(session: BankSession): LocatedSource? {
        val access = controller(session.menu)
        if (!mayInteract(session.player, session.menu) || access.epoch != session.epoch ||
            access.owner !== session.player || access.banks[session.bankId]?.session !== session) return null
        return resolveSource(session)
    }

    private fun validSource(session: BankSession): Boolean {
        val located = resolveSource(session) ?: return false
        val extension = session.extension ?: return true
        val source = sourceContext(session.player, session.player.containerMenu, located, scope(session.menu)) { true }
        val identity = extension.identity(source) ?: return false
        return session.inventoryIdentity == identity.value && extension.eligible(source)
    }

    private fun resolveSource(session: BankSession): LocatedSource? =
        CarriedLocations.resolve(session.player, session.source)?.takeIf { located ->
            val stack = located.stack
            session.kind.enabled() && stack === session.sourceStack && stack.count == session.sourceCount &&
                when (session.kind) {
                    CarriedKind.EXTENSION -> !stack.isEmpty
                    CarriedKind.ENDER -> session.kind.acceptsSource(located.address, stack)
                    CarriedKind.SHULKER -> session.kind.acceptsSource(located.address, stack) &&
                        stack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) == session.shulkerContents
                }
        }

    private fun valid(ticket: RestoreTicket): Boolean =
        mayRetainSource(ticket.player) && validSource(ticket)

    private fun validSource(ticket: RestoreTicket): Boolean =
        CarriedLocations.resolve(ticket.player, ticket.source)?.let { validSource(ticket, it) } == true

    private fun validSource(ticket: RestoreTicket, located: LocatedSource, localMutation: Boolean = false): Boolean {
        val stack = located.stack
        if (!ticket.kind.enabled() || located.address != ticket.source || stack !== ticket.sourceStack ||
            stack.item !== ticket.sourceItem || stack.count != ticket.sourceCount) return false
        val proof = restoreProof(ticket.player, located, ticket.kind, ticket.scope, ticket.extensionFamily) ?: return false
        if (proof.value != ticket.extensionInventoryIdentity) return false
        val expected = stack.save(ticket.player.registryAccess())
        if (expected == ticket.expected) return true
        // Only an already watched exact live source with the same upstream stock may
        // refresh its durable comparison frame. A loaded candidate cannot use this path.
        val access = restore(ticket.player)
        if (ticket.kind != CarriedKind.EXTENSION || proof.value == null && !localMutation ||
            ticket.watch == null || access.retired || access.restoreTickets[ticket.previousToken] !== ticket) return false
        ticket.expected = expected
        access.archiveDirty = true
        return true
    }

    private fun restoreProof(player: ServerPlayer, located: LocatedSource, kind: CarriedKind, scope: RestoreScope,
                             family: ResourceLocation?): ExtensionAuthority.Identity? {
        if (kind != CarriedKind.EXTENSION)
            return ExtensionAuthority.Identity(null).takeIf { kind.acceptsSource(located.address, located.stack) }
        if (family == null) return null
        val source = sourceContext(player, player.containerMenu, located, scope) { true }
        return ExtensionAuthority.qualify(source, family)?.identity(source)
    }

    internal fun extensionTickets(session: BankSession): List<RestoreTicket> =
        restoreSources[session.sourceStack].orEmpty().toList().filter {
            it.player === session.player && it.source == session.source && it.extensionFamily == session.descriptor?.family &&
                (it.previousToken == session.token || it.eligible) && valid(it)
        }

    internal fun refreshExtensionTickets(session: BankSession, tickets: List<RestoreTicket>) {
        if (tickets.isEmpty() || !validSource(session)) return
        val access = restore(session.player)
        val located = resolveSource(session) ?: return
        tickets.forEach {
            if (access.restoreTickets[it.previousToken] === it && it.extensionInventoryIdentity == session.inventoryIdentity)
                validSource(it, located, localMutation = true)
        }
        if (access.archiveDirty) writePersistedRecord(session.player)
    }

    internal fun commandCarriedInventory(player: ServerPlayer, menu: AbstractContainerMenu, family: ResourceLocation,
        token: Long, generation: Long, ownsCommand: () -> Boolean,
        borrowed: (BankSession) -> Unit): ServerCarriedCommandAccess? {
        val authority = controller(menu)
        val session = authority.banks.values.firstNotNullOfOrNull { bank ->
            bank.session?.takeIf { it.ready && it.player === player && it.token == token && it.descriptor?.family == family }
        } ?: return null
        val source = sourceContext(session, ownsCommand)
        fun current() = ownsCommand() && source.isCurrent() && authority.dynamic.carriedGenerationIsCurrent(token, generation) &&
            source.isCurrent() && ownsCommand()
        if (!current()) return null
        borrowed(session)
        return ServerCarriedCommandAccess(source, ::current, { key ->
            authority.dynamic.target(DynamicSlotTarget(carriedDynamicGroup(token), generation, key))?.slot
        }, {
            // The real opener removes a foreign Menu, but ServerPlayer.openMenu skips
            // removal of InventoryMenu. Settle only that hand, not its crafting grid.
            retireClientHost(player, menu)
            fun stillOwnsSource() = player.containerMenu === menu && player.connection === session.connection &&
                player.server.playerList.getPlayer(player.uuid) === player && mayAccess(player) && validSource(session)
            if (!stillOwnsSource()) false
            else if (menu !== player.inventoryMenu) true
            else {
                nativeInventory.finishRemovedCursor(menu, player)
                menu.carried.isEmpty && stillOwnsSource()
            }
        })
    }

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
        if (handoff) discardTickets(access) { !validSource(it) }
        else {
            check(player)
            // check can freeze a newly terminal owner. Never overwrite that handoff with an empty live table.
            if (access.retired) return
        }
        writePersistedRecord(player)
    }

    private fun writePersistedRecord(player: ServerPlayer) {
        val access = restore(player)
        val entries = ListTag()
        val data = CompoundTag().apply {
            putInt("version", RESTORE_DATA_VERSION); putUUID("owner", player.uuid); put("sources", entries)
        }
        val counts = mutableMapOf<RestoreScope, Int>()
        val committed = access.restoreTickets.values.map { ticket ->
            ticket.order to SavedSource(SavedSourceKey(ticket.source, ticket.kind, ticket.scope, ticket.extensionFamily), ticket.expected)
        }
        val deferred = access.deferredSources.values.map { -it.previousToken to it.entry }
        (committed + deferred).sortedBy { it.first }.forEach { (_, source) ->
            val scope = source.key.scope
            if (source.expected.sizeInBytes() > MAX_SAVED_SOURCE_BYTES || counts.getOrDefault(scope, 0) >= MAX_CARRIED_BANKS)
                return@forEach
            entries.add(savedEntry(source.key, source.expected))
            if (data.sizeInBytes() > MAX_SAVED_RECORD_BYTES) entries.removeAt(entries.size - 1)
            else counts[scope] = counts.getOrDefault(scope, 0) + 1
        }
        nativeInventory.archive(player).put(RESTORE_DATA_KEY, data)
        access.archiveDirty = false
    }

    private fun savedEntry(key: SavedSourceKey, expected: Tag) = CompoundTag().apply {
        put("source", CompoundTag().apply {
            putString("domain", key.source.domain.toString())
            putInt("position", key.source.position)
            putString("qualifier", key.source.qualifier)
        })
        putString("kind", key.kind.name)
        putString("scope", key.scope.name)
        key.family?.let { putString("family", it.toString()) }
        put("expected", expected.copy())
    }

    private fun readSource(entry: CompoundTag): SourceAddress? {
        val source = entry.get("source") as? CompoundTag ?: return null
        if (!source.contains("domain", Tag.TAG_STRING.toInt()) || !source.contains("position", Tag.TAG_INT.toInt()) ||
            !source.contains("qualifier", Tag.TAG_STRING.toInt())) return null
        val text = source.getString("domain")
        val domain = ResourceLocation.tryParse(text)?.takeIf { it.toString() == text } ?: return null
        return SourceAddress(domain, source.getInt("position"), source.getString("qualifier")).takeIf(CarriedLocations::isKnown)
    }

    internal data class SavedSource(val key: SavedSourceKey, val expected: Tag)
    internal data class DeferredSource(val entry: SavedSource, val previousToken: Long)
    private data class AddressedEntry(val source: SourceAddress, val scope: RestoreScope, val tag: CompoundTag)

    private fun savedEntries(player: ServerPlayer): List<SavedSource> {
        val data = nativeInventory.archive(player).getCompound(RESTORE_DATA_KEY)
        if (!data.contains("version", Tag.TAG_INT.toInt()) || data.getInt("version") != RESTORE_DATA_VERSION ||
            !data.hasUUID("owner") || data.getUUID("owner") != player.uuid || data.get("sources") !is ListTag) return emptyList()
        val entries = data.getList("sources", Tag.TAG_COMPOUND.toInt())
        if (entries.size > MAX_CARRIED_BANKS * RestoreScope.entries.size || data.sizeInBytes() > MAX_SAVED_RECORD_BYTES) return emptyList()
        val addressed = (0 until entries.size).mapNotNull { index ->
            val entry = entries.getCompound(index)
            val source = readSource(entry) ?: return@mapNotNull null
            val scope = RestoreScope.entries.firstOrNull { it.name == entry.getString("scope") } ?: return@mapNotNull null
            AddressedEntry(source, scope, entry)
        }
        // Only genuine address shapes can conflict. Once the address is known, corrupt expected
        // data must not hide a duplicate address or a second ender in the same scope.
        val sources = addressed.groupingBy { it.scope to it.source }.eachCount()
        val enders = addressed.filter { it.tag.getString("kind") == CarriedKind.ENDER.name }.groupingBy { it.scope }.eachCount()
        val counts = addressed.groupingBy { it.scope }.eachCount()
        return addressed.mapNotNull { (source, scope, tag) ->
            if (sources[scope to source] != 1 || counts.getValue(scope) > MAX_CARRIED_BANKS) return@mapNotNull null
            val kind = CarriedKind.entries.firstOrNull { it.name == tag.getString("kind") } ?: return@mapNotNull null
            if (kind != CarriedKind.EXTENSION && !kind.allowsSource(source) || kind == CarriedKind.ENDER && enders[scope] != 1)
                return@mapNotNull null
            val family = if (kind != CarriedKind.EXTENSION) null else {
                val id = tag.getString("family")
                ResourceLocation.tryParse(id)?.takeIf { it.toString() == id && id.length <= MAX_CARRIED_RESOURCE_LENGTH }
                    ?: return@mapNotNull null
            }
            val expected = tag.get("expected") as? CompoundTag ?: return@mapNotNull null
            if (expected.sizeInBytes() > MAX_SAVED_SOURCE_BYTES) return@mapNotNull null
            SavedSource(SavedSourceKey(source, kind, scope, family), expected)
        }
    }

    private data class EquivalentSource(val located: LocatedSource, val proof: ExtensionAuthority.Identity)

    private fun equivalentSource(player: ServerPlayer, entry: SavedSource): EquivalentSource? {
        val key = entry.key
        if (!key.kind.enabled()) return null
        val located = CarriedLocations.resolve(player, key.source) ?: return null
        val proof = restoreProof(player, located, key.kind, key.scope, key.family) ?: return null
        return EquivalentSource(located, proof).takeIf { located.stack.save(player.registryAccess()) == entry.expected }
    }

    private fun pruneFrozen(player: ServerPlayer) {
        val access = restore(player)
        val entries = ListTag()
        val retained = mutableSetOf<SourceAddress>()
        savedEntries(player).forEach { entry ->
            if (entry.key in access.deferredSources) {
                entries.add(savedEntry(entry.key, entry.expected))
                return@forEach
            }
            val source = equivalentSource(player, entry)?.located ?: return@forEach
            val guard = access.frozenSources[source.address]
            if (guard != null && guard.stack !== source.stack) return@forEach
            entries.add(savedEntry(entry.key, entry.expected))
            retained.add(source.address)
        }
        nativeInventory.archive(player).getCompound(RESTORE_DATA_KEY).put("sources", entries)
        access.frozenSources.values.filter { it.source !in retained }.forEach { releaseFrozen(access, it) }
    }

    /** No global retired-player registrations: the owner's menu holds at most 36 guards.
     * The stack's ephemeral callback references its owner weakly and is not copied/saved. */
    class FrozenSourceGuard internal constructor(player: ServerPlayer, internal val source: SourceAddress, internal val stack: ItemStack) : FrozenSourceCarrier.Guard {
        private val owner = WeakReference(player)
        internal var watch: AutoCloseable? = null
        override fun beforeCount(count: Int) {
            if (count != stack.count) owner.get()?.let { cancelFrozen(it, this) }
        }
    }

    private fun bindFrozenSources(player: ServerPlayer) {
        val access = restore(player)
        savedEntries(player).forEach { entry ->
            if (entry.key !in access.deferredSources) bindFrozenSource(player, entry)
        }
    }

    private fun bindFrozenSource(player: ServerPlayer, entry: SavedSource): Boolean {
        val access = restore(player)
        val source = equivalentSource(player, entry)?.located ?: return false
        access.frozenSources[source.address]?.let { return it.stack === source.stack }
        val guard = FrozenSourceGuard(player, source.address, source.stack)
        guard.watch = watchSource(player, source.address, source.stack) ?: return false
        access.frozenSources[source.address] = guard
        (source.stack as FrozenSourceCarrier).`latticeui$setFrozenSource`(guard)
        return true
    }

    private fun releaseFrozen(access: PlayerRestoreIntents, guard: FrozenSourceGuard) {
        access.frozenSources.remove(guard.source)
        CarriedLocations.unwatch(guard.watch)
        guard.watch = null
        val carrier = guard.stack as FrozenSourceCarrier
        if (carrier.`latticeui$getFrozenSource`() === guard) carrier.`latticeui$setFrozenSource`(null)
    }

    private fun cancelFrozen(player: ServerPlayer, guard: FrozenSourceGuard) {
        val access = restore(player)
        if (access.frozenSources[guard.source] !== guard) return
        releaseFrozen(access, guard)
        removeArchivedSources(player) { it == guard.source }
    }

    private fun removeArchivedSources(player: ServerPlayer, matches: (SourceAddress) -> Boolean) {
        val entries = nativeInventory.archive(player).getCompound(RESTORE_DATA_KEY).getList("sources", Tag.TAG_COMPOUND.toInt())
        for (index in entries.size - 1 downTo 0) {
            if (readSource(entries.getCompound(index))?.let(matches) == true) entries.removeAt(index)
        }
    }

    private fun bindLoadedTicket(player: ServerPlayer, deferred: DeferredSource) {
        val entry = deferred.entry
        val source = equivalentSource(player, entry) ?: return
        registerTicket(RestoreTicket(player, source.located.address, source.located.stack, deferred.previousToken,
            entry.key.kind, entry.expected.copy(), true, scope = entry.key.scope, extensionFamily = entry.key.family,
            extensionInventoryIdentity = source.proof.value))
    }

    /** Pending is an attachment-loading condition, not a later search for equivalent
     * equipment. The join/respawn/tick boundary consumes even a provider that never settles. */
    internal fun completeNativeRestore(player: ServerPlayer) = settleDeferredRestore(player, deadline = true)

    private fun settleDeferredRestore(player: ServerPlayer, deadline: Boolean) {
        val access = restore(player)
        if (access.loading || access.deferredSources.isEmpty()) return
        var matured = false
        val rejected = mutableSetOf<SavedSourceKey>()
        for ((key, deferred) in access.deferredSources.toMap()) {
            val ready = !CarriedLocations.isAwaitingRestore(player, key.source)
            if ((!ready && !deadline) || access.deferredSources[key] !== deferred) continue
            access.deferredSources.remove(key)
            matured = true
            if (access.retired) {
                if (!ready || !bindFrozenSource(player, deferred.entry)) rejected += key
            } else if (ready) bindLoadedTicket(player, deferred)
        }
        if (rejected.isNotEmpty()) {
            val entries = nativeInventory.archive(player).getCompound(RESTORE_DATA_KEY).getList("sources", Tag.TAG_COMPOUND.toInt())
            for (index in entries.size - 1 downTo 0) {
                val tag = entries.getCompound(index)
                if (rejected.any { it.source == readSource(tag) && it.scope.name == tag.getString("scope") }) entries.removeAt(index)
            }
        }
        if (!access.retired && matured) writePersistedRecord(player)
    }

    /** Controlled Entity.load only; ordinary Inventory.load still cancels sources. */
    @JvmStatic fun beginNativeLoad(player: ServerPlayer) {
        val access = restore(player)
        access.loading = true
        access.retired = true
        access.frozenSources.values.toList().forEach { releaseFrozen(access, it) }
        access.savedCatalog = null
        access.deferredSources.clear()
        access.archiveDirty = false
        // Entity.load leaves existing NeoForgeData untouched when absent from the archive.
        // Clear only OUR old key before the incoming data is installed; Inventory.load is later.
        nativeInventory.archive(player).remove(RESTORE_DATA_KEY)
        cancelRestoreBatch(player.inventoryMenu)
        liveSessions(player).forEach { revoke(it.menu, it) }
        controller(player.inventoryMenu).transientHost?.let {
            controller(it).closed = true
            endManaged(it, normal = false)
        }
        controller(player.inventoryMenu).transientHost = null
        discardTickets(access) { true }
        endManaged(player.inventoryMenu, normal = false)
    }

    @JvmStatic fun finishNativeLoad(player: ServerPlayer) {
        val access = restore(player)
        access.loading = false
        access.retired = !player.isAlive || player.isRemoved || player.hasDisconnected()
        val saved = savedEntries(player)
        val immediate = saved.map { DeferredSource(it, -nextToken.incrementAndGet()) }.filter { candidate ->
            val key = candidate.entry.key
            val pending = CarriedLocations.isAwaitingRestore(player, key.source)
            if (pending) access.deferredSources[key] = candidate
            !pending
        }
        if (access.retired) {
            // Dead native login keeps preferences for an actual Clone, never live tickets.
            access.savedCatalog = null
            pruneFrozen(player)
            bindFrozenSources(player)
            return
        }
        access.savedCatalog = saved.map { it.key }
        immediate.forEach { bindLoadedTicket(player, it) }
        saveNative(player)
    }

    /** Clone event follows the actual native inventory handoff (including mods' earlier event copies). */
    fun clonePlayer(old: ServerPlayer, next: ServerPlayer) {
        clearPlayer(old)
        val catalog = savedEntries(old).map { it.key }
        completeNativeRestore(old)
        pruneFrozen(old)
        nativeInventory.archive(next).put(RESTORE_DATA_KEY, nativeInventory.archive(old).getCompound(RESTORE_DATA_KEY).copy())
        finishNativeLoad(next)
        if (!restore(next).retired) restore(next).savedCatalog = catalog
        val access = restore(old)
        access.frozenSources.values.toList().forEach { releaseFrozen(access, it) }
        nativeInventory.archive(old).remove(RESTORE_DATA_KEY)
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
        val dynamicTarget = access.activeClick?.dynamicCell(slot)
        val identity = dynamicTarget?.entry?.identity
        val declared = dynamicTarget?.entry?.source?.takeIf {
            CarriedLocations.resolve(player, it)?.stack === dynamicTarget.entry.slot.item
        }
        val touched = if (declared != null) declared
        else if (identity != null && identity.storage === player.inventory && identity.cell in 0 until SOURCE_SLOT_COUNT)
            CarriedLocations.playerMain(identity.cell)
        else (dynamicTarget?.entry?.slot ?: interactionSlot(menu, slot))?.let { CarriedLocations.addressOf(player, it) }
        val swapped = if (type == ClickType.SWAP) CarriedLocations.swapAddress(player, button) else null
        var cancel = false
        access.banks.values.mapNotNull { it.session }.forEach { session ->
            if (session.source != touched && session.source != swapped) return@forEach
            val cancelDrag = session.kind == CarriedKind.ENDER && type == ClickType.QUICK_CRAFT
            val target = access.banks[(slot - first) / SLOT_COUNT]?.takeIf { slot >= first }
            val sourceSwapIntoEnder = session.ready && access.authorized && access.operationDepth > 0 &&
                session.source == swapped && target?.kind == CarriedKind.ENDER && target.usable
            // Only this already-token-validated exchange may use the backing after revocation.
            revoke(menu, session, if (cancelDrag) 7 else 5)
            if (cancelDrag || dynamicTarget == null && !nativeSlot(menu, slot) && !sourceSwapIntoEnder && target?.usable != true) cancel = true
        }
        // During access no unversioned vanilla packet can touch ANY slot: double-collect and drag
        // can scan slots beyond the clicked one. The tokened payload must route the entire sequence.
        if (cancel) return false
        return dynamicTarget != null || nativeSlot(menu, slot) || access.banks[(slot - first) / SLOT_COUNT]?.usable == true
    }

    /** Execution is available only inside the versioned production Intent handler. */
    @JvmStatic @JvmOverloads fun click(player: ServerPlayer, tokens: List<Long>, address: Int, button: Int, type: ClickType?,
                                      containerId: Int = 0, collectionScope: List<Long> = emptyList(),
                                      dynamicTarget: DynamicSlotTarget? = null, dynamicCollectionScope: List<DynamicSlotGroupRef> = emptyList(),
                                      materialScope: List<Long> = emptyList()): Boolean {
        val menu = player.containerMenu
        if (!supportsMenu(menu)) return false
        val access = controller(menu)
        val ready = accesses(player).filter { it.ready }.map { it.token }.toSet()
        if (dynamicTarget != null && dynamicTarget.moduleType.startsWith(CARRIED_DYNAMIC_PREFIX) &&
            ready.none { carriedDynamicGroup(it) == dynamicTarget.moduleType }) return false
        val dynamicSlot = if (dynamicTarget == null) null else access.dynamic.target(dynamicTarget) ?: return false
        val operation = if (access.dynamic.hasExpansions) access.dynamic.operation() else null
        val slot = if (dynamicSlot == null) address else
            NativeClickSettlement.firstDynamicSlot(menu) + (operation?.cells?.indexOfFirst {
                it.module == dynamicTarget!!.moduleType && it.entry === dynamicSlot
            }?.takeIf { it >= 0 } ?: return false)
        if (!access.intentDispatch || !mayInteract(player, menu) || access.operationDepth != 0 || containerId != menu.containerId || access.epoch <= 0 ||
            ready.isEmpty() && !access.dynamic.hasExpansions && access.banks.values.any { it.session?.ready == false } ||
            tokens.size > MAX_CARRIED_BANKS || tokens.toSet().size != tokens.size || tokens.toSet() != ready ||
            collectionScope.size > MAX_CARRIED_BANKS || type != ClickType.PICKUP_ALL &&
                (collectionScope.isNotEmpty() || dynamicCollectionScope.isNotEmpty()) ||
            dynamicSlot != null && (address != -999 || type == ClickType.QUICK_CRAFT && AbstractContainerMenu.getQuickcraftHeader(button) != 1) ||
            type == null || type == ClickType.CLONE || slot < 0 && slot != -999 ||
            slot == -999 && type != ClickType.PICKUP && type != ClickType.QUICK_CRAFT && type != ClickType.THROW ||
            dynamicSlot == null && slot >= 0 && interactionSlot(menu, slot) == null ||
            type == ClickType.SWAP && button !in 0..8 && button != 40 ||
            type in listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.THROW, ClickType.PICKUP_ALL) && button !in 0..1 ||
            type == ClickType.QUICK_CRAFT && (AbstractContainerMenu.getQuickcraftHeader(button) > 2 || AbstractContainerMenu.getQuickcraftHeader(button) == 1 && slot < 0)) return false
        // A scope is not another authorization context. Reject invalid entries in full
        // rather than dropping them or falling back to all ready banks.
        val collection = collectionScope.toSet()
        if (collection.size != collectionScope.size || !ready.containsAll(collection)) return false
        if (materialScope.size > MAX_CARRIED_BANKS || materialScope.toSet().size != materialScope.size ||
            !ready.containsAll(materialScope) || materialScope.isNotEmpty() &&
            (dynamicTarget == null || type == ClickType.PICKUP_ALL || type == ClickType.QUICK_CRAFT)) return false
        val dynamicCollection = access.dynamic.collection(dynamicCollectionScope) ?: return false
        val bankTarget = dynamicSlot == null && slot >= nativeSlotCount(menu)
        if (bankTarget && access.banks[(slot - nativeSlotCount(menu)) / SLOT_COUNT]?.session?.ready != true) return false
        if (bankTarget && !hasStandardClickPolicy(menu) && type in listOf(ClickType.PICKUP_ALL, ClickType.QUICK_CRAFT)) {
            nativeInventory.resetQuickCraft(menu)
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable("screen.latticeui.shared.special_click_policy"), true)
            return false
        }
        return NativeClickSettlement(menu, player, access, operation).run(slot, button, type, collection, dynamicCollection, materialScope)
    }

    class CarriedMenuSession internal constructor(private val shared: MenuState) : com.nullsora.latticeui.shared.menu.MenuProjection {
        internal var commandHost: HostStage? = null
        internal var menuLifetime: com.nullsora.latticeui.api.server.commands.ServerHostLifetime? = null
        internal var lastHostAttach = 0L
        override val banks = sortedMapOf<Int, CarriedContainerInventory>()
        internal var nativeSlots: List<Slot>? by shared::nativeSlots
        internal var nativeCoordinates: List<Triple<Int, Int, Int>>? by shared::nativeCoordinates
        internal var nativeTableGuarded = false
        override var epoch = 0L
        internal var owner: ServerPlayer? = null
        internal var stockEstablished = false
        internal var revision = 0L
        internal var observedStock: CarriedStockSnapshot? = null
        internal var sentStockRevision = -1L
        internal val actions = com.nullsora.latticeui.server.carried.HostActionState({ commandHost }, { epoch })
        internal val lastIntentSequence get() = actions.sequence
        internal val dynamic = DynamicModuleInventory()
        internal var activeClick: NativeClickSettlement? = null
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
            shared.projection = this
            revision = 0
            if (commandHost == null) actions.reset()
            observedStock = null
            sentStockRevision = -1
            stockEstablished = false
            invalidations.clear()
        }

        internal fun endEpoch() {
            epoch = 0
            dynamic.clear()
            if (shared.projection === this) shared.projection = null
            actions.reset()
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
        val deferredSources = linkedMapOf<SavedSourceKey, DeferredSource>()
        var archiveDirty = false
        var creativeBaseline = 0L
        var baselineDirty = false
        val frozenSources = linkedMapOf<SourceAddress, FrozenSourceGuard>()
    }

    internal data class PendingRestoreBatch(val requestId: Long, val tokens: List<Long>)
    internal data class SavedSourceKey(val source: SourceAddress, val kind: CarriedKind, val scope: RestoreScope,
        val family: ResourceLocation? = null)

    internal class RestoreTicket(val player: ServerPlayer, val source: SourceAddress, val sourceStack: ItemStack,
                                 val previousToken: Long, val kind: CarriedKind, var expected: Tag, var eligible: Boolean,
                                 val grantMenu: AbstractContainerMenu? = null, val grantEpoch: Long = 0,
                                 val scope: RestoreScope = grantMenu?.let { scope(it) } ?: RestoreScope.BACKPACK,
                                 val extensionFamily: ResourceLocation? = null, val extensionInventoryIdentity: Any? = null) {
        constructor(session: BankSession) : this(session.player, session.source, session.sourceStack,
            session.token, session.kind, session.sourceStack.save(session.player.registryAccess()), false, session.menu, session.epoch,
            extensionFamily = session.descriptor?.family, extensionInventoryIdentity = session.inventoryIdentity)
        var watch: AutoCloseable? = null
        val grantContainerId = grantMenu?.containerId ?: -1
        val sourceCount = sourceStack.count
        val sourceItem = sourceStack.item
        val order = if (previousToken < 0) -previousToken else previousToken
        var shulkerContents = sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
    }

    /** One stable bank per independent source. Its menu owns authorization and operation lifetime. */
    class CarriedContainerInventory internal constructor(private val access: CarriedMenuSession, internal val bankId: Int) : MenuBank {
        internal var session: BankSession? = null
        override var slots: List<Slot> = emptyList()
        internal val kind get() = (session ?: finishing)?.kind
        internal var finishing: BankSession? = null
        internal val usable get() = session?.ready == true || finishing?.ready == true && access.authorized && access.operationDepth > 0
        private var backing: Container? = null
        override val stockIdentity: Any get() = backing ?: this
        override val visible: Boolean get() = session?.ready == true
        private var loading = false

        /** A collect is a sequence of new extractions, not a blanket grant to finishing backing.
         * Ender stock belongs to the player independently of its source item; only it can finish
         * the already-authorized scan after source revocation. */
        internal fun canCollect(expected: BankSession): Boolean {
            if (access.banks[bankId] !== this || !expected.ready) return false
            if (session === expected && valid(expected) && session === expected) return true
            return expected.kind == CarriedKind.ENDER && finishing === expected && usable
        }

        internal fun bindSession(next: BankSession?) {
            loading = true
            try {
                session = next
                finishing = null
                backing = when {
                    next == null || !next.ready -> null
                    else -> nativeInventory.backing(next.player, next.kind, next.shulkerContents)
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

    internal class BankSession(val player: ServerPlayer, val menu: AbstractContainerMenu, val bankId: Int, val source: SourceAddress, val sourceStack: ItemStack, val token: Long,
                               val kind: CarriedKind, val extension: ExtensionAuthority?, val watch: AutoCloseable,
                               var inventoryIdentity: Any?,
                                var ready: Boolean = false) {
        val descriptor get() = extension?.descriptor
        var preparing = false
        val sourceCount = sourceStack.count
        val connection = player.connection
        val epoch = controller(menu).epoch
        var closeStatus = 5
        var batchRequestId = 0L
        var restoreOrigin: RestoreTicket? = null
        var shulkerContents: ItemContainerContents = if (kind == CarriedKind.SHULKER)
            sourceStack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) else ItemContainerContents.EMPTY
            private set

        fun saveShulkerContents(bank: CarriedContainerInventory) {
            val located = resolveSessionSource(this)
            if (located == null) {
                revoke(menu, this)
                return
            }
            val stack = located.stack
            // Select before changing CONTAINER: either layout's existing intent must still
            // describe this exact legal source, not merely share an address/type with this access.
            val tickets = restoreSources[stack].orEmpty().filter {
                it.player === player && (it.previousToken == token || it.eligible) &&
                    it.source == source && it.kind == kind && valid(it)
            }
            shulkerContents = nativeInventory.contents(bank)
            nativeInventory.writeContents(stack, shulkerContents)
            if (tickets.isNotEmpty()) {
                val expected = stack.save(player.registryAccess())
                tickets.forEach {
                    it.expected = expected
                    it.shulkerContents = shulkerContents
                }
                writePersistedRecord(player)
            }
            nativeInventory.markSourceChanged(player, located.address, stack)
        }
    }
}

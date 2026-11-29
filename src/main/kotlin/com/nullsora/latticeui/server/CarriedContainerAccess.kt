package com.nullsora.latticeui.server

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.server.inventory.ModuleSlotIdentity
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlotProvider
import com.nullsora.latticeui.server.carried.DynamicModuleInventory
import com.nullsora.latticeui.server.carried.HostStage
import com.nullsora.latticeui.server.carried.NativeInventoryPort
import com.nullsora.latticeui.server.carried.ServerReplyPort
import com.nullsora.latticeui.server.carried.enabled
import com.nullsora.latticeui.shared.actions.CarriedStockSnapshot
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupStock
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.LocatedSource
import com.nullsora.latticeui.shared.carried.RestoreScope
import com.nullsora.latticeui.shared.carried.SourceAddress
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
import net.neoforged.neoforge.items.SlotItemHandler
import net.neoforged.neoforge.items.wrapper.InvWrapper
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper

/** Access is bound to the exact native host menu; vanilla owns that menu's only cursor. */
object CarriedContainerAccess {
    internal lateinit var nativeInventory: NativeInventoryPort
        private set
    @JvmStatic fun installNativeInventory(port: NativeInventoryPort) { nativeInventory = port }
    const val RESTORE_DATA_KEY = "latticeui:restore"
    private const val RESTORE_DATA_VERSION = 3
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

    private fun registerTicket(ticket: RestoreTicket) {
        restore(ticket.player).restoreTickets[ticket.previousToken] = ticket
        restoreSources.getOrPut(ticket.sourceStack) { mutableListOf() }.add(ticket)
    }

    @JvmStatic fun beforeSourceCountChange(stack: ItemStack, count: Int) {
        if (count == stack.count) return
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
            try {
                access.dynamicDrag = null
                access.banks.values.mapNotNull { it.finishing }.forEach { finishClose(menu, it) }
                if (access.resetAfterOperation) {
                    access.resetAfterOperation = false
                    nativeInventory.resetQuickCraft(menu)
                }
            } finally {
                access.removedCursorOwner?.let { owner ->
                    access.removedCursorOwner = null
                    nativeInventory.finishRemovedCursor(menu, owner)
                }
            }
        }
    }

    /** Close revokes access immediately; let the active click finish or refund its
     * current native write before handing the remaining cursor back to the player. */
    @JvmStatic fun deferRemovedCursor(menu: AbstractContainerMenu, player: Player): Boolean {
        if (player !is ServerPlayer) return false
        val access = controller(menu)
        if (access.operationDepth == 0 || access.dynamicOperation == null || player.containerMenu !== menu) return false
        access.removedCursorOwner = player
        return true
    }

    private fun endManaged(menu: AbstractContainerMenu) {
        val access = controller(menu)
        access.commandHost = null
        access.endEpoch()
        // InventoryMenu is reused even when only native cells were enrolled in a drag.
        if (access.operationDepth == 0) nativeInventory.resetQuickCraft(menu)
        else access.resetAfterOperation = true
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
        access.banks.values.filter { it.session?.ready == true }.forEach { bank ->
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

    @JvmStatic fun operationTarget(menu: AbstractContainerMenu, index: Int): Slot? =
        if (!authorizedOperationActive(menu) || index < nativeSlotCount(menu)) null
        else operationDynamicCell(menu, index)?.entry?.slot
            ?: controller(menu).banks[(index - nativeSlotCount(menu)) / SLOT_COUNT]?.takeIf { it.usable }
            ?.slots?.getOrNull((index - nativeSlotCount(menu)) % SLOT_COUNT)

    private fun firstDynamicSlot(menu: AbstractContainerMenu) = nativeSlotCount(menu) + SOURCE_SLOT_COUNT * SLOT_COUNT
    private fun operationDynamicCell(menu: AbstractContainerMenu, index: Int) =
        controller(menu).dynamicOperation?.cells?.getOrNull(index - firstDynamicSlot(menu))

    /** Native single-cell drag recurses using Slot.index. Leave the provider Slot unchanged. */
    @JvmStatic fun operationSlotIndex(menu: AbstractContainerMenu, slot: Slot, nativeIndex: Int): Int {
        val operation = controller(menu).dynamicOperation ?: return nativeIndex
        if (!operationDynamicSlotUsable(menu, slot)) return -1
        return operation.indexBySlot[slot]?.let { firstDynamicSlot(menu) + it } ?: nativeIndex
    }

    @JvmStatic fun operationDynamicSlotUsable(menu: AbstractContainerMenu, slot: Slot): Boolean {
        val access = controller(menu)
        val operation = access.dynamicOperation ?: return true
        val owner = access.owner ?: return false
        if (!acceptsEpoch(owner, menu.containerId, access.epoch)) return false
        val cell = operation.cell(slot) ?: return true
        return access.dynamic.stillValid(cell) && owner.containerMenu === menu
    }

    @JvmStatic fun isDynamicOperationSlot(menu: AbstractContainerMenu, slot: Slot) =
        controller(menu).dynamicOperation?.cell(slot) != null

    @JvmStatic fun canContinueDynamicPickup(menu: AbstractContainerMenu, slot: Slot, clicked: ItemStack, cursor: ItemStack): Boolean {
        val access = controller(menu)
        val live = operationDynamicSlotUsable(menu, slot) && ItemStack.matches(cursor, menu.carried) &&
            access.dynamic.matchesItemSafely(access.dynamicOperation?.cell(slot), clicked)
        if (!live) access.dynamicPickupRejected = true
        return live
    }

    @JvmStatic fun mayNotifyPickupSlot(menu: AbstractContainerMenu, slot: Slot): Boolean =
        !controller(menu).dynamicPickupRejected && operationDynamicSlotUsable(menu, slot)

    internal class DynamicDrag(val reference: ItemStack, val allocation: ItemStack) {
        fun matches(cursor: ItemStack) = cursor === reference && ItemStack.isSameItemSameComponents(cursor, allocation)
    }

    @JvmStatic fun beginDynamicDrag(menu: AbstractContainerMenu, cursor: ItemStack, allocation: ItemStack) {
        val access = controller(menu)
        if (access.dynamicOperation != null) access.dynamicDrag = DynamicDrag(cursor, allocation)
    }

    @JvmStatic fun isDynamicDrag(menu: AbstractContainerMenu) = controller(menu).dynamicDrag != null

    @JvmStatic fun dynamicDragStartCount(menu: AbstractContainerMenu, count: Int) =
        controller(menu).dynamicDrag?.allocation?.count ?: count

    @JvmStatic fun canContinueDynamicDrag(menu: AbstractContainerMenu, slot: Slot, cursor: ItemStack) =
        operationDynamicSlotUsable(menu, slot) && controller(menu).dynamicDrag?.matches(cursor) != false

    @JvmStatic fun reserveDynamicDragWrite(menu: AbstractContainerMenu, slot: Slot, proposed: ItemStack): ItemStack? {
        val access = controller(menu)
        val drag = access.dynamicDrag ?: return null
        if (!operationDynamicSlotUsable(menu, slot)) return null
        val cell = access.dynamicOperation?.cell(slot)
        val previous = if (cell == null) slot.item.copy() else access.dynamic.cellItemSafely(cell) ?: return null
        if (!drag.matches(menu.carried) || !ItemStack.isSameItemSameComponents(drag.reference, proposed) ||
            !previous.isEmpty && !ItemStack.isSameItemSameComponents(previous, proposed)) return null
        val amount = proposed.count - previous.count
        // Spend the placement before invoking any setter callback. The native allocation
        // snapshot still drives distribution, but callbacks only see the unspent items.
        if (amount !in 0..drag.reference.count) return null
        if (amount > 0) drag.reference.shrink(amount)
        return previous
    }

    @JvmStatic fun refundFailedDynamicDragWrite(menu: AbstractContainerMenu, player: Player, slot: Slot,
                                              proposed: ItemStack, previous: ItemStack) {
        val access = controller(menu)
        val drag = access.dynamicDrag ?: return
        val reserved = proposed.count - previous.count
        if (reserved == 0) return
        val cell = access.dynamicOperation?.cell(slot)
        val actual = (if (cell == null) slot.item.copy() else access.dynamic.cellItemSafely(cell)) ?: return
        val committed = when {
            ItemStack.matches(actual, previous) -> 0
            actual.isEmpty || ItemStack.isSameItemSameComponents(actual, proposed) ->
                (actual.count - previous.count).coerceIn(0, reserved)
            else -> reserved // A callback transformed the contents before the setter threw.
        }
        val refund = reserved - committed
        if (refund == 0) return
        val cursor = menu.carried
        when {
            cursor === drag.reference && cursor.isEmpty -> menu.carried = proposed.copyWithCount(refund)
            cursor === drag.reference && ItemStack.isSameItemSameComponents(cursor, proposed) -> cursor.grow(refund)
            else -> nativeInventory.returnToPlayer(player as ServerPlayer, proposed.copyWithCount(refund))
        }
    }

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
    private fun stockCell(menu: AbstractContainerMenu, slot: Slot): ModuleSlotIdentity =
        controller(menu).dynamicOperation?.cell(slot)?.entry?.identity ?: ModuleSlotIdentity(stockIdentity(slot), slot.containerSlot)

    @JvmStatic fun sameStockCell(menu: AbstractContainerMenu, a: Slot, b: Slot): Boolean =
        stockCell(menu, a) == stockCell(menu, b)

    private fun collectView(menu: AbstractContainerMenu, collectionScope: Set<Long>, dynamic: List<Slot>): List<Slot> {
        val seen = hashSetOf<ModuleSlotIdentity>()
        val banks = controller(menu).banks.values.mapNotNull { bank ->
            (bank.session ?: bank.finishing)?.token?.takeIf { bank.usable && it in collectionScope }?.let { it to bank }
        }.sortedBy { it.first }
        return (menu.slots.toList() + banks.flatMap { it.second.slots } + dynamic).filter { seen.add(stockCell(menu, it)) }
    }

    private fun mayRetainSource(player: ServerPlayer): Boolean =
        restore(player).let { !it.loading && !it.retired } && !player.isSpectator && !player.gameMode.isCreative &&
            player.isAlive && !player.isRemoved && !player.hasDisconnected()

    private fun mayInteract(player: ServerPlayer, menu: AbstractContainerMenu): Boolean =
        mayRetainSource(player) && supportsMenu(menu) && !controller(menu).closed &&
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
        if (player.containerMenu !== menu || !mayRetainSource(player)) return false
        val access = controller(menu)
        return !access.closed && access.operationDepth == 0 && (access.epoch == 0L || access.owner === player)
    }

    /** Called after host qualification. Re-resolve after any restore supersession effects. */
    internal fun reserveOpen(player: ServerPlayer, menu: AbstractContainerMenu, expected: LocatedSource): Long {
        if (!canReserve(player, menu)) return 0
        val located = CarriedLocations.resolve(player, expected.address) ?: return 0
        if (located.stack !== expected.stack) return 0
        val access = controller(menu)
        val source = located.address
        val sourceStack = located.stack
        val kind = CarriedKind.of(sourceStack) ?: return 0
        if (!kind.enabled() || !kind.acceptsSource(source, sourceStack) || sourceInUse(menu, located, kind)) return 0
        val bankId = (0 until SOURCE_SLOT_COUNT).firstOrNull { it !in access.banks } ?: return 0
        val bank = CarriedContainerInventory(access, bankId)
        if (access.epoch == 0L) access.startEpoch(nextToken.incrementAndGet())
        access.owner = player
        val session = BankSession(player, menu, bank.bankId, source, sourceStack, nextToken.incrementAndGet(), kind)
        access.banks[bankId] = bank
        if (menu !is InventoryMenu) {
            controller(player.inventoryMenu).transientHost = menu
        }
        bank.session = session
        sessionSources[sourceStack] = session
        return session.token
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

    data class Access(val token: Long, val bankId: Int, val source: SourceAddress, val kind: CarriedKind, val ready: Boolean,
                      val menu: AbstractContainerMenu) {
        val containerId: Int get() = menu.containerId
        val firstSlot: Int get() = nativeSlotCount(menu) + bankId * SLOT_COUNT
    }

    @JvmStatic fun accesses(player: ServerPlayer): List<Access> {
        check(player)
        if (!supportsMenu(player.containerMenu)) return emptyList()
        return controller(player.containerMenu).banks.values.mapNotNull { it.session?.let { session ->
            Access(session.token, session.bankId, session.source, session.kind, session.ready, session.menu)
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

    /** A ticket is consumed once even if revalidation fails; only its server-owned address is used. */
    private fun prepareScopedRestore(player: ServerPlayer, menu: AbstractContainerMenu, previousToken: Long): Long {
        val intents = restore(player)
        if (intents.restoreTickets[previousToken]?.scope != scope(menu) || !canReserve(player, menu)) return 0
        val ticket = removeTicket(intents, previousToken) ?: return 0
        if (!ticket.eligible) return 0
        val source = CarriedLocations.resolve(player, ticket.source) ?: return 0
        if (!validSource(ticket, source)) return 0
        return reserveOpen(player, menu, source)
    }

    internal fun prepareSavedRestoreBatch(player: ServerPlayer, requestId: Long): List<CarriedAccessModel.SavedRestoreResult> {
        val menu = player.containerMenu
        val access = controller(menu)
        val intents = restore(player)
        val currentScope = scope(menu)
        val candidates = (intents.savedCatalog.orEmpty().filter { it.scope == currentScope } +
            intents.restoreTickets.values.filter { it.eligible && it.scope == currentScope }
                .sortedBy { it.order }.map { SavedSourceKey(it.source, it.kind, it.scope) }).distinctBy { it.source }
        intents.savedCatalog = intents.savedCatalog?.filter { it.scope != currentScope }
        val results = candidates.map { key ->
            val ticket = intents.restoreTickets.values.firstOrNull {
                it.eligible && it.scope == currentScope && it.source == key.source && it.kind == key.kind
            }
            val token = if (ticket == null) 0L else prepareScopedRestore(player, menu, ticket.previousToken)
            val session = access.banks.values.firstOrNull { it.session?.token == token }?.session
            session?.batchRequestId = requestId
            CarriedAccessModel.SavedRestoreResult(key.source, token, if (token > 0) 0 else 4,
                key.kind, session?.bankId ?: -1)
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
            it.scope == currentScope && (it.source == source.address || ender && it.kind == CarriedKind.ENDER)
        }
        discardTickets(access) {
            it.scope == currentScope && it.eligible &&
                (it.source == source.address || it.sourceStack === stack || ender && it.kind == CarriedKind.ENDER)
        }
    }

    @JvmStatic fun closeMenu(menu: InventoryMenu) {
        val access = controller(menu)
        access.dynamic.clear() // Revoke the lease before any carried-close callbacks, even though this Menu is reused.
        cancelRestoreBatch(menu)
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
        if (menu is InventoryMenu) { closeNativeMenu(player); return }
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
        endManaged(menu)
        if (nativeMenuClosed && controller(player.inventoryMenu).transientHost === menu)
            controller(player.inventoryMenu).transientHost = null
    }

    /** Lifecycle handoff freezes preferences, not old authority or old object references. */
    @JvmStatic fun clearPlayer(player: ServerPlayer) {
        val access = controller(player.inventoryMenu)
        access.dynamic.clear()
        access.transientHost?.let { controller(it).dynamic.clear() }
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
        nativeInventory.resetQuickCraft(menu)
        access.invalidations += State(0, session.token, session.source, session.closeStatus, session.kind,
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
        if (player.containerMenu !== player.inventoryMenu && (inventoryAccess.epoch > 0 || inventoryAccess.commandHost != null) && inventoryAccess.operationDepth == 0)
            closeMenu(player.inventoryMenu)
        inventoryAccess.transientHost?.takeIf { it !== player.containerMenu }?.let { closeHostMenu(player, it) }
        access.restoreTickets.values.filterNot(::valid).forEach { ticket ->
            // A live proof that becomes invalid is cancelled, not a handoff mismatch to report.
            forgetCatalogSource(access, ticket.source, ticket.scope)
            removeTicket(access, ticket.previousToken)
        }
        liveSessions(player).forEach {
            if (!valid(it)) revoke(it.menu, it)
        }
        val menu = player.containerMenu
        if (supportsMenu(menu)) {
            val current = controller(menu)
            if (current.owner === player && current.dynamic.hasExpansions && !mayInteract(player, menu))
                clearDynamicSlots(menu, current)
        }
    }

    /** Called by a guarded provider on its actual backing write, while the old reference is still installed. */
    @JvmStatic fun beforeSourceWrite(player: ServerPlayer, source: SourceAddress, replacement: ItemStack) {
        val menu = player.inventoryMenu ?: return
        val access = controller(menu).restoreIntents ?: return
        if (access.loading || CarriedLocations.resolve(player, source)?.stack === replacement) return
        beforeSourcePlacement(player, access, source, replacement)
        forgetCatalogSource(access, source)
        access.frozenSources[source]?.takeIf { it.stack !== replacement }?.let { cancelFrozen(player, it) }
        discardTickets(access) { it.source == source && it.sourceStack !== replacement }
        liveSessions(player).filter { it.source == source && it.sourceStack !== replacement }
            .forEach { revoke(it.menu, it) }
    }

    /** The destination is outside the provider; only moved tracked stacks matter here. */
    @JvmStatic fun beforeNonSourceWrite(player: ServerPlayer, replacement: ItemStack) {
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

    private fun valid(session: BankSession): Boolean = resolveSessionSource(session) != null

    private fun resolveSessionSource(session: BankSession): LocatedSource? {
        val access = controller(session.menu)
        if (!mayInteract(session.player, session.menu) || access.epoch != session.epoch ||
            access.owner !== session.player || access.banks[session.bankId]?.session !== session) return null
        return resolveSource(session)
    }

    private fun validSource(session: BankSession): Boolean = resolveSource(session) != null

    private fun resolveSource(session: BankSession): LocatedSource? =
        CarriedLocations.resolve(session.player, session.source)?.takeIf { located ->
            val stack = located.stack
            session.kind.enabled() && stack === session.sourceStack && stack.count == session.sourceCount &&
                session.kind.acceptsSource(located.address, stack) &&
                (session.kind == CarriedKind.ENDER ||
                    stack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) == session.shulkerContents)
        }

    private fun valid(ticket: RestoreTicket): Boolean =
        mayRetainSource(ticket.player) && validSource(ticket)

    private fun validSource(ticket: RestoreTicket): Boolean =
        CarriedLocations.resolve(ticket.player, ticket.source)?.let { validSource(ticket, it) } == true

    private fun validSource(ticket: RestoreTicket, located: LocatedSource): Boolean {
        val stack = located.stack
        return ticket.kind.enabled() && stack === ticket.sourceStack && stack.count == ticket.sourceCount &&
            ticket.kind.acceptsSource(located.address, stack) && stack.save(ticket.player.registryAccess()) == ticket.expected &&
            (ticket.kind == CarriedKind.ENDER ||
                stack.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY) == ticket.shulkerContents)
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
        if (handoff) discardTickets(access) { ticket ->
            player.isSpectator || player.gameMode.isCreative || !validSource(ticket)
        } else {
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
        access.restoreTickets.values.sortedBy { it.order }.forEach { ticket ->
            if (ticket.expected.sizeInBytes() > MAX_SAVED_SOURCE_BYTES) return@forEach
            entries.add(savedEntry(SavedSourceKey(ticket.source, ticket.kind, ticket.scope), ticket.expected))
            if (data.sizeInBytes() > MAX_SAVED_RECORD_BYTES) entries.removeAt(entries.size - 1)
        }
        nativeInventory.archive(player).put(RESTORE_DATA_KEY, data)
    }

    private fun savedEntry(key: SavedSourceKey, expected: Tag) = CompoundTag().apply {
        put("source", CompoundTag().apply {
            putString("domain", key.source.domain.toString())
            putInt("position", key.source.position)
        })
        putString("kind", key.kind.name)
        putString("scope", key.scope.name)
        put("expected", expected.copy())
    }

    private fun readSource(entry: CompoundTag): SourceAddress? {
        val source = entry.get("source") as? CompoundTag ?: return null
        if (!source.contains("domain", Tag.TAG_STRING.toInt()) || !source.contains("position", Tag.TAG_INT.toInt())) return null
        val text = source.getString("domain")
        val domain = ResourceLocation.tryParse(text)?.takeIf { it.toString() == text } ?: return null
        return SourceAddress(domain, source.getInt("position")).takeIf(CarriedLocations::isKnown)
    }

    private data class SavedSource(val key: SavedSourceKey, val expected: CompoundTag)
    private data class AddressedEntry(val source: SourceAddress, val scope: RestoreScope, val tag: CompoundTag)

    private fun savedEntries(player: ServerPlayer): List<SavedSource> {
        val data = nativeInventory.archive(player).getCompound(RESTORE_DATA_KEY)
        if (!data.contains("version", Tag.TAG_INT.toInt()) || data.getInt("version") != RESTORE_DATA_VERSION ||
            !data.hasUUID("owner") || data.getUUID("owner") != player.uuid || data.get("sources") !is ListTag) return emptyList()
        val entries = data.getList("sources", Tag.TAG_COMPOUND.toInt())
        if (entries.size > SOURCE_SLOT_COUNT * RestoreScope.entries.size || data.sizeInBytes() > MAX_SAVED_RECORD_BYTES) return emptyList()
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
            if (sources[scope to source] != 1 || counts.getValue(scope) > SOURCE_SLOT_COUNT) return@mapNotNull null
            val kind = CarriedKind.entries.firstOrNull { it.name == tag.getString("kind") } ?: return@mapNotNull null
            if (!kind.allowsSource(source) || kind == CarriedKind.ENDER && enders[scope] != 1) return@mapNotNull null
            val expected = tag.get("expected") as? CompoundTag ?: return@mapNotNull null
            if (expected.sizeInBytes() > MAX_SAVED_SOURCE_BYTES) return@mapNotNull null
            SavedSource(SavedSourceKey(source, kind, scope), expected)
        }
    }

    private fun equivalentSource(player: ServerPlayer, entry: SavedSource): LocatedSource? {
        val key = entry.key
        if (player.isSpectator || player.gameMode.isCreative || !key.kind.enabled()) return null
        return CarriedLocations.resolve(player, key.source)?.takeIf {
            key.kind.acceptsSource(it.address, it.stack) && it.stack.save(player.registryAccess()) == entry.expected
        }
    }

    private fun pruneFrozen(player: ServerPlayer) {
        val access = restore(player)
        val entries = ListTag()
        val retained = mutableSetOf<SourceAddress>()
        savedEntries(player).forEach { entry ->
            val source = equivalentSource(player, entry) ?: return@forEach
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
        override fun beforeCount(count: Int) {
            if (count != stack.count) owner.get()?.let { cancelFrozen(it, this) }
        }
    }

    private fun bindFrozenSources(player: ServerPlayer) {
        val access = restore(player)
        savedEntries(player).forEach { entry ->
            if (entry.key.source in access.frozenSources) return@forEach
            val source = equivalentSource(player, entry) ?: return@forEach
            val guard = FrozenSourceGuard(player, source.address, source.stack)
            access.frozenSources[source.address] = guard
            (source.stack as FrozenSourceCarrier).`latticeui$setFrozenSource`(guard)
        }
    }

    private fun releaseFrozen(access: PlayerRestoreIntents, guard: FrozenSourceGuard) {
        access.frozenSources.remove(guard.source)
        val carrier = guard.stack as FrozenSourceCarrier
        if (carrier.`latticeui$getFrozenSource`() === guard) carrier.`latticeui$setFrozenSource`(null)
    }

    private fun cancelFrozen(player: ServerPlayer, guard: FrozenSourceGuard) {
        val access = restore(player)
        if (access.frozenSources[guard.source] !== guard) return
        releaseFrozen(access, guard)
        val entries = nativeInventory.archive(player).getCompound(RESTORE_DATA_KEY).getList("sources", Tag.TAG_COMPOUND.toInt())
        for (index in entries.size - 1 downTo 0) if (readSource(entries.getCompound(index)) == guard.source) entries.removeAt(index)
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
        nativeInventory.archive(player).remove(RESTORE_DATA_KEY)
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
        access.savedCatalog = saved.map { it.key }
        saved.forEach { entry ->
            val source = equivalentSource(player, entry) ?: return@forEach
            val ticket = RestoreTicket(player, source.address, source.stack, -nextToken.incrementAndGet(),
                entry.key.kind, entry.expected.copy(), true, scope = entry.key.scope)
            registerTicket(ticket)
        }
        saveNative(player)
    }

    /** Clone event follows the actual native inventory handoff (including mods' earlier event copies). */
    fun clonePlayer(old: ServerPlayer, next: ServerPlayer) {
        clearPlayer(old)
        val catalog = savedEntries(old).map { it.key }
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
        val dynamicTarget = operationDynamicCell(menu, slot)
        val identity = dynamicTarget?.entry?.identity
        val touched = if (identity != null && identity.storage === player.inventory && identity.cell in 0 until SOURCE_SLOT_COUNT)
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
                                      dynamicTarget: DynamicSlotTarget? = null, dynamicCollectionScope: List<DynamicSlotGroupRef> = emptyList()): Boolean {
        val menu = player.containerMenu
        if (!supportsMenu(menu)) return false
        val access = controller(menu)
        val ready = accesses(player).filter { it.ready }.map { it.token }.toSet()
        val dynamicSlot = if (dynamicTarget == null) null else access.dynamic.target(dynamicTarget) ?: return false
        val operation = if (access.dynamic.hasExpansions) access.dynamic.operation() else null
        val slot = if (dynamicSlot == null) address else
            firstDynamicSlot(menu) + (operation?.cells?.indexOfFirst {
                it.module == dynamicTarget!!.moduleType && it.entry === dynamicSlot
            }?.takeIf { it >= 0 } ?: return false)
        if (!access.intentDispatch || !mayInteract(player, menu) || access.operationDepth != 0 || containerId != menu.containerId || access.epoch <= 0 ||
            ready.isEmpty() && !access.dynamic.hasExpansions && access.banks.values.any { it.session?.ready == false } ||
            tokens.size > SOURCE_SLOT_COUNT || tokens.toSet().size != tokens.size || tokens.toSet() != ready ||
            collectionScope.size > SOURCE_SLOT_COUNT || type != ClickType.PICKUP_ALL &&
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
        val dynamicCollection = access.dynamic.collection(dynamicCollectionScope) ?: return false
        val bankTarget = dynamicSlot == null && slot >= nativeSlotCount(menu)
        if (bankTarget && access.banks[(slot - nativeSlotCount(menu)) / SLOT_COUNT]?.session?.ready != true) return false
        if (bankTarget && !hasStandardClickPolicy(menu) && type in listOf(ClickType.PICKUP_ALL, ClickType.QUICK_CRAFT)) {
            nativeInventory.resetQuickCraft(menu)
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable("screen.latticeui.shared.special_click_policy"), true)
            return false
        }
        access.dynamicOperation = operation
        access.dynamicPickupRejected = false
        access.authorized = true
        beginOperation(menu)
        try {
            if (!beforeClick(player, menu, slot, button, type)) return false
            if (dynamicSlot != null && !operationDynamicSlotUsable(menu, dynamicSlot.slot)) return false
            access.operationCandidates = if (type == ClickType.PICKUP_ALL) collectView(menu, collection, dynamicCollection) else null
            nativeInventory.click(menu, bankTarget || dynamicSlot != null, slot, button, type, player)
            return !access.dynamicPickupRejected
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath ||
                dynamicTarget == null && dynamicCollection.isEmpty() && access.dynamicDrag == null) throw failure
            access.dynamic.invalidateFailedAction(operation, failure)
            return false
        } finally {
            access.operationCandidates = null
            access.dynamicOperation = null
            access.dynamicPickupRejected = false
            endOperation(menu)
            access.authorized = false
            access.revision++
        }
    }

    /** Bank Shift reaches only the real player's main/hotbar; original targets keep native Shift. */
    @JvmStatic fun quickMoveFromContainer(menu: AbstractContainerMenu, player: Player, index: Int): ItemStack {
        val slot = operationTarget(menu, index) ?: return ItemStack.EMPTY
        if (!operationDynamicSlotUsable(menu, slot) || !slot.hasItem() || !slot.mayPickup(player) || player is ServerPlayer &&
            (menu !== player.containerMenu || !controller(menu).authorized)) return ItemStack.EMPTY
        // The shared host borrows the backpack's native Shift range, not its authority.
        if (menu !== player.inventoryMenu && !hasNativeShape(player.inventoryMenu)) return ItemStack.EMPTY
        val dynamic = operationDynamicCell(menu, index)
        if (dynamic != null) {
            val identity = dynamic.entry.identity
            if (identity.storage === player.inventory && identity.cell in 0 until SOURCE_SLOT_COUNT) return ItemStack.EMPTY
            // Loop against current authority, not vanilla's unqualified getItem after a callback
            // that may have retired/shrunk the source. Destination is the same native route.
            do {
                val moved = nativeInventory.moveDynamicToPlayer(menu, player, slot)
            } while (!moved.isEmpty && operationDynamicSlotUsable(menu, slot) && ItemStack.isSameItem(slot.item, moved))
            return ItemStack.EMPTY
        }
        val item = slot.item
        val before = item.copy()
        if (!nativeInventory.moveToPlayer(menu, player, item)) return ItemStack.EMPTY
        if (item.isEmpty) slot.setByPlayer(ItemStack.EMPTY, before) else slot.setChanged()
        slot.onTake(player, item)
        return before
    }

    class CarriedMenuSession internal constructor(private val shared: MenuState) : com.nullsora.latticeui.shared.menu.MenuProjection {
        internal var commandHost: HostStage? = null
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
        internal var operationCandidates: List<Slot>? = null
        internal val dynamic = DynamicModuleInventory()
        internal var dynamicOperation: DynamicModuleInventory.Operation? = null
        internal var dynamicPickupRejected = false
        internal var transientHost: AbstractContainerMenu? = null
        internal var closed = false
        internal var intentDispatch = false
        internal val invalidations = mutableListOf<State>()
        internal var operationDepth = 0
        internal var resetAfterOperation = false
        internal var removedCursorOwner: ServerPlayer? = null
        internal var dynamicDrag: DynamicDrag? = null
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
        val frozenSources = linkedMapOf<SourceAddress, FrozenSourceGuard>()
    }

    internal data class PendingRestoreBatch(val requestId: Long, val tokens: List<Long>)
    internal data class SavedSourceKey(val source: SourceAddress, val kind: CarriedKind, val scope: RestoreScope)

    internal class RestoreTicket(val player: ServerPlayer, val source: SourceAddress, val sourceStack: ItemStack,
                                 val previousToken: Long, val kind: CarriedKind, var expected: Tag, var eligible: Boolean,
                                 val grantMenu: AbstractContainerMenu? = null, val grantEpoch: Long = 0,
                                 val scope: RestoreScope = grantMenu?.let { scope(it) } ?: RestoreScope.BACKPACK) {
        constructor(session: BankSession) : this(session.player, session.source, session.sourceStack,
            session.token, session.kind, session.sourceStack.save(session.player.registryAccess()), false, session.menu, session.epoch)
        val grantContainerId = grantMenu?.containerId ?: -1
        val sourceCount = sourceStack.count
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
                               val kind: CarriedKind,
                                var ready: Boolean = false) {
        val sourceCount = sourceStack.count
        val epoch = controller(menu).epoch
        var closeStatus = 5
        var batchRequestId = 0L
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

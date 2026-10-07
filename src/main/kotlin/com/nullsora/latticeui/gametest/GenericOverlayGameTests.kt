package com.nullsora.latticeui.gametest

import com.mojang.authlib.GameProfile
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.sharedOverlaySnapshot
import com.nullsora.latticeui.server.SharedOverlayPackets
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.buffer.Unpooled
import net.minecraft.core.BlockPos
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.level.GameType
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import net.neoforged.neoforge.items.ItemStackHandler
import net.neoforged.neoforge.items.SlotItemHandler
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper
import java.util.UUID

@GameTestHolder("latticeui") @PrefixGameTestTemplate(false)
object GenericOverlayGameTests {
    private fun check(value: Boolean, message: String) { if (!value) throw GameTestAssertException(message) }
    private fun withPlayer(helper: GameTestHelper, test: (ServerPlayer) -> Unit) {
        val cookie = CommonListenerCookie.createInitial(GameProfile(UUID.randomUUID(), "generic-test"), false)
        val player = ServerPlayer(helper.level.server, helper.level, cookie.gameProfile(), cookie.clientInformation())
        val channel = EmbeddedChannel(Connection(PacketFlow.SERVERBOUND))
        helper.level.server.playerList.placeNewPlayer(channel.pipeline().get(Connection::class.java), player, cookie)
        player.setGameMode(GameType.SURVIVAL); player.moveTo(helper.absolutePos(BlockPos.ZERO), 0f, 0f)
        try { test(player) } finally { player.closeContainer(); helper.level.server.playerList.remove(player); channel.finishAndReleaseAll() }
    }
    private fun box(count: Int) = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY); items[0] = ItemStack(Items.DIAMOND, count)
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }
    private open class StandardMachine(player: ServerPlayer) : AbstractContainerMenu(null, 7) {
        val stock = SimpleContainer(1)
        val handler = ItemStackHandler(1)
        var takes = 0; var shifts = 0
        init {
            addSlot(object : Slot(stock, 0, 13, 19) {
                override fun onTake(player: Player, item: ItemStack) {
                    check(slots.size == 3 && getSlot(0) === this && index == 0 && x == 13 && y == 19, "callback sees original table")
                    takes++; super.onTake(player, item)
                }
            })
            addSlot(SlotItemHandler(handler, 0, 37, 23))
            addSlot(Slot(player.inventory, 10, 51, 47)) // Not tail 36; source9 is absent.
        }
        override fun stillValid(player: Player) = true
        override fun quickMoveStack(player: Player, index: Int): ItemStack {
            check(index == 0, "native Shift receives only native index")
            shifts++; val before = getSlot(0).item.copy()
            if (!moveItemStackTo(getSlot(0).item, 2, 3, false)) return ItemStack.EMPTY
            getSlot(0).setChanged(); return before
        }
    }
    private class Capture : ContainerSynchronizer {
        val sizes = mutableListOf<Int>(); val deltas = mutableListOf<Int>()
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) { sizes += items.size }
        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { deltas += slot }
        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
    }
    private class AliasMachine(player: ServerPlayer) : AbstractContainerMenu(null, 7) {
        val stock = SimpleContainer(1); val handler = ItemStackHandler(1)
        var drags = 0; var collects = 0
        init {
            addSlot(Slot(stock, 0, 13, 19)); addSlot(SlotItemHandler(handler, 0, 37, 23))
            addSlot(SlotItemHandler(handler, 0, 55, 23)) // Two genuine framework views of one stock cell.
            addSlot(Slot(player.inventory, 10, 51, 47))
        }
        override fun stillValid(player: Player) = true
        override fun quickMoveStack(player: Player, index: Int) = ItemStack.EMPTY
        override fun canDragTo(slot: Slot): Boolean { drags++; return true }
        override fun canTakeItemForPickAll(item: ItemStack, slot: Slot): Boolean { collects++; return true }
    }
    private class LockedMachine(player: ServerPlayer) : StandardMachine(player) {
        var denials = 0
        override fun clicked(slot: Int, button: Int, type: ClickType, player: Player) {
            check(slot < slots.size || slot == -999, "no virtual address enters a real unknown clicked override")
            denials++ // The only permission guard; all Slot predicates remain permissive.
        }
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun vanillaPacketCannotReachMutatingOverrideDuringPublicPendingReadyOrReentrantIntent(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            var calls = 0; var reenter = false
            val menu = object : StandardMachine(player) {
                override fun clicked(slot: Int, button: Int, type: ClickType, who: Player) {
                    calls++ // Deliberately does NOT call super, and none of its guards can help.
                    if (reenter) {
                        reenter = false
                        player.connection.handleContainerClick(ServerboundContainerClickPacket(7, stateId, 0, 0, ClickType.PICKUP, ItemStack.EMPTY, Int2ObjectOpenHashMap()))
                    }
                    if (slot == 2) {
                        check(CarriedContainerAccess.accesses(player).none { it.sourceInventoryIndex == 10 } && player.inventory.getItem(10).`is`(Items.SHULKER_BOX),
                            "source authority is withdrawn BEFORE the no-super virtual override moves its actual reference")
                        carried = player.inventory.removeItem(10, 64)
                    } else carried = stock.removeItem(0, 64)
                }
            }; player.containerMenu = menu
            fun packet() = player.connection.handleContainerClick(ServerboundContainerClickPacket(7, menu.stateId, 0, 0, ClickType.PICKUP, ItemStack.EMPTY, Int2ObjectOpenHashMap()))
            menu.stock.setItem(0, ItemStack(Items.DIAMOND, 3)); packet()
            check(calls == 1 && menu.carried.count == 3, "unmanaged real packet still virtually dispatches original machine clicked")
            menu.carried = ItemStack.EMPTY; menu.stock.setItem(0, ItemStack(Items.DIAMOND, 5)); player.inventory.setItem(9, box(4))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            packet()
            check(calls == 1 && menu.carried.isEmpty && menu.stock.getItem(0).count == 5,
                "real listener must reject vanilla packet BEFORE no-super clicked override during pending")
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "packet fixture Ready")
            packet()
            check(calls == 1 && menu.carried.isEmpty && menu.stock.getItem(0).count == 5, "Ready does not authorize unversioned packets")
            val stock = sharedOverlaySnapshot(player); reenter = true
            val receipt = SharedOverlayPackets.intentOnServer(player, SharedOverlayPackets.Intent(7, stock.epoch, stock.revision, 1,
                listOf(grant.token), 0, 0, ClickType.PICKUP, menu.stateId))
            check(receipt.status == 0 && calls == 2 && menu.carried.count == 5 && menu.stock.isEmpty,
                "serial native event preserves override once; reentrant unversioned listener packet remains blocked")
            val after = sharedOverlaySnapshot(player)
            check(after.cursor.count == 5 && after.banks.single().items[0].count == 4, "actual cursor and authorized stock remain associated")
            player.inventory.setItem(0, menu.carried.copy()); menu.carried = ItemStack.EMPTY
            player.inventory.setItem(10, box(6))
            val sourceGrant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(10, 2, 7))
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(sourceGrant.token)), "native source grant Ready")
            val beforeSource = sharedOverlaySnapshot(player)
            val sourceReceipt = SharedOverlayPackets.intentOnServer(player, SharedOverlayPackets.Intent(7, beforeSource.epoch, beforeSource.revision, 2,
                listOf(grant.token, sourceGrant.token), 2, 0, ClickType.PICKUP, menu.stateId))
            check(sourceReceipt.status == 0 && calls == 3 && sourceReceipt.stock.cursor.`is`(Items.SHULKER_BOX) &&
                sourceReceipt.stock.playerInventory[10].isEmpty() && sourceReceipt.stock.banks.single().token == grant.token,
                "no-super native source movement emits consistent revoked-bank, real player stock and sole cursor correction")
        }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun receiptCorrectsRealOffhandAndMissingPlayerShiftStockNotJustHostSlots(helper: GameTestHelper) {
        withPlayer(helper) { player -> withPlayer(helper) { foreign ->
            val menu = StandardMachine(player); player.containerMenu = menu
            player.inventory.setItem(9, box(8)); player.inventory.setItem(40, ItemStack(Items.APPLE, 3))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "player correction Ready")
            var sequence = 0L
            fun intent(type: ClickType, button: Int): SharedOverlayPackets.Snapshot {
                val before = sharedOverlaySnapshot(player)
                return SharedOverlayPackets.intentOnServer(player, SharedOverlayPackets.Intent(7, before.epoch, before.revision, ++sequence,
                    listOf(grant.token), 3, button, type, menu.stateId))
            }
            val swapped = intent(ClickType.SWAP, 40)
            check(swapped.status == 0 && swapped.stock.playerInventory.size == 41 && swapped.stock.playerInventory[40].`is`(Items.DIAMOND) &&
                swapped.stock.playerInventory[40].count == 8 && swapped.stock.banks.single().items[0].`is`(Items.APPLE),
                "actual captured authoritative F receipt must contain offhand which host never displays or predicts")
            val shifted = intent(ClickType.QUICK_MOVE, 0)
            check(shifted.status == 0 && shifted.stock.playerInventory[8].count == 3 && shifted.stock.playerInventory[8].`is`(Items.APPLE) &&
                menu.slots.none { it.container === player.inventory && it.containerSlot in listOf(8, 40) } && shifted.stock.banks.single().items[0].isEmpty(),
                "bank Shift receipt corrects real missing destination as well as bank and sole cursor")
            val buffer = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess())
            try {
                SharedOverlayPackets.Snapshot.CODEC.encode(buffer, shifted)
                val wire = SharedOverlayPackets.Snapshot.CODEC.decode(buffer)
                check(wire.stock.owner == player.uuid && wire.stock.playerInventory.size == 41 && wire.stock.playerInventory[40].count == 8 && wire.stock.playerInventory[8].count == 3 && wire.nativeStateId == menu.stateId,
                    "actual bounded codec retains nonempty missing/offhand correction with same native state association")
                var invalidSizeRejected = false
                try { SharedOverlayPackets.Snapshot.CODEC.encode(buffer, shifted.copy(stock = shifted.stock.copy(playerInventory = shifted.stock.playerInventory + ItemStack.EMPTY))) }
                catch (expected: IllegalArgumentException) { invalidSizeRejected = true }
                check(invalidSizeRejected, "player correction codec never accepts a guessed/oversized inventory slot vector")
            } finally { buffer.release() }
            val otherMenu = StandardMachine(foreign); foreign.containerMenu = otherMenu
            foreign.inventory.setItem(9, box(11))
            val otherGrant = CarriedContainerPackets.openOnServer(foreign, CarriedContainerPackets.Open(9, 1, 7))
            check(CarriedContainerPackets.readyOnServer(foreign, CarriedContainerPackets.Ready(otherGrant.token)), "foreign correction Ready")
            val denied = SharedOverlayPackets.intentOnServer(foreign, SharedOverlayPackets.Intent(7, shifted.stock.epoch, shifted.stock.revision,
                sequence + 1, listOf(grant.token), 3, 40, ClickType.SWAP, otherMenu.stateId))
            check(denied.status != 0 && denied.stock.owner == foreign.uuid && denied.stock.playerInventory[40].isEmpty() && foreign.inventory.getItem(40).isEmpty() && player.inventory.getItem(40).count == 8,
                "other connection cannot use this host epoch to alter or obtain its real player stock")
        } }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun realPlayerHandlerSourceViewNeverUsesItsPlaceholderContainer(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = object : AbstractContainerMenu(null, 7) {
                init {
                    addSlot(SlotItemHandler(PlayerMainInvWrapper(player.inventory), 9, 21, 17))
                    addSlot(SlotItemHandler(ItemStackHandler(1), 0, 43, 17))
                }
                override fun stillValid(player: Player) = true
                override fun quickMoveStack(player: Player, index: Int) = ItemStack.EMPTY
            }
            player.containerMenu = menu; player.inventory.setItem(9, box(5))
            check(CarriedContainerAccess.sourceInventoryIndex(menu.getSlot(0), player.inventory) == 9 &&
                CarriedContainerAccess.sourceInventoryIndex(menu.getSlot(1), player.inventory) == null,
                "source UI resolves exact real player stock identity through standard handler view, never guesses from placeholder")
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "handler source Ready")
            check(CarriedContainerAccess.click(player, listOf(grant.token), 0, 0, ClickType.PICKUP, 7) &&
                menu.carried.`is`(Items.SHULKER_BOX) && CarriedContainerAccess.accesses(player).isEmpty() && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "native handler source pickup withdraws access and does not move an unrelated placeholder stock")
        }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun all36AbsentSourcesHaveIndependentActiveSlotsStableAddressesAndPlayerIsolation(helper: GameTestHelper) {
        withPlayer(helper) { player -> withPlayer(helper) { other ->
            val menu = StandardMachine(player); player.containerMenu = menu
            val otherMenu = StandardMachine(other); other.containerMenu = otherMenu
            val original = menu.slots.toList()
            val grants = (0 until 36).map { source ->
                player.inventory.setItem(source, box(source + 1))
                CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, source + 1L, 7)).also {
                    check(it.status == 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)), "36 direct sources Ready $source")
                }
            }
            val slots = CarriedContainerAccess.externalSlots(menu)
            check(slots.size == 972 && slots.map { it.index }.toSet().size == 972 && slots.map { it.index } == (3 until 975).toList() &&
                menu.slots.size == 3 && original.indices.all { menu.getSlot(it) === original[it] }, "only 36 active independent banks, original three machine cells never replaced")
            check(sharedOverlaySnapshot(player).banks.map { it.items[0].count } == (1..36).toList(), "36 actual separate stocks")
            other.inventory.setItem(9, box(11))
            val foreign = CarriedContainerPackets.openOnServer(other, CarriedContainerPackets.Open(9, 1, 7))
            check(CarriedContainerPackets.readyOnServer(other, CarriedContainerPackets.Ready(foreign.token)), "second player Ready")
            check(CarriedContainerAccess.externalSlots(otherMenu).none { it === slots[0] } &&
                !CarriedContainerAccess.click(player, listOf(foreign.token), 3, 0, ClickType.PICKUP, 7) &&
                !CarriedContainerAccess.click(other, grants.map { it.token }, 3, 0, ClickType.PICKUP, 7), "real bank Slots and authority never cross players with same host ID")
            val before = grants[12]
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(before.token))
            check(CarriedContainerAccess.externalSlots(menu).size == 945, "close removes only its 27 external Slots")
            val after = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(12, 40, 7))
            check(after.bankId == before.bankId && after.token != before.token && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(after.token)), "address reuse new token")
            check(CarriedContainerAccess.externalSlots(menu).filter { it.index !in 327..353 }.all { current -> slots.any { it === current } } &&
                !CarriedContainerAccess.click(player, grants.map { it.token }, 327, 0, ClickType.PICKUP, 7) &&
                sharedOverlaySnapshot(player).banks.first { it.bankId == after.bankId }.items[0].count == 13 && sharedOverlaySnapshot(other).banks.single().items[0].count == 11,
                "other active real slots stay stable, old reused token cannot write, unrelated player unchanged")
        } }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun standardBankSwapThrowShiftSingleCandidateAndNativePolicyCallbacks(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = AliasMachine(player); player.containerMenu = menu
            player.inventory.setItem(9, box(8)); player.inventory.setItem(0, ItemStack(Items.APPLE, 3))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "bank advanced Ready")
            fun click(slot: Int, type: ClickType, button: Int = 0) = check(CarriedContainerAccess.click(player, listOf(grant.token), slot, button, type, 7), "real bank $type $slot")
            click(4, ClickType.SWAP)
            check(player.inventory.getItem(0).count == 8 && player.inventory.getItem(0).`is`(Items.DIAMOND) &&
                sharedOverlaySnapshot(player).banks.single().items[0].`is`(Items.APPLE), "number swap uses real hotbar with sole empty cursor")
            click(4, ClickType.THROW)
            check(sharedOverlaySnapshot(player).banks.single().items[0].count == 2 && player.inventory.getItem(0).count == 8 && menu.carried.isEmpty, "bank throw actually removes one without changing native stock")
            click(4, ClickType.QUICK_MOVE)
            check(sharedOverlaySnapshot(player).banks.single().items[0].isEmpty && player.inventory.getItem(8).count == 2 && menu.stock.isEmpty && menu.handler.getStackInSlot(0).isEmpty,
                "bank Shift moves to real player inventory even though host lacks those native destination slots")
            menu.carried = ItemStack(Items.DIAMOND, 7)
            click(-999, ClickType.QUICK_CRAFT, AbstractContainerMenu.getQuickcraftMask(0, 0))
            click(5, ClickType.QUICK_CRAFT, AbstractContainerMenu.getQuickcraftMask(1, 0))
            click(-999, ClickType.QUICK_CRAFT, AbstractContainerMenu.getQuickcraftMask(2, 0))
            check(menu.carried.isEmpty && sharedOverlaySnapshot(player).banks.single().items[1].count == 7 && menu.drags > 0,
                "single-candidate native private recursion resolves real external Slot and keeps native policy callback")
            menu.handler.setStackInSlot(0, ItemStack(Items.DIAMOND, 3)); menu.carried = ItemStack(Items.DIAMOND)
            click(6, ClickType.PICKUP_ALL)
            check(menu.carried.count == 11 && menu.handler.getStackInSlot(0).isEmpty && sharedOverlaySnapshot(player).banks.single().items[1].isEmpty && menu.collects > 0,
                "real handler aliases collect once and virtual dispatch retains canTakeItemForPickAll")
        }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun publicHostCountReplacementTopologyAndOverrideRemovedWithdrawBeforeCleanup(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            var removedObserved = false
            val menu = object : StandardMachine(player) {
                override fun removed(player: Player) {
                    check(CarriedContainerAccess.externalSlots(this).isEmpty() && CarriedContainerAccess.accesses(player as ServerPlayer).isEmpty(), "close revokes BEFORE unknown removed override")
                    removedObserved = true
                    super.removed(player)
                }
            }; player.containerMenu = menu
            val source = box(5); player.inventory.setItem(9, source)
            fun open(request: Long): Long {
                val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, request, 7))
                check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "lifecycle Ready")
                return grant.token
            }
            val first = open(1); source.count = 2
            check(CarriedContainerAccess.externalSlots(menu).isEmpty() && !CarriedContainerAccess.click(player, listOf(first), 3, 0, ClickType.PICKUP, 7), "source count pre-write revokes")
            source.count = 1
            val second = open(2); val replacement = box(13); player.inventory.setItem(9, replacement)
            check(CarriedContainerAccess.externalSlots(menu).isEmpty() && replacement.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 13 &&
                !CarriedContainerAccess.click(player, listOf(second), 3, 0, ClickType.PICKUP, 7), "replacement pre-write revokes, never saved stale backing over new source")
            val third = open(3)
            player.closeContainer()
            check(removedObserved && !CarriedContainerAccess.click(player, listOf(third), 3, 0, ClickType.PICKUP, 7), "actual ServerPlayer close bridge handles removed override")
            val changed = StandardMachine(player); player.containerMenu = changed
            val fourth = open(4); changed.slots[0] = Slot(SimpleContainer(1), 0, 13, 19)
            check(sharedOverlaySnapshot(player).banks.isEmpty() && !CarriedContainerAccess.click(player, listOf(fourth), 3, 0, ClickType.PICKUP, 7) &&
                replacement.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 13, "same-size Slot replacement invalidates topology and old authority without source data loss")
        }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun proactiveReadyBankSnapshotCodecAndExceptionScopeCleanup(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            var throwOnce = true
            val menu = object : StandardMachine(player) {
                override fun canTakeItemForPickAll(item: ItemStack, slot: Slot): Boolean {
                    if (throwOnce) { throwOnce = false; throw IllegalStateException("intent fixture callback") }
                    return true
                }
            }; player.containerMenu = menu
            player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST)); player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 5))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            check(SharedOverlayPackets.synchronizeOnServer(player) == null && sharedOverlaySnapshot(player).banks.isEmpty() && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "pending Open never emits independent stock or registers real public Slots")
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "Ready snapshot")
            val ready = requireNotNull(SharedOverlayPackets.synchronizeOnServer(player))
            val buffer = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess())
            try {
                SharedOverlayPackets.Snapshot.CODEC.encode(buffer, ready)
                val decoded = SharedOverlayPackets.Snapshot.CODEC.decode(buffer)
                check(decoded.containerId == 7 && decoded.stock.epoch == ready.stock.epoch && decoded.nativeStateId == menu.stateId &&
                    decoded.stock.banks.single().token == grant.token && decoded.stock.banks.single().items[0].count == 5 && decoded.stock.cursor.isEmpty,
                    "actual independent snapshot codec retains host/epoch/revision/token/native state and nonempty stock")
            } finally { buffer.release() }
            check(SharedOverlayPackets.synchronizeOnServer(player, true) == null, "unchanged ticks do not emit duplicate stock")
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 8))
            val changed = requireNotNull(SharedOverlayPackets.synchronizeOnServer(player, true))
            check(changed.stock.revision > ready.stock.revision && changed.stock.banks.single().items[0].count == 8 &&
                SharedOverlayPackets.synchronizeOnServer(player, true) == null, "proactive external ender correction emitted once without intent or recursive send")
            menu.stock.setItem(0, ItemStack(Items.DIAMOND, 3)); menu.carried = ItemStack(Items.DIAMOND)
            val before = sharedOverlaySnapshot(player)
            val request = SharedOverlayPackets.Intent(7, before.epoch, before.revision, 1, listOf(grant.token), 4, 0, ClickType.PICKUP_ALL, menu.stateId)
            val intentBuffer = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess())
            val decodedRequest = try { SharedOverlayPackets.Intent.CODEC.encode(intentBuffer, request); SharedOverlayPackets.Intent.CODEC.decode(intentBuffer) }
                finally { intentBuffer.release() }
            check(decodedRequest == request, "intent codec preserves full serial/native association without stock authority")
            var threw = false
            try { SharedOverlayPackets.intentOnServer(player, decodedRequest) }
            catch (expected: IllegalStateException) { threw = expected.message == "intent fixture callback" }
            check(threw && menu.carried.count == 1 && menu.stock.getItem(0).count == 3, "real callback exception occurs before take")
            menu.clicked(0, 0, ClickType.PICKUP, player)
            check(menu.stock.getItem(0).count == 3 && menu.carried.count == 1, "exception did not leak authorization into unversioned native clicks")
            val current = sharedOverlaySnapshot(player)
            val next = SharedOverlayPackets.intentOnServer(player, request.copy(sequence = 2, revision = current.revision, nativeStateId = menu.stateId))
            check(next.status == 0 && menu.stock.getItem(0).isEmpty && menu.carried.count == 12 && next.stock.banks.single().items[0].isEmpty,
                "finally cleans candidate/depth scope, consumed intent cannot replay, next authorized native algorithm works")
        }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun firstPendingRevocationCanCorrectAndReleaseReadyWithoutExposingStock(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = StandardMachine(player); player.containerMenu = menu
            player.inventory.setItem(9, box(5))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            val pending = sharedOverlaySnapshot(player)
            check(SharedOverlayPackets.synchronizeOnServer(player) == null &&
                !CarriedContainerAccess.click(player, emptyList(), 0, 0, ClickType.PICKUP, 7), "pending host denies even forged empty Ready set")
            player.inventory.setItem(9, box(13))
            check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "old pending Ready remains refused")
            val correction = requireNotNull(SharedOverlayPackets.synchronizeOnServer(player))
            check(correction.stock.epoch == pending.epoch && correction.stock.revision > pending.revision && correction.stock.banks.isEmpty() &&
                menu.slots.size == 3 && CarriedContainerAccess.externalSlots(menu).isEmpty(), "first pending revocation emits empty associated correction, not an eternal client Ready barrier")
            menu.stock.setItem(0, ItemStack(Items.APPLE, 2))
            check(CarriedContainerAccess.click(player, emptyList(), 0, 0, ClickType.PICKUP, 7) && menu.carried.count == 2,
                "same confirmed host can safely resume authoritative native interaction after cancelled first grant")
        }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun baseClickedCollectRemainsCompleteButClickedOnlyGuardIsExplicitlyDenied(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = StandardMachine(player); player.containerMenu = menu
            player.inventory.setItem(9, box(4)); menu.stock.setItem(0, ItemStack(Items.DIAMOND, 64)); menu.handler.setStackInSlot(0, ItemStack(Items.DIAMOND, 5))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "standard collect Ready")
            menu.carried = ItemStack(Items.DIAMOND, 51)
            check(CarriedContainerAccess.click(player, listOf(grant.token), 4, 0, ClickType.PICKUP_ALL, 7), "standard bank collection is not disabled")
            check(menu.carried.count == 64 && menu.stock.getItem(0).count == 60 && menu.handler.getStackInSlot(0).isEmpty &&
                sharedOverlaySnapshot(player).banks.single().items[0].isEmpty && menu.takes == 1 && menu.slots.size == 3,
                "native two-pass collect takes partial handler/bank before full machine stack and executes actual callback")
        }
        withPlayer(helper) { player ->
            val menu = LockedMachine(player); player.containerMenu = menu
            player.inventory.setItem(9, box(0)); menu.stock.setItem(0, ItemStack(Items.DIAMOND, 5))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "locked collect Ready")
            menu.carried = ItemStack(Items.DIAMOND)
            var state = sharedOverlaySnapshot(player)
            val native = SharedOverlayPackets.Intent(7, state.epoch, state.revision, 1, listOf(grant.token), 0, 0, ClickType.PICKUP)
            val first = SharedOverlayPackets.intentOnServer(player, native)
            check(first.status == 0 && menu.denials == 1 && menu.stock.getItem(0).count == 5 && menu.carried.count == 1, "native entry actually dispatches the permission override")
            state = first.stock
            val rejected = SharedOverlayPackets.intentOnServer(player, native.copy(sequence = 2, revision = state.revision, slot = 3, action = ClickType.PICKUP_ALL))
            check(rejected.status == 8 && menu.denials == 1 && menu.stock.getItem(0).count == 5 && menu.carried.count == 1 && menu.takes == 0,
                "real production policy explicitly rejects mixed bank collection without probing/bypassing clicked-only permission")
            val rejectedDrag = SharedOverlayPackets.intentOnServer(player, native.copy(sequence = 3, revision = rejected.stock.revision, slot = 3,
                action = ClickType.QUICK_CRAFT, button = AbstractContainerMenu.getQuickcraftMask(1, 0)))
            check(rejectedDrag.status == 8 && menu.stock.getItem(0).count == 5 && menu.carried.count == 1 && menu.takes == 0 && menu.denials == 1,
                "unknown-policy mixed drag is an explicit rejection, not silent partial commitment")
        }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun standardMixedDragDeduplicatesRealHandlerAliasesWithoutChangingNativeTable(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = AliasMachine(player); player.containerMenu = menu; player.inventory.setItem(9, box(0))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            check(grant.status == 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "standard aliased host Ready")
            menu.carried = ItemStack(Items.DIAMOND, 12)
            fun drag(slot: Int, phase: Int) = check(CarriedContainerAccess.click(player, listOf(grant.token), slot,
                AbstractContainerMenu.getQuickcraftMask(phase, 0), ClickType.QUICK_CRAFT, 7), "actual cross-zone drag $phase $slot")
            drag(-999, 0); for (slot in listOf(0, 1, 2, 4)) drag(slot, 1); drag(-999, 2)
            check(menu.stock.getItem(0).count == 4 && menu.handler.getStackInSlot(0).count == 4 &&
                sharedOverlaySnapshot(player).banks.single().items[0].count == 4 && menu.carried.isEmpty && menu.drags > 0 && menu.slots.size == 4,
                "standard native+handler+bank drag must count real handler alias once, preserve host predicates and conserve twelve")
        }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun sharedRevisionRejectsDuplicateLateIntentsAndTracksExternalEnderStock(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = StandardMachine(player); player.containerMenu = menu
            player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST)); player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            val pending = sharedOverlaySnapshot(player)
            val firstIntent = SharedOverlayPackets.Intent(7, pending.epoch, pending.revision, 1, listOf(grant.token), 3, 0, ClickType.PICKUP)
            check(SharedOverlayPackets.intentOnServer(player, firstIntent).status != 0 && menu.carried.isEmpty, "pending packet cannot touch stock")
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "ender Ready")
            val beforeExternal = sharedOverlaySnapshot(player)
            player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 8))
            val stale = SharedOverlayPackets.intentOnServer(player, firstIntent.copy(sequence = 2, revision = beforeExternal.revision))
            check(stale.status != 0 && menu.carried.isEmpty && player.enderChestInventory.getItem(0).count == 8 && stale.stock.revision > beforeExternal.revision,
                "external ender stock advances bank revision before stale intent validation")
            val current = firstIntent.copy(sequence = 3, revision = stale.stock.revision)
            val receipt = SharedOverlayPackets.intentOnServer(player, current)
            check(receipt.status == 0 && receipt.stock.cursor.count == 8 && receipt.stock.banks.single().items[0].isEmpty && menu.carried.count == 8,
                "authoritative wire receipt includes sole real cursor and independent changed bank")
            check(SharedOverlayPackets.intentOnServer(player, current).status != 0 && menu.carried.count == 8 && player.enderChestInventory.getItem(0).isEmpty,
                "duplicate cannot replay pickup into stock")
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(grant.token))
            val reopened = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 2, 7))
            check(reopened.bankId == grant.bankId && reopened.token != grant.token && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(reopened.token)), "stable bank address new token")
            check(SharedOverlayPackets.intentOnServer(player, current.copy(sequence = 4, revision = sharedOverlaySnapshot(player).revision)).status != 0 && menu.carried.count == 8,
                "late old token cannot target reused bank")
            val replacement = StandardMachine(player); player.containerMenu = replacement
            check(SharedOverlayPackets.intentOnServer(player, current.copy(sequence = 5)).status != 0 && replacement.carried.isEmpty,
                "same numeric host id replacement still rejects old epoch")
        }; helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "generic_overlay")
    fun unregisteredStandardMachineKeepsNativeTableAndExposesIndependentReadyStock(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = StandardMachine(player); player.containerMenu = menu
            val table = menu.slots; val original = table.toList(); val coords = original.map { Triple(it.index, it.x, it.y) }
            val capture = Capture(); menu.setSynchronizer(capture)
            player.inventory.setItem(9, box(5)); menu.stock.setItem(0, ItemStack(Items.DIAMOND, 7))
            val grant = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            check(grant.status == 0 && grant.token > 0, "unregistered standard menu must accept direct source absent from its native table")
            check(sharedOverlaySnapshot(player).banks.isEmpty(), "pending stock is not exposed")
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(grant.token)), "Ready")
            val snapshot = sharedOverlaySnapshot(player)
            check(snapshot.banks.size == 1 && snapshot.banks.single().items.size == 27 && snapshot.banks.single().items[0].count == 5, "independent nonempty actual Ready stock")
            fun click(index: Int, type: ClickType = ClickType.PICKUP) = check(CarriedContainerAccess.click(player, listOf(grant.token), index, 0, type, 7), "actual $type $index")
            click(0); click(3); click(3); click(1)
            check(menu.handler.getStackInSlot(0).count == 12 && menu.carried.isEmpty && menu.takes == 1, "native bank handler share sole cursor")
            menu.stock.setItem(0, ItemStack(Items.APPLE, 3)); click(0, ClickType.QUICK_MOVE)
            menu.broadcastChanges()
            check(menu.shifts == 1 && player.inventory.getItem(10).count == 3 && capture.deltas.isNotEmpty() && capture.deltas.all { it < 3 }, "native custom Shift and actual native-only delta")
            check(menu.slots === table && menu.slots.size == 3 && original.indices.all { menu.getSlot(it) === original[it] && Triple(original[it].index, original[it].x, original[it].y) == coords[it] }, "native identity index coordinates remain exact")
            check(capture.sizes.all { it == 3 }, "vanilla full snapshots never see banks")
        }; helper.succeed()
    }
}

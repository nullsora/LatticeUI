package com.nullsora.latticeui.gametest

import com.mojang.authlib.GameProfile
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.server.CarriedContainerPackets
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.buffer.Unpooled
import net.minecraft.core.NonNullList
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.component.SeededContainerLoot
import net.minecraft.world.level.GameType
import net.minecraft.world.level.GameRules
import net.minecraft.world.level.storage.loot.BuiltInLootTables
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import net.neoforged.neoforge.network.connection.ConnectionType
import java.util.UUID

/** Real packet operations, native Slot identities, and the outward vanilla synchronization seam. */
@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object BatchRestoreGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun box(count: Int) = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        items[0] = ItemStack(Items.APPLE, count)
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }

    private fun open(player: ServerPlayer, source: Int, id: Long): CarriedContainerPackets.State =
        GameTestCarriedAccess.openOnServer(player, source, id).also {
            check(it.status == 0 && it.token > 0 &&
                GameTestCarriedAccess.readyOnServer(player, it.token), "explicit source becomes Ready")
        }

    private fun retain(player: ServerPlayer, states: List<CarriedContainerPackets.State>) {
        states.forEach { GameTestCarriedAccess.closeOnServer(player, it.token, true) }
        player.doCloseContainer()
    }

    private class Capture : ContainerSynchronizer {
        val snapshots = mutableListOf<List<ItemStack>>()
        val cursors = mutableListOf<ItemStack>()
        val deltas = mutableListOf<Pair<Int, ItemStack>>()
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            snapshots.add(items.map { it.copy() })
            cursors.add(carried.copy())
        }
        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { deltas.add(slot to item.copy()) }
        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
        fun clear() { snapshots.clear(); cursors.clear(); deltas.clear() }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun supersedingRequestsRevokePendingBatchAndOldReadyCannotAuthorizeReusedBanks(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..3) {
            val player = fixture.create()
            val menu = player.inventoryMenu
            val capture = Capture()
            menu.setSynchronizer(capture)
            for ((slot, count) in listOf(0 to 5, 9 to 7, 10 to 9, 11 to 11)) player.inventory.setItem(slot, box(count))
            val old = listOf(open(player, 0, 1), open(player, 9, 2), open(player, 10, 3))
            retain(player, old)
            val manual = GameTestCarriedAccess.openOnServer(player, 11, 4)
            val batch = GameTestCarriedAccess.batchRestoreOnServer(player, old.take(2).map { it.token }, 5)
            val tokens = batch.results.map { it.token }
            check(batch.results.all { it.status == 0 }, "current batch reserves two sources beside manual pending")
            capture.clear()
            if (path == 3) {
                val foreign = fixture.create()
                foreign.inventory.setItem(9, box(13))
                val foreignState = GameTestCarriedAccess.openOnServer(foreign, 9, 1)
                check(!GameTestCarriedAccess.batchReadyOnServer(player, 5, listOf(tokens[0], manual.token, foreignState.token)) &&
                    capture.snapshots.size == 1 && capture.snapshots.single().size == 46 &&
                    com.nullsora.latticeui.server.carriedStockSnapshot(player).banks.isEmpty() && CarriedContainerAccess.externalSlots(menu).isEmpty() &&
                    CarriedContainerAccess.accesses(player).map { it.token } == listOf(manual.token) &&
                    CarriedContainerAccess.accesses(foreign).map { it.token } == listOf(foreignState.token) &&
                    !GameTestCarriedAccess.batchReadyOnServer(player, 5, tokens),
                    "matching ID with unrelated manual/foreign tokens fails the whole phase without partial grants or touching unrelated authority")
                check(GameTestCarriedAccess.readyOnServer(player, manual.token) &&
                    GameTestCarriedAccess.readyOnServer(foreign, foreignState.token) &&
                    GameTestCarriedAccess.item(menu, 46).count == 11 && GameTestCarriedAccess.item(foreign.inventoryMenu, 46).count == 13,
                    "ordinary Ready remains available only to each unrelated manual owner's literal inventory")
            } else {
                val replacement = when (path) {
                    0 -> GameTestCarriedAccess.openOnServer(player, 0, 6).token
                    1 -> GameTestCarriedAccess.restoreOnServer(player, old[2].token, 6).token
                    else -> GameTestCarriedAccess.batchRestoreOnServer(player, listOf(old[2].token), 6).results.single().token
                }
                check(replacement > 0 && replacement !in tokens && CarriedContainerAccess.accesses(player).map { it.token }.toSet() == setOf(manual.token, replacement) &&
                    capture.snapshots.isEmpty() && menu.slots.size == 46 && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                    "fresh Open/single Restore/batch Restore supersedes bounded pending batch without invisible leaked banks, path=$path")
                check(!GameTestCarriedAccess.batchReadyOnServer(player, 5, tokens) &&
                    !GameTestCarriedAccess.batchReadyOnServer(player, 5, listOf(replacement, manual.token)) &&
                    GameTestCarriedAccess.batchRestoreOnServer(player, listOf(old[0].token), 5).results.all { it.token == 0L } &&
                    capture.snapshots.isEmpty(), "old batch phase and stale request cannot Ready or revoke reused banks")
                tokens.forEach { GameTestCarriedAccess.closeOnServer(player, it, true) }
                check(if (path == 2) GameTestCarriedAccess.batchReadyOnServer(player, 6, listOf(replacement))
                    else GameTestCarriedAccess.readyOnServer(player, replacement),
                    "replacement can only Ready through its own live phase")
                check(capture.snapshots.size == 1 && GameTestCarriedAccess.item(menu, 73).count == if (path == 0) 5 else 9,
                    "replacement in reused bank syncs literal contents once")
                check(GameTestCarriedAccess.readyOnServer(player, manual.token) && GameTestCarriedAccess.item(menu, 46).count == 11,
                    "supersession does not affect independent manual pending access")
            }
            check(menu.carried.isEmpty() && player.inventory.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 9 &&
                player.inventory.getItem(11).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 11,
                "old/forged/cancelled request sequences conserve literal source totals")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourcesRevalidateAtBatchReadyAndNativeMovementDeathLogoutOrCloseCannotReviveAuthority(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val shulkerSetting = CarriedContainerConfig.SHULKER_ACCESS_ENABLED
        val enderSetting = CarriedContainerConfig.ENDER_ACCESS_ENABLED
        val originalShulker = shulkerSetting.get()
        val originalEnder = enderSetting.get()
        val keepRule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val originalKeep = keepRule.get()
        try {
            keepRule.set(true, helper.level.server)
            for (path in 0..9) {
                shulkerSetting.set(true)
                enderSetting.set(true)
                val player = fixture.create()
                val menu = player.inventoryMenu
                val capture = Capture()
                menu.setSynchronizer(capture)
                val source = box(5)
                player.inventory.selected = 0
                player.inventory.setItem(0, source)
                player.inventory.setItem(9, box(7))
                player.inventory.setItem(10, ItemStack(Items.ENDER_CHEST, 3))
                player.inventory.setItem(40, ItemStack(Items.CARROT, 2))
                player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
                val old = listOf(open(player, 0, 1), open(player, 9, 2), open(player, 10, 3))
                val slots = menu.slots.toList()
                check(GameTestCarriedAccess.intent(player, old.map { it.token }, 46, 1, ClickType.PICKUP) && menu.carried.count == 3,
                    "native pickup leaves two source apples and three solely in the native cursor")
                retain(player, old)
                val reply = GameTestCarriedAccess.batchRestoreOnServer(player, old.map { it.token }, 4)
                val tokens = reply.results.map { it.token }
                check(reply.results.all { it.status == 0 } && menu.slots.size == 46 && CarriedContainerAccess.externalSlots(menu).isEmpty(), "all sources start pending without external Slots")
                capture.clear()
                when (path) {
                    0 -> repeat(2) { player.connection.handlePlayerAction(ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN)) }
                    1 -> player.inventory.setItem(0, source.copy())
                    2 -> { val ender = player.inventory.getItem(10); ender.grow(1); ender.shrink(1) }
                    3 -> source.set(DataComponents.CONTAINER_LOOT, SeededContainerLoot(BuiltInLootTables.SIMPLE_DUNGEON, 19))
                    4 -> source.set(DataComponents.CONTAINER, box(8).get(DataComponents.CONTAINER)!!)
                    5 -> shulkerSetting.set(false)
                    6 -> enderSetting.set(false)
                    7 -> { player.health = 0f; player.die(player.damageSources().genericKill()); player.health = 20f }
                    8 -> helper.level.server.playerList.remove(player)
                    else -> player.doCloseContainer()
                }
                check(capture.snapshots.isEmpty() && menu.slots.size == 46 && capture.deltas.all { it.first in menu.slots.indices } &&
                    CarriedContainerAccess.externalSlots(menu).isEmpty() && com.nullsora.latticeui.server.carriedStockSnapshot(player).banks.isEmpty(),
                    "pre-Ready invalidation exposes no independent Slots/stock, sends no bank-addressed native delta or unnecessary full snapshot, path=$path")
                val expectedBanks = when (path) {
                    0, 1, 3, 4 -> listOf(1, 2)
                    2, 6 -> listOf(0, 1)
                    5 -> listOf(2)
                    else -> emptyList()
                }
                val accepted = GameTestCarriedAccess.batchReadyOnServer(player, 4, tokens)
                check(accepted == expectedBanks.isNotEmpty() && capture.snapshots.size == if (expectedBanks.isEmpty()) 0 else 1,
                    "Ready revalidates each source and only surviving visible siblings sync once, path=$path")
                check(CarriedContainerAccess.externalSlots(menu).size == expectedBanks.size * 27 &&
                    com.nullsora.latticeui.server.carriedStockSnapshot(player).banks.map { it.bankId } == expectedBanks &&
                    CarriedContainerAccess.accesses(player).filter { it.ready }.map { it.bankId } == expectedBanks &&
                    (0..2).all { bank ->
                        val item = GameTestCarriedAccess.item(menu, 46 + bank * 27)
                        if (bank !in expectedBanks) CarriedContainerAccess.interactionSlot(menu, 46 + bank * 27) == null else when (bank) {
                            0 -> item.`is`(Items.APPLE) && item.count == 2
                            1 -> item.`is`(Items.APPLE) && item.count == 7
                            else -> item.`is`(Items.DIAMOND) && item.count == 6
                        }
                    } && menu.carried.isEmpty &&
                    (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0 } == 3 &&
                    player.inventory.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == if (path == 4) 8 else 2,
                    "actual source/bank/cursor totals remain independent after revalidation, path=$path")
                check(player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
                    player.inventory.getItem(10).count == 3 && player.enderChestInventory.getItem(0).count == 6 &&
                    player.inventory.getItem(40).`is`(Items.CARROT) && player.inventory.getItem(40).count == 2 &&
                    slots.indices.all { menu.getSlot(it) === slots[it] } &&
                    !GameTestCarriedAccess.batchReadyOnServer(player, 4, tokens),
                    "movement/lifecycle and repeated Ready cannot alter untouched literal values or Slot identity")
                shulkerSetting.set(true)
                enderSetting.set(true)
                old.forEach { GameTestCarriedAccess.closeOnServer(player, it.token, true) }
                check(GameTestCarriedAccess.batchRestoreOnServer(player, old.map { it.token }, 5).results.all { it.token == 0L },
                    "death/logout/close/config/movement and old Close cannot resurrect consumed tickets")
            }
        } finally {
            shulkerSetting.set(originalShulker)
            enderSetting.set(originalEnder)
            keepRule.set(originalKeep, helper.level.server)
        }
    }

    private fun rejects(action: () -> Unit): Boolean = try { action(); false } catch (_: IllegalArgumentException) { true }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun batchCodecsBoundBothDirectionsAndDecodedPacketsRestoreRealContents(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val capture = Capture()
        player.inventoryMenu.setSynchronizer(capture)
        player.inventory.setItem(9, box(5))
        player.inventory.setItem(10, box(7))
        val old = listOf(open(player, 9, 1), open(player, 10, 2))
        retain(player, old)
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess(), ConnectionType.NEOFORGE)
        try {
            val request = CarriedContainerPackets.BatchRestore(old.map { it.token }, 3, 0,
                com.nullsora.latticeui.server.carriedStockSnapshot(player).epoch)
            CarriedContainerPackets.BatchRestore.CODEC.encode(buf, request)
            val decoded = CarriedContainerPackets.BatchRestore.CODEC.decode(buf)
            check(decoded == request && buf.readableBytes() == 0, "wire roundtrip freezes tokens, batch ID and exact host qualification")
            val state = GameTestCarriedAccess.batchRestoreOnServer(player, decoded)
            buf.clear()
            CarriedContainerPackets.BatchState.CODEC.encode(buf, state)
            val reply = CarriedContainerPackets.BatchState.CODEC.decode(buf)
            check(reply == state && reply.results.map { it.previousToken } == old.map { it.token } && buf.readableBytes() == 0 &&
                player.inventoryMenu.slots.size == 46 && CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty(), "wire reply preserves correlation and has no pending Slots")
            buf.clear()
            CarriedContainerPackets.BatchReady.CODEC.encode(buf, CarriedContainerPackets.BatchReady(3, reply.results.map { it.token }, 0, reply.epoch))
            val ready = CarriedContainerPackets.BatchReady.CODEC.decode(buf)
            capture.clear()
            check(ready.requestId == 3L && ready.tokens == reply.results.map { it.token } && buf.readableBytes() == 0 &&
                GameTestCarriedAccess.batchReadyOnServer(player, ready) && capture.snapshots.size == 1 &&
                capture.snapshots.single().size == 46 && GameTestCarriedAccess.stockItem(player, 46).count == 5 &&
                GameTestCarriedAccess.stockItem(player, 73).count == 7 && player.inventoryMenu.carried.isEmpty,
                "decoded Ready activates real five/seven-apple banks in one outward full snapshot")
            val oversized = (1L..37L).toList()
            buf.clear()
            check(rejects { CarriedContainerPackets.BatchRestore.CODEC.encode(buf, CarriedContainerPackets.BatchRestore(oversized, 4)) },
                "Restore encoder rejects 37 entries before writing an unbounded list")
            buf.clear()
            check(rejects { CarriedContainerPackets.BatchReady.CODEC.encode(buf, CarriedContainerPackets.BatchReady(4, oversized)) }, "Ready encoder bounds 36")
            val one = reply.results.first()
            buf.clear()
            check(rejects { CarriedContainerPackets.BatchState.CODEC.encode(buf, CarriedContainerPackets.BatchState(4, List(37) { one })) }, "reply encoder bounds 36")
            for (count in listOf(-1, 37, Int.MAX_VALUE)) {
                buf.clear(); buf.writeLong(4); buf.writeVarInt(count)
                check(rejects { CarriedContainerPackets.BatchRestore.CODEC.decode(buf) }, "Restore decoder rejects count $count before allocation")
                buf.clear(); buf.writeLong(4); buf.writeVarInt(count)
                check(rejects { CarriedContainerPackets.BatchReady.CODEC.decode(buf) }, "Ready decoder rejects count $count before allocation")
                buf.clear(); buf.writeLong(4); buf.writeVarInt(count)
                check(rejects { CarriedContainerPackets.BatchState.CODEC.decode(buf) }, "reply decoder rejects count $count before allocation")
            }
            for (tokens in listOf(emptyList(), listOf(0L), listOf(-1L), listOf(11L, 11L))) {
                buf.clear()
                check(rejects { CarriedContainerPackets.BatchRestore.CODEC.encode(buf, CarriedContainerPackets.BatchRestore(tokens, 4)) }, "Restore encoder rejects empty/zero/negative/duplicate shape")
                buf.clear(); buf.writeLong(4); buf.writeVarInt(tokens.size); tokens.forEach(buf::writeLong)
                check(rejects { CarriedContainerPackets.BatchRestore.CODEC.decode(buf) }, "Restore decoder rejects malformed shape")
                if (tokens.isNotEmpty()) {
                    buf.clear()
                    check(rejects { CarriedContainerPackets.BatchReady.CODEC.encode(buf, CarriedContainerPackets.BatchReady(4, tokens)) }, "Ready encoder rejects zero/negative/duplicate shape")
                    buf.clear(); buf.writeLong(4); buf.writeVarInt(tokens.size); tokens.forEach(buf::writeLong)
                    check(rejects { CarriedContainerPackets.BatchReady.CODEC.decode(buf) }, "Ready decoder rejects malformed shape")
                }
            }
            for (id in listOf(0L, -1L)) {
                buf.clear()
                check(rejects { CarriedContainerPackets.BatchRestore.CODEC.encode(buf, CarriedContainerPackets.BatchRestore(listOf(11), id)) }, "Restore encoder rejects nonpositive ID")
                buf.clear(); buf.writeLong(id); buf.writeVarInt(1); buf.writeLong(11)
                check(rejects { CarriedContainerPackets.BatchRestore.CODEC.decode(buf) }, "Restore decoder rejects nonpositive ID")
                buf.clear(); buf.writeLong(id); buf.writeVarInt(0)
                check(rejects { CarriedContainerPackets.BatchReady.CODEC.decode(buf) }, "Ready decoder rejects nonpositive ID")
                buf.clear(); buf.writeLong(id); buf.writeVarInt(0)
                check(rejects { CarriedContainerPackets.BatchState.CODEC.decode(buf) }, "reply decoder rejects nonpositive ID")
            }
            for (results in listOf(listOf(one, one), listOf(one.copy(token = 0)), listOf(one.copy(bankId = 36)),
                listOf(one, reply.results[1].copy(bankId = one.bankId)), listOf(one.copy(status = 4)))) {
                buf.clear()
                check(rejects { CarriedContainerPackets.BatchState.CODEC.encode(buf, CarriedContainerPackets.BatchState(4, results)) }, "reply encoder rejects ambiguous/forged grant shape")
                buf.clear(); buf.writeLong(4); buf.writeVarInt(results.size)
                results.forEach {
                    buf.writeLong(it.previousToken); buf.writeLong(it.token); buf.writeVarInt(it.sourceInventoryIndex)
                    buf.writeVarInt(it.status); buf.writeEnum(it.kind); buf.writeVarInt(it.bankId)
                }
                check(rejects { CarriedContainerPackets.BatchState.CODEC.decode(buf) }, "reply decoder rejects ambiguous/forged grant shape")
            }
            buf.clear()
            val full = CarriedContainerPackets.BatchRestore((1L..36L).toList(), 4)
            CarriedContainerPackets.BatchRestore.CODEC.encode(buf, full)
            check(CarriedContainerPackets.BatchRestore.CODEC.decode(buf) == full && buf.readableBytes() == 0, "natural capacity 36 is not artificially lowered")
            buf.clear()
            CarriedContainerPackets.BatchReady.CODEC.encode(buf, CarriedContainerPackets.BatchReady(4, emptyList()))
            check(CarriedContainerPackets.BatchReady.CODEC.decode(buf).tokens.isEmpty() && buf.readableBytes() == 0, "empty accepted subset is a valid explicit cancellation")
            buf.clear()
            CarriedContainerPackets.BatchState.CODEC.encode(buf, CarriedContainerPackets.BatchState(4, emptyList()))
            check(CarriedContainerPackets.BatchState.CODEC.decode(buf).results.isEmpty() && buf.readableBytes() == 0, "empty denied reply is bounded and valid")
        } finally { buf.release() }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun mixedSourceFailuresKeepReplyOrderAndOneUseTicketsWithoutTouchingValidSiblings(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val menu = player.inventoryMenu
        val capture = Capture()
        menu.setSynchronizer(capture)
        player.inventory.setItem(9, box(5))
        player.inventory.setItem(10, box(7))
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val old = (9..11).map { open(player, it, it.toLong()) }
        retain(player, old)
        val source = player.inventory.removeItemNoUpdate(10)
        player.inventory.setItem(10, source)
        capture.clear()
        val previous = listOf(old[0].token, old[1].token, Long.MAX_VALUE, old[2].token)
        val reply = GameTestCarriedAccess.batchRestoreOnServer(player, previous, 12)
        check(reply.results.map { it.previousToken } == previous && reply.results.map { it.status } == listOf(0, 4, 4, 0) &&
            reply.results[1].token == 0L && reply.results[2].token == 0L && capture.snapshots.isEmpty(),
            "moved/missing ticket entries fail individually; correlation includes failures without reordering or snapshots")
        val tokens = reply.results.filter { it.status == 0 }.map { it.token }
        check(GameTestCarriedAccess.batchReadyOnServer(player, 12, tokens) && capture.snapshots.size == 1 &&
            capture.snapshots.single().size == 46 && GameTestCarriedAccess.stockItem(player, 46).count == 5 &&
            GameTestCarriedAccess.stockItem(player, 73).`is`(Items.DIAMOND) && GameTestCarriedAccess.stockItem(player, 73).count == 6 &&
            CarriedContainerAccess.externalSlots(menu).size == 54 && CarriedContainerAccess.interactionSlot(menu, 100) == null &&
            player.inventory.getItem(10) === source && source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
            player.enderChestInventory.getItem(0).count == 6 && player.inventory.getItem(11).count == 3 && menu.carried.isEmpty,
            "valid siblings alone appear in one actual snapshot; denied source, ender count and native cursor stay literal")
        check(GameTestCarriedAccess.batchRestoreOnServer(player, previous, 13).results.all { it.token == 0L } &&
            CarriedContainerAccess.accesses(player).map { it.token } == tokens && capture.snapshots.size == 1,
            "all old ticket entries are one-use; a newer denied batch cannot revoke already-ready siblings")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun thirtySixBankBatchesSyncOncePerPlayerWithSharedFreshnessAndNoCrossPlayerAuthority(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val first = fixture.create()
        val second = fixture.create()
        val aCapture = Capture()
        val bCapture = Capture()
        first.inventoryMenu.setSynchronizer(aCapture)
        second.inventoryMenu.setSynchronizer(bCapture)
        for (index in 0..35) {
            first.inventory.setItem(index, box(4))
            second.inventory.setItem(index, if (index == 35) ItemStack(Items.ENDER_CHEST, 3) else box(7))
        }
        second.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val a = (0..35).map { open(first, it, it.toLong() + 1) }
        val b = (0..35).map { open(second, it, it.toLong() + 1) }
        val aSlots = first.inventoryMenu.slots.toList()
        val bSlots = second.inventoryMenu.slots.toList()
        retain(first, a)
        retain(second, b)
        check(GameTestCarriedAccess.batchRestoreOnServer(first, b.map { it.token }, 37).results.all { it.token == 0L } &&
            GameTestCarriedAccess.batchRestoreOnServer(second, a.map { it.token }, 37).results.all { it.token == 0L },
            "foreign previous tokens cannot find or consume this player's tickets")
        check(GameTestCarriedAccess.batchRestoreOnServer(first, a.map { it.token }, 37).results.all { it.token == 0L },
            "batch request ID shares monotonic freshness, even after a denied request")
        val ar = GameTestCarriedAccess.batchRestoreOnServer(first, a.map { it.token }, 38)
        val br = GameTestCarriedAccess.batchRestoreOnServer(second, b.map { it.token }, 38)
        val at = ar.results.map { it.token }
        val bt = br.results.map { it.token }
        check(ar.results.size == 36 && br.results.size == 36 && (ar.results + br.results).all { it.status == 0 } &&
            (at + bt).toSet().size == 72 && ar.results.map { it.previousToken } == a.map { it.token } &&
            br.results.map { it.previousToken } == b.map { it.token } && first.inventoryMenu.slots.size == 46 &&
            second.inventoryMenu.slots.size == 46 && CarriedContainerAccess.externalSlots(first.inventoryMenu).isEmpty() &&
            CarriedContainerAccess.externalSlots(second.inventoryMenu).isEmpty(), "full capacity reserves fresh pending tokens without Slots")
        check(GameTestCarriedAccess.openOnServer(first, 0, 38).token == 0L &&
            GameTestCarriedAccess.restoreOnServer(second, b[0].token, 38).token == 0L,
            "stale single Open/Restore cannot supersede the current batch")
        aCapture.clear()
        bCapture.clear()
        check(!GameTestCarriedAccess.batchReadyOnServer(first, 37, bt) &&
            !GameTestCarriedAccess.batchReadyOnServer(second, 37, at) &&
            GameTestCarriedAccess.batchReadyOnServer(first, 38, at) &&
            GameTestCarriedAccess.batchReadyOnServer(second, 38, bt) &&
            aCapture.snapshots.size == 1 && bCapture.snapshots.size == 1, "each normal 36-bank batch emits exactly one actual outward full snapshot")
        check(aCapture.snapshots.single().size == 46 && bCapture.snapshots.single().size == 46 &&
            (0..35).all { GameTestCarriedAccess.stockItem(first, 46 + it * 27).count == 4 } &&
            (0..34).all { GameTestCarriedAccess.stockItem(second, 46 + it * 27).count == 7 } &&
            GameTestCarriedAccess.stockItem(second, 991).`is`(Items.DIAMOND) && GameTestCarriedAccess.stockItem(second, 991).count == 6 &&
            !GameTestCarriedAccess.batchReadyOnServer(first, 38, at) &&
            !GameTestCarriedAccess.intent(first, bt, 991, 0, ClickType.PICKUP) &&
            GameTestCarriedAccess.intent(first, at, 991, 1, ClickType.PICKUP) && first.inventoryMenu.carried.count == 2 &&
            GameTestCarriedAccess.item(first.inventoryMenu, 991).count == 2 && first.inventory.getItem(35).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            (0..34).all { first.inventory.getItem(it).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 } &&
            second.enderChestInventory.getItem(0).count == 6 && second.inventory.getItem(35).count == 3 && second.inventoryMenu.carried.isEmpty &&
            aCapture.snapshots.size == 3 && bCapture.snapshots.size == 1 && aCapture.snapshots.all { it.size == 46 } &&
            aSlots.indices.all { first.inventoryMenu.getSlot(it) === aSlots[it] } && bSlots.indices.all { second.inventoryMenu.getSlot(it) === bSlots[it] },
            "literal totals, split and isolation hold; Ready, foreign rejection and valid Intent each commit exactly one native correction")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun malformedBatchShapesNeverPartiallyGrantAndEmptyReadyConsumesCancellation(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..5) {
            val player = fixture.create()
            val capture = Capture()
            player.inventoryMenu.setSynchronizer(capture)
            player.inventory.setItem(9, box(5))
            player.inventory.setItem(10, box(7))
            val old = listOf(open(player, 9, 1), open(player, 10, 2))
            retain(player, old)
            val tokens = old.map { it.token }
            val malformed = when (path) {
                0 -> listOf(tokens[0], tokens[0], tokens[1])
                1 -> listOf(tokens[0], 0L, tokens[1])
                2 -> listOf(tokens[0], -1L, tokens[1])
                3 -> List(37) { tokens[0] }
                4 -> emptyList()
                else -> tokens
            }
            val badId = if (path == 5) 0L else 3L
            capture.clear()
            val denied = GameTestCarriedAccess.batchRestoreOnServer(player, malformed, badId)
            check(denied.results.none { it.token > 0 } && CarriedContainerAccess.accesses(player).isEmpty() && capture.snapshots.isEmpty(),
                "malformed restore shape cannot partially reserve any valid ticket, path=$path")
            val reply = GameTestCarriedAccess.batchRestoreOnServer(player, tokens, 3)
            check(reply.results.size == 2 && reply.results.all { it.status == 0 }, "malformed shape neither consumes tickets nor advances request freshness")
            val granted = reply.results.map { it.token }
            val badReady = when (path) {
                0 -> listOf(granted[0], granted[0])
                1 -> listOf(granted[0], 0L)
                2 -> listOf(granted[0], Long.MAX_VALUE)
                3 -> List(37) { granted[0] }
                else -> emptyList()
            }
            check(!GameTestCarriedAccess.batchReadyOnServer(player, 3, badReady) &&
                CarriedContainerAccess.accesses(player).isEmpty() && capture.snapshots.size == 1 && capture.snapshots.single().size == 46 &&
                CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty() &&
                com.nullsora.latticeui.server.carriedStockSnapshot(player).banks.isEmpty() &&
                !GameTestCarriedAccess.batchReadyOnServer(player, 3, granted),
                "malformed or empty matching Ready consumes phase and commits one native correction with empty associated bank authority, path=$path")
            granted.forEach { GameTestCarriedAccess.closeOnServer(player, it, true) }
            check(GameTestCarriedAccess.batchRestoreOnServer(player, granted, 4).results.all { it.token == 0L } &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 && player.inventoryMenu.carried.isEmpty,
                "cancellation and late restoring Close cannot create new restore rights or change literal contents")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun batchReadyIsScopedOnceAndPartialLayoutAcceptanceCancelsOmittedBanks(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val menu = player.inventoryMenu
        val capture = Capture()
        menu.setSynchronizer(capture)
        player.inventory.setItem(9, box(5))
        player.inventory.setItem(10, box(7))
        player.inventory.setItem(11, box(9))
        val old = listOf(open(player, 9, 1), open(player, 10, 2))
        retain(player, old)
        val manual = GameTestCarriedAccess.openOnServer(player, 11, 3)
        val reply = GameTestCarriedAccess.batchRestoreOnServer(player, old.map { it.token }, 4)
        check(reply.results.all { it.status == 0 }, "batch reserves its own two sources beside unrelated manual pending Open")
        capture.clear()
        check(!GameTestCarriedAccess.batchReadyOnServer(player, 3, listOf(manual.token)) &&
            capture.snapshots.isEmpty() && CarriedContainerAccess.accesses(player).none { it.ready },
            "a stale batch ID cannot Ready an unrelated manual pending bank or send a snapshot")
        check(!GameTestCarriedAccess.readyOnServer(player, reply.results[0].token),
            "single Ready cannot bypass the batch's activation and once-only phase")
        val accepted = reply.results[0]
        val rejected = reply.results[1]
        check(GameTestCarriedAccess.batchReadyOnServer(player, 4, listOf(accepted.token)) &&
            capture.snapshots.size == 1 && capture.snapshots.single().size == 46 && GameTestCarriedAccess.stockItem(player, 46).isEmpty &&
            GameTestCarriedAccess.stockItem(player, 73).count == 5 && CarriedContainerAccess.interactionSlot(menu, 100) == null &&
            CarriedContainerAccess.accesses(player).map { it.token }.toSet() == setOf(manual.token, accepted.token),
            "visible subset reveals five apples once; omitted seven-apple bank is revoked, manual nine-apple bank stays pending")
        check(!GameTestCarriedAccess.batchReadyOnServer(player, 4, listOf(rejected.token, manual.token)) &&
            !GameTestCarriedAccess.batchReadyOnServer(player, 4, listOf(accepted.token)) &&
            capture.snapshots.size == 1 && !GameTestCarriedAccess.readyOnServer(player, rejected.token),
            "partial Ready consumes the entire phase; repeated or extended subsets neither grant authority nor resync")
        old.forEach { GameTestCarriedAccess.closeOnServer(player, it.token) }
        check(GameTestCarriedAccess.readyOnServer(player, manual.token) &&
            GameTestCarriedAccess.item(menu, 46).count == 9 && GameTestCarriedAccess.item(menu, 73).count == 5 && GameTestCarriedAccess.item(menu, 100).isEmpty &&
            GameTestCarriedAccess.intent(player, listOf(manual.token, accepted.token), 73, 1, ClickType.PICKUP) &&
            menu.carried.count == 3 && player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
            player.inventory.getItem(11).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 9,
            "old Close leaves new bank untouched, explicit Ready and native click preserve literal source/cursor totals")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun twoShulkersAndEnderRestoreInOneOutwardFullSnapshot(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val menu = player.inventoryMenu
        val capture = Capture()
        menu.setSynchronizer(capture)
        player.inventory.setItem(9, box(5))
        player.inventory.setItem(10, box(7))
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val old = (9..11).map { open(player, it, it.toLong()) }
        val slots = menu.slots.toList()
        check(GameTestCarriedAccess.intent(player, old.map { it.token }, 46, 1, ClickType.PICKUP) &&
            menu.carried.count == 3 && player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2,
            "native split leaves source two and sole cursor three apples")
        retain(player, old)
        val reply = GameTestCarriedAccess.batchRestoreOnServer(player, old.map { it.token }, 12)
        check(reply.requestId == 12L && reply.results.map { it.previousToken } == old.map { it.token } &&
            reply.results.all { it.status == 0 && it.token > 0 && it.token !in old.map { previous -> previous.token } } &&
            reply.results.map { it.token }.toSet().size == 3, "ordered reply correlates old tokens and creates distinct new pending tokens")
        menu.broadcastFullState()
        check(capture.snapshots.last().size == 46 && menu.slots.size == 46 && CarriedContainerAccess.externalSlots(menu).isEmpty() &&
            CarriedContainerAccess.accesses(player).none { it.ready } &&
            old.all { !GameTestCarriedAccess.readyOnServer(player, it.token) } &&
            !GameTestCarriedAccess.intent(player, old.map { it.token }, 46, 0, ClickType.PICKUP), "pre-Ready snapshots and actual banks are redacted; old authority is dead")
        capture.clear()
        check(GameTestCarriedAccess.batchReadyOnServer(player, 12, reply.results.map { it.token }), "batch Ready accepts visible sources")
        check(capture.snapshots.size == 1, "normal three-bank restore must send exactly ONE outward full snapshot, actual=${capture.snapshots.size}")
        val snapshot = capture.snapshots.single()
        check(snapshot.size == 46 && CarriedContainerAccess.externalSlots(menu).size == 81 &&
            GameTestCarriedAccess.stockItem(player, 46).count == 2 && GameTestCarriedAccess.stockItem(player, 73).count == 7 &&
            GameTestCarriedAccess.stockItem(player, 100).`is`(Items.DIAMOND) && GameTestCarriedAccess.stockItem(player, 100).count == 6 &&
            capture.cursors.single().isEmpty && menu.carried.isEmpty &&
            (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0 } == 3 &&
            player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
            player.inventory.getItem(11).count == 3 && player.enderChestInventory.getItem(0).count == 6 &&
            slots.indices.all { menu.getSlot(it) === slots[it] }, "one captured native correction and independently observed bank stock preserve source/cursor totals and Slot identities")
    }
}

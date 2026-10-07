package com.nullsora.latticeui.gametest

import com.mojang.authlib.GameProfile
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.mixin.MenuSlotAccess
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
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.chat.Component
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.level.GameType
import net.minecraft.world.entity.item.ItemEntity
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import net.neoforged.neoforge.network.connection.ConnectionType
import java.util.UUID

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object OriginalGuiCoexistenceGameTests {
    private fun item(menu: AbstractContainerMenu, index: Int): ItemStack = CarriedContainerAccess.interactionSlot(menu, index)?.item ?: ItemStack.EMPTY
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun withChest(helper: GameTestHelper, chest: SimpleContainer = SimpleContainer(27), test: (ServerPlayer, ChestMenu, SimpleContainer) -> Unit) {
        val cookie = CommonListenerCookie.createInitial(GameProfile(UUID.randomUUID(), "coexist-test"), false)
        val player = ServerPlayer(helper.level.server, helper.level, cookie.gameProfile(), cookie.clientInformation())
        val channel = EmbeddedChannel(Connection(PacketFlow.SERVERBOUND))
        helper.level.server.playerList.placeNewPlayer(channel.pipeline().get(Connection::class.java), player, cookie)
        player.setGameMode(GameType.SURVIVAL)
        player.moveTo(helper.absolutePos(BlockPos.ZERO), 0f, 0f)
        val menu = ChestMenu.threeRows(7, player.inventory, chest)
        player.containerMenu = menu
        try { test(player, menu, chest) } finally {
            player.closeContainer()
            helper.level.server.playerList.remove(player)
            channel.finishAndReleaseAll()
        }
    }

    private fun box(vararg contents: Pair<Int, ItemStack>): ItemStack = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        contents.forEach { (index, stack) -> items[index] = stack }
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }

    private class Capture : ContainerSynchronizer {
        val snapshots = mutableListOf<Pair<Int, List<ItemStack>>>()
        val deltas = mutableListOf<Triple<Int, Int, ItemStack>>()
        val cursors = mutableListOf<ItemStack>()
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            snapshots.add(menu.containerId to items.map { it.copy() }); cursors.add(carried.copy())
        }
        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { deltas.add(Triple(menu.containerId, slot, item.copy())) }
        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) { cursors.add(item.copy()) }
        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
    }

    private fun open(player: ServerPlayer, source: Int = 9, requestId: Long = 1): CarriedContainerPackets.State =
        CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, requestId, player.containerMenu.containerId)).also {
            check(it.status == 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)), "chest shulker Ready")
        }

    private fun click(player: ServerPlayer, token: Long, slot: Int, button: Int, type: ClickType) {
        check(CarriedContainerAccess.click(player, listOf(token), slot, button, type, player.containerMenu.containerId), "$type at $slot")
    }

    private fun drag(player: ServerPlayer, token: Long, kind: Int, slots: List<Int>) {
        click(player, token, -999, AbstractContainerMenu.getQuickcraftMask(0, kind), ClickType.QUICK_CRAFT)
        slots.forEach { click(player, token, it, AbstractContainerMenu.getQuickcraftMask(1, kind), ClickType.QUICK_CRAFT) }
        click(player, token, -999, AbstractContainerMenu.getQuickcraftMask(2, kind), ClickType.QUICK_CRAFT)
    }

    private fun rememberBackpack(player: ServerPlayer, host: ChestMenu, vararg sources: Int): List<CarriedContainerPackets.State> {
        player.containerMenu = player.inventoryMenu
        val displayed = sources.mapIndexed { index, source -> open(player, source, index.toLong() + 1) }
        player.doCloseContainer()
        player.containerMenu = host
        return displayed
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun chestSharesItsNativeCursorWithTwoShulkersAndOneRealEnderInventory(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box())
            player.inventory.setItem(10, box())
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST))
            chest.setItem(0, ItemStack(Items.APPLE, 7))
            val opened = listOf(open(player, 9, 1), open(player, 10, 2), open(player, 11, 3))
            val tokens = opened.map { it.token }
            fun pickup(slot: Int, button: Int = 0) = check(
                CarriedContainerAccess.click(player, tokens, slot, button, ClickType.PICKUP, 7), "parallel chest pickup $slot")
            pickup(0)
            pickup(63, 1)
            pickup(90, 1)
            pickup(117)
            pickup(117)
            pickup(30)
            check(menu.carried.isEmpty && player.inventoryMenu.carried.isEmpty && chest.getItem(0).isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 1 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 1 &&
                player.enderChestInventory.getItem(0).isEmpty && player.inventory.getItem(12).count == 5 &&
                CarriedContainerAccess.accesses(player).size == 3,
                "two independent real boxes and the player's ender inventory transfer seven apples through one native chest cursor")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeChestKeepsItsSlotsAndSharesOneCursorWithOneRealShulker(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box())
            chest.setItem(0, ItemStack(Items.APPLE, 7))
            val native = menu.slots.toList()
            val coordinates = native.map { it.x to it.y }
            val token = CarriedContainerAccess.open(player, 9)
            check(token > 0, "a carried shulker authorizes on the actual vanilla ChestMenu")
            val opened = CarriedContainerAccess.accesses(player).single()
            check(menu.slots.size == 63 && CarriedContainerAccess.externalSlots(menu).size == 27 && opened.firstSlot == 63 && native.indices.all {
                menu.getSlot(it) === native[it] && menu.getSlot(it).index == it &&
                    (menu.getSlot(it).x to menu.getSlot(it).y) == coordinates[it]
            }, "36 stable banks leave every native index, object and coordinate intact")
            fun pickup(slot: Int, button: Int) = check(CarriedContainerAccess.click(player, listOf(token), slot, button, ClickType.PICKUP, menu.containerId), "native pickup $slot")
            pickup(0, 1)
            pickup(opened.firstSlot, 1)
            pickup(28, 0)
            check(chest.getItem(0).count == 3 && item(menu, 63).count == 1 && player.inventory.getItem(10).count == 3 &&
                menu.carried.isEmpty && player.inventoryMenu.carried.isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 1,
                "right pickup, single placement and left placement share the chest's cursor and commit the real source")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun pendingBarrierExactHostTokensAndNativePacketsCannotBypassCrossZoneAuthority(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 8)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST))
            chest.setItem(0, ItemStack(Items.APPLE, 3))
            val capture = Capture(); menu.setSynchronizer(capture)
            val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            menu.broadcastFullState()
            check(pending.status == 0 && pending.containerId == 7 && pending.bankId == 0 && menu.slots.size == 63 &&
                capture.snapshots.last().first == 7 && capture.snapshots.last().second.size == 63,
                "Open binds the chest ID but emits only the native table until client Ready")
            check(!CarriedContainerAccess.click(player, listOf(pending.token), 0, 0, ClickType.PICKUP, 7) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(Long.MAX_VALUE)), "pending and foreign Ready cannot operate")
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)) &&
                capture.snapshots.last().first == 7 && capture.snapshots.last().second.size == 63 &&
                com.nullsora.latticeui.server.sharedOverlaySnapshot(player).banks.single().items[0].count == 6 && CarriedContainerAccess.externalSlots(menu).size == 27,
                "one Ready confirms the full bank table but exposes only the accepted bank's contents")
            val second = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(10, 2, 7))
            val ender = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(11, 3, 7))
            check(second.token > 0 && second.bankId == 1 && ender.token > 0 && ender.bankId == 2 &&
                CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7)).token == 0L,
                "parallel sources reserve independent pending banks and replay is rejected")
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(second.token))
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(ender.token))
            check(!CarriedContainerAccess.click(player, listOf(pending.token), 0, 0, ClickType.PICKUP, 0), "inventory ID cannot authorize a chest")
            menu.carried = ItemStack(Items.APPLE, 1)
            // A source-target unversioned collect must not first revoke and thereby evade the token guard.
            menu.clicked(27, 0, ClickType.PICKUP_ALL, player)
            check(menu.carried.count == 1 && chest.getItem(0).count == 3 && item(menu, 63).count == 6 &&
                CarriedContainerAccess.accesses(player).single().token == pending.token,
                "even an unversioned native source-target scan neither collects nor bypasses exact token authority")
            menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT, player)
            check(CarriedContainerAccess.click(player, listOf(pending.token), 1, 0, ClickType.PICKUP, 7) &&
                chest.getItem(1).count == 1 && menu.carried.isEmpty,
                "rejected native drag never changes the authorized next ordinary action")
            check(capture.deltas.any { it.first == 7 && it.second == 1 && it.third.count == 1 }, "deltas target the real chest ID")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceEnrolledInCrossZoneDragRevokesWithoutCommittingOrLosingTheCursor(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 5)))
            val opened = open(player)
            val contents = player.inventory.getItem(9).get(DataComponents.CONTAINER)
            menu.carried = ItemStack(Items.APPLE, 17)
            click(player, opened.token, -999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT)
            for (slot in listOf(1, 28, 64)) click(player, opened.token, slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
            click(player, opened.token, 27, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.count == 17 && chest.getItem(1).isEmpty &&
                player.inventory.getItem(10).isEmpty && item(menu, 64).isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER) == contents,
                "all uncommitted targets stay empty and full cursor survives revocation")
            check(!CarriedContainerAccess.click(player, listOf(opened.token), -999, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT, 7),
                "late final drag is stale")
            menu.clicked(1, 0, ClickType.PICKUP, player)
            check(menu.carried.isEmpty && chest.getItem(1).count == 17, "the first subsequent vanilla click really places the cursor, not just resets a stale drag")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeAndBankShiftRoutesStaySeparateEvenWhenThePlayerInventoryIsFull(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 6)))
            val opened = open(player)
            chest.setItem(0, ItemStack(Items.APPLE, 5))
            player.inventory.setItem(10, ItemStack(Items.STONE, 3))
            click(player, opened.token, 28, 0, ClickType.QUICK_MOVE)
            check(chest.getItem(1).`is`(Items.STONE) && chest.getItem(1).count == 3 && player.inventory.getItem(10).isEmpty,
                "original player -> chest Shift still uses the native chest algorithm")
            click(player, opened.token, 0, 0, ClickType.QUICK_MOVE)
            check(chest.getItem(0).isEmpty && player.inventory.getItem(8).count == 5 && item(menu, 63).count == 6 &&
                (64..89).all { item(menu, it).isEmpty }, "original chest -> player reverse Shift never targets independent bank cells")
            click(player, opened.token, 63, 0, ClickType.QUICK_MOVE)
            check(player.inventory.getItem(7).`is`(Items.CARROT) && player.inventory.getItem(7).count == 6 &&
                chest.getItem(0).isEmpty && chest.getItem(1).count == 3 && item(menu, 63).isEmpty,
                "bank Shift returns only to player main/hotbar, never to the chest")
            for (index in 0..35) if (index != 9) player.inventory.setItem(index, ItemStack(Items.COBBLESTONE, 64))
            chest.setItem(2, ItemStack(Items.DIAMOND, 4))
            click(player, opened.token, 2, 0, ClickType.QUICK_MOVE)
            check(chest.getItem(2).count == 4 && CarriedContainerAccess.externalSlots(menu).all { it.item.isEmpty },
                "a full player inventory does not make the empty shulker a fallback native Shift target")
            menu.carried = ItemStack(Items.EMERALD, 7)
            click(player, opened.token, 63, 0, ClickType.PICKUP)
            click(player, opened.token, 63, 0, ClickType.QUICK_MOVE)
            check(item(menu, 63).count == 7 && chest.getItem(2).count == 4 && chest.getItem(0).isEmpty && menu.carried.isEmpty,
                "full-player bank Shift also cannot spill into the chest")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun leftAndRightQuickCraftAcrossChestPlayerAndBankRetainsNativeLimitsAndDeduplication(helper: GameTestHelper) {
        for (kind in 0..1) withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 63)))
            chest.setItem(0, ItemStack(Items.APPLE, 60))
            player.inventory.setItem(10, ItemStack(Items.APPLE, 62))
            val opened = open(player)
            menu.carried = ItemStack(Items.APPLE, 17)
            drag(player, opened.token, kind, listOf(0, 28, 63, 0))
            check(listOf(chest.getItem(0).count, player.inventory.getItem(10).count, item(menu, 63).count, menu.carried.count) ==
                if (kind == 0) listOf(64, 64, 64, 10) else listOf(61, 63, 64, 14),
                "native cross-zone drag deduplicates chest cell, clamps each stack and conserves all 202 apples")
            click(player, opened.token, 1, 0, ClickType.PICKUP)
            menu.carried = ItemStack(Items.RED_SHULKER_BOX)
            drag(player, opened.token, kind, listOf(64))
            check(menu.carried.`is`(Items.RED_SHULKER_BOX) && item(menu, 64).isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 64,
                "native shulker slot restriction refuses nested boxes without losing the cursor or committed contents")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun pickupAllKeepsNativeTwoPassesCallbacksAndForwardOrReverseCrossZoneOrder(helper: GameTestHelper) {
        for (button in 0..1) withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 64), 1 to ItemStack(Items.APPLE, 4), 26 to ItemStack(Items.APPLE, 5)))
            chest.setItem(0, ItemStack(Items.APPLE, 64)); chest.setItem(1, ItemStack(Items.APPLE, 2))
            player.inventory.setItem(10, ItemStack(Items.APPLE, 3))
            val opened = open(player)
            var nativeCallbacks = 0
            chest.addListener { nativeCallbacks++ }
            menu.carried = ItemStack(Items.APPLE, if (button == 0) 46 else 54)
            click(player, opened.token, 2, button, ClickType.PICKUP_ALL)
            check(menu.carried.count == 64 && item(menu, 63).count == 64, "partial stacks precede bank's full stack in both native passes")
            if (button == 0) check(chest.getItem(0).count == 60 && chest.getItem(1).isEmpty && player.inventory.getItem(10).isEmpty &&
                item(menu, 64).isEmpty && item(menu, 89).isEmpty && nativeCallbacks >= 2,
                "pass 0 scans native chest/player then bank 0..26, pass 1 takes four native full-stack apples with real removal callbacks")
            else check(chest.getItem(0).count == 64 && chest.getItem(1).count == 2 && player.inventory.getItem(10).count == 2 &&
                item(menu, 64).isEmpty && item(menu, 89).isEmpty && nativeCallbacks == 0,
                "button 1 reverses the entire sequence: bank 26, bank 1, then one player apple, without touching the chest")
            check(player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 64 &&
                CarriedContainerAccess.accesses(player).single().token == opened.token, "collect commits the source without reordering/duplicating real slots or losing access")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun numberKeysThrowAndEveryNativeSourceMovementRevokeBeforeTheRealMove(helper: GameTestHelper) {
        for (action in 0..3) withChest(helper) { player, menu, chest ->
            val source = box(0 to ItemStack(Items.CARROT, 6))
            val sourceIndex = if (action == 2) 0 else 9
            player.inventory.setItem(sourceIndex, source)
            val opened = open(player, sourceIndex)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, opened.token, 64, 0, ClickType.PICKUP)
            val committed = source.get(DataComponents.CONTAINER)
            var observedRevoke = false
            chest.addListener {
                if ((0..26).any { chest.getItem(it).item === source.item }) {
                    observedRevoke = CarriedContainerAccess.accesses(player).isEmpty()
                }
            }
            when (action) {
                0 -> click(player, opened.token, 27, 0, ClickType.PICKUP)
                1 -> click(player, opened.token, 27, 0, ClickType.QUICK_MOVE)
                2 -> { chest.setItem(1, ItemStack(Items.STONE, 3)); click(player, opened.token, 1, 0, ClickType.SWAP) }
                3 -> click(player, opened.token, 27, 1, ClickType.THROW)
            }
            val moved = when (action) {
                0 -> menu.carried
                1 -> chest.getItem(0)
                2 -> chest.getItem(1)
                else -> helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)) {
                    it.item.`is`(Items.SHULKER_BOX) && it.item.get(DataComponents.CONTAINER) == committed
                }.single().item
            }
            check(moved.count == 1 && moved.get(DataComponents.CONTAINER) == committed &&
                committed!!.getStackInSlot(0).count == 6 && committed.getStackInSlot(1).count == 2 &&
                CarriedContainerAccess.accesses(player).isEmpty() && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "native source pickup/Shift/number/throw conserves committed content and permanently revokes its bank")
            if (action in 1..2) check(observedRevoke, "native chest change callback observes revoked authority before source movement")
            if (action == 2) check(player.inventory.getItem(0).`is`(Items.STONE) && player.inventory.getItem(0).count == 3,
                "native number key still completes the real exchange")
            check(!CarriedContainerAccess.click(player, listOf(opened.token), 63, 0, ClickType.PICKUP, 7), "late source token cannot operate")
        }
        withChest(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 6)))
            player.inventory.setItem(0, ItemStack(Items.STONE, 3))
            val opened = open(player)
            click(player, opened.token, 63, 0, ClickType.SWAP)
            check(player.inventory.getItem(0).`is`(Items.CARROT) && player.inventory.getItem(0).count == 6 && item(menu, 63).count == 3,
                "bank's ordinary number swap shares the real hotbar")
            click(player, opened.token, 63, 0, ClickType.THROW)
            check(item(menu, 63).count == 2 && player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
                helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)) { it.item.`is`(Items.STONE) }.sumOf { it.item.count } == 1,
                "bank throw commits and drops one real item with native callbacks")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun closingChestRevokesBeforeNativeCursorCleanupWithoutPrototypeRestoreOrUnrelatedIntentLoss(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.containerMenu = player.inventoryMenu
            player.inventory.setItem(11, box(0 to ItemStack(Items.DIAMOND, 5)))
            val inventoryToken = CarriedContainerAccess.open(player, 11)
            CarriedContainerAccess.close(player, inventoryToken, true)
            player.containerMenu = menu
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val opened = open(player)
            click(player, opened.token, 63, 1, ClickType.PICKUP)
            check(menu.carried.count == 3, "native cursor holds half the shulker apples before close")
            player.closeContainer()
            check(player.containerMenu === player.inventoryMenu && menu.carried.isEmpty() && player.inventoryMenu.carried.isEmpty() &&
                (0..35).sumOf { player.inventory.getItem(it).let { item -> if (item.`is`(Items.APPLE)) item.count else 0 } } == 3 &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 3 &&
                chest.isEmpty && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "host removal detaches bank before vanilla returns its one cursor exactly once")
            repeat(2) { player.doCloseContainer() }
            check((0..35).sumOf { player.inventory.getItem(it).let { item -> if (item.`is`(Items.APPLE)) item.count else 0 } } == 3 &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.token)) &&
                CarriedContainerAccess.prepareRestore(player, opened.token) == 0L,
                "duplicate cleanup cannot duplicate cursor or manufacture a transient prototype restore")
            val restored = CarriedContainerAccess.prepareRestore(player, inventoryToken)
            check(restored > 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(restored)) &&
                CarriedContainerAccess.accesses(player).single().sourceInventoryIndex == 11,
                "unrelated pre-existing inventory restoration remains intact after opening and closing the prototype")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun foreignTokensReplacedHostsSameIdsAndSourceConfigurationCannotReviveOldAuthority(helper: GameTestHelper) {
        withChest(helper) { player, oldMenu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val opened = open(player)
            withChest(helper) { other, _, _ ->
                other.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 8)))
                val foreign = open(other)
                check(!CarriedContainerPackets.readyOnServer(other, CarriedContainerPackets.Ready(opened.token)) &&
                    !CarriedContainerAccess.click(other, listOf(opened.token), 63, 0, ClickType.PICKUP, 7), "matching numeric host ID never grants foreign token authority")
                CarriedContainerPackets.closeOnServer(other, CarriedContainerPackets.Close(opened.token))
                check(CarriedContainerAccess.accesses(other).single().token == foreign.token && item(other.containerMenu, 63).count == 8,
                    "foreign Close cannot revoke another player's bound bank")
            }
            val replacement = ChestMenu.threeRows(7, player.inventory, SimpleContainer(27))
            player.containerMenu = replacement
            check(!CarriedContainerAccess.click(player, listOf(opened.token), 63, 0, ClickType.PICKUP, 7) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.token)) && CarriedContainerAccess.externalSlots(oldMenu).isEmpty(),
                "replacing the exact host object revokes even when its container ID is reused")
            val next = open(player, requestId = 2)
            oldMenu.carried = ItemStack(Items.STONE, 2)
            oldMenu.clicked(1, 0, ClickType.PICKUP, player)
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(opened.token))
            check(oldMenu.carried.count == 2 && CarriedContainerAccess.accesses(player).single().token == next.token && item(replacement, 63).count == 6,
                "old-object native clicks and late Close do not touch the replacement or its cursor")
            oldMenu.carried = ItemStack.EMPTY
            val enabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
            try {
                CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(false)
                check(!CarriedContainerAccess.click(player, listOf(next.token), 63, 0, ClickType.PICKUP, 7) &&
                    CarriedContainerAccess.accesses(player).isEmpty() && replacement.carried.isEmpty(), "server configuration revokes current bank before any operation")
            } finally { CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(enabled) }
            val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 3, 7))
            player.closeContainer()
            check(pending.token > 0 && !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)) &&
                !CarriedContainerAccess.click(player, listOf(pending.token), 0, 0, ClickType.PICKUP, 7), "pending while closing cannot append slots or resurrect a removed menu")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun inventoryOnlyRestoreRequestsOnChestDoNotConsumeAnUnrelatedInventoryIntent(helper: GameTestHelper) {
        withChest(helper) { player, menu, _ ->
            player.containerMenu = player.inventoryMenu
            player.inventory.setItem(11, box(0 to ItemStack(Items.DIAMOND, 5)))
            val token = CarriedContainerAccess.open(player, 11)
            CarriedContainerAccess.close(player, token, true)
            player.containerMenu = menu
            check(CarriedContainerPackets.restoreOnServer(player, CarriedContainerPackets.Restore(token, 1)).token == 0L,
                "inventory-only restore cannot bind to a chest")
            player.closeContainer()
            val restore = CarriedContainerPackets.restoreOnServer(player, CarriedContainerPackets.Restore(token, 2))
            check(restore.token > 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(restore.token)) &&
                CarriedContainerAccess.accesses(player).single().sourceInventoryIndex == 11,
                "a stale inventory request routed while using a chest cannot erase unrelated restore intent")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun shiftDoubleClickIntentsTransferOnlyMatchingStacksInTheSelectedRealInventory(helper: GameTestHelper) {
        for (zone in 0..2) withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6), 26 to ItemStack(Items.APPLE, 4)))
            chest.setItem(0, ItemStack(Items.APPLE, 5)); chest.setItem(1, ItemStack(Items.APPLE, 3))
            player.inventory.setItem(10, ItemStack(Items.APPLE, 7)); player.inventory.setItem(11, ItemStack(Items.APPLE, 2))
            val opened = open(player)
            val selected = requireNotNull(CarriedContainerAccess.interactionSlot(menu, listOf(0, 28, 63)[zone]))
            val matching = selected.item.copy()
            // Vanilla Shift-double-click emits QUICK_MOVE intents for matching slots in
            // the selected Slot's actual Container, not for every visible inventory.
            val targets = (menu.slots.toList() + CarriedContainerAccess.externalSlots(menu)).filter {
                it.container === selected.container && it.hasItem() && it.mayPickup(player) &&
                    ItemStack.isSameItemSameComponents(it.item, matching)
            }.map { it.index }
            targets.forEach { click(player, opened.token, it, 0, ClickType.QUICK_MOVE) }
            fun apples(items: List<ItemStack>) = items.sumOf { if (it.`is`(Items.APPLE)) it.count else 0 }
            val stocks = listOf(apples((0..26).map(chest::getItem)), apples((0..35).map(player.inventory::getItem)),
                apples((63..89).map { item(menu, it) }))
            check(stocks == when (zone) {
                0 -> listOf(0, 17, 10)
                1 -> listOf(17, 0, 10)
                else -> listOf(8, 19, 0)
            }, "same-real-inventory batch transfers preserve 27 apples and never sweep another zone")
            check(menu.carried.isEmpty && CarriedContainerAccess.accesses(player).single().token == opened.token &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.let {
                    if (zone == 2) it == ItemContainerContents.EMPTY else it.getStackInSlot(0).count == 6 && it.getStackInSlot(26).count == 4
                }, "native batch intents retain one empty cursor and commit only the selected bank when applicable")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun invalidNativeHostOrMalformedSlotTableCannotOpenReadyOrKeepOperating(helper: GameTestHelper) {
        for (alreadyReady in listOf(false, true)) {
            var validHost = true
            val backing = object : SimpleContainer(27) {
                override fun stillValid(player: Player): Boolean = validHost
            }
            withChest(helper, backing) { player, menu, chest ->
                player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
                chest.setItem(0, ItemStack(Items.DIAMOND, 4))
                val capture = Capture(); menu.setSynchronizer(capture)
                val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
                check(pending.token > 0, "valid native backing accepts a pending source")
                if (alreadyReady) check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)), "host initially Ready")
                menu.carried = ItemStack(Items.EMERALD, 2)
                validHost = false
                check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)) &&
                    !CarriedContainerAccess.click(player, listOf(pending.token), 0, 0, ClickType.PICKUP, 7) &&
                    CarriedContainerAccess.accesses(player).isEmpty(), "native stillValid=false revokes pending and Ready authority")
                menu.broadcastFullState()
                val snapshot = capture.snapshots.last()
                check(snapshot.first == 7 && snapshot.second.size == 63,
                    "invalid-host resync retains only the previously confirmed table and the real container ID")
                check(snapshot.second.drop(63).all { it.isEmpty } && menu.carried.count == 2 && chest.getItem(0).count == 4 &&
                    player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6,
                    "invalid-host requests neither expose bank contents nor overwrite native/source/cursor stock")
                validHost = true
                check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)) &&
                    !CarriedContainerAccess.click(player, listOf(pending.token), 63, 0, ClickType.PICKUP, 7),
                    "becoming valid again does not revive the revoked token")
            }
        }
        for (path in 0..2) withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val issued = if (path == 0) null else CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            if (path == 2) check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(issued!!.token)), "well-shaped host initially Ready")
            val originals = menu.slots.toList()
            CarriedContainerAccess.pinNativeSlots(menu)
            val changedIndex = if (path == 0) 27 else 0
            val original = menu.getSlot(changedIndex)
            // These are real Slot tables mutated by a hypothetical host integration, not
            // replacement interaction code. Identity, coordinates and numbering must all match.
            menu.slots[changedIndex] = when (path) {
                0 -> Slot(SimpleContainer(36), 9, original.x, original.y).apply { index = 27 }
                1 -> Slot(chest, 0, original.x + 1, original.y).apply { index = 0 }
                else -> menu.getSlot(1)
            }
            try {
                when (path) {
                    0 -> check(CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7)).token == 0L,
                        "foreign player-inventory backing is not an authorized source slot")
                    1 -> check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(issued!!.token)) && menu.slots.size == 63,
                        "altered native coordinates prevent Ready from appending a bank")
                    else -> check(!CarriedContainerAccess.click(player, listOf(issued!!.token), 63, 0, ClickType.PICKUP, 7),
                        "changed native numbering revokes an already-Ready host")
                }
                check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.isEmpty &&
                    player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6,
                    "malformed native shape leaves real stocks untouched and no live authority")
            } finally { originals.indices.forEach { menu.slots[it] = originals[it] } }
            if (issued != null) check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(issued.token)),
                "repairing a native table cannot resurrect its revoked token")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun replacingSourceDuringActiveCrossZoneQuickCraftCancelsAllTargetsAndKeepsFullCursor(helper: GameTestHelper) {
        for (kind in 0..1) withChest(helper) { player, menu, chest ->
            val source = box(0 to ItemStack(Items.CARROT, 5))
            player.inventory.setItem(9, source)
            val opened = open(player)
            val committed = source.get(DataComponents.CONTAINER)
            val capture = Capture(); menu.setSynchronizer(capture)
            menu.carried = ItemStack(Items.APPLE, 17)
            click(player, opened.token, -999, AbstractContainerMenu.getQuickcraftMask(0, kind), ClickType.QUICK_CRAFT)
            for (slot in listOf(1, 28, 64)) click(player, opened.token, slot, AbstractContainerMenu.getQuickcraftMask(1, kind), ClickType.QUICK_CRAFT)
            val replacement = source.copy()
            player.inventory.setItem(9, replacement)
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.count == 17 &&
                chest.getItem(1).isEmpty && player.inventory.getItem(10).isEmpty && item(menu, 64).isEmpty &&
                source.get(DataComponents.CONTAINER) == committed && replacement.get(DataComponents.CONTAINER) == committed,
                "same-data source replacement interrupts left/right drag before any zone commits, retaining all 17 cursor apples")
            menu.broadcastFullState()
            check(capture.snapshots.last().first == 7 && capture.snapshots.last().second.drop(63).all { it.isEmpty } &&
                !CarriedContainerAccess.click(player, listOf(opened.token), -999, AbstractContainerMenu.getQuickcraftMask(2, kind), ClickType.QUICK_CRAFT, 7) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.token)),
                "revoked-bank synchronization is empty and late final drag/Ready cannot write into the replacement")
            menu.clicked(1, 0, ClickType.PICKUP, player)
            check(chest.getItem(1).count == 17 && menu.carried.isEmpty,
                "the first native action after replacement places the entire cursor rather than just resetting a stale drag")
            val next = open(player, requestId = 2)
            click(player, next.token, 1, 0, ClickType.PICKUP)
            click(player, next.token, 64, 0, ClickType.PICKUP)
            check(next.token != opened.token && menu.carried.isEmpty && chest.getItem(1).isEmpty &&
                replacement.get(DataComponents.CONTAINER)!!.getStackInSlot(1).count == 17 && source.get(DataComponents.CONTAINER) == committed,
                "only a new explicit access can commit into the replacement; detached old source remains unchanged")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nonzeroHostWireRoundTripsAndIllegalClicksCannotChangeRealStocksOrAuthority(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 8)))
            chest.setItem(0, ItemStack(Items.DIAMOND, 4))
            val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess(), ConnectionType.NEOFORGE)
            try {
                fun <T : Any> roundTrip(codec: StreamCodec<RegistryFriendlyByteBuf, T>, value: T): T {
                    buf.clear(); codec.encode(buf, value)
                    return codec.decode(buf).also { check(buf.readableBytes() == 0, "codec consumes its full nonzero-ID payload") }
                }
                val request = CarriedContainerPackets.Open(9, 1, 7)
                val decodedOpen = roundTrip(CarriedContainerPackets.Open.CODEC, request)
                check(decodedOpen == request && decodedOpen.containerId == 7, "Open wire retains the real nonzero host ID")
                val accepted = CarriedContainerPackets.openOnServer(player, decodedOpen)
                val decodedState = roundTrip(CarriedContainerPackets.State.CODEC, accepted)
                check(decodedState == accepted && decodedState.status == 0 && decodedState.containerId == 7 && decodedState.token > 0,
                    "State wire retains the chest ID, accepted source, token and bank")
                check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(decodedState.token)), "wire-accepted session becomes Ready")
                val pickup = CarriedContainerPackets.Click(listOf(decodedState.token), 63, 1, ClickType.PICKUP, 7)
                val decodedClick = roundTrip(CarriedContainerPackets.Click.CODEC, pickup)
                check(decodedClick == pickup && CarriedContainerAccess.click(player, decodedClick.tokens, decodedClick.slot,
                    decodedClick.button, decodedClick.action, decodedClick.containerId) && menu.carried.count == 3 && item(menu, 63).count == 3,
                    "decoded nonzero-ID Click executes a conserving native right pickup")
                val before = menu.slots.map { it.item.copy() }
                val cursor = menu.carried.copy()
                val illegal = listOf(0, 8, -1).map { pickup.copy(containerId = it) } +
                    listOf(-1000, -998, -1, 90).map { pickup.copy(slot = it) } + listOf(
                        pickup.copy(tokens = emptyList()), pickup.copy(tokens = listOf(0L)),
                        pickup.copy(tokens = listOf(decodedState.token, decodedState.token)),
                        pickup.copy(tokens = listOf(decodedState.token, Long.MAX_VALUE)),
                        pickup.copy(button = 2), pickup.copy(action = ClickType.SWAP, button = 9),
                        pickup.copy(action = ClickType.THROW, button = 2), pickup.copy(action = ClickType.CLONE),
                        pickup.copy(slot = -999, action = ClickType.QUICK_MOVE, button = 0),
                        pickup.copy(action = ClickType.QUICK_CRAFT, button = AbstractContainerMenu.getQuickcraftMask(3, 0)),
                        pickup.copy(slot = -999, action = ClickType.QUICK_CRAFT, button = AbstractContainerMenu.getQuickcraftMask(1, 0)))
                for (invalid in illegal) {
                    val decoded = roundTrip(CarriedContainerPackets.Click.CODEC, invalid)
                    check(!CarriedContainerAccess.click(player, decoded.tokens, decoded.slot, decoded.button, decoded.action, decoded.containerId),
                        "wrong host, address, token set or action parameters are denied")
                }
                check(!CarriedContainerAccess.click(player, pickup.tokens, 63, 0, null, 7), "null API action is denied")
                var requestId = 2L
                for ((source, id) in listOf(10 to 0, 10 to 8, -1 to 7, 36 to 7, 40 to 7)) {
                    val invalid = roundTrip(CarriedContainerPackets.Open.CODEC, CarriedContainerPackets.Open(source, requestId++, id))
                    check(CarriedContainerPackets.openOnServer(player, invalid).token == 0L, "wrong-ID or non-direct-source Open cannot authorize")
                }
                check(before.indices.all { ItemStack.matches(before[it], menu.getSlot(it).item) } && ItemStack.matches(cursor, menu.carried) &&
                    CarriedContainerAccess.accesses(player).single().token == decodedState.token,
                    "all illegal wire/API intents leave every real chest/player/bank stack, source components, cursor and binding unchanged")
            } finally { buf.release() }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun unownedModifiedChestRetainsVanillaSlotsWhileModifiedOwnedChestStaysGuarded(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val extra = SimpleContainer(1).apply { setItem(0, ItemStack(Items.DIAMOND, 4)) }
            val extraSlot = (menu as AbstractContainerMenu as MenuSlotAccess).`latticeui$addSlot`(Slot(extra, 0, 200, 18))
            val rejected = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            check(rejected.token > 0L && rejected.status == 0 && menu.slots.size == 64,
                "a pre-existing third-party slot is part of the original generic topology, not an overlay slot")
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(rejected.token))
            menu.clicked(extraSlot.index, 0, ClickType.PICKUP, player)
            check(extra.getItem(0).isEmpty && menu.carried.`is`(Items.DIAMOND) && menu.carried.count == 4,
                "rejected overlay initialization must not intercept native pickup from an unowned appended ordinary Slot")
            menu.clicked(1, 0, ClickType.PICKUP, player)
            menu.clicked(1, 0, ClickType.PICKUP, player)
            menu.clicked(extraSlot.index, 1, ClickType.PICKUP, player)
            check(extra.getItem(0).count == 1 && menu.carried.count == 3 && chest.getItem(1).isEmpty,
                "vanilla native clicks use the same cursor for chest pickup and single-item placement into the ordinary appended slot")
            menu.clicked(extraSlot.index, 0, ClickType.PICKUP, player)
            check(extra.getItem(0).count == 4 && menu.carried.isEmpty && CarriedContainerAccess.accesses(player).isEmpty() &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6,
                "unowned native transfers conserve all four diamonds and leave the rejected carried source untouched")
        }
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            chest.setItem(0, ItemStack(Items.STONE, 3))
            val capture = Capture(); menu.setSynchronizer(capture)
            val opened = open(player)
            val extra = SimpleContainer(1).apply { setItem(0, ItemStack(Items.GOLD_INGOT, 2)) }
            val extraSlot = (menu as AbstractContainerMenu as MenuSlotAccess).`latticeui$addSlot`(Slot(extra, 0, 200, 18))
            menu.clicked(0, 0, ClickType.PICKUP, player)
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.isEmpty && chest.getItem(0).count == 3 &&
                CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "a modified already-owned host revokes its source and fails closed even for a native-target unversioned click")
            menu.clicked(extraSlot.index, 0, ClickType.PICKUP, player)
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(opened.token))
            menu.clicked(extraSlot.index, 0, ClickType.PICKUP, player)
            check(extra.getItem(0).count == 2 && menu.carried.isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6 &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.token)),
                "confirmed owned banks remain guarded after revocation/Close even when the later slot table is malformed")
            menu.broadcastFullState()
            check(capture.snapshots.last().second.size == 64 && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "rejection resynchronizes only the already confirmed table, never an unknown extra slot or revoked bank contents")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun compoundNativeSourcePickupDestinationAndOptionalReturnSurviveDeferredClose(helper: GameTestHelper) {
        // Server intent sequence only: actual touchscreen callback routing/gating still
        // requires the client regression and human acceptance, not this GameTest.
        for (returnSource in listOf(false, true)) withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 6)))
            val opened = open(player)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, opened.token, 64, 0, ClickType.PICKUP)
            val committed = player.inventory.getItem(9).copy()
            // An identical full one-item shulker stack cannot accept another shulker;
            // vanilla must retain the cursor for the optional return-to-source intent.
            if (returnSource) chest.setItem(0, committed.copy())
            click(player, opened.token, 27, 0, ClickType.PICKUP)
            check(CarriedContainerAccess.accesses(player).isEmpty() && player.inventory.getItem(9).isEmpty &&
                ItemStack.matches(menu.carried, committed) && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "tokened source pickup first revokes its bank, then transfers the committed source into the native host cursor")
            menu.clicked(0, 0, ClickType.PICKUP, player)
            if (returnSource) {
                check(ItemStack.matches(menu.carried, committed) && ItemStack.matches(chest.getItem(0), committed),
                    "full identical native destination retains the source on the same cursor without modifying either stack")
                menu.clicked(27, 0, ClickType.PICKUP, player)
            }
            val beforeClose = menu.slots.map { it.item.copy() }
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(opened.token, returnSource))
            check(menu.carried.isEmpty && player.inventoryMenu.carried.isEmpty &&
                beforeClose.indices.all { ItemStack.matches(beforeClose[it], menu.getSlot(it).item) } &&
                ItemStack.matches(chest.getItem(0), committed) &&
                (if (returnSource) ItemStack.matches(player.inventory.getItem(9), committed) else player.inventory.getItem(9).isEmpty) &&
                CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "Close after the native compound callback preserves exactly one transferred source or both pre-existing sources, with no cursor duplication/loss")
            check(CarriedContainerAccess.accesses(player).isEmpty() &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.token)) &&
                !CarriedContainerAccess.click(player, listOf(opened.token), 63, 0, ClickType.PICKUP, 7),
                "even returning the same source and a delayed restore-requesting Close cannot revive the old transient authority")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sameSourceOverlayWritesPreserveBackpackOrderAndRestoreLatestRealContentsWithOneBatchSync(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            player.inventory.setItem(11, ItemStack(Items.EMERALD, 2))
            val backpack = rememberBackpack(player, menu, 9, 10)
            val overlay = open(player, requestId = 3)
            click(player, overlay.token, 63, 1, ClickType.PICKUP)
            check(menu.carried.count == 3 && item(menu, 63).count == 3, "overlay uses the real chest cursor to take half of A's apples")
            click(player, overlay.token, 0, 0, ClickType.PICKUP)
            click(player, overlay.token, 0, 0, ClickType.PICKUP)
            click(player, overlay.token, 64, 0, ClickType.PICKUP)
            click(player, overlay.token, 29, 0, ClickType.PICKUP)
            click(player, overlay.token, 65, 0, ClickType.PICKUP)
            check(menu.carried.isEmpty && chest.isEmpty && player.inventory.getItem(11).isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.let {
                    it.getStackInSlot(0).count == 3 && it.getStackInSlot(1).count == 3 && it.getStackInSlot(2).count == 2
                }, "repeated authorized writes commit six apples and two real emeralds into the current source, never a cursor/storage copy")
            player.closeContainer()
            val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.snapshots.clear(); capture.cursors.clear()
            val restored = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(4))
            check(restored.results.map { it.sourceInventoryIndex } == listOf(9, 10) && restored.results.all { it.status == 0 && it.token > 0 },
                "same-source overlay open/write/host close preserves A then unaffected B in their original backpack order")
            val tokens = restored.results.map { it.token }
            check(tokens.none { it == overlay.token || it in backpack.map { old -> old.token } } && capture.snapshots.isEmpty(),
                "backpack restore reserves new pending tokens without an intermediate full snapshot")
            check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(4, tokens)) &&
                capture.snapshots.size == 1 && capture.snapshots.single().first == 0 &&
                capture.snapshots.single().second[46].count == 3 && capture.snapshots.single().second[47].count == 3 &&
                capture.snapshots.single().second[48].`is`(Items.EMERALD) && capture.snapshots.single().second[48].count == 2 &&
                capture.snapshots.single().second[73].`is`(Items.CARROT) && capture.snapshots.single().second[73].count == 7 &&
                capture.cursors.single().isEmpty && player.inventoryMenu.carried.isEmpty,
                "one inventory batch Ready reads and synchronizes latest real A/B contents, not the old six-apple snapshot")
            check(!CarriedContainerAccess.click(player, backpack.map { it.token }, 46, 0, ClickType.PICKUP) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(overlay.token)),
                "old backpack and overlay authority cannot regain access after restore")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun endingOverlayPreservesOnlyExistingEligibleBackpackIntentIncludingPendingClose(helper: GameTestHelper) {
        for (path in 0..3) withChest(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            val backpack = if (path == 1) emptyList() else rememberBackpack(player, menu, 9, 10)
            if (path == 2) CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(backpack.first().token))
            val overlay = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 3, 7))
            check(overlay.token > 0, "transient access accepts the directly carried source whether or not it has backpack history")
            if (path != 3) {
                check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(overlay.token)), "transient access Ready")
                menu.carried = ItemStack(Items.EMERALD, 2)
                click(player, overlay.token, 64, 0, ClickType.PICKUP)
            }
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(overlay.token, false))
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(overlay.token, false))
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.isEmpty &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(overlay.token)),
                "V-equivalent transient Close, its replay and pending late Ready do not retain overlay authority")
            player.closeContainer()
            val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.snapshots.clear()
            val saved = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(4))
            val expectedSources = when (path) { 1 -> emptyList(); 2 -> listOf(10); else -> listOf(9, 10) }
            check(saved.results.map { it.sourceInventoryIndex } == expectedSources && saved.results.all { it.status == 0 },
                "ending an overlay preserves eligible history, creates no overlay-only history, and cannot revive explicitly cancelled backpack A")
            if (saved.results.isNotEmpty()) {
                check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(4, saved.results.map { it.token })) &&
                    capture.snapshots.size == 1 && player.inventoryMenu.carried.isEmpty,
                    "surviving backpack intentions still use one fresh batch synchronization")
                if (path == 0) check(player.inventoryMenu.getSlot(47).item.`is`(Items.EMERALD) && player.inventoryMenu.getSlot(47).item.count == 2,
                    "existing backpack A reopens with its latest overlay write after explicit overlay end")
                if (path == 3) check(player.inventoryMenu.getSlot(46).item.count == 6 && player.inventoryMenu.getSlot(47).item.isEmpty,
                    "closing a pending overlay leaves the original six-apple source and backpack intent unchanged")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun movingOrReplacingOverlaySourceCancelsBackpackIntentEvenAfterMoveBackAndImmediateReopen(helper: GameTestHelper) {
        for (action in 0..4) withChest(helper) { player, menu, chest ->
            val sourceIndex = if (action == 2) 0 else 9
            player.inventory.setItem(sourceIndex, box(0 to ItemStack(Items.CARROT, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.APPLE, 7)))
            val backpack = rememberBackpack(player, menu, sourceIndex, 10)
            val overlay = open(player, sourceIndex, 3)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, overlay.token, 64, 0, ClickType.PICKUP)
            val committed = player.inventory.getItem(sourceIndex).copy()
            val nativeSourceSlot = if (action == 2) 54 else 27
            when (action) {
                0 -> {
                    click(player, overlay.token, nativeSourceSlot, 0, ClickType.PICKUP)
                    menu.clicked(nativeSourceSlot, 0, ClickType.PICKUP, player)
                }
                1 -> {
                    click(player, overlay.token, nativeSourceSlot, 0, ClickType.QUICK_MOVE)
                    menu.clicked(0, 0, ClickType.PICKUP, player)
                    menu.clicked(nativeSourceSlot, 0, ClickType.PICKUP, player)
                }
                2 -> {
                    chest.setItem(1, ItemStack(Items.STONE, 3))
                    click(player, overlay.token, 1, 0, ClickType.SWAP)
                    menu.clicked(1, 0, ClickType.PICKUP, player)
                    menu.clicked(nativeSourceSlot, 0, ClickType.PICKUP, player)
                    menu.clicked(2, 0, ClickType.PICKUP, player)
                }
                3 -> {
                    click(player, overlay.token, nativeSourceSlot, 1, ClickType.THROW)
                    val dropped = helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)) {
                        ItemStack.matches(it.item, committed)
                    }.single()
                    val pickedUp = dropped.item.copy(); dropped.discard()
                    player.inventory.setItem(sourceIndex, pickedUp)
                }
                else -> player.inventory.setItem(sourceIndex, player.inventory.getItem(sourceIndex).copy())
            }
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.isEmpty &&
                ItemStack.matches(player.inventory.getItem(sourceIndex), committed),
                "native source pickup/Shift/number/throw or same-data replacement conserves committed content but revokes old access before move-back")
            val reopened = open(player, sourceIndex, 4)
            menu.carried = ItemStack(Items.DIAMOND, 2)
            click(player, reopened.token, 65, 0, ClickType.PICKUP)
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(reopened.token))
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(overlay.token))
            player.closeContainer()
            val saved = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(5))
            check(saved.results.map { it.sourceInventoryIndex } == listOf(10) && saved.results.single().status == 0 &&
                !CarriedContainerAccess.click(player, backpack.map { it.token }, 46, 0, ClickType.PICKUP),
                "move-back and an immediate overlay reopen/write cannot resurrect cancelled A; unaffected B keeps its backpack intent")
            check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(5, saved.results.map { it.token })) &&
                player.inventoryMenu.getSlot(46).item.count == 7 && player.inventory.getItem(sourceIndex).get(DataComponents.CONTAINER)!!.let {
                    it.getStackInSlot(0).count == 6 && it.getStackInSlot(1).count == 2 && it.getStackInSlot(2).count == 2
                }, "latest real A remains carried but only B is auto-restored; no old stock is written back")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun externalSourceChangesAndDisabledAccessCannotBePromotedIntoRefreshedBackpackHistory(helper: GameTestHelper) {
        for (path in 0..3) withChest(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            rememberBackpack(player, menu, 9, 10)
            val overlay = open(player, requestId = 3)
            val source = player.inventory.getItem(9)
            val enabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
            try {
                when (path) {
                    0 -> source.set(DataComponents.CONTAINER, box(0 to ItemStack(Items.CARROT, 24)).get(DataComponents.CONTAINER)!!)
                    1 -> { source.grow(1); source.shrink(1) }
                    2 -> { CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(false); CarriedContainerAccess.check(player) }
                    else -> source.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putInt("external", 42) }))
                }
                if (path == 3) {
                    menu.carried = ItemStack(Items.DIAMOND, 2)
                    click(player, overlay.token, 64, 0, ClickType.PICKUP)
                    check(menu.carried.isEmpty && source.get(DataComponents.CUSTOM_DATA)!!.copyTag().getInt("external") == 42,
                        "a legal overlay write may retain current metadata but must not refresh history whose full pre-write source data no longer matches")
                } else check(!CarriedContainerAccess.click(player, listOf(overlay.token), 64, 0, ClickType.PICKUP, 7) && menu.carried.isEmpty,
                    "external contents, transient source count changes and capability disable revoke old write authority before any bank operation")
            } finally { CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(enabled) }
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(overlay.token))
            val explicit = open(player, requestId = 4)
            menu.carried = ItemStack(Items.EMERALD)
            click(player, explicit.token, 65, 0, ClickType.PICKUP)
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(explicit.token))
            player.closeContainer()
            val saved = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(5))
            check(saved.results.map { it.sourceInventoryIndex } == if (path == 2) emptyList<Int>() else listOf(10),
                "re-enabling/reopening and legal writes cannot reconstruct cancelled or externally mismatched A history; disable also cancels B of the same kind")
            check(source.get(DataComponents.CONTAINER)!!.getStackInSlot(2).count == 1 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7,
                "new real overlay content and unaffected physical B stock survive without restoring any old snapshot")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun pendingReopenLateAndForeignOperationsCannotLoseOrCrossRefreshExistingBackpackIntent(helper: GameTestHelper) {
        withChest(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val backpack = rememberBackpack(player, menu, 9).single()
            val overlay = open(player, requestId = 3)
            click(player, overlay.token, 63, 1, ClickType.PICKUP)
            click(player, overlay.token, 64, 0, ClickType.PICKUP)
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(overlay.token))
            val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 4, 7))
            check(pending.token > 0 && CarriedContainerAccess.accesses(player).single().ready == false,
                "a second transient open can be pending while the old backpack intent retains already committed contents")
            withChest(helper) { other, otherMenu, _ ->
                other.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 8)))
                val otherBackpack = rememberBackpack(other, otherMenu, 9).single()
                val otherOverlay = open(other, requestId = 3)
                check(!CarriedContainerPackets.readyOnServer(other, CarriedContainerPackets.Ready(pending.token)) &&
                    !CarriedContainerAccess.click(other, listOf(overlay.token), 63, 0, ClickType.PICKUP, 7) &&
                    !CarriedContainerAccess.click(player, listOf(otherOverlay.token), 63, 0, ClickType.PICKUP, 7),
                    "foreign tokens cannot confirm or mutate either exact player's transient access")
                CarriedContainerPackets.closeOnServer(other, CarriedContainerPackets.Close(backpack.token))
                CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(otherBackpack.token))
                otherMenu.carried = ItemStack(Items.DIAMOND, 2)
                click(other, otherOverlay.token, 64, 0, ClickType.PICKUP)
                CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(pending.token))
                check(!CarriedContainerAccess.click(player, listOf(overlay.token), 63, 0, ClickType.PICKUP, 7) &&
                    !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)) && menu.carried.isEmpty,
                    "pending Close and delayed earlier writes/Ready do not revive or corrupt the retained source")
                player.closeContainer()
                val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.snapshots.clear()
                val saved = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(5))
                check(saved.results.map { it.sourceInventoryIndex } == listOf(9) && saved.results.single().token != backpack.token &&
                    CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(5, saved.results.map { it.token })) &&
                    capture.snapshots.size == 1 && player.inventoryMenu.getSlot(46).item.`is`(Items.APPLE) &&
                    player.inventoryMenu.getSlot(46).item.count == 3 && player.inventoryMenu.getSlot(47).item.`is`(Items.APPLE) &&
                    player.inventoryMenu.getSlot(47).item.count == 3,
                    "foreign Close/write and pending reopen leave owner's original intent and latest two three-apple stacks intact")
                other.closeContainer()
                val otherSaved = CarriedContainerPackets.savedRestoreOnServer(other, CarriedContainerPackets.SavedRestore(4))
                check(otherSaved.results.map { it.sourceInventoryIndex } == listOf(9) &&
                    CarriedContainerPackets.batchReadyOnServer(other, CarriedContainerPackets.BatchReady(4, otherSaved.results.map { it.token })) &&
                    other.inventoryMenu.getSlot(46).item.count == 8 && other.inventoryMenu.getSlot(47).item.`is`(Items.DIAMOND) &&
                    other.inventoryMenu.getSlot(47).item.count == 2 && other.inventoryMenu.carried.isEmpty,
                    "other player refreshes only its own eight-carrot/two-diamond source and backpack record")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeArchiveReloadRetainsUpdatedOverlayExpectedDataAndOriginalBackpackOrderWithoutOldAuthority(helper: GameTestHelper) {
        withChest(helper) { player, menu, _ ->
            val source = box(0 to ItemStack(Items.APPLE, 6)).apply {
                set(DataComponents.CUSTOM_NAME, Component.literal("remembered A"))
                set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putInt("marker", 17) }))
            }
            player.inventory.setItem(9, source)
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            val backpack = rememberBackpack(player, menu, 9, 10)
            val overlay = open(player, requestId = 3)
            click(player, overlay.token, 63, 1, ClickType.PICKUP)
            click(player, overlay.token, 64, 0, ClickType.PICKUP)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, overlay.token, 65, 0, ClickType.PICKUP)
            check(menu.carried.isEmpty, "all native cursor stock is committed before the real player archive is saved")
            // Actual controlled native Entity save/load, including Inventory and NeoForgeData;
            // never call a private restore serializer or install an old inventory snapshot in a bank.
            val archive = player.saveWithoutId(CompoundTag())
            player.closeContainer()
            player.load(archive)
            val reloaded = player.inventory.getItem(9)
            check(reloaded !== source && reloaded.get(DataComponents.CUSTOM_NAME)!!.string == "remembered A" &&
                reloaded.get(DataComponents.CUSTOM_DATA)!!.copyTag().getInt("marker") == 17 &&
                reloaded.get(DataComponents.CONTAINER)!!.let {
                    it.getStackInSlot(0).count == 3 && it.getStackInSlot(1).count == 3 && it.getStackInSlot(2).count == 2
                } && player.inventoryMenu.carried.isEmpty,
                "native reload creates a new equivalent original-slot source with literal latest contents and full preserved name/custom data, but no cursor copy")
            val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.snapshots.clear(); capture.cursors.clear()
            val saved = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(4))
            check(saved.results.map { it.sourceInventoryIndex } == listOf(9, 10) && saved.results.all { it.status == 0 && it.token > 0 } &&
                saved.results.none { it.token == overlay.token || it.token in backpack.map { old -> old.token } } && capture.snapshots.isEmpty(),
                "updated full native expected-source records survive reload in original A/B order and issue only new pending authority")
            check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(4, saved.results.map { it.token })) &&
                capture.snapshots.size == 1 && capture.cursors.single().isEmpty &&
                player.inventoryMenu.getSlot(46).item.count == 3 && player.inventoryMenu.getSlot(47).item.count == 3 &&
                player.inventoryMenu.getSlot(48).item.`is`(Items.EMERALD) && player.inventoryMenu.getSlot(48).item.count == 2 &&
                player.inventoryMenu.getSlot(73).item.`is`(Items.CARROT) && player.inventoryMenu.getSlot(73).item.count == 7 &&
                !CarriedContainerAccess.click(player, backpack.map { it.token }, 46, 0, ClickType.PICKUP) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(overlay.token)),
                "one batch sync reads the latest native reload inventory; old tokens cannot write back or reactivate archived access")
        }
        helper.succeed()
    }
}

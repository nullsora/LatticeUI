package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.server.ShulkerAccess
import com.nullsora.latticeui.server.ShulkerPackets
import com.nullsora.latticeui.server.ShulkerConfig
import com.nullsora.latticeui.server.CarriedKind
import com.nullsora.latticeui.client.CreativeInventorySlotSelection
import com.mojang.authlib.GameProfile
import io.netty.channel.embedded.EmbeddedChannel
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.level.GameType
import net.minecraft.world.ContainerHelper
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.phys.AABB
import net.minecraft.network.chat.Component
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import java.util.UUID

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object EnderAccessGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun player(helper: GameTestHelper): ServerPlayer {
        val cookie = CommonListenerCookie.createInitial(GameProfile(UUID.randomUUID(), "ender-test"), false)
        val player = ServerPlayer(helper.level.server, helper.level, cookie.gameProfile(), cookie.clientInformation())
        val connection = Connection(PacketFlow.SERVERBOUND)
        EmbeddedChannel(connection)
        helper.level.server.playerList.placeNewPlayer(connection, player, cookie)
        player.setGameMode(GameType.SURVIVAL)
        return player
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun tokenedHotbarEnderSourceSwapCompletesThenSynchronizesEmptyAndOccupiedAccessedCells(helper: GameTestHelper) {
        for (occupied in listOf(false, true)) {
            val player = player(helper)
            val source = ItemStack(Items.ENDER_CHEST, 4)
            val embedded = NonNullList.withSize(27, ItemStack.EMPTY)
            embedded[0] = ItemStack(Items.DIAMOND, 3)
            val sourceContents = ItemContainerContents.fromItems(embedded)
            source.set(DataComponents.CONTAINER, sourceContents)
            player.inventory.setItem(0, source)
            if (occupied) player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
            player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)

            // A real vanilla prediction menu with local mirror slots. The synchronizer is
            // the outward packet seam; no private access state or callback order is asserted.
            val predictionPlayer = helper.makeMockPlayer(GameType.SURVIVAL)
            val prediction = predictionPlayer.inventoryMenu
            check(ShulkerAccess.ensureSlots(prediction), "prediction has the confirmed slot table")
            ShulkerAccess.setClientKind(prediction, CarriedKind.ENDER)
            player.inventoryMenu.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                    // The predictor lives in a ServerLevel, not a client world. Do not
                    // rewrite unchanged empty crafting slots and invoke server recipe callbacks.
                    items.forEachIndexed { index, item ->
                        if (!ItemStack.matches(prediction.getSlot(index).item, item))
                            prediction.setItem(index, menu.stateId, item.copy())
                    }
                    prediction.carried = carried.copy()
                }
                override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) {
                    prediction.setItem(slot, menu.stateId, item.copy())
                }
                override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) { prediction.carried = item.copy() }
                override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
            })
            val opened = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(0, 1))
            check(opened.status == 0 && ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(opened.token)),
                "real network handshake authorizes the ender bank")
            prediction.clicked(46, 0, ClickType.SWAP, predictionPlayer)
            check(prediction.getSlot(46).item.count == 4 &&
                if (occupied) predictionPlayer.inventory.getItem(0).count == 5 else predictionPlayer.inventory.getItem(0).isEmpty,
                "vanilla prediction moves the source into the accessed cell")

            check(ShulkerAccess.click(player, opened.token, 46, 0, ClickType.SWAP), "tokened swap is processed")
            check(player.enderChestInventory.getItem(0) === source &&
                (if (occupied) player.inventory.getItem(0).`is`(Items.APPLE) && player.inventory.getItem(0).count == 5
                 else player.inventory.getItem(0).isEmpty),
                "tokened hotbar source swap must complete against the real ender backing before detach")
            check(ShulkerAccess.token(player) == 0L &&
                !ShulkerAccess.click(player, opened.token, 46, 0, ClickType.SWAP) &&
                !ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(opened.token)) &&
                source.count == 4 && source.get(DataComponents.CONTAINER) == sourceContents,
                "swap revokes the old token without source-component writeback")
            check(player.inventoryMenu.carried.`is`(Items.CARROT) && player.inventoryMenu.carried.count == 2 &&
                prediction.carried.`is`(Items.CARROT) && prediction.carried.count == 2,
                "both sides retain the unchanged shared cursor")
            check((0 until 73).all { index -> ItemStack.matches(prediction.getSlot(index).item, player.inventoryMenu.getSlot(index).item) },
                "outward synchronization corrects the predicted native slots and clears the detached mirror bank")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceSwapStillRejectsUnversionedPendingStaleForgedAndForeignAccessAndShulkerSelfInsertion(helper: GameTestHelper) {
        val first = player(helper)
        val source = ItemStack(Items.ENDER_CHEST, 4)
        first.inventory.setItem(0, source)
        first.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        first.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        val pending = ShulkerPackets.openOnServer(first, ShulkerPackets.Open(0, 1))
        check(!ShulkerAccess.click(first, pending.token, 46, 0, ClickType.SWAP) &&
            !ShulkerPackets.readyOnServer(first, ShulkerPackets.Ready(pending.token + 1)) &&
            first.inventoryMenu.slots.size == 46 && first.inventory.getItem(0) === source,
            "pending or forged Ready cannot enable a source swap")
        check(ShulkerPackets.readyOnServer(first, ShulkerPackets.Ready(pending.token)), "first matching Ready")

        val second = player(helper)
        val otherSource = ItemStack(Items.ENDER_CHEST, 7)
        second.inventory.setItem(0, otherSource)
        second.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 3))
        second.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        val other = ShulkerPackets.openOnServer(second, ShulkerPackets.Open(0, 1))
        check(ShulkerPackets.readyOnServer(second, ShulkerPackets.Ready(other.token)), "second matching Ready")
        check(!ShulkerAccess.click(first, other.token, 46, 0, ClickType.SWAP) &&
            !ShulkerAccess.click(second, pending.token, 46, 0, ClickType.SWAP) &&
            !ShulkerAccess.click(first, Long.MAX_VALUE, 46, 0, ClickType.SWAP) &&
            ShulkerAccess.token(first) == pending.token && ShulkerAccess.token(second) == other.token,
            "foreign and forged Click cannot exchange or revoke the authorized sources")

        first.inventoryMenu.clicked(46, 0, ClickType.SWAP, first)
        check(first.inventory.getItem(0) === source && first.enderChestInventory.getItem(0).count == 5 &&
            first.inventoryMenu.carried.count == 2 &&
            !ShulkerAccess.click(first, pending.token, 46, 0, ClickType.SWAP) &&
            !ShulkerPackets.readyOnServer(first, ShulkerPackets.Ready(pending.token)),
            "unversioned appended-slot swap cannot move the source, and its invalidated token stays stale")
        val late = ShulkerPackets.openOnServer(first, ShulkerPackets.Open(0, 2))
        check(late.token > pending.token && !ShulkerAccess.click(first, late.token, 46, 0, ClickType.SWAP),
            "reopened pending bank cannot exchange before Ready")
        ShulkerAccess.close(first, late.token)
        check(!ShulkerPackets.readyOnServer(first, ShulkerPackets.Ready(late.token)) &&
            !ShulkerAccess.click(first, late.token, 46, 0, ClickType.SWAP) && first.inventory.getItem(0) === source &&
            first.enderChestInventory.getItem(0).count == 5 && first.inventoryMenu.carried.count == 2,
            "late requests after Close cannot revive a stable operation")

        check(ShulkerAccess.click(second, other.token, 9, 0, ClickType.SWAP) &&
            ShulkerAccess.token(second) == 0L && second.inventory.getItem(9) === otherSource &&
            second.inventory.getItem(0).isEmpty && second.enderChestInventory.getItem(0).count == 3 &&
            second.inventoryMenu.carried.count == 2, "ordinary player-slot source swaps still move normally")

        val shulkerPlayer = player(helper)
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        items[0] = ItemStack(Items.APPLE, 6)
        val contents = ItemContainerContents.fromItems(items)
        val shulker = ItemStack(Items.SHULKER_BOX).apply { set(DataComponents.CONTAINER, contents) }
        shulkerPlayer.inventory.setItem(0, shulker)
        val box = ShulkerPackets.openOnServer(shulkerPlayer, ShulkerPackets.Open(0, 1))
        check(ShulkerPackets.readyOnServer(shulkerPlayer, ShulkerPackets.Ready(box.token)), "shulker matching Ready")
        check(ShulkerAccess.click(shulkerPlayer, box.token, 46, 0, ClickType.SWAP) &&
            ShulkerAccess.token(shulkerPlayer) == 0L && shulkerPlayer.inventory.getItem(0) === shulker &&
            shulker.get(DataComponents.CONTAINER) == contents && shulkerPlayer.inventoryMenu.carried.isEmpty,
            "shulker source exchange into itself remains cancelled without component or cursor mutation")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun readyOpensRealEnderInventoryBidirectionallyWithoutSourceWriteback(helper: GameTestHelper) {
        val player = player(helper)
        val source = ItemStack(Items.ENDER_CHEST, 4)
        val embedded = NonNullList.withSize(27, ItemStack.EMPTY)
        embedded[0] = ItemStack(Items.DIAMOND, 3)
        val component = ItemContainerContents.fromItems(embedded)
        source.set(DataComponents.CONTAINER, component)
        player.inventory.setItem(9, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        val reply = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(9, 1))
        check(reply.status == 0 && reply.token > 0, "direct stacked ender source must authorize")
        check(player.inventoryMenu.slots.size == 46 &&
            !ShulkerAccess.click(player, reply.token, 46, 0, ClickType.PICKUP), "Ready barrier keeps native menu")
        check(ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(reply.token)), "matching Ready activates ender access")
        check(player.inventoryMenu.slots.size == 73 && player.inventoryMenu.getSlot(46).item.count == 5,
            "exactly 27 slots show the player's real ender inventory, not source contents")
        ShulkerAccess.click(player, reply.token, 46, 1, ClickType.PICKUP)
        check(player.inventoryMenu.carried.count == 3 && player.enderChestInventory.getItem(0).count == 2,
            "pickup immediately changes real ender inventory and the shared cursor")
        ShulkerAccess.click(player, reply.token, 47, 0, ClickType.PICKUP)
        check(player.enderChestInventory.getItem(1).count == 3 && player.inventoryMenu.carried.isEmpty,
            "deposit immediately reaches the real inventory")
        player.enderChestInventory.setItem(2, ItemStack(Items.CARROT, 7))
        check(player.inventoryMenu.getSlot(48).item.count == 7, "external ender mutation is immediately visible")
        ShulkerAccess.close(player, reply.token)
        check((46..72).all { player.inventoryMenu.getSlot(it).item.isEmpty } &&
            player.enderChestInventory.getItem(2).count == 7 && source.get(DataComponents.CONTAINER) == component,
            "close only unbinds the view; neither real inventory nor source component is cleared or written back")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceCountChangeRevokesBeforeMutationEvenIfCountIsRestored(helper: GameTestHelper) {
        val player = player(helper)
        val source = ItemStack(Items.ENDER_CHEST, 4)
        player.inventory.setItem(9, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        val token = ShulkerAccess.open(player, 9)
        check(token > 0, "ender opened")
        source.shrink(1)
        source.grow(1) // A tick/count snapshot cannot detect this split and merge.
        check(ShulkerAccess.token(player) == 0L && source.count == 4 &&
            player.enderChestInventory.getItem(0).count == 5 &&
            !ShulkerAccess.click(player, token, 46, 0, ClickType.PICKUP),
            "any actual count mutation must revoke immediately, even before a restoring merge")
        val pending = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(9, 1))
        source.grow(1)
        source.shrink(1)
        check(!ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(pending.token)),
            "a changed then restored pending source cannot accept late Ready")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun indirectShiftMergeRevokesBeforeCountChangeAndFinishesAgainstRealBacking(helper: GameTestHelper) {
        val player = player(helper)
        for (i in 0..35) player.inventory.setItem(i, ItemStack(Items.STONE, 64))
        val source = ItemStack(Items.ENDER_CHEST, 60)
        player.inventory.setItem(0, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.ENDER_CHEST, 5))
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        val token = ShulkerAccess.open(player, 0)
        check(ShulkerAccess.click(player, token, 46, 0, ClickType.QUICK_MOVE), "real native Shift processed")
        check(ShulkerAccess.token(player) == 0L && source.count == 64 &&
            player.enderChestInventory.getItem(0).count == 1 && player.inventoryMenu.carried.count == 2 &&
            (46..72).all { player.inventoryMenu.getSlot(it).item.isEmpty },
            "indirect source merge revokes but the authorized transfer retains its real remainder and cursor")
        check(!ShulkerAccess.click(player, token, 46, 0, ClickType.PICKUP), "revoked click cannot touch remainder")

        // Observe revocation at the outward menu synchronization seam, while the source
        // still has its old count. A post-tick or post-mutation check cannot satisfy this.
        ShulkerAccess.open(player, 0)
        var observing = false
        var countAtRevocation = -1
        player.inventoryMenu.setSynchronizer(object : ContainerSynchronizer {
            override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) = Unit
            override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) {
                if (observing && slot == 46 && item.isEmpty) countAtRevocation = source.count
            }
            override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
            override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
        })
        observing = true
        source.shrink(1)
        check(countAtRevocation == 64 && source.count == 63, "view revoked before the actual source mutation")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun vanillaInventoryPickupAndPartialClearRevokeWithoutLosingRemainingStack(helper: GameTestHelper) {
        val player = player(helper)
        val source = ItemStack(Items.ENDER_CHEST, 4)
        player.inventory.setItem(0, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        val opened = ShulkerAccess.open(player, 0)
        source.setCount(4)
        check(ShulkerAccess.token(player) == opened, "setting the same count is not a mutation")
        check(player.inventory.add(ItemStack(Items.ENDER_CHEST, 2)) && source.count == 6,
            "vanilla Inventory.addResource merges a pickup into the original source")
        source.shrink(2) // restore before asking for token, ruling out a tick-only check
        check(ShulkerAccess.token(player) == 0L && player.inventory.getItem(0) === source,
            "automatic merge revokes without replacing or locking the source")
        ShulkerAccess.open(player, 0)
        check(ContainerHelper.clearOrCountMatchingItems(player.inventory, { it.`is`(Items.ENDER_CHEST) }, 1, false) == 1 &&
            source.count == 3, "vanilla partial clear shrinks in place")
        source.grow(1)
        check(ShulkerAccess.token(player) == 0L && player.enderChestInventory.getItem(0).count == 5,
            "partial clear revokes immediately, not after a tick")
        val next = ShulkerAccess.open(player, 0)
        check(next > opened, "explicit reopening is possible after ordinary mutations")
        val split = source.split(1)
        check(split.count == 1 && source.count == 3 && ShulkerAccess.token(player) == 0L,
            "direct splitting keeps both portions and ends access")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun enrollingEnderSourceCancelsNativeDragAndPreservesEntireCursor(helper: GameTestHelper) {
        val player = player(helper)
        val source = ItemStack(Items.ENDER_CHEST, 4)
        player.inventory.setItem(9, source)
        player.inventory.setItem(10, ItemStack(Items.APPLE, 3))
        val token = ShulkerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.ENDER_CHEST, 8)
        fun drag(slot: Int, phase: Int) = ShulkerAccess.click(player, token, slot,
            AbstractContainerMenu.getQuickcraftMask(phase, 0), ClickType.QUICK_CRAFT)
        check(drag(-999, 0) && drag(47, 1), "drag enrolled a real ender cell")
        check(drag(9, 1), "source enrollment request processed as cancellation")
        check(ShulkerAccess.token(player) == 0L && source.count == 4 &&
            player.inventoryMenu.carried.count == 8 && player.enderChestInventory.isEmpty && !drag(-999, 2),
            "source enrollment ends access and cancels every uncommitted distribution")
        player.inventoryMenu.clicked(10, 0, ClickType.PICKUP, player)
        check(player.inventoryMenu.carried.`is`(Items.APPLE) && player.inventoryMenu.carried.count == 3 &&
            player.inventory.getItem(10).`is`(Items.ENDER_CHEST) && player.inventory.getItem(10).count == 8,
            "first later native click works without leaked drag state or a swallowed cursor")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun independentServerSwitchesCoverAllCombinationsAndPendingOrActiveShutdown(helper: GameTestHelper) {
        val shulkerEnabled = ShulkerConfig.ENABLED.get()
        val enderEnabled = ShulkerConfig.ENDER_ENABLED.get()
        try {
            for (shulker in listOf(false, true)) for (ender in listOf(false, true)) {
                ShulkerConfig.ENABLED.set(shulker)
                ShulkerConfig.ENDER_ENABLED.set(ender)
                val player = player(helper)
                player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 3))
                player.inventory.setItem(10, ItemStack(Items.SHULKER_BOX))
                val enderReply = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(9, 1))
                check(enderReply.status == if (ender) 0 else 1, "ender switch is independent of shulker switch")
                if (ender) ShulkerAccess.close(player, enderReply.token)
                val shulkerReply = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(10, 2))
                check(shulkerReply.status == if (shulker) 0 else 1, "shulker switch is independent of ender switch")
                if (shulker) ShulkerAccess.close(player, shulkerReply.token)
            }
            for (kind in CarriedKind.entries) for (active in listOf(false, true)) {
                ShulkerConfig.ENABLED.set(true)
                ShulkerConfig.ENDER_ENABLED.set(true)
                val player = player(helper)
                player.inventory.setItem(9, ItemStack(if (kind == CarriedKind.ENDER) Items.ENDER_CHEST else Items.SHULKER_BOX))
                player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 6))
                val reply = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(9, 1))
                check(reply.status == 0 && reply.kind == kind, "kind authorized")
                if (active) check(ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(reply.token)), "active handshake")
                val own = if (kind == CarriedKind.ENDER) ShulkerConfig.ENDER_ENABLED else ShulkerConfig.ENABLED
                val other = if (kind == CarriedKind.ENDER) ShulkerConfig.ENABLED else ShulkerConfig.ENDER_ENABLED
                other.set(false)
                ShulkerAccess.check(player)
                check(ShulkerAccess.token(player) == reply.token, "other switch cannot invalidate this access")
                own.set(false)
                ShulkerAccess.check(player)
                check(ShulkerAccess.token(player) == 0L &&
                    !ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(reply.token)) &&
                    player.enderChestInventory.getItem(0).count == 6,
                    "own switch revokes pending and active access without clearing real storage")
            }
        } finally {
            ShulkerConfig.ENABLED.set(shulkerEnabled)
            ShulkerConfig.ENDER_ENABLED.set(enderEnabled)
        }
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun twoPlayersOwnSeparateEnderInventoriesAndCannotReplayEachOthersTokens(helper: GameTestHelper) {
        val first = player(helper)
        val second = player(helper)
        first.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 2))
        second.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 5))
        first.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 4))
        second.enderChestInventory.setItem(0, ItemStack(Items.CARROT, 7))
        val a = ShulkerPackets.openOnServer(first, ShulkerPackets.Open(9, 1))
        val b = ShulkerPackets.openOnServer(second, ShulkerPackets.Open(9, 1))
        check(a.token != b.token && a.token > 0 && b.token > 0, "distinct authorizations on identical source indices")
        check(!ShulkerPackets.readyOnServer(second, ShulkerPackets.Ready(a.token)) &&
            first.inventoryMenu.slots.size == 46 && second.inventoryMenu.slots.size == 46,
            "cross-player Ready cannot expose an ender inventory")
        check(ShulkerPackets.readyOnServer(first, ShulkerPackets.Ready(a.token)) &&
            ShulkerPackets.readyOnServer(second, ShulkerPackets.Ready(b.token)), "each player readies their own view")
        check(!ShulkerAccess.click(second, a.token, 46, 0, ClickType.PICKUP) &&
            !ShulkerAccess.click(first, b.token, 46, 0, ClickType.PICKUP) &&
            !ShulkerAccess.click(first, a.token + b.token, 46, 0, ClickType.PICKUP), "foreign and forged clicks denied")
        ShulkerAccess.close(second, a.token)
        check(ShulkerAccess.token(second) == b.token, "foreign Close cannot close another player's access")
        ShulkerAccess.click(first, a.token, 46, 0, ClickType.PICKUP)
        check(first.inventoryMenu.carried.`is`(Items.APPLE) && first.inventoryMenu.carried.count == 4 &&
            first.enderChestInventory.getItem(0).isEmpty && second.enderChestInventory.getItem(0).count == 7 &&
            second.inventoryMenu.getSlot(46).item.`is`(Items.CARROT), "only the sending player's inventory changes")
        val original = second.inventory.getItem(9)
        second.inventory.setItem(9, original.copy())
        check(ShulkerAccess.token(second) == 0L && second.enderChestInventory.getItem(0).count == 7 &&
            !ShulkerPackets.readyOnServer(second, ShulkerPackets.Ready(b.token)),
            "a same-kind same-count replacement cannot continue the old reference authorization")
        ShulkerAccess.close(first, a.token)
        check(first.inventoryMenu.carried.count == 4 && second.inventoryMenu.carried.isEmpty,
            "closing views keeps each cursor isolated")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun alternatingContainersKeepOneBankAndChestMenuUsesTheSameEnderStorage(helper: GameTestHelper) {
        val player = player(helper)
        val contents = NonNullList.withSize(27, ItemStack.EMPTY)
        contents[0] = ItemStack(Items.APPLE, 2)
        val shulker = ItemStack(Items.SHULKER_BOX).apply {
            set(DataComponents.CONTAINER, ItemContainerContents.fromItems(contents))
        }
        player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 4))
        player.inventory.setItem(10, shulker)
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 8))
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val box = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(10, 1))
        check(ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(box.token)), "first shulker handshake")
        check(!player.inventoryMenu.getSlot(47).mayPlace(ItemStack(Items.SHULKER_BOX)), "shulker retains nested-box restriction")
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 3)
        ShulkerAccess.click(player, box.token, 47, 0, ClickType.PICKUP)
        ShulkerAccess.close(player, box.token)

        val snapshots = mutableListOf<Int>()
        player.inventoryMenu.setSynchronizer(object : ContainerSynchronizer {
            override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                snapshots.add(items.size)
            }
            override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) = Unit
            override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
            override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
        })
        val ender = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(9, 2))
        player.inventoryMenu.broadcastFullState()
        check(ender.kind == CarriedKind.ENDER && snapshots.last() == 46 && player.inventoryMenu.getSlot(46).item.isEmpty &&
            !ShulkerAccess.click(player, box.token, 46, 0, ClickType.PICKUP),
            "already-expanded pending menu redacts all 27 extra slots and rejects old authorization")
        val duplicate = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(11, 3))
        check(duplicate.status == 3 && duplicate.token == ender.token && player.inventoryMenu.slots.size == 73,
            "a second ender source cannot add a module, bank or capacity")
        check(!ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(box.token)) &&
            ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(ender.token)) && snapshots.last() == 73,
            "only this ender Ready reveals its existing slot bank")
        player.inventoryMenu.carried = ItemStack(Items.SHULKER_BOX)
        ShulkerAccess.click(player, ender.token, 47, 0, ClickType.PICKUP)
        check(player.enderChestInventory.getItem(1).`is`(Items.SHULKER_BOX) && player.inventoryMenu.carried.isEmpty,
            "ender uses ordinary Slot placement and accepts shulkers")
        ShulkerAccess.click(player, ender.token, 47, 0, ClickType.QUICK_MOVE)
        check(player.enderChestInventory.getItem(1).isEmpty &&
            (0..35).count { player.inventory.getItem(it).`is`(Items.SHULKER_BOX) } == 2,
            "ender Shift transfers only into player inventory")
        ShulkerAccess.close(player, ender.token)
        check(player.enderChestInventory.getItem(0).count == 6 && (46..72).all { player.inventoryMenu.getSlot(it).item.isEmpty },
            "detaching an ender view leaves its storage intact")

        // The vanilla block entry uses this exact ChestMenu/backing combination.
        val chest = ChestMenu.threeRows(1, player.inventory, player.enderChestInventory)
        player.containerMenu = chest
        chest.clicked(0, 0, ClickType.PICKUP, player)
        chest.clicked(1, 0, ClickType.PICKUP, player)
        player.doCloseContainer()
        val reopened = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(9, 4))
        check(ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(reopened.token)) &&
            player.inventoryMenu.getSlot(46).item.isEmpty && player.inventoryMenu.getSlot(47).item.count == 6,
            "ChestMenu mutations return through the carried view of the same ender inventory")
        ShulkerAccess.click(player, reopened.token, 47, 1, ClickType.PICKUP)
        ShulkerAccess.close(player, reopened.token)
        check(player.enderChestInventory.getItem(1).count == 3 && player.inventoryMenu.carried.count == 3,
            "module close preserves real storage and a held cursor")
        player.doCloseContainer()
        check(player.inventoryMenu.carried.isEmpty &&
            (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.DIAMOND)) player.inventory.getItem(it).count else 0 } == 3,
            "GUI close returns the shared cursor once, without clearing ender storage")
        val finalBox = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(10, 5))
        check(ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(finalBox.token)) &&
            player.inventoryMenu.getSlot(46).item.count == 2 && player.inventoryMenu.getSlot(47).item.count == 3 &&
            !player.inventoryMenu.getSlot(48).mayPlace(ItemStack(Items.SHULKER_BOX)) && player.inventoryMenu.slots.size == 73,
            "alternating back to shulker restores only its committed components and restriction")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun ordinarySourcePickupShiftNumberAndSingleThrowCloseBeforeMovingWithoutLoss(helper: GameTestHelper) {
        repeat(4) { action ->
            val player = player(helper)
            val sourceIndex = if (action == 2) 0 else 9
            val sourceSlot = if (sourceIndex == 0) 36 else 9
            val source = ItemStack(Items.ENDER_CHEST, 4).apply {
                set(DataComponents.CUSTOM_NAME, Component.literal(UUID.randomUUID().toString()))
            }
            val identity = source.copy()
            player.inventory.setItem(sourceIndex, source)
            player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
            val token = ShulkerAccess.open(player, sourceIndex)
            val clicked = if (action == 2) 9 else sourceSlot
            val type = listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.SWAP, ClickType.THROW)[action]
            check(ShulkerAccess.click(player, token, clicked, 0, type), "source action processed")
            val held = player.inventoryMenu.carried
            val inventoryCount = (0..35).sumOf { index -> player.inventory.getItem(index).let {
                if (ItemStack.isSameItemSameComponents(it, identity)) it.count else 0
            } }
            val heldCount = if (ItemStack.isSameItemSameComponents(held, identity)) held.count else 0
            val droppedCount = helper.level.getEntitiesOfClass(ItemEntity::class.java,
                AABB(player.blockPosition()).inflate(5.0)).sumOf {
                if (ItemStack.isSameItemSameComponents(it.item, identity)) it.item.count else 0
            }
            check(ShulkerAccess.token(player) == 0L && inventoryCount + heldCount + droppedCount == 4 &&
                player.enderChestInventory.getItem(0).count == 5 && !ShulkerAccess.click(player, token, 46, 0, ClickType.PICKUP),
                "each source move ends authorization and conserves all portions without changing ender contents")
            when (action) {
                0 -> check(heldCount == 4 && player.inventory.getItem(9).isEmpty, "normal pickup not locked")
                1 -> check(inventoryCount == 4 && player.inventory.getItem(9).isEmpty, "normal Shift route preserved")
                2 -> check(player.inventory.getItem(9).count == 4 && player.inventory.getItem(0).isEmpty, "number key moves source")
                3 -> check(source.count == 3 && droppedCount == 1, "single throw keeps its remaining stack")
            }
        }
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun doubleCollectMayRevokeIndirectSourceButFinishesTheAuthorizedRealInventoryScan(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(0, ItemStack(Items.ENDER_CHEST, 4))
        player.enderChestInventory.setItem(0, ItemStack(Items.ENDER_CHEST, 5))
        val token = ShulkerAccess.open(player, 0)
        player.inventoryMenu.carried = ItemStack(Items.ENDER_CHEST, 1)
        check(ShulkerAccess.click(player, token, 10, 0, ClickType.PICKUP_ALL), "native collection processed")
        check(ShulkerAccess.token(player) == 0L && player.inventory.getItem(0).isEmpty &&
            player.enderChestInventory.getItem(0).isEmpty && player.inventoryMenu.carried.count == 10 &&
            (46..72).all { player.inventoryMenu.getSlot(it).item.isEmpty },
            "indirect source collection revokes immediately but the same operation completes without losing backing")
        player.inventoryMenu.clicked(12, 0, ClickType.PICKUP, player)
        check(player.inventoryMenu.carried.isEmpty && player.inventory.getItem(12).count == 10,
            "no operation or drag state leaks into the next native click")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun ordinaryDragAcrossPlayerAndEnderCellsKeepsOneCursorAndAuthorization(helper: GameTestHelper) {
        val player = player(helper)
        val source = ItemStack(Items.ENDER_CHEST, 4)
        player.inventory.setItem(9, source)
        val token = ShulkerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.APPLE, 8)
        fun drag(slot: Int, phase: Int) = ShulkerAccess.click(player, token, slot,
            AbstractContainerMenu.getQuickcraftMask(phase, 0), ClickType.QUICK_CRAFT)
        check(drag(-999, 0) && drag(12, 1) && drag(47, 1) && drag(-999, 2), "native cross-module drag processed")
        check(player.inventory.getItem(12).count == 4 && player.enderChestInventory.getItem(1).count == 4 &&
            player.inventoryMenu.carried.isEmpty && source.count == 4 && ShulkerAccess.token(player) == token,
            "a drag not involving the source distributes only the shared cursor and keeps access")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun onlyDirectMainOrHotbarSourcesAuthorizeAndLateReadyCannotReviveClosedOrReplacedSource(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(40, ItemStack(Items.ENDER_CHEST, 2))
        player.inventoryMenu.carried = ItemStack(Items.ENDER_CHEST, 4)
        player.enderChestInventory.setItem(0, ItemStack(Items.ENDER_CHEST, 3))
        val nested = NonNullList.withSize(27, ItemStack.EMPTY)
        nested[0] = ItemStack(Items.ENDER_CHEST, 7)
        player.inventory.setItem(10, ItemStack(Items.SHULKER_BOX).apply {
            set(DataComponents.CONTAINER, ItemContainerContents.fromItems(nested))
        })
        listOf(40, -1, 46, 72, 36, 9).forEachIndexed { index, source ->
            val denied = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(source, index.toLong() + 1))
            check(denied.status == 2 && denied.token == 0L && player.inventoryMenu.slots.size == 46,
                "offhand, cursor, internal-container and missing sources cannot authorize ender access")
        }
        val source = ItemStack(Items.ENDER_CHEST, 6)
        player.inventory.setItem(0, source)
        val pending = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(0, 7))
        check(pending.status == 0 && player.inventoryMenu.slots.size == 46, "direct hotbar source grants only pending access")
        ShulkerAccess.close(player, pending.token)
        check(!ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(pending.token)) &&
            player.inventoryMenu.slots.size == 46 && player.enderChestInventory.getItem(0).count == 3 &&
            player.inventoryMenu.carried.count == 4, "late Ready after Close cannot attach or alter inventories")
        val replaced = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(0, 8))
        player.inventory.setItem(0, source.copy())
        check(!ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(replaced.token)) &&
            player.inventoryMenu.slots.size == 46, "a replacement cannot revive pending access even with identical contents")
        val next = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(0, 9))
        check(ShulkerPackets.readyOnServer(player, ShulkerPackets.Ready(next.token)) &&
            player.inventoryMenu.slots.size == 73, "explicit new hotbar authorization activates one bank")
        player.setGameMode(GameType.CREATIVE)
        ShulkerAccess.check(player)
        check(ShulkerAccess.token(player) == 0L &&
            CreativeInventorySlotSelection.slotCountForInventoryTab(player.inventoryMenu, 73) == 46 &&
            player.inventoryMenu.carried.count == 4 && player.enderChestInventory.getItem(0).count == 3,
            "creative transition ends ender access and still wraps only original inventory slots")
        helper.succeed()
    }
}

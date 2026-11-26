package com.nullsora.latticeui.gametest


import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain as mainSource
import com.nullsora.latticeui.server.actions.HostInventoryActions
import com.nullsora.latticeui.server.carriedStockSnapshot
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.ContainerHelper
import net.minecraft.world.ContainerListener
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object EnderAccessGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun openTrio(player: ServerPlayer): List<CarriedContainerPackets.State> {
        for (index in 9..10) {
            val items = NonNullList.withSize(27, ItemStack.EMPTY)
            items[0] = ItemStack(if (index == 9) Items.APPLE else Items.CARROT, index - 5)
            player.inventory.setItem(index, ItemStack(if (index == 9) Items.RED_SHULKER_BOX else Items.BLUE_SHULKER_BOX).apply {
                set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
            })
        }
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
        return (9..11).map { index ->
            GameTestCarriedAccess.openOnServer(player, index, index.toLong()).also {
                check(it.status == 0 && GameTestCarriedAccess.readyOnServer(player, it.token), "each trio member authorizes")
            }
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun fixtureReleasesAuthorityAfterAssertionAndOldUuidOwnerCannotRemoveReconnect(helper: GameTestHelper) {
        lateinit var failed: ServerPlayer
        val assertion = GameTestAssertException("expected fixture assertion")
        try {
            GameTestPlayers(helper).use { fixture ->
                failed = fixture.create()
                failed.inventory.setItem(9, ItemStack(Items.ENDER_CHEST))
                check(CarriedContainerAccess.open(failed, mainSource(9)) > 0, "exception probe begins with live authority")
                throw assertion
            }
        } catch (error: GameTestAssertException) {
            check(error === assertion && error.suppressed.isEmpty(), "original assertion survives teardown without hidden cleanup errors")
        }
        check(helper.level.server.playerList.getPlayer(failed.uuid) == null && failed.isRemoved &&
            !failed.connection.connection.isConnected && CarriedContainerAccess.externalSlots(failed.inventoryMenu).isEmpty() &&
            CarriedContainerAccess.accesses(failed).isEmpty(), "assertion unwind removes instance, authority and transport")
        GameTestPlayers(helper).use { replacementFixture ->
            val oldFixture = GameTestPlayers(helper)
            try {
                val old = oldFixture.create()
                helper.level.server.playerList.remove(old)
                val next = replacementFixture.create(old.gameProfile)
                next.inventory.setItem(9, ItemStack(Items.ENDER_CHEST))
                val token = CarriedContainerAccess.open(next, mainSource(9))
                oldFixture.close()
                check(helper.level.server.playerList.getPlayer(next.uuid) === next &&
                    CarriedContainerAccess.accesses(next).single().token == token && next.connection.connection.isConnected && !next.hasDisconnected(),
                    "closing the old fixture cannot unregister, revoke or disconnect the same-UUID reconnect")
            } finally { oldFixture.close() }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun allDirectSourcesAuthorizeThirtySixShulkersOrThirtyFivePlusEnderWithIndependentRealContents(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val players = listOf(fixture.create(), fixture.create())
        val grants = players.mapIndexed { playerIndex, player ->
            for (source in 0..35) {
                val contents = NonNullList.withSize(27, ItemStack.EMPTY)
                contents[0] = ItemStack(Items.APPLE, source + 1)
                contents[26] = ItemStack(Items.CARROT, 2)
                player.inventory.setItem(source, if (playerIndex == 1 && source == 35) {
                    player.enderChestInventory.setItem(0, contents[0].copy())
                    player.enderChestInventory.setItem(26, contents[26].copy())
                    ItemStack(Items.ENDER_CHEST, 4)
                } else ItemStack(Items.SHULKER_BOX).apply { set(DataComponents.CONTAINER, ItemContainerContents.fromItems(contents)) })
            }
            (0..35).map { source -> GameTestCarriedAccess.openOnServer(player, source, source + 1L).also {
                check(it.status == 0 && GameTestCarriedAccess.readyOnServer(player, it.token), "every direct source authorizes without an artificial cap")
            } }
        }
        for ((index, player) in players.withIndex()) {
            val tokens = grants[index].map { it.token }
            val menu = player.inventoryMenu
            val original = menu.slots.toList()
            val sourceBefore = player.inventory.getItem(35).copy()
            check(menu.slots.size == 46 && CarriedContainerAccess.externalSlots(menu).size == 972 &&
                carriedStockSnapshot(player).banks.map { it.items[0].count } == (1..36).toList() &&
                grants[index].last().bankId == 35 && GameTestCarriedAccess.item(menu, 1017).count == 2,
                "all 36 separate inventories expose the final bank through 1017, with no native table extension")
            check(!GameTestCarriedAccess.intent(player, grants[1 - index].map { it.token }, 991, 0, ClickType.PICKUP), "foreign complete set cannot authorize last bank")
            check(GameTestCarriedAccess.intent(player, tokens.reversed(), 991, 0, ClickType.PICKUP) &&
                GameTestCarriedAccess.intent(player, tokens, 992, 0, ClickType.PICKUP) && menu.carried.isEmpty &&
                GameTestCarriedAccess.item(menu, 991).isEmpty && GameTestCarriedAccess.item(menu, 992).count == 36 &&
                (0..34).all { GameTestCarriedAccess.item(menu, 46 + it * 27).count == it + 1 } &&
                original.indices.all { menu.getSlot(it) === original[it] }, "last-bank transfer conserves all stocks and native Slot identities")
            if (index == 1) check(player.enderChestInventory.getItem(1).count == 36 && ItemStack.matches(player.inventory.getItem(35), sourceBefore),
                "final ender bank writes only real player storage, never its source components")
            else check(player.inventory.getItem(35).get(DataComponents.CONTAINER)!!.getStackInSlot(1).count == 36, "last shulker commits its own component")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun readySiblingRemainsVisibleWhilePendingEmptyAndRevokedBanksCannotStoreOrLeak(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val menu = player.inventoryMenu
        val opened = openTrio(player)
        GameTestCarriedAccess.closeOnServer(player, opened[1].token)
        val pending = GameTestCarriedAccess.openOnServer(player, 10, 12)
        val tokens = listOf(opened[0].token, opened[2].token)
        val slots = CarriedContainerAccess.externalSlots(menu)
        check(pending.bankId == 1 && slots.size == 54 && GameTestCarriedAccess.stockItem(player, 73).isEmpty &&
            CarriedContainerAccess.interactionSlot(menu, 73) == null, "pending reuse has no public Slot or stock beside ready siblings")
        menu.carried = ItemStack(Items.CARROT, 3)
        check(!GameTestCarriedAccess.intent(player, tokens, 73, 0, ClickType.PICKUP) &&
            !GameTestCarriedAccess.intent(player, tokens + pending.token, 73, 0, ClickType.PICKUP) &&
            !GameTestCarriedAccess.readyOnServer(player, pending.token + 1) && menu.carried.count == 3,
            "neither complete ready set nor a pending/forged token can expose or store into pending backing")
        val replacement = player.inventory.getItem(10).copy()
        player.inventory.setItem(10, replacement)
        check(!GameTestCarriedAccess.readyOnServer(player, pending.token) && CarriedContainerAccess.externalSlots(menu) == slots &&
            CarriedContainerAccess.accesses(player).map { it.token } == tokens && GameTestCarriedAccess.item(menu, 46).count == 4 &&
            replacement.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 && menu.carried.count == 3,
            "replacing pending source withdraws only that reservation; no stale writes, cursor loss or sibling Slot recreation")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun exactReadyTokenSetsAndDuplicateSourcesKeepTwoRealPlayersIndependent(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val first = fixture.create(); val second = fixture.create()
        first.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        second.enderChestInventory.setItem(0, ItemStack(Items.EMERALD, 8))
        val a = openTrio(first).map { it.token }; val b = openTrio(second).map { it.token }
        first.inventory.setItem(12, ItemStack(Items.ENDER_CHEST, 2))
        check(GameTestCarriedAccess.openOnServer(first, 9, 12).status == 3 &&
            GameTestCarriedAccess.openOnServer(first, 12, 13).status == 3, "duplicate source and singleton ender never add capacity")
        for (tokens in listOf(emptyList(), a.dropLast(1), listOf(a[0], a[0], a[2]), a + Long.MAX_VALUE, b)) {
            check(!GameTestCarriedAccess.intent(first, tokens, 100, 0, ClickType.PICKUP), "partial, repeated, extra and foreign sets cannot mutate real stock")
        }
        GameTestCarriedAccess.closeOnServer(second, a.first())
        check(CarriedContainerAccess.accesses(second).map { it.token } == b && second.inventoryMenu.carried.isEmpty &&
            GameTestCarriedAccess.intent(first, a.reversed(), 100, 1, ClickType.PICKUP) && first.inventoryMenu.carried.count == 3 &&
            first.enderChestInventory.getItem(0).count == 3 && second.enderChestInventory.getItem(0).count == 8,
            "set order is irrelevant; foreign Close and rejected requests never affect the other real player's inventory or cursor")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun swappingTwoActiveSourcesRevokesBothBeforeMovementAndLeavesThirdAccessIntact(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val opened = openTrio(player)
        val sourceA = player.inventory.removeItemNoUpdate(9)
        val sourceB = player.inventory.getItem(10)
        player.inventory.setItem(0, sourceA)
        val hotbarA = GameTestCarriedAccess.openOnServer(player, 0, 12)
        check(GameTestCarriedAccess.readyOnServer(player, hotbarA.token), "A explicitly reopened in hotbar")
        val tokens = listOf(hotbarA.token, opened[1].token, opened[2].token)
        val menu = player.inventoryMenu
        val slots = menu.slots.toList()
        menu.carried = ItemStack(Items.APPLE, 2)
        check(GameTestCarriedAccess.intent(player, tokens, 10, 0, ClickType.SWAP) &&
            player.inventory.getItem(10) === sourceA && player.inventory.getItem(0) === sourceB &&
            sourceA.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 && sourceB.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
            CarriedContainerAccess.accesses(player).map { it.token } == listOf(opened[2].token) &&
            CarriedContainerAccess.interactionSlot(menu, 46) == null && CarriedContainerAccess.interactionSlot(menu, 73) == null &&
            GameTestCarriedAccess.item(menu, 100).count == 6 && menu.carried.count == 2 && slots.indices.all { menu.getSlot(it) === slots[it] },
            "one real number exchange revokes both sources, never cross-writes contents or touches ender, native Slots or cursor")
        check(!GameTestCarriedAccess.intent(player, tokens, 100, 0, ClickType.PICKUP) &&
            !GameTestCarriedAccess.readyOnServer(player, hotbarA.token) && !GameTestCarriedAccess.readyOnServer(player, opened[1].token), "both old grants stay revoked")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun hotbarShulkerSourceSwapIntoSiblingEnderBankKeepsSiblingsAndAuthorityReceipt(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (occupied in listOf(false, true)) {
            val player = fixture.create()
            if (occupied) player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
            val opened = openTrio(player)
            val source = player.inventory.removeItemNoUpdate(9)
            player.inventory.setItem(0, source)
            val hotbar = GameTestCarriedAccess.openOnServer(player, 0, 12)
            check(GameTestCarriedAccess.readyOnServer(player, hotbar.token), "hotbar source Ready")
            val menu = player.inventoryMenu
            menu.carried = ItemStack(Items.EMERALD, 2)
            check(GameTestCarriedAccess.intent(player, listOf(hotbar.token, opened[1].token, opened[2].token), 47, 0, ClickType.PICKUP), "commit source edits before movement")
            val committed = source.copy()
            val siblingSlots = CarriedContainerAccess.externalSlots(menu).filter { it.index >= 73 }
            menu.carried = ItemStack(Items.APPLE, 2)
            val fifo = GameTestCarriedAccess.Fifo(player)
            fifo.submit(100, 0, ClickType.SWAP)
            check(fifo.receipts.single().status == 0 && fifo.stock.banks.size == 3, "real handler finishes while FIFO waits for its associated receipt, not prediction")
            val receipt = fifo.acknowledge()
            check(player.enderChestInventory.getItem(0) === source && ItemStack.matches(source, committed) &&
                (if (occupied) player.inventory.getItem(0).`is`(Items.DIAMOND) && player.inventory.getItem(0).count == 6 else player.inventory.getItem(0).isEmpty) &&
                receipt.stock.banks.map { it.token } == opened.drop(1).map { it.token } &&
                ItemStack.matches(receipt.stock.playerInventory[0], player.inventory.getItem(0)) && receipt.stock.cursor.count == 2 &&
                menu.carried.count == 2 && siblingSlots.all { CarriedContainerAccess.interactionSlot(menu, it.index) === it } && !fifo.session.busy,
                "source swap conserves committed source, exchanged stock, both sibling Slots and sole cursor; receipt releases FIFO")
            check(!GameTestCarriedAccess.intent(player, listOf(hotbar.token, opened[1].token, opened[2].token), 100, 0, ClickType.PICKUP), "old complete set cannot write siblings")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun tokenedHotbarEnderSourceSwapCompletesThenSynchronizesEmptyAndOccupiedAccessedCells(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (occupied in listOf(false, true)) {
            val player = fixture.create()
            val embedded = NonNullList.withSize(27, ItemStack.EMPTY)
            embedded[0] = ItemStack(Items.DIAMOND, 3)
            val source = ItemStack(Items.ENDER_CHEST, 4).apply { set(DataComponents.CONTAINER, ItemContainerContents.fromItems(embedded)) }
            val before = source.copy()
            player.inventory.setItem(0, source)
            if (occupied) player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
            player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
            val opened = GameTestCarriedAccess.openOnServer(player, 0, 1)
            check(GameTestCarriedAccess.readyOnServer(player, opened.token), "real ender backing Ready; no network handshake is simulated")
            val fifo = GameTestCarriedAccess.Fifo(player)
            fifo.submit(46, 0, ClickType.SWAP)
            check(fifo.receipts.single().status == 0 && fifo.stock.banks.single().token == opened.token, "FIFO retains pre-receipt stock while handler finishes source swap")
            val receipt = fifo.acknowledge()
            check(player.enderChestInventory.getItem(0) === source && ItemStack.matches(source, before) &&
                (if (occupied) player.inventory.getItem(0).`is`(Items.APPLE) && player.inventory.getItem(0).count == 5 else player.inventory.getItem(0).isEmpty) &&
                CarriedContainerAccess.accesses(player).isEmpty() && receipt.stock.banks.isEmpty() &&
                CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty() &&
                ItemStack.matches(receipt.stock.playerInventory[0], player.inventory.getItem(0)) &&
                receipt.stock.cursor.`is`(Items.CARROT) && receipt.stock.cursor.count == 2 && player.inventoryMenu.carried.count == 2 && !fifo.session.busy,
                "authorized finishing swap retains real backing, never writes source components, and clears revoked bank without losing cursor/stock or blocking FIFO")
            check(!GameTestCarriedAccess.readyOnServer(player, opened.token) &&
                !GameTestCarriedAccess.intent(player, listOf(opened.token), 46, 0, ClickType.SWAP), "old grant cannot revive finishing bank")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun readyOpensRealEnderInventoryBidirectionallyWithoutSourceWriteback(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val embedded = NonNullList.withSize(27, ItemStack.EMPTY)
        embedded[0] = ItemStack(Items.DIAMOND, 3)
        val source = ItemStack(Items.ENDER_CHEST, 4).apply { set(DataComponents.CONTAINER, ItemContainerContents.fromItems(embedded)) }
        val before = source.copy()
        player.inventory.setItem(9, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        val reply = GameTestCarriedAccess.openOnServer(player, 9, 1)
        check(GameTestCarriedAccess.readyOnServer(player, reply.token) && GameTestCarriedAccess.item(player.inventoryMenu, 46).count == 5,
            "27 bank Slots expose real player ender inventory, not embedded source contents")
        check(GameTestCarriedAccess.intent(player, listOf(reply.token), 46, 1, ClickType.PICKUP) &&
            GameTestCarriedAccess.intent(player, listOf(reply.token), 47, 0, ClickType.PICKUP) &&
            player.enderChestInventory.getItem(0).count == 2 && player.enderChestInventory.getItem(1).count == 3 && player.inventoryMenu.carried.isEmpty,
            "bidirectional transfer immediately reaches the real inventory through one cursor")
        player.enderChestInventory.setItem(2, ItemStack(Items.CARROT, 7))
        check(GameTestCarriedAccess.item(player.inventoryMenu, 48).count == 7, "external ender changes are immediately visible")
        GameTestCarriedAccess.closeOnServer(player, reply.token)
        player.closeContainer()
        val chest = ChestMenu.threeRows(1, player.inventory, player.enderChestInventory)
        player.containerMenu = chest
        chest.clicked(2, 0, ClickType.PICKUP, player); chest.clicked(3, 0, ClickType.PICKUP, player)
        player.doCloseContainer()
        val reopened = GameTestCarriedAccess.openOnServer(player, 9, 2)
        check(GameTestCarriedAccess.readyOnServer(player, reopened.token) && GameTestCarriedAccess.item(player.inventoryMenu, 48).isEmpty &&
            GameTestCarriedAccess.item(player.inventoryMenu, 49).count == 7 && ItemStack.matches(source, before),
            "vanilla ender ChestMenu and carried bank share the same storage; close/reopen never writes it into the source")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceCountChangeRevokesBeforeMutationEvenIfCountIsRestored(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val source = ItemStack(Items.ENDER_CHEST, 4)
        player.inventory.setItem(9, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        val nativeStock = SimpleContainer(1)
        val nativeSlot = Slot(nativeStock, 0, 13, 19)
        val menu = object : AbstractContainerMenu(null, 7) {
            init { addSlot(nativeSlot) }
            override fun stillValid(player: Player) = true
            override fun quickMoveStack(player: Player, index: Int) = ItemStack.EMPTY
        }
        player.containerMenu = menu
        menu.carried = ItemStack(Items.CARROT, 2)
        val grant = GameTestCarriedAccess.openOnServer(player, 9, 1)
        check(GameTestCarriedAccess.readyOnServer(player, grant.token), "native callback probe owns real ender bank")
        val stock = carriedStockSnapshot(player)
        val frozen = CarriedInteractionPackets.Intent(7, grant.epoch, stock.revision, 1, listOf(grant.token), 1, 0, ClickType.PICKUP, menu.stateId)
        var callbacks = 0
        val listener = ContainerListener {
            if (++callbacks == 1) {
                source.shrink(1)
                check(source.count == 3 && CarriedContainerAccess.interactionSlot(menu, 1) == null,
                    "actual count mutation withdraws public Slot before the Container consumer calls validation/check/snapshot")
                source.grow(1)
                val rejected = GameTestCarriedAccess.inventoryIntent(player, frozen)
                check(rejected.status == 4 && rejected.sequence == frozen.sequence && rejected.stock.banks.isEmpty() &&
                    rejected.stock.cursor.count == 2 && rejected.stock.playerInventory[9].count == 4 && player.enderChestInventory.getItem(0).count == 5,
                    "same native callback rejects frozen old grant despite restored count and preserves associated player/ender/cursor stock")
            }
            check(CarriedContainerAccess.interactionSlot(menu, 1) == null, "no subsequent native callback sees old authorization")
        }
        nativeStock.addListener(listener)
        try { nativeSlot.set(ItemStack(Items.STONE, 3)) } finally { nativeStock.removeListener(listener) }
        check(callbacks > 0 && nativeStock.getItem(0).count == 3 && source.count == 4 && menu.carried.count == 2,
            "real Slot write invokes real Container listeners and conserves all independent stocks")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun indirectShiftMergeRevokesBeforeCountChangeAndFinishesAgainstRealBacking(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        for (i in 0..35) player.inventory.setItem(i, ItemStack(Items.STONE, 64))
        val source = ItemStack(Items.ENDER_CHEST, 60)
        player.inventory.setItem(0, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.ENDER_CHEST, 5))
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        val token = CarriedContainerAccess.open(player, mainSource(0))
        val finishingSlot = requireNotNull(CarriedContainerAccess.interactionSlot(player.inventoryMenu, 46))
        var callbacks = 0
        val listener = ContainerListener {
            callbacks++
            check(source.count == 64 && CarriedContainerAccess.interactionSlot(player.inventoryMenu, 46) == null &&
                CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty() && finishingSlot.item.count == 1 && player.inventoryMenu.carried.count == 2,
                "real backing callback cannot resolve revoked public Slot while the authorized Shift owns its finishing remainder")
        }
        player.enderChestInventory.addListener(listener)
        try { check(GameTestCarriedAccess.intent(player, listOf(token), 46, 0, ClickType.QUICK_MOVE), "native Shift processed") }
        finally { player.enderChestInventory.removeListener(listener) }
        check(callbacks > 0 && CarriedContainerAccess.accesses(player).isEmpty() && source.count == 64 &&
            player.enderChestInventory.getItem(0).count == 1 && player.inventoryMenu.carried.count == 2 &&
            !GameTestCarriedAccess.intent(player, listOf(token), 46, 0, ClickType.PICKUP),
            "indirect merge revokes but authorized transfer conserves real remainder/cursor; next request cannot reuse finishing grant")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun vanillaInventoryPickupAndPartialClearRevokeWithoutLosingRemainingStack(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val source = ItemStack(Items.ENDER_CHEST, 4)
        player.inventory.setItem(0, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        val opened = CarriedContainerAccess.open(player, mainSource(0))
        source.setCount(4)
        check(CarriedContainerAccess.accesses(player).single().token == opened, "setting the same count is not a mutation")
        check(player.inventory.add(ItemStack(Items.ENDER_CHEST, 2)) && source.count == 6, "vanilla Inventory.addResource merges into original source")
        source.shrink(2)
        check(CarriedContainerAccess.accesses(player).isEmpty() && player.inventory.getItem(0) === source, "automatic merge revokes before a restoring count change")
        CarriedContainerAccess.open(player, mainSource(0))
        check(ContainerHelper.clearOrCountMatchingItems(player.inventory, { it.`is`(Items.ENDER_CHEST) }, 1, false) == 1 && source.count == 3, "native partial clear shrinks in place")
        source.grow(1)
        check(CarriedContainerAccess.accesses(player).isEmpty() && player.enderChestInventory.getItem(0).count == 5, "partial clear revokes immediately")
        CarriedContainerAccess.open(player, mainSource(0))
        val split = source.split(1)
        check(split.count == 1 && source.count == 3 && CarriedContainerAccess.accesses(player).isEmpty(), "direct split conserves both portions and ends access")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun enrollingEnderSourceCancelsNativeDragAndPreservesEntireCursor(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val source = ItemStack(Items.ENDER_CHEST, 4)
        player.inventory.setItem(9, source); player.inventory.setItem(10, ItemStack(Items.APPLE, 3))
        val token = CarriedContainerAccess.open(player, mainSource(9))
        player.inventoryMenu.carried = ItemStack(Items.ENDER_CHEST, 8)
        check(GameTestCarriedAccess.intent(player, listOf(token), -999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT) &&
            GameTestCarriedAccess.intent(player, listOf(token), 47, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT), "drag enrolls real ender cell")
        val cancellation = GameTestCarriedAccess.receipt(player, listOf(token), 9, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
        check(cancellation.status == 4 && cancellation.stock.banks.isEmpty() && cancellation.stock.cursor.count == 8 &&
            source.count == 4 && player.enderChestInventory.isEmpty, "source enrollment revokes and cancels every uncommitted distribution, preserving entire cursor")
        check(GameTestCarriedAccess.intent(player, emptyList(), 10, 0, ClickType.PICKUP) &&
            player.inventoryMenu.carried.`is`(Items.APPLE) && player.inventoryMenu.carried.count == 3 && player.inventory.getItem(10).count == 8,
            "first later managed native click works without leaked drag state or swallowed cursor")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun independentKindSwitchesRevokePendingAndReadyWithoutChangingStorage(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val shulker = CarriedContainerConfig.SHULKER_ACCESS_ENABLED
        val ender = CarriedContainerConfig.ENDER_ACCESS_ENABLED
        val original = listOf(shulker.get(), ender.get())
        try {
            for (kind in CarriedKind.entries) for (ready in listOf(false, true)) {
                shulker.set(true); ender.set(true)
                val player = fixture.create()
                player.inventory.setItem(9, ItemStack(if (kind == CarriedKind.ENDER) Items.ENDER_CHEST else Items.SHULKER_BOX))
                player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 6))
                val grant = GameTestCarriedAccess.openOnServer(player, 9, 1)
                if (ready) check(GameTestCarriedAccess.readyOnServer(player, grant.token), "source Ready")
                val own = if (kind == CarriedKind.ENDER) ender else shulker
                val other = if (kind == CarriedKind.ENDER) shulker else ender
                other.set(false); CarriedContainerAccess.check(player)
                check(CarriedContainerAccess.accesses(player).single().token == grant.token, "other kind switch cannot revoke this source")
                own.set(false); CarriedContainerAccess.check(player)
                check(CarriedContainerAccess.accesses(player).isEmpty() && !GameTestCarriedAccess.readyOnServer(player, grant.token) &&
                    GameTestCarriedAccess.openOnServer(player, 9, 2).status == 1 && player.enderChestInventory.getItem(0).count == 6,
                    "own kind switch revokes pending/ready, denies new access and never clears real storage")
            }
        } finally { shulker.set(original[0]); ender.set(original[1]) }
    }
}

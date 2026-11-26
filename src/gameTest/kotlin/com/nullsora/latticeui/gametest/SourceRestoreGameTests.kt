package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.gametest.GameTestCarriedAccess.box
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain as mainSource
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.nbt.ListTag
import net.minecraft.network.DisconnectionDetails
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.GameRules
import net.minecraft.world.phys.AABB
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate

/** Current SavedRestore/BatchReady handlers and real native source/cursor operations;
 * direct handler calls are not evidence of a running client or network handshake. */
@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object SourceRestoreGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun open(player: ServerPlayer, source: Int, requestId: Long) =
        GameTestCarriedAccess.openOnServer(player, source, requestId).also {
            check(it.status == 0 && GameTestCarriedAccess.readyOnServer(player, it.token), "source becomes Ready")
        }

    private fun swapHands(player: ServerPlayer) {
        player.connection.handlePlayerAction(ServerboundPlayerActionPacket(
            ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN))
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun onlineSourceRoundTripsDiscardSavedIntentBeforeTickWithoutTouchingEnderSibling(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..7) {
            val player = fixture.create()
            val sourceIndex = if (path == 3) 0 else 9
            val source = box(5)
            player.inventory.selected = 0
            player.inventory.setItem(sourceIndex, source)
            player.inventory.setItem(10, ItemStack(Items.ENDER_CHEST, 3))
            player.inventory.setItem(40, ItemStack(Items.CARROT, 2))
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
            val old = listOf(open(player, sourceIndex, 1), open(player, 10, 2))
            player.doCloseContainer()
            when (path) {
                0 -> {
                    player.inventory.setItem(11, player.inventory.removeItemNoUpdate(sourceIndex))
                    player.inventory.setItem(sourceIndex, player.inventory.removeItemNoUpdate(11))
                }
                1 -> { player.inventory.setItem(sourceIndex, source.copy()); player.inventory.setItem(sourceIndex, source) }
                2 -> { source.grow(1); source.shrink(1) }
                3 -> repeat(2) { swapHands(player) }
                4 -> {
                    player.inventory.pickSlot(sourceIndex)
                    player.inventory.setItem(sourceIndex, player.inventory.removeItemNoUpdate(player.inventory.selected))
                }
                5 -> { player.inventory.clearContent(); player.inventory.setItem(sourceIndex, source) }
                6 -> { player.inventory.load(ListTag()); player.inventory.setItem(sourceIndex, source) }
                else -> {
                    val chest = SimpleContainer(27)
                    val menu = ChestMenu.threeRows(2, player.inventory, chest)
                    player.containerMenu = menu
                    menu.clicked(27, 0, ClickType.QUICK_MOVE, player)
                    check(chest.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5, "native chest Shift moves the intact source")
                    menu.clicked(0, 0, ClickType.QUICK_MOVE, player)
                    val returned = (0..35).first { player.inventory.getItem(it).`is`(Items.SHULKER_BOX) }
                    player.inventory.setItem(sourceIndex, player.inventory.removeItemNoUpdate(returned))
                    player.doCloseContainer()
                }
            }
            val reply = GameTestCarriedAccess.savedRestoreOnServer(player, 3)
            val expected = if (path in 5..6) emptyList() else listOf(10)
            check(reply.results.map { it.source } == expected.map(::mainSource) && reply.results.all { it.status == 0 },
                "online move/copy/count/pick/clear/load/native Shift cannot regain SavedRestore eligibility from a round trip, path=$path")
            if (expected.isNotEmpty()) check(GameTestCarriedAccess.batchReadyOnServer(player, 3, reply.results.map { it.token }), "untouched ender sibling restores")
            old.forEach { GameTestCarriedAccess.closeOnServer(player, it.token, true) }
            check((path == 7 || player.inventory.getItem(sourceIndex) === source) &&
                player.inventory.getItem(sourceIndex).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                player.enderChestInventory.getItem(0).count == 6 && player.inventoryMenu.carried.isEmpty &&
                GameTestCarriedAccess.savedRestoreOnServer(player, 4).results.isEmpty(),
                "one-use catalog and late Close conserve source contents, real ender stock and the sole cursor")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun inWorldFSwapRevokesActiveAndPendingMainHandSourcesWithoutTouchingSiblingOrCursor(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (ender in listOf(false, true)) for (ready in listOf(false, true)) {
            var observeOffhand: (() -> Unit)? = null
            val player = fixture.create(onEquip = { _, slot -> if (slot == EquipmentSlot.OFFHAND) observeOffhand?.invoke() })
            player.inventory.selected = 0
            val source = if (ender) ItemStack(Items.ENDER_CHEST, 3) else box(5)
            val siblingSource = box(7)
            val offhand = ItemStack(Items.CARROT, 2)
            player.inventory.setItem(0, source)
            player.inventory.setItem(9, siblingSource)
            player.inventory.setItem(40, offhand)
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
            val selected = GameTestCarriedAccess.openOnServer(player, 0, 1)
            check(selected.status == 0 && selected.token > 0, "selected source starts pending")
            if (ready) check(GameTestCarriedAccess.readyOnServer(player, selected.token), "selected source becomes active")
            val sibling = open(player, 9, 2)
            val tokens = if (ready) listOf(selected.token, sibling.token) else listOf(sibling.token)
            check(sibling.bankId == 1 && GameTestCarriedAccess.intent(player, tokens, 73, 1, ClickType.PICKUP) &&
                player.inventoryMenu.carried.`is`(Items.APPLE) && player.inventoryMenu.carried.count == 4 &&
                siblingSource.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 3,
                "real sibling pickup commits three apples and retains four in the sole menu cursor")
            val slots = player.inventoryMenu.slots.toList()
            var offhandWriteSeen = false
            observeOffhand = {
                offhandWriteSeen = true
                check(player.mainHandItem === source && player.offhandItem === source,
                    "the native equip hook observes the destination write while the origin still holds the source")
                check(!CarriedContainerAccess.hasPendingToken(player, selected.token) &&
                    CarriedContainerAccess.externalSlots(player.inventoryMenu).all { it.index >= 73 },
                    "both active and pending authority must be withdrawn before the first F write")
            }
            swapHands(player)
            observeOffhand = null
            check(offhandWriteSeen && player.mainHandItem === offhand && player.offhandItem === source,
                "first production F packet moves the exact selected source")
            swapHands(player)
            check(player.mainHandItem === source && player.offhandItem === offhand &&
                CarriedContainerAccess.accesses(player).map { it.token } == listOf(sibling.token) &&
                !GameTestCarriedAccess.readyOnServer(player, selected.token) &&
                !GameTestCarriedAccess.intent(player, listOf(selected.token, sibling.token), 46, 0, ClickType.PICKUP),
                "F invalidates active and pending authority before a same-reference round trip, ender=$ender ready=$ready")
            check(player.inventoryMenu.carried.`is`(Items.APPLE) && player.inventoryMenu.carried.count == 4 &&
                GameTestCarriedAccess.item(player.inventoryMenu, 73).count == 3 && siblingSource.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 3 &&
                offhand.`is`(Items.CARROT) && offhand.count == 2 && player.enderChestInventory.getItem(0).`is`(Items.DIAMOND) &&
                player.enderChestInventory.getItem(0).count == 6 && source.count == if (ender) 3 else 1,
                "native hand swaps and stale requests leave literal cursor, sibling, hands and ender values unchanged")
            if (!ender) check(source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5, "revoked main-hand shulker retains all five original apples")
            GameTestCarriedAccess.closeOnServer(player, selected.token, true)
            check(GameTestCarriedAccess.savedRestoreOnServer(player, 3).results.isEmpty() &&
                GameTestCarriedAccess.intent(player, listOf(sibling.token), 73, 1, ClickType.PICKUP) &&
                player.inventoryMenu.carried.count == 3 && siblingSource.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 &&
                slots.indices.all { player.inventoryMenu.getSlot(it) === slots[it] },
                "late restoring Close cannot revive revoked authority; untouched sibling still accepts one real apple without changing Slot identities")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun savedBatchEmptyOrForeignReadyConsumesOnlyItsPhaseAndPartialReadySyncsCurrentStockOnce(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..2) {
            val player = fixture.create()
            player.inventory.setItem(9, box(5)); player.inventory.setItem(10, box(7))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3)); player.inventory.setItem(12, box(9))
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
            val old = (9..11).map { open(player, it, it.toLong()) }
            check(GameTestCarriedAccess.intent(player, old.map { it.token }, 46, 1, ClickType.PICKUP), "split source five into two plus sole cursor three")
            player.doCloseContainer()
            val manual = GameTestCarriedAccess.openOnServer(player, 12, 12)
            val fulls = mutableListOf<Int>()
            val deltas = mutableListOf<Int>()
            player.inventoryMenu.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) { fulls += items.size }
                override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { deltas += slot }
                override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
                override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
            })
            fulls.clear()
            val saved = GameTestCarriedAccess.savedRestoreOnServer(player, 13)
            val tokens = saved.results.map { it.token }
            check(saved.results.map { it.source } == listOf(mainSource(9), mainSource(10), mainSource(11)) && tokens.all { it > 0 && it !in old.map { previous -> previous.token } } &&
                fulls.isEmpty() && carriedStockSnapshot(player).banks.isEmpty() && CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty(),
                "current SavedRestore issues ordered fresh reservations beside manual pending, never Slots or stock")
            check(!GameTestCarriedAccess.readyOnServer(player, tokens.first()) &&
                !GameTestCarriedAccess.batchReadyOnServer(player, 12, listOf(manual.token)) && fulls.isEmpty(), "single or wrong-phase Ready cannot bypass batch")
            player.inventoryMenu.broadcastFullState()
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 8))
            player.inventoryMenu.broadcastChanges()
            check(fulls == listOf(46) && deltas.all { it < 46 } && carriedStockSnapshot(player).banks.isEmpty(), "native full/deltas cannot expose pending bank addresses")
            val foreign = fixture.create()
            foreign.inventory.setItem(9, box(11))
            val foreignGrant = GameTestCarriedAccess.openOnServer(foreign, 9, 1)
            val selected = when (path) { 0 -> emptyList(); 1 -> listOf(tokens.first(), foreignGrant.token); else -> listOf(tokens[0], tokens[2]) }
            fulls.clear()
            check(GameTestCarriedAccess.batchReadyOnServer(player, 13, selected) == (path == 2) && fulls == listOf(46) &&
                !GameTestCarriedAccess.batchReadyOnServer(player, 13, tokens) && fulls.size == 1,
                "empty/foreign selection cancels the phase; partial acceptance commits once and cannot extend or replay")
            val stock = carriedStockSnapshot(player)
            check(stock.banks.map { it.token } == (if (path == 2) selected else emptyList()) &&
                (path != 2 || stock.banks.map { it.items[0].count } == listOf(2, 8)) &&
                CarriedContainerAccess.accesses(player).any { it.token == manual.token && !it.ready } &&
                GameTestCarriedAccess.readyOnServer(foreign, foreignGrant.token), "only accepted current literal stock becomes visible; manual/foreign phases remain independent")
            old.forEach { GameTestCarriedAccess.closeOnServer(player, it.token, true) }
            check(GameTestCarriedAccess.readyOnServer(player, manual.token) &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
                player.inventory.getItem(12).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 9 &&
                player.inventory.getItem(11).count == 3 && player.enderChestInventory.getItem(0).count == 8 && player.inventoryMenu.carried.isEmpty &&
                (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0 } == 3,
                "late old Close and explicit manual Ready conserve source two/seven/nine, returned cursor three and actual ender eight")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun groupCollapseClosesEveryBankAndTheNextHostRestoresOnlyFreshQualifiedSources(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (shared in listOf(false, true)) for (fits in listOf(false, true)) {
            val player = fixture.create()
            val original = if (shared) ChestMenu.threeRows(7, player.inventory) else player.inventoryMenu
            player.containerMenu = original
            (9..12).forEach { player.inventory.setItem(it, box(it - 4)) }
            val old = (9..12).associateWith { open(player, it, it.toLong()) }
            val cursorSource = CarriedContainerAccess.nativeSlotCount(original)
            check(GameTestCarriedAccess.intent(player, old.values.map { it.token }, cursorSource, 1, ClickType.PICKUP, original.containerId),
                "take three of five actual items into this native menu's sole cursor")
            GameTestCarriedAccess.closeOnServer(player, old.getValue(10).token) // Explicitly closed page.
            // Collapse closes the remaining pages in tab order, not the order in which they opened.
            listOf(12, 11, 9).forEach { GameTestCarriedAccess.closeOnServer(player, old.getValue(it).token, true) }
            check(CarriedContainerAccess.externalSlots(original).isEmpty() && CarriedContainerAccess.accesses(player).isEmpty() &&
                carriedStockSnapshot(player).banks.isEmpty() && original.carried.count == 3,
                "retaining the group's preferences ends all its access without touching the cursor")
            val moved = player.inventory.removeItemNoUpdate(11)
            player.inventory.setItem(11, moved)
            if (shared) player.closeContainer() else player.doCloseContainer()
            val next = if (shared) ChestMenu.threeRows(8, player.inventory) else player.inventoryMenu
            player.containerMenu = next
            val fulls = mutableListOf<Int>()
            next.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) { fulls += items.size }
                override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) = Unit
                override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
                override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
            })
            fulls.clear()
            val saved = GameTestCarriedAccess.savedRestoreOnServer(player, 20)
            check(saved.results.map { it.source } == listOf(mainSource(9), mainSource(12)) && saved.epoch != old.getValue(9).epoch &&
                saved.results.all { grant -> grant.status == 0 && old.values.none { it.token == grant.token } } &&
                CarriedContainerAccess.externalSlots(next).isEmpty(),
                "next host rechecks each original source and preserves opening order, never reopening the closed or moved page")
            GameTestCarriedAccess.closeOnServer(player,
                CarriedContainerPackets.Close(old.getValue(9).token, false, original.containerId, old.getValue(9).epoch))
            val tokens = if (fits) saved.results.map { it.token } else emptyList()
            check(fulls.isEmpty() && GameTestCarriedAccess.batchReadyOnServer(player, 20, tokens) == fits &&
                !GameTestCarriedAccess.batchReadyOnServer(player, 20, saved.results.map { it.token }) &&
                fulls == listOf(CarriedContainerAccess.nativeSlotCount(next)),
                "one confirmation settles both reservations with one native full sync, including a declined batch")
            val stock = carriedStockSnapshot(player)
            check(stock.banks.map { it.token } == tokens && (!fits || stock.banks.map { it.items[0].count } == listOf(2, 8)) &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6 &&
                moved.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 && original.carried.isEmpty &&
                (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0 } == 3,
                "only fresh accepted banks expose current stock; collapse and native exit conserve contents and cursor")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun repeatedNativeCloseReturnsTheSoleCursorOnceAcrossFreshRestorations(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.moveTo(helper.absolutePos(BlockPos(2, 1, 2)).center, 0f, 0f)
        val source = box(5)
        player.inventory.setItem(9, source)
        val menu = player.inventoryMenu
        var token = open(player, 9, 1).token
        for ((index, expected) in listOf(4 to 1, 3 to 2, 2 to 3).withIndex()) {
            check(GameTestCarriedAccess.intent(player, listOf(token), 46, 0, ClickType.PICKUP), "pick up the source's real remaining apples")
            repeat(expected.first) {
                check(GameTestCarriedAccess.intent(player, listOf(token), 46, 1, ClickType.PICKUP), "native right click puts back one real apple")
            }
            check(menu.carried.`is`(Items.APPLE) && menu.carried.count == 1 &&
                source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == expected.first, "one apple remains in the sole native cursor")
            repeat(2) { GameTestCarriedAccess.closeOnServer(player, token, true) }
            check(menu.carried.count == 1, "restoring Close and its duplicate do not pre-return or clear the cursor")
            repeat(3) { player.doCloseContainer() }
            check(menu.carried.isEmpty && (0..35).sumOf {
                if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0
            } == expected.second && source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == expected.first,
                "three native removals return exactly one cursor, with literal inventory/source totals for cycle $index")
            val previous = token
            val restored = GameTestCarriedAccess.savedRestoreOnServer(player, 2L + index)
            token = restored.results.single().token
            check(token > previous && GameTestCarriedAccess.batchReadyOnServer(player, restored.requestId, listOf(token)) &&
                menu.carried.isEmpty && GameTestCarriedAccess.item(menu, 46).count == expected.first,
                "fresh restore reads committed contents without recreating the already-returned cursor")
        }
        GameTestCarriedAccess.closeOnServer(player, token)
        repeat(3) { player.doCloseContainer() }
        check(source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0 } == 3 &&
            menu.carried.isEmpty && helper.level.getEntitiesOfClass(ItemEntity::class.java, AABB(player.blockPosition()).inflate(3.0))
                .none { it.item.`is`(Items.APPLE) }, "final native closes conserve the original five apples as two in source, three in player, none dropped")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun deathAndDisconnectNativeRemovalDropTheSoleCursorOnceAndClearAllAuthority(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val keepRule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val originalKeep = keepRule.get()
        try {
            for (path in 0..2) {
                val player = fixture.create()
                player.moveTo(helper.absolutePos(BlockPos(2 + path * 8, 1, 2)).center, 0f, 0f)
                val source = box(5)
                player.inventory.setItem(9, source)
                player.inventory.setItem(10, box(7))
                player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
                val ticketed = open(player, 9, 1)
                check(GameTestCarriedAccess.intent(player, listOf(ticketed.token), 46, 1, ClickType.PICKUP) &&
                    player.inventoryMenu.carried.`is`(Items.APPLE) && player.inventoryMenu.carried.count == 3 &&
                    source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2, "native pickup split five real apples into source two and cursor three")
                GameTestCarriedAccess.closeOnServer(player, ticketed.token, true)
                val active = open(player, 10, 2)
                val pending = GameTestCarriedAccess.openOnServer(player, 11, 3)
                if (path < 2) {
                    keepRule.set(path == 0, helper.level.server)
                    player.health = 0f
                    player.die(player.damageSources().genericKill())
                    check(player.inventoryMenu.carried.count == 3, "death authority cleanup leaves cursor disposition to native removal")
                    helper.level.removePlayerImmediately(player, Entity.RemovalReason.KILLED)
                    helper.level.server.playerList.remove(player)
                } else {
                    player.connection.onDisconnect(DisconnectionDetails(Component.literal("restore test disconnect")))
                    check(player.hasDisconnected(), "actual native disconnect callback marks the player disconnected")
                }
                check(player.isRemoved && player.inventoryMenu.carried.isEmpty, "actual native player removal disposes of the cursor")
                repeat(3) { player.doCloseContainer() }
                GameTestCarriedAccess.closeOnServer(player, ticketed.token, true)
                GameTestCarriedAccess.closeOnServer(player, active.token, true)
                check(GameTestCarriedAccess.savedRestoreOnServer(player, 4).results.isEmpty() &&
                    !GameTestCarriedAccess.readyOnServer(player, pending.token) &&
                    !GameTestCarriedAccess.intent(player, listOf(active.token), 46, 0, ClickType.PICKUP) &&
                    CarriedContainerAccess.accesses(player).isEmpty(), "late SavedRestore/Ready/Click/Close cannot revive terminally cleared states")
                val drops = helper.level.getEntitiesOfClass(ItemEntity::class.java, AABB(player.blockPosition()).inflate(3.0))
                val cursorDrops = drops.filter { it.item.`is`(Items.APPLE) }
                check(cursorDrops.size == 1 && cursorDrops.single().item.count == 3 &&
                    player.inventoryMenu.carried.isEmpty && (0..35).sumOf {
                        if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0
                    } == 0, "native death/logout removal and repeated closes drop exactly one three-apple cursor, path $path")
                if (path == 1) {
                    check(player.inventory.getItem(9).isEmpty && drops.count {
                        it.item.`is`(Items.SHULKER_BOX) && it.item.get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 2
                    } == 1, "non-keepInventory death also drops exactly one source containing its two committed apples")
                } else {
                    check(player.inventory.getItem(9) === source && source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2,
                        "keepInventory death or logout retains the original source's two committed apples")
                }
            }
        } finally { keepRule.set(originalKeep, helper.level.server) }
    }
}

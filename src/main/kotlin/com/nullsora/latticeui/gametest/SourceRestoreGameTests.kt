package com.nullsora.latticeui.gametest

import com.mojang.authlib.GameProfile
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.carriedStockSnapshot
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.buffer.Unpooled
import net.minecraft.core.NonNullList
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.ListTag
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.DisconnectionDetails
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.component.SeededContainerLoot
import net.minecraft.world.level.storage.loot.BuiltInLootTables
import net.minecraft.world.level.GameType
import net.minecraft.world.level.GameRules
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.tick.PlayerTickEvent
import net.neoforged.neoforge.network.connection.ConnectionType
import java.util.UUID

/** Restore is exercised through production packet handlers and real native player/menu operations. */
@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object SourceRestoreGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun box(count: Int): ItemStack = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        items[0] = ItemStack(Items.APPLE, count)
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }

    private fun open(player: ServerPlayer, source: Int, requestId: Long): CarriedContainerPackets.State =
        GameTestCarriedAccess.openOnServer(player, source, requestId).also {
            check(it.status == 0 && it.token > 0 &&
                GameTestCarriedAccess.readyOnServer(player, it.token), "source becomes Ready")
        }

    private fun close(player: ServerPlayer, state: CarriedContainerPackets.State, restore: Boolean = true) =
        GameTestCarriedAccess.closeOnServer(player, state.token, restore)

    private fun restore(player: ServerPlayer, state: CarriedContainerPackets.State, requestId: Long) =
        GameTestCarriedAccess.restoreOnServer(player, state.token, requestId)

    private fun swapHands(player: ServerPlayer) {
        player.connection.handlePlayerAction(ServerboundPlayerActionPacket(
            ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN))
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun inWorldFSwapAwayAndBackBeforeTickCannotRestoreTheSameHotbarSource(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.selected = 0
        val source = box(5)
        val offhand = ItemStack(Items.CARROT, 2)
        player.inventory.setItem(0, source)
        player.inventory.setItem(40, offhand)
        player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 3))
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val opened = open(player, 0, 1)
        val ender = open(player, 9, 2)
        check(GameTestCarriedAccess.intent(player, listOf(opened.token, ender.token), 46, 1, ClickType.PICKUP) &&
            player.inventoryMenu.carried.count == 3 && source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2,
            "native pickup commits source two and the sole cursor three apples")
        close(player, opened)
        close(player, ender)
        player.doCloseContainer()
        swapHands(player)
        check(player.mainHandItem === offhand && player.offhandItem === source, "actual in-world F packet moves the source to offhand")
        swapHands(player)
        check(player.inventory.selected == 0 && player.inventory.getItem(0) === source && player.offhandItem === offhand &&
            source.count == 1 && source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            offhand.`is`(Items.CARROT) && offhand.count == 2 && player.inventoryMenu.carried.isEmpty &&
            (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0 } == 3 &&
            player.enderChestInventory.getItem(0).`is`(Items.DIAMOND) && player.enderChestInventory.getItem(0).count == 6 &&
            player.inventory.getItem(9).count == 3, "two F packets return the exact references before a tick without altering source, native-returned cursor or ender values")
        check(restore(player, opened, 3).token == 0L, "in-world F movement must irreversibly discard the source ticket before a same-reference return")
        val restoredEnder = restore(player, ender, 4)
        check(restoredEnder.token > ender.token && GameTestCarriedAccess.readyOnServer(player, restoredEnder.token) &&
            GameTestCarriedAccess.item(player.inventoryMenu, 46).`is`(Items.DIAMOND) && GameTestCarriedAccess.item(player.inventoryMenu, 46).count == 6,
            "main-hand invalidation preserves the untouched ender sibling's ticket and real contents")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun inWorldFSwapRevokesActiveAndPendingMainHandSourcesWithoutTouchingSiblingOrCursor(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (ender in listOf(false, true)) for (ready in listOf(false, true)) {
            val player = fixture.create()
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
            swapHands(player)
            check(player.mainHandItem === offhand && player.offhandItem === source, "first production F packet moves the exact selected source")
            swapHands(player) // Same server-thread test invocation: no tick or validation between the swaps.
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
            close(player, selected)
            check(restore(player, selected, 3).token == 0L &&
                GameTestCarriedAccess.intent(player, listOf(sibling.token), 73, 1, ClickType.PICKUP) &&
                player.inventoryMenu.carried.count == 3 && siblingSource.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 &&
                slots.indices.all { player.inventoryMenu.getSlot(it) === slots[it] },
                "late restoring Close cannot revive revoked authority; untouched sibling still accepts one real apple without changing Slot identities")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun guiCloseRestoresTwoCommittedShulkersAndRealEnderWithNewPendingTokens(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(9, box(4))
        player.inventory.setItem(10, box(7))
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val opened = (9..11).map { open(player, it, it.toLong()) }
        val menu = player.inventoryMenu
        val slots = menu.slots.toList()
        check(GameTestCarriedAccess.intent(player, opened.map { it.token }, 46, 1, ClickType.PICKUP) &&
            GameTestCarriedAccess.intent(player, opened.map { it.token }, 47, 0, ClickType.PICKUP), "commit two apples to another cell")
        menu.carried = ItemStack(Items.CARROT, 2)
        val beforeClose = carriedStockSnapshot(player)
        val bankSlots = CarriedContainerAccess.externalSlots(menu).toList()
        val nativeItems = menu.slots.map { it.item.copy() }
        check(menu.slots.size == 46 && bankSlots.size == 81 && beforeClose.banks.map { it.token } == opened.map { it.token } &&
            beforeClose.banks[0].items[0].count == 2 && beforeClose.banks[0].items[1].count == 2 &&
            beforeClose.banks[1].items[0].count == 7 && beforeClose.banks[2].items[0].count == 6,
            "three nonempty independent banks and their real Slots exist before Close")
        opened.forEachIndexed { index, state ->
            close(player, state)
            check(CarriedContainerAccess.externalSlots(menu) == bankSlots.drop((index + 1) * 27) &&
                (46 until 46 + (index + 1) * 27).all { CarriedContainerAccess.interactionSlot(menu, it) == null },
                "Close releases its actual bank Slots and preserves every untouched sibling Slot")
            val stock = carriedStockSnapshot(player)
            check(stock.banks.map { it.token } == opened.drop(index + 1).map { it.token } &&
                ItemStack.matches(stock.cursor, beforeClose.cursor) && stock.playerInventory.size == 41 &&
                (0..40).all { ItemStack.matches(stock.playerInventory[it], beforeClose.playerInventory[it]) } &&
                menu.slots.size == 46 && slots.indices.all { menu.getSlot(it) === slots[it] && ItemStack.matches(menu.getSlot(it).item, nativeItems[it]) },
                "Close removes only its independent stock without changing sources, native items or the sole two-carrot cursor")
        }
        check(CarriedContainerAccess.externalSlots(menu).isEmpty() && CarriedContainerAccess.accesses(player).isEmpty() &&
            carriedStockSnapshot(player).banks.isEmpty(), "restoring Close releases all real bank Slots and stock immediately")
        player.doCloseContainer()
        val restored = opened.mapIndexed { index, state -> restore(player, state, 12L + index) }
        check(restored.all { it.status == 0 && it.token > 0 } && restored.map { it.token }.toSet().size == 3 &&
            restored.none { it.token in opened.map { old -> old.token } } && restored.map { it.requestId } == listOf(12L, 13L, 14L),
            "normal native GUI removal preserves one-use tickets and Restore returns new pending tokens")
        check(menu.slots.size == 46 && CarriedContainerAccess.externalSlots(menu).isEmpty() &&
            (46..126).all { CarriedContainerAccess.interactionSlot(menu, it) == null },
            "pending restoration keeps the native table fixed and exposes no independent Slot")
        val pending = carriedStockSnapshot(player)
        check(pending.banks.isEmpty() && pending.cursor.isEmpty &&
            (9..11).all { ItemStack.matches(pending.playerInventory[it], beforeClose.playerInventory[it]) } &&
            (0..35).sumOf { if (pending.playerInventory[it].`is`(Items.CARROT)) pending.playerInventory[it].count else 0 } == 2 &&
            CarriedContainerAccess.accesses(player).map { it.token } == restored.map { it.token } &&
            CarriedContainerAccess.accesses(player).none { it.ready },
            "pending restoration has no independent stock, retains every source and preserves the natively returned cursor")
        restored.forEachIndexed { index, state ->
            check(GameTestCarriedAccess.readyOnServer(player, state.token), "new Ready accepted")
            check(CarriedContainerAccess.externalSlots(menu).size == (index + 1) * 27 &&
                carriedStockSnapshot(player).banks.map { it.token } == restored.take(index + 1).map { it.token },
                "each Ready exposes only its own bank; still-pending siblings have no Slots or stock")
        }
        check(GameTestCarriedAccess.item(menu, 46).count == 2 && GameTestCarriedAccess.item(menu, 47).count == 2 && GameTestCarriedAccess.item(menu, 73).count == 7 &&
            GameTestCarriedAccess.item(menu, 100).`is`(Items.DIAMOND) && GameTestCarriedAccess.item(menu, 100).count == 6 &&
            player.enderChestInventory.getItem(0).count == 6 && player.inventory.getItem(11).count == 3 &&
            menu.slots.size == 46 && menu.carried.isEmpty &&
            slots.indices.all { menu.getSlot(it) === slots[it] }, "restored real contents and actual native Slot identities are retained")
        check(player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(1).count == 2,
            "restoration reads already committed shulker contents")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun movingSameSourceAwayAndBackBeforeTickDiscardsRestoreTicket(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        repeat(3) { path ->
            val player = fixture.create()
            val source = box(5)
            player.inventory.setItem(9, source)
            val opened = open(player, 9, 1)
            close(player, opened)
            player.doCloseContainer()
            when (path) {
                0 -> {
                    val moved = player.inventory.removeItemNoUpdate(9)
                    check(moved === source, "native removal retains the exact object")
                    player.inventory.setItem(10, moved)
                    player.inventory.setItem(9, player.inventory.removeItemNoUpdate(10))
                }
                1 -> {
                    player.inventory.setItem(9, source.copy())
                    player.inventory.setItem(9, source)
                }
                else -> {
                    player.inventory.removeItem(source)
                    player.inventory.setItem(9, source)
                }
            }
            check(player.inventory.getItem(9) === source && restore(player, opened, 2).token == 0L &&
                source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 && player.inventoryMenu.carried.isEmpty,
                "source move/replacement/removal must discard the ticket before a same-reference round trip, path $path")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun countChangesAndReturnsBeforeTickCannotRestoreEitherKind(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (ender in listOf(true, false)) {
            val player = fixture.create()
            val source = if (ender) ItemStack(Items.ENDER_CHEST, 3) else box(5)
            player.inventory.setItem(9, source)
            val opened = open(player, 9, 1)
            close(player, opened)
            player.doCloseContainer()
            source.grow(1)
            source.shrink(1)
            check(source.count == if (ender) 3 else 1, "source count really returned to its original value")
            check(restore(player, opened, 2).token == 0L && CarriedContainerAccess.accesses(player).isEmpty(),
                "an intervening count mutation irreversibly discards a ticket, ender=$ender")
            val explicit = open(player, 9, 3)
            close(player, explicit)
            source.count = source.count
            val unchanged = restore(player, explicit, 4)
            check(unchanged.token > explicit.token && GameTestCarriedAccess.readyOnServer(player, unchanged.token),
                "a no-op count assignment is not movement and keeps a valid ticket")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun tickPrunesDisabledAndIneligibleTicketsButRetainsCarriedSourcesAcrossOtherMenus(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val settings = listOf(CarriedContainerConfig.SHULKER_ACCESS_ENABLED, CarriedContainerConfig.ENDER_ACCESS_ENABLED)
        val defaults = settings.map { it.get() }
        try {
            for ((index, setting) in settings.withIndex()) {
                val player = fixture.create()
                player.inventory.setItem(9, if (index == 0) box(5) else ItemStack(Items.ENDER_CHEST, 3))
                val opened = open(player, 9, 1)
                close(player, opened)
                player.doCloseContainer()
                setting.set(false)
                NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(player))
                setting.set(true)
                check(restore(player, opened, 2).token == 0L, "one disabled tick permanently discards that kind's ticket")
                val explicit = open(player, 9, 3)
                close(player, explicit)
                setting.set(false)
                check(restore(player, explicit, 4).token == 0L, "Restore also validates config without waiting for tick")
                setting.set(true)
                check(restore(player, explicit, 5).token == 0L, "a denied Restore is one-use, not deferred until reenabled")
            }
            for (mode in listOf(GameType.CREATIVE, GameType.SPECTATOR)) {
                val player = fixture.create()
                player.inventory.setItem(9, box(5))
                val opened = open(player, 9, 1)
                close(player, opened)
                player.setGameMode(mode)
                NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(player))
                player.setGameMode(GameType.SURVIVAL)
                check(restore(player, opened, 2).token == 0L, "one ineligible tick discards the ticket, mode=$mode")
            }
            val player = fixture.create()
            player.inventory.setItem(9, box(5))
            val opened = open(player, 9, 1)
            close(player, opened)
            player.doCloseContainer()
            player.containerMenu = ChestMenu.threeRows(2, player.inventory, SimpleContainer(27))
            NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(player))
            player.doCloseContainer()
            check(restore(player, opened, 2).token > opened.token, "merely using another native menu does not move a carried source")
        } finally { settings.forEachIndexed { index, setting -> setting.set(defaults[index]) } }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun realDeathIncludingKeepInventoryAndNativeLogoutIrreversiblyClearTicketsAndAuthority(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val keepRule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val originalKeep = keepRule.get()
        try {
            for (keep in listOf(true, false)) {
                keepRule.set(keep, helper.level.server)
                val player = fixture.create()
                val source = box(5)
                player.inventory.setItem(9, source)
                player.inventory.setItem(10, box(7))
                player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
                val ticketed = open(player, 9, 1)
                close(player, ticketed)
                val active = open(player, 10, 2)
                val pending = GameTestCarriedAccess.openOnServer(player, 11, 3)
                player.health = 0f
                player.die(player.damageSources().genericKill())
                if (keep) check(player.inventory.getItem(9) === source, "keepInventory retains the exact carried source")
                // Return eligibility on the same object before a tick: old intents must already be gone.
                player.health = 20f
                if (!keep) player.inventory.setItem(9, source)
                check(restore(player, ticketed, 4).token == 0L &&
                    !GameTestCarriedAccess.readyOnServer(player, pending.token) &&
                    !GameTestCarriedAccess.intent(player, listOf(active.token), 46, 0, ClickType.PICKUP) &&
                    CarriedContainerAccess.accesses(player).isEmpty(), "death clears tickets, active and pending states immediately, keep=$keep")
            }
            val player = fixture.create()
            player.inventory.setItem(9, box(5))
            player.inventory.setItem(10, box(7))
            val ticketed = open(player, 9, 1)
            close(player, ticketed)
            val active = open(player, 10, 2)
            helper.level.server.playerList.remove(player)
            check(restore(player, ticketed, 3).token == 0L &&
                !GameTestCarriedAccess.intent(player, listOf(active.token), 46, 0, ClickType.PICKUP) &&
                CarriedContainerAccess.accesses(player).isEmpty(), "native player logout irreversibly clears the old controller")
        } finally { keepRule.set(originalKeep, helper.level.server) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun freshExplicitOpenSupersedesOldTicketEvenIfNewPendingRequestIsCancelled(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(9, box(5))
        val original = open(player, 9, 1)
        close(player, original)
        val pending = GameTestCarriedAccess.openOnServer(player, 9, 2)
        check(pending.token > original.token, "fresh explicit Open starts a distinct source intent")
        close(player, pending, false)
        check(restore(player, original, 3).token == 0L, "new explicit Open supersedes the old source ticket, even when cancelled before Ready")
        val next = open(player, 9, 4)
        close(player, next)
        check(GameTestCarriedAccess.openOnServer(player, 9, 3).token == 0L,
            "stale explicit Open shares the monotonic request barrier")
        val restored = restore(player, next, 5)
        check(restored.token > next.token && GameTestCarriedAccess.readyOnServer(player, restored.token),
            "stale Open does not cancel the still-valid source ticket")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun rapidPacketOrderNeverRestoresPendingOrReplaysConsumedTicketsAndOldAuthority(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val source = box(5)
        player.inventory.setItem(9, source)
        val pending = GameTestCarriedAccess.openOnServer(player, 9, 1)
        close(player, pending)
        close(player, pending)
        check(!GameTestCarriedAccess.readyOnServer(player, pending.token) &&
            restore(player, pending, 2).token == 0L && player.inventoryMenu.slots.size == 46,
            "Close racing a still-pending Open cannot create a restore intent or attach slots")
        val opened = open(player, 9, 3)
        close(player, opened)
        close(player, opened)
        check(restore(player, opened, 2).token == 0L, "stale Restore is rejected without consuming a valid ticket")
        val restored = restore(player, opened, 4)
        check(restored.token > opened.token &&
            !GameTestCarriedAccess.intent(player, listOf(restored.token), 46, 0, ClickType.PICKUP), "restored pending token cannot click before Ready")
        close(player, opened)
        check(restore(player, opened, 5).token == 0L &&
            GameTestCarriedAccess.readyOnServer(player, restored.token),
            "repeated old Close cannot recreate a consumed ticket, and duplicate Restore cannot affect the new token")
        close(player, opened, false)
        check(!GameTestCarriedAccess.readyOnServer(player, opened.token) &&
            !GameTestCarriedAccess.intent(player, listOf(opened.token), 46, 0, ClickType.PICKUP) &&
            GameTestCarriedAccess.intent(player, listOf(restored.token), 46, 1, ClickType.PICKUP) &&
            player.inventoryMenu.carried.count == 3 && source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2,
            "old Ready/Click/ordinary Close cannot touch new authority; new native click commits exactly three apples")
        close(player, restored)
        close(player, restored, false)
        close(player, restored)
        player.doCloseContainer()
        check(restore(player, restored, 6).token == 0L && player.inventoryMenu.carried.isEmpty &&
            (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0 } == 3,
            "ordinary Close cancels the old ticket irreversibly; native removal returns the sole cursor once")
        val explicit = open(player, 9, 7)
        player.doCloseContainer()
        check(restore(player, explicit, 8).token > explicit.token, "native menu removal retains the already displayed Ready intent, never pending authority")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun identicalNamedContentCloneAndChangedSourceConstraintsCannotBeRestored(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..3) {
            val player = fixture.create()
            val source = box(5).apply { set(DataComponents.CUSTOM_NAME, Component.literal("same source")) }
            player.inventory.setItem(9, source)
            val opened = open(player, 9, 1)
            close(player, opened)
            when (path) {
                0 -> {
                    val clone = source.copy()
                    check(clone !== source && ItemStack.matches(source, clone), "clone has exactly the same kind, name, count and contents")
                    player.inventory.setItem(9, clone)
                }
                1 -> source.set(DataComponents.CONTAINER, box(8).get(DataComponents.CONTAINER)!!)
                2 -> source.set(DataComponents.CONTAINER_LOOT, SeededContainerLoot(BuiltInLootTables.SIMPLE_DUNGEON, 19L))
                else -> {
                    val saved = source.get(DataComponents.CONTAINER)!!
                    source.set(DataComponents.CONTAINER, box(8).get(DataComponents.CONTAINER)!!)
                    NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(player))
                    source.set(DataComponents.CONTAINER, saved)
                }
            }
            check(restore(player, opened, 2).token == 0L && CarriedContainerAccess.accesses(player).isEmpty() &&
                player.inventoryMenu.carried.isEmpty, "reference identity, committed contents and loot constraints reject path $path")
            check(source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == if (path == 1) 8 else 5,
                "refusal never writes or clears old/new source contents")
            if (path == 2) check(source.has(DataComponents.CONTAINER_LOOT), "refusal preserves unmaterialized loot")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeMainHotbarDropAndOtherContainerTransfersDiscardTicketsBeforeReturn(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..4) {
            val player = fixture.create()
            player.moveTo(helper.absolutePos(net.minecraft.core.BlockPos(2, 1, 2)).center, 0f, 0f)
            player.inventory.setItem(9, box(5))
            val opened = open(player, 9, 1)
            close(player, opened)
            player.doCloseContainer()
            val menu = player.inventoryMenu
            when (path) {
                0 -> {
                    menu.clicked(9, 0, ClickType.PICKUP, player)
                    menu.clicked(10, 0, ClickType.PICKUP, player)
                    menu.clicked(10, 0, ClickType.PICKUP, player)
                    menu.clicked(9, 0, ClickType.PICKUP, player)
                }
                1 -> {
                    menu.clicked(9, 0, ClickType.SWAP, player)
                    menu.clicked(9, 0, ClickType.SWAP, player)
                }
                2 -> {
                    menu.clicked(9, 1, ClickType.THROW, player)
                    val dropped = helper.level.getEntitiesOfClass(ItemEntity::class.java, AABB(player.blockPosition()).inflate(3.0))
                        .first { it.item.`is`(Items.SHULKER_BOX) && it.item.get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 5 }
                    check(player.inventory.getItem(9).isEmpty, "native throw really removed the source")
                    player.inventory.setItem(9, dropped.item)
                    dropped.discard()
                }
                3 -> {
                    val chest = SimpleContainer(27)
                    val native = ChestMenu.threeRows(2, player.inventory, chest)
                    player.containerMenu = native
                    NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(player))
                    native.clicked(27, 0, ClickType.QUICK_MOVE, player)
                    check(chest.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                        player.inventory.getItem(9).isEmpty, "other native menu Shift moved the intact source into chest")
                    native.clicked(0, 0, ClickType.QUICK_MOVE, player)
                    val returnedSlot = (0..35).first { player.inventory.getItem(it).`is`(Items.SHULKER_BOX) }
                    player.inventory.setItem(9, player.inventory.removeItemNoUpdate(returnedSlot))
                    player.doCloseContainer()
                    check(chest.isEmpty, "native return emptied chest once")
                }
                else -> {
                    menu.clicked(9, 40, ClickType.SWAP, player)
                    menu.clicked(9, 40, ClickType.SWAP, player)
                }
            }
            check(player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                menu.carried.isEmpty && restore(player, opened, 2).token == 0L &&
                (0..35).count { player.inventory.getItem(it).`is`(Items.SHULKER_BOX) } == 1,
                "real movement round trip preserves the sole intact source but never revives its ticket, path $path")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeInventoryPickAndClearCannotHideSameReferenceRoundTripsBetweenTicks(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..2) {
            val player = fixture.create()
            val source = box(5)
            player.inventory.setItem(9, source)
            val opened = open(player, 9, 1)
            close(player, opened)
            if (path == 0) {
                player.inventory.pickSlot(9)
                val picked = player.inventory.removeItemNoUpdate(player.inventory.selected)
                check(picked === source, "native pick moves the original object into the selected hotbar cell")
            } else if (path == 1) {
                player.inventory.clearContent()
            } else {
                player.inventory.load(ListTag())
            }
            player.inventory.setItem(9, source)
            check(restore(player, opened, 2).token == 0L && source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5,
                "native direct-list pick/clear must invalidate before a same-object return, path $path")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun allThirtySixSourcesRestoreIndependentlyAndTwoPlayersCannotUseEachOthersTickets(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val first = fixture.create()
        val second = fixture.create()
        for (source in 0..35) {
            first.inventory.setItem(source, box(4))
            second.inventory.setItem(source, if (source == 35) ItemStack(Items.ENDER_CHEST, 3) else box(7))
        }
        second.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val a = (0..35).map { open(first, it, it.toLong() + 1) }
        val b = (0..35).map { open(second, it, it.toLong() + 1) }
        val firstSlots = first.inventoryMenu.slots.toList()
        val secondSlots = second.inventoryMenu.slots.toList()
        val firstNativeItems = firstSlots.map { it.item.copy() }
        val secondNativeItems = secondSlots.map { it.item.copy() }
        val firstBeforeClose = carriedStockSnapshot(first)
        val secondBeforeClose = carriedStockSnapshot(second)
        check(CarriedContainerAccess.externalSlots(first.inventoryMenu).size == 972 && CarriedContainerAccess.externalSlots(second.inventoryMenu).size == 972 &&
            firstBeforeClose.banks.map { it.token } == a.map { it.token } && secondBeforeClose.banks.map { it.token } == b.map { it.token },
            "each player really owns 36 Ready banks and 972 independent Slots before closing")
        a.forEach { close(first, it) }
        check(CarriedContainerAccess.externalSlots(first.inventoryMenu).isEmpty() && CarriedContainerAccess.externalSlots(second.inventoryMenu).size == 972 &&
            carriedStockSnapshot(first).banks.isEmpty() && carriedStockSnapshot(second).banks.map { it.token } == b.map { it.token },
            "closing the first player's banks releases only that player's Slots and stock; all second-player siblings remain Ready")
        b.forEach { close(second, it) }
        check(CarriedContainerAccess.externalSlots(second.inventoryMenu).isEmpty(), "closing the second player releases all 972 real bank Slots")
        val firstClosed = carriedStockSnapshot(first)
        val secondClosed = carriedStockSnapshot(second)
        check(firstClosed.banks.isEmpty() && secondClosed.banks.isEmpty() &&
            ItemStack.matches(firstClosed.cursor, firstBeforeClose.cursor) && ItemStack.matches(secondClosed.cursor, secondBeforeClose.cursor) &&
            firstClosed.playerInventory.size == 41 && secondClosed.playerInventory.size == 41 &&
            (0..40).all { ItemStack.matches(firstClosed.playerInventory[it], firstBeforeClose.playerInventory[it]) &&
                ItemStack.matches(secondClosed.playerInventory[it], secondBeforeClose.playerInventory[it]) } &&
            first.inventoryMenu.slots.size == 46 && second.inventoryMenu.slots.size == 46 &&
            firstSlots.indices.all { first.inventoryMenu.getSlot(it) === firstSlots[it] && ItemStack.matches(first.inventoryMenu.getSlot(it).item, firstNativeItems[it]) } &&
            secondSlots.indices.all { second.inventoryMenu.getSlot(it) === secondSlots[it] && ItemStack.matches(second.inventoryMenu.getSlot(it).item, secondNativeItems[it]) },
            "both players lose bank stock only; actual native tables, all sources and each sole cursor remain unchanged")
        first.doCloseContainer()
        second.doCloseContainer()
        check(restore(second, a.first(), 37).token == 0L && restore(first, b.last(), 37).token == 0L,
            "another player's old token cannot locate or consume this player's tickets")
        val ar = a.mapIndexed { index, old -> restore(first, old, 38L + index) }
        val br = b.mapIndexed { index, old -> restore(second, old, 38L + index) }
        check(ar.all { it.status == 0 && it.token > 0 } && br.all { it.status == 0 && it.token > 0 } &&
            (ar + br).map { it.token }.toSet().size == 72 && first.inventoryMenu.slots.size == 46 && second.inventoryMenu.slots.size == 46 &&
            CarriedContainerAccess.externalSlots(first.inventoryMenu).isEmpty() && CarriedContainerAccess.externalSlots(second.inventoryMenu).isEmpty() &&
            (46..1017).all { CarriedContainerAccess.interactionSlot(first.inventoryMenu, it) == null && CarriedContainerAccess.interactionSlot(second.inventoryMenu, it) == null },
            "natural 36-source capacity restores 72 distinct pending tokens without creating either player's bank Slots")
        val firstPending = carriedStockSnapshot(first)
        val secondPending = carriedStockSnapshot(second)
        check(firstPending.owner == first.uuid && secondPending.owner == second.uuid && firstPending.banks.isEmpty() && secondPending.banks.isEmpty() &&
            ItemStack.matches(firstPending.cursor, firstBeforeClose.cursor) && ItemStack.matches(secondPending.cursor, secondBeforeClose.cursor) &&
            (0..40).all { ItemStack.matches(firstPending.playerInventory[it], firstBeforeClose.playerInventory[it]) &&
                ItemStack.matches(secondPending.playerInventory[it], secondBeforeClose.playerInventory[it]) } &&
            CarriedContainerAccess.accesses(first).map { it.token } == ar.map { it.token } && CarriedContainerAccess.accesses(first).none { it.ready } &&
            CarriedContainerAccess.accesses(second).map { it.token } == br.map { it.token } && CarriedContainerAccess.accesses(second).none { it.ready },
            "neither player's pending banks appear in independent stock or alter sources/cursor; each retains only its own 36 new reservations")
        ar.forEach { check(GameTestCarriedAccess.readyOnServer(first, it.token), "first player's own new Ready") }
        br.forEach { check(GameTestCarriedAccess.readyOnServer(second, it.token), "second player's own new Ready") }
        check(!GameTestCarriedAccess.intent(first, br.map { it.token }, 991, 0, ClickType.PICKUP) &&
            !GameTestCarriedAccess.readyOnServer(second, ar.last().token), "cross-player new tokens cannot authorize inventory")
        a.forEach { close(first, it) }
        check(GameTestCarriedAccess.intent(first, ar.map { it.token }, 991, 1, ClickType.PICKUP) &&
            first.inventoryMenu.carried.count == 2 && GameTestCarriedAccess.item(first.inventoryMenu, 991).count == 2 &&
            first.inventory.getItem(35).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            (0..34).all { first.inventory.getItem(it).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 } &&
            GameTestCarriedAccess.item(second.inventoryMenu, 991).`is`(Items.DIAMOND) && second.enderChestInventory.getItem(0).count == 6 &&
            second.inventory.getItem(35).count == 3 && (0..34).all { GameTestCarriedAccess.item(second.inventoryMenu, 46 + it * 27).count == 7 } &&
            firstSlots.indices.all { first.inventoryMenu.getSlot(it) === firstSlots[it] } &&
            secondSlots.indices.all { second.inventoryMenu.getSlot(it) === secondSlots[it] },
            "new final bank commits literal independent contents, stale Close and the other player's ender/siblings/Slots remain isolated")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun restoreRedactsNativeFullAndDeltaSyncUntilEachNewReady(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val menu = player.inventoryMenu
        player.inventory.setItem(9, box(4))
        player.inventory.setItem(10, box(7))
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        // Observe the native outward synchronization boundary; player, menu and inventories are real.
        val snapshots = mutableListOf<List<ItemStack>>()
        val deltas = mutableListOf<Pair<Int, ItemStack>>()
        menu.setSynchronizer(object : ContainerSynchronizer {
            override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                snapshots.add(items.map { it.copy() })
            }
            override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { deltas.add(slot to item.copy()) }
            override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
            override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
        })
        val opened = (9..11).map { open(player, it, it.toLong()) }
        opened.forEach { close(player, it) }
        player.doCloseContainer()
        snapshots.clear()
        deltas.clear()
        val restored = opened.mapIndexed { index, old -> restore(player, old, 12L + index) }
        check(restored.all { it.status == 0 }, "production Restore accepts each still-carried source")
        val denied = GameTestCarriedAccess.receipt(player, opened.map { it.token }, 46, 0, ClickType.PICKUP)
        check(denied.status == 4 && denied.stock.banks.isEmpty() && denied.stock.cursor.isEmpty &&
            denied.stock.epoch == restored.first().epoch && snapshots.size == 1 && snapshots.single().size == 46 &&
            CarriedContainerAccess.externalSlots(menu).isEmpty(), "pending rejection: status=${denied.status}, epoch=${denied.stock.epoch}/${restored.first().epoch}, " +
                "banks=${denied.stock.banks.size}, cursor=${denied.stock.cursor.count}, fulls=${snapshots.map { it.size }}, slots=${CarriedContainerAccess.externalSlots(menu).size}")
        check(
            !GameTestCarriedAccess.readyOnServer(player, Long.MAX_VALUE), "old intent and forged Ready cannot activate restored banks")
        menu.broadcastFullState()
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 8))
        menu.broadcastChanges()
        check(snapshots.size == 2 && snapshots.all { it.size == 46 } && deltas.all { it.first < 46 } &&
            CarriedContainerAccess.externalSlots(menu).isEmpty() && carriedStockSnapshot(player).banks.isEmpty(),
            "explicit native corrections and rejected-Intent correction exclude every pending bank; pending has no Slots or stock")
        check(GameTestCarriedAccess.readyOnServer(player, restored.first().token) &&
            snapshots.last().size == 46 && GameTestCarriedAccess.stockItem(player, 46).`is`(Items.APPLE) &&
            GameTestCarriedAccess.stockItem(player, 46).count == 4 && CarriedContainerAccess.externalSlots(menu).size == 27,
            "first new Ready reveals only that source's four committed apples")
        deltas.clear()
        check(GameTestCarriedAccess.intent(player, listOf(restored.first().token), 46, 1, ClickType.PICKUP) &&
            GameTestCarriedAccess.stockItem(player, 46).count == 2 && deltas.all { it.first < 46 } && CarriedContainerAccess.externalSlots(menu).size == 27 &&
            menu.carried.`is`(Items.APPLE) && menu.carried.count == 2, "independent stock exposes the Ready result while native deltas never address banks")
        check(GameTestCarriedAccess.readyOnServer(player, restored[2].token) &&
            snapshots.last().size == 46 && GameTestCarriedAccess.stockItem(player, 100).`is`(Items.DIAMOND) &&
            GameTestCarriedAccess.stockItem(player, 100).count == 8 && CarriedContainerAccess.interactionSlot(menu, 73) == null,
            "ender Ready reads the current real ender inventory while the second shulker remains redacted")
        check(GameTestCarriedAccess.readyOnServer(player, restored[1].token) &&
            snapshots.last().size == 46 && GameTestCarriedAccess.stockItem(player, 73).`is`(Items.APPLE) &&
            GameTestCarriedAccess.stockItem(player, 73).count == 7 && GameTestCarriedAccess.stockItem(player, 46).count == 2 &&
            player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2,
            "last Ready reveals seven committed apples without changing its sibling's independent result")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun closeDefaultAndRestoringFlagAndRestoreRoundTripThroughProductionCodecs(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(9, box(5))
        val opened = open(player, 9, 1)
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess(), ConnectionType.NEOFORGE)
        try {
            CarriedContainerPackets.Close.CODEC.encode(buf, CarriedContainerPackets.Close(53L))
            val ordinary = CarriedContainerPackets.Close.CODEC.decode(buf)
            check(ordinary.token == 53L && !ordinary.restore && buf.readableBytes() == 0, "Close default writes and reads an explicit false flag")
            buf.clear()
            CarriedContainerPackets.Close.CODEC.encode(buf, CarriedContainerPackets.Close(opened.token, true, opened.containerId, opened.epoch))
            val restoring = CarriedContainerPackets.Close.CODEC.decode(buf)
            check(restoring.token == opened.token && restoring.restore && buf.readableBytes() == 0 &&
                restoring.epoch == opened.epoch && GameTestCarriedAccess.closeOnServer(player, restoring).token == opened.token,
                "codec-round-tripped retaining Close carries the original exact host qualification unchanged")
            player.doCloseContainer()
            buf.clear()
            CarriedContainerPackets.Restore.CODEC.encode(buf, CarriedContainerPackets.Restore(opened.token, 2L))
            val request = CarriedContainerPackets.Restore.CODEC.decode(buf)
            check(request.previousToken == opened.token && request.requestId == 2L && buf.readableBytes() == 0 &&
                request.containerId == 0 && request.epoch == 0L, "Restore wire freezes the new Unmanaged stage qualification")
            val restored = GameTestCarriedAccess.restoreOnServer(player, request)
            check(restored.requestId == 2L && restored.status == 0 && restored.token > opened.token && restored.sourceInventoryIndex == 9 &&
                GameTestCarriedAccess.readyOnServer(player, restored.token) &&
                GameTestCarriedAccess.item(player.inventoryMenu, 46).count == 5, "unchanged decoded Restore reads five real apples after qualified Ready")
            buf.clear()
            CarriedContainerPackets.Close.CODEC.encode(buf, CarriedContainerPackets.Close(restored.token, false, restored.containerId, restored.epoch))
            val decodedClose = CarriedContainerPackets.Close.CODEC.decode(buf)
            GameTestCarriedAccess.closeOnServer(player, decodedClose)
            check(!decodedClose.restore && buf.readableBytes() == 0 && restore(player, restored, 3L).token == 0L &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5,
                "decoded ordinary Close creates no ticket and never changes committed contents")
        } finally { buf.release() }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun repeatedNativeCloseReturnsTheSoleCursorOnceAcrossFreshRestorations(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.moveTo(helper.absolutePos(net.minecraft.core.BlockPos(2, 1, 2)).center, 0f, 0f)
        val source = box(5)
        player.inventory.setItem(9, source)
        val menu = player.inventoryMenu
        var state = open(player, 9, 1)
        for ((index, expected) in listOf(4 to 1, 3 to 2, 2 to 3).withIndex()) {
            check(GameTestCarriedAccess.intent(player, listOf(state.token), 46, 0, ClickType.PICKUP), "pick up the source's real remaining apples")
            repeat(expected.first) {
                check(GameTestCarriedAccess.intent(player, listOf(state.token), 46, 1, ClickType.PICKUP), "native right click puts back one real apple")
            }
            check(menu.carried.`is`(Items.APPLE) && menu.carried.count == 1 &&
                source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == expected.first, "one apple remains in the sole native cursor")
            close(player, state)
            close(player, state)
            check(menu.carried.count == 1, "restoring Close and its duplicate do not pre-return or clear the cursor")
            repeat(3) { player.doCloseContainer() }
            check(menu.carried.isEmpty && (0..35).sumOf {
                if (player.inventory.getItem(it).`is`(Items.APPLE)) player.inventory.getItem(it).count else 0
            } == expected.second && source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == expected.first,
                "three native removals return exactly one cursor, with literal inventory/source totals for cycle $index")
            val previous = state
            state = restore(player, previous, 2L + index)
            check(state.token > previous.token && GameTestCarriedAccess.readyOnServer(player, state.token) &&
                menu.carried.isEmpty && GameTestCarriedAccess.item(menu, 46).count == expected.first,
                "fresh restore reads committed contents without recreating the already-returned cursor")
        }
        close(player, state, false)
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
                player.moveTo(helper.absolutePos(net.minecraft.core.BlockPos(2 + path * 8, 1, 2)).center, 0f, 0f)
                val source = box(5)
                player.inventory.setItem(9, source)
                player.inventory.setItem(10, box(7))
                player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
                val ticketed = open(player, 9, 1)
                check(GameTestCarriedAccess.intent(player, listOf(ticketed.token), 46, 1, ClickType.PICKUP) &&
                    player.inventoryMenu.carried.`is`(Items.APPLE) && player.inventoryMenu.carried.count == 3 &&
                    source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2, "native pickup split five real apples into source two and cursor three")
                close(player, ticketed)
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
                close(player, ticketed)
                close(player, active)
                check(restore(player, ticketed, 4).token == 0L &&
                    !GameTestCarriedAccess.readyOnServer(player, pending.token) &&
                    !GameTestCarriedAccess.intent(player, listOf(active.token), 46, 0, ClickType.PICKUP) &&
                    CarriedContainerAccess.accesses(player).isEmpty(), "late Restore/Ready/Click/Close cannot revive terminally cleared states")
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

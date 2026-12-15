package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.gametest.GameTestCarriedAccess.box
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.shared.menu.NativeMenuAccess
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain as mainSource
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.client.actions.carried.ClientBankMirror
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.component.SeededContainerLoot
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity
import net.minecraft.world.level.storage.loot.BuiltInLootTables
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate

/** Shulker-specific component, nesting and loot contracts; common access/gesture
 * contracts live in DynamicCarriedAccess, EnderAccess and multi-bank tests. */
@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object ShulkerAccessGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun appleCount(box: ItemStack) = box.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
        .let { if (it.slots == 0) 0 else it.getStackInSlot(0).count }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun creativeAndSpectatorTransitionsRevokeAccessWithoutChangingSourceOrCursor(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (mode in listOf(GameType.CREATIVE, GameType.SPECTATOR)) {
            val player = fixture.create()
            val source = box(3)
            player.inventory.setItem(9, source)
            val grant = GameTestCarriedAccess.openOnServer(player, 9, 1)
            check(GameTestCarriedAccess.readyOnServer(player, grant.token), "survival source Ready")
            player.inventory.setItem(10, box(6))
            val pending = GameTestCarriedAccess.openOnServer(player, 10, 2)
            val host = GameTestCarriedAccess.host(player)
            player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
            check(player.setGameMode(mode), "actual player changes game mode")
            check(pending.token > 0 && !CarriedContainerAccess.ownsInteractions(player.inventoryMenu) &&
                GameTestCarriedAccess.host(player) == 0L &&
                !GameTestCarriedAccess.intent(player, listOf(grant.token), 46, 0, ClickType.PICKUP) &&
                GameTestCarriedAccess.openOnServer(player, 9, 3).token == 0L && CarriedContainerAccess.accesses(player).isEmpty() &&
                CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty() && player.inventoryMenu.slots.size == 46 &&
                player.inventoryMenu.carried.`is`(Items.CARROT) && player.inventoryMenu.carried.count == 2 && appleCount(source) == 3,
                "creative/spectator cannot keep or reacquire carried authority; source, native table and sole cursor stay intact")
            player.setGameMode(GameType.SURVIVAL)
            val restored = GameTestCarriedAccess.savedRestoreOnServer(player, 4)
            check(restored.results.map { it.source } == listOf(grant.source) && restored.epoch > grant.epoch &&
                restored.results.single().token > pending.token && GameTestCarriedAccess.host(player) != host &&
                !GameTestCarriedAccess.readyOnServer(player, pending.token, epoch = pending.epoch) &&
                GameTestCarriedAccess.batchReadyOnServer(player, 4, restored.results.map { it.token }) &&
                !GameTestCarriedAccess.intent(player, listOf(grant.token), 46, 0, ClickType.PICKUP) &&
                GameTestCarriedAccess.stockItem(player, 46).count == 3 && player.inventoryMenu.carried.count == 2,
                "only displayed intent returns under a fresh host, epoch and token; neither old grant is usable")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun clientMirrorEpochCannotBecomeServerAuthority(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val menu = player.inventoryMenu
        ClientBankMirror.confirmClientHost(menu, 19)
        try {
            check(NativeMenuAccess.ownsInteractions(menu), "confirmed projection owns only client interaction presentation")
            check(!CarriedContainerAccess.ownsInteractions(menu), "mirror epoch must not create a server managed stage")
            check(CarriedContainerAccess.accesses(player).isEmpty(), "mirror never creates a server grant")
        } finally { ClientBankMirror.endClientHost(menu) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun serverLifecycleCannotReadOrRetireClientMirrorBanks(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val menu = player.inventoryMenu
        ClientBankMirror.confirmClientHost(menu, 19)
        ClientBankMirror.setClientBank(menu, 0, CarriedKind.SHULKER, 20)
        val cell = requireNotNull(NativeMenuAccess.interactionSlot(menu, 46))
        try {
            check(CarriedContainerAccess.accesses(player).isEmpty(), "server authority does not enumerate projection banks")
            CarriedContainerAccess.clearPlayer(player)
            check(NativeMenuAccess.interactionSlot(menu, 46) === cell && NativeMenuAccess.ownsInteractions(menu),
                "server teardown cannot retire another owner's mirror")
        } finally { ClientBankMirror.endClientHost(menu) }
        cell.set(ItemStack(Items.DIAMOND))
        check(cell.item.isEmpty && !cell.mayPickup(player) && !cell.mayPlace(ItemStack(Items.APPLE)),
            "only mirror teardown retires its old Slot references")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeInitializeContentsLeavesConfirmedIndependentClientBanksUnchanged(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        // Real server-side Menu mirror, not a running client or transport handshake.
        val menu = fixture.create().inventoryMenu
        ClientBankMirror.confirmClientHost(menu, 19)
        for (bank in listOf(0, 1, 35)) ClientBankMirror.setClientBank(menu, bank, CarriedKind.SHULKER, bank.toLong() + 1)
        check(ClientBankMirror.ensureSlots(menu), "accepted grants allocate mirror Slots through production activation")
        val cells = listOf(46, 73, 1017).map { requireNotNull(NativeMenuAccess.interactionSlot(menu, it)) }
        cells[0].set(ItemStack(Items.APPLE, 2)); cells[1].set(ItemStack(Items.DIAMOND, 4)); cells[2].set(ItemStack(Items.EMERALD, 5))
        menu.initializeContents(1, MutableList(46) { ItemStack.EMPTY }, ItemStack(Items.CARROT, 3))
        check(menu.slots.size == 46 && NativeMenuAccess.externalSlots(menu).size == 81 &&
            cells.map { it.item.count } == listOf(2, 4, 5) && menu.carried.count == 3 &&
            cells.indices.all { NativeMenuAccess.interactionSlot(menu, listOf(46, 73, 1017)[it]) === cells[it] },
            "native correction never indexes logical addresses or recreates independent mirror Slots")
        ClientBankMirror.endClientHost(menu)
        check(cells.all { it.item.isEmpty && !it.mayPlace(ItemStack(Items.APPLE)) }, "closed mirror retires every old Slot")
        ClientBankMirror.confirmClientHost(menu, 21)
        ClientBankMirror.setClientBank(menu, 0, CarriedKind.SHULKER, 22)
        try {
            val replacement = requireNotNull(NativeMenuAccess.interactionSlot(menu, 46))
            check(replacement !== cells[0], "new epoch materializes new Slot identity")
            replacement.set(ItemStack(Items.DIAMOND, 6))
            cells[0].set(ItemStack(Items.APPLE, 9))
            check(cells[0].item.isEmpty && replacement.item.`is`(Items.DIAMOND) && replacement.item.count == 6,
                "old references cannot write into a replacement mirror")
        } finally { ClientBankMirror.endClientHost(menu) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun rejectsIllegalSourcesAndNestedBoxesAndShiftsToPlayer(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(40, box(1))
        val offhand = SourceAddress(mainSource(0).domain, 40)
        val denied = GameTestCarriedAccess.openOnServer(player,
            CarriedContainerPackets.Open(offhand, 1, host = GameTestCarriedAccess.host(player)))
        check(denied.source == offhand && denied.status == 2 && denied.token == 0L, "offhand cannot authorize a source")
        val oversized = box(8).apply { count = 2 }
        player.inventory.setItem(8, oversized)
        check(GameTestCarriedAccess.openOnServer(player, 8, 2).token == 0L && oversized.count == 2 && appleCount(oversized) == 8,
            "oversized shulker source is refused without rewriting components")
        player.inventory.setItem(9, box(2))
        val grant = GameTestCarriedAccess.openOnServer(player, 9, 3)
        check(GameTestCarriedAccess.readyOnServer(player, grant.token), "direct source Ready")
        player.inventoryMenu.carried = ItemStack(Items.SHULKER_BOX)
        check(GameTestCarriedAccess.intent(player, listOf(grant.token), 47, 0, ClickType.PICKUP) &&
            GameTestCarriedAccess.item(player.inventoryMenu, 47).isEmpty && player.inventoryMenu.carried.`is`(Items.SHULKER_BOX),
            "real Slot refuses a nested shulker without consuming it")
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 3)
        check(GameTestCarriedAccess.intent(player, listOf(grant.token), 47, 0, ClickType.PICKUP) &&
            player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(1).count == 3,
            "ordinary placement commits immediately to the real source component")
        check(GameTestCarriedAccess.intent(player, listOf(grant.token), 47, 0, ClickType.QUICK_MOVE) &&
            (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.CARROT)) player.inventory.getItem(it).count else 0 } == 3 &&
            GameTestCarriedAccess.item(player.inventoryMenu, 47).isEmpty && player.inventoryMenu.carried.isEmpty,
            "Shift returns only to player inventory and commits the emptied source cell")
        GameTestCarriedAccess.closeOnServer(player, grant.token)
        val reopened = GameTestCarriedAccess.openOnServer(player, 9, 4)
        check(GameTestCarriedAccess.readyOnServer(player, reopened.token) && appleCount(player.inventory.getItem(9)) == 2,
            "reopen reads only the committed component")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun externalReplacementAndMenuCloseDoNotWriteOldSource(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val original = box(4)
        player.inventory.setItem(9, original)
        val token = CarriedContainerAccess.open(player, mainSource(9))
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        player.inventory.setItem(9, box(6))
        check(CarriedContainerAccess.accesses(player).isEmpty() && !GameTestCarriedAccess.intent(player, listOf(token), 46, 0, ClickType.PICKUP) &&
            appleCount(original) == 4 && appleCount(player.inventory.getItem(9)) == 6, "external replacement refuses stale writeback to either source")
        player.doCloseContainer()
        check((0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.CARROT)) player.inventory.getItem(it).count else 0 } == 2, "native close returns cursor once")
        player.inventory.setItem(9, original)
        val next = CarriedContainerAccess.open(player, mainSource(9))
        val extracted = player.inventory.removeItem(9, 1)
        check(next > token && CarriedContainerAccess.accesses(player).isEmpty() &&
            !GameTestCarriedAccess.intent(player, listOf(next), 46, 0, ClickType.PICKUP) && appleCount(extracted) == 4,
            "external extraction withdraws access and keeps the removed box's component intact")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun lootBearingSourceIsDeniedAndVanillaPlacementStillGeneratesLootOnce(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val source = ItemStack(Items.SHULKER_BOX).apply {
            set(DataComponents.CONTAINER_LOOT, SeededContainerLoot(BuiltInLootTables.SIMPLE_DUNGEON, 19L))
        }
        player.inventory.selected = 0
        player.inventory.setItem(0, source)
        val response = GameTestCarriedAccess.openOnServer(player, 0, 1)
        check(response.token == 0L && response.status == 6 && source.has(DataComponents.CONTAINER_LOOT) &&
            source.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).nonEmptyStream().count() == 0L,
            "unmaterialized loot has an explicit refusal, not an empty-box interpretation")
        val mixed = box(2).apply { set(DataComponents.CONTAINER_LOOT, SeededContainerLoot(BuiltInLootTables.SIMPLE_DUNGEON, 19L)) }
        player.inventory.setItem(9, mixed)
        val mixedResponse = GameTestCarriedAccess.openOnServer(player, 9, 2)
        check(mixedResponse.status == 6 && mixedResponse.token == 0L && mixed.has(DataComponents.CONTAINER_LOOT) && appleCount(mixed) == 2,
            "dual CONTAINER/CONTAINER_LOOT source cannot be rewritten")
        val support = helper.absolutePos(BlockPos.ZERO)
        helper.level.setBlock(support, Blocks.STONE.defaultBlockState(), 3)
        player.moveTo(helper.absolutePos(BlockPos(5, 0, 0)).center, 0f, 0f)
        val hit = BlockHitResult(Vec3.atCenterOf(support), Direction.UP, support, false)
        val result = (Items.SHULKER_BOX as BlockItem).place(BlockPlaceContext(UseOnContext(player, InteractionHand.MAIN_HAND, hit)))
        check(result.consumesAction(), "vanilla BlockItem.place succeeded")
        val placed = helper.level.getBlockEntity(support.above()) as? ShulkerBoxBlockEntity
        check(placed != null && placed.lootTable == BuiltInLootTables.SIMPLE_DUNGEON, "placed source retains original loot table")
        val first = (0 until 27).sumOf { placed!!.getItem(it).count }
        check(first > 0 && placed!!.lootTable == null, "first native access materializes loot exactly once")
        val second = (0 until 27).sumOf { placed!!.getItem(it).count }
        check(second == first && player.inventoryMenu.carried.isEmpty, "repeated native access cannot generate a second loot set")
    }
}

package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.server.ShulkerAccess
import com.nullsora.latticeui.server.ShulkerPackets
import com.mojang.authlib.GameProfile
import io.netty.channel.embedded.EmbeddedChannel
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.network.Connection
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity
import net.minecraft.world.item.component.SeededContainerLoot
import net.minecraft.world.level.storage.loot.BuiltInLootTables
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import java.util.UUID
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ShulkerBoxMenu
import net.minecraft.world.SimpleContainer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.phys.AABB
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate

/** Behavior tests against actual ServerPlayer, InventoryMenu and inventory components. */
@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object ShulkerAccessGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    @Suppress("removal")
    private fun player(helper: GameTestHelper): ServerPlayer = helper.makeMockServerPlayerInLevel()

    /** Unlike GameTestHelper.makeMockServerPlayerInLevel, this has real spectator rules. */
    private fun gameModePlayer(helper: GameTestHelper): ServerPlayer {
        val cookie = CommonListenerCookie.createInitial(GameProfile(UUID.randomUUID(), "lattice-test"), false)
        val player = ServerPlayer(helper.level.server, helper.level, cookie.gameProfile(), cookie.clientInformation())
        val connection = Connection(PacketFlow.SERVERBOUND)
        EmbeddedChannel(connection)
        helper.level.server.playerList.placeNewPlayer(connection, player, cookie)
        return player
    }

    private fun box(count: Int): ItemStack = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        items[0] = ItemStack(Items.APPLE, count)
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }

    private fun appleCount(box: ItemStack): Int = box.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
        .let { if (it.slots == 0) 0 else it.getStackInSlot(0).count }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun realContentsAndCursorSurviveCloseAndReopen(helper: GameTestHelper) {
        val player = player(helper)
        val source = box(5)
        player.inventory.setItem(9, source)
        val token = ShulkerAccess.open(player, 9)
        check(token > 0, "direct main inventory shulker accepted")
        check(ShulkerAccess.open(player, 9) == 0L, "second access rejected")
        check(ShulkerAccess.click(player, token, 46, 0, ClickType.PICKUP), "box pickup accepted")
        check(player.inventoryMenu.carried.isEmpty.not() && player.inventoryMenu.carried.count == 5, "shared menu cursor")
        ShulkerAccess.close(player, token)
        check(player.inventoryMenu.carried.count == 5, "module close must not return cursor")
        val second = ShulkerAccess.open(player, 9)
        check(second > token, "reopen has a new generation")
        check(!ShulkerAccess.click(player, token, 46, 0, ClickType.PICKUP), "old request rejected")
        check(player.inventoryMenu.getSlot(46).item.isEmpty, "real source was emptied on pickup")
        check(appleCount(player.inventory.getItem(9)) == 0, "written back to source component")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceMovesCloseBeforeNativeMouseShiftNumberAndThrow(helper: GameTestHelper) {
        repeat(4) { action ->
            val player = player(helper)
            val source = if (action == 2) 0 else 9
            val slot = if (source == 0) 36 else 9
            player.inventory.setItem(source, box(7))
            val token = ShulkerAccess.open(player, source)
            check(token > 0, "access established")
            when (action) {
                0 -> player.inventoryMenu.clicked(slot, 0, ClickType.PICKUP, player)
                1 -> player.inventoryMenu.clicked(slot, 0, ClickType.QUICK_MOVE, player)
                2 -> player.inventoryMenu.clicked(9, 0, ClickType.SWAP, player)
                else -> player.inventoryMenu.clicked(slot, 1, ClickType.THROW, player)
            }
            check(ShulkerAccess.token(player) == 0L, "access ended before source moves")
            check(!ShulkerAccess.click(player, token, 46, 0, ClickType.PICKUP), "stale box click rejected")
            when (action) {
                0 -> check(appleCount(player.inventoryMenu.carried) == 7, "mouse cursor contains intact box")
                1 -> check((0..35).sumOf { i -> if (ShulkerAccess.isShulker(player.inventory.getItem(i)))
                    appleCount(player.inventory.getItem(i)) else 0 } == 7, "shift moved intact box")
                2 -> check(appleCount(player.inventory.getItem(9)) == 7, "number key swapped intact box")
                else -> check(helper.level.getEntitiesOfClass(ItemEntity::class.java,
                    AABB(player.blockPosition()).inflate(5.0)).any { appleCount(it.item) == 7 }, "throw dropped intact box")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun rejectsIllegalSourcesAndNestedBoxesAndShiftsToPlayer(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(40, box(1))
        check(ShulkerAccess.open(player, 40) == 0L, "offhand denied")
        player.inventory.setItem(9, box(2))
        val token = ShulkerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.SHULKER_BOX)
        check(ShulkerAccess.click(player, token, 47, 0, ClickType.PICKUP), "invalid placement processed")
        check(player.inventoryMenu.getSlot(47).item.isEmpty && player.inventoryMenu.carried.`is`(Items.SHULKER_BOX),
            "cannot put shulker inside shulker")
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 3)
        check(ShulkerAccess.click(player, token, 47, 0, ClickType.PICKUP), "ordinary placement")
        check(player.inventory.getItem(9).getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).getStackInSlot(1).count == 3,
            "placement written to real source immediately")
        check(ShulkerAccess.click(player, token, 47, 0, ClickType.QUICK_MOVE), "shift out")
        check((0..35).sumOf { i -> if (player.inventory.getItem(i).`is`(Items.CARROT))
            player.inventory.getItem(i).count else 0 } == 3, "shift returns only to player inventory")
        check(player.inventoryMenu.getSlot(47).item.isEmpty && player.inventoryMenu.carried.isEmpty,
            "shift emptied box without changing cursor")
        ShulkerAccess.close(player, token)
        check(ShulkerAccess.open(player, 9) > token && appleCount(player.inventory.getItem(9)) == 2,
            "reopen reads original box")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun externalReplacementAndMenuCloseDoNotWriteOldSource(helper: GameTestHelper) {
        val player = player(helper)
        val original = box(4)
        player.inventory.setItem(9, original)
        val token = ShulkerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        player.inventory.setItem(9, box(6))
        check(ShulkerAccess.token(player) == 0L && !ShulkerAccess.click(player, token, 46, 0, ClickType.PICKUP),
            "external replacement invalidated old request")
        check(appleCount(original) == 4 && appleCount(player.inventory.getItem(9)) == 6, "no stale writeback")
        player.doCloseContainer()
        check((0..35).sumOf { i -> if (player.inventory.getItem(i).`is`(Items.CARROT))
            player.inventory.getItem(i).count else 0 } == 2, "vanilla close returns cursor once")
        player.inventory.setItem(9, original)
        val next = ShulkerAccess.open(player, 9)
        check(next > token, "explicit reopen after replacement")
        val extracted = player.inventory.removeItem(9, 1)
        check(ShulkerAccess.token(player) == 0L && !ShulkerAccess.click(player, next, 46, 0, ClickType.PICKUP),
            "external extraction closes access before removal")
        check(appleCount(extracted) == 4, "removed box contents intact")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun tokenRequiredForDragAndCursorIsPreserved(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(9, box(6))
        val token = ShulkerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 8)
        player.inventoryMenu.clicked(47, 0, ClickType.PICKUP, player)
        check(player.inventoryMenu.getSlot(47).item.isEmpty && player.inventoryMenu.carried.count == 8,
            "unversioned click cannot manipulate box")
        check(!ShulkerAccess.click(player, token - 1, 47, 0, ClickType.PICKUP) &&
            !ShulkerAccess.click(player, token, -999, 0, ClickType.SWAP), "stale or malformed requests denied")
        fun drag(slot: Int, phase: Int) = ShulkerAccess.click(player, token, slot,
            AbstractContainerMenu.getQuickcraftMask(phase, 0), ClickType.QUICK_CRAFT)
        check(drag(-999, 0) && drag(47, 1) && drag(48, 1) && drag(-999, 2), "native drag protocol")
        check(player.inventoryMenu.getSlot(47).item.count == 4 && player.inventoryMenu.getSlot(48).item.count == 4 &&
            player.inventoryMenu.carried.isEmpty, "drag distributed without duplication")
        ShulkerAccess.close(player, token)
        check(player.inventory.getItem(9).getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).getStackInSlot(1).count == 4,
            "drag written to source component")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun interruptedNativeDragCannotConsumeNextPlayerClick(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(9, box(2))
        player.inventory.setItem(10, ItemStack(Items.APPLE, 4))
        val token = ShulkerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 8)
        check(ShulkerAccess.click(player, token, -999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT),
            "drag begun through token")
        check(ShulkerAccess.click(player, token, 47, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT),
            "one box slot enrolled")
        ShulkerAccess.close(player, token)
        player.inventoryMenu.clicked(10, 0, ClickType.PICKUP, player)
        check(player.inventoryMenu.carried.`is`(Items.APPLE) && player.inventoryMenu.carried.count == 4 &&
            player.inventory.getItem(10).`is`(Items.CARROT) && player.inventory.getItem(10).count == 8,
            "first player click after an interrupted drag must work; cursor cannot be swallowed")
        check(appleCount(player.inventory.getItem(9)) == 2, "old box unchanged")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun closingInventoryReturnsCursorAndPreservesBoxContents(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(9, box(3))
        val token = ShulkerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        check(ShulkerAccess.click(player, token, 47, 1, ClickType.PICKUP), "right-click deposits one carrot")
        check(player.inventoryMenu.carried.count == 1, "single cursor remainder")
        player.doCloseContainer()
        check(ShulkerAccess.token(player) == 0L && !ShulkerAccess.click(player, token, 47, 0, ClickType.PICKUP),
            "closing entire menu invalidates old session")
        check(player.inventory.getItem(9).getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
            .getStackInSlot(1).count == 1, "box contains exactly one deposited carrot")
        check((0..35).sumOf { i -> if (player.inventory.getItem(i).`is`(Items.CARROT))
            player.inventory.getItem(i).count else 0 } == 1, "vanilla close returns remaining cursor once")
        check(ShulkerAccess.open(player, 9) > token && player.inventoryMenu.getSlot(47).item.count == 1,
            "explicit reopen reads committed contents")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun spectatorCannotOpenOrKeepATokenedClick(helper: GameTestHelper) {
        val player = gameModePlayer(helper)
        val source = box(4)
        player.inventory.setItem(9, source)
        check(player.setGameMode(GameType.SPECTATOR) && player.isSpectator, "test player really is spectator")
        val denied = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(9, 1))
        check(denied.token == 0L && denied.status == 4 && ShulkerAccess.open(player, 9) == 0L,
            "spectator request must not open carried inventory")
        check(player.inventory.getItem(9) === source && appleCount(source) == 4, "denial does not write source")
        check(player.setGameMode(GameType.SURVIVAL), "survival player")
        val token = ShulkerAccess.open(player, 9)
        check(token != 0L, "survival player can open")
        check(player.setGameMode(GameType.SPECTATOR), "game mode switched while access active")
        check(!ShulkerAccess.click(player, token, 46, 0, ClickType.PICKUP), "spectator cannot use old token")
        check(!ShulkerAccess.click(player, token + 1, 46, 0, ClickType.PICKUP), "forged token cannot manipulate menu")
        check(ShulkerAccess.token(player) == 0L && player.inventoryMenu.carried.isEmpty && appleCount(source) == 4,
            "spectator invalidation preserves box and cursor")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun lootBearingSourceIsDeniedAndVanillaPlacementStillGeneratesLootOnce(helper: GameTestHelper) {
        val player = gameModePlayer(helper)
        val source = ItemStack(Items.SHULKER_BOX).apply {
            set(DataComponents.CONTAINER_LOOT, SeededContainerLoot(BuiltInLootTables.SIMPLE_DUNGEON, 19L))
        }
        player.inventory.selected = 0
        player.inventory.setItem(0, source)
        val response = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(0, 1))
        check(response.token == 0L && response.status == 6 && source.has(DataComponents.CONTAINER_LOOT) &&
            source.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).nonEmptyStream().count() == 0L,
            "unmaterialized loot must have an explicit refusal, not be treated as an empty box")
        check(!ShulkerAccess.click(player, 1L, 46, 0, ClickType.PICKUP), "no tokened click on denied source")
        val mixed = box(2).apply { set(DataComponents.CONTAINER_LOOT, SeededContainerLoot(BuiltInLootTables.SIMPLE_DUNGEON, 19L)) }
        player.inventory.setItem(9, mixed)
        val mixedResponse = ShulkerPackets.openOnServer(player, ShulkerPackets.Open(9, 2))
        check(mixedResponse.status == 6 && mixedResponse.token == 0L && mixed.has(DataComponents.CONTAINER_LOOT) &&
            appleCount(mixed) == 2, "dual CONTAINER and CONTAINER_LOOT source must not be rewritten")
        val support = helper.absolutePos(BlockPos(0, 0, 0))
        helper.level.setBlock(support, Blocks.STONE.defaultBlockState(), 3)
        player.moveTo(helper.absolutePos(BlockPos(5, 0, 0)).center, 0f, 0f)
        val hit = BlockHitResult(Vec3.atCenterOf(support), Direction.UP, support, false)
        val result = (Items.SHULKER_BOX as BlockItem).place(BlockPlaceContext(UseOnContext(player, InteractionHand.MAIN_HAND, hit)))
        check(result.consumesAction(), "vanilla BlockItem.place succeeded")
        val placed = helper.level.getBlockEntity(support.above()) as? ShulkerBoxBlockEntity
        check(placed != null && placed.lootTable == BuiltInLootTables.SIMPLE_DUNGEON,
            "placed source retains original unmaterialized loot table")
        val first = (0 until 27).sumOf { placed!!.getItem(it).count }
        check(first > 0 && placed!!.lootTable == null, "native first access materializes loot exactly once")
        val second = (0 until 27).sumOf { placed!!.getItem(it).count }
        check(second == first && player.inventoryMenu.carried.isEmpty, "repeated access cannot generate a second loot set")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun staleClickAfterMenuSwitchDoesNotTouchBoxOrCursor(helper: GameTestHelper) {
        val player = gameModePlayer(helper)
        val box = box(3)
        player.inventory.setItem(9, box)
        val token = ShulkerAccess.open(player, 9)
        check(token != 0L, "open in owning inventory menu")
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        player.containerMenu = ShulkerBoxMenu(1, player.inventory, SimpleContainer(27))
        check(!ShulkerAccess.click(player, token, 46, 0, ClickType.PICKUP), "other active menu denies old request")
        check(ShulkerAccess.token(player) == 0L && appleCount(box) == 3 &&
            player.inventoryMenu.carried.`is`(Items.CARROT) && player.inventoryMenu.carried.count == 2,
            "menu switch invalidation preserves source and cursor")
        player.containerMenu = player.inventoryMenu
        helper.succeed()
    }
}

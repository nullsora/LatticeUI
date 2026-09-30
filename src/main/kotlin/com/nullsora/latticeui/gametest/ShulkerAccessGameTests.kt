package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.client.CreativeInventorySlotSelection
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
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
import net.minecraft.world.inventory.ContainerSynchronizer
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
    private fun clickWithOnlyToken(player: ServerPlayer, token: Long, slot: Int, button: Int, type: ClickType): Boolean =
        CarriedContainerAccess.click(player, listOf(token), slot, button, type)

    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    @Suppress("removal")
    private fun player(helper: GameTestHelper): ServerPlayer = helper.makeMockServerPlayerInLevel().also {
        it.setGameMode(GameType.SURVIVAL)
    }

    /** Unlike GameTestHelper.makeMockServerPlayerInLevel, this has real spectator rules. */
    private fun gameModePlayer(helper: GameTestHelper): ServerPlayer {
        val cookie = CommonListenerCookie.createInitial(GameProfile(UUID.randomUUID(), "lattice-test"), false)
        val player = ServerPlayer(helper.level.server, helper.level, cookie.gameProfile(), cookie.clientInformation())
        val connection = Connection(PacketFlow.SERVERBOUND)
        EmbeddedChannel(connection)
        helper.level.server.playerList.placeNewPlayer(connection, player, cookie)
        player.setGameMode(GameType.SURVIVAL)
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
    fun creativeInventoryTabAfterClosingCarriedBoxKeepsOneHoveredPlayerSlotPerHotbarCell(helper: GameTestHelper) {
        val player = player(helper)
        val menu = player.inventoryMenu
        player.inventory.setItem(9, box(2))
        player.inventory.setItem(5, ItemStack(Items.DIAMOND, 1))
        check(menu.slots.size == 46 && CreativeInventorySlotSelection.slotCountForInventoryTab(menu, 46) == 46,
            "unexpanded vanilla inventory keeps its 46 native slots")
        val token = CarriedContainerAccess.open(player, 9)
        check(token > 0L && menu.slots.size == 1018, "real InventoryMenu has a stable bank for every direct source after open")
        check(CreativeInventorySlotSelection.slotCountForInventoryTab(menu, 1018) == 46,
            "opened authorized menu must not yield duplicate creative hotbar wrappers")
        CarriedContainerAccess.close(player, token)
        check(menu.slots.size == 1018 && (46..1017).all { menu.getSlot(it).item.isEmpty },
            "closing removes contents, not stable menu slot indices")

        // Vanilla CreativeModeInventoryScreen.selectTab(INVENTORY) wraps every slot up to this
        // count, then projects k >= 36 (except offhand 45) to y=112, x=9+(k-9)%9*18.
        val selectedCount = CreativeInventorySlotSelection.slotCountForInventoryTab(menu, menu.slots.size)
        val hotbar = (0 until selectedCount).filter { it >= 36 && it != 45 }
            .groupBy { 9 + (it - 9) % 9 * 18 to 112 }
        check(hotbar.size == 9 && hotbar.values.all { it.size == 1 } &&
            hotbar.values.flatten() == (36..44).toList(),
            "creative hotbar must wrap exactly its nine original player slots, never the empty bank pool")
        check(hotbar.getValue(9 + (41 - 9) % 9 * 18 to 112).single() == 41 &&
            menu.getSlot(41).item.`is`(Items.DIAMOND),
            "item-hover candidate keeps the real stack for the vanilla name tooltip")
        val otherMenu = ShulkerBoxMenu(2, player.inventory)
        check(CreativeInventorySlotSelection.slotCountForInventoryTab(otherMenu, otherMenu.slots.size) == otherMenu.slots.size,
            "the inventory-tab filter must leave non-inventory container menus unchanged")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun switchingFromSurvivalToCreativeEndsBoxAccessWithoutChangingCursor(helper: GameTestHelper) {
        val player = gameModePlayer(helper)
        check(player.gameMode.isSurvival, "survival before access")
        val source = box(3)
        player.inventory.setItem(9, source)
        val token = CarriedContainerAccess.open(player, 9)
        check(token > 0L && player.inventoryMenu.slots.size == 1018, "opened in survival")
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        check(player.setGameMode(GameType.CREATIVE), "switched to creative")
        CarriedContainerAccess.check(player)
        check(CarriedContainerAccess.accesses(player).isEmpty() && !clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP),
            "creative transition revokes the old token")
        check(player.inventoryMenu.carried.`is`(Items.CARROT) && player.inventoryMenu.carried.count == 2 &&
            appleCount(source) == 3, "transition leaves the cursor and the source intact")
        check(CarriedContainerAccess.open(player, 9) == 0L, "creative cannot reopen carried inventory")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun networkOpenWaitsForClientReadyBeforeAttachingAnyContents(helper: GameTestHelper) {
        val player = gameModePlayer(helper)
        val box = box(5)
        player.inventory.setItem(9, box)
        val response = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
        check(response.status == 0 && response.token > 0, "server prepares a pending authorization")
        check(player.inventoryMenu.slots.size == 46, "no extended menu snapshot can exist before Ready")
        check(!clickWithOnlyToken(player, response.token, 9, 0, ClickType.PICKUP),
            "even base slot tokened clicks must wait for Ready")
        check(player.inventoryMenu.carried.isEmpty && player.inventory.getItem(9) === box && appleCount(box) == 5,
            "pending authorization does not touch cursor or item contents")
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(response.token + 1)),
            "forged Ready cannot extend menu or load contents")
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(response.token)) &&
            player.inventoryMenu.slots.size == 1018 && player.inventoryMenu.getSlot(46).item.count == 5,
            "matching Ready activates real contents before full sync")
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(response.token)),
            "duplicate Ready cannot replay the snapshot")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun closeOrInvalidatePendingNeverAttachesSlotsOrLosesCursor(helper: GameTestHelper) {
        val player = gameModePlayer(helper)
        val source = box(6)
        player.inventory.setItem(9, source)
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
        check(pending.token > 0 && player.inventoryMenu.slots.size == 46, "pending menu still native")
        player.inventoryMenu.broadcastFullState() // vanilla's mismatched state-id path before Ready
        check(player.inventoryMenu.slots.size == 46, "a pre-Ready resync cannot include an appended slot")
        CarriedContainerAccess.close(player, pending.token)
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)) &&
            player.inventoryMenu.slots.size == 46 && appleCount(source) == 6 &&
            player.inventoryMenu.carried.count == 2, "late Ready after Close cannot attach or lose cursor")
        val again = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 2))
        check(again.token > pending.token, "new request gets a distinct token")
        player.inventory.setItem(9, box(8)) // external replacement invalidates pending access
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(again.token)) &&
            player.inventoryMenu.slots.size == 46 && appleCount(source) == 6 &&
            player.inventoryMenu.carried.count == 2, "source loss before Ready cannot write or send appended contents")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun reopenedMenuRedactsVanillaFullSnapshotsUntilNextReady(helper: GameTestHelper) {
        val player = gameModePlayer(helper)
        player.inventory.setItem(9, box(4))
        val opened = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.token)), "first authorized Ready")
        CarriedContainerAccess.close(player, opened.token)
        check(player.inventoryMenu.slots.size == 1018, "expanded slot table remains stable")

        // Observe real menu synchronization at its outward vanilla boundary without mocking a player or inventory.
        val sentSnapshots = mutableListOf<Int>()
        val extraContents = mutableListOf<Boolean>()
        player.inventoryMenu.setSynchronizer(object : ContainerSynchronizer {
            override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                sentSnapshots.add(items.size)
                extraContents.add(items.drop(46).any { !it.isEmpty })
            }
            override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) = Unit
            override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
            override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
        })
        check(sentSnapshots.last() == 1018 && !extraContents.last(), "confirmed table may send empty bank placeholders")
        val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 2))
        check(pending.token > opened.token && player.inventoryMenu.getSlot(46).item.isEmpty, "reopen is pending")
        player.inventoryMenu.broadcastFullState() // e.g. forged vanilla click with old state-id
        check(sentSnapshots.last() == 1018 && !extraContents.last(), "pending wrapper redacts contents without changing confirmed table")
        check(!clickWithOnlyToken(player, opened.token, 46, 0, ClickType.PICKUP), "old Click denied")
        player.inventoryMenu.broadcastFullState() // rejected Click resync must also be safe
        check(sentSnapshots.last() == 1018 && !extraContents.last(), "old Click resync cannot emit pending contents")
        CarriedContainerAccess.close(player, pending.token)
        player.inventoryMenu.broadcastFullState()
        check(sentSnapshots.last() == 1018 && !extraContents.last(), "failed pending Close continues hiding contents")
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)) &&
            sentSnapshots.last() == 1018 && !extraContents.last(), "late Ready does not reveal contents")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun unopenedAndDeniedInventoryMenusKeepExactlyTheirVanillaSlots(helper: GameTestHelper) {
        val player = player(helper)
        val menu = player.inventoryMenu
        check(menu === player.containerMenu && menu.slots.size == 46, "new InventoryMenu must have exactly 46 slots")
        player.inventory.setItem(9, ItemStack(Items.CARROT, 3))
        val denied = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
        check(denied.token == 0L && menu.slots.size == 46, "invalid source cannot extend the menu")
        player.inventory.setItem(40, box(1))
        check(CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(40, 2)).token == 0L &&
            menu.slots.size == 46, "offhand source cannot extend the menu")
        menu.clicked(9, 0, ClickType.PICKUP, player)
        check(menu.carried.`is`(Items.CARROT) && menu.carried.count == 3 &&
            player.inventory.getItem(9).isEmpty && menu.slots.size == 46,
            "ordinary vanilla click must still work without a shulker session")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun authorizedSlotsAreLazyStableAndIsolatedPerPlayer(helper: GameTestHelper) {
        val first = player(helper)
        val second = player(helper)
        val firstBox = box(4)
        val secondBox = box(7)
        first.inventory.setItem(9, firstBox)
        second.inventory.setItem(9, secondBox)
        val menu = first.inventoryMenu
        check(menu.slots.size == 46 && second.inventoryMenu.slots.size == 46,
            "both menus start with native slots only")
        val response = CarriedContainerPackets.openOnServer(first, CarriedContainerPackets.Open(9, 1))
        check(response.token > 0 && response.status == 0 && menu === first.containerMenu &&
            menu.slots.size == 46 && second.inventoryMenu.slots.size == 46,
            "pending access changes neither player's slot table")
        check(CarriedContainerPackets.readyOnServer(first, CarriedContainerPackets.Ready(response.token)) &&
            menu.slots.size == 1018 && second.inventoryMenu.slots.size == 46,
            "only ready player's existing menu grows")
        check((46..72).all { !menu.getSlot(it).mayPlace(ItemStack(Items.SHULKER_BOX)) &&
            menu.getSlot(it).mayPlace(ItemStack(Items.APPLE)) }, "appended slots retain vanilla shulker placement rules")
        check(menu.getSlot(46).item.count == 4 && menu.getSlot(9).item === firstBox &&
            menu.getSlot(0) is net.minecraft.world.inventory.ResultSlot,
            "box and native crafting/player slots remain on one menu")
        menu.carried = ItemStack(Items.CARROT, 3)
        check(clickWithOnlyToken(first, response.token, 47, 0, ClickType.PICKUP) &&
            menu.getSlot(47).item.count == 3 && menu.carried.isEmpty &&
            firstBox.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).getStackInSlot(1).count == 3 &&
            appleCount(secondBox) == 7, "only authorized source is written")
        val secondPending = CarriedContainerPackets.openOnServer(second, CarriedContainerPackets.Open(9, 1))
        check(secondPending.token > 0 && second.inventoryMenu.slots.size == 46 &&
            first.inventoryMenu.slots.size == 1018, "second player's pending state does not alter first player's ready menu")
        check(!CarriedContainerPackets.readyOnServer(second, CarriedContainerPackets.Ready(response.token)) &&
            CarriedContainerPackets.readyOnServer(second, CarriedContainerPackets.Ready(secondPending.token)) &&
            second.inventoryMenu.slots.size == 1018, "second player independently opens their own box")
        CarriedContainerAccess.close(first, response.token)
        check(menu.slots.size == 1018 && (46..1017).all { menu.getSlot(it).item.isEmpty } &&
            second.inventoryMenu.getSlot(46).item.count == 7,
            "closed menu keeps stable indices but no live contents; other player unaffected")
        check(!clickWithOnlyToken(first, response.token, 46, 0, ClickType.PICKUP), "old click cannot access closed slots")
        val reopened = CarriedContainerPackets.openOnServer(first, CarriedContainerPackets.Open(9, 2))
        check(reopened.token > response.token && menu.slots.size == 1018 && menu.getSlot(47).item.isEmpty,
            "reopening is pending without exposing old contents")
        check(CarriedContainerPackets.readyOnServer(first, CarriedContainerPackets.Ready(reopened.token)) &&
            menu.slots.size == 1018 && menu.getSlot(47).item.count == 3,
            "Ready is idempotent and reads committed contents")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun preparingClientShapedMenuBeforeFullContentsAvoidsMissingSlots(helper: GameTestHelper) {
        // The real InventoryMenu's vanilla initializeContents path, not a simulated slot list.
        // GameTest is server-side; packet ordering is verified by the State -> broadcastFullState call site.
        val menu = gameModePlayer(helper).inventoryMenu
        check(menu.slots.size == 46, "a fresh menu has native slots only")
        check(CarriedContainerAccess.ensureSlots(menu) && CarriedContainerAccess.ensureSlots(menu) && menu.slots.size == 1018,
            "confirmed State prepares the full direct-source slot table once")
        val contents = MutableList(1018) { ItemStack.EMPTY }
        contents[46] = ItemStack(Items.APPLE, 2)
        contents[73] = ItemStack(Items.DIAMOND, 4)
        contents[1017] = ItemStack(Items.EMERALD, 5)
        menu.initializeContents(1, contents, ItemStack(Items.CARROT, 3))
        check(menu.getSlot(46).item.count == 2 && menu.getSlot(73).item.count == 4 && menu.getSlot(1017).item.count == 5 && menu.carried.count == 3,
            "vanilla full snapshot writes every bank's stable addresses without losing the cursor")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun realContentsAndCursorSurviveCloseAndReopen(helper: GameTestHelper) {
        val player = player(helper)
        val source = box(5)
        player.inventory.setItem(9, source)
        val token = CarriedContainerAccess.open(player, 9)
        check(token > 0, "direct main inventory shulker accepted")
        check(CarriedContainerAccess.open(player, 9) == 0L, "second access rejected")
        check(clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP), "box pickup accepted")
        check(player.inventoryMenu.carried.isEmpty.not() && player.inventoryMenu.carried.count == 5, "shared menu cursor")
        CarriedContainerAccess.close(player, token)
        check(player.inventoryMenu.carried.count == 5, "module close must not return cursor")
        val second = CarriedContainerAccess.open(player, 9)
        check(second > token, "reopen has a new generation")
        check(!clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP), "old request rejected")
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
            val token = CarriedContainerAccess.open(player, source)
            check(token > 0, "access established")
            when (action) {
                0 -> player.inventoryMenu.clicked(slot, 0, ClickType.PICKUP, player)
                1 -> player.inventoryMenu.clicked(slot, 0, ClickType.QUICK_MOVE, player)
                2 -> player.inventoryMenu.clicked(9, 0, ClickType.SWAP, player)
                else -> player.inventoryMenu.clicked(slot, 1, ClickType.THROW, player)
            }
            check(CarriedContainerAccess.accesses(player).isEmpty(), "access ended before source moves")
            check(!clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP), "stale box click rejected")
            when (action) {
                0 -> check(appleCount(player.inventoryMenu.carried) == 7, "mouse cursor contains intact box")
                1 -> check((0..35).sumOf { i -> if (CarriedContainerAccess.isShulker(player.inventory.getItem(i)))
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
        check(CarriedContainerAccess.open(player, 40) == 0L, "offhand denied")
        player.inventory.setItem(9, box(2))
        val token = CarriedContainerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.SHULKER_BOX)
        check(clickWithOnlyToken(player, token, 47, 0, ClickType.PICKUP), "invalid placement processed")
        check(player.inventoryMenu.getSlot(47).item.isEmpty && player.inventoryMenu.carried.`is`(Items.SHULKER_BOX),
            "cannot put shulker inside shulker")
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 3)
        check(clickWithOnlyToken(player, token, 47, 0, ClickType.PICKUP), "ordinary placement")
        check(player.inventory.getItem(9).getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).getStackInSlot(1).count == 3,
            "placement written to real source immediately")
        check(clickWithOnlyToken(player, token, 47, 0, ClickType.QUICK_MOVE), "shift out")
        check((0..35).sumOf { i -> if (player.inventory.getItem(i).`is`(Items.CARROT))
            player.inventory.getItem(i).count else 0 } == 3, "shift returns only to player inventory")
        check(player.inventoryMenu.getSlot(47).item.isEmpty && player.inventoryMenu.carried.isEmpty,
            "shift emptied box without changing cursor")
        CarriedContainerAccess.close(player, token)
        check(CarriedContainerAccess.open(player, 9) > token && appleCount(player.inventory.getItem(9)) == 2,
            "reopen reads original box")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun externalReplacementAndMenuCloseDoNotWriteOldSource(helper: GameTestHelper) {
        val player = player(helper)
        val original = box(4)
        player.inventory.setItem(9, original)
        val token = CarriedContainerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        player.inventory.setItem(9, box(6))
        check(CarriedContainerAccess.accesses(player).isEmpty() && !clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP),
            "external replacement invalidated old request")
        check(appleCount(original) == 4 && appleCount(player.inventory.getItem(9)) == 6, "no stale writeback")
        player.doCloseContainer()
        check((0..35).sumOf { i -> if (player.inventory.getItem(i).`is`(Items.CARROT))
            player.inventory.getItem(i).count else 0 } == 2, "vanilla close returns cursor once")
        player.inventory.setItem(9, original)
        val next = CarriedContainerAccess.open(player, 9)
        check(next > token, "explicit reopen after replacement")
        val extracted = player.inventory.removeItem(9, 1)
        check(CarriedContainerAccess.accesses(player).isEmpty() && !clickWithOnlyToken(player, next, 46, 0, ClickType.PICKUP),
            "external extraction closes access before removal")
        check(appleCount(extracted) == 4, "removed box contents intact")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun tokenRequiredForDragAndCursorIsPreserved(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(9, box(6))
        val token = CarriedContainerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 8)
        player.inventoryMenu.clicked(47, 0, ClickType.PICKUP, player)
        check(player.inventoryMenu.getSlot(47).item.isEmpty && player.inventoryMenu.carried.count == 8,
            "unversioned click cannot manipulate box")
        check(!clickWithOnlyToken(player, token - 1, 47, 0, ClickType.PICKUP) &&
            !clickWithOnlyToken(player, token, -999, 0, ClickType.SWAP), "stale or malformed requests denied")
        fun drag(slot: Int, phase: Int) = clickWithOnlyToken(player, token, slot,
            AbstractContainerMenu.getQuickcraftMask(phase, 0), ClickType.QUICK_CRAFT)
        check(drag(-999, 0) && drag(47, 1) && drag(48, 1) && drag(-999, 2), "native drag protocol")
        check(player.inventoryMenu.getSlot(47).item.count == 4 && player.inventoryMenu.getSlot(48).item.count == 4 &&
            player.inventoryMenu.carried.isEmpty, "drag distributed without duplication")
        CarriedContainerAccess.close(player, token)
        check(player.inventory.getItem(9).getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).getStackInSlot(1).count == 4,
            "drag written to source component")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun interruptedNativeDragCannotConsumeNextPlayerClick(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(9, box(2))
        player.inventory.setItem(10, ItemStack(Items.APPLE, 4))
        val token = CarriedContainerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 8)
        check(clickWithOnlyToken(player, token, -999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT),
            "drag begun through token")
        check(clickWithOnlyToken(player, token, 47, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT),
            "one box slot enrolled")
        CarriedContainerAccess.close(player, token)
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
        val token = CarriedContainerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        check(clickWithOnlyToken(player, token, 47, 1, ClickType.PICKUP), "right-click deposits one carrot")
        check(player.inventoryMenu.carried.count == 1, "single cursor remainder")
        player.doCloseContainer()
        check(CarriedContainerAccess.accesses(player).isEmpty() && !clickWithOnlyToken(player, token, 47, 0, ClickType.PICKUP),
            "closing entire menu invalidates old session")
        check(player.inventory.getItem(9).getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
            .getStackInSlot(1).count == 1, "box contains exactly one deposited carrot")
        check((0..35).sumOf { i -> if (player.inventory.getItem(i).`is`(Items.CARROT))
            player.inventory.getItem(i).count else 0 } == 1, "vanilla close returns remaining cursor once")
        check(CarriedContainerAccess.open(player, 9) > token && player.inventoryMenu.getSlot(47).item.count == 1,
            "explicit reopen reads committed contents")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun spectatorCannotOpenOrKeepATokenedClick(helper: GameTestHelper) {
        val player = gameModePlayer(helper)
        val source = box(4)
        player.inventory.setItem(9, source)
        check(player.setGameMode(GameType.SPECTATOR) && player.isSpectator, "test player really is spectator")
        val denied = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
        check(denied.token == 0L && denied.status == 4 && CarriedContainerAccess.open(player, 9) == 0L,
            "spectator request must not open carried inventory")
        check(player.inventoryMenu.slots.size == 46, "spectator denial leaves native menu untouched")
        check(player.inventory.getItem(9) === source && appleCount(source) == 4, "denial does not write source")
        check(player.setGameMode(GameType.SURVIVAL), "survival player")
        val token = CarriedContainerAccess.open(player, 9)
        check(token != 0L, "survival player can open")
        check(player.setGameMode(GameType.SPECTATOR), "game mode switched while access active")
        check(!clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP), "spectator cannot use old token")
        check(!clickWithOnlyToken(player, token + 1, 46, 0, ClickType.PICKUP), "forged token cannot manipulate menu")
        check(CarriedContainerAccess.accesses(player).isEmpty() && player.inventoryMenu.carried.isEmpty && appleCount(source) == 4,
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
        val response = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(0, 1))
        check(response.token == 0L && response.status == 6 && source.has(DataComponents.CONTAINER_LOOT) &&
            source.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).nonEmptyStream().count() == 0L,
            "unmaterialized loot must have an explicit refusal, not be treated as an empty box")
        check(player.inventoryMenu.slots.size == 46, "loot denial leaves native menu untouched")
        check(!clickWithOnlyToken(player, 1L, 46, 0, ClickType.PICKUP), "no tokened click on denied source")
        val mixed = box(2).apply { set(DataComponents.CONTAINER_LOOT, SeededContainerLoot(BuiltInLootTables.SIMPLE_DUNGEON, 19L)) }
        player.inventory.setItem(9, mixed)
        val mixedResponse = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 2))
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
        val token = CarriedContainerAccess.open(player, 9)
        check(token != 0L, "open in owning inventory menu")
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        player.containerMenu = ShulkerBoxMenu(1, player.inventory, SimpleContainer(27))
        check(!clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP), "other active menu denies old request")
        check(CarriedContainerAccess.accesses(player).isEmpty() && appleCount(box) == 3 &&
            player.inventoryMenu.carried.`is`(Items.CARROT) && player.inventoryMenu.carried.count == 2,
            "menu switch invalidation preserves source and cursor")
        player.containerMenu = player.inventoryMenu
        helper.succeed()
    }
}

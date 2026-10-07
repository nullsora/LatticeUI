package com.nullsora.latticeui.gametest

import com.mojang.authlib.GameProfile
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.server.CarriedContainerPackets
import io.netty.channel.embedded.EmbeddedChannel
import net.minecraft.core.BlockPos
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.FurnaceMenu
import net.minecraft.world.inventory.FurnaceFuelSlot
import net.minecraft.world.inventory.FurnaceResultSlot
import net.minecraft.world.inventory.SimpleContainerData
import net.minecraft.world.inventory.Slot
import net.minecraft.world.inventory.BlastFurnaceMenu
import com.nullsora.latticeui.mixin.MenuSlotAccess
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.SeededContainerLoot
import net.minecraft.world.item.crafting.RecipeType
import net.minecraft.world.item.crafting.SingleRecipeInput
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.FurnaceBlockEntity
import net.minecraft.world.level.storage.loot.BuiltInLootTables
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import java.util.UUID
import java.util.function.Consumer

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object SharedOverlayContainerGameTests {
    private fun item(menu: AbstractContainerMenu, index: Int): ItemStack = CarriedContainerAccess.interactionSlot(menu, index)?.item ?: ItemStack.EMPTY
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun withPlayer(helper: GameTestHelper, test: (ServerPlayer) -> Unit) {
        val cookie = CommonListenerCookie.createInitial(GameProfile(UUID.randomUUID(), "shared-test"), false)
        val player = ServerPlayer(helper.level.server, helper.level, cookie.gameProfile(), cookie.clientInformation())
        val channel = EmbeddedChannel(Connection(PacketFlow.SERVERBOUND))
        helper.level.server.playerList.placeNewPlayer(channel.pipeline().get(Connection::class.java), player, cookie)
        player.setGameMode(GameType.SURVIVAL)
        player.moveTo(helper.absolutePos(BlockPos.ZERO), 0f, 0f)
        try { test(player) } finally {
            player.closeContainer()
            helper.level.server.playerList.remove(player)
            channel.finishAndReleaseAll()
        }
    }

    private fun withFurnace(helper: GameTestHelper, test: (ServerPlayer, FurnaceMenu, SimpleContainer) -> Unit) =
        withPlayer(helper) { player ->
            val furnace = SimpleContainer(3)
            val menu = FurnaceMenu(7, player.inventory, furnace, SimpleContainerData(4))
            player.containerMenu = menu
            test(player, menu, furnace)
        }

    private fun box(vararg contents: Pair<Int, ItemStack>): ItemStack = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        contents.forEach { (index, stack) -> items[index] = stack }
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }

    private fun open(player: ServerPlayer, source: Int, requestId: Long): CarriedContainerPackets.State =
        CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, requestId, player.containerMenu.containerId)).also {
            check(it.status == 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)),
                "supported native host authorizes direct source $source and Ready")
        }

    private fun click(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int = 0, type: ClickType = ClickType.PICKUP) {
        check(CarriedContainerAccess.click(player, tokens, slot, button, type, player.containerMenu.containerId), "$type at $slot")
    }

    private class Capture : ContainerSynchronizer {
        val snapshots = mutableListOf<List<ItemStack>>()
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            snapshots.add(items.map { it.copy() })
        }
        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) = Unit
        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun nativeFurnaceKeepsAllOriginalSlotsAndTransfersThroughItsOnlyCursor(helper: GameTestHelper) {
        withFurnace(helper) { player, menu, furnace ->
            player.inventory.setItem(9, box())
            player.inventory.setItem(10, ItemStack(Items.ENDER_CHEST))
            furnace.setItem(0, ItemStack(Items.RAW_IRON, 7))
            val native = menu.slots.toList()
            val coordinates = native.map { it.x to it.y }
            val opened = listOf(open(player, 9, 1), open(player, 10, 2))
            val tokens = opened.map { it.token }
            check(menu.slots.size == 39 && CarriedContainerAccess.externalSlots(menu).size == 54 && native.indices.all {
                menu.getSlot(it) === native[it] && menu.getSlot(it).index == it &&
                    (menu.getSlot(it).x to menu.getSlot(it).y) == coordinates[it]
            }, "39 original furnace slots, including fuel/result special Slots, retain object, index and coordinates")
            click(player, tokens, 0)
            click(player, tokens, 39, 1)
            click(player, tokens, 66)
            click(player, tokens, 66)
            click(player, tokens, 5)
            click(player, tokens, 39)
            click(player, tokens, 0)
            check(menu.carried.isEmpty && player.inventoryMenu.carried.isEmpty && furnace.getItem(0).count == 1 &&
                player.inventory.getItem(11).count == 6 && player.enderChestInventory.getItem(0).isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER) == ItemContainerContents.EMPTY &&
                CarriedContainerAccess.accesses(player).size == 2,
                "seven raw iron move furnace -> shulker/real ender/player -> furnace without another cursor or item copy")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun everyNativeChestSizeAndFurnaceAcceptThirtyFiveBoxesPlusOneEnderWithOneReadyTable(helper: GameTestHelper) {
        val hosts: List<(ServerPlayer) -> AbstractContainerMenu> = listOf(
            { ChestMenu.oneRow(7, it.inventory) }, { ChestMenu.twoRows(7, it.inventory) },
            { ChestMenu.threeRows(7, it.inventory) }, { ChestMenu.fourRows(7, it.inventory) },
            { ChestMenu.fiveRows(7, it.inventory) }, { ChestMenu.sixRows(7, it.inventory) },
            { FurnaceMenu(7, it.inventory) })
        val expectedLengths = listOf(45, 54, 63, 72, 81, 90, 39)
        hosts.forEachIndexed { hostIndex, create -> withPlayer(helper) { player ->
            val menu = create(player); player.containerMenu = menu
            val original = menu.slots.toList()
            val coordinates = original.map { it.x to it.y }
            for (source in 0..34) player.inventory.setItem(source, box(0 to ItemStack(Items.DIAMOND, source + 1)))
            player.inventory.setItem(35, ItemStack(Items.ENDER_CHEST))
            player.enderChestInventory.setItem(0, ItemStack(Items.EMERALD, 8))
            val capture = Capture(); menu.setSynchronizer(capture); capture.snapshots.clear()
            val pending = (0..35).map { source ->
                CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, source.toLong() + 1, 7)).also {
                    check(it.status == 0 && it.token > 0 && it.bankId == source, "every direct source, including bank35 ender, is independently pending")
                }
            }
            check(menu.slots.size == original.size && capture.snapshots.isEmpty(), "36 Open requests do not append or expose a table before Ready")
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.first().token)) &&
                capture.snapshots.size == 1 && capture.snapshots.single().size == expectedLengths[hostIndex] &&
                com.nullsora.latticeui.server.sharedOverlaySnapshot(player).banks.single().items[0].count == 1 && CarriedContainerAccess.externalSlots(menu).size == 27,
                "one Ready synchronizes the complete stable mirror table while redacting all 35 non-Ready banks")
            pending.drop(1).forEach { check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)), "remaining source Ready") }
            check(player.containerMenu === menu && menu.slots.size == expectedLengths[hostIndex] && original.indices.all {
                menu.getSlot(it) === original[it] && menu.getSlot(it).index == it && (menu.getSlot(it).x to menu.getSlot(it).y) == coordinates[it]
            }, "all supported native host objects and Slot coordinates survive full direct-source capacity")
            val tokens = pending.map { it.token }
            val lastBoxSlot = original.size + 34 * 27
            click(player, tokens, lastBoxSlot)
            click(player, tokens, original.size + 35 * 27 + 1)
            check(player.inventory.getItem(34).get(DataComponents.CONTAINER) == ItemContainerContents.EMPTY &&
                player.enderChestInventory.getItem(1).`is`(Items.DIAMOND) && player.enderChestInventory.getItem(1).count == 35 &&
                menu.carried.isEmpty && CarriedContainerAccess.accesses(player).size == 36,
                "high bank IDs transfer actual contents into the player's unique real ender inventory")
            player.closeContainer()
            check(CarriedContainerAccess.externalSlots(menu).isEmpty() &&
                player.enderChestInventory.getItem(1).count == 35 && menu.carried.isEmpty,
                "native close revokes all 36 banks on every supported host without clearing the real ender inventory")
        } }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun furnaceFuelOutputRulesAwardsAndOriginalShiftRoutesSurviveRealOverlayTransfers(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            helper.setBlock(BlockPos.ZERO, Blocks.FURNACE)
            val furnace = helper.getBlockEntity(BlockPos.ZERO) as FurnaceBlockEntity
            val menu = furnace.createMenu(7, player.inventory, player) as FurnaceMenu
            player.containerMenu = menu
            player.inventory.setItem(9, box(0 to ItemStack(Items.RAW_IRON, 5)))
            player.inventory.setItem(10, ItemStack(Items.ENDER_CHEST))
            player.enderChestInventory.setItem(0, ItemStack(Items.COAL, 4))
            furnace.setItem(0, ItemStack(Items.RAW_IRON, 7))
            furnace.setItem(1, ItemStack(Items.COAL, 3))
            furnace.setItem(2, ItemStack(Items.IRON_INGOT, 4))
            val recipe = helper.level.recipeManager.getRecipeFor(RecipeType.SMELTING, SingleRecipeInput(ItemStack(Items.RAW_IRON)), helper.level).orElseThrow()
            furnace.setRecipeUsed(recipe)
            val tokens = listOf(open(player, 9, 1).token, open(player, 10, 2).token)
            val smelted = mutableListOf<ItemStack>()
            val callback = Consumer<PlayerEvent.ItemSmeltedEvent> { event -> if (event.entity === player) smelted.add(event.smelting.copy()) }
            NeoForge.EVENT_BUS.addListener(callback)
            try {
                menu.carried = ItemStack(Items.RED_SHULKER_BOX)
                click(player, tokens, 40)
                check(item(menu, 40).isEmpty && menu.carried.`is`(Items.RED_SHULKER_BOX), "real shulker bank refuses nested shulkers")
                click(player, tokens, 67)
                check(menu.carried.isEmpty && player.enderChestInventory.getItem(1).`is`(Items.RED_SHULKER_BOX), "real ender inventory retains vanilla nested-box allowance")
                menu.carried = ItemStack(Items.APPLE, 2)
                click(player, tokens, 1); click(player, tokens, 2)
                check(menu.carried.count == 2 && furnace.getItem(1).count == 3 && furnace.getItem(2).count == 4 && smelted.isEmpty(),
                    "native fuel and result Slots reject incompatible placement without taking output or awarding recipes")
                click(player, tokens, 40)
                click(player, tokens, 39); click(player, tokens, 0)
                click(player, tokens, 1); click(player, tokens, 41)
                click(player, tokens, 66); click(player, tokens, 1)
                click(player, tokens, 2); click(player, tokens, 42)
                check(menu.carried.isEmpty && furnace.getItem(0).count == 12 && furnace.getItem(1).count == 4 && furnace.getItem(2).isEmpty &&
                    player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.let {
                        it.getStackInSlot(0).isEmpty && it.getStackInSlot(1).count == 2 && it.getStackInSlot(2).count == 3 && it.getStackInSlot(3).count == 4
                    } && smelted.size == 1 && smelted.single().`is`(Items.IRON_INGOT) && smelted.single().count == 4 && player.recipeBook.contains(recipe),
                    "ordinary machine/box/ender transfers preserve real stock and native output onTake awards the actual used recipe")
                player.inventory.setItem(11, ItemStack(Items.RAW_IRON, 3))
                player.inventory.setItem(12, ItemStack(Items.COAL, 2))
                player.inventory.setItem(13, ItemStack(Items.DIRT, 4))
                click(player, tokens, 5, type = ClickType.QUICK_MOVE)
                click(player, tokens, 6, type = ClickType.QUICK_MOVE)
                click(player, tokens, 7, type = ClickType.QUICK_MOVE)
                check(furnace.getItem(0).count == 15 && furnace.getItem(1).count == 6 && player.inventory.getItem(0).`is`(Items.DIRT) && player.inventory.getItem(0).count == 4 &&
                    (11..13).all { player.inventory.getItem(it).isEmpty },
                    "original furnace Shift still routes smeltable input/fuel to native machine slots and other main stacks to hotbar")
                click(player, tokens, 41, type = ClickType.QUICK_MOVE)
                player.enderChestInventory.setItem(2, ItemStack(Items.EMERALD, 6))
                click(player, tokens, 68, type = ClickType.QUICK_MOVE)
                furnace.setItem(2, ItemStack(Items.IRON_INGOT, 5)); furnace.setRecipeUsed(recipe)
                click(player, tokens, 2, type = ClickType.QUICK_MOVE)
                check(player.inventory.getItem(8).`is`(Items.COAL) && player.inventory.getItem(8).count == 3 &&
                    player.inventory.getItem(7).`is`(Items.EMERALD) && player.inventory.getItem(7).count == 6 &&
                    player.inventory.getItem(6).`is`(Items.IRON_INGOT) && player.inventory.getItem(6).count == 5 && furnace.getItem(2).isEmpty &&
                    smelted.any { it.`is`(Items.IRON_INGOT) && it.count == 5 } && item(menu, 42).count == 4 &&
                    furnace.getItem(0).count == 15 && furnace.getItem(1).count == 6,
                    "bank Shift only returns to direct player slots; native result Shift still calls original onQuickCraft/onTake without using overlay destinations")
                for (index in 0..35) if (index !in 9..10) player.inventory.setItem(index, ItemStack(Items.COBBLESTONE, 64))
                furnace.setItem(2, ItemStack(Items.DIAMOND, 4))
                click(player, tokens, 2, type = ClickType.QUICK_MOVE)
                check(furnace.getItem(2).count == 4 && item(menu, 42).count == 4 && item(menu, 43).isEmpty && menu.carried.isEmpty,
                    "full-player native Shift cannot spill result stock into an empty overlay cell")
            } finally { NeoForge.EVENT_BUS.unregister(callback) }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun unsupportedAndUnactivatedHostsStayNativeWithoutCreatingOverlaySlots(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val chest = ChestMenu.threeRows(7, player.inventory)
            val furnace = FurnaceMenu(7, player.inventory)
            check(!CarriedContainerAccess.ensureSlots(chest) && chest.slots.size == 63 &&
                !CarriedContainerAccess.ensureSlots(furnace) && furnace.slots.size == 39,
                "capability alone cannot append real banks before an authorized activation/Ready")
            for (menu in listOf(furnace, chest)) {
                player.containerMenu = menu
                val extra = SimpleContainer(1).apply { setItem(0, ItemStack(Items.DIAMOND, 4)) }
                val slot = (menu as MenuSlotAccess).`latticeui$addSlot`(Slot(extra, 0, 200, 18))
                val rejected = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1L + menu.slots.size, 7))
                check(rejected.token == 0L && !CarriedContainerAccess.ensureSlots(menu), "unknown appended Slots are ineligible for takeover")
                menu.clicked(slot.index, 0, ClickType.PICKUP, player)
                menu.clicked(0, 0, ClickType.PICKUP, player)
                check(extra.getItem(0).isEmpty && menu.getSlot(0).item.count == 4 && menu.carried.isEmpty,
                    "unowned extra/native Slots continue ordinary native transfers after overlay rejection")
                player.closeContainer()
            }
            val unsupported = listOf<AbstractContainerMenu>(BlastFurnaceMenu(7, player.inventory), object : FurnaceMenu(7, player.inventory) {})
            unsupported.forEachIndexed { index, menu ->
                player.containerMenu = menu
                check(CarriedContainerAccess.supportsMenu(menu) && CarriedContainerAccess.nativeSlotCount(menu) == 39 &&
                    CarriedContainerAccess.hasNativeShape(menu, player.inventory) && !CarriedContainerAccess.ensureSlots(menu),
                    "unregistered cooking menus inherit generic capability without allocating real slots before Open/Ready")
                val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 100L + index, 7))
                check(pending.token > 0, "generic cooking menu Open")
                CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(pending.token))
                player.inventory.setItem(11, ItemStack(Items.DIRT, 2))
                menu.clicked(5, 0, ClickType.QUICK_MOVE, player)
                check(player.inventory.getItem(0).count == 2 && player.inventory.getItem(11).isEmpty && menu.slots.size == 39,
                    "unsupported host retains its original Shift route without overlay interception")
                player.inventory.setItem(0, ItemStack.EMPTY)
                player.closeContainer()
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun closingFurnaceRevokesEveryReadyAndPendingBankBeforeReturningItsUniqueNativeCursor(helper: GameTestHelper) {
        withFurnace(helper) { player, menu, furnace ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 8)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 2))
            player.inventory.setItem(12, box(0 to ItemStack(Items.EMERALD, 9)))
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 5))
            val opened = (9..11).map { open(player, it, it.toLong()) }
            val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(12, 12, 7))
            check(pending.token > 0, "a fourth pending source belongs to the same native host")
            click(player, opened.map { it.token }, 39, 1)
            check(menu.carried.count == 3 && player.inventoryMenu.carried.isEmpty, "only the native furnace cursor holds the three taken apples")
            player.closeContainer()
            check(player.containerMenu === player.inventoryMenu && menu.carried.isEmpty && player.inventoryMenu.carried.isEmpty &&
                furnace.isEmpty && CarriedContainerAccess.externalSlots(menu).isEmpty() &&
                (0..35).sumOf { player.inventory.getItem(it).let { stack -> if (stack.`is`(Items.APPLE)) stack.count else 0 } } == 3 &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 3 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 8 &&
                player.inventory.getItem(12).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 9 &&
                player.enderChestInventory.getItem(0).count == 5,
                "all ready/pending banks detach and vanilla returns exactly one cursor, preserving every real sibling/source inventory")
            repeat(2) { menu.removed(player) }
            (opened.map { it.token } + pending.token).forEach { token ->
                check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(token)) &&
                    !CarriedContainerAccess.click(player, listOf(token), 0, 0, ClickType.PICKUP, 7), "closed host tokens cannot authorize a delayed operation")
                CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(token, true))
            }
            check((0..35).sumOf { player.inventory.getItem(it).let { stack -> if (stack.`is`(Items.APPLE)) stack.count else 0 } } == 3 &&
                CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(13)).results.isEmpty(),
                "repeated native cleanup/late restore-requesting overlay Close cannot duplicate cursor or create backpack intent")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun furnaceSourcePickupShiftSwapThrowAndExternalReplacementRevokeBeforeAnyLateWrite(helper: GameTestHelper) {
        for (action in 0..5) withFurnace(helper) { player, menu, _ ->
            val source = box(0 to ItemStack(Items.CARROT, 6))
            player.inventory.setItem(9, source)
            if (action == 2) player.inventory.setItem(0, ItemStack(Items.DIRT, 3))
            val opened = open(player, 9, 1)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, listOf(opened.token), 40)
            val committed = source.get(DataComponents.CONTAINER)
            val moved = when (action) {
                0 -> { click(player, listOf(opened.token), 3); menu.carried }
                1 -> { click(player, listOf(opened.token), 3, type = ClickType.QUICK_MOVE); player.inventory.getItem(0) }
                2 -> { click(player, listOf(opened.token), 3, type = ClickType.SWAP); player.inventory.getItem(0) }
                3 -> {
                    click(player, listOf(opened.token), 3, 1, ClickType.THROW)
                    helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)) {
                        it.item.`is`(Items.SHULKER_BOX) && it.item.get(DataComponents.CONTAINER) == committed
                    }.single().item
                }
                4 -> source.copy().also { player.inventory.setItem(9, it) }
                else -> player.inventory.removeItem(9, 1)
            }
            check(CarriedContainerAccess.accesses(player).isEmpty() && moved.count == 1 && moved.get(DataComponents.CONTAINER) == committed &&
                committed!!.getStackInSlot(0).count == 6 && committed.getStackInSlot(1).count == 2 &&
                CarriedContainerAccess.externalSlots(menu).isEmpty() &&
                !CarriedContainerAccess.click(player, listOf(opened.token), 39, 0, ClickType.PICKUP, 7) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.token)),
                "furnace source movement/native inventory removal or equivalent replacement revokes its bank without losing committed real contents")
            if (action == 2) check(player.inventory.getItem(9).`is`(Items.DIRT) && player.inventory.getItem(9).count == 3,
                "native number exchange still completes after source revocation")
            if (action == 0) {
                menu.clicked(3, 0, ClickType.PICKUP, player)
                check(player.inventory.getItem(9).count == 1 && player.inventory.getItem(9).get(DataComponents.CONTAINER) == committed &&
                    menu.carried.isEmpty && CarriedContainerAccess.accesses(player).isEmpty(),
                    "returning the moved source with its latest contents does not revive its old authorization")
                val next = open(player, 9, 2)
                CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(opened.token))
                check(next.token != opened.token && CarriedContainerAccess.accesses(player).single().token == next.token,
                    "late old Close cannot revoke a freshly opened source")
            }
        }
        withFurnace(helper) { player, menu, _ ->
            player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 3))
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 5))
            val opened = open(player, 9, 1)
            player.inventory.getItem(9).shrink(1)
            check(CarriedContainerAccess.accesses(player).isEmpty() && player.inventory.getItem(9).count == 2 &&
                player.enderChestInventory.getItem(0).count == 5 && item(menu, 39).isEmpty &&
                !CarriedContainerAccess.click(player, listOf(opened.token), 39, 0, ClickType.PICKUP, 7),
                "furnace live source registration revokes immediately on an ender source count change without modifying ender stock")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun furnaceAuthorityRequiresTheExactPlayerHostObjectContainerIdAndCompleteReadyTokenSet(helper: GameTestHelper) {
        withFurnace(helper) { player, old, backing ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, ItemStack(Items.ENDER_CHEST))
            player.inventory.setItem(11, box(0 to ItemStack(Items.EMERALD, 2)))
            backing.setItem(0, ItemStack(Items.APPLE, 3))
            val opened = listOf(open(player, 9, 1), open(player, 10, 2))
            val tokens = opened.map { it.token }
            old.carried = ItemStack(Items.APPLE)
            check(!CarriedContainerAccess.click(player, listOf(tokens.first()), 0, 0, ClickType.PICKUP_ALL, 7) &&
                !CarriedContainerAccess.click(player, tokens, 0, 0, ClickType.PICKUP, 0) &&
                !CarriedContainerAccess.click(player, tokens + Long.MAX_VALUE, 0, 0, ClickType.PICKUP, 7),
                "partial/foreign token sets and wrong container IDs do not authorize implicit scans or ordinary native clicks")
            old.clicked(3, 0, ClickType.PICKUP_ALL, player)
            check(old.carried.count == 1 && backing.getItem(0).count == 3 && item(old, 39).count == 6 &&
                CarriedContainerAccess.accesses(player).size == 2,
                "an unversioned native source-target collect cannot revoke first and bypass the shared host token guard")
            withFurnace(helper) { other, otherMenu, _ ->
                other.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 8)))
                val foreign = open(other, 9, 1)
                check(!CarriedContainerAccess.click(other, tokens, 39, 0, ClickType.PICKUP, 7) &&
                    !CarriedContainerPackets.readyOnServer(other, CarriedContainerPackets.Ready(tokens.first())) &&
                    !CarriedContainerAccess.click(player, listOf(foreign.token), 39, 0, ClickType.PICKUP, 7),
                    "same numeric menu ID never allows another player's token or Ready")
                CarriedContainerPackets.closeOnServer(other, CarriedContainerPackets.Close(tokens.first()))
                check(CarriedContainerAccess.accesses(other).single().token == foreign.token && item(otherMenu, 39).count == 8,
                    "foreign Close preserves the other player's current bank")
            }
            val replacement = FurnaceMenu(7, player.inventory)
            player.containerMenu = replacement
            check(!CarriedContainerAccess.click(player, tokens, 39, 0, ClickType.PICKUP, 7) &&
                opened.all { !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)) } &&
                CarriedContainerAccess.externalSlots(old).isEmpty(),
                "a new FurnaceMenu object reusing the same ID revokes all old host registrations")
            val next = open(player, 9, 3)
            old.clicked(1, 0, ClickType.PICKUP, player)
            opened.forEach { CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(it.token)) }
            check(old.carried.count == 1 && replacement.carried.isEmpty && item(replacement, 39).count == 6 &&
                CarriedContainerAccess.accesses(player).single().token == next.token,
                "old-object native input and late old Close cannot mutate the new host or its unique cursor")
            old.carried = ItemStack.EMPTY
            val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(11, 4, 7))
            player.closeContainer()
            check(pending.token > 0 && !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(next.token)) &&
                !CarriedContainerAccess.click(player, listOf(next.token), 0, 0, ClickType.PICKUP, 7),
                "close revokes pending and Ready furnace authority; delayed requests cannot reattach banks")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun bothSharedHostsRefreshExistingBackpackRestoreDataWithoutCreatingReplacingOrConsumingIntent(helper: GameTestHelper) {
        val hosts: List<(ServerPlayer) -> AbstractContainerMenu> = listOf(
            { ChestMenu.threeRows(7, it.inventory) }, { FurnaceMenu(7, it.inventory) })
        hosts.forEach { create -> withPlayer(helper) { player ->
            val source = box(0 to ItemStack(Items.APPLE, 6)).apply {
                set(DataComponents.CUSTOM_NAME, Component.literal("backpack A"))
                set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putInt("marker", 17) }))
            }
            player.inventory.setItem(9, source)
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            player.inventory.setItem(11, box(0 to ItemStack(Items.DIAMOND, 5)))
            player.inventory.setItem(12, ItemStack(Items.EMERALD, 2))
            val backpack = listOf(open(player, 9, 1), open(player, 10, 2))
            player.doCloseContainer()
            val host = create(player); player.containerMenu = host
            val first = host.slots.size
            val overlay = listOf(open(player, 9, 3), open(player, 11, 4))
            val tokens = overlay.map { it.token }
            click(player, tokens, first, 1)
            click(player, tokens, 0); click(player, tokens, 0); click(player, tokens, first + 1)
            click(player, tokens, first - 36 + 3); click(player, tokens, first + 2)
            click(player, tokens, first + 27, 1); click(player, tokens, first - 36 + 4)
            check(host.carried.isEmpty && player.inventoryMenu.carried.isEmpty && source.get(DataComponents.CONTAINER)!!.let {
                it.getStackInSlot(0).count == 3 && it.getStackInSlot(1).count == 3 && it.getStackInSlot(2).count == 2
            }, "both shared hosts commit latest contents through the real host cursor without changing backpack order or intent ownership")
            // Exercise the actual native archive: full expected-source data must survive a
            // controlled reload, not merely an in-memory ticket with the old container snapshot.
            val archive = player.saveWithoutId(CompoundTag())
            player.closeContainer(); player.load(archive)
            val reloaded = player.inventory.getItem(9)
            check(reloaded !== source && reloaded.get(DataComponents.CUSTOM_NAME)!!.string == "backpack A" &&
                reloaded.get(DataComponents.CUSTOM_DATA)!!.copyTag().getInt("marker") == 17 &&
                player.inventory.getItem(11).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
                player.inventory.getItem(13).`is`(Items.DIAMOND) && player.inventory.getItem(13).count == 3,
                "native save/reload preserves complete real source metadata and independently modified overlay-only stock")
            val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.snapshots.clear()
            val saved = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(5))
            val restoredTokens = saved.results.map { it.token }
            check(saved.results.map { it.sourceInventoryIndex } == listOf(9, 10) && saved.results.all { it.status == 0 && it.token > 0 } &&
                restoredTokens.none { it in tokens || it in backpack.map { old -> old.token } } && capture.snapshots.isEmpty(),
                "shared writes retain A/B backpack order, never create overlay-only C intent, and reserve new pending authority after native reload")
            check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(5, restoredTokens)) &&
                capture.snapshots.size == 1 && capture.snapshots.single().size == 1018 &&
                player.inventoryMenu.getSlot(46).item.count == 3 && player.inventoryMenu.getSlot(47).item.count == 3 &&
                player.inventoryMenu.getSlot(48).item.`is`(Items.EMERALD) && player.inventoryMenu.getSlot(48).item.count == 2 &&
                player.inventoryMenu.getSlot(73).item.`is`(Items.CARROT) && player.inventoryMenu.getSlot(73).item.count == 7 &&
                player.inventoryMenu.carried.isEmpty && overlay.all { !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)) },
                "one fresh backpack batch reads latest A and untouched B real contents; no old host token or old snapshot is reused")
        } }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun furnaceRejectsReplacedSpecialSlotsForeignBackingsCoordinatesAndIndicesBeforeOrAfterTakeover(helper: GameTestHelper) {
        for (phase in 0..2) for (change in 0..6) withFurnace(helper) { player, menu, backing ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val capture = Capture(); menu.setSynchronizer(capture)
            val pending = if (phase == 0) null else CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7))
            CarriedContainerAccess.pinNativeSlots(menu)
            if (phase == 2) check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending!!.token)), "unmodified furnace initially Ready")
            val replacementIndex = when (change) { 0, 1, 6 -> 1; 2 -> 2; 4 -> 0; else -> 3 }
            val original = menu.getSlot(replacementIndex)
            menu.slots[replacementIndex] = when (change) {
                0 -> Slot(backing, 1, 56, 53)
                1 -> FurnaceFuelSlot(menu, SimpleContainer(3), 1, 56, 53)
                2 -> FurnaceResultSlot(player, SimpleContainer(3), 2, 116, 35)
                3 -> Slot(SimpleContainer(36), 9, 8, 84)
                4 -> Slot(backing, 0, 57, 17)
                5 -> Slot(player.inventory, 10, 8, 84)
                else -> FurnaceFuelSlot(menu, backing, 1, 56, 53)
            }.apply { index = replacementIndex }
            try {
                when (phase) {
                    0 -> check(CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1, 7)).token == 0L,
                        "replaced native machine/player Slot is not an eligible exact original table")
                    1 -> check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending!!.token)) && menu.slots.size == 39,
                        "native mutation between Open and Ready prevents any appended mirror table")
                    else -> {
                        menu.carried = ItemStack(Items.EMERALD, 2)
                        menu.clicked(0, 0, ClickType.PICKUP, player)
                        check(menu.carried.count == 2 && !CarriedContainerAccess.click(player, listOf(pending!!.token), 39, 0, ClickType.PICKUP, 7),
                            "owned native mutation fails closed for both vanilla and tokened input")
                    }
                }
                check(CarriedContainerAccess.accesses(player).isEmpty() &&
                    player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6,
                    "all rejected shapes retain real source contents and no live bank authority")
                menu.broadcastFullState()
                check(capture.snapshots.last().size == 39 && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                    "rejection only synchronizes the previously confirmed table, never revoked contents")
            } finally { menu.slots[replacementIndex] = original }
            if (pending != null) check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)),
                "repairing the original shape never resurrects its old token")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun furnaceReopenAndLegalWritesCannotReviveCancelledBackpackSources(helper: GameTestHelper) {
        for (reason in 0..4) withFurnace(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            player.containerMenu = player.inventoryMenu
            val backpack = listOf(open(player, 9, 1), open(player, 10, 2))
            player.doCloseContainer(); player.containerMenu = menu
            if (reason == 0) CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(backpack.first().token))
            val overlay = open(player, 9, 3)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, listOf(overlay.token), 40)
            when (reason) {
                1 -> {
                    click(player, listOf(overlay.token), 3)
                    menu.clicked(3, 0, ClickType.PICKUP, player)
                }
                2 -> player.inventory.setItem(9, player.inventory.getItem(9).copy())
                3 -> {
                    player.inventory.getItem(9).set(DataComponents.CONTAINER, box(0 to ItemStack(Items.CARROT, 24)).get(DataComponents.CONTAINER)!!)
                    check(!CarriedContainerAccess.click(player, listOf(overlay.token), 39, 0, ClickType.PICKUP, 7),
                        "external source contents cannot be promoted by a stale furnace write")
                }
                4 -> {
                    val enabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
                    try {
                        CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(false)
                        CarriedContainerAccess.check(player)
                    } finally { CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(enabled) }
                }
            }
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(overlay.token))
            check(menu.carried.isEmpty && CarriedContainerAccess.accesses(player).isEmpty(),
                "backpack cancellation/source move-back/replacement/external change/config disable leaves no old furnace authority")
            val reopened = open(player, 9, 4)
            menu.carried = ItemStack(Items.DIAMOND, 2)
            click(player, listOf(reopened.token), 41)
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(reopened.token))
            CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(overlay.token, true))
            player.closeContainer()
            val saved = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(5))
            check(saved.results.map { it.sourceInventoryIndex } == (if (reason == 4) emptyList<Int>() else listOf(10)) &&
                saved.results.all { it.status == 0 } &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(2).count == 2 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7,
                "explicit furnace reopen/write cannot reconstruct cancelled A intent; disable also cancels B, otherwise B remains untouched")
            if (saved.results.isNotEmpty()) check(
                CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(5, saved.results.map { it.token })) &&
                    player.inventoryMenu.getSlot(46).item.`is`(Items.CARROT) && player.inventoryMenu.getSlot(46).item.count == 7,
                "only unaffected B restores its actual current stock through fresh backpack authority")
            check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(overlay.token)) &&
                !CarriedContainerAccess.click(player, backpack.map { it.token }, 46, 0, ClickType.PICKUP),
                "cancelled backpack and furnace tokens never regain access after the fresh batch")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "shared_overlay")
    fun furnaceRejectsIllegalSourcesDuplicateEnderAndDisabledKindsWithoutChangingRealStocks(helper: GameTestHelper) {
        withFurnace(helper) { player, menu, furnace ->
            val loot = box(0 to ItemStack(Items.APPLE, 6)).apply {
                set(DataComponents.CONTAINER_LOOT, SeededContainerLoot(BuiltInLootTables.SIMPLE_DUNGEON, 19L))
            }
            val oversized = box(0 to ItemStack(Items.CARROT, 8)).apply { count = 2 }
            player.inventory.setItem(0, ItemStack(Items.APPLE, 2))
            player.inventory.setItem(9, loot)
            player.inventory.setItem(10, oversized)
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
            player.inventory.setItem(12, ItemStack(Items.ENDER_CHEST))
            player.inventory.setItem(13, box(0 to ItemStack(Items.CARROT, 4)))
            player.inventory.setItem(14, box(0 to ItemStack(Items.DIAMOND, 9)))
            player.inventory.setItem(40, box(0 to ItemStack(Items.EMERALD, 7)))
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 5))
            furnace.setItem(0, box(0 to ItemStack(Items.GOLD_INGOT, 3)))
            val originalLoot = loot.save(player.registryAccess())
            val originalOversized = oversized.save(player.registryAccess())
            for ((index, source) in listOf(-1, 36, 40, 0, 9, 10).withIndex()) {
                val denied = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, index.toLong() + 1, 7))
                check(denied.token == 0L && (source != 9 || denied.status == 6),
                    "only direct indices 0..35 with legal reference/count/materialized kind can grant furnace access")
            }
            check(menu.slots.size == 39 && loot.save(player.registryAccess()) == originalLoot &&
                oversized.save(player.registryAccess()) == originalOversized && player.inventory.getItem(40).count == 1,
                "denied loot/oversized/offhand/machine-contained sources neither append banks nor rewrite real source data")
            val ender = open(player, 11, 7)
            val duplicate = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(12, 8, 7))
            check(duplicate.token == 0L && duplicate.status == 3, "two direct ender items never produce two views of the player's ender inventory")
            val shulker = open(player, 13, 9)
            val shulkerEnabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
            val enderEnabled = CarriedContainerConfig.ENDER_ACCESS_ENABLED.get()
            try {
                CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(false)
                val disabledBox = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(14, 10, 7))
                check(disabledBox.status == 1 && disabledBox.token == 0L &&
                    !CarriedContainerAccess.click(player, listOf(ender.token, shulker.token), 66, 0, ClickType.PICKUP, 7) &&
                    CarriedContainerAccess.accesses(player).single().token == ender.token && item(menu, 66).isEmpty &&
                    player.inventory.getItem(13).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4,
                    "shulker disable denies new access and revokes existing box before a write, preserving the independently enabled ender bank")
                CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(false)
                val disabledEnder = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(12, 11, 7))
                check(disabledEnder.status == 1 && disabledEnder.token == 0L &&
                    !CarriedContainerAccess.click(player, listOf(ender.token), 39, 0, ClickType.PICKUP, 7) &&
                    CarriedContainerAccess.accesses(player).isEmpty() && item(menu, 39).isEmpty &&
                    menu.carried.isEmpty && player.enderChestInventory.getItem(0).count == 5 && player.inventory.getItem(11).count == 3,
                    "ender disable revokes its real furnace bank without clearing ender contents, source count or native cursor")
            } finally {
                CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(shulkerEnabled)
                CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(enderEnabled)
            }
            check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(ender.token)) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(shulker.token)) &&
                loot.save(player.registryAccess()) == originalLoot && oversized.save(player.registryAccess()) == originalOversized,
                "re-enabling kinds never revives revoked tokens or materializes denied container loot")
            val reopened = open(player, 12, 12)
            check(reopened.token != ender.token && CarriedContainerAccess.accesses(player).single().sourceInventoryIndex == 12 &&
                item(menu, 39).count == 5,
                "only a fresh explicit legal ender Open can bind a different direct source after revocation")
        }
        helper.succeed()
    }
}

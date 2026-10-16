package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedInteractionPackets
import net.minecraft.core.BlockPos
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.ExperienceOrb
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.FurnaceMenu
import net.minecraft.world.inventory.SimpleContainerData
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.crafting.RecipeType
import net.minecraft.world.item.crafting.SingleRecipeInput
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.FurnaceBlockEntity
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent
import net.neoforged.neoforge.event.entity.item.ItemTossEvent
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import java.util.function.Consumer

/** Complements the chest gesture matrix and the ordinary/Shift furnace tests; all
 * operations below enter the production Intent handler, not an inventory simulation. */
@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object OverlayCompleteInteractionGameTests {
    private fun check(value: Boolean, message: String) {
        if (!value) throw GameTestAssertException(message)
    }

    private fun box(vararg contents: Pair<Int, ItemStack>) = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        contents.forEach { (slot, stack) -> items[slot] = stack }
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }

    // Components omit trailing empty cells; observe the real box's 27-slot inventory
    // through the native padding API, while still requiring its component to exist.
    private fun boxContents(stack: ItemStack): NonNullList<ItemStack> =
        NonNullList.withSize(27, ItemStack.EMPTY).also { stack.get(DataComponents.CONTAINER)!!.copyInto(it) }

    private fun withFurnace(helper: GameTestHelper, test: (ServerPlayer, FurnaceMenu, SimpleContainer) -> Unit) {
        GameTestPlayers(helper).use { players ->
            val player = players.create()
            player.moveTo(helper.absolutePos(BlockPos.ZERO), 0f, 0f)
            val furnace = SimpleContainer(3)
            val menu = FurnaceMenu(7, player.inventory, furnace, SimpleContainerData(4))
            player.containerMenu = menu
            test(player, menu, furnace)
        }
    }

    private fun open(player: ServerPlayer, source: Int, request: Long): CarriedContainerPackets.State =
        GameTestCarriedAccess.openOnServer(player, source, request).also {
            check(it.status == 0 && GameTestCarriedAccess.readyOnServer(player, it.token), "source $source becomes Ready")
        }

    private fun withRealFurnace(helper: GameTestHelper, test: (ServerPlayer, FurnaceMenu, FurnaceBlockEntity) -> Unit) {
        GameTestPlayers(helper).use { players ->
            val player = players.create()
            player.moveTo(helper.absolutePos(BlockPos.ZERO), 0f, 0f)
            helper.setBlock(BlockPos.ZERO, Blocks.FURNACE)
            val furnace = helper.getBlockEntity(BlockPos.ZERO) as FurnaceBlockEntity
            val menu = furnace.createMenu(7, player.inventory, player) as FurnaceMenu
            player.containerMenu = menu
            test(player, menu, furnace)
        }
    }

    /** Observe actual machine/drop events, and remove every entity these tests spawn
     * even when an assertion fails. Listeners never replace or cancel the operation. */
    private class MachineEffects(player: ServerPlayer) : AutoCloseable {
        val smelted = mutableListOf<ItemStack>()
        val drops = mutableListOf<ItemEntity>()
        private val experience = mutableListOf<ExperienceOrb>()
        private val smelt = Consumer<PlayerEvent.ItemSmeltedEvent> {
            if (it.entity === player) smelted += it.smelting.copy()
        }
        private val toss = Consumer<ItemTossEvent> { if (it.player === player) drops += it.entity }
        private val spawn = Consumer<EntityJoinLevelEvent> {
            val entity = it.entity
            if (entity is ExperienceOrb && it.level === player.level() && entity.distanceToSqr(player) < 16.0) experience += entity
        }
        init {
            NeoForge.EVENT_BUS.addListener(smelt)
            NeoForge.EVENT_BUS.addListener(toss)
            NeoForge.EVENT_BUS.addListener(spawn)
        }
        override fun close() {
            NeoForge.EVENT_BUS.unregister(smelt)
            NeoForge.EVENT_BUS.unregister(toss)
            NeoForge.EVENT_BUS.unregister(spawn)
            drops.forEach { it.discard() }
            experience.forEach { it.discard() }
        }
    }

    private fun click(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int = 0,
                      type: ClickType = ClickType.PICKUP): CarriedInteractionPackets.Snapshot =
        GameTestCarriedAccess.receipt(player, tokens, slot, button, type, player.containerMenu.containerId).also {
            check(it.status == 0, "$type at $slot is accepted (status ${it.status})")
            check(it.stock.owner == player.uuid && ItemStack.matches(it.stock.cursor, player.containerMenu.carried) &&
                player.inventoryMenu.carried.isEmpty, "receipt belongs to this player and the host's only cursor")
        }

    private fun dragStep(player: ServerPlayer, tokens: List<Long>, kind: Int, phase: Int, slot: Int = -999) =
        click(player, tokens, slot, AbstractContainerMenu.getQuickcraftMask(phase, kind), ClickType.QUICK_CRAFT)

    private class NativeCapture : ContainerSynchronizer {
        val fulls = mutableListOf<List<ItemStack>>()
        var cursor: ItemStack = ItemStack.EMPTY
        val deltas = mutableListOf<Int>()
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            fulls += items.map { it.copy() }
            cursor = carried.copy()
        }
        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { deltas += slot }
        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) { cursor = item.copy() }
        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "issue18_overlay")
    fun furnaceLeftAndRightDragAcrossMachinePlayerTwoBoxesAndEnderKeepsLimitsAndNestingRules(helper: GameTestHelper) {
        for (kind in 0..1) withFurnace(helper) { player, menu, furnace ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.COAL, 63)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.COAL, 60)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST))
            player.inventory.setItem(12, ItemStack(Items.COAL, 62))
            player.enderChestInventory.setItem(0, ItemStack(Items.COAL, 61))
            furnace.setItem(0, ItemStack(Items.COAL, 60))
            furnace.setItem(1, ItemStack(Items.COAL, 63))
            furnace.setItem(2, ItemStack(Items.IRON_INGOT, 4))
            val opened = (9..11).map { open(player, it, it.toLong()) }
            val tokens = opened.map { it.token }
            val capture = NativeCapture(); menu.setSynchronizer(capture)
            menu.carried = ItemStack(Items.COAL, 25)
            dragStep(player, tokens, kind, 0)
            // Fuel is eligible, result is not; the repeated input is one real target.
            for (slot in listOf(0, 1, 2, 6, 39, 66, 93, 0)) dragStep(player, tokens, kind, 1, slot)
            val receipt = dragStep(player, tokens, kind, 2)
            val expected = if (kind == 0) listOf(64, 64, 64, 64, 64, 64, 10)
                else listOf(61, 64, 63, 64, 61, 62, 19)
            check(listOf(0, 1, 6, 39, 66, 93).map { GameTestCarriedAccess.item(menu, it).count } + menu.carried.count == expected,
                "left/right drag distributes 394 coal once per real slot, with native and bank stack limits")
            check(furnace.getItem(2).count == 4 && receipt.stock.banks.map { it.items[0].count } == expected.subList(3, 6) &&
                boxContents(player.inventory.getItem(9))[0].count == expected[3] &&
                boxContents(player.inventory.getItem(10))[0].count == expected[4] &&
                player.enderChestInventory.getItem(0).count == expected[5], "drag commits both real sources and the one real ender inventory")
            click(player, tokens, 7) // Retain the coal remainder in a real player slot.
            menu.carried = ItemStack(Items.RED_SHULKER_BOX)
            dragStep(player, tokens, kind, 0)
            for (slot in listOf(40, 67, 94, 1, 2)) dragStep(player, tokens, kind, 1, slot)
            val nested = dragStep(player, tokens, kind, 2)
            check(menu.carried.isEmpty && GameTestCarriedAccess.item(menu, 40).isEmpty && GameTestCarriedAccess.item(menu, 67).isEmpty &&
                player.enderChestInventory.getItem(1).`is`(Items.RED_SHULKER_BOX) && furnace.getItem(1).count == expected[1] &&
                furnace.getItem(2).count == 4 && nested.stock.banks.map { it.token } == tokens,
                "both shulkers and native fuel/result reject a nested box, while only the real ender target receives it")
            check(capture.fulls.all { it.size == 39 } && capture.deltas.all { it < 39 } &&
                capture.fulls.last()[7].count == expected[6] && ItemStack.matches(capture.cursor, menu.carried),
                "native corrections stay at 39 furnace slots and agree with the independent authoritative cursor")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "issue18_overlay")
    fun furnaceCollectKeepsTwoPassesAndBothDirectionsIncludingItsLegalOutputOnTake(helper: GameTestHelper) {
        for (button in 0..1) withRealFurnace(helper) { player, menu, furnace ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.IRON_INGOT, 64), 1 to ItemStack(Items.IRON_INGOT, 3)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.IRON_INGOT, 4), 26 to ItemStack(Items.IRON_INGOT, 5)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST))
            player.inventory.setItem(12, ItemStack(Items.IRON_INGOT, 2))
            player.enderChestInventory.setItem(0, ItemStack(Items.IRON_INGOT, 6))
            furnace.setItem(0, ItemStack(Items.IRON_INGOT, 64))
            furnace.setItem(1, ItemStack(Items.COAL, 3))
            furnace.setItem(2, ItemStack(Items.IRON_INGOT, 4))
            val recipe = helper.level.recipeManager.getRecipeFor(RecipeType.SMELTING,
                SingleRecipeInput(ItemStack(Items.RAW_IRON)), helper.level).orElseThrow()
            furnace.setRecipeUsed(recipe)
            val tokens = (9..11).map { open(player, it, it.toLong()).token }
            val capture = NativeCapture(); menu.setSynchronizer(capture)
            MachineEffects(player).use { effects ->
                menu.carried = ItemStack(Items.IRON_INGOT, if (button == 0) 36 else 54)
                // An empty bank cell starts the same native scan. Unlike crafting
                // results, vanilla furnace output participates when safeTake permits it.
                val receipt = click(player, tokens.reversed(), 41, button, ClickType.PICKUP_ALL)
                check(menu.carried.count == 64 && GameTestCarriedAccess.item(menu, 39).count == 64 && furnace.getItem(1).count == 3,
                    "partial stacks precede full stacks, independent of request token order; nonmatching fuel is untouched")
                if (button == 0) {
                    check(furnace.getItem(0).count == 60 && furnace.getItem(2).isEmpty && player.inventory.getItem(12).isEmpty &&
                        listOf(40, 66, 92, 93).all { GameTestCarriedAccess.item(menu, it).isEmpty } &&
                        effects.smelted.size == 1 && effects.smelted.single().`is`(Items.IRON_INGOT) &&
                        effects.smelted.single().count == 4 && player.recipeBook.contains(recipe),
                        "forward pass takes 24 partial ingots including real output onTake/recipe award, then four native full-stack ingots")
                } else {
                    check(furnace.getItem(0).count == 64 && furnace.getItem(2).count == 4 && player.inventory.getItem(12).count == 2 &&
                        GameTestCarriedAccess.item(menu, 40).count == 3 && GameTestCarriedAccess.item(menu, 66).count == 4 &&
                        GameTestCarriedAccess.item(menu, 92).count == 1 && player.enderChestInventory.getItem(0).isEmpty &&
                        effects.smelted.isEmpty() && !player.recipeBook.contains(recipe),
                        "reverse sequence takes six ender then four B-local26 ingots before B-local0, A or native output; no spurious award")
                }
                check(receipt.stock.banks.map { it.token } == tokens && receipt.stock.banks[0].items[0].count == 64 &&
                    receipt.stock.banks[1].items[26].count == (if (button == 0) 0 else 1) &&
                    boxContents(player.inventory.getItem(10))[26].count == (if (button == 0) 0 else 1) &&
                    capture.fulls.last().size == 39 && capture.fulls.last()[0].count == (if (button == 0) 60 else 64) &&
                    capture.cursor.count == 64 && effects.drops.isEmpty(),
                    "native full correction and own-bank receipt expose the worked conserving result, without a dropped or second cursor")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "issue18_overlay")
    fun furnaceOutputSwapAndThrowKeepNativePermissionsCallbacksAndSiblingStockAfterSourceSwap(helper: GameTestHelper) {
        withRealFurnace(helper) { player, menu, furnace ->
            val source = box(0 to ItemStack(Items.EMERALD, 2))
            player.inventory.setItem(0, source)
            player.inventory.setItem(1, ItemStack(Items.GOLD_INGOT, 3))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 6)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST))
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 7))
            furnace.setItem(0, ItemStack(Items.RAW_IRON, 5))
            furnace.setItem(1, ItemStack(Items.COAL, 3))
            furnace.setItem(2, ItemStack(Items.IRON_INGOT, 4))
            val recipe = helper.level.recipeManager.getRecipeFor(RecipeType.SMELTING,
                SingleRecipeInput(ItemStack(Items.RAW_IRON)), helper.level).orElseThrow()
            furnace.setRecipeUsed(recipe)
            val opened = listOf(open(player, 0, 1), open(player, 10, 2), open(player, 11, 3))
            val tokens = opened.map { it.token }
            MachineEffects(player).use { effects ->
                click(player, tokens, 2, 1, ClickType.SWAP)
                menu.carried = ItemStack(Items.APPLE, 2)
                click(player, tokens, 2, 1, ClickType.THROW)
                check(furnace.getItem(2).count == 4 && player.inventory.getItem(1).`is`(Items.GOLD_INGOT) &&
                    player.inventory.getItem(1).count == 3 && menu.carried.count == 2 && effects.smelted.isEmpty() && effects.drops.isEmpty(),
                    "occupied-hotbar output swap and nonempty-cursor throw cannot insert, take, award or drop anything")
                click(player, tokens, 40)
                val committed = source.copy()
                val moved = click(player, tokens, 0, 0, ClickType.SWAP)
                val siblings = tokens.drop(1)
                check(ItemStack.matches(furnace.getItem(0), committed) && player.inventory.getItem(0).`is`(Items.RAW_IRON) &&
                    player.inventory.getItem(0).count == 5 && CarriedContainerAccess.accesses(player).map { it.token } == siblings &&
                    moved.stock.banks.map { it.token } == siblings && GameTestCarriedAccess.item(menu, 39).isEmpty &&
                    boxContents(committed)[1].`is`(Items.APPLE) &&
                    boxContents(committed)[1].count == 2 &&
                    !GameTestCarriedAccess.readyOnServer(player, opened[0].token),
                    "number swap moves the hotbar source with its latest committed apples into the native input and revokes A, retaining B and ender")
                click(player, siblings, 2, 2, ClickType.SWAP)
                check(furnace.getItem(2).isEmpty && player.inventory.getItem(2).`is`(Items.IRON_INGOT) &&
                    player.inventory.getItem(2).count == 4 && effects.smelted.map { it.count } == listOf(4) && player.recipeBook.contains(recipe),
                    "empty-hotbar output swap takes exactly four through the real FurnaceResultSlot callback and recipe award")
                furnace.setItem(2, ItemStack(Items.IRON_INGOT, 5)); furnace.setRecipeUsed(recipe)
                click(player, siblings, 2, 0, ClickType.THROW)
                check(furnace.getItem(2).count == 4 && effects.drops.map { it.item.count } == listOf(1) &&
                    effects.smelted.map { it.count } == listOf(4, 1), "Q removes and really drops one output with one native onTake")
                val thrown = click(player, siblings, 2, 1, ClickType.THROW)
                check(furnace.getItem(2).isEmpty && effects.drops.all { it.item.`is`(Items.IRON_INGOT) && it.isAlive } &&
                    effects.drops.map { it.item.count } == listOf(1, 4) && effects.smelted.map { it.count } == listOf(4, 1, 4) &&
                    player.inventory.getItem(2).count == 4 && menu.carried.isEmpty && furnace.getItem(1).count == 3 &&
                    ItemStack.matches(furnace.getItem(0), committed) && thrown.stock.banks.map { it.token } == siblings &&
                    boxContents(player.inventory.getItem(10)).let {
                        it[0].count == 6 && it[1].isEmpty
                    } && player.enderChestInventory.getItem(0).count == 7,
                    "Ctrl-Q drops the remaining four: all nine output ingots, both cursor apples, moved source and sibling inventories are conserved")
                check(!GameTestCarriedAccess.intent(player, tokens, 66, 0, ClickType.PICKUP, 7),
                    "the former complete token set cannot perform a late sibling write after the source swap")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "issue18_overlay")
    fun activeFurnaceMultiBankDragReplacementCountChangeOrHostCloseCannotCommitOrReviveLateTargets(helper: GameTestHelper) {
        for (kind in 0..1) for (interruption in 0..2) withFurnace(helper) { player, menu, furnace ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 5)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 6)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 7))
            furnace.setItem(1, ItemStack(Items.COAL, 3))
            furnace.setItem(2, ItemStack(Items.IRON_INGOT, 4))
            val sourcesBefore = (9..10).map { player.inventory.getItem(it).get(DataComponents.CONTAINER) }
            val opened = (9..11).map { open(player, it, it.toLong()) }
            val tokens = opened.map { it.token }
            val capture = NativeCapture(); menu.setSynchronizer(capture)
            menu.carried = ItemStack(Items.APPLE, 17)
            dragStep(player, tokens, kind, 0)
            var last = dragStep(player, tokens, kind, 1, 0)
            for (slot in listOf(6, 40, 67, 94)) last = dragStep(player, tokens, kind, 1, slot)
            // Freeze a real in-flight command before the interruption, including its
            // old host qualification; never rebuild it from the replacement host.
            val lateFinal = CarriedInteractionPackets.Intent(7, last.stock.epoch, last.stock.revision, last.sequence + 1,
                tokens, -999, AbstractContainerMenu.getQuickcraftMask(2, kind), ClickType.QUICK_CRAFT, menu.stateId)
            when (interruption) {
                0 -> player.inventory.setItem(10, player.inventory.getItem(10).copy())
                1 -> player.inventory.getItem(11).shrink(1)
                else -> player.closeContainer()
            }
            val revoked = if (interruption == 0) opened[1] else opened[2]
            val surviving = if (interruption == 2) emptyList() else tokens.filter { it != revoked.token }
            check(CarriedContainerAccess.accesses(player).map { it.token } == surviving &&
                furnace.getItem(0).isEmpty && furnace.getItem(1).count == 3 && furnace.getItem(2).count == 4 &&
                listOf(40, 67, 94).all { GameTestCarriedAccess.item(menu, it).isEmpty } &&
                (9..10).map { player.inventory.getItem(it).get(DataComponents.CONTAINER) } == sourcesBefore &&
                player.enderChestInventory.getItem(0).count == 7,
                "source replacement/count change or host close cancels every uncommitted machine/player/bank target, not just the revoked bank")
            val denied = CarriedInteractionPackets.intentOnServer(player, lateFinal)
            check(denied.status != 0 && !GameTestCarriedAccess.readyOnServer(player,
                CarriedContainerPackets.Ready(revoked.token, revoked.containerId, revoked.epoch)),
                "frozen late end-drag and Ready cannot regain revoked authority")
            GameTestCarriedAccess.closeOnServer(player,
                CarriedContainerPackets.Close(revoked.token, false, revoked.containerId, revoked.epoch))
            if (interruption == 2) {
                repeat(2) { menu.removed(player) }
                check(player.containerMenu === player.inventoryMenu && menu.carried.isEmpty && player.inventoryMenu.carried.isEmpty &&
                    (0..35).sumOf { player.inventory.getItem(it).let { stack -> if (stack.`is`(Items.APPLE)) stack.count else 0 } } == 17 &&
                    CarriedContainerAccess.externalSlots(menu).isEmpty() &&
                    opened.all { !GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(it.token, it.containerId, it.epoch)) },
                    "closing mid-drag returns the unique 17-apple cursor exactly once; duplicate cleanup and every old token stay inert")
            } else {
                check(menu.carried.count == 17 && player.inventory.getItem(12).isEmpty &&
                    denied.stock.banks.map { it.token } == surviving && denied.stock.cursor.count == 17 &&
                    capture.fulls.last().size == 39 && capture.cursor.count == 17 &&
                    CarriedContainerAccess.accesses(player).map { it.token } == surviving,
                    "associated rejection corrects only surviving banks and full cursor; late Close cannot cancel siblings")
                click(player, surviving, 0)
                check(menu.carried.isEmpty && furnace.getItem(0).count == 17 &&
                    listOf(40, 67, 94).all { GameTestCarriedAccess.item(menu, it).isEmpty },
                    "first valid native click after cancellation places all 17 apples rather than consuming input to reset stale drag state")
            }
            check((9..10).map { player.inventory.getItem(it).get(DataComponents.CONTAINER) } == sourcesBefore &&
                player.enderChestInventory.getItem(0).count == 7 && furnace.getItem(1).count == 3 && furnace.getItem(2).count == 4,
                "no late operation partially commits or writes old bank contents back into the real sources")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "issue18_overlay")
    fun sameIdChestAndFurnacePlayersInterleaveLegalIntentsWithoutForeignCursorBankOrReceiptLeaks(helper: GameTestHelper) {
        for (furnaceHost in listOf(false, true)) GameTestPlayers(helper).use { players ->
            val first = players.create()
            val second = players.create()
            val firstBacking = SimpleContainer(if (furnaceHost) 3 else 27)
            val secondBacking = SimpleContainer(if (furnaceHost) 3 else 27)
            fun host(player: ServerPlayer, backing: SimpleContainer): AbstractContainerMenu =
                if (furnaceHost) FurnaceMenu(7, player.inventory, backing, SimpleContainerData(4))
                else ChestMenu.threeRows(7, player.inventory, backing)
            val firstMenu = host(first, firstBacking); first.containerMenu = firstMenu
            val secondMenu = host(second, secondBacking); second.containerMenu = secondMenu
            val nativeCount = if (furnaceHost) 39 else 63
            first.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            second.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 8)))
            listOf(first, second).forEach { it.inventory.setItem(10, ItemStack(Items.ENDER_CHEST)) }
            first.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 7))
            second.enderChestInventory.setItem(0, ItemStack(Items.EMERALD, 9))
            firstBacking.setItem(0, ItemStack(Items.STONE, 3))
            secondBacking.setItem(0, ItemStack(Items.DIRT, 5))
            val firstOpened = (9..10).map { open(first, it, it.toLong()) }
            val secondOpened = (9..10).map { open(second, it, it.toLong()) }
            val firstTokens = firstOpened.map { it.token }
            val secondTokens = secondOpened.map { it.token }
            val firstCapture = NativeCapture(); firstMenu.setSynchronizer(firstCapture)
            val secondCapture = NativeCapture(); secondMenu.setSynchronizer(secondCapture)
            val firstPickup = click(first, firstTokens, nativeCount, 1)
            click(second, secondTokens, nativeCount + 27, 1)
            val foreignIntent = CarriedInteractionPackets.Intent(7, firstPickup.stock.epoch, firstPickup.stock.revision,
                firstPickup.sequence + 1, firstTokens, nativeCount, 0, ClickType.PICKUP, firstMenu.stateId)
            val foreignDenied = CarriedInteractionPackets.intentOnServer(second, foreignIntent)
            val secondDenied = GameTestCarriedAccess.receipt(second, firstTokens, nativeCount + 28, 0, ClickType.PICKUP, 7)
            val firstDenied = GameTestCarriedAccess.receipt(first, secondTokens, nativeCount + 28, 0, ClickType.PICKUP, 7)
            check(foreignDenied.status != 0 && foreignDenied.nativeStateId == -1 && foreignDenied.stock.owner == second.uuid &&
                foreignDenied.stock.banks.isEmpty() && foreignDenied.stock.cursor.isEmpty &&
                secondDenied.status != 0 && secondDenied.stock.owner == second.uuid && secondDenied.stock.cursor.count == 5 &&
                secondDenied.stock.cursor.`is`(Items.EMERALD) && secondDenied.stock.banks.map { it.token } == secondTokens &&
                firstDenied.status != 0 && firstDenied.stock.owner == first.uuid && firstDenied.stock.cursor.count == 3 &&
                firstDenied.stock.cursor.`is`(Items.APPLE) && firstDenied.stock.banks.map { it.token } == firstTokens,
                "foreign full Intent has no associated stock; each own-epoch/wrong-token denial corrects only its real owner, never the other cursor/banks")
            check(!GameTestCarriedAccess.readyOnServer(second, CarriedContainerPackets.Ready(firstOpened[0].token, 7, firstOpened[0].epoch)),
                "the same numeric host ID cannot confirm another player's source")
            GameTestCarriedAccess.closeOnServer(second,
                CarriedContainerPackets.Close(firstOpened[0].token, false, 7, firstOpened[0].epoch))
            check(firstMenu.carried.count == 3 && secondMenu.carried.count == 5 &&
                firstCapture.cursor.`is`(Items.APPLE) && firstCapture.cursor.count == 3 &&
                secondCapture.cursor.`is`(Items.EMERALD) && secondCapture.cursor.count == 5 &&
                CarriedContainerAccess.accesses(first).map { it.token } == firstTokens &&
                CarriedContainerAccess.accesses(second).map { it.token } == secondTokens,
                "wrong Intent/token/Ready/Close leave both simultaneous cursors and source qualifications intact")
            click(first, firstTokens, nativeCount + 28)
            click(second, secondTokens, nativeCount - 33) // The original GUI's player inventory slot 12.
            click(first, firstTokens, 0)
            click(second, secondTokens, 0)
            click(first, firstTokens, nativeCount + 1)
            click(second, secondTokens, nativeCount + 1)
            val secondSwap = click(second, secondTokens, nativeCount, 0, ClickType.SWAP)
            val firstShift = click(first, firstTokens, nativeCount + 28, 0, ClickType.QUICK_MOVE)
            check(firstBacking.getItem(0).isEmpty && secondBacking.getItem(0).isEmpty &&
                boxContents(first.inventory.getItem(9)).let {
                    it[0].`is`(Items.APPLE) && it[0].count == 3 &&
                        it[1].`is`(Items.STONE) && it[1].count == 3
                } && boxContents(second.inventory.getItem(9)).let {
                    it[0].isEmpty && it[1].`is`(Items.DIRT) && it[1].count == 5
                } && first.inventory.getItem(8).`is`(Items.APPLE) && first.inventory.getItem(8).count == 3 &&
                second.inventory.getItem(0).`is`(Items.CARROT) && second.inventory.getItem(0).count == 8 &&
                second.inventory.getItem(12).`is`(Items.EMERALD) && second.inventory.getItem(12).count == 5 &&
                first.inventory.getItem(0).isEmpty && second.inventory.getItem(8).isEmpty,
                "interleaved pickup/place, native-to-bank transfer, bank number swap and bank Shift conserve each player's own worked stock")
            check(first.enderChestInventory.getItem(0).`is`(Items.DIAMOND) && first.enderChestInventory.getItem(0).count == 7 &&
                first.enderChestInventory.getItem(1).isEmpty && second.enderChestInventory.getItem(0).`is`(Items.EMERALD) &&
                second.enderChestInventory.getItem(0).count == 4 && second.enderChestInventory.getItem(1).isEmpty &&
                firstMenu.carried.isEmpty && secondMenu.carried.isEmpty && firstShift.stock.owner == first.uuid &&
                firstShift.stock.banks.map { it.token } == firstTokens && firstShift.stock.playerInventory[8].count == 3 &&
                secondSwap.stock.owner == second.uuid && secondSwap.stock.banks.map { it.token } == secondTokens &&
                secondSwap.stock.playerInventory[0].count == 8 && secondSwap.stock.playerInventory[12].count == 5 &&
                firstCapture.fulls.all { it.size == nativeCount } && secondCapture.fulls.all { it.size == nativeCount } &&
                firstCapture.deltas.all { it < nativeCount } && secondCapture.deltas.all { it < nativeCount } &&
                firstCapture.fulls.last()[nativeCount - 1].`is`(Items.APPLE) && firstCapture.fulls.last()[nativeCount - 1].count == 3 &&
                secondCapture.fulls.last()[nativeCount - 9].`is`(Items.CARROT) && secondCapture.fulls.last()[nativeCount - 9].count == 8 &&
                secondCapture.fulls.last()[nativeCount - 33].`is`(Items.EMERALD) && secondCapture.fulls.last()[nativeCount - 33].count == 5 &&
                firstCapture.cursor.isEmpty && secondCapture.cursor.isEmpty,
                "both actual ServerPlayers retain separate real ender inventories, unique empty cursors and owner-qualified native/stock corrections")
        }
        helper.succeed()
    }
}

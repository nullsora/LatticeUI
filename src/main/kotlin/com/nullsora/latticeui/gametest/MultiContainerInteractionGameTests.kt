package com.nullsora.latticeui.gametest

import com.mojang.authlib.GameProfile
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import io.netty.channel.embedded.EmbeddedChannel
import net.minecraft.core.NonNullList
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ResultSlot
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.GameType
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import java.util.UUID
import java.util.function.Consumer

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object MultiContainerInteractionGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun withPlayer(helper: GameTestHelper, test: (ServerPlayer) -> Unit) {
        val cookie = CommonListenerCookie.createInitial(GameProfile(UUID.randomUUID(), "multi-test"), false)
        val player = ServerPlayer(helper.level.server, helper.level, cookie.gameProfile(), cookie.clientInformation())
        val channel = EmbeddedChannel(Connection(PacketFlow.SERVERBOUND))
        helper.level.server.playerList.placeNewPlayer(channel.pipeline().get(Connection::class.java), player, cookie)
        player.setGameMode(GameType.SURVIVAL)
        player.moveTo(helper.absolutePos(BlockPos.ZERO), 0f, 0f)
        try {
            test(player)
        } finally {
            CarriedContainerAccess.closeMenu(player.inventoryMenu)
            helper.level.server.playerList.remove(player)
            channel.finishAndReleaseAll()
        }
    }

    private fun box(vararg contents: Pair<Int, ItemStack>): ItemStack = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        contents.forEach { (index, stack) -> items[index] = stack }
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }

    private fun open(player: ServerPlayer, source: Int): CarriedContainerAccess.Access {
        val token = CarriedContainerAccess.open(player, source)
        check(token != 0L, "source $source authorizes")
        return CarriedContainerAccess.accesses(player).single { it.token == token }
    }

    private fun click(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int, type: ClickType) {
        check(CarriedContainerAccess.click(player, tokens, slot, button, type), "$type at $slot is authorized")
    }

    private fun drag(player: ServerPlayer, tokens: List<Long>, kind: Int, targets: List<Int>) {
        click(player, tokens, -999, AbstractContainerMenu.getQuickcraftMask(0, kind), ClickType.QUICK_CRAFT)
        targets.forEach { click(player, tokens, it, AbstractContainerMenu.getQuickcraftMask(1, kind), ClickType.QUICK_CRAFT) }
        click(player, tokens, -999, AbstractContainerMenu.getQuickcraftMask(2, kind), ClickType.QUICK_CRAFT)
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun doubleCollectUsesBaseThenOpenOrderAfterEarlierBankIsReused(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 4)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.APPLE, 8)))
            player.inventory.setItem(11, box(0 to ItemStack(Items.APPLE, 8)))
            val a = open(player, 9)
            val b = open(player, 10)
            CarriedContainerAccess.close(player, a.token)
            val c = open(player, 11)
            check(c.bankId == a.bankId && c.token > b.token, "C reuses A's earlier bank after B was opened")
            val menu = player.inventoryMenu
            val slots = menu.slots.toList()
            player.inventory.setItem(12, ItemStack(Items.APPLE, 3))
            menu.carried = ItemStack(Items.APPLE, 52)
            check(CarriedContainerAccess.click(player, listOf(c.token, b.token), 13, 0, ClickType.PICKUP_ALL), "real tokened double collect executes")
            check(menu.carried.count == 64 && player.inventory.getItem(12).isEmpty &&
                menu.getSlot(b.firstSlot).item.isEmpty && menu.getSlot(c.firstSlot).item.count == 7,
                "base contributes 3, then older B contributes 8, then C contributes only 1 (not reusable bank order)")
            check(player.inventory.getItem(10).get(DataComponents.CONTAINER) == ItemContainerContents.EMPTY &&
                player.inventory.getItem(11).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4,
                "71 participating apples are conserved and closed A is excluded")
            check(slots.indices.all { menu.getSlot(it) === slots[it] && menu.getSlot(it).index == it } &&
                CarriedContainerAccess.accesses(player).map { it.token }.toSet() == setOf(b.token, c.token),
                "real menu shape, slot indices and both authorizations survive collection")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun interruptedMultiBankDragKeepsFullCursorAndSiblingsRejectLateOperations(helper: GameTestHelper) {
        for (interruption in 0..2) withPlayer(helper) { player ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 5)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
            player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 7))
            val accesses = (9..11).map { open(player, it) }
            val tokens = accesses.map { it.token }
            val menu = player.inventoryMenu
            val saved = (9..10).map { player.inventory.getItem(it).get(DataComponents.CONTAINER) }
            menu.carried = ItemStack(Items.APPLE, 17)
            click(player, tokens, -999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT)
            for (slot in listOf(12, 47, 74, 101))
                click(player, tokens, slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
            when (interruption) {
                0 -> player.inventory.setItem(10, player.inventory.getItem(10).copy())
                1 -> click(player, tokens, 11, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
                2 -> player.inventory.getItem(11).shrink(1)
            }
            val ended = accesses[if (interruption == 0) 1 else 2]
            val siblings = tokens.filter { it != ended.token }
            check(CarriedContainerAccess.accesses(player).map { it.token } == siblings && menu.carried.count == 17 &&
                listOf(12, 47, 74, 101).all { menu.getSlot(it).item.isEmpty } &&
                (9..10).map { player.inventory.getItem(it).get(DataComponents.CONTAINER) } == saved &&
                player.enderChestInventory.getItem(0).count == 7,
                "replacement, source enrollment or source count change cancels the entire uncommitted multi-bank drag")
            check(!CarriedContainerAccess.click(player, tokens, -999, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT) &&
                !CarriedContainerAccess.click(player, tokens, 47, 0, ClickType.PICKUP) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(ended.token)),
                "late drag, click and Ready cannot regain the revoked access")
            CarriedContainerAccess.close(player, ended.token)
            check(!menu.getSlot(ended.firstSlot).mayPickup(player) &&
                !menu.getSlot(ended.firstSlot).mayPlace(ItemStack(Items.APPLE)) && menu.carried.count == 17,
                "revoked real slots are unusable and late Close cannot lose the cursor")
            click(player, siblings, 48, 0, ClickType.PICKUP)
            check(menu.carried.isEmpty && menu.getSlot(48).item.count == 17 &&
                CarriedContainerAccess.accesses(player).map { it.token } == siblings,
                "the first normal sibling click after interruption really places all 17 apples, not just resetting a stale drag")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeSourceHotbarOffhandThrowAndShiftKeepCommittedContentsAndSiblingAccess(helper: GameTestHelper) {
        for (action in 0..5) withPlayer(helper) { player ->
            val sourceA = box(0 to ItemStack(Items.APPLE, 5)).apply {
                set(DataComponents.CUSTOM_NAME, Component.literal(UUID.randomUUID().toString()))
            }
            val enderSource = ItemStack(Items.ENDER_CHEST, 3).apply {
                set(DataComponents.CUSTOM_NAME, Component.literal(UUID.randomUUID().toString()))
            }
            player.inventory.setItem(9, sourceA)
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 6)))
            player.inventory.setItem(11, enderSource)
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 7))
            val opened = (9..11).map { open(player, it) }
            val menu = player.inventoryMenu
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, opened.map { it.token }, opened[0].firstSlot + 1, 0, ClickType.PICKUP)
            val committed = sourceA.get(DataComponents.CONTAINER)
            var a = opened[0]
            if (action == 0) {
                CarriedContainerAccess.close(player, a.token)
                player.inventory.setItem(9, ItemStack.EMPTY)
                player.inventory.setItem(0, sourceA)
                a = open(player, 0)
            }
            val tokens = listOf(a.token, opened[1].token, opened[2].token)
            val ended = if (action < 4) a else opened[2]
            val identity = (if (action < 4) sourceA else enderSource).copy()
            var movedSource: ItemStack? = null
            when (action) {
                0 -> {
                    player.inventory.setItem(12, ItemStack(Items.STONE, 2))
                    click(player, tokens, 12, 0, ClickType.SWAP)
                    check(player.inventory.getItem(12) === sourceA && player.inventory.getItem(0).count == 2 &&
                        player.inventory.getItem(0).`is`(Items.STONE), "native number key exchanges the active hotbar source normally")
                    movedSource = player.inventory.getItem(12)
                }
                1 -> {
                    player.inventory.setItem(40, ItemStack(Items.STONE, 2))
                    click(player, tokens, 9, 40, ClickType.SWAP)
                    check(player.inventory.getItem(40) === sourceA && player.inventory.getItem(9).count == 2 &&
                        player.inventory.getItem(9).`is`(Items.STONE), "native offhand exchange moves the active source without locking it")
                    movedSource = player.inventory.getItem(40)
                }
                2 -> click(player, tokens, 9, 1, ClickType.THROW)
                3 -> {
                    click(player, tokens, 9, 0, ClickType.QUICK_MOVE)
                    movedSource = (0..8).map { player.inventory.getItem(it) }.singleOrNull { ItemStack.matches(it, identity) }
                    check(player.inventory.getItem(9).isEmpty && movedSource != null,
                        "native source Shift still uses its original main-to-hotbar route")
                }
                4 -> click(player, tokens, 11, 0, ClickType.THROW)
                5 -> click(player, tokens, 11, 1, ClickType.THROW)
            }
            if (action == 2 || action >= 4) {
                val drops = helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)) {
                    ItemStack.isSameItemSameComponents(it.item, identity)
                }
                check(drops.sumOf { it.item.count } == if (action == 5) 3 else 1,
                    "THROW ${if (action == 4) "one" else "all"} creates the exact real dropped stock with committed components")
                if (action == 2) {
                    check(player.inventory.getItem(9).isEmpty && drops.single().item.get(DataComponents.CONTAINER) == committed,
                        "the thrown shulker retains both its five apples and two committed emeralds")
                } else check(player.inventory.getItem(11).count == if (action == 4) 2 else 0,
                    "ender source count and dropped stock sum to the original three")
            } else check(movedSource!!.get(DataComponents.CONTAINER) == committed && committed!!.getStackInSlot(0).count == 5 &&
                committed.getStackInSlot(1).count == 2, "source movement retains the last committed shulker inventory")
            val siblings = tokens.filter { it != ended.token }
            check(CarriedContainerAccess.accesses(player).map { it.token }.toSet() == siblings.toSet() && menu.carried.isEmpty &&
                !menu.getSlot(ended.firstSlot).mayPickup(player) &&
                player.enderChestInventory.getItem(0).count == 7 && menu.getSlot(opened[1].firstSlot).item.count == 6,
                "only the moved source ends; native drops/transfers never alter sibling stocks or the real ender inventory")
            check(!CarriedContainerAccess.click(player, tokens, opened[1].firstSlot, 0, ClickType.PICKUP), "old complete token set is stale")
            click(player, siblings, opened[1].firstSlot, 1, ClickType.PICKUP)
            check(menu.carried.`is`(Items.CARROT) && menu.carried.count == 3 && menu.getSlot(opened[1].firstSlot).item.count == 3,
                "current sibling tokens still authorize a conserving native pickup")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun activeMultiBankCollectExcludesResultAndNativeCraftCallbacksRemaindersAndArmorRestrictionsRemain(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            val nativeSlots = menu.slots.toList()
            player.inventory.setItem(9, box(0 to ItemStack(Items.OAK_PLANKS, 7)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 6)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 7))
            val tokens = (9..11).map { open(player, it).token }
            val crafted = mutableListOf<ItemStack>()
            val callback = Consumer<PlayerEvent.ItemCraftedEvent> { event ->
                if (event.entity === player) {
                    check(event.inventory === menu.craftSlots, "native callback receives the actual crafting matrix")
                    crafted.add(event.crafting.copy())
                }
            }
            NeoForge.EVENT_BUS.addListener(callback)
            try {
                menu.getSlot(1).set(ItemStack(Items.OAK_LOG, 2))
                player.inventory.setItem(12, ItemStack(Items.OAK_PLANKS, 5))
                menu.carried = ItemStack(Items.OAK_PLANKS, 52)
                click(player, tokens, 13, 0, ClickType.PICKUP_ALL)
                check(menu.carried.count == 64 && player.inventory.getItem(12).isEmpty && menu.getSlot(46).item.isEmpty &&
                    menu.getSlot(0).item.`is`(Items.OAK_PLANKS) && menu.getSlot(0).item.count == 4 &&
                    menu.getSlot(1).item.count == 2 && crafted.isEmpty(),
                    "collect takes only 12 stored planks, not the matching native result or its ingredients/callback")
                click(player, tokens, 74, 0, ClickType.PICKUP)
                click(player, tokens, 0, 0, ClickType.PICKUP)
                check(menu.carried.count == 4 && menu.getSlot(1).item.count == 1 && menu.getSlot(0).item.count == 4 &&
                    crafted.size == 1 && crafted[0].`is`(Items.OAK_PLANKS) && crafted[0].count == 4,
                    "native result pickup consumes one log and emits exactly one four-plank callback")
                click(player, tokens, 47, 0, ClickType.PICKUP)
                click(player, tokens, 1, 0, ClickType.PICKUP)
                click(player, tokens, 13, 0, ClickType.PICKUP)
                menu.getSlot(1).set(ItemStack(Items.HONEY_BOTTLE))
                menu.carried = ItemStack(Items.APPLE, 2)
                click(player, tokens, 0, 0, ClickType.PICKUP)
                check(menu.carried.`is`(Items.APPLE) && menu.carried.count == 2 && menu.getSlot(0).item.`is`(Items.SUGAR) &&
                    menu.getSlot(0).item.count == 3 && crafted.size == 1, "output still rejects incompatible insertion without crafting")
                click(player, tokens, 14, 0, ClickType.PICKUP)
                click(player, tokens, 0, 0, ClickType.PICKUP)
                check(menu.carried.`is`(Items.SUGAR) && menu.carried.count == 3 && menu.getSlot(0).item.isEmpty &&
                    menu.getSlot(1).item.`is`(Items.GLASS_BOTTLE) && menu.getSlot(1).item.count == 1 &&
                    crafted.size == 2 && crafted[1].`is`(Items.SUGAR) && crafted[1].count == 3,
                    "native honey crafting emits its callback and retains exactly one glass-bottle remainder")
                click(player, tokens, 101, 0, ClickType.PICKUP)

                val bound = ItemStack(Items.IRON_HELMET).apply {
                    enchant(helper.level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.BINDING_CURSE), 1)
                }
                menu.getSlot(5).setByPlayer(bound)
                player.inventory.setItem(0, ItemStack(Items.GOLDEN_HELMET))
                for (type in listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.SWAP, ClickType.THROW))
                    click(player, tokens, 5, if (type == ClickType.THROW) 1 else 0, type)
                check(menu.getSlot(5).item === bound && player.inventory.getItem(0).`is`(Items.GOLDEN_HELMET) && menu.carried.isEmpty,
                    "survival binding curse blocks pickup, Shift, number exchange and throwing even with active banks")
                check(menu.getSlot(0) is ResultSlot && nativeSlots.indices.all { menu.getSlot(it) === nativeSlots[it] } &&
                    menu.getSlot(74).item.count == 64 && menu.getSlot(47).item.count == 4 &&
                    player.inventory.getItem(13).`is`(Items.OAK_LOG) && player.inventory.getItem(13).count == 1 &&
                    player.enderChestInventory.getItem(1).`is`(Items.SUGAR) && player.enderChestInventory.getItem(1).count == 3 &&
                    menu.getSlot(73).item.count == 6 && player.enderChestInventory.getItem(0).count == 7 &&
                    CarriedContainerAccess.accesses(player).map { it.token } == tokens,
                    "68 planks, the remaining log, three crafted sugar and all sibling stocks retain native slots and authorization")
            } finally {
                NeoForge.EVENT_BUS.unregister(callback)
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun realNativePredictionMatchesServerOpenTokensAfterBankReuseInBothCollectDirections(helper: GameTestHelper) {
        for (button in 0..1) withPlayer(helper) { player ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 4)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.APPLE, 8)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
            player.inventory.setItem(12, box(0 to ItemStack(Items.APPLE, 8), 1 to ItemStack(Items.STONE, 2)))
            player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 6))
            player.enderChestInventory.setItem(1, ItemStack(Items.STONE, 3))
            val a = open(player, 9)
            val b = open(player, 10)
            val ender = open(player, 11)
            val predictionPlayer = helper.makeMockPlayer(GameType.SURVIVAL)
            val prediction = predictionPlayer.inventoryMenu
            check(CarriedContainerAccess.ensureSlots(prediction), "native predictor has the confirmed stable table")
            for (access in listOf(a, b, ender))
                CarriedContainerAccess.setClientBank(prediction, access.bankId, access.kind, access.token)
            CarriedContainerAccess.close(player, a.token)
            CarriedContainerAccess.setClientBank(prediction, a.bankId, null)
            check(!prediction.getSlot(a.firstSlot).mayPickup(predictionPlayer) &&
                !prediction.getSlot(a.firstSlot).mayPlace(ItemStack(Items.APPLE)), "cleared prediction bank has no access")
            val c = open(player, 12)
            check(c.bankId == a.bankId && b.token < ender.token && ender.token < c.token, "accepted tokens encode B, ender, C order rather than bank order")
            CarriedContainerAccess.setClientBank(prediction, c.bankId, c.kind, c.token)
            val menu = player.inventoryMenu
            player.inventory.setItem(13, ItemStack(Items.APPLE, 3))
            menu.carried = ItemStack(Items.APPLE, 40)
            menu.slots.forEachIndexed { index, slot ->
                // Like the established predictor tests, avoid unchanged crafting callbacks in ServerLevel.
                if (!ItemStack.matches(prediction.getSlot(index).item, slot.item))
                    prediction.setItem(index, menu.stateId, slot.item.copy())
            }
            prediction.carried = menu.carried.copy()
            val queuedSlots = mutableMapOf<Int, ItemStack>()
            var queuedCursor: ItemStack? = null
            menu.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                    items.forEachIndexed { index, item -> queuedSlots[index] = item.copy() }
                    queuedCursor = carried.copy()
                }
                override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { queuedSlots[slot] = item.copy() }
                override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) { queuedCursor = item.copy() }
                override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
            })
            queuedSlots.clear()
            queuedCursor = null
            val predictedSources = listOf(10, 12).associateWith { prediction.getSlot(it).item.copy() }
            val predictionSlots = prediction.slots.toList()
            val serverSlots = menu.slots.toList()
            // Real B local 1 is empty; virtual index 74 is occupied ender local 1.
            // This also proves that the clicked-target get retains its ORIGINAL index.
            prediction.clicked(b.firstSlot + 1, button, ClickType.PICKUP_ALL, predictionPlayer)
            click(player, listOf(c.token, ender.token, b.token), b.firstSlot + 1, button, ClickType.PICKUP_ALL)
            check(menu.carried.count == 64 && menu.getSlot(b.firstSlot).item.isEmpty && player.enderChestInventory.getItem(0).isEmpty &&
                (if (button == 0) player.inventory.getItem(13).isEmpty && menu.getSlot(c.firstSlot).item.count == 1
                else player.inventory.getItem(13).count == 1 && menu.getSlot(c.firstSlot).item.isEmpty),
                "independent worked result conserves 65 apples with native forward/reverse B, ender, C scan")
            check(menu.slots.indices.filter { it != 10 && it != 12 }.all { ItemStack.matches(prediction.getSlot(it).item, menu.getSlot(it).item) } &&
                predictedSources.all { (index, original) -> ItemStack.matches(prediction.getSlot(index).item, original) &&
                    menu.getSlot(index).item.`is`(original.item) && menu.getSlot(index).item.count == 1 } &&
                ItemStack.matches(prediction.carried, menu.carried) && predictionSlots.indices.all {
                    prediction.getSlot(it) === predictionSlots[it] && menu.getSlot(it) === serverSlots[it] &&
                        prediction.getSlot(it).index == it && menu.getSlot(it).index == it
                }, "before corrective sync, native prediction matches every transferred stock/cursor; source shulker components remain server-authoritative and both tables stay stable")
            check(menu.getSlot(c.firstSlot + 1).item.count == 2 && player.enderChestInventory.getItem(1).count == 3 &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4,
                "nonmatching stones and closed A's contents are untouched")
            check(queuedSlots.keys.containsAll(listOf(10, 12)), "native outward synchronization includes both server-committed source components")
            queuedSlots.forEach { (index, item) -> prediction.setItem(index, menu.stateId, item.copy()) }
            queuedCursor?.let { prediction.carried = it.copy() }
            check(menu.slots.indices.all { ItemStack.matches(prediction.getSlot(it).item, menu.getSlot(it).item) } &&
                ItemStack.matches(prediction.carried, menu.carried), "actual outward deltas also synchronize the authoritative source contents")
            CarriedContainerAccess.close(player, c.token)
            CarriedContainerAccess.setClientBank(prediction, c.bankId, null)
            menu.carried = ItemStack(Items.APPLE, 50)
            prediction.carried = menu.carried.copy()
            prediction.clicked(b.firstSlot + 1, 0, ClickType.PICKUP_ALL, predictionPlayer)
            click(player, listOf(b.token, ender.token), b.firstSlot + 1, 0, ClickType.PICKUP_ALL)
            check(menu.carried.count == if (button == 0) 50 else 51, "cleared C is excluded; only the reverse-case remaining base apple can participate")
            check(menu.slots.indices.all { ItemStack.matches(prediction.getSlot(it).item, menu.getSlot(it).item) } &&
                ItemStack.matches(prediction.carried, menu.carried), "clearing kind also clears prediction order/contents without changing native behavior")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeCollectRetainsTwoPassesAndReversesBanksAndLocalCellsForButtonOne(helper: GameTestHelper) {
        for (button in 0..1) withPlayer(helper) { player ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 64), 1 to ItemStack(Items.APPLE, 3)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.APPLE, 4), 26 to ItemStack(Items.APPLE, 5)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
            player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 6))
            val accesses = (9..11).map { open(player, it) }
            val tokens = accesses.map { it.token }
            val menu = player.inventoryMenu
            player.inventory.setItem(12, ItemStack(Items.APPLE, 64))
            player.inventory.setItem(13, ItemStack(Items.APPLE, 2))
            // The server has no visibility filter: a hidden base module has these same real slots.
            menu.carried = ItemStack(Items.APPLE, if (button == 0) 40 else 54)
            click(player, tokens.reversed(), 14, button, ClickType.PICKUP_ALL)
            check(menu.carried.count == 64 && menu.getSlot(46).item.count == 64, "cursor fills without taking A's full stack before partial stacks")
            if (button == 0) {
                check(player.inventory.getItem(12).count == 60 && player.inventory.getItem(13).isEmpty &&
                    menu.getSlot(47).item.isEmpty && menu.getSlot(73).item.isEmpty && menu.getSlot(99).item.isEmpty &&
                    player.enderChestInventory.getItem(0).isEmpty,
                    "pass 0 takes all 20 partial apples (including base), then pass 1 takes 4 from the first base full stack")
            } else {
                check(player.enderChestInventory.getItem(0).isEmpty && menu.getSlot(99).item.count == 1 &&
                    menu.getSlot(73).item.count == 4 && menu.getSlot(47).item.count == 3 &&
                    player.inventory.getItem(13).count == 2 && player.inventory.getItem(12).count == 64,
                    "native button 1 scans ender first, then B local 26 before local 0, with base last")
            }
            check(CarriedContainerAccess.accesses(player).map { it.token } == tokens,
                "native eligibility and direction do not change any source authorization")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeLeftAndRightDragRespectPartialLimitsAndIllegalTargetsAcrossThreeBanks(helper: GameTestHelper) {
        for (kind in 0..1) withPlayer(helper) { player ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 63)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.APPLE, 60)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
            player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 61))
            val tokens = (9..11).map { open(player, it).token }
            val menu = player.inventoryMenu
            player.inventory.setItem(12, ItemStack(Items.APPLE, 62))
            menu.carried = ItemStack(Items.APPLE, 17)
            drag(player, tokens, kind, listOf(12, 46, 73, 100, 5, 0, 46))
            val expected = if (kind == 0) listOf(64, 64, 64, 64, 7) else listOf(63, 64, 61, 62, 13)
            check(listOf(12, 46, 73, 100).map { menu.getSlot(it).item.count } + menu.carried.count == expected &&
                menu.getSlot(5).item.isEmpty && menu.getSlot(0).item.isEmpty,
                "native ${if (kind == 0) "even" else "one-per-slot"} drag clamps partial stacks, excludes armor/output, deduplicates A, and conserves 263 apples")
            check(player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == expected[1] &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == expected[2] &&
                player.enderChestInventory.getItem(0).count == expected[3], "drag commits each real backing independently")
            // Retain the apple remainder in a real base slot before testing a one-item native drag.
            click(player, tokens, 13, 0, ClickType.PICKUP)
            menu.carried = ItemStack(Items.RED_SHULKER_BOX)
            drag(player, tokens, kind, listOf(47, 74, 101, 5, 0))
            check(menu.carried.isEmpty && menu.getSlot(47).item.isEmpty && menu.getSlot(74).item.isEmpty &&
                player.enderChestInventory.getItem(1).`is`(Items.RED_SHULKER_BOX) &&
                menu.getSlot(5).item.isEmpty && menu.getSlot(0).item.isEmpty &&
                CarriedContainerAccess.accesses(player).map { it.token } == tokens,
                "native shulker nesting restrictions exclude both boxes while the ender cell accepts the sole item")
        }
        helper.succeed()
    }
}

package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.server.CarriedKind
import com.nullsora.latticeui.client.CreativeInventorySlotSelection
import com.mojang.authlib.GameProfile
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.buffer.Unpooled
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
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
import java.util.function.Consumer
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.network.connection.ConnectionType

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object EnderAccessGameTests {
    private fun clickWithOnlyToken(player: ServerPlayer, token: Long, slot: Int, button: Int, type: ClickType): Boolean =
        CarriedContainerAccess.click(player, listOf(token), slot, button, type)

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
            CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(index, index.toLong())).also {
                check(it.status == 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)), "each trio member authorizes")
            }
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun allDirectSourcesAuthorizeThirtySixShulkersOrThirtyFivePlusEnderWithIndependentRealContents(helper: GameTestHelper) {
        val players = listOf(player(helper), player(helper))
        val openedByPlayer = players.mapIndexed { playerIndex, player ->
            for (source in 0..35) {
                val contents = NonNullList.withSize(27, ItemStack.EMPTY)
                contents[0] = ItemStack(Items.APPLE, source + 1)
                contents[26] = ItemStack(Items.CARROT, 2)
                val stack = if (playerIndex == 1 && source == 35) {
                    player.enderChestInventory.setItem(0, contents[0].copy())
                    player.enderChestInventory.setItem(26, contents[26].copy())
                    ItemStack(Items.ENDER_CHEST, 4)
                } else ItemStack(Items.SHULKER_BOX).apply {
                    set(DataComponents.CONTAINER, ItemContainerContents.fromItems(contents))
                }
                player.inventory.setItem(source, stack)
            }
            (0..35).map { source ->
                CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, source.toLong() + 1)).also {
                    check(it.status == 0 && it.token > 0,
                        "every direct source must authorize without an artificial cap: player $playerIndex source $source status ${it.status}")
                    check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)), "each full-source Ready succeeds")
                }
            }
        }
        for ((playerIndex, player) in players.withIndex()) {
            val opened = openedByPlayer[playerIndex]
            val tokens = opened.map { it.token }
            val menu = player.inventoryMenu
            val lastSourceBefore = player.inventory.getItem(35).copy()
            check(menu.slots.size == 1018 && CarriedContainerAccess.accesses(player).size == 36 &&
                CarriedContainerAccess.accesses(player).all { it.ready } && opened.last().bankId == 35 &&
                menu.getSlot(991).item.count == 36 && menu.getSlot(1017).item.`is`(Items.CARROT) && menu.getSlot(1017).item.count == 2,
                "all sources have stable 27-cell inventories including the final bank at 991..1017")
            check(!CarriedContainerAccess.click(player, openedByPlayer[1 - playerIndex].map { it.token }, 991, 0, ClickType.PICKUP),
                "another real player's complete 36-token set cannot authorize this inventory")
            for (bank in 0..35) {
                val first = 46 + bank * 27
                check(menu.slots.subList(first, first + 27).count { !it.item.isEmpty } == 2,
                    "each source exposes only its own two initial stacks")
                check(CarriedContainerAccess.click(player, tokens.reversed(), first, 0, ClickType.PICKUP) &&
                    menu.carried.`is`(Items.APPLE) && menu.carried.count == bank + 1 &&
                    CarriedContainerAccess.click(player, tokens, first + 1, 0, ClickType.PICKUP) && menu.carried.isEmpty,
                    "the complete 36-token set permits real pickup and placement in bank $bank with one cursor")
                check(menu.getSlot(first).item.isEmpty && menu.getSlot(first + 1).item.count == bank + 1 && menu.getSlot(first + 26).item.count == 2,
                    "all 27 cells preserve independent contents after transfer")
                if (playerIndex == 1 && bank == 35) {
                    check(player.enderChestInventory.getItem(0).isEmpty && player.enderChestInventory.getItem(1).count == 36 &&
                        player.enderChestInventory.getItem(26).count == 2 && ItemStack.matches(player.inventory.getItem(35), lastSourceBefore),
                        "last bank delegates to the real ender inventory and leaves its source stack including default components unchanged")
                } else {
                    val saved = player.inventory.getItem(bank).get(DataComponents.CONTAINER)!!
                    check(saved.getStackInSlot(0).isEmpty && saved.getStackInSlot(1).count == bank + 1 && saved.getStackInSlot(26).count == 2,
                        "each shulker commits only to its own direct source")
                }
            }
            check(CarriedContainerAccess.accesses(player).map { it.token } == tokens, "all 36 bindings survive ordinary internal transfers")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun fullSourceWireClicksCloseMoveAndReusePreserveOtherBindingsSlotsCursorAndContents(helper: GameTestHelper) {
        val player = player(helper)
        val menu = player.inventoryMenu
        val sources = (0..35).map { source ->
            val contents = NonNullList.withSize(27, ItemStack.EMPTY)
            contents[0] = ItemStack(Items.APPLE, source + 1)
            ItemStack(Items.SHULKER_BOX).apply {
                set(DataComponents.CONTAINER, ItemContainerContents.fromItems(contents))
                player.inventory.setItem(source, this)
            }
        }
        val opened = (0..35).map { source ->
            CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, source.toLong() + 1)).also {
                check(it.status == 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)), "all direct sources ready for wire/lifecycle test")
            }
        }
        val tokens = opened.map { it.token }
        val slots = menu.slots.toList()
        val saved = sources.map { it.get(DataComponents.CONTAINER) }
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess(), ConnectionType.NEOFORGE)
        try {
            CarriedContainerPackets.State.CODEC.encode(buf, opened.last())
            check(CarriedContainerPackets.State.CODEC.decode(buf) == opened.last() && opened.last().bankId == 35, "bank 35 survives the actual State wire format")
            buf.clear()
            val request = CarriedContainerPackets.Click(tokens, 991, 1, ClickType.PICKUP)
            CarriedContainerPackets.Click.CODEC.encode(buf, request)
            val decoded = CarriedContainerPackets.Click.CODEC.decode(buf)
            check(decoded == request && CarriedContainerAccess.click(player, decoded.tokens, decoded.slot, decoded.button, decoded.action) &&
                menu.getSlot(991).item.count == 18 && menu.carried.count == 18, "a complete wire-decoded 36-token click operates the last real bank")
            check(CarriedContainerAccess.click(player, tokens, 991, 0, ClickType.PICKUP) && menu.carried.isEmpty,
                "the shared cursor returns all contents to the last source")
            for (denied in listOf(tokens + Long.MAX_VALUE, tokens.dropLast(1), tokens.dropLast(1) + tokens.first(),
                tokens.dropLast(1) + Long.MAX_VALUE, tokens.dropLast(1) + 0L)) {
                check(!CarriedContainerAccess.click(player, denied, 991, 0, ClickType.PICKUP) && menu.carried.isEmpty && menu.getSlot(991).item.count == 36,
                    "beyond-source, partial, duplicate, forged and zero token sets cannot mutate inventory")
            }
            buf.clear()
            check(runCatching { CarriedContainerPackets.Click.CODEC.encode(buf, request.copy(tokens = tokens + Long.MAX_VALUE)) }.exceptionOrNull() is IllegalArgumentException,
                "Click encoder refuses more tokens than direct sources")
            buf.clear()
            buf.writeVarInt(37)
            check(runCatching { CarriedContainerPackets.Click.CODEC.decode(buf) }.exceptionOrNull() is IllegalArgumentException,
                "Click decoder rejects a count beyond the natural source domain before reading token bodies")

            // Exercise native outward codecs too: 1018 items and slot 1017 fit vanilla
            // SetContent's VarInt list length and SetSlot's signed-short address.
            val items = NonNullList.withSize(1018, ItemStack.EMPTY)
            menu.slots.forEachIndexed { index, slot -> items[index] = slot.item.copy() }
            items[1017] = ItemStack(Items.EMERALD, 7)
            buf.clear()
            ClientboundContainerSetContentPacket.STREAM_CODEC.encode(buf, ClientboundContainerSetContentPacket(menu.containerId, menu.stateId, items, menu.carried))
            val full = ClientboundContainerSetContentPacket.STREAM_CODEC.decode(buf)
            check(full.items.size == 1018 && items.indices.all { ItemStack.matches(items[it], full.items[it]) } &&
                full.carriedItem.isEmpty, "native full-content codec round-trips the entire expanded slot table")
            buf.clear()
            ClientboundContainerSetSlotPacket.STREAM_CODEC.encode(buf, ClientboundContainerSetSlotPacket(menu.containerId, menu.stateId, 1017, items[1017]))
            val delta = ClientboundContainerSetSlotPacket.STREAM_CODEC.decode(buf)
            check(delta.slot == 1017 && ItemStack.matches(delta.item, items[1017]), "native delta codec preserves the final address and item")
        } finally { buf.release() }

        menu.carried = ItemStack(Items.DIAMOND, 2)
        CarriedContainerAccess.close(player, opened.last().token)
        check(CarriedContainerAccess.accesses(player).map { it.token } == tokens.dropLast(1) &&
            slots.indices.all { menu.getSlot(it) === slots[it] } && menu.carried.count == 2 &&
            sources.indices.all { sources[it].get(DataComponents.CONTAINER) == saved[it] } && (991..1017).all { menu.getSlot(it).item.isEmpty },
            "closing the last bank preserves 35 bindings, every slot object, cursor and all committed sources")
        check(!CarriedContainerAccess.click(player, tokens, 46, 0, ClickType.PICKUP), "the old complete set cannot authorize remaining sources")
        menu.carried = ItemStack.EMPTY
        val moved = player.inventory.removeItemNoUpdate(35)
        check(moved === sources.last() && player.inventory.getItem(35).isEmpty, "only the closed source is moved to make a real free player cell")
        check(CarriedContainerAccess.click(player, tokens.dropLast(1), 46, 0, ClickType.QUICK_MOVE) &&
            player.inventory.getItem(35).`is`(Items.APPLE) && player.inventory.getItem(35).count == 1 && menu.getSlot(46).item.isEmpty &&
            (1..34).all { sources[it].get(DataComponents.CONTAINER) == saved[it] },
            "Shift uses the freed original player cell, never a brother's inventory")
        val transferred = player.inventory.removeItemNoUpdate(35)
        check(transferred.`is`(Items.APPLE) && transferred.count == 1, "the Shift output is retained separately while returning the closed source")
        player.inventory.setItem(35, moved)
        val reused = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(35, 37))
        check(reused.bankId == 35 && reused.token != opened.last().token &&
            CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(reused.token)), "only the free last bank is reused")
        CarriedContainerAccess.close(player, opened.last().token)
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.last().token)) &&
            !CarriedContainerAccess.click(player, tokens, 991, 0, ClickType.PICKUP) &&
            CarriedContainerAccess.accesses(player).map { it.token } == tokens.dropLast(1) + reused.token &&
            slots.indices.all { menu.getSlot(it) === slots[it] } && menu.getSlot(991).item.count == 36,
            "late Close/Ready and the old complete set cannot touch the replacement or any sibling")
        menu.carried = ItemStack(Items.DIAMOND, 2)
        val replacement = sources.last().copy()
        player.inventory.setItem(35, replacement)
        check(CarriedContainerAccess.accesses(player).map { it.token } == tokens.dropLast(1) &&
            menu.carried.count == 2 && menu.getSlot(991).item.isEmpty &&
            replacement.get(DataComponents.CONTAINER) == saved.last() && sources.last().get(DataComponents.CONTAINER) == saved.last() &&
            slots.indices.all { menu.getSlot(it) === slots[it] } && (1..34).all { sources[it].get(DataComponents.CONTAINER) == saved[it] },
            "reference replacement revokes only the last bank without cross-write, cursor loss or slot renumbering")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun finalSourcePendingAndRevokedBanksNeverLeakOrStoreWhileThirtyFiveReadySiblingsStayVisible(helper: GameTestHelper) {
        val player = player(helper)
        val menu = player.inventoryMenu
        for (source in 0..35) {
            val contents = NonNullList.withSize(27, ItemStack.EMPTY)
            contents[0] = ItemStack(Items.APPLE, if (source == 0) 6 else source + 1)
            player.inventory.setItem(source, ItemStack(Items.SHULKER_BOX).apply {
                set(DataComponents.CONTAINER, ItemContainerContents.fromItems(contents))
            })
        }
        val snapshots = mutableListOf<List<ItemStack>>()
        val deltas = mutableMapOf<Int, ItemStack>()
        menu.setSynchronizer(object : ContainerSynchronizer {
            override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                snapshots.add(items.map { it.copy() })
            }
            override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { deltas[slot] = item.copy() }
            override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
            override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
        })
        val opened = (0..35).map { source ->
            CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, source.toLong() + 1)).also {
                check(it.status == 0 && it.token > 0, "all 36 pending reservations are legal")
            }
        }
        menu.broadcastFullState()
        check(menu.slots.size == 46 && snapshots.last().size == 46 &&
            CarriedContainerAccess.accesses(player).size == 36 && CarriedContainerAccess.accesses(player).none { it.ready },
            "even a full set of pending sources cannot send a missing-slot full snapshot before first Ready")
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(Long.MAX_VALUE)) &&
            !CarriedContainerAccess.click(player, opened.map { it.token }, 9, 0, ClickType.PICKUP),
            "forged Ready and pre-Ready complete tokens do not bypass the native table barrier")
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.first().token)) &&
            menu.slots.size == 1018 && snapshots.last().size == 1018 && snapshots.last()[46].count == 6 && snapshots.last().drop(73).all { it.isEmpty },
            "first Ready confirms all addresses while every other pending bank stays hidden")
        for (state in opened.drop(1).dropLast(1)) {
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(state.token)), "other 34 siblings become Ready")
        }
        val readyTokens = opened.dropLast(1).map { it.token }
        val last = opened.last()
        val savedLast = player.inventory.getItem(35).get(DataComponents.CONTAINER)
        menu.broadcastFullState()
        check((0..34).all { snapshots.last()[46 + it * 27].count == if (it == 0) 6 else it + 1 } &&
            snapshots.last().drop(991).all { it.isEmpty } && (991..1017).all {
                menu.getSlot(it).item.isEmpty && !menu.getSlot(it).mayPickup(player) && !menu.getSlot(it).mayPlace(ItemStack(Items.CARROT))
            }, "last bank 35 pending is neither visible inventory nor extra storage while all ready siblings remain visible")
        menu.carried = ItemStack(Items.CARROT, 3)
        for (tokens in listOf(readyTokens, readyTokens + last.token)) for (slot in listOf(991, 1017)) {
            check(!CarriedContainerAccess.click(player, tokens, slot, 0, ClickType.PICKUP) &&
                !CarriedContainerAccess.click(player, tokens, slot, 0, ClickType.SWAP) &&
                !CarriedContainerAccess.click(player, tokens, slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT),
                "pending final cells reject pickup, swap and drag regardless of supplied token set")
            menu.broadcastFullState()
            check(snapshots.last().size == 1018 && snapshots.last().drop(991).all { it.isEmpty } &&
                snapshots.last()[46].count == 6 && menu.carried.count == 3, "rejected-click outward resync never reveals final pending backing or loses cursor")
        }
        menu.carried = ItemStack.EMPTY
        check(CarriedContainerAccess.click(player, readyTokens, 46, 1, ClickType.PICKUP) && menu.carried.count == 3 &&
            deltas[46]?.count == 3 && deltas.filterKeys { it >= 991 }.values.all { it.isEmpty },
            "differential synchronization preserves the same pending barrier and usable siblings")
        player.inventory.setItem(35, player.inventory.getItem(35).copy())
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(last.token)) &&
            CarriedContainerAccess.accesses(player).map { it.token } == readyTokens &&
            player.inventory.getItem(35).get(DataComponents.CONTAINER) == savedLast,
            "a replaced pending final source never revives on late Ready or writes back to another source")
        menu.broadcastFullState()
        check(snapshots.last().size == 1018 && snapshots.last().drop(991).all { it.isEmpty } &&
            snapshots.last()[46].count == 3 && menu.carried.count == 3 &&
            (1..34).all { snapshots.last()[46 + it * 27].count == it + 1 },
            "the empty revoked last bank and all 35 ready siblings retain independent outward state")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun twoShulkersAndEnderOpenTogetherWithIndependentContents(helper: GameTestHelper) {
        val player = player(helper)
        for ((index, item) in listOf(Items.APPLE, Items.CARROT).withIndex()) {
            val contents = NonNullList.withSize(27, ItemStack.EMPTY)
            contents[0] = ItemStack(item, index + 3)
            player.inventory.setItem(9 + index, ItemStack(if (index == 0) Items.RED_SHULKER_BOX else Items.BLUE_SHULKER_BOX).apply {
                set(DataComponents.CONTAINER, ItemContainerContents.fromItems(contents))
            })
        }
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 2))
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 5))
        for (index in 0..2) {
            val reply = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9 + index, index.toLong() + 1))
            check(reply.status == 0 && reply.token > 0, "two distinct shulkers plus ender must authorize concurrently: source ${9 + index}")
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(reply.token)), "each matching Ready activates its own access")
        }
        check(player.inventoryMenu.getSlot(46).item.`is`(Items.APPLE) && player.inventoryMenu.getSlot(46).item.count == 3 &&
            player.inventoryMenu.getSlot(73).item.`is`(Items.CARROT) && player.inventoryMenu.getSlot(73).item.count == 4 &&
            player.inventoryMenu.getSlot(100).item.`is`(Items.DIAMOND) && player.inventoryMenu.getSlot(100).item.count == 5 &&
            player.inventoryMenu.carried.isEmpty, "three accesses show independent real contents and share one empty cursor")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun parallelTransfersShareCursorAndClosingFirstBankPreservesAndReusesOnlyThatBank(helper: GameTestHelper) {
        val player = player(helper)
        val sources = (0..1).map { index ->
            val items = NonNullList.withSize(27, ItemStack.EMPTY)
            items[0] = ItemStack(Items.APPLE, if (index == 0) 7 else 3)
            ItemStack(if (index == 0) Items.RED_SHULKER_BOX else Items.BLUE_SHULKER_BOX).apply {
                set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
            }.also { player.inventory.setItem(9 + index, it) }
        }
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 2))
        player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        val opened = (9..11).map { index ->
            CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(index, index.toLong())).also {
                check(it.status == 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)), "parallel handshake")
            }
        }
        val tokens = opened.map { it.token }
        val menu = player.inventoryMenu
        val originalSlots = menu.slots.toList()
        fun pickup(slot: Int, button: Int) = check(CarriedContainerAccess.click(player, tokens, slot, button, ClickType.PICKUP), "parallel pickup $slot/$button")
        pickup(46, 1) // Seven -> three in A, four on the one cursor.
        pickup(73, 1) // One to B.
        pickup(100, 0) // Remaining three to real ender inventory.
        check(menu.carried.isEmpty && menu.getSlot(46).item.count == 3 && menu.getSlot(73).item.count == 4 &&
            player.enderChestInventory.getItem(0).count == 8, "cross-bank left/right transfers conserve all fifteen apples")
        pickup(73, 0)
        pickup(12, 1)
        pickup(47, 0)
        check(menu.carried.isEmpty && player.inventory.getItem(12).count == 1 && menu.getSlot(47).item.count == 3 &&
            sources[0].get(DataComponents.CONTAINER)!!.getStackInSlot(1).count == 3 && sources[1].get(DataComponents.CONTAINER) == ItemContainerContents.EMPTY,
            "both shulkers write to their own references, with one shared cursor")
        CarriedContainerAccess.close(player, opened[0].token)
        check(CarriedContainerAccess.accesses(player).map { it.token } == tokens.drop(1) &&
            originalSlots.indices.all { menu.getSlot(it) === originalSlots[it] } && menu.getSlot(100).item.count == 8,
            "closing A preserves sibling tokens, slot identities and contents")
        menu.carried = ItemStack(Items.APPLE, 1)
        menu.clicked(12, 0, ClickType.PICKUP_ALL, player)
        check(menu.carried.count == 1 && player.enderChestInventory.getItem(0).count == 8,
            "closing one bank cannot expose siblings to unversioned native scans")
        menu.carried = ItemStack.EMPTY
        val reused = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 12))
        check(reused.bankId == 0 && reused.token != opened[0].token && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(reused.token)), "only first free bank is reused")
        check(!CarriedContainerAccess.click(player, tokens, 46, 0, ClickType.PICKUP) &&
            !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened[0].token)), "old generation cannot operate reused bank")
        CarriedContainerAccess.close(player, opened[0].token)
        check(CarriedContainerAccess.accesses(player).map { it.token }.toSet() == (tokens.drop(1) + reused.token).toSet() &&
            originalSlots.indices.all { menu.getSlot(it) === originalSlots[it] } && menu.getSlot(46).item.count == 3 && menu.getSlot(47).item.count == 3 &&
            menu.getSlot(100).item.count == 8 && player.inventory.getItem(12).count == 1, "late Close cannot detach the replacement or misbind any source")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun readySiblingRemainsVisibleWhilePendingEmptyAndRevokedBanksCannotStoreOrLeak(helper: GameTestHelper) {
        val player = player(helper)
        val menu = player.inventoryMenu
        for (index in 9..10) {
            val items = NonNullList.withSize(27, ItemStack.EMPTY)
            items[0] = ItemStack(Items.APPLE, if (index == 9) 6 else 13)
            player.inventory.setItem(index, ItemStack(Items.SHULKER_BOX).apply { set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items)) })
        }
        val snapshots = mutableListOf<List<ItemStack>>()
        val deltas = mutableMapOf<Int, ItemStack>()
        menu.setSynchronizer(object : ContainerSynchronizer {
            override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                snapshots.add(items.map { it.copy() })
            }
            override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { deltas[slot] = item.copy() }
            override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
            override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
        })
        val a = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
        menu.broadcastFullState()
        check(snapshots.last().size == 46, "first table remains native until Ready")
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(a.token)), "A Ready")
        val b = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(10, 2))
        menu.broadcastFullState()
        check(snapshots.last().size == 1018 && snapshots.last()[46].count == 6 && snapshots.last().drop(73).all { it.isEmpty },
            "B pending neither truncates A nor reveals pending or empty bank contents")
        check((73..1017).all { !menu.getSlot(it).mayPlace(ItemStack(Items.APPLE)) && !menu.getSlot(it).mayPickup(player) },
            "pending and empty cells are never extra storage, including implicit vanilla paths")
        menu.carried = ItemStack(Items.CARROT, 3)
        for (tokens in listOf(listOf(a.token), listOf(a.token, b.token))) for (slot in listOf(73, 100)) {
            check(!CarriedContainerAccess.click(player, tokens, slot, 0, ClickType.PICKUP) &&
                !CarriedContainerAccess.click(player, tokens, slot, 0, ClickType.SWAP) &&
                !CarriedContainerAccess.click(player, tokens, slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT), "non-Ready bank cannot accept any intent")
            menu.broadcastFullState() // same outward rejection resync as the packet handler
            check(snapshots.last()[46].count == 6 && snapshots.last().drop(73).all { it.isEmpty } && menu.carried.count == 3,
                "rejected resync preserves A and cursor without exposing B")
        }
        menu.carried = ItemStack.EMPTY
        check(CarriedContainerAccess.click(player, listOf(a.token), 46, 1, ClickType.PICKUP), "A remains usable while B pending")
        check(deltas[46]?.count == 3 && deltas.filterKeys { it >= 73 }.values.all { it.isEmpty } && menu.carried.count == 3,
            "differential sync updates only A's real contents")
        val replacement = player.inventory.getItem(10).copy()
        player.inventory.setItem(10, replacement)
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(b.token)) &&
            CarriedContainerAccess.accesses(player).map { it.token } == listOf(a.token) && menu.getSlot(46).item.count == 3,
            "replacing pending B revokes only B and cannot revive it")
        menu.broadcastFullState()
        check(snapshots.last().drop(73).all { it.isEmpty } && menu.carried.count == 3, "revoked bank and complete resync remain empty")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun exactReadyTokenSetsAndDuplicateSourcesKeepTwoRealPlayersIndependent(helper: GameTestHelper) {
        val first = player(helper)
        val second = player(helper)
        first.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        second.enderChestInventory.setItem(0, ItemStack(Items.EMERALD, 8))
        val trio = openTrio(first).map { it.token }
        val b = openTrio(second).map { it.token }
        first.inventory.setItem(12, ItemStack(Items.SHULKER_BOX))
        first.inventory.setItem(13, ItemStack(Items.ENDER_CHEST, 2))
        val duplicateBox = CarriedContainerPackets.openOnServer(first, CarriedContainerPackets.Open(9, 12))
        val duplicateEnder = CarriedContainerPackets.openOnServer(first, CarriedContainerPackets.Open(13, 13))
        val fourth = CarriedContainerPackets.openOnServer(first, CarriedContainerPackets.Open(12, 14))
        check(duplicateBox.status == 3 && duplicateEnder.status == 3 &&
            listOf(duplicateBox, duplicateEnder).all { it.token == 0L && it.bankId == -1 } && fourth.status == 0 &&
            CarriedContainerPackets.readyOnServer(first, CarriedContainerPackets.Ready(fourth.token)) && CarriedContainerAccess.accesses(first).size == 4,
            "duplicate sources and singleton ender are denied without sibling tokens, but a fourth distinct source succeeds")
        val a = trio + fourth.token
        val rejected = listOf(emptyList(), a.take(1), a.drop(1), listOf(a[0], a[0], a[2]), a + Long.MAX_VALUE,
            listOf(a[0], a[1], Long.MAX_VALUE), b, listOf(a[0], b[1], a[2]))
        for (tokens in rejected) for (slot in listOf(12, 46, 73, 100, 127, -999)) {
            check(!CarriedContainerAccess.click(first, tokens, slot, 0, ClickType.PICKUP), "partial, repeated, extra, forged or foreign set cannot authorize any menu slot")
        }
        check(!CarriedContainerAccess.click(second, a, 100, 0, ClickType.PICKUP), "foreign whole set rejected for second player")
        CarriedContainerAccess.close(second, a[0])
        check(CarriedContainerAccess.accesses(second).map { it.token } == b && first.inventoryMenu.carried.isEmpty && second.inventoryMenu.carried.isEmpty,
            "foreign Close and all denied intents leave both players intact")
        check(CarriedContainerAccess.click(first, a.reversed(), 100, 1, ClickType.PICKUP) &&
            first.inventoryMenu.carried.`is`(Items.DIAMOND) && first.inventoryMenu.carried.count == 3 && first.enderChestInventory.getItem(0).count == 3 &&
            second.inventoryMenu.getSlot(100).item.`is`(Items.EMERALD) && second.enderChestInventory.getItem(0).count == 8,
            "set order is irrelevant; only sending player's real inventory and cursor change")
        CarriedContainerAccess.closeMenu(first.inventoryMenu)
        check(CarriedContainerAccess.accesses(first).isEmpty() && first.inventoryMenu.carried.count == 3 &&
            first.inventoryMenu.slots.drop(46).all { it.item.isEmpty } && first.enderChestInventory.getItem(0).count == 3 &&
            CarriedContainerAccess.accesses(second).map { it.token } == b && second.inventoryMenu.getSlot(46).item.count == 4,
            "menu-wide cleanup detaches all of this player's views without clearing real contents or siblings of another player")
        second.health = 0f
        CarriedContainerAccess.check(second)
        check(CarriedContainerAccess.accesses(second).isEmpty() && second.enderChestInventory.getItem(0).count == 8 &&
            second.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4,
            "death removes every authorization without clearing source inventories")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun allThreeAttachedShiftRoutesReturnOnlyToPlayerAndNativeShiftEquipmentAndCraftingRemain(helper: GameTestHelper) {
        val player = player(helper)
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val tokens = openTrio(player).map { it.token }
        val menu = player.inventoryMenu
        val nativeSlots = menu.slots.take(46)
        for ((slot, item, count) in listOf(Triple(46, Items.APPLE, 4), Triple(73, Items.CARROT, 5), Triple(100, Items.DIAMOND, 6))) {
            val others = listOf(46, 73, 100).filter { it != slot }.associateWith { menu.getSlot(it).item.copy() }
            check(CarriedContainerAccess.click(player, tokens, slot, 0, ClickType.QUICK_MOVE), "attached Shift $slot")
            check(menu.getSlot(slot).item.isEmpty && (0..35).sumOf { index ->
                player.inventory.getItem(index).let { if (it.`is`(item)) it.count else 0 }
            } == count && others.all { (index, stack) -> ItemStack.matches(stack, menu.getSlot(index).item) },
                "each bank Shift returns to player inventory, never a sibling bank")
        }
        player.inventory.setItem(12, ItemStack(Items.STONE, 2))
        check(CarriedContainerAccess.click(player, tokens, 12, 0, ClickType.QUICK_MOVE) && player.inventory.getItem(12).isEmpty &&
            (0..8).sumOf { if (player.inventory.getItem(it).`is`(Items.STONE)) player.inventory.getItem(it).count else 0 } == 2,
            "original main Shift still goes to hotbar rather than a carried bank")
        val hotbarIndex = (0..8).single { player.inventory.getItem(it).`is`(Items.STONE) }
        check(CarriedContainerAccess.click(player, tokens, hotbarIndex + 36, 0, ClickType.QUICK_MOVE) && player.inventory.getItem(hotbarIndex).isEmpty &&
            (9..35).sumOf { if (player.inventory.getItem(it).`is`(Items.STONE)) player.inventory.getItem(it).count else 0 } == 2,
            "original hotbar Shift still goes to main inventory")
        player.inventory.setItem(13, ItemStack(Items.DIAMOND_BOOTS))
        check(CarriedContainerAccess.click(player, tokens, 13, 0, ClickType.QUICK_MOVE) && menu.getSlot(8).item.`is`(Items.DIAMOND_BOOTS),
            "native equipment Slot and auto-equip semantics remain")
        var crafted = 0
        val callback = Consumer<PlayerEvent.ItemCraftedEvent> { event ->
            if (event.entity === player) {
                check(event.crafting.`is`(Items.OAK_PLANKS) && event.crafting.count == 4 && event.inventory === menu.craftSlots,
                    "native craft event receives real result and matrix")
                crafted++
            }
        }
        NeoForge.EVENT_BUS.addListener(callback)
        try {
            menu.getSlot(1).set(ItemStack(Items.OAK_LOG, 3))
            check(CarriedContainerAccess.click(player, tokens, 0, 0, ClickType.QUICK_MOVE), "native Shift craft via parallel token set")
            check(menu.getSlot(1).item.isEmpty && menu.getSlot(0).item.isEmpty && crafted == 3 &&
                (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.OAK_PLANKS)) player.inventory.getItem(it).count else 0 } == 12 &&
                menu.carried.isEmpty && menu.slots.drop(46).all { it.item.isEmpty } &&
                nativeSlots.indices.all { menu.getSlot(it) === nativeSlots[it] } && CarriedContainerAccess.accesses(player).map { it.token } == tokens,
                "craft callbacks consume three logs and yield twelve planks without guessing a carried target or rebuilding native slots")
        } finally { NeoForge.EVENT_BUS.unregister(callback) }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceMovesReplacementsCountsAndIndependentSwitchesRevokeOnlyTheirOwnAccess(helper: GameTestHelper) {
        for (action in 0..3) {
            val player = player(helper)
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
            val opened = openTrio(player)
            val tokens = opened.map { it.token }.toMutableList()
            var sourceIndex = 9
            val original = player.inventory.getItem(9)
            original.set(DataComponents.CUSTOM_NAME, Component.literal(UUID.randomUUID().toString()))
            val identity = original.copy()
            val contents = original.get(DataComponents.CONTAINER)
            if (action == 2) {
                CarriedContainerAccess.close(player, tokens[0])
                player.inventory.setItem(9, ItemStack.EMPTY)
                player.inventory.setItem(0, original)
                val next = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(0, 12))
                check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(next.token)), "hotbar source reopened")
                tokens[0] = next.token
                sourceIndex = 0
            }
            val type = listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.SWAP, ClickType.THROW)[action]
            check(CarriedContainerAccess.click(player, tokens, if (action == 2) 12 else sourceIndex, 0, type), "source movement remains allowed")
            val sourcePortions = (0..35).map { player.inventory.getItem(it) } + player.inventoryMenu.carried +
                helper.level.getEntitiesOfClass(ItemEntity::class.java, AABB(player.blockPosition()).inflate(5.0)).map { it.item }
            val moved = sourcePortions.filter { ItemStack.isSameItemSameComponents(it, identity) }
            check(CarriedContainerAccess.accesses(player).map { it.token }.toSet() == tokens.drop(1).toSet() &&
                moved.sumOf { it.count } == 1 && moved.all { it.get(DataComponents.CONTAINER) == contents } && player.inventoryMenu.getSlot(73).item.count == 5 &&
                player.inventoryMenu.getSlot(100).item.count == 6 && player.enderChestInventory.getItem(0).count == 6,
                "source action=$action revokes only A, conserves its contents and preserves both siblings")
            when (action) {
                0 -> check(ItemStack.matches(player.inventoryMenu.carried, identity) && player.inventory.getItem(9).isEmpty, "source pickup proceeds")
                1 -> check(player.inventory.getItem(9).isEmpty && (0..8).any { ItemStack.matches(player.inventory.getItem(it), identity) }, "source Shift proceeds normally")
                2 -> check(player.inventory.getItem(12) === original && player.inventory.getItem(0).isEmpty, "source number swap proceeds")
                3 -> check(player.inventory.getItem(9).isEmpty && original.isEmpty, "source throw proceeds")
            }
        }
        val player = player(helper)
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val opened = openTrio(player)
        player.inventory.setItem(10, player.inventory.getItem(10).copy())
        check(CarriedContainerAccess.accesses(player).map { it.token } == listOf(opened[0].token, opened[2].token) &&
            player.inventoryMenu.getSlot(46).item.count == 4 && player.inventoryMenu.getSlot(100).item.count == 6 &&
            !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened[1].token)), "same-content replacement invalidates only B's reference")
        val enderSource = player.inventory.getItem(11)
        enderSource.shrink(1)
        enderSource.grow(1)
        check(CarriedContainerAccess.accesses(player).map { it.token } == listOf(opened[0].token) && player.inventoryMenu.getSlot(46).item.count == 4 &&
            player.enderChestInventory.getItem(0).count == 6, "any ender count mutation invalidates only ender, even restored before tick")
        val shulkerEnabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
        val enderEnabled = CarriedContainerConfig.ENDER_ACCESS_ENABLED.get()
        try {
            val other = player(helper)
            val trio = openTrio(other)
            CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(false)
            CarriedContainerAccess.check(other)
            check(CarriedContainerAccess.accesses(other).map { it.token } == trio.take(2).map { it.token }, "ender switch preserves both boxes")
            CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(true)
            val reopened = CarriedContainerPackets.openOnServer(other, CarriedContainerPackets.Open(11, 12))
            check(CarriedContainerPackets.readyOnServer(other, CarriedContainerPackets.Ready(reopened.token)), "ender explicitly reopened")
            CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(false)
            CarriedContainerAccess.check(other)
            check(CarriedContainerAccess.accesses(other).map { it.token } == listOf(reopened.token) &&
                other.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 &&
                other.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5, "shulker switch preserves ender and each independent component")
        } finally {
            CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(shulkerEnabled)
            CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(enderEnabled)
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun swappingTwoActiveSourcesRevokesBothBeforeMovementAndLeavesThirdAccessIntact(helper: GameTestHelper) {
        val player = player(helper)
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val opened = openTrio(player)
        val menu = player.inventoryMenu
        val sourceA = player.inventory.getItem(9)
        val sourceB = player.inventory.getItem(10)
        CarriedContainerAccess.close(player, opened[0].token)
        player.inventory.setItem(9, ItemStack.EMPTY)
        player.inventory.setItem(0, sourceA)
        val hotbarA = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(0, 12))
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(hotbarA.token)), "A explicitly reopened in hotbar")
        val tokens = listOf(hotbarA.token, opened[1].token, opened[2].token)
        menu.carried = ItemStack(Items.CARROT, 7)
        check(CarriedContainerAccess.click(player, tokens, 47, 1, ClickType.PICKUP) &&
            CarriedContainerAccess.click(player, tokens, 74, 0, ClickType.PICKUP), "both boxes receive independent committed edits")
        val contentsA = sourceA.get(DataComponents.CONTAINER)
        val contentsB = sourceB.get(DataComponents.CONTAINER)
        val slots = menu.slots.toList()
        menu.carried = ItemStack(Items.APPLE, 2)
        check(CarriedContainerAccess.click(player, tokens, 10, 0, ClickType.SWAP), "one number exchange touches both active sources")
        check(player.inventory.getItem(10) === sourceA && player.inventory.getItem(0) === sourceB &&
            sourceA.get(DataComponents.CONTAINER) == contentsA && sourceB.get(DataComponents.CONTAINER) == contentsB &&
            contentsA!!.getStackInSlot(0).count == 4 && contentsA.getStackInSlot(1).count == 1 &&
            contentsB!!.getStackInSlot(0).count == 5 && contentsB.getStackInSlot(1).count == 6,
            "both normal source movements preserve their own committed inventories, never cross-write")
        check(CarriedContainerAccess.accesses(player).map { it.token } == listOf(opened[2].token) &&
            (46..99).all { menu.getSlot(it).item.isEmpty && !menu.getSlot(it).mayPickup(player) && !menu.getSlot(it).mayPlace(ItemStack(Items.APPLE)) } &&
            menu.getSlot(100).item.count == 6 && menu.carried.`is`(Items.APPLE) && menu.carried.count == 2 &&
            slots.indices.all { menu.getSlot(it) === slots[it] },
            "both revoked banks finish empty while third token, backing, slot identities and shared cursor survive")
        check(!CarriedContainerAccess.click(player, tokens, 100, 0, ClickType.PICKUP) &&
            !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(hotbarA.token)) &&
            !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened[1].token)), "old set and both late Ready requests stay revoked")
        CarriedContainerAccess.close(player, hotbarA.token)
        CarriedContainerAccess.close(player, opened[1].token)
        menu.carried = ItemStack.EMPTY
        check(CarriedContainerAccess.click(player, listOf(opened[2].token), 100, 1, ClickType.PICKUP) &&
            player.enderChestInventory.getItem(0).count == 3 && menu.carried.`is`(Items.DIAMOND) && menu.carried.count == 3,
            "remaining ender bank is still interactable with its exact current set")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun hotbarShulkerSourceSwapIntoSiblingEnderBankKeepsSiblingsAndFullyCorrectsPrediction(helper: GameTestHelper) {
        for (occupied in listOf(false, true)) {
            val player = player(helper)
            val menu = player.inventoryMenu
            if (occupied) player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
            // This is a real vanilla InventoryMenu predicting into local mirrors, not
            // a replacement interaction implementation. Only outgoing synchronization is captured.
            val predictionPlayer = helper.makeMockPlayer(GameType.SURVIVAL)
            val prediction = predictionPlayer.inventoryMenu
            check(CarriedContainerAccess.ensureSlots(prediction), "prediction has the full stable table")
            CarriedContainerAccess.setClientBank(prediction, 0, CarriedKind.SHULKER)
            CarriedContainerAccess.setClientBank(prediction, 1, CarriedKind.SHULKER)
            CarriedContainerAccess.setClientBank(prediction, 2, CarriedKind.ENDER)
            val fullSnapshots = mutableListOf<Int>()
            menu.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                    fullSnapshots.add(items.size)
                    items.forEachIndexed { index, item ->
                        // Avoid unrelated server recipe callbacks in the predictor's ServerLevel.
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
            val opened = openTrio(player)
            val sourceA = player.inventory.getItem(9)
            val sourceB = player.inventory.getItem(10)
            CarriedContainerAccess.close(player, opened[0].token)
            player.inventory.setItem(9, ItemStack.EMPTY)
            player.inventory.setItem(0, sourceA)
            val hotbarA = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(0, 12))
            check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(hotbarA.token)), "hotbar A explicitly authorizes")
            val tokens = listOf(hotbarA.token, opened[1].token, opened[2].token)
            menu.carried = ItemStack(Items.EMERALD, 2)
            check(CarriedContainerAccess.click(player, tokens, 47, 0, ClickType.PICKUP), "A edits are committed before moving the source")
            val committedA = sourceA.get(DataComponents.CONTAINER)
            val committedB = sourceB.get(DataComponents.CONTAINER)
            val serverSlots = menu.slots.toList()
            menu.carried = ItemStack(Items.APPLE, 2)
            menu.broadcastFullState()
            val snapshotsBeforeSwap = fullSnapshots.size
            prediction.clicked(100, 0, ClickType.SWAP, predictionPlayer)
            check(prediction.getSlot(100).item.`is`(Items.RED_SHULKER_BOX) &&
                (if (occupied) predictionPlayer.inventory.getItem(0).count == 6 else predictionPlayer.inventory.getItem(0).isEmpty),
                "native prediction exchanges the shulker source into the sibling ender cell")
            check(CarriedContainerAccess.click(player, tokens, 100, 0, ClickType.SWAP), "exact set authorizes the complete source exchange")
            check(player.enderChestInventory.getItem(0) === sourceA && sourceA.get(DataComponents.CONTAINER) == committedA &&
                committedA!!.getStackInSlot(0).count == 4 && committedA.getStackInSlot(1).count == 2 &&
                (if (occupied) player.inventory.getItem(0).`is`(Items.DIAMOND) && player.inventory.getItem(0).count == 6 else player.inventory.getItem(0).isEmpty),
                "real ender storage receives only A's committed source; the exchanged item is conserved")
            check(CarriedContainerAccess.accesses(player).map { it.token } == tokens.drop(1) &&
                menu.slots.drop(46).take(27).all { it.item.isEmpty } && menu.getSlot(73).item.count == 5 &&
                sourceB.get(DataComponents.CONTAINER) == committedB && player.inventory.getItem(11).count == 3 &&
                serverSlots.indices.all { menu.getSlot(it) === serverSlots[it] }, "only A ends; B and ender keep their tokens, contents and stable slots")
            check(fullSnapshots.size > snapshotsBeforeSwap && fullSnapshots.last() == 1018 &&
                (0 until 1018).all { ItemStack.matches(prediction.getSlot(it).item, menu.getSlot(it).item) } &&
                ItemStack.matches(prediction.carried, menu.carried) && menu.carried.`is`(Items.APPLE) && menu.carried.count == 2,
                "a final complete outward snapshot corrects all predicted slots and retains the independent shared cursor")
            check(!CarriedContainerAccess.click(player, tokens, 100, 0, ClickType.PICKUP), "old set cannot touch remaining siblings")
            check(CarriedContainerAccess.click(player, tokens.drop(1), 101, 0, ClickType.PICKUP), "current sibling set remains usable")
            CarriedContainerAccess.close(player, opened[2].token)
            check(CarriedContainerAccess.accesses(player).map { it.token } == listOf(opened[1].token) &&
                player.enderChestInventory.getItem(0) === sourceA && player.enderChestInventory.getItem(1).count == 2 && menu.carried.isEmpty,
                "ending the sibling ender view never clears its actual deposited contents")
        }
        helper.succeed()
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
            check(CarriedContainerAccess.ensureSlots(prediction), "prediction has the confirmed slot table")
            CarriedContainerAccess.setClientBank(prediction, 0, CarriedKind.ENDER)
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
            val opened = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(0, 1))
            check(opened.status == 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.token)),
                "real network handshake authorizes the ender bank")
            prediction.clicked(46, 0, ClickType.SWAP, predictionPlayer)
            check(prediction.getSlot(46).item.count == 4 &&
                if (occupied) predictionPlayer.inventory.getItem(0).count == 5 else predictionPlayer.inventory.getItem(0).isEmpty,
                "vanilla prediction moves the source into the accessed cell")

            check(clickWithOnlyToken(player, opened.token, 46, 0, ClickType.SWAP), "tokened swap is processed")
            check(player.enderChestInventory.getItem(0) === source &&
                (if (occupied) player.inventory.getItem(0).`is`(Items.APPLE) && player.inventory.getItem(0).count == 5
                 else player.inventory.getItem(0).isEmpty),
                "tokened hotbar source swap must complete against the real ender backing before detach")
            check(CarriedContainerAccess.accesses(player).isEmpty() &&
                !clickWithOnlyToken(player, opened.token, 46, 0, ClickType.SWAP) &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.token)) &&
                source.count == 4 && source.get(DataComponents.CONTAINER) == sourceContents,
                "swap revokes the old token without source-component writeback")
            check(player.inventoryMenu.carried.`is`(Items.CARROT) && player.inventoryMenu.carried.count == 2 &&
                prediction.carried.`is`(Items.CARROT) && prediction.carried.count == 2,
                "both sides retain the unchanged shared cursor")
            check((0 until 1018).all { index -> ItemStack.matches(prediction.getSlot(index).item, player.inventoryMenu.getSlot(index).item) },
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
        val pending = CarriedContainerPackets.openOnServer(first, CarriedContainerPackets.Open(0, 1))
        check(!clickWithOnlyToken(first, pending.token, 46, 0, ClickType.SWAP) &&
            !CarriedContainerPackets.readyOnServer(first, CarriedContainerPackets.Ready(pending.token + 1)) &&
            first.inventoryMenu.slots.size == 46 && first.inventory.getItem(0) === source,
            "pending or forged Ready cannot enable a source swap")
        check(CarriedContainerPackets.readyOnServer(first, CarriedContainerPackets.Ready(pending.token)), "first matching Ready")

        val second = player(helper)
        val otherSource = ItemStack(Items.ENDER_CHEST, 7)
        second.inventory.setItem(0, otherSource)
        second.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 3))
        second.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        val other = CarriedContainerPackets.openOnServer(second, CarriedContainerPackets.Open(0, 1))
        check(CarriedContainerPackets.readyOnServer(second, CarriedContainerPackets.Ready(other.token)), "second matching Ready")
        check(!clickWithOnlyToken(first, other.token, 46, 0, ClickType.SWAP) &&
            !clickWithOnlyToken(second, pending.token, 46, 0, ClickType.SWAP) &&
            !clickWithOnlyToken(first, Long.MAX_VALUE, 46, 0, ClickType.SWAP) &&
            CarriedContainerAccess.accesses(first).single().token == pending.token && CarriedContainerAccess.accesses(second).single().token == other.token,
            "foreign and forged Click cannot exchange or revoke the authorized sources")

        first.inventoryMenu.clicked(46, 0, ClickType.SWAP, first)
        check(first.inventory.getItem(0) === source && first.enderChestInventory.getItem(0).count == 5 &&
            first.inventoryMenu.carried.count == 2 &&
            !clickWithOnlyToken(first, pending.token, 46, 0, ClickType.SWAP) &&
            !CarriedContainerPackets.readyOnServer(first, CarriedContainerPackets.Ready(pending.token)),
            "unversioned appended-slot swap cannot move the source, and its invalidated token stays stale")
        val late = CarriedContainerPackets.openOnServer(first, CarriedContainerPackets.Open(0, 2))
        check(late.token > pending.token && !clickWithOnlyToken(first, late.token, 46, 0, ClickType.SWAP),
            "reopened pending bank cannot exchange before Ready")
        CarriedContainerAccess.close(first, late.token)
        check(!CarriedContainerPackets.readyOnServer(first, CarriedContainerPackets.Ready(late.token)) &&
            !clickWithOnlyToken(first, late.token, 46, 0, ClickType.SWAP) && first.inventory.getItem(0) === source &&
            first.enderChestInventory.getItem(0).count == 5 && first.inventoryMenu.carried.count == 2,
            "late requests after Close cannot revive a stable operation")

        check(clickWithOnlyToken(second, other.token, 9, 0, ClickType.SWAP) &&
            CarriedContainerAccess.accesses(second).isEmpty() && second.inventory.getItem(9) === otherSource &&
            second.inventory.getItem(0).isEmpty && second.enderChestInventory.getItem(0).count == 3 &&
            second.inventoryMenu.carried.count == 2, "ordinary player-slot source swaps still move normally")

        val shulkerPlayer = player(helper)
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        items[0] = ItemStack(Items.APPLE, 6)
        val contents = ItemContainerContents.fromItems(items)
        val shulker = ItemStack(Items.SHULKER_BOX).apply { set(DataComponents.CONTAINER, contents) }
        shulkerPlayer.inventory.setItem(0, shulker)
        val box = CarriedContainerPackets.openOnServer(shulkerPlayer, CarriedContainerPackets.Open(0, 1))
        check(CarriedContainerPackets.readyOnServer(shulkerPlayer, CarriedContainerPackets.Ready(box.token)), "shulker matching Ready")
        check(clickWithOnlyToken(shulkerPlayer, box.token, 46, 0, ClickType.SWAP) &&
            CarriedContainerAccess.accesses(shulkerPlayer).isEmpty() && shulkerPlayer.inventory.getItem(0) === shulker &&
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
        val reply = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
        check(reply.status == 0 && reply.token > 0, "direct stacked ender source must authorize")
        check(player.inventoryMenu.slots.size == 46 &&
            !clickWithOnlyToken(player, reply.token, 46, 0, ClickType.PICKUP), "Ready barrier keeps native menu")
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(reply.token)), "matching Ready activates ender access")
        check(player.inventoryMenu.slots.size == 1018 && player.inventoryMenu.getSlot(46).item.count == 5,
            "exactly 27 slots show the player's real ender inventory, not source contents")
        clickWithOnlyToken(player, reply.token, 46, 1, ClickType.PICKUP)
        check(player.inventoryMenu.carried.count == 3 && player.enderChestInventory.getItem(0).count == 2,
            "pickup immediately changes real ender inventory and the shared cursor")
        clickWithOnlyToken(player, reply.token, 47, 0, ClickType.PICKUP)
        check(player.enderChestInventory.getItem(1).count == 3 && player.inventoryMenu.carried.isEmpty,
            "deposit immediately reaches the real inventory")
        player.enderChestInventory.setItem(2, ItemStack(Items.CARROT, 7))
        check(player.inventoryMenu.getSlot(48).item.count == 7, "external ender mutation is immediately visible")
        CarriedContainerAccess.close(player, reply.token)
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
        val token = CarriedContainerAccess.open(player, 9)
        check(token > 0, "ender opened")
        source.shrink(1)
        source.grow(1) // A tick/count snapshot cannot detect this split and merge.
        check(CarriedContainerAccess.accesses(player).isEmpty() && source.count == 4 &&
            player.enderChestInventory.getItem(0).count == 5 &&
            !clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP),
            "any actual count mutation must revoke immediately, even before a restoring merge")
        val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
        source.grow(1)
        source.shrink(1)
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)),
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
        val token = CarriedContainerAccess.open(player, 0)
        check(clickWithOnlyToken(player, token, 46, 0, ClickType.QUICK_MOVE), "real native Shift processed")
        check(CarriedContainerAccess.accesses(player).isEmpty() && source.count == 64 &&
            player.enderChestInventory.getItem(0).count == 1 && player.inventoryMenu.carried.count == 2 &&
            (46..72).all { player.inventoryMenu.getSlot(it).item.isEmpty },
            "indirect source merge revokes but the authorized transfer retains its real remainder and cursor")
        check(!clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP), "revoked click cannot touch remainder")

        // Observe revocation at the outward menu synchronization seam, while the source
        // still has its old count. A post-tick or post-mutation check cannot satisfy this.
        CarriedContainerAccess.open(player, 0)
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
        val opened = CarriedContainerAccess.open(player, 0)
        source.setCount(4)
        check(CarriedContainerAccess.accesses(player).single().token == opened, "setting the same count is not a mutation")
        check(player.inventory.add(ItemStack(Items.ENDER_CHEST, 2)) && source.count == 6,
            "vanilla Inventory.addResource merges a pickup into the original source")
        source.shrink(2) // restore before asking for token, ruling out a tick-only check
        check(CarriedContainerAccess.accesses(player).isEmpty() && player.inventory.getItem(0) === source,
            "automatic merge revokes without replacing or locking the source")
        CarriedContainerAccess.open(player, 0)
        check(ContainerHelper.clearOrCountMatchingItems(player.inventory, { it.`is`(Items.ENDER_CHEST) }, 1, false) == 1 &&
            source.count == 3, "vanilla partial clear shrinks in place")
        source.grow(1)
        check(CarriedContainerAccess.accesses(player).isEmpty() && player.enderChestInventory.getItem(0).count == 5,
            "partial clear revokes immediately, not after a tick")
        val next = CarriedContainerAccess.open(player, 0)
        check(next > opened, "explicit reopening is possible after ordinary mutations")
        val split = source.split(1)
        check(split.count == 1 && source.count == 3 && CarriedContainerAccess.accesses(player).isEmpty(),
            "direct splitting keeps both portions and ends access")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun enrollingEnderSourceCancelsNativeDragAndPreservesEntireCursor(helper: GameTestHelper) {
        val player = player(helper)
        val source = ItemStack(Items.ENDER_CHEST, 4)
        player.inventory.setItem(9, source)
        player.inventory.setItem(10, ItemStack(Items.APPLE, 3))
        val token = CarriedContainerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.ENDER_CHEST, 8)
        fun drag(slot: Int, phase: Int) = clickWithOnlyToken(player, token, slot,
            AbstractContainerMenu.getQuickcraftMask(phase, 0), ClickType.QUICK_CRAFT)
        check(drag(-999, 0) && drag(47, 1), "drag enrolled a real ender cell")
        check(drag(9, 1), "source enrollment request processed as cancellation")
        check(CarriedContainerAccess.accesses(player).isEmpty() && source.count == 4 &&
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
        val shulkerEnabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
        val enderEnabled = CarriedContainerConfig.ENDER_ACCESS_ENABLED.get()
        try {
            for (shulker in listOf(false, true)) for (ender in listOf(false, true)) {
                CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(shulker)
                CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(ender)
                val player = player(helper)
                player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 3))
                player.inventory.setItem(10, ItemStack(Items.SHULKER_BOX))
                val enderReply = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
                check(enderReply.status == if (ender) 0 else 1, "ender switch is independent of shulker switch")
                if (ender) CarriedContainerAccess.close(player, enderReply.token)
                val shulkerReply = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(10, 2))
                check(shulkerReply.status == if (shulker) 0 else 1, "shulker switch is independent of ender switch")
                if (shulker) CarriedContainerAccess.close(player, shulkerReply.token)
            }
            for (kind in CarriedKind.entries) for (active in listOf(false, true)) {
                CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(true)
                CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(true)
                val player = player(helper)
                player.inventory.setItem(9, ItemStack(if (kind == CarriedKind.ENDER) Items.ENDER_CHEST else Items.SHULKER_BOX))
                player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 6))
                val reply = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
                check(reply.status == 0 && reply.kind == kind, "kind authorized")
                if (active) check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(reply.token)), "active handshake")
                val own = if (kind == CarriedKind.ENDER) CarriedContainerConfig.ENDER_ACCESS_ENABLED else CarriedContainerConfig.SHULKER_ACCESS_ENABLED
                val other = if (kind == CarriedKind.ENDER) CarriedContainerConfig.SHULKER_ACCESS_ENABLED else CarriedContainerConfig.ENDER_ACCESS_ENABLED
                other.set(false)
                CarriedContainerAccess.check(player)
                check(CarriedContainerAccess.accesses(player).single().token == reply.token, "other switch cannot invalidate this access")
                own.set(false)
                CarriedContainerAccess.check(player)
                check(CarriedContainerAccess.accesses(player).isEmpty() &&
                    !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(reply.token)) &&
                    player.enderChestInventory.getItem(0).count == 6,
                    "own switch revokes pending and active access without clearing real storage")
            }
        } finally {
            CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(shulkerEnabled)
            CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(enderEnabled)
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
        val a = CarriedContainerPackets.openOnServer(first, CarriedContainerPackets.Open(9, 1))
        val b = CarriedContainerPackets.openOnServer(second, CarriedContainerPackets.Open(9, 1))
        check(a.token != b.token && a.token > 0 && b.token > 0, "distinct authorizations on identical source indices")
        check(!CarriedContainerPackets.readyOnServer(second, CarriedContainerPackets.Ready(a.token)) &&
            first.inventoryMenu.slots.size == 46 && second.inventoryMenu.slots.size == 46,
            "cross-player Ready cannot expose an ender inventory")
        check(CarriedContainerPackets.readyOnServer(first, CarriedContainerPackets.Ready(a.token)) &&
            CarriedContainerPackets.readyOnServer(second, CarriedContainerPackets.Ready(b.token)), "each player readies their own view")
        check(!clickWithOnlyToken(second, a.token, 46, 0, ClickType.PICKUP) &&
            !clickWithOnlyToken(first, b.token, 46, 0, ClickType.PICKUP) &&
            !clickWithOnlyToken(first, a.token + b.token, 46, 0, ClickType.PICKUP), "foreign and forged clicks denied")
        CarriedContainerAccess.close(second, a.token)
        check(CarriedContainerAccess.accesses(second).single().token == b.token, "foreign Close cannot close another player's access")
        clickWithOnlyToken(first, a.token, 46, 0, ClickType.PICKUP)
        check(first.inventoryMenu.carried.`is`(Items.APPLE) && first.inventoryMenu.carried.count == 4 &&
            first.enderChestInventory.getItem(0).isEmpty && second.enderChestInventory.getItem(0).count == 7 &&
            second.inventoryMenu.getSlot(46).item.`is`(Items.CARROT), "only the sending player's inventory changes")
        val original = second.inventory.getItem(9)
        second.inventory.setItem(9, original.copy())
        check(CarriedContainerAccess.accesses(second).isEmpty() && second.enderChestInventory.getItem(0).count == 7 &&
            !CarriedContainerPackets.readyOnServer(second, CarriedContainerPackets.Ready(b.token)),
            "a same-kind same-count replacement cannot continue the old reference authorization")
        CarriedContainerAccess.close(first, a.token)
        check(first.inventoryMenu.carried.count == 4 && second.inventoryMenu.carried.isEmpty,
            "closing views keeps each cursor isolated")
        helper.succeed()
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun alternatingContainersReuseFirstBankAndChestMenuUsesTheSameEnderStorage(helper: GameTestHelper) {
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
        val box = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(10, 1))
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(box.token)), "first shulker handshake")
        check(!player.inventoryMenu.getSlot(47).mayPlace(ItemStack(Items.SHULKER_BOX)), "shulker retains nested-box restriction")
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 3)
        clickWithOnlyToken(player, box.token, 47, 0, ClickType.PICKUP)
        CarriedContainerAccess.close(player, box.token)

        val snapshots = mutableListOf<Int>()
        player.inventoryMenu.setSynchronizer(object : ContainerSynchronizer {
            override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                snapshots.add(items.size)
            }
            override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) = Unit
            override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
            override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
        })
        val ender = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 2))
        player.inventoryMenu.broadcastFullState()
        check(ender.kind == CarriedKind.ENDER && snapshots.last() == 1018 && player.inventoryMenu.getSlot(46).item.isEmpty &&
            !clickWithOnlyToken(player, box.token, 46, 0, ClickType.PICKUP),
            "confirmed table keeps empty pending slots and rejects old authorization")
        val duplicate = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(11, 3))
        check(duplicate.status == 3 && duplicate.token == 0L && player.inventoryMenu.slots.size == 1018,
            "a second ender source cannot add a module, bank or capacity")
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(box.token)) &&
            CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(ender.token)) && snapshots.last() == 1018,
            "only this ender Ready reveals its existing slot bank")
        player.inventoryMenu.carried = ItemStack(Items.SHULKER_BOX)
        clickWithOnlyToken(player, ender.token, 47, 0, ClickType.PICKUP)
        check(player.enderChestInventory.getItem(1).`is`(Items.SHULKER_BOX) && player.inventoryMenu.carried.isEmpty,
            "ender uses ordinary Slot placement and accepts shulkers")
        clickWithOnlyToken(player, ender.token, 47, 0, ClickType.QUICK_MOVE)
        check(player.enderChestInventory.getItem(1).isEmpty &&
            (0..35).count { player.inventory.getItem(it).`is`(Items.SHULKER_BOX) } == 2,
            "ender Shift transfers only into player inventory")
        CarriedContainerAccess.close(player, ender.token)
        check(player.enderChestInventory.getItem(0).count == 6 && (46..72).all { player.inventoryMenu.getSlot(it).item.isEmpty },
            "detaching an ender view leaves its storage intact")

        // The vanilla block entry uses this exact ChestMenu/backing combination.
        val chest = ChestMenu.threeRows(1, player.inventory, player.enderChestInventory)
        player.containerMenu = chest
        chest.clicked(0, 0, ClickType.PICKUP, player)
        chest.clicked(1, 0, ClickType.PICKUP, player)
        player.doCloseContainer()
        val reopened = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 4))
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(reopened.token)) &&
            player.inventoryMenu.getSlot(46).item.isEmpty && player.inventoryMenu.getSlot(47).item.count == 6,
            "ChestMenu mutations return through the carried view of the same ender inventory")
        clickWithOnlyToken(player, reopened.token, 47, 1, ClickType.PICKUP)
        CarriedContainerAccess.close(player, reopened.token)
        check(player.enderChestInventory.getItem(1).count == 3 && player.inventoryMenu.carried.count == 3,
            "module close preserves real storage and a held cursor")
        player.doCloseContainer()
        check(player.inventoryMenu.carried.isEmpty &&
            (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.DIAMOND)) player.inventory.getItem(it).count else 0 } == 3,
            "GUI close returns the shared cursor once, without clearing ender storage")
        val finalBox = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(10, 5))
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(finalBox.token)) &&
            player.inventoryMenu.getSlot(46).item.count == 2 && player.inventoryMenu.getSlot(47).item.count == 3 &&
            !player.inventoryMenu.getSlot(48).mayPlace(ItemStack(Items.SHULKER_BOX)) && player.inventoryMenu.slots.size == 1018,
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
            val token = CarriedContainerAccess.open(player, sourceIndex)
            val clicked = if (action == 2) 9 else sourceSlot
            val type = listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.SWAP, ClickType.THROW)[action]
            check(clickWithOnlyToken(player, token, clicked, 0, type), "source action processed")
            val held = player.inventoryMenu.carried
            val inventoryCount = (0..35).sumOf { index -> player.inventory.getItem(index).let {
                if (ItemStack.isSameItemSameComponents(it, identity)) it.count else 0
            } }
            val heldCount = if (ItemStack.isSameItemSameComponents(held, identity)) held.count else 0
            val droppedCount = helper.level.getEntitiesOfClass(ItemEntity::class.java,
                AABB(player.blockPosition()).inflate(5.0)).sumOf {
                if (ItemStack.isSameItemSameComponents(it.item, identity)) it.item.count else 0
            }
            check(CarriedContainerAccess.accesses(player).isEmpty() && inventoryCount + heldCount + droppedCount == 4 &&
                player.enderChestInventory.getItem(0).count == 5 && !clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP),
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
        val token = CarriedContainerAccess.open(player, 0)
        player.inventoryMenu.carried = ItemStack(Items.ENDER_CHEST, 1)
        check(clickWithOnlyToken(player, token, 10, 0, ClickType.PICKUP_ALL), "native collection processed")
        check(CarriedContainerAccess.accesses(player).isEmpty() && player.inventory.getItem(0).isEmpty &&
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
        val token = CarriedContainerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.APPLE, 8)
        fun drag(slot: Int, phase: Int) = clickWithOnlyToken(player, token, slot,
            AbstractContainerMenu.getQuickcraftMask(phase, 0), ClickType.QUICK_CRAFT)
        check(drag(-999, 0) && drag(12, 1) && drag(47, 1) && drag(-999, 2), "native cross-module drag processed")
        check(player.inventory.getItem(12).count == 4 && player.enderChestInventory.getItem(1).count == 4 &&
            player.inventoryMenu.carried.isEmpty && source.count == 4 && CarriedContainerAccess.accesses(player).single().token == token,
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
            val denied = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, index.toLong() + 1))
            check(denied.status == 2 && denied.token == 0L && player.inventoryMenu.slots.size == 46,
                "offhand, cursor, internal-container and missing sources cannot authorize ender access")
        }
        val source = ItemStack(Items.ENDER_CHEST, 6)
        player.inventory.setItem(0, source)
        val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(0, 7))
        check(pending.status == 0 && player.inventoryMenu.slots.size == 46, "direct hotbar source grants only pending access")
        CarriedContainerAccess.close(player, pending.token)
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(pending.token)) &&
            player.inventoryMenu.slots.size == 46 && player.enderChestInventory.getItem(0).count == 3 &&
            player.inventoryMenu.carried.count == 4, "late Ready after Close cannot attach or alter inventories")
        val replaced = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(0, 8))
        player.inventory.setItem(0, source.copy())
        check(!CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(replaced.token)) &&
            player.inventoryMenu.slots.size == 46, "a replacement cannot revive pending access even with identical contents")
        val next = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(0, 9))
        check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(next.token)) &&
            player.inventoryMenu.slots.size == 1018, "explicit new hotbar authorization activates one bank")
        player.setGameMode(GameType.CREATIVE)
        CarriedContainerAccess.check(player)
        check(CarriedContainerAccess.accesses(player).isEmpty() &&
            CreativeInventorySlotSelection.slotCountForInventoryTab(player.inventoryMenu, 1018) == 46 &&
            player.inventoryMenu.carried.count == 4 && player.enderChestInventory.getItem(0).count == 3,
            "creative transition ends ender access and still wraps only original inventory slots")
        helper.succeed()
    }
}

package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.server.CarriedKind
import com.nullsora.latticeui.server.CarriedInteractionPackets
import com.nullsora.latticeui.server.carriedStockSnapshot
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
        GameTestCarriedAccess.intent(player, listOf(token), slot, button, type)

    private fun item(menu: AbstractContainerMenu, address: Int): ItemStack = GameTestCarriedAccess.item(menu, address)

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
        lateinit var normal: ServerPlayer
        GameTestPlayers(helper).use { fixture ->
            normal = fixture.create()
            normal.inventory.setItem(9, ItemStack(Items.ENDER_CHEST))
            check(CarriedContainerAccess.open(normal, 9) > 0, "normal probe owns live authority")
        }
        check(helper.level.server.playerList.getPlayer(normal.uuid) == null && normal.isRemoved && !normal.connection.connection.isConnected &&
            CarriedContainerAccess.interactionSlot(normal.inventoryMenu, 46) == null && CarriedContainerAccess.externalSlots(normal.inventoryMenu).isEmpty() &&
            CarriedContainerAccess.accesses(normal).isEmpty(), "normal return removes player, authority and transport before reporting success")

        lateinit var failed: ServerPlayer
        val assertion = GameTestAssertException("expected fixture assertion")
        try {
            GameTestPlayers(helper).use { fixture ->
                failed = fixture.create()
                failed.inventory.setItem(9, ItemStack(Items.ENDER_CHEST))
                check(CarriedContainerAccess.open(failed, 9) > 0, "exception probe begins with live authority")
                throw assertion
            }
        } catch (error: GameTestAssertException) {
            check(error === assertion && error.suppressed.isEmpty(), "original assertion survives teardown without hidden cleanup errors")
        }
        check(helper.level.server.playerList.getPlayer(failed.uuid) == null && failed.isRemoved &&
            !failed.connection.connection.isConnected && CarriedContainerAccess.interactionSlot(failed.inventoryMenu, 46) == null &&
            CarriedContainerAccess.externalSlots(failed.inventoryMenu).isEmpty() && CarriedContainerAccess.accesses(failed).isEmpty(),
            "assertion unwind removes instance, authority and transport")

        for (bodyFails in listOf(false, true)) {
            lateinit var cleanupPlayer: ServerPlayer
            val cleanupError = GameTestAssertException("expected native removed failure")
            val bodyError = GameTestAssertException("expected body failure with failing teardown")
            var removals = 0
            val action: (GameTestPlayers) -> Unit = { fixture ->
                cleanupPlayer = fixture.create()
                cleanupPlayer.containerMenu = object : AbstractContainerMenu(null, 7) {
                    override fun stillValid(player: net.minecraft.world.entity.player.Player) = true
                    override fun quickMoveStack(player: net.minecraft.world.entity.player.Player, index: Int) = ItemStack.EMPTY
                    override fun removed(player: net.minecraft.world.entity.player.Player) {
                        super.removed(player)
                        if (++removals == 1) throw cleanupError
                    }
                }
                cleanupPlayer.inventory.setItem(9, ItemStack(Items.ENDER_CHEST))
                val grant = GameTestCarriedAccess.openOnServer(cleanupPlayer, 9, 1, 7)
                check(grant.token > 0 && GameTestCarriedAccess.readyOnServer(cleanupPlayer, grant.token), "failing cleanup probe has real authority")
                if (bodyFails) throw bodyError
            }
            val error = runCatching {
                if (bodyFails) GameTestPlayers(helper).use(action) else GameTestPlayers.run(helper, action)
            }.exceptionOrNull()
            check(if (bodyFails) error === bodyError && error.suppressed.singleOrNull() === cleanupError else error === cleanupError,
                "teardown failure propagates before runner succeed; failed body retains original error with teardown suppressed")
            check(removals > 0 && helper.level.server.playerList.getPlayer(cleanupPlayer.uuid) == null && cleanupPlayer.isRemoved &&
                !cleanupPlayer.connection.connection.isConnected && CarriedContainerAccess.externalSlots(cleanupPlayer.containerMenu).isEmpty() &&
                CarriedContainerAccess.accesses(cleanupPlayer).isEmpty(),
                "a real removed callback failure cannot prevent remaining authority/player/transport cleanup")
        }
        GameTestPlayers(helper).use { replacementFixture ->
            val oldFixture = GameTestPlayers(helper)
            try {
                val old = oldFixture.create()
                helper.level.server.playerList.remove(old)
                val next = replacementFixture.create(old.gameProfile)
                next.inventory.setItem(9, ItemStack(Items.ENDER_CHEST))
                val token = CarriedContainerAccess.open(next, 9)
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
                GameTestCarriedAccess.openOnServer(player, source, source.toLong() + 1).also {
                    check(it.status == 0 && it.token > 0,
                        "every direct source must authorize without an artificial cap: player $playerIndex source $source status ${it.status}")
                    check(GameTestCarriedAccess.readyOnServer(player, it.token), "each full-source Ready succeeds")
                }
            }
        }
        for ((playerIndex, player) in players.withIndex()) {
            val opened = openedByPlayer[playerIndex]
            val tokens = opened.map { it.token }
            val menu = player.inventoryMenu
            val lastSourceBefore = player.inventory.getItem(35).copy()
            check(menu.slots.size == 46 && CarriedContainerAccess.externalSlots(menu).size == 972 && CarriedContainerAccess.accesses(player).size == 36 &&
                CarriedContainerAccess.accesses(player).all { it.ready } && opened.last().bankId == 35 &&
                item(menu, 991).count == 36 && item(menu, 1017).`is`(Items.CARROT) && item(menu, 1017).count == 2,
                "all sources have stable 27-cell inventories including the final bank at 991..1017")
            check(!GameTestCarriedAccess.intent(player, openedByPlayer[1 - playerIndex].map { it.token }, 991, 0, ClickType.PICKUP),
                "another real player's complete 36-token set cannot authorize this inventory")
            for (bank in 0..35) {
                val first = 46 + bank * 27
                check(CarriedContainerAccess.externalSlots(menu).filter { it.index in first until first + 27 }.count { !it.item.isEmpty } == 2,
                    "each source exposes only its own two initial stacks")
                check(GameTestCarriedAccess.intent(player, tokens.reversed(), first, 0, ClickType.PICKUP) &&
                    menu.carried.`is`(Items.APPLE) && menu.carried.count == bank + 1 &&
                    GameTestCarriedAccess.intent(player, tokens, first + 1, 0, ClickType.PICKUP) && menu.carried.isEmpty,
                    "the complete 36-token set permits real pickup and placement in bank $bank with one cursor")
                check(item(menu, first).isEmpty && item(menu, first + 1).count == bank + 1 && item(menu, first + 26).count == 2,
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
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun fullSourceWireClicksCloseMoveAndReusePreserveOtherBindingsSlotsCursorAndContents(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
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
            GameTestCarriedAccess.openOnServer(player, source, source.toLong() + 1).also {
                check(it.status == 0 && GameTestCarriedAccess.readyOnServer(player, it.token), "all direct sources ready for wire/lifecycle test")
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
            val stock = carriedStockSnapshot(player)
            val request = CarriedInteractionPackets.Intent(0, stock.epoch, stock.revision, 1, tokens, 991, 1, ClickType.PICKUP, menu.stateId)
            CarriedInteractionPackets.Intent.CODEC.encode(buf, request)
            val decoded = CarriedInteractionPackets.Intent.CODEC.decode(buf)
            val receipt = CarriedInteractionPackets.intentOnServer(player, decoded)
            check(decoded == request && receipt.status == 0 &&
                item(menu, 991).count == 18 && menu.carried.count == 18, "a complete wire-decoded 36-token intent operates the last real bank")
            check(GameTestCarriedAccess.intent(player, tokens, 991, 0, ClickType.PICKUP) && menu.carried.isEmpty,
                "the shared cursor returns all contents to the last source")
            for (denied in listOf(tokens + Long.MAX_VALUE, tokens.dropLast(1), tokens.dropLast(1) + tokens.first(),
                tokens.dropLast(1) + Long.MAX_VALUE, tokens.dropLast(1) + 0L)) {
                check(!GameTestCarriedAccess.intent(player, denied, 991, 0, ClickType.PICKUP) && menu.carried.isEmpty && item(menu, 991).count == 36,
                    "beyond-source, partial, duplicate, forged and zero token sets cannot mutate inventory")
            }
            buf.clear()
            check(runCatching { CarriedInteractionPackets.Intent.CODEC.encode(buf, request.copy(tokens = tokens + Long.MAX_VALUE)) }.exceptionOrNull() is IllegalArgumentException,
                "Intent encoder refuses more tokens than direct sources")
            buf.clear()
            buf.writeVarInt(0); buf.writeLong(stock.epoch); buf.writeLong(stock.revision); buf.writeLong(1); buf.writeVarInt(37)
            check(runCatching { CarriedInteractionPackets.Intent.CODEC.decode(buf) }.exceptionOrNull() is IllegalArgumentException,
                "Intent decoder rejects a count beyond the natural source domain before reading token bodies")
            buf.clear()
            CarriedInteractionPackets.Snapshot.CODEC.encode(buf, receipt)
            val decodedReceipt = CarriedInteractionPackets.Snapshot.CODEC.decode(buf)
            check(decodedReceipt.stock.banks.size == 36 && decodedReceipt.stock.banks.last().bankId == 35 &&
                decodedReceipt.stock.banks.last().items.size == 27 && decodedReceipt.stock.banks.last().items[0].count == 18 &&
                decodedReceipt.stock.cursor.count == 18 && decodedReceipt.stock.playerInventory.size == 41,
                "actual authority receipt round-trips every independent bank and sole cursor")
            // The removed wire ID is checked against NeoForge's actual registration map
            // in OriginalGuiCoexistenceGameTests, not against a constant-false handler.

            // Native outward codecs only carry the real original table. Logical bank
            // addresses belong to the separate stock receipt, never vanilla SetSlot.
            val items = NonNullList.withSize(46, ItemStack.EMPTY)
            menu.slots.forEachIndexed { index, slot -> items[index] = slot.item.copy() }
            items[45] = ItemStack(Items.EMERALD, 7)
            buf.clear()
            ClientboundContainerSetContentPacket.STREAM_CODEC.encode(buf, ClientboundContainerSetContentPacket(menu.containerId, menu.stateId, items, menu.carried))
            val full = ClientboundContainerSetContentPacket.STREAM_CODEC.decode(buf)
            check(full.items.size == 46 && items.indices.all { ItemStack.matches(items[it], full.items[it]) } &&
                full.carriedItem.isEmpty, "native full-content codec round-trips only original Slots")
            buf.clear()
            ClientboundContainerSetSlotPacket.STREAM_CODEC.encode(buf, ClientboundContainerSetSlotPacket(menu.containerId, menu.stateId, 45, items[45]))
            val delta = ClientboundContainerSetSlotPacket.STREAM_CODEC.decode(buf)
            check(delta.slot == 45 && ItemStack.matches(delta.item, items[45]), "native delta codec preserves final native address and item")
        } finally { buf.release() }

        menu.carried = ItemStack(Items.DIAMOND, 2)
        CarriedContainerAccess.close(player, opened.last().token)
        check(CarriedContainerAccess.accesses(player).map { it.token } == tokens.dropLast(1) &&
            slots.indices.all { menu.getSlot(it) === slots[it] } && menu.carried.count == 2 &&
            sources.indices.all { sources[it].get(DataComponents.CONTAINER) == saved[it] } && CarriedContainerAccess.interactionSlot(menu, 991) == null &&
            CarriedContainerAccess.externalSlots(menu).size == 945,
            "closing the last bank preserves 35 bindings, every slot object, cursor and all committed sources")
        check(!GameTestCarriedAccess.intent(player, tokens, 46, 0, ClickType.PICKUP), "the old complete set cannot authorize remaining sources")
        menu.carried = ItemStack.EMPTY
        val moved = player.inventory.removeItemNoUpdate(35)
        check(moved === sources.last() && player.inventory.getItem(35).isEmpty, "only the closed source is moved to make a real free player cell")
        check(GameTestCarriedAccess.intent(player, tokens.dropLast(1), 46, 0, ClickType.QUICK_MOVE) &&
            player.inventory.getItem(35).`is`(Items.APPLE) && player.inventory.getItem(35).count == 1 && item(menu, 46).isEmpty &&
            (1..34).all { sources[it].get(DataComponents.CONTAINER) == saved[it] },
            "Shift uses the freed original player cell, never a brother's inventory")
        val transferred = player.inventory.removeItemNoUpdate(35)
        check(transferred.`is`(Items.APPLE) && transferred.count == 1, "the Shift output is retained separately while returning the closed source")
        player.inventory.setItem(35, moved)
        val reused = GameTestCarriedAccess.openOnServer(player, 35, 37)
        check(reused.bankId == 35 && reused.token != opened.last().token &&
            GameTestCarriedAccess.readyOnServer(player, reused.token), "only the free last bank is reused")
        CarriedContainerAccess.close(player, opened.last().token)
        check(!GameTestCarriedAccess.readyOnServer(player, opened.last().token) &&
            !GameTestCarriedAccess.intent(player, tokens, 991, 0, ClickType.PICKUP) &&
            CarriedContainerAccess.accesses(player).map { it.token } == tokens.dropLast(1) + reused.token &&
            slots.indices.all { menu.getSlot(it) === slots[it] } && item(menu, 991).count == 36,
            "late Close/Ready and the old complete set cannot touch the replacement or any sibling")
        menu.carried = ItemStack(Items.DIAMOND, 2)
        val replacement = sources.last().copy()
        player.inventory.setItem(35, replacement)
        check(CarriedContainerAccess.accesses(player).map { it.token } == tokens.dropLast(1) &&
            menu.carried.count == 2 && CarriedContainerAccess.interactionSlot(menu, 991) == null &&
            replacement.get(DataComponents.CONTAINER) == saved.last() && sources.last().get(DataComponents.CONTAINER) == saved.last() &&
            slots.indices.all { menu.getSlot(it) === slots[it] } && (1..34).all { sources[it].get(DataComponents.CONTAINER) == saved[it] },
            "reference replacement revokes only the last bank without cross-write, cursor loss or slot renumbering")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun finalSourcePendingAndRevokedBanksNeverLeakOrStoreWhileThirtyFiveReadySiblingsStayVisible(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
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
            GameTestCarriedAccess.openOnServer(player, source, source.toLong() + 1).also {
                check(it.status == 0 && it.token > 0, "all 36 pending reservations are legal")
            }
        }
        menu.broadcastFullState()
        check(menu.slots.size == 46 && snapshots.last().size == 46 &&
            CarriedContainerAccess.accesses(player).size == 36 && CarriedContainerAccess.accesses(player).none { it.ready },
            "even a full set of pending sources cannot send a missing-slot full snapshot before first Ready")
        check(!GameTestCarriedAccess.readyOnServer(player, Long.MAX_VALUE) &&
            !GameTestCarriedAccess.intent(player, opened.map { it.token }, 9, 0, ClickType.PICKUP),
            "forged Ready and pre-Ready complete tokens do not bypass the native table barrier")
        check(GameTestCarriedAccess.readyOnServer(player, opened.first().token) &&
            menu.slots.size == 46 && snapshots.last().size == 46 && GameTestCarriedAccess.stockItem(player, 46).count == 6 &&
            CarriedContainerAccess.externalSlots(menu).size == 27,
            "first Ready materializes exactly its 27 Slots while pending siblings have none")
        for (state in opened.drop(1).dropLast(1)) {
            check(GameTestCarriedAccess.readyOnServer(player, state.token), "other 34 siblings become Ready")
        }
        val readyTokens = opened.dropLast(1).map { it.token }
        val last = opened.last()
        val savedLast = player.inventory.getItem(35).get(DataComponents.CONTAINER)
        menu.broadcastFullState()
        check(snapshots.last().size == 46 && (0..34).all { GameTestCarriedAccess.stockItem(player, 46 + it * 27).count == if (it == 0) 6 else it + 1 } &&
            CarriedContainerAccess.externalSlots(menu).size == 945 && (991..1017).all {
                CarriedContainerAccess.interactionSlot(menu, it) == null
            }, "last bank 35 pending is neither visible inventory nor extra storage while all ready siblings remain visible")
        menu.carried = ItemStack(Items.CARROT, 3)
        for (tokens in listOf(readyTokens, readyTokens + last.token)) for (slot in listOf(991, 1017)) {
            check(!GameTestCarriedAccess.intent(player, tokens, slot, 0, ClickType.PICKUP) &&
                !GameTestCarriedAccess.intent(player, tokens, slot, 0, ClickType.SWAP) &&
                !GameTestCarriedAccess.intent(player, tokens, slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT),
                "pending final cells reject pickup, swap and drag regardless of supplied token set")
            menu.broadcastFullState()
            check(snapshots.last().size == 46 && CarriedContainerAccess.interactionSlot(menu, 991) == null &&
                GameTestCarriedAccess.stockItem(player, 46).count == 6 && menu.carried.count == 3, "rejected intent correction never reveals pending backing or loses cursor")
        }
        menu.carried = ItemStack.EMPTY
        check(GameTestCarriedAccess.intent(player, readyTokens, 46, 1, ClickType.PICKUP) && menu.carried.count == 3 &&
            GameTestCarriedAccess.stockItem(player, 46).count == 3 && deltas.keys.all { it < 46 } &&
            CarriedContainerAccess.interactionSlot(menu, 991) == null,
            "native differential synchronization excludes banks while independent stock preserves the pending barrier")
        player.inventory.setItem(35, player.inventory.getItem(35).copy())
        check(!GameTestCarriedAccess.readyOnServer(player, last.token) &&
            CarriedContainerAccess.accesses(player).map { it.token } == readyTokens &&
            player.inventory.getItem(35).get(DataComponents.CONTAINER) == savedLast,
            "a replaced pending final source never revives on late Ready or writes back to another source")
        menu.broadcastFullState()
        check(snapshots.last().size == 46 && CarriedContainerAccess.interactionSlot(menu, 991) == null &&
            GameTestCarriedAccess.stockItem(player, 46).count == 3 && menu.carried.count == 3 &&
            (1..34).all { GameTestCarriedAccess.stockItem(player, 46 + it * 27).count == it + 1 },
            "the empty revoked last bank and all 35 ready siblings retain independent outward state")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun twoShulkersAndEnderOpenTogetherWithIndependentContents(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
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
            val reply = GameTestCarriedAccess.openOnServer(player, 9 + index, index.toLong() + 1)
            check(reply.status == 0 && reply.token > 0, "two distinct shulkers plus ender must authorize concurrently: source ${9 + index}")
            check(GameTestCarriedAccess.readyOnServer(player, reply.token), "each matching Ready activates its own access")
        }
        check(item(player.inventoryMenu, 46).`is`(Items.APPLE) && item(player.inventoryMenu, 46).count == 3 &&
            item(player.inventoryMenu, 73).`is`(Items.CARROT) && item(player.inventoryMenu, 73).count == 4 &&
            item(player.inventoryMenu, 100).`is`(Items.DIAMOND) && item(player.inventoryMenu, 100).count == 5 &&
            player.inventoryMenu.carried.isEmpty, "three accesses show independent real contents and share one empty cursor")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun parallelTransfersShareCursorAndClosingFirstBankPreservesAndReusesOnlyThatBank(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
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
            GameTestCarriedAccess.openOnServer(player, index, index.toLong()).also {
                check(it.status == 0 && GameTestCarriedAccess.readyOnServer(player, it.token), "parallel handler grants")
            }
        }
        val tokens = opened.map { it.token }
        val menu = player.inventoryMenu
        val originalSlots = menu.slots.toList()
        fun pickup(slot: Int, button: Int) = check(GameTestCarriedAccess.intent(player, tokens, slot, button, ClickType.PICKUP), "parallel pickup $slot/$button")
        pickup(46, 1) // Seven -> three in A, four on the one cursor.
        pickup(73, 1) // One to B.
        pickup(100, 0) // Remaining three to real ender inventory.
        check(menu.carried.isEmpty && item(menu, 46).count == 3 && item(menu, 73).count == 4 &&
            player.enderChestInventory.getItem(0).count == 8, "cross-bank left/right transfers conserve all fifteen apples")
        pickup(73, 0)
        pickup(12, 1)
        pickup(47, 0)
        check(menu.carried.isEmpty && player.inventory.getItem(12).count == 1 && item(menu, 47).count == 3 &&
            sources[0].get(DataComponents.CONTAINER)!!.getStackInSlot(1).count == 3 && sources[1].get(DataComponents.CONTAINER) == ItemContainerContents.EMPTY,
            "both shulkers write to their own references, with one shared cursor")
        CarriedContainerAccess.close(player, opened[0].token)
        check(CarriedContainerAccess.accesses(player).map { it.token } == tokens.drop(1) &&
            originalSlots.indices.all { menu.getSlot(it) === originalSlots[it] } && item(menu, 100).count == 8,
            "closing A preserves sibling tokens, slot identities and contents")
        menu.carried = ItemStack(Items.APPLE, 1)
        menu.clicked(12, 0, ClickType.PICKUP_ALL, player)
        check(menu.carried.count == 1 && player.enderChestInventory.getItem(0).count == 8,
            "closing one bank cannot expose siblings to unversioned native scans")
        menu.carried = ItemStack.EMPTY
        val reused = GameTestCarriedAccess.openOnServer(player, 9, 12)
        check(reused.bankId == 0 && reused.token != opened[0].token && GameTestCarriedAccess.readyOnServer(player, reused.token), "only first free bank is reused")
        check(!GameTestCarriedAccess.intent(player, tokens, 46, 0, ClickType.PICKUP) &&
            !GameTestCarriedAccess.readyOnServer(player, opened[0].token), "old generation cannot operate reused bank")
        CarriedContainerAccess.close(player, opened[0].token)
        check(CarriedContainerAccess.accesses(player).map { it.token }.toSet() == (tokens.drop(1) + reused.token).toSet() &&
            originalSlots.indices.all { menu.getSlot(it) === originalSlots[it] } && item(menu, 46).count == 3 && item(menu, 47).count == 3 &&
            item(menu, 100).count == 8 && player.inventory.getItem(12).count == 1, "late Close cannot detach the replacement or misbind any source")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun readySiblingRemainsVisibleWhilePendingEmptyAndRevokedBanksCannotStoreOrLeak(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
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
        val a = GameTestCarriedAccess.openOnServer(player, 9, 1)
        menu.broadcastFullState()
        check(snapshots.last().size == 46, "first table remains native until Ready")
        check(GameTestCarriedAccess.readyOnServer(player, a.token), "A Ready")
        val b = GameTestCarriedAccess.openOnServer(player, 10, 2)
        menu.broadcastFullState()
        check(snapshots.last().size == 46 && GameTestCarriedAccess.stockItem(player, 46).count == 6 && CarriedContainerAccess.externalSlots(menu).size == 27,
            "B pending neither truncates A nor reveals pending or empty bank contents")
        check((73..1017).all { CarriedContainerAccess.interactionSlot(menu, it) == null },
            "pending and empty cells are never extra storage, including implicit vanilla paths")
        menu.carried = ItemStack(Items.CARROT, 3)
        for (tokens in listOf(listOf(a.token), listOf(a.token, b.token))) for (slot in listOf(73, 100)) {
            check(!GameTestCarriedAccess.intent(player, tokens, slot, 0, ClickType.PICKUP) &&
                !GameTestCarriedAccess.intent(player, tokens, slot, 0, ClickType.SWAP) &&
                !GameTestCarriedAccess.intent(player, tokens, slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT), "non-Ready bank cannot accept any intent")
            menu.broadcastFullState() // same outward rejection resync as the packet handler
            check(snapshots.last().size == 46 && GameTestCarriedAccess.stockItem(player, 46).count == 6 && CarriedContainerAccess.externalSlots(menu).size == 27 && menu.carried.count == 3,
                "rejected resync preserves A and cursor without exposing B")
        }
        menu.carried = ItemStack.EMPTY
        check(GameTestCarriedAccess.intent(player, listOf(a.token), 46, 1, ClickType.PICKUP), "A remains usable while B pending")
        check(deltas.keys.all { it < 46 } && GameTestCarriedAccess.stockItem(player, 46).count == 3 &&
            CarriedContainerAccess.externalSlots(menu).size == 27 && CarriedContainerAccess.interactionSlot(menu, 73) == null && menu.carried.count == 3,
            "native deltas exclude banks while independent stock updates only A's real contents")
        val replacement = player.inventory.getItem(10).copy()
        player.inventory.setItem(10, replacement)
        check(!GameTestCarriedAccess.readyOnServer(player, b.token) &&
            CarriedContainerAccess.accesses(player).map { it.token } == listOf(a.token) && item(menu, 46).count == 3,
            "replacing pending B revokes only B and cannot revive it")
        menu.broadcastFullState()
        check(snapshots.last().size == 46 && CarriedContainerAccess.interactionSlot(menu, 73) == null &&
            com.nullsora.latticeui.server.carriedStockSnapshot(player).banks.single().token == a.token && menu.carried.count == 3,
            "native resync retains original table; revoked bank has no Slot or authoritative stock")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun exactReadyTokenSetsAndDuplicateSourcesKeepTwoRealPlayersIndependent(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val first = fixture.create()
        val second = fixture.create()
        first.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        second.enderChestInventory.setItem(0, ItemStack(Items.EMERALD, 8))
        val trio = openTrio(first).map { it.token }
        val b = openTrio(second).map { it.token }
        first.inventory.setItem(12, ItemStack(Items.SHULKER_BOX))
        first.inventory.setItem(13, ItemStack(Items.ENDER_CHEST, 2))
        val duplicateBox = GameTestCarriedAccess.openOnServer(first, 9, 12)
        val duplicateEnder = GameTestCarriedAccess.openOnServer(first, 13, 13)
        val fourth = GameTestCarriedAccess.openOnServer(first, 12, 14)
        check(duplicateBox.status == 3 && duplicateEnder.status == 3 &&
            listOf(duplicateBox, duplicateEnder).all { it.token == 0L && it.bankId == -1 } && fourth.status == 0 &&
            GameTestCarriedAccess.readyOnServer(first, fourth.token) && CarriedContainerAccess.accesses(first).size == 4,
            "duplicate sources and singleton ender are denied without sibling tokens, but a fourth distinct source succeeds")
        val a = trio + fourth.token
        val rejected = listOf(emptyList(), a.take(1), a.drop(1), listOf(a[0], a[0], a[2]), a + Long.MAX_VALUE,
            listOf(a[0], a[1], Long.MAX_VALUE), b, listOf(a[0], b[1], a[2]))
        for (tokens in rejected) for (slot in listOf(12, 46, 73, 100, 127, -999)) {
            check(!GameTestCarriedAccess.intent(first, tokens, slot, 0, ClickType.PICKUP), "partial, repeated, extra, forged or foreign set cannot authorize any menu slot")
        }
        check(!GameTestCarriedAccess.intent(second, a, 100, 0, ClickType.PICKUP), "foreign whole set rejected for second player")
        CarriedContainerAccess.close(second, a[0])
        check(CarriedContainerAccess.accesses(second).map { it.token } == b && first.inventoryMenu.carried.isEmpty && second.inventoryMenu.carried.isEmpty,
            "foreign Close and all denied intents leave both players intact")
        check(GameTestCarriedAccess.intent(first, a.reversed(), 100, 1, ClickType.PICKUP) &&
            first.inventoryMenu.carried.`is`(Items.DIAMOND) && first.inventoryMenu.carried.count == 3 && first.enderChestInventory.getItem(0).count == 3 &&
            item(second.inventoryMenu, 100).`is`(Items.EMERALD) && second.enderChestInventory.getItem(0).count == 8,
            "set order is irrelevant; only sending player's real inventory and cursor change")
        CarriedContainerAccess.closeMenu(first.inventoryMenu)
        check(CarriedContainerAccess.accesses(first).isEmpty() && first.inventoryMenu.carried.count == 3 &&
            CarriedContainerAccess.externalSlots(first.inventoryMenu).isEmpty() && first.enderChestInventory.getItem(0).count == 3 &&
            CarriedContainerAccess.accesses(second).map { it.token } == b && item(second.inventoryMenu, 46).count == 4,
            "menu-wide cleanup detaches all of this player's views without clearing real contents or siblings of another player")
        second.health = 0f
        CarriedContainerAccess.check(second)
        check(CarriedContainerAccess.accesses(second).isEmpty() && second.enderChestInventory.getItem(0).count == 8 &&
            second.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4,
            "death removes every authorization without clearing source inventories")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun allThreeAttachedShiftRoutesReturnOnlyToPlayerAndNativeShiftEquipmentAndCraftingRemain(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val tokens = openTrio(player).map { it.token }
        val menu = player.inventoryMenu
        val nativeSlots = menu.slots.take(46)
        for ((slot, item, count) in listOf(Triple(46, Items.APPLE, 4), Triple(73, Items.CARROT, 5), Triple(100, Items.DIAMOND, 6))) {
            val others = listOf(46, 73, 100).filter { it != slot }.associateWith { item(menu, it).copy() }
            check(GameTestCarriedAccess.intent(player, tokens, slot, 0, ClickType.QUICK_MOVE), "attached Shift $slot")
            check(item(menu, slot).isEmpty && (0..35).sumOf { index ->
                player.inventory.getItem(index).let { if (it.`is`(item)) it.count else 0 }
            } == count && others.all { (index, stack) -> ItemStack.matches(stack, item(menu, index)) },
                "each bank Shift returns to player inventory, never a sibling bank")
        }
        player.inventory.setItem(12, ItemStack(Items.STONE, 2))
        check(GameTestCarriedAccess.intent(player, tokens, 12, 0, ClickType.QUICK_MOVE) && player.inventory.getItem(12).isEmpty &&
            (0..8).sumOf { if (player.inventory.getItem(it).`is`(Items.STONE)) player.inventory.getItem(it).count else 0 } == 2,
            "original main Shift still goes to hotbar rather than a carried bank")
        val hotbarIndex = (0..8).single { player.inventory.getItem(it).`is`(Items.STONE) }
        check(GameTestCarriedAccess.intent(player, tokens, hotbarIndex + 36, 0, ClickType.QUICK_MOVE) && player.inventory.getItem(hotbarIndex).isEmpty &&
            (9..35).sumOf { if (player.inventory.getItem(it).`is`(Items.STONE)) player.inventory.getItem(it).count else 0 } == 2,
            "original hotbar Shift still goes to main inventory")
        player.inventory.setItem(13, ItemStack(Items.DIAMOND_BOOTS))
        check(GameTestCarriedAccess.intent(player, tokens, 13, 0, ClickType.QUICK_MOVE) && menu.getSlot(8).item.`is`(Items.DIAMOND_BOOTS),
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
            check(GameTestCarriedAccess.intent(player, tokens, 0, 0, ClickType.QUICK_MOVE), "native Shift craft via parallel token set")
            check(menu.getSlot(1).item.isEmpty && menu.getSlot(0).item.isEmpty && crafted == 3 &&
                (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.OAK_PLANKS)) player.inventory.getItem(it).count else 0 } == 12 &&
                menu.carried.isEmpty && CarriedContainerAccess.externalSlots(menu).size == 81 && CarriedContainerAccess.externalSlots(menu).all { it.item.isEmpty } &&
                nativeSlots.indices.all { menu.getSlot(it) === nativeSlots[it] } && CarriedContainerAccess.accesses(player).map { it.token } == tokens,
                "craft callbacks consume three logs and yield twelve planks without guessing a carried target or rebuilding native slots")
        } finally { NeoForge.EVENT_BUS.unregister(callback) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceMovesReplacementsCountsAndIndependentSwitchesRevokeOnlyTheirOwnAccess(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (action in 0..3) {
            val player = fixture.create()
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
                val next = GameTestCarriedAccess.openOnServer(player, 0, 12)
                check(GameTestCarriedAccess.readyOnServer(player, next.token), "hotbar source reopened")
                tokens[0] = next.token
                sourceIndex = 0
            }
            val type = listOf(ClickType.PICKUP, ClickType.QUICK_MOVE, ClickType.SWAP, ClickType.THROW)[action]
            check(GameTestCarriedAccess.intent(player, tokens, if (action == 2) 12 else sourceIndex, 0, type), "source movement remains allowed")
            val sourcePortions = (0..35).map { player.inventory.getItem(it) } + player.inventoryMenu.carried +
                helper.level.getEntitiesOfClass(ItemEntity::class.java, AABB(player.blockPosition()).inflate(5.0)).map { it.item }
            val moved = sourcePortions.filter { ItemStack.isSameItemSameComponents(it, identity) }
            check(CarriedContainerAccess.accesses(player).map { it.token }.toSet() == tokens.drop(1).toSet() &&
                moved.sumOf { it.count } == 1 && moved.all { it.get(DataComponents.CONTAINER) == contents } && item(player.inventoryMenu, 73).count == 5 &&
                item(player.inventoryMenu, 100).count == 6 && player.enderChestInventory.getItem(0).count == 6,
                "source action=$action revokes only A, conserves its contents and preserves both siblings")
            when (action) {
                0 -> check(ItemStack.matches(player.inventoryMenu.carried, identity) && player.inventory.getItem(9).isEmpty, "source pickup proceeds")
                1 -> check(player.inventory.getItem(9).isEmpty && (0..8).any { ItemStack.matches(player.inventory.getItem(it), identity) }, "source Shift proceeds normally")
                2 -> check(player.inventory.getItem(12) === original && player.inventory.getItem(0).isEmpty, "source number swap proceeds")
                3 -> check(player.inventory.getItem(9).isEmpty && original.isEmpty, "source throw proceeds")
            }
        }
        val player = fixture.create()
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val opened = openTrio(player)
        player.inventory.setItem(10, player.inventory.getItem(10).copy())
        check(CarriedContainerAccess.accesses(player).map { it.token } == listOf(opened[0].token, opened[2].token) &&
            item(player.inventoryMenu, 46).count == 4 && item(player.inventoryMenu, 100).count == 6 &&
            !GameTestCarriedAccess.readyOnServer(player, opened[1].token), "same-content replacement invalidates only B's reference")
        val enderSource = player.inventory.getItem(11)
        enderSource.shrink(1)
        enderSource.grow(1)
        check(CarriedContainerAccess.accesses(player).map { it.token } == listOf(opened[0].token) && item(player.inventoryMenu, 46).count == 4 &&
            player.enderChestInventory.getItem(0).count == 6, "any ender count mutation invalidates only ender, even restored before tick")
        val shulkerEnabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
        val enderEnabled = CarriedContainerConfig.ENDER_ACCESS_ENABLED.get()
        try {
            val other = fixture.create()
            val trio = openTrio(other)
            CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(false)
            CarriedContainerAccess.check(other)
            check(CarriedContainerAccess.accesses(other).map { it.token } == trio.take(2).map { it.token }, "ender switch preserves both boxes")
            CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(true)
            val reopened = GameTestCarriedAccess.openOnServer(other, 11, 12)
            check(GameTestCarriedAccess.readyOnServer(other, reopened.token), "ender explicitly reopened")
            CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(false)
            CarriedContainerAccess.check(other)
            check(CarriedContainerAccess.accesses(other).map { it.token } == listOf(reopened.token) &&
                other.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 &&
                other.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5, "shulker switch preserves ender and each independent component")
        } finally {
            CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(shulkerEnabled)
            CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(enderEnabled)
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun swappingTwoActiveSourcesRevokesBothBeforeMovementAndLeavesThirdAccessIntact(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val opened = openTrio(player)
        val menu = player.inventoryMenu
        val sourceA = player.inventory.getItem(9)
        val sourceB = player.inventory.getItem(10)
        CarriedContainerAccess.close(player, opened[0].token)
        player.inventory.setItem(9, ItemStack.EMPTY)
        player.inventory.setItem(0, sourceA)
        val hotbarA = GameTestCarriedAccess.openOnServer(player, 0, 12)
        check(GameTestCarriedAccess.readyOnServer(player, hotbarA.token), "A explicitly reopened in hotbar")
        val tokens = listOf(hotbarA.token, opened[1].token, opened[2].token)
        menu.carried = ItemStack(Items.CARROT, 7)
        check(GameTestCarriedAccess.intent(player, tokens, 47, 1, ClickType.PICKUP) &&
            GameTestCarriedAccess.intent(player, tokens, 74, 0, ClickType.PICKUP), "both boxes receive independent committed edits")
        val contentsA = sourceA.get(DataComponents.CONTAINER)
        val contentsB = sourceB.get(DataComponents.CONTAINER)
        val slots = menu.slots.toList()
        menu.carried = ItemStack(Items.APPLE, 2)
        check(GameTestCarriedAccess.intent(player, tokens, 10, 0, ClickType.SWAP), "one number exchange touches both active sources")
        check(player.inventory.getItem(10) === sourceA && player.inventory.getItem(0) === sourceB &&
            sourceA.get(DataComponents.CONTAINER) == contentsA && sourceB.get(DataComponents.CONTAINER) == contentsB &&
            contentsA!!.getStackInSlot(0).count == 4 && contentsA.getStackInSlot(1).count == 1 &&
            contentsB!!.getStackInSlot(0).count == 5 && contentsB.getStackInSlot(1).count == 6,
            "both normal source movements preserve their own committed inventories, never cross-write")
        check(CarriedContainerAccess.accesses(player).map { it.token } == listOf(opened[2].token) &&
            (46..99).all { CarriedContainerAccess.interactionSlot(menu, it) == null } &&
            item(menu, 100).count == 6 && menu.carried.`is`(Items.APPLE) && menu.carried.count == 2 &&
            slots.indices.all { menu.getSlot(it) === slots[it] },
            "both revoked banks finish empty while third token, backing, slot identities and shared cursor survive")
        check(!GameTestCarriedAccess.intent(player, tokens, 100, 0, ClickType.PICKUP) &&
            !GameTestCarriedAccess.readyOnServer(player, hotbarA.token) &&
            !GameTestCarriedAccess.readyOnServer(player, opened[1].token), "old set and both late Ready requests stay revoked")
        CarriedContainerAccess.close(player, hotbarA.token)
        CarriedContainerAccess.close(player, opened[1].token)
        menu.carried = ItemStack.EMPTY
        check(GameTestCarriedAccess.intent(player, listOf(opened[2].token), 100, 1, ClickType.PICKUP) &&
            player.enderChestInventory.getItem(0).count == 3 && menu.carried.`is`(Items.DIAMOND) && menu.carried.count == 3,
            "remaining ender bank is still interactable with its exact current set")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun hotbarShulkerSourceSwapIntoSiblingEnderBankKeepsSiblingsAndAuthorityReceipt(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (occupied in listOf(false, true)) {
            val player = fixture.create()
            val menu = player.inventoryMenu
            if (occupied) player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
            val fullSnapshots = mutableListOf<Int>()
            menu.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                    fullSnapshots.add(items.size)
                }
                override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) {
                    check(slot < 46, "vanilla delta never contains a logical bank address")
                }
                override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
                override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
            })
            val opened = openTrio(player)
            val sourceA = player.inventory.getItem(9)
            val sourceB = player.inventory.getItem(10)
            CarriedContainerAccess.close(player, opened[0].token)
            player.inventory.setItem(9, ItemStack.EMPTY)
            player.inventory.setItem(0, sourceA)
            val hotbarA = GameTestCarriedAccess.openOnServer(player, 0, 12)
            check(GameTestCarriedAccess.readyOnServer(player, hotbarA.token), "hotbar A explicitly authorizes")
            val tokens = listOf(hotbarA.token, opened[1].token, opened[2].token)
            menu.carried = ItemStack(Items.EMERALD, 2)
            check(GameTestCarriedAccess.intent(player, tokens, 47, 0, ClickType.PICKUP), "A edits are committed before moving the source")
            val committedA = sourceA.get(DataComponents.CONTAINER)
            val committedB = sourceB.get(DataComponents.CONTAINER)
            val serverSlots = menu.slots.toList()
            val siblingSlots = CarriedContainerAccess.externalSlots(menu).filter { it.index >= 73 }
            menu.carried = ItemStack(Items.APPLE, 2)
            menu.broadcastFullState()
            val snapshotsBeforeSwap = fullSnapshots.size
            val fifo = GameTestCarriedAccess.Fifo(player)
            fifo.submit(100, 0, ClickType.SWAP)
            check(fifo.receipts.single().status == 0 && fifo.stock.banks.size == 3,
                "real authority executes the exchange while the FIFO observer waits for its correlated receipt, not prediction")
            val receipt = fifo.acknowledge()
            check(player.enderChestInventory.getItem(0) === sourceA && sourceA.get(DataComponents.CONTAINER) == committedA &&
                committedA!!.getStackInSlot(0).count == 4 && committedA.getStackInSlot(1).count == 2 &&
                (if (occupied) player.inventory.getItem(0).`is`(Items.DIAMOND) && player.inventory.getItem(0).count == 6 else player.inventory.getItem(0).isEmpty),
                "real ender storage receives only A's committed source; the exchanged item is conserved")
            check(CarriedContainerAccess.accesses(player).map { it.token } == tokens.drop(1) &&
                CarriedContainerAccess.interactionSlot(menu, 46) == null && GameTestCarriedAccess.item(menu, 73).count == 5 &&
                sourceB.get(DataComponents.CONTAINER) == committedB && player.inventory.getItem(11).count == 3 &&
                serverSlots.indices.all { menu.getSlot(it) === serverSlots[it] } && siblingSlots.all { CarriedContainerAccess.interactionSlot(menu, it.index) === it },
                "only A ends; B and ender keep their tokens, contents and independent Slot identities")
            check(fullSnapshots.size > snapshotsBeforeSwap && fullSnapshots.last() == 46 && receipt.stock.banks.map { it.token } == tokens.drop(1) &&
                receipt.stock.playerInventory.size == 41 && ItemStack.matches(receipt.stock.playerInventory[0], player.inventory.getItem(0)) &&
                ItemStack.matches(receipt.stock.cursor, menu.carried) && menu.carried.`is`(Items.APPLE) && menu.carried.count == 2 && !fifo.session.busy,
                "native-only correction and actual handler receipt conserve current source/player/cursor stock and release the FIFO")
            check(!GameTestCarriedAccess.intent(player, tokens, 100, 0, ClickType.PICKUP), "old set cannot touch remaining siblings")
            check(GameTestCarriedAccess.intent(player, tokens.drop(1), 101, 0, ClickType.PICKUP), "current sibling set remains usable")
            CarriedContainerAccess.close(player, opened[2].token)
            check(CarriedContainerAccess.accesses(player).map { it.token } == listOf(opened[1].token) &&
                player.enderChestInventory.getItem(0) === sourceA && player.enderChestInventory.getItem(1).count == 2 && menu.carried.isEmpty,
                "ending the sibling ender view never clears its actual deposited contents")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun tokenedHotbarEnderSourceSwapCompletesThenSynchronizesEmptyAndOccupiedAccessedCells(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (occupied in listOf(false, true)) {
            val player = fixture.create()
            val source = ItemStack(Items.ENDER_CHEST, 4)
            val embedded = NonNullList.withSize(27, ItemStack.EMPTY)
            embedded[0] = ItemStack(Items.DIAMOND, 3)
            val sourceContents = ItemContainerContents.fromItems(embedded)
            source.set(DataComponents.CONTAINER, sourceContents)
            player.inventory.setItem(0, source)
            if (occupied) player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
            player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)

            val snapshots = mutableListOf<Int>()
            player.inventoryMenu.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                    snapshots += items.size
                }
                override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) {
                    check(slot < 46, "native delta excludes independent banks")
                }
                override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
                override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
            })
            val opened = GameTestCarriedAccess.openOnServer(player, 0, 1)
            check(opened.status == 0 && GameTestCarriedAccess.readyOnServer(player, opened.token),
                "production Open/Ready handlers authorize real ender backing; no network handshake is simulated")
            val fifo = GameTestCarriedAccess.Fifo(player)
            fifo.submit(46, 0, ClickType.SWAP)
            check(fifo.receipts.single().status == 0 && fifo.stock.banks.single().token == opened.token,
                "real handler completes the swap while the FIFO still observes pre-receipt authorization")
            val receipt = fifo.acknowledge()
            check(player.enderChestInventory.getItem(0) === source &&
                (if (occupied) player.inventory.getItem(0).`is`(Items.APPLE) && player.inventory.getItem(0).count == 5
                 else player.inventory.getItem(0).isEmpty),
                "tokened hotbar source swap must complete against the real ender backing before detach")
            check(CarriedContainerAccess.accesses(player).isEmpty() &&
                !clickWithOnlyToken(player, opened.token, 46, 0, ClickType.SWAP) &&
                !GameTestCarriedAccess.readyOnServer(player, opened.token) &&
                source.count == 4 && source.get(DataComponents.CONTAINER) == sourceContents,
                "swap revokes the old token without source-component writeback")
            check(player.inventoryMenu.carried.`is`(Items.CARROT) && player.inventoryMenu.carried.count == 2 &&
                receipt.stock.cursor.`is`(Items.CARROT) && receipt.stock.cursor.count == 2,
                "actual handler receipt retains the unchanged sole cursor")
            check(snapshots.last() == 46 && receipt.stock.banks.isEmpty() && CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty() &&
                ItemStack.matches(receipt.stock.playerInventory[0], player.inventory.getItem(0)) && !fifo.session.busy,
                "native correction stays 46 cells and authority receipt clears the revoked bank without losing player stock or blocking FIFO")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceSwapStillRejectsUnversionedPendingStaleForgedAndForeignAccessAndShulkerSelfInsertion(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val first = fixture.create()
        val source = ItemStack(Items.ENDER_CHEST, 4)
        first.inventory.setItem(0, source)
        first.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        first.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        val pending = GameTestCarriedAccess.openOnServer(first, 0, 1)
        check(!clickWithOnlyToken(first, pending.token, 46, 0, ClickType.SWAP) &&
            !GameTestCarriedAccess.readyOnServer(first, pending.token + 1) &&
            first.inventoryMenu.slots.size == 46 && first.inventory.getItem(0) === source,
            "pending or forged Ready cannot enable a source swap")
        check(GameTestCarriedAccess.readyOnServer(first, pending.token), "first matching Ready")

        val second = fixture.create()
        val otherSource = ItemStack(Items.ENDER_CHEST, 7)
        second.inventory.setItem(0, otherSource)
        second.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 3))
        second.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        val other = GameTestCarriedAccess.openOnServer(second, 0, 1)
        check(GameTestCarriedAccess.readyOnServer(second, other.token), "second matching Ready")
        check(!clickWithOnlyToken(first, other.token, 46, 0, ClickType.SWAP) &&
            !clickWithOnlyToken(second, pending.token, 46, 0, ClickType.SWAP) &&
            !clickWithOnlyToken(first, Long.MAX_VALUE, 46, 0, ClickType.SWAP) &&
            CarriedContainerAccess.accesses(first).single().token == pending.token && CarriedContainerAccess.accesses(second).single().token == other.token,
            "foreign and forged Click cannot exchange or revoke the authorized sources")

        first.inventoryMenu.clicked(46, 0, ClickType.SWAP, first)
        check(first.inventory.getItem(0) === source && first.enderChestInventory.getItem(0).count == 5 &&
            first.inventoryMenu.carried.count == 2 && CarriedContainerAccess.accesses(first).single().token == pending.token,
            "unversioned logical-bank swap cannot move source, revoke valid authority or evade the Managed gate")
        GameTestCarriedAccess.closeOnServer(first, CarriedContainerPackets.Close(pending.token, false, pending.containerId, pending.epoch))
        check(
            !clickWithOnlyToken(first, pending.token, 46, 0, ClickType.SWAP) &&
            !GameTestCarriedAccess.readyOnServer(first, pending.token),
            "explicitly ended token stays stale for subsequent swap and Ready")
        val late = GameTestCarriedAccess.openOnServer(first, 0, 2)
        check(late.token > pending.token && !clickWithOnlyToken(first, late.token, 46, 0, ClickType.SWAP),
            "reopened pending bank cannot exchange before Ready")
        CarriedContainerAccess.close(first, late.token)
        check(!GameTestCarriedAccess.readyOnServer(first, late.token) &&
            !clickWithOnlyToken(first, late.token, 46, 0, ClickType.SWAP) && first.inventory.getItem(0) === source &&
            first.enderChestInventory.getItem(0).count == 5 && first.inventoryMenu.carried.count == 2,
            "late requests after Close cannot revive a stable operation")

        check(clickWithOnlyToken(second, other.token, 9, 0, ClickType.SWAP) &&
            CarriedContainerAccess.accesses(second).isEmpty() && second.inventory.getItem(9) === otherSource &&
            second.inventory.getItem(0).isEmpty && second.enderChestInventory.getItem(0).count == 3 &&
            second.inventoryMenu.carried.count == 2, "ordinary player-slot source swaps still move normally")

        val shulkerPlayer = fixture.create()
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        items[0] = ItemStack(Items.APPLE, 6)
        val contents = ItemContainerContents.fromItems(items)
        val shulker = ItemStack(Items.SHULKER_BOX).apply { set(DataComponents.CONTAINER, contents) }
        shulkerPlayer.inventory.setItem(0, shulker)
        val box = GameTestCarriedAccess.openOnServer(shulkerPlayer, 0, 1)
        check(GameTestCarriedAccess.readyOnServer(shulkerPlayer, box.token), "shulker matching Ready")
        val selfInsertion = GameTestCarriedAccess.receipt(shulkerPlayer, listOf(box.token), 46, 0, ClickType.SWAP)
        check(selfInsertion.status == 0 && selfInsertion.stock.banks.isEmpty() &&
            CarriedContainerAccess.accesses(shulkerPlayer).isEmpty() && shulkerPlayer.inventory.getItem(0) === shulker &&
            shulker.get(DataComponents.CONTAINER) == contents && shulkerPlayer.inventoryMenu.carried.isEmpty,
            "shulker self-insertion processing ends its source authority but real Slot restriction prevents component/cursor mutation; status=${selfInsertion.status}")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun readyOpensRealEnderInventoryBidirectionallyWithoutSourceWriteback(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val source = ItemStack(Items.ENDER_CHEST, 4)
        val embedded = NonNullList.withSize(27, ItemStack.EMPTY)
        embedded[0] = ItemStack(Items.DIAMOND, 3)
        val component = ItemContainerContents.fromItems(embedded)
        source.set(DataComponents.CONTAINER, component)
        player.inventory.setItem(9, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 5))
        val reply = GameTestCarriedAccess.openOnServer(player, 9, 1)
        check(reply.status == 0 && reply.token > 0, "direct stacked ender source must authorize")
        check(player.inventoryMenu.slots.size == 46 &&
            !clickWithOnlyToken(player, reply.token, 46, 0, ClickType.PICKUP), "Ready barrier keeps native menu")
        check(GameTestCarriedAccess.readyOnServer(player, reply.token), "matching Ready activates ender access")
        check(player.inventoryMenu.slots.size == 46 && CarriedContainerAccess.externalSlots(player.inventoryMenu).size == 27 && item(player.inventoryMenu, 46).count == 5,
            "exactly 27 slots show the player's real ender inventory, not source contents")
        clickWithOnlyToken(player, reply.token, 46, 1, ClickType.PICKUP)
        check(player.inventoryMenu.carried.count == 3 && player.enderChestInventory.getItem(0).count == 2,
            "pickup immediately changes real ender inventory and the shared cursor")
        clickWithOnlyToken(player, reply.token, 47, 0, ClickType.PICKUP)
        check(player.enderChestInventory.getItem(1).count == 3 && player.inventoryMenu.carried.isEmpty,
            "deposit immediately reaches the real inventory")
        player.enderChestInventory.setItem(2, ItemStack(Items.CARROT, 7))
        check(item(player.inventoryMenu, 48).count == 7, "external ender mutation is immediately visible")
        CarriedContainerAccess.close(player, reply.token)
        check(CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty() &&
            player.enderChestInventory.getItem(2).count == 7 && source.get(DataComponents.CONTAINER) == component,
            "close only unbinds the view; neither real inventory nor source component is cleared or written back")
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceCountChangeRevokesBeforeMutationEvenIfCountIsRestored(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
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
        val pending = GameTestCarriedAccess.openOnServer(player, 9, 1)
        source.grow(1)
        source.shrink(1)
        check(!GameTestCarriedAccess.readyOnServer(player, pending.token),
            "a changed then restored pending source cannot accept late Ready")

        // Runtime evidence is synchronous withdrawal visible to real Slot/Container
        // consumers, NOT an observer between setCount's injection and its field write.
        // The latter timing is separately pinned by the RoutingTest's HEAD contract.
        player.doCloseContainer()
        val nativeStock = net.minecraft.world.SimpleContainer(1)
        val nativeSlot = net.minecraft.world.inventory.Slot(nativeStock, 0, 13, 19)
        val menu = object : AbstractContainerMenu(null, 7) {
            init { addSlot(nativeSlot) }
            override fun stillValid(player: net.minecraft.world.entity.player.Player) = true
            override fun quickMoveStack(player: net.minecraft.world.entity.player.Player, index: Int) = ItemStack.EMPTY
        }
        player.containerMenu = menu
        menu.carried = ItemStack(Items.CARROT, 2)
        val grant = GameTestCarriedAccess.openOnServer(player, 9, 2, 7)
        check(grant.token > 0 && GameTestCarriedAccess.readyOnServer(player, grant.token), "native callback probe owns real ender bank")
        val stock = carriedStockSnapshot(player)
        val frozenIntent = CarriedInteractionPackets.Intent(7, grant.epoch, stock.revision, 1, listOf(grant.token), 1, 0, ClickType.PICKUP, menu.stateId)
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess(), ConnectionType.NEOFORGE)
        val decoded = try {
            CarriedInteractionPackets.Intent.CODEC.encode(buf, frozenIntent)
            CarriedInteractionPackets.Intent.CODEC.decode(buf).also { check(it == frozenIntent && buf.readableBytes() == 0, "consumer intent qualification/tokens are frozen by real codec") }
        } finally { buf.release() }
        var callbacks = 0
        val listener = net.minecraft.world.ContainerListener {
            if (++callbacks == 1) {
                source.shrink(1)
                check(source.count == 3 && CarriedContainerAccess.interactionSlot(menu, 1) == null,
                    "actual count mutation withdraws public Slot before any validating/check/snapshot call by the Container consumer")
                source.grow(1)
                val rejected = CarriedInteractionPackets.intentOnServer(player, decoded)
                check(rejected.status == 4 && rejected.sequence == decoded.sequence && rejected.nativeStateId == menu.stateId &&
                    rejected.stock.epoch == grant.epoch && rejected.stock.banks.isEmpty() && rejected.stock.cursor.count == 2 &&
                    rejected.stock.playerInventory[9].count == 4 && player.enderChestInventory.getItem(0).count == 5,
                    "same real native Container callback rejects frozen old token despite restored count, preserving associated player/ender/cursor stock")
            }
            check(CarriedContainerAccess.interactionSlot(menu, 1) == null, "no subsequent native Container callback sees old authorization")
        }
        nativeStock.addListener(listener)
        try {
            nativeSlot.set(ItemStack(Items.STONE, 3))
        } finally { nativeStock.removeListener(listener) }
        check(callbacks > 0 && nativeStock.getItem(0).count == 3 && source.count == 4 && menu.carried.count == 2,
            "real original Slot write invokes its Container listeners and conserves all independent stocks")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun indirectShiftMergeRevokesBeforeCountChangeAndFinishesAgainstRealBacking(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        for (i in 0..35) player.inventory.setItem(i, ItemStack(Items.STONE, 64))
        val source = ItemStack(Items.ENDER_CHEST, 60)
        player.inventory.setItem(0, source)
        player.enderChestInventory.setItem(0, ItemStack(Items.ENDER_CHEST, 5))
        player.inventoryMenu.carried = ItemStack(Items.CARROT, 2)
        val token = CarriedContainerAccess.open(player, 0)
        val finishingSlot = requireNotNull(CarriedContainerAccess.interactionSlot(player.inventoryMenu, 46))
        var callbacks = 0
        val listener = net.minecraft.world.ContainerListener {
            callbacks++
            check(source.count == 64 && CarriedContainerAccess.interactionSlot(player.inventoryMenu, 46) == null &&
                CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty() && finishingSlot.item.count == 1 && player.inventoryMenu.carried.count == 2,
                "real ender backing callback cannot resolve revoked public Slot while the authorized Shift still owns its real finishing remainder")
        }
        player.enderChestInventory.addListener(listener)
        try {
            check(clickWithOnlyToken(player, token, 46, 0, ClickType.QUICK_MOVE), "real native Shift processed")
        } finally { player.enderChestInventory.removeListener(listener) }
        check(callbacks > 0, "authorized finishing Shift reaches actual ender Container callbacks, not a deferred full-sync observer")
        check(CarriedContainerAccess.accesses(player).isEmpty() && source.count == 64 &&
            player.enderChestInventory.getItem(0).count == 1 && player.inventoryMenu.carried.count == 2 &&
            CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty(),
            "indirect source merge revokes but the authorized transfer retains its real remainder and cursor")
        check(!clickWithOnlyToken(player, token, 46, 0, ClickType.PICKUP), "revoked click cannot touch remainder")

        // No vanilla bank delta exists now. Restore the count before observing authority:
        // a tick-only comparison would miss this transient real source mutation entirely.
        val next = CarriedContainerAccess.open(player, 0)
        source.shrink(1)
        source.grow(1)
        check(source.count == 64 && CarriedContainerAccess.accesses(player).isEmpty() &&
            CarriedContainerAccess.interactionSlot(player.inventoryMenu, 46) == null &&
            !clickWithOnlyToken(player, next, 46, 0, ClickType.PICKUP),
            "transient count mutation revokes synchronously without relying on a tick or nonexistent native bank delta")
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun vanillaInventoryPickupAndPartialClearRevokeWithoutLosingRemainingStack(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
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
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun enrollingEnderSourceCancelsNativeDragAndPreservesEntireCursor(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val source = ItemStack(Items.ENDER_CHEST, 4)
        player.inventory.setItem(9, source)
        player.inventory.setItem(10, ItemStack(Items.APPLE, 3))
        val token = CarriedContainerAccess.open(player, 9)
        player.inventoryMenu.carried = ItemStack(Items.ENDER_CHEST, 8)
        fun drag(slot: Int, phase: Int) = clickWithOnlyToken(player, token, slot,
            AbstractContainerMenu.getQuickcraftMask(phase, 0), ClickType.QUICK_CRAFT)
        check(drag(-999, 0) && drag(47, 1), "drag enrolled a real ender cell")
        val cancellation = GameTestCarriedAccess.receipt(player, listOf(token), 9, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
        check(cancellation.status == 4 && cancellation.stock.banks.isEmpty() && cancellation.stock.cursor.count == 8,
            "source enrollment cancels authority and returns its correlated rejection, not a successful inventory operation")
        check(CarriedContainerAccess.accesses(player).isEmpty() && source.count == 4 &&
            player.inventoryMenu.carried.count == 8 && player.enderChestInventory.isEmpty && !drag(-999, 2),
            "source enrollment ends access and cancels every uncommitted distribution")
        check(GameTestCarriedAccess.intent(player, emptyList(), 10, 0, ClickType.PICKUP), "next Managed native-only pickup uses the current empty token set")
        check(player.inventoryMenu.carried.`is`(Items.APPLE) && player.inventoryMenu.carried.count == 3 &&
            player.inventory.getItem(10).`is`(Items.ENDER_CHEST) && player.inventory.getItem(10).count == 8,
            "first later native click works without leaked drag state or a swallowed cursor")
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun independentServerSwitchesCoverAllCombinationsAndPendingOrActiveShutdown(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val shulkerEnabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
        val enderEnabled = CarriedContainerConfig.ENDER_ACCESS_ENABLED.get()
        try {
            for (shulker in listOf(false, true)) for (ender in listOf(false, true)) {
                CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(shulker)
                CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(ender)
                val player = fixture.create()
                player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 3))
                player.inventory.setItem(10, ItemStack(Items.SHULKER_BOX))
                val enderReply = GameTestCarriedAccess.openOnServer(player, 9, 1)
                check(enderReply.status == if (ender) 0 else 1, "ender switch is independent of shulker switch")
                if (ender) CarriedContainerAccess.close(player, enderReply.token)
                val shulkerReply = GameTestCarriedAccess.openOnServer(player, 10, 2)
                check(shulkerReply.status == if (shulker) 0 else 1, "shulker switch is independent of ender switch")
                if (shulker) CarriedContainerAccess.close(player, shulkerReply.token)
            }
            for (kind in CarriedKind.entries) for (active in listOf(false, true)) {
                CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(true)
                CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(true)
                val player = fixture.create()
                player.inventory.setItem(9, ItemStack(if (kind == CarriedKind.ENDER) Items.ENDER_CHEST else Items.SHULKER_BOX))
                player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 6))
                val reply = GameTestCarriedAccess.openOnServer(player, 9, 1)
                check(reply.status == 0 && reply.kind == kind, "kind authorized")
                if (active) check(GameTestCarriedAccess.readyOnServer(player, reply.token), "active handler grant")
                val own = if (kind == CarriedKind.ENDER) CarriedContainerConfig.ENDER_ACCESS_ENABLED else CarriedContainerConfig.SHULKER_ACCESS_ENABLED
                val other = if (kind == CarriedKind.ENDER) CarriedContainerConfig.SHULKER_ACCESS_ENABLED else CarriedContainerConfig.ENDER_ACCESS_ENABLED
                other.set(false)
                CarriedContainerAccess.check(player)
                check(CarriedContainerAccess.accesses(player).single().token == reply.token, "other switch cannot invalidate this access")
                own.set(false)
                CarriedContainerAccess.check(player)
                check(CarriedContainerAccess.accesses(player).isEmpty() &&
                    !GameTestCarriedAccess.readyOnServer(player, reply.token) &&
                    player.enderChestInventory.getItem(0).count == 6,
                    "own switch revokes pending and active access without clearing real storage")
            }
        } finally {
            CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(shulkerEnabled)
            CarriedContainerConfig.ENDER_ACCESS_ENABLED.set(enderEnabled)
        }
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun twoPlayersOwnSeparateEnderInventoriesAndCannotReplayEachOthersTokens(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val first = fixture.create()
        val second = fixture.create()
        first.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 2))
        second.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 5))
        first.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 4))
        second.enderChestInventory.setItem(0, ItemStack(Items.CARROT, 7))
        val a = GameTestCarriedAccess.openOnServer(first, 9, 1)
        val b = GameTestCarriedAccess.openOnServer(second, 9, 1)
        check(a.token != b.token && a.token > 0 && b.token > 0, "distinct authorizations on identical source indices")
        check(!GameTestCarriedAccess.readyOnServer(second, a.token) &&
            first.inventoryMenu.slots.size == 46 && second.inventoryMenu.slots.size == 46,
            "cross-player Ready cannot expose an ender inventory")
        check(GameTestCarriedAccess.readyOnServer(first, a.token) &&
            GameTestCarriedAccess.readyOnServer(second, b.token), "each player readies their own view")
        check(!clickWithOnlyToken(second, a.token, 46, 0, ClickType.PICKUP) &&
            !clickWithOnlyToken(first, b.token, 46, 0, ClickType.PICKUP) &&
            !clickWithOnlyToken(first, a.token + b.token, 46, 0, ClickType.PICKUP), "foreign and forged clicks denied")
        CarriedContainerAccess.close(second, a.token)
        check(CarriedContainerAccess.accesses(second).single().token == b.token, "foreign Close cannot close another player's access")
        clickWithOnlyToken(first, a.token, 46, 0, ClickType.PICKUP)
        check(first.inventoryMenu.carried.`is`(Items.APPLE) && first.inventoryMenu.carried.count == 4 &&
            first.enderChestInventory.getItem(0).isEmpty && second.enderChestInventory.getItem(0).count == 7 &&
            item(second.inventoryMenu, 46).`is`(Items.CARROT), "only the sending player's inventory changes")
        val original = second.inventory.getItem(9)
        second.inventory.setItem(9, original.copy())
        check(CarriedContainerAccess.accesses(second).isEmpty() && second.enderChestInventory.getItem(0).count == 7 &&
            !GameTestCarriedAccess.readyOnServer(second, b.token),
            "a same-kind same-count replacement cannot continue the old reference authorization")
        CarriedContainerAccess.close(first, a.token)
        check(first.inventoryMenu.carried.count == 4 && second.inventoryMenu.carried.isEmpty,
            "closing views keeps each cursor isolated")
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun alternatingContainersReuseFirstBankAndChestMenuUsesTheSameEnderStorage(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val contents = NonNullList.withSize(27, ItemStack.EMPTY)
        contents[0] = ItemStack(Items.APPLE, 2)
        val shulker = ItemStack(Items.SHULKER_BOX).apply {
            set(DataComponents.CONTAINER, ItemContainerContents.fromItems(contents))
        }
        player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST, 4))
        player.inventory.setItem(10, shulker)
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 8))
        player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val box = GameTestCarriedAccess.openOnServer(player, 10, 1)
        check(GameTestCarriedAccess.readyOnServer(player, box.token), "first shulker handler grant")
        check(!requireNotNull(CarriedContainerAccess.interactionSlot(player.inventoryMenu, 47)).mayPlace(ItemStack(Items.SHULKER_BOX)), "shulker retains nested-box restriction")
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
        val ender = GameTestCarriedAccess.openOnServer(player, 9, 2)
        player.inventoryMenu.broadcastFullState()
        check(ender.kind == CarriedKind.ENDER && snapshots.last() == 46 && CarriedContainerAccess.interactionSlot(player.inventoryMenu, 46) == null &&
            !clickWithOnlyToken(player, box.token, 46, 0, ClickType.PICKUP),
            "confirmed table keeps empty pending slots and rejects old authorization")
        val duplicate = GameTestCarriedAccess.openOnServer(player, 11, 3)
        check(duplicate.status == 3 && duplicate.token == 0L && player.inventoryMenu.slots.size == 46,
            "a second ender source cannot add a module, bank or capacity")
        check(!GameTestCarriedAccess.readyOnServer(player, box.token) &&
            GameTestCarriedAccess.readyOnServer(player, ender.token) && snapshots.last() == 46 && CarriedContainerAccess.externalSlots(player.inventoryMenu).size == 27,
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
        check(player.enderChestInventory.getItem(0).count == 6 && CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty(),
            "detaching an ender view leaves its storage intact")

        // The vanilla block entry uses this exact ChestMenu/backing combination.
        val chest = ChestMenu.threeRows(1, player.inventory, player.enderChestInventory)
        player.containerMenu = chest
        chest.clicked(0, 0, ClickType.PICKUP, player)
        chest.clicked(1, 0, ClickType.PICKUP, player)
        player.doCloseContainer()
        val reopened = GameTestCarriedAccess.openOnServer(player, 9, 4)
        check(GameTestCarriedAccess.readyOnServer(player, reopened.token) &&
            item(player.inventoryMenu, 46).isEmpty && item(player.inventoryMenu, 47).count == 6,
            "ChestMenu mutations return through the carried view of the same ender inventory")
        clickWithOnlyToken(player, reopened.token, 47, 1, ClickType.PICKUP)
        CarriedContainerAccess.close(player, reopened.token)
        check(player.enderChestInventory.getItem(1).count == 3 && player.inventoryMenu.carried.count == 3,
            "module close preserves real storage and a held cursor")
        player.doCloseContainer()
        check(player.inventoryMenu.carried.isEmpty &&
            (0..35).sumOf { if (player.inventory.getItem(it).`is`(Items.DIAMOND)) player.inventory.getItem(it).count else 0 } == 3,
            "GUI close returns the shared cursor once, without clearing ender storage")
        val finalBox = GameTestCarriedAccess.openOnServer(player, 10, 5)
        check(GameTestCarriedAccess.readyOnServer(player, finalBox.token) &&
            item(player.inventoryMenu, 46).count == 2 && item(player.inventoryMenu, 47).count == 3 &&
            !requireNotNull(CarriedContainerAccess.interactionSlot(player.inventoryMenu, 48)).mayPlace(ItemStack(Items.SHULKER_BOX)) && player.inventoryMenu.slots.size == 46,
            "alternating back to shulker restores only its committed components and restriction")
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun ordinarySourcePickupShiftNumberAndSingleThrowCloseBeforeMovingWithoutLoss(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        repeat(4) { action ->
            val player = fixture.create()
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
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun doubleCollectMayRevokeIndirectSourceButFinishesTheAuthorizedRealInventoryScan(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(0, ItemStack(Items.ENDER_CHEST, 4))
        player.enderChestInventory.setItem(0, ItemStack(Items.ENDER_CHEST, 5))
        val token = CarriedContainerAccess.open(player, 0)
        player.inventoryMenu.carried = ItemStack(Items.ENDER_CHEST, 1)
        check(clickWithOnlyToken(player, token, 10, 0, ClickType.PICKUP_ALL), "native collection processed")
        check(CarriedContainerAccess.accesses(player).isEmpty() && player.inventory.getItem(0).isEmpty &&
            player.enderChestInventory.getItem(0).isEmpty && player.inventoryMenu.carried.count == 10 &&
            CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty(),
            "indirect source collection revokes immediately but the same operation completes without losing backing")
        check(GameTestCarriedAccess.intent(player, emptyList(), 12, 0, ClickType.PICKUP), "next managed native pickup")
        check(player.inventoryMenu.carried.isEmpty && player.inventory.getItem(12).count == 10,
            "no operation or drag state leaks into the next native click")
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun ordinaryDragAcrossPlayerAndEnderCellsKeepsOneCursorAndAuthorization(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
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
    }
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun onlyDirectMainOrHotbarSourcesAuthorizeAndLateReadyCannotReviveClosedOrReplacedSource(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(40, ItemStack(Items.ENDER_CHEST, 2))
        player.inventoryMenu.carried = ItemStack(Items.ENDER_CHEST, 4)
        player.enderChestInventory.setItem(0, ItemStack(Items.ENDER_CHEST, 3))
        val nested = NonNullList.withSize(27, ItemStack.EMPTY)
        nested[0] = ItemStack(Items.ENDER_CHEST, 7)
        player.inventory.setItem(10, ItemStack(Items.SHULKER_BOX).apply {
            set(DataComponents.CONTAINER, ItemContainerContents.fromItems(nested))
        })
        listOf(40, -1, 46, 72, 36, 9).forEachIndexed { index, source ->
            val denied = GameTestCarriedAccess.openOnServer(player, source, index.toLong() + 1)
            check(denied.status == 2 && denied.token == 0L && player.inventoryMenu.slots.size == 46,
                "offhand, cursor, internal-container and missing sources cannot authorize ender access")
        }
        val source = ItemStack(Items.ENDER_CHEST, 6)
        player.inventory.setItem(0, source)
        val pending = GameTestCarriedAccess.openOnServer(player, 0, 7)
        check(pending.status == 0 && player.inventoryMenu.slots.size == 46, "direct hotbar source grants only pending access")
        CarriedContainerAccess.close(player, pending.token)
        check(!GameTestCarriedAccess.readyOnServer(player, pending.token) &&
            player.inventoryMenu.slots.size == 46 && player.enderChestInventory.getItem(0).count == 3 &&
            player.inventoryMenu.carried.count == 4, "late Ready after Close cannot attach or alter inventories")
        val replaced = GameTestCarriedAccess.openOnServer(player, 0, 8)
        player.inventory.setItem(0, source.copy())
        check(!GameTestCarriedAccess.readyOnServer(player, replaced.token) &&
            player.inventoryMenu.slots.size == 46, "a replacement cannot revive pending access even with identical contents")
        val next = GameTestCarriedAccess.openOnServer(player, 0, 9)
        check(GameTestCarriedAccess.readyOnServer(player, next.token) &&
            player.inventoryMenu.slots.size == 46 && CarriedContainerAccess.externalSlots(player.inventoryMenu).size == 27, "explicit new hotbar authorization activates one independent bank")
        player.setGameMode(GameType.CREATIVE)
        CarriedContainerAccess.check(player)
        check(CarriedContainerAccess.accesses(player).isEmpty() &&
            player.inventoryMenu.slots.size == 46 && CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty() &&
            player.inventoryMenu.carried.count == 4 && player.enderChestInventory.getItem(0).count == 3,
            "creative transition ends ender access and still wraps only original inventory slots")
    }
}

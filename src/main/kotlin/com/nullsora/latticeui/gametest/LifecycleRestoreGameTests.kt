package com.nullsora.latticeui.gametest

import com.mojang.authlib.GameProfile
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerConfig
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.buffer.Unpooled
import net.minecraft.core.NonNullList
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.level.GameType
import net.minecraft.world.level.GameRules
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.phys.AABB
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.tick.PlayerTickEvent
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.network.connection.ConnectionType
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import java.util.UUID
import java.util.function.Consumer

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object LifecycleRestoreGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun player(helper: GameTestHelper, profile: GameProfile = GameProfile(UUID.randomUUID(), "lifecycle-test")): ServerPlayer {
        val cookie = CommonListenerCookie.createInitial(profile, false)
        val player = ServerPlayer(helper.level.server, helper.level, profile, cookie.clientInformation())
        val connection = Connection(PacketFlow.SERVERBOUND)
        EmbeddedChannel(connection)
        helper.level.server.playerList.placeNewPlayer(connection, player, cookie)
        player.setGameMode(GameType.SURVIVAL)
        return player
    }

    private fun box(count: Int) = ItemStack(Items.SHULKER_BOX).apply {
        val items = NonNullList.withSize(27, ItemStack.EMPTY)
        items[0] = ItemStack(Items.APPLE, count)
        set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items))
    }

    private fun open(player: ServerPlayer, source: Int, id: Long) =
        CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(source, id)).also {
            check(it.token > 0 && CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)), "source actually displayed")
        }

    private class Capture : ContainerSynchronizer {
        val snapshots = mutableListOf<List<ItemStack>>()
        val cursors = mutableListOf<ItemStack>()
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            snapshots.add(items.map { it.copy() }); cursors.add(carried.copy())
        }
        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) = Unit
        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
        fun clear() { snapshots.clear(); cursors.clear() }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeLogoutWhileDisplayedSavesLatestSourcesAndFreshLoginBatchSyncsOnce(helper: GameTestHelper) {
        val old = player(helper)
        old.inventory.setItem(9, box(5))
        old.inventory.setItem(10, box(7))
        old.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
        old.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val states = listOf(open(old, 10, 1), open(old, 9, 2), open(old, 11, 3))
        check(CarriedContainerAccess.click(old, states.map { it.token }, 73, 1, ClickType.PICKUP) &&
            CarriedContainerAccess.click(old, states.map { it.token }, 12, 0, ClickType.PICKUP), "commit three apples into native inventory before logout")
        helper.level.server.playerList.remove(old) // No client Close at all.
        val next = player(helper, old.gameProfile)
        check(next !== old && next.inventory.getItem(9) !== old.inventory.getItem(9) &&
            next.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            next.inventory.getItem(12).`is`(Items.APPLE) && next.inventory.getItem(12).count == 3 &&
            next.inventoryMenu.carried.isEmpty && next.enderChestInventory.getItem(0).count == 6,
            "native archive reload has literal latest two/seven source apples, three native apples, six diamonds and no copied cursor")
        val capture = Capture()
        next.inventoryMenu.setSynchronizer(capture)
        val reply = CarriedContainerPackets.savedRestoreOnServer(next, CarriedContainerPackets.SavedRestore(1))
        check(reply.results.map { it.sourceInventoryIndex } == listOf(10, 9, 11) && reply.results.all { it.status == 0 && it.token > 0 } &&
            reply.results.none { result -> result.token in states.map { it.token } }, "new login queries only previously displayed sources in original open order with fresh pending tokens")
        next.inventoryMenu.broadcastFullState()
        check(capture.snapshots.last().size == 46 && CarriedContainerAccess.accesses(next).none { it.ready } &&
            !CarriedContainerAccess.click(old, states.map { it.token }, 46, 0, ClickType.PICKUP) &&
            !CarriedContainerPackets.readyOnServer(next, CarriedContainerPackets.Ready(reply.results.first().token)), "pending snapshot is native-only; old entity and single Ready have no batch authority")
        capture.clear()
        check(CarriedContainerPackets.batchReadyOnServer(next, CarriedContainerPackets.BatchReady(1, reply.results.map { it.token })) &&
            capture.snapshots.size == 1 && capture.snapshots.single()[46].count == 7 && capture.snapshots.single()[73].count == 2 &&
            capture.snapshots.single()[100].`is`(Items.DIAMOND) && capture.snapshots.single()[100].count == 6 &&
            capture.cursors.single().isEmpty && !CarriedContainerPackets.batchReadyOnServer(next, CarriedContainerPackets.BatchReady(1, reply.results.map { it.token })),
            "one batch Ready reveals literal current contents in exactly one actual native snapshot and cannot replay")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun controlledArchiveLoadRejectsEveryFullDataMismatchAtOriginalSlotWithoutWritingSnapshots(helper: GameTestHelper) {
        for (path in 0..6) {
            val old = player(helper)
            old.inventory.setItem(9, box(5).apply { set(DataComponents.CUSTOM_NAME, Component.literal("original")) })
            old.inventory.setItem(10, box(7))
            open(old, 9, 1); open(old, 10, 2)
            val archive = old.saveWithoutId(CompoundTag())
            val inventory = archive.getList("Inventory", Tag.TAG_COMPOUND.toInt())
            val index = (0 until inventory.size).first { inventory.getCompound(it).getByte("Slot").toInt() == 9 }
            val input = inventory.getCompound(index)
            when (path) {
                0 -> input.getCompound("components").putString("minecraft:custom_name", "\"renamed\"")
                1 -> input.getCompound("components").put("minecraft:custom_data", CompoundTag().apply { putInt("marker", 17) })
                2 -> input.putString("id", "minecraft:red_shulker_box")
                3 -> input.putInt("count", 2)
                4 -> {
                    val changed = box(8).apply { set(DataComponents.CUSTOM_NAME, Component.literal("original")) }.save(old.registryAccess()) as CompoundTag
                    changed.putByte("Slot", 9); inventory[index] = changed
                }
                5 -> input.putByte("Slot", 12)
                else -> archive.getCompound("NeoForgeData").getCompound(CarriedContainerAccess.RESTORE_DATA_KEY)
                    .getList("sources", Tag.TAG_COMPOUND.toInt()).getCompound(0).getCompound("expected")
                    .put("neoforge:attachments", CompoundTag().apply { putInt("known-test-input", 17) })
            }
            helper.level.server.playerList.remove(old)
            val next = player(helper, old.gameProfile)
            next.load(archive)
            val reply = CarriedContainerPackets.savedRestoreOnServer(next, CarriedContainerPackets.SavedRestore(1))
            check(reply.results.map { it.sourceInventoryIndex } == listOf(9, 10) && reply.results.map { it.status } == listOf(4, 0) &&
                reply.results.first().token == 0L && reply.results.first().bankId == -1, "full native saved data mismatch returns original source key denial without affecting seven-apple sibling, path=$path")
            check(CarriedContainerPackets.batchReadyOnServer(next, CarriedContainerPackets.BatchReady(1, listOf(reply.results[1].token))) &&
                next.inventoryMenu.getSlot(46).item.count == 7 && next.inventoryMenu.carried.isEmpty, "only the valid sibling gets fresh authority")
            val source = next.inventory.getItem(if (path == 5) 12 else 9)
            check(source.count == if (path == 3) 2 else 1, "refusal never replaces source quantity")
            check(source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == if (path == 4) 8 else 5,
                "comparison snapshot never overwrites current source contents, path=$path")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun actualPlayerListRespawnUsesHandedOffInventoryAndNativeCursorIsNeverCopied(helper: GameTestHelper) {
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val original = rule.get()
        try {
            for (path in 0..2) {
                rule.set(path == 0, helper.level.server)
                val old = player(helper)
                old.moveTo(helper.absolutePos(BlockPos(2 + path * 8, 1, 2)).center, 0f, 0f)
                val source = box(5)
                old.inventory.setItem(9, source); old.inventory.setItem(10, box(7))
                old.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
                old.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
                val states = (9..11).map { open(old, it, it.toLong()) }
                check(CarriedContainerAccess.click(old, states.map { it.token }, 46, 1, ClickType.PICKUP) && old.inventoryMenu.carried.count == 3,
                    "native pickup leaves source two and the sole native cursor three")
                old.health = 0f; old.die(old.damageSources().genericKill())
                val deathPosition = old.blockPosition()
                val next = if (path == 2) {
                    helper.level.server.playerList.remove(old)
                    player(helper, old.gameProfile)
                } else helper.level.server.playerList.respawn(old, false, Entity.RemovalReason.KILLED)
                check(next !== old && CarriedContainerAccess.accesses(old).isEmpty() &&
                    states.all { !CarriedContainerPackets.readyOnServer(old, CarriedContainerPackets.Ready(it.token)) } &&
                    !CarriedContainerAccess.click(old, states.map { it.token }, 46, 0, ClickType.PICKUP), "only the actual new entity can ever restore; death retires old authority")
                repeat(3) { old.doCloseContainer(); next.doCloseContainer() }
                val drops = helper.level.getEntitiesOfClass(ItemEntity::class.java, AABB(deathPosition).inflate(3.0))
                check(drops.filter { it.item.`is`(Items.APPLE) }.sumOf { it.item.count } == 3 && next.inventoryMenu.carried.isEmpty &&
                    old.inventoryMenu.carried.isEmpty, "native death/clone/removal drops the sole three-apple cursor once and never clones it, path=$path drops=${drops.map { it.item }}")
                val capture = Capture(); next.inventoryMenu.setSynchronizer(capture); capture.clear()
                val reply = CarriedContainerPackets.savedRestoreOnServer(next, CarriedContainerPackets.SavedRestore(1))
                if (path == 0) {
                    check(next.inventory.getItem(9) === source && reply.results.map { it.sourceInventoryIndex } == listOf(9, 10, 11) &&
                        reply.results.all { it.token > 0 }, "native keepInventory actually hands off original references and only recorded sources")
                    check(CarriedContainerPackets.batchReadyOnServer(next, CarriedContainerPackets.BatchReady(1, reply.results.map { it.token })) &&
                        capture.snapshots.size == 1 && capture.snapshots.single()[46].count == 2 && capture.snapshots.single()[73].count == 7 &&
                        capture.snapshots.single()[100].count == 6 && next.inventory.getItem(11).count == 3,
                        "actual respawn restores current two/seven source apples and six ender diamonds once")
                } else {
                    check(next.inventory.getItem(9).isEmpty && reply.results.isEmpty(), "non-keep actual inventory or dying before quit reload has no restore intent")
                    next.health = 20f
                    next.inventory.setItem(9, source)
                    check(CarriedContainerPackets.savedRestoreOnServer(next, CarriedContainerPackets.SavedRestore(2)).results.isEmpty() &&
                        source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 && capture.snapshots.isEmpty(),
                        "picking the intact dropped source back up cannot revive lost intent or issue a snapshot")
                }
            }
            helper.succeed()
        } finally { rule.set(original, helper.level.server) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun liveCopyHandRoundTripQuantityComponentTickAndDirectInventoryLoadCannotSurviveArchiveReload(helper: GameTestHelper) {
        for (path in 0..4) {
            val player = player(helper)
            player.inventory.selected = 0
            val source = box(5)
            player.inventory.setItem(0, source); player.inventory.setItem(9, box(7))
            player.inventory.setItem(40, ItemStack(Items.CARROT, 2))
            val opened = listOf(open(player, 0, 1), open(player, 9, 2))
            when (path) {
                0 -> player.inventory.setItem(0, source.copy())
                1 -> repeat(2) { player.connection.handlePlayerAction(ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN)) }
                2 -> { source.grow(1); source.shrink(1) }
                3 -> { val input = player.inventory.save(net.minecraft.nbt.ListTag()); player.inventory.load(input) }
                else -> { source.set(DataComponents.CONTAINER, box(8).get(DataComponents.CONTAINER)!!); NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(player)) }
            }
            check(CarriedContainerAccess.accesses(player).none { it.token == opened.first().token } &&
                !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(opened.first().token)),
                "online replacement/roundtrip/count/direct load/component change revokes the source before native save, path=$path")
            val archive = player.saveWithoutId(CompoundTag())
            player.load(archive)
            val reply = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(3))
            check(reply.results.map { it.sourceInventoryIndex } == if (path == 3) emptyList<Int>() else listOf(9),
                "native equivalence cannot revive intent already cancelled by online guards, path=$path")
            if (path != 3) check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(3, reply.results.map { it.token })) &&
                player.inventoryMenu.getSlot(46).item.count == 7, "untouched sibling restores independently")
            check(player.inventory.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == if (path == 4) 8 else 5,
                "cancelled source remains the server's actual five/eight apples")
            check(player.inventory.getItem(9)
                .get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 && player.inventoryMenu.carried.isEmpty,
                "movement and reloading conserve literal five/seven contents and never materialize a cursor")
        }
        helper.succeed()
    }

    private fun rejects(action: () -> Unit): Boolean = try { action(); false } catch (_: IllegalArgumentException) { true }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun savedCatalogWireIsBoundedAndKeepsStableOriginalSourceKeysForDeniedEntries(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(9, box(5)); player.inventory.setItem(10, box(7))
        open(player, 9, 1); open(player, 10, 2); player.doCloseContainer()
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess(), ConnectionType.NEOFORGE)
        try {
            CarriedContainerPackets.SavedRestore.CODEC.encode(buf, CarriedContainerPackets.SavedRestore(3))
            val query = CarriedContainerPackets.SavedRestore.CODEC.decode(buf)
            check(query.requestId == 3L && buf.readableBytes() == 0, "query contains only a monotonic request ID")
            val state = CarriedContainerPackets.savedRestoreOnServer(player, query)
            buf.clear(); CarriedContainerPackets.SavedState.CODEC.encode(buf, state)
            val reply = CarriedContainerPackets.SavedState.CODEC.decode(buf)
            check(reply == state && reply.results.map { it.sourceInventoryIndex } == listOf(9, 10) && buf.readableBytes() == 0,
                "wire preserves original ordered direct slot keys and fresh grants")
            val mixed = reply.copy(results = listOf(reply.results[0].copy(token = 0, status = 4, bankId = -1), reply.results[1]))
            buf.clear(); CarriedContainerPackets.SavedState.CODEC.encode(buf, mixed)
            check(CarriedContainerPackets.SavedState.CODEC.decode(buf) == mixed && buf.readableBytes() == 0, "denial retains slot nine for client presentation matching, never auth")
            for (count in listOf(-1, 37, Int.MAX_VALUE)) {
                buf.clear(); buf.writeLong(4); buf.writeVarInt(count)
                check(rejects { CarriedContainerPackets.SavedState.CODEC.decode(buf) }, "read count is bounded BEFORE allocating entries")
            }
            for (results in listOf(List(37) { reply.results.first() }, listOf(reply.results[0], reply.results[0]),
                listOf(reply.results[0].copy(token = 0)), listOf(reply.results[0].copy(sourceInventoryIndex = 36)),
                listOf(reply.results[0].copy(status = 4)), listOf(reply.results[0], reply.results[1].copy(bankId = reply.results[0].bankId)))) {
                buf.clear()
                check(rejects { CarriedContainerPackets.SavedState.CODEC.encode(buf, reply.copy(results = results)) }, "wire rejects oversized, duplicate or malformed grants")
            }
            val capture = Capture(); player.inventoryMenu.setSynchronizer(capture)
            capture.clear()
            check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(3, reply.results.map { it.token })) &&
                capture.snapshots.size == 1 && capture.snapshots.single()[46].count == 5 && capture.snapshots.single()[73].count == 7,
                "decoded saved catalog uses the existing once-only BatchReady phase and one real snapshot")
            helper.succeed()
        } finally { buf.release() }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun keepInventoryDeathQuitAndNativeDeadLoginPreserveOnlyIntentUntilActualRespawn(helper: GameTestHelper) {
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val original = rule.get()
        try {
            rule.set(true, helper.level.server)
            val old = player(helper)
            old.inventory.setItem(9, box(5)); old.inventory.setItem(10, box(7))
            old.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
            old.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
            val previous = (9..11).map { open(old, it, it.toLong()) }
            old.health = 0f
            old.saveWithoutId(CompoundTag()) // Save may observe death before a Tick or LivingDeath callback.
            NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(old))
            check(CarriedContainerAccess.accesses(old).isEmpty(), "a native tick observing health zero revokes authority without consuming valid handoff intent")
            old.die(old.damageSources().genericKill())
            NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(old))
            helper.level.server.playerList.remove(old)
            val dead = player(helper, old.gameProfile)
            check(dead.health == 0f && !dead.isAlive && dead.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5,
                "actual native login reloads the dead keep-inventory archive, not a fabricated alive player")
            check(CarriedContainerPackets.savedRestoreOnServer(dead, CarriedContainerPackets.SavedRestore(1)).results.isEmpty() &&
                previous.all { !CarriedContainerPackets.readyOnServer(dead, CarriedContainerPackets.Ready(it.token)) } &&
                !CarriedContainerAccess.click(dead, previous.map { it.token }, 46, 0, ClickType.PICKUP), "dead catalog query and old tokens cannot grant any authority")
            NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(dead))
            dead.saveWithoutId(CompoundTag())
            helper.level.server.playerList.remove(dead)
            val stillDead = player(helper, old.gameProfile)
            val next = helper.level.server.playerList.respawn(stillDead, false, Entity.RemovalReason.KILLED)
            val capture = Capture(); next.inventoryMenu.setSynchronizer(capture); capture.clear()
            val reply = CarriedContainerPackets.savedRestoreOnServer(next, CarriedContainerPackets.SavedRestore(1))
            check(reply.results.map { it.sourceInventoryIndex } == listOf(9, 10, 11) && reply.results.all { it.token > 0 } &&
                reply.results.none { it.token in previous.map { oldState -> oldState.token } }, "dead tick/save/logout/reload must retain equivalent inventory intent for the actual new respawn entity")
            check(CarriedContainerPackets.batchReadyOnServer(next, CarriedContainerPackets.BatchReady(1, reply.results.map { it.token })) &&
                capture.snapshots.size == 1 && capture.snapshots.single()[46].count == 5 && capture.snapshots.single()[73].count == 7 &&
                capture.snapshots.single()[100].count == 6 && next.inventoryMenu.carried.isEmpty,
                "actual respawn finally reveals five/seven source apples and six real diamonds in one snapshot")
            helper.succeed()
        } finally { rule.set(original, helper.level.server) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeArchiveMissingForeignDuplicateCorruptAndOversizedRecordsFailClosedIndependently(helper: GameTestHelper) {
        for (path in 0..10) {
            val player = player(helper)
            player.inventory.setItem(9, box(5).apply {
                if (path == 10) set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putByteArray("large", ByteArray(1024 * 1024)) }))
            })
            player.inventory.setItem(10, box(7)); player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
            player.inventory.setItem(12, ItemStack(Items.ENDER_CHEST, 3))
            player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
            val states = (9..11).map { open(player, it, it.toLong()) }
            val archive = player.saveWithoutId(CompoundTag())
            val data = archive.getCompound("NeoForgeData").getCompound(CarriedContainerAccess.RESTORE_DATA_KEY)
            val entries = data.getList("sources", Tag.TAG_COMPOUND.toInt())
            when (path) {
                0 -> archive.remove("NeoForgeData")
                1 -> archive.getCompound("NeoForgeData").remove(CarriedContainerAccess.RESTORE_DATA_KEY)
                2 -> data.putUUID("owner", UUID.randomUUID())
                3 -> entries.add(entries.getCompound(0).copy())
                4 -> entries.add(entries.getCompound(2).copy().apply { putInt("slot", 12) })
                5 -> data.put("sources", ListTag().apply { repeat(37) { add(entries.getCompound(0).copy()) } })
                6 -> entries.getCompound(0).put("expected", StringTag.valueOf("corrupt"))
                7 -> entries.getCompound(0).getCompound("expected").putByteArray("large", ByteArray(1024 * 1024))
                8 -> data.putByteArray("oversized-root", ByteArray(8 * 1024 * 1024))
                9 -> entries.add(entries.getCompound(0).copy().apply { put("expected", StringTag.valueOf("duplicate-corrupt")) })
                else -> check(entries.size == 2 && entries.getCompound(0).getInt("slot") == 10,
                    "native writer uses the same per-source data bound as the reader without losing smaller sibling intents")
            }
            player.load(archive) // SAME entity: absent data must not reuse its previous persistent key.
            val reply = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(12))
            val slots = when (path) {
                0, 1, 2, 5, 8 -> emptyList()
                4 -> listOf(9, 10)
                else -> listOf(10, 11)
            }
            check(reply.results.map { it.sourceInventoryIndex } == slots && reply.results.all { it.token > 0 },
                "native record corruption rejects only valid-shape siblings it compromises, path=$path slots=${reply.results.map { it.sourceInventoryIndex }}")
            check(states.all { !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(it.token)) }, "controlled read revoked every old access token")
            if (slots.isNotEmpty()) check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(12, reply.results.map { it.token })), "remaining valid source subset may Ready once")
            check(player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
                player.inventory.getItem(11).count == 3 && player.inventory.getItem(12).count == 3 && player.enderChestInventory.getItem(0).count == 6 &&
                player.inventoryMenu.carried.isEmpty, "no malformed preference ever writes its comparison data into literal current inventories")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun loadedCatalogMergesNewEligibleIntentButNeverPendingExplicitEndOrSupersededHistory(helper: GameTestHelper) {
        val player = player(helper)
        player.inventory.setItem(9, box(5)); player.inventory.setItem(10, box(7))
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3)); player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        (9..11).forEach { open(player, it, it.toLong()) }
        val input = player.saveWithoutId(CompoundTag())
        input.getList("Inventory", Tag.TAG_COMPOUND.toInt()).getCompound(0).getCompound("components")
            .put("minecraft:custom_data", CompoundTag().apply { putInt("changed", 17) })
        player.load(input.copy())
        player.inventory.setItem(12, box(9))
        val manual = open(player, 12, 12)
        check(CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(13)).results.none { it.sourceInventoryIndex == 12 },
            "an active Ready record is saved preference but never another pending bank while already visible")
        player.doCloseContainer() // Retains only the actual displayed manual source; query consumed old eligible sources.
        // Reload the original catalog; the new manual preference is then established beside it.
        player.load(input.copy())
        player.inventory.setItem(12, box(9))
        val latest = open(player, 12, 14)
        check(CarriedContainerAccess.click(player, listOf(latest.token), 46, 1, ClickType.PICKUP) &&
            CarriedContainerAccess.click(player, listOf(latest.token), 15, 0, ClickType.PICKUP), "manual source commits four apples and five into native inventory")
        CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(latest.token, true))
        player.inventory.setItem(13, box(11)); player.inventory.setItem(14, box(13))
        val pending = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(13, 15))
        val ended = open(player, 14, 16)
        CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(ended.token))
        val superseded = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(10, 17))
        CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(superseded.token))
        val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.clear()
        val reply = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(18))
        check(reply.results.map { it.sourceInventoryIndex } == listOf(9, 11, 12) && reply.results.map { it.status } == listOf(4, 0, 0),
            "loaded denied keys stay ordered, authoritative newer eligible intent appends once, pending/explicit end/supersession never appear")
        CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(latest.token))
        CarriedContainerPackets.closeOnServer(player, CarriedContainerPackets.Close(manual.token))
        check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(18, reply.results.filter { it.status == 0 }.map { it.token })) &&
            capture.snapshots.size == 1 && capture.snapshots.single()[46].isEmpty && capture.snapshots.single()[73].count == 6 &&
            capture.snapshots.single()[100].count == 4 && CarriedContainerAccess.accesses(player).any { it.token == pending.token && !it.ready },
            "old Close tokens cannot cancel new records; independent manual pending stays redacted while eligible batch syncs once")
        val archive = player.saveWithoutId(CompoundTag())
        player.load(archive)
        val restored = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(19))
        check(restored.results.map { it.sourceInventoryIndex } == listOf(11, 12) && restored.results.all { it.token > 0 } &&
            player.inventory.getItem(12).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 && player.inventory.getItem(15).count == 5 &&
            player.inventory.getItem(13).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 11 && player.inventory.getItem(14)
                .get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 13 && player.inventoryMenu.carried.isEmpty,
            "same native archive contains latest four/five apple split and only two Ready intents, never pending authority or explicit-ended history")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun retiredNativeSourceRoundTripsAndCountsCancelFrozenIntentBeforeActualClone(helper: GameTestHelper) {
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val original = rule.get()
        try {
            rule.set(true, helper.level.server)
            for (path in 0..5) {
                val old = player(helper)
                old.inventory.selected = 0
                val source = box(5)
                old.inventory.setItem(0, source); old.inventory.setItem(9, box(7))
                old.inventory.setItem(10, ItemStack(Items.ENDER_CHEST, 3)); old.inventory.setItem(40, ItemStack(Items.CARROT, 2))
                old.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
                val states = listOf(open(old, 0, 1), open(old, 9, 2), open(old, 10, 3))
                old.health = 0f; old.die(old.damageSources().genericKill())
                when (path) {
                    0 -> { old.inventory.setItem(0, source.copy()); old.inventory.setItem(0, source) }
                    1 -> repeat(2) {
                        old.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, old.offhandItem.also {
                            old.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, old.mainHandItem)
                        })
                    } // Native setItemSlot is the production F-swap write, also used by native/mod hand operations on a dead owner.
                    2 -> { source.grow(1); source.shrink(1) }
                    3 -> { old.inventory.removeItem(source); old.inventory.setItem(0, source) }
                    4 -> old.inventory.load(old.inventory.save(ListTag()))
                    else -> { val ender = old.inventory.getItem(10); ender.grow(1); ender.shrink(1) }
                }
                NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(old))
                old.saveWithoutId(CompoundTag())
                val next = helper.level.server.playerList.respawn(old, false, Entity.RemovalReason.KILLED)
                val reply = CarriedContainerPackets.savedRestoreOnServer(next, CarriedContainerPackets.SavedRestore(1))
                val expected = when (path) { 4 -> emptyList(); 5 -> listOf(0, 9); else -> listOf(9, 10) }
                check(reply.results.map { it.sourceInventoryIndex } == expected && reply.results.all { it.token > 0 },
                    "native retired-owner movement/copy/count round trips cannot be forgiven by equivalent clone data, path=$path actual=${reply.results.map { it.sourceInventoryIndex }}")
                if (expected.isNotEmpty()) check(CarriedContainerPackets.batchReadyOnServer(next, CarriedContainerPackets.BatchReady(1, reply.results.map { it.token })), "unmoved frozen siblings rebind only to the actual clone")
                check(states.all { !CarriedContainerPackets.readyOnServer(old, CarriedContainerPackets.Ready(it.token)) } &&
                    next.inventory.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 && next.inventory.getItem(9)
                        .get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 && next.inventory.getItem(10).count == 3 &&
                    next.enderChestInventory.getItem(0).count == 6 && next.inventoryMenu.carried.isEmpty,
                    "retired cleanup and native handoff leave literal five/seven apples, three sources and six diamonds without cursor duplication")
            }
            helper.succeed()
        } finally { rule.set(original, helper.level.server) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun thirtySixNativeSavedSourcesKeepEachPlayersOrderAndSynchronizeExactlyOnceAfterLogin(helper: GameTestHelper) {
        val oldA = player(helper); val oldB = player(helper)
        for (slot in 0..35) {
            oldA.inventory.setItem(slot, box(4))
            oldB.inventory.setItem(slot, if (slot == 35) ItemStack(Items.ENDER_CHEST, 3) else box(7))
        }
        oldB.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val aOrder = (35 downTo 0).toList()
        val bOrder = (10..35).toList() + (0..9).toList()
        val oldATokens = aOrder.mapIndexed { index, source -> open(oldA, source, index.toLong() + 1).token }
        val oldBTokens = bOrder.mapIndexed { index, source -> open(oldB, source, index.toLong() + 1).token }
        val foreignInput = oldA.saveWithoutId(CompoundTag())
        helper.level.server.playerList.remove(oldA); helper.level.server.playerList.remove(oldB)
        val a = player(helper, oldA.gameProfile); val b = player(helper, oldB.gameProfile)
        val foreign = player(helper)
        foreign.load(foreignInput)
        check(CarriedContainerPackets.savedRestoreOnServer(foreign, CarriedContainerPackets.SavedRestore(1)).results.isEmpty() &&
            CarriedContainerAccess.accesses(foreign).isEmpty(), "another profile cannot resume preferences from the same native inventory archive")
        val aCapture = Capture(); val bCapture = Capture()
        a.inventoryMenu.setSynchronizer(aCapture); b.inventoryMenu.setSynchronizer(bCapture)
        aCapture.clear(); bCapture.clear()
        val ar = CarriedContainerPackets.savedRestoreOnServer(a, CarriedContainerPackets.SavedRestore(1))
        val br = CarriedContainerPackets.savedRestoreOnServer(b, CarriedContainerPackets.SavedRestore(1))
        val at = ar.results.map { it.token }; val bt = br.results.map { it.token }
        check(ar.results.map { it.sourceInventoryIndex } == aOrder && br.results.map { it.sourceInventoryIndex } == bOrder &&
            (ar.results + br.results).all { it.status == 0 } && (at + bt).toSet().size == 72 &&
            (at + bt).none { it in oldATokens || it in oldBTokens } && aCapture.snapshots.isEmpty() && bCapture.snapshots.isEmpty(),
            "native 36-source capacity has independent original open order and fresh pending authority, with no early full snapshots")
        check(CarriedContainerPackets.savedRestoreOnServer(a, CarriedContainerPackets.SavedRestore(1)).results.isEmpty() &&
            CarriedContainerPackets.openOnServer(b, CarriedContainerPackets.Open(10, 1)).token == 0L &&
            !CarriedContainerPackets.readyOnServer(a, CarriedContainerPackets.Ready(bt.first())) &&
            !CarriedContainerPackets.batchReadyOnServer(a, CarriedContainerPackets.BatchReady(99, bt)),
            "stale query/Open and foreign or unrelated Ready cannot touch the current saved phase")
        oldATokens.forEach { CarriedContainerPackets.closeOnServer(a, CarriedContainerPackets.Close(it)) }
        check(CarriedContainerPackets.batchReadyOnServer(a, CarriedContainerPackets.BatchReady(1, at)) &&
            CarriedContainerPackets.batchReadyOnServer(b, CarriedContainerPackets.BatchReady(1, bt)) &&
            aCapture.snapshots.size == 1 && bCapture.snapshots.size == 1, "each normal native 36-source restore emits exactly ONE actual full snapshot")
        check((0..35).all { aCapture.snapshots.single()[46 + it * 27].count == 4 } &&
            (0..35).all { position -> bCapture.snapshots.single()[46 + position * 27].let {
                if (position == 25) it.`is`(Items.DIAMOND) && it.count == 6 else it.`is`(Items.APPLE) && it.count == 7
            } } && aCapture.cursors.single().isEmpty && bCapture.cursors.single().isEmpty,
            "literal four/seven-apple banks and the actual six-diamond ender follow each player's saved ordering")
        check(!CarriedContainerPackets.batchReadyOnServer(a, CarriedContainerPackets.BatchReady(1, at)) &&
            !CarriedContainerAccess.click(a, bt, 991, 0, ClickType.PICKUP) &&
            CarriedContainerAccess.click(a, at, 991, 1, ClickType.PICKUP) && a.inventoryMenu.carried.count == 2 &&
            a.inventory.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            (1..35).all { a.inventory.getItem(it).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 } &&
            b.inventory.getItem(35).count == 3 && b.enderChestInventory.getItem(0).count == 6 && b.inventoryMenu.carried.isEmpty &&
            aCapture.snapshots.size == 1 && bCapture.snapshots.size == 1,
            "once-only and player-bound tokens conserve the literal final-bank two/two split without extra full syncs")
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun savedBatchKeepsFirstOpenOrderAndRejectsMalformedSupersedingAndChangedSourceAuthority(helper: GameTestHelper) {
        val setting = CarriedContainerConfig.SHULKER_ACCESS_ENABLED
        val original = setting.get()
        try {
            setting.set(true)
            for (path in 0..7) {
                val player = player(helper)
                player.inventory.setItem(9, box(5)); player.inventory.setItem(10, ItemStack(Items.ENDER_CHEST, 3))
                player.inventory.setItem(11, box(7)); player.inventory.setItem(12, box(9))
                player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
                val first = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(9, 1))
                val second = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(10, 2))
                check(player.saveWithoutId(CompoundTag()).getCompound("NeoForgeData").getCompound(CarriedContainerAccess.RESTORE_DATA_KEY)
                    .getList("sources", Tag.TAG_COMPOUND.toInt()).isEmpty(), "pending manual requests cannot be native saved intent")
                check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(second.token)) &&
                    CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(first.token)), "two sources Ready in a reordered arrival sequence")
                if (path == 7) {
                    player.enderChestInventory.setItem(1, ItemStack(Items.ENDER_CHEST, 2))
                    check(CarriedContainerAccess.click(player, listOf(first.token, second.token), 74, 0, ClickType.PICKUP) &&
                        player.inventoryMenu.carried.count == 2, "two real ender chest items enter the sole native cursor")
                }
                player.doCloseContainer()
                if (path == 7) {
                    repeat(3) { player.doCloseContainer() }
                    check(player.inventory.getItem(10).count == 5 && player.inventoryMenu.carried.isEmpty && player.enderChestInventory.getItem(1).isEmpty,
                        "native cursor return merges once into the direct ender source; count change cancels only that intent")
                }
                val manual = CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(11, 3))
                val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.clear()
                val reply = CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(4))
                val tokens = reply.results.map { it.token }
                check(reply.results.map { it.sourceInventoryIndex } == if (path == 7) listOf(9) else listOf(9, 10),
                    "native cursor count mutation cannot be resurrected by a saved query")
                check(tokens.all { it > 0 } && capture.snapshots.isEmpty(),
                    "saved catalog retains first Open order, not Ready arrival or bank allocation order")
                check(CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(4)).results.isEmpty() &&
                    !CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(3, listOf(manual.token))) &&
                    !CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(tokens.first())),
                    "stale query, stale ID and single Ready cannot bypass saved phase or touch manual pending authority")
                when (path) {
                    0 -> check(!CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(4, listOf(tokens[0], manual.token))), "unrelated manual token invalidates the whole matching batch phase")
                    1 -> check(!CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(4, listOf(tokens[0], tokens[0]))), "duplicate Ready grants no partial authority")
                    2 -> check(CarriedContainerPackets.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(5)).results.isEmpty(), "fresh saved query cancels older pending batch, not manual pending source")
                    3 -> check(CarriedContainerPackets.openOnServer(player, CarriedContainerPackets.Open(12, 5)).token > 0, "fresh manual Open supersedes the saved batch safely")
                    4 -> player.inventory.setItem(9, player.inventory.getItem(9).copy())
                    5 -> setting.set(false)
                    6 -> { val ender = player.inventory.getItem(10); ender.grow(1); ender.shrink(1) }
                }
                if (path < 4) check(!CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(4, tokens)) &&
                    capture.snapshots.isEmpty() && CarriedContainerAccess.accesses(player).none { it.ready }, "cancelled/forged/old saved phase cannot Ready reused banks or cause a snapshot")
                else check(CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(4, tokens)) &&
                    capture.snapshots.size == 1 && capture.snapshots.single()[46].isEmpty &&
                    capture.snapshots.single()[if (path >= 6) 73 else 100].count == if (path >= 6) 5 else 6,
                    "saved Ready revalidates reference/config/count and syncs only the surviving sibling once")
                check(!CarriedContainerPackets.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(4, tokens)), "each saved Ready phase is consumed exactly once")
                setting.set(true); capture.clear()
                check(CarriedContainerPackets.readyOnServer(player, CarriedContainerPackets.Ready(manual.token)) &&
                    capture.snapshots.size == 1 && capture.snapshots.single()[46].count == 7 && player.inventoryMenu.carried.isEmpty &&
                    player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                    player.inventory.getItem(10).count == if (path == 7) 5 else 3, "current direct ender count is never overwritten from a preference")
                check(player.enderChestInventory.getItem(0).count == 6,
                    "unrelated manual Ready keeps its exact seven apples; all rejected sequences conserve current source and ender totals")
            }
            helper.succeed()
        } finally { setting.set(original) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun earlierRealCloneEventCopiesAreEquivalentOnlyForTheNewLegalPlayerAndCurrentConfiguration(helper: GameTestHelper) {
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val originalRule = rule.get()
        val shulker = CarriedContainerConfig.SHULKER_ACCESS_ENABLED
        val ender = CarriedContainerConfig.ENDER_ACCESS_ENABLED
        val originalShulker = shulker.get(); val originalEnder = ender.get()
        try {
            rule.set(true, helper.level.server)
            for (path in 0..8) {
                shulker.set(true); ender.set(true)
                val old = player(helper)
                old.inventory.setItem(9, box(5).apply {
                    set(DataComponents.CUSTOM_NAME, Component.literal("trusted-source"))
                    set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putInt("trustedInput", 17) }))
                })
                old.inventory.setItem(10, box(7)); old.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
                old.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
                val states = (9..11).map { open(old, it, it.toLong()) }
                val aliveArchive = old.saveWithoutId(CompoundTag())
                val callback = Consumer<PlayerEvent.Clone> { event ->
                    if (event.original === old) {
                        val next = event.entity as ServerPlayer
                        // This is the real public mod lifecycle event, earlier than production LOWEST.
                        for (slot in 9..11) next.inventory.setItem(slot, old.inventory.getItem(slot).copy())
                        when (path) {
                            1 -> next.inventory.getItem(9).set(DataComponents.CUSTOM_NAME, Component.literal("changed-by-mod"))
                            2 -> shulker.set(false)
                            3 -> next.setGameMode(GameType.SPECTATOR)
                            4 -> next.setGameMode(GameType.CREATIVE)
                            5 -> ender.set(false)
                        }
                    }
                }
                NeoForge.EVENT_BUS.addListener(callback)
                val next = try {
                    if (path == 8) helper.level.server.playerList.respawn(old, true, Entity.RemovalReason.CHANGED_DIMENSION)
                    else {
                        old.health = 0f; old.die(old.damageSources().genericKill())
                        helper.level.server.playerList.respawn(old, false, Entity.RemovalReason.KILLED)
                    }
                } finally { NeoForge.EVENT_BUS.unregister(callback) }
                check(next !== old && next.inventory.getItem(9) !== old.inventory.getItem(9) &&
                    next.inventory.getItem(9).get(DataComponents.CUSTOM_DATA)!!.copyTag().getInt("trustedInput") == 17 &&
                    next.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5,
                    "the actual mod-adjusted clone owns equivalent NEW references and literal complete custom data, not old entity authority")
                if (path == 6) {
                    old.load(aliveArchive)
                    check(old.isRemoved && old.health > 0f && CarriedContainerPackets.savedRestoreOnServer(old, CarriedContainerPackets.SavedRestore(4)).results.isEmpty(),
                        "even native administrative load cannot revive the removed old entity as an access owner")
                }
                if (path == 7) next.setGameMode(GameType.CREATIVE)
                val capture = Capture(); next.inventoryMenu.setSynchronizer(capture); capture.clear()
                val reply = CarriedContainerPackets.savedRestoreOnServer(next, CarriedContainerPackets.SavedRestore(1))
                if (path == 3 || path == 4 || path == 7) {
                    check(reply.results.isEmpty() && capture.snapshots.isEmpty(), "spectator/creative saved queries grant no authority")
                    next.setGameMode(GameType.SURVIVAL)
                    val later = CarriedContainerPackets.savedRestoreOnServer(next, CarriedContainerPackets.SavedRestore(2))
                    check(later.results.none { it.token > 0 } && CarriedContainerAccess.accesses(next).isEmpty(),
                        "an ineligible controlled handoff/query cancels live intent, rather than deferring authority until survival returns, path=$path")
                } else {
                    val statuses = when (path) { 1 -> listOf(4, 0, 0); 2 -> listOf(4, 4, 0); 5 -> listOf(0, 0, 4); else -> listOf(0, 0, 0) }
                    check(reply.results.map { it.sourceInventoryIndex } == listOf(9, 10, 11) && reply.results.map { it.status } == statuses,
                        "actual clone equality and current per-kind configuration deny only the affected original sources, path=$path")
                    check(CarriedContainerPackets.batchReadyOnServer(next, CarriedContainerPackets.BatchReady(1, reply.results.filter { it.status == 0 }.map { it.token })) &&
                        capture.snapshots.size == 1 && next.inventoryMenu.carried.isEmpty && states.all {
                            !CarriedContainerPackets.readyOnServer(old, CarriedContainerPackets.Ready(it.token))
                        }, "valid cloned sources alone become Ready with one snapshot; no old tokens or cursor are resumed")
                }
                check(next.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
                    next.inventory.getItem(11).count == 3 && next.enderChestInventory.getItem(0).count == 6,
                    "configuration and clone refusals never replace current source or real ender contents")
            }
            helper.succeed()
        } finally {
            rule.set(originalRule, helper.level.server); shulker.set(originalShulker); ender.set(originalEnder)
        }
    }
}

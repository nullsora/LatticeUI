package com.nullsora.latticeui.gametest


import com.nullsora.latticeui.gametest.GameTestCarriedAccess.box
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets
import com.nullsora.latticeui.server.actions.CarriedRequests
import com.nullsora.latticeui.server.carried.ServerReplyPort
import com.nullsora.latticeui.shared.actions.ActionReply
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain as mainSource
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import com.nullsora.latticeui.shared.carried.RestoreScope
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.shared.carried.RestoreScope.SHARED_OVERLAY
import io.netty.buffer.Unpooled
import net.minecraft.core.NonNullList
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.DisconnectionDetails
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.FurnaceMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.SeededContainerLoot
import net.minecraft.world.level.storage.loot.BuiltInLootTables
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
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun decodedBackpackCancellationKeepsItsTargetAfterMenuSwitchAndNeverSynchronizesSharedHost(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(9, box(5)); player.inventory.setItem(10, box(7))
        open(player, 9, 1); player.doCloseContainer()
        val request = CarriedContainerPackets.CancelRestore(3, RestoreScope.BACKPACK)
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess(), ConnectionType.NEOFORGE)
        try {
            CarriedContainerPackets.CancelRestore.CODEC.encode(buf, request)
            player.containerMenu = ChestMenu.threeRows(7, player.inventory)
            val shared = open(player, 10, 2)
            val menu = player.containerMenu
            menu.carried = ItemStack(Items.CARROT, 2)
            val capture = Capture(); menu.setSynchronizer(capture); capture.clear()
            val decoded = CarriedContainerPackets.CancelRestore.CODEC.decode(buf)
            check(decoded.scope == RestoreScope.BACKPACK && buf.readableBytes() == 0,
                "wire freezes the initiating backpack target instead of falling back to shared or current GUI")
            val ack = GameTestCarriedAccess.cancelRestoreOnServer(player, decoded)
            check(ack.accepted && ack.scope == RestoreScope.BACKPACK && capture.snapshots.isEmpty() &&
                CarriedContainerAccess.accesses(player).single().token == shared.token && GameTestCarriedAccess.item(menu, 63).count == 7 &&
                menu.carried.`is`(Items.CARROT) && menu.carried.count == 2 && player.inventoryMenu.carried.isEmpty,
                "delayed backpack cancellation cannot revoke, synchronize or settle stock on the newer shared host")
            check(!GameTestCarriedAccess.cancelRestoreOnServer(player, decoded).accepted &&
                !GameTestCarriedAccess.cancelRestoreOnServer(player, request.copy(requestId = 2, scope = SHARED_OVERLAY)).accepted &&
                capture.snapshots.isEmpty() && CarriedContainerAccess.accesses(player).single().token == shared.token,
                "global freshness rejects duplicate and other-scope stale requests without touching the new host")
            player.closeContainer()
            check(GameTestCarriedAccess.savedRestoreOnServer(player, 4).results.isEmpty() &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 && player.inventory.getItem(0).count == 2,
                "target scope stays cancelled after normal host removal; vanilla alone returns its two-carrot cursor")
        } finally { buf.release() }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun backpackCancellationClearsUnseenCatalogAndPendingBatchButKeepsSharedSiblingAndNativeStock(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (pending in listOf(false, true)) {
            val player = fixture.create()
            player.inventory.setItem(9, box(5)); player.inventory.setItem(10, box(7))
            open(player, 9, 1); open(player, 10, 2); player.doCloseContainer()
            player.containerMenu = ChestMenu.threeRows(7, player.inventory)
            open(player, 9, 3); player.closeContainer()
            player.load(player.saveWithoutId(CompoundTag()))
            val menu = player.inventoryMenu
            val nativeSlots = menu.slots.toList()
            val items = player.inventory.items.map { it.copy() }
            menu.carried = ItemStack(Items.CARROT, 2)
            val capture = Capture(); menu.setSynchronizer(capture); capture.clear()
            val batch = if (pending) GameTestCarriedAccess.savedRestoreOnServer(player, 7) else null
            check(batch == null || batch.results.size == 2 && batch.results.all { it.token > 0 }, "loaded backpack catalog reserves its two unseen sources")
            val ack = GameTestCarriedAccess.cancelRestoreOnServer(player, CarriedContainerPackets.CancelRestore(8, RestoreScope.BACKPACK))
            check(ack.accepted && GameTestCarriedAccess.savedRestoreOnServer(player, 9).results.isEmpty() &&
                (batch == null || !GameTestCarriedAccess.batchReadyOnServer(player, 7, batch.results.map { it.token })),
                "explicit backpack target removes unseen catalog/tickets and pending batch, never just visible client tokens")
            check(capture.snapshots.size == (if (pending) 1 else 0) && CarriedContainerAccess.externalSlots(menu).isEmpty() &&
                menu.carried.`is`(Items.CARROT) && menu.carried.count == 2 && nativeSlots.indices.all { menu.getSlot(it) === nativeSlots[it] } &&
                items.indices.all { ItemStack.matches(items[it], player.inventory.getItem(it)) }, "target cancellation preserves native slots, every source and the sole cursor")
            player.containerMenu = ChestMenu.threeRows(8, player.inventory)
            val shared = GameTestCarriedAccess.savedRestoreOnServer(player, 10)
            check(shared.results.map { it.source } == listOf(mainSource(9)) && GameTestCarriedAccess.batchReadyOnServer(player, 10, shared.results.map { it.token }) &&
                GameTestCarriedAccess.stockItem(player, 63).count == 5 && menu.carried.count == 2 && player.containerMenu.carried.isEmpty,
                "backpack cancellation never removes the same player's shared sibling intent or alters either native cursor")
        }
    }

    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun open(player: ServerPlayer, source: Int, id: Long) =
        GameTestCarriedAccess.openOnServer(player, source, id).also {
            check(it.token > 0 && GameTestCarriedAccess.readyOnServer(player, it.token), "source actually displayed")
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
    fun scopedCancellationSurvivesCloneAndStaleIdsCannotRevokeNewOpenOrRestore(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val original = rule.get()
        for (target in RestoreScope.entries) try {
            rule.set(true, helper.level.server)
            val old = fixture.create()
            old.inventory.setItem(9, box(5)); old.inventory.setItem(10, box(7))
            open(old, 9, 1); old.doCloseContainer()
            old.containerMenu = ChestMenu.threeRows(7, old.inventory)
            open(old, 9, 2); open(old, 10, 3)
            old.closeContainer()
            check(GameTestCarriedAccess.cancelRestoreOnServer(old, CarriedContainerPackets.CancelRestore(4, target)).accepted,
                "target layout is explicitly cancelled after native host closure, before actual keep-inventory handoff")
            old.health = 0f; old.die(old.damageSources().genericKill())
            val next = fixture.own(helper.level.server.playerList.respawn(old, false, Entity.RemovalReason.KILLED))
            next.containerMenu = FurnaceMenu(8, next.inventory)
            val sharedAfterClone = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
            check(sharedAfterClone.results.map { it.source } == (if (target == SHARED_OVERLAY) emptyList() else listOf(9, 10).map(::mainSource)),
                "actual native Clone retains only the uncancelled shared scope")
            if (sharedAfterClone.results.isNotEmpty()) check(GameTestCarriedAccess.batchReadyOnServer(next, 1, sharedAfterClone.results.map { it.token }), "surviving shared intent receives fresh clone authority")
            next.closeContainer()
            val desktop = GameTestCarriedAccess.savedRestoreOnServer(next, 2)
            check(desktop.results.map { it.source } == (if (target == SHARED_OVERLAY) listOf(mainSource(9)) else emptyList()),
                "actual handoff retains only the uncancelled backpack scope")
            if (desktop.results.isNotEmpty()) check(GameTestCarriedAccess.batchReadyOnServer(next, 2, desktop.results.map { it.token }), "untouched five-apple backpack preference restores")
            next.doCloseContainer()
            val furnace = FurnaceMenu(9, next.inventory); next.containerMenu = furnace
            val fresh = GameTestCarriedAccess.openOnServer(next, 9, 3)
            val capture = Capture(); furnace.setSynchronizer(capture); capture.clear()
            check(!GameTestCarriedAccess.cancelRestoreOnServer(old, CarriedContainerPackets.CancelRestore(Long.MAX_VALUE, SHARED_OVERLAY)).accepted &&
                !GameTestCarriedAccess.cancelRestoreOnServer(next, CarriedContainerPackets.CancelRestore(2, SHARED_OVERLAY)).accepted &&
                !GameTestCarriedAccess.cancelRestoreOnServer(next, CarriedContainerPackets.CancelRestore(3, SHARED_OVERLAY)).accepted &&
                capture.snapshots.isEmpty() && GameTestCarriedAccess.readyOnServer(next, fresh.token),
                "removed old entity and stale/equal IDs cannot consume sequence, synchronize or revoke the new entity's pending explicit Open")
            val firstAck = GameTestCarriedAccess.cancelRestoreOnServer(next, CarriedContainerPackets.CancelRestore(4, SHARED_OVERLAY))
            check(firstAck.accepted && !GameTestCarriedAccess.cancelRestoreOnServer(next, CarriedContainerPackets.CancelRestore(4, SHARED_OVERLAY)).accepted,
                "new cancellation is accepted once; duplicate acknowledgement reports refusal rather than claiming a newer cancellation")
            val newer = GameTestCarriedAccess.openOnServer(next, 9, 5)
            check(!GameTestCarriedAccess.cancelRestoreOnServer(next, CarriedContainerPackets.CancelRestore(4, SHARED_OVERLAY)).accepted &&
                GameTestCarriedAccess.readyOnServer(next, newer.token), "delayed duplicate cancellation never revokes a newer explicit Open")
            next.closeContainer()
            next.containerMenu = ChestMenu.threeRows(10, next.inventory)
            val batch = GameTestCarriedAccess.savedRestoreOnServer(next, 6)
            check(batch.results.map { it.source } == listOf(mainSource(9)) &&
                !GameTestCarriedAccess.cancelRestoreOnServer(next, CarriedContainerPackets.CancelRestore(5, SHARED_OVERLAY)).accepted &&
                GameTestCarriedAccess.batchReadyOnServer(next, 6, batch.results.map { it.token }),
                "global monotonic IDs also protect newer SavedRestore pending grants and their once-only BatchReady")
            val request = CarriedContainerPackets.CancelRestore(7, SHARED_OVERLAY)
            val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), next.registryAccess(), ConnectionType.NEOFORGE)
            try {
                CarriedContainerPackets.CancelRestore.CODEC.encode(buf, request)
                check(buf.readableBytes() == 9, "pure cancellation request has only ID and layout target, no host, epoch, token or stack authority")
                val decoded = CarriedContainerPackets.CancelRestore.CODEC.decode(buf)
                val ack = GameTestCarriedAccess.cancelRestoreOnServer(next, decoded)
                check(decoded == request && ack.accepted && buf.readableBytes() == 0, "decoded request executes the real cancellation handler")
                for (state in listOf(ack, ack.copy(accepted = false), ack.copy(scope = RestoreScope.BACKPACK))) {
                    buf.clear(); CarriedContainerPackets.RestoreCancelled.CODEC.encode(buf, state)
                    check(buf.readableBytes() == 10 && CarriedContainerPackets.RestoreCancelled.CODEC.decode(buf) == state && buf.readableBytes() == 0,
                        "independent ack wire preserves exact request ID, target scope and accepted/refused result")
                }
                for (id in listOf(0L, -1L)) {
                    buf.clear(); buf.writeLong(id); buf.writeEnum(SHARED_OVERLAY)
                    check(rejects { CarriedContainerPackets.CancelRestore.CODEC.decode(buf) }, "request decoder rejects nonpositive IDs")
                    buf.clear()
                    check(rejects { CarriedContainerPackets.CancelRestore.CODEC.encode(buf, request.copy(requestId = id)) }, "request writer rejects nonpositive IDs")
                }
                buf.clear(); buf.writeLong(8); buf.writeVarInt(99)
                check(runCatching { CarriedContainerPackets.CancelRestore.CODEC.decode(buf) }.exceptionOrNull() is IndexOutOfBoundsException,
                    "unknown wire scope is rejected, never guessed from the receiving GUI")
            } finally { buf.release() }
            check(GameTestCarriedAccess.savedRestoreOnServer(next, 8).results.isEmpty() &&
                next.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                next.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 && next.containerMenu.carried.isEmpty,
                "new accepted cancellation leaves both literal sources intact and no public intent for a following query")
        } finally { rule.set(original, helper.level.server) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun scopedCancellationIsSavedByActualLogoutAndCannotReturnOnReconnect(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (target in RestoreScope.entries) {
            val old = fixture.create()
            old.inventory.setItem(9, box(5)); old.inventory.setItem(10, box(7))
            open(old, 9, 1); old.doCloseContainer()
            old.containerMenu = ChestMenu.threeRows(7, old.inventory)
            val shared = listOf(open(old, 10, 2), open(old, 9, 3))
            check(GameTestCarriedAccess.intent(old, shared.map { it.token }, 90, 1, ClickType.PICKUP, 7) &&
                GameTestCarriedAccess.intent(old, shared.map { it.token }, 30, 0, ClickType.PICKUP, 7), "real shared write commits two source apples and three native apples before cancellation")
            old.closeContainer()
            check(GameTestCarriedAccess.cancelRestoreOnServer(old, CarriedContainerPackets.CancelRestore(4, target)).accepted,
                "cancellation is acknowledged without waiting for an old menu or close response")
            helper.level.server.playerList.remove(old)
            val next = fixture.create(old.gameProfile)
            check(next.inventory.getItem(9) !== old.inventory.getItem(9) && next.inventory.getItem(12).count == 3,
                "actual logout/reconnect loads the native inventory archive into a new owner")
            next.containerMenu = FurnaceMenu(8, next.inventory)
            val sharedAfterLogin = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
            check(sharedAfterLogin.results.map { it.source } == (if (target == SHARED_OVERLAY) emptyList() else listOf(10, 9).map(::mainSource)),
                "actual login preserves only the uncancelled shared catalog and original order")
            if (sharedAfterLogin.results.isNotEmpty()) check(GameTestCarriedAccess.batchReadyOnServer(next, 1, sharedAfterLogin.results.map { it.token }), "surviving shared records restore after login")
            next.closeContainer()
            val desktop = GameTestCarriedAccess.savedRestoreOnServer(next, 2)
            check(desktop.results.map { it.source } == (if (target == SHARED_OVERLAY) listOf(mainSource(9)) else emptyList()), "actual login preserves only uncancelled backpack records")
            if (desktop.results.isNotEmpty()) check(GameTestCarriedAccess.batchReadyOnServer(next, 2, desktop.results.map { it.token }) &&
                GameTestCarriedAccess.stockItem(next, 46).count == 2, "remaining backpack record reads latest committed source")
            check(next.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 && next.inventory.getItem(12).count == 3 && next.inventoryMenu.carried.isEmpty,
                "both cancellation scopes conserve the latest lawful five-apple split across real reconnect")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun bothLayoutIntentsSurviveNativeLogoutAndEquivalentCloneButNeverOldOrForeignAuthority(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val original = rule.get()
        try {
            rule.set(true, helper.level.server)
            for (path in 0..4) {
                val old = fixture.create()
                old.inventory.setItem(9, box(5)); old.inventory.setItem(10, box(7))
                old.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
                old.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
                val desktop = listOf(open(old, 9, 1), open(old, 11, 2))
                old.doCloseContainer()
                old.containerMenu = ChestMenu.threeRows(7, old.inventory)
                val shared = listOf(open(old, 10, 3), open(old, 11, 4), open(old, 9, 5))
                check(GameTestCarriedAccess.intent(old, shared.map { it.token }, 117, 1, ClickType.PICKUP, 7) &&
                    GameTestCarriedAccess.intent(old, shared.map { it.token }, 30, 0, ClickType.PICKUP, 7),
                    "shared Ready commits two source apples and three player apples before any lifecycle callback")
                val archive = old.saveWithoutId(CompoundTag())
                val callback = Consumer<PlayerEvent.Clone> { event ->
                    if (event.original === old) for (slot in 9..11)
                        event.entity.inventory.setItem(slot, old.inventory.getItem(slot).copy())
                }
                val next = if (path == 0 || path == 4) {
                    if (path == 4) old.connection.onDisconnect(DisconnectionDetails(Component.literal("shared lifecycle disconnect")))
                    else helper.level.server.playerList.remove(old)
                    fixture.create(old.gameProfile)
                } else {
                    if (path == 1) NeoForge.EVENT_BUS.addListener(callback)
                    try {
                        old.health = 0f; old.die(old.damageSources().genericKill())
                        if (path == 2) {
                            val source = old.inventory.getItem(9)
                            old.inventory.setItem(9, source.copy()); old.inventory.setItem(9, source)
                        }
                        if (path == 3) {
                            val source = old.inventory.getItem(11)
                            source.grow(1); source.shrink(1)
                        }
                        fixture.own(helper.level.server.playerList.respawn(old, false, Entity.RemovalReason.KILLED))
                    } finally { if (path == 1) NeoForge.EVENT_BUS.unregister(callback) }
                }
                val foreign = fixture.create()
                foreign.load(archive)
                foreign.containerMenu = FurnaceMenu(8, foreign.inventory)
                check(GameTestCarriedAccess.savedRestoreOnServer(foreign, 1).results.isEmpty() &&
                    !GameTestCarriedAccess.readyOnServer(foreign, shared.first().token),
                    "another profile cannot restore either namespace from a genuine foreign native archive")
                check(next !== old && (path != 1 || next.inventory.getItem(9) !== old.inventory.getItem(9)) &&
                    !GameTestCarriedAccess.intent(old, shared.map { it.token }, 90, 0, ClickType.PICKUP, 7),
                    "new equivalent references are accepted only after native handoff; old menu/entity stays retired")
                val desktopReply = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
                val desktopSlots = when (path) { 2 -> listOf(11); 3 -> listOf(9); else -> listOf(9, 11) }
                check(desktopReply.results.map { it.source } == desktopSlots.map(::mainSource) && desktopReply.results.all { it.token > 0 } &&
                    GameTestCarriedAccess.batchReadyOnServer(next, 1, desktopReply.results.map { it.token }),
                    "actual logout/clone keeps only valid original-slot desktop intent, path=$path")
                next.doCloseContainer()
                val furnace = FurnaceMenu(8, next.inventory); next.containerMenu = furnace
                val capture = Capture(); furnace.setSynchronizer(capture); capture.clear()
                val reply = GameTestCarriedAccess.savedRestoreOnServer(next, 2)
                val sharedSlots = when (path) { 2 -> listOf(10, 11); 3 -> listOf(10, 9); else -> listOf(10, 11, 9) }
                val oldTokens = (desktop + shared).map { it.token }
                check(reply.containerId == 8 && reply.results.map { it.source } == sharedSlots.map(::mainSource) &&
                    reply.results.all { it.token > 0 && it.token !in oldTokens } && capture.snapshots.isEmpty() &&
                    CarriedContainerAccess.externalSlots(furnace).isEmpty(),
                    "shared catalog survives independent desktop consumption, in original shared order with fresh pending tokens")
                shared.forEach { GameTestCarriedAccess.closeOnServer(next, CarriedContainerPackets.Close(it.token, false, 7, it.epoch)) }
                check(GameTestCarriedAccess.batchReadyOnServer(next, 2, reply.results.map { it.token }) &&
                    capture.snapshots.size == 1 && capture.snapshots.single().size == 39 && capture.cursors.single().isEmpty &&
                    GameTestCarriedAccess.stockItem(next, 39).count == 7 && next.inventory.getItem(12).count == 3 &&
                    next.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
                    next.enderChestInventory.getItem(0).count == 6 && next.inventory.getItem(11).count == 3 &&
                    !GameTestCarriedAccess.batchReadyOnServer(next, 2, reply.results.map { it.token }),
                    "frozen replacement/count guards cancel BOTH scopes; surviving current inventory syncs once without a copied cursor")
            }
        } finally { rule.set(original, helper.level.server) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun bothScopesPersistThirtySixSourcesAndPartialSharedReadySyncsOnceWithoutChangingNativeSlots(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val old = fixture.create()
        for (slot in 0..35) old.inventory.setItem(slot, if (slot == 35) ItemStack(Items.ENDER_CHEST, 3) else box(4))
        old.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val desktopOrder = (35 downTo 0).toList()
        val sharedOrder = (10..35).toList() + (0..9).toList()
        val desktop = desktopOrder.mapIndexed { index, slot -> open(old, slot, index.toLong() + 1) }
        old.doCloseContainer()
        old.containerMenu = ChestMenu.threeRows(7, old.inventory)
        val shared = sharedOrder.mapIndexed { index, slot -> open(old, slot, index.toLong() + 37) }
        val archive = old.saveWithoutId(CompoundTag())
        check(archive.getCompound("NeoForgeData").getCompound(CarriedContainerAccess.RESTORE_DATA_KEY)
            .getList("sources", Tag.TAG_COMPOUND.toInt()).size == 72,
            "native inventory archive can retain full 36-source capacity independently in BOTH scopes")
        helper.level.server.playerList.remove(old)
        val next = fixture.create(old.gameProfile)
        val desktopReply = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
        check(desktopReply.results.map { it.source } == desktopOrder.map(::mainSource) &&
            GameTestCarriedAccess.batchReadyOnServer(next, 1, desktopReply.results.map { it.token }),
            "native login accepts one ender and 35 boxes per scope without treating cross-scope slots as corrupt duplicates")
        next.doCloseContainer()
        val furnace = FurnaceMenu(8, next.inventory); next.containerMenu = furnace
        val native = furnace.slots.toList()
        val capture = Capture(); furnace.setSynchronizer(capture); capture.clear()
        val reply = GameTestCarriedAccess.savedRestoreOnServer(next, 2)
        val tokens = reply.results.map { it.token }
        check(reply.results.map { it.source } == sharedOrder.map(::mainSource) && tokens.all { token -> token > 0 &&
            token !in (desktop + shared).map { it.token } } && capture.snapshots.isEmpty() &&
            CarriedContainerAccess.externalSlots(furnace).isEmpty() &&
            !GameTestCarriedAccess.readyOnServer(next, tokens.first()) &&
            !GameTestCarriedAccess.batchReadyOnServer(next, CarriedContainerPackets.BatchReady(2, tokens, 7, reply.epoch)),
            "all shared sources are pending, single Ready and old host ID cannot bypass batch qualification")
        check(GameTestCarriedAccess.batchReadyOnServer(next, 2, tokens.drop(1)) && capture.snapshots.size == 1 &&
            capture.snapshots.single().size == 39 && capture.cursors.single().isEmpty &&
            furnace.slots.size == 39 && native.indices.all { furnace.slots[it] === native[it] } &&
            CarriedContainerAccess.externalSlots(furnace).size == 35 * 27 &&
            GameTestCarriedAccess.stockItem(next, 39).isEmpty && GameTestCarriedAccess.stockItem(next, 714).count == 6 &&
            GameTestCarriedAccess.stockItem(next, 984).count == 4,
            "partial batch activates only selected banks, sends one native-only full correction and keeps exact original slots/cursor")
        check(GameTestCarriedAccess.intent(next, tokens.drop(1), 984, 1, ClickType.PICKUP, 8) &&
            GameTestCarriedAccess.intent(next, tokens.drop(1), 715, 0, ClickType.PICKUP, 8) &&
            next.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            next.enderChestInventory.getItem(1).count == 2 && furnace.carried.isEmpty,
            "high-bank partial restore conserves the actual four apples through the sole cursor into real ender stock")
        next.closeContainer()
        next.containerMenu = ChestMenu.threeRows(9, next.inventory)
        val remaining = GameTestCarriedAccess.savedRestoreOnServer(next, 3)
        check(remaining.results.map { it.source } == sharedOrder.drop(1).map(::mainSource) &&
            remaining.results.none { it.token in tokens } &&
            !GameTestCarriedAccess.batchReadyOnServer(next, CarriedContainerPackets.BatchReady(2, tokens, 8, reply.epoch)),
            "omitted source is permanently cancelled only for shared intent and stale partial batch cannot revive it on a new host")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun creativeBaselineTracksOnlyGuardedNativeSlots(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val masks = mutableListOf<Long>()
        val transport = ServerReplyPort.current
        ServerReplyPort.current = object : ServerReplyPort {
            override fun send(player: ServerPlayer, reply: ActionReply) {
                if (reply is CarriedAccessModel.CreativeBaseline) masks += reply.slots
                transport.send(player, reply)
            }
        }
        try {
            player.setGameMode(GameType.CREATIVE)
            player.setGameMode(GameType.SURVIVAL)
            check(masks.isEmpty(), "native creative inventory has no baseline without carried intent")
            player.inventory.setItem(0, box(3))
            player.inventory.setItem(9, box(3))
            player.inventory.setItem(10, box(3))
            open(player, 0, 1)
            open(player, 9, 2)
            player.doCloseContainer()
            player.setGameMode(GameType.CREATIVE)
            val hotbar = 1L shl 36
            check(masks == listOf(hotbar or (1L shl 9)), "protect the native hotbar and main slots, not an identical sibling")
            player.inventory.setItem(9, player.inventory.getItem(9).copy())
            CarriedContainerAccess.check(player)
            check(masks.size == 2 && masks.last() == hotbar, "real equivalent replacement retires its own protection")
            player.setGameMode(GameType.SURVIVAL)
            check(masks.size == 3 && masks.last() == 0L, "leaving creative clears the listener filter")
        } finally { ServerReplyPort.current = transport }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun closedInventoryIntentsStayGuardedInCreativeThroughSaveAndLogout(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        for (slot in 9..11) player.inventory.setItem(slot, box(slot))
        player.inventory.setItem(12, ItemStack(Items.ENDER_CHEST, 3))
        val grants = (9..12).map { open(player, it, it.toLong()) }
        player.doCloseContainer()
        player.setGameMode(GameType.CREATIVE)
        NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(player))
        val moved = player.inventory.getItem(9)
        player.inventory.setItem(13, moved)
        player.inventory.setItem(13, ItemStack.EMPTY)
        player.inventory.setItem(10, player.inventory.getItem(10).copy())
        player.inventory.getItem(12).apply { shrink(1); grow(1) }
        player.load(player.saveWithoutId(CompoundTag()))
        check(player.gameMode.isCreative && GameTestCarriedAccess.savedRestoreOnServer(player, 13).results.isEmpty() &&
            !CarriedContainerAccess.ownsInteractions(player.inventoryMenu), "creative load retains no inventory authority")
        helper.level.server.playerList.remove(player)
        val next = fixture.create(player.gameProfile)
        val batch = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
        check(batch.results.map { it.source } == listOf(mainSource(11)) && batch.results.single().token > grants.last().token &&
            GameTestCarriedAccess.batchReadyOnServer(next, 1, batch.results.map { it.token }) &&
            GameTestCarriedAccess.stockItem(next, 46).count == 11 && next.inventory.getItem(12).count == 3,
            "only untouched source survives creative save and handoff, never moved, equivalent-replaced or count-round-tripped sources")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sameTickModeRoundTripInterruptsSharedRestoreWithoutConsumingItsIntent(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(9, box(5))
        open(player, 9, 1)
        player.doCloseContainer()
        val menu = ChestMenu.threeRows(7, player.inventory)
        player.containerMenu = menu
        val shared = open(player, 9, 2)
        player.setGameMode(GameType.SPECTATOR)
        player.setGameMode(GameType.SURVIVAL)
        val first = GameTestCarriedAccess.savedRestoreOnServer(player, 3)
        check(first.epoch > shared.epoch && first.results.single().token > shared.token &&
            CarriedContainerAccess.externalSlots(menu).isEmpty(), "same native host gets a new pending grant only")
        player.setGameMode(GameType.CREATIVE)
        player.setGameMode(GameType.SURVIVAL)
        val second = GameTestCarriedAccess.savedRestoreOnServer(player, 4)
        check(second.epoch > first.epoch && second.results.single().token > first.results.single().token &&
            !GameTestCarriedAccess.batchReadyOnServer(player, 3, first.results.map { it.token }, epoch = first.epoch) &&
            GameTestCarriedAccess.batchReadyOnServer(player, 4, second.results.map { it.token }) &&
            GameTestCarriedAccess.stockItem(player, 63).count == 5, "interrupted restore issues fresh authority, not the old batch")
        player.closeContainer()
        val backpack = GameTestCarriedAccess.savedRestoreOnServer(player, 5)
        check(backpack.results.map { it.source } == listOf(mainSource(9)) &&
            GameTestCarriedAccess.batchReadyOnServer(player, 5, backpack.results.map { it.token }),
            "shared mode interruptions do not consume the independent backpack intent")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeLogoutWhileDisplayedSavesLatestSourcesAndFreshLoginBatchSyncsOnce(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val old = fixture.create()
        old.inventory.setItem(9, box(5))
        old.inventory.setItem(10, box(7))
        old.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
        old.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        val states = listOf(open(old, 10, 1), open(old, 9, 2), open(old, 11, 3))
        check(GameTestCarriedAccess.intent(old, states.map { it.token }, 73, 1, ClickType.PICKUP) &&
            GameTestCarriedAccess.intent(old, states.map { it.token }, 12, 0, ClickType.PICKUP), "commit three apples into native inventory before logout")
        helper.level.server.playerList.remove(old) // No client Close at all.
        val next = fixture.create(old.gameProfile)
        check(next !== old && next.inventory.getItem(9) !== old.inventory.getItem(9) &&
            next.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            next.inventory.getItem(12).`is`(Items.APPLE) && next.inventory.getItem(12).count == 3 &&
            next.inventoryMenu.carried.isEmpty && next.enderChestInventory.getItem(0).count == 6,
            "native archive reload has literal latest two/seven source apples, three native apples, six diamonds and no copied cursor")
        val capture = Capture()
        next.inventoryMenu.setSynchronizer(capture)
        val reply = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
        check(reply.results.map { it.source } == listOf(10, 9, 11).map(::mainSource) && reply.results.all { it.status == 0 && it.token > 0 } &&
            reply.results.none { result -> result.token in states.map { it.token } }, "new login queries only previously displayed sources in original open order with fresh pending tokens")
        next.inventoryMenu.broadcastFullState()
        check(capture.snapshots.last().size == 46 && CarriedContainerAccess.accesses(next).none { it.ready } &&
            !GameTestCarriedAccess.intent(old, states.map { it.token }, 46, 0, ClickType.PICKUP) &&
            !GameTestCarriedAccess.readyOnServer(next, reply.results.first().token), "pending snapshot is native-only; old entity and single Ready have no batch authority")
        capture.clear()
        check(GameTestCarriedAccess.batchReadyOnServer(next, 1, reply.results.map { it.token }) &&
            capture.snapshots.size == 1 && capture.snapshots.single().size == 46 &&
            GameTestCarriedAccess.stockItem(next, 46).count == 7 && GameTestCarriedAccess.stockItem(next, 73).count == 2 &&
            GameTestCarriedAccess.stockItem(next, 100).`is`(Items.DIAMOND) && GameTestCarriedAccess.stockItem(next, 100).count == 6 &&
            capture.cursors.single().isEmpty && !GameTestCarriedAccess.batchReadyOnServer(next, 1, reply.results.map { it.token }),
            "one native-only batch correction accompanies current independent bank stock and cannot replay")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun controlledArchiveLoadRejectsEveryFullDataMismatchAtOriginalSlotWithoutWritingSnapshots(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..6) {
            val old = fixture.create()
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
            val next = fixture.create(old.gameProfile)
            next.load(archive)
            val reply = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
            check(reply.results.map { it.source } == listOf(9, 10).map(::mainSource) && reply.results.map { it.status } == listOf(4, 0) &&
                reply.results.first().token == 0L && reply.results.first().bankId == -1, "full native saved data mismatch returns original source key denial without affecting seven-apple sibling, path=$path")
            check(GameTestCarriedAccess.batchReadyOnServer(next, 1, listOf(reply.results[1].token)) &&
                GameTestCarriedAccess.item(next.inventoryMenu, 46).count == 7 && next.inventoryMenu.carried.isEmpty, "only the valid sibling gets fresh authority")
            val source = next.inventory.getItem(if (path == 5) 12 else 9)
            check(source.count == if (path == 3) 2 else 1, "refusal never replaces source quantity")
            check(source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == if (path == 4) 8 else 5,
                "comparison snapshot never overwrites current source contents, path=$path")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun actualPlayerListRespawnUsesHandedOffInventoryAndNativeCursorIsNeverCopied(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val original = rule.get()
        try {
            for (path in 0..2) {
                rule.set(path == 0, helper.level.server)
                val old = fixture.create()
                old.moveTo(helper.absolutePos(BlockPos(2 + path * 8, 1, 2)).center, 0f, 0f)
                val source = box(5)
                old.inventory.setItem(9, source); old.inventory.setItem(10, box(7))
                old.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3))
                old.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
                val states = (9..11).map { open(old, it, it.toLong()) }
                check(GameTestCarriedAccess.intent(old, states.map { it.token }, 46, 1, ClickType.PICKUP) && old.inventoryMenu.carried.count == 3,
                    "native pickup leaves source two and the sole native cursor three")
                old.health = 0f; old.die(old.damageSources().genericKill())
                val deathPosition = old.blockPosition()
                val next = if (path == 2) {
                    helper.level.server.playerList.remove(old)
                    fixture.create(old.gameProfile)
                } else fixture.own(helper.level.server.playerList.respawn(old, false, Entity.RemovalReason.KILLED))
                check(next !== old && CarriedContainerAccess.accesses(old).isEmpty() &&
                    states.all { !GameTestCarriedAccess.readyOnServer(old, it.token) } &&
                    !GameTestCarriedAccess.intent(old, states.map { it.token }, 46, 0, ClickType.PICKUP), "only the actual new entity can ever restore; death retires old authority")
                repeat(3) { old.doCloseContainer(); next.doCloseContainer() }
                val drops = helper.level.getEntitiesOfClass(ItemEntity::class.java, AABB(deathPosition).inflate(3.0))
                check(drops.filter { it.item.`is`(Items.APPLE) }.sumOf { it.item.count } == 3 && next.inventoryMenu.carried.isEmpty &&
                    old.inventoryMenu.carried.isEmpty, "native death/clone/removal drops the sole three-apple cursor once and never clones it, path=$path drops=${drops.map { it.item }}")
                val capture = Capture(); next.inventoryMenu.setSynchronizer(capture); capture.clear()
                val reply = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
                if (path == 0) {
                    check(next.inventory.getItem(9) === source && reply.results.map { it.source } == listOf(9, 10, 11).map(::mainSource) &&
                        reply.results.all { it.token > 0 }, "native keepInventory actually hands off original references and only recorded sources")
                    check(GameTestCarriedAccess.batchReadyOnServer(next, 1, reply.results.map { it.token }) &&
                        capture.snapshots.size == 1 && capture.snapshots.single().size == 46 &&
                        GameTestCarriedAccess.stockItem(next, 46).count == 2 && GameTestCarriedAccess.stockItem(next, 73).count == 7 &&
                        GameTestCarriedAccess.stockItem(next, 100).count == 6 && next.inventory.getItem(11).count == 3,
                        "actual respawn restores current two/seven source apples and six ender diamonds once")
                } else {
                    check(next.inventory.getItem(9).isEmpty && reply.results.isEmpty(), "non-keep actual inventory or dying before quit reload has no restore intent")
                    next.health = 20f
                    next.inventory.setItem(9, source)
                    check(GameTestCarriedAccess.savedRestoreOnServer(next, 2).results.isEmpty() &&
                        source.get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 && capture.snapshots.isEmpty(),
                        "picking the intact dropped source back up cannot revive lost intent or issue a snapshot")
                }
            }
        } finally { rule.set(original, helper.level.server) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun liveCopyHandRoundTripQuantityComponentTickAndDirectInventoryLoadCannotSurviveArchiveReload(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..4) {
            val player = fixture.create()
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
                !GameTestCarriedAccess.readyOnServer(player, opened.first().token),
                "online replacement/roundtrip/count/direct load/component change revokes the source before native save, path=$path")
            val archive = player.saveWithoutId(CompoundTag())
            player.load(archive)
            val reply = GameTestCarriedAccess.savedRestoreOnServer(player, 3)
            check(reply.results.map { it.source } == if (path == 3) emptyList() else listOf(mainSource(9)),
                "native equivalence cannot revive intent already cancelled by online guards, path=$path")
            if (path != 3) check(GameTestCarriedAccess.batchReadyOnServer(player, 3, reply.results.map { it.token }) &&
                GameTestCarriedAccess.item(player.inventoryMenu, 46).count == 7, "untouched sibling restores independently")
            check(player.inventory.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == if (path == 4) 8 else 5,
                "cancelled source remains the server's actual five/eight apples")
            check(player.inventory.getItem(9)
                .get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 && player.inventoryMenu.carried.isEmpty,
                "movement and reloading conserve literal five/seven contents and never materialize a cursor")
        }
    }

    private fun rejects(action: () -> Unit): Boolean = try { action(); false } catch (_: IllegalArgumentException) { true }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun savedCatalogWireIsBoundedAndKeepsStableOriginalSourceKeysForDeniedEntries(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(9, box(5)); player.inventory.setItem(10, box(7))
        open(player, 9, 1); open(player, 10, 2); player.doCloseContainer()
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess(), ConnectionType.NEOFORGE)
        try {
            CarriedContainerPackets.SavedRestore.CODEC.encode(buf, CarriedContainerPackets.SavedRestore(3, host = GameTestCarriedAccess.host(player)))
            val query = CarriedContainerPackets.SavedRestore.CODEC.decode(buf)
            check(query.requestId == 3L && query.host > 0 && buf.readableBytes() == 0, "query carries its monotonic request ID and real host qualification")
            val state = GameTestCarriedAccess.savedRestoreOnServer(player, query)
            buf.clear(); CarriedContainerPackets.SavedState.CODEC.encode(buf, state)
            val reply = CarriedContainerPackets.SavedState.CODEC.decode(buf)
            check(reply == state && reply.results.map { it.source } == listOf(9, 10).map(::mainSource) && buf.readableBytes() == 0,
                "wire preserves original ordered source addresses and fresh grants")
            val mixed = reply.copy(results = listOf(reply.results[0].copy(token = 0, status = 4, bankId = -1), reply.results[1]))
            buf.clear(); CarriedContainerPackets.SavedState.CODEC.encode(buf, mixed)
            check(CarriedContainerPackets.SavedState.CODEC.decode(buf) == mixed && buf.readableBytes() == 0,
                "denial retains the complete source address for client presentation matching, never auth")
            for (count in listOf(-1, MAX_CARRIED_BANKS + 1, Int.MAX_VALUE)) {
                buf.clear(); buf.writeLong(4); buf.writeVarInt(count)
                check(rejects { CarriedContainerPackets.SavedState.CODEC.decode(buf) }, "read count is bounded BEFORE allocating entries")
                buf.clear(); buf.writeLong(4); buf.writeVarInt(count)
                check(rejects { CarriedContainerPackets.BatchReady.CODEC.decode(buf) }, "Ready bounds its list BEFORE allocating tokens")
            }
            val outsideMain = SourceAddress(reply.results.first().source.domain, 36)
            for (results in listOf(List(MAX_CARRIED_BANKS + 1) { reply.results.first() }, listOf(reply.results[0], reply.results[0]),
                listOf(reply.results[0].copy(token = 0)), listOf(reply.results[0].copy(source = outsideMain)),
                listOf(reply.results[0].copy(status = 4)), listOf(reply.results[0], reply.results[1].copy(bankId = reply.results[0].bankId)))) {
                buf.clear()
                check(rejects { CarriedContainerPackets.SavedState.CODEC.encode(buf, reply.copy(results = results)) }, "wire rejects oversized, duplicate or malformed grants")
            }
            val capture = Capture(); player.inventoryMenu.setSynchronizer(capture)
            capture.clear()
            for (tokens in listOf(listOf(0L), listOf(-1L), listOf(1L, 1L),
                (1L..MAX_CARRIED_BANKS + 1L).toList())) {
                buf.clear()
                check(rejects { CarriedContainerPackets.BatchReady.CODEC.encode(buf, CarriedContainerPackets.BatchReady(4, tokens)) }, "Ready encoder rejects nonpositive/duplicate/oversized tokens")
                buf.clear(); buf.writeLong(4); buf.writeVarInt(tokens.size); tokens.forEach(buf::writeLong)
                check(rejects { CarriedContainerPackets.BatchReady.CODEC.decode(buf) }, "Ready decoder rejects the same malformed shapes")
            }
            for (tokens in listOf(emptyList(), (1L..MAX_CARRIED_BANKS.toLong()).toList())) {
                buf.clear()
                val ready = CarriedContainerPackets.BatchReady(4, tokens)
                CarriedContainerPackets.BatchReady.CODEC.encode(buf, ready)
                check(CarriedContainerPackets.BatchReady.CODEC.decode(buf) == ready && buf.readableBytes() == 0, "Ready permits explicit cancellation and its full wire capacity")
            }
            buf.clear(); buf.writeLong(0); buf.writeVarInt(0)
            check(rejects { CarriedContainerPackets.BatchReady.CODEC.decode(buf) }, "Ready rejects nonpositive request identity")
            buf.clear()
            CarriedContainerPackets.BatchReady.CODEC.encode(buf, CarriedContainerPackets.BatchReady(3, reply.results.map { it.token }, 0, reply.epoch))
            val ready = CarriedContainerPackets.BatchReady.CODEC.decode(buf)
            check(GameTestCarriedAccess.batchReadyOnServer(player, ready) &&
                capture.snapshots.size == 1 && capture.snapshots.single().size == 46 &&
                GameTestCarriedAccess.stockItem(player, 46).count == 5 && GameTestCarriedAccess.stockItem(player, 73).count == 7,
                "decoded saved catalog uses the existing once-only BatchReady phase and one real snapshot")
        } finally { buf.release() }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun keepInventoryDeathQuitAndNativeDeadLoginPreserveOnlyIntentUntilActualRespawn(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val original = rule.get()
        try {
            rule.set(true, helper.level.server)
            val old = fixture.create()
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
            val dead = fixture.create(old.gameProfile)
            check(dead.health == 0f && !dead.isAlive && dead.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5,
                "actual native login reloads the dead keep-inventory archive, not a fabricated alive player")
            check(GameTestCarriedAccess.savedRestoreOnServer(dead, 1).results.isEmpty() &&
                previous.all { !GameTestCarriedAccess.readyOnServer(dead, it.token) } &&
                !GameTestCarriedAccess.intent(dead, previous.map { it.token }, 46, 0, ClickType.PICKUP), "dead catalog query and old tokens cannot grant any authority")
            NeoForge.EVENT_BUS.post(PlayerTickEvent.Post(dead))
            dead.saveWithoutId(CompoundTag())
            helper.level.server.playerList.remove(dead)
            val stillDead = fixture.create(old.gameProfile)
            val next = fixture.own(helper.level.server.playerList.respawn(stillDead, false, Entity.RemovalReason.KILLED))
            val capture = Capture(); next.inventoryMenu.setSynchronizer(capture); capture.clear()
            val reply = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
            check(reply.results.map { it.source } == listOf(9, 10, 11).map(::mainSource) && reply.results.all { it.token > 0 } &&
                reply.results.none { it.token in previous.map { oldState -> oldState.token } }, "dead tick/save/logout/reload must retain equivalent inventory intent for the actual new respawn entity")
            check(GameTestCarriedAccess.batchReadyOnServer(next, 1, reply.results.map { it.token }) &&
                capture.snapshots.size == 1 && capture.snapshots.single().size == 46 &&
                GameTestCarriedAccess.stockItem(next, 46).count == 5 && GameTestCarriedAccess.stockItem(next, 73).count == 7 &&
                GameTestCarriedAccess.stockItem(next, 100).count == 6 && next.inventoryMenu.carried.isEmpty,
                "actual respawn finally reveals five/seven source apples and six real diamonds in one snapshot")
        } finally { rule.set(original, helper.level.server) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeArchiveMissingForeignDuplicateCorruptAndOversizedRecordsFailClosedIndependently(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        for (path in 0..16) {
            val player = fixture.create()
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
            val expectedPositions = if (path == 10) listOf(10, 11) else listOf(9, 10, 11)
            check(data.getInt("version") == 4 && entries.size == expectedPositions.size &&
                expectedPositions.withIndex().all { (i, position) ->
                    val entry = entries.getCompound(i)
                    val source = entry.getCompound("source")
                    !entry.contains("slot") && source.getString("domain") == "latticeui:player_main" &&
                         source.contains("position", Tag.TAG_INT.toInt()) && source.getInt("position") == position &&
                         source.contains("qualifier", Tag.TAG_STRING.toInt()) && source.getString("qualifier").isEmpty()
                 }, "native writer records ordered v4 source addresses and drops only oversized comparison data")
            when (path) {
                0 -> archive.remove("NeoForgeData")
                1 -> archive.getCompound("NeoForgeData").remove(CarriedContainerAccess.RESTORE_DATA_KEY)
                2 -> data.putUUID("owner", UUID.randomUUID())
                3 -> entries.add(entries.getCompound(0).copy())
                4 -> entries.add(entries.getCompound(2).copy().apply { getCompound("source").putInt("position", 12) })
                5 -> data.put("sources", ListTag().apply {
                    repeat(MAX_CARRIED_BANKS * 2 + 1) { add(entries.getCompound(0).copy()) }
                })
                6 -> entries.getCompound(0).put("expected", StringTag.valueOf("corrupt"))
                7 -> entries.getCompound(0).getCompound("expected").putByteArray("large", ByteArray(1024 * 1024))
                8 -> data.putByteArray("oversized-root", ByteArray(8 * 1024 * 1024))
                9 -> entries.add(entries.getCompound(0).copy().apply { put("expected", StringTag.valueOf("duplicate-corrupt")) })
                11 -> entries.getCompound(0).getCompound("source").putString("domain", "latticeui_test:player_main")
                12 -> entries.getCompound(0).putString("scope", "UNKNOWN")
                13 -> {
                    data.putInt("version", 2)
                    expectedPositions.forEachIndexed { i, position ->
                        entries.getCompound(i).apply { remove("source"); putInt("slot", position) }
                    }
                }
                14 -> entries.getCompound(0).getCompound("source").putShort("position", 9)
                15 -> entries.add(entries.getCompound(0).copy().apply {
                    getCompound("source").putString("domain", "latticeui_test:player_main")
                })
                16 -> entries.getCompound(0).getCompound("source").putString("qualifier", "not_native")
            }
            player.load(archive) // SAME entity: absent data must not reuse its previous persistent key.
            val reply = GameTestCarriedAccess.savedRestoreOnServer(player, 12)
            val slots = when (path) {
                0, 1, 2, 5, 8, 13 -> emptyList()
                4 -> listOf(9, 10)
                15 -> listOf(9, 10, 11)
                else -> listOf(10, 11)
            }
            check(reply.results.map { it.source } == slots.map(::mainSource) && reply.results.all { it.token > 0 },
                "native record corruption rejects only siblings it compromises, path=$path addresses=${reply.results.map { it.source }}")
            check(states.all { !GameTestCarriedAccess.readyOnServer(player, it.token) }, "controlled read revoked every old access token")
            if (slots.isNotEmpty()) check(GameTestCarriedAccess.batchReadyOnServer(player, 12, reply.results.map { it.token }), "remaining valid source subset may Ready once")
            check(player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
                player.inventory.getItem(11).count == 3 && player.inventory.getItem(12).count == 3 && player.enderChestInventory.getItem(0).count == 6 &&
                player.inventoryMenu.carried.isEmpty, "no malformed preference ever writes its comparison data into literal current inventories")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun loadedCatalogMergesNewEligibleIntentButNeverPendingExplicitEndOrSupersededHistory(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        player.inventory.setItem(9, box(5)); player.inventory.setItem(10, box(7))
        player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST, 3)); player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
        (9..11).forEach { open(player, it, it.toLong()) }
        val input = player.saveWithoutId(CompoundTag())
        input.getList("Inventory", Tag.TAG_COMPOUND.toInt()).getCompound(0).getCompound("components")
            .put("minecraft:custom_data", CompoundTag().apply { putInt("changed", 17) })
        player.load(input.copy())
        player.inventory.setItem(12, box(9))
        val manual = open(player, 12, 12)
        check(GameTestCarriedAccess.savedRestoreOnServer(player, 13).results.none { it.source == mainSource(12) },
            "an active Ready record is saved preference but never another pending bank while already visible")
        player.doCloseContainer() // Retains only the actual displayed manual source; query consumed old eligible sources.
        // Reload the original catalog; the new manual preference is then established beside it.
        player.load(input.copy())
        player.inventory.setItem(12, box(9))
        val latest = open(player, 12, 14)
        check(GameTestCarriedAccess.intent(player, listOf(latest.token), 46, 1, ClickType.PICKUP) &&
            GameTestCarriedAccess.intent(player, listOf(latest.token), 15, 0, ClickType.PICKUP), "manual source commits four apples and five into native inventory")
        GameTestCarriedAccess.closeOnServer(player, latest.token, true)
        player.inventory.setItem(13, box(11)); player.inventory.setItem(14, box(13))
        val pending = GameTestCarriedAccess.openOnServer(player, 13, 15)
        val ended = open(player, 14, 16)
        GameTestCarriedAccess.closeOnServer(player, ended.token)
        val superseded = GameTestCarriedAccess.openOnServer(player, 10, 17)
        GameTestCarriedAccess.closeOnServer(player, superseded.token)
        val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.clear()
        val reply = GameTestCarriedAccess.savedRestoreOnServer(player, 18)
        check(reply.results.map { it.source } == listOf(9, 11, 12).map(::mainSource) && reply.results.map { it.status } == listOf(4, 0, 0),
            "loaded denied keys stay ordered, authoritative newer eligible intent appends once, pending/explicit end/supersession never appear")
        GameTestCarriedAccess.closeOnServer(player, latest.token)
        GameTestCarriedAccess.closeOnServer(player, manual.token)
        check(GameTestCarriedAccess.batchReadyOnServer(player, 18, reply.results.filter { it.status == 0 }.map { it.token }) &&
            capture.snapshots.size == 1 && capture.snapshots.single().size == 46 && GameTestCarriedAccess.stockItem(player, 46).isEmpty &&
            GameTestCarriedAccess.stockItem(player, 73).count == 6 && GameTestCarriedAccess.stockItem(player, 100).count == 4 &&
            CarriedContainerAccess.accesses(player).any { it.token == pending.token && !it.ready },
            "old Close tokens cannot cancel new records; independent manual pending stays redacted while eligible batch syncs once")
        val archive = player.saveWithoutId(CompoundTag())
        player.load(archive)
        val restored = GameTestCarriedAccess.savedRestoreOnServer(player, 19)
        check(restored.results.map { it.source } == listOf(11, 12).map(::mainSource) && restored.results.all { it.token > 0 } &&
            player.inventory.getItem(12).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 && player.inventory.getItem(15).count == 5 &&
            player.inventory.getItem(13).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 11 && player.inventory.getItem(14)
                .get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 13 && player.inventoryMenu.carried.isEmpty,
            "same native archive contains latest four/five apple split and only two Ready intents, never pending authority or explicit-ended history")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun retiredNativeSourceRoundTripsAndCountsCancelFrozenIntentBeforeActualClone(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val original = rule.get()
        try {
            rule.set(true, helper.level.server)
            for (path in 0..5) {
                val old = fixture.create()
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
                val next = fixture.own(helper.level.server.playerList.respawn(old, false, Entity.RemovalReason.KILLED))
                val reply = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
                val expected = when (path) { 4 -> emptyList(); 5 -> listOf(0, 9); else -> listOf(9, 10) }
                check(reply.results.map { it.source } == expected.map(::mainSource) && reply.results.all { it.token > 0 },
                    "native retired-owner movement/copy/count round trips cannot be forgiven by equivalent clone data, path=$path actual=${reply.results.map { it.source }}")
                if (expected.isNotEmpty()) check(GameTestCarriedAccess.batchReadyOnServer(next, 1, reply.results.map { it.token }), "unmoved frozen siblings rebind only to the actual clone")
                check(states.all { !GameTestCarriedAccess.readyOnServer(old, it.token) } &&
                    next.inventory.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5 && next.inventory.getItem(9)
                        .get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 && next.inventory.getItem(10).count == 3 &&
                    next.enderChestInventory.getItem(0).count == 6 && next.inventoryMenu.carried.isEmpty,
                    "retired cleanup and native handoff leave literal five/seven apples, three sources and six diamonds without cursor duplication")
            }
        } finally { rule.set(original, helper.level.server) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun thirtySixNativeSavedSourcesKeepEachPlayersOrderAndSynchronizeExactlyOnceAfterLogin(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val oldA = fixture.create(); val oldB = fixture.create()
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
        val a = fixture.create(oldA.gameProfile); val b = fixture.create(oldB.gameProfile)
        val foreign = fixture.create()
        foreign.load(foreignInput)
        check(GameTestCarriedAccess.savedRestoreOnServer(foreign, 1).results.isEmpty() &&
            CarriedContainerAccess.accesses(foreign).isEmpty(), "another profile cannot resume preferences from the same native inventory archive")
        val aCapture = Capture(); val bCapture = Capture()
        a.inventoryMenu.setSynchronizer(aCapture); b.inventoryMenu.setSynchronizer(bCapture)
        aCapture.clear(); bCapture.clear()
        val ar = GameTestCarriedAccess.savedRestoreOnServer(a, 1)
        val br = GameTestCarriedAccess.savedRestoreOnServer(b, 1)
        val at = ar.results.map { it.token }; val bt = br.results.map { it.token }
        check(ar.results.map { it.source } == aOrder.map(::mainSource) && br.results.map { it.source } == bOrder.map(::mainSource) &&
            (ar.results + br.results).all { it.status == 0 } && (at + bt).toSet().size == 72 &&
            (at + bt).none { it in oldATokens || it in oldBTokens } && aCapture.snapshots.isEmpty() && bCapture.snapshots.isEmpty(),
            "native 36-source capacity has independent original open order and fresh pending authority, with no early full snapshots")
        check(GameTestCarriedAccess.savedRestoreOnServer(a, 1).results.isEmpty() &&
            GameTestCarriedAccess.openOnServer(b, 10, 1).token == 0L &&
            !GameTestCarriedAccess.readyOnServer(a, bt.first()) &&
            !GameTestCarriedAccess.batchReadyOnServer(a, 99, bt),
            "stale query/Open and foreign or unrelated Ready cannot touch the current saved phase")
        oldATokens.forEach { GameTestCarriedAccess.closeOnServer(a, it) }
        check(GameTestCarriedAccess.batchReadyOnServer(a, 1, at) &&
            GameTestCarriedAccess.batchReadyOnServer(b, 1, bt) &&
            aCapture.snapshots.size == 1 && bCapture.snapshots.size == 1, "each normal native 36-source restore emits exactly ONE actual full snapshot")
        check(aCapture.snapshots.single().size == 46 && bCapture.snapshots.single().size == 46 &&
            (0..35).all { GameTestCarriedAccess.stockItem(a, 46 + it * 27).count == 4 } &&
            (0..35).all { position -> GameTestCarriedAccess.stockItem(b, 46 + position * 27).let {
                if (position == 25) it.`is`(Items.DIAMOND) && it.count == 6 else it.`is`(Items.APPLE) && it.count == 7
            } } && aCapture.cursors.single().isEmpty && bCapture.cursors.single().isEmpty,
            "literal four/seven-apple banks and the actual six-diamond ender follow each player's saved ordering")
        check(!GameTestCarriedAccess.batchReadyOnServer(a, 1, at) &&
            !GameTestCarriedAccess.intent(a, bt, 991, 0, ClickType.PICKUP) &&
            GameTestCarriedAccess.intent(a, at, 991, 1, ClickType.PICKUP) && a.inventoryMenu.carried.count == 2 &&
            a.inventory.getItem(0).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
            (1..35).all { a.inventory.getItem(it).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4 } &&
            b.inventory.getItem(35).count == 3 && b.enderChestInventory.getItem(0).count == 6 && b.inventoryMenu.carried.isEmpty &&
            aCapture.snapshots.size == 3 && bCapture.snapshots.size == 1 && aCapture.snapshots.all { it.size == 46 },
            "once-only and player-bound tokens conserve the final-bank split; Ready, rejection and valid Intent each commit one native correction")
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun savedBatchKeepsFirstOpenOrderAndRejectsMalformedSupersedingAndChangedSourceAuthority(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val setting = CarriedContainerConfig.SHULKER_ACCESS_ENABLED
        val original = setting.get()
        try {
            setting.set(true)
            for (path in 0..9) {
                val player = fixture.create()
                player.inventory.setItem(9, box(5)); player.inventory.setItem(10, ItemStack(Items.ENDER_CHEST, 3))
                player.inventory.setItem(11, box(7)); player.inventory.setItem(12, box(9))
                player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 6))
                val first = GameTestCarriedAccess.openOnServer(player, 9, 1)
                val second = GameTestCarriedAccess.openOnServer(player, 10, 2)
                check(player.saveWithoutId(CompoundTag()).getCompound("NeoForgeData").getCompound(CarriedContainerAccess.RESTORE_DATA_KEY)
                    .getList("sources", Tag.TAG_COMPOUND.toInt()).isEmpty(), "pending manual requests cannot be native saved intent")
                check(GameTestCarriedAccess.readyOnServer(player, second.token) &&
                    GameTestCarriedAccess.readyOnServer(player, first.token), "two sources Ready in a reordered arrival sequence")
                if (path == 7) {
                    player.enderChestInventory.setItem(1, ItemStack(Items.ENDER_CHEST, 2))
                    check(GameTestCarriedAccess.intent(player, listOf(first.token, second.token), 74, 0, ClickType.PICKUP) &&
                        player.inventoryMenu.carried.count == 2, "two real ender chest items enter the sole native cursor")
                }
                player.doCloseContainer()
                if (path == 7) {
                    repeat(3) { player.doCloseContainer() }
                    check(player.inventory.getItem(10).count == 5 && player.inventoryMenu.carried.isEmpty && player.enderChestInventory.getItem(1).isEmpty,
                        "native cursor return merges once into the direct ender source; count change cancels only that intent")
                }
                val manual = GameTestCarriedAccess.openOnServer(player, 11, 3)
                val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.clear()
                val reply = GameTestCarriedAccess.savedRestoreOnServer(player, 4)
                val tokens = reply.results.map { it.token }
                check(reply.results.map { it.source } == (if (path == 7) listOf(9) else listOf(9, 10)).map(::mainSource),
                    "native cursor count mutation cannot be resurrected by a saved query")
                check(tokens.all { it > 0 } && capture.snapshots.isEmpty(),
                    "saved catalog retains first Open order, not Ready arrival or bank allocation order")
                check(GameTestCarriedAccess.savedRestoreOnServer(player, 4).results.isEmpty() &&
                    !GameTestCarriedAccess.batchReadyOnServer(player, 3, listOf(manual.token)) &&
                    !GameTestCarriedAccess.readyOnServer(player, tokens.first()),
                    "stale query, stale ID and single Ready cannot bypass saved phase or touch manual pending authority")
                when (path) {
                    0 -> check(!GameTestCarriedAccess.batchReadyOnServer(player, 4, listOf(tokens[0], manual.token)), "unrelated manual token invalidates the whole matching batch phase")
                    1 -> check(!GameTestCarriedAccess.batchReadyOnServer(player, 4, listOf(tokens[0], tokens[0])), "duplicate Ready grants no partial authority")
                    2 -> check(GameTestCarriedAccess.savedRestoreOnServer(player, 5).results.isEmpty(), "fresh saved query cancels older pending batch, not manual pending source")
                    3 -> check(GameTestCarriedAccess.openOnServer(player, 12, 5).token > 0, "fresh manual Open supersedes the saved batch safely")
                    4 -> player.inventory.setItem(9, player.inventory.getItem(9).copy())
                    5 -> setting.set(false)
                    6 -> { val ender = player.inventory.getItem(10); ender.grow(1); ender.shrink(1) }
                    8 -> player.inventory.getItem(9).set(DataComponents.CONTAINER, box(8).get(DataComponents.CONTAINER)!!)
                    9 -> player.inventory.getItem(9).set(DataComponents.CONTAINER_LOOT, SeededContainerLoot(BuiltInLootTables.SIMPLE_DUNGEON, 19L))
                }
                if (path < 4) check(!GameTestCarriedAccess.batchReadyOnServer(player, 4, tokens) &&
                    capture.snapshots.size == (if (path < 2) 1 else 0) && capture.snapshots.all { it.size == 46 } &&
                    CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty() &&
                    com.nullsora.latticeui.server.carriedStockSnapshot(player).banks.isEmpty() && CarriedContainerAccess.accesses(player).none { it.ready },
                    "matching cancellation commits one native-only correction; superseded/stale phase cannot cause another or grant reused banks")
                else check(GameTestCarriedAccess.batchReadyOnServer(player, 4, tokens) &&
                    capture.snapshots.size == 1 && capture.snapshots.single().size == 46 && GameTestCarriedAccess.stockItem(player, 46).isEmpty &&
                    GameTestCarriedAccess.stockItem(player, if (path in 6..7) 73 else 100).count == if (path in 6..7) 5 else 6,
                    "saved Ready revalidates reference/config/count/components/loot and syncs only the surviving sibling once")
                check(!GameTestCarriedAccess.batchReadyOnServer(player, 4, tokens), "each saved Ready phase is consumed exactly once")
                setting.set(true); capture.clear()
                if (path == 5) {
                    check(!GameTestCarriedAccess.readyOnServer(player, manual.token) &&
                        CarriedContainerAccess.accesses(player).none { it.token == manual.token } && capture.snapshots.isEmpty(),
                        "disabling shulkers revokes manual pending authority too; re-enabling cannot revive its old Ready")
                    val freshManual = GameTestCarriedAccess.openOnServer(player, 11, 5)
                    check(freshManual.token > manual.token && GameTestCarriedAccess.readyOnServer(player, freshManual.token),
                        "explicit new Open/Ready can reacquire unchanged seven-apple source after re-enable")
                } else check(GameTestCarriedAccess.readyOnServer(player, manual.token), "unaffected manual pending source can still Ready")
                check(capture.snapshots.size == 1 && capture.snapshots.single().size == 46 && GameTestCarriedAccess.stockItem(player, 46).count == 7 && player.inventoryMenu.carried.isEmpty &&
                    player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == (if (path == 8) 8 else 5) &&
                    (path != 9 || player.inventory.getItem(9).has(DataComponents.CONTAINER_LOOT)) &&
                    player.inventory.getItem(10).count == if (path == 7) 5 else 3, "current direct ender count is never overwritten from a preference")
                check(player.enderChestInventory.getItem(0).count == 6,
                    "unrelated manual Ready keeps its exact seven apples; all rejected sequences conserve current source and ender totals")
            }
        } finally { setting.set(original) }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun earlierRealCloneEventCopiesAreEquivalentOnlyForTheNewLegalPlayerAndCurrentConfiguration(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val rule = helper.level.gameRules.getRule(GameRules.RULE_KEEPINVENTORY)
        val originalRule = rule.get()
        val shulker = CarriedContainerConfig.SHULKER_ACCESS_ENABLED
        val ender = CarriedContainerConfig.ENDER_ACCESS_ENABLED
        val originalShulker = shulker.get(); val originalEnder = ender.get()
        try {
            rule.set(true, helper.level.server)
            for (path in 0..8) {
                shulker.set(true); ender.set(true)
                val old = fixture.create()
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
                    if (path == 8) fixture.own(helper.level.server.playerList.respawn(old, true, Entity.RemovalReason.CHANGED_DIMENSION))
                    else {
                        old.health = 0f; old.die(old.damageSources().genericKill())
                        fixture.own(helper.level.server.playerList.respawn(old, false, Entity.RemovalReason.KILLED))
                    }
                } finally { NeoForge.EVENT_BUS.unregister(callback) }
                check(next !== old && next.inventory.getItem(9) !== old.inventory.getItem(9) &&
                    next.inventory.getItem(9).get(DataComponents.CUSTOM_DATA)!!.copyTag().getInt("trustedInput") == 17 &&
                    next.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5,
                    "the actual mod-adjusted clone owns equivalent NEW references and literal complete custom data, not old entity authority")
                if (path == 6) {
                    old.load(aliveArchive)
                    check(old.isRemoved && old.health > 0f && GameTestCarriedAccess.savedRestoreOnServer(old, 4).results.isEmpty(),
                        "even native administrative load cannot revive the removed old entity as an access owner")
                }
                if (path == 7) next.setGameMode(GameType.CREATIVE)
                val capture = Capture(); next.inventoryMenu.setSynchronizer(capture); capture.clear()
                val reply = GameTestCarriedAccess.savedRestoreOnServer(next, 1)
                if (path == 3 || path == 4 || path == 7) {
                    check(reply.results.isEmpty() && capture.snapshots.isEmpty(), "spectator/creative saved queries grant no authority")
                    next.setGameMode(GameType.SURVIVAL)
                    val later = GameTestCarriedAccess.savedRestoreOnServer(next, 2)
                    check(later.results.map { it.source } == states.map { it.source } &&
                        later.results.all { it.token > states.last().token } && CarriedContainerAccess.accesses(next).none { it.ready } &&
                        GameTestCarriedAccess.batchReadyOnServer(next, 2, later.results.map { it.token }) && capture.snapshots.size == 1,
                        "mode during handoff/query retains only revalidated intent until fresh survival Ready, path=$path")
                } else {
                    val statuses = when (path) { 1 -> listOf(4, 0, 0); 2 -> listOf(4, 4, 0); 5 -> listOf(0, 0, 4); else -> listOf(0, 0, 0) }
                    check(reply.results.map { it.source } == listOf(9, 10, 11).map(::mainSource) && reply.results.map { it.status } == statuses,
                        "actual clone equality and current per-kind configuration deny only the affected original sources, path=$path")
                    check(GameTestCarriedAccess.batchReadyOnServer(next, 1, reply.results.filter { it.status == 0 }.map { it.token }) &&
                        capture.snapshots.size == 1 && next.inventoryMenu.carried.isEmpty && states.all {
                            !GameTestCarriedAccess.readyOnServer(old, it.token)
                        }, "valid cloned sources alone become Ready with one snapshot; no old tokens or cursor are resumed")
                }
                check(next.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7 &&
                    next.inventory.getItem(11).count == 3 && next.enderChestInventory.getItem(0).count == 6,
                    "configuration and clone refusals never replace current source or real ender contents")
            }
        } finally {
            rule.set(originalRule, helper.level.server); shulker.set(originalShulker); ender.set(originalEnder)
        }
    }
}

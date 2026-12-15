package com.nullsora.latticeui.gametest


import com.nullsora.latticeui.gametest.GameTestCarriedAccess.box
import com.nullsora.latticeui.gametest.GameTestCarriedAccess.item
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets
import com.nullsora.latticeui.server.actions.HostInventoryActions
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain as mainSource
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.mixin.MenuSlotAccess
import io.netty.buffer.Unpooled
import net.minecraft.core.BlockPos
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.RegistryFriendlyByteBuf
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlots
import com.nullsora.latticeui.api.server.inventory.ModuleSlotIdentity
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlot
import com.nullsora.latticeui.api.server.carried.ServerCarriedContainerView
import com.nullsora.latticeui.api.server.carried.ServerCarriedContainerProvider
import com.nullsora.latticeui.api.server.carried.ServerCarriedContainers
import com.nullsora.latticeui.api.server.carried.ServerCarriedSlot
import com.nullsora.latticeui.api.server.carried.ServerCarriedSource
import com.nullsora.latticeui.api.carried.CarriedLocationProvider
import com.nullsora.latticeui.api.carried.CarriedLocationProviders
import com.nullsora.latticeui.shared.carried.CarriedDescriptor
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.chat.Component
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.network.ConnectionProtocol
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.entity.item.ItemEntity
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import net.neoforged.neoforge.network.connection.ConnectionType
import net.neoforged.neoforge.network.registration.NetworkRegistry
import java.util.WeakHashMap

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object OriginalGuiCoexistenceGameTests {
    /** Test-only attachment readiness projected over one real inventory cell. The
     * controlled load owns all replacements during the pending window in this fixture. */
    private object DelayedEquipment : CarriedLocationProvider {
        override val domain = ResourceLocation.parse("latticeui:gametest_delayed_equipment")
        val cell = SourceAddress(domain, 0, "test-cell")
        val loading = WeakHashMap<ServerPlayer, Boolean>()

        override fun contains(address: SourceAddress) = address == cell
        override fun isReadyForRestore(player: ServerPlayer, address: SourceAddress) = loading[player] != true
        override fun resolve(player: Player, address: SourceAddress): ItemStack? =
            if (player is ServerPlayer && address == cell && isReadyForRestore(player, address)) player.inventory.getItem(9) else null

        override fun watch(player: ServerPlayer, address: SourceAddress, stack: ItemStack, beforeChange: Runnable): AutoCloseable? =
            if (resolve(player, address) === stack) AutoCloseable { } else null
    }

    private val equipmentSourceFixture by lazy {
        val family = ResourceLocation.parse("latticeui:gametest_equipment_source")
        CarriedLocationProviders.register(DelayedEquipment)
        ServerCarriedContainers.register(family, object : ServerCarriedContainerProvider {
            override fun inventoryIdentity(source: ServerCarriedSource): Any =
                source.player.enderChestInventory to source.stack.getOrDefault(DataComponents.REPAIR_COST, 0)

            override fun view(source: ServerCarriedSource): ServerCarriedContainerView? {
                if (!source.stack.`is`(Items.CHEST_MINECART) || source.address !in setOf(
                    CarriedLocations.playerOffhand(), CarriedLocations.playerChest(), DelayedEquipment.cell)) return null
                val stock = source.player.enderChestInventory
                return ServerCarriedContainerView(family, stock,
                    listOf(ServerCarriedSlot(ServerModuleSlot("stock/0", Slot(stock, 0, 0, 0), ModuleSlotIdentity(stock, 0)))))
            }
        })
        CarriedDescriptor(family, family)
    }

    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun withChest(helper: GameTestHelper, chest: SimpleContainer = SimpleContainer(27), test: (ServerPlayer, ChestMenu, SimpleContainer) -> Unit) = GameTestPlayers(helper).use { fixture ->
        val player = fixture.create()
        player.moveTo(helper.absolutePos(BlockPos.ZERO), 0f, 0f)
        val menu = ChestMenu.threeRows(7, player.inventory, chest)
        player.containerMenu = menu
        test(player, menu, chest)
    }

    private class Capture : ContainerSynchronizer {
        val snapshots = mutableListOf<Pair<Int, List<ItemStack>>>()
        val deltas = mutableListOf<Triple<Int, Int, ItemStack>>()
        val cursors = mutableListOf<ItemStack>()
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            snapshots.add(menu.containerId to items.map { it.copy() }); cursors.add(carried.copy())
        }
        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) { deltas.add(Triple(menu.containerId, slot, item.copy())) }
        override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) { cursors.add(item.copy()) }
        override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
    }

    private fun open(player: ServerPlayer, source: Int = 9, requestId: Long = 1): CarriedContainerPackets.State =
        GameTestCarriedAccess.openOnServer(player, source, requestId, player.containerMenu.containerId).also {
            check(it.status == 0 && GameTestCarriedAccess.readyOnServer(player, it.token), "chest shulker Ready")
        }

    private fun click(player: ServerPlayer, token: Long, slot: Int, button: Int, type: ClickType) {
        check(GameTestCarriedAccess.intent(player, listOf(token), slot, button, type, player.containerMenu.containerId), "$type at $slot")
    }

    private fun rememberBackpack(player: ServerPlayer, host: ChestMenu, vararg sources: Int): List<CarriedContainerPackets.State> {
        player.containerMenu = player.inventoryMenu
        val displayed = sources.mapIndexed { index, source -> open(player, source, index.toLong() + 1) }
        player.doCloseContainer()
        player.containerMenu = host
        return displayed
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun emptyCursorOutsideThrowAcknowledgesWithoutChangingStockAndAllowsTheNextIntent(helper: GameTestHelper) {
        for (button in 0..1) withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            chest.setItem(0, ItemStack(Items.DIAMOND, 4))
            val opened = open(player)
            val nativeBefore = menu.slots.map { it.item.copy() }
            val bankBefore = CarriedContainerAccess.externalSlots(menu).map { it.item.copy() }
            val accessBefore = CarriedContainerAccess.accesses(player)
            val dropsBefore = helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)).map { it.uuid }.toSet()
            val stock = carriedStockSnapshot(player)
            val outside = CarriedInteractionPackets.Intent(menu.containerId, stock.epoch, stock.revision, 1,
                listOf(opened.token), -999, button, ClickType.THROW, menu.stateId)
            val receipt = GameTestCarriedAccess.inventoryIntent(player, outside)
            check(receipt.status == 0 && receipt.sequence == 1L && receipt.stock.epoch == stock.epoch,
                "native empty-cursor outside THROW must receive a successful correlated receipt, got ${receipt.status}")
            check(menu.carried.isEmpty && receipt.stock.cursor.isEmpty &&
                nativeBefore.indices.all { ItemStack.matches(nativeBefore[it], menu.getSlot(it).item) } &&
                bankBefore.indices.all { ItemStack.matches(bankBefore[it], CarriedContainerAccess.externalSlots(menu)[it].item) } &&
                CarriedContainerAccess.accesses(player) == accessBefore &&
                helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)).all { it.uuid in dropsBefore },
                "outside THROW changes no real native/source/bank/cursor stack or live access")
            val next = GameTestCarriedAccess.inventoryIntent(player, outside.copy(revision = receipt.stock.revision,
                sequence = 2, slot = 0, button = 0, action = ClickType.PICKUP, nativeStateId = receipt.nativeStateId))
            check(next.status == 0 && next.sequence == 2L && chest.getItem(0).isEmpty &&
                menu.carried.`is`(Items.DIAMOND) && menu.carried.count == 4,
                "the receipt qualifies the next sequential native pickup instead of breaking managed input")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun outsideThrowPreservesFifoNativeDropsQuickCraftAndTheEmptyBankManagedStageInBothHosts(helper: GameTestHelper) {
        fun exercise(player: ServerPlayer, menu: AbstractContainerMenu) {
            val source = box(0 to ItemStack(Items.CARROT, 6))
            player.inventory.setItem(9, source)
            player.inventory.setItem(10, ItemStack(Items.APPLE, 8))
            val opened = open(player)
            val appleSlot = menu.slots.single { CarriedLocations.addressOf(player, it) == mainSource(10) }.index
            val destination = menu.slots.single { CarriedLocations.addressOf(player, it) == mainSource(11) }.index
            val bankDestination = CarriedContainerAccess.nativeSlotCount(menu) + 1
            val dropsBefore = helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)).map { it.uuid }.toSet()
            val fifo = GameTestCarriedAccess.Fifo(player)
            fifo.submit(-999, 1, ClickType.THROW)
            fifo.submit(appleSlot, 0, ClickType.PICKUP)
            fifo.submit(-999, 1, ClickType.PICKUP)
            fifo.submit(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT)
            fifo.submit(destination, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
            fifo.submit(bankDestination, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
            fifo.submit(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT)
            fifo.submit(-999, 0, ClickType.PICKUP)
            fifo.submit(-999, 0, ClickType.THROW)
            check(fifo.receipts.size == 1 && fifo.receipts.single().status == 0 && menu.carried.isEmpty &&
                player.inventory.getItem(10).count == 8 && fifo.session.busy,
                "successful outside no-op awaits its receipt before queued real pickup/drop/drag inputs execute")
            repeat(9) { index ->
                val receipt = fifo.acknowledge()
                check(receipt.status == 0 && receipt.sequence == index.toLong() + 1,
                    "each ordered input receives a successful production receipt")
            }
            val dropped = helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)) {
                it.uuid !in dropsBefore && it.item.`is`(Items.APPLE)
            }.sumOf { it.item.count }
            check(!fifo.session.busy && menu.carried.isEmpty && player.inventory.getItem(10).isEmpty &&
                player.inventory.getItem(11).count == 3 && item(menu, bankDestination).count == 3 && dropped == 2 &&
                source.get(DataComponents.CONTAINER)!!.let { it.getStackInSlot(0).count == 6 && it.getStackInSlot(1).count == 3 },
                "native right/left outside PICKUP drops two real apples while native cross-zone drag commits three to each target")
            val committed = source.copy()
            GameTestCarriedAccess.closeOnServer(player, opened.token)
            check(CarriedContainerAccess.ownsInteractions(menu) && CarriedContainerAccess.accesses(player).isEmpty() &&
                CarriedContainerAccess.externalSlots(menu).isEmpty(), "ending the last access leaves this host's managed epoch, not usable banks")
            for (button in 0..1) {
                val receipt = GameTestCarriedAccess.receipt(player, emptyList(), -999, button, ClickType.THROW, menu.containerId)
                check(receipt.status == 0 && receipt.stock.epoch == opened.epoch && receipt.stock.banks.isEmpty() &&
                    menu.carried.isEmpty && ItemStack.matches(source, committed),
                    "empty-token outside THROW also succeeds after access ended without reviving a bank or changing its source")
            }
            check(GameTestCarriedAccess.receipt(player, listOf(opened.token), -999, 0, ClickType.THROW, menu.containerId).status == 4,
                "a revoked token does not become valid just because outside THROW has no item effect")
            val next = GameTestCarriedAccess.receipt(player, emptyList(), destination, 0, ClickType.PICKUP, menu.containerId)
            check(next.status == 0 && menu.carried.count == 3 && player.inventory.getItem(11).isEmpty &&
                CarriedContainerAccess.accesses(player).isEmpty(), "a denial still permits the next qualified empty-bank native operation")
        }
        GameTestPlayers.withPlayer(helper) { player -> exercise(player, player.inventoryMenu) }
        withChest(helper) { player, menu, _ -> exercise(player, menu) }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun outsideThrowStillRequiresCurrentAuthorityVersionsSequenceAndANonReentrantHandler(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            chest.setItem(0, ItemStack(Items.DIAMOND, 4))
            val opened = open(player)
            val sourceBefore = player.inventory.getItem(9).copy()
            fun outside(): CarriedInteractionPackets.Intent {
                val stock = carriedStockSnapshot(player)
                return CarriedInteractionPackets.Intent(menu.containerId, stock.epoch, stock.revision,
                    CarriedContainerAccess.controller(menu).lastIntentSequence + 1, listOf(opened.token), -999, 0, ClickType.THROW, menu.stateId)
            }
            val first = outside()
            check(GameTestCarriedAccess.inventoryIntent(player, first.copy(containerId = 0)).status == 4 &&
                GameTestCarriedAccess.inventoryIntent(player, first.copy(epoch = first.epoch + 1)).status == 4 &&
                GameTestCarriedAccess.inventoryIntent(player, first.copy(sequence = 2)).status == 4 &&
                !CarriedContainerAccess.click(player, listOf(opened.token), -999, 0, ClickType.THROW, menu.containerId),
                "outside no-op cannot bypass exact host/epoch/sequence or the production dispatch boundary")
            val accepted = GameTestCarriedAccess.inventoryIntent(player, first)
            check(accepted.status == 0 && accepted.sequence == 1L,
                "unqualified outside requests do not consume the current stage's next sequence")
            check(GameTestCarriedAccess.inventoryIntent(player, outside().copy(slot = -998)).status == 4 &&
                GameTestCarriedAccess.inventoryIntent(player, outside().copy(button = 2)).status == 4 &&
                GameTestCarriedAccess.inventoryIntent(player, outside().copy(tokens = emptyList())).status == 4,
                "unknown negative slots, illegal THROW buttons and missing live tokens remain denied")
            val staleStock = outside()
            player.inventory.setItem(10, ItemStack(Items.EMERALD, 2))
            val revised = GameTestCarriedAccess.inventoryIntent(player, staleStock)
            check(revised.status == 4 && revised.stock.revision > staleStock.revision,
                "even a no-op must acknowledge externally changed real stock before operating")
            val oldNativeState = menu.stateId
            menu.incrementStateId()
            check(GameTestCarriedAccess.inventoryIntent(player, outside().copy(nativeStateId = oldNativeState)).status == 4 &&
                GameTestCarriedAccess.inventoryIntent(player, first).status == 4 &&
                menu.carried.isEmpty && chest.getItem(0).count == 4 && player.inventory.getItem(10).count == 2 &&
                ItemStack.matches(sourceBefore, player.inventory.getItem(9)) && item(menu, 63).count == 6 &&
                CarriedContainerAccess.accesses(player).single().token == opened.token,
                "stale native state/replay and all prior denied no-ops preserve real stock, cursor and access")

            val pickup = outside().copy(slot = 0, action = ClickType.PICKUP)
            var attempted = false
            var nested: CarriedInteractionPackets.Snapshot? = null
            chest.addListener {
                if (!attempted) {
                    attempted = true
                    nested = GameTestCarriedAccess.inventoryIntent(player, pickup.copy(sequence = pickup.sequence + 1,
                        slot = -999, action = ClickType.THROW))
                }
            }
            val moved = GameTestCarriedAccess.inventoryIntent(player, pickup)
            check(moved.status == 0 && nested?.status == 4 && nested?.nativeStateId == -1 &&
                menu.carried.count == 4 && chest.getItem(0).isEmpty,
                "real native inventory callback cannot reenter the handler with an outside no-op during an operation")
            val next = GameTestCarriedAccess.inventoryIntent(player, pickup.copy(revision = moved.stock.revision,
                sequence = moved.sequence + 1, slot = -999, action = ClickType.THROW, nativeStateId = moved.nativeStateId))
            check(next.status == 0 && menu.carried.count == 4 && ItemStack.matches(sourceBefore, player.inventory.getItem(9)),
                "reentrant denial consumes no sequence and native THROW with a held cursor also has no item effect")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun chestSharesItsNativeCursorWithTwoShulkersAndOneRealEnderInventory(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box())
            player.inventory.setItem(10, box())
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST))
            chest.setItem(0, ItemStack(Items.APPLE, 7))
            val native = menu.slots.toList()
            val coordinates = native.map { it.x to it.y }
            val opened = listOf(open(player, 9, 1), open(player, 10, 2), open(player, 11, 3))
            check(menu.slots.size == 63 && CarriedContainerAccess.externalSlots(menu).size == 81 && native.indices.all {
                menu.getSlot(it) === native[it] && menu.getSlot(it).index == it && (menu.getSlot(it).x to menu.getSlot(it).y) == coordinates[it]
            }, "real ChestMenu dispatch keeps every native Slot, index and coordinate while creating independent banks")
            val tokens = opened.map { it.token }
            fun pickup(slot: Int, button: Int = 0) = check(
                GameTestCarriedAccess.intent(player, tokens, slot, button, ClickType.PICKUP, 7), "parallel chest pickup $slot")
            pickup(0)
            pickup(63, 1)
            pickup(90, 1)
            pickup(117)
            pickup(117)
            pickup(30)
            check(menu.carried.isEmpty && player.inventoryMenu.carried.isEmpty && chest.getItem(0).isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 1 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 1 &&
                player.enderChestInventory.getItem(0).isEmpty && player.inventory.getItem(12).count == 5 &&
                CarriedContainerAccess.accesses(player).size == 3,
                "two independent real boxes and the player's ender inventory transfer seven apples through one native chest cursor")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun pendingBarrierExactHostTokensAndNativePacketsCannotBypassCrossZoneAuthority(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 8)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST))
            chest.setItem(0, ItemStack(Items.APPLE, 3))
            val capture = Capture(); menu.setSynchronizer(capture)
            val pending = GameTestCarriedAccess.openOnServer(player, 9, 1, 7)
            menu.broadcastFullState()
            check(pending.status == 0 && pending.containerId == 7 && pending.bankId == 0 && menu.slots.size == 63 &&
                capture.snapshots.last().first == 7 && capture.snapshots.last().second.size == 63,
                "Open binds the chest ID but emits only the native table until client Ready")
            check(!GameTestCarriedAccess.intent(player, listOf(pending.token), 0, 0, ClickType.PICKUP, 7) &&
                !GameTestCarriedAccess.readyOnServer(player, Long.MAX_VALUE), "pending and foreign Ready cannot operate")
            check(GameTestCarriedAccess.readyOnServer(player, pending.token) &&
                capture.snapshots.last().first == 7 && capture.snapshots.last().second.size == 63 &&
                com.nullsora.latticeui.server.carriedStockSnapshot(player).banks.single().items[0].count == 6 && CarriedContainerAccess.externalSlots(menu).size == 27,
                "one Ready confirms the full bank table but exposes only the accepted bank's contents")
            val second = GameTestCarriedAccess.openOnServer(player, 10, 2, 7)
            val ender = GameTestCarriedAccess.openOnServer(player, 11, 3, 7)
            check(second.token > 0 && second.bankId == 1 && ender.token > 0 && ender.bankId == 2 &&
                GameTestCarriedAccess.openOnServer(player, 9, 1, 7).token == 0L,
                "parallel sources reserve independent pending banks and replay is rejected")
            GameTestCarriedAccess.closeOnServer(player, second.token)
            GameTestCarriedAccess.closeOnServer(player, ender.token)
            check(!GameTestCarriedAccess.intent(player, listOf(pending.token), 0, 0, ClickType.PICKUP, 0), "inventory ID cannot authorize a chest")
            menu.carried = ItemStack(Items.APPLE, 1)
            // A source-target unversioned collect must not first revoke and thereby evade the token guard.
            menu.clicked(27, 0, ClickType.PICKUP_ALL, player)
            check(menu.carried.count == 1 && chest.getItem(0).count == 3 && item(menu, 63).count == 6 &&
                CarriedContainerAccess.accesses(player).single().token == pending.token,
                "even an unversioned native source-target scan neither collects nor bypasses exact token authority")
            menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT, player)
            val fullsBefore = capture.snapshots.size
            val receipt = GameTestCarriedAccess.receipt(player, listOf(pending.token), 1, 0, ClickType.PICKUP, 7)
            check(receipt.status == 0 &&
                chest.getItem(1).count == 1 && menu.carried.isEmpty,
                "rejected native drag never changes the authorized next ordinary action")
            check(capture.snapshots.size == fullsBefore + 1 && capture.snapshots.last().first == 7 &&
                capture.snapshots.last().second.size == 63 && capture.snapshots.last().second[1].count == 1 &&
                receipt.stock.banks.single().token == pending.token && receipt.stock.cursor.isEmpty &&
                capture.deltas.all { it.first == 7 && it.second < 63 }, "one native correction targets the real chest ID and correlates bank/cursor stock")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sourceEnrolledInCrossZoneDragRevokesWithoutCommittingOrLosingTheCursor(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 5)))
            val opened = open(player)
            val contents = player.inventory.getItem(9).get(DataComponents.CONTAINER)
            menu.carried = ItemStack(Items.APPLE, 17)
            click(player, opened.token, -999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT)
            for (slot in listOf(1, 28, 64)) click(player, opened.token, slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
            click(player, opened.token, 27, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.count == 17 && chest.getItem(1).isEmpty &&
                player.inventory.getItem(10).isEmpty && item(menu, 64).isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER) == contents,
                "all uncommitted targets stay empty and full cursor survives revocation")
            check(!GameTestCarriedAccess.intent(player, listOf(opened.token), -999, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT, 7),
                "late final drag is stale")
            check(GameTestCarriedAccess.intent(player, emptyList(), 1, 0, ClickType.PICKUP, 7), "managed native pickup after revoke")
            check(menu.carried.isEmpty && chest.getItem(1).count == 17, "the first subsequent vanilla click really places the cursor, not just resets a stale drag")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeAndBankShiftRoutesStaySeparateEvenWhenThePlayerInventoryIsFull(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 6)))
            val opened = open(player)
            chest.setItem(0, ItemStack(Items.APPLE, 5))
            player.inventory.setItem(10, ItemStack(Items.STONE, 3))
            click(player, opened.token, 28, 0, ClickType.QUICK_MOVE)
            check(chest.getItem(1).`is`(Items.STONE) && chest.getItem(1).count == 3 && player.inventory.getItem(10).isEmpty,
                "original player -> chest Shift still uses the native chest algorithm")
            click(player, opened.token, 0, 0, ClickType.QUICK_MOVE)
            check(chest.getItem(0).isEmpty && player.inventory.getItem(8).count == 5 && item(menu, 63).count == 6 &&
                (64..89).all { item(menu, it).isEmpty }, "original chest -> player reverse Shift never targets independent bank cells")
            click(player, opened.token, 63, 0, ClickType.QUICK_MOVE)
            check(player.inventory.getItem(7).`is`(Items.CARROT) && player.inventory.getItem(7).count == 6 &&
                chest.getItem(0).isEmpty && chest.getItem(1).count == 3 && item(menu, 63).isEmpty,
                "bank Shift returns only to player main/hotbar, never to the chest")
            for (index in 0..35) if (index != 9) player.inventory.setItem(index, ItemStack(Items.COBBLESTONE, 64))
            chest.setItem(2, ItemStack(Items.DIAMOND, 4))
            click(player, opened.token, 2, 0, ClickType.QUICK_MOVE)
            check(chest.getItem(2).count == 4 && CarriedContainerAccess.externalSlots(menu).all { it.item.isEmpty },
                "a full player inventory does not make the empty shulker a fallback native Shift target")
            menu.carried = ItemStack(Items.EMERALD, 7)
            click(player, opened.token, 63, 0, ClickType.PICKUP)
            click(player, opened.token, 63, 0, ClickType.QUICK_MOVE)
            check(item(menu, 63).count == 7 && chest.getItem(2).count == 4 && chest.getItem(0).isEmpty && menu.carried.isEmpty,
                "full-player bank Shift also cannot spill into the chest")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sharedBankShiftCannotBorrowAnAlteredBackpackSlotTable(helper: GameTestHelper) {
        withChest(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 6)))
            val opened = open(player)
            val original = player.inventoryMenu.slots
            val removed = original.removeAt(44)
            try {
                click(player, opened.token, 63, 0, ClickType.QUICK_MOVE)
                check(player.offhandItem.isEmpty && item(menu, 63).count == 6 && menu.carried.isEmpty,
                    "the shifted offhand slot is not accepted as a main/hotbar destination")
            } finally {
                original.add(44, removed)
            }
            click(player, opened.token, 63, 0, ClickType.QUICK_MOVE)
            check(player.offhandItem.isEmpty && player.inventory.getItem(8).count == 6 && item(menu, 63).isEmpty,
                "restoring the exact native table restores ordinary bank Shift without touching the offhand")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun numberKeysThrowAndEveryNativeSourceMovementRevokeBeforeTheRealMove(helper: GameTestHelper) {
        for (action in 0..3) withChest(helper) { player, menu, chest ->
            val source = box(0 to ItemStack(Items.CARROT, 6))
            val sourceIndex = if (action == 2) 0 else 9
            player.inventory.setItem(sourceIndex, source)
            val opened = open(player, sourceIndex)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, opened.token, 64, 0, ClickType.PICKUP)
            val committed = source.get(DataComponents.CONTAINER)
            var observedRevoke = false
            chest.addListener {
                if ((0..26).any { chest.getItem(it).item === source.item }) {
                    observedRevoke = CarriedContainerAccess.accesses(player).isEmpty()
                }
            }
            when (action) {
                0 -> click(player, opened.token, 27, 0, ClickType.PICKUP)
                1 -> click(player, opened.token, 27, 0, ClickType.QUICK_MOVE)
                2 -> { chest.setItem(1, ItemStack(Items.STONE, 3)); click(player, opened.token, 1, 0, ClickType.SWAP) }
                3 -> click(player, opened.token, 27, 1, ClickType.THROW)
            }
            val moved = when (action) {
                0 -> menu.carried
                1 -> chest.getItem(0)
                2 -> chest.getItem(1)
                else -> helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)) {
                    it.item.`is`(Items.SHULKER_BOX) && it.item.get(DataComponents.CONTAINER) == committed
                }.single().item
            }
            check(moved.count == 1 && moved.get(DataComponents.CONTAINER) == committed &&
                committed!!.getStackInSlot(0).count == 6 && committed.getStackInSlot(1).count == 2 &&
                CarriedContainerAccess.accesses(player).isEmpty() && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "native source pickup/Shift/number/throw conserves committed content and permanently revokes its bank")
            if (action in 1..2) check(observedRevoke, "native chest change callback observes revoked authority before source movement")
            if (action == 2) check(player.inventory.getItem(0).`is`(Items.STONE) && player.inventory.getItem(0).count == 3,
                "native number key still completes the real exchange")
            check(!GameTestCarriedAccess.intent(player, listOf(opened.token), 63, 0, ClickType.PICKUP, 7), "late source token cannot operate")
        }
        withChest(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 6)))
            player.inventory.setItem(0, ItemStack(Items.STONE, 3))
            val opened = open(player)
            click(player, opened.token, 63, 0, ClickType.SWAP)
            check(player.inventory.getItem(0).`is`(Items.CARROT) && player.inventory.getItem(0).count == 6 && item(menu, 63).count == 3,
                "bank's ordinary number swap shares the real hotbar")
            click(player, opened.token, 63, 0, ClickType.THROW)
            check(item(menu, 63).count == 2 && player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2 &&
                helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)) { it.item.`is`(Items.STONE) }.sumOf { it.item.count } == 1,
                "bank throw commits and drops one real item with native callbacks")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun closingChestRevokesBeforeNativeCursorCleanupWithoutPrototypeRestoreOrUnrelatedIntentLoss(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.containerMenu = player.inventoryMenu
            player.inventory.setItem(11, box(0 to ItemStack(Items.DIAMOND, 5)))
            val inventoryToken = CarriedContainerAccess.open(player, mainSource(11))
            CarriedContainerAccess.close(player, inventoryToken, true)
            player.containerMenu = menu
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val opened = open(player)
            click(player, opened.token, 63, 1, ClickType.PICKUP)
            check(menu.carried.count == 3, "native cursor holds half the shulker apples before close")
            player.closeContainer()
            check(player.containerMenu === player.inventoryMenu && menu.carried.isEmpty() && player.inventoryMenu.carried.isEmpty() &&
                (0..35).sumOf { player.inventory.getItem(it).let { item -> if (item.`is`(Items.APPLE)) item.count else 0 } } == 3 &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 3 &&
                chest.isEmpty && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "host removal detaches bank before vanilla returns its one cursor exactly once")
            repeat(2) { player.doCloseContainer() }
            check((0..35).sumOf { player.inventory.getItem(it).let { item -> if (item.`is`(Items.APPLE)) item.count else 0 } } == 3 &&
                !GameTestCarriedAccess.readyOnServer(player, opened.token), "duplicate cleanup cannot duplicate cursor or revive old authority")
            val restored = GameTestCarriedAccess.savedRestoreOnServer(player, 2)
            check(restored.results.map { it.source } == listOf(mainSource(11)) &&
                GameTestCarriedAccess.batchReadyOnServer(player, 2, restored.results.map { it.token }) &&
                CarriedContainerAccess.accesses(player).single().source == mainSource(11),
                "current scoped SavedRestore retains unrelated backpack intent without importing the shared layout source")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun foreignTokensReplacedHostsSameIdsAndSourceConfigurationCannotReviveOldAuthority(helper: GameTestHelper) {
        withChest(helper) { player, oldMenu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val opened = open(player)
            withChest(helper) { other, _, _ ->
                other.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 8)))
                val foreign = open(other)
                check(!GameTestCarriedAccess.readyOnServer(other, opened.token) &&
                    !GameTestCarriedAccess.intent(other, listOf(opened.token), 63, 0, ClickType.PICKUP, 7), "matching numeric host ID never grants foreign token authority")
                GameTestCarriedAccess.closeOnServer(other, opened.token)
                check(CarriedContainerAccess.accesses(other).single().token == foreign.token && item(other.containerMenu, 63).count == 8,
                    "foreign Close cannot revoke another player's bound bank")
            }
            val replacement = ChestMenu.threeRows(7, player.inventory, SimpleContainer(27))
            player.containerMenu = replacement
            check(!GameTestCarriedAccess.intent(player, listOf(opened.token), 63, 0, ClickType.PICKUP, 7) &&
                !GameTestCarriedAccess.readyOnServer(player, opened.token) && CarriedContainerAccess.externalSlots(oldMenu).isEmpty(),
                "replacing the exact host object revokes even when its container ID is reused")
            val next = open(player, requestId = 2)
            oldMenu.carried = ItemStack(Items.STONE, 2)
            oldMenu.clicked(1, 0, ClickType.PICKUP, player)
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(opened.token, false, opened.containerId, opened.epoch))
            check(oldMenu.carried.isEmpty && oldMenu.getSlot(1).item.count == 2 && replacement.carried.isEmpty &&
                CarriedContainerAccess.accesses(player).single().token == next.token && item(replacement, 63).count == 6,
                "retired Unmanaged host can change only its own native stock; frozen late Close cannot touch replacement authority or its cursor")
            oldMenu.carried = ItemStack.EMPTY
            val enabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
            try {
                CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(false)
                check(!GameTestCarriedAccess.intent(player, listOf(next.token), 63, 0, ClickType.PICKUP, 7) &&
                    CarriedContainerAccess.accesses(player).isEmpty() && replacement.carried.isEmpty(), "server configuration revokes current bank before any operation")
            } finally { CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(enabled) }
            val pending = GameTestCarriedAccess.openOnServer(player, 9, 3, 7)
            player.closeContainer()
            check(pending.token > 0 && !GameTestCarriedAccess.readyOnServer(player, pending.token) &&
                !GameTestCarriedAccess.intent(player, listOf(pending.token), 0, 0, ClickType.PICKUP, 7), "pending while closing cannot append slots or resurrect a removed menu")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun shiftDoubleClickIntentsTransferOnlyMatchingStacksInTheSelectedRealInventory(helper: GameTestHelper) {
        for (zone in 0..2) withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6), 26 to ItemStack(Items.APPLE, 4)))
            chest.setItem(0, ItemStack(Items.APPLE, 5)); chest.setItem(1, ItemStack(Items.APPLE, 3))
            player.inventory.setItem(10, ItemStack(Items.APPLE, 7)); player.inventory.setItem(11, ItemStack(Items.APPLE, 2))
            val opened = open(player)
            val selected = requireNotNull(CarriedContainerAccess.interactionSlot(menu, listOf(0, 28, 63)[zone]))
            val matching = selected.item.copy()
            // Vanilla Shift-double-click emits QUICK_MOVE intents for matching slots in
            // the selected Slot's actual Container, not for every visible inventory.
            val targets = (menu.slots.toList() + CarriedContainerAccess.externalSlots(menu)).filter {
                it.container === selected.container && it.hasItem() && it.mayPickup(player) &&
                    ItemStack.isSameItemSameComponents(it.item, matching)
            }.map { it.index }
            targets.forEach { click(player, opened.token, it, 0, ClickType.QUICK_MOVE) }
            fun apples(items: List<ItemStack>) = items.sumOf { if (it.`is`(Items.APPLE)) it.count else 0 }
            val stocks = listOf(apples((0..26).map(chest::getItem)), apples((0..35).map(player.inventory::getItem)),
                apples((63..89).map { item(menu, it) }))
            check(stocks == when (zone) {
                0 -> listOf(0, 17, 10)
                1 -> listOf(17, 0, 10)
                else -> listOf(8, 19, 0)
            }, "same-real-inventory batch transfers preserve 27 apples and never sweep another zone")
            check(menu.carried.isEmpty && CarriedContainerAccess.accesses(player).single().token == opened.token &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.let {
                    if (zone == 2) it == ItemContainerContents.EMPTY else it.getStackInSlot(0).count == 6 && it.getStackInSlot(26).count == 4
                }, "native batch intents retain one empty cursor and commit only the selected bank when applicable")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun invalidNativeHostOrMalformedSlotTableCannotOpenReadyOrKeepOperating(helper: GameTestHelper) {
        for (alreadyReady in listOf(false, true)) {
            var validHost = true
            val backing = object : SimpleContainer(27) {
                override fun stillValid(player: Player): Boolean = validHost
            }
            withChest(helper, backing) { player, menu, chest ->
                player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
                chest.setItem(0, ItemStack(Items.DIAMOND, 4))
                val capture = Capture(); menu.setSynchronizer(capture)
                val pending = GameTestCarriedAccess.openOnServer(player, 9, 1, 7)
                check(pending.token > 0, "valid native backing accepts a pending source")
                if (alreadyReady) check(GameTestCarriedAccess.readyOnServer(player, pending.token), "host initially Ready")
                menu.carried = ItemStack(Items.EMERALD, 2)
                validHost = false
                check(!GameTestCarriedAccess.readyOnServer(player, pending.token) &&
                    !GameTestCarriedAccess.intent(player, listOf(pending.token), 0, 0, ClickType.PICKUP, 7) &&
                    CarriedContainerAccess.accesses(player).isEmpty(), "native stillValid=false revokes pending and Ready authority")
                menu.broadcastFullState()
                val snapshot = capture.snapshots.last()
                check(snapshot.first == 7 && snapshot.second.size == 63,
                    "invalid-host resync retains only the previously confirmed table and the real container ID")
                check(CarriedContainerAccess.externalSlots(menu).isEmpty() && carriedStockSnapshot(player).banks.isEmpty() &&
                    menu.carried.`is`(Items.EMERALD) && menu.carried.count == 2 && chest.getItem(0).count == 4 &&
                    player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6,
                    "invalid-host requests neither expose bank contents nor overwrite native/source/cursor stock")
                validHost = true
                check(!GameTestCarriedAccess.readyOnServer(player, pending.token) &&
                    !GameTestCarriedAccess.intent(player, listOf(pending.token), 63, 0, ClickType.PICKUP, 7),
                    "becoming valid again does not revive the revoked token")
            }
        }
        for (path in 0..2) withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val issued = if (path == 0) null else GameTestCarriedAccess.openOnServer(player, 9, 1, 7)
            if (path == 2) check(GameTestCarriedAccess.readyOnServer(player, issued!!.token), "well-shaped host initially Ready")
            val originals = menu.slots.toList()
            CarriedContainerAccess.pinNativeSlots(menu)
            val changedIndex = if (path == 0) 27 else 0
            val original = menu.getSlot(changedIndex)
            // These are real Slot tables mutated by a hypothetical host integration, not
            // replacement interaction code. Identity, coordinates and numbering must all match.
            menu.slots[changedIndex] = when (path) {
                0 -> Slot(SimpleContainer(36), 9, original.x, original.y).apply { index = 27 }
                1 -> Slot(chest, 0, original.x + 1, original.y).apply { index = 0 }
                else -> menu.getSlot(1)
            }
            try {
                when (path) {
                    0 -> check(GameTestCarriedAccess.openOnServer(player, 9, 1, 7).token == 0L,
                        "foreign player-inventory backing is not an authorized source slot")
                    1 -> check(!GameTestCarriedAccess.readyOnServer(player, issued!!.token) && menu.slots.size == 63,
                        "altered native coordinates prevent Ready from appending a bank")
                    else -> check(!GameTestCarriedAccess.intent(player, listOf(issued!!.token), 63, 0, ClickType.PICKUP, 7),
                        "changed native numbering revokes an already-Ready host")
                }
                check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.isEmpty &&
                    player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6,
                    "malformed native shape leaves real stocks untouched and no live authority")
            } finally { originals.indices.forEach { menu.slots[it] = originals[it] } }
            if (issued != null) check(!GameTestCarriedAccess.readyOnServer(player, issued.token),
                "repairing a native table cannot resurrect its revoked token")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun replacingSourceDuringActiveCrossZoneQuickCraftCancelsAllTargetsAndKeepsFullCursor(helper: GameTestHelper) {
        for (kind in 0..1) withChest(helper) { player, menu, chest ->
            val source = box(0 to ItemStack(Items.CARROT, 5))
            player.inventory.setItem(9, source)
            val opened = open(player)
            val committed = source.get(DataComponents.CONTAINER)
            val capture = Capture(); menu.setSynchronizer(capture)
            menu.carried = ItemStack(Items.APPLE, 17)
            click(player, opened.token, -999, AbstractContainerMenu.getQuickcraftMask(0, kind), ClickType.QUICK_CRAFT)
            for (slot in listOf(1, 28, 64)) click(player, opened.token, slot, AbstractContainerMenu.getQuickcraftMask(1, kind), ClickType.QUICK_CRAFT)
            val replacement = source.copy()
            player.inventory.setItem(9, replacement)
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.count == 17 &&
                chest.getItem(1).isEmpty && player.inventory.getItem(10).isEmpty && item(menu, 64).isEmpty &&
                source.get(DataComponents.CONTAINER) == committed && replacement.get(DataComponents.CONTAINER) == committed,
                "same-data source replacement interrupts left/right drag before any zone commits, retaining all 17 cursor apples")
            menu.broadcastFullState()
            check(capture.snapshots.last().first == 7 && capture.snapshots.last().second.size == 63 &&
                CarriedContainerAccess.externalSlots(menu).isEmpty() && carriedStockSnapshot(player).banks.isEmpty() &&
                menu.carried.`is`(Items.APPLE) && menu.carried.count == 17 &&
                source.get(DataComponents.CONTAINER) == committed && replacement.get(DataComponents.CONTAINER) == committed &&
                !GameTestCarriedAccess.intent(player, listOf(opened.token), -999, AbstractContainerMenu.getQuickcraftMask(2, kind), ClickType.QUICK_CRAFT, 7) &&
                !GameTestCarriedAccess.readyOnServer(player, opened.token),
                "revoked-bank synchronization is empty and late final drag/Ready cannot write into the replacement")
            check(GameTestCarriedAccess.intent(player, emptyList(), 1, 0, ClickType.PICKUP, 7), "managed native placement after source replacement")
            check(chest.getItem(1).count == 17 && menu.carried.isEmpty,
                "the first native action after replacement places the entire cursor rather than just resetting a stale drag")
            val next = open(player, requestId = 2)
            click(player, next.token, 1, 0, ClickType.PICKUP)
            click(player, next.token, 64, 0, ClickType.PICKUP)
            check(next.token != opened.token && menu.carried.isEmpty && chest.getItem(1).isEmpty &&
                replacement.get(DataComponents.CONTAINER)!!.getStackInSlot(1).count == 17 && source.get(DataComponents.CONTAINER) == committed,
                "only a new explicit access can commit into the replacement; detached old source remains unchanged")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeHostAliasesSharePlayerAddressesWithoutBorrowingAnotherPlayersAuthority(helper: GameTestHelper) =
        GameTestPlayers.run(helper) { fixture ->
            val player = fixture.create()
            val other = fixture.create()
            val inventory = player.inventory
            val desktop = player.inventoryMenu
            val chestStock = SimpleContainer(27).apply { setItem(9, box(0 to ItemStack(Items.APPLE, 6))) }
            val chest = ChestMenu.threeRows(7, inventory, chestStock)
            val foreignChest = ChestMenu.threeRows(7, other.inventory, SimpleContainer(27))
            val domain = ResourceLocation.parse("latticeui:player_main")
            val expectedMain = SourceAddress(domain, 9)
            val expectedHotbar = SourceAddress(domain, 0)
            val expectedOffhand = SourceAddress(ResourceLocation.parse("latticeui:player_offhand"), 0)
            val expectedChest = SourceAddress(ResourceLocation.parse("latticeui:player_chest"), 0)
            val mainStack = box(0 to ItemStack(Items.APPLE, 6))
            val hotbarStack = box(0 to ItemStack(Items.CARROT, 8))
            val foreignHotbarStack = box(0 to ItemStack(Items.DIAMOND, 4))
            inventory.setItem(9, mainStack)
            inventory.setItem(0, hotbarStack)
            inventory.setItem(40, mainStack.copy())
            other.inventory.setItem(0, foreignHotbarStack)

            val mainOnDesktop = CarriedLocations.addressOf(player, desktop.getSlot(9))
            val hotbarOnDesktop = CarriedLocations.addressOf(player, desktop.getSlot(36))
            check(mainOnDesktop == expectedMain && hotbarOnDesktop == expectedHotbar &&
                CarriedLocations.addressOf(player, desktop.getSlot(1)) == null &&
                CarriedLocations.addressOf(player, desktop.getSlot(5)) == null &&
                CarriedLocations.addressOf(player, desktop.getSlot(6)) == expectedChest &&
                CarriedLocations.addressOf(player, desktop.getSlot(45)) == expectedOffhand,
                "native InventoryMenu maps only the intended real carrying positions, not crafting or arbitrary armor")
            val discovered = CarriedLocations.discover(player)
            check(discovered.map { it.address }.toSet() == ((0..35).map { SourceAddress(domain, it) } + expectedOffhand + expectedChest).toSet() &&
                discovered.size == 38 && discovered.single { it.address == expectedMain }.stack === mainStack &&
                discovered.single { it.address == expectedHotbar }.stack === hotbarStack,
                "discovery reports the real carrying positions independently of GUI indexes and aliases")
            check(CarriedContainerAccess.open(player, expectedOffhand) == 0L,
                "discovery does not grant the original shulker capability at an offhand position")
            val beforeChest = GameTestCarriedAccess.openOnServer(player,
                CarriedContainerPackets.Open(requireNotNull(mainOnDesktop), 1, host = GameTestCarriedAccess.host(player)))
            check(beforeChest.status == 0 && beforeChest.source == expectedMain &&
                GameTestCarriedAccess.readyOnServer(player, beforeChest.token), "InventoryMenu Open/Ready uses the normalized source")
            click(player, beforeChest.token, 46, 1, ClickType.PICKUP)
            click(player, beforeChest.token, 10, 0, ClickType.PICKUP)
            check(mainStack.get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 3 && inventory.getItem(10).count == 3 &&
                desktop.carried.isEmpty, "InventoryMenu Intent writes through the bank and its sole native cursor")
            player.doCloseContainer()

            player.containerMenu = chest
            other.containerMenu = foreignChest
            val mainOnChest = CarriedLocations.addressOf(player, chest.getSlot(27))
            val hotbarOnChest = CarriedLocations.addressOf(player, chest.getSlot(54))
            check(mainOnChest == mainOnDesktop && hotbarOnChest == hotbarOnDesktop &&
                CarriedLocations.addressOf(player, chest.getSlot(9)) == null &&
                CarriedLocations.addressOf(player, foreignChest.getSlot(54)) == null &&
                CarriedLocations.addressOf(other, foreignChest.getSlot(54)) == expectedHotbar,
                "the same location normalizes in ChestMenu; its own lookalike stock and another player's native Slot are not sources")
            val shared = GameTestCarriedAccess.openOnServer(player,
                CarriedContainerPackets.Open(requireNotNull(mainOnChest), 2, 7, host = GameTestCarriedAccess.host(player)))
            check(shared.status == 0 && shared.source == expectedMain && shared.token != beforeChest.token &&
                shared.epoch != beforeChest.epoch && GameTestCarriedAccess.readyOnServer(player, shared.token) &&
                item(chest, 63).count == 3, "the ChestMenu alias starts fresh authority over the latest real box contents")
            val legitimate = CarriedContainerPackets.Open(requireNotNull(hotbarOnChest), 3, 7, shared.epoch, GameTestCarriedAccess.host(player))
            val forged = legitimate.copy(host = GameTestCarriedAccess.host(other))
            val denied = GameTestCarriedAccess.openOnServer(player, forged)
            check(denied.status == 4 && denied.source == expectedHotbar && denied.token == 0L &&
                CarriedContainerAccess.accesses(player).single().token == shared.token &&
                CarriedContainerAccess.accesses(other).isEmpty(),
                "matching IDs/epoch/address cannot borrow another player's host qualification or harm the existing bank")
            val hotbarGrant = GameTestCarriedAccess.openOnServer(player, legitimate)
            check(hotbarGrant.status == 0 && hotbarGrant.source == expectedHotbar &&
                GameTestCarriedAccess.readyOnServer(player, hotbarGrant.token),
                "a denied foreign qualification does not consume the identical request ID on its rightful host")
            check(GameTestCarriedAccess.intent(player, listOf(shared.token, hotbarGrant.token), 54, 0, ClickType.PICKUP, 7) &&
                chest.carried.`is`(Items.SHULKER_BOX) && chest.carried.get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 8 &&
                inventory.getItem(0).isEmpty && other.inventory.getItem(0) === foreignHotbarStack &&
                CarriedContainerAccess.accesses(player).single().source == expectedMain,
                "picking up the native hotbar alias revokes only that address and never touches another player's cell")
            check(CarriedLocations.discover(player).single { it.address == expectedHotbar }.stack.isEmpty &&
                CarriedLocations.discover(other).single { it.address == expectedHotbar }.stack === foreignHotbarStack,
                "discovery reads the current owner-local stock for the same address after a real movement")
        }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun equipmentSourceReplacementAndImmediateReturnCannotReviveItsGrant(helper: GameTestHelper) =
        GameTestPlayers.run(helper) { fixture ->
            val descriptor = equipmentSourceFixture
            val player = fixture.create()
            val menu = player.inventoryMenu
            player.enderChestInventory.setItem(0, ItemStack(Items.APPLE, 9))
            for ((source, cells, index) in listOf(Triple(CarriedLocations.playerOffhand(), player.inventory.offhand, 0),
                Triple(CarriedLocations.playerChest(), player.inventory.armor, 2))) {
                val stack = ItemStack(Items.CHEST_MINECART)
                cells[index] = stack
                val token = CarriedContainerAccess.open(player, source)
                check(token > 0, "a registered capability can borrow a native equipment source")
                val stock = carriedStockSnapshot(player).banks.single()
                check(stock.token == token && stock.items.isEmpty() && stock.extension?.let {
                    it.descriptor == descriptor && it.generation > 0 && it.slots.single().slot.item.count == 9
                } == true, "the ready bank observes its actual native Slot as an extension")
                cells[index] = stack.copy()
                cells[index] = stack
                check(CarriedContainerAccess.accesses(player).isEmpty(), "replacement revoked before the equivalent stack returned")
                check(player.inventoryMenu.carried.isEmpty && player.enderChestInventory.getItem(0).count == 9,
                    "equipment revocation did not touch the host cursor or the borrowed inventory")
                check(!CarriedContainerAccess.ready(player, token), "the withdrawn token cannot be reactivated")
                player.doCloseContainer()
                check(GameTestCarriedAccess.savedRestoreOnServer(player, index.toLong() + 1, menu.containerId).results.isEmpty(),
                    "an online source replacement cancelled saved intent as well as its real access")
            }
        }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun pendingNativeLoadBindsOnlySettledSourceBeforeTheLifecycleDeadline(helper: GameTestHelper) =
        GameTestPlayers.run(helper) { fixture ->
            val descriptor = equipmentSourceFixture
            for (case in 0..2) {
                val player = fixture.create()
                val marked = ItemStack(Items.CHEST_MINECART)
                player.inventory.setItem(9, marked)
                val oldToken = CarriedContainerAccess.open(player, DelayedEquipment.cell)
                check(oldToken > 0, "the physical fixture source was ready before its native archive was written")
                val archive = player.saveWithoutId(CompoundTag())
                DelayedEquipment.loading[player] = true
                player.load(archive)
                check(GameTestCarriedAccess.savedRestoreOnServer(player, 1).results.isEmpty() &&
                    CarriedContainerAccess.accesses(player).isEmpty(), "the pending address gives no grant before it settles")
                val duringLoad = player.saveWithoutId(CompoundTag()).getCompound("NeoForgeData")
                    .getCompound(CarriedContainerAccess.RESTORE_DATA_KEY)
                check(duringLoad.getList("sources", net.minecraft.nbt.Tag.TAG_COMPOUND.toInt()).size == 1,
                    "an intervening save must preserve the as-yet unbound native archive entry")
                if (case == 1) CarriedContainerAccess.completeNativeRestore(player)
                if (case == 2) player.inventory.getItem(9).set(DataComponents.CUSTOM_NAME, Component.literal("not equivalent"))
                DelayedEquipment.loading.remove(player)
                val result = GameTestCarriedAccess.savedRestoreOnServer(player, 2).results.singleOrNull()
                check(result != null && result.source == DelayedEquipment.cell && if (case == 0)
                    result.token > 0 && result.token != oldToken && result.descriptor == descriptor
                else result.token == 0L,
                    "readiness may bind once only before the deadline and only on full native equivalence, case=$case")
            }
        }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun liveExtensionComponentChangesRefreshEquivalenceButStockIdentityChangesEndIt(helper: GameTestHelper) =
        GameTestPlayers.run(helper) { fixture ->
            val descriptor = equipmentSourceFixture
            val player = fixture.create()
            val address = CarriedLocations.playerOffhand()
            val stack = ItemStack(Items.CHEST_MINECART)
            player.inventory.setItem(40, stack)
            val token = CarriedContainerAccess.open(player, address)
            check(token > 0, "the real native carrying cell was qualified")
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("upstream in-place update"))
            CarriedContainerAccess.check(player)
            check(CarriedContainerAccess.accesses(player).single().token == token, "an in-place display update does not replace the stock")
            player.load(player.saveWithoutId(CompoundTag()))
            val restored = GameTestCarriedAccess.savedRestoreOnServer(player, 1).results.single()
            check(restored.token > 0 && restored.token != token && restored.descriptor == descriptor &&
                GameTestCarriedAccess.batchReadyOnServer(player, 1, listOf(restored.token)),
                "a controlled load matches the last full durable snapshot, not the pre-update components")
            val current = player.inventory.getItem(40)
            current.set(DataComponents.REPAIR_COST, 1)
            CarriedContainerAccess.check(player)
            current.remove(DataComponents.REPAIR_COST)
            player.doCloseContainer()
            check(GameTestCarriedAccess.savedRestoreOnServer(player, 2).results.isEmpty(),
                "a different upstream stock identity cancels the intent even when the same stack later returns to its former data")
        }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nonzeroHostWireRoundTripsAndIllegalClicksCannotChangeRealStocksOrAuthority(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 8)))
            val chestEquipment = box(0 to ItemStack(Items.CARROT, 2))
            val offhand = box(0 to ItemStack(Items.APPLE, 4))
            player.inventory.setItem(38, chestEquipment)
            player.inventory.setItem(40, offhand)
            chest.setItem(0, ItemStack(Items.DIAMOND, 4))
            val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess(), ConnectionType.NEOFORGE)
            try {
                fun <T : Any> roundTrip(codec: StreamCodec<RegistryFriendlyByteBuf, T>, value: T): T {
                    buf.clear(); codec.encode(buf, value)
                    return codec.decode(buf).also { check(buf.readableBytes() == 0, "codec consumes its full nonzero-ID payload") }
                }
                val request = CarriedContainerPackets.Open(mainSource(9), 1, 7, host = GameTestCarriedAccess.host(player))
                val decodedOpen = roundTrip(CarriedContainerPackets.Open.CODEC, request)
                check(decodedOpen == request && decodedOpen.containerId == 7, "Open wire retains the real nonzero host ID")
                val accepted = GameTestCarriedAccess.openOnServer(player, decodedOpen)
                val decodedState = roundTrip(CarriedContainerPackets.State.CODEC, accepted)
                check(decodedState == accepted && decodedState.status == 0 && decodedState.containerId == 7 &&
                    decodedState.source == request.source && decodedState.token > 0,
                    "State wire retains the chest ID, accepted source, token and bank")
                check(GameTestCarriedAccess.readyOnServer(player, decodedState.token), "wire-accepted session becomes Ready")
                val stock = carriedStockSnapshot(player)
                val intent = CarriedInteractionPackets.Intent(7, stock.epoch, stock.revision, 1,
                    listOf(decodedState.token), 63, 1, ClickType.PICKUP, menu.stateId)
                val decodedIntent = roundTrip(CarriedInteractionPackets.Intent.CODEC, intent)
                val receipt = GameTestCarriedAccess.inventoryIntent(player, decodedIntent)
                check(decodedIntent == intent && receipt.status == 0 && receipt.sequence == 1L &&
                    menu.carried.count == 3 && item(menu, 63).count == 3 && receipt.stock.banks.single().items[0].count == 3,
                    "decoded nonzero-ID Intent reaches the production handler and returns a conserving right-pickup receipt")
                // Query NeoForge's initialized runtime registry, not a substitute handler
                // or static declaration. This is not a real connection-negotiation test.
                val removedWireIds = listOf("shulker_click", "shulker_restore", "container_batch_restore", "container_batch_state")
                    .map { ResourceLocation.fromNamespaceAndPath("latticeui", it) }
                check(NetworkRegistry.getCodec(CarriedInteractionPackets.Intent.TYPE.id(), ConnectionProtocol.PLAY, PacketFlow.SERVERBOUND) != null &&
                    removedWireIds.all { id -> listOf(PacketFlow.SERVERBOUND, PacketFlow.CLIENTBOUND).all {
                        NetworkRegistry.getCodec(id, ConnectionProtocol.PLAY, it) == null
                    } } && NetworkRegistry.getCodec(CarriedContainerPackets.SavedRestore.TYPE.id(), ConnectionProtocol.PLAY, PacketFlow.SERVERBOUND) != null &&
                    NetworkRegistry.getCodec(CarriedContainerPackets.BatchReady.TYPE.id(), ConnectionProtocol.PLAY, PacketFlow.SERVERBOUND) != null &&
                    NetworkRegistry.getCodec(CarriedContainerPackets.SavedState.TYPE.id(), ConnectionProtocol.PLAY, PacketFlow.CLIENTBOUND) != null,
                    "runtime registry retains current SavedRestore/SavedState/BatchReady and omits every retired wire ID in both directions")
                val before = menu.slots.map { it.item.copy() }
                val bankBefore = CarriedContainerAccess.externalSlots(menu).map { it.item.copy() }
                val cursor = menu.carried.copy()
                val neverExpanded = DynamicSlotTarget("latticeui:fixture", 1, "function/0")
                val illegal = listOf(0, 8, -1).map { intent.copy(containerId = it) } +
                    listOf(0L, stock.epoch + 1).map { intent.copy(epoch = it) } +
                    listOf(-1000, -998, -1, 90).map { intent.copy(slot = it) } + listOf(
                        intent.copy(tokens = emptyList()), intent.copy(tokens = listOf(0L)),
                        intent.copy(tokens = listOf(decodedState.token, decodedState.token)),
                        intent.copy(tokens = listOf(decodedState.token, Long.MAX_VALUE)),
                        intent.copy(button = 2), intent.copy(action = ClickType.SWAP, button = 9),
                        intent.copy(action = ClickType.THROW, button = 2), intent.copy(action = ClickType.CLONE),
                        intent.copy(slot = -999, dynamicTarget = neverExpanded),
                        intent.copy(slot = 0, action = ClickType.PICKUP_ALL, dynamicCollectionScope =
                            listOf(DynamicSlotGroupRef(neverExpanded.moduleType, neverExpanded.generation, listOf(neverExpanded.key)))),
                        intent.copy(slot = -999, action = ClickType.QUICK_MOVE, button = 0),
                        intent.copy(action = ClickType.QUICK_CRAFT, button = AbstractContainerMenu.getQuickcraftMask(3, 0)),
                        intent.copy(slot = -999, action = ClickType.QUICK_CRAFT, button = AbstractContainerMenu.getQuickcraftMask(1, 0)))
                for (invalid in illegal) {
                    val current = carriedStockSnapshot(player)
                    val decoded = roundTrip(CarriedInteractionPackets.Intent.CODEC, invalid.copy(revision = current.revision,
                        sequence = CarriedContainerAccess.controller(menu).lastIntentSequence + 1, nativeStateId = menu.stateId))
                    check(GameTestCarriedAccess.inventoryIntent(player, decoded).status != 0,
                        "wrong host, epoch, address, token set or action parameters are denied through the production Intent handler")
                }
                // Corrupt only the enum byte of a real encoded Intent. An unknown action
                // must fail the production decoder; it cannot reach an inventory handler.
                fun seekAction() {
                    buf.readVarInt(); buf.skipBytes(3 * Long.SIZE_BYTES)
                    repeat(buf.readVarInt()) { buf.readLong() } // Ready set
                    repeat(buf.readVarInt()) { buf.readLong() } // Carried collection scope
                    repeat(buf.readVarInt()) { buf.readLong() } // Separate material scope
                    buf.readVarInt(); buf.readVarInt()           // Address and button
                }
                buf.clear()
                CarriedInteractionPackets.Intent.CODEC.encode(buf, intent)
                seekAction()
                buf.setByte(buf.readerIndex(), ClickType.values().size)
                buf.readerIndex(0)
                check(runCatching { CarriedInteractionPackets.Intent.CODEC.decode(buf) }.exceptionOrNull() is IndexOutOfBoundsException,
                     "an unknown wire action is rejected by the actual Intent decoder")
                buf.clear()
                CarriedInteractionPackets.Intent.CODEC.encode(buf, intent.copy(slot = -999, dynamicTarget = neverExpanded))
                seekAction(); buf.readVarInt(); buf.readVarInt()
                check(buf.readBoolean(), "encoded dynamic target is present")
                buf.readUtf(ServerModuleSlots.MAX_KEY_LENGTH)
                buf.setLong(buf.readerIndex(), 0)
                buf.readerIndex(0)
                check(runCatching { CarriedInteractionPackets.Intent.CODEC.decode(buf) }.exceptionOrNull() is IllegalArgumentException,
                    "invalid semantic target generation is rejected by the actual Intent decoder")
                buf.clear()
                CarriedInteractionPackets.Intent.CODEC.encode(buf, intent)
                seekAction(); buf.readVarInt(); buf.readVarInt()
                check(!buf.readBoolean(), "encoded dynamic target is absent")
                buf.setByte(buf.readerIndex(), ServerModuleSlots.MAX_GROUPS + 1)
                buf.readerIndex(0)
                check(runCatching { CarriedInteractionPackets.Intent.CODEC.decode(buf) }.exceptionOrNull() is IllegalArgumentException,
                    "out-of-bounds dynamic collection scope is rejected before decoding entries")
                var requestId = 2L
                val unknown = SourceAddress(ResourceLocation.parse("latticeui_test:player_main"), 10)
                val badPositions = listOf(-1, 12, 36, 38, 40).map { SourceAddress(request.source.domain, it) }
                val invalidOpens = listOf(mainSource(10) to 0, mainSource(10) to 8) +
                    (listOf(unknown) + badPositions).map { it to 7 }
                for ((source, id) in invalidOpens) {
                    val invalid = roundTrip(CarriedContainerPackets.Open.CODEC,
                        CarriedContainerPackets.Open(source, requestId++, id, carriedStockSnapshot(player).epoch, request.host))
                    val denied = roundTrip(CarriedContainerPackets.State.CODEC, GameTestCarriedAccess.openOnServer(player, invalid))
                    check(invalid.source == source && denied.source == source && denied.status == (if (id == 7) 2 else 4),
                        "validly qualified bad source reaches source validation; wrong-ID Open is stale")
                    check(denied.token == 0L && denied.bankId == -1 && denied.epoch == 0L,
                        "failed Open echoes the complete request address, but cannot authorize")
                }
                check(before.indices.all { ItemStack.matches(before[it], menu.getSlot(it).item) } &&
                    bankBefore.indices.all { ItemStack.matches(bankBefore[it], CarriedContainerAccess.externalSlots(menu)[it].item) } &&
                    ItemStack.matches(cursor, menu.carried) && player.inventory.getItem(38) === chestEquipment &&
                    player.inventory.getItem(40) === offhand &&
                    CarriedContainerAccess.accesses(player).single().token == decodedState.token,
                    "all illegal wire/API intents leave every real chest/player/bank stack, source components, cursor and binding unchanged")
                val sibling = GameTestCarriedAccess.openOnServer(player, 10, requestId, 7)
                check(sibling.source == mainSource(10) && sibling.status == 0 &&
                    GameTestCarriedAccess.readyOnServer(player, sibling.token) &&
                    carriedStockSnapshot(player).banks.map { it.token }.toSet() == setOf(decodedState.token, sibling.token),
                    "an illegal domain naming the sibling's position never prevents a subsequent qualified Open")
            } finally { buf.release() }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun unownedModifiedChestRetainsVanillaSlotsWhileModifiedOwnedChestStaysGuarded(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val extra = SimpleContainer(1).apply { setItem(0, ItemStack(Items.DIAMOND, 4)) }
            val extraSlot = (menu as AbstractContainerMenu as MenuSlotAccess).`latticeui$addSlot`(Slot(extra, 0, 200, 18))
            check(!CarriedContainerAccess.ownsInteractions(menu) && menu.slots.size == 64, "pre-existing third-party Slot is genuinely Unmanaged before any Open")
            menu.clicked(extraSlot.index, 0, ClickType.PICKUP, player)
            check(extra.getItem(0).isEmpty && menu.carried.`is`(Items.DIAMOND) && menu.carried.count == 4,
                "Unmanaged native pickup from an ordinary pre-existing third-party Slot is never intercepted")
            menu.clicked(1, 0, ClickType.PICKUP, player)
            menu.clicked(1, 0, ClickType.PICKUP, player)
            menu.clicked(extraSlot.index, 1, ClickType.PICKUP, player)
            check(extra.getItem(0).count == 1 && menu.carried.count == 3 && chest.getItem(1).isEmpty,
                "vanilla native clicks use the same cursor for chest pickup and single-item placement into the ordinary appended slot")
            menu.clicked(extraSlot.index, 0, ClickType.PICKUP, player)
            check(extra.getItem(0).count == 4 && menu.carried.isEmpty && CarriedContainerAccess.accesses(player).isEmpty() &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6,
                "Unmanaged native transfers conserve four diamonds and leave carried source untouched")
            val accepted = GameTestCarriedAccess.openOnServer(player, 9, 1, 7)
            check(accepted.token > 0L && accepted.status == 0, "generic takeover accepts the entire original 64-Slot topology")
            GameTestCarriedAccess.closeOnServer(player, accepted.token)
            menu.clicked(extraSlot.index, 0, ClickType.PICKUP, player)
            check(menu.carried.isEmpty && extra.getItem(0).count == 4 && CarriedContainerAccess.ownsInteractions(menu),
                "last pending Close retains this stage's Managed native gate")
            check(GameTestCarriedAccess.intent(player, emptyList(), extraSlot.index, 0, ClickType.PICKUP, 7) && menu.carried.count == 4,
                "empty-token Managed Intent operates the same original third-party Slot")
        }
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            chest.setItem(0, ItemStack(Items.STONE, 3))
            val capture = Capture(); menu.setSynchronizer(capture)
            val opened = open(player)
            val extra = SimpleContainer(1).apply { setItem(0, ItemStack(Items.GOLD_INGOT, 2)) }
            val extraSlot = (menu as AbstractContainerMenu as MenuSlotAccess).`latticeui$addSlot`(Slot(extra, 0, 200, 18))
            menu.clicked(0, 0, ClickType.PICKUP, player)
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.isEmpty && chest.getItem(0).count == 3 &&
                CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "a modified already-owned host revokes its source and fails closed even for a native-target unversioned click")
            menu.clicked(extraSlot.index, 0, ClickType.PICKUP, player)
            GameTestCarriedAccess.closeOnServer(player, opened.token)
            menu.clicked(extraSlot.index, 0, ClickType.PICKUP, player)
            check(extra.getItem(0).count == 2 && menu.carried.isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 6 &&
                !GameTestCarriedAccess.readyOnServer(player, opened.token),
                "confirmed owned banks remain guarded after revocation/Close even when the later slot table is malformed")
            menu.broadcastFullState()
            check(capture.snapshots.last().second.size == 64 && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "rejection resynchronizes only the already confirmed table, never an unknown extra slot or revoked bank contents")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun compoundNativeSourcePickupDestinationAndOptionalReturnSurviveDeferredClose(helper: GameTestHelper) {
        // Server intent sequence only: actual touchscreen callback routing/gating still
        // requires the client regression and human acceptance, not this GameTest.
        for (returnSource in listOf(false, true)) withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 6)))
            val opened = open(player)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, opened.token, 64, 0, ClickType.PICKUP)
            val committed = player.inventory.getItem(9).copy()
            // An identical full one-item shulker stack cannot accept another shulker;
            // vanilla must retain the cursor for the optional return-to-source intent.
            if (returnSource) chest.setItem(0, committed.copy())
            click(player, opened.token, 27, 0, ClickType.PICKUP)
            check(CarriedContainerAccess.accesses(player).isEmpty() && player.inventory.getItem(9).isEmpty &&
                ItemStack.matches(menu.carried, committed) && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "tokened source pickup first revokes its bank, then transfers the committed source into the native host cursor")
            check(GameTestCarriedAccess.intent(player, emptyList(), 0, 0, ClickType.PICKUP, 7), "managed compound destination")
            if (returnSource) {
                check(ItemStack.matches(menu.carried, committed) && ItemStack.matches(chest.getItem(0), committed),
                    "full identical native destination retains the source on the same cursor without modifying either stack")
                check(GameTestCarriedAccess.intent(player, emptyList(), 27, 0, ClickType.PICKUP, 7), "managed compound return source")
            }
            val beforeClose = menu.slots.map { it.item.copy() }
            GameTestCarriedAccess.closeOnServer(player, opened.token, returnSource)
            check(menu.carried.isEmpty && player.inventoryMenu.carried.isEmpty &&
                beforeClose.indices.all { ItemStack.matches(beforeClose[it], menu.getSlot(it).item) } &&
                ItemStack.matches(chest.getItem(0), committed) &&
                (if (returnSource) ItemStack.matches(player.inventory.getItem(9), committed) else player.inventory.getItem(9).isEmpty) &&
                CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "Close after the native compound callback preserves exactly one transferred source or both pre-existing sources, with no cursor duplication/loss")
            check(CarriedContainerAccess.accesses(player).isEmpty() &&
                !GameTestCarriedAccess.readyOnServer(player, opened.token) &&
                !GameTestCarriedAccess.intent(player, listOf(opened.token), 63, 0, ClickType.PICKUP, 7),
                "even returning the same source and a delayed restore-requesting Close cannot revive the old transient authority")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun sameSourceOverlayWritesPreserveBackpackOrderAndRestoreLatestRealContentsWithOneBatchSync(helper: GameTestHelper) {
        withChest(helper) { player, menu, chest ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            player.inventory.setItem(11, ItemStack(Items.EMERALD, 2))
            val backpack = rememberBackpack(player, menu, 9, 10)
            val overlay = open(player, requestId = 3)
            click(player, overlay.token, 63, 1, ClickType.PICKUP)
            check(menu.carried.count == 3 && item(menu, 63).count == 3, "overlay uses the real chest cursor to take half of A's apples")
            click(player, overlay.token, 0, 0, ClickType.PICKUP)
            click(player, overlay.token, 0, 0, ClickType.PICKUP)
            click(player, overlay.token, 64, 0, ClickType.PICKUP)
            click(player, overlay.token, 29, 0, ClickType.PICKUP)
            click(player, overlay.token, 65, 0, ClickType.PICKUP)
            check(menu.carried.isEmpty && chest.isEmpty && player.inventory.getItem(11).isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.let {
                    it.getStackInSlot(0).count == 3 && it.getStackInSlot(1).count == 3 && it.getStackInSlot(2).count == 2
                }, "repeated authorized writes commit six apples and two real emeralds into the current source, never a cursor/storage copy")
            player.closeContainer()
            val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.snapshots.clear(); capture.cursors.clear()
            val restored = GameTestCarriedAccess.savedRestoreOnServer(player, 4)
            check(restored.results.map { it.source } == listOf(9, 10).map(::mainSource) && restored.results.all { it.status == 0 && it.token > 0 },
                "same-source overlay open/write/host close preserves A then unaffected B in their original backpack order")
            val tokens = restored.results.map { it.token }
            check(tokens.none { it == overlay.token || it in backpack.map { old -> old.token } } && capture.snapshots.isEmpty(),
                "backpack restore reserves new pending tokens without an intermediate full snapshot")
            check(GameTestCarriedAccess.batchReadyOnServer(player, 4, tokens) &&
                capture.snapshots.size == 1 && capture.snapshots.single().first == 0 &&
                capture.snapshots.single().second.size == 46 && GameTestCarriedAccess.stockItem(player, 46).count == 3 && GameTestCarriedAccess.stockItem(player, 47).count == 3 &&
                GameTestCarriedAccess.stockItem(player, 48).`is`(Items.EMERALD) && GameTestCarriedAccess.stockItem(player, 48).count == 2 &&
                GameTestCarriedAccess.stockItem(player, 73).`is`(Items.CARROT) && GameTestCarriedAccess.stockItem(player, 73).count == 7 &&
                capture.cursors.single().isEmpty && player.inventoryMenu.carried.isEmpty,
                "one inventory batch Ready reads and synchronizes latest real A/B contents, not the old six-apple snapshot")
            check(!GameTestCarriedAccess.intent(player, backpack.map { it.token }, 46, 0, ClickType.PICKUP) &&
                !GameTestCarriedAccess.readyOnServer(player, overlay.token),
                "old backpack and overlay authority cannot regain access after restore")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun endingOverlayPreservesOnlyExistingEligibleBackpackIntentIncludingPendingClose(helper: GameTestHelper) {
        for (path in 0..3) withChest(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            val backpack = if (path == 1) emptyList() else rememberBackpack(player, menu, 9, 10)
            if (path == 2) backpack.first().let {
                GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(it.token, false, it.containerId, it.epoch))
            }
            val overlay = GameTestCarriedAccess.openOnServer(player, 9, 3, 7)
            check(overlay.token > 0, "transient access accepts the directly carried source whether or not it has backpack history")
            if (path != 3) {
                check(GameTestCarriedAccess.readyOnServer(player, overlay.token), "transient access Ready")
                menu.carried = ItemStack(Items.EMERALD, 2)
                click(player, overlay.token, 64, 0, ClickType.PICKUP)
            }
            GameTestCarriedAccess.closeOnServer(player, overlay.token, false)
            GameTestCarriedAccess.closeOnServer(player, overlay.token, false)
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.isEmpty &&
                !GameTestCarriedAccess.readyOnServer(player, overlay.token),
                "V-equivalent transient Close, its replay and pending late Ready do not retain overlay authority")
            player.closeContainer()
            val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.snapshots.clear()
            val saved = GameTestCarriedAccess.savedRestoreOnServer(player, 4)
            val expectedSources = when (path) { 1 -> emptyList(); 2 -> listOf(10); else -> listOf(9, 10) }
            check(saved.results.map { it.source } == expectedSources.map(::mainSource) && saved.results.all { it.status == 0 },
                "ending an overlay preserves eligible history, creates no overlay-only history, and cannot revive explicitly cancelled backpack A")
            if (saved.results.isNotEmpty()) {
                check(GameTestCarriedAccess.batchReadyOnServer(player, 4, saved.results.map { it.token }) &&
                    capture.snapshots.size == 1 && player.inventoryMenu.carried.isEmpty,
                    "surviving backpack intentions still use one fresh batch synchronization")
                if (path == 0) check(item(player.inventoryMenu, 47).`is`(Items.EMERALD) && item(player.inventoryMenu, 47).count == 2,
                    "existing backpack A reopens with its latest overlay write after explicit overlay end")
                if (path == 3) check(item(player.inventoryMenu, 46).count == 6 && item(player.inventoryMenu, 47).isEmpty,
                    "closing a pending overlay leaves the original six-apple source and backpack intent unchanged")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun movingOrReplacingOverlaySourceCancelsBackpackIntentEvenAfterMoveBackAndImmediateReopen(helper: GameTestHelper) {
        for (action in 0..4) withChest(helper) { player, menu, chest ->
            val sourceIndex = if (action == 2) 0 else 9
            player.inventory.setItem(sourceIndex, box(0 to ItemStack(Items.CARROT, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.APPLE, 7)))
            val backpack = rememberBackpack(player, menu, sourceIndex, 10)
            val overlay = open(player, sourceIndex, 3)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, overlay.token, 64, 0, ClickType.PICKUP)
            val committed = player.inventory.getItem(sourceIndex).copy()
            val nativeSourceSlot = if (action == 2) 54 else 27
            when (action) {
                0 -> {
                    click(player, overlay.token, nativeSourceSlot, 0, ClickType.PICKUP)
                    check(GameTestCarriedAccess.intent(player, emptyList(), nativeSourceSlot, 0, ClickType.PICKUP, 7), "managed return source")
                }
                1 -> {
                    click(player, overlay.token, nativeSourceSlot, 0, ClickType.QUICK_MOVE)
                    check(GameTestCarriedAccess.intent(player, emptyList(), 0, 0, ClickType.PICKUP, 7), "managed native pickup moved source")
                    check(GameTestCarriedAccess.intent(player, emptyList(), nativeSourceSlot, 0, ClickType.PICKUP, 7), "managed source return")
                }
                2 -> {
                    chest.setItem(1, ItemStack(Items.STONE, 3))
                    click(player, overlay.token, 1, 0, ClickType.SWAP)
                    check(GameTestCarriedAccess.intent(player, emptyList(), 1, 0, ClickType.PICKUP, 7), "managed source pickup")
                    check(GameTestCarriedAccess.intent(player, emptyList(), nativeSourceSlot, 0, ClickType.PICKUP, 7), "managed source return")
                    check(GameTestCarriedAccess.intent(player, emptyList(), 2, 0, ClickType.PICKUP, 7), "managed native placement")
                }
                3 -> {
                    click(player, overlay.token, nativeSourceSlot, 1, ClickType.THROW)
                    val dropped = helper.level.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(4.0)) {
                        ItemStack.matches(it.item, committed)
                    }.single()
                    val pickedUp = dropped.item.copy(); dropped.discard()
                    player.inventory.setItem(sourceIndex, pickedUp)
                }
                else -> player.inventory.setItem(sourceIndex, player.inventory.getItem(sourceIndex).copy())
            }
            check(CarriedContainerAccess.accesses(player).isEmpty() && menu.carried.isEmpty &&
                ItemStack.matches(player.inventory.getItem(sourceIndex), committed),
                "native source pickup/Shift/number/throw or same-data replacement conserves committed content but revokes old access before move-back")
            val reopened = open(player, sourceIndex, 4)
            menu.carried = ItemStack(Items.DIAMOND, 2)
            click(player, reopened.token, 65, 0, ClickType.PICKUP)
            GameTestCarriedAccess.closeOnServer(player, reopened.token)
            GameTestCarriedAccess.closeOnServer(player, overlay.token)
            player.closeContainer()
            val saved = GameTestCarriedAccess.savedRestoreOnServer(player, 5)
            check(saved.results.map { it.source } == listOf(mainSource(10)) && saved.results.single().status == 0 &&
                !GameTestCarriedAccess.intent(player, backpack.map { it.token }, 46, 0, ClickType.PICKUP),
                "move-back and an immediate overlay reopen/write cannot resurrect cancelled A; unaffected B keeps its backpack intent")
            check(GameTestCarriedAccess.batchReadyOnServer(player, 5, saved.results.map { it.token }) &&
                item(player.inventoryMenu, 46).count == 7 && player.inventory.getItem(sourceIndex).get(DataComponents.CONTAINER)!!.let {
                    it.getStackInSlot(0).count == 6 && it.getStackInSlot(1).count == 2 && it.getStackInSlot(2).count == 2
                }, "latest real A remains carried but only B is auto-restored; no old stock is written back")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun externalSourceChangesAndDisabledAccessCannotBePromotedIntoRefreshedBackpackHistory(helper: GameTestHelper) {
        for (path in 0..3) withChest(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            rememberBackpack(player, menu, 9, 10)
            val overlay = open(player, requestId = 3)
            val source = player.inventory.getItem(9)
            val enabled = CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
            try {
                when (path) {
                    0 -> source.set(DataComponents.CONTAINER, box(0 to ItemStack(Items.CARROT, 24)).get(DataComponents.CONTAINER)!!)
                    1 -> { source.grow(1); source.shrink(1) }
                    2 -> { CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(false); CarriedContainerAccess.check(player) }
                    else -> source.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putInt("external", 42) }))
                }
                if (path == 3) {
                    menu.carried = ItemStack(Items.DIAMOND, 2)
                    click(player, overlay.token, 64, 0, ClickType.PICKUP)
                    check(menu.carried.isEmpty && source.get(DataComponents.CUSTOM_DATA)!!.copyTag().getInt("external") == 42,
                        "a legal overlay write may retain current metadata but must not refresh history whose full pre-write source data no longer matches")
                } else check(!GameTestCarriedAccess.intent(player, listOf(overlay.token), 64, 0, ClickType.PICKUP, 7) && menu.carried.isEmpty,
                    "external contents, transient source count changes and capability disable revoke old write authority before any bank operation")
            } finally { CarriedContainerConfig.SHULKER_ACCESS_ENABLED.set(enabled) }
            GameTestCarriedAccess.closeOnServer(player, overlay.token)
            val explicit = open(player, requestId = 4)
            menu.carried = ItemStack(Items.EMERALD)
            click(player, explicit.token, 65, 0, ClickType.PICKUP)
            GameTestCarriedAccess.closeOnServer(player, explicit.token)
            player.closeContainer()
            val saved = GameTestCarriedAccess.savedRestoreOnServer(player, 5)
            check(saved.results.map { it.source } == if (path == 2) emptyList() else listOf(mainSource(10)),
                "re-enabling/reopening and legal writes cannot reconstruct cancelled or externally mismatched A history; disable also cancels B of the same kind")
            check(source.get(DataComponents.CONTAINER)!!.getStackInSlot(2).count == 1 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 7,
                "new real overlay content and unaffected physical B stock survive without restoring any old snapshot")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun pendingReopenLateAndForeignOperationsCannotLoseOrCrossRefreshExistingBackpackIntent(helper: GameTestHelper) {
        withChest(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(0 to ItemStack(Items.APPLE, 6)))
            val backpack = rememberBackpack(player, menu, 9).single()
            val overlay = open(player, requestId = 3)
            click(player, overlay.token, 63, 1, ClickType.PICKUP)
            click(player, overlay.token, 64, 0, ClickType.PICKUP)
            GameTestCarriedAccess.closeOnServer(player, overlay.token)
            val pending = GameTestCarriedAccess.openOnServer(player, 9, 4, 7)
            check(pending.token > 0 && CarriedContainerAccess.accesses(player).single().ready == false,
                "a second transient open can be pending while the old backpack intent retains already committed contents")
            withChest(helper) { other, otherMenu, _ ->
                other.inventory.setItem(9, box(0 to ItemStack(Items.CARROT, 8)))
                val otherBackpack = rememberBackpack(other, otherMenu, 9).single()
                val otherOverlay = open(other, requestId = 3)
                check(!GameTestCarriedAccess.readyOnServer(other, pending.token) &&
                    !GameTestCarriedAccess.intent(other, listOf(overlay.token), 63, 0, ClickType.PICKUP, 7) &&
                    !GameTestCarriedAccess.intent(player, listOf(otherOverlay.token), 63, 0, ClickType.PICKUP, 7),
                    "foreign tokens cannot confirm or mutate either exact player's transient access")
                GameTestCarriedAccess.closeOnServer(other, backpack.token)
                GameTestCarriedAccess.closeOnServer(player, otherBackpack.token)
                otherMenu.carried = ItemStack(Items.DIAMOND, 2)
                click(other, otherOverlay.token, 64, 0, ClickType.PICKUP)
                GameTestCarriedAccess.closeOnServer(player, pending.token)
                check(!GameTestCarriedAccess.intent(player, listOf(overlay.token), 63, 0, ClickType.PICKUP, 7) &&
                    !GameTestCarriedAccess.readyOnServer(player, pending.token) && menu.carried.isEmpty,
                    "pending Close and delayed earlier writes/Ready do not revive or corrupt the retained source")
                player.closeContainer()
                val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.snapshots.clear()
                val saved = GameTestCarriedAccess.savedRestoreOnServer(player, 5)
                check(saved.results.map { it.source } == listOf(mainSource(9)) && saved.results.single().token != backpack.token &&
                    GameTestCarriedAccess.batchReadyOnServer(player, 5, saved.results.map { it.token }) &&
                    capture.snapshots.size == 1 && item(player.inventoryMenu, 46).`is`(Items.APPLE) &&
                    item(player.inventoryMenu, 46).count == 3 && item(player.inventoryMenu, 47).`is`(Items.APPLE) &&
                    item(player.inventoryMenu, 47).count == 3,
                    "foreign Close/write and pending reopen leave owner's original intent and latest two three-apple stacks intact")
                other.closeContainer()
                val otherSaved = GameTestCarriedAccess.savedRestoreOnServer(other, 4)
                check(otherSaved.results.map { it.source } == listOf(mainSource(9)) &&
                    GameTestCarriedAccess.batchReadyOnServer(other, 4, otherSaved.results.map { it.token }) &&
                    item(other.inventoryMenu, 46).count == 8 && item(other.inventoryMenu, 47).`is`(Items.DIAMOND) &&
                    item(other.inventoryMenu, 47).count == 2 && other.inventoryMenu.carried.isEmpty,
                    "other player refreshes only its own eight-carrot/two-diamond source and backpack record")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun nativeArchiveReloadRetainsUpdatedOverlayExpectedDataAndOriginalBackpackOrderWithoutOldAuthority(helper: GameTestHelper) {
        withChest(helper) { player, menu, _ ->
            val source = box(0 to ItemStack(Items.APPLE, 6)).apply {
                set(DataComponents.CUSTOM_NAME, Component.literal("remembered A"))
                set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putInt("marker", 17) }))
            }
            player.inventory.setItem(9, source)
            player.inventory.setItem(10, box(0 to ItemStack(Items.CARROT, 7)))
            val backpack = rememberBackpack(player, menu, 9, 10)
            val overlay = open(player, requestId = 3)
            click(player, overlay.token, 63, 1, ClickType.PICKUP)
            click(player, overlay.token, 64, 0, ClickType.PICKUP)
            menu.carried = ItemStack(Items.EMERALD, 2)
            click(player, overlay.token, 65, 0, ClickType.PICKUP)
            check(menu.carried.isEmpty, "all native cursor stock is committed before the real player archive is saved")
            // Actual controlled native Entity save/load, including Inventory and NeoForgeData;
            // never call a private restore serializer or install an old inventory snapshot in a bank.
            val archive = player.saveWithoutId(CompoundTag())
            player.closeContainer()
            player.load(archive)
            val reloaded = player.inventory.getItem(9)
            check(reloaded !== source && reloaded.get(DataComponents.CUSTOM_NAME)!!.string == "remembered A" &&
                reloaded.get(DataComponents.CUSTOM_DATA)!!.copyTag().getInt("marker") == 17 &&
                reloaded.get(DataComponents.CONTAINER)!!.let {
                    it.getStackInSlot(0).count == 3 && it.getStackInSlot(1).count == 3 && it.getStackInSlot(2).count == 2
                } && player.inventoryMenu.carried.isEmpty,
                "native reload creates a new equivalent original-slot source with literal latest contents and full preserved name/custom data, but no cursor copy")
            val capture = Capture(); player.inventoryMenu.setSynchronizer(capture); capture.snapshots.clear(); capture.cursors.clear()
            val saved = GameTestCarriedAccess.savedRestoreOnServer(player, 4)
            check(saved.results.map { it.source } == listOf(9, 10).map(::mainSource) && saved.results.all { it.status == 0 && it.token > 0 } &&
                saved.results.none { it.token == overlay.token || it.token in backpack.map { old -> old.token } } && capture.snapshots.isEmpty(),
                "updated full native expected-source records survive reload in original A/B order and issue only new pending authority")
            check(GameTestCarriedAccess.batchReadyOnServer(player, 4, saved.results.map { it.token }) &&
                capture.snapshots.size == 1 && capture.cursors.single().isEmpty &&
                item(player.inventoryMenu, 46).count == 3 && item(player.inventoryMenu, 47).count == 3 &&
                item(player.inventoryMenu, 48).`is`(Items.EMERALD) && item(player.inventoryMenu, 48).count == 2 &&
                item(player.inventoryMenu, 73).`is`(Items.CARROT) && item(player.inventoryMenu, 73).count == 7 &&
                !GameTestCarriedAccess.intent(player, backpack.map { it.token }, 46, 0, ClickType.PICKUP) &&
                !GameTestCarriedAccess.readyOnServer(player, overlay.token),
                "one batch sync reads the latest native reload inventory; old tokens cannot write back or reactivate archived access")
        }
        helper.succeed()
    }
}

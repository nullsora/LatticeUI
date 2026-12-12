package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.gametest.GameTestCarriedAccess.box
import com.nullsora.latticeui.gametest.GameTestPlayers.Companion.withPlayer
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import io.netty.buffer.Unpooled
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.SimpleContainer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object CollectionScopeGameTests {
    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun emptyCollectionScopeCollectsOnlyNativeStockWithCompleteAuthority(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            player.inventory.setItem(9, box(26 to ItemStack(Items.APPLE, 5)))
            player.inventory.setItem(10, box(7))
            player.inventory.setItem(12, ItemStack(Items.APPLE, 3))
            val first = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val second = GameTestCarriedAccess.openReadyOnServer(player, 10, 2)
            menu.carried = ItemStack(Items.APPLE, 40)
            val nativeFulls = mutableListOf<Int>()
            menu.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                    nativeFulls += carried.count
                }
                override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, stack: ItemStack) {}
                override fun sendCarriedChange(menu: AbstractContainerMenu, stack: ItemStack) {}
                override fun sendDataChange(menu: AbstractContainerMenu, index: Int, value: Int) {}
            })
            nativeFulls.clear()
            val stock = carriedStockSnapshot(player)
            val receipt = GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(menu.containerId,
                stock.epoch, stock.revision, 1, listOf(first.token, second.token), 13, 0, ClickType.PICKUP_ALL, menu.stateId))

            check(receipt.status == 0 && receipt.sequence == 1L && receipt.nativeStateId == menu.stateId &&
                receipt.stock.epoch == stock.epoch && receipt.stock.revision > stock.revision && receipt.stock.owner == player.uuid,
                "native-only collection returns the successful associated receipt")
            check(menu.carried.count == 43 && player.inventory.getItem(12).isEmpty &&
                nativeFulls == listOf(43) && ItemStack.matches(receipt.stock.cursor, menu.carried),
                "only 3 native apples enter the one real cursor and its associated native full")
            check(receipt.stock.banks.map { it.token } == listOf(first.token, second.token) &&
                receipt.stock.banks[0].items[26].count == 5 && receipt.stock.banks[1].items[0].count == 7 &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)?.getStackInSlot(26)?.count == 5 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 7,
                "both accesses stay authorized and neither excluded real source is changed")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun aHeldStackCanMoveBetweenRealBanksBeforeEndingOnlyItsSourcePage(helper: GameTestHelper) {
        for (sharedOverlay in listOf(false, true)) withPlayer(helper) { player ->
            if (sharedOverlay) player.containerMenu = ChestMenu.threeRows(17, player.inventory, SimpleContainer(27))
            val menu = player.containerMenu
            val originalSlots = menu.slots.toList()
            player.inventory.setItem(9, box(7))
            player.inventory.setItem(10, box(5))
            val source = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val target = GameTestCarriedAccess.openReadyOnServer(player, 10, 2)
            val fifo = GameTestCarriedAccess.Fifo(player)
            fifo.submit(source.firstSlot, 0, ClickType.PICKUP)
            val taken = fifo.acknowledge()
            check(taken.status == 0 && taken.stock.cursor.count == 7 && menu.carried.count == 7,
                "the first bank puts its stack in the original Menu's cursor")
            // Switching the displayed page has no server command or new access. The next
            // ordinary pickup uses the second bank's existing real slot address.
            fifo.submit(target.firstSlot, 0, ClickType.PICKUP)
            val placed = fifo.acknowledge()
            check(placed.status == 0 && placed.stock.cursor.isEmpty && menu.carried.isEmpty &&
                placed.stock.banks.map { it.token } == listOf(source.token, target.token) &&
                placed.stock.banks.sumOf { it.items[0].count } == 12 &&
                placed.stock.banks.single { it.token == target.token }.items[0].count == 12,
                "one cursor and two original bank tokens conserve all 12 items")
            GameTestCarriedAccess.closeOnServer(player, source.token)
            check(carriedStockSnapshot(player).banks.single().token == target.token &&
                CarriedContainerAccess.interactionSlot(menu, source.firstSlot) == null &&
                menu.slots == originalSlots && menu.carried.isEmpty &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 12,
                "ending the source page leaves the sibling bank and original menu intact")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun queuedCollectionKeepsItsOwnScopeWhileEarlierNativeSwapRetiresAnAccess(helper: GameTestHelper) {
        for (scopeIncludesRetired in listOf(false, true)) withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            player.inventory.setItem(9, box(26 to ItemStack(Items.APPLE, 5)))
            player.inventory.setItem(10, box(7))
            player.inventory.setItem(11, box(8))
            player.inventory.setItem(12, ItemStack(Items.APPLE, 3))
            val selected = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val retired = GameTestCarriedAccess.openReadyOnServer(player, 10, 2)
            val background = GameTestCarriedAccess.openReadyOnServer(player, 11, 3)
            menu.carried = ItemStack(Items.APPLE, 40)
            val fifo = GameTestCarriedAccess.Fifo(player)
            fifo.submit(10, 0, ClickType.SWAP) { error("Ordinary click must not capture a collection scope") }
            check(fifo.receipts.single().status == 0 && player.inventory.getItem(10).isEmpty &&
                fifo.stock.banks.any { it.token == retired.token }, "the real swap retires one access before its delayed receipt")

            val selectedTokens = mutableListOf(selected.token).apply { if (scopeIncludesRetired) add(retired.token) }
            fifo.submit(13, 0, ClickType.PICKUP_ALL) { selectedTokens }
            selectedTokens.clear()
            selectedTokens += background.token
            check(fifo.receipts.size == 1, "collection waits behind the swap receipt")
            fifo.acknowledge()
            val collected = fifo.acknowledge()
            check(collected.status == (if (scopeIncludesRetired) 4 else 0) && collected.sequence == 2L && collected.nativeStateId == menu.stateId &&
                collected.stock.banks.map { it.token } == listOf(selected.token, background.token) && !fifo.session.busy,
                "queued native click adjusts its full ready context, but rejects a retired token in its captured scope")
            val expected = if (scopeIncludesRetired) Triple(40, 3, 5) else Triple(48, 0, 0)
            check(Triple(menu.carried.count, player.inventory.getItem(12).count, collected.stock.banks[0].items[26].count) == expected &&
                collected.stock.banks[1].items[0].count == 8 &&
                player.inventory.getItem(0).get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 7,
                "the valid snapshot collects all ordinary slots of the captured page; a stale snapshot cannot collect even partially")

            fifo.submit(13, 0, ClickType.PICKUP_ALL) { selectedTokens }
            val next = fifo.acknowledge()
            check(next.status == 0 && next.sequence == 3L && menu.carried.count == (if (scopeIncludesRetired) 51 else 56) &&
                next.stock.banks[1].items[0].isEmpty, "a new action captures the changed selection")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun malformedCollectionScopesDoNotChangeStockOrBroadenToReadyBanks(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val player = fixture.create()
        val other = fixture.create()
        val menu = player.inventoryMenu
        player.inventory.setItem(9, box(5))
        player.inventory.setItem(10, box(7))
        player.inventory.setItem(11, box(8))
        player.inventory.setItem(12, ItemStack(Items.APPLE, 3))
        other.inventory.setItem(9, box(4))
        val retired = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
        val sibling = GameTestCarriedAccess.openReadyOnServer(player, 10, 2)
        GameTestCarriedAccess.closeOnServer(player, retired.token)
        val replacement = GameTestCarriedAccess.openReadyOnServer(player, 11, 3)
        val pending = GameTestCarriedAccess.openOnServer(player, 9, 4)
        val foreign = GameTestCarriedAccess.openReadyOnServer(other, 9, 1)
        check(replacement.bankId == retired.bankId && pending.status == 0 && pending.token > 0,
            "exercise both reused logical addresses and a real reserved, unacknowledged access")
        menu.carried = ItemStack(Items.APPLE, 40)
        val ready = listOf(sibling.token, replacement.token)
        var sequence = 0L
        fun request(scope: List<Long>, tokens: List<Long> = ready, type: ClickType = ClickType.PICKUP_ALL): CarriedInteractionPackets.Intent {
            val stock = carriedStockSnapshot(player)
            return CarriedInteractionPackets.Intent(menu.containerId, stock.epoch, stock.revision, ++sequence,
                tokens, 13, 0, type, menu.stateId, collectionScope = scope)
        }
        val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), player.registryAccess())
        try {
            val codec = CarriedInteractionPackets.Intent.CODEC
            fun roundTrip(intent: CarriedInteractionPackets.Intent): CarriedInteractionPackets.Intent {
                buf.clear()
                codec.encode(buf, intent)
                return codec.decode(buf).also { check(it == intent && !buf.isReadable, "codec preserves both independent token lists") }
            }
            fun denied(intent: CarriedInteractionPackets.Intent) {
                val receipt = GameTestCarriedAccess.inventoryIntent(player, intent)
                check(receipt.status == 4 && receipt.sequence == intent.sequence && receipt.nativeStateId == menu.stateId &&
                    receipt.stock.banks.map { it.token }.toSet() == ready.toSet() && receipt.stock.cursor.count == 40 &&
                    menu.carried.count == 40 && player.inventory.getItem(12).count == 3 &&
                    player.inventory.getItem(10).get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 7 &&
                    player.inventory.getItem(11).get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 8,
                    "invalid scope/context is consumed and corrected without changing any real inventory: $intent")
            }
            for (invalid in listOf(retired.token, pending.token, foreign.token, 0L, -1L, Long.MAX_VALUE, sibling.token)) {
                denied(roundTrip(request(listOf(sibling.token, invalid))))
            }
            denied(roundTrip(request(listOf(sibling.token), tokens = listOf(sibling.token))))
            denied(roundTrip(request(listOf(sibling.token), type = ClickType.PICKUP)))
            val oversize = request(List(MAX_CARRIED_BANKS + 1) { sibling.token })
            buf.clear()
            check(runCatching { codec.encode(buf, oversize) }.exceptionOrNull() is IllegalArgumentException,
                "wire encoder refuses oversize scopes")
            // The bounded scope count follows the ready-context token list, before any scope entries.
            buf.clear()
            val empty = oversize.copy(collectionScope = emptyList())
            codec.encode(buf, empty)
            val scopeCountOffset = 1 + 3 * Long.SIZE_BYTES + 1 + ready.size * Long.SIZE_BYTES
            buf.setByte(scopeCountOffset, MAX_CARRIED_BANKS + 1)
            check(runCatching { codec.decode(buf) }.exceptionOrNull() is IllegalArgumentException,
                "wire decoder rejects an oversize scope before reading its entries")
            denied(oversize)

            val collected = GameTestCarriedAccess.inventoryIntent(player, roundTrip(request(listOf(sibling.token))))
            check(collected.status == 0 && menu.carried.count == 50 &&
                collected.stock.banks.single { it.token == sibling.token }.items[0].isEmpty &&
                collected.stock.banks.single { it.token == replacement.token }.items[0].count == 8 &&
                other.inventory.getItem(9).get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 4,
                "a later valid scoped action works, leaving the excluded fresh bank and foreign stock untouched")

            val shifted = GameTestCarriedAccess.inventoryIntent(player, roundTrip(request(emptyList(), type = ClickType.QUICK_MOVE)
                .copy(slot = replacement.firstSlot)))
            check(shifted.status == 0 && menu.carried.count == 50 &&
                shifted.stock.banks.single { it.token == replacement.token }.items[0].isEmpty &&
                (0 until Inventory.INVENTORY_SIZE).sumOf { player.inventory.getItem(it).let { item -> if (item.`is`(Items.APPLE)) item.count else 0 } } == 8,
                "non-collection bank Shift still sends stock only to the player's actual inventory")
        } finally {
            buf.release()
        }
    }

    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }
}

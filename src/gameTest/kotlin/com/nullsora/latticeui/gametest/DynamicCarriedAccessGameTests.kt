package com.nullsora.latticeui.gametest



import com.nullsora.latticeui.gametest.GameTestPlayers.Companion.withPlayer
import com.nullsora.latticeui.gametest.GameTestCarriedAccess.host
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets
import com.nullsora.latticeui.server.actions.CarriedRequests
import com.nullsora.latticeui.server.actions.HostInventoryActions
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain as mainSource
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.ClickType
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate

/** Production handlers, actual InventoryMenu and its native synchronization are the seams. */
@GameTestHolder("latticeui") @PrefixGameTestTemplate(false)
object DynamicCarriedAccessGameTests {
    private fun requireThat(value: Boolean, message: String) {
        if (!value) throw GameTestAssertException(message)
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun nativeBackingReplacementRevokesBeforeTheOldStackCanReturn(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val original = GameTestCarriedAccess.box(3)
            player.inventory.setItem(9, original)
            val access = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val oldSlot = player.inventory.items.set(9, original.copy())
            player.inventory.items[9] = oldSlot
            requireThat(CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty(),
                "a direct main inventory write retires the original bank, even without a tick and with its exact stack returned")
            requireThat(!GameTestCarriedAccess.intent(player, listOf(access.token), access.firstSlot, 0, ClickType.PICKUP) &&
                player.inventoryMenu.carried.isEmpty, "a delayed real inventory action cannot operate the retired bank")
            player.closeContainer()
            requireThat(GameTestCarriedAccess.savedRestoreOnServer(player, 2).results.isEmpty(),
                "returning the original stack does not revive the retired source intent")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun movingToAnotherMainCellRevokesAtTheFirstWrite(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val original = GameTestCarriedAccess.box(3)
            player.inventory.setItem(9, original)
            val access = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            player.inventory.items[10] = original
            requireThat(player.inventory.getItem(9) === original && player.inventory.getItem(10) === original &&
                CarriedContainerAccess.externalSlots(player.inventoryMenu).isEmpty(),
                "destination-first writes cannot leave a grant live while the source is temporarily aliased")
            player.inventory.items[9] = ItemStack.EMPTY
            requireThat(!GameTestCarriedAccess.intent(player, listOf(access.token), access.firstSlot, 0, ClickType.PICKUP),
                "a request for the previous origin cannot reach the moved source")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun nativeSlotDisappearanceRetiresTheGrantEvenIfTheMenuShapeReturns(helper: GameTestHelper) {
        for (shared in listOf(false, true)) {
            withPlayer(helper) { player ->
                val menu = if (shared) ChestMenu.threeRows(7, player.inventory) else player.inventoryMenu
                player.containerMenu = menu
                val source = GameTestCarriedAccess.box(3)
                player.inventory.setItem(9, source)
                val access = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
                val slot = menu.slots.single { it.container === player.inventory && it.containerSlot == 9 }
                val originalIndex = slot.index
                menu.slots.removeAt(originalIndex)
                requireThat(CarriedContainerAccess.externalSlots(menu).isEmpty(), "native slot topology is revoked on removal, without a tick")
                menu.slots.add(originalIndex, slot)
                requireThat(!GameTestCarriedAccess.intent(player, listOf(access.token), access.firstSlot, 0, ClickType.PICKUP, menu.containerId) &&
                    menu.carried.isEmpty && player.inventory.getItem(9) === source,
                    "restoring a GUI alias does not revive access or change its backing source")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun readyUsesIndependentSlotsAndCloseReleasesOnlyItsBank(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            val originals = menu.slots.toList()
            player.inventory.setItem(9, ItemStack(Items.SHULKER_BOX))
            player.inventory.setItem(10, ItemStack(Items.SHULKER_BOX))
            val first = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 1, host = host(player)))
            requireThat(first.status == 0 && CarriedContainerAccess.externalSlots(menu).isEmpty(), "Open has no real bank Slots")
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(first.token, first.containerId, first.epoch)), "Ready accepted")
            requireThat(menu.slots.size == 46 && menu.slots.indices.all { menu.slots[it] === originals[it] }, "Ready preserves the exact native 46-Slot table")
            val firstSlots = CarriedContainerAccess.externalSlots(menu)
            requireThat(firstSlots.size == 27, "Ready creates exactly 27 independent real Slots")
            val second = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(10), 2, 0, first.epoch, host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(second.token, second.containerId, second.epoch)), "second Ready accepted")
            val secondSlots = CarriedContainerAccess.externalSlots(menu).filter { it !in firstSlots }
            CarriedContainerAccess.close(player, first.token)
            requireThat(CarriedContainerAccess.externalSlots(menu) == secondSlots && secondSlots.size == 27, "close removes only its bank, retaining sibling Slot identities")
            val reused = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 3, 0, first.epoch, host(player)))
            requireThat(reused.bankId == first.bankId && reused.token != first.token, "released address reuses a fresh token")
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(reused.token, reused.containerId, reused.epoch)), "reused Ready accepted")
            requireThat(CarriedContainerAccess.externalSlots(menu).none { it in firstSlots }, "reused bank owns new Slot objects")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun inventoryStageReusesMenuButNotEpochAndCommitsOneFull(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            val contents = NonNullList.withSize(27, ItemStack.EMPTY)
            contents[0] = ItemStack(Items.DIAMOND, 3)
            player.inventory.setItem(9, ItemStack(Items.SHULKER_BOX).apply {
                set(DataComponents.CONTAINER, ItemContainerContents.fromItems(contents))
            })
            var fulls = 0
            menu.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
                    requireThat(items.size == 46, "native full never contains bank Slots")
                    fulls++
                }
                override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) = Unit
                override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
                override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
            })
            fulls = 0
            val old = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 1, host = host(player)))
            requireThat(old.epoch > 0 && fulls == 0, "Open starts a managed stage without synchronizing inventory")
            requireThat(!GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(old.token)), "default epoch cannot authorize a production Ready")
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(old.token, 0, old.epoch)) && fulls == 1,
                "normal Ready requests exactly one own native full")
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, false, 0, old.epoch))
            requireThat(CarriedContainerAccess.ownsInteractions(menu), "last bank close preserves managed-stage gating")
            player.closeContainer()
            requireThat(!CarriedContainerAccess.ownsInteractions(menu), "native GUI close ends this stage without retiring the player")
            val fresh = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 2, host = host(player)))
            requireThat(fresh.status == 0 && fresh.epoch > 0 && fresh.epoch != old.epoch, "same InventoryMenu starts a distinct new epoch")
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(fresh.token, 0, fresh.epoch)), "fresh Ready accepted")
            val beforeStale = fulls
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, false, 0, old.epoch))
            GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(0, old.epoch, 0, 1, listOf(old.token), 46, 0, ClickType.PICKUP, menu.stateId))
            requireThat(fulls == beforeStale && CarriedContainerAccess.accesses(player).single().token == fresh.token,
                "old Close and Intent cannot broadcast or change the new stage")
            val stock = carriedStockSnapshot(player)
            val receipt = GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(0, fresh.epoch, stock.revision, 1,
                listOf(fresh.token), 46, 0, ClickType.PICKUP, menu.stateId))
            requireThat(receipt.status == 0 && receipt.stock.cursor.count == 3 && receipt.stock.banks.single().items[0].isEmpty,
                "InventoryMenu bank operation uses the production authoritative native algorithm")
            requireThat(fulls == beforeStale + 1, "Intent commits one own full after execution")
            val deposited = GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(0, fresh.epoch, receipt.stock.revision, 2,
                listOf(fresh.token), 46, 0, ClickType.PICKUP, menu.stateId))
            val shifted = GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(0, fresh.epoch, deposited.stock.revision, 3,
                listOf(fresh.token), 46, 0, ClickType.QUICK_MOVE, menu.stateId))
            requireThat(shifted.status == 0 && shifted.stock.cursor.isEmpty && shifted.stock.banks.single().items[0].isEmpty &&
                shifted.stock.playerInventory.filter { it.`is`(Items.DIAMOND) }.sumOf { it.count } == 3,
                "bank Shift uses real main/hotbar cells without any virtual table extension")
            player.inventory.setItem(10, ItemStack(Items.IRON_HELMET))
            val beforeNative = carriedStockSnapshot(player)
            val equipped = GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(0, fresh.epoch, beforeNative.revision, 4,
                listOf(fresh.token), 10, 0, ClickType.QUICK_MOVE, menu.stateId))
            requireThat(equipped.status == 0 && player.inventory.armor[3].`is`(Items.IRON_HELMET),
                "original InventoryMenu Shift still dispatches its native auto-equip policy")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun explicitCancellationAfterRetainingCloseDoesNotRestoreOrRevokeNewAuthority(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(9, ItemStack(Items.SHULKER_BOX))
            val old = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 1, host = host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(old.token, 0, old.epoch)), "old grant Ready")
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, true, 0, old.epoch))
            player.closeContainer()
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, false, 0, old.epoch))
            val cancelled = GameTestCarriedAccess.savedRestoreOnServer(player, 2)
            requireThat(cancelled.results.isEmpty(),
                "explicit cancellation removes the retained intent even after the original managed stage ends")

            val fresh = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 3, host = host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(fresh.token, 0, fresh.epoch)), "fresh grant Ready")
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, false, 0, old.epoch))
            requireThat(CarriedContainerAccess.accesses(player).single().token == fresh.token,
                "cancelling an old retained intent cannot revoke the newly authorized bank")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun retainedCancellationRejectsWrongOwnerAndGrantWithoutSynchronizingNewStage(helper: GameTestHelper) {
        GameTestPlayers(helper).use { players ->
            val player = players.create()
            val foreign = players.create()
            val menu = player.inventoryMenu
            player.inventory.setItem(9, ItemStack(Items.SHULKER_BOX))
            player.inventory.setItem(10, ItemStack(Items.SHULKER_BOX))
            player.inventory.setItem(11, ItemStack(Items.SHULKER_BOX))
            val old = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 1, host = host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(old.token, 0, old.epoch)), "retained source Ready")
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, true, 0, old.epoch))
            val active = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(10), 2, 0, old.epoch, host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(active.token, 0, active.epoch)), "sibling source Ready")
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(active.token, false, 0, 0))
            GameTestCarriedAccess.closeOnServer(foreign, CarriedContainerPackets.Close(old.token, false, 0, old.epoch))
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, false, 0, 0))
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, false, 0, old.epoch + 1))
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, false, 1, old.epoch))
            requireThat(CarriedContainerAccess.accesses(player).single().token == active.token, "unqualified cancellation never revokes active authority")
            val saved = GameTestCarriedAccess.savedRestoreOnServer(player, 3)
            val retained = saved.results.single()
            requireThat(retained.source == mainSource(9) && retained.status == 0 &&
                GameTestCarriedAccess.batchReadyOnServer(player, 3, listOf(retained.token)), "wrong player, container and epochs did not cancel the retained intent")
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(retained.token, true, 0, saved.epoch))
            player.closeContainer()

            val fresh = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(11), 4, host = host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(fresh.token, 0, fresh.epoch)), "new stage Ready")
            var fulls = 0
            menu.setSynchronizer(object : ContainerSynchronizer {
                override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) { fulls++ }
                override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, item: ItemStack) = Unit
                override fun sendCarriedChange(menu: AbstractContainerMenu, item: ItemStack) = Unit
                override fun sendDataChange(menu: AbstractContainerMenu, id: Int, value: Int) = Unit
            })
            fulls = 0
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(retained.token, false, 0, fresh.epoch))
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(retained.token, false, 0, saved.epoch))
            requireThat(fulls == 0 && CarriedContainerAccess.accesses(player).single().token == fresh.token,
                "original-grant cancellation changes only its preference, never the new stage or native synchronization")
            val reply = GameTestCarriedAccess.savedRestoreOnServer(player, 5)
            requireThat(reply.results.map { it.source } == listOf(mainSource(10)) && reply.results.single().status == 0,
                "exact old-grant cancellation removes only its retained intent while a newer stage is managed; sibling intent still restores")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun loadedRestoreCatalogDoesNotInheritOnlineCancellationAuthority(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(9, ItemStack(Items.SHULKER_BOX))
            val old = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 1, host = host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(old.token, 0, old.epoch)), "saved source Ready")
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, true, 0, old.epoch))
            player.closeContainer()
            val archive = player.saveWithoutId(CompoundTag())
            player.load(archive)
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, false, 0, old.epoch))
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(old.token, false, 0, 0))
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(-old.token, false, 0, old.epoch))
            val saved = GameTestCarriedAccess.savedRestoreOnServer(player, CarriedContainerPackets.SavedRestore(2, 0, 0, host(player)))
            requireThat(saved.results.single().let { it.source == mainSource(9) && it.status == 0 && it.token > 0 },
                "native loaded catalog has no online-grant cancellation provenance and still restores its legal source")
            requireThat(GameTestCarriedAccess.batchReadyOnServer(player, CarriedContainerPackets.BatchReady(2,
                saved.results.map { it.token }, 0, saved.epoch)), "loaded restore establishes fresh authority")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun revokedEnderSourceFinishesCurrentCollectButCannotAuthorizeNextIntent(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            player.inventory.setItem(0, ItemStack(Items.ENDER_CHEST))
            player.enderChestInventory.setItem(0, ItemStack(Items.ENDER_CHEST, 2))
            val grant = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(0), 1, host = host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(grant.token, 0, grant.epoch)), "ender Ready")
            val slots = CarriedContainerAccess.externalSlots(menu)
            menu.carried = ItemStack(Items.ENDER_CHEST)
            val before = carriedStockSnapshot(player)
            val receipt = GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(0, grant.epoch, before.revision, 1,
                listOf(grant.token), 47, 0, ClickType.PICKUP_ALL, menu.stateId, collectionScope = listOf(grant.token)))
            requireThat(receipt.status == 0 && menu.carried.count == 4 && player.inventory.getItem(0).isEmpty && player.enderChestInventory.isEmpty,
                "pre-write source revocation retains the authorized real backing through the native two-pass collect")
            requireThat(receipt.stock.banks.isEmpty() && CarriedContainerAccess.externalSlots(menu).isEmpty() &&
                CarriedContainerAccess.interactionSlot(menu, 46) == null, "finishing bank is released and no longer publicly addressable")
            val denied = GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(0, grant.epoch, receipt.stock.revision, 2,
                listOf(grant.token), 46, 0, ClickType.PICKUP, menu.stateId))
            requireThat(denied.status == 4 && menu.carried.count == 4, "old finishing token cannot authorize the next request")
            player.inventory.setItem(1, ItemStack(Items.ENDER_CHEST))
            val fresh = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(1), 2, 0, grant.epoch, host(player)))
            requireThat(fresh.bankId == grant.bankId && fresh.token != grant.token &&
                GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(fresh.token, 0, fresh.epoch)), "released bank ID becomes reusable with fresh authority")
            requireThat(CarriedContainerAccess.externalSlots(menu).none { it in slots }, "reuse never adopts finishing Slot objects")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty", batch = "dynamic_carried")
    fun nativeOnlyDragDoesNotSurviveAnEmptyManagedStage(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            player.inventory.setItem(9, ItemStack(Items.SHULKER_BOX))
            val grant = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 1, host = host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(grant.token, 0, grant.epoch)), "initial Ready")
            GameTestCarriedAccess.closeOnServer(player, CarriedContainerPackets.Close(grant.token, false, 0, grant.epoch))
            menu.carried = ItemStack(Items.DIAMOND, 2)
            fun drag(sequence: Long, target: Int, button: Int) {
                val stock = carriedStockSnapshot(player)
                val receipt = GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(0, grant.epoch, stock.revision, sequence,
                    emptyList(), target, button, ClickType.QUICK_CRAFT, menu.stateId))
                requireThat(receipt.status == 0, "native-only drag is still managed with no banks")
            }
            drag(1, -999, 0)
            drag(2, 11, 1)
            player.closeContainer() // No bank is left to perform incidental drag cleanup.
            player.inventory.setItem(10, ItemStack(Items.CARROT, 4))
            val fresh = GameTestCarriedAccess.openOnServer(player, CarriedContainerPackets.Open(mainSource(9), 2, host = host(player)))
            requireThat(GameTestCarriedAccess.readyOnServer(player, CarriedContainerPackets.Ready(fresh.token, 0, fresh.epoch)), "new stage Ready")
            val before = carriedStockSnapshot(player)
            val receipt = GameTestCarriedAccess.inventoryIntent(player, CarriedInteractionPackets.Intent(0, fresh.epoch, before.revision, 1,
                listOf(fresh.token), 10, 0, ClickType.PICKUP, menu.stateId))
            requireThat(receipt.status == 0 && receipt.stock.cursor.`is`(Items.CARROT) && receipt.stock.cursor.count == 4,
                "first real operation in the reused InventoryMenu is not swallowed by a previous native quick-craft phase")
        }
        helper.succeed()
    }
}

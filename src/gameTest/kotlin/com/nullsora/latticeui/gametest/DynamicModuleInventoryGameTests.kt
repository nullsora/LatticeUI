package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.CommandCodecs
import com.nullsora.latticeui.api.commands.CommandDefinition
import com.nullsora.latticeui.api.commands.CommandRejection
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.server.commands.ServerCommands
import com.nullsora.latticeui.api.server.inventory.ModuleSlotIdentity
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlot
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlotContext
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlotGroup
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlots
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.actions.HostInventoryActions
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupStock
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import com.nullsora.latticeui.shared.catalog.ModuleType
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.entity.item.ItemTossEvent
import net.neoforged.neoforge.event.ItemStackedOnOtherEvent
import java.util.function.Consumer

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object DynamicModuleInventoryGameTests {
    private val module = ModuleType.CARRIED_ENDER.definition.id
    private const val KEY = "fixture/function/0"
    private const val ALIAS = "fixture/alias/0"
    private const val OTHER = "fixture/cosmetic/1"
    private const val NATIVE_ALIAS = "fixture/native/9"
    private val fixtures = mutableMapOf<ServerPlayer, Backing>()
    private val dynamicCommand = CommandDefinition("latticeui:dynamic_fixture_control", module, 1,
        CommandCodecs.long(1, Long.MAX_VALUE), CommandCodecs.boolean, LayoutKind.entries.toSet())
    private val unrelatedCommand = CommandDefinition("latticeui:dynamic_fixture_unrelated", ModuleType.INVENTORY_CONTROLS.definition.id,
        1, CommandCodecs.boolean, CommandCodecs.boolean, LayoutKind.entries.toSet())

    private class Backing(var inventory: SimpleContainer = SimpleContainer(2)) {
        var takes = 0
        var available = true
        var limit = 3
        var allowPickup = true
        var allowBox = false
        var appleNameRequired = false
        var includeNativeAlias = false
        var entries = listOf(KEY to 0)
        var reads = 0
        var beforeWrite: ((ItemStack) -> Unit)? = null
        var afterWrite: ((ItemStack) -> Unit)? = null
        var afterTake: (() -> Unit)? = null
        var queryFailure: Throwable? = null
        var getterFailure: Throwable? = null
        var notifications = 0
        var lease: ServerModuleSlotContext? = null
        fun group(player: ServerPlayer): ServerModuleSlotGroup? {
            reads++
            queryFailure?.let { throw it }
            if (!available) return null
            val slots = entries.map { (key, cell) ->
                val native = object : Slot(inventory, cell, 0, 0) {
                    override fun getItem(): ItemStack {
                        getterFailure?.let { throw it }
                        return super.getItem()
                    }
                    override fun setChanged() { notifications++; super.setChanged() }
                    override fun mayPlace(stack: ItemStack) = stack.`is`(Items.APPLE) && (!appleNameRequired || stack.has(DataComponents.CUSTOM_NAME)) ||
                        allowBox && stack.`is`(Items.SHULKER_BOX)
                    override fun mayPickup(player: Player) = allowPickup
                    override fun getMaxStackSize() = limit
                    override fun onTake(player: Player, stack: ItemStack) {
                        takes += stack.count
                        super.onTake(player, stack)
                        afterTake?.invoke()
                    }
                    override fun set(stack: ItemStack) { beforeWrite?.invoke(stack); super.set(stack); afterWrite?.invoke(stack) }
                }
                ServerModuleSlot(key, native, ModuleSlotIdentity(inventory, cell))
            }
            val physical = if (includeNativeAlias)
                slots + ServerModuleSlot(NATIVE_ALIAS, Slot(player.inventory, 9, 0, 0), ModuleSlotIdentity(player.inventory, 9))
            else slots
            return ServerModuleSlotGroup(inventory, physical, byteArrayOf(7))
        }
    }

    init {
        ServerModuleSlots.register(module) { context ->
            check(context.isCurrent())
            fixtures[context.player]?.let {
                it.lease = context
                it.group(context.player)
            }
        }
        ServerCommands.register(dynamicCommand) { context, expected ->
            val group = context.moduleInventory
            if (group?.generation != expected) CommandFinal.Rejected(CommandRejection.STALE_TARGET)
            else CommandFinal.Completed(group.slot(KEY) != null)
        }
        ServerCommands.register(unrelatedCommand) { _, accepted -> CommandFinal.Completed(accepted) }
    }

    private fun assert(value: Boolean, message: String) { if (!value) throw GameTestAssertException(message) }

    private fun DynamicSlotGroupStock.target(key: String = KEY) = DynamicSlotTarget(moduleType, generation, key)
    private fun DynamicInventoryTestHost.group() = stock().dynamicGroups.single()

    private fun roundTrip(player: ServerPlayer) {
        val menu = player.containerMenu
        val native = menu.slots.toList()
        val backing = Backing().also { fixtures[player] = it }
        try {
            val host = DynamicInventoryTestHost(player)
            val unexpanded = host.stock()
            assert(unexpanded.epoch == 0L && unexpanded.dynamicGroups.isEmpty(), "unexpanded host has no authority")
            val grant = host.expand(module)
            assert(grant.result is CommandFinal.Completed && grant.sequence == 1L, "expansion completes in original host FIFO")
            val stock = grant.stock ?: throw GameTestAssertException("expansion has an associated native full and stock")
            val group = stock.stock.dynamicGroups.single()
            assert(stock.stock.epoch > 0 && stock.nativeStateId == menu.stateId && group.metadata.contentEquals(byteArrayOf(7)),
                "activation promotes and returns a full snapshot with ordered group metadata")
            assert(group.slots.single().maxStackSize == 3 && group.slots.single().key == KEY,
                "snapshot preserves real Slot limit and semantic key")
            val target = group.target()
            backing.limit = 2
            val limited = host.stock()
            assert(limited.revision > stock.stock.revision && limited.dynamicGroups.single().let {
                it.generation == group.generation && it.slots.single().maxStackSize == 2
            }, "live permissions/limits revise stock without replacing the physical group")
            backing.limit = 3
            menu.carried = ItemStack(Items.CARROT, 5)
            val deniedPlacement = host.click(host.capture(target))
            assert(deniedPlacement.status == 0 && backing.inventory.getItem(0).isEmpty &&
                !deniedPlacement.stock.dynamicGroups.single().slots.single().mayPlaceCursor, "Slot rejects incompatible cursor")
            menu.carried = ItemStack(Items.APPLE, 5)
            val place = host.click(host.capture(target))
            assert(place.sequence == 3L && place.status == 0 && place.stock.cursor.count == 2 &&
                menu.carried.count == 2 && backing.inventory.getItem(0).count == 3, "limit applies to real insertion and unique cursor")
            menu.carried = ItemStack.EMPTY
            backing.allowPickup = false
            host.click(host.capture(target))
            assert(menu.carried.isEmpty && backing.takes == 0, "Slot rejects restricted extraction")
            backing.allowPickup = true
            host.click(host.capture(target, button = 1))
            assert(menu.carried.count == 2 && backing.inventory.getItem(0).count == 1 && backing.takes == 2,
                "native split preserves result callback")
            assert(menu.slots.size == native.size && native.indices.all { menu.slots[it] === native[it] },
                "no dynamic Slot enters the native table")
        } finally { fixtures.remove(player) }
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun realDynamicSlotUsesHostCursorNativeRulesAndFifoInBothLayouts(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper, ::roundTrip)
        GameTestPlayers.withFurnace(helper) { player, _, _ -> roundTrip(player) }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun staleStructureRequestsNeverRetargetAndExpandOnlyForExactHostAndPlayer(helper: GameTestHelper) = GameTestPlayers.run(helper) { fixture ->
        val a = fixture.create()
        val b = fixture.create()
        val first = Backing().also { fixtures[a] = it; it.available = false }
        val other = Backing().also { fixtures[b] = it }
        try {
            val host = DynamicInventoryTestHost(a)
            val foreign = DynamicInventoryTestHost(b)
            val unavailable = host.expand(module)
            val wanted = unavailable.stock?.stock
            assert(unavailable.result is CommandFinal.Completed && wanted != null && wanted.epoch > 0 && wanted.dynamicGroups.isEmpty(),
                "legal expansion promotes but grants no slot authority while the provider is absent")
            first.available = true
            assert(foreign.expand(module).result is CommandFinal.Completed, "other player expands independently")
            val observedRecovery = HostInventoryActions.synchronizeOnServer(a, onlyChanged = true)
                ?: throw GameTestAssertException("Expected a tick receipt after provider recovery")
            assert(observedRecovery.stock.dynamicGroups.singleOrNull()?.moduleType == module &&
                observedRecovery.stock.revision > wanted!!.revision, "normal tick recovers present group without another expansion request")
            val original = host.group()
            val firstStorage = first.inventory
            firstStorage.setItem(0, ItemStack(Items.APPLE, 1))
            val stale = host.capture(original.target())
            assert(foreign.click(stale).nativeStateId < 0 && other.inventory.isEmpty, "same menu ID from another player cannot associate a full")
            first.inventory = SimpleContainer(2).also { it.setItem(0, ItemStack(Items.APPLE, 2)) }
            val updated = host.stock()
            assert(updated.dynamicGroups.single().generation != original.generation, "same capacity and keys with a replacement handler get new generation")
            val denied = host.click(stale.copy(revision = updated.revision, nativeStateId = a.containerMenu.stateId))
            assert(denied.status != 0 && denied.nativeStateId == a.containerMenu.stateId &&
                first.inventory.getItem(0).count == 2 && firstStorage.getItem(0).count == 1 && a.containerMenu.carried.isEmpty,
                "even a current-revision request cannot access an old semantic generation; denial has qualified stock")

            first.available = false
            val unavailableAgain = host.stock()
            assert(unavailableAgain.dynamicGroups.isEmpty() && unavailableAgain.revision > updated.revision, "capability invalidates live group")
            first.available = true
            val recovered = host.group()
            assert(recovered.generation != updated.dynamicGroups.single().generation, "reappearance never restores old authority")
            val firstLease = first.lease ?: throw GameTestAssertException("Expected a current expansion lease")
            assert(firstLease.isCurrent(), "provider lease proves the exact expansion before collapse")
            val collapsed = host.expand(module, false) {
                first.inventory.setItem(0, ItemStack(Items.APPLE, 1))
                host.stock() // Observe a stock revision that the in-flight collapse has never seen.
            }
            assert(collapsed.result is CommandFinal.Completed && collapsed.stock?.stock?.dynamicGroups?.isEmpty() == true,
                "explicit collapse remains monotonic despite a racing inventory revision")
            assert(!firstLease.isCurrent(), "collapsed expansion is synchronously revoked")
            val reads = first.reads
            host.stock()
            assert(first.reads == reads, "collapsed group is not observed")
            val reexpanded = host.expand(module).stock!!.stock
            assert(reexpanded.epoch == updated.epoch && reexpanded.dynamicGroups.single().generation != recovered.generation,
                "re-expansion keeps host queue but changes group generation")
            val retired = host.capture(reexpanded.dynamicGroups.single().target())
            val reexpandedLease = first.lease ?: throw GameTestAssertException("Expected a fresh expansion lease")
            val menuBeforeClose = a.containerMenu
            a.doCloseContainer()
            assert(a.containerMenu === menuBeforeClose && !reexpandedLease.isCurrent(),
                "native close synchronously revokes expansion even when it reuses InventoryMenu")
            val rebound = DynamicInventoryTestHost(a)
            assert(rebound.expand(module).stock!!.stock.epoch != retired.epoch && rebound.click(retired).nativeStateId < 0,
                "same reused native Menu has a new stage and epoch")
            val beforeDeath = foreign.capture(foreign.group().target())
            b.health = 0f
            b.die(b.damageSources().genericKill())
            assert(foreign.click(beforeDeath).nativeStateId < 0 && foreign.stock().dynamicGroups.isEmpty(),
                "a real death ends only that player's group lease and rejects its outstanding action")
            assert(rebound.group().moduleType == module, "foreign death does not retire the other player's group")
            val beforeLogout = rebound.capture(rebound.group().target())
            helper.level.server.playerList.remove(a)
            val readsAfterLogout = first.reads
            assert(rebound.click(beforeLogout).nativeStateId < 0 && first.reads == readsAfterLogout,
                "native logout revokes the expansion before any late request observes its provider")
        } finally {
            fixtures.remove(a)
            fixtures.remove(b)
        }
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun mixedDragAndScopedCollectionDeduplicatePhysicalCells(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val menu = player.containerMenu
            val backing = Backing().also {
                fixtures[player] = it
                it.entries = listOf(KEY to 0, ALIAS to 0, OTHER to 1)
                it.includeNativeAlias = true
            }
            try {
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                assert(group.slots.take(3).map { it.inventoryGroup }.distinct().size == 1 &&
                    group.slots.last().inventoryGroup != group.slots.first().inventoryGroup &&
                    group.slots[0].cellGroup == group.slots[1].cellGroup && group.slots[0].cellGroup != group.slots[2].cellGroup,
                    "display stock separates distinct cells in one inventory and deduplicates true aliases")
                fun drag(phase: Int, slot: Int = -999, target: DynamicSlotTarget? = null, mode: Int = 0) {
                    val receipt = host.click(host.capture(target, slot, AbstractContainerMenu.getQuickcraftMask(phase, mode), ClickType.QUICK_CRAFT))
                    assert(receipt.status == 0, "mixed drag phase $phase accepted")
                }
                menu.carried = ItemStack(Items.APPLE, 9)
                drag(0)
                drag(1, target = group.target())
                drag(1, slot = menu.slots[9].index)
                drag(1, target = group.target(ALIAS))
                drag(1, target = group.target(NATIVE_ALIAS))
                drag(2)
                assert(backing.inventory.getItem(0).count == 3 && player.inventory.getItem(9).count == 4 && menu.carried.count == 2,
                    "aliases enroll once with the native Slot and real limit")

                drag(0)
                drag(1, target = group.target(OTHER))
                drag(2)
                assert(backing.inventory.getItem(1).count == 2 && menu.carried.isEmpty && menu.slots[0].item.isEmpty,
                    "native single-cell recursive drag resolves real independent Slot, not Slot.index")
                menu.carried = ItemStack(Items.APPLE, 2)
                val collected = host.click(host.capture(slot = 10, type = ClickType.PICKUP_ALL,
                    dynamicCollectionScope = listOf(DynamicSlotGroupRef(module, group.generation, listOf(KEY, ALIAS, NATIVE_ALIAS)))))
                assert(collected.status == 0 && menu.carried.count == 9 && backing.takes == 3 && backing.inventory.getItem(1).count == 2,
                    "only captured visible dynamic keys participate; aliases don't collect twice")

                menu.carried = ItemStack(Items.APPLE, 2)
                drag(0, mode = 1)
                drag(1, slot = 10, mode = 1)
                drag(1, target = group.target(OTHER), mode = 1)
                drag(2, mode = 1)
                assert(player.inventory.getItem(10).count == 1 && backing.inventory.getItem(1).count == 3 && menu.carried.isEmpty,
                    "right drag of exactly two held items applies to both enrolled slots")
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun collectSkipsShulkerAfterAnEarlierOnTakeMovesItsSource(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val menu = player.containerMenu
            val backing = Backing().also { fixtures[player] = it }
            try {
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                val source = GameTestCarriedAccess.box(4)
                player.inventory.setItem(0, source)
                val bank = GameTestCarriedAccess.openReadyOnServer(player, 0, 1)
                backing.inventory.setItem(0, ItemStack(Items.APPLE, 2))
                backing.afterTake = {
                    player.inventory.setItem(0, ItemStack.EMPTY)
                    player.inventory.setItem(1, source)
                    assert(CarriedContainerAccess.externalSlots(menu).isEmpty(), "onTake has already revoked the shulker")
                }
                menu.carried = ItemStack(Items.APPLE)
                val receipt = host.click(host.capture(slot = 10, button = 1, type = ClickType.PICKUP_ALL,
                    collectionScope = listOf(bank.token),
                    dynamicCollectionScope = listOf(DynamicSlotGroupRef(module, group.generation, listOf(KEY)))))
                val stored = source.get(DataComponents.CONTAINER)?.getStackInSlot(0)
                assert(receipt.status == 0 && receipt.stock.banks.isEmpty() && backing.takes == 2 &&
                    backing.inventory.isEmpty && player.inventory.getItem(1) === source &&
                    stored?.count == 4 && menu.carried.count == 3 && receipt.stock.cursor.count == 3,
                    "reverse native scan collects the first two apples but cannot debit the revoked shulker's finishing copy")
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun collectCreditsTheEqualCursorReplacementAndStopsTheRetiredScan(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val menu = player.containerMenu
            val backing = Backing().also { fixtures[player] = it; it.entries = listOf(KEY to 0, OTHER to 1) }
            try {
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                backing.inventory.setItem(0, ItemStack(Items.APPLE, 3))
                backing.inventory.setItem(1, ItemStack(Items.APPLE))
                val original = ItemStack(Items.APPLE, 2)
                val replacement = original.copy()
                menu.carried = original
                backing.afterTake = { menu.carried = replacement }
                val receipt = host.click(host.capture(slot = 10, type = ClickType.PICKUP_ALL,
                    dynamicCollectionScope = listOf(DynamicSlotGroupRef(module, group.generation, listOf(KEY, OTHER)))))
                assert(receipt.status == 0 && receipt.stock.cursor.count == 5 && menu.carried === replacement &&
                    menu.carried.count == 5 && original.count == 2 && backing.takes == 3 &&
                    backing.inventory.getItem(0).isEmpty && backing.inventory.getItem(1).count == 1,
                    "settle the stack actually returned by safeTake to the current cursor; do not debit later cells using its old reference")
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun standardCustomHostAdmitsOnlyItsRegisteredDynamicCommandAndPreservesNativeShift(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val native = SimpleContainer(27)
            val menu = object : ChestMenu(MenuType.GENERIC_9x3, 7, player.inventory, native, 3) {}
            player.containerMenu = menu
            val backing = Backing().also { fixtures[player] = it }
            try {
                val host = DynamicInventoryTestHost(player)
                val before = host.command(dynamicCommand, 1L)
                assert(before.result == CommandFinal.Rejected(CommandRejection.UNAVAILABLE), "unexpanded command explicitly denies")
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                assert(host.command(unrelatedCommand, true).result == CommandFinal.Rejected(CommandRejection.UNAUTHORIZED),
                    "allowing dynamic integration does not widen the existing custom host command policy")
                assert(host.command(dynamicCommand, group.generation).result == CommandFinal.Completed(true),
                    "scoped command resolves this module's real leased Slot")
                backing.inventory = SimpleContainer(2)
                assert(host.command(dynamicCommand, group.generation).result == CommandFinal.Rejected(CommandRejection.STALE_TARGET),
                    "replacement cannot retarget an old module command")
                player.inventory.setItem(9, ItemStack(Items.APPLE, 2))
                val shifted = host.click(host.capture(slot = 27, type = ClickType.QUICK_MOVE))
                assert(shifted.status == 0 && native.getItem(0).count == 2 && backing.inventory.isEmpty,
                    "native Shift still goes to the original container, never the expanded module")
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun structuralCallbackDuringDragNeverWritesRetiredBacking(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val backing = Backing().also { fixtures[player] = it; it.entries = listOf(KEY to 0, OTHER to 1) }
            try {
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                val oldBacking = backing.inventory
                var writes = 0
                backing.afterWrite = {
                    writes++
                    if (writes == 1) {
                        backing.inventory = SimpleContainer(2).also { next ->
                            for (index in 0..1) next.setItem(index, oldBacking.getItem(index).copy())
                        }
                    }
                }
                val menu = player.containerMenu
                menu.carried = ItemStack(Items.APPLE, 6)
                listOf(null, group.target(), group.target(OTHER), null).forEachIndexed { step, target ->
                    val phase = if (step == 3) 2 else if (target == null) 0 else 1
                    val receipt = host.click(host.capture(target, button = AbstractContainerMenu.getQuickcraftMask(phase, 0), type = ClickType.QUICK_CRAFT))
                    assert(receipt.status == 0, "native phase $phase succeeds")
                }
                assert(writes == 1 && menu.carried.count == 3 && host.group().generation != group.generation &&
                    (0..1).sumOf { backing.inventory.getItem(it).count } == 3,
                    "native callback replaces handler mid-drag; later stale cells are skipped with no lost/duplicated items")
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun reentrantNativeCloseDuringDynamicDragReturnsOnlyUnplacedCursor(helper: GameTestHelper) {
        for (phase in 0..7) GameTestPlayers.withPlayer(helper) { player ->
            val menu = ChestMenu.threeRows(7, player.inventory)
            player.containerMenu = menu
            val backing = Backing().also { fixtures[player] = it; it.entries = listOf(KEY to 0, OTHER to 1) }
            try {
                // Two real targets already hold two apples each. The cursor brings four
                // more; the limit permits only one additional apple at either target.
                backing.inventory.setItem(0, ItemStack(Items.APPLE, 2))
                backing.inventory.setItem(1, ItemStack(Items.APPLE, 2))
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                var closes = 0
                if (phase == 4) player.inventory.setItem(8, ItemStack(Items.APPLE))
                if (phase == 0 || phase in 3..5 || phase == 7) backing.afterWrite = {
                    closes++
                    if (phase == 3) {
                        val before = menu.carried
                        val count = before.count
                        player.inventory.placeItemBackInInventory(before.split(1))
                        assert(menu.carried === before && menu.carried.count == count - 1,
                            "callback genuinely consumes one unit from the existing cursor reference")
                    }
                    if (phase == 4) {
                        val before = menu.carried
                        val count = before.count
                        before.grow(player.inventory.removeItem(8, 1).count)
                        assert(menu.carried === before && menu.carried.count == count + 1,
                            "callback genuinely adds one hotbar unit to the existing cursor reference")
                    }
                    if (phase == 5) {
                        val cursor = menu.carried
                        player.inventory.placeItemBackInInventory(cursor.split(cursor.count))
                    }
                    player.doCloseContainer()
                    if (phase == 7) throw IllegalStateException("fixture throws after committing the write and closing")
                } else if (phase == 1 || phase == 6) backing.beforeWrite = {
                    closes++
                    if (phase == 6) {
                        val cursor = menu.carried
                        player.inventory.placeItemBackInInventory(cursor.split(cursor.count))
                    }
                    player.doCloseContainer()
                    throw IllegalStateException("fixture refuses write after reentrant close")
                } else backing.beforeWrite = {
                    closes++
                    player.doCloseContainer() // Setter still commits one legal item afterward.
                }
                menu.carried = ItemStack(Items.APPLE, 4)
                listOf(null, group.target(), group.target(OTHER), null).forEachIndexed { index, target ->
                    val state = if (index == 3) 2 else if (target == null) 0 else 1
                    val result = host.click(host.capture(target, button = AbstractContainerMenu.getQuickcraftMask(state, 0),
                        type = ClickType.QUICK_CRAFT))
                    if (state == 2) assert(result.nativeStateId < 0 && result.status != 0, "retired host cannot issue associated stock")
                    else assert(result.status == 0, "drag enrollment remains native")
                }
                val cells = (0..1).map { backing.inventory.getItem(it).count }
                val playerApples = (0..35).sumOf { cell ->
                    player.inventory.getItem(cell).takeIf { it.`is`(Items.APPLE) }?.count ?: 0
                }
                val wrote = phase != 1 && phase != 6
                assert(closes == 1 && cells.sorted() == (if (wrote) listOf(2, 3) else listOf(2, 2)),
                    "one callback closes the exact menu; only the actually committed placement may survive")
                val total = if (phase == 4) 9 else 8
                assert(playerApples == total - cells.sum() &&
                    player.containerMenu === player.inventoryMenu && player.inventoryMenu.carried.isEmpty && menu.carried.isEmpty,
                    "phase $phase: expected $total apples, got ${playerApples + cells.sum()}; no cursor may remain")
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun dynamicDragStopsWhenNativeWriteChangesTheHeldVariant(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val backing = Backing().also { fixtures[player] = it; it.entries = listOf(KEY to 0, OTHER to 1) }
            try {
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                val cursor = ItemStack(Items.APPLE, 4)
                val name = Component.literal("Renamed by the native setter")
                player.containerMenu.carried = cursor
                var writes = 0
                backing.afterWrite = {
                    writes++
                    backing.appleNameRequired = true
                    cursor.set(DataComponents.CUSTOM_NAME, name)
                }
                listOf(null, group.target(), group.target(OTHER), null).forEachIndexed { index, target ->
                    val state = if (index == 3) 2 else if (target == null) 0 else 1
                    assert(host.click(host.capture(target, button = AbstractContainerMenu.getQuickcraftMask(state, 0),
                        type = ClickType.QUICK_CRAFT)).status == 0, "native drag phase $state succeeds")
                }
                assert(writes == 1 && (0..1).sumOf { backing.inventory.getItem(it).count } == 2 &&
                    player.containerMenu.carried.count == 2 && player.containerMenu.carried.get(DataComponents.CUSTOM_NAME) == name,
                    "the second slot must not receive the pre-drag variant after the cursor changes; saw $writes writes")
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun stackedOnOtherReplacementAbortsVanillaFallbackBeforeWritingOrNotifyingStaleSlot(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val backing = Backing().also { fixtures[player] = it }
            val original = backing.inventory
            val listener = Consumer<ItemStackedOnOtherEvent> {
                if (it.player === player) backing.inventory = SimpleContainer(2)
            }
            NeoForge.EVENT_BUS.addListener(listener)
            try {
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                player.containerMenu.carried = ItemStack(Items.APPLE, 2)
                val result = host.click(host.capture(group.target()))
                assert(result.status != 0 && result.nativeStateId == player.containerMenu.stateId &&
                    original.isEmpty && backing.inventory.isEmpty && backing.notifications == 0 &&
                    player.containerMenu.carried.count == 2 && result.stock.dynamicGroups.single().generation != group.generation,
                    "native event replaced storage: neither old nor new slot or cursor was mutated by stale fallback")
            } finally {
                NeoForge.EVENT_BUS.unregister(listener)
                fixtures.remove(player)
            }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun stackedOnOtherEqualCursorReplacementDoesNotResumeWithStaleReference(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val backing = Backing().also { fixtures[player] = it }
            val menu = player.containerMenu
            val original = ItemStack(Items.APPLE, 2)
            val replacement = original.copy()
            val listener = Consumer<ItemStackedOnOtherEvent> {
                if (it.player === player) it.carriedSlotAccess.set(replacement)
            }
            NeoForge.EVENT_BUS.addListener(listener)
            try {
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                menu.carried = original
                val result = host.click(host.capture(group.target()))
                assert(result.status != 0 && result.nativeStateId == menu.stateId &&
                    menu.carried === replacement && menu.carried.count == 2 && original.count == 2 &&
                    backing.inventory.isEmpty && backing.notifications == 0,
                    "equal contents do not authorize vanilla fallback to mutate the replaced cursor reference")
            } finally {
                NeoForge.EVENT_BUS.unregister(listener)
                fixtures.remove(player)
            }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun unsupportedExpansionConsumesFifoAndDeniesWithoutStrandingCarriedAccess(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val menu = object : ChestMenu(MenuType.GENERIC_9x3, 7, player.inventory, SimpleContainer(27), 3) {
                override fun clicked(slotId: Int, button: Int, type: ClickType, player: Player) =
                    super.clicked(slotId, button, type, player)
            }
            player.containerMenu = menu
            val backing = Backing().also { fixtures[player] = it }
            try {
                val host = DynamicInventoryTestHost(player)
                val denied = host.expand(module)
                assert(denied.sequence == 1L && denied.result == CommandFinal.Rejected(CommandRejection.UNAVAILABLE) &&
                    denied.stock == null && backing.reads == 0, "command-only unsupported activation consumes exact FIFO sequence without querying")
                player.inventory.setItem(9, GameTestCarriedAccess.box(4))
                val carried = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
                val deniedManaged = host.expand(module)
                val stock = deniedManaged.stock ?: throw GameTestAssertException("Expected qualified managed denial")
                assert(deniedManaged.sequence == 2L && deniedManaged.result == denied.result &&
                    stock.sequence == 2L && stock.stock.banks.single().token == carried.token &&
                    stock.stock.dynamicGroups.isEmpty(), "same unsupported request in managed mode returns qualified full bank stock")
                val clicked = host.click(host.capture(slot = carried.firstSlot))
                assert(clicked.sequence == 3L && clicked.status == 0 && player.containerMenu.carried.count == 4,
                    "the next legal carried click keeps its single FIFO with no sequence gap")
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun providerLinkageAndLateGetterFailureRevokeGroupWithoutEscapingRealStockTick(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val backing = Backing().also { fixtures[player] = it }
            try {
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                for (lateGetter in listOf(false, true)) {
                    if (lateGetter) backing.getterFailure = NoSuchMethodError("fixture late getter")
                    else backing.queryFailure = NoClassDefFoundError("fixture optional provider linkage")
                    val retired = HostInventoryActions.synchronizeOnServer(player, onlyChanged = true)
                    assert(retired?.stock?.dynamicGroups?.isEmpty() == true && player.containerMenu.carried.isEmpty,
                        "nonfatal $lateGetter provider/getter linkage removes stock via normal tick")
                    assert(HostInventoryActions.synchronizeOnServer(player, onlyChanged = true) == null,
                        "persistent failure is not an endless structural revision")
                    backing.getterFailure = null
                    backing.queryFailure = null
                    val recovered = HostInventoryActions.synchronizeOnServer(player, onlyChanged = true)
                    assert(recovered?.stock?.dynamicGroups?.singleOrNull()?.generation?.let { it > group.generation } == true &&
                        host.click(host.capture(group.target())).status != 0,
                        "provider recovery never reuses old failing authority")
                }
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }

    @JvmStatic
    @GameTest(template = "inventory_menu_empty", batch = "issue21_dynamic_inventory")
    fun dynamicSwapRevokesCarriedSourceBeforeWriteAndShiftReturnsToOriginalPlayerRange(helper: GameTestHelper) {
        GameTestPlayers.withPlayer(helper) { player ->
            val menu = player.containerMenu
            val backing = Backing().also { fixtures[player] = it; it.allowBox = true }
            try {
                val host = DynamicInventoryTestHost(player)
                val group = host.expand(module).stock!!.stock.dynamicGroups.single()
                player.inventory.setItem(0, GameTestCarriedAccess.box(1))
                val carried = GameTestCarriedAccess.openReadyOnServer(player, 0, 1)
                var checkedBeforeWrite = false
                backing.beforeWrite = { incoming ->
                    if (incoming.`is`(Items.SHULKER_BOX)) {
                        assert(CarriedContainerAccess.accesses(player).none { it.token == carried.token }, "moving source is revoked before dynamic Slot write")
                        checkedBeforeWrite = true
                    }
                }
                menu.carried = ItemStack(Items.CARROT, 4)
                val swapped = host.click(host.capture(group.target(), button = 0, type = ClickType.SWAP))
                assert(swapped.status == 0 && checkedBeforeWrite && player.inventory.getItem(0).isEmpty &&
                    backing.inventory.getItem(0).`is`(Items.SHULKER_BOX) && menu.carried.count == 4 && swapped.stock.banks.isEmpty(),
                    "actual source swaps without touching the held cursor or restoring its old grant")
                val heldThrow = host.click(host.capture(group.target(), type = ClickType.THROW))
                assert(heldThrow.status == 0 && backing.inventory.getItem(0).`is`(Items.SHULKER_BOX) && menu.carried.count == 4,
                    "throw with a held cursor obeys vanilla denial")
                menu.carried = ItemStack.EMPTY
                val shifted = host.click(host.capture(group.target(), type = ClickType.QUICK_MOVE))
                assert(shifted.status == 0 && backing.inventory.getItem(0).isEmpty && player.inventory.getItem(8).`is`(Items.SHULKER_BOX) &&
                    backing.takes == 1 && menu.carried.isEmpty, "Shift extracts through Slot and preserves original reverse player route")
                backing.inventory.setItem(0, ItemStack(Items.APPLE, 2))
                backing.afterTake = { backing.inventory.setItem(0, ItemStack(Items.CARROT)) }
                val resultMove = host.click(host.capture(group.target(), type = ClickType.QUICK_MOVE))
                assert(resultMove.status == 0 && player.inventory.getItem(7).count == 2 && backing.takes == 3 &&
                    backing.inventory.getItem(0).`is`(Items.CARROT), "Shift finalizes the real result callback without consuming its different next item")
                backing.afterTake = null
                backing.inventory.setItem(0, ItemStack(Items.APPLE, 2))
                val drops = mutableListOf<ItemEntity>()
                val toss = Consumer<ItemTossEvent> { if (it.player === player) drops += it.entity }
                NeoForge.EVENT_BUS.addListener(toss)
                try {
                    val thrown = host.click(host.capture(group.target(), type = ClickType.THROW))
                    assert(thrown.status == 0 && backing.inventory.getItem(0).count == 1 && backing.takes == 4 &&
                        drops.singleOrNull()?.item?.let { it.`is`(Items.APPLE) && it.count == 1 } == true,
                        "throw drops exactly one through the same native callback")
                } finally {
                    NeoForge.EVENT_BUS.unregister(toss)
                    drops.forEach { it.discard() }
                }
            } finally { fixtures.remove(player) }
        }
        helper.succeed()
    }
}

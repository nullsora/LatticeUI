package com.nullsora.latticeui.gametest


import com.nullsora.latticeui.api.server.commands.ServerCommands
import com.nullsora.latticeui.api.client.commands.CommandSubmission

import com.nullsora.latticeui.gametest.GameTestCarriedAccess.box
import com.nullsora.latticeui.gametest.GameTestCarriedAccess.item
import com.nullsora.latticeui.gametest.GameTestPlayers.Companion.withPlayer
import com.nullsora.latticeui.server.CarriedContainerAccess
import net.minecraft.core.NonNullList
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.chat.Component
import net.minecraft.network.DisconnectionDetails
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.FurnaceMenu
import net.minecraft.world.inventory.SimpleContainerData
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.ResultSlot
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.Blocks
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import java.util.UUID
import java.util.function.Consumer
import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.shared.actions.HostCommandModel
import com.nullsora.latticeui.server.actions.HostInventoryActions
import com.nullsora.latticeui.server.actions.CarriedRequests
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.shared.actions.HostInventoryIntent
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain as mainSource
import com.nullsora.latticeui.server.carried.ServerReplyPort

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object MultiContainerInteractionGameTests {
    private fun check(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private class ActionCapture(private val full: () -> Unit = {}) : ContainerSynchronizer {
        val trace = mutableListOf<String>()
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) { trace += "full"; full() }
        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, stack: ItemStack) {}
        override fun sendCarriedChange(menu: AbstractContainerMenu, stack: ItemStack) {}
        override fun sendDataChange(menu: AbstractContainerMenu, index: Int, value: Int) {}
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun afRejectionConsumptionAndCorrectionMatrix(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(9, box(3))
            val bank = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val menu = player.containerMenu
            val access = CarriedContainerAccess.controller(menu)
            val host = requireNotNull(access.commandHost)
            val capture = ActionCapture(); menu.setSynchronizer(capture); capture.trace.clear()
            val command = CommandDefinition("fixture:af_matrix", "latticeui:inventory_controls", 1,
                CommandCodecs.boolean, CommandCodecs.boolean, setOf(LayoutKind.BACKPACK))
            var calls = 0
            ServerCommands.register(command) { _, value -> calls++; CommandFinal.Completed(value) }
            fun command(sequence: Long, h: Long = host.epoch) : HostCommandModel.Request {
                val stock = carriedStockSnapshot(player)
                return HostCommandModel.Request(menu.containerId, h, stock.epoch, stock.revision, sequence, menu.stateId,
                    command.id, 1, command.parameters.encode(true))
            }
            val stock = carriedStockSnapshot(player)
            val intent = HostInventoryIntent(menu.containerId, stock.epoch, stock.revision, 1, listOf(bank.token), -999, 0, ClickType.THROW, menu.stateId)
            val first = command(1)
            val source = player.inventory.getItem(9).copy()
            val revision = access.revision
            player.inventory.setItem(12, ItemStack(Items.EMERALD, 2))
            check(HostCommands.execute(player, first.copy(host = 0)).result == CommandFinal.Rejected(CommandRejection.HOST_RETIRED) &&
                HostInventoryActions.intentOnServer(player, intent.copy(epoch = stock.epoch + 1)).nativeStateId == -1,
                "wrong H/epoch refuses both paths before consumption or correction")
            check(access.lastIntentSequence == 0L && access.revision == revision && capture.trace.isEmpty() && calls == 0,
                "unqualified requests neither observe changed stock nor send full")
            check(HostCommands.execute(player, first.copy(sequence = 2)).result == CommandFinal.Rejected(CommandRejection.OUT_OF_ORDER) &&
                access.lastIntentSequence == 0L && access.revision == revision && capture.trace.isEmpty(),
                "command jump rejects before observing stock")
            val correction = HostInventoryActions.intentOnServer(player, intent.copy(sequence = 2))
            check(correction.status == 4 && correction.nativeStateId >= 0 && correction.stock.revision > revision &&
                access.lastIntentSequence == 0L && capture.trace == listOf("full"),
                "qualified Intent jump observes stock and corrects without consuming")
            capture.trace.clear()
            val stale = HostCommands.execute(player, first)
            check(stale.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED) && stale.stock != null &&
                access.lastIntentSequence == 1L && calls == 0 && capture.trace == listOf("full"),
                "command consumes the next sequence before stale stock refusal")
            capture.trace.clear()
            check(HostCommands.execute(player, first).result == CommandFinal.Rejected(CommandRejection.OUT_OF_ORDER) && capture.trace.isEmpty() && calls == 0,
                "duplicate command cannot replay or correct")
            val malformed = HostCommands.execute(player, command(2).copy(parameters = byteArrayOf(2)))
            check(malformed.result == CommandFinal.Rejected(CommandRejection.INVALID_PARAMETERS) && access.lastIntentSequence == 2L && calls == 0,
                "malformed command consumes at the same point without calling handler")
            capture.trace.clear()
            access.operationDepth++
            try {
                check(HostCommands.execute(player, command(3)).result == CommandFinal.Rejected(CommandRejection.HOST_BUSY) &&
                    HostInventoryActions.intentOnServer(player, intent.copy(sequence = 3)).nativeStateId == -1,
                    "native depth is a distinct no-consumption guard")
                check(access.lastIntentSequence == 2L && capture.trace.isEmpty(), "busy paths send no full")
            } finally { access.operationDepth-- }
            val now = carriedStockSnapshot(player)
            val invalid = HostInventoryActions.intentOnServer(player, intent.copy(sequence = 3, revision = now.revision, nativeStateId = menu.stateId, tokens = emptyList()))
            check(invalid.status == 4 && access.lastIntentSequence == 3L && capture.trace == listOf("full") && !access.intentDispatch && !host.executing,
                "invalid inventory token consumes then corrects and resets both distinct execution guards")
            check(HostCommands.execute(player, command(4)).result is CommandFinal.Completed && calls == 1 && access.lastIntentSequence == 4L,
                "next command joins the same sequence after inventory refusal")
            check(ItemStack.matches(source, player.inventory.getItem(9)) && menu.carried.isEmpty && player.inventory.getItem(12).count == 2,
                "all refusals preserve the actual source, external stock and sole cursor")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun afCrossEntryReentrancyAndSameIdCompletionOwnership(helper: GameTestHelper) {
        GameTestPlayers.withFurnace(helper) { player, menu, furnace ->
            player.inventory.setItem(9, box(3)); val bank = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            furnace.setItem(0, ItemStack(Items.IRON_ORE, 2))
            val access = CarriedContainerAccess.controller(menu); val host = requireNotNull(access.commandHost)
            val capture = ActionCapture(); menu.setSynchronizer(capture); capture.trace.clear()
            val command = CommandDefinition("fixture:af_reenter", "latticeui:inventory_controls", 1,
                CommandCodecs.boolean, CommandCodecs.boolean, setOf(LayoutKind.SHARED_OVERLAY))
            fun intent(sequence: Long): HostInventoryIntent {
                val stock = carriedStockSnapshot(player)
                return HostInventoryIntent(menu.containerId, stock.epoch, stock.revision, sequence, listOf(bank.token), 0, 0, ClickType.PICKUP, menu.stateId)
            }
            fun request(sequence: Long): HostCommandModel.Request {
                val stock = carriedStockSnapshot(player)
                return HostCommandModel.Request(menu.containerId, host.epoch, stock.epoch, stock.revision, sequence, menu.stateId,
                    command.id, 1, command.parameters.encode(true))
            }
            var calls = 0
            var switchTo: AbstractContainerMenu? = null
            ServerCommands.register(command) { _, _ ->
                calls++
                if (switchTo != null) player.containerMenu = requireNotNull(switchTo)
                else check(HostInventoryActions.intentOnServer(player, intent(access.lastIntentSequence + 1)).nativeStateId == -1,
                    "inventory reentry from command dispatch is unassociated and does not consume")
                CommandFinal.Completed(true)
            }
            check(HostCommands.execute(player, request(1)).result is CommandFinal.Completed && calls == 1 && access.lastIntentSequence == 1L && !host.executing,
                "outer command settles once and releases its execution guard")
            var nested = false
            furnace.addListener {
                if (!nested) {
                    nested = true
                    check(HostCommands.execute(player, request(access.lastIntentSequence + 1)).result == CommandFinal.Rejected(CommandRejection.HOST_BUSY),
                        "command reentry from a real native slot callback cannot consume")
                }
            }
            check(HostInventoryActions.intentOnServer(player, intent(2)).status == 0 && nested && calls == 1 && access.lastIntentSequence == 2L &&
                !access.intentDispatch && !host.executing && menu.carried.count == 2 && furnace.getItem(0).isEmpty,
                "outer inventory callback is the only real mutation and resets its guard")
            val replacement = FurnaceMenu(menu.containerId, player.inventory, SimpleContainer(3), SimpleContainerData(4))
            switchTo = replacement
            capture.trace.clear()
            val result = HostCommands.execute(player, request(3))
            check(result.stock == null && capture.trace.isEmpty() && calls == 2 && !host.executing && replacement.carried.isEmpty,
                "callback replacing Menu with same ID never associates old command with replacement stock")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun afIntentExceptionCorrectsBeforeReplyWithoutReplayOrLeakedGuards(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val furnace = SimpleContainer(3)
            var callbacks = 0; var thrown = false
            val menu = object : FurnaceMenu(7, player.inventory, furnace, SimpleContainerData(4)) {
                override fun clicked(slot: Int, button: Int, action: ClickType, sender: net.minecraft.world.entity.player.Player) {
                    super.clicked(slot, button, action, sender)
                    callbacks++
                    if (!thrown) { thrown = true; error("AF native click already applied before failure") }
                }
            }
            player.containerMenu = menu
            player.inventory.setItem(9, box(3)); val bank = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            furnace.setItem(0, ItemStack(Items.IRON_ORE, 2))
            val access = CarriedContainerAccess.controller(menu)
            val stock = carriedStockSnapshot(player)
            val intent = HostInventoryIntent(menu.containerId, stock.epoch, stock.revision, 1, listOf(bank.token), 0, 0, ClickType.PICKUP, menu.stateId)
            val capture = ActionCapture(); menu.setSynchronizer(capture); capture.trace.clear()
            val replies = mutableListOf<HostStockReceipt>()
            val unsupported = HostCommands.execute(player, HostCommandModel.Request(menu.containerId,
                requireNotNull(access.commandHost).epoch, stock.epoch, stock.revision, 1, menu.stateId,
                "fixture:not_supported_here", 1, byteArrayOf()))
            check(unsupported.result == CommandFinal.Rejected(CommandRejection.UNAUTHORIZED) && access.lastIntentSequence == 0L &&
                callbacks == 0 && capture.trace.isEmpty() && !access.actions.executing,
                "custom native click policy rejects commands before consumption, execution or full")
            val sending = ServerReplyPort.current
            ServerReplyPort.current = object : ServerReplyPort {
                override fun send(sender: ServerPlayer, reply: com.nullsora.latticeui.shared.actions.ActionReply) {
                    if (sender === player && reply is HostStockReceipt && reply.sequence == 1L) {
                        capture.trace += "receipt"; replies += reply
                    }
                    sending.send(sender, reply)
                }
            }
            try {
                var failure: Throwable? = null
                try { HostInventoryActions.intentOnServer(player, intent) } catch (caught: Throwable) { failure = caught }
                check(failure != null && thrown && access.lastIntentSequence == 1L && !access.intentDispatch &&
                    !access.actions.executing && access.operationDepth == 0 && !access.authorized,
                    "native exception is rethrown after exactly consuming S and resetting distinct guards")
                check(capture.trace == listOf("full", "receipt") && replies.size == 1 && replies.single().nativeStateId >= 0,
                    "exception correction sends original Menu full before its one associated custom receipt")
                val beforeReplay = callbacks
                val refused = HostInventoryActions.intentOnServer(player, intent)
                check(refused.status == 4 && callbacks == beforeReplay && access.lastIntentSequence == 1L,
                    "unknown native effect cannot be replayed by repeating its sequence")
                val now = carriedStockSnapshot(player)
                val next = HostInventoryActions.intentOnServer(player, intent.copy(sequence = 2, revision = now.revision,
                    nativeStateId = menu.stateId, slot = -999, action = ClickType.THROW))
                check(next.status == 0 && access.lastIntentSequence == 2L && !access.actions.executing,
                    "a subsequent action is possible after exception cleanup without retrying the failed click")
                val oreCount = furnace.getItem(0).count + if (menu.carried.`is`(Items.IRON_ORE)) menu.carried.count else 0
                check(oreCount == 2 && player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 3,
                    "native failure and correction preserve real ore, source contents and unique cursor")
            } finally { ServerReplyPort.current = sending }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun afOriginalOwnerIsCheckedAfterNativeClickAndAfterFullSynchronizerCallback(helper: GameTestHelper) {
        for (inFull in listOf(false, true)) GameTestPlayers.withFurnace(helper) { player, menu, furnace ->
            player.inventory.setItem(9, box(3)); val bank = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            furnace.setItem(0, ItemStack(Items.IRON_ORE, 2))
            val access = CarriedContainerAccess.controller(menu); val host = requireNotNull(access.commandHost)
            val replacement = FurnaceMenu(menu.containerId, player.inventory, SimpleContainer(3), SimpleContainerData(4))
            var switched = false
            var armed = false
            fun switch() { if (armed && !switched) { switched = true; player.containerMenu = replacement } }
            val capture = ActionCapture { if (inFull) switch() }
            menu.setSynchronizer(capture); capture.trace.clear()
            val stock = carriedStockSnapshot(player)
            armed = true
            if (inFull) {
                val command = CommandDefinition("fixture:af_full_switch", "latticeui:inventory_controls", 1,
                    CommandCodecs.boolean, CommandCodecs.boolean, setOf(LayoutKind.SHARED_OVERLAY))
                var calls = 0
                ServerCommands.register(command) { _, value -> calls++; CommandFinal.Completed(value) }
                val result = HostCommands.execute(player, HostCommandModel.Request(menu.containerId, host.epoch, stock.epoch,
                    stock.revision, 1, menu.stateId, command.id, 1, command.parameters.encode(true)))
                check(result.stock == null && capture.trace == listOf("full") && calls == 1 && switched,
                    "native full callback cannot attach its old command receipt to a same-ID replacement Menu")
            } else {
                furnace.addListener { switch() }
                val result = HostInventoryActions.intentOnServer(player, HostInventoryIntent(menu.containerId, stock.epoch,
                    stock.revision, 1, listOf(bank.token), 0, 0, ClickType.PICKUP, menu.stateId))
                check(result.nativeStateId == -1 && result.status == 4 && capture.trace.isEmpty() && switched,
                    "real native click replacing Menu cannot produce an associated full/stock for the old Intent")
            }
            check(player.containerMenu === replacement && replacement.carried.isEmpty && !access.actions.executing &&
                !access.intentDispatch && access.operationDepth == 0,
                "replacement cursor is untouched and original guards settle after either completion path")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun afCompletionCannotBorrowFreshHostOrRetiredEpochOnTheSameMenu(helper: GameTestHelper) {
        GameTestPlayers.withFurnace(helper) { player, menu, _ ->
            player.inventory.setItem(9, box(3)); GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val access = CarriedContainerAccess.controller(menu); val old = requireNotNull(access.commandHost)
            val stock = carriedStockSnapshot(player)
            val command = CommandDefinition("fixture:af_same_menu_rebind", "latticeui:inventory_controls", 1,
                CommandCodecs.boolean, CommandCodecs.boolean, setOf(LayoutKind.SHARED_OVERLAY))
            var calls = 0; var fresh = 0L
            ServerCommands.register(command) { _, value ->
                calls++
                if (calls == 1) {
                    HostCommands.retire(player, old.attach, old.epoch)
                    fresh = HostCommands.bind(player, menu.containerId, old.attach + 1).host
                    check(fresh > 0 && fresh != old.epoch && access.epoch == 0L && player.containerMenu === menu,
                        "callback really retires E and replaces H without replacing the native Menu")
                }
                CommandFinal.Completed(value)
            }
            val request = HostCommandModel.Request(menu.containerId, old.epoch, stock.epoch, stock.revision, 1,
                menu.stateId, command.id, 1, command.parameters.encode(true))
            val retired = HostCommands.execute(player, request)
            check(retired.stock == null && calls == 1 && !access.actions.executing && access.lastIntentSequence == 0L,
                "old completion cannot associate the same Menu's new H or retired E; reset does not leak its guard")
            check(HostCommands.execute(player, request.copy(host = fresh, epoch = 0, revision = 0, nativeStateId = menu.stateId)).result is CommandFinal.Completed &&
                calls == 2 && access.lastIntentSequence == 1L && menu.carried.isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 3,
                "fresh host starts its own order after the old completion with real source/cursor preserved")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun commandWaitsForEarlierNativeGestureAndReportsRealItemMutation(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(9, box(4))
            val bank = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val fifo = GameTestCarriedAccess.CommandFifo(player)
            val command = CommandDefinition("fixture:set_cell_name", "latticeui:inventory_controls", 1,
                CommandCodecs.pair(CommandCodecs.int(0, 35), CommandCodecs.pair(CommandCodecs.long(1, Long.MAX_VALUE), CommandCodecs.text(64))),
                CommandCodecs.pair(CommandCodecs.long(1, Long.MAX_VALUE), CommandCodecs.text(64)), setOf(LayoutKind.BACKPACK))
            var targetRevision = 1L
            ServerCommands.register(command) { context, (index, expectedAndName) ->
                val (expected, name) = expectedAndName
                val target = context.sender.inventory.getItem(index)
                when {
                    expected != targetRevision -> CommandFinal.Rejected(CommandRejection.STALE_TARGET)
                    !target.`is`(Items.APPLE) || target.count != 4 -> CommandFinal.Rejected(CommandRejection.TARGET_MISSING)
                    else -> {
                        target.set(DataComponents.CUSTOM_NAME, Component.literal(name))
                        targetRevision++
                        CommandFinal.Completed(targetRevision to target.get(DataComponents.CUSTOM_NAME)!!.string)
                    }
                }
            }
            var completed: CommandFinal<Pair<Long, String>>? = null
            fifo.click(bank.firstSlot)
            fifo.session.nativeCallback { fifo.click(12); true }
            val submitted = fifo.commands.submit(command, 12 to (1L to "after-fifo")) { completed = it }
            check(submitted is CommandSubmission.Queued, "semantic command is queued, not reported successful or unavailable")
            check(completed == null && player.inventory.getItem(12).isEmpty, "no optimistic completion before click receipt")
            fifo.acknowledge()
            check(player.inventory.getItem(12).count == 4 && completed == null &&
                !player.inventory.getItem(12).has(DataComponents.CUSTOM_NAME), "earlier native callback places apples before command")
            fifo.acknowledge()
            check(player.inventory.getItem(12).get(DataComponents.CUSTOM_NAME)?.string == "after-fifo" && completed == null,
                "real server command changes the actual item but its delayed receipt is not yet projected")
            fifo.acknowledge()
            check(completed == CommandFinal.Completed(2L to "after-fifo") && !fifo.session.busy, "only final authoritative state/revision completes command")
            check(player.containerMenu.carried.isEmpty && item(player.containerMenu, bank.firstSlot).isEmpty &&
                player.inventory.getItem(12).count == 4, "real inventory and cursor conserve all four apples")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun commandOnlyHostPromotesWithoutResettingTheSharedSequence(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(12, ItemStack(Items.APPLE, 4))
            val command = CommandDefinition("fixture:command_only_name", "latticeui:inventory_controls", 1,
                CommandCodecs.text(64), CommandCodecs.text(64), setOf(LayoutKind.BACKPACK))
            ServerCommands.register(command) { context, name ->
                context.sender.inventory.getItem(12).set(DataComponents.CUSTOM_NAME, Component.literal(name))
                CommandFinal.Completed(name)
            }
            val fifo = GameTestCarriedAccess.CommandFifo(player)
            check(!CarriedContainerAccess.ownsInteractions(player.containerMenu) && player.containerMenu.slots.size == 46 &&
                CarriedContainerAccess.accesses(player).isEmpty(), "command qualification allocates no bank and does not own inventory interactions")
            var completed: CommandFinal<String>? = null
            check(fifo.commands.submit(command, "lightweight") { completed = it } is CommandSubmission.Queued, "command-only action queues")
            check(completed == null, "command-only acknowledgement is also deferred")
            fifo.acknowledge()
            check(completed == CommandFinal.Completed("lightweight"), "typed command-only reply is delivered")
            player.inventory.setItem(9, box(2))
            val bank = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            fifo.promote()
            fifo.click(bank.firstSlot)
            fifo.acknowledge()
            check(player.containerMenu.carried.count == 2 && fifo.lastSequence == 2L,
                "promotion preserves the same action sequence, with the next real click at S=2")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun retiredCommandHostCannotReviveWhenTheInventoryMenuObjectIsReused(helper: GameTestHelper) {
        GameTestPlayers.run(helper) { players ->
            val player = players.create()
            val foreign = players.create()
            val menu = player.inventoryMenu
            player.inventory.setItem(12, ItemStack(Items.APPLE, 4))
            foreign.inventory.setItem(12, ItemStack(Items.CARROT, 2))
            val command = CommandDefinition("fixture:host_lifetime", "latticeui:inventory_controls", 1,
                CommandCodecs.text(64), CommandCodecs.text(64), setOf(LayoutKind.BACKPACK))
            var calls = 0
            ServerCommands.register(command) { context, name ->
                calls++
                context.sender.inventory.getItem(12).set(DataComponents.CUSTOM_NAME, Component.literal(name))
                CommandFinal.Completed(name)
            }
            val old = HostCommands.bind(player, menu.containerId, 11)
            fun request(host: Long, sequence: Long) = HostCommandModel.Request(menu.containerId, host, 0, 0, sequence, menu.stateId,
                command.id, command.schemaVersion, command.parameters.encode("authorized"))
            check(old.host > 0 && HostCommands.execute(player, request(0, 1)).result is CommandFinal.Rejected,
                "epoch zero is never a command qualification")
            check(HostCommands.execute(foreign, request(old.host, 1)).result is CommandFinal.Rejected && calls == 0,
                "another sender cannot adopt the first player's qualification")
            check(HostCommands.execute(player, request(old.host, 1)).result is CommandFinal.Completed && calls == 1, "qualified action really mutates its sender")
            check(HostCommands.execute(player, request(old.host, 1)).result is CommandFinal.Rejected && calls == 1, "duplicate action never replays")
            player.doCloseContainer()
            check(player.containerMenu === menu, "InventoryMenu object and container ID are actually reused")
            val fresh = HostCommands.bind(player, menu.containerId, 12)
            check(fresh.host > 0 && fresh.host != old.host, "same native menu gets new H")
            check(HostCommands.bind(player, menu.containerId, 11).host == 0L &&
                HostCommands.execute(player, request(old.host, 2)).result is CommandFinal.Rejected && calls == 1,
                "old bind and old semantic action cannot regain authority")
            HostCommands.retire(player, 11, old.host)
            check(HostCommands.execute(player, request(fresh.host, 1)).result is CommandFinal.Completed && calls == 2 &&
                !foreign.inventory.getItem(12).has(DataComponents.CUSTOM_NAME), "late retire does not end new host or mutate a different player")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun retiredSharedHostCanBindFreshAuthorityToTheSameStillValidNativeMenu(helper: GameTestHelper) {
        GameTestPlayers.withFurnace(helper) { player, menu, _ ->
            player.inventory.setItem(12, ItemStack(Items.APPLE, 4))
            val command = CommandDefinition("fixture:shared_host_return", "latticeui:inventory_controls", 1,
                CommandCodecs.text(64), CommandCodecs.text(64), setOf(LayoutKind.SHARED_OVERLAY))
            var calls = 0
            ServerCommands.register(command) { context, name ->
                check(context.sender === player && context.menu === menu, "adapter receives the actual player and native menu")
                calls++
                context.sender.inventory.getItem(12).set(DataComponents.CUSTOM_NAME, Component.literal(name))
                CommandFinal.Completed(name)
            }
            val old = HostCommands.bind(player, menu.containerId, 1)
            check(old.host > 0, "original shared host is actually qualified")
            val stale = HostCommandModel.Request(menu.containerId, old.host, 0, 0, 1, menu.stateId,
                command.id, command.schemaVersion, command.parameters.encode("stale"))
            HostCommands.retire(player, old.attach, old.host)
            check(player.containerMenu === menu && menu.stillValid(player), "client host retirement leaves the actual native menu current and valid")
            check(HostCommands.execute(player, stale).result is CommandFinal.Rejected, "retired H immediately loses its command authority")
            val fresh = HostCommands.bind(player, menu.containerId, 2)
            check(fresh.host > 0 && fresh.host != old.host, "same still-valid shared Menu must accept a fresh host qualification")
            check(HostCommands.bind(player, menu.containerId, old.attach).host == 0L, "old attach cannot resurrect its retired H")
            HostCommands.retire(player, old.attach, old.host)
            check(HostCommands.execute(player, stale).result is CommandFinal.Rejected && calls == 0, "late old action cannot enter the fresh host")
            val result = HostCommands.execute(player, stale.copy(host = fresh.host, parameters = command.parameters.encode("fresh")))
            check(result.result is CommandFinal.Completed && calls == 1 &&
                player.inventory.getItem(12).get(DataComponents.CUSTOM_NAME)?.string == "fresh" && player.inventory.getItem(12).count == 4,
                "late old Retire leaves fresh H able to execute a real native item mutation")
            check(player.containerMenu === menu && menu.carried.isEmpty && !CarriedContainerAccess.ownsInteractions(menu),
                "command-only return does not replace the Menu, cursor or inventory management phase")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun retiringManagedSharedHostPreservesNativeStockAndRequiresFreshRestoreAuthority(helper: GameTestHelper) {
        GameTestPlayers.withFurnace(helper) { player, menu, _ ->
            val originals = menu.slots.toList()
            player.inventory.setItem(9, box(5))
            val oldBank = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val oldHost = CarriedContainerAccess.controller(menu).commandHost!!
            val picked = GameTestCarriedAccess.receipt(player, listOf(oldBank.token), oldBank.firstSlot, 1, ClickType.PICKUP, menu.containerId)
            check(picked.status == 0 && menu.carried.count == 3 && item(menu, oldBank.firstSlot).count == 2,
                "real shared-host pickup splits five apples into bank two and the sole native cursor three")
            val staleClick = com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets.Intent(menu.containerId, picked.stock.epoch,
                picked.stock.revision, picked.sequence + 1, listOf(oldBank.token), oldBank.firstSlot, 0, ClickType.PICKUP, menu.stateId)
            HostCommands.retire(player, oldHost.attach, oldHost.epoch)
            check(player.containerMenu === menu && menu.stillValid(player) && !CarriedContainerAccess.ownsInteractions(menu) &&
                CarriedContainerAccess.externalSlots(menu).isEmpty() && CarriedContainerAccess.accesses(player).isEmpty(),
                "retirement ends H/E and releases every bank without declaring the real Menu closed")
            check(menu.carried.`is`(Items.APPLE) && menu.carried.count == 3 && player.inventoryMenu.carried.isEmpty &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 2,
                "only vanilla native close can dispose of the cursor; retirement preserves committed source contents")
            check(GameTestCarriedAccess.inventoryIntent(player, staleClick).status != 0 &&
                !GameTestCarriedAccess.readyOnServer(player, oldBank.token, menu.containerId, picked.stock.epoch),
                "retired epoch, token and click cannot revive the old bank")
            val fresh = HostCommands.bind(player, menu.containerId, oldHost.attach + 1)
            check(fresh.host > 0 && fresh.host != oldHost.epoch && !CarriedContainerAccess.ownsInteractions(menu),
                "fresh H alone grants neither the old bank nor inventory management")
            val restored = GameTestCarriedAccess.savedRestoreOnServer(player, 2)
            val restoredBank = restored.results.single()
            check(restoredBank.status == 0 && restoredBank.token != oldBank.token && restored.epoch > 0 && restored.epoch != picked.stock.epoch &&
                GameTestCarriedAccess.batchReadyOnServer(player, 2, listOf(restoredBank.token)),
                "only explicit production restore and Ready establish a new inventory epoch/token")
            val active = CarriedContainerAccess.accesses(player).single()
            HostCommands.retire(player, oldHost.attach, oldHost.epoch)
            check(active.token == restoredBank.token && item(menu, active.firstSlot).count == 2 && menu.carried.count == 3,
                "late old Retire cannot revoke the restored bank or touch the cursor")
            val merged = GameTestCarriedAccess.receipt(player, listOf(active.token), active.firstSlot, 0, ClickType.PICKUP, menu.containerId)
            check(merged.status == 0 && merged.sequence == 1L && menu.carried.isEmpty && item(menu, active.firstSlot).count == 5 &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 5,
                "fresh host restarts its own sequence and native merging conserves all five apples")
            check(menu.slots.size == originals.size && originals.indices.all { menu.slots[it] === originals[it] },
                "retirement and restore never replace or append the native Slot table")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun backpackNativePageClosesExactBanksBeforeRetireAndRestoresOnlyEligibleSources(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            val originals = menu.slots.toList()
            for (source in 9..11) player.inventory.setItem(source, box(source))
            val retained = GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val discarded = GameTestCarriedAccess.openReadyOnServer(player, 10, 2)
            val moved = GameTestCarriedAccess.openReadyOnServer(player, 11, 3)
            val old = requireNotNull(CarriedContainerAccess.controller(menu).commandHost)
            val epoch = carriedStockSnapshot(player).epoch
            for ((bank, restore) in listOf(retained to true, discarded to false, moved to true)) {
                val close = CarriedAccessModel.Close(bank.token, restore, menu.containerId, epoch)
                val closed = CarriedRequests.closeOnServer(player, close)
                check(closed.token == bank.token && closed.epoch == epoch && !CarriedContainerAccess.hasToken(player, bank.token),
                    "exact Close answers and revokes each old bank before Retire")
            }
            HostCommands.retire(player, old.attach, old.epoch)
            check(player.containerMenu === menu && menu.stillValid(player) && menu.carried.isEmpty &&
                !CarriedContainerAccess.ownsInteractions(menu) && CarriedContainerAccess.externalSlots(menu).isEmpty(),
                "page retirement leaves the same actual Menu, stock and empty cursor, but no old authority")
            player.inventory.setItem(12, player.inventory.removeItemNoUpdate(11))

            val fresh = HostCommands.bind(player, menu.containerId, old.attach + 1)
            check(fresh.host > 0 && fresh.host != old.epoch, "return qualifies a new host on the same Menu")
            val saved = CarriedRequests.savedRestoreOnServer(player, CarriedAccessModel.SavedRestore(4, menu.containerId, 0, fresh.host))
            val candidate = saved.results.single { it.status == 0 }
            check(candidate.source == mainSource(9) && candidate.token != retained.token &&
                saved.epoch > 0 && saved.epoch != epoch, "fresh SavedRestore cannot revive a closed-without-restore or moved source")
            check(CarriedContainerAccess.externalSlots(menu).isEmpty() &&
                !CarriedRequests.readyOnServer(player, CarriedAccessModel.Ready(retained.token, menu.containerId, epoch)),
                "the retired token stays inert and the fresh reservation is not a visible Slot")
            check(CarriedRequests.batchReadyOnServer(player, CarriedAccessModel.BatchReady(4, listOf(candidate.token), menu.containerId, saved.epoch)),
                "only the fresh batch activation may expose the restored bank")
            val active = CarriedContainerAccess.accesses(player).single()
            check(active.token == candidate.token && item(menu, active.firstSlot).count == 9 && menu.carried.isEmpty &&
                menu.slots.size == originals.size && originals.indices.all { menu.slots[it] === originals[it] },
                "fresh stock is the real retained source; native Slot table and cursor were not replaced")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun actualSharedMenuCloseAndInvalidationRemainTerminalAfterClientRetirement(helper: GameTestHelper) {
        for (directRemoved in listOf(true, false)) GameTestPlayers.withFurnace(helper) { player, menu, _ ->
            val old = HostCommands.bind(player, menu.containerId, 1)
            check(old.host > 0, "shared host starts qualified before actual close")
            HostCommands.retire(player, old.attach, old.host)
            if (directRemoved) menu.removed(player) else player.doCloseContainer()
            if (directRemoved) check(player.containerMenu === menu && menu.stillValid(player),
                "native removed is observed even before the caller replaces this still-valid Menu reference")
            check(HostCommands.bind(player, menu.containerId, 2).host == 0L, "actual native close is not an invitation to rebind")
            player.containerMenu = menu // Deliberate stale-reference revival attempt, not a legal native opening.
            check(HostCommands.bind(player, menu.containerId, 3).host == 0L,
                "making a truly closed Menu current again cannot clear its terminal close marker")
        }
        GameTestPlayers.withRealFurnace(helper) { player, menu, _ ->
            val old = HostCommands.bind(player, menu.containerId, 1)
            check(old.host > 0, "real furnace target qualifies before invalidation")
            HostCommands.retire(player, old.attach, old.host)
            helper.setBlock(BlockPos.ZERO, Blocks.AIR)
            check(!menu.stillValid(player) && HostCommands.bind(player, menu.containerId, 2).host == 0L,
                "a removed real block target cannot gain fresh authority merely because its Menu stays current")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun returningSharedHostDoesNotAuthorizeAnotherPlayerOrAnotherMenuWithTheSameContainerId(helper: GameTestHelper) {
        GameTestPlayers.run(helper) { players ->
            val player = players.create()
            val foreign = players.create()
            val menu = FurnaceMenu(7, player.inventory, SimpleContainer(3), SimpleContainerData(4))
            val foreignMenu = FurnaceMenu(7, foreign.inventory, SimpleContainer(3), SimpleContainerData(4))
            player.containerMenu = menu
            foreign.containerMenu = foreignMenu
            player.inventory.setItem(12, ItemStack(Items.APPLE, 4))
            foreign.inventory.setItem(12, ItemStack(Items.CARROT, 2))
            val command = CommandDefinition("fixture:shared_return_isolation", "latticeui:inventory_controls", 1,
                CommandCodecs.text(64), CommandCodecs.text(64), setOf(LayoutKind.SHARED_OVERLAY))
            var calls = 0
            ServerCommands.register(command) { context, name ->
                calls++
                context.sender.inventory.getItem(12).set(DataComponents.CUSTOM_NAME, Component.literal(name))
                CommandFinal.Completed(name)
            }
            val old = HostCommands.bind(player, 7, 1)
            val other = HostCommands.bind(foreign, 7, 1)
            check(old.host > 0 && other.host > 0 && old.host != other.host, "both real players independently qualify same-ID native Menus")
            HostCommands.retire(player, old.attach, old.host)
            val fresh = HostCommands.bind(player, 7, 2)
            check(fresh.host > 0, "original player returns with fresh H")
            fun request(host: Long) = HostCommandModel.Request(7, host, 0, 0, 1, menu.stateId, command.id, 1, command.parameters.encode("isolated"))
            check(HostCommands.execute(foreign, request(fresh.host)).result is CommandFinal.Rejected && calls == 0,
                "same container ID never lets a different sender borrow returning host authority")
            HostCommands.retire(foreign, old.attach, old.host)
            check(HostCommands.execute(foreign, request(other.host)).result is CommandFinal.Completed && calls == 1 &&
                !player.inventory.getItem(12).has(DataComponents.CUSTOM_NAME), "foreign old Retire cannot kill the other player's own qualified host")
            HostCommands.retire(player, fresh.attach, fresh.host)
            val replacement = FurnaceMenu(7, player.inventory, SimpleContainer(3), SimpleContainerData(4))
            player.containerMenu = replacement
            val replacementHost = HostCommands.bind(player, 7, 3)
            check(replacementHost.host > 0 && replacementHost.host != fresh.host &&
                HostCommands.execute(player, request(fresh.host)).result is CommandFinal.Rejected && calls == 1,
                "same-ID replacement Menu never adopts the previous object's H")
            player.containerMenu = menu // The retired Menu was actually replaced and observed before this invalid reuse.
            check(menu.stillValid(player) && HostCommands.bind(player, 7, 4).host == 0L,
                "host retirement must retain lifecycle tracking until true replacement makes the old Menu terminal")
        }
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun retiredSharedHostCannotBindAfterActualDeathOrDisconnect(helper: GameTestHelper) {
        for (disconnect in listOf(false, true)) GameTestPlayers.withFurnace(helper) { player, menu, _ ->
            val old = HostCommands.bind(player, menu.containerId, 1)
            check(old.host > 0, "shared host qualified before terminal player lifecycle")
            HostCommands.retire(player, old.attach, old.host)
            if (disconnect) {
                player.connection.onDisconnect(DisconnectionDetails(Component.literal("shared host retirement test")))
                check(player.hasDisconnected(), "real native disconnect was processed")
            } else {
                player.health = 0f
                player.die(player.damageSources().genericKill())
                check(!player.isAlive, "real native death was processed")
            }
            check(HostCommands.bind(player, menu.containerId, 2).host == 0L,
                "a terminal player cannot use presentation retirement to establish another H")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun unqualifiedInventoryPromotionCannotAdoptAReusedCommandOnlyHost(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(9, box(3))
            val menu = player.inventoryMenu
            val old = HostCommands.bind(player, menu.containerId, 21)
            check(old.host > 0, "old command-only qualification exists")
            player.doCloseContainer()
            val fresh = HostCommands.bind(player, menu.containerId, 22)
            check(fresh.host > 0 && fresh.host != old.host, "reused menu has a new command-only host")
            val denied = GameTestCarriedAccess.openOnServer(player,
                com.nullsora.latticeui.protocol.carried.CarriedContainerPackets.Open(mainSource(9), 1, menu.containerId, 0))
            check(denied.status != 0 && CarriedContainerAccess.accesses(player).isEmpty() && !CarriedContainerAccess.ownsInteractions(menu),
                "epoch-zero Open cannot enter the replacement host without its H")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun failedCommandReportsPossibleEffectsAndDoesNotRetryItsNativeMutation(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(9, box(3))
            GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            player.inventory.setItem(12, ItemStack(Items.APPLE, 4))
            val command = CommandDefinition("fixture:failing_mutation", "latticeui:inventory_controls", 1,
                CommandCodecs.text(64), CommandCodecs.text(64), setOf(LayoutKind.BACKPACK))
            var calls = 0
            ServerCommands.register(command) { context, name ->
                calls++
                context.sender.inventory.getItem(12).set(DataComponents.CUSTOM_NAME, Component.literal(name))
                throw AssertionError("fixture callback failed after its native setter")
            }
            val fifo = GameTestCarriedAccess.CommandFifo(player)
            var final: CommandFinal<String>? = null
            check(fifo.commands.submit(command, "already-applied") { final = it } is CommandSubmission.Queued, "failure begins as a submission, not a success")
            check(calls == 1 && final == null, "provider executed once but receipt is not yet projected")
            fifo.acknowledge()
            val rejected = final as? CommandFinal.Rejected
            check(rejected?.mayHaveApplied == true && rejected.refreshRequired && calls == 1 && !fifo.session.busy,
                "callback failure is explicitly uncertain and never automatically retries")
            check(fifo.stock.playerInventory[12].get(DataComponents.CUSTOM_NAME)?.string == "already-applied" &&
                player.inventory.getItem(12).count == 4 && player.containerMenu.carried.isEmpty,
                "associated authoritative stock retains the real mutation instead of pretending rollback")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun commandAdapterRejectsInvalidParametersMissingTargetsAndStaleRevisionsBeforeMutation(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(12, ItemStack(Items.APPLE, 4).apply { set(DataComponents.REPAIR_COST, 1) })
            val command = CommandDefinition("fixture:validated_state", "latticeui:inventory_controls", 1,
                CommandCodecs.pair(CommandCodecs.int(0, 35), CommandCodecs.pair(CommandCodecs.long(1, 1000), CommandCodecs.boolean)),
                CommandCodecs.pair(CommandCodecs.long(1, 1000), CommandCodecs.boolean), setOf(LayoutKind.BACKPACK))
            var mutations = 0
            ServerCommands.register(command) { context, (index, expectedAndDesired) ->
                val (expected, desired) = expectedAndDesired
                val target = context.sender.inventory.getItem(index)
                val revision = target.getOrDefault(DataComponents.REPAIR_COST, 0).toLong()
                when {
                    index !in 12..13 -> CommandFinal.Rejected(CommandRejection.UNAUTHORIZED)
                    target.isEmpty || !target.`is`(Items.APPLE) -> CommandFinal.Rejected(CommandRejection.TARGET_MISSING)
                    expected != revision -> CommandFinal.Rejected(CommandRejection.STALE_TARGET)
                    else -> {
                        mutations++
                        target.set(DataComponents.REPAIR_COST, (revision + 1).toInt())
                        if (desired) target.set(DataComponents.CUSTOM_NAME, Component.literal("rendered")) else target.remove(DataComponents.CUSTOM_NAME)
                        CommandFinal.Completed((revision + 1) to desired)
                    }
                }
            }
            val host = GameTestCarriedAccess.host(player)
            var sequence = 0L
            val capture = ActionCapture(); player.containerMenu.setSynchronizer(capture); capture.trace.clear()
            fun send(bytes: ByteArray, id: String = command.id, schema: Int = 1): HostCommandModel.Result {
                capture.trace.clear()
                val result = HostCommands.execute(player,
                    HostCommandModel.Request(0, host, 0, 0, ++sequence, player.containerMenu.stateId, id, schema, bytes))
                val access = CarriedContainerAccess.controller(player.containerMenu)
                check(access.lastIntentSequence == sequence && !access.actions.executing && !access.intentDispatch && capture.trace == listOf("full"),
                    "each qualified parameter/target/schema/handler result consumes exactly once, resets guards and sends one original native full")
                return result
            }
            val valid = command.parameters.encode(12 to (1L to true))
            val malformed = valid.copyOf().also { it[it.lastIndex] = 2 }
            check(send(malformed).result == CommandFinal.Rejected(CommandRejection.INVALID_PARAMETERS) && mutations == 0,
                "non-boolean wire value is rejected before provider mutation")
            val accepted = send(valid).result as? CommandFinal.Completed
            check(accepted != null && command.reply.decode(accepted.reply) == (2L to true) && mutations == 1,
                "typed reply contains the authoritative real item revision and desired state")
            check(send(command.parameters.encode(12 to (1L to false))).result == CommandFinal.Rejected(CommandRejection.STALE_TARGET) && mutations == 1,
                "adapter re-resolves the current real target revision rather than blindly toggling")
            check(send(command.parameters.encode(13 to (1L to false))).result == CommandFinal.Rejected(CommandRejection.TARGET_MISSING) &&
                send(command.parameters.encode(0 to (1L to false))).result == CommandFinal.Rejected(CommandRejection.UNAUTHORIZED),
                "missing and unauthorized semantic addresses are distinct refusals")
            check(send(valid, id = "fixture:missing_handler").result == CommandFinal.Rejected(CommandRejection.UNAVAILABLE) &&
                send(valid, schema = 2).result == CommandFinal.Rejected(CommandRejection.PROTOCOL_MISMATCH) && mutations == 1,
                "actual handler presence and exact schema, not installed mod IDs, determine availability")
            check(player.inventory.getItem(12).count == 4 && player.inventory.getItem(12).get(DataComponents.REPAIR_COST) == 2 &&
                player.containerMenu.carried.isEmpty && CarriedContainerAccess.accesses(player).isEmpty(), "all refusals preserve real inventory and create no bank")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun bindingAReplacementMenuRetiresThePreviousManagedHostBeforeTheNextTick(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            player.inventory.setItem(9, box(3))
            val oldMenu = FurnaceMenu(7, player.inventory, SimpleContainer(3), SimpleContainerData(4))
            player.containerMenu = oldMenu
            GameTestCarriedAccess.openReadyOnServer(player, 9, 1)
            val oldHost = CarriedContainerAccess.controller(oldMenu).commandHost!!
            check(CarriedContainerAccess.ownsInteractions(oldMenu) && CarriedContainerAccess.externalSlots(oldMenu).isNotEmpty(), "old shared host owns a real managed bank")
            val freshMenu = FurnaceMenu(7, player.inventory, SimpleContainer(3), SimpleContainerData(4))
            player.containerMenu = freshMenu // A foreign opener replaced the actual Menu before Post tick.
            val fresh = HostCommands.bind(player, 7, oldHost.attach + 1)
            check(fresh.host > 0 && fresh.host != oldHost.epoch && !CarriedContainerAccess.ownsInteractions(oldMenu) &&
                CarriedContainerAccess.externalSlots(oldMenu).isEmpty(), "new binding must not overwrite transientHost and strand old bank/source registrations")
            check(!CarriedContainerAccess.ownsInteractions(freshMenu) && player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 3,
                "replacement command-only qualification preserves contents and does not activate a new bank")
        }
        helper.succeed()
    }

    private fun open(player: ServerPlayer, source: Int): CarriedContainerAccess.Access {
        val token = CarriedContainerAccess.open(player, mainSource(source))
        check(token != 0L, "source $source authorizes")
        return CarriedContainerAccess.accesses(player).single { it.token == token }
    }

    private fun click(player: ServerPlayer, tokens: List<Long>, slot: Int, button: Int, type: ClickType) {
        check(GameTestCarriedAccess.intent(player, tokens, slot, button, type), "$type at $slot is authorized")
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
            check(GameTestCarriedAccess.intent(player, listOf(c.token, b.token), 13, 0, ClickType.PICKUP_ALL), "production double collect Intent executes")
            check(menu.carried.count == 64 && player.inventory.getItem(12).isEmpty &&
                item(menu, b.firstSlot).isEmpty && item(menu, c.firstSlot).count == 7,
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
                1 -> {
                    val receipt = GameTestCarriedAccess.receipt(player, tokens, 11, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT)
                    check(receipt.status == 4 && receipt.stock.banks.map { it.token } == tokens.take(2) && receipt.stock.cursor.count == 17,
                        "source enrollment rejects the now-revoked intent and returns associated sibling/cursor authority")
                }
                2 -> player.inventory.getItem(11).shrink(1)
            }
            val ended = accesses[if (interruption == 0) 1 else 2]
            val siblings = tokens.filter { it != ended.token }
            check(CarriedContainerAccess.accesses(player).map { it.token } == siblings && menu.carried.count == 17 &&
                listOf(12, 47, 74, 101).all { item(menu, it).isEmpty } &&
                (9..10).map { player.inventory.getItem(it).get(DataComponents.CONTAINER) } == saved &&
                player.enderChestInventory.getItem(0).count == 7,
                "replacement, source enrollment or source count change cancels the entire uncommitted multi-bank drag")
            check(!GameTestCarriedAccess.intent(player, tokens, -999, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT) &&
                !GameTestCarriedAccess.intent(player, tokens, 47, 0, ClickType.PICKUP) &&
                !GameTestCarriedAccess.readyOnServer(player, ended.token),
                "late drag, click and Ready cannot regain the revoked access")
            CarriedContainerAccess.close(player, ended.token)
            check(CarriedContainerAccess.interactionSlot(menu, ended.firstSlot) == null && menu.carried.count == 17,
                "revoked real slots are unusable and late Close cannot lose the cursor")
            click(player, siblings, 48, 0, ClickType.PICKUP)
            check(menu.carried.isEmpty && item(menu, 48).count == 17 &&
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
                CarriedContainerAccess.interactionSlot(menu, ended.firstSlot) == null &&
                player.enderChestInventory.getItem(0).count == 7 && item(menu, opened[1].firstSlot).count == 6,
                "only the moved source ends; native drops/transfers never alter sibling stocks or the real ender inventory")
            check(!GameTestCarriedAccess.intent(player, tokens, opened[1].firstSlot, 0, ClickType.PICKUP), "old complete token set is stale")
            click(player, siblings, opened[1].firstSlot, 1, ClickType.PICKUP)
            check(menu.carried.`is`(Items.CARROT) && menu.carried.count == 3 && item(menu, opened[1].firstSlot).count == 3,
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
                check(menu.carried.count == 64 && player.inventory.getItem(12).isEmpty && item(menu, 46).isEmpty &&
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
                    item(menu, 74).count == 64 && item(menu, 47).count == 4 &&
                    player.inventory.getItem(13).`is`(Items.OAK_LOG) && player.inventory.getItem(13).count == 1 &&
                    player.enderChestInventory.getItem(1).`is`(Items.SUGAR) && player.enderChestInventory.getItem(1).count == 3 &&
                    item(menu, 73).count == 6 && player.enderChestInventory.getItem(0).count == 7 &&
                    CarriedContainerAccess.accesses(player).map { it.token } == tokens,
                    "68 planks, the remaining log, three crafted sugar and all sibling stocks retain native slots and authorization")
            } finally {
                NeoForge.EVENT_BUS.unregister(callback)
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun authorityFifoReceiptsKeepOpenOrderAfterBankReuseInBothCollectDirections(helper: GameTestHelper) {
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
            val menu = player.inventoryMenu
            val siblings = CarriedContainerAccess.externalSlots(menu).filter { it.index >= b.firstSlot }
            CarriedContainerAccess.close(player, a.token)
            check(CarriedContainerAccess.interactionSlot(menu, a.firstSlot) == null, "closed bank has no interaction Slot")
            val c = open(player, 12)
            check(c.bankId == a.bankId && b.token < ender.token && ender.token < c.token, "accepted tokens encode B, ender, C order rather than bank order")
            player.inventory.setItem(13, ItemStack(Items.APPLE, 3))
            menu.carried = ItemStack(Items.APPLE, 40)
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
            val serverSlots = menu.slots.toList()
            // Real B local 1 is empty; virtual index 74 is occupied ender local 1.
            // This also proves that the clicked-target get retains its ORIGINAL index.
            val fifo = GameTestCarriedAccess.Fifo(player)
            fifo.submit(b.firstSlot + 1, button, ClickType.PICKUP_ALL)
            var releaseObserved = false
            fifo.session.nativeCallback { releaseObserved = true; check(fifo.stock.cursor.count == 64, "queued callback sees receipt-applied cursor"); true }
            check(fifo.stock.cursor.count == 40 && !releaseObserved && fifo.receipts.single().status == 0,
                "FIFO observer does not predict inventory and holds the later callback until the real handler receipt")
            val receipt = fifo.acknowledge()
            check(menu.carried.count == 64 && GameTestCarriedAccess.item(menu, b.firstSlot).isEmpty && player.enderChestInventory.getItem(0).isEmpty &&
                (if (button == 0) player.inventory.getItem(13).isEmpty && GameTestCarriedAccess.item(menu, c.firstSlot).count == 1
                else player.inventory.getItem(13).count == 1 && GameTestCarriedAccess.item(menu, c.firstSlot).isEmpty),
                "independent worked result conserves 65 apples with native forward/reverse B, ender, C scan")
            check(receipt.stock.banks.associate { it.bankId to it.token } == mapOf(b.bankId to b.token, ender.bankId to ender.token, c.bankId to c.token) &&
                receipt.stock.banks.size == 3 && receipt.stock.banks.all { it.items.size == 27 } &&
                ItemStack.matches(receipt.stock.cursor, menu.carried) && releaseObserved && !fifo.session.busy && menu.slots.size == 46 &&
                serverSlots.indices.all { menu.getSlot(it) === serverSlots[it] && menu.getSlot(it).index == it } &&
                siblings.all { CarriedContainerAccess.interactionSlot(menu, it.index) === it },
                "real receipt retains exact bank IDs/tokens, conserves cursor and releases FIFO; worked forward/reverse results prove B, ender, C candidate order")
            check(GameTestCarriedAccess.item(menu, c.firstSlot + 1).count == 2 && player.enderChestInventory.getItem(1).count == 3 &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == 4,
                "nonmatching stones and closed A's contents are untouched")
            check(queuedSlots.keys.containsAll(listOf(10, 12)), "native outward synchronization includes both server-committed source components")
            check(queuedSlots.keys.all { it < 46 } && ItemStack.matches(queuedCursor ?: ItemStack.EMPTY, menu.carried) &&
                receipt.stock.playerInventory.size == 41 && listOf(10, 12).all { ItemStack.matches(receipt.stock.playerInventory[it], player.inventory.getItem(it)) },
                "actual native synchronization and independent receipt include server-committed source components without virtual native deltas")
            CarriedContainerAccess.close(player, c.token)
            menu.carried = ItemStack(Items.APPLE, 50)
            click(player, listOf(b.token, ender.token), b.firstSlot + 1, 0, ClickType.PICKUP_ALL)
            check(menu.carried.count == if (button == 0) 50 else 51, "cleared C is excluded; only the reverse-case remaining base apple can participate")
            check(CarriedContainerAccess.interactionSlot(menu, c.firstSlot) == null &&
                com.nullsora.latticeui.server.carriedStockSnapshot(player).banks.map { it.token } == listOf(b.token, ender.token),
                "closing C removes it from actual authority candidates and future receipts without changing native behavior")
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
            check(menu.carried.count == 64 && item(menu, 46).count == 64, "cursor fills without taking A's full stack before partial stacks")
            if (button == 0) {
                check(player.inventory.getItem(12).count == 60 && player.inventory.getItem(13).isEmpty &&
                    item(menu, 47).isEmpty && item(menu, 73).isEmpty && item(menu, 99).isEmpty &&
                    player.enderChestInventory.getItem(0).isEmpty,
                    "pass 0 takes all 20 partial apples (including base), then pass 1 takes 4 from the first base full stack")
            } else {
                check(player.enderChestInventory.getItem(0).isEmpty && item(menu, 99).count == 1 &&
                    item(menu, 73).count == 4 && item(menu, 47).count == 3 &&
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
            check(listOf(12, 46, 73, 100).map { item(menu, it).count } + menu.carried.count == expected &&
                menu.getSlot(5).item.isEmpty && menu.getSlot(0).item.isEmpty,
                "native ${if (kind == 0) "even" else "one-per-slot"} drag clamps partial stacks, excludes armor/output, deduplicates A, and conserves 263 apples")
            check(player.inventory.getItem(9).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == expected[1] &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)!!.getStackInSlot(0).count == expected[2] &&
                player.enderChestInventory.getItem(0).count == expected[3], "drag commits each real backing independently")
            // Retain the apple remainder in a real base slot before testing a one-item native drag.
            click(player, tokens, 13, 0, ClickType.PICKUP)
            menu.carried = ItemStack(Items.RED_SHULKER_BOX)
            drag(player, tokens, kind, listOf(47, 74, 101, 5, 0))
            check(menu.carried.isEmpty && item(menu, 47).isEmpty && item(menu, 74).isEmpty &&
                player.enderChestInventory.getItem(1).`is`(Items.RED_SHULKER_BOX) &&
                menu.getSlot(5).item.isEmpty && menu.getSlot(0).item.isEmpty &&
                CarriedContainerAccess.accesses(player).map { it.token } == tokens,
                "native shulker nesting restrictions exclude both boxes while the ender cell accepts the sole item")
        }
        helper.succeed()
    }
}

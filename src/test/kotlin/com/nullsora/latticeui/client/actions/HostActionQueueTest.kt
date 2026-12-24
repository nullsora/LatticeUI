package com.nullsora.latticeui.client.actions
import com.nullsora.latticeui.api.client.commands.CommandSubmission
import com.nullsora.latticeui.api.client.recipe.ClientRecipeFillAction
import com.nullsora.latticeui.api.client.recipe.ClientRecipeFillPrompt
import com.nullsora.latticeui.api.client.recipe.RecipeFillOverlay
import com.nullsora.latticeui.api.commands.recipe.*
import com.nullsora.latticeui.client.session.RecipeWindowTarget
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.shared.catalog.ModuleType
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import org.lwjgl.glfw.GLFW
import java.util.UUID

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.neoforged.fml.loading.LoadingModList
import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.api.LayoutKind

/** Real shared FIFO, not a replacement inventory/gesture algorithm. */
class HostActionQueueTest {
    @Test
    fun `a dismissed or replaced fill prompt loses focus but still settles stock and delivers its report`() = withNativeWidgetAudio {
        val client = Minecraft.getInstance()
        val previous = client.screen
        val host = object : Screen(Component.empty()) {}
        val prompt = object : ClientRecipeFillPrompt {
            override var closed = false
            override fun tick(screen: Screen, ready: Boolean) = Unit
            override fun render(screen: Screen, graphics: GuiGraphics, mouseX: Int, mouseY: Int) = Unit
            override fun press(screen: Screen, mouseX: Double, mouseY: Double) = Unit
        }
        var live = true
        fun attach() = RecipeFillOverlay.attach(prompt) { live && client.screen === host }
        val commands = RecipeFillCommands.INVENTORY
        val query = RecipeFillQuery(ResourceLocation.parse("fixture:recipe"), RecipeFillAmount.SINGLE,
            RecipeFillScope(emptyList(), emptyList()))
        val report = RecipeFillReport(RecipeFillStatus.COMPLETE, 1, 1, 1)
        val preview = RecipeFillPreview(report, UUID(0, 1))
        fun submit(expectFocus: Boolean, beforeReceipt: () -> Unit) {
            live = true
            prompt.closed = false
            attach()
            val actions = HostActionSession({ 1 }, {}, {})
            actions.fifo.bind(7)
            actions.receiveStock(HostActionQueue.Receipt(7, 0, 0, 1, 0)) {}
            val port = actions.port(commands.moduleType, { true }, { CommandAvailability.Available })
            val events = mutableListOf<String>()
            val action = ClientRecipeFillAction(commands, query, port, { events += "focus" }) { true }
            var result: CommandFinal<RecipeFillReport>? = null
            assertTrue(action.fill(preview) { result = it; events += "result" } is CommandSubmission.Queued)
            beforeReceipt()
            assertTrue(actions.receiveSemantic(HostActionQueue.Receipt(7, 1, 1, 1, 0),
                CommandFinal.Completed(commands.fill.reply.encode(report))) { if (it) events += "stock" })
            assertEquals(CommandFinal.Completed(report), result)
            assertEquals(if (expectFocus) listOf("stock", "focus", "result") else listOf("stock", "result"), events)
            assertFalse(actions.fifo.busy)
        }
        try {
            client.screen = host
            submit(true) {}
            submit(false) { assertTrue(RecipeFillOverlay.key(host, GLFW.GLFW_KEY_ESCAPE)) }
            submit(false) { attach() } // Even the same prompt object now belongs to a different installation.
            assertTrue(RecipeFillOverlay.blocks(host))
            submit(false) { prompt.closed = true }
            submit(false) { live = false }
        } finally {
            prompt.closed = true
            RecipeFillOverlay.blocks(host)
            client.screen = previous
        }
    }

    @Test
    fun `only a current successful fill activates its covered window after stock and below pins`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR,
            ModuleType.INVENTORY_CRAFTING)).also { it.resize(900, 720) }
        val (main, bar, crafting) = layout.moduleViews.map { it.instanceId }
        assertTrue(layout.restoreModuleAt(crafting, 90.0, 90.0))
        assertTrue(layout.restoreModuleAt(main, 90.0, 90.0))
        assertTrue(layout.setWindowPinned(main, true))
        assertTrue(layout.activateWindow(bar))
        val commands = RecipeFillCommands.INVENTORY
        val target = requireNotNull(RecipeWindowTarget.capture(layout, commands.moduleType))
        val actions = HostActionSession({ 1 }, {}, {})
        actions.fifo.bind(7)
        actions.receiveStock(HostActionQueue.Receipt(7, 0, 0, 1, 0)) {}
        val port = actions.port(commands.moduleType, { target.current(layout) }, { CommandAvailability.Available })
        val query = RecipeFillQuery(ResourceLocation.parse("fixture:recipe"), RecipeFillAmount.SINGLE,
            RecipeFillScope(emptyList(), emptyList()))
        val action = ClientRecipeFillAction(commands, query, port, { result ->
            target.settle(layout, actions.deliveringCurrentReceipt, result)
        }) { true }
        val report = RecipeFillReport(RecipeFillStatus.COMPLETE, 1, 1, 1)
        val preview = RecipeFillPreview(report, UUID(0, 1))
        var sequence = 0L
        fun receive(payload: CommandFinal<ByteArray>, state: Int = 1, status: Int = 0) {
            sequence++
            val receipt = HostActionQueue.Receipt(7, sequence, sequence, state, status)
            assertFalse(actions.receiveSemantic(receipt.copy(sequence = sequence + 1), payload) { error("stale") })
            assertTrue(actions.receiveSemantic(receipt, payload) { assertEquals(bar, layout.activeWindowId) })
            assertFalse(actions.deliveringCurrentReceipt)
        }
        assertTrue(action.preview {} is CommandSubmission.Queued)
        receive(CommandFinal.Completed(commands.preview.reply.encode(preview)))
        assertEquals(bar, layout.activeWindowId)
        val complete = CommandFinal.Completed(commands.fill.reply.encode(report))
        assertTrue(action.fill(preview) {} is CommandSubmission.Queued)
        receive(complete, state = 2)
        assertEquals(bar, layout.activeWindowId)
        assertTrue(action.fill(preview) {} is CommandSubmission.Queued)
        receive(complete, status = 1)
        assertEquals(bar, layout.activeWindowId)
        assertTrue(action.fill(preview) {} is CommandSubmission.Queued)
        receive(CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED))
        assertEquals(bar, layout.activeWindowId)
        for (status in RecipeFillStatus.entries) {
            assertTrue(layout.activateWindow(bar))
            assertTrue(action.fill(preview) {} is CommandSubmission.Queued)
            receive(CommandFinal.Completed(commands.fill.reply.encode(report.copy(status = status))))
            val applied = status == RecipeFillStatus.COMPLETE || status == RecipeFillStatus.PARTIAL
            assertEquals(if (applied) crafting else bar, layout.activeWindowId)
            assertEquals(main, layout.windowAt(91.0, 91.0)?.instanceId)
        }
    }

    @Test
    fun `hidden minimized and replaced recipe windows cannot receive a late completion`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_CRAFTING))
            .also { it.resize(900, 720) }
        val (main, crafting) = layout.moduleViews.map { it.instanceId }
        fun capture() = RecipeWindowTarget.capture(layout, RecipeFillCommands.INVENTORY.moduleType)
        val success = CommandFinal.Completed(RecipeFillReport(RecipeFillStatus.COMPLETE, 1, 1, 1))
        val first = requireNotNull(capture())
        layout.toggleWindowsHidden()
        assertTrue(capture() == null)
        first.settle(layout, true, success)
        assertTrue(layout.windowsHidden)
        layout.toggleWindowsHidden()
        assertTrue(layout.activateWindow(main))
        first.settle(layout, true, success)
        assertEquals(main, layout.activeWindowId)
        val second = requireNotNull(capture())
        assertTrue(layout.minimizeModule(crafting))
        assertTrue(capture() == null)
        assertTrue(layout.restoreModule(crafting))
        assertTrue(layout.activateWindow(main))
        second.settle(layout, true, success)
        assertEquals(main, layout.activeWindowId)
        val third = requireNotNull(capture())
        layout.loadSaved(layout.savedModules())
        assertTrue(layout.activateWindow(main))
        third.settle(layout, true, success)
        assertEquals(main, layout.activeWindowId)
    }

    @Test
    fun `inventory expansion promotes the in-flight host without replaying or resetting input sequence`() {
        val commands = mutableListOf<HostActionQueue.Command<String>>()
        val queue = HostActionQueue({ 4 }, commands::add) {}
        queue.bind(11, stockRequired = false)
        queue.submit("expand")
        queue.nativeCallback { queue.submit("click"); true }
        val expand = commands.single()
        assertFalse(queue.receive(HostActionQueue.Receipt(19, 0, expand.sequence + 1, 4, 0), promote = true) {
            error("unrelated stock")
        })
        assertTrue(queue.receive(HostActionQueue.Receipt(19, 0, expand.sequence, 4, 0), promote = true) {
            assertEquals(1, commands.size, "Apply expansion before replaying native input")
            assertTrue(it)
        })
        val click = commands.last()
        assertEquals(19L, click.epoch)
        assertEquals(expand.sequence + 1, click.sequence)
        assertEquals(0L, click.revision)
    }

    @Test
    fun `typed read model mapping failure rejects only its port after authoritative stock application`() {
        val actions = HostActionSession({ 1 }, {}, {})
        actions.fifo.bind(7)
        actions.receiveStock(HostActionQueue.Receipt(7, 0, 0, 1, 0)) {}
        val brokenReply = CommandCodecs.boolean.map<String>({ throw AssertionError("failed read model mapping") }, { true })
        val definition = CommandDefinition("fixture:read_model_failure", "fixture:module", 1,
            CommandCodecs.boolean, brokenReply, setOf(LayoutKind.BACKPACK))
        val port = actions.port("fixture:module", { true }, { CommandAvailability.Available })
        var result: CommandFinal<String>? = null
        port.submit(definition, true) { result = it }
        var applied = false
        assertDoesNotThrow {
            actions.receiveSemantic(HostActionQueue.Receipt(7, 1, 1, 1, 0), CommandFinal.Completed(byteArrayOf(1))) { applied = true }
        }
        assertTrue(applied)
        assertEquals(CommandFinal.Rejected(CommandRejection.PROTOCOL_MISMATCH, true), result)
        assertTrue(port.availability(definition) is CommandAvailability.Unavailable)
        assertFalse(actions.fifo.busy)
    }
    @Test
    fun `retired host and replaced instance never project late replies into a new port`() {
        val definition = CommandDefinition("fixture:lifetime", "fixture:module", 1,
            CommandCodecs.boolean, CommandCodecs.boolean, setOf(LayoutKind.BACKPACK))
        var oldLive = true
        val old = HostActionSession({ 1 }, {}, {})
        old.fifo.bind(7)
        old.receiveStock(HostActionQueue.Receipt(7, 0, 0, 1, 0)) {}
        val oldResults = mutableListOf<CommandFinal<Boolean>>()
        val oldPort = old.port("fixture:module", { oldLive }, { CommandAvailability.Available })
        oldPort.submit(definition, true, oldResults::add)
        oldLive = false
        old.close()

        val fresh = HostActionSession({ 1 }, {}, {})
        fresh.fifo.bind(9)
        fresh.receiveStock(HostActionQueue.Receipt(9, 0, 0, 1, 0)) {}
        val results = mutableListOf<CommandFinal<Boolean>>()
        val freshPort = fresh.port("fixture:module", { true }, { CommandAvailability.Available })
        freshPort.submit(definition, false, results::add)
        val reply = CommandFinal.Completed(definition.reply.encode(true))
        assertFalse(old.receiveSemantic(HostActionQueue.Receipt(7, 1, 1, 1, 0), reply) { error("old stock") })
        assertTrue(oldResults.isEmpty() && results.isEmpty())
        assertTrue(oldPort.submit(definition, true) { error("old projection") } is CommandSubmission.LocalRejected)
        assertTrue(fresh.receiveSemantic(HostActionQueue.Receipt(9, 1, 1, 1, 0), CommandFinal.Completed(definition.reply.encode(false))) {})
        assertEquals(listOf(CommandFinal.Completed(false)), results)

        var instanceLive = true
        val instancePort = fresh.port("fixture:module", { instanceLive }, { CommandAvailability.Available })
        instancePort.submit(definition, true) { error("replaced instance projection") }
        instanceLive = false
        assertTrue(fresh.receiveSemantic(HostActionQueue.Receipt(9, 2, 2, 1, 0), reply) {})
        assertFalse(fresh.fifo.busy)
    }
    @Test
    fun `consumer callback failure cannot replay a command or prevent the next native input`() {
        val actions = HostActionSession({ 1 }, {}, {})
        actions.fifo.bind(7)
        actions.receiveStock(HostActionQueue.Receipt(7, 0, 0, 1, 0)) {}
        val definition = CommandDefinition("fixture:consumer_failure", "fixture:module", 1,
            CommandCodecs.boolean, CommandCodecs.boolean, setOf(LayoutKind.BACKPACK))
        val port = actions.port("fixture:module", { true }, { CommandAvailability.Available })
        var callbacks = 0
        port.submit(definition, true) { callbacks++; throw AssertionError("failed consumer") }
        var laterInput = false
        actions.fifo.nativeCallback { laterInput = true; true }
        assertDoesNotThrow {
            actions.receiveSemantic(HostActionQueue.Receipt(7, 1, 1, 1, 0), CommandFinal.Completed(definition.reply.encode(true))) {}
        }
        assertEquals(1, callbacks)
        assertTrue(laterInput)
        assertFalse(actions.fifo.busy)
    }
    @Test
    fun `unsolicited stock cannot settle a semantic action and its final applies stock before callback and next input`() {
        val sent = mutableListOf<HostActionQueue.Command<HostAction>>()
        val events = mutableListOf<String>()
        val actions = HostActionSession({ 1 }, { sent += it }, {})
        actions.fifo.bind(7)
        actions.receiveStock(HostActionQueue.Receipt(7, 0, 0, 1, 0)) {}
        val definition = CommandDefinition("fixture:sync", "fixture:module", 1,
            CommandCodecs.boolean, CommandCodecs.boolean, setOf(LayoutKind.BACKPACK))
        val port = actions.port("fixture:module", { true }, { CommandAvailability.Available })
        port.submit(definition, true) { events += "final:$it" }
        actions.fifo.nativeCallback { events += "later input"; true }
        val receipt = HostActionQueue.Receipt(7, 1, 1, 1, 0)
        assertFalse(actions.receiveStock(receipt) { events += "unsolicited sync" })
        assertTrue(actions.fifo.busy)
        assertTrue(events.isEmpty())
        assertTrue(actions.receiveSemantic(receipt, CommandFinal.Completed(definition.reply.encode(true))) { events += "stock" })
        assertEquals(listOf("stock", "final:Completed(reply=true)", "later input"), events)
        assertFalse(actions.receiveSemantic(receipt, CommandFinal.Completed(definition.reply.encode(true))) { error("duplicate") })
        assertEquals(1, sent.size)
    }
    @Test
    fun `authoritative click rejection settles queued commands instead of leaking pending submissions`() {
        val sent = mutableListOf<HostActionQueue.Command<HostAction>>()
        val actions = HostActionSession({ 1 }, { sent += it }, {})
        val fifo = actions.fifo
        fifo.bind(7)
        fifo.receive(HostActionQueue.Receipt(7, 0, 0, 1, 0)) {}
        fifo.submit(HostAction.Click(emptyList(), 0, 0, net.minecraft.world.inventory.ClickType.PICKUP))
        val definition = CommandDefinition("fixture:rejection", "fixture:module", 1,
            CommandCodecs.boolean, CommandCodecs.boolean, setOf(LayoutKind.BACKPACK))
        val port = actions.port("fixture:module", { true }, { CommandAvailability.Available })
        val results = mutableListOf<CommandFinal<Boolean>>()
        port.submit(definition, true, results::add)
        fifo.receive(HostActionQueue.Receipt(7, 1, 1, 1, 4)) {}
        assertEquals(listOf(CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED)), results)
        assertEquals(1, sent.size, "discarded semantic input never executes after rejected gesture")
        assertTrue(port.submit(definition, false) {} is CommandSubmission.Queued)
    }
    @Test
    fun `geometry retires deferred coordinates but not an already submitted semantic command`() {
        val sent = mutableListOf<HostActionQueue.Command<HostAction>>()
        val actions = HostActionSession({ 1 }, { sent += it }, {})
        val fifo = actions.fifo
        fifo.bind(7)
        fifo.receive(HostActionQueue.Receipt(7, 0, 0, 1, 0)) {}
        fifo.submit(HostAction.Click(emptyList(), 0, 0, net.minecraft.world.inventory.ClickType.PICKUP))
        fifo.nativeCallback { error("retired coordinate callback must not run") }
        val definition = CommandDefinition("fixture:geometry", "fixture:module", 1,
            CommandCodecs.boolean, CommandCodecs.boolean, setOf(LayoutKind.BACKPACK))
        val port = actions.port("fixture:module", { true }, { CommandAvailability.Available })
        assertTrue(port.submit(definition, true) {} is CommandSubmission.Queued)
        fifo.cancelNativeCallbacks()
        fifo.receive(HostActionQueue.Receipt(7, 1, 1, 1, 0)) {}
        assertEquals(2, sent.size, "semantic intent survives geometry invalidation")
        assertTrue(sent.last().intent is HostAction.Semantic)
    }
    @Test
    fun `callback exception cancels uncommitted intents and releases scope for the next input`() {
        val sent = mutableListOf<HostActionQueue.Command<String>>()
        var cancelled = 0
        val session = HostActionQueue<String>({ 1 }, { sent += it }, { cancelled++ })
        session.bind(9)
        session.receive(HostActionQueue.Receipt(9, 1, 0, 1, 0)) {}
        assertThrows(IllegalStateException::class.java) {
            session.nativeCallback { session.submit("uncommitted"); throw IllegalStateException("callback") }
        }
        assertEquals(1, cancelled)
        assertTrue(sent.isEmpty())
        assertFalse(session.busy)
        session.nativeCallback { session.submit("next"); true }
        assertEquals("next", sent.single().intent)
    }

    @Test
    fun `FIFO applies receipt before the next callback and drains a command batch before the next input`() {
        // Production FIFO ordering, not a model of native double-click or drag decisions.
        var nativeState = 1
        val sent = mutableListOf<HostActionQueue.Command<String>>()
        val callbacks = mutableListOf<String>()
        val session = HostActionQueue<String>({ nativeState }, { sent += it }, { callbacks += "cancel" })
        session.bind(42)
        assertTrue(session.receive(HostActionQueue.Receipt(42, 3, 0, 1, 0)) { callbacks += "ready:$it" })
        session.nativeCallback { callbacks += "first"; session.submit("pickup"); true }
        session.nativeCallback { callbacks += "release"; true }
        session.nativeCallback { callbacks += "next"; session.submit("collect"); true }
        assertEquals(listOf("ready:true", "first"), callbacks)
        assertEquals(listOf("pickup"), sent.map { it.intent })
        nativeState = 2
        assertTrue(session.receive(HostActionQueue.Receipt(42, 4, 1, 2, 0)) { callbacks += "apply:$it" })
        assertEquals(listOf("ready:true", "first", "apply:true", "release", "next"), callbacks)
        assertEquals(HostActionQueue.Command(42, 4, 2, 2, "collect"), sent.last())
        session.nativeCallback { listOf("start", "bank", "native", "end").forEach(session::submit); true }
        session.nativeCallback { session.submit("later"); true }
        for (sequence in 2L..6L) {
            nativeState++
            assertTrue(session.receive(HostActionQueue.Receipt(42, sequence + 3, sequence, nativeState, 0)) {})
        }
        assertEquals(listOf("pickup", "collect", "start", "bank", "native", "end", "later"), sent.map { it.intent })
        assertEquals(7L, sent.last().sequence)
        assertEquals(9L, sent.last().revision)
    }

    @Test
    fun `late receipt cannot overwrite newer stock or new host and rejection cancels the whole batch`() {
        var nativeState = 5
        var cancels = 0
        val sent = mutableListOf<HostActionQueue.Command<String>>()
        val applied = mutableListOf<Boolean>()
        val session = HostActionQueue<String>({ nativeState }, { sent += it }, { cancels++ })
        session.bind(7)
        assertTrue(session.receive(HostActionQueue.Receipt(7, 1, 0, 5, 0), applied::add))
        session.nativeCallback { session.submit("start"); session.submit("bank-enroll"); session.submit("end"); true }
        session.nativeCallback { error("rejection must discard queued callbacks") }
        assertFalse(session.receive(HostActionQueue.Receipt(8, 2, 1, 5, 0), applied::add))
        assertFalse(session.receive(HostActionQueue.Receipt(7, 1, 0, 5, 0), applied::add))
        nativeState = 6
        assertTrue(session.receive(HostActionQueue.Receipt(7, 2, 1, 5, 8), applied::add))
        assertEquals(listOf(true, false), applied)
        assertEquals(1, cancels)
        assertEquals(1, sent.size)
        assertFalse(session.busy)
        assertFalse(session.receive(HostActionQueue.Receipt(7, 1, 1, 5, 0), applied::add))
        session.close()
        assertTrue(session.nativeCallback { error("closed host cannot replay") })
        assertFalse(session.receive(HostActionQueue.Receipt(7, 3, 1, 6, 0), applied::add))
    }

    /** Headless native Slot primitives + production FIFO. This is not a Screen, native
     * clicked dispatch, transport or GPU test; no inventory algorithm is copied here. */
    private class TouchTrace(acceptsPlacement: Boolean) {
        init {
            // The plain JUnit worker has no FML discovery. Use its real empty discovery
            // context before vanilla bootstrap; do not replace any Slot/stock behavior.
            if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }
        val stock = SimpleContainer(2)
        val source = Slot(stock, 0, 8, 8).also { it.index = 0 }
        val target = object : Slot(stock, 1, 26, 8) {
            override fun mayPlace(stack: ItemStack) = acceptsPlacement
        }.also { it.index = 1 }
        val events = mutableListOf<String>()
        val commands = ArrayDeque<HostActionQueue.Command<String>>()
        var clientCursor: ItemStack = ItemStack.EMPTY
        var serverCursor: ItemStack = ItemStack.EMPTY
        var valid = true
        val fifo = HostActionQueue<String>({ 1 }, { commands += it; events += "send ${it.intent}" }, { events += "cancel" })
        init {
            source.set(ItemStack(Items.STONE, 4))
            // The native touchscreen gate permits an empty destination even when that
            // real Slot rejects placement; the authoritative second PICKUP keeps cursor.
            assertTrue(AbstractContainerMenu.canItemQuickReplace(target, source.item, false))
            fifo.bind(60)
            fifo.receive(HostActionQueue.Receipt(60, 0, 0, 1, 0)) {}
        }
        fun release() = fifo.nativeEvent(CarriedInputFrame(200, false, false, false)) {
            fifo.submit("take source")
            fifo.submit("place target")
            fifo.finishTouchscreenRelease({ valid }, { clientCursor.isEmpty }, { fifo.submit("return source") },
                { returning -> events += if (returning) "snapback source" else "no snapback" })
            fifo.afterIntents { events += "tail ${clientCursor.count}" }
            true
        }
        fun acknowledge() {
            val command = commands.removeFirst()
            // Explicit delegation of this trace's three actual native Slot operations,
            // not a replacement PICKUP implementation or a constant rejection receipt.
            when (command.intent) {
                "take source" -> serverCursor = source.safeTake(4, Int.MAX_VALUE, null)
                "place target" -> serverCursor = target.safeInsert(serverCursor)
                "return source" -> serverCursor = source.safeInsert(serverCursor)
                else -> error(command.intent)
            }
            assertTrue(fifo.receive(HostActionQueue.Receipt(60, command.sequence, command.sequence, 1, 0)) {
                assertTrue(it)
                clientCursor = serverCursor.copy()
                events += "apply ${clientCursor.count}"
            })
        }
    }

    @Test
    fun `rejected native touchscreen placement returns source only after stock and settles before the next press`() {
        val trace = TouchTrace(false)
        assertFalse(trace.target.mayPlace(trace.source.item))
        trace.release()
        trace.fifo.nativeCallback { trace.events += "next press"; true }
        assertEquals(listOf("send take source"), trace.events)
        trace.acknowledge()
        trace.acknowledge()
        assertEquals(listOf("send take source", "apply 4", "send place target", "apply 4", "send return source"), trace.events)
        assertEquals(4, trace.clientCursor.count)
        trace.acknowledge()
        assertEquals(listOf("send take source", "apply 4", "send place target", "apply 4", "send return source",
            "apply 0", "tail 0", "snapback source", "next press"), trace.events)
        assertEquals(4, trace.source.item.count)
        assertTrue(trace.target.item.isEmpty && trace.clientCursor.isEmpty && trace.serverCursor.isEmpty)
        assertFalse(trace.fifo.busy)
    }

    @Test
    fun `successful native touchscreen placement never picks source again`() {
        val trace = TouchTrace(true)
        trace.release()
        trace.fifo.nativeCallback { trace.events += "next press"; true }
        trace.acknowledge()
        trace.acknowledge()
        assertEquals(listOf("send take source", "apply 4", "send place target", "apply 0", "no snapback", "tail 0", "next press"), trace.events)
        assertEquals(4, trace.target.item.count)
        assertTrue(trace.source.item.isEmpty && trace.commands.isEmpty() && trace.clientCursor.isEmpty)
    }

    @Test
    fun `geometry retires touchscreen continuation but preserves already generated commands and history tail`() {
        for (returnAlreadySent in listOf(false, true)) {
            val trace = TouchTrace(false)
            trace.release()
            trace.fifo.nativeCallback { trace.events += "stale press"; true }
            trace.acknowledge()
            if (returnAlreadySent) trace.acknowledge()
            trace.fifo.cancelNativeCallbacks()
            trace.acknowledge()
            assertFalse(trace.events.any { it in listOf("snapback source", "no snapback", "stale press") })
            assertEquals(if (returnAlreadySent) 0 else 4, trace.clientCursor.count)
            assertEquals(4, trace.source.item.count + trace.target.item.count + trace.clientCursor.count)
            assertEquals("tail ${trace.clientCursor.count}", trace.events.last())
            assertFalse(trace.fifo.busy)
        }
    }

    @Test
    fun `retired source or closed owner never receives a touchscreen return or snapback`() {
        val retired = TouchTrace(false)
        retired.release()
        retired.acknowledge()
        retired.valid = false
        retired.acknowledge()
        assertEquals(listOf("send take source", "apply 4", "send place target", "apply 4", "tail 4"), retired.events)
        val closed = TouchTrace(false)
        closed.release()
        closed.acknowledge()
        closed.fifo.close()
        assertFalse(closed.fifo.receive(HostActionQueue.Receipt(60, 2, 2, 1, 0)) { error("old owner stock must not apply") })
        assertEquals(listOf("send take source", "apply 4", "send place target"), closed.events)
        assertFalse(closed.fifo.busy)
    }

    @Test
    fun `reentrant input during stock application cannot send before the full receipt is applied`() {
        val events = mutableListOf<String>()
        val session = HostActionQueue<String>({ 4 }, { events += "send ${it.intent}" }, {})
        session.bind(20)
        session.receive(HostActionQueue.Receipt(20, 0, 0, 4, 0)) { events += "ready stock" }
        session.submit("first")
        session.nativeCallback { events += "next gesture"; session.submit("next"); true }
        session.receive(HostActionQueue.Receipt(20, 1, 1, 4, 0)) {
            events += "apply inventory"
            session.submit("reentrant")
            events += "apply cursor"
        }
        assertEquals(listOf("ready stock", "send first", "apply inventory", "apply cursor", "send reentrant"), events)
    }

    @Test
    fun `geometry cancels coordinates but completes the logical release and settlement tail`() {
        val events = mutableListOf<String>()
        val session = HostActionQueue<String>({ 4 }, { events += "send ${it.intent}" }, {})
        session.bind(21)
        session.receive(HostActionQueue.Receipt(21, 0, 0, 4, 0)) {}
        session.nativeEvent(CarriedInputFrame(100, true, false, false)) {
            session.submit("release start")
            session.submit("release end")
            session.afterIntents { events += "settled cursor" }
            true
        }
        session.nativeCallback { events += "stale coordinate"; true }
        session.cancelNativeCallbacks()
        session.receive(HostActionQueue.Receipt(21, 1, 1, 4, 0)) {}
        session.receive(HostActionQueue.Receipt(21, 2, 2, 4, 0)) {}
        assertEquals(listOf("send release start", "send release end", "settled cursor"), events)
        assertFalse(session.busy)
    }

    @Test
    fun `old native receipt acknowledges without overriding current stock and event modifiers survive waiting`() {
        var native = 3
        val events = mutableListOf<String>()
        val session = HostActionQueue<String>({ native }, { events += "send ${it.nativeStateId}" }, {})
        session.bind(22)
        session.receive(HostActionQueue.Receipt(22, 0, 0, 3, 0)) {}
        session.submit("first")
        val captured = CarriedInputFrame(1234, true, false, true)
        session.nativeEvent(captured) { assertEquals(captured, it); events += "native gesture"; true }
        native = 4
        assertTrue(session.receive(HostActionQueue.Receipt(22, 1, 1, 3, 0)) {
            assertFalse(it)
            events += "ack without native apply"
        })
        assertEquals(listOf("send 3", "ack without native apply", "native gesture"), events)
        assertFalse(session.busy)
    }
}

package com.nullsora.latticeui.client

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.neoforged.fml.loading.LoadingModList

/** Real shared FIFO, not a replacement inventory/gesture algorithm. */
class CarriedInteractionSessionTest {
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
        val commands = ArrayDeque<CarriedInteractionSession.Command<String>>()
        var clientCursor: ItemStack = ItemStack.EMPTY
        var serverCursor: ItemStack = ItemStack.EMPTY
        var valid = true
        val fifo = CarriedInteractionSession<String>({ 1 }, { commands += it; events += "send ${it.intent}" }, { events += "cancel" })
        init {
            source.set(ItemStack(Items.STONE, 4))
            // The native touchscreen gate permits an empty destination even when that
            // real Slot rejects placement; the authoritative second PICKUP keeps cursor.
            assertTrue(AbstractContainerMenu.canItemQuickReplace(target, source.item, false))
            fifo.bind(60)
            fifo.receive(CarriedInteractionSession.Receipt(60, 0, 0, 1, 0)) {}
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
            assertTrue(fifo.receive(CarriedInteractionSession.Receipt(60, command.sequence, command.sequence, 1, 0)) {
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
        assertFalse(closed.fifo.receive(CarriedInteractionSession.Receipt(60, 2, 2, 1, 0)) { error("old owner stock must not apply") })
        assertEquals(listOf("send take source", "apply 4", "send place target"), closed.events)
        assertFalse(closed.fifo.busy)
    }

    @Test
    fun `production touchscreen continuation is pinned between native initial pickups and cursor-dependent return`() {
        val node = ClassNode()
        javaClass.classLoader.getResourceAsStream("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin.class")!!.use {
            ClassReader(it).accept(node, 0)
        }
        val hook = node.methods.singleOrNull { it.name == "latticeui\$touchscreenRelease" }
        assertTrue(hook != null, "Managed release needs a continuation at the native touchscreen stock decision, not only the final history tail")
        val inject = hook!!.visibleAnnotations.single { it.desc == "Lorg/spongepowered/asm/mixin/injection/Inject;" }
        val settings = inject.values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals(listOf("mouseReleased(DDI)Z"), settings["method"])
        assertEquals(1, settings["require"])
        assertEquals(1, settings["allow"])
        assertEquals(true, settings["cancellable"])
        fun values(annotation: AnnotationNode) = annotation.values.chunked(2).associate { it[0] as String to it[1] }
        val at = values((settings["at"] as List<*>).single() as AnnotationNode)
        assertEquals("INVOKE", at["value"])
        assertEquals("Lnet/minecraft/world/inventory/AbstractContainerMenu;getCarried()Lnet/minecraft/world/item/ItemStack;", at["target"])
        val slice = values((settings["slice"] as List<*>).single() as AnnotationNode)
        val from = values(slice["from"] as AnnotationNode)
        val to = values(slice["to"] as AnnotationNode)
        assertEquals(1, from["ordinal"])
        assertEquals("Lnet/minecraft/world/inventory/AbstractContainerMenu;canItemQuickReplace(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Z)Z", from["target"])
        assertEquals("Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;clearDraggingState()V", to["target"])
        val native = ClassNode()
        javaClass.classLoader.getResourceAsStream("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen.class")!!.use {
            ClassReader(it).accept(native, 0) // Parse actual native branch, never instantiate a Screen.
        }
        val release = native.methods.single { it.name == "mouseReleased" && it.desc == "(DDI)Z" }.instructions.toList()
        val quickReplace = release.filterIsInstance<MethodInsnNode>().filter { it.name == "canItemQuickReplace" }
        assertEquals(2, quickReplace.size)
        val end = release.single { it is MethodInsnNode && it.name == "clearDraggingState" }
        val nativeSlice = release.subList(release.indexOf(quickReplace[1]), release.indexOf(end) + 1)
        val decision = nativeSlice.filterIsInstance<MethodInsnNode>().single { it.name == "getCarried" }
        val clicks = nativeSlice.filterIsInstance<MethodInsnNode>().filter { it.name == "slotClicked" }
        assertEquals(3, clicks.size)
        assertTrue(nativeSlice.indexOf(clicks[1]) < nativeSlice.indexOf(decision) && nativeSlice.indexOf(decision) < nativeSlice.indexOf(clicks[2]),
            "the unique interception is AFTER the two initial PICKUPs but BEFORE conditional return")
        val calls = hook.instructions.filterIsInstance<MethodInsnNode>()
        for (host in listOf("LatticeInventoryScreen", "SharedOverlayHost")) {
            assertTrue(calls.any { it.owner == "com/nullsora/latticeui/client/$host" && it.name == "deferTouchscreenRelease" })
        }
        assertTrue(calls.any { it.name == "clearDraggingState" }, "the native release clears its private gesture after capturing the continuation")
        assertTrue(calls.any { it.name == "setReturnValue" }, "skip the obsolete immediate cursor branch; do not force its isEmpty result")
        val interaction = ClassNode()
        javaClass.classLoader.getResourceAsStream("com/nullsora/latticeui/client/ClientCarriedInteraction.class")!!.use {
            ClassReader(it).accept(interaction, 0)
        }
        val defer = interaction.methods.single { it.name == "deferTouchscreenRelease" }
        assertTrue(defer.instructions.filterIsInstance<MethodInsnNode>().any { it.name == "finishTouchscreenRelease" })
        assertTrue(defer.instructions.filterIsInstance<FieldInsnNode>().any { it.name == "event" && it.opcode == Opcodes.GETFIELD })
        assertTrue(interaction.methods.any { method -> method.desc.contains("CarriedInputFrame;") && method.tryCatchBlocks.isNotEmpty() &&
            method.instructions.filterIsInstance<FieldInsnNode>().count { it.name == "event" && it.opcode == Opcodes.PUTFIELD } >= 2 },
            "production continuations restore their frozen input frame around the native delegate")
    }

    @Test
    fun `production mouse press freezes the native hotbar hover before FIFO deferral and qualifies the exact Slot`() {
        // Compiled delegation contract, not an execution of a woven Screen or a hand-built
        // captured value in a test callback. Native mouse hotkeys read hoveredSlot, not x/y.
        val node = ClassNode()
        javaClass.classLoader.getResourceAsStream("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin.class")!!.use {
            ClassReader(it).accept(node, 0)
        }
        val press = node.methods.single { it.name == "latticeui\$mouseClicked" }
        val instructions = press.instructions.toList()
        val capture = instructions.indexOfFirst { it is FieldInsnNode && it.opcode == Opcodes.GETFIELD && it.name == "hoveredSlot" }
        val enqueue = instructions.indexOfFirst { it is MethodInsnNode && it.name == "nativePress" }
        assertTrue(capture >= 0 && capture < enqueue, "production press must capture hover before enqueue, not on replay")
        val delegates = instructions.filterIsInstance<InvokeDynamicInsnNode>().flatMap { it.bsmArgs.filterIsInstance<Handle>() }
            .mapNotNull { handle -> node.methods.singleOrNull { it.name == handle.name && it.desc == handle.desc } }
        assertTrue(delegates.any { method ->
            method.desc.contains("Lnet/minecraft/world/inventory/Slot;") && method.instructions.filterIsInstance<MethodInsnNode>()
                .any { it.name == "latticeui\$withEventHover" }
        }, "the deferred native delegate must receive the captured Slot")
        val scope = node.methods.single { it.name == "latticeui\$withEventHover" }
        val scoped = scope.instructions.toList()
        val qualify = scoped.indexOfFirst { it is MethodInsnNode && it.name == "interactionSlot" }
        val write = scoped.indexOfFirst { it is FieldInsnNode && it.opcode == Opcodes.PUTFIELD && it.name == "hoveredSlot" }
        val call = scoped.indexOfFirst { it is MethodInsnNode && it.name == "getAsBoolean" }
        assertTrue(qualify >= 0 && qualify < write && write < call)
        assertTrue(scoped.any { it.opcode == Opcodes.IF_ACMPNE || it.opcode == Opcodes.IF_ACMPEQ }, "address reuse cannot adopt a replacement Slot")
        assertTrue(scope.tryCatchBlocks.isNotEmpty(), "restore render hover even when the native callback throws")
    }

    private fun calls(className: String, methodName: String): List<MethodInsnNode> {
        val node = ClassNode()
        javaClass.classLoader.getResourceAsStream("$className.class")!!.use { ClassReader(it).accept(node, 0) }
        return node.methods.single { it.name == methodName }.instructions.filterIsInstance<MethodInsnNode>()
    }

    @Test
    fun `compiled host adapters wire independent slots and authority without inventory prediction`() {
        val client = "com/nullsora/latticeui/client/"
        for ((host, method) in listOf("LatticeInventoryScreen" to "slotClicked", "SharedOverlayHost" to "slotClickedAttached")) {
            val click = calls(client + host, method)
            assertTrue(click.any { it.owner == client + "ClientCarriedInteraction" && it.name == "submit" })
            assertFalse(click.any { it.name == "clicked" && it.owner.startsWith("net/minecraft/world/inventory/") })
        }
        val mixin = "com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin"
        for (method in listOf("latticeui\$externalHit", "latticeui\$shiftCandidates")) {
            val targets = calls(mixin, method)
            for (host in listOf("LatticeInventoryScreen", "SharedOverlayHost")) {
                assertTrue(targets.any { it.owner == client + host && it.name in listOf("externalSlots", "externalSlotAt") }, "$host $method")
            }
        }
        for (method in listOf("latticeui\$mouseClicked", "latticeui\$mouseDragged", "latticeui\$mouseReleased", "latticeui\$keyPressed")) {
            val inputs = calls(mixin, method)
            for (host in listOf("LatticeInventoryScreen", "SharedOverlayHost")) {
                val (entry, descriptor) = when {
                    method == "latticeui\$keyPressed" && host == "SharedOverlayHost" ->
                        "nativeKeyInput" to "(IILjava/util/function/BooleanSupplier;)Z"
                    method == "latticeui\$mouseClicked" -> "nativePress" to "(ILjava/util/function/BooleanSupplier;)Z"
                    method == "latticeui\$mouseReleased" -> "nativeRelease" to "(ILjava/util/function/BooleanSupplier;)Z"
                    else -> "nativeInput" to "(Ljava/util/function/BooleanSupplier;)Z"
                }
                assertTrue(inputs.any { it.owner == client + host && it.name == entry && it.desc == descriptor }, "$host $method")
            }
        }
        val activation = calls(client + "CarriedContainerClientState", "activate")
        val confirm = activation.indexOfFirst { it.name == "confirmClientHost" }
        val mirror = activation.indexOfFirst { it.name == "setClientBank" }
        val slots = activation.indexOfFirst { it.name == "ensureSlots" }
        assertTrue(confirm >= 0 && mirror > confirm && slots > mirror)
    }

    @Test
    fun `reentrant input during stock application cannot send before the full receipt is applied`() {
        val events = mutableListOf<String>()
        val session = CarriedInteractionSession<String>({ 4 }, { events += "send ${it.intent}" }, {})
        session.bind(20)
        session.receive(CarriedInteractionSession.Receipt(20, 0, 0, 4, 0)) { events += "ready stock" }
        session.submit("first")
        session.nativeCallback { events += "next gesture"; session.submit("next"); true }
        session.receive(CarriedInteractionSession.Receipt(20, 1, 1, 4, 0)) {
            events += "apply inventory"
            session.submit("reentrant")
            events += "apply cursor"
        }
        assertEquals(listOf("ready stock", "send first", "apply inventory", "apply cursor", "send reentrant"), events)
    }

    @Test
    fun `geometry cancels coordinates but completes the logical release and settlement tail`() {
        val events = mutableListOf<String>()
        val session = CarriedInteractionSession<String>({ 4 }, { events += "send ${it.intent}" }, {})
        session.bind(21)
        session.receive(CarriedInteractionSession.Receipt(21, 0, 0, 4, 0)) {}
        session.nativeEvent(CarriedInputFrame(100, true, false, false)) {
            session.submit("release start")
            session.submit("release end")
            session.afterIntents { events += "settled cursor" }
            true
        }
        session.nativeCallback { events += "stale coordinate"; true }
        session.cancelNativeCallbacks()
        session.receive(CarriedInteractionSession.Receipt(21, 1, 1, 4, 0)) {}
        session.receive(CarriedInteractionSession.Receipt(21, 2, 2, 4, 0)) {}
        assertEquals(listOf("send release start", "send release end", "settled cursor"), events)
        assertFalse(session.busy)
    }

    @Test
    fun `old native receipt acknowledges without overriding current stock and event modifiers survive waiting`() {
        var native = 3
        val events = mutableListOf<String>()
        val session = CarriedInteractionSession<String>({ native }, { events += "send ${it.nativeStateId}" }, {})
        session.bind(22)
        session.receive(CarriedInteractionSession.Receipt(22, 0, 0, 3, 0)) {}
        session.submit("first")
        val captured = CarriedInputFrame(1234, true, false, true)
        session.nativeEvent(captured) { assertEquals(captured, it); events += "native gesture"; true }
        native = 4
        assertTrue(session.receive(CarriedInteractionSession.Receipt(22, 1, 1, 3, 0)) {
            assertFalse(it)
            events += "ack without native apply"
        })
        assertEquals(listOf("send 3", "ack without native apply", "native gesture"), events)
        assertFalse(session.busy)
    }
}

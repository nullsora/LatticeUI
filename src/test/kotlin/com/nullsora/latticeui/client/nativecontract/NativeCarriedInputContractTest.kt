package com.nullsora.latticeui.client.nativecontract

import com.nullsora.latticeui.client.support.readCompiledClass
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode

/** Necessary CLIENT-only injection evidence; does not execute a woven Screen or native gesture. */
class NativeCarriedInputContractTest {
    @Test
    fun `touchscreen continuation is pinned between native initial pickups and cursor dependent return`() {
        val node = readCompiledClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        val hook = node.methods.single { it.name == "latticeui\$touchscreenRelease" }
        val inject = hook.visibleAnnotations.single { it.desc == "Lorg/spongepowered/asm/mixin/injection/Inject;" }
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
        val native = readCompiledClass("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen")
        val release = native.methods.single { it.name == "mouseReleased" && it.desc == "(DDI)Z" }.instructions.toList()
        val quickReplace = release.filterIsInstance<MethodInsnNode>().filter { it.name == "canItemQuickReplace" }
        assertEquals(2, quickReplace.size)
        val end = release.single { it is MethodInsnNode && it.name == "clearDraggingState" }
        val nativeSlice = release.subList(release.indexOf(quickReplace[1]), release.indexOf(end) + 1)
        val decision = nativeSlice.filterIsInstance<MethodInsnNode>().single { it.name == "getCarried" }
        val clicks = nativeSlice.filterIsInstance<MethodInsnNode>().filter { it.name == "slotClicked" }
        assertEquals(3, clicks.size)
        assertTrue(nativeSlice.indexOf(clicks[1]) < nativeSlice.indexOf(decision) && nativeSlice.indexOf(decision) < nativeSlice.indexOf(clicks[2]),
            "intercept AFTER the two initial PICKUPs but BEFORE conditional return")
        val calls = hook.instructions.filterIsInstance<MethodInsnNode>()
        for (host in listOf("LatticeInventoryScreen", "SharedOverlayHost")) {
            assertTrue(calls.any { it.owner == "com/nullsora/latticeui/client/host/$host" && it.name == "deferTouchscreenRelease" })
        }
        assertTrue(calls.any { it.name == "clearDraggingState" })
        assertTrue(calls.any { it.name == "setReturnValue" }, "skip the obsolete immediate cursor branch")
        val interaction = readCompiledClass("com/nullsora/latticeui/client/actions/ClientHostInteraction")
        assertTrue(interaction.methods.single { it.name == "deferTouchscreenRelease" }
            .instructions.filterIsInstance<MethodInsnNode>().any { it.name == "finishTouchscreenRelease" })
    }

    @Test
    fun `mouse press captures native hotbar hover before deferral and qualifies the exact Slot`() {
        val node = readCompiledClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        val press = node.methods.single { it.name == "latticeui\$mouseClicked" }
        val instructions = press.instructions.toList()
        val capture = instructions.indexOfFirst { it is FieldInsnNode && it.opcode == Opcodes.GETFIELD && it.name == "hoveredSlot" }
        val enqueue = instructions.indexOfFirst { it is MethodInsnNode && it.name == "nativePress" }
        assertTrue(capture >= 0 && capture < enqueue, "capture hover before enqueue, not on replay")
        val eventHits = instructions.withIndex().filter { (_, instruction) ->
            instruction is MethodInsnNode && instruction.name == "eventSlotAt" &&
                instruction.desc == "(DDLnet/minecraft/world/inventory/Slot;)Lnet/minecraft/world/inventory/Slot;"
        }
        assertEquals(2, eventHits.size, "both hosts resolve the effective cell using the captured render fallback")
        assertTrue(eventHits.all { it.index in (capture + 1) until enqueue }, "a deferred press carries its effective target")
        val delegates = instructions.filterIsInstance<InvokeDynamicInsnNode>().flatMap { it.bsmArgs.filterIsInstance<Handle>() }
            .mapNotNull { handle -> node.methods.singleOrNull { it.name == handle.name && it.desc == handle.desc } }
        assertTrue(delegates.any { method ->
            method.desc.contains("Lnet/minecraft/world/inventory/Slot;") && method.instructions.filterIsInstance<MethodInsnNode>()
                .map { it.name }.containsAll(listOf("eventSlotAt", "latticeui\$cancelSharedGesture", "latticeui\$withEventHover"))
        }, "a retired hover press is rejected before native fallback can select a covered slot")
        val scope = node.methods.single { it.name == "latticeui\$withEventHover" }
        val scoped = scope.instructions.toList()
        val qualify = scoped.indexOfFirst { it is MethodInsnNode && it.name == "interactionSlot" }
        val write = scoped.indexOfFirst { it is FieldInsnNode && it.opcode == Opcodes.PUTFIELD && it.name == "hoveredSlot" }
        val call = scoped.indexOfFirst { it is MethodInsnNode && it.name == "getAsBoolean" }
        assertTrue(qualify >= 0 && qualify < write && write < call)
        assertTrue(scoped.any { it.opcode == Opcodes.IF_ACMPNE || it.opcode == Opcodes.IF_ACMPEQ }, "address reuse cannot adopt a replacement Slot")
        assertTrue(scope.tryCatchBlocks.isNotEmpty(), "restore render hover if the delegate throws")
    }

    @Test
    fun `shared overlay retires a dot press before the carried row can consume the wheel`() {
        val host = readCompiledClass("com/nullsora/latticeui/client/host/SharedOverlayHost")
        val scroll = host.methods.single { it.name == "mouseScrolled" && it.desc == "(DDDD)Z" }
        val routed = scroll.instructions.filterIsInstance<InvokeDynamicInsnNode>()
            .flatMap { it.bsmArgs.filterIsInstance<Handle>() }
            .single { it.owner == host.name }
        val calls = host.methods.single { it.name == routed.name && it.desc == routed.desc }
            .instructions.filterIsInstance<MethodInsnNode>()
        val retire = calls.indexOfFirst { it.owner.endsWith("/ClientModuleRuntime") && it.name == "retireSlotControlForScroll" }
        val tabs = calls.indexOfFirst { it.owner.endsWith("/CarriedTabControls") && it.name == "mouseScrolled" }
        assertTrue(retire >= 0 && retire < tabs, "a carried row may return before the module receives Scrolled")
    }

    @Test
    fun `native input hooks retain both host descriptors and managed clicks submit without local menu prediction`() {
        val client = "com/nullsora/latticeui/client/"
        for ((host, method) in listOf("LatticeInventoryScreen" to "slotClicked", "SharedOverlayHost" to "slotClickedAttached")) {
            val click = readCompiledClass(client + "host/" + host).methods.single { it.name == method }
                .instructions.filterIsInstance<MethodInsnNode>()
            assertTrue(click.any { it.owner == client + "actions/ClientHostInteraction" && it.name == "submit" })
            assertFalse(click.any { it.name == "clicked" && it.owner.startsWith("net/minecraft/world/inventory/") })
        }
        val mixin = readCompiledClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        for (method in listOf("latticeui\$mouseClicked", "latticeui\$mouseDragged", "latticeui\$mouseReleased", "latticeui\$keyPressed")) {
            val inputs = mixin.methods.single { it.name == method }.instructions.filterIsInstance<MethodInsnNode>()
            for (host in listOf("LatticeInventoryScreen", "SharedOverlayHost")) {
                val (entry, descriptor) = when {
                    method == "latticeui\$keyPressed" && host == "SharedOverlayHost" ->
                        "nativeKeyInput" to "(IILjava/util/function/BooleanSupplier;)Z"
                    method == "latticeui\$mouseClicked" -> "nativePress" to "(ILjava/util/function/BooleanSupplier;)Z"
                    method == "latticeui\$mouseReleased" -> "nativeRelease" to "(ILjava/util/function/BooleanSupplier;)Z"
                    else -> "nativeInput" to "(Ljava/util/function/BooleanSupplier;)Z"
                }
                assertTrue(inputs.any { it.owner == "com/nullsora/latticeui/client/host/$host" && it.name == entry && it.desc == descriptor }, "$host $method")
            }
        }
    }
}

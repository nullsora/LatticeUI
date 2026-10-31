package com.nullsora.latticeui.client.nativecontract

import com.nullsora.latticeui.client.support.readCompiledClass
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode

/** Production timing-site contracts only: not woven event delivery, GL, or a performance result. */
class UiPerformanceWiringTest {
    private val host = "com/nullsora/latticeui/client/host/"

    @Test fun `real event adapter routes raw F8 init opening closing and logout to the shared lifecycle`() {
        val events = readCompiledClass("com/nullsora/latticeui/client/LatticeUIClientEvents")
        for ((method, target) in listOf(
            "rawKey" to "rawKey", "nativeParentOpening" to "opening", "nativeParentClosing" to "closing",
            "measurementInitPre" to "initPre", "measurementInitPost" to "initPost", "loggedOut" to "reset", "tick" to "tick",
        )) {
            val calls = events.methods.single { it.name == method }.instructions.filterIsInstance<MethodInsnNode>()
            assertEquals(1, calls.count { it.owner == host + "UiPerformanceRecording" && it.name == target }, "$method -> $target")
        }
        val opening = events.methods.single { it.name == "nativeParentOpening" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(opening.indexOfFirst { it.owner == host + "NativeScreenLifecycle" && it.name == "opening" } <
            opening.indexOfFirst { it.owner == host + "UiPerformanceRecording" && it.name == "opening" }, "Capture only the final admitted Opening, not a retired parent")
        val inventory = readCompiledClass(host + "LatticeInventoryScreen")
        val init = inventory.methods.single { it.name == "init" && it.desc == "()V" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(init.any { it.owner == host + "UiPerformanceRecording" && it.name.startsWith("attach\$") })
        assertTrue(init.any { it.owner == host + "UiPerformanceMeasurement" && it.name == "watchSession" })
        val shared = readCompiledClass(host + "SharedOverlayHost\$Companion")
        val create = shared.methods.single { it.name == "createHost" }.instructions.filterIsInstance<MethodInsnNode>()
        assertEquals(1, create.count { it.owner == host + "UiPerformanceRecording" && it.name.startsWith("beginHostAttach\$") })
        assertEquals(2, create.count { it.owner == host + "UiPerformanceRecording" && it.name.startsWith("endHostAttach\$") }, "Normal and exceptional finally paths, not two runtime calls")
        assertEquals(1, create.count { it.owner == host + "SharedOverlayHost" && it.name == "<init>" }, "Diagnostics cannot construct another business host")
    }

    @Test fun `matching restore reply and actual prepared commit use owned finally scopes and real sent markers`() {
        val node = readCompiledClass("com/nullsora/latticeui/client/carried/CarriedContainerClientState")
        val carried = "com/nullsora/latticeui/client/carried/"
        val packets = "com/nullsora/latticeui/server/CarriedContainerPackets"
        val suffix = "\$com_nullsora_latticeui_latticeui"
        // Verified against javap and the failed XML: select the real implementation overload,
        // not the inventory forwarder or @JvmOverloads/default bridge.
        for ((method, descriptor) in listOf(
            "acceptSaved" to "(L$packets\$SavedState;Lnet/minecraft/network/Connection;)V",
            "activate" to "(L$packets\$State;L${carried}CarriedContainerClientState\$Pending;Z)Z",
            "beginSavedRestore$suffix" to "(JL${carried}CarriedHostView;)Z",
            "hostRequestSent$suffix" to "(L${carried}CarriedHostView;J)Z",
        )) {
            val entry = node.methods.single { it.name == method && it.desc == descriptor }
            assertTrue(entry.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == "com/nullsora/latticeui/api/client/ClientUiDiagnostics" &&
                    (it.name == "begin" || it.name == "event$suffix")
            }, "$method$descriptor must record its actual production path (contract, not woven delivery)")
        }
    }

    @TestFactory fun `both real hosts include pre publication input rebuild and final post in the common recorder`() =
        listOf("LatticeInventoryScreen", "SharedOverlayHost").map { name -> DynamicTest.dynamicTest(name) {
            val node = readCompiledClass(host + name)
            fun calls(method: String) = node.methods.single { it.name == method }.instructions.filterIsInstance<MethodInsnNode>()
            fun hasStage(method: String, stage: String) = node.methods.single { it.name == method }.instructions.filterIsInstance<FieldInsnNode>()
                .any { it.owner == host + "UiMeasurementStage" && it.name == stage }
            assertTrue(calls("beginScreenFrame").any { it.owner == host + "UiPerformanceMeasurement" && it.name == "beginFrame" }, "Render.Pre must begin the envelope, not only native render")
            assertTrue(hasStage("beginScreenFrame", "SCREEN_PRE"))
            val publication = readCompiledClass(host + "HostAreaPublication")
            assertTrue(calls("publishGeometry").any { it.owner == publication.name && it.name.startsWith("publish") })
            val stages = publication.methods.single { it.name == "publish" }.instructions.filterIsInstance<FieldInsnNode>()
                .filter { it.owner == host + "UiMeasurementStage" }.map { it.name }
            assertTrue(stages.containsAll(listOf("GEOMETRY_PUBLISH", "GEOMETRY_PROJECT", "DRAWING_PLAN_BUILD")))
            assertTrue(hasStage(if (name == "LatticeInventoryScreen") "render" else "measureNativeRender", "HOST_RENDER"))
            assertTrue(node.methods.filter { it.name == "<init>" }.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
                .any { it.owner == host + "UiPerformanceMeasurement" && it.name == "drawingPlanCache" }, "Both hosts must use the same measured cache factory")
            assertTrue(hasStage(if (name == "LatticeInventoryScreen") "rebuildInventoryWidgets" else "rebuildWidgets", "WIDGET_REBUILD"))
            assertTrue(hasStage("finishUiFrame", "SCREEN_TAIL"))
            assertTrue(calls("finishUiFrame").any { it.owner == host + "UiPerformanceMeasurement" && it.name == "endFrame" })
            val inputs = if (name == "LatticeInventoryScreen") listOf("preModulePress", "preModuleDrag", "preModuleRelease")
                else listOf("mousePressed", "mouseDragged", "mouseReleased")
            inputs.zip(listOf("INPUT_PRESS", "INPUT_DRAG", "INPUT_RELEASE")).forEach { (method, stage) ->
                // Kotlin @JvmOverloads may emit thin forwarders; check the full-argument entry.
                assertTrue(node.methods.filter { it.name == method }.any { entry -> entry.instructions.filterIsInstance<FieldInsnNode>()
                    .any { it.owner == host + "UiMeasurementStage" && it.name == stage } }, "$name.$method must time its real input route")
            }
        } }

    @Test fun `F8 uses both hosts common toggle before text handlers and shared native render retains its exact wrapper`() {
        val events = readCompiledClass("com/nullsora/latticeui/client/LatticeUIClientEvents")
        for ((method, target) in listOf("sharedKey" to "performanceKey", "sharedKeyRelease" to "performanceKeyReleased")) {
            val calls = events.methods.single { it.name == method }.instructions.filterIsInstance<MethodInsnNode>()
            for (name in listOf("LatticeInventoryScreen", "SharedOverlayHost"))
                assertTrue(calls.any { it.owner == host + name && it.name == target }, "$method must route F8 to $name")
        }
        val mixin = readCompiledClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        val render = mixin.methods.single { it.name == "latticeui\$render" }
        assertTrue(render.instructions.filterIsInstance<MethodInsnNode>().any { it.owner == host + "SharedOverlayHost" && it.name == "measureNativeRender" })
        assertEquals("(Lnet/minecraft/client/gui/GuiGraphics;IIFLcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)V", render.desc)
    }
}

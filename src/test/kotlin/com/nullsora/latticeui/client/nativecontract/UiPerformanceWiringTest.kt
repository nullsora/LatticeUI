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
    private val diagnostics = "com/nullsora/latticeui/client/diagnostics/"

    @Test fun `real event adapter routes raw F8 init opening closing and logout to the shared lifecycle`() {
        val events = readCompiledClass("com/nullsora/latticeui/client/LatticeUIClientEvents")
        for ((method, target) in listOf(
            "rawKey" to "rawKey", "nativeParentOpening" to "opening", "nativeParentClosing" to "closing",
            "measurementInitPre" to "initPre", "measurementInitPost" to "initPost", "loggedOut" to "reset", "tick" to "tick",
        )) {
            val calls = events.methods.single { it.name == method }.instructions.filterIsInstance<MethodInsnNode>()
            val owner = if (method in setOf("rawKey", "nativeParentOpening", "measurementInitPost")) host + "NativeUiDiagnostics"
                else diagnostics + "UiPerformanceRecording"
            assertEquals(1, calls.count { it.owner == owner && it.name == target }, "$method -> $target")
        }
        val opening = events.methods.single { it.name == "nativeParentOpening" }.instructions.filterIsInstance<MethodInsnNode>()
        val admission = opening.indexOfFirst { it.owner == "com/nullsora/latticeui/client/session/NativeScreenLifecycle" && it.name == "opening" }
        val capture = opening.indexOfFirst { it.owner == host + "NativeUiDiagnostics" && it.name == "opening" }
        assertTrue(admission >= 0 && capture > admission, "Capture only the final admitted Opening, not a retired parent")
        val adapter = readCompiledClass(host + "NativeUiDiagnostics")
        for ((method, target) in listOf("rawKey" to "prepare", "opening" to "opening", "initPost" to "initPost", "attach" to "attach")) {
            assertTrue(adapter.methods.filter { it.name.startsWith(method) }.any { entry -> entry.instructions.filterIsInstance<MethodInsnNode>()
                .any { it.owner == diagnostics + "UiPerformanceRecording" && it.name.startsWith(target) } }, "$method reaches the shared backend")
        }
        val inventory = readCompiledClass(host + "LatticeInventoryScreen")
        val init = inventory.methods.single { it.name == "init" && it.desc == "()V" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(init.any { it.owner == host + "NativeUiDiagnostics" && it.name.startsWith("attach\$") })
        assertTrue(init.any { it.owner == diagnostics + "UiPerformanceMeasurement" && it.name == "watchSession" })
        val shared = readCompiledClass(host + "SharedOverlayHost\$Companion")
        val create = shared.methods.single { it.name == "createHost" }.instructions.filterIsInstance<MethodInsnNode>()
        assertEquals(1, create.count { it.owner == diagnostics + "UiPerformanceRecording" && it.name.startsWith("beginHostAttach\$") })
        assertEquals(2, create.count { it.owner == diagnostics + "UiPerformanceRecording" && it.name.startsWith("endHostAttach\$") }, "Normal and exceptional finally paths, not two runtime calls")
        assertEquals(1, create.count { it.owner == host + "SharedOverlayHost" && it.name == "<init>" }, "Diagnostics cannot construct another business host")
    }

    @Test fun `matching restore reply and actual prepared commit use owned finally scopes and real sent markers`() {
        val node = readCompiledClass("com/nullsora/latticeui/client/actions/carried/CarriedContainerClientState")
        val carried = "com/nullsora/latticeui/client/actions/carried/"
        val packets = "com/nullsora/latticeui/shared/carried/CarriedAccessModel"
        val suffix = "\$com_nullsora_latticeui_latticeui"
        // Verified against javap and the failed XML: select the real implementation overload,
        // not the inventory forwarder or @JvmOverloads/default bridge.
        for ((method, descriptor) in listOf(
            "settleRestoreReply" to "(L$packets\$SavedState;L${carried}CarriedRequestBarrier\$Request;)V",
            "activateRestore" to "(L${carried}CarriedContainerClientState\$Owner;L${carried}CarriedRequestBarrier\$Request;JL${carried}CarriedRestoreBatch;)L${carried}CarriedRestoreBatch\$Settlement;",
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
                .any { it.owner == diagnostics + "UiMeasurementStage" && it.name == stage }
            assertTrue(calls("beginScreenFrame").any { it.owner == diagnostics + "UiPerformanceMeasurement" && it.name == "beginFrame" }, "Render.Pre must begin the envelope, not only native render")
            assertTrue(hasStage("beginScreenFrame", "SCREEN_PRE"))
            val publication = readCompiledClass(host + "HostAreaPublication")
            assertTrue(calls("publishGeometry").any { it.owner == publication.name && it.name.startsWith("publish") })
            val stages = publication.methods.single { it.name == "publish" }.instructions.filterIsInstance<FieldInsnNode>()
                .filter { it.owner == diagnostics + "UiMeasurementStage" }.map { it.name }
            assertTrue(stages.containsAll(listOf("GEOMETRY_PUBLISH", "GEOMETRY_PROJECT", "DRAWING_PLAN_BUILD")))
            assertTrue(hasStage(if (name == "LatticeInventoryScreen") "render" else "measureNativeRender", "HOST_RENDER"))
            val constructors = node.methods.filter { it.name == "<init>" }.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
            assertTrue(constructors.any { it.owner == "com/nullsora/latticeui/client/rendering/ModuleDrawingPlanCache" && it.name == "<init>" },
                "Both hosts own a normal C7 cache, independent of recording")
            assertFalse(constructors.any { it.owner == diagnostics + "UiPerformanceMeasurement" && it.name == "drawingPlanCache" })
            assertTrue(node.methods.any { entry ->
                val calls = entry.instructions.filterIsInstance<MethodInsnNode>()
                entry.instructions.filterIsInstance<FieldInsnNode>().any { it.owner == diagnostics + "UiMeasurementStage" && it.name == "DRAWING_PLAN_BUILD" } &&
                    calls.any { it.owner == "com/nullsora/latticeui/client/rendering/ModuleDrawingPlan\$Companion" && it.name == "create" } &&
                    calls.any { it.owner == diagnostics + "UiPerformanceMeasurement" && (it.name == "begin" || it.name == "begin\$default") } &&
                    calls.any { it.owner == diagnostics + "UiPerformanceMeasurement" && it.name == "end" }
            }, "The actual cache-miss builder still brackets drawing-plan creation with optional timing")
            assertTrue(hasStage(if (name == "LatticeInventoryScreen") "rebuildInventoryWidgets" else "rebuildWidgets", "WIDGET_REBUILD"))
            assertTrue(hasStage("finishUiFrame", "SCREEN_TAIL"))
            assertTrue(calls("finishUiFrame").any { it.owner == diagnostics + "UiPerformanceMeasurement" && it.name == "endFrame" })
            val inputs = if (name == "LatticeInventoryScreen") listOf("preModulePress", "preModuleDrag", "preModuleRelease")
                else listOf("mousePressed", "mouseDragged", "mouseReleased")
            inputs.zip(listOf("INPUT_PRESS", "INPUT_DRAG", "INPUT_RELEASE")).forEach { (method, stage) ->
                // Kotlin @JvmOverloads may emit thin forwarders; check the full-argument entry.
                assertTrue(node.methods.filter { it.name == method }.any { entry -> entry.instructions.filterIsInstance<FieldInsnNode>()
                    .any { it.owner == diagnostics + "UiMeasurementStage" && it.name == stage } }, "$name.$method must time its real input route")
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

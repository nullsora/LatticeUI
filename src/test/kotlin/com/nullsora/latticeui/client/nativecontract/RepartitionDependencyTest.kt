package com.nullsora.latticeui.client.nativecontract

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import com.nullsora.latticeui.client.support.readCompiledClass
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.file.Files
import java.nio.file.Path

/** Repeatable source dependency constraints, including qualified uses outside import lists. */
class RepartitionDependencyTest {
    private val root = "com/nullsora/latticeui/"

    @Test fun `action entries cannot freely write shared sequence execution or completion ownership`() {
        for (file in listOf("server/HostCommands.kt", "server/actions/HostInventoryActions.kt")) {
            val text = Files.readString(Path.of("src/main/kotlin", root, file))
            assertFalse(Regex("lastIntentSequence\\s*=(?!=)").containsMatchIn(text), "$file still consumes freely")
            assertFalse(Regex("binding\\.executing\\s*=").containsMatchIn(text), "$file still manages common guard")
            assertTrue(text.contains("actions.dispatch("), "$file must use the controlled action transition")
            assertTrue(text.contains("completion.associate"), "$file must not reconstruct original-owner matching")
        }
    }

    @Test fun `presentation candidates and return qualification are not reimplemented in native adapters`() {
        for ((name, entry) in listOf("LatticeInventoryScreen" to "prepareCarriedGrant", "SharedOverlayHost" to "prepareState")) {
            val source = Files.readString(Path.of("src/main/kotlin", root, "client/host/$name.kt"))
            val prepare = source.substringAfter("private fun $entry(").substringBefore("\n    }")
            assertFalse(prepare.contains("planCarriedContainerRestore"), "$name still chooses restore candidates")
            assertFalse(prepare.contains("ItemStack.matches"), "$name still matches grant sources")
            val compiled = readCompiledClass(root + "client/host/$name")
            val calls = compiled.methods.single { it.name == entry }.instructions.filterIsInstance<MethodInsnNode>()
            val shared = root + "client/session/CarriedPresentationTransaction"
            assertTrue(calls.any { it.owner == shared && it.name == "prepareOpen" &&
                it.desc.startsWith("(L${root}shared/carried/CarriedAccessModel\$State;") }, "$name uses shared matching entry, not placement-only helper")
            val adapter = readCompiledClass(root + "client/host/$name\$carriedView\$1")
            assertTrue(adapter.methods.single { it.name == "prepareRestore" }.instructions.filterIsInstance<MethodInsnNode>()
                .any { it.owner == shared && it.name == "prepareRestore" }, "$name prepares a whole restore catalog via the shared seam")
            assertTrue(compiled.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
                .any { it.owner == shared && it.name == "collapse" }, "$name retires all pages through the shared collapse seam")
            val transaction = readCompiledClass(root + "client/session/CarriedPresentationTransaction")
            assertTrue(transaction.methods.single { it.name == "preparePlacement" }.access and org.objectweb.asm.Opcodes.ACC_PRIVATE != 0,
                "placement-only implementation cannot bypass the common production matching seam")
            assertFalse(source.contains("nativeReturnRequested"), "$name still schedules return binding")
            assertFalse(source.contains("nativeReturnPending"), "$name still owns lifecycle's qualification shield")
            val returned = compiled.methods.single { it.name.startsWith(if (name == "LatticeInventoryScreen") "nativePageReturned" else "nativePageInstalled") }
            assertTrue(returned.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == root + "client/session/NativeScreenLifecycle" && it.name == "qualifyReturn"
            }, "$name uses the real lifecycle binding scheduler")
        }
    }

    @Test fun `native adapters retire pages before the host while automatic fallback never cancels a different menu's catalog`() {
        val backpack = readCompiledClass(root + "client/host/LatticeInventoryScreen")
        val shared = readCompiledClass(root + "client/host/SharedOverlayHost")
        fun assertOrder(calls: List<MethodInsnNode>, pages: String, exit: (MethodInsnNode) -> Boolean) {
            assertTrue(calls.indexOfFirst { it.name.startsWith(pages) } in 0 until calls.indexOfFirst(exit))
        }
        val close = backpack.methods.single { it.name == "onClose" }.instructions.filterIsInstance<MethodInsnNode>()
        assertOrder(close, "endCarriedPages") { it.name.startsWith("detach\$") }
        assertTrue(close.indexOfFirst { it.name.startsWith("endCarriedPages") } in
            0 until close.indexOfLast { it.name == "onClose" && it.owner.endsWith("AbstractContainerScreen") })
        val departure = backpack.methods.singleOrNull { it.name.startsWith("retire\$") }
            ?: backpack.methods.single { it.name == "removed" }
        assertOrder(departure.instructions.filterIsInstance<MethodInsnNode>(), "endCarriedPages") { it.name.startsWith("detach\$") }
        val dispose = shared.methods.single { it.name == "dispose" }.instructions.filterIsInstance<MethodInsnNode>()
        assertOrder(dispose, "endPages") { it.name == "close" && it.owner == root + "client/actions/ClientHostInteraction" }
        for (method in listOf("relinquishHost", "synchronizeGeometry", "dispose")) {
            val calls = shared.methods.single { it.name == method }.instructions.filterIsInstance<MethodInsnNode>()
            assertFalse(calls.any { it.name == "cancelRestoration" || it.name == "clearPresentations" }, method)
        }
        assertTrue(shared.methods.single { it.name == "protectionChanged" }.instructions.filterIsInstance<MethodInsnNode>()
            .any { it.name == "cancelRestoration" }, "explicit policy withdrawal still cancels persisted intent")
        val coordinator = readCompiledClass(root + "client/actions/carried/CarriedContainerClientState")
        for ((method, call) in listOf("activateRestore" to "commit", "settleRestoreReply" to "confirmation")) {
            assertTrue(coordinator.methods.single { it.name == method }.instructions.filterIsInstance<MethodInsnNode>()
                .any { it.owner.endsWith("/CarriedRestoreBatch") && it.name == call })
        }
    }

    @Test fun `client implementation and public client contracts do not depend on server implementation`() {
        forbid(listOf("client", "api/client"), "com.nullsora.latticeui.server")
    }

    @Test fun `shared catalog and public definitions do not depend on client runtime`() {
        forbid(listOf("shared/catalog", "api"), "com.nullsora.latticeui.client", exclude = "api/client")
    }

    @Test fun `diagnostics backend does not discover or control concrete native hosts`() {
        forbid(listOf("client/diagnostics"), "com.nullsora.latticeui.client.host")
    }

    @Test fun `common command definitions do not depend on either endpoint command contract`() {
        forbid(listOf("api/commands"), "com.nullsora.latticeui.api.client")
        forbid(listOf("api/commands"), "com.nullsora.latticeui.api.server")
    }

    @Test fun `business actions and authority do not import wire or transport implementations`() {
        for (scope in listOf("client/actions", "server/actions", "server/carried")) {
            forbid(listOf(scope), "com.nullsora.latticeui.protocol")
            forbid(listOf(scope), "com.nullsora.latticeui.client.transport")
            forbid(listOf(scope), "com.nullsora.latticeui.server.transport")
            forbid(listOf(scope), "net.neoforged.neoforge.network")
        }
        forbid(listOf("server"), "com.nullsora.latticeui.client", exclude = "server/transport")
        forbid(listOf("server/carried"), "com.nullsora.latticeui.server.nativeinventory")
        forbid(listOf("client/actions"), "com.nullsora.latticeui.client.host")
        forbid(listOf("server/carried"), "com.nullsora.latticeui.server.actions")
    }

    @Test fun `native capability implementation does not import concrete authority or action coordinators`() {
        forbid(listOf("server/nativeinventory"), "com.nullsora.latticeui.protocol")
        // Lifecycle hooks deliberately call business owners; the backing/click implementation
        // must instead depend only on the capability contract.
        val native = Files.readString(Path.of("src/main/kotlin", root, "server/nativeinventory/MinecraftInventory.kt"))
        assertTrue(!native.contains("CarriedContainerAccess") && !native.contains("HostInventoryActions"))
        val authority = Files.readString(Path.of("src/main/kotlin", root, "server/CarriedContainerAccess.kt"))
        assertTrue(!authority.contains("com.nullsora.latticeui.server.nativeinventory") &&
            !authority.contains("com.nullsora.latticeui.protocol") && !authority.contains("com.nullsora.latticeui.mixin") &&
            !authority.contains("com.nullsora.latticeui.server.actions"))
    }

    @Test fun `shared overlay roles are implemented in their owners and real hosts and recipe mixins use them`() {
        val client = "com/nullsora/latticeui/client/"
        val protection = readCompiledClass(client + "host/NativeProtectionRegions")
        val input = readCompiledClass(client + "interaction/NativeRecipeInputKt")
        val keys = readCompiledClass(client + "interaction/NativeRecipeKeys")
        val frame = readCompiledClass(client + "rendering/SharedOverlayRenderFrame")
        val plan = readCompiledClass(client + "rendering/SharedOverlayPresentationPlan")
        assertTrue(protection.methods.map { it.name }.containsAll(listOf("sharedOverlayProtectedRegions", "supportedSharedOverlayGeometry")))
        assertTrue(input.methods.map { it.name }.containsAll(listOf("sharedOverlayNativeWidgetClick", "sharedOverlayOwnsCloseKey")))
        assertTrue(keys.methods.any { it.name == "route" })
        assertTrue(frame.methods.map { it.name }.containsAll(listOf("presentation", "claimCursor", "getStockInputAllowed")))
        assertTrue(frame.methods.single { it.name == "presentation" }.desc.endsWith("L${plan.name};"))
        for (name in listOf("NativeRecipeKeys", "NativeRecipeKeyRoute", "SharedOverlayRenderFrame", "SharedOverlayPresentationPlan", "SharedOverlayHostRoutingKt")) {
            assertNull(javaClass.classLoader.getResource(client + "host/$name.class"), "no old host facade or compatibility alias: $name")
        }
        val routing = Files.readString(Path.of("src/main/kotlin", root, "client/host/SharedOverlayHostRouting.kt"))
        for (symbol in listOf("sharedOverlayProtectedRegions", "supportedSharedOverlayGeometry", "sharedOverlayNativeWidgetClick",
            "sharedOverlayOwnsCloseKey", "NativeRecipeKeys", "NativeRecipeKeyRoute", "SharedOverlayRenderFrame", "SharedOverlayPresentationPlan")) {
            assertFalse(routing.contains(symbol), "host routing must not retain or forward $symbol")
        }
        for (name in listOf("LatticeInventoryScreen", "SharedOverlayHost")) {
            val host = readCompiledClass(client + "host/$name")
            assertTrue(host.fields.any { it.desc == "L${frame.name};" }, "$name uses the real rendering-owned frame")
        }
        val overlay = readCompiledClass(client + "host/SharedOverlayHost")
        val calls = overlay.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
        for (method in listOf("sharedOverlayProtectedRegions", "supportedSharedOverlayGeometry")) {
            assertTrue(calls.any { it.owner == protection.name && it.name == method }, "native host uses protection adapter $method")
        }
        for (method in listOf("sharedOverlayNativeWidgetClick", "sharedOverlayOwnsCloseKey")) {
            assertTrue(calls.any { it.owner == input.name && it.name == method }, "native host uses interaction rule $method")
        }
        assertTrue(calls.any { it.owner == keys.name && it.name == "route" })
        for (name in listOf("SharedOverlayFurnaceScreenMixin", "SharedOverlayCraftingScreenMixin")) {
            val mixin = readCompiledClass("com/nullsora/latticeui/mixin/$name")
            val key = mixin.methods.single { it.name == "latticeui\$key" }
            assertTrue(key.instructions.filterIsInstance<FieldInsnNode>().any {
                it.owner == client + "interaction/NativeRecipeKeyRoute" && it.name == "BANK_PARENT"
            }, "$name uses the interaction-owned route enum")
            assertTrue(key.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == overlay.name && it.name == "nativeRecipeKeyRoute"
            })
        }
    }

    private fun forbid(scopes: List<String>, dependency: String, exclude: String? = null) {
        val sources = listOf("kotlin", "java").flatMap { language ->
            val base = Path.of("src/main", language, root)
            if (!Files.isDirectory(base)) emptyList() else Files.walk(base).use { paths ->
                paths.filter { Files.isRegularFile(it) && (it.toString().endsWith(".kt") || it.toString().endsWith(".java")) }
                    .filter { file ->
                        val relative = base.relativize(file).toString().replace('\\', '/')
                        scopes.any { relative.startsWith("$it/") } && (exclude == null || !relative.startsWith("$exclude/"))
                    }.toList()
            }
        }
        assertTrue(sources.isNotEmpty(), "constraint must inspect real production sources: $scopes")
        val reference = Regex("${Regex.escape(dependency)}(?:[.$/]|\\b)")
        val violations = sources.filter { file ->
            val source = Files.readString(file).replace(Regex("/\\*[\\s\\S]*?\\*/|//[^\\r\\n]*"), "")
            reference.containsMatchIn(source)
        }
        assertTrue(violations.isEmpty(), "$scopes must not depend on $dependency: $violations")
    }
}

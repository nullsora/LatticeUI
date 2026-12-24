package com.nullsora.latticeui.client.nativecontract

import com.nullsora.latticeui.client.support.readCompiledClass
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Handle
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.MethodInsnNode

/** Pinned 1.21.1 descriptors and injection sites only, not woven Screen or GPU behavior. */
class NativeScreenContractTest {
    @Test fun `creative attachment scopes initial echoes without an extra inventory broadcast`() {
        val adapter = "CreativeInventoryLifecycleMixin"
        val handler = readCompiledClass("com/nullsora/latticeui/mixin/$adapter").methods.single {
            it.name == "latticeui\$baselineBeforeCreativeListener"
        }
        val wrapper = handler.visibleAnnotations.single { it.desc.endsWith("/WrapOperation;") }
        val settings = wrapper.values.chunked(2).associate { it[0] as String to it[1] }
        val at = ((settings["at"] as List<*>).single() as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
        val calls = readCompiledClass("net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen").methods
            .single { listOf(it.name + it.desc) == settings["method"] }.instructions.filterIsInstance<MethodInsnNode>()
        val attach = calls.single { "L${it.owner};${it.name}${it.desc}" == at["target"] }
        assertEquals("addSlotListener", attach.name)
        assertTrue(calls.indexOfFirst { it.owner == attach.owner && it.name == "removeSlotListener" } in 0 until calls.indexOf(attach))
        assertEquals(listOf("attach"), handler.instructions.filterIsInstance<MethodInsnNode>().map { it.name })
        val listener = readCompiledClass("net/minecraft/client/gui/screens/inventory/CreativeInventoryListener")
        val change = listener.methods.single { it.name == "slotChanged" }
        assertTrue(change.instructions.filterIsInstance<MethodInsnNode>().any { it.name == "handleCreativeModeItemAdd" })
        val filter = readCompiledClass("com/nullsora/latticeui/mixin/CreativeInventoryListenerMixin")
            .methods.single { it.name == "latticeui\$initialEcho" }
        assertEquals(change.desc.removeSuffix(")V") + "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V", filter.desc)
        val config = requireNotNull(javaClass.classLoader.getResourceAsStream("latticeui.mixins.json")).reader().use {
            com.google.gson.JsonParser.parseReader(it).asJsonObject
        }
        for (name in listOf(adapter, "CreativeInventoryListenerMixin")) {
            assertTrue(config.getAsJsonArray("client").any { it.asString == name })
            assertFalse(config.getAsJsonArray("mixins").any { it.asString == name })
        }
    }

    @Test fun `native page departure sees the final destination at actual native removal rather than a candidate opening`() {
        val minecraft = "net/minecraft/client/Minecraft"
        val screen = "net/minecraft/client/gui/screens/Screen"
        val setScreen = "setScreen(L$screen;)V"
        val native = readCompiledClass(minecraft).methods.single { it.name + it.desc == setScreen }
        val calls = native.instructions.filterIsInstance<MethodInsnNode>()
        val closing = calls.single { it.owner == "net/neoforged/neoforge/client/event/ScreenEvent\$Closing" && it.name == "<init>" }
        val removed = calls.single { it.owner == screen && it.name == "removed" && it.desc == "()V" }
        val added = calls.single { it.owner == screen && it.name == "added" && it.desc == "()V" }
        assertTrue(calls.indexOf(closing) < calls.indexOf(removed) && calls.indexOf(removed) < calls.indexOf(added))

        val mixin = readCompiledClass("com/nullsora/latticeui/mixin/ClientScreenLifecycleMixin")
        val hook = mixin.methods.singleOrNull { method ->
            method.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == "com/nullsora/latticeui/client/session/NativeScreenLifecycle" && it.name == "removing" &&
                    it.desc == "(L$screen;L$screen;Ljava/lang/Runnable;)V"
            }
        }
        assertTrue(hook != null, "the old Screen alone cannot distinguish a real native subpage from setScreen(null)")
        val wrapper = requireNotNull(hook).visibleAnnotations.single { it.desc == "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;" }
        val settings = wrapper.values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals(listOf(setScreen), settings["method"])
        assertEquals(1, settings["require"])
        assertEquals(1, settings["allow"])
        val at = ((settings["at"] as List<*>).single() as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals("INVOKE", at["value"])
        assertEquals("L$screen;removed()V", at["target"])
    }

    @Test fun `death cleanup uses the final native destination before Health zero rather than an Opening candidate`() {
        val prefix = "com/nullsora/latticeui/client/"
        val native = readCompiledClass(prefix + "session/NativeScreenLifecycle")
        val removing = native.methods.single { it.name == "removing" }.instructions.toArray().toList()
        val death = removing.indexOfFirst {
            it is org.objectweb.asm.tree.TypeInsnNode && it.opcode == Opcodes.INSTANCEOF &&
                it.desc == "net/minecraft/client/gui/screens/DeathScreen"
        }
        val reset = removing.indexOfFirst { it is MethodInsnNode &&
            it.owner == prefix + "actions/carried/CarriedContainerClientState" && it.name.startsWith("resetForLifecycle") }
        val retirement = removing.indexOfFirst { it is MethodInsnNode &&
            it.owner == prefix + "session/NativePageLifecycle" && it.name.startsWith("removing") }
        assertTrue(death >= 0 && reset > death && retirement > reset,
            "DeathScreen can be installed before Health(0); retire its inventory as a terminal lifecycle loss")

        val events = readCompiledClass(prefix + "LatticeUIClientEvents")
        assertFalse(events.methods.filter { it.desc.contains("ScreenEvent\$Opening;") }
            .flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }.any { it.name.startsWith("resetForLifecycle") },
            "Canceled/replaced Opening candidates must not revoke a live parent")
    }

    @Test fun `backpack V resolves a fresh displayed source only after the existing inventory and overlay gates`() {
        val prefix = "com/nullsora/latticeui/client/"
        val inventory = readCompiledClass(prefix + "host/LatticeInventoryScreen")
        assertTrue(inventory.methods.single { it.name == "keyPressed" }.instructions.filterIsInstance<MethodInsnNode>()
            .any { it.owner == inventory.name && it.name == "routeCarriedSourceKey" })
        assertTrue(inventory.methods.single { it.name == "routeCarriedSourceKey" }.instructions.filterIsInstance<MethodInsnNode>()
            .any { it.owner == inventory.name && it.name == "toggleCarriedContainerAtPointer" })
        val toggle = inventory.methods.single { it.name == "toggleCarriedContainerAtPointer" }
        val calls = toggle.instructions.filterIsInstance<MethodInsnNode>()
        val resolve = calls.indexOfFirst { it.owner == prefix + "rendering/InventorySlotDisplay" && it.name == "activeSlotAt" }
        assertTrue(resolve >= 0)
        for (name in listOf("getCarriedInputBlocked", "getBusy", "updateModulePointer", "refreshDisplay", "isOverlayAt")) {
            val gate = calls.indexOfFirst { it.name == name }
            assertTrue(gate in 0 until resolve, "$name must precede hitting or toggling a source")
        }
        val capture = calls.indexOfFirst { it.owner == prefix + "extensions/ClientModuleRuntime" &&
            it.name == "getHasPointerGesture" }
        assertTrue(capture in 0 until resolve, "an unfocused module drag keeps ownership after leaving its rectangle")
        assertFalse(toggle.instructions.filterIsInstance<org.objectweb.asm.tree.FieldInsnNode>().any { it.name == "hoveredSlot" })
    }

    @Test fun `native child departure guards the exact Menu removal without canceling Screen cleanup`() {
        val prefix = "com/nullsora/latticeui/"
        val menu = "net/minecraft/world/inventory/AbstractContainerMenu"
        val player = "net/minecraft/world/entity/player/Player"
        val screen = "net/minecraft/client/gui/screens/Screen"
        val native = readCompiledClass("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen")
        val removed = native.methods.single { it.name == "removed" && it.desc == "()V" }
        assertEquals(1, removed.instructions.filterIsInstance<MethodInsnNode>().count { it.owner == menu && it.name == "removed" })

        val mixin = readCompiledClass(prefix + "mixin/CarriedScreenIntegrationMixin")
        val guard = mixin.methods.singleOrNull { method -> method.instructions.filterIsInstance<MethodInsnNode>().any {
            it.owner == prefix + "client/session/NativeScreenLifecycle" && it.name == "preservesMenuOnRemoval" &&
                it.desc == "(L$screen;L$menu;L$player;)Z"
        } }
        assertTrue(guard != null, "actual child Screen removal must not discard a still-live stonecutter or cartography result")
        val wrapper = requireNotNull(guard).visibleAnnotations.single { it.desc.endsWith("/WrapOperation;") }
        val settings = wrapper.values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals(listOf("removed()V"), settings["method"])
        assertEquals(1, settings["require"])
        assertEquals(1, settings["allow"])
        val at = ((settings["at"] as List<*>).single() as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals("INVOKE", at["value"])
        assertEquals("L$menu;removed(L$player;)V", at["target"])
        assertTrue(guard.instructions.filterIsInstance<MethodInsnNode>().any { it.name == "call" && it.owner.endsWith("/Operation") })
    }

    @Test fun `both hosts give shared pointer capture priority over native fallback`() {
        val prefix = "com/nullsora/latticeui/client/"
        val panel = prefix + "editing/ManagementPanel"
        fun previousCode(node: org.objectweb.asm.tree.AbstractInsnNode): org.objectweb.asm.tree.AbstractInsnNode {
            var previous = requireNotNull(node.previous)
            while (previous.opcode < 0) previous = requireNotNull(previous.previous)
            return previous
        }
        val route = prefix + "host/HostPointerRoute"
        for ((name, fallbackName, releaseName, captureName) in listOf(
            listOf("LatticeInventoryScreen", "mouseClickedContent", "mouseReleasedContent", "overlayCapturedButton"),
            listOf("SharedOverlayHost", "mousePressedAttached", "mouseReleasedAttached", "capturedButton"),
        )) {
            val host = readCompiledClass(prefix + "host/$name")
            val title = host.methods.single { it.name == "pressTitle" }
            val titleCalls = title.instructions.filterIsInstance<MethodInsnNode>()
            val keepCapture = titleCalls.single { it.name == "keepMouseCapture" }
            val nextTitle = titleCalls.single { it.owner == panel && it.name == "pressTitle" }
            assertTrue(titleCalls.indexOf(keepCapture) < titleCalls.indexOf(nextTitle),
                "$name checks its existing native control capture before starting a title press")
            val fallback = host.methods.single { it.name == fallbackName }
            val press = if (name == "LatticeInventoryScreen") fallback else host.methods.single { method ->
                method.instructions.filterIsInstance<MethodInsnNode>().any { it.owner == route && it.name == "press" }
            }
            val instructions = press.instructions.toArray().toList()
            val priority = instructions.filterIsInstance<MethodInsnNode>().single { it.owner == route && it.name == "press" }
            val branch = instructions.drop(instructions.indexOf(priority) + 1).first { it.opcode >= 0 } as org.objectweb.asm.tree.JumpInsnNode
            assertEquals(Opcodes.IFEQ, branch.opcode, "$name only falls back when title capture returned false")
            val success = instructions.subList(instructions.indexOf(branch) + 1, instructions.indexOf(branch.label))
            val returned = success.single { it.opcode == Opcodes.IRETURN }
            assertEquals(Opcodes.ICONST_1, previousCode(returned).opcode, "$name returns consumed on a title capture")
            assertTrue(success.none { it is MethodInsnNode })
            val afterTitle = instructions.drop(instructions.indexOf(branch.label))
            if (press !== fallback) assertTrue(afterTitle.filterIsInstance<MethodInsnNode>()
                .any { it.owner == host.name && it.name == fallback.name })
            val fallbackInstructions = if (press === fallback) afterTitle else fallback.instructions.toList()
            assertTrue(fallbackInstructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == panel && it.name == "mouseClicked"
            }, "$name offers the unclaimed click to management before the native screen")
            val release = host.methods.single { it.name == releaseName }.instructions.toArray().toList()
            val commonRelease = release.filterIsInstance<MethodInsnNode>().single { it.owner == panel && it.name == "mouseReleased" }
            val nativeCapture = release.filterIsInstance<org.objectweb.asm.tree.FieldInsnNode>().first { it.name == captureName }
            assertTrue(release.indexOf(commonRelease) < release.indexOf(nativeCapture), "$name releases the common capture before native control ownership")
        }
        val common = readCompiledClass(panel)
        for (method in listOf("pressTitle", "mouseReleased")) assertTrue(common.methods.filter { it.name == method }.any { candidate ->
            candidate.instructions.filterIsInstance<MethodInsnNode>().any { it.owner == prefix + "editing/LayoutUiSession" && it.name == method }
        })
    }

    @Test fun `retired key repeat is checked before either host and retirement is released at the native boundary`() {
        val prefix = "com/nullsora/latticeui/client/"
        val retirement = prefix + "extensions/ClientModuleInputRetirement"
        val events = readCompiledClass(prefix + "LatticeUIClientEvents")
        val press = events.methods.single { it.name == "sharedKey" }.instructions.filterIsInstance<MethodInsnNode>()
        val retired = press.indexOfFirst { it.owner == retirement && it.name == "isRetiredKey" }
        assertTrue(retired >= 0 && retired < press.indexOfFirst { it.name == "preModuleKey" })
        assertTrue(retired < press.indexOfFirst { it.name == "keyPressed" && it.owner.endsWith("/SharedOverlayHost") })
        assertTrue(events.methods.single { it.name == "sharedKeyRelease" }.instructions.filterIsInstance<MethodInsnNode>()
            .any { it.owner == retirement && it.name == "consumeKeyRelease" })
    }

    @Test fun `backpack tick retains owned pages while Ready stock is pending`() {
        val prefix = "com/nullsora/latticeui/client/"
        val owner = prefix + "actions/carried/CarriedContainerClientState"
        val tick = readCompiledClass(prefix + "host/LatticeInventoryScreen").methods.single { it.name == "containerTick" }
        val calls = tick.instructions.filterIsInstance<MethodInsnNode>().filter { it.owner == owner }
        assertTrue(calls.any { it.name.startsWith("ownsPage") })
        assertFalse(calls.any { it.name == "readyTokens" })
    }

    @Test fun `both hosts use the shared title and raised inventory submission order`() {
        val prefix = "com/nullsora/latticeui/client/"
        val presentation = prefix + "rendering/ModuleTitlePresentation"
        val composition = prefix + "rendering/WindowComposition"
        val renderer = prefix + "rendering/LatticeModuleRenderer"
        val shared = readCompiledClass(presentation).methods
        val passes = shared.single { it.name == "renderWindows" }.instructions.filterIsInstance<MethodInsnNode>()
        assertEquals(listOf("getLiftAfter", "draw", "subList", "draw", "renderFloating", "subList", "draw"),
            passes.filter {
                it.owner == prefix + "rendering/ModuleTitle" && it.name == "getLiftAfter" ||
                    it.owner == composition && it.name == "draw" ||
                    it.owner == "java/util/List" && it.name == "subList" ||
                    it.owner == presentation && it.name == "renderFloating"
            }.map { it.name }, "Draw the ordinary stack or insert the floating pass between the two window slices")
        val titlePass = shared.single { it.name == "render" && it.desc.endsWith("Ljava/lang/String;)V") }
            .instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(titlePass.any { it.owner == renderer && it.name == "renderTitleTrim" },
            "Title-only hover must paint the perimeter without a raised inventory")
        val floating = shared.single { it.name == "renderFloating" }.instructions.filterIsInstance<MethodInsnNode>()
        val trim = floating.indexOfFirst { it.owner == renderer && it.name == "renderTitleTrim" }
        assertTrue(trim >= 0 && trim < floating.indexOfFirst { it.owner == presentation && it.name == "drawTitle" },
            "The floating title must follow its deferred perimeter")
        for ((host, method) in listOf("LatticeInventoryScreen" to "renderWindows", "SharedOverlayHost" to "renderForeground")) {
            val methods = readCompiledClass(prefix + "host/$host").methods
            val calls = methods.single { it.name == method }.instructions.filterIsInstance<MethodInsnNode>()
            val compose = calls.single { it.owner == presentation && it.name == "renderWindows" }
            for (control in listOf("renderInPlace", "render")) {
                val panel = calls.indexOfFirst {
                    it.owner == prefix + "editing/ManagementPanel" && it.name.removeSuffix("\$default") == control
                }
                assertTrue(calls.indexOf(compose) < panel, "$host composes windows before $control")
            }
            assertFalse(calls.any { it.owner == composition && it.name == "draw" ||
                it.owner == presentation && it.name == "renderFloating" }, "$host must not bypass shared composition")
            val window = methods.map { it.instructions.filterIsInstance<MethodInsnNode>() }.single { body ->
                body.any { it.owner == presentation && it.name == "render" && it.desc.endsWith("Ljava/lang/String;)V") }
            }
            val content = window.indexOfFirst { it.owner == renderer && it.name == "renderContent" }
            assertTrue(content >= 0 && content < window.indexOfFirst { it.owner == presentation && it.name == "render" },
                "$host submits the title after its own window content")
        }
    }

    @Test fun `vanilla inventory routing consumes real Opening final installation explicit close and lifecycle invalidation`() {
        val client = "com/nullsora/latticeui/client/"
        val routing = client + "session/VanillaInventoryNavigation"
        val lifecycle = client + "session/NativeScreenLifecycle"
        val events = readCompiledClass(client + "LatticeUIClientEvents")
        val opening = events.methods.single { it.name == "opening" }.instructions.filterIsInstance<MethodInsnNode>()
        assertEquals(listOf("getNewScreen", "getCurrentScreen", "opening", "setNewScreen"), opening.map { it.name })
        assertEquals(routing, opening.single { it.name == "opening" }.owner)
        val adapter = readCompiledClass(routing)
        assertTrue(adapter.methods.single { it.name == "opening" }.instructions.filterIsInstance<MethodInsnNode>().any {
            it.owner == client + "session/InventoryScreenNavigation" && it.name == "opening"
        })
        val departure = adapter.methods.single { it.name == "open" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(departure.any { it.owner == lifecycle && it.name == "captureEnvironment" })
        assertTrue(departure.any { it.owner == client + "session/InventoryScreenNavigation" && it.name == "open" })
        val callbacks = (adapter.methods + readCompiledClass(routing + "\$open\$1").methods +
            readCompiledClass(routing + "\$open\$3").methods).flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
        assertTrue(callbacks.any { it.owner == client + "host/LatticeInventoryScreen" && it.name == "onClose" })
        assertTrue(callbacks.any { it.owner == "net/minecraft/client/gui/screens/inventory/InventoryScreen" && it.name == "<init>" })
        assertTrue(callbacks.any { it.owner == "net/minecraft/client/Minecraft" && it.name == "setScreen" })
        assertFalse(callbacks.any { it.owner == lifecycle && it.name == "open" }, "Departure must not create an old-parent return ticket")
        val native = readCompiledClass(lifecycle)
        for ((method, target) in listOf("installed" to "installed", "tick" to "tick", "invalidateAll" to "invalidateAll")) {
            assertTrue(native.methods.single { it.name == method }.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == routing && it.name == target
            }, "$method must reach the production root lifetime")
        }
        val installed = native.methods.single { it.name == "installed" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(installed.indexOfFirst { it.owner == routing && it.name == "installed" } <
            installed.indexOfFirst { it.owner == client + "interaction/ScreenInputRetirement" && it.name == "installed" })
        assertTrue(events.methods.single { it.name == "loggedOut" }.instructions.filterIsInstance<MethodInsnNode>().any {
            it.owner == lifecycle && it.name == "invalidateAll"
        })
        val environment = readCompiledClass(lifecycle + "\$Environment")
        assertTrue(environment.fields.map { it.name }.containsAll(listOf("player", "playerId", "world", "connection", "server", "endpoint", "menu")))
        val valid = environment.methods.single { it.name == "valid" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(valid.any { it.name == "stillValid" })
        assertTrue(valid.any { it.name == "hasNativeShape" })
        val mixin = readCompiledClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        val hook = mixin.methods.single { it.name == "latticeui\$vanillaInventoryClosed" }
        val settings = hook.visibleAnnotations.single { it.desc == "Lorg/spongepowered/asm/mixin/injection/Inject;" }
            .values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals(listOf("onClose()V"), settings["method"])
        assertEquals(1, settings["require"])
        assertEquals(1, settings["allow"])
        val at = ((settings["at"] as List<*>).single() as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals("HEAD", at["value"])
        assertTrue(hook.instructions.filterIsInstance<MethodInsnNode>().any { it.owner == routing && it.name == "explicitlyClosed" })
        val container = readCompiledClass("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen")
        assertTrue(container.methods.single { it.name == "onClose" && it.desc == "()V" }
            .instructions.filterIsInstance<MethodInsnNode>().any { it.name == "closeContainer" })
        readCompiledClass("net/minecraft/client/gui/screens/inventory/InventoryScreen").methods.filter { it.name == "onClose" }.forEach {
            assertTrue(it.instructions.filterIsInstance<MethodInsnNode>().any { call -> call.name == "onClose" })
        }
    }

    @Test fun `both real hosts anchor management to the taskbar but only the backpack menu offers guarded departure`() {
        val prefix = "com/nullsora/latticeui/client/"
        for ((name, rebuild) in listOf("LatticeInventoryScreen" to "rebuildInventoryWidgetsContent", "SharedOverlayHost" to "rebuildWidgetsContent")) {
            val host = readCompiledClass(prefix + "host/$name")
            assertTrue(host.methods.single { it.name == rebuild }.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == prefix + "host/HostTaskbar" && it.name == "getGear"
            })
            val all = host.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
            assertEquals(name == "LatticeInventoryScreen", all.any { it.owner == prefix + "session/VanillaInventoryNavigation" && it.name == "open" })
        }
        val inventory = readCompiledClass(prefix + "host/LatticeInventoryScreen")
        val guard = inventory.methods.single { it.name == "mayLeaveForVanillaInventory" }
        val calls = guard.instructions.filterIsInstance<MethodInsnNode>()
        for (name in listOf("getCarriedInputBlocked", "getBusy", "getCarried", "isEmpty", "latticeui\$sharedGestureActive", "getHasInputConsumption", "getHasPointerCapture"))
            assertTrue(calls.any { it.name == name }, "the real departure guard must retain $name")
        assertTrue(calls.any { it.name.startsWith("mayAcceptCarriedContainerState") })
        assertTrue(calls.any { it.name == "getInventoryDragButton" })
        val open = inventory.methods.single { it.name == "openVanillaInventory" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(open.any { it.owner == prefix + "session/VanillaInventoryNavigation" && it.name == "open" })
        assertFalse(open.any { it.name == "setScreen" })
        val toggle = readCompiledClass(prefix + "host/HostTaskbar").methods.single { it.name == "press" }
            .instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(toggle.any { it.owner == prefix + "editing/ManagementPanel" && it.name == "toggleOpen" })
        assertFalse(toggle.any { it.owner == prefix + "session/VanillaInventoryNavigation" })

        val events = readCompiledClass(prefix + "LatticeUIClientEvents")
        assertTrue(events.methods.single { it.name == "sharedKey" }.instructions.filterIsInstance<MethodInsnNode>().any {
            it.owner == inventory.name && it.name == "preModuleKey"
        })
        val beforeNative = inventory.methods.filter { it.name.startsWith("preModuleKey") }
            .flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
        assertTrue(beforeNative.any { it.owner == prefix + "editing/ManagementPanel" && it.name == "routeKey" &&
            "Lnet/minecraft/client/gui/components/events/GuiEventListener;" in it.desc },
            "The live Screen focus must reach the menu before the native inventory FIFO")
    }

    @Test fun `property narration uses the native non rendering widget bridge and retires with its host without new input hooks`() {
        val prefix = "com/nullsora/latticeui/"
        val widget = "Lnet/minecraft/client/gui/components/AbstractWidget;"
        val listener = "Lnet/minecraft/client/gui/components/events/GuiEventListener;"
        val access = readCompiledClass(prefix + "client/host/CarriedScreenAccess")
        val mixin = readCompiledClass(prefix + "mixin/CarriedScreenIntegrationMixin")
        assertTrue(access.methods.any { it.name == "latticeui\$addSharedWidget" && it.desc == "($widget)V" })
        assertTrue(access.methods.any { it.name == "latticeui\$removeSharedWidget" && it.desc == "($widget)V" })
        val add = mixin.methods.single { it.name == "latticeui\$addSharedWidget" }
        val remove = mixin.methods.single { it.name == "latticeui\$removeSharedWidget" }
        assertEquals("($widget)V", add.desc)
        assertEquals("($widget)V", remove.desc)
        assertTrue(add.visibleAnnotations.orEmpty().isEmpty() && remove.visibleAnnotations.orEmpty().isEmpty(),
            "These are explicit host bridge calls, not new native input injections")
        assertEquals(listOf("addWidget"), add.instructions.filterIsInstance<MethodInsnNode>().map { it.name })
        assertEquals("($listener)$listener", add.instructions.filterIsInstance<MethodInsnNode>().single().desc)
        val removal = remove.instructions.filterIsInstance<MethodInsnNode>()
        assertEquals(listOf("getFocused", "clearFocus", "setDragging", "removeWidget"), removal.map { it.name })
        assertEquals("($listener)V", removal.last().desc)
        val screen = readCompiledClass("net/minecraft/client/gui/screens/Screen")
        val nativeAdd = screen.methods.single { it.name == "addWidget" && it.desc == "($listener)$listener" }
        val nativeRemove = screen.methods.single { it.name == "removeWidget" && it.desc == "($listener)V" }
        for (method in listOf(nativeAdd, nativeRemove)) {
            val collections = method.instructions.filterIsInstance<org.objectweb.asm.tree.FieldInsnNode>().map { it.name }.toSet()
            assertTrue("children" in collections && "narratables" in collections,
                "Pinned native registration and retirement must include both focus children and narration")
        }
        assertFalse(nativeAdd.instructions.filterIsInstance<org.objectweb.asm.tree.FieldInsnNode>().any { it.name == "renderables" },
            "The zero-size narration proxy must not introduce another render or tooltip path")
        for ((host, rebuild, addName, removeName) in listOf(
            listOf("LatticeInventoryScreen", "rebuildInventoryWidgetsContent", "addWidget", "removeWidget"),
            listOf("SharedOverlayHost", "rebuildWidgetsContent", "latticeui\$addSharedWidget", "latticeui\$removeSharedWidget"),
        )) {
            val node = readCompiledClass(prefix + "client/host/$host")
            val calls = node.methods.single { it.name == rebuild }.instructions.filterIsInstance<MethodInsnNode>()
            val narration = calls.withIndex().filter { it.value.owner == prefix + "client/editing/ManagementPanel" && it.value.name == "getInPlaceNarration" }
            assertEquals(2, narration.size, "$host removes the same stable proxy before re-registering it")
            assertEquals(removeName, calls[narration[0].index + 1].name)
            assertEquals(addName, calls[narration[1].index + 1].name)
            assertTrue(narration[0].index < calls.indexOfFirst { it.name == "rebuild" })
            assertTrue(narration[1].index > calls.indexOfFirst { it.name == "rebuild" })
            if (host == "SharedOverlayHost") {
                val dispose = node.methods.single { it.name == "dispose" }.instructions.filterIsInstance<MethodInsnNode>()
                val proxy = dispose.indexOfFirst { it.name == "getInPlaceNarration" }
                assertTrue(proxy >= 0 && dispose[proxy + 1].name == removeName,
                    "Relinquishing an existing native Screen must remove only our proxy as well as our buttons")
            }
        }
    }

    @Test fun `physical release cleanup is wired to the raw event after GUI release ownership rather than preempting native dispatch`() {
        val native = readCompiledClass("net/minecraft/client/KeyboardHandler")
        val keyPress = native.methods.single { it.name == "keyPress" }
        val calls = keyPress.instructions.filterIsInstance<MethodInsnNode>()
        val releaseHandler = native.methods.single { method -> method.instructions.filterIsInstance<MethodInsnNode>().any { it.name == "onScreenKeyReleasedPre" } }
        assertTrue(keyPress.instructions.filterIsInstance<InvokeDynamicInsnNode>().any { invocation ->
            invocation.bsmArgs.filterIsInstance<Handle>().any { it.owner == native.name && it.name == releaseHandler.name }
        }, "The actual GUI callback is referenced by keyPress's native lambda, not a detached test adapter")
        val guiRelease = calls.indexOfFirst { it.name == "wrapScreenError" }
        val rawInput = calls.indexOfFirst { it.name == "onKeyInput" }
        assertTrue(guiRelease >= 0 && rawInput > guiRelease, "Pinned raw input publication follows the GUI handler, which may return early")
        val events = readCompiledClass("com/nullsora/latticeui/client/LatticeUIClientEvents")
        val raw = events.methods.single { it.name == "rawKey" }
        assertEquals("(Lnet/neoforged/neoforge/client/event/InputEvent\$Key;)V", raw.desc)
        val forwards = raw.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(forwards.any { it.name == "getAction" && it.desc == "()I" })
        assertTrue(forwards.any { it.name == "getKey" && it.desc == "()I" })
        assertTrue(forwards.any { it.name == "getScanCode" && it.desc == "()I" })
        assertTrue(forwards.any { it.owner == "com/nullsora/latticeui/client/session/NativeScreenLifecycle" && it.name == "rawKey" && it.desc == "(III)V" })
        val release = events.methods.single { it.name == "sharedKeyRelease" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(release.any { it.name == "consumeKeyRelease" }, "GUI matching releases remain consumed before reaching their native handler")
    }

    @Test fun `gameplay key retirement is injected before vanilla changes the mapping on repeat`() {
        val adapter = "ClientKeyboardRetirementMixin"
        val mixin = readCompiledClass("com/nullsora/latticeui/mixin/$adapter")
        val handler = mixin.methods.single { it.name == "latticeui\$beforeGameKey" }
        val inject = handler.visibleAnnotations.single { it.desc.endsWith("/Inject;") }
        val settings = inject.values.chunked(2).associate { it[0] as String to it[1] }
        val at = (settings["at"] as List<*>).filterIsInstance<AnnotationNode>().single()
            .values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals(listOf("keyPress(JIIII)V"), settings["method"])
        assertEquals(true, settings["cancellable"])
        assertEquals(1, settings["require"])
        assertEquals(1, settings["allow"])
        assertEquals("INVOKE", at["value"])

        val calls = readCompiledClass("net/minecraft/client/KeyboardHandler").methods
            .single { it.name == "keyPress" && it.desc == "(JIIII)V" }.instructions.filterIsInstance<MethodInsnNode>()
        val beforeMappings = calls.indexOf(calls.single { "L${it.owner};${it.name}${it.desc}" == at["target"] })
        val gui = calls.indexOfFirst { it.name == "wrapScreenError" }
        val firstMapping = calls.indexOfFirst { it.owner == "net/minecraft/client/KeyMapping" && it.name == "set" }
        val click = calls.indexOfFirst { it.owner == "net/minecraft/client/KeyMapping" && it.name == "click" }
        assertTrue(gui >= 0 && gui < beforeMappings && beforeMappings < firstMapping && firstMapping < click)
        assertEquals(listOf("blocksGameRepeat", "cancel"), handler.instructions.filterIsInstance<MethodInsnNode>().map { it.name })

        val config = requireNotNull(javaClass.classLoader.getResourceAsStream("latticeui.mixins.json")).reader().use {
            com.google.gson.JsonParser.parseReader(it).asJsonObject
        }
        assertTrue(config.getAsJsonArray("client").any { it.asString == adapter })
        assertFalse(config.getAsJsonArray("mixins").any { it.asString == adapter })
    }

    @Test fun `public geometry accessor is backed by both real hosts publishing and revoking the shared projection`() {
        val prefix = "com/nullsora/latticeui/"
        val accessor = readCompiledClass(prefix + "api/client/ClientHostGeometry")
        assertTrue(accessor.methods.any { it.name == "occupiedAreas" && it.desc == "(Lnet/minecraft/client/gui/screens/Screen;)Ljava/util/List;" })
        val access = readCompiledClass(prefix + "client/extensions/geometry/HostGeometryAccess")
        assertTrue(accessor.methods.single { it.name == "occupiedAreas" }.instructions.filterIsInstance<MethodInsnNode>().any {
            it.owner == "kotlin/jvm/functions/Function1" && it.name == "invoke"
        })
        val attachment = access.methods.single { it.name == "attach" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(attachment.any { it.owner == accessor.name && it.name.startsWith("install") })
        assertTrue(attachment.any { it.owner == prefix + "client/extensions/geometry/HostGeometryDirectory" && it.name == "attach" })
        val publication = readCompiledClass(prefix + "client/host/HostAreaPublication")
        val projected = publication.methods.single { it.name == "publish" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(projected.any { it.owner == prefix + "client/rendering/HostAreaProjection" && it.name == "project" })
        assertTrue(projected.any { it.owner == prefix + "api/client/HostGeometryPublisher" && it.name == "publish" })
        for ((host, attach, close) in listOf(Triple("LatticeInventoryScreen", "init", "retire"), Triple("SharedOverlayHost", "attachModuleContent", "dispose"))) {
            val node = readCompiledClass(prefix + "client/host/$host")
            assertTrue(node.methods.single { it.name == attach }.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == access.name && it.name.startsWith("attach")
            })
            val projection = node.methods.single { it.name == "publishGeometry" }.instructions.filterIsInstance<MethodInsnNode>()
            assertTrue(projection.any { it.owner == prefix + "client/editing/ManagementPanel" && it.name == "getExternalOccupiedBounds" },
                "$host must publish the common external projection rather than pointer surfaces")
            assertFalse(projection.any { it.owner == prefix + "client/editing/ManagementPanel" && it.name == "getSurfaceHits" })
            assertTrue(projection.any { it.owner == publication.name && it.name in setOf("publish", "publish\$default") })
            assertTrue(node.methods.single { it.name == "beginScreenFrame" }.instructions.filterIsInstance<MethodInsnNode>().any { it.name == "publishGeometry" })
            assertTrue(node.methods.single { it.name == close || it.name.startsWith("$close\$") &&
                it.desc == "(Z)V" }.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == publication.name && it.name == "close"
            })
        }
    }

    @Test
    fun `module cancellation hooks cover actual native init resize and both host geometry entries before layout changes`() {
        val native = readCompiledClass("net/minecraft/client/gui/screens/Screen")
        val signature = "(Lnet/minecraft/client/Minecraft;II)V"
        for (name in listOf("init", "resize")) assertTrue(native.methods.any { it.name == name && it.desc == signature })
        val adapter = "ModuleScreenGeometryMixin"
        val mixin = readCompiledClass("com/nullsora/latticeui/mixin/$adapter")
        val (handler, settings) = mixin.methods.flatMap { method -> method.visibleAnnotations.orEmpty()
            .filter { it.desc == "Lorg/spongepowered/asm/mixin/injection/Inject;" }
            .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
        }.single()
        assertEquals(listOf("init$signature", "resize$signature"), settings["method"])
        assertEquals("(Lnet/minecraft/client/Minecraft;IILorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V", handler.desc)
        val at = ((settings["at"] as List<*>).single() as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals("HEAD", at["value"])
        assertEquals(2, settings["require"])
        assertEquals(2, settings["allow"])
        val prefix = "com/nullsora/latticeui/client/"
        for ((host, entry) in listOf("LatticeInventoryScreen" to "init", "SharedOverlayHost" to "synchronizeGeometry")) {
            assertTrue(handler.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == prefix + "host/$host" && it.name == "moduleGeometryChanged" && it.desc == "()V"
            })
            val node = readCompiledClass(prefix + "host/$host")
            assertTrue(node.methods.single { it.name == "moduleGeometryChanged" }.instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == prefix + "interaction/ClientModuleHostContent" && it.name == "geometryChanged" && it.desc == "()V"
            })
            val calls = node.methods.single { it.name == entry }.instructions.filterIsInstance<MethodInsnNode>()
            val cancellation = calls.indexOfFirst { it.name == "moduleGeometryChanged" }
            val resize = calls.indexOfFirst { it.owner == "com/nullsora/latticeui/layout/LayoutSession" && it.name == "resize" }
            assertTrue(cancellation >= 0 && resize > cancellation, "$host must cancel before changing session geometry")
        }
        val config = requireNotNull(javaClass.classLoader.getResourceAsStream("latticeui.mixins.json")).reader().use {
            com.google.gson.JsonParser.parseReader(it).asJsonObject
        }
        assertTrue(config.getAsJsonArray("client").any { it.asString == adapter })
        assertFalse(config.getAsJsonArray("mixins").any { it.asString == adapter })
    }

    @Test
    fun `native press and release outside decisions retain the exact inside surface adapter contract`() {
        val container = "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen"
        val native = readCompiledClass(container)
        assertTrue(native.methods.any { it.name == "hasClickedOutside" && it.desc == "(DDIII)Z" })
        for (method in listOf("mouseClicked", "mouseReleased")) {
            assertEquals(1, native.methods.single { it.name == method && it.desc == "(DDI)Z" }
                .instructions.filterIsInstance<MethodInsnNode>().count {
                    it.owner == container && it.name == "hasClickedOutside" && it.desc == "(DDIII)Z"
                }, "$method must use the adapted outside decision")
        }
        val mixin = readCompiledClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        val (handler, settings) = mixin.methods.flatMap { method -> method.visibleAnnotations.orEmpty()
            .filter { it.desc == "Lorg/spongepowered/asm/mixin/injection/Inject;" }
            .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
        }.single { (_, settings) -> settings["method"] == listOf("hasClickedOutside") }
        assertEquals("(DDIIILorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V", handler.desc)
        assertEquals(true, settings["cancellable"])
        assertEquals(1, settings["require"])
        assertEquals(1, settings["allow"])
        val at = ((settings["at"] as List<*>).single() as AnnotationNode).values.chunked(2)
            .associate { it[0] as String to it[1] }
        assertEquals("HEAD", at["value"])
        assertTrue(handler.instructions.filterIsInstance<MethodInsnNode>().any {
            it.owner == "com/nullsora/latticeui/client/host/SharedOverlayHost" && it.name == "moduleAt" && it.desc == "(DD)Z"
        })
    }

    @Test
    fun `UI events retain real character modifier and native override descriptors and reset even canceled frames`() {
        val client = "com/nullsora/latticeui/client/"
        val events = readCompiledClass(client + "LatticeUIClientEvents")
        val keyCalls = events.methods.single { it.name == "sharedKey" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(keyCalls.any { it.name == "getModifiers" && it.desc == "()I" })
        assertTrue(keyCalls.any { it.owner == client + "host/SharedOverlayHost" && it.name == "keyPressed" && it.desc == "(III)Z" })
        val charCalls = events.methods.single { it.name == "sharedCharacter" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(charCalls.any { it.name == "getCodePoint" && it.desc == "()C" })
        assertTrue(charCalls.any { it.name == "getModifiers" && it.desc == "()I" })
        assertTrue(charCalls.any { it.owner == client + "host/SharedOverlayHost" && it.name == "charTyped" && it.desc == "(CI)Z" })
        for (name in listOf("SharedOverlayHost", "LatticeInventoryScreen")) {
            val methods = readCompiledClass(client + "host/" + name).methods
            assertTrue(methods.any { it.name == "keyPressed" && it.desc == "(III)Z" })
            assertTrue(methods.any { it.name == "charTyped" && it.desc == "(CI)Z" })
        }
        val subscription = events.methods.single { it.name == "sharedPreRender" }.visibleAnnotations.single {
            it.desc == "Lnet/neoforged/bus/api/SubscribeEvent;"
        }.values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals("HIGHEST", (subscription["priority"] as Array<*>)[1])
        assertEquals(true, subscription["receiveCanceled"])
        for (name in listOf("sharedPress", "sharedRelease", "sharedDrag", "sharedScroll", "sharedKey", "sharedKeyRelease", "sharedCharacter")) {
            val method = events.methods.single { it.name == name }
            val settings = method.visibleAnnotations.single { it.desc == "Lnet/neoforged/bus/api/SubscribeEvent;" }
                .values.chunked(2).associate { it[0] as String to it[1] }
            assertEquals("HIGHEST", (settings["priority"] as Array<*>)[1], "Existing owned input must precede normal-priority integrations")
            assertTrue(method.instructions.filterIsInstance<MethodInsnNode>().any { it.name == "setCanceled" })
        }
    }

    @Test
    fun `recipe key adapters retain original book entry and pinned native bank parent signatures`() {
        val prefix = "net/minecraft/client/gui/screens/"
        val parent = prefix + "inventory/AbstractContainerScreen"
        for ((screen, book, adapter) in listOf(
            listOf("CraftingScreen", "RecipeBookComponent", "SharedOverlayCraftingScreenMixin"),
            listOf("AbstractFurnaceScreen", "AbstractFurnaceRecipeBookComponent", "SharedOverlayFurnaceScreenMixin"),
        )) {
            val nativeKey = readCompiledClass(prefix + "inventory/$screen").methods.single { it.name == "keyPressed" && it.desc == "(III)Z" }
            val calls = nativeKey.instructions.filterIsInstance<MethodInsnNode>()
            val bookCall = calls.single { it.owner == prefix + "recipebook/$book" && it.name == "keyPressed" }
            assertEquals("(III)Z", bookCall.desc)
            assertEquals(Opcodes.INVOKEVIRTUAL, bookCall.opcode)
            val parentCall = calls.single { it.owner == parent && it.name == "keyPressed" }
            assertEquals("(III)Z", parentCall.desc)
            assertEquals(Opcodes.INVOKESPECIAL, parentCall.opcode)
            val wrapper = readCompiledClass("com/nullsora/latticeui/mixin/$adapter").methods.flatMap { method -> method.visibleAnnotations.orEmpty()
                .filter { it.desc == "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;" }
                .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
            }.single { (_, settings) -> (settings["method"] as List<*>).any { (it as String).startsWith("keyPressed") } }
            assertEquals(listOf("keyPressed(III)Z"), wrapper.second["method"])
            assertEquals("(IIILcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)Z", wrapper.first.desc)
            assertEquals(1, wrapper.second["require"])
            assertEquals(1, wrapper.second["allow"])
        }
    }

    @Test
    fun `recipe tooltip adapters intercept actual page and ghost submissions with exact native descriptors`() {
        val recipePackage = "net/minecraft/client/gui/screens/recipebook/"
        val gui = "net/minecraft/client/gui/GuiGraphics"
        val pageTooltip = "(Lnet/minecraft/client/gui/Font;Ljava/util/List;II)V"
        val ghostTooltip = "(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/world/item/ItemStack;)V"
        val config = requireNotNull(javaClass.classLoader.getResourceAsStream("latticeui.mixins.json")).reader().use {
            com.google.gson.JsonParser.parseReader(it).asJsonObject
        }
        for ((nativeClass, nativeMethod, tooltipDesc, adapter) in listOf(
            listOf("RecipeBookPage", "renderTooltip(L$gui;II)V", pageTooltip, "RecipeBookPageTooltipMixin"),
            listOf("RecipeBookComponent", "renderGhostRecipeTooltip(L$gui;IIII)V", ghostTooltip, "RecipeBookGhostTooltipMixin"),
        )) {
            val target = "L$gui;renderComponentTooltip$tooltipDesc"
            val native = readCompiledClass(recipePackage + nativeClass)
            val method = native.methods.single { it.name + it.desc == nativeMethod }
            val call = method.instructions.filterIsInstance<MethodInsnNode>().single { "L${it.owner};${it.name}${it.desc}" == target }
            assertEquals(Opcodes.INVOKEVIRTUAL, call.opcode)
            val mixin = readCompiledClass("com/nullsora/latticeui/mixin/$adapter")
            val (wrapper, settings) = mixin.methods.flatMap { handler -> handler.visibleAnnotations.orEmpty()
                .filter { it.desc == "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;" }
                .map { handler to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
            }.single()
            assertEquals(listOf(nativeMethod), settings["method"])
            assertEquals(1, settings["require"])
            assertEquals(1, settings["allow"])
            val at = ((settings["at"] as List<*>).single() as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
            assertEquals(target, at["target"])
            assertEquals("INVOKE", at["value"])
            assertEquals("(L$gui;" + tooltipDesc.substring(1, tooltipDesc.length - 2) + "Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)V", wrapper.desc)
            assertTrue(config.getAsJsonArray("client").any { it.asString == adapter })
            assertFalse(config.getAsJsonArray("mixins").any { it.asString == adapter })
        }
    }

    @Test
    fun `both floating sites use the sole cursor channel and the slot tooltip retains its staged wrapper`() {
        val container = "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen"
        val native = readCompiledClass(container)
        val renderDesc = "(Lnet/minecraft/client/gui/GuiGraphics;IIF)V"
        val floating = "L$container;renderFloatingItem(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V"
        assertEquals(2, native.methods.single { it.name == "render" && it.desc == renderDesc }.instructions.filterIsInstance<MethodInsnNode>().count {
            "L${it.owner};${it.name}${it.desc}" == floating
        })
        val display = readCompiledClass("com/nullsora/latticeui/mixin/InventorySlotDisplayMixin")
        val cursorAdapters = display.methods.flatMap { method -> method.visibleAnnotations.orEmpty()
            .filter { it.desc == "Lorg/spongepowered/asm/mixin/injection/Redirect;" }
            .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
        }.filter { (_, settings) ->
            val at = settings["at"] as AnnotationNode
            at.values.chunked(2).any { it[0] == "target" && it[1] == floating }
        }
        assertEquals(2, cursorAdapters.size)
        val ordinals = cursorAdapters.map { (method, settings) ->
            assertEquals(listOf("render$renderDesc"), settings["method"])
            assertEquals("(L$container;Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V", method.desc)
            assertEquals(1, settings["require"])
            assertEquals(1, settings["allow"])
            val at = (settings["at"] as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
            assertEquals("INVOKE", at["value"])
            at["ordinal"] as Int
        }.toSet()
        assertEquals(setOf(0, 1), ordinals, "both carried and snapback visuals use the same final channel")
        val integration = readCompiledClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        val tooltip = integration.methods.flatMap { method -> method.visibleAnnotations.orEmpty()
            .filter { it.desc == "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;" }
            .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
        }.single { (_, settings) -> settings["method"] == listOf("renderTooltip(Lnet/minecraft/client/gui/GuiGraphics;II)V") }
        assertEquals("(Lnet/minecraft/client/gui/GuiGraphics;IILcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)V", tooltip.first.desc)
        assertEquals(1, tooltip.second["require"])
        assertEquals(1, tooltip.second["allow"])
    }

    @Test
    fun `native child widget click precedes findSlot and bank priority wrapper uses the exact receiver`() {
        val native = readCompiledClass("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen")
        val click = native.methods.single { it.name == "mouseClicked" && it.desc == "(DDI)Z" }
        val calls = click.instructions.filterIsInstance<MethodInsnNode>()
        val target = "Lnet/minecraft/client/gui/screens/Screen;mouseClicked(DDI)Z"
        val dispatch = calls.single { "L${it.owner};${it.name}${it.desc}" == target }
        assertEquals(Opcodes.INVOKESPECIAL, dispatch.opcode)
        assertTrue(calls.indexOf(dispatch) < calls.indexOfFirst { it.name == "findSlot" })
        val mixin = readCompiledClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        val (wrapperMethod, wrapper) = mixin.methods.flatMap { method ->
            method.visibleAnnotations.orEmpty()
                .filter { it.desc == "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;" }
                .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
        }.single { (_, settings) ->
            val at = (settings["at"] as List<*>).single() as AnnotationNode
            at.values.chunked(2).any { it[0] == "target" && it[1] == target }
        }
        // INVOKESPECIAL uses the current target class, not the call owner Screen.
        assertEquals(
            "(Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;DDILcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)Z",
            wrapperMethod.desc,
        )
        assertEquals(listOf("mouseClicked"), wrapper["method"])
        assertEquals(1, wrapper["require"])
        assertEquals(1, wrapper["allow"])
        val at = ((wrapper["at"] as List<*>).single() as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals("INVOKE", at["value"])
    }

    @Test
    fun `native release history tail and modifier calls retain their pinned bytecode contracts`() {
        val node = readCompiledClass("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen")
        val release = node.methods.single { it.name == "mouseReleased" }
        val emptyCalls = release.instructions.filterIsInstance<MethodInsnNode>().filter { it.owner == "net/minecraft/world/item/ItemStack" && it.name == "isEmpty" }
        assertEquals(7, emptyCalls.size, "ordinal6 must be the LAST cursor check, not the earlier placement branch")
        val tailReceiver = emptyCalls.last().previous as MethodInsnNode
        assertEquals("net/minecraft/world/inventory/AbstractContainerMenu", tailReceiver.owner)
        assertEquals("getCarried", tailReceiver.name)
        val key = node.methods.single { it.name == "keyPressed" }
        assertEquals(1, key.instructions.filterIsInstance<MethodInsnNode>().count { it.name == "hasControlDown" && it.owner == node.name })
    }
}

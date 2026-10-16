package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.server.CarriedContainerPackets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import net.neoforged.bus.api.BusBuilder
import net.neoforged.bus.api.Event
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.ICancellableEvent
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.CarriedContainerSlots
import com.nullsora.latticeui.server.CarriedKind
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.neoforged.fml.loading.LoadingModList
import com.mojang.blaze3d.vertex.PoseStack

class SharedOverlayHostRoutingTest {
    private class RenderPre : Event(), ICancellableEvent
    private class RenderPost : Event()

    @Test
    fun `native press and release outside decisions retain the exact inside surface adapter contract`() {
        // Fixed 1.21.1 call-site evidence, supplementing real layout/display/painted-surface
        // queries. This does not execute a woven Screen or its native gesture algorithm.
        fun readClass(name: String) = ClassNode().also { node ->
            requireNotNull(javaClass.classLoader.getResourceAsStream("$name.class")).use { ClassReader(it).accept(node, 0) }
        }
        val container = "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen"
        val native = readClass(container)
        assertTrue(native.methods.any { it.name == "hasClickedOutside" && it.desc == "(DDIII)Z" })
        for (method in listOf("mouseClicked", "mouseReleased")) {
            assertEquals(1, native.methods.single { it.name == method && it.desc == "(DDI)Z" }
                .instructions.filterIsInstance<MethodInsnNode>().count {
                    it.owner == container && it.name == "hasClickedOutside" && it.desc == "(DDIII)Z"
                }, "$method must use the adapted outside decision")
        }
        val mixin = readClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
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
        assertEquals(1, handler.instructions.filterIsInstance<MethodInsnNode>().count {
            it.owner == "com/nullsora/latticeui/client/SharedOverlayHost" && it.name == "moduleAt" && it.desc == "(DD)Z"
        })
    }

    @Test
    fun `UI character and key event adapters retain real character modifier and native override descriptors`() {
        // Necessary platform/delegation signature evidence only, not Pre-event execution in a
        // woven Screen. Panel input/persistence behavior is exercised separately with real widgets.
        fun readClass(name: String) = ClassNode().also { node ->
            requireNotNull(javaClass.classLoader.getResourceAsStream("$name.class")).use { ClassReader(it).accept(node, 0) }
        }
        val client = "com/nullsora/latticeui/client/"
        val events = readClass(client + "LatticeUIClientEvents")
        val keyCalls = events.methods.single { it.name == "sharedKey" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(keyCalls.any { it.name == "getModifiers" && it.desc == "()I" })
        assertTrue(keyCalls.any { it.owner == client + "SharedOverlayHost" && it.name == "keyPressed" && it.desc == "(III)Z" })
        val charCalls = events.methods.single { it.name == "sharedCharacter" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(charCalls.any { it.name == "getCodePoint" && it.desc == "()C" })
        assertTrue(charCalls.any { it.name == "getModifiers" && it.desc == "()I" })
        assertTrue(charCalls.any { it.owner == client + "SharedOverlayHost" && it.name == "charTyped" && it.desc == "(CI)Z" })
        assertFalse(charCalls.any { it.name == "auxiliaryInputBlocked" })
        for (name in listOf("SharedOverlayHost", "LatticeInventoryScreen")) {
            val methods = readClass(client + name).methods
            assertTrue(methods.any { it.name == "keyPressed" && it.desc == "(III)Z" })
            assertTrue(methods.any { it.name == "charTyped" && it.desc == "(CI)Z" })
        }
    }

    @Test
    fun `recipe key adapters retain original book entry and pinned native bank parent signatures`() {
        // Fixed platform descriptors/receivers only, not woven Screen key execution.
        fun readClass(name: String) = ClassNode().also { node ->
            requireNotNull(javaClass.classLoader.getResourceAsStream("$name.class")).use { ClassReader(it).accept(node, 0) }
        }
        val prefix = "net/minecraft/client/gui/screens/"
        val parent = prefix + "inventory/AbstractContainerScreen"
        for ((screen, book, adapter) in listOf(
            listOf("CraftingScreen", "RecipeBookComponent", "SharedOverlayCraftingScreenMixin"),
            listOf("AbstractFurnaceScreen", "AbstractFurnaceRecipeBookComponent", "SharedOverlayFurnaceScreenMixin"),
        )) {
            val nativeKey = readClass(prefix + "inventory/$screen").methods.single { it.name == "keyPressed" && it.desc == "(III)Z" }
            val calls = nativeKey.instructions.filterIsInstance<MethodInsnNode>()
            val bookCall = calls.single { it.owner == prefix + "recipebook/$book" && it.name == "keyPressed" }
            assertEquals("(III)Z", bookCall.desc)
            assertEquals(Opcodes.INVOKEVIRTUAL, bookCall.opcode)
            val parentCall = calls.single { it.owner == parent && it.name == "keyPressed" }
            assertEquals("(III)Z", parentCall.desc)
            assertEquals(Opcodes.INVOKESPECIAL, parentCall.opcode)
            val wrapper = readClass("com/nullsora/latticeui/mixin/$adapter").methods.flatMap { method -> method.visibleAnnotations.orEmpty()
                .filter { it.desc == "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;" }
                .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
            }.single { (_, settings) -> (settings["method"] as List<*>).any { (it as String).startsWith("keyPressed") } }
            assertEquals(listOf("keyPressed(III)Z"), wrapper.second["method"])
            assertEquals("(IIILcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)Z", wrapper.first.desc)
            assertEquals(1, wrapper.second["require"])
            assertEquals(1, wrapper.second["allow"])
        }
        val bookKey = readClass(prefix + "recipebook/RecipeBookComponent").methods.single { it.name == "keyPressed" && it.desc == "(III)Z" }
        val nativeCalls = bookKey.instructions.filterIsInstance<MethodInsnNode>()
        for ((name, descriptor) in listOf("keyPressed" to "(III)Z", "isFocused" to "()Z", "isVisible" to "()Z")) {
            assertTrue(nativeCalls.any { it.owner == "net/minecraft/client/gui/components/EditBox" && it.name == name && it.desc == descriptor })
        }
        assertTrue(nativeCalls.any { it.name == "isOffsetNextToMainGUI" && it.desc == "()Z" })
        assertTrue(nativeCalls.any { it.name == "setVisible" && it.desc == "(Z)V" })
    }

    @Test
    fun `recipe tooltip adapters intercept actual page and ghost submissions with exact native descriptors`() {
        // Static 1.21.1 emission-site and registration contracts, not CLIENT weaving.
        fun readClass(name: String) = ClassNode().also { node ->
            requireNotNull(javaClass.classLoader.getResourceAsStream("$name.class")).use { ClassReader(it).accept(node, 0) }
        }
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
            val native = readClass(recipePackage + nativeClass)
            val method = native.methods.single { it.name + it.desc == nativeMethod }
            val call = method.instructions.filterIsInstance<MethodInsnNode>().single { "L${it.owner};${it.name}${it.desc}" == target }
            assertEquals(Opcodes.INVOKEVIRTUAL, call.opcode)
            val mixin = readClass("com/nullsora/latticeui/mixin/$adapter")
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
    fun `native source background preserves native origin below item and count without lowering module stages`() {
        // Real PoseStack / pinned native offsets, not GPU pixels or a woven Screen.
        val pose = PoseStack()
        pose.translate(17.0f, 23.0f, 1000.0f)
        UiLayers.place(pose, UiSurface.NATIVE_SOURCE_BACKGROUND, NativeUiPath.NONE)
        val sourceDepth = pose.last().pose().m32()
        assertEquals(1000.0f, sourceDepth, "L00 keeps the original native origin")
        pose.pushPose()
        pose.translate(0.0f, 0.0f, 100.0f) // AbstractContainerScreen.renderSlot.
        pose.translate(0.0f, 0.0f, 150.0f) // GuiGraphics.renderItem.
        assertEquals(1250.0f, pose.last().pose().m32())
        assertTrue(sourceDepth < pose.last().pose().m32())
        pose.popPose()
        pose.pushPose()
        pose.translate(0.0f, 0.0f, 100.0f)
        pose.translate(0.0f, 0.0f, 200.0f) // Native item-count decorations.
        assertEquals(1300.0f, pose.last().pose().m32())
        pose.popPose()
        assertEquals(sourceDepth, pose.last().pose().m32(), "native highlight uses this depth after the background flush")
        UiLayers.place(pose, UiSurface.MODULE, NativeUiPath.NONE)
        assertEquals(2000.0f, pose.last().pose().m32())
        UiLayers.place(pose, UiSurface.MANAGEMENT, NativeUiPath.NONE)
        assertEquals(5200.0f, pose.last().pose().m32())
    }

    @Test
    fun `pinned native floating suppression and staged slot tooltip keep exact descriptors and receiver contracts`() {
        // Necessary static platform contracts only: neither CLIENT weaving nor GPU execution.
        fun readClass(name: String) = ClassNode().also { node ->
            requireNotNull(javaClass.classLoader.getResourceAsStream("$name.class")).use { ClassReader(it).accept(node, 0) }
        }
        val container = "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen"
        val native = readClass(container)
        val renderDesc = "(Lnet/minecraft/client/gui/GuiGraphics;IIF)V"
        val floating = "L$container;renderFloatingItem(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V"
        assertEquals(2, native.methods.single { it.name == "render" && it.desc == renderDesc }.instructions.filterIsInstance<MethodInsnNode>().count {
            "L${it.owner};${it.name}${it.desc}" == floating
        })
        val display = readClass("com/nullsora/latticeui/mixin/InventorySlotDisplayMixin")
        val cursorAdapters = display.methods.flatMap { method -> method.visibleAnnotations.orEmpty()
            .filter { it.desc == "Lorg/spongepowered/asm/mixin/injection/Redirect;" }
            .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
        }.filter { (_, settings) ->
            val at = settings["at"] as AnnotationNode
            at.values.chunked(2).any { it[0] == "target" && it[1] == floating }
        }
        assertEquals(2, cursorAdapters.size)
        val ordinals = mutableSetOf<Int>()
        cursorAdapters.forEach { (method, settings) ->
            assertEquals(listOf("render$renderDesc"), settings["method"])
            assertEquals("(L$container;Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V", method.desc)
            assertEquals(1, settings["require"])
            assertEquals(1, settings["allow"])
            val at = (settings["at"] as AnnotationNode).values.chunked(2).associate { it[0] as String to it[1] }
            ordinals += at["ordinal"] as Int
        }
        assertEquals(setOf(0, 1), ordinals, "both carried and snapback visuals use the same final channel")
        val integration = readClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        val tooltip = integration.methods.flatMap { method -> method.visibleAnnotations.orEmpty()
            .filter { it.desc == "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;" }
            .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
        }.single { (_, settings) -> settings["method"] == listOf("renderTooltip(Lnet/minecraft/client/gui/GuiGraphics;II)V") }
        assertEquals("(Lnet/minecraft/client/gui/GuiGraphics;IILcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)V", tooltip.first.desc)
        assertEquals(1, tooltip.second["require"])
        assertEquals(1, tooltip.second["allow"])
    }

    @Test
    fun `visible surface backgrounds own covered pointers while hidden surfaces tooltip and cursor cannot intercept`() {
        val hits = listOf(
            UiSurfaceHit(UiSurface.MODULE, UiRect(0.0, 0.0, 80.0, 80.0)),
            UiSurfaceHit(UiSurface.PROTECTION, UiRect(0.0, 0.0, 80.0, 80.0)),
            UiSurfaceHit(UiSurface.CONTROLS, UiRect(0.0, 0.0, 36.0, 63.0)),
            UiSurfaceHit(UiSurface.MANAGEMENT, UiRect(10.0, 10.0, 60.0, 60.0)),
            UiSurfaceHit(UiSurface.BANNER, UiRect(0.0, 60.0, 80.0, 10.0)),
            UiSurfaceHit(UiSurface.POPUP, UiRect(0.0, 0.0, 80.0, 80.0), visible = false),
            UiSurfaceHit(UiSurface.TOOLTIP, UiRect(0.0, 0.0, 80.0, 80.0)),
            UiSurfaceHit(UiSurface.CURSOR, UiRect(0.0, 0.0, 80.0, 80.0)),
        )
        assertEquals(UiSurface.MANAGEMENT, UiLayers.pointerOwner(20.0, 20.0, hits), "management background covers controls and edit labels")
        assertEquals(UiSurface.BANNER, UiLayers.pointerOwner(20.0, 65.0, hits))
        assertEquals(UiSurface.PROTECTION, UiLayers.pointerOwner(5.0, 5.0, hits), "active L20 protection is above L10 controls")
        assertEquals(UiSurface.PROTECTION, UiLayers.pointerOwner(75.0, 75.0, hits))
        assertNull(UiLayers.pointerOwner(90.0, 90.0, hits))
        assertEquals(UiSurface.PROTECTION, UiLayers.pointerOwner(20.0, 20.0, hits.map {
            if (it.surface == UiSurface.MANAGEMENT) it.copy(visible = false) else it
        }), "a collapsed management page exposes the active protection surface")
        assertEquals(UiSurface.CONTROLS, UiLayers.pointerOwner(5.0, 5.0, hits.filter { it.surface != UiSurface.PROTECTION }),
            "without an overlying protection tool, the entire entry background owns input")
    }

    @Test
    fun `absolute UI stages discard inherited Z and pin native text and floating item inside their bands`() {
        val pose = PoseStack()
        pose.translate(10.0f, 20.0f, 2350.0f)
        UiLayers.place(pose, UiSurface.MANAGEMENT, NativeUiPath.NONE)
        assertEquals(5200.0f, pose.last().pose().m32(), "management must cover native button text/shadow offsets, not share the controls' depth")
        assertEquals(10.0f, pose.last().pose().m30())
        assertEquals(20.0f, pose.last().pose().m31())
        UiLayers.place(pose, UiSurface.TOOLTIP, NativeUiPath.TOOLTIP)
        pose.translate(0.0f, 0.0f, 400.0f) // Actual 1.21.1 tooltip background/text offset.
        assertEquals(7000.0f, pose.last().pose().m32())
        UiLayers.place(pose, UiSurface.CURSOR, NativeUiPath.FLOATING)
        pose.translate(0.0f, 0.0f, 232.0f) // Native floating origin, not the old outer +600.
        assertEquals(8200.0f, pose.last().pose().m32())
        pose.translate(0.0f, 0.0f, 200.0f) // Native count decorations stay in L70.
        assertEquals(8400.0f, pose.last().pose().m32())
        UiLayers.place(pose, UiSurface.SLOT, NativeUiPath.SLOT)
        pose.translate(0.0f, 0.0f, 100.0f)
        assertEquals(2200.0f, pose.last().pose().m32())
        pose.translate(0.0f, 0.0f, 200.0f)
        assertEquals(2400.0f, pose.last().pose().m32())
    }

    @Test
    fun `a painted known native frame owns exactly one final cursor channel including disabled settings`() {
        val frame = SharedOverlayRenderFrame()
        frame.begin(false)
        assertFalse(frame.claimCursor(), "no cursor before a proven native surface and its UI pass")
        frame.nativeSurface()
        assertFalse(frame.claimCursor(), "native render must not steal the tail before management and tooltips")
        assertTrue(frame.paintOverlay())
        assertTrue(frame.claimCursor())
        assertFalse(frame.claimCursor(), "another Post or tail cannot draw a second cursor")
        frame.begin(false)
        assertTrue(frame.paintOverlay())
        assertFalse(frame.claimCursor(), "unknown self-drawn surfaces keep their original cursor algorithm")
        frame.begin(false)
        frame.recipeSurface()
        assertTrue(frame.paintOverlay())
        assertFalse(frame.presentation(false).drawModules)
        assertTrue(frame.claimCursor(), "surviving disabled settings still require the sole final cursor")
        assertFalse(frame.claimCursor())
    }

    @Test
    fun `unsupported native geometry is rejected before protection persistence preconditions can throw`() {
        val body = UiRect(30.0, 20.0, 176.0, 166.0)
        assertTrue(supportedSharedOverlayGeometry(body, mapOf("body" to body)))
        assertFalse(supportedSharedOverlayGeometry(body.copy(width = 0.0)))
        assertFalse(supportedSharedOverlayGeometry(body.copy(height = 5000.0)))
        assertFalse(supportedSharedOverlayGeometry(body.copy(left = Double.NaN)))
        assertFalse(supportedSharedOverlayGeometry(body, mapOf("recipe_book" to UiRect(2_000_000.0, 0.0, 147.0, 166.0))))
        assertFalse(supportedSharedOverlayGeometry(body, (0..128).associate { "recipe_tabs:$it" to UiRect(10.0, 10.0, 35.0, 27.0) }))
    }

    @Test
    fun `geometry retirement owns exactly the matching observed release and never invents or permanently retains a press`() {
        val routing = SharedOverlayHostRouting({ SharedOverlayHostRouting.Context(true, true, false, false) }, {})
        routing.retirePointerInput(capturedButton = 0, nativePressedButton = null) // settings press, rebuilt controls
        assertFalse(routing.consumeRetiredRelease(1), "unrelated release is still native")
        assertTrue(routing.consumeRetiredRelease(0), "settings mutation cannot pass its matching release through")
        assertFalse(routing.consumeRetiredRelease(0), "later native release is not permanently blocked without a new press")
        routing.retirePointerInput(null, null) // Resize when a native callback has not run, or idle geometry change.
        assertFalse(routing.consumeRetiredRelease(0), "resize must not invent native mouse input")
        routing.retirePointerInput(null, 1) // Only an actually executed nativePress can supply this button.
        routing.newPointerPress(1)
        assertFalse(routing.consumeRetiredRelease(1), "new native gesture replaces the retired one")
    }

    @Test
    fun `policy withdrawal primitives retire real bank slots and old coordinates but retain native epoch FIFO`() {
        // Real bank/native Slot primitives and production FIFO at the agreed session seam.
        // These are withdrawal primitives, not execution of the Host/Owner close path.
        // No woven Screen, transport or GameTest authority is exercised here.
        if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        val menu = object : AbstractContainerMenu(null, 7), CarriedContainerSlots {
            private val access = CarriedContainerAccess.CarriedMenuSession()
            init { addSlot(Slot(SimpleContainer(1), 0, 8, 8)) }
            override fun `latticeui$carriedAccess`() = access
            override fun quickMoveStack(player: Player, slot: Int): ItemStack = ItemStack.EMPTY
            override fun stillValid(player: Player) = true
        }
        CarriedContainerClientState.reset()
        try {
            val native = menu.slots.single()
            native.set(ItemStack(Items.STONE, 4))
            CarriedContainerAccess.confirmClientHost(menu, 61)
            CarriedContainerAccess.setClientBank(menu, 0, CarriedKind.SHULKER, 62)
            assertTrue(CarriedContainerAccess.ensureSlots(menu))
            val bank = CarriedContainerAccess.externalSlots(menu).first()
            assertTrue(bank.mayPlace(ItemStack(Items.STONE)))
            CarriedContainerClientState.opened(CarriedContainerPackets.State(63, 62, 9, 0, bankId = 0, epoch = 61, containerId = 7))
            val sent = mutableListOf<CarriedInteractionSession.Command<Slot>>()
            val fifo = CarriedInteractionSession<Slot>({ menu.stateId }, { sent += it }, {})
            fifo.bind(61)
            fifo.receive(CarriedInteractionSession.Receipt(61, 1, 0, menu.stateId, 0)) {}
            fifo.nativeCallback { fifo.submit(native); true }
            fifo.nativeCallback { bank.safeInsert(native.item.copy()); error("retired coordinate must never operate the hidden bank") }
            fifo.cancelNativeCallbacks()
            assertTrue(CarriedContainerClientState.beginClosing(62))
            // This is the actual mirror-withdrawal primitive called by Owner.invalidated.
            CarriedContainerAccess.setClientBank(menu, 0, null)
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            assertTrue(CarriedContainerClientState.awaitingClose)
            assertFalse(bank.mayPlace(ItemStack(Items.STONE)))
            assertEquals(1, bank.safeInsert(ItemStack(Items.STONE)).count, "stale real Slot reference rejects new placement")
            assertNull(CarriedContainerAccess.interactionSlot(menu, bank.index))
            assertTrue(CarriedContainerAccess.externalSlots(menu).isEmpty())
            assertTrue(CarriedContainerAccess.ownsInteractions(menu), "last bank close is not Screen/epoch close")
            assertEquals(native, CarriedContainerAccess.interactionSlot(menu, 0))
            CarriedContainerClientState.closed(62)
            assertFalse(CarriedContainerClientState.awaitingClose)
            assertTrue(fifo.receive(CarriedInteractionSession.Receipt(61, 2, 1, menu.stateId, 0)) {})
            fifo.nativeCallback { fifo.submit(native); true }
            assertEquals(2, sent.size)
            assertEquals(61L, sent.last().epoch)
            assertEquals(2L, sent.last().sequence)
            assertEquals(native, sent.last().intent)
            assertFalse(fifo.receive(CarriedInteractionSession.Receipt(61, 1, 0, menu.stateId, 0)) { native.set(ItemStack.EMPTY) })
            assertEquals(4, native.item.count, "stale pre-close snapshot cannot overwrite native stock")
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `disabled native and recipe frames retain one last cursor pass above their settings without public modules`() {
        val frame = SharedOverlayRenderFrame()
        frame.begin(false)
        assertFalse(frame.presentation(false).drawCursor, "unknown custom surface has no proven cursor to defer")
        frame.nativeSurface()
        val native = frame.presentation(false)
        assertFalse(native.drawModules)
        assertTrue(native.drawCursor, "disabled settings still need the sole last native cursor pass")
        assertTrue(frame.paintOverlay())
        assertFalse(frame.paintOverlay(), "a second Post cannot redraw settings or cursor")
        frame.begin(false)
        frame.recipeSurface()
        assertTrue(frame.presentation(false).drawCursor)
        assertFalse(frame.presentation(false).drawModules)
        assertTrue(frame.paintOverlay())
        assertFalse(frame.paintOverlay())
    }

    @Test
    fun `source count guard is statically injected at setCount HEAD not a deferred sync observation`() {
        // Static injection-site evidence only. GameTests separately exercise real count
        // writes and Slot/Container consumers; this does not execute a woven ItemStack.
        val node = ClassNode()
        requireNotNull(javaClass.classLoader.getResourceAsStream("com/nullsora/latticeui/mixin/ItemStackSourceCountMixin.class")).use {
            ClassReader(it).accept(node, 0)
        }
        val method = node.methods.single { it.instructions.filterIsInstance<MethodInsnNode>().any { call ->
            call.owner == "com/nullsora/latticeui/server/CarriedContainerAccess" && call.name == "beforeSourceCountChange"
        } }
        val inject = method.visibleAnnotations.single { it.desc == "Lorg/spongepowered/asm/mixin/injection/Inject;" }
        val settings = inject.values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals(listOf("setCount"), settings["method"])
        val at = (settings["at"] as List<*>).single() as AnnotationNode
        val location = at.values.chunked(2).associate { it[0] as String to it[1] }
        assertEquals("HEAD", location["value"])
        assertEquals(false, settings["cancellable"] ?: false)
        assertTrue(method.instructions.filterIsInstance<MethodInsnNode>().any {
            it.owner == "com/nullsora/latticeui/server/CarriedContainerAccess" && it.name == "beforeSourceCountChange" &&
                it.opcode == Opcodes.INVOKESTATIC && it.desc == "(Lnet/minecraft/world/item/ItemStack;I)V"
        })
    }

    @Test
    fun `existing GameTest entrypoints remain static Java void and fixture runner closes before succeed`() {
        fun readClass(name: String) = ClassNode().also { node ->
            requireNotNull(javaClass.classLoader.getResourceAsStream("com/nullsora/latticeui/gametest/$name.class")).use {
                ClassReader(it).accept(node, 0)
            }
        }
        for (name in listOf("EnderAccessGameTests", "ShulkerAccessGameTests", "SourceRestoreGameTests", "BatchRestoreGameTests",
            "LifecycleRestoreGameTests", "OriginalGuiCoexistenceGameTests", "GenericOverlayGameTests",
            "SharedOverlayContainerGameTests", "MultiContainerInteractionGameTests")) {
            val tests = readClass(name).methods.filter { method ->
                method.visibleAnnotations.orEmpty().any { it.desc == "Lnet/minecraft/gametest/framework/GameTest;" }
            }
            assertTrue(tests.isNotEmpty(), name)
            for (method in tests) {
                assertTrue(method.access and Opcodes.ACC_STATIC != 0, "$name.${method.name}")
                assertEquals("(Lnet/minecraft/gametest/framework/GameTestHelper;)V", method.desc, "$name.${method.name}")
            }
        }
        val run = readClass("GameTestPlayers\$Companion").methods.single { it.name == "run" }
        val calls = run.instructions.filterIsInstance<MethodInsnNode>()
        val succeeds = calls.withIndex().filter { it.value.owner == "net/minecraft/gametest/framework/GameTestHelper" && it.value.name == "succeed" }
        val closes = calls.withIndex().filter { it.value.name == "closeFinally" }
        assertEquals(1, succeeds.size)
        assertTrue(closes.isNotEmpty())
        assertTrue(closes.all { it.index < succeeds.single().index }, "normal and exceptional use cleanup precede success")
    }

    @Test
    fun `subscriber cancellation configuration and frame state revoke stale bank input on a real event bus`() {
        // Read production subscription configuration, then register substitute callbacks on a
        // real bus. This verifies priority/configuration/frame state, not Screen execution or
        // the production subscriber's delegation (no Minecraft client is started).
        val node = ClassNode()
        requireNotNull(javaClass.classLoader.getResourceAsStream("com/nullsora/latticeui/client/LatticeUIClientEvents.class")).use {
            ClassReader(it).accept(node, 0)
        }
        val subscription = node.methods.single { it.name == "sharedPreRender" }.visibleAnnotations.single {
            it.desc == "Lnet/neoforged/bus/api/SubscribeEvent;"
        }
        val settings = subscription.values.orEmpty().chunked(2).associate { it[0] as String to it[1] }
        val priority = (settings["priority"] as? Array<*>)?.let { EventPriority.valueOf(it[1] as String) } ?: EventPriority.NORMAL
        val receiveCanceled = settings["receiveCanceled"] as? Boolean ?: false

        for (cancelPriority in listOf(EventPriority.HIGHEST, EventPriority.LOWEST)) {
            val frame = SharedOverlayRenderFrame()
            val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(801, 601) }
            val bank = layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(true)))!!
            val display = InventorySlotDisplay(layout.visibleModuleViews, mapOf(bank.instanceId to 46))
            val rect = requireNotNull(display.rect(46))
            val paints = mutableListOf<Boolean>()
            val bankIntents = mutableListOf<Int>()
            val routing = SharedOverlayHostRouting({ SharedOverlayHostRouting.Context(true, true, true, false) }, {})
            var cancel = false
            val bus = BusBuilder.builder().build()
            // Registered first, so HIGHEST cancellation can precede even a HIGHEST reset.
            bus.addListener(cancelPriority, RenderPre::class.java) { if (cancel) it.isCanceled = true }
            bus.addListener(priority, receiveCanceled, RenderPre::class.java) { frame.begin(false) }
            bus.addListener(RenderPost::class.java) { if (frame.paintOverlay()) paints += frame.drawsCursor }
            fun render(native: Boolean) {
                val pre = bus.post(RenderPre())
                if (!pre.isCanceled && native) frame.nativeSurface()
                bus.post(RenderPost()) // ClientHooks posts this even if Pre was canceled.
                bus.post(RenderPost()) // An extra overlay pass must not duplicate slots/cursor.
            }
            fun clickBank() {
                val target = routing.resolveTarget {
                    if (frame.stockInputAllowed && display.hits(46, rect.left + 7, rect.top + 7)) 46 else null
                }
                routing.preInput { if (target != null) bankIntents += target; true }
            }

            render(native = true); clickBank()
            assertEquals(listOf(46), bankIntents)
            cancel = true
            render(native = true); clickBank()
            assertEquals(listOf(46), bankIntents, "canceled frame must not submit another bank intent at the old coordinates")
            assertFalse(frame.stockInputAllowed)
            assertFalse(frame.nativeStockVisible)
            assertEquals(listOf(true, false), paints, "Post repaints management once but not a stale bank cursor")
            assertTrue(display.hits(46, rect.left + 7, rect.top + 7), "denial is frame authority, not a vanished layout")

            cancel = false
            render(native = false); clickBank() // Unknown self-drawn screen: management-only fallback.
            assertEquals(listOf(46), bankIntents)
            assertFalse(frame.stockInputAllowed)
            assertFalse(frame.drawsCursor)
            assertEquals(listOf(true, false, false), paints)
            render(native = true); clickBank()
            assertEquals(listOf(46, 46), bankIntents, "normal painted surface may reacquire input next frame")
            assertEquals(listOf(true, false, false, true), paints)
        }
    }

    @Test
    fun `recipe regions constrain layout independently and leave the native gap free`() {
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(640, 360) }
        val body = UiRect(321.0, 97.0, 176.0, 166.0)
        val book = UiRect(160.0, 97.0, 147.0, 166.0)
        val tab = UiRect(128.0, 98.0, 37.0, 31.0)
        val regions = sharedOverlayProtectedRegions(body, book, listOf(tab))
        assertEquals(listOf(body, book, tab), regions.values.toList())
        layout.setProtectedRegions(regions.values.toList())
        assertFalse(regions.values.any { it.contains(314.0, 150.0) }, "14px native gap must not become one bounding-box reservation")
        assertEquals(mapOf("body" to body), sharedOverlayProtectedRegions(body, null, emptyList()))
    }

    @Test
    fun `recipe protection retains independently positioned body at narrow and wide sizes`() {
        val narrowBody = UiRect(92.0, 37.0, 176.0, 166.0)
        val narrowBook = UiRect(106.0, 37.0, 147.0, 166.0)
        assertEquals(narrowBook, sharedOverlayProtectedRegions(narrowBody, narrowBook, emptyList())["recipe_book"])
        assertEquals(mapOf("body" to narrowBody), sharedOverlayProtectedRegions(narrowBody, null, emptyList()))
        val wideBody = UiRect(321.0, 97.0, 176.0, 166.0)
        assertEquals(wideBody, sharedOverlayProtectedRegions(wideBody, UiRect(160.0, 97.0, 147.0, 166.0), emptyList())["body"])
    }

    @Test
    fun `native child widget click has one super dispatch before findSlot and one exact bank priority wrapper`() {
        fun readClass(name: String) = ClassNode().also { node ->
            requireNotNull(javaClass.classLoader.getResourceAsStream("$name.class")).use { ClassReader(it).accept(node, 0) }
        }
        val native = readClass("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen")
        val click = native.methods.single { it.name == "mouseClicked" && it.desc == "(DDI)Z" }
        val calls = click.instructions.filterIsInstance<MethodInsnNode>()
        val target = "Lnet/minecraft/client/gui/screens/Screen;mouseClicked(DDI)Z"
        val dispatch = calls.single { "L${it.owner};${it.name}${it.desc}" == target }
        assertEquals(Opcodes.INVOKESPECIAL, dispatch.opcode)
        assertTrue(calls.indexOf(dispatch) < calls.indexOfFirst { it.name == "findSlot" })
        val mixin = readClass("com/nullsora/latticeui/mixin/CarriedScreenIntegrationMixin")
        val (wrapperMethod, wrapper) = mixin.methods.flatMap { method ->
            method.visibleAnnotations.orEmpty()
                .filter { it.desc == "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;" }
                .map { method to it.values.chunked(2).associate { entry -> entry[0] as String to entry[1] } }
        }.single { (_, settings) ->
            val at = (settings["at"] as List<*>).single() as AnnotationNode
            at.values.chunked(2).any { it[0] == "target" && it[1] == target }
        }
        // Precise static signature contract, not woven CLIENT startup or Screen execution.
        // INVOKESPECIAL uses the current target class as receiver, not the call owner Screen.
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
    fun `pinned native client release tail and modifier calls retain their bytecode contracts without loading a screen`() {
        val node = ClassNode()
        val resource = requireNotNull(javaClass.classLoader.getResourceAsStream("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen.class"))
        resource.use { ClassReader(it).accept(node, 0) } // Data only; no Minecraft instance or client execution.
        val release = node.methods.single { it.name == "mouseReleased" }
        val emptyCalls = release.instructions.filterIsInstance<MethodInsnNode>().filter { it.owner == "net/minecraft/world/item/ItemStack" && it.name == "isEmpty" }
        assertEquals(7, emptyCalls.size, "pinned ordinal6 must be the LAST cursor check, not the earlier placement branch")
        val tailReceiver = emptyCalls.last().previous as MethodInsnNode
        assertEquals("net/minecraft/world/inventory/AbstractContainerMenu", tailReceiver.owner)
        assertEquals("getCarried", tailReceiver.name)
        val key = node.methods.single { it.name == "keyPressed" }
        assertEquals(1, key.instructions.filterIsInstance<MethodInsnNode>().count { it.name == "hasControlDown" && it.owner == node.name })
    }
    @Test
    fun `recipe native and unknown frame states paint once and deny unpainted stock`() {
        run {
            val frame = SharedOverlayRenderFrame()
            frame.begin(recipeScreen = false)
            frame.recipeSurface() // Model the recipe-render notification, not an actual Screen render.
            assertFalse(frame.stockInputAllowed, "before overlay painting")
            assertTrue(frame.paintOverlay(), "recipe-only surface authorizes the painted bank panel and cursor")
            assertTrue(frame.stockInputAllowed)
            assertFalse(frame.nativeStockVisible, "narrow book skipped the native body: its invisible original slots cannot be hit")
            assertTrue(frame.drawsCursor)
            assertFalse(frame.paintOverlay(), "post and explicit recipe paths cannot duplicate bank or cursor")
            frame.begin(recipeScreen = true)
            frame.nativeSurface()
            assertTrue(frame.nativeStockVisible)
            assertFalse(frame.stockInputAllowed, "previous frame cannot authorize this frame's unpainted bank")
            assertTrue(frame.paintOverlay())
            assertFalse(frame.paintOverlay())
        }
        val unknown = SharedOverlayRenderFrame()
        unknown.begin(recipeScreen = false)
        assertTrue(unknown.paintOverlay(), "unknown no-base screen still gets management fallback")
        assertFalse(unknown.stockInputAllowed, "unknown self-drawing native gesture path must not route invisible/unproven stock")
        assertFalse(unknown.drawsCursor, "unknown screen may already draw its cursor: fallback must not duplicate it")
        unknown.begin(recipeScreen = false)
        unknown.nativeSurface()
        assertTrue(unknown.paintOverlay())
        assertTrue(unknown.stockInputAllowed, "standard unregistered base-render screen remains automatic")
        assertTrue(unknown.drawsCursor)
    }
    @Test
    fun `queued Ctrl Q and plain Q keep event modifiers in both directions after physical keys change`() {
        val sent = mutableListOf<CarriedInteractionSession.Command<Int>>()
        val observed = mutableListOf<CarriedInputFrame>()
        val session = CarriedInteractionSession<Int>({ 1 }, { sent += it }, {})
        session.bind(6)
        session.receive(CarriedInteractionSession.Receipt(6, 1, 0, 1, 0)) {}
        session.submit(9) // Earlier bank click, not yet acknowledged.
        var control = true
        val stackDrop = CarriedInputFrame(100, true, control, true)
        session.nativeEvent(stackDrop) { observed += it; session.submit(if (it.control) 1 else 0); true }
        control = false
        val singleDrop = CarriedInputFrame(110, false, control, false)
        session.nativeEvent(singleDrop) { observed += it; session.submit(if (it.control) 1 else 0); true }
        control = true // Live keyboard now says the opposite of the second captured Q event.
        session.receive(CarriedInteractionSession.Receipt(6, 2, 1, 1, 0)) {}
        session.receive(CarriedInteractionSession.Receipt(6, 3, 2, 1, 0)) {}
        assertTrue(control)
        assertEquals(listOf(9, 1, 0), sent.map { it.intent })
        assertEquals(listOf(stackDrop, singleDrop), observed)
    }
    @Test
    fun `authoritative cursor release settles before rapid same slot pickup so it is not double collect`() {
        data class Action(val slot: Int, val collect: Boolean)
        val sent = mutableListOf<CarriedInteractionSession.Command<Action>>()
        var cursor = 0
        var lastSlot = -1
        var lastTime = 0L
        var double = false
        var skipRelease = false
        val session = CarriedInteractionSession<Action>({ 1 }, { sent += it }, {})
        session.bind(5)
        session.receive(CarriedInteractionSession.Receipt(5, 1, 0, 1, 0)) {}
        // Callback/FIFO state fixture: gesture decisions observe the receipt-applied cursor.
        // It does not execute a native Screen or validate native gesture code end-to-end.
        fun press(slot: Int, time: Long) = session.nativeCallback {
            double = slot == lastSlot && time - lastTime < 250
            skipRelease = cursor == 0
            if (skipRelease) session.submit(Action(slot, false))
            lastSlot = slot; lastTime = time; true
        }
        fun release(slot: Int) = session.nativeCallback {
            if (double) { session.submit(Action(slot, true)); lastTime = 0 }
            else if (skipRelease) { skipRelease = false; return@nativeCallback true }
            else if (cursor > 0) session.submit(Action(slot, false))
            session.afterIntents { if (cursor == 0) lastTime = 0 }
            true
        }
        fun ack(sequence: Long, count: Int) = session.receive(CarriedInteractionSession.Receipt(5, sequence + 1, sequence, 1, 0)) { cursor = count }
        press(0, 1000); release(0); ack(1, 1) // A pickup
        press(1, 1100); release(1) // Empty B place; its immediate callback still sees cursor 1.
        press(1, 1200); release(1) // Actual later B pickup queued while placement is in flight.
        ack(2, 0); ack(3, 1)
        assertEquals(listOf(Action(0, false), Action(1, false), Action(1, false)), sent.map { it.intent })
        assertEquals(1, cursor)
        assertFalse(session.busy)
        // A true rapid double click with nonempty cursor must still collect, not be disabled.
        press(1, 1300); release(1)
        assertTrue(sent.last().intent.collect)
    }
    @Test
    fun `geometry withdrawal drops old coordinate events but finishes already generated native drag intents`() {
        val sent = mutableListOf<CarriedInteractionSession.Command<String>>()
        val session = CarriedInteractionSession<String>({ 1 }, { sent += it }, {})
        session.bind(4)
        session.receive(CarriedInteractionSession.Receipt(4, 1, 0, 1, 0)) {}
        session.nativeCallback { listOf("start", "bank", "native", "end").forEach(session::submit); true }
        session.nativeCallback { error("old screen coordinates must not be replayed after layout geometry changed") }
        session.cancelNativeCallbacks()
        for (sequence in 1L..4L) session.receive(CarriedInteractionSession.Receipt(4, sequence + 1, sequence, 1, 0)) {}
        assertEquals(listOf("start", "bank", "native", "end"), sent.map { it.intent })
        assertFalse(session.busy)
    }

    @Test
    fun `native callback exception cancels pending intents and releases scope for the next input`() {
        val sent = mutableListOf<CarriedInteractionSession.Command<String>>()
        var cancelled = 0
        val session = CarriedInteractionSession<String>({ 1 }, { sent += it }, { cancelled++ })
        session.bind(9)
        session.receive(CarriedInteractionSession.Receipt(9, 1, 0, 1, 0)) {}
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) {
            session.nativeCallback { session.submit("uncommitted"); throw IllegalStateException("callback") }
        }
        assertEquals(1, cancelled)
        assertTrue(sent.isEmpty())
        assertFalse(session.busy)
        session.nativeCallback { session.submit("next"); true }
        assertEquals("next", sent.single().intent)
    }
    @Test
    fun `authoritative FIFO replays release after cursor receipt and drains one native drag before next press`() {
        var nativeState = 1
        val sent = mutableListOf<CarriedInteractionSession.Command<String>>()
        val callbacks = mutableListOf<String>()
        val session = CarriedInteractionSession<String>({ nativeState }, { sent += it }, { callbacks += "cancel" })
        session.bind(42)
        assertTrue(session.receive(CarriedInteractionSession.Receipt(42, 3, 0, 1, 0)) { callbacks += "ready:$it" })
        session.nativeCallback { callbacks += "bank-press"; session.submit("bank-pickup"); true }
        session.nativeCallback { callbacks += "release"; true }
        session.nativeCallback { callbacks += "native-double-click"; session.submit("native-collect"); true }
        assertEquals(listOf("ready:true", "bank-press"), callbacks)
        assertEquals(listOf("bank-pickup"), sent.map { it.intent })
        nativeState = 2
        assertTrue(session.receive(CarriedInteractionSession.Receipt(42, 4, 1, 2, 0)) { callbacks += "pickup:$it" })
        assertEquals(listOf("ready:true", "bank-press", "pickup:true", "release", "native-double-click"), callbacks)
        assertEquals(CarriedInteractionSession.Command(42, 4, 2, 2, "native-collect"), sent.last())
        session.nativeCallback { callbacks += "drag-release"; listOf("start", "bank", "native", "end").forEach(session::submit); true }
        session.nativeCallback { callbacks += "later-press"; session.submit("later"); true }
        for (sequence in 2L..6L) {
            nativeState++
            assertTrue(session.receive(CarriedInteractionSession.Receipt(42, sequence + 3, sequence, nativeState, 0)) {})
        }
        assertEquals(listOf("bank-pickup", "native-collect", "start", "bank", "native", "end", "later"), sent.map { it.intent })
        assertEquals(7L, sent.last().sequence)
        assertEquals(9L, sent.last().revision)
    }

    @Test
    fun `late receipt cannot overwrite newer native cursor or new host and rejection cancels whole gesture`() {
        var nativeState = 5
        var cancels = 0
        val sent = mutableListOf<CarriedInteractionSession.Command<String>>()
        val applied = mutableListOf<Boolean>()
        val session = CarriedInteractionSession<String>({ nativeState }, { sent += it }, { cancels++ })
        session.bind(7)
        assertTrue(session.receive(CarriedInteractionSession.Receipt(7, 1, 0, 5, 0), applied::add))
        session.nativeCallback { session.submit("start"); session.submit("bank-enroll"); session.submit("end"); true }
        session.nativeCallback { error("rejected gesture must discard queued release, not run a partial native action") }
        assertFalse(session.receive(CarriedInteractionSession.Receipt(8, 2, 1, 5, 0), applied::add))
        assertFalse(session.receive(CarriedInteractionSession.Receipt(7, 1, 0, 5, 0), applied::add))
        nativeState = 6
        assertTrue(session.receive(CarriedInteractionSession.Receipt(7, 2, 1, 5, 8), applied::add))
        assertEquals(listOf(true, false), applied)
        assertEquals(1, cancels)
        assertEquals(1, sent.size)
        assertFalse(session.busy)
        assertFalse(session.receive(CarriedInteractionSession.Receipt(7, 1, 1, 5, 0), applied::add))
        session.close()
        assertTrue(session.nativeCallback { error("closed host cannot replay") })
        assertFalse(session.receive(CarriedInteractionSession.Receipt(7, 3, 1, 6, 0), applied::add))
    }
    @Test
    fun `carried release withdraws before native hit resolution so outside body foreign slot remains the placement target`() {
        // Three-row chest and furnace: a foreign slot is NOT an appended carried bank.
        for (foreignIndex in listOf(63, 39)) {
            var shapeValid = true
            var overlayPresent = true
            var releaseTarget: Int? = null
            val calls = mutableListOf<String>()
            val routing = SharedOverlayHostRouting(
                observe = { SharedOverlayHostRouting.Context(true, shapeValid, false, false) },
                relinquish = { overlayPresent = false; calls += "withdraw" },
            )
            assertTrue(routing.attachedFrame())
            assertTrue(routing.nativeCallback(
                native = {
                    calls += "native release"
                    shapeValid = false
                    calls += "foreign append $foreignIndex"
                    val slot = routing.resolveTarget {
                        calls += "native findSlot"
                        // The native hit callback knows this outside-body slot. Before withdrawal
                        // the old overlay's empty bank display wrongly suppresses that callback.
                        if (overlayPresent) null else foreignIndex.also { calls += "native hit $it" }
                    }
                    // Native release's existing contract: a non-null Slot overrides outside-drop.
                    // Record its carried-item intent, without predicting any inventory mutation.
                    val nativeReleaseId = slot ?: -999
                    if (!routing.preInput { calls += "overlay slotClicked"; true }) {
                        releaseTarget = nativeReleaseId
                        calls += "native slotClicked $nativeReleaseId"
                    }
                    true
                },
                scoped = { native -> try { native() } finally { calls += "native finally" } },
            ))
            assertEquals(foreignIndex, releaseTarget, "carried item must target the foreign Slot, not outside-drop (-999)")
            assertEquals(listOf("native release", "foreign append $foreignIndex", "withdraw", "native findSlot",
                "native hit $foreignIndex", "native slotClicked $foreignIndex", "native finally"), calls)
            assertFalse(routing.grant { calls += "stale append and Ready"; true })
            assertFalse(routing.attachedFrame())
        }
    }

    @Test
    fun `shape change inside native callback keeps current original slot and ends revoked overlay frame`() {
        var shapeValid = true
        var live = true
        val calls = mutableListOf<String>()
        val routing = SharedOverlayHostRouting(
            observe = { SharedOverlayHostRouting.Context(live, shapeValid, false, false) },
            relinquish = { calls += "cleanup and save" },
        )
        assertTrue(routing.attachedFrame())
        assertTrue(routing.nativeCallback(
            native = {
                calls += "native press"
                shapeValid = false
                if (!routing.preInput { calls += "overlay slot"; true }) calls += "native slot"
                true
            },
            scoped = { native ->
                try { native() } finally { calls += "native callback finally" }
            },
        ))
        assertFalse(routing.attachedFrame())
        assertFalse(routing.grant { calls += "stale Ready"; true })
        assertEquals(listOf("native press", "cleanup and save", "native slot", "native callback finally"), calls)
        live = false // The old reference cannot operate a different screen/menu after relinquishing.
        assertTrue(routing.nativeCallback({ calls += "other screen input"; false }, { it() }))
        assertEquals(4, calls.size)
    }

    @Test
    fun `confirmed inventory ownership never relinquishes malformed table even after the active mirror closes`() {
        var shapeValid = true
        var owned = true
        val calls = mutableListOf<String>()
        val routing = SharedOverlayHostRouting(
            observe = { SharedOverlayHostRouting.Context(true, shapeValid, owned, false) },
            relinquish = { calls += "relinquish" },
        )
        assertTrue(routing.attachedFrame()) // An actual accepted/attached inventory table, not Init.
        shapeValid = false
        for (input in listOf("press", "key", "slot", "drag", "scroll")) {
            assertNull(routing.resolveTarget { calls += "native owned target"; 63 })
            assertTrue(routing.preInput { calls += "overlay $input"; false })
            assertTrue(routing.nativeCallback({ calls += "native $input"; false }, { it() }))
        }
        assertFalse(routing.grant { calls += "append and Ready"; true })
        owned = false // Sticky confirmation remains for this same host, not a new capability guess.
        assertNull(routing.resolveTarget { calls += "native target after close"; 63 })
        assertTrue(routing.preInput { calls += "native after close"; false })
        assertTrue(routing.attachedFrame())
        assertTrue(calls.isEmpty())
        assertTrue(routing.preInput(allowBlocked = true) { calls += "cancel release capture"; true })
        assertTrue(routing.preInput(allowBlocked = true) { calls += "normal E close"; routing.close(); true })
        assertFalse(routing.attachedFrame())
        assertTrue(routing.nativeCallback({ calls += "stale native"; false }, { it() }))
        assertEquals(listOf("cancel release capture", "normal E close"), calls)
    }

    @Test
    fun `unowned pending shape change denies late grant and retains exact open close barriers before current native callback`() {
        CarriedContainerClientState.reset()
        try {
            var shapeValid = true
            val calls = mutableListOf<String>()
            val routing = SharedOverlayHostRouting(
                observe = { SharedOverlayHostRouting.Context(true, shapeValid, false,
                    CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose) },
                relinquish = { calls += "cleanup and save" },
            )
            assertTrue(routing.attachedFrame())
            assertTrue(CarriedContainerClientState.openRequested(2001))
            shapeValid = false
            assertNull(routing.resolveTarget { calls += "native pending target"; 63 })
            assertTrue(routing.preInput { calls += "overlay press"; false })
            assertTrue(routing.nativeCallback({ calls += "native press"; false }, { it() }))
            assertTrue(routing.attachedFrame())
            val late = CarriedContainerPackets.State(2001, 2002, 9, 0, bankId = 0, containerId = 7)
            val accepted = routing.grant {
                calls += "append bank"
                CarriedContainerClientState.opened(late)
                calls += "Ready"
                true
            }
            assertFalse(accepted)
            // Same public receipt/barrier operations as acceptShared's denied-success path.
            CarriedContainerClientState.openResolved(late.requestId)
            assertTrue(CarriedContainerClientState.beginClosing(late.token))
            calls += "Close ${late.token}"
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            assertNull(routing.resolveTarget { calls += "native closing target"; 63 })
            assertTrue(routing.preInput { calls += "native while closing"; false })
            CarriedContainerClientState.closed(late.token - 1)
            assertNull(routing.resolveTarget { calls += "native target wrong Closed"; 63 })
            assertTrue(routing.preInput { calls += "native wrong Closed"; false })
            assertEquals(listOf("Close 2002"), calls)
            CarriedContainerClientState.closed(late.token)
            assertFalse(routing.preInput { calls += "stale overlay key"; true })
            routing.nativeCallback({ calls += "native key"; true }, { calls += "overlay scope"; it() })
            assertEquals(listOf("Close 2002", "cleanup and save", "native key"), calls)
            assertFalse(routing.grant { calls += "duplicate Ready"; true })
            assertFalse(routing.attachedFrame())
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `unowned shape change retires layout capture once and current press key and nested slot callback stay native`() {
        for (input in listOf("press", "key", "slot", "release", "drag", "scroll", "key release", "character")) {
            val session = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
            val panel = ManagementPanel(session, {}, {})
            panel.toggleOpen()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it }
            session.setMode(LayoutMode.EDIT)
            val control = session.visibleModuleViews.single().displayBounds!!
            assertTrue(session.mouseClicked(control.left + 1, control.top + 1, 0))
            assertTrue(panel.capturePointerIfInside(100.0, 20.0, 0))
            var shapeValid = true
            val calls = mutableListOf<String>()
            lateinit var routing: SharedOverlayHostRouting
            routing = SharedOverlayHostRouting(
                observe = { SharedOverlayHostRouting.Context(true, shapeValid, false, false) },
                relinquish = {
                    panel.cancelInput()
                    session.close()
                    routing.close()
                    calls += "clear overlay widgets and own focus"
                    calls += "save layout"
                },
            )
            assertTrue(routing.attachedFrame()) // Init alone did not acquire inventory ownership.
            shapeValid = false // Another integration appends a real native-owned Slot.
            val consumed = routing.preInput { calls += "overlay $input"; true }
            if (!consumed) routing.nativeCallback(
                native = {
                    calls += "native $input"
                    // The original callback's private slotClicked adapter may still hold the old host.
                    if (!routing.preInput { calls += "overlay nested slot"; true }) calls += "native nested slot"
                    true
                },
                scoped = { calls += "overlay scope"; it() },
            )
            assertEquals(listOf("clear overlay widgets and own focus", "save layout", "native $input", "native nested slot"), calls)
            assertFalse(session.hasInputConsumption)
            assertFalse(panel.hasPointerCapture)
            assertFalse(session.hasInputCapture)
            assertFalse(routing.attachedFrame())
            assertFalse(routing.grant { calls += "append and Ready"; true })
            assertFalse(routing.preInput { calls += "stale overlay release"; true })
            assertEquals(4, calls.size)
        }
    }
}

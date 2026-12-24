package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.catalog.ModuleType
import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import com.nullsora.latticeui.client.host.HostAreaPublication
import com.nullsora.latticeui.api.client.HostGeometryPublisher
import com.nullsora.latticeui.api.client.HostGuiRect
import com.nullsora.latticeui.client.diagnostics.UiPerformanceMeasurement
import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.api.client.ClientModuleRegistry
import com.nullsora.latticeui.api.client.ClientModuleRegistrationResult
import com.nullsora.latticeui.api.client.ClientModuleRegistrationFailure
import com.nullsora.latticeui.api.client.ClientModuleFactory
import com.nullsora.latticeui.api.client.ModuleFrameTint
import com.nullsora.latticeui.client.rendering.extensions.moduleContentClip
import com.nullsora.latticeui.client.support.readCompiledClass
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.file.Files
import java.nio.file.Path
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.function.Predicate
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.resources.Resource
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.PreparableReloadListener
import net.minecraft.util.profiling.InactiveProfiler

class ModuleAppearanceTest {
    @Test fun `a translucent image overlapping a tiled window retains both full paintings including decoration`() {
        val tiled = module().copy(instanceId = "a", displayBounds = UiRect(20.5, 20.5, 18.0, 18.0))
        val image = tiled.copy(instanceId = "b", displayBounds = UiRect(29.5, 29.5, 18.0, 18.0))
        val translucent = skin(4.0, 4.0, 4.0).copy(logicalWidth = 26.0, logicalHeight = 26.0, tint = 0x70FFFFFF)
        val appearance = ModuleAppearanceSnapshot(1, mapOf(id to translucent), { if (it.instanceId == "b") id else null })
        val plan = ModuleDrawingPlan.create(listOf(tiled, image), appearance)
        for (view in listOf(tiled, image)) {
            val single = ModuleDrawingPlan.create(listOf(view), appearance)
            assertEquals(single.committedQuads, plan.forWindow(view.instanceId).committedQuads)
            assertEquals(single.edges, plan.forWindow(view.instanceId).edges)
        }
        assertEquals(0x70FFFFFF, plan.forWindow("b").background.single().tint)
        assertTrue(plan.without("b").forWindow("b").committedQuads.isEmpty())
    }

    @Test fun `backpack outside click uses the same reload aware painted plan without widening provider input`() {
        val host = readCompiledClass("com/nullsora/latticeui/client/host/LatticeInventoryScreen")
        val calls = host.methods.single { it.name == "hasClickedOutside" }.instructions.filterIsInstance<MethodInsnNode>()
        assertTrue(calls.any { it.owner.endsWith("ModuleDrawingPlanCache") && it.name.startsWith("forLayout") })
        assertTrue(calls.any { it.owner.endsWith("ModuleDrawingPlan") && it.name == "containsSurface" })
        assertFalse(calls.any { it.name == "hasVisibleModuleAt" }, "footprints alone omit painted image decoration")
    }

    @Test fun `declared directional decoration preserves the approved eight eighteen origin and complete native frame`() {
        val json = """{"mode":"image","texture":"example:textures/gui/panel.png","textureSize":[256,256],"source":[0,0,176,166],"logicalSize":[176,166],"origin":[8,18],"decoration":[8,18,6,4]}"""
        val decoded = ModuleSkinResources.decode(id, json, { true }) { _, _ -> }
        assertTrue(decoded is ModuleSkin.Image, "18px title decoration is legal, not tied to tiled's 9px edge")
        val module = module().copy(displayBounds = UiRect(30.5, 40.5, 162.0, 144.0))
        val plan = ModuleDrawingPlan.create(listOf(module), snapshot(decoded))
        assertEquals(UiRect(22.5, 22.5, 176.0, 166.0), plan.background.single().rect)
        assertEquals(UiRect(0.0, 0.0, 176.0, 166.0), plan.background.single().source)
        assertTrue(plan.containsSurface(30.5, 24.5))
        assertFalse(plan.containsSurface(30.5, 24.5, includeDecoration = false))
    }

    @Test fun `clipping a down arrow transforms source axes rather than treating it as an unrotated image`() {
        val layout = LayoutSession().also { it.resize(801, 601) }
        val variant = ModuleType.INVENTORY_CRAFTING.variants.first { InventorySlotGeometry.craftingArrow(it.stableId).pointsDown }
        val module = layout.visibleModuleViews.first { it.type == ModuleType.INVENTORY_CRAFTING }.copy(
            variantId = variant.stableId, displayBounds = UiRect(20.0, 20.0, 90.0, 90.0))
        val arrow = InventorySlotGeometry.craftingArrow(variant.stableId).bounds.translated(20.0, 20.0)
        val blocker = UiRect(arrow.left, arrow.top, arrow.width / 2, arrow.height)
        val plan = ModuleDrawingPlan.create(listOf(module), protectedRegions = listOf(blocker))
        val quad = plan.arrows.single()
        assertTrue(quad.rotated)
        assertEquals(UiRect(45.0, 0.0, 18.0, 9.0), quad.source)
        assertEquals(UiRect(arrow.left + 9, arrow.top, 9.0, 18.0), quad.rect)
        layout.close()
    }

    @Test fun `mixed touching image and tiled modules retain the image border but suppress only the tiled shared edge`() {
        val tiled = module().copy(instanceId = "a", displayBounds = UiRect(20.0, 20.0, 18.0, 18.0))
        val image = tiled.copy(instanceId = "b", displayBounds = UiRect(38.0, 20.0, 18.0, 18.0))
        val appearance = ModuleAppearanceSnapshot(1, mapOf(id to skin().copy(logicalWidth = 18.0, logicalHeight = 18.0)), { if (it.instanceId == "b") id else null })
        val plan = ModuleDrawingPlan.create(listOf(tiled, image), appearance)
        assertTrue(plan.edges.none { it.moduleId == "a" && it.side == EdgeSide.RIGHT })
        assertTrue(plan.edges.none { it.moduleId == "b" })
        assertEquals(image.displayBounds, plan.background.single { it.texture == texture }.rect)
        assertEquals(plan.committedQuads, ModuleDrawingPlan.create(listOf(image, tiled), appearance).committedQuads)
    }

    @Test fun `interrupted and cross tier contacts preserve translucent image overhang and tiled corners`() {
        val tiled = module().copy(instanceId = "tiled", displayBounds = UiRect(20.5, 20.5, 18.0, 18.0))
        val image = tiled.copy(instanceId = "image", displayBounds = UiRect(38.5, 20.5, 18.0, 18.0))
        val bridge = tiled.copy(instanceId = "bridge", displayBounds = UiRect(29.5, 29.5, 18.0, 18.0))
        val translucent = skin(4.0, 4.0, 4.0).copy(logicalWidth = 26.0, logicalHeight = 26.0, tint = 0x70FFFFFF)
        val appearance = ModuleAppearanceSnapshot(1, mapOf(id to translucent), { if (it.instanceId == "image") id else null })
        val ordinary = ModuleDrawingPlan.create(listOf(tiled, image, bridge), appearance)
        assertTrue(ordinary.forWindow("image").background.none { it.rect.intersects(tiled.displayBounds!!) })
        assertFalse(ordinary.forWindow("tiled").edges.any { it.side == EdgeSide.RIGHT })
        for (windows in listOf(listOf(tiled, bridge, image), listOf(tiled, image.copy(alwaysOnTop = true)))) {
            val split = ModuleDrawingPlan.create(windows, appearance)
            for (view in windows) {
                val single = ModuleDrawingPlan.create(listOf(view), appearance)
                assertEquals(single.committedQuads, split.forWindow(view.instanceId).committedQuads)
            }
            val quad = split.forWindow("image").background.single()
            assertEquals(UiRect(34.5, 16.5, 26.0, 26.0), quad.rect)
            assertEquals(translucent.source, quad.source)
            assertEquals(translucent.tint, quad.tint)
        }
    }

    @Test fun `missing skin warns once per resource generation and a later valid override replaces fallback`() {
        val warnings = mutableListOf<ResourceLocation>()
        val missing = ModuleAppearanceSnapshot(1, emptyMap(), { id }) { at, _ -> warnings += at }
        repeat(20) { assertEquals(ModuleSkin.Tiled(), missing.resolve(module())) }
        assertEquals(listOf(id), warnings)
        val replacement = ModuleAppearanceSnapshot(2, mapOf(id to skin()), { id }) { _, _ -> fail("valid override") }
        assertEquals(skin(), replacement.resolve(module()))
        for (bad in listOf(json.dropLast(1) + ",\"origin\":[0,0]}", json.replace("[16,8]", "[\"16\",8]"),
            json.replace("\"decoration\":9", "\"decoration\":[0,65,0,0]"))) {
            var notices = 0
            assertEquals(ModuleSkin.Tiled(), ModuleSkinResources.decode(id, bad, { true }) { _, _ -> notices++ })
            assertEquals(1, notices)
        }
    }

    private val id = ResourceLocation.parse("example:panel")
    private val texture = ResourceLocation.parse("example:textures/gui/panel.png")
    private fun module() = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews.first { it.type == ModuleType.INVENTORY_OFFHAND }
    private fun skin(originX: Double = 0.0, originY: Double = 0.0, decoration: Double = 0.0,
        fit: ModuleSkin.Fit = ModuleSkin.Fit.NATIVE) = ModuleSkin.Image(texture, 256, 128,
        UiRect(32.0, 16.0, 64.0, 32.0), 16.0, 8.0, originX, originY, fit, SkinDecoration.uniform(decoration))
    private fun snapshot(skin: ModuleSkin) = ModuleAppearanceSnapshot(1, mapOf(id to skin), { id })
    private val json = """{"mode":"image","texture":"example:textures/gui/panel.png","textureSize":[256,128],"source":[32,16,64,32],"logicalSize":[16,8],"origin":[4,3],"decoration":9}"""

    @Test fun `real client reload listener registration and built in tiled descriptor are present`() {
        val path = Path.of("src/main/resources/assets/latticeui/latticeui/module_skins/tiled.json")
        assertTrue(Files.isRegularFile(path), "built-in fallback appearance is an actual resource, not just a fake resolver")
        assertEquals(ModuleSkin.Tiled(), ModuleSkinResources.decode(ResourceLocation.parse("latticeui:tiled"), Files.readString(path), { true }) { _, _ -> fail("valid built-in resource") })
        val node = readCompiledClass("com/nullsora/latticeui/client/rendering/ModuleSkinReload")
        val registration = node.methods.single { it.name == "register" }
        assertEquals("(Lnet/neoforged/neoforge/client/event/RegisterClientReloadListenersEvent;)V", registration.desc)
        assertTrue(registration.instructions.filterIsInstance<MethodInsnNode>().any { it.name == "registerReloadListener" })
        val listener = readCompiledClass(node.name + "\$Listener")
        assertTrue(listener.methods.any { it.instructions.filterIsInstance<MethodInsnNode>().any { call -> call.owner.endsWith("ModuleSkinResources") && call.name == "load" } })
        assertTrue(listener.methods.any { it.instructions.filterIsInstance<MethodInsnNode>().any { call -> call.owner.endsWith("ModuleAppearances") && call.name == "replace" } })
        val renderer = readCompiledClass("com/nullsora/latticeui/client/rendering/LatticeModuleRenderer")
        val calls = renderer.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>() }
        assertTrue(calls.any { it.owner.endsWith("ModuleDrawingPlan") && it.name == "getCommittedRuns" })
        assertTrue(calls.any { it.owner.endsWith("TextureQuad") && it.name == "getNormalizedUv" })
        assertTrue(calls.any { it.name == "endBatch" }, "real renderer ends each adjacent material run")
    }

    @Test fun `actual preparable resource reload publishes a new immutable appearance used without a layout edit`() {
        // Real listener.prepare/apply and resource descriptor lookup, with an in-memory resource adapter.
        // No Minecraft window, GL, native resource-pack reload scheduling or pixel claim.
        val direct = Executor { it.run() }
        val barrier = object : PreparableReloadListener.PreparationBarrier {
            override fun <T : Any?> wait(prepared: T): CompletableFuture<T> = CompletableFuture.completedFuture(prepared)
        }
        val path = ResourceLocation.parse("latticeui:latticeui/module_skins/tiled.json")
        val listener = ModuleSkinReload.Listener()
        fun reload(text: String) {
            val manager = resources(mapOf(path to text, texture to "texture supplied by the resource system"))
            listener.reload(barrier, manager, InactiveProfiler.INSTANCE, InactiveProfiler.INSTANCE, direct, direct).join()
        }
        try {
            val revision = ModuleAppearances.snapshot.revision
            reload(json.replace("[4,3]", "[0,0]"))
            assertTrue(ModuleAppearances.snapshot.revision > revision)
            val module = module()
            val cache = ModuleDrawingPlanCache()
            val first = cache.forLayout(5, listOf(module))
            assertEquals(texture, first.background.single().texture)
            reload(json)
            val next = cache.forLayout(5, listOf(module))
            assertNotSame(first, next)
            assertEquals(first.background.single().rect.left - 4, next.background.single().rect.left)
            assertEquals(first.background.single().source, next.background.single().source)
        } finally { ModuleAppearances.replace(emptyMap()) { _, _ -> } }
    }

    private fun resources(text: Map<ResourceLocation, String>): ResourceManager {
        val pack = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PackResources::class.java)) { _, method, _ ->
            when (method.name) { "packId", "toString" -> "appearance-fixture"; else -> error("unexpected pack call ${method.name}") }
        } as PackResources
        val files = text.mapValues { (_, value) -> Resource(pack) { ByteArrayInputStream(value.toByteArray(Charsets.UTF_8)) } }
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ResourceManager::class.java)) { _, method, args ->
            when (method.name) {
                "getResource" -> Optional.ofNullable(files[args[0]])
                "listResources" -> {
                    @Suppress("UNCHECKED_CAST") val filter = args[1] as Predicate<ResourceLocation>
                    files.filterKeys { it.path.startsWith(args[0] as String) && filter.test(it) }
                }
                else -> error("unexpected resource call ${method.name}")
            }
        } as ResourceManager
    }

    @Test fun `client registration owns immutable per variant selections and rejects undeclared variants`() {
        val common = ModuleRegistry.Builder().freeze()
        val clients = ClientModuleRegistry.Builder(common)
        val type = ModuleType.INVENTORY_OFFHAND
        val factory = ClientModuleFactory { error("skin selection must not construct provider content") }
        val overrides = mutableMapOf(type.variants.first().stableId to id)
        val registered = clients.register(type.definition.id, factory, skin = ResourceLocation.parse("example:fallback"), variantSkins = overrides) as ClientModuleRegistrationResult.Registered
        overrides.clear()
        assertEquals(id, registered.registration.skinFor(type.variants.first().stableId))
        val other = ClientModuleRegistry.Builder(common).register(type.definition.id, factory, variantSkins = mapOf("not_a_variant" to id))
        assertEquals(ClientModuleRegistrationResult.Rejected(ClientModuleRegistrationFailure.INVALID_VARIANT), other)
        assertTrue(common.types.none { it.definition.javaClass.declaredFields.any { f -> f.name.contains("skin", ignoreCase = true) } })
    }

    @Test fun `explicit image overlays preserve real slot frames arrow rotation tint and dragged preview band`() {
        val layout = LayoutSession().also { it.resize(801, 601) }
        val module = layout.visibleModuleViews.first { it.type == ModuleType.INVENTORY_CRAFTING }
        val skin = skin().copy(slots = true, arrows = true, tint = 0x80AABBCC.toInt())
        val committed = ModuleDrawingPlan.create(listOf(module), snapshot(skin))
        assertTrue(committed.slots.isNotEmpty())
        assertEquals(1, committed.arrows.size)
        assertTrue(committed.committedQuads.all { it.tint == skin.tint })
        val dragging = ModuleDrawingPlan.create(listOf(module.copy(isDragging = true)), snapshot(skin))
        assertTrue(dragging.background.isEmpty() && dragging.slots.isEmpty() && dragging.arrows.isEmpty())
        assertEquals(committed.committedQuads.size, dragging.preview.size)
        assertTrue(dragging.preview.all { it.tint == skin.tint })
        val bounds = module.displayBounds!!
        val clip = moduleContentClip(bounds, 801, 601)
        assertTrue(clip.left() >= bounds.left && clip.top() >= bounds.top, "provider content remains strictly inside occupancy despite decorative skin")
        layout.close()
    }

    @Test fun `resource descriptor preserves declared size UV native default and explicit overlays`() {
        val warnings = mutableListOf<String>()
        val decoded = ModuleSkinResources.decode(id, json, { true }) { _, reason -> warnings += reason }
        assertEquals(skin(4.0, 3.0, 9.0), decoded)
        assertTrue(warnings.isEmpty())
        val overlays = ModuleSkinResources.decode(id, json.dropLast(1) + ",\"slots\":true,\"arrows\":true,\"fit\":\"stretch\"}", { true }) { _, _ -> fail("valid descriptor") }
        assertEquals(skin(4.0, 3.0, 9.0, ModuleSkin.Fit.STRETCH).copy(slots = true, arrows = true), overlays)
    }

    @Test fun `missing texture invalid source size bounds path and malformed descriptors use locatable fallback`() {
        for (bad in listOf(json, "{}", json.replace("[256,128]", "[0,128]"), json.replace("[32,16,64,32]", "[250,16,64,32]"),
            json.replace("[16,8]", "[-16,8]"), json.replace("\"decoration\":9", "\"decoration\":99"),
            json.replace("example:textures/gui/panel.png", "example:../panel.png"), json.replace("\"image\"", "\"script\""), "{")) {
            val warnings = mutableListOf<Pair<ResourceLocation, String>>()
            val decoded = ModuleSkinResources.decode(id, bad, { bad != json }) { at, reason -> warnings += at to reason }
            assertEquals(ModuleSkin.Tiled(), decoded)
            assertEquals(1, warnings.size, "one locatable fallback warning, not a silent repair: $bad")
            assertEquals(id, warnings.single().first)
        }
    }

    @Test fun `material submission keeps adjacent runs and never globally sorts an A B A sequence`() {
        val a = TextureQuad(UiRect(0.0, 0.0, 9.0, 9.0), 0, 0)
        val b = a.copy(texture = texture)
        val runs = textureRuns(listOf(a, a, b, a))
        assertEquals(listOf(listOf(a, a), listOf(b), listOf(a)), runs)
        assertEquals(listOf(a, a, b, a), runs.flatten())
    }

    @Test fun `live frame color follows cached bases clipped rims and drag previews without dyeing stock`() {
        val view = module().copy(displayBounds = UiRect(30.5, 40.5, 36.0, 36.0))
        val tint = ModuleFrameTint()
        val appearance = ModuleAppearanceSnapshot(1, emptyMap(), { null }, frameTint = { tint })
        val cache = ModuleDrawingPlanCache(appearances = { appearance })
        val views = listOf(view)
        val base = cache.forLayout(1, views)
        val trimmed = cache.forLayout(1, views, titleInstance = view.instanceId)
        val rim = ModuleDrawingPlan.floatingTrim(view, null, null, UiRect(0.0, 0.0, 801.0, 601.0),
            listOf(UiRect(20.0, 29.0, 18.0, 6.0)), appearance)
        val drag = ModuleDrawingPlan.create(listOf(view.copy(isDragging = true)), appearance)
        val glass = 0xA30C1018.toInt()
        tint.argb = glass
        assertSame(base, cache.forLayout(1, views))
        assertTrue(base.slots.isNotEmpty() && base.slots.all { it.frameTint == null })
        assertTrue(trimmed.background.isNotEmpty() && rim.isNotEmpty())
        assertTrue((base.background + trimmed.background + rim).all { it.frameTint?.argb == glass })
        assertEquals(base.background.size, drag.preview.count { it.frameTint?.argb == glass })
        assertEquals(base.slots.size, drag.preview.count { it.frameTint == null })
    }

    @Test fun `appearance revision updates painted decoration but not committed window exclusions`() {
        val bounds = UiRect(30.5, 40.5, 18.0, 18.0)
        val module = module().copy(displayBounds = bounds, committedBounds = bounds)
        var current = ModuleAppearanceSnapshot(1, mapOf(id to skin()), { id })
        val cache = ModuleDrawingPlanCache(appearances = { current })
        val publications = mutableListOf<List<HostGuiRect>>()
        val publisher = object : HostGeometryPublisher {
            override fun publish(areas: List<HostGuiRect>) { publications += areas }
            override fun close() {}
        }
        val geometry = HostAreaPublication(publisher, UiPerformanceMeasurement(), { current })
        val first = cache.forLayout(42, listOf(module))
        assertSame(first, cache.forLayout(42, listOf(module)))
        geometry.publish(801, 601, listOf(module), emptyList(), null)
        current = ModuleAppearanceSnapshot(2, mapOf(id to skin(4.0, 3.0, 9.0)), { id })
        val next = cache.forLayout(42, listOf(module))
        assertNotSame(first, next)
        assertTrue(next.containsSurface(28.5, 41.5))
        assertFalse(first.containsSurface(28.5, 41.5))
        geometry.publish(801, 601, listOf(module), emptyList(), null)
        assertEquals(listOf(HostGuiRect(bounds.left, bounds.top, bounds.width, bounds.height)), publications.single())
        geometry.close()
    }

    @Test fun `native image replaces tiles and duplicate slot frames without changing layout or Slot geometry`() {
        val module = module()
        val before = InventorySlotDisplay(listOf(module))
        val plan = ModuleDrawingPlan.create(listOf(module), snapshot(skin()))
        assertEquals(1, plan.background.size, "one native-sized image, not the automatic nine-slice")
        assertTrue(plan.slots.isEmpty(), "image defaults to no duplicate automatic slot frame")
        assertTrue(plan.arrows.isEmpty())
        assertEquals(texture, plan.background.single().texture)
        assertEquals(UiRect(32.0, 16.0, 64.0, 32.0), plan.background.single().source)
        assertEquals(listOf(0.125f, 0.125f, 0.375f, 0.375f), plan.background.single().normalizedUv)
        assertEquals(UiRect(module.displayBounds!!.left, module.displayBounds!!.top, 16.0, 8.0), plan.background.single().rect)
        assertEquals(before.visibleSlotIndices, InventorySlotDisplay(listOf(module)).visibleSlotIndices)
    }

    @Test fun `origin is logical not source UV and bounded decoration changes surface but not footprint ownership`() {
        val module = module()
        val bounds = module.displayBounds!!
        val plan = ModuleDrawingPlan.create(listOf(module), snapshot(skin(4.0, 3.0, 9.0)))
        assertEquals(1, plan.background.size, "one image, not generated border tiles")
        assertEquals(UiRect(bounds.left - 4, bounds.top - 3, 16.0, 8.0), plan.background.single().rect)
        assertTrue(plan.containsSurface(bounds.left - 2, bounds.top + 1))
        assertFalse(plan.containsSurface(bounds.left - 2, bounds.top + 1, includeDecoration = false))
        val shifted = ModuleDrawingPlan.create(listOf(module), snapshot(skin(-2.0, -1.0)))
        assertEquals(bounds.left + 2, shifted.background.single().rect.left)
    }

    @Test fun `native resizable image clips instead of stretching and explicit stretch scales the origin`() {
        val module = module().let { it.copy(displayBounds = UiRect(20.5, 30.5, 9.0, 9.0)) }
        val nativePlan = ModuleDrawingPlan.create(listOf(module), snapshot(skin()))
        assertEquals(1, nativePlan.background.size, "native size is cropped, not generated tiled geometry")
        val native = nativePlan.background.single()
        assertEquals(UiRect(20.5, 30.5, 9.0, 8.0), native.rect)
        assertEquals(UiRect(32.0, 16.0, 36.0, 32.0), native.source)
        val stretched = ModuleDrawingPlan.create(listOf(module), snapshot(skin(4.0, 0.0, 9.0, ModuleSkin.Fit.STRETCH))).background.single()
        assertEquals(UiRect(18.25, 30.5, 9.0, 9.0), stretched.rect)
    }

    @Test fun `a stretched image uses the content rect and leaves the committed title as a separate footprint`() {
        val content = UiRect(20.5, 30.5, 18.0, 18.0)
        val footprint = content.copy(top = content.top - 9, height = content.height + 9)
        val module = module().copy(titleDisplay = ModuleTitleDisplay.ALWAYS, displayBounds = footprint, committedBounds = footprint)
        val appearance = snapshot(skin(fit = ModuleSkin.Fit.STRETCH))
        val plan = ModuleDrawingPlan.create(listOf(module), appearance)
        assertEquals(content, plan.background.single().rect)
        assertTrue(plan.containsSurface(21.0, 22.0, includeDecoration = false))

        val preview = module.copy(isDragging = true, displayBounds = footprint.translated(100.0, 100.0))
        val livePlan = ModuleDrawingPlan.create(listOf(preview), appearance)
        val published = HostAreaProjection.project(200, 200, listOf(preview), livePlan, emptyList(), null)
        assertEquals(listOf(HostGuiRect(footprint.left, footprint.top, footprint.width, footprint.height)), published)
    }

    @Test fun `image decoration clips neighbour occupancy and protection without splitting its internal border`() {
        val module = module().copy(displayBounds = UiRect(20.0, 20.0, 18.0, 18.0))
        val neighbour = module.copy(instanceId = "neighbour", displayBounds = UiRect(16.0, 20.0, 4.0, 18.0))
        val protected = UiRect(20.0, 17.0, 4.0, 3.0)
        val plan = ModuleDrawingPlan.create(listOf(module, neighbour), ModuleAppearanceSnapshot(1, mapOf(id to skin(4.0, 3.0, 9.0)),
            { if (it.instanceId == module.instanceId) id else null }), listOf(protected))
        // Images must never acquire generated tiled edge slices; their surviving pixels keep the image UV.
        val own = plan.background.filter { it.texture == texture }
        assertTrue(own.isNotEmpty())
        assertTrue(own.none { it.rect.intersects(protected) })
        assertTrue(own.none { it.rect.intersects(neighbour.displayBounds!!) })
        own.forEach { quad -> assertEquals(UiRect(32 + (quad.rect.left - 16) * 4, 16 + (quad.rect.top - 17) * 4,
            quad.rect.width * 4, quad.rect.height * 4), quad.source) }
        assertTrue(plan.edges.none { it.moduleId == module.instanceId })
        assertTrue(plan.background.any { it.rect.contains(21.0, 21.0) })
    }
}

package com.nullsora.latticeui.client.rendering
import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.mojang.blaze3d.vertex.VertexConsumer
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.ControlModuleLayout
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.network.chat.FormattedText
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.floor

/** Records the real renderer and native GuiGraphics vertex output at the GPU upload boundary.
 * No Screen, GL context, shader/depth execution, native button rendering or screenshot is claimed. */
class ControlModuleRenderingTest {
    @TempDir lateinit var root: Path

    @Test
    fun `fallback control gap visibly covers an overlapping active bank without moving or saving either module`() = withNativeWidgetAudio {
        val store = LayoutStore(root.resolve("overlap-layouts"))
        val scope = LayoutEnvironment.singleplayer(root.resolve("world"))
        val session = store.open(scope, LayoutKind.SHARED_OVERLAY, listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER))
            .also { it.resize(360, 240); it.setMode(LayoutMode.EDIT) }
        val controlId = session.moduleViews.single().instanceId
        fun move(id: String, left: Double, top: Double) {
            val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == id }.displayBounds)
            assertTrue(session.mouseClicked(bounds.left + 1.5, bounds.top + 1.5, 0))
            assertTrue(session.mouseDragged(left + 1.5, top + 1.5, 0))
            assertTrue(session.mouseReleased(left + 1.5, top + 1.5, 0))
            assertEquals(left, session.visibleModuleViews.single { it.instanceId == id }.displayBounds!!.left)
            assertEquals(top, session.visibleModuleViews.single { it.instanceId == id }.displayBounds!!.top)
        }
        move(controlId, 270.0, 9.0)
        session.setMode(LayoutMode.USE)
        val bankId = requireNotNull(session.activateCarriedContainer(requireNotNull(session.planCarriedContainerOpen(false)))).instanceId
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.setAnchor(bankId, LayoutAnchor.TOP_LEFT))
        move(bankId, 0.0, 0.0)
        session.setMode(LayoutMode.USE)
        session.setProtectedRegions(listOf(UiRect(270.0, 9.0, 36.0, 36.0)))
        assertTrue(session.moduleViews.single { it.instanceId == controlId }.isTemporarilyCollapsed)
        assertFalse(session.moduleViews.single { it.instanceId == bankId }.isTemporarilyCollapsed)
        assertTrue(store.saveIfChanged(session))
        val savedFile = store.path(scope, LayoutKind.SHARED_OVERLAY)
        val savedBytes = Files.readAllBytes(savedFile)
        val before = session.moduleViews
        val panel = ManagementPanel(session, {}, {})
        val fallback = panel.sharedControlsBounds()
        val modules = panel.sharedDisplayModules()
        val plan = ModuleDrawingPlan.create(modules)
        val x = 2.5; val y = 31.5
        val fallbackGeometry = ControlModuleGeometry(fallback, ControlModuleLayout.ROOMY)
        assertFalse(fallbackGeometry.visibleButton.contains(x, y), "sample the roomy control's margin, not the native button")
        val display = InventorySlotDisplay(session.visibleModuleViews, mapOf(bankId to 46))
        val slotIndex = display.visibleSlotIndices.single { display.hits(it, x, y) }
        val item = requireNotNull(display.rect(slotIndex))
        assertTrue(plan.slots.any { it.rect.contains(x, y) }, "the real overlapping bank has ordinary slot geometry")
        assertEquals(UiSurface.CONTROLS, UiSurfaceOrder.pointerOwner(x, y, listOf(
            UiSurfaceHit(UiSurface.CONTROLS, fallback),
            UiSurfaceHit(UiSurface.MODULE, requireNotNull(session.visibleModuleViews.single { it.instanceId == bankId }.displayBounds)),
        )))
        val output = RecordedOutput()
        val gui = UploadRecordingGui(output)
        LatticeModuleRenderer.renderContent(gui, 360, 240, plan)
        // Fixed native slot/item/count origins, using real GuiGraphics output markers.
        // These markers are not GPU ItemStack/font rendering or stock/authority algorithms.
        UiLayers.render(gui, UiSurface.SLOT, NativeUiPath.SLOT) {
            gui.pose().translate(0f, 0f, 100f)
            for (offset in listOf(0f, 150f, 200f)) {
                gui.pose().pushPose()
                gui.pose().translate(0f, 0f, offset)
                gui.fill(item.left.toInt(), item.top.toInt(), item.right.toInt(), item.bottom.toInt(), 0xFF527184.toInt())
                gui.pose().popPose()
            }
        }
        LatticeModuleRenderer.renderControls(gui, 360, 240, plan)
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        val front = output.frontAt(x, y)
        assertEquals(atlas.getRGB(11, 13), front.sample(atlas, x, y),
            "the 2600 control pointer owner must be the visible foreground over the active bank: z=${front.vertices.first().z}")
        assertEquals(before, session.moduleViews)
        assertArrayEquals(savedBytes, Files.readAllBytes(savedFile))
    }

    @Test
    fun `ordinary control atlas remains in L10 without a high layer repaint or solid edit overlay`() = withNativeWidgetAudio {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS))
        session.resize(200, 150)
        session.setMode(LayoutMode.EDIT)
        val control = session.visibleModuleViews.single()
        val bounds = requireNotNull(control.displayBounds)
        val geometry = ControlModuleGeometry(bounds, ControlModuleLayout.forVariant(control.variantId))
        // In the margin: local (2.5,31.5), in a center tile at UV (11.5,13.5).
        val x = bounds.left + 2.5
        val y = bounds.top + 31.5
        assertFalse(geometry.visibleButton.contains(x, y))
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        val expected = atlas.getRGB(11, 13)
        assertEquals(255, expected ushr 24, "the reference is an actual opaque center texel")
        val output = RecordedOutput()
        val gui = UploadRecordingGui(output)
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)

        LatticeModuleRenderer.renderContent(gui, 200, 150, plan)
        assertTrue(output.quads.none { it.contains(x, y) && it.vertices.first().u != null }, "controls are not also submitted at 2000")
        LatticeModuleRenderer.renderControls(gui, 200, 150, plan)
        assertEquals(expected, output.frontAt(x, y).sample(atlas, x, y), "ordinary generator's control atlas submission")
        LatticeModuleRenderer.renderEditing(gui, 200, 150, control)

        val front = output.frontAt(x, y)
        val actual = front.sample(atlas, x, y)
        assertEquals(expected, actual,
            "Controls center texel lost after real submissions: expected=#${expected.toUInt().toString(16)}, " +
                "actual=#${actual.toUInt().toString(16)}, frontZ=${front.vertices.first().z}, " +
                "textured=${front.vertices.first().u != null}, material=${front.material}")
        assertTrue(front.vertices.all { it.z == 2600f }, "the ordinary module plan supplies the full control once at its native button depth")
        assertEquals(1, output.quads.count { it.contains(x, y) && it.vertices.first().u != null })
        val insideControlX = bounds.left + 10.5
        val insideControlY = bounds.top + 12.5
        assertEquals(atlas.getRGB(10, 12), output.frontAt(insideControlX, insideControlY).sample(atlas, insideControlX, insideControlY),
            "the target outline must not obscure content inside the control module")
    }

    @Test
    fun `grid output is below both backpack control sizes without repaint`() = withNativeWidgetAudio {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(201, 151); it.setMode(LayoutMode.EDIT) }
        val id = session.visibleModuleViews.single().instanceId
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        for (variant in ModuleType.INVENTORY_CONTROLS.variantsFor(session.kind).map { it.stableId }) {
            if (session.visibleModuleViews.single().variantId != variant) assertTrue(session.setVariant(id, variant))
            val bounds = requireNotNull(session.visibleModuleViews.single().displayBounds)
            val output = RecordedOutput()
            val gui = UploadRecordingGui(output)
            val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
            LatticeModuleRenderer.renderGridGuide(gui, 201, 151, session.editGridGuide())
            val grid = output.quads.toList()
            assertTrue(grid.isNotEmpty(), "the test must observe real grid vertices")
            assertTrue(grid.all { quad -> quad.vertices.all { it.z == 1000f } }, "grid output belongs to the L05 underlay, not L20")
            LatticeModuleRenderer.renderContent(gui, 201, 151, plan)
            LatticeModuleRenderer.renderControls(gui, 201, 151, plan)
            LatticeModuleRenderer.renderEditing(gui, 201, 151, session.visibleModuleViews.single())
            assertTrue(output.quads.take(grid.size).all { quad -> quad.vertices.all { it.z == 1000f } }, "grid is submitted before module contents")
            // A grid crossing inside each control footprint; inspect before native button sprites.
            val x = bounds.left + 9.5
            val y = bounds.top + 9.5
            val front = output.frontAt(x, y)
            assertEquals(atlas.getRGB(9, 9), front.sample(atlas, x, y), variant)
            assertTrue(front.vertices.all { it.z == 2600f }, variant)
            assertEquals(1, output.quads.count { it.contains(x, y) && it.vertices.first().u != null }, variant)
        }
    }

    @Test
    fun `collapsed shared entry renders selected variant through the ordinary plan without changing saved placement`() = withNativeWidgetAudio {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY, listOf(ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(201, 151); it.setMode(LayoutMode.EDIT) }
        val panel = ManagementPanel(session, {}, {})
        val id = session.moduleViews.single().instanceId
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        for (variant in ModuleType.INVENTORY_CONTROLS.variantsFor(session.kind)) {
            session.setProtectedRegions(emptyList())
            if (session.moduleViews.single().variantId != variant.stableId) assertTrue(session.setVariant(id, variant.stableId))
            session.setProtectedRegions(listOf(UiRect(0.0, 0.0, 201.0, 151.0)))
            assertTrue(session.moduleViews.single().isTemporarilyCollapsed)
            val saved = session.savedModules()
            val modules = panel.sharedDisplayModules()
            val output = RecordedOutput()
            val gui = UploadRecordingGui(output)
            val plan = ModuleDrawingPlan.create(modules)
            LatticeModuleRenderer.renderContent(gui, 201, 151, plan)
            LatticeModuleRenderer.renderControls(gui, 201, 151, plan)
            val x = 2.5; val y = 4.5
            val covering = output.quads.filter { it.contains(x, y) && it.vertices.first().u != null }
            assertEquals(1, covering.size, "fallback center must be supplied once by the ordinary plan: ${variant.stableId}")
            assertEquals(atlas.getRGB(11, 13), output.frontAt(x, y).sample(atlas, x, y))
            val display = modules.single { it.type == ModuleType.INVENTORY_CONTROLS }
            assertEquals(UiRect(0.0, 0.0, variant.size.width.toDouble(), variant.size.height.toDouble()), display.displayBounds)
            assertEquals(variant.stableId, display.variantId)
            assertEquals(saved, session.savedModules())
            assertTrue(session.moduleViews.single().isTemporarilyCollapsed, "a render projection is not a layout relocation")
        }
    }

    @Test
    fun `hover frames keep the ordinary title style and submit their rim after lower titles`() = withNativeWidgetAudio {
        val viewport = UiRect(0.0, 0.0, 201.0, 151.0)
        val content = UiRect(40.5, 40.5, 18.0, 18.0)
        val offhand = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
            .single { it.type == ModuleType.INVENTORY_OFFHAND }.copy(displayBounds = content)
        val neighbour = offhand.copy(instanceId = "neighbour", titleDisplay = ModuleTitleDisplay.ALWAYS,
            displayBounds = UiRect(content.right, content.top, 18.0, 27.0))
        val x = content.right + 1.5
        val y = content.top + 4.5
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        val sideTexel = atlas.getRGB(19, 13)
        assertEquals(255, sideTexel ushr 24)
        val font = object : Font({ error("This fixture only records title backings") }, false) {
            override fun width(text: FormattedText) = Int.MAX_VALUE
        }

        val stockBody = content.copy(height = 36.0)
        val always = offhand.copy(titleDisplay = ModuleTitleDisplay.ALWAYS,
            displayBounds = content.copy(top = content.top - 9.0, height = content.height + 9.0))
        for ((module, body) in listOf(offhand to null, offhand to stockBody, always to stockBody)) {
            val output = RecordedOutput()
            val gui = UploadRecordingGui(output)
            val raised = module.instanceId.takeIf { body != null }
            val titles = ModuleTitlePresentation()
            titles.update(listOf(module, neighbour), viewport, emptyList(), 45.0, 45.0, true, raised, body, null)
            val title = requireNotNull(titles.title(module.instanceId)).bounds
            titles.render(gui, font, 45.0, 45.0, raised, UiSurface.MODULE, emptyList(), { emptyMap() }) {
                if (body != null) {
                    val frame = ModuleDrawingPlan.hoverFrame(module, body, viewport, emptyList(), title)
                    LatticeModuleRenderer.renderHoverFrame(gui, 201, 151, frame, emptyList())
                }
            }
            val titleX = title.left + 2.5
            val backingY = title.top + 3.5
            val seamY = title.bottom - 0.5
            val scene = "${module.titleDisplay}, expanded=${body != null}"
            assertEquals(0xFF303942.toInt(), output.frontAt(titleX, backingY).sample(atlas, titleX, backingY), scene)
            assertEquals(0xFF25303C.toInt(), output.frontAt(titleX, seamY).sample(atlas, titleX, seamY), scene)
            val front = output.frontAt(x, y)
            assertEquals(UiSurface.MODULE_HOVER.z.toFloat(), front.vertices.first().z)
            assertEquals(sideTexel, front.sample(atlas, x, y))
            val ordinary = output.quads.indexOfFirst { it.contains(x, y) && it.vertices.first().z == UiSurface.MODULE_TITLE.z.toFloat() }
            assertTrue(ordinary in 0 until output.quads.indexOf(front),
                "the ordinary title must be in the color buffer before a translucent rim is blended")
        }
    }

    @Test
    fun `ordinary module grid crossings stay textured and native stage output remains below edit and management`() = withNativeWidgetAudio {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.PLAYER_PREVIEW))
            .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val modules = session.visibleModuleViews
        val ordinary = modules.single { it.type == ModuleType.PLAYER_PREVIEW }
        val bounds = requireNotNull(ordinary.displayBounds)
        val x = bounds.left + 9.5; val y = bounds.top + 9.5
        val output = RecordedOutput()
        val gui = UploadRecordingGui(output)
        LatticeModuleRenderer.renderGridGuide(gui, 801, 601, session.editGridGuide(ordinary.instanceId))
        assertTrue(output.quads.any { it.contains(x, y) }, "a real grid line crosses the sampled ordinary module texel")
        val gridEnd = output.quads.size
        LatticeModuleRenderer.renderContent(gui, 801, 601, ModuleDrawingPlan.create(modules))
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        assertEquals(atlas.getRGB(9, 9), output.frontAt(x, y).sample(atlas, x, y))
        assertTrue(output.quads.take(gridEnd).all { quad -> quad.vertices.all { it.z == 1000f } })
        // Exercise the same public layer adapter used around native widgets/slots, with
        // real GuiGraphics vertex emission. This is not a native item/button GPU render.
        for ((surface, z) in listOf(UiSurface.SLOT to 2200f, UiSurface.SLOT_HIGHLIGHT to 2450f,
                UiSurface.MODULE_LABEL to 2500f, UiSurface.CONTROLS to 2600f, UiSurface.EDIT_OUTLINE to 3200f,
                UiSurface.MANAGEMENT to 5200f)) {
            UiLayers.render(gui, surface, NativeUiPath.NONE) { gui.fill(0, 0, 2, 2, 0xFF213345.toInt()) }
            assertTrue(output.quads.last().vertices.all { it.z == z }, "$surface output depth")
        }
        assertEquals(5200f, output.frontAt(0.5, 0.5).vertices.first().z)
    }

    @Test
    fun `dragging each control variant submits its complete atlas once with buttons not as an opaque L20 preview`() = withNativeWidgetAudio {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(201, 151); it.setMode(LayoutMode.EDIT) }
        val id = session.moduleViews.single().instanceId
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        for (variant in ModuleType.INVENTORY_CONTROLS.variants) {
            if (session.moduleViews.single().variantId != variant.stableId) assertTrue(session.setVariant(id, variant.stableId))
            val start = requireNotNull(session.visibleModuleViews.single().displayBounds)
            val saved = session.savedModules()
            assertTrue(session.mouseClicked(start.left + 1.5, start.top + 1.5, 0))
            assertTrue(session.mouseDragged(start.left + 19.5, start.top + 10.5, 0))
            val modules = session.visibleModuleViews
            assertTrue(modules.single().isDragging)
            val bounds = requireNotNull(modules.single().displayBounds)
            val plan = ModuleDrawingPlan.create(modules)
            val output = RecordedOutput()
            val gui = UploadRecordingGui(output)
            LatticeModuleRenderer.renderGridGuide(gui, 201, 151, session.editGridGuide())
            LatticeModuleRenderer.renderContent(gui, 201, 151, plan)
            LatticeModuleRenderer.renderControls(gui, 201, 151, plan)
            LatticeModuleRenderer.renderEditing(gui, 201, 151, modules.single())
            val x = bounds.left + 9.5; val y = bounds.top + 9.5
            val front = output.frontAt(x, y)
            assertEquals(atlas.getRGB(9, 9), front.sample(atlas, x, y), variant.stableId)
            assertTrue(front.vertices.all { it.z == 2600f }, variant.stableId)
            assertEquals(1, output.quads.count { it.contains(x, y) && it.vertices.first().u != null })
            assertTrue(output.quads.none { quad -> quad.vertices.any { it.u != null && it.z >= 3000 } }, "control preview cannot cover native buttons from L20")
            assertEquals(saved, session.savedModules())
            assertTrue(session.mouseReleased(start.left + 19.5, start.top + 10.5, 0))
        }
    }

    private data class Vertex(val x: Float, val y: Float, val z: Float,
        var color: Int = -1, var u: Float? = null, var v: Float? = null)

    private data class Quad(val material: RenderType, val vertices: List<Vertex>) {
        private val left get() = vertices.minOf { it.x }.toDouble()
        private val top get() = vertices.minOf { it.y }.toDouble()
        private val right get() = vertices.maxOf { it.x }.toDouble()
        private val bottom get() = vertices.maxOf { it.y }.toDouble()
        fun contains(x: Double, y: Double) = x >= left && x < right && y >= top && y < bottom
        fun sample(atlas: java.awt.image.BufferedImage, x: Double, y: Double): Int {
            if (vertices.all { it.u == null }) {
                require(vertices.map { it.color }.distinct().size == 1)
                return vertices.first().color
            }
            // Only the published atlas is textured in this minimal scene. Material identity
            // comes from the native render type's public description, not a private field.
            require(material.toString().contains("latticeui:textures/gui/module_atlas.png"))
            require(vertices.all { it.color == -1 })
            val tl = vertices.single { it.x.toDouble() == left && it.y.toDouble() == top }
            val tr = vertices.single { it.x.toDouble() == right && it.y.toDouble() == top }
            val bl = vertices.single { it.x.toDouble() == left && it.y.toDouble() == bottom }
            val tx = ((x - left) / (right - left)).toFloat()
            val ty = ((y - top) / (bottom - top)).toFloat()
            val u = tl.u!! + (tr.u!! - tl.u!!) * tx + (bl.u!! - tl.u!!) * ty
            val v = tl.v!! + (tr.v!! - tl.v!!) * tx + (bl.v!! - tl.v!!) * ty
            return atlas.getRGB(floor(u * atlas.width).toInt(), floor(v * atlas.height).toInt())
        }
    }

    /** Replaces upload only. Real production vertex positions, UVs, colors and ordering enter here. */
    private class RecordedOutput : MultiBufferSource.BufferSource(null, linkedMapOf()) {
        val quads = mutableListOf<Quad>()
        private val pending = linkedMapOf<RenderType, Vertices>()
        override fun getBuffer(type: RenderType): VertexConsumer = pending.getOrPut(type) { Vertices() }
        override fun endBatch(type: RenderType) {
            val vertices = pending.remove(type)?.values ?: return
            require(vertices.size % 4 == 0)
            vertices.chunked(4).forEach { quads += Quad(type, it) }
        }
        override fun endBatch() { pending.keys.toList().forEach(::endBatch) }
        fun frontAt(x: Double, y: Double): Quad = quads.withIndex().filter { it.value.contains(x, y) }
            .maxWith(compareBy<IndexedValue<Quad>> { it.value.vertices.first().z }.thenBy { it.index }).value
    }

    private class Vertices : VertexConsumer {
        val values = mutableListOf<Vertex>()
        override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer = apply { values += Vertex(x, y, z) }
        override fun setColor(red: Int, green: Int, blue: Int, alpha: Int): VertexConsumer = apply {
            values.last().color = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
        }
        override fun setUv(u: Float, v: Float): VertexConsumer = apply { values.last().u = u; values.last().v = v }
        override fun setUv1(u: Int, v: Int): VertexConsumer = this
        override fun setUv2(u: Int, v: Int): VertexConsumer = this
        override fun setNormal(x: Float, y: Float, z: Float): VertexConsumer = this
    }

    /** Real GuiGraphics.fill/pose/buffer dispatch; only GL flush/scissor operations are detached. */
    private class UploadRecordingGui(private val output: RecordedOutput) : GuiGraphics(Minecraft.getInstance(), output) {
        override fun flush() { output.endBatch() }
        override fun enableScissor(minX: Int, minY: Int, maxX: Int, maxY: Int) = Unit
        override fun disableScissor() = Unit
    }
}

package com.nullsora.latticeui.client.rendering

import com.mojang.blaze3d.vertex.VertexConsumer
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.client.theme.UiColors
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.network.chat.FormattedText
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import javax.imageio.ImageIO
import kotlin.math.floor

/** Records the real renderer and native GuiGraphics vertex output at the GPU upload boundary.
 * No Screen, GL context, shader/depth execution, native button rendering or screenshot is claimed. */
class ModuleRenderingTest {
    @Test
    fun `whole windows submit in stack order with separate native and global depth boundaries`() = withNativeWidgetAudio {
        val module = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
            .single { it.type == ModuleType.INVENTORY_OFFHAND }
        val windows = listOf("z", "a", "m").map { module.copy(instanceId = it) }
        val plan = ModuleDrawingPlan.create(windows)
        val output = RecordedOutput()
        val gui = UploadRecordingGui(output)
        val boundaries = mutableListOf<Int>()
        val order = mutableListOf<String>()
        WindowComposition.compose(windows, {
            gui.flush()
            boundaries += output.quads.size
        }) { view ->
            order += view.instanceId
            val paint = plan.forWindow(view.instanceId)
            assertSame(paint, plan.forWindow(view.instanceId))
            LatticeModuleRenderer.renderContent(gui, 801, 601, paint)
            UiLayers.render(gui, UiSurface.SLOT, NativeUiPath.NONE) { gui.fill(0, 0, 1, 1, -1) }
            UiLayers.render(gui, UiSurface.MODULE_TITLE, NativeUiPath.NONE) { gui.fill(0, 0, 1, 1, -1) }
        }
        assertEquals(listOf("z", "a", "m"), order)
        val count = ModuleDrawingPlan.create(listOf(module)).committedQuads.size + 2
        assertEquals(listOf(0, count, count * 2, count * 3), boundaries)
        for ((start, end) in boundaries.zipWithNext()) {
            val z = output.quads.subList(start, end).map { it.vertices.first().z }
            assertEquals(List(count - 2) { UiSurface.MODULE.z.toFloat() } +
                listOf(UiSurface.SLOT.z.toFloat(), UiSurface.MODULE_TITLE.z.toFloat()), z)
        }
    }

    @Test fun `failed window still retires its buffered depth before leaving the composition pass`() {
        val windows = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
        var boundaries = 0
        assertThrows(IllegalStateException::class.java) {
            WindowComposition.compose(windows, { boundaries++ }) { error("failed draw") }
        }
        assertEquals(2, boundaries)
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
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        val sideTexel = atlas.getRGB(19, 13)
        val bottomTexel = atlas.getRGB(10, 21)
        assertEquals(255, sideTexel ushr 24)
        assertEquals(255, bottomTexel ushr 24)
        assertNotEquals(sideTexel, bottomTexel)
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
            assertEquals(UiColors.control, output.frontAt(titleX, backingY).sample(atlas, titleX, backingY), scene)
            assertEquals(UiColors.border, output.frontAt(titleX, seamY).sample(atlas, titleX, seamY), scene)
            // The joined overhang ends with the bottom strip's last opaque row. Only
            // independent raised stock turns down into a vertical side at this contact.
            val y = content.top + if (body == null) 3.5 else 4.5
            val front = output.frontAt(x, y)
            assertEquals(UiSurface.MODULE_HOVER.z.toFloat(), front.vertices.first().z)
            assertEquals(if (body == null) bottomTexel else sideTexel, front.sample(atlas, x, y), scene)
            if (body == null) {
                val below = content.top + 4.5
                assertEquals(0, output.frontAt(x, below).sample(atlas, x, below) ushr 24, "no vertical hook")
            }
            val ordinary = output.quads.indexOfFirst { it.contains(x, y) && it.vertices.first().z == UiSurface.MODULE_TITLE.z.toFloat() }
            assertTrue(ordinary in 0 until output.quads.indexOf(front),
                "the ordinary title must be in the color buffer before a translucent rim is blended")
        }
    }

    @Test
    fun `hotbar title and trim both submit once between main inventory and translucent pinned window`() = withNativeWidgetAudio {
        val viewport = UiRect(0.0, 0.0, 201.0, 151.0)
        val bar = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
            .single { it.type == ModuleType.INVENTORY_HOTBAR }.copy(titleDisplay = ModuleTitleDisplay.ON_HOVER,
                displayBounds = UiRect(18.5, 72.5, 162.0, 18.0))
        val main = bar.copy(instanceId = "main", type = ModuleType.INVENTORY_MAIN, displayBounds = UiRect(18.5, 18.5, 162.0, 54.0))
        val pinned = bar.copy(instanceId = "pinned", alwaysOnTop = true, displayBounds = UiRect(81.5, 45.5, 18.0, 27.0))
        val titles = ModuleTitlePresentation()
        titles.update(listOf(bar, main, pinned), viewport, emptyList(), 22.0, 74.0, true, null, null, null)
        val title = requireNotNull(titles.title(bar.instanceId))
        assertEquals(main.instanceId, title.liftAfter)
        assertFalse(title.contains(82.0, 65.0))
        val output = RecordedOutput()
        val gui = UploadRecordingGui(output)
        val font = object : Font({ error("Only the frame and title backing are sampled") }, false) {
            override fun width(text: FormattedText) = Int.MAX_VALUE
        }
        val mainColor = 0xFF123456.toInt()
        val pinnedColor = 0x80654321.toInt()
        // Record the same split as renderWindows, without the native GL depth resets.
        titles.render(gui, font, 22.0, 74.0, null, UiSurface.MODULE, emptyList(), { emptyMap() }, {}, onlyWindow = bar.instanceId)
        UiLayers.render(gui, UiSurface.MODULE, NativeUiPath.NONE) { gui.fill(18, 18, 181, 73, mainColor) }
        titles.renderFloating(gui, font, 22.0, 74.0, UiSurface.MODULE, emptyList())
        UiLayers.render(gui, UiSurface.MODULE, NativeUiPath.NONE) { gui.fill(81, 45, 100, 73, pinnedColor) }
        fun layersAt(y: Double) = output.quads.filter { it.contains(82.0, y) }.map {
            it.vertices.first().takeIf { vertex -> vertex.u == null }?.color
        }
        assertEquals(listOf(mainColor, UiColors.control, pinnedColor), layersAt(65.0))
        assertEquals(listOf(mainColor, null, pinnedColor), layersAt(62.0), "one textured rim between the two fills")
    }

    @Test
    fun `touching upper window yields to exactly one complete title cap but not to body or raised stock`() = withNativeWidgetAudio {
        val viewport = UiRect(0.0, 0.0, 201.0, 151.0)
        val body = UiRect(40.5, 54.5, 18.0, 18.0)
        val module = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews
            .single { it.type == ModuleType.INVENTORY_OFFHAND }.copy(displayBounds = body, titleDisplay = ModuleTitleDisplay.ON_HOVER)
        val above = module.copy(instanceId = "above", displayBounds = UiRect(22.5, 18.5, 72.0, 36.0))
        val font = object : Font({ error("Only the frame and title backing are sampled") }, false) {
            override fun width(text: FormattedText) = Int.MAX_VALUE
        }
        for (stock in listOf(false, true)) {
            val output = RecordedOutput()
            val gui = UploadRecordingGui(output)
            val titles = ModuleTitlePresentation()
            val raised = module.instanceId.takeIf { stock }
            val anchor = body.copy(height = 36.0).takeIf { stock }
            titles.update(listOf(module, above), viewport, emptyList(), 45.0, 61.0, true, raised, anchor, null)
            val title = requireNotNull(titles.title(module.instanceId))
            assertEquals(above.instanceId, title.liftAfter)
            titles.render(gui, font, 45.0, 61.0, raised, UiSurface.MODULE, emptyList(), { emptyMap() }, {
                LatticeModuleRenderer.renderHoverFrame(gui, 201, 151,
                    ModuleDrawingPlan.hoverFrame(module, requireNotNull(anchor), viewport, emptyList(), title.bounds),
                    listOf(body), titles)
            }, onlyWindow = module.instanceId)
            val local = output.quads.toList()
            assertTrue(local.any { it.contains(39.0, 68.0) }, "the body's side stays in its own pass")
            if (stock) assertTrue(local.any { it.contains(52.0, 77.0) })
            titles.renderFloating(gui, font, 45.0, 61.0, UiSurface.MODULE, emptyList())
            val lifted = output.quads.drop(local.size)
            assertTrue(lifted.none { it.contains(39.0, 68.0) || it.contains(52.0, 77.0) || it.contains(46.0, 61.0) })
            for ((x, y) in listOf(45.0 to 40.0, 33.0 to 40.0, 78.0 to 40.0, 36.0 to 49.0,
                76.0 to 49.0, 61.0 to 57.0, 69.0 to 58.0, 44.0 to 49.0)) {
                assertTrue(local.none { it.contains(x, y) }, "duplicate at $x,$y; stock=$stock")
                assertEquals(1, lifted.count { it.contains(x, y) }, "missing cap or return at $x,$y; stock=$stock")
            }
        }
    }

    @Test
    fun `ordinary module grid crossings stay textured and native stage output remains below edit and management`() = withNativeWidgetAudio {
        val session = LayoutSession(availableTypes = listOf(ModuleType.PLAYER_PREVIEW))
            .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val modules = session.visibleModuleViews
        val ordinary = modules.single()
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
    fun `dragging submits the preview once and minimizing retires every module quad`() = withNativeWidgetAudio {
        val session = LayoutSession(availableTypes = listOf(ModuleType.PLAYER_PREVIEW))
            .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        val module = session.visibleModuleViews.single()
        val start = requireNotNull(module.displayBounds)
        val saved = session.savedModules()
        assertTrue(session.beginEditPreview(module.instanceId))
        assertTrue(session.moveEditPreview(start.left + 18, start.top + 9))
        val moving = session.visibleModuleViews.single()
        val bounds = requireNotNull(moving.displayBounds)
        val plan = ModuleDrawingPlan.create(listOf(moving))
        assertTrue(plan.committedQuads.isEmpty())
        val output = RecordedOutput()
        val gui = UploadRecordingGui(output)
        LatticeModuleRenderer.renderContent(gui, 801, 601, plan)
        assertEquals(plan.preview.size, output.quads.size)
        assertEquals(1, output.quads.count { it.contains(bounds.left + 9.5, bounds.top + 9.5) })
        assertEquals(saved, session.savedModules())
        assertTrue(session.commitEditPreview(bounds.left, bounds.top))
        assertTrue(session.minimizeModule(module.instanceId))
        output.quads.clear()
        LatticeModuleRenderer.renderContent(gui, 801, 601, ModuleDrawingPlan.create(session.moduleViews))
        assertTrue(output.quads.isEmpty())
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

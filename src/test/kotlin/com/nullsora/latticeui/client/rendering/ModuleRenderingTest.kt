package com.nullsora.latticeui.client.rendering

import com.mojang.blaze3d.vertex.VertexConsumer
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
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

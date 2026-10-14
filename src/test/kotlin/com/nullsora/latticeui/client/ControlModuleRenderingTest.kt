package com.nullsora.latticeui.client

import com.mojang.blaze3d.vertex.VertexConsumer
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleType
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import javax.imageio.ImageIO
import kotlin.math.floor

/** Records the real renderer and native GuiGraphics vertex output at the GPU upload boundary.
 * No Screen, GL context, shader/depth execution, native button rendering or screenshot is claimed. */
class ControlModuleRenderingTest {
    @Test
    fun `visible controls gap retains the real atlas center tile after the actual L40 controls submission`() = withNativeWidgetAudio {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS))
        session.resize(200, 150)
        session.setMode(LayoutMode.EDIT)
        val control = session.visibleModuleViews.single()
        val bounds = requireNotNull(control.displayBounds)
        val geometry = ControlModuleGeometry(bounds)
        // Outside both native buttons: local (2.5,31.5), in a center tile at UV (11.5,13.5).
        val x = bounds.left + 2.5
        val y = bounds.top + 31.5
        assertTrue(geometry.buttons.indices.none { geometry.visibleButton(it).contains(x, y) })
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        val expected = atlas.getRGB(11, 13)
        assertEquals(255, expected ushr 24, "the reference is an actual opaque center texel")
        val output = RecordedOutput()
        val gui = UploadRecordingGui(output)
        val plan = ModuleDrawingPlan.create(session.visibleModuleViews)

        LatticeModuleRenderer.renderContent(gui, 200, 150, plan)
        assertEquals(expected, output.frontAt(x, y).sample(atlas, x, y), "uncovered real renderer atlas submission")
        LatticeModuleRenderer.renderControlsBackground(gui, bounds)

        val front = output.frontAt(x, y)
        val actual = front.sample(atlas, x, y)
        assertEquals(expected, actual,
            "Controls center texel lost after real submissions: expected=#${expected.toUInt().toString(16)}, " +
                "actual=#${actual.toUInt().toString(16)}, frontZ=${front.vertices.first().z}, " +
                "textured=${front.vertices.first().u != null}, material=${front.material}")
        assertTrue(front.vertices.all { it.z >= 5000 && it.z < 5200 }, "control surface must stay in L40 below management")
    }

    @Test
    fun `all four sizes repaint the atlas center above editing helpers when the cached control size changes`() = withNativeWidgetAudio {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(201, 151); it.setMode(LayoutMode.EDIT) }
        val id = session.visibleModuleViews.single().instanceId
        val atlas = ImageIO.read(requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/textures/gui/module_atlas.png")))
        for (variant in listOf("standard_vertical", "standard_horizontal", "compact_horizontal", "compact_vertical", "standard_vertical")) {
            if (session.visibleModuleViews.single().variantId != variant) assertTrue(session.setVariant(id, variant))
            val bounds = requireNotNull(session.visibleModuleViews.single().displayBounds)
            val output = RecordedOutput()
            val gui = UploadRecordingGui(output)
            val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
            LatticeModuleRenderer.renderContent(gui, 201, 151, plan)
            LatticeModuleRenderer.renderEditing(gui, 201, 151, session.editGridGuide(), session.visibleModuleViews, plan)
            LatticeModuleRenderer.renderControlsBackground(gui, bounds)
            // This observes the background submission, before native buttons cover compact cells.
            val x = bounds.left + 2.5
            val y = bounds.top + 4.5
            val front = output.frontAt(x, y)
            assertEquals(atlas.getRGB(11, 13), front.sample(atlas, x, y), variant)
            assertTrue(front.vertices.all { it.z >= 5000 && it.z < 5200 }, variant)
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

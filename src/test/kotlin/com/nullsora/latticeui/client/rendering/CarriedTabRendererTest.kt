package com.nullsora.latticeui.client.rendering

import com.mojang.blaze3d.vertex.VertexConsumer
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** Capture draw calls and real pose geometry, without a window or GPU. */
class CarriedTabRendererTest {
    @Test fun `hover only shortens the hovered label and five pages reduce names by one GUI pixel`() = withNativeWidgetAudio {
        val font = nativeTestFont()
        val four = draw(font, 4, pointerX = 400.0)
        val five = draw(font, 5, pointerX = 400.0)
        val hovered = draw(font, 5, pointerX = 15.0)
        assertTrue(five.closeLabels.isEmpty())
        assertEquals(listOf("×"), hovered.closeLabels)
        val normalLabel = five.names.first()
        val hoverLabel = hovered.names.first()
        assertEquals(normalLabel.origin, hoverLabel.origin)
        assertEquals(8.0, normalLabel.clip.width - hoverLabel.clip.width)
        assertTrue(normalLabel.text.length > hoverLabel.text.length)
        assertEquals(five.names.drop(1), hovered.names.drop(1))
        assertEquals(1f, four.names.first().scale)
        assertEquals(8f / 9f, normalLabel.scale, 0.0001f)
        assertEquals(5f, normalLabel.origin.y, 0.0001f)
    }

    @Test fun `draws each real item at text height without moving the icon on hover or adding icons to a single title`() = withNativeWidgetAudio {
        val red = ItemStack(Items.RED_SHULKER_BOX)
        val blue = ItemStack(Items.BLUE_SHULKER_BOX)
        val font = nativeTestFont()
        val wide = draw(font, 4, pointerX = 400.0, icons = listOf(red, blue))
        val narrow = draw(font, 5, pointerX = 400.0, icons = listOf(red, blue))
        val hover = draw(font, 5, pointerX = 15.0, icons = listOf(red, blue))
        assertEquals(listOf(red, blue), wide.items.map { it.stack })
        assertEquals(listOf(red, blue), narrow.items.map { it.stack })
        assertEquals(narrow.items, hover.items)
        assertTrue(draw(font, 1, pointerX = 400.0, icons = listOf(red)).items.isEmpty())

        val first = wide.items.first()
        assertEquals(8f, first.size, 0.0001f)
        assertEquals(7f, narrow.items.first().size, 0.0001f)
        assertEquals(15.5f, first.center.x, 0.0001f)
        assertEquals(8.5f, first.center.y, 0.0001f)
        assertTrue(first.center.z > wide.names.first().origin.z)
        assertTrue(first.center.z < UiSurface.CONTROLS.z)
        assertTrue(first.clip.contains(first.center.x.toDouble(), first.center.y.toDouble()))
        assertEquals(20.5f, wide.names.first().origin.x, 0.0001f)
        assertEquals(narrow.names.first().origin, hover.names.first().origin)
    }

    @Test fun `when no name can fit beside the visible close it still draws the icon and close`() = withNativeWidgetAudio {
        val box = ItemStack(Items.SHULKER_BOX)
        val tiny = draw(nativeTestFont(), 5, pointerX = 15.0, icons = listOf(box), width = 110.0)
        assertEquals(listOf(box), tiny.items.map { it.stack })
        assertEquals(listOf("×"), tiny.closeLabels)
        assertTrue(tiny.names.none { it.origin.x < 31.5f }, "an ellipsis by itself is not useful beside the icon")
    }

    private fun draw(font: Font, count: Int, pointerX: Double, icons: List<ItemStack> = emptyList(),
        width: Double = 162.0): RecordingGui {
        val pages = (1..count).map {
            CarriedTabControls.Page(CarriedPageId(1L, it.toLong()), Component.literal("Long label $it"), Component.empty(),
                icons.getOrNull(it - 1))
        }
        val group = CarriedTabControls.Group("box", UiRect(9.5, 4.5, width, 63.0), "titled", true, pages, pages.first().id)
        val controls = CarriedTabControls(
            { CarriedTabControls.Snapshot(listOf(group), UiRect(0.0, 0.0, 500.0, 400.0), false, false) },
            { _, _ -> UiSurface.MODULE }, {}, {}, { null }, {},
        )
        return RecordingGui().also { CarriedTabRenderer.render(it, font, controls, pointerX, 7.0) }
    }

    private data class Name(val text: String, val origin: Vector3f, val scale: Float, val clip: UiRect)
    private data class Icon(val stack: ItemStack, val center: Vector3f, val size: Float, val clip: UiRect)

    private class RecordingGui : GuiGraphics(Minecraft.getInstance(), NoUpload()) {
        private var clip: UiRect? = null
        val names = mutableListOf<Name>()
        val closeLabels = mutableListOf<String>()
        val items = mutableListOf<Icon>()

        override fun flush() = Unit
        override fun enableScissor(minX: Int, minY: Int, maxX: Int, maxY: Int) {
            assertNull(clip)
            clip = UiRect(minX.toDouble(), minY.toDouble(), (maxX - minX).toDouble(), (maxY - minY).toDouble())
        }

        override fun disableScissor() {
            assertNotNull(clip)
            clip = null
        }

        override fun renderItem(stack: ItemStack, x: Int, y: Int) {
            val transform = pose().last().pose()
            // The pinned native GUI renderer centers the 16px model at x/y + 8 and raises it by 150z.
            val center = transform.transformPosition(Vector3f(x + 8f, y + 8f, 150f))
            assertEquals(transform.m00(), transform.m11(), 0.0001f)
            items += Icon(stack, center, transform.m00() * 16f, requireNotNull(clip))
        }

        override fun drawString(font: Font, text: FormattedCharSequence, x: Float, y: Float, color: Int, dropShadow: Boolean): Int {
            val value = StringBuilder()
            text.accept { _, _, codePoint -> value.appendCodePoint(codePoint); true }
            val transform = pose().last().pose()
            names += Name(value.toString(), transform.transformPosition(Vector3f(x, y, 0f)), transform.m00(), requireNotNull(clip))
            return 0
        }

        override fun drawString(font: Font, text: String?, x: Float, y: Float, color: Int, dropShadow: Boolean): Int {
            if (text != null) closeLabels += text
            return 0
        }
    }

    private class NoUpload : MultiBufferSource.BufferSource(null, linkedMapOf()) {
        override fun getBuffer(type: RenderType): VertexConsumer = object : VertexConsumer {
            override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer = this
            override fun setColor(red: Int, green: Int, blue: Int, alpha: Int): VertexConsumer = this
            override fun setUv(u: Float, v: Float): VertexConsumer = this
            override fun setUv1(u: Int, v: Int): VertexConsumer = this
            override fun setUv2(u: Int, v: Int): VertexConsumer = this
            override fun setNormal(x: Float, y: Float, z: Float): VertexConsumer = this
        }
    }
}

package com.nullsora.latticeui.client.rendering

import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.datafixers.util.Either
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.inventory.tooltip.TooltipComponent
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.neoforged.bus.api.BusBuilder
import net.neoforged.neoforge.client.event.RegisterClientTooltipComponentFactoriesEvent
import org.joml.Matrix4f
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.function.Function

/** Capture draw calls and real pose geometry, without a window or GPU. */
class CarriedTabRendererTest {
    @Test fun `hover only shortens the hovered label and each title name is eight GUI pixels high`() = withNativeWidgetAudio {
        val font = nativeTestFont()
        val four = draw(font, 4, pointerX = 400.0)
        val five = draw(font, 5, pointerX = 400.0)
        val hovered = draw(font, 5, pointerX = 25.0)
        assertTrue(five.closeLabels.isEmpty())
        assertEquals(listOf("×"), hovered.closeLabels)
        val normalLabel = five.names.first()
        val hoverLabel = hovered.names.first()
        assertEquals(normalLabel.origin, hoverLabel.origin)
        assertEquals(8.0, normalLabel.clip.width - hoverLabel.clip.width)
        assertTrue(normalLabel.text.length > hoverLabel.text.length)
        assertEquals(five.names.drop(1), hovered.names.drop(1))
        assertEquals(8f / 9f, four.names.first().scale, 0.0001f)
        assertEquals(8f / 9f, normalLabel.scale, 0.0001f)
        assertEquals(5f, normalLabel.origin.y, 0.0001f)
    }

    @Test fun `single and grouped tabs draw their own item on the title stage without moving it on hover`() = withNativeWidgetAudio {
        val red = ItemStack(Items.RED_SHULKER_BOX)
        val blue = ItemStack(Items.BLUE_SHULKER_BOX)
        val font = nativeTestFont()
        val wide = draw(font, 4, pointerX = 400.0, icons = listOf(red, blue))
        val narrow = draw(font, 5, pointerX = 400.0, icons = listOf(red, blue))
        val hover = draw(font, 5, pointerX = 25.0, icons = listOf(red, blue))
        assertEquals(listOf(red, blue), wide.items.map { it.stack })
        assertEquals(listOf(red, blue), narrow.items.map { it.stack })
        assertEquals(narrow.items, hover.items)
        for (surface in listOf(UiSurface.MODULE_TITLE, UiSurface.HOVER_TITLE)) {
            val single = draw(font, 1, pointerX = 25.0, icons = listOf(red), surface = surface)
            val pair = draw(font, 2, pointerX = 25.0, icons = listOf(red, blue), surface = surface)
            val fills = single.buffer.vertices.chunked(4)
            assertEquals(listOf(9f, 1f), fills.map { quad -> quad.maxOf { it.y } - quad.minOf { it.y } })
            assertEquals(2, fills.map { it.first().color }.distinct().size)
            assertEquals(pair.buffer.vertices.take(8), single.buffer.vertices, "same selected background and underline")
            assertEquals(pair.items.first(), single.items.single())
            assertEquals(pair.names.first(), single.names.single())
            assertEquals(listOf("×"), single.closeLabels)
        }

        val first = wide.items.first()
        assertEquals(8f, first.size, 0.0001f)
        assertEquals(7f, narrow.items.first().size, 0.0001f)
        assertEquals(23.5f, first.center.x, 0.0001f)
        assertEquals(9f, first.center.y, 0.0001f)
        assertTrue(first.clip.contains(first.center.x.toDouble(), first.center.y.toDouble()))
        assertEquals(28.5f, wide.names.first().origin.x, 0.0001f)
        // With X displayed the first cell can legitimately be icon-only. Subsequent
        // names stay put regardless of whether the first emits a text draw.
        val firstName = narrow.names.first()
        assertEquals(narrow.names.drop(1), hover.names.filter { it.origin.x > firstName.origin.x })

        val floating = draw(font, 4, pointerX = 25.0, icons = listOf(red), surface = UiSurface.HOVER_TITLE)
        assertEquals(UiSurface.HOVER_TITLE.z.toFloat(), floating.names.first().origin.z)
    }

    @Test fun `rotated tab items clear the backing without crossing the next layer`() = withNativeWidgetAudio {
        val font = nativeTestFont()
        val stack = ItemStack(Items.SHULKER_BOX)
        for ((surface, next) in listOf(
            UiSurface.MODULE_TITLE to UiSurface.MODULE_HOVER,
            UiSurface.HOVER_TITLE to UiSurface.HOVER_CONTROLS,
            UiSurface.MODULE_PREVIEW to UiSurface.EDIT_OUTLINE,
        )) for (count in listOf(1, 5)) {
            val gui = draw(font, count, pointerX = 400.0, icons = listOf(stack), surface = surface)
            val backing = gui.buffer.vertices.first().z
            val icon = gui.items.single()
            // A 16px cube turned corner-on extends half its space diagonal in either direction.
            val radius = 8f * kotlin.math.sqrt(3f) * icon.depthScale
            assertTrue(icon.center.z - radius > backing, "$surface: rear corner clipped by tab fill ($count tabs)")
            assertTrue(icon.center.z + radius < next.z, "$surface: front corner crosses $next ($count tabs)")
            assertEquals(icon.size, 16f * icon.depthScale, 0.0001f)
        }
    }

    @Test fun `when no name can fit beside the visible close it still draws the icon and close`() = withNativeWidgetAudio {
        val box = ItemStack(Items.SHULKER_BOX)
        val tiny = draw(nativeTestFont(), 5, pointerX = 25.0, icons = listOf(box), width = 110.0)
        assertEquals(listOf(box), tiny.items.map { it.stack })
        assertEquals(listOf("×"), tiny.closeLabels)
        assertTrue(tiny.names.none { it.origin.x < 31.5f }, "an ellipsis by itself is not useful beside the icon")
    }

    @Test fun `tooltip keeps the full native name and measures and draws only the hint four pixels smaller`() = withNativeWidgetAudio {
        val name = Component.literal("Full untruncated container name").withStyle(ChatFormatting.AQUA)
        val hint = CarriedTabControls.text("close_hint")
        val gui = RecordingGui()
        val font = RecordingTooltipFont()

        CarriedTabRenderer.renderTooltip(gui, font, listOf(name, hint), 309, 233)

        val (elements, x, y) = requireNotNull(gui.tooltip)
        assertEquals(309, x)
        assertEquals(233, y)
        assertEquals(2, elements.size)
        assertSame(name, elements[0].left().orElseThrow())

        val factories = mutableMapOf<Class<out TooltipComponent>, Function<TooltipComponent, ClientTooltipComponent>>()
        val modBus = BusBuilder.builder().build()
        // KotlinForForge registers an annotated Kotlin object by passing its instance.
        modBus.register(CarriedTabRenderer)
        modBus.post(RegisterClientTooltipComponentFactoriesEvent(factories))
        val hintElement = elements[1].right().orElseThrow()
        val compact = factories.getValue(hintElement.javaClass).apply(hintElement)
        assertEquals(10, compact.getWidth(font), "round the scaled 17-pixel width out for vanilla positioning")
        assertEquals(ClientTooltipComponent.create(hint.visualOrderText).height - 4, compact.height)

        val pose = Matrix4f().translation(2f, 3f, 400f)
        compact.renderText(font, 19, 29, pose, gui.bufferSource())
        val draw = requireNotNull(font.draw)
        assertEquals(hint.string, draw.text)
        assertEquals(Vector3f(21f, 32f, 400f), draw.origin)
        assertEquals(5f, draw.lineHeight, 0.0001f)
        assertEquals(0xFFAAAAAA.toInt(), draw.color)
        assertEquals(Matrix4f().translation(2f, 3f, 400f), pose, "must not scale vanilla's tooltip pose")
    }

    private fun draw(font: Font, count: Int, pointerX: Double, icons: List<ItemStack> = emptyList(),
        width: Double = 162.0, surface: UiSurface = UiSurface.MODULE_TITLE): RecordingGui {
        val pages = (1..count).map {
            CarriedTabControls.Page(CarriedPageId(1L, it.toLong()), Component.literal("Long label $it"), Component.empty(),
                icons.getOrNull(it - 1))
        }
        val bounds = UiRect(9.5, 4.5, width, 63.0)
        val row = bounds.copy(height = 9.0)
        val title = ModuleTitle("box", row, surface, row.copy(width = 8.0, height = 8.0),
            row.copy(left = row.right - 8.0, width = 8.0), bounds, row, listOf(row), "")
        val group = CarriedTabControls.Group("box", bounds, "default", ModuleTitleDisplay.ALWAYS, pages, pages.first().id, title)
        val controls = CarriedTabControls(
            { CarriedTabControls.Snapshot(listOf(group), UiRect(0.0, 0.0, 500.0, 400.0), false, false) },
            { _, _ -> surface }, {}, {}, { null }, {},
        )
        return RecordingGui().also { CarriedTabRenderer.render(it, font, controls.rowsAt(pointerX, 7.0)) }
    }

    private data class Name(val text: String, val origin: Vector3f, val scale: Float, val clip: UiRect)
    private data class Icon(val stack: ItemStack, val center: Vector3f, val size: Float, val depthScale: Float, val clip: UiRect)
    private data class Tooltip(val elements: List<Either<FormattedText, TooltipComponent>>, val x: Int, val y: Int)
    private data class TooltipDraw(val text: String, val origin: Vector3f, val lineHeight: Float, val color: Int)

    private class RecordingTooltipFont : Font({ error("No glyphs needed for tooltip draw recording") }, false) {
        var draw: TooltipDraw? = null

        override fun width(text: FormattedCharSequence) = 17

        override fun drawInBatch(text: FormattedCharSequence, x: Float, y: Float, color: Int, dropShadow: Boolean,
            matrix: Matrix4f, buffer: MultiBufferSource, displayMode: Font.DisplayMode, backgroundColor: Int, packedLightCoords: Int): Int {
            val value = StringBuilder()
            text.accept { _, _, codePoint -> value.appendCodePoint(codePoint); true }
            draw = TooltipDraw(value.toString(), matrix.transformPosition(Vector3f(x, y, 0f)), lineHeight * matrix.m11(), color)
            return 0
        }
    }

    private class RecordingGui(val buffer: NoUpload = NoUpload()) : GuiGraphics(Minecraft.getInstance(), buffer) {
        private var clip: UiRect? = null
        val names = mutableListOf<Name>()
        val closeLabels = mutableListOf<String>()
        val items = mutableListOf<Icon>()
        var tooltip: Tooltip? = null

        override fun renderComponentTooltipFromElements(font: Font, elements: List<Either<FormattedText, TooltipComponent>>,
            x: Int, y: Int, stack: ItemStack) {
            tooltip = Tooltip(elements, x, y)
            assertSame(ItemStack.EMPTY, stack)
        }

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
            items += Icon(stack, center, transform.m00() * 16f, transform.m22(), requireNotNull(clip))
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

    private data class Vertex(val x: Float, val y: Float, val z: Float, val color: Int)

    private class NoUpload : MultiBufferSource.BufferSource(null, linkedMapOf()) {
        val vertices = mutableListOf<Vertex>()
        override fun getBuffer(type: RenderType): VertexConsumer = object : VertexConsumer {
            private val position = Vector3f()
            override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer = apply { position.set(x, y, z) }
            override fun setColor(red: Int, green: Int, blue: Int, alpha: Int): VertexConsumer = apply {
                val color = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
                vertices += Vertex(position.x, position.y, position.z, color)
            }
            override fun setUv(u: Float, v: Float): VertexConsumer = this
            override fun setUv1(u: Int, v: Int): VertexConsumer = this
            override fun setUv2(u: Int, v: Int): VertexConsumer = this
            override fun setNormal(x: Float, y: Float, z: Float): VertexConsumer = this
        }
    }
}

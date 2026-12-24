package com.nullsora.latticeui.client.rendering

import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.datafixers.util.Either
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.client.rendering.extensions.ModuleGraphicsAccess
import com.nullsora.latticeui.client.theme.BaseColor
import com.nullsora.latticeui.client.theme.UiColors
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.navigation.ScreenRectangle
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
    @Test fun `theme glyphs skip legacy RGB alpha range without suppressing icons raw RGB or warnings`() = withNativeWidgetAudio {
        val font = nativeTestFont()
        val label = Component.literal("A")
        val stack = ItemStack(Items.SHULKER_BOX)
        val draft = UiColors.library.begin()
        try {
            for (alpha in listOf(0x00, 0x01, 0x03, 0x04, 0x80, 0xFF)) {
                val argb = (alpha shl 24) or 0xFFFFFF
                draft.set(BaseColor.TEXT, argb)
                assertEquals(argb, UiColors.text)
                assertEquals(alpha, UiColors.muted ushr 24)
                val gui = draw(font, 2, pointerX = 25.0, icons = listOf(stack))
                assertSame(stack, gui.items.single().stack)
                val visible = alpha >= 4
                assertEquals(if (visible) listOf(argb, argb, UiColors.muted) else emptyList<Int>(), gui.tabColors)

                ClientText.draw(gui, font, label, 0, 0, 80, UiColors.fontText)
                ClientText.centered(gui, font, label, 0, 0, 80, UiColors.fontText)
                ClientText.wrapped(gui, font, label, 0, 0, 80, UiColors.fontMuted)
                ClientText.draw(gui, font, label, 0, 0, 80, 0xFFFFFF)
                ClientText.wrapped(gui, font, label, 0, 0, 80, 0xFFFFAE44.toInt())
                val theme = if (visible) listOf(argb, argb, UiColors.muted) else emptyList()
                assertEquals(theme + listOf(0xFFFFFF, 0xFFFFAE44.toInt()), gui.labelColors)
            }
        } finally {
            UiColors.library.cancel(draft)
        }
    }

    @Test fun `per-window title passes defer only the crossing title and never duplicate the stock callback or tabs`() = withNativeWidgetAudio {
        val viewport = UiRect(0.0, 0.0, 300.0, 180.0)
        val seed = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews.first()
        val source = seed.copy(instanceId = "source", type = ModuleType.CARRIED_SHULKER,
            titleDisplay = ModuleTitleDisplay.ALWAYS, displayBounds = UiRect(5.5, 20.5, 90.0, 63.0))
        val neighbour = source.copy(instanceId = "neighbour", displayBounds = UiRect(95.5, 20.5, 162.0, 63.0))
        val modules = listOf(source, neighbour)
        val titles = ModuleTitlePresentation()
        titles.update(modules, viewport, emptyList(), 15.0, 45.0, true, source.instanceId, source.contentBounds, null)
        val groups = modules.mapIndexed { i, view ->
            val page = CarriedTabControls.Page(CarriedPageId(1, i + 1L), Component.literal(if (i == 0) "A" else "B"), Component.empty())
            CarriedTabControls.Group(view.instanceId, requireNotNull(view.displayBounds), "default", view.titleDisplay,
                listOf(page), page.id, titles.title(view.instanceId))
        }
        val rows = CarriedTabControls({ CarriedTabControls.Snapshot(groups, viewport, false, false) },
            { _, _ -> UiSurface.MODULE }, {}, {}, { null }, {}).rowsAt(15.0, 45.0)
        val gui = RecordingGui()
        val font = nativeTestFont()
        val stock = mutableListOf<String>()
        for (module in modules) {
            titles.render(gui, font, 15.0, 45.0, source.instanceId, UiSurface.MODULE, rows, { emptyMap() },
                { stock += module.instanceId }, onlyWindow = module.instanceId)
        }
        assertEquals(listOf(source.instanceId), stock)
        assertEquals(listOf("B"), gui.names.map { it.text })
        titles.renderFloating(gui, font, 15.0, 45.0, UiSurface.MODULE, rows)
        assertEquals(listOf("B", "A"), gui.names.map { it.text })
        assertEquals(UiColors.control, gui.buffer.vertices.first().color)
    }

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

    @Test fun `projected gap masks the tab its item and its pointer target without moving the other pages`() = withNativeWidgetAudio {
        val (controls, icons) = projectedTabs(69.5, 44.0)
        assertNull(controls.tooltipAt(80.0, 50.0))
        assertNotNull(controls.tooltipAt(120.0, 50.0))
        val gui = RecordingGui()
        CarriedTabRenderer.render(gui, nativeTestFont(), controls.rowsAt(80.0, 50.0), gui.scissor())
        assertEquals(listOf(icons.first(), icons.last()), gui.items.map { it.stack })
        assertEquals(listOf("0", "2"), gui.names.map { it.text })
        assertTrue(gui.closeLabels.isEmpty())
    }

    @Test fun `scale two clips inside the middle tab at the same physical columns as hits`() = withNativeWidgetAudio {
        val (controls, icons) = projectedTabs(72.5, 36.0, UiRect(0.0, 0.0, 301.0, 181.0))
        val rows = controls.rowsAt(80.0, 50.0)
        val middle = rows.single().tabs[1].cell.bounds
        assertTrue(middle.left < 72.5 && middle.right > 108.5)
        val gui = RecordingGui()
        CarriedTabRenderer.render(gui, nativeTestFont(), rows, gui.scissor(2.0))
        val clips = gui.submittedClips.distinct()
        assertEquals(listOf(UiRect(18.5, 45.5, 54.0, 9.0), UiRect(108.5, 45.5, 72.0, 9.0)), clips)
        for (column in 144..217) {
            val x = (column + 0.5) / 2.0
            val exposed = column !in 145 until 217
            assertEquals(exposed, controls.tooltipAt(x, 50.0) != null, "pointer column $column")
            assertEquals(exposed, clips.any { it?.contains(x, 50.0) == true }, "paint column $column")
        }
        assertEquals(72.5, gui.items.single { it.stack === icons[1] }.clip.right)
        assertEquals(108.5, gui.names.single { it.text == "1" }.clip.left)
        assertNull(gui.clip)
    }

    @Test fun `nested pixel scissors restore the title and native host even on failed submission`() = withNativeWidgetAudio {
        val gui = RecordingGui()
        gui.enableScissor(40, 46, 120, 54)
        val clips = gui.scissor(2.0)
        val outer = UiRect(40.0, 46.0, 68.5, 8.0)
        assertThrows(IllegalStateException::class.java) {
            clips.clip(UiRect(18.5, 45.5, 90.0, 9.0)) {
                assertEquals(outer, gui.clip)
                clips.clip(UiRect(108.5, 46.0, 4.0, 8.0)) { fail<Unit>("disjoint child") }
                try {
                    clips.clip(UiRect(72.5, 45.0, 48.0, 8.0)) {
                        assertEquals(UiRect(72.5, 46.0, 36.0, 7.0), gui.clip)
                        gui.failNextFlush = true
                    }
                } finally {
                    assertEquals(outer, gui.clip)
                }
            }
        }
        assertEquals(UiRect(40.0, 46.0, 80.0, 8.0), gui.clip)
        gui.disableScissor()
        assertNull(gui.clip)
    }

    private fun projectedTabs(left: Double, width: Double, viewport: UiRect = UiRect(0.0, 0.0, 300.0, 180.0)):
        Pair<CarriedTabControls, List<ItemStack>> {
        val body = UiRect(18.5, 54.5, 162.0, 54.0)
        val source = LayoutSession().also { it.resize(801, 601) }.visibleModuleViews.first().copy(
            instanceId = "source", type = ModuleType.CARRIED_SHULKER, titleDisplay = ModuleTitleDisplay.ON_HOVER, displayBounds = body)
        val cover = source.copy(instanceId = "front", displayBounds = UiRect(left, body.top - 0.5, width, 9.0))
        val title = requireNotNull(ModuleTitleBars.project(listOf(source, cover), viewport, emptyList(), 22.0, 80.0, true).hover)
        val icons = listOf(Items.RED_SHULKER_BOX, Items.BLUE_SHULKER_BOX, Items.SHULKER_BOX).map { ItemStack(it) }
        val pages = icons.mapIndexed { i, icon ->
            CarriedTabControls.Page(CarriedPageId(1L, i + 1L), Component.literal("$i"), Component.empty(), icon)
        }
        val group = CarriedTabControls.Group(source.instanceId, body, "default", source.titleDisplay, pages, pages.first().id, title)
        val controls = CarriedTabControls({ CarriedTabControls.Snapshot(listOf(group), viewport, false, false) },
            { _, _ -> UiSurface.HOVER_TITLE }, {}, {}, { null }, {})
        return controls to icons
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
        val tiny = draw(nativeTestFont(), 5, pointerX = 25.0, icons = listOf(box), width = TitleStrip.minimumWidth(true))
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
        assertEquals(UiColors.muted, draw.color)
        assertEquals(Matrix4f().translation(2f, 3f, 400f), pose, "must not scale vanilla's tooltip pose")
        val draft = UiColors.library.begin()
        try {
            draft.set(BaseColor.TEXT, 0x03FFFFFF)
            font.draw = null
            compact.renderText(font, 19, 29, pose, gui.bufferSource())
            assertNull(font.draw, "the themed hint must not turn opaque")
            CarriedTabRenderer.renderTooltip(gui, font, listOf(name, hint), 309, 233)
            assertSame(name, requireNotNull(gui.tooltip).elements.first().left().orElseThrow())
        } finally {
            UiColors.library.cancel(draft)
        }
    }

    private fun draw(font: Font, count: Int, pointerX: Double, icons: List<ItemStack> = emptyList(),
        width: Double = 162.0, surface: UiSurface = UiSurface.MODULE_TITLE): RecordingGui {
        val pages = (1..count).map {
            CarriedTabControls.Page(CarriedPageId(1L, it.toLong()), Component.literal("Long label $it"), Component.empty(),
                icons.getOrNull(it - 1))
        }
        val bounds = UiRect(9.5, 4.5, width, 63.0)
        val row = bounds.copy(height = 9.0)
        val title = ModuleTitle("box", row, surface, true, bounds, row, listOf(row), "")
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

    private class RecordingGui(val buffer: NoUpload = NoUpload()) : GuiGraphics(Minecraft.getInstance(), buffer), ModuleGraphicsAccess {
        private val clips = mutableListOf<UiRect>()
        private var pixels: UiRect? = null
        val clip get() = pixels ?: clips.lastOrNull()
        val submittedClips = mutableListOf<UiRect?>()
        var failNextFlush = false

        fun scissor(scale: Double = 1.0): TitleScissor {
            val height = 361
            return TitleScissor(this, scale, height) { x, y, w, h ->
                pixels = UiRect(x / scale, (height - y - h) / scale, w / scale, h / scale)
            }
        }

        override fun `latticeui$currentScissor`() = clips.lastOrNull()?.let {
            ScreenRectangle(it.left.toInt(), it.top.toInt(), it.width.toInt(), it.height.toInt())
        }
        override fun `latticeui$restoreScissor`() { pixels = null }
        override fun `latticeui$moduleClip`(clip: ScreenRectangle) = error("Unexpected module scope")

        val names = mutableListOf<Name>()
        val tabColors = mutableListOf<Int>()
        val labelColors = mutableListOf<Int>()
        val closeLabels = mutableListOf<String>()
        val items = mutableListOf<Icon>()
        var tooltip: Tooltip? = null

        override fun renderComponentTooltipFromElements(font: Font, elements: List<Either<FormattedText, TooltipComponent>>,
            x: Int, y: Int, stack: ItemStack) {
            tooltip = Tooltip(elements, x, y)
            assertSame(ItemStack.EMPTY, stack)
        }

        override fun flush() {
            if (failNextFlush) {
                failNextFlush = false
                error("Failed to submit")
            }
            while (submittedClips.size < buffer.vertices.size) submittedClips += clip
        }
        override fun enableScissor(minX: Int, minY: Int, maxX: Int, maxY: Int) {
            check(pixels == null) { "Native scissor would replace the title clip" }
            val parent = clip
            val left = maxOf(minX.toDouble(), parent?.left ?: Double.NEGATIVE_INFINITY)
            val top = maxOf(minY.toDouble(), parent?.top ?: Double.NEGATIVE_INFINITY)
            clips += UiRect(left, top, minOf(maxX.toDouble(), parent?.right ?: Double.POSITIVE_INFINITY) - left,
                minOf(maxY.toDouble(), parent?.bottom ?: Double.POSITIVE_INFINITY) - top)
        }

        override fun disableScissor() {
            clips.removeLast()
        }

        override fun renderItem(stack: ItemStack, x: Int, y: Int) {
            val transform = pose().last().pose()
            // The pinned native GUI renderer centers the 16px model at x/y + 8 and raises it by 150z.
            val center = transform.transformPosition(Vector3f(x + 8f, y + 8f, 150f))
            assertEquals(transform.m00(), transform.m11(), 0.0001f)
            items += Icon(stack, center, transform.m00() * 16f, transform.m22(), requireNotNull(clip))
        }

        override fun drawString(font: Font, text: FormattedCharSequence, x: Int, y: Int, color: Int): Int {
            labelColors += color
            return 0
        }

        override fun drawString(font: Font, text: FormattedCharSequence, x: Float, y: Float, color: Int, dropShadow: Boolean): Int {
            tabColors += color
            val value = StringBuilder()
            text.accept { _, _, codePoint -> value.appendCodePoint(codePoint); true }
            val transform = pose().last().pose()
            names += Name(value.toString(), transform.transformPosition(Vector3f(x, y, 0f)), transform.m00(), requireNotNull(clip))
            return 0
        }

        override fun drawString(font: Font, text: String?, x: Float, y: Float, color: Int, dropShadow: Boolean): Int {
            tabColors += color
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

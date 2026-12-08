package com.nullsora.latticeui.client.editing
import com.google.gson.JsonParser
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import com.nullsora.latticeui.client.rendering.ModuleTitleSwitch
import com.nullsora.latticeui.client.storage.layout.LayoutStore

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.client.support.chooseInPlace
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.openModuleProperties
import com.nullsora.latticeui.client.support.projectModuleTitle
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.*
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW.*
import java.nio.file.Path

class VariantPropertyPanelTest {
    @TempDir lateinit var root: Path
    private val flexible = (0..3).map { index -> DisplayVariant("v$index", "test.v$index", FootprintSpec.Resizable(
        ModuleGridSize(4 + index, 4 + index), ModuleGridSize(18 + index, 18 + index), ModuleGridSize(1 + index, 1 + index), ModuleGridSize(4 + index, 4 + index))) }

    @Test fun `failed dropdown activation retains the committed value label marker and persisted file until an explicit retry`() {
        editor(LayoutKind.BACKPACK, flexible.take(2)).use { editor ->
            val before = editor.view()
            editor.saveAllowed = false
            editor.choose(flexible[1])
            assertEquals(before, editor.view())
            assertNull(editor.panel.popupPointerBounds)
            val field = editor.panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first()
            assertTrue(withNativeWidgetAudio { editor.panel.mouseClicked(field.x + 2.0, field.y + 2.0, 0) })
            assertTrue(editor.panel.mouseReleased(field.x + 2.0, field.y + 2.0, 0))
            assertEquals("v0", editor.panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().single { it.selected }.optionId)
            val reopened = editor.store.open(editor.scope, editor.kind)
            assertEquals(before.variantId, reopened.moduleViews.single().variantId)
            assertEquals(before.size, reopened.moduleViews.single().size)
            reopened.close()
            assertTrue(editor.panel.keyPressed(GLFW_KEY_ESCAPE, 0, 0))
            editor.saveAllowed = true
            editor.choose(flexible[1])
            assertEquals("v1", editor.view().variantId)
        }
    }

    @Test fun `module dimensions and step controls edit layout grid units while persisted geometry stays pixels`() {
        editor(LayoutKind.BACKPACK, flexible.take(1)).use { editor ->
            val width = editor.width()
            assertEquals("4", width.value)
            assertEquals(NumericSpec(4.0, 18.0, 1.0, true), width.spec)
            val plus = editor.panel.inPlaceWidgets.filterIsInstance<Button>().single { it.y == width.y && it.message.string == "+" }
            assertEquals(Component.translatable("screen.latticeui.inplace.step", width.message, "+1",
                Component.translatable("screen.latticeui.inplace.grid_unit")), editor.panel.inPlaceTooltip(plus.x + 1.0, plus.y + 1.0))
            assertTrue(withNativeWidgetAudio { editor.panel.mouseClicked(plus.x + 1.0, plus.y + 1.0, 0) })
            assertTrue(editor.panel.mouseReleased(plus.x + 1.0, plus.y + 1.0, 0))
            assertEquals(ModuleSize(45, 36), editor.view().size)
            width.value = "6.5"; width.setFocused(true)
            assertTrue(editor.panel.keyPressed(GLFW_KEY_ENTER, 0, 0))
            assertEquals(ModuleSize(54, 36), editor.view().size, "grid-unit ties normalize down before converting to GUI pixels")
            val reopened = editor.store.open(editor.scope, editor.kind)
            assertEquals(ModuleSize(54, 36), reopened.moduleViews.single().size)
            reopened.close()
        }
    }

    @Test fun `arrangement labels follow committed size and real switch candidates without freezing at row creation`() {
        val fixed = DisplayVariant("fixed", "test.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))
        editor(LayoutKind.BACKPACK, flexible.take(2) + fixed).use { editor ->
            fun label(name: String, width: Int, height: Int) = Component.translatable("screen.latticeui.inplace.variant_size",
                Component.translatable(name), width, height)
            fun owner() = editor.panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first()
            fun open() {
                val widget = owner()
                assertTrue(withNativeWidgetAudio { editor.panel.mouseClicked(widget.x + 1.0, widget.y + 1.0, 0) })
                assertTrue(editor.panel.mouseReleased(widget.x + 1.0, widget.y + 1.0, 0))
            }
            assertEquals(label("test.v0", 4, 4), owner().message)
            val originalWidth = editor.width()
            assertTrue(editor.layout.resizeModule(editor.id, 72, 54))
            assertTrue(editor.store.saveEdit(editor.layout))
            editor.rebuild()
            assertSame(originalWidth, editor.width(), "constraints and target did not change, so labels must refresh on retained rows")
            assertEquals(label("test.v0", 8, 6), owner().message)
            originalWidth.value = "17"
            editor.rebuild()
            assertEquals(label("test.v0", 8, 6), owner().message, "an unsubmitted numeric draft is not the module size")
            open()
            val options = editor.panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>()
            assertTrue(options.any { it.message == label("test.v0", 8, 6) && it.selected })
            assertTrue(options.any { it.message == label("test.v1", 7, 5) })
            assertTrue(options.any { it.message == label("test.fixed", 4, 4) })
            assertTrue(editor.panel.keyPressed(GLFW_KEY_DOWN, 0, 0))
            assertTrue(editor.panel.keyPressed(GLFW_KEY_ENTER, 0, 0))
            editor.rebuild()
            assertEquals("v1", editor.view().variantId)
            assertEquals(ModuleSize(63, 45), editor.view().size)
            assertEquals(label("test.v1", 7, 5), owner().message)
            val reopened = editor.store.open(editor.scope, editor.kind)
            assertEquals(editor.view().size, reopened.moduleViews.single().size)
            reopened.close()
        }
    }

    @Test fun `module range and boundary hints keep the layout grid unit`() {
        editor(LayoutKind.SHARED_OVERLAY, flexible.take(1)).use { editor ->
            val width = editor.width()
            assertEquals(Component.translatable("latticeui.configuration.defaults.size_range", 4, 18, 4, 18, 1, 1),
                editor.panel.inPlaceTooltip(width.x + 1.0, width.y + 1.0))
            width.value = "18"
            assertTrue(width.confirm()); editor.rebuild()
            val plus = editor.panel.inPlaceWidgets.filterIsInstance<Button>().single { it.y == width.y && it.message.string == "+" }
            assertFalse(plus.active)
            assertEquals(Component.translatable("screen.latticeui.inplace.step", width.message, "+1",
                Component.translatable("screen.latticeui.inplace.grid_boundary")), editor.panel.inPlaceTooltip(plus.x + 1.0, plus.y + 1.0))
        }
    }

    @TestFactory fun `four arrangements retain size fields and changing the same target retires old constraint widgets without saving drafts`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val fixed = DisplayVariant("fixed", "test.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))
            editor(kind, flexible + fixed).use { editor ->
                for (variant in flexible) {
                    if (variant.id != "v0") editor.choose(variant)
                    assertEquals(2, editor.panel.inPlaceNumberFields.size, "A multi-variant Resizable module must keep both size fields")
                    val rule = variant.footprint as FootprintSpec.Resizable
                    val width = editor.width()
                    assertEquals(rule.minimum.widthUnits.toDouble(), width.spec.minimum)
                    assertEquals(rule.maximum.widthUnits.toDouble(), width.spec.maximum)
                    assertEquals(rule.step.widthUnits.toDouble(), width.spec.step)
                    width.value = (editor.view().size.width / 9 + rule.step.widthUnits).toString()
                    assertTrue(width.confirm())
                    assertEquals(variant.id, editor.view().variantId)
                }
                val old = editor.width()
                old.value = "999"; old.setFocused(true)
                assertTrue(editor.layout.setVariant(editor.id, "v0")) // Same live target, external edit boundary.
                editor.rebuild()
                assertNotSame(old, editor.width())
                assertFalse(old.visible)
                assertFalse(old.confirm(), "A detached constraint widget cannot save its old draft")
                assertEquals("v0", editor.view().variantId)
                assertTrue(editor.store.saveEdit(editor.layout))
                val before = editor.view()
                editor.saveAllowed = false
                editor.width().value = (before.size.width / 9 + 1).toString()
                assertFalse(editor.width().confirm())
                assertEquals(before.size, editor.view().size)
                val restored = editor.store.open(editor.scope, kind)
                assertEquals(before.size, restored.moduleViews.single().size)
                assertEquals(before.variantId, restored.moduleViews.single().variantId)
                restored.close()
                editor.saveAllowed = true
                editor.choose(fixed)
                assertTrue(editor.panel.inPlaceNumberFields.isEmpty(), "Fixed arrangements have no meaningless width/height fields")
                assertEquals(editor.id, editor.panel.gridReferenceInstanceId)
            }
        } }

    @TestFactory fun `a single resizable arrangement exposes size without a redundant arrangement dropdown`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            editor(kind, flexible.take(1)).use { editor ->
                assertEquals(2, editor.panel.inPlaceNumberFields.size)
                val choices = editor.panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>()
                assertEquals(1, choices.size, "Only Anchor remains when there is one arrangement")
                assertTrue(editor.panel.inPlaceWidgets.none { it is ModuleTitleSwitch })
            }
        } }

    @Test fun `hover title is a direct switch and a failed save retains the old setting`() {
        editor(LayoutKind.BACKPACK, flexible.take(1), supportsHoverTitle = true).use { editor ->
            val content = editor.view().contentBounds
            val key = "screen.latticeui.inplace.title_display"
            for (language in listOf("en_us", "zh_cn")) {
                val translations = requireNotNull(javaClass.getResourceAsStream("/assets/latticeui/lang/$language.json"))
                    .bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
                assertFalse(translations.get(key)?.asString.isNullOrBlank(), "$language is missing $key")
            }
            assertEquals(1, editor.panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().size,
                "Anchor is the only dropdown for this single-variant module")
            fun switch() = editor.panel.inPlaceWidgets.filterIsInstance<ModuleTitleSwitch>().single()
            fun clickSwitch() {
                val widget = switch()
                val x = widget.x + widget.width / 2.0
                val y = widget.y + widget.height / 2.0
                assertTrue(withNativeWidgetAudio { editor.panel.mouseClicked(x, y, 0) })
                assertTrue(editor.panel.mouseReleased(x, y, 0))
                assertNull(editor.panel.popupPointerBounds)
            }
            clickSwitch()
            assertTrue(switch().hoverEnabled)
            assertEquals(ModuleTitleDisplay.ON_HOVER, editor.view().titleDisplay)
            assertEquals(content, editor.view().contentBounds)
            editor.saveAllowed = false
            clickSwitch()
            assertTrue(switch().hoverEnabled)
            assertEquals(ModuleTitleDisplay.ON_HOVER, editor.view().titleDisplay)
            assertEquals(Component.translatable("screen.latticeui.inplace.save_failed"), editor.panel.inPlaceStatus)
            val reopened = editor.store.open(editor.scope, editor.kind)
            assertEquals(ModuleTitleDisplay.ON_HOVER, reopened.moduleViews.single().titleDisplay)
            reopened.close()
            editor.saveAllowed = true
            switch().setFocused(true)
            val scan = 57
            try {
                withNativeWidgetAudio {
                    assertTrue(editor.panel.routeKey(GLFW_KEY_SPACE, scan, 0, closeKey = false))
                    assertEquals(ModuleTitleDisplay.ALWAYS, editor.view().titleDisplay)
                    switch().setFocused(true)
                    assertTrue(editor.panel.routeKey(GLFW_KEY_SPACE, scan, 0, closeKey = false))
                    assertFalse(switch().hoverEnabled, "a repeat must not switch back after the panel rebuilds")
                    assertEquals(content, editor.view().contentBounds)
                }
            } finally {
                NativeScreenLifecycle.rawKey(GLFW_KEY_SPACE, scan, GLFW_RELEASE)
            }
        }
    }

    private inner class Editor(val kind: LayoutKind, variants: List<DisplayVariant>, supportsHoverTitle: Boolean) : AutoCloseable {
        val definitions = ModuleRegistry.Builder(includeBuiltIns = false).apply {
            register(ModuleDefinition("test:panel", "test.panel", LayoutKind.entries.toSet(), InstancePolicy.SINGLE, variants,
                supportsHoverTitle = supportsHoverTitle))
        }.freeze()
        val store = LayoutStore(root.resolve("${kind.fileId}-${variants.size}-$supportsHoverTitle"), registry = definitions)
        val scope = LayoutEnvironment.singleplayer(root.resolve("world"))
        val layout = store.open(scope, kind).also { it.resize(1400, 900) }
        val id = requireNotNull(layout.addModule(definitions.types.single())).instanceId
        var saveAllowed = true
        val panel = ManagementPanel(layout, {}, {}, inputFont = ::nativeTestFont,
            saveLayoutEdit = { saveAllowed && store.saveEdit(layout) })
        init {
            withNativeWidgetAudio { Unit }
            assertTrue(store.saveEdit(layout))
            panel.syncGeometry(1400, 900)
            panel.openModuleProperties(projectModuleTitle(layout.visibleModuleViews, id, 1400, 900))
            rebuild()
        }
        fun view() = layout.moduleViews.single()
        fun rebuild() = panel.rebuild(1400, 900) { it }
        fun width() = panel.inPlaceNumberFields.single { it.message == Component.translatable("screen.latticeui.inplace.width") }
        fun choose(variant: DisplayVariant) { chooseInPlace(panel, Component.translatable(variant.titleTranslationKey)); rebuild() }
        override fun close() { panel.close(); layout.close() }
    }
    private fun editor(kind: LayoutKind, variants: List<DisplayVariant>, supportsHoverTitle: Boolean = false) =
        Editor(kind, variants, supportsHoverTitle)
}

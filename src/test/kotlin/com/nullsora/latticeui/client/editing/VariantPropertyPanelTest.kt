package com.nullsora.latticeui.client.editing
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.client.support.chooseInPlace
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.*
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class VariantPropertyPanelTest {
    @TempDir lateinit var root: Path
    private val flexible = (0..3).map { index -> DisplayVariant("v$index", "test.v$index", FootprintSpec.Resizable(
        ModuleGridSize(4 + index, 4 + index), ModuleGridSize(18 + index, 18 + index), ModuleGridSize(1 + index, 1 + index), ModuleGridSize(4 + index, 4 + index))) }

    @TestFactory fun `four arrangements retain size fields and changing the same target retires old constraint widgets without saving drafts`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val fixed = DisplayVariant("fixed", "test.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))
            editor(kind, flexible + fixed).use { editor ->
                for (variant in flexible) {
                    if (variant.id != "v0") editor.choose(variant)
                    assertEquals(2, editor.panel.inPlaceNumberFields.size, "A multi-variant Resizable module must keep both size fields")
                    val rule = variant.footprint as FootprintSpec.Resizable
                    val width = editor.width()
                    assertEquals(rule.minimum.toPixels().width.toDouble(), width.spec.minimum)
                    assertEquals(rule.maximum.toPixels().width.toDouble(), width.spec.maximum)
                    assertEquals(rule.step.toPixels().width.toDouble(), width.spec.step)
                    width.value = (editor.view().size.width + rule.step.toPixels().width).toString()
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
                editor.width().value = (before.size.width + 9).toString()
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
                val choices = editor.panel.inPlaceWidgets.filterIsInstance<Button>().filter { it.message.string.endsWith(" ▾") }
                assertEquals(1, choices.size, "Only Anchor remains when there is one arrangement")
            }
        } }

    private inner class Editor(val kind: LayoutKind, variants: List<DisplayVariant>) : AutoCloseable {
        val definitions = ModuleRegistry.Builder(includeBuiltIns = false).apply {
            register(ModuleDefinition("test:panel", "test.panel", LayoutKind.entries.toSet(), InstancePolicy.SINGLE, variants))
        }.freeze()
        val store = LayoutStore(root.resolve("${kind.fileId}-${variants.size}"), registry = definitions)
        val scope = LayoutEnvironment.singleplayer(root.resolve("world"))
        val layout = store.open(scope, kind).also { it.resize(1400, 900); it.setMode(LayoutMode.EDIT) }
        val id = requireNotNull(layout.addModule(definitions.types.single())).instanceId
        var saveAllowed = true
        val panel = ManagementPanel(layout, {}, {}, inputFont = ::nativeTestFont,
            saveLayoutEdit = { saveAllowed && store.saveEdit(layout) })
        init {
            withNativeWidgetAudio { Unit }
            assertTrue(store.saveEdit(layout))
            panel.syncGeometry(1400, 900)
            val bounds = requireNotNull(view().displayBounds)
            assertTrue(panel.mouseClicked(bounds.left + 2, bounds.top + 2, 0))
            assertTrue(panel.mouseReleased(bounds.left + 2, bounds.top + 2, 0))
            rebuild()
        }
        fun view() = layout.moduleViews.single()
        fun rebuild() = panel.rebuild(1400, 900) { it }
        fun width() = panel.inPlaceNumberFields.single { it.message == Component.translatable("screen.latticeui.inplace.width") }
        fun choose(variant: DisplayVariant) { chooseInPlace(panel, Component.translatable(variant.titleTranslationKey)); rebuild() }
        override fun close() { panel.close(); layout.close() }
    }
    private fun editor(kind: LayoutKind, variants: List<DisplayVariant>) = Editor(kind, variants)
}

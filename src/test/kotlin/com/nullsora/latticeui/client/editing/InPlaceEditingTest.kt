package com.nullsora.latticeui.client.editing
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.client.storage.protection.ScreenProtectionStore
import com.nullsora.latticeui.protection.ScreenProtectionKey
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.client.interaction.*
import com.nullsora.latticeui.client.rendering.ModuleTitleSwitch
import com.nullsora.latticeui.api.LayoutKind

import com.nullsora.latticeui.client.support.chooseInPlace
import com.nullsora.latticeui.client.support.matchesInPlaceOption
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.openModuleProperties
import com.nullsora.latticeui.client.support.projectModuleTitle
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW.*
import java.nio.file.Path
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.channels.FileChannel

class InPlaceEditingTest {
    @TempDir lateinit var root: Path

    private fun openProperties(panel: ManagementPanel, layout: LayoutSession, width: Int, height: Int) {
        panel.syncGeometry(width, height)
        panel.openModuleProperties(projectModuleTitle(layout.visibleModuleViews, layout.visibleModuleViews.single().instanceId, width, height))
        panel.rebuild(width, height) { it }
    }

    @Test fun `focused module controls can repeat until the editor dismisses their held keys`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS)).also { it.resize(801, 601) }
        val panel = ManagementPanel(layout, {}, {})
        val key = GLFW_KEY_DOWN
        val scan = 80
        try {
            openProperties(panel, layout, 801, 601)
            click(panel, panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first())
            repeat(2) { assertTrue(panel.routeKey(key, scan, 0, closeKey = false)) }
            assertTrue(panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().any { it.candidate })
            assertFalse(ClientModuleInputRetirement.isRetiredKey(key, scan))
            assertTrue(panel.releaseKey(key, scan))
            assertTrue(panel.routeKey(key, scan, 0, closeKey = false))
            assertTrue(panel.mouseClicked(0.0, 0.0, 2))
            assertTrue(panel.mouseReleased(0.0, 0.0, 2))
            assertEquals(LayoutMode.USE, layout.mode)
            assertTrue(panel.routeKey(key, scan, 0, closeKey = false))
            assertTrue(ClientModuleInputRetirement.consumeKeyRelease(key, scan))
            assertFalse(panel.routeKey(key, scan, 0, closeKey = false))
        } finally {
            panel.close()
            layout.close()
            ClientModuleInputRetirement.clear()
        }
    }

    @Test fun `keyboard candidate has native narration priority independent of the committed marker and Tab leaves without saving`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS)).also {
            it.resize(801, 601)
        }
        val panel = ManagementPanel(layout, {}, {})
        openProperties(panel, layout, 801, 601)
        val before = layout.moduleViews.single().variantId
        assertTrue(panel.keyPressed(GLFW_KEY_TAB, 0, 0))
        assertTrue(withNativeWidgetAudio { panel.keyPressed(GLFW_KEY_ENTER, 0, 0) })
        val committed = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().single { it.selected }
        assertTrue(panel.keyPressed(GLFW_KEY_DOWN, 0, 0))
        val candidate = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().single { it.candidate }
        assertFalse(candidate.selected)
        assertEquals(before, layout.moduleViews.single().variantId)
        assertFalse(committed.visible, "navigation retires old native item callbacks")
        assertEquals(net.minecraft.client.gui.narration.NarratableEntry.NarrationPriority.FOCUSED, candidate.narrationPriority())
        val nativeSelection = net.minecraft.client.gui.screens.Screen.findNarratableWidget(listOf(panel.inPlaceNarration), null)
        assertSame(panel.inPlaceNarration, requireNotNull(nativeSelection).entry)
        val proxy = panel.inPlaceNarration
        assertFalse(proxy.mouseClicked(0.0, 0.0, 0))
        assertFalse(proxy.mouseReleased(0.0, 0.0, 0))
        assertFalse(proxy.mouseDragged(0.0, 0.0, 0, 1.0, 1.0))
        assertFalse(proxy.keyPressed(GLFW_KEY_ENTER, 0, 0))
        assertFalse(proxy.charTyped('e', 0))
        assertNull(proxy.nextFocusPath(net.minecraft.client.gui.navigation.FocusNavigationEvent.TabNavigation(true)),
            "Native registration supplies narration only, not a second focus or input owner")
        val narration = net.minecraft.client.gui.narration.ScreenNarrationCollector()
        narration.update { panel.inPlaceNarration.updateNarration(it) }
        assertTrue(narration.collectNarrationText(true).contains(candidate.message.string), "native narration must read the full candidate, not the clipped draw text")
        assertTrue(panel.keyPressed(GLFW_KEY_TAB, 0, 0))
        assertNull(panel.popupPointerBounds)
        assertEquals(before, layout.moduleViews.single().variantId)
        assertTrue(panel.inPlaceWidgets.filterIsInstance<ModuleTitleSwitch>().single().isFocused)
        assertTrue(panel.keyPressed(GLFW_KEY_TAB, 0, GLFW_MOD_SHIFT))
        assertTrue(panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first().isFocused)
        panel.close()
        assertEquals(net.minecraft.client.gui.narration.NarratableEntry.NarrationPriority.NONE, proxy.narrationPriority())
        val retiredNarration = net.minecraft.client.gui.narration.ScreenNarrationCollector()
        retiredNarration.update { proxy.updateNarration(it) }
        assertEquals("", retiredNarration.collectNarrationText(true))
    }

    @Test fun `dropdown measures the live native labels and exposes full clipped text through its owning panel tooltip`() {
        val font = nativeTestFont()
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS)).also {
            it.resize(801, 601)
        }
        val panel = ManagementPanel(layout, {}, {}, inputFont = { font })
        openProperties(panel, layout, 801, 601)
        val owner = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().last()
        assertEquals(owner.message, panel.inPlaceTooltip(owner.x + 2.0, owner.y + 2.0))
        assertTrue(owner.displayText.string.endsWith("…"))
        assertEquals(owner.x + 5, owner.textLeft, "closed label is left aligned, independently of its arrow")
        click(panel, owner)
        val popup = requireNotNull(panel.popupPointerBounds)
        val longest = LayoutAnchor.entries.maxOf { font.width(Component.translatable(it.translationKey)) }
        assertTrue(popup.width >= longest + 20, "width must follow real font metrics, not a fixed 150px list: $popup, text=$longest")
        assertTrue(popup.right <= 801 && popup.left >= 0)
        val item = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().first()
        assertNull(panel.inPlaceTooltip(item.x + 2.0, item.y + 2.0), "a fitting label does not need a redundant tooltip")
    }

    @Test fun `live dropdown labels remeasure retained widgets and tiny popups remain bounded with complete clipped tooltips`() {
        val font = nativeTestFont()
        var label = Component.literal("A long arrangement name that cannot fit inside a narrow viewport")
        val dropdown = InPlaceDropdown({ listOf("a" to label, "b" to Component.literal("Other")) }, { "a" }, { true }, { font }) { EditResult.INVALID }
        val owner = dropdown.bind(95, 30, 70, 175, 58, true)
        assertTrue(withNativeWidgetAudio { owner.mouseClicked(owner.x + 2.0, owner.y + 2.0, 0) })
        val popup = requireNotNull(dropdown.popupBounds)
        assertEquals(175.0, popup.width)
        assertTrue(popup.bottom <= owner.y, "not enough space below must open above")
        val row = dropdown.widgets.filterIsInstance<InPlaceDropdown.Item>().first()
        assertTrue(row.displayText.string.endsWith("…"))
        assertEquals(label, dropdown.tooltip(row.x + 2.0, row.y + 2.0))
        label = Component.literal("Short")
        assertSame(owner, dropdown.bind(95, 30, 70, 175, 58, true))
        assertEquals(label, owner.message)
        assertTrue(requireNotNull(dropdown.popupBounds).width < popup.width, "an open list must not freeze old label metrics")
        assertNull(dropdown.tooltip(dropdown.popupBounds!!.left + 12, dropdown.popupBounds!!.top + 2))
        for ((width, height) in listOf(8 to 10, 3 to 3, 70 to 17, 175 to 58)) {
            val field = dropdown.bind(0, 0, width, width, height, true)
            assertTrue(withNativeWidgetAudio { field.mouseClicked(1.0, 1.0, 0) })
            val bounds = requireNotNull(dropdown.popupBounds)
            assertTrue(bounds.left >= 0 && bounds.top >= 0 && bounds.right <= width && bounds.bottom <= height, "$width x $height: $bounds")
            dropdown.widgets.filterIsInstance<InPlaceDropdown.Item>().forEach {
                assertTrue(it.x >= bounds.left && it.y >= bounds.top && it.x + it.width <= bounds.right && it.y + it.height <= bounds.bottom)
            }
            dropdown.hide()
            assertFalse(withNativeWidgetAudio { field.mouseClicked(1.0, 1.0, 0) })
        }
    }

    @Test fun `compact popup keeps six contiguous sixteen pixel anchor rows and scrolls in the original order`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS)).also {
            it.resize(801, 601)
        }
        val panel = ManagementPanel(layout, {}, {}, inputFont = ::nativeTestFont)
        openProperties(panel, layout, 801, 601)
        click(panel, panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().last())
        val popup = requireNotNull(panel.popupPointerBounds)
        fun rows() = panel.inPlaceWidgets.filter { it.visible && it.height <= 20 &&
            it.x >= popup.left && it.x + it.width <= popup.right && it.y >= popup.top && it.y + it.height <= popup.bottom }
        assertEquals(6, rows().size)
        assertTrue(rows().all { it.height == 16 })
        rows().zipWithNext().forEach { (a, b) -> assertEquals(a.y + 16, b.y) }
        repeat(10) { assertTrue(panel.mouseScrolled(popup.left + 2, popup.top + 2, -1.0)) }
        assertEquals(LayoutAnchor.entries.takeLast(6).map { Component.translatable(it.translationKey) }, rows().map { it.message })
        click(panel, rows().last())
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, layout.moduleViews.single().anchor)
    }

    private fun click(panel: ManagementPanel, widget: AbstractWidget) {
        assertTrue(widget.visible && widget.active)
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(widget.x + 2.0, widget.y + 2.0, 0) })
        assertTrue(panel.mouseReleased(widget.x + 2.0, widget.y + 2.0, 0))
    }

    private inner class ProtectionEditor(
        val width: Int = 801,
        val height: Int = 601,
        val body: UiRect = UiRect(312.5, 217.5, 176.0, 166.0),
        val relative: UiRect = UiRect(0.25, 0.5, 176.5, 166.25),
        managementVisible: Boolean = true,
        directory: Path = root,
        synchronousRebuild: Boolean = false,
        afterSave: (ProtectionEditor) -> Unit = {},
    ) {
        val store = ScreenProtectionStore(directory)
        val scope = LayoutEnvironment.multiplayer("inplace.example")
        val key = ScreenProtectionKey("test.Screen", "test.Menu")
        val settings = store.open(scope, key).also {
            it.updateGeometry(body, emptyMap())
            assertTrue(it.update("body", relative))
        }
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(width, height) }
        val panel = ManagementPanel(layout, { if (synchronousRebuild) rebuild() }, {}, protection = settings,
            inputFont = ::nativeTestFont, protectionChanged = {
                if (synchronousRebuild) protectionSaved()
                afterSave(this)
            })
        val managementButtons = mutableListOf<Button>()
        val file get() = store.path(scope, key)
        init {
            withNativeWidgetAudio { Unit }
            panel.syncGeometry(width, height)
            panel.openProtection()
            panel.toggleOpen()
            rebuild()
            // The actual target click/release, not a private field callback.
            val target = requireNotNull(settings.regions.single().bounds)
            val x = target.left.coerceAtLeast(0.0) + 2
            val y = target.top.coerceAtLeast(0.0) + 2
            assertTrue(panel.mouseClicked(x, y, 0))
            assertTrue(panel.mouseReleased(x, y, 0))
            if (managementVisible) panel.toggleOpen()
            rebuild()
        }
        fun rebuild() { managementButtons.clear(); panel.rebuild(width, height) { it.also(managementButtons::add) } }
        private fun protectionSaved() {
            panel.cancelInput()
            layout.setProtectedRegions(settings.effectiveRegions)
            panel.syncGeometry(body, emptyMap(), width, height)
            rebuild()
        }
        fun field(key: String) = panel.inPlaceNumberFields.single { it.message == Component.translatable("screen.latticeui.inplace.$key") }
        fun focus(key: String) {
            repeat(5) {
                if (field(key).isFocused) return
                assertTrue(panel.keyPressed(GLFW_KEY_TAB, 0, 0))
            }
            error("Visible native field was not keyboard reachable")
        }
        fun type(key: String, value: String): NumericEditBox {
            val box = field(key)
            focus(key)
            box.moveCursorToEnd(false); box.setHighlightPos(0)
            value.forEach { assertTrue(panel.charTyped(it, 0)) }
            return box
        }
        fun enter() { assertTrue(panel.keyPressed(GLFW_KEY_ENTER, 0, 0)) }
    }

    @Test fun `save status adds only one short row while repositioning preserves the native draft without an implicit retry`() {
        val editor = ProtectionEditor(managementVisible = false)
        val initial = requireNotNull(editor.panel.inPlacePointerBounds)
        assertEquals(111.0, initial.height)
        val bytes = Files.readAllBytes(editor.file)
        val box = editor.type("width", "187.25")
        FileChannel.open(editor.file.resolveSibling("${editor.file.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { editor.enter() }
        }
        assertEquals(initial.width, editor.panel.inPlacePointerBounds!!.width)
        assertEquals(123.0, editor.panel.inPlacePointerBounds!!.height)
        assertEquals(Component.translatable("screen.latticeui.inplace.save_failed"), editor.panel.inPlaceStatus)
        assertEquals("187.25", box.value)
        assertFalse(box.isFocused)
        assertEquals(EditFeedback.ERROR, box.feedback)
        assertEquals(EditResult.SAVE_FAILED, box.failure)
        repeat(3) { editor.rebuild() }
        assertEquals(editor.relative.width, editor.settings.regions.single().relativeBounds!!.width)
        assertArrayEquals(bytes, Files.readAllBytes(editor.file))
        editor.focus("width"); editor.enter()
        assertEquals(187.25, editor.settings.regions.single().relativeBounds!!.width)
        assertEquals(111.0, editor.panel.inPlacePointerBounds!!.height)
        assertNull(editor.panel.inPlaceStatus)
        val plus = editor.panel.inPlaceWidgets.filterIsInstance<Button>().single { it.y == box.y && it.message == Component.literal("+") }
        click(editor.panel, plus)
        assertEquals(188.25, editor.settings.regions.single().relativeBounds!!.width)
        editor.type("width", "4096"); editor.enter()
        assertFalse(editor.panel.inPlaceWidgets.filterIsInstance<Button>().single { it.y == box.y && it.message == Component.literal("+") }.active)
    }

    @Test fun `a visible step confirms a draft and applies its delta across synchronous host geometry and widget rebuilds`() {
        val editor = ProtectionEditor(managementVisible = false, synchronousRebuild = true)
        val field = editor.type("width", "187.25")
        val step = editor.panel.inPlaceWidgets.filterIsInstance<Button>().single { it.y == field.y && it.message == Component.literal("+") }
        click(editor.panel, step)
        assertFalse(step.visible, "the old widget was genuinely retired by synchronous host rebuilding")
        assertEquals(188.25, editor.settings.regions.single().relativeBounds!!.width)
        assertEquals("188.25", editor.field("width").value)
        assertEquals(188.25, editor.store.open(editor.scope, editor.key).also {
            it.updateGeometry(editor.body, emptyMap())
        }.regions.single().relativeBounds!!.width)
        assertFalse(editor.panel.mouseReleased(step.x + 2.0, step.y + 2.0, 0))
    }

    @Test fun `a failed blur does not hide the error behind a step and the same visible field can explicitly retry`() {
        val editor = ProtectionEditor(managementVisible = false, synchronousRebuild = true)
        val bytes = Files.readAllBytes(editor.file)
        val field = editor.type("width", "187.25")
        fun step() = editor.panel.inPlaceWidgets.filterIsInstance<Button>().single { it.y == field.y && it.message == Component.literal("+") }
        FileChannel.open(editor.file.resolveSibling("${editor.file.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { click(editor.panel, step()) }
        }
        assertEquals(editor.relative.width, editor.settings.regions.single().relativeBounds!!.width)
        assertArrayEquals(bytes, Files.readAllBytes(editor.file))
        assertEquals(EditFeedback.ERROR, field.feedback)
        assertEquals("187.25", field.value)
        editor.focus("width")
        click(editor.panel, step())
        assertEquals(188.25, editor.settings.regions.single().relativeBounds!!.width)
    }

    @Test fun `a target retired during blur cannot receive the remembered step after the host callback`() {
        val editor = ProtectionEditor(managementVisible = false, synchronousRebuild = true, afterSave = { it.panel.close() })
        val field = editor.type("width", "187.25")
        val step = editor.panel.inPlaceWidgets.filterIsInstance<Button>().single { it.y == field.y && it.message == Component.literal("+") }
        val x = step.x + 2.0
        val y = step.y + 2.0
        assertTrue(withNativeWidgetAudio { editor.panel.mouseClicked(x, y, 0) })
        assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0), "host close transfers the matching release to the global fence")
        assertFalse(ClientModuleInputRetirement.consumeMouseRelease(0), "the release is consumed only once")
        assertFalse(editor.panel.mouseReleased(x, y, 0), "the old panel no longer owns the retired press")
        assertEquals(187.25, editor.settings.regions.single().relativeBounds!!.width)
        assertNull(editor.panel.inPlacePointerBounds)
        assertFalse(field.visible || field.isFocused)
        assertFalse(step.visible || step.isFocused)
        assertFalse(editor.panel.charTyped('1', 0))
    }

    @Test fun `resize retires module properties and a reopened anchor dropdown uses the new viewport`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS)).also {
            it.resize(801, 601); it.setMode(LayoutMode.EDIT)
        }
        val id = layout.visibleModuleViews.single().instanceId
        if (layout.moduleViews.single().anchor != LayoutAnchor.TOP_LEFT) assertTrue(layout.setAnchor(id, LayoutAnchor.TOP_LEFT))
        assertTrue(layout.setVariant(id, "compact"))
        val original = requireNotNull(layout.visibleModuleViews.single().displayBounds)
        assertTrue(layout.mouseClicked(original.left + 2, original.top + 2, 0))
        assertTrue(layout.mouseDragged(101.0, 101.0, 0))
        assertTrue(layout.mouseReleased(101.0, 101.0, 0))
        layout.setMode(LayoutMode.USE)
        val panel = ManagementPanel(layout, {}, {})
        openProperties(panel, layout, 801, 601)
        fun owner() = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().last { it.visible }
        val oldOwner = owner()
        click(panel, oldOwner)
        val oldItems = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().filter { it.visible }
        assertNotNull(panel.popupPointerBounds)
        layout.resize(801, 240)
        panel.syncGeometry(801, 240)
        panel.rebuild(801, 240) { it }
        assertNull(panel.popupPointerBounds)
        assertFalse(panel.modulePanelOpen)
        assertEquals(LayoutMode.USE, layout.mode)
        assertFalse(oldOwner.visible || oldOwner.isFocused)
        assertTrue(oldItems.none { it.visible || it.isFocused })
        openProperties(panel, layout, 801, 240)
        assertEquals(oldOwner.x to oldOwner.y, owner().let { it.x to it.y }, "the resize must exercise unchanged owner geometry")
        click(panel, owner())
        val popup = requireNotNull(panel.popupPointerBounds)
        assertTrue(popup.top >= 0 && popup.bottom <= 240, "the reopened list must use the latest viewport height: $popup")
        val firstItems = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().filter { it.visible }
        assertTrue(firstItems.size in 1..6, "the nine anchors must scroll rather than leave the viewport")
        repeat(10) { panel.mouseScrolled(popup.left + 2, popup.top + 2, -1.0) }
        val last = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().single {
            it.visible && matchesInPlaceOption(it.message, Component.translatable(LayoutAnchor.BOTTOM_RIGHT.translationKey))
        }
        click(panel, last)
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, layout.moduleViews.single().anchor)
    }

    @Test fun `visible protection return footer cancels a focused draft without saving and reopening starts from committed text`() {
        val editor = ProtectionEditor()
        val before = Files.readAllBytes(editor.file)
        val live = editor.settings.regions.single().relativeBounds
        val oldBox = editor.type("width", "192.75")
        click(editor.panel, editor.managementButtons.single { it.message == Component.translatable("screen.latticeui.manage.back") })
        assertEquals(live, editor.settings.regions.single().relativeBounds)
        assertArrayEquals(before, Files.readAllBytes(editor.file))
        assertFalse(oldBox.visible || oldBox.isFocused)
        assertFalse(editor.panel.charTyped('2', 0))
        editor.panel.openProtection(); editor.panel.toggleOpen(); editor.rebuild()
        editor.panel.mouseClicked(350.0, 250.0, 0); editor.panel.mouseReleased(350.0, 250.0, 0)
        assertEquals("176.5", editor.field("width").value)
    }

    @Test fun `a real ordinary management background click confirms the focused native draft to live and file`() {
        val editor = ProtectionEditor()
        editor.type("height", "188.75")
        val management = requireNotNull(editor.panel.pointerBounds)
        assertTrue(editor.panel.mouseClicked(management.left + 1, management.top + 1, 0))
        assertTrue(editor.panel.mouseReleased(management.left + 1, management.top + 1, 0))
        assertEquals(188.75, editor.settings.regions.single().relativeBounds!!.height)
        assertEquals(188.75, editor.store.open(editor.scope, editor.key).also {
            it.updateGeometry(editor.body, emptyMap())
        }.regions.single().relativeBounds!!.height)
    }

    @Test fun `a readable short viewport has a full native row and scrolling reaches every protection field`() {
        val editor = ProtectionEditor(170, 57, UiRect(75.5, 20.5, 18.0, 18.0), UiRect(0.0, 0.0, 18.0, 18.0), false)
        val bytes = Files.readAllBytes(editor.file)
        val seen = mutableSetOf<Component>()
        repeat(8) {
            val bounds = requireNotNull(editor.panel.inPlacePointerBounds)
            val visible = editor.panel.inPlaceNumberFields.filter { it.visible }
            assertTrue(visible.isNotEmpty(), "readable panel must not consist entirely of hidden fields")
            visible.forEach { field ->
                assertTrue(field.y >= bounds.top && field.y + field.height <= bounds.bottom)
                assertEquals(52, field.width, "minimum readable width must retain a usable native edit box")
                val steps = editor.panel.inPlaceWidgets.filterIsInstance<Button>().filter { it.visible && it.y == field.y }.sortedBy { it.x }
                assertEquals(4, steps.size)
                assertTrue(field.x + field.width < steps.first().x)
                assertTrue(steps.all { it.x >= bounds.left && it.x + it.width <= bounds.right && it.y + it.height <= bounds.bottom })
                steps.zipWithNext().forEach { (a, b) -> assertTrue(a.x + a.width < b.x) }
            }
            assertTrue(editor.panel.keyPressed(GLFW_KEY_TAB, 0, 0))
            val focused = visible.single { it.isFocused }
            focused.moveCursorToEnd(false); focused.setHighlightPos(0)
            "${focused.value}.0".forEach { assertTrue(editor.panel.charTyped(it, 0)) }
            editor.enter()
            seen += visible.map { it.message }
            assertTrue(editor.panel.mouseScrolled(bounds.left + 2, bounds.top + 2, -1.0))
        }
        assertEquals(setOf("x", "y", "width", "height").map { Component.translatable("screen.latticeui.inplace.$it") }.toSet(), seen)
        val bounds = requireNotNull(editor.panel.inPlacePointerBounds)
        repeat(8) { editor.panel.mouseScrolled(bounds.left + 2, bounds.top + 2, 1.0) }
        val coordinate = editor.type("x", "-999999.125")
        assertEquals("-999999.125", coordinate.value, "long legal coordinates use native horizontal text scrolling, not truncation")
        assertTrue(editor.panel.handleEscape())
        assertEquals("0", coordinate.value)
        assertEquals(editor.relative, editor.settings.regions.single().relativeBounds)
        assertArrayEquals(bytes, Files.readAllBytes(editor.file))
    }

    @Test fun `standalone native numeric Enter applies discrete specification with stable lower tie and exact boundaries`() {
        withNativeWidgetAudio { Unit }
        var committed = 18.0
        val box = NumericEditBox(nativeTestFont(), Component.literal("Width"), NumericSpec(18.0, 72.0, 9.0, true),
            { committed }, { true }, { committed = it; EditResult.SAVED })
        fun enter(text: String) {
            box.setFocused(true)
            box.moveCursorToEnd(false); box.setHighlightPos(0)
            text.forEach { assertTrue(box.charTyped(it, 0)) }
            assertTrue(box.keyPressed(GLFW_KEY_ENTER, 0, 0))
        }
        enter("22.5")
        assertEquals(18.0, committed)
        assertEquals(EditFeedback.NORMALIZED, box.feedback)
        enter("22.500001")
        assertEquals(27.0, committed)
        enter("9999")
        assertEquals(72.0, committed)
        enter("-1")
        assertEquals(18.0, committed)
        var minus = box.stepButton(-9.0, Component.literal("−"), 0, 30, 20)
        assertFalse(minus.active)
        assertFalse(withNativeWidgetAudio { minus.mouseClicked(1.0, 31.0, 0) })
        val plus = box.stepButton(9.0, Component.literal("+"), 22, 30, 20)
        assertTrue(withNativeWidgetAudio { plus.mouseClicked(23.0, 31.0, 0) })
        assertEquals(27.0, committed)
        minus = box.stepButton(-9.0, Component.literal("−"), 0, 30, 20)
        assertTrue(withNativeWidgetAudio { minus.mouseClicked(1.0, 31.0, 0) })
        assertEquals(18.0, committed)
        enter("72")
        assertFalse(box.stepButton(9.0, Component.literal("+"), 22, 30, 20).active)
    }

    @Test fun `visible management stably redirects an external panel and a tiny target falls back inward without growing`() {
        val target = UiRect(350.5, 100.5, 18.0, 18.0)
        val editor = ProtectionEditor(body = target, relative = UiRect(0.0, 0.0, 18.0, 18.0))
        val management = requireNotNull(editor.panel.pointerBounds)
        assertEquals(UiRect(169.5, 100.5, 178.0, 111.0), editor.panel.inPlacePointerBounds)
        assertFalse(requireNotNull(editor.panel.inPlacePointerBounds).intersects(management))
        editor.panel.toggleOpen(); editor.rebuild()
        assertEquals(UiRect(371.5, 100.5, 178.0, 111.0), editor.panel.inPlacePointerBounds)
        editor.panel.toggleOpen(); editor.rebuild()
        assertEquals(UiRect(169.5, 100.5, 178.0, 111.0), editor.panel.inPlacePointerBounds)

        // Neither 178px side nor 111px above/below fits this tiny target in the 250x201 viewport.
        val small = UiRect(170.5, 80.5, 18.0, 18.0)
        val fallback = ProtectionEditor(250, 201, small, UiRect(0.0, 0.0, 18.0, 18.0), false, root.resolve("fallback"))
        assertEquals(UiRect(10.5, 80.5, 178.0, 111.0), fallback.panel.inPlacePointerBounds)
        assertTrue(fallback.panel.inPlaceNumberFields.all { it.visible })
        assertEquals(small, fallback.settings.effectiveRegions.single())
        assertEquals("18", fallback.field("width").value)
    }

    @Test fun `module panel touches committed footprint on an odd viewport without including its decorative outset`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CRAFTING)).also {
            it.resize(801, 601)
        }
        val before = layout.moduleViews.single()
        val target = requireNotNull(before.committedBounds)
        val panel = ManagementPanel(layout, {}, {})
        openProperties(panel, layout, 801, 601)
        val placed = requireNotNull(panel.inPlacePointerBounds)
        assertTrue(placed.left == target.right || placed.right == target.left || placed.top == target.bottom || placed.bottom == target.top,
            "module properties touch the committed footprint, not a 3px decoration margin")
        assertFalse(placed.intersects(target))
        assertEquals(before, layout.moduleViews.single())
    }

    @Test fun `sub minimum viewport displays scale feedback instead of an apparently readable all hidden editor`() {
        for ((index, viewport) in listOf(175 to 56, 169 to 145).withIndex()) {
            val editor = ProtectionEditor(viewport.first, viewport.second, UiRect(70.5, 20.5, 18.0, 18.0),
                UiRect(0.0, 0.0, 18.0, 18.0), false, root.resolve("scale-$index"))
            assertEquals(Component.translatable("screen.latticeui.inplace.scale"), editor.panel.inPlaceStatus)
            assertTrue(editor.panel.inPlaceNumberFields.none { it.visible })
            assertTrue(editor.panel.inPlaceWidgets.none { it.visible })
            assertFalse(editor.panel.charTyped('1', 0))
            assertFalse(editor.panel.keyPressed(GLFW_KEY_TAB, 0, 0))
        }
    }

    @Test fun `native numeric characters preserve decimal baseline reject entire illegal paste and show red before normalization orange`() {
        val editor = ProtectionEditor()
        val before = Files.readAllBytes(editor.file)
        assertEquals("176.5", editor.field("width").value)
        assertArrayEquals(before, Files.readAllBytes(editor.file))
        val box = editor.type("width", "0")
        assertTrue(editor.panel.charTyped('e', 0))
        assertEquals("0", box.value)
        assertEquals(EditFeedback.ERROR, box.feedback)
        box.insertText("12\n3") // The same native insertion path used by EditBox paste.
        assertEquals("0", box.value)
        box.insertText("9".repeat(1000))
        assertEquals("0", box.value)
        editor.enter()
        assertEquals(1.0, editor.settings.regions.single().relativeBounds!!.width)
        assertEquals(EditFeedback.NORMALIZED, box.feedback)
        assertEquals(1.0, editor.store.open(editor.scope, editor.key).also {
            it.updateGeometry(UiRect(312.5, 217.5, 176.0, 166.0), emptyMap())
        }.regions.single().relativeBounds!!.width)
        editor.type("width", "18.25"); editor.enter()
        assertEquals(18.25, editor.settings.regions.single().relativeBounds!!.width)
        assertEquals(EditFeedback.NONE, box.feedback)
        editor.type("width", "-"); editor.enter()
        assertEquals("18.25", box.value)
        assertEquals(EditFeedback.ERROR, box.feedback)
    }

    @Test fun `ordinary blur commits but collapse resize and drag preserve drafts without committing and escape cancels one layer`() {
        val editor = ProtectionEditor()
        val box = editor.type("x", "12.75")
        assertTrue(editor.panel.keyPressed(GLFW_KEY_TAB, 0, 0))
        assertEquals(12.75, editor.settings.regions.single().relativeBounds!!.left)
        editor.type("x", "22.5")
        editor.panel.toggleOpen() // Hide management, not the logical protection tool.
        assertFalse(box.isFocused)
        assertEquals("22.5", box.value)
        assertEquals(12.75, editor.settings.regions.single().relativeBounds!!.left)
        editor.layout.resize(803, 603)
        editor.panel.syncGeometry(803, 603)
        editor.panel.rebuild(803, 603) { it }
        assertEquals("22.5", box.value)
        assertTrue(editor.panel.mouseClicked(350.0, 250.0, 0))
        assertTrue(editor.panel.mouseDragged(359.0, 254.0, 0))
        assertEquals(editor.relative.copy(left = 21.75, top = 4.5), editor.panel.ui.regionPreview)
        assertNull(editor.panel.inPlacePointerBounds, "an active protection drag temporarily hides properties without discarding drafts")
        assertFalse(editor.panel.charTyped('7', 0))
        assertTrue(editor.panel.handleEscape())
        assertTrue(editor.panel.mouseReleased(359.0, 254.0, 0))
        assertEquals("22.5", box.value)
        assertEquals(12.75, editor.settings.regions.single().relativeBounds!!.left)
        editor.focus("x")
        assertTrue(editor.panel.keyPressed(GLFW_KEY_E, 0, 0), "focused field owns a close key before its real character")
        assertTrue(editor.panel.handleEscape())
        assertEquals("12.75", box.value)
        assertNotNull(editor.panel.inPlacePointerBounds)
        assertTrue(editor.panel.handleEscape())
        assertNull(editor.panel.inPlacePointerBounds)
        assertTrue(editor.panel.isProtectionOpen)
        assertTrue(editor.panel.handleEscape())
        assertFalse(editor.panel.isProtectionOpen)
    }

    @Test fun `finite dropdown arrows only locate enter persists and Escape dismisses popup before module properties`() {
        val store = LayoutStore(root.resolve("layout"))
        val layout = store.open(LayoutEnvironment.multiplayer("dropdown.example"), LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(801, 601) }
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { store.saveEdit(layout) }, inputFont = ::nativeTestFont)
        openProperties(panel, layout, 801, 601)
        fun open() = click(panel, panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first())
        open()
        assertNotNull(panel.popupPointerBounds)
        assertTrue(panel.keyPressed(GLFW_KEY_DOWN, 0, 0))
        assertEquals("roomy", layout.moduleViews.single().variantId)
        assertTrue(panel.keyPressed(GLFW_KEY_ESCAPE, 0, 0)); assertNull(panel.popupPointerBounds)
        open(); panel.keyPressed(GLFW_KEY_DOWN, 0, 0); panel.keyPressed(GLFW_KEY_ENTER, 0, 0)
        assertEquals("compact", layout.moduleViews.single().variantId)
        assertEquals("compact", store.open(LayoutEnvironment.multiplayer("dropdown.example"), LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS)).moduleViews.single().variantId)
        open()
        val hiddenOwnerWidgets = panel.inPlaceWidgets.filter { it.visible }
        assertTrue(panel.handleEscape())
        assertNull(panel.popupPointerBounds)
        assertTrue(panel.modulePanelOpen)
        assertEquals(LayoutMode.EDIT, layout.mode)
        val retiredItems = hiddenOwnerWidgets.filterIsInstance<InPlaceDropdown.Item>()
        assertTrue(retiredItems.none { it.visible || it.isFocused })
        val oldItem = retiredItems.first()
        assertFalse(withNativeWidgetAudio { oldItem.mouseClicked(oldItem.x + 1.0, oldItem.y + 1.0, 0) })
        assertFalse(panel.charTyped('e', 0))
        assertTrue(panel.handleEscape())
        assertEquals(LayoutMode.USE, layout.mode)
        assertFalse(panel.handleEscape())
        assertTrue(panel.inPlaceWidgets.isEmpty())
        assertNull(panel.gridReferenceInstanceId)
    }

    @Test fun `small viewport dropdown scroll click and Enter commit while scrolling its owner away retires every old widget`() {
        val store = LayoutStore(root.resolve("small-dropdown"))
        val scope = LayoutEnvironment.multiplayer("small-dropdown.example")
        val layout = store.open(scope, LayoutKind.SHARED_OVERLAY, listOf(ModuleType.INVENTORY_CONTROLS)).also {
            it.resize(175, 58); it.setMode(LayoutMode.EDIT)
            assertTrue(it.setVariant(it.moduleViews.single().instanceId, "compact"))
            it.setMode(LayoutMode.USE)
        }
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { store.saveEdit(layout) })
        openProperties(panel, layout, 175, 58)
        fun owners() = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().filter { it.visible }
        fun items() = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().filter { it.visible }
        fun scrollPanel(delta: Double) {
            val bounds = requireNotNull(panel.inPlacePointerBounds)
            assertTrue(panel.mouseScrolled(bounds.left + 2, bounds.top + 2, delta))
        }
        repeat(2) { scrollPanel(-1.0) } // Past the control size and title rows to the nine anchors.
        click(panel, owners().single())
        val initialItems = items()
        assertTrue(initialItems.size in 1..3, "finite list must actually be clipped in this viewport")
        val popup = requireNotNull(panel.popupPointerBounds)
        repeat(LayoutAnchor.entries.lastIndex) { assertTrue(panel.mouseScrolled(popup.left + 2, popup.top + 2, -1.0)) }
        assertTrue(initialItems.none { it.visible || it.isFocused })
        val bottomRight = items().single { it.optionId == LayoutAnchor.BOTTOM_RIGHT.name }
        click(panel, bottomRight)
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, layout.moduleViews.single().anchor)
        assertNull(panel.popupPointerBounds)
        val bytes = Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY))
        click(panel, owners().single())
        repeat(2) { assertTrue(panel.keyPressed(GLFW_KEY_UP, 0, 0)) }
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, layout.moduleViews.single().anchor)
        assertArrayEquals(bytes, Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY)))
        assertTrue(panel.keyPressed(GLFW_KEY_ENTER, 0, 0))
        assertEquals(LayoutAnchor.BOTTOM_LEFT, layout.moduleViews.single().anchor)
        assertEquals(LayoutAnchor.BOTTOM_LEFT,
            store.open(scope, LayoutKind.SHARED_OVERLAY, listOf(ModuleType.INVENTORY_CONTROLS)).moduleViews.single().anchor)

        val oldOwner = owners().single()
        click(panel, oldOwner)
        val oldItems = items()
        scrollPanel(1.0)
        assertNull(panel.popupPointerBounds, "scrolling the panel outside the list must retire the old owner list")
        assertFalse(oldOwner.visible || oldOwner.isFocused)
        assertTrue(oldItems.none { it.visible || it.isFocused })
        assertFalse(withNativeWidgetAudio { oldOwner.mouseClicked(oldOwner.x + 1.0, oldOwner.y + 1.0, 0) })
        assertFalse(withNativeWidgetAudio { oldItems.first().mouseClicked(oldItems.first().x + 1.0, oldItems.first().y + 1.0, 0) })
        assertFalse(panel.charTyped('e', 0))
        assertFalse(panel.keyPressed(GLFW_KEY_ENTER, 0, 0))

        // The newly visible size field owns a different list. Reusing the saved module ID
        // through import must not revive it or its pending pointer release.
        scrollPanel(1.0) // Past title display.
        val sizeOwner = owners().single()
        click(panel, sizeOwner)
        val sizeItems = items()
        val sizePopup = requireNotNull(panel.popupPointerBounds)
        assertTrue(panel.capturePointerIfInside(sizePopup.left + 1, sizePopup.top + 1, 0))
        val exported = store.exportLayout(layout)
        require(exported is LayoutTransferResult.Exported)
        val id = layout.moduleViews.single().instanceId
        assertTrue(store.importLayout(layout, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
        assertEquals(id, layout.moduleViews.single().instanceId)
        panel.validation()
        assertNull(panel.gridReferenceInstanceId)
        assertNull(panel.popupPointerBounds)
        assertTrue(sizeItems.none { it.visible || it.isFocused })
        assertFalse(sizeOwner.visible || sizeOwner.isFocused)
        assertTrue(panel.mouseReleased(sizePopup.left + 1, sizePopup.top + 1, 0))
        assertFalse(panel.mouseReleased(sizePopup.left + 1, sizePopup.top + 1, 0))
        assertFalse(panel.keyPressed(GLFW_KEY_ENTER, 0, 0))
        assertFalse(withNativeWidgetAudio { sizeItems.first().mouseClicked(sizeItems.first().x + 1.0, sizeItems.first().y + 1.0, 0) })
    }

    @Test fun `first footer press dismisses module properties without saving and the second reaches management`() {
        val store = LayoutStore(root.resolve("collapse"))
        val scope = LayoutEnvironment.multiplayer("collapse.example")
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS)).also {
            it.resize(801, 601)
        }
        assertTrue(store.saveEdit(layout))
        val bytes = Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK))
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { store.saveEdit(layout) })
        panel.toggleOpen()
        openProperties(panel, layout, 801, 601)
        val buttons = mutableListOf<Button>()
        panel.rebuild(801, 601) { it.also(buttons::add) }
        assertTrue(panel.keyPressed(GLFW_KEY_TAB, 0, 0))
        val previous = panel.inPlaceWidgets.toList()
        val close = buttons.single { it.message == Component.translatable("screen.latticeui.manage.close") }
        assertFalse(requireNotNull(panel.inPlacePointerBounds).contains(close.x + 2.0, close.y + 2.0))
        click(panel, close)
        assertTrue(panel.isOpen, "first press must not reach the management footer")
        assertEquals(LayoutMode.USE, layout.mode)
        assertNull(panel.gridReferenceInstanceId)
        assertNull(panel.inPlacePointerBounds)
        assertTrue(previous.none { it.visible || it.isFocused })
        assertArrayEquals(bytes, Files.readAllBytes(store.path(scope, LayoutKind.BACKPACK)))
        click(panel, close)
        assertFalse(panel.isOpen)
        assertEquals(ManagementPage.MAIN, panel.page)
    }

    @Test fun `geometry and layout revisions cancel old captures exactly once and a retained draft uses the latest rectangle`() {
        val editor = ProtectionEditor()
        val box = editor.type("width", "199.75")
        val bytes = Files.readAllBytes(editor.file)
        assertTrue(editor.panel.mouseClicked(350.0, 250.0, 0))
        assertTrue(editor.panel.mouseDragged(365.0, 256.0, 0))
        editor.settings.updateGeometry(editor.body.translated(10.0, 5.0), emptyMap())
        editor.panel.syncGeometry(801, 601)
        assertFalse(editor.panel.hasPointerCapture)
        assertTrue(editor.panel.mouseReleased(365.0, 256.0, 0))
        assertFalse(editor.panel.mouseReleased(365.0, 256.0, 0))
        assertEquals("199.75", box.value)
        assertFalse(box.isFocused)
        assertArrayEquals(bytes, Files.readAllBytes(editor.file))

        assertTrue(editor.panel.mouseClicked(350.0, 250.0, 0))
        assertTrue(editor.panel.mouseDragged(365.0, 256.0, 0))
        val controlId = editor.layout.moduleViews.single().instanceId
        assertTrue(editor.layout.setVariant(controlId, "compact"))
        val changedLayout = editor.layout.moduleViews
        editor.panel.validation()
        assertFalse(editor.panel.hasPointerCapture)
        assertTrue(editor.panel.mouseReleased(365.0, 256.0, 0))
        assertFalse(editor.panel.mouseReleased(365.0, 256.0, 0))
        assertEquals(changedLayout, editor.layout.moduleViews)
        assertArrayEquals(bytes, Files.readAllBytes(editor.file))
        assertEquals("199.75", box.value)

        assertTrue(editor.settings.update("body", editor.relative.copy(height = 177.5)))
        editor.panel.validation()
        assertEquals("199.75", box.value)
        editor.focus("width"); editor.enter()
        assertEquals(editor.relative.copy(width = 199.75, height = 177.5), editor.settings.regions.single().relativeBounds)
        assertEquals(editor.settings.regions.single().relativeBounds, editor.store.open(editor.scope, editor.key).also {
            it.updateGeometry(editor.body, emptyMap())
        }.regions.single().relativeBounds)
    }

    @Test fun `disabled step tooltip keeps precise units and boundary reason but management coverage suppresses lower hints`() {
        val editor = ProtectionEditor(managementVisible = false)
        editor.type("width", "4096"); editor.enter()
        val field = editor.field("width")
        val plus = editor.panel.inPlaceWidgets.filterIsInstance<Button>().single { it.y == field.y && it.message == Component.literal("+") }
        assertFalse(plus.active)
        assertEquals(Component.translatable("screen.latticeui.inplace.step", Component.translatable("screen.latticeui.inplace.width"), "+1",
            Component.translatable("screen.latticeui.inplace.boundary")), editor.panel.inPlaceTooltip(plus.x + 1.0, plus.y + 1.0))

        val covered = ProtectionEditor(250, 201, UiRect(202.5, 80.5, 18.0, 18.0), UiRect(0.0, 0.0, 18.0, 18.0), true, root.resolve("tooltip-covered"))
        fun button(): Button = covered.panel.inPlaceWidgets.filterIsInstance<Button>().single {
            it.y == covered.field("width").y && it.message == Component.literal("+")
        }
        val under = button()
        assertTrue(requireNotNull(covered.panel.pointerBounds).contains(under.x + 1.0, under.y + 1.0))
        assertFalse(covered.panel.keyPressed(GLFW_KEY_TAB, 0, 0), "fully management-covered fields cannot acquire keyboard focus")
        assertNull(covered.panel.inPlaceTooltip(under.x + 1.0, under.y + 1.0))
        covered.panel.toggleOpen(); covered.rebuild()
        val revealed = button()
        assertEquals(Component.translatable("screen.latticeui.inplace.step", Component.translatable("screen.latticeui.inplace.width"), "+1",
            Component.translatable("screen.latticeui.inplace.unit")), covered.panel.inPlaceTooltip(revealed.x + 1.0, revealed.y + 1.0))
    }

    @Test fun `a failed title drag restores committed placement and release isolation then a fresh drag saves durably`() {
        val store = LayoutStore(root.resolve("failed-drag"))
        val scope = LayoutEnvironment.multiplayer("failed-drag.example")
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CRAFTING)).also {
            it.resize(801, 601)
        }
        assertTrue(store.saveEdit(layout))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val bytes = Files.readAllBytes(file)
        var saveAllowed = false
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { saveAllowed && store.saveEdit(layout) })
        panel.syncGeometry(801, 601)
        val before = layout.visibleModuleViews.single()
        val revision = layout.layoutRevision
        fun drag() {
            val title = projectModuleTitle(layout.visibleModuleViews, before.instanceId, 801, 601)
            val x = title.bounds.left + 4; val y = title.bounds.top + 4
            assertTrue(panel.pressTitle(title, x, y, 0))
            assertTrue(panel.mouseDragged(x + 18, y + 9, 0))
            assertTrue(panel.mouseReleased(x + 18, y + 9, 0))
            assertFalse(panel.mouseReleased(x + 18, y + 9, 0))
        }
        drag()
        assertEquals(before, layout.visibleModuleViews.single())
        assertEquals(revision, layout.layoutRevision)
        assertEquals(LayoutMode.USE, layout.mode)
        assertNull(panel.gridReferenceInstanceId)
        assertFalse(panel.modulePanelOpen)
        assertArrayEquals(bytes, Files.readAllBytes(file))
        openProperties(panel, layout, 801, 601)
        saveAllowed = true
        val vertical = ModuleType.INVENTORY_CRAFTING.variants.single { it.stableId == "vertical" }
        chooseInPlace(panel, Component.translatable(vertical.titleTranslationKey))
        assertEquals(before.instanceId, panel.gridReferenceInstanceId)
        assertTrue(panel.handleEscape())
        drag()
        assertEquals(LayoutMode.USE, layout.mode)
        val reopened = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CRAFTING)).also { it.resize(801, 601) }
        assertEquals(layout.moduleViews.single().gridOffset, reopened.moduleViews.single().gridOffset)
        assertEquals("vertical", reopened.moduleViews.single().variantId)
        assertEquals(before.instanceId, reopened.moduleViews.single().instanceId)
        assertNotEquals(before.gridOffset, reopened.moduleViews.single().gridOffset)
    }
    @Test fun `content and left title short press do not edit while right short press and left drag do`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CRAFTING)).also {
            it.resize(801, 601)
        }
        val panel = ManagementPanel(layout, {}, {})
        panel.syncGeometry(801, 601)
        val before = layout.visibleModuleViews.single()
        val content = requireNotNull(before.contentBounds)
        assertFalse(panel.mouseClicked(content.left + 4, content.top + 4, 0))
        assertFalse(panel.mouseReleased(content.left + 4, content.top + 4, 0))
        val title = projectModuleTitle(layout.visibleModuleViews, before.instanceId, 801, 601)
        val x = title.bounds.left + 4; val y = title.bounds.top + 4
        assertTrue(panel.pressTitle(title, x, y, 0))
        assertTrue(panel.mouseDragged(x + 3, y, 0))
        assertEquals(LayoutMode.USE, layout.mode)
        assertTrue(panel.mouseReleased(x + 3, y, 0, title))
        assertFalse(panel.modulePanelOpen)
        assertEquals(before, layout.visibleModuleViews.single())

        assertTrue(panel.pressTitle(title, x, y, 1))
        assertFalse(panel.modulePanelOpen)
        assertTrue(panel.mouseReleased(x + 1, y, 1, title))
        assertTrue(panel.modulePanelOpen)
        assertTrue(panel.handleEscape())
        assertTrue(panel.pressTitle(title, x, y, 0))
        assertTrue(panel.mouseDragged(x + 18, y + 9, 0))
        assertEquals(LayoutMode.EDIT, layout.mode)
        assertTrue(panel.showGrid)
        assertEquals(before.committedBounds, layout.visibleModuleViews.single().committedBounds)
        assertTrue(panel.mouseReleased(x + 18, y + 9, 0))
        assertEquals(LayoutMode.USE, layout.mode)
        assertFalse(panel.modulePanelOpen)
        assertFalse(panel.showGrid)
        assertNotEquals(before.committedBounds, layout.visibleModuleViews.single().committedBounds)
    }

    @Test fun `secondary and middle protection presses keep their existing non toggling and non moving semantics`() {
        val editor = ProtectionEditor(managementVisible = false)
        val ui = editor.panel.ui
        val rect = requireNotNull(editor.settings.regions.single().bounds)
        val original = editor.settings.regions
        val bytes = Files.readAllBytes(editor.file)
        for (expanded in listOf(true, false)) {
            if (!expanded) ui.collapseInPlace()
            for (button in listOf(1, 2)) {
                assertTrue(ui.mouseClicked(rect.left + 4, rect.top + 4, button))
                assertTrue(ui.mouseReleased(rect.left + 4, rect.top + 4, button))
                assertEquals(expanded, ui.inPlaceVisible)
                assertTrue(ui.mouseClicked(rect.left + 4, rect.top + 4, button))
                assertTrue(ui.mouseDragged(rect.left + 22, rect.top + 13, button))
                assertTrue(ui.mouseReleased(rect.left + 22, rect.top + 13, button))
                assertEquals(expanded, ui.inPlaceVisible)
                assertEquals(original, editor.settings.regions)
                assertArrayEquals(bytes, Files.readAllBytes(editor.file))
            }
        }
    }

}

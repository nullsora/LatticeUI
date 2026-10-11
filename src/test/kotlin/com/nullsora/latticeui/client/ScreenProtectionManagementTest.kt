package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutScope
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ScreenProtectionKey
import com.nullsora.latticeui.layout.ScreenProtectionSession
import com.nullsora.latticeui.layout.ScreenProtectionStore
import com.nullsora.latticeui.layout.ScreenProtectionWarning
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.font.FontSet
import net.minecraft.client.renderer.texture.TextureManager
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.channels.FileChannel

/** User-facing management/edit session; no Minecraft Screen, GPU, or replacement inventory. */
class ScreenProtectionManagementTest {
    @TempDir lateinit var root: Path
    private val key = ScreenProtectionKey("net.minecraft.client.gui.screens.inventory.CraftingScreen", "net.minecraft.world.inventory.CraftingMenu")
    private val scope = LayoutScope.multiplayer("protection-management.example")

    private inner class Editor(val settings: ScreenProtectionSession, var width: Int = 800, var height: Int = 600) {
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(width, height); it.setProtectedRegions(settings.effectiveRegions) }
        val buttons = mutableListOf<Button>()
        val panel = ManagementPanel(layout, {}, {}, protection = settings, protectionKey = key,
            protectionChanged = { layout.setProtectedRegions(settings.effectiveRegions) })
        init { panel.openProtection(); rebuild() }
        fun rebuild() { buttons.clear(); panel.rebuild(width, height, controls = panel.sharedControlsBounds()) { it.also(buttons::add) } }
        fun button(component: Component) = buttons.single { it.message == component }
        fun button(name: String) = button(Component.translatable("screen.latticeui.protection.$name"))
        fun reveal(component: Component): Button {
            repeat(100) {
                rebuild()
                button(component).takeIf { it.visible }?.let { return it }
                // Scroll using the public panel input path, not its private surface state.
                panel.mouseScrolled(80.0, 60.0, if (button(component).y < 50) 1.0 else -1.0)
            }
            fail<Unit>("Button did not become visible: $component")
            error("unreachable")
        }
        fun press(component: Component) {
            val target = reveal(component)
            assertTrue(target.visible)
            assertTrue(target.active)
            assertTrue(panel.capturePointerIfInside(target.x + 1.0, target.y + 1.0, 0))
            target.onPress()
            rebuild()
            if (component == Component.translatable("screen.latticeui.protection.edit")) {
                // Mode transition explicitly cancels panel input; Host separately owns its release.
                assertFalse(panel.hasPointerCapture)
            } else assertTrue(panel.releasePointerCapture(0), "a rebuilt panel still owns this press's matching release")
        }
        fun press(name: String) = press(Component.translatable("screen.latticeui.protection.$name"))
        fun select(index: Int) = press(buttons.single { it.message.string.startsWith("#$index ") }.message)
    }

    @Test
    fun `disabled idle protection returns inventory key to a real focused search widget while waiting retains safe close`() {
        val settings = ScreenProtectionStore(root).open(scope, key)
        settings.updateGeometry(UiRect(312.0, 217.0, 176.0, 166.0), emptyMap())
        val editor = Editor(settings)
        editor.press("disable")
        val before = editor.layout.moduleViews
        // Real EditBox and Font measurement, without textures/rendering or a fake RecipeBook
        // key algorithm. Only the close-key policy's continuation is exercised headlessly.
        val fontSet = FontSet(TextureManager(ResourceManager.Empty.INSTANCE), ResourceLocation.withDefaultNamespace("default"))
        val search = EditBox(Font({ fontSet }, false), 120, 18, Component.literal("Recipe search"))
        search.setFocused(true)
        assertTrue(search.canConsumeInput())
        if (!sharedOverlayOwnsCloseKey(settings.enabled, false)) assertTrue(search.charTyped('e', 0))
        assertEquals("e", search.value, "host must not close first and prevent the native search from accepting inventory-key text")
        assertFalse(settings.enabled)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertEquals(before, editor.layout.moduleViews)
        assertTrue(sharedOverlayOwnsCloseKey(settings.enabled, true), "waiting Close/stock retains safe escape")
        assertTrue(sharedOverlayOwnsCloseKey(true, false), "enabled host retains its existing close path")
    }

    @Test
    fun `deleting body protection lets a bank slot win over the real underlying recipe button only on its visible target`() {
        val settings = ScreenProtectionStore(root).open(scope, key)
        settings.updateGeometry(UiRect(312.0, 217.0, 176.0, 166.0), emptyMap())
        val editor = Editor(settings)
        editor.press("edit"); editor.select(1); editor.press("delete")
        assertTrue(settings.effectiveRegions.isEmpty())
        assertTrue(editor.panel.toggleEditMode(true, false)); editor.rebuild()
        val bank = requireNotNull(editor.layout.activateCarriedContainer(requireNotNull(editor.layout.planCarriedContainerOpen(false))))
        val bounds = requireNotNull(bank.displayBounds)
        editor.layout.setMode(LayoutMode.EDIT)
        assertTrue(editor.layout.mouseClicked(bounds.left + 4, bounds.top + 4, 0))
        assertTrue(editor.layout.mouseDragged(314.0, 250.0, 0))
        assertTrue(editor.layout.mouseReleased(314.0, 250.0, 0))
        editor.layout.setMode(LayoutMode.USE)
        val display = InventorySlotDisplay(editor.layout.visibleModuleViews, mapOf(bank.instanceId to 46))
        val x = 322.0; val y = 257.0
        val bankTarget = display.visibleSlotIndices.singleOrNull { display.hits(it, x, y) }
        assertNotNull(bankTarget, "review reproduction must hit the final visible bank mapping")
        var recipeOpen = false
        val recipeButton = Button.builder(Component.literal("Recipe book")) { recipeOpen = !recipeOpen }
            .bounds(317, 251, 20, 18).build()
        assertTrue(recipeButton.visible && recipeButton.active && recipeButton.isMouseOver(x, y))
        // Exercise the real visible Button's click action without AbstractWidget's Minecraft
        // audio singleton. Screen child dispatch itself is checked as an exact injection contract.
        assertFalse(sharedOverlayNativeWidgetClick(bankTarget != null) { recipeButton.onClick(x, y); true })
        assertFalse(recipeOpen, "the covered native recipe button cannot steal the bank's native slot gesture")
        assertEquals(bankTarget, display.visibleSlotIndices.single { display.hits(it, x, y) })

        // An uncovered native widget remains native; the covered recipe button need not
        // have an uncovered pixel (adjacent native slot hit envelopes can be contiguous).
        val uncoveredButton = Button.builder(Component.literal("Uncovered native control")) { recipeOpen = !recipeOpen }
            .bounds(650, 450, 20, 18).build()
        val uncoveredTarget = display.visibleSlotIndices.any { display.hits(it, 655.0, 455.0) }
        assertFalse(uncoveredTarget)
        assertTrue(uncoveredButton.visible && uncoveredButton.active && uncoveredButton.isMouseOver(655.0, 455.0))
        assertTrue(sharedOverlayNativeWidgetClick(uncoveredTarget) { uncoveredButton.onClick(655.0, 455.0); true })
        assertTrue(recipeOpen)
        assertTrue(settings.setEnabled(false))
        assertTrue(sharedOverlayNativeWidgetClick(settings.enabled && bankTarget != null) { recipeButton.onClick(x, y); true })
        assertFalse(recipeOpen, "disabled overlay cannot bypass the original button")
    }

    @Test
    fun `unsaved protection preview cannot return after leaving edit or closing management`() {
        val settings = ScreenProtectionStore(root).open(scope, key)
        settings.updateGeometry(UiRect(312.0, 217.0, 176.0, 166.0), emptyMap())
        val editor = Editor(settings)
        editor.layout.setMode(LayoutMode.EDIT); editor.rebuild()
        editor.press("add")
        assertTrue(editor.reveal(Component.translatable("screen.latticeui.protection.save")).active)
        assertTrue(editor.panel.toggleEditMode(true, false)); editor.rebuild()
        assertTrue(editor.panel.toggleEditMode(true, false)); editor.rebuild()
        assertFalse(editor.button("save").active, "returning to EDIT must not resurrect an abandoned preview")
        editor.press("add")
        editor.panel.toggleOpen(); editor.rebuild()
        editor.panel.openProtection(); editor.rebuild()
        assertFalse(editor.button("save").active)
        assertEquals(1, settings.regions.size)
    }

    @Test
    fun `disable from protection editing returns to use and cancels its draft without deleting layout`() {
        val settings = ScreenProtectionStore(root).open(scope, key)
        settings.updateGeometry(UiRect(312.0, 217.0, 176.0, 166.0), emptyMap())
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val before = layout.moduleViews
        val panel = ManagementPanel(layout, {}, {}, protection = settings, protectionKey = key)
        panel.openProtection()
        val buttons = mutableListOf<Button>()
        fun rebuild() { buttons.clear(); panel.rebuild(800, 600, controls = panel.sharedControlsBounds()) { it.also(buttons::add) } }
        fun press(name: String) = buttons.single { it.message == Component.translatable(name) }.onPress()
        rebuild(); press("screen.latticeui.protection.add"); rebuild()
        press("screen.latticeui.protection.disable"); rebuild()
        assertEquals(LayoutMode.USE, layout.mode)
        assertEquals(before, layout.moduleViews)
        assertFalse(settings.enabled)
        val frame = SharedOverlayRenderFrame().also { it.begin(false); it.nativeSurface(); it.paintOverlay() }
        assertFalse(frame.presentation(settings.enabled).drawModules, "retained saved modules are not public presentation while disabled")
        assertTrue(frame.presentation(settings.enabled).drawCursor)
        assertEquals(UiRect(0.0, 0.0, 20.0, 20.0), panel.sharedControlsBounds())
        assertFalse(panel.toggleEditMode(true, false))
        assertFalse(buttons.single { it.message == Component.translatable("screen.latticeui.protection.save") }.active)
        press("screen.latticeui.protection.enable"); rebuild()
        assertEquals(LayoutMode.USE, layout.mode)
        assertTrue(frame.presentation(settings.enabled).drawModules)
        assertFalse(layout.moduleViews.any { it.type.isCarried }, "reenable is not a new access grant or implicit restore")
        assertEquals(1, settings.regions.size, "disabled unsaved manual preview cannot return on reenable")
    }

    @Test
    fun `disabled screen keeps only a minimal settings entry and never reenters layout editing`() {
        val settings = ScreenProtectionStore(root).open(scope, key)
        settings.updateGeometry(UiRect(312.0, 217.0, 176.0, 166.0), emptyMap())
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        val before = layout.moduleViews
        val panel = ManagementPanel(layout, {}, {}, protection = settings, protectionKey = key)
        assertTrue(settings.setEnabled(false))
        assertEquals(UiRect(0.0, 0.0, 20.0, 20.0), panel.sharedControlsBounds())
        assertFalse(panel.toggleEditMode(true, false))
        assertEquals(LayoutMode.USE, layout.mode)
        panel.openProtection()
        val buttons = mutableListOf<Button>()
        panel.rebuild(175, 145, controls = panel.sharedControlsBounds()) { it.also(buttons::add) }
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.protection.enable") })
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.add.open") })
        assertFalse(panel.blocksInventoryInput(160.0, 140.0))
        assertFalse(buttons.single { it.message == Component.translatable("screen.latticeui.protection.enable") }.visible)
        repeat(40) {
            if (buttons.single { it.message == Component.translatable("screen.latticeui.protection.enable") }.visible) return@repeat
            assertTrue(panel.mouseScrolled(80.0, 60.0, -1.0))
            buttons.clear()
            panel.rebuild(175, 145, controls = panel.sharedControlsBounds()) { it.also(buttons::add) }
        }
        val enable = buttons.single { it.message == Component.translatable("screen.latticeui.protection.enable") }
        assertTrue(enable.visible, "small viewport must actually expose the enable button via scrolling")
        assertTrue(enable.active)
        assertTrue(panel.capturePointerIfInside(enable.x + 1.0, enable.y + 1.0, 0))
        enable.onPress()
        assertTrue(panel.releasePointerCapture(0))
        assertTrue(settings.enabled)
        assertEquals(before, layout.moduleViews)
        assertFalse(layout.moduleViews.any { it.type.isCarried })
    }

    @Test
    fun `default region risk remains visible above scrolled protection controls on a small viewport`() {
        val settings = ScreenProtectionStore(root).open(scope, key)
        settings.updateGeometry(UiRect(30.0, 20.0, 176.0, 166.0), emptyMap())
        assertTrue(settings.setEnabled(false))
        val editor = Editor(settings, 175, 145)
        val risk = Component.translatable("screen.latticeui.protection.risk_short")
        assertTrue(editor.buttons.any { it.message == risk && it.visible })
        val enable = editor.reveal(Component.translatable("screen.latticeui.protection.enable"))
        val warning = editor.button(risk)
        assertTrue(warning.visible, "scrolling cannot hide the modification/deletion risk")
        assertNotNull(warning.tooltip)
        assertTrue(warning.y + warning.height <= enable.y, "fixed warning must not overlap a visible content button")
    }

    @Test
    fun `unknown scope exposes read only default protection without attempting to save edits`() {
        val settings = ScreenProtectionStore(root).open(null, key)
        val body = UiRect(312.0, 217.0, 176.0, 166.0)
        settings.updateGeometry(body, emptyMap())
        val editor = Editor(settings)
        assertEquals(ScreenProtectionWarning.NO_SCOPE, settings.warning)
        assertFalse(settings.writable)
        assertFalse(editor.button("edit").active)
        assertFalse(editor.button("disable").active)
        assertFalse(editor.button("add").active)
        assertFalse(settings.setEnabled(false))
        assertEquals(listOf(body), settings.effectiveRegions)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertFalse(Files.exists(ScreenProtectionStore(root).path(scope, key)))
    }

    @Test
    fun `failed immediate save reports storage warning and keeps live geometry until a successful retry`() {
        val store = ScreenProtectionStore(root)
        val settings = store.open(scope, key)
        val body = UiRect(312.0, 217.0, 176.0, 166.0)
        settings.updateGeometry(body, emptyMap())
        val editor = Editor(settings)
        val before = editor.layout.moduleViews
        editor.press("edit"); editor.select(1); editor.press(Component.literal("x +9"))
        val file = store.path(scope, key)
        Files.createDirectories(root)
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                editor.press("save")
                assertEquals(ScreenProtectionWarning.SAVE_FAILED, settings.warning)
                assertEquals(listOf(body), settings.effectiveRegions)
                assertEquals(before, editor.layout.moduleViews)
                assertFalse(Files.exists(file), "failed lock acquisition must not create a settings snapshot")
                assertTrue(editor.button("save").active, "the rejected draft remains available to retry or cancel")
            }
        }
        editor.press("save")
        assertNull(settings.warning)
        assertEquals(listOf(body.translated(9.0, 0.0)), settings.effectiveRegions)
        assertTrue(Files.exists(file))
        val reopened = store.open(scope, key)
        reopened.updateGeometry(body, emptyMap())
        assertEquals(settings.effectiveRegions, reopened.effectiveRegions)
    }

    @Test
    fun `automatic regions can be edited deleted and restored while recipe overrides sleep when closed`() {
        val settings = ScreenProtectionStore(root).open(scope, key)
        val body = UiRect(321.0, 97.0, 176.0, 166.0)
        val book = UiRect(160.0, 97.0, 147.0, 166.0)
        settings.updateGeometry(body, sharedOverlayProtectedRegions(body, book, emptyList()))
        val editor = Editor(settings)
        val before = editor.layout.moduleViews
        editor.press("edit")
        editor.select(2); editor.press(Component.literal("x +9")); editor.press("save")
        assertEquals(UiRect(169.0, 97.0, 147.0, 166.0), settings.effectiveRegions.last())
        settings.updateGeometry(body, sharedOverlayProtectedRegions(body, null, emptyList()))
        editor.layout.setProtectedRegions(settings.effectiveRegions); editor.rebuild()
        assertFalse(settings.regions.single { it.id == "recipe_book" }.active)
        assertEquals(listOf(body), settings.effectiveRegions, "closed book must not leave an edited ghost reservation")
        val movedBody = body.translated(20.0, 10.0)
        val movedBook = book.translated(20.0, 10.0)
        settings.updateGeometry(movedBody, sharedOverlayProtectedRegions(movedBody, movedBook, emptyList()))
        editor.layout.setProtectedRegions(settings.effectiveRegions); editor.rebuild()
        assertTrue(settings.regions.single { it.id == "recipe_book" }.active)
        assertEquals(UiRect(189.0, 107.0, 147.0, 166.0), settings.effectiveRegions.last())
        editor.select(1); editor.press("delete")
        assertTrue(settings.regions.single { it.id == "body" }.deleted)
        assertEquals(1, settings.effectiveRegions.size)
        editor.press("defaults")
        assertEquals(listOf(movedBody, movedBook), settings.effectiveRegions)
        assertTrue(settings.regions.none { it.modified || it.deleted })
        assertEquals(before, editor.layout.moduleViews)
        val reopened = ScreenProtectionStore(root).open(scope, key)
        reopened.updateGeometry(movedBody, sharedOverlayProtectedRegions(movedBody, movedBook, emptyList()))
        assertEquals(settings.effectiveRegions, reopened.effectiveRegions)
    }

    @Test
    fun `invalid preview cannot be submitted and cancel leaves both protection and layout unchanged`() {
        val settings = ScreenProtectionStore(root).open(scope, key)
        settings.updateGeometry(UiRect(312.0, 217.0, 176.0, 166.0), emptyMap())
        val editor = Editor(settings)
        val before = editor.layout.moduleViews
        editor.press("edit"); editor.press("add")
        repeat(2) { editor.press(Component.literal("w -9")) }
        val save = editor.reveal(Component.translatable("screen.latticeui.protection.save"))
        assertFalse(save.active)
        assertFalse(save.mouseClicked(save.x + 1.0, save.y + 1.0, 0), "native inactive widget cannot submit zero width")
        assertEquals(1, settings.regions.size)
        editor.press("cancel")
        assertFalse(editor.button("save").active)
        assertEquals(before, editor.layout.moduleViews)
        assertEquals(UiRect(312.0, 217.0, 176.0, 166.0), settings.effectiveRegions.single())
    }

    @Test
    fun `protection management changes automatic body only after safe edit and explicit save then reopens`() {
        val settings = ScreenProtectionStore(root).open(scope, key)
        settings.updateGeometry(UiRect(312.0, 217.0, 176.0, 166.0), emptyMap())
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600); it.setProtectedRegions(settings.effectiveRegions) }
        val original = layout.moduleViews
        var safe = false
        val buttons = mutableListOf<Button>()
        val panel = ManagementPanel(layout, {}, {}, protection = settings, protectionKey = key,
            protectionScope = Component.literal("test world"), protectionEditAllowed = { safe },
            protectionChanged = { layout.setProtectedRegions(settings.effectiveRegions) })
        panel.toggleOpen()
        fun rebuild() { buttons.clear(); panel.rebuild(800, 600, controls = UiRect(0.0, 0.0, 36.0, 63.0)) { it.also(buttons::add) } }
        fun press(name: String) = buttons.single { it.message == Component.translatable(name) }.onPress()
        rebuild()
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.protection.open") })
        press("screen.latticeui.protection.open"); rebuild()
        press("screen.latticeui.protection.edit"); rebuild()
        assertEquals(LayoutMode.USE, layout.mode)
        safe = true
        press("screen.latticeui.protection.edit"); rebuild()
        assertEquals(LayoutMode.EDIT, layout.mode)
        assertTrue(panel.blocksInventoryInput(400.0, 300.0))
        buttons.single { it.message.string.startsWith("#1") }.onPress(); rebuild()
        buttons.single { it.message == Component.literal("x +9") }.onPress(); rebuild()
        assertEquals(0.0, settings.regions.single().relativeBounds!!.left, "preview is not saved")
        press("screen.latticeui.protection.save"); rebuild()
        assertEquals(9.0, settings.regions.single().relativeBounds!!.left)
        assertEquals(original, layout.moduleViews, "protection is not a saved module coordinate mutation")
        val reopened = ScreenProtectionStore(root).open(scope, key)
        reopened.updateGeometry(UiRect(321.0, 220.0, 176.0, 166.0), emptyMap())
        assertEquals(UiRect(330.0, 220.0, 176.0, 166.0), reopened.effectiveRegions.single())
    }
}

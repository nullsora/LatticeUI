package com.nullsora.latticeui.client.editing
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.client.interaction.NativeRecipeKeyRoute
import com.nullsora.latticeui.client.interaction.NativeRecipeKeys
import com.nullsora.latticeui.client.interaction.sharedOverlayNativeWidgetClick
import com.nullsora.latticeui.client.interaction.sharedOverlayOwnsCloseKey
import com.nullsora.latticeui.client.rendering.InventorySlotDisplay
import com.nullsora.latticeui.client.rendering.UiTooltipQueue
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.protection.ScreenProtectionKey
import com.nullsora.latticeui.protection.ScreenProtectionSession
import com.nullsora.latticeui.client.storage.protection.ScreenProtectionStore
import com.nullsora.latticeui.protection.ScreenProtectionWarning
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.font.FontSet
import net.minecraft.client.renderer.texture.TextureManager
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.channels.FileChannel

/** Layout editing, reachable management actions and real protection files; not a woven Screen/GPU. */
class ScreenProtectionManagementTest {
    @TempDir lateinit var root: Path
    private val key = ScreenProtectionKey("net.minecraft.client.gui.screens.inventory.CraftingScreen", "net.minecraft.world.inventory.CraftingMenu")
    private val scope = LayoutEnvironment.multiplayer("protection-management.example")
    private val body = UiRect(312.0, 217.0, 176.0, 166.0)
    private fun text(name: String) = Component.translatable("screen.latticeui.protection.$name")
    private fun settings() = ScreenProtectionStore(root).open(scope, key).also { it.updateGeometry(body, emptyMap()) }

    private inner class Editor(val settings: ScreenProtectionSession, var width: Int = 800, var height: Int = 600) {
        var safe = true
        var resizeAfterCommit = false
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(width, height); it.setProtectedRegions(settings.effectiveRegions) }
        val buttons = mutableListOf<Button>()
        val panel = ManagementPanel(layout, {}, {}, protection = settings, protectionKey = key,
            protectionEditAllowed = { safe }, protectionTextHeight = { _, _ -> 18 },
            protectionChanged = ::protectionSaved, inputFont = ::nativeTestFont)
        private fun protectionSaved() {
            layout.setProtectedRegions(settings.effectiveRegions)
            if (resizeAfterCommit) {
                width++
                layout.resize(width, height)
                panel.syncGeometry(width, height)
                rebuild()
            }
        }
        init { panel.toggleOpen(); rebuild() }
        fun rebuild() { buttons.clear(); panel.rebuild(width, height, controls = UiRect(0.0, 0.0, 36.0, 63.0)) { it.also(buttons::add) } }
        fun reveal(component: Component, occurrence: Int = 0): Button {
            repeat(100) {
                rebuild()
                val target = buttons.filter { it.message == component }[occurrence]
                if (target.visible) return target
                assertTrue(panel.mouseScrolled(80.0, 60.0, if (target.y < 28) 1.0 else -1.0))
            }
            error("Button did not become visible: $component")
        }
        fun press(component: Component, occurrence: Int = 0) {
            val target = reveal(component, occurrence)
            assertTrue(target.visible && target.active)
            assertTrue(target.isMouseOver(target.x + 1.0, target.y + 1.0))
            assertTrue(withNativeWidgetAudio { panel.mouseClicked(target.x + 1.0, target.y + 1.0, 0) })
            assertTrue(panel.mouseReleased(target.x + 1.0, target.y + 1.0, 0))
            rebuild()
        }
        fun press(name: String) = press(text(name))
        fun protect() { press("open") }
        fun back() = press(Component.translatable("screen.latticeui.manage.back"))
        fun select(index: Int) {
            rebuild()
            press(buttons.single { it.message.string.startsWith("#$index ") }.message)
        }
        fun step(key: String, delta: String) {
            rebuild()
            val field = panel.inPlaceNumberFields.single { it.message == Component.translatable("screen.latticeui.inplace.$key") }
            val button = panel.inPlaceWidgets.filterIsInstance<Button>().single { it.y == field.y && it.message == Component.literal(delta) }
            assertTrue(button.visible && button.active)
            assertTrue(withNativeWidgetAudio { panel.mouseClicked(button.x + 1.0, button.y + 1.0, 0) })
            assertTrue(panel.mouseReleased(button.x + 1.0, button.y + 1.0, 0))
            rebuild()
        }
    }

    @Test
    fun `resolved UI escape preserves recipe screen close keys at a real bank hit while number and drop use the native bank parent`() {
        val editor = Editor(settings()); editor.protect()
        assertTrue(sharedOverlayOwnsCloseKey(true), "a wait retains safe Close before UI navigation")
        assertEquals(ManagementPage.PROTECTION, editor.panel.page)
        assertTrue(editor.panel.handleEscape()) // Actual protection page returns to main.
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertTrue(editor.panel.handleEscape()) // Main collapses, not Screen close.
        assertFalse(editor.panel.handleEscape()) // No UI layer remains: route to native Screen.
        assertFalse(sharedOverlayOwnsCloseKey(false))
        val bank = requireNotNull(editor.layout.activateCarriedContainer(requireNotNull(editor.layout.planCarriedContainerOpen(true))))
        val display = InventorySlotDisplay(editor.layout.visibleModuleViews, mapOf(bank.instanceId to 46))
        val rect = requireNotNull(display.rect(46))
        val bankHit = display.hits(46, rect.left + 1, rect.top + 1)
        assertTrue(bankHit)
        val close = net.minecraft.client.KeyMapping("key.latticeui.test.recipe_close", org.lwjgl.glfw.GLFW.GLFW_KEY_E,
            net.minecraft.client.KeyMapping.CATEGORY_INVENTORY)
        fun route(key: Int) = NativeRecipeKeys.route(bankHit, key, close.matches(key, 0))
        val fontSet = FontSet(TextureManager(ResourceManager.Empty.INSTANCE), ResourceLocation.withDefaultNamespace("default"))
        val search = EditBox(Font({ fontSet }, false), 120, 18, Component.literal("Recipe search"))
        search.value = "stone"
        search.setFocused(true)
        assertTrue(search.canConsumeInput())
        assertFalse(search.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_E, 0, 0))
        // EditBox alone does not consume E: vanilla RecipeBookComponent's focused-search
        // guard must still execute through the original Screen entry (source contract below).
        assertEquals(NativeRecipeKeyRoute.ORIGINAL_SCREEN, route(org.lwjgl.glfw.GLFW.GLFW_KEY_E))
        assertEquals("stone", search.value)
        for (key in listOf(org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT, org.lwjgl.glfw.GLFW.GLFW_KEY_SPACE, org.lwjgl.glfw.GLFW.GLFW_KEY_1)) {
            assertEquals(NativeRecipeKeyRoute.ORIGINAL_SCREEN,
                NativeRecipeKeys.route(bankHit, key, false, searchFocused = search.canConsumeInput()))
        }
        assertEquals(NativeRecipeKeyRoute.ORIGINAL_SCREEN, route(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE))
        assertEquals(NativeRecipeKeyRoute.BANK_PARENT, route(org.lwjgl.glfw.GLFW.GLFW_KEY_1))
        assertEquals(NativeRecipeKeyRoute.BANK_PARENT, route(org.lwjgl.glfw.GLFW.GLFW_KEY_Q))
        close.setKey(com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM.getOrCreate(org.lwjgl.glfw.GLFW.GLFW_KEY_Q))
        assertEquals(NativeRecipeKeyRoute.ORIGINAL_SCREEN, route(org.lwjgl.glfw.GLFW.GLFW_KEY_Q), "configured inventory close key, not hardcoded E")
        assertEquals(NativeRecipeKeyRoute.ORIGINAL_SCREEN, NativeRecipeKeys.route(false, org.lwjgl.glfw.GLFW.GLFW_KEY_1, false))
    }

    @Test
    fun `empty or covered recipe tooltip candidates retain the valid native slot tooltip including disabled overlay`() {
        // Real setting actions/files and native Slot/item text feed the presentation queue.
        // The fixed-version submission contracts separately cover book/page/ghost conditions;
        // this does not execute a woven Screen or render GPU tooltips.
        withNativeWidgetAudio { Unit }
        for (enabled in listOf(true, false)) {
            val editor = Editor(settings())
            if (!enabled) editor.press("disable") else if (!editor.settings.enabled) editor.press("enable")
            val slot = net.minecraft.world.inventory.Slot(net.minecraft.world.SimpleContainer(1), 0, 8, 8)
            slot.set(net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 4))
            val slotLines = listOf(slot.item.hoverName)
            val recipeLines = listOf(net.minecraft.world.item.Items.CRAFTING_TABLE.defaultInstance.hoverName)
            val noGpu = Runnable { error("This test observes the presentation plan, not GPU callbacks") }
            val queue = UiTooltipQueue()
            val nativeVisible = { editor.layout.mode == LayoutMode.USE && !editor.panel.blocksPointer(350.0, 240.0) }
            repeat(3) { // Closed book, no hovered page button, no matching ghost ingredient.
                queue.enqueue(slotLines, nativeVisible, noGpu)
                queue.enqueue(emptyList(), nativeVisible, noGpu)
                assertEquals(slotLines, queue.take()?.lines)
                assertNull(queue.take(), "only one tooltip candidate leaves the queue")
            }
            queue.enqueue(slotLines, nativeVisible, noGpu)
            queue.enqueue(recipeLines, { !editor.panel.blocksPointer(80.0, 60.0) }, noGpu)
            assertEquals(slotLines, queue.take()?.lines, "management-covered recipes cannot replace a native hint")
            queue.enqueue(slotLines, nativeVisible, noGpu)
            queue.enqueue(recipeLines, nativeVisible, noGpu)
            assertEquals(recipeLines, queue.take()?.lines, "only a real valid native recipe submission takes precedence")
            assertNull(queue.take())
        }
    }

    @Test
    fun `protection is an explicit subpage that owns native input until returning to use`() {
        val editor = Editor(settings())
        editor.safe = false
        editor.protect()
        assertFalse(editor.panel.isProtectionOpen)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        editor.safe = true; editor.protect()
        assertTrue(editor.panel.isProtectionOpen)
        assertEquals(LayoutMode.EDIT, editor.layout.mode)
        assertTrue(editor.panel.blocksInventoryInput(799.0, 599.0))
        editor.panel.toggleOpen(); editor.rebuild()
        assertTrue(editor.panel.isProtectionOpen)
        assertTrue(editor.panel.blocksInventoryInput(799.0, 599.0), "collapse does not end protection editing")
        editor.panel.toggleOpen(); editor.back()
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertTrue(editor.panel.isOpen)
        assertFalse(editor.panel.isProtectionOpen)
        assertFalse(editor.panel.blocksInventoryInput(799.0, 599.0))
        assertTrue(editor.buttons.any { it.message == text("open") })
        assertFalse(editor.buttons.any { it.message == Component.translatable("screen.latticeui.manage.back") })

        editor.protect()
        editor.panel.toggleOpen()
        assertFalse(editor.panel.isOpen)
        assertEquals(ManagementPage.PROTECTION, editor.panel.page)
        assertTrue(editor.panel.handleEscape(), "Esc explicitly exits the resident protection tool even when the panel is collapsed")
        assertEquals(ManagementPage.MAIN, editor.panel.page)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertFalse(editor.panel.blocksInventoryInput(799.0, 599.0))
    }

    @Test
    fun `compact protection management keeps actions and removes the transitional width height editor`() {
        val editor = Editor(settings(), 175, 145)
        val entry = editor.reveal(text("open"))
        assertNull(entry.tooltip, "entry has no risk warning")
        editor.protect(); editor.select(1)
        assertFalse(editor.buttons.any { it.message in listOf(text("save"), text("cancel"), text("edit"), text("risk_short"), Component.literal("Screen + Menu"), Component.translatable("screen.latticeui.reset")) })
        assertEquals(1, editor.buttons.count { it.message == Component.translatable("screen.latticeui.manage.back") })
        assertFalse(editor.buttons.any { it.message == Component.literal("+") || it.message == Component.literal("++") })
        editor.press("add")
        assertEquals(2, editor.settings.regions.size)
        assertEquals(UiRect(0.0, 0.0, 18.0, 18.0), editor.settings.regions.last().relativeBounds)
        editor.press("delete")
        assertEquals(1, editor.settings.regions.size)
        assertTrue(editor.settings.update("body", UiRect(0.0, 0.0, 177.0, 166.0)))
        editor.press("defaults")
        assertEquals(listOf(body), editor.settings.effectiveRegions)
        assertTrue(editor.settings.regions.none { it.modified })
        val reopened = settings()
        assertEquals(editor.settings.effectiveRegions, reopened.effectiveRegions)
    }

    @Test
    fun `disabled and read only protection stay at first level and enabling never reopens editing or access`() {
        val editor = Editor(settings(), 175, 145)
        val before = editor.layout.moduleViews
        editor.protect(); editor.back(); editor.press("disable")
        assertFalse(editor.settings.enabled)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertFalse(editor.panel.isProtectionOpen)
        assertEquals(UiRect(0.0, 0.0, 20.0, 20.0), editor.panel.sharedControlsBounds())
        assertFalse(editor.buttons.any { it.message == Component.translatable("screen.latticeui.manage.add.open") })
        assertFalse(editor.panel.blocksInventoryInput(170.0, 144.0))
        editor.press("enable")
        assertEquals(before, editor.layout.moduleViews)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertFalse(editor.panel.isProtectionOpen)
        assertFalse(editor.layout.moduleViews.any { it.type.isCarried })

        val readOnly = ScreenProtectionStore(root).open(null, key).also { it.updateGeometry(body, emptyMap()) }
        val readonlyEditor = Editor(readOnly)
        readonlyEditor.protect()
        assertEquals(ScreenProtectionWarning.NO_SCOPE, readOnly.warning)
        assertFalse(readonlyEditor.panel.isProtectionOpen)
        assertEquals(LayoutMode.USE, readonlyEditor.layout.mode)
        assertFalse(readonlyEditor.reveal(text("disable")).active)
        assertEquals(listOf(body), readOnly.effectiveRegions)
    }

    @Test
    fun `idle enabled or disabled overlay returns keys to native recipe search while waiting retains safe close`() {
        val editor = Editor(settings())
        editor.press("disable")
        val before = editor.layout.moduleViews
        val fontSet = FontSet(TextureManager(ResourceManager.Empty.INSTANCE), ResourceLocation.withDefaultNamespace("default"))
        val search = EditBox(Font({ fontSet }, false), 120, 18, Component.literal("Recipe search"))
        search.setFocused(true)
        assertTrue(search.canConsumeInput())
        if (!sharedOverlayOwnsCloseKey(false)) assertTrue(search.charTyped('e', 0))
        assertEquals("e", search.value)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertEquals(before, editor.layout.moduleViews)
        assertTrue(sharedOverlayOwnsCloseKey(true))
        editor.press("enable")
        if (!sharedOverlayOwnsCloseKey(false)) assertTrue(search.charTyped('e', 0))
        assertEquals("ee", search.value, "enabled overlay must also preserve native recipe key precedence")
        assertFalse(sharedOverlayOwnsCloseKey(false), "idle Esc belongs to native recipe navigation, not unconditional Screen close")
    }

    @Test
    fun `a committed protection release survives synchronous native geometry rebuild and leaves the next drag usable`() {
        val editor = Editor(settings()); editor.protect()
        editor.resizeAfterCommit = true
        assertTrue(editor.panel.mouseClicked(350.0, 250.0, 0))
        assertTrue(editor.panel.mouseDragged(355.0, 253.0, 0))
        assertTrue(editor.panel.mouseReleased(355.0, 253.0, 0))
        assertFalse(editor.panel.hasPointerCapture)
        assertFalse(editor.panel.mouseReleased(355.0, 253.0, 0), "a completed release must not be re-retired by the save's geometry rebuild")
        assertTrue(editor.panel.mouseClicked(355.0, 253.0, 0))
        assertTrue(editor.panel.mouseDragged(361.0, 257.0, 0))
        assertTrue(editor.panel.mouseReleased(361.0, 257.0, 0))
        assertEquals(UiRect(11.0, 7.0, 176.0, 166.0), editor.settings.regions.single().relativeBounds)
        assertEquals(editor.settings.effectiveRegions, settings().effectiveRegions)
    }

    @Test
    fun `protection drag keeps fractional grab offset previews only and saves on release without moving modules`() {
        val settings = settings()
        assertTrue(settings.update("body", UiRect(0.25, 0.5, 176.0, 166.0)))
        val editor = Editor(settings)
        val originalModules = editor.layout.moduleViews
        val original = settings.effectiveRegions.single()
        val bytes = Files.readAllBytes(ScreenProtectionStore(root).path(scope, key))
        editor.protect()
        val x = original.left + 17.0; val y = original.top + 13.0
        assertTrue(editor.panel.mouseClicked(x, y, 0))
        assertTrue(editor.panel.mouseDragged(x + 9.4, y - 3.2, 0))
        assertEquals(listOf(original), settings.effectiveRegions, "dragging must not change live constraints")
        assertArrayEquals(bytes, Files.readAllBytes(ScreenProtectionStore(root).path(scope, key)))
        assertTrue(editor.panel.mouseReleased(x + 9.4, y - 3.2, 0))
        assertEquals(UiRect(321.25, 214.5, 176.0, 166.0), settings.effectiveRegions.single())
        assertEquals(originalModules, editor.layout.moduleViews)
        assertEquals(UiRect(9.25, -2.5, 176.0, 166.0), settings.regions.single().relativeBounds)
        assertEquals(settings.effectiveRegions, settings().effectiveRegions)
    }

    @Test
    fun `escape collapse tool exit close and geometry changes cancel preview and swallow only its matching release`() {
        val cancellations: List<Pair<String, (Editor) -> Unit>> = listOf(
            "escape" to { editor: Editor -> assertTrue(editor.panel.handleEscape()) },
            "collapse" to { editor: Editor -> editor.panel.toggleOpen() },
            "exit" to { editor: Editor -> editor.panel.ui.back(); editor.rebuild() },
            "close" to { editor: Editor -> editor.panel.close() },
            "geometry" to { editor: Editor ->
                editor.settings.updateGeometry(body.translated(10.0, 0.0), emptyMap())
                editor.panel.syncGeometry(800, 600)
            },
            "resize" to { editor: Editor ->
                editor.width = 801
                editor.layout.resize(801, 600)
                editor.panel.syncGeometry(801, 600)
            },
        )
        for ((kind, cancel) in cancellations) {
            val store = ScreenProtectionStore(root.resolve("cancel-$kind"))
            val settings = store.open(scope, key).also { it.updateGeometry(body, emptyMap()) }
            val editor = Editor(settings); editor.protect()
            assertTrue(editor.panel.mouseClicked(350.0, 240.0, 0))
            assertTrue(editor.panel.mouseDragged(378.0, 251.0, 0))
            cancel(editor)
            assertFalse(editor.panel.hasPointerCapture)
            if (kind == "close") {
                assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0), "the closing host transfers the release fence")
                assertFalse(ClientModuleInputRetirement.consumeMouseRelease(0))
            } else {
                assertFalse(editor.panel.mouseReleased(378.0, 251.0, 1), "an unrelated release is not the cancelled gesture")
                assertTrue(editor.panel.mouseReleased(378.0, 251.0, 0))
            }
            assertFalse(editor.panel.mouseReleased(378.0, 251.0, 0), "matching release is swallowed exactly once")
            assertEquals(UiRect(0.0, 0.0, 176.0, 166.0), settings.regions.single().relativeBounds)
            assertFalse(Files.exists(store.path(scope, key)), "cancel must not create a protection snapshot")
        }
    }

    @Test
    fun `non finite drag or release cancels the entire protection gesture instead of saving its last normal preview`() {
        for (invalidOnDrag in listOf(true, false)) {
            for ((index, coordinate) in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).withIndex()) {
                val store = ScreenProtectionStore(root.resolve("non-finite-$invalidOnDrag-$index"))
                val settings = store.open(scope, key).also { it.updateGeometry(body, emptyMap()) }
                assertTrue(settings.update("body", UiRect(0.25, 0.5, 176.0, 166.0)))
                val file = store.path(scope, key)
                val bytes = Files.readAllBytes(file)
                val editor = Editor(settings); editor.protect()
                val before = settings.effectiveRegions
                val modules = editor.layout.moduleViews
                assertTrue(editor.panel.mouseClicked(350.0, 250.0, 0))
                assertTrue(editor.panel.mouseDragged(359.0, 254.0, 0))
                assertNotNull(editor.panel.ui.regionPreview)
                if (invalidOnDrag) assertTrue(editor.panel.mouseDragged(coordinate, 254.0, 0))
                else assertTrue(editor.panel.mouseReleased(359.0, coordinate, 0))
                assertFalse(editor.panel.hasPointerCapture)
                assertNull(editor.panel.ui.regionPreview)
                assertFalse(editor.panel.mouseReleased(359.0, 254.0, 1))
                assertEquals(invalidOnDrag, editor.panel.mouseReleased(359.0, 254.0, 0), "only the still-pending matching release is swallowed")
                assertFalse(editor.panel.mouseReleased(359.0, 254.0, 0))
                assertEquals(before, settings.effectiveRegions)
                assertEquals(modules, editor.layout.moduleViews)
                assertArrayEquals(bytes, Files.readAllBytes(file))
            }
        }
    }

    @Test
    fun `fully offscreen active protection has an explicit reachable recovery preserving its size and siblings`() {
        val settings = settings()
        val id = requireNotNull(settings.add(UiRect(1000.25, -2000.5, 4096.0, 101.5)))
        val before = settings.effectiveRegions
        val editor = Editor(settings)
        editor.protect(); editor.select(2)
        assertEquals(before, settings.effectiveRegions, "selection never repairs stored coordinates")
        editor.press("recover")
        assertEquals(body, settings.effectiveRegions.first())
        assertEquals(UiRect(0.0, 0.0, 4096.0, 101.5), settings.regions.single { it.id == id }.relativeBounds)
        assertEquals(settings.effectiveRegions, settings().effectiveRegions)
        assertFalse(editor.buttons.any { it.message == text("recover") })
    }

    @Test
    fun `overlap chooses the stable top region until a covered region is selected from the list and recipe overrides sleep while hidden`() {
        val settings = settings()
        val manual = requireNotNull(settings.add(UiRect(10.0, 10.0, 100.0, 100.0)))
        val editor = Editor(settings); editor.protect()
        assertTrue(editor.panel.mouseClicked(350.0, 250.0, 0))
        assertEquals(manual, editor.panel.ui.regionTarget)
        assertTrue(editor.panel.mouseReleased(350.0, 250.0, 0))
        editor.select(1)
        assertTrue(editor.panel.mouseClicked(350.0, 250.0, 0))
        assertEquals("body", editor.panel.ui.regionTarget)
        assertTrue(editor.panel.mouseDragged(354.0, 250.0, 0))
        assertEquals("body", editor.panel.ui.protectionOverlays.last().id)
        assertTrue(editor.panel.mouseReleased(354.0, 250.0, 0))
        assertEquals(UiRect(4.0, 0.0, 176.0, 166.0), settings.regions.single { it.id == "body" }.relativeBounds)
        assertEquals(UiRect(10.0, 10.0, 100.0, 100.0), settings.regions.single { it.id == manual }.relativeBounds)

        val book = UiRect(150.0, 217.0, 147.0, 166.0)
        settings.updateGeometry(body, linkedMapOf("body" to body, "recipe_book" to book))
        assertTrue(settings.update("recipe_book", UiRect(-152.0, 0.0, 147.0, 166.0)))
        editor.panel.syncGeometry(800, 600); editor.rebuild(); editor.select(2)
        assertEquals("recipe_book", editor.panel.ui.regionTarget)
        settings.updateGeometry(body, emptyMap())
        editor.panel.syncGeometry(800, 600); editor.rebuild()
        assertNull(editor.panel.ui.regionTarget)
        assertTrue(editor.panel.ui.protectionOverlays.none { it.id == "recipe_book" })
        assertTrue(settings.regions.single { it.id == "recipe_book" }.modified)
        settings.updateGeometry(body, linkedMapOf("body" to body, "recipe_book" to book))
        editor.panel.syncGeometry(800, 600)
        assertEquals(UiRect(160.0, 217.0, 147.0, 166.0), editor.panel.ui.protectionOverlays.single { it.id == "recipe_book" }.bounds)
    }

    @Test
    fun `step and drag save failures retain the previous live geometry file and modules then read only failure exits protection`() {
        val settings = settings()
        assertTrue(settings.update("body", UiRect(0.25, 0.5, 176.0, 166.0)))
        val editor = Editor(settings); editor.protect(); editor.select(1)
        val before = settings.effectiveRegions
        val modules = editor.layout.moduleViews
        val file = ScreenProtectionStore(root).path(scope, key)
        val bytes = Files.readAllBytes(file)
        FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                editor.step("width", "+")
                assertEquals(ScreenProtectionWarning.SAVE_FAILED, settings.warning)
                assertEquals(before, settings.effectiveRegions)
                assertArrayEquals(bytes, Files.readAllBytes(file))
                assertTrue(editor.panel.mouseClicked(350.0, 250.0, 0))
                assertTrue(editor.panel.mouseDragged(359.0, 250.0, 0))
                assertTrue(editor.panel.mouseReleased(359.0, 250.0, 0))
                assertEquals(before, settings.effectiveRegions)
                assertArrayEquals(bytes, Files.readAllBytes(file))
                assertEquals(modules, editor.layout.moduleViews)
            }
        }
        editor.step("width", "+")
        assertEquals(177.0, settings.regions.single().relativeBounds!!.width)
        assertNull(settings.warning)
        val external = Files.readAllBytes(file) + byteArrayOf(10)
        Files.write(file, external)
        editor.step("width", "+")
        assertEquals(ScreenProtectionWarning.EXTERNAL_CHANGE, settings.warning)
        assertEquals(177.0, settings.regions.single().relativeBounds!!.width)
        assertArrayEquals(external, Files.readAllBytes(file))
        assertFalse(editor.panel.isProtectionOpen)
        assertEquals(ManagementPage.MAIN, editor.panel.page)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertFalse(editor.reveal(text("disable")).active)
    }

    @Test
    fun `deleting body protection lets a bank slot win over the real underlying recipe button only on its visible target`() {
        val editor = Editor(settings())
        editor.protect(); editor.select(1); editor.press("delete"); editor.back()
        assertTrue(editor.settings.effectiveRegions.isEmpty())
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
        assertNotNull(bankTarget)
        var recipeOpen = false
        val recipeButton = Button.builder(Component.literal("Recipe book")) { recipeOpen = !recipeOpen }.bounds(317, 251, 20, 18).build()
        assertTrue(recipeButton.visible && recipeButton.active && recipeButton.isMouseOver(x, y))
        assertFalse(sharedOverlayNativeWidgetClick(bankTarget != null) { recipeButton.onClick(x, y); true })
        assertFalse(recipeOpen)
        val uncovered = Button.builder(Component.literal("Uncovered native control")) { recipeOpen = !recipeOpen }.bounds(650, 450, 20, 18).build()
        assertTrue(uncovered.visible && uncovered.active && uncovered.isMouseOver(655.0, 455.0))
        assertTrue(sharedOverlayNativeWidgetClick(display.visibleSlotIndices.any { display.hits(it, 655.0, 455.0) }) { uncovered.onClick(655.0, 455.0); true })
        assertTrue(recipeOpen)
        assertTrue(editor.settings.setEnabled(false))
        assertTrue(sharedOverlayNativeWidgetClick(editor.settings.enabled && bankTarget != null) { recipeButton.onClick(x, y); true })
        assertFalse(recipeOpen)
    }
}

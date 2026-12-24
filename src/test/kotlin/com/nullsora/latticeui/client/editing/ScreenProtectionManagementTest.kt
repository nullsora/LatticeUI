package com.nullsora.latticeui.client.editing
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.client.interaction.NativeRecipeKeyRoute
import com.nullsora.latticeui.client.interaction.NativeRecipeKeys
import com.nullsora.latticeui.client.interaction.sharedOverlayOwnsCloseKey
import com.nullsora.latticeui.client.rendering.InventorySlotDisplay
import com.nullsora.latticeui.client.rendering.UiTooltipQueue
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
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

/** Layout editing, reachable management actions and real protection files; not a woven Screen/GPU. */
class ScreenProtectionManagementTest {
    @TempDir lateinit var root: Path
    private val key = ScreenProtectionKey("net.minecraft.client.gui.screens.inventory.CraftingScreen", "net.minecraft.world.inventory.CraftingMenu")
    private val scope = LayoutEnvironment.multiplayer("protection-management.example")
    private val body = UiRect(312.0, 217.0, 176.0, 166.0)
    private fun text(name: String) = Component.translatable("screen.latticeui.protection.$name")
    private fun settings() = ScreenProtectionStore(root).open(scope, key).also { it.updateGeometry(body, emptyMap()) }

    private inner class Editor(val settings: ScreenProtectionSession, val width: Int = 800, val height: Int = 600) {
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(width, height); it.setProtectedRegions(settings.effectiveRegions) }
        val buttons = mutableListOf<Button>()
        val panel = ManagementPanel(layout, {}, {}, protection = settings,
            protectionTextHeight = { _, _ -> 18 },
            protectionChanged = ::protectionSaved, inputFont = ::nativeTestFont)
        private fun protectionSaved() {
            layout.setProtectedRegions(settings.effectiveRegions)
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
    }

    @Test
    fun `resolved UI escape preserves recipe screen close keys at a real bank hit while number and drop use the native bank parent`() {
        val editor = Editor(settings())
        assertTrue(sharedOverlayOwnsCloseKey(true), "a wait retains safe Close before UI navigation")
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
    fun `native geometry never creates panel hit surfaces even under the management menu`() {
        val editor = Editor(settings())
        val book = UiRect(152.0, 217.0, 150.0, 166.0)
        val tab = UiRect(124.0, 227.0, 28.0, 32.0)
        editor.panel.syncGeometry(body, mapOf("recipe_book" to book, "recipe_tabs:2" to tab), 800, 600)
        assertEquals(setOf(body, book, tab), editor.settings.effectiveRegions.toSet())
        editor.panel.toggleOpen()
        assertTrue(editor.panel.surfaceHits.isEmpty())
        for (region in editor.settings.effectiveRegions) {
            assertFalse(editor.panel.blocksInventoryInput(region.left + 1, region.top + 1))
            assertFalse(editor.panel.mouseClicked(region.left + 1, region.top + 1, 0))
        }
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertNull(editor.panel.inPlacePointerBounds)
        editor.panel.syncGeometry(body, emptyMap(), 800, 600)
        assertEquals(listOf(body), editor.settings.effectiveRegions)
    }

    @Test
    fun `only the per-screen switch remains and enabling does not reopen editing or access`() {
        val editor = Editor(settings(), 175, 145)
        val before = editor.layout.moduleViews
        assertEquals(ManagementPage.MAIN, editor.panel.page)
        assertFalse(editor.buttons.any { it.message == text("open") })
        editor.press("disable")
        assertFalse(editor.settings.enabled)
        assertFalse(settings().enabled)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertTrue(editor.panel.sharedDisplayModules().isEmpty())
        assertFalse(editor.buttons.any { it.message == Component.translatable("screen.latticeui.manage.add.open") })
        assertFalse(editor.panel.blocksInventoryInput(170.0, 144.0))
        editor.press("enable")
        assertTrue(settings().enabled)
        assertEquals(before, editor.layout.moduleViews)
        assertEquals(LayoutMode.USE, editor.layout.mode)
        assertFalse(editor.layout.moduleViews.any { it.type.isCarried })

        val readOnly = ScreenProtectionStore(root).open(null, key).also { it.updateGeometry(body, emptyMap()) }
        val readonlyEditor = Editor(readOnly)
        assertEquals(ScreenProtectionWarning.NO_SCOPE, readOnly.warning)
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
}

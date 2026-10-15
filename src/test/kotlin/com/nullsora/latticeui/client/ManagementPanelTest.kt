package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutScope
import com.nullsora.latticeui.layout.LayoutStore
import com.nullsora.latticeui.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.components.Button
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundManager
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.neoforged.fml.loading.LoadingModList
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import sun.misc.Unsafe

class ManagementPanelTest {
    @TempDir lateinit var root: Path
    private fun click(panel: ManagementPanel, button: Button) {
        assertTrue(button.visible && button.active, "test action must be reachable: ${button.message}")
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(button.x + 1.0, button.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(button.x + 1.0, button.y + 1.0, 0))
    }

    @Test
    fun `blank module editing owns its press and cancelled release after returning to use`() {
        val layout = LayoutSession().also { it.resize(800, 600) }
        val panel = ManagementPanel(layout, {}, {})
        panel.rebuild(800, 600) { it }
        assertTrue(panel.toggleEditMode(true, false))
        assertFalse(layout.hasVisibleModuleAt(799.0, 599.0))
        assertTrue(panel.mouseClicked(799.0, 599.0, 0), "edit blank is an input owner, not native stock")
        assertTrue(panel.hasPointerCapture)
        assertFalse(layout.hasInputCapture, "blank capture does not manufacture a module drag")
        assertTrue(panel.toggleEditMode(true, false))
        assertEquals(LayoutMode.USE, layout.mode)
        assertFalse(panel.hasPointerCapture)
        assertFalse(panel.mouseReleased(799.0, 599.0, 1))
        assertTrue(panel.mouseReleased(799.0, 599.0, 0), "native release is still fenced after UI capture was cleared")
        assertFalse(panel.mouseReleased(799.0, 599.0, 0))
    }

    @Test
    fun `module entry rejects inventory waits without queueing a later mode or navigation change`() {
        val layout = LayoutSession().also { it.resize(800, 600) }
        val panel = ManagementPanel(layout, {}, {})
        val buttons = mutableListOf<Button>()
        fun rebuild() { buttons.clear(); panel.rebuild(800, 600) { it.also(buttons::add) } }
        panel.toggleOpen(); rebuild()
        click(panel, buttons.single { it.message == Component.translatable("screen.latticeui.manage.add.open") }); rebuild()
        assertFalse(panel.toggleEditMode(true, false, waiting = true))
        assertEquals(LayoutMode.USE, layout.mode)
        assertEquals(ManagementPage.ADD, panel.page)
        assertTrue(panel.isOpen)
        rebuild()
        assertEquals(LayoutMode.USE, layout.mode, "no delayed entry after the barrier clears")
        assertTrue(panel.toggleEditMode(true, false, waiting = false))
        assertEquals(LayoutMode.EDIT, layout.mode)
        assertEquals(ManagementPage.MAIN, panel.page)
        assertTrue(panel.toggleEditMode(false, true, waiting = true), "leaving editing never operates the held stock")
        assertEquals(LayoutMode.USE, layout.mode)
        assertFalse(panel.isOpen)
        panel.toggleOpen(); rebuild()
        assertEquals(ManagementPage.MAIN, panel.page)
    }

    @Test
    fun `invalidated settings retire their old native widgets immediately and cannot edit a replacement with the same saved id`() {
        for ((replaceSameId, boundary) in listOf(false to 0, false to 1, false to 2, true to 0, true to 1, true to 2)) {
            val store = LayoutStore(root.resolve("layout-$replaceSameId-$boundary"))
            val layout = store.open(LayoutScope.singleplayer(root.resolve("world")), LayoutKind.BACKPACK,
                listOf(ModuleType.INVENTORY_CRAFTING)).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            val exported = store.exportLayout(layout)
            require(exported is LayoutTransferResult.Exported)
            val panel = ManagementPanel(layout, {}, {})
            val buttons = mutableListOf<Button>()
            fun rebuild() { buttons.clear(); panel.rebuild(800, 600) { it.also(buttons::add) } }
            panel.toggleOpen(); rebuild()
            click(panel, buttons.single { it.message == Component.translatable("screen.latticeui.manage.settings") }); rebuild()
            val originalId = requireNotNull(panel.gridReferenceInstanceId)
            click(panel, panel.inPlaceWidgets.filterIsInstance<Button>().first { it.message.string.endsWith(" ▾") })
            val oldVertical = panel.inPlaceWidgets.filterIsInstance<Button>().single { it.message == Component.translatable(ModuleType.INVENTORY_CRAFTING.variants[1].titleTranslationKey) }
            assertTrue(oldVertical.visible && oldVertical.active)
            oldVertical.setFocused(true)
            assertTrue(panel.capturePointerIfInside(oldVertical.x + 1.0, oldVertical.y + 1.0, 0))
            if (replaceSameId) {
                assertTrue(store.importLayout(layout, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
                assertEquals(originalId, layout.moduleViews.single().instanceId)
            } else {
                assertTrue(layout.removeModule(originalId))
                assertTrue(layout.addModule(ModuleType.INVENTORY_CRAFTING) != null)
            }
            // No rebuild: all native input boundaries must retire an obsolete child now.
            when (boundary) {
                0 -> panel.validation()
                1 -> assertTrue(panel.mouseDragged(oldVertical.x + 2.0, oldVertical.y + 2.0, 0))
                else -> assertTrue(panel.mouseReleased(oldVertical.x + 2.0, oldVertical.y + 2.0, 0))
            }
            assertFalse(oldVertical.visible)
            assertFalse(oldVertical.isFocused)
            assertEquals(null, oldVertical.tooltip)
            assertFalse(withNativeWidgetAudio { oldVertical.mouseClicked(oldVertical.x + 1.0, oldVertical.y + 1.0, 0) })
            assertEquals("horizontal", layout.moduleViews.single().variantId)
            assertEquals(null, panel.gridReferenceInstanceId)
            assertEquals(ManagementPage.MAIN, panel.page)
            assertEquals(boundary != 2, panel.mouseReleased(oldVertical.x + 1.0, oldVertical.y + 1.0, 0))
            rebuild()
            assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.back") })
        }
    }

    @Test
    fun `valid settings target survives committed properties collapse and scroll and continues editing the same saved module`() {
        val store = LayoutStore(root.resolve("valid-target"))
        val scope = LayoutScope.singleplayer(root.resolve("world"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CRAFTING))
            .also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { store.saveEdit(layout) })
        val buttons = mutableListOf<Button>()
        fun rebuild() { buttons.clear(); panel.rebuild(800, 600) { it.also(buttons::add) } }
        fun reveal(message: Component): Button {
            repeat(100) {
                rebuild()
                val target = buttons.single { it.message == message }
                if (target.visible) return target
                panel.mouseScrolled(300.0, 90.0, if (target.y < 28) 1.0 else -1.0)
            }
            error("Unreachable native action: $message")
        }
        panel.toggleOpen(); rebuild()
        click(panel, reveal(Component.translatable("screen.latticeui.manage.settings")))
        val id = requireNotNull(panel.gridReferenceInstanceId)
        chooseInPlace(panel, Component.translatable(ModuleType.INVENTORY_CRAFTING.variants[1].titleTranslationKey))
        assertEquals("vertical", layout.moduleViews.single().variantId)
        assertFalse(panel.isOpen)
        panel.toggleOpen(); rebuild()
        assertEquals(ManagementPage.MAIN, panel.page)
        assertEquals(id, panel.gridReferenceInstanceId)
        click(panel, reveal(Component.translatable("screen.latticeui.manage.settings")))
        chooseInPlace(panel, Component.translatable(ModuleType.INVENTORY_CRAFTING.variants[0].titleTranslationKey))
        assertEquals(id, panel.gridReferenceInstanceId)
        val reopened = store.open(scope, LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CRAFTING))
        assertEquals(id, reopened.moduleViews.single().instanceId)
        assertEquals("horizontal", reopened.moduleViews.single().variantId)
    }

    @Test
    fun `visible settings entry collapses into in place editing without losing the scrolled management list`() {
        val layout = LayoutSession().also { it.resize(400, 180); it.setMode(LayoutMode.EDIT) }
        val panel = ManagementPanel(layout, {}, {})
        val buttons = mutableListOf<Button>()
        fun rebuild() { buttons.clear(); panel.rebuild(400, 180) { it.also(buttons::add) } }
        panel.toggleOpen(); rebuild()
        val key = Component.translatable("screen.latticeui.manage.settings")
        var target: Button? = null
        repeat(20) {
            if (target != null) return@repeat
            panel.mouseScrolled(300.0, 90.0, -1.0); rebuild()
            target = buttons.lastOrNull { it.message == key && it.visible && it.active }
        }
        val selected = requireNotNull(target)
        val before = buttons.filter { it.visible }.map { it.message to it.y }
        click(panel, selected)
        assertFalse(panel.isOpen)
        val targetId = requireNotNull(panel.gridReferenceInstanceId)
        panel.toggleOpen(); rebuild() // The same gear action restores the retained management list.
        assertTrue(panel.isOpen)
        assertEquals(ManagementPage.MAIN, panel.page)
        assertEquals(targetId, panel.gridReferenceInstanceId)
        assertEquals(before, buttons.filter { it.visible }.map { it.message to it.y })
    }

    @Test
    fun `collapsing a management subpage retains its navigation and swallows the cancelled matching release`() {
        val session = LayoutSession().also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        var closed = false
        val panel = ManagementPanel(session, {}, {}, closeScreen = { closed = true })
        val buttons = mutableListOf<Button>()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        panel.toggleOpen(); rebuild()
        val add = buttons.single { it.message == Component.translatable("screen.latticeui.manage.add.open") }
        assertTrue(add.visible && add.active)
        click(panel, add)
        rebuild()
        assertTrue(panel.capturePointerIfInside(100.0, 15.0, 0))
        val before = buttons.map { it.message }
        panel.toggleOpen()
        assertFalse(panel.blocksPointer(add.x + 1.0, add.y + 1.0), "hidden panel stops hit testing immediately")
        assertTrue(panel.releasePointerCapture(0), "cancelled capture owns its later matching release")
        rebuild()
        assertTrue(buttons.isEmpty())
        panel.toggleOpen(); rebuild()
        assertEquals(before, buttons.map { it.message }, "reopening does not return to the module list")
        val back = buttons.single { it.message == Component.translatable("screen.latticeui.manage.back") }
        assertTrue(back.visible)
        assertTrue(back.y > 500, "the only back control is the fixed footer")
        click(panel, back)
        rebuild()
        assertTrue(panel.isOpen)
        assertFalse(closed)
        assertEquals(LayoutMode.EDIT, session.mode)
    }

    @Test
    fun `all management subpages preserve scroll valid targets and transfer selection while hidden widgets lose focus and confirmations`() {
        val layout = LayoutSession().also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val panel = ManagementPanel(layout, {}, {}, exportFileName = { "layout.json" },
            listTransferFiles = { listOf("candidate.json") })
        val buttons = mutableListOf<Button>()
        fun rebuild() { buttons.clear(); panel.rebuild(400, 220) { it.also(buttons::add) } }
        fun reveal(component: Component, occurrence: Int = 0): Button {
            repeat(100) {
                rebuild()
                val target = buttons.filter { it.message == component }[occurrence]
                if (target.visible) return target
                panel.mouseScrolled(300.0, 90.0, if (target.y < 28) 1.0 else -1.0)
            }
            error("Unreachable button: $component")
        }
        fun press(key: String) = click(panel, reveal(Component.translatable(key)))
        panel.toggleOpen(); rebuild()
        val pages = listOf("screen.latticeui.manage.add.open", "screen.latticeui.transfer.open")
        for (entry in pages) {
            press(entry)
            if (entry == "screen.latticeui.transfer.open") {
                click(panel, reveal(Component.literal("candidate.json")))
                press("screen.latticeui.transfer.import")
            }
            rebuild()
            val before = buttons.filter { it.visible }.map { it.message to it.y }
            val target = panel.gridReferenceInstanceId
            val oldWidgets = buttons.toList()
            oldWidgets.first { it.visible }.setFocused(true)
            panel.toggleOpen()
            assertTrue(oldWidgets.none { it.visible || it.isFocused })
            rebuild()
            assertFalse(panel.blocksPointer(300.0, 90.0))
            panel.toggleOpen(); rebuild()
            assertEquals(target, panel.gridReferenceInstanceId)
            val after = buttons.filter { it.visible }.map { it.message to it.y }
            if (entry != "screen.latticeui.transfer.open") assertEquals(before, after)
            else {
                assertTrue(buttons.any { it.message == Component.literal("● candidate.json") })
                assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.transfer.confirm") })
            }
            press("screen.latticeui.manage.back")
        }
        click(panel, reveal(Component.translatable("screen.latticeui.manage.settings"), 1))
        val id = requireNotNull(panel.gridReferenceInstanceId)
        assertTrue(layout.removeModule(id))
        panel.toggleOpen(); rebuild()
        assertEquals(null, panel.gridReferenceInstanceId)
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.back") })
    }

    @Test
    fun `public management stays reachable when its saved control conflicts with a host without rewriting the control`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        val before = session.moduleViews.single()
        val panel = ManagementPanel(session, {}, {})
        assertEquals(before.displayBounds, panel.sharedControlsBounds())
        session.setProtectedBounds(UiRect(0.0, 0.0, 176.0, 166.0))
        val collapsed = session.moduleViews.single()
        assertTrue(collapsed.isTemporarilyCollapsed)
        assertEquals(UiRect(0.0, 0.0, 36.0, 63.0), panel.sharedControlsBounds())
        panel.toggleOpen()
        val buttons = mutableListOf<Button>()
        panel.rebuild(800, 600, controls = panel.sharedControlsBounds()) { it.also(buttons::add) }
        assertTrue(panel.blocksPointer(100.0, 20.0))
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.reset") })
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.manage.close") })
        assertEquals(before.gridOffset, session.moduleViews.single().gridOffset)
        assertEquals(before.anchor, session.moduleViews.single().anchor)
        session.setProtectedBounds(UiRect(312.0, 217.0, 176.0, 166.0))
        assertEquals(before.displayBounds, panel.sharedControlsBounds())
        assertEquals(before, session.moduleViews.single())
    }

    @Test
    fun `public editing blocks inventory everywhere while use leaves unrelated native GUI and panel blank has one target`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        val panel = ManagementPanel(session, {}, {})
        assertFalse(panel.blocksInventoryInput(400.0, 300.0))
        panel.toggleOpen()
        panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it }
        assertTrue(panel.blocksInventoryInput(100.0, 15.0)) // opaque panel, including blank header
        assertTrue(panel.capturePointerIfInside(100.0, 15.0, 0))
        assertTrue(panel.hasPointerCapture)
        assertFalse(panel.capturePointerIfInside(400.0, 300.0, 0))
        panel.releasePointerCapture(0)
        assertFalse(panel.blocksInventoryInput(400.0, 300.0))
        assertTrue(panel.toggleEditMode(cursorEmpty = true, nativeGestureActive = false))
        assertTrue(panel.blocksInventoryInput(400.0, 300.0)) // native slots
        assertTrue(panel.blocksInventoryInput(600.0, 200.0)) // native widget/recipe-book
        assertTrue(panel.blocksInventoryInput(799.0, 599.0)) // outside-drop path
        panel.cancelInput()
        assertTrue(panel.blocksInventoryInput(400.0, 300.0))
        panel.toggleEditMode(cursorEmpty = true, nativeGestureActive = false)
        assertFalse(panel.blocksInventoryInput(400.0, 300.0))
    }

    @Test
    fun `public layout edit entry requires empty cursor and a completed native gesture without changing active modules`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY).also {
            it.setProtectedBounds(UiRect(312.0, 217.0, 176.0, 166.0))
            it.resize(800, 600)
        }
        val box = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val before = session.moduleViews
        var nativeInputCleared = 0
        val panel = ManagementPanel(session, {}, { nativeInputCleared++ })
        assertFalse(panel.toggleEditMode(cursorEmpty = false, nativeGestureActive = false))
        assertFalse(panel.toggleEditMode(cursorEmpty = true, nativeGestureActive = true))
        assertEquals(LayoutMode.USE, session.mode)
        assertEquals(before, session.moduleViews)
        assertEquals(0, nativeInputCleared)
        assertTrue(panel.toggleEditMode(cursorEmpty = true, nativeGestureActive = false))
        assertEquals(LayoutMode.EDIT, session.mode)
        assertEquals(box, session.moduleViews.single { it.instanceId == box.instanceId })
        assertTrue(panel.toggleEditMode(cursorEmpty = false, nativeGestureActive = true)) // exit is always safe
        assertEquals(LayoutMode.USE, session.mode)
        assertEquals(before, session.moduleViews)
    }

    @Test
    fun `management keeps module and instance settings without global carried title switches`() {
        val session = LayoutSession(availableTypes = listOf(
            ModuleType.INVENTORY_MAIN, ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER,
        )).also { it.resize(900, 700) }
        val main = session.moduleViews.single()
        val shulker = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        val globalSwitches = listOf(
            "screen.latticeui.shulker.default_title_on", "screen.latticeui.shulker.default_title_off",
            "screen.latticeui.ender.default_title_on", "screen.latticeui.ender.default_title_off",
        ).map { Component.translatable(it) }
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(900, 700, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
            assertFalse(buttons.any { it.message in globalSwitches })
        }
        fun press(key: String) = click(panel, buttons.single { it.message == Component.translatable(key) })
        rebuild()
        assertEquals(1, buttons.count { it.message == Component.translatable("screen.latticeui.manage.settings") })
        assertEquals(2, buttons.count { it.message == Component.translatable("screen.latticeui.carried_container.end") })
        session.setMode(LayoutMode.EDIT)
        rebuild()
        assertTrue(buttons.single { it.message == Component.translatable("screen.latticeui.manage.hide") }.active)
        for ((index, container) in listOf(shulker, ender).withIndex()) {
            val settings = buttons.filter { it.message == Component.translatable("screen.latticeui.manage.settings") }
            assertEquals(3, settings.size)
            click(panel, settings[index + 1])
            rebuild()
            chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled"))
            assertEquals("untitled", session.moduleViews.single { it.instanceId == container.instanceId }.variantId)
            panel.toggleOpen()
            rebuild()
        }
        assertEquals(main, session.moduleViews.single { it.instanceId == main.instanceId })
    }

    @Test
    fun `parallel carried management ends and removes only the selected module while its siblings remain usable`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER))
            .also { it.resize(900, 700) }
        val a = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val b = session.activateCarriedContainer(session.planCarriedContainerOpen(false)!!)!!
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        val actions = mutableListOf<Pair<String, Boolean>>()
        val buttons = mutableListOf<Button>()
        val panel = ManagementPanel(session, {}, {}, endCarriedContainer = { id, remember ->
            actions += id to remember
            session.endCarriedContainer(id, remember)
        })
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(900, 700, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        val ends = buttons.filter { it.message == Component.translatable("screen.latticeui.carried_container.end") }
        assertEquals(3, ends.size)
        click(panel, ends[1])
        assertEquals(listOf(b.instanceId to true), actions)
        assertEquals(listOf(a.instanceId, ender.instanceId), session.moduleViews.map { it.instanceId })
        assertEquals(a.displayBounds, session.moduleViews.first().displayBounds)
        assertEquals(ender.displayBounds, session.moduleViews.last().displayBounds)
        assertEquals(1, session.shulkerPositions.size)
        assertEquals(null, session.enderPosition)
        session.setMode(LayoutMode.EDIT)
        rebuild()
        val removes = buttons.filter { it.message == Component.translatable("screen.latticeui.manage.remove") }
        assertEquals(2, removes.size)
        click(panel, removes[0])
        assertEquals(listOf(b.instanceId to true, a.instanceId to false), actions)
        assertEquals(listOf(ender.instanceId), session.moduleViews.map { it.instanceId })
        assertEquals(ender.displayBounds, session.moduleViews.single().displayBounds)
        assertEquals(1, session.shulkerPositions.size) // explicit removal does not add A's preference
        assertEquals(null, session.enderPosition)
    }

    @Test
    fun `active carried container ends in use but removal is edit only and discards position`() {
        for (type in listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)) {
        val session = LayoutSession(availableTypes = listOf(type)).also { it.resize(900, 700) }
        val container = session.activateCarriedContainer(session.planCarriedContainerOpen(true, type)!!)!!
        val buttons = mutableListOf<Button>()
        val actions = mutableListOf<Pair<String, Boolean>>()
        val panel = ManagementPanel(session, {}, {}, endCarriedContainer = { id, remember ->
            actions += id to remember
            session.endCarriedContainer(id, remember)
        })
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(900, 700, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        fun press(key: String) = click(panel, buttons.single { it.message == Component.translatable(key) })
        rebuild()
        assertEquals(1, buttons.count { it.message == Component.translatable("screen.latticeui.carried_container.end") })
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.remove") })
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.hide") ||
            it.message == Component.translatable("screen.latticeui.manage.recover") ||
            it.message == Component.translatable("screen.latticeui.manage.settings") })
        session.setMode(LayoutMode.EDIT)
        rebuild()
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.carried_container.end") })
        assertEquals(1, buttons.count { it.message == Component.translatable("screen.latticeui.manage.remove") })
        press("screen.latticeui.manage.settings")
        rebuild()
        chooseInPlace(panel, Component.translatable("screen.latticeui.carried_container.untitled"))
        assertEquals("untitled", session.moduleViews.single { it.instanceId == container.instanceId }.variantId)
        panel.toggleOpen()
        rebuild()
        press("screen.latticeui.manage.remove")
        assertEquals(listOf(container.instanceId to false), actions)
        assertTrue(session.moduleViews.none { it.type.isCarried })
        assertTrue(session.shulkerPositions.isEmpty())
        assertEquals(null, session.enderPosition)

        session.setMode(LayoutMode.USE)
        val reopened = session.activateCarriedContainer(session.planCarriedContainerOpen(true, type)!!)!!
        rebuild()
        press("screen.latticeui.carried_container.end")
        assertEquals(listOf(container.instanceId to false, reopened.instanceId to true), actions)
        assertTrue(session.moduleViews.none { it.type.isCarried })
        if (type == ModuleType.CARRIED_SHULKER) assertEquals(1, session.shulkerPositions.size)
        else assertTrue(session.enderPosition != null && session.shulkerPositions.isEmpty())
        }
    }
    @Test
    fun `crafting settings offer horizontal and vertical and switch without size controls`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CRAFTING)).also { it.resize(800, 600) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        assertFalse(buttons.single { it.message == Component.translatable("screen.latticeui.manage.settings") }.active)
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.back") }, "USE never opens an independent read-only settings page")
        assertTrue(panel.toggleEditMode(true, false)); rebuild()
        // A new edit session starts at first level, retaining the current list page.
        click(panel, buttons.single { it.message == Component.translatable("screen.latticeui.manage.settings") })
        rebuild()
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val variants = crafting.type.variants
        assertEquals(listOf("horizontal", "vertical"), variants.map { it.stableId })
        assertTrue(panel.inPlaceNumberFields.isEmpty())
        chooseInPlace(panel, Component.translatable(variants[1].titleTranslationKey))
        rebuild()
        assertEquals("vertical", session.moduleViews.single { it.instanceId == crafting.instanceId }.variantId)
        chooseInPlace(panel, Component.translatable(variants[0].titleTranslationKey))
        assertEquals("horizontal", session.moduleViews.single().variantId)
    }

    @Test
    fun `crafting variant button rejects a footprint that cannot fit without changing the selection`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CRAFTING))
            .also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val footprint = requireNotNull(session.visibleModuleViews.single().displayBounds)
        session.setProtectedRegions(listOf(UiRect(footprint.left, footprint.bottom + 1, footprint.width, 1.0)))
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        click(panel, buttons.single { it.message == Component.translatable("screen.latticeui.manage.settings") })
        rebuild()
        val before = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        chooseInPlace(panel, Component.translatable(before.type.variants[1].titleTranslationKey))
        rebuild()
        assertEquals(before, session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING })
        assertTrue(panel.inPlaceWidgets.filterIsInstance<Button>().first().message.string.contains(before.type.variants[0].titleTranslationKey))
    }
    @Test
    fun `add page lists every optional type once and restores the management page`() {
        val session = LayoutSession().also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        fun button(key: String) = buttons.single { it.message == Component.translatable(key) }
        rebuild()
        assertTrue(button("screen.latticeui.manage.next").active)
        assertFalse(buttons.any { it.message == Component.translatable(ModuleType.INVENTORY_MAIN.addTranslationKey) })
        click(panel, button("screen.latticeui.manage.next"))
        rebuild()
        assertTrue(button("screen.latticeui.manage.next").active)
        click(panel, button("screen.latticeui.manage.next"))
        rebuild()
        assertFalse(button("screen.latticeui.manage.next").active)
        click(panel, button("screen.latticeui.manage.add.open"))
        rebuild()
        assertEquals(6, session.moduleTypes.size)
        for (type in session.moduleTypes) {
            assertFalse(button(type.addTranslationKey).active) // Existing singletons cannot be duplicated.
        }
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.settings") })
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.reset") })
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.manage.back") })
        click(panel, button("screen.latticeui.manage.back"))
        rebuild()
        assertFalse(button("screen.latticeui.manage.next").active) // List pagination survived navigation.
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.transfer.open") })
        click(panel, button("screen.latticeui.transfer.open"))
        rebuild()
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.transfer.import") })
        click(panel, button("screen.latticeui.manage.back"))
        rebuild()
        assertFalse(button("screen.latticeui.manage.next").active)

        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        assertTrue(session.removeModule(equipment.instanceId))
        rebuild()
        click(panel, button("screen.latticeui.manage.add.open"))
        rebuild()
        assertTrue(button(ModuleType.INVENTORY_EQUIPMENT.addTranslationKey).active)
        assertFalse(button(ModuleType.INVENTORY_OFFHAND.addTranslationKey).active)
        click(panel, button(ModuleType.INVENTORY_EQUIPMENT.addTranslationKey))
        rebuild()
        assertEquals(1, session.moduleViews.count { it.type == ModuleType.INVENTORY_EQUIPMENT })
        assertFalse(button(ModuleType.INVENTORY_EQUIPMENT.addTranslationKey).active)
    }

    @Test
    fun `add page remains scrollable at narrow sizes while footer and controls stay unobstructed`() {
        val session = LayoutSession().also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(175, 145, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        click(panel, buttons.single { it.message == Component.translatable("screen.latticeui.manage.add.open") })
        val seen = mutableSetOf<Component>()
        repeat(16) {
            rebuild()
            seen += buttons.filter { it.visible }.map { it.message }
            assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.manage.back") })
            assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.reset") })
            assertTrue(panel.blocksPointer(100.0, 45.0))
            assertFalse(panel.blocksPointer(18.0, 20.0))
            panel.mouseScrolled(100.0, 45.0, -1.0)
        }
        assertTrue(session.moduleTypes.all { Component.translatable(it.addTranslationKey) in seen })
        assertTrue(panel.blocksPointer(100.0, 120.0))
    }

    @Test
    fun `equipment settings expose three explicit choices without size buttons`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_EQUIPMENT)).also { it.resize(800, 600) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        assertFalse(buttons.single { it.message == Component.translatable("screen.latticeui.manage.settings") }.active)
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.back") })
        assertTrue(panel.toggleEditMode(true, false)); rebuild()
        click(panel, buttons.first { it.message == Component.translatable("screen.latticeui.manage.settings") }); rebuild()
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val variants = equipment.type.variants
        assertEquals(3, variants.size)
        assertTrue(panel.inPlaceNumberFields.isEmpty())
        chooseInPlace(panel, Component.translatable(variants[1].titleTranslationKey))
        rebuild()
        assertEquals(variants[1].stableId, session.moduleViews.single { it.instanceId == equipment.instanceId }.variantId)
        chooseInPlace(panel, Component.translatable(variants[2].titleTranslationKey))
        rebuild()
        assertEquals(variants[2].stableId, session.moduleViews.single { it.instanceId == equipment.instanceId }.variantId)
        panel.toggleOpen()
        rebuild()
        assertEquals(ManagementPage.MAIN, panel.page)
    }

    @Test
    fun `equipment variant that cannot fit leaves the old selection intact`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_EQUIPMENT)).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val footprint = requireNotNull(session.visibleModuleViews.single().displayBounds)
        session.setProtectedRegions(listOf(UiRect(footprint.right + 1, footprint.top, 1.0, footprint.height)))
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        click(panel, buttons.first { it.message == Component.translatable("screen.latticeui.manage.settings") })
        rebuild()
        chooseInPlace(panel, Component.translatable(equipment.type.variants[1].titleTranslationKey))
        rebuild()
        assertEquals(equipment.variantId,
            session.moduleViews.single { it.instanceId == equipment.instanceId }.variantId)
        assertTrue(panel.inPlaceWidgets.filterIsInstance<Button>().first().message.string.contains(equipment.type.variants[0].titleTranslationKey))
    }
}

/** Opens and selects the actual finite native-button popup through its visible pointer path. */
internal fun chooseInPlace(panel: ManagementPanel, option: Component, field: Int = 0) {
    fun click(widget: Button) {
        assertTrue(widget.visible && widget.active, "choice must be visible: ${widget.message}")
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(widget.x + 1.0, widget.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(widget.x + 1.0, widget.y + 1.0, 0))
    }
    click(panel.inPlaceWidgets.filterIsInstance<Button>().filter { it.message.string.endsWith(" ▾") }[field])
    click(panel.inPlaceWidgets.filterIsInstance<Button>().single { it.message.string.removeSuffix(" ◂") == option.string })
}

internal fun nativeTestFont(): net.minecraft.client.gui.Font {
    val fontSet = net.minecraft.client.gui.font.FontSet(
        net.minecraft.client.renderer.texture.TextureManager(net.minecraft.server.packs.resources.ResourceManager.Empty.INSTANCE),
        net.minecraft.resources.ResourceLocation.withDefaultNamespace("default"))
    return net.minecraft.client.gui.Font({ fontSet }, false)
}

/** Replace only the audio system boundary. Dispatch uses the actual Button.mouseClicked implementation. */
internal fun <T> withNativeWidgetAudio(action: () -> T): T = NativeWidgetAudio.run(action)

private object NativeWidgetAudio {
    private class SilentSoundManager : SoundManager(null) {
        override fun play(sound: SoundInstance) = Unit
    }
    private val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
    private val instance = Minecraft::class.java.getDeclaredField("instance").also { it.isAccessible = true }
    private val client = kotlin.run {
        if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        // Neither Minecraft nor SoundManager constructors run: no window, GPU, sound engine or inventory.
        val value = unsafe.allocateInstance(Minecraft::class.java)
        val sound = unsafe.allocateInstance(SilentSoundManager::class.java)
        Minecraft::class.java.getDeclaredField("soundManager").also { it.isAccessible = true }.set(value, sound)
        value
    }

    fun <T> run(action: () -> T): T = synchronized(this) {
        val previous = instance.get(null)
        instance.set(null, client)
        try { action() } finally { instance.set(null, previous) }
    }
}

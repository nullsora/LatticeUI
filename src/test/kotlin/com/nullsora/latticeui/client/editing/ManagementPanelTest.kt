package com.nullsora.latticeui.client.editing
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement

import com.nullsora.latticeui.client.support.chooseInPlace
import com.nullsora.latticeui.client.support.matchesInPlaceOption
import com.nullsora.latticeui.client.support.openModuleProperties
import com.nullsora.latticeui.client.support.projectModuleTitle
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER
import org.lwjgl.glfw.GLFW.GLFW_RELEASE
import java.nio.file.Files
import java.nio.file.Path

class ManagementPanelTest {
    @TempDir lateinit var root: Path
    private fun click(panel: ManagementPanel, button: net.minecraft.client.gui.components.AbstractWidget) {
        assertTrue(button.visible && button.active, "test action must be reachable: ${button.message}")
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(button.x + 1.0, button.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(button.x + 1.0, button.y + 1.0, 0))
    }

    private fun select(panel: ManagementPanel, layout: LayoutSession, id: String, width: Int = 800, height: Int = 600) {
        if (panel.isOpen) panel.toggleOpen()
        panel.syncGeometry(width, height)
        panel.openModuleProperties(projectModuleTitle(layout.visibleModuleViews, id, width, height))
        panel.rebuild(width, height) { it }
        assertEquals(id, panel.gridReferenceInstanceId)
    }

    @Test
    fun `backpack menu opens vanilla inventory only after its matching action and ends pointer capture first`() = withNativeWidgetAudio {
        val label = Component.translatable("screen.latticeui.controls.show_vanilla_inventory")
        var opened = 0
        for (kind in LayoutKind.entries) {
            val layout = LayoutSession(kind, listOf(ModuleType.INVENTORY_CONTROLS)).also { it.resize(800, 600) }
            lateinit var panel: ManagementPanel
            val buttons = mutableListOf<Button>()
            fun rebuild() {
                buttons.clear()
                panel.rebuild(800, 600) { it.also(buttons::add) }
            }
            panel = ManagementPanel(layout, ::rebuild, {}, openVanillaInventory = {
                assertFalse(panel.hasPointerCapture)
                assertFalse(layout.hasInputConsumption)
                opened++
            })
            panel.toggleOpen()
            rebuild()
            if (kind == LayoutKind.SHARED_OVERLAY) {
                assertFalse(buttons.any { it.message == label })
                continue
            }
            fun button() = buttons.single { it.message == label }
            val x = button().x + 1.5
            val y = button().y + 1.5
            assertTrue(panel.mouseClicked(x, y, 0))
            assertTrue(panel.mouseReleased(x, y, 1))
            assertEquals(0, opened)
            assertTrue(panel.mouseReleased(799.0, 599.0, 0))
            assertEquals(0, opened)

            assertTrue(panel.mouseClicked(x, y, 0))
            assertTrue(panel.handleEscape())
            assertTrue(panel.mouseReleased(x, y, 0))
            assertEquals(0, opened)

            assertTrue(panel.mouseClicked(x, y, 0))
            assertTrue(panel.mouseReleased(x, y, 1))
            assertTrue(panel.mouseReleased(x, y, 0))
            assertFalse(panel.mouseReleased(x, y, 0))
            assertEquals(1, opened)
            val current = button()
            val scan = 28
            assertFalse(panel.routeKey(GLFW_KEY_ENTER, scan, 0, closeKey = false, nativeFocus = current))
            current.setFocused(true)
            try {
                assertTrue(panel.routeKey(GLFW_KEY_ENTER, scan, 0, closeKey = false, nativeFocus = current))
                assertTrue(panel.routeKey(GLFW_KEY_ENTER, scan, 0, closeKey = false, nativeFocus = current))
                assertEquals(2, opened, "the early route owns the focused action and consumes key repeat")
            } finally {
                NativeScreenLifecycle.rawKey(GLFW_KEY_ENTER, scan, GLFW_RELEASE)
            }
            rebuild()
            current.setFocused(true)
            assertFalse(panel.routeKey(GLFW_KEY_ENTER, scan, 0, closeKey = false, nativeFocus = current),
                "a retired native widget cannot activate the rebuilt menu")
            assertEquals(2, opened)
        }
    }

    @Test
    fun `clicking blank space dismisses module properties but still owns that press and matching release`() {
        val layout = LayoutSession().also { it.resize(800, 600) }
        val panel = ManagementPanel(layout, {}, {})
        select(panel, layout, layout.visibleModuleViews.first().instanceId)
        assertFalse(layout.hasVisibleModuleAt(799.0, 599.0))
        assertTrue(panel.blocksInventoryInput(799.0, 599.0))
        assertTrue(panel.mouseClicked(799.0, 599.0, 0), "edit blank is an input owner, not native stock")
        assertEquals(LayoutMode.USE, layout.mode)
        assertFalse(panel.modulePanelOpen)
        assertTrue(panel.hasPointerCapture)
        assertFalse(layout.hasInputCapture, "blank capture does not manufacture a module drag")
        assertTrue(panel.mouseReleased(799.0, 599.0, 0))
        assertFalse(panel.hasPointerCapture)
        assertFalse(panel.mouseReleased(799.0, 599.0, 0))
        assertFalse(panel.mouseClicked(799.0, 599.0, 0), "a subsequent press again reaches the native host")
    }

    @Test
    fun `unsafe title press does not queue an edit when inventory becomes available before release`() {
        val layout = LayoutSession().also { it.resize(800, 600) }
        var safe = false
        val panel = ManagementPanel(layout, {}, {}, protectionEditAllowed = { safe })
        val buttons = mutableListOf<Button>()
        fun rebuild() { buttons.clear(); panel.rebuild(800, 600) { it.also(buttons::add) } }
        panel.toggleOpen(); rebuild()
        click(panel, buttons.single { it.message == Component.translatable("screen.latticeui.manage.add.open") }); rebuild()
        panel.toggleOpen()
        val id = layout.visibleModuleViews.first().instanceId
        val title = projectModuleTitle(layout.visibleModuleViews, id, 800, 600)
        val x = title.bounds.left + 2; val y = title.bounds.top + 2
        assertTrue(panel.pressTitle(title, x, y, 1))
        safe = true
        assertTrue(ClientModuleInputRetirement.consumeMouseRelease(1), "the host fences the rejected title release before routing to the panel")
        assertFalse(panel.mouseReleased(x, y, 1, title))
        assertEquals(LayoutMode.USE, layout.mode)
        assertEquals(ManagementPage.ADD, panel.page)
        rebuild()
        assertEquals(LayoutMode.USE, layout.mode, "no delayed entry after the barrier clears")
        panel.openModuleProperties(title)
        assertEquals(LayoutMode.EDIT, layout.mode)
        assertEquals(ManagementPage.ADD, panel.page)
        safe = false
        assertTrue(panel.handleEscape(), "leaving editing never operates the held stock")
        assertEquals(LayoutMode.USE, layout.mode)
        assertFalse(panel.isOpen)
        assertEquals(ManagementPage.ADD, panel.page)
    }

    @Test
    fun `invalidated settings retire their old native widgets immediately and cannot edit a replacement with the same saved id`() {
        for ((replaceSameId, boundary) in listOf(true to 0, false to 1, false to 2)) {
            val store = LayoutStore(root.resolve("layout-$replaceSameId-$boundary"))
            val layout = store.open(LayoutEnvironment.singleplayer(root.resolve("world")), LayoutKind.BACKPACK,
                listOf(ModuleType.INVENTORY_CRAFTING)).also { it.resize(800, 600) }
            val exported = store.exportLayout(layout)
            require(exported is LayoutTransferResult.Exported)
            val panel = ManagementPanel(layout, {}, {})
            val buttons = mutableListOf<Button>()
            fun rebuild() { buttons.clear(); panel.rebuild(800, 600) { it.also(buttons::add) } }
            panel.toggleOpen(); rebuild()
            select(panel, layout, layout.moduleViews.single().instanceId); rebuild()
            val originalId = requireNotNull(panel.gridReferenceInstanceId)
            click(panel, panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first())
            val oldVertical = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().single { it.optionId == "vertical" }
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
    fun `real module selection preserves a collapsed scrolled add page without reviving the old settings list`() {
        val layout = LayoutSession().also { it.resize(400, 180) }
        val panel = ManagementPanel(layout, {}, {})
        val buttons = mutableListOf<Button>()
        fun rebuild() { buttons.clear(); panel.rebuild(400, 180) { it.also(buttons::add) } }
        panel.toggleOpen(); rebuild()
        click(panel, buttons.single { it.message == Component.translatable("screen.latticeui.manage.add.open") }); rebuild()
        repeat(3) { panel.mouseScrolled(300.0, 90.0, -1.0); rebuild() }
        val before = buttons.filter { it.visible }.map { it.message to it.y }
        panel.toggleOpen()
        val selected = layout.visibleModuleViews.first { it.type != ModuleType.INVENTORY_CONTROLS }
        select(panel, layout, selected.instanceId, 400, 180)
        assertFalse(panel.isOpen)
        val targetId = requireNotNull(panel.gridReferenceInstanceId)
        panel.toggleOpen(); rebuild() // The same gear action restores the retained management list.
        assertTrue(panel.isOpen)
        assertEquals(ManagementPage.ADD, panel.page)
        assertEquals(targetId, panel.gridReferenceInstanceId)
        assertEquals(before, buttons.filter { it.visible }.map { it.message to it.y })
    }

    @Test
    fun `collapsing a management subpage retains its navigation and swallows the cancelled matching release`() {
        val session = LayoutSession().also { it.resize(800, 600) }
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
        assertEquals(LayoutMode.USE, session.mode)
    }

    @Test
    fun `all management subpages preserve scroll valid targets and transfer selection while hidden widgets lose focus and confirmations`() {
        val layout = LayoutSession().also { it.resize(400, 220) }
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
        select(panel, layout, layout.visibleModuleViews.first { it.type != ModuleType.INVENTORY_CONTROLS }.instanceId, 400, 220)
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
        assertEquals(UiRect(0.0, 0.0, 36.0, 36.0), panel.sharedControlsBounds())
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
        select(panel, session, session.visibleModuleViews.single().instanceId)
        assertTrue(panel.blocksInventoryInput(400.0, 300.0)) // native slots
        assertTrue(panel.blocksInventoryInput(600.0, 200.0)) // native widget/recipe-book
        assertTrue(panel.blocksInventoryInput(799.0, 599.0)) // outside-drop path
        panel.cancelInput()
        assertTrue(panel.blocksInventoryInput(400.0, 300.0))
        assertTrue(panel.handleEscape())
        assertFalse(panel.blocksInventoryInput(400.0, 300.0))
    }

    @Test
    fun `public title edit rechecks native input safety on release without changing active modules`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY).also {
            it.setProtectedBounds(UiRect(312.0, 217.0, 176.0, 166.0))
            it.resize(800, 600)
        }
        val box = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val before = session.moduleViews
        var nativeInputCleared = 0
        var safe = true
        val panel = ManagementPanel(session, {}, { nativeInputCleared++ }, protectionEditAllowed = { safe })
        panel.syncGeometry(800, 600)
        val title = projectModuleTitle(session.visibleModuleViews, box.instanceId, 800, 600)
        val x = title.bounds.left + 2; val y = title.bounds.top + 2
        assertTrue(panel.pressTitle(title, x, y, 1))
        safe = false
        assertTrue(panel.mouseReleased(x, y, 1, title))
        assertEquals(LayoutMode.USE, session.mode)
        assertFalse(panel.modulePanelOpen)
        assertFalse(panel.hasPointerCapture)
        assertFalse(panel.mouseReleased(x, y, 1, title), "the rejected release is consumed exactly once")
        assertEquals(before, session.moduleViews)
        val afterRejectedRelease = nativeInputCleared
        safe = true
        panel.openModuleProperties(title)
        assertEquals(LayoutMode.EDIT, session.mode)
        assertEquals(afterRejectedRelease + 1, nativeInputCleared, "a successful title edit retires native input on entry")
        assertEquals(box, session.moduleViews.single { it.instanceId == box.instanceId })
        assertTrue(panel.handleEscape())
        assertEquals(LayoutMode.USE, session.mode)
        assertEquals(before, session.moduleViews)
    }

    @Test
    fun `in-place carried removal ends only the selected access without recording a recent close`() {
        for (kind in LayoutKind.entries) {
        val session = LayoutSession(kind, availableTypes = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER))
            .also { it.resize(900, 700) }
        val a = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val b = session.activateCarriedContainer(session.planCarriedContainerOpen(false)!!)!!
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        val actions = mutableListOf<Pair<String, Boolean>>()
        val titleCloses = mutableListOf<String>()
        val buttons = mutableListOf<Button>()
        val panel = ManagementPanel(session, {}, {}, endCarriedContainer = { id, remember ->
            actions += id to remember
            session.endCarriedContainer(id, remember)
        }, closeModule = { id -> titleCloses += id; false })
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(900, 700, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.remove") })
        select(panel, session, b.instanceId, 900, 700)
        fun remove() = click(panel, panel.inPlaceWidgets.filterIsInstance<Button>()
            .single { it.message == Component.translatable("screen.latticeui.manage.remove") })
        assertFalse(panel.inPlaceWidgets.any { it.message == Component.translatable("screen.latticeui.manage.hide") })
        remove()
        assertEquals(listOf(b.instanceId to false), actions)
        assertEquals(listOf(a.instanceId, ender.instanceId), session.moduleViews.map { it.instanceId })
        assertEquals(a.displayBounds, session.moduleViews.first().displayBounds)
        assertEquals(ender.displayBounds, session.moduleViews.last().displayBounds)
        assertTrue(session.shulkerPositions.isEmpty())
        assertEquals(null, session.enderPosition)
        select(panel, session, a.instanceId, 900, 700)
        remove()
        assertEquals(listOf(b.instanceId to false, a.instanceId to false), actions)
        assertEquals(listOf(ender.instanceId), session.moduleViews.map { it.instanceId })
        assertEquals(ender.displayBounds, session.moduleViews.single().displayBounds)
        assertTrue(session.shulkerPositions.isEmpty())
        assertEquals(null, session.enderPosition)
        assertEquals(null, panel.gridReferenceInstanceId)
        select(panel, session, ender.instanceId, 900, 700)
        assertFalse(panel.inPlaceWidgets.any { it.message == Component.translatable("screen.latticeui.manage.hide") })
        remove()
        assertTrue(session.moduleViews.isEmpty())
        assertEquals(null, session.enderPosition)
        assertEquals(listOf(b.instanceId to false, a.instanceId to false, ender.instanceId to false), actions)
        assertTrue(titleCloses.isEmpty(), "property removal does not route through title close")
        panel.toggleOpen(); rebuild()
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.restore") ||
            it.message == Component.translatable("screen.latticeui.manage.recover") }, "idle and ended access never become recovery entries")
        }
    }

    @Test
    fun `find again in use cannot move other modules when placement or saving fails`() {
        val kind = LayoutKind.BACKPACK
        val scope = LayoutEnvironment.singleplayer(root.resolve("recovery-world"))
        val store = LayoutStore(root.resolve("recovery-layout"))
        val session = store.open(scope, kind, listOf(ModuleType.INVENTORY_EQUIPMENT, ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(800, 600) }
        val equipment = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val committed = requireNotNull(equipment.committedBounds)
        val controls = session.visibleModuleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }
        assertTrue(store.saveEdit(session))
        val bytes = Files.readString(store.path(scope, kind))
        val persistence = LayoutPresentationPersistence(session, { store }, CarriedContainerTabs(session))
        var failSave = true
        var saves = 0
        val panel = ManagementPanel(session, {}, {}, saveModuleAction = {
            saves++
            !failSave && persistence.saveModuleAction(it)
        })
        panel.toggleOpen()
        fun recover() {
            val buttons = mutableListOf<Button>()
            panel.rebuild(800, 600) { it.also(buttons::add) }
            click(panel, buttons.single { it.message == Component.translatable("screen.latticeui.manage.recover") })
            assertEquals(LayoutMode.USE, session.mode)
            assertEquals(ManagementPage.MAIN, panel.page)
            assertFalse(panel.modulePanelOpen)
        }

        val controlBounds = requireNotNull(controls.committedBounds)
        session.setProtectedRegions(listOf(
            UiRect(controlBounds.right, 0.0, 800.0 - controlBounds.right, 600.0),
            UiRect(0.0, controlBounds.bottom, controlBounds.right, 600.0 - controlBounds.bottom),
        ))
        val blocked = session.moduleViews
        recover()
        assertEquals(0, saves, "illegal geometry never reaches the writer")
        assertEquals(blocked, session.moduleViews)
        session.setProtectedBounds(committed)
        val recoverable = session.moduleViews
        recover()
        assertEquals(1, saves)
        assertEquals(recoverable, session.moduleViews)
        assertEquals(bytes, Files.readString(store.path(scope, kind)))

        failSave = false
        recover()
        assertEquals(2, saves)
        val placed = session.visibleModuleViews.single { it.instanceId == equipment.instanceId }
        assertFalse(requireNotNull(placed.committedBounds).intersects(committed))
        assertEquals(controls, session.visibleModuleViews.single { it.instanceId == controls.instanceId })
        val reopened = store.open(scope, kind, listOf(ModuleType.INVENTORY_EQUIPMENT, ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(800, 600); it.setProtectedBounds(committed) }
        assertEquals(placed.gridOffset, reopened.visibleModuleViews.single { it.instanceId == equipment.instanceId }.gridOffset)
    }

    @Test
    fun `crafting dropdown lists down before right while retaining the original default and fixed sizes`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CRAFTING)).also { it.resize(800, 600) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.settings") })
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.back") }, "USE never opens an independent read-only settings page")
        select(panel, session, session.moduleViews.single().instanceId)
        rebuild()
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val variants = crafting.type.variants.associateBy { it.stableId }
        assertEquals("horizontal", crafting.variantId)
        assertTrue(panel.inPlaceNumberFields.isEmpty())
        click(panel, panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first())
        val options = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>()
        assertEquals(listOf("vertical", "horizontal"), options.map { it.optionId })
        assertEquals("horizontal", options.single { it.selected }.optionId)
        click(panel, options.first())
        rebuild()
        assertEquals("vertical", session.moduleViews.single { it.instanceId == crafting.instanceId }.variantId)
        chooseInPlace(panel, Component.translatable(variants.getValue("horizontal").titleTranslationKey))
        assertEquals("horizontal", session.moduleViews.single().variantId)
    }

    @Test
    fun `crafting variant button rejects a footprint that cannot fit without changing the selection`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CRAFTING))
            .also { it.resize(800, 600) }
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
        select(panel, session, session.moduleViews.single().instanceId)
        rebuild()
        val before = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val variants = before.type.variants.associateBy { it.stableId }
        chooseInPlace(panel, Component.translatable(variants.getValue("vertical").titleTranslationKey))
        rebuild()
        assertEquals(before, session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING })
        assertTrue(matchesInPlaceOption(panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first().message,
            Component.translatable(variants.getValue("horizontal").titleTranslationKey)))
    }
    @Test
    fun `management restores and adds directly in use while keeping the catalog and list navigation`() {
        val store = LayoutStore(root.resolve("management-actions"))
        val scope = LayoutEnvironment.singleplayer(root.resolve("world"))
        val session = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        session.moduleViews.filter { it.type != ModuleType.INVENTORY_CONTROLS }.forEach { assertTrue(session.hideModule(it.instanceId)) }
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        assertTrue(session.removeModule(equipment.instanceId))
        assertTrue(store.saveEdit(session))
        session.setMode(LayoutMode.USE)
        val persistence = LayoutPresentationPersistence(session, { store }, CarriedContainerTabs(session))
        val panel = ManagementPanel(session, {}, {}, saveModuleAction = persistence::saveModuleAction, addModule = persistence::addModule)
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
        val idToRestore = session.moduleViews.first { !it.isVisible }.instanceId
        click(panel, buttons.first { it.message == Component.translatable("screen.latticeui.manage.restore") })
        assertTrue(session.moduleViews.single { it.instanceId == idToRestore }.isVisible)
        assertEquals(LayoutMode.USE, session.mode)
        assertTrue(session.moduleViews.count { !it.isVisible } > 3)
        rebuild()
        click(panel, button("screen.latticeui.manage.next"))
        rebuild()
        assertFalse(button("screen.latticeui.manage.next").active)
        click(panel, button("screen.latticeui.manage.add.open"))
        rebuild()
        assertEquals(6, session.moduleTypes.size)
        for (type in session.moduleTypes) {
            assertEquals(type == ModuleType.INVENTORY_EQUIPMENT, button(type.addTranslationKey).active)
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

        click(panel, button("screen.latticeui.manage.add.open"))
        rebuild()
        assertTrue(button(ModuleType.INVENTORY_EQUIPMENT.addTranslationKey).active)
        assertFalse(button(ModuleType.INVENTORY_OFFHAND.addTranslationKey).active)
        click(panel, button(ModuleType.INVENTORY_EQUIPMENT.addTranslationKey))
        rebuild()
        assertEquals(1, session.moduleViews.count { it.type == ModuleType.INVENTORY_EQUIPMENT })
        assertFalse(button(ModuleType.INVENTORY_EQUIPMENT.addTranslationKey).active)
        assertEquals(LayoutMode.USE, session.mode)
        val reopened = store.open(scope, LayoutKind.BACKPACK).also { it.resize(800, 600) }
        assertTrue(reopened.moduleViews.single { it.instanceId == idToRestore }.isVisible)
        assertEquals(1, reopened.moduleViews.count { it.type == ModuleType.INVENTORY_EQUIPMENT })
        reopened.close()
    }

    @Test
    fun `add page remains scrollable at narrow sizes while footer and controls stay unobstructed`() {
        val session = LayoutSession().also { it.resize(175, 145) }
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

}

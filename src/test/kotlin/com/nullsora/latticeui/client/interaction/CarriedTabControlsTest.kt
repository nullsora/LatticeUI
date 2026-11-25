package com.nullsora.latticeui.client.interaction

import com.nullsora.latticeui.client.interaction.CarriedTabControls.*
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.gui.navigation.FocusNavigationEvent
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.lwjgl.glfw.GLFW.*

class CarriedTabControlsTest {
    @Test
    fun `matching releases select or close a page without reaching inventory`() {
        val f = Fixture()
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.selected.isEmpty())
        assertTrue(f.controls.release(20.0, 6.0, 0))
        assertTrue(f.selected.isEmpty())
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.release(70.0, 6.0, 0))
        assertEquals(listOf(f.b.id), f.selected)
        assertTrue(f.controls.press(60.0, 6.0, 0))
        assertTrue(f.controls.release(30.0, 6.0, 0))
        assertTrue(f.closed.isEmpty())
        assertTrue(f.controls.press(60.0, 6.0, 0))
        assertTrue(f.controls.release(60.0, 6.0, 0))
        assertTrue(f.controls.press(70.0, 6.0, 2))
        assertTrue(f.controls.release(80.0, 6.0, 2))
        assertEquals(listOf(f.a.id, f.b.id), f.closed)
        assertFalse(f.controls.press(150.0, 6.0, 0))
        assertEquals(listOf(Component.literal("Second"), Component.translatable("screen.latticeui.carried_tabs.close_hint")),
            f.controls.tooltipAt(70.0, 6.0))
    }

    @Test
    fun `a busy press and a retired press consume release without replay`() {
        val f = Fixture()
        f.busy = true
        assertTrue(f.controls.press(70.0, 6.0, 0))
        f.busy = false
        assertTrue(f.controls.release(70.0, 6.0, 0))
        assertTrue(f.controls.press(70.0, 6.0, 0))
        f.groups = listOf(f.group.copy(bounds = f.group.bounds.translated(1.0, 0.0)))
        assertTrue(f.controls.awaitingRelease(0))
        assertTrue(f.controls.release(70.0, 6.0, 0))
        assertFalse(f.controls.release(70.0, 6.0, 0))
        assertTrue(f.selected.isEmpty())
    }

    @Test
    fun `another owner's button release does not close a captured tab or get consumed`() {
        val f = Fixture()
        assertTrue(f.controls.press(70.0, 6.0, GLFW_MOUSE_BUTTON_MIDDLE))
        assertFalse(f.controls.drag(70.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertFalse(f.controls.release(70.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.closed.isEmpty())
        assertTrue(f.controls.release(70.0, 6.0, GLFW_MOUSE_BUTTON_MIDDLE))
        assertEquals(listOf(f.b.id), f.closed)
    }

    @Test
    fun `the projected title row above a bottom-anchored target is itself an insert target`() {
        val f = Fixture()
        f.editing = true
        f.groups = listOf(f.group, f.target)
        val insert = DropRequest("source", f.b.id, Destination.Insert("target", 1))
        f.validate = {
            if (it == insert) Preview(UiRect(190.5, 14.5, 162.0, 63.0), addsTitle = true)
            else Preview(UiRect(190.5, 14.5, 162.0, 63.0))
        }
        assertTrue(f.controls.press(70.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.controls.drag(205.0, 25.0, GLFW_MOUSE_BUTTON_LEFT))
        val marker = requireNotNull(f.controls.dropPreview?.marker)
        val x = marker.left + marker.width / 2
        val y = marker.top + 3
        assertFalse(f.target.bounds.contains(x, y))
        assertTrue(f.controls.drag(x, y, GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(marker, f.controls.dropPreview?.marker)
        assertTrue(f.controls.release(x, y, GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(listOf(insert), f.committed)
    }

    @Test
    fun `a projected title row accepts a drop from the footprint that the move vacates`() {
        val f = Fixture()
        f.editing = true
        val source = f.group.copy(bounds = UiRect(190.5, 0.5, 162.0, 23.0), pages = listOf(f.a))
        f.groups = listOf(source, f.target)
        val insert = DropRequest("source", f.a.id, Destination.Insert("target", 1))
        f.validate = { if (it == insert) Preview(UiRect(190.5, 14.5, 162.0, 63.0), addsTitle = true) else null }
        assertTrue(f.controls.press(200.0, 4.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.controls.drag(205.0, 25.0, GLFW_MOUSE_BUTTON_LEFT))
        val marker = requireNotNull(f.controls.dropPreview?.marker)
        val x = marker.left + marker.width / 2
        val y = marker.top + 3
        assertTrue(source.bounds.contains(x, y))
        assertTrue(f.controls.release(x, y, GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(listOf(insert), f.committed)
    }

    @Test
    fun `an incompatible invisible projection does not steal a legal untitled module move`() {
        val f = Fixture()
        f.editing = true
        val source = Group("source", UiRect(190.5, 0.5, 162.0, 23.0), "untitled", false, listOf(f.a), f.a.id)
        f.groups = listOf(source, f.target)
        f.validate = { if (it.destination is Destination.Place) Preview(source.bounds.translated(9.0, 0.0)) else null }
        assertTrue(f.controls.press(205.0, 18.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.controls.drag(215.0, 18.0, GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(source.bounds.translated(9.0, 0.0), f.controls.dropPreview?.bounds)
        assertTrue(f.controls.release(215.0, 18.0, GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(listOf(Destination.Place(200.5, 0.5)), f.committed.map { it.destination })
    }

    @Test
    fun `page edits preview and commit the exact insert boundary, except covered or retired releases`() {
        val f = Fixture()
        f.editing = true
        f.groups = listOf(f.group, f.target)
        val request = DropRequest("source", f.b.id, Destination.Insert("target", 1))
        f.validate = { if (it == request) Preview(UiRect(190.5, 14.5, 162.0, 63.0), addsTitle = true) else null }
        assertFalse(f.controls.press(70.0, 6.0, 1)) // Right-click continues to group properties.
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(200.0, 25.0, 0))
        assertTrue(f.controls.dropPreview?.addsTitle == true)
        assertEquals(UiRect(190.5, 14.5, 162.0, 9.0), f.controls.dropPreview?.insertRow)
        f.upper = f.target.bounds
        assertTrue(f.controls.release(200.0, 25.0, 0))
        assertTrue(f.committed.isEmpty())
        f.upper = null
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(200.0, 25.0, 0))
        assertTrue(f.controls.keyPressed(GLFW_KEY_ESCAPE, 1, 0))
        assertTrue(f.controls.awaitingRelease(0))
        assertTrue(f.controls.release(200.0, 25.0, 0))
        assertTrue(f.committed.isEmpty())
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(200.0, 25.0, 0))
        assertTrue(f.controls.release(200.0, 25.0, 0))
        assertEquals(listOf(request), f.committed)
        assertTrue(f.selected.isEmpty())
    }

    @Test
    fun `untitled whole module can append anywhere in an effective target but titled content remains a group move`() {
        val f = Fixture()
        f.editing = true
        f.groups = listOf(f.group, f.target)
        val request = DropRequest("target", f.c.id, Destination.Insert("source", 2))
        f.validate = { if (it == request) Preview(f.group.bounds) else null }
        assertFalse(f.controls.press(75.0, 45.0, 0))
        assertFalse(f.controls.press(150.0, 6.0, 0))
        assertTrue(f.controls.press(200.0, 54.0, 0))
        assertTrue(f.controls.drag(70.0, 45.0, 0))
        assertEquals(UiRect(117.0, 4.5, 1.0, 9.0), f.controls.dropPreview?.marker)
        assertTrue(f.controls.release(70.0, 45.0, 0))
        assertEquals(listOf(request), f.committed)
    }

    @Test
    fun `reorder and detach use live transaction previews and a vanished target cannot become a detach`() {
        val f = Fixture()
        f.editing = true
        f.groups = listOf(f.group, f.target)
        val reorder = DropRequest("source", f.b.id, Destination.Insert("source", 0))
        val detached = DropRequest("source", f.b.id, Destination.Place(229.5, 103.5))
        f.validate = { Preview(f.group.bounds) }
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(20.0, 6.0, 0))
        assertEquals(UiRect(9.5, 4.5, 1.0, 9.0), f.controls.dropPreview?.marker)
        assertTrue(f.controls.release(20.0, 6.0, 0))
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(290.0, 105.0, 0))
        assertTrue(f.controls.release(290.0, 105.0, 0))
        assertEquals(listOf(reorder, detached), f.committed)
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(200.0, 25.0, 0))
        f.groups = listOf(f.group)
        assertNull(f.controls.dropPreview)
        assertTrue(f.controls.release(200.0, 25.0, 0))
        assertEquals(listOf(reorder, detached), f.committed)
    }

    @Test
    fun `a mouse selected tab gives its name the full width again when the pointer leaves`() {
        val f = Fixture()
        assertTrue(f.controls.press(70.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.controls.release(70.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(listOf(f.b.id), f.selected)
        assertTrue(f.controls.narration.isFocused)
        assertTrue(f.controls.rowsAt(70.0, 6.0).single().tabs[1].showClose)
        assertTrue(f.controls.rowsAt(-1.0, -1.0).single().tabs.none { it.showClose })
    }

    @Test
    fun `a cancelled close click cannot arm an invisible keyboard close`() {
        val f = Fixture()
        val controls = f.controls
        assertTrue(controls.press(60.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(controls.release(60.0, 22.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(controls.rowsAt(60.0, 22.0).single().tabs.none { it.showClose })
        controls.keyPressed(GLFW_KEY_ENTER, 2, 0)
        controls.keyReleased(GLFW_KEY_ENTER, 2, 0)
        controls.keyPressed(GLFW_KEY_SPACE, 4, 0)
        controls.keyReleased(GLFW_KEY_SPACE, 4, 0)
        assertTrue(f.closed.isEmpty(), "neither mouse press nor unmatched release transfers keyboard focus to X")

        controls.narration.nextFocusPath(FocusNavigationEvent.TabNavigation(true))!!.applyFocus(true)
        assertTrue(controls.rowsAt(60.0, 22.0).single().tabs.first().closeFocused)
        assertTrue(controls.keyPressed(GLFW_KEY_ENTER, 2, 0))
        assertEquals(listOf(f.a.id), f.closed, "real keyboard navigation can still reach and activate X")
    }

    @Test
    fun `native tab navigation focuses real page and close stops without swallowing unrelated keys`() {
        val f = Fixture()
        val widget = f.controls.narration
        val tab = FocusNavigationEvent.TabNavigation(true)
        assertFalse(f.controls.keyPressed(GLFW_KEY_ENTER, 2, 0))
        assertTrue(f.controls.rowsAt(-1.0, -1.0).single().tabs.none { it.showClose })
        widget.nextFocusPath(tab)!!.applyFocus(true)
        assertTrue(widget.isFocused)
        val focused = f.controls.rowsAt(-1.0, -1.0).single().tabs
        assertTrue(focused[0].showClose, "keyboard focus reveals X without pointer hover")
        assertFalse(focused[1].showClose)
        assertTrue(widget.keyPressed(GLFW_KEY_ENTER, 2, 0))
        assertTrue(widget.keyPressed(GLFW_KEY_ENTER, 2, 0)) // Repeated key-down.
        assertTrue(widget.keyReleased(GLFW_KEY_ENTER, 2, 0))
        assertEquals(listOf(f.a.id), f.selected)
        assertFalse(widget.keyPressed(GLFW_KEY_E, 3, 0))
        widget.nextFocusPath(tab)!!.applyFocus(true)
        assertTrue(f.controls.rowsAt(-1.0, -1.0).single().tabs.first().closeFocused)
        f.keyboardAvailable = false
        assertTrue(f.controls.rowsAt(-1.0, -1.0).single().tabs.none { it.showClose },
            "text input can take over without clearing the native widget's focus")
        assertTrue(f.controls.rowsAt(70.0, 6.0).single().tabs[1].showClose, "mouse hover still reveals its own X")
        assertFalse(widget.keyPressed(GLFW_KEY_SPACE, 4, 0), "External text input outranks even a still-focused X")
        assertNull(widget.nextFocusPath(tab))
        assertTrue(f.closed.isEmpty())
        f.keyboardAvailable = true
        assertTrue(widget.keyPressed(GLFW_KEY_SPACE, 4, 0))
        assertEquals(listOf(f.a.id), f.closed)
        widget.keyReleased(GLFW_KEY_SPACE, 4, 0)
        f.upper = f.group.bounds
        assertFalse(widget.isMouseOver(20.0, 6.0))
        assertNull(widget.nextFocusPath(tab))
        assertFalse(widget.keyPressed(GLFW_KEY_ENTER, 2, 0))
    }

    @Test
    fun `a rejected source key does not become a close while still held`() {
        val key = GLFW_KEY_V
        val scan = 47
        try {
            assertTrue(CarriedContainerKeyMappings.claimPress(key, scan))
            assertFalse(CarriedContainerKeyMappings.claimPress(key, scan))
            assertTrue(ClientModuleInputRetirement.consumeKeyRelease(key, scan))
            assertTrue(CarriedContainerKeyMappings.claimPress(key, scan))
        } finally {
            ClientModuleInputRetirement.consumeKeyRelease(key, scan)
        }
    }

    @Test
    fun `auxiliary popup opens through the host action without activating a stale release`() {
        val f = Fixture()
        f.editing = true
        f.busy = true // The management button still owns the press that opened the popup.
        assertTrue(f.controls.openAuxiliary("source"))
        assertTrue(f.controls.narration.isFocused)
        assertNotNull(f.controls.popupBounds)
        val popup = f.controls.popupBounds!!
        assertFalse(f.controls.release(popup.left + 10, popup.top + 20, 0))
        assertTrue(f.closed.isEmpty())
        f.busy = false
        val panel = f.controls.popupView!!
        val close = panel.rows.single { it.label == CarriedTabControls.text("close") }
        assertTrue(f.controls.press(close.bounds.left + 1, close.bounds.top + 1, 0))
        assertTrue(f.closed.isEmpty())
        assertTrue(f.controls.release(close.bounds.left + 1, close.bounds.top + 1, 0))
        assertEquals(listOf(f.a.id), f.closed)
        assertNull(f.controls.popupBounds)
    }

    @Test
    fun `dismissing a different group's auxiliary popup does not transfer old keyboard focus`() {
        val f = Fixture()
        f.editing = true
        val target = f.target.copy(titled = true, variantId = "titled")
        f.groups = listOf(f.group, target)
        val controls = f.controls
        val tab = FocusNavigationEvent.TabNavigation(true)
        val widget = controls.narration
        widget.nextFocusPath(tab)!!.applyFocus(true)
        assertTrue(controls.rowsAt(-1.0, -1.0).first().tabs.first().showClose)

        assertTrue(controls.openAuxiliary(target.id))
        assertTrue(controls.press(400.0, 10.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(controls.release(400.0, 10.0, GLFW_MOUSE_BUTTON_LEFT))
        assertNull(controls.popupBounds)
        assertTrue(controls.rowsAt(-1.0, -1.0).flatMap { it.tabs }.none { it.showClose })

        widget.nextFocusPath(tab)!!.applyFocus(true)
        assertTrue(controls.rowsAt(-1.0, -1.0).last().tabs.single().closeFocused,
            "keyboard navigation still resumes at the popup's page")
    }

    @Test
    fun `auxiliary actions use the same sort detach and merge transactions as the drag path`() {
        val f = Fixture()
        f.editing = true
        f.groups = listOf(f.group, f.target)
        f.validate = { Preview(f.group.bounds) }
        assertTrue(f.controls.openAuxiliary("source"))
        clickAux(f.controls, CarriedTabControls.text("move_right"))

        assertTrue(f.controls.openAuxiliary("source"))
        clickAux(f.controls, CarriedTabControls.text("detach"))

        assertTrue(f.controls.openAuxiliary("source"))
        clickAux(f.controls, CarriedTabControls.text("merge"))
        val target = CarriedTabControls.text("target", f.c.name, f.c.source)
        f.validate = { null }
        clickAux(f.controls, target)
        assertEquals(CarriedTabControls.text("invalid"), f.controls.popupView?.label)
        f.validate = { Preview(f.target.bounds, addsTitle = true) }
        clickAux(f.controls, target)

        assertEquals(listOf(
            DropRequest("source", f.a.id, Destination.Insert("source", 2)),
            DropRequest("source", f.a.id, Destination.DetachNearby),
            DropRequest("source", f.a.id, Destination.Insert("target", 1)),
        ), f.committed)
    }

    private fun clickAux(controls: CarriedTabControls, label: Component) {
        val row = requireNotNull(controls.popupView).rows.single { it.label == label }
        val x = row.bounds.left + 1.0
        val y = row.bounds.top + 1.0
        assertTrue(controls.press(x, y, 0))
        assertTrue(controls.release(x, y, 0))
    }

    private class Fixture {
        val a = page(1, "First", "Slot one")
        val b = page(2, "Second", "Slot two")
        val c = page(3, "Third", "Slot three")
        val group = Group("source", UiRect(9.5, 4.5, 162.0, 63.0), "titled", true, listOf(a, b), a.id)
        val target = Group("target", UiRect(190.5, 23.5, 162.0, 54.0), "plain", false, listOf(c), c.id,
            projectedTitle = UiRect(190.5, 14.5, 162.0, 9.0))
        var groups = listOf(group)
        var busy = false
        var editing = false
        var keyboardAvailable = true
        var upper: UiRect? = null
        var validate: (DropRequest) -> Preview? = { null }
        val selected = mutableListOf<CarriedPageId>()
        val closed = mutableListOf<CarriedPageId>()
        val committed = mutableListOf<DropRequest>()
        val controls: CarriedTabControls = CarriedTabControls(
            snapshot = { Snapshot(groups, UiRect(0.0, 0.0, 450.0, 250.0), editing, busy) },
            pointerOwner = ::pointerOwner, select = selected::add, close = closed::add,
            preview = { validate(it) }, commit = committed::add, focusNative = { it.setFocused(true) },
            keyboardAvailable = { keyboardAvailable },
        )

        private fun pointerOwner(x: Double, y: Double): UiSurface? = when {
            controls.popupBounds?.contains(x, y) == true -> UiSurface.POPUP
            upper?.contains(x, y) == true -> UiSurface.MANAGEMENT
            groups.any { it.bounds.contains(x, y) } -> UiSurface.MODULE
            else -> null
        }

        private fun page(token: Long, name: String, source: String) =
            Page(CarriedPageId(10, token), Component.literal(name), Component.literal(source))
    }
}

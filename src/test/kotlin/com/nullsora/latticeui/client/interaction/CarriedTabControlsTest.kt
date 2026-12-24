package com.nullsora.latticeui.client.interaction

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.api.carried.CarriedLocationProviders
import com.nullsora.latticeui.client.interaction.CarriedTabControls.*
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.gui.navigation.FocusNavigationEvent
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.lwjgl.glfw.GLFW.*

class CarriedTabControlsTest {
    @Test
    fun `held item permits short selection but crossing without organization admission retires the press`() {
        val f = Fixture()
        f.canOrganize = false
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(72.0, 6.0, 0))
        assertFalse(f.controls.organizing)
        assertTrue(f.controls.release(72.0, 6.0, 0))
        assertEquals(listOf(f.b.id), f.selected)

        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(76.0, 6.0, 0))
        f.canOrganize = true
        assertTrue(f.controls.release(76.0, 6.0, 0))
        assertEquals(listOf(f.b.id), f.selected)
        assertTrue(f.organizationChanges.isEmpty())
    }

    @Test
    fun `organization starts at threshold from use and retains its lifetime through synchronous commit`() {
        val f = Fixture()
        f.onOrganization = {
            f.editing = it
            f.inputRevision++
            if (it) assertTrue(f.controls.hasPointerCapture)
        }
        f.validate = { Preview(f.group.bounds) }
        f.onCommit = {
            assertTrue(f.controls.organizing)
            assertEquals(f.group.id, f.controls.capturedGroupId)
            assertTrue(f.editing)
            f.controls.retire() // Host display refresh can rebuild its widgets in this callback.
            assertTrue(f.controls.organizing)
        }
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertEquals(f.group.id, f.controls.capturedGroupId)
        assertTrue(f.controls.drag(73.0, 6.0, 0))
        assertFalse(f.controls.organizing)
        assertTrue(f.controls.drag(20.0, 6.0, 0))
        assertNotNull(f.controls.dropPreview)
        assertTrue(f.controls.release(20.0, 6.0, 0))
        assertEquals(listOf(true, false), f.organizationChanges)
        assertFalse(f.controls.organizing)
        assertNull(f.controls.capturedGroupId)
        assertEquals(listOf(DropRequest(f.group.id, f.b.id, Destination.Insert(f.group.id, 0))), f.committed)

        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(20.0, 6.0, 0))
        f.inputRevision++ // A later, unrelated host input change still retires the gesture.
        assertNull(f.controls.dropPreview)
        assertTrue(f.controls.release(20.0, 6.0, 0))
        assertEquals(listOf(true, false, true, false), f.organizationChanges)
        assertEquals(1, f.committed.size)
    }

    @Test
    fun `mode callback can inspect transient state or retire the drag without a recursive callback`() {
        val f = Fixture()
        f.onOrganization = { active ->
            if (active) {
                f.editing = true
                f.inputRevision++
                f.busy = true
                assertTrue(f.controls.hasPointerCapture)
                f.busy = false
                f.controls.retire()
                assertEquals(listOf(true), f.organizationChanges, "mode reset waits for this callback to unwind")
            } else {
                assertFalse(f.controls.organizing)
                f.editing = false
            }
        }
        assertTrue(f.controls.press(70.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.controls.drag(20.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(listOf(true, false), f.organizationChanges)
        assertTrue(f.controls.release(20.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertFalse(f.controls.release(20.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.committed.isEmpty())
    }

    @Test
    fun `only terminal retirement fences held mouse buttons and keys across screens`() {
        val f = Fixture()
        val left = GLFW_MOUSE_BUTTON_LEFT
        val middle = GLFW_MOUSE_BUTTON_MIDDLE
        val key = GLFW_KEY_ENTER
        val scan = 29
        try {
            assertTrue(f.controls.openAuxiliary(f.group.id))
            f.controls.holdKeyUntilRelease(key, scan)
            assertTrue(f.controls.press(420.0, 100.0, left))
            f.controls.retire()
            assertFalse(ClientModuleInputRetirement.consumeMouseRelease(left))
            assertFalse(ClientModuleInputRetirement.isRetiredKey(key, scan))

            f.controls.observePress(left) // The new physical press was routed to native inventory.
            assertFalse(f.controls.release(420.0, 100.0, left))
            assertTrue(f.controls.press(70.0, 6.0, left))
            assertTrue(f.controls.press(420.0, 100.0, middle))
            assertTrue(f.controls.drag(420.0, 100.0, middle))
            f.controls.retireForHostClose()
            f.controls.retireForHostClose()
            assertFalse(f.controls.awaitingRelease(left))
            assertFalse(f.controls.press(70.0, 6.0, left))
            assertTrue(ClientModuleInputRetirement.consumeMouseRelease(left))
            assertFalse(ClientModuleInputRetirement.consumeMouseRelease(left))
            assertTrue(ClientModuleInputRetirement.consumeMouseRelease(middle))
            assertTrue(Fixture().controls.keyPressed(key, scan, 0), "replacement swallows held-key repeats")
            assertTrue(ClientModuleInputRetirement.consumeKeyRelease(key, scan))
            assertFalse(ClientModuleInputRetirement.isRetiredKey(key, scan))
            assertTrue(f.closed.isEmpty())
        } finally {
            ClientModuleInputRetirement.consumeMouseRelease(left)
            ClientModuleInputRetirement.consumeMouseRelease(middle)
            ClientModuleInputRetirement.consumeKeyRelease(key, scan)
        }
    }

    @Test
    fun `reentrant host close during a release fences only buttons that are still down`() {
        val f = Fixture()
        val left = GLFW_MOUSE_BUTTON_LEFT
        val right = GLFW_MOUSE_BUTTON_RIGHT
        try {
            f.onOrganization = { active -> if (!active) f.controls.retireForHostClose() }
            assertTrue(f.controls.press(70.0, 6.0, left))
            assertTrue(f.controls.drag(20.0, 6.0, left))
            assertTrue(f.controls.press(70.0, 6.0, right))
            f.busy = true
            assertTrue(f.controls.release(20.0, 6.0, left))
            assertFalse(ClientModuleInputRetirement.consumeMouseRelease(left))
            assertTrue(ClientModuleInputRetirement.consumeMouseRelease(right))
            assertTrue(f.committed.isEmpty())
        } finally {
            ClientModuleInputRetirement.consumeMouseRelease(left)
            ClientModuleInputRetirement.consumeMouseRelease(right)
        }
    }

    @Test
    fun `a hidden group claims only its visible title page lane and not either whole group action`() {
        val f = Fixture()
        f.groups = listOf(f.target)
        assertTrue(f.controls.rowsAt(205.0, 18.0).isEmpty())
        assertFalse(f.controls.press(205.0, 31.0, 0))
        assertFalse(f.controls.press(205.0, 18.0, 0))

        val title = f.hoverTitle
        f.groups = listOf(f.target.copy(title = title.copy(visibleBounds = listOf(title.bounds.copy(width = 80.0),
            title.bounds.copy(left = title.bounds.right - 16.0, width = 16.0)))))
        assertFalse(f.controls.press(193.0, 18.0, 0), "whole-group grip")
        assertFalse(f.controls.press(342.0, 18.0, 0), "whole-group minimize")
        assertFalse(f.controls.press(350.0, 18.0, 0), "whole-group close")
        assertFalse(f.controls.press(300.0, 18.0, 0), "clipped title lane")
        assertFalse(f.controls.press(205.0, 18.0, GLFW_MOUSE_BUTTON_RIGHT), "title properties")
        assertFalse(f.controls.press(205.0, 31.0, 0), "inventory fallback")
        assertTrue(f.controls.press(205.0, 18.0, 0))
        f.groups = listOf(f.target)
        assertTrue(f.controls.release(205.0, 18.0, 0))
        assertTrue(f.selected.isEmpty())
    }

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
    fun `neither content nor a hypothetical row can receive a tab before its actual title appears`() {
        val f = Fixture()
        f.editing = true
        f.groups = listOf(f.group, f.target)
        f.validate = { Preview(f.target.bounds) }
        assertTrue(f.controls.press(70.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.controls.drag(205.0, 25.0, GLFW_MOUSE_BUTTON_LEFT))
        assertNull(f.controls.dropPreview?.marker)
        assertTrue(f.controls.drag(205.0, 18.0, GLFW_MOUSE_BUTTON_LEFT))
        assertNull(f.controls.dropPreview?.marker)
        assertTrue(f.controls.release(205.0, 18.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.committed.single().destination is Destination.Place)
    }

    @Test
    fun `a stationary drag activates only the exposed target once and keeps the capture through reordering`() {
        val f = Fixture()
        f.groups = listOf(f.target, f.group)
        val insert = DropRequest("source", f.a.id, Destination.Insert("target", 0))
        f.validate = { if (it == insert) Preview(f.target.bounds, addsTitle = true) else null }
        assertTrue(f.controls.press(20.0, 6.0, 0))
        assertTrue(f.controls.drag(205.0, 25.0, 0))
        assertNull(f.controls.pinnedTitle)
        f.clock = 300
        assertFalse(f.controls.updateDragHover(205.0, 25.0))
        f.upper = f.target.bounds
        f.clock = 400
        assertFalse(f.controls.updateDragHover(205.0, 25.0))
        f.upper = null
        f.clock = 600
        assertFalse(f.controls.updateDragHover(205.0, 25.0))
        f.clock = 1000
        assertTrue(f.controls.updateDragHover(205.0, 25.0))
        f.groups = listOf(f.group, f.target.copy(title = f.hoverTitle))
        f.clock = 1600
        assertFalse(f.controls.updateDragHover(205.0, 25.0))
        assertEquals(listOf("target"), f.activations)
        assertTrue(f.controls.drag(205.0, 18.0, 0))
        assertNotNull(f.controls.dropPreview?.marker)
        assertTrue(f.controls.release(205.0, 18.0, 0))
        assertEquals(listOf(insert), f.committed)
    }

    @Test
    fun `a split near the bottom right edge clamps the origin to the last complete grid cell`() {
        val f = Fixture()
        f.validate = { Preview(f.sourceBounds) }
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(449.5, 249.5, 0))
        assertTrue(f.controls.release(449.5, 249.5, 0))
        assertEquals(Destination.Place(279.5, 184.5), f.committed.single().destination)
    }

    @Test
    fun `an incompatible invisible projection does not steal a legal hidden title page placement`() {
        val f = Fixture()
        val bounds = UiRect(190.5, 4.5, 162.0, 19.0)
        val source = Group("source", bounds, "default", ModuleTitleDisplay.ON_HOVER, listOf(f.a), f.a.id,
            title = f.title("source", bounds, UiSurface.HOVER_TITLE))
        f.groups = listOf(source, f.target)
        f.validate = { if (it.destination is Destination.Place) Preview(source.bounds.translated(9.0, 0.0)) else null }
        assertTrue(f.controls.press(205.0, 6.0, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(f.controls.drag(215.0, 18.0, GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(source.bounds.translated(9.0, 0.0), f.controls.dropPreview?.bounds)
        assertTrue(f.controls.release(215.0, 18.0, GLFW_MOUSE_BUTTON_LEFT))
        assertEquals(listOf(Destination.Place(200.5, 16.5)), f.committed.map { it.destination })
    }

    @Test
    fun `page edits preview and commit the exact insert boundary, except covered or retired releases`() {
        val f = Fixture()
        f.editing = true
        f.groups = listOf(f.group, f.target.copy(title = f.hoverTitle))
        val request = DropRequest("source", f.b.id, Destination.Insert("target", 1))
        f.validate = { if (it == request) Preview(UiRect(190.5, 14.5, 162.0, 63.0), addsTitle = true) else null }
        assertFalse(f.controls.press(70.0, 6.0, 1)) // Right-click continues to group properties.
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(242.0, 18.0, 0))
        assertTrue(f.controls.dropPreview?.addsTitle == true)
        assertEquals(f.groups.last().row?.insertionMarker(1), f.controls.dropPreview?.marker)
        f.upper = f.hoverTitle.bounds
        assertTrue(f.controls.release(242.0, 18.0, 0))
        assertTrue(f.committed.isEmpty())
        f.upper = null
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(242.0, 18.0, 0))
        assertTrue(f.controls.keyPressed(GLFW_KEY_ESCAPE, 1, 0))
        assertTrue(f.controls.awaitingRelease(0))
        assertTrue(f.controls.release(242.0, 18.0, 0))
        assertTrue(f.committed.isEmpty())
        assertTrue(f.controls.press(70.0, 6.0, 0))
        assertTrue(f.controls.drag(242.0, 18.0, 0))
        assertTrue(f.controls.release(242.0, 18.0, 0))
        assertEquals(listOf(request), f.committed)
        assertTrue(f.selected.isEmpty())
    }

    @Test
    fun `a hover title page must use the target tab lane rather than its inventory to merge`() {
        val f = Fixture()
        f.groups = listOf(f.group, f.target.copy(title = f.hoverTitle))
        val request = DropRequest("target", f.c.id, Destination.Insert("source", 2))
        f.validate = { if (it == request) Preview(f.group.bounds) else null }
        assertFalse(f.controls.press(75.0, 45.0, 0))
        assertFalse(f.controls.press(150.0, 6.0, 0))
        assertFalse(f.controls.press(200.0, 54.0, 0))
        assertTrue(f.controls.press(205.0, 18.0, 0))
        assertTrue(f.controls.drag(70.0, 45.0, 0))
        assertNull(f.controls.dropPreview)
        assertTrue(f.controls.release(70.0, 45.0, 0))
        assertTrue(f.committed.isEmpty())
        assertTrue(f.controls.press(205.0, 18.0, 0))
        assertTrue(f.controls.drag(140.0, 6.0, 0))
        assertEquals(f.group.row?.insertionMarker(2), f.controls.dropPreview?.marker)
        assertTrue(f.controls.release(140.0, 6.0, 0))
        assertEquals(listOf(request), f.committed)
    }

    @Test
    fun `only the exposed part of a hover target accepts any source and its marker stays exposed`() {
        for (display in ModuleTitleDisplay.entries) {
            val f = Fixture()
            val source = f.group.copy(titleDisplay = display, pages = listOf(f.a),
                title = f.title("source", f.sourceBounds, if (display == ModuleTitleDisplay.ON_HOVER)
                    UiSurface.HOVER_TITLE else UiSurface.MODULE_TITLE))
            val piece = UiRect(225.0, 14.5, 8.0, 9.0)
            f.groups = listOf(source, f.target.copy(title = f.hoverTitle.copy(visibleBounds = listOf(piece))))
            val insert = DropRequest("source", f.a.id, Destination.Insert("target", 1))
            f.validate = { if (it == insert) Preview(f.target.bounds, addsTitle = true) else null }
            assertTrue(f.controls.press(23.0, 6.0, 0))
            assertTrue(f.controls.drag(205.0, f.target.content.top + 9, 0))
            assertNull(f.controls.dropPreview)
            assertTrue(f.controls.drag(205.0, f.target.content.top + 8, 0))
            assertNull(f.controls.dropPreview)
            assertTrue(f.controls.drag(242.0, 18.0, 0))
            assertNull(f.controls.dropPreview)
            assertTrue(f.controls.drag(228.0, 18.0, 0))
            assertTrue(f.controls.dropPreview?.addsTitle == true)
            assertEquals(piece.right, f.controls.dropPreview?.marker?.right)
            assertTrue(f.controls.release(228.0, 18.0, 0))
            assertEquals(listOf(insert), f.committed)
        }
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
        assertEquals(UiRect(17.5, 4.5, 1.0, 9.0), f.controls.dropPreview?.marker)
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
    fun `source choice is independent of visible slots and owns matched mouse and keyboard input`() {
        val f = Fixture().also { it.groups = emptyList() }
        val offhand = SourceAddress(CarriedLocationProviders.PLAYER_OFFHAND, 0)
        val chest = SourceAddress(CarriedLocationProviders.PLAYER_CHEST, 0)
        val choices = listOf(
            SourceChoice(offhand, Component.literal("Open offhand backpack"), open = false),
            SourceChoice(chest, Component.literal("Close chest backpack"), open = true),
        )
        val selected = mutableListOf<SourceAddress>()
        var available = true
        fun open() = f.controls.openSources(440.0, 240.0, choices, { available }) { selected += it }
        f.busy = true
        assertFalse(open())
        f.busy = false
        assertTrue(open())
        assertTrue(f.controls.narration.isFocused)
        val popup = requireNotNull(f.controls.popupView)
        assertTrue(popup.bounds.right <= 450.0 && popup.bounds.bottom <= 250.0)
        assertEquals(listOf(false, true), popup.rows.map { it.selected })
        val first = popup.rows.first().bounds
        val x = first.left + 1
        val y = first.top + 1
        assertFalse(f.controls.release(x, y, GLFW_MOUSE_BUTTON_LEFT), "an opening key supplies no mouse press")
        assertTrue(f.controls.press(x, y, GLFW_MOUSE_BUTTON_LEFT))
        f.busy = true
        assertTrue(f.controls.release(x, y, GLFW_MOUSE_BUTTON_LEFT))
        assertTrue(selected.isEmpty(), "busy release does not queue a source request")
        f.busy = false
        assertTrue(f.controls.keyPressed(GLFW_KEY_DOWN, 1, 0))
        assertTrue(f.controls.keyReleased(GLFW_KEY_DOWN, 1, 0))
        assertTrue(f.controls.keyPressed(GLFW_KEY_ENTER, 2, 0))
        assertTrue(f.controls.keyReleased(GLFW_KEY_ENTER, 2, 0))
        assertEquals(listOf(chest), selected)
        assertNull(f.controls.popupBounds)
        assertFalse(f.controls.narration.isFocused)

        assertTrue(open())
        clickAux(f.controls, choices.first().label)
        assertEquals(listOf(chest, offhand), selected)
        assertTrue(open())
        assertTrue(f.controls.press(x, y, GLFW_MOUSE_BUTTON_LEFT))
        available = false
        assertNull(f.controls.popupBounds)
        assertTrue(f.controls.release(x, y, GLFW_MOUSE_BUTTON_LEFT), "retirement consumes the old release")
        assertEquals(listOf(chest, offhand), selected)
        assertTrue(f.organizationChanges.isEmpty(), "choosing a real source does not start layout editing")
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
        val target = f.target.copy(titleDisplay = ModuleTitleDisplay.ALWAYS, title = f.title(f.target.id, f.target.bounds))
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

    @Test
    fun `auxiliary from use acquires edit only when allowed and holds it through a keyboard command`() {
        val f = Fixture()
        f.onOrganization = { f.editing = it; f.inputRevision++ }
        f.validate = { Preview(f.group.bounds) }
        f.onCommit = { assertTrue(f.editing && f.controls.organizing) }
        f.canOrganize = false
        assertFalse(f.controls.openAuxiliary(f.group.id))
        assertTrue(f.organizationChanges.isEmpty())
        f.canOrganize = true
        f.busy = true // The property button keeps its own native press until release.
        assertTrue(f.controls.openAuxiliary(f.group.id))
        assertFalse(f.controls.release(20.0, 35.0, GLFW_MOUSE_BUTTON_LEFT))
        f.busy = false
        assertEquals(f.group.id, f.controls.capturedGroupId)
        assertTrue(f.controls.keyPressed(GLFW_KEY_LEFT, 1, 0)) // Previous enabled action wraps to this page's close.
        assertTrue(f.controls.keyPressed(GLFW_KEY_LEFT, 1, 0)) // Repeated key-down must not step again.
        assertTrue(f.controls.keyReleased(GLFW_KEY_LEFT, 1, 0))
        assertTrue(f.controls.keyPressed(GLFW_KEY_LEFT, 1, 0)) // Detach.
        assertTrue(f.controls.keyPressed(GLFW_KEY_ENTER, 2, 0))
        assertEquals(listOf(DropRequest(f.group.id, f.a.id, Destination.DetachNearby)), f.committed)
        assertEquals(listOf(true, false), f.organizationChanges)
        assertNull(f.controls.popupBounds)
    }

    @Test
    fun `held keyboard page close is executed once and never falls through after the popup ends`() {
        val f = Fixture()
        val enter = GLFW_KEY_ENTER
        f.onOrganization = { f.editing = it; f.inputRevision++ }
        assertTrue(f.controls.openAuxiliary(f.group.id))
        f.controls.holdKeyUntilRelease(enter, 28) // The property editor opened the menu with this Enter.
        assertTrue(f.controls.keyPressed(GLFW_KEY_LEFT, 1, 0)) // Focus Close.
        assertTrue(f.controls.keyPressed(enter, 28, 0))
        assertTrue(f.closed.isEmpty())
        assertTrue(f.controls.keyReleased(enter, 28, 0))
        assertTrue(f.controls.keyPressed(enter, 28, 0))
        assertEquals(listOf(f.a.id), f.closed)
        assertEquals(listOf(true, false), f.organizationChanges)
        assertTrue(f.controls.keyPressed(enter, 28, 0))
        assertTrue(f.controls.keyReleased(enter, 28, 0))
        assertEquals(listOf(f.a.id), f.closed)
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
        val sourceBounds = UiRect(9.5, 4.5, 162.0, 63.0)
        val group = Group("source", sourceBounds, "default", ModuleTitleDisplay.ALWAYS, listOf(a, b), a.id,
            title = title("source", sourceBounds), content = sourceBounds.copy(top = 13.5, height = 54.0))
        val target = Group("target", UiRect(190.5, 23.5, 162.0, 54.0), "default", ModuleTitleDisplay.ON_HOVER, listOf(c), c.id)
        val hoverTitle = title(target.id, UiRect(190.5, 14.5, 162.0, 9.0), UiSurface.HOVER_TITLE)
        var clock = 0L
        val activations = mutableListOf<String>()
        var groups = listOf(group)
        var busy = false
        var editing = false
        var canOrganize = true
        var inputRevision = 0L
        var keyboardAvailable = true
        var upper: UiRect? = null
        var validate: (DropRequest) -> Preview? = { null }
        val selected = mutableListOf<CarriedPageId>()
        val closed = mutableListOf<CarriedPageId>()
        val committed = mutableListOf<DropRequest>()
        val organizationChanges = mutableListOf<Boolean>()
        var onOrganization: (Boolean) -> Unit = {}
        var onCommit: () -> Unit = {}
        val controls: CarriedTabControls = CarriedTabControls(
            snapshot = { Snapshot(groups, UiRect(0.0, 0.0, 450.0, 250.0), editing, busy, inputRevision) },
            pointerOwner = ::pointerOwner, select = selected::add, close = closed::add,
            preview = { validate(it) }, commit = { committed += it; onCommit() }, focusNative = { it.setFocused(true) },
            keyboardAvailable = { keyboardAvailable },
            canOrganize = { canOrganize },
            organizingChanged = { organizationChanges += it; onOrganization(it) },
            windowAt = { x, y -> groups.lastOrNull { it.bounds.contains(x, y) }?.id },
            activateWindow = { activations.add(it) },
            nowMillis = { clock },
        )

        private fun pointerOwner(x: Double, y: Double): UiSurface? = when {
            controls.popupBounds?.contains(x, y) == true -> UiSurface.POPUP
            upper?.contains(x, y) == true -> UiSurface.MANAGEMENT
            else -> groups.mapNotNull { it.title }.filter { it.contains(x, y) }.maxByOrNull { it.surface.z }?.surface
                ?: UiSurface.MODULE.takeIf { groups.any { it.content.contains(x, y) } }
        }

        fun title(id: String, bounds: UiRect, surface: UiSurface = UiSurface.MODULE_TITLE): ModuleTitle {
            val row = bounds.copy(height = 9.0)
            return ModuleTitle(id, row, surface, true, bounds, row, listOf(row), "")
        }

        private fun page(token: Long, name: String, source: String) =
            Page(CarriedPageId(10, token), Component.literal(name), Component.literal(source))
    }
}

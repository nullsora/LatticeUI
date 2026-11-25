package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.GridOffset
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.ControlModuleLayout
import com.nullsora.latticeui.shared.catalog.ControlAction
import com.nullsora.latticeui.layout.SavedModule
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.nullsora.latticeui.client.support.withNativeWidgetAudio

class ControlModuleGeometryTest {
    @Test
    fun `real native widgets dispatch the described actions with no hidden third button in shared layouts`() {
        for (kind in LayoutKind.entries) for (variant in ModuleType.INVENTORY_CONTROLS.variantsFor(kind)) {
            val geometry = ControlModuleGeometry(UiRect(9.5, 9.5, variant.size.width.toDouble(), variant.size.height.toDouble()),
                ControlModuleLayout.forVariant(variant.stableId, kind))
            val activated = mutableListOf<ControlAction>()
            val buttons = geometry.createButtons(editing = false, managementOpen = false, modulesEditable = false, activated::add)
            assertEquals(geometry.actions.size, buttons.size)
            if (kind == LayoutKind.SHARED_OVERLAY) {
                assertEquals(listOf(ControlAction.EDIT, ControlAction.MANAGEMENT), geometry.actions)
                assertEquals(2, buttons.size)
            }
            for ((index, button) in buttons.withIndex()) {
                val action = geometry.actions[index]
                val rect = geometry.visibleButton(action)
                assertTrue(button.active && button.visible)
                assertEquals(geometry.layout.buttonSize, button.width)
                assertEquals(geometry.layout.buttonSize, button.height)
                assertTrue(withNativeWidgetAudio { button.mouseClicked(geometry.widgetMouseX(rect.left + 1), geometry.widgetMouseY(rect.top + 1), 0) })
                assertEquals(action, activated.last())
                if (action == ControlAction.VANILLA_INVENTORY)
                    assertEquals(Component.translatable(if (geometry.compact) "screen.latticeui.controls.vanilla_inventory_compact"
                        else "screen.latticeui.controls.vanilla_inventory"), button.message)
            }
            assertEquals(geometry.actions, activated)
        }
    }

    @Test
    fun `three button footprints use integer local cells and matching native hits at a fractional origin`() {
        val footprints = mapOf(
            "standard_vertical_three" to UiRect(9.5, 9.5, 36.0, 90.0),
            "standard_horizontal_three" to UiRect(9.5, 9.5, 90.0, 36.0),
            "compact_horizontal_three" to UiRect(9.5, 9.5, 54.0, 18.0),
            "compact_vertical_three" to UiRect(9.5, 9.5, 18.0, 54.0),
        )
        for ((id, bounds) in footprints) {
            val geometry = ControlModuleGeometry(bounds, ControlModuleLayout.forVariant(id))
            assertEquals(3, geometry.buttons.size)
            assertEquals(listOf(ControlAction.EDIT, ControlAction.MANAGEMENT, ControlAction.VANILLA_INVENTORY), geometry.actions)
            for ((buttonIndex, local) in geometry.buttons.withIndex()) {
                assertEquals(if (id.startsWith("standard_")) 24.0 else 18.0, local.width)
                assertEquals(local.width, local.height)
                assertEquals(local.left.toInt().toDouble(), local.left)
                assertEquals(local.top.toInt().toDouble(), local.top)
                assertTrue(local.left >= 0 && local.top >= 0 && local.right <= bounds.width && local.bottom <= bounds.height)
                val visible = geometry.visibleButton(buttonIndex)
                val native = geometry.widgetButton(buttonIndex)
                val widget = Button.builder(Component.literal("control")) {}.bounds(native.left.toInt(), native.top.toInt(),
                    native.width.toInt(), native.height.toInt()).build()
                assertTrue(widget.isMouseOver(geometry.widgetMouseX(visible.left), geometry.widgetMouseY(visible.top)))
                assertFalse(widget.isMouseOver(geometry.widgetMouseX(visible.right), geometry.widgetMouseY(visible.top)))
                assertFalse(widget.isMouseOver(geometry.widgetMouseX(visible.left - 0.01), geometry.widgetMouseY(visible.top)))
            }
            assertTrue(geometry.buttons.zipWithNext().all { (a, b) -> !a.intersects(b) })
        }
    }

    @Test
    fun `top left controls center both buttons and the edit highlight inside the grid footprint`() {
        val geometry = ControlModuleGeometry(UiRect(9.0, 9.0, 36.0, 63.0), ControlModuleLayout.STANDARD_VERTICAL)
        val first = geometry.buttons[0]
        val second = geometry.buttons[1]
        assertEquals(6.0, first.left)
        assertEquals(6.0, geometry.bounds.width - first.right)
        assertEquals(5.0, first.top)
        assertEquals(5.0, second.top - first.bottom)
        assertEquals(5.0, geometry.bounds.height - second.bottom)
        assertEquals(UiRect(5.0, 4.0, 26.0, 26.0), geometry.editHighlight)
        assertEquals(1.0, first.left - geometry.editHighlight.left)
        assertEquals(1.0, geometry.editHighlight.right - first.right)
        assertEquals(1.0, first.top - geometry.editHighlight.top)
        assertEquals(1.0, geometry.editHighlight.bottom - first.bottom)
        assertEquals(geometry.visibleButton(0), geometry.widgetButton(0))
        assertEquals(0f, geometry.fractionX)
        assertEquals(0f, geometry.fractionY)
    }

    @Test
    fun `center anchored controls paint and click on the same half pixel aligned buttons`() {
        val session = LayoutSession(LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(801, 601) }
        session.loadSaved(listOf(SavedModule(ModuleType.INVENTORY_CONTROLS.stableId, "controls-1",
            GridOffset(12, 0), LayoutAnchor.CENTER, ModuleType.INVENTORY_CONTROLS.defaultSize, false,
            variantId = ModuleType.INVENTORY_CONTROLS.defaultVariantId)))
        val geometry = ControlModuleGeometry(session.visibleModuleViews.single().displayBounds!!, ControlModuleLayout.STANDARD_VERTICAL)
        assertEquals(UiRect(508.5, 300.5, 36.0, 63.0), geometry.bounds)
        assertEquals(UiRect(514.5, 305.5, 24.0, 24.0), geometry.visibleButton(0))
        assertEquals(UiRect(514.5, 334.5, 24.0, 24.0), geometry.visibleButton(1))
        assertEquals(UiRect(514.0, 305.0, 24.0, 24.0), geometry.widgetButton(0))
        assertEquals(UiRect(514.0, 334.0, 24.0, 24.0), geometry.widgetButton(1))
        assertEquals(0.5f, geometry.fractionX)
        assertEquals(0.5f, geometry.fractionY)
        assertEquals(513, geometry.renderMouseX(514.49))
        assertEquals(514, geometry.renderMouseX(514.5))
        assertEquals(538, geometry.renderMouseX(538.5))
        assertEquals(304, geometry.renderMouseY(305.49))
        assertEquals(305, geometry.renderMouseY(305.5))

        val widget = geometry.widgetButton(0)
        val button = Button.builder(Component.literal("E")) { }
            .bounds(widget.left.toInt(), widget.top.toInt(), 24, 24).build()
        // Native Button.mouseClicked needs an initialized Minecraft sound manager; isMouseOver
        // is the public hit check it performs before dispatching an actual click.
        fun hitAt(x: Double, y: Double): Boolean = button.isMouseOver(geometry.widgetMouseX(x), geometry.widgetMouseY(y))
        assertFalse(geometry.visibleButton(0).contains(514.49, 305.5))
        assertFalse(hitAt(514.49, 305.5))
        assertFalse(hitAt(514.5, 305.49))
        assertTrue(hitAt(514.5, 305.5))
        assertFalse(hitAt(538.5, 305.5))
        assertFalse(hitAt(514.5, 329.5))
        val settings = geometry.widgetButton(1)
        val settingsButton = Button.builder(Component.literal("⚙")) { }
            .bounds(settings.left.toInt(), settings.top.toInt(), 24, 24).build()
        assertTrue(settingsButton.isMouseOver(geometry.widgetMouseX(514.5), geometry.widgetMouseY(334.5)))
        assertFalse(settingsButton.isMouseOver(geometry.widgetMouseX(514.5), geometry.widgetMouseY(358.5)))
    }
}

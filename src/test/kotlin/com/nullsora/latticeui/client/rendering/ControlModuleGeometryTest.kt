package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.GridOffset
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.ControlModuleLayout
import com.nullsora.latticeui.layout.SavedModule
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.nullsora.latticeui.client.support.withNativeWidgetAudio

class ControlModuleGeometryTest {
    @Test
    fun `both layouts use one centered native gear with a hit rect matching the painted cell`() {
        for (kind in LayoutKind.entries) for (variant in ModuleType.INVENTORY_CONTROLS.variantsFor(kind)) {
            val layout = ControlModuleLayout.forVariant(variant.stableId)
            val bounds = UiRect(9.5, 9.5, variant.size.width.toDouble(), variant.size.height.toDouble())
            val geometry = ControlModuleGeometry(bounds, layout)
            val rect = geometry.visibleButton
            val buttonSize = if (layout == ControlModuleLayout.ROOMY) 24 else 18
            val margin = if (layout == ControlModuleLayout.ROOMY) 6.0 else 0.0
            assertEquals(margin, rect.left - bounds.left)
            assertEquals(margin, rect.top - bounds.top)
            assertEquals(margin, bounds.right - rect.right)
            assertEquals(margin, bounds.bottom - rect.bottom)
            var activations = 0
            val button = geometry.createButton(managementOpen = false) { activations++ }
            assertEquals(Component.literal("⚙"), button.message)
            assertTrue(button.active && button.visible)
            assertEquals(buttonSize, button.width)
            assertEquals(buttonSize, button.height)
            val x = geometry.widgetMouseX(rect.left)
            val y = geometry.widgetMouseY(rect.top)
            assertFalse(button.isMouseOver(x - 0.01, y))
            assertFalse(button.isMouseOver(geometry.widgetMouseX(rect.right), y))
            withNativeWidgetAudio {
                assertTrue(button.mouseClicked(x, y, 0))
            }
            assertEquals(1, activations)
        }
    }

    @Test
    fun `top left controls use the same coordinates for painting and native input`() {
        val geometry = ControlModuleGeometry(UiRect(9.0, 9.0, 36.0, 36.0), ControlModuleLayout.ROOMY)
        assertEquals(UiRect(15.0, 15.0, 24.0, 24.0), geometry.visibleButton)
        assertEquals(geometry.visibleButton, geometry.widgetButton)
        assertEquals(0f, geometry.fractionX)
        assertEquals(0f, geometry.fractionY)
    }

    @Test
    fun `center anchored gear paints and clicks on the same half pixel aligned cell`() {
        val session = LayoutSession(LayoutKind.BACKPACK, listOf(ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(801, 601) }
        session.loadSaved(listOf(SavedModule(ModuleType.INVENTORY_CONTROLS.stableId, "controls-1",
            GridOffset(12, 0), LayoutAnchor.CENTER, ModuleType.INVENTORY_CONTROLS.defaultSize, false,
            variantId = ModuleType.INVENTORY_CONTROLS.defaultVariantId, titleDisplay = ModuleTitleDisplay.ON_HOVER)))
        val geometry = ControlModuleGeometry(requireNotNull(session.visibleModuleViews.single().contentBounds), ControlModuleLayout.ROOMY)
        assertEquals(UiRect(508.5, 300.5, 36.0, 36.0), geometry.bounds)
        assertEquals(UiRect(514.5, 306.5, 24.0, 24.0), geometry.visibleButton)
        assertEquals(UiRect(514.0, 306.0, 24.0, 24.0), geometry.widgetButton)
        assertEquals(0.5f, geometry.fractionX)
        assertEquals(0.5f, geometry.fractionY)
        assertEquals(513, geometry.renderMouseX(514.49))
        assertEquals(514, geometry.renderMouseX(514.5))
        assertEquals(538, geometry.renderMouseX(538.5))
        assertEquals(305, geometry.renderMouseY(306.49))
        assertEquals(306, geometry.renderMouseY(306.5))

        val button = geometry.createButton(managementOpen = false) { }
        // Native Button.mouseClicked needs an initialized Minecraft sound manager; isMouseOver
        // is the public hit check it performs before dispatching an actual click.
        fun hitAt(x: Double, y: Double): Boolean = button.isMouseOver(geometry.widgetMouseX(x), geometry.widgetMouseY(y))
        assertFalse(geometry.visibleButton.contains(514.49, 306.5))
        assertFalse(hitAt(514.49, 306.5))
        assertFalse(hitAt(514.5, 306.49))
        assertTrue(hitAt(514.5, 306.5))
        assertFalse(hitAt(538.5, 306.5))
        assertFalse(hitAt(514.5, 330.5))
    }
}

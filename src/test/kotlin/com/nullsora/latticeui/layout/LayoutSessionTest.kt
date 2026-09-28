package com.nullsora.latticeui.layout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LayoutSessionTest {
    private fun session(width: Int = 800, height: Int = 600) = LayoutSession(
        availableTypes = listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR),
    ).also { it.resize(width, height) }

    @Test
    fun `edit grid lines retain fractional origins across viewport changes`() {
        val layout = session(801, 601)
        val main = layout.moduleViews.first()
        assertEquals(UiRect(319.5, 273.5, 162.0, 54.0), main.displayBounds)
        assertEquals(EditGridGuide(319.5, 273.5, 400.5, 300.5), layout.editGridGuide())
        val before = main.gridOffset
        layout.resize(803, 603)
        assertEquals(UiRect(320.5, 274.5, 162.0, 54.0), layout.moduleViews.first().displayBounds)
        assertEquals(before, layout.moduleViews.first().gridOffset)
    }

    @Test
    fun `edit dragging snaps to nine pixels without moving another module`() {
        val layout = session()
        val originalMain = layout.moduleViews.first()
        val originalHotbar = layout.moduleViews.last()
        val bounds = originalMain.displayBounds!!
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.mouseClicked(bounds.left + 2, bounds.top + 2, 0))
        assertTrue(layout.mouseDragged(bounds.left + 12, bounds.top + 2, 0))
        assertEquals(GridOffset(1, 0), layout.moduleViews.first().dragPreviewOffset)
        assertEquals(bounds.translated(GRID_SIZE, 0.0), layout.moduleViews.first().displayBounds)
        assertTrue(layout.mouseReleased(bounds.left + 12, bounds.top + 2, 0))
        assertEquals(GridOffset(1, 0), layout.moduleViews.first().gridOffset)
        assertEquals(originalHotbar.displayBounds, layout.moduleViews.last().displayBounds)
        layout.setMode(LayoutMode.USE)
        assertFalse(layout.mouseClicked(bounds.left + 10, bounds.top + 2, 0))
        assertFalse(layout.hasInputCapture)
    }

    @Test
    fun `invalid overlap preview does not commit but retains last valid location`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        val main = layout.moduleViews.first()
        val bounds = main.displayBounds!!
        assertTrue(layout.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        val hotbar = layout.moduleViews.last().displayBounds!!
        assertTrue(layout.mouseDragged(hotbar.left + 1, hotbar.top + 1, 0))
        assertFalse(layout.moduleViews.first().isDragPreviewValid)
        assertTrue(layout.mouseReleased(hotbar.left + 1, hotbar.top + 1, 0))
        assertEquals(main.gridOffset, layout.moduleViews.first().gridOffset)
        assertEquals(bounds, layout.moduleViews.first().displayBounds)
    }

    @Test
    fun `wrong-button release and edit non-primary presses remain captured until matching release`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        val b = layout.moduleViews.first().displayBounds!!
        assertTrue(layout.mouseClicked(b.left + 1, b.top + 1, 1))
        assertTrue(layout.hasInputConsumption)
        assertTrue(layout.mouseReleased(b.left + 1, b.top + 1, 0))
        assertTrue(layout.hasInputConsumption)
        assertTrue(layout.mouseReleased(b.left + 1, b.top + 1, 1))
        assertFalse(layout.hasInputConsumption)
        assertTrue(layout.mouseClicked(b.left + 1, b.top + 1, 0))
        assertTrue(layout.mouseReleased(b.left + 1, b.top + 1, 1))
        assertTrue(layout.hasInputCapture)
        layout.close()
        assertFalse(layout.hasInputConsumption)
    }

    @Test
    fun `mode resize and close discard previews without changing committed offsets`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        val initial = layout.moduleViews.first().gridOffset
        val b = layout.moduleViews.first().displayBounds!!
        assertTrue(layout.mouseClicked(b.left + 1, b.top + 1, 0))
        assertTrue(layout.mouseDragged(b.left + 20, b.top + 1, 0))
        layout.resize(801, 601)
        assertFalse(layout.hasInputCapture)
        assertEquals(initial, layout.moduleViews.first().gridOffset)
        val shifted = layout.moduleViews.first().displayBounds!!
        assertTrue(layout.mouseClicked(shifted.left + 1, shifted.top + 1, 0))
        assertTrue(layout.mouseDragged(shifted.left + 20, shifted.top + 1, 0))
        layout.setMode(LayoutMode.USE)
        assertEquals(initial, layout.moduleViews.first().gridOffset)
        assertFalse(layout.hasInputCapture)
    }

    @Test
    fun `hiding and removing a module do not duplicate the other singleton`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        val (main, hotbar) = layout.moduleViews
        assertFalse(layout.canAdd(ModuleType.INVENTORY_MAIN))
        assertTrue(layout.hideModule(main.instanceId))
        assertFalse(layout.canAdd(ModuleType.INVENTORY_MAIN))
        assertFalse(layout.hasVisibleModuleAt(main.displayBounds!!.left + 1, main.displayBounds.top + 1))
        assertTrue(layout.removeModule(main.instanceId))
        assertTrue(layout.canAdd(ModuleType.INVENTORY_MAIN))
        val replacement = requireNotNull(layout.addModule(ModuleType.INVENTORY_MAIN))
        assertNotEquals(main.instanceId, replacement.instanceId)
        assertEquals(2, layout.moduleViews.size)
        assertEquals(hotbar.instanceId, layout.moduleViews.first().instanceId)
    }

    @Test
    fun `overlay has no backpack defaults or addable inventory modules`() {
        val overlay = LayoutSession(LayoutKind.SHARED_OVERLAY)
        overlay.resize(800, 600)
        assertTrue(overlay.moduleViews.isEmpty())
        overlay.setMode(LayoutMode.EDIT)
        assertFalse(overlay.canAdd(ModuleType.INVENTORY_HOTBAR))
        assertNull(overlay.addModule(ModuleType.INVENTORY_HOTBAR))
        assertNull(overlay.addModule(ModuleType.INVENTORY_HOTBAR))
        overlay.resetToDefaultLayout()
        assertTrue(overlay.moduleViews.isEmpty())
    }

    @Test
    fun `fixed inventory sizes reject resize in both modes`() {
        val layout = session()
        val main = layout.moduleViews.first()
        assertFalse(layout.resizeModule(main.instanceId, 162, 54))
        layout.setMode(LayoutMode.EDIT)
        assertFalse(layout.resizeModule(main.instanceId, 180, 62)) // Old padded size is no longer a valid footprint.
        assertFalse(layout.resizeModule(main.instanceId, 162, 72))
        assertEquals(ModuleSize(162, 54), layout.moduleViews.first().size)
    }

    @Test
    fun `anchor updates snap near the old location and hidden modules can be recovered`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        val main = layout.moduleViews.first()
        val bounds = main.displayBounds
        assertTrue(layout.setAnchor(main.instanceId, LayoutAnchor.TOP_LEFT))
        val snapped = layout.moduleViews.first().displayBounds!!
        assertTrue(kotlin.math.abs(snapped.left - bounds!!.left) <= GRID_SIZE / 2)
        assertTrue(kotlin.math.abs(snapped.top - bounds.top) <= GRID_SIZE / 2)
        assertEquals(LayoutAnchor.TOP_LEFT, layout.moduleViews.first().anchor)
        assertTrue(layout.hideModule(main.instanceId))
        assertNull(layout.moduleViews.first().displayBounds)
        assertTrue(layout.recoverModule(main.instanceId))
        assertEquals(snapped, layout.moduleViews.first().displayBounds)
    }

    @Test
    fun `collapsed modules keep committed positions and reappear on viewport expansion`() {
        val layout = session()
        val original = layout.moduleViews.map { it.gridOffset }
        layout.resize(180, 100)
        assertTrue(layout.moduleViews.any { it.isTemporarilyCollapsed })
        assertEquals(original, layout.moduleViews.map { it.gridOffset })
        layout.resize(800, 600)
        assertEquals(2, layout.visibleModuleViews.size)
        assertEquals(original, layout.moduleViews.map { it.gridOffset })
    }

    @Test
    fun `geometry metrics exclude passive reads and count placement checks separately`() {
        val layout = session()
        val before = layout.layoutMetrics
        repeat(5) { layout.moduleViews; layout.visibleModuleViews; layout.editGridGuide() }
        assertEquals(before.calculationCount, layout.layoutMetrics.calculationCount)
        layout.setMode(LayoutMode.EDIT)
        assertFalse(layout.canAdd(ModuleType.INVENTORY_MAIN))
        assertEquals(before.placementEvaluationCount, layout.layoutMetrics.placementEvaluationCount)
        val b = layout.moduleViews.first().displayBounds!!
        assertTrue(layout.mouseClicked(b.left + 1, b.top + 1, 0))
        assertTrue(layout.mouseDragged(b.left + 10, b.top + 1, 0))
        assertTrue(layout.layoutMetrics.placementEvaluationCount > before.placementEvaluationCount)
        layout.close()
    }

    @Test
    fun `display numbers compact after removal while instance ids remain unique`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        val first = layout.moduleViews.first()
        val second = layout.moduleViews.last()
        assertTrue(layout.removeModule(first.instanceId))
        assertEquals(1, layout.moduleViews.single().instanceNumber)
        assertEquals(second.instanceId, layout.moduleViews.single().instanceId)
        val added = requireNotNull(layout.addModule(ModuleType.INVENTORY_MAIN))
        assertEquals(2, added.instanceNumber)
        assertNotEquals(first.instanceId, added.instanceId)
    }
}

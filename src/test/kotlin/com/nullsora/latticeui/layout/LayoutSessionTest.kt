package com.nullsora.latticeui.layout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class LayoutSessionTest {
    @Test
    fun `transient public overlay can expand one shulker beside native chest without duplicating backpack input`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY)
        session.resize(540, 320)
        assertTrue(session.moduleViews.isEmpty())
        val nativeBounds = UiRect(182.0, 54.0, 176.0, 168.0)
        val placement = session.planChestPrototypeShulker(nativeBounds, true)
        assertNotNull(placement)
        val view = session.activateCarriedContainer(placement!!)!!
        assertEquals(UiRect(369.0, 54.0, 162.0, 63.0), view.displayBounds)
        assertFalse(view.displayBounds!!.intersects(nativeBounds))
        assertTrue(session.hasVisibleModuleAt(370.25, 55.75)) // blank title belongs to the module, not outside-drop
        assertFalse(session.hasVisibleModuleAt(368.75, 55.75))
        assertFalse(session.mouseClicked(370.25, 55.75, 0)) // vanilla owns inventory gestures
        assertFalse(session.hasInputConsumption)
        assertNull(session.planChestPrototypeShulker(nativeBounds, true))
        session.resize(320, 240)
        assertEquals(listOf(view.instanceId), session.collapsedCarriedContainerIds)
        assertFalse(session.hasVisibleModuleAt(370.25, 55.75))
        session.close()
        assertTrue(session.moduleViews.isEmpty())
        assertNull(session.planChestPrototypeShulker(UiRect(72.0, 36.0, 176.0, 168.0), true), "no invisible offscreen access")
    }
    @Test
    fun `variant definitions require the native slot count and complete cells inside their footprint`() {
        fun define(grid: ModuleGridSize, offsets: List<ModuleSlotOffset>) =
            ModuleVariant("example", "example", grid, 4, offsets)
        val horizontal = listOf(ModuleSlotOffset(0, 0), ModuleSlotOffset(18, 0),
            ModuleSlotOffset(36, 0), ModuleSlotOffset(54, 0))
        assertEquals(horizontal, define(ModuleGridSize(8, 2), horizontal).slotOffsets)
        assertThrows(IllegalArgumentException::class.java) {
            define(ModuleGridSize(8, 2), horizontal.dropLast(1))
        }
        for (invalid in listOf(ModuleSlotOffset(-1, 0), ModuleSlotOffset(0, -1),
            ModuleSlotOffset(55, 0), ModuleSlotOffset(0, 1))) {
            assertThrows(IllegalArgumentException::class.java) {
                define(ModuleGridSize(8, 2), horizontal.dropLast(1) + invalid)
            }
        }
        val crafting = ModuleType.INVENTORY_CRAFTING.variants.single { it.stableId == "horizontal" }
        assertEquals(5, crafting.slotOffsets.size)
        assertThrows(IllegalArgumentException::class.java) {
            ModuleVariant("missing-result", "example", crafting.gridSize, 5, crafting.slotOffsets.drop(1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ModuleVariant("outside-result", "example", crafting.gridSize, 5,
                listOf(ModuleSlotOffset(55, 9)) + crafting.slotOffsets.drop(1))
        }
    }

    private fun session(width: Int = 800, height: Int = 600) = LayoutSession(
        availableTypes = listOf(ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR),
    ).also { it.resize(width, height) }

    @Test
    fun `nine anchors attach module corners without losing half pixels on odd viewports`() {
        val left = mapOf(0.0 to 0.0, 0.5 to 400.5, 1.0 to 639.0)
        val top = mapOf(0.0 to 0.0, 0.5 to 300.5, 1.0 to 547.0)
        for (anchor in LayoutAnchor.entries) {
            val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_MAIN)).also { it.resize(801, 601) }
            layout.loadSaved(listOf(SavedModule(ModuleType.INVENTORY_MAIN.stableId, "main-1",
                GridOffset(0, 0), anchor, ModuleType.INVENTORY_MAIN.defaultSize, false)))
            assertEquals(UiRect(left.getValue(anchor.horizontalFactor), top.getValue(anchor.verticalFactor), 162.0, 54.0),
                layout.visibleModuleViews.single().displayBounds, "$anchor attached edge")
        }
    }

    @Test
    fun `default grid offsets preserve the visible backpack arrangement with corner anchors`() {
        val layout = LayoutSession().also { it.resize(800, 600) }
        val expected = mapOf(
            ModuleType.INVENTORY_MAIN to (GridOffset(-9, -3) to UiRect(319.0, 273.0, 162.0, 54.0)),
            ModuleType.INVENTORY_HOTBAR to (GridOffset(-9, 5) to UiRect(319.0, 345.0, 162.0, 18.0)),
            ModuleType.INVENTORY_EQUIPMENT to (GridOffset(-14, -4) to UiRect(274.0, 264.0, 18.0, 72.0)),
            ModuleType.INVENTORY_OFFHAND to (GridOffset(-13, 6) to UiRect(283.0, 354.0, 18.0, 18.0)),
            ModuleType.PLAYER_PREVIEW to (GridOffset(11, -4) to UiRect(499.0, 264.0, 54.0, 72.0)),
        )
        expected.forEach { (type, position) ->
            val module = layout.visibleModuleViews.single { it.type == type }
            assertEquals(position.first, module.gridOffset, "$type offset")
            assertEquals(position.second, module.displayBounds, "$type visible bounds")
        }
        assertEquals(UiRect(9.0, 9.0, 36.0, 63.0),
            layout.visibleModuleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }.displayBounds)
    }

    @Test
    fun `registered footprints use grid units and expose pixel sizes at runtime`() {
        val sizes = mapOf(
            ModuleType.INVENTORY_MAIN to ModuleGridSize(18, 6),
            ModuleType.INVENTORY_HOTBAR to ModuleGridSize(18, 2),
            ModuleType.INVENTORY_EQUIPMENT to ModuleGridSize(2, 8),
            ModuleType.INVENTORY_OFFHAND to ModuleGridSize(2, 2),
            ModuleType.PLAYER_PREVIEW to ModuleGridSize(6, 8),
            ModuleType.INVENTORY_CONTROLS to ModuleGridSize(4, 7),
        )
        sizes.forEach { (type, gridSize) ->
            assertEquals(gridSize, type.defaultGridSize)
            assertEquals(gridSize.toPixels(), type.defaultSize)
            assertEquals(ModuleGridSize(1, 1), type.stepGridSize)
        }
        assertEquals(ModuleGridSize(2, 2), ModuleType.INVENTORY_EQUIPMENT.minGridSize)
        assertEquals(ModuleGridSize(8, 8), ModuleType.INVENTORY_EQUIPMENT.maxGridSize)
        assertEquals(listOf(ModuleGridSize(2, 8), ModuleGridSize(8, 2), ModuleGridSize(4, 4)),
            ModuleType.INVENTORY_EQUIPMENT.variants.map { it.gridSize })
        assertEquals(ModuleSize(27, 27), ModuleGridSize(3, 3).toPixels())
    }

    @Test
    fun `even and odd footprints share the center grid origin and anchor switching stays near the old bounds`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.INVENTORY_MAIN))
            .also { it.resize(801, 601) }
        layout.loadSaved(listOf(
            SavedModule(ModuleType.INVENTORY_CONTROLS.stableId, "controls-1", GridOffset(12, 0),
                LayoutAnchor.CENTER, ModuleType.INVENTORY_CONTROLS.defaultSize, false),
            SavedModule(ModuleType.INVENTORY_MAIN.stableId, "main-2", GridOffset(-9, -3),
                LayoutAnchor.CENTER, ModuleType.INVENTORY_MAIN.defaultSize, false),
        ))
        val control = layout.moduleViews.single { it.type == ModuleType.INVENTORY_CONTROLS }
        val main = layout.moduleViews.single { it.type == ModuleType.INVENTORY_MAIN }
        assertEquals(UiRect(508.5, 300.5, 36.0, 63.0), control.displayBounds)
        assertEquals(UiRect(319.5, 273.5, 162.0, 54.0), main.displayBounds)
        assertEquals(EditGridGuide(400.5, 300.5, 400.5, 300.5), layout.editGridGuide(control.instanceId))
        assertEquals(layout.editGridGuide(control.instanceId), layout.editGridGuide(main.instanceId))
        layout.setMode(LayoutMode.EDIT)
        for (anchor in LayoutAnchor.entries) {
            if (anchor == LayoutAnchor.CENTER) continue
            val before = layout.moduleViews.single { it.instanceId == main.instanceId }.displayBounds!!
            assertTrue(layout.setAnchor(main.instanceId, anchor), "$anchor conversion")
            val after = layout.moduleViews.single { it.instanceId == main.instanceId }.displayBounds!!
            assertTrue(kotlin.math.abs(after.left - before.left) <= GRID_SIZE / 2, "$anchor x snap")
            assertTrue(kotlin.math.abs(after.top - before.top) <= GRID_SIZE / 2, "$anchor y snap")
        }
        val beforeResize = layout.moduleViews.single { it.instanceId == main.instanceId }.displayBounds!!
        layout.resize(803, 603)
        assertEquals(beforeResize.translated(2.0, 2.0),
            layout.moduleViews.single { it.instanceId == main.instanceId }.displayBounds)
        assertEquals(UiRect(509.5, 301.5, 36.0, 63.0),
            layout.moduleViews.single { it.instanceId == control.instanceId }.displayBounds)
    }

    @Test
    fun `edit grid lines retain fractional origins across viewport changes`() {
        val layout = session(801, 601)
        val main = layout.moduleViews.first()
        assertEquals(UiRect(319.5, 273.5, 162.0, 54.0), main.displayBounds)
        assertEquals(EditGridGuide(400.5, 300.5, 400.5, 300.5), layout.editGridGuide())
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
        assertEquals(GridOffset(-8, -3), layout.moduleViews.first().dragPreviewOffset)
        assertEquals(bounds.translated(GRID_SIZE, 0.0), layout.moduleViews.first().displayBounds)
        assertTrue(layout.mouseReleased(bounds.left + 12, bounds.top + 2, 0))
        assertEquals(GridOffset(-8, -3), layout.moduleViews.first().gridOffset)
        assertEquals(originalHotbar.displayBounds, layout.moduleViews.last().displayBounds)
        layout.setMode(LayoutMode.USE)
        assertFalse(layout.mouseClicked(bounds.left + 10, bounds.top + 2, 0))
        assertFalse(layout.hasInputCapture)
    }

    @Test
    fun `edit preview keeps a separate committed footprint until the drop is accepted`() {
        val layout = session(801, 601)
        layout.setMode(LayoutMode.EDIT)
        val initial = layout.visibleModuleViews.first()
        val other = layout.visibleModuleViews.last()
        val original = initial.displayBounds!!
        val revision = layout.layoutRevision
        assertTrue(layout.mouseClicked(original.left + 1, original.top + 1, 0))
        assertTrue(layout.mouseDragged(original.left + 10, original.top + 1, 0))
        val preview = layout.visibleModuleViews.first()
        assertEquals(original, preview.committedBounds)
        assertEquals(original.translated(9.0, 0.0), preview.displayBounds)
        assertTrue(preview.isDragging)
        assertEquals(other.displayBounds, layout.visibleModuleViews.last().displayBounds)
        assertEquals(revision, layout.layoutRevision)
        assertTrue(layout.mouseReleased(original.left + 10, original.top + 1, 0))
        val committed = layout.visibleModuleViews.first()
        assertEquals(preview.displayBounds, committed.committedBounds)
        assertEquals(committed.committedBounds, committed.displayBounds)
        assertFalse(committed.isDragging)
        assertEquals(revision + 1, layout.layoutRevision)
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

package com.nullsora.latticeui.layout
import com.nullsora.latticeui.api.ModuleGridSize
import com.nullsora.latticeui.shared.catalog.ModuleSlotOffset
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.ModuleVariant
import com.nullsora.latticeui.client.interaction.*
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleTitleDisplay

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
    fun `failed taskbar edits roll back the live instance position ordering and lookup indexes`() {
        val layout = session()
        val (main, hotbar) = layout.moduleViews
        val instance = requireNotNull(layout.instanceById(main.instanceId))
        val token = instance.visibilityToken
        val saved = layout.savedModules()
        layout.reserveMinimizedOrder(12)
        assertFalse(layout.commitEdit({ false }) { layout.minimizeModule(main.instanceId) })
        assertTrue(layout.instanceById(main.instanceId) === instance)
        assertTrue(instance.visibilityToken !== token, "retired input capabilities cannot be revived by rollback")
        assertEquals(main, layout.visibleModuleView(main.instanceId))
        assertTrue(layout.minimizedModuleViews.isEmpty())
        assertTrue(layout.minimizeModule(hotbar.instanceId))
        assertTrue(layout.minimizeModule(main.instanceId))
        val entries = layout.minimizedModuleViews
        assertEquals(listOf(hotbar.instanceId, main.instanceId), entries.map { it.instanceId })
        assertEquals(listOf(13L, 14L), entries.map { it.minimizedOrder })
        assertEquals(saved, layout.savedModules())
        assertNull(layout.visibleModuleView(main.instanceId))
        assertFalse(layout.isModuleExpanded(main.instanceId))
        val checkpoint = layout.checkpoint()
        val revision = layout.layoutRevision
        assertFalse(layout.commitEdit({ error("save failed") }) { layout.restoreModuleAt(main.instanceId, 40.0, 30.0) })
        assertEquals(revision, layout.layoutRevision)
        assertEquals(entries, layout.minimizedModuleViews)
        assertTrue(layout.restoreModuleAt(main.instanceId, 40.0, 30.0))
        assertNotEquals(main.gridOffset, layout.visibleModuleView(main.instanceId)?.gridOffset)
        assertTrue(layout.closeModule(hotbar.instanceId))
        layout.restore(checkpoint)
        assertEquals(entries, layout.minimizedModuleViews)
        assertTrue(layout.visibleModuleViews.isEmpty())
        assertEquals(saved, layout.savedModules())
        assertTrue(layout.restoreModule(main.instanceId))
        assertEquals(main, layout.visibleModuleView(main.instanceId))
    }

    @Test
    fun `manual restore previews the actual footprint and ignores native advice even when it changes`() {
        val type = ModuleType.INVENTORY_OFFHAND
        val layout = LayoutSession(availableTypes = listOf(type)).also { it.resize(180, 90) }
        for (anchor in listOf(LayoutAnchor.TOP_LEFT, LayoutAnchor.BOTTOM_RIGHT)) {
            layout.loadSaved(listOf(SavedModule(type.stableId, "item", GridOffset(0, 0), anchor,
                type.defaultSize, variantId = type.defaultVariantId, titleDisplay = ModuleTitleDisplay.ON_HOVER)))
            assertTrue(layout.applyMinimized("item", 4))
            assertEquals(0L, layout.layoutRevision)
            assertNull(layout.restorePreview("item", Double.NaN, 0.0))
            val preview = UiRect(18.0, 18.0, 18.0, 18.0)
            assertEquals(preview to true, layout.restorePreview("item", 20.0, 19.0))
            assertTrue(layout.minimizedModuleViews.single().isMinimized)
            layout.setProtectedBounds(preview)
            assertFalse(layout.restoreModuleAt("item", -20.0, 19.0))
            assertEquals(preview to true, layout.restorePreview("item", 20.0, 19.0))
            assertEquals(4L, layout.minimizedModuleViews.single().minimizedOrder)
            assertTrue(layout.restoreModuleAt("item", 20.0, 19.0))
            assertEquals(preview, layout.visibleModuleView("item")?.displayBounds)
            assertEquals(preview to true, layout.restorePreview("item", 20.0, 19.0))
        }
    }

    @Test
    fun `manual placement can use any single free position including the first and second rows with a hover title`() {
        val type = ModuleType.INVENTORY_OFFHAND
        for (anchor in LayoutAnchor.entries) for (row in 0..8) {
            val layout = LayoutSession(availableTypes = listOf(type)).also { it.resize(180, 90) }
            layout.loadSaved(listOf(SavedModule(type.stableId, "item", GridOffset(0, 0), anchor,
                type.defaultSize, variantId = type.defaultVariantId, titleDisplay = ModuleTitleDisplay.ON_HOVER)))
            assertTrue(layout.applyMinimized("item", 1))
            val y = row * GRID_SIZE
            layout.setProtectedRegions(buildList {
                if (y > 0) add(UiRect(0.0, 0.0, 180.0, y))
                if (y < 72) add(UiRect(0.0, y + 18, 180.0, 72 - y))
            })
            val expected = UiRect(18.0, y, 18.0, 18.0)
            assertEquals(expected to true, layout.restorePreview("item", 19.0, y), "$anchor row $row")
            assertTrue(layout.restoreModuleAt("item", 19.0, y))
            assertEquals(expected, layout.visibleModuleView("item")?.displayBounds)
        }
    }

    @Test
    fun `restore honors saved position over native advice and never overwrites a temporary move`() {
        val type = ModuleType.INVENTORY_OFFHAND
        val layout = LayoutSession(availableTypes = listOf(type)).also { it.resize(360, 180) }
        val saved = SavedModule(type.stableId, "item", GridOffset(22, 8), LayoutAnchor.TOP_LEFT,
            type.defaultSize, variantId = type.defaultVariantId)
        layout.loadSaved(listOf(saved))
        assertTrue(layout.minimizeModule("item"))
        layout.setProtectedBounds(UiRect(198.0, 72.0, 18.0, 18.0))
        assertTrue(layout.restoreModule("item"))
        assertEquals(saved.offset, layout.savedModules().single().offset)
        assertEquals(UiRect(198.0, 72.0, 18.0, 18.0), layout.visibleModuleViews.single().displayBounds)
        layout.loadSaved(listOf(saved.copy(offset = GridOffset(10000, 10000))))
        assertTrue(layout.applyMinimized("item", 1))
        assertTrue(layout.restoreModule("item"))
        assertEquals(GridOffset(10000, 10000), layout.savedModules().single().offset)
        assertEquals(UiRect(342.0, 162.0, 18.0, 18.0), layout.visibleModuleViews.single().committedBounds)
    }

    @Test
    fun `automatic additions prefer a half pixel gap but native advice never blocks snapping restoration or fallback`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_OFFHAND)).also { it.resize(181, 91) }
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.removeModule(layout.moduleViews.single().instanceId))
        val left = UiRect(0.0, 0.0, 90.5, 91.0)
        val right = UiRect(108.5, 0.0, 72.5, 91.0)
        layout.setProtectedRegions(listOf(left, right))
        assertTrue(layout.canAdd(ModuleType.INVENTORY_OFFHAND))
        val added = requireNotNull(layout.addModule(ModuleType.INVENTORY_OFFHAND))
        assertEquals(UiRect(90.5, 45.5, 18.0, 18.0), added.displayBounds)
        assertTrue(layout.setAnchor(added.instanceId, LayoutAnchor.TOP_LEFT))
        val snapped = UiRect(90.0, 45.0, 18.0, 18.0)
        assertEquals(snapped, layout.moduleViews.single().displayBounds)
        assertTrue(layout.minimizeModule(added.instanceId))
        layout.setProtectedRegions(listOf(left, right, added.displayBounds!!))
        assertTrue(layout.restoreModule(added.instanceId))
        assertEquals(snapped, layout.moduleViews.single().displayBounds)
        assertTrue(layout.removeModule(added.instanceId))
        layout.setProtectedRegions(listOf(left, right, UiRect(90.5, 0.0, 18.0, 91.0)))
        assertTrue(layout.canAdd(ModuleType.INVENTORY_OFFHAND))
        assertNotNull(layout.addModule(ModuleType.INVENTORY_OFFHAND))
    }

    @Test
    fun `a changed native suggestion does not cancel the current edit gesture`() {
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        val display = CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(1, 1)), "default")
        requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerRestore(display))))
        val revision = layout.layoutRevision
        val regions = listOf(UiRect(300.0, 200.0, 176.0, 166.0), UiRect(100.0, 200.0, 150.0, 166.0))
        layout.setProtectedRegions(regions)
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.mouseClicked(10.0, 10.0, 0))
        assertTrue(layout.mouseDragged(19.0, 10.0, 0))
        layout.setProtectedRegions(regions.toList())
        assertTrue(layout.hasInputCapture)
        assertEquals(GridOffset(2, 1), layout.moduleViews.single().dragPreviewOffset)
        layout.setProtectedRegions(regions + UiRect(18.0, 9.0, 36.0, 36.0))
        assertTrue(layout.hasInputCapture)
        layout.cancelInput()
        assertEquals(GridOffset(1, 1), layout.moduleViews.single().gridOffset)
        assertEquals(revision, layout.layoutRevision)
    }

    @Test
    fun `independent suggestions leave their gap usable without displacing saved windows or blocking a drag`() {
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(900, 594) }
        val display = CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(1, 1)), "default")
        val original = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerRestore(display))))
        val regions = mutableListOf(UiRect(0.0, 0.0, 450.0, 594.0), UiRect(612.0, 0.0, 288.0, 594.0))
        val revision = layout.layoutRevision
        layout.setProtectedRegions(regions)
        regions.clear()
        assertFalse(layout.moduleViews.single().isTemporarilyCollapsed)
        assertEquals(original.gridOffset, layout.moduleViews.single().gridOffset)
        assertEquals(revision, layout.layoutRevision)
        val plan = requireNotNull(layout.planCarriedContainerOpen(false))
        val carried = requireNotNull(layout.activateCarriedContainer(plan))
        assertEquals(UiRect(450.0, 297.0, 162.0, 54.0), carried.displayBounds)
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.mouseClicked(451.0, 298.0, 0))
        assertTrue(layout.mouseDragged(442.0, 298.0, 0))
        assertTrue(layout.moduleViews.last().isDragPreviewValid)
        assertTrue(layout.mouseReleased(442.0, 298.0, 0))
        val moved = requireNotNull(carried.displayBounds).translated(-9.0, 0.0)
        assertEquals(moved, layout.moduleViews.last().displayBounds)
        val committedRevision = layout.layoutRevision
        layout.setProtectedRegions(listOf(UiRect(0.0, 0.0, 900.0, 594.0)))
        assertEquals(committedRevision, layout.layoutRevision)
        layout.setProtectedRegions(emptyList())
        assertEquals(moved, layout.moduleViews.last().displayBounds)
        assertEquals(original.displayBounds, layout.moduleViews.first().displayBounds)
        for (invalid in listOf(UiRect(Double.NaN, 0.0, 1.0, 1.0), UiRect(0.0, 0.0, 0.0, 1.0),
            UiRect(0.0, 0.0, Double.POSITIVE_INFINITY, 1.0))) {
            assertThrows(IllegalArgumentException::class.java) { layout.setProtectedRegions(listOf(invalid)) }
        }
        assertEquals(moved, layout.moduleViews.last().displayBounds)
    }

    @Test
    fun `variant definitions require the native slot count and complete cells inside their footprint`() {
        fun define(grid: ModuleGridSize, offsets: List<ModuleSlotOffset>) =
            ModuleVariant("example", "example", com.nullsora.latticeui.api.FootprintSpec.Fixed(grid), 4, offsets)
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
            ModuleVariant("missing-result", "example", crafting.footprint, 5, crafting.slotOffsets.drop(1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ModuleVariant("outside-result", "example", crafting.footprint, 5,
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
                GridOffset(0, 0), anchor, ModuleType.INVENTORY_MAIN.defaultSize, variantId = "default")))
            assertEquals(UiRect(left.getValue(anchor.horizontalFactor), top.getValue(anchor.verticalFactor), 162.0, 54.0),
                layout.visibleModuleViews.single().displayBounds, "$anchor attached edge")
        }
    }

    @Test
    fun `title toggle preserves exact content bounds for all anchors on odd viewports`() {
        val type = ModuleType.INVENTORY_OFFHAND
        for (anchor in LayoutAnchor.entries) {
            val layout = LayoutSession(availableTypes = listOf(type)).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
            val offset = GridOffset(
                when (anchor.horizontalFactor) { 0.0 -> 3; 1.0 -> -3; else -> 0 },
                when (anchor.verticalFactor) { 0.0 -> 3; 1.0 -> -3; else -> 0 },
            )
            val original = SavedModule(type.stableId, "offhand", offset, anchor, type.defaultSize,
                variantId = type.defaultVariantId, titleDisplay = ModuleTitleDisplay.ON_HOVER)
            layout.loadSaved(listOf(original))
            val content = requireNotNull(layout.visibleModuleViews.single().contentBounds)
            assertEquals(ModuleTitleDisplay.entries, layout.titleDisplays("offhand"))
            assertTrue(layout.setTitleDisplay("offhand", ModuleTitleDisplay.ALWAYS), anchor.name)
            val expanded = layout.visibleModuleViews.single()
            assertEquals(content, expanded.contentBounds)
            assertEquals(content, expanded.committedContentBounds)
            assertEquals(content.copy(top = content.top - 9, height = content.height + 9), expanded.committedBounds)
            assertEquals(type.defaultSize, expanded.size)
            assertEquals(GridOffset(offset.x, offset.y - if (anchor.verticalFactor == 1.0) 0 else 1), expanded.gridOffset)
            assertTrue(layout.setTitleDisplay("offhand", ModuleTitleDisplay.ON_HOVER))
            assertEquals(content, layout.visibleModuleViews.single().displayBounds)
            assertEquals(offset, layout.visibleModuleViews.single().gridOffset)
        }
    }

    @Test
    fun `management adds and restores in use with a single rollback boundary and no spurious collapse`() {
        val type = ModuleType.INVENTORY_OFFHAND
        val layout = LayoutSession(availableTypes = listOf(type)).also { it.resize(801, 601) }
        val old = layout.visibleModuleViews.single()
        assertFalse(layout.removeModule(old.instanceId), "management does not enable unrelated property edits")
        assertTrue(layout.closeModule(old.instanceId))
        val absent = layout.layoutRevision
        assertFalse(layout.commitEdit(persist = { false }) { layout.addModule(type) != null })
        assertEquals(absent, layout.layoutRevision)
        assertTrue(layout.moduleViews.isEmpty())
        val added = requireNotNull(layout.addModule(type))
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.minimizeModule(added.instanceId))
        layout.setMode(LayoutMode.USE)
        assertTrue(layout.commitEdit(persist = { true }) { layout.restoreModule(added.instanceId) })
        layout.setProtectedBounds(added.displayBounds)
        assertFalse(layout.moduleViews.single().isTemporarilyCollapsed)
        assertFalse(layout.recoverModule(added.instanceId))
        assertEquals(added.displayBounds, layout.visibleModuleViews.single().displayBounds)
        assertEquals(LayoutMode.USE, layout.mode)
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
        assertEquals(6, layout.visibleModuleViews.size)
    }

    @Test
    fun `registered footprints use grid units and expose pixel sizes at runtime`() {
        val sizes = mapOf(
            ModuleType.INVENTORY_MAIN to ModuleGridSize(18, 6),
            ModuleType.INVENTORY_HOTBAR to ModuleGridSize(18, 2),
            ModuleType.INVENTORY_EQUIPMENT to ModuleGridSize(2, 8),
            ModuleType.INVENTORY_OFFHAND to ModuleGridSize(2, 2),
            ModuleType.PLAYER_PREVIEW to ModuleGridSize(6, 8),
            ModuleType.INVENTORY_CRAFTING to ModuleGridSize(8, 4),
        )
        sizes.forEach { (type, gridSize) ->
            assertEquals(gridSize, type.defaultGridSize)
            assertEquals(gridSize.toPixels(), type.defaultSize)
            assertEquals(ModuleGridSize(1, 1), type.stepGridSize)
        }
        assertEquals(ModuleGridSize(2, 8), ModuleType.INVENTORY_EQUIPMENT.defaultVariant.minGridSize)
        assertEquals(ModuleGridSize(2, 8), ModuleType.INVENTORY_EQUIPMENT.defaultVariant.maxGridSize)
        assertEquals(listOf(ModuleGridSize(2, 8), ModuleGridSize(8, 2), ModuleGridSize(4, 4)),
            ModuleType.INVENTORY_EQUIPMENT.variants.map { it.gridSize })
        assertEquals(ModuleSize(27, 27), ModuleGridSize(3, 3).toPixels())
    }

    @Test
    fun `even and odd occupied footprints share the center grid origin and anchor switching stays near the old bounds`() {
        val layout = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_EQUIPMENT, ModuleType.INVENTORY_MAIN))
            .also { it.resize(801, 601) }
        layout.loadSaved(listOf(
            SavedModule(ModuleType.INVENTORY_EQUIPMENT.stableId, "equipment-1", GridOffset(12, 0),
                LayoutAnchor.CENTER, ModuleSize(36, 36), variantId = "square", titleDisplay = ModuleTitleDisplay.ALWAYS),
            SavedModule(ModuleType.INVENTORY_MAIN.stableId, "main-2", GridOffset(-9, -3),
                LayoutAnchor.CENTER, ModuleType.INVENTORY_MAIN.defaultSize, variantId = "default"),
        ))
        val equipment = layout.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val main = layout.moduleViews.single { it.type == ModuleType.INVENTORY_MAIN }
        assertEquals(UiRect(508.5, 300.5, 36.0, 45.0), equipment.displayBounds)
        assertEquals(UiRect(319.5, 273.5, 162.0, 54.0), main.displayBounds)
        assertEquals(EditGridGuide(400.5, 300.5, 400.5, 300.5), layout.editGridGuide(equipment.instanceId))
        assertEquals(layout.editGridGuide(equipment.instanceId), layout.editGridGuide(main.instanceId))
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
        assertEquals(UiRect(509.5, 301.5, 36.0, 45.0),
            layout.moduleViews.single { it.instanceId == equipment.instanceId }.displayBounds)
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
        val preview = requireNotNull(layout.visibleModuleView(initial.instanceId))
        assertEquals(original, preview.committedBounds)
        assertEquals(original.translated(9.0, 0.0), preview.displayBounds)
        assertTrue(preview.isDragging)
        assertEquals(other.displayBounds, layout.visibleModuleView(other.instanceId)?.displayBounds)
        assertEquals(revision, layout.layoutRevision)
        assertTrue(layout.mouseReleased(original.left + 10, original.top + 1, 0))
        val committed = requireNotNull(layout.visibleModuleView(initial.instanceId))
        assertEquals(preview.displayBounds, committed.committedBounds)
        assertEquals(committed.committedBounds, committed.displayBounds)
        assertFalse(committed.isDragging)
        assertEquals(revision + 1, layout.layoutRevision)
    }

    @Test
    fun `invalid release leaves the committed position even after a valid preview elsewhere`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        val main = layout.moduleViews.first()
        val bounds = main.displayBounds!!
        assertTrue(layout.beginEditPreview(main.instanceId))
        assertTrue(layout.moveEditPreview(bounds.left + 9, bounds.top))
        assertTrue(layout.moduleViews.first().isDragPreviewValid)
        assertNotEquals(bounds, layout.moduleViews.first().displayBounds)
        assertTrue(layout.moveEditPreview(-18.0, bounds.top))
        assertFalse(layout.moduleViews.first().isDragPreviewValid)
        assertFalse(layout.commitEditPreview(-18.0, bounds.top))
        assertFalse(layout.hasInputCapture)
        assertEquals(main.gridOffset, layout.moduleViews.first().gridOffset)
        assertEquals(bounds, layout.moduleViews.first().displayBounds)
    }

    @Test
    fun `module preview has a single owner and close clears it`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.beginEditPreview(layout.moduleViews.first().instanceId))
        assertFalse(layout.beginEditPreview(layout.moduleViews.last().instanceId))
        assertTrue(layout.hasInputConsumption)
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
    fun `minimizing and removing a module do not duplicate the other singleton`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        val (main, hotbar) = layout.moduleViews
        assertFalse(layout.canAdd(ModuleType.INVENTORY_MAIN))
        assertTrue(layout.minimizeModule(main.instanceId))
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
    fun `overlay defaults to an empty layout without duplicated backpack modules`() {
        val overlay = LayoutSession(LayoutKind.SHARED_OVERLAY)
        overlay.resize(800, 600)
        assertTrue(overlay.moduleViews.isEmpty())
        overlay.setMode(LayoutMode.EDIT)
        assertTrue(overlay.moduleTypes.isEmpty())
        for (type in ModuleType.entries) {
            assertFalse(overlay.canAdd(type))
            assertNull(overlay.addModule(type))
        }
        overlay.resetToDefaultLayout()
        assertTrue(overlay.moduleViews.isEmpty())
    }

    @Test
    fun `overlay uses ordinary parallel carried preflights and the same grid anchor and variant editor`() {
        val overlay = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(900, 594) }
        val firstPlan = requireNotNull(overlay.planCarriedContainerOpen(true))
        assertEquals(CarriedContainerPosition(LayoutAnchor.CENTER, GridOffset(0, 0)), firstPlan.position)
        assertTrue(overlay.moduleViews.isEmpty())
        val first = requireNotNull(overlay.activateCarriedContainer(firstPlan))
        val second = requireNotNull(overlay.activateCarriedContainer(requireNotNull(overlay.planCarriedContainerOpen(true))))
        val ender = requireNotNull(overlay.activateCarriedContainer(requireNotNull(
            overlay.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER))))
        assertEquals(3, overlay.visibleModuleViews.count { it.type.isCarried })
        assertNull(overlay.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER))
        val neighbors = overlay.moduleViews.filter { it.instanceId != first.instanceId }
            .associate { it.instanceId to it.displayBounds }

        overlay.setMode(LayoutMode.EDIT)
        assertNull(overlay.planCarriedContainerOpen(true))
        assertTrue(overlay.minimizeModule(first.instanceId))
        assertTrue(overlay.restoreModule(first.instanceId))
        val bounds = first.displayBounds!!
        assertTrue(overlay.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(overlay.mouseReleased(bounds.left + 10, bounds.top + 1, 0))
        assertEquals(bounds.translated(9.0, 0.0), overlay.moduleViews.single { it.instanceId == first.instanceId }.displayBounds)
        assertTrue(overlay.setAnchor(first.instanceId, LayoutAnchor.BOTTOM_RIGHT))
        assertTrue(overlay.setTitleDisplay(first.instanceId, ModuleTitleDisplay.ON_HOVER))
        val edited = overlay.moduleViews.single { it.instanceId == first.instanceId }
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, edited.anchor)
        assertEquals(ModuleSize(162, 54), edited.size)
        assertEquals("default", edited.variantId)
        assertEquals(ModuleTitleDisplay.ON_HOVER, edited.titleDisplay)
        assertEquals(EditGridGuide(738.0, 540.0, 900.0, 594.0), overlay.editGridGuide(first.instanceId))
        assertEquals(neighbors, overlay.moduleViews.filter { it.instanceId != first.instanceId }
            .associate { it.instanceId to it.displayBounds })
        assertTrue(overlay.endCarriedContainer(second.instanceId))
        assertTrue(overlay.shulkerPositions.isNotEmpty())
        assertNull(overlay.enderPosition)
        assertTrue(overlay.endCarriedContainer(ender.instanceId))
        assertNotNull(overlay.enderPosition)
    }

    @Test
    fun `overlay native advice only guides new locations and cannot void an earlier preflight or prevent complete overlap`() {
        val overlay = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(900, 594) }
        val stalePlan = requireNotNull(overlay.planCarriedContainerOpen(true))
        val nativeBounds = UiRect(405.0, 252.0, 180.0, 180.0)
        overlay.setProtectedRegions(listOf(UiRect(0.0, 0.0, 1.0, 1.0), nativeBounds))
        val first = requireNotNull(overlay.activateCarriedContainer(stalePlan))
        assertTrue(first.displayBounds!!.intersects(nativeBounds))
        val active = requireNotNull(overlay.activateCarriedContainer(requireNotNull(overlay.planCarriedContainerOpen(true))))
        val bounds = active.displayBounds!!
        assertFalse(bounds.intersects(nativeBounds))
        overlay.setMode(LayoutMode.EDIT)
        assertTrue(overlay.mouseClicked(bounds.left + 1, bounds.top + 1, 0))
        assertTrue(overlay.mouseDragged(451.0, 298.0, 0))
        val preview = overlay.moduleViews.single { it.instanceId == active.instanceId }
        assertTrue(preview.isDragPreviewValid)
        assertEquals(bounds, preview.committedBounds)
        assertEquals(first.displayBounds, preview.displayBounds)
        assertTrue(overlay.mouseReleased(451.0, 298.0, 0))
        val restored = overlay.moduleViews.single { it.instanceId == active.instanceId }
        assertEquals(first.gridOffset, restored.gridOffset)
        assertEquals(first.displayBounds, restored.displayBounds)
        overlay.setMode(LayoutMode.USE)
        assertTrue(overlay.hasVisibleModuleAt(451.0, 298.0))
        assertTrue(overlay.minimizeModule(active.instanceId))
        assertTrue(overlay.restoreModule(active.instanceId))
        assertTrue(overlay.collapsedCarriedContainerIds.isEmpty())
        overlay.setProtectedBounds(null)
        assertEquals(listOf(first.displayBounds, first.displayBounds), overlay.visibleModuleViews.map { it.displayBounds })
    }

    @Test
    fun `overlay anchor and permanent title can cross suggested edges without losing rollback`() {
        val overlay = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(901, 595) }
        val active = requireNotNull(overlay.activateCarriedContainer(requireNotNull(overlay.planCarriedContainerOpen(false))))
        assertEquals(UiRect(450.5, 297.5, 162.0, 54.0), active.displayBounds)
        val nativeBounds = UiRect(450.0, 296.0, 180.0, 1.4)
        overlay.setProtectedRegions(listOf(UiRect(0.0, 0.0, 1.0, 1.0), nativeBounds))
        overlay.setMode(LayoutMode.EDIT)
        assertTrue(overlay.setAnchor(active.instanceId, LayoutAnchor.TOP_LEFT))
        assertTrue(overlay.visibleModuleViews.single().displayBounds!!.intersects(nativeBounds))
        assertTrue(overlay.setAnchor(active.instanceId, LayoutAnchor.CENTER))

        val growthBlocker = UiRect(450.0, 288.0, 180.0, 9.0)
        overlay.setProtectedRegions(listOf(UiRect(0.0, 0.0, 1.0, 1.0), growthBlocker))
        val before = overlay.moduleViews
        assertFalse(overlay.commitEdit(persist = { false }) {
            overlay.setTitleDisplay(active.instanceId, ModuleTitleDisplay.ALWAYS)
        })
        assertEquals(before, overlay.moduleViews, "failed title save restores both mode and grid offset")
        assertTrue(overlay.setTitleDisplay(active.instanceId, ModuleTitleDisplay.ALWAYS))
        val titled = overlay.moduleViews.single { it.instanceId == active.instanceId }
        assertEquals(GridOffset(active.gridOffset.x, active.gridOffset.y - 1), titled.gridOffset)
        assertEquals(active.anchor, titled.anchor)
        assertEquals(UiRect(450.5, 288.5, 162.0, 63.0), titled.displayBounds)
        assertEquals(active.contentBounds, titled.contentBounds)
        assertEquals(before.filter { it.instanceId != active.instanceId },
            overlay.moduleViews.filter { it.instanceId != active.instanceId })
        assertEquals(ModuleSize(162, 54), titled.size)

        overlay.setProtectedBounds(UiRect(0.0, 0.0, 901.0, 595.0))
        assertTrue(overlay.setAnchor(active.instanceId, LayoutAnchor.BOTTOM_RIGHT))
        assertFalse(overlay.recoverModule(active.instanceId))
        assertEquals(ModuleTitleDisplay.ALWAYS, overlay.visibleModuleViews.single().titleDisplay)
    }

    @Test
    fun `a full overlay cascades by one slot before occupying native UI and never evicts a peer`() {
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(252, 90) }
        val display = CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
            CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(0, 0)), "default",
            titleDisplay = ModuleTitleDisplay.ON_HOVER)
        val first = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerRestore(display))))
        val native = UiRect(198.0, 0.0, 54.0, 90.0)
        layout.setProtectedRegions(listOf(native))
        fun open() = requireNotNull(layout.activateCarriedContainer(requireNotNull(layout.planCarriedContainerOpen(false))))
        val origin = requireNotNull(first.displayBounds)
        assertEquals(origin.translated(18.0, 18.0), open().displayBounds)
        assertEquals(origin.translated(36.0, 36.0), open().displayBounds)
        assertFalse(requireNotNull(open().displayBounds).intersects(native))
        layout.setProtectedBounds(UiRect(0.0, 0.0, 252.0, 90.0))
        assertTrue(LayoutGeometry.isFullyInViewport(requireNotNull(open().displayBounds), 252, 90))
        assertEquals(5, layout.visibleModuleViews.size)
        assertEquals(origin, layout.visibleModuleView(first.instanceId)?.displayBounds)
        assertTrue(layout.collapsedCarriedContainerIds.isEmpty())
    }

    @Test
    fun `a tight odd grid span fits down to the title pixel and every anchor round trips the displayed offset`() {
        for (anchor in LayoutAnchor.entries) for (height in 62..73) {
            val target = LayoutParticipant("odd", GridOffset(Int.MIN_VALUE, Int.MAX_VALUE), ModuleSize(153, 54),
                anchor, false, ModuleTitleDisplay.ALWAYS)
            val resolution = LayoutGeometry.resolve(154, height, listOf(target))
            if (height < 63) {
                assertEquals(setOf("odd"), resolution.collapsedInstanceIds)
                continue
            }
            val rect = resolution.accepted.single().bounds
            assertTrue(LayoutGeometry.isFullyInViewport(rect, 154, height), "$anchor at $height")
            val offset = LayoutGeometry.gridOffsetForTopLeft(154, height, rect.left, rect.top, target.occupiedSize, anchor)
            assertEquals(rect, LayoutGeometry.bounds(154, height, target.copy(gridOffset = offset)))
            assertTrue(LayoutGeometry.isPlacementValid(154, height, target.copy(gridOffset = offset)))
            assertFalse(LayoutGeometry.isPlacementValid(154, height, target))
        }
    }

    @Test
    fun `overlay ordinary placement covers thirty six direct sources without a single box limit`() {
        val overlay = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(3600, 2400) }
        val boxes = (0 until 35).map {
            requireNotNull(overlay.activateCarriedContainer(requireNotNull(overlay.planCarriedContainerOpen(true))))
        }
        val ender = requireNotNull(overlay.activateCarriedContainer(requireNotNull(
            overlay.planCarriedContainerOpen(false, ModuleType.CARRIED_ENDER))))
        assertEquals(36, overlay.visibleModuleViews.count { it.type.isCarried })
        assertEquals(36, (boxes + ender).map { it.instanceId }.distinct().size)
        assertNull(overlay.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER))
        val expanded = overlay.visibleModuleViews
        expanded.forEachIndexed { index, view ->
            assertTrue(expanded.drop(index + 1).none { it.displayBounds!!.intersects(view.displayBounds!!) })
        }
        overlay.close()
        assertTrue(overlay.moduleViews.isEmpty())
        assertEquals(16, overlay.shulkerPositions.size)
        assertEquals(CarriedContainerPosition(ender.anchor, ender.gridOffset), overlay.enderPosition)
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
    fun `anchor updates snap near the old location and minimized modules can be restored`() {
        val layout = session()
        layout.setMode(LayoutMode.EDIT)
        val main = layout.moduleViews.first()
        val bounds = main.displayBounds
        assertTrue(layout.setAnchor(main.instanceId, LayoutAnchor.TOP_LEFT))
        val snapped = layout.moduleViews.first().displayBounds!!
        assertTrue(kotlin.math.abs(snapped.left - bounds!!.left) <= GRID_SIZE / 2)
        assertTrue(kotlin.math.abs(snapped.top - bounds.top) <= GRID_SIZE / 2)
        assertEquals(LayoutAnchor.TOP_LEFT, layout.moduleViews.first().anchor)
        assertTrue(layout.minimizeModule(main.instanceId))
        assertNull(layout.moduleViews.first().displayBounds)
        assertFalse(layout.recoverModule(main.instanceId))
        assertTrue(layout.restoreModule(main.instanceId))
        assertEquals(snapped, layout.moduleViews.first().displayBounds)
    }

    @Test
    fun `resize moves windows back on the grid without changing the saved layout and collapses only oversize windows`() {
        val layout = session()
        val original = layout.savedModules()
        val bounds = layout.moduleViews.map { it.displayBounds }
        val revision = layout.layoutRevision
        layout.resize(163, 55)
        val (main, hotbar) = layout.moduleViews
        assertEquals(UiRect(0.5, 0.5, 162.0, 54.0), main.displayBounds)
        assertEquals(UiRect(0.5, 36.5, 162.0, 18.0), hotbar.displayBounds)
        assertEquals(hotbar.displayBounds, hotbar.committedBounds)
        assertFalse(hotbar.isOffscreen)
        assertTrue(layout.visibleModuleViews.none { it.isTemporarilyCollapsed })
        assertEquals(original, layout.savedModules())
        layout.resize(163, 53)
        assertTrue(layout.moduleViews.first().isTemporarilyCollapsed)
        assertEquals(hotbar.instanceId, layout.visibleModuleViews.single().instanceId)
        assertEquals(original, layout.savedModules())
        layout.resize(800, 600)
        assertEquals(bounds, layout.moduleViews.map { it.displayBounds })
        assertEquals(original, layout.savedModules())
        assertEquals(revision, layout.layoutRevision)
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

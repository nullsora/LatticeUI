package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.UiRect
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CarriedGridTest {
    @Test fun `all widths expose the same real indices without clipping controls or creating tail slots`() {
        for (height in 54..180 step 18) {
            var previous = 0
            for (width in 117..297 step 18) {
                val grid = CarriedGrid(ModuleSize(width, height))
                val area = UiRect(1.5, 2.5, width.toDouble(), height.toDouble())
                val storage = grid.storage(area)
                assertTrue(grid.fits)
                if (previous > 0) assertEquals(previous + 1, grid.columns)
                previous = grid.columns
                assertEquals(area.copy(width = area.width - CarriedGrid.TRACK), storage)
                val track = grid.track(area, 2)
                assertEquals(storage.right, track.left)
                assertEquals(area.bottom, track.bottom)
                assertEquals(track.top, grid.button(area, 1).bottom)
                assertEquals(grid.button(area, 1).top, grid.button(area, 0).bottom)
                assertEquals(area.top, grid.button(area, 0).top)
                assertFalse((0..1).any { grid.button(area, it).intersects(storage) })
                for (count in listOf(0, 1, 27, 81, 108, 227)) {
                    val indices = (0..grid.maxRow(count)).flatMap { grid.visible(count, it) }
                    assertEquals((0 until count).toList(), indices.distinct())
                    val last = grid.visible(count, Int.MAX_VALUE)
                    assertEquals(grid.visible(count, grid.maxRow(count)), last)
                    assertTrue(last.count() <= grid.rows * grid.columns)
                }
            }
        }
    }

    @Test fun `rail prefers left then right and only offers complete cells outside protected stock`() {
        val area = UiRect(61.5, 20.5, 207.0, 54.0)
        val viewport = UiRect(0.0, 0.0, 360.0, 120.0)
        val left = CarriedUpgradeRail.fit(area, 5, viewport, emptyList())!!
        assertEquals(area.left, left.bounds.right)
        assertEquals(2, left.columns)
        val right = CarriedUpgradeRail.fit(area, 5, viewport, listOf(left.bounds))!!
        assertEquals(area.right, right.bounds.left)
        for (rail in listOf(left, right)) for (i in 0..4) {
            val cell = rail.cell(i)
            assertTrue(cell.left - 6 >= rail.bounds.left && cell.right <= rail.bounds.right && cell.bottom <= area.bottom)
            assertFalse(cell.intersects(area))
        }
        val below = CarriedUpgradeRail.fit(area, 5, viewport, listOf(left.bounds, right.bounds))!!
        assertEquals(area.bottom, below.bounds.top)
        assertEquals(5, below.capacity)
        assertFalse(below.bounds.intersects(area))
        val blocked = listOf(left.bounds, right.bounds, below.bounds)
        val above = CarriedUpgradeRail.fit(area, 5, viewport, blocked)!!
        assertEquals(area.top, above.bounds.bottom)
        assertNull(CarriedUpgradeRail.fit(area, 5, viewport, blocked + above.bounds))
        val bottom = UiRect(11.5, 90.0, 297.0, 90.0)
        val narrow = UiRect(0.0, 0.0, 320.0, 180.0)
        val permanentTitleTop = bottom.top - 9
        assertEquals(permanentTitleTop,
            CarriedUpgradeRail.fit(bottom, 5, narrow, emptyList(), permanentTitleTop)!!.bounds.bottom)
        assertNull(CarriedUpgradeRail.fit(area, 0, viewport, emptyList()))
    }
}

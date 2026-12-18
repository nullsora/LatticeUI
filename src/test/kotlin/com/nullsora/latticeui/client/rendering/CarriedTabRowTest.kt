package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CarriedTabRowTest {
    private val bounds = UiRect(9.5, 4.5, 162.0, 9.0)
    private val title = ModuleTitle("box", bounds, UiSurface.MODULE_TITLE, bounds.copy(width = 8.0),
        bounds.copy(left = bounds.right - 8.0, width = 8.0), bounds.copy(top = bounds.bottom, height = 54.0),
        bounds, listOf(bounds), "")

    private fun row(count: Int, title: ModuleTitle = this.title) = requireNotNull(CarriedTabRow.at(title, count))

    @Test
    fun `four page cells share half open fractional edges and stop at the content row`() {
        val row = row(4)

        assertEquals(listOf(17.5, 52.0, 86.5, 121.0), row.cells.map { it.bounds.left })
        assertEquals(listOf(52.0, 86.5, 121.0, 155.5), row.cells.map { it.bounds.right })
        assertNull(row.hit(17.499, 4.5))
        assertEquals(0, row.hit(51.999, 4.5)?.index)
        assertEquals(1, row.hit(52.0, 4.5)?.index)
        assertEquals(3, row.hit(155.499, 13.499)?.index)
        assertNull(row.hit(155.5, 4.5))
        assertNull(row.hit(17.5, 13.5))
        assertEquals(1, row.insertionAt(52.0, 4.5))
        assertEquals(UiRect(51.5, 4.5, 1.0, 9.0), row.insertionMarker(1))
        assertEquals(row.cells, CarriedTabRow.projected(bounds, 4).cells)
    }

    @Test
    fun `two pages do not claim the title gap and close only takes text width when shown`() {
        val row = row(2)
        assertEquals(listOf(63.5, 109.5), row.cells.map { it.bounds.right })
        assertNull(row.hit(115.0, 5.0))
        assertEquals(2, row.insertionAt(150.0, 5.0))
        assertNull(row.insertionAt(155.5, 5.0))
        val last = row(5).cells.last()
        assertEquals(155.5, last.bounds.right)
        assertTrue(last.label(showClose = false).text.intersects(last.close))
        assertFalse(last.label(showClose = true).text.intersects(last.close))
        assertTrue(last.close.contains(155.499, 5.0))
        assertFalse(last.close.contains(155.5, 5.0))
        assertTrue((1..5).all { row(it).cells.all { cell -> cell.label(showClose = false).text.height == 8.0 } })
    }

    @Test
    fun `one two and three pages share the same first cell and the tail supports both group drag and insertion`() {
        val single = row(1)
        assertEquals(row(2).cells.first(), single.cells.single())
        assertEquals(row(3).cells.first(), single.cells.single())
        val page = single.cells.single().bounds
        assertNull(single.hit(page.right, 5.0))
        assertNull(single.hit(150.0, 5.0))
        assertEquals(1, single.insertionAt(150.0, 5.0))
        for (count in 1..5) {
            val row = row(count)
            val end = row.cells.last().bounds.right
            assertFalse(row.inEmptyTail(end - 0.01, 5.0))
            assertEquals(count < 3, row.inEmptyTail(end, 5.0))
            assertFalse(row.inEmptyTail(row.bounds.right, 5.0))
            assertFalse(row.inEmptyTail(end, row.bounds.bottom))
        }
        assertEquals(17.5 + 154.0 / 3.0, row(1, title.copy(close = null)).cells.single().bounds.right)
    }
}

package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.layout.UiRect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CarriedTabRowTest {
    @Test
    fun `four page cells share half open fractional edges and stop at the content row`() {
        val row = CarriedTabRow(UiRect(9.5, 4.5, 162.0, 63.0), 4)

        assertEquals(listOf(9.5, 50.0, 90.5, 131.0), row.cells.map { it.bounds.left })
        assertEquals(listOf(50.0, 90.5, 131.0, 171.5), row.cells.map { it.bounds.right })
        assertEquals(0, row.hit(49.999, 4.5)?.index)
        assertEquals(1, row.hit(50.0, 4.5)?.index)
        assertEquals(3, row.hit(171.499, 13.499)?.index)
        assertNull(row.hit(171.5, 4.5))
        assertNull(row.hit(9.5, 13.5))
        assertEquals(1, row.insertionAt(50.0, 4.5))
        assertEquals(UiRect(49.5, 4.5, 1.0, 9.0), row.insertionMarker(1))
    }

    @Test
    fun `two pages do not claim the title gap and close only takes text width when shown`() {
        val module = UiRect(9.5, 4.5, 162.0, 63.0)
        val row = CarriedTabRow(module, 2)
        assertEquals(listOf(63.5, 117.5), row.cells.map { it.bounds.right })
        assertNull(row.hit(117.5, 5.0))
        assertEquals(2, row.insertionAt(150.0, 5.0))
        assertEquals(171.5, CarriedTabRow(module, 1).cells.single().bounds.right)
        val last = CarriedTabRow(module, 5).cells.last()
        assertEquals(171.5, last.bounds.right)
        assertTrue(last.label(showClose = false).text.intersects(last.close))
        assertFalse(last.label(showClose = true).text.intersects(last.close))
        assertTrue(last.close.contains(171.499, 5.0))
        assertFalse(last.close.contains(171.5, 5.0))
    }
}

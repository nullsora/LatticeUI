package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.layout.UiRect
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TaskbarStripTest {
    @Test fun `only an idle continuous stay in the last GUI pixel reveals the bar and pinning restarts leave delay`() {
        val strip = TaskbarStrip()
        strip.resize(321, 241, false, true)
        fun frame(time: Long, y: Double, idle: Boolean = true, pinned: Boolean = false) =
            strip.update(time, 12.0, y, false, idle, pinned)
        frame(0, 240.5)
        frame(110, 239.9)
        frame(200, 240.0)
        frame(330, 240.0, idle = false)
        frame(400, 240.0)
        frame(519, 240.0)
        assertFalse(strip.visible)
        frame(520, 240.0)
        assertTrue(strip.visible)
        frame(600, 222.9)
        frame(880, 100.0, pinned = true)
        frame(900, 100.0)
        frame(1149, 100.0)
        assertTrue(strip.visible)
        frame(1150, 100.0)
        assertFalse(strip.visible)
        strip.resize(321, 241, true, true)
        assertTrue(strip.visible)
        assertEquals(UiRect(0.0, 223.0, 321.0, 18.0), strip.bar)
        strip.resize(321, 241, false, false)
        assertEquals(strip.gear, strip.bar)
        assertEquals(0.0, strip.edge.width)
        assertFalse(strip.bar.contains(300.0, 240.0))
    }

    @Test fun `icons stay centered on the screen until the right controls constrain them`() {
        val strip = TaskbarStrip()
        strip.resize(321, 241, true, true)
        strip.entries(3, 3)
        assertEquals(UiRect(133.0, 223.0, 18.0, 18.0), strip.entry(0))
        assertEquals(1, strip.indexAt(160.5, 240.0))
        assertNull(strip.indexAt(132.9, 240.0))
        assertNull(strip.indexAt(187.0, 240.0))
        assertEquals(UiRect(297.0, 223.0, 18.0, 18.0), strip.gear)
        assertEquals(UiRect(315.0, 223.0, 6.0, 18.0), strip.edge)
        strip.entries(16, 16)
        assertFalse(strip.overflow)
        assertEquals(strip.gear.left, strip.entry(15).right)
        assertNull(strip.indexAt(strip.gear.left, 240.0))
        assertNull(strip.indexAt(strip.edge.left, 240.0))
        strip.entries(0, 0)
        assertTrue(strip.indices().isEmpty())
        assertTrue(strip.visible)
    }

    @Test fun `overflow follows new arrivals without stealing scroll on stable frames or occluding the gear`() {
        val strip = TaskbarStrip()
        strip.resize(114, 240, true, true)
        strip.entries(5, 5)
        assertFalse(strip.overflow)
        strip.entries(6, 6)
        assertEquals(3..5, strip.indices())
        assertEquals(-1, strip.arrow(9.0, 230.0))
        assertEquals(1, strip.arrow(81.0, 230.0))
        assertEquals(0, strip.arrow(90.0, 230.0))
        assertNull(strip.indexAt(81.0, 230.0))
        assertEquals(3, strip.indexAt(27.0, 230.0))
        strip.scroll(-1)
        strip.entries(6, 6)
        assertEquals(2..4, strip.indices())
        strip.entries(7, 7)
        assertEquals(4..6, strip.indices())
        assertTrue(strip.indices().none { strip.entry(it).intersects(strip.gear) })
        strip.entries(3, 4)
        assertEquals(0..2, strip.indices())
    }

    @Test fun `only the active icon has the longer line and minimization always removes it`() {
        val active = TaskbarState.of(minimized = false, active = true)
        val background = TaskbarState.of(minimized = false, active = false)
        assertEquals(TaskbarState.ACTIVE, active)
        assertTrue(active.lineWidth > background.lineWidth && background.lineWidth > 0)
        assertEquals(0, TaskbarState.of(minimized = true, active = false).lineWidth)
        assertEquals(0, TaskbarState.of(minimized = true, active = true).lineWidth)
    }
}

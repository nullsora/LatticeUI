package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.layout.UiRect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class InventoryEditWarningTest {
    @Test
    fun `edit warning avoids controls at top or bottom of narrow viewport`() {
        val topControls = UiRect(9.0, 9.0, 36.0, 63.0)
        val defaultWarning = inventoryEditWarningBounds(320, 240, 0, topControls)
        assertEquals(202.0, defaultWarning.top)
        assertFalse(defaultWarning.intersects(topControls))

        val bottomControls = UiRect(9.0, 168.0, 36.0, 63.0)
        val raisedWarning = inventoryEditWarningBounds(320, 240, 0, bottomControls)
        assertEquals(2.0, raisedWarning.top)
        assertFalse(raisedWarning.intersects(bottomControls))
        assertFalse(inventoryEditWarningBounds(320, 240, 19, bottomControls).intersects(bottomControls))
    }
}

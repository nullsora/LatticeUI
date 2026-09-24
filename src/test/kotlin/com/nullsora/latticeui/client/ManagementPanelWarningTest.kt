package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.ModuleType
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManagementPanelWarningTest {
    @Test
    fun `warning strip stays outside even a scrolled open panel without moving its toolbar edge`() {
        val session = LayoutSession()
        session.resize(800, 600)
        session.setMode(LayoutMode.EDIT)
        repeat(2) { requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD)) }
        val panel = ManagementPanel(session, {}, {})
        panel.toggleOpen()
        panel.rebuild(400, 300, warningInset = 19) { it }

        assertTrue(panel.blocksPointer(380.0, 40.0))
        assertTrue(panel.blocksPointer(380.0, 270.0))
        assertFalse(panel.blocksPointer(380.0, 277.0)) // panel ends at 273, banner starts at 281
        assertFalse(panel.blocksPointer(380.0, 285.0))
        panel.mouseScrolled(380.0, 200.0, -10.0)
        assertFalse(panel.blocksPointer(380.0, 285.0))

        panel.rebuild(400, 180, warningInset = 19) { it }
        assertTrue(panel.blocksPointer(380.0, 40.0))
        assertTrue(panel.blocksPointer(380.0, 145.0))
        assertFalse(panel.blocksPointer(380.0, 165.0))
        panel.mouseScrolled(380.0, 100.0, -10.0)
        assertFalse(panel.blocksPointer(380.0, 165.0))

        panel.rebuild(400, 300) { it }
        assertTrue(panel.blocksPointer(380.0, 285.0)) // no warning: previous height retained
    }
}

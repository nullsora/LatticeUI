package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManagementPanelWarningTest {
    private fun click(panel: ManagementPanel, button: Button) {
        assertTrue(button.visible && button.active)
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(button.x + 1.0, button.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(button.x + 1.0, button.y + 1.0, 0))
    }
    @Test
    fun `warning strip stays outside even a scrolled open panel without moving its toolbar edge`() {
        val session = LayoutSession()
        session.resize(800, 600)
        session.setMode(LayoutMode.EDIT)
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

    @Test
    fun `panel opens beside its moved controls with reset and close in its footer`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val buttons = mutableListOf<Button>()
        val panel = ManagementPanel(session, {}, {})
        panel.toggleOpen()
        val controls = UiRect(385.0, 90.0, 36.0, 63.0)
        panel.rebuild(800, 600, controls = controls) { it.also(buttons::add) }
        assertTrue(panel.blocksPointer(370.0, 120.0))
        assertFalse(panel.blocksPointer(395.0, 120.0))
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.reset") && it.active })
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.manage.close") })
        buttons.clear()
        session.setMode(LayoutMode.EDIT)
        panel.rebuild(800, 600, controls = UiRect(8.0, 8.0, 36.0, 63.0)) { it.also(buttons::add) }
        assertFalse(panel.blocksPointer(16.0, 20.0))
        assertTrue(panel.blocksPointer(60.0, 20.0))
        assertEquals(1, buttons.count { it.message == Component.translatable("screen.latticeui.reset") && it.active })
    }

    @Test
    fun `reset works in use mode only after a second press within the confirmation window`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(session.moduleViews.first { it.type == ModuleType.INVENTORY_MAIN }.instanceId))
        session.setMode(LayoutMode.USE)
        var time = 1000L
        val buttons = mutableListOf<Button>()
        val panel = ManagementPanel(session, {}, {}, nowMillis = { time })
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        fun reset(key: String) = buttons.single { it.message == Component.translatable(key) }
        rebuild()
        click(panel, reset("screen.latticeui.reset"))
        assertEquals(6, session.visibleModuleViews.size)
        rebuild()
        assertTrue(reset("screen.latticeui.reset.confirm").active)
        time += 5001
        panel.updateConfirmation() // Idle screen visually disarms without another click or rebuild.
        assertTrue(reset("screen.latticeui.reset").active)
        click(panel, reset("screen.latticeui.reset")) // Expired: this is a new first press.
        assertEquals(6, session.visibleModuleViews.size)
        rebuild()
        click(panel, reset("screen.latticeui.reset.confirm"))
        assertEquals(7, session.visibleModuleViews.size)
        assertEquals(LayoutMode.USE, session.mode)
        rebuild()
        assertTrue(reset("screen.latticeui.reset").active)
    }
}

package com.nullsora.latticeui.client.support

import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.client.rendering.ModuleTitleBars
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import org.junit.jupiter.api.Assertions.assertTrue

/** Reveal the real title by hovering over module content in the fixture's current viewport. */
internal fun projectModuleTitle(views: List<ModuleView>, instanceId: String, width: Int, height: Int): ModuleTitle {
    val content = requireNotNull(views.single { it.instanceId == instanceId }.contentBounds)
    return ModuleTitleBars.project(
        views, UiRect(0.0, 0.0, width.toDouble(), height.toDouble()), emptyList(),
        content.left + content.width / 2, content.top + content.height / 2, true,
    ).titles.single { it.instanceId == instanceId && it.visibleBounds.isNotEmpty() }
}

internal fun ManagementPanel.openModuleProperties(title: ModuleTitle) {
    val label = (title.grab ?: title.tabBounds).let { lane ->
        val visible = title.visibleBounds.first { it.intersects(lane) }
        val x = (maxOf(visible.left, lane.left) + minOf(visible.right, lane.right)) / 2
        val y = (maxOf(visible.top, lane.top) + minOf(visible.bottom, lane.bottom)) / 2
        x to y
    }
    val (x, y) = label
    assertTrue(pressTitle(title, x, y, 1))
    assertTrue(mouseReleased(x, y, 1, title))
    assertTrue(modulePanelOpen)
}

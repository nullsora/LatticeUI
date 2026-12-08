package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.client.rendering.ModuleTitleBars
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import org.junit.jupiter.api.Assertions.assertTrue

internal class TitleInput(val title: ModuleTitle, button: Int) {
    private val target = (if (button == 0) title.grab ?: title.tabBounds else title.bounds)
    val x = target.left + target.width / 2
    val y = target.top + target.height / 2
}

internal fun LayoutSession.titleInput(id: String, width: Int, height: Int, button: Int): TitleInput {
    val views = visibleModuleViews
    val content = requireNotNull(views.single { it.instanceId == id }.contentBounds)
    val viewport = UiRect(0.0, 0.0, width.toDouble(), height.toDouble())
    val titles = ModuleTitleBars.project(views, viewport, emptyList(), content.left + content.width / 2,
        content.top + content.height / 2, canHover = true)
    return TitleInput(titles.titles.single { it.instanceId == id }, button).also {
        assertTrue(it.title.contains(it.x, it.y), "fixture must press a painted part of the title")
    }
}

internal fun ManagementPanel.openTitleProperties(layout: LayoutSession, id: String, width: Int, height: Int) {
    syncGeometry(width, height)
    val hit = layout.titleInput(id, width, height, 1)
    assertTrue(pressTitle(hit.title, hit.x, hit.y, 1))
    assertTrue(mouseReleased(hit.x, hit.y, 1, hit.title))
    rebuild(width, height) { it }
}

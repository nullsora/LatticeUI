package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.extensions.encloses
import com.nullsora.latticeui.layout.GridOffset
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.geometry.UiSurface
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModuleTitleBarsTest {
    private val viewport = UiRect(0.0, 0.0, 201.0, 137.0)

    @Test
    fun `constant title rows are half open with separate group grab page minimize and close regions`() {
        val narrow = view("narrow", UiRect(10.5, 20.5, 18.0, 36.0), always = true)
        val carried = view("carried", UiRect(35.5, 20.5, 162.0, 54.0), ModuleType.CARRIED_SHULKER, always = true)
        val minimized = narrow.copy(instanceId = "minimized", isVisible = false, minimizedOrder = 1)
        val collapsed = carried.copy(instanceId = "collapsed", isTemporarilyCollapsed = true)
        val result = ModuleTitleBars.project(listOf(narrow, carried, minimized, collapsed), viewport, emptyList(), 50.5, 12.0,
            canHover = false)
        val (ordinary, tabs) = result.titles

        assertEquals(UiRect(10.5, 11.5, 18.0, 9.0), ordinary.bounds)
        assertEquals(UiSurface.MODULE_TITLE, ordinary.surface)
        assertNull(ordinary.minimize)
        assertNull(ordinary.grab)
        assertEquals(10.0, ordinary.tabBounds.width)
        assertEquals(UiRect(35.5, 11.5, 162.0, 9.0), tabs.bounds)
        assertEquals(UiRect(35.5, 11.5, 8.0, 9.0), tabs.grab)
        assertEquals(UiRect(43.5, 11.5, 138.0, 9.0), tabs.tabBounds)
        assertEquals(UiRect(181.5, 11.5, 8.0, 9.0), tabs.minimize)
        assertEquals(UiRect(189.5, 11.5, 8.0, 9.0), tabs.close)
        assertEquals(carried.contentBounds, tabs.content)
        assertEquals(tabs, result.titleAt(197.499, 20.499))
        assertNull(result.titleAt(197.5, 20.499))
        assertNull(result.titleAt(35.5, 20.5))
        assertNull(result.hover)
    }

    @Test
    fun `content reveals without extension and blocked outer rows fall back below then inside`() {
        val content = UiRect(15.5, 20.5, 18.0, 18.0)
        val module = view("narrow", content)
        val above = UiRect(15.5, 11.5, 18.0, 9.0)
        val below = above.copy(top = content.bottom)
        fun project(blockers: List<UiRect> = emptyList(), x: Double = 16.0, y: Double = 30.0) =
            ModuleTitleBars.project(listOf(module), viewport, blockers, x, y, canHover = true)

        assertEquals(above, project().hover?.bounds)
        assertEquals(below, project(listOf(above)).hover?.bounds)
        assertEquals(content.copy(height = 9.0), project(listOf(above, below)).hover?.bounds)
        // If both the external rows and the strip top are blocked, a lower visible slot
        // must not cause a clipped or overlapping replacement title.
        assertNull(project(listOf(above, below, content.copy(height = 9.0))).hover)
        assertNull(project(x = 15.49).hover)
        assertNull(project(y = 15.0).hover)
        assertEquals(below, project(y = 24.0, blockers = listOf(above)).hover?.bounds)
        assertNull(project(y = 24.0, blockers = listOf(content.copy(height = 8.0))).hover)
    }

    @Test
    fun `extension prefers the screen interior stays on its actual surface and falls back if blocked`() {
        val narrow = view("narrow", UiRect(171.5, 20.5, 18.0, 18.0))
        val neighbour = view("neighbour", UiRect(153.5, 20.5, 18.0, 18.0), always = true)
        fun project(x: Double, y: Double, previous: ModuleTitle? = null, occlusion: List<UiRect> = emptyList(),
            canHover: Boolean = true) = ModuleTitleBars.project(listOf(narrow, neighbour), viewport, occlusion, x, y,
                canHover, previous = previous)

        val base = checkNotNull(project(172.0, 21.0).hover)
        val inward = checkNotNull(project(172.0, 12.0, base).hover)
        assertEquals(UiRect(162.5, 11.5, 27.0, 9.0), inward.bounds)
        assertEquals(UiRect(173.5, 11.5, 8.0, 9.0), inward.minimize)
        assertEquals(11.0, inward.tabBounds.width)
        assertEquals(UiSurface.HOVER_TITLE, inward.surface)
        assertEquals(inward, project(163.0, 12.0, inward).titleAt(163.0, 12.0))
        assertEquals("neighbour", project(163.0, 12.0, inward, canHover = false).titleAt(163.0, 12.0)?.instanceId)

        val blockedLeft = UiRect(162.5, 11.5, 9.0, 9.0)
        val blockedRight = UiRect(189.5, 11.5, 9.0, 9.0)
        assertEquals(UiRect(171.5, 11.5, 27.0, 9.0), project(172.0, 12.0, inward, listOf(blockedLeft)).hover?.bounds)
        assertEquals(base, project(172.0, 12.0, inward, listOf(blockedLeft, blockedRight)).hover)
        assertEquals(base, project(172.0, 21.0, inward).hover)
        assertNull(project(190.0, 20.5, inward).hover)
    }

    @Test
    fun `upright constant title keeps a drag interval when neither extension side fits`() {
        val module = view("narrow", UiRect(12.5, 20.5, 9.0, 18.0), always = true)
        val blockers = listOf(UiRect(21.5, 11.5, 1.0, 9.0)) // The left extension crosses the viewport.
        val compact = ModuleTitleBars.project(listOf(module), viewport, blockers, 14.0, 13.0, canHover = true)
        val title = compact.titleAt(14.0, 13.0)
        assertEquals(UiRect(12.5, 11.5, 9.0, 9.0), title?.bounds)
        assertEquals(title?.bounds, title?.tabBounds)
        assertNull(title?.close)
        assertNull(title?.minimize)
        assertNull(compact.hover)

        val extended = ModuleTitleBars.project(listOf(module), viewport, emptyList(), 14.0, 13.0, canHover = true)
        assertEquals(extended.hover, extended.titles.single())
        assertEquals(UiRect(31.5, 11.5, 8.0, 9.0), extended.hover?.close)
        assertEquals(UiRect(23.5, 11.5, 8.0, 9.0), extended.hover?.minimize)
    }

    @Test
    fun `raised inventory uses its whole body for outer placement and excludes competing transient titles`() {
        val strip = view("strip", UiRect(72.5, 40.5, 18.0, 54.0))
        val covered = view("covered", UiRect(18.5, 55.5, 54.0, 18.0), always = true)
        val outside = view("outside", UiRect(144.5, 55.5, 18.0, 18.0))
        val body = UiRect(18.5, 40.5, 72.0, 54.0)
        fun project(x: Double, y: Double, previous: ModuleTitle? = null, canHover: Boolean = true,
            occlusion: List<UiRect> = emptyList()) =
            ModuleTitleBars.project(listOf(covered, strip, outside), viewport, occlusion, x, y, canHover,
                raisedOwner = "strip", raisedBody = body, previous = previous)

        val raised = project(30.0, 60.0)
        assertEquals("strip", raised.hover?.instanceId)
        assertEquals(UiRect(18.5, 31.5, 72.0, 9.0), raised.hover?.bounds)
        assertEquals(raised.hover, project(30.0, 32.0, raised.hover).titleAt(30.0, 32.0))
        assertEquals(raised.hover, project(80.0, 45.0, raised.hover).hover)
        assertNull(project(150.0, 60.0, raised.hover).hover)
        val busy = project(30.0, 50.0, raised.hover, canHover = false)
        assertNull(busy.hover)
        assertEquals("covered", busy.titles.single().instanceId)
        assertNull(busy.titleAt(30.0, 50.0))
        val outsideRows = listOf(UiRect(18.5, 31.5, 72.0, 9.0), UiRect(18.5, 94.5, 72.0, 9.0))
        assertEquals(UiRect(72.5, 40.5, 18.0, 9.0), project(30.0, 60.0, occlusion = outsideRows).hover?.bounds)
    }

    @Test
    fun `captured title keeps its side and click geometry while translating with a clipped preview`() {
        val content = UiRect(20.5, 24.5, 18.0, 18.0)
        val original = view("moving", content)
        val topBlocker = UiRect(content.left, 15.5, content.width, 9.0)
        val pinned = checkNotNull(ModuleTitleBars.project(listOf(original), viewport, listOf(topBlocker),
            21.0, 30.0, canHover = true).hover)
        assertEquals(content.bottom, pinned.bounds.top)

        val moved = content.translated(10.0, 18.0)
        val dragging = original.copy(displayBounds = moved, isDragging = true, isDragPreviewValid = false)
        val cut = UiRect(39.5, 60.5, 2.0, 9.0)
        val result = ModuleTitleBars.project(listOf(dragging), UiRect(35.5, 0.0, 100.0, 137.0), listOf(cut),
            42.0, 62.0, canHover = false, pinned = pinned)
        val preview = result.titles.single()

        assertNull(result.hover)
        assertEquals(UiSurface.MODULE_PREVIEW, preview.surface)
        assertEquals(moved, preview.content)
        assertEquals(pinned.bounds.translated(10.0, 18.0), preview.bounds)
        assertEquals(pinned.close?.translated(10.0, 18.0), preview.close)
        assertEquals(listOf(UiRect(35.5, 60.5, 4.0, 9.0), UiRect(41.5, 60.5, 7.0, 9.0)), preview.hits().map { it.bounds })
        assertFalse(preview.contains(39.5, 61.5))
        assertTrue(preview.contains(41.5, 61.5))
        assertNull(result.titleAt(41.5, 61.5))
    }

    @Test
    fun `ordinary floating title raises the rim over adjacent stock without replacing slots or taking their hits`() {
        val content = UiRect(40.5, 40.5, 18.0, 18.0)
        val owner = view("offhand", content)
        val projection = ModuleTitlePresentation()
        val blocker = UiRect(42.5, 26.5, 2.0, 4.0)
        val adjacent = view("adjacent", content.translated(18.0, 0.0))
        val modules = listOf(owner, adjacent)
        projection.update(modules, viewport, listOf(blocker), 41.0, 45.0, true, null, null, null)
        val title = requireNotNull(projection.title(owner.instanceId))
        val trim = projection.replacementTrim(null)
        val rimX = 45.0
        val rimY = title.bounds.top - 3

        assertEquals(owner.instanceId, projection.redrawnTitleOwner)
        assertTrue(trim.any { it.rect.contains(rimX, rimY) })
        assertTrue(trim.none { it.rect.intersects(title.bounds) || it.rect.intersects(content) || it.rect.intersects(blocker) })
        val neighbourX = content.right + 1
        val neighbourY = content.top + 4
        assertTrue(trim.any { it.rect.contains(neighbourX, neighbourY) }, "a neighbouring module must not cut away the raised frame")
        assertFalse(projection.hits.any { it.bounds.contains(neighbourX, neighbourY) }, "only the title itself takes hits")
        val raised = ModuleDrawingPlan.hoverFrame(owner, content, viewport, listOf(blocker), title.bounds)
        assertEquals(raised.quads.filter { it.u != 9 || it.v != 9 }, trim, "the title and stock frames use the same perimeter")
        assertEquals(UiSurface.HOVER_TITLE, projection.title(owner.instanceId)?.surface)
        assertFalse(projection.hits.any { it.bounds.contains(rimX, rimY) })
        assertTrue(projection.replacementTrim(owner.instanceId).isEmpty(), "the raised inventory already paints its frame")
        assertSame(trim, projection.replacementTrim(null))

        val cache = ModuleDrawingPlanCache()
        val ordinary = cache.forLayout(1, modules)
        val stripped = cache.forLayout(1, modules, titleInstance = projection.redrawnTitleOwner)
        assertTrue(ordinary.background.any { it.rect.intersects(title.bounds) })
        assertTrue(stripped.background.none { it.rect.intersects(title.bounds) })
        assertEquals(ordinary.slots, stripped.slots)

        projection.update(modules, viewport, emptyList(), 2.0, 2.0, true, null, null, null)
        assertNull(projection.redrawnTitleOwner)
        assertTrue(projection.replacementTrim(null).isEmpty())
        assertSame(ordinary, cache.forLayout(1, modules, titleInstance = projection.redrawnTitleOwner))
    }

    @Test
    fun `carried pane and title replace the ordinary rim with one continuous clipped silhouette`() {
        val screen = UiRect(0.0, 0.0, 240.0, 190.0)
        val body = UiRect(56.5, 52.5, 117.0, 72.0)
        val projection = ModuleTitlePresentation()
        for (always in listOf(true, false)) for (showTitle in listOf(true, false)) {
            val module = view("pack", body, always = always)
            val modules = listOf(module)
            val cache = ModuleDrawingPlanCache()
            val ordinary = cache.forLayout(1, modules)
            val bounds = requireNotNull(module.displayBounds)
            val panes = listOf(
                UiRect(body.left - 26, body.top, 26.0, 36.0),
                UiRect(body.right, body.top, 26.0, 72.0),
                UiRect(body.left, body.bottom, 78.0, 18.0),
                UiRect(body.left, bounds.top - 18, 78.0, 18.0),
            )
            for (pane in panes) {
                val extension = ModuleFrameExtension(module.instanceId, pane)
                val cut = UiRect(pane.left - 6, pane.top - 6, 2.0, 2.0)
                projection.update(modules, screen, listOf(cut), body.left + 10, body.top + 10, showTitle,
                    null, null, null, extension)
                val pieces = listOfNotNull(body, pane, projection.title(module.instanceId)?.bounds)
                assertEquals(module.instanceId, projection.redrawnTitleOwner)
                val base = cache.forLayout(1, modules, titleInstance = projection.redrawnTitleOwner)
                assertTrue(base.background.all { bounds.encloses(it.rect) })
                val rim = projection.replacementTrim(null)
                assertSame(rim, projection.replacementTrim(null))
                assertTrue(rim.none { quad -> pieces.any(quad.rect::intersects) || quad.rect.intersects(cut) })
                assertTrue(rim.withIndex().all { (i, quad) -> rim.drop(i + 1).none { it.rect.intersects(quad.rect) } },
                    "overlapping translucent trim for $pieces")
                val outline = pieces.map { UiRect(it.left - 9, it.top - 9, it.width + 18, it.height + 18) }
                // Half-pixel rectangle edges put every logical texel centre at an integer.
                for (y in 18..155) for (x in 18..213) {
                    val px = x.toDouble()
                    val py = y.toDouble()
                    if (!outline.any { it.contains(px, py) } || pieces.any { it.contains(px, py) } || cut.contains(px, py)) continue
                    assertTrue(projection.extensionTrimContains(extension, px, py)) { "open rim at $x,$y for $pieces" }
                    assertFalse(projection.hits.any { it.bounds.contains(px, py) })
                }
            }
            projection.update(modules, screen, emptyList(), 0.0, 0.0, false, null, null, null)
            assertSame(ordinary, cache.forLayout(1, modules, titleInstance = projection.redrawnTitleOwner))
            assertTrue(projection.replacementTrim(null).isEmpty())
        }
    }

    @Test
    fun `offhand title overhang joins both sides of a concave corner without painting any texel twice`() {
        for (below in listOf(false, true)) {
            val content = UiRect(if (below) 140.5 else 30.5, 45.5, 18.0, 18.0)
            val owner = view("offhand", content)
            val projection = ModuleTitlePresentation()
            val obstacles = if (below) listOf(content.copy(top = content.top - 9.0, height = 9.0)) else emptyList()
            val x = content.left + 4.0
            projection.update(listOf(owner), viewport, obstacles, x, content.top + 3.0, true, null, null, null)
            val base = requireNotNull(projection.title(owner.instanceId)).bounds
            projection.update(listOf(owner), viewport, obstacles, x, base.top + 3.0, true, null, null, null)
            val title = requireNotNull(projection.title(owner.instanceId))
            assertEquals(27.0, title.bounds.width)
            val trim = projection.replacementTrim(null)
            val cornerX = if (below) content.left else content.right
            val cornerY = if (below) content.bottom else content.top
            val outward = if (below) -1 else 1

            val horizontal = trim.single { it.rect.contains(cornerX + outward * 6.5, cornerY + outward * 0.5) }
            assertEquals(9 to (if (below) 0 else 18), horizontal.u to horizontal.v, "the overhang's edge stays continuous")
            val vertical = trim.single { it.rect.contains(cornerX + outward * 0.5, cornerY + outward * 6.5) }
            assertEquals((if (below) 0 else 18) to 9, vertical.u to vertical.v, "the body's edge stays continuous")
            assertTrue(trim.withIndex().all { (index, quad) ->
                trim.drop(index + 1).none { it.rect.intersects(quad.rect) }
            }, "translucent trim never blends twice at the join")
        }
    }

    @Test
    fun `extended always title and pinned bottom preview use the same title body silhouette`() {
        val content = UiRect(30.5, 45.5, 18.0, 18.0)
        val owner = view("wide", content.copy(width = 36.0), always = true)
        val projection = ModuleTitlePresentation()
        projection.update(listOf(owner), viewport, emptyList(), 31.5, 39.5, true, null, null, null)
        assertNull(projection.redrawnTitleOwner)
        val compact = view("offhand", content, always = true)
        projection.update(listOf(compact), viewport, emptyList(), 31.5, 39.5, true, null, null, null)
        val extended = requireNotNull(projection.title(compact.instanceId))
        assertEquals(27.0, extended.bounds.width)
        assertTrue(projection.replacementTrim(null).any { it.rect.contains(45.5, 34.5) })
        val cache = ModuleDrawingPlanCache()
        val normal = cache.forLayout(1, listOf(compact))
        val stripped = cache.forLayout(1, listOf(compact), titleInstance = projection.redrawnTitleOwner)
        assertTrue(normal.background.any { !requireNotNull(compact.displayBounds).encloses(it.rect) })
        assertTrue(stripped.background.all { requireNotNull(compact.displayBounds).encloses(it.rect) })

        val hover = view("moving", content)
        val upperRow = content.copy(top = content.top - 9, height = 9.0)
        projection.update(listOf(hover), viewport, listOf(upperRow), 31.5, 49.5, true, null, null, null)
        val pinned = requireNotNull(projection.title(hover.instanceId))
        assertEquals(content.bottom, pinned.bounds.top)
        val move = hover.copy(displayBounds = content.translated(27.0, 0.0), isDragging = true)
        projection.update(listOf(move), viewport, emptyList(), 1.0, 1.0, false, null, null, pinned)
        val preview = requireNotNull(projection.title(hover.instanceId))
        assertEquals(UiSurface.MODULE_PREVIEW, preview.surface)
        assertEquals(pinned.bounds.translated(27.0, 0.0), preview.bounds)
        assertTrue(projection.replacementTrim(null).any { it.rect.contains(preview.bounds.left + 3, preview.bounds.bottom + 3) })
    }

    private fun view(id: String, content: UiRect, type: ModuleType = ModuleType.INVENTORY_OFFHAND, always: Boolean = false): ModuleView {
        val bounds = if (always) content.copy(top = content.top - 9.0, height = content.height + 9.0) else content
        return ModuleView(id, 1, type, GridOffset(0, 0), ModuleSize(content.width.toInt(), content.height.toInt()),
            LayoutAnchor.CENTER, isVisible = true, isOffscreen = false, isTemporarilyCollapsed = false,
            displayBounds = bounds, isDragging = false, isDragPreviewValid = true, dragPreviewOffset = null,
            titleDisplay = if (always) ModuleTitleDisplay.ALWAYS else ModuleTitleDisplay.ON_HOVER)
    }
}

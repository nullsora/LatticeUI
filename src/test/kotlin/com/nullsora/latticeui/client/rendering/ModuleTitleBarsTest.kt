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
        assertEquals(UiRect(43.5, 11.5, 130.0, 9.0), tabs.tabBounds)
        assertEquals(UiRect(173.5, 11.5, 8.0, 9.0), tabs.pin)
        assertEquals(UiRect(181.5, 11.5, 8.0, 9.0), tabs.minimize)
        assertEquals(UiRect(189.5, 11.5, 8.0, 9.0), tabs.close)
        assertEquals(carried.contentBounds, tabs.content)
        assertEquals(tabs, result.titleAt(197.499, 20.499))
        assertNull(result.titleAt(197.5, 20.499))
        assertNull(result.titleAt(35.5, 20.5))
        assertNull(result.hover)
    }

    @Test
    fun `first hover prefers above and only the available viewport can switch it below then inside`() {
        val content = UiRect(15.5, 20.5, 18.0, 18.0)
        val module = view("narrow", content)
        val above = UiRect(15.5, 11.5, 18.0, 9.0)
        val below = above.copy(top = content.bottom)
        fun project(blockers: List<UiRect> = emptyList(), x: Double = 16.0, y: Double = 30.0, screen: UiRect = viewport) =
            ModuleTitleBars.project(listOf(module), screen, blockers, x, y, canHover = true)

        val width = TitleStrip.minimumWidth(false)
        assertEquals(above.copy(width = width), project().hover?.bounds)
        assertEquals(above.copy(width = width), project(screen = viewport.copy(top = above.top)).hover?.bounds)
        assertEquals(below.copy(width = width), project(screen = viewport.copy(top = above.top + 0.5)).hover?.bounds)
        val tight = viewport.copy(top = content.top, height = content.height)
        assertEquals(content.copy(height = 9.0, width = width), project(screen = tight).hover?.bounds)
        assertNull(project(listOf(content.copy(height = 9.0)), screen = tight).hover)
        assertNull(project(x = 15.49).hover)
        assertNull(project(y = 15.0).hover)
        assertNull(project(y = 24.0, blockers = listOf(above)).hover)
        assertNull(project(y = 24.0, blockers = listOf(content.copy(height = 8.0))).hover)
    }

    @Test
    fun `outer row stays above even with free space below and retains its exposed overhang`() {
        val narrow = view("narrow", UiRect(171.5, 20.5, 18.0, 18.0))
        val neighbour = view("neighbour", UiRect(153.5, 20.5, 18.0, 18.0), always = true)
        fun project(x: Double, y: Double, previous: ModuleTitle? = null, occlusion: List<UiRect> = emptyList(),
            canHover: Boolean = true) = ModuleTitleBars.project(listOf(narrow, neighbour), viewport, occlusion, x, y,
                canHover, previous = previous)

        val inward = checkNotNull(project(172.0, 21.0).hover)
        assertEquals(UiRect(156.5, 11.5, 33.0, 9.0), inward.bounds)
        assertEquals(UiRect(173.5, 11.5, 8.0, 9.0), inward.minimize)
        assertEquals(UiRect(165.5, 11.5, 8.0, 9.0), inward.pin)
        assertEquals(9.0, inward.tabBounds.width)
        assertEquals(UiSurface.HOVER_TITLE, inward.surface)
        assertTrue(inward.liftOverNeighbours)
        assertEquals(inward, project(163.0, 12.0, inward).titleAt(163.0, 12.0))
        assertEquals("neighbour", project(163.0, 12.0, inward, canHover = false).titleAt(163.0, 12.0)?.instanceId)
        assertEquals(inward, project(172.0, 21.0, inward).hover)
        assertNull(project(190.0, 20.5, inward).hover)
    }

    @Test
    fun `hotbar stays above against main inventory while a pinned neighbour still owns the covered pixels`() {
        val body = UiRect(18.5, 72.5, 162.0, 18.0)
        val bar = view("bar", body, ModuleType.INVENTORY_HOTBAR)
        val main = view("main", body.copy(top = 18.5, height = 54.0), ModuleType.INVENTORY_MAIN)
        val pinned = view("top", UiRect(81.5, 45.5, 18.0, 27.0)).copy(alwaysOnTop = true)
        val result = ModuleTitleBars.project(listOf(bar, main, pinned), viewport, emptyList(), 22.0, 74.0, true)
        val hover = requireNotNull(result.hover)
        assertEquals(body.top, hover.bounds.bottom)
        assertEquals(main.instanceId, hover.liftAfter)
        assertEquals(hover, result.titleAt(22.0, 65.0))
        assertNull(result.titleAt(82.0, 65.0))
        assertEquals(hover.paintBounds, hover.liftedBounds, "the pinned window is submitted after the lifted title")
        assertTrue(hover.liftedBounds.single().contains(82.0, 65.0))
        assertTrue(hover.liftedTrim.any { it.contains(82.0, 62.0) })
        assertTrue(hover.liftedTrim.none { it.intersects(body) })
        assertFalse(hover.contains(22.0, 62.0))
        val titles = ModuleTitlePresentation()
        titles.update(listOf(bar, main, pinned), viewport, emptyList(), 22.0, 74.0, true, null, null, null)
        assertTrue(titles.replacementTrim(null).any { it.rect.contains(82.0, 62.0) },
            "the upper neighbour must not erase the lifted rim under a translucent pinned window")
    }

    @Test
    fun `inventory pane at or before the insertion point keeps its pixels while a later pane blends over them`() {
        val bar = view("bar", UiRect(18.5, 72.5, 162.0, 18.0), ModuleType.INVENTORY_HOTBAR)
        val main = view("main", UiRect(18.5, 18.5, 162.0, 54.0), ModuleType.INVENTORY_MAIN)
        val stock = view("stock", UiRect(81.5, 18.5, 18.0, 27.0))
        val pane = ModuleFrameExtension(stock.instanceId, UiRect(81.5, 45.5, 18.0, 27.0))
        for (before in listOf(true, false)) {
            val windows = if (before) listOf(bar, stock, main) else listOf(bar, main, stock)
            val title = requireNotNull(ModuleTitleBars.project(windows, viewport, emptyList(), 22.0, 74.0, true,
                extension = pane).hover)
            assertEquals(main.instanceId, title.liftAfter)
            assertFalse(title.contains(82.0, 65.0))
            assertTrue(title.paintBounds.single().contains(82.0, 65.0))
            assertEquals(!before, title.liftedBounds.any { it.contains(82.0, 65.0) })
            assertEquals(!before, title.liftedTrim.any { it.contains(82.0, 62.0) })
        }
    }

    @Test
    fun `partial edge merges real overlaps and clips title buttons and rim even beyond the occluders`() {
        val body = UiRect(36.5, 54.5, 90.0, 36.0)
        val owner = view("owner", body)
        val touching = view("touch", UiRect(36.5, 36.5, 9.0, 18.0))
        // The covers enter only half a pixel of the row; the cuts continue through its outer rim.
        fun cover(id: String, x: Double, width: Double) = view(id, UiRect(x, body.top - 0.5, width, 9.0))
        val covers = listOf(cover("middle", 72.5, 18.0), cover("left", 54.5, 27.0),
            cover("right", 108.5, 18.0), cover("join", 90.5, 9.0))
        val projection = ModuleTitlePresentation()
        val windows = listOf(owner, touching) + covers
        projection.update(windows, viewport, emptyList(), 41.0, 84.0, true, null, null, null)
        val hover = requireNotNull(projection.title(owner.instanceId))
        assertEquals(body.top, hover.bounds.bottom)
        assertFalse(hover.liftOverNeighbours)
        assertTrue(hover.liftedBounds.isEmpty())
        assertTrue(hover.liftedTrim.isEmpty())
        assertEquals(listOf(UiRect(36.5, 45.5, 18.0, 9.0), UiRect(99.5, 45.5, 9.0, 9.0)), hover.paintBounds)
        assertFalse(hover.contains(40.0, 50.0), "even the touching window stays ahead on a partial attachment")
        assertTrue(hover.contains(54.499, 50.0))
        assertFalse(hover.contains(54.5, 50.0))
        assertTrue(hover.contains(99.5, 50.0))
        assertTrue(requireNotNull(hover.close).contains(122.0, 50.0))
        assertFalse(hover.contains(122.0, 50.0))
        val trim = projection.replacementTrim(null)
        assertTrue(trim.any { it.rect.contains(49.0, 43.0) })
        for (x in listOf(60.0, 95.0, 122.0, 130.0)) {
            assertTrue(trim.none { it.rect.contains(x, 43.0) })
            assertTrue(projection.hits.none { it.bounds.contains(x, 50.0) })
        }
        assertNull(ModuleTitleBars.project(windows, viewport, emptyList(), 60.0, 50.0, true, previous = hover).hover)
        val all = windows + cover("end", 36.5, 18.0) + cover("last", 99.5, 9.0)
        projection.update(all, viewport, emptyList(), 41.0, 84.0, true, null, null, null)
        assertNull(projection.title(owner.instanceId))
        assertNull(projection.redrawnTitleOwner)
        assertTrue(projection.replacementTrim(null).isEmpty())
    }

    @Test
    fun `bottom attachment only counts the front windows reaching the bottom and never leaves detached overhangs`() {
        val body = UiRect(0.0, 4.0, 18.0, 36.0)
        val owner = view("owner", body)
        val upper = view("upper", body.copy(height = 9.0))
        val lower = view("lower", UiRect(9.0, 31.5, 9.0, 9.0))
        val behind = view("behind", body)
        val titles = ModuleTitlePresentation()
        titles.update(listOf(behind, owner, upper, lower), viewport, emptyList(), 5.0, 25.0, true, null, null, null)
        val hover = requireNotNull(titles.title(owner.instanceId))
        assertEquals(body.bottom, hover.bounds.top)
        assertEquals(TitleStrip.minimumWidth(false), hover.bounds.width)
        assertEquals(listOf(UiRect(0.0, 40.0, 9.0, 9.0)), hover.paintBounds)
        assertFalse(hover.contains(31.0, 43.0))
        assertTrue(titles.replacementTrim(null).none { it.rect.contains(31.0, 52.0) || it.rect.contains(31.0, 37.0) })
        val covered = lower.copy(displayBounds = body.copy(top = 31.0, height = 9.0))
        assertNull(ModuleTitleBars.project(listOf(owner, covered), viewport, emptyList(), 5.0, 25.0, true).hover)
    }

    @Test
    fun `flush overlaps on either end count toward full coverage but never extend a crossing cut`() {
        val body = UiRect(36.5, 54.5, 90.0, 36.0)
        val owner = view("owner", body)
        for (below in listOf(false, true)) {
            val screen = if (below) viewport.copy(top = body.top) else viewport
            val y = if (below) body.bottom - 9 else body.top
            val left = view("left", UiRect(body.left, y, 18.0, 9.0))
            val right = view("right", UiRect(body.right - 18, y, 18.0, 9.0))
            val crossing = view("crossing", UiRect(body.left + 9, y + if (below) 0.5 else -0.5, 18.0, 9.0))
            val centre = view("centre", UiRect(body.left + 18, y, body.width - 36, 9.0))
            fun project(vararg covers: ModuleView) = ModuleTitleBars.project(listOf(owner) + covers, screen,
                emptyList(), 80.0, body.top + 18, true).hover
            val flush = requireNotNull(project(left, right))
            assertEquals(listOf(flush.bounds), flush.paintBounds)
            assertEquals(flush.paintBounds, flush.visibleBounds)
            assertTrue(flush.trimCuts.isEmpty())
            val mixed = requireNotNull(project(right, crossing, left))
            assertEquals(listOf(flush.bounds.copy(width = 9.0), flush.bounds.copy(left = body.left + 27, width = 63.0)),
                mixed.paintBounds)
            assertNull(project(left, right, centre))
        }
    }

    @Test
    fun `lateral cuts preserve the permanent row and full loss of its supporting side cancels only the extension`() {
        val body = UiRect(0.0, 45.5, 18.0, 18.0)
        val owner = view("compact", body, always = true)
        val cover = view("cover", UiRect(9.0, 36.5, 9.0, 4.0))
        fun project(other: ModuleView) = ModuleTitleBars.project(listOf(owner, other), viewport, emptyList(), 5.0, 50.0, true)
        val hover = requireNotNull(project(cover).hover)
        assertTrue(hover.paintBounds.any { it.contains(15.0, 38.0) })
        assertFalse(hover.contains(15.0, 38.0))
        assertTrue(hover.paintBounds.none { it.contains(27.0, 38.0) })
        assertTrue(hover.contains(27.0, 41.0))
        val compact = project(cover.copy(displayBounds = UiRect(9.0, 36.5, 9.0, 9.0)))
        assertNull(compact.hover)
        val original = compact.titles.single()
        assertEquals(UiSurface.MODULE_TITLE, original.surface)
        assertEquals(listOf(original.bounds), original.paintBounds)
        assertEquals(18.0, original.bounds.width)
    }

    @Test
    fun `button widths set both minimums and a first body hover reveals the full row without resizing the window`() {
        for (carried in listOf(false, true)) {
            val type = if (carried) ModuleType.CARRIED_SHULKER else ModuleType.INVENTORY_OFFHAND
            val body = UiRect(87.5, 20.5, if (carried) 54.0 else 9.0, 18.0)
            val module = view("owner", body, type, always = true)
            val hover = requireNotNull(ModuleTitleBars.project(listOf(module), viewport, emptyList(), 88.0, 30.0, true).hover)
            assertEquals(TitleStrip.minimumWidth(carried), hover.bounds.width)
            assertEquals(TitleStrip.minimumWidth(carried, TitleButton.entries - TitleButton.PIN),
                hover.bounds.width - requireNotNull(hover.pin).width)
            assertEquals(if (carried) CarriedTabRow.MIN_TAB_WIDTH else 9.0, hover.tabBounds.width)
            assertEquals(hover.tabBounds.right, hover.pin?.left)
            assertEquals(hover.pin?.right, hover.minimize?.left)
            assertEquals(hover.minimize?.right, hover.close?.left)
            assertEquals(body, module.contentBounds)
            assertTrue(viewport.encloses(hover.bounds))
        }
    }

    @Test
    fun `a touching neighbour yields but an overlapping or pinned neighbour keeps its covered pixels`() {
        val owner = view("owner", UiRect(5.5, 20.5, 18.0, 18.0), always = true)
        val touching = view("touch", UiRect(23.5, 20.5, 18.0, 18.0), always = true)
        val overlapping = view("overlap", UiRect(13.5, 20.5, 6.0, 18.0), always = true)
        val pinned = view("pinned", UiRect(31.5, 11.5, 10.0, 18.0)).copy(alwaysOnTop = true)
        val modules = listOf(owner, touching, overlapping, pinned)
        fun project(x: Double, y: Double, previous: ModuleTitle? = null) =
            ModuleTitleBars.project(modules, viewport, emptyList(), x, y, true, previous = previous)
        val hover = requireNotNull(project(7.0, 22.0).hover)
        assertTrue(hover.liftOverNeighbours)
        assertEquals(listOf(hover.bounds), hover.paintBounds, "paint below translucent front windows")
        assertFalse(hover.contains(14.0, 12.0))
        assertTrue(hover.liftedBounds.any { it.contains(14.0, 12.0) })
        val earlierOverlap = requireNotNull(ModuleTitleBars.project(listOf(owner, overlapping, touching, pinned),
            viewport, emptyList(), 7.0, 22.0, true).hover)
        assertEquals(touching.instanceId, earlierOverlap.liftAfter)
        assertTrue(earlierOverlap.paintBounds.any { it.contains(14.0, 12.0) })
        assertFalse(earlierOverlap.liftedBounds.any { it.contains(14.0, 12.0) })
        assertTrue(earlierOverlap.liftedBounds.any { it.contains(32.0, 12.0) })
        assertTrue(hover.contains(26.0, 12.0))
        assertTrue(hover.contains(29.0, 12.0))
        assertFalse(hover.contains(32.0, 12.0))
        assertEquals("owner", project(29.0, 12.0, hover).titleAt(29.0, 12.0)?.instanceId)
        assertEquals("overlap", project(14.0, 12.0, hover).titleAt(14.0, 12.0)?.instanceId)
        assertEquals("pinned", project(32.0, 12.0, hover).hover?.instanceId)
        val covered = ModuleTitleBars.project(listOf(owner, pinned.copy(displayBounds = owner.displayBounds)),
            viewport, emptyList(), 7.0, 22.0, false).titles.single()
        assertTrue(covered.hits().isEmpty())
        assertEquals(listOf(covered.bounds), covered.paintBounds)
    }

    @Test
    fun `a completed pin press keeps a hover-only title under the pointer without retaining a stale pin state`() {
        val view = view("single", UiRect(55.5, 40.5, 18.0, 18.0))
        val titles = ModuleTitlePresentation()
        titles.update(listOf(view), viewport, emptyList(), 60.0, 45.0, true, null, null, null)
        val title = requireNotNull(titles.title(view.instanceId))
        val pin = requireNotNull(title.pin)
        val x = pin.left + 2
        val y = pin.top + 2
        titles.update(listOf(view), viewport, emptyList(), x, y, false, null, null, title)
        titles.update(listOf(view.copy(alwaysOnTop = true)), viewport, emptyList(), x, y, true, null, null, null)
        val after = requireNotNull(titles.at(x, y, UiSurface.HOVER_TITLE))
        assertEquals(pin, after.pin)
        assertTrue(after.alwaysOnTop)
    }

    @Test
    fun `extension grows to the free side before the preferred screen interior`() {
        val owner = view("owner", UiRect(49.5, 20.5, 18.0, 18.0), always = true)
        val right = view("right", UiRect(67.5, 20.5, 18.0, 18.0), always = true)
        val hover = requireNotNull(ModuleTitleBars.project(listOf(owner, right), viewport, emptyList(), 50.0, 23.0, true).hover)
        assertEquals(67.5, hover.bounds.right)
        assertFalse(hover.liftOverNeighbours)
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
        assertEquals(UiRect(37.5, 11.5, 8.0, 9.0), extended.hover?.close)
        assertEquals(UiRect(29.5, 11.5, 8.0, 9.0), extended.hover?.minimize)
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
        val tight = viewport.copy(top = body.top, height = body.height)
        assertEquals(UiRect(72.5, 40.5, 33.0, 9.0), ModuleTitleBars.project(listOf(covered, strip, outside),
            tight, emptyList(), 30.0, 60.0, true, raisedOwner = "strip", raisedBody = body).hover?.bounds)
    }

    @Test
    fun `captured title keeps its side and click geometry while translating with a clipped preview`() {
        val content = UiRect(20.5, 24.5, 18.0, 18.0)
        val original = view("moving", content)
        val pinned = checkNotNull(ModuleTitleBars.project(listOf(original), viewport.copy(top = content.top), emptyList(),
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
        assertEquals(listOf(UiRect(35.5, 60.5, 4.0, 9.0), UiRect(41.5, 60.5, 22.0, 9.0)), preview.hits().map { it.bounds })
        assertFalse(preview.contains(39.5, 61.5))
        assertTrue(preview.contains(41.5, 61.5))
        assertNull(result.titleAt(41.5, 61.5))
    }

    @Test
    fun `equipment overhang keeps its underside and corner without a vertical hook into adjacent stock`() {
        val content = UiRect(40.5, 40.5, 18.0, 72.0)
        val owner = view("equipment", content, ModuleType.INVENTORY_EQUIPMENT).copy(variantId = "vertical")
        val projection = ModuleTitlePresentation()
        val blocker = UiRect(42.5, 26.5, 2.0, 4.0)
        val adjacent = view("player", content.copy(left = content.right, width = 54.0), ModuleType.PLAYER_PREVIEW)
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
        assertTrue(title.bounds.right > content.right)
        val underside = trim.single { it.rect.contains(neighbourX, neighbourY) }
        assertEquals(9 to 18, underside.u to underside.v)
        assertTrue(trim.any { it.u == 18 && it.v == 18 && it.rect.contains(title.bounds.right + 1, neighbourY) })
        assertTrue(trim.none { it.u == 18 && it.v == 9 && it.rect.intersects(adjacent.displayBounds!!) })
        assertFalse(projection.hits.any { it.bounds.contains(neighbourX, neighbourY) }, "only the title itself takes hits")
        val raised = ModuleDrawingPlan.hoverFrame(owner, content, viewport, listOf(blocker), title.bounds)
        assertTrue(raised.quads.any { it.u == 18 && it.v == 9 && it.rect.contains(neighbourX, neighbourY) },
            "a raised inventory still supplies its own independent frame")
        assertEquals(UiSurface.HOVER_TITLE, projection.title(owner.instanceId)?.surface)
        assertFalse(projection.hits.any { it.bounds.contains(rimX, rimY) })
        assertTrue(projection.replacementTrim(owner.instanceId).isEmpty(), "the raised inventory already paints its frame")
        assertSame(trim, projection.replacementTrim(null))

        val cache = ModuleDrawingPlanCache()
        val ordinary = cache.forLayout(1, modules)
        val stripped = cache.forLayout(1, modules, titleInstance = projection.redrawnTitleOwner, titleJoints = projection.titleJoints)
        assertTrue(ordinary.background.any { it.rect.intersects(title.baseBounds) })
        assertTrue(stripped.background.none { it.rect.intersects(title.baseBounds) })
        assertEquals(ordinary.slots, stripped.slots)

        projection.update(modules, viewport, emptyList(), 2.0, 2.0, true, null, null, null)
        assertNull(projection.redrawnTitleOwner)
        assertTrue(projection.replacementTrim(null).isEmpty())
        assertSame(ordinary, cache.forLayout(1, modules, titleInstance = projection.redrawnTitleOwner))
    }

    @Test
    fun `floating main title continues both side joints unless split by stack order or pin tier`() {
        val body = UiRect(81.5, 54.5, 162.0, 54.0)
        val main = view("main", body, ModuleType.INVENTORY_MAIN)
        val player = view("player", UiRect(27.5, 36.5, 54.0, 72.0), ModuleType.PLAYER_PREVIEW)
        val green = view("green", body.translated(body.width, 0.0), ModuleType.CARRIED_SHULKER, always = true)
            .copy(variantId = "default")
        val middle = view("middle", UiRect(body.right - 9, body.top + 27, 18.0, 18.0))
        val titles = ModuleTitlePresentation()
        val cache = ModuleDrawingPlanCache()
        fun check(stack: List<ModuleView>, joined: Boolean) {
            titles.update(stack, viewport.copy(width = 450.0), emptyList(), 120.0, 60.0, true, null, null, null)
            val title = requireNotNull(titles.title(main.instanceId))
            val trim = titles.replacementTrim(null)
            assertTrue(trim.none { it.rect.intersects(player.displayBounds!!) })
            assertEquals(joined, trim.none { it.rect.intersects(green.displayBounds!!) })
            val plan = cache.forLayout(1, stack, titleInstance = titles.redrawnTitleOwner, titleJoints = titles.titleJoints)
            assertTrue(plan.forWindow(player.instanceId).background.none { it.rect.intersects(title.bounds) })
            val neighbour = plan.forWindow(green.instanceId)
            assertEquals(joined, neighbour.background.none { it.rect.intersects(title.bounds) })
            assertEquals(joined, neighbour.background.none { it.rect.contains(body.right - 2, title.bounds.top - 2) })
            assertEquals(27, neighbour.slots.size)
        }
        check(listOf(middle, main, player, green), true)
        check(listOf(main, player, middle, green), false)
        check(listOf(main, player, green, middle), true)
        check(listOf(main, player, middle, green.copy(alwaysOnTop = true)), false)
    }

    @Test
    fun `flush overlapping shulker paints its own rim over the full unlifted inventory title without stealing buttons`() {
        val body = UiRect(180.5, 54.5, 162.0, 54.0)
        val main = view("main", body, ModuleType.INVENTORY_MAIN)
        fun box(id: String, dx: Double, dy: Double) =
            view(id, body.translated(dx, dy), ModuleType.CARRIED_SHULKER, always = true).copy(variantId = "default")
        val grey = box("grey", -body.width, 0.0)
        val green = box("green", 72.0, 9.0)
        val windows = listOf(main, grey, green)
        val screen = viewport.copy(width = 540.0)
        val titles = ModuleTitlePresentation()
        titles.update(windows, screen, emptyList(), body.left + 18, body.top + 18, true, null, null, null)
        val title = requireNotNull(titles.title(main.instanceId))
        assertEquals(body.top, green.displayBounds!!.top)
        assertEquals(body.copy(top = body.top - 9, height = 9.0), title.bounds)
        assertEquals(listOf(title.bounds), title.paintBounds)
        assertEquals(title.paintBounds, title.visibleBounds)
        assertNull(title.liftAfter, "partial support cannot lift the title past the left neighbour")
        assertTrue(title.trimCuts.isEmpty())
        assertTrue(titles.replacementTrim(null).any { it.rect.contains(body.right - 2, title.bounds.top - 2) })
        val plan = ModuleDrawingPlanCache().forLayout(1, windows, titleInstance = titles.redrawnTitleOwner,
            titleJoints = titles.titleJoints)
        val front = plan.forWindow(green.instanceId)
        assertEquals(ModuleDrawingPlan.create(listOf(green)).committedQuads, front.committedQuads)
        for (button in listOf(requireNotNull(title.pin), requireNotNull(title.minimize), requireNotNull(title.close))) {
            val x = button.left + 4
            val y = button.top + 4
            assertTrue(front.background.any { it.v == 0 && it.rect.contains(x, y) })
            titles.update(windows, screen, emptyList(), x, y, true, null, null, null)
            assertEquals(title, titles.at(x, y, UiSurface.HOVER_TITLE))
        }
    }

    @Test
    fun `unlifted title keeps the close button clear but a real overlapping window retains its own rim`() {
        val body = UiRect(180.5, 54.5, 162.0, 54.0)
        val main = view("main", body, ModuleType.INVENTORY_MAIN)
        fun box(id: String, dx: Double) = view(id, body.translated(dx, 0.0), ModuleType.CARRIED_SHULKER, always = true)
            .copy(variantId = "default")
        val grey = box("grey", 18 - body.width)
        val green = box("green", body.width)
        val windows = listOf(main, grey, green)
        val screen = viewport.copy(width = 540.0)
        val cache = ModuleDrawingPlanCache()
        val titles = ModuleTitlePresentation()
        fun frame() = cache.forLayout(1, windows, titleInstance = titles.redrawnTitleOwner, titleJoints = titles.titleJoints)
        val normal = frame()
        titles.update(windows, screen, emptyList(), 240.0, 60.0, true, null, null, null)
        val title = requireNotNull(titles.title(main.instanceId))
        assertFalse(title.liftOverNeighbours)
        assertEquals(body.left + 18, title.paintBounds.single().left)
        assertTrue(title.contains(body.left + 18, title.bounds.top), "the grey rim is not an input or attachment cut")
        val close = requireNotNull(title.close)
        assertTrue(normal.forWindow(green.instanceId).background.any { it.rect.intersects(close) })
        val expanded = frame()
        assertTrue(expanded.forWindow(green.instanceId).background.none { it.rect.intersects(close) })
        assertEquals(normal.forWindow(grey.instanceId).committedQuads, expanded.forWindow(grey.instanceId).committedQuads)
        assertTrue(expanded.forWindow(grey.instanceId).background.any { it.rect.contains(body.left + 19, title.bounds.top + 2) })
        assertTrue(titles.replacementTrim(null).none { it.rect.intersects(green.displayBounds!!) })
        titles.update(windows, screen.copy(top = body.top), emptyList(), 240.0, 60.0, true, null, null, null)
        assertEquals(body.bottom, requireNotNull(titles.title(main.instanceId)).bounds.top)
        assertTrue(frame().forWindow(green.instanceId).background.any { it.rect.intersects(close) },
            "changing direction with the same owner must release the old cut")
        titles.update(windows, screen, emptyList(), 0.0, 0.0, true, null, null, null)
        assertSame(normal, frame())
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
            val screen = if (below) viewport.copy(top = content.top) else viewport
            val x = content.left + 4.0
            projection.update(listOf(owner), screen, emptyList(), x, content.top + 3.0, true, null, null, null)
            val base = requireNotNull(projection.title(owner.instanceId)).bounds
            projection.update(listOf(owner), screen, emptyList(), x, base.top + 3.0, true, null, null, null)
            val title = requireNotNull(projection.title(owner.instanceId))
            assertEquals(TitleStrip.minimumWidth(false), title.bounds.width)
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
        assertEquals(TitleStrip.minimumWidth(false), extended.bounds.width)
        assertTrue(projection.replacementTrim(null).any { it.rect.contains(45.5, 34.5) })
        val cache = ModuleDrawingPlanCache()
        val normal = cache.forLayout(1, listOf(compact))
        val stripped = cache.forLayout(1, listOf(compact), titleInstance = projection.redrawnTitleOwner)
        assertTrue(normal.background.any { !requireNotNull(compact.displayBounds).encloses(it.rect) })
        assertTrue(stripped.background.all { requireNotNull(compact.displayBounds).encloses(it.rect) })

        val hover = view("moving", content)
        projection.update(listOf(hover), viewport.copy(top = content.top), emptyList(), 31.5, 49.5, true, null, null, null)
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

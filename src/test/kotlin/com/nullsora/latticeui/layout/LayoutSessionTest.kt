package com.nullsora.latticeui.layout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class LayoutSessionTest {
    @Test
    fun `middle-row edit grid lines meet the counter's occupied top-left across all three anchors`() {
        for (anchor in listOf(LayoutAnchor.CENTER_LEFT, LayoutAnchor.CENTER, LayoutAnchor.CENTER_RIGHT)) {
            val session = resizedSession(800, 600)
            session.setMode(LayoutMode.EDIT)
            val initial = counter(session)
            if (anchor != LayoutAnchor.CENTER) {
                assertTrue(session.setAnchor(initial.instanceId, anchor))
            }
            val module = counter(session)
            val bounds = requireNotNull(module.displayBounds)
            val guide = session.editGridGuide(module.instanceId)

            assertEquals(bounds.left, guide.originX + module.gridOffset.x * GRID_SIZE)
            assertEquals(bounds.top, guide.originY + module.gridOffset.y * GRID_SIZE)
            assertEquals(300.0, guide.anchorY)

            assertTrue(session.mouseClicked(bounds.left + 1.0, bounds.top + 1.0, 0))
            assertTrue(session.mouseReleased(bounds.left + 1.0, bounds.top + 10.0, 0))
            val placed = counter(session)
            assertEquals(module.gridOffset.y + 1, placed.gridOffset.y)
            assertEquals(
                placed.displayBounds!!.top,
                session.editGridGuide().originY + placed.gridOffset.y * GRID_SIZE,
            )
        }
    }

    @Test
    fun `edit grid uses the selected module size and follows window and size changes without a layout recompute`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val counter = counter(session)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        val beforeRead = session.layoutMetrics.calculationCount

        val counterGuide = session.editGridGuide(counter.instanceId)
        val cardGuide = session.editGridGuide(card.instanceId)
        assertEquals(250.0, counterGuide.originY)
        assertEquals(272.0, cardGuide.originY)
        assertEquals(card.displayBounds!!.top, cardGuide.originY + card.gridOffset.y * GRID_SIZE)
        assertEquals(300.0, cardGuide.anchorY)
        assertEquals(beforeRead, session.layoutMetrics.calculationCount)

        assertTrue(session.hideModule(card.instanceId))
        assertTrue(session.resizeModule(counter.instanceId, 180, 118))
        session.resize(801, 601)
        val resized = counter(session)
        val guide = session.editGridGuide(resized.instanceId)
        assertEquals(241.5, guide.originY)
        assertEquals(resized.displayBounds!!.top, guide.originY + resized.gridOffset.y * GRID_SIZE)
        assertEquals(300.5, guide.anchorY)
    }

    @Test
    fun `dragged module grid takes priority over another selected module and empty layout keeps center markers`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val counter = counter(session)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        val cardBounds = requireNotNull(module(session, card.instanceId).displayBounds)

        assertTrue(session.mouseClicked(cardBounds.left + 1.0, cardBounds.top + 1.0, 0))
        assertTrue(session.mouseDragged(cardBounds.left + 1.0, cardBounds.top + 10.0, 0))
        val dragging = module(session, card.instanceId)
        assertTrue(dragging.isDragging)
        assertNotEquals(dragging.gridOffset, dragging.dragPreviewOffset)
        val guide = session.editGridGuide(counter.instanceId)
        assertEquals(dragging.displayBounds!!.top, guide.originY + dragging.dragPreviewOffset!!.y * GRID_SIZE)

        assertTrue(session.mouseReleased(cardBounds.left + 1.0, cardBounds.top + 1.0, 0))
        assertEquals(272.0, session.editGridGuide().originY)

        assertTrue(session.hideModule(card.instanceId))
        assertTrue(session.hideModule(counter.instanceId))
        assertEquals(EditGridGuide(400.0, 300.0, 400.0, 300.0), session.editGridGuide(card.instanceId))
    }

    @Test
    fun `dragging one half-slot snaps to a nine logical pixel grid and keeps hit bounds aligned`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val initial = counter(session)
        val left = requireNotNull(initial.displayBounds).left
        val top = initial.displayBounds.top

        assertTrue(session.mouseClicked(left + 10.0, top + 10.0, 0))
        assertTrue(session.mouseReleased(left + 15.0, top + 10.0, 0))

        val moved = counter(session)
        assertEquals(GridOffset(1, 0), moved.gridOffset)
        assertEquals(UiRect(left + 9.0, top, 180.0, 100.0), moved.displayBounds)
        assertEquals(UiRect(left + 21.0, top + 64.0, 156.0, 20.0), moved.actionBounds)

        session.setMode(LayoutMode.USE)
        val action = requireNotNull(counter(session).actionBounds)
        assertFalse(session.mouseClicked(action.left - 0.25, action.top + 0.25, 0))
        assertTrue(session.mouseClicked(action.left + 0.25, action.top + 0.25, 0))
        assertTrue(session.mouseReleased(action.left + 0.25, action.top + 0.25, 0))
        assertEquals(1, counter(session).counterCount)
    }

    @Test
    fun `window and GUI viewport changes move fractional action hits without changing saved layout`() {
        val session = resizedSession(801, 601)
        val saved = layoutState(session)
        val cases = listOf(
            Triple(801, 601, UiRect(322.5, 314.5, 156.0, 20.0)),
            Triple(401, 301, UiRect(122.5, 164.5, 156.0, 20.0)),
            Triple(320, 240, UiRect(82.0, 134.0, 156.0, 20.0)),
            Triple(801, 601, UiRect(322.5, 314.5, 156.0, 20.0)),
        )
        var previousAction: UiRect? = null
        cases.forEachIndexed { index, (width, height, expectedAction) ->
            session.resize(width, height)
            assertEquals(saved, layoutState(session))
            assertEquals(expectedAction, counter(session).actionBounds)
            previousAction?.let { old ->
                assertFalse(session.mouseClicked(old.left + 0.25, old.top + 0.25, 0))
            }
            assertFalse(session.mouseClicked(expectedAction.left - 0.25, expectedAction.top + 0.25, 0))
            assertFalse(session.mouseClicked(expectedAction.right, expectedAction.top + 0.25, 0))
            assertTrue(session.mouseClicked(expectedAction.left + 0.25, expectedAction.top + 0.25, 0))
            assertTrue(session.mouseReleased(expectedAction.left + 0.25, expectedAction.top + 0.25, 0))
            assertEquals(index + 1, counter(session).counterCount)
            previousAction = expectedAction
        }
    }

    @Test
    fun `using the counter action changes its displayed count once`() {
        val session = resizedSession()
        val counter = counter(session)

        clickCounterAction(session, counter)
        assertFalse(session.mouseReleased(counter.actionBounds!!.left + 1.0, counter.actionBounds.top + 1.0, 0))

        assertEquals(1, counter(session).counterCount)
    }

    @Test
    fun `releasing outside the counter action cancels it`() {
        val session = resizedSession()
        val counter = counter(session)
        val action = counter.actionBounds!!

        assertTrue(session.mouseClicked(action.left + 1.0, action.top + 1.0, 0))
        assertTrue(session.mouseReleased(counter.displayBounds!!.left + 1.0, counter.displayBounds.top + 1.0, 0))

        assertEquals(0, counter(session).counterCount)
    }

    @Test
    fun `use mode rejects ordinary layout mutations while counter use cannot move layout`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(session.hideModule(card.instanceId))
        val counter = counter(session)
        val layoutBeforeUse = layoutState(session)
        session.setMode(LayoutMode.USE)

        assertNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertFalse(session.canAdd(ModuleType.EXAMPLE_CARD))
        assertFalse(session.hideModule(counter.instanceId))
        assertFalse(session.restoreModule(card.instanceId))
        assertFalse(session.recoverModule(counter.instanceId))
        assertFalse(session.removeModule(card.instanceId))
        assertFalse(session.resizeModule(counter.instanceId, 198, 118))
        assertFalse(session.setAnchor(counter.instanceId, LayoutAnchor.TOP_LEFT))
        assertEquals(layoutBeforeUse, layoutState(session))

        val action = counter(session).actionBounds!!
        assertTrue(session.mouseClicked(action.left + 1.0, action.top + 1.0, 0))
        assertTrue(session.mouseDragged(700.0, 500.0, 0))
        assertTrue(session.mouseReleased(700.0, 500.0, 0))
        assertEquals(0, counter(session).counterCount)
        assertEquals(layoutBeforeUse, layoutState(session))

        clickCounterAction(session, counter(session))

        assertEquals(1, counter(session).counterCount)
        assertEquals(layoutBeforeUse, layoutState(session))
    }

    @Test
    fun `module sizes follow type constraints and leave the counter action at its fixed local size`() {
        assertEquals(ModuleSize(180, 100), ModuleType.EXAMPLE_COUNTER.minSize)
        assertEquals(ModuleSize(288, 172), ModuleType.EXAMPLE_COUNTER.maxSize)
        assertEquals(ModuleSize(18, 18), ModuleType.EXAMPLE_COUNTER.sizeStep)
        assertEquals(ModuleSize(180, 100), ModuleType.EXAMPLE_COUNTER.defaultSize)
        assertEquals(ModuleSize(108, 56), ModuleType.EXAMPLE_CARD.minSize)
        assertEquals(ModuleSize(108, 56), ModuleType.EXAMPLE_CARD.maxSize)
        assertEquals(ModuleSize(18, 18), ModuleType.EXAMPLE_CARD.sizeStep)
        assertEquals(ModuleSize(108, 56), ModuleType.EXAMPLE_CARD.defaultSize)

        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val counter = counter(session)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))

        assertFalse(session.resizeModule(counter.instanceId, 181, 100))
        assertFalse(session.resizeModule(counter.instanceId, 180, 118))
        assertFalse(session.resizeModule(card.instanceId, 126, 56))
        assertEquals(ModuleSize(180, 100), counter(session).size)
        assertEquals(ModuleSize(108, 56), module(session, card.instanceId).size)

        assertTrue(session.hideModule(card.instanceId))
        assertTrue(session.resizeModule(counter.instanceId, 198, 118))

        val resized = counter(session)
        assertEquals(ModuleSize(198, 118), resized.size)
        assertEquals(GridOffset(0, 0), resized.gridOffset)
        assertEquals(LayoutAnchor.CENTER, resized.anchor)
        assertEquals(156.0, resized.actionBounds!!.width)
        assertEquals(20.0, resized.actionBounds.height)
        assertEquals(resized.displayBounds!!.left + 12.0, resized.actionBounds.left)
        assertEquals(resized.displayBounds.top + 64.0, resized.actionBounds.top)
    }

    @Test
    fun `hidden counter can change size outside the viewport and under an expanded card`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val counter = counter(session)
        assertTrue(session.hideModule(counter.instanceId))
        val occupying = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        session.resize(160, 80)
        val saved = counter(session)
        assertTrue(saved.isOffscreen)
        assertFalse(session.resizeModule(counter.instanceId, 181, 100))
        assertTrue(session.resizeModule(counter.instanceId, 198, 118))
        assertEquals(ModuleSize(198, 118), counter(session).size)
        assertEquals(saved.gridOffset, counter(session).gridOffset)
        assertFalse(counter(session).isVisible)
        assertFalse(counter(session).isTemporarilyCollapsed)
        assertTrue(module(session, occupying.instanceId).isVisible)
        assertFalse(module(session, occupying.instanceId).isTemporarilyCollapsed)
    }

    @Test
    fun `temporarily collapsed counter can shrink in steps until it fits again`() {
        val session = resizedSession(400, 300)
        session.setMode(LayoutMode.EDIT)
        val original = counter(session)
        assertTrue(session.resizeModule(original.instanceId, 288, 172))
        session.resize(260, 180)
        assertTrue(counter(session).isTemporarilyCollapsed)
        assertNull(counter(session).displayBounds)

        assertTrue(session.resizeModule(original.instanceId, 270, 172))
        assertTrue(counter(session).isTemporarilyCollapsed)
        assertEquals(ModuleSize(270, 172), counter(session).size)
        assertTrue(session.resizeModule(original.instanceId, 252, 172))

        val expanded = counter(session)
        assertFalse(expanded.isTemporarilyCollapsed)
        assertEquals(UiRect(4.0, 4.0, 252.0, 172.0), expanded.displayBounds)
        assertEquals(original.gridOffset, expanded.gridOffset)
        assertEquals(original.anchor, expanded.anchor)
    }

    @Test
    fun `collapsed resize must not displace an already expanded card when it starts to fit`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val original = counter(session)
        assertTrue(session.resizeModule(original.instanceId, 288, 172))
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(session.setAnchor(card.instanceId, LayoutAnchor.TOP_CENTER))
        dragModuleTopLeft(session, module(session, card.instanceId), 346.0, 0.0)
        session.resize(260, 180)
        assertTrue(counter(session).isTemporarilyCollapsed)
        val protectedCard = requireNotNull(module(session, card.instanceId).displayBounds)

        assertTrue(session.resizeModule(original.instanceId, 270, 172))
        assertFalse(session.resizeModule(original.instanceId, 252, 172))

        assertEquals(ModuleSize(270, 172), counter(session).size)
        assertTrue(counter(session).isTemporarilyCollapsed)
        assertEquals(protectedCard, module(session, card.instanceId).displayBounds)
    }

    @Test
    fun `nine anchors match their screen and module reference points while preserving prior placement on change`() {
        assertEquals(
            listOf(
                "screen.latticeui.anchor.top_left",
                "screen.latticeui.anchor.top_center",
                "screen.latticeui.anchor.top_right",
                "screen.latticeui.anchor.center_left",
                "screen.latticeui.anchor.center",
                "screen.latticeui.anchor.center_right",
                "screen.latticeui.anchor.bottom_left",
                "screen.latticeui.anchor.bottom_center",
                "screen.latticeui.anchor.bottom_right",
            ),
            LayoutAnchor.entries.map(LayoutAnchor::translationKey),
        )
        assertEquals(
            listOf(
                0.0 to 0.0,
                0.5 to 0.0,
                1.0 to 0.0,
                0.0 to 0.5,
                0.5 to 0.5,
                1.0 to 0.5,
                0.0 to 1.0,
                0.5 to 1.0,
                1.0 to 1.0,
            ),
            LayoutAnchor.entries.map { it.horizontalFactor to it.verticalFactor },
        )

        val rebasedSession = resizedSession(800, 600)
        rebasedSession.setMode(LayoutMode.EDIT)
        val beforeAnchorChange = counter(rebasedSession).displayBounds!!
        assertTrue(rebasedSession.setAnchor(counter(rebasedSession).instanceId, LayoutAnchor.TOP_LEFT))
        val rebased = counter(rebasedSession)
        assertEquals(LayoutAnchor.TOP_LEFT, rebased.anchor)
        assertEquals(GridOffset(34, 28), rebased.gridOffset)
        assertEquals(UiRect(306.0, 252.0, 180.0, 100.0), rebased.displayBounds)
        assertTrue(abs(beforeAnchorChange.left - rebased.displayBounds!!.left) <= GRID_SIZE / 2.0)
        assertTrue(abs(beforeAnchorChange.top - rebased.displayBounds.top) <= GRID_SIZE / 2.0)

        val expectedAtZeroOffset = listOf(
            UiRect(0.0, 0.0, 180.0, 100.0),
            UiRect(310.0, 0.0, 180.0, 100.0),
            UiRect(620.0, 0.0, 180.0, 100.0),
            UiRect(0.0, 250.0, 180.0, 100.0),
            UiRect(310.0, 250.0, 180.0, 100.0),
            UiRect(620.0, 250.0, 180.0, 100.0),
            UiRect(0.0, 500.0, 180.0, 100.0),
            UiRect(310.0, 500.0, 180.0, 100.0),
            UiRect(620.0, 500.0, 180.0, 100.0),
        )
        LayoutAnchor.entries.zip(expectedAtZeroOffset).forEach { (anchor, expectedBounds) ->
            val session = resizedSession(800, 600)
            session.setMode(LayoutMode.EDIT)
            val initial = counter(session)

            assertEquals(anchor != LayoutAnchor.CENTER, session.setAnchor(initial.instanceId, anchor))
            dragModuleTopLeft(session, counter(session), expectedBounds.left, expectedBounds.top)

            val anchored = counter(session)
            assertEquals(anchor, anchored.anchor)
            assertEquals(GridOffset(0, 0), anchored.gridOffset)
            assertEquals(expectedBounds, anchored.displayBounds)
        }
    }

    @Test
    fun `expanded anchor change rejects fractional snap beyond viewport and keeps saved settings`() {
        val odd = resizedSession(407, 301)
        odd.setMode(LayoutMode.EDIT)
        val oddCounter = counter(odd)
        assertTrue(odd.setAnchor(oddCounter.instanceId, LayoutAnchor.TOP_LEFT))
        dragModuleTopLeft(odd, counter(odd), 0.0, 0.0)
        val oddAtEdge = counter(odd)
        assertEquals(UiRect(0.0, 0.0, 180.0, 100.0), oddAtEdge.displayBounds)
        assertFalse(odd.setAnchor(oddCounter.instanceId, LayoutAnchor.CENTER))
        assertEquals(oddAtEdge.gridOffset, counter(odd).gridOffset)
        assertEquals(oddAtEdge.anchor, counter(odd).anchor)
        assertFalse(counter(odd).isTemporarilyCollapsed)

        val wide = resizedSession(802, 600)
        wide.setMode(LayoutMode.EDIT)
        val wideCounter = counter(wide)
        assertTrue(wide.setAnchor(wideCounter.instanceId, LayoutAnchor.TOP_RIGHT))
        dragModuleTopLeft(wide, counter(wide), 622.0, 252.0)
        val rightEdge = counter(wide)
        assertEquals(UiRect(622.0, 252.0, 180.0, 100.0), rightEdge.displayBounds)
        assertFalse(wide.setAnchor(rightEdge.instanceId, LayoutAnchor.CENTER))
        assertEquals(rightEdge.anchor, counter(wide).anchor)
        assertEquals(rightEdge.gridOffset, counter(wide).gridOffset)
        assertEquals(rightEdge.displayBounds, counter(wide).displayBounds)
    }

    @Test
    fun `expanded anchor change rejects a snapped overlap with another expanded module`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        dragModuleTopLeft(session, counter(session), 400.0, 250.0)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        dragModuleTopLeft(session, card, 292.0, 249.5)
        val before = counter(session)
        val cardBefore = module(session, card.instanceId)
        assertEquals(400.0, cardBefore.displayBounds!!.right)
        assertEquals(400.0, before.displayBounds!!.left)

        assertFalse(session.setAnchor(before.instanceId, LayoutAnchor.TOP_LEFT))

        assertEquals(before.anchor, counter(session).anchor)
        assertEquals(before.gridOffset, counter(session).gridOffset)
        assertEquals(before.displayBounds, counter(session).displayBounds)
        assertEquals(cardBefore.displayBounds, module(session, card.instanceId).displayBounds)
    }

    @Test
    fun `hidden and collapsed anchor edits remain manageable without displacing expanded modules`() {
        val hiddenSession = resizedSession(160, 80)
        hiddenSession.setMode(LayoutMode.EDIT)
        val hiddenCounter = counter(hiddenSession)
        assertTrue(hiddenSession.hideModule(hiddenCounter.instanceId))
        val card = requireNotNull(hiddenSession.addModule(ModuleType.EXAMPLE_CARD))
        val cardBounds = card.displayBounds
        assertTrue(hiddenSession.setAnchor(hiddenCounter.instanceId, LayoutAnchor.BOTTOM_RIGHT))
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, counter(hiddenSession).anchor)
        assertFalse(counter(hiddenSession).isVisible)
        assertEquals(cardBounds, module(hiddenSession, card.instanceId).displayBounds)

        val collapsedSession = resizedSession(800, 600)
        collapsedSession.setMode(LayoutMode.EDIT)
        val collapsedCard = requireNotNull(collapsedSession.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(collapsedSession.setAnchor(collapsedCard.instanceId, LayoutAnchor.TOP_CENTER))
        collapsedSession.resize(400, 300)
        assertTrue(module(collapsedSession, collapsedCard.instanceId).isTemporarilyCollapsed)
        val counterBounds = counter(collapsedSession).displayBounds
        assertTrue(collapsedSession.setAnchor(collapsedCard.instanceId, LayoutAnchor.BOTTOM_RIGHT))
        assertEquals(LayoutAnchor.BOTTOM_RIGHT, module(collapsedSession, collapsedCard.instanceId).anchor)
        assertTrue(module(collapsedSession, collapsedCard.instanceId).isTemporarilyCollapsed)
        assertEquals(counterBounds, counter(collapsedSession).displayBounds)
    }

    @Test
    fun `conflicting saved anchors collapse in insertion order and restore without rewriting layout`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val counter = counter(session)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(session.setAnchor(card.instanceId, LayoutAnchor.TOP_CENTER))
        val savedCard = module(session, card.instanceId)
        val savedOffset = savedCard.gridOffset
        val savedAnchor = savedCard.anchor
        val savedSize = savedCard.size

        repeat(3) {
            session.resize(401, 300)
            assertFalse(counter(session).isTemporarilyCollapsed)
            assertTrue(module(session, card.instanceId).isTemporarilyCollapsed)
            assertEquals(counter(session).instanceId, session.visibleModuleViews.single().instanceId)

            session.resize(400, 300)
            val collapsed = module(session, card.instanceId)
            assertTrue(collapsed.isVisible)
            assertTrue(collapsed.isTemporarilyCollapsed)
            assertFalse(collapsed.isOffscreen)
            assertNull(collapsed.displayBounds)
            assertNull(collapsed.actionBounds)
            assertFalse(session.hasVisibleModuleAt(200.0, 220.0))
        }

        val stillSaved = module(session, card.instanceId)
        assertEquals(savedOffset, stillSaved.gridOffset)
        assertEquals(savedAnchor, stillSaved.anchor)
        assertEquals(savedSize, stillSaved.size)

        session.resize(800, 600)

        val restored = module(session, card.instanceId)
        assertFalse(restored.isTemporarilyCollapsed)
        assertEquals(UiRect(346.0, 189.0, 108.0, 56.0), restored.displayBounds)
        assertEquals(savedOffset, restored.gridOffset)
        assertEquals(savedAnchor, restored.anchor)
        assertEquals(savedSize, restored.size)
    }

    @Test
    fun `layout metrics count only geometry recalculations and isolate use input from layout changes`() {
        val session = resizedSession(401, 301)
        val counter = counter(session)
        val action = counter.actionBounds!!
        val afterResize = session.layoutMetrics

        assertTrue(session.mouseClicked(action.left + 1.0, action.top + 1.0, 0))
        assertEquals(afterResize.calculationCount, session.layoutMetrics.calculationCount)
        assertTrue(session.mouseReleased(action.left + 1.0, action.top + 1.0, 0))
        session.cancelInput()
        session.resize(401, 301)
        assertEquals(afterResize.calculationCount, session.layoutMetrics.calculationCount)

        session.setMode(LayoutMode.EDIT)
        assertEquals(afterResize.calculationCount, session.layoutMetrics.calculationCount)
        val bounds = counter(session).displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1.0, bounds.top + 1.0, 0))
        val afterDragStart = session.layoutMetrics.calculationCount
        assertTrue(afterDragStart > afterResize.calculationCount)
        assertTrue(session.mouseDragged(bounds.left + 1.0, bounds.top + 1.0, 0))
        assertEquals(afterDragStart, session.layoutMetrics.calculationCount)
        assertTrue(session.mouseDragged(bounds.left + 10.0, bounds.top + 1.0, 0))
        val afterSnappedMove = session.layoutMetrics.calculationCount
        assertTrue(afterSnappedMove > afterDragStart)
        assertTrue(session.mouseDragged(bounds.left + 10.0, bounds.top + 1.0, 0))
        assertEquals(afterSnappedMove, session.layoutMetrics.calculationCount)

        session.setMode(LayoutMode.USE)
        assertFalse(session.hasInputCapture)
        assertEquals(GridOffset(0, 0), counter(session).gridOffset)
        val afterModeCancel = session.layoutMetrics.calculationCount
        assertTrue(afterModeCancel > afterSnappedMove)
        assertFalse(session.resizeModule(counter.instanceId, 198, 118))
        assertFalse(session.setAnchor(counter.instanceId, LayoutAnchor.TOP_LEFT))
        assertEquals(afterModeCancel, session.layoutMetrics.calculationCount)
    }

    @Test
    fun `placement metrics include whole searches and changed drag checks but not passive reads or duplicate snaps`() {
        val session = resizedSession(400, 300)
        session.setMode(LayoutMode.EDIT)
        val initial = session.layoutMetrics
        assertEquals(0L, initial.placementEvaluationCount)

        assertTrue(session.canAdd(ModuleType.EXAMPLE_CARD))
        assertEquals(initial.placementEvaluationCount + 1, session.layoutMetrics.placementEvaluationCount)
        requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        val afterAdd = session.layoutMetrics
        assertEquals(initial.placementEvaluationCount + 2, afterAdd.placementEvaluationCount)
        assertNull(session.addModule(ModuleType.EXAMPLE_COUNTER))
        session.resize(400, 300)
        session.moduleViews
        session.visibleModuleViews
        assertEquals(afterAdd.placementEvaluationCount, session.layoutMetrics.placementEvaluationCount)
        assertEquals(afterAdd.calculationCount, session.layoutMetrics.calculationCount)

        val bounds = counter(session).displayBounds!!
        assertTrue(session.mouseClicked(bounds.left + 1.0, bounds.top + 1.0, 0))
        assertTrue(session.mouseDragged(bounds.left + 1.0, bounds.top + 1.0, 0))
        assertEquals(afterAdd.placementEvaluationCount, session.layoutMetrics.placementEvaluationCount)
        assertTrue(session.mouseDragged(bounds.left + 10.0, bounds.top + 1.0, 0))
        assertEquals(afterAdd.placementEvaluationCount + 1, session.layoutMetrics.placementEvaluationCount)
        assertTrue(session.mouseDragged(bounds.left + 10.0, bounds.top + 1.0, 0))
        assertEquals(afterAdd.placementEvaluationCount + 1, session.layoutMetrics.placementEvaluationCount)

        val filled = resizedSession(180, 100)
        filled.setMode(LayoutMode.EDIT)
        assertFalse(filled.canAdd(ModuleType.EXAMPLE_CARD))
        assertEquals(1L, filled.layoutMetrics.placementEvaluationCount)
        assertNull(filled.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(2L, filled.layoutMetrics.placementEvaluationCount)
    }

    @Test
    fun `hidden modules stay distinct from temporary collapse and recovery fails without room`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(session.setAnchor(card.instanceId, LayoutAnchor.TOP_CENTER))
        session.resize(400, 300)
        assertTrue(module(session, card.instanceId).isTemporarilyCollapsed)

        assertTrue(session.hideModule(card.instanceId))
        val hidden = module(session, card.instanceId)
        assertFalse(hidden.isVisible)
        assertFalse(hidden.isTemporarilyCollapsed)
        assertNull(hidden.displayBounds)
        session.resize(800, 600)
        assertFalse(module(session, card.instanceId).isVisible)
        assertFalse(module(session, card.instanceId).isTemporarilyCollapsed)
        assertTrue(session.restoreModule(card.instanceId))
        assertTrue(module(session, card.instanceId).isVisible)
        assertFalse(module(session, card.instanceId).isTemporarilyCollapsed)

        val noRoomSession = resizedSession(180, 100)
        noRoomSession.setMode(LayoutMode.EDIT)
        val counter = counter(noRoomSession)
        assertTrue(noRoomSession.hideModule(counter.instanceId))
        val occupyingCard = requireNotNull(noRoomSession.addModule(ModuleType.EXAMPLE_CARD))
        val savedOffset = counter(noRoomSession).gridOffset

        assertFalse(noRoomSession.recoverModule(counter.instanceId))
        assertFalse(counter(noRoomSession).isVisible)
        assertEquals(savedOffset, counter(noRoomSession).gridOffset)
        assertTrue(module(noRoomSession, occupyingCard.instanceId).isVisible)

        assertTrue(noRoomSession.hideModule(occupyingCard.instanceId))
        assertTrue(noRoomSession.recoverModule(counter.instanceId))
        assertTrue(counter(noRoomSession).isVisible)
        assertFalse(counter(noRoomSession).isTemporarilyCollapsed)
    }

    @Test
    fun `recovery ignores an earlier collapsed module but never overlaps an expanded one`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(counter(session).instanceId))
        val earlierCard = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        dragModuleTopLeft(session, earlierCard, 148.0, 2.0)
        val targetCard = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(session.setAnchor(targetCard.instanceId, LayoutAnchor.TOP_LEFT))

        session.resize(400, 600)
        assertTrue(module(session, earlierCard.instanceId).isTemporarilyCollapsed)
        assertTrue(module(session, targetCard.instanceId).isTemporarilyCollapsed)

        assertTrue(session.recoverModule(targetCard.instanceId))

        val recovered = module(session, targetCard.instanceId)
        assertEquals(GridOffset(0, 0), recovered.gridOffset)
        assertEquals(UiRect(0.0, 0.0, 108.0, 56.0), recovered.displayBounds)
        assertFalse(recovered.isTemporarilyCollapsed)
        assertTrue(module(session, earlierCard.instanceId).isTemporarilyCollapsed)
        assertEquals(listOf(targetCard.instanceId), session.visibleModuleViews.map { it.instanceId })
    }

    @Test
    fun `hiding and removing an earlier blocker allow stable reappearance without rewriting saved survivors`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val counter = counter(session)
        val intermediate = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(session.setAnchor(intermediate.instanceId, LayoutAnchor.TOP_CENTER))
        val later = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        dragModuleTopLeft(session, later, 346.0, 503.0)
        assertTrue(session.setAnchor(later.instanceId, LayoutAnchor.BOTTOM_CENTER))

        session.resize(400, 300)
        assertTrue(module(session, intermediate.instanceId).isTemporarilyCollapsed)
        assertFalse(module(session, later.instanceId).isTemporarilyCollapsed)
        val intermediateSaved = module(session, intermediate.instanceId)
        val laterSaved = module(session, later.instanceId)

        assertTrue(session.hideModule(counter.instanceId))
        assertFalse(counter(session).isVisible)
        assertEquals(listOf(intermediate.instanceId), session.visibleModuleViews.map { it.instanceId })
        assertFalse(module(session, intermediate.instanceId).isTemporarilyCollapsed)
        assertTrue(module(session, later.instanceId).isTemporarilyCollapsed)
        assertEquals(intermediateSaved.gridOffset, module(session, intermediate.instanceId).gridOffset)
        assertEquals(laterSaved.gridOffset, module(session, later.instanceId).gridOffset)
        assertEquals(laterSaved.anchor, module(session, later.instanceId).anchor)
        assertEquals(laterSaved.size, module(session, later.instanceId).size)

        assertTrue(session.removeModule(counter.instanceId))
        assertEquals(listOf(intermediate.instanceId), session.visibleModuleViews.map { it.instanceId })
        assertEquals(intermediateSaved.gridOffset, module(session, intermediate.instanceId).gridOffset)
        assertEquals(laterSaved.gridOffset, module(session, later.instanceId).gridOffset)

        val direct = resizedSession(800, 600)
        direct.setMode(LayoutMode.EDIT)
        val directCounter = counter(direct)
        val directIntermediate = requireNotNull(direct.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(direct.setAnchor(directIntermediate.instanceId, LayoutAnchor.TOP_CENTER))
        val directLater = requireNotNull(direct.addModule(ModuleType.EXAMPLE_CARD))
        dragModuleTopLeft(direct, directLater, 346.0, 503.0)
        assertTrue(direct.setAnchor(directLater.instanceId, LayoutAnchor.BOTTOM_CENTER))
        direct.resize(400, 300)
        val savedLater = module(direct, directLater.instanceId)

        assertTrue(direct.removeModule(directCounter.instanceId))
        assertEquals(listOf(directIntermediate.instanceId), direct.visibleModuleViews.map { it.instanceId })
        assertTrue(module(direct, directLater.instanceId).isTemporarilyCollapsed)
        assertEquals(savedLater.gridOffset, module(direct, directLater.instanceId).gridOffset)
        assertEquals(savedLater.anchor, module(direct, directLater.instanceId).anchor)
    }

    @Test
    fun `size and anchor changes cancel an edit preview without committing it`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val original = counter(session)

        assertTrue(session.mouseClicked(original.displayBounds!!.left + 1.0, original.displayBounds.top + 1.0, 0))
        assertTrue(session.mouseDragged(410.0, 305.0, 0))
        assertTrue(counter(session).isDragging)
        assertTrue(session.resizeModule(original.instanceId, 198, 118))

        val resized = counter(session)
        assertFalse(session.hasInputCapture)
        assertFalse(resized.isDragging)
        assertEquals(GridOffset(0, 0), resized.gridOffset)
        assertEquals(ModuleSize(198, 118), resized.size)

        assertTrue(session.mouseClicked(resized.displayBounds!!.left + 1.0, resized.displayBounds.top + 1.0, 0))
        assertTrue(session.mouseDragged(410.0, 305.0, 0))
        assertTrue(counter(session).isDragging)
        assertTrue(session.setAnchor(original.instanceId, LayoutAnchor.TOP_LEFT))

        val anchored = counter(session)
        assertFalse(session.hasInputCapture)
        assertFalse(anchored.isDragging)
        assertEquals(LayoutAnchor.TOP_LEFT, anchored.anchor)
        assertEquals(GridOffset(33, 27), anchored.gridOffset)
        assertFalse(session.resizeModule(original.instanceId, 216, 119))
        assertFalse(session.resizeModule("missing", 216, 118))
        assertEquals(ModuleSize(198, 118), counter(session).size)
    }

    @Test
    fun `right and middle edit clicks are consumed without a drag capture`() {
        val session = resizedSession()
        val action = counter(session).actionBounds!!
        session.setMode(LayoutMode.EDIT)

        for (button in listOf(1, 2)) {
            assertTrue(session.mouseClicked(action.left + 1.0, action.top + 1.0, button))
            assertFalse(session.hasInputCapture)
            assertTrue(session.mouseDragged(350.0, 250.0, button))
            assertTrue(session.mouseReleased(350.0, 250.0, button))
            assertEquals(GridOffset(0, 0), counter(session).gridOffset)
            assertEquals(0, counter(session).counterCount)
        }

        assertTrue(session.mouseClicked(action.left + 1.0, action.top + 1.0, 0))
        assertTrue(session.hasInputCapture)
        assertTrue(session.mouseReleased(action.left + 1.0, action.top + 1.0, 0))
        assertFalse(session.hasInputCapture)
        assertEquals(GridOffset(0, 0), counter(session).gridOffset)
        assertEquals(0, counter(session).counterCount)
    }

    @Test
    fun `counter action hit testing keeps fractional display edges aligned`() {
        val session = LayoutSession()
        session.resize(401, 301)
        val counter = counter(session)

        assertEquals(UiRect(110.5, 100.5, 180.0, 100.0), counter.displayBounds)
        assertEquals(UiRect(122.5, 164.5, 156.0, 20.0), counter.actionBounds)
        assertTrue(session.mouseClicked(122.75, 164.75, 0))
        assertTrue(session.mouseReleased(122.75, 164.75, 0))
        assertFalse(session.mouseClicked(278.5, 164.75, 0))
        assertFalse(session.mouseClicked(122.75, 184.5, 0))

        assertEquals(1, counter(session).counterCount)
    }

    @Test
    fun `a non-grid release snaps to negative offsets and keeps action edges exact after moving`() {
        val session = LayoutSession()
        session.resize(401, 301)
        val counter = counter(session)
        session.setMode(LayoutMode.EDIT)

        assertTrue(session.mouseClicked(120.75, 110.75, 0))
        assertTrue(session.mouseReleased(108.0, 101.3, 0))

        val moved = counter(session)
        assertEquals(GridOffset(-1, -1), moved.gridOffset)
        assertEquals(UiRect(101.5, 91.5, 180.0, 100.0), moved.displayBounds)
        assertEquals(UiRect(113.5, 155.5, 156.0, 20.0), moved.actionBounds)

        session.setMode(LayoutMode.USE)
        assertTrue(session.mouseClicked(113.5, 155.5, 0))
        assertTrue(session.mouseReleased(113.5, 155.5, 0))
        assertFalse(session.mouseClicked(269.5, 155.5, 0))
        assertFalse(session.mouseClicked(113.5, 175.5, 0))
        assertEquals(1, counter(session).counterCount)
    }

    @Test
    fun `changing modes cancels a held counter action without poisoning the next press`() {
        val session = resizedSession()
        val action = counter(session).actionBounds!!

        assertTrue(session.mouseClicked(action.left + 1.0, action.top + 1.0, 0))
        session.setMode(LayoutMode.EDIT)
        assertFalse(session.mouseReleased(action.left + 1.0, action.top + 1.0, 0))
        session.setMode(LayoutMode.USE)

        clickCounterAction(session, counter(session))
        assertEquals(1, counter(session).counterCount)
    }

    @Test
    fun `resizing and closing cancel held counter actions`() {
        val session = resizedSession()
        val action = counter(session).actionBounds!!

        assertTrue(session.mouseClicked(action.left + 1.0, action.top + 1.0, 0))
        session.resize(600, 400)
        assertFalse(session.mouseReleased(0.0, 0.0, 0))
        assertEquals(0, counter(session).counterCount)

        val resizedAction = counter(session).actionBounds!!
        assertTrue(session.mouseClicked(resizedAction.left + 1.0, resizedAction.top + 1.0, 0))
        session.close()
        assertFalse(session.mouseReleased(resizedAction.left + 1.0, resizedAction.top + 1.0, 0))
        assertEquals(0, counter(session).counterCount)
    }

    @Test
    fun `module types enforce a singleton counter and allow independent card instances`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val originalCounter = counter(session)

        assertNull(session.addModule(ModuleType.EXAMPLE_COUNTER))
        assertTrue(session.hideModule(originalCounter.instanceId))
        assertNull(session.addModule(ModuleType.EXAMPLE_COUNTER))

        val firstCard = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        val secondCard = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(session.restoreModule(originalCounter.instanceId))

        assertNotEquals(firstCard.instanceId, secondCard.instanceId)
        assertFalse(firstCard.displayBounds!!.intersects(secondCard.displayBounds!!))
        assertFalse(firstCard.displayBounds.intersects(counter(session).displayBounds!!))
        assertFalse(secondCard.displayBounds.intersects(counter(session).displayBounds!!))

        assertTrue(session.removeModule(originalCounter.instanceId))
        assertTrue(session.addModule(ModuleType.EXAMPLE_COUNTER) != null)
    }

    @Test
    fun `display numbers follow current modules including hidden ones without reusing instance IDs`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val counterId = counter(session).instanceId
        val first = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        val second = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(listOf(1, 2, 3), session.moduleViews.map { it.instanceNumber })

        assertTrue(session.hideModule(first.instanceId))
        assertEquals(listOf(1, 2, 3), session.moduleViews.map { it.instanceNumber })
        assertTrue(session.removeModule(first.instanceId))
        assertEquals(listOf(counterId, second.instanceId), session.moduleViews.map { it.instanceId })
        assertEquals(listOf(1, 2), session.moduleViews.map { it.instanceNumber })

        val added = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(listOf(1, 2, 3), session.moduleViews.map { it.instanceNumber })
        assertEquals("example_card-4", added.instanceId)
        assertEquals(second.instanceId, session.moduleViews[1].instanceId)

        assertTrue(session.resetToDefaultLayout())
        assertEquals(1, counter(session).instanceNumber)
        assertEquals("example_counter-5", counter(session).instanceId)
        val afterReset = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(2, afterReset.instanceNumber)
        assertEquals("example_card-6", afterReset.instanceId)
    }

    @Test
    fun `a hidden singleton counter restores its original instance and state`() {
        val session = resizedSession()
        val original = counter(session)

        clickCounterAction(session, original)
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(original.instanceId))
        assertFalse(counter(session).isVisible)
        assertTrue(session.restoreModule(original.instanceId))

        val restored = counter(session)
        assertEquals(original.instanceId, restored.instanceId)
        assertEquals(1, restored.counterCount)
        assertTrue(restored.isVisible)
        assertFalse(session.canAdd(ModuleType.EXAMPLE_COUNTER))
    }

    @Test
    fun `restore relocates a hidden instance when another visible module occupies its saved location`() {
        val session = resizedSession(800, 600)
        val original = counter(session)
        clickCounterAction(session, original)
        session.setMode(LayoutMode.EDIT)
        assertTrue(session.hideModule(original.instanceId))
        val occupyingCard = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))

        assertEquals(GridOffset(0, 0), occupyingCard.gridOffset)
        assertTrue(session.restoreModule(original.instanceId))

        val restored = counter(session)
        assertEquals(original.instanceId, restored.instanceId)
        assertEquals(1, restored.counterCount)
        assertNotEquals(GridOffset(0, 0), restored.gridOffset)
        assertFalse(restored.displayBounds!!.intersects(occupyingCard.displayBounds!!))
    }

    @Test
    fun `management can restore every hidden module without duplicating the collection`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val counter = counter(session)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))

        assertTrue(session.hideModule(counter.instanceId))
        assertTrue(session.hideModule(card.instanceId))
        assertTrue(session.visibleModuleViews.isEmpty())
        assertEquals(2, session.moduleViews.size)

        assertTrue(session.restoreModule(counter.instanceId))
        assertTrue(session.restoreModule(card.instanceId))

        assertEquals(setOf(counter.instanceId, card.instanceId), session.visibleModuleViews.map { it.instanceId }.toSet())
    }

    @Test
    fun `add and restore with no room fail atomically`() {
        val session = resizedSession(180, 100)
        session.setMode(LayoutMode.EDIT)
        val originalCounter = counter(session)
        val beforeFailedAdd = layoutState(session)

        assertNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertEquals(beforeFailedAdd, layoutState(session))

        assertTrue(session.hideModule(originalCounter.instanceId))
        val occupyingCard = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        val beforeFailedRestore = layoutState(session)

        assertFalse(session.restoreModule(originalCounter.instanceId))
        assertEquals(beforeFailedRestore, layoutState(session))
        assertFalse(counter(session).isVisible)
        assertTrue(module(session, occupyingCard.instanceId).isVisible)
    }

    @Test
    fun `dragging commits an integer grid offset from the centre anchor`() {
        val session = resizedSession(800, 600)
        val counter = counter(session)
        session.setMode(LayoutMode.EDIT)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseDragged(410.0, 305.0, 0))
        assertTrue(session.mouseReleased(410.0, 305.0, 0))

        val moved = counter(session)
        assertEquals(GridOffset(10, 5), moved.gridOffset)
        assertEquals(UiRect(400.0, 295.0, 180.0, 100.0), moved.displayBounds)
    }

    @Test
    fun `drag release without a prior drag event commits its snapped position`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseReleased(410.0, 310.0, 0))

        assertEquals(GridOffset(10, 6), counter(session).gridOffset)
        assertFalse(session.hasInputCapture)
    }

    @Test
    fun `adding during an edit drag cancels its preview before changing the collection`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseDragged(410.0, 305.0, 0))
        assertEquals(GridOffset(0, 0), counter(session).gridOffset)
        assertTrue(counter(session).isDragging)

        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))

        assertFalse(session.hasInputCapture)
        assertEquals(GridOffset(0, 0), counter(session).gridOffset)
        assertFalse(counter(session).displayBounds!!.intersects(card.displayBounds!!))
        assertFalse(session.mouseReleased(410.0, 305.0, 0))
    }

    @Test
    fun `an invalid overlap preview is shown but release keeps the last valid grid position`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        val counter = counter(session)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseDragged(428.0, 260.0, 0))
        val cardCenter = centerOf(card.displayBounds!!)
        assertTrue(session.mouseDragged(cardCenter.first, cardCenter.second, 0))

        val invalidPreview = counter(session)
        val cardBounds = requireNotNull(card.displayBounds)
        assertTrue(invalidPreview.isDragging)
        assertFalse(invalidPreview.isDragPreviewValid)
        assertTrue(invalidPreview.displayBounds!!.intersects(cardBounds))

        assertTrue(session.mouseReleased(cardCenter.first, cardCenter.second, 0))
        assertEquals(GridOffset(12, 0), counter(session).gridOffset)
        assertFalse(counter(session).displayBounds!!.intersects(cardBounds))
    }

    @Test
    fun `offscreen drag previews are invalid and do not replace the saved position`() {
        val session = resizedSession(800, 600)
        val counter = counter(session)
        session.setMode(LayoutMode.EDIT)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseDragged(1000.0, 260.0, 0))
        assertFalse(counter(session).isDragPreviewValid)
        assertTrue(counter(session).isOffscreen)
        assertTrue(session.mouseReleased(1000.0, 260.0, 0))

        assertEquals(GridOffset(0, 0), counter(session).gridOffset)
    }

    @Test
    fun `wrong button release does not relinquish a primary drag capture`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseReleased(320.0, 260.0, 1))
        assertTrue(session.hasInputCapture)
        assertTrue(session.mouseDragged(410.0, 305.0, 0))
        assertTrue(session.mouseReleased(410.0, 305.0, 0))

        assertFalse(session.hasInputCapture)
        assertEquals(GridOffset(10, 5), counter(session).gridOffset)
    }

    @Test
    fun `an edit drag stays captured when moved over another module until release`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        val cardCenter = centerOf(card.displayBounds!!)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseClicked(cardCenter.first, cardCenter.second, 0))
        assertTrue(session.mouseDragged(cardCenter.first, cardCenter.second, 0))
        assertTrue(session.hasInputCapture)
        assertTrue(session.mouseReleased(cardCenter.first, cardCenter.second, 0))

        assertFalse(session.hasInputCapture)
        assertEquals(card.gridOffset, module(session, card.instanceId).gridOffset)
        assertEquals(GridOffset(0, 0), counter(session).gridOffset)
    }

    @Test
    fun `resize and close cancel edit drags without committing their previews`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseDragged(410.0, 305.0, 0))
        session.resize(600, 400)

        assertFalse(session.hasInputCapture)
        assertEquals(GridOffset(0, 0), counter(session).gridOffset)

        assertTrue(session.mouseClicked(220.0, 160.0, 0))
        assertTrue(session.mouseDragged(320.0, 205.0, 0))
        session.close()

        assertFalse(session.hasInputCapture)
        assertEquals(GridOffset(0, 0), counter(session).gridOffset)
    }

    @Test
    fun `management recovers an offscreen instance while preserving its module state`() {
        val session = resizedSession(800, 600)
        val original = counter(session)
        clickCounterAction(session, original)
        session.setMode(LayoutMode.EDIT)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseReleased(545.0, 260.0, 0))
        session.resize(320, 240)
        val collapsed = counter(session)
        assertTrue(collapsed.isOffscreen)
        assertTrue(collapsed.isTemporarilyCollapsed)
        assertNull(collapsed.displayBounds)
        assertNull(collapsed.actionBounds)
        assertTrue(session.recoverModule(original.instanceId))

        val recovered = counter(session)
        assertEquals(original.instanceId, recovered.instanceId)
        assertEquals(1, recovered.counterCount)
        assertTrue(recovered.isVisible)
        assertFalse(recovered.isOffscreen)
        session.setMode(LayoutMode.USE)
        clickCounterAction(session, recovered)
        assertEquals(2, counter(session).counterCount)
    }

    @Test
    fun `reset replaces additions and hidden state with the default layout`() {
        val session = resizedSession(800, 600)
        val originalCounter = counter(session)
        clickCounterAction(session, originalCounter)
        session.setMode(LayoutMode.EDIT)
        requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        assertTrue(session.hideModule(originalCounter.instanceId))

        assertTrue(session.resetToDefaultLayout())

        assertEquals(LayoutMode.EDIT, session.mode)
        assertEquals(1, session.moduleViews.size)
        val resetCounter = counter(session)
        assertEquals(1, resetCounter.instanceNumber)
        assertEquals(ModuleType.EXAMPLE_COUNTER, resetCounter.type)
        assertTrue(resetCounter.isVisible)
        assertEquals(GridOffset(0, 0), resetCounter.gridOffset)
        assertEquals(0, resetCounter.counterCount)
    }

    @Test
    fun `reset from use stays in use and cancels held counter input`() {
        val session = resizedSession(800, 600)
        val oldCounter = counter(session)
        clickCounterAction(session, oldCounter)
        session.setMode(LayoutMode.EDIT)
        val card = requireNotNull(session.addModule(ModuleType.EXAMPLE_CARD))
        session.setMode(LayoutMode.USE)
        val action = requireNotNull(counter(session).actionBounds)
        assertTrue(session.mouseClicked(action.left + 1.0, action.top + 1.0, 0))
        assertTrue(session.hasInputCapture)

        assertTrue(session.resetToDefaultLayout())

        assertEquals(LayoutMode.USE, session.mode)
        assertFalse(session.hasInputConsumption)
        assertFalse(session.mouseReleased(action.left + 1.0, action.top + 1.0, 0))
        val resetCounter = counter(session)
        assertEquals(1, session.moduleViews.size)
        assertEquals(0, resetCounter.counterCount)
        assertEquals(1, resetCounter.instanceNumber)
        assertEquals("example_counter-3", resetCounter.instanceId)
        assertFalse(session.canAdd(ModuleType.EXAMPLE_COUNTER))
        assertNull(card.counterCount)
        val resetAction = requireNotNull(resetCounter.actionBounds)
        assertTrue(session.mouseClicked(resetAction.left + 1.0, resetAction.top + 1.0, 0))
        assertTrue(session.mouseReleased(resetAction.left + 1.0, resetAction.top + 1.0, 0))
        assertEquals(1, counter(session).counterCount)
    }

    private fun resizedSession(width: Int = 400, height: Int = 300): LayoutSession = LayoutSession().also {
        it.resize(width, height)
    }

    private fun counter(session: LayoutSession): ModuleView =
        session.moduleViews.single { module -> module.type == ModuleType.EXAMPLE_COUNTER }

    private fun module(session: LayoutSession, instanceId: String): ModuleView =
        session.moduleViews.single { module -> module.instanceId == instanceId }

    private fun clickCounterAction(session: LayoutSession, counter: ModuleView) {
        val action = counter.actionBounds!!
        assertTrue(session.mouseClicked(action.left + 1.0, action.top + 1.0, 0))
        assertTrue(session.mouseReleased(action.left + 1.0, action.top + 1.0, 0))
    }

    private fun dragModuleTopLeft(session: LayoutSession, module: ModuleView, left: Double, top: Double) {
        val currentBounds = requireNotNull(module.displayBounds)
        assertTrue(session.mouseClicked(currentBounds.left + 1.0, currentBounds.top + 1.0, 0))
        assertTrue(session.mouseReleased(left + 1.0, top + 1.0, 0))
    }

    private fun centerOf(bounds: UiRect): Pair<Double, Double> = Pair(
        bounds.left + bounds.width / 2.0,
        bounds.top + bounds.height / 2.0,
    )

    private fun layoutState(session: LayoutSession): List<LayoutState> = session.moduleViews.map { module ->
        LayoutState(
            module.instanceId,
            module.type,
            module.gridOffset,
            module.size,
            module.anchor,
            module.isVisible,
            module.isTemporarilyCollapsed,
        )
    }

    private data class LayoutState(
        val instanceId: String,
        val type: ModuleType,
        val gridOffset: GridOffset,
        val size: ModuleSize,
        val anchor: LayoutAnchor,
        val isVisible: Boolean,
        val isTemporarilyCollapsed: Boolean,
    )
}

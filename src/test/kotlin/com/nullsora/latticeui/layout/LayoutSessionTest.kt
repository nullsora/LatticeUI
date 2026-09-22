package com.nullsora.latticeui.layout

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LayoutSessionTest {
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
    fun `use mode rejects every layout mutation while counter use cannot move layout`() {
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
        assertFalse(session.resetToDefaultLayout())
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
        assertEquals(GridOffset(-3, -2), moved.gridOffset)
        assertEquals(UiRect(97.0, 91.5, 180.0, 100.0), moved.displayBounds)
        assertEquals(UiRect(109.0, 155.5, 156.0, 20.0), moved.actionBounds)

        session.setMode(LayoutMode.USE)
        assertTrue(session.mouseClicked(109.0, 155.5, 0))
        assertTrue(session.mouseReleased(109.0, 155.5, 0))
        assertFalse(session.mouseClicked(265.0, 155.5, 0))
        assertFalse(session.mouseClicked(109.0, 175.5, 0))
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
        assertEquals(GridOffset(20, 10), moved.gridOffset)
        assertEquals(UiRect(400.0, 295.0, 180.0, 100.0), moved.displayBounds)
    }

    @Test
    fun `drag release without a prior drag event commits its snapped position`() {
        val session = resizedSession(800, 600)
        session.setMode(LayoutMode.EDIT)

        assertTrue(session.mouseClicked(320.0, 260.0, 0))
        assertTrue(session.mouseReleased(410.0, 310.0, 0))

        assertEquals(GridOffset(20, 11), counter(session).gridOffset)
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
        assertEquals(GridOffset(24, 0), counter(session).gridOffset)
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
        assertEquals(GridOffset(20, 10), counter(session).gridOffset)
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
        assertTrue(counter(session).isOffscreen)
        assertTrue(session.recoverModule(original.instanceId))

        val recovered = counter(session)
        assertEquals(original.instanceId, recovered.instanceId)
        assertEquals(1, recovered.counterCount)
        assertTrue(recovered.isVisible)
        assertFalse(recovered.isOffscreen)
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

        assertEquals(1, session.moduleViews.size)
        val resetCounter = counter(session)
        assertEquals(ModuleType.EXAMPLE_COUNTER, resetCounter.type)
        assertTrue(resetCounter.isVisible)
        assertEquals(GridOffset(0, 0), resetCounter.gridOffset)
        assertEquals(0, resetCounter.counterCount)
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

    private fun centerOf(bounds: UiRect): Pair<Double, Double> = Pair(
        bounds.left + bounds.width / 2.0,
        bounds.top + bounds.height / 2.0,
    )

    private fun layoutState(session: LayoutSession): List<LayoutState> = session.moduleViews.map { module ->
        LayoutState(module.instanceId, module.type, module.gridOffset, module.isVisible)
    }

    private data class LayoutState(
        val instanceId: String,
        val type: ModuleType,
        val gridOffset: GridOffset,
        val isVisible: Boolean,
    )
}

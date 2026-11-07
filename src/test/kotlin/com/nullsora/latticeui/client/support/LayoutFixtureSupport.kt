package com.nullsora.latticeui.client.support
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/** Real edit-session placement, retaining every registered sibling and half-pixel phase.
 * The default CENTER anchors keep the same top-left for these named arrangements. */
internal fun placeVariantTestModule(session: LayoutSession, id: String, left: Double, top: Double) {
    val target = session.visibleModuleViews.single { it.instanceId == id }
    val siblings = session.moduleViews.filter { it.instanceId != id }
    val from = requireNotNull(target.displayBounds)
    assertEquals(LayoutMode.EDIT, session.mode)
    assertEquals(LayoutAnchor.CENTER, target.anchor)
    val allVariantSpace = UiRect(left, top, target.type.variants.maxOf { it.size.width }.toDouble(),
        target.type.variants.maxOf { it.size.height }.toDouble())
    assertTrue(siblings.none { it.displayBounds?.intersects(allVariantSpace) == true },
        "all variants of ${target.type} need the explicit clear fixture space $allVariantSpace")
    assertTrue(session.mouseClicked(from.left + 3, from.top + 3, 0))
    assertTrue(session.mouseDragged(left + 3, top + 3, 0))
    assertTrue(session.mouseReleased(left + 3, top + 3, 0))
    val placed = session.visibleModuleViews.single { it.instanceId == id }
    assertEquals(UiRect(left, top, from.width, from.height), placed.displayBounds)
    assertFalse(placed.isTemporarilyCollapsed)
    assertEquals(siblings, session.moduleViews.filter { it.instanceId != id }, "fixture drag must not relocate a sibling")
}

internal fun setVariantWithoutMovingSiblings(session: LayoutSession, id: String, variant: String) {
    val siblings = session.moduleViews.filter { it.instanceId != id }
    val before = requireNotNull(session.visibleModuleViews.single { it.instanceId == id }.displayBounds)
    assertTrue(session.setVariant(id, variant), "$variant must fit in the explicitly cleared fixture space")
    val selected = session.visibleModuleViews.single { it.instanceId == id }
    assertEquals(variant, selected.variantId)
    assertEquals(before.left to before.top, requireNotNull(selected.displayBounds).let { it.left to it.top },
        "variant selection must remain in place")
    assertEquals(siblings, session.moduleViews.filter { it.instanceId != id }, "variant selection must not relocate a sibling")
}

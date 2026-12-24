package com.nullsora.latticeui.client.extensions

import com.nullsora.latticeui.api.client.inventory.ModuleInventoryAxis
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryHoverArea
import com.nullsora.latticeui.api.client.inventory.ModuleSlotControl
import com.nullsora.latticeui.api.client.inventory.ModuleSlotPlacement
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlot
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlots
import com.nullsora.latticeui.client.rendering.ModuleAppearances
import com.nullsora.latticeui.client.rendering.ModuleDrawingPlan
import com.nullsora.latticeui.client.rendering.ModuleHoverFrame
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.geometry.UiSurface

/** The published placement for one expanded inventory. Read it against the current stock
 * and layout before drawing or routing; a receipt can leave a pane but never its cells. */
internal class ModuleInventoryProjection(
    private val instanceId: String,
    private val typeId: String,
    private val view: () -> ModuleView?,
    private val group: () -> ClientDynamicSlots.Group?,
    private val exposed: (Double, Double) -> Boolean,
    private val hoverHost: () -> ModuleInventoryHoverHost?,
) {
    private sealed interface State {
        val hover: InventoryHoverPlacement?
    }

    private data class Published(val stock: Stock) : State {
        val geometry get() = stock.geometry
        override val hover get() = geometry.hover
    }

    private data class ReceiptCover(override val hover: InventoryHoverPlacement) : State

    internal data class Cell(val bounds: UiRect, val overflow: Boolean)
    internal data class Geometry(
        val generation: Long,
        val variant: String?,
        val size: ModuleSize,
        val cells: Map<String, Cell>,
        val hover: InventoryHoverPlacement?,
    )

    internal data class Stock(
        val geometry: Geometry,
        val backgrounds: Set<String>,
        val controls: Map<String, ModuleSlotControl>,
    )

    internal data class Control(val slot: ClientDynamicSlot, val bounds: UiRect, val appearance: ModuleSlotControl)
    internal data class LiveStock(val group: ClientDynamicSlots.Group, val stock: Stock)

    internal class Raised(
        val placement: InventoryHoverPlacement,
        val viewport: UiRect,
        private val drawingFrame: () -> ModuleHoverFrame,
    ) {
        fun frame() = drawingFrame()
    }

    /** One qualification of the generation, anchor and overflow. Inactive cells still
     * have display positions but cannot be hit, controlled, or included in a collect. */
    internal class Current(
        private val typeId: String,
        private val anchor: UiRect,
        private val liveStock: LiveStock?,
        val raised: Raised?,
    ) {
        val hasStock get() = liveStock != null

        private val stock get() = liveStock?.stock
        private val cells get() = stock?.geometry?.cells.orEmpty()
        private fun visible(cell: Cell) = !cell.overflow || raised != null
        private fun screenRect(rect: UiRect) = rect.translated(anchor.left, anchor.top)

        private fun cell(slot: ClientDynamicSlot): Cell? {
            val group = liveStock?.group ?: return null
            if (slot.target.moduleType != typeId || slot.target.generation != group.generation) return null
            return cells[slot.target.key]?.takeIf(::visible)
        }

        fun rect(slot: ClientDynamicSlot): UiRect? = cell(slot)?.bounds?.let(::screenRect)

        fun slots(): List<ClientDynamicSlot> {
            val group = liveStock?.group ?: return emptyList()
            return cells.mapNotNull { (key, cell) -> if (visible(cell)) group.slots[key] else null }
        }

        fun slotAt(x: Double, y: Double, onHover: Boolean): ClientDynamicSlot? {
            val group = liveStock?.group ?: return null
            val body = if (onHover) raised?.placement?.body ?: return null else anchor
            if (!body.contains(x, y)) return null
            val key = cells.entries.firstOrNull { (_, cell) ->
                (onHover || !cell.overflow) && cell.bounds.contains(x - anchor.left, y - anchor.top)
            }?.key ?: return null
            return group.slots[key]?.takeIf { it.isActive }
        }

        fun control(slot: ClientDynamicSlot): Control? {
            val appearance = stock?.controls?.get(slot.target.key) ?: return null
            if (!slot.isActive) return null
            val rect = rect(slot) ?: return null
            return Control(slot, UiRect(rect.right - 6, rect.top, 6.0, 6.0), appearance)
        }

        fun controls(): List<Control> =
            liveStock?.let { (group, stock) -> stock.controls.keys.mapNotNull { group.slots[it]?.let(::control) } }.orEmpty()

        fun slotBackgrounds(onHover: Boolean): List<UiRect> {
            val stock = stock ?: return emptyList()
            if (stock.backgrounds.isEmpty()) return emptyList()
            return cells.mapNotNull { (key, cell) ->
                if (key !in stock.backgrounds || cell.overflow && (!onHover || !visible(cell))) return@mapNotNull null
                val rect = UiRect(cell.bounds.left - 1.0, cell.bounds.top - 1.0, 18.0, 18.0)
                if (onHover) screenRect(rect) else rect
            }
        }

        fun collection(): DynamicSlotGroupRef? {
            val group = liveStock?.group ?: return null
            val keys = cells.mapNotNull { (key, cell) ->
                key.takeIf { visible(cell) && group.slots[key]?.isActive == true }
            }
            return if (keys.isEmpty()) null else DynamicSlotGroupRef(typeId, group.generation, keys)
        }
    }

    private data class FrameKey(
        val body: UiRect,
        val title: UiRect?,
        val viewport: UiRect,
        val protectedAreas: List<UiRect>,
        val variant: String?,
        val skinRevision: Long,
    )

    private var state: State? = null
    private var offered: InventoryHoverPlacement? = null
    private var frameCache: Pair<FrameKey, ModuleHoverFrame>? = null
    // An unqualified placement may become visible again (e.g. after a resize is undone).
    val reservedCells get() = (state as? Published)?.geometry?.cells?.size ?: 0

    fun current(): Current? {
        val state = state ?: return null
        val view = view() ?: return null
        val anchor = view.contentBounds ?: return null
        val group = group()
        val stock = when (state) {
            is Published -> LiveStock(group?.takeIf { state.geometry.matches(view, it) } ?: return null, state.stock)
            is ReceiptCover -> null
        }
        val raised = state.hover?.let { previous ->
            hoverHost()?.let { host ->
                val placement = placementAt(previous, anchor, host)
                // With no group left, the provider may never publish again. Keep the actual
                // pane through the receipt and a held gesture, then retire it on pointer exit.
                if (state is ReceiptCover && group == null &&
                    (placement == null || !host.gesture && !placement.body.contains(host.mouseX, host.mouseY) &&
                        host.titleBounds(instanceId)?.contains(host.mouseX, host.mouseY) != true)) {
                    this.state = null
                    return null
                }
                placement?.let { Raised(it, host.viewport) { drawingFrame(view, it, host) } }
            }
        }
        return if (stock == null && raised == null) null else Current(typeId, anchor, stock, raised)
    }

    fun raised(): Current? = if (state?.hover == null) null else current()?.takeIf { it.raised != null }

    private fun placementAt(previous: InventoryHoverPlacement, anchor: UiRect, host: ModuleInventoryHoverHost): InventoryHoverPlacement? =
        when (host.pinnedInstance) {
            instanceId -> previous.copy(anchor = anchor).takeIf { it.fits(host) }
            null -> previous.takeIf { it.fitsAt(anchor, host) }
            else -> null
        }

    private fun Geometry.matches(view: ModuleView, group: ClientDynamicSlots.Group) =
        generation == group.generation && variant == view.variantId && size == view.size

    private fun drawingFrame(view: ModuleView, placement: InventoryHoverPlacement, host: ModuleInventoryHoverHost): ModuleHoverFrame {
        val title = host.titleBounds(instanceId) ?: view.displayBounds?.let { footprint ->
            val height = placement.anchor.top - footprint.top
            if (height > 0.0) footprint.copy(height = height) else null
        }
        val key = FrameKey(placement.body, title, host.viewport, host.protectedAreas, view.variantId, ModuleAppearances.snapshot.revision)
        frameCache?.takeIf { it.first == key }?.let { return it.second }
        return ModuleDrawingPlan.hoverFrame(view, placement.body, host.viewport, host.protectedAreas, title)
            .also { frameCache = key to it }
    }

    fun offer(
        axis: ModuleInventoryAxis, lines: Int, controls: Boolean, capacity: () -> Int,
        mayRaise: () -> Boolean, holdHover: () -> Boolean, pointerOwner: (Double, Double) -> UiSurface?,
        allowed: Boolean,
    ): ModuleInventoryHoverArea? {
        offered = if (allowed) planHover(axis, lines, controls, capacity, mayRaise, holdHover, pointerOwner) else null
        return offered?.area
    }

    private fun planHover(
        axis: ModuleInventoryAxis, lines: Int, controls: Boolean, capacity: () -> Int,
        mayRaise: () -> Boolean, holdHover: () -> Boolean, pointerOwner: (Double, Double) -> UiSurface?,
    ): InventoryHoverPlacement? {
        val anchor = view()?.contentBounds ?: return null
        if (group() == null) return null
        val host = hoverHost() ?: return null
        val previous = state?.hover?.takeIf { it.area.axis == axis }?.let { placementAt(it, anchor, host) }
        if (!mayRaise()) return null
        if (host.pinnedInstance != null || host.gesture || holdHover()) return previous
        val surface = pointerOwner(host.mouseX, host.mouseY)
        if (surface == UiSurface.MODULE_TITLE || surface == UiSurface.HOVER_TITLE) {
            // Only this raised module's title can bridge the pane and the strip. Title
            // extension is presentation geometry and must not refit or move native slots.
            return previous?.takeIf { host.titleBounds(instanceId)?.contains(host.mouseX, host.mouseY) == true }
        }
        // MODULE alone does not identify the owner: another window may cover the
        // strip or an already open overflow. Only titles have a layering exception.
        if (!exposed(host.mouseX, host.mouseY)) return null
        val overStrip = surface == UiSurface.MODULE && anchor.contains(host.mouseX, host.mouseY)
        val overPrevious = previous?.body?.contains(host.mouseX, host.mouseY) == true &&
            (surface == null || surface.z <= UiSurface.MODULE_HOVER.z)
        if (!overStrip && !overPrevious) return null
        return InventoryHoverPlacement.fit(anchor, host, axis, lines, controls, capacity())
    }

    fun publish(
        generation: Long, slots: List<ModuleSlotPlacement>, hover: ModuleInventoryHoverArea?, capacity: () -> Int,
        mayRaise: () -> Boolean, geometryChanged: () -> Unit,
    ): Boolean {
        val view = view() ?: return false
        val group = group()?.takeIf { it.generation == generation } ?: return false
        if (slots.size > group.slots.size || slots.size > capacity()) return false
        val previous = state as? Published
        val host = hoverHost()
        // Keep a pinned pane through an invalid preview. It can draw again once it fits.
        if (hover == null && host?.pinnedInstance == instanceId && previous?.hover != null &&
            previous.geometry.matches(view, group)) return false
        val placement = if (hover == null) null else offered?.takeIf {
            it.area == hover && host != null && it.fitsAt(view.contentBounds, host) && mayRaise()
        } ?: return false
        offered = null
        val base = UiRect(0.0, 0.0, view.size.width.toDouble(), view.size.height.toDouble())
        val extra = placement?.localStockBounds
        val cells = linkedMapOf<String, Cell>()
        for (slot in slots) {
            if (slot.key !in group.slots || slot.key in cells) return false
            val rect = UiRect(slot.x.toDouble(), slot.y.toDouble(), 16.0, 16.0)
            val overflow = !base.encloses(rect)
            if (overflow && extra?.encloses(rect) != true || cells.values.any { it.bounds.intersects(rect) }) return false
            cells[slot.key] = Cell(rect, overflow)
        }
        val geometry = Geometry(generation, view.variantId, view.size, cells, placement)
        val moved = previous?.geometry != geometry
        // A native drag must finish on the same real slots.
        if (moved && previous != null && previous.hover != null && previous.geometry.matches(view, group)) {
            val currentHost = host ?: hoverHost()
            if (currentHost?.gesture == true && currentHost.pinnedInstance == null &&
                previous.hover?.fitsAt(view.contentBounds, currentHost) == true) return false
        }
        val stock = Stock(geometry, slots.filter { it.appearance?.standardBackground == true }.mapTo(hashSetOf()) { it.key },
            slots.mapNotNull { slot -> slot.control?.let { slot.key to it.copy(tooltip = it.tooltip.copy()) } }.toMap())
        val next = Published(stock)
        if (moved) previous?.geometry?.cells?.keys?.forEach { group.slots[it]?.decorate(null) }
        state = next
        if (moved) geometryChanged()
        if (state === next) slots.forEach { group.slots.getValue(it.key).decorate(it.appearance) }
        return true
    }

    fun stockChanged() {
        // Do not let a fresh press reach stock under the pane while the provider is between placements.
        state = state?.hover?.let(::ReceiptCover)
        offered = null
    }

    fun retireHover() {
        offered = null
        frameCache = null
        val previous = state as? Published
        if (previous?.hover == null) {
            if (state is ReceiptCover) state = null
            return
        }
        val group = group()
        previous.geometry.cells.forEach { (key, cell) -> if (cell.overflow) group?.slots?.get(key)?.decorate(null) }
        val base = previous.geometry.cells.filterValues { !it.overflow }
        state = Published(Stock(previous.geometry.copy(cells = base, hover = null),
            previous.stock.backgrounds.intersect(base.keys), previous.stock.controls.filterKeys { it in base }))
    }

    fun retire() {
        state = null
        offered = null
        frameCache = null
    }
}

package com.nullsora.latticeui.layout

import com.nullsora.latticeui.api.ModuleTitleDisplay
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class LayoutParticipant(
    val instanceId: String,
    val gridOffset: GridOffset,
    val size: ModuleSize,
    val anchor: LayoutAnchor,
    val minimized: Boolean,
    val titleDisplay: ModuleTitleDisplay,
) {
    val occupiedSize: ModuleSize get() = size.withTitle(titleDisplay)
}

internal data class ResolvedPlacement(
    val instanceId: String,
    val bounds: UiRect,
)

internal data class GeometryResolution(
    val accepted: List<ResolvedPlacement>,
    val collapsedInstanceIds: Set<String>,
) {
    companion object {
        fun empty(): GeometryResolution = GeometryResolution(emptyList(), emptySet())
    }
}

/** Only the viewport limits a window. Other rectangles guide automatic placement, never resolution. */
internal object LayoutGeometry {
    fun bounds(viewportWidth: Int, viewportHeight: Int, participant: LayoutParticipant): UiRect =
        bounds(viewportWidth, viewportHeight, participant.gridOffset, participant.occupiedSize, participant.anchor)

    /** Top/center attach the near edge; bottom attaches the unchanged content bottom. */
    fun withTitleDisplay(participant: LayoutParticipant, display: ModuleTitleDisplay): LayoutParticipant =
        participant.copy(
            titleDisplay = display,
            gridOffset = participant.gridOffset.let {
                if (participant.anchor.verticalFactor == 1.0) it else it.copy(
                    y = it.y + (participant.titleDisplay.occupancyHeight() - display.occupancyHeight()) / GRID_SIZE.toInt(),
                )
            },
        )

    fun bounds(
        viewportWidth: Int,
        viewportHeight: Int,
        gridOffset: GridOffset,
        size: ModuleSize,
        anchor: LayoutAnchor,
    ): UiRect = UiRect(
        left = anchorOriginX(viewportWidth, size, anchor) + gridOffset.x * GRID_SIZE,
        top = anchorOriginY(viewportHeight, size, anchor) + gridOffset.y * GRID_SIZE,
        width = size.width.toDouble(),
        height = size.height.toDouble(),
    )

    fun gridOffsetForTopLeft(
        viewportWidth: Int,
        viewportHeight: Int,
        topLeftX: Double,
        topLeftY: Double,
        size: ModuleSize,
        anchor: LayoutAnchor,
    ): GridOffset = GridOffset(
        x = ((topLeftX - anchorOriginX(viewportWidth, size, anchor)) / GRID_SIZE).roundToInt(),
        y = ((topLeftY - anchorOriginY(viewportHeight, size, anchor)) / GRID_SIZE).roundToInt(),
    )

    fun isFullyInViewport(bounds: UiRect, viewportWidth: Int, viewportHeight: Int): Boolean =
        bounds.left >= 0.0 &&
            bounds.top >= 0.0 &&
            bounds.right <= viewportWidth &&
            bounds.bottom <= viewportHeight

    /** Automatic placement only. Remembered positions bypass the search, including native avoidance. */
    fun findModuleAddition(
        viewportWidth: Int,
        viewportHeight: Int,
        initial: ModulePresentation,
        minimum: ModuleSize,
        step: ModuleSize = ModuleSize(GRID_SIZE.toInt(), GRID_SIZE.toInt()),
        blockers: List<UiRect>,
        protectedRegions: List<UiRect> = emptyList(),
    ): ModulePresentation? {
        val (anchor, initialOffset) = initial.position
        val titleHeight = initial.titleDisplay.occupancyHeight()
        if (minimum.width > viewportWidth || minimum.height + titleHeight > viewportHeight) return null
        val maximum = ModuleSize(
            fitAxis(viewportWidth, initial.size.width, minimum.width, step.width),
            fitAxis(viewportHeight - titleHeight, initial.size.height, minimum.height, step.height),
        )
        fun fits(offset: GridOffset, size: ModuleSize, avoid: List<UiRect>): Boolean {
            val rect = bounds(viewportWidth, viewportHeight, offset, size.withTitle(initial.titleDisplay), anchor)
            return isFullyInViewport(rect, viewportWidth, viewportHeight) && avoid.none(rect::intersects)
        }
        fun place(avoid: List<UiRect>, cascade: Boolean): ModulePresentation? {
            val size = if (avoid.isEmpty() || fits(initialOffset, maximum, avoid)) maximum else
                largestFreeSize(viewportWidth, viewportHeight, initial, minimum, maximum, step, avoid) ?: return null
            val occupied = size.withTitle(initial.titleDisplay)
            val stacked = if (cascade) blockers.asReversed().firstNotNullOfOrNull { previous ->
                gridOffsetForTopLeft(viewportWidth, viewportHeight, previous.left + 2 * GRID_SIZE,
                    previous.top + 2 * GRID_SIZE, occupied, anchor).takeIf { fits(it, size, avoid) }
            } else null
            val offset = stacked ?: initialOffset.takeIf { fits(it, size, avoid) }
                ?: candidateOffsets(viewportWidth, viewportHeight).firstOrNull { fits(it, size, avoid) } ?: return null
            return initial.copy(position = CarriedContainerPosition(anchor, offset), size = size)
        }
        return place(blockers + protectedRegions, cascade = false)
            ?: place(protectedRegions, cascade = true)
            ?: place(emptyList(), cascade = true)
    }

    private fun fitAxis(room: Int, requested: Int, min: Int, increment: Int): Int {
        val limit = minOf(room, requested)
        return if (limit < min) 0 else min + (limit - min) / increment * increment
    }

    private fun largestFreeSize(
        viewportWidth: Int, viewportHeight: Int, initial: ModulePresentation, minimum: ModuleSize,
        maximum: ModuleSize, step: ModuleSize, blockers: List<UiRect>,
    ): ModuleSize? {
        // A tight odd span can have a different center phase. Only the largest fitting size on
        // that axis can need it, so search that one extra row/column separately when resizable.
        val anchor = initial.position.anchor
        val widths = if (minimum.width != maximum.width &&
            tightCenter(viewportWidth, maximum.width, anchor.horizontalFactor)) listOf(maximum.width, minimum.width)
            else listOf(minimum.width)
        val heights = if (minimum.height != maximum.height &&
            tightCenter(viewportHeight, maximum.height + initial.titleDisplay.occupancyHeight(), anchor.verticalFactor))
            listOf(maximum.height, minimum.height) else listOf(minimum.height)
        var best: ModuleSize? = null
        for (width in widths) for (height in heights) {
            val candidate = freeSizeOnGrid(viewportWidth, viewportHeight, initial, ModuleSize(width, height),
                step, blockers) ?: continue
            if (candidate == maximum) return candidate
            if (best == null || closerFootprint(initial.size, candidate, best)) best = candidate
        }
        return best
    }

    private fun freeSizeOnGrid(
        viewportWidth: Int, viewportHeight: Int, initial: ModulePresentation, minimum: ModuleSize,
        step: ModuleSize, blockers: List<UiRect>,
    ): ModuleSize? {
        val minOccupancy = minimum.withTitle(initial.titleDisplay)
        val phase = bounds(viewportWidth, viewportHeight, GridOffset(0, 0), minOccupancy, initial.position.anchor)
        val grid = GRID_SIZE.toInt()
        val horizontal = GridAxis(phase.left, viewportWidth)
        val vertical = GridAxis(phase.top, viewportHeight)
        if (horizontal.cells < minOccupancy.width / grid || vertical.cells < minOccupancy.height / grid) return null
        val columns = horizontal.tracks
        val rows = vertical.tracks

        // Inner grid lines are separate tracks: a rectangle can touch an obstacle at its outer
        // edge, but cannot cross one whose positive width/height rounded down to a line.
        val freeHeight = IntArray(columns)
        val occupiedDelta = IntArray(columns + 1)
        val blocked = blockers.mapNotNull { rect ->
            val x = horizontal.blocked(rect.left, rect.right)
            val y = vertical.blocked(rect.top, rect.bottom)
            if (x.isEmpty() || y.isEmpty()) null else GridBlock(x, y)
        }
        val stack = IntArray(columns)
        var best: ModuleSize? = null
        for (y in 0 until rows) {
            occupiedDelta.fill(0)
            for (block in blocked) {
                if (y in block.rows) {
                    occupiedDelta[block.columns.first]++
                    occupiedDelta[block.columns.last + 1]--
                }
            }
            var occupied = 0
            for (x in 0 until columns) {
                occupied += occupiedDelta[x]
                freeHeight[x] = if (occupied == 0) freeHeight[x] + 1 else 0
            }

            // A rising stack visits maximal free spans ending at this row in linear time.
            // A smaller rectangle inside a span cannot beat its largest aligned footprint.
            var count = 0
            for (x in 0..columns) {
                val height = if (x < columns) freeHeight[x] else 0
                while (count > 0 && height < freeHeight[stack[count - 1]]) {
                    val spanHeight = freeHeight[stack[--count]]
                    val spanLeft = if (count == 0) 0 else stack[count - 1] + 1
                    val widthUnits = completeCells(spanLeft, x)
                    val heightUnits = completeCells(y + 1 - spanHeight, y + 1)
                    val w = fitAxis(widthUnits * grid, initial.size.width, minimum.width, step.width)
                    val h = fitAxis(heightUnits * grid - initial.titleDisplay.occupancyHeight(),
                        initial.size.height, minimum.height, step.height)
                    if (w == 0 || h == 0) continue
                    val candidate = ModuleSize(w, h)
                    if (best == null || closerFootprint(initial.size, candidate, best)) best = candidate
                }
                if (x < columns) stack[count++] = x
            }
            if (best == initial.size) break
        }
        return best
    }

    private data class GridBlock(val columns: IntRange, val rows: IntRange)

    /** Even tracks are cells; odd tracks are their intervening grid lines. */
    private class GridAxis(origin: Double, extent: Int) {
        private val start = origin.mod(GRID_SIZE)
        val cells = ((extent - start) / GRID_SIZE).toInt()
        val tracks = cells * 2 - 1

        fun blocked(low: Double, high: Double): IntRange {
            val first = findTrack { track ->
                val end = start + (track / 2 + 1) * GRID_SIZE
                end > low || end == low && track % 2 == 1
            }
            val after = findTrack { track ->
                val beginning = start + ((track + 1) / 2) * GRID_SIZE
                beginning > high || beginning == high && track % 2 == 0
            }
            return first until after
        }

        private inline fun findTrack(match: (Int) -> Boolean): Int {
            var low = 0
            var high = tracks
            while (low < high) {
                val mid = low + (high - low) / 2
                if (match(mid)) high = mid else low = mid + 1
            }
            return low
        }
    }

    private fun completeCells(start: Int, end: Int) = (end + 1) / 2 - (start + 1) / 2

    private fun closerFootprint(initial: ModuleSize, candidate: ModuleSize, best: ModuleSize): Boolean {
        fun shrink(size: ModuleSize) = initial.width - size.width + initial.height - size.height
        fun smallerLoss(size: ModuleSize) = minOf(initial.width - size.width, initial.height - size.height)
        val reduction = shrink(candidate).compareTo(shrink(best))
        if (reduction != 0) return reduction < 0
        val retainedSide = smallerLoss(candidate).compareTo(smallerLoss(best))
        return if (retainedSide != 0) retainedSide < 0 else candidate.width > best.width
    }

    fun isPlacementValid(
        viewportWidth: Int,
        viewportHeight: Int,
        candidate: LayoutParticipant,
    ): Boolean = isFullyInViewport(bounds(viewportWidth, viewportHeight, candidate), viewportWidth, viewportHeight)

    fun resolve(
        viewportWidth: Int,
        viewportHeight: Int,
        participants: List<LayoutParticipant>,
    ): GeometryResolution {
        val accepted = mutableListOf<ResolvedPlacement>()
        val collapsed = mutableSetOf<String>()
        participants.forEach { participant ->
            if (!participant.minimized) {
                val offset = nearestFreeOffset(viewportWidth, viewportHeight, participant)
                if (offset == null) {
                    collapsed += participant.instanceId
                } else {
                    accepted += ResolvedPlacement(participant.instanceId,
                        bounds(viewportWidth, viewportHeight, offset, participant.occupiedSize, participant.anchor))
                }
            }
        }
        return GeometryResolution(accepted, collapsed)
    }

    /** Clamp in grid units, not pixels. Never write this temporary offset back to the instance. */
    fun nearestFreeOffset(
        viewportWidth: Int,
        viewportHeight: Int,
        target: LayoutParticipant,
    ): GridOffset? {
        val origin = bounds(viewportWidth, viewportHeight, GridOffset(0, 0), target.occupiedSize, target.anchor)
        val columns = ceil(-origin.left / GRID_SIZE).toInt()..floor((viewportWidth - origin.right) / GRID_SIZE).toInt()
        val rows = ceil(-origin.top / GRID_SIZE).toInt()..floor((viewportHeight - origin.bottom) / GRID_SIZE).toInt()
        if (columns.isEmpty() || rows.isEmpty()) return null
        val saved = target.gridOffset
        return if (saved.x in columns && saved.y in rows) saved
            else GridOffset(saved.x.coerceIn(columns), saved.y.coerceIn(rows))
    }

    fun candidateOffsets(viewportWidth: Int, viewportHeight: Int): Sequence<GridOffset> = sequence {
        val maximumRadius = maxOf(
            ceil(viewportWidth / GRID_SIZE).toInt(),
            ceil(viewportHeight / GRID_SIZE).toInt(),
        ) + 2
        for (radius in 0..maximumRadius) {
            yieldAll(candidatesAtRadius(radius))
        }
    }

    // With less than one cell to spare an odd span can straddle the center but cannot start on
    // its normal grid (e.g. a permanent title makes a 54px window exactly 63px high). Shift the
    // phase by half a cell only in this case. Snapping, previews and resolution share this origin.
    private fun tightCenter(extent: Int, span: Int, factor: Double): Boolean =
        factor == 0.5 && span / GRID_SIZE.toInt() % 2 == 1 && extent - span in 0 until GRID_SIZE.toInt()

    private fun origin(extent: Int, span: Int, factor: Double): Double = when {
        factor == 1.0 -> extent.toDouble() - span
        tightCenter(extent, span, factor) -> (extent - GRID_SIZE) / 2
        else -> extent * factor
    }

    private fun anchorOriginX(viewportWidth: Int, size: ModuleSize, anchor: LayoutAnchor): Double =
        origin(viewportWidth, size.width, anchor.horizontalFactor)

    private fun anchorOriginY(viewportHeight: Int, size: ModuleSize, anchor: LayoutAnchor): Double =
        origin(viewportHeight, size.height, anchor.verticalFactor)

    private fun candidatesAtRadius(radius: Int): List<GridOffset> {
        if (radius == 0) {
            return listOf(GridOffset(0, 0))
        }

        val candidates = linkedSetOf(
            GridOffset(0, -radius),
            GridOffset(radius, 0),
            GridOffset(0, radius),
            GridOffset(-radius, 0),
        )
        for (coordinate in -radius..radius) {
            candidates += GridOffset(coordinate, -radius)
            candidates += GridOffset(coordinate, radius)
            candidates += GridOffset(-radius, coordinate)
            candidates += GridOffset(radius, coordinate)
        }
        return candidates.toList()
    }
}

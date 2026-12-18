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
    fun isAccepted(instanceId: String): Boolean = accepted.any { it.instanceId == instanceId }

    companion object {
        fun empty(): GeometryResolution = GeometryResolution(emptyList(), emptySet())
    }
}

/** Shared anchor, grid, viewport, and stable-collapse calculations for a layout session. */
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

    /** Find the best new footprint without displacing an expanded module or crossing protection.
     * New instances resolve last, so passing these blockers also guarantees stable resolution. */
    fun findModuleAddition(
        viewportWidth: Int,
        viewportHeight: Int,
        initial: ModulePresentation,
        minimum: ModuleSize,
        step: ModuleSize = ModuleSize(GRID_SIZE.toInt(), GRID_SIZE.toInt()),
        blockers: List<UiRect>,
    ): ModulePresentation? {
        val (anchor, initialOffset) = initial.position
        fun fits(offset: GridOffset, size: ModuleSize): Boolean {
            val rect = bounds(viewportWidth, viewportHeight, offset, size.withTitle(initial.titleDisplay), anchor)
            return isFullyInViewport(rect, viewportWidth, viewportHeight) && blockers.none(rect::intersects)
        }
        if (fits(initialOffset, initial.size)) return initial

        val minOccupancy = minimum.withTitle(initial.titleDisplay)
        val phase = bounds(viewportWidth, viewportHeight, GridOffset(0, 0), minOccupancy, anchor)
        val grid = GRID_SIZE.toInt()
        val horizontal = GridAxis(phase.left, viewportWidth)
        val vertical = GridAxis(phase.top, viewportHeight)
        if (horizontal.cells < minOccupancy.width / grid || vertical.cells < minOccupancy.height / grid) return null
        val columns = horizontal.tracks
        val rows = vertical.tracks

        // Every supported size uses the same grid phase (including right/bottom anchors).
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
        fun fitAxis(room: Int, requested: Int, min: Int, increment: Int): Int {
            val limit = minOf(room, requested)
            return if (limit < min) 0 else min + (limit - min) / increment * increment
        }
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
        val size = best ?: return null
        // Size wins before location; then retain the configured position / stable grid order.
        val offset = initialOffset.takeIf { fits(it, size) }
            ?: candidateOffsets(viewportWidth, viewportHeight).firstOrNull { fits(it, size) } ?: return null
        return initial.copy(position = CarriedContainerPosition(anchor, offset), size = size)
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
        blockers: List<ResolvedPlacement>,
        protectedRegions: List<UiRect> = emptyList(),
    ): Boolean {
        val candidateBounds = bounds(viewportWidth, viewportHeight, candidate)
        return isFullyInViewport(candidateBounds, viewportWidth, viewportHeight) &&
            protectedRegions.none { it.intersects(candidateBounds) } &&
            blockers.none { candidateBounds.intersects(it.bounds) }
    }

    fun resolve(
        viewportWidth: Int,
        viewportHeight: Int,
        participants: List<LayoutParticipant>,
        protectedRegions: List<UiRect> = emptyList(),
    ): GeometryResolution {
        val accepted = mutableListOf<ResolvedPlacement>()
        val collapsed = mutableSetOf<String>()
        participants.forEach { participant ->
            if (!participant.minimized) {
                val bounds = bounds(viewportWidth, viewportHeight, participant)
                if (isFullyInViewport(bounds, viewportWidth, viewportHeight) &&
                    protectedRegions.none { it.intersects(bounds) } && accepted.none { it.bounds.intersects(bounds) }) {
                    accepted += ResolvedPlacement(participant.instanceId, bounds)
                } else {
                    collapsed += participant.instanceId
                }
            }
        }
        return GeometryResolution(accepted, collapsed)
    }

    fun isStablePlacement(
        viewportWidth: Int,
        viewportHeight: Int,
        candidate: LayoutParticipant,
        blockers: List<ResolvedPlacement>,
        currentResolution: GeometryResolution,
        prospectiveParticipants: List<LayoutParticipant>,
        requireCandidateAccepted: Boolean,
        protectedRegions: List<UiRect> = emptyList(),
    ): Boolean {
        if (!isPlacementValid(viewportWidth, viewportHeight, candidate, blockers, protectedRegions)) {
            return false
        }

        val prospective = resolve(viewportWidth, viewportHeight, prospectiveParticipants, protectedRegions)
        return preservesAccepted(currentResolution, prospective) &&
            (!requireCandidateAccepted || prospective.isAccepted(candidate.instanceId))
    }

    fun preservesAccepted(
        currentResolution: GeometryResolution,
        prospectiveResolution: GeometryResolution,
        excludedInstanceId: String? = null,
    ): Boolean = currentResolution.accepted
        .asSequence()
        .map(ResolvedPlacement::instanceId)
        .filter { it != excludedInstanceId }
        .all(prospectiveResolution::isAccepted)

    /** A saved offset can be arbitrarily far offscreen after a resize. Search only the finite
     * in-viewport grid, ranked by squared distance to that offset, then top to bottom, left to right.
     * A previously absent participant cannot change resolution if it misses all expanded blockers. */
    fun nearestFreeOffset(
        viewportWidth: Int,
        viewportHeight: Int,
        target: LayoutParticipant,
        blockers: List<ResolvedPlacement>,
        protectedRegions: List<UiRect>,
    ): GridOffset? {
        val origin = bounds(viewportWidth, viewportHeight, GridOffset(0, 0), target.occupiedSize, target.anchor)
        val columns = ceil(-origin.left / GRID_SIZE).toInt()..floor((viewportWidth - origin.right) / GRID_SIZE).toInt()
        val rows = ceil(-origin.top / GRID_SIZE).toInt()..floor((viewportHeight - origin.bottom) / GRID_SIZE).toInt()
        if (columns.isEmpty() || rows.isEmpty()) return null
        val saved = target.gridOffset
        var best: GridOffset? = null
        var bestDistance = Long.MAX_VALUE
        for (y in rows) {
            // Omit the constant saved.x² + saved.y² to avoid overflow at extreme saved offsets.
            val vertical = y * (y - 2L * saved.y)
            for (x in columns) {
                val distance = vertical + x * (x - 2L * saved.x)
                if (distance >= bestDistance) continue
                val rect = origin.translated(x * GRID_SIZE, y * GRID_SIZE)
                if (protectedRegions.any(rect::intersects) || blockers.any { rect.intersects(it.bounds) }) continue
                bestDistance = distance
                best = GridOffset(x, y)
            }
        }
        return best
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

    // Left/center screen anchors attach the module's left/top edge; right/bottom attach its far edge.
    // Thus odd and even grid spans share the same origin phase at any one screen anchor.
    private fun anchorOriginX(viewportWidth: Int, size: ModuleSize, anchor: LayoutAnchor): Double =
        viewportWidth * anchor.horizontalFactor - (if (anchor.horizontalFactor == 1.0) size.width.toDouble() else 0.0)

    private fun anchorOriginY(viewportHeight: Int, size: ModuleSize, anchor: LayoutAnchor): Double =
        viewportHeight * anchor.verticalFactor - (if (anchor.verticalFactor == 1.0) size.height.toDouble() else 0.0)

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

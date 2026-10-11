package com.nullsora.latticeui.layout

import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class LayoutParticipant(
    val instanceId: String,
    val gridOffset: GridOffset,
    val size: ModuleSize,
    val anchor: LayoutAnchor,
    val hidden: Boolean,
)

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

    fun isPlacementValid(
        viewportWidth: Int,
        viewportHeight: Int,
        candidate: LayoutParticipant,
        blockers: List<ResolvedPlacement>,
        protectedRegions: List<UiRect> = emptyList(),
    ): Boolean {
        val candidateBounds = bounds(
            viewportWidth,
            viewportHeight,
            candidate.gridOffset,
            candidate.size,
            candidate.anchor,
        )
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
            if (!participant.hidden) {
                val bounds = bounds(
                    viewportWidth,
                    viewportHeight,
                    participant.gridOffset,
                    participant.size,
                    participant.anchor,
                )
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

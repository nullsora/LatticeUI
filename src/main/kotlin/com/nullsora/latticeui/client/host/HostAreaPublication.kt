package com.nullsora.latticeui.client.host
import com.nullsora.latticeui.client.diagnostics.UiMeasurementStage
import com.nullsora.latticeui.client.diagnostics.UiPerformanceMeasurement

import com.nullsora.latticeui.api.client.HostGeometryPublisher
import com.nullsora.latticeui.api.client.HostGuiRect
import com.nullsora.latticeui.client.rendering.HostAreaProjection
import com.nullsora.latticeui.client.rendering.ModuleDrawingPlan
import com.nullsora.latticeui.client.rendering.ModuleAppearanceSnapshot
import com.nullsora.latticeui.client.rendering.ModuleAppearances
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.UiRect

/** Caches committed exclusion geometry per screen. Rendering and input keep their live preview. */
internal class HostAreaPublication(
    private val publisher: HostGeometryPublisher,
    private val performance: UiPerformanceMeasurement,
    private val appearances: () -> ModuleAppearanceSnapshot = { ModuleAppearances.snapshot },
) : AutoCloseable {
    private val ownerThread = Thread.currentThread()
    // Only fields consumed by the projection/drawing plan belong in the key. Preview offsets,
    // validity, offscreen flags, settings and the layout calculation counter are not geometry.
    private data class ModuleGeometry(val id: String, val type: ModuleType, val variant: String?,
        val bounds: UiRect?, val visible: Boolean, val collapsed: Boolean)
    private data class Projection(val width: Int, val height: Int, val modules: List<ModuleGeometry>,
        val surfaces: List<UiRect>, val controls: UiRect?, val modulesVisible: Boolean,
        val appearanceRevision: Long, val protectedRegions: List<UiRect>)
    private var previous: Projection? = null
    private var previousModules: List<ModuleGeometry>? = null
    private var drawingPlan: ModuleDrawingPlan? = null
    private var areas: List<HostGuiRect>? = null
    private var closed = false

    fun publish(width: Int, height: Int, modules: List<ModuleView>, surfaces: List<UiRect>,
        controls: UiRect?, modulesVisible: Boolean = true, protectedRegions: List<UiRect> = emptyList()) {
        if (closed || Thread.currentThread() !== ownerThread) return
        performance.measure(UiMeasurementStage.GEOMETRY_PUBLISH) {
            val geometry = modules.map { module -> ModuleGeometry(module.instanceId, module.type, module.variantId,
                if (module.isDragging) module.committedBounds else module.displayBounds, module.isVisible, module.isTemporarilyCollapsed) }
            // Native widget bounds can still describe the final preview until their next rebuild.
            // A visible module is authoritative; the supplied control is only the host's fallback.
            val controlModule = modules.firstOrNull { modulesVisible && it.type == ModuleType.INVENTORY_CONTROLS }
            val committedControls = when {
                controlModule == null -> controls
                controlModule.isDragging -> controlModule.committedBounds
                else -> controlModule.displayBounds
            }
            val appearance = appearances()
            val next = Projection(width, height, geometry, surfaces.toList(), committedControls, modulesVisible,
                appearance.revision, protectedRegions.toList())
            if (previous == next) {
                recordGeometry()
                return@measure
            }
            val committed = modules.map { module ->
                if (module.isDragging) module.copy(displayBounds = module.committedBounds, isDragging = false,
                    isDragPreviewValid = true, dragPreviewOffset = null) else module
            }
            val plan = if (previousModules == geometry && previous?.appearanceRevision == appearance.revision &&
                previous?.protectedRegions == protectedRegions) requireNotNull(drawingPlan) else
                performance.measure(UiMeasurementStage.DRAWING_PLAN_BUILD) { ModuleDrawingPlan.create(committed, appearance, protectedRegions) }
            val projected = performance.measure(UiMeasurementStage.GEOMETRY_PROJECT) {
                HostAreaProjection.project(width, height, committed, plan, surfaces, committedControls, modulesVisible)
            }
            if (areas != projected) {
                publisher.publish(projected)
                performance.geometryChanged()
            }
            previous = next
            previousModules = geometry
            drawingPlan = plan
            areas = projected
            recordGeometry()
        }
    }

    private fun recordGeometry() {
        val plan = drawingPlan ?: return
        performance.recordGeometry(areas?.size ?: 0, plan.committedQuads.size + plan.controls.size + plan.preview.size)
    }

    override fun close() {
        if (closed) return
        closed = true
        previous = null; previousModules = null; drawingPlan = null; areas = null
        publisher.close()
    }
}

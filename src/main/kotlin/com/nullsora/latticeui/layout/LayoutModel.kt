package com.nullsora.latticeui.layout

import com.nullsora.latticeui.api.ModuleSettings
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.shared.catalog.ModuleType

/** One layout-grid unit, expressed in GUI logical pixels. */
const val GRID_SIZE = 9.0

const val MODULE_TITLE_HEIGHT = 9

internal const val MAX_LAYOUT_MODULES = 1024

enum class LayoutMode {
    USE,
    EDIT,
}

enum class LayoutAnchor(
    val horizontalFactor: Double,
    val verticalFactor: Double,
) {
    TOP_LEFT(0.0, 0.0),
    TOP_CENTER(0.5, 0.0),
    TOP_RIGHT(1.0, 0.0),
    CENTER_LEFT(0.0, 0.5),
    CENTER(0.5, 0.5),
    CENTER_RIGHT(1.0, 0.5),
    BOTTOM_LEFT(0.0, 1.0),
    BOTTOM_CENTER(0.5, 1.0),
    BOTTOM_RIGHT(1.0, 1.0),
    ;

    val translationKey: String
        get() = "screen.latticeui.anchor.${name.lowercase()}"
}

/** A GUI-space rectangle whose right and bottom edges are exclusive. */
data class UiRect(
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
) {
    val right: Double
        get() = left + width

    val bottom: Double
        get() = top + height

    fun contains(x: Double, y: Double): Boolean = x >= left && x < right && y >= top && y < bottom

    fun intersects(other: UiRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    fun translated(x: Double, y: Double): UiRect = copy(left = left + x, top = top + y)
}

/** A saved displacement from a module's screen anchor, measured in layout-grid units. */
data class GridOffset(
    val x: Int,
    val y: Int,
)

/** Grid-line origin and the separate screen-anchor marker used while editing. */
data class EditGridGuide(
    val originX: Double,
    val originY: Double,
    val anchorX: Double,
    val anchorY: Double,
)

data class ModuleSize(
    val width: Int,
    val height: Int,
)

/** Independent ranks: activation must never reorder the taskbar. Gaps reserve late restores. */
data class WindowOrder(val stack: Long, val taskbar: Long, val alwaysOnTop: Boolean = false)

internal fun ModuleTitleDisplay.occupancyHeight(): Int = if (this == ModuleTitleDisplay.ALWAYS) MODULE_TITLE_HEIGHT else 0

internal fun ModuleSize.withTitle(titleDisplay: ModuleTitleDisplay): ModuleSize =
    copy(height = height + titleDisplay.occupancyHeight())

/**
 * Committed-resolution work (calculationCount/totalNanos/lastNanos) is separate from edit-intent
 * placement validation and searching (placementEvaluationCount/placementEvaluationNanos).
 * Each search counts once, including all candidate checks; render-frame view reads count neither.
 * Counters include unmeasured work. Cumulative times are null until first collected and retain
 * only collected work; lastNanos is null when the latest resolution was unmeasured.
 */
data class LayoutMetrics(
    val calculationCount: Long,
    val totalNanos: Long?,
    val lastNanos: Long?,
    val placementEvaluationCount: Long = 0L,
    val placementEvaluationNanos: Long? = null,
)

/** The resolved session view consumed by rendering, hit testing, and module management. */
data class ModuleView(
    val instanceId: String,
    val instanceNumber: Int,
    val type: ModuleType,
    val gridOffset: GridOffset,
    /** Content dimensions only, never including the title. */
    val size: ModuleSize,
    val anchor: LayoutAnchor,
    /** Not minimized; space conflicts may still prevent expansion. */
    val isVisible: Boolean,
    val isOffscreen: Boolean,
    val isTemporarilyCollapsed: Boolean,
    /** Current occupied rectangle, including a permanent title but not hover-only decoration. */
    val displayBounds: UiRect?,
    val isDragging: Boolean,
    val isDragPreviewValid: Boolean,
    val dragPreviewOffset: GridOffset?,
    val variantId: String? = null,
    /** Committed footprint retained while a drag preview moves elsewhere. */
    val committedBounds: UiRect? = displayBounds,
    val settings: ModuleSettings = type.definition.settings.defaults,
    val settingsRevision: Long = 0,
    val titleDisplay: ModuleTitleDisplay = type.defaultTitleDisplay,
    /** Local minimization sequence, independent of taskbar position. */
    val minimizedOrder: Long = 0,
    val alwaysOnTop: Boolean = false,
) {
    val isMinimized: Boolean get() = !isVisible
    val contentBounds: UiRect? get() = displayBounds?.withoutTitle()
    val committedContentBounds: UiRect? get() = committedBounds?.withoutTitle()

    private fun UiRect.withoutTitle(): UiRect {
        val titleHeight = titleDisplay.occupancyHeight()
        return copy(top = top + titleHeight, height = height - titleHeight)
    }
}

package com.nullsora.latticeui.protection
import com.nullsora.latticeui.layout.UiRect

import java.util.UUID

/** Concrete runtime classes, not a title, block instance, dimension, or path. */
data class ScreenProtectionKey(val screenClass: String, val menuClass: String) {
    init {
        require(listOf(screenClass, menuClass).all { it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl) })
    }
}

enum class ScreenProtectionSource { AUTOMATIC, MANUAL }

enum class ScreenProtectionWarning {
    NO_SCOPE, READ_ONLY, INVALID_DATA, EXTERNAL_CHANGE, SAVE_FAILED, INVALID_EDIT,
}

data class ScreenProtectionRegion(
    val id: String,
    val source: ScreenProtectionSource,
    val relativeBounds: UiRect?,
    val bounds: UiRect?,
    val deleted: Boolean,
    val active: Boolean,
    val modified: Boolean,
)

internal data class ScreenProtectionEdit(val source: ScreenProtectionSource, val bounds: UiRect?)
internal data class ScreenProtectionData(
    val enabled: Boolean = true,
    val edits: Map<String, ScreenProtectionEdit> = emptyMap(),
)

/** Separate caps for stored edits and live automatic regions; at most 256 effective rectangles. */
internal object ScreenProtectionLimits {
    const val MAX_REGIONS = 128
    private val id = Regex("[a-z0-9_.:-]{1,128}")
    fun validId(value: String): Boolean = value.matches(id)
    fun validRect(rect: UiRect): Boolean = rect.left.isFinite() && rect.top.isFinite() &&
        rect.left in -1_000_000.0..1_000_000.0 && rect.top in -1_000_000.0..1_000_000.0 &&
        rect.width > 0.0 && rect.width <= 4096.0 && rect.height > 0.0 && rect.height <= 4096.0 &&
        rect.right.isFinite() && rect.bottom.isFinite()
}

/** Settings and geometry only: never owns a layout, inventory, or access authorization. */
class ScreenProtectionSession internal constructor(
    private var data: ScreenProtectionData,
    writable: Boolean,
    warning: ScreenProtectionWarning?,
    private val save: (ScreenProtectionData) -> ScreenProtectionWarning?,
) {
    var writable: Boolean = writable
        private set
    var warning: ScreenProtectionWarning? = warning
        private set
    val enabled: Boolean get() = data.enabled
    private var body: UiRect? = null
    private var automatic: Map<String, UiRect> = emptyMap()
    val bodyBounds: UiRect? get() = body
    var geometryRevision: Long = 0L
        private set

    /** Absolute GUI pixels in, relative-to-body logical pixels out. No filesystem work here. */
    fun updateGeometry(body: UiRect, automatic: Map<String, UiRect>) {
        require(ScreenProtectionLimits.validRect(body))
        require(automatic.size <= ScreenProtectionLimits.MAX_REGIONS && automatic.all { (id, bounds) ->
            ScreenProtectionLimits.validId(id) && !id.startsWith("manual:") && ScreenProtectionLimits.validRect(bounds) &&
                ScreenProtectionLimits.validRect(bounds.translated(-body.left, -body.top))
        })
        require(automatic["body"] == null || automatic["body"] == body)
        val copy = automatic.toMap() + ("body" to body)
        require(copy.size <= ScreenProtectionLimits.MAX_REGIONS)
        if (this.body == body && this.automatic == copy) return
        this.body = body
        this.automatic = copy
        geometryRevision++
    }

    val regions: List<ScreenProtectionRegion>
        get() {
            val origin = body ?: return emptyList()
            return (automatic.keys + data.edits.keys).map { id ->
                val edit = data.edits[id]
                val source = edit?.source ?: ScreenProtectionSource.AUTOMATIC
                val relative = if (edit != null) edit.bounds else automatic[id]?.translated(-origin.left, -origin.top)
                val active = source == ScreenProtectionSource.MANUAL || id in automatic
                ScreenProtectionRegion(id, source, relative, relative?.translated(origin.left, origin.top),
                    edit != null && relative == null, active, edit != null)
            }
        }

    val effectiveRegions: List<UiRect>
        get() = if (enabled) regions.filter { it.active && !it.deleted }.mapNotNull { it.bounds } else emptyList()

    /** Returns a stable ID only after the edit is saved. A failed save leaves live settings intact. */
    fun add(relativeBounds: UiRect): String? {
        val id = "manual:${UUID.randomUUID()}"
        return if (commit(data.copy(edits = data.edits + (id to ScreenProtectionEdit(ScreenProtectionSource.MANUAL, relativeBounds))))) id else null
    }

    fun setEnabled(enabled: Boolean): Boolean = commit(data.copy(enabled = enabled))

    fun update(id: String, relativeBounds: UiRect): Boolean {
        val region = regions.firstOrNull { it.id == id } ?: return false
        return commit(data.copy(edits = data.edits + (id to ScreenProtectionEdit(region.source, relativeBounds))))
    }

    fun remove(id: String): Boolean {
        val region = regions.firstOrNull { it.id == id } ?: return false
        val edits = if (region.source == ScreenProtectionSource.AUTOMATIC) {
            data.edits + (id to ScreenProtectionEdit(region.source, null))
        } else data.edits - id
        return commit(data.copy(edits = edits))
    }

    /** Only protection edits are reset; the explicit enabled flag is retained. */
    fun restoreDefaults(): Boolean = commit(data.copy(edits = emptyMap()))

    private fun commit(next: ScreenProtectionData): Boolean {
        if (!writable || next == data) return false
        if (next.edits.size > ScreenProtectionLimits.MAX_REGIONS || next.edits.values.any {
            it.bounds != null && !ScreenProtectionLimits.validRect(it.bounds)
        }) {
            warning = ScreenProtectionWarning.INVALID_EDIT
            return false
        }
        val failure = save(next)
        if (failure != null) {
            warning = failure
            if (failure != ScreenProtectionWarning.SAVE_FAILED) writable = false
            return false
        }
        data = next
        warning = null
        return true
    }
}

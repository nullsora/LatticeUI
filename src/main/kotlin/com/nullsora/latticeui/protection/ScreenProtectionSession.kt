package com.nullsora.latticeui.protection

import com.nullsora.latticeui.layout.UiRect

/** Concrete runtime classes, not a title, block instance, dimension, or path. */
data class ScreenProtectionKey(val screenClass: String, val menuClass: String) {
    init {
        require(listOf(screenClass, menuClass).all { it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl) })
    }
}

enum class ScreenProtectionWarning { NO_SCOPE, READ_ONLY, INVALID_DATA, EXTERNAL_CHANGE, SAVE_FAILED }

internal object ScreenProtectionLimits {
    const val MAX_REGIONS = 128
    fun validRect(rect: UiRect): Boolean = rect.left.isFinite() && rect.top.isFinite() &&
        rect.left in -1_000_000.0..1_000_000.0 && rect.top in -1_000_000.0..1_000_000.0 &&
        rect.width > 0.0 && rect.width <= 4096.0 && rect.height > 0.0 && rect.height <= 4096.0 &&
        rect.right.isFinite() && rect.bottom.isFinite()
}

/** The per-screen switch is persistent. Native placement hints are live, never user edits. */
class ScreenProtectionSession internal constructor(
    enabled: Boolean,
    warning: ScreenProtectionWarning?,
    private val save: (Boolean) -> ScreenProtectionWarning?,
) {
    var enabled = enabled
        private set
    var warning = warning
        private set
    val writable get() = warning == null || warning == ScreenProtectionWarning.SAVE_FAILED
    private var automatic = emptyList<UiRect>()
    val effectiveRegions: List<UiRect> get() = if (enabled) automatic else emptyList()

    /** Replace the entire snapshot, dropping the recipe book and its tabs when hidden. */
    fun updateGeometry(body: UiRect, automatic: Map<String, UiRect>) {
        require(ScreenProtectionLimits.validRect(body))
        require(automatic["body"] == null || automatic["body"] == body)
        require(automatic.size + (if ("body" in automatic) 0 else 1) <= ScreenProtectionLimits.MAX_REGIONS)
        require(automatic.values.all(ScreenProtectionLimits::validRect))
        this.automatic = (automatic + ("body" to body)).values.toList()
    }

    fun setEnabled(enabled: Boolean): Boolean {
        if (!writable || enabled == this.enabled) return false
        warning = save(enabled)
        if (warning != null) return false
        this.enabled = enabled
        return true
    }
}

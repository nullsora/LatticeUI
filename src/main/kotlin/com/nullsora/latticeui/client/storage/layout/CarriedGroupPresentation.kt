package com.nullsora.latticeui.client.storage.layout

import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.menu.NativeMenuAccess

internal const val MAX_CARRIED_TAB_PAGES = 5

/** Local organization only. Direct source indices match a fresh catalog, never grant access. */
internal data class CarriedGroupPresentation(
    val sources: List<Int>,
    val selectedSource: Int,
    val presentation: CarriedContainerPresentation,
) {
    constructor(source: Int, presentation: CarriedContainerPresentation) : this(listOf(source), source, presentation)

    fun validMembers(): Boolean = sources.size in 1..MAX_CARRIED_TAB_PAGES &&
        sources.all { it in 0 until NativeMenuAccess.SOURCE_SLOT_COUNT } &&
        sources.distinct().size == sources.size && selectedSource in sources &&
        (sources.size == 1 || presentation.type == ModuleType.CARRIED_SHULKER && presentation.variantId == "titled")

    fun retaining(keep: (Int) -> Boolean): CarriedGroupPresentation? {
        val kept = sources.filter(keep)
        if (kept.isEmpty()) return null
        if (kept == sources) return this
        val index = sources.indexOf(selectedSource)
        val neighbor = sources.drop(index).firstOrNull { it in kept } ?: kept.last()
        return copy(sources = kept, selectedSource = neighbor)
    }
}

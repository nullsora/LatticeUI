package com.nullsora.latticeui.client.storage.layout

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.catalog.ModuleType

internal const val MAX_CARRIED_TAB_PAGES = 5

/** Local organization only. Source addresses match a fresh catalog, never grant access. */
internal data class CarriedGroupPresentation(
    val sources: List<SourceAddress>,
    val selectedSource: SourceAddress,
    val presentation: CarriedContainerPresentation,
) {
    constructor(source: SourceAddress, presentation: CarriedContainerPresentation) : this(listOf(source), source, presentation)

    fun validMembers(): Boolean = validShape() && sources.all(CarriedLocations::isKnown)

    fun validShape(): Boolean = sources.size in 1..MAX_CARRIED_TAB_PAGES &&
        sources.distinct().size == sources.size && selectedSource in sources &&
        (sources.size == 1 || presentation.type == ModuleType.CARRIED_SHULKER &&
            presentation.titleDisplay == ModuleTitleDisplay.ALWAYS)

    fun retaining(keep: (SourceAddress) -> Boolean): CarriedGroupPresentation? {
        val kept = sources.filter(keep)
        if (kept.isEmpty()) return null
        if (kept == sources) return this
        val index = sources.indexOf(selectedSource)
        val neighbor = sources.drop(index).firstOrNull { it in kept } ?: kept.last()
        return copy(sources = kept, selectedSource = neighbor)
    }
}

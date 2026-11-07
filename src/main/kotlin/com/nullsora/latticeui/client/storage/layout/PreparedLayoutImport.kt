package com.nullsora.latticeui.client.storage.layout
import com.nullsora.latticeui.layout.SavedModule

/** Validated import data, not an active session or an inventory authorization. */
internal sealed interface PreparedLayoutImport {
    data class Ready(val modules: List<SavedModule>, val nextNumber: Int?, val ignoredCount: Int,
        val ignoredTypeIds: List<String>) : PreparedLayoutImport
    data class Failed(val reason: LayoutTransferFailure) : PreparedLayoutImport
}

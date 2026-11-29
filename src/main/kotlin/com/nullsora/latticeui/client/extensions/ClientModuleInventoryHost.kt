package com.nullsora.latticeui.client.extensions

import com.nullsora.latticeui.api.client.inventory.ModuleInventoryStatus
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlots

/** Bound to one host action session. The runtime supplies only the current expanded owners. */
internal interface ClientModuleInventoryHost {
    fun synchronize(expanded: Map<String, Any>)
    fun group(type: String, owner: Any): ClientDynamicSlots.Group?
    fun status(type: String, owner: Any): ModuleInventoryStatus
    fun geometryChanged()
}

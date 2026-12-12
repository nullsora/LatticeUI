package com.nullsora.latticeui.server.carried

import com.nullsora.latticeui.server.CarriedContainerConfig
import com.nullsora.latticeui.shared.carried.CarriedKind

internal fun CarriedKind.enabled(): Boolean = when (this) {
    CarriedKind.SHULKER -> CarriedContainerConfig.SHULKER_ACCESS_ENABLED.get()
    CarriedKind.ENDER -> CarriedContainerConfig.ENDER_ACCESS_ENABLED.get()
    CarriedKind.EXTENSION -> true
}

package com.nullsora.latticeui.client.interaction


import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedKind

internal fun carriedGrantFailureKey(grant: CarriedAccessModel.State): String = when (grant.status) {
    1 -> when (grant.kind) {
        CarriedKind.SHULKER -> "screen.latticeui.shulker.disabled"
        CarriedKind.ENDER -> "screen.latticeui.ender.disabled"
        CarriedKind.EXTENSION -> "screen.latticeui.carried_container.unavailable"
    }
    2 -> "screen.latticeui.carried_container.illegal_source"
    3 -> "screen.latticeui.carried_container.already_open"
    6 -> "screen.latticeui.shulker.unmaterialized_loot"
    7 -> "screen.latticeui.ender.redrag"
    else -> "screen.latticeui.carried_container.unavailable"
}

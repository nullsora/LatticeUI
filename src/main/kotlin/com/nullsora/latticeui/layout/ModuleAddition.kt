package com.nullsora.latticeui.layout

/** Disk-free verdict for a manual add, using the current layout and creation defaults. */
internal sealed interface ModuleAddition {
    data class Ready(val offset: GridOffset, val size: ModuleSize, val initialSize: ModuleSize) : ModuleAddition

    sealed interface Blocked : ModuleAddition
    data class NoSpace(val minimum: ModuleSize) : Blocked

    enum class AlreadyPresent : Blocked { EXPANDED, NEEDS_RECOVERY }

    enum class Unavailable : Blocked {
        NOT_EDITING, UNSUPPORTED, TYPE_UNAVAILABLE, LAYOUT_FULL,
    }
}

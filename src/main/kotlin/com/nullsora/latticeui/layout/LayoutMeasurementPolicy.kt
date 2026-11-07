package com.nullsora.latticeui.layout

/** Optional timing only; counters and layout decisions never depend on the returned clock.
 * The caller selects a clock once per operation, so an unmeasured operation reads no clock. */
fun interface LayoutMeasurementPolicy {
    fun clock(): (() -> Long)?

    companion object {
        val NONE = LayoutMeasurementPolicy { null }
    }
}

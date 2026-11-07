package com.nullsora.latticeui.layout

/** A transient edit owner may delay persistence. Model replacement/geometry invalidation
 * retires its lease synchronously, without knowing pointer or keyboard policy. */
internal interface LayoutEditLease {
    val pending: Boolean
    fun retire()
}

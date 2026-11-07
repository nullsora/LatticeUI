package com.nullsora.latticeui.shared.layout

/** Captured environment identity, never a player-controlled path component. No environment
 * lookup or address parsing occurs in the value type or the file writer. */
class LayoutScope internal constructor(val type: String, val identity: String) {
    override fun equals(other: Any?): Boolean = other is LayoutScope && type == other.type && identity == other.identity
    override fun hashCode(): Int = 31 * type.hashCode() + identity.hashCode()
}

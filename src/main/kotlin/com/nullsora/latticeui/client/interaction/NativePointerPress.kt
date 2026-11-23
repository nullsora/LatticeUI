package com.nullsora.latticeui.client.interaction

/** A physical release can arrive while vanilla's corresponding callback still waits on stock. */
internal class NativePointerPress {
    private class Press(val button: Int) {
        var released = false
    }

    private var active: Press? = null
    val button: Int? get() = active?.button

    fun begin(button: Int) { active = Press(button) }
    fun awaitingRelease(button: Int): Boolean = active?.let { it.button == button && !it.released } == true

    /** Capture the exact press, never clear a newer press when an old FIFO callback settles. */
    fun release(button: Int): () -> Unit {
        val press = active?.takeIf { it.button == button && !it.released }
        press?.released = true
        return { if (active === press) active = null }
    }

    /** Fence only releases that have not physically arrived, not already discarded callbacks. */
    fun retire(): Int? = active?.takeUnless { it.released }?.button.also { active = null }
}

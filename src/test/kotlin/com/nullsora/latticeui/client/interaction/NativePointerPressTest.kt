package com.nullsora.latticeui.client.interaction

import com.nullsora.latticeui.client.actions.HostActionQueue
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativePointerPressTest {
    @Test fun `retiring a queued release does not fence a new physical management press`() {
        val pointer = NativePointerPress()
        val fifo = HostActionQueue<Unit>({ 3 }, {}, {})
        fifo.bind(11, stockRequired = false)
        fifo.submit(Unit)
        pointer.begin(0)
        val settle = pointer.release(0)
        var released = false
        fifo.nativeCallback { released = true; settle(); true }
        assertEquals(0, pointer.button, "Native bookkeeping still waits on the receipt")
        assertFalse(pointer.awaitingRelease(0), "But the physical release has already arrived")

        // The next physical press belongs to a management control, not to this native
        // owner. Withdrawal before the successful stock receipt must not fence its release.
        assertNull(pointer.retire())
        fifo.cancelNativeCallbacks()
        assertTrue(fifo.receive(HostActionQueue.Receipt(11, 1, 1, 3, 0)) {})
        assertFalse(released)
        assertNull(pointer.button)

        pointer.begin(0)
        assertEquals(0, pointer.retire(), "A still-held physical press must instead fence its own release")
    }

    @Test fun `settling an old callback leaves a newer same-button press active`() {
        val pointer = NativePointerPress()
        pointer.begin(0)
        val old = pointer.release(0)
        pointer.begin(0)
        old()
        assertTrue(pointer.awaitingRelease(0))
        pointer.release(0).invoke()
        assertNull(pointer.button)
    }
}

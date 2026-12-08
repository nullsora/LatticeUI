package com.nullsora.latticeui.client.actions

internal data class CarriedInputFrame(val time: Long, val shift: Boolean, val control: Boolean, val alt: Boolean)

/** Both hosts' interaction seam: complete native callbacks and the intents they generate share
 * one FIFO. Applying a receipt always precedes replay of the next native gesture callback. */
internal class HostActionQueue<T>(
    private val nativeState: () -> Int,
    private val send: (Command<T>) -> Unit,
    private val cancelGesture: () -> Unit,
) {
    data class Command<T>(val epoch: Long, val revision: Long, val sequence: Long, val nativeStateId: Int, val intent: T)
    data class Receipt(val epoch: Long, val revision: Long, val sequence: Long, val nativeStateId: Int, val status: Int)
    var waitingStock = false; private set
    private var epoch = 0L
    private var revision = -1L
    private var sequence = 0L
    private var inFlight = false
    private var closed = false
    private var draining = false
    private var applying = false
    private var binding = false
    private var commandOnly = false
    private var coordinateGeneration = 0L
    private val intents = ArrayDeque<T>()
    private class Input(val coordinates: Boolean, val run: () -> Unit)
    private val callbacks = ArrayDeque<Input>()
    private val settlements = ArrayDeque<() -> Unit>()
    val busy get() = binding || waitingStock || inFlight || intents.isNotEmpty() || callbacks.isNotEmpty() || draining || applying
    val lastSequence get() = sequence
    val isClosed get() = closed
    fun holdBinding() { check(!closed && !inFlight); binding = true }
    fun releaseBinding() { binding = false; drain() }

    fun bind(epoch: Long, stockRequired: Boolean = true) {
        check(!closed && epoch > 0 && (this.epoch == 0L || this.epoch == epoch))
        this.epoch = epoch
        waitingStock = stockRequired
        commandOnly = !stockRequired
        if (!stockRequired) revision = 0
    }
    /** Command-only qualification becomes managed without a new queue or a sequence reset. */
    fun promote(epoch: Long) {
        check(!closed && !busy && epoch > 0)
        this.epoch = epoch
        revision = -1
        waitingStock = true
        commandOnly = false
    }
    /** A projected bank could not be committed locally. Never replay input from its old slots. */
    fun awaitCorrectedStock() {
        if (closed) return
        waitingStock = true
        intents.clear(); callbacks.clear(); settlements.clear()
        cancelGesture()
    }
    fun submit(intent: T) {
        if (closed) return
        intents.addLast(intent)
        drain()
    }
    fun nativeCallback(input: () -> Boolean): Boolean {
        if (closed) return true
        var result = true
        callbacks.addLast(Input(true) { result = input() })
        drain()
        return result
    }
    /** Stable semantic input shares event order, but does not retain deferred coordinates. */
    fun semanticInput(input: () -> Unit) {
        if (!closed) { callbacks.addLast(Input(false, input)); drain() }
    }
    fun nativeEvent(frame: CarriedInputFrame, input: (CarriedInputFrame) -> Boolean): Boolean = nativeCallback { input(frame) }
    private fun drain() {
        if (closed || binding || draining || applying || waitingStock || inFlight) return
        draining = true
        try {
            while (!closed && !binding && !waitingStock && !inFlight) {
                if (intents.isNotEmpty()) {
                    inFlight = true
                    send(Command(epoch, revision, ++sequence, nativeState(), intents.removeFirst()))
                } else if (settlements.isNotEmpty()) settlements.removeFirst().invoke()
                else if (callbacks.isNotEmpty()) callbacks.removeFirst().run()
                else break
            }
        } catch (error: Throwable) {
            intents.clear(); callbacks.clear(); settlements.clear()
            cancelGesture()
            throw error
        } finally { draining = false }
    }
    fun receive(receipt: Receipt, apply: (applyCursor: Boolean) -> Unit): Boolean = receive(receipt, false, apply)

    fun receive(receipt: Receipt, promote: Boolean, apply: (applyCursor: Boolean) -> Unit): Boolean {
        if (promote && (!inFlight || !commandOnly || receipt.epoch <= 0)) return false
        if (closed || applying || (!promote && receipt.epoch != epoch) || receipt.sequence != sequence || receipt.revision < revision ||
            !inFlight && !waitingStock && receipt.revision == revision) return false
        applying = true
        try {
            if (promote) {
                epoch = receipt.epoch
                commandOnly = false
            }
            revision = receipt.revision
            inFlight = false
            waitingStock = false
            if (receipt.status != 0) {
                intents.clear(); callbacks.clear(); settlements.clear()
                cancelGesture()
            }
            // Reentrant UI/source callbacks may enqueue input during application, but cannot
            // drain until ALL bank/player/cursor fields of this receipt have been applied.
            apply(receipt.nativeStateId == nativeState())
        } catch (error: Throwable) {
            intents.clear(); callbacks.clear(); settlements.clear()
            cancelGesture()
            throw error
        } finally { applying = false }
        // A newer native correction wins; still acknowledge/release the FIFO rather than
        // leave a completed gesture stuck forever waiting for an obsolete vanilla state ID.
        drain()
        return true
    }
    fun close() { closed = true; intents.clear(); callbacks.clear(); settlements.clear(); waitingStock = false; inFlight = false; binding = false }
    /** Geometry changes invalidate deferred coordinates, not the already-generated logical
     * commands of a completed release. Finish that sequence so server quick-craft cannot hang. */
    fun cancelNativeCallbacks() { coordinateGeneration++; callbacks.removeAll { it.coordinates } }
    fun afterIntents(settle: () -> Unit) { if (!closed) { settlements.addLast(settle); drain() } }

    /** Only the stock-dependent tail of native touchscreen release, after its two PICKUPs.
     * Returning to source is conditional on authoritative stock; its own receipt precedes
     * snapback/history settlement and any newly queued press. Geometry retires this gesture,
     * without discarding already-generated logical commands or ordinary release tails. */
    fun finishTouchscreenRelease(valid: () -> Boolean, cursorEmpty: () -> Boolean,
                                returnSource: () -> Unit, snapback: (Boolean) -> Unit) {
        val generation = coordinateGeneration
        fun current() = generation == coordinateGeneration && valid()
        afterIntents {
            if (current()) {
                if (cursorEmpty()) snapback(false)
                else {
                    returnSource()
                    afterIntents { if (current()) snapback(true) }
                }
            }
        }
    }
}

package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.UiRect
import kotlin.math.min
import kotlin.math.max

/** Vanilla book body and tab strip, joined with the original GUI's protected rectangle. */
internal fun sharedOverlayProtectedBounds(body: UiRect, width: Int, height: Int, bookVisible: Boolean): UiRect {
    if (!bookVisible) return body
    val left = (width - 147) / 2 - (if (width < 379) 0 else 86) - 30
    val top = (height - 166) / 2
    val x = min(body.left, left.toDouble()); val y = min(body.top, top.toDouble())
    return UiRect(x, y, max(body.right, left + 177.0) - x, max(body.bottom, top + 166.0) - y)
}

/** Screen-independent host lifecycle/input boundary. Native callbacks remain native algorithms. */
internal class SharedOverlayHostRouting(
    private val observe: () -> Context,
    private val relinquish: () -> Unit,
) {
    data class Context(val live: Boolean, val nativeShapeValid: Boolean, val ownsInteractions: Boolean, val waiting: Boolean)
    private enum class Phase { ATTACHED, RELINQUISHED, CLOSED }
    private enum class Route { HOST, BLOCKED, NATIVE }
    private var phase = Phase.ATTACHED
    private var acquiredInventory = false

    private fun route(): Route {
        if (phase == Phase.RELINQUISHED) return if (observe().live) Route.NATIVE else Route.BLOCKED
        if (phase == Phase.CLOSED) return Route.BLOCKED
        val context = observe()
        if (!context.live) return Route.BLOCKED
        acquiredInventory = acquiredInventory || context.ownsInteractions
        if (context.nativeShapeValid) return Route.HOST
        // Creating layout controls was not inventory ownership. An unowned foreign table
        // belongs to its native integration, but an outstanding grant/Close is still a barrier.
        if (acquiredInventory || context.waiting) return Route.BLOCKED
        phase = Phase.RELINQUISHED // Mark first: dispose() and nested callbacks are reentrant.
        relinquish()
        return Route.NATIVE
    }

    /** Returning false leaves this very Pre event to the original Screen, not the next event. */
    fun preInput(allowBlocked: Boolean = false, overlay: () -> Boolean): Boolean = when (route()) {
        Route.NATIVE -> false
        Route.BLOCKED -> if (allowBlocked && phase == Phase.ATTACHED) overlay() else true
        Route.HOST -> overlay()
    }

    fun nativeCallback(native: () -> Boolean, scoped: (() -> Boolean) -> Boolean): Boolean = when (route()) {
        Route.NATIVE -> native()
        Route.BLOCKED -> true
        Route.HOST -> scoped(native)
    }

    /** The original Screen resolves slots; this boundary must run before its hover loop. */
    fun <T : Any> resolveTarget(resolve: () -> T?): T? = when (route()) {
        Route.BLOCKED -> null
        Route.HOST, Route.NATIVE -> resolve()
    }

    fun grant(accept: () -> Boolean): Boolean = route() == Route.HOST && accept()

    /** BLOCKED still has an attached host (including its native cursor); relinquished does not. */
    fun attachedFrame(): Boolean = route() != Route.NATIVE && phase == Phase.ATTACHED

    fun close() { if (phase == Phase.ATTACHED) phase = Phase.CLOSED }
}

internal data class SharedOverlayInputFrame(val time: Long, val shift: Boolean, val control: Boolean, val alt: Boolean)

/** Per-frame presentation boundary, including Screen.Render.Post fallback when base render is skipped. */
internal class SharedOverlayRenderFrame {
    private var recipeScreen = false
    private var nativeSurface = false
    private var painted = false
    val stockInputAllowed get() = painted && drawsCursor
    val nativeStockVisible get() = nativeSurface
    val drawsCursor get() = nativeSurface || recipeScreen
    fun begin(recipeScreen: Boolean) { this.recipeScreen = recipeScreen; nativeSurface = false; painted = false }
    fun nativeSurface() { nativeSurface = true }
    fun recipeSurface() { recipeScreen = true }
    fun paintOverlay(): Boolean { if (painted) return false; painted = true; return true }
}

/** Public-host interaction seam: complete native callbacks and the intents they generate share
 * one FIFO. Applying a receipt always precedes replay of the next native gesture callback. */
internal class SharedOverlayInteractionSession<T>(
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
    private val intents = ArrayDeque<T>()
    private val callbacks = ArrayDeque<() -> Unit>()
    private val settlements = ArrayDeque<() -> Unit>()
    val busy get() = waitingStock || inFlight || intents.isNotEmpty() || callbacks.isNotEmpty() || draining

    fun bind(epoch: Long) {
        check(!closed && epoch > 0 && (this.epoch == 0L || this.epoch == epoch))
        this.epoch = epoch
        waitingStock = true
    }
    fun submit(intent: T) {
        if (closed) return
        intents.addLast(intent)
        drain()
    }
    fun nativeCallback(input: () -> Boolean): Boolean {
        if (closed) return true
        var result = true
        callbacks.addLast { result = input() }
        drain()
        return result
    }
    fun nativeEvent(frame: SharedOverlayInputFrame, input: (SharedOverlayInputFrame) -> Boolean): Boolean = nativeCallback { input(frame) }
    private fun drain() {
        if (closed || draining || waitingStock || inFlight) return
        draining = true
        try {
            while (!closed && !waitingStock && !inFlight) {
                if (intents.isNotEmpty()) {
                    inFlight = true
                    send(Command(epoch, revision, ++sequence, nativeState(), intents.removeFirst()))
                } else if (settlements.isNotEmpty()) settlements.removeFirst().invoke()
                else if (callbacks.isNotEmpty()) callbacks.removeFirst().invoke()
                else break
            }
        } catch (error: Throwable) {
            intents.clear(); callbacks.clear(); settlements.clear()
            cancelGesture()
            throw error
        } finally { draining = false }
    }
    fun receive(receipt: Receipt, apply: (applyCursor: Boolean) -> Unit): Boolean {
        if (closed || receipt.epoch != epoch || receipt.sequence != sequence || receipt.revision < revision ||
            !inFlight && !waitingStock && receipt.revision == revision) return false
        revision = receipt.revision
        inFlight = false
        waitingStock = false
        if (receipt.status != 0) {
            intents.clear(); callbacks.clear(); settlements.clear()
            cancelGesture()
        }
        // A newer native correction wins; still acknowledge/release the FIFO rather than
        // leave a completed gesture stuck forever waiting for an obsolete vanilla state ID.
        apply(receipt.nativeStateId == nativeState())
        drain()
        return true
    }
    fun close() { closed = true; intents.clear(); callbacks.clear(); settlements.clear(); waitingStock = false; inFlight = false }
    /** Geometry changes invalidate deferred coordinates, not the already-generated logical
     * commands of a completed release. Finish that sequence so server quick-craft cannot hang. */
    fun cancelNativeCallbacks() { callbacks.clear() }
    fun afterIntents(settle: () -> Unit) { if (!closed) { settlements.addLast(settle); drain() } }
}

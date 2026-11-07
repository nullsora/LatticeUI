package com.nullsora.latticeui.client.host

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
    private val retiredReleases = mutableSetOf<Int>()

    /** Only observed presses own a retired release. A geometry update is not a native press. */
    fun retirePointerInput(capturedButton: Int?, nativePressedButton: Int?) {
        capturedButton?.let(retiredReleases::add)
        nativePressedButton?.let(retiredReleases::add)
    }

    fun newPointerPress(button: Int) { retiredReleases.remove(button) }
    fun consumeRetiredRelease(button: Int): Boolean = retiredReleases.remove(button)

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

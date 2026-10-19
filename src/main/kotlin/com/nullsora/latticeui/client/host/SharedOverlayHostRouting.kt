package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.layout.UiRect
/** Independent native regions: the gap between book and container is not protected. */
internal fun sharedOverlayProtectedRegions(body: UiRect, book: UiRect?, tabs: List<UiRect?>): Map<String, UiRect> =
    linkedMapOf("body" to body).apply {
        if (book != null) {
            put("recipe_book", book)
            tabs.forEachIndexed { index, bounds -> if (bounds != null) put("recipe_tabs:$index", bounds) }
        }
    }

/** Respect the protection format's geometry bounds before calling its strict session API. */
internal fun supportedSharedOverlayGeometry(body: UiRect, regions: Map<String, UiRect> = emptyMap()): Boolean {
    fun valid(rect: UiRect): Boolean = rect.left.isFinite() && rect.top.isFinite() &&
        rect.left in -1_000_000.0..1_000_000.0 && rect.top in -1_000_000.0..1_000_000.0 &&
        rect.width > 0 && rect.width <= 4096 && rect.height > 0 && rect.height <= 4096 &&
        rect.right.isFinite() && rect.bottom.isFinite()
    return valid(body) && (regions.keys + "body").size <= 128 && regions.values.all {
        valid(it) && valid(it.translated(-body.left, -body.top))
    }
}

/** The native Screen's child-widget phase only; its subsequent slot gesture remains native. */
internal fun sharedOverlayNativeWidgetClick(visibleBankTarget: Boolean, nativeWidgets: () -> Boolean): Boolean =
    if (visibleBankTarget) false else nativeWidgets()

/** Whether the host may close ahead of the original Screen's recipe/search key handling. */
internal fun sharedOverlayOwnsCloseKey(inputBlocked: Boolean): Boolean = inputBlocked

enum class NativeRecipeKeyRoute { ORIGINAL_SCREEN, BANK_PARENT }

/** Native adapter choice after the host's waiting/navigation guards, not inventory authority. */
object NativeRecipeKeys {
    @JvmStatic fun isCloseKey(keyCode: Int, inventoryClose: Boolean): Boolean =
        keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE || inventoryClose

    @JvmStatic fun route(bankTarget: Boolean, keyCode: Int, inventoryClose: Boolean): NativeRecipeKeyRoute =
        if (bankTarget && !isCloseKey(keyCode, inventoryClose)) NativeRecipeKeyRoute.BANK_PARENT else NativeRecipeKeyRoute.ORIGINAL_SCREEN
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

/** Per-frame presentation boundary, including Screen.Render.Post fallback when base render is skipped. */
internal data class SharedOverlayPresentationPlan(val drawModules: Boolean, val drawCursor: Boolean)

internal class SharedOverlayRenderFrame {
    private var recipeScreen = false
    private var nativeSurface = false
    private var painted = false
    private var cursorClaimed = false
    val stockInputAllowed get() = painted && drawsCursor
    val nativeStockVisible get() = nativeSurface
    val drawsCursor get() = nativeSurface || recipeScreen
    fun presentation(overlayEnabled: Boolean) = SharedOverlayPresentationPlan(overlayEnabled, drawsCursor)
    fun begin(recipeScreen: Boolean) { this.recipeScreen = recipeScreen; nativeSurface = false; painted = false; cursorClaimed = false }
    fun nativeSurface() { nativeSurface = true }
    fun recipeSurface() { recipeScreen = true }
    fun paintOverlay(): Boolean { if (painted) return false; painted = true; return true }
    fun claimCursor(): Boolean {
        if (!painted || !drawsCursor || cursorClaimed) return false
        cursorClaimed = true
        return true
    }
}

package com.nullsora.latticeui.client.rendering

/** Per-frame presentation boundary, including Screen.Render.Post fallback when base render is skipped. */
internal data class SharedOverlayPresentationPlan(val drawModules: Boolean, val drawCursor: Boolean)

internal class SharedOverlayRenderFrame {
    private var recipeScreen = false
    private var nativeSurface = false
    private var painted = false
    private var cursorClaimed = false
    val stockInputAllowed get() = painted && drawsCursor
    val awaitingPaint get() = !painted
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

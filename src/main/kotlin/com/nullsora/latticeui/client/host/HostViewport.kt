package com.nullsora.latticeui.client.host

import com.google.common.collect.MapMaker
import com.mojang.blaze3d.platform.Window
import com.nullsora.latticeui.client.LatticeUIClientConfig
import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import com.nullsora.latticeui.client.session.scope.clientLayoutScope
import com.nullsora.latticeui.client.storage.protection.ScreenProtectionStore
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.protection.ScreenProtectionKey
import com.nullsora.latticeui.protection.ScreenProtectionSession
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.shared.menu.NativeMenuAccess
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.Slot
import java.util.function.IntConsumer

/** One native Screen, including a return through an already initialized parent. */
internal class ViewportGeometry {
    var width = 0
        private set
    var fullHeight = 0
        private set
    var enabled = true
    var conflict = false
        private set
    var correcting = false
        private set
    private val bottom get() = fullHeight - TaskbarStrip.SIZE

    fun size(width: Int, height: Int, windowHeight: Int?) {
        // Some callers hand Screen.resize its own (already reserved) dimensions. A real
        // window resize to precisely that height is different: the window now agrees.
        val full = when {
            windowHeight != null && windowHeight - TaskbarStrip.SIZE == height -> windowHeight
            height == bottom && bottom > 0 -> windowHeight ?: fullHeight
            else -> height
        }
        if (this.width != width || fullHeight != full) conflict = false
        this.width = width
        fullHeight = full
    }

    fun target(autoHide: Boolean) =
        if (enabled && !autoHide && !conflict && bottom > 0 && width >= TaskbarStrip.SIZE) bottom else fullHeight

    fun reserved(height: Int) = height == bottom && bottom > 0

    fun observe(height: Int, regions: Collection<UiRect>) {
        if (!reserved(height) || conflict) return
        conflict = regions.any { intersects(it.left, it.top, it.right, it.bottom) }
    }

    fun intersects(left: Double, top: Double, right: Double, lower: Double) =
        left < width && right > 0 && top < fullHeight && lower > bottom

    /** Native pages can reveal controls and activate slots without another init/resize. */
    fun controlsIntrude(body: UiRect, children: List<GuiEventListener>, slots: List<Slot>,
                        hostButtons: Collection<AbstractWidget>): Boolean {
        for (child in children) {
            if (child is AbstractWidget && child.visible && child.width > 0 && child.height > 0 &&
                intersects(child.x.toDouble(), child.y.toDouble(),
                    child.x.toDouble() + child.width, child.y.toDouble() + child.height) &&
                child !in hostButtons) return true
        }
        for (slot in slots) {
            val x = body.left + slot.x
            val y = body.top + slot.y
            if (intersects(x - 1, y - 1, x + 17, y + 17) && slot.isActive) return true
        }
        return false
    }

    fun fallBack() { conflict = true }

    /** A fixed attempt can reveal new native bounds; its only retry is full height. */
    fun correct(autoHide: Boolean, height: () -> Int, resize: (Int) -> Unit) {
        if (correcting || height() == target(autoHide)) return
        correcting = true
        try {
            val first = target(autoHide)
            resize(first)
            if (first != fullHeight && (conflict || height() != first)) {
                fallBack()
                if (height() != fullHeight) resize(fullHeight)
            }
        } finally {
            correcting = false
        }
    }
}

/**
 * Screen.height is the content height. Only this boundary knows how to translate a
 * full GUI size into a native size. State is keyed by identity and must not retain a
 * Screen, a menu, a player or a host through its value.
 */
internal object HostViewport {
    private class State {
        val geometry = ViewportGeometry()
        var layingOut = false
        var sawPost = false
        var prepared: Prepared? = null
    }

    private class Prepared(val scope: LayoutScope?, val key: ScreenProtectionKey, val session: ScreenProtectionSession)
    private val states = MapMaker().weakKeys().makeMap<Screen, State>()

    fun fullHeight(screen: Screen) = states[screen]?.geometry?.fullHeight ?: screen.height
    fun contentHeight(screen: Screen) = screen.height
    fun fixed(screen: Screen) = states[screen]?.geometry?.reserved(screen.height) == true

    private fun readProtection(client: Minecraft, scope: LayoutScope?, key: ScreenProtectionKey) =
        ScreenProtectionStore(client.gameDirectory.toPath().resolve("config/latticeui/protection")).open(scope, key)

    /** Consume the exact sidecar read before native init, never a different environment's policy. */
    fun openProtection(screen: Screen, scope: LayoutScope?, key: ScreenProtectionKey): ScreenProtectionSession {
        val state = states[screen]
        val prepared = state?.prepared
        state?.prepared = null
        return prepared?.takeIf { it.scope == scope && it.key == key }?.session
            ?: readProtection(Minecraft.getInstance(), scope, key)
    }

    private fun eligible(screen: AbstractContainerScreen<*>, client: Minecraft): Boolean {
        if (client.screen !== screen || !NativeScreenLifecycle.mayAttach(screen) ||
            !CarriedContainerClientState.allowsAccessMode(client)) return false
        if (screen is LatticeInventoryScreen) return !screen.retiredNativeHost && client.player?.inventoryMenu === screen.menu
        if (screen is CreativeModeInventoryScreen || screen.menu is InventoryMenu ||
            client.player?.containerMenu !== screen.menu) return false
        return NativeProtectionRegions.supportedSharedOverlayGeometry(body(screen)) && NativeMenuAccess.hasNativeShape(screen.menu)
    }

    private fun body(screen: AbstractContainerScreen<*>) =
        UiRect(screen.guiLeft.toDouble(), screen.guiTop.toDouble(), screen.xSize.toDouble(), screen.ySize.toDouble())

    @JvmStatic
    fun layout(screen: AbstractContainerScreen<*>, client: Minecraft, width: Int, height: Int, native: IntConsumer) {
        val previous = states[screen]
        if (previous?.layingOut == true) return
        if (previous?.geometry?.correcting == true) {
            runNative(previous, native, height)
            return
        }
        val window: Window? = client.window
        if (window == null || !eligible(screen, client)) {
            states.remove(screen)
            val old = previous?.geometry
            native.accept(if (client.screen === screen && old?.reserved(height) == true)
                window?.guiScaledHeight ?: old.fullHeight else height)
            return
        }
        val state = previous ?: State().also { states[screen] = it }
        val geometry = state.geometry
        geometry.size(width, height, window.guiScaledHeight)
        if (screen !is LatticeInventoryScreen && SharedOverlayHost.find(screen) == null &&
            !SharedOverlayHost.hasPendingInitialization(screen)) {
            val key = ScreenProtectionKey(screen.javaClass.name, screen.menu.javaClass.name)
            val scope = clientLayoutScope(client)
            val session = readProtection(client, scope, key)
            state.prepared = Prepared(scope, key, session)
            geometry.enabled = session.enabled
        }
        runNative(state, native, geometry.target(LatticeUIClientConfig.autoHideTaskbar))
        // Do not resize from inside the first Init.Post: Screen.initialized is still false.
        if (client.screen === screen && screen !is LatticeInventoryScreen) {
            if (!state.sawPost && geometry.reserved(screen.height) &&
                (!eligible(screen, client) || intrudes(screen, geometry))) geometry.fallBack()
            reconcile(screen, client, state)
        }
    }

    private fun runNative(state: State, native: IntConsumer, height: Int) {
        state.sawPost = false
        state.layingOut = true
        try { native.accept(height) }
        finally { state.layingOut = false }
    }

    /** Inspect native widgets before the host adds its own buttons (including scrolled rows). */
    @JvmStatic
    fun initialized(screen: Screen) {
        val client = Minecraft.getInstance() ?: return
        if (client.screen !== screen) return
        val state = states[screen]
        if (screen is AbstractContainerScreen<*> && screen !is LatticeInventoryScreen) {
            // A custom screen can become eligible only *inside* its native init. Do not
            // re-enter that init to force a reservation we couldn't safely predict.
            if (state == null) {
                if (client.window != null && eligible(screen, client)) {
                    states[screen] = State().also {
                        it.geometry.size(screen.width, screen.height, null)
                        it.geometry.fallBack()
                    }
                }
                SharedOverlayHost.initialized(screen)
                return
            }
            state.sawPost = true
            val geometry = state.geometry
            if (geometry.reserved(screen.height) && (!eligible(screen, client) || intrudes(screen, geometry))) {
                geometry.fallBack()
                if (!state.layingOut) reconcile(screen, client, state)
                return
            }
            if (geometry.correcting) return
        }
        SharedOverlayHost.initialized(screen)
    }

    private fun intrudes(screen: AbstractContainerScreen<*>, geometry: ViewportGeometry): Boolean {
        val body = body(screen)
        return geometry.intersects(body.left, body.top, body.right, body.bottom) ||
            geometry.controlsIntrude(body, screen.children(), screen.menu.slots, emptyList())
    }

    /** Dynamic recipe book/tabs and policy changes may occur without a native resize. */
    fun update(screen: Screen, enabled: Boolean, regions: Collection<UiRect>,
               hostButtons: Collection<AbstractWidget> = emptyList()): Boolean {
        if (screen !is AbstractContainerScreen<*> || screen is LatticeInventoryScreen) return false
        val state = states[screen] ?: run {
            // A survival-mode transition can attach to a Screen that previously had no host.
            val client = Minecraft.getInstance() ?: return false
            if (client.window == null || SharedOverlayHost.find(screen) == null || !eligible(screen, client)) return false
            State().also { it.geometry.size(screen.width, screen.height, null); states[screen] = it }
        }
        val geometry = state.geometry
        // A resize override may not call Screen.resize. Never force the old window
        // dimensions back onto it when the next native frame reports a new size.
        if (!state.layingOut && !geometry.correcting && (screen.width != geometry.width ||
            screen.height != geometry.fullHeight && !geometry.reserved(screen.height))) {
            geometry.size(screen.width, screen.height, Minecraft.getInstance()?.window?.guiScaledHeight)
        }
        geometry.enabled = enabled
        geometry.observe(screen.height, regions)
        if (enabled && !geometry.conflict && geometry.reserved(screen.height) &&
            geometry.controlsIntrude(body(screen), screen.children(), screen.menu.slots, hostButtons)) geometry.fallBack()
        if (screen.height == geometry.target(LatticeUIClientConfig.autoHideTaskbar)) return false
        if (!state.layingOut && !geometry.correcting) reconcile(screen, Minecraft.getInstance(), state)
        return true
    }

    private fun reconcile(screen: AbstractContainerScreen<*>, client: Minecraft, state: State, attach: Boolean = true) {
        val geometry = state.geometry
        val autoHide = LatticeUIClientConfig.autoHideTaskbar
        geometry.correct(autoHide, { screen.height }) { target ->
            if (client.screen !== screen) return@correct
            state.sawPost = false
            screen.resize(client, geometry.width, target)
            if (client.screen !== screen) return@correct
            if (geometry.reserved(screen.height) && !state.sawPost &&
                (!eligible(screen, client) || intrudes(screen, geometry))) geometry.fallBack()
            // A custom resize may ignore its arguments. Screen.init is final and on an
            // initialized parent runs repositionElements, not first-open initialization.
            if (screen.height != target) {
                geometry.fallBack()
                if (screen.height != geometry.fullHeight) screen.init(client, geometry.width, geometry.fullHeight)
            }
            if (attach && screen.height == geometry.target(autoHide) && eligible(screen, client))
                SharedOverlayHost.initialized(screen)
        }
    }

    /** Relinquishment or a survival -> spectator transition can leave the same native Screen installed. */
    @JvmStatic
    fun checkOwner() {
        val client = Minecraft.getInstance() ?: return
        val screen = client.screen as? AbstractContainerScreen<*> ?: return
        val state = states[screen] ?: return
        if (screen is LatticeInventoryScreen || SharedOverlayHost.find(screen) != null ||
            SharedOverlayHost.hasPendingInitialization(screen)) return
        state.geometry.enabled = false
        try { reconcile(screen, client, state, attach = false) }
        finally { states.remove(screen, state) }
    }
}

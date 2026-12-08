package com.nullsora.latticeui.client.interaction
import com.nullsora.latticeui.client.extensions.ClientModuleContent
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.extensions.ClientModuleInventoryHost
import com.nullsora.latticeui.client.extensions.ModuleInventoryHoverHost
import com.nullsora.latticeui.client.extensions.ModuleRenderTarget
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.shared.catalog.ModuleType

import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.ClientModuleRegistry
import com.nullsora.latticeui.api.client.ModuleInvalidation
import com.nullsora.latticeui.api.client.ModuleAvailability
import net.minecraft.network.chat.Component
import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.layout.*
import net.minecraft.client.gui.GuiGraphics

/** Shared player-side extension input gates. Each host still owns its native fallback. */
internal class ClientModuleHostContent(
    private val session: LayoutSession,
    private val kind: LayoutKind,
    private val definitions: ModuleRegistry,
    private val clients: ClientModuleRegistry,
    private val store: LayoutStore?,
    private val commandPort: (String, () -> Boolean) -> HostCommandPort,
    private val live: () -> Boolean,
    private val enabled: () -> Boolean,
    private val usable: () -> Boolean,
    private val gesture: () -> Boolean,
    private val owner: (Double, Double) -> UiSurface?,
    private val nativePage: (Runnable) -> com.nullsora.latticeui.api.client.PageOpenResult = {
        com.nullsora.latticeui.api.client.PageOpenResult.Rejected(com.nullsora.latticeui.api.client.PageOpenRejection.HOST_BUSY)
    },
    private val pointerModifiers: () -> Int = ClientPointerModifiers::current,
    inventoryHost: ClientModuleInventoryHost? = null,
    cursorHeld: () -> Boolean = { false },
    hoverHost: () -> ModuleInventoryHoverHost? = { null },
    keepContentInEdit: () -> Boolean = { false },
) : AutoCloseable {
    private val content = ClientModuleContent(session, kind, definitions, clients, store, commandPort,
        { live() && enabled() }, { x, y -> if (enabled()) owner(x, y) else null },
        { enabled() && usable() && !gesture() }, nativePage, inventoryHost, cursorHeld, hoverHost, keepContentInEdit)
    val runtime get() = content.runtime

    private fun blocked() = !usable()
    fun press(x: Double, y: Double, button: Int, higher: () -> Boolean): Boolean {
        val modifiers = pointerModifiers()
        val surface = owner(x, y)
        if (surface != UiSurface.MODULE && surface != UiSurface.MODULE_HOVER) runtime.blurOrdinary()
        if (higher()) { runtime.cancelInput(); return true }
        if (blocked()) {
            runtime.cancelInput()
            // This is a newly rejected physical press. A prior release may still
            // be settling in the native FIFO, independently of this button's next release.
            ClientModuleInputRetirement.retireMousePress(button)
            return true
        }
        if (!enabled() || gesture()) return false
        return runtime.mousePressed(x, y, button, modifiers)
    }
    fun release(x: Double, y: Double, button: Int, higherCapture: Boolean = false,
                nativeOwnsRelease: Boolean = false, higher: () -> Boolean): Boolean {
        val modifiers = pointerModifiers()
        val surface = owner(x, y)
        if (higherCapture || !gesture() && surface != null && surface != UiSurface.MODULE && surface != UiSurface.MODULE_HOVER) runtime.cancelInput()
        if (blocked()) runtime.cancelInput()
        if (runtime.mouseReleased(x, y, button, modifiers)) return true
        if (higher()) { runtime.cancelInput(); return true }
        // An in-flight action is busy for extensions, but the real native press still
        // needs to deliver its matching release to the authority FIFO.
        return !nativeOwnsRelease && blocked()
    }
    fun drag(x: Double, y: Double, button: Int, dx: Double, dy: Double, higher: () -> Boolean): Boolean {
        val modifiers = pointerModifiers()
        if (higher()) { runtime.cancelInput(); return true }
        if (blocked()) { runtime.cancelInput(); return true }
        return enabled() && !gesture() && runtime.mouseDragged(x, y, button, dx, dy, modifiers)
    }
    fun scroll(x: Double, y: Double, sx: Double, sy: Double, higher: () -> Boolean): Boolean {
        val modifiers = pointerModifiers()
        if (higher()) { runtime.cancelInput(); return true }
        if (blocked()) { runtime.cancelInput(); return true }
        return enabled() && !gesture() && runtime.mouseScrolled(x, y, sx, sy, modifiers)
    }
    fun key(key: Int, scan: Int, mods: Int, x: Double, y: Double, closeKey: Boolean, close: () -> Unit,
         nativeFocus: Boolean, externalTextFocus: Boolean = false, higher: () -> Boolean): Boolean {
        if (closeKey && blocked()) { runtime.cancelInput(); close(); return true }
        if (ClientModuleInputRetirement.isRetiredKey(key, scan)) return true
        if (higher()) { runtime.cancelInput(); return true }
        if (blocked()) { runtime.cancelInput(); return true }
        if (!enabled() || gesture()) return false
        if (session.mode == LayoutMode.EDIT) {
            runtime.cancelInput()
            if (!closeKey) ClientModuleInputRetirement.retireKey(key, scan)
            return !closeKey
        }
        if (externalTextFocus && !runtime.hasTextFocus) return false
        if (!runtime.hasFocus && (closeKey || nativeFocus)) return false
        return runtime.keyPressed(key, scan, mods, x, y, closeKey)
    }
    fun character(character: Char, mods: Int, externalTextFocus: Boolean = false, higher: () -> Boolean): Boolean {
        if (higher()) { runtime.cancelInput(); return true }
        if (blocked()) { runtime.cancelInput(); return true }
        if (externalTextFocus && session.mode == LayoutMode.USE && !runtime.hasTextFocus) return false
        return enabled() && (session.mode == LayoutMode.EDIT || runtime.charTyped(character, mods))
    }
    fun keyRelease(key: Int, scan: Int, mods: Int, higher: Boolean = false): Boolean {
        if (blocked() || higher) runtime.cancelInput()
        return runtime.keyReleased(key, scan, mods) || blocked() || higher || enabled() && session.mode == LayoutMode.EDIT
    }
    fun ownsPointer(x: Double, y: Double) = enabled() && runtime.ownsPointer(x, y)
    /** Management metadata only; both directories are already frozen by host opening. */
    fun availabilitySnapshot(): Map<ModuleType, ModuleAvailability> = content.availabilitySnapshot()
    /** A real host boundary, even when a top-left module's local bounds will not change. */
    fun geometryChanged() = runtime.cancelInput(ModuleInvalidation.GEOMETRY_CHANGED)
    fun suspend() = runtime.suspendContents()
    internal fun render(target: ModuleRenderTarget, x: Double, y: Double, partialTick: Float) {
        if (blocked()) runtime.cancelInput()
        if (enabled()) runtime.render(target, x, y, partialTick) else runtime.suspendContents()
    }
    override fun close() = content.close()
}

package com.nullsora.latticeui.client.interaction

import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import java.lang.ref.WeakReference

/** The actual installed-screen input tracker; contains no Menu or authority. */
internal class ScreenInputRetirement<S : Any>(private val tracked: (S) -> Boolean) {
    private var installed: WeakReference<S>? = null
    private val mouse = mutableMapOf<Int, WeakReference<S>>()
    private val keys = mutableMapOf<Pair<Int, Int>, WeakReference<S>>()
    fun mousePressed(screen: S, button: Int) { mouse[button] = WeakReference(screen) }
    fun mouseReleased(button: Int) { mouse.remove(button) }
    fun keyPressed(screen: S, key: Int, scan: Int) { keys.putIfAbsent(key to scan, WeakReference(screen)) }
    fun keyReleased(key: Int, scan: Int) { keys.remove(key to scan) }
    fun installed(screen: S?) {
        val previous = installed?.get()
        if (previous !== screen && (previous?.let(tracked) == true || screen?.let(tracked) == true)) {
            mouse.filterValues { it.get() === previous }.keys.toList().forEach {
                ClientModuleInputRetirement.retireMousePress(it); mouse.remove(it)
            }
            keys.filterValues { it.get() === previous }.keys.toList().forEach { (key, scan) ->
                ClientModuleInputRetirement.retireKey(key, scan); keys.remove(key to scan)
            }
        }
        installed = screen?.let(::WeakReference)
    }
    fun rawKey(key: Int, scan: Int, action: Int) {
        if (action != org.lwjgl.glfw.GLFW.GLFW_RELEASE) return
        keyReleased(key, scan)
        ClientModuleInputRetirement.consumeKeyRelease(key, scan)
    }
    fun clear() { mouse.clear(); keys.clear(); installed = null }
}

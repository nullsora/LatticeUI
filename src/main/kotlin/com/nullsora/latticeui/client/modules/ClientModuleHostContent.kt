package com.nullsora.latticeui.client.modules

import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.client.ClientModuleRegistry
import com.nullsora.latticeui.api.client.ModuleInvalidation
import com.nullsora.latticeui.api.client.ModuleAvailability
import net.minecraft.network.chat.Component
import com.nullsora.latticeui.api.commands.HostCommandPort
import com.nullsora.latticeui.client.rendering.UiSurface
import com.nullsora.latticeui.layout.*
import net.minecraft.client.gui.GuiGraphics

/** The two real hosts share this Pre/input/read-only rendering adapter, not a second widget tree. */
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
) : AutoCloseable {
    val runtime = ClientModuleRuntime(session, kind, clients, { store?.settingsPort(session, it) }, commandPort,
        { live() && enabled() }, { x, y -> if (enabled() && usable() && !gesture()) owner(x, y) else null },
        { ids ->
            val types = definitions.types.filter { kind in it.allowedKinds && (it in ModuleType.entries || it.definition.id in ids) }
            if (store != null) store.refreshAvailableTypes(session, types)
            else session.refreshAvailableTypes(types) { record ->
                val type = types.firstOrNull { it.definition.id == record.typeId }
                val validation = type?.definition?.settings?.validate(type.definition.settings.version, record.settings?.values ?: emptyMap<String, Any>())
                if (validation is com.nullsora.latticeui.api.SettingsValidation.Valid) record.copy(settings = validation.settings) else null
            }
        }, { enabled() && usable() && !gesture() }, nativePage)

    init { ClientModuleDispatcher.attach(runtime) }

    private fun blocked() = !usable()
    fun press(x: Double, y: Double, button: Int, higher: () -> Boolean): Boolean {
        val modifiers = pointerModifiers()
        if (owner(x, y) != UiSurface.MODULE) runtime.blurOrdinary()
        if (higher()) { runtime.cancelInput(); return true }
        if (blocked()) { runtime.cancelInput(); return true }
        if (!enabled() || gesture()) return false
        return runtime.mousePressed(x, y, button, modifiers)
    }
    fun release(x: Double, y: Double, button: Int, higherCapture: Boolean = false, higher: () -> Boolean): Boolean {
        val modifiers = pointerModifiers()
        val surface = owner(x, y)
        if (higherCapture || !gesture() && surface != null && surface != UiSurface.MODULE) runtime.cancelInput()
        if (blocked()) runtime.cancelInput()
        if (runtime.mouseReleased(x, y, button, modifiers)) return true
        if (higher()) { runtime.cancelInput(); return true }
        return blocked()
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
        nativeFocus: Boolean, higher: () -> Boolean): Boolean {
        if (closeKey && blocked()) { runtime.cancelInput(); close(); return true }
        if (ClientModuleInputRetirement.isRetiredKey(key, scan)) return true
        if (higher()) { runtime.cancelInput(); return true }
        if (blocked()) { runtime.cancelInput(); return true }
        if (!enabled() || gesture()) return false
        if (session.mode == LayoutMode.EDIT) { runtime.cancelInput(); return !closeKey }
        if (!runtime.hasFocus && (closeKey || nativeFocus)) return false
        return runtime.keyPressed(key, scan, mods, x, y, closeKey)
    }
    fun character(character: Char, mods: Int, higher: () -> Boolean): Boolean {
        if (higher()) { runtime.cancelInput(); return true }
        if (blocked()) { runtime.cancelInput(); return true }
        return enabled() && (session.mode == LayoutMode.EDIT || runtime.charTyped(character, mods))
    }
    fun keyRelease(key: Int, scan: Int, mods: Int, higher: Boolean = false): Boolean {
        if (blocked() || higher) runtime.cancelInput()
        return runtime.keyReleased(key, scan, mods) || blocked() || higher || enabled() && session.mode == LayoutMode.EDIT
    }
    fun ownsPointer(x: Double, y: Double) = enabled() && runtime.ownsPointer(x, y)
    /** Management metadata only; both directories are already frozen by host opening. */
    fun availabilitySnapshot(): Map<ModuleType, ModuleAvailability> {
        val cached = runtime.availabilitySnapshot()
        val states = linkedMapOf<ModuleType, ModuleAvailability>()
        definitions.types.filter { kind in it.allowedKinds }.forEach { type ->
            states[type] = cached[type] ?: when {
                type in ModuleType.entries -> ModuleAvailability.Available
                clients.find(type.definition.id) == null -> ModuleAvailability.Unavailable(
                    Component.translatableWithFallback("screen.latticeui.module.client_missing",
                        "No client display provider is registered. A client integration must register one before this module can be displayed."))
                else -> ModuleAvailability.Waiting(
                    Component.translatableWithFallback("screen.latticeui.module.client_waiting", "Waiting for the client availability cache to be updated."))
            }
        }
        return java.util.Collections.unmodifiableMap(states)
    }
    /** A real host boundary, even when a top-left module's local bounds will not change. */
    fun geometryChanged() = runtime.cancelInput(ModuleInvalidation.GEOMETRY_CHANGED)
    fun suspend() = runtime.suspendContents()
    fun render(gui: GuiGraphics, x: Double, y: Double, partialTick: Float) {
        if (blocked()) runtime.cancelInput()
        if (enabled()) runtime.render(gui, x, y, partialTick) else runtime.suspendContents()
    }
    internal fun render(target: ModuleRenderTarget, x: Double, y: Double, partialTick: Float) {
        if (blocked()) runtime.cancelInput()
        if (enabled()) runtime.render(target, x, y, partialTick) else runtime.suspendContents()
    }
    override fun close() { ClientModuleDispatcher.detach(runtime); runtime.close() }

    companion object {
        private val failedInitialAvailability = mutableSetOf<String>()

        fun availableTypes(definitions: ModuleRegistry, clients: ClientModuleRegistry, kind: LayoutKind): List<ModuleType> =
            definitions.types.filter { type ->
                if (kind !in type.allowedKinds) return@filter false
                if (type in ModuleType.entries) return@filter true
                val source = clients.find(type.definition.id)?.availability ?: return@filter false
                try {
                    source.read(kind) == com.nullsora.latticeui.api.client.ModuleAvailability.Available
                } catch (failure: Throwable) {
                    if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                    if (failedInitialAvailability.add(type.definition.id)) {
                        com.mojang.logging.LogUtils.getLogger().warn(
                            "LatticeUI omitted module {} after its initial availability read failed", type.definition.id, failure,
                        )
                    }
                    false
                }
            }
    }
}

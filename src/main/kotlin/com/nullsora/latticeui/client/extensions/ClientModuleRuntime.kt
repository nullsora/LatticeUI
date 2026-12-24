package com.nullsora.latticeui.client.extensions
import com.nullsora.latticeui.api.client.commands.CommandSubmission
import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.supports

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.api.client.inventory.*
import com.nullsora.latticeui.api.commands.*
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlot
import com.nullsora.latticeui.client.rendering.WindowComposition
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.MAX_DYNAMIC_COLLECTION_CELLS
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import com.nullsora.latticeui.layout.*
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.world.inventory.Slot
import com.mojang.logging.LogUtils
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import java.util.IdentityHashMap

/**
 * Shared production runtime seam. Hosts own native fallbacks and higher surfaces; this runtime
 * owns only expanded external contents; both real hosts use the same runtime.
 */
@Suppress("UNUSED_PARAMETER")
internal class ClientModuleRuntime(
    private val session: LayoutSession,
    private val kind: LayoutKind,
    private val registry: ClientModuleRegistry,
    private val settingsPort: (String) -> ModuleSettingsPort?,
    private val commandPort: (String, () -> Boolean) -> HostCommandPort,
    private val hostLive: () -> Boolean,
    private val pointerOwner: (Double, Double) -> UiSurface?,
    private val updateAvailableTypes: (Set<String>) -> Unit = {},
    private val inputAllowed: () -> Boolean = { true },
    private val nativePage: (Runnable) -> PageOpenResult = { PageOpenResult.Rejected(PageOpenRejection.HOST_BUSY) },
    private val inventoryHost: ClientModuleInventoryHost? = null,
    private val cursorHeld: () -> Boolean = { false },
    private val hoverHost: () -> ModuleInventoryHoverHost? = { null },
    private val keepContentInEdit: () -> Boolean = { false },
) : AutoCloseable {
    private val ownerThread = Thread.currentThread()
    private val entries = linkedMapOf<String, Entry>()
    private class Minimized(val state: ModuleMinimizedState, val label: String?, val revision: Long)
    private val minimized = IdentityHashMap<ModuleInstance, Minimized>()
    // The identity can be restored synchronously by a failed layout transaction. Weak keys
    // retain its failure in that lifetime, without retaining every retired layout instance.
    private val failedInstances = java.util.WeakHashMap<ModuleInstance, Pair<Any, Any>>()
    private val logger = LogUtils.getLogger()
    private val presses = mutableMapOf<Int, Entry>()
    private var capture: Pair<Int, Entry>? = null
    private var slotControlPress: SlotControlHit? = null
    private val keys = mutableMapOf<Pair<Int, Int>, Entry>()
    private var focused: Entry? = null
    private var focus = ModuleFocus.NONE
    private var inputMode = session.mode
    private var contentWasVisible: Boolean? = null
    private var closed = false
    private var clientTick = 0L
    private var nextGeneration = 0L
    private var inputWindow: Entry? = null
    private var rendering = false
    private var cancellingInput = false
    private var transitioning = false
    private var frameNumber = 0L
    private var synchronizedFrame = -1L
    private class PendingTooltip(val owner: Entry, val draw: () -> Unit)
    private var pendingTooltip: PendingTooltip? = null
    private val availabilityStates = mutableMapOf<String, ModuleAvailability>()
    private val availabilityTokens = registry.entries.associate { it.type.definition.id to Any() }.toMutableMap()
    private var availableIds: Set<String>? = null
    private val subscriptions = mutableListOf<AutoCloseable>()
    private val failedSources = java.util.Collections.newSetFromMap(IdentityHashMap<ClientModuleAvailability, Boolean>())

    init {
        registry.entries.forEach { registration ->
            try { subscriptions += registration.availability.listen(Runnable {
                check(onThread()) { "Module availability changes must be published on the client thread" }
                failedSources.remove(registration.availability)
                if (!closed) synchronizeAvailability()
            }) } catch (failure: Exception) { disableSource(registration.availability, failure) }
        }
    }

    private fun onThread() = Thread.currentThread() === ownerThread
    private fun live() = onThread() && !closed && !transitioning && !session.isClosed && hostLive()
    private fun disableSource(source: ClientModuleAvailability, failure: Throwable) {
        if (failedSources.add(source)) logger.warn("LatticeUI disabled a failing module availability source until its next notification", failure)
    }
    internal fun advanceAvailability(token: Long, shared: MutableMap<ClientModuleAvailability, Boolean>) {
        registry.entries.map { it.availability }.forEach { source ->
            if (!shared.containsKey(source)) {
                var success = source !in failedSources
                if (success) try { source.advanceTick(token) }
                catch (failure: Throwable) {
                    if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                    disableSource(source, failure); success = false
                }
                shared[source] = success
            }
            if (shared[source] == false) failedSources.add(source)
        }
    }
    private fun <T> provider(entry: Entry, fallback: T, action: () -> T): T {
        if (!entry.active) return fallback
        return try { action() } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath || failure is ModuleRenderRestoreFailure) throw failure
            failedInstances[entry.instance] = entry.instance.visibilityToken to availabilityTokens.getValue(entry.typeId)
            logger.warn("LatticeUI disabled module {} in its current lifetime", entry.typeId, failure)
            entry.retire()
            fallback
        }
    }
    private fun cleanup(action: () -> Unit) {
        try { action() } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            logger.warn("LatticeUI module cleanup failed after capability revocation", failure)
        }
    }
    private fun synchronizeAvailability() {
        registry.entries.forEach { registration ->
            val id = registration.type.definition.id
            val source = registration.availability
            val state = if (source in failedSources) ModuleAvailability.Unavailable(Component.translatable("screen.latticeui.module.provider_failed"))
            else try { source.read(kind) } catch (failure: Throwable) {
                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                disableSource(source, failure)
                ModuleAvailability.Unavailable(Component.translatable("screen.latticeui.module.provider_failed"))
            }
            if (availabilityStates[id] != state) availabilityTokens[id] = Any()
            availabilityStates[id] = state
        }
        val available = availabilityStates.filterValues { it == ModuleAvailability.Available }.keys.toSet()
        if (availableIds != available) {
            availableIds = available
            updateAvailableTypes(available)
        }
        synchronizeVisibility()
    }

    /** Called after a settled transaction, never during a speculative placement. A rolled-back
     * minimize also retired its capability; transfer only its presentation to the replacement. */
    fun synchronizeVisibility() {
        if (!onThread() || closed) return
        entries.values.filterNot { it.valid() }.forEach { entry ->
            if (entries.remove(entry.instanceId, entry)) {
                val instance = entry.instance
                entry.retire(remember = live() && entry.retiredByMinimize &&
                    session.instanceById(entry.instanceId) === instance &&
                    availabilityStates[entry.typeId] == ModuleAvailability.Available)
            }
        }
        minimized.entries.removeIf { (instance, saved) ->
            session.instanceById(instance.instanceId) !== instance || instance.settingsRevision != saved.revision
        }
    }

    fun taskbarIcon(type: ModuleType) = registry.find(type.stableId)?.taskbarIcon

    fun taskbarLabel(id: String): String? {
        if (!live()) return null
        val instance = session.instanceById(id)?.takeIf { it.isMinimized } ?: return null
        return minimized[instance]?.takeIf { it.revision == instance.settingsRevision }?.label
    }

    /** Read-only display metadata from the last non-render update; never reads/probes a source. */
    fun availabilitySnapshot(): Map<ModuleType, ModuleAvailability> {
        if (!onThread() || closed) return emptyMap()
        val snapshot = linkedMapOf<ModuleType, ModuleAvailability>()
        registry.entries.filter { kind in it.type.allowedKinds }.forEach { entry ->
            val state = availabilityStates[entry.type.definition.id] ?: return@forEach
            snapshot[entry.type] = when (state) {
                ModuleAvailability.Available -> state
                is ModuleAvailability.Waiting -> ModuleAvailability.Waiting(state.reason.copy())
                is ModuleAvailability.Unavailable -> ModuleAvailability.Unavailable(state.reason.copy())
            }
        }
        return java.util.Collections.unmodifiableMap(snapshot)
    }
    private fun retirePresses(entry: Entry) {
        if (inputWindow === entry) inputWindow = null
        if (capture?.second === entry) capture = null
        if (slotControlPress?.entry === entry) retireSlotControlPress()
        presses.filterValues { it === entry }.keys.toList().forEach { button ->
            ClientModuleInputRetirement.retireMousePress(button)
            presses.remove(button)
        }
        keys.filterValues { it === entry }.keys.toList().forEach { key ->
            ClientModuleInputRetirement.retireKey(key.first, key.second)
            keys.remove(key)
        }
    }

    private fun retireSlotControlPress() {
        if (slotControlPress == null) return
        slotControlPress = null
        ClientModuleInputRetirement.retireMousePress(0)
    }

    private fun setFocus(entry: Entry?, requested: ModuleFocus, reason: ModuleFocusChange) {
        if (focused === entry && focus == requested) return
        val previous = focused
        focused = null
        focus = ModuleFocus.NONE
        previous?.let { provider(it, Unit) { it.client.input(ModuleInput.FocusChanged(ModuleFocus.NONE, reason)); Unit } }
        if (entry?.valid() == true && requested != ModuleFocus.NONE) {
            focused = entry
            focus = requested
            provider(entry, Unit) { entry.client.input(ModuleInput.FocusChanged(requested, reason)); Unit }
        }
    }

    private fun synchronizeMode() {
        val visible = contentVisible()
        val visibilityChanged = contentWasVisible?.let { it != visible } == true
        contentWasVisible = visible
        if (inputMode != session.mode || visibilityChanged) {
            inputMode = session.mode
            val pinned = hoverHost()?.pinnedInstance
            entries.values.filter { it.instanceId != pinned }.forEach(Entry::retireHover)
            cancelInput()
            entries.values.toList().filter { it.valid() }.forEach { entry -> provider(entry, Unit) { entry.client.invalidated(ModuleInvalidation.MODE_CHANGED) } }
        }
        var geometryChanged = false
        entries.values.toList().filter { it.valid() }.forEach { entry ->
            val bounds = session.visibleModuleView(entry.instanceId)?.contentBounds
            if (bounds != null && (bounds != entry.bounds || entry.variantId != entry.instance.variantId)) {
                entry.bounds = bounds
                entry.variantId = entry.instance.variantId
                geometryChanged = true
            }
        }
        if (geometryChanged) cancelInput(ModuleInvalidation.GEOMETRY_CHANGED)
    }

    private fun contentVisible(): Boolean = session.mode == LayoutMode.USE || keepContentInEdit()

    private fun dispatch(entry: Entry, event: ModuleInput): ModuleInputReply {
        inputWindow = entry
        var acceptsRequests = false
        val reply = try {
            provider(entry, ModuleInputReply(consumed = true)) { entry.client.input(event) }.also { acceptsRequests = inputWindow === entry }
        } finally { inputWindow = null }
        if (!acceptsRequests || !entry.valid()) return ModuleInputReply(consumed = true)
        if (entry.valid() && reply.capturePointer && event is ModuleInput.PointerPressed) capture = event.button to entry
        when (reply.focus) {
            ModuleFocusRequest.KEEP -> Unit
            ModuleFocusRequest.CLEAR -> setFocus(null, ModuleFocus.NONE, ModuleFocusChange.ORDINARY)
            ModuleFocusRequest.KEYBOARD -> setFocus(entry, ModuleFocus.KEYBOARD, ModuleFocusChange.ORDINARY)
            ModuleFocusRequest.TEXT -> setFocus(entry, ModuleFocus.TEXT, ModuleFocusChange.ORDINARY)
        }
        return reply
    }

    // Resolve the entire footprint first. A title, blank native window or missing provider
    // in front must never be skipped while searching for a module or one of its slots.
    private fun baseWindowAt(x: Double, y: Double) =
        session.windowAt(x, y)?.takeIf { it.contentBounds?.contains(x, y) == true }

    private fun hoverAt(x: Double, y: Double) = activeHover()?.takeIf { (entry, projection) ->
        projection.raised?.placement?.body?.contains(x, y) == true && entry.exposed(x, y)
    }

    private fun targetAt(x: Double, y: Double): Entry? {
        if (session.mode != LayoutMode.USE || cancellingInput || !inputAllowed()) return null
        val entry = when (pointerOwner(x, y)) {
            UiSurface.MODULE_HOVER -> hoverAt(x, y)?.takeIf { it.second.hasStock }?.first
            UiSurface.MODULE -> baseWindowAt(x, y)?.let { entries[it.instanceId] }
            else -> null
        } ?: return null
        return entry.takeIf { it.valid() && canUseControls(it) }
    }

    /** A stocked cursor may follow a page change in the same inventory host. */
    private fun canUseControls(entry: Entry) = inputAllowed() && (entry.hasInventory || !cursorHeld())

    private data class SlotControlHit(val entry: Entry, val control: ModuleInventoryProjection.Control)

    private fun activeHover(): Pair<Entry, ModuleInventoryProjection.Current>? = entries.values.firstNotNullOfOrNull { entry ->
        entry.stock?.raised()?.let { entry to it }
    }

    private fun inventoryCapacity(entry: Entry): Int = MAX_DYNAMIC_COLLECTION_CELLS -
        entries.values.filter { it !== entry }.sumOf { it.stock?.reservedCells ?: 0 }

    private fun mayRaise(entry: Entry) = activeHover()?.first?.let { it === entry } != false

    private inner class Entry(val instance: ModuleInstance, val hasInventory: Boolean, cursorOnly: Boolean) : ModuleClientContext {
        // Multiple non-slot views share only the cursor stage, not an endpoint or Slot projection.
        val inventoryOwner: Any = if (cursorOnly) instance.type else this
        var ticking = false
        private val visibilityToken = instance.visibilityToken
        val retiredByMinimize get() = visibilityToken.retiredByMinimize
        private val availabilityToken = availabilityTokens.getValue(instance.type.definition.id)
        override val instanceId = instance.instanceId
        override val typeId = instance.type.definition.id
        override val kind get() = this@ClientModuleRuntime.kind
        override val generation = ++nextGeneration
        var active = true
        lateinit var client: ClientModule
        var contentRevision = 0L
        var bounds = requireNotNull(session.visibleModuleView(instanceId)?.contentBounds)
        var variantId = instance.variantId
        val stock = if (hasInventory && inventoryHost != null)
            ModuleInventoryProjection(instanceId, typeId, ::inventoryView, ::group, ::exposed) {
                if (contentVisible()) hoverHost() else null
            }
        else null

        private fun lifetimeValid() = active && live() && instance.visibilityToken === visibilityToken &&
            instance.type.supports(kind, instance.variantId, instance.size) &&
            availabilityTokens[typeId] === availabilityToken && availabilityStates[typeId] == ModuleAvailability.Available &&
            session.instanceById(instanceId) === instance

        fun valid() = lifetimeValid() && session.isModuleExpanded(instanceId)

        fun exposed(x: Double, y: Double) = WindowComposition.exposed(session.visibleModuleViews, instanceId, x, y)

        private fun clearTooltip() {
            if (pendingTooltip?.owner === this) pendingTooltip = null
        }

        private fun group() = inventoryHost?.group(typeId, inventoryOwner)
        private fun inventoryView(): ModuleView? =
            if (lifetimeValid()) session.visibleModuleView(instanceId) else null

        fun inventoryChanged() {
            if (!hasInventory || !valid()) return
            stock?.stockChanged()
            if (focused === this) setFocus(null, ModuleFocus.NONE, ModuleFocusChange.CANCELLED)
            invalidateContent()
        }

        fun retireHover() { stock?.retireHover() }

        override val inventory: ModuleInventoryPort? = if (hasInventory && inventoryHost != null) object : ModuleInventoryPort {
            override val status get() = if (valid()) inventoryHost.status(typeId, inventoryOwner) else ModuleInventoryStatus.UNAVAILABLE
            override fun snapshot(): ModuleInventorySnapshot? = if (valid()) group()?.snapshot() else null
            override fun hoverArea(axis: ModuleInventoryAxis, lines: Int, controls: Boolean): ModuleInventoryHoverArea? {
                return stock?.offer(axis, lines, controls, { inventoryCapacity(this@Entry) }, { mayRaise(this@Entry) },
                    { slotControlPress?.entry === this@Entry || !inputAllowed() }, pointerOwner,
                    allowed = !rendering && !cancellingInput &&
                        (session.mode == LayoutMode.USE || hoverHost()?.pinnedInstance == instanceId))
            }
            override fun hoveredSlotKey(): String? {
                if (!valid()) return null
                val host = hoverHost() ?: return null
                return inventoryHitAt(host.mouseX, host.mouseY)?.takeIf { it.entry === this@Entry }?.slot?.target?.key
            }
            override fun place(generation: Long, slots: List<ModuleSlotPlacement>): Boolean = place(generation, slots, null)

            override fun place(generation: Long, slots: List<ModuleSlotPlacement>, hover: ModuleInventoryHoverArea?): Boolean {
                if (rendering || cancellingInput || stock == null || !contentVisible()) return false
                val published = stock.publish(generation, slots, hover, { inventoryCapacity(this@Entry) }, { mayRaise(this@Entry) }) {
                    clearTooltip()
                    retirePresses(this@Entry)
                    if (focused === this@Entry) setFocus(null, ModuleFocus.NONE, ModuleFocusChange.CANCELLED)
                    inventoryHost.geometryChanged()
                }
                if (published) slotControlPress?.takeIf {
                    it.entry === this@Entry && stock.current()?.control(it.control.slot) != it.control
                }?.let { retireSlotControlPress() }
                return published
            }
        } else null

        private val underlyingSettings = settingsPort(instanceId)
        override val settings = object : ModuleSettingsPort {
            override fun snapshot(): ModuleSettingsSnapshot? = if (valid()) underlyingSettings?.snapshot() else null
            override fun submit(expectedRevision: Long, schemaVersion: Int, values: Map<String, *>): SettingsCommitResult {
                val failure = when {
                    !onThread() -> SettingsFailure.WRONG_THREAD
                    !valid() -> SettingsFailure.STALE_INSTANCE
                    session.mode != LayoutMode.USE || rendering || cancellingInput || !inputAllowed() || cursorHeld() -> SettingsFailure.READ_ONLY
                    else -> null
                }
                if (failure != null) return SettingsCommitResult.Rejected(SettingsError(failure))
                return underlyingSettings?.submit(expectedRevision, schemaVersion, values)
                    ?: SettingsCommitResult.Rejected(SettingsError(SettingsFailure.READ_ONLY))
            }
        }
        private val underlyingCommands by lazy { commandPort(typeId, ::valid) }
        private val commandAvailability = linkedMapOf<CommandDefinition<*, *>, CommandAvailability>()
        private val requestedCommands = linkedSetOf<CommandDefinition<*, *>>()
        fun warmCommands() {
            requestedCommands.toList().forEach { command -> commandAvailability[command] = underlyingCommands.availability(command) }
        }
        override val commands = object : HostCommandPort {
            override fun <P : Any, R : Any> availability(command: CommandDefinition<P, R>): CommandAvailability {
                if (!valid() || command.moduleType != typeId) return CommandAvailability.Unavailable(CommandRejection.HOST_RETIRED)
                if (!rendering && !cancellingInput && requestedCommands.size < 128) requestedCommands += command
                // A sibling view can start a binding in the same tick. Defer automatic
                // restoration until submission is possible instead of losing its one attempt.
                if (ticking && command.viewBinding && !canUseControls(this@Entry))
                    return CommandAvailability.Unavailable(CommandRejection.HOST_BUSY)
                return commandAvailability[command] ?: CommandAvailability.Unavailable(CommandRejection.UNAVAILABLE)
            }

            override fun <P : Any, R : Any> submit(command: CommandDefinition<P, R>, parameters: P,
                result: (CommandFinal<R>) -> Unit): CommandSubmission {
                if (!valid()) return CommandSubmission.LocalRejected(CommandRejection.HOST_RETIRED)
                val binding = ticking && command.viewBinding && inventory?.status == ModuleInventoryStatus.READY
                if (rendering || cancellingInput || !canUseControls(this@Entry) || !binding && inputWindow !== this@Entry ||
                    session.mode != LayoutMode.USE || command.moduleType != typeId) {
                    return CommandSubmission.LocalRejected(CommandRejection.UNAUTHORIZED)
                }
                return underlyingCommands.submit(command, parameters) { reply -> if (valid()) provider(this@Entry, Unit) { result(reply) } }
            }
        }

        override fun snapshot(): ModuleClientSnapshot? {
            if (!valid()) return null
            val settings = underlyingSettings?.snapshot() ?: ModuleSettingsSnapshot(instance.settings, instance.settingsRevision)
            return ModuleClientSnapshot(instance.size.width, instance.size.height, session.mode, settings,
                contentRevision, if (focused === this) focus else ModuleFocus.NONE, clientTick, instance.variantId,
                contentVisible = contentVisible())
        }
        override fun invalidateContent(): Boolean {
            if (!valid() || cancellingInput) return false
            contentRevision++
            clearTooltip()
            retirePresses(this)
            if (this::client.isInitialized) provider(this, Unit) { client.invalidated(ModuleInvalidation.CONTENT_CHANGED) }
            return true
        }
        override fun openNativePage(open: Runnable): PageOpenResult {
            val rejection = when {
                !onThread() -> PageOpenRejection.WRONG_THREAD
                !valid() -> PageOpenRejection.STALE_CONTEXT
                session.mode != LayoutMode.USE -> PageOpenRejection.EDIT
                rendering || cancellingInput || inputWindow !== this -> PageOpenRejection.NOT_USER_INPUT
                !inputAllowed() || cursorHeld() -> PageOpenRejection.HOST_BUSY
                else -> null
            }
            if (rejection != null) return PageOpenResult.Rejected(rejection)
            cancelInput()
            transitioning = true
            try { return nativePage(open) } finally { transitioning = false }
        }

        fun retire(remember: Boolean = false) {
            if (!active) return
            active = false
            stock?.retire()
            clearTooltip()
            retirePresses(this)
            if (focused === this) { focused = null; focus = ModuleFocus.NONE }
            if (this::client.isInitialized) {
                if (remember) cleanup {
                    client.saveMinimizedState()?.let {
                        minimized[instance] = Minimized(it, it.taskbarLabel, instance.settingsRevision)
                    }
                }
                cleanup { client.invalidated(ModuleInvalidation.RETIRED) }
                cleanup { client.close() }
            }
        }
    }

    /** Token comes from the shared core dispatcher, never a per-screen or gameplay clock. */
    fun tick(clientTick: Long) {
        if (!live()) { suspendContents(); inventoryHost?.synchronize(emptyMap()); return }
        if (!inputAllowed() || cursorHeld() && focused?.hasInventory == false) cancelInput()
        synchronizeAvailability()
        synchronizeMode()
        this.clientTick = clientTick
        // A synchronous layout rollback has settled before this safe tick. Keep failures
        // for the exact still-live lifetime, not retired instances or superseded tokens.
        failedInstances.entries.removeIf { (instance, tokens) ->
            session.instanceById(instance.instanceId) !== instance || instance.visibilityToken !== tokens.first ||
                availabilityTokens[instance.type.definition.id] !== tokens.second
        }
        synchronizeVisibility()
        session.visibleModuleViews.forEach { view ->
            if (!view.type.supports(kind, view.variantId, view.size)) return@forEach
            val registration = registry.find(view.type.definition.id) ?: return@forEach
            if (availabilityStates[registration.type.definition.id] != ModuleAvailability.Available) return@forEach
            val instance = requireNotNull(session.instanceById(view.instanceId))
            val failed = failedInstances[instance]
            if (failed != null && failed.first === instance.visibilityToken && failed.second === availabilityTokens[view.type.definition.id]) return@forEach
            if (view.instanceId !in entries) {
                val entry = Entry(instance, registration.inventory || registration.cursorOnly, registration.cursorOnly)
                entries[view.instanceId] = entry
                val saved = minimized.remove(instance)
                provider(entry, Unit) {
                    entry.client = registration.factory.create(entry)
                    if (saved != null && entry.valid()) entry.client.restoreMinimizedState(saved.state)
                }
            }
        }
        inventoryHost?.synchronize(entries.values.filter { it.hasInventory && it.valid() }.associate { it.typeId to it.inventoryOwner })
        entries.values.toList().forEach { entry -> entry.snapshot()?.let { state -> provider(entry, Unit) {
            entry.warmCommands()
            entry.ticking = true
            try { entry.client.tick(state) } finally { entry.ticking = false }
            if (entry.valid()) entry.warmCommands()
        } } }
    }

    private inline fun forRenderEntries(onlyWindow: String?, draw: (Entry) -> Unit) {
        if (onlyWindow != null) entries[onlyWindow]?.let(draw)
        else session.visibleModuleViews.forEach { entries[it.instanceId]?.let(draw) }
    }

    internal fun render(target: ModuleRenderTarget, mouseX: Double, mouseY: Double, partialTick: Float,
                        onlyWindow: String? = null) {
        // Both hosts call beginFrame once before composing the stack. Only a standalone
        // whole-content pass starts its own frame; later windows must keep earlier tooltips.
        if (onlyWindow == null) beginFrame()
        if (!live()) return
        rendering = true
        try {
            if (synchronizedFrame != frameNumber) {
                synchronizeMode()
                synchronizedFrame = frameNumber
            }
            forRenderEntries(onlyWindow) { entry ->
                val state = entry.snapshot() ?: return@forRenderEntries
                val projection = entry.stock?.current()
                if (projection?.raised != null) return@forRenderEntries
                val bounds = entry.bounds
                provider(entry, Unit) { target.content(bounds) { graphics ->
                    target.inventorySlotBackgrounds(graphics, projection?.slotBackgrounds(onHover = false).orEmpty())
                    entry.client.render(renderFrame(target, entry, state, bounds, graphics, mouseX, mouseY, partialTick) {
                        bounds.contains(mouseX, mouseY) && pointerOwner(mouseX, mouseY) == UiSurface.MODULE
                    })
                } }
            }
        } finally { rendering = false }
    }

    internal fun renderInventoryHover(target: ModuleRenderTarget, part: ModuleInventoryHoverPart,
                                      mouseX: Double, mouseY: Double, partialTick: Float) {
        if (!live()) return
        val (entry, projection) = activeHover() ?: return
        val raised = requireNotNull(projection.raised)
        val hover = raised.placement
        if (part == ModuleInventoryHoverPart.CONTROLS && !projection.hasStock) return
        val state = entry.snapshot() ?: return
        val surface = when (part) {
            ModuleInventoryHoverPart.BACKGROUND -> UiSurface.MODULE_HOVER
            ModuleInventoryHoverPart.CONTROLS -> UiSurface.HOVER_CONTROLS
        }
        rendering = true
        try {
            provider(entry, Unit) {
                if (part == ModuleInventoryHoverPart.BACKGROUND) {
                    target.inventoryFrame(raised.frame(), raised.viewport, projection.slotBackgrounds(onHover = true))
                }
                if (!projection.hasStock) return@provider
                fun ownsHover() = pointerOwner(mouseX, mouseY) == UiSurface.MODULE_HOVER &&
                    entry.stock?.raised()?.raised?.placement == hover
                if (part == ModuleInventoryHoverPart.BACKGROUND) {
                    target.inventoryHover(hover.anchor, hover.anchor, surface) { graphics ->
                        entry.client.render(renderFrame(target, entry, state, hover.anchor, graphics, mouseX, mouseY, partialTick) {
                            ownsHover() && hover.anchor.contains(mouseX, mouseY)
                        })
                    }
                }
                target.inventoryHover(hover.bounds, hover.anchor, surface) { graphics ->
                    val frame = renderFrame(target, entry, state, hover.anchor, graphics, mouseX, mouseY, partialTick) {
                        part == ModuleInventoryHoverPart.CONTROLS && ownsHover() && hover.bounds.contains(mouseX, mouseY)
                    }
                    entry.client.renderInventoryHover(frame, hover.area, part)
                }
            }
            if (part == ModuleInventoryHoverPart.CONTROLS && entry.valid()) {
                // Provider callbacks can invalidate their content; do not paint retired controls afterward.
                val controls = entry.stock?.raised()?.takeIf { it.raised?.placement == hover }?.controls().orEmpty()
                renderSlotControls(target, entry, controls, hover.body, hover.anchor, UiSurface.HOVER_CONTROLS, mouseX, mouseY)
            }
        } finally { rendering = false }
    }

    internal fun renderBaseSlotControls(target: ModuleRenderTarget, mouseX: Double, mouseY: Double,
                                        onlyWindow: String? = null) {
        if (!live() || !contentVisible()) return
        rendering = true
        try {
            forRenderEntries(onlyWindow) { entry ->
                val projection = entry.stock?.current() ?: return@forRenderEntries
                if (projection.raised == null) renderSlotControls(target, entry, projection.controls(), entry.bounds,
                    entry.bounds, UiSurface.CONTROLS, mouseX, mouseY)
            }
        } finally { rendering = false }
    }

    private fun renderSlotControls(target: ModuleRenderTarget, entry: Entry, controls: List<ModuleInventoryProjection.Control>,
                                    clip: UiRect, anchor: UiRect,
                                    surface: UiSurface, mouseX: Double, mouseY: Double) {
        if (controls.isEmpty()) return
        target.inventoryHover(clip, anchor, surface) { graphics ->
            val title = hoverHost()?.titleBounds(entry.instanceId)
            for ((_, hit, control) in controls) {
                if (title?.intersects(hit) == true) continue
                val x = (hit.left - anchor.left).toInt() - 1
                val y = (hit.top - anchor.top).toInt() - 1
                target.inventorySlotControl(graphics, x, y, control)
            }
        }
        val hovered = slotControlAt(mouseX, mouseY)?.takeIf { it.entry === entry } ?: return
        val frame = frameNumber
        pendingTooltip = PendingTooltip(entry) {
            if (frame == frameNumber && slotControlAt(mouseX, mouseY) == hovered) {
                target.tooltip { graphics ->
                    graphics().renderTooltip(Minecraft.getInstance().font, hovered.control.appearance.tooltip, mouseX.toInt(), mouseY.toInt())
                }
            }
        }
    }

    private fun renderFrame(target: ModuleRenderTarget, entry: Entry, state: ModuleClientSnapshot, bounds: UiRect,
                            graphics: () -> GuiGraphics, mouseX: Double, mouseY: Double, partialTick: Float,
                            ownsSurface: () -> Boolean): ModuleRenderFrame {
        val frame = frameNumber
        val ownsPointer = session.mode == LayoutMode.USE && ownsSurface() && targetAt(mouseX, mouseY) === entry
        val hovered = ownsPointer && inventorySlotAt(mouseX, mouseY) == null
        // Native widgets embedded by a provider may test the coordinates themselves.
        // Keep the screen coordinates for tooltip placement, not a live local hover underneath.
        val localX = if (ownsPointer) mouseX - bounds.left else Int.MIN_VALUE.toDouble()
        val localY = if (ownsPointer) mouseY - bounds.top else Int.MIN_VALUE.toDouble()
        var submitted = false
        return ModuleRenderFrame(graphics, state, localX, localY, partialTick, hovered, { tooltip ->
            if (!rendering || submitted || frame != frameNumber || !entry.valid() || !hovered) false
            else {
                submitted = true
                val revision = entry.contentRevision
                pendingTooltip = PendingTooltip(entry) {
                    if (live() && frame == frameNumber && entry.valid() && entry.contentRevision == revision &&
                        session.mode == LayoutMode.USE && entry.instance.variantId == state.variantId &&
                        ownsSurface() && targetAt(mouseX, mouseY) === entry && inventorySlotAt(mouseX, mouseY) == null &&
                        session.visibleModuleView(entry.instanceId)?.contentBounds == bounds) {
                        provider(entry, Unit) { target.tooltip { tooltip.render(it()) } }
                    }
                }
                true
            }
        }, mouseX, mouseY)
    }

    fun renderTooltips() {
        if (!live()) { pendingTooltip = null; return }
        rendering = true
        try {
            synchronizeMode()
            val draw = pendingTooltip?.draw
            pendingTooltip = null
            draw?.invoke()
        } finally { rendering = false }
    }
    fun beginFrame() { pendingTooltip = null; frameNumber++ }

    /** Screen coordinates at the host seam; providers eventually receive local coordinates. */
    fun mousePressed(x: Double, y: Double, button: Int, modifiers: Int = 0): Boolean {
        if (!live()) return false
        synchronizeMode()
        ClientModuleInputRetirement.newMousePress(button)
        if (session.mode != LayoutMode.USE) return false
        if (capture != null || presses.containsKey(button)) return true
        if (slotControlPress != null) {
            if (button == 0) return true
            retireSlotControlPress()
        }
        if (button == 0) slotControlAt(x, y)?.let { control ->
            blurOrdinary()
            slotControlPress = slotControlAt(x, y)?.takeIf { it == control }
            if (slotControlPress == null) ClientModuleInputRetirement.retireMousePress(button)
            return true
        }
        if (inventorySlotAt(x, y) != null) { blurOrdinary(); return false }
        val entry = targetAt(x, y)
        if (focused !== entry) setFocus(null, ModuleFocus.NONE, ModuleFocusChange.ORDINARY)
        if (entry == null) {
            val covered = ownsPointer(x, y)
            if (covered) ClientModuleInputRetirement.retireMousePress(button)
            return covered
        }
        val bounds = requireNotNull(session.visibleModuleView(entry.instanceId)?.contentBounds)
        presses[button] = entry
        dispatch(entry, ModuleInput.PointerPressed(x - bounds.left, y - bounds.top, button, modifiers))
        return true // NotHandled still owns the complete module footprint.
    }
    fun mouseReleased(x: Double, y: Double, button: Int, modifiers: Int = 0): Boolean {
        if (!onThread()) return false
        synchronizeMode()
        if (ClientModuleInputRetirement.consumeMouseRelease(button)) return true
        if (button == 0) slotControlPress?.let { pressed ->
            slotControlPress = null
            if (pressed.control.appearance.enabled && slotControlAt(x, y) == pressed) {
                val target = pressed.control.slot.target
                dispatch(pressed.entry, ModuleInput.SlotControlActivated(target.generation, target.key))
            }
            return true
        }
        val entry = presses.remove(button) ?: return false
        // A drag can leave its owner, but a release over the covered half of the same
        // button must not look like a successful click to a provider using local bounds.
        if ((entry.bounds.contains(x, y) || entry.stock?.raised()?.raised?.placement?.body?.contains(x, y) == true) &&
            targetAt(x, y) !== entry) {
            cancelInput()
            return true
        }
        if (capture?.first == button) capture = null
        if (entry.valid() && canUseControls(entry) && session.mode == LayoutMode.USE) {
            val bounds = session.visibleModuleView(entry.instanceId)?.contentBounds
            if (bounds != null) dispatch(entry, ModuleInput.PointerReleased(x - bounds.left, y - bounds.top, button, modifiers))
        }
        return true
    }

    fun mouseDragged(x: Double, y: Double, button: Int, dragX: Double, dragY: Double, modifiers: Int = 0): Boolean {
        if (!live()) return false
        synchronizeMode()
        if (button == 0 && slotControlPress != null) return true
        val entry = capture?.takeIf { it.first == button }?.second ?: return false
        if (!entry.valid() || !canUseControls(entry) || session.mode != LayoutMode.USE) { retirePresses(entry); return true }
        dispatch(entry, ModuleInput.PointerDragged(x - entry.bounds.left, y - entry.bounds.top, button, dragX, dragY, modifiers))
        return true
    }
    fun mouseScrolled(x: Double, y: Double, scrollX: Double, scrollY: Double, modifiers: Int = 0): Boolean {
        if (!live()) return false
        synchronizeMode()
        if (session.mode != LayoutMode.USE) return false
        retireSlotControlForScroll(scrollX, scrollY)
        val entry = targetAt(x, y) ?: return false
        dispatch(entry, ModuleInput.Scrolled(x - entry.bounds.left, y - entry.bounds.top, scrollX, scrollY, modifiers))
        return true
    }

    fun retireSlotControlForScroll(scrollX: Double, scrollY: Double) {
        if (scrollX != 0.0 || scrollY != 0.0) retireSlotControlPress()
    }

    fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int, mouseX: Double = Double.NaN, mouseY: Double = Double.NaN,
        nativeClose: Boolean = false): Boolean {
        if (!onThread()) return false
        synchronizeMode()
        if (ClientModuleInputRetirement.isRetiredKey(keyCode, scanCode)) return true
        if (!live() || session.mode != LayoutMode.USE) return false
        if (!hasTextFocus && inventorySlotAt(mouseX, mouseY) != null) return false
        val underPointer = targetAt(mouseX, mouseY)
        val entry = focused?.takeIf {
            it.valid() && canUseControls(it) && (focus == ModuleFocus.TEXT || nativeClose ||
                underPointer === it || pointerOwner(mouseX, mouseY) == null)
        } ?: underPointer ?: return false
        keys[keyCode to scanCode] = entry
        val text = focused === entry && focus == ModuleFocus.TEXT
        val pointer = if (underPointer === entry) ModulePointer(mouseX - entry.bounds.left, mouseY - entry.bounds.top) else null
        val reply = dispatch(entry, ModuleInput.KeyPressed(keyCode, scanCode, modifiers, pointer))
        if (nativeClose && !text && !reply.consumed && reply.focus == ModuleFocusRequest.KEEP) {
            keys.remove(keyCode to scanCode)
            cancelInput()
            return false
        }
        if (text && keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE && !reply.consumed) {
            retirePresses(entry)
            setFocus(null, ModuleFocus.NONE, ModuleFocusChange.CANCELLED)
        }
        return true
    }
    fun keyReleased(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (!onThread()) return false
        synchronizeMode()
        if (ClientModuleInputRetirement.consumeKeyRelease(keyCode, scanCode)) return true
        val entry = keys.remove(keyCode to scanCode) ?: return false
        if (entry.valid() && canUseControls(entry) && session.mode == LayoutMode.USE)
            dispatch(entry, ModuleInput.KeyReleased(keyCode, scanCode, modifiers))
        return true
    }
    fun charTyped(character: Char, modifiers: Int): Boolean {
        if (!live()) return false
        synchronizeMode()
        val entry = focused?.takeIf { it.valid() && canUseControls(it) && session.mode == LayoutMode.USE } ?: return false
        dispatch(entry, ModuleInput.CharacterTyped(character, modifiers))
        return true
    }

    fun cancelInput(invalidation: ModuleInvalidation? = null) {
        if (!onThread() || cancellingInput) return
        cancellingInput = true
        try {
            val current = entries.values.toList()
            val unfocusedCapture = capture?.second?.takeUnless { it === focused }
            inputWindow = null
            if (invalidation == ModuleInvalidation.GEOMETRY_CHANGED) {
                val pinned = hoverHost()?.pinnedInstance
                current.filter { it.instanceId != pinned }.forEach(Entry::retireHover)
            }
            current.forEach(::retirePresses)
            pendingTooltip = null
            setFocus(null, ModuleFocus.NONE, ModuleFocusChange.CANCELLED)
            // Ordinary cancellation notifies only the captured module if no focus callback did.
            // It must drop its gesture without a release; do not churn other module content.
            if (invalidation != null) current.filter { it.valid() }.forEach { entry ->
                provider(entry, Unit) { entry.client.invalidated(invalidation) }
            } else unfocusedCapture?.takeIf { it.valid() }?.let { entry ->
                provider(entry, Unit) { entry.client.pointerCaptureCancelled() }
            }
        } finally { cancellingInput = false }
    }
    val hasFocus: Boolean get() = focused?.valid() == true && focus != ModuleFocus.NONE
    val hasTextFocus: Boolean get() = focus == ModuleFocus.TEXT && hasFocus
    val hasPointerCapture: Boolean get() = session.mode == LayoutMode.USE && capture?.second?.valid() == true
    val hasPointerGesture: Boolean get() = session.mode == LayoutMode.USE &&
        (slotControlPress?.entry?.valid() == true || presses.values.any { it.valid() })
    fun blurOrdinary() { if (live()) setFocus(null, ModuleFocus.NONE, ModuleFocusChange.ORDINARY) }
    fun ownsPointer(x: Double, y: Double): Boolean = live() && when (pointerOwner(x, y)) {
        UiSurface.MODULE_HOVER -> hoverAt(x, y) != null
        UiSurface.MODULE -> baseWindowAt(x, y)?.let { registry.find(it.type.definition.id) } != null
        else -> false
    }
    fun inventoryChanged() = entries.values.toList().forEach { it.inventoryChanged() }
    fun inventorySlots(): List<ClientDynamicSlot> = entries.values.flatMap { it.stock?.current()?.slots().orEmpty() }
    fun inventoryRect(slot: ClientDynamicSlot): UiRect? = entries.values.firstOrNull { it.typeId == slot.target.moduleType }
        ?.stock?.current()?.rect(slot)
    fun hoverSurface(): UiSurfaceHit? = activeHover()?.second?.raised?.placement?.body?.let { UiSurfaceHit(UiSurface.MODULE_HOVER, it) }
    fun raisedModule(): String? = activeHover()?.first?.instanceId
    fun hoverOwnsPointer(x: Double, y: Double): Boolean = hoverAt(x, y) != null &&
        pointerOwner(x, y) == UiSurface.MODULE_HOVER
    fun hoverFrameContains(x: Double, y: Double): Boolean =
        activeHover()?.second?.raised?.frame()?.containsSurface(x, y) == true
    fun isHoverSlot(slot: Slot): Boolean = slot is ClientDynamicSlot && activeHover()?.second?.rect(slot) != null
    fun inventorySlotAt(x: Double, y: Double): ClientDynamicSlot? = inventoryHitAt(x, y)?.slot
    fun hoverSlotAt(x: Double, y: Double): ClientDynamicSlot? = inventoryHitAt(x, y, hoverOnly = true)?.slot

    private data class InventoryHit(val entry: Entry, val projection: ModuleInventoryProjection.Current, val slot: ClientDynamicSlot)

    private fun inventoryHitAt(x: Double, y: Double, hoverOnly: Boolean = false): InventoryHit? = when (
        if (session.mode == LayoutMode.USE) pointerOwner(x, y) else null
    ) {
        UiSurface.MODULE_HOVER -> hoverAt(x, y)?.let { (entry, projection) ->
            projection.slotAt(x, y, onHover = true)?.let { InventoryHit(entry, projection, it) }
        }
        UiSurface.MODULE -> if (hoverOnly) null else baseWindowAt(x, y)?.let { entries[it.instanceId] }?.let { entry ->
            val projection = entry.stock?.current()?.takeIf { it.raised == null } ?: return@let null
            projection.slotAt(x, y, onHover = false)?.let { InventoryHit(entry, projection, it) }
        }
        else -> null
    }

    fun inventoryCollectionScope(): List<DynamicSlotGroupRef> {
        if (session.mode != LayoutMode.USE) return emptyList()
        // Occlusion changes only direct hits, including when another window's pane covers a cell.
        return entries.values.mapNotNull { it.stock?.current()?.collection() }
    }

    fun isSlotControlAt(x: Double, y: Double): Boolean = slotControlAt(x, y) != null

    private fun slotControlAt(x: Double, y: Double): SlotControlHit? {
        if (!live() || cancellingInput || session.mode != LayoutMode.USE || !inputAllowed() || cursorHeld()) return null
        // The native stock surface can be withdrawn even while ordinary modules still draw
        // (for example by a modal dismissal or a skipped container render).
        val host = hoverHost() ?: return null
        if (host.gesture || !host.viewport.contains(x, y) || host.protectedAreas.any { it.contains(x, y) }) return null
        val hit = inventoryHitAt(x, y) ?: return null
        return hit.projection.control(hit.slot)?.takeIf { it.bounds.contains(x, y) }?.let { SlotControlHit(hit.entry, it) }
    }
    fun suspendContents() {
        if (!onThread()) return
        cancelInput()
        entries.values.toList().forEach { it.retire() }
        entries.clear()
    }
    override fun close() {
        if (!onThread() || closed) return
        closed = true
        subscriptions.forEach { cleanup { it.close() } }
        subscriptions.clear()
        entries.values.toList().forEach { it.retire() }
        entries.clear()
        minimized.clear()
        failedInstances.clear()
    }
}

/** Observed consumed presses only, retained across runtime/Screen replacement until release. */
internal object ClientModuleInputRetirement {
    private val mouseButtons = mutableSetOf<Int>()
    private val keys = mutableSetOf<Pair<Int, Int>>()
    fun retireMousePress(button: Int) { mouseButtons += button }
    fun keepMouseCapture(captured: Int?, pressed: Int): Boolean {
        if (captured == null) return false
        if (pressed != captured) retireMousePress(pressed)
        return true
    }
    @JvmStatic fun newMousePress(button: Int) { mouseButtons -= button }
    @JvmStatic fun isRetiredMouse(button: Int): Boolean = button in mouseButtons
    @JvmStatic fun consumeMouseRelease(button: Int): Boolean = mouseButtons.remove(button)
    fun retireKey(keyCode: Int, scanCode: Int) { keys += keyCode to scanCode }
    @JvmStatic fun isRetiredKey(keyCode: Int, scanCode: Int): Boolean = keyCode to scanCode in keys
    @JvmStatic fun blocksGameRepeat(keyCode: Int, scanCode: Int, action: Int): Boolean =
        action == org.lwjgl.glfw.GLFW.GLFW_REPEAT && isRetiredKey(keyCode, scanCode)
    @JvmStatic fun consumeKeyRelease(keyCode: Int, scanCode: Int): Boolean = keys.remove(keyCode to scanCode)
    @JvmStatic fun clear() { mouseButtons.clear(); keys.clear() }
}

/**
 * ClientTickEvent.Post invokes this once even while paused or with no expanded modules;
 * every runtime and availability source receives the same token.
 */
internal object ClientModuleDispatcher {
    private var clientTick = 0L
    private val attached = linkedSetOf<ClientModuleRuntime>()
    fun attach(runtime: ClientModuleRuntime) { attached += runtime }
    fun detach(runtime: ClientModuleRuntime) { attached -= runtime }
    @JvmStatic fun tick() = tick(attached.toList())

    fun tick(runtimes: Collection<ClientModuleRuntime>) {
        check(clientTick < Long.MAX_VALUE) { "Client module tick token exhausted" }
        val token = ++clientTick
        val sources = IdentityHashMap<ClientModuleAvailability, Boolean>()
        runtimes.forEach { it.advanceAvailability(token, sources) }
        runtimes.forEach { it.tick(token) }
    }
}

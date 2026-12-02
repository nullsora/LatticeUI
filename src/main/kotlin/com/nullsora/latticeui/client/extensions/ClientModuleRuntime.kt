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
import com.nullsora.latticeui.client.rendering.ModuleAppearances
import com.nullsora.latticeui.client.rendering.ModuleDrawingPlan
import com.nullsora.latticeui.client.rendering.ModuleHoverFrame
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
) : AutoCloseable {
    private val ownerThread = Thread.currentThread()
    private val entries = linkedMapOf<String, Entry>()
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
    private var closed = false
    private var clientTick = 0L
    private var nextGeneration = 0L
    private var inputWindow: Entry? = null
    private var rendering = false
    private var cancellingInput = false
    private var transitioning = false
    private var frameNumber = 0L
    private var pendingTooltip: (() -> Unit)? = null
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
        entries.values.filterNot { it.valid() }.toList().forEach { it.retire(); entries.remove(it.instanceId) }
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
        if (inputMode != session.mode) {
            inputMode = session.mode
            entries.values.forEach(Entry::retireHover)
            cancelInput()
            entries.values.toList().filter { it.valid() }.forEach { entry -> provider(entry, Unit) { entry.client.invalidated(ModuleInvalidation.MODE_CHANGED) } }
        }
        var geometryChanged = false
        entries.values.toList().filter { it.valid() }.forEach { entry ->
            val bounds = session.visibleModuleViews.firstOrNull { it.instanceId == entry.instanceId }?.displayBounds
            if (bounds != null && (bounds != entry.bounds || entry.variantId != entry.instance.variantId)) {
                entry.bounds = bounds
                entry.variantId = entry.instance.variantId
                geometryChanged = true
            }
        }
        if (geometryChanged) cancelInput(ModuleInvalidation.GEOMETRY_CHANGED)
    }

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

    private fun targetAt(x: Double, y: Double): Entry? {
        if (cancellingInput || !inputAllowed()) return null
        when (pointerOwner(x, y)) {
            UiSurface.MODULE_HOVER -> return activeHover()?.takeIf { (entry, hover) ->
                hover.body.contains(x, y) && entry.hasPublishedHover(hover) && canUseControls(entry)
            }?.first
            UiSurface.MODULE -> Unit
            else -> return null
        }
        val view = session.visibleModuleViews.asReversed().firstOrNull { it.displayBounds?.contains(x, y) == true } ?: return null
        return entries[view.instanceId]?.takeIf { it.valid() && canUseControls(it) }
    }

    /** A stocked cursor may follow a page change in the same inventory host. */
    private fun canUseControls(entry: Entry) = inputAllowed() && (entry.hasInventory || !cursorHeld())

    private data class InventoryCell(val bounds: UiRect, val hover: Boolean)
    private data class SlotControlHit(val entry: Entry, val slot: ClientDynamicSlot, val hit: UiRect, val control: ModuleSlotControl)
    private data class HoverFrameKey(
        val body: UiRect,
        val viewport: UiRect,
        val protectedAreas: List<UiRect>,
        val variant: String?,
        val skinRevision: Long,
    )

    private data class InventoryProjection(
        val generation: Long,
        val variant: String?,
        val width: Int,
        val height: Int,
        val cells: Map<String, InventoryCell>,
        val hover: InventoryHoverPlacement?,
    )

    private fun activeHover(): Pair<Entry, InventoryHoverPlacement>? = entries.values.firstNotNullOfOrNull { entry ->
        entry.liveHover()?.let { entry to it }
    }

    private fun inventoryCapacity(entry: Entry): Int = MAX_DYNAMIC_COLLECTION_CELLS -
        entries.values.filter { it !== entry }.sumOf { it.placedCellCount }

    private inner class Entry(val instance: ModuleInstance, val hasInventory: Boolean) : ModuleClientContext {
        private val visibilityToken = instance.visibilityToken
        private val availabilityToken = availabilityTokens.getValue(instance.type.definition.id)
        override val instanceId = instance.instanceId
        override val typeId = instance.type.definition.id
        override val kind get() = this@ClientModuleRuntime.kind
        override val generation = ++nextGeneration
        var active = true
        lateinit var client: ClientModule
        var contentRevision = 0L
        var bounds = requireNotNull(session.visibleModuleViews.first { it.instanceId == instanceId }.displayBounds)
        var variantId = instance.variantId
        private var inventoryProjection: InventoryProjection? = null
        private var stockBackgrounds = emptySet<String>()
        private var slotControls = emptyMap<String, ModuleSlotControl>()
        private var offeredHover: InventoryHoverPlacement? = null
        // Retain the pane as a slotless surface across a stock receipt. A fresh native
        // press must not fall through to a lower slot before the provider's next update.
        private var lastHover: InventoryHoverPlacement? = null
        private var hoverFrame: Pair<HoverFrameKey, ModuleHoverFrame>? = null
        val placedCellCount get() = inventoryProjection?.cells?.size ?: 0

        fun valid() = active && live() && instance.visibilityToken === visibilityToken &&
            instance.type.supports(kind, instance.variantId, instance.size) &&
            availabilityTokens[typeId] === availabilityToken && availabilityStates[typeId] == ModuleAvailability.Available &&
            session.instanceById(instanceId) === instance &&
            session.visibleModuleViews.any { it.instanceId == instanceId }

        private fun group() = inventoryHost?.group(typeId, this)
        private fun projected() = inventoryProjection?.takeIf {
            valid() && group()?.generation == it.generation && it.variant == instance.variantId &&
                it.width == instance.size.width && it.height == instance.size.height
        }
        private fun currentView() = session.visibleModuleViews.firstOrNull { it.instanceId == instanceId }
        private fun currentBounds() = currentView()?.displayBounds
        fun liveHover(): InventoryHoverPlacement? {
            if (session.mode != LayoutMode.USE) return null
            val hover = projected()?.hover ?: lastHover?.takeIf { inventoryProjection == null && valid() && group() != null }
                ?: return null
            val host = hoverHost() ?: return null
            return hover.takeIf { it.anchor == currentBounds() && it.fits(host) }
        }

        fun hasPublishedHover(hover: InventoryHoverPlacement): Boolean = projected()?.hover == hover

        fun drawingFrame(hover: InventoryHoverPlacement, host: ModuleInventoryHoverHost): ModuleHoverFrame? {
            val view = currentView() ?: return null
            val key = HoverFrameKey(hover.body, host.viewport, host.protectedAreas, view.variantId, ModuleAppearances.snapshot.revision)
            hoverFrame?.takeIf { it.first == key }?.let { return it.second }
            return ModuleDrawingPlan.hoverFrame(view, hover.body, host.viewport, host.protectedAreas)
                .also { hoverFrame = key to it }
        }

        fun backgroundCells(includeOverflow: Boolean = false): List<UiRect> {
            if (stockBackgrounds.isEmpty()) return emptyList()
            return projected()?.cells?.mapNotNull { (key, cell) ->
                val rect = cell.bounds
                if (key in stockBackgrounds && (includeOverflow || !cell.hover)) UiRect(rect.left - 1.0, rect.top - 1.0, 18.0, 18.0)
                else null
            }.orEmpty()
        }

        fun projectedSlots(): List<ClientDynamicSlot> {
            val visible = projected() ?: return emptyList()
            val group = group() ?: return emptyList()
            val showHover = visible.hover != null && liveHover() != null
            return visible.cells.mapNotNull { (key, cell) -> if (!cell.hover || showHover) group.slots[key] else null }
        }
        fun cell(slot: ClientDynamicSlot): UiRect? {
            val cell = projectionCell(slot) ?: return null
            if (cell.hover && liveHover() == null) return null
            val bounds = currentBounds() ?: return null
            return cell.bounds.translated(bounds.left, bounds.top)
        }

        private fun projectionCell(slot: ClientDynamicSlot): InventoryCell? {
            if (slot.target.moduleType != typeId) return null
            val projected = projected()?.takeIf { it.generation == slot.target.generation } ?: return null
            return projected.cells[slot.target.key]
        }

        fun inventorySlotAt(x: Double, y: Double, raised: Boolean): ClientDynamicSlot? {
            val projected = projected() ?: return null
            val bounds = currentBounds() ?: return null
            if (!raised && !bounds.contains(x, y)) return null
            val key = projected.cells.entries.firstOrNull { (_, cell) ->
                (raised || !cell.hover) && cell.bounds.contains(x - bounds.left, y - bounds.top)
            }?.key ?: return null
            return group()?.slots?.get(key)?.takeIf { it.isActive }
        }

        fun slotControl(slot: ClientDynamicSlot): SlotControlHit? {
            val control = slotControls[slot.target.key] ?: return null
            if (!slot.isActive) return null
            val rect = cell(slot) ?: return null
            return SlotControlHit(this, slot, UiRect(rect.right - 6, rect.top, 6.0, 6.0), control)
        }

        fun liveSlotControls(): List<SlotControlHit> = if (slotControls.isEmpty()) emptyList()
            else projectedSlots().mapNotNull(::slotControl)

        fun holdsSlot(slot: ClientDynamicSlot): Boolean = projectionCell(slot) != null

        fun inventoryScope(covered: UiRect?): DynamicSlotGroupRef? {
            val projected = projected() ?: return null
            val group = group() ?: return null
            val bounds = currentBounds() ?: return null
            val showHover = projected.hover != null && liveHover() != null
            val active = projected.cells.mapNotNull { (key, cell) ->
                if (group.slots[key]?.isActive != true) return@mapNotNull null
                val visible = if (cell.hover) showHover else covered?.encloses(cell.bounds.translated(bounds.left, bounds.top)) != true
                key.takeIf { visible }
            }
            return if (active.isEmpty()) null else DynamicSlotGroupRef(typeId, projected.generation, active)
        }
        fun inventoryChanged() {
            if (!hasInventory || !valid()) return
            inventoryProjection = null
            slotControls = emptyMap()
            stockBackgrounds = emptySet()
            offeredHover = null
            if (focused === this) setFocus(null, ModuleFocus.NONE, ModuleFocusChange.CANCELLED)
            invalidateContent()
        }

        fun retireHover() {
            offeredHover = null
            lastHover = null
            hoverFrame = null
            val previous = inventoryProjection?.takeIf { it.hover != null } ?: return
            val group = group()
            previous.cells.filterValues { it.hover }.keys.forEach { group?.slots?.get(it)?.decorate(null) }
            inventoryProjection = previous.copy(cells = previous.cells.filterValues { !it.hover }, hover = null)
        }

        private fun planHover(axis: ModuleInventoryAxis, lines: Int, controls: Boolean): InventoryHoverPlacement? {
            if (!valid() || rendering || cancellingInput || session.mode != LayoutMode.USE || group() == null) return null
            val host = hoverHost() ?: return null
            val anchor = currentBounds() ?: return null
            val previous = lastHover?.takeIf { it.anchor == anchor && it.area.axis == axis && it.fits(host) }
            val owner = activeHover()?.first
            if (owner != null && owner !== this) return null
            if (host.gesture || slotControlPress?.entry === this || !inputAllowed()) return previous
            val surface = pointerOwner(host.mouseX, host.mouseY)
            val overStrip = surface == UiSurface.MODULE && anchor.contains(host.mouseX, host.mouseY)
            val overPrevious = previous?.body?.contains(host.mouseX, host.mouseY) == true &&
                (surface == null || surface.z <= UiSurface.MODULE_HOVER.z)
            if (!overStrip && !overPrevious) return null
            return InventoryHoverPlacement.fit(anchor, host, axis, lines, controls, inventoryCapacity(this))
        }

        override val inventory: ModuleInventoryPort? = if (hasInventory && inventoryHost != null) object : ModuleInventoryPort {
            override val status get() = if (valid()) inventoryHost.status(typeId, this@Entry) else ModuleInventoryStatus.UNAVAILABLE
            override fun snapshot(): ModuleInventorySnapshot? = if (valid()) group()?.snapshot() else null
            override fun hoverArea(axis: ModuleInventoryAxis, lines: Int, controls: Boolean): ModuleInventoryHoverArea? {
                offeredHover = planHover(axis, lines, controls)
                return offeredHover?.area
            }
            override fun hoveredSlotKey(): String? {
                if (!valid()) return null
                val host = hoverHost() ?: return null
                return this@ClientModuleRuntime.inventorySlotAt(host.mouseX, host.mouseY)
                    ?.target?.takeIf { it.moduleType == typeId }?.key
            }
            override fun place(generation: Long, slots: List<ModuleSlotPlacement>): Boolean = place(generation, slots, null)

            override fun place(generation: Long, slots: List<ModuleSlotPlacement>, hover: ModuleInventoryHoverArea?): Boolean {
                if (!valid() || rendering || cancellingInput) return false
                val group = group()?.takeIf { it.generation == generation } ?: return false
                if (slots.size > group.slots.size) return false
                // Reserve even temporarily non-hittable placements until replaced or retired.
                if (slots.size > inventoryCapacity(this@Entry)) return false
                val placement = if (hover == null) null else {
                    offeredHover?.takeIf {
                        it.area == hover && it.anchor == currentBounds() && session.mode == LayoutMode.USE &&
                            hoverHost()?.let(it::fits) == true && activeHover()?.first?.let { owner -> owner === this@Entry } != false
                    } ?: return false
                }
                offeredHover = null
                val base = UiRect(0.0, 0.0, instance.size.width.toDouble(), instance.size.height.toDouble())
                val extra = placement?.localStockBounds
                val cells = linkedMapOf<String, InventoryCell>()
                for (slot in slots) {
                    if (slot.key !in group.slots || slot.key in cells) return false
                    val rect = UiRect(slot.x.toDouble(), slot.y.toDouble(), 16.0, 16.0)
                    val inHover = !base.encloses(rect)
                    if (inHover && extra?.encloses(rect) != true || cells.values.any { it.bounds.intersects(rect) }) return false
                    cells[slot.key] = InventoryCell(rect, inHover)
                }
                val next = InventoryProjection(generation, instance.variantId, instance.size.width, instance.size.height, cells, placement)
                if (inventoryProjection != next) {
                    // A cursor can open the pane before a press, but a native drag must
                    // finish on the exact same real slots, even if the provider asks to move them.
                    if (inventoryProjection?.hover != null && hoverHost()?.gesture == true && liveHover() != null) return false
                    inventoryProjection?.cells?.keys?.forEach { group.slots[it]?.decorate(null) }
                    inventoryProjection = next
                    pendingTooltip = null
                    retirePresses(this@Entry)
                    if (focused === this@Entry) setFocus(null, ModuleFocus.NONE, ModuleFocusChange.CANCELLED)
                    inventoryHost.geometryChanged()
                }
                lastHover = placement
                stockBackgrounds = slots.filter { it.appearance?.standardBackground == true }.mapTo(hashSetOf()) { it.key }
                slotControls = slots.mapNotNull { slot ->
                    slot.control?.let { slot.key to it.copy(tooltip = it.tooltip.copy()) }
                }.toMap()
                slotControlPress?.takeIf { it.entry === this@Entry && slotControl(it.slot) != it }?.let { retireSlotControlPress() }
                slots.forEach { group.slots.getValue(it.key).decorate(it.appearance) }
                return true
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
                return commandAvailability[command] ?: CommandAvailability.Unavailable(CommandRejection.UNAVAILABLE)
            }

            override fun <P : Any, R : Any> submit(command: CommandDefinition<P, R>, parameters: P,
                result: (CommandFinal<R>) -> Unit): CommandSubmission {
                if (!valid()) return CommandSubmission.LocalRejected(CommandRejection.HOST_RETIRED)
                if (rendering || cancellingInput || !canUseControls(this@Entry) || inputWindow !== this@Entry ||
                    session.mode != LayoutMode.USE || command.moduleType != typeId) {
                    return CommandSubmission.LocalRejected(CommandRejection.UNAUTHORIZED)
                }
                return underlyingCommands.submit(command, parameters) { reply -> if (valid()) provider(this@Entry, Unit) { result(reply) } }
            }
        }

        override fun snapshot(): ModuleClientSnapshot? {
            if (!valid()) return null
            val settings = settings.snapshot() ?: ModuleSettingsSnapshot(instance.settings, instance.settingsRevision)
            return ModuleClientSnapshot(instance.size.width, instance.size.height, session.mode, settings,
                contentRevision, if (focused === this) focus else ModuleFocus.NONE, clientTick, instance.variantId)
        }
        override fun invalidateContent(): Boolean {
            if (!valid() || cancellingInput) return false
            contentRevision++
            pendingTooltip = null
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

        fun retire() {
            if (!active) return
            active = false
            inventoryProjection = null
            slotControls = emptyMap()
            stockBackgrounds = emptySet()
            offeredHover = null
            lastHover = null
            hoverFrame = null
            pendingTooltip = null
            retirePresses(this)
            if (focused === this) { focused = null; focus = ModuleFocus.NONE }
            if (this::client.isInitialized) {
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
        entries.values.filterNot { it.valid() }.toList().forEach { it.retire(); entries.remove(it.instanceId) }
        session.visibleModuleViews.forEach { view ->
            if (!view.type.supports(kind, view.variantId, view.size)) return@forEach
            val registration = registry.find(view.type.definition.id) ?: return@forEach
            if (availabilityStates[registration.type.definition.id] != ModuleAvailability.Available) return@forEach
            val instance = requireNotNull(session.instanceById(view.instanceId))
            val failed = failedInstances[instance]
            if (failed != null && failed.first === instance.visibilityToken && failed.second === availabilityTokens[view.type.definition.id]) return@forEach
            if (view.instanceId !in entries) {
                val entry = Entry(instance, registration.inventory)
                entries[view.instanceId] = entry
                provider(entry, Unit) { entry.client = registration.factory.create(entry) }
            }
        }
        inventoryHost?.synchronize(entries.values.filter { it.hasInventory && it.valid() }.associateBy { it.typeId })
        entries.values.toList().forEach { entry -> entry.snapshot()?.let { state -> provider(entry, Unit) {
            entry.warmCommands(); entry.client.tick(state); if (entry.valid()) entry.warmCommands()
        } } }
    }

    internal fun render(target: ModuleRenderTarget, mouseX: Double, mouseY: Double, partialTick: Float) {
        pendingTooltip = null
        frameNumber++
        if (!live()) return
        rendering = true
        try {
            synchronizeMode()
            val raised = activeHover()?.first
            entries.values.toList().forEach { entry ->
                if (entry === raised) return@forEach
                val state = entry.snapshot() ?: return@forEach
                val bounds = entry.bounds
                provider(entry, Unit) { target.content(bounds) { graphics ->
                    target.inventorySlotBackgrounds(graphics, entry.backgroundCells())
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
        val (entry, hover) = activeHover() ?: return
        val host = hoverHost() ?: return
        if (part == ModuleInventoryHoverPart.CONTROLS && !entry.hasPublishedHover(hover)) return
        val state = entry.snapshot() ?: return
        val surface = when (part) {
            ModuleInventoryHoverPart.BACKGROUND -> UiSurface.MODULE_HOVER
            ModuleInventoryHoverPart.CONTROLS -> UiSurface.HOVER_CONTROLS
        }
        rendering = true
        try {
            provider(entry, Unit) {
                val published = entry.hasPublishedHover(hover)
                if (part == ModuleInventoryHoverPart.BACKGROUND) {
                    entry.drawingFrame(hover, host)?.let { frame ->
                        val cells = if (published) entry.backgroundCells(includeOverflow = true).map {
                            it.translated(hover.anchor.left, hover.anchor.top)
                        } else emptyList()
                        target.inventoryFrame(frame, host.viewport, cells)
                    }
                }
                if (!published) return@provider
                if (part == ModuleInventoryHoverPart.BACKGROUND) {
                    target.inventoryHover(hover.anchor, hover.anchor, surface) { graphics ->
                        entry.client.render(renderFrame(target, entry, state, hover.anchor, graphics, mouseX, mouseY, partialTick) {
                            pointerOwner(mouseX, mouseY) == UiSurface.MODULE_HOVER &&
                                entry.liveHover() == hover && hover.anchor.contains(mouseX, mouseY)
                        })
                    }
                }
                target.inventoryHover(hover.bounds, hover.anchor, surface) { graphics ->
                    val frame = renderFrame(target, entry, state, hover.anchor, graphics, mouseX, mouseY, partialTick) {
                        part == ModuleInventoryHoverPart.CONTROLS && pointerOwner(mouseX, mouseY) == UiSurface.MODULE_HOVER &&
                            entry.liveHover() == hover && hover.bounds.contains(mouseX, mouseY)
                    }
                    entry.client.renderInventoryHover(frame, hover.area, part)
                }
            }
            if (part == ModuleInventoryHoverPart.CONTROLS && entry.valid()) {
                renderSlotControls(target, entry, hover.body, hover.anchor, UiSurface.HOVER_CONTROLS, mouseX, mouseY)
            }
        } finally { rendering = false }
    }

    internal fun renderBaseSlotControls(target: ModuleRenderTarget, mouseX: Double, mouseY: Double) {
        if (!live() || session.mode != LayoutMode.USE) return
        val raised = activeHover()?.first
        rendering = true
        try {
            entries.values.forEach { entry ->
                if (entry !== raised && entry.valid())
                    renderSlotControls(target, entry, entry.bounds, entry.bounds, UiSurface.CONTROLS, mouseX, mouseY)
            }
        } finally { rendering = false }
    }

    private fun renderSlotControls(target: ModuleRenderTarget, entry: Entry, clip: UiRect, anchor: UiRect,
                                   surface: UiSurface, mouseX: Double, mouseY: Double) {
        val controls = entry.liveSlotControls()
        if (controls.isEmpty()) return
        target.inventoryHover(clip, anchor, surface) { graphics ->
            for ((_, _, hit, control) in controls) {
                val x = (hit.left - anchor.left).toInt() - 1
                val y = (hit.top - anchor.top).toInt() - 1
                target.inventorySlotControl(graphics, x, y, control)
            }
        }
        val hovered = slotControlAt(mouseX, mouseY)?.takeIf { it.entry === entry } ?: return
        val frame = frameNumber
        pendingTooltip = {
            if (frame == frameNumber && slotControlAt(mouseX, mouseY) == hovered) {
                target.tooltip { graphics ->
                    graphics().renderTooltip(Minecraft.getInstance().font, hovered.control.tooltip, mouseX.toInt(), mouseY.toInt())
                }
            }
        }
    }

    private fun renderFrame(target: ModuleRenderTarget, entry: Entry, state: ModuleClientSnapshot, bounds: UiRect,
                            graphics: () -> GuiGraphics, mouseX: Double, mouseY: Double, partialTick: Float,
                            ownsSurface: () -> Boolean): ModuleRenderFrame {
        val frame = frameNumber
        val hovered = session.mode == LayoutMode.USE && ownsSurface() && targetAt(mouseX, mouseY) === entry &&
            inventorySlotAt(mouseX, mouseY) == null
        var submitted = false
        return ModuleRenderFrame(graphics, state, mouseX - bounds.left, mouseY - bounds.top, partialTick, hovered, { tooltip ->
            if (!rendering || submitted || frame != frameNumber || !entry.valid() || !hovered) false
            else {
                submitted = true
                val revision = entry.contentRevision
                pendingTooltip = {
                    if (live() && frame == frameNumber && entry.valid() && entry.contentRevision == revision &&
                        session.mode == LayoutMode.USE && entry.instance.variantId == state.variantId &&
                        ownsSurface() && targetAt(mouseX, mouseY) === entry && inventorySlotAt(mouseX, mouseY) == null &&
                        session.visibleModuleViews.firstOrNull { it.instanceId == entry.instanceId }?.displayBounds == bounds) {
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
            val draw = pendingTooltip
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
            val covered = when (pointerOwner(x, y)) {
                UiSurface.MODULE_HOVER -> hoverSurface()?.bounds?.contains(x, y) == true
                UiSurface.MODULE -> session.visibleModuleViews.any {
                    registry.find(it.type.definition.id) != null && it.displayBounds?.contains(x, y) == true
                }
                else -> false
            }
            if (covered) ClientModuleInputRetirement.retireMousePress(button)
            return covered
        }
        val view = session.visibleModuleViews.single { it.instanceId == entry.instanceId }
        val bounds = requireNotNull(view.displayBounds)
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
            if (pressed.control.enabled && slotControlAt(x, y) == pressed) {
                val target = pressed.slot.target
                dispatch(pressed.entry, ModuleInput.SlotControlActivated(target.generation, target.key))
            }
            return true
        }
        val entry = presses.remove(button) ?: return false
        if (capture?.first == button) capture = null
        if (entry.valid() && canUseControls(entry) && session.mode == LayoutMode.USE) {
            val bounds = session.visibleModuleViews.firstOrNull { it.instanceId == entry.instanceId }?.displayBounds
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
        val entry = focused?.takeIf { it.valid() && canUseControls(it) } ?: targetAt(mouseX, mouseY) ?: return false
        keys[keyCode to scanCode] = entry
        val text = focused === entry && focus == ModuleFocus.TEXT
        val pointer = if (targetAt(mouseX, mouseY) === entry) ModulePointer(mouseX - entry.bounds.left, mouseY - entry.bounds.top) else null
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
            if (invalidation == ModuleInvalidation.GEOMETRY_CHANGED) current.forEach(Entry::retireHover)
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
    fun ownsPointer(x: Double, y: Double): Boolean = live() &&
        (hoverSurface()?.bounds?.contains(x, y) == true || session.visibleModuleViews.any {
            registry.find(it.type.definition.id) != null && it.displayBounds?.contains(x, y) == true
        })
    fun inventoryChanged() = entries.values.toList().forEach { it.inventoryChanged() }
    fun inventorySlots(): List<ClientDynamicSlot> = entries.values.flatMap(Entry::projectedSlots)
    fun inventoryRect(slot: ClientDynamicSlot): UiRect? = entries.values.firstNotNullOfOrNull { it.cell(slot) }
    fun hoverSurface(): UiSurfaceHit? = activeHover()?.second?.let { UiSurfaceHit(UiSurface.MODULE_HOVER, it.body) }
    fun raisedModule(): String? = activeHover()?.first?.instanceId
    fun hoverFrameContains(x: Double, y: Double): Boolean {
        val (entry, hover) = activeHover() ?: return false
        return hoverHost()?.let { entry.drawingFrame(hover, it)?.containsSurface(x, y) } == true
    }
    fun isHoverSlot(slot: Slot): Boolean = slot is ClientDynamicSlot && activeHover()?.first?.holdsSlot(slot) == true
    fun inventorySlotAt(x: Double, y: Double): ClientDynamicSlot? = when (pointerOwner(x, y)) {
        UiSurface.MODULE_HOVER -> activeHover()?.takeIf { it.second.body.contains(x, y) }?.first?.inventorySlotAt(x, y, true)
        UiSurface.MODULE -> entries.values.firstNotNullOfOrNull { it.inventorySlotAt(x, y, false) }
        else -> null
    }
    fun inventoryCollectionScope(): List<DynamicSlotGroupRef> {
        val hover = activeHover()
        return entries.values.mapNotNull { it.inventoryScope(hover?.takeUnless { (entry, _) -> entry === it }?.second?.body) }
    }

    fun isSlotControlAt(x: Double, y: Double): Boolean = slotControlAt(x, y) != null

    private fun slotControlAt(x: Double, y: Double): SlotControlHit? {
        if (!live() || cancellingInput || session.mode != LayoutMode.USE || !inputAllowed() || cursorHeld()) return null
        // The native stock surface can be withdrawn even while ordinary modules still draw
        // (for example by a modal dismissal or a skipped container render).
        val host = hoverHost() ?: return null
        if (host.gesture || !host.viewport.contains(x, y) || host.protectedAreas.any { it.contains(x, y) }) return null
        val slot = inventorySlotAt(x, y) ?: return null
        return entries.values.firstOrNull { it.typeId == slot.target.moduleType }?.slotControl(slot)
            ?.takeIf { it.hit.contains(x, y) }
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
        failedInstances.clear()
    }
}

/** Observed consumed presses only, retained across runtime/Screen replacement until release. */
internal object ClientModuleInputRetirement {
    private val mouseButtons = mutableSetOf<Int>()
    private val keys = mutableSetOf<Pair<Int, Int>>()
    fun retireMousePress(button: Int) { mouseButtons += button }
    @JvmStatic fun newMousePress(button: Int) { mouseButtons -= button }
    @JvmStatic fun consumeMouseRelease(button: Int): Boolean = mouseButtons.remove(button)
    fun retireKey(keyCode: Int, scanCode: Int) { keys += keyCode to scanCode }
    @JvmStatic fun isRetiredKey(keyCode: Int, scanCode: Int): Boolean = keyCode to scanCode in keys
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

package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.client.carried.ClientCarriedAccess
import com.nullsora.latticeui.api.client.carried.ClientCarriedAction
import com.nullsora.latticeui.api.client.carried.ClientCarriedContainers
import com.nullsora.latticeui.api.client.carried.ClientCarriedSprite
import com.nullsora.latticeui.api.client.carried.ClientCarriedView
import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlot
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlots
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.rendering.InventorySlotGeometry
import com.nullsora.latticeui.client.rendering.LatticeModuleRenderer
import com.nullsora.latticeui.client.rendering.ModuleFrameExtension
import com.nullsora.latticeui.client.rendering.NativeUiPath
import com.nullsora.latticeui.client.rendering.TextureQuad
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.client.rendering.WindowComposition
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedGrid
import com.nullsora.latticeui.client.session.CarriedUpgradeRail
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.theme.UiColors
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedSlotRole
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import com.mojang.logging.LogUtils
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.Slot
import kotlin.math.roundToInt

/** One projection for background cells, native Slot hits, the scroll track, and page controls. */
internal class CarriedPageSurface(
    private val layout: LayoutSession,
    private val tabs: CarriedContainerTabs,
    private val enabled: () -> Boolean,
    private val busy: () -> Boolean,
    private val valid: (State) -> Boolean,
    private val pointerOwner: (Double, Double) -> UiSurface?,
    private val refresh: () -> Unit,
    private val onPress: () -> Unit,
    private val onHoverWithdrawn: () -> Unit,
) {
    private class Binding(val stock: ClientDynamicSlots.CarriedGroup, val view: ClientCarriedView) {
        val storage = stock.stock.slots.filter { it.role == CarriedSlotRole.STORAGE }
        val upgrades = stock.stock.slots.filter { it.role == CarriedSlotRole.UPGRADE }
        val general = view.actions.filter { it.upgradeSlot == null }.take(CarriedGrid.MAX_BUTTONS)
    }
    private data class Patch(val cell: UiRect, val item: UiRect, val slot: ClientDynamicSlot)
    private data class Button(val bounds: UiRect, val action: ClientCarriedAction)
    private data class Expansion(val id: CarriedPageId, val instance: String, val anchor: UiRect,
        val rail: CarriedUpgradeRail, val first: Int = 0)
    private data class Surface(val id: CarriedPageId, val instance: String, val binding: Binding,
        val area: UiRect, val moduleTop: Double, val storage: UiRect, val track: UiRect, val thumb: UiRect, val maxRow: Int,
        val row: Int, val patches: List<Patch>, val buttons: List<Button>) {
        val cells = sheet(binding.view.skin.slot, patches)
    }
    private class Raised(val expansion: Expansion, val binding: Binding) {
        val patches = binding.upgrades.drop(expansion.first).take(expansion.rail.capacity).mapIndexed { index, upgrade ->
            val cell = expansion.rail.cell(index)
            Patch(cell, InventorySlotGeometry.slot(cell, 0, 0), binding.stock.group.slots.getValue(upgrade.slot.key))
        }
        val cells = sheet(binding.view.skin.slot, patches)
        val buttons = patches.mapNotNull { patch ->
            binding.view.actions.singleOrNull { it.upgradeSlot == patch.slot.target.key }?.let {
                Button(UiRect(patch.cell.left - 6, patch.cell.top + 3, 6.0, 12.0), it)
            }
        }
        val hit = UiSurfaceHit(UiSurface.MODULE_HOVER, expansion.rail.bounds)
        val frame = ModuleFrameExtension(expansion.instance, expansion.rail.bounds)
        val items = patches.associate { it.slot to it.item }
        val activeItems = items.keys.filterTo(hashSetOf()) { it.isActive }
    }
    private companion object {
        fun sheet(sprite: ClientCarriedSprite, patches: List<Patch>) =
            patches.map { TextureQuad(it.cell, sprite.u, sprite.v, texture = sprite.texture,
                textureWidth = 256, textureHeight = 256, sourceWidth = sprite.width.toDouble(), sourceHeight = sprite.height.toDouble()) }
    }
    private data class Capture(val mouseButton: Int, val target: Hit?)
    private data class Hit(val id: CarriedPageId, val binding: Binding, val bounds: UiRect, val action: ClientCarriedAction?,
        val groupRevision: Long, val layoutRevision: Long)

    private val bindings = mutableMapOf<CarriedPageId, Binding>()
    private var surfaces = emptyList<Surface>()
    private var waiting = emptyMap<String, UiRect>()
    private var items = emptyMap<ClientDynamicSlot, UiRect>()
    private var owners = emptyMap<ClientDynamicSlot, String>()
    private var activeItems = emptySet<ClientDynamicSlot>()
    private var raised: Raised? = null
        set(value) {
            val withdrawn = field != null && value == null
            field = value
            if (withdrawn) onHoverWithdrawn()
        }
    private var capture: Capture? = null
    val hasCapture get() = capture != null
    fun keepCapture(button: Int) = ClientModuleInputRetirement.keepMouseCapture(capture?.mouseButton, button)
    fun retirePress(): Int? = capture?.mouseButton.also { capture = null; raised = null }
    fun slots(): Set<ClientDynamicSlot> = raised?.let { items.keys + it.items.keys } ?: items.keys
    fun rect(slot: ClientDynamicSlot): UiRect? = items[slot] ?: raised?.items?.get(slot)
    fun windowOf(slot: ClientDynamicSlot): String? = owners[slot] ?: raised?.takeIf { slot in it.items }?.expansion?.instance
    fun slotAt(x: Double, y: Double): ClientDynamicSlot? {
        if (!enabled() || layout.mode != LayoutMode.USE) return null
        if (hoverOwnsPointer(x, y)) return hoverSlotAt(x, y)
        if (pointerOwner(x, y) != UiSurface.MODULE) return null
        return surfaceAt(x, y)?.patches?.firstOrNull { it.slot.isActive && it.item.contains(x, y) }?.slot
    }
    private fun surfaceAt(x: Double, y: Double): Surface? {
        val id = layout.windowAt(x, y)?.instanceId ?: return null
        return surfaces.firstOrNull { it.instance == id && it.area.contains(x, y) }
    }
    val hoverSurface get() = raised?.hit
    val frameExtension get() = raised?.frame
    fun isHoverSlot(slot: Slot) = slot is ClientDynamicSlot && raised?.items?.containsKey(slot) == true
    fun hoverSlotAt(x: Double, y: Double) = if (hoverOwnsPointer(x, y))
        raised?.patches?.firstOrNull { it.slot.isActive && it.item.contains(x, y) }?.slot else null
    fun hoverOwnsPointer(x: Double, y: Double) = hoverSurface?.bounds?.contains(x, y) == true &&
        enabled() && layout.mode == LayoutMode.USE &&
        frameExtension?.let { WindowComposition.exposed(layout.visibleModuleViews, it.instanceId, x, y) } == true &&
        pointerOwner(x, y) == UiSurface.MODULE_HOVER
    fun dragging(button: Int) = capture?.mouseButton == button

    enum class Failure(val noticeKey: String) {
        UNAVAILABLE("screen.latticeui.carried_container.unavailable"),
        NO_ROOM("screen.latticeui.carried_container.no_room"),
    }

    fun reconcile(mirror: ClientDynamicSlots?, fail: (CarriedPageId, Failure) -> Unit, reshaped: (String, String) -> Unit): Boolean {
        val previousItems = items
        val previousActive = activeItems
        val previousRail = raised
        val grants = tabs.accesses
        bindings.keys.retainAll(grants.keys)
        for ((id, grant) in grants) {
            if (grant.kind != CarriedKind.EXTENSION) continue
            val old = bindings[id]
            val current = mirror?.carried(id.token)
            if (current == null) {
                bindings.remove(id)
                tabs.markViewportUnavailable(id)
                continue
            }
            if (old != null && (current === old.stock || current.group === old.stock.group &&
                    current.stock.metadata.contentEquals(old.stock.stock.metadata))) continue
            val stock = current.stock
            val binding = ClientCarriedContainers.binding(stock.descriptor.family)
            val presentation = binding?.presentations?.get(stock.descriptor.presentation)
            val view = try {
                presentation?.describe?.invoke(ClientCarriedAccess(id.token, stock.generation, stock.metadata.copyOf()))
            } catch (failure: Throwable) {
                if (failure !is Exception && failure !is LinkageError) throw failure
                LogUtils.getLogger().warn("Could not describe carried page {}", stock.descriptor, failure)
                null
            }
            val group = tabs.groupForPage(id) ?: continue
            val before = layout.captureModulePresentation(group.instanceId)
            val count = stock.slots.count { it.role == CarriedSlotRole.STORAGE }
            if (view == null) {
                bindings.remove(id)
                fail(id, Failure.UNAVAILABLE)
                continue
            }
            if (!tabs.updateViewport(id, stock.descriptor, stock.generation, count, stock.slots.size - count)) {
                bindings.remove(id)
                fail(id, Failure.NO_ROOM)
                continue
            }
            bindings[id] = Binding(current, view.copy(actions = view.actions.toList()))
            val after = tabs.groupForPage(id)?.instanceId ?: continue
            if (group.instanceId != after || before != layout.captureModulePresentation(after)) reshaped(group.instanceId, after)
        }
        project()
        return previousItems != items || previousActive != activeItems ||
            previousRail?.items != raised?.items || previousRail?.activeItems != raised?.activeItems
    }

    fun project() {
        if (!enabled()) {
            raised = null
            surfaces = emptyList()
            waiting = emptyMap()
            items = emptyMap()
            owners = emptyMap()
            activeItems = emptySet()
            return
        }
        surfaces = layout.visibleModuleViews.mapNotNull { module ->
            val id = tabs.group(module.instanceId)?.current ?: return@mapNotNull null
            val view = tabs.viewport(id) ?: return@mapNotNull null
            val binding = bindings[id]?.takeIf { it.stock.stock.generation == view.generation } ?: return@mapNotNull null
            val area = module.contentBounds ?: return@mapNotNull null
            val grid = view.grid(module.size)
            val storage = grid.storage(area)
            val track = grid.track(area, binding.general.size)
            val maxRow = grid.maxRow(view.total)
            val thumbHeight = (track.height * grid.rows / (grid.rows + maxRow)).roundToInt().coerceAtLeast(6).toDouble()
            val offset = if (maxRow == 0) 0.0 else (track.height - thumbHeight) * view.row / maxRow
            val thumb = UiRect(track.left + 1, track.top + offset.roundToInt(), track.width - 2, thumbHeight)
            val slots = binding.stock.group.slots
            val storageSlots = binding.storage
            fun patch(cell: UiRect, key: String) = Patch(cell, InventorySlotGeometry.slot(cell, 0, 0), slots.getValue(key))
            val visible = grid.visible(storageSlots.size, view.row)
            val patches = buildList {
                visible.forEachIndexed { index, local ->
                    val cell = InventorySlotGeometry.cell(index % grid.columns, index / grid.columns)
                    add(patch(cell.copy(left = storage.left + cell.left, top = storage.top + cell.top),
                        storageSlots[local].slot.key))
                }
            }
            val buttons = binding.general.mapIndexed { index, action -> Button(grid.button(area, index), action) }
            Surface(id, module.instanceId, binding, area, requireNotNull(module.displayBounds).top,
                storage, track, thumb, maxRow, view.row, patches, buttons)
        }
        raised = raised?.takeIf { layout.mode == LayoutMode.USE }?.let { pane ->
            val current = surfaces.firstOrNull { it.id == pane.expansion.id && it.instance == pane.expansion.instance &&
                it.area == pane.expansion.anchor &&
                it.binding.upgrades.size == pane.binding.upgrades.size } ?: return@let null
            if (current.binding === pane.binding && pane.items.keys.all { it.isActive == (it in pane.activeItems) }) pane
            else Raised(pane.expansion, current.binding)
        }
        items = surfaces.flatMap(Surface::patches).associate { it.slot to it.item }
        owners = buildMap { surfaces.forEach { surface -> surface.patches.forEach { put(it.slot, surface.instance) } } }
        activeItems = items.keys.filterTo(hashSetOf()) { it.isActive }
        val presenting = surfaces.mapTo(hashSetOf(), Surface::instance)
        waiting = layout.visibleModuleViews.filter { it.instanceId !in presenting &&
            tabs.group(it.instanceId)?.current?.let(tabs::page)?.kind == CarriedKind.EXTENSION }
            .mapNotNull { view -> view.contentBounds?.let { view.instanceId to it } }.toMap()
    }

    /** Only the side pane is raised. The underlying storage window and its slot coordinates stay fixed. */
    fun updateHover(x: Double, y: Double, viewport: UiRect, obstacles: List<UiRect>, allowed: Boolean,
                    gesture: Boolean, title: (String) -> UiRect?) {
        if (!allowed || surfaces.isEmpty() || !enabled() || layout.mode != LayoutMode.USE) {
            raised = null
            return
        }
        // Vanilla resolves the release target again. Even a transient notice must not move
        // the real slot under a held pointer; forced withdrawal cancels its native callbacks.
        if (gesture || hasCapture) return
        val old = raised
        val retained = old?.let { pane -> surfaces.firstOrNull { it.id == pane.expansion.id }?.takeIf {
            hoverOwnsPointer(x, y) || title(it.instance)?.contains(x, y) == true &&
                pointerOwner(x, y) in setOf(UiSurface.MODULE_TITLE, UiSurface.HOVER_TITLE)
        } }
        val surface = retained ?: surfaceAt(x, y)
            ?.takeIf { pointerOwner(x, y) == UiSurface.MODULE }
        val rail = surface?.let { CarriedUpgradeRail.fit(it.area, it.binding.upgrades.size, viewport, obstacles, it.moduleTop) }
        if (surface == null || rail == null) { raised = null; return }
        if (old?.binding === surface.binding && old.expansion.rail == rail) return
        raised = Raised(Expansion(surface.id, surface.instance, surface.area, rail), surface.binding)
    }

    fun wheel(x: Double, y: Double, amount: Double): Boolean {
        if (!enabled() || layout.mode != LayoutMode.USE) return false
        val pane = raised
        if (pane != null && hoverOwnsPointer(x, y)) {
            val offset = pane.expansion
            val limit = (pane.binding.upgrades.size - offset.rail.capacity).coerceAtLeast(0)
            if (limit > 0 && amount.isFinite() && amount != 0.0 && !hasCapture && !busy() &&
                tabs.page(offset.id)?.let(valid) == true) {
                val first = (offset.first + if (amount > 0) -1 else 1).coerceIn(0, limit)
                if (first != offset.first) {
                    raised = Raised(offset.copy(first = first), pane.binding)
                    refresh()
                }
            }
            return true
        }
        if (pointerOwner(x, y) != UiSurface.MODULE) return false
        val surface = surfaceAt(x, y)?.takeIf { it.storage.contains(x, y) || it.track.contains(x, y) } ?: return false
        if (capture == null && tabs.page(surface.id)?.let(valid) == true &&
            tabs.scroll(surface.instance, amount, busy())) refreshProjection()
        return true
    }

    private fun hit(x: Double, y: Double): Hit? {
        if (!enabled() || layout.mode != LayoutMode.USE) return null
        val pane = raised
        if (pane != null && hoverOwnsPointer(x, y)) {
            val button = pane.buttons.firstOrNull { it.bounds.contains(x, y) } ?: return null
            return Hit(pane.expansion.id, pane.binding, button.bounds, button.action, tabs.revision, layout.layoutRevision)
        }
        if (pointerOwner(x, y) != UiSurface.MODULE) return null
        val surface = surfaceAt(x, y) ?: return null
        if (surface.track.contains(x, y)) return Hit(surface.id, surface.binding, surface.track, null, tabs.revision, layout.layoutRevision)
        val button = surface.buttons.firstOrNull { it.bounds.contains(x, y) } ?: return null
        return Hit(surface.id, surface.binding, button.bounds, button.action, tabs.revision, layout.layoutRevision)
    }

    fun press(x: Double, y: Double, button: Int): Boolean {
        if (keepCapture(button)) return true
        val target = hit(x, y) ?: return false
        if (busy()) return false // Leave an existing native gesture with its current owner.
        capture = Capture(button, target.takeIf { button == 0 && tabs.page(it.id)?.let(valid) == true })
        onPress()
        return true
    }

    fun release(x: Double, y: Double, button: Int, port: (String, () -> Boolean) -> HostCommandPort): Boolean {
        val pressed = capture ?: return false
        if (pressed.mouseButton != button) return true
        capture = null
        val target = pressed.target ?: return true
        fun live() = enabled() && layout.mode == LayoutMode.USE && tabs.page(target.id)?.let(valid) == true &&
            tabs.viewport(target.id)?.generation == target.binding.stock.stock.generation && bindings[target.id] === target.binding &&
            layout.layoutRevision == target.layoutRevision
        if (busy() || !live() || hit(x, y) != target) return true
        val surface = surfaces.firstOrNull { it.id == target.id } ?: return true
        if (target.action == null) {
            val travel = surface.track.height - surface.thumb.height
            if (travel <= 0 || y >= surface.thumb.top && y < surface.thumb.bottom) return true
            val desired = ((y - surface.track.top - surface.thumb.height / 2) / travel * surface.maxRow)
                .roundToInt().coerceIn(0, surface.maxRow)
            if (tabs.scroll(surface.instance, (surface.row - desired).toDouble(), false)) refreshProjection()
        } else {
            val type = tabs.page(target.id)?.let(tabs::typeFor) ?: return true
            try {
                target.action.submit(port(type.definition.id, ::live))
            } catch (failure: Throwable) {
                if (failure !is Exception && failure !is LinkageError) throw failure
                LogUtils.getLogger().warn("Could not submit carried page action for {}", type.definition.id, failure)
            }
        }
        return true
    }

    private fun refreshProjection() {
        project()
        refresh()
    }

    fun tooltip(x: Double, y: Double): Component? = hit(x, y)?.action?.label

    fun render(gui: GuiGraphics, font: Font, x: Double, y: Double, onlyWindow: String? = null) {
        if (surfaces.isEmpty() && waiting.isEmpty()) return
        val hover = hit(x, y)
        UiLayers.render(gui, UiSurface.MODULE, NativeUiPath.NONE) {
            for ((instance, bounds) in waiting) {
                if (onlyWindow != null && instance != onlyWindow) continue
                val available = bounds.width - CarriedGrid.TRACK - 6
                if (available <= 0) continue
                UiColors.fontText?.let { color ->
                    val text = Component.translatable("screen.latticeui.carried_container.unavailable")
                    gui.drawString(font, font.plainSubstrByWidth(text.string, available.toInt()),
                        (bounds.left + 3).toInt(), (bounds.top + 4).toInt(), color, false)
                }
                paint(gui, UiRect(bounds.right - CarriedGrid.TRACK, bounds.top,
                    CarriedGrid.TRACK.toDouble(), bounds.height), UiColors.panel)
            }
            for (surface in surfaces) {
                if (onlyWindow != null && surface.instance != onlyWindow) continue
                val skin = surface.binding.view.skin
                blit(gui, surface.area, skin.panel)
                LatticeModuleRenderer.renderSlotSheet(gui, surface.cells)
                paint(gui, surface.track, UiColors.panel)
                gui.flush()
                paint(gui, surface.thumb, when {
                    surface.maxRow == 0 -> UiColors.disabled
                    hover?.id == surface.id && hover.bounds == surface.track -> UiColors.hover
                    else -> UiColors.control
                })
                surface.buttons.forEach { button ->
                    blit(gui, button.bounds, if (hover?.id == surface.id && hover.bounds == button.bounds) skin.hoveredButton else skin.button)
                    blit(gui, button.bounds, button.action.icon)
                }
            }
        }
    }

    fun renderHover(gui: GuiGraphics, x: Double, y: Double) {
        val pane = raised ?: return
        val skin = pane.binding.view.skin
        val hover = hit(x, y)
        UiLayers.render(gui, UiSurface.MODULE_HOVER, NativeUiPath.NONE) {
            blit(gui, pane.hit.bounds, skin.panel)
            LatticeModuleRenderer.renderSlotSheet(gui, pane.cells)
            for (button in pane.buttons) {
                val b = button.bounds
                blit(gui, b, if (hover?.bounds == b) skin.hoveredSwitch else skin.switch)
                blit(gui, UiRect(b.left + 1, b.top + 1, 4.0, 10.0), button.action.icon)
            }
        }
    }

    private fun blit(gui: GuiGraphics, rect: UiRect, sprite: ClientCarriedSprite) {
        gui.pose().pushPose()
        try {
            gui.pose().translate(rect.left.toFloat(), rect.top.toFloat(), 0f)
            gui.blit(sprite.texture, 0, 0, rect.width.toInt(), rect.height.toInt(),
                sprite.u.toFloat(), sprite.v.toFloat(), sprite.width, sprite.height, 256, 256)
        } finally { gui.pose().popPose() }
    }

    private fun paint(gui: GuiGraphics, rect: UiRect, color: Int) {
        gui.pose().pushPose()
        try {
            gui.pose().translate(rect.left.toFloat(), rect.top.toFloat(), 0f)
            gui.fill(0, 0, rect.width.toInt(), rect.height.toInt(), color)
        } finally { gui.pose().popPose() }
    }
}

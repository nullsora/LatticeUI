package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.extensions.ClientModuleRuntime
import com.nullsora.latticeui.client.rendering.*
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.theme.UiColors
import com.nullsora.latticeui.layout.*
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import net.minecraft.Util
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import org.lwjgl.glfw.GLFW

/** Owns the entire press (including an empty cell), independent of native screen fallback.
 * A delayed action belongs to the original window, never to its current list index. */
internal class HostTaskbar(
    private val session: LayoutSession,
    private val panel: ManagementPanel,
    private val tabs: CarriedTabHost,
    private val persistence: LayoutPresentationPersistence,
    private val runtime: () -> ClientModuleRuntime?,
    private val enabled: () -> Boolean,
    private val idle: () -> Boolean,
    private val emptyHand: () -> Boolean,
    private val clearInput: () -> Unit,
    private val rebuild: () -> Unit,
    private val close: (String) -> Boolean,
    private val notice: (String) -> Unit,
    private val awaitingCatalog: () -> Boolean = { false },
) {
    private val strip = TaskbarStrip()
    private enum class Action {
        PIN, TOGGLE, MOVE, CLOSE;

        fun label(module: ModuleView) = Component.translatable(when (this) {
            PIN -> if (module.alwaysOnTop) "screen.latticeui.taskbar.unpin" else "screen.latticeui.taskbar.pin"
            TOGGLE -> if (module.isMinimized) "screen.latticeui.taskbar.restore" else "screen.latticeui.manage.minimize"
            MOVE -> "screen.latticeui.taskbar.move"
            CLOSE -> "screen.latticeui.taskbar.close"
        })
    }
    private class Target(val module: ModuleView, val instance: ModuleInstance)
    private class Popup(val target: Target, val bounds: UiRect)
    sealed interface Hint {
        data class Label(val text: Component) : Hint
        data class Carried(val lines: List<Component>) : Hint
    }
    private class IconPress(val target: Target, val state: TaskbarState, val x: Double, val y: Double) {
        var dragging = false
        var arrow = 0
        var nextScroll = 0L

        fun move(toX: Double, toY: Double) {
            val dx = toX - x
            val dy = toY - y
            if (dx * dx + dy * dy >= 9.0) dragging = true
        }
    }
    private var popup: Popup? = null
    private var placing: Target? = null
    private var iconPress: IconPress? = null
    private var drawingHint = false
    val capturing get() = iconPress != null
    val modal get() = popup != null || placing != null || capturing
    val placementGrid get() = placing?.let { session.restoreGridGuide(it.module.instanceId) }
    val gear get() = strip.gear
    private var fixed = false
    val exclusion get() = strip.bar.takeIf { strip.compact || fixed }

    fun resize(screen: Screen) = resize(screen.width, HostViewport.fullHeight(screen), HostViewport.fixed(screen))

    fun resize(width: Int, height: Int, reserved: Boolean) {
        val previous = strip.bar
        fixed = reserved
        strip.resize(width, height, fixed, enabled())
        if (previous != strip.bar || strip.compact) cancel()
        sync()
    }

    private fun sync(): List<ModuleView> {
        val views = if (strip.compact) emptyList() else session.taskbarModuleViews
        strip.entries(views.size, views.lastOrNull()?.let { session.windowOrder(it.instanceId).taskbar } ?: 0L)
        (placing ?: popup?.target ?: iconPress?.target)?.let { target ->
            if (!current(target, views)) cancel()
        }
        return views
    }

    private fun current(target: Target, views: List<ModuleView>): Boolean {
        val module = target.module
        return enabled() && session.instanceById(module.instanceId) === target.instance &&
            views.any { it.instanceId == module.instanceId && it.minimizedOrder == module.minimizedOrder &&
                it.alwaysOnTop == module.alwaysOnTop } && valid(module)
    }

    fun frame(x: Double, y: Double) {
        if (modal) sync()
        val now = Util.getMillis()
        strip.update(now, x, y, fixed, placing == null && (ready() || focusOnly()), panel.isOpen || popup != null || capturing)
        iconPress?.takeIf { it.dragging }?.let { held ->
            val arrow = strip.arrow(x, y)
            if (held.arrow != arrow) {
                held.arrow = arrow
                held.nextScroll = now + 300
            } else if (arrow != 0 && now >= held.nextScroll) {
                strip.scroll(arrow)
                held.nextScroll = now + 180
            }
        }
    }

    private fun uncaptured() = !panel.hasPointerCapture && !tabs.controls.hasPointerCapture && !session.hasInputConsumption
    private fun ready() = idle() && uncaptured()
    private fun focusOnly() = awaitingCatalog() && uncaptured() && !modal && enabled() &&
        session.mode == LayoutMode.USE && !session.windowsHidden && !panel.modulePanelOpen &&
        panel.popupPointerBounds == null && tabs.controls.popupBounds == null

    fun hits() = buildList {
        if (strip.visible) add(UiSurfaceHit(UiSurface.TASKBAR, strip.bar))
        popup?.let { add(UiSurfaceHit(UiSurface.POPUP, it.bounds)) }
    }

    fun owns(x: Double, y: Double) = modal || strip.visible && strip.bar.contains(x, y)
    fun blocksTooltip(x: Double, y: Double) = !drawingHint && owns(x, y)

    fun cancel() {
        if (capturing) ClientModuleInputRetirement.retireMousePress(0)
        iconPress = null
        popup = null
        placing = null
    }

    fun key(key: Int, scan: Int): Boolean {
        if (!modal) return false
        if (key == GLFW.GLFW_KEY_ESCAPE) cancel()
        ClientModuleInputRetirement.retireKey(key, scan)
        return true
    }

    fun scroll(x: Double, y: Double, amount: Double): Boolean {
        if (!owns(x, y)) return false
        if ((!modal || iconPress?.dragging == true && strip.bar.contains(x, y)) && amount != 0.0 && !strip.compact) {
            sync()
            strip.scroll(if (amount > 0) -1 else 1)
        }
        return true
    }

    fun press(x: Double, y: Double, button: Int): Boolean {
        if (!owns(x, y)) return false
        if (capturing) return ClientModuleInputRetirement.keepMouseCapture(0, button)
        if (panel.awaitingRelease(button) || panel.ui.capturedButton == button) return true
        if (panel.modulePanelOpen && !panel.hasPointerCapture) {
            panel.dismissModulePanel(button)
            return true
        }
        ClientModuleInputRetirement.retireMousePress(button)
        val wasModal = modal
        val views = sync()
        if (wasModal && !modal) return true
        if (!ready()) {
            // A catalog reply may arrive before release. Resolve focus now and retire the
            // release above: no capture, drag, menu, unhide, minimize or restore can follow.
            if (button == 0 && !wasModal && focusOnly()) {
                val module = strip.indexAt(x, y)?.let(views::get) ?: return true
                val id = module.instanceId
                if (id != session.activeWindowId && session.isModuleExpanded(id) && valid(module))
                    session.activateWindow(id)
            }
            return true
        }
        if (panel.popupPointerBounds != null || tabs.controls.popupBounds != null) {
            panel.cancelInput()
            tabs.controls.retire()
            return true
        }
        clearInput()
        placing?.let { target ->
            val module = target.module
            if (button == 1) cancel()
            else if (button == 0 && !(strip.visible && strip.bar.contains(x, y)) &&
                change(module) { session.restoreModuleAt(module.instanceId, x, y) }) cancel()
            return true
        }
        popup?.let { menu ->
            cancel()
            if (button == 0 && menu.bounds.contains(x, y)) {
                val module = menu.target.module
                val id = module.instanceId
                when (Action.entries[((y - menu.bounds.top) / ROW).toInt()]) {
                    Action.PIN -> change(module) { session.toggleWindowPin(id) }
                    Action.TOGGLE -> change(module) {
                        if (module.isMinimized) session.restoreModule(id) else session.minimizeModule(id)
                    }
                    Action.MOVE -> placing = menu.target
                    Action.CLOSE -> if (emptyHand()) {
                        if (!close(id)) notice("screen.latticeui.layout.save_failed")
                        changed()
                    } else notice("screen.latticeui.taskbar.empty_hand")
                }
            }
            return true
        }
        if (strip.gear.contains(x, y)) {
            if (button == 0) {
                panel.toggleOpen()
                rebuild()
            }
            return true
        }
        if (!enabled() || strip.compact) return true
        val arrow = strip.arrow(x, y)
        if (arrow != 0) {
            if (button == 0) strip.scroll(arrow)
            return true
        }
        val index = strip.indexAt(x, y)
        if (index == null && !(button == 0 && strip.edge.contains(x, y))) return true
        if (panel.isOpen || panel.ui.inPlaceVisible) {
            panel.close()
            rebuild()
        }
        if (session.mode != LayoutMode.USE) return true
        if (index == null) {
            session.toggleWindowsHidden()
            changed()
            return true
        }
        val module = views[index]
        if (!valid(module)) return true
        val target = Target(module, session.instanceById(module.instanceId) ?: return true)
        if (button == 0) {
            // Unlike a one-shot press, this button must reach drag/release through the native pre-hooks.
            ClientModuleInputRetirement.newMousePress(button)
            iconPress = IconPress(target, state(module), x, y)
        } else if (button == 1) {
            val width = minOf(124.0, strip.bar.width)
            val height = ROW * Action.entries.size
            popup = Popup(target, UiRect(minOf(strip.entry(index).left, strip.bar.width - width),
                maxOf(0.0, strip.bar.top - height), width, height))
        }
        return true
    }

    fun drag(x: Double, y: Double, button: Int): Boolean {
        val held = iconPress?.takeIf { button == 0 } ?: return false
        if (!ready() || !enabled()) cancel() else held.move(x, y)
        return true
    }

    fun release(x: Double, y: Double, button: Int): Boolean {
        val held = iconPress?.takeIf { button == 0 } ?: return false
        iconPress = null
        val views = sync()
        if (!ready() || session.mode != LayoutMode.USE || !current(held.target, views)) return true
        val index = strip.indexAt(x, y) ?: return true
        val module = held.target.module
        val id = module.instanceId
        held.move(x, y)
        when {
            // All rotated ranks, including other groups, are saved together by the host's savePending boundary.
            held.dragging -> if (session.moveTaskbarEntry(id, index)) changed()
            views[index].instanceId != id -> Unit
            held.state == TaskbarState.MINIMIZED -> {
                // Unhide the others even if this particular window can no longer fit the viewport.
                val hidden = session.windowsHidden
                if (hidden) session.toggleWindowsHidden()
                if (!change(module) { session.restoreModule(id) } && hidden) changed()
            }
            held.state == TaskbarState.ACTIVE && !session.windowsHidden -> change(module) { session.minimizeModule(id) }
            session.activateWindow(id) -> changed()
        }
        return true
    }

    private fun valid(module: ModuleView): Boolean = !module.type.isCarried || tabs.validGroup(module.instanceId)

    fun minimize(id: String) {
        if (!enabled() || !idle() || modal) return
        val module = session.visibleModuleView(id) ?: return
        if (!valid(module)) return
        clearInput()
        change(module) { session.minimizeModule(id) }
    }

    private fun change(module: ModuleView, edit: () -> Boolean): Boolean {
        var placed = false
        val saved = session.commitEdit({ persistence.saveModuleAction(module) }) { edit().also { placed = it } }
        if (saved) changed()
        else notice(if (placed) "screen.latticeui.layout.save_failed" else "screen.latticeui.taskbar.no_space")
        return saved
    }

    private fun changed() {
        tabs.controls.retire()
        rebuild()
    }

    private fun state(module: ModuleView) = TaskbarState.of(module.isMinimized, session.activeWindowId == module.instanceId)

    private fun icon(module: ModuleView): ItemStack? = when (module.type) {
        ModuleType.INVENTORY_MAIN -> Items.CHEST.defaultInstance
        ModuleType.INVENTORY_HOTBAR -> Items.IRON_PICKAXE.defaultInstance
        ModuleType.INVENTORY_EQUIPMENT -> Items.IRON_CHESTPLATE.defaultInstance
        ModuleType.INVENTORY_OFFHAND -> Items.SHIELD.defaultInstance
        ModuleType.PLAYER_PREVIEW -> Items.PLAYER_HEAD.defaultInstance
        ModuleType.INVENTORY_CRAFTING -> Items.CRAFTING_TABLE.defaultInstance
        else -> if (module.type.isCarried) {
            tabs.taskbarStack(module.instanceId) ?: Items.ENDER_CHEST.defaultInstance.takeIf { module.type == ModuleType.CARRIED_ENDER }
        } else runtime()?.taskbarIcon(module.type)?.let { BuiltInRegistries.ITEM.get(it).defaultInstance }
    }

    private fun drawIcon(gui: GuiGraphics, item: ItemStack, rect: UiRect) {
        val pose = gui.pose()
        val inset = (TaskbarStrip.SIZE - ICON_SIZE) / 2f
        val scale = ICON_SIZE / 16f
        pose.pushPose()
        try {
            pose.translate(rect.left.toFloat() + inset, rect.top.toFloat() + inset, 0f)
            pose.scale(scale, scale, scale)
            gui.renderItem(item, 0, 0)
        } finally {
            pose.popPose()
        }
    }

    fun render(gui: GuiGraphics, font: Font, x: Double, y: Double) {
        placing?.let { target ->
            session.restorePreview(target.module.instanceId, x, y)?.let { (bounds, valid) ->
                UiLayers.render(gui, UiSurface.MODULE_PREVIEW, NativeUiPath.NONE) {
                    val color = if (valid) UiColors.outline else 0xFFFF7979.toInt()
                    gui.fill(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt(),
                        (color and 0xFFFFFF) or ((color ushr 26) shl 24))
                    gui.renderOutline(bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt(), color)
                }
            }
        }
        if (!strip.visible) return
        val views = sync()
        val heldId = iconPress?.target?.module?.instanceId
        val destination = if (iconPress?.dragging == true) strip.indexAt(x, y) else null
        val preview = if (destination == null) views else views.toMutableList().apply {
            add(destination, removeAt(indexOfFirst { it.instanceId == heldId }))
        }
        fun cell(rect: UiRect, label: String? = null, active: Boolean = false, pressed: Boolean = false) {
            val left = rect.left.toInt()
            val top = rect.top.toInt()
            val hovered = rect.contains(x, y) && placing == null && !capturing
            val background = when {
                pressed -> UiColors.pressed
                active -> UiColors.active
                hovered -> UiColors.hover
                else -> UiColors.control
            }
            gui.fill(left, top, rect.right.toInt(), rect.bottom.toInt(), background)
            if (pressed || hovered && active)
                gui.renderOutline(left, top, rect.width.toInt(), rect.height.toInt(), UiColors.outline)
            if (label != null) ClientText.centered(gui, font, Component.literal(label), left + 9, top + 5, 16, UiColors.fontText)
        }
        UiLayers.render(gui, UiSurface.TASKBAR, NativeUiPath.NONE) {
            gui.fill(0, strip.bar.top.toInt(), strip.bar.right.toInt(), strip.bar.bottom.toInt(), UiColors.panel)
            cell(strip.gear, "⚙", panel.isOpen)
            if (!strip.compact) {
                cell(strip.edge, active = session.windowsHidden)
                val divider = strip.edge.left.toInt()
                gui.fill(divider, strip.edge.top.toInt() + 2, divider + 1, strip.edge.bottom.toInt() - 2, UiColors.border)
            }
            if (strip.overflow) {
                cell(strip.cell(0), "‹")
                cell(strip.cell(strip.capacity + 1), "›")
            }
            for (index in strip.indices()) {
                val module = preview[index]
                val state = state(module)
                val rect = strip.entry(index)
                val item = icon(module)?.takeUnless { it.isEmpty }
                cell(rect, if (item == null) Component.translatable(module.type.titleTranslationKey).string.take(2) else null,
                    state == TaskbarState.ACTIVE, module.instanceId == heldId)
                if (item != null) drawIcon(gui, item, rect)
                if (state.lineWidth > 0) {
                    val left = rect.left.toInt() + (TaskbarStrip.SIZE - state.lineWidth) / 2
                    val bottom = rect.bottom.toInt()
                    gui.fill(left, bottom - 1, left + state.lineWidth, bottom,
                        if (state == TaskbarState.ACTIVE) UiColors.accent else UiColors.muted)
                }
            }
        }
        popup?.let { menu ->
            UiLayers.render(gui, UiSurface.POPUP, NativeUiPath.NONE) {
                for (action in Action.entries) {
                    val row = menu.bounds.copy(top = menu.bounds.top + action.ordinal * ROW, height = ROW)
                    cell(row)
                    ClientText.draw(gui, font, action.label(menu.target.module),
                        row.left.toInt() + 5, row.top.toInt() + 5, row.width.toInt() - 10, UiColors.fontText)
                }
                val bounds = menu.bounds
                gui.renderOutline(bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt(), UiColors.border)
            }
        }
    }

    fun finishHover(gui: GuiGraphics, font: Font, queue: UiTooltipQueue, x: Double, y: Double): Boolean {
        if (!owns(x, y)) return false
        queue.clear()
        tooltip(x, y)?.let { hint ->
            UiLayers.render(gui, UiSurface.TOOLTIP, NativeUiPath.TOOLTIP) {
                drawingHint = true
                try {
                    when (hint) {
                        is Hint.Label -> gui.renderTooltip(font, hint.text, x.toInt(), y.toInt())
                        is Hint.Carried -> CarriedTabRenderer.renderTooltip(gui, font, hint.lines, x.toInt(), y.toInt())
                    }
                } finally { drawingHint = false }
            }
        }
        return true
    }

    fun tooltip(x: Double, y: Double): Hint? {
        if (modal || !strip.visible) return null
        if (strip.gear.contains(x, y)) return Hint.Label(Component.translatable(if (panel.isOpen)
            "screen.latticeui.manage.close" else "screen.latticeui.manage.open"))
        if (strip.edge.contains(x, y)) return Hint.Label(Component.translatable(if (session.windowsHidden)
            "screen.latticeui.taskbar.show" else "screen.latticeui.taskbar.hide"))
        val views = sync()
        val index = strip.indexAt(x, y) ?: return null
        val view = views[index]
        if (view.type.isCarried) return Hint.Carried(tabs.taskbarTooltip(view))
        val title = Component.translatable(view.type.titleTranslationKey)
        val detail = runtime()?.taskbarLabel(view.instanceId)
        if (!detail.isNullOrBlank()) title.append(" · $detail")
        return Hint.Label(title)
    }

    private companion object {
        const val ROW = 18.0
        const val ICON_SIZE = 14
    }
}

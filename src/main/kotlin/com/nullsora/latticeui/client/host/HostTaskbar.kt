package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.extensions.ClientModuleRuntime
import com.nullsora.latticeui.client.rendering.*
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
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
 * The menu and placement refer to an exact minimized lifetime, never to a list index. */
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
) {
    private val strip = TaskbarStrip()
    private enum class Action(val key: String) { RESTORE("restore"), PLACE("place"), CLOSE("close") }
    private data class Popup(val module: ModuleView, val bounds: UiRect)
    private var popup: Popup? = null
    private var placing: ModuleView? = null
    private var drawingHint = false
    val modal get() = popup != null || placing != null
    val placementGrid get() = placing?.let { session.restoreGridGuide(it.instanceId) }
    val gear get() = strip.gear
    private var fixed = false
    val exclusion get() = strip.bar.takeIf { strip.compact || fixed }
    private val entries get() = session.minimizedModuleViews

    fun resize(screen: Screen) = resize(screen.width, HostViewport.fullHeight(screen), HostViewport.fixed(screen))

    fun resize(width: Int, height: Int, reserved: Boolean) {
        val previous = strip.bar
        fixed = reserved
        strip.resize(width, height, fixed, enabled())
        if (previous != strip.bar || strip.compact) cancel()
        sync()
    }

    private fun sync(): List<ModuleView> {
        val views = if (strip.compact) emptyList() else entries
        strip.entries(views.size, views.lastOrNull()?.minimizedOrder ?: 0)
        (placing ?: popup?.module)?.let { target ->
            if (views.none { it.instanceId == target.instanceId && it.minimizedOrder == target.minimizedOrder }) cancel()
        }
        return views
    }

    fun frame(x: Double, y: Double) {
        if (modal) sync()
        strip.update(Util.getMillis(), x, y, fixed,
            placing == null && idle() && !panel.hasPointerCapture && !tabs.controls.hasPointerCapture && !session.hasInputConsumption,
            panel.isOpen || popup != null)
    }

    fun hits() = buildList {
        if (strip.visible) add(UiSurfaceHit(UiSurface.TASKBAR, strip.bar))
        popup?.let { add(UiSurfaceHit(UiSurface.POPUP, it.bounds)) }
    }

    fun owns(x: Double, y: Double) = modal || strip.visible && strip.bar.contains(x, y)
    fun blocksTooltip(x: Double, y: Double) = !drawingHint && owns(x, y)

    fun cancel() {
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
        if (!modal && amount != 0.0 && !strip.compact) {
            sync()
            strip.scroll(if (amount > 0) -1 else 1)
        }
        return true
    }

    fun press(x: Double, y: Double, button: Int): Boolean {
        if (!owns(x, y)) return false
        if (panel.awaitingRelease(button) || panel.ui.capturedButton == button) return true
        if (panel.modulePanelOpen && !panel.hasPointerCapture) {
            panel.dismissModulePanel(button)
            return true
        }
        ClientModuleInputRetirement.retireMousePress(button)
        val wasModal = modal
        val views = sync()
        if (wasModal && !modal || !idle() || panel.hasPointerCapture || tabs.controls.hasPointerCapture) return true
        if (panel.popupPointerBounds != null || tabs.controls.popupBounds != null) {
            panel.cancelInput()
            tabs.controls.retire()
            return true
        }
        clearInput()
        placing?.let {
            if (button == 1 || !emptyHand() || !valid(it)) cancel()
            else if (button == 0 && !(strip.visible && strip.bar.contains(x, y)) &&
                change(it) { session.restoreModuleAt(it.instanceId, x, y) }) cancel()
            return true
        }
        popup?.let { menu ->
            cancel()
            if (button == 0 && menu.bounds.contains(x, y)) {
                val module = menu.module
                if (!valid(module)) return true
                when (Action.entries[((y - menu.bounds.top) / ROW).toInt()]) {
                    Action.RESTORE -> restore(module)
                    Action.PLACE -> if (emptyHand()) placing = module else notice("screen.latticeui.taskbar.empty_hand")
                    Action.CLOSE -> if (emptyHand()) {
                        if (!close(module.instanceId)) notice("screen.latticeui.layout.save_failed")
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
        if (strip.overflow && strip.cell(0).contains(x, y)) strip.scroll(-1)
        else if (strip.overflow && strip.cell(strip.capacity + 1).contains(x, y)) strip.scroll(1)
        else {
            val index = strip.indices().firstOrNull { strip.entry(it).contains(x, y) } ?: return true
            if (panel.isOpen || panel.ui.inPlaceVisible) {
                panel.close()
                rebuild()
            }
            if (session.mode != LayoutMode.USE) return true
            val module = views[index]
            if (!valid(module)) return true
            if (button == 0) restore(module)
            if (button == 1) {
                val width = minOf(108.0, strip.bar.width)
                val height = ROW * Action.entries.size
                popup = Popup(module, UiRect(minOf(strip.entry(index).left, strip.bar.width - width),
                    maxOf(0.0, strip.bar.top - height), width, height))
            }
        }
        return true
    }

    private fun valid(module: ModuleView): Boolean = !module.type.isCarried || tabs.validGroup(module.instanceId)

    fun minimize(id: String) {
        if (!enabled() || !idle()) return
        val module = session.visibleModuleView(id) ?: return
        if (!valid(module)) return
        clearInput()
        change(module) { session.minimizeModule(id) }
    }

    private fun restore(module: ModuleView) = change(module) { session.restoreModule(module.instanceId) }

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

    private fun icon(module: ModuleView): ItemStack? = when (module.type) {
        ModuleType.INVENTORY_MAIN -> Items.CHEST.defaultInstance
        ModuleType.INVENTORY_HOTBAR -> Items.IRON_PICKAXE.defaultInstance
        ModuleType.INVENTORY_EQUIPMENT -> Items.IRON_CHESTPLATE.defaultInstance
        ModuleType.INVENTORY_OFFHAND -> Items.SHIELD.defaultInstance
        ModuleType.PLAYER_PREVIEW -> Items.PLAYER_HEAD.defaultInstance
        ModuleType.INVENTORY_CRAFTING -> Items.CRAFTING_TABLE.defaultInstance
        ModuleType.CARRIED_ENDER -> Items.ENDER_CHEST.defaultInstance
        else -> if (module.type.isCarried) tabs.taskbarStack(module.instanceId)
            else runtime()?.taskbarIcon(module.type)?.let { BuiltInRegistries.ITEM.get(it).defaultInstance }
    }

    fun render(gui: GuiGraphics, font: Font, x: Double, y: Double) {
        placing?.let { module ->
            session.restorePreview(module.instanceId, x, y)?.let { (bounds, valid) ->
                UiLayers.render(gui, UiSurface.MODULE_PREVIEW, NativeUiPath.NONE) {
                    val color = if (valid) 0xFF75EC9C.toInt() else 0xFFFF7979.toInt()
                    gui.fill(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt(),
                        color and 0x3FFFFFFF)
                    gui.renderOutline(bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt(), color)
                }
            }
        }
        if (!strip.visible) return
        val views = sync()
        fun cell(rect: UiRect, label: String? = null) {
            val left = rect.left.toInt()
            val top = rect.top.toInt()
            gui.fill(left, top, rect.right.toInt(), rect.bottom.toInt(),
                if (rect.contains(x, y)) 0xFF52677D.toInt() else 0xFF303942.toInt())
            gui.renderOutline(left, top, rect.width.toInt(), rect.height.toInt(), 0xFF25303C.toInt())
            if (label != null) ClientText.centered(gui, font, Component.literal(label), left + 9, top + 5, 16, -1)
        }
        UiLayers.render(gui, UiSurface.TASKBAR, NativeUiPath.NONE) {
            cell(strip.bar)
            cell(strip.gear, "⚙")
            if (strip.overflow) {
                cell(strip.cell(0), "‹")
                cell(strip.cell(strip.capacity + 1), "›")
            }
            for (index in strip.indices()) {
                val module = views[index]
                val rect = strip.entry(index)
                val item = icon(module)?.takeUnless { it.isEmpty }
                cell(rect, if (item == null) Component.translatable(module.type.titleTranslationKey).string.take(2) else null)
                if (item != null) gui.renderItem(item, rect.left.toInt() + 1, rect.top.toInt() + 1)
            }
        }
        popup?.let { menu ->
            UiLayers.render(gui, UiSurface.POPUP, NativeUiPath.NONE) {
                for (action in Action.entries) {
                    val row = menu.bounds.copy(top = menu.bounds.top + action.ordinal * ROW, height = ROW)
                    cell(row)
                    ClientText.draw(gui, font, Component.translatable("screen.latticeui.taskbar.${action.key}"),
                        row.left.toInt() + 5, row.top.toInt() + 5, row.width.toInt() - 10, -1)
                }
            }
        }
    }

    fun finishHover(gui: GuiGraphics, font: Font, queue: UiTooltipQueue, x: Double, y: Double): Boolean {
        if (!owns(x, y)) return false
        queue.clear()
        tooltip(x, y)?.let { hint ->
            UiLayers.render(gui, UiSurface.TOOLTIP, NativeUiPath.TOOLTIP) {
                drawingHint = true
                try { gui.renderTooltip(font, hint, x.toInt(), y.toInt()) } finally { drawingHint = false }
            }
        }
        return true
    }

    fun tooltip(x: Double, y: Double): Component? {
        if (modal || !strip.visible) return null
        if (strip.gear.contains(x, y)) return Component.translatable(if (panel.isOpen)
            "screen.latticeui.manage.close" else "screen.latticeui.manage.open")
        val index = strip.indices().firstOrNull { strip.entry(it).contains(x, y) } ?: return null
        val view = entries.getOrNull(index) ?: return null
        val title = Component.translatable(view.type.titleTranslationKey)
        val detail = runtime()?.taskbarLabel(view.instanceId)
        if (!detail.isNullOrBlank()) title.append(" · $detail")
        return title
    }

    private companion object { const val ROW = 18.0 }
}

package com.nullsora.latticeui.client.interaction

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.rendering.CarriedTabRow
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.gui.ComponentPath
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.navigation.FocusNavigationEvent
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.narration.NarratedElementType
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import org.lwjgl.glfw.GLFW.*
import kotlin.math.ceil
import kotlin.math.floor

/** Shared gesture owner. The hosts supply live presentation, effective surfaces and group transactions. */
internal class CarriedTabControls(
    private val snapshot: () -> Snapshot,
    private val pointerOwner: (Double, Double) -> UiSurface?,
    private val select: (CarriedPageId) -> Unit,
    private val close: (CarriedPageId) -> Unit,
    private val preview: (DropRequest) -> Preview?,
    private val commit: (DropRequest) -> Unit,
    private val focusNative: (AbstractWidget) -> Unit = {},
    private val keyboardAvailable: () -> Boolean = { true },
    private val canOrganize: () -> Boolean = { true },
    private val organizingChanged: (Boolean) -> Unit = {},
    private val retirePagePress: () -> Int? = { null },
    private val windowAt: (Double, Double) -> String? = { _, _ -> null },
    private val activateWindow: (String) -> Boolean = { false },
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    data class Page(val id: CarriedPageId, val name: Component, val source: Component, val icon: ItemStack? = null)
    data class Group(
        val id: String,
        val bounds: UiRect,
        val variantId: String,
        val titleDisplay: ModuleTitleDisplay,
        val pages: List<Page>,
        val selected: CarriedPageId,
        val title: ModuleTitle? = null,
        val content: UiRect = bounds,
    ) {
        val row = title?.let { CarriedTabRow.at(it, pages.size) }
    }

    data class Snapshot(
        val groups: List<Group>,
        val viewport: UiRect,
        val editing: Boolean,
        val busy: Boolean,
        val inputRevision: Long = 0L,
        val retainPressDuringPaint: Boolean = false,
    )

    sealed interface Destination {
        /** A boundary in the target's order before removal of the source page. */
        data class Insert(val groupId: String, val index: Int) : Destination
        /** A requested, unsnapped screen-space origin. */
        data class Place(val left: Double, val top: Double) : Destination
        data object DetachNearby : Destination
    }

    data class DropRequest(val sourceGroupId: String, val pageId: CarriedPageId, val destination: Destination)
    data class Preview(val bounds: UiRect, val addsTitle: Boolean = false)
    data class DropPreview(val bounds: UiRect, val marker: UiRect?, val addsTitle: Boolean = false)

    private data class GroupStamp(val id: String, val bounds: UiRect, val variant: String,
        val titleDisplay: ModuleTitleDisplay, val pages: List<CarriedPageId>, val selected: CarriedPageId)
    private data class Stamp(val viewport: UiRect, val editing: Boolean, val revision: Long, val groups: Map<String, GroupStamp>) {
        fun matches(current: Stamp, startingOrganization: Boolean) =
            this == if (startingOrganization) current.copy(editing = editing, revision = revision) else current
    }
    // Dwell activation can change stack order, never the membership or geometry of the gesture.
    private fun Snapshot.stamp() = Stamp(viewport, editing, inputRevision, groups.associate {
        it.id to GroupStamp(it.id, it.bounds, it.variantId, it.titleDisplay, it.pages.map(Page::id), it.selected)
    })

    private data class Tab(val group: Group, val page: Page, val cell: CarriedTabRow.Cell)
    private enum class Action { SELECT, CLOSE_BUTTON, CLOSE_MIDDLE }
    private data class Capture(val button: Int, val group: Group, val page: CarriedPageId, val action: Action,
        val startX: Double, val startY: Double, var stamp: Stamp) {
        var dragging = false
        var hoverTarget: String? = null
        var hoverSince = 0L
        var activated = false
        fun crossed(x: Double, y: Double): Boolean {
            val dx = x - startX
            val dy = y - startY
            return dx * dx + dy * dy > 9.0
        }
    }

    private var capture: Capture? = null
    private var organizingGroupId: String? = null
    private var organizationTitle: ModuleTitle? = null
    private var startingOrganization = false
    private var hostClosed = false
    private var deliveringRelease: Int? = null
    val organizing: Boolean get() = organizingGroupId != null
    val capturedGroupId: String? get() = organizingGroupId ?: capture?.group?.id ?: auxiliary?.groupId
    val draggingTab: Boolean get() = capture?.dragging == true
    val pinnedTitle: ModuleTitle? get() = if (draggingTab) null else organizationTitle ?: capture?.group?.title
    private val retiredButtons = mutableSetOf<Int>()
    private val heldKeys = mutableSetOf<Pair<Int, Int>>()
    private var hovered: Tab? = null
    private data class Stop(val groupId: String, val pageId: CarriedPageId, val close: Boolean)
    private data class FocusTarget(val stop: Stop, val tab: Tab)
    private data class Focus(val stop: Stop, val fromKeyboard: Boolean)
    private var focus: Focus? = null
    private var pointer: Pair<Double, Double>? = null

    private sealed class Popup(var stamp: Stamp, var scroll: Int = 0, var cursor: AuxAction? = null)
    private class Auxiliary(val groupId: String, var pageId: CarriedPageId, stamp: Stamp, val ownsOrganization: Boolean,
        var targets: Boolean = false, cursor: AuxAction? = null, var invalid: Boolean = false) : Popup(stamp, cursor = cursor)
    private class SourcePicker(val x: Double, val y: Double, stamp: Stamp, val choices: List<SourceChoice>,
        val available: () -> Boolean, val choose: (SourceAddress) -> Unit) :
        Popup(stamp, cursor = AuxAction.Source(choices.first().address))
    private sealed interface AuxAction {
        data class Page(val id: CarriedPageId) : AuxAction
        data class MergeTarget(val id: String) : AuxAction
        data class Source(val address: SourceAddress) : AuxAction
        enum class Direction : AuxAction { LEFT, RIGHT }
        enum class Command : AuxAction { MERGE, DETACH, CLOSE, BACK }
    }
    private data class AuxCommand(val action: AuxAction, val label: Component, val enabled: Boolean = true, val selected: Boolean = false)
    private data class AuxLayout(val bounds: UiRect, val rows: Int, val commands: List<AuxCommand>, val label: Component)
    private data class AuxHit(val command: AuxCommand, val bounds: UiRect)
    private data class AuxPress(val button: Int, val action: AuxAction, val bounds: UiRect)
    private var auxiliary: Auxiliary? = null
    private var sourcePicker: SourcePicker? = null
    private val popup: Popup? get() = auxiliary ?: sourcePicker
    private var auxiliaryPress: AuxPress? = null

    data class SourceChoice(val address: SourceAddress, val label: Component, val open: Boolean)

    data class PopupRow(val bounds: UiRect, val label: Component, val enabled: Boolean, val selected: Boolean, val focused: Boolean)
    data class PopupView(val bounds: UiRect, val label: Component, val rows: List<PopupRow>,
        val totalRows: Int, val scroll: Int)

    data class TabView(val page: Page, val cell: CarriedTabRow.Cell, val selected: Boolean,
        val hovered: Boolean, val focused: Boolean, val closeFocused: Boolean) {
        val showClose: Boolean get() = hovered || focused
    }
    data class RowView(val group: Group, val tabs: List<TabView>)

    val narration: AbstractWidget = object : AbstractWidget(0, 0, 0, 0, Component.empty()) {
        override fun renderWidget(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) = Unit
        override fun isValidClickButton(button: Int) = false
        override fun isMouseOver(mouseX: Double, mouseY: Double) = ownsRow(mouseX, mouseY)
        override fun nextFocusPath(event: FocusNavigationEvent): ComponentPath? {
            if (!keyboardAvailable()) return null
            val state = live()
            if (popup != null) return if (isFocused) null else ComponentPath.leaf(this)
            if (isFocused && event !is FocusNavigationEvent.TabNavigation) return null
            val reverse = event is FocusNavigationEvent.TabNavigation && !event.forward()
            val next = nextTabFocus(state, reverse, isFocused) ?: return null
            focus = Focus(next.stop, fromKeyboard = true)
            return ComponentPath.leaf(this)
        }
        override fun getRectangle(): ScreenRectangle {
            val state = live()
            val bounds = popupLayout(state)?.bounds ?: (focusedTarget(state) ?: nextTabFocus(state, false, false))?.let {
                if (it.stop.close) it.tab.cell.close else it.tab.cell.bounds
            } ?: return super.getRectangle()
            val left = floor(bounds.left).toInt()
            val top = floor(bounds.top).toInt()
            return ScreenRectangle(left, top, ceil(bounds.right).toInt() - left, ceil(bounds.bottom).toInt() - top)
        }
        override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int) = this@CarriedTabControls.keyPressed(keyCode, scanCode, modifiers)
        override fun keyReleased(keyCode: Int, scanCode: Int, modifiers: Int) = this@CarriedTabControls.keyReleased(keyCode, scanCode, modifiers)
        override fun narrationPriority(): NarratableEntry.NarrationPriority {
            val state = live()
            return when {
                isFocused && (popup != null || focusedTarget(state) != null) -> NarratableEntry.NarrationPriority.FOCUSED
                currentHover(state) != null -> NarratableEntry.NarrationPriority.HOVERED
                else -> NarratableEntry.NarrationPriority.NONE
            }
        }
        override fun updateWidgetNarration(output: NarrationElementOutput) = narrate(output)
    }

    val popupBounds: UiRect? get() = if (popup == null) null else popupLayout(live())?.bounds
    val choosingSource: Boolean get() {
        if (sourcePicker != null) live()
        return sourcePicker != null
    }
    val popupView: PopupView? get() {
        if (popup == null) return null
        val state = live()
        val menu = popup ?: return null
        val layout = popupLayout(state, menu) ?: return null
        val rows = visibleAuxRows(menu, layout).map { (cmd, bounds) ->
            PopupRow(bounds, cmd.label, cmd.enabled && !state.busy, cmd.selected, narration.isFocused && menu.cursor == cmd.action)
        }
        return PopupView(layout.bounds, layout.label, rows, layout.commands.size, menu.scroll)
    }
    val dropPreview: DropPreview? get() {
        if (capture?.dragging != true) return null
        val state = live()
        val original = capture?.takeIf { it.dragging } ?: return null
        val (x, y) = pointer ?: return null
        val request = proposal(state, original, x, y) ?: return null
        val plan = preview(request) ?: return null
        val insert = request.destination as? Destination.Insert ?: return DropPreview(plan.bounds, null)
        val target = state.groups.first { it.id == insert.groupId }
        // Mark the live row, not the hypothetical new permanent row of a hover-only target.
        val row = target.row ?: return null
        val piece = target.title?.visibleBounds?.firstOrNull { it.contains(x, y) } ?: return null
        val left = maxOf(piece.left, row.bounds.left)
        val right = minOf(piece.right, row.bounds.right)
        val width = minOf(1.0, right - left)
        val marker = row.insertionMarker(insert.index)
        return DropPreview(plan.bounds, UiRect(marker.left.coerceIn(left, maxOf(left, right - width)), piece.top,
            width, piece.height), plan.addsTitle)
    }
    val hasPointerCapture: Boolean get() {
        if (capture == null && auxiliaryPress == null) return false
        live()
        return capture != null || auxiliaryPress != null
    }
    fun awaitingRelease(button: Int): Boolean {
        live()
        return capture?.button == button || auxiliaryPress?.button == button || button in retiredButtons
    }
    fun ownsRow(x: Double, y: Double): Boolean = !hostClosed && tabAt(snapshot(), x, y) != null

    fun tooltipAt(x: Double, y: Double): List<Component>? {
        val state = live()
        val menu = sourcePicker
        if (menu != null && pointerOwner(x, y) == UiSurface.POPUP) {
            val layout = popupLayout(state, menu) ?: return null
            return visibleAuxRows(menu, layout).firstOrNull { it.bounds.contains(x, y) }?.let { listOf(it.command.label) }
        }
        return tabAt(state, x, y)?.page?.let { listOf(it.name, text("close_hint")) }
    }

    fun rowsAt(x: Double, y: Double): List<RowView> {
        val state = live()
        hovered = tabAt(state, x, y)
        val focused = if (focus?.fromKeyboard == true && popup == null && narration.isFocused && keyboardAvailable())
            focusedTarget(state)?.stop else null
        return state.groups.mapNotNull { group ->
            val row = group.row ?: return@mapNotNull null
            RowView(group, row.cells.map { cell ->
                val page = group.pages[cell.index]
                TabView(page, cell, group.selected == page.id, hovered?.page?.id == page.id,
                    focused?.pageId == page.id, focused?.pageId == page.id && focused.close)
            })
        }
    }

    private fun currentHover(state: Snapshot): Tab? = hovered?.takeIf {
        val b = it.cell.bounds
        tabAt(state, b.left + b.width / 2.0, b.top + b.height / 2.0)?.page?.id == it.page.id
    }

    private fun focusTargets(state: Snapshot): List<FocusTarget> = state.groups.flatMap { group ->
        group.row?.cells?.flatMap { cell ->
            val page = group.pages[cell.index]
            val tab = Tab(group, page, cell)
            val body = cell.bounds.copy(width = cell.close.left - cell.bounds.left)
            buildList {
                 if (focusable(state, tab, body)) add(FocusTarget(Stop(group.id, page.id, false), tab))
                 if (focusable(state, tab, cell.close)) add(FocusTarget(Stop(group.id, page.id, true), tab))
            }
        }.orEmpty()
    }

    private fun focusable(state: Snapshot, tab: Tab, bounds: UiRect): Boolean {
        val title = tab.group.title ?: return false
        return title.visibleBounds.any { piece ->
            val left = maxOf(bounds.left, state.viewport.left, piece.left)
            val right = minOf(bounds.right, state.viewport.right, piece.right)
            val top = maxOf(bounds.top, state.viewport.top, piece.top)
            val bottom = minOf(bounds.bottom, state.viewport.bottom, piece.bottom)
            right > left && bottom > top &&
                tabAt(state, (left + right) / 2.0, (top + bottom) / 2.0)?.page?.id == tab.page.id
        }
    }

    private fun focusedTarget(state: Snapshot, targets: List<FocusTarget> = focusTargets(state)): FocusTarget? {
        val target = focus?.stop ?: return null
        return targets.firstOrNull { it.stop == target }
            ?: targets.firstOrNull {
                it.stop.groupId == target.groupId && !it.stop.close && it.tab.group.selected == it.stop.pageId &&
                    it.tab.group.pages.none { page -> page.id == target.pageId }
            }
    }

    private fun nextTabFocus(state: Snapshot, reverse: Boolean, fromFocus: Boolean): FocusTarget? {
        val targets = focusTargets(state)
        if (!fromFocus) return if (reverse) targets.lastOrNull() else targets.firstOrNull()
        val current = focusedTarget(state, targets)
        if (current == null) return null
        return targets.getOrNull(targets.indexOf(current) + if (reverse) -1 else 1)
    }

    fun focusTabs(reverse: Boolean): Boolean {
        if (!keyboardAvailable()) return false
        val next = nextTabFocus(live(), reverse, narration.isFocused) ?: return false
        focus = Focus(next.stop, fromKeyboard = true)
        focusNative(narration)
        return true
    }

    private fun tabAt(state: Snapshot, x: Double, y: Double): Tab? {
        if (!state.viewport.contains(x, y)) return null
        val group = titleGroupAt(state, x, y, pointerOwner(x, y)) ?: return null
        val cell = group.row?.hit(x, y) ?: return null
        return Tab(group, group.pages[cell.index], cell)
    }

    private fun titleGroupAt(state: Snapshot, x: Double, y: Double, owner: UiSurface?): Group? {
        if (owner != UiSurface.MODULE_TITLE && owner != UiSurface.HOVER_TITLE) return null
        return state.groups.lastOrNull { it.title?.let { title -> title.surface == owner && title.contains(x, y) } == true }
    }

    /** A new physical press supersedes an old unused release, even if routed elsewhere. */
    fun observePress(button: Int) { retiredButtons.remove(button) }

    fun press(x: Double, y: Double, button: Int): Boolean {
        if (hostClosed) return false
        val state = live()
        val existing = capture?.button ?: auxiliaryPress?.button
        if (existing != null) {
            if (existing != button) retiredButtons += button
            return true
        }
        observePress(button)
        val menu = popup
        if (menu != null) {
            val layout = popupLayout(state, menu)
            if (layout?.bounds?.contains(x, y) != true || pointerOwner(x, y) != UiSurface.POPUP) {
                retiredButtons += button
                closePopup()
            } else {
                val hit = visibleAuxRows(menu, layout).firstOrNull { it.bounds.contains(x, y) }
                if (button == GLFW_MOUSE_BUTTON_LEFT && !state.busy && hit?.command?.enabled == true) {
                    menu.cursor = hit.command.action
                    focusNative(narration)
                    auxiliaryPress = AuxPress(button, hit.command.action, hit.bounds)
                } else retiredButtons += button
            }
            return true
        }
        val tab = tabAt(state, x, y) ?: return false
        if (button == GLFW_MOUSE_BUTTON_RIGHT) return false
        val action = when (button) {
            GLFW_MOUSE_BUTTON_LEFT -> if (tab.cell.close.contains(x, y)) Action.CLOSE_BUTTON else Action.SELECT
            GLFW_MOUSE_BUTTON_MIDDLE -> Action.CLOSE_MIDDLE
            else -> null
        }
        if (action == null || state.busy) {
            retiredButtons += button
        } else {
            capture = Capture(button, tab.group, tab.page.id, action, x, y, state.stamp())
            // Keep native focus for Tab navigation, but only keyboard navigation can focus
            // the close stop. An unmatched mouse release must never arm Enter/Space to close.
            focus = Focus(Stop(tab.group.id, tab.page.id, close = false), fromKeyboard = false)
            focusNative(narration)
        }
        return true
    }

    fun drag(x: Double, y: Double, button: Int): Boolean {
        live(pointerEvent = true)
        if (button in retiredButtons) return true
        auxiliaryPress?.let { return it.button == button }
        val original = capture ?: return false
        if (original.button != button) return false
        if (!x.isFinite() || !y.isFinite()) cancelCapture()
        else if (original.action == Action.SELECT && (original.dragging || original.crossed(x, y))) {
            if (!original.dragging) startDrag(original)
            updateDragHover(x, y)
        }
        return true
    }

    fun release(x: Double, y: Double, button: Int): Boolean {
        if (hostClosed) return false
        val owned = capture?.button == button || auxiliaryPress?.button == button || button in retiredButtons
        val previousRelease = deliveringRelease
        deliveringRelease = button
        try {
            return releaseMatching(x, y, button) || owned
        } finally {
            deliveringRelease = previousRelease
        }
    }

    private fun releaseMatching(x: Double, y: Double, button: Int): Boolean {
        val state = live(pointerEvent = true)
        if (retiredButtons.remove(button)) return true
        auxiliaryPress?.let { original ->
            if (original.button != button) return false
            auxiliaryPress = null
            val menu = popup ?: return true
            val layout = popupLayout(state, menu) ?: return true
            if (pointerOwner(x, y) == UiSurface.POPUP) {
                val match = visibleAuxRows(menu, layout).firstOrNull {
                    it.command.action == original.action && it.command.enabled && it.bounds == original.bounds && it.bounds.contains(x, y)
                }
                if (match != null) activatePopup(state, menu, match.command.action)
            }
            return true
        }
        val original = capture ?: return false
        if (original.button != button) return false
        capture = null // A callback may synchronously reconcile geometry; this release already arrived.
        pointer = null
        if (!x.isFinite() || !y.isFinite()) {
            if (original.dragging) finishOrganization()
            return true
        }
        if (original.dragging) {
            try {
                val request = proposal(state, original, x, y)
                if (request != null && preview(request) != null) commit(request)
            } finally {
                finishOrganization()
            }
            return true
        }
        // A release that jumps past the threshold without an observed drag is neither
        // a short click nor a new organization gesture.
        if (original.action == Action.SELECT && original.crossed(x, y)) return true
        val tab = tabAt(state, x, y)?.takeIf { it.group.id == original.group.id && it.page.id == original.page }
            ?: return true
        val isClose = tab.cell.close.contains(x, y)
        when (original.action) {
            Action.SELECT -> if (!isClose) select(original.page)
            Action.CLOSE_BUTTON -> if (isClose) close(original.page)
            Action.CLOSE_MIDDLE -> close(original.page)
        }
        return true
    }

    private fun startDrag(original: Capture) {
        if (!canOrganize()) {
            cancelCapture()
            return
        }
        original.dragging = true
        startOrganization(original.group.id, original.group.title)
        live(acceptOrganizationTransition = true).also { original.stamp = it.stamp() }
    }

    /** Also called once per frame: a stationary pointer receives no native drag events. */
    fun updateDragHover(x: Double, y: Double): Boolean {
        if (!draggingTab) return false
        val state = live()
        val source = capture?.takeIf { it.dragging } ?: return false
        pointer = x to y
        val owner = pointerOwner(x, y)
        val id = if (state.busy || !state.viewport.contains(x, y)) null else when (owner) {
            UiSurface.MODULE -> windowAt(x, y)
            else -> titleGroupAt(state, x, y, owner)?.id
        }
        val target = id?.takeIf { it != source.group.id && state.groups.any { group -> group.id == it } }
        if (target != source.hoverTarget) {
            source.hoverTarget = target
            source.hoverSince = nowMillis()
            source.activated = false
        }
        if (target == null || source.activated || nowMillis() - source.hoverSince < DRAG_HOVER_MS) return false
        source.activated = true
        return activateWindow(target)
    }

    private fun proposal(state: Snapshot, source: Capture, x: Double, y: Double): DropRequest? {
        if (!state.viewport.contains(x, y)) return null
        val owner = pointerOwner(x, y)
        val titleTarget = titleGroupAt(state, x, y, owner)
        val destination = when {
            titleTarget != null -> {
                val index = titleTarget.row?.insertionAt(x, y) ?: return null
                Destination.Insert(titleTarget.id, index)
            }
            // Occupied content is a valid place to split, never a proxy for a hidden title.
            owner == null || owner == UiSurface.MODULE -> {
                val bounds = source.group.bounds
                fun clamp(value: Double, origin: Double, start: Double, end: Double): Double {
                    val min = origin + ceil((start - origin) / GRID_SIZE) * GRID_SIZE
                    val max = origin + floor((end - origin) / GRID_SIZE) * GRID_SIZE
                    return value.coerceIn(min, maxOf(min, max))
                }
                Destination.Place(
                    clamp(bounds.left + x - source.startX, bounds.left, state.viewport.left, state.viewport.right - bounds.width),
                    clamp(bounds.top + y - source.startY, bounds.top, state.viewport.top, state.viewport.bottom - bounds.height))
            }
            else -> return null
        }
        return DropRequest(source.group.id, source.page, destination)
    }

    fun keyPressed(key: Int, scan: Int, mods: Int): Boolean {
        if (hostClosed) return false
        val keyId = key to scan
        if (keyId in heldKeys || ClientModuleInputRetirement.isRetiredKey(key, scan)) return true
        val state = live()
        if ((key == GLFW_KEY_ESCAPE && (capture != null || popup != null)) ||
            (sourcePicker != null && CarriedContainerKeyMappings.matches(key, scan))) {
            heldKeys += keyId
            cancelCapture()
            closePopup()
            return true
        }
        if (!keyboardAvailable()) return false
        val activate = key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER || key == GLFW_KEY_SPACE
        val backwards = key == GLFW_KEY_UP || key == GLFW_KEY_LEFT
        val forwards = key == GLFW_KEY_DOWN || key == GLFW_KEY_RIGHT
        val menu = popup
        if (menu != null) {
            val layout = popupLayout(state, menu) ?: return false
            if (key == GLFW_KEY_TAB || backwards || forwards) {
                heldKeys += keyId
                if (auxiliaryPress == null) stepAuxiliary(menu, layout, backwards || key == GLFW_KEY_TAB && mods and GLFW_MOD_SHIFT != 0)
                return true
            }
            if (activate) {
                heldKeys += keyId
                val action = menu.cursor ?: return true
                if (!state.busy && auxiliaryPress == null && layout.commands.any { it.action == action && it.enabled })
                    activatePopup(state, menu, action)
                return true
            }
            return false
        }
        if (!narration.isFocused || mods and (GLFW_MOD_CONTROL or GLFW_MOD_ALT or GLFW_MOD_SUPER) != 0) return false
        if (!activate && !backwards && !forwards) return false
        val targets = focusTargets(state)
        val current = focusedTarget(state, targets) ?: return false
        if (activate) {
            heldKeys += keyId
            if (!state.busy && capture == null) {
                if (current.stop.close) close(current.stop.pageId) else select(current.stop.pageId)
            }
        } else {
            heldKeys += keyId
            val next = Math.floorMod(targets.indexOf(current) + if (backwards) -1 else 1, targets.size)
            focus = Focus(targets[next].stop, fromKeyboard = true)
        }
        return true
    }

    @Suppress("UNUSED_PARAMETER")
    fun keyReleased(key: Int, scan: Int, mods: Int): Boolean = heldKeys.remove(key to scan)

    /** Used if an already-dispatched keyboard action opened the auxiliary popup. */
    fun holdKeyUntilRelease(key: Int, scan: Int) {
        if (!hostClosed) heldKeys += key to scan
    }

    /** May be opened synchronously by a host button while that button still owns its press. */
    fun openAuxiliary(groupId: String): Boolean {
        if (hostClosed || startingOrganization) return false
        val state = live()
        if (capture != null || popup != null || organizing) return false
        val group = state.groups.firstOrNull { it.id == groupId && it.pages.isNotEmpty() } ?: return false
        val menu = Auxiliary(groupId, group.selected, state.stamp(), ownsOrganization = !state.editing,
            cursor = AuxAction.Page(group.selected))
        val layout = popupLayout(state, menu) ?: return false
        // The invoking property button can still own its native press. The host's
        // organization admission excludes that press, while state.busy still blocks commands.
        if (menu.ownsOrganization && !canOrganize()) return false
        auxiliary = menu
        if (menu.ownsOrganization) {
            startOrganization(groupId, group.title)
            menu.stamp = live(acceptOrganizationTransition = true).stamp()
            if (auxiliary !== menu) return false
        }
        if (layout.commands.indexOfFirst { it.action == menu.cursor } >= layout.rows)
            menu.scroll = layout.commands.indexOfFirst { it.action == menu.cursor } - layout.rows + 1
        focus = null // The popup uses its own cursor, not the last tab navigation stop.
        focusNative(narration)
        return true
    }

    fun openSources(x: Double, y: Double, choices: List<SourceChoice>, available: () -> Boolean,
        choose: (SourceAddress) -> Unit): Boolean {
        val state = live()
        if (hostClosed || state.busy || state.editing || !state.viewport.contains(x, y) ||
            capture != null || popup != null || organizing || choices.isEmpty() || !available()) return false
        val menu = SourcePicker(x, y, state.stamp(), choices.toList(), available, choose)
        if (popupLayout(state, menu) == null) return false
        sourcePicker = menu
        focus = null
        focusNative(narration)
        return true
    }

    fun mouseScrolled(x: Double, y: Double, amount: Double): Boolean {
        val state = live()
        val menu = popup ?: return ownsRow(x, y)
        val layout = popupLayout(state, menu) ?: return true
        if (auxiliaryPress == null && layout.bounds.contains(x, y) && pointerOwner(x, y) == UiSurface.POPUP && amount.isFinite())
            menu.scroll = (menu.scroll - amount.compareTo(0.0)).coerceIn(0, (layout.commands.size - layout.rows).coerceAtLeast(0))
        return true
    }

    private fun popupLayout(state: Snapshot, menu: Popup? = popup): AuxLayout? {
        menu ?: return null
        if (state.viewport.width < 60.0) return null
        if (menu is SourcePicker) {
            val commands = menu.choices.map { AuxCommand(AuxAction.Source(it.address), it.label, selected = it.open) }
            val rows = minOf(commands.size, 9, ((state.viewport.height - AUX_HEADER - 2.0) / AUX_ROW).toInt())
            if (rows <= 0) return null
            val width = minOf(244.0, state.viewport.width)
            val height = AUX_HEADER + AUX_ROW * rows + 2.0
            val left = menu.x.coerceIn(state.viewport.left, state.viewport.right - width)
            val top = menu.y.coerceIn(state.viewport.top, state.viewport.bottom - height)
            return AuxLayout(UiRect(left, top, width, height), rows, commands, text("source_picker"))
        }
        require(menu is Auxiliary)
        val group = state.groups.firstOrNull { it.id == menu.groupId } ?: return null
        val index = group.pages.indexOfFirst { it.id == menu.pageId }
        if (index < 0) return null
        val commands = if (menu.targets) listOf(AuxCommand(AuxAction.Command.BACK, text("back"))) +
            state.groups.filter { it.id != group.id }.mapNotNull { target ->
                target.pages.firstOrNull { it.id == target.selected }?.let {
                    AuxCommand(AuxAction.MergeTarget(target.id), text("target", it.name, it.source))
                }
            }
        else group.pages.map { AuxCommand(AuxAction.Page(it.id), text("page", it.name), selected = it.id == menu.pageId) } + listOf(
            AuxCommand(AuxAction.Command.MERGE, text("merge"), state.groups.size > 1),
            AuxCommand(AuxAction.Direction.LEFT, text("move_left"), index > 0),
            AuxCommand(AuxAction.Direction.RIGHT, text("move_right"), index < group.pages.lastIndex),
            AuxCommand(AuxAction.Command.DETACH, text("detach"), group.pages.size > 1),
            AuxCommand(AuxAction.Command.CLOSE, text("close")),
        )
        val rows = minOf(commands.size, ((state.viewport.height - AUX_HEADER - 2.0) / AUX_ROW).toInt())
        if (rows <= 0) return null
        val width = minOf(184.0, state.viewport.width)
        val height = AUX_HEADER + AUX_ROW * rows + 2.0
        val left = group.bounds.left.coerceIn(state.viewport.left, state.viewport.right - width)
        val top = (group.bounds.top + CarriedTabRow.HEIGHT).takeIf { it + height <= state.viewport.bottom }
            ?: (group.bounds.top - height).coerceIn(state.viewport.top, state.viewport.bottom - height)
        val title = when {
            menu.invalid -> text("invalid")
            menu.targets -> text("targets")
            else -> text("manage")
        }
        return AuxLayout(UiRect(left, top, width, height), rows, commands, title)
    }

    private fun visibleAuxRows(menu: Popup, layout: AuxLayout): List<AuxHit> = layout.commands.drop(menu.scroll)
        .take(layout.rows).mapIndexed { index, command ->
            AuxHit(command, UiRect(layout.bounds.left + 2.0, layout.bounds.top + AUX_HEADER + index * AUX_ROW,
                layout.bounds.width - 4.0, AUX_ROW))
        }

    private fun stepAuxiliary(menu: Popup, layout: AuxLayout, reverse: Boolean) {
        val actionable = layout.commands.filter(AuxCommand::enabled)
        if (actionable.isEmpty()) return
        val previous = actionable.indexOfFirst { it.action == menu.cursor }
        val index = if (previous == -1 && reverse) actionable.lastIndex
            else Math.floorMod(previous + if (reverse) -1 else 1, actionable.size)
        val next = actionable[index]
        menu.cursor = next.action
        val absolute = layout.commands.indexOf(next)
        if (absolute < menu.scroll) menu.scroll = absolute
        if (absolute >= menu.scroll + layout.rows) menu.scroll = absolute - layout.rows + 1
    }

    private fun activatePopup(state: Snapshot, menu: Popup, action: AuxAction) {
        if (state.busy) return
        if (menu is SourcePicker) {
            val source = (action as? AuxAction.Source)?.address ?: return
            closePopup()
            if (menu.available()) menu.choose(source)
            return
        }
        require(menu is Auxiliary)
        val group = state.groups.firstOrNull { it.id == menu.groupId } ?: return
        menu.invalid = false
        val destination: Destination = when (action) {
            is AuxAction.Page -> { menu.pageId = action.id; return }
            is AuxAction.MergeTarget -> {
                val target = state.groups.firstOrNull { it.id == action.id } ?: return
                Destination.Insert(target.id, target.pages.size)
            }
            AuxAction.Direction.LEFT -> Destination.Insert(group.id, group.pages.indexOfFirst { it.id == menu.pageId } - 1)
            AuxAction.Direction.RIGHT -> Destination.Insert(group.id, group.pages.indexOfFirst { it.id == menu.pageId } + 2)
            AuxAction.Command.MERGE, AuxAction.Command.BACK -> {
                menu.targets = action == AuxAction.Command.MERGE
                menu.scroll = 0
                menu.cursor = if (menu.targets) AuxAction.Command.BACK else AuxAction.Page(menu.pageId)
                return
            }
            AuxAction.Command.DETACH -> Destination.DetachNearby
            AuxAction.Command.CLOSE -> { completeAuxiliary(menu) { close(menu.pageId) }; return }
            is AuxAction.Source -> return
        }
        val request = DropRequest(group.id, menu.pageId, destination)
        if (preview(request) == null) menu.invalid = true
        else completeAuxiliary(menu) { commit(request) }
    }

    private fun completeAuxiliary(menu: Auxiliary, action: () -> Unit) {
        closeAuxiliary(keepOrganization = true)
        try { action() } finally { if (menu.ownsOrganization) finishOrganization() }
    }

    private fun narrate(output: NarrationElementOutput) {
        val state = live()
        val menu = popup
        if (menu != null) {
            val layout = popupLayout(state, menu) ?: return
            val index = layout.commands.indexOfFirst { it.action == menu.cursor }
            output.add(NarratedElementType.TITLE, layout.commands.getOrNull(index)?.label ?: layout.label)
            if (index >= 0) output.add(NarratedElementType.POSITION, Component.translatable("narrator.position.list", index + 1, layout.commands.size))
            if (menu is Auxiliary && menu.invalid) output.add(NarratedElementType.HINT, text("invalid"))
            return
        }
        val target = if (narration.isFocused) focusedTarget(state) else null
        val tab = target?.tab ?: currentHover(state) ?: return
        val title = if (target?.stop?.close == true) text("close").copy().append(": ").append(tab.page.name) else tab.page.name
        output.add(NarratedElementType.TITLE, title)
        output.add(NarratedElementType.POSITION, Component.translatable("narrator.position.list", tab.cell.index + 1, tab.group.pages.size))
        output.add(NarratedElementType.HINT, if (tab.group.selected == tab.page.id)
            tab.page.source.copy().append(". ").append(text("current")) else tab.page.source)
        output.add(NarratedElementType.USAGE, text(if (target?.stop?.close == true) "close_hint" else "select_hint"))
    }

    private fun live(acceptOrganizationTransition: Boolean = false, pointerEvent: Boolean = false): Snapshot {
        if (hostClosed) return Snapshot(emptyList(), viewport = UiRect(0.0, 0.0, 0.0, 0.0), editing = false, busy = true)
        val state = snapshot()
        // The mode callback can inspect capture/popup while native focus is being retired.
        // Validate once it returns, rather than cancelling against its intermediate state.
        if (startingOrganization) return state
        // Pre-paint geometry queries must not retire a press from the preceding frame.
        // An actual drag/release still requires the current frame's painted surface.
        fun Snapshot.rejectPress() = busy && (pointerEvent || !retainPressDuringPaint)
        val wasOrganizing = organizing
        if (capture?.let { original ->
                val pressedTitle = requireNotNull(original.group.title)
                state.rejectPress() || !original.stamp.matches(state.stamp(), acceptOrganizationTransition) ||
                    (!original.dragging && state.groups.firstOrNull { it.id == original.group.id }?.title?.let {
                        it.bounds == pressedTitle.bounds && it.surface == pressedTitle.surface && it.tabBounds == pressedTitle.tabBounds
                    } != true)
            } == true) cancelCapture()
        if (auxiliary?.let { !it.stamp.matches(state.stamp(), acceptOrganizationTransition) } == true) closeAuxiliary()
        if (sourcePicker?.let { it.stamp != state.stamp() || !it.available() } == true) closePopup()
        val current = if (wasOrganizing && !organizing) snapshot() else state
        if (current.rejectPress()) cancelAuxiliaryPress()
        return current
    }

    private fun startOrganization(groupId: String, title: ModuleTitle?) {
        organizingGroupId = groupId
        organizationTitle = title
        startingOrganization = true
        try {
            organizingChanged(true)
        } finally {
            startingOrganization = false
            // An explicit retirement during start takes logical effect immediately, but
            // must not run the inverse native mode callback inside the first one.
            if (!organizing) organizingChanged(false)
        }
    }

    private fun finishOrganization() {
        if (organizingGroupId == null) return
        organizingGroupId = null
        organizationTitle = null
        if (!startingOrganization) organizingChanged(false)
    }

    private fun cancelCapture() {
        val original = capture ?: return
        retiredButtons += original.button
        capture = null
        pointer = null
        if (original.dragging) finishOrganization()
    }

    private fun cancelAuxiliaryPress() {
        auxiliaryPress?.let { retiredButtons += it.button }
        auxiliaryPress = null
    }

    private fun closeAuxiliary(keepOrganization: Boolean = false) {
        cancelAuxiliaryPress()
        val old = auxiliary ?: return
        auxiliary = null
        // Resume Tab navigation from this page without treating popup dismissal as tab navigation.
        focus = Focus(Stop(old.groupId, old.pageId, close = false), fromKeyboard = false)
        if (old.ownsOrganization && !keepOrganization) finishOrganization()
    }

    private fun closePopup() {
        if (sourcePicker == null) { closeAuxiliary(); return }
        cancelAuxiliaryPress()
        sourcePicker = null
        narration.setFocused(false)
    }

    fun retire() {
        // Page controls share the group's release fence, including transfer on host close.
        retirePagePress()?.let { retiredButtons += it }
        cancelCapture()
        closePopup()
        focus = null
        hovered = null
        narration.setFocused(false)
    }

    /** Terminal host disposal; a replacement Screen must not inherit these releases. */
    fun retireForHostClose() {
        if (hostClosed) return
        hostClosed = true
        retire()
        finishOrganization()
        retiredButtons.filter { it != deliveringRelease }.forEach(ClientModuleInputRetirement::retireMousePress)
        heldKeys.forEach { (key, scan) -> ClientModuleInputRetirement.retireKey(key, scan) }
        retiredButtons.clear()
        heldKeys.clear()
    }

    companion object {
        private const val DRAG_HOVER_MS = 350L
        private const val AUX_HEADER = 13.0
        private const val AUX_ROW = 13.0
        internal fun text(key: String, vararg args: Any) = Component.translatable("screen.latticeui.carried_tabs.$key", *args)
    }
}

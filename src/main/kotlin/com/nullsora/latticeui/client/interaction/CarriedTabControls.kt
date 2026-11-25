package com.nullsora.latticeui.client.interaction

import com.nullsora.latticeui.client.rendering.CarriedTabRow
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.layout.UiRect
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
    private val untitledClick: (String) -> Unit = {},
    private val keyboardAvailable: () -> Boolean = { true },
) {
    data class Page(val id: CarriedPageId, val name: Component, val source: Component, val icon: ItemStack? = null)
    data class Group(
        val id: String,
        val bounds: UiRect,
        val variantId: String,
        val titled: Boolean,
        val pages: List<Page>,
        val selected: CarriedPageId,
        val projectedTitle: UiRect? = null,
    ) {
        val row get() = if (titled && pages.isNotEmpty()) CarriedTabRow(bounds, pages.size) else null
    }

    data class Snapshot(
        val groups: List<Group>,
        val viewport: UiRect,
        val editing: Boolean,
        val busy: Boolean,
        val inputRevision: Long = 0L,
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
    data class DropPreview(val bounds: UiRect, val marker: UiRect?, val titlePreview: Group?) {
        val addsTitle get() = titlePreview != null
        val insertRow get() = titlePreview?.row?.bounds
    }

    private data class GroupStamp(val id: String, val bounds: UiRect, val variant: String, val titled: Boolean,
        val pages: List<CarriedPageId>, val selected: CarriedPageId)
    private data class Stamp(val viewport: UiRect, val editing: Boolean, val revision: Long, val groups: List<GroupStamp>)
    private fun Snapshot.stamp() = Stamp(viewport, editing, inputRevision, groups.map {
        GroupStamp(it.id, it.bounds, it.variantId, it.titled, it.pages.map(Page::id), it.selected)
    })

    private data class Tab(val group: Group, val page: Page, val cell: CarriedTabRow.Cell)
    private enum class Action { SELECT, CLOSE_BUTTON, CLOSE_MIDDLE, UNTITLED_MOVE }
    private data class Capture(val button: Int, val group: Group, val page: CarriedPageId, val action: Action,
        val startX: Double, val startY: Double, val stamp: Stamp) {
        var dragging = false
        val canDrag get() = stamp.editing && (action == Action.SELECT || action == Action.UNTITLED_MOVE)
        fun crossed(x: Double, y: Double): Boolean {
            val dx = x - startX
            val dy = y - startY
            return dx * dx + dy * dy > 9.0
        }
    }

    private var capture: Capture? = null
    private val retiredButtons = mutableSetOf<Int>()
    private val heldKeys = mutableSetOf<Pair<Int, Int>>()
    private var hovered: Tab? = null
    private data class Stop(val groupId: String, val pageId: CarriedPageId, val close: Boolean)
    private data class FocusTarget(val stop: Stop, val tab: Tab)
    private data class Focus(val stop: Stop, val fromKeyboard: Boolean)
    private var focus: Focus? = null
    private var pointer: Pair<Double, Double>? = null

    private data class Auxiliary(val groupId: String, var pageId: CarriedPageId, val stamp: Stamp,
        var targets: Boolean = false, var scroll: Int = 0, var cursor: AuxAction? = null, var invalid: Boolean = false)
    private sealed interface AuxAction {
        data class Page(val id: CarriedPageId) : AuxAction
        data class MergeTarget(val id: String) : AuxAction
        enum class Direction : AuxAction { LEFT, RIGHT }
        enum class Command : AuxAction { MERGE, DETACH, CLOSE, BACK }
    }
    private data class AuxCommand(val action: AuxAction, val label: Component, val enabled: Boolean = true, val selected: Boolean = false)
    private data class AuxLayout(val bounds: UiRect, val rows: Int, val commands: List<AuxCommand>, val label: Component)
    private data class AuxHit(val command: AuxCommand, val bounds: UiRect)
    private data class AuxPress(val button: Int, val action: AuxAction, val bounds: UiRect)
    private var auxiliary: Auxiliary? = null
    private var auxiliaryPress: AuxPress? = null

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
            if (auxiliary != null) return if (isFocused) null else ComponentPath.leaf(this)
            if (isFocused && event !is FocusNavigationEvent.TabNavigation) return null
            val reverse = event is FocusNavigationEvent.TabNavigation && !event.forward()
            val next = nextTabFocus(state, reverse, isFocused) ?: return null
            focus = Focus(next.stop, fromKeyboard = true)
            return ComponentPath.leaf(this)
        }
        override fun getRectangle(): ScreenRectangle {
            val state = live()
            val bounds = auxiliaryLayout(state)?.bounds ?: (focusedTarget(state) ?: nextTabFocus(state, false, false))?.let {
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
                isFocused && (auxiliary != null || focusedTarget(state) != null) -> NarratableEntry.NarrationPriority.FOCUSED
                currentHover(state) != null -> NarratableEntry.NarrationPriority.HOVERED
                else -> NarratableEntry.NarrationPriority.NONE
            }
        }
        override fun updateWidgetNarration(output: NarrationElementOutput) = narrate(output)
    }

    val popupBounds: UiRect? get() = if (auxiliary == null) null else auxiliaryLayout(live())?.bounds
    val popupView: PopupView? get() {
        if (auxiliary == null) return null
        val state = live()
        val menu = auxiliary ?: return null
        val layout = auxiliaryLayout(state) ?: return null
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
        val insert = request.destination as? Destination.Insert ?: return DropPreview(plan.bounds, null, null)
        val target = state.groups.first { it.id == insert.groupId }
        val title = if (plan.addsTitle) {
            val page = original.group.pages.first { it.id == original.page }
            val pages = target.pages.toMutableList().apply { add(insert.index, page) }
            target.copy(bounds = plan.bounds, titled = true, pages = pages, selected = page.id)
        } else null
        return DropPreview(plan.bounds, (title ?: target).row?.insertionMarker(insert.index), title)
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
    fun ownsRow(x: Double, y: Double): Boolean = tabAt(snapshot(), x, y) != null

    fun tooltipAt(x: Double, y: Double): List<Component>? = tabAt(live(), x, y)?.page?.let {
        listOf(it.name, text("close_hint"))
    }

    fun rowsAt(x: Double, y: Double): List<RowView> {
        val state = live()
        hovered = tabAt(state, x, y)
        val focused = if (focus?.fromKeyboard == true && auxiliary == null && narration.isFocused && keyboardAvailable())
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
                if (focusable(state, body, page.id)) add(FocusTarget(Stop(group.id, page.id, false), tab))
                if (focusable(state, cell.close, page.id)) add(FocusTarget(Stop(group.id, page.id, true), tab))
            }
        }.orEmpty()
    }

    private fun focusable(state: Snapshot, bounds: UiRect, id: CarriedPageId): Boolean {
        val left = maxOf(bounds.left, state.viewport.left)
        val right = minOf(bounds.right, state.viewport.right)
        val top = maxOf(bounds.top, state.viewport.top)
        val bottom = minOf(bounds.bottom, state.viewport.bottom)
        if (right <= left || bottom <= top) return false
        return tabAt(state, (left + right) / 2.0, (top + bottom) / 2.0)?.page?.id == id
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
        if (!state.viewport.contains(x, y) || pointerOwner(x, y) != UiSurface.MODULE) return null
        val group = state.groups.asReversed().firstOrNull { it.bounds.contains(x, y) } ?: return null
        val cell = group.row?.hit(x, y) ?: return null
        return Tab(group, group.pages[cell.index], cell)
    }

    fun press(x: Double, y: Double, button: Int): Boolean {
        val state = live()
        val existing = capture?.button ?: auxiliaryPress?.button
        if (existing != null) {
            if (existing != button) retiredButtons += button
            return true
        }
        retiredButtons.remove(button) // A real new press supersedes an already-ended gesture.
        val menu = auxiliary
        if (menu != null) {
            val layout = auxiliaryLayout(state)
            if (layout?.bounds?.contains(x, y) != true || pointerOwner(x, y) != UiSurface.POPUP) {
                closeAuxiliary()
                retiredButtons += button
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
        val tab = tabAt(state, x, y)
        if (tab == null) {
            if (!state.editing || button != GLFW_MOUSE_BUTTON_LEFT || !state.viewport.contains(x, y) ||
                pointerOwner(x, y) != UiSurface.MODULE) return false
            val plain = state.groups.asReversed().firstOrNull { it.bounds.contains(x, y) }
                ?.takeIf { !it.titled && it.pages.size == 1 } ?: return false
            if (state.busy) retiredButtons += button
            else capture = Capture(button, plain, plain.pages.single().id, Action.UNTITLED_MOVE, x, y, state.stamp())
            return true
        }
        if (button == GLFW_MOUSE_BUTTON_RIGHT && state.editing) return false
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
        live()
        if (button in retiredButtons) return true
        auxiliaryPress?.let { return it.button == button }
        val original = capture ?: return false
        if (original.button != button) return false
        if (!x.isFinite() || !y.isFinite()) cancelCapture()
        else if (original.canDrag && (original.dragging || original.crossed(x, y))) {
            original.dragging = true
            pointer = x to y
        }
        return true
    }

    fun release(x: Double, y: Double, button: Int): Boolean {
        val state = live()
        if (retiredButtons.remove(button)) return true
        auxiliaryPress?.let { original ->
            if (original.button != button) return false
            auxiliaryPress = null
            val menu = auxiliary ?: return true
            val layout = auxiliaryLayout(state) ?: return true
            if (pointerOwner(x, y) == UiSurface.POPUP) {
                val match = visibleAuxRows(menu, layout).firstOrNull {
                    it.command.action == original.action && it.command.enabled && it.bounds == original.bounds && it.bounds.contains(x, y)
                }
                if (match != null) activateAuxiliary(state, menu, match.command.action)
            }
            return true
        }
        val original = capture ?: return false
        if (original.button != button) return false
        capture = null // A callback may synchronously reconcile geometry; this release already arrived.
        pointer = null
        if (original.canDrag && (original.dragging || original.crossed(x, y))) {
            val request = proposal(state, original, x, y)
            if (request != null && preview(request) != null) commit(request)
            return true
        }
        if (original.action == Action.UNTITLED_MOVE) {
            if (original.group.bounds.contains(x, y) && pointerOwner(x, y) == UiSurface.MODULE)
                untitledClick(original.group.id)
            return true
        }
        val tab = tabAt(state, x, y)?.takeIf { it.group.id == original.group.id && it.page.id == original.page }
            ?: return true
        val isClose = tab.cell.close.contains(x, y)
        when (original.action) {
            Action.SELECT -> if (!isClose) select(original.page)
            Action.CLOSE_BUTTON -> if (isClose) close(original.page)
            Action.CLOSE_MIDDLE -> close(original.page)
            Action.UNTITLED_MOVE -> Unit
        }
        return true
    }

    private fun proposal(state: Snapshot, source: Capture, x: Double, y: Double): DropRequest? {
        if (!state.viewport.contains(x, y)) return null
        val owner = pointerOwner(x, y)
        val target = state.groups.asReversed().firstOrNull { it.bounds.contains(x, y) }
        val wholeUntitled = source.action == Action.UNTITLED_MOVE
        // A cross-group insert can vacate the only page's old module. Its former
        // content is not an obstruction to a projected title that now sits there.
        val projected = if (owner == null || owner == UiSurface.MODULE && target?.id == source.group.id && source.group.pages.size == 1)
            projectedInsertion(state, source, x, y) else null
        val destination = when {
            projected != null -> projected
            owner == null || owner == UiSurface.MODULE && wholeUntitled && target?.id == source.group.id ->
                Destination.Place(source.group.bounds.left + x - source.startX, source.group.bounds.top + y - source.startY)
            owner == UiSurface.MODULE && target != null -> {
                val index = when {
                    wholeUntitled -> target.pages.size
                    target.titled -> target.row?.insertionAt(x, y)
                    y < target.bounds.top + CarriedTabRow.HEIGHT -> target.pages.size
                    else -> null
                } ?: return null // A page cannot be dropped in the content of a titled module.
                Destination.Insert(target.id, index)
            }
            else -> return null // Includes higher bands, other modules, and native protected regions.
        }
        return DropRequest(source.group.id, source.page, destination)
    }

    /** Growing an anchored module can put the new row above its previous hit area. */
    private fun projectedInsertion(state: Snapshot, source: Capture, x: Double, y: Double): Destination.Insert? =
        state.groups.lastOrNull { it.id != source.group.id && it.projectedTitle?.contains(x, y) == true }
            ?.let { Destination.Insert(it.id, it.pages.size) }
            ?.takeIf { preview(DropRequest(source.group.id, source.page, it))?.addsTitle == true }

    fun keyPressed(key: Int, scan: Int, mods: Int): Boolean {
        val keyId = key to scan
        if (keyId in heldKeys) return true
        val state = live()
        if (key == GLFW_KEY_ESCAPE && (capture != null || auxiliary != null)) {
            cancelCapture()
            closeAuxiliary()
            heldKeys += keyId
            return true
        }
        if (!keyboardAvailable()) return false
        val activate = key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER || key == GLFW_KEY_SPACE
        val backwards = key == GLFW_KEY_UP || key == GLFW_KEY_LEFT
        val forwards = key == GLFW_KEY_DOWN || key == GLFW_KEY_RIGHT
        if (auxiliary != null) {
            val menu = auxiliary ?: return false
            val layout = auxiliaryLayout(state) ?: return false
            if (key == GLFW_KEY_TAB || backwards || forwards) {
                stepAuxiliary(menu, layout, backwards || key == GLFW_KEY_TAB && mods and GLFW_MOD_SHIFT != 0)
                return true
            }
            if (activate) {
                heldKeys += keyId
                val action = menu.cursor ?: return true
                if (!state.busy && auxiliaryPress == null && layout.commands.any { it.action == action && it.enabled })
                    activateAuxiliary(state, menu, action)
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
            val next = Math.floorMod(targets.indexOf(current) + if (backwards) -1 else 1, targets.size)
            focus = Focus(targets[next].stop, fromKeyboard = true)
        }
        return true
    }

    @Suppress("UNUSED_PARAMETER")
    fun keyReleased(key: Int, scan: Int, mods: Int): Boolean = heldKeys.remove(key to scan)

    /** May be opened synchronously by a host button while that button still owns its press. */
    fun openAuxiliary(groupId: String): Boolean {
        val state = live()
        if (!state.editing || capture != null || auxiliaryPress != null) return false
        val group = state.groups.firstOrNull { it.id == groupId && it.pages.isNotEmpty() } ?: return false
        auxiliary = Auxiliary(groupId, group.selected, state.stamp(), cursor = AuxAction.Page(group.selected))
        val menu = requireNotNull(auxiliary)
        val layout = auxiliaryLayout(state) ?: run { auxiliary = null; return false }
        if (layout.commands.indexOfFirst { it.action == menu.cursor } >= layout.rows)
            menu.scroll = layout.commands.indexOfFirst { it.action == menu.cursor } - layout.rows + 1
        focus = null // The popup uses its own cursor, not the last tab navigation stop.
        focusNative(narration)
        return true
    }

    fun mouseScrolled(x: Double, y: Double, amount: Double): Boolean {
        val state = live()
        val menu = auxiliary ?: return ownsRow(x, y)
        val layout = auxiliaryLayout(state) ?: return true
        if (auxiliaryPress == null && layout.bounds.contains(x, y) && pointerOwner(x, y) == UiSurface.POPUP && amount.isFinite())
            menu.scroll = (menu.scroll - amount.compareTo(0.0)).coerceIn(0, (layout.commands.size - layout.rows).coerceAtLeast(0))
        return true
    }

    private fun auxiliaryLayout(state: Snapshot): AuxLayout? {
        val menu = auxiliary ?: return null
        val group = state.groups.firstOrNull { it.id == menu.groupId } ?: return null
        val index = group.pages.indexOfFirst { it.id == menu.pageId }
        if (index < 0 || state.viewport.width < 60.0) return null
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

    private fun visibleAuxRows(menu: Auxiliary, layout: AuxLayout): List<AuxHit> = layout.commands.drop(menu.scroll)
        .take(layout.rows).mapIndexed { index, command ->
            AuxHit(command, UiRect(layout.bounds.left + 2.0, layout.bounds.top + AUX_HEADER + index * AUX_ROW,
                layout.bounds.width - 4.0, AUX_ROW))
        }

    private fun stepAuxiliary(menu: Auxiliary, layout: AuxLayout, reverse: Boolean) {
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

    private fun activateAuxiliary(state: Snapshot, menu: Auxiliary, action: AuxAction) {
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
            AuxAction.Command.CLOSE -> { closeAuxiliary(); close(menu.pageId); return }
        }
        val request = DropRequest(group.id, menu.pageId, destination)
        if (preview(request) == null) menu.invalid = true
        else { closeAuxiliary(); commit(request) }
    }

    private fun narrate(output: NarrationElementOutput) {
        val state = live()
        val menu = auxiliary
        if (menu != null) {
            val layout = auxiliaryLayout(state) ?: return
            val index = layout.commands.indexOfFirst { it.action == menu.cursor }
            output.add(NarratedElementType.TITLE, layout.commands.getOrNull(index)?.label ?: layout.label)
            if (index >= 0) output.add(NarratedElementType.POSITION, Component.translatable("narrator.position.list", index + 1, layout.commands.size))
            if (menu.invalid) output.add(NarratedElementType.HINT, text("invalid"))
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

    private fun live(): Snapshot {
        val state = snapshot()
        if (capture?.let { state.busy || it.stamp != state.stamp() } == true) cancelCapture()
        if (auxiliary?.let { it.stamp != state.stamp() } == true) closeAuxiliary()
        if (state.busy) cancelAuxiliaryPress()
        return state
    }

    private fun cancelCapture() {
        capture?.let { retiredButtons += it.button }
        capture = null
        pointer = null
    }

    private fun cancelAuxiliaryPress() {
        auxiliaryPress?.let { retiredButtons += it.button }
        auxiliaryPress = null
    }

    private fun closeAuxiliary() {
        cancelAuxiliaryPress()
        val old = auxiliary ?: return
        auxiliary = null
        // Resume Tab navigation from this page without treating popup dismissal as tab navigation.
        focus = Focus(Stop(old.groupId, old.pageId, close = false), fromKeyboard = false)
    }

    fun retire() {
        cancelCapture()
        closeAuxiliary()
        focus = null
        hovered = null
        narration.setFocused(false)
    }

    companion object {
        private const val AUX_HEADER = 13.0
        private const val AUX_ROW = 13.0
        internal fun text(key: String, vararg args: Any) = Component.translatable("screen.latticeui.carried_tabs.$key", *args)
    }
}

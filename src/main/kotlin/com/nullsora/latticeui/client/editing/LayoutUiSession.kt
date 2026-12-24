package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.rendering.CarriedTabRow
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.protection.ScreenProtectionSession
import com.nullsora.latticeui.layout.UiRect

internal enum class ManagementPage { MAIN, ADD, TRANSFER }
internal enum class ModuleAction(val translationKey: String) {
    MINIMIZE("screen.latticeui.manage.minimize"), REMOVE("screen.latticeui.manage.remove"),
    RECOVER("screen.latticeui.manage.recover"),
    ORGANIZE_TABS("screen.latticeui.carried_tabs.manage"),
}

/** GUI-lifetime navigation and pointer ownership. Does not own inventory authorization. */
internal class LayoutUiSession(
    val layout: LayoutSession,
    val protection: ScreenProtectionSession? = null,
    private val editAllowed: () -> Boolean = { true },
    private val protectionChanged: () -> Unit = {},
    private val saveLayoutEdit: (String) -> Boolean = { true },
    private val saveModuleAction: (ModuleView) -> Boolean = { true },
    private val endCarriedContainer: (String, Boolean) -> Boolean = { _, _ -> false },
    private val organizeCarriedTabs: ((String) -> Boolean)? = null,
    private val closeModule: (String) -> Boolean = { false },
    private val minimizeAllowed: () -> Boolean = editAllowed,
    private val minimizeModule: (String) -> Unit = {},
) {
    var page = ManagementPage.MAIN
        private set
    var visible = false
        private set
    var moduleTarget: String? = null
        private set
    private var moduleTargetIdentity: Any? = null
    private var moduleTargetRevision = -1L
    var inPlaceExpanded = false
        private set
    private enum class TitleAction { MOVE, PROPERTIES, PIN, MINIMIZE, CLOSE }
    private fun allowed(action: TitleAction) = when (action) {
        // The window gesture gate allows a held stack, but excludes drag-split and pending actions.
        TitleAction.MOVE, TitleAction.PIN, TitleAction.MINIMIZE -> minimizeAllowed()
        TitleAction.PROPERTIES, TitleAction.CLOSE -> editAllowed()
    }
    private data class TitlePress(
        val title: ModuleTitle,
        val identity: Any,
        val occupied: UiRect,
        val x: Double,
        val y: Double,
        val action: TitleAction,
        var dragged: Boolean = false,
    ) {
        fun crosses(newX: Double, newY: Double) = (newX - x) * (newX - x) + (newY - y) * (newY - y) > 9.0
    }
    private var titlePress: TitlePress? = null
    private var selectedTitle: ModuleTitle? = null
    val pinnedTitle get() = titlePress?.title ?: selectedTitle
    val draggingModule get() = titlePress?.let { it.action == TitleAction.MOVE && it.dragged } == true
    var organizingTabs = false
        private set
    val inPlaceVisible get() = inPlaceExpanded && modulesEditable && selectedModule != null
    val selectedModule get() = moduleTarget?.let(layout::visibleModuleView)
    val targetBounds get() = selectedModule?.committedBounds
    val editTargetIdentity get() = moduleTargetIdentity
    fun ownsEditTarget(identity: Any): Boolean = identity === moduleTargetIdentity
    var editFailure: Boolean = false
        private set
    var inputRevision = 0L
        private set
    private var observedLayoutRevision = layout.layoutRevision
    var capturedButton: Int? = null
        private set
    private val cancelledReleases = mutableSetOf<Int>()
    private var viewportWidth = -1
    private var viewportHeight = -1
    val modulesEditable get() = layout.mode == LayoutMode.EDIT && protection?.enabled != false

    fun toggleVisible() {
        cancelInput()
        visible = !visible
    }

    fun navigate(page: ManagementPage) {
        if (modulesEditable) collapseInPlace()
        this.page = page
    }

    // Identity belongs to the layout, not the representation of its rollback checkpoint.
    private fun liveModuleIdentity(id: String): Any? = layout.instanceById(id)

    private fun selectModule(id: String?) {
        moduleTarget = id
        moduleTargetIdentity = id?.let(::liveModuleIdentity)
        moduleTargetRevision = layout.layoutRevision
    }

    fun collapseInPlace() {
        inPlaceExpanded = false
        if (organizingTabs || draggingModule) return
        selectedTitle = null
        selectModule(null)
        if (layout.mode != LayoutMode.USE) layout.setMode(LayoutMode.USE)
    }

    fun dismissModuleProperties(button: Int): Boolean {
        if (!modulesEditable || !inPlaceExpanded) return false
        // The press and release remain owned after mode returns to USE.
        collapseInPlace()
        capture(button)
        return true
    }

    fun tabOrganization(active: Boolean) {
        if (active && (layout.mode != LayoutMode.USE || protection?.enabled == false)) return
        if (organizingTabs == active) return
        organizingTabs = active
        layout.setMode(if (active) LayoutMode.EDIT else LayoutMode.USE)
    }

    fun editModule(edit: (String) -> Boolean): Boolean {
        validate()
        val id = selectedModule?.instanceId ?: return false
        if (!modulesEditable || !inPlaceVisible || !editAllowed()) return false
        var accepted = false
        return layout.commitEdit({ saveLayoutEdit(id) }, { edit(id).also { accepted = it } }).also { editFailure = !it && accepted }
    }

    /** Shared capabilities for recovery rows and the selected target, independent of host kind. */
    fun moduleActions(id: String): List<ModuleAction> {
        val module = layout.moduleViews.firstOrNull { it.instanceId == id } ?: return emptyList()
        return when {
            module.isMinimized -> emptyList()
            module.isTemporarilyCollapsed -> if (module.type.isCarried) emptyList() else listOf(ModuleAction.RECOVER)
            module.type.isCarried && !module.type.singleton && organizeCarriedTabs != null ->
                listOf(ModuleAction.ORGANIZE_TABS, ModuleAction.MINIMIZE, ModuleAction.REMOVE)
            else -> listOf(ModuleAction.MINIMIZE, ModuleAction.REMOVE)
        }
    }

    fun canRecoverModule(id: String): Boolean =
        layout.mode == LayoutMode.USE && protection?.enabled != false &&
            ModuleAction.RECOVER in moduleActions(id)

    fun performModuleAction(id: String, action: ModuleAction): EditResult {
        validate()
        val recovery = action == ModuleAction.RECOVER
        if (!editAllowed() || action !in moduleActions(id) ||
            (if (recovery) !canRecoverModule(id) else !modulesEditable || moduleTarget != id)) return EditResult.INVALID
        // The pre-operation target determines the destination: minimize/remove intentionally make
        // it disappear from visibleModuleViews before persistence is called.
        val target = layout.moduleViews.firstOrNull { it.instanceId == id } ?: return EditResult.INVALID
        if (action == ModuleAction.ORGANIZE_TABS) {
            val title = selectedTitle
            collapseInPlace()
            if (organizeCarriedTabs?.invoke(id) == true) return EditResult.SAVED
            openProperties(id, title)
            return EditResult.INVALID
        }
        if (target.type.isCarried && action == ModuleAction.REMOVE) {
            // Host revocation is irreversible. Never put authorization or its live instance
            // inside the ordinary layout checkpoint/rollback, even if a later file write fails.
            val saved = endCarriedContainer(id, false)
            validate()
            return if (layout.moduleViews.any { it.instanceId == id }) EditResult.INVALID
                else if (saved) EditResult.SAVED else EditResult.SAVE_FAILED
        }
        var accepted = false
        val saved = layout.commitEdit({ saveModuleAction(target) }) {
            when (action) {
                ModuleAction.MINIMIZE -> layout.minimizeModule(id)
                ModuleAction.REMOVE -> layout.removeModule(id)
                ModuleAction.RECOVER -> layout.recoverModule(id)
                ModuleAction.ORGANIZE_TABS -> false
            }.also { accepted = it }
        }
        editFailure = !saved && accepted
        if (saved) {
            cancelInput()
            if (moduleTarget == id) collapseInPlace()
        }
        return if (saved) EditResult.SAVED else if (accepted) EditResult.SAVE_FAILED else EditResult.GEOMETRY
    }

    fun back() {
        endEditing()
    }

    fun setProtectionEnabled(enabled: Boolean): Boolean {
        val settings = protection ?: return false
        if (!settings.setEnabled(enabled)) return false
        if (!enabled) endEditing()
        protectionChanged()
        return true
    }

    /** Recheck at native geometry/input boundaries, also after persistence can turn read-only. */
    fun validate(): Boolean {
        var invalidated = false
        if (observedLayoutRevision != layout.layoutRevision) {
            cancelInput()
            observedLayoutRevision = layout.layoutRevision
        }
        if (titlePress?.let { press ->
                liveModuleIdentity(press.title.instanceId) !== press.identity ||
                    !layout.isModuleExpanded(press.title.instanceId) ||
                    draggingModule && !layout.hasInputConsumption || !allowed(press.action)
            } == true) {
            cancelInput()
            invalidated = true
        }
        if (protection?.enabled == false && layout.mode != LayoutMode.USE) {
            endEditing()
            return true
        }
        moduleTarget?.let { id ->
            if (moduleTargetRevision != layout.layoutRevision) {
                if (liveModuleIdentity(id) !== moduleTargetIdentity) {
                    cancelInput()
                    collapseInPlace()
                    invalidated = true
                } else moduleTargetRevision = layout.layoutRevision
            }
        }
        if (moduleTarget != null && (!modulesEditable || selectedModule == null)) {
            cancelInput()
            collapseInPlace()
            invalidated = true
        }
        return invalidated
    }

    private fun endEditing() {
        cancelInput()
        layout.setMode(LayoutMode.USE)
        selectedTitle = null
        organizingTabs = false
        page = ManagementPage.MAIN
        selectModule(null)
        inPlaceExpanded = false
    }

    fun syncGeometry(width: Int, height: Int) {
        require(width >= 0 && height >= 0)
        if (viewportWidth != width || viewportHeight != height) {
            cancelInput()
            if (inPlaceExpanded && modulesEditable) collapseInPlace()
            viewportWidth = width
            viewportHeight = height
        }
    }

    /** UI lifetime only; the native host keeps its original access/Owner/epoch close path. */
    fun close() {
        endEditing()
        cancelledReleases.forEach(ClientModuleInputRetirement::retireMousePress)
        cancelledReleases.clear()
        visible = false
    }

    fun awaitingRelease(button: Int): Boolean = button in cancelledReleases
    fun observePress(button: Int) { cancelledReleases.remove(button) }

    fun capture(button: Int) {
        capturedButton = button
    }

    fun pressTitle(title: ModuleTitle, x: Double, y: Double, button: Int, pageCount: Int = 0): Boolean {
        validate()
        if (!title.contains(x, y) || protection?.enabled == false) return false
        val module = layout.visibleModuleView(title.instanceId) ?: return false
        val action = when {
            button == 1 -> TitleAction.PROPERTIES
            button != 0 -> return false
            title.pin?.contains(x, y) == true -> TitleAction.PIN
            title.minimize?.contains(x, y) == true -> TitleAction.MINIMIZE
            title.close?.contains(x, y) == true -> TitleAction.CLOSE
            module.type.isCarried && title.grab?.contains(x, y) != true &&
                CarriedTabRow.at(title, pageCount)?.inEmptyTail(x, y) != true -> return false
            else -> TitleAction.MOVE
        }
        if (capturedButton != null || awaitingRelease(button)) return true
        // A rejected secondary press must not take the native gesture's first release.
        if (layout.mode != LayoutMode.USE || !allowed(action)) {
            ClientModuleInputRetirement.retireMousePress(button)
            return true
        }
        capture(button)
        titlePress = TitlePress(title, liveModuleIdentity(module.instanceId) ?: return true,
            module.displayBounds ?: return true, x, y, action)
        return true
    }

    private fun openProperties(id: String, title: ModuleTitle?) {
        layout.setMode(LayoutMode.EDIT)
        selectModule(id)
        selectedTitle = title
        inPlaceExpanded = true
        editFailure = false
    }

    fun mouseClicked(x: Double, y: Double, button: Int): Boolean {
        validate()
        if (capturedButton != null || button in cancelledReleases) {
            if (capturedButton != button) cancelledReleases += button
            return true
        }
        if (!modulesEditable) return false
        capture(button)
        return true
    }

    fun mouseDragged(x: Double, y: Double, button: Int): Boolean {
        validate()
        if (capturedButton == button && (!x.isFinite() || !y.isFinite())) cancelInput()
        if (button in cancelledReleases) return true
        if (capturedButton == null) return false
        if (capturedButton != button) return true
        titlePress?.let { press ->
            if (!press.dragged && press.crosses(x, y)) {
                if (press.action == TitleAction.MOVE) {
                    layout.setMode(LayoutMode.EDIT)
                    if (!layout.beginEditPreview(press.title.instanceId)) {
                        layout.setMode(LayoutMode.USE)
                        cancelInput()
                        return true
                    }
                    selectModule(press.title.instanceId)
                }
                press.dragged = true
            }
            if (draggingModule) {
                layout.moveEditPreview(press.occupied.left + x - press.x, press.occupied.top + y - press.y)
            }
        }
        return true
    }

    fun mouseReleased(x: Double, y: Double, button: Int, hitTitle: ModuleTitle? = null): Boolean {
        validate()
        if (capturedButton == button && (!x.isFinite() || !y.isFinite())) cancelInput()
        if (cancelledReleases.remove(button)) return true
        if (capturedButton == null) return false
        if (capturedButton != button) return true
        val press = titlePress
        titlePress = null
        // Saving can synchronously rebuild native geometry. This release already arrived;
        // reentrant cancellation must not leave it fenced as a future release.
        capturedButton = null
        if (press != null) completeTitlePress(press, x, y, hitTitle)
        return true
    }

    private fun completeTitlePress(press: TitlePress, x: Double, y: Double, hit: ModuleTitle?) {
        val id = press.title.instanceId
        if (press.action == TitleAction.MOVE && press.dragged) {
            val before = layout.layoutRevision
            var legal = false
            val saved = layout.commitEdit({ layout.layoutRevision == before || saveLayoutEdit(id) }) {
                layout.commitEditPreview(press.occupied.left + x - press.x, press.occupied.top + y - press.y).also { legal = it }
            }
            layout.cancelInput()
            layout.setMode(LayoutMode.USE)
            selectModule(null)
            editFailure = legal && !saved
            return
        }
        if (hit?.instanceId != id || !hit.contains(x, y) || !allowed(press.action)) return
        when (press.action) {
            TitleAction.PROPERTIES -> if (!press.dragged && !press.crosses(x, y)) openProperties(id, press.title)
            TitleAction.PIN -> if (hit.pin?.contains(x, y) == true && hit.alwaysOnTop == press.title.alwaysOnTop) {
                editFailure = !layout.commitEdit({ saveLayoutEdit(id) }) { layout.toggleWindowPin(id) }
            }
            TitleAction.MINIMIZE -> if (hit.minimize?.contains(x, y) == true) minimizeModule(id)
            TitleAction.CLOSE -> if (hit.close?.contains(x, y) == true) editFailure = !closeModule(id)
            TitleAction.MOVE -> Unit
        }
    }

    fun cancelInput() {
        inputRevision++
        capturedButton?.let(cancelledReleases::add)
        capturedButton = null
        if (draggingModule) {
            layout.setMode(LayoutMode.USE)
            selectModule(null)
        }
        titlePress = null
        layout.cancelInput()
    }

    fun release(button: Int): Boolean {
        if (cancelledReleases.remove(button)) return true
        val captured = capturedButton ?: return false
        if (captured == button) {
            if (titlePress != null) cancelInput()
            capturedButton = null
            cancelledReleases.remove(button)
        }
        return true
    }
}

package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.rendering.CarriedTabRow
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.protection.ScreenProtectionSession
import com.nullsora.latticeui.protection.ScreenProtectionRegion
import com.nullsora.latticeui.protection.ScreenProtectionLimits
import com.nullsora.latticeui.layout.UiRect
import kotlin.math.round

internal enum class ManagementPage { MAIN, ADD, TRANSFER, PROTECTION }
internal enum class UiEditTool { USE, MODULE, PROTECTION }
internal enum class ModuleAction(val translationKey: String) {
    HIDE("screen.latticeui.manage.hide"), REMOVE("screen.latticeui.manage.remove"),
    RESTORE("screen.latticeui.manage.restore"), RECOVER("screen.latticeui.manage.recover"),
    ORGANIZE_TABS("screen.latticeui.carried_tabs.manage"),
}
internal data class ProtectionOverlay(val id: String, val number: Int, val bounds: UiRect, val selected: Boolean, val preview: Boolean, val valid: Boolean)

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
    private enum class TitleAction { MOVE, PROPERTIES, CLOSE }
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
    val inPlaceVisible get() = inPlaceExpanded &&
        (modulesEditable && selectedModule != null ||
            protectionEditable && selectedRegion != null && !selectedRegionOffscreen && protectionDrag?.dragged != true)
    val selectedModule get() = layout.visibleModuleViews.firstOrNull {
        it.instanceId == moduleTarget && it.isVisible && !it.isTemporarilyCollapsed && it.displayBounds != null
    }
    val targetBounds get() = if (protectionEditable) selectedRegion?.bounds else selectedModule?.committedBounds
    val editTargetIdentity: Any? get() = if (protectionEditable) regionTarget?.let { "region:$it" } else moduleTargetIdentity
    fun ownsEditTarget(identity: Any): Boolean = if (protectionEditable) identity == editTargetIdentity else identity === moduleTargetIdentity
    var editFailure: Boolean = false
        private set
    var inputRevision = 0L
        private set
    private var observedLayoutRevision = layout.layoutRevision
    var regionTarget: String? = null
        private set
    var capturedButton: Int? = null
        private set
    private val cancelledReleases = mutableSetOf<Int>()
    private enum class CaptureOwner { PANEL, TITLE, PROTECTION, DISMISS }
    private var captureOwner: CaptureOwner? = null
    private var capturedLayoutRevision = 0L
    private var viewportWidth = -1
    private var viewportHeight = -1
    private var protectionGeometryRevision = protection?.geometryRevision
    private data class ProtectionDrag(val id: String, val start: UiRect, val x: Double, val y: Double,
        val geometryRevision: Long, var preview: UiRect, val same: Boolean, val expanded: Boolean, var dragged: Boolean = false)
    private var protectionDrag: ProtectionDrag? = null
    val tool: UiEditTool get() = when {
        layout.mode == LayoutMode.USE -> UiEditTool.USE
        page == ManagementPage.PROTECTION -> UiEditTool.PROTECTION
        else -> UiEditTool.MODULE
    }
    val modulesEditable get() = tool == UiEditTool.MODULE && protection?.enabled != false
    val protectionEditable get() = tool == UiEditTool.PROTECTION && protection?.enabled == true && protection.writable
    val selectedRegion: ScreenProtectionRegion? get() = protection?.regions?.firstOrNull {
        it.id == regionTarget && it.active && !it.deleted && it.relativeBounds != null
    }
    val regionPreview: UiRect? get() = protectionDrag?.preview
    val selectedRegionOffscreen: Boolean get() = selectedRegion?.bounds?.let {
        viewportWidth > 0 && viewportHeight > 0 && (it.right <= 0 || it.bottom <= 0 || it.left >= viewportWidth || it.top >= viewportHeight)
    } == true
    val protectionOverlays: List<ProtectionOverlay> get() {
        if (!protectionEditable) return emptyList()
        val body = protection?.bodyBounds ?: return emptyList()
        val regions = protection.regions.withIndex().filter { it.value.active && !it.value.deleted && it.value.bounds != null }
        return (regions.filter { it.value.id != regionTarget } + regions.filter { it.value.id == regionTarget }).map { (index, region) ->
            val preview = protectionDrag?.takeIf { it.id == region.id }?.preview
            ProtectionOverlay(region.id, index + 1, preview?.translated(body.left, body.top) ?: requireNotNull(region.bounds),
                region.id == regionTarget, preview != null, preview?.let(ScreenProtectionLimits::validRect) ?: true)
        }
    }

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
        if (tool == UiEditTool.PROTECTION || organizingTabs || draggingModule) return
        selectedTitle = null
        selectModule(null)
        if (layout.mode != LayoutMode.USE) layout.setMode(LayoutMode.USE)
    }

    fun dismissModuleProperties(button: Int): Boolean {
        if (!modulesEditable || !inPlaceExpanded) return false
        // The press and release remain owned after mode returns to USE.
        collapseInPlace()
        capture(button)
        captureOwner = CaptureOwner.DISMISS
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
            !module.isVisible -> listOf(ModuleAction.RESTORE)
            module.isOffscreen || module.isTemporarilyCollapsed -> listOf(ModuleAction.RECOVER)
            module.type.isCarried && !module.type.singleton && organizeCarriedTabs != null ->
                listOf(ModuleAction.ORGANIZE_TABS, ModuleAction.REMOVE)
            module.type.isCarried -> listOf(ModuleAction.REMOVE)
            module.type == ModuleType.INVENTORY_CONTROLS -> emptyList()
            else -> listOf(ModuleAction.HIDE, ModuleAction.REMOVE)
        }
    }

    fun canRecoverModule(id: String): Boolean =
        tool == UiEditTool.USE && protection?.enabled != false &&
            moduleActions(id).any { it == ModuleAction.RESTORE || it == ModuleAction.RECOVER }

    fun performModuleAction(id: String, action: ModuleAction): EditResult {
        validate()
        val recovery = action == ModuleAction.RESTORE || action == ModuleAction.RECOVER
        if (!editAllowed() || action !in moduleActions(id) ||
            (if (recovery) !canRecoverModule(id) else !modulesEditable || moduleTarget != id)) return EditResult.INVALID
        // The pre-operation target determines the destination: hide/remove intentionally make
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
                ModuleAction.HIDE -> layout.hideModule(id)
                ModuleAction.REMOVE -> layout.removeModule(id)
                ModuleAction.RESTORE -> layout.restoreModule(id)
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

    fun editRegion(rect: UiRect): Boolean {
        validate()
        val id = selectedRegion?.id ?: return false
        return saveRegion(id, rect).also { editFailure = !it }
    }

    fun openProtection(): Boolean {
        val settings = protection ?: return false
        if (!settings.enabled || !settings.writable || !editAllowed() || tool == UiEditTool.MODULE) return false
        cancelInput()
        layout.setMode(LayoutMode.EDIT)
        page = ManagementPage.PROTECTION
        selectModule(null)
        inPlaceExpanded = false
        visible = true
        return true
    }

    fun back() {
        cancelInput()
        layout.setMode(LayoutMode.USE)
        selectedTitle = null
        organizingTabs = false
        page = ManagementPage.MAIN
        selectModule(null)
        regionTarget = null
        inPlaceExpanded = false
    }

    fun selectRegion(id: String): Boolean {
        if (!protectionEditable || protection?.regions?.none { it.id == id && it.active && !it.deleted } != false) return false
        regionTarget = id
        selectModule(null)
        inPlaceExpanded = true
        return true
    }

    fun resizeRegion(widthDelta: Int, heightDelta: Int): Boolean {
        val region = selectedRegion ?: return false
        val rect = region.relativeBounds ?: return false
        return saveRegion(region.id, rect.copy(width = rect.width + widthDelta, height = rect.height + heightDelta))
    }

    fun canResizeRegion(widthDelta: Int, heightDelta: Int): Boolean = protectionEditable && selectedRegion?.relativeBounds?.let {
        ScreenProtectionLimits.validRect(it.copy(width = it.width + widthDelta, height = it.height + heightDelta))
    } == true

    private fun saveRegion(id: String, rect: UiRect): Boolean {
        if (!protectionEditable || !ScreenProtectionLimits.validRect(rect)) return false
        return protection!!.update(id, rect).also { editFailure = !it; if (it) protectionChanged() }
    }

    fun addRegion(): Boolean {
        if (!protectionEditable) return false
        val id = protection!!.add(UiRect(0.0, 0.0, 18.0, 18.0)) ?: return false
        regionTarget = id
        selectModule(null)
        inPlaceExpanded = true
        protectionChanged()
        return true
    }

    fun deleteRegion(): Boolean {
        if (!protectionEditable) return false
        val id = selectedRegion?.id ?: return false
        return protection!!.remove(id).also { if (it) { regionTarget = null; inPlaceExpanded = false; protectionChanged() } }
    }

    fun restoreProtectionDefaults(): Boolean {
        if (!protectionEditable) return false
        return protection!!.restoreDefaults().also { if (it) { regionTarget = null; inPlaceExpanded = false; protectionChanged() } }
    }

    fun recoverRegion(): Boolean {
        if (!protectionEditable || !selectedRegionOffscreen) return false
        val region = selectedRegion ?: return false
        val origin = protection?.bodyBounds ?: return false
        val rect = region.relativeBounds ?: return false
        return saveRegion(region.id, rect.copy(
            left = origin.left.coerceIn(0.0, (viewportWidth - 1).toDouble()) - origin.left,
            top = origin.top.coerceIn(0.0, (viewportHeight - 1).toDouble()) - origin.top,
        ))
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
        if (protectionGeometryRevision != protection?.geometryRevision) {
            cancelInput()
            protectionGeometryRevision = protection?.geometryRevision
        }
        protectionDrag?.let { drag ->
            if (protection?.geometryRevision != drag.geometryRevision || selectedRegion?.id != drag.id || selectedRegion?.relativeBounds != drag.start ||
                layout.layoutRevision != capturedLayoutRevision) cancelInput()
        }
        if (titlePress?.let { press ->
                liveModuleIdentity(press.title.instanceId) !== press.identity ||
                    layout.visibleModuleViews.none { it.instanceId == press.title.instanceId } ||
                    draggingModule && !layout.hasInputConsumption || !editAllowed()
            } == true) {
            cancelInput()
            invalidated = true
        }
        val invalidProtection = page == ManagementPage.PROTECTION &&
            (protection?.enabled != true || !protection.writable || layout.mode != LayoutMode.EDIT)
        if (invalidProtection || protection?.enabled == false && layout.mode != LayoutMode.USE) {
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
        if (regionTarget != null && selectedRegion == null) {
            cancelInput()
            regionTarget = null
            inPlaceExpanded = false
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
        regionTarget = null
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
        captureOwner = CaptureOwner.PANEL
        capturedLayoutRevision = layout.layoutRevision
    }

    fun pressTitle(title: ModuleTitle, x: Double, y: Double, button: Int, pageCount: Int = 0): Boolean {
        validate()
        if (!title.contains(x, y) || tool == UiEditTool.PROTECTION) return false
        val module = layout.visibleModuleViews.firstOrNull { it.instanceId == title.instanceId } ?: return false
        val action = when {
            button == 1 -> TitleAction.PROPERTIES
            button != 0 -> return false
            title.close?.contains(x, y) == true -> TitleAction.CLOSE
            module.type.isCarried && title.grab?.contains(x, y) != true &&
                CarriedTabRow.at(title, pageCount)?.inEmptyTail(x, y) != true -> return false
            else -> TitleAction.MOVE
        }
        if (capturedButton != null || awaitingRelease(button)) return true
        // A rejected secondary press must not take the native gesture's first release.
        if (layout.mode != LayoutMode.USE || !editAllowed()) {
            ClientModuleInputRetirement.retireMousePress(button)
            return true
        }
        capture(button)
        titlePress = TitlePress(title, liveModuleIdentity(module.instanceId) ?: return true,
            module.displayBounds ?: return true, x, y, action)
        captureOwner = CaptureOwner.TITLE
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
        if (protectionEditable) {
            capture(button)
            captureOwner = CaptureOwner.PROTECTION
            val target = protectionOverlays.asReversed().firstOrNull { it.bounds.contains(x, y) }
            if (target != null) {
                val same = regionTarget == target.id
                regionTarget = target.id
                if (button == 0) {
                    val rect = requireNotNull(selectedRegion?.relativeBounds)
                    protectionDrag = ProtectionDrag(target.id, rect, x, y, protection!!.geometryRevision, rect, same, inPlaceExpanded)
                }
            }
            return true // Native GUI is isolated even in blank space or a non-primary press.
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
        if (captureOwner == CaptureOwner.PROTECTION) updatePreview(x, y)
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
        val owner = captureOwner
        // Saving can synchronously rebuild native geometry. This release already arrived;
        // reentrant cancellation must not leave it fenced as a future release.
        capturedButton = null
        captureOwner = null
        when (owner) {
            CaptureOwner.TITLE -> if (press != null) completeTitlePress(press, x, y, hitTitle)
            CaptureOwner.PROTECTION -> {
                updatePreview(x, y)
                val drag = protectionDrag
                protectionDrag = null
                if (drag != null) {
                    if (!drag.dragged) inPlaceExpanded = !drag.same || !drag.expanded
                    else if (drag.preview != drag.start) saveRegion(drag.id, drag.preview)
                }
            }
            else -> Unit
        }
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
        if (hit?.instanceId != id || !editAllowed()) return
        when (press.action) {
            TitleAction.PROPERTIES -> if (!press.dragged && !press.crosses(x, y)) openProperties(id, press.title)
            TitleAction.CLOSE -> if (hit.close?.contains(x, y) == true) editFailure = !closeModule(id)
            TitleAction.MOVE -> Unit
        }
    }

    private fun updatePreview(x: Double, y: Double) {
        if (!x.isFinite() || !y.isFinite()) return
        protectionDrag?.let {
            val dx = x - it.x
            val dy = y - it.y
            if (dx * dx + dy * dy > 9.0) it.dragged = true
            if (it.dragged) it.preview = it.start.translated(round(dx), round(dy))
        }
    }

    fun cancelInput() {
        inputRevision++
        capturedButton?.let(cancelledReleases::add)
        capturedButton = null
        captureOwner = null
        protectionDrag = null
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
            if (captureOwner == CaptureOwner.TITLE) cancelInput()
            capturedButton = null
            captureOwner = null
            cancelledReleases.remove(button)
        }
        return true
    }
}

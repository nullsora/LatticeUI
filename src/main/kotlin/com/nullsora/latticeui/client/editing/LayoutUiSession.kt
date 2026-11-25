package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.client.interaction.mouseClicked
import com.nullsora.latticeui.client.interaction.mouseDragged
import com.nullsora.latticeui.client.interaction.mouseReleased

import com.nullsora.latticeui.client.rendering.ControlModuleGeometry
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
    END_ACCESS("screen.latticeui.carried_container.end"),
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
    private data class TargetPress(val x: Double, val y: Double, val same: Boolean, val expanded: Boolean,
        val moduleId: String? = null, var dragged: Boolean = false) {
        fun crosses(x: Double, y: Double) = (x - this.x) * (x - this.x) + (y - this.y) * (y - this.y) > 9.0
    }
    private var targetPress: TargetPress? = null
    val inPlaceVisible get() = inPlaceExpanded && !(capturedButton == 0 && targetPress?.dragged == true) &&
        (modulesEditable && selectedModule != null || protectionEditable && selectedRegion != null && !selectedRegionOffscreen)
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
    private enum class CaptureOwner { PANEL, MODULE, PROTECTION }
    private var captureOwner: CaptureOwner? = null
    private var capturedLayoutRevision = 0L
    private var viewportWidth = -1
    private var viewportHeight = -1
    private var protectionGeometryRevision = protection?.geometryRevision
    private data class ProtectionDrag(val id: String, val start: UiRect, val x: Double, val y: Double, val geometryRevision: Long, var preview: UiRect)
    private var protectionDrag: ProtectionDrag? = null
    private data class ControlPress(val x: Double, val y: Double, val click: () -> Unit) {
        fun draggedTo(x: Double, y: Double): Boolean = (x - this.x) * (x - this.x) + (y - this.y) * (y - this.y) >= 9.0
    }
    private var controlPress: ControlPress? = null
    private var protectionEntryMode: LayoutMode? = null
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
        this.page = page
    }

    // Identity belongs to the layout, not the representation of its rollback checkpoint.
    private fun liveModuleIdentity(id: String): Any? = layout.instanceById(id)

    private fun selectModule(id: String?) {
        moduleTarget = id
        moduleTargetIdentity = id?.let(::liveModuleIdentity)
        moduleTargetRevision = layout.layoutRevision
    }

    fun collapseInPlace() { inPlaceExpanded = false }

    fun toggleModuleProperties(id: String): Boolean {
        validate()
        if (!modulesEditable || layout.visibleModuleViews.none { it.instanceId == id }) return false
        val expanded = moduleTarget != id || !inPlaceExpanded
        selectModule(id)
        inPlaceExpanded = expanded
        return true
    }

    fun editModule(edit: (String) -> Boolean): Boolean {
        validate()
        val id = selectedModule?.instanceId ?: return false
        if (!modulesEditable || !inPlaceVisible) return false
        var accepted = false
        return layout.commitEdit({ saveLayoutEdit(id) }, { edit(id).also { accepted = it } }).also { editFailure = !it && accepted }
    }

    /** Shared capabilities for recovery rows and the selected target, independent of host kind. */
    fun moduleActions(id: String): List<ModuleAction> {
        val module = layout.moduleViews.firstOrNull { it.instanceId == id } ?: return emptyList()
        return when {
            !module.isVisible -> listOf(ModuleAction.RESTORE)
            module.isOffscreen || module.isTemporarilyCollapsed -> listOf(ModuleAction.RECOVER)
            module.type == ModuleType.CARRIED_SHULKER && organizeCarriedTabs != null -> listOf(ModuleAction.ORGANIZE_TABS)
            module.type.isCarried -> listOf(ModuleAction.END_ACCESS)
            module.type == ModuleType.INVENTORY_CONTROLS -> emptyList()
            else -> listOf(ModuleAction.HIDE, ModuleAction.REMOVE)
        }
    }

    fun performModuleAction(id: String, action: ModuleAction): EditResult {
        validate()
        if (!modulesEditable || !editAllowed() || action !in moduleActions(id)) return EditResult.INVALID
        // The pre-operation target determines the destination: hide/remove intentionally make
        // it disappear from visibleModuleViews before persistence is called.
        val target = layout.moduleViews.firstOrNull { it.instanceId == id } ?: return EditResult.INVALID
        if (action == ModuleAction.ORGANIZE_TABS)
            return if (organizeCarriedTabs?.invoke(id) == true) EditResult.SAVED else EditResult.INVALID
        if (target.type.isCarried && action == ModuleAction.END_ACCESS) {
            // Host revocation is irreversible. Never put authorization or its live instance
            // inside the ordinary layout checkpoint/rollback, even if a later file write fails.
            val saved = endCarriedContainer(id, true)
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
                ModuleAction.END_ACCESS, ModuleAction.ORGANIZE_TABS -> false
            }.also { accepted = it }
        }
        editFailure = !saved && accepted
        if (saved) {
            cancelInput()
            if (moduleTarget == id) {
                selectModule(null)
                inPlaceExpanded = false
            }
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
        if (!settings.enabled || !settings.writable || !editAllowed()) return false
        if (page != ManagementPage.PROTECTION) protectionEntryMode = layout.mode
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
        if (page == ManagementPage.PROTECTION) {
            val restored = if (protectionEntryMode == LayoutMode.EDIT && protection?.enabled == true && editAllowed())
                LayoutMode.EDIT else LayoutMode.USE
            layout.setMode(restored)
        }
        protectionEntryMode = null
        page = ManagementPage.MAIN
        selectModule(null)
        regionTarget = null
        inPlaceExpanded = false
    }

    fun toggleMode(cursorEmpty: Boolean, nativeGestureActive: Boolean, waiting: Boolean = false): Boolean {
        if (protection?.enabled == false) return false
        if (tool != UiEditTool.MODULE && (!cursorEmpty || nativeGestureActive || waiting || !editAllowed())) return false
        val leavingProtection = tool == UiEditTool.PROTECTION
        cancelInput()
        if (tool == UiEditTool.MODULE) {
            layout.setMode(LayoutMode.USE)
        } else layout.setMode(LayoutMode.EDIT)
        protectionEntryMode = null
        if (leavingProtection) page = ManagementPage.MAIN
        selectModule(null)
        regionTarget = null
        inPlaceExpanded = false
        return true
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
        if (captureOwner == CaptureOwner.MODULE && (layout.layoutRevision != capturedLayoutRevision || !layout.hasInputConsumption || !modulesEditable)) cancelInput()
        val invalidProtection = page == ManagementPage.PROTECTION &&
            (protection?.enabled != true || !protection.writable || layout.mode != LayoutMode.EDIT)
        if (invalidProtection || protection?.enabled == false && layout.mode != LayoutMode.USE) {
            endEditing()
            return true
        }
        var invalidated = false
        moduleTarget?.let { id ->
            if (moduleTargetRevision != layout.layoutRevision) {
                if (liveModuleIdentity(id) !== moduleTargetIdentity) {
                    cancelInput()
                    selectModule(null)
                    inPlaceExpanded = false
                    invalidated = true
                } else moduleTargetRevision = layout.layoutRevision
            }
        }
        if (moduleTarget != null && (!modulesEditable || selectedModule == null)) {
            cancelInput()
            selectModule(null)
            inPlaceExpanded = false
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
        protectionEntryMode = null
        page = ManagementPage.MAIN
        selectModule(null)
        regionTarget = null
        inPlaceExpanded = false
    }

    fun syncGeometry(width: Int, height: Int) {
        require(width >= 0 && height >= 0)
        if (viewportWidth != width || viewportHeight != height) {
            cancelInput()
            viewportWidth = width
            viewportHeight = height
        }
    }

    /** UI lifetime only; the native host keeps its original access/Owner/epoch close path. */
    fun close() { endEditing(); visible = false }

    fun awaitingRelease(button: Int): Boolean = button in cancelledReleases

    fun capture(button: Int) {
        capturedButton = button
        captureOwner = CaptureOwner.PANEL
        capturedLayoutRevision = layout.layoutRevision
    }

    /** Right presses on any control cell use ordinary module target capture. Compact left
     * presses additionally defer their native action until a click is distinguished from drag. */
    fun beginControlPress(geometry: ControlModuleGeometry, x: Double, y: Double, button: Int, click: () -> Unit): Boolean {
        validate()
        if (!modulesEditable || button !in 0..1 || button == 0 && !geometry.compact) return false
        if (capturedButton != null || awaitingRelease(button)) return true
        if (layout.visibleModuleViews.none { it.type == ModuleType.INVENTORY_CONTROLS && it.displayBounds == geometry.bounds } ||
            geometry.buttons.indices.none { geometry.visibleButton(it).contains(x, y) }) return false
        if (!mouseClicked(x, y, button)) return false
        if (button == 0) controlPress = ControlPress(x, y, click)
        return true
    }

    fun mouseClicked(x: Double, y: Double, button: Int): Boolean {
        validate()
        if (capturedButton != null || button in cancelledReleases) return true
        if (protectionEditable) {
            capture(button)
            captureOwner = CaptureOwner.PROTECTION
            val target = protectionOverlays.asReversed().firstOrNull { it.bounds.contains(x, y) }
            if (target != null) {
                targetPress = if (button == 0) TargetPress(x, y, regionTarget == target.id, inPlaceExpanded) else null
                regionTarget = target.id
                if (button == 0) {
                    val rect = requireNotNull(selectedRegion?.relativeBounds)
                    protectionDrag = ProtectionDrag(target.id, rect, x, y, protection!!.geometryRevision, rect)
                }
            }
            return true // Native GUI is isolated even in blank space or a non-primary press.
        }
        if (!modulesEditable) return false
        if (!layout.mouseClicked(x, y, button)) {
            capture(button) // Editing blank space still owns the matching release after exit.
            return true
        }
        val id = layout.visibleModuleViews.asReversed().firstOrNull { it.displayBounds?.contains(x, y) == true }?.instanceId
        targetPress = if (button in 0..1 && id != null) TargetPress(x, y, moduleTarget == id, inPlaceExpanded, id) else null
        capture(button)
        captureOwner = CaptureOwner.MODULE
        return true
    }

    fun mouseDragged(x: Double, y: Double, button: Int): Boolean {
        validate()
        if (capturedButton == button && (!x.isFinite() || !y.isFinite())) cancelInput()
        if (button in cancelledReleases) return true
        if (capturedButton == null) return false
        if (capturedButton != button) return true
        controlPress?.let {
            if (!it.draggedTo(x, y)) return true
            controlPress = null
            targetPress?.dragged = true
        }
        val press = targetPress
        if (press != null && !press.dragged) {
            if (!press.crosses(x, y)) return true
            press.dragged = true
        }
        if (button == 0 && press?.dragged == true) press.moduleId?.let(::selectModule)
        when (captureOwner) {
            CaptureOwner.MODULE -> layout.mouseDragged(x, y, button)
            CaptureOwner.PROTECTION -> updatePreview(x, y)
            else -> Unit
        }
        return true
    }

    fun mouseReleased(x: Double, y: Double, button: Int): Boolean {
        validate()
        if (capturedButton == button && (!x.isFinite() || !y.isFinite())) cancelInput()
        if (cancelledReleases.remove(button)) return true
        if (capturedButton == null) return false
        if (capturedButton != button) return true
        val control = controlPress
        val click = control?.takeUnless { it.draggedTo(x, y) }?.click
        val press = targetPress
        if (press != null && press.crosses(x, y)) press.dragged = true
        if (control?.draggedTo(x, y) == true) press?.dragged = true
        targetPress = null
        controlPress = null
        val owner = captureOwner
        // Saving can synchronously rebuild native geometry. This release already arrived;
        // reentrant cancellation must not leave it fenced as a future release.
        capturedButton = null
        captureOwner = null
        if (click != null) {
            layout.cancelInput()
            click()
            return true
        }
        if (press != null && !press.dragged) {
            layout.cancelInput()
            protectionDrag = null
            press.moduleId?.let(::selectModule)
            inPlaceExpanded = !press.same || !press.expanded
            return true
        }
        if (press != null) inPlaceExpanded = press.expanded
        if (button == 0 && press?.dragged == true) press.moduleId?.let(::selectModule)
        when (owner) {
            CaptureOwner.MODULE -> {
                val id = moduleTarget
                if (id != null) {
                    val before = layout.layoutRevision
                    val saved = layout.commitEdit({ if (layout.layoutRevision == before) true else saveLayoutEdit(id) }) {
                        layout.mouseReleased(x, y, button)
                    }
                    editFailure = !saved
                    layout.cancelInput() // Rollback restores the pre-release capture as well.
                } else layout.cancelInput()
            }
            CaptureOwner.PROTECTION -> {
                updatePreview(x, y)
                val drag = protectionDrag
                protectionDrag = null
                if (drag != null && drag.preview != drag.start) saveRegion(drag.id, drag.preview)
            }
            else -> Unit
        }
        return true
    }

    private fun updatePreview(x: Double, y: Double) {
        if (!x.isFinite() || !y.isFinite()) return
        protectionDrag?.let { it.preview = it.start.translated(round(x - it.x), round(y - it.y)) }
    }

    fun cancelInput() {
        inputRevision++
        capturedButton?.let(cancelledReleases::add)
        capturedButton = null
        captureOwner = null
        protectionDrag = null
        controlPress = null
        targetPress = null
        layout.cancelInput()
    }

    fun release(button: Int): Boolean {
        if (cancelledReleases.remove(button)) return true
        val captured = capturedButton ?: return false
        if (captured == button) {
            if (controlPress != null) layout.cancelInput()
            controlPress = null
            capturedButton = null
            captureOwner = null
        }
        return true
    }
}

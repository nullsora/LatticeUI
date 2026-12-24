package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.client.ClientSlotDecorationHost

import com.nullsora.latticeui.client.actions.carried.ClientBankMirror

import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlot

import net.minecraft.client.Minecraft
import com.nullsora.latticeui.client.diagnostics.UiMeasurementDimensions
import com.nullsora.latticeui.client.diagnostics.UiMeasurementPhase
import com.nullsora.latticeui.client.diagnostics.UiMeasurementStage
import com.nullsora.latticeui.client.diagnostics.UiMeasurementToggle
import com.nullsora.latticeui.client.diagnostics.UiPerformanceMeasurement
import com.nullsora.latticeui.client.diagnostics.UiPerformanceRecording
import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.client.interaction.NativePointerPress
import com.nullsora.latticeui.client.rendering.CarriedTabRenderer
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import com.nullsora.latticeui.client.session.VanillaInventoryNavigation
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction
import com.nullsora.latticeui.client.actions.carried.RestoredCarriedViews
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction.OpenRequest
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.resetLayout

import com.nullsora.latticeui.api.ModuleRegistries
import com.nullsora.latticeui.api.client.ClientModules
import com.nullsora.latticeui.api.client.ClientHostGeometry
import com.nullsora.latticeui.api.client.ClientNativeTextFocus
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryHoverPart
import com.nullsora.latticeui.client.interaction.ClientModuleHostContent
import com.nullsora.latticeui.client.extensions.ClientModuleContent
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.extensions.ModuleInventoryHoverHost
import com.nullsora.latticeui.client.rendering.extensions.GuiModuleRenderTarget

import com.nullsora.latticeui.client.ClientModuleDefaults
import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState
import com.nullsora.latticeui.client.interaction.CarriedContainerKeyMappings
import com.nullsora.latticeui.client.actions.carried.CarriedHostView
import com.nullsora.latticeui.client.actions.ClientHostInteraction
import com.nullsora.latticeui.client.actions.carried.PreparedCarriedView
import com.nullsora.latticeui.client.interaction.carriedGrantFailureKey
import com.nullsora.latticeui.client.session.scope.clientLayoutScope
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.rendering.WindowComposition
import com.nullsora.latticeui.client.rendering.InventorySlotDisplay
import com.nullsora.latticeui.client.rendering.LatticeModuleRenderer
import com.nullsora.latticeui.client.rendering.ModuleDrawingPlan
import com.nullsora.latticeui.client.rendering.ModuleDrawingPlanCache
import com.nullsora.latticeui.client.rendering.ModuleTitlePresentation
import com.nullsora.latticeui.client.rendering.NativeUiPath
import com.nullsora.latticeui.client.rendering.SharedOverlayRenderFrame
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import com.nullsora.latticeui.client.rendering.UiTooltipQueue
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.logging.LogUtils
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.menu.NativeMenuAccess as CarriedContainerAccess
import com.nullsora.latticeui.shared.carried.CarriedKind
import java.nio.file.Path
import net.minecraft.Util
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.Connection
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.ItemStack
import com.nullsora.latticeui.client.actions.ClientActionTransport
import java.util.UUID
import org.lwjgl.glfw.GLFW
import kotlin.math.floor
import java.util.function.BooleanSupplier

/** Survival inventory host with the original InventoryMenu and native menu close path. */
class LatticeInventoryScreen(player: Player) : AbstractContainerScreen<InventoryMenu>(
    player.inventoryMenu, player.inventory, Component.translatable("container.crafting"),
), ClientSlotDecorationHost {
    private lateinit var session: LayoutSession
    private val moduleDefinitions = ModuleRegistries.snapshot()
    private val moduleFactories = ClientModules.snapshot()
    private var moduleContent: ClientModuleHostContent? = null
    private var areaPublisher: HostAreaPublication? = null
    internal val retiredNativeHost: Boolean get() = removedOnce || closeRequested
    private var store: LayoutStore? = null
    private var missingScope = false
    private var removedOnce = false
    private var closeRequested = false
    private var lifecycleRevoked = false
    private var layoutScope: LayoutScope? = null
    private var openedConnection: Connection? = null
    private var openedWorld: ClientLevel? = null
    private val openedPlayer = player
    private var openedPlayerId: UUID? = null
    private val nativePointer = NativePointerPress()
    private class NativeFallback(val x: Double, val y: Double, val button: Int, val slot: Slot?)
    private var nativeFallback: NativeFallback? = null
    private val inventoryDragButton: Int? get() = nativePointer.button
    private var overlayCapturedButton: Int? = null
    private var renderingSlots = false
    private val decorations = mutableMapOf<Slot, MutableList<Runnable>>()
    private var stockSurfaceVisible = false
    private val renderFrame = SharedOverlayRenderFrame()
    private val tooltips = UiTooltipQueue()
    private val carriedTabs: CarriedTabControls get() = tabHost.controls
    private var nativeShapeValid = true
    private var renderPartialTick = 0f
    private var carriedContainerNotice: Component? = null
    private var carriedContainerNoticeUntil = 0L
    private var pendingCarriedContainerOpen: OpenRequest? = null
    private var pendingSavedRestore = 0L
    private var savedRestoreQueried = false
    private val carriedInputBlocked: Boolean get() = NativeScreenLifecycle.blocksInput(this) || closeRequested || removedOnce || !nativeShapeValid || !stockSurfaceVisible || !savedRestoreQueried || pendingCarriedContainerOpen != null || pendingSavedRestore != 0L ||
        CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose || CarriedContainerClientState.awaitingRestore ||
        CarriedContainerClientState.awaitingRestoreCancellation(layoutScope, openedPlayer.uuid, LayoutKind.BACKPACK) || interactions.waitingStock
    private val pageGroups by lazy { CarriedContainerTabs(session) }
    private val interactions: ClientHostInteraction = ClientHostInteraction(menu, openedPlayer, { mayAcceptCarriedContainerState() }, ::cancelNativeGesture,
        collectionScope = { tabHost.collectionTokens() },
        materialScope = { tabHost.recipeMaterialTokens() },
        dynamicScope = { moduleContent?.runtime?.inventoryCollectionScope().orEmpty() },
        maySynchronizeInventory = { !carriedTabBusy() },
        inventoryChanged = { moduleContent?.runtime?.inventoryChanged() },
        carriedStockChanged = ::reconcileCarriedStock) {
        showCarriedContainerNotice(if (it == 8) "screen.latticeui.shared.special_click_policy" else "screen.latticeui.carried_container.unavailable")
    }
    internal val carriedView: CarriedHostView = object : CarriedHostView {
        override fun maySubmitCommand() = session.mode == LayoutMode.USE && !carriedInputBlocked && !panel.paletteOpen && !taskbar.modal &&
            !nativeGestureActive() && !tabHost.pageSurface.hasCapture &&
            !carriedTabs.hasPointerCapture && carriedTabs.popupBounds == null
        override fun recipeMaterialTokens() = tabHost.recipeMaterialTokens()
        override val recipeLayout get() = session
        override fun recipeTargetVisible(moduleType: String) =
            session.visibleModuleViews.any { it.type.definition.id == moduleType && it.displayBounds != null }
        override val layoutScope get() = this@LatticeInventoryScreen.layoutScope
        override val screen get() = this@LatticeInventoryScreen
        override val interactions get() = this@LatticeInventoryScreen.interactions
        override fun mayAccept(requestId: Long, restoring: Boolean) = if (restoring) mayAcceptSavedRestore(requestId) else mayAcceptCarriedContainerState(requestId)
        override fun prepareOpen(grant: CarriedAccessModel.State) = prepareCarriedGrant(grant)
        override fun prepareRestore(grants: List<CarriedAccessModel.State>) =
            carriedPresentation.prepareRestore(grants, ::sourceStack, ::mayAcceptCarriedContainerState)
        override fun reject(requestId: Long) = rejectCarriedContainerRequest(requestId)
        override fun denied(grant: CarriedAccessModel.State) {
            rejectCarriedContainerRequest(grant.requestId)
            if (grant.status != 0) showCarriedContainerNotice(carriedGrantFailureKey(grant))
        }
        override fun preferredOpenFailed(grant: CarriedAccessModel.State) {
            denied(grant)
            if (grant.status == 0) warningKey()?.let(::showCarriedContainerNotice)
            carriedDisplaysChanged()
        }
        override fun resolvedOpen(grant: CarriedAccessModel.State) {
            rejectCarriedContainerRequest(grant.requestId)
            editPersistence.rememberOpen(grant)
            carriedDisplaysChanged()
        }
        override fun resolvedRestore(restored: RestoredCarriedViews) = finishSavedRestore(restored)
        override fun invalidated(grant: CarriedAccessModel.State) { acceptCarriedContainerState(grant) }
        override fun lifecycleEnded(lifecycleLoss: Boolean) = revokeForLifecycle()
    }
    private var displayBindingRevision = -1L
    private val performance = UiPerformanceMeasurement()
    private var pointerX = 0.0
    private var pointerY = 0.0
    private var display = InventorySlotDisplay(emptyList())
    private var displayRevision = -1L
    private var displayMode: LayoutMode? = null
    private var displayHidden = false
    private val drawingPlanCache = ModuleDrawingPlanCache { modules, appearances, protectedRegions ->
        performance.measure(UiMeasurementStage.DRAWING_PLAN_BUILD) { ModuleDrawingPlan.create(modules, appearances, protectedRegions) }
    }
    private val nativeBridge: CarriedScreenAccess by lazy(LazyThreadSafetyMode.NONE) {
        val nativeScreen: AbstractContainerScreen<*> = this
        nativeScreen as CarriedScreenAccess // Implemented on the native base by Mixin.
    }
    private val panelButtons = mutableListOf<Button>()
    private val titles = ModuleTitlePresentation()
    private val editPersistence by lazy { LayoutPresentationPersistence(session, { store }, pageGroups, {
        cancelRestoration()
        endAllCarriedContainers(false, notifyServer = false)
    }, canSavePage = ::validCarriedPage) }
    private val carriedPresentation by lazy { CarriedPresentationTransaction(session, editPersistence, pageGroups) }
    private val panel: ManagementPanel by lazy { ManagementPanel(
        session, ::rebuildInventoryWidgets, ::clearLayoutInput,
        closeScreen = ::onClose, resetLayout = ::resetInventoryLayout,
        exportFileName = { store?.exportPath(session)?.fileName?.toString() },
        listTransferFiles = { store?.listTransferFiles() ?: emptyList() },
        exportLayout = { store?.exportLayout(session) ?: LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
        importLayout = { name ->
            when {
                !mayAcceptCarriedContainerState() || !nativeShapeValid || !stockSurfaceVisible ->
                    LayoutTransferResult.Failed(LayoutTransferFailure.SOURCE_UNAVAILABLE)
                carriedInputBlocked || interactions.busy -> LayoutTransferResult.Failed(LayoutTransferFailure.BUSY)
                !menu.carried.isEmpty -> LayoutTransferResult.Failed(LayoutTransferFailure.CURSOR_NOT_EMPTY)
                inventoryDragButton != null || nativeBridge.`latticeui$sharedGestureActive`() ->
                    LayoutTransferResult.Failed(LayoutTransferFailure.GESTURE_ACTIVE)
                else -> editPersistence.importLayout(name)
            }
        },
        openExportDirectory = ::openExportDirectory,
        endCarriedContainer = { id, remember ->
            endCarriedContainer(id, remember)
            editPersistence.saveAfterCarriedAction() // Revoke first; report a failed save without reviving access.
        },
        protectionEditAllowed = ::canEditLayout,
        saveLayoutEdit = editPersistence::saveTarget,
        moduleAvailability = { moduleContent?.availabilitySnapshot() ?: emptyMap() },
        knownModuleTypes = { moduleDefinitions.types.filter { LayoutKind.BACKPACK in it.allowedKinds } },
        saveModuleAction = editPersistence::saveModuleAction,
        organizeCarriedTabs = { carriedTabs.openAuxiliary(it) },
        carriedPageCount = { pageGroups.group(it)?.pages?.size ?: 0 },
        closeModule = { id ->
            editPersistence.closeModule(id) { endCarriedContainer(it, false) }.also { saved ->
                if (!saved) showCarriedContainerNotice(warningKey() ?: "screen.latticeui.layout.save_failed")
            }
        },
        minimizeAllowed = ::canSwitchWindow,
        minimizeModule = { taskbar.minimize(it) },
        addModule = editPersistence::addModule,
        planModuleAddition = { session.planModuleAddition(it, editPersistence.recentlyClosed(it)) },
        openVanillaInventory = ::openVanillaInventory,
    ) }
    private val pointerRoute by lazy {
        HostPointerRoute(taskbar, panel, tabHost, ::pressTitle, ::pressCarriedTab, ::releaseCarriedControl,
            nativePointer, ::nativeGestureActive) { x, y ->
            taskbar.owns(x, y) || carriedTabs.popupBounds != null || pointerSurface(x, y) != null
        }
    }
    private val taskbar: HostTaskbar by lazy {
        HostTaskbar(session, panel, tabHost, editPersistence, { moduleContent?.runtime }, { true },
            ::canSwitchWindow, { menu.carried.isEmpty }, ::clearLayoutInput, ::rebuildInventoryWidgets,
            { id -> editPersistence.closeModule(id) { endCarriedContainer(it, false) } }, ::showCarriedContainerNotice,
            awaitingCatalog = ::canFocusDuringRestore)
    }
    private val tabHost: CarriedTabHost by lazy {
        CarriedTabHost(session, pageGroups, { editPersistence },
            viewport = { UiRect(0.0, 0.0, width.toDouble(), height.toDouble()) },
            enabled = { !removedOnce && !closeRequested && nativeShapeValid },
            editing = { panel.modulesEditable },
            busy = ::carriedTabBusy,
            inputRevision = { panel.ui.inputRevision },
            valid = ::validCarriedPage,
            pointerOwner = ::pointerSurface,
            focus = { setFocused(it) },
            onHoverWithdrawn = {
                if (nativeGestureActive()) {
                    interactions.cancelNativeCallbacks()
                    cancelNativeGesture()
                }
            },
            onPagePress = {
                moduleContent?.runtime?.blurOrdinary()
                clearNativeWidgetInput()
            },
            close = { endCarriedPage(it, true); editPersistence.saveAfterCarriedAction() },
            selected = {
                cancelNativeGesture() // Retire vanilla double-click history, not the real carried stack.
                refreshDisplay()
            },
            organized = { saved ->
                if (!saved) showCarriedContainerNotice(warningKey() ?: "screen.latticeui.layout.save_failed")
                rebuildInventoryWidgets()
            },
            keyboardAvailable = ::carriedTabKeyboardAvailable,
            title = titles::title,
            canOrganize = ::canEditLayout,
            organizingChanged = ::tabOrganizationChanged,
        )
    }

    private fun validCarriedPage(state: CarriedAccessModel.State): Boolean = mayAcceptCarriedContainerState() &&
        state.containerId == menu.containerId && CarriedContainerClientState.isReadyPage(state) &&
        CarriedPresentationTransaction.validSource(state, ::sourceStack)

    private fun carriedTabBusy(): Boolean = carriedInputBlocked || interactions.busy || nativeGestureActive() ||
        overlayCapturedButton != null || panel.hasPointerCapture || taskbar.modal ||
        panel.popupPointerBounds != null || session.hasInputConsumption || moduleContent?.runtime?.hasPointerGesture == true ||
        tabHost.pageSurface.hasCapture

    private fun reconcileCarriedStock() {
        var reshaped = false
        val projectionChanged = tabHost.pageSurface.reconcile(ClientBankMirror.dynamicSlots(menu), fail = { page, reason ->
            endCarriedPage(page, rememberPosition = false)
            showCarriedContainerNotice(reason.noticeKey)
        }, reshaped = { old, moved -> reshaped = true; editPersistence.rememberReshaped(old, moved) })
        if (projectionChanged) {
            interactions.cancelNativeCallbacks()
            cancelNativeGesture()
        }
        refreshDisplay()
        if (reshaped) rebuildInventoryWidgets()
    }

    private fun releaseCarriedControl(x: Double, y: Double, button: Int): Boolean =
        tabHost.pageSurface.release(x, y, button) { type, usable ->
            interactions.commandPort(type, session.kind, carried = true, maySubmit = usable)
        }

    private fun canEditLayout(): Boolean = canSwitchWindow() && menu.carried.isEmpty

    private fun windowGestureIdle(): Boolean = !nativeGestureActive() && !panel.paletteOpen &&
        overlayCapturedButton == null && !tabHost.pageSurface.hasCapture && moduleContent?.runtime?.hasPointerGesture != true

    private fun canSwitchWindow(): Boolean = mayAcceptCarriedContainerState() && stockSurfaceVisible &&
        !carriedInputBlocked && !interactions.busy && windowGestureIdle()

    private fun canFocusDuringRestore(): Boolean = pendingSavedRestore != 0L && savedRestoreQueried &&
        !NativeScreenLifecycle.blocksInput(this) && nativeShapeValid && stockSurfaceVisible && pendingCarriedContainerOpen == null &&
        windowGestureIdle() && CarriedContainerClientState.awaitingSavedCatalog(carriedView, pendingSavedRestore)

    private fun tabOrganizationChanged(active: Boolean) {
        panel.ui.tabOrganization(active)
        moduleContent?.runtime?.cancelInput()
        clearNativeWidgetInput()
    }

    private fun carriedTabKeyboardAvailable(): Boolean = !panel.modulePanelOpen && focused !is EditBox &&
        moduleContent?.runtime?.hasTextFocus != true && !ClientNativeTextFocus.ownsKeyboard(this)

    private fun pressCarriedTab(x: Double, y: Double, button: Int): Boolean {
        if (panel.popupPointerBounds != null && carriedTabs.popupBounds == null && !carriedTabs.hasPointerCapture) return false
        if (!carriedTabs.press(x, y, button)) return false
        if (!carriedTabBusy()) {
            panel.blurModuleProperties()
            moduleContent?.runtime?.blurOrdinary()
        }
        hoveredSlot = null
        return true
    }

    private fun carriedTabKey(key: Int, scan: Int, mods: Int): Boolean {
        if (!this::session.isInitialized) return false
        if (carriedTabs.keyPressed(key, scan, mods)) return true
        return key == GLFW.GLFW_KEY_TAB && session.mode == LayoutMode.USE && !carriedTabBusy() &&
            !panel.ui.inPlaceVisible && !panel.isOpen && carriedTabs.focusTabs(mods and GLFW.GLFW_MOD_SHIFT != 0)
    }

    private fun openExportDirectory(path: Path): Boolean = try {
        Util.getPlatform().openPath(path)
        true
    } catch (exception: Exception) {
        LogUtils.getLogger().warn("Could not open LatticeUI exports directory", exception)
        false
    }

    /** Also called before native Screen.init/resize, including initialized-screen reuse. */
    fun moduleGeometryChanged() {
        moduleContent?.geometryChanged()
        if (this::session.isInitialized) {
            taskbar.cancel()
            carriedTabs.retire()
        }
    }

    override fun init() {
        if (retiredNativeHost || !NativeScreenLifecycle.mayAttach(this)) return
        NativeUiDiagnostics.attach(this, performance)
        moduleGeometryChanged()
        super.init()
        // Creative's picker replaces the client's active menu. Returning to survival must
        // restore the inventory menu before any clicks are dispatched by MultiPlayerGameMode.
        val player = minecraft!!.player
        if (minecraft!!.gameMode?.hasInfiniteItems() == false &&
            player?.containerMenu is CreativeModeInventoryScreen.ItemPickerMenu
        ) {
            player.containerMenu = player.inventoryMenu
        }
        if (!this::session.isInitialized) {
            val scope = clientLayoutScope(minecraft!!)
            layoutScope = scope
            openedConnection = minecraft!!.connection?.connection
            openedWorld = minecraft!!.level
            openedPlayerId = player?.uuid
            if (CarriedContainerClientState.enterLayoutScope(scope))
                showCarriedContainerNotice("screen.latticeui.carried_container.unavailable")
            if (scope != null) {
                store = LayoutStore(minecraft!!.gameDirectory.toPath().resolve("config/latticeui/layouts"), registry = moduleDefinitions,
                    measurement = performance.layoutMeasurement, defaults = ClientModuleDefaults.snapshot)
                session = store!!.open(scope, LayoutKind.BACKPACK,
                    ClientModuleContent.availableTypes(moduleDefinitions, moduleFactories, LayoutKind.BACKPACK), openedPlayerId)
            } else {
                missingScope = true
                session = LayoutSession(LayoutKind.BACKPACK,
                    ClientModuleContent.availableTypes(moduleDefinitions, moduleFactories, LayoutKind.BACKPACK), performance.layoutMeasurement,
                    ClientModuleDefaults.snapshot)
                savedRestoreQueried = true // No durable display scope: manual opens still work.
            }
        }
        performance.watchSession(session)
        if (!removedOnce && !closeRequested) {
            CarriedContainerClientState.attach(carriedView)
            if (CarriedContainerClientState.awaitingRestoreCancellation(layoutScope, openedPlayer.uuid, LayoutKind.BACKPACK))
                savedRestoreQueried = true
            CarriedContainerClientState.resumeRestoreCancellation(layoutScope, carriedView)
        }
        interactions.cancelNativeCallbacks()
        if (interactions.epoch != 0L) cancelNativeGesture()
        panel.cancelInput()
        session.resize(width, height)
        taskbar.cancel()
        panel.syncGeometry(width, height)
        if (moduleContent == null && !removedOnce && !closeRequested) {
            moduleContent = ClientModuleHostContent(
            session, LayoutKind.BACKPACK, moduleDefinitions, moduleFactories, store,
            { type, lifetime -> CarriedContainerClientState.commandPort(carriedView, type, lifetime) },
            { mayAcceptCarriedContainerState() }, { true }, { !carriedInputBlocked && !interactions.busy },
              ::nativeGestureActive, ::pointerSurface,
              { NativeScreenLifecycle.open(this, it) }, inventoryHost = interactions.moduleInventory,
               cursorHeld = { !menu.carried.isEmpty }, hoverHost = ::inventoryHoverHost,
               keepContentInEdit = { panel.modulesEditable })
            NativeScreenLifecycle.registerInventory(this)
            areaPublisher = HostAreaPublication(com.nullsora.latticeui.client.extensions.geometry.HostGeometryAccess.attach(this, { Minecraft.getInstance().screen }, LayoutKind.BACKPACK) {
                val client = minecraft
                !removedOnce && !closeRequested && client != null && !hasLifecycleLoss() && client.level != null &&
                    client.player?.containerMenu === menu
            }, performance)
        }
        collapseCarriedGroups()
        refreshDisplay()
        rebuildInventoryWidgets()
    }

    /** Fresh normal H binding, never a reused page-parent grant or an inventory activation. */
    internal fun nativePageReturned() {
        NativeScreenLifecycle.qualifyReturn(this, interactions, ::mayAcceptCarriedContainerState)
    }

    private fun refreshDisplay() {
        nativeShapeValid = CarriedContainerAccess.hasNativeShape(menu)
        if (!nativeShapeValid) taskbar.cancel()
        val revision = session.layoutMetrics.calculationCount
        if (displayRevision == revision && displayMode == session.mode && displayHidden == session.windowsHidden &&
            displayBindingRevision == pageGroups.displayRevision) return
        if (displayRevision != -1L) {
            // Access loss can arrive before the matching stock receipt. If the old
            // release was already waiting in the FIFO it will never run its finally.
            if (inventoryDragButton != null || nativeBridge.`latticeui$sharedGestureActive`()) cancelNativeGesture()
            interactions.cancelNativeCallbacks()
        }
        display = InventorySlotDisplay(session.visibleModuleViews, tabHost.firstSlots(CarriedContainerAccess.nativeSlotCount(menu)))
        displayBindingRevision = pageGroups.displayRevision
        displayRevision = revision
        displayMode = session.mode
        displayHidden = session.windowsHidden
        hoveredSlot = null // A moved/hidden slot must not remain the keyboard target.
    }

    override fun containerTick() {
        if (minecraft?.gameMode?.hasInfiniteItems() == true) {
            val player = minecraft!!.player ?: return
            minecraft!!.setScreen(CreativeModeInventoryScreen(
                player, player.connection.enabledFeatures(), minecraft!!.options.operatorItemsTab().get(),
            ))
            return
        }
        if (minecraft?.player?.isSpectator == true) {
            minecraft!!.setScreen(InventoryScreen(openedPlayer))
            return
        }
        super.containerTick()
        val previousPage = panel.page
        panel.syncGeometry(width, height)
        if (previousPage != panel.page) rebuildInventoryWidgets()
        collapseCarriedGroups()
        pageGroups.accesses.forEach { (id, state) ->
            if (!CarriedContainerClientState.ownsPage(state))
                endCarriedPage(id, true, notifyServer = false, preservePresentation = true)
        }
        restoreSavedContainers()
        panel.refreshAddPage()
        if (!session.hasInputConsumption && !panel.hasPointerCapture && !carriedTabs.hasPointerCapture) persistLayout()
    }

    override fun render(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        updateMeasurementPhase()
        try { performance.measure(UiMeasurementStage.HOST_RENDER) { renderHostContent(gui, mouseX, mouseY, partialTick) } }
        finally { if (performance.isRecording) recordInventoryMeasurement() }
    }

    private fun renderHostContent(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        stockSurfaceVisible = true // Actual native frame, not just Screen.Render.Post.
        renderFrame.nativeSurface()
        renderPartialTick = partialTick
        updateModulePointer()
        taskbar.frame(pointerX, pointerY)
        refreshDisplay()
        refreshTitles(pointerX, pointerY, paint = true)
        if (carriedTabs.updateDragHover(pointerX, pointerY)) refreshTitles(pointerX, pointerY)
        renderingSlots = true
        try {
            super.render(gui, mouseX, mouseY, partialTick)
            renderWindows(gui, mouseX, mouseY)
        } finally {
            renderingSlots = false
            decorations.clear()
        }
        if (session.mode == LayoutMode.USE && !carriedInputBlocked && !isOverlayAt(pointerX, pointerY)) renderTooltip(gui, mouseX, mouseY)
    }

    private fun recordInventoryMeasurement() {
        // Only recording scans the visible real slots, once per native render. Cursor is not
        // included in the non-empty inventory stack count or the measured draw interval.
        var visibleSlots = 0
        var nonEmptyStacks = 0
        display.visibleSlotIndices.forEach { index ->
            CarriedContainerAccess.interactionSlot(menu, index)?.let { slot ->
                visibleSlots++
                if (!slot.item.isEmpty) nonEmptyStacks++
            }
        }
        performance.recordInventory(visibleSlots, nonEmptyStacks, if (menu.carried.isEmpty) 0 else 1,
            pageGroups.currentAccesses.size)
    }

    override fun renderBg(gui: GuiGraphics, partialTick: Float, mouseX: Int, mouseY: Int) {
        // The original 176x166 crafting texture does not describe this modular layout.
        LatticeModuleRenderer.renderGridGuide(gui, width, height, taskbar.placementGrid ?:
            if (panel.showGrid) session.editGridGuide(panel.gridReferenceInstanceId) else null)
    }

    // Keep vanilla's real hover/gesture loop and NeoForge foreground event, but defer the actual
    // slot calls until the foreground has contributed all its per-slot decorations.
    override fun renderSlot(gui: GuiGraphics, slot: Slot) = Unit
    override fun renderSlotHighlight(gui: GuiGraphics, slot: Slot, mouseX: Int, mouseY: Int, partialTick: Float) = Unit

    override fun renderLabels(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        hoveredSlot = eventSlotAt(pointerX, pointerY, hoveredSlot)
    }

    private fun renderWindows(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        val windows = session.visibleModuleViews
        val runtime = moduleContent?.runtime
        val target = GuiModuleRenderTarget(gui, titles)
        val raised = runtime?.raisedModule()
        val plan = drawingPlanCache.forLayout(session.layoutMetrics.calculationCount, windows,
            raisedInstance = raised, titleInstance = titles.redrawnTitleOwner, titleJoints = titles.titleJoints)
        val colors = tabHost.shulkerColors()
        val owner = pointerSurface(pointerX, pointerY)
        val rows = carriedTabs.rowsAt(pointerX, pointerY)
        val slots = (menu.slots + externalSlots()).filter { it.isActive && slotRect(it) != null }.groupBy(::slotWindow)
        val sources = menu.carriedSourceViews(openedPlayer, pageGroups.sources, runtime?.inventorySlots().orEmpty()).toSet()
        titles.renderWindows(gui, windows, font, pointerX, pointerY, owner, rows, colors) { view ->
            val id = view.instanceId
            val stock = slots[id].orEmpty()
            LatticeModuleRenderer.renderContent(gui, width, height, plan.forWindow(id), colors)
            moduleContent?.render(target, pointerX, pointerY, renderPartialTick, onlyWindow = id)
            tabHost.pageSurface.render(gui, font, pointerX, pointerY, onlyWindow = id)
            if (view.type == ModuleType.PLAYER_PREVIEW) renderPlayer(gui, view)
            renderWindowSlots(gui, stock, sources, mouseX, mouseY, hover = false)
            runtime?.renderBaseSlotControls(target, pointerX, pointerY, onlyWindow = id)
            titles.render(gui, font, pointerX, pointerY, raised, owner, rows, { colors },
                renderRaisedInventory = {
                    if (raised == id) runtime?.renderInventoryHover(target, ModuleInventoryHoverPart.BACKGROUND, pointerX, pointerY, renderPartialTick)
                    else tabHost.pageSurface.renderHover(gui, pointerX, pointerY)
                    renderWindowSlots(gui, stock, sources, mouseX, mouseY, hover = true)
                    if (raised == id) runtime?.renderInventoryHover(target, ModuleInventoryHoverPart.CONTROLS, pointerX, pointerY, renderPartialTick)
                }, onlyWindow = id)
        }
        if (panel.modulesEditable) {
            LatticeModuleRenderer.renderEditing(gui, width, height, panel.ui.selectedModule)
            CarriedTabRenderer.renderPreview(gui, carriedTabs)
        }
        panel.renderInPlace(gui, font, if (owner == UiSurface.IN_PLACE) mouseX else Int.MIN_VALUE,
            if (owner == UiSurface.IN_PLACE) mouseY else Int.MIN_VALUE, renderPartialTick)
        panel.render(gui, font, if (owner == UiSurface.MANAGEMENT) mouseX else Int.MIN_VALUE,
            if (owner == UiSurface.MANAGEMENT) mouseY else Int.MIN_VALUE, renderPartialTick)
        WindowComposition.banners(gui, font, width, height, performance.isRecording,
            carriedContainerNotice?.takeIf { Util.getMillis() < carriedContainerNoticeUntil }, warningKey())
        taskbar.render(gui, font, pointerX, pointerY)
        panel.renderPopup(gui, if (owner == UiSurface.POPUP) mouseX else Int.MIN_VALUE,
            if (owner == UiSurface.POPUP) mouseY else Int.MIN_VALUE, renderPartialTick)
        if (!panel.paletteOpen) CarriedTabRenderer.renderPopup(gui, font, carriedTabs, pointerX, pointerY)
        if (isWarningAt(pointerX, pointerY)) setTooltipForNextRenderPass(emptyList())
        gui.flush()
        renderFrame.paintOverlay()
    }

    private fun renderPlayer(gui: GuiGraphics, view: ModuleView) {
        val bounds = view.contentBounds ?: return
        val player = minecraft?.player ?: return
        // Preserve half-pixel layout origins; vanilla's integer scissor is inset from the frame.
        val baseX = floor(bounds.left).toInt()
        val baseY = floor(bounds.top).toInt()
        val fractionX = (bounds.left - baseX).toFloat()
        val fractionY = (bounds.top - baseY).toFloat()
        UiLayers.render(gui, UiSurface.AVATAR, NativeUiPath.AVATAR) {
            gui.pose().translate(fractionX, fractionY, 0f)
            InventoryScreen.renderEntityInInventoryFollowsMouse(gui,
                baseX + 2, baseY + 2, baseX + bounds.width.toInt() - 2, baseY + bounds.height.toInt() - 2,
                30, 0.0625f, pointerX.toFloat() - fractionX, pointerY.toFloat() - fractionY, player)
        }
    }

    private fun renderWindowSlots(gui: GuiGraphics, stock: List<Slot>, sources: Set<Slot>, mouseX: Int, mouseY: Int, hover: Boolean) {
        if (!nativeShapeValid) return
        for (slot in stock) {
            if (!slot.isActive || isHoverSlot(slot) != hover) continue
            val rect = slotRect(slot) ?: continue
            if (slot in sources) {
                UiLayers.render(gui, if (hover) UiSurface.MODULE_HOVER else UiSurface.MODULE, NativeUiPath.NONE) {
                    WindowComposition.source(gui, rect)
                }
            }
            val pose = gui.pose()
            pose.pushPose()
            try {
                pose.translate((rect.left - slot.x).toFloat(), (rect.top - slot.y).toFloat(), 0f)
                UiLayers.render(gui, if (hover) UiSurface.HOVER_SLOT else UiSurface.SLOT, NativeUiPath.SLOT) {
                    super.renderSlot(gui, slot)
                }
                if (hoveredSlot === slot && latticeuiSlotHit(slot, pointerX, pointerY)) {
                    UiLayers.render(gui, if (hover) UiSurface.HOVER_SLOT_HIGHLIGHT else UiSurface.SLOT_HIGHLIGHT, NativeUiPath.NONE) {
                        super.renderSlotHighlight(gui, slot, mouseX, mouseY, renderPartialTick)
                    }
                }
                decorations[slot]?.forEach { UiLayers.render(gui, UiSurface.MODULE_LABEL, NativeUiPath.NONE, it) }
            } finally { pose.popPose() }
        }
    }

    override fun renderSlotDecoration(gui: GuiGraphics, slot: Slot, draw: Runnable) {
        if (!renderingSlots || !nativeShapeValid || retiredNativeHost || !slot.isActive ||
            menu.slots.getOrNull(slot.index) !== slot) return
        if (slotRect(slot) != null) decorations.getOrPut(slot) { mutableListOf() }.add(draw)
    }

    /** Called only by the scoped slot-hover mixin for this particular screen. */
    fun latticeuiSlotHit(slot: Slot, mouseX: Double, mouseY: Double): Boolean {
        if (!this::session.isInitialized || carriedInputBlocked || session.mode != LayoutMode.USE) return false
        val actualX = if (renderingSlots) pointerX else mouseX
        val actualY = if (renderingSlots) pointerY else mouseY
        if (slot is ClientDynamicSlot) {
            if (slotRect(slot)?.contains(actualX, actualY) != true) return false
            if (hoverOwnsPointer(actualX, actualY)) return hoverSlotAt(actualX, actualY) === slot
            if (isHoverSlot(slot) || slotWindow(slot) != session.windowAt(actualX, actualY)?.instanceId) return false
        } else if (!display.hits(slot.index, actualX, actualY, session.windowAt(actualX, actualY)?.instanceId)) return false
        return pointerSurface(actualX, actualY) == UiSurface.MODULE && !isOverlayAt(actualX, actualY)
    }

    private fun slotWindow(slot: Slot): String? = if (slot is ClientDynamicSlot)
        tabHost.pageSurface.windowOf(slot) ?: session.visibleModuleViews.firstOrNull { it.type.definition.id == slot.target.moduleType }?.instanceId
    else display.owner(slot.index)

    private fun slotRect(slot: Slot): UiRect? = if (slot is ClientDynamicSlot) tabHost.pageSurface.rect(slot) ?: moduleContent?.runtime?.inventoryRect(slot)
        else display.rect(slot.index)

    fun externalSlots(): List<Slot> = CarriedContainerAccess.externalSlots(menu) + tabHost.pageSurface.slots() +
        moduleContent?.runtime?.inventorySlots().orEmpty()
    fun beginScreenFrame() {
        if (performance.isRecording) performance.beginFrame(measurementDimensions(), session.visibleModuleViews.size, session.mode, measurementPhase())
        performance.measure(UiMeasurementStage.SCREEN_PRE) {
            stockSurfaceVisible = false; hoveredSlot = null; renderFrame.begin(false); tooltips.clear()
            moduleContent?.runtime?.beginFrame()
            publishGeometry()
        }
    }
    fun deferNativeCursor(): Boolean = stockSurfaceVisible && !removedOnce && !closeRequested && minecraft?.screen === this
    fun taskbarBlocksTooltip(): Boolean = this::session.isInitialized && !retiredNativeHost &&
        (panel.paletteOpen || taskbar.blocksTooltip(pointerX, pointerY))
    fun cursorFraction(x: Boolean, integerMouse: Int): Float = ((if (x) pointerX else pointerY) - integerMouse).toFloat()
    fun finishUiFrame(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        try {
            performance.measure(UiMeasurementStage.SCREEN_TAIL) {
                if (!deferNativeCursor()) { tooltips.clear(); return }
                titles.queueName(gui, font, tooltips, pointerX, pointerY, mouseX, mouseY) { pointerSurface(pointerX, pointerY) }
                carriedTabs.tooltipAt(pointerX, pointerY)?.let { lines ->
                    tooltips.enqueue(lines, { carriedTabs.tooltipAt(pointerX, pointerY) == lines },
                        Runnable { CarriedTabRenderer.renderTooltip(gui, font, lines, mouseX, mouseY) })
                }
                tabHost.pageSurface.tooltip(pointerX, pointerY)?.let { hint ->
                    tooltips.enqueue(listOf(hint), { tabHost.pageSurface.tooltip(pointerX, pointerY) == hint },
                        Runnable { gui.renderTooltip(font, hint, mouseX, mouseY) })
                }
                if (carriedTabs.popupBounds == null && pointerSurface(pointerX, pointerY) in setOf(UiSurface.IN_PLACE, UiSurface.POPUP)) panel.inPlaceTooltip(pointerX, pointerY)?.let { hint ->
                    tooltips.enqueue(listOf(hint), { carriedTabs.popupBounds == null && pointerSurface(pointerX, pointerY) in setOf(UiSurface.IN_PLACE, UiSurface.POPUP) &&
                        panel.inPlaceTooltip(pointerX, pointerY) == hint }, Runnable { gui.renderTooltip(font, hint, mouseX, mouseY) })
                }
                if (panel.paletteOpen || com.nullsora.latticeui.api.client.recipe.RecipeFillOverlay.blocks(this)) tooltips.clear()
                else if (!taskbar.finishHover(gui, font, tooltips, pointerX, pointerY) && !tooltips.render(gui))
                    moduleContent?.runtime?.renderTooltips()
                if (renderFrame.claimCursor()) nativeBridge.`latticeui$renderUiCursor`(gui, mouseX, mouseY)
            }
        } finally { performance.endFrame() }
    }
    fun queueSlotTooltip(slot: Slot?, render: Runnable) {
        tooltips.enqueue({ slot != null && hoveredSlot === slot && slot.isActive && menu.carried.isEmpty &&
            moduleContent?.runtime?.isSlotControlAt(pointerX, pointerY) != true &&
            latticeuiSlotHit(slot, pointerX, pointerY) }, render)
    }
    fun renderDeferredTooltip(gui: GuiGraphics, lines: List<net.minecraft.util.FormattedCharSequence>, render: Runnable) {
        val owner = pointerSurface(pointerX, pointerY)
        val widgets = when (owner) {
            UiSurface.MANAGEMENT -> panelButtons
            else -> emptyList()
        }
        val ours = widgets.any { it.visible && it.isHovered && it.tooltip?.toCharSequence(minecraft!!) === lines }
        tooltips.enqueue({ pointerSurface(pointerX, pointerY) == owner && owner != UiSurface.BANNER &&
            if (ours) widgets.any { it.visible && it.isHovered && it.tooltip?.toCharSequence(minecraft!!) === lines }
            else owner != UiSurface.MODULE_HOVER && session.mode == LayoutMode.USE && !carriedInputBlocked &&
                !isOverlayAt(pointerX, pointerY) }, render)
    }
    fun externalSlotAt(x: Double, y: Double): Slot? {
        if (carriedInputBlocked || session.mode != LayoutMode.USE) return null
        if (hoverOwnsPointer(x, y)) return hoverSlotAt(x, y)
        val dynamic = tabHost.pageSurface.slotAt(x, y) ?: moduleContent?.runtime?.inventorySlotAt(x, y)
        if (dynamic != null && latticeuiSlotHit(dynamic, x, y)) return dynamic
        val window = session.windowAt(x, y)?.instanceId ?: return null
        val index = display.visibleSlotIndices.firstOrNull { it >= menu.slots.size && display.hits(it, x, y, window) } ?: return null
        return CarriedContainerAccess.interactionSlot(menu, index)?.takeIf { it.isActive && latticeuiSlotHit(it, x, y) }
    }

    fun eventSlotAt(x: Double, y: Double, rendered: Slot?): Slot? {
        if (carriedInputBlocked || session.mode != LayoutMode.USE) return null
        if (hoverOwnsPointer(x, y)) return hoverSlotAt(x, y)
        if (isOverlayAt(x, y)) return null
        val window = session.windowAt(x, y)?.instanceId ?: return null
        // A shortcut may arrive after a stack change but before the next render. A stale real
        // Slot is only a fast path, never authority to address the window underneath.
        return rendered?.takeIf { it.isActive && menu.slots.getOrNull(it.index) === it && latticeuiSlotHit(it, x, y) }
            ?: externalSlotAt(x, y)
            ?: display.activeSlotAt(menu.slots, x, y, window)
    }
    fun eventSlotAtPointer(rendered: Slot?): Slot? {
        updateModulePointer()
        refreshDisplay()
        refreshTitles(pointerX, pointerY)
        return eventSlotAt(pointerX, pointerY, rendered)
    }
    fun nativeInput(input: BooleanSupplier): Boolean = interactions.nativeInput {
        nativeShapeValid = CarriedContainerAccess.hasNativeShape(menu)
        if (carriedInputBlocked || !mayAcceptCarriedContainerState()) true else input.asBoolean
    }
    fun nativePress(button: Int, input: BooleanSupplier): Boolean {
        // Track who owns the release before the press's native callback can be queued.
        if (!carriedInputBlocked && (button == 0 || button == 1)) nativePointer.begin(button)
        return nativeInput { input.asBoolean }
    }
    fun nativeRelease(button: Int, input: BooleanSupplier): Boolean {
        val settle = nativePointer.release(button)
        return nativeInput { try { input.asBoolean } finally { settle() } }
    }
    fun deferTouchscreenRelease(valid: BooleanSupplier, returnSource: Runnable, snapback: java.util.function.Consumer<Boolean>): Boolean =
        interactions.deferTouchscreenRelease({ valid.asBoolean }, { returnSource.run() }, { snapback.accept(it) })
    fun eventTime(): Long? = interactions.eventTime()
    fun eventShift(): Boolean? = interactions.eventShift()
    fun eventControl(): Boolean? = interactions.eventControl()
    fun eventAlt(): Boolean? = interactions.eventAlt()
    fun deferReleaseCursorCheck(): Boolean {
        if (interactions.epoch == 0L) return false
        interactions.afterIntents {
            if (mayAcceptCarriedContainerState()) nativeBridge.`latticeui$sharedReleaseCursorSettled`()
        }
        return true
    }
    private fun cancelNativeGesture() {
        nativePointer.retire()?.let(ClientModuleInputRetirement::retireMousePress)
        nativeBridge.`latticeui$cancelSharedGesture`()
    }

    /** Vanilla snapback uses slot-local integer endpoints; this is its target in GUI-local space. */
    fun latticeuiSnapbackCoordinate(slot: Slot, x: Boolean): Int = slotRect(slot)?.let { rect ->
        kotlin.math.round(if (x) rect.left - leftPos else rect.top - topPos).toInt()
    } ?: if (x) slot.x else slot.y

    fun latticeuiSnapbackFraction(slot: Slot?, x: Boolean): Float {
        val rect = slot?.let(::slotRect) ?: return 0f
        val coordinate = if (x) rect.left - leftPos else rect.top - topPos
        return (coordinate - kotlin.math.round(coordinate)).toFloat()
    }

    override fun hasClickedOutside(mouseX: Double, mouseY: Double, guiLeft: Int, guiTop: Int, mouseButton: Int): Boolean {
        val runtime = moduleContent?.runtime
        return !tabHost.pageSurface.hoverOwnsPointer(mouseX, mouseY) &&
            !titles.extensionTrimContains(tabHost.pageSurface.frameExtension, mouseX, mouseY) &&
            runtime?.hoverFrameContains(mouseX, mouseY) != true && !isOverlayAt(mouseX, mouseY) &&
            !drawingPlanCache.forLayout(session.layoutMetrics.calculationCount, session.visibleModuleViews,
                raisedInstance = runtime?.raisedModule()).containsSurface(mouseX, mouseY, includeDecoration = true)
    }

    private fun bannerBounds(): List<UiRect> = buildList {
        if (performance.isRecording) add(UiRect(4.0, (height - 17).toDouble(), 18.0, 14.0))
        if (Util.getMillis() < carriedContainerNoticeUntil) {
            val top = (height - 38).coerceAtLeast(0)
            add(UiRect(0.0, top.toDouble(), width.toDouble(), 19.0))
        }
        if (warningKey() != null) {
            val top = (height - 19).coerceAtLeast(0)
            add(UiRect(0.0, top.toDouble(), width.toDouble(), (height - top).toDouble()))
        }
    }

    private fun isWarningAt(x: Double, y: Double): Boolean = bannerBounds().any { it.contains(x, y) }

    private fun isOverlayAt(x: Double, y: Double): Boolean {
        if (taskbar.owns(x, y)) return true
        if (hoverOwnsPointer(x, y)) return hoverSlotAt(x, y) == null
        return titleAt(x, y) != null || isWarningAt(x, y) || panel.blocksPointer(x, y) ||
            moduleContent?.let { it.ownsPointer(x, y) && it.runtime.inventorySlotAt(x, y) == null &&
                session.windowAt(x, y)?.let { view -> moduleFactories.find(view.type.definition.id) } != null } == true ||
            carriedTabs.popupBounds != null
    }
    private fun pointerSurface(x: Double, y: Double): UiSurface? {
        if (panel.paletteOpen) return UiSurface.POPUP
        if (taskbar.modal) return UiSurface.TASKBAR
        val windows = session.visibleModuleViews
        val runtime = moduleContent?.runtime
        return UiSurfaceOrder.pointerOwner(x, y, buildList {
            if (windows.isNotEmpty()) {
                session.windowAt(x, y)?.displayBounds?.let { add(UiSurfaceHit(UiSurface.MODULE, it)) }
                runtime?.raisedModule()?.takeIf { WindowComposition.exposed(windows, it, x, y) }
                    ?.let { runtime.hoverSurface()?.let(::add) }
                tabHost.pageSurface.frameExtension?.takeIf { WindowComposition.exposed(windows, it.instanceId, x, y) }
                    ?.let { tabHost.pageSurface.hoverSurface?.let(::add) }
                addAll(titles.hits)
            }
            addAll(taskbar.hits())
            addAll(panel.surfaceHits)
            carriedTabs.popupBounds?.let { add(UiSurfaceHit(UiSurface.POPUP, it)) }
            bannerBounds().forEach { add(UiSurfaceHit(UiSurface.BANNER, it)) }
        })
    }

    fun hoverOwnsPointer(x: Double, y: Double): Boolean = !taskbar.owns(x, y) &&
        (tabHost.pageSurface.hoverOwnsPointer(x, y) || moduleContent?.runtime?.hoverOwnsPointer(x, y) == true)

    private fun isHoverSlot(slot: Slot): Boolean = tabHost.pageSurface.isHoverSlot(slot) || moduleContent?.runtime?.isHoverSlot(slot) == true

    private fun hoverSlotAt(x: Double, y: Double): Slot? = tabHost.pageSurface.hoverSlotAt(x, y) ?: moduleContent?.runtime?.hoverSlotAt(x, y)

    private fun nativeGestureActive(): Boolean = inventoryDragButton != null || nativeBridge.`latticeui$sharedGestureActive`()

    private fun inventoryHoverHost(): ModuleInventoryHoverHost? {
        val pinned = panel.ui.pinnedTitle?.instanceId
        if (!stockSurfaceVisible || !nativeShapeValid || !mayAcceptCarriedContainerState() ||
            NativeScreenLifecycle.blocksInput(this) || overlayCapturedButton != null ||
            carriedTabs.popupBounds != null || carriedTabs.hasPointerCapture ||
            pinned == null && (session.mode != LayoutMode.USE || panel.popupPointerBounds != null || panel.hasPointerCapture)) return null
        updateModulePointer()
        if (taskbar.owns(pointerX, pointerY) || panel.paletteOpen) return null
        return ModuleInventoryHoverHost(UiRect(0.0, 0.0, width.toDouble(), height.toDouble()), emptyList(),
            pointerX, pointerY, nativeGestureActive(), titleBounds = { titles.title(it)?.bounds }, pinnedInstance = pinned)
    }

    private fun updateModulePointer() {
        val client = minecraft ?: return
        val window = client.window
        pointerX = client.mouseHandler.xpos() * window.guiScaledWidth.toDouble() / window.screenWidth.coerceAtLeast(1)
        pointerY = client.mouseHandler.ypos() * window.guiScaledHeight.toDouble() / window.screenHeight.coerceAtLeast(1)
    }

    private fun refreshTitles(x: Double, y: Double, paint: Boolean = false) {
        val runtime = moduleContent?.runtime
        val raised = runtime?.hoverSurface()?.bounds
        // The palette's full-screen input shield is not a painted obstacle: keep titles in the preview.
        val obstacles = (panel.surfaceHits + taskbar.hits()).filterNot { panel.paletteOpen && it.surface == UiSurface.POPUP }
            .map { it.bounds } + listOfNotNull(carriedTabs.popupBounds) + bannerBounds()
        val viewport = UiRect(0.0, 0.0, width.toDouble(), height.toDouble())
        val page = tabHost.pageSurface
        if (paint) page.updateHover(x, y, viewport, obstacles,
            !taskbar.owns(x, y) && raised == null && !panel.hasPointerCapture && carriedTabs.popupBounds == null && !carriedTabs.hasPointerCapture &&
                !NativeScreenLifecycle.blocksInput(this) && overlayCapturedButton == null,
            nativeGestureActive() || runtime?.hasPointerGesture == true) { titles.title(it)?.bounds }
        titles.update(session.visibleModuleViews, viewport, obstacles, x, y,
            canSwitchWindow() && (session.mode == LayoutMode.USE || carriedTabs.draggingTab) &&
                !panel.hasPointerCapture && !taskbar.modal,
            runtime?.raisedModule(), raised, panel.ui.pinnedTitle ?: carriedTabs.pinnedTitle, page.frameExtension)
    }

    private fun titleAt(x: Double, y: Double) = titles.at(x, y, pointerSurface(x, y))

    private fun pressTitle(x: Double, y: Double, button: Int): Boolean {
        if (ClientModuleInputRetirement.keepMouseCapture(overlayCapturedButton, button)) return true
        panel.ui.observePress(button)
        refreshTitles(x, y)
        if (!panel.hasPointerCapture && !panel.modulePanelOpen &&
            (carriedTabs.hasPointerCapture || carriedTabs.popupBounds != null)) return false
        val consumed = if (panel.modulePanelOpen || panel.hasPointerCapture) panel.mouseClicked(x, y, button)
        else {
            // Freeze the exposed title/body before raising anything. In particular a lifted tab
            // strip can lie entirely over another window, whose body must not see this press.
            val surface = pointerSurface(x, y)
            val title = titles.at(x, y, surface)
            val target = title?.instanceId ?: when (surface) {
                UiSurface.MODULE_HOVER -> moduleContent?.runtime?.raisedModule() ?: tabHost.pageSurface.frameExtension?.instanceId
                UiSurface.MODULE -> session.windowAt(x, y)?.instanceId
                else -> null
            }
            if (target != null && session.mode == LayoutMode.USE && !session.hasInputConsumption &&
                panel.popupPointerBounds == null && canSwitchWindow()) session.activateWindow(target)
            title != null && panel.pressTitle(title, x, y, button)
        }
        if (consumed && panel.hasPointerCapture) {
            moduleContent?.runtime?.blurOrdinary()
            clearNativeWidgetInput()
        }
        return consumed
    }
    /** Pre-only adapters never invoke a native fallback; an unclaimed event keeps its original path. */
    fun preModulePress(x: Double, y: Double, button: Int): Boolean {
        updateMeasurementPhase()
        return performance.measure(UiMeasurementStage.INPUT_PRESS) {
            nativeFallback = null
            if (mouseClickedContent(x, y, button)) return@measure true
            nativeFallback = NativeFallback(x, y, button, eventSlotAt(x, y, hoveredSlot))
            false
        }
    }
    fun preModuleRelease(x: Double, y: Double, button: Int): Boolean {
        updateMeasurementPhase()
        return performance.measure(UiMeasurementStage.INPUT_RELEASE) {
            panel.syncGeometry(width, height)
            if (pointerRoute.release(x, y, button) { mouseReleased(x, y, button) }) return@measure true
            moduleContent?.release(x, y, button,
                higherCapture = panel.hasPointerCapture || panel.awaitingRelease(button) || overlayCapturedButton != null || panel.popupPointerBounds != null,
                nativeOwnsRelease = nativePointer.awaitingRelease(button) && !carriedInputBlocked) {
                if (panel.hasPointerCapture || panel.awaitingRelease(button) || overlayCapturedButton != null ||
                    carriedInputBlocked || session.mode == LayoutMode.EDIT) mouseReleased(x, y, button)
                else false
            } == true
        }
    }
    fun preModuleDrag(x: Double, y: Double, button: Int, dx: Double, dy: Double): Boolean {
        updateMeasurementPhase()
        return performance.measure(UiMeasurementStage.INPUT_DRAG) {
            if (pointerRoute.drag(x, y, button) { mouseDragged(x, y, button, dx, dy) }) return@measure true
            moduleContent?.drag(x, y, button, dx, dy) {
                if (panel.hasPointerCapture || carriedInputBlocked || session.mode == LayoutMode.EDIT || overlayCapturedButton != null)
                    mouseDragged(x, y, button, dx, dy) else false
            } == true
        }
    }
    fun preModuleScroll(x: Double, y: Double, sx: Double, sy: Double): Boolean {
        if (panel.paletteOpen) { panel.mouseScrolled(x, y, sy); return true }
        if (taskbar.scroll(x, y, sy)) return true
        panel.syncGeometry(width, height)
        refreshTitles(x, y)
        if (!panel.modulePanelOpen && tabHost.pageSurface.wheel(x, y, sy)) return true
        return moduleContent?.scroll(x, y, sx, sy) {
            val surface = pointerSurface(x, y)
            if (carriedTabs.popupBounds != null || carriedTabs.ownsRow(x, y) ||
                panel.popupPointerBounds != null || surface != null && surface != UiSurface.MODULE &&
                    surface != UiSurface.MODULE_HOVER || session.mode == LayoutMode.EDIT)
                mouseScrolled(x, y, sx, sy) else false
        } == true
    }
    fun preModuleKey(key: Int, scan: Int, mods: Int): Boolean {
        if (panel.paletteOpen) { panel.routeKey(key, scan, mods, closeKey = false); return true }
        if (taskbar.key(key, scan)) return true
        updateModulePointer()
        if (ClientModuleInputRetirement.isRetiredKey(key, scan)) return true
        if (key == GLFW.GLFW_KEY_ESCAPE && panel.hasPointerCapture)
            return panel.routeKey(key, scan, mods, closeKey = true)
        refreshTitles(pointerX, pointerY)
        if (carriedTabKey(key, scan, mods)) return true
        val closeKey = key == GLFW.GLFW_KEY_ESCAPE || minecraft!!.options.keyInventory.isActiveAndMatches(InputConstants.getKey(key, scan))
        if (carriedTabs.choosingSource && !closeKey) return true
        if (!closeKey && carriedTabBusy() && routeCarriedSourceKey(key, scan)) return true
        val externalTextFocus = ClientNativeTextFocus.ownsKeyboard(this)
        return moduleContent?.key(key, scan, mods, pointerX, pointerY, closeKey, ::onClose, focused != null,
            externalTextFocus = externalTextFocus) {
            panel.syncGeometry(width, height)
            panel.routeKey(key, scan, mods, closeKey, if (externalTextFocus) null else focused)
        } == true
    }
    fun preModuleCharacter(character: Char, mods: Int): Boolean = if (panel.paletteOpen) {
        panel.charTyped(character, mods)
        true
    } else taskbar.modal || moduleContent?.character(character, mods,
        externalTextFocus = ClientNativeTextFocus.ownsKeyboard(this)) {
        panel.syncGeometry(width, height); carriedTabs.popupBounds != null ||
            panel.charTyped(character, mods) || panel.popupPointerBounds != null || panel.hasPointerCapture
    } == true
    fun preModuleKeyRelease(key: Int, scan: Int, mods: Int): Boolean = panel.releaseKey(key, scan) ||
        carriedTabs.keyReleased(key, scan, mods) ||
        moduleContent?.keyRelease(key, scan, mods, panel.popupPointerBounds != null || panel.hasPointerCapture) == true

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        updateMeasurementPhase()
        return performance.measure(UiMeasurementStage.INPUT_PRESS) {
            // NeoForge's Pre and vanilla fallback are two stages of one physical press. Do not
            // dispatch to controls again, or retarget a press after a synchronous layout change.
            val pre = nativeFallback
            nativeFallback = null
            if (pre != null && pre.x == mouseX && pre.y == mouseY && pre.button == button) {
                if (panel.paletteOpen || carriedInputBlocked || pre.slot !== eventSlotAt(mouseX, mouseY, hoveredSlot)) {
                    ClientModuleInputRetirement.retireMousePress(button)
                    return@measure true
                }
            } else if (mouseClickedContent(mouseX, mouseY, button)) return@measure true
            super.mouseClicked(mouseX, mouseY, button)
        }
    }

    private fun mouseClickedContent(mouseX: Double, mouseY: Double, button: Int): Boolean {
        panel.syncGeometry(width, height)
        refreshDisplay()
        if (pointerRoute.press(mouseX, mouseY, button)) return true
        if (carriedInputBlocked) {
            panel.cancelInput()
            ClientModuleInputRetirement.retireMousePress(button)
            return true
        }
        if (panel.hasPointerCapture || panel.awaitingRelease(button) || overlayCapturedButton != null) return true
        val owner = pointerSurface(mouseX, mouseY)
        // An open finite list owns even its outside dismissal; never activate a covered gear.
        if (panel.popupPointerBounds != null || owner == UiSurface.POPUP || owner == UiSurface.IN_PLACE || owner == UiSurface.MANAGEMENT) {
            panel.mouseClicked(mouseX, mouseY, button)
            clearNativeWidgetInput()
            return true
        }
        if (owner == UiSurface.BANNER || titleAt(mouseX, mouseY) != null) {
            overlayCapturedButton = button
            hoveredSlot = null
            return true
        }
        if (panel.mouseClicked(mouseX, mouseY, button)) {
            clearNativeWidgetInput()
            return true
        }
        val nativeWindow = owner == UiSurface.MODULE && session.windowAt(mouseX, mouseY)?.let {
            moduleFactories.find(it.type.definition.id) == null
        } == true
        if (nativeWindow && !interactions.busy && moduleContent?.runtime?.hasPointerGesture != true) {
            // Do not ask a covered extension to handle a native slot in front of it.
            moduleContent?.runtime?.blurOrdinary()
        } else if (moduleContent?.press(mouseX, mouseY, button) { false } == true) {
            clearNativeWidgetInput()
            return true
        }
        if (session.mode == LayoutMode.EDIT || (owner == UiSurface.MODULE || owner == UiSurface.MODULE_HOVER) &&
            eventSlotAt(mouseX, mouseY, hoveredSlot) == null) {
            // Blank or transparent parts are inside their window, not a new vanilla gesture.
            ClientModuleInputRetirement.retireMousePress(button)
            clearNativeWidgetInput()
            return true
        }
        return false
    }

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double): Boolean {
        updateMeasurementPhase()
        return performance.measure(UiMeasurementStage.INPUT_DRAG) { mouseDraggedContent(mouseX, mouseY, button, dragX, dragY) }
    }

    private fun mouseDraggedContent(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double): Boolean {
        if (ClientModuleInputRetirement.isRetiredMouse(button)) return true
        panel.syncGeometry(width, height)
        if (panel.paletteOpen) return panel.mouseDragged(mouseX, mouseY, button)
        if (taskbar.drag(mouseX, mouseY, button)) return true
        if (tabHost.pageSurface.dragging(button)) return true
        if (!panel.hasPointerCapture && !panel.awaitingRelease(button) && carriedTabs.drag(mouseX, mouseY, button)) return true
        if (carriedInputBlocked) panel.cancelInput()
        if (panel.mouseDragged(mouseX, mouseY, button)) {
            refreshDisplay()
            return true
        }
        if (carriedInputBlocked || session.mode == LayoutMode.EDIT || overlayCapturedButton != null || isOverlayAt(mouseX, mouseY)) return true
        if (interactions.busy) return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
        // Vanilla enrolls its drag preview here, before emitting the batched protocol on release.
        // Cancel before enrollment, so the entire cursor survives and no selected slot is written.
        val ender = pageGroups.accesses.entries.firstOrNull { it.value.kind == CarriedKind.ENDER }
        val target = if (ender != null && isQuickCrafting) {
            eventSlotAt(mouseX, mouseY, null)
        } else null
        if (ender != null && target != null && CarriedLocations.addressOf(openedPlayer, target) == ender.value.source &&
            nativeBridge.`latticeui$sharedMayEnroll`(target)) {
            endCarriedPage(ender.key, true)
            showCarriedContainerNotice("screen.latticeui.ender.redrag")
            return true
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY)
    }

    override fun mouseMoved(mouseX: Double, mouseY: Double) {
        panel.syncGeometry(width, height)
        if (panel.paletteOpen) { hoveredSlot = null; return }
        refreshTitles(mouseX, mouseY)
        hoveredSlot = null // Never retain a slot keyboard target after the pointer enters a widget.
        if (carriedInputBlocked || session.mode == LayoutMode.EDIT || isOverlayAt(mouseX, mouseY)) return
        super.mouseMoved(mouseX, mouseY)
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        updateMeasurementPhase()
        return performance.measure(UiMeasurementStage.INPUT_RELEASE) { mouseReleasedContent(mouseX, mouseY, button) }
    }

    private fun mouseReleasedContent(mouseX: Double, mouseY: Double, button: Int): Boolean {
        panel.syncGeometry(width, height)
        if (ClientModuleInputRetirement.consumeMouseRelease(button)) return true
        if (panel.paletteOpen) return panel.mouseReleased(mouseX, mouseY, button)
        if (taskbar.release(mouseX, mouseY, button)) return true
        if (releaseCarriedControl(mouseX, mouseY, button)) return true
        if (!panel.hasPointerCapture && !panel.awaitingRelease(button) && carriedTabs.release(mouseX, mouseY, button)) return true
        if (carriedInputBlocked) panel.cancelInput()
        // Always dispatch: cancellation clears hasPointerCapture but still owns this release.
        // It must not enter the busy native FIFO fast path or complete/drop native stock.
        refreshTitles(mouseX, mouseY)
        if (panel.mouseReleased(mouseX, mouseY, button, titleAt(mouseX, mouseY))) {
            if (!retiredNativeHost) {
                refreshDisplay()
                clearNativeWidgetInput()
            }
            return true
        }
        if (interactions.busy && !carriedInputBlocked && session.mode == LayoutMode.USE && overlayCapturedButton == null)
            return super.mouseReleased(mouseX, mouseY, button)
        val ender = pageGroups.accesses.entries.firstOrNull { it.value.kind == CarriedKind.ENDER }
        if (ender != null && isQuickCrafting &&
            quickCraftSlots.any { CarriedLocations.addressOf(openedPlayer, it) == ender.value.source }) {
            endCarriedPage(ender.key, true)
            showCarriedContainerNotice("screen.latticeui.ender.redrag")
        }
        if (carriedInputBlocked) {
            if (overlayCapturedButton == button) overlayCapturedButton = null
            if (nativePointer.awaitingRelease(button)) nativePointer.release(button).invoke()
            clearNativeWidgetInput()
            return true
        }
        if (overlayCapturedButton != null) {
            if (overlayCapturedButton == button) overlayCapturedButton = null
            clearNativeWidgetInput()
            return true
        }
        if (session.mode == LayoutMode.EDIT) return true
        if ((nativePointer.awaitingRelease(button) || isQuickCrafting) && isOverlayAt(mouseX, mouseY)) {
            // Finish vanilla QUICK_CRAFT rather than stranding its private drag state. The
            // overlay is an inside, slotless target, not an outside drop.
            return super.mouseReleased(mouseX, mouseY, button)
        }
        if (isOverlayAt(mouseX, mouseY)) {
            clearNativeWidgetInput()
            return true
        }
        return super.mouseReleased(mouseX, mouseY, button)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (panel.paletteOpen) { panel.mouseScrolled(mouseX, mouseY, scrollY); return true }
        if (taskbar.scroll(mouseX, mouseY, scrollY)) return true
        panel.syncGeometry(width, height)
        refreshTitles(mouseX, mouseY)
        if (panel.modulePanelOpen) return panel.mouseScrolled(mouseX, mouseY, scrollY)
        if (tabHost.pageSurface.hoverOwnsPointer(mouseX, mouseY)) return tabHost.pageSurface.wheel(mouseX, mouseY, scrollY)
        if (hoverOwnsPointer(mouseX, mouseY)) return true
        if (carriedTabs.mouseScrolled(mouseX, mouseY, scrollY)) return true
        if (tabHost.pageSurface.wheel(mouseX, mouseY, scrollY)) return true
        if (carriedInputBlocked) return true
        if (panel.popupPointerBounds != null && panel.mouseScrolled(mouseX, mouseY, scrollY)) return true
        if (isWarningAt(mouseX, mouseY)) return true
        if (session.mode == LayoutMode.EDIT && !panel.blocksPointer(mouseX, mouseY)) return true
        if (panel.mouseScrolled(mouseX, mouseY, scrollY)) return true
        return if (isOverlayAt(mouseX, mouseY) || session.hasVisibleModuleAt(mouseX, mouseY)) true
            else super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (panel.paletteOpen) { panel.routeKey(keyCode, scanCode, modifiers, closeKey = false); return true }
        if (taskbar.key(keyCode, scanCode)) return true
        if (ClientModuleInputRetirement.isRetiredKey(keyCode, scanCode)) return true
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && panel.hasPointerCapture)
            return panel.routeKey(keyCode, scanCode, modifiers, closeKey = true)
        if (carriedTabKey(keyCode, scanCode, modifiers)) return true
        val closeKey = keyCode == GLFW.GLFW_KEY_ESCAPE || minecraft!!.options.keyInventory.isActiveAndMatches(InputConstants.getKey(keyCode, scanCode))
        if (carriedTabs.choosingSource && !closeKey) return true
        if (closeKey && (carriedInputBlocked || interactions.busy)) {
            onClose()
            return true
        }
        panel.syncGeometry(width, height)
        val nativeFocus = focused.takeUnless { ClientNativeTextFocus.ownsKeyboard(this) }
        if (panel.routeKey(keyCode, scanCode, modifiers, closeKey, nativeFocus)) return true
        if (closeKey) return super.keyPressed(keyCode, scanCode, modifiers)
        if (performanceKey(keyCode)) return true
        if (routeCarriedSourceKey(keyCode, scanCode)) return true
        if (carriedInputBlocked) return true
        if (session.mode == LayoutMode.EDIT) return true
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    private fun routeCarriedSourceKey(key: Int, scan: Int): Boolean {
        if (session.mode != LayoutMode.USE || !CarriedContainerKeyMappings.matches(key, scan) ||
            !carriedTabKeyboardAvailable()) return false
        if (CarriedContainerKeyMappings.claimPress(key, scan)) {
            if (carriedInputBlocked) showCarriedContainerNotice(if (CarriedContainerClientState.awaitingClose)
                "screen.latticeui.carried_container.closing" else "screen.latticeui.carried_container.pending")
            else toggleCarriedContainerAtPointer()
        }
        return true
    }

    private fun toggleCarriedContainerAtPointer() {
        if (carriedInputBlocked || !mayAcceptCarriedContainerState()) return
        if (interactions.busy) { showCarriedContainerNotice("screen.latticeui.carried_container.pending"); return }
        if (nativeGestureActive() || overlayCapturedButton != null || panel.hasPointerCapture || tabHost.pageSurface.hasCapture ||
            carriedTabs.hasPointerCapture || carriedTabs.popupBounds != null ||
            moduleContent?.runtime?.hasPointerGesture == true) {
            showCarriedContainerNotice("screen.latticeui.carried_container.finish_drag")
            return
        }
        if (CarriedContainerClientState.awaitingClose) { showCarriedContainerNotice("screen.latticeui.carried_container.closing"); return }
        updateModulePointer()
        refreshDisplay()
        refreshTitles(pointerX, pointerY)
        if (carriedInputBlocked || isOverlayAt(pointerX, pointerY)) return
        val slot = externalSlotAt(pointerX, pointerY) ?: if (hoverOwnsPointer(pointerX, pointerY)) null
            else display.activeSlotAt(menu.slots, pointerX, pointerY, session.windowAt(pointerX, pointerY)?.instanceId)
        tabHost.sourceKey(openedPlayer, slot, pointerX, pointerY, ::carriedSourcePickerAvailable,
            ::toggleCarriedSource, ::showCarriedContainerNotice)
    }

    private fun carriedSourcePickerAvailable(): Boolean = mayAcceptCarriedContainerState() &&
        session.mode == LayoutMode.USE && carriedTabKeyboardAvailable() && panel.popupPointerBounds == null

    private fun toggleCarriedSource(address: SourceAddress) {
        if (!carriedSourcePickerAvailable() || carriedTabBusy()) return
        val source = sourceStack(address) ?: return
        val (kind, type, family) = session.carriedSourceCandidate(address, source) ?: return
        pageGroups.pageForSource(address)?.let {
            endCarriedPage(it, true)
            editPersistence.saveAfterCarriedAction()
            return
        }
        if (pendingCarriedContainerOpen != null || CarriedContainerClientState.awaitingOpen) {
            showCarriedContainerNotice("screen.latticeui.carried_container.pending"); return
        }
        if (kind != CarriedKind.EXTENSION && !kind.allowsSource(address)) {
            showCarriedContainerNotice("screen.latticeui.carried_container.illegal_source"); return
        }
        if (kind == CarriedKind.ENDER && pageGroups.accesses.values.any { it.kind == kind }) {
            showCarriedContainerNotice("screen.latticeui.carried_container.already_open"); return
        }
        val placement = session.planCarriedContainerOpen(type = type, preferred = editPersistence.recentlyClosed(type))
        if (placement == null) { showCarriedContainerNotice("screen.latticeui.carried_container.no_room"); return }
        val request = CarriedContainerClientState.nextRequestId()
        if (!CarriedContainerClientState.openRequested(request)) return
        pendingCarriedContainerOpen = OpenRequest(request, address, source.copy(), kind, placement, family)
        CarriedContainerClientState.ownOpen(request, carriedView)
        interactions.inventoryRequest({ host ->
            if (CarriedContainerClientState.hostRequestSent(carriedView, request))
                ClientActionTransport.current.send(CarriedAccessModel.Open(address, request, menu.containerId, interactions.epoch, host))
            else CarriedContainerClientState.hostRequestDenied(carriedView, request)
        }, { CarriedContainerClientState.hostRequestDenied(carriedView, request) })
    }

    /** Receipts may outlive a Screen or arrive before the next tick observes death/menu replacement. */
    internal fun mayAcceptCarriedContainerState(requestId: Long = 0L): Boolean =
        (requestId == 0L || pendingCarriedContainerOpen?.requestId == requestId) &&
            isCurrentCarriedView() && openedPlayer.containerMenu === menu

    private fun isCurrentCarriedView(): Boolean {
        val client = minecraft ?: return false
        val player = client.player ?: return false
        return !closeRequested && !removedOnce && !lifecycleRevoked && client.screen === this && player.isAlive && !player.isRemoved &&
            CarriedContainerClientState.allowsAccessMode(client) &&
            openedConnection === client.connection?.connection && openedWorld === client.level &&
            player === openedPlayer && player.uuid == openedPlayerId &&
            (layoutScope == null || CarriedContainerClientState.matchesRestoreScope(layoutScope))
    }

    private fun restoreSavedContainers() {
        if (NativeScreenLifecycle.blocksInput(this)) return
        if (savedRestoreQueried || !mayAcceptCarriedContainerState() || session.mode != LayoutMode.USE ||
            interactions.busy || pendingCarriedContainerOpen != null || pendingSavedRestore != 0L) return
        if (!CarriedContainerClientState.matchesRestoreScope(layoutScope)) return
        if (CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose ||
            CarriedContainerClientState.awaitingRestoreCancellation(layoutScope, openedPlayer.uuid, LayoutKind.BACKPACK)) return
        val request = CarriedContainerClientState.nextRequestId()
        if (!CarriedContainerClientState.beginSavedRestore(request, carriedView)) return
        savedRestoreQueried = true
        pendingSavedRestore = request
        interactions.inventoryRequest({ host ->
            if (CarriedContainerClientState.hostRequestSent(carriedView, request))
                ClientActionTransport.current.send(CarriedAccessModel.SavedRestore(request, menu.containerId, interactions.epoch, host))
            else CarriedContainerClientState.hostRequestDenied(carriedView, request)
        }, { CarriedContainerClientState.hostRequestDenied(carriedView, request) })
    }

    internal fun mayAcceptSavedRestore(requestId: Long): Boolean =
        pendingSavedRestore == requestId && mayAcceptCarriedContainerState() &&
            CarriedContainerClientState.matchesRestoreScope(layoutScope)

    internal fun rejectCarriedContainerRequest(requestId: Long) {
        if (pendingCarriedContainerOpen?.requestId != requestId && pendingSavedRestore != requestId) return
        if (pendingCarriedContainerOpen?.requestId == requestId) pendingCarriedContainerOpen = null
        if (pendingSavedRestore == requestId) pendingSavedRestore = 0L
        if (pageGroups.accesses.values.none { it.requestId == requestId }) showCarriedContainerNotice("screen.latticeui.carried_container.unavailable")
    }

    private fun finishSavedRestore(restored: RestoredCarriedViews) {
        pendingSavedRestore = 0L
        // An owned authoritative empty/denied catalog prunes stale preferences, not a stale reply.
        editPersistence.finishRestore(restored.grants.map { it.source }.toSet())
        if (restored.noRoom) showCarriedContainerNotice("screen.latticeui.carried_container.no_room")
        carriedDisplaysChanged()
    }

    private fun prepareCarriedGrant(state: CarriedAccessModel.State): PreparedCarriedView? {
        return carriedPresentation.prepareOpen(state, ::sourceStack, { pendingCarriedContainerOpen }, ::mayAcceptCarriedContainerState,
            { showCarriedContainerNotice("screen.latticeui.carried_container.no_room") })
    }

    private fun sourceStack(address: SourceAddress): ItemStack? = CarriedLocations.resolve(openedPlayer, address)?.stack

    /** Called on the client network handler thread's main-thread task; a stale success is explicitly closed. */
    fun acceptCarriedContainerState(state: CarriedAccessModel.State): Boolean {
        if (state.requestId == 0L) {
            val id = CarriedPageId(state.epoch, state.token)
            if (pageGroups.page(id)?.let { it.bankId == state.bankId && it.source == state.source } != true) return false
            // State(0) does not distinguish death from online source failure. Keep non-authoritative
            // display preferences; the next server catalog prunes entries it cannot resume.
            endCarriedPage(id, true, notifyServer = false, preservePresentation = true)
            if (state.status == 7) showCarriedContainerNotice("screen.latticeui.ender.redrag")
            return true
        }
        return false // Open activation belongs exclusively to the authorization coordinator.
    }

    private fun showCarriedContainerNotice(key: String) {
        carriedContainerNotice = Component.translatable(key)
        carriedContainerNoticeUntil = Util.getMillis() + 3000L
    }

    private fun endAllCarriedContainers(rememberPosition: Boolean, notifyServer: Boolean = true) {
        endCarriedPages(pageGroups.accesses.keys, rememberPosition, notifyServer)
        // A late Open cannot activate a module after import/reset/removal. Its receipt is
        // still tracked globally until it arrives and is explicitly closed without Ready.
        pendingCarriedContainerOpen = null
        pendingSavedRestore = 0L
    }

    private fun endCarriedContainer(instanceId: String, rememberPosition: Boolean) {
        endCarriedPages(pageGroups.group(instanceId)?.pages.orEmpty(), rememberPosition)
    }

    private fun endCarriedPage(id: CarriedPageId, rememberPosition: Boolean, notifyServer: Boolean = true,
        preservePresentation: Boolean = false) {
        endCarriedPages(listOf(id), rememberPosition, notifyServer, preservePresentation = preservePresentation)
    }

    private fun endCarriedPages(ids: Iterable<CarriedPageId>, rememberPosition: Boolean, notifyServer: Boolean = true,
        restore: Boolean = false, preservePresentation: Boolean = false) {
        if (carriedPresentation.retire(ids, rememberPosition, preservePresentation) { grant, hasDisplay ->
                revokePage(grant, notifyServer, restore && hasDisplay)
            }) carriedDisplaysChanged()
    }

    private fun collapseCarriedGroups() {
        if (carriedPresentation.collapse { grant, hasDisplay -> revokePage(grant, true, hasDisplay) })
            carriedDisplaysChanged()
    }

    private fun revokePage(grant: CarriedAccessModel.State, notifyServer: Boolean, restore: Boolean): Boolean =
        CarriedContainerClientState.retirePage(grant, notifyServer,
            restore && CarriedPresentationTransaction.validSource(grant, ::sourceStack))

    private fun carriedDisplaysChanged() {
        carriedTabs.retire()
        refreshDisplay()
        if (!retiredNativeHost) rebuildInventoryWidgets()
    }

    override fun slotClicked(slot: Slot?, slotId: Int, mouseButton: Int, type: ClickType) {
        if (session.mode == LayoutMode.EDIT || carriedInputBlocked || !mayAcceptCarriedContainerState()) return
        val index = slot?.index ?: slotId
        if (interactions.epoch == 0L) {
            if (!CarriedContainerClientState.maySendVanillaClick || index >= CarriedContainerAccess.nativeSlotCount(menu)) return
            super.slotClicked(slot, slotId, mouseButton, type)
            return
        }
        if (type == ClickType.CLONE) return
        if (type == ClickType.QUICK_CRAFT && AbstractContainerMenu.getQuickcraftHeader(mouseButton) == 1) {
            val address = menu.carriedAddressAt(openedPlayer, index)
            if (address != null && pageGroups.pageForSource(address)?.let(pageGroups::page)?.kind == CarriedKind.SHULKER) {
                // The source is full (a shulker cannot stack); omit it from both drag previews.
                // Sending its stage-1 enrollment would make the server invalidate mid-batch.
                return
            }
        }
        // Managed clicks (including both targets of SWAP) go to the authority FIFO without prediction.
        if (slot is ClientDynamicSlot && slotRect(slot) == null) return
        interactions.submit(slot, index, mouseButton, type)
    }

    override fun charTyped(codePoint: Char, modifiers: Int): Boolean {
        panel.syncGeometry(width, height)
        if (panel.paletteOpen) { panel.charTyped(codePoint, modifiers); return true }
        if (carriedTabs.popupBounds != null) return true
        if (panel.charTyped(codePoint, modifiers)) return true
        return if (carriedInputBlocked || session.mode == LayoutMode.EDIT) true else super.charTyped(codePoint, modifiers)
    }

    override fun keyReleased(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (panel.releaseKey(keyCode, scanCode) || carriedTabs.keyReleased(keyCode, scanCode, modifiers)) return true
        if (performanceKeyReleased(keyCode)) return true
        return if (carriedInputBlocked) true else super.keyReleased(keyCode, scanCode, modifiers)
    }

    /** Diagnostic key routing is independent of module text focus and never performs inventory work. */
    fun performanceKey(keyCode: Int): Boolean {
        if (!UiPerformanceRecording.enabled() || keyCode != GLFW.GLFW_KEY_F8 || !this::session.isInitialized || !diagnosticEligible() || minecraft?.screen !== this || !NativeScreenLifecycle.mayAttach(this)) return false
        if (panel.paletteOpen) return false
        when (NativeUiDiagnostics.toggle(this, performance, measurementDimensions(), session.layoutMetrics, session.visibleModuleViews.size, session.mode)) {
            UiMeasurementToggle.DISABLED -> return false
            UiMeasurementToggle.STARTED -> panel.showNotice(Component.translatable("screen.latticeui.performance.started"))
            UiMeasurementToggle.STOPPED -> panel.showNotice(Component.translatable("screen.latticeui.performance.stopped"))
            UiMeasurementToggle.HELD -> Unit
        }
        updateMeasurementPhase()
        performance.watchSession(session)
        return true
    }

    fun performanceKeyReleased(keyCode: Int): Boolean {
        if (!UiPerformanceRecording.enabled() || keyCode != GLFW.GLFW_KEY_F8) return false
        performance.releaseToggle()
        UiPerformanceRecording.release()
        return true
    }

    private fun measurementPhase() = UiMeasurementPhase.from(session.mode, session.hasInputCapture)
    internal fun preparationRecorder() = performance
    internal fun diagnosticEligible() = !removedOnce && !closeRequested && !retiredNativeHost
    internal fun diagnosticInitialized() = diagnosticEligible() && this::session.isInitialized && moduleContent != null
    private fun updateMeasurementPhase() {
        if (performance.isRecording) performance.setPhase(measurementPhase())
    }

    private fun measurementDimensions(): UiMeasurementDimensions {
        val window = minecraft!!.window
        return UiMeasurementDimensions(width, height, window.screenWidth, window.screenHeight, window.guiScale)
    }

    private fun stopPerformance(reason: String) {
        if (performance.stop(reason, measurementDimensions(), session.layoutMetrics, session.visibleModuleViews.size, session.mode)) {
            panel.showNotice(Component.translatable("screen.latticeui.performance.stopped"))
        }
    }
    internal fun finishDiagnosticRecording(reason: String) {
        if (this::session.isInitialized && performance.isRecording) stopPerformance(reason)
    }

    override fun onClose() {
        if (closeRequested || removedOnce) return
        NativeScreenLifecycle.explicitlyClosed(this)
        val normalClose = mayAcceptCarriedContainerState()
        val lifecycleLoss = hasLifecycleLoss()
        closeRequested = true
        areaPublisher?.close(); areaPublisher = null
        moduleContent?.close(); moduleContent = null
        pendingCarriedContainerOpen = null
        pendingSavedRestore = 0L
        if (this::session.isInitialized) {
            taskbar.cancel()
            session.cancelInput()
            carriedTabs.retireForHostClose()
            panel.close()
            endCarriedPages(pageGroups.accesses.keys, true, notifyServer = !lifecycleLoss,
                restore = normalClose && nativeShapeValid, preservePresentation = lifecycleLoss)
        }
        CarriedContainerClientState.detach(carriedView)
        // AbstractContainerScreen.onClose -> LocalPlayer.closeContainer sends the vanilla Close
        // BEFORE setScreen(null)/removed(). All restore=true revocations must precede that packet.
        super.onClose()
    }

    override fun removed() = retire(nativePage = false)

    internal fun retire(nativePage: Boolean) {
        if (removedOnce) return
        val lifecycleLoss = hasLifecycleLoss()
        val currentView = !lifecycleLoss && isCurrentCarriedView()
        val sameMenu = openedPlayer.containerMenu === menu
        val sameNativeMenu = nativePage && currentView && this::session.isInitialized && sameMenu
        // NeoForge installs the new Menu before removing this Screen. Keep displayed intent
        // on that handoff; the old Menu still loses all grants and cannot accept receipts.
        val mayResume = currentView && nativeShapeValid &&
            (sameMenu || NativeScreenLifecycle.isMenuDestination(this, openedPlayer.containerMenu))
        removedOnce = true
        areaPublisher?.close(); areaPublisher = null
        NativeScreenLifecycle.removed(this)
        moduleContent?.close(); moduleContent = null
        if (this::session.isInitialized) {
            stopPerformance("inventory screen removed")
            taskbar.cancel()
            carriedTabs.retireForHostClose()
            endCarriedPages(pageGroups.accesses.keys, true, notifyServer = !lifecycleLoss,
                restore = mayResume, preservePresentation = lifecycleLoss)
            pendingCarriedContainerOpen = null
            pendingSavedRestore = 0L
            panel.close()
            session.close()
            editPersistence.saveOnExit()
            warningKey()?.let { minecraft?.gui?.setOverlayMessage(Component.translatable(it), false) }
        }
        CarriedContainerClientState.detach(carriedView)
        // A native child does not close the actual Menu. InventoryMenu.removed also clears
        // the client crafting result, so only run it when the vanilla Menu is leaving.
        if (!sameNativeMenu) super.removed()
    }

    private fun persistLayout() {
        if (CarriedContainerClientState.awaitingOpen) return
        val previous = warningKey()
        editPersistence.savePending()
        if (previous != warningKey()) rebuildInventoryWidgets()
    }

    private fun cancelRestoration() {
        if (!CarriedContainerClientState.cancelRestore(layoutScope, carriedView)) return
        pendingSavedRestore = 0L
        pendingCarriedContainerOpen = null
        savedRestoreQueried = true
    }

    private fun hasLifecycleLoss(): Boolean {
        val client = minecraft ?: return true
        val player = client.player
        // Creative can replace this screen before the next lifecycle tick. Do not
        // turn that departure into an explicit Close(false) or erase its displays.
        return lifecycleRevoked || player == null || player !== openedPlayer || !player.isAlive || player.isRemoved ||
            !CarriedContainerClientState.allowsAccessMode(client) ||
            openedConnection !== client.connection?.connection || openedConnection?.isConnected != true || openedWorld !== client.level
    }

    internal fun revokeForLifecycle() {
        areaPublisher?.close(); areaPublisher = null
        moduleContent?.close(); moduleContent = null
        lifecycleRevoked = true
        if (!this::session.isInitialized) return
        taskbar.cancel()
        carriedTabs.retireForHostClose()
        panel.close()
        endCarriedPages(pageGroups.accesses.keys, true, notifyServer = false, preservePresentation = true)
        pendingCarriedContainerOpen = null
        pendingSavedRestore = 0L
    }

    private fun warningKey(): String? = when {
        missingScope -> "screen.latticeui.layout.no_scope"
        else -> store?.warning(session)?.translationKey
    }

    private fun resetInventoryLayout(): Boolean {
        if (carriedInputBlocked || interactions.busy || !menu.carried.isEmpty) return false
        if (isQuickCrafting || inventoryDragButton != null) {
            panel.showNotice(Component.translatable("screen.latticeui.reset.finish_drag"))
            return false
        }
        if (!editPersistence.resetLayout()) {
            panel.showNotice(Component.translatable(warningKey() ?: "screen.latticeui.layout.save_failed"))
            return false
        }
        refreshDisplay()
        return true
    }

    private fun rebuildInventoryWidgets() {
        updateMeasurementPhase()
        performance.measure(UiMeasurementStage.WIDGET_REBUILD) { rebuildInventoryWidgetsContent() }
    }

    private fun rebuildInventoryWidgetsContent() {
        moduleContent?.runtime?.synchronizeVisibility()
        // Property/drag edits have already saved through their single transactional destination.
        // Widget reconstruction must never capture/persist a candidate or retry a failed edit.
        // Rebuild only LatticeUI widgets; the real menu and slots remain untouched.
        refreshDisplay()
        panelButtons.forEach(::removeWidget)
        removeWidget(panel.inPlaceNarration)
        panelButtons.clear()
        taskbar.resize(this)
        val warningInset = if (warningKey() != null) 19 else 0
        panel.rebuild(width, height, warningInset, taskbar.gear) { button ->
            addWidget(button).also(panelButtons::add)
        }
        addWidget(panel.inPlaceNarration)
        if (carriedTabs.narration !in children()) addWidget(carriedTabs.narration)
        publishGeometry()
    }

    private fun openVanillaInventory() {
        if (!VanillaInventoryNavigation.open(this, ::mayLeaveForVanillaInventory))
            showCarriedContainerNotice("screen.latticeui.carried_container.unavailable")
    }

    private fun mayLeaveForVanillaInventory(): Boolean = mayAcceptCarriedContainerState() &&
        !carriedInputBlocked && !interactions.busy && menu.carried.isEmpty &&
        inventoryDragButton == null && !isQuickCrafting && !nativeBridge.`latticeui$sharedGestureActive`() &&
        !session.hasInputConsumption && !panel.hasPointerCapture && !carriedTabs.hasPointerCapture && carriedTabs.popupBounds == null

    private fun publishGeometry() {
        val publisher = areaPublisher ?: return
        if (removedOnce || closeRequested || !this::session.isInitialized) return
        updateMeasurementPhase()
        publisher.publish(width, HostViewport.fullHeight(this), session.visibleModuleViews, panel.externalOccupiedBounds, taskbar.exclusion)
    }

    private fun clearNativeWidgetInput() {
        if (carriedTabs.popupBounds == null) clearFocus()
        setDragging(false)
        hoveredSlot = null
        setTooltipForNextRenderPass(emptyList())
        tooltips.clear()
    }

    private fun clearLayoutInput() {
        moduleContent?.runtime?.cancelInput()
        clearNativeWidgetInput()
    }
}

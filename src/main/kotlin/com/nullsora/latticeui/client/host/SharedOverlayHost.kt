package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.actions.carried.ClientBankMirror

import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlot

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
import com.nullsora.latticeui.client.interaction.NativeRecipeKeyRoute
import com.nullsora.latticeui.client.interaction.NativeRecipeKeys
import com.nullsora.latticeui.client.interaction.sharedOverlayNativeWidgetClick
import com.nullsora.latticeui.client.interaction.sharedOverlayOwnsCloseKey
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction
import com.nullsora.latticeui.client.actions.carried.RestoredCarriedViews
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction.OpenRequest
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.resetLayout

import com.nullsora.latticeui.api.ModuleRegistries
import com.nullsora.latticeui.api.client.ClientModules
import com.nullsora.latticeui.api.client.ClientNativeTextFocus
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryHoverPart
import com.nullsora.latticeui.client.interaction.ClientModuleHostContent
import com.nullsora.latticeui.client.extensions.ClientModuleContent
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.extensions.ModuleInventoryHoverHost
import com.nullsora.latticeui.client.rendering.extensions.GuiModuleRenderTarget

import com.nullsora.latticeui.client.ClientModuleDefaults
import com.nullsora.latticeui.client.session.scope.ClientTransferLayoutScope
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
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.protection.ScreenProtectionKey
import com.nullsora.latticeui.mixin.RecipeBookProtectionAccess
import com.nullsora.latticeui.shared.menu.NativeMenuAccess as CarriedContainerAccess
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.SourceAddress
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.AbstractFurnaceScreen
import net.minecraft.client.gui.screens.inventory.CraftingScreen
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner
import net.minecraft.client.gui.screens.recipebook.RecipeUpdateListener
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import com.nullsora.latticeui.client.actions.ClientActionTransport
import org.lwjgl.glfw.GLFW
import java.util.function.BooleanSupplier
import java.util.function.Supplier
import kotlin.math.round

/** Additional layout only. The exact native Screen/menu still own slots, widgets and the sole cursor. */
class SharedOverlayHost private constructor(val screen: AbstractContainerScreen<*>, exiting: List<SharedOverlayHost> = emptyList()) {
    private val performance = NativeUiDiagnostics.attach(screen, UiPerformanceMeasurement(LayoutKind.SHARED_OVERLAY))
    private val client = Minecraft.getInstance()
    private val player = requireNotNull(client.player)
    private val connection = client.connection?.connection
    private val world = client.level
    val menu = screen.menu
    // Capture the environment once; do not adopt another environment during resize/removal.
    private val scope = clientLayoutScope(client)
    private val moduleDefinitions = ModuleRegistries.snapshot()
    private val moduleFactories = ClientModules.snapshot()
    private val store = scope?.let { LayoutStore(client.gameDirectory.toPath().resolve("config/latticeui/layouts"), registry = moduleDefinitions,
        measurement = performance.layoutMeasurement, defaults = ClientModuleDefaults.snapshot) }
    private val session: LayoutSession = LayoutPresentationPersistence.openAfterExits(exiting.map { it.editPersistence }, store, scope,
        LayoutKind.SHARED_OVERLAY, player.uuid,
        ClientModuleContent.availableTypes(moduleDefinitions, moduleFactories, LayoutKind.SHARED_OVERLAY), performance.layoutMeasurement,
        ClientModuleDefaults.snapshot).also {
            performance.watchSession(it)
            exiting.forEach { it.showExitWarning() }
        }
    private var moduleContent: ClientModuleHostContent? = null
    private var areaPublisher: HostAreaPublication? = null
    private fun attachModuleContent() {
        if (moduleContent != null || disposed) return
        moduleContent = ClientModuleHostContent(session, LayoutKind.SHARED_OVERLAY, moduleDefinitions, moduleFactories, store,
            { type, lifetime -> CarriedContainerClientState.commandPort(carriedView, type, lifetime) },
            ::live, { protection.enabled }, { !inputBlocked() && !interactions.busy },
             ::nativeGestureActive, ::pointerSurface,
             { NativeScreenLifecycle.open(screen, it) }, inventoryHost = interactions.moduleInventory,
               cursorHeld = { !menu.carried.isEmpty }, hoverHost = ::inventoryHoverHost,
               keepContentInEdit = { panel.modulesEditable })
        NativeScreenLifecycle.registerShared(screen) { dispose(!lifecycleLost()) }
        areaPublisher = HostAreaPublication(com.nullsora.latticeui.client.extensions.geometry.HostGeometryAccess.attach(screen,
            { Minecraft.getInstance().screen }, LayoutKind.SHARED_OVERLAY, { protection.enabled }, ::live), performance)
        publishGeometry()
    }
    private fun nativePageInstalled() {
        NativeScreenLifecycle.qualifyReturn(screen, interactions, ::live)
    }
    private val protectionKey = ScreenProtectionKey(screen.javaClass.name, menu.javaClass.name)
    private val protection = HostViewport.openProtection(screen, scope, protectionKey)
    private val drawingPlan = ModuleDrawingPlanCache { modules, appearances, protectedRegions ->
        performance.measure(UiMeasurementStage.DRAWING_PLAN_BUILD) { ModuleDrawingPlan.create(modules, appearances, protectedRegions) }
    }
    private var pending: OpenRequest? = null
    private var savedRestoreQueried = !protection.enabled || CarriedContainerClientState.awaitingRestoreCancellation(scope, player.uuid, LayoutKind.SHARED_OVERLAY)
    private var pendingSavedRestore = 0L
    private val pageGroups = CarriedContainerTabs(session)
    private var display = InventorySlotDisplay(emptyList())
    private var displayRevision = -1L
    private var displayBindingRevision = -1L
    private var displayHidden = false
    private var disposed = false
    private val interactions: ClientHostInteraction = ClientHostInteraction(menu, player, ::live, ::cancelGesture,
        collectionScope = { tabHost.collectionTokens() },
        materialScope = { tabHost.recipeMaterialTokens() },
        dynamicScope = { moduleContent?.runtime?.inventoryCollectionScope().orEmpty() },
        maySynchronizeInventory = { !carriedTabBusy() },
        inventoryChanged = { moduleContent?.runtime?.inventoryChanged() },
        carriedStockChanged = ::reconcileCarriedStock) { status ->
        showNotice(if (status == 8) "screen.latticeui.shared.special_click_policy" else "screen.latticeui.carried_container.unavailable")
    }
    internal val carriedView: CarriedHostView = object : CarriedHostView {
        override fun maySubmitCommand() = session.mode == LayoutMode.USE && !inputBlocked() && !nativeGestureActive() &&
            !panel.paletteOpen && !panel.hasPointerCapture && !taskbar.modal &&
            !tabHost.pageSurface.hasCapture &&
            !carriedTabs.hasPointerCapture && carriedTabs.popupBounds == null
        override val recipeLayout get() = session.takeIf { protection.enabled && live() }
        override fun recipeMaterialTokens() = tabHost.recipeMaterialTokens()
        override fun recipeTargetVisible(moduleType: String) = protection.enabled &&
            session.visibleModuleViews.any { it.type.definition.id == moduleType && it.displayBounds != null }
        override val layoutKind get() = LayoutKind.SHARED_OVERLAY
        override val layoutScope get() = scope
        override val screen get() = this@SharedOverlayHost.screen
        override val interactions get() = this@SharedOverlayHost.interactions
        override fun mayAccept(requestId: Long, restoring: Boolean) = live() &&
            protection.enabled && !cancellationPending() && (if (restoring) pendingSavedRestore == requestId else pending?.requestId == requestId)
        override fun prepareOpen(grant: CarriedAccessModel.State) = prepareState(grant)
        override fun prepareRestore(grants: List<CarriedAccessModel.State>) =
            if (synchronizeGeometry()) carriedPresentation.prepareRestore(grants, ::sourceStack, ::mayPresentCarried) else null
        override fun reject(requestId: Long) = rejectRequest(requestId)
        override fun denied(grant: CarriedAccessModel.State) {
            rejectRequest(grant.requestId)
            if (grant.status != 0) showNotice(carriedGrantFailureKey(grant))
        }
        override fun preferredOpenFailed(grant: CarriedAccessModel.State) {
            denied(grant)
            if (grant.status == 0) warningKey()?.let(::showNotice)
            carriedTabs.retire()
            rebuildWidgets()
        }
        override fun invalidated(grant: CarriedAccessModel.State) = this@SharedOverlayHost.invalidated(grant)
        override fun resolvedOpen(grant: CarriedAccessModel.State) {
            rejectRequest(grant.requestId)
            editPersistence.rememberOpen(grant)
            carriedTabs.retire()
            rebuildWidgets()
        }
        override fun resolvedRestore(restored: RestoredCarriedViews) = finishSavedRestore(restored)
        override fun lifecycleEnded(lifecycleLoss: Boolean) = dispose(notifyServer = !lifecycleLoss)
    }
    private var rendering = false
    private var renderingDeferredSlots = false
    private var renderingOwnTooltip = false
    private val renderFrame = SharedOverlayRenderFrame()
    private var partialTick = 0f
    private var pointerX = 0.0
    private var pointerY = 0.0
    private var notice: Component? = null
    private var noticeUntil = 0L
    private var viewportWidth = -1
    private var viewportHeight = -1
    private var nativeRegions: Map<String, UiRect> = emptyMap()
    private var nativeShapeValid = true
    private var nativeGeometryValid = true
    private var validatedSlotCount = -1
    private val nativePointer = NativePointerPress()
    private var capturedButton: Int? = null
    private val titles = ModuleTitlePresentation()
    private val panelButtons = mutableListOf<Button>()
    private val bridge get() = screen as CarriedScreenAccess
    private val editPersistence = LayoutPresentationPersistence(session, { store }, pageGroups, {
        cancelRestoration()
        endAll(false, notifyServer = false)
    }, canSavePage = ::validCarriedPage)
    private val carriedPresentation = CarriedPresentationTransaction(session, editPersistence, pageGroups)
    private fun sourceStack(address: SourceAddress): ItemStack? = CarriedLocations.resolve(player, address)?.stack
    private val panel: ManagementPanel = ManagementPanel(session, ::rebuildWidgets, ::clearLayoutInput,
        closeScreen = screen::onClose, resetLayout = ::resetLayout,
        exportFileName = { store?.exportPath(session)?.fileName?.toString() },
        listTransferFiles = { store?.listTransferFiles() ?: emptyList() },
        exportLayout = { store?.exportLayout(session) ?: LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
        importLayout = { name ->
            when {
                !live() || !nativeShapeValid || !nativeGeometryValid || !protection.enabled ->
                    LayoutTransferResult.Failed(LayoutTransferFailure.SOURCE_UNAVAILABLE)
                !savedRestoreQueried || inputBlocked() || interactions.busy || cancellationPending() || CarriedContainerClientState.awaitingRestore ->
                    LayoutTransferResult.Failed(LayoutTransferFailure.BUSY)
                !menu.carried.isEmpty -> LayoutTransferResult.Failed(LayoutTransferFailure.CURSOR_NOT_EMPTY)
                nativeGestureActive() -> LayoutTransferResult.Failed(LayoutTransferFailure.GESTURE_ACTIVE)
                else -> editPersistence.importLayout(name)
            }
        },
        openExportDirectory = { path ->
            try { Util.getPlatform().openPath(path); true }
            catch (exception: Exception) { LogUtils.getLogger().warn("Could not open LatticeUI exports directory", exception); false }
        },
        endCarriedContainer = { id, remember ->
            endAccess(id, remember, true)
            editPersistence.saveAfterCarriedAction() // Revoke first; report a failed save without reviving access.
        },
        protection = protection,
        protectionEditAllowed = ::canEditLayout,
        protectionChanged = ::protectionChanged,
        protectionTextHeight = { text, width -> if (width > 0) client.font.split(text, width).size * 9 else 0 },
        saveLayoutEdit = editPersistence::saveTarget,
        moduleAvailability = { moduleContent?.availabilitySnapshot() ?: emptyMap() },
        knownModuleTypes = { moduleDefinitions.types.filter { LayoutKind.SHARED_OVERLAY in it.allowedKinds } },
        saveModuleAction = editPersistence::saveModuleAction,
        organizeCarriedTabs = { carriedTabs.openAuxiliary(it) },
        carriedPageCount = { pageGroups.group(it)?.pages?.size ?: 0 },
        closeModule = { id ->
            editPersistence.closeModule(id) { endAccess(it, false, true) }.also { saved ->
                if (!saved) showNotice(warningKey() ?: "screen.latticeui.layout.save_failed")
            }
        },
        minimizeAllowed = ::canSwitchWindow,
        minimizeModule = { taskbar.minimize(it) },
        addModule = editPersistence::addModule,
        planModuleAddition = { session.planModuleAddition(it, editPersistence.recentlyClosed(it)) },
    )
    private val pointerRoute by lazy {
        HostPointerRoute(taskbar, panel, tabHost, ::pressTitle, ::pressCarriedTab, ::releaseCarriedControl,
            nativePointer, ::nativeGestureActive, ::moduleOwnsPointer)
    }
    private val taskbar: HostTaskbar by lazy {
        HostTaskbar(session, panel, tabHost, editPersistence, { moduleContent?.runtime }, { protection.enabled },
            { !panel.paletteOpen && (canSwitchWindow() || !protection.enabled && !inputBlocked() &&
                !interactions.busy && !nativeGestureActive() && capturedButton == null) },
            { menu.carried.isEmpty }, ::clearLayoutInput, ::rebuildWidgets,
            { id -> editPersistence.closeModule(id) { endAccess(it, false, true) } }, ::showNotice,
            awaitingCatalog = ::canFocusDuringRestore)
    }
    private val tabHost: CarriedTabHost by lazy {
        CarriedTabHost(session, pageGroups, { editPersistence },
            viewport = { UiRect(0.0, 0.0, screen.width.toDouble(), screen.height.toDouble()) },
            enabled = { !disposed && protection.enabled && nativeShapeValid },
            editing = { panel.modulesEditable },
            busy = ::carriedTabBusy,
            retainPressDuringPaint = { renderFrame.awaitingPaint && !carriedInteractionBusy() },
            inputRevision = { panel.ui.inputRevision },
            valid = ::validCarriedPage,
            pointerOwner = ::pointerSurface,
            focus = {
                clearNativeRecipeSearchFocus()
                screen.setFocused(it)
            },
            onHoverWithdrawn = {
                if (nativeGestureActive()) {
                    interactions.cancelNativeCallbacks()
                    cancelGesture()
                }
            },
            onPagePress = {
                moduleContent?.runtime?.blurOrdinary()
                clearNativeRecipeSearchFocus()
                clearNativeFocus()
            },
            close = { endPage(it, true, true); editPersistence.saveAfterCarriedAction() },
            selected = {
                bridge.`latticeui$cancelSharedGesture`()
                refreshDisplay()
            },
            organized = { saved ->
                if (!saved) showNotice(warningKey() ?: "screen.latticeui.layout.save_failed")
                rebuildWidgets()
            },
            keyboardAvailable = ::carriedTabKeyboardAvailable,
            title = titles::title,
            canOrganize = ::canEditLayout,
            organizingChanged = ::tabOrganizationChanged,
        )
    }

    private fun validCarriedPage(state: CarriedAccessModel.State): Boolean = live() && protection.enabled &&
        state.containerId == menu.containerId && CarriedContainerClientState.isReadyPage(state) &&
        CarriedPresentationTransaction.validSource(state, ::sourceStack)

    private fun carriedTabBusy(): Boolean = !renderFrame.stockInputAllowed || carriedInteractionBusy()

    private fun carriedInteractionBusy(): Boolean = inputBlocked() || interactions.busy || nativeGestureActive() || taskbar.modal ||
        !savedRestoreQueried || cancellationPending() || capturedButton != null ||
        panel.hasPointerCapture || panel.popupPointerBounds != null || session.hasInputConsumption ||
        moduleContent?.runtime?.hasPointerGesture == true || tabHost.pageSurface.hasCapture

    private fun reconcileCarriedStock() {
        var reshaped = false
        val projectionChanged = tabHost.pageSurface.reconcile(ClientBankMirror.dynamicSlots(menu), fail = { page, reason ->
            endPage(page, remember = false, notifyServer = true)
            showNotice(reason.noticeKey)
        }, reshaped = { old, moved -> reshaped = true; editPersistence.rememberReshaped(old, moved) })
        if (projectionChanged) {
            interactions.cancelNativeCallbacks()
            cancelGesture()
        }
        refreshDisplay()
        if (reshaped) rebuildWidgets()
    }

    private fun releaseCarriedControl(x: Double, y: Double, button: Int): Boolean =
        tabHost.pageSurface.release(x, y, button) { type, usable ->
            interactions.commandPort(type, session.kind, carried = true, maySubmit = usable)
        }

    private fun canEditLayout(): Boolean = canSwitchWindow() && menu.carried.isEmpty

    private fun windowGestureIdle(): Boolean = !nativeGestureActive() && !panel.paletteOpen &&
        capturedButton == null && !tabHost.pageSurface.hasCapture && moduleContent?.runtime?.hasPointerGesture != true

    private fun canSwitchWindow(): Boolean = protection.enabled && savedRestoreQueried && !inputBlocked() &&
        !interactions.busy && windowGestureIdle()

    private fun canFocusDuringRestore(): Boolean = pendingSavedRestore != 0L && savedRestoreQueried &&
        !NativeScreenLifecycle.blocksInput(screen) && nativeShapeValid && pending == null &&
        windowGestureIdle() && CarriedContainerClientState.awaitingSavedCatalog(carriedView, pendingSavedRestore)

    private fun tabOrganizationChanged(active: Boolean) {
        panel.ui.tabOrganization(active)
        moduleContent?.runtime?.cancelInput()
        clearNativeRecipeSearchFocus()
        clearNativeFocus()
    }

    private fun carriedTabKeyboardAvailable(): Boolean = !panel.modulePanelOpen && screen.focused !is EditBox &&
        !nativeRecipeSearchFocused() && moduleContent?.runtime?.hasTextFocus != true && !ClientNativeTextFocus.ownsKeyboard(screen)

    private fun nativeRecipeSearch(): EditBox? {
        if (!recipeScreen()) return null
        val book = (screen as RecipeUpdateListener).recipeBookComponent.takeIf { it.isVisible } ?: return null
        return (book as? RecipeBookProtectionAccess)?.`latticeui$bookSearch`()?.takeIf { it.visible }
    }

    private fun nativeRecipeSearchFocused() = nativeRecipeSearch()?.isFocused == true
    private fun clearNativeRecipeSearchFocus() { nativeRecipeSearch()?.setFocused(false) }

    private fun pressCarriedTab(x: Double, y: Double, button: Int): Boolean {
        if (panel.popupPointerBounds != null && carriedTabs.popupBounds == null && !carriedTabs.hasPointerCapture) return false
        if (!carriedTabs.press(x, y, button)) return false
        if (!carriedTabBusy()) {
            clearNativeRecipeSearchFocus()
            panel.blurModuleProperties()
            moduleContent?.runtime?.blurOrdinary()
        }
        bridge.`latticeui$clearSharedHover`()
        return true
    }

    private fun carriedTabKey(key: Int, scan: Int, mods: Int): Boolean {
        if (carriedTabs.keyPressed(key, scan, mods)) return true
        return key == GLFW.GLFW_KEY_TAB && session.mode == LayoutMode.USE && !carriedTabBusy() &&
            !panel.ui.inPlaceVisible && !panel.isOpen && carriedTabs.focusTabs(mods and GLFW.GLFW_MOD_SHIFT != 0)
    }
    private val routing = SharedOverlayHostRouting(::routingContext, ::relinquishHost)
    private fun initializeRestoration() {
        if (!protection.enabled) cancelRestoration()
        else CarriedContainerClientState.resumeRestoreCancellation(scope, carriedView)
    }
    private fun cancellationPending() = CarriedContainerClientState.awaitingRestoreCancellation(scope, player.uuid, LayoutKind.SHARED_OVERLAY)

    private fun routingContext(): SharedOverlayHostRouting.Context {
        nativeShapeValid = CarriedContainerAccess.hasNativeShape(menu) && nativeGeometryValid && NativeProtectionRegions.supportedSharedOverlayGeometry(nativeBodyBounds())
        if (!nativeShapeValid) taskbar.cancel()
        validatedSlotCount = menu.slots.size
        return SharedOverlayHostRouting.Context(sameNativeHost(), nativeShapeValid,
            CarriedContainerAccess.ownsInteractions(menu),
            pending != null || CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose)
    }

    private fun relinquishHost() {
        // Routing can relinquish from a render/geometry callback. Retire access now; only the
        // original host's single exit save is postponed to the existing client tick.
        dispose(notifyServer = true, preserveRestore = false, saveBoundary = ExitSave.NEXT_TICK)
        if (current === this) current = null
    }

    private fun live(): Boolean = !disposed && sameNativeHost()

    private fun sameNativeHost(): Boolean = client.screen === screen && client.player === player &&
        client.level === world && client.connection?.connection === connection && connection?.isConnected == true &&
        player.containerMenu === menu && player.isAlive && !player.isRemoved && CarriedContainerClientState.allowsAccessMode(client)

    private fun lifecycleLost(): Boolean = client.player !== player || client.level !== world ||
        client.connection?.connection !== connection || connection?.isConnected != true || !player.isAlive ||
        player.isRemoved || !CarriedContainerClientState.allowsAccessMode(client)

    fun inputBlocked(): Boolean = NativeScreenLifecycle.blocksInput(screen) || !live() || !nativeShapeValid ||
        protection.enabled && (!savedRestoreQueried || cancellationPending()) ||
        pending != null || pendingSavedRestore != 0L || interactions.waitingStock || CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose

    fun auxiliaryInputBlocked(): Boolean = routing.preInput { auxiliaryInputBlockedAttached() }

    private fun auxiliaryInputBlockedAttached(): Boolean {
        if (!synchronizeGeometry()) return false
        updatePointer()
        return inputBlocked() || session.mode == LayoutMode.EDIT || panel.hasPointerCapture ||
            carriedTabs.hasPointerCapture || moduleOwnsPointer(pointerX, pointerY)
    }

    private fun nativeGestureActive(): Boolean = nativePointer.button != null || bridge.`latticeui$sharedGestureActive`()

    private fun inventoryHoverHost(): ModuleInventoryHoverHost? {
        val pinned = panel.ui.pinnedTitle?.instanceId
        if (!protection.enabled || !nativeShapeValid || !renderFrame.drawsCursor || !live() ||
            NativeScreenLifecycle.blocksInput(screen) || capturedButton != null ||
            carriedTabs.popupBounds != null || carriedTabs.hasPointerCapture ||
            pinned == null && (session.mode != LayoutMode.USE || panel.popupPointerBounds != null || panel.hasPointerCapture)) return null
        updatePointer()
        if (taskbar.owns(pointerX, pointerY) || panel.paletteOpen) return null
        return ModuleInventoryHoverHost(UiRect(0.0, 0.0, screen.width.toDouble(), screen.height.toDouble()),
            emptyList(), pointerX, pointerY, nativeGestureActive(), titleBounds = { titles.title(it)?.bounds },
            pinnedInstance = pinned)
    }

    private fun clearNativeFocus() {
        if (carriedTabs.popupBounds == null) bridge.`latticeui$clearSharedFocus`()
        else bridge.`latticeui$clearSharedHover`()
        screen.setTooltipForNextRenderPass(emptyList())
        tooltips.clear()
    }

    private fun clearLayoutInput() {
        moduleContent?.runtime?.cancelInput()
        clearNativeRecipeSearchFocus()
        clearNativeFocus()
    }
    private fun cancelGesture() {
        routing.retirePointerInput(null, nativePointer.retire())
        bridge.`latticeui$cancelSharedGesture`()
        clearNativeFocus()
    }

    /** A policy change retires coordinates/banks, not this Screen's managed native epoch. */
    private fun protectionChanged() {
        taskbar.cancel()
        carriedTabs.retire()
        if (!protection.enabled) moduleContent?.suspend()
        interactions.cancelNativeCallbacks()
        routing.retirePointerInput(capturedButton, null)
        if (!protection.enabled) {
            clearNativeFocus()
            panel.close()
            session.setMode(LayoutMode.USE)
            cancelRestoration()
            endAll(true, notifyServer = false)
            notice = null
            noticeUntil = 0L
        }
        synchronizeGeometry(force = true)
    }

    /** Recipe-book movement changes the body rectangle without necessarily calling Screen.init. */
    private fun nativeBodyBounds() = UiRect(screen.guiLeft.toDouble(), screen.guiTop.toDouble(), screen.xSize.toDouble(), screen.ySize.toDouble())

    /** Cancellation only: no host replacement or exit-save/baseline changes. */
    fun moduleGeometryChanged() {
        taskbar.cancel()
        moduleContent?.geometryChanged()
        carriedTabs.retire()
    }

    private fun synchronizeGeometry(force: Boolean = false): Boolean {
        // Validate scope at the callback/frame boundary, not per appended slot's hover query.
        if (!routing.attachedFrame()) return false
        val body = nativeBodyBounds()
        val book = if (recipeScreen()) (screen as RecipeUpdateListener).recipeBookComponent.takeIf { it.isVisible } else null
        val access = book as? RecipeBookProtectionAccess
        // Pinned 1.21.1 RecipeBookComponent.render/initVisuals and actual visible tab widgets.
        val bookBounds = access?.let { UiRect(((it.`latticeui$bookWidth`() - 147) / 2 - it.`latticeui$bookOffset`()).toDouble(),
            ((it.`latticeui$bookHeight`() - 166) / 2).toDouble(), 147.0, 166.0) }
        val tabs = access?.`latticeui$bookTabs`()?.map { tab ->
            if (!tab.visible) null else {
                // Selected sprite shifts 2px left; animation scales Y by up to 1.1 about y+12.
                val shift = if (tab.isStateTriggered) 2 else 0
                UiRect((tab.x - shift).toDouble(), (tab.y - 2).toDouble(), (tab.width + shift).toDouble(), (tab.height + 4).toDouble())
            }
        } ?: emptyList()
        val regions = NativeProtectionRegions.sharedOverlayProtectedRegions(body, bookBounds, tabs)
        if (HostViewport.update(screen, protection.enabled, regions.values, panelButtons)) return false
        val recoveringGeometry = !nativeGeometryValid
        if (force || recoveringGeometry || viewportWidth != screen.width || viewportHeight != screen.height || nativeRegions != regions)
            moduleGeometryChanged()
        if (!NativeProtectionRegions.supportedSharedOverlayGeometry(body, regions)) {
            // Unsupported custom geometry is not guessed or clamped into a fake reservation.
            // Unowned hosts relinquish; an already-managed epoch fails closed until recovery
            // or Screen close, retaining the same Owner/stock path rather than vanilla prediction.
            nativeGeometryValid = false
            nativeShapeValid = false
            routing.retirePointerInput(capturedButton, null)
            capturedButton = null
            panel.close()
            interactions.cancelNativeCallbacks()
            session.setMode(LayoutMode.USE)
            // No global cancellation. A sent query still belongs to this Screen, so its
            // reply can decline the whole batch without readying or closing each bank.
            endAll(true)
            cancelGesture()
            routing.attachedFrame()
            return false
        }
        nativeGeometryValid = true
        nativeShapeValid = CarriedContainerAccess.hasNativeShape(menu)
        if (!force && !recoveringGeometry && viewportWidth == screen.width && viewportHeight == screen.height && nativeRegions == regions) {
            val previousPage = panel.page
            panel.syncGeometry(screen.width, screen.height)
            if (collapseCarriedGroups() || previousPage != panel.page) rebuildWidgets()
            return true
        }
        pending = null // A pre-change grant must never activate against a stale placement.
        interactions.cancelNativeCallbacks()
        routing.retirePointerInput(capturedButton, null)
        capturedButton = null
        panel.cancelInput()
        cancelGesture()
        // Native rectangles advise automatic placement only. They never clip or own a window.
        panel.syncGeometry(body, regions, screen.width, screen.height)
        session.setProtectedRegions(protection.effectiveRegions)
        session.resize(screen.width, screen.height)
        nativeRegions = regions
        viewportWidth = screen.width
        viewportHeight = screen.height
        collapseCarriedGroups()
        refreshDisplay()
        rebuildWidgets()
        return true
    }

    private fun refreshDisplay() {
        val revision = session.layoutMetrics.calculationCount
        val hidden = !protection.enabled || session.windowsHidden
        if (displayRevision == revision && displayBindingRevision == pageGroups.displayRevision && displayHidden == hidden) return
        if (displayRevision != -1L) {
            if (nativeGestureActive()) cancelGesture()
            interactions.cancelNativeCallbacks()
        }
        display = InventorySlotDisplay(panel.sharedDisplayModules(), tabHost.firstSlots(firstSlot))
        displayHidden = hidden
        displayRevision = revision
        displayBindingRevision = pageGroups.displayRevision
        bridge.`latticeui$clearSharedHover`()
    }

    private fun persistCommitted(): Boolean {
        if (CarriedContainerClientState.awaitingOpen) return false
        val previousWarning = warningKey()
        editPersistence.savePending()
        return previousWarning != warningKey()
    }

    private fun warningKey(): String? = if (scope == null) "screen.latticeui.layout.no_scope" else store?.warning(session)?.translationKey

    private fun resetLayout(): Boolean {
        if (!protection.enabled || !menu.carried.isEmpty || inputBlocked() || interactions.busy) return false
        if (nativeGestureActive()) {
            panel.showNotice(Component.translatable("screen.latticeui.reset.finish_drag")); return false
        }
        if (!editPersistence.resetLayout()) {
            panel.showNotice(Component.translatable(warningKey() ?: "screen.latticeui.layout.save_failed")); return false
        }
        return true
    }

    private fun endAll(remember: Boolean, notifyServer: Boolean = true) {
        pending = null
        session.cancelInput()
        endPages(pageGroups.accesses.keys, remember, notifyServer, rebuild = false)
    }

    private fun endAccess(id: String, remember: Boolean, notifyServer: Boolean) {
        endPages(pageGroups.group(id)?.pages.orEmpty(), remember, notifyServer)
    }

    private fun collapseCarriedGroups(): Boolean {
        if (!carriedPresentation.collapse { grant, hasDisplay -> revokePage(grant, true, hasDisplay) }) return false
        taskbar.cancel()
        carriedTabs.retire()
        cancelGesture()
        return true
    }

    private fun endPage(id: CarriedPageId, remember: Boolean, notifyServer: Boolean, preservePresentation: Boolean = false) {
        endPages(listOf(id), remember, notifyServer, preservePresentation = preservePresentation)
    }

    private fun endPages(ids: Iterable<CarriedPageId>, remember: Boolean, notifyServer: Boolean,
        cancelNative: Boolean = true, rebuild: Boolean = true, preservePresentation: Boolean = false, restore: Boolean = false) {
        if (!carriedPresentation.retire(ids, remember, preservePresentation) { grant, hasDisplay ->
                revokePage(grant, notifyServer, restore && hasDisplay)
            }) return
        taskbar.cancel()
        carriedTabs.retire()
        if (cancelNative) cancelGesture()
        refreshDisplay()
        if (rebuild) rebuildWidgets()
    }

    private fun revokePage(grant: CarriedAccessModel.State, notifyServer: Boolean, restore: Boolean): Boolean =
        CarriedContainerClientState.retirePage(grant, notifyServer,
            restore && protection.enabled && CarriedPresentationTransaction.validSource(grant, ::sourceStack))

    fun performanceKey(keyCode: Int): Boolean {
        if (!UiPerformanceRecording.enabled() || keyCode != GLFW.GLFW_KEY_F8) return false
        if (disposed || panel.paletteOpen || !NativeScreenLifecycle.mayAttach(screen) || client.screen !== screen) return false
        when (NativeUiDiagnostics.toggle(screen, performance, measurementDimensions(), session.layoutMetrics, session.visibleModuleViews.size, session.mode)) {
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

    private fun measurementDimensions(): UiMeasurementDimensions {
        val window = client.window
        return UiMeasurementDimensions(screen.width, screen.height, window.screenWidth, window.screenHeight, window.guiScale)
    }
    private fun measurementPhase() = UiMeasurementPhase.from(session.mode, session.hasInputCapture)
    private fun updateMeasurementPhase() {
        if (performance.isRecording) performance.setPhase(measurementPhase())
    }

    /** Used only by the existing native render wrapper; no extra Runnable is allocated while off. */
    fun isPerformanceRecording(): Boolean = performance.isRecording
    internal fun finishDiagnosticRecording(reason: String) {
        if (performance.isRecording) performance.stop(reason, measurementDimensions(), session.layoutMetrics, session.visibleModuleViews.size, session.mode)
    }
    fun measureNativeRender(render: Runnable) {
        updateMeasurementPhase()
        try { performance.measure(UiMeasurementStage.HOST_RENDER) { render.run() } }
        finally {
            if (performance.isRecording) {
                val nativeVisible = renderFrame.nativeStockVisible && !nativeBodyHidden()
                val nativeCount = firstSlot
                var slots = 0
                var stacks = 0
                fun observe(index: Int) {
                    val slot = CarriedContainerAccess.interactionSlot(menu, index) ?: return
                    if (slot.isActive) { slots++; if (!slot.item.isEmpty) stacks++ }
                }
                if (nativeVisible) for (index in 0 until nativeCount) observe(index)
                if (protection.enabled && nativeShapeValid) {
                    // Do not scan every allocated, hidden bank just to collect diagnostic counts.
                    for (index in display.visibleSlotIndices) if (index >= nativeCount) observe(index)
                }
                performance.recordInventory(slots, stacks, if (menu.carried.isEmpty) 0 else 1,
                    pageGroups.currentAccesses.size)
            }
        }
    }

    fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean = routing.preInput(
        allowBlocked = nativeCloseKey(keyCode, scanCode),
    ) { keyPressedAttached(keyCode, scanCode, modifiers) }

    private fun keyPressedAttached(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (panel.paletteOpen) {
            panel.routeKey(keyCode, scanCode, modifiers, closeKey = false)
            return true
        }
        if (taskbar.key(keyCode, scanCode)) return true
        if (ClientModuleInputRetirement.isRetiredKey(keyCode, scanCode)) return true
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && panel.hasPointerCapture)
            return panel.routeKey(keyCode, scanCode, modifiers, closeKey = true)
        val closeKey = nativeCloseKey(keyCode, scanCode)
        // An authoritative wait must keep its original safe Screen-close escape, before UI
        // navigation. Collapsing/returning a panel is not an inventory Close barrier.
        if (closeKey && sharedOverlayOwnsCloseKey(inputBlocked() || interactions.busy)) {
            screen.onClose(); return true
        }
        if (!synchronizeGeometry()) return false
        updatePointer()
        refreshDisplay()
        refreshTitles(pointerX, pointerY)
        val recipeSearchFocused = session.mode == LayoutMode.USE && !panel.hasPointerCapture && nativeRecipeSearchFocused()
        if (!inputBlocked() && recipeSearchFocused && keyCode != GLFW.GLFW_KEY_ESCAPE) return false
        val externalTextFocus = ClientNativeTextFocus.ownsKeyboard(screen)
        if (carriedTabKey(keyCode, scanCode, modifiers)) return true
        if (carriedTabs.choosingSource && !closeKey) return true
        if (!inputBlocked() && recipeSearchFocused) return false
        val sourceKey = !closeKey && protection.enabled && session.mode == LayoutMode.USE &&
            CarriedContainerKeyMappings.matches(keyCode, scanCode) && !externalTextFocus &&
            screen.focused !is EditBox && moduleContent?.runtime?.hasTextFocus != true
        if (sourceKey && carriedTabBusy()) return attemptCarriedSourceKey(keyCode, scanCode)
        if (moduleContent?.key(keyCode, scanCode, modifiers, pointerX, pointerY, closeKey, screen::onClose, screen.focused != null,
            externalTextFocus = externalTextFocus) {
            panel.routeKey(keyCode, scanCode, modifiers, closeKey)
        } == true) return true
        if (moduleContent == null && panel.routeKey(keyCode, scanCode, modifiers, closeKey)) return true
        // Native recipe book Esc and focused search E retain their exact precedence, also
        // when the overlay is enabled. Native onClose still owns the inventory lifecycle.
        if (closeKey) return false
        if (inputBlocked()) return true
        if (!protection.enabled) { updatePointer(); return overlayAt(pointerX, pointerY) }
        if (session.mode == LayoutMode.EDIT) return true
        if (externalTextFocus) return false
        updatePointer()
        if (sourceKey) return attemptCarriedSourceKey(keyCode, scanCode)
        if (moduleOwnsPointer(pointerX, pointerY) && !bankSlotAt(pointerX, pointerY)) {
            bridge.`latticeui$clearSharedHover`()
            return true
        }
        return false
    }

    private fun attemptCarriedSourceKey(key: Int, scan: Int): Boolean {
        if (!CarriedContainerKeyMappings.claimPress(key, scan)) return true
        if (inputBlocked()) {
            showNotice(if (CarriedContainerClientState.awaitingClose) "screen.latticeui.carried_container.closing"
                else "screen.latticeui.carried_container.pending")
            return true
        }
        if (!savedRestoreQueried || cancellationPending()) { showNotice("screen.latticeui.carried_container.pending"); return true }
        if (!renderFrame.stockInputAllowed) { showNotice("screen.latticeui.shared.unavailable_surface"); return true }
        if (interactions.busy) { showNotice("screen.latticeui.carried_container.pending"); return true }
        if (nativeGestureActive() || capturedButton != null || panel.hasPointerCapture || tabHost.pageSurface.hasCapture ||
            carriedTabs.hasPointerCapture || carriedTabs.popupBounds != null || moduleContent?.runtime?.hasPointerGesture == true) {
            showNotice("screen.latticeui.carried_container.finish_drag"); return true
        }
        if (overlayAt(pointerX, pointerY)) return true
        val slot = externalSlotAt(pointerX, pointerY)
            ?: menu.slots.firstOrNull { it.isActive && slotHit(it, pointerX, pointerY) }
        tabHost.sourceKey(player, slot, pointerX, pointerY, ::carriedSourcePickerAvailable,
            ::toggleCarriedSource, ::showNotice)
        return true
    }

    private fun carriedSourcePickerAvailable(): Boolean = live() && protection.enabled && nativeShapeValid &&
        session.mode == LayoutMode.USE && carriedTabKeyboardAvailable() && panel.popupPointerBounds == null

    private fun toggleCarriedSource(address: SourceAddress) {
        if (!carriedSourcePickerAvailable() || carriedTabBusy()) return
        pageGroups.pageForSource(address)?.let {
            endPage(it, true, true)
            editPersistence.saveAfterCarriedAction()
            return
        }
        val source = sourceStack(address) ?: return
        val (kind, type, family) = session.carriedSourceCandidate(address, source) ?: return
        if (kind != CarriedKind.EXTENSION && !kind.allowsSource(address)) {
            showNotice("screen.latticeui.carried_container.illegal_source"); return
        }
        if (kind == CarriedKind.ENDER && pageGroups.accesses.values.any { it.kind == kind }) {
            showNotice("screen.latticeui.carried_container.already_open"); return
        }
        val placement = session.planCarriedContainerOpen(type = type, preferred = editPersistence.recentlyClosed(type))
        // The position pool can discard an occupied preference during preflight. A save failure
        // can introduce a warning, whose inset must be resolved before the next input/render.
        if (persistCommitted()) rebuildWidgets()
        if (placement == null) { showNotice("screen.latticeui.carried_container.no_room"); return }
        val requestId = CarriedContainerClientState.nextRequestId()
        if (!CarriedContainerClientState.openSharedRequested(requestId, carriedView)) return
        pending = OpenRequest(requestId, address, source.copy(), kind, placement, family)
        cancelGesture()
        interactions.inventoryRequest({ host ->
            if (CarriedContainerClientState.hostRequestSent(carriedView, requestId))
                ClientActionTransport.current.send(CarriedAccessModel.Open(address, requestId, menu.containerId, interactions.epoch, host))
            else CarriedContainerClientState.hostRequestDenied(carriedView, requestId)
        }, { CarriedContainerClientState.hostRequestDenied(carriedView, requestId) })
    }

    fun charTyped(codePoint: Char, modifiers: Int): Boolean = routing.preInput {
        if (panel.paletteOpen) { panel.charTyped(codePoint, modifiers); return@preInput true }
        if (taskbar.modal) return@preInput true
        if (!synchronizeGeometry()) return@preInput false
        if (carriedTabs.popupBounds != null) return@preInput true
        if (!inputBlocked() && nativeRecipeSearchFocused()) return@preInput false
        val externalTextFocus = ClientNativeTextFocus.ownsKeyboard(screen)
        if (moduleContent?.character(codePoint, modifiers, externalTextFocus = externalTextFocus) {
            panel.charTyped(codePoint, modifiers) || panel.popupPointerBounds != null || panel.hasPointerCapture
        } == true) true
        else if (panel.charTyped(codePoint, modifiers)) true
        else { updatePointer(); inputBlocked() || session.mode == LayoutMode.EDIT || panel.hasPointerCapture ||
            !externalTextFocus && moduleOwnsPointer(pointerX, pointerY) }
    }

    fun mousePressed(x: Double, y: Double, button: Int): Boolean {
        updateMeasurementPhase()
        return performance.measure(UiMeasurementStage.INPUT_PRESS) {
            routing.preInput {
                if (!synchronizeGeometry()) false else {
                    routing.newPointerPress(button)
                    refreshDisplay()
                    if (pointerRoute.press(x, y, button)) return@preInput true
                    val owner = pointerSurface(x, y)
                    val nativeWindow = owner == UiSurface.MODULE && session.windowAt(x, y)?.let {
                        moduleFactories.find(it.type.definition.id) == null
                    } == true
                    if (nativeWindow && !inputBlocked() && !interactions.busy && moduleContent?.runtime?.hasPointerGesture != true) {
                        // As in the backpack, a real carried slot or its surrounding blank space
                        // must not be offered to a provider whose window lies underneath.
                        moduleContent?.runtime?.blurOrdinary()
                        return@preInput mousePressedAttached(x, y, button)
                    }
                    val consumed = moduleContent?.press(x, y, button) {
                        if (panel.popupPointerBounds != null || owner != null && owner != UiSurface.MODULE &&
                            owner != UiSurface.MODULE_HOVER || session.mode == LayoutMode.EDIT)
                            mousePressedAttached(x, y, button) else false
                    } == true
                    if (consumed) {
                        if (!inputBlocked() && !interactions.busy && moduleContent?.ownsPointer(x, y) == true)
                            clearNativeRecipeSearchFocus()
                        clearNativeFocus()
                        true
                    } else mousePressedAttached(x, y, button)
                }
            }
        }
    }

    private fun mousePressedAttached(x: Double, y: Double, button: Int): Boolean {
        if (!synchronizeGeometry()) return false
        // Settings can still withdraw a pending access. All other stock keeps its exact barrier.
        if (inputBlocked()) {
            panel.cancelInput()
            if (panel.pointerBounds?.contains(x, y) != true && !taskbar.owns(x, y)) return true
        }
        if (panel.hasPointerCapture || panel.awaitingRelease(button) || capturedButton != null) return true
        // Banners paint above panel/widgets, so they must own the press before either target.
        val owner = pointerSurface(x, y)
        if (panel.popupPointerBounds != null || owner == UiSurface.POPUP || owner == UiSurface.IN_PLACE ||
            owner == UiSurface.MANAGEMENT) {
            clearNativeRecipeSearchFocus()
            panel.mouseClicked(x, y, button)
            clearNativeFocus()
            return true
        }
        if (owner == UiSurface.BANNER || titleAt(x, y) != null) {
            capturedButton = button
            clearNativeFocus()
            return true
        }
        if (owner == UiSurface.MODULE_HOVER) {
            if (inputBlocked()) return true
            if (renderFrame.stockInputAllowed && hoverSlotAt(x, y) != null) return false
            ClientModuleInputRetirement.retireMousePress(button)
            clearNativeFocus()
            return true
        }
        if (inputBlocked()) return true
        if (session.mode == LayoutMode.EDIT) clearNativeRecipeSearchFocus()
        if (panel.mouseClicked(x, y, button)) {
            clearNativeFocus()
            return true
        }
        if (overlayAt(x, y) || moduleOwnsPointer(x, y) && !bankSlotAt(x, y)) {
            capturedButton = button
            clearNativeFocus()
            return true
        }
        return false // In particular: original furnace widgets/recipe-book input remain original.
    }

    @JvmOverloads fun mouseDragged(x: Double, y: Double, button: Int, dx: Double = 0.0, dy: Double = 0.0): Boolean {
        updateMeasurementPhase()
        return performance.measure(UiMeasurementStage.INPUT_DRAG) {
            routing.preInput {
                if (pointerRoute.drag(x, y, button) { mouseDraggedAttached(x, y, button) }) return@preInput true
                if (moduleContent?.drag(x, y, button, dx, dy) {
                    if (panel.hasPointerCapture || panel.popupPointerBounds != null || capturedButton != null || session.mode == LayoutMode.EDIT)
                        mouseDraggedAttached(x, y, button) else false
                } == true) true else mouseDraggedAttached(x, y, button)
            }
        }
    }

    private fun mouseDraggedAttached(x: Double, y: Double, button: Int): Boolean {
        val geometryReady = synchronizeGeometry()
        if (inputBlocked()) panel.cancelInput()
        if (panel.mouseDragged(x, y, button)) {
            refreshDisplay()
            return true
        }
        if (!geometryReady) return !disposed
        if (inputBlocked() || session.mode == LayoutMode.EDIT || capturedButton != null || overlayAt(x, y)) return true
        if (interactions.busy) return false // Defer the complete native callback, not its item commands alone.
        val ender = pageGroups.accesses.entries.firstOrNull { it.value.kind == CarriedKind.ENDER }
        val target = ender?.let {
            externalSlotAt(x, y) ?: menu.slots.firstOrNull { it.isActive && slotHit(it, x, y) }
        }
        if (ender != null && target != null && CarriedLocations.addressOf(player, target) == ender.value.source &&
            bridge.`latticeui$sharedMayEnroll`(target)) {
            endPage(ender.key, true, true)
            showNotice("screen.latticeui.ender.redrag")
            return true
        }
        return moduleOwnsPointer(x, y) && !bankSlotAt(x, y)
    }

    fun mouseReleased(x: Double, y: Double, button: Int): Boolean {
        updateMeasurementPhase()
        return performance.measure(UiMeasurementStage.INPUT_RELEASE) {
            routing.preInput(allowBlocked = true) {
                val geometryReady = synchronizeGeometry()
                if (!geometryReady) carriedTabs.retire()
                if (pointerRoute.release(x, y, button) { mouseReleasedAttached(x, y, button, geometryReady) })
                    return@preInput true
                moduleContent?.release(x, y, button,
                    higherCapture = panel.hasPointerCapture || panel.awaitingRelease(button) || capturedButton != null || panel.popupPointerBounds != null,
                    nativeOwnsRelease = nativePointer.awaitingRelease(button) && geometryReady && !inputBlocked()) {
                    mouseReleasedAttached(x, y, button, geometryReady)
                } ?: mouseReleasedAttached(x, y, button, geometryReady)
            }
        }
    }

    private fun mouseReleasedAttached(x: Double, y: Double, button: Int, geometryReady: Boolean): Boolean {
        if (inputBlocked()) panel.cancelInput()
        // A cancelled move owns the release even if the original window has disappeared.
        if (geometryReady) refreshTitles(x, y)
        val uiConsumed = panel.mouseReleased(x, y, button, if (geometryReady) titleAt(x, y) else null)
        if (!geometryReady) return uiConsumed || !disposed
        val retired = routing.consumeRetiredRelease(button)
        if (uiConsumed || retired) { clearNativeFocus(); return true }
        if (inputBlocked()) {
            capturedButton = null
            panel.cancelInput()
            cancelGesture()
            return true
        }
        if (capturedButton != null) {
            if (capturedButton == button) capturedButton = null
            clearNativeFocus()
            return true
        }
        if (session.mode == LayoutMode.EDIT) return true
        if (interactions.busy) return false // Preserve release/double-click bookkeeping in the same FIFO.
        val ender = pageGroups.accesses.entries.firstOrNull { it.value.kind == CarriedKind.ENDER }
        if (ender != null && menu.carriedSourceViews(player, setOf(ender.value.source)).any { bridge.`latticeui$sharedEnrolled`(it) }) {
            endPage(ender.key, true, true)
            showNotice("screen.latticeui.ender.redrag")
            return true
        }
        // A native drag must finish on its slotless inside target, not be stranded by the panel.
        if (nativePointer.awaitingRelease(button) || bridge.`latticeui$sharedGestureActive`()) return false
        if (overlayAt(x, y) || moduleOwnsPointer(x, y) && !bankSlotAt(x, y)) return true
        return false
    }

    @JvmOverloads fun mouseScrolled(x: Double, y: Double, amount: Double, horizontal: Double = 0.0): Boolean = routing.preInput {
        if (panel.paletteOpen) { panel.mouseScrolled(x, y, amount); return@preInput true }
        if (taskbar.scroll(x, y, amount)) return@preInput true
        refreshTitles(x, y)
        if (panel.modulePanelOpen) return@preInput panel.mouseScrolled(x, y, amount)
        // A carried row can consume the wheel without visiting the module under the held press.
        moduleContent?.runtime?.retireSlotControlForScroll(horizontal, amount)
        if (carriedTabs.mouseScrolled(x, y, amount)) return@preInput true
        if (tabHost.pageSurface.wheel(x, y, amount)) return@preInput true
        if (moduleContent?.scroll(x, y, horizontal, amount) {
            val owner = pointerSurface(x, y)
            if (panel.popupPointerBounds != null || owner != null && owner != UiSurface.MODULE &&
                owner != UiSurface.MODULE_HOVER || session.mode == LayoutMode.EDIT)
                mouseScrolledAttached(x, y, amount) else false
        } == true) true else mouseScrolledAttached(x, y, amount)
    }
    fun moduleKeyReleased(key: Int, scan: Int, mods: Int): Boolean = routing.preInput(allowBlocked = true) {
        if (panel.releaseKey(key, scan) || carriedTabs.keyReleased(key, scan, mods)) return@preInput true
        if (!inputBlocked() && nativeRecipeSearchFocused() && carriedTabs.popupBounds == null) return@preInput false
        moduleContent?.keyRelease(key, scan, mods, panel.popupPointerBounds != null || panel.hasPointerCapture) == true || auxiliaryInputBlockedAttached()
    }

    private fun mouseScrolledAttached(x: Double, y: Double, amount: Double): Boolean {
        if (!synchronizeGeometry()) return false
        if (hoverOwnsPointer(x, y)) return true
        if (panel.popupPointerBounds != null && panel.mouseScrolled(x, y, amount)) return true
        if (bannerAt(x, y)) return true
        if (panel.mouseScrolled(x, y, amount)) return true
        if (inputBlocked()) return true
        return session.mode == LayoutMode.EDIT || overlayAt(x, y) || moduleOwnsPointer(x, y)
    }

    internal fun mayAccept(state: CarriedAccessModel.State): Boolean = routing.grant { live() &&
        protection.enabled && state.requestId == pending?.requestId && state.containerId == menu.containerId &&
        CarriedContainerAccess.hasNativeShape(menu) }

    internal fun rejectRequest(requestId: Long) {
        if (pending?.requestId != requestId && pendingSavedRestore != requestId) return
        if (pending?.requestId == requestId) pending = null
        if (pendingSavedRestore == requestId) pendingSavedRestore = 0L
        if (pageGroups.accesses.values.none { it.requestId == requestId }) showNotice("screen.latticeui.carried_container.unavailable")
    }

    private fun restoreSavedContainers() {
        if (NativeScreenLifecycle.blocksInput(screen)) return
        // Init.Post can run before Minecraft installs the new Screen. Query on the next tick,
        // once, after the old owner's exact Close/in-flight barrier and native gesture finish.
        if (savedRestoreQueried || !protection.enabled || cancellationPending() || !live() || pending != null || pendingSavedRestore != 0L || session.mode != LayoutMode.USE ||
            nativeGestureActive() || interactions.busy || scope != null && !CarriedContainerClientState.matchesRestoreScope(scope) ||
            CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose || !synchronizeGeometry()) return
        val request = CarriedContainerClientState.nextRequestId()
        if (!CarriedContainerClientState.beginSavedRestore(request, carriedView)) return
        savedRestoreQueried = true
        pendingSavedRestore = request
        interactions.inventoryRequest({ host ->
            if (mayPresentCarried() && CarriedContainerClientState.hostRequestSent(carriedView, request))
                ClientActionTransport.current.send(CarriedAccessModel.SavedRestore(request, menu.containerId, interactions.epoch, host))
            else CarriedContainerClientState.hostRequestDenied(carriedView, request)
        }, { CarriedContainerClientState.hostRequestDenied(carriedView, request) })
    }

    private fun finishSavedRestore(restored: RestoredCarriedViews) {
        pendingSavedRestore = 0L
        editPersistence.finishRestore(restored.grants.map { it.source }.toSet())
        if (restored.noRoom) showNotice("screen.latticeui.carried_container.no_room")
        carriedTabs.retire()
        rebuildWidgets()
    }

    /** Pure cancellation is sent now, even before the first restore or while old stock,
     * requests and native gestures are pending. It never starts another inventory epoch. */
    private fun cancelRestoration() {
        if (!CarriedContainerClientState.cancelRestore(scope, carriedView)) return
        pendingSavedRestore = 0L
        pending = null
        savedRestoreQueried = true
        editPersistence.clearPresentations()
    }

    private fun mayPresentCarried() = live() && nativeShapeValid && protection.enabled && !cancellationPending()

    private fun prepareState(state: CarriedAccessModel.State): PreparedCarriedView? {
        if (!synchronizeGeometry()) return null
        return carriedPresentation.prepareOpen(state, ::sourceStack, { pending },
            { mayPresentCarried() && mayAccept(state) },
            { showNotice("screen.latticeui.carried_container.no_room") })
    }

    internal fun invalidated(state: CarriedAccessModel.State) {
        val id = CarriedPageId(state.epoch, state.token)
        if (pageGroups.page(id)?.let { it.containerId == state.containerId && it.bankId == state.bankId && it.source == state.source } != true) return
        val preserve = lifecycleLost()
        endPage(id, true, false, preservePresentation = preserve)
        showNotice(if (state.status == 7) "screen.latticeui.ender.redrag" else "screen.latticeui.carried_container.unavailable")
    }

    /** Return true to suppress vanilla. Only the original Screen generates inventory gestures. */
    fun slotClicked(slot: Slot?, slotId: Int, button: Int, type: ClickType): Boolean = routing.preInput { slotClickedAttached(slot, slotId, button, type) }

    private fun slotClickedAttached(slot: Slot?, slotId: Int, button: Int, type: ClickType): Boolean {
        val index = slot?.index ?: slotId
        if (session.mode == LayoutMode.EDIT || !live() || !CarriedContainerAccess.hasNativeShape(menu)) return true
        if (inputBlocked()) return true
        if (interactions.epoch == 0L) return index >= firstSlot
        if (!protection.enabled && index >= firstSlot) return true
        if (protection.enabled && !renderFrame.stockInputAllowed) { showNotice("screen.latticeui.shared.unavailable_surface"); return true }
        if (type == ClickType.CLONE) return true
        if (type == ClickType.QUICK_CRAFT && AbstractContainerMenu.getQuickcraftHeader(button) == 1) {
            val address = menu.carriedAddressAt(player, index)
            if (address != null && pageGroups.pageForSource(address)?.let(pageGroups::page)?.kind == CarriedKind.SHULKER) return true
        }
        // Both native and external intents are authoritative once this exact host is confirmed.
        // Never hand a bank index to machine prediction, and never predict newer native cursor
        // changes while an older bank snapshot can still arrive. One wire intent at a time.
        if (slot is ClientDynamicSlot && slotRect(slot) == null) return true
        interactions.submit(slot, index, button, type)
        return true
    }

    fun nativeInput(input: BooleanSupplier): Boolean = nativeInput(input, allowEditing = false)

    /** Pre-key routing already handled waiting Close and UI Esc. Keep the remaining close
     * key native even in editing; the generic stock callback must remain isolated. */
    fun nativeKeyInput(keyCode: Int, scanCode: Int, input: BooleanSupplier): Boolean = nativeInput(input,
        allowEditing = nativeCloseKey(keyCode, scanCode))

    private fun nativeInput(input: BooleanSupplier, allowEditing: Boolean): Boolean {
        return routing.nativeCallback({ input.asBoolean }) { native ->
            interactions.nativeInput {
                if (!live() || inputBlocked() || session.mode == LayoutMode.EDIT && !allowEditing) { cancelGesture(); true }
                else native()
            }
        }
    }
    fun eventTime(): Long? = interactions.eventTime()
    fun eventShift(): Boolean? = interactions.eventShift()
    fun eventControl(): Boolean? = interactions.eventControl()
    fun eventAlt(): Boolean? = interactions.eventAlt()
    fun nativePress(button: Int, input: BooleanSupplier): Boolean {
        if (!inputBlocked() && (button == 0 || button == 1)) nativePointer.begin(button)
        return nativeInput(input)
    }
    fun deferReleaseCursorCheck(): Boolean {
        if (interactions.epoch == 0L) return false
        interactions.afterIntents { if (live()) bridge.`latticeui$sharedReleaseCursorSettled`() }
        return true
    }

    fun nativeRelease(button: Int, input: BooleanSupplier): Boolean {
        val settle = nativePointer.release(button)
        return nativeInput { try { input.asBoolean } finally { settle() } }
    }
    fun deferTouchscreenRelease(valid: BooleanSupplier, returnSource: Runnable, snapback: java.util.function.Consumer<Boolean>): Boolean =
        interactions.deferTouchscreenRelease({ valid.asBoolean }, { returnSource.run() }, { snapback.accept(it) })

    fun resolveSlotTarget(resolve: Supplier<Slot?>): Slot? = routing.resolveTarget {
        // Relinquishment may happen inside route(): its same native findSlot must still run.
        if (!disposed && (inputBlocked() || session.mode == LayoutMode.EDIT)) null else resolve.get()
    }

    /** findSlot and frame entry validate the complete table once. Its per-slot hover/render
     * callbacks only check the count, so an append during that callback is noticed without
     * scanning all 972 appended slots again for each individual slot. */
    private fun slotTargetsAttached(): Boolean {
        if (disposed) return false
        return menu.slots.size == validatedSlotCount || routing.attachedFrame()
    }

    /** null means no overlay override: the private native isHovering must run unchanged.
     * A still-owned/pending malformed table returns false, never a fabricated hit. */
    fun slotHitOverride(slot: Slot, mouseX: Double, mouseY: Double): Boolean? =
        if (!isBankSlot(slot) && !inputBlocked() &&
            (!protection.enabled || !renderFrame.nativeStockVisible && !recipeScreen() && !CarriedContainerAccess.ownsInteractions(menu)) &&
            !moduleOwnsPointer(if (rendering) pointerX else mouseX, if (rendering) pointerY else mouseY)) null
        else if (slotTargetsAttached()) slotHit(slot, mouseX, mouseY) else null

    private val firstSlot: Int get() = CarriedContainerAccess.nativeSlotCount(menu)
    fun isBankSlot(slot: Slot): Boolean = slot.index >= firstSlot
    fun externalSlots(): List<Slot> = if (protection.enabled)
        CarriedContainerAccess.externalSlots(menu) + tabHost.pageSurface.slots() + moduleContent?.runtime?.inventorySlots().orEmpty()
        else emptyList()
    fun externalSlotAt(x: Double, y: Double): Slot? {
        if (!protection.enabled || !renderFrame.stockInputAllowed || inputBlocked() || session.mode != LayoutMode.USE) return null
        if (hoverOwnsPointer(x, y)) return hoverSlotAt(x, y)
        if (overlayAt(x, y)) return null
        val window = session.windowAt(x, y) ?: return null
        tabHost.pageSurface.slotAt(x, y)?.let { return it }
        moduleContent?.runtime?.inventorySlotAt(x, y)?.takeIf { it.target.moduleType == window.type.definition.id }?.let { return it }
        val index = display.visibleSlotIndices.firstOrNull { display.hits(it, x, y, window.instanceId) } ?: return null
        return CarriedContainerAccess.interactionSlot(menu, index)?.takeIf { it.isActive }
    }

    fun eventSlotAt(x: Double, y: Double, rendered: Slot?): Slot? {
        // HoveredSlot belongs to the last paint. Never reuse a covered native slot or an
        // external Slot from a retired tab/window for a mouse-hotkey or a keyboard event.
        if (moduleOwnsPointer(x, y)) return externalSlotAt(x, y)
        if (inputBlocked() || session.mode == LayoutMode.EDIT) return null
        return rendered?.takeIf { menu.slots.getOrNull(it.index) === it && it.isActive && slotHitOverride(it, x, y) != false }
            ?: if (protection.enabled && renderFrame.nativeStockVisible) menu.slots.firstOrNull { it.isActive && slotHit(it, x, y) }
            else null
    }
    fun eventSlotAtPointer(rendered: Slot?): Slot? {
        updatePointer()
        refreshDisplay()
        refreshTitles(pointerX, pointerY)
        return eventSlotAt(pointerX, pointerY, rendered)
    }
    fun slotRect(slot: Slot): UiRect? = when {
        slot is ClientDynamicSlot -> tabHost.pageSurface.rect(slot) ?: moduleContent?.runtime?.inventoryRect(slot)
        isBankSlot(slot) -> display.rect(slot.index)
        else -> UiRect((screen.guiLeft + slot.x).toDouble(), (screen.guiTop + slot.y).toDouble(), 16.0, 16.0)
    }

    fun slotHit(slot: Slot, mouseX: Double, mouseY: Double): Boolean {
        if (!slotTargetsAttached()) return false
        val x = if (rendering) pointerX else mouseX
        val y = if (rendering) pointerY else mouseY
        val rect = slotRect(slot) ?: return false
        if (x < rect.left - 1 || x >= rect.right + 1 || y < rect.top - 1 || y >= rect.bottom + 1) return false
        if (panel.blocksInventoryInput(x, y) || inputBlocked()) return false
        if (isBankSlot(slot)) return externalSlotAt(x, y) === slot
        return !nativeBodyHidden() && renderFrame.nativeStockVisible && !moduleOwnsPointer(x, y)
    }

    /** Outside-drop adaptation includes every painted piece even where native UI owns input. */
    fun moduleAt(x: Double, y: Double): Boolean = !disposed && (
        titles.extensionTrimContains(tabHost.pageSurface.frameExtension, x, y) ||
        tabHost.pageSurface.hoverOwnsPointer(x, y) || moduleContent?.runtime?.hoverFrameContains(x, y) == true || overlayAt(x, y) ||
            protection.enabled && moduleDrawingPlan().containsSurface(x, y))

    fun moduleOwnsPointer(x: Double, y: Double): Boolean = !disposed &&
        (taskbar.owns(x, y) || carriedTabs.popupBounds != null || panel.paletteOpen || pointerSurface(x, y) != null)

    private fun moduleDrawingPlan(modules: List<ModuleView> = panel.sharedDisplayModules(), titleInstance: String? = null) =
        drawingPlan.forLayout(session.layoutMetrics.calculationCount, modules,
            raisedInstance = moduleContent?.runtime?.raisedModule(), titleInstance = titleInstance,
            titleJoints = if (titleInstance == null) emptyList() else titles.titleJoints)

    fun bankSlotAt(x: Double, y: Double): Boolean = externalSlotAt(x, y) != null
    fun bankAtPointer(): Boolean { updatePointer(); return bankSlotAt(pointerX, pointerY) }
    fun nativeRecipeKeyRoute(keyCode: Int, scanCode: Int): NativeRecipeKeyRoute = NativeRecipeKeys.route(
        bankAtPointer(), keyCode, client.options.keyInventory.isActiveAndMatches(InputConstants.getKey(keyCode, scanCode)),
        searchFocused = nativeRecipeSearchFocused())

    private fun nativeCloseKey(keyCode: Int, scanCode: Int): Boolean = NativeRecipeKeys.isCloseKey(
        keyCode, client.options.keyInventory.isActiveAndMatches(InputConstants.getKey(keyCode, scanCode)))
    /** Skip only Screen's child dispatch under a visible bank; keep the whole native slot gesture. */
    fun nativeWidgetClick(x: Double, y: Double, original: BooleanSupplier): Boolean {
        val bankTarget = moduleOwnsPointer(x, y)
        if (bankTarget) {
            // Do not clear shared hover/generation here: nativePress has already frozen the
            // event's mouse-hotkey target. Only the covered child widget loses keyboard focus.
            screen.clearFocus()
            screen.setDragging(false)
        }
        return sharedOverlayNativeWidgetClick(bankTarget) { original.asBoolean }
    }
    fun blocksNativeTooltip(): Boolean = !disposed && (session.mode == LayoutMode.EDIT || inputBlocked() || moduleOwnsPointer(pointerX, pointerY))
    /** Includes immediate native/third-party hints that bypass the deferred Screen queue. */
    fun taskbarBlocksTooltip(): Boolean = !disposed && (taskbar.blocksTooltip(pointerX, pointerY) ||
        !renderingOwnTooltip && blocksNativeTooltip())
    fun suppressSlotTooltip(): Boolean = !disposed && (session.mode == LayoutMode.EDIT || inputBlocked() || overlayAt(pointerX, pointerY) ||
        protection.enabled && !renderingDeferredSlots &&
        (hoverOwnsPointer(pointerX, pointerY) || nativeBodyHidden() || session.hasVisibleModuleAt(pointerX, pointerY)))
    private fun recipeScreen() = screen is AbstractFurnaceScreen<*> || screen is CraftingScreen
    fun nativeBodyHidden(): Boolean = recipeScreen() && screen.width < 379 && (screen as RecipeUpdateListener).recipeBookComponent.isVisible
    fun defersOverlayRender(): Boolean = !disposed
    fun deferNativeCursor(): Boolean = live() && synchronizeGeometry() && defersOverlayRender() && renderFrame.presentation(protection.enabled).drawCursor
    private val tooltips = UiTooltipQueue()
    private val carriedTabs: CarriedTabControls get() = tabHost.controls

    /** Screen.Post always exists even when a narrow recipe book skips the base render.
     * One final overlay pass owns our bank/widgets and the deferred native cursor. */
    private fun renderOverlay(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        performance.measure(UiMeasurementStage.OVERLAY_RENDER) { renderOverlayContent(gui, mouseX, mouseY, partialTick) }
    }

    private fun renderOverlayContent(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (!beginRender(partialTick)) return
        if (!renderFrame.paintOverlay()) { endRender(); return }
        renderingDeferredSlots = true
        try {
            refreshTitles(pointerX, pointerY, paint = true)
            if (carriedTabs.updateDragHover(pointerX, pointerY)) refreshTitles(pointerX, pointerY)
            renderForeground(gui, mouseX, mouseY)
        } finally { renderingDeferredSlots = false; endRender() }
    }
    private fun overlayAt(x: Double, y: Double): Boolean {
        if (taskbar.owns(x, y)) return true
        if (hoverOwnsPointer(x, y)) return hoverSlotAt(x, y) == null
        return titleAt(x, y) != null || panel.blocksPointer(x, y) ||
            bannerAt(x, y) ||
            carriedTabs.popupBounds != null
    }
    private fun pointerSurface(x: Double, y: Double): UiSurface? {
        if (panel.paletteOpen) return UiSurface.POPUP
        if (taskbar.modal) return UiSurface.TASKBAR
        val windows = panel.sharedDisplayModules()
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

    fun isHoverSlot(slot: Slot): Boolean = tabHost.pageSurface.isHoverSlot(slot) || moduleContent?.runtime?.isHoverSlot(slot) == true

    private fun hoverSlotAt(x: Double, y: Double): Slot? = tabHost.pageSurface.hoverSlotAt(x, y) ?: moduleContent?.runtime?.hoverSlotAt(x, y)

    private fun recordingBounds() = UiRect(4.0, (screen.height - 17).toDouble(), 18.0, 14.0)
    private fun bannerBounds(): List<UiRect> = buildList {
        if (performance.isRecording) add(recordingBounds())
        if (protection.enabled && warningKey() != null) add(warningBounds())
        if (protection.enabled && Util.getMillis() < noticeUntil) add(noticeBounds())
    }

    private fun bannerAt(x: Double, y: Double): Boolean = bannerBounds().any { it.contains(x, y) }
    private fun warningBounds() = UiRect(0.0, (screen.height - 19).coerceAtLeast(0).toDouble(), screen.width.toDouble(), 19.0)
    private fun noticeBounds() = UiRect(0.0, (screen.height - 38).coerceAtLeast(0).toDouble(), screen.width.toDouble(), 19.0)

    fun renderSlot(gui: GuiGraphics, slot: Slot, render: Runnable) {
        renderSlotSurface(gui, slot, if (isHoverSlot(slot)) UiSurface.HOVER_SLOT else UiSurface.SLOT, NativeUiPath.SLOT, render)
    }

    fun renderSlotHighlight(gui: GuiGraphics, slot: Slot, render: Runnable) {
        renderSlotSurface(gui, slot, if (isHoverSlot(slot)) UiSurface.HOVER_SLOT_HIGHLIGHT else UiSurface.SLOT_HIGHLIGHT,
            NativeUiPath.NONE, render)
    }

    private fun renderSlotSurface(gui: GuiGraphics, slot: Slot, surface: UiSurface, native: NativeUiPath, render: Runnable) {
        if (!slotTargetsAttached()) { render.run(); return }
        if (!isBankSlot(slot)) { render.run(); return }
        if (!protection.enabled) return
        if (!nativeShapeValid) return
        if (defersOverlayRender() && !renderingDeferredSlots) return
        val rect = slotRect(slot) ?: return
        gui.pose().pushPose()
        try {
            gui.pose().translate((rect.left - slot.x).toFloat(), (rect.top - slot.y).toFloat(), 0f)
            UiLayers.render(gui, surface, native, render)
        } finally { gui.pose().popPose() }
    }

    fun snapbackCoordinate(slot: Slot, x: Boolean): Int = if (!protection.enabled) { if (x) slot.x else slot.y } else slotRect(slot)?.let {
        round(if (x) it.left - screen.guiLeft else it.top - screen.guiTop).toInt()
    } ?: if (x) slot.x else slot.y
    fun snapbackFraction(slot: Slot?, x: Boolean): Float {
        if (!protection.enabled) return 0f
        val rect = slot?.let(::slotRect) ?: return 0f
        val coordinate = if (x) rect.left - screen.guiLeft else rect.top - screen.guiTop
        return (coordinate - round(coordinate)).toFloat()
    }
    private fun updatePointer() {
        val window = client.window
        pointerX = client.mouseHandler.xpos() * window.guiScaledWidth.toDouble() / window.screenWidth.coerceAtLeast(1)
        pointerY = client.mouseHandler.ypos() * window.guiScaledHeight.toDouble() / window.screenHeight.coerceAtLeast(1)
    }

    private fun refreshTitles(x: Double, y: Double, paint: Boolean = false) {
        val runtime = moduleContent?.runtime
        val raised = runtime?.hoverSurface()?.bounds
        val obstacles = (panel.surfaceHits + taskbar.hits()).filterNot { panel.paletteOpen && it.surface == UiSurface.POPUP }.map { it.bounds } +
            listOfNotNull(carriedTabs.popupBounds) + bannerBounds()
        val viewport = UiRect(0.0, 0.0, screen.width.toDouble(), screen.height.toDouble())
        val page = tabHost.pageSurface
        if (paint) page.updateHover(x, y, viewport, obstacles,
            !taskbar.owns(x, y) && raised == null && renderFrame.drawsCursor && !panel.hasPointerCapture && carriedTabs.popupBounds == null &&
                !carriedTabs.hasPointerCapture && !NativeScreenLifecycle.blocksInput(screen) && capturedButton == null,
            nativeGestureActive() || runtime?.hasPointerGesture == true) { titles.title(it)?.bounds }
        titles.update(panel.sharedDisplayModules(), viewport, obstacles, x, y,
            canSwitchWindow() && (session.mode == LayoutMode.USE || carriedTabs.draggingTab) && !panel.hasPointerCapture && !taskbar.modal,
            runtime?.raisedModule(), raised, panel.ui.pinnedTitle ?: carriedTabs.pinnedTitle, page.frameExtension)
    }

    private fun titleAt(x: Double, y: Double) = titles.at(x, y, pointerSurface(x, y))

    private fun pressTitle(x: Double, y: Double, button: Int): Boolean {
        if (ClientModuleInputRetirement.keepMouseCapture(capturedButton, button)) return true
        panel.ui.observePress(button)
        refreshTitles(x, y)
        if (!panel.hasPointerCapture && !panel.modulePanelOpen &&
            (carriedTabs.hasPointerCapture || carriedTabs.popupBounds != null)) return false
        val consumed = if (panel.modulePanelOpen || panel.hasPointerCapture) panel.mouseClicked(x, y, button)
        else {
            // Freeze the exposed surface first. Raising a window must not reproject a different
            // title under the same press or run the native dispatch twice.
            val owner = pointerSurface(x, y)
            val title = titles.at(x, y, owner)
            val id = title?.instanceId ?: when (owner) {
                UiSurface.MODULE_HOVER -> moduleContent?.runtime?.raisedModule() ?: tabHost.pageSurface.frameExtension?.instanceId
                UiSurface.MODULE -> session.windowAt(x, y)?.instanceId
                else -> null
            }
            if (id != null && session.mode == LayoutMode.USE && !session.hasInputConsumption &&
                panel.popupPointerBounds == null && canSwitchWindow()) {
                session.activateWindow(id)
                clearNativeRecipeSearchFocus()
            }
            title != null && panel.pressTitle(title, x, y, button)
        }
        if (consumed && panel.hasPointerCapture) {
            moduleContent?.runtime?.blurOrdinary()
            clearNativeRecipeSearchFocus()
            clearNativeFocus()
        }
        return consumed
    }

    fun beginRender(partialTick: Float): Boolean {
        if (!synchronizeGeometry()) return false
        refreshDisplay(); updatePointer(); this.partialTick = partialTick; rendering = true
        taskbar.frame(pointerX, pointerY)
        refreshTitles(pointerX, pointerY)
        return true
    }
    fun beginScreenFrame(partialTick: Float) {
        if (performance.isRecording) performance.beginFrame(measurementDimensions(), session.visibleModuleViews.size, session.mode, measurementPhase())
        performance.measure(UiMeasurementStage.SCREEN_PRE) {
            renderFrame.begin(false); tooltips.clear(); moduleContent?.runtime?.beginFrame()
            this.partialTick = partialTick; updatePointer(); publishGeometry()
        }
    }
    fun nativeSurfaceRendered() { renderFrame.nativeSurface() }
    fun recipeSurfaceRendered() {
        renderFrame.recipeSurface()
        if (nativeBodyHidden()) {
            bridge.`latticeui$clearSharedHover`()
            refreshTitles(pointerX, pointerY)
        }
    }
    fun endRender() { rendering = false }
    fun cursorFraction(x: Boolean, integerMouse: Int): Float = if (!protection.enabled) 0f else ((if (x) pointerX else pointerY) - integerMouse).toFloat()

    fun renderBackground(gui: GuiGraphics) {
        if (disposed || !protection.enabled) return
        // Only native sources belong under the original Screen's slots. Dynamic sources
        // are painted with their own window (and, where applicable, its raised stock).
        UiLayers.render(gui, UiSurface.NATIVE_SOURCE_BACKGROUND, NativeUiPath.NONE) {
            if (nativeBodyHidden()) return@render
            menu.carriedSourceViews(player, pageGroups.sources).filter { it.isActive }.forEach { slot ->
                slotRect(slot)?.let { WindowComposition.source(gui, it) }
            }
        }
    }

    private fun renderWindowSlots(gui: GuiGraphics, mouseX: Int, mouseY: Int, slots: List<Slot>, hover: Boolean) {
        if (!nativeShapeValid || slots.isEmpty()) return
        val stock = slots.filter { it.isActive && isHoverSlot(it) == hover }
        if (stock.isEmpty()) return
        val sources = pageGroups.sources
        if (sources.isNotEmpty()) UiLayers.render(gui, if (hover) UiSurface.MODULE_HOVER else UiSurface.MODULE, NativeUiPath.NONE) {
            for (slot in stock) if (slot is ClientDynamicSlot && carriedSourceAddress(player, slot)?.let(sources::contains) == true) {
                slotRect(slot)?.let { WindowComposition.source(gui, it) }
            }
        }
        bridge.`latticeui$renderExternalSlots`(gui, mouseX, mouseY, partialTick, stock)
    }

    /** The native foreground event is still underneath the recipe book and other native
     * widgets. Submit the entire stack only from the screen-space Post pass. */
    fun renderForeground(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        if (disposed || !renderingDeferredSlots) return
        gui.flush()
        gui.pose().pushPose()
        try {
            val owner = pointerSurface(pointerX, pointerY)
            if (renderFrame.presentation(protection.enabled).drawModules) {
                val runtime = moduleContent?.runtime
                val target = GuiModuleRenderTarget(gui, titles)
                val raised = runtime?.raisedModule()
                val rows = carriedTabs.rowsAt(pointerX, pointerY)
                val colors = tabHost.shulkerColors()
                val windows = session.visibleModuleViews
                val plan = moduleDrawingPlan(windows, titles.redrawnTitleOwner)
                val slots = externalSlots().filter { it.isActive && slotRect(it) != null }.groupBy { slot ->
                    if (slot is ClientDynamicSlot) tabHost.pageSurface.windowOf(slot)
                        ?: windows.firstOrNull { it.type.definition.id == slot.target.moduleType }?.instanceId
                    else display.owner(slot.index)
                }
                LatticeModuleRenderer.renderGridGuide(gui, screen.width, screen.height, taskbar.placementGrid ?:
                    if (panel.showGrid) session.editGridGuide(panel.gridReferenceInstanceId) else null)
                titles.renderWindows(gui, windows, client.font, pointerX, pointerY, owner, rows, colors) { view ->
                    val id = view.instanceId
                    val stock = slots[id].orEmpty()
                    LatticeModuleRenderer.renderContent(gui, screen.width, screen.height, plan.forWindow(id), colors)
                    moduleContent?.render(target, pointerX, pointerY, partialTick, onlyWindow = id)
                    tabHost.pageSurface.render(gui, client.font, pointerX, pointerY, onlyWindow = id)
                    renderWindowSlots(gui, mouseX, mouseY, stock, hover = false)
                    runtime?.renderBaseSlotControls(target, pointerX, pointerY, onlyWindow = id)
                    titles.render(gui, client.font, pointerX, pointerY, raised, owner, rows, { colors },
                        renderRaisedInventory = {
                            if (raised == id) runtime?.renderInventoryHover(target, ModuleInventoryHoverPart.BACKGROUND, pointerX, pointerY, partialTick)
                            else tabHost.pageSurface.renderHover(gui, pointerX, pointerY)
                            renderWindowSlots(gui, mouseX, mouseY, stock, hover = true)
                            if (raised == id) runtime?.renderInventoryHover(target, ModuleInventoryHoverPart.CONTROLS, pointerX, pointerY, partialTick)
                        }, onlyWindow = view.instanceId)
                }
            }
            if (panel.modulesEditable && protection.enabled) {
                LatticeModuleRenderer.renderEditing(gui, screen.width, screen.height, panel.ui.selectedModule)
                CarriedTabRenderer.renderPreview(gui, carriedTabs)
            }
            panel.renderInPlace(gui, client.font, if (owner == UiSurface.IN_PLACE) mouseX else Int.MIN_VALUE,
                if (owner == UiSurface.IN_PLACE) mouseY else Int.MIN_VALUE, partialTick)
            panel.render(gui, client.font, if (owner == UiSurface.MANAGEMENT) mouseX else Int.MIN_VALUE,
                if (owner == UiSurface.MANAGEMENT) mouseY else Int.MIN_VALUE, partialTick, hostAddTooltips = true)
            // Our panel can be painted in Post even when Render.Pre canceled the native
            // Screen.renderWithTooltip pass. Stage its current row hint in the same L60 queue.
            if (owner == UiSurface.MANAGEMENT) panel.addRowTooltipAt(pointerX, pointerY)?.let { hint ->
                tooltips.enqueue({ !disposed && pointerSurface(pointerX, pointerY) == UiSurface.MANAGEMENT &&
                    panel.addRowTooltipAt(pointerX, pointerY) === hint }, Runnable {
                    gui.renderTooltip(client.font, hint.toCharSequence(client), DefaultTooltipPositioner.INSTANCE, mouseX, mouseY)
                })
            }
            WindowComposition.banners(gui, client.font, screen.width, screen.height, performance.isRecording,
                notice?.takeIf { protection.enabled && Util.getMillis() < noticeUntil }, warningKey()?.takeIf { protection.enabled })
            taskbar.render(gui, client.font, pointerX, pointerY)
            panel.renderPopup(gui, if (owner == UiSurface.POPUP) mouseX else Int.MIN_VALUE,
                if (owner == UiSurface.POPUP) mouseY else Int.MIN_VALUE, partialTick)
            if (!panel.paletteOpen) CarriedTabRenderer.renderPopup(gui, client.font, carriedTabs, pointerX, pointerY)
        } finally { gui.pose().popPose() }
        gui.flush()
    }

    fun renderPost(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        if (disposed) return
        renderOverlay(gui, mouseX, mouseY, partialTick)
    }

    fun finishUiFrame(gui: GuiGraphics, mouseX: Int, mouseY: Int) {
        try {
            performance.measure(UiMeasurementStage.SCREEN_TAIL) {
                if (!live()) { tooltips.clear(); return }
                if (protection.enabled) titles.queueName(gui, client.font, tooltips, pointerX, pointerY, mouseX, mouseY) { pointerSurface(pointerX, pointerY) }
                carriedTabs.tooltipAt(pointerX, pointerY)?.let { lines ->
                    tooltips.enqueue(lines, { carriedTabs.tooltipAt(pointerX, pointerY) == lines },
                        Runnable { CarriedTabRenderer.renderTooltip(gui, client.font, lines, mouseX, mouseY) })
                }
                tabHost.pageSurface.tooltip(pointerX, pointerY)?.let { hint ->
                    tooltips.enqueue(listOf(hint), { tabHost.pageSurface.tooltip(pointerX, pointerY) == hint },
                        Runnable { gui.renderTooltip(client.font, hint, mouseX, mouseY) })
                }
                if (carriedTabs.popupBounds == null && pointerSurface(pointerX, pointerY) in setOf(UiSurface.IN_PLACE, UiSurface.POPUP)) panel.inPlaceTooltip(pointerX, pointerY)?.let { hint ->
                    tooltips.enqueue(listOf(hint), { !disposed && carriedTabs.popupBounds == null && pointerSurface(pointerX, pointerY) in setOf(UiSurface.IN_PLACE, UiSurface.POPUP) &&
                        panel.inPlaceTooltip(pointerX, pointerY) == hint }, Runnable { gui.renderTooltip(client.font, hint, mouseX, mouseY) })
                }
                if (panel.paletteOpen || com.nullsora.latticeui.api.client.recipe.RecipeFillOverlay.blocks(screen)) tooltips.clear()
                else {
                    renderingOwnTooltip = true
                    try {
                        if (!taskbar.finishHover(gui, client.font, tooltips, pointerX, pointerY) && !tooltips.render(gui))
                            moduleContent?.runtime?.renderTooltips()
                    } finally { renderingOwnTooltip = false }
                }
                if (renderFrame.claimCursor()) bridge.`latticeui$renderUiCursor`(gui, mouseX, mouseY)
            }
        } finally { performance.endFrame() }
    }

    /** Called only for an actual native page/ghost tooltip submission, after vanilla's
     * visibility/hover/ghost checks. An empty book callback must not replace slot content. */
    fun queueNativeTooltip(lines: List<Component>, render: Runnable) {
        tooltips.enqueue(lines, { !disposed && !blocksNativeTooltip() && menu.carried.isEmpty }, render)
    }

    fun queueSlotTooltip(slot: Slot?, render: Runnable) {
        tooltips.enqueue({ !disposed && slot != null && slot.isActive && session.mode == LayoutMode.USE && !inputBlocked() &&
            !overlayAt(pointerX, pointerY) && menu.carried.isEmpty &&
            moduleContent?.runtime?.isSlotControlAt(pointerX, pointerY) != true &&
            when {
                hoverOwnsPointer(pointerX, pointerY) -> renderFrame.stockInputAllowed && hoverSlotAt(pointerX, pointerY) === slot
                isHoverSlot(slot) -> false
                isBankSlot(slot) -> protection.enabled && slotHit(slot, pointerX, pointerY)
                else -> !nativeBodyHidden() && renderFrame.nativeStockVisible &&
                    (!protection.enabled || !session.hasVisibleModuleAt(pointerX, pointerY))
            } }, render)
    }

    /** Keep the native tooltip/positioner, but stage only the effective visible hover in L60.
     * Screen's deferred pass precedes Post; our sole native cursor tail follows both. */
    fun renderDeferredTooltip(gui: GuiGraphics, lines: List<FormattedCharSequence>, render: Runnable) {
        if (disposed) { render.run(); return }
        val owner = pointerSurface(pointerX, pointerY)
        val widgets = when (owner) {
            UiSurface.MANAGEMENT -> panelButtons
            else -> emptyList()
        }
        // Native render hover includes scissoring and disabled-widget hints; isMouseOver also
        // requires active=true and would incorrectly discard those native queued tooltips.
        val ours = widgets.any { it.visible && it.isHovered && it.tooltip?.toCharSequence(client) === lines }
        if (!ours && (session.mode == LayoutMode.EDIT || inputBlocked() || moduleOwnsPointer(pointerX, pointerY))) return
        tooltips.enqueue({ !disposed && pointerSurface(pointerX, pointerY) == owner && owner != UiSurface.BANNER &&
            if (ours) widgets.any { it.visible && it.isHovered && it.tooltip?.toCharSequence(client) === lines }
            else session.mode == LayoutMode.USE && !inputBlocked() && !moduleOwnsPointer(pointerX, pointerY) }, render)
    }

    private fun showNotice(key: String) { notice = Component.translatable(key); noticeUntil = Util.getMillis() + 4000 }

    private fun rebuildWidgets(passive: Boolean = false) {
        if (disposed) return
        updateMeasurementPhase()
        performance.measure(UiMeasurementStage.WIDGET_REBUILD) { rebuildWidgetsContent(passive) }
    }

    private fun rebuildWidgetsContent(passive: Boolean) {
        if (!passive) {
            moduleContent?.runtime?.synchronizeVisibility()
            clearNativeFocus()
            refreshDisplay()
            bridge.`latticeui$removeSharedWidget`(panel.inPlaceNarration)
        }
        fun retire(button: Button) {
            if (passive && button.visible) button.tooltip?.toCharSequence(client)?.let {
                (screen as SharedOverlayTooltipAccess).`latticeui$discardSharedTooltip`(it)
            }
            bridge.`latticeui$removeSharedWidget`(button)
        }
        panelButtons.forEach(::retire)
        panelButtons.clear()
        taskbar.resize(screen)
        panel.rebuild(screen.width, screen.height, if (protection.enabled && warningKey() != null) 19 else 0, taskbar.gear) { button ->
            bridge.`latticeui$addSharedWidget`(button)
            button.also(panelButtons::add)
        }
        if (!passive) bridge.`latticeui$addSharedWidget`(panel.inPlaceNarration)
        if (carriedTabs.narration !in screen.children()) bridge.`latticeui$addSharedWidget`(carriedTabs.narration)
        publishGeometry()
    }

    private fun publishGeometry() {
        val publisher = areaPublisher ?: return
        if (disposed) return
        updateMeasurementPhase()
        publisher.publish(screen.width, HostViewport.fullHeight(screen), panel.sharedDisplayModules(), panel.externalOccupiedBounds, taskbar.exclusion, protection.enabled)
    }

    private enum class ExitSave { IMMEDIATE, NEXT_TICK }

    private fun saveExit() {
        editPersistence.saveOnExit()
        showExitWarning()
    }

    private fun showExitWarning() {
        // A deferred old environment's warning must not surface in a new player's/world's UI.
        if (client.player === player && client.level === world && client.connection?.connection === connection)
            warningKey()?.let { client.gui.setOverlayMessage(Component.translatable(it), false) }
    }

    private fun dispose(notifyServer: Boolean, preserveRestore: Boolean = true, saveBoundary: ExitSave = ExitSave.IMMEDIATE) {
        areaPublisher?.close(); areaPublisher = null
        moduleContent?.close(); moduleContent = null
        if (disposed) return
        if (performance.isRecording)
            performance.stop("shared overlay disposed", measurementDimensions(), session.layoutMetrics, session.visibleModuleViews.size, session.mode)
        taskbar.cancel()
        carriedTabs.retireForHostClose()
        if (preserveRestore || CarriedContainerAccess.ownsInteractions(menu)) cancelGesture()
        routing.close()
        capturedButton = null
        // close() retires panel widgets and nulls their Tooltip. Preserve those identities
        // first, so relinquishing this same Screen cannot display an already-queued UI hint.
        val widgets = panelButtons.toList()
        widgets.forEach { button ->
            button.tooltip?.toCharSequence(client)?.let { (screen as SharedOverlayTooltipAccess).`latticeui$discardSharedTooltip`(it) }
        }
        tooltips.clear()
        panel.close(clearHostFocus = false)
        pending = null
        pendingSavedRestore = 0L
        session.cancelInput()
        endPages(pageGroups.accesses.keys, true, notifyServer, cancelNative = false, rebuild = false,
            preservePresentation = preserveRestore && !notifyServer, restore = preserveRestore && notifyServer && nativeShapeValid)
        session.close()
        // Unowned relinquishment must not reset the native gesture/hover: this same key or
        // release may still need its original native target. Remove ONLY our widgets/focus.
        widgets.forEach { button ->
            button.tooltip?.toCharSequence(client)?.let { (screen as SharedOverlayTooltipAccess).`latticeui$discardSharedTooltip`(it) }
            button.setTooltip(null)
            bridge.`latticeui$removeSharedWidget`(button)
        }
        panelButtons.clear()
        nativePointer.retire()
        bridge.`latticeui$removeSharedWidget`(panel.inPlaceNarration)
        carriedTabs.retire()
        bridge.`latticeui$removeSharedWidget`(carriedTabs.narration)
        rendering = false; renderingDeferredSlots = false
        display = InventorySlotDisplay(emptyList())
        disposed = true
        interactions.close()
        CarriedContainerClientState.detach(carriedView)
        if (current === this) current = null
        if (saveBoundary == ExitSave.NEXT_TICK) geometryExitSaves += this else saveExit()
    }

    companion object {
        private var current: SharedOverlayHost? = null
        // Only geometry/init-forced exits, never failed writes. Each original host keeps its
        // original session/store/player/environment until one attempt on the next Post tick.
        private val geometryExitSaves = mutableListOf<SharedOverlayHost>()
        private class PendingInitialization(val screen: AbstractContainerScreen<*>, client: Minecraft) {
            private val player = requireNotNull(client.player)
            private val menu = screen.menu
            private val world = client.level
            private val connection = client.connection?.connection
            // Init/resize must not canonicalize a singleplayer path (toRealPath performs IO).
            // The exact integrated server fixes its world root; multiplayer identity is the
            // requested endpoint already held in memory, including transfer connections.
            private val singleplayer = client.hasSingleplayerServer()
            private val integratedServer = client.singleplayerServer
            private val endpoint = if (singleplayer) null
                else ClientTransferLayoutScope.endpointFor(connection, client.currentServer?.ip)

            fun isCurrent(client: Minecraft): Boolean = client.screen === screen && client.player === player &&
                client.level === world && client.connection?.connection === connection && connection?.isConnected == true &&
                player.containerMenu === menu && player.isAlive && !player.isRemoved &&
                CarriedContainerClientState.allowsAccessMode(client) && client.hasSingleplayerServer() == singleplayer &&
                client.singleplayerServer === integratedServer && (singleplayer ||
                    ClientTransferLayoutScope.endpointFor(connection, client.currentServer?.ip) == endpoint) &&
                CarriedContainerAccess.hasNativeShape(menu) && NativeProtectionRegions.supportedSharedOverlayGeometry(
                    UiRect(screen.guiLeft.toDouble(), screen.guiTop.toDouble(), screen.xSize.toDouble(), screen.ySize.toDouble()))
        }
        private var pendingInitialization: PendingInitialization? = null
        @JvmStatic fun hasPendingInitialization(screen: Screen): Boolean = pendingInitialization?.screen === screen

        private fun createHost(screen: AbstractContainerScreen<*>, exiting: List<SharedOverlayHost> = emptyList()) {
            val diagnostic = UiPerformanceRecording.beginHostAttach(screen)
            var attached = false
            try {
            current = SharedOverlayHost(screen, exiting)
            CarriedContainerClientState.enterLayoutScope(current!!.scope)
            CarriedContainerClientState.attach(current!!.carriedView)
            current!!.initializeRestoration()
            current!!.synchronizeGeometry(force = true)
            current!!.attachModuleContent()
            current!!.nativePageInstalled()
            attached = true
            } finally { UiPerformanceRecording.endHostAttach(screen, diagnostic, attached) }
        }

        @JvmStatic fun find(screen: Screen): SharedOverlayHost? = current?.takeIf { !it.disposed && it.screen === screen }
        @JvmStatic fun initialized(screen: Screen) {
            if (!NativeScreenLifecycle.mayAttach(screen)) return
            val client = Minecraft.getInstance()
            pendingInitialization = null
            val eligibleHostScreen = screen is AbstractContainerScreen<*> && screen.menu !is net.minecraft.world.inventory.InventoryMenu &&
                screen !is LatticeInventoryScreen && screen !is net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
            if (!eligibleHostScreen || !CarriedContainerClientState.allowsAccessMode(client)) return
            if (client.player?.containerMenu !== screen.menu || !CarriedContainerAccess.hasNativeShape(screen.menu)) return
            if (!NativeProtectionRegions.supportedSharedOverlayGeometry(UiRect(screen.guiLeft.toDouble(), screen.guiTop.toDouble(), screen.xSize.toDouble(), screen.ySize.toDouble()))) return
            if (current?.screen !== screen) {
                current?.dispose(true, saveBoundary = ExitSave.NEXT_TICK)
                if (geometryExitSaves.isNotEmpty()) {
                    // No new LayoutStore.open may capture either predecessor file yet. Init.Post
                    // can precede screen installation; validate this exact actor on Post tick.
                    pendingInitialization = PendingInitialization(screen, client)
                    return
                }
                createHost(screen)
                return
            }
            current?.synchronizeGeometry(force = true)
        }
        @JvmStatic fun removed(screen: Screen) {
            NativeScreenLifecycle.removed(screen)
            if (pendingInitialization?.screen === screen) pendingInitialization = null
            find(screen)?.let { it.dispose(!it.lifecycleLost()) }
            if (current?.screen === screen) current = null
        }
        internal fun nativePageReturned(screen: Screen) {
            initialized(screen) // Includes an already-initialized native Screen: no Init.Post needed.
            find(screen)?.nativePageInstalled()
        }
        @JvmStatic fun tick() {
            // Consume both actors once. A removed/replaced screen is never constructed later,
            // and a failed old save is never enqueued again.
            val retired = geometryExitSaves.toList()
            geometryExitSaves.clear()
            val next = pendingInitialization
            pendingInitialization = null
            if (next?.isCurrent(Minecraft.getInstance()) == true) createHost(next.screen, retired)
            else {
                LayoutPresentationPersistence.settleExits(retired.map { it.editPersistence })
                retired.forEach { it.showExitWarning() }
            }
            current?.let { host ->
                host.restoreSavedContainers()
                if (!host.disposed) {
                    if (!host.session.hasInputConsumption && !host.panel.hasPointerCapture &&
                        !host.carriedTabs.hasPointerCapture && host.persistCommitted())
                        host.rebuildWidgets()
                    else host.panel.refreshAddPage { host.rebuildWidgets(passive = true) }
                }
            }
        }
    }
}

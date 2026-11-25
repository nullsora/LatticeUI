package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.LatticeUIClientConfig
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.client.interaction.CarriedTabControls.Destination
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.rendering.CarriedTabRow
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.menu.NativeMenuAccess
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.network.chat.Component

/** The same live geometry, group operations and collection projection for both native Screens. */
internal class CarriedTabHost(
    private val layout: LayoutSession,
    private val groups: CarriedContainerTabs,
    private val persistence: () -> LayoutPresentationPersistence,
    private val viewport: () -> UiRect,
    private val enabled: () -> Boolean,
    private val editing: () -> Boolean,
    private val busy: () -> Boolean,
    private val inputRevision: () -> Long,
    private val valid: (State) -> Boolean,
    pointerOwner: (Double, Double) -> UiSurface?,
    focus: (AbstractWidget) -> Unit,
    private val close: (CarriedPageId) -> Unit,
    private val selected: () -> Unit,
    private val organized: (Boolean) -> Unit,
    untitledClick: (String) -> Unit = {},
    keyboardAvailable: () -> Boolean = { true },
) {
    val controls = CarriedTabControls(
        ::snapshot, pointerOwner, ::select, ::closePage, ::preview, ::commit, focus, untitledClick, keyboardAvailable,
    )

    fun collectionTokens(): List<Long> = if (!enabled()) emptyList() else
        groups.eligibleTokens(LatticeUIClientConfig.collectBackgroundPages)

    fun firstSlots(nativeSlotCount: Int): Map<String, Int> =
        groups.currentAccesses.mapValues { (_, state) -> nativeSlotCount + state.bankId * NativeMenuAccess.SLOT_COUNT }

    private fun snapshot(): CarriedTabControls.Snapshot {
        val available = enabled()
        val views = if (available) layout.visibleModuleViews else emptyList()
        val presented = views.mapNotNull { view ->
            val bounds = view.displayBounds ?: return@mapNotNull null
            val group = groups.group(view.instanceId) ?: return@mapNotNull null
            val variant = view.variantId ?: return@mapNotNull null
            val pages = group.pages.map { id ->
                val state = requireNotNull(groups.page(id))
                val source = state.sourceInventoryIndex
                val stack = groups.sourceAppearance(id)
                val name = if (state.kind == CarriedKind.ENDER) Component.translatable("container.enderchest")
                    else stack?.hoverName ?: Component.translatable(view.type.titleTranslationKey)
                CarriedTabControls.Page(id, name, sourceName(source), icon = stack)
            }
            val projectedTitle = if (variant != "titled")
                layout.carriedTitledBounds(group.instanceId)?.copy(height = CarriedTabRow.HEIGHT) else null
            CarriedTabControls.Group(group.instanceId, bounds, variant, variant == "titled", pages, group.current, projectedTitle)
        }
        return CarriedTabControls.Snapshot(presented, viewport(), available && editing(), !available || busy(), inputRevision())
    }

    private fun select(page: CarriedPageId) {
        if (!enabled() || busy() || groups.page(page)?.let(valid) != true ||
            groups.groupForPage(page)?.current == page) return
        val group = groups.groupForPage(page) ?: return
        if (groups.select(page) { persistence().saveTarget(group.instanceId) }) selected()
        else organized(false)
    }

    private fun closePage(page: CarriedPageId) {
        if (enabled() && !busy() && groups.page(page)?.let(valid) == true) close(page)
    }

    private fun visible(id: String): Boolean =
        groups.group(id)?.pages?.all { groups.page(it)?.let(valid) == true } == true

    private fun plan(request: CarriedTabControls.DropRequest): CarriedContainerTabs.MovePlan? {
        if (!enabled() || !editing() || busy()) return null
        val group = groups.groupForPage(request.pageId)?.takeIf { it.instanceId == request.sourceGroupId } ?: return null
        val variant = layout.captureCarriedContainerPresentation(group.instanceId)?.variantId ?: return null
        // An untitled single page owns its whole content gesture, but this is not the
        // generic module drag path (that path never attempts a merge).
        val source = if (variant == "untitled" && group.pages.size == 1)
            CarriedContainerTabs.MoveSource.Module(group.instanceId) else CarriedContainerTabs.MoveSource.Page(request.pageId)
        val destination = when (val hit = request.destination) {
            is Destination.Insert -> CarriedContainerTabs.MoveDestination.Insert(hit.groupId, hit.index)
            is Destination.Place -> CarriedContainerTabs.MoveDestination.Place(hit.left, hit.top)
            Destination.DetachNearby -> CarriedContainerTabs.MoveDestination.DetachNearby
        }
        return groups.previewMove(source, destination, ::visible)
    }

    private fun preview(request: CarriedTabControls.DropRequest): CarriedTabControls.Preview? =
        plan(request)?.let { CarriedTabControls.Preview(it.bounds, it.addsTitle) }

    private fun commit(request: CarriedTabControls.DropRequest) {
        val candidate = plan(request) ?: return
        organized(groups.commitMove(candidate, persistence()::saveCarriedTabEdit, ::visible))
    }

    private fun sourceName(index: Int): Component = if (index < 9)
        Component.translatable("screen.latticeui.carried_tabs.source.hotbar", index + 1)
    else Component.translatable("screen.latticeui.carried_tabs.source.inventory", index / 9, index % 9 + 1)
}

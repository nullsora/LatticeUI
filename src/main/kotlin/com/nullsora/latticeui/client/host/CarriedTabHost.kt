package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.LatticeUIClientConfig
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.client.interaction.CarriedTabControls.Destination
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.rendering.CarriedTabRow
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.menu.NativeMenuAccess
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.level.block.ShulkerBoxBlock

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
    keyboardAvailable: () -> Boolean = { true },
    private val title: (String) -> ModuleTitle? = { null },
    canOrganize: () -> Boolean = editing,
    organizingChanged: (Boolean) -> Unit = {},
) {
    val controls = CarriedTabControls(
        ::snapshot, pointerOwner, ::select, ::closePage, ::preview, ::commit, focus, keyboardAvailable,
        canOrganize, organizingChanged,
    )
    val organizing: Boolean get() = controls.organizing
    val capturedGroupId: String? get() = controls.capturedGroupId

    fun collectionTokens(): List<Long> = if (!enabled()) emptyList() else
        groups.eligibleTokens(LatticeUIClientConfig.collectBackgroundPages)

    fun recipeMaterialTokens(): List<Long> = if (!enabled()) emptyList() else
        groups.eligibleTokens(LatticeUIClientConfig.supplyBackgroundPages)

    fun firstSlots(nativeSlotCount: Int): Map<String, Int> =
        groups.currentAccesses.mapValues { (_, state) -> nativeSlotCount + state.bankId * NativeMenuAccess.SLOT_COUNT }

    /** Match the bound tab appearance even if native stock arrives ahead of its access invalidation. */
    fun shulkerColors(): Map<String, Int> = groups.currentAccesses.filterValues { it.kind == CarriedKind.SHULKER }
        .mapValues { (_, access) ->
            val appearance = groups.sourceAppearance(CarriedPageId(access.epoch, access.token))
            (appearance?.let { ShulkerBoxBlock.getColorFromItem(it.item) }?.textureDiffuseColor ?: 0x9966B3) or 0xFF000000.toInt()
        }

    private fun snapshot(): CarriedTabControls.Snapshot {
        val available = enabled()
        val views = if (available) layout.visibleModuleViews else emptyList()
        val presented = views.mapNotNull { view ->
            val bounds = view.displayBounds ?: return@mapNotNull null
            val content = view.contentBounds ?: return@mapNotNull null
            val group = groups.group(view.instanceId) ?: return@mapNotNull null
            val variant = view.variantId ?: return@mapNotNull null
            val pages = group.pages.map { id ->
                val state = requireNotNull(groups.page(id))
                val stack = groups.sourceAppearance(id)
                val name = if (state.kind == CarriedKind.ENDER) Component.translatable("container.enderchest")
                    else stack?.hoverName ?: Component.translatable(view.type.titleTranslationKey)
                CarriedTabControls.Page(id, name, sourceName(state.source), icon = stack)
            }
            val projectedTitle = if (view.titleDisplay == ModuleTitleDisplay.ON_HOVER)
                layout.carriedTitledBounds(group.instanceId)?.copy(height = CarriedTabRow.HEIGHT) else null
            CarriedTabControls.Group(group.instanceId, bounds, variant, view.titleDisplay, pages, group.current,
                title(group.instanceId), content, projectedTitle)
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
        if (!enabled() || (!organizing && !editing()) || busy()) return null
        if (groups.groupForPage(request.pageId)?.instanceId != request.sourceGroupId) return null
        val destination = when (val hit = request.destination) {
            is Destination.Insert -> CarriedContainerTabs.MoveDestination.Insert(hit.groupId, hit.index)
            is Destination.Place -> CarriedContainerTabs.MoveDestination.Place(hit.left, hit.top)
            Destination.DetachNearby -> CarriedContainerTabs.MoveDestination.DetachNearby
        }
        return groups.previewMove(CarriedContainerTabs.MoveSource.Page(request.pageId), destination, ::visible)
    }

    private fun preview(request: CarriedTabControls.DropRequest): CarriedTabControls.Preview? =
        plan(request)?.let { CarriedTabControls.Preview(it.bounds, it.addsTitle) }

    private fun commit(request: CarriedTabControls.DropRequest) {
        val candidate = plan(request) ?: return
        organized(groups.commitMove(candidate, persistence()::saveCarriedTabEdit, ::visible))
    }

    private fun sourceName(source: SourceAddress): Component {
        // These are labels for the vanilla player-main layout, not menu slot IDs.
        if (source.domain != CarriedLocations.PLAYER_MAIN) return Component.literal("${source.domain} #${source.position}")
        val position = source.position
        val width = Inventory.getSelectionSize()
        return if (Inventory.isHotbarSlot(position)) Component.translatable("screen.latticeui.carried_tabs.source.hotbar", position + 1)
        else Component.translatable("screen.latticeui.carried_tabs.source.inventory", position / width, position % width + 1)
    }
}

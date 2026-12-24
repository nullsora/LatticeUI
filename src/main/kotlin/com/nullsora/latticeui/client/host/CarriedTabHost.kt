package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.carried.CarriedLocationProviders
import com.nullsora.latticeui.client.LatticeUIClientConfig
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.client.interaction.CarriedTabControls.Destination
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.rendering.ModuleTitle
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.ModuleView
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
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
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
    private val retainPressDuringPaint: () -> Boolean = { false },
    onPagePress: () -> Unit = {},
    onHoverWithdrawn: () -> Unit = {},
) {
    val controls = CarriedTabControls(
        ::snapshot, pointerOwner, ::select, ::closePage, ::preview, ::commit, focus, keyboardAvailable,
        canOrganize, organizingChanged, ::retirePagePress,
        windowAt = { x, y -> layout.windowAt(x, y)?.instanceId },
        activateWindow = { id ->
            enabled() && !busy() && layout.activeWindowId != id && layout.isModuleExpanded(id) &&
                validGroup(id) && layout.activateWindow(id)
        },
    )
    val pageSurface = CarriedPageSurface(layout, groups, enabled, { busy() || controls.hasPointerCapture || controls.popupBounds != null },
        valid, pointerOwner, selected, onPagePress, onHoverWithdrawn)
    private fun retirePagePress(): Int? = pageSurface.retirePress()
    val organizing: Boolean get() = controls.organizing
    val capturedGroupId: String? get() = controls.capturedGroupId

    fun taskbarStack(id: String): ItemStack? =
        groups.group(id)?.current?.let(groups::sourceAppearance)?.takeUnless { it.isEmpty }

    /** The bound source survives minimization and peek, unlike the visible tab row. */
    fun taskbarTooltip(view: ModuleView): List<Component> {
        val title = taskbarStack(view.instanceId)?.hoverName ?: Component.translatable(view.type.titleTranslationKey)
        val count = groups.group(view.instanceId)?.pages?.size ?: 0
        return if (count > 1) listOf(title, Component.translatable("screen.latticeui.taskbar.container_count", count))
            else listOf(title)
    }

    /** A minimized source consumes its shortcut even if the window cannot be restored. */
    fun restoreMinimizedSource(address: SourceAddress, notice: (String) -> Unit = {}): Boolean {
        val page = groups.pageForSource(address) ?: return false
        val id = groups.groupForPage(page)?.instanceId ?: return false
        if (layout.instanceById(id)?.isMinimized != true) return false
        if (!enabled() || layout.mode != LayoutMode.USE || busy()) return true
        if (!validGroup(id)) {
            notice("screen.latticeui.carried_tabs.source_changed")
            return true
        }
        var placed = false
        val restored = groups.restoreAndSelect(page) {
            placed = true
            persistence().saveTarget(id)
        }
        if (!placed) notice("screen.latticeui.carried_container.no_room")
        else {
            if (restored) selected()
            organized(restored)
        }
        return true
    }

    /** A hovered source keeps the old direct shortcut. Otherwise discover physical carrying
     * positions, irrespective of whether this menu projects a Slot for any of them. */
    fun sourceKey(player: Player, slot: Slot?, x: Double, y: Double, available: () -> Boolean,
        toggle: (SourceAddress) -> Unit, notice: (String) -> Unit,
    ): Boolean {
        if (!enabled() || layout.mode != LayoutMode.USE || busy() || !available()) return false
        fun choose(address: SourceAddress) {
            if (!restoreMinimizedSource(address, notice)) toggle(address)
        }
        val hit = slot?.let { carriedSourceAddress(player, it) }
        if (hit != null && (groups.pageForSource(hit) != null ||
                CarriedLocations.resolve(player, hit)?.let { layout.carriedSourceCandidate(hit, it.stack) } != null)) {
            choose(hit)
            return true
        }
        if (hit == null && slot != null && CarriedKind.of(slot.item) != null) {
            notice("screen.latticeui.carried_container.illegal_source")
            return true
        }

        data class Choice(val ref: ItemStack, val stack: ItemStack, val candidate: CarriedSourceCandidate,
            val page: CarriedPageId?, val row: CarriedTabControls.SourceChoice)
        val enderOpen = groups.accesses.values.any { it.kind == CarriedKind.ENDER }
        val choices = CarriedLocations.discover(player).sortedBy { it.address.domain == CarriedLocations.PLAYER_MAIN }.mapNotNull { located ->
            val address = located.address
            val stack = located.stack
            val candidate = layout.carriedSourceCandidate(address, stack) ?: return@mapNotNull null
            if (candidate.kind != CarriedKind.EXTENSION && !candidate.kind.acceptsSource(address, stack)) return@mapNotNull null
            val page = groups.pageForSource(address)
            if (candidate.kind == CarriedKind.ENDER && enderOpen && page == null) return@mapNotNull null
            val action = when {
                page == null -> "source_open"
                groups.groupForPage(page)?.let { layout.instanceById(it.instanceId)?.isMinimized } == true -> "source_restore"
                else -> "source_close"
            }
            val label = CarriedTabControls.text(action, stack.hoverName, sourceName(address))
            Choice(stack, stack.copy(), candidate, page, CarriedTabControls.SourceChoice(address, label, page != null))
        }.associateBy { it.row.address }
        return controls.openSources(x, y, choices.values.map(Choice::row), available) { address ->
            val choice = choices.getValue(address)
            val stack = CarriedLocations.resolve(player, address)?.stack
            if (!enabled() || layout.mode != LayoutMode.USE || busy() || !available()) return@openSources
            if (stack == null || stack !== choice.ref || !ItemStack.matches(stack, choice.stack) ||
                choice.candidate != layout.carriedSourceCandidate(address, stack) || choice.page != groups.pageForSource(address)) {
                notice("screen.latticeui.carried_tabs.source_changed")
                return@openSources
            }
            choose(address)
        }
    }

    fun collectionTokens(): List<Long> = if (!enabled()) emptyList() else
        groups.eligibleTokens(LatticeUIClientConfig.collectBackgroundPages, valid)

    fun recipeMaterialTokens(): List<Long> {
        if (!enabled()) return emptyList()
        return groups.eligibleTokens(LatticeUIClientConfig.supplyBackgroundPages, valid)
    }

    fun firstSlots(nativeSlotCount: Int): Map<String, Int> {
        pageSurface.project()
        return groups.currentAccesses.filterValues { it.kind != CarriedKind.EXTENSION }
            .mapValues { (_, state) -> nativeSlotCount + state.bankId * NativeMenuAccess.SLOT_COUNT }
    }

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
            CarriedTabControls.Group(group.instanceId, bounds, variant, view.titleDisplay, pages, group.current,
                title(group.instanceId), content)
        }
        return CarriedTabControls.Snapshot(presented, viewport(), available && editing(), !available || busy(), inputRevision(),
            retainPressDuringPaint = available && retainPressDuringPaint())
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

    fun validGroup(id: String): Boolean =
        groups.group(id)?.pages?.all { groups.page(it)?.let(valid) == true } == true

    private fun plan(request: CarriedTabControls.DropRequest): CarriedContainerTabs.MovePlan? {
        if (!enabled() || (!organizing && !editing()) || busy()) return null
        if (groups.groupForPage(request.pageId)?.instanceId != request.sourceGroupId) return null
        val destination = when (val hit = request.destination) {
            is Destination.Insert -> CarriedContainerTabs.MoveDestination.Insert(hit.groupId, hit.index)
            is Destination.Place -> CarriedContainerTabs.MoveDestination.Place(hit.left, hit.top)
            Destination.DetachNearby -> CarriedContainerTabs.MoveDestination.DetachNearby
        }
        return groups.previewMove(CarriedContainerTabs.MoveSource.Page(request.pageId), destination, ::validGroup)
    }

    private fun preview(request: CarriedTabControls.DropRequest): CarriedTabControls.Preview? =
        plan(request)?.let { CarriedTabControls.Preview(it.bounds, it.addsTitle) }

    private fun commit(request: CarriedTabControls.DropRequest) {
        val candidate = plan(request) ?: return
        organized(groups.commitMove(candidate, persistence()::saveCarriedTabEdit, ::validGroup))
    }

    private fun sourceName(source: SourceAddress): Component {
        // These are labels for the vanilla player-main layout, not menu slot IDs.
        when (source.domain) {
            CarriedLocationProviders.PLAYER_OFFHAND -> return Component.translatable("screen.latticeui.carried_tabs.source.offhand")
            CarriedLocationProviders.PLAYER_CHEST -> return Component.translatable("screen.latticeui.carried_tabs.source.chest")
            CarriedLocations.PLAYER_MAIN -> Unit
            else -> return Component.literal(buildString {
                append(source.domain)
                if (source.qualifier.isNotEmpty()) append(" / ").append(source.qualifier)
                append(" #").append(source.position.toLong() + 1)
            })
        }
        val position = source.position
        val width = Inventory.getSelectionSize()
        return if (Inventory.isHotbarSlot(position)) Component.translatable("screen.latticeui.carried_tabs.source.hotbar", position + 1)
        else Component.translatable("screen.latticeui.carried_tabs.source.inventory", position / width, position % width + 1)
    }
}

package com.nullsora.latticeui.client.session
import com.nullsora.latticeui.api.client.carried.ClientCarriedContainers
import com.nullsora.latticeui.client.actions.carried.PreparedCarriedRestore
import com.nullsora.latticeui.client.actions.carried.PreparedCarriedView
import com.nullsora.latticeui.client.actions.carried.RestoredCarriedViews
import com.nullsora.latticeui.layout.CarriedContainerPlacement
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModulePresentation
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.ItemStack

/** Local presentation only. The action owner alone decides Ready/BatchReady/Close.
 * A tentative candidate owns exact live bindings; only an accepted manual Open may settle a preference. */
internal class CarriedPresentationTransaction(
    private val session: LayoutSession,
    private val persistence: LayoutPresentationPersistence,
    private val tabs: CarriedContainerTabs,
) {
    data class OpenRequest(val requestId: Long, val source: SourceAddress, val stack: ItemStack,
        val kind: CarriedKind, val placement: CarriedContainerPlacement, val family: ResourceLocation? = null)

    /** Facts are read lazily: neither prepare nor a cached source check grants future validity. */
    fun prepareOpen(grant: CarriedAccessModel.State, source: (SourceAddress) -> ItemStack?,
        request: () -> OpenRequest?, available: () -> Boolean, noRoom: () -> Unit): PreparedCarriedView? {
        if (!available() || !validSource(grant, source) || !tabs.canActivate(grant)) return null
        val opening = request() ?: return null
        val sourceAtPrepare = source(grant.source)?.copy() ?: return null
        fun requestMatches(): Boolean = request() === opening &&
            opening.requestId == grant.requestId && opening.source == grant.source &&
            opening.kind == grant.kind && opening.family == grant.descriptor?.family && opening.placement.type == tabs.typeFor(grant)
        if (!requestMatches() || !ItemStack.matches(opening.stack, sourceAtPrepare)) return null
        fun current(): Boolean = available() && validSource(grant, source) && requestMatches() &&
            ItemStack.matches(sourceAtPrepare, source(grant.source) ?: ItemStack.EMPTY)
        fun currentAfterReady(): Boolean = if (grant.kind != CarriedKind.EXTENSION) current() else {
            // Ready may initialize upstream per-stack data. Only the exact owner's matching
            // Ready stock can reach this stage; pre-Ready still verifies the full original stack.
            available() && requestMatches() && validSource(grant, source) &&
                source(grant.source)?.let { it.item == sourceAtPrepare.item && it.count == sourceAtPrepare.count } == true
        }
        val preference = persistence.recentlyClosed(opening.placement.type)
        val original = opening.placement
        val placement = original.takeIf { tabs.supportsDisplay(grant, it.variantId, it.size) }
            ?: session.planCarriedContainerOpen(type = original.type, preferred = preference,
                supportsDisplay = { variant, size -> tabs.supportsDisplay(grant, variant, size) })
        if (placement == null) { noRoom(); return null }
        return preparePlacement(placement, grant, tabAppearance(sourceAtPrepare), ::current, ::currentAfterReady, noRoom, preference)
    }

    /** Match only fresh grants at their original direct source, then place the valid subset as one group. */
    fun prepareRestore(grants: List<CarriedAccessModel.State>, source: (SourceAddress) -> ItemStack?,
        available: () -> Boolean): PreparedCarriedRestore {
        val records = persistence.presentations
        val revision = session.restoreResetRevision
        val sourceAtPrepare = grants.filter { it.status == 0 && validSource(it, source) }
            .mapNotNull { grant -> source(grant.source)?.copy()?.let { grant to it } }
        val added = mutableListOf<CarriedAccessModel.State>()
        var attempted = false
        return PreparedCarriedRestore(commit = {
            if (attempted) RestoredCarriedViews() else {
                attempted = true
                if (!available() || revision != session.restoreResetRevision) RestoredCarriedViews() else {
                    val stillSaved = records.filter { it in persistence.presentations }
                    val eligible = sourceAtPrepare.filter { (grant, stack) ->
                        tabs.canActivate(grant) && validSource(grant, source) &&
                            ItemStack.matches(stack, source(grant.source) ?: ItemStack.EMPTY)
                    }.map { (grant, stack) -> CarriedContainerTabs.Page(grant, tabAppearance(stack)) }
                    var noRoom = false
                    try {
                        RestoredCarriedViews(tabs.restore(stillSaved, eligible) { noRoom = true }, noRoom)
                    } finally {
                        // Also own any exact pages placed before a later group failed to project.
                        added += eligible.mapNotNull { page -> page.access.takeIf { tabs.page(page.id) === it } }
                    }
                }
            }
        }, rollback = {
            attempted = true
            for (grant in added) removeCandidate(grant)
            added.clear()
        })
    }

    fun collapse(revoke: (CarriedAccessModel.State, Boolean) -> Boolean): Boolean =
        retire(session.collapsedCarriedContainerIds.flatMap { tabs.group(it)?.pages.orEmpty() },
            rememberPosition = true, revoke = revoke)

    /** Revoke each access before it becomes an idle position. Disk writes belong to the caller's safe boundary. */
    fun retire(ids: Iterable<CarriedPageId>, rememberPosition: Boolean, preserveDisplay: Boolean = false,
        revoke: (CarriedAccessModel.State, Boolean) -> Boolean): Boolean {
        var retired = false
        for (id in ids) {
            val grant = tabs.page(id) ?: continue
            val hasDisplay = persistence.presentation(grant.source)?.type == tabs.typeFor(grant)
            val retained = revoke(grant, hasDisplay)
            if (tabs.page(id) !== grant) {
                // The request owner already rolled back this tentative page. Its prior
                // display record, if any, did not belong to the page being removed.
                retired = true
                continue
            }
            if (!retained && !preserveDisplay) persistence.forgetPresentation(grant.source)
            retired = tabs.remove(id, rememberPosition) != null || retired
        }
        return retired
    }

    companion object {
        fun validSource(grant: CarriedAccessModel.State, source: (SourceAddress) -> ItemStack?): Boolean {
            if (!CarriedLocations.isKnown(grant.source)) return false
            val stack = source(grant.source) ?: return false
            if (grant.kind == CarriedKind.EXTENSION) return grant.descriptor?.let { descriptor ->
                ClientCarriedContainers.binding(descriptor.family)?.recognizes(grant.source, stack)
            } == true
            return grant.kind.acceptsSource(grant.source, stack)
        }
    }

    private fun preparePlacement(placement: CarriedContainerPlacement, grant: CarriedAccessModel.State,
        sourceAppearance: ItemStack, current: () -> Boolean, currentAfterReady: () -> Boolean,
        noRoom: () -> Unit, preference: ModulePresentation?,
    ): PreparedCarriedView {
        var id: CarriedPageId? = null
        var attempted = false
        var rolledBack = false
        var settlementAttempted = false
        var settled = false
        var consumePositions: (() -> Unit)? = null
        var checkpoint: LayoutSession.TransferCheckpoint? = null
        var candidateRevision: Pair<Long, Long>? = null
        fun bound(): Boolean =
            !rolledBack && id?.let {
                tabs.page(it) === grant && tabs.groupForPage(it)?.let { group ->
                    // A saved minimized group may be reauthorized offscreen, but a tentative
                    // manual Open must still be expanded when Ready settles its preference.
                    group.current == it && session.isCarriedExpanded(group.instanceId)
                } == true
            } == true
        return PreparedCarriedView(commit = {
            if (attempted) false else {
                attempted = true
                val view = if (current() && tabs.canActivate(grant)) {
                    if (preference != null) checkpoint = session.checkpoint()
                    if (preference == null) session.activateCarriedContainer(placement)
                    else session.activateCarriedContainer(placement) { consumePositions = it }
                } else null
                if (view == null) { noRoom(); false } else {
                    id = tabs.activate(view.instanceId, grant, sourceAppearance)
                    if (id == null) {
                        session.endCarriedContainer(view.instanceId, rememberPosition = false)
                        checkpoint?.let(session::restore)
                        noRoom()
                        false
                    } else {
                        if (checkpoint != null) candidateRevision = session.layoutRevision to tabs.revision
                        true
                    }
                }
            }
        }, visible = { current() && bound() }, rollback = {
            if (!rolledBack && !settled) {
                rolledBack = true
                attempted = true
                val restoreGeometry = id?.let(tabs::page) === grant &&
                    candidateRevision == (session.layoutRevision to tabs.revision)
                removeCandidate(grant)
                // Restore the allocator only while no newer layout or tab state can be overwritten.
                // Idle history was never mutated by this candidate.
                if (restoreGeometry) checkpoint?.let(session::restore)
            }
        }, settle = preference?.let { captured ->
            {
                if (settlementAttempted || !currentAfterReady() || !bound()) false else {
                    settlementAttempted = true
                    persistence.settlePreferredOpen(grant, captured).also {
                        settled = it
                        if (it) consumePositions?.invoke()
                    }
                }
            }
        })
    }

    private fun removeCandidate(grant: CarriedAccessModel.State) {
        val id = CarriedPageId(grant.epoch, grant.token)
        if (tabs.page(id) === grant) tabs.remove(id, rememberPosition = false)
    }

    /** Keep appearance components but not the source's container contents. This copy is never used for access checks. */
    private fun tabAppearance(source: ItemStack): ItemStack = source.copyWithCount(1).apply {
        remove(DataComponents.CONTAINER)
    }
}

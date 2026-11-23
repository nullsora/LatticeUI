package com.nullsora.latticeui.client.session


import com.nullsora.latticeui.client.actions.carried.PreparedCarriedView
import com.nullsora.latticeui.layout.CarriedContainerPlacement
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.menu.NativeMenuAccess
import net.minecraft.world.item.ItemStack

/** Local presentation only. The action owner alone decides Ready/BatchReady/Close.
 * Each rollback owns only its exact binding and versioned presentation write. */
internal class CarriedPresentationTransaction(
    private val session: LayoutSession,
    private val persistence: LayoutPresentationPersistence,
    private val tabs: CarriedContainerTabs,
    private val changed: () -> Unit,
    private val rebuild: () -> Unit,
) {
    data class OpenRequest(val requestId: Long, val source: Int, val stack: ItemStack,
        val kind: CarriedKind, val placement: CarriedContainerPlacement)

    /** Facts are read lazily: neither prepare nor a cached source check grants future validity. */
    fun prepare(grant: CarriedAccessModel.State, restoring: Boolean, source: (Int) -> ItemStack?,
        request: () -> OpenRequest?, available: () -> Boolean, noRoom: () -> Unit): PreparedCarriedView? {
        if (!available() || !validSource(grant, source) || !tabs.canActivate(grant)) return null
        val type = grant.kind.moduleType()
        val opening = if (restoring) null else request() ?: return null
        val sourceAtPrepare = source(grant.sourceInventoryIndex)?.copy() ?: return null
        fun requestMatches(): Boolean = restoring || opening != null && request() === opening &&
            opening.requestId == grant.requestId && opening.source == grant.sourceInventoryIndex &&
            opening.kind == grant.kind && opening.placement.type == type &&
            ItemStack.matches(opening.stack, source(grant.sourceInventoryIndex) ?: ItemStack.EMPTY)
        if (!requestMatches()) return null
        val record = if (restoring) persistence.presentation(grant.sourceInventoryIndex)?.takeIf { it.type == type }
            ?: return null else null
        val placement = if (restoring) session.planCarriedContainerRestore(requireNotNull(record)) ?: return null
            else requireNotNull(opening).placement
        fun current(): Boolean = available() && validSource(grant, source) && requestMatches() &&
            ItemStack.matches(sourceAtPrepare, source(grant.sourceInventoryIndex) ?: ItemStack.EMPTY)
        return preparePlacement(placement, grant, {
            current() && (!restoring || persistence.presentation(grant.sourceInventoryIndex) == record)
        }, ::current, noRoom)
    }

    companion object {
        fun validSource(grant: CarriedAccessModel.State, source: (Int) -> ItemStack?): Boolean {
            if (grant.sourceInventoryIndex !in 0 until NativeMenuAccess.SOURCE_SLOT_COUNT) return false
            val stack = source(grant.sourceInventoryIndex) ?: return false
            return CarriedKind.of(stack) == grant.kind && stack.count > 0 &&
                (grant.kind != CarriedKind.SHULKER || stack.count == 1 && !NativeMenuAccess.hasUnmaterializedLoot(stack))
        }
    }

    private fun preparePlacement(placement: CarriedContainerPlacement, grant: CarriedAccessModel.State,
        mayCommit: () -> Boolean, remainsVisible: () -> Boolean, noRoom: () -> Unit): PreparedCarriedView {
        var id: CarriedPageId? = null
        var rollbackRecord: (() -> Unit)? = null
        var attempted = false
        var rolledBack = false
        return PreparedCarriedView(commit = {
            if (attempted) false else {
                attempted = true
                val view = if (mayCommit() && tabs.canActivate(grant)) session.activateCarriedContainer(placement) else null
                if (view == null) { noRoom(); false } else {
                    id = tabs.activate(view.instanceId, grant)
                    if (id == null) {
                        session.endCarriedContainer(view.instanceId, rememberPosition = false)
                        noRoom()
                        false
                    } else {
                        rollbackRecord = persistence.recordActivation(view.instanceId, grant.sourceInventoryIndex)
                        changed()
                        rebuild()
                        true
                    }
                }
            }
        }, visible = {
            !rolledBack && remainsVisible() && id?.let {
                tabs.page(it) === grant && tabs.groupForPage(it)?.let { group ->
                    group.current == it && session.captureCarriedContainerPresentation(group.instanceId) != null
                } == true
            } == true
        }, rollback = {
            if (!rolledBack) {
                rolledBack = true
                attempted = true
                id?.takeIf { tabs.page(it) === grant }?.let { tabs.remove(it, rememberPosition = false) }
                rollbackRecord?.invoke()
                rollbackRecord = null
                changed()
                rebuild()
            }
        })
    }
}

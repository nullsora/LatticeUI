package com.nullsora.latticeui.client.session


import com.nullsora.latticeui.client.actions.carried.PreparedCarriedView
import com.nullsora.latticeui.layout.CarriedContainerPlacement
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.menu.NativeMenuAccess
import net.minecraft.world.item.ItemStack

/** Local presentation only. The action owner alone decides Ready/BatchReady/Close.
 * Each rollback owns only its exact binding and versioned presentation write. */
internal class CarriedPresentationTransaction(
    private val session: LayoutSession,
    private val persistence: LayoutPresentationPersistence,
    private val bindings: MutableMap<String, CarriedAccessModel.State>,
    private val changed: () -> Unit,
    private val rebuild: () -> Unit,
) {
    data class OpenRequest(val requestId: Long, val source: Int, val stack: ItemStack,
        val kind: CarriedKind, val placement: CarriedContainerPlacement)

    /** Facts are read lazily: neither prepare nor a cached source check grants future validity. */
    fun prepare(grant: CarriedAccessModel.State, restoring: Boolean, source: (Int) -> ItemStack?,
        request: () -> OpenRequest?, available: () -> Boolean, noRoom: () -> Unit): PreparedCarriedView? {
        if (!available() || !validSource(grant, source)) return null
        val type = if (grant.kind == CarriedKind.ENDER) ModuleType.CARRIED_ENDER else ModuleType.CARRIED_SHULKER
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
        var id: String? = null
        var rollbackRecord: (() -> Unit)? = null
        var attempted = false
        var rolledBack = false
        return PreparedCarriedView(commit = {
            if (attempted) false else {
                attempted = true
                val view = if (mayCommit()) session.activateCarriedContainer(placement) else null
                if (view == null) { noRoom(); false } else {
                    id = view.instanceId
                    bindings[view.instanceId] = grant
                    changed()
                    rollbackRecord = persistence.recordActivation(view.instanceId, grant.sourceInventoryIndex)
                    rebuild()
                    true
                }
            }
        }, visible = {
            !rolledBack && remainsVisible() && id?.let { bindings[it] === grant } == true &&
                session.visibleModuleViews.any { it.instanceId == id && it.displayBounds != null }
        }, rollback = {
            if (!rolledBack) {
                rolledBack = true
                attempted = true
                id?.takeIf { bindings[it] === grant }?.let {
                    bindings.remove(it)
                    session.endCarriedContainer(it, false)
                }
                rollbackRecord?.invoke()
                rollbackRecord = null
                changed()
                rebuild()
            }
        })
    }
}

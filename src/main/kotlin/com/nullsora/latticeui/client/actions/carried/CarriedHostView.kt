package com.nullsora.latticeui.client.actions.carried


import com.nullsora.latticeui.client.actions.ClientHostInteraction

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.AbstractContainerMenu

/** Hosts own presentation; the action coordinator alone owns grant acceptance. */
internal interface CarriedHostView {
    fun maySubmitCommand(): Boolean = false
    fun recipeMaterialTokens(): List<Long> = emptyList()
    fun recipeTargetVisible(moduleType: String): Boolean = false
    /** The current host's layout, never a retained parent screen's layout. */
    val recipeLayout: LayoutSession? get() = null
    val layoutKind: LayoutKind get() = LayoutKind.BACKPACK
    val layoutScope: LayoutScope? get() = null
    val screen: AbstractContainerScreen<*>
    val menu: AbstractContainerMenu get() = screen.menu
    val interactions: ClientHostInteraction
    fun mayAccept(requestId: Long, restoring: Boolean): Boolean
    fun prepareOpen(grant: CarriedAccessModel.State): PreparedCarriedView?
    fun prepareRestore(grants: List<CarriedAccessModel.State>): PreparedCarriedRestore?
    fun reject(requestId: Long)
    fun denied(grant: CarriedAccessModel.State) { reject(grant.requestId) }
    /** Candidate and mirror have already been removed. Only retire the request UI and redraw. */
    fun preferredOpenFailed(grant: CarriedAccessModel.State) { denied(grant) }
    fun resolvedOpen(grant: CarriedAccessModel.State)
    fun resolvedRestore(restored: RestoredCarriedViews)
    fun invalidated(grant: CarriedAccessModel.State)
    fun lifecycleEnded(lifecycleLoss: Boolean)
}

/** One-use, rollback-capable presentation. A preference settles only after Ready stock is applied. */
internal class PreparedCarriedView(
    val commit: () -> Boolean,
    val visible: () -> Boolean,
    val rollback: () -> Unit,
    val settle: (() -> Boolean)? = null,
)

/** A whole restore catalog settles once; no widget or file callbacks during tentative placement. */
internal class PreparedCarriedRestore(val commit: () -> RestoredCarriedViews, val rollback: () -> Unit)
internal data class RestoredCarriedViews(val grants: List<CarriedAccessModel.State> = emptyList(), val noRoom: Boolean = false)

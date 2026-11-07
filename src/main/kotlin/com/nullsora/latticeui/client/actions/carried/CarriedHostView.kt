package com.nullsora.latticeui.client.actions.carried


import com.nullsora.latticeui.client.actions.ClientHostInteraction

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.shared.layout.LayoutScope
import com.nullsora.latticeui.shared.carried.CarriedAccessModel
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.AbstractContainerMenu

/** Hosts own presentation; the action coordinator alone owns grant acceptance. */
internal interface CarriedHostView {
    fun maySubmitCommand(): Boolean = false
    val layoutKind: LayoutKind get() = LayoutKind.BACKPACK
    val layoutScope: LayoutScope? get() = null
    val screen: AbstractContainerScreen<*>
    val menu: AbstractContainerMenu get() = screen.menu
    val interactions: ClientHostInteraction
    fun mayAccept(requestId: Long, restoring: Boolean): Boolean
    fun prepare(grant: CarriedAccessModel.State, restoring: Boolean): PreparedCarriedView?
    fun reject(requestId: Long)
    fun denied(grant: CarriedAccessModel.State) { reject(grant.requestId) }
    fun resolvedRestore(accepted: List<CarriedAccessModel.State>) {}
    fun invalidated(grant: CarriedAccessModel.State)
    fun lifecycleEnded(lifecycleLoss: Boolean)
}

/** One-use, rollback-capable presentation. Preparation never expands a module. */
internal class PreparedCarriedView(val commit: () -> Boolean, val visible: () -> Boolean, val rollback: () -> Unit)

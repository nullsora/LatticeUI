package com.nullsora.latticeui.shared.carried


import com.nullsora.latticeui.shared.actions.ActionRequest
import com.nullsora.latticeui.shared.actions.ActionReply

/** Business correlation and source facts. No payload/codec or inventory authority. */
object CarriedAccessModel {
    data class Open(val source: SourceAddress, val requestId: Long, val containerId: Int = 0, val epoch: Long = 0, val host: Long = 0) : ActionRequest
    data class Close(val token: Long, val restore: Boolean = false, val containerId: Int = 0, val epoch: Long = 0) : ActionRequest
    data class Ready(val token: Long, val containerId: Int = 0, val epoch: Long = 0) : ActionRequest
    data class Closed(val token: Long, val containerId: Int = 0, val epoch: Long = 0) : ActionReply
    data class State(val requestId: Long, val token: Long, val source: SourceAddress, val status: Int,
                      val kind: CarriedKind = CarriedKind.SHULKER, val bankId: Int = -1, val containerId: Int = 0, val epoch: Long = 0,
                      val descriptor: CarriedDescriptor? = null) : ActionReply
    data class BatchReady(val requestId: Long, val tokens: List<Long>, val containerId: Int = 0, val epoch: Long = 0) : ActionRequest
    data class SavedRestore(val requestId: Long, val containerId: Int = 0, val epoch: Long = 0, val host: Long = 0) : ActionRequest
    data class SavedRestoreResult(val source: SourceAddress, val token: Long, val status: Int,
                                  val kind: CarriedKind, val bankId: Int, val descriptor: CarriedDescriptor? = null)
    data class SavedState(val requestId: Long, val results: List<SavedRestoreResult>, val epoch: Long = 0, val containerId: Int = 0) : ActionReply
    data class CancelRestore(val requestId: Long, val scope: RestoreScope) : ActionRequest
    data class RestoreCancelled(val requestId: Long, val accepted: Boolean, val scope: RestoreScope) : ActionReply
    /** Native InventoryMenu indices only. Never a grant or an inventory snapshot. */
    data class CreativeBaseline(val slots: Long) : ActionReply
}

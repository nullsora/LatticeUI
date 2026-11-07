package com.nullsora.latticeui.shared.actions


import com.nullsora.latticeui.api.commands.CommandFinal

/** Cross-side correlation data, never a server binding or authority capability. */
internal object HostCommandModel {
    data class Capability(val id: String, val module: String, val schema: Int, val hosts: Set<com.nullsora.latticeui.api.LayoutKind>, val inputBytes: Int, val outputBytes: Int)
    data class CatalogQuery(val request: Long) : ActionRequest
    data class Catalog(val request: Long, val commands: List<Capability>) : ActionReply
    data class Bind(val container: Int, val attach: Long) : ActionRequest
    data class Retire(val attach: Long, val host: Long) : ActionRequest
    data class Bound(val attach: Long, val host: Long, val sequence: Long) : ActionReply
    data class Request(val containerId: Int, val host: Long, val epoch: Long, val revision: Long,
        val sequence: Long, val nativeStateId: Int, val id: String, val schema: Int, val parameters: ByteArray) : ActionRequest
    data class Result(val host: Long, val sequence: Long, val result: CommandFinal<ByteArray>,
        val stock: HostStockReceipt?) : ActionReply
}

/** Correlated native full and independent stock. A negative native state means no qualified
 * native full exists; clients must not apply that denial as current inventory state. */
data class HostStockReceipt(val containerId: Int, val sequence: Long, val status: Int,
    val nativeStateId: Int, val stock: CarriedStockSnapshot) : ActionReply

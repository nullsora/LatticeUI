package com.nullsora.latticeui.client.actions


import com.nullsora.latticeui.shared.actions.ActionRequest

internal interface ClientActionTransport {
    fun supports(request: ActionRequest): Boolean
    fun send(request: ActionRequest)
    companion object { lateinit var current: ClientActionTransport }
}

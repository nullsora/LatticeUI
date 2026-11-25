package com.nullsora.latticeui.client.actions.carried

/** One initiating request, with an exact settlement boundary even if its host exits during the reply. */
internal class CarriedRequestBarrier<Owner> {
    enum class Kind { OPEN, SAVED }
    class Request<Owner>(val id: Long, val kind: Kind, var owner: Owner?) {
        var cancelled = false
        var sent = false
        internal var receiving = false
    }

    var pending: Request<Owner>? = null
        private set
    private val abandoned = mutableMapOf<Long, Request<Owner>>()
    val requests: List<Request<Owner>> get() = listOfNotNull(pending) + abandoned.values

    fun blocks(relevant: (Owner?) -> Boolean): Boolean = pending != null || abandoned.values.any { relevant(it.owner) }

    fun start(id: Long, kind: Kind, owner: Owner?): Boolean {
        if (pending != null || id <= 0L || id in abandoned) return false
        pending = Request(id, kind, owner)
        return true
    }

    fun lookup(id: Long, kind: Kind): Request<Owner>? =
        (pending?.takeIf { it.id == id } ?: abandoned[id])?.takeIf { it.kind == kind && !it.receiving }

    fun retire(id: Long) {
        val request = pending?.takeIf { it.id == id } ?: return
        if (request.receiving) {
            // The receipt is in hand, but Close obligations may not have been installed yet.
            // Keep its barrier until finally; never await a second reply to this request.
            request.cancelled = true
            return
        }
        pending = null
        if (request.sent) abandoned[id] = request
    }

    fun settle(request: Request<Owner>, receive: () -> Unit): Boolean {
        if (lookup(request.id, request.kind) !== request) return false
        request.receiving = true
        try { receive() }
        finally {
            if (pending === request) pending = null
            abandoned.remove(request.id, request)
        }
        return true
    }

    fun resolveUnsent(request: Request<Owner>): Boolean {
        if (pending !== request || request.receiving || request.sent) return false
        pending = null
        return true
    }

    fun discardAbandoned(remove: (Owner?) -> Boolean) {
        abandoned.entries.removeIf { remove(it.value.owner) }
    }

    fun clear() {
        pending = null
        abandoned.clear()
    }
}

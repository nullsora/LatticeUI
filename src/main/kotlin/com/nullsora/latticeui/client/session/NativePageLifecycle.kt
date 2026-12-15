package com.nullsora.latticeui.client.session

import com.nullsora.latticeui.api.client.PageOpenResult
import com.nullsora.latticeui.api.client.PageOpenRejection
import com.mojang.logging.LogUtils
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Screen identity/lifetime seam only; owns no layout, Menu, query handles or authority. */
@Suppress("UNUSED_PARAMETER")
internal class NativePageLifecycle<S : Any>(private val current: () -> S?) {
    class ReturnTarget<S : Any>(val valid: () -> Boolean, val replacement: (S) -> S, val installed: (S) -> Unit)
    enum class Departure { ORDINARY, NATIVE_PAGE }
    sealed interface ReturnDecision<out S> {
        data object Keep : ReturnDecision<Nothing>
        data object Reject : ReturnDecision<Nothing>
        data class Replace<S>(val screen: S) : ReturnDecision<S>
    }
    private class Group(var closed: Boolean = false)
    private class Host<S : Any>(val target: ReturnTarget<S>, val group: Group, val retire: (Departure) -> Unit,
                                val origin: Qualification?)
    private class Ticket<S : Any>(val target: ReturnTarget<S>, val group: Group, page: S? = null) {
        val destination = page?.let { WeakReference(it) }
    }
    private class Qualification(val ticket: Ticket<*>, var installed: Boolean = false, var requested: Boolean = false) {
        val group get() = ticket.group
    }
    private class Bracket<S : Any>(val screen: S, val group: Group, var openedPage: Boolean = false)
    private val hosts = WeakHashMap<S, Host<S>>()
    // Ticket values never retain their Screen key or an old host/runtime. Replacement receives
    // the live weak-map key as an argument; closures capture only immutable environment identity.
    private val records = WeakHashMap<S, Ticket<S>>()
    private val pendingReturns = WeakHashMap<S, Ticket<S>>()
    private val qualifying = WeakHashMap<S, Qualification>()
    private var bracket: Bracket<S>? = null
    private class Removal<S : Any>(val screen: S, val next: S?, var nativePage: Boolean = false)
    private var removal: Removal<S>? = null
    fun register(screen: S, target: ReturnTarget<S>, retire: (Departure) -> Unit) {
        if (current() !== screen || hosts.containsKey(screen)) return
        val group = pendingReturns[screen]?.group ?: qualifying[screen]?.group ?: bracket?.takeIf { it.openedPage }?.group ?: Group().also {
            // A genuinely new opening supersedes old parent references, including reused Menu IDs.
            records.values.forEach { record -> record.group.closed = true }
            pendingReturns.values.forEach { ticket -> ticket.group.closed = true }
            qualifying.values.forEach { pending -> pending.group.closed = true }
            hosts.values.forEach { previous -> previous.group.closed = true }
        }
        if (group.closed) return
        hosts[screen] = Host(target, group, retire, qualifying[screen])
    }
    fun open(screen: S, open: Runnable): PageOpenResult {
        val host = hosts[screen] ?: return PageOpenResult.Rejected(PageOpenRejection.STALE_CONTEXT)
        if (current() !== screen || host.group.closed || !host.target.valid()) return PageOpenResult.Rejected(PageOpenRejection.STALE_CONTEXT)
        if (bracket != null) return PageOpenResult.Rejected(PageOpenRejection.HOST_BUSY)
        val transition = Bracket(screen, host.group)
        bracket = transition
        try {
            open.run()
            return if (transition.openedPage) PageOpenResult.Opened else PageOpenResult.NotOpened
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            LogUtils.getLogger().warn("LatticeUI native page callback failed; no input will be replayed", failure)
            return PageOpenResult.Failed
        } finally { bracket = null }
    }
    /** Runs at actual native removal, after Opening cancellation and replacement are settled. */
    fun removing(screen: S, next: S?, terminal: Boolean = false, remove: Runnable) {
        val previous = removal
        // The host may itself invoke super.removed() during retirement, before remove.run().
        val scope = Removal(screen, next)
        removal = scope
        try {
            scope.nativePage = closing(screen, next, terminal) == Departure.NATIVE_PAGE
            remove.run()
        } finally { removal = previous }
    }
    fun removalDestination(screen: S): S? = removal?.takeIf { it.screen === screen && current() === screen }?.next
    fun preservesMenuOnRemoval(screen: S): Boolean = removal?.nativePage == true && removalDestination(screen) != null &&
        bracket?.let { it.screen === screen && it.openedPage && !it.group.closed } == true

    private fun closing(screen: S, next: S?, terminal: Boolean): Departure {
        if (next === screen) return Departure.ORDINARY
        val host = hosts.remove(screen) ?: return Departure.ORDINARY
        val awaitingReturn = qualifying.remove(screen) != null
        if (terminal || !host.target.valid()) host.group.closed = true
        records[screen] = Ticket(host.target, host.group, next)
        val transition = bracket?.takeIf {
            !it.openedPage && it.screen === screen && it.group === host.group &&
                next != null && !host.group.closed && !awaitingReturn && current() === screen
        }
        val departure = if (transition == null) Departure.ORDINARY else {
            transition.openedPage = true
            Departure.NATIVE_PAGE
        }
        // Ordinary departures still create a parent ticket: config may leave and return to an
        // already-qualified parent without a module input bracket. That is not carried restore.
        host.retire(departure)
        return departure
    }
    fun removed(screen: S) {
        val host = hosts.remove(screen) ?: return // Closing already retired it before removed().
        host.group.closed = true
        records[screen] = Ticket(host.target, host.group)
        qualifying.remove(screen)
        host.retire(Departure.ORDINARY)
    }
    /** The native screen stays installed. A later overlay is a fresh host, not
     * a return through this group's parent ticket or outstanding qualification. */
    fun suspendOverlay(screen: S) {
        val host = hosts.remove(screen) ?: return
        host.group.closed = true
        records.remove(screen)
        pendingReturns.remove(screen)
        qualifying.remove(screen)
        host.retire(Departure.ORDINARY)
    }
    fun explicitlyClosed(screen: S) {
        val host = hosts.remove(screen)
        val ticket = host?.let { Ticket(it.target, it.group) } ?: records[screen] ?: pendingReturns[screen]
        ticket?.let { it.group.closed = true; records[screen] = it }
        pendingReturns.remove(screen)
        qualifying.remove(screen)
    }
    fun prepareReturn(screen: S): ReturnDecision<S> {
        if (hosts.containsKey(screen)) return ReturnDecision.Keep
        val ticket = records[screen] ?: return ReturnDecision.Keep
        if (ticket.group.closed || !ticket.target.valid()) {
            ticket.group.closed = true
            return ReturnDecision.Reject
        }
        return try {
            val replacement = ticket.target.replacement(screen)
            pendingReturns[replacement] = ticket
            qualifying[replacement] = Qualification(ticket)
            ReturnDecision.Replace(replacement)
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            ticket.group.closed = true
            LogUtils.getLogger().warn("LatticeUI could not create a fresh native-page parent", failure)
            ReturnDecision.Reject
        }
    }
    /** Only this actual-install path attaches a return; not another Init.Post or Opening. */
    fun installed(screen: S): Boolean {
        if (current() !== screen) return true
        val ticket = pendingReturns[screen] ?: return true
        if (ticket.group.closed || !ticket.target.valid()) { ticket.group.closed = true; return false }
        qualifying[screen]?.installed = true
        try { ticket.target.installed(screen) }
        finally { if (pendingReturns[screen] === ticket) pendingReturns.remove(screen) }
        return true
    }
    fun isReturning(screen: S): Boolean = pendingReturns.containsKey(screen) || qualifying.containsKey(screen)
    fun canReturnFrom(page: S, parent: S): Boolean {
        val ticket = records[parent] ?: return false
        return ticket.destination?.get() === page && current() === page && !ticket.group.closed && ticket.target.valid()
    }

    /** Follow only the synchronous native close. A replacement screen, a later re-open of
     * the same Menu, and even a second installation of this same Screen are not this return. */
    fun closePage(page: S, parent: S, close: () -> Unit): (() -> Boolean)? {
        if (!canReturnFrom(page, parent)) return null
        val ticket = records[parent] ?: return null
        close()
        val returned = current() ?: return null
        // A shared host can attach on the following tick, after pending geometry saves.
        val origin = qualifying[returned] ?: hosts[returned]?.origin ?: return null
        if (!origin.installed || origin.ticket !== ticket || ticket.group.closed) return null
        return { current() === returned && !origin.group.closed &&
            (qualifying[returned] === origin || hosts[returned]?.origin === origin) && ticket.target.valid() }
    }
    fun blocksInput(screen: S): Boolean = isReturning(screen)
    fun tracks(screen: S): Boolean = hosts.containsKey(screen) || records.containsKey(screen) || isReturning(screen)
    /** Owns scheduling and completion, not just two adapter-owned flags. A callback belongs
     * to both this return attempt and this registered host, even when the Screen is reused. */
    fun qualify(screen: S, valid: () -> Boolean,
        request: (accept: () -> Boolean, reject: () -> Unit) -> Unit, rejected: () -> Unit) {
        val qualification = qualifying[screen] ?: return
        val host = hosts[screen] ?: return
        if (!qualification.installed || qualification.requested || host.group !== qualification.group) return
        qualification.requested = true
        fun belongs() = current() === screen && qualifying[screen] === qualification && hosts[screen] === host && !host.group.closed
        fun reject() {
            if (!belongs()) return
            explicitlyClosed(screen)
            rejected()
        }
        fun accept(): Boolean {
            if (!belongs()) return false
            // Either validity callback may synchronously install a successor on this Screen.
            if (!host.target.valid() || !belongs() || !valid()) { reject(); return false }
            return belongs() && qualifying.remove(screen, qualification)
        }
        try { request(::accept, ::reject) }
        catch (failure: Throwable) { reject(); throw failure }
    }
    fun mayAttach(screen: S): Boolean {
        val host = hosts[screen]
        if (host != null) return !host.group.closed && host.target.valid()
        val ticket = pendingReturns[screen] ?: records[screen] ?: return true
        return !ticket.group.closed && ticket.target.valid()
    }
    fun invalidateAll() {
        val active = hosts.toMap()
        hosts.clear()
        records.values.forEach { it.group.closed = true }
        pendingReturns.values.forEach { it.group.closed = true }
        pendingReturns.clear(); qualifying.clear()
        active.forEach { (screen, host) ->
            host.group.closed = true
            records[screen] = Ticket(host.target, host.group)
            host.retire(Departure.ORDINARY)
        }
    }
}

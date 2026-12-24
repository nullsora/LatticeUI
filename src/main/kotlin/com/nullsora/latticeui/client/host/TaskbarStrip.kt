package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.layout.UiRect

internal enum class TaskbarState(val lineWidth: Int) {
    ACTIVE(12), BACKGROUND(6), MINIMIZED(0);

    companion object {
        fun of(minimized: Boolean, active: Boolean) = when {
            minimized -> MINIMIZED
            active -> ACTIVE
            else -> BACKGROUND
        }
    }
}

/** Full-screen GUI coordinates. The reveal timer never changes the host viewport. */
internal class TaskbarStrip {
    companion object {
        const val SIZE = 18
        private const val EDGE_WIDTH = 6.0
    }
    private var edgeSince: Long? = null
    private var leftSince: Long? = null
    private var revealed = false
    private var lastOrder = 0L
    private var start = 0.0
    var offset = 0
        private set
    var capacity = 0
        private set
    var overflow = false
        private set
    var bar = UiRect(0.0, 0.0, 0.0, 0.0)
        private set
    var gear = bar
        private set
    var edge = bar
        private set
    var visible = false
        private set
    var compact = false
        private set
    private var count = 0

    fun resize(width: Int, height: Int, fixed: Boolean, enabled: Boolean) {
        compact = !enabled
        val size = minOf(width, height, SIZE).coerceAtLeast(0).toDouble()
        val gap = if (enabled) minOf(EDGE_WIDTH, width - size) else 0.0
        gear = if (enabled) UiRect(width - size - gap, height - size, size, size) else UiRect(0.0, 0.0, size, size)
        edge = UiRect(gear.right, gear.top, gap, size)
        val next = if (compact) gear else UiRect(0.0, gear.top, width.toDouble(), size)
        if (next != bar || fixed || compact) {
            edgeSince = null
            leftSince = null
            revealed = false
        }
        bar = next
        visible = fixed || compact || revealed
    }

    fun update(now: Long, x: Double, y: Double, fixed: Boolean, mayReveal: Boolean, pinned: Boolean) {
        if (fixed || compact) return
        if (pinned || revealed && bar.contains(x, y)) {
            revealed = true
            leftSince = null
        } else if (revealed) {
            val since = leftSince ?: now.also { leftSince = it }
            if (now - since >= 250) revealed = false
        } else if (mayReveal && bar.contains(x, y) && y >= bar.bottom - 1) {
            val since = edgeSince ?: now.also { edgeSince = it }
            if (now - since >= 120) {
                revealed = true
                leftSince = null
            }
        } else edgeSince = null
        if (revealed) edgeSince = null
        visible = revealed
    }

    fun entries(total: Int, newest: Long) {
        val arrived = newest > lastOrder
        lastOrder = newest
        count = total
        val slots = (gear.left / SIZE).toInt()
        overflow = total > slots && slots >= 3
        capacity = if (overflow) slots - 2 else slots
        val end = maxOf(0, total - capacity)
        offset = if (arrived) end else offset.coerceAtMost(end)
        val width = minOf(total, slots) * SIZE
        start = minOf(((bar.width - width) / 2).toInt().toDouble(), gear.left - width)
    }

    fun scroll(delta: Int) {
        offset = (offset + delta).coerceIn(0, maxOf(0, count - capacity))
    }

    fun cell(column: Int) = UiRect(start + column * SIZE, bar.top, SIZE.toDouble(), bar.height)
    fun entry(index: Int) = cell(index - offset + if (overflow) 1 else 0)
    fun indices() = offset until minOf(count, offset + capacity)
    fun indexAt(x: Double, y: Double) = indices().firstOrNull { entry(it).contains(x, y) }
    fun arrow(x: Double, y: Double) = when {
        !overflow -> 0
        cell(0).contains(x, y) -> -1
        cell(capacity + 1).contains(x, y) -> 1
        else -> 0
    }
}

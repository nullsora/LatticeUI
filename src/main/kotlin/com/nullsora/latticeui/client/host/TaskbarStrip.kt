package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.layout.UiRect

/** Full-screen GUI coordinates. The reveal timer never changes the host viewport. */
internal class TaskbarStrip {
    companion object { const val SIZE = 18 }
    private var edgeSince: Long? = null
    private var leftSince: Long? = null
    private var revealed = false
    private var lastOrder = 0L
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
    var visible = false
        private set
    var compact = false
        private set
    private var count = 0

    fun resize(width: Int, height: Int, fixed: Boolean, enabled: Boolean) {
        compact = !enabled
        val size = minOf(width, height, SIZE).coerceAtLeast(0).toDouble()
        gear = if (enabled) UiRect(width - size, height - size, size, size) else UiRect(0.0, 0.0, size, size)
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
        count = total
        val slots = (gear.left / SIZE).toInt()
        overflow = total > slots && slots >= 3
        capacity = if (overflow) slots - 2 else slots
        offset = if (newest > lastOrder) maxOf(0, total - capacity) else offset.coerceAtMost(maxOf(0, total - capacity))
        lastOrder = newest
    }

    fun scroll(delta: Int) {
        offset = (offset + delta).coerceIn(0, maxOf(0, count - capacity))
    }

    fun cell(column: Int) = UiRect(column * SIZE.toDouble(), bar.top, SIZE.toDouble(), bar.height)
    fun entry(index: Int) = cell(index - offset + if (overflow) 1 else 0)
    fun indices() = offset until minOf(count, offset + capacity)
}

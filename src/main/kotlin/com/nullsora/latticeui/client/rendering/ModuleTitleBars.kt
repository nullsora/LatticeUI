package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.session.CarriedGrid
import com.nullsora.latticeui.client.theme.UiColors
import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.MODULE_TITLE_HEIGHT
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.RenderType
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import kotlin.math.floor

/** Right to left, in the order in which buttons fit on a non-hovered, compact row. */
internal enum class TitleButton(val width: Double = 8.0) { CLOSE, MINIMIZE, PIN }

internal class TitleStrip(bounds: UiRect, carried: Boolean) {
    val grab = if (carried) bounds.copy(width = minOf(bounds.width, CarriedTabRow.GRIP_WIDTH)) else null
    val buttons = mutableMapOf<TitleButton, UiRect>()
    val lane: UiRect

    init {
        val left = grab?.right ?: bounds.left
        var right = bounds.right
        // A compact title retains some usable drag space until the pointer reveals the full strip.
        val reserve = if (carried) CarriedTabRow.COMPACT_TAB_WIDTH else MIN_NAME_WIDTH
        for (button in TitleButton.entries) {
            if (right - button.width < left + reserve) break
            right -= button.width
            buttons[button] = bounds.copy(left = right, width = button.width)
        }
        lane = bounds.copy(left = left, width = right - left)
    }

    companion object {
        private const val MIN_NAME_WIDTH = GRID_SIZE
        fun minimumWidth(carried: Boolean, buttons: List<TitleButton> = TitleButton.entries): Double =
            buttons.sumOf { it.width } + if (carried) CarriedTabRow.GRIP_WIDTH + CarriedTabRow.MIN_TAB_WIDTH else MIN_NAME_WIDTH
    }
}

internal data class ModuleTitle(
    val instanceId: String,
    val bounds: UiRect,
    val surface: UiSurface,
    val carried: Boolean,
    val content: UiRect,
    val baseBounds: UiRect,
    val visibleBounds: List<UiRect>,
    val translationKey: String,
    val alwaysOnTop: Boolean = false,
    /** Paint under translucent front windows, but never pass input through them. */
    val paintBounds: List<UiRect> = visibleBounds,
    /** Paint after [liftAfter], including the pixels seen through windows drawn later. */
    val liftedBounds: List<UiRect> = emptyList(),
    /** Applied only to the joined frame, never to the module, slots or pointer surfaces. */
    val trimCuts: List<UiRect> = emptyList(),
    val liftedTrim: List<UiRect> = emptyList(),
    val liftAfter: String? = null,
) {
    val liftOverNeighbours get() = liftedBounds.isNotEmpty()
    private val strip = TitleStrip(bounds, carried)
    val grab get() = strip.grab
    val close get() = strip.buttons[TitleButton.CLOSE]
    val minimize get() = strip.buttons[TitleButton.MINIMIZE]
    val pin get() = strip.buttons[TitleButton.PIN]
    val tabBounds get() = strip.lane

    fun contains(x: Double, y: Double): Boolean = visibleBounds.any { it.contains(x, y) }
    fun hits(): List<UiSurfaceHit> = visibleBounds.map { UiSurfaceHit(surface, it) }
}

internal object ModuleTitleBars {
    internal data class Projection(val titles: List<ModuleTitle>, val hover: ModuleTitle?) {
        fun titleAt(x: Double, y: Double): ModuleTitle? {
            var front: ModuleTitle? = null
            for (title in titles) {
                if (title.surface.acceptsPointer && (front == null || title.surface.z >= front.surface.z) &&
                    title.contains(x, y)) front = title
            }
            return front
        }
    }

    private class Owner(val view: ModuleView, val content: UiRect, val index: Int) {
        val id get() = view.instanceId
        val carried get() = view.type.isCarried
        val always get() = view.titleDisplay == ModuleTitleDisplay.ALWAYS
        val bounds get() = requireNotNull(view.displayBounds)

        fun canCover(other: Owner) = view.alwaysOnTop == other.view.alwaysOnTop && !bounds.intersects(other.bounds)
    }

    private data class Attachment(val partial: Boolean = false, val cuts: List<UiRect> = emptyList())

    /** A flush overlap can prevent lifting without cutting the title. Only a footprint
     * crossing into the floating row projects a gap; its decorative rim just paints over it. */
    private fun attachmentCuts(owner: Owner, base: UiRect, rect: UiRect, front: List<Owner>): Attachment? {
        val body = owner.bounds
        val overlaps = front.map { it.bounds }.filter(body::intersects)
        if (overlaps.isEmpty()) return Attachment()
        val outside = rect.withRim()
        val cuts = mutableListOf<UiRect>()
        var partial = false
        fun project(edge: UiRect, side: EdgeSide): Boolean {
            val horizontal = side.horizontal
            val start = if (horizontal) edge.left else edge.top
            val end = if (horizontal) edge.right else edge.bottom
            var coveredUntil = start
            val projected = mutableListOf<Pair<Double, Double>>()
            for (overlap in overlaps.sortedBy { if (horizontal) it.left else it.top }) {
                val reaches = when (side) {
                    EdgeSide.TOP -> overlap.top <= edge.top
                    EdgeSide.BOTTOM -> overlap.bottom >= edge.bottom
                    EdgeSide.LEFT -> overlap.left <= edge.left
                    EdgeSide.RIGHT -> overlap.right >= edge.right
                }
                if (!reaches) continue
                val a = maxOf(start, if (horizontal) overlap.left else overlap.top)
                val b = minOf(end, if (horizontal) overlap.right else overlap.bottom)
                if (a >= b) continue
                partial = true
                if (a <= coveredUntil) coveredUntil = maxOf(coveredUntil, b)
                if (coveredUntil == end) return false
                // Lateral extensions of permanent titles retain their existing support rule.
                if (!horizontal || overlap.intersects(rect)) projected += a to b
            }
            var i = 0
            while (i < projected.size) {
                val a = projected[i].first
                var b = projected[i++].second
                while (i < projected.size && projected[i].first <= b) b = maxOf(b, projected[i++].second)
                // End caps and narrow-window overhangs need support too. Leaving a detached
                // button beyond the last visible edge pixel would create a second hover island.
                val from = if (a > start) a else if (horizontal) outside.left else outside.top
                val to = if (b < end) b else if (horizontal) outside.right else outside.bottom
                cuts += when (side) {
                    EdgeSide.TOP, EdgeSide.BOTTOM -> UiRect(from, outside.top, to - from, outside.height)
                    EdgeSide.LEFT -> UiRect(outside.left, from, base.left - outside.left, to - from)
                    EdgeSide.RIGHT -> UiRect(base.right, from, outside.right - base.right, to - from)
                }
            }
            return true
        }
        when {
            owner.always -> {
                // Only the lateral extension is temporary. Never remove the original title.
                if (rect.left < base.left && !project(base, EdgeSide.LEFT)) return null
                if (rect.right > base.right && !project(base, EdgeSide.RIGHT)) return null
            }
            rect.bottom <= body.top -> if (!project(body, EdgeSide.TOP)) return null
            rect.top >= body.bottom -> if (!project(body, EdgeSide.BOTTOM)) return null
        }
        val cap = titleRim(rect, owner.content)
        return Attachment(partial, cuts.flatMap { cut -> cap.mapNotNull { cut.intersection(it) } })
    }

    private fun UiRect.withRim() = UiRect(left - GRID_SIZE, top - GRID_SIZE, width + 2 * GRID_SIZE, height + 2 * GRID_SIZE)

    /** Include one tile of the return into each side: even a flush end can meet the
     * neighbouring window's bottom trim here. Never include the body or the rest of its rim. */
    private fun titleRim(rect: UiRect, body: UiRect): List<UiRect> {
        if (rect.intersects(body)) return emptyList()
        return rect.withRim().subtract(body)
    }

    /**
     * [raisedBody] includes the persistent inventory strip. [previous] is only the last transient
     * projection, not the captured title: a hidden title must first be revealed by its module.
     * Hosts keep the original [pinned] title until capture/edit ends, including during clipped previews.
     */
    fun project(
        modules: List<ModuleView>,
        viewport: UiRect,
        occlusion: List<UiRect>,
        x: Double,
        y: Double,
        canHover: Boolean,
        raisedOwner: String? = null,
        raisedBody: UiRect? = null,
        previous: ModuleTitle? = null,
        pinned: ModuleTitle? = null,
        extension: ModuleFrameExtension? = null,
    ): Projection {
        val owners = modules.mapIndexedNotNull { index, view ->
            view.contentBounds?.takeIf { view.isVisible && !view.isTemporarilyCollapsed }?.let { Owner(view, it, index) }
        }
        val raised = owners.firstOrNull { it.id == raisedOwner && raisedBody != null && !it.view.isDragging }
        val pane = owners.firstOrNull { it.id == extension?.instanceId }
        val captured = pinned?.let { owners.firstOrNull { owner -> owner.id == it.instanceId } }

        fun projectTitle(owner: Owner, rect: UiRect, base: UiRect, phase: UiSurface): ModuleTitle? {
            val front = owners.filter { it.index > owner.index }
            val transient = phase == UiSurface.HOVER_TITLE && (!owner.always || base != rect)
            val attachment = if (transient) attachmentCuts(owner, base, rect, front) ?: return null else Attachment()
            val cuts = attachment.cuts
            val paint = visibleParts(rect, viewport, occlusion + cuts)
            val mayLift = transient && !attachment.partial
            val neighbours = if (mayLift) front.filter(owner::canCover) else emptyList()
            val body = raisedBody?.takeIf { owner == raised } ?: owner.content
            val cap = if (neighbours.isEmpty()) emptyList() else titleRim(rect, body)
            val after = neighbours.lastOrNull { it.bounds.intersects(rect) || cap.any(it.bounds::intersects) }
            // All front blockers own input. Only those already submitted at the insertion
            // point must keep the corresponding pixels in the owner's original paint pass.
            val blockers = mutableListOf<UiRect>()
            val crossed = mutableListOf<UiRect>()
            for (other in front) {
                fun block(bounds: UiRect) {
                    blockers += bounds
                    if (after != null && other.index <= after.index) crossed += bounds
                }
                if (!mayLift || !owner.canCover(other)) block(other.bounds)
                if (other == raised) block(requireNotNull(raisedBody))
                if (other == pane) block(requireNotNull(extension).bounds)
            }
            val exposed = paint.excluding(blockers)
            val rim = if (after == null) emptyList() else cap.excluding(crossed)
            val lift = after != null && (!owner.always || neighbours.any { it.bounds.intersects(rect) })
            val lifted = if (lift) paint.excluding(crossed) else emptyList()
            return ModuleTitle(owner.id, rect, phase, owner.carried, owner.content, base, exposed,
                owner.view.type.titleTranslationKey, owner.view.alwaysOnTop, paint, lifted, cuts, rim, after?.id)
        }

        val permanent = owners.mapNotNull { owner ->
            if (pinned != null && captured == owner &&
                (!owner.always || pinned.baseBounds.bottom == pinned.content.top)) {
                val dx = owner.content.left - pinned.content.left
                val dy = owner.content.top - pinned.content.top
                val rect = pinned.bounds.translated(dx, dy)
                val projected = projectTitle(owner, rect, pinned.baseBounds.translated(dx, dy),
                    if (owner.view.isDragging) UiSurface.MODULE_PREVIEW else pinned.surface)
                if (projected != null || !owner.always) return@mapNotNull projected
            }
            if (!owner.always) return@mapNotNull null
            val rect = owner.bounds.copy(height = HEIGHT)
            val phase = when {
                owner.view.isDragging -> UiSurface.MODULE_PREVIEW
                owner == raised && raisedBody?.intersects(rect) == true -> UiSurface.HOVER_TITLE
                else -> UiSurface.MODULE_TITLE
            }
            projectTitle(owner, rect, rect, phase)
        }

        val ordinary = Projection(permanent, null)
        if (captured != null || !canHover || !viewport.contains(x, y) || occlusion.any { it.contains(x, y) }) return ordinary

        fun expanded(owner: Owner): ModuleTitle? {
            val width = TitleStrip.minimumWidth(owner.carried)
            if (owner.always && owner.bounds.width >= width) return null
            val anchor = raisedBody?.takeIf { owner == raised } ?: owner.content
            val obstacles = if (owner == pane && extension != null) occlusion + extension.bounds else occlusion
            val neighbours = owners.filter { it != owner }.map { it.bounds }
            // Neither a better horizontal fit nor an occluded attachment can flip the title.
            val outer = when {
                owner.always -> owner.bounds.copy(height = HEIGHT)
                anchor.top - HEIGHT >= viewport.top -> anchor.copy(top = anchor.top - HEIGHT, height = HEIGHT)
                else -> anchor.copy(top = anchor.bottom, height = HEIGHT)
            }
            fun fits(rect: UiRect) = viewport.encloses(rect) && obstacles.none(rect::intersects)
            fun candidates(row: UiRect): List<UiRect> {
                if (!fits(row)) return emptyList()
                if (row.width >= width) return listOf(row)
                val right = row.left
                val left = row.right - width
                val inward = row.left + row.width / 2 <= viewport.left + viewport.width / 2
                // Consider intermediate origins too: there may be room only by growing both ways.
                val starts = buildList {
                    add(if (inward) right else left)
                    add(if (inward) left else right)
                    add(viewport.left)
                    add(viewport.right - width)
                    for (blocker in obstacles + neighbours) {
                        add(blocker.right)
                        add(blocker.left - width)
                    }
                }
                return starts.distinct().filter { it in left..right }.map { row.copy(left = it, width = width) }
                    .filter { fits(it) && !(owner.view.type.isCarriedExtension &&
                        row.top == owner.content.top && it.right > row.right) }
            }
            val row = outer.takeIf(::fits) ?: run {
                // The upgrade rail can occupy one end of the only available outer row. Prefer
                // the remaining usable strip over covering inventory or the inset sort button.
                val shared = if (!owner.always && owner.view.type.isCarriedExtension)
                    visibleParts(outer, viewport, obstacles).firstOrNull {
                        it.height == HEIGHT && TitleStrip(it, carried = true).buttons.containsKey(TitleButton.CLOSE)
                    } else null
                val inset = owner.content.copy(height = HEIGHT, width = owner.content.width -
                    if (owner.view.type.isCarriedExtension) CarriedGrid.TRACK.toDouble() else 0.0)
                shared ?: outer.takeIf {
                    !owner.always && !owner.view.type.isCarriedExtension && viewport.encloses(it)
                } ?: inset.takeIf {
                    !owner.always && owner.content.height >= HEIGHT && it.width > 0 && fits(it)
                } ?: return null
            }
            val options = candidates(row).ifEmpty { listOf(row) }.mapNotNull { rect ->
                if (owner.always && row == rect) null else projectTitle(owner, rect, row, UiSurface.HOVER_TITLE)
            }.filter { it.paintBounds.isNotEmpty() }
            return options.firstOrNull { title -> title.trimCuts.isEmpty() && neighbours.none(title.bounds::intersects) }
                ?: options.maxByOrNull { title -> title.visibleBounds.sumOf { it.width * it.height } }
        }

        // Re-evaluate the old title against the live order: its covered pixels may no longer retain it.
        val retained = previous?.takeIf { it.contains(x, y) }?.let { old ->
            owners.firstOrNull { it.id == old.instanceId && it.content == old.content && !it.view.isDragging }
                ?.let(::expanded)?.takeIf { it.contains(x, y) }
        }
        val hover = retained ?: run {
            val owner = owners.lastOrNull {
                !it.view.isDragging && (it.bounds.contains(x, y) ||
                    it == raised && raisedBody?.contains(x, y) == true ||
                    it == pane && extension?.bounds?.contains(x, y) == true)
            } ?: return ordinary
            if (raised != null && owner != raised && raisedBody?.contains(x, y) != true) return ordinary
            expanded(owner) ?: return ordinary
        }
        return Projection(permanent.filterNot { it.instanceId == hover.instanceId } + hover, hover)
    }

    private fun visibleParts(rect: UiRect, viewport: UiRect, occlusion: List<UiRect>): List<UiRect> {
        val inside = rect.intersection(viewport) ?: return emptyList()
        return listOf(inside).excluding(occlusion)
    }

    private fun List<UiRect>.excluding(blockers: List<UiRect>) =
        blockers.fold(this) { pieces, blocker -> pieces.flatMap { it.subtract(blocker) } }

    private fun UiRect.encloses(rect: UiRect): Boolean =
        rect.left >= left && rect.top >= top && rect.right <= right && rect.bottom <= bottom

    private fun UiRect.intersection(rect: UiRect): UiRect? {
        val x = maxOf(left, rect.left)
        val y = maxOf(top, rect.top)
        val w = minOf(right, rect.right) - x
        val h = minOf(bottom, rect.bottom) - y
        return if (w > 0.0 && h > 0.0) UiRect(x, y, w, h) else null
    }

    internal fun UiRect.subtract(blocker: UiRect): List<UiRect> {
        val cut = intersection(blocker) ?: return listOf(this)
        return listOf(
            UiRect(left, top, cut.left - left, height),
            UiRect(cut.right, top, right - cut.right, height),
            UiRect(cut.left, top, cut.width, cut.top - top),
            UiRect(cut.left, cut.bottom, cut.width, bottom - cut.bottom),
        ).filter { it.width > 0.0 && it.height > 0.0 }
    }

    /** The backing and seam are shared by all titles; carried tabs are a separate pass. */
    fun render(
        gui: GuiGraphics,
        font: Font,
        titles: List<ModuleTitle>,
        x: Double,
        y: Double,
        drawLabel: (ModuleTitle) -> Boolean = { it.grab == null },
    ) {
        val stages = titles.filter { it.paintBounds.isNotEmpty() }.groupBy { it.surface }
        for ((surface, stage) in stages.entries.sortedBy { it.key.z }) {
            UiLayers.render(gui, surface, NativeUiPath.NONE) {
                for (title in stage) {
                    val hovered = title.contains(x, y)
                    fill(gui, title, title.bounds, UiColors.control)
                    fill(gui, title, title.bounds.copy(top = title.bounds.bottom - 1, height = 1.0), UiColors.border)
                    title.grab?.let { grab ->
                        val active = hovered && grab.contains(x, y)
                        for (row in 0..2) for (column in 0..1) {
                            fill(gui, title, UiRect(grab.left + 2.5 + column * 2, grab.top + 1.5 + row * 2, 1.0, 1.0),
                                if (active) UiColors.text else UiColors.muted)
                        }
                    }
                    title.pin?.let { pin ->
                        val active = hovered && pin.contains(x, y)
                        if (active || title.alwaysOnTop)
                            fill(gui, title, pin, if (active) UiColors.hover else UiColors.pressed)
                        val color = if (title.alwaysOnTop) UiColors.accent else UiColors.text
                        fun line(dx: Double, dy: Double, w: Double, h: Double) =
                            fill(gui, title, UiRect(pin.left + dx, pin.top + dy, w, h), color)
                        line(2.5, 1.0, 3.0, 1.0)
                        if (title.alwaysOnTop) line(2.5, 2.0, 3.0, 2.0)
                        else {
                            line(2.5, 2.0, 1.0, 2.0)
                            line(4.5, 2.0, 1.0, 2.0)
                        }
                        line(1.5, 4.0, 5.0, 1.0)
                        line(3.5, 5.0, 1.0, 3.0)
                    }
                    title.minimize?.let { minimize ->
                        val active = hovered && minimize.contains(x, y)
                        if (active) fill(gui, title, minimize, UiColors.hover)
                        fill(gui, title, UiRect(minimize.left + 1.5, minimize.top + 4, 5.0, 1.0), UiColors.text)
                    }
                    title.close?.let { close ->
                        val active = hovered && close.contains(x, y)
                        if (active) fill(gui, title, close, UiColors.hover)
                        for (i in 0..4) {
                            fill(gui, title, UiRect(close.left + 1.5 + i, close.top + 2 + i, 1.0, 1.0), UiColors.text)
                            if (i != 2) fill(gui, title, UiRect(close.left + 5.5 - i, close.top + 2 + i, 1.0, 1.0), UiColors.text)
                        }
                    }
                    if (drawLabel(title)) drawName(gui, font, title)
                }
            }
        }
    }

    /** The host queues this only if this title still owns the pointer in its final surface pass. */
    fun nameTooltip(font: Font, title: ModuleTitle): Component? {
        if (title.grab != null) return null
        val room = labelBounds(title)
        val name = Component.translatable(title.translationKey)
        return name.takeIf { room == null || font.width(it) > textBudget(room, textScale(font)) }
    }

    private fun labelBounds(title: ModuleTitle): UiRect? {
        val lane = title.tabBounds
        // Use a full-height surviving piece of a clipped preview, never draw text across a hole.
        val room = title.paintBounds.mapNotNull { lane.intersection(it) }
            .filter { it.height == HEIGHT && it.width > 2 }.maxByOrNull { it.width } ?: return null
        return room.copy(left = room.left + 1, width = room.width - 2)
    }

    private fun textScale(font: Font) = 8f / font.lineHeight
    private fun textBudget(room: UiRect, scale: Float) = floor(room.width / scale).toInt()

    fun ellipsizedName(font: Font, name: Component, budget: Int, allowIconOnly: Boolean = false): FormattedText? {
        if (budget <= 0) return null
        if (font.width(name) <= budget) return name
        val ellipsisWidth = font.width(ELLIPSIS)
        if (ellipsisWidth > budget) return null
        val prefix = font.substrByWidth(name, budget - ellipsisWidth)
        if (allowIconOnly && font.width(prefix) == 0) return null
        return FormattedText.composite(prefix, ELLIPSIS)
    }

    private fun drawName(gui: GuiGraphics, font: Font, title: ModuleTitle) {
        val color = UiColors.fontText ?: return
        val text = labelBounds(title) ?: return
        val scale = textScale(font)
        val label = ellipsizedName(font, Component.translatable(title.translationKey), textBudget(text, scale)) ?: return
        val pose = gui.pose()
        pose.pushPose()
        try {
            pose.translate(text.left.toFloat(), (text.top + 0.5).toFloat(), 0f)
            pose.scale(scale, scale, 1f)
            gui.drawString(font, Language.getInstance().getVisualOrder(label), 0f, 0f, color, false)
        } finally {
            pose.popPose()
        }
    }

    private fun fill(gui: GuiGraphics, title: ModuleTitle, rect: UiRect, color: Int) {
        val matrix = gui.pose().last().pose()
        val buffer = gui.bufferSource().getBuffer(RenderType.gui())
        for (piece in title.paintBounds.mapNotNull { rect.intersection(it) }) {
            val x0 = piece.left.toFloat(); val y0 = piece.top.toFloat()
            val x1 = piece.right.toFloat(); val y1 = piece.bottom.toFloat()
            buffer.addVertex(matrix, x1, y1, 0f).setColor(color)
            buffer.addVertex(matrix, x1, y0, 0f).setColor(color)
            buffer.addVertex(matrix, x0, y0, 0f).setColor(color)
            buffer.addVertex(matrix, x0, y1, 0f).setColor(color)
        }
    }

    private val HEIGHT = MODULE_TITLE_HEIGHT.toDouble()
    private val ELLIPSIS by lazy { Component.literal("…") }
}

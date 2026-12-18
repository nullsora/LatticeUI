package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.session.CarriedGrid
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

internal data class ModuleTitle(
    val instanceId: String,
    val bounds: UiRect,
    val surface: UiSurface,
    val grab: UiRect?,
    val close: UiRect?,
    val content: UiRect,
    val baseBounds: UiRect,
    val visibleBounds: List<UiRect>,
    val translationKey: String,
) {
    // Keep a drag interval (and usable page cells) even if the temporary extension is blocked.
    val minimize: UiRect? = close?.takeIf {
        bounds.width >= if (grab != null) CarriedTabRow.FULL_TITLE_WIDTH else 3 * CarriedTabRow.ACTION_WIDTH
    }?.translated(-CarriedTabRow.ACTION_WIDTH, 0.0)

    val tabBounds: UiRect
        get() {
            val left = grab?.right ?: bounds.left
            val right = minimize?.left ?: close?.left ?: bounds.right
            return UiRect(left, bounds.top, right - left, bounds.height)
        }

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

    private data class Owner(val view: ModuleView, val content: UiRect) {
        val id get() = view.instanceId
        val carried get() = view.type.isCarried
        val always get() = view.titleDisplay == ModuleTitleDisplay.ALWAYS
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
    ): Projection {
        val owners = modules.mapNotNull { view ->
            view.contentBounds?.takeIf { view.isVisible && !view.isTemporarilyCollapsed }?.let { Owner(view, it) }
        }
        val raised = raisedBody?.let { owners.firstOrNull { it.id == raisedOwner && !it.view.isDragging } }
        val body = raisedBody.takeIf { raised != null }
        val captured = pinned?.let { owners.firstOrNull { owner -> owner.id == it.instanceId } }

        fun fits(rect: UiRect): Boolean = viewport.encloses(rect) && occlusion.none { rect.intersection(it) != null }
        fun base(owner: Owner): UiRect? {
            val content = owner.content
            if (owner.always) return content.copy(top = content.top - HEIGHT, height = HEIGHT)
            val anchor = body?.takeIf { owner == raised } ?: content
            val above = anchor.copy(top = anchor.top - HEIGHT, height = HEIGHT)
            val below = anchor.copy(top = anchor.bottom, height = HEIGHT)
            above.takeIf(::fits)?.let { return it }
            below.takeIf(::fits)?.let { return it }
            if (owner.view.type.isCarriedExtension) {
                // Share the outer row with the upgrade pane when both side edges are tight.
                for (row in listOf(above, below)) {
                    visibleParts(row, viewport, occlusion).firstOrNull {
                        it.height == HEIGHT && it.width >= CarriedTabRow.MIN_SINGLE_TITLE_WIDTH
                    }?.let { return it }
                }
                // An inset close control must never replace the sort button.
                return content.copy(width = content.width - CarriedGrid.TRACK, height = HEIGHT)
                    .takeIf { it.width >= CarriedTabRow.MIN_SINGLE_TITLE_WIDTH && content.height >= HEIGHT && fits(it) }
            }
            return content.copy(height = HEIGHT).takeIf { content.height >= HEIGHT && fits(it) }
        }

        val permanent = owners.mapNotNull { owner ->
            if (pinned != null && captured == owner &&
                (!owner.always || pinned.baseBounds.bottom == pinned.content.top)) {
                val dx = owner.content.left - pinned.content.left
                val dy = owner.content.top - pinned.content.top
                val rect = pinned.bounds.translated(dx, dy)
                return@mapNotNull pinned.copy(
                    bounds = rect,
                    surface = if (owner.view.isDragging) UiSurface.MODULE_PREVIEW else pinned.surface,
                    grab = pinned.grab?.translated(dx, dy),
                    close = pinned.close?.translated(dx, dy),
                    content = owner.content,
                    baseBounds = pinned.baseBounds.translated(dx, dy),
                    visibleBounds = visibleParts(rect, viewport, occlusion),
                )
            }
            if (!owner.always) return@mapNotNull null
            val rect = checkNotNull(base(owner))
            val cover = body?.takeIf { owner != raised && !owner.view.isDragging }
            val phase = when {
                owner.view.isDragging -> UiSurface.MODULE_PREVIEW
                owner == raised && body?.intersects(rect) == true -> UiSurface.HOVER_TITLE
                else -> UiSurface.MODULE_TITLE
            }
            title(owner, rect, rect, phase, visibleParts(rect, viewport, occlusion, cover))
        }

        val ordinary = Projection(permanent, null)
        if (captured != null || !canHover || !viewport.contains(x, y) || occlusion.any { it.contains(x, y) }) return ordinary

        // A new raised inventory is authoritative. Otherwise the last title's real rectangle can
        // retain ownership over the ordinary module it covers, but only at the same live anchor.
        val retained = previous?.let { old ->
            owners.firstOrNull { owner ->
                owner.id == old.instanceId && !owner.view.isDragging && (raised == null || raised == owner)
            }?.takeIf {
                it.content == old.content && base(it) == old.baseBounds &&
                    (old.baseBounds.contains(x, y) || old.contains(x, y) && fits(old.bounds))
            }
        }
        val ordinaryTitle = ordinary.titleAt(x, y)
        val overTitle = ordinaryTitle?.let { hit -> owners.firstOrNull { it.id == hit.instanceId } }
        val owner = retained ?: if (raised != null) {
            raised.takeIf { body?.contains(x, y) == true || overTitle == raised }
        } else {
            overTitle ?: owners.lastOrNull { !it.view.isDragging && it.content.contains(x, y) }
        } ?: return ordinary
        val row = base(owner) ?: return ordinary
        val overEffectiveTitle = retained != null || overTitle == owner
        // Give controls, labels and a usable drag interval room without measuring the name.
        val width = if (owner.carried) CarriedTabRow.FULL_TITLE_WIDTH else 3 * GRID_SIZE
        val expanded = if (overEffectiveTitle && row.width < width) {
            val left = row.copy(left = row.right - width, width = width)
            val right = row.copy(width = width)
            val inwardRight = row.left + row.width / 2.0 <= viewport.left + viewport.width / 2.0
            val preferred = if (inwardRight) right else left
            val alternative = if (inwardRight) left else right
            // Keep the side already under the pointer if the other side would strand it.
            val retainedBounds = previous?.bounds?.takeIf { retained != null && !row.contains(x, y) && it.width == width }
            listOfNotNull(retainedBounds, preferred, alternative).firstOrNull {
                it.contains(x, y) && fits(it) &&
                    !(owner.view.type.isCarriedExtension && row.top == owner.content.top && it.right > row.right)
            }
        } else null
        if (owner.always && expanded == null) return ordinary
        val hover = title(owner, expanded ?: row, row, UiSurface.HOVER_TITLE)
        return Projection(permanent.filterNot { it.instanceId == owner.id } + hover, hover)
    }

    private fun title(owner: Owner, bounds: UiRect, base: UiRect, phase: UiSurface, visible: List<UiRect> = listOf(bounds)): ModuleTitle {
        val grab = if (owner.carried && bounds.width >= ACTION_SIZE) bounds.copy(width = ACTION_SIZE) else null
        // A cramped fallback must still have a drag target (and an actual page area if carried).
        val closeWidth = if (owner.carried) CarriedTabRow.MIN_SINGLE_TITLE_WIDTH else 2 * ACTION_SIZE
        val close = if (bounds.width >= closeWidth)
            UiRect(bounds.right - ACTION_SIZE, bounds.top, ACTION_SIZE, bounds.height) else null
        return ModuleTitle(owner.id, bounds, phase, grab, close, owner.content, base, visible, owner.view.type.titleTranslationKey)
    }

    private fun visibleParts(rect: UiRect, viewport: UiRect, occlusion: List<UiRect>, cover: UiRect? = null): List<UiRect> {
        val inside = rect.intersection(viewport) ?: return emptyList()
        val clipped = occlusion.fold(listOf(inside)) { pieces, blocker -> pieces.flatMap { it.subtract(blocker) } }
        return if (cover == null) clipped else clipped.flatMap { it.subtract(cover) }
    }

    private fun UiRect.encloses(rect: UiRect): Boolean =
        rect.left >= left && rect.top >= top && rect.right <= right && rect.bottom <= bottom

    private fun UiRect.intersection(rect: UiRect): UiRect? {
        val x = maxOf(left, rect.left)
        val y = maxOf(top, rect.top)
        val w = minOf(right, rect.right) - x
        val h = minOf(bottom, rect.bottom) - y
        return if (w > 0.0 && h > 0.0) UiRect(x, y, w, h) else null
    }

    private fun UiRect.subtract(blocker: UiRect): List<UiRect> {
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
        val stages = titles.filter { it.visibleBounds.isNotEmpty() }.groupBy { it.surface }
        for ((surface, stage) in stages.entries.sortedBy { it.key.z }) {
            UiLayers.render(gui, surface, NativeUiPath.NONE) {
                for (title in stage) {
                    val hovered = title.contains(x, y)
                    fill(gui, title, title.bounds, BACKING)
                    fill(gui, title, title.bounds.copy(top = title.bounds.bottom - 1, height = 1.0), SEAM)
                    title.grab?.let { grab ->
                        val active = hovered && grab.contains(x, y)
                        for (row in 0..2) for (column in 0..1) {
                            fill(gui, title, UiRect(grab.left + 2.5 + column * 2, grab.top + 1.5 + row * 2, 1.0, 1.0),
                                if (active) TEXT else GRAB)
                        }
                    }
                    title.minimize?.let { minimize ->
                        val active = hovered && minimize.contains(x, y)
                        if (active) fill(gui, title, minimize, MINIMIZE_ACTIVE)
                        fill(gui, title, UiRect(minimize.left + 1.5, minimize.top + 4, 5.0, 1.0), TEXT)
                    }
                    title.close?.let { close ->
                        val active = hovered && close.contains(x, y)
                        if (active) fill(gui, title, close, CLOSE_ACTIVE)
                        for (i in 0..4) {
                            fill(gui, title, UiRect(close.left + 1.5 + i, close.top + 2 + i, 1.0, 1.0), CLOSE)
                            if (i != 2) fill(gui, title, UiRect(close.left + 5.5 - i, close.top + 2 + i, 1.0, 1.0), CLOSE)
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
        val room = title.visibleBounds.mapNotNull { lane.intersection(it) }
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
        val text = labelBounds(title) ?: return
        val scale = textScale(font)
        val label = ellipsizedName(font, Component.translatable(title.translationKey), textBudget(text, scale)) ?: return
        val pose = gui.pose()
        pose.pushPose()
        try {
            pose.translate(text.left.toFloat(), (text.top + 0.5).toFloat(), 0f)
            pose.scale(scale, scale, 1f)
            gui.drawString(font, Language.getInstance().getVisualOrder(label), 0f, 0f, TEXT, false)
        } finally {
            pose.popPose()
        }
    }

    private fun fill(gui: GuiGraphics, title: ModuleTitle, rect: UiRect, color: Int) {
        val matrix = gui.pose().last().pose()
        val buffer = gui.bufferSource().getBuffer(RenderType.gui())
        for (piece in title.visibleBounds.mapNotNull { rect.intersection(it) }) {
            val x0 = piece.left.toFloat(); val y0 = piece.top.toFloat()
            val x1 = piece.right.toFloat(); val y1 = piece.bottom.toFloat()
            buffer.addVertex(matrix, x1, y1, 0f).setColor(color)
            buffer.addVertex(matrix, x1, y0, 0f).setColor(color)
            buffer.addVertex(matrix, x0, y0, 0f).setColor(color)
            buffer.addVertex(matrix, x0, y1, 0f).setColor(color)
        }
    }

    private val HEIGHT = MODULE_TITLE_HEIGHT.toDouble()
    private const val ACTION_SIZE = CarriedTabRow.ACTION_WIDTH
    private const val TEXT = -1
    private val ELLIPSIS by lazy { Component.literal("…") }
    private val BACKING = 0xFF303942.toInt()
    private val SEAM = 0xFF25303C.toInt()
    private val GRAB = 0xFFBCC9D5.toInt()
    private val MINIMIZE_ACTIVE = 0xFF4E626F.toInt()
    private val CLOSE = 0xFFFFD5D5.toInt()
    private val CLOSE_ACTIVE = 0xFF744650.toInt()
}

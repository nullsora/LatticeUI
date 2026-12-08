package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics

/** The last title projection is reused by rendering, input and the inventory hover provider. */
internal class ModuleTitlePresentation {
    private data class Floating(val module: ModuleView, val title: ModuleTitle, val viewport: UiRect, val trimClip: List<UiRect>)
    private data class Trim(val shape: Floating, val appearanceRevision: Long, val quads: List<TextureQuad>)

    private var current = ModuleTitleBars.Projection(emptyList(), null)
    private var floating: Floating? = null
    private var trim: Trim? = null
    val redrawnTitleOwner: String? get() = floating?.title?.instanceId
    var hits: List<UiSurfaceHit> = emptyList()
        private set

    fun update(
        modules: List<ModuleView>, viewport: UiRect, obstacles: List<UiRect>, x: Double, y: Double,
        hoverAllowed: Boolean, raisedId: String?, raisedBody: UiRect?, pinned: ModuleTitle?,
    ) {
        current = ModuleTitleBars.project(modules, viewport, obstacles, x, y, hoverAllowed,
            raisedId, raisedBody, current.hover, pinned)
        hits = current.titles.flatMap(ModuleTitle::hits)
        val title = current.hover ?: pinned?.let { title(it.instanceId) }
        floating = title?.takeIf { it.visibleBounds.isNotEmpty() }?.let { bar ->
            val module = modules.first { it.instanceId == bar.instanceId }
            if (module.titleDisplay == ModuleTitleDisplay.ALWAYS && bar.bounds == bar.baseBounds) return@let null
            // As with raised stock, ordinary modules underneath cannot cut away the rim.
            Floating(module, bar, viewport, obstacles.toList())
        }
        if (floating == null) trim = null
    }

    fun title(id: String): ModuleTitle? = current.titles.firstOrNull { it.instanceId == id }

    fun at(x: Double, y: Double, owner: UiSurface?): ModuleTitle? =
        if (owner == UiSurface.MODULE_TITLE || owner == UiSurface.HOVER_TITLE)
            current.titleAt(x, y)?.takeIf { it.surface == owner }
        else null

    fun replacementTrim(raisedId: String?): List<TextureQuad> {
        val shape = floating ?: return emptyList()
        if (shape.title.instanceId == raisedId) return emptyList() // The stock pane already paints the same joined frame.
        val appearance = ModuleAppearances.snapshot
        trim?.takeIf { it.shape == shape && it.appearanceRevision == appearance.revision }?.let { return it.quads }
        val quads = ModuleDrawingPlan.titleTrim(shape.module, shape.title, shape.viewport, shape.trimClip, appearance)
        return quads.also { trim = Trim(shape, appearance.revision, it) }
    }

    fun render(
        gui: GuiGraphics, font: Font, x: Double, y: Double, raisedId: String?, owner: UiSurface?,
        tabs: List<CarriedTabControls.RowView>, shulkerColors: () -> Map<String, Int>, renderRaisedInventory: () -> Unit,
    ) {
        val active = at(x, y, owner)
        fun renderTitles(surface: UiSurface) {
            ModuleTitleBars.render(gui, font, current.titles.filter { it.surface == surface },
                if (active == null) Double.NaN else x, if (active == null) Double.NaN else y)
            CarriedTabRenderer.render(gui, font, tabs.filter { it.group.title?.surface == surface })
        }

        // The translucent rim must blend over titles that have already drawn, just like
        // it blends over ordinary slots. A higher Z alone cannot fix reverse submission.
        renderTitles(UiSurface.MODULE_TITLE)
        renderRaisedInventory()

        val trim = replacementTrim(raisedId)
        val dragging = floating?.title?.surface == UiSurface.MODULE_PREVIEW
        if (!dragging && trim.isNotEmpty()) LatticeModuleRenderer.renderTitleTrim(gui, false, trim, shulkerColors())
        renderTitles(UiSurface.HOVER_TITLE)
        if (dragging && trim.isNotEmpty()) LatticeModuleRenderer.renderTitleTrim(gui, true, trim, shulkerColors())
        renderTitles(UiSurface.MODULE_PREVIEW)
    }

    fun queueName(gui: GuiGraphics, font: Font, queue: UiTooltipQueue, x: Double, y: Double,
                  renderX: Int, renderY: Int, owner: () -> UiSurface?) {
        val title = at(x, y, owner()) ?: return
        val name = ModuleTitleBars.nameTooltip(font, title) ?: return
        queue.enqueue(listOf(name), { at(x, y, owner()) == title },
            Runnable { gui.renderTooltip(font, name, renderX, renderY) })
    }
}

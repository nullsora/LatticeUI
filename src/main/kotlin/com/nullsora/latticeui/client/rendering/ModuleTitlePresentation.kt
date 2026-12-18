package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component

/** A separately skinned pane sharing the module's temporary outer rim. */
internal data class ModuleFrameExtension(val instanceId: String, val bounds: UiRect)

/** The last title projection is reused by rendering, input and the inventory hover provider. */
internal class ModuleTitlePresentation {
    private data class Floating(val module: ModuleView, val title: ModuleTitle?, val extension: UiRect?,
        val viewport: UiRect, val trimClip: List<UiRect>)
    private data class Trim(val shape: Floating, val appearanceRevision: Long, val quads: List<TextureQuad>)

    private var current = ModuleTitleBars.Projection(emptyList(), null)
    private var floating: Floating? = null
    private var trim: Trim? = null
    val redrawnTitleOwner: String? get() = floating?.module?.instanceId
    var hits: List<UiSurfaceHit> = emptyList()
        private set

    fun update(
        modules: List<ModuleView>, viewport: UiRect, obstacles: List<UiRect>, x: Double, y: Double,
        hoverAllowed: Boolean, raisedId: String?, raisedBody: UiRect?, pinned: ModuleTitle?,
        extension: ModuleFrameExtension? = null,
    ) {
        // The pane displaces titles, but is part of the silhouette rather than a trim blocker.
        val occlusion = if (extension == null) obstacles else obstacles + extension.bounds
        current = ModuleTitleBars.project(modules, viewport, occlusion, x, y, hoverAllowed,
            raisedId, raisedBody, current.hover, pinned)
        hits = current.titles.flatMap(ModuleTitle::hits)
        val title = current.hover ?: pinned?.let { title(it.instanceId) }
        floating = if (extension != null) {
            modules.firstOrNull { it.instanceId == extension.instanceId && it.contentBounds != null }?.let { module ->
                Floating(module, title(module.instanceId), extension.bounds, viewport, obstacles.toList())
            }
        } else title?.takeIf { it.visibleBounds.isNotEmpty() }?.let { bar ->
            val module = modules.first { it.instanceId == bar.instanceId }
            if (module.titleDisplay == ModuleTitleDisplay.ALWAYS && bar.bounds == bar.baseBounds) return@let null
            // As with raised stock, ordinary modules underneath cannot cut away the rim.
            Floating(module, bar, null, viewport, obstacles.toList())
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
        if (shape.module.instanceId == raisedId) return emptyList() // The stock pane already paints the same joined frame.
        val appearance = ModuleAppearances.snapshot
        trim?.takeIf { it.shape == shape && it.appearanceRevision == appearance.revision }?.let { return it.quads }
        val quads = ModuleDrawingPlan.floatingTrim(shape.module, shape.title?.bounds, shape.extension,
            shape.viewport, shape.trimClip, appearance)
        return quads.also { trim = Trim(shape, appearance.revision, it) }
    }

    /** Decoration counts as inside the GUI for outside drops, without owning slot hits. */
    fun extensionTrimContains(extension: ModuleFrameExtension?, x: Double, y: Double): Boolean =
        extension != null && extension.instanceId == redrawnTitleOwner && extension.bounds == floating?.extension &&
            replacementTrim(null).any { it.rect.contains(x, y) }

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
        val name = if (title.minimize?.contains(x, y) == true) Component.translatable("screen.latticeui.manage.minimize")
            else ModuleTitleBars.nameTooltip(font, title) ?: return
        queue.enqueue(listOf(name), { at(x, y, owner()) == title },
            Runnable { gui.renderTooltip(font, name, renderX, renderY) })
    }
}

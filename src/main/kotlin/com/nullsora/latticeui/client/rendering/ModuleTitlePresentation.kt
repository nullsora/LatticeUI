package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.interaction.CarriedTabControls
import com.nullsora.latticeui.client.rendering.ModuleTitleBars.subtract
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
        val viewport: UiRect, val trimClip: List<UiRect>, val raised: Boolean = false,
        val stack: List<ModuleView> = emptyList())
    private data class Trim(val shape: Floating, val appearanceRevision: Long, val quads: List<TextureQuad>,
                            val local: List<TextureQuad>, val lifted: List<TextureQuad>, val joints: List<TitleSideJoint>)

    private var current = ModuleTitleBars.Projection(emptyList(), null)
    private var floating: Floating? = null
    private var trim: Trim? = null
    private var deferredTrim: List<TextureQuad> = emptyList()
    val redrawnTitleOwner: String? get() = floating?.module?.instanceId
    val titleJoints: List<TitleSideJoint>
        get() = if (floating?.stack.isNullOrEmpty()) emptyList() else frameTrim(null)?.joints.orEmpty()
    var hits: List<UiSurfaceHit> = emptyList()
        private set

    fun update(
        modules: List<ModuleView>, viewport: UiRect, obstacles: List<UiRect>, x: Double, y: Double,
        hoverAllowed: Boolean, raisedId: String?, raisedBody: UiRect?, pinned: ModuleTitle?,
        extension: ModuleFrameExtension? = null,
    ) {
        // A matching release ends capture, not the hover while the pointer is still over the pin.
        val previous = current.hover ?: current.titles.firstOrNull { it.surface == UiSurface.HOVER_TITLE }
        current = ModuleTitleBars.project(modules, viewport, obstacles, x, y, hoverAllowed,
            raisedId, raisedBody, previous, pinned, extension)
        hits = current.titles.flatMap(ModuleTitle::hits)
        val title = current.hover ?: pinned?.let { title(it.instanceId) }
        floating = if (extension != null) {
            modules.firstOrNull { it.instanceId == extension.instanceId && it.contentBounds != null }?.let { module ->
                Floating(module, title(module.instanceId), extension.bounds, viewport, obstacles.toList())
            }
        } else title?.takeIf { it.paintBounds.isNotEmpty() }?.let { bar ->
            val module = modules.first { it.instanceId == bar.instanceId }
            if (module.titleDisplay == ModuleTitleDisplay.ALWAYS && bar.bounds == bar.baseBounds) return@let null
            val raised = raisedId == module.instanceId
            Floating(module, bar, null, viewport, obstacles.toList(), raised,
                stack = if (raised || module.isDragging) emptyList() else modules.toList())
        }
        if (floating == null) trim = null
    }

    fun title(id: String): ModuleTitle? = current.titles.firstOrNull { it.instanceId == id }

    fun at(x: Double, y: Double, owner: UiSurface?): ModuleTitle? =
        if (owner == UiSurface.MODULE_TITLE || owner == UiSurface.HOVER_TITLE)
            current.titleAt(x, y)?.takeIf { it.surface == owner }
        else null

    fun replacementTrim(raisedId: String?): List<TextureQuad> = frameTrim(raisedId)?.quads.orEmpty()

    private fun frameTrim(raisedId: String?): Trim? {
        val shape = floating ?: return null
        if (shape.module.instanceId == raisedId) return null // Stock already supplies the joined frame.
        val appearance = ModuleAppearances.snapshot
        trim?.takeIf { it.shape == shape && it.appearanceRevision == appearance.revision }?.let { return it }
        val joints = if (shape.stack.isEmpty() || shape.title == null) emptyList()
            else ModuleDrawingPlan.titleSideJoints(shape.stack, shape.module, shape.title)
        val quads = ModuleDrawingPlan.floatingTrim(shape.module, shape.title?.bounds, shape.extension,
            shape.viewport, shape.trimClip + shape.title?.trimCuts.orEmpty(), appearance, joints)
        val (local, lifted) = splitTrim(quads, shape.title?.liftedTrim.orEmpty())
        return Trim(shape, appearance.revision, quads, local, lifted, joints).also { trim = it }
    }

    /** Partition the original UVs rather than painting the same translucent corners twice. */
    private fun splitTrim(quads: List<TextureQuad>, lift: List<UiRect>): Pair<List<TextureQuad>, List<TextureQuad>> {
        if (lift.isEmpty()) return quads to emptyList()
        return ModuleDrawingPlan.clipOutside(quads, lift) to
            lift.flatMap { part -> quads.flatMap { ModuleDrawingPlan.clipInside(it, part) } }
    }

    /** Raised stock owns its frame. Split only its title perimeter, never the stock or its slots. */
    fun stockQuads(body: UiRect, quads: List<TextureQuad>): List<TextureQuad> {
        val title = floating?.takeIf { it.raised }?.title ?: return quads
        if (title.trimCuts.isEmpty() && title.liftedTrim.isEmpty()) return quads
        val clipped = ModuleDrawingPlan.clipOutside(quads, title.trimCuts.flatMap { it.subtract(body) })
        val (local, lifted) = splitTrim(clipped, title.liftedTrim.flatMap { it.subtract(body) })
        deferredTrim = lifted
        return local
    }

    /** Decoration counts as inside the GUI for outside drops, without owning slot hits. */
    fun extensionTrimContains(extension: ModuleFrameExtension?, x: Double, y: Double): Boolean =
        extension != null && extension.instanceId == redrawnTitleOwner && extension.bounds == floating?.extension &&
            replacementTrim(null).any { it.rect.contains(x, y) }

    fun render(
        gui: GuiGraphics, font: Font, x: Double, y: Double, raisedId: String?, owner: UiSurface?,
        tabs: List<CarriedTabControls.RowView>, shulkerColors: () -> Map<String, Int>, renderRaisedInventory: () -> Unit,
    ) = render(gui, font, x, y, raisedId, owner, tabs, shulkerColors, renderRaisedInventory, onlyWindow = null)

    /** Insert the title directly after the last neighbour it may cross. In particular the
     * entire pinned layer (including translucent decoration) still paints over ordinary titles. */
    fun renderWindows(
        gui: GuiGraphics, windows: List<ModuleView>, font: Font, x: Double, y: Double, owner: UiSurface?,
        tabs: List<CarriedTabControls.RowView>, colors: Map<String, Int>, drawWindow: (ModuleView) -> Unit,
    ) {
        deferredTrim = emptyList()
        val after = current.titles.firstNotNullOfOrNull { it.liftAfter } ?: return WindowComposition.draw(gui, windows, drawWindow)
        val split = windows.indexOfFirst { it.instanceId == after } + 1
        WindowComposition.draw(gui, windows.subList(0, split), drawWindow)
        renderFloating(gui, font, x, y, owner, tabs, colors)
        if (split < windows.size) WindowComposition.draw(gui, windows.subList(split, windows.size), drawWindow)
    }

    fun render(
        gui: GuiGraphics, font: Font, x: Double, y: Double, raisedId: String?, owner: UiSurface?,
        tabs: List<CarriedTabControls.RowView>, shulkerColors: () -> Map<String, Int>, renderRaisedInventory: () -> Unit,
        onlyWindow: String? = null,
    ) {
        val active = at(x, y, owner)
        fun renderTitles(surface: UiSurface) {
            for (title in current.titles) {
                if (title.surface != surface || onlyWindow != null && title.instanceId != onlyWindow) continue
                val parts = when {
                    onlyWindow == null -> title.visibleBounds
                    !title.liftOverNeighbours -> title.paintBounds
                    // The two paint passes partition the title, independently of pointer exposure.
                    else -> title.liftedBounds.fold(title.paintBounds) { pieces, lifted ->
                        pieces.flatMap { it.subtract(lifted) }
                    }
                }
                drawTitle(gui, font, title, parts, x, y, active, tabs)
            }
        }

        // The translucent rim must blend over titles that have already drawn, just like
        // it blends over ordinary slots. A higher Z alone cannot fix reverse submission.
        renderTitles(UiSurface.MODULE_TITLE)
        if (onlyWindow == null || onlyWindow == (raisedId ?: floating?.extension?.let { redrawnTitleOwner }))
            renderRaisedInventory()

        val trim = when (onlyWindow) {
            null -> replacementTrim(raisedId)
            redrawnTitleOwner -> frameTrim(raisedId)?.let {
                deferredTrim = it.lifted
                it.local
            }.orEmpty()
            else -> emptyList()
        }
        val dragging = floating?.title?.surface == UiSurface.MODULE_PREVIEW
        if (!dragging && trim.isNotEmpty()) LatticeModuleRenderer.renderTitleTrim(gui, false, trim, shulkerColors())
        renderTitles(UiSurface.HOVER_TITLE)
        if (dragging && trim.isNotEmpty()) LatticeModuleRenderer.renderTitleTrim(gui, true, trim, shulkerColors())
        renderTitles(UiSurface.MODULE_PREVIEW)
    }

    /** The title and its cap share the same layer exception. Neither is submitted twice. */
    fun renderFloating(gui: GuiGraphics, font: Font, x: Double, y: Double, owner: UiSurface?,
                       tabs: List<CarriedTabControls.RowView>, colors: Map<String, Int> = emptyMap()) {
        if (deferredTrim.isNotEmpty()) LatticeModuleRenderer.renderTitleTrim(gui, false, deferredTrim, colors)
        deferredTrim = emptyList()
        val title = current.titles.firstOrNull { it.liftOverNeighbours } ?: return
        drawTitle(gui, font, title, title.liftedBounds, x, y, at(x, y, owner), tabs)
    }

    private fun drawTitle(gui: GuiGraphics, font: Font, title: ModuleTitle, parts: List<UiRect>,
                          x: Double, y: Double, active: ModuleTitle?, tabs: List<CarriedTabControls.RowView>) {
        if (parts.isEmpty()) return
        fun draw(scissor: TitleScissor? = null) {
            ModuleTitleBars.render(gui, font, listOf(title),
                if (active === title) x else Double.NaN, if (active === title) y else Double.NaN)
            if (title.carried) CarriedTabRenderer.render(gui, font, tabs.filter { it.group.id == title.instanceId }, scissor)
        }
        if (parts == title.paintBounds) return draw()
        // Keep the full title's text budget and icon placement across both passes.
        val scissor = TitleScissor(gui)
        for (part in parts) scissor.clip(part) { draw(scissor) }
    }

    fun queueName(gui: GuiGraphics, font: Font, queue: UiTooltipQueue, x: Double, y: Double,
                  renderX: Int, renderY: Int, owner: () -> UiSurface?) {
        val title = at(x, y, owner()) ?: return
        val name = when {
            title.pin?.contains(x, y) == true -> Component.translatable(
                if (title.alwaysOnTop) "screen.latticeui.taskbar.unpin" else "screen.latticeui.taskbar.pin")
            title.minimize?.contains(x, y) == true -> Component.translatable("screen.latticeui.manage.minimize")
            title.close?.contains(x, y) == true -> return
            else -> ModuleTitleBars.nameTooltip(font, title) ?: return
        }
        queue.enqueue(listOf(name), { at(x, y, owner()) == title },
            Runnable { gui.renderTooltip(font, name, renderX, renderY) })
    }
}

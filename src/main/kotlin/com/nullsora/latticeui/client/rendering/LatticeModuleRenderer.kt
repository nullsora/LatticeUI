package com.nullsora.latticeui.client.rendering
import com.nullsora.latticeui.shared.geometry.UiSurface

import com.mojang.blaze3d.systems.RenderSystem
import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.EditGridGuide
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexFormat
import kotlin.math.ceil
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.renderer.RenderStateShard
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.RenderType
import net.minecraft.resources.ResourceLocation

internal object LatticeModuleRenderer {
    fun renderContent(
        guiGraphics: GuiGraphics,
        viewportWidth: Int,
        viewportHeight: Int,
        plan: ModuleDrawingPlan,
        shulkerColors: Map<String, Int> = emptyMap(),
    ) {
        withViewportScissor(guiGraphics, viewportWidth, viewportHeight) {
            UiLayers.render(guiGraphics, UiSurface.MODULE, NativeUiPath.NONE) {
                drawQuads(guiGraphics, plan.committedRuns, shulkerColors)
            }
        }
    }

    fun renderHoverFrame(guiGraphics: GuiGraphics, viewportWidth: Int, viewportHeight: Int, frame: ModuleHoverFrame,
                         slotBackgrounds: List<UiRect>) {
        if (frame.quads.isEmpty()) return
        withViewportScissor(guiGraphics, viewportWidth, viewportHeight) {
            UiLayers.render(guiGraphics, UiSurface.MODULE_HOVER, NativeUiPath.NONE) {
                // One atlas batch across the join, with the original fractional cell coordinates.
                drawQuads(guiGraphics, listOf(frame.withSlotBackgrounds(slotBackgrounds)), emptyMap())
            }
        }
    }

    /** The caller supplies complete cells in its current pose and clip; do not translate or re-layer them here. */
    fun renderInventorySlotBackgrounds(guiGraphics: GuiGraphics, cells: List<UiRect>) {
        val quads = inventorySlotBackgroundQuads(cells)
        if (quads.isEmpty()) return
        try {
            drawQuads(guiGraphics, listOf(quads), emptyMap())
        } finally {
            // End only the atlas batch before native slot rendering. Its LEQUAL shard
            // disables depth on cleanup; restore the slot stage without flushing other batches.
            RenderSystem.enableDepthTest()
        }
    }

    fun renderGridGuide(guiGraphics: GuiGraphics, viewportWidth: Int, viewportHeight: Int, guide: EditGridGuide?) {
        if (guide == null) return
        withViewportScissor(guiGraphics, viewportWidth, viewportHeight) {
            UiLayers.render(guiGraphics, UiSurface.GRID, NativeUiPath.NONE) {
                renderGrid(guiGraphics, viewportWidth, viewportHeight, guide)
            }
        }
    }

    /** Ordinary plan geometry, not a repaint: controls are excluded from renderContent and
     * the L20 preview. Hosts call this once after slots/titles, before native control buttons. */
    fun renderControls(guiGraphics: GuiGraphics, viewportWidth: Int, viewportHeight: Int, plan: ModuleDrawingPlan) {
        if (plan.controls.isEmpty()) return
        withViewportScissor(guiGraphics, viewportWidth, viewportHeight) {
            UiLayers.render(guiGraphics, UiSurface.CONTROLS, NativeUiPath.NONE) {
                drawQuads(guiGraphics, plan.controlRuns, emptyMap())
            }
        }
    }

    fun renderEditing(guiGraphics: GuiGraphics, viewportWidth: Int, viewportHeight: Int,
        modules: List<ModuleView>, plan: ModuleDrawingPlan,
        shulkerColors: Map<String, Int> = emptyMap()) {
        withViewportScissor(guiGraphics, viewportWidth, viewportHeight) {
            UiLayers.render(guiGraphics, UiSurface.MODULE_PREVIEW, NativeUiPath.NONE) {
                drawQuads(guiGraphics, plan.previewRuns, shulkerColors)
            }
            UiLayers.render(guiGraphics, UiSurface.EDIT_OUTLINE, NativeUiPath.NONE) {
                modules.forEach { module ->
                    if (module.isDragging) return@forEach
                    val bounds = module.displayBounds ?: return@forEach
                    if (module.type == ModuleType.INVENTORY_CONTROLS) {
                        val highlight = ControlModuleGeometry(bounds,
                            com.nullsora.latticeui.shared.catalog.ControlModuleLayout.forVariant(module.variantId)).editHighlight
                        renderTranslatedOutline(guiGraphics, highlight.translated(bounds.left, bounds.top), CONTROL_ACTIVE)
                    }
                    renderTranslatedOutline(guiGraphics, bounds, moduleOutlineColor(module))
                }
                guiGraphics.flush()
                modules.forEach { module ->
                    if (module.isDragging) module.displayBounds?.let { bounds ->
                        renderTranslatedOutline(guiGraphics, bounds, moduleOutlineColor(module))
                    }
                }
            }
        }
    }

    private fun renderGrid(guiGraphics: GuiGraphics, viewportWidth: Int, viewportHeight: Int, guide: EditGridGuide) {
        val firstColumn = ceil(-guide.originX / GRID_SIZE).toInt()
        val lastColumn = ceil((viewportWidth - guide.originX) / GRID_SIZE).toInt()
        val firstRow = ceil(-guide.originY / GRID_SIZE).toInt()
        val lastRow = ceil((viewportHeight - guide.originY) / GRID_SIZE).toInt()

        for (column in firstColumn..lastColumn) {
            val lineX = guide.originX + column * GRID_SIZE
            if (lineX >= 0.0 && lineX <= viewportWidth) {
                renderTranslatedFill(guiGraphics, lineX, 0.0, 0, 0, 1, viewportHeight, GRID_LINE_COLOR)
            }
        }
        for (row in firstRow..lastRow) {
            val lineY = guide.originY + row * GRID_SIZE
            if (lineY >= 0.0 && lineY <= viewportHeight) {
                renderTranslatedFill(guiGraphics, 0.0, lineY, 0, 0, viewportWidth, 1, GRID_LINE_COLOR)
            }
        }
        renderTranslatedFill(guiGraphics, guide.anchorX, 0.0, -1, 0, 1, viewportHeight, GRID_ANCHOR_COLOR)
        renderTranslatedFill(guiGraphics, 0.0, guide.anchorY, 0, -1, viewportWidth, 1, GRID_ANCHOR_COLOR)
    }

    private fun renderTranslatedOutline(guiGraphics: GuiGraphics, bounds: UiRect, color: Int) {
        val pose = guiGraphics.pose()
        pose.pushPose()
        try {
            pose.translate(bounds.left.toFloat(), bounds.top.toFloat(), 0.0f)
            guiGraphics.renderOutline(0, 0, bounds.width.toInt(), bounds.height.toInt(), color)
        } finally {
            pose.popPose()
        }
    }

    private fun drawQuads(gui: GuiGraphics, runs: List<List<TextureQuad>>, shulkerColors: Map<String, Int>) {
        if (materialRevision != ModuleAppearances.snapshot.revision) {
            materials.clear(); materialRevision = ModuleAppearances.snapshot.revision
        }
        val matrix = gui.pose().last().pose()
        for (quads in runs) {
        val material = materials.getOrPut(quads.first().texture) { material(quads.first().texture) }
        val buffer = gui.bufferSource().getBuffer(material)
        for (quad in quads) {
            val color = quad.tintInstanceId?.let { shulkerColors[it] } ?: -1
            val red = (color shr 16 and 255) * (quad.tint shr 16 and 255) / 255
            val green = (color shr 8 and 255) * (quad.tint shr 8 and 255) / 255
            val blue = (color and 255) * (quad.tint and 255) / 255
            val alpha = quad.tint ushr 24
            val r = quad.rect
            val x0 = r.left.toFloat(); val x1 = r.right.toFloat()
            val y0 = r.top.toFloat(); val y1 = r.bottom.toFloat()
            val (u0, v0, u1, v1) = quad.normalizedUv
            // Clockwise UV rotation maps the source right-facing arrow to down-facing.
            if (quad.rotated) {
                buffer.addVertex(matrix, x0, y0, 0f).setColor(red, green, blue, alpha).setUv(u0, v1)
                buffer.addVertex(matrix, x0, y1, 0f).setColor(red, green, blue, alpha).setUv(u1, v1)
                buffer.addVertex(matrix, x1, y1, 0f).setColor(red, green, blue, alpha).setUv(u1, v0)
                buffer.addVertex(matrix, x1, y0, 0f).setColor(red, green, blue, alpha).setUv(u0, v0)
            } else {
                buffer.addVertex(matrix, x0, y0, 0f).setColor(red, green, blue, alpha).setUv(u0, v0)
                buffer.addVertex(matrix, x0, y1, 0f).setColor(red, green, blue, alpha).setUv(u0, v1)
                buffer.addVertex(matrix, x1, y1, 0f).setColor(red, green, blue, alpha).setUv(u1, v1)
                buffer.addVertex(matrix, x1, y0, 0f).setColor(red, green, blue, alpha).setUv(u1, v0)
            }
        }
        // End exactly this batch before vanilla's model/item rendering. The render type resets
        // blend, but its LEQUAL depth shard disables depth: the viewport guard flushes afterward.
        gui.bufferSource().endBatch(material)
        }
    }

    private fun moduleOutlineColor(module: ModuleView): Int = when {
        module.isDragging && !module.isDragPreviewValid -> DRAG_INVALID_OUTLINE
        module.isDragging -> DRAG_VALID_OUTLINE
        else -> MODULE_OUTLINE
    }

    private inline fun withViewportScissor(
        guiGraphics: GuiGraphics,
        viewportWidth: Int,
        viewportHeight: Int,
        block: () -> Unit,
    ) {
        if (viewportWidth <= 0 || viewportHeight <= 0) return
        // Submit the host's pending geometry before changing its scissor. GuiGraphics.flush
        // ends batches and re-enables depth (unlike LEQUAL_DEPTH_TEST.clearState).
        // These GL transitions need source inspection and real-client validation, not a
        // simulated depth flag in a unit test.
        guiGraphics.flush()
        guiGraphics.enableScissor(0, 0, viewportWidth, viewportHeight)
        try {
            block()
        } finally {
            try {
                // Flush our atlas and buffered outlines while still clipped, even in USE mode.
                guiGraphics.flush()
            } finally {
                guiGraphics.disableScissor()
            }
        }
    }

    private fun renderTranslatedFill(
        guiGraphics: GuiGraphics,
        translateX: Double,
        translateY: Double,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        color: Int,
    ) {
        val pose = guiGraphics.pose()
        pose.pushPose()
        try {
            pose.translate(translateX.toFloat(), translateY.toFloat(), 0.0f)
            guiGraphics.fill(left, top, right, bottom, color)
        } finally {
            pose.popPose()
        }
    }

    private var materialRevision = -1L
    private val materials = mutableMapOf<ResourceLocation, RenderType>()
    // Matches GUI's translucent blending and depth semantics while using a textured vertex format.
    private fun material(texture: ResourceLocation): RenderType = RenderType.create("latticeui_gui_skin", DefaultVertexFormat.POSITION_TEX_COLOR,
        VertexFormat.Mode.QUADS, 786432, RenderType.CompositeState.builder()
            .setShaderState(RenderStateShard.ShaderStateShard(GameRenderer::getPositionTexColorShader))
            .setTextureState(RenderStateShard.TextureStateShard(texture, false, false))
            .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
            .setDepthTestState(RenderStateShard.LEQUAL_DEPTH_TEST)
            .createCompositeState(false))
    private val CONTROL_ACTIVE = 0xFF539269.toInt()
    private val MODULE_OUTLINE = 0xFF8AA4C8.toInt()
    private val DRAG_VALID_OUTLINE = 0xFF75D88A.toInt()
    private val DRAG_INVALID_OUTLINE = 0xFFFF6B6B.toInt()
    private val GRID_LINE_COLOR = 0x2C8AA4C8
    private val GRID_ANCHOR_COLOR = 0x708AA4C8
}

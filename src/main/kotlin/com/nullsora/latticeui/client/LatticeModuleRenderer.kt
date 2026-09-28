package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.EditGridGuide
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import kotlin.math.ceil
import kotlin.math.roundToInt
import net.minecraft.client.gui.GuiGraphics

internal object LatticeModuleRenderer {
    fun render(
        guiGraphics: GuiGraphics,
        viewportWidth: Int,
        viewportHeight: Int,
        mode: LayoutMode,
        editGridGuide: EditGridGuide?,
        modules: List<ModuleView>,
    ) {
        withViewportScissor(guiGraphics, viewportWidth, viewportHeight) {
            if (mode == LayoutMode.EDIT && editGridGuide != null) {
                renderGrid(guiGraphics, viewportWidth, viewportHeight, editGridGuide)
            }
            modules.forEach { module ->
                if (!module.isDragging) {
                    renderModule(guiGraphics, module, mode)
                }
            }
            modules.forEach { module ->
                if (module.isDragging) {
                    renderModule(guiGraphics, module, mode)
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

    private fun renderModule(guiGraphics: GuiGraphics, module: ModuleView, mode: LayoutMode) {
        val bounds = module.displayBounds ?: return
        val pose = guiGraphics.pose()
        pose.pushPose()
        try {
            pose.translate(bounds.left.toFloat(), bounds.top.toFloat(), 0.0f)
            val width = bounds.width.roundToInt()
            val height = bounds.height.roundToInt()
            val slotModule = module.type == ModuleType.INVENTORY_MAIN || module.type == ModuleType.INVENTORY_HOTBAR ||
                module.type == ModuleType.INVENTORY_EQUIPMENT || module.type == ModuleType.INVENTORY_OFFHAND ||
                module.type == ModuleType.INVENTORY_CRAFTING
            if (!slotModule) {
                guiGraphics.fill(0, 0, width, height, MODULE_BACKGROUND)
                // Keep the preview and controls' existing paint order.
                guiGraphics.renderOutline(0, 0, width, height, moduleOutlineColor(module))
            }
            when (module.type) {
                ModuleType.INVENTORY_CONTROLS -> {
                    if (mode == LayoutMode.EDIT) {
                        val highlight = ControlModuleGeometry(bounds).editHighlight
                        guiGraphics.fill(highlight.left.toInt(), highlight.top.toInt(),
                            highlight.right.toInt(), highlight.bottom.toInt(), CONTROL_ACTIVE)
                    }
                }
                ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR -> {
                    val rows = if (module.type == ModuleType.INVENTORY_MAIN) 3 else 1
                    for (row in 0 until rows) {
                        for (column in 0 until 9) {
                            renderSlotBackground(guiGraphics, InventorySlotGeometry.cell(column, row))
                        }
                    }
                }
                ModuleType.INVENTORY_EQUIPMENT -> {
                    val variantId = requireNotNull(module.variantId)
                    for (index in 0 until 4) {
                        renderSlotBackground(guiGraphics, InventorySlotGeometry.equipmentCell(variantId, index))
                    }
                }
                ModuleType.INVENTORY_OFFHAND -> renderSlotBackground(guiGraphics, InventorySlotGeometry.cell(0, 0))
                ModuleType.INVENTORY_CRAFTING -> {
                    val variantId = requireNotNull(module.variantId)
                    InventorySlotGeometry.craftingCells(variantId).forEach { renderSlotBackground(guiGraphics, it) }
                    renderCraftingArrow(guiGraphics, InventorySlotGeometry.craftingArrow(variantId))
                }
                ModuleType.PLAYER_PREVIEW -> Unit // The live player renders in the host's background pass.
            }
            // With no outer padding, each cell reaches the edge. Draw the edit/drag outline last
            // so slot backgrounds cannot cover its invalid-placement color.
            if (slotModule && mode == LayoutMode.EDIT) {
                guiGraphics.renderOutline(0, 0, width, height, moduleOutlineColor(module))
            }
        } finally {
            pose.popPose()
        }
    }

    private fun renderSlotBackground(guiGraphics: GuiGraphics, cell: UiRect) {
        val x = cell.left.toInt()
        val y = cell.top.toInt()
        guiGraphics.fill(x, y, x + InventorySlotGeometry.CELL_SIZE, y + InventorySlotGeometry.CELL_SIZE, SLOT_EDGE)
        guiGraphics.fill(x + 1, y + 1, x + InventorySlotGeometry.CELL_SIZE - 1,
            y + InventorySlotGeometry.CELL_SIZE - 1, INVENTORY_SLOT_BACKGROUND)
    }

    private fun renderCraftingArrow(guiGraphics: GuiGraphics, arrow: CraftingArrow) {
        val bounds = arrow.bounds
        guiGraphics.fill(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt(), ARROW_BACKGROUND)
        arrow.shape.forEach { stroke ->
            guiGraphics.fill(stroke.left.toInt(), stroke.top.toInt(), stroke.right.toInt(), stroke.bottom.toInt(), ARROW_COLOR)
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
        if (viewportWidth <= 0 || viewportHeight <= 0) {
            return
        }
        // GuiGraphics takes integer GUI screen bounds. Do not derive a per-module scissor from a rounded origin.
        guiGraphics.enableScissor(0, 0, viewportWidth, viewportHeight)
        try {
            block()
        } finally {
            guiGraphics.disableScissor()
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

    private val MODULE_BACKGROUND = 0xE61A2233.toInt()
    private val INVENTORY_SLOT_BACKGROUND = 0xFF303A4C.toInt()
    private val SLOT_EDGE = 0xFF8799B3.toInt()
    private val ARROW_BACKGROUND = 0xFF202B3A.toInt()
    private val ARROW_COLOR = 0xFFE9F2FF.toInt()
    private val CONTROL_ACTIVE = 0xFF539269.toInt()
    private val MODULE_OUTLINE = 0xFF8AA4C8.toInt()
    private val DRAG_VALID_OUTLINE = 0xFF75D88A.toInt()
    private val DRAG_INVALID_OUTLINE = 0xFFFF6B6B.toInt()
    private val GRID_LINE_COLOR = 0x2C8AA4C8
    private val GRID_ANCHOR_COLOR = 0x708AA4C8
}

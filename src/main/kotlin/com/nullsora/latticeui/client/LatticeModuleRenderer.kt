package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.EditGridGuide
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import kotlin.math.ceil
import kotlin.math.roundToInt
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component

internal object LatticeModuleRenderer {
    fun render(
        guiGraphics: GuiGraphics,
        font: Font,
        viewportWidth: Int,
        viewportHeight: Int,
        mode: LayoutMode,
        editGridGuide: EditGridGuide?,
        modules: List<ModuleView>,
        mouseX: Double,
        mouseY: Double,
        isPointerOverOverlay: (Double, Double) -> Boolean,
    ) {
        withViewportScissor(guiGraphics, viewportWidth, viewportHeight) {
            if (mode == LayoutMode.EDIT && editGridGuide != null) {
                renderGrid(guiGraphics, viewportWidth, viewportHeight, editGridGuide)
            }
            modules.forEach { module ->
                if (!module.isDragging) {
                    renderModule(guiGraphics, font, mode, module, mouseX, mouseY, isPointerOverOverlay)
                }
            }
            modules.forEach { module ->
                if (module.isDragging) {
                    renderModule(guiGraphics, font, mode, module, mouseX, mouseY, isPointerOverOverlay)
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

    private fun renderModule(
        guiGraphics: GuiGraphics,
        font: Font,
        mode: LayoutMode,
        module: ModuleView,
        mouseX: Double,
        mouseY: Double,
        isPointerOverOverlay: (Double, Double) -> Boolean,
    ) {
        when (module.type) {
            ModuleType.EXAMPLE_COUNTER -> renderCounterModule(
                guiGraphics,
                font,
                mode,
                module,
                mouseX,
                mouseY,
                isPointerOverOverlay,
            )
            ModuleType.EXAMPLE_CARD -> renderCardModule(guiGraphics, font, module)
            ModuleType.INVENTORY_MAIN, ModuleType.INVENTORY_HOTBAR -> renderInventoryModule(guiGraphics, font, module)
        }
    }

    private fun renderInventoryModule(guiGraphics: GuiGraphics, font: Font, module: ModuleView) {
        val bounds = module.displayBounds ?: return
        val pose = guiGraphics.pose()
        pose.pushPose()
        try {
            pose.translate(bounds.left.toFloat(), bounds.top.toFloat(), 0.0f)
            val width = bounds.width.roundToInt()
            val height = bounds.height.roundToInt()
            guiGraphics.fill(0, 0, width, height, MODULE_BACKGROUND)
            guiGraphics.renderOutline(0, 0, width, height, moduleOutlineColor(module))
            ClientText.draw(
                guiGraphics, font, Component.translatable(module.type.titleTranslationKey),
                8, 5, width - 16, TEXT_COLOR,
            )
            val rows = if (module.type == ModuleType.INVENTORY_MAIN) 3 else 1
            for (row in 0 until rows) {
                for (column in 0 until 9) {
                    val x = 8 + column * 18
                    val y = 18 + row * 18
                    guiGraphics.fill(x, y, x + 18, y + 18, INVENTORY_SLOT_BACKGROUND)
                }
            }
        } finally {
            pose.popPose()
        }
    }

    private fun renderCounterModule(
        guiGraphics: GuiGraphics,
        font: Font,
        mode: LayoutMode,
        module: ModuleView,
        mouseX: Double,
        mouseY: Double,
        isPointerOverOverlay: (Double, Double) -> Boolean,
    ) {
        val bounds = module.displayBounds ?: return
        val actionBounds = module.actionBounds ?: return
        val actionHovered = mode == LayoutMode.USE &&
            actionBounds.contains(mouseX, mouseY) &&
            !isPointerOverOverlay(mouseX, mouseY)
        val pose = guiGraphics.pose()

        pose.pushPose()
        try {
            // Keep the resolved fractional origin in the pose. Local module dimensions are integral.
            pose.translate(bounds.left.toFloat(), bounds.top.toFloat(), 0.0f)
            val moduleWidth = bounds.width.roundToInt()
            val moduleHeight = bounds.height.roundToInt()
            val actionLeft = (actionBounds.left - bounds.left).roundToInt()
            val actionTop = (actionBounds.top - bounds.top).roundToInt()
            val actionRight = (actionBounds.right - bounds.left).roundToInt()
            val actionBottom = (actionBounds.bottom - bounds.top).roundToInt()
            val actionColor = when {
                mode == LayoutMode.EDIT -> ACTION_DISABLED
                module.isActionPressed -> ACTION_PRESSED
                actionHovered -> ACTION_HOVERED
                else -> ACTION_BACKGROUND
            }

            guiGraphics.fill(0, 0, moduleWidth, moduleHeight, MODULE_BACKGROUND)
            guiGraphics.renderOutline(0, 0, moduleWidth, moduleHeight, moduleOutlineColor(module))
            ClientText.draw(
                guiGraphics,
                font,
                Component.translatable("screen.latticeui.example.title"),
                12,
                12,
                moduleWidth - 24,
                TEXT_COLOR,
            )
            ClientText.draw(
                guiGraphics,
                font,
                Component.translatable("screen.latticeui.example.count", module.counterCount ?: 0),
                12,
                34,
                moduleWidth - 24,
                TEXT_COLOR,
            )
            guiGraphics.fill(actionLeft, actionTop, actionRight, actionBottom, actionColor)
            guiGraphics.renderOutline(
                actionLeft,
                actionTop,
                actionRight - actionLeft,
                actionBottom - actionTop,
                if (mode == LayoutMode.EDIT) ACTION_DISABLED_OUTLINE else moduleOutlineColor(module),
            )
            ClientText.centered(
                guiGraphics,
                font,
                Component.translatable("screen.latticeui.example.increment"),
                (actionLeft + actionRight) / 2,
                actionTop + 6,
                actionRight - actionLeft - 4,
                if (mode == LayoutMode.EDIT) DISABLED_TEXT_COLOR else TEXT_COLOR,
            )
            if (mode == LayoutMode.EDIT) {
                ClientText.draw(
                    guiGraphics,
                    font,
                    Component.translatable("screen.latticeui.mode.editing"),
                    12,
                    48,
                    moduleWidth - 24,
                    EDITING_COLOR,
                )
            }
        } finally {
            pose.popPose()
        }
    }

    private fun renderCardModule(guiGraphics: GuiGraphics, font: Font, module: ModuleView) {
        val bounds = module.displayBounds ?: return
        val pose = guiGraphics.pose()

        pose.pushPose()
        try {
            // Do not round the screen-space origin: odd viewport sizes can still produce half pixels.
            pose.translate(bounds.left.toFloat(), bounds.top.toFloat(), 0.0f)
            val moduleWidth = bounds.width.roundToInt()
            val moduleHeight = bounds.height.roundToInt()
            guiGraphics.fill(0, 0, moduleWidth, moduleHeight, CARD_BACKGROUND)
            guiGraphics.renderOutline(0, 0, moduleWidth, moduleHeight, moduleOutlineColor(module))
            ClientText.draw(
                guiGraphics,
                font,
                Component.translatable(module.type.titleTranslationKey),
                8,
                8,
                moduleWidth - 16,
                TEXT_COLOR,
            )
            ClientText.draw(
                guiGraphics,
                font,
                Component.translatable("screen.latticeui.example.card.instance", module.instanceNumber),
                8,
                28,
                moduleWidth - 16,
                CARD_TEXT_COLOR,
            )
        } finally {
            pose.popPose()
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
    private val CARD_BACKGROUND = 0xE6253447.toInt()
    private val INVENTORY_SLOT_BACKGROUND = 0xFF303A4C.toInt()
    private val MODULE_OUTLINE = 0xFF8AA4C8.toInt()
    private val DRAG_VALID_OUTLINE = 0xFF75D88A.toInt()
    private val DRAG_INVALID_OUTLINE = 0xFFFF6B6B.toInt()
    private val ACTION_BACKGROUND = 0xFF476A9F.toInt()
    private val ACTION_HOVERED = 0xFF5D85C2.toInt()
    private val ACTION_PRESSED = 0xFF314A70.toInt()
    private val ACTION_DISABLED = 0xFF4A4F59.toInt()
    private val ACTION_DISABLED_OUTLINE = 0xFF747B88.toInt()
    private val GRID_LINE_COLOR = 0x2C8AA4C8
    private val GRID_ANCHOR_COLOR = 0x708AA4C8
    private val TEXT_COLOR = 0xFFFFFFFF.toInt()
    private val CARD_TEXT_COLOR = 0xFFCDD7E8.toInt()
    private val DISABLED_TEXT_COLOR = 0xFFB2B8C2.toInt()
    private val EDITING_COLOR = 0xFFFFD37A.toInt()
}

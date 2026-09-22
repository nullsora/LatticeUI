package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import kotlin.math.ceil
import kotlin.math.roundToInt
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

class LatticeUIScreen : Screen(Component.translatable("screen.latticeui.title")) {
    private val session = LayoutSession()
    private var managementOpen = false
    private var managementPage = 0
    private var managementPageSize = 1
    private var managementBounds: UiRect? = null
    private var managementNotice: Component? = null
    private var managementCapturedButton: Int? = null
    private val nativeWidgetBounds = mutableListOf<UiRect>()

    override fun init() {
        managementCapturedButton = null
        session.resize(width, height)
        rebuildLatticeWidgets()
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val client = getMinecraft() ?: return
        val window = client.window
        val moduleMouseX = client.mouseHandler.xpos() * window.guiScaledWidth.toDouble() / window.screenWidth.toDouble()
        val moduleMouseY = client.mouseHandler.ypos() * window.guiScaledHeight.toDouble() / window.screenHeight.toDouble()

        renderBackground(guiGraphics, mouseX, mouseY, partialTick)
        if (session.mode == LayoutMode.EDIT) {
            renderGrid(guiGraphics)
        }
        val modules = session.visibleModuleViews
        modules.forEach { module ->
            if (!module.isDragging) {
                renderModule(guiGraphics, module, moduleMouseX, moduleMouseY)
            }
        }
        modules.forEach { module ->
            if (module.isDragging) {
                renderModule(guiGraphics, module, moduleMouseX, moduleMouseY)
            }
        }
        renderManagementPanel(guiGraphics)
        renderables.forEach { renderable -> renderable.render(guiGraphics, mouseX, mouseY, partialTick) }
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (session.hasInputConsumption || managementCapturedButton != null) {
            return true
        }

        val clickInManagementPanel = managementBounds?.contains(mouseX, mouseY) == true
        if (clickInManagementPanel) {
            managementCapturedButton = button
        }
        if (super.mouseClicked(mouseX, mouseY, button)) {
            clearNativeWidgetInput()
            return true
        }

        // This floating panel is a native control surface, not a layout module. Its empty areas
        // must still block clicks so they cannot reach a module rendered beneath it.
        if (clickInManagementPanel) {
            managementCapturedButton = button
            clearNativeWidgetInput()
            return true
        }

        if (session.mouseClicked(mouseX, mouseY, button)) {
            clearNativeWidgetInput()
            return true
        }

        if (session.hasVisibleModuleAt(mouseX, mouseY)) {
            clearNativeWidgetInput()
            return true
        }

        clearNativeWidgetInput()
        return false
    }

    override fun mouseReleased(mouseX: Double, mouseY: Double, button: Int): Boolean {
        val hadDragCapture = session.hasInputCapture
        if (session.hasInputConsumption) {
            session.mouseReleased(mouseX, mouseY, button)
            if (hadDragCapture && !session.hasInputCapture && managementOpen) {
                rebuildLatticeWidgets()
            }
            clearNativeWidgetInput()
            return true
        }

        if (managementCapturedButton != null) {
            if (managementCapturedButton == button) {
                managementCapturedButton = null
            }
            clearNativeWidgetInput()
            return true
        }

        if (super.mouseReleased(mouseX, mouseY, button)) {
            clearNativeWidgetInput()
            return true
        }

        if (managementBounds?.contains(mouseX, mouseY) == true) {
            clearNativeWidgetInput()
            return true
        }

        return false
    }

    override fun mouseDragged(mouseX: Double, mouseY: Double, button: Int, dragX: Double, dragY: Double): Boolean {
        if (session.hasInputConsumption) {
            session.mouseDragged(mouseX, mouseY, button)
            return true
        }

        if (managementCapturedButton != null) {
            return true
        }

        if (super.mouseDragged(mouseX, mouseY, button, dragX, dragY)) {
            return true
        }

        return managementBounds?.contains(mouseX, mouseY) == true
    }

    override fun onClose() {
        cancelScreenInput()
        super.onClose()
    }

    override fun removed() {
        cancelScreenInput()
        super.removed()
    }

    override fun isPauseScreen(): Boolean = false

    private fun rebuildLatticeWidgets() {
        clearWidgets()
        clearNativeWidgetInput()
        nativeWidgetBounds.clear()
        addToolbarWidgets()
        managementBounds = null
        if (managementOpen) {
            addManagementWidgets()
        }
    }

    private fun addToolbarWidgets() {
        val layout = toolbarLayout()
        var buttonLeft = layout.left

        addTrackedButton(buttonLeft, TOOLBAR_TOP, layout.widths[0], CONTROL_HEIGHT, modeButtonMessage()) {
            cancelScreenInput()
            session.toggleMode()
            managementNotice = null
            rebuildLatticeWidgets()
        }
        buttonLeft += layout.widths[0] + layout.gap

        addTrackedButton(
            buttonLeft,
            TOOLBAR_TOP,
            layout.widths[1],
            CONTROL_HEIGHT,
            Component.translatable(
                if (managementOpen) "screen.latticeui.manage.close" else "screen.latticeui.manage.open",
            ),
        ) {
            cancelScreenInput()
            managementOpen = !managementOpen
            managementNotice = null
            rebuildLatticeWidgets()
        }
        buttonLeft += layout.widths[1] + layout.gap

        addTrackedButton(
            buttonLeft,
            TOOLBAR_TOP,
            layout.widths[2],
            CONTROL_HEIGHT,
            Component.translatable("screen.latticeui.reset"),
        ) {
            cancelScreenInput()
            // Reset is the always-reachable recovery escape hatch: it explicitly enters edit
            // mode before invoking the edit-only session mutation.
            session.setMode(LayoutMode.EDIT)
            session.resetToDefaultLayout()
            managementPage = 0
            managementNotice = Component.translatable("screen.latticeui.manage.reset_complete")
            rebuildLatticeWidgets()
        }
        buttonLeft += layout.widths[2] + layout.gap

        addTrackedButton(
            buttonLeft,
            TOOLBAR_TOP,
            layout.widths[3],
            CONTROL_HEIGHT,
            Component.translatable("screen.latticeui.close"),
        ) {
            cancelScreenInput()
            onClose()
        }
    }

    private fun addManagementWidgets() {
        val bounds = managementPanelBounds()
        managementBounds = bounds
        val left = bounds.left.toInt() + PANEL_PADDING
        val right = bounds.right.toInt() - PANEL_PADDING
        val contentWidth = (right - left).coerceAtLeast(0)
        val addRowTop = bounds.top.toInt() + PANEL_HEADER_HEIGHT
        val moduleTypes = session.moduleTypes
        val typeGapWidth = PANEL_GAP * (moduleTypes.size - 1).coerceAtLeast(0)
        val standardTypeWidth = if (moduleTypes.isEmpty()) 0 else {
            ((contentWidth - typeGapWidth).coerceAtLeast(0) / moduleTypes.size)
        }
        var typeLeft = left

        moduleTypes.forEachIndexed { index, type ->
            val typeWidth = if (index == moduleTypes.lastIndex) {
                (right - typeLeft).coerceAtLeast(0)
            } else {
                standardTypeWidth
            }
            val addButton = addTrackedButton(
                typeLeft,
                addRowTop,
                typeWidth,
                CONTROL_HEIGHT,
                Component.translatable(type.addTranslationKey),
            ) {
                val added = session.addModule(type) != null
                managementNotice = if (added) null else Component.translatable("screen.latticeui.manage.no_room")
                rebuildLatticeWidgets()
            }
            addButton.active = session.canAdd(type)
            typeLeft += typeWidth + PANEL_GAP
        }

        val entryTop = addRowTop + CONTROL_HEIGHT + PANEL_GAP
        val pageTop = bounds.bottom.toInt() - MANAGEMENT_PAGE_HEIGHT
        val noticeTop = pageTop - MANAGEMENT_NOTICE_HEIGHT
        managementPageSize = ((noticeTop - entryTop - PANEL_GAP) / MANAGEMENT_ENTRY_HEIGHT).coerceIn(1, MAX_MANAGEMENT_ENTRIES)
        val entries = session.moduleViews
        val pageCount = pageCount(entries.size)
        managementPage = managementPage.coerceIn(0, pageCount - 1)
        val mutationsEnabled = session.mode == LayoutMode.EDIT

        managementEntries(entries).forEachIndexed { index, module ->
            val rowTop = entryTop + index * MANAGEMENT_ENTRY_HEIGHT
            val actionWidth = ((contentWidth - PANEL_GAP * 2) / 3).coerceAtLeast(0)
            val hideOrRestore = addTrackedButton(
                left,
                rowTop + MANAGEMENT_ENTRY_LABEL_HEIGHT,
                actionWidth,
                CONTROL_HEIGHT,
                Component.translatable(
                    if (module.isVisible) "screen.latticeui.manage.hide" else "screen.latticeui.manage.restore",
                ),
            ) {
                val changed = if (module.isVisible) {
                    session.hideModule(module.instanceId)
                } else {
                    session.restoreModule(module.instanceId)
                }
                managementNotice = if (changed) null else Component.translatable("screen.latticeui.manage.no_room")
                rebuildLatticeWidgets()
            }
            hideOrRestore.active = mutationsEnabled

            val recoverLeft = left + actionWidth + PANEL_GAP
            val recover = addTrackedButton(
                recoverLeft,
                rowTop + MANAGEMENT_ENTRY_LABEL_HEIGHT,
                actionWidth,
                CONTROL_HEIGHT,
                Component.translatable("screen.latticeui.manage.recover"),
            ) {
                val changed = session.recoverModule(module.instanceId)
                managementNotice = if (changed) null else Component.translatable("screen.latticeui.manage.no_room")
                rebuildLatticeWidgets()
            }
            recover.active = mutationsEnabled

            val removeLeft = recoverLeft + actionWidth + PANEL_GAP
            val remove = addTrackedButton(
                removeLeft,
                rowTop + MANAGEMENT_ENTRY_LABEL_HEIGHT,
                (right - removeLeft).coerceAtLeast(0),
                CONTROL_HEIGHT,
                Component.translatable("screen.latticeui.manage.remove"),
            ) {
                val changed = session.removeModule(module.instanceId)
                managementNotice = if (changed) null else Component.translatable("screen.latticeui.manage.no_room")
                rebuildLatticeWidgets()
            }
            remove.active = mutationsEnabled
        }

        val previous = addTrackedButton(
            left,
            pageTop,
            MANAGEMENT_PAGE_BUTTON_WIDTH,
            CONTROL_HEIGHT,
            Component.translatable("screen.latticeui.manage.previous"),
        ) {
            managementPage = (managementPage - 1).coerceAtLeast(0)
            managementNotice = null
            rebuildLatticeWidgets()
        }
        previous.active = managementPage > 0

        val nextLeft = right - MANAGEMENT_PAGE_BUTTON_WIDTH
        val next = addTrackedButton(
            nextLeft,
            pageTop,
            MANAGEMENT_PAGE_BUTTON_WIDTH,
            CONTROL_HEIGHT,
            Component.translatable("screen.latticeui.manage.next"),
        ) {
            managementPage = (managementPage + 1).coerceAtMost(pageCount - 1)
            managementNotice = null
            rebuildLatticeWidgets()
        }
        next.active = managementPage + 1 < pageCount
    }

    private fun renderGrid(guiGraphics: GuiGraphics) {
        val anchorX = width / 2.0
        val anchorY = height / 2.0
        val firstColumn = ceil(-anchorX / GRID_SIZE).toInt()
        val lastColumn = ceil((width - anchorX) / GRID_SIZE).toInt()
        val firstRow = ceil(-anchorY / GRID_SIZE).toInt()
        val lastRow = ceil((height - anchorY) / GRID_SIZE).toInt()

        for (column in firstColumn..lastColumn) {
            val lineX = anchorX + column * GRID_SIZE
            if (lineX >= 0.0 && lineX <= width) {
                renderTranslatedFill(guiGraphics, lineX, 0.0, 0, 0, 1, height, GRID_LINE_COLOR)
            }
        }
        for (row in firstRow..lastRow) {
            val lineY = anchorY + row * GRID_SIZE
            if (lineY >= 0.0 && lineY <= height) {
                renderTranslatedFill(guiGraphics, 0.0, lineY, 0, 0, width, 1, GRID_LINE_COLOR)
            }
        }
        renderTranslatedFill(guiGraphics, anchorX, 0.0, -1, 0, 1, height, GRID_ANCHOR_COLOR)
        renderTranslatedFill(guiGraphics, 0.0, anchorY, 0, -1, width, 1, GRID_ANCHOR_COLOR)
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

    private fun renderModule(guiGraphics: GuiGraphics, module: ModuleView, mouseX: Double, mouseY: Double) {
        when (module.type) {
            ModuleType.EXAMPLE_COUNTER -> renderCounterModule(guiGraphics, module, mouseX, mouseY)
            ModuleType.EXAMPLE_CARD -> renderCardModule(guiGraphics, module)
        }
    }

    private fun renderCounterModule(guiGraphics: GuiGraphics, module: ModuleView, mouseX: Double, mouseY: Double) {
        val bounds = module.displayBounds ?: return
        val actionBounds = module.actionBounds ?: return
        val pose = guiGraphics.pose()
        val actionHovered = session.mode == LayoutMode.USE &&
            actionBounds.contains(mouseX, mouseY) &&
            !isPointerOverOverlay(mouseX, mouseY)
        val outlineColor = moduleOutlineColor(module)

        pose.pushPose()
        try {
            pose.translate(bounds.left.toFloat(), bounds.top.toFloat(), 0.0f)
            val moduleWidth = bounds.width.roundToInt()
            val moduleHeight = bounds.height.roundToInt()
            val actionLeft = (actionBounds.left - bounds.left).roundToInt()
            val actionTop = (actionBounds.top - bounds.top).roundToInt()
            val actionRight = (actionBounds.right - bounds.left).roundToInt()
            val actionBottom = (actionBounds.bottom - bounds.top).roundToInt()
            val actionColor = when {
                session.mode == LayoutMode.EDIT -> ACTION_DISABLED
                module.isActionPressed -> ACTION_PRESSED
                actionHovered -> ACTION_HOVERED
                else -> ACTION_BACKGROUND
            }

            guiGraphics.fill(0, 0, moduleWidth, moduleHeight, MODULE_BACKGROUND)
            guiGraphics.renderOutline(0, 0, moduleWidth, moduleHeight, outlineColor)
            guiGraphics.drawString(font, Component.translatable("screen.latticeui.example.title"), 12, 12, TEXT_COLOR)
            guiGraphics.drawString(
                font,
                Component.translatable("screen.latticeui.example.count", module.counterCount ?: 0),
                12,
                34,
                TEXT_COLOR,
            )
            guiGraphics.fill(actionLeft, actionTop, actionRight, actionBottom, actionColor)
            guiGraphics.renderOutline(
                actionLeft,
                actionTop,
                actionRight - actionLeft,
                actionBottom - actionTop,
                if (session.mode == LayoutMode.EDIT) ACTION_DISABLED_OUTLINE else outlineColor,
            )
            guiGraphics.drawCenteredString(
                font,
                Component.translatable("screen.latticeui.example.increment"),
                (actionLeft + actionRight) / 2,
                actionTop + 6,
                if (session.mode == LayoutMode.EDIT) DISABLED_TEXT_COLOR else TEXT_COLOR,
            )
            if (session.mode == LayoutMode.EDIT) {
                guiGraphics.drawString(
                    font,
                    Component.translatable("screen.latticeui.mode.editing"),
                    12,
                    48,
                    EDITING_COLOR,
                )
            }
        } finally {
            pose.popPose()
        }
    }

    private fun renderCardModule(guiGraphics: GuiGraphics, module: ModuleView) {
        val bounds = module.displayBounds ?: return
        val pose = guiGraphics.pose()

        pose.pushPose()
        try {
            pose.translate(bounds.left.toFloat(), bounds.top.toFloat(), 0.0f)
            val moduleWidth = bounds.width.roundToInt()
            val moduleHeight = bounds.height.roundToInt()
            guiGraphics.fill(0, 0, moduleWidth, moduleHeight, CARD_BACKGROUND)
            guiGraphics.renderOutline(0, 0, moduleWidth, moduleHeight, moduleOutlineColor(module))
            guiGraphics.drawString(font, Component.translatable(module.type.titleTranslationKey), 8, 8, TEXT_COLOR)
            guiGraphics.drawString(
                font,
                Component.translatable("screen.latticeui.example.card.instance", module.instanceNumber),
                8,
                28,
                CARD_TEXT_COLOR,
            )
        } finally {
            pose.popPose()
        }
    }

    private fun renderManagementPanel(guiGraphics: GuiGraphics) {
        val bounds = managementBounds ?: return
        val left = bounds.left.toInt()
        val top = bounds.top.toInt()
        val right = bounds.right.toInt()
        val bottom = bounds.bottom.toInt()
        val contentLeft = left + PANEL_PADDING
        val contentRight = right - PANEL_PADDING

        guiGraphics.fill(left, top, right, bottom, MANAGEMENT_BACKGROUND)
        guiGraphics.renderOutline(left, top, right - left, bottom - top, MANAGEMENT_OUTLINE)
        guiGraphics.drawString(font, Component.translatable("screen.latticeui.manage.title"), contentLeft, top + 6, TEXT_COLOR)

        val entryTop = top + PANEL_HEADER_HEIGHT + CONTROL_HEIGHT + PANEL_GAP
        managementEntries(session.moduleViews).forEachIndexed { index, module ->
            val rowTop = entryTop + index * MANAGEMENT_ENTRY_HEIGHT
            val entryName = Component.translatable(
                "screen.latticeui.manage.entry",
                Component.translatable(module.type.titleTranslationKey),
                module.instanceNumber,
            )
            val status = moduleStatus(module)
            guiGraphics.drawString(font, entryName, contentLeft, rowTop + 2, TEXT_COLOR)
            guiGraphics.drawString(font, status, contentRight - font.width(status), rowTop + 2, MANAGEMENT_STATUS_COLOR)
        }

        val pageTop = bottom - MANAGEMENT_PAGE_HEIGHT
        val noticeTop = pageTop - MANAGEMENT_NOTICE_HEIGHT
        val notice = if (session.mode == LayoutMode.USE) {
            Component.translatable("screen.latticeui.manage.edit_required")
        } else {
            managementNotice
        }
        if (notice != null) {
            guiGraphics.drawCenteredString(font, notice, (left + right) / 2, noticeTop + 3, MANAGEMENT_STATUS_COLOR)
        }
        guiGraphics.drawCenteredString(
            font,
            Component.literal("${managementPage + 1}/${pageCount(session.moduleViews.size)}"),
            (left + right) / 2,
            pageTop + 6,
            MANAGEMENT_STATUS_COLOR,
        )
    }

    private fun moduleOutlineColor(module: ModuleView): Int = when {
        module.isDragging && !module.isDragPreviewValid -> DRAG_INVALID_OUTLINE
        module.isDragging -> DRAG_VALID_OUTLINE
        else -> MODULE_OUTLINE
    }

    private fun moduleStatus(module: ModuleView): Component = Component.translatable(
        when {
            !module.isVisible -> "screen.latticeui.manage.status.hidden"
            module.isOffscreen -> "screen.latticeui.manage.status.offscreen"
            else -> "screen.latticeui.manage.status.visible"
        },
    )

    private fun isPointerOverOverlay(mouseX: Double, mouseY: Double): Boolean =
        managementBounds?.contains(mouseX, mouseY) == true || nativeWidgetBounds.any { bounds -> bounds.contains(mouseX, mouseY) }

    private fun addTrackedButton(
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        message: Component,
        onPress: () -> Unit,
    ): Button {
        nativeWidgetBounds += UiRect(left.toDouble(), top.toDouble(), width.toDouble(), height.toDouble())
        return addRenderableWidget(
            Button.builder(message) { onPress() }.bounds(left, top, width, height).build(),
        )
    }

    private fun cancelScreenInput() {
        managementCapturedButton = null
        session.cancelInput()
        clearNativeWidgetInput()
    }

    private fun managementEntries(entries: List<ModuleView>): List<ModuleView> {
        val first = managementPage * managementPageSize
        return entries.drop(first).take(managementPageSize)
    }

    private fun pageCount(entryCount: Int): Int = ((entryCount + managementPageSize - 1) / managementPageSize).coerceAtLeast(1)

    private fun managementPanelBounds(): UiRect {
        val panelWidth = (width - PANEL_MARGIN * 2).coerceAtMost(MANAGEMENT_WIDTH).coerceAtLeast(0)
        val panelHeight = (height - MANAGEMENT_TOP - PANEL_MARGIN).coerceAtLeast(0)
        return UiRect(
            left = (width - PANEL_MARGIN - panelWidth).toDouble(),
            top = MANAGEMENT_TOP.toDouble(),
            width = panelWidth.toDouble(),
            height = panelHeight.toDouble(),
        )
    }

    private fun toolbarLayout(): ToolbarLayout {
        val availableWidth = (width - TOOLBAR_MARGIN * 2).coerceAtLeast(0)
        val preferredTotal = PREFERRED_CONTROL_WIDTHS.sum() + PREFERRED_CONTROL_GAP * (PREFERRED_CONTROL_WIDTHS.size - 1)
        if (availableWidth >= preferredTotal) {
            return ToolbarLayout(
                left = (width - preferredTotal) / 2,
                gap = PREFERRED_CONTROL_GAP,
                widths = PREFERRED_CONTROL_WIDTHS.copyOf(),
            )
        }

        val gap = if (availableWidth >= COMPACT_CONTROL_GAP * 3) COMPACT_CONTROL_GAP else 0
        val controlsWidth = (availableWidth - gap * 3).coerceAtLeast(0)
        val modeWidth = controlsWidth * 36 / 100
        val managementWidth = controlsWidth * 27 / 100
        val resetWidth = controlsWidth * 20 / 100
        val closeWidth = controlsWidth - modeWidth - managementWidth - resetWidth
        return ToolbarLayout(
            left = (width - controlsWidth - gap * 3) / 2,
            gap = gap,
            widths = intArrayOf(modeWidth, managementWidth, resetWidth, closeWidth),
        )
    }

    private fun modeButtonMessage(): Component = Component.translatable(
        if (session.mode == LayoutMode.USE) {
            "screen.latticeui.mode.switch_to_edit"
        } else {
            "screen.latticeui.mode.switch_to_use"
        },
    )

    private fun clearNativeWidgetInput() {
        clearFocus()
        setDragging(false)
    }

    private data class ToolbarLayout(
        val left: Int,
        val gap: Int,
        val widths: IntArray,
    )

    private companion object {
        const val TOOLBAR_TOP = 10
        const val TOOLBAR_MARGIN = 4
        const val CONTROL_HEIGHT = 20
        const val PREFERRED_CONTROL_GAP = 4
        const val COMPACT_CONTROL_GAP = 2
        val PREFERRED_CONTROL_WIDTHS = intArrayOf(96, 76, 58, 54)

        const val PANEL_MARGIN = 8
        const val MANAGEMENT_TOP = 38
        const val MANAGEMENT_WIDTH = 196
        const val PANEL_PADDING = 6
        const val PANEL_GAP = 3
        const val PANEL_HEADER_HEIGHT = 20
        const val MANAGEMENT_ENTRY_HEIGHT = 34
        const val MANAGEMENT_ENTRY_LABEL_HEIGHT = 13
        const val MANAGEMENT_NOTICE_HEIGHT = 14
        const val MANAGEMENT_PAGE_HEIGHT = 22
        const val MANAGEMENT_PAGE_BUTTON_WIDTH = 46
        const val MAX_MANAGEMENT_ENTRIES = 3

        val MODULE_BACKGROUND = 0xE61A2233.toInt()
        val CARD_BACKGROUND = 0xE6253447.toInt()
        val MODULE_OUTLINE = 0xFF8AA4C8.toInt()
        val DRAG_VALID_OUTLINE = 0xFF75D88A.toInt()
        val DRAG_INVALID_OUTLINE = 0xFFFF6B6B.toInt()
        val ACTION_BACKGROUND = 0xFF476A9F.toInt()
        val ACTION_HOVERED = 0xFF5D85C2.toInt()
        val ACTION_PRESSED = 0xFF314A70.toInt()
        val ACTION_DISABLED = 0xFF4A4F59.toInt()
        val ACTION_DISABLED_OUTLINE = 0xFF747B88.toInt()
        val GRID_LINE_COLOR = 0x2C8AA4C8
        val GRID_ANCHOR_COLOR = 0x708AA4C8
        val MANAGEMENT_BACKGROUND = 0xF0141B2A.toInt()
        val MANAGEMENT_OUTLINE = 0xFFB4C7E8.toInt()
        val TEXT_COLOR = 0xFFFFFFFF.toInt()
        val CARD_TEXT_COLOR = 0xFFCDD7E8.toInt()
        val DISABLED_TEXT_COLOR = 0xFFB2B8C2.toInt()
        val EDITING_COLOR = 0xFFFFD37A.toInt()
        val MANAGEMENT_STATUS_COLOR = 0xFFB9C8DD.toInt()
    }
}

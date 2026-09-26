package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutStore
import com.nullsora.latticeui.layout.LayoutTransferFailure
import com.nullsora.latticeui.layout.LayoutTransferResult
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import com.mojang.logging.LogUtils
import java.nio.file.Path
import net.minecraft.Util
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW

class LatticeUIScreen : Screen(Component.translatable("screen.latticeui.title")) {
    private lateinit var session: LayoutSession
    private var layoutStore: LayoutStore? = null
    private var missingScope = false
    private var removalHandled = false
    private var lastAttemptedRevision = 0L
    private val toolbarWidgets = mutableListOf<Button>()
    private val toolbarBounds = mutableListOf<UiRect>()
    private val performanceMeasurement = UiPerformanceMeasurement()
    private var performanceToggleHeld = false
    private val managementPanel by lazy { ManagementPanel(
        session = session,
        requestRebuild = { rebuildLatticeWidgets() },
        clearNativeInput = { clearNativeWidgetInput() },
        exportFileName = { layoutStore?.exportPath(session)?.fileName?.toString() },
        listTransferFiles = { layoutStore?.listTransferFiles() ?: emptyList() },
        exportLayout = { layoutStore?.exportLayout(session) ?: LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
        importLayout = { fileName -> layoutStore?.importLayout(session, fileName) ?: LayoutTransferResult.Failed(LayoutTransferFailure.NO_SESSION) },
        openExportDirectory = ::openExportDirectory,
    ) }

    private fun openExportDirectory(directory: Path): Boolean = try {
        // Match vanilla's resource-pack folder button; AWT Desktop is not supported in every game runtime.
        Util.getPlatform().openPath(directory)
        true
    } catch (exception: Exception) {
        LogUtils.getLogger().warn("Could not open LatticeUI exports directory", exception)
        false
    }

    override fun init() {
        if (!this::session.isInitialized) {
            val scope = clientLayoutScope(getMinecraft())
            if (scope != null) {
                layoutStore = LayoutStore(getMinecraft().gameDirectory.toPath().resolve("config/latticeui/layouts"))
                session = layoutStore!!.open(scope, LayoutKind.BACKPACK, EXAMPLE_TYPES)
            } else {
                missingScope = true
                session = LayoutSession(availableTypes = EXAMPLE_TYPES)
            }
        }
        managementPanel.cancelInput()
        session.resize(width, height)
        rebuildLatticeWidgets()
    }

    override fun tick() {
        super.tick()
        if (!session.hasInputConsumption && !managementPanel.hasPointerCapture) {
            persistCommittedLayout()
        }
    }

    override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val drawStartedAt = if (performanceMeasurement.isRecording) System.nanoTime() else 0L
        val client = getMinecraft()
        val window = client.window
        val moduleMouseX = client.mouseHandler.xpos() * window.guiScaledWidth.toDouble() /
            window.screenWidth.coerceAtLeast(1).toDouble()
        val moduleMouseY = client.mouseHandler.ypos() * window.guiScaledHeight.toDouble() /
            window.screenHeight.coerceAtLeast(1).toDouble()

        renderBackground(guiGraphics, mouseX, mouseY, partialTick)
        val modules = session.visibleModuleViews
        LatticeModuleRenderer.render(
            guiGraphics = guiGraphics,
            font = font,
            viewportWidth = width,
            viewportHeight = height,
            mode = session.mode,
            editGridGuide = if (session.mode == LayoutMode.EDIT) session.editGridGuide(managementPanel.gridReferenceInstanceId) else null,
            modules = modules,
            mouseX = moduleMouseX,
            mouseY = moduleMouseY,
            isPointerOverOverlay = ::isPointerOverOverlay,
        )
        val pose = guiGraphics.pose()
        pose.pushPose()
        try {
            // Font glyphs sit slightly above their module's fills in the depth buffer. Draw the
            // whole overlay on a higher plane so its panel covers those glyphs as well.
            pose.translate(0.0f, 0.0f, OVERLAY_DEPTH)
            managementPanel.render(guiGraphics, font, mouseX, mouseY, partialTick)
            toolbarWidgets.forEach { widget -> widget.render(guiGraphics, mouseX, mouseY, partialTick) }
            renderPerformanceIndicator(guiGraphics)
            renderLayoutWarning(guiGraphics)
        } finally {
            pose.popPose()
        }

        if (drawStartedAt != 0L) {
            performanceMeasurement.recordFrame(
                drawNanos = System.nanoTime() - drawStartedAt,
                dimensions = measurementDimensions(),
                visibleCount = modules.size,
                mode = session.mode,
            )
        }
    }

    override fun mouseClicked(mouseX: Double, mouseY: Double, button: Int): Boolean {
        if (session.hasInputConsumption || managementPanel.hasPointerCapture) {
            return true
        }

        if (isPointerOverWarning(mouseX, mouseY)) {
            clearNativeWidgetInput()
            return true
        }
        val clickedManagementPanel = managementPanel.capturePointerIfInside(mouseX, mouseY, button)
        if (super.mouseClicked(mouseX, mouseY, button)) {
            clearNativeWidgetInput()
            return true
        }
        if (clickedManagementPanel) {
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
            if (hadDragCapture && !session.hasInputCapture && managementPanel.isOpen) {
                rebuildLatticeWidgets()
            }
            clearNativeWidgetInput()
            return true
        }
        if (managementPanel.releasePointerCapture(button)) {
            clearNativeWidgetInput()
            return true
        }
        if (isPointerOverWarning(mouseX, mouseY)) {
            clearNativeWidgetInput()
            return true
        }
        if (super.mouseReleased(mouseX, mouseY, button)) {
            clearNativeWidgetInput()
            return true
        }
        if (managementPanel.blocksPointer(mouseX, mouseY)) {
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
        if (managementPanel.hasPointerCapture) {
            return true
        }
        if (isPointerOverWarning(mouseX, mouseY)) return true
        if (super.mouseDragged(mouseX, mouseY, button, dragX, dragY)) {
            return true
        }

        return managementPanel.blocksPointer(mouseX, mouseY)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (session.hasInputConsumption || managementPanel.hasPointerCapture) {
            return true
        }
        if (isPointerOverWarning(mouseX, mouseY)) return true
        if (managementPanel.mouseScrolled(mouseX, mouseY, scrollY)) {
            return true
        }

        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_F8) {
            if (!performanceToggleHeld) {
                performanceToggleHeld = true
                togglePerformanceMeasurement()
            }
            return true
        }

        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun keyReleased(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (keyCode == GLFW.GLFW_KEY_F8) {
            performanceToggleHeld = false
            return true
        }

        return super.keyReleased(keyCode, scanCode, modifiers)
    }

    override fun onClose() {
        cancelScreenInput()
        super.onClose()
    }

    override fun removed() {
        if (!removalHandled && this::session.isInitialized) {
            removalHandled = true
            stopPerformanceMeasurement("screen removed", showNotice = false)
            cancelScreenInput()
            session.close()
            // A prior tick may have failed for a transient I/O reason. Retry once on removal;
            // the store skips unchanged successful saves without touching the file.
            layoutStore?.saveIfChanged(session)
            // The screen is about to vanish; keep failures visible on the game HUD as well.
            layoutWarningKey()?.let { key ->
                try {
                    getMinecraft().gui.setOverlayMessage(Component.translatable(key), false)
                } catch (_: Exception) {
                    // A notice must never prevent the screen from closing.
                }
            }
        }
        super.removed()
    }

    override fun isPauseScreen(): Boolean = false

    private fun rebuildLatticeWidgets() {
        clearWidgets()
        clearNativeWidgetInput()
        toolbarWidgets.clear()
        toolbarBounds.clear()
        addToolbarWidgets()
        managementPanel.rebuild(width, height, if (layoutWarningKey() != null) WARNING_HEIGHT else 0) {
            button -> addRenderableWidget(button)
        }
    }

    private fun persistCommittedLayout() {
        val store = layoutStore ?: return
        val revision = session.layoutRevision
        if (revision == lastAttemptedRevision) return
        lastAttemptedRevision = revision // Same failing revision never retries/logs on each tick or removal.
        val before = layoutWarningKey()
        store.saveIfChanged(session)
        if (!removalHandled && layoutWarningKey() != before) rebuildLatticeWidgets()
    }

    private fun addToolbarWidgets() {
        val layout = toolbarLayout()
        var buttonLeft = layout.left
        addToolbarButton(buttonLeft, TOOLBAR_TOP, layout.widths[0], CONTROL_HEIGHT, modeButtonMessage()) {
            cancelScreenInput()
            session.toggleMode()
            managementPanel.clearNotice()
            rebuildLatticeWidgets()
        }
        buttonLeft += layout.widths[0] + layout.gap

        addToolbarButton(
            buttonLeft,
            TOOLBAR_TOP,
            layout.widths[1],
            CONTROL_HEIGHT,
            Component.translatable(if (managementPanel.isOpen) "screen.latticeui.manage.close" else "screen.latticeui.manage.open"),
            Tooltip.create(Component.translatable("screen.latticeui.manage.performance_hint")),
        ) {
            cancelScreenInput()
            managementPanel.toggleOpen()
            rebuildLatticeWidgets()
        }
        buttonLeft += layout.widths[1] + layout.gap

        addToolbarButton(
            buttonLeft,
            TOOLBAR_TOP,
            layout.widths[2],
            CONTROL_HEIGHT,
            Component.translatable("screen.latticeui.reset"),
        ) {
            cancelScreenInput()
            session.resetToDefaultLayout()
            managementPanel.resetAfterLayoutReset()
            rebuildLatticeWidgets()
        }
        buttonLeft += layout.widths[2] + layout.gap

        addToolbarButton(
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

    private fun addToolbarButton(
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        message: Component,
        tooltip: Tooltip? = null,
        onPress: () -> Unit,
    ): Button {
        toolbarBounds += UiRect(left.toDouble(), top.toDouble(), width.toDouble(), height.toDouble())
        val builder = Button.builder(message) { onPress() }.bounds(left, top, width, height)
        builder.tooltip(tooltip)
        return addRenderableWidget(builder.build()).also(toolbarWidgets::add)
    }

    private fun togglePerformanceMeasurement() {
        if (!performanceMeasurement.isRecording) {
            performanceMeasurement.start(
                dimensions = measurementDimensions(),
                layoutMetrics = session.layoutMetrics,
                visibleCount = session.visibleModuleViews.size,
                mode = session.mode,
            )
            managementPanel.showNotice(Component.translatable("screen.latticeui.performance.started"))
            if (managementPanel.isOpen) {
                rebuildLatticeWidgets()
            }
        } else {
            stopPerformanceMeasurement("F8", showNotice = true)
        }
    }

    private fun stopPerformanceMeasurement(reason: String, showNotice: Boolean) {
        if (!performanceMeasurement.stop(
                reason = reason,
                endDimensions = measurementDimensions(),
                endLayoutMetrics = session.layoutMetrics,
                visibleCount = session.visibleModuleViews.size,
                mode = session.mode,
            )
        ) {
            return
        }
        if (showNotice) {
            managementPanel.showNotice(Component.translatable("screen.latticeui.performance.stopped"))
            if (managementPanel.isOpen) {
                rebuildLatticeWidgets()
            }
        }
    }

    private fun measurementDimensions(): UiMeasurementDimensions {
        val window = getMinecraft().window
        return UiMeasurementDimensions(
            guiWidth = width,
            guiHeight = height,
            windowWidth = window.screenWidth,
            windowHeight = window.screenHeight,
            guiScale = window.guiScale,
        )
    }

    private fun renderPerformanceIndicator(guiGraphics: GuiGraphics) {
        if (!performanceMeasurement.isRecording || width <= 0 || height <= 0) {
            return
        }
        val maxWidth = minOf(PERFORMANCE_INDICATOR_WIDTH, (width - INDICATOR_MARGIN * 2).coerceAtLeast(0))
        if (maxWidth <= 0) {
            return
        }
        val text = ClientText.clipped(font, Component.translatable("screen.latticeui.performance.recording"), maxWidth)
        val textWidth = font.width(text)
        val left = INDICATOR_MARGIN
        val top = (height - FONT_LINE_HEIGHT - INDICATOR_MARGIN).coerceAtLeast(0)
        guiGraphics.fill(left - 2, top - 2, left + textWidth + 2, top + FONT_LINE_HEIGHT + 2, PERFORMANCE_INDICATOR_BACKGROUND)
        guiGraphics.drawString(font, text, left, top, PERFORMANCE_INDICATOR_TEXT)
    }

    private fun layoutWarningKey(): String? = when {
        missingScope -> "screen.latticeui.layout.no_scope"
        else -> layoutStore?.warning(session)?.translationKey
    }

    private fun renderLayoutWarning(guiGraphics: GuiGraphics) {
        val key = layoutWarningKey() ?: return
        if (width <= 0 || height <= 0) return
        val top = (height - WARNING_HEIGHT).coerceAtLeast(0)
        guiGraphics.fill(0, top, width, height, WARNING_BACKGROUND)
        ClientText.draw(guiGraphics, font, Component.translatable(key), WARNING_MARGIN, top + 4,
            (width - WARNING_MARGIN * 2).coerceAtLeast(0), WARNING_TEXT)
    }

    private fun isPointerOverOverlay(mouseX: Double, mouseY: Double): Boolean =
        managementPanel.blocksPointer(mouseX, mouseY) || toolbarBounds.any { bounds -> bounds.contains(mouseX, mouseY) } ||
            isPointerOverWarning(mouseX, mouseY)

    private fun isPointerOverWarning(mouseX: Double, mouseY: Double): Boolean =
        layoutWarningKey() != null && mouseX >= 0 && mouseX < width && mouseY >= (height - WARNING_HEIGHT).coerceAtLeast(0) && mouseY < height

    private fun cancelScreenInput() {
        managementPanel.cancelInput()
        session.cancelInput()
        clearNativeWidgetInput()
    }

    private fun clearNativeWidgetInput() {
        clearFocus()
        setDragging(false)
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
        return ToolbarLayout(
            left = (width - controlsWidth - gap * 3) / 2,
            gap = gap,
            widths = intArrayOf(modeWidth, managementWidth, resetWidth, controlsWidth - modeWidth - managementWidth - resetWidth),
        )
    }

    private fun modeButtonMessage(): Component = Component.translatable(
        if (session.mode == LayoutMode.USE) "screen.latticeui.mode.switch_to_edit" else "screen.latticeui.mode.switch_to_use",
    )

    private data class ToolbarLayout(
        val left: Int,
        val gap: Int,
        val widths: IntArray,
    )

    private companion object {
        val EXAMPLE_TYPES = listOf(ModuleType.EXAMPLE_COUNTER, ModuleType.EXAMPLE_CARD)
        const val TOOLBAR_TOP = 10
        const val TOOLBAR_MARGIN = 4
        const val CONTROL_HEIGHT = 20
        const val PREFERRED_CONTROL_GAP = 4
        const val COMPACT_CONTROL_GAP = 2
        val PREFERRED_CONTROL_WIDTHS = intArrayOf(96, 76, 58, 54)
        const val INDICATOR_MARGIN = 4
        const val PERFORMANCE_INDICATOR_WIDTH = 18
        const val OVERLAY_DEPTH = 100.0f
        const val FONT_LINE_HEIGHT = 9
        val PERFORMANCE_INDICATOR_BACKGROUND = 0xD0802424.toInt()
        val PERFORMANCE_INDICATOR_TEXT = 0xFFFFFFFF.toInt()
        const val WARNING_HEIGHT = 19
        const val WARNING_MARGIN = 6
        val WARNING_BACKGROUND = 0xE0982929.toInt()
        val WARNING_TEXT = 0xFFFFFFFF.toInt()
    }
}

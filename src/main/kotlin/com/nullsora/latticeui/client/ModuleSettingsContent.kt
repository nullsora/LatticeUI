package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleView
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.network.chat.Component

/** One instance's named arrangements or constrained size steps, plus its screen anchor. */
internal class ModuleSettingsContent(
    private val session: LayoutSession,
    private val surface: ManagementSurface,
    private val instanceId: String,
    private val showNotice: (Component?) -> Unit,
    private val onBack: () -> Unit,
    private val requestRebuild: () -> Unit,
) : ManagementContent {
    private var module: ModuleView? = null

    fun exists(): Boolean = session.moduleViews.any { it.instanceId == instanceId }

    override val selectedModule: ModuleView? get() = module
    override val header: Component get() = module?.let {
        Component.translatable("screen.latticeui.manage.settings.title",
            Component.translatable(it.type.titleTranslationKey), it.instanceNumber)
    } ?: Component.translatable("screen.latticeui.manage.title")
    override val height: Int get() = backTop + PANEL_CONTROL_HEIGHT
    override val noticeTop: Int get() = anchorGridTop + 3 * (PANEL_CONTROL_HEIGHT + PANEL_GAP)
    private val anchorLabelTop: Int get() = module?.type?.variants?.takeIf { it.isNotEmpty() }?.let { variants ->
        VARIANT_BUTTON_TOP + variants.size * (PANEL_CONTROL_HEIGHT + PANEL_GAP) + 4
    } ?: ANCHOR_LABEL_TOP
    private val anchorGridTop: Int get() = anchorLabelTop + 11
    private val backTop: Int get() = noticeTop + PANEL_NOTICE_HEIGHT + PANEL_GAP

    override fun prepare() {
        module = session.moduleViews.firstOrNull { it.instanceId == instanceId }
    }

    override fun build() {
        val view = module ?: return
        val editable = session.mode == LayoutMode.EDIT
        if (view.type.variants.isNotEmpty()) {
            view.type.variants.forEachIndexed { index, variant ->
                surface.button(surface.left, VARIANT_BUTTON_TOP + index * (PANEL_CONTROL_HEIGHT + PANEL_GAP),
                    surface.width, Component.translatable(variant.titleTranslationKey)) {
                    val changed = session.setVariant(instanceId, variant.stableId)
                    showNotice(if (changed) null else Component.translatable("screen.latticeui.manage.size_unavailable"))
                    requestRebuild()
                }.active = editable && view.variantId != variant.stableId
            }
        } else {
            val controls = sizeControls()
            val limits = Tooltip.create(Component.translatable("screen.latticeui.manage.size_limits",
                view.type.minSize.width, view.type.maxSize.width, view.type.minSize.height,
                view.type.maxSize.height, view.type.sizeStep.width))

            surface.button(controls.minusLeft, WIDTH_ROW, controls.buttonWidth, Component.literal("-"), limits) {
                adjustSize(-view.type.sizeStep.width, 0)
            }.active = editable && view.size.width > view.type.minSize.width
            surface.button(controls.plusLeft, WIDTH_ROW, controls.buttonWidth, Component.literal("+"), limits) {
                adjustSize(view.type.sizeStep.width, 0)
            }.active = editable && view.size.width < view.type.maxSize.width
            surface.button(controls.minusLeft, HEIGHT_ROW, controls.buttonWidth, Component.literal("-"), limits) {
                adjustSize(0, -view.type.sizeStep.height)
            }.active = editable && view.size.height > view.type.minSize.height
            surface.button(controls.plusLeft, HEIGHT_ROW, controls.buttonWidth, Component.literal("+"), limits) {
                adjustSize(0, view.type.sizeStep.height)
            }.active = editable && view.size.height < view.type.maxSize.height
        }

        val cellWidth = ((surface.width - PANEL_GAP * 2).coerceAtLeast(0) / 3).coerceAtLeast(1)
        LayoutAnchor.entries.forEachIndexed { index, anchor ->
            val column = index % 3
            val left = if (column == 2) surface.right - cellWidth else surface.left + column * (cellWidth + PANEL_GAP)
            surface.button(left, anchorGridTop + index / 3 * (PANEL_CONTROL_HEIGHT + PANEL_GAP), cellWidth,
                Component.translatable(anchor.translationKey),
                Tooltip.create(Component.translatable("screen.latticeui.manage.anchor.tooltip", Component.translatable(anchor.translationKey)))) {
                val changed = session.setAnchor(instanceId, anchor)
                showNotice(if (changed) null else Component.translatable("screen.latticeui.manage.change_rejected"))
                requestRebuild()
            }.active = editable && view.anchor != anchor
        }
        surface.button(surface.left, backTop, surface.width, Component.translatable("screen.latticeui.manage.back")) {
            onBack()
        }
    }

    private fun adjustSize(deltaWidth: Int, deltaHeight: Int) {
        val view = session.moduleViews.firstOrNull { it.instanceId == instanceId } ?: return
        val changed = session.resizeModule(instanceId, view.size.width + deltaWidth, view.size.height + deltaHeight)
        showNotice(if (changed) null else Component.translatable("screen.latticeui.manage.size_unavailable"))
        requestRebuild()
    }

    override fun render(gui: GuiGraphics, font: Font) {
        val view = module ?: return
        if (view.type.variants.isNotEmpty()) {
            val selected = view.type.variants.firstOrNull { it.stableId == view.variantId }
            ClientText.draw(gui, font, Component.translatable("screen.latticeui.manage.variant",
                selected?.let { Component.translatable(it.titleTranslationKey) } ?: Component.literal("?")),
                surface.left, surface.y(0), surface.width, TEXT_COLOR)
        } else {
            val labelWidth = (sizeControls().minusLeft - surface.left - PANEL_GAP).coerceAtLeast(0)
            ClientText.draw(gui, font, Component.translatable("screen.latticeui.manage.width", view.size.width),
                surface.left, surface.y(WIDTH_ROW) + 6, labelWidth, TEXT_COLOR)
            ClientText.draw(gui, font, Component.translatable("screen.latticeui.manage.height", view.size.height),
                surface.left, surface.y(HEIGHT_ROW) + 6, labelWidth, TEXT_COLOR)
        }
        ClientText.draw(gui, font, Component.translatable("screen.latticeui.manage.anchor", Component.translatable(view.anchor.translationKey)),
            surface.left, surface.y(anchorLabelTop), surface.width, TEXT_COLOR)
    }

    private fun sizeControls(): SizeControls {
        val buttonWidth = minOf(20, ((surface.width - PANEL_GAP) / 2).coerceAtLeast(1))
        val plusLeft = surface.right - buttonWidth
        return SizeControls((plusLeft - PANEL_GAP - buttonWidth).coerceAtLeast(surface.left), plusLeft, buttonWidth)
    }

    private data class SizeControls(val minusLeft: Int, val plusLeft: Int, val buttonWidth: Int)

    private companion object {
        const val WIDTH_ROW = 0
        const val HEIGHT_ROW = WIDTH_ROW + PANEL_CONTROL_HEIGHT + PANEL_GAP
        const val ANCHOR_LABEL_TOP = HEIGHT_ROW + PANEL_CONTROL_HEIGHT + PANEL_GAP
        const val VARIANT_BUTTON_TOP = 14
        val TEXT_COLOR = 0xFFFFFFFF.toInt()
    }
}

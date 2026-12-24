package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.theme.UiColors
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.navigation.CommonInputs
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent

/** Reads the actual value, so a rejected layout edit never leaves the knob in the proposed position. */
internal class ModuleTitleSwitch(
    label: Component,
    width: Int,
    private val current: () -> ModuleTitleDisplay,
    private val change: (ModuleTitleDisplay) -> Unit,
) : AbstractButton(0, 0, width, 20, label) {
    val hoverEnabled get() = current() == ModuleTitleDisplay.ON_HOVER

    override fun onPress() {
        if (active && visible) change(if (hoverEnabled) ModuleTitleDisplay.ALWAYS else ModuleTitleDisplay.ON_HOVER)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (!active || !visible || !CommonInputs.selected(keyCode)) return false
        if (ClientModuleInputRetirement.isRetiredKey(keyCode, scanCode)) return true
        // Keep this physical press consumed even if the edit moves the panel or changes focus.
        ClientModuleInputRetirement.retireKey(keyCode, scanCode)
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun renderWidget(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val left = x + (width - TRACK_WIDTH) / 2
        val top = y + (height - TRACK_HEIGHT) / 2
        val enabled = hoverEnabled
        val knob = if (enabled) left + TRACK_WIDTH - TRACK_HEIGHT + 2 else left + 2
        gui.fill(left, top, left + TRACK_WIDTH, top + TRACK_HEIGHT, when {
            !active -> UiColors.disabled
            enabled -> UiColors.active
            else -> UiColors.control
        })
        gui.renderOutline(left, top, TRACK_WIDTH, TRACK_HEIGHT, if (isHoveredOrFocused) UiColors.outline else UiColors.border)
        gui.fill(knob, top + 2, knob + TRACK_HEIGHT - 4, top + TRACK_HEIGHT - 2, if (active) UiColors.text else UiColors.muted)
    }

    override fun createNarrationMessage(): MutableComponent =
        Component.empty().append(message).append(": ")
            .append(Component.translatable("screen.latticeui.title_display.${current().id}"))

    override fun updateWidgetNarration(output: NarrationElementOutput) = defaultButtonNarrationText(output)

    companion object {
        fun hint(): Component = Component.translatable("screen.latticeui.title_display.switch_hint")

        private const val TRACK_WIDTH = 28
        private const val TRACK_HEIGHT = 12
    }
}

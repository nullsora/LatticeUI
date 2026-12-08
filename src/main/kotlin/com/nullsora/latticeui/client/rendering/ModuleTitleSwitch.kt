package com.nullsora.latticeui.client.rendering

import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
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
        gui.fill(left, top, left + TRACK_WIDTH, top + TRACK_HEIGHT, if (enabled) ON else OFF)
        gui.renderOutline(left, top, TRACK_WIDTH, TRACK_HEIGHT, if (isHoveredOrFocused) HIGHLIGHT else BORDER)
        gui.fill(knob, top + 2, knob + TRACK_HEIGHT - 4, top + TRACK_HEIGHT - 2, KNOB)
    }

    override fun createNarrationMessage(): MutableComponent =
        Component.empty().append(message).append(": ")
            .append(Component.translatable("screen.latticeui.title_display.${current().id}"))

    override fun updateWidgetNarration(output: NarrationElementOutput) = defaultButtonNarrationText(output)

    companion object {
        fun hint(): Component = Component.translatable("screen.latticeui.title_display.switch_hint")

        private const val TRACK_WIDTH = 28
        private const val TRACK_HEIGHT = 12
        private val ON = 0xFF2F684C.toInt()
        private val OFF = 0xFF333D50.toInt()
        private val BORDER = 0xFF7D93B5.toInt()
        private val HIGHLIGHT = 0xFFB4C7E8.toInt()
        private val KNOB = 0xFFF2F5FF.toInt()
    }
}

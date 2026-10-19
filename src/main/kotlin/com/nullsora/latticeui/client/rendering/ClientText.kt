package com.nullsora.latticeui.client.rendering

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence

/** Preserve the local pixel budget without rounding a translated module's screen-space origin. */
internal object ClientText {
    fun clipped(font: Font, text: Component, maxWidth: Int): FormattedCharSequence =
        Language.getInstance().getVisualOrder(font.substrByWidth(text, maxWidth.coerceAtLeast(0)))

    fun draw(gui: GuiGraphics, font: Font, text: Component, x: Int, y: Int, width: Int, color: Int) {
        if (width > 0) gui.drawString(font, clipped(font, text, width), x, y, color)
    }

    fun centered(gui: GuiGraphics, font: Font, text: Component, centerX: Int, y: Int, width: Int, color: Int) {
        if (width <= 0) return
        val clipped = clipped(font, text, width)
        gui.drawString(font, clipped, centerX - font.width(clipped) / 2, y, color)
    }

    fun wrapped(gui: GuiGraphics, font: Font, text: Component?, x: Int, y: Int, width: Int, color: Int) {
        if (text == null || width <= 0) return
        font.split(text, width).take(2).forEachIndexed { index, line ->
            gui.drawString(font, line, x, y + index * 9, color)
        }
    }
}

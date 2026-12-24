package com.nullsora.latticeui.client.theme

internal enum class BaseColor { PANEL, CONTROL, BORDER, ACCENT, TEXT }

internal data class Palette(val panel: Int, val control: Int, val border: Int, val accent: Int, val text: Int) {
    operator fun get(role: BaseColor): Int = when (role) {
        BaseColor.PANEL -> panel
        BaseColor.CONTROL -> control
        BaseColor.BORDER -> border
        BaseColor.ACCENT -> accent
        BaseColor.TEXT -> text
    }

    fun with(role: BaseColor, value: Int): Palette = when (role) {
        BaseColor.PANEL -> copy(panel = value)
        BaseColor.CONTROL -> copy(control = value)
        BaseColor.BORDER -> copy(border = value)
        BaseColor.ACCENT -> copy(accent = value)
        BaseColor.TEXT -> copy(text = value)
    }

    // Tint RGB only. A transparent control stays transparent even when hovered.
    private fun tint(base: Int, target: Int, percent: Int): Int {
        fun channel(shift: Int): Int {
            val from = (base ushr shift) and 255
            val to = (target ushr shift) and 255
            return ((from * (100 - percent) + to * percent + 50) / 100) shl shift
        }
        return (base and -0x1000000) or channel(16) or channel(8) or channel(0)
    }

    val muted = tint(text, panel, 32)
    // 1.21.1 Font.adjustColor treats alpha 0..3 as opaque legacy RGB. Skip only themed
    // glyph draws in that range; shapes, hit testing and raw Minecraft RGB are unaffected.
    private fun fontColor(argb: Int) = argb.takeIf { it ushr 24 >= 4 }
    val fontText = fontColor(text)
    val fontMuted = fontColor(muted)
    val hover = tint(control, accent, 22)
    val pressed = tint(control, panel, 55)
    val disabled = tint(control, panel, 70)
    val active = tint(control, accent, 38)
    val outline = tint(accent, text, 20)

    companion object {
        private val HEX = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")
        fun parse(hex: String): Int? {
            if (!HEX.matches(hex)) return null
            val argb = hex.drop(1).toLong(16).toInt()
            return if (hex.length == 7) argb or -0x1000000 else argb
        }

        fun hex(value: Int) = "#" + value.toUInt().toString(16).padStart(8, '0').uppercase()
    }
}

/** Read at draw time, never cached by widgets or attached to a player, world, or layout. */
object UiColors {
    internal val library = PaletteLibrary()
    private val colors get() = library.active
    val panel get() = colors.panel
    val control get() = colors.control
    val border get() = colors.border
    val accent get() = colors.accent
    val text get() = colors.text
    val muted get() = colors.muted
    internal val fontText get() = colors.fontText
    internal val fontMuted get() = colors.fontMuted
    val hover get() = colors.hover
    val pressed get() = colors.pressed
    val disabled get() = colors.disabled
    val active get() = colors.active
    val outline get() = colors.outline
}

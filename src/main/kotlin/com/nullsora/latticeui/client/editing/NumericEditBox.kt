package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.client.theme.UiColors
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW.*
import java.math.BigDecimal
import kotlin.math.floor

internal enum class EditFeedback(val color: Int?) { NONE(null), ERROR(0xFFFF6666.toInt()), NORMALIZED(0xFFFFAE44.toInt()) }
internal enum class EditResult { SAVED, GEOMETRY, SAVE_FAILED, INVALID }

internal data class NumericSpec(val minimum: Double, val maximum: Double, val step: Double) {
    fun normalize(value: Double): Double {
        val bounded = value.coerceIn(minimum, maximum)
        val units = (bounded - minimum) / step
        val lower = floor(units)
        return (minimum + (if (units - lower > 0.5) lower + 1 else lower) * step).coerceIn(minimum, maximum)
    }
    fun canStep(value: Double, delta: Double) = (value + delta).let { it.isFinite() && it in minimum..maximum && normalize(it) == it }
}

/** Native text selection, cursor movement, clipboard and character routing; no shadow text model. */
internal class NumericEditBox(
    font: Font,
    message: Component,
    val spec: NumericSpec,
    private val current: () -> Double,
    private val ownerValid: () -> Boolean,
    private val submit: (Double) -> EditResult,
) : EditBox(font, 0, 0, 60, 20, message) {
    var feedback = EditFeedback.NONE
        private set
    var failure: EditResult? = null
        private set
    private var baseline = current()
    private var observedText = ""
    private var internalChange = false
    val dirty get() = value != format(baseline)

    init {
        setMaxLength(MAX_LENGTH)
        setFilter { candidate ->
            val valid = candidate.length <= MAX_LENGTH && candidate.matches(SYNTAX) &&
                (candidate.toDoubleOrNull()?.isFinite() != false)
            if (!valid && !internalChange) reject()
            valid
        }
        setResponder { text ->
            if (!internalChange && text != observedText) { feedback = EditFeedback.NONE; failure = null }
            observedText = text
        }
        replace(format(baseline))
    }

    override fun insertText(textToWrite: String) {
        if (!visible || !ownerValid()) return
        // Vanilla filters control characters and truncates long pastes. Reject the entire original
        // operation before that happens, so "1\n2" can never silently become a different number.
        if (textToWrite.length > MAX_LENGTH || textToWrite.any { it !in '0'..'9' && it != '-' && it != '.' } ||
            value.length - highlighted.length + textToWrite.length > MAX_LENGTH) { reject(); return }
        super.insertText(textToWrite)
    }

    override fun charTyped(codePoint: Char, modifiers: Int): Boolean {
        if (!visible || !ownerValid() || !isFocused) return false
        if (codePoint !in '0'..'9' && codePoint != '-' && codePoint != '.') { reject(); return true }
        return super.charTyped(codePoint, modifiers)
    }

    override fun keyPressed(keyCode: Int, scanCode: Int, modifiers: Int): Boolean {
        if (!visible || !ownerValid() || !isFocused) return false
        return when (keyCode) {
            GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> { confirm(); setFocused(false); true }
            GLFW_KEY_ESCAPE -> { cancelDraft(); true }
            else -> super.keyPressed(keyCode, scanCode, modifiers)
        }
    }

    fun stepButton(delta: Double, label: Component, x: Int, y: Int, width: Int, changed: () -> Unit = {}): Button {
        lateinit var button: Button
        button = PanelButton(Button.builder(label) {
            if (button.visible && button.active && visible && ownerValid() && spec.canStep(current(), delta)) {
                setFocused(false)
                step(delta)
                changed()
            }
        }.bounds(x, y, width, 20))
        button.visible = visible
        button.active = spec.canStep(current(), delta)
        return button
    }

    fun refreshBaseline() {
        val next = current()
        if (next == baseline) return
        val preserve = dirty
        baseline = next
        if (!preserve) replace(format(next))
    }

    fun confirm(): Boolean {
        if (!visible || !ownerValid()) return false
        val number = if (value.endsWith('.') || value.isEmpty() || value == "-") null else value.toDoubleOrNull()?.takeIf { it.isFinite() }
        if (number == null) {
            baseline = current(); replace(format(baseline)); reject(); return false
        }
        val normalized = spec.normalize(number)
        val result = if (normalized == current()) EditResult.SAVED else submit(normalized)
        if (result != EditResult.SAVED) { feedback = EditFeedback.ERROR; failure = result; return false }
        if (!visible || !ownerValid()) return false // A synchronous host callback may retire this target.
        baseline = current()
        replace(format(baseline))
        feedback = if (normalized != number) EditFeedback.NORMALIZED else EditFeedback.NONE
        failure = null
        return true
    }

    fun step(delta: Double) {
        if (!visible || !ownerValid() || !spec.canStep(current(), delta)) return
        val result = submit(current() + delta)
        if (result == EditResult.SAVED) {
            if (!visible || !ownerValid()) return
            baseline = current(); replace(format(baseline)); feedback = EditFeedback.NONE; failure = null
        }
        else { feedback = EditFeedback.ERROR; failure = result }
    }

    fun cancelDraft() { baseline = current(); replace(format(baseline)); feedback = EditFeedback.NONE; failure = null; setFocused(false) }
    private fun reject() { feedback = EditFeedback.ERROR; failure = EditResult.INVALID }
    private fun replace(text: String) {
        internalChange = true
        try { value = text; observedText = text } finally { internalChange = false }
    }
    // Suppress only the sprite. Keep EditBox's native 4px inset for cursor and mouse selection.
    override fun isBordered() = false
    override fun getInnerWidth() = (width - 8).coerceAtLeast(0)

    override fun renderWidget(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        gui.fill(x, y, x + width, y + height, if (isHovered) UiColors.hover else UiColors.control)
        gui.renderOutline(x, y, width, height, feedback.color ?: if (isHoveredOrFocused) UiColors.outline else UiColors.border)
        setTextColor(UiColors.fontText ?: return)
        super.renderWidget(gui, mouseX, mouseY, partialTick)
    }

    companion object {
        private const val MAX_LENGTH = 384 // Includes the plain decimal expansion of every finite Double.
        private val SYNTAX = Regex("-?[0-9]*(\\.[0-9]*)?")
        fun format(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    }
}

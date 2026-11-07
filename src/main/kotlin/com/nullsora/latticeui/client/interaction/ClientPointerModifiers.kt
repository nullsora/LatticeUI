package com.nullsora.latticeui.client.interaction

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import org.lwjgl.glfw.GLFW

/** ScreenEvent mouse callbacks have no modifiers in pinned NeoForge 21.1.264. */
internal object ClientPointerModifiers {
    /** Sample at the shared pointer-event boundary, never from a cached render/key-binding state. */
    fun current(): Int {
        val window = Minecraft.getInstance()?.window?.window ?: return 0
        if (window == 0L) return 0
        return sample { InputConstants.isKeyDown(window, it) }
    }

    /** Physical GLFW flags, including both sides; macOS Super is not rewritten as Control. */
    fun sample(down: (Int) -> Boolean): Int {
        var modifiers = 0
        if (down(GLFW.GLFW_KEY_LEFT_SHIFT) || down(GLFW.GLFW_KEY_RIGHT_SHIFT)) modifiers = modifiers or GLFW.GLFW_MOD_SHIFT
        if (down(GLFW.GLFW_KEY_LEFT_CONTROL) || down(GLFW.GLFW_KEY_RIGHT_CONTROL)) modifiers = modifiers or GLFW.GLFW_MOD_CONTROL
        if (down(GLFW.GLFW_KEY_LEFT_ALT) || down(GLFW.GLFW_KEY_RIGHT_ALT)) modifiers = modifiers or GLFW.GLFW_MOD_ALT
        if (down(GLFW.GLFW_KEY_LEFT_SUPER) || down(GLFW.GLFW_KEY_RIGHT_SUPER)) modifiers = modifiers or GLFW.GLFW_MOD_SUPER
        return modifiers
    }
}

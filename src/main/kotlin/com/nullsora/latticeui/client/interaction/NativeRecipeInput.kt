package com.nullsora.latticeui.client.interaction

/** The native Screen's child-widget phase only; its subsequent slot gesture remains native. */
internal fun sharedOverlayNativeWidgetClick(visibleBankTarget: Boolean, nativeWidgets: () -> Boolean): Boolean =
    if (visibleBankTarget) false else nativeWidgets()

/** Whether the host may close ahead of the original Screen's recipe/search key handling. */
internal fun sharedOverlayOwnsCloseKey(inputBlocked: Boolean): Boolean = inputBlocked

enum class NativeRecipeKeyRoute { ORIGINAL_SCREEN, BANK_PARENT }

/** Native adapter choice after the host's waiting/navigation guards, not inventory authority. */
object NativeRecipeKeys {
    @JvmStatic fun isCloseKey(keyCode: Int, inventoryClose: Boolean): Boolean =
        keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE || inventoryClose

    @JvmStatic fun route(bankTarget: Boolean, keyCode: Int, inventoryClose: Boolean, searchFocused: Boolean = false): NativeRecipeKeyRoute =
        if (bankTarget && !searchFocused && !isCloseKey(keyCode, inventoryClose)) NativeRecipeKeyRoute.BANK_PARENT
        else NativeRecipeKeyRoute.ORIGINAL_SCREEN
}

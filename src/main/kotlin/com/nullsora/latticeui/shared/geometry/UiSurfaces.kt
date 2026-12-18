package com.nullsora.latticeui.shared.geometry

import com.nullsora.latticeui.layout.UiRect

/** Single semantic order vocabulary, independent of native drawing and input adapters. */
enum class UiLayer(val number: Int, val firstZ: Int, val lastZ: Int) {
    NATIVE(0, 0, 0), GRID(5, 1000, 1999),
    MODULE(10, 2000, 2999), EDIT(20, 3000, 3999), IN_PLACE(30, 4000, 4999),
    MANAGEMENT(40, 5000, 5999), POPUP(50, 6000, 6999), TOOLTIP(60, 7000, 7999), CURSOR(70, 8000, 8999),
}

enum class UiSurface(val layer: UiLayer, val z: Int, val acceptsPointer: Boolean = false) {
    NATIVE_SOURCE_BACKGROUND(UiLayer.NATIVE, 0), GRID(UiLayer.GRID, 1000),
    MODULE(UiLayer.MODULE, 2000, true), SLOT(UiLayer.MODULE, 2200), AVATAR(UiLayer.MODULE, 2300),
    SLOT_HIGHLIGHT(UiLayer.MODULE, 2450), MODULE_LABEL(UiLayer.MODULE, 2500), MODULE_LABEL_ITEM(UiLayer.MODULE, 2550),
    CONTROLS(UiLayer.MODULE, 2600, true), MODULE_TITLE(UiLayer.MODULE, 2650, true), MODULE_TITLE_ITEM(UiLayer.MODULE, 2660),
    MODULE_HOVER(UiLayer.MODULE, 2700, true), HOVER_SLOT(UiLayer.MODULE, 2720),
    HOVER_SLOT_HIGHLIGHT(UiLayer.MODULE, 2940), HOVER_TITLE(UiLayer.MODULE, 2960, true),
    HOVER_TITLE_ITEM(UiLayer.MODULE, 2970), HOVER_CONTROLS(UiLayer.MODULE, 2980),
    MODULE_PREVIEW(UiLayer.EDIT, 3100), MODULE_PREVIEW_ITEM(UiLayer.EDIT, 3110), EDIT_OUTLINE(UiLayer.EDIT, 3200),
    PROTECTION(UiLayer.EDIT, 3300, true), IN_PLACE(UiLayer.IN_PLACE, 4000, true),
    MANAGEMENT(UiLayer.MANAGEMENT, 5200, true), BANNER(UiLayer.MANAGEMENT, 5500, true),
    TASKBAR(UiLayer.MANAGEMENT, 5600, true),
    POPUP(UiLayer.POPUP, 6000, true), TOOLTIP(UiLayer.TOOLTIP, 7000), CURSOR(UiLayer.CURSOR, 8200),
}

internal data class UiSurfaceHit(val surface: UiSurface, val bounds: UiRect, val visible: Boolean = true)

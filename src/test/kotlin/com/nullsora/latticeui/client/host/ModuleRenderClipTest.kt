package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.rendering.extensions.moduleContentClip
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.navigation.ScreenRectangle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ModuleRenderClipTest {
    @Test fun `module raster clip includes only complete logical pixels inside viewport and caller scissor`() {
        assertEquals(ScreenRectangle(10, 4, 10, 29), moduleContentClip(UiRect(-1.5, 3.25, 40.3, 30.4), 100, 100,
            ScreenRectangle(10, 0, 10, 100)))
        assertEquals(ScreenRectangle.empty(), moduleContentClip(UiRect(110.0, 20.0, 20.0, 20.0), 100, 100))
        assertEquals(ScreenRectangle(10, 0, 10, 100), moduleContentClip(null, 100, 100, ScreenRectangle(10, 0, 10, 100)))
    }
}

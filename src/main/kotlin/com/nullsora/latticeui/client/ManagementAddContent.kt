package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component

/** Full-width, scrollable list of all optional module definitions. */
internal class ManagementAddContent(
    private val session: LayoutSession,
    private val surface: ManagementSurface,
    private val showNotice: (Component?) -> Unit,
    private val onBack: () -> Unit,
    private val requestRebuild: () -> Unit,
) : ManagementContent {
    override val header: Component get() = Component.translatable("screen.latticeui.manage.add.title")
    override val noticeTop: Int get() = TYPE_TOP + session.moduleTypes.size * TYPE_STEP + PANEL_GAP
    override val height: Int get() = noticeTop + PANEL_NOTICE_HEIGHT

    override fun prepare() = Unit

    override fun build() {
        surface.button(surface.left, 0, surface.width, Component.translatable("screen.latticeui.manage.back")) {
            onBack()
        }
        session.moduleTypes.forEachIndexed { index, type ->
            surface.button(surface.left, TYPE_TOP + index * TYPE_STEP, surface.width,
                Component.translatable(type.addTranslationKey)) {
                val added = session.addModule(type) != null
                showNotice(if (added) null else Component.translatable("screen.latticeui.manage.no_room_add"))
                requestRebuild()
            }.active = session.mode == LayoutMode.EDIT && session.canAdd(type)
        }
    }

    override fun render(gui: GuiGraphics, font: Font) = Unit

    private companion object {
        const val TYPE_STEP = PANEL_CONTROL_HEIGHT + PANEL_GAP
        const val TYPE_TOP = PANEL_CONTROL_HEIGHT + 6
    }
}

package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.api.client.ModuleAvailability
import com.nullsora.latticeui.layout.ModuleType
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
    private val requestRebuild: () -> Unit,
    private val moduleAvailability: () -> Map<ModuleType, ModuleAvailability> = { emptyMap() },
    private val textHeight: (Component, Int) -> Int = { _, _ -> PANEL_NOTICE_HEIGHT },
) : ManagementContent {
    var availabilityNotice: Component? = null
        private set
    private var availabilityHeight = 0
    override val header: Component get() = Component.translatable("screen.latticeui.manage.add.title")
    override val noticeTop: Int get() = TYPE_TOP + session.moduleTypes.size * TYPE_STEP + PANEL_GAP
    override val height: Int get() = noticeTop + PANEL_NOTICE_HEIGHT + availabilityHeight

    override fun prepare() {
        // The supplier reads the runtime's last non-render snapshot, never a provider or probe.
        val explanations = moduleAvailability().mapNotNull { (type, state) ->
            val reason = when (state) {
                ModuleAvailability.Available -> return@mapNotNull null
                is ModuleAvailability.Waiting -> state.reason
                is ModuleAvailability.Unavailable -> state.reason
            }
            Component.empty().append(Component.translatable(type.definition.titleTranslationKey))
                .append("\n").append(reason)
        }
        availabilityNotice = explanations.takeIf { it.isNotEmpty() }?.let { messages ->
            Component.empty().also { feedback ->
                messages.forEachIndexed { index, message ->
                    if (index > 0) feedback.append("\n\n")
                    feedback.append(message)
                }
            }
        }
        availabilityHeight = availabilityNotice?.let { textHeight(it, surface.width).coerceAtLeast(PANEL_NOTICE_HEIGHT) } ?: 0
    }

    override fun build() {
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
        const val TYPE_TOP = 0
    }
}

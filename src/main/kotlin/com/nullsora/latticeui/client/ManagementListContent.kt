package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.ScreenProtectionSession
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.network.chat.Component

/** Module inventory, pagination, and edit-only hide/recover/remove actions. */
internal class ManagementListContent(
    private val session: LayoutSession,
    private val surface: ManagementSurface,
    private val showNotice: (Component?) -> Unit,
    private val openSettings: (String) -> Unit,
    private val openAdd: () -> Unit,
    private val openTransfer: () -> Unit,
    private val requestRebuild: () -> Unit,
    private val endCarriedContainer: (String, Boolean) -> Unit = { _, _ -> },
    private val openProtection: (() -> Unit)? = null,
    private val protection: ScreenProtectionSession? = null,
    private val setProtectionEnabled: (Boolean) -> Unit = {},
    private val textHeight: (Component, Int) -> Int = { _, _ -> PANEL_NOTICE_HEIGHT },
    private val canEditModules: () -> Boolean = { session.mode == LayoutMode.EDIT },
) : ManagementContent {
    private var page = 0
    private var entries: List<ModuleView> = emptyList()
    private var pageCount = 1
    private lateinit var layout: Layout
    private var explanationTop = 0
    private var explanationHeight = 0
    val protectionExplanation: Component? get() = protection?.let { settings ->
        settings.warning?.let { Component.translatable("screen.latticeui.protection.warning.${it.name.lowercase()}") }
            ?: if (!settings.enabled) Component.translatable("screen.latticeui.protection.disabled_short") else null
    }

    override val header: Component get() = Component.translatable("screen.latticeui.manage.title")
    override val height: Int get() = layout.height
    override val noticeTop: Int get() = layout.noticeTop

    fun resetPage() { page = 0 }

    override fun prepare() {
        explanationHeight = protectionExplanation?.let { textHeight(it, surface.width).coerceAtLeast(9) + PANEL_GAP } ?: 0
        if (protection?.enabled == false) {
            entries = emptyList()
            explanationTop = 23
            val noticeTop = explanationTop + explanationHeight
            layout = Layout(0, 0, true, noticeTop, 0, noticeTop + PANEL_NOTICE_HEIGHT)
            return
        }
        val all = session.moduleViews
        pageCount = ((all.size + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)
        page = page.coerceIn(0, pageCount - 1)
        entries = all.drop(page * PAGE_SIZE).take(PAGE_SIZE)

        explanationTop = (PANEL_CONTROL_HEIGHT + PANEL_GAP) * if (openProtection == null) 1 else 3
        val entryTop = explanationTop + explanationHeight
        val compact = surface.width < COMPACT_ACTION_WIDTH
        val entryHeight = if (compact) COMPACT_ENTRY_HEIGHT else ENTRY_HEIGHT
        val noticeTop = entryTop + entries.size * entryHeight + PANEL_GAP
        val pageTop = noticeTop + PANEL_NOTICE_HEIGHT + PANEL_GAP
        layout = Layout(entryTop, entryHeight, compact, noticeTop, pageTop,
            pageTop + PANEL_CONTROL_HEIGHT + PANEL_GAP + PANEL_CONTROL_HEIGHT)
    }

    override fun build() {
        if (protection?.enabled == false) {
            surface.button(surface.left, 0, surface.width, Component.translatable("screen.latticeui.protection.enable")) {
                setProtectionEnabled(true)
            }.active = protection.writable
            return
        }
        surface.button(surface.left, 0, surface.width, Component.translatable("screen.latticeui.manage.add.open"), confirmDraft = false) {
            openAdd()
        }.active = session.moduleTypes.isNotEmpty()
        openProtection?.let { open ->
            surface.button(surface.left, PANEL_CONTROL_HEIGHT + PANEL_GAP, surface.width,
                Component.translatable("screen.latticeui.protection.open"), confirmDraft = false) { open() }
        }
        protection?.let { settings ->
            surface.button(surface.left, 2 * (PANEL_CONTROL_HEIGHT + PANEL_GAP), surface.width,
                Component.translatable("screen.latticeui.protection.disable")) { setProtectionEnabled(false) }.active = settings.writable
        }
        entries.forEachIndexed { index, module ->
            addEntry(module, layout.entryTop + index * layout.entryHeight)
        }
        val pageWidth = minOf(PAGE_BUTTON_WIDTH, ((surface.width - PANEL_GAP).coerceAtLeast(1) / 2).coerceAtLeast(1))
        surface.button(surface.left, layout.pageTop, pageWidth,
            Component.translatable("screen.latticeui.manage.previous")) {
            page = (page - 1).coerceAtLeast(0)
            showNotice(null)
            surface.resetScroll()
            requestRebuild()
        }.active = page > 0
        surface.button(surface.right - pageWidth, layout.pageTop, pageWidth,
            Component.translatable("screen.latticeui.manage.next")) {
            page = (page + 1).coerceAtMost(pageCount - 1)
            showNotice(null)
            surface.resetScroll()
            requestRebuild()
        }.active = page + 1 < pageCount
        surface.button(surface.left, layout.pageTop + PANEL_CONTROL_HEIGHT + PANEL_GAP, surface.width,
            Component.translatable("screen.latticeui.transfer.open"), confirmDraft = false) {
            openTransfer()
        }
    }

    private fun addEntry(module: ModuleView, relativeTop: Int) {
        val editable = session.mode == LayoutMode.EDIT
        val actionTop = relativeTop + LABEL_HEIGHT
        if (module.type.isCarried) {
            val half = ((surface.width - PANEL_GAP) / 2).coerceAtLeast(1)
            if (session.mode == LayoutMode.USE) {
                surface.button(surface.left, actionTop, surface.width, Component.translatable("screen.latticeui.carried_container.end")) {
                    endCarriedContainer(module.instanceId, true)
                    requestRebuild()
                }
            } else {
                surface.button(surface.left, actionTop, half, Component.translatable("screen.latticeui.manage.settings"), confirmDraft = false) {
                    openSettings(module.instanceId)
                }.active = canEditModules() && module.isVisible && !module.isTemporarilyCollapsed
                surface.button(surface.right - half, actionTop, half, Component.translatable("screen.latticeui.manage.remove")) {
                    // The host must revoke the server session before removing the layout instance.
                    endCarriedContainer(module.instanceId, false)
                    requestRebuild()
                }
            }
            return
        }
        val actionWidth = if (layout.compact) {
            ((surface.width - PANEL_GAP).coerceAtLeast(0) / 2).coerceAtLeast(1)
        } else {
            ((surface.width - PANEL_GAP * 3).coerceAtLeast(0) / 4).coerceAtLeast(1)
        }
        surface.button(surface.left, actionTop, actionWidth,
            Component.translatable(if (module.isVisible) "screen.latticeui.manage.hide" else "screen.latticeui.manage.restore")) {
            val changed = if (module.isVisible) session.hideModule(module.instanceId) else session.restoreModule(module.instanceId)
            showNotice(if (changed) null else Component.translatable("screen.latticeui.manage.no_room_recover"))
            requestRebuild()
        }.active = editable && module.type != ModuleType.INVENTORY_CONTROLS

        val secondLeft = if (layout.compact) surface.right - actionWidth else surface.left + actionWidth + PANEL_GAP
        surface.button(secondLeft, actionTop, actionWidth, Component.translatable("screen.latticeui.manage.recover"),
            Tooltip.create(Component.translatable("screen.latticeui.manage.recover.tooltip"))) {
            val changed = session.recoverModule(module.instanceId)
            showNotice(if (changed) null else Component.translatable("screen.latticeui.manage.no_room_recover"))
            requestRebuild()
        }.active = editable && module.type != ModuleType.INVENTORY_CONTROLS

        val settingsLeft = if (layout.compact) surface.left else secondLeft + actionWidth + PANEL_GAP
        val settingsTop = if (layout.compact) actionTop + PANEL_CONTROL_HEIGHT + PANEL_GAP else actionTop
        surface.button(settingsLeft, settingsTop, actionWidth, Component.translatable("screen.latticeui.manage.settings"), confirmDraft = false) {
            openSettings(module.instanceId)
        }.also {
            it.active = canEditModules() && module.isVisible && !module.isTemporarilyCollapsed
            if (!it.active) it.setTooltip(Tooltip.create(Component.translatable(when {
                !canEditModules() -> "screen.latticeui.manage.edit_required"
                !module.isVisible -> "screen.latticeui.manage.state.hidden"
                module.isOffscreen -> "screen.latticeui.manage.state.collapsed_out_of_bounds"
                else -> "screen.latticeui.manage.state.collapsed_conflict"
            })))
        }
        val removeLeft = if (layout.compact) surface.right - actionWidth else settingsLeft + actionWidth + PANEL_GAP
        surface.button(removeLeft, settingsTop, actionWidth, Component.translatable("screen.latticeui.manage.remove")) {
            val changed = session.removeModule(module.instanceId)
            showNotice(if (changed) null else Component.translatable("screen.latticeui.manage.change_rejected"))
            requestRebuild()
        }.active = editable && module.type != ModuleType.INVENTORY_CONTROLS
    }

    override fun render(gui: GuiGraphics, font: Font) {
        protectionExplanation?.let { message ->
            if (surface.width > 0) font.split(message, surface.width).forEachIndexed { index, line ->
                gui.drawString(font, line, surface.left, surface.y(explanationTop) + index * 9,
                    if (protection?.warning != null) 0xFFFF7777.toInt() else STATUS_COLOR)
            }
        }
        if (protection?.enabled == false) return
        entries.forEachIndexed { index, module ->
            val rowTop = surface.y(layout.entryTop + index * layout.entryHeight)
            val name = Component.translatable("screen.latticeui.manage.entry",
                Component.translatable(module.type.titleTranslationKey), module.instanceNumber)
            val status = ClientText.clipped(font, status(module), (surface.width * STATUS_WIDTH_PERCENT / 100).coerceAtLeast(0))
            val statusWidth = font.width(status)
            ClientText.draw(gui, font, name, surface.left, rowTop + 2,
                surface.width - statusWidth - PANEL_GAP, TEXT_COLOR)
            if (statusWidth > 0) gui.drawString(font, status, surface.right - statusWidth, rowTop + 2, STATUS_COLOR)
        }
        ClientText.centered(gui, font, Component.literal("${page + 1}/$pageCount"),
            (surface.left + surface.right) / 2, surface.y(layout.pageTop) + 6,
            surface.width - PAGE_BUTTON_WIDTH * 2 - PANEL_GAP * 2, STATUS_COLOR)
    }

    private fun status(module: ModuleView): Component = Component.translatable(when {
        !module.isVisible -> "screen.latticeui.manage.status.hidden"
        module.isTemporarilyCollapsed && module.isOffscreen -> "screen.latticeui.manage.status.collapsed_out_of_bounds"
        module.isTemporarilyCollapsed -> "screen.latticeui.manage.status.collapsed_conflict"
        module.isOffscreen -> "screen.latticeui.manage.status.out_of_bounds"
        else -> "screen.latticeui.manage.status.visible"
    })

    private data class Layout(
        val entryTop: Int,
        val entryHeight: Int,
        val compact: Boolean,
        val noticeTop: Int,
        val pageTop: Int,
        val height: Int,
    )

    private companion object {
        const val PAGE_SIZE = 3
        const val COMPACT_ACTION_WIDTH = 200
        const val COMPACT_ENTRY_HEIGHT = 56
        const val ENTRY_HEIGHT = 34
        const val LABEL_HEIGHT = 13
        const val PAGE_BUTTON_WIDTH = 46
        const val STATUS_WIDTH_PERCENT = 45
        val TEXT_COLOR = 0xFFFFFFFF.toInt()
        val STATUS_COLOR = 0xFFB9C8DD.toInt()
    }
}

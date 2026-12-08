package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.client.rendering.ClientText
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.protection.ScreenProtectionSession
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.network.chat.Component

/** Compact recovery inventory. Visible targets are managed by their in-place panel. */
internal class ManagementListContent(
    private val ui: LayoutUiSession,
    private val surface: ManagementSurface,
    private val showNotice: (Component?) -> Unit,
    private val openAdd: () -> Unit,
    private val openTransfer: () -> Unit,
    private val requestRebuild: () -> Unit,
    private val openProtection: (() -> Unit)? = null,
    private val protection: ScreenProtectionSession? = null,
    private val setProtectionEnabled: (Boolean) -> Unit = {},
    private val textHeight: (Component, Int) -> Int = { _, _ -> PANEL_NOTICE_HEIGHT },
    private val hasRegisteredTypes: () -> Boolean = { false },
    private val openVanillaInventory: (() -> Unit)? = null,
) : ManagementContent {
    private val session get() = ui.layout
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
            layout = Layout(0, noticeTop, 0, noticeTop + PANEL_NOTICE_HEIGHT)
            return
        }
        val all = session.moduleViews.filter { !it.type.isCarried && (!it.isVisible || it.isOffscreen || it.isTemporarilyCollapsed) }
        pageCount = ((all.size + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)
        page = page.coerceIn(0, pageCount - 1)
        entries = all.drop(page * PAGE_SIZE).take(PAGE_SIZE)

        val headerRows = when {
            openProtection != null -> 3
            openVanillaInventory != null -> 2
            else -> 1
        }
        explanationTop = (PANEL_CONTROL_HEIGHT + PANEL_GAP) * headerRows
        val entryTop = explanationTop + explanationHeight
        val noticeTop = entryTop + entries.size * ENTRY_HEIGHT + PANEL_GAP
        val pageTop = noticeTop + PANEL_NOTICE_HEIGHT + PANEL_GAP
        layout = Layout(entryTop, noticeTop, pageTop,
            pageTop + (if (pageCount > 1) PANEL_CONTROL_HEIGHT + PANEL_GAP else 0) + PANEL_CONTROL_HEIGHT)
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
        }.active = session.moduleTypes.isNotEmpty() || hasRegisteredTypes()
        openVanillaInventory?.let { open ->
            surface.button(surface.left, PANEL_CONTROL_HEIGHT + PANEL_GAP, surface.width,
                Component.translatable("screen.latticeui.controls.show_vanilla_inventory"),
                confirmDraft = false, activateOnRelease = true, onPress = open)
        }
        openProtection?.let { open ->
            surface.button(surface.left, PANEL_CONTROL_HEIGHT + PANEL_GAP, surface.width,
                Component.translatable("screen.latticeui.protection.open"), confirmDraft = false) { open() }
        }
        protection?.let { settings ->
            surface.button(surface.left, 2 * (PANEL_CONTROL_HEIGHT + PANEL_GAP), surface.width,
                Component.translatable("screen.latticeui.protection.disable")) { setProtectionEnabled(false) }.active = settings.writable
        }
        entries.forEachIndexed { index, module ->
            addEntry(module, layout.entryTop + index * ENTRY_HEIGHT)
        }
        if (pageCount > 1) {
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
        }
        surface.button(surface.left, transferTop, surface.width,
            Component.translatable("screen.latticeui.transfer.open"), confirmDraft = false) {
            openTransfer()
        }
    }

    private fun addEntry(module: ModuleView, relativeTop: Int) {
        val action = if (!module.isVisible) ModuleAction.RESTORE else ModuleAction.RECOVER
        surface.button(surface.right - actionWidth, relativeTop, actionWidth, Component.translatable(action.translationKey),
            Tooltip.create(entryName(module).append("\n").append(status(module)))) {
            val result = ui.performModuleAction(module.instanceId, action)
            showNotice(when (result) {
                EditResult.SAVED -> null
                EditResult.SAVE_FAILED -> Component.translatable("screen.latticeui.inplace.save_failed")
                EditResult.GEOMETRY -> Component.translatable("screen.latticeui.manage.no_room_recover")
                EditResult.INVALID -> Component.translatable("screen.latticeui.manage.change_rejected")
            })
            requestRebuild()
        }.active = ui.canRecoverModule(module.instanceId)
    }

    private val actionWidth get() = minOf(ACTION_WIDTH, surface.width.coerceAtLeast(1))
    private val transferTop get() = layout.pageTop + if (pageCount > 1) PANEL_CONTROL_HEIGHT + PANEL_GAP else 0
    private fun entryName(module: ModuleView) = Component.translatable("screen.latticeui.manage.entry",
        Component.translatable(module.type.titleTranslationKey), module.instanceNumber)

    override fun render(gui: GuiGraphics, font: Font) {
        protectionExplanation?.let { message ->
            if (surface.width > 0) font.split(message, surface.width).forEachIndexed { index, line ->
                gui.drawString(font, line, surface.left, surface.y(explanationTop) + index * 9,
                    if (protection?.warning != null) 0xFFFF7777.toInt() else STATUS_COLOR)
            }
        }
        if (protection?.enabled == false) return
        entries.forEachIndexed { index, module ->
            val rowTop = surface.y(layout.entryTop + index * ENTRY_HEIGHT)
            val number = Component.literal("#${module.instanceNumber}")
            val numberWidth = font.width(number)
            val numberLeft = surface.right - actionWidth - PANEL_GAP - numberWidth
            ClientText.draw(gui, font, Component.translatable(module.type.titleTranslationKey), surface.left, rowTop + 6,
                numberLeft - surface.left - PANEL_GAP, TEXT_COLOR)
            ClientText.draw(gui, font, number, numberLeft, rowTop + 6, numberWidth, TEXT_COLOR)
        }
        if (pageCount > 1) ClientText.centered(gui, font, Component.literal("${page + 1}/$pageCount"),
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
        val noticeTop: Int,
        val pageTop: Int,
        val height: Int,
    )

    private companion object {
        const val PAGE_SIZE = 3
        const val ENTRY_HEIGHT = PANEL_CONTROL_HEIGHT + PANEL_GAP
        const val ACTION_WIDTH = 56
        const val PAGE_BUTTON_WIDTH = 46
        val TEXT_COLOR = 0xFFFFFFFF.toInt()
        val STATUS_COLOR = 0xFFB9C8DD.toInt()
    }
}

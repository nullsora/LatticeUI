package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.LayoutTransferFailure
import com.nullsora.latticeui.layout.LayoutTransferResult
import java.nio.file.Path
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.network.chat.Component

/** File-based sharing uses a fixed, visible export path, separate from world-scoped layout files. */
internal class ManagementTransferContent(
    private val session: LayoutSession,
    private val surface: ManagementSurface,
    private val showNotice: (Component?) -> Unit,
    private val back: () -> Unit,
    private val transferPath: () -> Path?,
    private val exportLayout: () -> LayoutTransferResult,
    private val importLayout: () -> LayoutTransferResult,
    private val requestRebuild: () -> Unit,
) : ManagementContent {
    private var confirmImport = false
    private var ignoredTypes: List<String> = emptyList()

    override val header: Component get() = Component.translatable("screen.latticeui.transfer.title")
    override val height: Int get() = NOTICE_TOP + PANEL_NOTICE_HEIGHT + 10
    override val noticeTop: Int get() = NOTICE_TOP

    fun reset() {
        confirmImport = false
        ignoredTypes = emptyList()
    }

    override fun prepare() {
        if (session.mode != LayoutMode.EDIT) confirmImport = false
    }

    override fun build() {
        surface.button(surface.left, BACK_TOP, surface.width, Component.translatable("screen.latticeui.manage.back")) {
            reset()
            back()
        }
        val path = transferPath()
        val tooltip = path?.let { Tooltip.create(Component.literal(it.toAbsolutePath().toString())) }
        surface.button(surface.left, EXPORT_TOP, surface.width, Component.translatable("screen.latticeui.transfer.export"), tooltip) {
            confirmImport = false
            ignoredTypes = emptyList()
            showNotice(message(exportLayout()))
            requestRebuild()
        }.active = path != null
        surface.button(surface.left, IMPORT_TOP, surface.width,
            Component.translatable(if (confirmImport) "screen.latticeui.transfer.confirm" else "screen.latticeui.transfer.import"),
            ignoredTypes.takeIf { it.isNotEmpty() }?.let {
                Tooltip.create(Component.literal(ignoredTypePreview()))
            } ?: tooltip) {
            if (!confirmImport) {
                confirmImport = true
                ignoredTypes = emptyList()
                showNotice(Component.translatable("screen.latticeui.transfer.confirm_notice"))
            } else {
                confirmImport = false
                showNotice(message(importLayout()))
            }
            requestRebuild()
        }.active = path != null && session.mode == LayoutMode.EDIT
    }

    override fun render(gui: GuiGraphics, font: Font) {
        ClientText.wrapped(gui, font, Component.translatable("screen.latticeui.transfer.path_hint"),
            surface.left, surface.y(HINT_TOP), surface.width, STATUS_COLOR)
        val path = transferPath()?.toAbsolutePath()?.toString()
        if (path != null && surface.width > 0) {
            font.split(Component.literal(path), surface.width).take(3).forEachIndexed { index, line ->
                gui.drawString(font, line, surface.left, surface.y(PATH_TOP) + index * 9, PATH_COLOR)
            }
        } else {
            ClientText.draw(gui, font, Component.translatable("screen.latticeui.layout.no_scope"),
                surface.left, surface.y(PATH_TOP), surface.width, STATUS_COLOR)
        }
        if (ignoredTypes.isNotEmpty()) {
            ClientText.wrapped(gui, font,
                Component.translatable("screen.latticeui.transfer.ignored_types", ignoredTypePreview()),
                surface.left, surface.y(IGNORED_TOP), surface.width, STATUS_COLOR)
        }
    }

    private fun message(result: LayoutTransferResult): Component = when (result) {
        is LayoutTransferResult.Exported -> Component.translatable("screen.latticeui.transfer.exported", result.moduleCount)
        is LayoutTransferResult.Imported -> {
            ignoredTypes = result.ignoredTypeIds
            Component.translatable("screen.latticeui.transfer.imported", result.importedCount, result.ignoredCount)
        }
        is LayoutTransferResult.Failed -> Component.translatable(when (result.reason) {
            LayoutTransferFailure.NO_SESSION -> "screen.latticeui.transfer.no_session"
            LayoutTransferFailure.EDIT_REQUIRED -> "screen.latticeui.manage.edit_required"
            LayoutTransferFailure.READ_ONLY -> "screen.latticeui.transfer.read_only"
            LayoutTransferFailure.SOURCE_UNAVAILABLE -> "screen.latticeui.transfer.source_unavailable"
            LayoutTransferFailure.FILE_MISSING -> "screen.latticeui.transfer.file_missing"
            LayoutTransferFailure.INVALID_DATA -> "screen.latticeui.transfer.invalid_data"
            LayoutTransferFailure.UNSUPPORTED_FORMAT -> "screen.latticeui.transfer.unsupported_format"
            LayoutTransferFailure.IO_ERROR -> "screen.latticeui.transfer.io_error"
            LayoutTransferFailure.SAVE_FAILED -> "screen.latticeui.transfer.save_failed"
        })
    }

    private fun ignoredTypePreview(): String = ignoredTypes.take(3).joinToString(", ") +
        if (ignoredTypes.size > 3) " (+${ignoredTypes.size - 3})" else ""

    private companion object {
        const val BACK_TOP = 0
        const val EXPORT_TOP = BACK_TOP + PANEL_CONTROL_HEIGHT + 6
        const val IMPORT_TOP = EXPORT_TOP + PANEL_CONTROL_HEIGHT + PANEL_GAP
        const val HINT_TOP = IMPORT_TOP + PANEL_CONTROL_HEIGHT + 7
        const val PATH_TOP = HINT_TOP + 22
        const val IGNORED_TOP = PATH_TOP + 28
        const val NOTICE_TOP = IGNORED_TOP + 29
        val STATUS_COLOR = 0xFFB9C8DD.toInt()
        val PATH_COLOR = 0xFFFFFFFF.toInt()
    }
}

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

/** Presents filenames from the fixed exports directory, never absolute paths. */
internal class ManagementTransferContent(
    private val session: LayoutSession,
    private val surface: ManagementSurface,
    private val showNotice: (Component?) -> Unit,
    private val back: () -> Unit,
    private val exportFileName: () -> String?,
    private val listFiles: () -> List<String>,
    private val exportLayout: () -> LayoutTransferResult,
    private val importLayout: (String) -> LayoutTransferResult,
    private val openExportDirectory: (Path) -> Boolean,
    private val requestRebuild: () -> Unit,
) : ManagementContent {
    private var selectedFile: String? = null
    private var confirmImport = false
    private var ignoredTypes: List<String> = emptyList()
    private var lastExportFileName: String? = null
    private var files: List<String> = emptyList()
    private var filesLoaded = false
    private var page = 0
    private val pageCount: Int get() = ((files.size + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)
    private val pageFiles: List<String> get() = files.drop(page * PAGE_SIZE).take(PAGE_SIZE)
    private val pagingTop: Int get() = FILE_TOP + pageFiles.size * FILE_STEP + PANEL_GAP

    override val header: Component get() = Component.translatable("screen.latticeui.transfer.title")
    override val height: Int get() = noticeTop + PANEL_NOTICE_HEIGHT + 10
    override val noticeTop: Int get() = pagingTop + 2 * FILE_STEP + 68

    fun reset() {
        selectedFile = null
        confirmImport = false
        ignoredTypes = emptyList()
        lastExportFileName = null
        files = emptyList()
        filesLoaded = false
        page = 0
    }

    override fun prepare() {
        if (exportFileName() == null) {
            lastExportFileName = null
            files = emptyList()
            filesLoaded = false
        } else if (!filesLoaded) {
            files = listFiles()
            filesLoaded = true
        }
        page = page.coerceIn(0, pageCount - 1)
        if (selectedFile !in pageFiles || session.mode != LayoutMode.EDIT) {
            selectedFile = null
            confirmImport = false
        }
    }

    override fun build() {
        surface.button(surface.left, BACK_TOP, surface.width, Component.translatable("screen.latticeui.manage.back")) {
            reset()
            back()
        }
        val name = exportFileName()
        surface.button(surface.left, EXPORT_TOP, surface.width, Component.translatable("screen.latticeui.transfer.export"),
            (lastExportFileName ?: name)?.let { Tooltip.create(Component.literal(it)) }) {
            selectedFile = null
            confirmImport = false
            ignoredTypes = emptyList()
            val result = exportLayout()
            filesLoaded = false
            if (result is LayoutTransferResult.Exported) lastExportFileName = result.path.fileName.toString()
            showNotice(if (result is LayoutTransferResult.Exported && !openExportDirectory(result.path.parent)) {
                Component.translatable("screen.latticeui.transfer.exported_open_failed", result.moduleCount, result.path.fileName.toString())
            } else message(result))
            requestRebuild()
        }.active = name != null

        pageFiles.forEachIndexed { index, file ->
            val label = Component.literal(if (file == selectedFile) "● $file" else file)
            surface.button(surface.left, FILE_TOP + index * FILE_STEP, surface.width, label,
                Tooltip.create(Component.literal(file))) {
                selectedFile = file
                confirmImport = false
                showNotice(Component.translatable("screen.latticeui.transfer.selected", file))
                requestRebuild()
            }.active = session.mode == LayoutMode.EDIT
        }
        val half = ((surface.width - PANEL_GAP) / 2).coerceAtLeast(1)
        surface.button(surface.left, pagingTop, half, Component.translatable("screen.latticeui.manage.previous")) {
            page--
            selectedFile = null
            confirmImport = false
            showNotice(null)
            requestRebuild()
        }.active = page > 0
        surface.button(surface.right - half, pagingTop, half, Component.translatable("screen.latticeui.manage.next")) {
            page++
            selectedFile = null
            confirmImport = false
            showNotice(null)
            requestRebuild()
        }.active = page + 1 < pageCount
        surface.button(surface.left, pagingTop + FILE_STEP, surface.width,
            Component.translatable("screen.latticeui.transfer.refresh")) {
            selectedFile = null
            confirmImport = false
            showNotice(null)
            filesLoaded = false
            requestRebuild()
        }.active = name != null
        surface.button(surface.left, pagingTop + 2 * FILE_STEP, surface.width,
            Component.translatable(if (confirmImport) "screen.latticeui.transfer.confirm" else "screen.latticeui.transfer.import"),
            selectedFile?.let { Tooltip.create(Component.literal(it)) }) {
            val chosen = selectedFile ?: return@button
            if (!confirmImport) {
                confirmImport = true
                ignoredTypes = emptyList()
                showNotice(Component.translatable("screen.latticeui.transfer.confirm_notice", chosen))
            } else {
                confirmImport = false
                showNotice(message(importLayout(chosen)))
            }
            requestRebuild()
        }.active = selectedFile != null && session.mode == LayoutMode.EDIT
    }

    override fun render(gui: GuiGraphics, font: Font) {
        ClientText.wrapped(gui, font, Component.translatable("screen.latticeui.transfer.path_hint"),
            surface.left, surface.y(HINT_TOP), surface.width, STATUS_COLOR)
        ClientText.draw(gui, font, Component.literal(lastExportFileName ?: exportFileName() ?: Component.translatable("screen.latticeui.layout.no_scope").string),
            surface.left, surface.y(EXPORT_NAME_TOP), surface.width, PATH_COLOR)
        ClientText.draw(gui, font, Component.translatable("screen.latticeui.transfer.files", files.size, page + 1, pageCount),
            surface.left, surface.y(FILE_LABEL_TOP), surface.width, STATUS_COLOR)
        if (ignoredTypes.isNotEmpty()) {
            ClientText.wrapped(gui, font,
                Component.translatable("screen.latticeui.transfer.ignored_types", ignoredTypePreview()),
                surface.left, surface.y(noticeTop - 24), surface.width, STATUS_COLOR)
        }
    }

    private fun message(result: LayoutTransferResult): Component = when (result) {
        is LayoutTransferResult.Exported -> Component.translatable("screen.latticeui.transfer.exported", result.moduleCount, result.path.fileName.toString())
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
        const val PAGE_SIZE = 5
        const val FILE_STEP = PANEL_CONTROL_HEIGHT + PANEL_GAP
        const val BACK_TOP = 0
        const val EXPORT_TOP = BACK_TOP + PANEL_CONTROL_HEIGHT + 6
        const val HINT_TOP = EXPORT_TOP + PANEL_CONTROL_HEIGHT + 7
        const val EXPORT_NAME_TOP = HINT_TOP + 20
        const val FILE_LABEL_TOP = EXPORT_NAME_TOP + 14
        const val FILE_TOP = FILE_LABEL_TOP + 13
        val STATUS_COLOR = 0xFFB9C8DD.toInt()
        val PATH_COLOR = 0xFFFFFFFF.toInt()
    }
}

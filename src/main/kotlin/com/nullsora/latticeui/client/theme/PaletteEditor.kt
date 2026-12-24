package com.nullsora.latticeui.client.theme

import com.mojang.math.Axis
import com.nullsora.latticeui.client.rendering.ClientText
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.Util
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.EditBox
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW.*
import kotlin.math.abs
import kotlin.math.roundToInt

/** Modal content of either host's existing management surface. No screen/menu transition. */
internal class PaletteEditor(private val library: PaletteLibrary = UiColors.library) {
    private enum class Page { EDIT, NEW, COPY, RENAME, DELETE, SAVE_AS, FILES, IMPORT }
    private data class Hit(val rect: UiRect, val press: (Double) -> Unit, val scroll: ((Int) -> Unit)? = null)
    private lateinit var draft: PaletteDraft
    private var page = Page.EDIT
    private var role = BaseColor.PANEL
    private var field: EditBox? = null
    private var fieldColor = 0
    private var files = emptyList<String>()
    private var firstFile = 0
    private var imported: NamedPalette? = null
    private var status: Component? = null
    private var error = false
    private var slider: ((Double) -> Unit)? = null
    private val hits = mutableListOf<Hit>()
    private var area: UiRect? = null
    val isOpen get() = ::draft.isInitialized && library.owns(draft)
    val bounds get() = area?.takeIf { isOpen }

    fun open() {
        if (isOpen) return
        draft = library.begin()
        role = BaseColor.PANEL
        show(Page.EDIT)
    }

    fun cancel() {
        if (isOpen) library.cancel(draft)
        show(Page.EDIT)
        area = null
    }

    private fun show(next: Page) {
        page = next
        field = null
        status = null
        hits.clear()
        slider = null
        if (next == Page.EDIT) imported = null
    }

    private fun label(key: String, vararg args: Any): Component = Component.translatable("latticeui.palette.$key", *args)
    private fun name() = if (draft.selected.builtIn) label(draft.selected.name).string else draft.selected.name
    private fun fail(key: String) { status = label(key); error = true }

    private fun attempt(key: String, action: () -> Unit) {
        try { action() } catch (_: Exception) { fail(key) }
    }

    private fun validHex(): Boolean {
        val value = field?.value ?: return true
        if (Palette.parse(value.withHash()) != null) return true
        fail("invalid_hex")
        return false
    }

    private fun String.withHash() = if (startsWith('#')) this else "#$this"

    private fun select(action: () -> Unit) {
        action()
        field = null
        status = null
    }

    private fun changeChannel(shift: Int, value: Int) {
        val color = draft.colors[role]
        draft.set(role, (color and (255 shl shift).inv()) or (value.coerceIn(0, 255) shl shift))
        field?.value = Palette.hex(draft.colors[role])
        status = null
    }

    private fun confirm() {
        if (!validHex()) return
        if (draft.needsCopy) show(Page.SAVE_AS)
        else attempt("save_error") { library.confirm(draft); cancel() }
    }

    private fun submit() {
        val name = field?.value?.trim().orEmpty()
        if (page != Page.DELETE && !draft.nameAvailable(name, page == Page.RENAME)) {
            fail("invalid_name")
            return
        }
        when (page) {
            Page.NEW -> draft.create(name, PaletteChoice.builtIns.first().original)
            Page.COPY, Page.SAVE_AS -> draft.create(name)
            Page.IMPORT -> draft.create(name, checkNotNull(imported).colors)
            Page.RENAME -> draft.rename(name)
            Page.DELETE -> draft.delete()
            else -> return
        }
        val save = page == Page.SAVE_AS
        show(Page.EDIT)
        if (save) confirm()
    }

    private fun listFiles() = attempt("file_error") {
        files = library.store.list()
        firstFile = 0
        show(Page.FILES)
    }

    private fun folder() = attempt("file_error") { Util.getPlatform().openPath(library.store.folder()) }

    private fun export() {
        if (!validHex()) return
        attempt("file_error") {
            val filename = library.store.exportPalette(NamedPalette(name(), draft.colors))
            status = label("exported", filename)
            error = false
        }
    }

    private fun editBox(font: Font, x: Int, y: Int, width: Int): EditBox {
        val hex = page == Page.EDIT
        // A resource reload may replace the selected preset while this field is visible.
        if (hex && fieldColor != draft.colors[role]) field = null
        val box = field ?: EditBox(font, x, y, width, 16, label(if (hex) "hex" else "name")).also { box ->
            box.setMaxLength(if (hex) 9 else NamedPalette.MAX_NAME)
            fieldColor = draft.colors[role]
            box.value = when (page) {
                Page.EDIT -> Palette.hex(fieldColor)
                Page.IMPORT -> checkNotNull(imported).name
                Page.RENAME -> name()
                else -> ""
            }
            box.setResponder { value ->
                status = null
                if (hex) {
                    val argb = Palette.parse(value.withHash())
                    if (argb == null) fail("invalid_hex") else {
                        fieldColor = argb
                        draft.set(role, argb)
                    }
                }
            }
            if (!hex) {
                box.setFocused(true)
                box.setHighlightPos(0)
            }
            field = box
        }
        box.x = x
        box.y = y
        return box
    }

    fun render(gui: GuiGraphics, font: Font, width: Int, height: Int, x: Double, y: Double) {
        if (!isOpen) return
        val left = ((width - WIDTH) / 2).coerceAtLeast(0)
        val top = ((height - HEIGHT - 18) / 2).coerceAtLeast(0)
        area = UiRect(left.toDouble(), top.toDouble(), WIDTH.toDouble(), HEIGHT.toDouble())
        hits.clear()
        Frame(gui, font, left, top, x, y).draw()
    }

    private inner class Frame(val gui: GuiGraphics, val font: Font, val left: Int, val top: Int, val mx: Double, val my: Double) {
        private val palette = draft.colors
        // Keep the editor recoverable even if the preview makes all five roles invisible.
        private val backing = if (palette.panel ushr 24 < 128) 0xFF141B2A.toInt() else palette.panel
        private fun ink(background: Int): Int {
            fun brightness(c: Int) = (((c shr 16) and 255) * 3 + ((c shr 8) and 255) * 6 + (c and 255)) / 10
            val light = brightness(if (background ushr 24 < 128) backing else background)
            if (palette.text ushr 24 >= 128 && abs(brightness(palette.text) - light) >= 75) return palette.text
            return if (light < 128) -1 else 0xFF101010.toInt()
        }

        private fun rect(x: Int, y: Int, w: Int, h: Int = 16) =
            UiRect((left + x).toDouble(), (top + y).toDouble(), w.toDouble(), h.toDouble())

        private fun text(value: Component, x: Int, y: Int, width: Int, color: Int = ink(backing)) =
            ClientText.centered(gui, font, value, left + x + width / 2, top + y, width, color)

        private fun button(x: Int, y: Int, w: Int, value: Component, enabled: Boolean = true,
                           selected: Boolean = false, action: () -> Unit) {
            val box = rect(x, y, w)
            val hover = enabled && box.contains(mx, my)
            val color = when {
                !enabled -> palette.disabled
                hover -> palette.hover
                selected -> palette.active
                else -> palette.control
            }
            gui.fill(left + x, top + y, left + x + w, top + y + 16, color)
            if (selected || hover) gui.renderOutline(left + x, top + y, w, 16, palette.accent)
            text(value, x + 2, y + 4, w - 4, if (enabled) ink(color) else palette.fontMuted ?: ink(color))
            if (enabled) hits += Hit(box, { action() })
        }

        fun draw() {
            gui.fill(left, top, left + WIDTH, top + HEIGHT, backing)
            gui.renderOutline(left, top, WIDTH, HEIGHT, palette.border)
            text(label("title"), 22, 7, 244)
            button(264, 4, 16, Component.literal("×")) { cancel() }
            when (page) {
                Page.EDIT -> editor()
                Page.FILES -> fileList()
                else -> prompt()
            }
            status?.let {
                if (error) gui.fill(left + 8, top + 172, left + 280, top + 184, 0xFF812727.toInt())
                text(it, 9, 174, 270, if (error) -1 else ink(backing))
            }
        }

        private fun editor() {
            button(8, 22, 18, Component.literal("<")) { select { draft.cycle(-1) } }
            button(262, 22, 18, Component.literal(">")) { select { draft.cycle(1) } }
            val type = when {
                draft.selected.builtIn -> "builtin"
                draft.selected.custom -> "custom"
                else -> "pack"
            }
            text(label(type, name()), 28, 26, 232)
            hits += Hit(rect(8, 22, 272), {}, { step -> select { draft.cycle(step) } })
            button(8, 41, 66, label("new")) { show(Page.NEW) }
            button(77, 41, 66, label("copy")) { if (validHex()) show(Page.COPY) }
            button(146, 41, 66, label("rename"), draft.selected.custom) { show(Page.RENAME) }
            button(215, 41, 65, label("delete"), draft.selected.custom) { show(Page.DELETE) }
            for (color in BaseColor.entries) {
                val y = 61 + color.ordinal * 18
                button(8, y, 94, Component.empty(), selected = color == role) { select { role = color } }
                checker(12, y + 3, 16, 10)
                gui.fill(left + 12, top + y + 3, left + 28, top + y + 13, palette[color])
                text(label(color.name.lowercase()), 30, y + 4, 62, ink(palette.control))
                if (color == role) text(Component.literal(">"), 92, y + 4, 8, ink(palette.active))
            }
            for ((index, shift) in CHANNELS.withIndex()) channel(index, shift)
            editBox(font, left + 110, top + 133, 88).render(gui, mx.toInt(), my.toInt(), 0f)
            button(202, 133, 78, label("reset")) { select { draft.reset(role) } }
            button(8, 153, 66, label("reset_all")) { select { draft.reset() } }
            button(77, 153, 66, label("import")) { listFiles() }
            button(146, 153, 66, label("export")) { export() }
            button(215, 153, 65, label("folder")) { folder() }
            if (status == null) text(label("hint"), 8, 174, 272)
            button(8, 187, 134, label(if (draft.needsCopy) "save_as" else "confirm"), selected = true) { confirm() }
            button(146, 187, 134, label("cancel")) { cancel() }
        }

        private fun checker(x: Int, y: Int, w: Int, h: Int) {
            gui.fill(left + x, top + y, left + x + w, top + y + h, 0xFF777777.toInt())
            for (i in 0 until w step 5) {
                val offset = if (i % 10 == 0) 0 else 5
                gui.fill(left + x + i, top + y + offset, left + x + minOf(w, i + 5), top + y + offset + 5, 0xFFCCCCCC.toInt())
            }
        }

        private fun channel(index: Int, shift: Int) {
            val y = 61 + index * 18
            val color = palette[role]
            val value = (color ushr shift) and 255
            val row = rect(128, y, TRACK)
            val start = (if (shift == 24) color else color or -0x1000000) and (255 shl shift).inv()
            text(Component.literal("RGBA"[index].toString()), 108, y + 4, 18)
            text(Component.literal(value.toString()), 255, y + 4, 25)
            if (shift == 24) checker(128, y + 3, TRACK, 10)
            val pose = gui.pose()
            pose.pushPose()
            try {
                pose.translate(row.left, row.top + 13, 0.0)
                pose.mulPose(Axis.ZP.rotationDegrees(-90f))
                gui.fillGradient(0, 0, 10, TRACK, start, start or (255 shl shift))
            } finally {
                pose.popPose()
            }
            val px = row.left.toInt() + (value * (TRACK - 1) / 255.0).roundToInt()
            gui.renderOutline(px - 2, top + y, 5, 16, 0xFF000000.toInt())
            gui.renderOutline(px - 1, top + y + 1, 3, 14, -1)
            val move: (Double) -> Unit = { x ->
                changeChannel(shift, ((x - row.left) * 255 / (TRACK - 1)).roundToInt())
            }
            hits += Hit(row, { x -> slider = move; move(x) }, { step ->
                changeChannel(shift, ((draft.colors[role] ushr shift) and 255) - step)
            })
        }

        private fun prompt() {
            text(label(page.name.lowercase()), 8, 53, 272)
            if (page == Page.DELETE) text(Component.literal(name()), 12, 87, 264)
            else {
                text(label("name"), 8, 74, 272)
                editBox(font, left + 24, top + 89, 240).render(gui, mx.toInt(), my.toInt(), 0f)
            }
            button(8, 187, 134, label("confirm")) { submit() }
            button(146, 187, 134, label("back")) { show(Page.EDIT) }
        }

        private fun fileList() {
            text(Component.literal("config/latticeui/palettes/"), 8, 26, 272)
            if (files.isEmpty()) text(label("empty"), 8, 84, 272)
            files.subList(firstFile, minOf(firstFile + FILE_ROWS, files.size)).forEachIndexed { i, filename ->
                button(8, 41 + 18 * i, 272, Component.literal(filename)) {
                    attempt("file_error") {
                        imported = library.store.importPalette(filename)
                        show(Page.IMPORT)
                    }
                }
            }
            button(8, 153, 66, Component.literal("<"), firstFile > 0) { scrollFiles(-FILE_ROWS) }
            button(77, 153, 66, Component.literal(">"), firstFile + FILE_ROWS < files.size) { scrollFiles(FILE_ROWS) }
            button(146, 153, 66, label("refresh")) { listFiles() }
            button(215, 153, 65, label("folder")) { folder() }
            button(8, 187, 272, label("back")) { show(Page.EDIT) }
        }
    }

    private fun scrollFiles(delta: Int) {
        firstFile = (firstFile + delta).coerceIn(0, (files.size - FILE_ROWS).coerceAtLeast(0))
        hits.clear()
    }

    fun press(x: Double, y: Double, button: Int): Boolean {
        if (!isOpen) return false
        if (button != 0) return true
        slider = null
        field?.let { box ->
            val focused = box.isFocused
            box.setFocused(box.isMouseOver(x, y))
            if (box.isFocused) {
                box.mouseClicked(x, y, button)
                if (!focused) {
                    box.setCursorPosition(box.value.length)
                    box.setHighlightPos(0)
                }
                return true
            }
        }
        hits.firstOrNull { it.rect.contains(x, y) }?.press?.invoke(x)
        return true
    }

    fun drag(x: Double, y: Double, button: Int): Boolean {
        if (!isOpen) return false
        if (button == 0) slider?.invoke(x)
        return true
    }

    fun release(x: Double, y: Double, button: Int): Boolean {
        if (!isOpen) return false
        if (button == 0) slider = null
        field?.mouseReleased(x, y, button)
        return true
    }

    fun scroll(x: Double, y: Double, amount: Double): Boolean {
        if (!isOpen) return false
        if (amount == 0.0 || bounds?.contains(x, y) != true) return true
        val step = if (amount > 0) -1 else 1
        if (page == Page.FILES) scrollFiles(step)
        else hits.firstOrNull { it.scroll != null && it.rect.contains(x, y) }?.scroll?.invoke(step)
        return true
    }

    fun key(key: Int, scan: Int, modifiers: Int): Boolean {
        if (!isOpen) return false
        when (key) {
            GLFW_KEY_ESCAPE -> cancel()
            GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> when (page) {
                Page.EDIT -> if (validHex()) select { }
                Page.FILES -> Unit
                else -> if (field != null || page == Page.DELETE) submit()
            }
            else -> field?.keyPressed(key, scan, modifiers)
        }
        return true
    }

    fun charTyped(c: Char, modifiers: Int): Boolean {
        if (!isOpen) return false
        field?.charTyped(c, modifiers)
        return true
    }

    private companion object {
        const val WIDTH = 288
        const val HEIGHT = 209
        const val TRACK = 124
        const val FILE_ROWS = 6
        val CHANNELS = intArrayOf(16, 8, 0, 24)
    }
}

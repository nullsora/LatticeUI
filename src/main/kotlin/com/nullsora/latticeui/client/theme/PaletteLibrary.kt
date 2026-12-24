package com.nullsora.latticeui.client.theme

internal data class NamedPalette(val name: String, val colors: Palette) {
    init { require(validName(name)) { "Invalid palette name" } }

    companion object {
        const val MAX_NAME = 40
        fun validName(name: String) = name.length in 1..MAX_NAME && name.trim() == name &&
            name.none { it.isISOControl() || it == '§' || it.isSurrogate() }
    }
}

internal data class PalettePreferences(val selected: String = "slate", val custom: List<NamedPalette> = emptyList())

internal data class PaletteChoice(val id: String, val name: String, val original: Palette) {
    val custom get() = id.startsWith("custom/")
    val builtIn get() = '/' !in id

    companion object {
        private fun preset(id: String, vararg rgb: Int): PaletteChoice {
            val c = rgb.map { it or -0x1000000 }
            return PaletteChoice(id, id, Palette(c[0], c[1], c[2], c[3], c[4]))
        }

        val builtIns = listOf(
            preset("slate", 0x141B2A, 0x303942, 0xB4C7E8, 0x83CBFF, 0xFFFFFF),
            preset("indigo", 0x201E30, 0x37334E, 0xCBC2E1, 0xFFCE61, 0xF9F7FF),
            preset("turquoise", 0x102B2B, 0x254542, 0xB0DAD2, 0x62EBD6, 0xF4FFFF),
            preset("mist", 0xF0F3F8, 0xDCE5F0, 0x4B6480, 0x1654A9, 0x192638),
        )

        fun custom(value: NamedPalette) = PaletteChoice("custom/${value.name}", value.name, value.colors)
    }
}

/** One transaction covers selection, all named edits and the current live preview. */
internal class PaletteDraft(presets: List<PaletteChoice>, saved: PalettePreferences) {
    private val customs = saved.custom.map { PaletteChoice.custom(it) }.toMutableList()
    private var presets = presets
    private val edits = mutableMapOf<String, Palette>()
    val choices get() = presets + customs
    var selected = choices.find { it.id == saved.selected } ?: presets.first()
        private set
    val colors get() = edits[selected.id] ?: selected.original
    val needsCopy get() = !selected.custom && colors != selected.original

    fun reload(next: List<PaletteChoice>) {
        presets = next
        if (!selected.custom) switchTo(next.find { it.id == selected.id } ?: next.first())
    }

    fun cycle(step: Int) {
        val all = choices
        switchTo(all[Math.floorMod(all.indexOf(selected) + step, all.size)])
    }

    private fun switchTo(next: PaletteChoice) {
        // Returning to a read-only preset must always show its actual colors, even after Copy.
        if (next.id != selected.id && !selected.custom) edits.remove(selected.id)
        selected = next
    }

    fun set(role: BaseColor, argb: Int) {
        val next = colors.with(role, argb)
        if (next == selected.original) edits.remove(selected.id) else edits[selected.id] = next
    }

    fun reset(role: BaseColor? = null) {
        if (role == null) edits.remove(selected.id) else set(role, selected.original[role])
    }

    fun nameAvailable(name: String, rename: Boolean = false): Boolean = NamedPalette.validName(name) &&
        customs.none { (!rename || it != selected) && it.name.equals(name, ignoreCase = true) }

    fun create(name: String, palette: Palette = colors) {
        require(nameAvailable(name))
        switchTo(PaletteChoice.custom(NamedPalette(name, palette)))
        customs += selected
    }

    fun rename(name: String) {
        require(selected.custom && nameAvailable(name, rename = true))
        val next = selected.copy(id = "custom/$name", name = name)
        customs[customs.indexOf(selected)] = next
        edits.remove(selected.id)?.let { edits[next.id] = it }
        selected = next
    }

    fun delete() {
        require(selected.custom)
        customs.remove(selected)
        edits.remove(selected.id)
        selected = presets.first()
    }

    fun preferences(): PalettePreferences {
        check(!needsCopy)
        return PalettePreferences(selected.id, customs.map { NamedPalette(it.name, edits[it.id] ?: it.original) })
    }
}

/** Only reload/apply and explicit editor actions touch disk. Missing packs may come back later. */
internal class PaletteLibrary {
    private var presets = PaletteChoice.builtIns
    private var saved = PalettePreferences()
    private var committed = presets.first().original
    private var preview: PaletteDraft? = null
    lateinit var store: PaletteStore
        private set
    val active get() = preview?.colors ?: committed

    fun reload(storage: PaletteStore, packs: Map<String, NamedPalette>) {
        if (!::store.isInitialized) {
            store = storage
            saved = store.read()
        }
        presets = PaletteChoice.builtIns + packs.map { (id, value) -> PaletteChoice("pack/$id", value.name, value.colors) }
        preview?.reload(presets)
        committed = PaletteDraft(presets, saved).colors
    }

    fun begin() = PaletteDraft(presets, saved).also { preview = it }
    fun owns(draft: PaletteDraft) = preview === draft

    fun cancel(draft: PaletteDraft) {
        if (owns(draft)) preview = null
    }

    fun confirm(draft: PaletteDraft) {
        check(owns(draft))
        val next = draft.preferences()
        store.save(next)
        saved = next
        committed = draft.colors
        preview = null
    }
}

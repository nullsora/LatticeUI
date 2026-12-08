package com.nullsora.latticeui.client.config

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.internal.LazilyParsedNumber
import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.client.storage.layout.DefaultsSaveResult
import com.nullsora.latticeui.client.storage.layout.ModuleDefaultsStore
import com.nullsora.latticeui.client.rendering.ModuleTitleSwitch
import com.nullsora.latticeui.client.rendering.ModuleVariantPresentation
import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.layout.MAX_LAYOUT_MODULES
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.ModuleVariant
import com.nullsora.latticeui.shared.catalog.sizeForSwitch
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.CycleButton
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.StringWidget
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.layouts.LinearLayout
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.options.OptionsSubScreen
import net.minecraft.client.resources.language.I18n
import net.minecraft.network.chat.Component
import java.math.BigDecimal

private const val PREFIX = "latticeui.configuration.defaults."
private fun text(key: String, vararg args: Any): Component = Component.translatable(PREFIX + key, *args)
private fun translatedOr(key: String, fallback: String): Component =
    if (I18n.exists(key)) Component.translatable(key) else Component.literal(fallback)
private fun moduleTitle(type: ModuleType): Component = translatedOr(type.titleTranslationKey, type.definition.id)
private fun kindTitle(kind: LayoutKind): Component = text("kind.${kind.fileId}")

/** One fresh disk editor per visit from the client config section, never from render or resize. */
internal class ModuleDefaultsScreen(parent: Screen) :
    OptionsSubScreen(parent, Minecraft.getInstance().options, text("title")) {
    private val editor: ModuleDefaultsStore.Editor? = try {
        ModuleDefaultsStore(Minecraft.getInstance().gameDirectory.toPath().resolve("config/latticeui"))
            .openEditor(ModuleRegistries.snapshot())
    } catch (_: Exception) { null }
    private var notice: Component = text(if (editor == null) "read_failed" else "restart")
    private var status: StringWidget? = null

    override fun addOptions() {
        status = addNotice(notice)
        val session = editor ?: return
        for (type in session.registry.types.sortedBy { it.definition.id }) {
            addNotice(Component.literal(type.definition.id))
            for (kind in type.allowedKinds) {
                val button = Button.builder(text("module_kind", moduleTitle(type), kindTitle(kind))) {
                    openEntry(session, type, kind)
                }.width(310).tooltip(Tooltip.create(Component.literal(type.definition.id))).build()
                list!!.addSmall(button, null)
            }
        }
    }

    private fun openEntry(editor: ModuleDefaultsStore.Editor, type: ModuleType, kind: LayoutKind) {
        try {
            minecraft!!.setScreen(ModuleDefaultsEntryScreen(this, editor, type, kind, editor.entry(type, kind)))
        } catch (_: Exception) {
            notice = text("read_failed")
            rebuildWidgets()
        }
    }

    internal fun saved() {
        notice = text("saved")
        status?.message = notice
        status?.tooltip = Tooltip.create(notice)
        list?.scrollAmount = 0.0
        minecraft!!.setScreen(this)
    }

    private fun addNotice(message: Component): StringWidget {
        val label = StringWidget(310, 20, message, font).alignLeft()
        label.tooltip = Tooltip.create(message)
        list!!.addSmall(label, null)
        return label
    }

    override fun addFooter() {
        val footer = layout.addToFooter(LinearLayout.horizontal().spacing(8))
        footer.addChild(Button.builder(text("reload")) {
            minecraft!!.setScreen(ModuleDefaultsScreen(lastScreen))
        }.width(150).build())
        footer.addChild(Button.builder(text("back")) { onClose() }.width(150).build())
    }
}

/** Widgets edit only this entry draft. Only the explicit Save action crosses the file seam. */
internal class ModuleDefaultsEntryScreen(
    private val parent: ModuleDefaultsScreen,
    private val editor: ModuleDefaultsStore.Editor,
    private val type: ModuleType,
    private val kind: LayoutKind,
    private val draft: JsonObject,
) : OptionsSubScreen(parent, Minecraft.getInstance().options, text("module_kind", moduleTitle(type), kindTitle(kind))) {
    private var notice: Component = text("restart")
    private var status: StringWidget? = null
    private var widthRow: Pair<StringWidget, EditBox>? = null
    private var heightRow: Pair<StringWidget, EditBox>? = null
    // Text fields are a draft until Save; a variant switch explicitly submits a new footprint.
    private var committedSize = draft.getAsJsonArray("size").let {
        ModuleSize(it[0].asInt * GRID_SIZE.toInt(), it[1].asInt * GRID_SIZE.toInt())
    }

    override fun addOptions() {
        // The draft is created by the click action, not init: native resize cannot discard edits.
        status = StringWidget(310, 20, notice, font).alignLeft().also {
            it.tooltip = Tooltip.create(notice)
            list!!.addSmall(it, null)
        }
        row(text("module_id"), StringWidget(150, 20, Component.literal(type.definition.id), font).alignLeft(), Component.literal(type.definition.id))
        val variant = selectedVariant()
        val variants = CycleButton.builder<ModuleVariant> { ModuleVariantPresentation.label(it, committedSize) }
            .withValues(type.variantsFor(kind)).withInitialValue(variant).displayOnlyValue()
            .create(0, 0, 150, 20, text("variant")) { button, next -> switchVariant(next); button.setValue(next) }
        row(text("variant"), variants, text("variant_hint"))
        if (type.supportsHoverTitle) {
            val field = text("title_display")
            val control = ModuleTitleSwitch(field, 150,
                { ModuleTitleDisplay.entries.first { it.id == draft["titleDisplay"].asString } },
                { draft.addProperty("titleDisplay", it.id) })
            row(field, control, ModuleTitleSwitch.hint())
        }
        val fixed = variant.footprint is FootprintSpec.Fixed
        val sizeHint = footprintHint(variant)
        widthRow = number(text("width"), draft.getAsJsonArray("size")[0], sizeHint, { literal ->
            val current = selectedVariant()
            integerRange(current.minGridSize.widthUnits, current.maxGridSize.widthUnits, current.stepGridSize.widthUnits)(literal)
        }, !fixed) {
            draft.getAsJsonArray("size").set(0, it)
        }
        heightRow = number(text("height"), draft.getAsJsonArray("size")[1], sizeHint, { literal ->
            val current = selectedVariant()
            integerRange(current.minGridSize.heightUnits, current.maxGridSize.heightUnits, current.stepGridSize.heightUnits)(literal)
        }, !fixed) {
            draft.getAsJsonArray("size").set(1, it)
        }
        row(text("anchor"), CycleButton.builder<LayoutAnchor> { Component.translatable(it.translationKey) }
            .withValues(LayoutAnchor.entries).withInitialValue(LayoutAnchor.valueOf(draft["anchor"].asString)).displayOnlyValue()
            .create(0, 0, 150, 20, text("anchor")) { _, value -> draft.addProperty("anchor", value.name) })
        for ((axis, index) in listOf("x" to 0, "y" to 1)) {
            number(text("offset_$axis"), draft.getAsJsonArray("gridOffset")[index], text("integer_range", -4096, 4096, 1),
                integerRange(-4096, 4096)) { draft.getAsJsonArray("gridOffset").set(index, it) }
        }
        number(text("order"), draft["order"], text("integer_range", 0, MAX_LAYOUT_MODULES - 1, 1),
            integerRange(0, MAX_LAYOUT_MODULES - 1)) { draft.add("order", it) }
        val locked = type == ModuleType.INVENTORY_CONTROLS || type.isCarried
        val flagsHint = text(when { type.isCarried -> "carried_flags"; locked -> "control_flags"; else -> "flags_hint" })
        boolean(text("present"), draft["present"].asBoolean, flagsHint, !locked) { draft.addProperty("present", it) }
        boolean(text("hidden"), draft["hidden"].asBoolean, flagsHint, !locked) { draft.addProperty("hidden", it) }
        val settings = draft.getAsJsonObject("settings")
        for (key in type.definition.settings.keys) {
            val label = translatedOr("setting.${type.namespace}.${type.definition.id.substringAfter(':').replace('/', '.')}.${key.id}", key.id)
            val value = settings[key.id]
            when (key) {
                is BooleanSetting -> boolean(label, value.asBoolean, label) { settings.addProperty(key.id, it) }
                is IntSetting -> number(label, value, text("integer_range", key.minimum, key.maximum, 1),
                    integerRange(key.minimum, key.maximum)) { settings.add(key.id, it) }
                is DecimalSetting -> number(label, value, text("decimal_range", key.minimum, key.maximum), { literal ->
                    val precise = literal.toBigDecimal()
                    precise >= BigDecimal.valueOf(key.minimum) && precise <= BigDecimal.valueOf(key.maximum)
                }) { settings.add(key.id, it) }
                is StringSetting -> {
                    val box = EditBox(font, 150, 20, label)
                    box.setMaxLength(key.maxLength)
                    box.value = value.asString
                    box.setResponder { settings.addProperty(key.id, it) }
                    row(label, box, text("string_limit", key.maxLength))
                }
                is EnumSetting -> row(label, CycleButton.builder<String> { choice ->
                    translatedOr("setting.${type.namespace}.${type.definition.id.substringAfter(':').replace('/', '.')}.${key.id}.$choice", choice)
                }.withValues(key.choices).withInitialValue(value.asString).displayOnlyValue()
                    .create(0, 0, 150, 20, label) { _, choice -> settings.addProperty(key.id, choice) })
            }
        }
    }

    private fun selectedVariant(): ModuleVariant = type.variantsFor(kind).first { it.stableId == draft["variant"].asString }

    private fun footprintHint(variant: ModuleVariant): Component = ModuleVariantPresentation.footprintHint(variant)

    private fun switchVariant(variant: ModuleVariant) {
        val size = variant.sizeForSwitch(committedSize)
        committedSize = size
        draft.addProperty("variant", variant.stableId)
        draft.add("size", JsonArray().apply { add(size.width / GRID_SIZE.toInt()); add(size.height / GRID_SIZE.toInt()) })
        // Keep the native focused cycle button and every other widget/draft intact.
        for ((row, value) in listOf(widthRow to size.width, heightRow to size.height)) {
            if (row == null) continue
            val tooltip = Tooltip.create(Component.empty().append(row.first.message).append("\n").append(footprintHint(variant)))
            row.first.tooltip = tooltip
            row.second.tooltip = tooltip
            row.second.setEditable(variant.footprint !is FootprintSpec.Fixed)
            row.second.value = (value / GRID_SIZE.toInt()).toString()
        }
    }

    private fun integerRange(minimum: Int, maximum: Int, step: Int = 1): (String) -> Boolean = { literal ->
        val value = literal.toBigDecimal().intValueExact()
        value in minimum..maximum && (value.toLong() - minimum) % step == 0L
    }

    private fun number(label: Component, initial: JsonElement, hint: Component, valid: (String) -> Boolean,
        editable: Boolean = true, target: (JsonPrimitive) -> Unit): Pair<StringWidget, EditBox> {
        val box = EditBox(font, 150, 20, label)
        box.setMaxLength(maxOf(4096, initial.asString.length))
        box.value = initial.asString
        box.setEditable(editable)
        fun check(value: String): Boolean = try { JSON_NUMBER.matches(value) && valid(value) } catch (_: Exception) { false }
        box.setTextColor(if (check(box.value)) EditBox.DEFAULT_TEXT_COLOR else 0xFFFF5555.toInt())
        box.setResponder { literal ->
            // Invalid text stays invalid in the draft, never silently reset to a canonical value.
            target(if (JSON_NUMBER.matches(literal)) JsonPrimitive(LazilyParsedNumber(literal)) else JsonPrimitive(literal))
            box.setTextColor(if (check(literal)) EditBox.DEFAULT_TEXT_COLOR else 0xFFFF5555.toInt())
        }
        return row(label, box, hint) to box
    }

    private fun boolean(label: Component, value: Boolean, hint: Component, editable: Boolean = true, target: (Boolean) -> Unit) {
        val button = CycleButton.booleanBuilder(text("true"), text("false")).withInitialValue(value).displayOnlyValue()
            .create(0, 0, 150, 20, label) { _, next -> target(next) }
        button.active = editable
        row(label, button, hint)
    }

    private fun row(label: Component, widget: AbstractWidget, hint: Component = label): StringWidget {
        val name = StringWidget(150, 20, label, font).alignLeft()
        val tooltip = Tooltip.create(Component.empty().append(label).append("\n").append(hint))
        name.tooltip = tooltip
        widget.tooltip = tooltip
        list!!.addSmall(name, widget)
        return name
    }

    override fun addFooter() {
        val footer = layout.addToFooter(LinearLayout.horizontal().spacing(8))
        footer.addChild(Button.builder(text("save")) { saveDraft() }.width(150).build())
        footer.addChild(Button.builder(text("cancel")) { onClose() }.width(150).build())
    }

    private fun saveDraft() {
        val result = try { editor.save(type, kind, draft) } catch (_: Exception) { DefaultsSaveResult.FAILED }
        if (result == DefaultsSaveResult.SAVED) {
            parent.saved()
        } else {
            notice = text(when (result) {
                DefaultsSaveResult.INVALID -> "invalid"
                DefaultsSaveResult.CONFLICT -> "conflict"
                else -> "save_failed"
            })
            status?.message = notice
            status?.tooltip = Tooltip.create(notice)
            list!!.scrollAmount = 0.0
        }
    }

    override fun onClose() {
        // Both Esc and Cancel discard the local draft without calling Editor.save.
        minecraft!!.setScreen(parent)
    }

    private companion object {
        val JSON_NUMBER = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
    }
}

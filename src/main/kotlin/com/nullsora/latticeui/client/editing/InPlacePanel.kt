package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.client.rendering.ClientText
import com.nullsora.latticeui.client.rendering.ModuleTitleSwitch
import com.nullsora.latticeui.client.rendering.ModuleVariantPresentation
import com.nullsora.latticeui.client.rendering.NativeUiPath
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.api.FootprintSpec
import com.nullsora.latticeui.api.ModuleTitleDisplay
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.ComponentPath
import net.minecraft.client.gui.navigation.CommonInputs
import net.minecraft.client.gui.navigation.FocusNavigationEvent
import net.minecraft.client.gui.narration.NarratableEntry
import net.minecraft.client.gui.narration.NarrationElementOutput
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW.*

/** The only property editor. Lifetime belongs to LayoutUiSession, widgets have no inventory authority. */
internal class InPlacePanel(
    private val ui: LayoutUiSession,
    private val font: () -> Font?,
    private val changed: () -> Unit,
    private val detachedSaveFailure: () -> Unit,
) {
    private data class NumberRow(val key: String, val box: NumericEditBox)
    private sealed interface ChoiceRow {
        val key: String
        val field: AbstractWidget?

        data class Menu(override val key: String, val dropdown: InPlaceDropdown) : ChoiceRow {
            override val field get() = dropdown.widgets.firstOrNull()
        }

        data class TitleSwitch(override val field: ModuleTitleSwitch) : ChoiceRow {
            override val key get() = "title_display"
        }
    }
    private data class ModuleRows(val variant: String?, val footprint: FootprintSpec, val hoverTitle: Boolean)

    private var identity: Any? = null
    private var moduleRows: ModuleRows? = null
    private val numbers = mutableListOf<NumberRow>()
    private val choices = mutableListOf<ChoiceRow>()
    private val dropdowns get() = choices.mapNotNull { (it as? ChoiceRow.Menu)?.dropdown }
    private val actionRows = mutableListOf<List<ModuleAction>>()
    private val actionWidgets = mutableMapOf<ModuleAction, Button>()
    private val rowCount get() = numbers.size + choices.size + actionRows.size
    private val controls = mutableListOf<AbstractWidget>()
    private data class StepControl(val box: NumericEditBox, val delta: Double)
    private val steps = mutableMapOf<Button, StepControl>()
    private val tips = mutableMapOf<AbstractWidget, Component>()
    /** Labels and native controls share this exact row geometry; labels never get a second line. */
    private data class RowLayout(val key: String, val labelLeft: Int, val labelWidth: Int, val top: Int, val visible: Boolean)
    private val rowLayouts = mutableListOf<RowLayout>()
    private var width = 0
    private var height = 0
    private var scroll = 0
    private var maxScroll = 0
    private var readable = true
    private var footerHeight = 0
    private var placement: InPlacePlacement.Placement? = null
    private var managementBounds: UiRect? = null
    private var failure: EditResult? = null
    private var titleFailure: EditResult? = null
    private var inputRevision = ui.inputRevision
    private data class FieldPointer(val box: NumericEditBox, val button: Int, val bounds: UiRect, var x: Double, var y: Double)
    private var fieldPointer: FieldPointer? = null
    val bounds get() = placement?.bounds?.takeIf { ui.inPlaceVisible }
    val popupBounds get() = popup?.popupBounds
    val widgets: List<AbstractWidget> get() = controls.toList() + dropdowns.flatMap { it.widgets }.filter { it.visible && it !in controls }
    val numberFields get() = numbers.map { it.box }
    val status: Component? get() = when {
        bounds == null -> null
        !readable -> text("scale")
        failure == EditResult.SAVE_FAILED || ui.editFailure -> text("save_failed")
        else -> null
    }
    private val popup get() = dropdowns.firstOrNull { it.open }
    private val narrationTarget: AbstractWidget? get() = if (popup != null)
        popup?.widgets?.firstOrNull { it is InPlaceDropdown.Item && it.isHovered }
            ?: popup?.widgets?.firstOrNull { it is InPlaceDropdown.Item && it.candidate }
        else controls.firstOrNull { it.visible && it.active && it.isFocused }
            ?: controls.firstOrNull { it.visible && it.active && it.isHovered }
    /** Stable native narration entry; actual inputs remain owned by the panel, not Screen children. */
    val narration: AbstractWidget = object : AbstractWidget(0, 0, 0, 0, Component.empty()) {
        override fun renderWidget(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) = Unit
        override fun isValidClickButton(button: Int) = false
        override fun nextFocusPath(event: FocusNavigationEvent): ComponentPath? = null
        override fun narrationPriority() = narrationTarget?.narrationPriority() ?: NarratableEntry.NarrationPriority.NONE
        override fun updateWidgetNarration(output: NarrationElementOutput) { narrationTarget?.updateNarration(output) }
    }
    private fun text(key: String) = Component.translatable("screen.latticeui.inplace.$key")
    private val saveFailed get() = failure == EditResult.SAVE_FAILED || ui.editFailure

    fun sync(viewportWidth: Int = width, viewportHeight: Int = height, management: UiRect? = managementBounds) {
        width = viewportWidth; height = viewportHeight; managementBounds = management
        if (inputRevision != ui.inputRevision) {
            cancelFieldPointer()
            blur(false)
            closePopup()
            inputRevision = ui.inputRevision
        }
        val token = ui.editTargetIdentity
        if (token == null || identity != null && !ui.ownsEditTarget(requireNotNull(identity))) clear()
        val policy = if (ui.protectionEditable) null else ui.selectedModule?.let { module ->
            ModuleRows(module.variantId, module.type.variants.single { it.stableId == module.variantId }.footprint,
                ui.layout.titleDisplays(module.instanceId).size > 1)
        }
        if (identity != null && moduleRows != policy) clear() // Same target, different constraints: retire drafts/widgets.
        if (token != null && identity == null) { identity = token; moduleRows = policy; createRows(token) }
        if (!ui.inPlaceVisible) { hide(); placement = null; return }
        numbers.forEach { it.box.refreshBaseline() }
        val target = ui.targetBounds ?: run { hide(); placement = null; return }
        val naturalHeight = HEADER_HEIGHT + rowCount * ROW_HEIGHT + PADDING
        footerHeight = if (saveFailed || height < naturalHeight) STATUS_HEIGHT else 0
        val next = InPlacePlacement.place(target,
            if (numbers.isEmpty()) CHOICE_WIDTH else NUMBER_WIDTH, (naturalHeight + footerHeight).toDouble(),
            if (numbers.isEmpty()) MIN_CHOICE_WIDTH else MIN_NUMBER_WIDTH,
            (HEADER_HEIGHT + ROW_HEIGHT + PADDING + footerHeight).toDouble(), width, height, management,
            gap = if (ui.protectionEditable) 3.0 else 0.0)
        if (placement?.bounds != next.bounds) { cancelFieldPointer(); blur(false); closePopup() }
        placement = next
        readable = next.readable
        layoutWidgets()
    }

    private fun valid(token: Any): Boolean {
        ui.validate()
        return ui.ownsEditTarget(token) && ui.inPlaceVisible
    }

    private fun createRows(token: Any) {
        val nativeFont by lazy { font() }
        fun number(key: String, spec: NumericSpec, current: () -> Double, submit: (Double) -> EditResult) {
            val actualFont = nativeFont ?: return // Existing non-field headless fixtures need no Minecraft singleton.
            lateinit var box: NumericEditBox
            box = NumericEditBox(actualFont, text(key), spec, current, { valid(token) && box.visible }, { value ->
                if (!valid(token) || !box.visible) EditResult.INVALID else submit(value).also { failure = it.takeUnless { result -> result == EditResult.SAVED }; changed() }
            })
            numbers += NumberRow(key, box)
        }
        fun choice(key: String, options: () -> List<Pair<String, Component>>, current: () -> String, submit: (String) -> EditResult) {
            choices += ChoiceRow.Menu(key, InPlaceDropdown(options, current, { valid(token) }, font) { value ->
                submit(value).also { failure = it.takeUnless { result -> result == EditResult.SAVED }; changed() }
            })
        }
        if (ui.protectionEditable) {
            listOf("x", "y", "width", "height").forEach { key ->
                fun value(): Double = requireNotNull(ui.selectedRegion?.relativeBounds).let {
                    when (key) { "x" -> it.left; "y" -> it.top; "width" -> it.width; else -> it.height }
                }
                number(key, NumericSpec(if (key == "x" || key == "y") -1_000_000.0 else 1.0,
                    if (key == "x" || key == "y") 1_000_000.0 else 4096.0, 1.0, false, 9.0), ::value) { value ->
                    val current = ui.selectedRegion?.relativeBounds ?: return@number EditResult.INVALID
                    val rect = when (key) { "x" -> current.copy(left = value); "y" -> current.copy(top = value)
                        "width" -> current.copy(width = value); else -> current.copy(height = value) }
                    if (ui.editRegion(rect)) EditResult.SAVED else EditResult.SAVE_FAILED
                }
            }
        } else {
            val module = ui.selectedModule ?: return
            val type = module.type
            if (type.variantsFor(ui.layout.kind).size > 1) {
                choice("variant", { type.variantsFor(ui.layout.kind).map { it.stableId to ModuleVariantPresentation.label(it, requireNotNull(ui.selectedModule).size) } },
                    { ui.selectedModule?.variantId.orEmpty() }) { value -> moduleEdit { id -> ui.layout.setVariant(id, value) } }
            }
            if (moduleRows?.hoverTitle == true) {
                val toggle = ModuleTitleSwitch(text("title_display"), 28,
                    { ui.selectedModule?.titleDisplay ?: ModuleTitleDisplay.ALWAYS }) { next ->
                    if (valid(token)) {
                        val result = moduleEdit { id -> ui.layout.setTitleDisplay(id, next) }
                        titleFailure = result.takeUnless { it == EditResult.SAVED }
                        failure = titleFailure
                        changed()
                    }
                }
                choices += ChoiceRow.TitleSwitch(toggle)
            }
            val variant = type.variants.single { it.stableId == module.variantId }
            if (variant.footprint is FootprintSpec.Resizable) {
                if (variant.minSize.width != variant.maxSize.width) number("width",
                    NumericSpec(variant.minGridSize.widthUnits.toDouble(), variant.maxGridSize.widthUnits.toDouble(), variant.stepGridSize.widthUnits.toDouble(), true),
                    { requireNotNull(ui.selectedModule).size.width / GRID_SIZE }) { value -> moduleEdit { id ->
                        ui.layout.resizeModule(id, (value * GRID_SIZE).toInt(), requireNotNull(ui.selectedModule).size.height) } }
                if (variant.minSize.height != variant.maxSize.height) number("height",
                    NumericSpec(variant.minGridSize.heightUnits.toDouble(), variant.maxGridSize.heightUnits.toDouble(), variant.stepGridSize.heightUnits.toDouble(), true),
                    { requireNotNull(ui.selectedModule).size.height / GRID_SIZE }) { value -> moduleEdit { id ->
                        ui.layout.resizeModule(id, requireNotNull(ui.selectedModule).size.width, (value * GRID_SIZE).toInt()) } }
            }
            choice("anchor", { LayoutAnchor.entries.map { it.name to Component.translatable(it.translationKey) } },
                { requireNotNull(ui.selectedModule).anchor.name }) { value -> moduleEdit { id -> ui.layout.setAnchor(id, LayoutAnchor.valueOf(value)) } }
            // Give the tab organizer a full row; the two window actions always share a row.
            actionRows += ui.moduleActions(module.instanceId).groupBy { it == ModuleAction.ORGANIZE_TABS }.values
        }
    }

    private fun moduleEdit(edit: (String) -> Boolean): EditResult {
        var accepted = false
        return if (ui.editModule { id -> edit(id).also { accepted = it } }) EditResult.SAVED
            else if (accepted) EditResult.SAVE_FAILED else EditResult.GEOMETRY
    }

    private fun layoutWidgets() {
        val panel = placement?.bounds ?: return
        val owners = choices.mapNotNull { it.field }
        controls.filter { it !is NumericEditBox && it !in owners && it !in actionWidgets.values }
            .forEach { it.visible = false; it.setFocused(false); it.setTooltip(null) }
        controls.clear(); tips.clear(); steps.clear(); rowLayouts.clear()
        if (!readable) {
            numbers.forEach { it.box.visible = false; it.box.setFocused(false) }
            owners.forEach { it.visible = false; it.setFocused(false) }
            dropdowns.forEach(InPlaceDropdown::hide)
            actionWidgets.values.forEach { it.visible = false; it.setFocused(false) }
            return
        }
        val left = panel.left.toInt() + PADDING
        val right = panel.right.toInt() - PADDING
        val contentTop = panel.top.toInt() + HEADER_HEIGHT
        val bottom = panel.bottom.toInt() - PADDING - footerHeight
        maxScroll = (rowCount * ROW_HEIGHT - (bottom - contentTop)).coerceAtLeast(0)
        scroll = scroll.coerceIn(0, maxScroll)
        fun rowGeometry(key: String, index: Int, labelWidth: Int): RowLayout {
            val top = contentTop + index * ROW_HEIGHT - scroll
            val visible = top >= contentTop && top + CONTROL_HEIGHT <= bottom &&
                managementBounds?.intersects(UiRect(left.toDouble(), top.toDouble(), (right - left).toDouble(), CONTROL_HEIGHT.toDouble())) != true
            return RowLayout(key, left, labelWidth, top, visible).also(rowLayouts::add)
        }
        numbers.forEachIndexed { index, row ->
            val geometry = rowGeometry(row.key, index, NUMBER_LABEL_WIDTH)
            val top = geometry.top
            val deltas = row.box.spec.largeStep?.let { listOf(-it, -row.box.spec.step, row.box.spec.step, it) }
                ?: listOf(-row.box.spec.step, row.box.spec.step)
            val buttonWidth = STEP_WIDTH
            val fieldLeft = left + geometry.labelWidth + LABEL_GAP
            val fieldRight = right - deltas.size * (buttonWidth + STEP_GAP)
            row.box.x = fieldLeft; row.box.y = top; row.box.width = fieldRight - fieldLeft
            val visible = geometry.visible
            row.box.visible = visible
            if (!visible && fieldPointer?.box === row.box) cancelFieldPointer()
            if (!visible) row.box.setFocused(false)
            controls += row.box
            if (!ui.protectionEditable) tips[row.box] = ModuleVariantPresentation.footprintHint(
                requireNotNull(ui.selectedModule).type.variants.single { it.stableId == ui.selectedModule?.variantId })
            deltas.forEachIndexed { column, delta ->
                val canStep = row.box.spec.canStep(currentValue(row.key), delta)
                val button = row.box.stepButton(delta, Component.literal(if (delta < 0) { if (column == 0 && deltas.size == 4) "--" else "−" }
                    else if (column == 3) "++" else "+"), fieldRight + STEP_GAP + column * (buttonWidth + STEP_GAP), top, buttonWidth) {
                    blur(false); sync(); changed()
                }
                button.visible = visible; button.active = canStep
                controls += button
                steps[button] = StepControl(row.box, delta)
                val unit = if (ui.protectionEditable) { if (canStep) "unit" else "boundary" }
                    else if (canStep) "grid_unit" else "grid_boundary"
                tips[button] = Component.translatable("screen.latticeui.inplace.step", text(row.key),
                    (if (delta > 0) "+" else "") + NumericEditBox.format(delta), text(unit))
            }
        }
        choices.forEachIndexed { index, row ->
            val geometry = rowGeometry(row.key, numbers.size + index, CHOICE_LABEL_WIDTH)
            val controlLeft = left + geometry.labelWidth + LABEL_GAP
            when (row) {
                is ChoiceRow.Menu -> controls += row.dropdown.bind(controlLeft, geometry.top, right - controlLeft, width, height, geometry.visible)
                is ChoiceRow.TitleSwitch -> {
                    val toggle = row.field
                    toggle.x = controlLeft
                    toggle.y = geometry.top
                    toggle.width = right - controlLeft
                    toggle.visible = geometry.visible
                    if (!toggle.visible) toggle.setFocused(false)
                    controls += toggle
                    tips[toggle] = ModuleTitleSwitch.hint()
                }
            }
        }
        actionRows.forEachIndexed { index, actions ->
            layoutActions(actions, rowGeometry("", numbers.size + choices.size + index, 0), left, right)
        }
    }

    private fun layoutActions(actions: List<ModuleAction>, geometry: RowLayout, left: Int, right: Int) {
        val actionWidth = ((right - left - (actions.size - 1) * PANEL_GAP) / actions.size).coerceAtLeast(1)
        actions.forEachIndexed { index, action ->
            val actionLeft = left + index * (actionWidth + PANEL_GAP)
            val buttonWidth = if (index == actions.lastIndex) right - actionLeft else actionWidth
            val token = identity
            val button = actionWidgets.getOrPut(action) {
                Button.builder(Component.translatable(action.translationKey)) {
                    if (token != null && valid(token)) {
                        val id = ui.selectedModule?.instanceId ?: return@builder
                        val result = ui.performModuleAction(id, action)
                        failure = result.takeUnless { it == EditResult.SAVED }
                        sync()
                        if (result == EditResult.SAVE_FAILED && !ui.inPlaceVisible) detachedSaveFailure()
                        changed()
                    }
                }.size(1, CONTROL_HEIGHT).build()
            }
            button.x = actionLeft
            button.y = geometry.top
            button.width = buttonWidth.coerceAtLeast(1)
            button.visible = geometry.visible
            if (!button.visible) button.setFocused(false)
            controls += button
        }
    }

    private fun currentValue(key: String): Double = ui.selectedRegion?.relativeBounds?.let {
        when (key) { "x" -> it.left; "y" -> it.top; "width" -> it.width; else -> it.height }
    } ?: requireNotNull(ui.selectedModule).size.let { (if (key == "width") it.width else it.height) / GRID_SIZE }

    fun blur(commit: Boolean) {
        numbers.filter { it.box.isFocused }.forEach { if (commit && it.box.dirty) it.box.confirm(); it.box.setFocused(false) }
        controls.filter { it !is NumericEditBox }.forEach { it.setFocused(false) }
    }
    fun hide() {
        cancelFieldPointer()
        blur(false)
        controls.forEach { it.visible = false; it.setFocused(false); it.setTooltip(null) }
        dropdowns.forEach(InPlaceDropdown::hide)
    }
    fun clear() {
        hide()
        numbers.clear(); choices.clear(); actionRows.clear(); actionWidgets.clear(); controls.clear()
        tips.clear(); steps.clear(); rowLayouts.clear()
        identity = null; moduleRows = null; placement = null; scroll = 0; failure = null; titleFailure = null
    }

    fun click(x: Double, y: Double, button: Int): Boolean {
        if (popup?.click(x, y, button) == true) return true
        if (bounds?.contains(x, y) != true) return false
        val hit = controls.asReversed().firstOrNull { it.visible && it.active && it.isMouseOver(x, y) }
        val token = identity
        val step = (hit as? Button)?.let(steps::get)
        val hitBounds = hit?.let { UiRect(it.x.toDouble(), it.y.toDouble(), it.width.toDouble(), it.height.toDouble()) }
        var confirmed = true
        numbers.filter { it.box !== hit && it.box.isFocused }.forEach {
            if (it.box.dirty && !it.box.confirm()) confirmed = false
            it.box.setFocused(false)
        }
        controls.filter { it !== hit }.forEach { it.setFocused(false) }
        if (step != null) {
            // A confirmed draft can synchronously save, move the panel and rebuild every button.
            // Preserve the explicit field/delta intent, never replay the old widget or coordinates.
            if (confirmed && button == 0 && token != null && valid(token) && numbers.any { it.box === step.box } && step.box.visible) {
                val current = steps.entries.firstOrNull { it.value == step && it.key.visible && it.key.active }?.key
                if (current != null) {
                    current.playDownSound(Minecraft.getInstance().soundManager)
                    current.onPress()
                }
            }
            return true
        }
        if (hit != null && token != null && valid(token) && hit in controls && hit.visible && hit.active &&
            hitBounds == UiRect(hit.x.toDouble(), hit.y.toDouble(), hit.width.toDouble(), hit.height.toDouble())) {
            hit.mouseClicked(x, y, button)
            if (hit in controls && hit.visible) hit.setFocused(true)
            if (hit is NumericEditBox && hit.visible && button == 0) fieldPointer = FieldPointer(hit, button,
                requireNotNull(hitBounds), x, y)
        }
        return true
    }

    private fun cancelFieldPointer() {
        if (fieldPointer == null) return
        fieldPointer = null
        ui.cancelInput() // Preserve the pending matching release, not the old native widget callback.
    }

    fun mouseDragged(x: Double, y: Double, button: Int): Boolean {
        val pointer = fieldPointer ?: return false
        if (!pointer.box.visible || identity?.let(::valid) != true || !x.isFinite() || !y.isFinite() ||
            pointer.bounds != UiRect(pointer.box.x.toDouble(), pointer.box.y.toDouble(), pointer.box.width.toDouble(), pointer.box.height.toDouble())) {
            cancelFieldPointer(); return true
        }
        if (pointer.button == button) {
            pointer.box.mouseDragged(x, y, button, x - pointer.x, y - pointer.y)
            pointer.x = x; pointer.y = y
        }
        return true
    }

    fun mouseReleased(x: Double, y: Double, button: Int) {
        val pointer = fieldPointer ?: return
        if (pointer.button != button) return
        fieldPointer = null
        if (pointer.box.visible && identity?.let(::valid) == true) pointer.box.mouseReleased(x, y, button)
    }

    fun keyPressed(key: Int, scan: Int, modifiers: Int): Boolean {
        if (!ui.inPlaceVisible) return false
        if (popup?.keyPressed(key) == true) return true
        if (key == GLFW_KEY_TAB) {
            val fields = numbers.map { it.box } + choices.mapNotNull { it.field } + actionWidgets.values
            val visible = fields.filter { it.visible && it.active }
            if (visible.isEmpty()) return false
            val index = visible.indexOfFirst { it.isFocused }
            blur(true)
            val backwards = modifiers and GLFW_MOD_SHIFT != 0
            visible[Math.floorMod(if (index < 0) { if (backwards) visible.lastIndex else 0 }
                else index + if (backwards) -1 else 1, visible.size)].setFocused(true)
            return true
        }
        numbers.firstOrNull { it.box.visible && it.box.isFocused }?.box?.let { box ->
            box.keyPressed(key, scan, modifiers)
            if (key == GLFW_KEY_ESCAPE) cancelFieldPointer()
            if (key == GLFW_KEY_ENTER || key == GLFW_KEY_KP_ENTER) sync()
            return true // Includes an inventory close key awaiting its charTyped event.
        }
        val focused = controls.firstOrNull { it.visible && it.active && it.isFocused }
        if (focused != null && CommonInputs.selected(key)) {
            focused.keyPressed(key, scan, modifiers); return true
        }
        return false
    }

    fun charTyped(char: Char, modifiers: Int): Boolean {
        if (popup != null) return true
        return numbers.firstOrNull { it.box.visible && it.box.isFocused }?.box?.charTyped(char, modifiers) ?: false
    }

    fun scroll(x: Double, y: Double, delta: Double): Boolean {
        if (popupBounds?.contains(x, y) == true) return popup!!.scroll(delta)
        val hadPopup = popup != null
        closePopup()
        if (bounds?.contains(x, y) != true) return hadPopup
        blur(false)
        scroll = (scroll + if (delta > 0) -ROW_HEIGHT else if (delta < 0) ROW_HEIGHT else 0).coerceIn(0, maxScroll)
        layoutWidgets()
        return true
    }

    fun closePopup() { dropdowns.forEach(InPlaceDropdown::close) }

    fun tooltip(x: Double, y: Double): Component? {
        popup?.let { return it.tooltip(x, y) }
        if (managementBounds?.contains(x, y) == true || bounds?.contains(x, y) != true) return null
        // AbstractWidget.isMouseOver deliberately excludes disabled buttons; their boundary
        // explanations still belong to the visible top surface and must remain discoverable.
        val widget = controls.asReversed().firstOrNull {
            it.visible && x >= it.x && x < it.x + it.width && y >= it.y && y < it.y + it.height
        } ?: return null
        val dropdown = dropdowns.firstOrNull { widget in it.widgets }
        val result = if (widget is ModuleTitleSwitch) titleFailure else (widget as? NumericEditBox)?.failure ?: dropdown?.failure
        return if (result == EditResult.GEOMETRY) text("geometry_rejected")
            else dropdown?.tooltip(x, y) ?: tips[widget]
    }

    fun render(gui: GuiGraphics, font: Font, mouseX: Int, mouseY: Int, partialTick: Float) {
        val panel = bounds ?: return
        UiLayers.render(gui, UiSurface.IN_PLACE, NativeUiPath.NONE) {
            gui.fill(panel.left.toInt(), panel.top.toInt(), panel.right.toInt(), panel.bottom.toInt(), 0xFF141B2A.toInt())
            gui.renderOutline(panel.left.toInt(), panel.top.toInt(), panel.width.toInt(), panel.height.toInt(), 0xFFB4C7E8.toInt())
            ClientText.draw(gui, font, text(if (ui.protectionEditable) "protection" else "module"), panel.left.toInt() + 5, panel.top.toInt() + 5, panel.width.toInt() - 10, -1)
            if (!readable) {
                ClientText.wrapped(gui, font, status, panel.left.toInt() + PADDING, panel.top.toInt() + HEADER_HEIGHT, (panel.width.toInt() - 2 * PADDING).coerceAtLeast(1), 0xFFFFAE44.toInt())
            } else {
                rowLayouts.filter { it.visible && it.key.isNotEmpty() }.forEach { row ->
                    // Axes use their conventional short labels; the native field's narration and
                    // step tooltip retain the full relative-to-container description.
                    val label = if (row.key == "x" || row.key == "y") Component.literal(row.key.uppercase()) else text(row.key)
                    ClientText.draw(gui, font, label, row.labelLeft, row.top + (CONTROL_HEIGHT - 8) / 2, row.labelWidth, -1)
                }
                val menus = dropdowns
                val covered = managementBounds?.contains(mouseX.toDouble(), mouseY.toDouble()) == true || popup != null
                controls.forEach { widget ->
                    widget.render(gui, if (covered) -1 else mouseX, mouseY, partialTick)
                    val feedback = if (widget is ModuleTitleSwitch && titleFailure != null) EditFeedback.ERROR
                        else menus.firstOrNull { widget in it.widgets }?.feedback
                    feedback?.color?.let {
                        if (widget.visible) gui.renderOutline(widget.x, widget.y, widget.width, widget.height, it)
                    }
                }
                if (status != null) ClientText.draw(gui, font, requireNotNull(status), panel.left.toInt() + PADDING,
                    panel.bottom.toInt() - PADDING - footerHeight + 2, panel.width.toInt() - 2 * PADDING, 0xFFFF6666.toInt())
                else if (maxScroll > 0) ClientText.draw(gui, font, Component.translatable("screen.latticeui.manage.scroll_hint"), panel.left.toInt() + PADDING,
                    panel.bottom.toInt() - PADDING - footerHeight + 2, panel.width.toInt() - 2 * PADDING, -1)
            }
        }
    }

    fun renderPopup(gui: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
        val active = popup ?: return
        UiLayers.render(gui, UiSurface.POPUP, NativeUiPath.NONE) { active.renderPopup(gui, mouseX, mouseY, partialTick) }
    }

    private companion object {
        const val PADDING = 5
        const val HEADER_HEIGHT = 18
        const val ROW_HEIGHT = 22
        const val CONTROL_HEIGHT = 20
        const val STATUS_HEIGHT = 12
        const val LABEL_GAP = 4
        const val STEP_GAP = 2
        const val STEP_WIDTH = 16
        const val CHOICE_LABEL_WIDTH = 64 // Fits English Arrangement/Anchor and Chinese labels without wrapping.
        const val NUMBER_LABEL_WIDTH = 32 // Short X/Y axes, Width/Height; never steals the numeric group's space.
        const val CHOICE_WIDTH = 160.0
        const val NUMBER_WIDTH = 178.0
        const val MIN_CHOICE_WIDTH = 150.0
        const val MIN_NUMBER_WIDTH = 170.0 // At least 52px native input plus all four step buttons.
    }
}

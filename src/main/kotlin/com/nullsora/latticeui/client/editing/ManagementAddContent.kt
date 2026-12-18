package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.api.client.ModuleAvailability
import com.nullsora.latticeui.layout.GRID_SIZE
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleAddition
import com.nullsora.latticeui.layout.ModuleSize
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.shared.catalog.ModuleType
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import net.minecraft.client.gui.components.Tooltip

/** Full-width, scrollable list of all optional module definitions. */
internal class ManagementAddContent(
    private val session: LayoutSession,
    private val surface: ManagementSurface,
    private val showNotice: (Component?) -> Unit,
    private val requestRebuild: () -> Unit,
    private val moduleAvailability: () -> Map<ModuleType, ModuleAvailability> = { emptyMap() },
    private val textHeight: (Component, Int) -> Int = { _, _ -> PANEL_NOTICE_HEIGHT },
    private val knownModuleTypes: () -> List<ModuleType> = { session.moduleTypes },
    private val editAllowed: () -> Boolean = { true },
    private val addModule: (ModuleType) -> ModuleView? = { session.addModule(it) },
    private val planModuleAddition: (ModuleType) -> ModuleAddition = { session.planModuleAddition(it) },
) : ManagementContent {
    var availabilityNotice: Component? = null
        private set
    private var availabilityHeight = 0
    private var namespaces: List<String> = emptyList()
    private var selectedNamespace: String? = null
    private var types: List<ModuleType> = emptyList()
    private var availability: Map<ModuleType, ModuleAvailability> = emptyMap()
    private val rows = linkedSetOf<Button>()
    val rowButtons: Set<Button> get() = rows
    private var observedGeometry = -1L
    private var observedMode = LayoutMode.USE
    private val scrollPositions = mutableMapOf<String, Int>()
    private var tabPage = 0
    private var tabCapacity = 1
    private var paged = false
    override val header: Component get() = Component.translatable("screen.latticeui.manage.add.title")
    override val headerHeight: Int get() = if (namespaces.isEmpty()) 0 else TYPE_STEP
    override val noticeTop: Int get() = headerHeight + types.size * TYPE_STEP + PANEL_GAP
    override val height: Int get() = noticeTop + PANEL_NOTICE_HEIGHT + availabilityHeight

    fun hasCatalog() = catalog(moduleAvailability()).isNotEmpty()

    /** Non-render update: compare snapshots without re-running placement searches on idle ticks. */
    fun needsRefresh(): Boolean = observedMode != session.mode ||
        observedGeometry != session.layoutMetrics.calculationCount || availability != moduleAvailability()

    fun tooltipAt(x: Double, y: Double): Tooltip? =
        rows.firstOrNull { it.visible && x >= it.x && x < it.x + it.width && y >= it.y && y < it.y + it.height }?.tooltip

    private fun catalog(states: Map<ModuleType, ModuleAvailability>) =
        (knownModuleTypes() + session.moduleTypes + states.keys).filter(session::listsForManualAdd)
            .distinctBy { it.definition.id }

    override fun prepare() {
        // The supplier reads the runtime's last non-render snapshot, never a provider or probe.
        availability = moduleAvailability()
        observedGeometry = session.layoutMetrics.calculationCount
        observedMode = session.mode
        val catalog = catalog(availability)
        namespaces = catalog.map { it.namespace }.distinct().sortedWith(compareBy<String> { it != "latticeui" }.thenBy { it })
        if (selectedNamespace !in namespaces) {
            selectedNamespace = namespaces.firstOrNull()
            restoreScroll()
        }
        types = catalog.filter { it.namespace == selectedNamespace }
        paged = namespaces.size > ((surface.width + PANEL_GAP) / (MIN_TAB_WIDTH + PANEL_GAP)).coerceAtLeast(1)
        tabCapacity = if (paged) ((surface.width - 2 * (PAGER_WIDTH + PANEL_GAP) + PANEL_GAP) / (MIN_TAB_WIDTH + PANEL_GAP)).coerceAtLeast(1)
            else namespaces.size.coerceAtLeast(1)
        tabPage = tabPage.coerceIn(0, ((namespaces.size - 1).coerceAtLeast(0) / tabCapacity))
        val explanations = types.mapNotNull { type ->
            val reason = availabilityReason(type, availability) ?: return@mapNotNull null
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

    private fun availabilityReason(type: ModuleType, states: Map<ModuleType, ModuleAvailability>): Component? =
        when (val state = states[type]) {
            is ModuleAvailability.Waiting -> state.reason
            is ModuleAvailability.Unavailable -> state.reason
            ModuleAvailability.Available -> null
            null -> if (type in session.moduleTypes) null else missingClient()
        }

    private fun missingClient() = Component.translatableWithFallback("screen.latticeui.module.client_missing",
        "No client display provider is registered. A client integration must register one before this module can be displayed.")

    private fun sizeHint(key: String, size: ModuleSize): Component =
        Component.translatable("screen.latticeui.manage.$key", size.width / GRID_SIZE.toInt(), size.height / GRID_SIZE.toInt())

    private fun reason(type: ModuleType, plan: ModuleAddition.Blocked): Component = when (plan) {
        is ModuleAddition.NoSpace -> sizeHint("add_no_space", plan.minimum)
        ModuleAddition.AlreadyPresent.EXPANDED -> Component.translatable(
            if (session.minimizedModuleViews.any { it.type == type }) "screen.latticeui.manage.add_find_existing"
            else "screen.latticeui.manage.add_already_present")
        ModuleAddition.AlreadyPresent.NEEDS_RECOVERY -> Component.translatable("screen.latticeui.manage.add_find_existing")
        ModuleAddition.Unavailable.SESSION_CLOSED -> Component.translatable("screen.latticeui.manage.change_rejected")
        ModuleAddition.Unavailable.LAYOUT_FULL -> Component.translatable("screen.latticeui.manage.add_limit")
        ModuleAddition.Unavailable.TYPE_UNAVAILABLE -> missingClient()
        ModuleAddition.Unavailable.UNSUPPORTED -> Component.translatable("screen.latticeui.manage.change_rejected")
    }

    fun rememberScroll() { selectedNamespace?.let { scrollPositions[it] = surface.scrollOffset } }
    fun restoreScroll() { surface.restoreScroll(selectedNamespace?.let { scrollPositions[it] } ?: 0) }

    private fun select(namespace: String) {
        if (selectedNamespace == namespace) return
        rememberScroll()
        selectedNamespace = namespace
        restoreScroll()
        showNotice(null)
        requestRebuild()
    }

    override fun build() {
        rows.clear()
        if (paged) {
            surface.button(surface.left, 0, PAGER_WIDTH, Component.literal("‹"), confirmDraft = false, fixed = true) {
                tabPage--; requestRebuild()
            }.active = tabPage > 0
            surface.button(surface.right - PAGER_WIDTH, 0, PAGER_WIDTH, Component.literal("›"), confirmDraft = false, fixed = true) {
                tabPage++; requestRebuild()
            }.active = (tabPage + 1) * tabCapacity < namespaces.size
        }
        val tabs = namespaces.drop(tabPage * tabCapacity).take(tabCapacity)
        val left = surface.left + if (paged) PAGER_WIDTH + PANEL_GAP else 0
        val width = (surface.width - if (paged) 2 * (PAGER_WIDTH + PANEL_GAP) else 0).coerceAtLeast(1)
        val tabWidth = ((width - (tabs.size - 1).coerceAtLeast(0) * PANEL_GAP) / tabs.size.coerceAtLeast(1)).coerceAtLeast(1)
        tabs.forEachIndexed { index, namespace ->
            val label = Component.translatableWithFallback("screen.$namespace.module_tab", namespace)
            surface.button(left + index * (tabWidth + PANEL_GAP), 0, tabWidth, label, Tooltip.create(label), confirmDraft = false, fixed = true) {
                select(namespace)
            }.active = namespace != selectedNamespace
        }
        types.forEachIndexed { index, type ->
            val unavailable = availabilityReason(type, availability)
            val plan = if (unavailable == null) planModuleAddition(type) else null
            val hint = when (plan) {
                null -> unavailable
                is ModuleAddition.Ready -> sizeHint(if (plan.size == plan.initialSize) "add_size" else "add_will_fit", plan.size)
                is ModuleAddition.Blocked -> reason(type, plan)
            }
            surface.button(surface.left, headerHeight + index * TYPE_STEP, surface.width,
                Component.translatable(type.addTranslationKey), hint?.let { Tooltip.create(it) }) {
                // A provider, restore or resize may invalidate a button since it was built.
                val allowed = editAllowed()
                val available = availabilityReason(type, moduleAvailability()) == null
                val added = if (available && allowed) addModule(type) else null
                showNotice(when {
                    !allowed -> Component.translatable("screen.latticeui.inventory.edit_requires_empty_cursor")
                    available && added == null && planModuleAddition(type) is ModuleAddition.Ready ->
                        Component.translatable("screen.latticeui.inplace.save_failed")
                    added != null && plan is ModuleAddition.Ready && added.size != plan.initialSize -> sizeHint("add_fitted", added.size)
                    else -> null
                })
                requestRebuild()
            }.also { row ->
                row.active = plan is ModuleAddition.Ready
                rows += row
            }
        }
    }

    override fun render(gui: GuiGraphics, font: Font) = Unit

    private companion object {
        const val TYPE_STEP = PANEL_CONTROL_HEIGHT + PANEL_GAP
        const val MIN_TAB_WIDTH = 72
        const val PAGER_WIDTH = 20
    }
}

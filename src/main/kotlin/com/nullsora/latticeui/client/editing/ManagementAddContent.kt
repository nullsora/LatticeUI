package com.nullsora.latticeui.client.editing

import com.nullsora.latticeui.api.client.ModuleAvailability
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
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
) : ManagementContent {
    var availabilityNotice: Component? = null
        private set
    private var availabilityHeight = 0
    private var namespaces: List<String> = emptyList()
    private var selectedNamespace: String? = null
    private var types: List<ModuleType> = emptyList()
    private var availability: Map<ModuleType, ModuleAvailability> = emptyMap()
    private val scrollPositions = mutableMapOf<String, Int>()
    private var tabPage = 0
    private var tabCapacity = 1
    private var paged = false
    override val header: Component get() = Component.translatable("screen.latticeui.manage.add.title")
    override val headerHeight: Int get() = if (namespaces.isEmpty()) 0 else TYPE_STEP
    override val noticeTop: Int get() = headerHeight + types.size * TYPE_STEP + PANEL_GAP
    override val height: Int get() = noticeTop + PANEL_NOTICE_HEIGHT + availabilityHeight

    override fun prepare() {
        // The supplier reads the runtime's last non-render snapshot, never a provider or probe.
        availability = moduleAvailability()
        val catalog = (knownModuleTypes() + session.moduleTypes + availability.keys).distinctBy { it.definition.id }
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
            val state = state(type)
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

    private fun state(type: ModuleType): ModuleAvailability = availability[type] ?: if (type in session.moduleTypes) ModuleAvailability.Available
        else ModuleAvailability.Unavailable(Component.translatableWithFallback("screen.latticeui.module.client_missing",
            "No client display provider is registered. A client integration must register one before this module can be displayed."))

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
            surface.button(surface.left, headerHeight + index * TYPE_STEP, surface.width,
                Component.translatable(type.addTranslationKey)) {
                val added = session.addModule(type) != null
                showNotice(if (added) null else Component.translatable("screen.latticeui.manage.no_room_add"))
                requestRebuild()
            }.active = state(type) == ModuleAvailability.Available && session.mode == LayoutMode.EDIT && session.canAdd(type)
        }
    }

    override fun render(gui: GuiGraphics, font: Font) = Unit

    private companion object {
        const val TYPE_STEP = PANEL_CONTROL_HEIGHT + PANEL_GAP
        const val MIN_TAB_WIDTH = 72
        const val PAGER_WIDTH = 20
    }
}

package com.nullsora.latticeui.client.rendering
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.ControlModuleLayout
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.client.storage.layout.ModuleDefaultsStore
import com.nullsora.latticeui.client.storage.layout.DefaultsSaveResult
import com.nullsora.latticeui.client.storage.layout.LayoutTransferFailure
import com.nullsora.latticeui.client.storage.layout.LayoutWarning
import com.nullsora.latticeui.client.editing.InPlaceDropdown

import com.nullsora.latticeui.client.editing.ManagementPage
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.editing.PANEL_GAP
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.DynamicTest
import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Files
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import org.lwjgl.glfw.GLFW.*
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component

class ControlModuleVariantsTest {
    @TempDir lateinit var root: Path
    private fun controlInputs() = LayoutKind.entries.flatMap { kind ->
        ModuleType.INVENTORY_CONTROLS.variantsFor(kind).map { kind to it.stableId }
    }

    private data class TitleTarget(val title: ModuleTitle, val x: Double, val y: Double) {
        fun press(panel: ManagementPanel, button: Int) = panel.pressTitle(title, x, y, button)
        fun release(panel: ManagementPanel, button: Int) = panel.mouseReleased(x, y, button, title)
    }

    private fun titleTarget(layout: LayoutSession, instanceId: String, width: Int = 801, height: Int = 601): TitleTarget {
        val modules = layout.visibleModuleViews
        val viewport = UiRect(0.0, 0.0, width.toDouble(), height.toDouble())
        val content = requireNotNull(modules.single { it.instanceId == instanceId }.contentBounds)
        val revealed = ModuleTitleBars.project(modules, viewport, emptyList(), content.left + 2, content.top + 2, canHover = true)
        val base = revealed.titles.single { it.instanceId == instanceId }
        val x = base.tabBounds.left + 2
        val y = base.tabBounds.top + 2
        val title = requireNotNull(ModuleTitleBars.project(modules, viewport, emptyList(), x, y,
            canHover = true, previous = revealed.hover).titleAt(x, y))
        assertEquals(instanceId, title.instanceId)
        return TitleTarget(title, x, y)
    }

    private fun openProperties(panel: ManagementPanel, target: TitleTarget) {
        assertTrue(target.press(panel, 1))
        assertTrue(target.release(panel, 1))
        assertEquals(target.title.instanceId, panel.gridReferenceInstanceId)
        assertNotNull(panel.inPlacePointerBounds)
    }

    private class ControlInputFixture(kind: LayoutKind, variant: String) : AutoCloseable {
        private val otherType = (ModuleRegistry.Builder(includeBuiltIns = false).register(ModuleDefinition(
            "test:right_target", "test.right_target", LayoutKind.entries.toSet(), InstancePolicy.SINGLE,
            listOf(DisplayVariant("default", "test.default", FootprintSpec.Fixed(ModuleGridSize(4, 4)))))) as ModuleRegistrationResult.Registered).type
        val layout = LayoutSession(kind, listOf(ModuleType.INVENTORY_CONTROLS, otherType)).also {
            it.resize(1001, 801); it.setMode(LayoutMode.EDIT)
        }
        val controlId = layout.moduleViews.single().instanceId
        val otherId: String
        val panel: ManagementPanel
        val geometry: ControlModuleGeometry
        var gearClicks = 0
            private set
        var editAllowed = true
        private val gear: Button
        init {
            if (variant != layout.moduleViews.single().variantId) assertTrue(layout.setVariant(controlId, variant))
            otherId = requireNotNull(layout.addModule(otherType)).instanceId
            layout.setMode(LayoutMode.USE)
            val bounds = requireNotNull(layout.visibleModuleViews.single { it.instanceId == controlId }.contentBounds)
            geometry = ControlModuleGeometry(bounds, ControlModuleLayout.forVariant(variant))
            panel = ManagementPanel(layout, {}, {}, protectionEditAllowed = { editAllowed }).also {
                it.syncGeometry(1001, 801)
            }
            gear = geometry.createButton(managementOpen = false) { gearClicks++ }
        }
        fun clickGear(button: Int): Boolean {
            val rect = geometry.visibleButton
            val x = rect.left + 4.5
            val y = rect.top + 4.5
            val titles = ModuleTitleBars.project(layout.visibleModuleViews, UiRect(0.0, 0.0, 1001.0, 801.0),
                emptyList(), x, y, canHover = true)
            assertNull(titles.titleAt(x, y), "the button is not a title drag target")
            assertEquals(UiSurface.CONTROLS, UiSurfaceOrder.pointerOwner(x, y,
                panel.surfaceHits + titles.titles.flatMap { it.hits() } + UiSurfaceHit(UiSurface.CONTROLS, geometry.bounds)))
            assertTrue(gear.isMouseOver(geometry.widgetMouseX(x), geometry.widgetMouseY(y)))
            assertFalse(panel.mouseClicked(x, y, button), "no edit interception in use mode")
            return withNativeWidgetAudio { gear.mouseClicked(geometry.widgetMouseX(x), geometry.widgetMouseY(y), button) }
        }
        override fun close() { panel.close(); layout.close() }
    }

    @TestFactory fun `control title opens properties only on matching short release and outside click only dismisses`() =
        controlInputs().map { (kind, variant) -> DynamicTest.dynamicTest("$kind $variant") {
            ControlInputFixture(kind, variant).use { f ->
                val before = f.layout.savedModules()
                val target = titleTarget(f.layout, f.controlId, 1001, 801)
                val (title, x, y) = target
                assertNull(title.close)
                assertTrue(target.press(f.panel, 1))
                assertTrue(f.panel.hasPointerCapture)
                assertNull(f.panel.gridReferenceInstanceId)
                assertNull(f.panel.inPlacePointerBounds)
                assertTrue(f.panel.mouseDragged(x + 18, y + 9, 0), "a different button cannot drag the captured right target")
                assertTrue(f.panel.mouseReleased(x, y, 0), "a different release is consumed without completing the right press")
                assertTrue(f.panel.hasPointerCapture)
                assertNull(f.panel.inPlacePointerBounds)
                assertTrue(f.panel.mouseReleased(x + 1, y + 1, 1, title))
                assertEquals(f.controlId, f.panel.gridReferenceInstanceId)
                assertNotNull(f.panel.inPlacePointerBounds)
                assertEquals(LayoutMode.EDIT, f.layout.mode)
                assertFalse(f.panel.showGrid, "properties alone do not show the drag grid")
                assertFalse(f.panel.blocksPointer(x, y))
                assertTrue(f.panel.mouseClicked(x, y, 1))
                assertTrue(target.release(f.panel, 1))
                assertNull(f.panel.inPlacePointerBounds, "an outside press dismisses without reopening")
                assertEquals(LayoutMode.USE, f.layout.mode)
                for (withDragEvent in listOf(false, true)) {
                    assertTrue(target.press(f.panel, 1))
                    if (withDragEvent) assertTrue(f.panel.mouseDragged(x + 18, y + 9, 1))
                    assertTrue(f.panel.mouseReleased(x + 18, y + 9, 1))
                    assertNull(f.panel.inPlacePointerBounds, "crossing the threshold neither opens nor moves a right target")
                }
                openProperties(f.panel, titleTarget(f.layout, f.otherId, 1001, 801))
                assertFalse(f.panel.blocksPointer(x, y))
                assertTrue(f.panel.mouseClicked(x, y, 1))
                assertTrue(target.release(f.panel, 1))
                assertNull(f.panel.gridReferenceInstanceId, "one outside click cannot switch targets")
                assertNull(f.panel.inPlacePointerBounds)
                openProperties(f.panel, target)
                assertEquals(before, f.layout.savedModules())
                assertEquals(0, f.gearClicks, "title input never activates the gear")
                assertEquals(LayoutMode.EDIT, f.layout.mode)
                assertFalse(f.panel.isOpen)
            }
        } }

    @TestFactory fun `right title capture retires its release after cancellation geometry busy state variant reset or close`() =
        controlInputs().map { (kind, variant) -> DynamicTest.dynamicTest("$kind $variant") {
            for (cancel in 0..5)
                ControlInputFixture(kind, variant).use { f ->
                    val target = titleTarget(f.layout, f.controlId, 1001, 801)
                    assertTrue(target.press(f.panel, 1))
                    when (cancel) {
                        0 -> f.panel.cancelInput()
                        1 -> f.panel.syncGeometry(1003, 803)
                        2 -> { f.editAllowed = false; f.panel.validation() }
                        3 -> {
                            f.layout.setMode(LayoutMode.EDIT)
                            assertTrue(f.layout.setVariant(f.controlId, if (variant == "compact") "roomy" else "compact"))
                            f.layout.setMode(LayoutMode.USE)
                            f.panel.validation()
                        }
                        4 -> { assertTrue(f.layout.resetToDefaultLayout()); f.panel.validation() }
                        else -> f.panel.close()
                    }
                    assertFalse(f.panel.hasPointerCapture)
                    val before = f.layout.savedModules()
                    if (cancel == 5) {
                        assertTrue(ClientModuleInputRetirement.consumeMouseRelease(1), "closing hands off the retired release")
                        assertFalse(ClientModuleInputRetirement.consumeMouseRelease(1))
                    } else {
                        assertTrue(target.release(f.panel, 1), "a retired right release cannot reach the inventory or a stale button")
                        assertFalse(target.release(f.panel, 1), "only the original release is fenced")
                    }
                    assertEquals(before, f.layout.savedModules())
                    assertEquals(0, f.gearClicks)
                    assertNull(f.panel.inPlacePointerBounds)
                }
        } }

    @Test fun `roomy and compact native controls retain left clicks without starting title editing`() {
        for ((kind, variant) in controlInputs())
            ControlInputFixture(kind, variant).use { f ->
                assertFalse(f.clickGear(1))
                assertFalse(f.clickGear(2))
                assertEquals(0, f.gearClicks)
                assertTrue(f.clickGear(0))
                assertFalse(f.panel.hasPointerCapture)
                assertEquals(1, f.gearClicks)
                assertEquals(LayoutMode.USE, f.layout.mode)
                assertNull(f.panel.gridReferenceInstanceId)
                assertNull(f.panel.inPlacePointerBounds)
            }
    }

    private val expected = linkedMapOf(
        "roomy" to ModuleSize(36, 36),
        "compact" to ModuleSize(18, 18),
    )

    private fun chooseVariant(panel: ManagementPanel, id: String, index: Int) {
        val field = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first()
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(field.x + 1.0, field.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(field.x + 1.0, field.y + 1.0, 0))
        repeat(8) { assertTrue(panel.keyPressed(GLFW_KEY_UP, 0, 0)) }
        repeat(index) { assertTrue(panel.keyPressed(GLFW_KEY_DOWN, 0, 0)) }
        assertEquals(id, panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().single { it.candidate }.optionId)
        assertTrue(panel.keyPressed(GLFW_KEY_ENTER, 0, 0))
    }

    @Test fun `failed control size save rolls back until explicit retry then survives reopening`() {
        val type = ModuleType.INVENTORY_CONTROLS
        val store = LayoutStore(root.resolve("rollback"))
        val scope = LayoutEnvironment.singleplayer(root.resolve("rollback-world"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(type)).also { it.resize(801, 601) }
        assertTrue(store.saveEdit(layout))
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { store.saveEdit(layout) })
        val before = layout.visibleModuleViews.single()
        panel.syncGeometry(801, 601)
        openProperties(panel, titleTarget(layout, before.instanceId))
        val file = store.path(scope, LayoutKind.BACKPACK)
        val bytes = Files.readAllBytes(file)
        val lock = file.resolveSibling("${file.fileName}.lock")
        FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel -> channel.lock().use {
            chooseVariant(panel, "compact", 1)
            assertEquals(before, layout.visibleModuleViews.single())
            assertArrayEquals(bytes, Files.readAllBytes(file))
        } }
        panel.validation()
        assertEquals(before, layout.visibleModuleViews.single(), "unlocking must not replay the failed choice")
        assertEquals("roomy", store.open(scope, LayoutKind.BACKPACK, listOf(type)).moduleViews.single().variantId)
        chooseVariant(panel, "compact", 1)
        val reopened = store.open(scope, LayoutKind.BACKPACK, listOf(type)).also { it.resize(801, 601) }
        assertEquals(before.instanceId, reopened.visibleModuleViews.single().instanceId)
        assertEquals("compact", reopened.visibleModuleViews.single().variantId)
        assertEquals(ModuleSize(18, 18), reopened.visibleModuleViews.single().size)
        panel.close(); layout.close(); reopened.close()
    }

    @Test
    fun `creation defaults cannot install a removed control arrangement`() {
        val type = ModuleType.INVENTORY_CONTROLS
        val invalid = ModuleDefaults.author(type, LayoutKind.SHARED_OVERLAY).copy(
            variantId = "compact_horizontal_three", size = ModuleSize(54, 18))
        val defaults = ModuleDefaults(mapOf((type.definition.id to LayoutKind.SHARED_OVERLAY) to invalid))
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY, listOf(type), defaults = defaults).also { it.resize(800, 600) }
        val control = layout.visibleModuleViews.single()
        assertEquals("roomy", control.variantId)
        assertEquals(ModuleSize(36, 36), control.size)
        assertTrue(control.isVisible)
    }

    @Test
    fun `defaults and layout files reject a removed control arrangement in either layout`() {
        val type = ModuleType.INVENTORY_CONTROLS
        val registry = ModuleRegistry.Builder().freeze()
        val variant = "standard_vertical_three"
        for (kind in LayoutKind.entries) {
            val config = root.resolve("config-$kind").also(Files::createDirectories)
            Files.writeString(config.resolve("module-defaults.json"), """{"schema":1,"modules":{"${type.definition.id}":{
                "backpack":{"variant":"$variant"},"shared_overlay":{"variant":"$variant"}}}}""")
            val warnings = mutableListOf<String>()
            val defaultsStore = ModuleDefaultsStore(config, warnings::add)
            val defaults = defaultsStore.load(registry)
            assertEquals(ModuleDefaults.author(type, kind), defaults.forModule(type, kind))
            assertEquals(2, warnings.size)
            val editor = defaultsStore.openEditor(registry)
            val draft = editor.entry(type, kind).apply {
                addProperty("variant", variant)
            }
            val configBytes = Files.readAllBytes(config.resolve("module-defaults.json"))
            assertEquals(DefaultsSaveResult.INVALID, editor.save(type, kind, draft))
            assertArrayEquals(configBytes, Files.readAllBytes(config.resolve("module-defaults.json")))

            val store = LayoutStore(root.resolve("codec-$kind"), defaults = defaults)
            val scope = LayoutEnvironment.singleplayer(root.resolve("codec-world-$kind"))
            val target = store.open(scope, kind, listOf(type)).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            assertTrue(store.saveEdit(target))
            val exported = store.exportLayout(target) as LayoutTransferResult.Exported
            val targetBytes = Files.readAllBytes(store.path(scope, kind))
            val before = target.moduleViews
            val forged = Files.readString(exported.path).replace("\"roomy\"", "\"$variant\"")
            Files.writeString(exported.path, forged)
            assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.INVALID_DATA), store.importLayout(target, exported.path.fileName.toString()))
            assertEquals(before, target.moduleViews)
            assertArrayEquals(targetBytes, Files.readAllBytes(store.path(scope, kind)))
            val forgedScope = LayoutEnvironment.singleplayer(root.resolve("forged-world-$kind"))
            val localFile = store.path(forgedScope, kind)
            Files.writeString(localFile, forged)
            val reopened = store.open(forgedScope, kind, listOf(type)).also { it.resize(800, 600) }
            assertEquals(LayoutWarning.CORRUPT_DEFAULTS, store.warning(reopened))
            assertEquals("roomy", reopened.visibleModuleViews.single().variantId)
            assertEquals(forged, Files.readString(localFile), "invalid local data is not silently rewritten")
            target.close(); reopened.close()
        }
    }

    @Test
    fun `variant contexts are general declarations and every registered context needs an available variant`() {
        val base = DisplayVariant("ordinary", "ordinary", FootprintSpec.Fixed(ModuleGridSize(2, 2)))
        val restricted = base.copy(id = "arbitrary", contexts = setOf(LayoutKind.BACKPACK))
        val builder = ModuleRegistry.Builder(includeBuiltIns = false)
        val type = (builder.register(ModuleDefinition("test:contextual", "test", LayoutKind.entries.toSet(),
            InstancePolicy.MULTIPLE, listOf(restricted, base), "arbitrary")) as ModuleRegistrationResult.Registered).type
        assertEquals(listOf("arbitrary", "ordinary"), type.variantsFor(LayoutKind.BACKPACK).map { it.stableId })
        assertEquals(listOf("ordinary"), type.variantsFor(LayoutKind.SHARED_OVERLAY).map { it.stableId })
        val initial = ModuleDefaults(mapOf((type.definition.id to LayoutKind.SHARED_OVERLAY) to
            ModuleDefaults.author(type, LayoutKind.BACKPACK).copy(present = true)))
        val shared = LayoutSession(LayoutKind.SHARED_OVERLAY, listOf(type), defaults = initial).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val id = requireNotNull(shared.addModule(type)).instanceId
        assertEquals("ordinary", shared.moduleViews.single().variantId)
        assertFalse(shared.setVariant(id, "arbitrary"))
        assertEquals(ModuleRegistrationResult.Rejected(ModuleRegistrationFailure.INVALID_DEFINITION), builder.register(
            ModuleDefinition("test:unusable", "test", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE, listOf(restricted))))
    }

    @Test
    fun `both layouts save only the two square control variants`() {
        val type = ModuleType.INVENTORY_CONTROLS
        assertEquals(expected, type.variants.associate { it.stableId to it.size })
        assertEquals(ModuleSize(36, 36), type.defaultSize)
        assertEquals("roomy", type.defaultVariantId)
        assertTrue(type.variants.all { it.expectedSlotCount == 0 && it.slotOffsets.isEmpty() })
        for ((native, count) in mapOf(ModuleType.INVENTORY_EQUIPMENT to 4, ModuleType.INVENTORY_CRAFTING to 5,
            ModuleType.CARRIED_SHULKER to 27, ModuleType.CARRIED_ENDER to 27)) {
            assertTrue(native.variants.all { it.expectedSlotCount == count && it.slotOffsets.size == count &&
                it.footprint is com.nullsora.latticeui.api.FootprintSpec.Fixed })
            assertTrue(native.variants.all { variant -> variant.slotOffsets.all {
                it.x >= 0 && it.y >= 0 && it.x + 18 <= variant.size.width && it.y + 18 <= variant.size.height
            } })
        }
        val store = LayoutStore(root.resolve("layouts"))
        val scope = LayoutEnvironment.singleplayer(root.resolve("world"))
        for (kind in listOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY)) {
            val layout = store.open(scope, kind, listOf(type)).also { it.resize(801, 601) }
            val id = layout.moduleViews.single().instanceId
            assertEquals("roomy", layout.moduleViews.single().variantId)
            assertEquals(expected, type.variantsFor(kind).associate { it.stableId to it.size })
            assertFalse(layout.setVariant(id, "compact"))
            layout.setMode(LayoutMode.EDIT)
            assertFalse(layout.hideModule(id))
            assertFalse(layout.removeModule(id))
            assertNull(layout.addModule(type), "required controls remain singleton")
            val before = layout.moduleViews
            assertFalse(layout.setVariant(id, "compact_horizontal_three"))
            assertEquals(before, layout.moduleViews)
            for (variant in listOf("compact", "roomy")) {
                assertTrue(layout.setVariant(id, variant))
                assertEquals(expected.getValue(variant), layout.moduleViews.single().size)
                assertTrue(store.saveIfChanged(layout))
                val reopened = store.open(scope, kind, listOf(type)).also { it.resize(801, 601) }
                assertEquals(id, reopened.moduleViews.single().instanceId)
                assertEquals(variant, reopened.moduleViews.single().variantId)
                assertEquals(expected.getValue(variant), reopened.moduleViews.single().size)
                assertTrue(InventorySlotDisplay(reopened.visibleModuleViews).visibleSlotIndices.isEmpty(), "controls create no inventory cells")
            }
        }
    }

    @Test
    fun `visible control selection keeps the same in place target and persists its chosen variant footprint`() {
        for (kind in listOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY)) {
            val store = LayoutStore(root.resolve("management-$kind"))
            val scope = LayoutEnvironment.singleplayer(root.resolve("management-world"))
            val layout = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                .also { it.resize(801, 601) }
            val id = layout.visibleModuleViews.single().instanceId
            val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { store.saveEdit(layout) })
            val buttons = mutableListOf<Button>()
            fun rebuild() {
                buttons.clear()
                panel.rebuild(801, 601, controls = panel.sharedControlsBounds()) { it.also(buttons::add) }
            }
            panel.toggleOpen()
            rebuild()
            assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.settings") })
            panel.toggleOpen()
            openProperties(panel, titleTarget(layout, id))
            rebuild()
            assertEquals(ManagementPage.MAIN, panel.page)
            assertFalse(panel.isOpen)
            assertFalse(panel.inPlaceWidgets.any { it.message == Component.translatable("screen.latticeui.manage.hide") ||
                it.message == Component.translatable("screen.latticeui.manage.remove") })
            val allowed = expected
            val field = panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>().first()
            assertTrue(withNativeWidgetAudio { panel.mouseClicked(field.x + 1.0, field.y + 1.0, 0) })
            assertTrue(panel.mouseReleased(field.x + 1.0, field.y + 1.0, 0))
            repeat(8) { assertTrue(panel.keyPressed(GLFW_KEY_DOWN, 0, 0)) }
            assertEquals(allowed.keys.last(), panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().single { it.candidate }.optionId)
            assertTrue(panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().all { it.optionId in allowed })
            assertTrue(panel.keyPressed(GLFW_KEY_ESCAPE, 0, 0))
            for (variant in allowed.keys.drop(1) + allowed.keys.first()) {
                chooseVariant(panel, variant, allowed.keys.indexOf(variant))
                assertEquals(id, panel.gridReferenceInstanceId)
                assertEquals(allowed.getValue(variant), layout.visibleModuleViews.single().size)
                val reopened = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS)).also { it.resize(801, 601) }
                assertEquals(variant, reopened.visibleModuleViews.single().variantId)
                assertEquals(allowed.getValue(variant), reopened.visibleModuleViews.single().size)
            }
        }
    }

    @Test
    fun `collapsed shared controls retain selected variant geometry without relocating or writing saved layout`() {
        val store = LayoutStore(root.resolve("fallback"))
        val scope = LayoutEnvironment.singleplayer(root.resolve("fallback-world"))
        val layout = store.open(scope, LayoutKind.SHARED_OVERLAY, listOf(ModuleType.INVENTORY_CONTROLS))
            .also { it.resize(175, 145); it.setMode(LayoutMode.EDIT) }
        val id = layout.moduleViews.single().instanceId
        val panel = ManagementPanel(layout, {}, {})
        for (variant in listOf("compact", "roomy")) {
            val size = expected.getValue(variant)
            layout.setProtectedRegions(emptyList())
            if (layout.moduleViews.single().variantId != variant) assertTrue(layout.setVariant(id, variant))
            assertTrue(store.saveIfChanged(layout))
            val saved = layout.savedModules()
            val revision = layout.layoutRevision
            val file = store.path(scope, LayoutKind.SHARED_OVERLAY)
            val bytes = java.nio.file.Files.readAllBytes(file)
            layout.setProtectedRegions(listOf(UiRect(0.0, 0.0, 175.0, 145.0)))
            assertTrue(layout.moduleViews.single().isTemporarilyCollapsed)
            val fallback = panel.sharedControlsBounds()
            assertEquals(UiRect(0.0, 0.0, size.width.toDouble(), size.height.toDouble()), fallback)
            val geometry = ControlModuleGeometry(fallback, ControlModuleLayout.forVariant(variant))
            assertTrue(geometry.visibleButton.right <= fallback.right && geometry.visibleButton.bottom <= fallback.bottom)
            panel.toggleOpen()
            panel.rebuild(175, 145, controls = fallback) { it }
            assertFalse(panel.blocksPointer(fallback.width - 1, fallback.height - 1), "fallback entry is not covered by management")
            assertTrue(panel.blocksPointer(fallback.right + PANEL_GAP + 7, 15.0), "compact panel background remains a stock-input blocker")
            panel.toggleOpen()
            assertEquals(saved, layout.savedModules())
            assertEquals(revision, layout.layoutRevision)
            assertArrayEquals(bytes, java.nio.file.Files.readAllBytes(file))
        }
    }

    @Test
    fun `compact control titles preview and persist a move only after a real drag in either layout`() {
        for ((kind, variant) in compactInputs()) {
            for (far in listOf(false, true)) for (dragEvent in listOf(false, true)) {
                val store = LayoutStore(root.resolve("gesture-$kind-$variant-$far-$dragEvent"))
                val scope = LayoutEnvironment.singleplayer(root.resolve("gesture-world"))
                val layout = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                    .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
                val id = layout.visibleModuleViews.single().instanceId
                assertTrue(layout.setVariant(id, variant))
                layout.setMode(LayoutMode.USE)
                assertTrue(store.saveIfChanged(layout))
                val before = layout.visibleModuleViews.single()
                var saves = 0
                val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { saves++; store.saveEdit(layout) })
                panel.syncGeometry(801, 601)
                val target = titleTarget(layout, id)

                assertTrue(target.press(panel, 0))
                assertEquals(LayoutMode.USE, layout.mode, "a held title does not enter edit before the threshold")
                val endX = target.x + if (far) 18.0 else 1.0
                val endY = target.y + if (far) 9.0 else 1.0
                val moved = far && dragEvent
                if (dragEvent) assertTrue(panel.mouseDragged(endX, endY, 0))
                assertEquals(if (moved) LayoutMode.EDIT else LayoutMode.USE, layout.mode)
                assertEquals(moved, panel.showGrid)
                assertEquals(moved, layout.visibleModuleViews.single().isDragging)
                assertEquals(before.gridOffset, layout.moduleViews.single().gridOffset, "preview must not persist early")
                assertEquals(0, saves)

                assertTrue(panel.mouseReleased(endX, endY, 0, target.title.takeUnless { far }))
                assertEquals(LayoutMode.USE, layout.mode)
                assertFalse(panel.showGrid)
                assertFalse(panel.isOpen, "moving or short-clicking a title does not open management")
                assertNull(panel.inPlacePointerBounds)
                assertEquals(if (moved) 1 else 0, saves)
                val offset = if (moved) GridOffset(before.gridOffset.x + 2, before.gridOffset.y + 1) else before.gridOffset
                assertEquals(offset, layout.moduleViews.single().gridOffset)
                val reopened = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                assertEquals(offset, reopened.moduleViews.single().gridOffset)
                panel.close(); layout.close(); reopened.close()
            }
        }
    }

    @Test
    fun `cancelled compact title drags cannot commit or leak a stale release after escape geometry replacement or close`() {
        for ((kind, variant) in compactInputs()) {
            for (cancel in 0..4) {
                val store = LayoutStore(root.resolve("cancel-$kind-$variant-$cancel"))
                val scope = LayoutEnvironment.singleplayer(root.resolve("cancel-world"))
                val layout = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                    .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
                val id = layout.visibleModuleViews.single().instanceId
                assertTrue(layout.setVariant(id, variant))
                val offset = layout.moduleViews.single().gridOffset
                layout.setMode(LayoutMode.USE)
                val exported = store.exportLayout(layout)
                require(exported is LayoutTransferResult.Exported)
                var saves = 0
                val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { saves++; true })
                panel.syncGeometry(801, 601)
                val target = titleTarget(layout, id)
                val endX = target.x + 18
                val endY = target.y + 9
                assertTrue(target.press(panel, 0))
                assertTrue(panel.mouseDragged(endX, endY, 0))
                assertTrue(panel.showGrid)
                when (cancel) {
                    0 -> assertTrue(panel.handleEscape())
                    1 -> panel.syncGeometry(803, 603)
                    2 -> { assertTrue(layout.setVariant(id, "roomy")); panel.validation() }
                    3 -> {
                        assertTrue(store.importLayout(layout, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
                        panel.validation()
                    }
                    else -> panel.close()
                }
                val before = layout.moduleViews
                val mode = layout.mode
                assertFalse(panel.hasPointerCapture)
                assertFalse(panel.showGrid)
                if (cancel == 4) {
                    assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0))
                    assertFalse(ClientModuleInputRetirement.consumeMouseRelease(0))
                } else {
                    assertTrue(panel.mouseReleased(endX, endY, 0), "cancelled release cannot reach stock")
                    assertFalse(panel.mouseReleased(endX, endY, 0), "a completed release is not fenced again")
                }
                assertEquals(before, layout.moduleViews)
                assertEquals(offset, layout.moduleViews.single().gridOffset)
                assertEquals(mode, layout.mode)
                assertFalse(panel.isOpen)
                assertEquals(0, saves, "retired drag cannot commit")
                panel.close(); layout.close()
            }
        }
    }

    private fun compactInputs() = controlInputs().filter { (_, id) -> id == "compact" }
}

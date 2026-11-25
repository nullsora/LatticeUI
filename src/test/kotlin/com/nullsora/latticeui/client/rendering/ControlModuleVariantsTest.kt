package com.nullsora.latticeui.client.rendering
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.catalog.ControlModuleLayout
import com.nullsora.latticeui.shared.catalog.ControlAction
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

    /** Exercises the shared priority seam used before either host's native Button fallback. */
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
        val actions = mutableListOf<ControlAction>()
        var nativeAttempts = 0
        private val buttons: List<Button>
        init {
            if (variant != layout.moduleViews.single().variantId) assertTrue(layout.setVariant(controlId, variant))
            otherId = requireNotNull(layout.addModule(otherType)).instanceId
            val bounds = requireNotNull(layout.visibleModuleViews.single { it.instanceId == controlId }.displayBounds)
            geometry = ControlModuleGeometry(bounds, ControlModuleLayout.forVariant(variant, kind))
            panel = ManagementPanel(layout, {}, {}).also {
                it.syncGeometry(1001, 801)
                it.rebuild(1001, 801, controls = bounds) { button -> button }
            }
            buttons = geometry.createButtons(editing = true, managementOpen = false, modulesEditable = true, actions::add)
        }
        fun x(action: ControlAction) = geometry.visibleButton(action).left + 4.5
        fun y(action: ControlAction) = geometry.visibleButton(action).top + 4.5
        fun native(action: ControlAction) = buttons[geometry.actions.indexOf(action)]
        fun press(action: ControlAction, button: Int): Boolean {
            val x = x(action); val y = y(action)
            assertEquals(UiSurface.CONTROLS, UiSurfaceOrder.pointerOwner(x, y, panel.surfaceHits + listOf(
                UiSurfaceHit(UiSurface.CONTROLS, geometry.bounds), UiSurfaceHit(UiSurface.MODULE, geometry.bounds))))
            assertTrue(native(action).isMouseOver(geometry.widgetMouseX(x), geometry.widgetMouseY(y)))
            return panel.beginControlPress(geometry, x, y, button) {
                nativeAttempts++
                withNativeWidgetAudio { native(action).mouseClicked(geometry.widgetMouseX(x), geometry.widgetMouseY(y), button) }
            }
        }
        fun selectOther() {
            val other = requireNotNull(layout.visibleModuleViews.single { it.instanceId == otherId }.displayBounds)
            assertTrue(panel.mouseClicked(other.left + 2, other.top + 2, 1))
            assertTrue(panel.mouseReleased(other.left + 2, other.top + 2, 1))
            assertEquals(otherId, panel.gridReferenceInstanceId)
            assertNotNull(panel.inPlacePointerBounds)
        }
        override fun close() { panel.close(); layout.close() }
    }

    @TestFactory fun `control button right priority opens toggles and switches targets only on matching short release`() =
        controlInputs().map { (kind, variant) -> DynamicTest.dynamicTest("$kind $variant") {
            for (action in ControlModuleLayout.forVariant(variant, kind).actions) ControlInputFixture(kind, variant).use { f ->
                val before = f.layout.savedModules()
                val x = f.x(action); val y = f.y(action)
                assertTrue(f.press(action, 1), "right press over $action must precede the native Button fallback")
                assertTrue(f.panel.hasPointerCapture)
                assertNull(f.panel.gridReferenceInstanceId)
                assertNull(f.panel.inPlacePointerBounds)
                assertTrue(f.panel.mouseDragged(x + 18, y + 9, 0), "a different button cannot drag the captured right target")
                assertTrue(f.panel.mouseReleased(x, y, 0), "a different release is consumed without completing the right press")
                assertTrue(f.panel.hasPointerCapture)
                assertNull(f.panel.inPlacePointerBounds)
                assertTrue(f.panel.mouseReleased(x + 1, y + 1, 1))
                assertEquals(f.controlId, f.panel.gridReferenceInstanceId)
                assertNotNull(f.panel.inPlacePointerBounds)
                assertTrue(f.press(action, 1))
                assertTrue(f.panel.mouseDragged(x + 18, y + 9, 1))
                assertTrue(f.panel.mouseReleased(x + 18, y + 9, 1))
                assertNotNull(f.panel.inPlacePointerBounds, "right dragging must not close an already expanded control target")
                assertTrue(f.press(action, 1))
                assertTrue(f.panel.mouseReleased(x, y, 1))
                assertNull(f.panel.inPlacePointerBounds, "the same right short press closes the control properties")
                for (withDragEvent in listOf(false, true)) {
                    assertTrue(f.press(action, 1))
                    if (withDragEvent) assertTrue(f.panel.mouseDragged(x + 18, y + 9, 1))
                    assertTrue(f.panel.mouseReleased(x + 18, y + 9, 1))
                    assertNull(f.panel.inPlacePointerBounds, "crossing the threshold neither opens nor moves a right target")
                }
                f.selectOther()
                assertTrue(f.press(action, 1))
                assertEquals(f.otherId, f.panel.gridReferenceInstanceId, "selection waits for its matching release")
                assertTrue(f.panel.mouseReleased(x, y, 1))
                assertEquals(f.controlId, f.panel.gridReferenceInstanceId)
                assertNotNull(f.panel.inPlacePointerBounds)
                f.selectOther()
                assertTrue(f.press(action, 1))
                assertTrue(f.panel.mouseDragged(x + 18, y + 9, 1))
                assertTrue(f.panel.mouseReleased(x + 18, y + 9, 1))
                assertEquals(f.otherId, f.panel.gridReferenceInstanceId, "right dragging a different control cannot switch the target")
                assertNotNull(f.panel.inPlacePointerBounds)
                assertEquals(before, f.layout.savedModules())
                assertEquals(0, f.nativeAttempts)
                assertTrue(f.actions.isEmpty(), "right input never activates edit, management or vanilla navigation")
                assertEquals(LayoutMode.EDIT, f.layout.mode)
                assertFalse(f.panel.isOpen)
            }
        } }

    @TestFactory fun `right control capture retires its old matching release after cancel mode geometry variant reset or close`() =
        controlInputs().map { (kind, variant) -> DynamicTest.dynamicTest("$kind $variant") {
            for (action in ControlModuleLayout.forVariant(variant, kind).actions) for (cancel in 0..5)
                ControlInputFixture(kind, variant).use { f ->
                    val x = f.x(action); val y = f.y(action)
                    assertTrue(f.press(action, 1))
                    when (cancel) {
                        0 -> f.panel.cancelInput()
                        1 -> f.panel.syncGeometry(1003, 803)
                        2 -> { f.layout.setMode(LayoutMode.USE); f.panel.validation() }
                        3 -> { assertTrue(f.layout.setVariant(f.controlId, if (variant == "standard_horizontal") "standard_vertical" else "standard_horizontal")); f.panel.validation() }
                        4 -> { assertTrue(f.layout.resetToDefaultLayout()); f.panel.validation() }
                        else -> f.panel.close()
                    }
                    assertFalse(f.panel.hasPointerCapture)
                    val before = f.layout.savedModules()
                    assertTrue(f.panel.mouseReleased(x, y, 1), "a retired right release cannot reach the inventory or a stale button")
                    assertFalse(f.panel.mouseReleased(x, y, 1), "only the original release is fenced")
                    assertEquals(before, f.layout.savedModules())
                    assertEquals(0, f.nativeAttempts)
                    assertTrue(f.actions.isEmpty())
                    assertNull(f.panel.inPlacePointerBounds)
                }
        } }

    @Test fun `control priority retains native standard left clicks compact left release and use or middle rejection`() {
        for ((kind, variant) in controlInputs()) for (action in ControlModuleLayout.forVariant(variant, kind).actions)
            ControlInputFixture(kind, variant).use { f ->
                assertFalse(f.press(action, 2))
                f.layout.setMode(LayoutMode.USE); f.panel.validation()
                assertFalse(f.press(action, 1))
                assertFalse(f.press(action, 2))
                assertFalse(f.panel.hasPointerCapture)
                f.layout.setMode(LayoutMode.EDIT); f.panel.validation()
                if (f.geometry.compact) {
                    assertTrue(f.press(action, 0))
                    assertTrue(f.actions.isEmpty())
                    assertTrue(f.panel.mouseReleased(f.x(action), f.y(action), 0))
                    assertEquals(1, f.nativeAttempts)
                } else {
                    assertFalse(f.press(action, 0))
                    assertTrue(withNativeWidgetAudio { f.native(action).mouseClicked(f.geometry.widgetMouseX(f.x(action)), f.geometry.widgetMouseY(f.y(action)), 0) })
                    assertEquals(0, f.nativeAttempts)
                }
                assertEquals(listOf(action), f.actions)
                assertNull(f.panel.gridReferenceInstanceId)
                assertNull(f.panel.inPlacePointerBounds)
            }
    }

    private val expected = linkedMapOf(
        "standard_vertical" to ModuleSize(36, 63),
        "standard_horizontal" to ModuleSize(63, 36),
        "compact_vertical" to ModuleSize(18, 36),
        "compact_horizontal" to ModuleSize(36, 18),
    )
    private val backpackOnly = linkedMapOf(
        "standard_vertical_three" to ModuleSize(36, 90),
        "standard_horizontal_three" to ModuleSize(90, 36),
        "compact_vertical_three" to ModuleSize(18, 54),
        "compact_horizontal_three" to ModuleSize(54, 18),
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

    @Test fun `failed three button variant save rolls back until explicit retry then survives reopening`() {
        val type = ModuleType.INVENTORY_CONTROLS
        val store = LayoutStore(root.resolve("rollback"))
        val scope = LayoutEnvironment.singleplayer(root.resolve("rollback-world"))
        val layout = store.open(scope, LayoutKind.BACKPACK, listOf(type)).also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
        assertTrue(store.saveEdit(layout))
        val panel = ManagementPanel(layout, {}, {}, saveLayoutEdit = { store.saveEdit(layout) })
        val before = layout.visibleModuleViews.single()
        val bounds = requireNotNull(before.displayBounds)
        panel.syncGeometry(801, 601)
        assertTrue(panel.mouseClicked(bounds.left + 2, bounds.top + 2, 0))
        assertTrue(panel.mouseReleased(bounds.left + 2, bounds.top + 2, 0))
        panel.rebuild(801, 601, controls = bounds) { it }
        val file = store.path(scope, LayoutKind.BACKPACK)
        val bytes = Files.readAllBytes(file)
        val lock = file.resolveSibling("${file.fileName}.lock")
        FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel -> channel.lock().use {
            chooseVariant(panel, "standard_vertical_three", 4)
            assertEquals(before, layout.visibleModuleViews.single())
            assertArrayEquals(bytes, Files.readAllBytes(file))
        } }
        panel.validation()
        assertEquals(before, layout.visibleModuleViews.single(), "unlocking must not replay the failed choice")
        assertEquals("standard_vertical", store.open(scope, LayoutKind.BACKPACK, listOf(type)).moduleViews.single().variantId)
        chooseVariant(panel, "standard_vertical_three", 4)
        val reopened = store.open(scope, LayoutKind.BACKPACK, listOf(type)).also { it.resize(801, 601) }
        assertEquals(before.instanceId, reopened.visibleModuleViews.single().instanceId)
        assertEquals("standard_vertical_three", reopened.visibleModuleViews.single().variantId)
        assertEquals(ModuleSize(36, 90), reopened.visibleModuleViews.single().size)
        panel.close(); layout.close(); reopened.close()
    }

    @Test
    fun `creation defaults cannot install backpack only controls into a shared session`() {
        val type = ModuleType.INVENTORY_CONTROLS
        val invalid = ModuleDefaults.author(type, LayoutKind.SHARED_OVERLAY).copy(
            variantId = "compact_horizontal_three", size = ModuleSize(54, 18))
        val defaults = ModuleDefaults(mapOf((type.definition.id to LayoutKind.SHARED_OVERLAY) to invalid))
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY, listOf(type), defaults = defaults).also { it.resize(800, 600) }
        val control = layout.visibleModuleViews.single()
        assertEquals("standard_vertical", control.variantId)
        assertEquals(ModuleSize(36, 63), control.size)
        assertTrue(control.isVisible)
    }

    @Test
    fun `file defaults editor local codec and share import enforce the same context restriction`() {
        val type = ModuleType.INVENTORY_CONTROLS
        val registry = ModuleRegistry.Builder().freeze()
        for ((variant, size) in backpackOnly) {
            val config = root.resolve("config-$variant").also(Files::createDirectories)
            Files.writeString(config.resolve("module-defaults.json"), """{"schema":1,"modules":{"${type.definition.id}":{
                "backpack":{"variant":"$variant"},"shared_overlay":{"variant":"$variant"}}}}""")
            val warnings = mutableListOf<String>()
            val defaultsStore = ModuleDefaultsStore(config, warnings::add)
            val defaults = defaultsStore.load(registry)
            assertEquals(variant, defaults.forModule(type, LayoutKind.BACKPACK).variantId)
            assertEquals(ModuleDefaults.author(type, LayoutKind.SHARED_OVERLAY), defaults.forModule(type, LayoutKind.SHARED_OVERLAY))
            assertEquals(1, warnings.size)
            val editor = defaultsStore.openEditor(registry)
            val draft = editor.entry(type, LayoutKind.SHARED_OVERLAY).apply {
                addProperty("variant", variant)
                add("size", com.google.gson.JsonArray().apply { add(size.width / 9); add(size.height / 9) })
            }
            val configBytes = Files.readAllBytes(config.resolve("module-defaults.json"))
            assertEquals(DefaultsSaveResult.INVALID, editor.save(type, LayoutKind.SHARED_OVERLAY, draft))
            assertArrayEquals(configBytes, Files.readAllBytes(config.resolve("module-defaults.json")))

            val store = LayoutStore(root.resolve("codec-$variant"), defaults = defaults)
            val scope = LayoutEnvironment.singleplayer(root.resolve("codec-world-$variant"))
            val source = store.open(scope, LayoutKind.BACKPACK, listOf(type)).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            assertEquals(variant, source.visibleModuleViews.single().variantId)
            assertTrue(store.saveEdit(source))
            val exported = store.exportLayout(source) as LayoutTransferResult.Exported
            val target = store.open(scope, LayoutKind.SHARED_OVERLAY, listOf(type)).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            assertTrue(store.saveEdit(target))
            val targetBytes = Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY))
            val before = target.moduleViews
            val forged = Files.readString(exported.path).replace("\"backpack\"", "\"shared_overlay\"")
            Files.writeString(exported.path, forged)
            assertEquals(LayoutTransferResult.Failed(LayoutTransferFailure.INVALID_DATA), store.importLayout(target, exported.path.fileName.toString()))
            assertEquals(before, target.moduleViews)
            assertArrayEquals(targetBytes, Files.readAllBytes(store.path(scope, LayoutKind.SHARED_OVERLAY)))
            val forgedScope = LayoutEnvironment.singleplayer(root.resolve("forged-world-$variant"))
            val localFile = store.path(forgedScope, LayoutKind.SHARED_OVERLAY)
            Files.writeString(localFile, forged)
            val reopened = store.open(forgedScope, LayoutKind.SHARED_OVERLAY, listOf(type)).also { it.resize(800, 600) }
            assertEquals(LayoutWarning.CORRUPT_DEFAULTS, store.warning(reopened))
            assertEquals("standard_vertical", reopened.visibleModuleViews.single().variantId)
            assertEquals(forged, Files.readString(localFile), "invalid local data is not silently rewritten")
            source.close(); target.close(); reopened.close()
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
    fun `backpack saves eight control variants while shared accepts only the original four`() {
        val type = ModuleType.INVENTORY_CONTROLS
        assertEquals(expected + backpackOnly, type.variants.associate { it.stableId to it.size })
        assertEquals(ModuleSize(36, 63), type.defaultSize)
        assertEquals("standard_vertical", type.defaultVariantId)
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
            assertEquals("standard_vertical", layout.moduleViews.single().variantId)
            assertFalse(layout.setVariant(id, "standard_horizontal"))
            layout.setMode(LayoutMode.EDIT)
            assertFalse(layout.hideModule(id))
            assertFalse(layout.removeModule(id))
            assertNull(layout.addModule(type), "required controls remain singleton")
            if (kind == LayoutKind.SHARED_OVERLAY) for (variant in backpackOnly.keys) {
                val before = layout.moduleViews
                assertFalse(layout.setVariant(id, variant), "shared layout must reject $variant, not just hide its option")
                assertEquals(before, layout.moduleViews)
            }
            val allowed = if (kind == LayoutKind.BACKPACK) expected + backpackOnly else expected
            for (variant in allowed.keys.drop(1) + allowed.keys.first()) {
                assertTrue(layout.setVariant(id, variant))
                assertEquals(allowed.getValue(variant), layout.moduleViews.single().size)
                assertTrue(store.saveIfChanged(layout))
                val reopened = store.open(scope, kind, listOf(type)).also { it.resize(801, 601) }
                assertEquals(id, reopened.moduleViews.single().instanceId)
                assertEquals(variant, reopened.moduleViews.single().variantId)
                assertEquals(allowed.getValue(variant), reopened.moduleViews.single().size)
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
                .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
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
            val target = requireNotNull(layout.visibleModuleViews.single().displayBounds)
            assertTrue(panel.mouseClicked(target.left + 3, target.top + 3, 0))
            assertTrue(panel.mouseReleased(target.left + 3, target.top + 3, 0))
            rebuild()
            assertEquals(ManagementPage.MAIN, panel.page)
            assertFalse(panel.isOpen)
            assertFalse(panel.inPlaceWidgets.any { it.message == Component.translatable("screen.latticeui.manage.hide") ||
                it.message == Component.translatable("screen.latticeui.manage.remove") })
            val allowed = if (kind == LayoutKind.BACKPACK) expected + backpackOnly else expected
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
        for (variant in listOf("standard_horizontal", "compact_horizontal", "compact_vertical", "standard_vertical")) {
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
            val geometry = ControlModuleGeometry(fallback, ControlModuleLayout.forVariant(variant, kind = LayoutKind.SHARED_OVERLAY))
            assertTrue(geometry.buttons.all { it.width in listOf(18.0, 24.0) && it.right <= fallback.width && it.bottom <= fallback.height })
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
    fun `compact editing buttons distinguish a released click from a real module drag in both layout scopes`() {
        val compact = LayoutKind.entries.flatMap { kind -> ModuleType.INVENTORY_CONTROLS.variantsFor(kind)
            .filter { ControlModuleLayout.forVariant(it.stableId, kind).compact }.map { kind to it.stableId } }
        for ((kind, variant) in compact) {
            for (action in ControlModuleLayout.forVariant(variant, kind).actions) {
                for (drag in listOf(false, true)) for (dragEvent in listOf(false, true)) {
                    val store = LayoutStore(root.resolve("gesture-$kind-$variant-$action-$drag-$dragEvent"))
                    val scope = LayoutEnvironment.singleplayer(root.resolve("gesture-world"))
                    val layout = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                        .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
                    val id = layout.visibleModuleViews.single().instanceId
                    assertTrue(layout.setVariant(id, variant))
                    assertTrue(store.saveIfChanged(layout))
                    val before = layout.visibleModuleViews.single()
                    val panel = ManagementPanel(layout, { store.saveIfChanged(layout) }, {})
                    val geometry = ControlModuleGeometry(requireNotNull(before.displayBounds), ControlModuleLayout.forVariant(variant, kind))
                    val visible = geometry.visibleButton(action)
                    var vanillaOpened = false
                    val buttons = geometry.createButtons(editing = true, managementOpen = false, modulesEditable = true) { activated ->
                        when (activated) {
                            ControlAction.EDIT -> assertTrue(panel.toggleEditMode(true, false))
                            ControlAction.MANAGEMENT -> panel.toggleOpen()
                            ControlAction.VANILLA_INVENTORY -> vanillaOpened = true
                        }
                    }
                    val button = buttons[geometry.actions.indexOf(action)]
                    val x = visible.left + 4.5
                    val y = visible.top + 4.5
                    panel.syncGeometry(801, 601)
                    assertTrue(panel.beginControlPress(geometry, x, y, 0) {
                        assertTrue(button.visible && button.active)
                        assertTrue(withNativeWidgetAudio { button.mouseClicked(geometry.widgetMouseX(x), geometry.widgetMouseY(y), 0) })
                    })
                    assertEquals(LayoutMode.EDIT, layout.mode, "a held button cannot switch tool before drag is known")
                    assertFalse(panel.isOpen)
                    val endX = x + if (drag) 18.0 else 1.0
                    val endY = y + if (drag) 9.0 else 1.0
                    if (dragEvent) assertTrue(panel.mouseDragged(endX, endY, 0))
                    assertEquals(before.gridOffset, layout.moduleViews.single().gridOffset, "preview must not persist early")
                    assertTrue(panel.mouseReleased(endX, endY, 0))
                    if (drag) {
                        assertEquals(LayoutMode.EDIT, layout.mode)
                        assertFalse(panel.isOpen, "dragging the gear must not open management")
                        assertFalse(vanillaOpened, "dragging the third button must not navigate")
                        assertEquals(GridOffset(before.gridOffset.x + 2, before.gridOffset.y + 1), layout.moduleViews.single().gridOffset)
                    } else {
                        assertEquals(before.gridOffset, layout.moduleViews.single().gridOffset)
                        assertEquals(if (action == ControlAction.EDIT) LayoutMode.USE else LayoutMode.EDIT, layout.mode)
                        assertEquals(action == ControlAction.MANAGEMENT, panel.isOpen)
                        assertEquals(action == ControlAction.VANILLA_INVENTORY, vanillaOpened)
                    }
                    val reopened = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                    assertEquals(layout.moduleViews.single().gridOffset, reopened.moduleViews.single().gridOffset)
                }
            }
        }
    }

    @Test
    fun `cancelled compact presses cannot click stale buttons after escape geometry replacement or close`() {
        for (kind in LayoutKind.entries) for (variant in ModuleType.INVENTORY_CONTROLS.variantsFor(kind)
            .filter { ControlModuleLayout.forVariant(it.stableId, kind).compact }) for (action in ControlModuleLayout.forVariant(variant.stableId, kind).actions) {
            for (cancel in 0..4) {
                val store = LayoutStore(root.resolve("cancel-$kind-${variant.stableId}-$action-$cancel"))
                val scope = LayoutEnvironment.singleplayer(root.resolve("cancel-world"))
                val layout = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                    .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
                val id = layout.visibleModuleViews.single().instanceId
                assertTrue(layout.setVariant(id, variant.stableId))
                val exported = store.exportLayout(layout)
                require(exported is LayoutTransferResult.Exported)
                val panel = ManagementPanel(layout, {}, {})
                panel.syncGeometry(801, 601)
                val geometry = ControlModuleGeometry(requireNotNull(layout.visibleModuleViews.single().displayBounds), ControlModuleLayout.forVariant(variant.stableId, kind))
                val visible = geometry.visibleButton(action)
                var activated = false
                val button = geometry.createButtons(editing = true, managementOpen = false, modulesEditable = true) {
                    activated = true
                    when (it) {
                        ControlAction.EDIT -> panel.toggleEditMode(true, false)
                        ControlAction.MANAGEMENT -> panel.toggleOpen()
                        ControlAction.VANILLA_INVENTORY -> Unit
                    }
                }[geometry.actions.indexOf(action)]
                val x = visible.left + 4.5
                val y = visible.top + 4.5
                assertTrue(panel.beginControlPress(geometry, x, y, 0) {
                    withNativeWidgetAudio { button.mouseClicked(geometry.widgetMouseX(x), geometry.widgetMouseY(y), 0) }
                })
                when (cancel) {
                    0 -> assertTrue(panel.handleEscape())
                    1 -> panel.syncGeometry(803, 603)
                    2 -> { assertTrue(layout.setVariant(id, "standard_horizontal")); panel.validation() }
                    3 -> {
                        assertTrue(store.importLayout(layout, exported.path.fileName.toString()) is LayoutTransferResult.Imported)
                        panel.validation()
                    }
                    else -> panel.close()
                }
                val before = layout.moduleViews
                val mode = layout.mode
                assertFalse(panel.hasPointerCapture)
                assertTrue(panel.mouseReleased(x, y, 0), "cancelled matching release cannot reach stock or an old button")
                assertFalse(panel.mouseReleased(x, y, 0), "a completed release is not fenced again")
                assertEquals(before, layout.moduleViews)
                assertEquals(mode, layout.mode)
                assertFalse(panel.isOpen)
                assertFalse(activated, "retired buttons, including navigation, cannot run a stale action")
            }
        }
    }
}

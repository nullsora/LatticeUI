package com.nullsora.latticeui.client.rendering
import com.nullsora.latticeui.client.session.importLayout
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.layout.LayoutTransferResult
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.api.LayoutKind

import com.nullsora.latticeui.client.editing.ManagementPage
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.editing.PANEL_GAP
import com.nullsora.latticeui.client.support.chooseInPlace
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component

class ControlModuleVariantsTest {
    @TempDir lateinit var root: Path
    private val expected = linkedMapOf(
        "standard_vertical" to ModuleSize(36, 63),
        "standard_horizontal" to ModuleSize(63, 36),
        "compact_horizontal" to ModuleSize(36, 18),
        "compact_vertical" to ModuleSize(18, 36),
    )

    @Test
    fun `both layout scopes preserve the required zero-slot control and save all four named variants only in editing`() {
        val type = ModuleType.INVENTORY_CONTROLS
        assertEquals(expected, type.variants.associate { it.stableId to it.size })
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
            for (variant in listOf("standard_horizontal", "compact_horizontal", "compact_vertical", "standard_vertical")) {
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
            for (variant in listOf("standard_horizontal", "compact_horizontal", "compact_vertical", "standard_vertical")) {
                chooseInPlace(panel, Component.translatable("screen.latticeui.manage.controls_variant.$variant"))
                assertEquals(id, panel.gridReferenceInstanceId)
                assertEquals(expected.getValue(variant), layout.visibleModuleViews.single().size)
                val reopened = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS)).also { it.resize(801, 601) }
                assertEquals(variant, reopened.visibleModuleViews.single().variantId)
                assertEquals(expected.getValue(variant), reopened.visibleModuleViews.single().size)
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
            val geometry = ControlModuleGeometry(fallback)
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
        for ((kind, variant) in listOf(LayoutKind.BACKPACK to "compact_horizontal", LayoutKind.SHARED_OVERLAY to "compact_vertical")) {
            for (index in 0..1) {
                for (drag in listOf(false, true)) for (dragEvent in listOf(false, true)) {
                    val store = LayoutStore(root.resolve("gesture-$kind-$variant-$index-$drag-$dragEvent"))
                    val scope = LayoutEnvironment.singleplayer(root.resolve("gesture-world"))
                    val layout = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                        .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
                    val id = layout.visibleModuleViews.single().instanceId
                    assertTrue(layout.setVariant(id, variant))
                    assertTrue(store.saveIfChanged(layout))
                    val before = layout.visibleModuleViews.single()
                    val panel = ManagementPanel(layout, { store.saveIfChanged(layout) }, {})
                    val geometry = ControlModuleGeometry(requireNotNull(before.displayBounds))
                    val visible = geometry.visibleButton(index)
                    val widget = geometry.widgetButton(index)
                    val button = Button.builder(Component.literal(if (index == 0) "E" else "⚙")) {
                        if (index == 0) assertTrue(panel.toggleEditMode(true, false)) else panel.toggleOpen()
                    }.bounds(widget.left.toInt(), widget.top.toInt(), widget.width.toInt(), widget.height.toInt()).build()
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
                        assertEquals(GridOffset(before.gridOffset.x + 2, before.gridOffset.y + 1), layout.moduleViews.single().gridOffset)
                    } else {
                        assertEquals(before.gridOffset, layout.moduleViews.single().gridOffset)
                        assertEquals(if (index == 0) LayoutMode.USE else LayoutMode.EDIT, layout.mode)
                        assertEquals(index == 1, panel.isOpen)
                    }
                    val reopened = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                    assertEquals(layout.moduleViews.single().gridOffset, reopened.moduleViews.single().gridOffset)
                }
            }
        }
    }

    @Test
    fun `cancelled compact presses cannot click stale buttons after escape geometry replacement or close`() {
        for (kind in listOf(LayoutKind.BACKPACK, LayoutKind.SHARED_OVERLAY)) for (index in 0..1) {
            for (cancel in 0..4) {
                val store = LayoutStore(root.resolve("cancel-$kind-$index-$cancel"))
                val scope = LayoutEnvironment.singleplayer(root.resolve("cancel-world"))
                val layout = store.open(scope, kind, listOf(ModuleType.INVENTORY_CONTROLS))
                    .also { it.resize(801, 601); it.setMode(LayoutMode.EDIT) }
                val id = layout.visibleModuleViews.single().instanceId
                assertTrue(layout.setVariant(id, "compact_horizontal"))
                val exported = store.exportLayout(layout)
                require(exported is LayoutTransferResult.Exported)
                val panel = ManagementPanel(layout, {}, {})
                panel.syncGeometry(801, 601)
                val geometry = ControlModuleGeometry(requireNotNull(layout.visibleModuleViews.single().displayBounds))
                val visible = geometry.visibleButton(index)
                val widget = geometry.widgetButton(index)
                val button = Button.builder(Component.literal(if (index == 0) "E" else "⚙")) {
                    if (index == 0) panel.toggleEditMode(true, false) else panel.toggleOpen()
                }.bounds(widget.left.toInt(), widget.top.toInt(), widget.width.toInt(), widget.height.toInt()).build()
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
            }
        }
    }
}

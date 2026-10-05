package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.ModuleType
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.components.Button
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManagementPanelTest {
    @Test
    fun `public management stays reachable when its saved control conflicts with a host without rewriting the control`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        val before = session.moduleViews.single()
        val panel = ManagementPanel(session, {}, {})
        assertEquals(before.displayBounds, panel.sharedControlsBounds())
        session.setProtectedBounds(UiRect(0.0, 0.0, 176.0, 166.0))
        val collapsed = session.moduleViews.single()
        assertTrue(collapsed.isTemporarilyCollapsed)
        assertEquals(UiRect(0.0, 0.0, 36.0, 63.0), panel.sharedControlsBounds())
        panel.toggleOpen()
        val buttons = mutableListOf<Button>()
        panel.rebuild(800, 600, controls = panel.sharedControlsBounds()) { it.also(buttons::add) }
        assertTrue(panel.blocksPointer(100.0, 20.0))
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.reset") })
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.close") })
        assertEquals(before.gridOffset, session.moduleViews.single().gridOffset)
        assertEquals(before.anchor, session.moduleViews.single().anchor)
        session.setProtectedBounds(UiRect(312.0, 217.0, 176.0, 166.0))
        assertEquals(before.displayBounds, panel.sharedControlsBounds())
        assertEquals(before, session.moduleViews.single())
    }

    @Test
    fun `public editing blocks inventory everywhere while use leaves unrelated native GUI and panel blank has one target`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
        val panel = ManagementPanel(session, {}, {})
        assertFalse(panel.blocksInventoryInput(400.0, 300.0))
        panel.toggleOpen()
        panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it }
        assertTrue(panel.blocksInventoryInput(100.0, 15.0)) // opaque panel, including blank header
        assertTrue(panel.capturePointerIfInside(100.0, 15.0, 0))
        assertTrue(panel.hasPointerCapture)
        assertFalse(panel.capturePointerIfInside(400.0, 300.0, 0))
        panel.releasePointerCapture(0)
        assertFalse(panel.blocksInventoryInput(400.0, 300.0))
        assertTrue(panel.toggleEditMode(cursorEmpty = true, nativeGestureActive = false))
        assertTrue(panel.blocksInventoryInput(400.0, 300.0)) // native slots
        assertTrue(panel.blocksInventoryInput(600.0, 200.0)) // native widget/recipe-book
        assertTrue(panel.blocksInventoryInput(799.0, 599.0)) // outside-drop path
        panel.cancelInput()
        assertTrue(panel.blocksInventoryInput(400.0, 300.0))
        panel.toggleEditMode(cursorEmpty = true, nativeGestureActive = false)
        assertFalse(panel.blocksInventoryInput(400.0, 300.0))
    }

    @Test
    fun `public layout edit entry requires empty cursor and a completed native gesture without changing active modules`() {
        val session = LayoutSession(LayoutKind.SHARED_OVERLAY).also {
            it.setProtectedBounds(UiRect(312.0, 217.0, 176.0, 166.0))
            it.resize(800, 600)
        }
        val box = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val before = session.moduleViews
        var nativeInputCleared = 0
        val panel = ManagementPanel(session, {}, { nativeInputCleared++ })
        assertFalse(panel.toggleEditMode(cursorEmpty = false, nativeGestureActive = false))
        assertFalse(panel.toggleEditMode(cursorEmpty = true, nativeGestureActive = true))
        assertEquals(LayoutMode.USE, session.mode)
        assertEquals(before, session.moduleViews)
        assertEquals(0, nativeInputCleared)
        assertTrue(panel.toggleEditMode(cursorEmpty = true, nativeGestureActive = false))
        assertEquals(LayoutMode.EDIT, session.mode)
        assertEquals(box, session.moduleViews.single { it.instanceId == box.instanceId })
        assertTrue(panel.toggleEditMode(cursorEmpty = false, nativeGestureActive = true)) // exit is always safe
        assertEquals(LayoutMode.USE, session.mode)
        assertEquals(before, session.moduleViews)
    }

    @Test
    fun `management keeps module and instance settings without global carried title switches`() {
        val session = LayoutSession(availableTypes = listOf(
            ModuleType.INVENTORY_MAIN, ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER,
        )).also { it.resize(900, 700) }
        val main = session.moduleViews.single()
        val shulker = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        val globalSwitches = listOf(
            "screen.latticeui.shulker.default_title_on", "screen.latticeui.shulker.default_title_off",
            "screen.latticeui.ender.default_title_on", "screen.latticeui.ender.default_title_off",
        ).map { Component.translatable(it) }
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(900, 700, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
            assertFalse(buttons.any { it.message in globalSwitches })
        }
        fun press(key: String) = buttons.single { it.message == Component.translatable(key) }.onPress()
        rebuild()
        assertEquals(1, buttons.count { it.message == Component.translatable("screen.latticeui.manage.settings") })
        assertEquals(2, buttons.count { it.message == Component.translatable("screen.latticeui.carried_container.end") })
        session.setMode(LayoutMode.EDIT)
        rebuild()
        assertTrue(buttons.single { it.message == Component.translatable("screen.latticeui.manage.hide") }.active)
        for ((index, container) in listOf(shulker, ender).withIndex()) {
            val settings = buttons.filter { it.message == Component.translatable("screen.latticeui.manage.settings") }
            assertEquals(3, settings.size)
            settings[index + 1].onPress()
            rebuild()
            press("screen.latticeui.carried_container.untitled")
            assertEquals("untitled", session.moduleViews.single { it.instanceId == container.instanceId }.variantId)
            press("screen.latticeui.manage.back")
            rebuild()
        }
        assertEquals(main, session.moduleViews.single { it.instanceId == main.instanceId })
    }

    @Test
    fun `parallel carried management ends and removes only the selected module while its siblings remain usable`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER))
            .also { it.resize(900, 700) }
        val a = session.activateCarriedContainer(session.planCarriedContainerOpen(true)!!)!!
        val b = session.activateCarriedContainer(session.planCarriedContainerOpen(false)!!)!!
        val ender = session.activateCarriedContainer(session.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
        val actions = mutableListOf<Pair<String, Boolean>>()
        val buttons = mutableListOf<Button>()
        val panel = ManagementPanel(session, {}, {}, endCarriedContainer = { id, remember ->
            actions += id to remember
            session.endCarriedContainer(id, remember)
        })
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(900, 700, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        val ends = buttons.filter { it.message == Component.translatable("screen.latticeui.carried_container.end") }
        assertEquals(3, ends.size)
        ends[1].onPress()
        assertEquals(listOf(b.instanceId to true), actions)
        assertEquals(listOf(a.instanceId, ender.instanceId), session.moduleViews.map { it.instanceId })
        assertEquals(a.displayBounds, session.moduleViews.first().displayBounds)
        assertEquals(ender.displayBounds, session.moduleViews.last().displayBounds)
        assertEquals(1, session.shulkerPositions.size)
        assertEquals(null, session.enderPosition)
        session.setMode(LayoutMode.EDIT)
        rebuild()
        val removes = buttons.filter { it.message == Component.translatable("screen.latticeui.manage.remove") }
        assertEquals(2, removes.size)
        removes[0].onPress()
        assertEquals(listOf(b.instanceId to true, a.instanceId to false), actions)
        assertEquals(listOf(ender.instanceId), session.moduleViews.map { it.instanceId })
        assertEquals(ender.displayBounds, session.moduleViews.single().displayBounds)
        assertEquals(1, session.shulkerPositions.size) // explicit removal does not add A's preference
        assertEquals(null, session.enderPosition)
    }

    @Test
    fun `active carried container ends in use but removal is edit only and discards position`() {
        for (type in listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)) {
        val session = LayoutSession(availableTypes = listOf(type)).also { it.resize(900, 700) }
        val container = session.activateCarriedContainer(session.planCarriedContainerOpen(true, type)!!)!!
        val buttons = mutableListOf<Button>()
        val actions = mutableListOf<Pair<String, Boolean>>()
        val panel = ManagementPanel(session, {}, {}, endCarriedContainer = { id, remember ->
            actions += id to remember
            session.endCarriedContainer(id, remember)
        })
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(900, 700, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        fun press(key: String) = buttons.single { it.message == Component.translatable(key) }.onPress()
        rebuild()
        assertEquals(1, buttons.count { it.message == Component.translatable("screen.latticeui.carried_container.end") })
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.remove") })
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.hide") ||
            it.message == Component.translatable("screen.latticeui.manage.recover") ||
            it.message == Component.translatable("screen.latticeui.manage.settings") })
        session.setMode(LayoutMode.EDIT)
        rebuild()
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.carried_container.end") })
        assertEquals(1, buttons.count { it.message == Component.translatable("screen.latticeui.manage.remove") })
        press("screen.latticeui.manage.settings")
        rebuild()
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.carried_container.untitled") })
        press("screen.latticeui.carried_container.untitled")
        assertEquals("untitled", session.moduleViews.single { it.instanceId == container.instanceId }.variantId)
        press("screen.latticeui.manage.back")
        rebuild()
        press("screen.latticeui.manage.remove")
        assertEquals(listOf(container.instanceId to false), actions)
        assertTrue(session.moduleViews.none { it.type.isCarried })
        assertTrue(session.shulkerPositions.isEmpty())
        assertEquals(null, session.enderPosition)

        session.setMode(LayoutMode.USE)
        val reopened = session.activateCarriedContainer(session.planCarriedContainerOpen(true, type)!!)!!
        rebuild()
        press("screen.latticeui.carried_container.end")
        assertEquals(listOf(container.instanceId to false, reopened.instanceId to true), actions)
        assertTrue(session.moduleViews.none { it.type.isCarried })
        if (type == ModuleType.CARRIED_SHULKER) assertEquals(1, session.shulkerPositions.size)
        else assertTrue(session.enderPosition != null && session.shulkerPositions.isEmpty())
        }
    }
    @Test
    fun `crafting settings offer horizontal and vertical and switch without size controls`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        // Crafting is on the third list page.
        repeat(2) {
            buttons.single { it.message == Component.translatable("screen.latticeui.manage.next") }.onPress()
            rebuild()
        }
        buttons.single { it.message == Component.translatable("screen.latticeui.manage.settings") }.onPress()
        rebuild()
        val crafting = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val variants = crafting.type.variants
        assertEquals(listOf("horizontal", "vertical"), variants.map { it.stableId })
        fun variant(index: Int) = buttons.single { it.message == Component.translatable(variants[index].titleTranslationKey) }
        assertTrue(variants.none { buttons.single { button -> button.message == Component.translatable(it.titleTranslationKey) }.active })
        assertFalse(buttons.any { it.message == Component.literal("+") || it.message == Component.literal("-") })
        session.setMode(LayoutMode.EDIT)
        rebuild()
        assertFalse(variant(0).active)
        assertTrue(variant(1).active)
        variant(1).onPress()
        rebuild()
        assertEquals("vertical", session.moduleViews.single { it.instanceId == crafting.instanceId }.variantId)
        assertFalse(variant(1).active)
        assertTrue(variant(0).active)
    }

    @Test
    fun `crafting variant button rejects a footprint that cannot fit without changing the selection`() {
        val session = LayoutSession(availableTypes = listOf(ModuleType.INVENTORY_CRAFTING))
            .also { it.resize(72, 36); it.setMode(LayoutMode.EDIT) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        buttons.single { it.message == Component.translatable("screen.latticeui.manage.settings") }.onPress()
        rebuild()
        val before = session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING }
        val vertical = buttons.single { it.message == Component.translatable(before.type.variants[1].titleTranslationKey) }
        assertTrue(vertical.active)
        vertical.onPress()
        rebuild()
        assertEquals(before, session.moduleViews.single { it.type == ModuleType.INVENTORY_CRAFTING })
        assertTrue(buttons.single { it.message == vertical.message }.active)
    }
    @Test
    fun `add page lists every optional type once and restores the management page`() {
        val session = LayoutSession().also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        fun button(key: String) = buttons.single { it.message == Component.translatable(key) }
        rebuild()
        assertTrue(button("screen.latticeui.manage.next").active)
        assertFalse(buttons.any { it.message == Component.translatable(ModuleType.INVENTORY_MAIN.addTranslationKey) })
        button("screen.latticeui.manage.next").onPress()
        rebuild()
        assertTrue(button("screen.latticeui.manage.next").active)
        button("screen.latticeui.manage.next").onPress()
        rebuild()
        assertFalse(button("screen.latticeui.manage.next").active)
        button("screen.latticeui.manage.add.open").onPress()
        rebuild()
        assertEquals(6, session.moduleTypes.size)
        for (type in session.moduleTypes) {
            assertFalse(button(type.addTranslationKey).active) // Existing singletons cannot be duplicated.
        }
        assertFalse(buttons.any { it.message == Component.translatable("screen.latticeui.manage.settings") })
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.reset") })
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.close") })
        button("screen.latticeui.manage.back").onPress()
        rebuild()
        assertFalse(button("screen.latticeui.manage.next").active) // List pagination survived navigation.
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.transfer.open") })
        button("screen.latticeui.transfer.open").onPress()
        rebuild()
        assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.transfer.import") })
        button("screen.latticeui.manage.back").onPress()
        rebuild()
        assertFalse(button("screen.latticeui.manage.next").active)

        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        assertTrue(session.removeModule(equipment.instanceId))
        rebuild()
        button("screen.latticeui.manage.add.open").onPress()
        rebuild()
        assertTrue(button(ModuleType.INVENTORY_EQUIPMENT.addTranslationKey).active)
        assertFalse(button(ModuleType.INVENTORY_OFFHAND.addTranslationKey).active)
        button(ModuleType.INVENTORY_EQUIPMENT.addTranslationKey).onPress()
        rebuild()
        assertEquals(1, session.moduleViews.count { it.type == ModuleType.INVENTORY_EQUIPMENT })
        assertFalse(button(ModuleType.INVENTORY_EQUIPMENT.addTranslationKey).active)
    }

    @Test
    fun `add page remains scrollable at narrow sizes while footer and controls stay unobstructed`() {
        val session = LayoutSession().also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(175, 145, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        buttons.single { it.message == Component.translatable("screen.latticeui.manage.add.open") }.onPress()
        val seen = mutableSetOf<Component>()
        repeat(16) {
            rebuild()
            seen += buttons.filter { it.visible }.map { it.message }
            assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.close") })
            assertTrue(buttons.any { it.message == Component.translatable("screen.latticeui.reset") })
            assertTrue(panel.blocksPointer(100.0, 45.0))
            assertFalse(panel.blocksPointer(18.0, 20.0))
            panel.mouseScrolled(100.0, 45.0, -1.0)
        }
        assertTrue(session.moduleTypes.all { Component.translatable(it.addTranslationKey) in seen })
        assertTrue(panel.blocksPointer(100.0, 120.0))
    }

    @Test
    fun `equipment settings expose three explicit choices without size buttons`() {
        val session = LayoutSession().also { it.resize(800, 600) }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        fun variant(key: String) = buttons.single { it.message == Component.translatable(key) }
        // Equipment is on the second management page with the default six modules.
        rebuild()
        buttons.single { it.message == Component.translatable("screen.latticeui.manage.next") }.onPress()
        rebuild()
        buttons.first { it.message == Component.translatable("screen.latticeui.manage.settings") }.onPress()
        rebuild()
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val variants = equipment.type.variants
        assertEquals(3, variants.size)
        assertTrue(variants.none { variant(it.titleTranslationKey).active }) // USE mode.
        assertFalse(buttons.any { it.message == Component.literal("+") || it.message == Component.literal("-") })
        session.setMode(LayoutMode.EDIT)
        rebuild()
        assertFalse(variant(variants[0].titleTranslationKey).active) // Already selected.
        assertTrue(variant(variants[1].titleTranslationKey).active)
        variant(variants[1].titleTranslationKey).onPress()
        rebuild()
        assertEquals(variants[1].stableId, session.moduleViews.single { it.instanceId == equipment.instanceId }.variantId)
        assertFalse(variant(variants[1].titleTranslationKey).active)
        variant(variants[2].titleTranslationKey).onPress()
        rebuild()
        assertEquals(variants[2].stableId, session.moduleViews.single { it.instanceId == equipment.instanceId }.variantId)
        buttons.single { it.message == Component.translatable("screen.latticeui.manage.back") }.onPress()
        rebuild()
        assertTrue(buttons.single { it.message == Component.translatable("screen.latticeui.manage.next") }.active)
    }

    @Test
    fun `equipment variant that cannot fit leaves the old selection intact`() {
        val session = LayoutSession().also { it.resize(70, 70); it.setMode(LayoutMode.EDIT) }
        val equipment = session.moduleViews.single { it.type == ModuleType.INVENTORY_EQUIPMENT }
        val panel = ManagementPanel(session, {}, {})
        val buttons = mutableListOf<Button>()
        panel.toggleOpen()
        fun rebuild() {
            buttons.clear()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it.also(buttons::add) }
        }
        rebuild()
        buttons.single { it.message == Component.translatable("screen.latticeui.manage.next") }.onPress()
        rebuild()
        buttons.first { it.message == Component.translatable("screen.latticeui.manage.settings") }.onPress()
        rebuild()
        val horizontal = buttons.single { it.message == Component.translatable(equipment.type.variants[1].titleTranslationKey) }
        assertTrue(horizontal.active)
        horizontal.onPress()
        rebuild()
        assertEquals(equipment.variantId,
            session.moduleViews.single { it.instanceId == equipment.instanceId }.variantId)
        assertTrue(buttons.single { it.message == Component.translatable(equipment.type.variants[1].titleTranslationKey) }.active)
    }
}

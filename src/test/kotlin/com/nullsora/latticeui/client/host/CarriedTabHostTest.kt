package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.client.rendering.InventorySlotDisplay
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.support.readCompiledClass
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW.*
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.file.Path
import java.util.UUID

/** Shared production host adapter and management/slot display seams, without a window or simulated stock. */
class CarriedTabHostTest {
    @TempDir lateinit var root: Path

    @Test fun `both layouts organize by drag and immediately rebind display and collection only to the selected page`() {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val (box, red, target) = screen.openPair()
            val first = screen.bounds(box)
            val into = screen.bounds(target)
            val controls = screen.host.controls
            assertEquals(listOf(101L, 102L), screen.host.collectionTokens())

            screen.layout.setMode(LayoutMode.EDIT)
            assertTrue(controls.press(first.left + 7, first.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controls.drag(into.left + 7, into.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            assertNotNull(controls.dropPreview)
            assertTrue(controls.release(into.left + 7, into.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            assertEquals(listOf(CarriedPageId(3, 101), red), screen.tabs.groups.single().pages)
            assertEquals(listOf(101L), screen.host.collectionTokens())
            assertEquals(46, screen.host.firstSlots(46).getValue(target))

            screen.layout.setMode(LayoutMode.USE)
            val secondTabX = into.left + 62
            fun switch() {
                assertTrue(controls.press(secondTabX, into.top + 4, GLFW_MOUSE_BUTTON_LEFT))
                assertTrue(controls.release(secondTabX, into.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            }
            screen.busy = true
            switch()
            screen.busy = false
            assertEquals(listOf(101L), screen.host.collectionTokens(), "a busy selection was consumed, not deferred")
            switch()
            val slots = InventorySlotDisplay(screen.layout.visibleModuleViews, screen.host.firstSlots(46))
            assertEquals(listOf(102L), screen.host.collectionTokens())
            assertNull(slots.rect(46))
            assertNotNull(slots.rect(46 + 27 + 26), "all 27 slots of the selected bank are presented")
            assertEquals(2, screen.tabs.accesses.size, "selection itself never revokes either access")

            assertTrue(controls.press(secondTabX, into.top + 4, GLFW_MOUSE_BUTTON_MIDDLE))
            assertTrue(controls.release(secondTabX, into.top + 4, GLFW_MOUSE_BUTTON_MIDDLE))
            assertNull(screen.tabs.page(red))
            assertEquals(listOf(101L), screen.host.collectionTokens())
            assertEquals(into, screen.bounds(target))
        }
    }

    @Test fun `keyboard can open the shulker auxiliary panel from the real property editor after layout sync`() {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val (box) = screen.openPair()
            val bounds = screen.bounds(box)
            screen.layout.setMode(LayoutMode.EDIT)
            assertTrue(screen.panel.mouseClicked(bounds.left + 3, bounds.top + 2, GLFW_MOUSE_BUTTON_RIGHT))
            assertTrue(screen.panel.mouseReleased(bounds.left + 3, bounds.top + 2, GLFW_MOUSE_BUTTON_RIGHT))
            screen.panel.syncGeometry(1200, 800)
            assertTrue(screen.panel.keyPressed(GLFW_KEY_TAB, 0, GLFW_MOD_SHIFT))
            screen.panel.syncGeometry(1200, 800)
            withNativeWidgetAudio { assertTrue(screen.panel.keyPressed(GLFW_KEY_ENTER, 0, 0)) }
            assertNotNull(screen.host.controls.popupBounds, "$kind Organize tabs button must have usable keyboard focus")
            assertTrue(screen.host.controls.narration.isFocused)
            assertTrue(screen.host.controls.keyPressed(GLFW_KEY_ESCAPE, 0, 0))
            assertNull(screen.host.controls.popupBounds)
        }
    }

    @Test fun `actual native hosts use the tested adapter for slots collection and matching release`() {
        val client = "com/nullsora/latticeui/client/"
        val host = "${client}host/CarriedTabHost"
        val controls = "${client}interaction/CarriedTabControls"
        for ((type, release) in listOf("LatticeInventoryScreen" to "preModuleRelease", "SharedOverlayHost" to "mouseReleased")) {
            val screen = readCompiledClass("${client}host/$type")
            val calls = screen.methods.associate { it.name to it.instructions.filterIsInstance<MethodInsnNode>() }
            assertTrue(calls.getValue("refreshDisplay").any { it.owner == host && it.name == "firstSlots" })
            assertTrue(calls.values.flatten().any { it.owner == host && it.name == "collectionTokens" })
            val releaseCalls = calls.filterKeys { it.startsWith(release) }.values.single { calls ->
                calls.any { it.owner == controls && it.name == "release" }
            }
            val tabRelease = releaseCalls.indexOfFirst { it.owner == controls && it.name == "release" }
            val geometry = releaseCalls.indexOfFirst { it.name.startsWith(if (type == "SharedOverlayHost") "synchronizeGeometry" else "syncGeometry") }
            assertTrue(geometry in 0 until tabRelease, "$type must reconcile geometry before consuming a tab release")
            if (type == "LatticeInventoryScreen") {
                val refresh = calls.getValue("refreshDisplay")
                val retire = refresh.indexOfFirst { it.name == "cancelNativeGesture" }
                val discard = refresh.indexOfFirst { it.name == "cancelNativeCallbacks" }
                assertTrue(retire in 0 until discard, "Retire the busy press before discarding its deferred native release")
            } else {
                assertTrue(calls.getValue("carriedTabKeyboardAvailable").any { it.name == "nativeRecipeSearchFocused" })
                assertTrue(calls.getValue("nativeRecipeKeyRoute").any { it.name == "nativeRecipeSearchFocused" })
                val keyRoute = calls.getValue("keyPressedAttached")
                assertTrue(keyRoute.indexOfFirst { it.name == "nativeRecipeSearchFocused" } in
                    0 until keyRoute.indexOfFirst { it.name == "carriedTabKey" })
                assertTrue(calls.getValue("pressCarriedTab").any { it.name == "clearNativeRecipeSearchFocus" })
                assertTrue(calls.getValue("mousePressedAttached").any { it.name == "clearNativeRecipeSearchFocus" })
            }
        }
    }

    private inner class Fixture(kind: LayoutKind) {
        val store = LayoutStore(root)
        val layout = store.open(LayoutEnvironment.multiplayer("${kind.name.lowercase()}.example"), kind, playerId = UUID(0, 26))
            .also { it.resize(1200, 800) }
        val tabs = CarriedContainerTabs(layout)
        val persistence = LayoutPresentationPersistence(layout, { store }, { null }, tabs = tabs)
        var busy = false
        val panel: ManagementPanel = ManagementPanel(layout, {}, {}, inputFont = { null },
            organizeCarriedTabs = { host.controls.openAuxiliary(it) })
        val host: CarriedTabHost = CarriedTabHost(layout, tabs, { persistence },
            viewport = { UiRect(0.0, 0.0, 1200.0, 800.0) },
            enabled = { true }, editing = { panel.modulesEditable },
            busy = { busy || panel.hasPointerCapture || layout.hasInputConsumption },
            inputRevision = { panel.ui.inputRevision }, valid = { true },
            name = { Component.literal("Box from ${it.sourceInventoryIndex}") },
            pointerOwner = ::owner, focus = { it.setFocused(true) },
            close = { tabs.remove(it) }, selected = {}, organized = { assertTrue(it) })

        fun bounds(id: String) = layout.visibleModuleViews.single { it.instanceId == id }.displayBounds!!

        private fun owner(x: Double, y: Double): UiSurface? = UiSurfaceOrder.pointerOwner(x, y,
            layout.visibleModuleViews.mapNotNull { it.displayBounds?.let { bounds -> UiSurfaceHit(UiSurface.MODULE, bounds) } } +
                panel.surfaceHits + listOfNotNull(host.controls.popupBounds?.let { UiSurfaceHit(UiSurface.POPUP, it) }))

        fun openPair(): Triple<String, CarriedPageId, String> {
            fun open(token: Long, bank: Int): String {
                val view = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
                val grant = State(token, token, bank + 9, 0, bankId = bank, epoch = 3)
                assertNotNull(tabs.activate(view.instanceId, grant))
                persistence.recordActivation(view.instanceId, grant.sourceInventoryIndex)
                return view.instanceId
            }
            val first = open(101, 0)
            return Triple(first, CarriedPageId(3, 102), open(102, 1))
        }
    }
}

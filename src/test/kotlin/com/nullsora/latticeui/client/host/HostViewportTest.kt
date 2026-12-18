package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.support.readCompiledClass
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.Slot
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import sun.misc.Unsafe

class HostViewportTest {
    @Test fun `a native page can reveal a widget or activate a slot without resizing but management never forces fallback`() = withNativeWidgetAudio {
        val geometry = ViewportGeometry().also { it.size(320, 240, 240) }
        val body = UiRect(72.0, 28.0, 176.0, 166.0)
        fun button() = Button.builder(Component.empty()) {}.bounds(10, 210, 20, 18).build()
        val management = button()
        val native = button().also { it.visible = false }
        var active = false
        val slot = object : Slot(SimpleContainer(1), 0, 0, 190) {
            override fun isActive() = active
        }
        fun intrudes() = geometry.controlsIntrude(body, listOf(native, management), listOf(slot), listOf(management))
        assertFalse(intrudes())
        native.visible = true
        assertTrue(intrudes())
        native.y = 204
        assertFalse(intrudes(), "a button ending at the reserved edge still fits")
        active = true
        assertTrue(intrudes())
    }

    @Test fun `a detached container with no window or live player is untouched`() = withNativeWidgetAudio {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
        val screen = unsafe.allocateInstance(ContainerScreen::class.java) as ContainerScreen
        var calls = 0
        HostViewport.layout(screen, Minecraft.getInstance(), 320, 240) {
            calls++
            screen.height = it
        }
        assertEquals(1, calls)
        assertEquals(240, HostViewport.fullHeight(screen))
        assertEquals(240, HostViewport.contentHeight(screen))
        assertFalse(HostViewport.fixed(screen))
        assertFalse(HostViewport.update(screen, true, emptyList()))
    }

    @Test fun `fixed reserves one strip and moves the actual native slot origin up nine pixels`() {
        val geometry = ViewportGeometry()
        geometry.size(320, 240, 240)
        val height = geometry.target(false)
        assertEquals(222, height)
        assertTrue(geometry.reserved(height))
        for (imageHeight in listOf(166, 222)) {
            val top = (height - imageHeight) / 2
            assertEquals((240 - imageHeight) / 2 - 9, top)
            geometry.observe(height, listOf(UiRect(72.0, top.toDouble(), 176.0, imageHeight.toDouble())))
            assertFalse(geometry.conflict, "a six-row chest ends exactly at the exclusive strip edge")
        }
        assertEquals(240, geometry.target(true))
        geometry.enabled = false
        assertEquals(240, geometry.target(false))
        assertFalse(geometry.reserved(240))
        geometry.enabled = true
        assertEquals(222, geometry.target(false))
    }

    @Test fun `reused screen and repeated resize with already compressed arguments cannot accumulate deductions`() {
        val returned = ViewportGeometry()
        returned.size(320, 222, 240)
        assertEquals(222, returned.target(false))
        val geometry = ViewportGeometry()
        geometry.size(320, 240, null)
        repeat(5) {
            for (argument in listOf(222, 240)) {
                geometry.size(320, argument, null)
                assertEquals(240, geometry.fullHeight)
                assertEquals(222, geometry.target(false))
                geometry.size(320, argument, 240)
                assertEquals(222, geometry.target(false))
            }
        }
        geometry.size(320, 222, 222)
        assertEquals(204, geometry.target(false), "real window changed to the old content height")
        geometry.size(320, 18, 18)
        assertEquals(18, geometry.target(false))
        assertFalse(geometry.reserved(18))
    }

    @Test fun `native intrusion is sticky through policy changes and returns but a new size retries fixed`() {
        val geometry = ViewportGeometry()
        val overlaps = UiRect(18.0, 200.0, 37.0, 23.0)
        geometry.size(320, 240, 240)
        geometry.observe(240, listOf(overlaps))
        geometry.observe(222, listOf(overlaps.copy(left = 320.0), overlaps.copy(top = 240.0)))
        assertFalse(geometry.conflict)
        geometry.observe(222, listOf(UiRect(72.0, 28.0, 176.0, 166.0), overlaps))
        repeat(4) {
            geometry.size(320, 240, 240)
            geometry.enabled = false
            geometry.observe(240, emptyList())
            geometry.enabled = true
            assertTrue(geometry.conflict)
            assertEquals(240, geometry.target(false))
        }
        geometry.size(321, 240, 240)
        assertEquals(222, geometry.target(false))
        geometry.observe(222, listOf(UiRect(0.0, 9.0, 176.0, 222.0)))
        assertEquals(240, geometry.target(false), "a self-positioned native body cannot be covered")
        geometry.size(321, 260, 260)
        assertEquals(242, geometry.target(false))
    }

    @Test fun `re-enabling cannot recurse from a post callback or alternate heights after discovering a conflict`() {
        val geometry = ViewportGeometry()
        geometry.size(320, 240, 240)
        var height = 240
        val layouts = mutableListOf<Int>()
        geometry.correct(false, { height }) { target ->
            layouts += target
            height = target
            geometry.observe(height, listOf(UiRect(10.0, 220.0, 16.0, 16.0)))
            geometry.correct(false, { height }) { error("recursive native resize") }
        }
        assertEquals(listOf(222, 240), layouts)
        assertFalse(geometry.correcting)
        geometry.correct(false, { height }) { error("repeated correction without an external size change") }
        geometry.size(321, 240, 240)
        geometry.correct(false, { height }) { /* custom resize ignored the requested height */ }
        assertTrue(geometry.conflict)
        assertEquals(240, geometry.target(false))
    }

    @Test fun `native init and resize use the same wrapper before the real geometry writes`() {
        val signature = "(Lnet/minecraft/client/Minecraft;II)V"
        val native = readCompiledClass("net/minecraft/client/gui/screens/Screen")
        val targets = listOf("init$signature", "resize$signature")
        for (target in targets) {
            val method = native.methods.single { it.name + it.desc == target }
            val instructions = method.instructions.toList()
            val height = instructions.indexOfFirst { it is FieldInsnNode && it.name == "height" && it.opcode == Opcodes.PUTFIELD }
            val layout = instructions.indexOfFirst { it is MethodInsnNode && it.name in setOf("init", "repositionElements") }
            assertTrue(height >= 0 && layout > height)
        }
        val mixin = readCompiledClass("com/nullsora/latticeui/mixin/ModuleScreenGeometryMixin")
        val wrapper = mixin.methods.single { it.name == "latticeui\$viewport" }
        val annotation = wrapper.visibleAnnotations.single { it.desc.endsWith("/wrapmethod/WrapMethod;") }
        val settings = annotation.values.chunked(2).associate { it[0] to it[1] }
        assertEquals(targets, settings["method"])
        assertEquals(2, settings["require"])
        assertEquals(2, settings["allow"])
        assertEquals(signature.removeSuffix(")V") + "Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)V", wrapper.desc)
        val viewport = "com/nullsora/latticeui/client/host/HostViewport"
        assertTrue(wrapper.instructions.filterIsInstance<MethodInsnNode>().any { it.owner == viewport && it.name == "layout" })
        val events = readCompiledClass("com/nullsora/latticeui/client/LatticeUIClientEvents")
        assertTrue(events.methods.single { it.name == "sharedInitialized" }.instructions.filterIsInstance<MethodInsnNode>()
            .any { it.owner == viewport && it.name == "initialized" })
    }

    @Test fun `fast validation keeps absolute relative and region count limits`() {
        val body = UiRect(-900_000.0, 0.0, 176.0, 166.0)
        fun supported(count: Int, left: Double) = NativeProtectionRegions.supportedSharedOverlayGeometry(body,
            (0 until count).associate { "recipe_tabs:$it" to UiRect(left, 1.0, 25.0, 25.0) })
        assertTrue(supported(127, 100_000.0))
        assertFalse(supported(128, 100_000.0))
        assertFalse(supported(1, 100_001.0))
        assertFalse(supported(1, -1_000_001.0))
    }
}

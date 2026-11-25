package com.nullsora.latticeui.client.support

import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.editing.InPlaceDropdown
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundManager
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.server.Bootstrap
import net.neoforged.fml.loading.LoadingModList
import org.junit.jupiter.api.Assertions.assertTrue
import sun.misc.Unsafe

/** Opens and selects the actual dropdown through its visible pointer path. */
internal fun chooseInPlace(panel: ManagementPanel, option: Component, field: Int = 0) {
    fun click(widget: AbstractWidget) {
        assertTrue(widget.visible && widget.active, "choice must be visible: ${widget.message}")
        assertTrue(withNativeWidgetAudio { panel.mouseClicked(widget.x + 1.0, widget.y + 1.0, 0) })
        assertTrue(panel.mouseReleased(widget.x + 1.0, widget.y + 1.0, 0))
    }
    click(panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Field>()[field])
    click(panel.inPlaceWidgets.filterIsInstance<InPlaceDropdown.Item>().single { matchesInPlaceOption(it.message, option) })
}

/** Match the semantic choice name inside a composed size label. */
internal fun matchesInPlaceOption(message: Component, name: Component): Boolean =
    message.contents == name.contents || message.siblings.any { matchesInPlaceOption(it, name) } ||
        (message.contents as? TranslatableContents)?.args?.filterIsInstance<Component>()?.any { matchesInPlaceOption(it, name) } == true

internal fun nativeTestFont(): net.minecraft.client.gui.Font {
    val fontSet = net.minecraft.client.gui.font.FontSet(
        net.minecraft.client.renderer.texture.TextureManager(net.minecraft.server.packs.resources.ResourceManager.Empty.INSTANCE),
        net.minecraft.resources.ResourceLocation.withDefaultNamespace("default"))
    return net.minecraft.client.gui.Font({ fontSet }, false)
}

/** Replace only the audio system boundary. Dispatch uses the actual Button.mouseClicked implementation. */
internal fun <T> withNativeWidgetAudio(action: () -> T): T = NativeWidgetAudio.run(action)

private object NativeWidgetAudio {
    private class SilentSoundManager : SoundManager(null) {
        override fun play(sound: SoundInstance) = Unit
    }
    private val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
    private val instance = Minecraft::class.java.getDeclaredField("instance").also { it.isAccessible = true }
    private val client = kotlin.run {
        if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        // Neither Minecraft nor SoundManager constructors run: no window, GPU, sound engine or inventory.
        val value = unsafe.allocateInstance(Minecraft::class.java)
        val sound = unsafe.allocateInstance(SilentSoundManager::class.java)
        Minecraft::class.java.getDeclaredField("soundManager").also { it.isAccessible = true }.set(value, sound)
        value
    }

    fun <T> run(action: () -> T): T = synchronized(this) {
        val previous = instance.get(null)
        instance.set(null, client)
        try { action() } finally { instance.set(null, previous) }
    }
}

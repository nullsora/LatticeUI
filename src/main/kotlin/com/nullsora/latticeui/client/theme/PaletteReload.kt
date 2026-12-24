package com.nullsora.latticeui.client.theme

import com.mojang.logging.LogUtils
import com.nullsora.latticeui.LatticeUI
import net.minecraft.client.Minecraft
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.SimplePreparableReloadListener
import net.minecraft.util.profiling.ProfilerFiller
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent

@EventBusSubscriber(modid = LatticeUI.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object PaletteReload {
    @SubscribeEvent
    fun register(event: RegisterClientReloadListenersEvent) {
        event.registerReloadListener(Listener())
    }

    private class Listener : SimplePreparableReloadListener<Map<String, NamedPalette>>() {
        override fun prepare(manager: ResourceManager, profiler: ProfilerFiller): Map<String, NamedPalette> = buildMap {
            val resources = manager.listResources("latticeui/palettes") { it.path.endsWith(".json") }
            for ((id, resource) in resources.toSortedMap()) {
                try {
                    put(id.toString(), resource.open().use(PaletteJson::read))
                } catch (failure: Exception) {
                    LogUtils.getLogger().warn("Skipping invalid UI palette {}: {}", id, failure.message)
                }
            }
        }

        override fun apply(packs: Map<String, NamedPalette>, manager: ResourceManager, profiler: ProfilerFiller) {
            val directory = Minecraft.getInstance().gameDirectory.toPath().resolve("config/latticeui")
            UiColors.library.reload(PaletteStore(directory), packs)
        }
    }
}

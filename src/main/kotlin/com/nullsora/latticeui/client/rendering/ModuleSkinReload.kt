package com.nullsora.latticeui.client.rendering

import com.mojang.logging.LogUtils
import com.nullsora.latticeui.LatticeUI
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.SimplePreparableReloadListener
import net.minecraft.util.profiling.ProfilerFiller
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent

/** Client-filtered registration; parsing occurs during resource preparation, never render/resize. */
@EventBusSubscriber(modid = LatticeUI.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object ModuleSkinReload {
    private val logger = LogUtils.getLogger()
    private fun warn(id: ResourceLocation, reason: String) { logger.warn("Module skin {}: {}", id, reason) }

    @SubscribeEvent
    fun register(event: RegisterClientReloadListenersEvent) { event.registerReloadListener(Listener()) }

    internal class Listener : SimplePreparableReloadListener<Map<ResourceLocation, ModuleSkin>>() {
        override fun prepare(manager: ResourceManager, profiler: ProfilerFiller): Map<ResourceLocation, ModuleSkin> =
            ModuleSkinResources.load(manager, ::warn)
        override fun apply(skins: Map<ResourceLocation, ModuleSkin>, manager: ResourceManager, profiler: ProfilerFiller) {
            ModuleAppearances.replace(skins, ::warn)
        }
    }
}

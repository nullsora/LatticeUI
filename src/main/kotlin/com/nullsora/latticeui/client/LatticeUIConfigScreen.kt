package com.nullsora.latticeui.client

import com.nullsora.latticeui.LatticeUI
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.ModList
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent
import net.neoforged.neoforge.client.gui.ConfigurationScreen
import net.neoforged.neoforge.client.gui.IConfigScreenFactory

/** Keeps native config navigation and editing restrictions on the client-only loading path. */
@EventBusSubscriber(modid = LatticeUI.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object LatticeUIConfigScreen {
    @JvmStatic
    @SubscribeEvent
    fun clientSetup(event: FMLClientSetupEvent) {
        ModList.get().getModContainerById(LatticeUI.MODID).orElseThrow()
            .registerExtensionPoint(IConfigScreenFactory::class.java,
                IConfigScreenFactory { container, parent -> ConfigurationScreen(container, parent) })
    }
}

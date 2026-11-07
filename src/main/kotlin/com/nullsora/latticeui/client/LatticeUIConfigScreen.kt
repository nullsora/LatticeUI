package com.nullsora.latticeui.client

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.client.config.ModuleDefaultsScreen
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.Tooltip
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.ModList
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.fml.config.ModConfig
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent
import net.neoforged.neoforge.client.gui.ConfigurationScreen
import net.neoforged.neoforge.client.gui.ConfigurationScreen.ConfigurationSectionScreen
import net.neoforged.neoforge.client.gui.ConfigurationScreen.ConfigurationSectionScreen.Element
import net.neoforged.neoforge.client.gui.IConfigScreenFactory

/** Keeps native config navigation and editing restrictions on the client-only loading path. */
@EventBusSubscriber(modid = LatticeUI.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object LatticeUIConfigScreen {
    @SubscribeEvent
    fun clientSetup(event: FMLClientSetupEvent) {
        ModList.get().getModContainerById(LatticeUI.MODID).orElseThrow()
            .registerExtensionPoint(IConfigScreenFactory::class.java,
                IConfigScreenFactory { container, parent ->
                    ConfigurationScreen(container, parent) { screen, type, config, title ->
                        createSection(screen, type, config, title)
                    }
                })
    }

    private fun createSection(parent: ConfigurationScreen, type: ModConfig.Type, config: ModConfig, title: Component): Screen =
        if (type == ModConfig.Type.CLIENT) ClientSection(parent, type, config, title)
        else ConfigurationSectionScreen(parent, type, config, title)

    /** Only CLIENT gains a synthetic entry; native SERVER availability/online/LAN guards stay intact. */
    private class ClientSection(parent: Screen, type: ModConfig.Type, config: ModConfig, title: Component) :
        ConfigurationSectionScreen(parent, type, config, title) {
        override fun createSyntheticValues(): Collection<Element> {
            val title = Component.translatable("latticeui.configuration.defaults.title")
            val hint = Component.translatable("latticeui.configuration.defaults.restart")
            val button = Button.builder(Component.translatable("latticeui.configuration.defaults.edit")) {
                minecraft!!.setScreen(ModuleDefaultsScreen(this))
            }.tooltip(Tooltip.create(hint)).build()
            return super.createSyntheticValues() + Element(title, hint, button, false)
        }
    }
}

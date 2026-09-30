package com.nullsora.latticeui;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import com.nullsora.latticeui.server.CarriedContainerConfig;
import com.nullsora.latticeui.server.CarriedContainerPackets;
import com.nullsora.latticeui.client.CarriedContainerClientConfig;

@Mod(LatticeUI.MODID)
public class LatticeUI {
    public static final String MODID = "latticeui";
    public static final Logger LOGGER = LogUtils.getLogger();

    public LatticeUI(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.SERVER, CarriedContainerConfig.SPEC);
        modContainer.registerConfig(ModConfig.Type.CLIENT, CarriedContainerClientConfig.SPEC);
        modEventBus.addListener(CarriedContainerPackets::register);
    }
}

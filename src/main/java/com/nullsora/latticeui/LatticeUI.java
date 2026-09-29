package com.nullsora.latticeui;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import com.nullsora.latticeui.server.ShulkerConfig;
import com.nullsora.latticeui.server.ShulkerPackets;
import com.nullsora.latticeui.client.ShulkerClientConfig;

@Mod(LatticeUI.MODID)
public class LatticeUI {
    public static final String MODID = "latticeui";
    public static final Logger LOGGER = LogUtils.getLogger();

    public LatticeUI(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.SERVER, ShulkerConfig.SPEC);
        modContainer.registerConfig(ModConfig.Type.CLIENT, ShulkerClientConfig.SPEC);
        modEventBus.addListener(ShulkerPackets::register);
    }
}

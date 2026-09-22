package com.nullsora.latticeui;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.ModContainer;

@Mod(LatticeUI.MODID)
public class LatticeUI {
    public static final String MODID = "latticeui";
    public static final Logger LOGGER = LogUtils.getLogger();

    public LatticeUI(IEventBus modEventBus, ModContainer modContainer) {
    }
}

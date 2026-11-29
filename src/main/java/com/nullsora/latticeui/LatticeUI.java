package com.nullsora.latticeui;


import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import com.nullsora.latticeui.server.CarriedContainerConfig;
import com.nullsora.latticeui.server.transport.ServerPayloads;
import com.nullsora.latticeui.network.PayloadRegistration;
import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.nativeinventory.MinecraftInventory;
import com.nullsora.latticeui.server.recipe.InventoryRecipeFill;
import com.nullsora.latticeui.client.LatticeUIClientConfig;

@Mod(LatticeUI.MODID)
public class LatticeUI {
    public static final String MODID = "latticeui";
    public static final Logger LOGGER = LogUtils.getLogger();

    public LatticeUI(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.SERVER, CarriedContainerConfig.SPEC);
        modContainer.registerConfig(ModConfig.Type.CLIENT, LatticeUIClientConfig.SPEC, "latticeui-client.toml");
        modEventBus.addListener(LatticeUIClientConfig::loaded);
        CarriedContainerAccess.installNativeInventory(MinecraftInventory.INSTANCE);
        InventoryRecipeFill.install();
        ServerPayloads.install();
        modEventBus.addListener(PayloadRegistration::register);
    }
}

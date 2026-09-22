package com.nullsora.latticeui.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.nullsora.latticeui.LatticeUI;
import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;

@EventBusSubscriber(modid = LatticeUI.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class LatticeUIKeyMappings {
    public static final KeyMapping OPEN_SCREEN = new KeyMapping(
        "key.latticeui.open_screen",
        KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYSYM,
        InputConstants.KEY_K,
        "key.categories.latticeui"
    );

    private LatticeUIKeyMappings() {
    }

    @SubscribeEvent
    public static void registerKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(OPEN_SCREEN);
    }
}

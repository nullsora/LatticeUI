package com.nullsora.latticeui.client;

import com.nullsora.latticeui.LatticeUI;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

@EventBusSubscriber(modid = LatticeUI.MODID, value = Dist.CLIENT)
public final class LatticeUIClientEvents {
    private LatticeUIClientEvents() {
    }

    @SubscribeEvent
    public static void loggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
        ClientTransferLayoutScope.loggedIn(event.getConnection());
    }

    @SubscribeEvent
    public static void loggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientTransferLayoutScope.loggedOut(event.getConnection());
    }

    @SubscribeEvent
    public static void opening(ScreenEvent.Opening event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (event.getNewScreen() != null && event.getNewScreen().getClass() == InventoryScreen.class
            && minecraft.player != null && minecraft.gameMode != null
            && !minecraft.gameMode.hasInfiniteItems()
            && minecraft.player.containerMenu == minecraft.player.inventoryMenu
            && !(event.getCurrentScreen() instanceof LatticeInventoryScreen)) {
            event.setNewScreen(new LatticeInventoryScreen(minecraft.player));
        }
    }

    @SubscribeEvent
    public static void openScreen(ClientTickEvent.Post event) {
        boolean requested = false;
        while (LatticeUIKeyMappings.OPEN_SCREEN.consumeClick()) {
            requested = true;
        }

        if (!requested) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null && minecraft.level != null && minecraft.screen == null) {
            minecraft.setScreen(new LatticeUIScreen());
        }
    }
}

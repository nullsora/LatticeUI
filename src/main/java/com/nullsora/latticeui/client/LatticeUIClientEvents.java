package com.nullsora.latticeui.client;

import com.nullsora.latticeui.LatticeUI;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

@EventBusSubscriber(modid = LatticeUI.MODID, value = Dist.CLIENT)
public final class LatticeUIClientEvents {
    private LatticeUIClientEvents() {
    }

    @SubscribeEvent
    public static void loggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
        ClientTransferLayoutScope.loggedIn(event.getConnection());
        CarriedContainerClientState.resetForLifecycle();
    }

    @SubscribeEvent
    public static void loggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientTransferLayoutScope.loggedOut(event.getConnection());
        CarriedContainerClientState.resetForLifecycle();
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        CarriedContainerClientState.checkLifecycle();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = false)
    public static void deathScreenOpening(ScreenEvent.Opening event) {
        // CombatKill can open DeathScreen before Health(0). Opening still has the old host
        // installed, before removed(); a canceled/replaced opening must not mark ordinary closes.
        if (event.getNewScreen() instanceof DeathScreen
            && event.getCurrentScreen() instanceof LatticeInventoryScreen) {
            CarriedContainerClientState.resetForLifecycle();
        }
    }

    @SubscribeEvent
    public static void opening(ScreenEvent.Opening event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (event.getNewScreen() != null && event.getNewScreen().getClass() == InventoryScreen.class
            && minecraft.player != null && minecraft.gameMode != null
            && !minecraft.gameMode.hasInfiniteItems()
            && (minecraft.player.containerMenu == minecraft.player.inventoryMenu
                || (event.getCurrentScreen() instanceof CreativeModeInventoryScreen
                    && minecraft.player.containerMenu instanceof CreativeModeInventoryScreen.ItemPickerMenu))
            && !(event.getCurrentScreen() instanceof LatticeInventoryScreen)) {
            event.setNewScreen(new LatticeInventoryScreen(minecraft.player));
        }
    }
}

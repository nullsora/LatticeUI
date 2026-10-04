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
import net.neoforged.neoforge.client.event.ContainerScreenEvent;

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
            && (event.getCurrentScreen() instanceof LatticeInventoryScreen
                || event.getCurrentScreen() != null && ChestCarriedContainerOverlay.find(event.getCurrentScreen()) != null)) {
            CarriedContainerClientState.resetForLifecycle();
        }
    }

    @SubscribeEvent
    public static void chestInitialized(ScreenEvent.Init.Post event) {
        ChestCarriedContainerOverlay.initialized(event.getScreen());
    }

    @SubscribeEvent
    public static void chestBackground(ContainerScreenEvent.Render.Background event) {
        var overlay = ChestCarriedContainerOverlay.find(event.getContainerScreen());
        if (overlay != null) overlay.renderBackground(event.getGuiGraphics());
    }

    @SubscribeEvent
    public static void chestPostRender(ScreenEvent.Render.Post event) {
        var overlay = ChestCarriedContainerOverlay.find(event.getScreen());
        if (overlay != null) overlay.renderPost(event.getGuiGraphics(), event.getMouseX(), event.getMouseY());
    }

    @SubscribeEvent
    public static void chestKey(ScreenEvent.KeyPressed.Pre event) {
        var overlay = ChestCarriedContainerOverlay.find(event.getScreen());
        if (overlay != null && overlay.keyPressed(event.getKeyCode(), event.getScanCode())) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void chestPress(ScreenEvent.MouseButtonPressed.Pre event) {
        var overlay = ChestCarriedContainerOverlay.find(event.getScreen());
        if (overlay != null && overlay.inputBlocked()) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void chestRelease(ScreenEvent.MouseButtonReleased.Pre event) {
        var overlay = ChestCarriedContainerOverlay.find(event.getScreen());
        if (overlay != null && overlay.inputBlocked()) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void chestDrag(ScreenEvent.MouseDragged.Pre event) {
        var overlay = ChestCarriedContainerOverlay.find(event.getScreen());
        if (overlay != null && overlay.inputBlocked()) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void chestScroll(ScreenEvent.MouseScrolled.Pre event) {
        var overlay = ChestCarriedContainerOverlay.find(event.getScreen());
        if (overlay != null && overlay.inputBlocked()) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void chestKeyRelease(ScreenEvent.KeyReleased.Pre event) {
        var overlay = ChestCarriedContainerOverlay.find(event.getScreen());
        if (overlay != null && overlay.inputBlocked()) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void chestCharacter(ScreenEvent.CharacterTyped.Pre event) {
        var overlay = ChestCarriedContainerOverlay.find(event.getScreen());
        if (overlay != null && overlay.inputBlocked()) event.setCanceled(true);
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

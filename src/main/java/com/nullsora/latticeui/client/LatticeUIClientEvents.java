package com.nullsora.latticeui.client;

import com.nullsora.latticeui.client.carried.CarriedContainerClientState;
import com.nullsora.latticeui.client.host.LatticeInventoryScreen;
import com.nullsora.latticeui.client.host.SharedOverlayHost;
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
        CarriedContainerClientState.connectionOpened(event.getConnection());
    }

    @SubscribeEvent
    public static void loggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientTransferLayoutScope.loggedOut(event.getConnection());
        CarriedContainerClientState.connectionClosed(event.getConnection());
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        CarriedContainerClientState.checkLifecycle();
        SharedOverlayHost.tick();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = false)
    public static void deathScreenOpening(ScreenEvent.Opening event) {
        // CombatKill can open DeathScreen before Health(0). Opening still has the old host
        // installed, before removed(); a canceled/replaced opening must not mark ordinary closes.
        if (event.getNewScreen() instanceof DeathScreen
            && (event.getCurrentScreen() instanceof LatticeInventoryScreen
                 || event.getCurrentScreen() != null && SharedOverlayHost.find(event.getCurrentScreen()) != null)) {
            CarriedContainerClientState.resetForLifecycle();
        }
    }

    @SubscribeEvent
    public static void sharedInitialized(ScreenEvent.Init.Post event) {
        SharedOverlayHost.initialized(event.getScreen());
    }

    @SubscribeEvent
    public static void sharedBackground(ContainerScreenEvent.Render.Background event) {
        var overlay = SharedOverlayHost.find(event.getContainerScreen());
        if (overlay != null) overlay.renderBackground(event.getGuiGraphics());
    }

    @SubscribeEvent
    public static void sharedForeground(ContainerScreenEvent.Render.Foreground event) {
        var overlay = SharedOverlayHost.find(event.getContainerScreen());
        if (overlay != null) overlay.renderForeground(event.getGuiGraphics(), event.getMouseX(), event.getMouseY());
    }

    // ClientHooks still posts Render.Post when Pre is canceled. Always revoke the last
    // frame's stock hit authority before deciding whether this frame has a native surface.
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void sharedPreRender(ScreenEvent.Render.Pre event) {
        if (event.getScreen() instanceof LatticeInventoryScreen inventory) inventory.beginScreenFrame();
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null) overlay.beginScreenFrame(event.getPartialTick());
    }

    @SubscribeEvent
    public static void sharedPostRender(ScreenEvent.Render.Post event) {
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null) overlay.renderPost(event.getGuiGraphics(), event.getMouseX(), event.getMouseY());
    }

    // ClientHooks posts Post after Screen.renderWithTooltip, even on a canceled Pre. Only
    // a proven native/recipe frame claims this last channel; unknown cursors stay native.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void finalUiCursor(ScreenEvent.Render.Post event) {
        if (event.getScreen() instanceof LatticeInventoryScreen inventory)
            inventory.finishUiFrame(event.getGuiGraphics(), event.getMouseX(), event.getMouseY());
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null) overlay.finishUiFrame(event.getGuiGraphics(), event.getMouseX(), event.getMouseY());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedKey(ScreenEvent.KeyPressed.Pre event) {
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.keyPressed(event.getKeyCode(), event.getScanCode(), event.getModifiers())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedPress(ScreenEvent.MouseButtonPressed.Pre event) {
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.mousePressed(event.getMouseX(), event.getMouseY(), event.getButton())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedRelease(ScreenEvent.MouseButtonReleased.Pre event) {
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.mouseReleased(event.getMouseX(), event.getMouseY(), event.getButton())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedDrag(ScreenEvent.MouseDragged.Pre event) {
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.mouseDragged(event.getMouseX(), event.getMouseY(), event.getMouseButton())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedScroll(ScreenEvent.MouseScrolled.Pre event) {
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.mouseScrolled(event.getMouseX(), event.getMouseY(), event.getScrollDeltaY())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedKeyRelease(ScreenEvent.KeyReleased.Pre event) {
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.auxiliaryInputBlocked()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedCharacter(ScreenEvent.CharacterTyped.Pre event) {
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.charTyped(event.getCodePoint(), event.getModifiers())) event.setCanceled(true);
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

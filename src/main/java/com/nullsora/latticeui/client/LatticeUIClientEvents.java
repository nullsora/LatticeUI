package com.nullsora.latticeui.client;

import com.nullsora.latticeui.api.client.recipe.RecipeFillOverlay;
import com.nullsora.latticeui.client.host.NativeUiDiagnostics;
import com.nullsora.latticeui.client.host.HostViewport;
import com.nullsora.latticeui.client.session.scope.ClientTransferLayoutScope;
import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState;
import com.nullsora.latticeui.client.host.LatticeInventoryScreen;
import com.nullsora.latticeui.client.host.SharedOverlayHost;
import com.nullsora.latticeui.client.session.NativeScreenLifecycle;
import com.nullsora.latticeui.client.session.VanillaInventoryNavigation;
import com.nullsora.latticeui.client.diagnostics.UiPerformanceRecording;
import com.nullsora.latticeui.client.extensions.ClientModuleDispatcher;
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement;
import com.nullsora.latticeui.LatticeUI;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.RenderTooltipEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ContainerScreenEvent;
import org.lwjgl.glfw.GLFW;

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
        UiPerformanceRecording.reset();
        ClientTransferLayoutScope.loggedOut(event.getConnection());
        CarriedContainerClientState.connectionClosed(event.getConnection());
        NativeScreenLifecycle.invalidateAll();
        ClientModuleInputRetirement.clear();
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        UiPerformanceRecording.tick();
        NativeScreenLifecycle.tick();
        CarriedContainerClientState.checkLifecycle();
        SharedOverlayHost.tick();
        HostViewport.checkOwner();
        ClientModuleDispatcher.tick();
        RecipeFillOverlay.tick();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void measurementInitPre(ScreenEvent.Init.Pre event) {
        UiPerformanceRecording.initPre(event.getScreen());
    }

    @SubscribeEvent
    public static void sharedInitialized(ScreenEvent.Init.Post event) {
        HostViewport.initialized(event.getScreen());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void measurementInitPost(ScreenEvent.Init.Post event) {
        NativeUiDiagnostics.initPost(event.getScreen());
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

    // A floating bar does not change published exclusions. Guard direct third-party tooltips
    // as well as the host's deferred slot/hover queue while the pointer belongs to the bar.
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void taskbarTooltip(RenderTooltipEvent.Pre event) {
        var screen = Minecraft.getInstance().screen;
        if (screen == null || RecipeFillOverlay.blocks(screen)) return;
        if (screen instanceof LatticeInventoryScreen inventory) {
            if (inventory.taskbarBlocksTooltip()) event.setCanceled(true);
        } else {
            var overlay = SharedOverlayHost.find(screen);
            if (overlay != null && overlay.taskbarBlocksTooltip()) event.setCanceled(true);
        }
    }

    // ClientHooks posts Post after Screen.renderWithTooltip, even on a canceled Pre. Only
    // a proven native/recipe frame claims this last channel; unknown cursors stay native.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void finalUiCursor(ScreenEvent.Render.Post event) {
        if (event.getScreen() instanceof LatticeInventoryScreen inventory)
            inventory.finishUiFrame(event.getGuiGraphics(), event.getMouseX(), event.getMouseY());
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null) overlay.finishUiFrame(event.getGuiGraphics(), event.getMouseX(), event.getMouseY());
        RecipeFillOverlay.render(event.getScreen(), event.getGuiGraphics(), event.getMouseX(), event.getMouseY());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedKey(ScreenEvent.KeyPressed.Pre event) {
        NativeScreenLifecycle.observeKeyPress(event.getScreen(), event.getKeyCode(), event.getScanCode());
        if (RecipeFillOverlay.key(event.getScreen(), event.getKeyCode())) {
            ClientModuleInputRetirement.INSTANCE.retireKey(event.getKeyCode(), event.getScanCode()); event.setCanceled(true); return;
        }
        if (NativeScreenLifecycle.blockedKey(event.getScreen(), event.getKeyCode(), event.getScanCode())) {
            ClientModuleInputRetirement.INSTANCE.retireKey(event.getKeyCode(), event.getScanCode()); event.setCanceled(true); return;
        }
        if (ClientModuleInputRetirement.isRetiredKey(event.getKeyCode(), event.getScanCode())) {
            event.setCanceled(true); return;
        }
        // F8 belongs to the host recorder, including while a module text editor has focus.
        if (event.getKeyCode() == GLFW.GLFW_KEY_F8 && UiPerformanceRecording.enabled()) {
            if (event.getScreen() instanceof LatticeInventoryScreen measuredInventory
                && measuredInventory.performanceKey(event.getKeyCode())) { event.setCanceled(true); return; }
            var measuredOverlay = SharedOverlayHost.find(event.getScreen());
            if (measuredOverlay != null && measuredOverlay.performanceKey(event.getKeyCode())) { event.setCanceled(true); return; }
        }
        if (event.getScreen() instanceof LatticeInventoryScreen inventory
            && inventory.preModuleKey(event.getKeyCode(), event.getScanCode(), event.getModifiers())) { event.setCanceled(true); return; }
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.keyPressed(event.getKeyCode(), event.getScanCode(), event.getModifiers())) event.setCanceled(true);
        if (ClientModuleInputRetirement.isRetiredKey(event.getKeyCode(), event.getScanCode())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedPress(ScreenEvent.MouseButtonPressed.Pre event) {
        ClientModuleInputRetirement.newMousePress(event.getButton());
        NativeScreenLifecycle.observeMousePress(event.getScreen(), event.getButton());
        if (RecipeFillOverlay.press(event.getScreen(), event.getMouseX(), event.getMouseY(), event.getButton())
                || NativeScreenLifecycle.blocksInput(event.getScreen())) {
            ClientModuleInputRetirement.INSTANCE.retireMousePress(event.getButton()); event.setCanceled(true); return;
        }
        if (event.getScreen() instanceof LatticeInventoryScreen inventory
            && inventory.preModulePress(event.getMouseX(), event.getMouseY(), event.getButton())) { event.setCanceled(true); return; }
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.mousePressed(event.getMouseX(), event.getMouseY(), event.getButton())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedRelease(ScreenEvent.MouseButtonReleased.Pre event) {
        NativeScreenLifecycle.observeMouseRelease(event.getButton());
        if (ClientModuleInputRetirement.consumeMouseRelease(event.getButton())) { event.setCanceled(true); return; }
        if (RecipeFillOverlay.blocks(event.getScreen()) || NativeScreenLifecycle.blocksInput(event.getScreen())) { event.setCanceled(true); return; }
        if (event.getScreen() instanceof LatticeInventoryScreen inventory
            && inventory.preModuleRelease(event.getMouseX(), event.getMouseY(), event.getButton())) { event.setCanceled(true); return; }
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.mouseReleased(event.getMouseX(), event.getMouseY(), event.getButton())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedDrag(ScreenEvent.MouseDragged.Pre event) {
        if (ClientModuleInputRetirement.isRetiredMouse(event.getMouseButton())) { event.setCanceled(true); return; }
        if (RecipeFillOverlay.blocks(event.getScreen()) || NativeScreenLifecycle.blocksInput(event.getScreen())) { event.setCanceled(true); return; }
        if (event.getScreen() instanceof LatticeInventoryScreen inventory
            && inventory.preModuleDrag(event.getMouseX(), event.getMouseY(), event.getMouseButton(), event.getDragX(), event.getDragY())) { event.setCanceled(true); return; }
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.mouseDragged(event.getMouseX(), event.getMouseY(), event.getMouseButton(), event.getDragX(), event.getDragY())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedScroll(ScreenEvent.MouseScrolled.Pre event) {
        if (RecipeFillOverlay.blocks(event.getScreen()) || NativeScreenLifecycle.blocksInput(event.getScreen())) { event.setCanceled(true); return; }
        if (event.getScreen() instanceof LatticeInventoryScreen inventory
            && inventory.preModuleScroll(event.getMouseX(), event.getMouseY(), event.getScrollDeltaX(), event.getScrollDeltaY())) { event.setCanceled(true); return; }
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.mouseScrolled(event.getMouseX(), event.getMouseY(), event.getScrollDeltaY(), event.getScrollDeltaX())) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedKeyRelease(ScreenEvent.KeyReleased.Pre event) {
        NativeScreenLifecycle.observeKeyRelease(event.getKeyCode(), event.getScanCode());
        boolean diagnostic = false;
        if (event.getKeyCode() == GLFW.GLFW_KEY_F8 && UiPerformanceRecording.enabled()) {
            diagnostic = event.getScreen() instanceof LatticeInventoryScreen measuredInventory
                && measuredInventory.performanceKeyReleased(event.getKeyCode());
            var measuredOverlay = SharedOverlayHost.find(event.getScreen());
            if (measuredOverlay != null) diagnostic |= measuredOverlay.performanceKeyReleased(event.getKeyCode());
        }
        if (ClientModuleInputRetirement.consumeKeyRelease(event.getKeyCode(), event.getScanCode()) || diagnostic) { event.setCanceled(true); return; }
        if (RecipeFillOverlay.blocks(event.getScreen()) || NativeScreenLifecycle.blocksInput(event.getScreen())) { event.setCanceled(true); return; }
        if (event.getScreen() instanceof LatticeInventoryScreen inventory
            && inventory.preModuleKeyRelease(event.getKeyCode(), event.getScanCode(), event.getModifiers())) { event.setCanceled(true); return; }
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.moduleKeyReleased(event.getKeyCode(), event.getScanCode(), event.getModifiers())) event.setCanceled(true);
    }

    // KeyboardHandler posts this AFTER unconsumed Screen input (and also without a Screen).
    // GUI retired releases are still consumed in sharedKeyRelease before native dispatch.
    @SubscribeEvent
    public static void rawKey(InputEvent.Key event) {
        NativeScreenLifecycle.rawKey(event.getKey(), event.getScanCode(), event.getAction());
        NativeUiDiagnostics.rawKey(event.getKey(), event.getAction());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sharedCharacter(ScreenEvent.CharacterTyped.Pre event) {
        if (RecipeFillOverlay.blocks(event.getScreen()) || NativeScreenLifecycle.blocksInput(event.getScreen())) { event.setCanceled(true); return; }
        if (event.getScreen() instanceof LatticeInventoryScreen inventory
            && inventory.preModuleCharacter(event.getCodePoint(), event.getModifiers())) { event.setCanceled(true); return; }
        var overlay = SharedOverlayHost.find(event.getScreen());
        if (overlay != null && overlay.charTyped(event.getCodePoint(), event.getModifiers())) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void opening(ScreenEvent.Opening event) {
        event.setNewScreen(VanillaInventoryNavigation.opening(event.getNewScreen(), event.getCurrentScreen()));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = false)
    public static void nativeParentOpening(ScreenEvent.Opening event) {
        event.setNewScreen(NativeScreenLifecycle.opening(event.getNewScreen()));
        NativeUiDiagnostics.opening(event.getNewScreen());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void nativeParentClosing(ScreenEvent.Closing event) {
        UiPerformanceRecording.closing(event.getScreen());
    }
}

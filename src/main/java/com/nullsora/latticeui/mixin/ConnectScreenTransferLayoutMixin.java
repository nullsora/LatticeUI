package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.session.scope.ClientTransferLayoutScope;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ConnectScreen.class)
public abstract class ConnectScreenTransferLayoutMixin {
    @Inject(method = "startConnecting", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;prepareForMultiplayer()V"))
    private static void latticeui$recordRequestedEndpoint(
        Screen parent, Minecraft minecraft, ServerAddress address, ServerData serverData,
        boolean quickPlay, TransferState transferState, CallbackInfo callback
    ) {
        ClientTransferLayoutScope.connecting(address, transferState != null);
    }
}

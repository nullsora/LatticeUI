package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Before virtual removed(), including machines which override it without calling super. */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMenuCloseMixin {
    @Inject(method = "doCloseContainer", at = @At("HEAD"))
    private void latticeui$revokeHost(CallbackInfo ci) {
        var player = (ServerPlayer)(Object)this;
        CarriedContainerAccess.closeHostMenu(player, player.containerMenu);
    }

    // After the cancellable change succeeds, before the client can install the picker.
    @Inject(method = "setGameMode", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;send(Lnet/minecraft/network/protocol/Packet;)V"),
        require = 1, allow = 1)
    private void latticeui$modeChanged(GameType requested, CallbackInfoReturnable<Boolean> ci) {
        CarriedContainerAccess.gameModeChanged((ServerPlayer)(Object)this);
    }
}

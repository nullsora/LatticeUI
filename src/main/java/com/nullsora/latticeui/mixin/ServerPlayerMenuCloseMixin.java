package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Before virtual removed(), including machines which override it without calling super. */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMenuCloseMixin {
    @Inject(method = "doCloseContainer", at = @At("HEAD"))
    private void latticeui$revokeHost(CallbackInfo ci) {
        var player = (ServerPlayer)(Object)this;
        CarriedContainerAccess.closeHostMenu(player, player.containerMenu);
    }
}

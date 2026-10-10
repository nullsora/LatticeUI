package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.CarriedInteractionPackets;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Main-thread network barrier BEFORE any virtual menu method or client remote-stock claim.
 * A clicked override which never delegates to the base class cannot evade this gate. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ManagedMenuPacketGuardMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "handleContainerClick", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V",
        shift = At.Shift.AFTER), cancellable = true, require = 1, allow = 1)
    private void latticeui$serialPublicClick(ServerboundContainerClickPacket packet, CallbackInfo ci) {
        var menu = player.containerMenu;
        if (CarriedContainerAccess.ownsInteractions(menu)) {
            CarriedContainerAccess.check(player);
            if (packet.getContainerId() == menu.containerId && !CarriedContainerAccess.authorizedOperationActive(menu)) {
                CarriedInteractionPackets.INSTANCE.sendSnapshot(player, false);
            }
            ci.cancel(); // Also skip setRemoteSlot/setRemoteCarried from this untrusted vanilla packet.
        }
    }
}

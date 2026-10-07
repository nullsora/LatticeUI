package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.SharedOverlayPackets;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.inventory.InventoryMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Main-thread network barrier BEFORE any virtual menu method or client remote-stock claim.
 * A clicked override which never delegates to the base class cannot evade this gate. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class SharedOverlayPacketGuardMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "handleContainerClick", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V",
        shift = At.Shift.AFTER), cancellable = true, require = 1, allow = 1)
    private void latticeui$serialPublicClick(ServerboundContainerClickPacket packet, CallbackInfo ci) {
        var menu = player.containerMenu;
        if (!(menu instanceof InventoryMenu) && CarriedContainerAccess.ownsInteractions(menu)) {
            CarriedContainerAccess.check(player);
            if (!CarriedContainerAccess.genericOperationActive(menu)) {
                menu.broadcastFullState();
                SharedOverlayPackets.INSTANCE.sendSnapshot(player, false);
            }
            ci.cancel(); // Also skip setRemoteSlot/setRemoteCarried from this untrusted vanilla packet.
        }
    }
}

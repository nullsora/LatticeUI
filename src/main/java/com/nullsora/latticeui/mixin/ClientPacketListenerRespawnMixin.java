package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState;
import com.nullsora.latticeui.client.session.NativeScreenLifecycle;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Revoke the old host before native respawn can replace its screen, world, or player. */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerRespawnMixin {
    @Inject(
        method = "handleRespawn(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V",
        at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/util/thread/BlockableEventLoop;)V",
            shift = At.Shift.AFTER),
        require = 1, allow = 1
    )
    private void latticeui$revokeBeforeRespawn(ClientboundRespawnPacket packet, CallbackInfo callback) {
        // Off-thread dispatch throws at the guard; only its main-thread replay reaches here.
        CarriedContainerClientState.resetForLifecycle(((ClientPacketListener)(Object)this).getConnection());
    }

    @Inject(method = "handleGameEvent", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;setLocalMode(Lnet/minecraft/world/level/GameType;)V",
        shift = At.Shift.AFTER), require = 1, allow = 1)
    private void latticeui$modeChanged(ClientboundGameEventPacket packet, CallbackInfo callback) {
        NativeScreenLifecycle.gameModeChanged(((ClientPacketListener)(Object)this).getConnection());
    }
}

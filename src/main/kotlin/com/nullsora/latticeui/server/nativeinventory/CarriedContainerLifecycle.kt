package com.nullsora.latticeui.server.nativeinventory

import com.nullsora.latticeui.server.CarriedContainerAccess

import com.nullsora.latticeui.server.actions.HostInventoryActions as CarriedInteractionPackets

import com.nullsora.latticeui.LatticeUI
import net.minecraft.server.level.ServerPlayer
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.bus.api.EventPriority
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent
import net.neoforged.neoforge.event.tick.PlayerTickEvent

@EventBusSubscriber(modid = LatticeUI.MODID)
object CarriedContainerLifecycle {
    @SubscribeEvent(priority = EventPriority.LOWEST) fun join(event: PlayerEvent.PlayerLoggedInEvent) {
        (event.entity as? ServerPlayer)?.let(::restorePlayer)
    }

    @SubscribeEvent(priority = EventPriority.LOWEST) fun respawn(event: PlayerEvent.PlayerRespawnEvent) {
        (event.entity as? ServerPlayer)?.let(::restorePlayer)
    }

    private fun restorePlayer(player: ServerPlayer) {
        CarriedContainerAccess.completeNativeRestore(player)
        CarriedContainerAccess.creativeInventoryReplaced(player)
    }

    @SubscribeEvent fun dimension(event: PlayerEvent.PlayerChangedDimensionEvent) {
        (event.entity as? ServerPlayer)?.let(CarriedContainerAccess::creativeInventoryReplaced)
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST) fun beforeFirstTick(event: PlayerTickEvent.Pre) {
        (event.entity as? ServerPlayer)?.let(CarriedContainerAccess::completeNativeRestore)
    }

    @SubscribeEvent fun tick(event: PlayerTickEvent.Post) {
        (event.entity as? ServerPlayer)?.let {
            CarriedContainerAccess.check(it)
            CarriedInteractionPackets.sendSnapshot(it, onlyChanged = true)
        }
    }

    @SubscribeEvent fun logout(event: PlayerEvent.PlayerLoggedOutEvent) {
        (event.entity as? ServerPlayer)?.let(CarriedContainerAccess::clearPlayer)
    }

    @SubscribeEvent(priority = EventPriority.LOWEST) fun death(event: LivingDeathEvent) {
        (event.entity as? ServerPlayer)?.let(CarriedContainerAccess::clearPlayer)
    }

    @SubscribeEvent(priority = EventPriority.LOWEST) fun clone(event: PlayerEvent.Clone) {
        val old = event.original as? ServerPlayer ?: return
        val next = event.entity as? ServerPlayer ?: return
        CarriedContainerAccess.clonePlayer(old, next)
    }
}

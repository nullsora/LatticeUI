package com.nullsora.latticeui.server

import com.nullsora.latticeui.LatticeUI
import net.minecraft.server.level.ServerPlayer
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.event.tick.PlayerTickEvent

@EventBusSubscriber(modid = LatticeUI.MODID)
object CarriedContainerLifecycle {
    @SubscribeEvent fun tick(event: PlayerTickEvent.Post) {
        (event.entity as? ServerPlayer)?.let(CarriedContainerAccess::check)
    }

    @SubscribeEvent fun logout(event: PlayerEvent.PlayerLoggedOutEvent) {
        (event.entity as? ServerPlayer)?.let { CarriedContainerAccess.closeMenu(it.inventoryMenu) }
    }
}

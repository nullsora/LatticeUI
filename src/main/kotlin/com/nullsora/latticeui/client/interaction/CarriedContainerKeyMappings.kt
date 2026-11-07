package com.nullsora.latticeui.client.interaction

import com.mojang.blaze3d.platform.InputConstants
import com.nullsora.latticeui.LatticeUI
import net.minecraft.client.KeyMapping
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent
import org.lwjgl.glfw.GLFW

@EventBusSubscriber(modid = LatticeUI.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object CarriedContainerKeyMappings {
    @JvmField val OPEN_KEY = KeyMapping("key.latticeui.shulker", InputConstants.Type.KEYSYM,
        GLFW.GLFW_KEY_V, "key.categories.latticeui")

    @SubscribeEvent fun register(event: RegisterKeyMappingsEvent) { event.register(OPEN_KEY) }
}

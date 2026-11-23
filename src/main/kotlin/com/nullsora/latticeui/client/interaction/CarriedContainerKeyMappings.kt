package com.nullsora.latticeui.client.interaction

import com.mojang.blaze3d.platform.InputConstants
import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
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

    internal fun matches(key: Int, scan: Int) = OPEN_KEY.isActiveAndMatches(InputConstants.getKey(key, scan))

    /** Do not turn a held, rejected press into a new Open/Close when the busy gate clears. */
    internal fun claimPress(key: Int, scan: Int): Boolean {
        if (ClientModuleInputRetirement.isRetiredKey(key, scan)) return false
        ClientModuleInputRetirement.retireKey(key, scan)
        return true
    }

    @SubscribeEvent fun register(event: RegisterKeyMappingsEvent) { event.register(OPEN_KEY) }
}

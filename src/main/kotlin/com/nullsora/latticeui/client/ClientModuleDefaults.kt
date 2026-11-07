package com.nullsora.latticeui.client

import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.api.ModuleRegistries
import com.nullsora.latticeui.client.storage.layout.ModuleDefaultsStore
import com.nullsora.latticeui.layout.ModuleDefaults
import net.minecraft.client.Minecraft
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent

/** After every provider's setup work, before any gameplay host. Getter never does IO or reload. */
@EventBusSubscriber(modid = LatticeUI.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object ClientModuleDefaults {
    var snapshot: ModuleDefaults = ModuleDefaults.AUTHOR
        private set
    private var captured = false

    @SubscribeEvent
    fun loaded(event: FMLLoadCompleteEvent) {
        event.enqueueWork(Runnable {
            if (!captured) {
                snapshot = ModuleDefaultsStore(Minecraft.getInstance().gameDirectory.toPath().resolve("config/latticeui"))
                    .load(ModuleRegistries.snapshot())
                captured = true
            }
        })
    }
}

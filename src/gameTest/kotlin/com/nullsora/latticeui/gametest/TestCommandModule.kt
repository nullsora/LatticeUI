package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.api.*
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent

/** Neutral command owner available in both hosts, with neither carried nor dynamic inventory privileges. */
@EventBusSubscriber(modid = "latticeui", bus = EventBusSubscriber.Bus.MOD)
object TestCommandModule {
    const val ID = "fixture:host_commands"

    @SubscribeEvent
    fun register(event: FMLCommonSetupEvent) {
        check(ModuleRegistries.register(ModuleDefinition(ID, "fixture.commands", LayoutKind.entries.toSet(),
            InstancePolicy.SINGLE, listOf(DisplayVariant("fixed", "fixture.fixed",
                FootprintSpec.Fixed(ModuleGridSize(4, 4)))))) is ModuleRegistrationResult.Registered)
    }
}

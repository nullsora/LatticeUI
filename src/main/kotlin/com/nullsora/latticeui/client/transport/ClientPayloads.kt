package com.nullsora.latticeui.client.transport


import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.client.actions.ClientActionTransport
import com.nullsora.latticeui.client.actions.ClientHostCommands
import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState
import com.nullsora.latticeui.client.actions.carried.CreativeSourceBaseline
import com.nullsora.latticeui.shared.actions.ActionRequest
import com.nullsora.latticeui.shared.actions.HostInventoryIntent
import com.nullsora.latticeui.shared.actions.HostCommandModel
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets as Carried
import com.nullsora.latticeui.shared.carried.CarriedAccessModel as Model
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets as Inventory
import com.nullsora.latticeui.protocol.commands.HostCommandPackets as Commands
import net.minecraft.client.Minecraft
import net.minecraft.network.Connection
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent
import net.neoforged.neoforge.network.PacketDistributor

@EventBusSubscriber(modid = LatticeUI.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
internal object ClientPayloads : ClientActionTransport {
    @SubscribeEvent fun setup(event: FMLClientSetupEvent) { event.enqueueWork { ClientActionTransport.current = this } }
    private fun encode(v: ActionRequest): CustomPacketPayload = when (v) {
        is Model.Open -> Carried.Open(v)
        is Model.Close -> Carried.Close(v)
        is Model.Ready -> Carried.Ready(v)
        is Model.BatchReady -> Carried.BatchReady(v)
        is Model.SavedRestore -> Carried.SavedRestore(v)
        is Model.CancelRestore -> Carried.CancelRestore(v)
        is HostInventoryIntent -> Inventory.Intent(v)
        is HostCommandModel.Request -> Commands.Request(v)
        is HostCommandModel.Bind -> Commands.Bind(v.container, v.attach)
        is HostCommandModel.Retire -> Commands.Retire(v.attach, v.host)
        is HostCommandModel.CatalogQuery -> Commands.CatalogQuery(v.request)
        else -> error("Unsupported client request: ${v.javaClass.name}")
    }
    override fun supports(request: ActionRequest) = Minecraft.getInstance().connection?.hasChannel(encode(request).type()) == true
    override fun send(request: ActionRequest) = PacketDistributor.sendToServer(encode(request))
    fun accept(v: Commands.Catalog, c: Connection) = ClientHostCommands.accept(HostCommandModel.Catalog(v.request,
        v.commands.map { HostCommandModel.Capability(it.id, it.module, it.schema, it.hosts, it.inputBytes, it.outputBytes) }), c)
    fun accept(v: Commands.Bound, c: Connection) = CarriedContainerClientState.acceptCommandBinding(v.value, c)
    fun accept(v: Commands.Result, c: Connection) = CarriedContainerClientState.acceptCommandResult(v.value, c)
    fun accept(v: Inventory.Snapshot, c: Connection) = CarriedContainerClientState.acceptSnapshot(v.model(), c)
    fun accept(v: Carried.State, c: Connection) = CarriedContainerClientState.accept(v.model(), c)
    fun accept(v: Carried.Closed, c: Connection) = CarriedContainerClientState.acceptClosed(v.model(), c)
    fun accept(v: Carried.SavedState, c: Connection) = CarriedContainerClientState.acceptSaved(v.model(), c)
    fun accept(v: Carried.RestoreCancelled, c: Connection) = CarriedContainerClientState.acceptRestoreCancelled(v.model(), c)
    fun accept(v: Carried.CreativeBaseline, c: Connection) = CreativeSourceBaseline.accept(v.slots, c)
}

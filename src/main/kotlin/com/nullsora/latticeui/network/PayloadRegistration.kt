package com.nullsora.latticeui.network


import com.nullsora.latticeui.api.server.commands.ServerCommands
import com.nullsora.latticeui.client.transport.ClientPayloads
import com.nullsora.latticeui.server.transport.ServerPayloads
import com.nullsora.latticeui.protocol.carried.CarriedContainerPackets as Carried
import com.nullsora.latticeui.protocol.interaction.CarriedInteractionPackets as Inventory
import com.nullsora.latticeui.protocol.commands.HostCommandPackets as Commands
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.server.actions.CarriedRequests
import com.nullsora.latticeui.server.actions.HostInventoryActions
import net.minecraft.server.level.ServerPlayer
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent

/** Registration and side dispatch only. Client classes are reached inside client callbacks,
 * never initialized by common startup on a dedicated server. */
object PayloadRegistration {
    @JvmStatic fun register(event: RegisterPayloadHandlersEvent) {
        val r = event.registrar("22")
        r.playToServer(Commands.CatalogQuery.TYPE, Commands.CatalogQuery.CODEC) { query, c ->
            c.reply(Commands.Catalog(query.request, ServerCommands.definitions().map {
                Commands.Capability(it.id, it.moduleType, it.schemaVersion, it.hosts, it.parameters.maximumBytes, it.reply.maximumBytes)
            }))
        }
        r.playToServer(Commands.Bind.TYPE, Commands.Bind.CODEC) { v, c -> c.reply(Commands.Bound(HostCommands.bind(c.player() as ServerPlayer, v.container, v.attach))) }
        r.playToServer(Commands.Retire.TYPE, Commands.Retire.CODEC) { v, c -> HostCommands.retire(c.player() as ServerPlayer, v.attach, v.host) }
        r.playToServer(Commands.Request.TYPE, Commands.Request.CODEC) { v, c -> c.reply(Commands.Result(HostCommands.execute(c.player() as ServerPlayer, v.value))) }
        r.playToServer(Inventory.Intent.TYPE, Inventory.Intent.CODEC) { v, c -> c.reply(Inventory.Snapshot(HostInventoryActions.intentOnServer(c.player() as ServerPlayer, v.model()))) }
        r.playToServer(Carried.Open.TYPE, Carried.Open.CODEC) { v, c -> c.reply(Carried.State(CarriedRequests.openOnServer(c.player() as ServerPlayer, v.model()))) }
        r.playToServer(Carried.Ready.TYPE, Carried.Ready.CODEC) { v, c -> CarriedRequests.readyOnServer(c.player() as ServerPlayer, v.model()) }
        r.playToServer(Carried.Close.TYPE, Carried.Close.CODEC) { v, c -> c.reply(Carried.Closed(CarriedRequests.closeOnServer(c.player() as ServerPlayer, v.model()))) }
        r.playToServer(Carried.BatchReady.TYPE, Carried.BatchReady.CODEC) { v, c -> CarriedRequests.batchReadyOnServer(c.player() as ServerPlayer, v.model()) }
        r.playToServer(Carried.SavedRestore.TYPE, Carried.SavedRestore.CODEC) { v, c -> c.reply(Carried.SavedState(CarriedRequests.savedRestoreOnServer(c.player() as ServerPlayer, v.model()))) }
        r.playToServer(Carried.CancelRestore.TYPE, Carried.CancelRestore.CODEC) { v, c -> c.reply(Carried.RestoreCancelled(CarriedRequests.cancelRestoreOnServer(c.player() as ServerPlayer, v.model()))) }
        r.playToClient(Commands.Catalog.TYPE, Commands.Catalog.CODEC) { v, c -> ClientPayloads.accept(v, c.connection()) }
        r.playToClient(Commands.Bound.TYPE, Commands.Bound.CODEC) { v, c -> ClientPayloads.accept(v, c.connection()) }
        r.playToClient(Commands.Result.TYPE, Commands.Result.CODEC) { v, c -> ClientPayloads.accept(v, c.connection()) }
        r.playToClient(Inventory.Snapshot.TYPE, Inventory.Snapshot.CODEC) { v, c -> ClientPayloads.accept(v, c.connection()) }
        r.playToClient(Carried.State.TYPE, Carried.State.CODEC) { v, c -> ClientPayloads.accept(v, c.connection()) }
        r.playToClient(Carried.Closed.TYPE, Carried.Closed.CODEC) { v, c -> ClientPayloads.accept(v, c.connection()) }
        r.playToClient(Carried.SavedState.TYPE, Carried.SavedState.CODEC) { v, c -> ClientPayloads.accept(v, c.connection()) }
        r.playToClient(Carried.RestoreCancelled.TYPE, Carried.RestoreCancelled.CODEC) { v, c -> ClientPayloads.accept(v, c.connection()) }
        r.playToClient(Carried.CreativeBaseline.TYPE, Carried.CreativeBaseline.CODEC) { v, c -> ClientPayloads.accept(v, c.connection()) }
    }
}

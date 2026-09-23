package com.nullsora.latticeui.client

import com.mojang.logging.LogUtils
import com.nullsora.latticeui.layout.LayoutScope
import net.minecraft.client.Minecraft
import net.minecraft.world.level.storage.LevelResource

/** Capture once when a Screen opens; the connection can disappear before removed() runs. */
internal fun clientLayoutScope(client: Minecraft): LayoutScope? = try {
    if (client.hasSingleplayerServer()) {
        // This includes a LAN-hosted integrated server. The save folder, not the dimension or
        // advertised LAN endpoint, is the identity of the local world.
        client.singleplayerServer?.getWorldPath(LevelResource.ROOT)?.let(LayoutScope::singleplayer)
    } else {
        ClientTransferLayoutScope.endpointFor(client.connection?.connection, client.currentServer?.ip)
            ?.let(LayoutScope::multiplayer)
    }
} catch (exception: Exception) {
    LogUtils.getLogger().warn("Could not identify LatticeUI layout environment; using unsaved defaults", exception)
    null
}

package com.nullsora.latticeui.client.actions

import java.util.UUID

/** Reference-qualified identity: equal container IDs/UUIDs never adopt another live instance. */
internal class HostOwnerIdentity(
    val screen: Any, val menu: Any, val player: Any, val playerId: UUID,
    val world: Any?, val connection: Any?, val generation: Long,
) {
    fun sameEnvironment(other: HostOwnerIdentity): Boolean = player === other.player && playerId == other.playerId &&
        world === other.world && connection === other.connection
    fun sameHost(other: HostOwnerIdentity): Boolean = sameEnvironment(other) &&
        screen === other.screen && menu === other.menu && generation == other.generation
}

package com.nullsora.latticeui.gametest

import com.mojang.authlib.GameProfile
import com.nullsora.latticeui.server.CarriedContainerAccess
import io.netty.channel.embedded.EmbeddedChannel
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.GameType
import java.util.UUID

/** Owns real player instances and their transports, including native respawn handoffs. */
internal class GameTestPlayers(private val helper: GameTestHelper) : AutoCloseable {
    companion object {
        /** Required tests succeed only after every normal/finally/fixture cleanup has
         * returned. use preserves the original failure and suppresses teardown failures. */
        fun run(helper: GameTestHelper, test: (GameTestPlayers) -> Unit) {
            GameTestPlayers(helper).use(test)
            helper.succeed()
        }
    }

    private val players = mutableListOf<ServerPlayer>()
    private val channels = mutableListOf<EmbeddedChannel>()

    fun create(profile: GameProfile = GameProfile(UUID.randomUUID(), "lattice-fixture")): ServerPlayer {
        val cookie = CommonListenerCookie.createInitial(profile, false)
        val player = own(ServerPlayer(helper.level.server, helper.level, profile, cookie.clientInformation()))
        val connection = Connection(PacketFlow.SERVERBOUND)
        channels += EmbeddedChannel(connection)
        helper.level.server.playerList.placeNewPlayer(connection, player, cookie)
        player.setGameMode(GameType.SURVIVAL)
        return player
    }

    fun own(player: ServerPlayer): ServerPlayer {
        if (players.none { it === player }) players += player
        return player
    }

    override fun close() {
        var failure: Throwable? = null
        fun cleanup(action: () -> Unit) {
            try { action() } catch (error: Throwable) {
                val previous = failure
                if (previous == null) failure = error else previous.addSuppressed(error)
            }
        }
        for (player in players.asReversed()) {
            cleanup { player.doCloseContainer() }
            cleanup { CarriedContainerAccess.clearPlayer(player) }
            // PlayerList.remove is keyed by UUID. Removing an already-disconnected old
            // instance after a reconnect/clone would silently remove its new owner.
            cleanup {
                if (helper.level.server.playerList.getPlayer(player.uuid) === player)
                    helper.level.server.playerList.remove(player)
            }
            cleanup { if (!player.isRemoved) player.remove(Entity.RemovalReason.DISCARDED) }
            cleanup { check(CarriedContainerAccess.accesses(player).isEmpty()) { "fixture leaked carried authority" } }
        }
        channels.asReversed().forEach { channel -> cleanup { channel.finishAndReleaseAll() } }
        players.clear()
        channels.clear()
        failure?.let { throw it }
    }
}

package com.nullsora.latticeui.gametest

import com.mojang.authlib.GameProfile
import com.nullsora.latticeui.server.CarriedContainerAccess
import io.netty.channel.embedded.EmbeddedChannel
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.Connection
import net.minecraft.network.protocol.PacketFlow
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.CommonListenerCookie
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.FurnaceMenu
import net.minecraft.world.inventory.SimpleContainerData
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.FurnaceBlockEntity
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

        fun withPlayer(helper: GameTestHelper, test: (ServerPlayer) -> Unit) = GameTestPlayers(helper).use { fixture ->
            val player = fixture.create()
            player.moveTo(helper.absolutePos(BlockPos.ZERO), 0f, 0f)
            test(player)
        }

        fun withFurnace(helper: GameTestHelper, test: (ServerPlayer, FurnaceMenu, SimpleContainer) -> Unit) = withPlayer(helper) { player ->
            val furnace = SimpleContainer(3)
            val menu = FurnaceMenu(7, player.inventory, furnace, SimpleContainerData(4))
            player.containerMenu = menu
            test(player, menu, furnace)
        }

        fun withRealFurnace(helper: GameTestHelper, test: (ServerPlayer, FurnaceMenu, FurnaceBlockEntity) -> Unit) = withPlayer(helper) { player ->
            helper.setBlock(BlockPos.ZERO, Blocks.FURNACE)
            val furnace = helper.getBlockEntity(BlockPos.ZERO) as FurnaceBlockEntity
            val menu = furnace.createMenu(7, player.inventory, player) as FurnaceMenu
            player.containerMenu = menu
            test(player, menu, furnace)
        }
    }

    private val players = mutableListOf<ServerPlayer>()
    private val channels = mutableListOf<EmbeddedChannel>()

    fun create(profile: GameProfile = GameProfile(UUID.randomUUID(), "lattice-fixture"),
               onEquip: ((ServerPlayer, EquipmentSlot) -> Unit)? = null): ServerPlayer {
        val cookie = CommonListenerCookie.createInitial(profile, false)
        val player = own(if (onEquip == null) ServerPlayer(helper.level.server, helper.level, profile, cookie.clientInformation())
            else object : ServerPlayer(helper.level.server, helper.level, profile, cookie.clientInformation()) {
                override fun onEquipItem(slot: EquipmentSlot, oldItem: ItemStack, newItem: ItemStack) {
                    super.onEquipItem(slot, oldItem, newItem)
                    onEquip(this, slot)
                }
            })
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

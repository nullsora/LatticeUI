package com.nullsora.latticeui.api.server.carried

import com.nullsora.latticeui.shared.carried.CarriedLocations
import com.nullsora.latticeui.shared.carried.SourceAddress
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack
import java.util.IdentityHashMap

/** Short-lived proof for non-container capabilities. A caller still has to verify the
 * supported domain, item and capability every time. Never follows a moved stack. */
class ServerSourceProof private constructor(private val player: ServerPlayer, private val source: SourceAddress,
    private val stack: ItemStack) : AutoCloseable {
    private var watch: AutoCloseable? = null
    private var revoked = false

    fun current(): ItemStack? {
        if (revoked) return null
        if (CarriedLocations.resolve(player, source)?.stack === stack && !stack.isEmpty) return stack
        close()
        return null
    }

    override fun close() {
        revoked = true
        synchronized(proofs) {
            proofs[stack]?.let { if (it.remove(this) && it.isEmpty()) proofs.remove(stack) }
        }
        val old = watch
        watch = null
        CarriedLocations.unwatch(old)
    }

    companion object {
        private val proofs = IdentityHashMap<ItemStack, MutableSet<ServerSourceProof>>()

        fun discover(player: ServerPlayer): Map<SourceAddress, ItemStack> =
            CarriedLocations.discover(player).associate { it.address to it.stack }

        fun acquire(player: ServerPlayer, address: SourceAddress, expected: ItemStack): ServerSourceProof? {
            if (!player.server.isSameThread || expected.isEmpty) return null
            val proof = ServerSourceProof(player, address, expected)
            proof.watch = CarriedLocations.watch(player, address, expected, proof::close) ?: return null
            if (proof.current() == null) {
                proof.close()
                return null
            }
            synchronized(proofs) { proofs.getOrPut(expected) { mutableSetOf() }.add(proof) }
            return proof
        }

        @JvmStatic fun changing(stack: ItemStack) {
            synchronized(proofs) { proofs.remove(stack) }?.forEach { it.close() }
        }

        internal fun writing(player: ServerPlayer, address: SourceAddress?, replacement: ItemStack?) {
            val expired = synchronized(proofs) {
                if (proofs.isEmpty()) return
                proofs.values.flatMap { group ->
                    group.filter { it.player === player && ((it.source == address) != (it.stack === replacement)) }
                }
            }
            expired.forEach { it.close() }
        }
    }
}

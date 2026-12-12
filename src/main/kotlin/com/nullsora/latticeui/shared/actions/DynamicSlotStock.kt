package com.nullsora.latticeui.shared.actions

import com.nullsora.latticeui.api.commands.CommandCodecs
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlots
import com.nullsora.latticeui.shared.carried.SourceAddress
import net.minecraft.world.item.ItemStack

internal const val MAX_DYNAMIC_COLLECTION_CELLS = 128

data class DynamicSlotTarget(val moduleType: String, val generation: Long, val key: String)
data class DynamicSlotGroupRef(val moduleType: String, val generation: Long, val keys: List<String>)
data class DynamicSlotGroupStock(val moduleType: String, val generation: Long, val slots: List<DynamicSlotStock>,
    val metadata: ByteArray = byteArrayOf())
data class DynamicSlotStock(val key: String, val item: ItemStack, val maxStackSize: Int, val active: Boolean,
    val mayPickup: Boolean, val mayPlaceCursor: Boolean, val cursorLimit: Int,
    val inventoryGroup: Int = 0, val cellGroup: Int = 0, val source: SourceAddress? = null)

/** Host-internal command on the existing command transport and FIFO. */
internal object DynamicSlotExpansion {
    const val ID = "latticeui:dynamic_slots_expansion"
    const val SCHEMA = 1
    private val codec = CommandCodecs.pair(CommandCodecs.text(ServerModuleSlots.MAX_KEY_LENGTH), CommandCodecs.boolean)
    fun encode(moduleType: String, expanded: Boolean): ByteArray = codec.encode(moduleType to expanded)
    fun decode(bytes: ByteArray): Pair<String, Boolean> = codec.decode(bytes)
}

internal fun validDynamicSlotKey(key: String) = key.length in 1..ServerModuleSlots.MAX_KEY_LENGTH &&
    key.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_.:/-" }

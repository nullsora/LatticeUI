package com.nullsora.latticeui.protocol.interaction


import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlots
import com.nullsora.latticeui.shared.actions.CarriedStockSnapshot
import com.nullsora.latticeui.shared.actions.CarriedBankSnapshot
import com.nullsora.latticeui.shared.actions.HostStockReceipt
import com.nullsora.latticeui.shared.actions.HostInventoryIntent
import com.nullsora.latticeui.shared.actions.DynamicSlotTarget
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupRef
import com.nullsora.latticeui.shared.actions.DynamicSlotGroupStock
import com.nullsora.latticeui.shared.actions.DynamicSlotStock
import com.nullsora.latticeui.shared.actions.MAX_DYNAMIC_COLLECTION_CELLS
import com.nullsora.latticeui.shared.actions.validDynamicSlotKey
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ClickType
import net.minecraft.world.item.ItemStack

/** Wire data and codecs only. Sequence and native-full association belong to the action owner. */
object CarriedInteractionPackets {
    private fun id(name: String) = ResourceLocation.fromNamespaceAndPath(LatticeUI.MODID, name)
    private fun RegistryFriendlyByteBuf.writeDynamicKey(value: String) {
        require(validDynamicSlotKey(value)); writeUtf(value, ServerModuleSlots.MAX_KEY_LENGTH)
    }
    private fun RegistryFriendlyByteBuf.readDynamicKey(): String =
        readUtf(ServerModuleSlots.MAX_KEY_LENGTH).also { require(validDynamicSlotKey(it)) }
    private fun RegistryFriendlyByteBuf.readGeneration() = readLong().also { require(it > 0) }
    private fun validSlotPartitions(slots: List<DynamicSlotStock>): Boolean {
        val cells = mutableMapOf<Int, Int>()
        return slots.map { it.key }.distinct().size == slots.size && slots.all { slot ->
            slot.inventoryGroup in slots.indices && slot.cellGroup in slots.indices &&
                cells.getOrPut(slot.cellGroup) { slot.inventoryGroup } == slot.inventoryGroup
        }
    }

    data class Intent(val containerId: Int, val epoch: Long, val revision: Long, val sequence: Long,
        val tokens: List<Long>, val slot: Int, val button: Int, val action: ClickType, val nativeStateId: Int = 0,
        val collectionScope: List<Long> = emptyList(), val dynamicTarget: DynamicSlotTarget? = null,
        val dynamicCollectionScope: List<DynamicSlotGroupRef> = emptyList()) : CustomPacketPayload {
        constructor(value: HostInventoryIntent) : this(value.containerId, value.epoch, value.revision, value.sequence,
            value.tokens, value.slot, value.button, value.action, value.nativeStateId, value.collectionScope,
            value.dynamicTarget, value.dynamicCollectionScope)
        fun model() = HostInventoryIntent(containerId, epoch, revision, sequence, tokens, slot, button, action, nativeStateId, collectionScope,
            dynamicTarget, dynamicCollectionScope)
        override fun type() = TYPE
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Intent>(id("shared_intent"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Intent> = StreamCodec.of(
                { b, v ->
                    require(v.tokens.size <= Inventory.INVENTORY_SIZE && v.collectionScope.size <= Inventory.INVENTORY_SIZE)
                    b.writeVarInt(v.containerId); b.writeLong(v.epoch); b.writeLong(v.revision); b.writeLong(v.sequence)
                    b.writeVarInt(v.tokens.size); v.tokens.forEach(b::writeLong)
                    b.writeVarInt(v.collectionScope.size); v.collectionScope.forEach(b::writeLong)
                    b.writeVarInt(v.slot); b.writeVarInt(v.button); b.writeEnum(v.action); b.writeVarInt(v.nativeStateId)
                    b.writeBoolean(v.dynamicTarget != null)
                    v.dynamicTarget?.let {
                        require(it.generation > 0)
                        b.writeDynamicKey(it.moduleType); b.writeLong(it.generation); b.writeDynamicKey(it.key)
                    }
                    require(v.dynamicCollectionScope.size <= ServerModuleSlots.MAX_GROUPS &&
                         v.dynamicCollectionScope.sumOf { it.keys.size.toLong() } <= MAX_DYNAMIC_COLLECTION_CELLS)
                    b.writeVarInt(v.dynamicCollectionScope.size)
                    v.dynamicCollectionScope.forEach {
                        require(it.generation > 0 && it.keys.isNotEmpty())
                        b.writeDynamicKey(it.moduleType); b.writeLong(it.generation); b.writeVarInt(it.keys.size)
                        it.keys.forEach { key -> b.writeDynamicKey(key) }
                    }
                },
                { b ->
                    val host = b.readVarInt(); val epoch = b.readLong(); val revision = b.readLong(); val seq = b.readLong()
                    val count = b.readVarInt(); require(count in 0..Inventory.INVENTORY_SIZE)
                    val tokens = List(count) { b.readLong() }
                    val scopeCount = b.readVarInt(); require(scopeCount in 0..Inventory.INVENTORY_SIZE)
                    val scope = List(scopeCount) { b.readLong() }
                    val slot = b.readVarInt(); val button = b.readVarInt(); val action = b.readEnum(ClickType::class.java)
                    val native = b.readVarInt()
                    val target = if (b.readBoolean()) DynamicSlotTarget(b.readDynamicKey(), b.readGeneration(), b.readDynamicKey()) else null
                    val groupCount = b.readVarInt(); require(groupCount in 0..ServerModuleSlots.MAX_GROUPS)
                    var remainingKeys = MAX_DYNAMIC_COLLECTION_CELLS
                    val groups = List(groupCount) {
                        val module = b.readDynamicKey(); val generation = b.readGeneration()
                        val keys = b.readVarInt(); require(keys in 1..remainingKeys); remainingKeys -= keys
                        DynamicSlotGroupRef(module, generation, List(keys) { b.readDynamicKey() })
                    }
                    Intent(host, epoch, revision, seq, tokens, slot, button, action, native, scope, target, groups)
                })
        }
    }
    data class Snapshot(val containerId: Int, val sequence: Long, val status: Int, val nativeStateId: Int,
        val stock: CarriedStockSnapshot) : CustomPacketPayload {
        constructor(value: HostStockReceipt) : this(value.containerId, value.sequence, value.status, value.nativeStateId, value.stock)
        fun model() = HostStockReceipt(containerId, sequence, status, nativeStateId, stock)
        override fun type() = TYPE
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Snapshot>(id("shared_snapshot"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Snapshot> = StreamCodec.of(
                { b, v ->
                    require(v.stock.banks.size <= 36 && v.stock.playerInventory.size == 41)
                    b.writeVarInt(v.containerId); b.writeLong(v.sequence); b.writeVarInt(v.status); b.writeVarInt(v.nativeStateId)
                    b.writeLong(v.stock.epoch); b.writeLong(v.stock.revision); ItemStack.OPTIONAL_STREAM_CODEC.encode(b, v.stock.cursor)
                    b.writeUUID(v.stock.owner)
                    v.stock.playerInventory.forEach { ItemStack.OPTIONAL_STREAM_CODEC.encode(b, it) }
                    b.writeVarInt(v.stock.banks.size)
                    v.stock.banks.forEach { bank ->
                        require(bank.items.size == 27); b.writeLong(bank.token); b.writeVarInt(bank.bankId)
                        bank.items.forEach { ItemStack.OPTIONAL_STREAM_CODEC.encode(b, it) }
                    }
                    require(v.stock.dynamicGroups.size <= ServerModuleSlots.MAX_GROUPS &&
                        v.stock.dynamicGroups.map { it.moduleType }.distinct().size == v.stock.dynamicGroups.size)
                    b.writeVarInt(v.stock.dynamicGroups.size)
                    v.stock.dynamicGroups.forEach { group ->
                        require(group.generation > 0 && group.slots.size <= ServerModuleSlots.MAX_SLOTS_PER_GROUP &&
                            group.metadata.size <= ServerModuleSlots.MAX_METADATA_BYTES && validSlotPartitions(group.slots))
                        b.writeDynamicKey(group.moduleType); b.writeLong(group.generation); b.writeByteArray(group.metadata)
                        b.writeVarInt(group.slots.size)
                        group.slots.forEach { slot ->
                            require(slot.maxStackSize >= 0 && slot.cursorLimit >= 0)
                            b.writeDynamicKey(slot.key); ItemStack.OPTIONAL_STREAM_CODEC.encode(b, slot.item)
                            b.writeVarInt(slot.maxStackSize); b.writeBoolean(slot.active); b.writeBoolean(slot.mayPickup)
                            b.writeBoolean(slot.mayPlaceCursor); b.writeVarInt(slot.cursorLimit); b.writeVarInt(slot.inventoryGroup)
                            b.writeVarInt(slot.cellGroup)
                        }
                    }
                },
                { b ->
                    val host = b.readVarInt(); val seq = b.readLong(); val status = b.readVarInt(); val native = b.readVarInt()
                    val epoch = b.readLong(); val revision = b.readLong(); val cursor = ItemStack.OPTIONAL_STREAM_CODEC.decode(b)
                    val owner = b.readUUID(); val playerInventory = List(41) { ItemStack.OPTIONAL_STREAM_CODEC.decode(b) }
                    val count = b.readVarInt(); require(count in 0..36)
                    val banks = List(count) {
                        val token = b.readLong(); val bank = b.readVarInt(); require(token > 0 && bank in 0..35)
                        CarriedBankSnapshot(token, bank, List(27) { ItemStack.OPTIONAL_STREAM_CODEC.decode(b) })
                    }
                    require(banks.map { it.token }.distinct().size == count && banks.map { it.bankId }.distinct().size == count)
                    val groupCount = b.readVarInt(); require(groupCount in 0..ServerModuleSlots.MAX_GROUPS)
                    val groups = List(groupCount) {
                        val module = b.readDynamicKey(); val generation = b.readGeneration()
                        val metadata = b.readByteArray(ServerModuleSlots.MAX_METADATA_BYTES)
                        val size = b.readVarInt(); require(size in 0..ServerModuleSlots.MAX_SLOTS_PER_GROUP)
                        val slots = List(size) {
                            DynamicSlotStock(b.readDynamicKey(), ItemStack.OPTIONAL_STREAM_CODEC.decode(b),
                                b.readVarInt(), b.readBoolean(), b.readBoolean(), b.readBoolean(), b.readVarInt(),
                                b.readVarInt(), b.readVarInt()).also {
                                require(it.maxStackSize >= 0 && it.cursorLimit >= 0)
                            }
                        }
                        require(validSlotPartitions(slots))
                        DynamicSlotGroupStock(module, generation, slots, metadata)
                    }
                    require(groups.map { it.moduleType }.distinct().size == groupCount)
                    Snapshot(host, seq, status, native, CarriedStockSnapshot(epoch, revision, cursor, banks, playerInventory, owner, groups))
                })
        }
    }
}

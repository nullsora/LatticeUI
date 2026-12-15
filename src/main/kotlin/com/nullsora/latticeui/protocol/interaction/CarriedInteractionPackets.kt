package com.nullsora.latticeui.protocol.interaction


import com.nullsora.latticeui.LatticeUI
import com.nullsora.latticeui.api.server.inventory.ServerModuleSlots
import com.nullsora.latticeui.protocol.carried.readCarriedDescriptor
import com.nullsora.latticeui.protocol.carried.readSource
import com.nullsora.latticeui.protocol.carried.writeCarriedDescriptor
import com.nullsora.latticeui.protocol.carried.writeSource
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
import com.nullsora.latticeui.shared.carried.CarriedExtensionStock
import com.nullsora.latticeui.shared.carried.CarriedSlotRole
import com.nullsora.latticeui.shared.carried.CarriedSlotStock
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_EXTENSION_SLOTS
import com.nullsora.latticeui.shared.carried.CARRIED_DYNAMIC_PREFIX
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceLocation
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
    private fun RegistryFriendlyByteBuf.writeCell(slot: DynamicSlotStock) {
        require(slot.maxStackSize >= 0 && slot.cursorLimit >= 0)
        writeDynamicKey(slot.key); ItemStack.OPTIONAL_STREAM_CODEC.encode(this, slot.item)
        writeVarInt(slot.maxStackSize); writeBoolean(slot.active); writeBoolean(slot.mayPickup)
        writeBoolean(slot.mayPlaceCursor); writeVarInt(slot.cursorLimit); writeVarInt(slot.inventoryGroup)
        writeVarInt(slot.cellGroup); writeBoolean(slot.source != null)
        slot.source?.let { require(it.position >= 0); writeSource(it) }
    }
    private fun RegistryFriendlyByteBuf.readCell() =
        DynamicSlotStock(readDynamicKey(), ItemStack.OPTIONAL_STREAM_CODEC.decode(this),
            readVarInt(), readBoolean(), readBoolean(), readBoolean(), readVarInt(), readVarInt(), readVarInt(),
            if (readBoolean()) readSource().also { require(it.position >= 0) } else null).also {
            require(it.maxStackSize >= 0 && it.cursorLimit >= 0)
        }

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
        val dynamicCollectionScope: List<DynamicSlotGroupRef> = emptyList(),
        val materialScope: List<Long> = emptyList()) : CustomPacketPayload {
        constructor(value: HostInventoryIntent) : this(value.containerId, value.epoch, value.revision, value.sequence,
            value.tokens, value.slot, value.button, value.action, value.nativeStateId, value.collectionScope,
            value.dynamicTarget, value.dynamicCollectionScope, value.materialScope)
        fun model() = HostInventoryIntent(containerId, epoch, revision, sequence, tokens, slot, button, action, nativeStateId, collectionScope,
            dynamicTarget, dynamicCollectionScope, materialScope)
        override fun type() = TYPE
        companion object {
            @JvmField val TYPE = CustomPacketPayload.Type<Intent>(id("shared_intent"))
            @JvmField val CODEC: StreamCodec<RegistryFriendlyByteBuf, Intent> = StreamCodec.of(
                { b, v ->
                    require(v.tokens.size <= MAX_CARRIED_BANKS && v.collectionScope.size <= MAX_CARRIED_BANKS)
                    b.writeVarInt(v.containerId); b.writeLong(v.epoch); b.writeLong(v.revision); b.writeLong(v.sequence)
                    b.writeVarInt(v.tokens.size); v.tokens.forEach(b::writeLong)
                    b.writeVarInt(v.collectionScope.size); v.collectionScope.forEach(b::writeLong)
                    require(v.materialScope.size <= MAX_CARRIED_BANKS)
                    b.writeVarInt(v.materialScope.size); v.materialScope.forEach(b::writeLong)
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
                    val count = b.readVarInt(); require(count in 0..MAX_CARRIED_BANKS)
                    val tokens = List(count) { b.readLong() }
                    val scopeCount = b.readVarInt(); require(scopeCount in 0..MAX_CARRIED_BANKS)
                    val scope = List(scopeCount) { b.readLong() }
                    val materialCount = b.readVarInt(); require(materialCount in 0..MAX_CARRIED_BANKS)
                    val materials = List(materialCount) { b.readLong() }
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
                    Intent(host, epoch, revision, seq, tokens, slot, button, action, native, scope, target, groups, materials)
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
                    require(v.stock.banks.size <= MAX_CARRIED_BANKS && v.stock.playerInventory.size == 41 &&
                        v.stock.banks.map { it.token }.distinct().size == v.stock.banks.size &&
                        v.stock.banks.map { it.bankId }.distinct().size == v.stock.banks.size)
                    b.writeVarInt(v.containerId); b.writeLong(v.sequence); b.writeVarInt(v.status); b.writeVarInt(v.nativeStateId)
                    b.writeLong(v.stock.epoch); b.writeLong(v.stock.revision); ItemStack.OPTIONAL_STREAM_CODEC.encode(b, v.stock.cursor)
                    b.writeUUID(v.stock.owner)
                    v.stock.playerInventory.forEach { ItemStack.OPTIONAL_STREAM_CODEC.encode(b, it) }
                    b.writeVarInt(v.stock.banks.size)
                    v.stock.banks.forEach { bank ->
                        require(bank.token > 0 && bank.bankId in 0 until MAX_CARRIED_BANKS)
                        b.writeLong(bank.token); b.writeVarInt(bank.bankId)
                        val extension = bank.extension
                        b.writeBoolean(extension != null)
                        if (extension == null) {
                            require(bank.items.size == 27)
                            bank.items.forEach { ItemStack.OPTIONAL_STREAM_CODEC.encode(b, it) }
                        } else {
                            require(bank.items.isEmpty() && extension.generation >= 0 &&
                                (extension.generation > 0 || extension.slots.isEmpty() && extension.metadata.isEmpty()) &&
                                extension.slots.size <= MAX_CARRIED_EXTENSION_SLOTS &&
                                extension.metadata.size <= ServerModuleSlots.MAX_METADATA_BYTES &&
                                validSlotPartitions(extension.slots.map { it.slot }))
                            b.writeCarriedDescriptor(extension.descriptor)
                            b.writeLong(extension.generation)
                            b.writeByteArray(extension.metadata)
                            b.writeVarInt(extension.slots.size)
                            extension.slots.forEach { slot -> b.writeEnum(slot.role); b.writeCell(slot.slot) }
                        }
                    }
                    require(v.stock.dynamicGroups.size <= ServerModuleSlots.MAX_GROUPS &&
                        v.stock.dynamicGroups.map { it.moduleType }.distinct().size == v.stock.dynamicGroups.size)
                    b.writeVarInt(v.stock.dynamicGroups.size)
                    v.stock.dynamicGroups.forEach { group ->
                        require(!group.moduleType.startsWith(CARRIED_DYNAMIC_PREFIX) &&
                            group.generation > 0 && group.slots.size <= ServerModuleSlots.MAX_SLOTS_PER_GROUP &&
                            group.metadata.size <= ServerModuleSlots.MAX_METADATA_BYTES && validSlotPartitions(group.slots))
                        b.writeDynamicKey(group.moduleType); b.writeLong(group.generation); b.writeByteArray(group.metadata)
                        b.writeVarInt(group.slots.size)
                        group.slots.forEach { b.writeCell(it) }
                    }
                },
                { b ->
                    val host = b.readVarInt(); val seq = b.readLong(); val status = b.readVarInt(); val native = b.readVarInt()
                    val epoch = b.readLong(); val revision = b.readLong(); val cursor = ItemStack.OPTIONAL_STREAM_CODEC.decode(b)
                    val owner = b.readUUID(); val playerInventory = List(41) { ItemStack.OPTIONAL_STREAM_CODEC.decode(b) }
                    val count = b.readVarInt(); require(count in 0..MAX_CARRIED_BANKS)
                    val banks = List(count) {
                        val token = b.readLong(); val bank = b.readVarInt(); require(token > 0 && bank in 0 until MAX_CARRIED_BANKS)
                        if (!b.readBoolean())
                            CarriedBankSnapshot(token, bank, List(27) { ItemStack.OPTIONAL_STREAM_CODEC.decode(b) })
                        else {
                            val descriptor = b.readCarriedDescriptor()
                            val generation = b.readLong(); require(generation >= 0)
                            val metadata = b.readByteArray(ServerModuleSlots.MAX_METADATA_BYTES)
                            val size = b.readVarInt(); require(size in 0..MAX_CARRIED_EXTENSION_SLOTS)
                            require(generation > 0 || size == 0 && metadata.isEmpty())
                            val slots = List(size) {
                                val role = b.readEnum(CarriedSlotRole::class.java)
                                CarriedSlotStock(b.readCell(), role)
                            }
                            require(validSlotPartitions(slots.map { it.slot }))
                            CarriedBankSnapshot(token, bank, emptyList(), CarriedExtensionStock(descriptor, generation, slots, metadata))
                        }
                    }
                    require(banks.map { it.token }.distinct().size == count && banks.map { it.bankId }.distinct().size == count)
                    val groupCount = b.readVarInt(); require(groupCount in 0..ServerModuleSlots.MAX_GROUPS)
                    val groups = List(groupCount) {
                        val module = b.readDynamicKey(); require(!module.startsWith(CARRIED_DYNAMIC_PREFIX))
                        val generation = b.readGeneration()
                        val metadata = b.readByteArray(ServerModuleSlots.MAX_METADATA_BYTES)
                        val size = b.readVarInt(); require(size in 0..ServerModuleSlots.MAX_SLOTS_PER_GROUP)
                        val slots = List(size) { b.readCell() }
                        require(validSlotPartitions(slots))
                        DynamicSlotGroupStock(module, generation, slots, metadata)
                    }
                    require(groups.map { it.moduleType }.distinct().size == groupCount)
                    Snapshot(host, seq, status, native, CarriedStockSnapshot(epoch, revision, cursor, banks, playerInventory, owner, groups))
                })
        }
    }
}

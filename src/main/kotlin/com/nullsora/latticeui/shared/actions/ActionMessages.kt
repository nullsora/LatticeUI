package com.nullsora.latticeui.shared.actions


import net.minecraft.world.inventory.ClickType

/** Cross-end business messages. Endpoint adapters alone choose wire types/codecs. */
interface ActionRequest
interface ActionReply
data class HostInventoryIntent(val containerId: Int, val epoch: Long, val revision: Long, val sequence: Long,
    val tokens: List<Long>, val slot: Int, val button: Int, val action: ClickType, val nativeStateId: Int = 0,
    val collectionScope: List<Long> = emptyList(), val dynamicTarget: DynamicSlotTarget? = null,
    val dynamicCollectionScope: List<DynamicSlotGroupRef> = emptyList(),
    val materialScope: List<Long> = emptyList()) : ActionRequest

package com.nullsora.latticeui.shared.actions

import com.nullsora.latticeui.shared.carried.CarriedExtensionStock
import net.minecraft.world.item.ItemStack
import java.util.UUID

/** Independent stock data. Observation and revision refresh belong to the server action owner. */
data class CarriedStockSnapshot(val epoch: Long, val revision: Long, val cursor: ItemStack,
    val banks: List<CarriedBankSnapshot>, val playerInventory: List<ItemStack>, val owner: UUID,
    val dynamicGroups: List<DynamicSlotGroupStock> = emptyList())
data class CarriedBankSnapshot(val token: Long, val bankId: Int, val items: List<ItemStack>,
    val extension: CarriedExtensionStock? = null)

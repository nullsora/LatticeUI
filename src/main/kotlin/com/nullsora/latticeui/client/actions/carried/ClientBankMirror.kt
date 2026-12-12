package com.nullsora.latticeui.client.actions.carried

import com.nullsora.latticeui.shared.menu.MenuBank
import com.nullsora.latticeui.shared.menu.MenuProjection
import com.nullsora.latticeui.shared.menu.NativeMenuAccess
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.MAX_CARRIED_BANKS
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ShulkerBoxSlot
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** Accepted local grants only; no server state, source writeback or second cursor. */
object ClientBankMirror {
    @JvmStatic fun confirmClientHost(menu: AbstractContainerMenu, epoch: Long) {
        require(epoch > 0)
        NativeMenuAccess.pinNativeSlots(menu)
        val state = NativeMenuAccess.state(menu)
        val mirror = state.clientMirror as? MirrorState ?: MirrorState(menu).also { state.clientMirror = it }
        if (mirror.epoch != epoch) {
            mirror.banks.values.forEach { it.retire() }
            mirror.banks.clear()
            mirror.dynamic.clear()
            mirror.epoch = epoch
        }
        state.projection = mirror
    }
    @JvmStatic fun endClientHost(menu: AbstractContainerMenu) {
        val state = NativeMenuAccess.state(menu)
        val mirror = state.clientMirror as? MirrorState ?: return
        mirror.banks.values.forEach { it.retire() }
        mirror.banks.clear()
        mirror.dynamic.clear()
        mirror.epoch = 0
        if (state.projection === mirror) state.projection = null
        state.clientMirror = null
        (menu as com.nullsora.latticeui.mixin.MenuSlotAccess).`latticeui$resetQuickCraft`()
    }
    @JvmStatic @JvmOverloads fun setClientBank(menu: AbstractContainerMenu, bankId: Int, kind: CarriedKind?, token: Long = 0) {
        if (!NativeMenuAccess.supportsMenu(menu) || bankId !in 0 until MAX_CARRIED_BANKS) return
        require(kind == null || token > 0)
        val mirror = NativeMenuAccess.state(menu).clientMirror as? MirrorState ?: return
        if (mirror.epoch <= 0) return
        if (kind == null) {
            mirror.banks.remove(bankId)?.let { mirror.dynamic.removeCarried(it.token); it.retire() }
            return
        }
        val existing = mirror.banks[bankId]
        if (existing?.token != token) {
            existing?.let { mirror.dynamic.removeCarried(it.token); it.retire() }
            mirror.banks[bankId] = MirrorBank(menu, bankId, kind, token)
        }
    }
    @JvmStatic fun ensureSlots(menu: AbstractContainerMenu) =
        (NativeMenuAccess.state(menu).clientMirror as? MirrorState)?.banks?.isNotEmpty() == true

    internal fun removeClientBank(menu: AbstractContainerMenu, bankId: Int, token: Long, epoch: Long) {
        val mirror = NativeMenuAccess.state(menu).clientMirror as? MirrorState ?: return
        if (mirror.epoch == epoch && mirror.banks[bankId]?.token == token) {
            mirror.banks.remove(bankId)?.retire()
            mirror.dynamic.removeCarried(token)
        }
    }

    internal fun dynamicSlots(menu: AbstractContainerMenu): ClientDynamicSlots? =
        (NativeMenuAccess.state(menu).clientMirror as? MirrorState)?.dynamic

    private class MirrorState(menu: AbstractContainerMenu) : MenuProjection {
        override var epoch = 0L
        override val banks = sortedMapOf<Int, MirrorBank>()
        val dynamic = ClientDynamicSlots(NativeMenuAccess.nativeSlotCount(menu) +
            MAX_CARRIED_BANKS * NativeMenuAccess.SLOT_COUNT)
        override fun dynamicSlot(index: Int): Slot? = dynamic.slot(index)
    }

    private class MirrorBank(menu: AbstractContainerMenu, bankId: Int, val kind: CarriedKind, val token: Long) : MenuBank {
        private var backing: SimpleContainer? = if (kind == CarriedKind.EXTENSION) null else SimpleContainer(27)
        fun retire() { backing = null }
        override fun getContainerSize() = slots.size
        override fun getItem(index: Int) = backing?.getItem(index) ?: ItemStack.EMPTY
        override fun removeItem(index: Int, amount: Int) = backing?.removeItem(index, amount) ?: ItemStack.EMPTY
        override fun removeItemNoUpdate(index: Int) = backing?.removeItemNoUpdate(index) ?: ItemStack.EMPTY
        override fun setItem(index: Int, stack: ItemStack) { backing?.setItem(index, stack) }
        override fun setChanged() { backing?.setChanged() }
        override fun isEmpty() = backing?.isEmpty ?: true
        override fun stillValid(player: Player) = visible
        override fun clearContent() { backing?.clearContent() }
        override val stockIdentity: Any get() = this
        override val visible: Boolean get() = backing != null
        override val slots: List<Slot> = List(if (kind == CarriedKind.EXTENSION) 0 else 27) { local ->
            object : ShulkerBoxSlot(this, local, 8 + local % 9 * 18, 18 + local / 9 * 18) {
                override fun mayPlace(stack: ItemStack) = visible && (kind == CarriedKind.ENDER || super.mayPlace(stack))
                override fun mayPickup(player: Player) = visible && super.mayPickup(player)
            }.also { it.index = NativeMenuAccess.nativeSlotCount(menu) + bankId * 27 + local }
        }
    }
}

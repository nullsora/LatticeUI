package com.nullsora.latticeui.client.actions.carried

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.ModuleTitleDisplay
import com.nullsora.latticeui.client.actions.HostActionQueue
import com.nullsora.latticeui.client.actions.carried.CarriedRequestBarrier.Kind
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.layout.CarriedContainerPosition
import com.nullsora.latticeui.layout.CarriedContainerPresentation
import com.nullsora.latticeui.layout.GridOffset
import com.nullsora.latticeui.layout.LayoutAnchor
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.BatchReady
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.SavedRestoreResult
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.SavedState
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.menu.CarriedContainerSlots
import com.nullsora.latticeui.shared.menu.MenuState
import com.nullsora.latticeui.shared.menu.NativeMenuAccess
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.neoforged.fml.loading.LoadingModList
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

/** Uses the reply, geometry, mirror and FIFO implementations used by both hosts. No woven Screen. */
class CarriedRestoreBatchTest {
    companion object {
        @BeforeAll @JvmStatic fun bootstrap() {
            if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
            SharedConstants.tryDetectVersion()
            Bootstrap.bootStrap()
        }
    }
    @TempDir lateinit var root: Path

    @Test fun `a verified catalog commits once and stock still gates either layout including no room`() {
        for (kind in LayoutKind.entries) for (fits in listOf(true, false)) {
            val f = Fixture(kind, "$fits")
            f.layout.setProtectedBounds(UiRect(108.0, 108.0, 162.0, 63.0))
            if (!fits) f.layout.resize(161, 600)
            val wire = mutableListOf<BatchReady>()
            val inputs = mutableListOf<String>()
            val fifo = HostActionQueue<String>({ f.menu.stateId }, { inputs += it.intent }, {})
            fun accept(): Boolean {
                val pending = f.requests.lookup(7, Kind.SAVED) ?: return false
                return f.requests.settle(pending) {
                    ClientBankMirror.confirmClientHost(f.menu, 81)
                    fifo.bind(81)
                    val settled = requireNotNull(f.batch.commit(f.batch.grants, { !pending.cancelled },
                        prepare = f::prepare, install = f::install, discard = f::discard))
                    wire += requireNotNull(f.batch.confirmation(settled))
                    assertTrue(f.requests.blocks { true }, "the old request owns input until callback/confirmation completes")
                    assertTrue(fifo.waitingStock, "the catalog and confirmation are not stock")
                    assertInstanceOf(CarriedRestoreBatch.Settlement.Placed::class.java, settled).let { placed ->
                        if (fits) {
                            val group = f.tabs.groups.single()
                            assertEquals(f.record.presentation,
                                f.layout.captureCarriedContainerPresentation(group.instanceId)?.copy(window = null))
                        } else assertTrue(f.tabs.groups.isEmpty())
                        f.persistence.finishRestore(placed.views.grants.map { it.source }.toSet())
                    }
                }
            }
            assertTrue(accept())
            assertFalse(accept(), "a replayed reply cannot write the file or confirm inventory again")
            assertFalse(f.requests.blocks { true })
            assertEquals(listOf(BatchReady(7, if (fits) listOf(101L, 104L) else emptyList(), 7, 81)), wire)
            assertEquals(if (fits) 54 else 0, NativeMenuAccess.externalSlots(f.menu).size)
            assertEquals(if (fits) listOf(playerMain(9), playerMain(12)) else emptyList(), f.persistence.presentations.flatMap { it.sources })
            fifo.submit("native")
            assertFalse(fifo.receive(HostActionQueue.Receipt(80, 4, 0, f.menu.stateId, 0)) {})
            assertTrue(inputs.isEmpty())
            assertTrue(fifo.receive(HostActionQueue.Receipt(81, 1, 0, f.menu.stateId, 0)) {})
            assertEquals(listOf("native"), inputs)
        }
    }

    @Test fun `same public host with unsupported geometry declines two grants with one empty confirmation and keeps its catalog`() {
        val f = Fixture(LayoutKind.SHARED_OVERLAY, "unsupported")
        val wire = mutableListOf<BatchReady>()
        val fifo = HostActionQueue<String>({ f.menu.stateId }, {}, {})
        val request = requireNotNull(f.requests.lookup(7, Kind.SAVED))
        assertTrue(f.requests.settle(request) {
            ClientBankMirror.confirmClientHost(f.menu, 81)
            fifo.bind(81)
            val declined = f.batch.commit(f.batch.grants, { f.requests.pending === request },
                prepare = { null }, // The host stayed qualified; only its native geometry cannot project the batch.
                install = { fail<Unit>("no geometry may not install $it") },
                discard = { fail<Unit>("no bank was installed") })
            assertEquals(CarriedRestoreBatch.Settlement.Declined, declined)
            wire += requireNotNull(f.batch.confirmation(requireNotNull(declined)))
        })
        assertEquals(listOf(BatchReady(7, emptyList(), 7, 81)), wire)
        assertNull(f.requests.lookup(7, Kind.SAVED))
        assertTrue(fifo.waitingStock)
        assertTrue(fifo.receive(HostActionQueue.Receipt(81, 1, 0, f.menu.stateId, 0)) {})
        assertFalse(fifo.waitingStock)
        assertEquals(listOf(f.record), f.persistence.presentations)
        assertTrue(NativeMenuAccess.externalSlots(f.menu).isEmpty())
    }

    @Test fun `retiring during an owned reply closes the old barrier only after rollback and never abandons an already arrived reply`() {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind, "retired")
            val request = requireNotNull(f.requests.lookup(7, Kind.SAVED))
            ClientBankMirror.confirmClientHost(f.menu, 81)
            val installed = mutableListOf<Long>()
            assertTrue(f.requests.settle(request) {
                val stale = f.batch.commit(f.batch.grants, { !request.cancelled }, f::prepare, install = {
                    f.install(it)
                    installed += it.token
                    f.requests.retire(request.id) // Owner retired from inside the reply.
                    assertTrue(f.requests.blocks { true })
                    assertFalse(f.requests.start(8, Kind.SAVED, Any()))
                    assertFalse(f.requests.settle(request) { fail<Unit>("the reply is already being settled") })
                }, discard = f::discard)
                assertNull(stale, "a changed owner cannot confirm the stale batch")
                assertTrue(NativeMenuAccess.externalSlots(f.menu).isEmpty())
                assertTrue(f.tabs.accesses.isEmpty())
            })
            assertEquals(listOf(101L), installed, "do not install a second bank after reentrant retirement")
            assertEquals(listOf(f.record), f.persistence.presentations, "a rejected reply cannot prune the saved group")
            assertFalse(f.requests.blocks { true }, "the fresh host must not wait for another copy of a settled reply")
            assertTrue(f.requests.start(8, Kind.SAVED, Any()))
        }
    }

    @Test fun `an abandoned reply cannot settle a successor with the same request address after an environment reset`() {
        val requests = CarriedRequestBarrier<Any>()
        assertTrue(requests.start(7, Kind.SAVED, Any()))
        val old = requireNotNull(requests.lookup(7, Kind.SAVED))
        old.sent = true
        requests.retire(7)
        assertTrue(requests.blocks { true }, "an actually outstanding old request still blocks on its connection")
        assertTrue(requests.settle(old) {
            requests.clear()
            assertTrue(requests.start(7, Kind.SAVED, Any()))
        })
        assertNotSame(old, requests.lookup(7, Kind.SAVED))
        assertTrue(requests.blocks { true })
    }

    private inner class Fixture(kind: LayoutKind, name: String) {
        private val store = LayoutStore(root.resolve("${kind.name}-$name"))
        val layout = store.open(LayoutEnvironment.multiplayer("reply.example"), kind, listOf(ModuleType.CARRIED_SHULKER), UUID(0, 27))
            .also { it.resize(900, 600) }
        val tabs = CarriedContainerTabs(layout)
        val record = CarriedGroupPresentation(listOf(playerMain(9), playerMain(11), playerMain(12)), playerMain(11),
            CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
                CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(12, 12)), "default", ModuleTitleDisplay.ALWAYS))
        init { assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(record))) }
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
        private val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
        val requests = CarriedRequestBarrier<Any>().apply {
            check(start(7, Kind.SAVED, Any()))
            pending!!.sent = true
        }
        val batch = CarriedRestoreBatch(SavedState(7, listOf(
            SavedRestoreResult(playerMain(12), 101, 0, CarriedKind.SHULKER, 0),
            SavedRestoreResult(playerMain(9), 104, 0, CarriedKind.SHULKER, 1),
            SavedRestoreResult(playerMain(11), 0, 4, CarriedKind.SHULKER, -1),
        ), epoch = 81, containerId = 7))
        val menu: AbstractContainerMenu = object : AbstractContainerMenu(null, 7), CarriedContainerSlots {
            private val access = MenuState()
            init { addSlot(Slot(SimpleContainer(1), 0, 8, 8)) }
            override fun `latticeui$carriedAccess`() = access
            override fun quickMoveStack(player: Player, slot: Int) = ItemStack.EMPTY
            override fun stillValid(player: Player) = true
        }

        fun prepare(grants: List<State>) =
            transaction.prepareRestore(grants, { if (it == playerMain(11)) null else ItemStack(Items.BLUE_SHULKER_BOX) }, { true })

        fun install(grant: State) =
            ClientBankMirror.setClientBank(menu, grant.bankId, grant.kind, grant.token)

        fun discard(grant: State) =
            ClientBankMirror.removeClientBank(menu, grant.bankId, grant.token, grant.epoch)
    }
}

package com.nullsora.latticeui.client.session


import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.*
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction.OpenRequest
import net.neoforged.fml.loading.LoadingModList
import org.junit.jupiter.api.BeforeAll
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** Actual shared presentation seam and file bookkeeping, not a simulated authority owner. */
class CarriedPresentationTransactionTest {
    companion object {
        @BeforeAll @JvmStatic fun bootstrap() {
            if (LoadingModList.get() == null) LoadingModList.of(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
            SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        }
    }
    @TempDir lateinit var root: Path
    private val player = UUID.fromString("00000000-0000-0000-0000-000000000027")

    /** All rollback probes cross the same matching seam used by the production adapters. */
    private fun prepare(transaction: CarriedPresentationTransaction, placement: CarriedContainerPlacement, grant: State,
        live: () -> Boolean = { true }, noRoom: () -> Unit = {}) : com.nullsora.latticeui.client.actions.carried.PreparedCarriedView {
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        val stack = ItemStack(if (grant.kind == CarriedKind.ENDER) Items.ENDER_CHEST else Items.SHULKER_BOX)
        val request = OpenRequest(grant.requestId, grant.sourceInventoryIndex, stack.copy(), grant.kind, placement)
        return requireNotNull(transaction.prepare(grant, false, { stack }, { request }, live, noRoom))
    }

    @Test fun `ordinary candidate matches current request and source at prepare commit and visible without expanding early`() {
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        for (change in listOf("request", "source", "geometry", "protection", "cancellation", "owner")) {
            val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(1000, 800) }
            val bindings = linkedMapOf<String, State>()
            val persistence = LayoutPresentationPersistence(layout, { null }, { bindings[it]?.sourceInventoryIndex })
            val transaction = CarriedPresentationTransaction(layout, persistence, bindings, {}, {})
            var stack = ItemStack(Items.SHULKER_BOX)
            val grant = State(1, 2, 4, 0)
            var request = OpenRequest(1, 4, stack.copy(), CarriedKind.SHULKER, layout.planCarriedContainerOpen(true)!!)
            var available = true
            fun prepare() = transaction.prepare(grant, false, { stack }, { request }, { available }, {})
            assertNull(transaction.prepare(grant.copy(requestId = 99), false, { stack }, { request }, { true }, {}))
            assertNull(transaction.prepare(grant.copy(sourceInventoryIndex = 36), false, { stack }, { request }, { true }, {}))
            val before = requireNotNull(prepare())
            assertTrue(bindings.isEmpty()); assertFalse(before.visible())
            fun change() { when (change) {
                "request" -> request = request.copy(requestId = 3)
                "source" -> stack = ItemStack(Items.BLUE_SHULKER_BOX)
                else -> available = false // Adapter owns these native facts, not the common matching rule.
            } }
            change()
            assertFalse(before.commit(), "$change after prepare cannot activate")
            before.rollback(); before.rollback(); assertTrue(bindings.isEmpty())
            stack = ItemStack(Items.SHULKER_BOX); available = true
            request = request.copy(requestId = 1, stack = stack.copy())
            val after = requireNotNull(prepare())
            assertTrue(after.commit()); assertTrue(after.visible())
            change(); assertFalse(after.visible(), "$change after commit must fail final presentation check")
            after.rollback(); assertTrue(bindings.isEmpty())
            layout.close()
        }
    }

    @Test fun `restore uses matching saved records accepts only current sources and rejects changed records before commit`() {
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        val layout = LayoutSession(LayoutKind.BACKPACK).also { it.resize(1000, 800) }
        val old = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
        val store = LayoutStore(root)
        val record = layout.captureCarriedContainerPresentation(old.instanceId)!!
        // A real scoped store is needed for persisted restore preferences.
        val scope = LayoutEnvironment.multiplayer("restore.example")
        val scoped = store.open(scope, LayoutKind.BACKPACK, playerId = player).also { it.resize(1000, 800) }
        assertTrue(store.saveCarriedContainerPresentationsEdit(scoped, listOf(CarriedContainerSourcePresentation(4, record))))
        val bindings = linkedMapOf<String, State>()
        val persistence = LayoutPresentationPersistence(scoped, { store }, { bindings[it]?.sourceInventoryIndex })
        val transaction = CarriedPresentationTransaction(scoped, persistence, bindings, {}, {})
        val grant = State(1, 2, 4, 0)
        val sources = mutableMapOf(4 to ItemStack(Items.SHULKER_BOX))
        fun prepare(state: State) = transaction.prepare(state, true, { sources[it] }, { null }, { true }, {})
        assertNull(prepare(grant.copy(sourceInventoryIndex = 5)), "missing source/record is rejected, not guessed")
        assertNull(prepare(grant.copy(kind = CarriedKind.ENDER)), "wrong record/source kind")
        val candidate = requireNotNull(prepare(grant))
        assertTrue(bindings.isEmpty())
        persistence.forgetPresentation(4)
        assertFalse(candidate.commit(), "a removed restore record must not be resurrected")
        candidate.rollback()
        assertTrue(store.saveCarriedContainerPresentationsEdit(scoped, listOf(CarriedContainerSourcePresentation(4, record))))
        // Reopen reads the saved record; a second catalog item still cannot borrow this source.
        val reopened = LayoutPresentationPersistence(scoped, { store }, { bindings[it]?.sourceInventoryIndex })
        val next = CarriedPresentationTransaction(scoped, reopened, bindings, {}, {}).prepare(grant, true, { sources[it] }, { null }, { true }, {})!!
        assertTrue(next.commit()); assertTrue(next.visible())
        sources[4] = ItemStack.EMPTY
        assertFalse(next.visible()); next.rollback()
        scoped.close(); layout.close()
    }

    @Test fun `failed presentation save keeps local candidate and rollback restores only its own saved preference`() {
        val scope = LayoutEnvironment.multiplayer("save-failure.example")
        val store = LayoutStore(root)
        val layout = store.open(scope, LayoutKind.BACKPACK, playerId = player).also { it.resize(1000, 800) }
        val old = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
        val record = CarriedContainerSourcePresentation(4, layout.captureCarriedContainerPresentation(old.instanceId)!!)
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(record)))
        layout.endCarriedContainer(old.instanceId, false)
        val bindings = linkedMapOf<String, State>()
        val persistence = LayoutPresentationPersistence(layout, { store }, { bindings[it]?.sourceInventoryIndex })
        val transaction = CarriedPresentationTransaction(layout, persistence, bindings, {}, {})
        val grant = State(1, 2, 4, 0)
        val candidate = prepare(transaction, layout.planCarriedContainerOpen(false)!!, grant)
        val path = store.presentationPath(scope, player)
        FileChannel.open(path.resolveSibling("${path.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertTrue(candidate.commit(), "passive preference save failure does not reject the local activation")
                assertTrue(candidate.visible())
                assertNotEquals(record.presentation, persistence.presentation(4))
                candidate.rollback(); candidate.rollback()
                assertTrue(bindings.isEmpty())
                assertEquals(record.presentation, persistence.presentation(4))
            }
        }
        val reopened = LayoutStore(root)
        assertEquals(listOf(record), reopened.carriedContainerPresentations(reopened.open(scope, LayoutKind.BACKPACK, playerId = player)))
        layout.close()
    }

    @Test fun `both layouts rollback only their candidate and restore deduplicated records without losing a later grant`() {
        for (kind in LayoutKind.entries) {
            val store = LayoutStore(root.resolve(kind.name))
            val scope = LayoutEnvironment.multiplayer("presentation.example")
            val layout = store.open(scope, kind, playerId = player).also { it.resize(1000, 800) }
            val old = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
            val original = layout.captureCarriedContainerPresentation(old.instanceId)!!
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedContainerSourcePresentation(12, original))))
            assertTrue(layout.endCarriedContainer(old.instanceId, false))
            val bindings = linkedMapOf<String, State>()
            val persistence = LayoutPresentationPersistence(layout, { store }, { bindings[it]?.sourceInventoryIndex })
            var changes = 0
            var rebuilds = 0
            val transaction = CarriedPresentationTransaction(layout, persistence, bindings, { changes++ }, { rebuilds++ })
            val grant = State(1, 2, 4, 0, CarriedKind.ENDER, 0, 7, 9)
            var live = true
            val candidate = prepare(transaction, layout.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!,
                grant, { live }, { fail<Unit>("placement must fit") })
            assertTrue(bindings.isEmpty(), "preparation does not expand or authorize anything")
            assertFalse(candidate.visible())
            assertTrue(candidate.commit())
            assertFalse(candidate.commit(), "one prepared transaction cannot activate twice")
            assertTrue(candidate.visible())
            assertNull(persistence.presentation(12))
            val later = grant.copy(requestId = 3, token = 4, sourceInventoryIndex = 23, kind = CarriedKind.SHULKER, bankId = 1)
            val sibling = prepare(transaction, layout.planCarriedContainerOpen(false)!!, later)
            assertTrue(sibling.commit())
            val siblingId = bindings.entries.single { it.value === later }.key
            val expectedLater = persistence.presentation(23)
            live = false
            assertFalse(candidate.visible(), "the host's current gate still owns visibility")
            candidate.rollback()
            assertEquals(mapOf(siblingId to later), bindings)
            assertTrue(sibling.visible())
            assertEquals(original, persistence.presentation(12))
            assertNull(persistence.presentation(4))
            assertEquals(expectedLater, persistence.presentation(23))
            val counts = changes to rebuilds
            candidate.rollback()
            assertEquals(counts, changes to rebuilds, "rollback settles once")
            val reload = LayoutStore(root.resolve(kind.name))
            assertEquals(persistence.presentations, reload.carriedContainerPresentations(reload.open(scope, kind, playerId = player)))
            layout.close()
        }
    }

    @Test fun `reentrant replacement and rebuild failure never let an older transaction revoke a newer binding or record`() {
        for (kind in LayoutKind.entries) {
            val layout = LayoutSession(kind).also { it.resize(1000, 800) }
            val bindings = linkedMapOf<String, State>()
            val persistence = LayoutPresentationPersistence(layout, { null }, { bindings[it]?.sourceInventoryIndex })
            var failRebuild = true
            val transaction = CarriedPresentationTransaction(layout, persistence, bindings, {}, {
                if (failRebuild) { failRebuild = false; error("rebuild fixture") }
            })
            val grant = State(1, 2, 4, 0)
            val candidate = prepare(transaction, layout.planCarriedContainerOpen(true)!!, grant)
            assertThrows(IllegalStateException::class.java) { candidate.commit() }
            val id = bindings.keys.single()
            val replacement = grant.copy(token = 3)
            bindings[id] = replacement
            persistence.recordActivation(id, 4)
            val newRecord = persistence.presentation(4)
            candidate.rollback()
            assertSame(replacement, bindings[id])
            assertNotNull(layout.instanceById(id), "old rollback does not remove a replacement's layout instance")
            assertEquals(newRecord, persistence.presentation(4))
            assertFalse(candidate.visible())
            layout.close()
        }
    }
}

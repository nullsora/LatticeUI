package com.nullsora.latticeui.client.session


import com.google.gson.JsonParser
import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.carried.ClientCarriedContainers
import com.nullsora.latticeui.api.client.carried.ClientCarriedPresentation
import com.nullsora.latticeui.shared.carried.CarriedDescriptor
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.CarriedGroupPresentation
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.layout.*
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import com.nullsora.latticeui.shared.carried.SourceAddress
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Files
import java.util.UUID
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction.OpenRequest
import com.nullsora.latticeui.client.session.CarriedContainerTabs.MoveDestination
import com.nullsora.latticeui.client.session.CarriedContainerTabs.MoveSource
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

    @Test fun `scrolling page groups match family and display rather than total capacity`() {
        val family = ResourceLocation.parse("test:scrolling_tabs")
        val compact = ResourceLocation.parse("test:compact")
        val standard = ResourceLocation.parse("test:standard")
        val fallback = ResourceLocation.parse("test:fallback")
        val typeId = "test:scrolling_tabs"
        val contexts = LayoutKind.entries.toSet()
        val standardSize = ModuleGridSize(19, 10)
        val builder = ModuleRegistry.Builder()
        builder.register(ModuleDefinition(typeId, typeId, contexts, InstancePolicy.MULTIPLE, listOf(
            DisplayVariant("standard", typeId, FootprintSpec.Resizable(ModuleGridSize(13, 6), ModuleGridSize(33, 20),
                ModuleGridSize(2, 2), standardSize)),
            DisplayVariant("fallback", typeId, FootprintSpec.Fixed(ModuleGridSize(25, 12))),
        ), carried = true))
        ClientCarriedContainers.register(family, typeId, { _, _ -> false }, mapOf(
            compact to ClientCarriedPresentation(setOf("standard")) { null },
            standard to ClientCarriedPresentation(setOf("standard", "fallback")) { null },
            fallback to ClientCarriedPresentation(setOf("fallback")) { null },
        ))
        val registry = builder.freeze()
        val type = requireNotNull(registry.find(typeId))
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY, registry).also { it.resize(1400, 1000) }
        val tabs = CarriedContainerTabs(layout)
        fun page(token: Long, kind: CarriedKind, display: ModuleType): CarriedPageId {
            val view = layout.activateCarriedContainer(layout.planCarriedContainerOpen(type = display)!!)!!
            return requireNotNull(tabs.activate(view.instanceId, State(token, token, playerMain(token.toInt()), 0, kind,
                descriptor = CarriedDescriptor(family, standard).takeIf { kind == CarriedKind.EXTENSION })))
        }
        val short = page(1, CarriedKind.EXTENSION, type)
        val tall = page(2, CarriedKind.EXTENSION, type)
        val shulker = page(3, CarriedKind.SHULKER, ModuleType.CARRIED_SHULKER)
        tabs.updateViewport(short, CarriedDescriptor(family, compact), 1, 28, 1)
        tabs.updateViewport(tall, CarriedDescriptor(family, standard), 1, 81, 2)
        val original = tabs.groupForPage(short)!!.instanceId
        layout.setMode(LayoutMode.EDIT)
        assertNull(tabs.previewMove(MoveSource.Page(shulker), MoveDestination.Insert(original, 1)))
        val merge = requireNotNull(tabs.previewMove(MoveSource.Page(tall), MoveDestination.Insert(original, 1)))
        assertTrue(tabs.commitMove(merge, { true }))
        assertFalse(layout.setVariant(original, "fallback"), "the background page must also support the candidate")
        assertTrue(layout.resizeModule(original, 117, 90))
        layout.setMode(LayoutMode.USE)
        assertTrue(tabs.scroll(original, -100.0, busy = false))
        assertEquals(9, tabs.viewport(tall)?.row, "six columns and a partial last row")
        layout.setMode(LayoutMode.EDIT)
        assertTrue(layout.resizeModule(original, 171, 90))
        assertEquals(4, tabs.viewport(tall)?.row)
        assertEquals(listOf(short, tall), tabs.group(original)?.pages)
        layout.setMode(LayoutMode.USE)
        assertTrue(tabs.scroll(original, 100.0, busy = false))
        assertFalse(tabs.scroll(original, -1.0, busy = true))
        assertTrue(tabs.scroll(original, -5.0, busy = false))
        assertEquals(4, tabs.viewport(tall)?.row)
        assertTrue(tabs.updateViewport(tall, CarriedDescriptor(family, standard), 2, 47, 2))
        assertEquals(1, tabs.viewport(tall)?.row, "capacity shrinks without changing the display")
        tabs.markViewportUnavailable(tall)
        assertNull(tabs.viewport(tall))
        assertFalse(tabs.scroll(original, -1.0, busy = false))
        assertFalse(tabs.updateViewport(tall, CarriedDescriptor(family, standard), 2, 47, 2),
            "the structure retired by an unavailable receipt cannot resume")
        assertTrue(tabs.updateViewport(tall, CarriedDescriptor(family, standard), 3, 47, 2))
        assertFalse(tabs.updateViewport(tall, CarriedDescriptor(family, fallback), 1, 100, 2))
        assertEquals(original, tabs.groupForPage(tall)?.instanceId, "old structure has no effect")
        assertTrue(tabs.select(short) { true })
        assertTrue(tabs.select(tall) { true })
        assertEquals(0, tabs.viewport(tall)?.row)
        val saved = CarriedGroupPresentation(listOf(tabs.page(short)!!.source, tabs.page(tall)!!.source),
            tabs.page(tall)!!.source, layout.captureCarriedContainerPresentation(original)!!)
        val originalBounds = layout.visibleModuleViews.single { it.instanceId == original }.displayBounds
        assertTrue(tabs.updateViewport(tall, CarriedDescriptor(family, fallback), 4, 100, 2))
        assertNotEquals(original, tabs.groupForPage(tall)?.instanceId)
        assertEquals(originalBounds, layout.visibleModuleViews.single { it.instanceId == original }.displayBounds)

        val fresh = LayoutSession(LayoutKind.SHARED_OVERLAY, registry).also { it.resize(1400, 1000) }
        val restored = CarriedContainerTabs(fresh)
        val surviving = tabs.page(short)!!.copy(token = 21L, epoch = 3L)
        assertEquals(listOf(surviving), restored.restore(listOf(saved), listOf(CarriedContainerTabs.Page(surviving, null))) {})
        val freshGroup = restored.groups.single()
        assertEquals(listOf(CarriedPageId(3L, 21L)), freshGroup.pages)
        assertEquals(freshGroup.pages.single(), freshGroup.current)
        assertEquals(saved.presentation, fresh.captureCarriedContainerPresentation(freshGroup.instanceId))

        val narrow = LayoutSession(LayoutKind.SHARED_OVERLAY, registry).also { it.resize(1400, 1000) }
        val constrained = CarriedContainerTabs(narrow)
        val returning = tabs.page(tall)!!.copy(token = 22L, epoch = 3L)
        val grants = listOf(surviving, returning)
        assertEquals(grants, constrained.restore(listOf(saved), grants.map { CarriedContainerTabs.Page(it, null) }) {})
        val group = constrained.groups.single()
        val bounds = narrow.visibleModuleViews.single { it.instanceId == group.instanceId }.displayBounds!!
        narrow.setProtectedRegions(listOf(
            UiRect(0.0, 0.0, 1400.0, bounds.top),
            UiRect(0.0, bounds.bottom, 1400.0, 1000.0 - bounds.bottom),
            UiRect(0.0, bounds.top, bounds.left, bounds.height),
            UiRect(bounds.right, bounds.top, 1400.0 - bounds.right, bounds.height),
        ))
        narrow.toggleWindowsHidden()
        assertTrue(constrained.updateViewport(group.current, CarriedDescriptor(family, fallback), 4, 100, 2) {
            fail<Unit>("native advice cannot prevent a compatible page from detaching")
        })
        assertEquals(grants, constrained.accesses.values.toList())
        assertEquals(2, narrow.taskbarModuleViews.size)
        assertTrue(constrained.eligibleTokens(true).isEmpty())
        narrow.toggleWindowsHidden()
        assertEquals(bounds, narrow.visibleModuleViews.single { it.instanceId == group.instanceId }.displayBounds)
        assertTrue(fresh.minimizeModule(freshGroup.instanceId))
        fresh.resize(40, 40)
        assertTrue(restored.updateViewport(freshGroup.current, CarriedDescriptor(family, fallback), 5, 100, 2))
        assertTrue(fresh.taskbarModuleViews.single().isMinimized)
        assertEquals("fallback", fresh.taskbarModuleViews.single().variantId)
        assertEquals(listOf(surviving), restored.accesses.values.toList())
        assertTrue(restored.eligibleTokens(true).isEmpty())
    }

    /** All rollback probes cross the same matching seam used by the production adapters. */
    private fun prepare(transaction: CarriedPresentationTransaction, placement: CarriedContainerPlacement, grant: State,
        live: () -> Boolean = { true }, noRoom: () -> Unit = {}) : com.nullsora.latticeui.client.actions.carried.PreparedCarriedView {
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        val stack = ItemStack(if (grant.kind == CarriedKind.ENDER) Items.ENDER_CHEST else Items.SHULKER_BOX)
        val request = OpenRequest(grant.requestId, grant.source, stack.copy(), grant.kind, placement)
        return requireNotNull(transaction.prepareOpen(grant, { stack }, { request }, live, noRoom))
    }

    @Test fun `ordinary candidate matches current request and source at prepare commit and visible without expanding early`() {
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap()
        for (change in listOf("request", "source", "geometry", "protection", "cancellation", "owner")) {
            val layout = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(1000, 800) }
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { null }, tabs)
            val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
            var stack = ItemStack(Items.SHULKER_BOX)
            val grant = State(1, 2, playerMain(4), 0)
            var request = OpenRequest(1, grant.source, stack.copy(), CarriedKind.SHULKER, layout.planCarriedContainerOpen(true)!!)
            var available = true
            fun prepare() = transaction.prepareOpen(grant, { stack }, { request }, { available }, {})
            assertNull(transaction.prepareOpen(grant.copy(requestId = 99), { stack }, { request }, { true }, {}))
            assertNull(transaction.prepareOpen(grant.copy(source = grant.source.copy(position = 36)), { stack }, { request }, { true }, {}))
            assertNull(transaction.prepareOpen(grant.copy(source = playerMain(5)), { stack }, { request }, { true }, {}))
            val unknown = grant.source.copy(domain = ResourceLocation.parse("example:unregistered"))
            assertNull(transaction.prepareOpen(grant.copy(source = unknown), { stack }, { request }, { true }, {}))
            val before = requireNotNull(prepare())
            assertTrue(tabs.accesses.isEmpty()); assertFalse(before.visible())
            fun change() { when (change) {
                "request" -> request = request.copy(requestId = 3)
                "source" -> stack = ItemStack(Items.BLUE_SHULKER_BOX)
                else -> available = false // Adapter owns these native facts, not the common matching rule.
            } }
            change()
            assertFalse(before.commit(), "$change after prepare cannot activate")
            before.rollback(); before.rollback(); assertTrue(tabs.accesses.isEmpty())
            stack = ItemStack(Items.SHULKER_BOX); available = true
            request = request.copy(requestId = 1, stack = stack.copy())
            val after = requireNotNull(prepare())
            assertTrue(after.commit()); assertTrue(after.visible())
            change(); assertFalse(after.visible(), "$change after commit must fail final presentation check")
            after.rollback(); assertTrue(tabs.accesses.isEmpty())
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
        assertTrue(store.saveCarriedContainerPresentationsEdit(scoped, listOf(CarriedGroupPresentation(playerMain(4), record))))
        val tabs = CarriedContainerTabs(scoped)
        val persistence = LayoutPresentationPersistence(scoped, { store }, tabs)
        val transaction = CarriedPresentationTransaction(scoped, persistence, tabs)
        val grant = State(1, 2, playerMain(4), 0, epoch = 2)
        val sources = mutableMapOf(playerMain(4) to ItemStack(Items.SHULKER_BOX), playerMain(5) to ItemStack(Items.SHULKER_BOX))
        fun prepare(state: State) = transaction.prepareRestore(listOf(state), { sources[it] }, { true })
        assertTrue(prepare(grant.copy(source = playerMain(5))).commit().grants.isEmpty(), "missing record is rejected, not guessed")
        assertTrue(prepare(grant.copy(kind = CarriedKind.ENDER)).commit().grants.isEmpty(), "wrong source kind")
        val candidate = prepare(grant)
        assertTrue(tabs.accesses.isEmpty())
        persistence.forgetPresentation(playerMain(4))
        assertTrue(candidate.commit().grants.isEmpty(), "a removed restore record must not be resurrected")
        candidate.rollback()
        assertTrue(store.saveCarriedContainerPresentationsEdit(scoped, listOf(CarriedGroupPresentation(playerMain(4), record))))
        // Reopen reads the saved record; a second catalog item still cannot borrow this source.
        val reopened = LayoutPresentationPersistence(scoped, { store }, tabs)
        val next = CarriedPresentationTransaction(scoped, reopened, tabs)
        val stale = next.prepareRestore(listOf(grant), { sources[it] }, { true })
        sources[playerMain(4)] = ItemStack.EMPTY
        assertTrue(stale.commit().grants.isEmpty(), "the source must still match at commit")
        sources[playerMain(4)] = ItemStack(Items.SHULKER_BOX)
        val unknown = grant.copy(token = 3, source = grant.source.copy(domain = ResourceLocation.parse("example:unregistered")))
        val fresh = next.prepareRestore(listOf(unknown, grant), {
            assertNotEquals(unknown.source, it, "an unregistered domain is not resolved even at the same position")
            sources[it]
        }, { true })
        assertEquals(listOf(grant), fresh.commit().grants)
        assertTrue(fresh.commit().grants.isEmpty(), "a prepared catalog settles at most once")
        fresh.rollback()
        assertTrue(tabs.accesses.isEmpty())
        scoped.close(); layout.close()
    }

    @Test fun `a missing domain or invalid address in the stored group leaves its valid sibling pages restorable`() {
        for (kind in LayoutKind.entries) for (position in listOf("unknown-domain", "out-of-range")) {
            val store = LayoutStore(root.resolve("${kind.name}-$position"))
            val scope = LayoutEnvironment.multiplayer("partial-address.example")
            val layout = store.open(scope, kind, playerId = player).also { it.resize(1200, 900) }
            val group = CarriedGroupPresentation(listOf(playerMain(9), playerMain(10), playerMain(11)), playerMain(10),
                CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
                    CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(6, 6)), "default", ModuleTitleDisplay.ALWAYS))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(group)))
            val file = store.presentationPath(scope, player, kind)
            val document = JsonParser.parseString(Files.readString(file)).asJsonObject
            val stored = document.getAsJsonArray("groups").single().asJsonObject
            val unavailable = stored.getAsJsonObject("selectedSource").deepCopy()
            if (position == "unknown-domain") unavailable.addProperty("domain", "example:unavailable")
            else unavailable.addProperty("position", 36)
            stored.getAsJsonArray("sources").set(1, unavailable)
            stored.add("selectedSource", unavailable)
            val originalBytes = document.toString()
            Files.writeString(file, originalBytes)

            val reload = LayoutStore(file.parent)
            val next = reload.open(scope, kind, playerId = player).also { it.resize(1200, 900) }
            val tabs = CarriedContainerTabs(next)
            val persistence = LayoutPresentationPersistence(next, { reload }, tabs)
            val transaction = CarriedPresentationTransaction(next, persistence, tabs)
            val grants = listOf(State(1, 2, playerMain(9), 0, epoch = 4), State(1, 3, playerMain(11), 0, bankId = 1, epoch = 4))
            val result = transaction.prepareRestore(grants, { ItemStack(Items.SHULKER_BOX) }, { true }).commit()
            assertEquals(grants, result.grants, "unavailable $position is not a failure of its valid sibling pages")
            val restored = tabs.groups.single()
            assertEquals(listOf(CarriedPageId(4, 2), CarriedPageId(4, 3)), restored.pages)
            assertEquals(CarriedPageId(4, 3), restored.current, "the selected missing page falls back to its right neighbor")
            assertEquals(originalBytes, Files.readString(file), "reading and activating does not rewrite the user's file")
        }
    }

    @Test fun `a tentative open never writes and a confirmed open remains available after a preference write fails`() {
        val scope = LayoutEnvironment.multiplayer("save-failure.example")
        val store = LayoutStore(root)
        val layout = store.open(scope, LayoutKind.BACKPACK, playerId = player).also { it.resize(1000, 800) }
        val old = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
        val record = CarriedGroupPresentation(playerMain(4), layout.captureCarriedContainerPresentation(old.instanceId)!!)
        assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(record)))
        layout.endCarriedContainer(old.instanceId, false)
        val tabs = CarriedContainerTabs(layout)
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
        val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
        val grant = State(1, 2, playerMain(4), 0)
        val candidate = prepare(transaction, layout.planCarriedContainerOpen(false)!!, grant)
        val path = store.presentationPath(scope, player)
        FileChannel.open(path.resolveSibling("${path.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertTrue(candidate.commit())
                assertEquals(record.presentation, persistence.presentation(playerMain(4)), "tentative activation never rewrites the old preference")
                assertTrue(candidate.visible())
                assertFalse(persistence.rememberOpen(grant))
                assertNotEquals(record.presentation, persistence.presentation(playerMain(4)))
                assertTrue(candidate.visible(), "passive preference save failure does not revoke a confirmed open")
            }
        }
        val reopened = LayoutStore(root)
        assertEquals(listOf(record), reopened.carriedContainerPresentations(reopened.open(scope, LayoutKind.BACKPACK, playerId = player)))
        layout.close()
    }

    @Test fun `closing a whole group leaves only one display preference and only a fresh settled manual open consumes it`() {
        for (kind in LayoutKind.entries) {
            val store = LayoutStore(root.resolve(kind.name))
            val scope = LayoutEnvironment.multiplayer("title-closed.example")
            val type = ModuleType.CARRIED_SHULKER
            val layout = store.open(scope, kind, listOf(type), player).also { it.resize(1200, 900) }
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
            val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
            val first = State(1, 2, playerMain(4), 0, epoch = 1)
            val second = State(2, 3, playerMain(9), 0, bankId = 1, epoch = 1)
            fun open(grant: State) {
                val opened = prepare(transaction, layout.planCarriedContainerOpen(true)!!, grant)
                assertNull(opened.settle, "normal receipt uses the original best-effort preference save")
                assertTrue(opened.commit())
                assertTrue(persistence.rememberOpen(grant))
            }
            open(first)
            open(second)
            val target = tabs.groupForPage(CarriedPageId(1, 3))!!.instanceId
            layout.setMode(LayoutMode.EDIT)
            val move = tabs.previewMove(MoveSource.Page(CarriedPageId(1, 2)), MoveDestination.Insert(target, 1))!!
            assertTrue(tabs.commitMove(move, persistence::saveCarriedTabEdit))
            layout.setMode(LayoutMode.USE)
            val display = requireNotNull(layout.captureModulePresentation(target))
            val retired = mutableListOf<State>()
            assertTrue(persistence.closeModule(target) { id ->
                assertTrue(transaction.retire(tabs.group(id)!!.pages, rememberPosition = false) { grant, _ ->
                    retired += grant // The real host revokes exactly these grants with restore=false.
                    false
                })
            })
            assertEquals(listOf(second, first), retired)
            assertTrue(tabs.accesses.isEmpty())
            assertTrue(layout.shulkerPositions.isEmpty())
            assertTrue(persistence.presentations.isEmpty())
            assertEquals(display, persistence.recentlyClosed(type))
            val path = store.presentationPath(scope, player, kind)
            val closedBytes = Files.readString(path)

            val fresh = State(3, 4, playerMain(11), 0, epoch = 1)
            assertTrue(transaction.prepareRestore(listOf(first, fresh), { ItemStack(Items.SHULKER_BOX) }, { true })
                .commit().grants.isEmpty(), "a closed record cannot bind even a granted restore source")
            var current = true
            fun plan() = layout.planCarriedContainerOpen(type = type, preferred = persistence.recentlyClosed(type))!!
            assertEquals(display.position, plan().position)
            val stale = prepare(transaction, plan(), fresh, { current })
            assertTrue(stale.commit())
            current = false
            assertFalse(stale.visible())
            assertFalse(stale.settle!!())
            stale.rollback()
            assertEquals(closedBytes, Files.readString(path))
            assertEquals(display, persistence.recentlyClosed(type))
            assertTrue(tabs.accesses.isEmpty())

            current = true
            // The tentative activation cannot claim an idle position until its save succeeds.
            layout.loadPositionPools(mapOf(type.stableId to listOf(display.preference())))
            val revision = layout.layoutRevision
            val rejected = prepare(transaction, plan(), fresh)
            FileChannel.open(path.resolveSibling("${path.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use {
                    assertTrue(rejected.commit())
                    assertEquals(listOf(display.position), layout.shulkerPositions)
                    assertTrue(rejected.visible())
                    assertFalse(rejected.settle!!())
                    rejected.rollback()
                }
            }
            assertEquals(listOf(display.position), layout.shulkerPositions)
            assertEquals(revision, layout.layoutRevision)
            assertTrue(tabs.accesses.isEmpty())
            assertEquals(display, persistence.recentlyClosed(type))
            assertEquals(closedBytes, Files.readString(path))

            val replacement = fresh.copy(requestId = 4, token = 5)
            val accepted = prepare(transaction, plan(), replacement)
            assertTrue(accepted.commit())
            assertTrue(accepted.visible())
            assertEquals(listOf(display.position), layout.shulkerPositions)
            assertTrue(accepted.settle!!())
            assertTrue(layout.shulkerPositions.isEmpty())
            assertFalse(accepted.settle())
            assertNull(persistence.recentlyClosed(type))
            assertEquals(listOf(replacement.source), persistence.presentations.single().sources)
            assertEquals(display.titleDisplay, persistence.presentations.single().presentation.titleDisplay)
            FileChannel.open(path.resolveSibling("${path.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { assertTrue(persistence.rememberOpen(replacement), "confirmed callback does not write twice") }
            }
            assertSame(replacement, tabs.accesses.values.single())
            val reload = LayoutStore(path.parent)
            val next = reload.open(scope, kind, listOf(type), player)
            assertNull(reload.recentlyClosed(next, type))
            assertEquals(persistence.presentations, reload.carriedContainerPresentations(next))
        }
    }

    @Test fun `a failed carried title close never revives the grant or replaces the old close preference`() {
        val store = LayoutStore(root)
        val scope = LayoutEnvironment.multiplayer("title-close-failed.example")
        val kind = LayoutKind.BACKPACK
        val type = ModuleType.CARRIED_SHULKER
        val layout = store.open(scope, kind, listOf(type), player).also { it.resize(900, 650) }
        val tabs = CarriedContainerTabs(layout)
        val view = layout.activateCarriedContainer(layout.planCarriedContainerOpen(false)!!)!!
        val display = requireNotNull(layout.captureModulePresentation(view.instanceId))
        val previous = display.copy(titleDisplay = ModuleTitleDisplay.ALWAYS)
        val grant = State(1, 2, playerMain(4), 0, epoch = 2)
        assertNotNull(tabs.activate(view.instanceId, grant))
        assertTrue(store.saveRecentlyClosed(layout, type, previous))
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
        val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
        assertTrue(persistence.rememberOpen(grant))
        val path = store.presentationPath(scope, player, kind)
        val original = Files.readString(path)
        val retired = mutableListOf<State>()
        FileChannel.open(path.resolveSibling("${path.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertFalse(persistence.closeModule(view.instanceId) { id ->
                    assertTrue(transaction.retire(tabs.group(id)!!.pages, rememberPosition = false) { old, _ ->
                        retired += old
                        false
                    })
                })
            }
        }
        assertEquals(listOf(grant), retired)
        assertTrue(tabs.accesses.isEmpty())
        assertTrue(layout.moduleViews.isEmpty())
        assertTrue(layout.shulkerPositions.isEmpty())
        assertTrue(persistence.presentations.isEmpty(), "revoked display leaves no live restore association")
        assertEquals(previous, persistence.recentlyClosed(type))
        assertEquals(original, Files.readString(path))
        assertTrue(persistence.saveAfterCarriedAction())
        assertTrue(store.carriedContainerPresentations(layout).isEmpty())
        assertEquals(previous, persistence.recentlyClosed(type), "retrying passive cleanup cannot publish the failed close")
    }

    @Test fun `discarding an unconfirmed open in either layout leaves its previous preference and newer grants untouched`() {
        for (kind in LayoutKind.entries) {
            val store = LayoutStore(root.resolve(kind.name))
            val scope = LayoutEnvironment.multiplayer("presentation.example")
            val layout = store.open(scope, kind, playerId = player).also { it.resize(1000, 800) }
            val old = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
            val original = layout.captureCarriedContainerPresentation(old.instanceId)!!
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(CarriedGroupPresentation(playerMain(12), original))))
            assertTrue(layout.endCarriedContainer(old.instanceId, false))
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
            val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
            val grant = State(1, 2, playerMain(4), 0, CarriedKind.ENDER, 0, 7, 9)
            var live = true
            val candidate = prepare(transaction, layout.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!,
                grant, { live }, { fail<Unit>("placement must fit") })
            assertTrue(tabs.accesses.isEmpty(), "preparation does not expand or authorize anything")
            assertFalse(candidate.visible())
            assertTrue(candidate.commit())
            assertFalse(candidate.commit(), "one prepared transaction cannot activate twice")
            assertTrue(candidate.visible())
            assertEquals(original, persistence.presentation(playerMain(12)))
            val later = grant.copy(requestId = 3, token = 4, source = playerMain(23), kind = CarriedKind.SHULKER, bankId = 1)
            val sibling = prepare(transaction, layout.planCarriedContainerOpen(false)!!, later)
            assertTrue(sibling.commit())
            assertTrue(persistence.rememberOpen(later))
            val siblingId = CarriedPageId(later.epoch, later.token)
            val expectedLater = persistence.presentation(playerMain(23))
            live = false
            assertFalse(candidate.visible(), "the host's current gate still owns visibility")
            candidate.rollback()
            assertEquals(mapOf(siblingId to later), tabs.accesses)
            assertTrue(sibling.visible())
            assertEquals(original, persistence.presentation(playerMain(12)))
            assertNull(persistence.presentation(playerMain(4)))
            assertEquals(expectedLater, persistence.presentation(playerMain(23)))
            candidate.rollback()
            assertEquals(mapOf(siblingId to later), tabs.accesses, "rollback settles once")
            val reload = LayoutStore(root.resolve(kind.name))
            assertEquals(persistence.presentations, reload.carriedContainerPresentations(reload.open(scope, kind, playerId = player)))
            layout.close()
        }
    }

    @Test fun `an older transaction cannot revoke a newer binding with the same page address`() {
        for (kind in LayoutKind.entries) {
            val layout = LayoutSession(kind).also { it.resize(1000, 800) }
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { null }, tabs)
            val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
            val grant = State(1, 2, playerMain(4), 0)
            val candidate = prepare(transaction, layout.planCarriedContainerOpen(true)!!, grant)
            assertTrue(candidate.commit())
            val pageId = tabs.accesses.keys.single()
            assertSame(grant, tabs.remove(pageId, rememberPosition = false))
            val replacement = grant.copy()
            val newer = prepare(transaction, layout.planCarriedContainerOpen(true)!!, replacement)
            assertTrue(newer.commit())
            assertFalse(persistence.rememberOpen(replacement), "there is no disk scope in this fixture")
            val instanceId = tabs.groupForPage(pageId)!!.instanceId
            val newRecord = persistence.presentation(playerMain(4))
            candidate.rollback()
            assertSame(replacement, tabs.page(pageId))
            assertNotNull(layout.instanceById(instanceId), "old rollback does not remove a replacement's layout instance")
            assertTrue(newer.visible())
            assertEquals(newRecord, persistence.presentation(playerMain(4)))
            assertFalse(candidate.visible())
            layout.close()
        }
    }

    @Test fun `independent colored shulkers become tabs without replacing access and only selected pages participate`() {
        for (kind in LayoutKind.entries) {
            val store = LayoutStore(root.resolve(kind.name))
            val scope = LayoutEnvironment.multiplayer("tabs.example")
            val layout = store.open(scope, kind, playerId = player).also { it.resize(1000, 800) }
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
            val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
            val first = State(1, 5, playerMain(4), 0, epoch = 8)
            val second = State(2, 3, playerMain(9), 0, epoch = 8)
            val firstPage = CarriedPageId(8, 5)
            val secondPage = CarriedPageId(8, 3)
            assertTrue(prepare(transaction, layout.planCarriedContainerOpen(true)!!, first).commit())
            assertTrue(persistence.rememberOpen(first))
            val blue = ItemStack(Items.BLUE_SHULKER_BOX)
            val open = OpenRequest(2, second.source, blue.copy(), CarriedKind.SHULKER, layout.planCarriedContainerOpen(true)!!)
            assertTrue(transaction.prepareOpen(second, { blue }, { open }, { true }, {})!!.commit())
            assertTrue(persistence.rememberOpen(second))
            val source = tabs.groupForPage(firstPage)!!.instanceId
            val target = tabs.groupForPage(secondPage)!!.instanceId
            assertNotEquals(source, target, "opening is independent by default")

            layout.setMode(LayoutMode.EDIT)
            val move = tabs.previewMove(MoveSource.Page(firstPage), MoveDestination.Insert(target, 1))!!
            assertEquals(listOf(firstPage), tabs.group(source)?.pages, "preview never changes membership")
            assertTrue(tabs.commitMove(move, persistence::saveCarriedTabEdit))
            assertNull(layout.instanceById(source))
            assertEquals(listOf(secondPage, firstPage), tabs.group(target)?.pages)
            assertSame(first, tabs.currentAccesses[target])
            assertEquals(listOf(5L), tabs.eligibleTokens(false))
            assertEquals(listOf(5L, 3L), tabs.eligibleTokens(true), "tab order does not reorder access candidates")
            assertEquals(1, persistence.presentations.size, "committing the merge stores one group, not independent positions")
            assertEquals(listOf(ModuleTitleDisplay.ALWAYS), layout.titleDisplays(target))
            assertFalse(layout.setTitleDisplay(target, ModuleTitleDisplay.ON_HOVER), "active multi-page group must retain its title row")

            val display = requireNotNull(layout.captureCarriedContainerPresentation(target))
            assertEquals(CarriedGroupPresentation(listOf(playerMain(9), playerMain(4)), playerMain(4), display), persistence.presentations.single())
            val reopenedStore = LayoutStore(root.resolve(kind.name))
            val reopened = reopenedStore.open(scope, kind, playerId = player).also { it.resize(1000, 800) }
            val reopenedTabs = CarriedContainerTabs(reopened)
            val reopenedPersistence = LayoutPresentationPersistence(reopened, { reopenedStore }, reopenedTabs)
            val reopenedTransaction = CarriedPresentationTransaction(reopened, reopenedPersistence, reopenedTabs)
            val grants = listOf(first.copy(requestId = 90, token = 31, epoch = 9), second.copy(requestId = 90, token = 32, epoch = 9))
            val restored = reopenedTransaction.prepareRestore(grants, { if (it == playerMain(9)) blue else ItemStack(Items.SHULKER_BOX) }, { true }).commit()
            assertEquals(grants, restored.grants)
            val group = reopenedTabs.groups.single()
            assertEquals(display, reopened.captureCarriedContainerPresentation(group.instanceId))
            assertEquals(listOf(CarriedPageId(9, 32), CarriedPageId(9, 31)), group.pages)
            assertEquals(CarriedPageId(9, 31), group.current)
            assertEquals(listOf(31L, 32L), reopenedTabs.eligibleTokens(true))
            assertNull(reopenedTabs.page(firstPage))
            assertNull(reopenedTabs.page(secondPage))

            layout.setMode(LayoutMode.USE)
            assertTrue(tabs.select(secondPage) { persistence.saveTarget(target) })
            assertSame(second, tabs.currentAccesses[target])
            assertEquals(listOf(3L), tabs.eligibleTokens(false))
            assertSame(second, tabs.remove(secondPage))
            assertSame(first, tabs.currentAccesses[target])
            assertEquals(ModuleTitleDisplay.ALWAYS, layout.captureCarriedContainerPresentation(target)?.titleDisplay)
            assertEquals(ModuleTitleDisplay.entries, layout.titleDisplays(target))
            assertTrue(layout.shulkerPositions.isEmpty(), "partial removal does not create a free group position")
            assertSame(first, tabs.remove(firstPage))
            assertTrue(tabs.groups.isEmpty())
            assertEquals(1, layout.shulkerPositions.size)
        }
    }

    @Test fun `moves reject stale and hidden destinations but allow overlap and preserve window preferences`() {
        val types = listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER)
        val layout = LayoutSession(LayoutKind.SHARED_OVERLAY, types).also { it.resize(900, 720) }
        val tabs = CarriedContainerTabs(layout)
        val transaction = CarriedPresentationTransaction(layout, LayoutPresentationPersistence(layout, { null }, tabs), tabs)
        fun open(token: Long, offset: GridOffset, title: Boolean = true, kind: CarriedKind = CarriedKind.SHULKER): CarriedPageId {
            val grant = State(token, token, playerMain(token.toInt()), 0, kind, epoch = 7)
            val display = CarriedContainerPresentation(requireNotNull(tabs.typeFor(grant)), CarriedContainerPosition(LayoutAnchor.TOP_LEFT, offset),
                "default", if (title) ModuleTitleDisplay.ALWAYS else ModuleTitleDisplay.ON_HOVER)
            val placement = layout.planCarriedContainerRestore(display)!!
            assertTrue(prepare(transaction, placement, grant).commit())
            return CarriedPageId(7, token)
        }
        val a = open(1, GridOffset(0, 7), title = false)
        val b = open(2, GridOffset(0, 0))
        val c = open(3, GridOffset(18, 0))
        val d = open(4, GridOffset(36, 0))
        val ender = open(5, GridOffset(54, 0), kind = CarriedKind.ENDER)
        fun group(page: CarriedPageId) = tabs.groupForPage(page)!!.instanceId
        fun insert(page: CarriedPageId, target: String, index: Int = 0) =
            tabs.previewMove(MoveSource.Page(page), MoveDestination.Insert(target, index))
        fun commit(plan: CarriedContainerTabs.MovePlan?) {
            assertNotNull(plan)
            assertTrue(tabs.commitMove(plan!!, { true }))
        }
        val source = group(a)
        assertNull(insert(c, source), "organization is editing-only")
        layout.setMode(LayoutMode.EDIT)
        assertNotNull(insert(c, source), "adding a title may overlap another expanded module")
        assertNull(insert(c, group(ender)), "same dimensions do not make ender storage compatible")
        assertNull(tabs.previewMove(MoveSource.Module(group(c)), MoveDestination.Insert(group(d), 0)),
            "whole titled modules never merge")
        assertNull(tabs.previewMove(MoveSource.Page(c), MoveDestination.Place(-180.0, 0.0)))
        assertNotNull(tabs.previewMove(MoveSource.Page(c), MoveDestination.Place(324.0, 0.0)))

        assertNull(tabs.previewMove(MoveSource.Module(source), MoveDestination.Insert(group(c), 1)),
            "an entire group never merges, even when its single title is hover-only")
        val join = insert(a, group(c), 1)!!
        var saves = 0
        assertFalse(tabs.commitMove(join, { saves++; true }) { it != group(c) })
        assertEquals(0, saves, "an obscured release cannot commit its previously visible preview")
        val joined = group(c)
        commit(join)
        assertEquals(listOf(c, a), tabs.group(joined)?.pages, "the hover-title page uses the destination insertion index")
        commit(insert(b, joined, 1))
        assertEquals(listOf(c, b, a), tabs.group(joined)?.pages)
        val beforeNoOp = tabs.revision
        assertTrue(tabs.commitMove(insert(b, joined, 2)!!, { fail<Boolean>("no-op reordering must not write the layout") }))
        assertEquals(beforeNoOp, tabs.revision)
        val oldReorder = insert(b, joined, 3)!!
        layout.resize(907, 720)
        assertFalse(tabs.commitMove(oldReorder, { true }), "a layout geometry change expires previews")
        commit(insert(a, joined, 0))
        assertEquals(listOf(a, c, b), tabs.group(joined)?.pages)
        assertEquals(b, tabs.group(joined)?.current, "reordering does not pick another page")

        assertTrue(tabs.select(c) { true })
        val target = group(d)
        assertTrue(layout.setWindowPinned(target, true))
        val position = layout.taskbarModuleViews.indexOfFirst { it.instanceId == target }
        commit(insert(c, target, 0))
        assertEquals(target, layout.taskbarModuleViews[position].instanceId)
        assertTrue(layout.taskbarModuleViews[position].alwaysOnTop)
        assertEquals(b, tabs.group(joined)?.current, "removing the middle current page picks its right-hand neighbor")
        assertEquals(listOf(c, d), tabs.group(target)?.pages)
        assertEquals(c, tabs.group(target)?.current)
        val beforeDetach = tabs.accesses
        commit(tabs.previewMove(MoveSource.Page(c), MoveDestination.DetachNearby))
        assertNotEquals(target, group(c))
        assertEquals(group(c), layout.activeWindowId)
        assertTrue(requireNotNull(layout.visibleModuleView(group(c))).alwaysOnTop)
        assertEquals(d, tabs.group(target)?.current)
        assertEquals(ModuleTitleDisplay.ALWAYS, layout.captureCarriedContainerPresentation(group(c))?.titleDisplay)
        assertEquals(ModuleTitleDisplay.ALWAYS, layout.captureCarriedContainerPresentation(target)?.titleDisplay)
        assertEquals(beforeDetach, tabs.accesses, "moving tabs does not replace or reorder any access")
    }

    @Test fun `a full five page group rejects a sixth and chooses its left neighbor if the last current page is revoked`() {
        val type = ModuleType.CARRIED_SHULKER
        val layout = LayoutSession(LayoutKind.BACKPACK, listOf(type)).also { it.resize(1300, 750) }
        val tabs = CarriedContainerTabs(layout)
        val transaction = CarriedPresentationTransaction(layout, LayoutPresentationPersistence(layout, { null }, tabs), tabs)
        val pages = (1L..6L).map { token ->
            val display = CarriedContainerPresentation(type,
                CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(18 * (token.toInt() - 1), 0)), "default", ModuleTitleDisplay.ALWAYS)
            assertTrue(prepare(transaction, layout.planCarriedContainerRestore(display)!!,
                State(token, token, playerMain(token.toInt()), 0, epoch = 1)).commit())
            CarriedPageId(1, token)
        }
        val target = tabs.groupForPage(pages.first())!!.instanceId
        layout.setMode(LayoutMode.EDIT)
        for (index in 1..4) {
            val plan = tabs.previewMove(MoveSource.Page(pages[index]), MoveDestination.Insert(target, index))!!
            assertTrue(tabs.commitMove(plan, { true }))
        }
        assertEquals(pages.take(5), tabs.group(target)?.pages)
        assertNull(tabs.previewMove(MoveSource.Page(pages.last()), MoveDestination.Insert(target, 5)))
        val old = tabs.previewMove(MoveSource.Page(pages[3]), MoveDestination.Insert(target, 0))!!
        assertNotNull(tabs.remove(pages[4]))
        assertEquals(pages[3], tabs.group(target)?.current)
        assertFalse(tabs.commitMove(old, { true }), "removing the current page invalidates an earlier ordering")
        assertEquals(listOf(4L, 6L), tabs.eligibleTokens(false))
        assertEquals(listOf(1L, 2L, 3L, 4L, 6L), tabs.eligibleTokens(true))
    }

    @Test fun `failed tab save rolls back groups and geometry while collapse preserves the committed group without file IO`() {
        val store = LayoutStore(root)
        val scope = LayoutEnvironment.multiplayer("safe-tabs-restore.example")
        val types = listOf(ModuleType.CARRIED_SHULKER)
        val layout = store.open(scope, LayoutKind.BACKPACK, types, playerId = player).also { it.resize(720, 540) }
        val tabs = CarriedContainerTabs(layout)
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
        val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
        val a = State(1, 1, playerMain(4), 0)
        val b = State(2, 2, playerMain(8), 0)
        val aId = CarriedPageId(0, 1)
        val bId = CarriedPageId(0, 2)
        fun open(grant: State, offset: GridOffset, title: Boolean) {
            val display = CarriedContainerPresentation(ModuleType.CARRIED_SHULKER, CarriedContainerPosition(LayoutAnchor.TOP_LEFT, offset),
                "default", if (title) ModuleTitleDisplay.ALWAYS else ModuleTitleDisplay.ON_HOVER)
            assertTrue(prepare(transaction, layout.planCarriedContainerRestore(display)!!, grant).commit())
            assertTrue(persistence.rememberOpen(grant))
        }
        open(a, GridOffset(0, 0), true)
        open(b, GridOffset(18, 1), false)
        val target = tabs.groupForPage(bId)!!.instanceId
        layout.setMode(LayoutMode.EDIT)
        val original = tabs.groups
        val records = persistence.presentations
        val geometry = layout.visibleModuleViews
        val source = MoveSource.Page(aId)
        val destination = MoveDestination.Insert(target, 0)
        val stale = tabs.previewMove(source, destination)!!
        assertTrue(stale.addsTitle)
        assertEquals(UiRect(162.0, 0.0, 162.0, 63.0), stale.bounds)
        val path = store.presentationPath(scope, player)
        FileChannel.open(path.resolveSibling("${path.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                assertFalse(tabs.commitMove(stale, persistence::saveCarriedTabEdit))
            }
        }
        assertEquals(original, tabs.groups)
        assertEquals(records, persistence.presentations)
        assertEquals(geometry, layout.visibleModuleViews)
        assertFalse(tabs.commitMove(stale, persistence::saveCarriedTabEdit), "a rolled back attempt must be previewed again")
        assertTrue(tabs.commitMove(tabs.previewMove(source, destination)!!, persistence::saveCarriedTabEdit))
        assertEquals(geometry.single { it.instanceId == target }.contentBounds,
            layout.visibleModuleViews.single { it.instanceId == target }.contentBounds, "merge adds the title above unchanged content")

        val relocate = tabs.previewMove(MoveSource.Module(target), MoveDestination.Place(324.0, 0.0))!!
        assertTrue(tabs.commitMove(relocate, persistence::saveCarriedTabEdit))
        assertTrue(layout.commitEdit({ persistence.saveTarget(target) }) { layout.setAnchor(target, LayoutAnchor.TOP_RIGHT) })
        val committed = persistence.presentations.single()
        assertEquals(CarriedContainerPosition(LayoutAnchor.TOP_RIGHT, GridOffset(-26, 0)), committed.presentation.position)
        assertEquals(listOf(playerMain(4), playerMain(8)), committed.sources)
        assertEquals(ModuleTitleDisplay.ALWAYS, committed.presentation.titleDisplay)
        val protection = UiRect(324.0, 0.0, 162.0, 63.0)
        val retired = mutableListOf<Long>()
        FileChannel.open(path.resolveSibling("${path.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                layout.setProtectedBounds(protection)
                assertFalse(transaction.collapse { _, _ -> fail<Boolean>("native advice never ends access") })
                layout.resize(161, 540)
                assertTrue(transaction.collapse { grant, retain ->
                    assertTrue(retain)
                    retired += grant.token
                    true
                })
                assertEquals(listOf(1L, 2L), retired)
                assertNull(store.warning(layout), "space collapse must not write the file from geometry")
                layout.setProtectedRegions(emptyList())
                layout.resize(1000, 800)
                assertFalse(transaction.collapse { _, _ -> fail<Boolean>("space did not restore any access") })
                assertTrue(tabs.accesses.isEmpty())
            }
        }
        assertEquals(listOf(committed), persistence.presentations)
        assertEquals(listOf(committed.presentation.position), layout.shulkerPositions)
        assertTrue(persistence.saveOnExit())

        val reopened = LayoutStore(root)
        val next = reopened.open(scope, LayoutKind.BACKPACK, types, playerId = player).also { it.resize(720, 540) }
        val nextTabs = CarriedContainerTabs(next)
        val nextPersistence = LayoutPresentationPersistence(next, { reopened }, nextTabs)
        val nextTransaction = CarriedPresentationTransaction(next, nextPersistence, nextTabs)
        val grants = listOf(a.copy(requestId = 7, token = 12, epoch = 8), b.copy(requestId = 7, token = 13, epoch = 8))
        next.setProtectedBounds(protection)
        next.resize(161, 540)
        val attempt = nextTransaction.prepareRestore(grants, { ItemStack(Items.SHULKER_BOX) }, { true })
        val blocked = attempt.commit()
        assertTrue(blocked.noRoom)
        assertTrue(blocked.grants.isEmpty())
        next.setProtectedRegions(emptyList())
        next.resize(720, 540)
        assertTrue(attempt.commit().grants.isEmpty(), "the same restore cannot be retried after geometry grows")
        assertTrue(nextTabs.groups.isEmpty())
    }

    @Test fun `minimized groups reauthorize without screen space and only expanded groups supply in grant order`() {
        for (kind in LayoutKind.entries) {
            val directory = root.resolve(kind.name)
            val scope = LayoutEnvironment.multiplayer("minimized-tabs.example")
            val types = listOf(ModuleType.CARRIED_SHULKER)
            val store = LayoutStore(directory)
            val layout = store.open(scope, kind, types, player).also { it.resize(900, 600) }
            val display = CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
                CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(0, 0)), "default", ModuleTitleDisplay.ALWAYS)
            val grouped = CarriedGroupPresentation(listOf(10, 11, 12).map(::playerMain), playerMain(11), display, 8L)
            val solo = CarriedGroupPresentation(playerMain(13), display, 3L)
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(grouped, solo)))
            val reopened = LayoutStore(directory)
            val next = reopened.open(scope, kind, types, player).also { it.resize(40, 40) }
            val tabs = CarriedContainerTabs(next)
            val persistence = LayoutPresentationPersistence(next, { reopened }, tabs)
            val tx = CarriedPresentationTransaction(next, persistence, tabs)
            val grants = listOf(12, 13, 11, 10).mapIndexed { index, source ->
                State(90, 30L + index, playerMain(source), 0, bankId = index, epoch = 9)
            }
            val sources = grants.associate { it.source to ItemStack(Items.SHULKER_BOX) }.toMutableMap()
            val pending = tx.prepareRestore(grants, sources::get, { true })
            sources.getValue(playerMain(11)).count = 2
            val result = pending.commit()
            val survivors = grants.filterNot { it.source == playerMain(11) }
            assertFalse(result.noRoom)
            assertEquals(survivors, result.grants)
            assertEquals(survivors, tabs.accesses.values.toList())
            assertEquals(listOf(3L, 8L), next.minimizedModuleViews.map { it.minimizedOrder })
            assertTrue(persistence.finishRestore(survivors.map { it.source }.toSet()))
            val id = next.minimizedModuleViews.last().instanceId
            val other = next.minimizedModuleViews.first().instanceId
            val group = tabs.group(id)!!
            assertEquals(listOf(33L, 30L), group.pages.map { it.token })
            assertEquals(30L, group.current.token, "lost selection falls back to the right survivor")
            assertEquals(display, next.captureCarriedContainerPresentation(id)?.copy(window = null))
            assertFalse(tx.collapse { _, _ -> fail<Boolean>("minimization is not space collapse") })
            assertTrue(tabs.currentAccesses.isEmpty())
            assertTrue(tabs.eligibleTokens(false).isEmpty())
            assertTrue(tabs.eligibleTokens(true).isEmpty())
            assertTrue(next.shulkerPositions.isEmpty())
            assertNull(persistence.recentlyClosed(ModuleType.CARRIED_SHULKER))
            assertFalse(next.restoreModule(id))
            assertFalse(tabs.canActivate(grants.first().copy(token = 99)))
            next.resize(900, 600)
            assertTrue(next.restoreModule(other))
            assertEquals(listOf(31L), tabs.eligibleTokens(true))
            assertTrue(next.restoreModule(id))
            assertEquals(listOf(30L, 31L), tabs.eligibleTokens(false))
            assertEquals(listOf(30L, 31L, 33L), tabs.eligibleTokens(true))
            assertTrue(next.activateWindow(other))
            assertEquals(other, next.windowAt(1.0, 1.0)?.instanceId)
            assertEquals(listOf(30L, 31L), tabs.eligibleTokens(false))
            assertEquals(listOf(30L, 31L, 33L), tabs.eligibleTokens(true))
            next.toggleWindowsHidden()
            assertTrue(tabs.currentAccesses.isEmpty())
            assertTrue(tabs.eligibleTokens(false).isEmpty())
            assertTrue(tabs.eligibleTokens(true).isEmpty())
            assertEquals(survivors, tabs.accesses.values.toList())
            assertFalse(tx.collapse { _, _ -> fail<Boolean>("temporary hiding must preserve the full ready set") })
            next.toggleWindowsHidden()
            assertEquals(listOf(30L, 31L, 33L), tabs.eligibleTokens(true))
            assertTrue(next.minimizeModule(id))
            assertTrue(tx.retire(listOf(group.current), true) { grant, _ ->
                assertSame(survivors.first(), grant)
                false
            })
            assertEquals(33L, tabs.group(id)?.current?.token)
            assertNull(tabs.pageForSource(playerMain(12)))
            assertEquals(listOf(31L), tabs.eligibleTokens(true))
            assertTrue(tx.retire(tabs.group(id)!!.pages, true) { _, _ -> false })
            assertTrue(next.minimizedModuleViews.isEmpty())
            assertNull(tabs.group(id))
            assertEquals(setOf(playerMain(13)), tabs.sources)
            val survivor = persistence.presentations.single()
            assertEquals(solo, survivor.copy(presentation = survivor.presentation.copy(window = null)))
        }
    }

    @Test fun `either layout restores compatible survivors in tab order without changing interleaved access order`() {
        for (kind in LayoutKind.entries) for (case in listOf("right", "left", "only", "none")) {
            val store = LayoutStore(root.resolve("${kind.name}-$case"))
            val scope = LayoutEnvironment.multiplayer("partial-tabs.example")
            val layout = store.open(scope, kind, listOf(ModuleType.CARRIED_SHULKER, ModuleType.CARRIED_ENDER), player)
                .also { it.resize(1000, 800) }
            val display = CarriedContainerPresentation(ModuleType.CARRIED_SHULKER,
                CarriedContainerPosition(LayoutAnchor.TOP_LEFT, GridOffset(12, 12)), "default", ModuleTitleDisplay.ALWAYS)
            val grouped = CarriedGroupPresentation(listOf(12, 11, 4, 19, 15).map(::playerMain), playerMain(4), display)
            val solo = CarriedGroupPresentation(playerMain(9), display.copy(position = display.position.copy(gridOffset = GridOffset(40, 12))))
            assertTrue(store.saveCarriedContainerPresentationsEdit(layout, listOf(grouped, solo)))
            val tabs = CarriedContainerTabs(layout)
            val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
            val tx = CarriedPresentationTransaction(layout, persistence, tabs)
            val goodSources = when (case) {
                "right" -> setOf(11, 15)
                "left" -> setOf(12, 11)
                "only" -> setOf(11)
                else -> emptySet()
            }.map(::playerMain).toSet()
            val grants = listOf(15, 9, 19, 11, 12, 4, 31).mapIndexed { index, source ->
                State(77, 300L + index, playerMain(source), if (source == 4) 4 else 0,
                    if (source == 19) CarriedKind.ENDER else CarriedKind.SHULKER, bankId = index, epoch = 88)
            }
            val source: (SourceAddress) -> ItemStack? = {
                when (it) {
                    playerMain(19) -> ItemStack(Items.ENDER_CHEST) // Legal grant, wrong recorded family.
                    in goodSources, playerMain(9), playerMain(31) -> ItemStack(Items.BLUE_SHULKER_BOX)
                    else -> null
                }
            }
            val accepted = tx.prepareRestore(grants, source, { true }).commit().grants
            assertEquals(grants.filter { it.source in goodSources + playerMain(9) }, accepted)
            assertEquals(accepted.map { it.token }, tabs.eligibleTokens(true))
            assertNull(tabs.pageForSource(playerMain(31)), "an unrecorded source cannot take another page's place")
            val survivors = tabs.pageForSource(playerMain(11))?.let(tabs::groupForPage)
            if (goodSources.isEmpty()) assertNull(survivors) else {
                requireNotNull(survivors)
                assertEquals(grouped.sources.filter { it in goodSources }, survivors.pages.map { tabs.page(it)!!.source })
                assertEquals(playerMain(if (case == "right") 15 else 11), tabs.page(survivors.current)!!.source)
                assertEquals(display, layout.captureCarriedContainerPresentation(survivors.instanceId)?.copy(window = null),
                    "even one page keeps the titled group geometry")
            }
            assertTrue(persistence.finishRestore(accepted.map { it.source }.toSet()))
            assertEquals(listOfNotNull(grouped.retaining(goodSources::contains), solo), persistence.presentations)
        }
    }
}

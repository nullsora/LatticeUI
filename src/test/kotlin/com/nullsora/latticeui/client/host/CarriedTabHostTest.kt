package com.nullsora.latticeui.client.host

import com.mojang.datafixers.util.Either
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.DisplayVariant
import com.nullsora.latticeui.api.FootprintSpec
import com.nullsora.latticeui.api.InstancePolicy
import com.nullsora.latticeui.api.ModuleDefinition
import com.nullsora.latticeui.api.ModuleGridSize
import com.nullsora.latticeui.api.ModuleRegistry
import com.nullsora.latticeui.api.client.carried.ClientCarriedContainers
import com.nullsora.latticeui.api.client.carried.ClientCarriedPresentation
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.editing.LayoutUiSession
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.interaction.NativePointerPress
import com.nullsora.latticeui.client.interaction.UiSurfaceOrder
import com.nullsora.latticeui.client.rendering.InventorySlotDisplay
import com.nullsora.latticeui.client.rendering.ModuleTitleBars
import com.nullsora.latticeui.client.rendering.SharedOverlayRenderFrame
import com.nullsora.latticeui.client.rendering.UiTooltipQueue
import com.nullsora.latticeui.client.session.CarriedContainerTabs
import com.nullsora.latticeui.client.session.CarriedPageId
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction
import com.nullsora.latticeui.client.session.CarriedPresentationTransaction.OpenRequest
import com.nullsora.latticeui.client.session.LayoutPresentationPersistence
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.support.readCompiledClass
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.carried.CarriedAccessModel.State
import com.nullsora.latticeui.shared.carried.CarriedKind
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerMain
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerChest
import com.nullsora.latticeui.shared.carried.CarriedLocations.playerOffhand
import com.nullsora.latticeui.shared.carried.SourceAddress
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.player.LocalPlayer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.Slot
import net.minecraft.world.inventory.tooltip.TooltipComponent
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.DyeColor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.joml.Vector3f
import org.lwjgl.glfw.GLFW.*
import org.objectweb.asm.tree.MethodInsnNode
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID
import sun.misc.Unsafe

/** Shared production host adapter and management/slot display seams, without a window or simulated stock. */
class CarriedTabHostTest {
    @TempDir lateinit var root: Path

    @Test fun `taskbar insets only the item and uses the bound ender name even at the button edges`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val layout = f.layout
            val missing = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true)!!)!!
            assertNotNull(f.tabs.activate(missing.instanceId, State(1, 1, playerMain(9), 0, bankId = 0)))
            val ender = layout.activateCarriedContainer(layout.planCarriedContainerOpen(true, ModuleType.CARRIED_ENDER)!!)!!
            val name = Component.literal("Vault").withStyle(ChatFormatting.GOLD)
            val stack = ItemStack(Items.ENDER_CHEST).apply { set(DataComponents.CUSTOM_NAME, name) }
            assertNotNull(f.tabs.activate(ender.instanceId, State(2, 2, playerMain(10), 0, CarriedKind.ENDER, 1), stack))
            val bar = HostTaskbar(layout, f.panel, f.host, f.persistence, { null }, { true },
                { true }, { true }, {}, {}, { error("unexpected close") }, { error(it) })
            bar.resize(1200, 818, true)
            val x = f.iconX(ender.instanceId)
            val gui = object : GuiGraphics(Minecraft.getInstance(), object : MultiBufferSource.BufferSource(null, linkedMapOf()) {}) {
                val icons = mutableListOf<UiRect>()
                val lines = mutableListOf<UiRect>()
                var title: FormattedText? = null
                override fun flush() = Unit
                override fun drawString(font: Font, text: FormattedCharSequence, x: Int, y: Int, color: Int) = 0
                override fun fill(minX: Int, minY: Int, maxX: Int, maxY: Int, color: Int) {
                    assertEquals(1f, pose().last().pose().m00())
                    if (minY == 817) lines += UiRect(minX.toDouble(), 817.0, (maxX - minX).toDouble(), (maxY - minY).toDouble())
                }
                override fun renderItem(stack: ItemStack, x: Int, y: Int) {
                    val matrix = pose().last().pose()
                    val origin = matrix.transformPosition(Vector3f(x.toFloat(), y.toFloat(), 0f))
                    icons += UiRect(origin.x.toDouble(), origin.y.toDouble(), matrix.m00() * 16.0, matrix.m11() * 16.0)
                }
                override fun renderComponentTooltipFromElements(font: Font, elements: List<Either<FormattedText, TooltipComponent>>,
                    x: Int, y: Int, stack: ItemStack) {
                    assertSame(ItemStack.EMPTY, stack)
                    title = elements.single().left().orElseThrow()
                }
            }
            val font = nativeTestFont()
            bar.render(gui, font, -1.0, -1.0)
            assertEquals(UiRect(x - 7, 802.0, 14.0, 14.0), gui.icons.last())
            assertEquals(UiRect(x - 6, 817.0, 12.0, 1.0), gui.lines.last())
            assertEquals(HostTaskbar.Hint.Carried(listOf(name)), bar.tooltip(x - 9, 800.0))
            assertTrue(bar.finishHover(gui, font, UiTooltipQueue(), x + 8.9, 817.9))
            assertEquals(name, gui.title)
            assertEquals(HostTaskbar.Hint.Carried(listOf(Component.translatable(missing.type.titleTranslationKey))),
                bar.tooltip(f.iconX(missing.instanceId), 809.0))
            layout.taskbarModuleViews.firstOrNull { !it.type.isCarried }?.let { ordinary ->
                assertEquals(HostTaskbar.Hint.Label(Component.translatable(ordinary.type.titleTranslationKey)),
                    bar.tooltip(f.iconX(ordinary.instanceId), 809.0))
            }
        }
    }

    @Test fun `a source shortcut restores the original group and page atomically without ever toggling it`() = withNativeWidgetAudio {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
        val player = LocalPlayer::class.java.cast(unsafe.allocateInstance(LocalPlayer::class.java))
        val inventory = Inventory(player)
        Player::class.java.getDeclaredField("inventory").also { it.isAccessible = true }.set(player, inventory)
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val blue = ItemStack(Items.BLUE_SHULKER_BOX)
            screen.sources[playerMain(10)] = blue
            inventory.setItem(10, blue)
            val (_, second, target) = screen.openPair()
            val first = CarriedPageId(3, 101)
            val layout = screen.layout
            val tabs = screen.tabs
            layout.setMode(LayoutMode.EDIT)
            val plan = tabs.previewMove(CarriedContainerTabs.MoveSource.Page(first),
                CarriedContainerTabs.MoveDestination.Insert(target, 1))!!
            assertTrue(tabs.commitMove(plan, screen.persistence::saveCarriedTabEdit))
            layout.setMode(LayoutMode.USE)
            fun minimize() = assertTrue(layout.commitEdit({ screen.persistence.saveTarget(target) }) {
                layout.minimizeModule(target)
            })
            minimize()
            val host = screen.host
            val bar = HostTaskbar(layout, screen.panel, host, screen.persistence, { null }, { true },
                { true }, { true }, {}, {}, { error("unexpected close") }, { error(it) })
            bar.resize(1200, 818, true)
            val count = Component.translatable("screen.latticeui.taskbar.container_count", 2)
            assertEquals(HostTaskbar.Hint.Carried(listOf(Items.SHULKER_BOX.defaultInstance.hoverName, count)),
                bar.tooltip(screen.iconX(target), 809.0))
            assertEquals(first, tabs.group(target)?.current)
            assertEquals(Items.SHULKER_BOX, host.taskbarStack(target)?.item)
            assertTrue(host.firstSlots(46).isEmpty())
            assertTrue(host.collectionTokens().isEmpty())
            assertTrue(host.recipeMaterialTokens().isEmpty())
            val notices = mutableListOf<String>()
            fun shortcut(slot: Slot? = Slot(inventory, 10, 0, 0)) = host.sourceKey(player, slot, 40.0, 40.0, { true },
                { fail<Unit>("a minimized source must never be opened or closed here") }, { notices.add(it) })

            screen.busy = true
            assertFalse(shortcut())
            screen.busy = false
            screen.invalid = second.token
            assertTrue(shortcut())
            assertEquals("screen.latticeui.carried_tabs.source_changed", notices.single())
            screen.invalid = null
            layout.resize(40, 40)
            assertTrue(shortcut())
            assertEquals("screen.latticeui.carried_container.no_room", notices.last())
            layout.resize(1200, 800)
            val file = screen.store.presentationPath(screen.scope, screen.player, kind)
            FileChannel.open(file.resolveSibling("${file.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { assertTrue(shortcut()) }
            }
            assertEquals(1, screen.failedEdits)
            assertEquals(target, layout.minimizedModuleViews.single().instanceId)
            assertEquals(first, tabs.group(target)?.current)
            assertEquals(2, tabs.accesses.size)
            screen.holding = true
            assertTrue(shortcut())
            assertTrue(layout.isModuleExpanded(target))
            assertEquals(second, tabs.group(target)?.current)
            assertEquals(playerMain(10), screen.persistence.presentations.single().selectedSource)
            assertEquals(0L, screen.persistence.presentations.single().minimizedOrder)
            assertEquals(listOf(102L), host.recipeMaterialTokens())
            assertEquals(73, host.firstSlots(46)[target])
            screen.invalid = second.token
            assertTrue(host.collectionTokens().isEmpty())
            assertTrue(host.recipeMaterialTokens().isEmpty())
            screen.invalid = null

            minimize()
            assertEquals(HostTaskbar.Hint.Carried(listOf(blue.hoverName, count)), bar.tooltip(screen.iconX(target), 809.0))
            assertEquals(second, tabs.group(target)?.current)
            assertEquals(Items.BLUE_SHULKER_BOX, host.taskbarStack(target)?.item)
            assertTrue(shortcut(null))
            val row = host.controls.popupView!!.rows.single().bounds
            assertTrue(host.controls.press(row.left + 1, row.top + 1, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(host.controls.release(row.left + 1, row.top + 1, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(layout.isModuleExpanded(target))
            assertEquals(listOf(second, first), tabs.groups.single().pages)
        }
    }

    @Test fun `both hosts can choose real chest and offhand sources with no menu slot and reject a changed source`() = withNativeWidgetAudio {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as Unsafe }
        val player = LocalPlayer::class.java.cast(unsafe.allocateInstance(LocalPlayer::class.java))
        val inventory = Inventory(player)
        Player::class.java.getDeclaredField("inventory").also { it.isAccessible = true }.set(player, inventory)
        val module = "test:equipment_carried"
        val presentation = ResourceLocation.parse(module)
        val kinds = LayoutKind.entries.toSet()
        val builder = ModuleRegistry.Builder().apply {
            register(ModuleDefinition(module, module, kinds, InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("default", module, FootprintSpec.Fixed(ModuleGridSize(19, 8)))), carried = true))
        }
        ClientCarriedContainers.register(presentation, module, { address, stack ->
            (address == playerOffhand() && stack.`is`(Items.SHIELD)) ||
                (address == playerChest() && stack.`is`(Items.LEATHER_CHESTPLATE))
        }, mapOf(presentation to ClientCarriedPresentation(setOf("default")) { null }))
        for (kind in kinds) {
            inventory.setItem(40, ItemStack(Items.SHIELD))
            inventory.setItem(38, ItemStack(Items.LEATHER_CHESTPLATE))
            val layout = LayoutSession(kind, builder.freeze()).also { it.resize(900, 600) }
            val tabs = CarriedContainerTabs(layout)
            val store = LayoutPresentationPersistence(layout, { null }, tabs)
            val frame = SharedOverlayRenderFrame().takeIf { kind == LayoutKind.SHARED_OVERLAY }
            frame?.apply { begin(false); nativeSurface(); paintOverlay() }
            lateinit var host: CarriedTabHost
            host = CarriedTabHost(layout, tabs, { store }, { UiRect(0.0, 0.0, 900.0, 600.0) },
                enabled = { true }, editing = { false }, busy = { frame?.stockInputAllowed == false },
                retainPressDuringPaint = { frame?.awaitingPaint == true }, inputRevision = { 0L }, valid = { true },
                pointerOwner = { x, y -> UiSurface.POPUP.takeIf { host.controls.popupBounds?.contains(x, y) == true } },
                focus = { it.setFocused(true) }, close = {}, selected = {}, organized = {})
            val selected = mutableListOf<SourceAddress>()
            val notices = mutableListOf<String>()
            fun sourceKey(slot: Slot? = null) = host.sourceKey(player, slot, 200.0, 40.0, { true }, { selected += it }, { notices += it })
            fun choose(index: Int, paint: Boolean = true) {
                val bounds = host.controls.popupView!!.rows[index].bounds
                assertTrue(host.controls.press(bounds.left + 1, bounds.top + 1, GLFW_MOUSE_BUTTON_LEFT))
                frame?.apply {
                    begin(false)
                    nativeSurface()
                    assertNotNull(host.controls.popupBounds, "title geometry reads the popup before paintOverlay")
                    assertTrue(host.controls.hasPointerCapture)
                    if (paint) paintOverlay()
                }
                assertTrue(host.controls.release(bounds.left + 1, bounds.top + 1, GLFW_MOUSE_BUTTON_LEFT))
            }
            assertTrue(sourceKey())
            assertEquals(2, host.controls.popupView!!.rows.size)
            if (frame != null) {
                choose(0, paint = false)
                assertTrue(selected.isEmpty(), "release before the overlay is painted cannot open a source")
                frame.paintOverlay()
            }
            choose(0)
            assertEquals(listOf(playerOffhand()), selected)
            assertTrue(sourceKey())
            inventory.setItem(38, ItemStack(Items.LEATHER_CHESTPLATE)) // equal stack, different live source
            choose(1)
            assertEquals(listOf(playerOffhand()), selected)
            assertEquals(listOf("screen.latticeui.carried_tabs.source_changed"), notices)
            assertTrue(sourceKey())
            choose(1)
            assertEquals(listOf(playerOffhand(), playerChest()), selected)
            assertTrue(sourceKey(Slot(inventory, 40, 0, 0)), "a directly hovered source still bypasses the picker")
            assertNull(host.controls.popupBounds)
            assertEquals(playerOffhand(), selected.last())
        }
    }

    @Test fun `both layouts keep each opened or restored tab's own source appearance until retirement`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val red = ItemStack(Items.RED_SHULKER_BOX).apply { set(DataComponents.CUSTOM_NAME, Component.literal("红色物品")) }
            val blue = ItemStack(Items.BLUE_SHULKER_BOX)
            val redTint = DyeColor.RED.textureDiffuseColor or 0xFF000000.toInt()
            screen.sources[playerMain(9)] = red
            screen.sources[playerMain(10)] = blue
            val (box, _, target) = screen.openPair()
            // A new native slot update can arrive before the access invalidation, even before the first render.
            screen.sources[playerMain(9)] = ItemStack(Items.GREEN_SHULKER_BOX)
            val from = screen.bounds(box)
            val into = screen.bounds(target)
            val controls = screen.host.controls
            assertTrue(controls.press(from.left + 12, from.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controls.drag(into.left + 12, into.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controls.release(into.left + 12, into.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            fun pages(fixture: Fixture) = fixture.host.controls.rowsAt(-1.0, -1.0).single().tabs.map { it.page }
            val expectedItems = listOf(Items.RED_SHULKER_BOX, Items.BLUE_SHULKER_BOX)
            assertEquals(expectedItems, pages(screen).map { it.icon?.item })
            assertEquals(Component.literal("红色物品"), pages(screen).first().name)
            assertEquals(redTint, screen.host.shulkerColors()[target])
            assertEquals(listOf(Component.literal("红色物品"), Component.translatable("screen.latticeui.carried_tabs.close_hint")),
                controls.tooltipAt(into.left + 12, into.top + 4))

            val reopened = Fixture(kind)
            reopened.sources[playerMain(9)] = red.copy()
            reopened.sources[playerMain(10)] = blue.copy()
            val grants = listOf(State(110, 201, playerMain(9), 0, bankId = 0, epoch = 4),
                State(110, 202, playerMain(10), 0, bankId = 1, epoch = 4))
            val restored = reopened.transaction.prepareRestore(grants, reopened.sources::get, { true }).commit()
            assertEquals(grants, restored.grants)
            reopened.sources[playerMain(9)] = ItemStack(Items.GREEN_SHULKER_BOX)
            assertEquals(expectedItems, pages(reopened).map { it.icon?.item }, "a restored tab is not rebound to a replacement")
            assertEquals(redTint, reopened.host.shulkerColors().values.single())
        }
    }

    @Test fun `both layouts append through the single page gap and rebind display and collection only to the selected page`() {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val (box, red, target) = screen.openPair()
            val first = screen.bounds(box)
            val into = screen.bounds(target)
            val targetTitle = requireNotNull(screen.title(target))
            val appendX = targetTitle.tabBounds.right - 1
            val rowY = into.top + 4
            val controls = screen.host.controls
            assertEquals(listOf(101L, 102L), screen.host.collectionTokens())

            assertFalse(controls.ownsRow(appendX, rowY), "blank title space is not an existing tab")
            assertFalse(controls.press(appendX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertFalse(controls.release(appendX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            val groupCloseX = requireNotNull(targetTitle.close).left + 1
            assertFalse(controls.press(groupCloseX, rowY, GLFW_MOUSE_BUTTON_LEFT), "the whole-group close is not a page close")
            assertEquals(0, screen.savedCloses)
            assertEquals(LayoutMode.USE, screen.layout.mode)
            assertTrue(controls.press(first.left + 12, first.top + 4, GLFW_MOUSE_BUTTON_LEFT))
            assertEquals(LayoutMode.USE, screen.layout.mode)
            assertTrue(controls.drag(appendX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertEquals(LayoutMode.EDIT, screen.layout.mode)
            assertEquals(box, screen.host.capturedGroupId)
            assertNotNull(controls.dropPreview)
            assertTrue(controls.release(appendX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertEquals(LayoutMode.USE, screen.layout.mode)
            assertFalse(screen.host.organizing)
            assertEquals(listOf(red, CarriedPageId(3, 101)), screen.tabs.groups.single().pages)
            assertEquals(listOf(101L), screen.host.collectionTokens())
            assertEquals(46, screen.host.firstSlots(46).getValue(target))

            val redCell = controls.rowsAt(-1.0, -1.0).single().tabs.single { it.page.id == red }.cell
            val redTabX = redCell.bounds.left + 4
            fun switch() {
                assertTrue(controls.press(redTabX, rowY, GLFW_MOUSE_BUTTON_LEFT))
                assertTrue(controls.release(redTabX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            }
            screen.busy = true
            switch()
            screen.busy = false
            screen.holding = true // Admission forbids organization, not a matching short page press.
            assertEquals(listOf(101L), screen.host.collectionTokens(), "a busy selection was consumed, not deferred")
            val displayFile = screen.store.presentationPath(screen.scope, screen.player, kind)
            FileChannel.open(displayFile.resolveSibling("${displayFile.fileName}.lock"), StandardOpenOption.WRITE).use { channel ->
                channel.lock().use { switch() }
            }
            assertEquals(1, screen.failedEdits)
            assertEquals(listOf(101L), screen.host.collectionTokens(), "failed selection leaves the committed page active")
            assertEquals(playerMain(9), screen.store.carriedContainerPresentations(screen.layout).single().selectedSource)

            switch()
            assertEquals(LayoutMode.USE, screen.layout.mode)
            screen.holding = false
            val slots = InventorySlotDisplay(screen.layout.visibleModuleViews, screen.host.firstSlots(46))
            assertEquals(listOf(102L), screen.host.collectionTokens())
            assertNull(slots.rect(46))
            assertNotNull(slots.rect(46 + 27 + 26), "all 27 slots of the selected bank are presented")
            assertEquals(2, screen.tabs.accesses.size, "selection itself never revokes either access")
            assertEquals(playerMain(10), screen.store.carriedContainerPresentations(screen.layout).single().selectedSource)

            val closeX = redCell.close.left + 1
            assertTrue(controls.press(closeX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controls.release(redTabX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertNotNull(screen.tabs.page(red), "releasing outside the page X cannot close it")
            assertEquals(0, screen.savedCloses)
            assertTrue(controls.press(closeX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controls.release(closeX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertFalse(controls.release(closeX, rowY, GLFW_MOUSE_BUTTON_LEFT))
            assertEquals(1, screen.savedCloses, "the host retires the access and saves exactly once")
            assertNull(screen.tabs.page(red))
            assertEquals(listOf(101L), screen.host.collectionTokens())
            assertEquals(into, screen.bounds(target))
            assertEquals(listOf(playerMain(9)), screen.store.carriedContainerPresentations(screen.layout).single().sources,
                "a closed member is no longer eligible for automatic presentation")
        }
    }

    @Test fun `merging preserves the target window and splitting over its content creates an active pinned peer`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val name = Component.literal("Tools").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
            f.sources[playerMain(9)] = ItemStack(Items.RED_SHULKER_BOX).apply { set(DataComponents.CUSTOM_NAME, name) }
            val (source, _, target) = f.openPair()
            val bar = HostTaskbar(f.layout, f.panel, f.host, f.persistence, { null }, { true },
                { true }, { true }, {}, {}, { error("unexpected close") }, { error(it) })
            bar.resize(1200, 818, true)
            fun hint(id: String) = bar.tooltip(f.iconX(id), 809.0)
            val single = HostTaskbar.Hint.Carried(listOf(name))
            val other = HostTaskbar.Hint.Carried(listOf(f.sources.getValue(playerMain(10)).hoverName))
            assertEquals(single, hint(source))
            assertEquals(other, hint(target))
            assertTrue(f.layout.setWindowPinned(target, true))
            val initial = f.icons()
            val sourceBounds = f.bounds(source)
            val before = requireNotNull(f.layout.visibleModuleView(target))
            val bounds = f.bounds(target)
            val controls = f.host.controls
            val moving = f.tabs.group(source)!!.current
            assertTrue(controls.press(sourceBounds.left + 12, sourceBounds.top + 4, 0))
            assertTrue(controls.drag(bounds.left + 12, bounds.top + 4, 0))
            assertNotNull(controls.dropPreview?.marker)
            assertTrue(controls.release(bounds.left + 12, bounds.top + 4, 0))
            assertEquals(target, f.layout.activeWindowId)
            assertEquals(moving, f.tabs.group(target)?.current)
            assertEquals(initial - source, f.icons())
            val pair = HostTaskbar.Hint.Carried(listOf(name, Component.translatable("screen.latticeui.taskbar.container_count", 2)))
            assertEquals(pair, hint(target))
            f.layout.toggleWindowsHidden()
            assertTrue(f.layout.visibleModuleViews.isEmpty())
            assertEquals(pair, hint(target))
            f.layout.toggleWindowsHidden()
            val merged = requireNotNull(f.layout.visibleModuleView(target))
            assertEquals(before.displayBounds, merged.displayBounds)
            assertEquals(before.size, merged.size)
            assertTrue(merged.alwaysOnTop)

            assertTrue(controls.press(bounds.left + 12, bounds.top + 4, 0))
            assertTrue(controls.drag(bounds.left + 30, bounds.top + 22, 0))
            assertEquals(bounds.translated(18.0, 18.0), controls.dropPreview?.bounds)
            assertTrue(controls.release(bounds.left + 30, bounds.top + 22, 0))
            val detached = requireNotNull(f.tabs.groupForPage(moving)).instanceId
            val split = requireNotNull(f.layout.visibleModuleView(detached))
            assertEquals(detached, f.layout.activeWindowId)
            assertEquals(detached, f.icons().last())
            assertEquals(other, hint(target))
            assertEquals(single, hint(detached))
            assertTrue(split.alwaysOnTop)
            assertEquals(before.size, split.size)
            assertEquals(before.titleDisplay, split.titleDisplay)
            assertEquals(before.variantId, split.variantId)
            assertEquals(bounds, f.bounds(target))
            assertEquals(2, f.tabs.accesses.size)
        }
    }

    @Test fun `title pin and group grip use the idle window gate and a held stack never turns a move into a merge`() {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val (source, _, target) = f.openPair()
            val ui = LayoutUiSession(f.layout, editAllowed = { !f.holding && !f.busy },
                minimizeAllowed = { !f.busy }, saveLayoutEdit = f.persistence::saveTarget)
            ui.syncGeometry(1200, 800)
            f.holding = true
            val title = requireNotNull(f.title(source))
            val pin = requireNotNull(title.pin)
            val y = pin.top + 4
            assertTrue(ui.pressTitle(title, pin.left + 2, y, 0, 1))
            assertTrue(ui.mouseReleased(pin.right + 2, y, 0, title))
            assertFalse(f.layout.visibleModuleView(source)!!.alwaysOnTop)
            assertTrue(ui.pressTitle(title, pin.left + 2, y, 0, 1))
            f.busy = true
            assertTrue(ui.mouseReleased(pin.left + 2, y, 0, title))
            assertFalse(f.layout.visibleModuleView(source)!!.alwaysOnTop)
            f.busy = false
            assertTrue(ui.pressTitle(title, pin.left + 2, y, 0, 1))
            assertTrue(ui.mouseReleased(pin.left + 2, y, 0, title))
            val pinned = requireNotNull(f.title(source))
            assertTrue(pinned.alwaysOnTop)
            val x = requireNotNull(pinned.grab).left + 3
            val into = f.bounds(target)
            val dx = into.left - f.bounds(source).left
            val dy = into.top - f.bounds(source).top
            assertTrue(ui.pressTitle(pinned, x, y, 0, 1))
            assertTrue(ui.mouseDragged(x + dx, y + dy, 0))
            assertTrue(ui.draggingModule)
            assertEquals(into, f.bounds(source))
            assertTrue(ui.mouseReleased(x + dx, y + dy, 0))
            assertEquals(into, f.bounds(source))
            assertEquals(2, f.tabs.groups.size)
            assertTrue(f.holding)
            assertTrue(requireNotNull(f.title(target)).hits().isEmpty())
            assertFalse(f.host.controls.ownsRow(into.left + 3, into.top + 4))
        }
    }

    @Test fun `both layouts move the whole group from the empty tail without capturing tabs or page closes`() {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val (box, _, target) = screen.openPair()
            val panel = screen.panel
            panel.syncGeometry(1200, 800)
            val from = screen.bounds(box)
            val into = screen.bounds(target)
            val title = requireNotNull(screen.title(target))
            val x = title.tabBounds.right - 1
            val y = title.bounds.top + 4
            val controls = screen.host.controls
            assertTrue(panel.pressTitle(title, x, y, 0))
            assertTrue(panel.mouseReleased(x, y, 0, title))
            assertEquals(LayoutMode.USE, screen.layout.mode)
            assertTrue(controls.press(from.left + 12, from.top + 4, 0))
            assertTrue(controls.drag(x, y, 0))
            assertTrue(controls.release(x, y, 0))
            val group = screen.tabs.groups.single()
            val cells = controls.rowsAt(-1.0, -1.0).single().tabs.map { it.cell }
            assertEquals(2, cells.size)
            for (cell in cells) {
                assertFalse(panel.pressTitle(title, cell.bounds.left + 1, y, 0))
                assertFalse(panel.pressTitle(title, cell.close.left + 1, y, 0))
            }
            assertTrue(panel.pressTitle(title, x, y, 0))
            val dx = from.left - into.left
            val dy = from.top - into.top
            assertTrue(panel.mouseDragged(x + dx, y + dy, 0))
            assertTrue(panel.ui.draggingModule)
            assertFalse(screen.host.organizing)
            assertTrue(panel.mouseReleased(x + dx, y + dy, 0))
            assertEquals(from, screen.bounds(target))
            assertEquals(group, screen.tabs.groups.single())
            assertEquals(LayoutMode.USE, screen.layout.mode)
        }
    }

    @Test fun `keyboard can open the shulker auxiliary panel from the real property editor after layout sync`() {
        for (kind in LayoutKind.entries) {
            val screen = Fixture(kind)
            val (box) = screen.openPair()
            screen.panel.syncGeometry(1200, 800)
            val bounds = screen.bounds(box)
            val title = requireNotNull(screen.title(box))
            assertTrue(screen.panel.pressTitle(title, bounds.left + 3, bounds.top + 2, GLFW_MOUSE_BUTTON_RIGHT))
            assertTrue(screen.panel.mouseReleased(bounds.left + 3, bounds.top + 2, GLFW_MOUSE_BUTTON_RIGHT, title))
            screen.panel.syncGeometry(1200, 800)
            val organize = Component.translatable("screen.latticeui.carried_tabs.manage")
            repeat(screen.panel.inPlaceWidgets.size) {
                if (screen.panel.inPlaceWidgets.none { it.isFocused && it.message == organize }) {
                    assertTrue(screen.panel.keyPressed(GLFW_KEY_TAB, 0, GLFW_MOD_SHIFT))
                }
            }
            assertTrue(screen.panel.inPlaceWidgets.any { it.isFocused && it.message == organize })
            withNativeWidgetAudio { assertTrue(screen.panel.keyPressed(GLFW_KEY_ENTER, 0, 0)) }
            assertNotNull(screen.host.controls.popupBounds, "$kind Organize tabs button must have usable keyboard focus")
            assertTrue(screen.host.controls.narration.isFocused)
            assertTrue(screen.host.controls.keyPressed(GLFW_KEY_ESCAPE, 0, 0))
            assertNull(screen.host.controls.popupBounds)
            assertEquals(LayoutMode.USE, screen.layout.mode)
        }
    }

    @Test fun `a second button over host surfaces never takes the native release in either order`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val (first, _, second) = f.openPair()
            val bar = HostTaskbar(f.layout, f.panel, f.host, f.persistence, { null }, { true },
                { true }, { true }, {}, {}, { error("unexpected close") }, { error(it) })
            bar.resize(1200, 818, true)
            f.panel.toggleOpen()
            f.panel.rebuild(1200, 800) { it }
            val blank = requireNotNull(f.panel.pointerBounds)
            val title = requireNotNull(f.title(first)).bounds
            val native = NativePointerPress()
            val route = f.route(bar, native)
            for ((x, y, button) in listOf(Triple(blank.left + 1, blank.top + 1, 1),
                Triple(title.left + 2, title.top + 2, 2), Triple(f.iconX(first), 809.0, 1))) {
                for (nativeFirst in listOf(true, false)) {
                    ClientModuleInputRetirement.newMousePress(0)
                    native.begin(0)
                    ClientModuleInputRetirement.newMousePress(button)
                    assertTrue(route.press(x, y, button))
                    assertFalse(bar.modal || f.panel.hasPointerCapture)
                    assertTrue(route.drag(x, y, button) { error("unexpected panel drag") })
                    assertEquals(second, f.layout.activeWindowId)
                    for (released in if (nativeFirst) listOf(0, button) else listOf(button, 0)) {
                        val consumed = route.release(x, y, released) { error("unexpected panel release") }
                        assertEquals(released == button, consumed)
                        if (!consumed) {
                            assertTrue(native.awaitingRelease(released))
                            native.release(released).invoke()
                        }
                    }
                    assertNull(native.button)
                    assertFalse(ClientModuleInputRetirement.isRetiredMouse(button))
                }
            }
            assertTrue(route.press(f.iconX(first), 809.0, 0))
            assertTrue(route.release(f.iconX(first), 809.0, 0) { error("unexpected panel release") })
            assertEquals(first, f.layout.activeWindowId)
        }
    }

    @Test fun `catalog focus never unhides or drags and does not replay a release after the reply`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val (first, _, second) = f.openPair()
            var waiting = true
            val bar = HostTaskbar(f.layout, f.panel, f.host, f.persistence, { null }, { true },
                { !waiting }, { true }, { error("no input reset") }, { error("no rebuild") },
                { error("no close") }, { error(it) }, awaitingCatalog = { waiting })
            val route = f.route(bar)
            bar.resize(1200, 818, true)
            val icons = f.icons()
            fun press() {
                ClientModuleInputRetirement.newMousePress(0)
                assertTrue(route.press(f.iconX(first), 809.0, 0))
                assertFalse(bar.modal)
            }
            f.layout.toggleWindowsHidden()
            press()
            assertTrue(route.release(f.iconX(first), 809.0, 0) { error("unexpected panel release") })
            assertTrue(f.layout.windowsHidden)
            f.layout.toggleWindowsHidden()
            press()
            assertEquals(first, f.layout.activeWindowId)
            waiting = false
            assertTrue(route.drag(f.iconX(second), 809.0, 0) { error("unexpected panel drag") })
            assertTrue(route.release(f.iconX(second), 809.0, 0) { error("unexpected panel release") })
            assertEquals(first, f.layout.activeWindowId)
            assertEquals(icons, f.icons())
        }
    }

    @Test fun `both hosts dismiss properties on the first bar press without acting on entries blank space or gear`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val (first, _, second) = f.openPair()
            val bar = HostTaskbar(f.layout, f.panel, f.host, f.persistence, { null }, { true },
                { true }, { true }, {}, {}, { error("unexpected close") }, { error(it) })
            val route = f.route(bar)
            bar.resize(1200, 818, true)
            bar.minimize(second)
            for ((x, button) in listOf(f.iconX(second) to 0, f.iconX(second) to 1, 9.0 to 0, 1185.0 to 0, 1198.0 to 0)) {
                f.panel.syncGeometry(1200, 800)
                val title = requireNotNull(f.title(first))
                val b = f.bounds(first)
                assertTrue(f.panel.pressTitle(title, b.left + 3, b.top + 2, 1))
                assertTrue(f.panel.mouseReleased(b.left + 3, b.top + 2, 1, title))
                assertTrue(f.panel.modulePanelOpen)
                ClientModuleInputRetirement.newMousePress(button)
                assertTrue(route.press(x, 809.0, button))
                assertFalse(f.panel.modulePanelOpen || f.panel.isOpen || bar.modal || f.layout.windowsHidden)
                assertEquals(LayoutMode.USE, f.layout.mode)
                assertEquals(second, f.layout.minimizedModuleViews.single().instanceId)
                assertTrue(route.release(10.0, 20.0, button) { assertTrue(f.panel.mouseReleased(10.0, 20.0, button)) })
                assertFalse(f.panel.hasPointerCapture || f.panel.awaitingRelease(button))
            }
        }
    }

    @Test fun `both hosts switch and move carried windows with a held stack but refuse a held close`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val (first, _, second) = f.openPair()
            val notices = mutableListOf<String>()
            val bar = HostTaskbar(f.layout, f.panel, f.host, f.persistence, { null }, { true },
                { !f.busy }, { !f.holding }, {}, {}, { error("unexpected close") }, notices::add)
            val route = f.route(bar)
            bar.resize(1200, 818, true)
            fun click(x: Double, y: Double, button: Int = 0) {
                ClientModuleInputRetirement.newMousePress(button)
                assertTrue(route.press(x, y, button))
                if (bar.capturing) {
                    assertTrue(bar.release(x, y, button))
                } else {
                    assertTrue(route.drag(10.0, 20.0, button) { error("not a panel drag") })
                    assertTrue(route.release(10.0, 20.0, button) { error("not a panel release") })
                }
                assertFalse(ClientModuleInputRetirement.isRetiredMouse(button))
            }
            try {
                f.holding = true
                val order = f.icons()
                bar.minimize(second)
                bar.minimize(first)
                assertEquals(listOf(second, first), f.layout.minimizedModuleViews.map { it.instanceId })
                assertTrue(f.host.collectionTokens().isEmpty())
                click(9.0, 809.0)
                f.busy = true
                click(f.iconX(second), 809.0)
                assertEquals(2, f.layout.minimizedModuleViews.size)
                f.busy = false
                click(f.iconX(second), 809.0)
                assertTrue(f.layout.isModuleExpanded(second))
                assertFalse(f.layout.isModuleExpanded(first))
                assertEquals(listOf(102L), f.host.collectionTokens())
                click(f.iconX(first), 809.0, 1)
                click(f.iconX(first), 791.0)
                assertEquals(listOf("screen.latticeui.taskbar.empty_hand"), notices)
                click(f.iconX(first), 809.0, 1)
                click(f.iconX(first), 773.0)
                assertTrue(bar.modal)
                assertNotNull(bar.placementGrid)
                assertTrue(bar.key(GLFW_KEY_ESCAPE, 1))
                assertTrue(ClientModuleInputRetirement.consumeKeyRelease(GLFW_KEY_ESCAPE, 1))
                assertFalse(bar.modal)
                assertEquals(first, f.layout.minimizedModuleViews.single().instanceId)
                click(f.iconX(first), 809.0, 1)
                click(f.iconX(first), 773.0)
                click(100.0, 100.0)
                assertFalse(bar.modal)
                assertTrue(f.layout.isModuleExpanded(first))
                assertEquals(first, f.layout.activeWindowId)
                assertEquals(listOf(101L, 102L), f.host.collectionTokens())
                val original = f.bounds(first)
                click(f.iconX(first), 809.0, 1)
                click(f.iconX(first), 773.0)
                assertNotNull(bar.placementGrid)
                click(300.0, 100.0)
                assertNotEquals(original, f.bounds(first))
                click(f.iconX(second), 809.0)
                assertEquals(second, f.layout.activeWindowId)
                click(f.iconX(second), 809.0)
                assertFalse(f.layout.isModuleExpanded(second))
                assertEquals(order, f.icons())
                assertTrue(f.holding)
            } finally { ClientModuleInputRetirement.clear() }
        }
    }

    @Test fun `pin and minimize menus and both show windows paths preserve independent icon order`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val (first, _, second) = f.openPair()
            val order = f.icons()
            var refreshes = 0
            val bar = HostTaskbar(f.layout, f.panel, f.host, f.persistence, { null }, { true },
                { !f.busy }, { !f.holding }, {}, { refreshes++ }, { id ->
                    f.persistence.closeModule(id) { error("expected an ordinary window") }
                }, { error(it) })
            bar.resize(1200, 818, true)
            fun click(x: Double, y: Double = 809.0, button: Int = 0) {
                ClientModuleInputRetirement.newMousePress(button)
                assertTrue(bar.press(x, y, button))
                assertTrue(bar.release(x, y, button) || ClientModuleInputRetirement.consumeMouseRelease(button))
            }
            fun menu(id: String, row: Int) {
                click(f.iconX(id), button = 1)
                assertTrue(bar.modal)
                click(f.iconX(id), 737.0 + row * 18)
            }
            try {
                menu(first, 0)
                assertTrue(f.layout.visibleModuleView(first)!!.alwaysOnTop)
                menu(second, 1)
                assertFalse(f.layout.isModuleExpanded(second))
                val before = f.layout.visibleModuleViews
                val refreshed = refreshes
                f.holding = true
                click(1198.0)
                assertTrue(f.layout.windowsHidden)
                assertTrue(f.layout.visibleModuleViews.isEmpty())
                assertEquals(order, f.icons())
                assertTrue(f.host.collectionTokens().isEmpty())
                click(1198.0)
                assertEquals(before, f.layout.visibleModuleViews)
                assertEquals(refreshed + 2, refreshes)
                click(1198.0)
                click(f.iconX(first))
                assertFalse(f.layout.windowsHidden)
                assertEquals(first, f.layout.activeWindowId)
                assertFalse(f.layout.isModuleExpanded(second))
                click(1198.0)
                click(f.iconX(second))
                assertEquals(second, f.layout.activeWindowId)
                assertEquals(first, f.layout.visibleModuleViews.last().instanceId)
                assertTrue(f.layout.minimizedModuleViews.isEmpty())
                menu(first, 0)
                assertFalse(f.layout.visibleModuleView(first)!!.alwaysOnTop)
                menu(first, 1)
                menu(first, 1)
                assertEquals(first, f.layout.activeWindowId)
                assertEquals(order, f.icons())
                f.holding = false
                f.layout.taskbarModuleViews.firstOrNull { !it.type.isCarried }?.let { ordinary ->
                    menu(ordinary.instanceId, 3)
                    assertEquals(order - ordinary.instanceId, f.icons())
                }
            } finally { ClientModuleInputRetirement.clear() }
        }
    }

    @Test fun `icon drag commits once on drop without activation and stale captures never reach the underlying host`() = withNativeWidgetAudio {
        for (kind in LayoutKind.entries) {
            val f = Fixture(kind)
            val (first, _, second) = f.openPair()
            var enabled = true
            val bar = HostTaskbar(f.layout, f.panel, f.host, f.persistence, { null }, { enabled },
                { !f.busy }, { true }, {}, {}, { error("unexpected close") }, { error(it) })
            bar.resize(1200, 818, true)
            fun start() {
                ClientModuleInputRetirement.newMousePress(0)
                assertTrue(bar.press(f.iconX(first), 809.0, 0))
                assertTrue(bar.capturing && bar.owns(1.0, 1.0))
                assertFalse(ClientModuleInputRetirement.isRetiredMouse(0))
            }
            try {
                val original = f.icons()
                val active = f.layout.activeWindowId
                start()
                assertTrue(bar.drag(f.iconX(second), 809.0, 0))
                assertEquals(original, f.icons())
                assertTrue(bar.release(f.iconX(second), 809.0, 0))
                assertFalse(bar.capturing)
                val reordered = original.dropLast(2) + listOf(second, first)
                assertEquals(reordered, f.icons())
                assertEquals(active, f.layout.activeWindowId)
                assertTrue(f.persistence.savePending())
                val saved = f.persistence.presentations.associateBy { it.selectedSource }
                assertTrue(saved.getValue(playerMain(10)).presentation.window!!.taskbar <
                    saved.getValue(playerMain(9)).presentation.window!!.taskbar)

                start()
                assertTrue(bar.drag(15.0, 20.0, 0))
                assertTrue(bar.release(15.0, 20.0, 0))
                start()
                assertTrue(bar.drag(f.iconX(second), 809.0, 0))
                assertTrue(bar.key(GLFW_KEY_ESCAPE, 1))
                assertTrue(ClientModuleInputRetirement.consumeKeyRelease(GLFW_KEY_ESCAPE, 1))
                assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0))
                start()
                f.busy = true
                assertTrue(bar.release(f.iconX(first), 809.0, 0))
                f.busy = false
                start()
                f.invalid = 101
                assertTrue(bar.release(f.iconX(first), 809.0, 0))
                f.invalid = null
                start()
                enabled = false
                bar.resize(1200, 818, false)
                assertFalse(bar.modal)
                assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0))
                assertFalse(bar.owns(1198.0, 809.0))
                assertEquals(bar.gear, bar.exclusion)
                assertEquals(reordered, f.icons())
                assertEquals(active, f.layout.activeWindowId)
                assertTrue(f.layout.minimizedModuleViews.isEmpty())
            } finally { ClientModuleInputRetirement.clear() }
        }
    }

    @Test fun `actual native hosts use the tested adapter for slots collection and matching release`() {
        val client = "com/nullsora/latticeui/client/"
        val host = "${client}host/CarriedTabHost"
        val controls = "${client}host/HostPointerRoute"
        assertTrue(readCompiledClass(controls).methods.single { it.name == "release" }
            .instructions.filterIsInstance<MethodInsnNode>().any {
                it.owner == "${client}interaction/CarriedTabControls" && it.name == "release"
            })
        for ((type, release) in listOf("LatticeInventoryScreen" to "preModuleRelease", "SharedOverlayHost" to "mouseReleased")) {
            val screen = readCompiledClass("${client}host/$type")
            val calls = screen.methods.associate { it.name to it.instructions.filterIsInstance<MethodInsnNode>() }
            assertTrue(calls.getValue("refreshDisplay").any { it.owner == host && it.name == "firstSlots" })
            assertTrue(calls.values.flatten().any { it.owner == host && it.name == "collectionTokens" })
            val releaseCalls = calls.filterKeys { it.startsWith(release) }.values.single { calls ->
                calls.any { it.owner == controls && it.name == "release" }
            }
            val tabRelease = releaseCalls.indexOfFirst { it.owner == controls && it.name == "release" }
            val geometry = releaseCalls.indexOfFirst { it.name.startsWith(if (type == "SharedOverlayHost") "synchronizeGeometry" else "syncGeometry") }
            assertTrue(geometry in 0 until tabRelease, "$type must reconcile geometry before consuming a tab release")
            if (type == "LatticeInventoryScreen") {
                val refresh = calls.getValue("refreshDisplay")
                val retire = refresh.indexOfFirst { it.name == "cancelNativeGesture" }
                val discard = refresh.indexOfFirst { it.name == "cancelNativeCallbacks" }
                assertTrue(retire in 0 until discard, "Retire the busy press before discarding its deferred native release")
            } else {
                assertTrue(calls.getValue("carriedTabKeyboardAvailable").any { it.name == "nativeRecipeSearchFocused" })
                assertTrue(calls.getValue("nativeRecipeKeyRoute").any { it.name == "nativeRecipeSearchFocused" })
                val keyRoute = calls.getValue("keyPressedAttached")
                assertTrue(keyRoute.indexOfFirst { it.name == "nativeRecipeSearchFocused" } in
                    0 until keyRoute.indexOfFirst { it.name == "carriedTabKey" })
                assertTrue(calls.getValue("pressCarriedTab").any { it.name == "clearNativeRecipeSearchFocus" })
                assertTrue(calls.getValue("mousePressedAttached").any { it.name == "clearNativeRecipeSearchFocus" })
            }
        }
    }

    private inner class Fixture(kind: LayoutKind) {
        val store = LayoutStore(root)
        val scope = LayoutEnvironment.multiplayer("${kind.name.lowercase()}.example")
        val player = UUID(0, 26)
        val layout = store.open(scope, kind, playerId = player)
            .also { it.resize(1200, 800) }
        val tabs = CarriedContainerTabs(layout)
        val persistence = LayoutPresentationPersistence(layout, { store }, tabs)
        val transaction = CarriedPresentationTransaction(layout, persistence, tabs)
        var busy = false
        var invalid: Long? = null
        var holding = false
        var failedEdits = 0
        var savedCloses = 0
        val sources = mutableMapOf<SourceAddress, ItemStack>()
        val panel: ManagementPanel = ManagementPanel(layout, {}, {}, inputFont = { null },
            carriedPageCount = { tabs.group(it)?.pages?.size ?: 0 },
            organizeCarriedTabs = { host.controls.openAuxiliary(it) })
        val host: CarriedTabHost = CarriedTabHost(layout, tabs, { persistence },
            viewport = { UiRect(0.0, 0.0, 1200.0, 800.0) },
            enabled = { true }, editing = { panel.modulesEditable },
            busy = { busy || panel.hasPointerCapture || layout.hasInputConsumption },
            inputRevision = { panel.ui.inputRevision }, valid = { it.token != invalid },
            pointerOwner = ::owner, focus = { it.setFocused(true) },
            close = ::closePage, selected = {}, organized = { if (!it) failedEdits++ }, title = ::title,
            canOrganize = { !busy && !holding }, organizingChanged = panel.ui::tabOrganization)

        private fun closePage(page: CarriedPageId) {
            assertTrue(transaction.retire(listOf(page), true) { _, _ -> false })
            host.controls.retire() // Mirrors the real hosts' synchronous display retirement.
            assertTrue(persistence.saveAfterCarriedAction())
            savedCloses++
        }

        fun bounds(id: String) = layout.visibleModuleViews.single { it.instanceId == id }.displayBounds!!
        fun icons() = layout.taskbarModuleViews.map { it.instanceId }
        fun iconX(id: String): Double {
            val ids = icons()
            val index = ids.indexOf(id)
            require(index >= 0)
            return 600.0 - 9 * ids.size + index * 18 + 9
        }

        private fun titles() = ModuleTitleBars.project(layout.visibleModuleViews, UiRect(0.0, 0.0, 1200.0, 800.0),
            emptyList(), -1.0, -1.0, canHover = false).titles
        fun title(id: String) = titles().firstOrNull { it.instanceId == id }

        private fun owner(x: Double, y: Double): UiSurface? = UiSurfaceOrder.pointerOwner(x, y,
            layout.visibleModuleViews.mapNotNull { it.displayBounds?.let { bounds -> UiSurfaceHit(UiSurface.MODULE, bounds) } } +
                titles().flatMap { it.hits() } +
                panel.surfaceHits + listOfNotNull(host.controls.popupBounds?.let { UiSurfaceHit(UiSurface.POPUP, it) }))

        fun route(bar: HostTaskbar, native: NativePointerPress = NativePointerPress()) =
            HostPointerRoute(bar, panel, host, { _, _, _ -> false }, { _, _, _ -> false }, { _, _, _ -> false },
                native, { native.button != null }) { x, y -> bar.owns(x, y) || owner(x, y) != null }

        fun openPair(): Triple<String, CarriedPageId, String> = withNativeWidgetAudio {
            fun open(token: Long, bank: Int): String {
                val grant = State(token, token, playerMain(bank + 9), 0, bankId = bank, epoch = 3)
                val source = sources.getOrPut(grant.source) { ItemStack(Items.SHULKER_BOX) }
                val request = OpenRequest(token, grant.source, source.copy(), grant.kind,
                    requireNotNull(layout.planCarriedContainerOpen(true)))
                val prepared = requireNotNull(transaction.prepareOpen(grant, sources::get, { request }, { true }) {
                    fail<Unit>("opening a tab fixture should fit")
                })
                assertTrue(prepared.commit())
                assertTrue(persistence.rememberOpen(grant))
                return requireNotNull(tabs.groupForPage(CarriedPageId(grant.epoch, grant.token))).instanceId
            }
            val first = open(101, 0)
            Triple(first, CarriedPageId(3, 102), open(102, 1))
        }
    }
}

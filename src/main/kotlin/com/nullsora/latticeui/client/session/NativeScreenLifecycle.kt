package com.nullsora.latticeui.client.session
import com.nullsora.latticeui.client.host.LatticeInventoryScreen
import com.nullsora.latticeui.client.host.SharedOverlayHost
import com.nullsora.latticeui.client.interaction.ScreenInputRetirement
import com.nullsora.latticeui.client.actions.ClientHostInteraction
import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState

import com.mojang.blaze3d.platform.InputConstants
import com.nullsora.latticeui.api.client.PageOpenResult
import com.nullsora.latticeui.shared.menu.NativeMenuAccess as CarriedContainerAccess
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.DeathScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.gui.screens.inventory.MenuAccess
import net.minecraft.network.Connection
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.level.GameType
import org.lwjgl.glfw.GLFW
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement

/** Fixed-version native adapter. No recipe-provider classes, saved handles or Menu recreation. */
internal object NativeScreenLifecycle {
    private val lifecycle = NativePageLifecycle<Screen> { Minecraft.getInstance().screen }
    private val input = ScreenInputRetirement<Screen>(lifecycle::tracks)
    @JvmStatic fun observeMousePress(screen: Screen, button: Int) = input.mousePressed(screen, button)
    @JvmStatic fun observeMouseRelease(button: Int) = input.mouseReleased(button)
    @JvmStatic fun observeKeyPress(screen: Screen, key: Int, scan: Int) = input.keyPressed(screen, key, scan)
    @JvmStatic fun observeKeyRelease(key: Int, scan: Int) = input.keyReleased(key, scan)
    @JvmStatic fun rawKey(key: Int, scan: Int, action: Int) = input.rawKey(key, scan, action)

    private class Environment(private val menu: AbstractContainerMenu) {
        private val client = Minecraft.getInstance()
        val player = client.player
        private val playerId = player?.uuid
        private val world = client.level
        private val connection = client.connection?.connection
        private val server = client.singleplayerServer
        private val endpoint = client.currentServer?.ip
        fun valid(): Boolean {
            if (player == null || world == null || client.player !== player || player.uuid != playerId || client.level !== world ||
                client.connection?.connection !== connection || connection?.isConnected != true ||
                client.singleplayerServer !== server || client.currentServer?.ip != endpoint ||
                !player.isAlive || player.isRemoved || !CarriedContainerClientState.allowsAccessMode(client) ||
                player.containerMenu !== menu || !CarriedContainerAccess.hasNativeShape(menu)) return false
            return try { menu.stillValid(player) } catch (failure: Throwable) {
                if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                false
            }
        }
    }

    fun captureEnvironment(menu: AbstractContainerMenu): () -> Boolean = Environment(menu)::valid

    fun registerInventory(screen: LatticeInventoryScreen) {
        val environment = Environment(screen.menu)
        lifecycle.register(screen, NativePageLifecycle.ReturnTarget(environment::valid,
            { LatticeInventoryScreen(requireNotNull(environment.player)) },
            { (it as LatticeInventoryScreen).nativePageReturned() })) { departure ->
            screen.retire(nativePage = departure == NativePageLifecycle.Departure.NATIVE_PAGE)
        }
    }
    fun registerShared(screen: AbstractContainerScreen<*>, retire: () -> Unit) {
        val environment = Environment(screen.menu)
        lifecycle.register(screen, NativePageLifecycle.ReturnTarget(environment::valid, { it },
            { SharedOverlayHost.nativePageReturned(it) })) { retire() }
    }
    fun open(screen: Screen, open: Runnable): PageOpenResult = lifecycle.open(screen, open)
    fun canReturnFrom(page: Screen, parent: Screen) = lifecycle.canReturnFrom(page, parent)
    fun closePage(page: Screen, parent: Screen) = lifecycle.closePage(page, parent, page::onClose)
    @JvmStatic fun removing(screen: Screen, next: Screen?, remove: Runnable) {
        val terminal = next is DeathScreen
        // CombatKill may install DeathScreen before Health(0). Use the accepted destination,
        // not a candidate that a later Opening listener could cancel or replace.
        if (terminal && Minecraft.getInstance().screen === screen &&
            (screen is LatticeInventoryScreen || SharedOverlayHost.find(screen) != null))
            CarriedContainerClientState.resetForLifecycle()
        lifecycle.removing(screen, next, terminal, remove)
    }
    fun isMenuDestination(screen: Screen, menu: AbstractContainerMenu): Boolean =
        (lifecycle.removalDestination(screen) as? MenuAccess<*>)?.menu === menu

    @JvmStatic fun preservesMenuOnRemoval(screen: Screen, menu: AbstractContainerMenu, player: Player): Boolean {
        val next = lifecycle.removalDestination(screen) ?: return false
        if ((screen as? AbstractContainerScreen<*>)?.menu !== menu) return false
        val client = Minecraft.getInstance()
        if (!client.isSameThread || client.player !== player || !player.isAlive || player.isRemoved) return false
        if (lifecycle.preservesMenuOnRemoval(screen)) return player.containerMenu === menu
        // A mode transition replaces the inventory view without closing the server's
        // InventoryMenu. This also applies with no carried grants or restore reply.
        if (menu !== player.inventoryMenu || next === screen || client.connection?.connection?.isConnected != true ||
            screen !is LatticeInventoryScreen && screen.javaClass != InventoryScreen::class.java) return false
        val mode = client.gameMode ?: return false
        return when {
            // The picker constructor has already replaced player.containerMenu.
            next is CreativeModeInventoryScreen -> mode.hasInfiniteItems() && player.containerMenu === next.menu &&
                (screen is LatticeInventoryScreen || mode.previousPlayerMode == GameType.SPECTATOR)
            player.containerMenu !== menu -> false
            next is LatticeInventoryScreen -> next.menu === menu && mode.playerMode.isSurvival &&
                mode.previousPlayerMode?.isSurvival == false
            // PlayerInfo can trigger containerTick's spectator transition a tick
            // before CHANGE_GAME_MODE updates the local game mode.
            next is InventoryScreen && next.javaClass == InventoryScreen::class.java -> screen is LatticeInventoryScreen &&
                next.menu === menu && (player.isSpectator || mode.playerMode == GameType.SPECTATOR)
            else -> false
        }
    }
    @JvmStatic fun removed(screen: Screen) = lifecycle.removed(screen)
    fun explicitlyClosed(screen: Screen) = lifecycle.explicitlyClosed(screen)
    fun isReturning(screen: Screen): Boolean = lifecycle.isReturning(screen)
    fun mayAttach(screen: Screen): Boolean = lifecycle.mayAttach(screen)
    fun qualifyReturn(screen: Screen, interactions: ClientHostInteraction, valid: () -> Boolean) =
        lifecycle.qualify(screen, valid, { accept, reject -> interactions.inventoryRequest({ accept() }, reject) },
            { rejectReturn(screen) })
    @JvmStatic fun blocksInput(screen: Screen): Boolean = lifecycle.blocksInput(screen)

    /** null rejects a retired parent; normal opening and other mods' replacements stay untouched. */
    @JvmStatic fun opening(screen: Screen?): Screen? {
        if (screen == null) return null
        return when (val decision = lifecycle.prepareReturn(screen)) {
            NativePageLifecycle.ReturnDecision.Keep -> if (screen is LatticeInventoryScreen && screen.retiredNativeHost) null else screen
            NativePageLifecycle.ReturnDecision.Reject -> { returnUnavailable(); null }
            is NativePageLifecycle.ReturnDecision.Replace -> decision.screen
        }
    }
    /** Called after Minecraft actually assigned/added/initialized its final screen, including reuse. */
    @JvmStatic fun installed() {
        val client = Minecraft.getInstance()
        val screen = client.screen
        VanillaInventoryNavigation.installed(screen)
        input.installed(screen)
        if (screen == null) return
        // Creative -> spectator installs a vanilla inventory, bypassing the
        // Lattice inventory's normal repair of the client-only picker menu.
        val player = client.player
        if (screen.javaClass == InventoryScreen::class.java && player != null &&
            player.containerMenu is CreativeModeInventoryScreen.ItemPickerMenu && client.gameMode?.hasInfiniteItems() == false)
            player.containerMenu = player.inventoryMenu
        if (screen is LatticeInventoryScreen && screen.retiredNativeHost) { rejectReturn(screen); return }
        if (!lifecycle.mayAttach(screen) || !lifecycle.installed(screen)) { rejectReturn(screen); return }
        if (client.screen === screen) SharedOverlayHost.initialized(screen)
    }
    fun rejectReturn(screen: Screen) {
        lifecycle.explicitlyClosed(screen)
        val client = Minecraft.getInstance()
        if (client.screen === screen) {
            returnUnavailable()
            // Do not close whichever different server Menu may now be current.
            client.setScreen(null)
        }
    }
    private fun returnUnavailable() {
        Minecraft.getInstance().gui.setOverlayMessage(Component.translatable("screen.latticeui.native_page.return_unavailable"), false)
    }
    @JvmStatic fun blockedKey(screen: Screen, key: Int, scan: Int): Boolean {
        if (!blocksInput(screen)) return false
        val client = Minecraft.getInstance()
        if (key == GLFW.GLFW_KEY_ESCAPE || client.options.keyInventory.isActiveAndMatches(InputConstants.getKey(key, scan))) screen.onClose()
        return true
    }
    /** Observe both edges even when two mode packets arrive in the same client tick. */
    @JvmStatic fun gameModeChanged(connection: Connection) {
        val client = Minecraft.getInstance()
        if (client.connection?.connection !== connection || !connection.isConnected) return
        val screen = client.screen
        if (!CarriedContainerClientState.allowsAccessMode(client)) {
            CarriedContainerClientState.checkLifecycle()
            if (screen is AbstractContainerScreen<*> && screen !is LatticeInventoryScreen && client.screen === screen)
                lifecycle.suspendOverlay(screen)
            return
        }
        val player = client.player ?: return
        if (client.gameMode?.previousPlayerMode?.isSurvival != false || !player.isAlive || player.isRemoved ||
            screen !is AbstractContainerScreen<*> || player.containerMenu !== screen.menu) return
        // Creative's picker already transitions through InventoryScreen on its own.
        // A spectator inventory or a rapid round trip needs a new inventory owner.
        if (screen is LatticeInventoryScreen || screen.javaClass == InventoryScreen::class.java)
            client.setScreen(InventoryScreen(player))
        else SharedOverlayHost.initialized(screen)
    }

    @JvmStatic fun tick() {
        VanillaInventoryNavigation.tick()
        val screen = Minecraft.getInstance().screen ?: return
        if (lifecycle.blocksInput(screen) && !lifecycle.mayAttach(screen)) rejectReturn(screen)
    }
    @JvmStatic fun invalidateAll() {
        VanillaInventoryNavigation.invalidateAll()
        input.clear()
        lifecycle.invalidateAll()
    }
}

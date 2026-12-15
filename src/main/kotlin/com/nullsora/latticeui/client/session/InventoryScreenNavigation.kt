package com.nullsora.latticeui.client.session

import com.mojang.logging.LogUtils
import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState
import com.nullsora.latticeui.client.host.LatticeInventoryScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import java.lang.ref.WeakReference

/** A synchronous departure, not a native-page parent ticket or an inventory authority. */
internal class InventoryScreenNavigation<S : Any>(private val current: () -> S?) {
    private var transitioning = false
    private var generation = Any()
    private class Choice<S : Any>(screen: S, val environment: () -> Boolean) {
        val screen = WeakReference(screen)
    }
    // One weak root identity, never its old Lattice host or a durable preference.
    private var choice: Choice<S>? = null

    private fun liveChoice(): Choice<S>? {
        val observed = choice ?: return null
        val valid = try { observed.screen.get() != null && observed.environment() }
        catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            false
        }
        if (!valid && choice === observed) choice = null
        return observed.takeIf { valid && choice === it }
    }

    fun opening(candidate: S?, eligible: Boolean, replacement: () -> S): S? =
        if (candidate != null && eligible && liveChoice()?.screen?.get() !== candidate) replacement() else candidate

    /** Only an actual installation ends a root for a new container; child pages and resize keep it. */
    fun installed(screen: S?, supersedesRoot: Boolean) {
        if (current() !== screen) return
        val active = liveChoice() ?: return
        if (screen == null || supersedesRoot && active.screen.get() !== screen) choice = null
    }
    fun explicitlyClosed(screen: S) { if (choice?.screen?.get() === screen) choice = null }
    fun tick() { liveChoice() }
    fun invalidateAll() { choice = null; generation = Any() }

    fun open(owner: S, mayLeave: () -> Boolean, environment: () -> Boolean, close: () -> Unit,
        create: () -> S, install: (S) -> Unit): Boolean {
        if (transitioning || current() !== owner) return false
        transitioning = true
        val attempt = generation
        var prepared: Choice<S>? = null
        var success = false
        try {
            if (!environment() || !mayLeave() || current() !== owner || generation !== attempt) return false
            close()
            // Closing may be canceled or replaced by another mod. Never clobber its result.
            if (!environment() || current() != null || generation !== attempt) return false
            val target = create()
            if (!environment() || current() != null || generation !== attempt) return false
            prepared = Choice(target, environment)
            choice = prepared
            install(target)
            success = liveChoice() === prepared && current() === target && generation === attempt
            return success
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            LogUtils.getLogger().warn("LatticeUI could not leave for the vanilla inventory", failure)
            return false
        } finally {
            if (!success && choice === prepared) choice = null
            transitioning = false
        }
    }
}

/** Fixed 1.21.1 adapter. The same opening policy handles ordinary and explicitly chosen roots. */
internal object VanillaInventoryNavigation {
    private val navigation = InventoryScreenNavigation<Screen> { Minecraft.getInstance().screen }

    @JvmStatic fun opening(candidate: Screen?, current: Screen?): Screen? {
        val client = Minecraft.getInstance()
        val player = client.player
        val eligible = candidate?.javaClass == InventoryScreen::class.java && player != null &&
            CarriedContainerClientState.allowsAccessMode(client) &&
            (player.containerMenu === player.inventoryMenu || current is CreativeModeInventoryScreen &&
                player.containerMenu is CreativeModeInventoryScreen.ItemPickerMenu)
        return navigation.opening(candidate, eligible) { LatticeInventoryScreen(requireNotNull(player)) }
    }

    fun open(owner: LatticeInventoryScreen, mayLeave: () -> Boolean): Boolean {
        val client = Minecraft.getInstance()
        val player = client.player ?: return false
        val environment = NativeScreenLifecycle.captureEnvironment(player.inventoryMenu)
        return navigation.open(owner, mayLeave, environment, owner::onClose,
            { InventoryScreen(player) }, client::setScreen)
    }

    @JvmStatic fun installed(screen: Screen?) = navigation.installed(screen, screen is AbstractContainerScreen<*>)
    @JvmStatic fun explicitlyClosed(screen: Screen) = navigation.explicitlyClosed(screen)
    fun tick() = navigation.tick()
    fun invalidateAll() = navigation.invalidateAll()
}

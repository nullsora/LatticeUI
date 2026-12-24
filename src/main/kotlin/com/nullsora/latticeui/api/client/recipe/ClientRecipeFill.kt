package com.nullsora.latticeui.api.client.recipe

import com.nullsora.latticeui.api.client.ClientHostPresentation
import com.nullsora.latticeui.api.client.commands.CommandSubmission
import com.nullsora.latticeui.api.client.commands.HostCommandPort
import com.nullsora.latticeui.api.commands.CommandAvailability
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.CommandRejection
import com.nullsora.latticeui.api.commands.recipe.RecipeFillAmount
import com.nullsora.latticeui.api.commands.recipe.RecipeFillCommands
import com.nullsora.latticeui.api.commands.recipe.RecipeFillPreview
import com.nullsora.latticeui.api.commands.recipe.RecipeFillQuery
import com.nullsora.latticeui.api.commands.recipe.RecipeFillReport
import com.nullsora.latticeui.api.commands.recipe.RecipeFillRequest
import com.nullsora.latticeui.api.commands.recipe.RecipeFillScope
import com.nullsora.latticeui.client.actions.carried.CarriedContainerClientState
import com.nullsora.latticeui.client.host.LatticeInventoryScreen
import com.nullsora.latticeui.client.host.SharedOverlayHost
import com.nullsora.latticeui.client.rendering.NativeUiPath
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import com.nullsora.latticeui.client.session.RecipeWindowTarget
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.resources.ResourceLocation
import org.lwjgl.glfw.GLFW

/**
 * JEI-independent client entry. For a native-page round trip, open within the module's
 * `ModuleClientContext.openNativePage` and capture from the newly qualified host on return.
 * A retained parent Screen never makes a recipe-page request live.
 */
object ClientRecipeFill {
    @JvmStatic fun canReturnFrom(page: Screen, parent: Screen): Boolean =
        Minecraft.getInstance().isSameThread && NativeScreenLifecycle.canReturnFrom(page, parent)

    /** Close through the provider's real Screen, then wait on that exact native return. */
    @JvmStatic fun returnFromPage(page: Screen, parent: Screen, prompt: ClientRecipeFillPrompt): Boolean {
        if (!Minecraft.getInstance().isSameThread) return false
        val live = NativeScreenLifecycle.closePage(page, parent) ?: return false
        if (!live()) return false
        RecipeFillOverlay.attach(prompt, live)
        return true
    }

    internal fun view(screen: Screen) =
        (screen as? LatticeInventoryScreen)?.carriedView ?: SharedOverlayHost.find(screen)?.carriedView

    @JvmStatic @JvmOverloads
    fun capture(screen: Screen, commands: RecipeFillCommands, recipe: ResourceLocation,
                amount: RecipeFillAmount, stillSelected: () -> Boolean = { true }): ClientRecipeFillAction? {
        val client = Minecraft.getInstance()
        if (!client.isSameThread || client.screen !== screen) return null
        val view = view(screen) ?: return null
        val environment = NativeScreenLifecycle.captureEnvironment(view.menu)
        fun scope(): RecipeFillScope = RecipeFillScope(
            CarriedContainerClientState.readyTokens(view.menu.containerId),
            view.recipeMaterialTokens().toList(),
        )
        fun usable(): Boolean = client.isSameThread && ClientHostPresentation.activeKind(screen) == view.layoutKind && environment() &&
            view.recipeTargetVisible(commands.moduleType) && view.maySubmitCommand() && stillSelected()
        if (view.layoutKind !in commands.preview.hosts || !usable()) return null
        val target = RecipeWindowTarget.capture(view.recipeLayout, commands.moduleType) ?: return null
        val captured = scope()
        val port = CarriedContainerClientState.commandPort(view, commands.moduleType) {
            usable() && target.current(view.recipeLayout)
        }
        return ClientRecipeFillAction(commands, RecipeFillQuery(recipe, amount, captured), port, { result ->
            target.settle(view.recipeLayout, view.interactions.deliveringCurrentReceipt, result)
        }) {
            // Changing selected donors invalidates a future submission, not a receipt already in flight.
            client.isSameThread && scope() == captured
        }
    }
}

/** Overlay on the returned host, not another screen switch. No target should be captured
 * until ready, which includes fresh binding, stock, restoration and queued host actions. */
interface ClientRecipeFillPrompt {
    val closed: Boolean
    /** A transient result can remain visible without intercepting the next host gesture. */
    val blocksInput: Boolean get() = true
    fun tick(screen: Screen, ready: Boolean)
    fun render(screen: Screen, graphics: GuiGraphics, mouseX: Int, mouseY: Int)
    fun press(screen: Screen, mouseX: Double, mouseY: Double)
}

internal object RecipeFillOverlay {
    private class Active(val prompt: ClientRecipeFillPrompt, val live: () -> Boolean)
    private var active: Active? = null

    fun attach(prompt: ClientRecipeFillPrompt, live: () -> Boolean) { active = Active(prompt, live) }

    private fun currentEntry(): Active? {
        val entry = active ?: return null
        val valid = !entry.prompt.closed && entry.live()
        if (active !== entry) return null
        if (!valid) active = null
        return active
    }

    private fun current(screen: Screen?): ClientRecipeFillPrompt? =
        currentEntry()?.prompt?.takeIf { screen === Minecraft.getInstance().screen }

    fun captureFocusGuard(): () -> Boolean {
        val entry = currentEntry() ?: return { true }
        return { active === entry && currentEntry() === entry }
    }

    @JvmStatic fun tick() {
        if (active == null) return
        val screen = Minecraft.getInstance().screen
        val prompt = current(screen) ?: return
        if (screen == null) return
        val view = ClientRecipeFill.view(screen)
        prompt.tick(screen, view != null && !NativeScreenLifecycle.blocksInput(screen) &&
            ClientHostPresentation.activeKind(screen) == view.layoutKind && !view.interactions.busy && view.maySubmitCommand())
    }

    @JvmStatic fun render(screen: Screen, graphics: GuiGraphics, x: Int, y: Int) {
        val prompt = current(screen) ?: return
        UiLayers.render(graphics, UiSurface.POPUP, NativeUiPath.NONE) { prompt.render(screen, graphics, x, y) }
    }
    @JvmStatic fun blocks(screen: Screen) = current(screen)?.blocksInput == true
    @JvmStatic fun key(screen: Screen, key: Int): Boolean {
        if (!blocks(screen)) return false
        if (key == GLFW.GLFW_KEY_ESCAPE) active = null
        return true
    }
    @JvmStatic fun press(screen: Screen, x: Double, y: Double, button: Int): Boolean {
        val prompt = current(screen)?.takeIf { it.blocksInput } ?: return false
        if (button == 0) prompt.press(screen, x, y)
        return true
    }
}

class ClientRecipeFillAction internal constructor(
    private val commands: RecipeFillCommands,
    private val query: RecipeFillQuery,
    private val port: HostCommandPort,
    private val settleFocus: (CommandFinal<RecipeFillReport>) -> Unit,
    private val sameScope: () -> Boolean,
) {
    // Dismissing or replacing the prompt revokes focus, not the command or its receipt.
    private val mayFocus = RecipeFillOverlay.captureFocusGuard()

    fun availability(): CommandAvailability {
        if (!sameScope()) return CommandAvailability.Unavailable(CommandRejection.REFRESH_REQUIRED)
        val preview = port.availability(commands.preview)
        return if (preview is CommandAvailability.Unavailable) preview else port.availability(commands.fill)
    }

    fun preview(result: (CommandFinal<RecipeFillPreview>) -> Unit): CommandSubmission {
        if (!sameScope()) return CommandSubmission.LocalRejected(CommandRejection.REFRESH_REQUIRED)
        return port.submit(commands.preview, query, result)
    }

    fun fill(preview: RecipeFillPreview, result: (CommandFinal<RecipeFillReport>) -> Unit): CommandSubmission {
        if (!sameScope()) return CommandSubmission.LocalRejected(CommandRejection.REFRESH_REQUIRED)
        val ticket = preview.ticket ?: return CommandSubmission.LocalRejected(CommandRejection.INVALID_PARAMETERS)
        return port.submit(commands.fill, RecipeFillRequest(query, ticket)) { final ->
            if (mayFocus()) settleFocus(final)
            result(final)
        }
    }
}

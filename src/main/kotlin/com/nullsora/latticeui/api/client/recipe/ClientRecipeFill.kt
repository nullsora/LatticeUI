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
import com.nullsora.latticeui.client.session.NativeScreenLifecycle
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.resources.ResourceLocation

/**
 * JEI-independent client entry. For a native-page round trip, open within the module's
 * `ModuleClientContext.openNativePage` and capture from the newly qualified host on return.
 * A retained parent Screen never makes a recipe-page request live.
 */
object ClientRecipeFill {
    @JvmStatic fun capture(screen: Screen, commands: RecipeFillCommands, recipe: ResourceLocation,
                           amount: RecipeFillAmount): ClientRecipeFillAction? {
        val client = Minecraft.getInstance()
        if (!client.isSameThread || client.screen !== screen) return null
        val view = (screen as? LatticeInventoryScreen)?.carriedView ?: SharedOverlayHost.find(screen)?.carriedView ?: return null
        val environment = NativeScreenLifecycle.captureEnvironment(view.menu)
        fun scope(): RecipeFillScope = RecipeFillScope(
            CarriedContainerClientState.readyTokens(view.menu.containerId),
            view.recipeMaterialTokens().toList(),
        )
        fun usable(): Boolean = client.isSameThread && ClientHostPresentation.activeKind(screen) == view.layoutKind && environment() &&
            view.recipeTargetVisible(commands.moduleType) && view.maySubmitCommand()
        if (view.layoutKind !in commands.preview.hosts || !usable()) return null
        val captured = scope()
        val port = CarriedContainerClientState.commandPort(view, commands.moduleType, ::usable)
        return ClientRecipeFillAction(commands, RecipeFillQuery(recipe, amount, captured), port) {
            // Changing selected donors invalidates a future submission, not a receipt already in flight.
            client.isSameThread && scope() == captured
        }
    }
}

class ClientRecipeFillAction internal constructor(
    private val commands: RecipeFillCommands,
    private val query: RecipeFillQuery,
    private val port: HostCommandPort,
    private val sameScope: () -> Boolean,
) {
    fun availability(): CommandAvailability = port.availability(commands.preview)

    fun preview(result: (CommandFinal<RecipeFillPreview>) -> Unit): CommandSubmission {
        if (!sameScope()) return CommandSubmission.LocalRejected(CommandRejection.REFRESH_REQUIRED)
        return port.submit(commands.preview, query, result)
    }

    fun fill(preview: RecipeFillPreview, result: (CommandFinal<RecipeFillReport>) -> Unit): CommandSubmission {
        if (!sameScope()) return CommandSubmission.LocalRejected(CommandRejection.REFRESH_REQUIRED)
        val ticket = preview.ticket ?: return CommandSubmission.LocalRejected(CommandRejection.INVALID_PARAMETERS)
        return port.submit(commands.fill, RecipeFillRequest(query, ticket), result)
    }
}

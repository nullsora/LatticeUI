package com.nullsora.latticeui.server.recipe

import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.CommandRejection
import com.nullsora.latticeui.api.commands.recipe.RecipeFillCommands
import com.nullsora.latticeui.api.commands.recipe.RecipeFillPreview
import com.nullsora.latticeui.api.commands.recipe.RecipeFillQuery
import com.nullsora.latticeui.api.server.commands.ServerCommandContext
import com.nullsora.latticeui.api.server.commands.ServerCommands
import com.nullsora.latticeui.api.server.recipe.RecipeFillTargetAdapter
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialCell
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.shared.carried.CarriedKind
import net.minecraft.nbt.NbtIo
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.CraftingRecipe
import net.minecraft.world.item.crafting.RecipeHolder
import net.minecraft.world.level.GameRules
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

internal object RecipeFillCoordinator {
    private val ticketKey = ByteArray(32).also(SecureRandom()::nextBytes)

    fun register(commands: RecipeFillCommands, adapter: RecipeFillTargetAdapter) {
        ServerCommands.registerPreview(commands.preview) { context, query ->
            when (val resolved = resolve(context, query, adapter)) {
                is Refusal -> CommandFinal.Rejected(resolved.reason)
                is Prepared -> CommandFinal.Completed(RecipeFillPreview(resolved.result.report,
                    if (resolved.result.plan == null) null else stamp(context, commands, query, resolved, next = true)))
            }
        }
        ServerCommands.register(commands.fill) { context, request ->
            when (val resolved = resolve(context, request.query, adapter)) {
                is Refusal -> CommandFinal.Rejected(resolved.reason)
                is Prepared -> {
                    if (resolved.result.plan == null || request.preview != stamp(context, commands, request.query, resolved, next = false))
                        CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED)
                    else RecipeFillExecution.execute(context, adapter, resolved.snapshot, resolved.result)
                }
            }
        }
    }

    private sealed interface Resolution
    private data class Refusal(val reason: CommandRejection) : Resolution
    private data class Prepared(val snapshot: RecipeFillSnapshot, val result: RecipeFillPlanner.Result) : Resolution

    private fun resolve(context: ServerCommandContext, query: RecipeFillQuery, adapter: RecipeFillTargetAdapter): Resolution {
        val (player, menu) = context.sender to context.menu
        val authority = CarriedContainerAccess.controller(menu)
        if (!authority.actions.executing || !player.server.isSameThread || player.containerMenu !== menu || player.isCreative)
            return Refusal(CommandRejection.UNAUTHORIZED)
        val ready = CarriedContainerAccess.accesses(player).filter { it.ready }
        val readyTokens = ready.map { it.token }.toSet()
        val submitted = query.scope.ready.toSet()
        val participating = query.scope.participating.toSet()
        if (submitted.size != query.scope.ready.size || submitted != readyTokens ||
            participating.size != query.scope.participating.size || !readyTokens.containsAll(participating) ||
            ready.isEmpty() && authority.banks.values.any { it.session?.ready == false })
            return Refusal(CommandRejection.REFRESH_REQUIRED)

        val found = player.server.recipeManager.byKey(query.recipe).orElse(null)
            ?: return Refusal(CommandRejection.TARGET_MISSING)
        val recipe = found.value() as? CraftingRecipe ?: return Refusal(CommandRejection.UNAVAILABLE)
        @Suppress("UNCHECKED_CAST") // The holder was just checked to contain a CraftingRecipe.
        val holder = found as RecipeHolder<CraftingRecipe>
        if (!recipeAllowed(player, holder)) return Refusal(CommandRejection.UNAUTHORIZED)

        val target = adapter.resolve(context) ?: return Refusal(CommandRejection.TARGET_MISSING)
        val generation = target.generation
        val width = target.width
        val height = target.height
        val needs = RecipeFillPlanner.shape(recipe, width, height) ?: return Refusal(CommandRejection.UNAVAILABLE)
        val inputs = target.inputs
        if (inputs.size != width * height) return Refusal(CommandRejection.STALE_TARGET)
        // A live opener is neither locked nor a recipe donor in the same operation as its bank.
        // Skipping active proofs also prevents return-merging into (and implicitly revoking) one.
        val proofs = authority.banks.values.mapNotNull { it.session?.sourceStack }
        fun proof(stack: ItemStack): Boolean = proofs.any { it === stack }
        fun stock(cell: RecipeMaterialCell): RecipeStock {
            val slot = cell.slot
            val current = slot.item
            val canDivide = !current.isEmpty && !proof(current) && slot.isActive && slot.allowModification(player)
            return RecipeStock(cell, current.copy(), canDivide)
        }
        val old = inputs.map(::stock)
        val seen = old.map { it.key }.toMutableSet()
        if (seen.size != old.size) return Refusal(CommandRejection.STALE_TARGET)
        val original = mutableListOf<RecipeStock>()
        var count = 0
        for (source in target.originalMaterials) for (cell in source.resolve(context)) {
            if (++count > MAX_ORIGINAL_CELLS) return Refusal(CommandRejection.UNAVAILABLE)
            if (seen.add(PhysicalCell(cell.inventoryIdentity, cell.cellIndex))) original += stock(cell)
        }
        val extras = ready.filter { it.token in participating }.sortedBy { it.token }.map { access ->
            val bank = authority.banks[access.bankId]
            if (bank == null || bank.session?.token != access.token || bank.session?.ready != true ||
                access.kind !in setOf(CarriedKind.SHULKER, CarriedKind.ENDER)) return Refusal(CommandRejection.STALE_TARGET)
            RecipeFillBank(access.token, access.bankId, bank.slots.mapNotNull { slot ->
                val identity = bank.stockIdentity
                if (seen.add(PhysicalCell(identity, slot.containerSlot))) stock(RecipeMaterialCell(slot, identity)) else null
            })
        }
        val returnCells = target.returns
        if (returnCells.size > MAX_ORIGINAL_CELLS) return Refusal(CommandRejection.UNAVAILABLE)
        val returnSeen = old.map { it.key }.toMutableSet()
        val returns = returnCells.mapNotNull { cell ->
            if (!proof(cell.slot.item) && returnSeen.add(PhysicalCell(cell.inventoryIdentity, cell.cellIndex))) stock(cell)
            else null
        }
        if (player.containerMenu !== menu || player.server.recipeManager.byKey(query.recipe).orElse(null) !== holder)
            return Refusal(CommandRejection.STALE_TARGET)
        return Prepared(RecipeFillSnapshot(generation, width, height, holder, old, original, extras, returns),
            RecipeFillPlanner.plan(context, target, recipe, needs, query.amount, old, original, extras.map { it.cells }, returns))
    }

    /** No reservations or client-supplied counts: this is a fingerprint of the fresh server inputs. */
    private fun stamp(context: ServerCommandContext, commands: RecipeFillCommands, query: RecipeFillQuery,
                       prepared: Prepared, next: Boolean): UUID {
        val (snapshot, result) = prepared
        val access = CarriedContainerAccess.controller(context.menu)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ticketKey)
        DataOutputStream(DigestOutputStream(OutputStream.nullOutputStream(), digest)).use { out ->
            out.writeUTF(commands.target.toString()); out.writeUTF(query.recipe.toString()); out.writeInt(query.amount.ordinal)
            out.writeLong(context.sender.uuid.mostSignificantBits); out.writeLong(context.sender.uuid.leastSignificantBits)
            out.writeLong(requireNotNull(access.commandHost).epoch); out.writeLong(access.epoch); out.writeLong(access.revision)
            out.writeInt(context.menu.stateId)
            out.writeLong(access.lastIntentSequence + if (next) 1 else 0)
            out.writeInt(System.identityHashCode(snapshot.recipe))
            out.writeLong(snapshot.generation); out.writeInt(snapshot.width); out.writeInt(snapshot.height)
            fun tokens(values: List<Long>) { out.writeInt(values.size); values.sorted().forEach(out::writeLong) }
            tokens(query.scope.ready); tokens(query.scope.participating)
            fun stack(stack: ItemStack) {
                out.writeInt(stack.count)
                // Keep the live backing count separate from ItemStack's normal 1..99 save codec.
                NbtIo.writeAnyTag(stack.copyWithCount(1).saveOptional(context.sender.registryAccess()), out)
            }
            fun stock(cells: List<RecipeStock>) {
                out.writeInt(cells.size)
                for (cell in cells) {
                    out.writeInt(System.identityHashCode(cell.key.inventory)); out.writeInt(cell.key.index)
                    out.writeBoolean(cell.delegates)
                    stack(cell.before)
                }
            }
            stock(snapshot.inputs); stock(snapshot.original); out.writeInt(snapshot.extras.size)
            snapshot.extras.forEach { stock(it.cells) }; stock(snapshot.returns)
            val plan = requireNotNull(result.plan)
            out.writeInt(result.report.status.ordinal); out.writeInt(result.report.copies)
            plan.grid.forEach(::stack)
        }
        return ByteBuffer.wrap(digest.digest()).let { UUID(it.long, it.long) }
    }
}

internal const val MAX_ORIGINAL_CELLS = 1024

internal data class RecipeFillBank(val token: Long, val bankId: Int, val cells: List<RecipeStock>)

internal data class RecipeFillSnapshot(
    val generation: Long,
    val width: Int,
    val height: Int,
    val recipe: RecipeHolder<CraftingRecipe>,
    val inputs: List<RecipeStock>,
    val original: List<RecipeStock>,
    val extras: List<RecipeFillBank>,
    val returns: List<RecipeStock>,
) {
    fun cells(): Sequence<RecipeStock> =
        inputs.asSequence() + original.asSequence() + extras.asSequence().flatMap { it.cells.asSequence() } + returns.asSequence()
}

internal fun recipeAllowed(player: ServerPlayer, recipe: RecipeHolder<CraftingRecipe>): Boolean {
    val level = player.level()
    return (recipe.value().isSpecial || !level.gameRules.getBoolean(GameRules.RULE_LIMITED_CRAFTING) ||
        player.recipeBook.contains(recipe)) && recipe.value().getResultItem(player.registryAccess()).isItemEnabled(level.enabledFeatures())
}

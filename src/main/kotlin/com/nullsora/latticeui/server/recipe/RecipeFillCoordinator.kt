package com.nullsora.latticeui.server.recipe

import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.CommandRejection
import com.nullsora.latticeui.api.commands.recipe.RecipeFillCommands
import com.nullsora.latticeui.api.commands.recipe.RecipeFillPreview
import com.nullsora.latticeui.api.commands.recipe.RecipeFillQuery
import com.nullsora.latticeui.api.commands.recipe.RecipeFillReport
import com.nullsora.latticeui.api.server.commands.ServerCommandContext
import com.nullsora.latticeui.api.server.commands.ServerCommands
import com.nullsora.latticeui.api.server.recipe.RecipeFillTarget
import com.nullsora.latticeui.api.server.recipe.RecipeFillTargetAdapter
import com.nullsora.latticeui.api.server.recipe.RecipeInputChange
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialCell
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.shared.carried.CarriedKind
import net.minecraft.nbt.NbtIo
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.inventory.Slot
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
    private const val MAX_ORIGINAL_CELLS = 1024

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
                    val plan = resolved.result.plan
                    if (plan == null || request.preview != stamp(context, commands, request.query, resolved, next = false) ||
                        !stillCurrent(context, request.query, resolved))
                        CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED)
                    else apply(context, adapter, resolved, plan)
                }
            }
        }
    }

    private sealed interface Resolution
    private data class Refusal(val reason: CommandRejection) : Resolution
    private data class Prepared(
        val generation: Long,
        val width: Int,
        val height: Int,
        val recipe: RecipeHolder<CraftingRecipe>,
        val old: List<RecipeStock>,
        val original: List<RecipeStock>,
        val extras: List<List<RecipeStock>>,
        val returns: List<RecipeStock>,
        val result: RecipeFillPlanner.Result,
    ) : Resolution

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
            bank.slots.mapNotNull { slot ->
                val identity = bank.stockIdentity
                if (seen.add(PhysicalCell(identity, slot.containerSlot))) stock(RecipeMaterialCell(slot, identity)) else null
            }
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
        return Prepared(generation, width, height, holder, old, original, extras, returns,
            RecipeFillPlanner.plan(context, target, recipe, needs, query.amount, old, original, extras, returns))
    }

    private fun recipeAllowed(player: ServerPlayer, recipe: RecipeHolder<CraftingRecipe>): Boolean {
        val level = player.level()
        return (recipe.value().isSpecial || !level.gameRules.getBoolean(GameRules.RULE_LIMITED_CRAFTING) ||
            player.recipeBook.contains(recipe)) && recipe.value().getResultItem(player.registryAccess()).isItemEnabled(level.enabledFeatures())
    }

    /** No reservations or client-supplied counts: this is a fingerprint of the fresh server inputs. */
    private fun stamp(context: ServerCommandContext, commands: RecipeFillCommands, query: RecipeFillQuery,
                      prepared: Prepared, next: Boolean): UUID {
        val access = CarriedContainerAccess.controller(context.menu)
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ticketKey)
        DataOutputStream(DigestOutputStream(OutputStream.nullOutputStream(), digest)).use { out ->
            out.writeUTF(commands.target.toString()); out.writeUTF(query.recipe.toString()); out.writeInt(query.amount.ordinal)
            out.writeLong(context.sender.uuid.mostSignificantBits); out.writeLong(context.sender.uuid.leastSignificantBits)
            out.writeLong(requireNotNull(access.commandHost).epoch); out.writeLong(access.epoch); out.writeLong(access.revision)
            out.writeInt(context.menu.stateId)
            out.writeLong(access.lastIntentSequence + if (next) 1 else 0)
            out.writeInt(System.identityHashCode(prepared.recipe))
            out.writeLong(prepared.generation); out.writeInt(prepared.width); out.writeInt(prepared.height)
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
            stock(prepared.old); stock(prepared.original); out.writeInt(prepared.extras.size)
            prepared.extras.forEach(::stock); stock(prepared.returns)
            val plan = requireNotNull(prepared.result.plan)
            out.writeInt(prepared.result.report.status.ordinal); out.writeInt(prepared.result.report.copies)
            plan.grid.forEach(::stack)
        }
        return ByteBuffer.wrap(digest.digest()).let { UUID(it.long, it.long) }
    }

    private fun stillCurrent(context: ServerCommandContext, query: RecipeFillQuery, prepared: Prepared): Boolean {
        val (player, menu) = context.sender to context.menu
        return player.containerMenu === menu && menu.stillValid(player) && CarriedContainerAccess.hasNativeShape(menu) &&
            player.server.recipeManager.byKey(query.recipe).orElse(null) === prepared.recipe &&
            (prepared.old.asSequence() + prepared.original.asSequence() + prepared.extras.asSequence().flatten() +
                prepared.returns.asSequence()).all { ItemStack.matches(it.before, it.slot.item) }
    }

    private fun apply(context: ServerCommandContext, adapter: RecipeFillTargetAdapter, prepared: Prepared,
                      plan: RecipeFillPlanner.Plan): CommandFinal<RecipeFillReport> {
        val (player, menu) = context.sender to context.menu
        val authority = CarriedContainerAccess.controller(menu)
        val host = authority.commandHost
        fun stillOwnsMenu(): Boolean = player.containerMenu === menu && authority.commandHost === host &&
            menu.stillValid(player) && CarriedContainerAccess.hasNativeShape(menu)
        fun liveTarget(): RecipeFillTarget? {
            if (!stillOwnsMenu()) return null
            val live = adapter.resolve(context) ?: return null
            return live.takeIf { matchesTarget(prepared, it, it.inputs) && stillOwnsMenu() }
        }
        val returnKeys = prepared.returns.map { it.key }.toSet()
        fun qualifiedReturns(target: RecipeFillTarget): Map<PhysicalCell, Slot>? {
            val legal = target.returns
            if (legal.size > MAX_ORIGINAL_CELLS) return null
            val proofs = authority.banks.values.mapNotNull { it.session?.sourceStack }
            val qualified = linkedMapOf<PhysicalCell, Slot>()
            for (fresh in legal) {
                val key = PhysicalCell(fresh.inventoryIdentity, fresh.cellIndex)
                if (key in returnKeys && proofs.none { it === fresh.slot.item }) qualified.putIfAbsent(key, fresh.slot)
            }
            return qualified.takeIf { stillOwnsMenu() }
        }
        fun returnsAreReady(target: RecipeFillTarget): Boolean {
            if (plan.returns.isEmpty()) return true
            val qualified = qualifiedReturns(target) ?: return false
            return plan.returns.all { deposit -> qualified[deposit.cell.key]?.let { canDeposit(it, deposit) } == true }
        }
        val observed = (prepared.old + prepared.original + prepared.extras.flatten() + prepared.returns).distinctBy { it.key }
        val withdrawals = RecipeFillWithdrawals(observed)
        var targetStarted = false
        var failedReturn: PhysicalCell? = null
        CarriedContainerAccess.beginOperation(menu)
        try {
            for (take in plan.takes) {
                if (!stillOwnsMenu() || !withdrawals.take(player, take)) {
                    withdrawals.restoreUncredited(::stillOwnsMenu)
                    return CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = withdrawals.attempted)
                }
            }
            // A real donor's remove/onTake can change an otherwise live target's capability.
            // Repeat endpoint and permission checks before writing any input.
            val target = liveTarget()
            val changes = target?.let { revalidateInputs(context, prepared, plan, it) }
            if (target == null || changes == null || !returnsAreReady(target) || !stillOwnsMenu()) {
                withdrawals.restoreUncredited(::stillOwnsMenu)
                return CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = withdrawals.attempted)
            }
            if (changes.isNotEmpty()) {
                targetStarted = true
                target.applyInputs(context, prepared.recipe, changes)
            }
            check(stillOwnsMenu() && prepared.old.indices.all { ItemStack.matches(prepared.old[it].slot.item, plan.grid[it]) })
            for (deposit in plan.returns) {
                failedReturn = deposit.cell.key
                // Input setters and earlier returns are effectful. A still-empty native cell
                // is not proof that the target continues to authorize a return there.
                val slot = checkNotNull(liveTarget()?.let(::qualifiedReturns)?.get(deposit.cell.key))
                check(canDeposit(slot, deposit) && stillOwnsMenu())
                slot.setByPlayer(deposit.stack.copy(), deposit.afterExtraction.copy())
                check(ItemStack.matches(deposit.stack, slot.item))
                failedReturn = null
            }
            return CommandFinal.Completed(prepared.result.report)
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            fun suppress(compensation: Throwable) {
                if (compensation is VirtualMachineError || compensation is ThreadDeath) throw compensation
                if (compensation !== failure) failure.addSuppressed(compensation)
            }
            try { withdrawals.restoreUncredited(::stillOwnsMenu) }
            catch (compensation: Throwable) { suppress(compensation) }
            if (targetStarted) {
                try {
                    RecipeFillDisplacedInputs(prepared.old, plan.grid, observed)
                        .restore(failedReturn, { liveTarget()?.let(::qualifiedReturns) }, ::suppress)
                } catch (compensation: Throwable) { suppress(compensation) }
            }
            throw failure
        } finally {
            CarriedContainerAccess.endOperation(menu)
            if (authority.epoch > 0) authority.revision++
        }
    }

    private fun revalidateInputs(context: ServerCommandContext, prepared: Prepared, plan: RecipeFillPlanner.Plan,
                                 target: RecipeFillTarget): List<RecipeInputChange>? {
        val player = context.sender
        val liveInputs = target.inputs
        if (!matchesTarget(prepared, target, liveInputs) ||
            player.server.recipeManager.byKey(prepared.recipe.id()).orElse(null) !== prepared.recipe ||
            !recipeAllowed(player, prepared.recipe)) return null
        val changes = mutableListOf<RecipeInputChange>()
        for ((index, cell) in liveInputs.withIndex()) {
            val before = prepared.old[index]
            val slot = cell.slot
            val desired = plan.grid[index]
            if (!ItemStack.matches(before.before, slot.item)) return null
            if (!desired.isEmpty && (!slot.isActive || !slot.mayPlace(desired) || slot.getMaxStackSize(desired) < desired.count))
                return null
            if (ItemStack.matches(before.before, desired)) continue
            if (!before.before.isEmpty && (!slot.isActive || !slot.allowModification(player))) return null
            changes += RecipeInputChange(slot, before.before.copy(), desired.copy())
        }
        return changes
    }

    private fun matchesTarget(prepared: Prepared, target: RecipeFillTarget, inputs: List<RecipeMaterialCell>): Boolean =
        target.generation == prepared.generation && target.width == prepared.width && target.height == prepared.height &&
            inputs.size == prepared.old.size && inputs.indices.all { index ->
                val cell = inputs[index]
                prepared.old[index].key == PhysicalCell(cell.inventoryIdentity, cell.cellIndex)
            }

    private fun canDeposit(slot: Slot, deposit: RecipeFillPlanner.Deposit): Boolean =
        ItemStack.matches(deposit.afterExtraction, slot.item) && slot.isActive && slot.mayPlace(deposit.stack) &&
            slot.getMaxStackSize(deposit.stack) >= deposit.stack.count
}

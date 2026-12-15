package com.nullsora.latticeui.gametest

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.commands.CommandSubmission
import com.nullsora.latticeui.api.commands.CommandDefinition
import com.nullsora.latticeui.api.commands.CommandFinal
import com.nullsora.latticeui.api.commands.CommandRejection
import com.nullsora.latticeui.api.commands.recipe.RecipeFillAmount
import com.nullsora.latticeui.api.commands.recipe.RecipeFillCommands
import com.nullsora.latticeui.api.commands.recipe.RecipeFillPreview
import com.nullsora.latticeui.api.commands.recipe.RecipeFillQuery
import com.nullsora.latticeui.api.commands.recipe.RecipeFillReport
import com.nullsora.latticeui.api.commands.recipe.RecipeFillRequest
import com.nullsora.latticeui.api.commands.recipe.RecipeFillScope
import com.nullsora.latticeui.api.commands.recipe.RecipeFillStatus
import com.nullsora.latticeui.api.server.commands.ServerCommandContext
import com.nullsora.latticeui.api.server.recipe.RecipeFillTarget
import com.nullsora.latticeui.api.server.recipe.RecipeInputChange
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialCell
import com.nullsora.latticeui.api.server.recipe.RecipeMaterialSource
import com.nullsora.latticeui.api.server.recipe.ServerRecipeFills
import com.nullsora.latticeui.api.server.recipe.ServerRecipeMaterials
import com.nullsora.latticeui.gametest.GameTestCarriedAccess.box
import com.nullsora.latticeui.gametest.GameTestCarriedAccess.host
import com.nullsora.latticeui.gametest.GameTestCarriedAccess.openReadyOnServer
import com.nullsora.latticeui.gametest.GameTestPlayers.Companion.withPlayer
import com.nullsora.latticeui.server.CarriedContainerAccess
import com.nullsora.latticeui.server.HostCommands
import com.nullsora.latticeui.server.carriedStockSnapshot
import com.nullsora.latticeui.shared.actions.HostCommandModel
import net.minecraft.core.BlockPos
import net.minecraft.core.NonNullList
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestAssertException
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerSynchronizer
import net.minecraft.world.inventory.CraftingMenu
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.item.crafting.CraftingBookCategory
import net.minecraft.world.item.crafting.CraftingRecipe
import net.minecraft.world.item.crafting.Ingredient
import net.minecraft.world.item.crafting.RecipeHolder
import net.minecraft.world.item.crafting.ShapedRecipe
import net.minecraft.world.item.crafting.ShapedRecipePattern
import net.minecraft.world.item.crafting.ShapelessRecipe
import net.minecraft.world.level.block.Blocks
import net.neoforged.neoforge.gametest.GameTestHolder
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate

@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
object RecipeFillGameTests {
    private val inventory = RecipeFillCommands.INVENTORY
    private val stick = ResourceLocation.withDefaultNamespace("stick")
    private val paper = ResourceLocation.withDefaultNamespace("paper")

    private fun ensure(condition: Boolean, message: String) {
        if (!condition) throw GameTestAssertException(message)
    }

    private fun <P : Any, R : Any> request(player: ServerPlayer, command: CommandDefinition<P, R>, value: P): HostCommandModel.Request {
        val menu = player.containerMenu
        val bound = host(player)
        val stock = carriedStockSnapshot(player)
        return HostCommandModel.Request(menu.containerId, bound, stock.epoch, stock.revision,
            CarriedContainerAccess.controller(menu).lastIntentSequence + 1, menu.stateId, command.id, command.schemaVersion,
            command.parameters.encode(value))
    }

    private fun <P : Any, R : Any> perform(player: ServerPlayer, command: CommandDefinition<P, R>, payload: P) =
        HostCommands.execute(player, request(player, command, payload))

    private fun <R : Any> HostCommandModel.Result.decode(definition: CommandDefinition<*, R>): R =
        when (val final = result) {
            is CommandFinal.Completed -> definition.reply.decode(final.reply)
            is CommandFinal.Rejected -> throw GameTestAssertException("Expected ${definition.id} completion, got $final")
        }

    private fun preview(player: ServerPlayer, commands: RecipeFillCommands, query: RecipeFillQuery): RecipeFillPreview =
        perform(player, commands.preview, query).decode(commands.preview)

    private fun applyPayload(query: RecipeFillQuery, preview: RecipeFillPreview) =
        RecipeFillRequest(query, requireNotNull(preview.ticket))

    private fun cappedPlanks(count: Int): ItemStack = ItemStack(Items.OAK_PLANKS, count).apply {
        set(DataComponents.CUSTOM_NAME, Component.literal("same exact planks"))
        set(DataComponents.MAX_STACK_SIZE, 4)
    }

    private class FullCapture : ContainerSynchronizer {
        var fulls = 0
        var last: List<ItemStack> = emptyList()
        override fun sendInitialData(menu: AbstractContainerMenu, items: NonNullList<ItemStack>, carried: ItemStack, data: IntArray) {
            fulls++
            last = items.map(ItemStack::copy)
        }
        override fun sendSlotChange(menu: AbstractContainerMenu, slot: Int, stack: ItemStack) {}
        override fun sendCarriedChange(menu: AbstractContainerMenu, stack: ItemStack) {}
        override fun sendDataChange(menu: AbstractContainerMenu, index: Int, value: Int) {}
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun managedSingleThenMaxUsesOnlyScopedPhysicalStock(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            val nativeSlots = menu.slots.toList()
            player.inventory.setItem(0, cappedPlanks(2))
            player.inventory.setItem(9, box(0 to cappedPlanks(3)))
            player.inventory.setItem(10, box(0 to cappedPlanks(4)))
            player.inventory.setItem(11, ItemStack(Items.ENDER_CHEST))
            player.enderChestInventory.setItem(0, cappedPlanks(4))
            player.enderChestInventory.setItem(1, cappedPlanks(1))
            val first = openReadyOnServer(player, 9, 1)
            val excluded = openReadyOnServer(player, 10, 2)
            val ender = openReadyOnServer(player, 11, 3)
            menu.carried = ItemStack(Items.DIAMOND, 2)
            val ready = listOf(first.token, excluded.token, ender.token)
            val single = RecipeFillQuery(stick, RecipeFillAmount.SINGLE, RecipeFillScope(ready, listOf(ender.token, first.token)))
            val capture = FullCapture()
            menu.setSynchronizer(capture)
            val before = carriedStockSnapshot(player)
            val nativeAtPreview = menu.slots.map { it.item.copy() }
            val stateBeforePreview = menu.stateId
            val fullBeforePreview = capture.fulls
            val previewed = perform(player, inventory.preview, single)
            val pending = previewed.decode(inventory.preview)
            ensure(pending.report.status == RecipeFillStatus.COMPLETE && pending.report.copies == 1 &&
                capture.fulls == fullBeforePreview && menu.stateId == stateBeforePreview &&
                previewed.stock?.let { it.sequence == previewed.sequence && it.nativeStateId == stateBeforePreview &&
                    it.stock.revision == before.revision } == true &&
                before.revision == carriedStockSnapshot(player).revision &&
                nativeAtPreview.indices.all { ItemStack.matches(nativeAtPreview[it], menu.getSlot(it).item) },
                "read-only preview acknowledges the unchanged stock without a native full, changed state, or inventory mutation")
            val s = perform(player, inventory.fill, applyPayload(single, pending)).decode(inventory.fill)
            ensure(s.copies == 1 && player.inventory.getItem(0).isEmpty && ItemStack.matches(menu.getSlot(1).item, cappedPlanks(1)) &&
                ItemStack.matches(menu.getSlot(3).item, cappedPlanks(1)) &&
                player.inventory.getItem(9).get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 3,
                "single fills the vertical recipe from the original hotbar pool before any extra source")

            val max = single.copy(amount = RecipeFillAmount.MAXIMUM)
            val maximum = preview(player, inventory, max)
            val fullBefore = capture.fulls
            val execute = request(player, inventory.fill, applyPayload(max, maximum))
            val completed = HostCommands.execute(player, execute)
            val report = completed.decode(inventory.fill)
            val receipt = completed.stock ?: throw GameTestAssertException("managed fill returned no associated stock")
            ensure(report.status == RecipeFillStatus.COMPLETE && report.copies == 4 && capture.fulls == fullBefore + 1 &&
                receipt.sequence == execute.sequence && receipt.nativeStateId == menu.stateId && receipt.stock.owner == player.uuid &&
                ItemStack.matches(receipt.stock.cursor, ItemStack(Items.DIAMOND, 2)) &&
                ItemStack.matches(capture.last[1], cappedPlanks(4)) && ItemStack.matches(capture.last[3], cappedPlanks(4)) &&
                capture.last[0].`is`(Items.STICK) && capture.last[0].count == 4,
                "same managed sequence publishes the final genuine grid and native result, with no result taken")
            // Minecraft trims empty trailing cells from the persisted item component.
            ensure(player.inventory.getItem(9).get(DataComponents.CONTAINER)?.slots == 0 &&
                receipt.stock.banks.single { it.token == first.token }.items[0].isEmpty &&
                player.enderChestInventory.getItem(0).count == 1 && player.enderChestInventory.getItem(1).count == 1 &&
                player.inventory.getItem(10).get(DataComponents.CONTAINER)?.getStackInSlot(0)?.count == 4 &&
                menu.slots.indices.all { menu.slots[it] === nativeSlots[it] },
                "oldest selected bank is used before Ender regardless of submitted order; the background bank and native Slot table are untouched")
            ensure(HostCommands.execute(player, execute).result == CommandFinal.Rejected(CommandRejection.OUT_OF_ORDER),
                "duplicate sequence cannot replay recipe fill")
            val saturated = preview(player, inventory, max)
            ensure(saturated.ticket == null && saturated.report.status == RecipeFillStatus.UNCHANGED &&
                saturated.report.copies == 4, "a saturated component-limited grid needs no write or ticket")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun extraPagesCannotJumpAheadOfAnotherPlayerVariantOrSupplyOutsideAClick(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            val id = ResourceLocation.fromNamespaceAndPath("latticeui", "fixture_recipe_source_order")
            val planks = Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS)
            val recipe = ShapelessRecipe("", CraftingBookCategory.MISC, ItemStack(Items.EMERALD),
                NonNullList.of(Ingredient.EMPTY, planks, planks, Ingredient.of(Items.APPLE)))
            withRecipe(player, RecipeHolder(id, recipe)) {
                player.inventory.setItem(0, ItemStack(Items.OAK_PLANKS))
                player.inventory.setItem(1, ItemStack(Items.BIRCH_PLANKS))
                player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST))
                player.enderChestInventory.setItem(0, ItemStack(Items.OAK_PLANKS, 9))
                player.enderChestInventory.setItem(1, ItemStack(Items.APPLE))
                val ender = openReadyOnServer(player, 9, 1)
                ensure(ServerRecipeMaterials.takeOne(player, ItemStack(Items.APPLE)).isEmpty,
                    "an open page is not a refill lease outside an authorized result callback")
                val tokens = listOf(ender.token)
                val query = RecipeFillQuery(id, RecipeFillAmount.SINGLE, RecipeFillScope(tokens, tokens))
                val observed = preview(player, inventory, query)
                val report = perform(player, inventory.fill, applyPayload(query, observed)).decode(inventory.fill)
                ensure(report.status == RecipeFillStatus.COMPLETE && menu.getSlot(0).item.`is`(Items.EMERALD) &&
                    player.inventory.getItem(0).isEmpty && player.inventory.getItem(1).isEmpty &&
                    player.enderChestInventory.getItem(0).count == 9 && player.enderChestInventory.getItem(1).isEmpty,
                    "when another ingredient needs Ender, use both earlier player variants before later matching planks")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun consumingAnOpenerRetiresItsAuthorityWithoutLockingTheStack(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val id = ResourceLocation.fromNamespaceAndPath("latticeui", "fixture_recipe_opener")
            val recipe = ShapelessRecipe("", CraftingBookCategory.MISC, ItemStack(Items.EMERALD),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.ENDER_CHEST)))
            withRecipe(player, RecipeHolder(id, recipe)) {
                player.inventory.setItem(0, ItemStack(Items.ENDER_CHEST, 2))
                player.enderChestInventory.setItem(0, ItemStack(Items.DIAMOND, 7))
                val ender = openReadyOnServer(player, 0, 1)
                val tokens = listOf(ender.token)
                val query = RecipeFillQuery(id, RecipeFillAmount.SINGLE, RecipeFillScope(tokens, tokens))
                val observed = preview(player, inventory, query)
                ensure(CarriedContainerAccess.accesses(player).single().token == ender.token, "preview cannot retire a source")
                val receipt = perform(player, inventory.fill, applyPayload(query, observed))
                ensure(receipt.decode(inventory.fill).status == RecipeFillStatus.COMPLETE &&
                    receipt.stock?.stock?.banks?.isEmpty() == true && player.inventory.getItem(0).count == 1 &&
                    player.inventoryMenu.getSlot(1).item.`is`(Items.ENDER_CHEST) &&
                    player.enderChestInventory.getItem(0).count == 7 && CarriedContainerAccess.accesses(player).isEmpty(),
                    "normal player-stack withdrawal revokes the opener and publishes no stale bank")
                ensure(perform(player, inventory.preview, query).result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED),
                    "the old source cannot be borrowed again after a count change")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun substitutesAndReturnsIncompatibleGridWithoutMergingComponents(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val id = ResourceLocation.fromNamespaceAndPath("latticeui", "fixture_recipe_substitute")
            val recipe = ShapedRecipe("", CraftingBookCategory.MISC, ShapedRecipePattern.of(
                mapOf('A' to Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS), 'B' to Ingredient.of(Items.OAK_PLANKS)), "AB"),
                ItemStack(Items.EMERALD))
            withRecipe(player, RecipeHolder(id, recipe)) {
                val menu = player.inventoryMenu
                player.inventory.setItem(0, cappedPlanks(3))
                player.inventory.setItem(1, ItemStack(Items.BIRCH_PLANKS, 3))
                player.inventory.setItem(2, ItemStack(Items.OAK_PLANKS, 2))
                menu.getSlot(4).set(ItemStack(Items.GOLD_INGOT, 7))
                val query = RecipeFillQuery(id, RecipeFillAmount.MAXIMUM, RecipeFillScope(emptyList(), emptyList()))
                val p = preview(player, inventory, query)
                val report = perform(player, inventory.fill, applyPayload(query, p)).decode(inventory.fill)
                ensure(report.copies == 3 && ItemStack.matches(menu.getSlot(1).item, ItemStack(Items.BIRCH_PLANKS, 3)) &&
                    ItemStack.matches(menu.getSlot(2).item, cappedPlanks(3)) && menu.getSlot(4).item.isEmpty &&
                    player.inventory.getItem(2).count == 2 && player.inventory.items.sumOf { if (it.`is`(Items.GOLD_INGOT)) it.count else 0 } == 7,
                    "a flexible ingredient must yield the scarce oak variant; unequal components cannot be merged")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun revalidatesStockRecipeAndNativePlacement(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST))
            player.enderChestInventory.setItem(0, ItemStack(Items.OAK_PLANKS, 6))
            val ender = openReadyOnServer(player, 9, 1)
            val query = RecipeFillQuery(stick, RecipeFillAmount.SINGLE, RecipeFillScope(listOf(ender.token), listOf(ender.token)))
            val missing = preview(player, inventory, query.copy(scope = query.scope.copy(participating = emptyList())))
            ensure(missing.ticket == null && missing.report.status == RecipeFillStatus.MISSING_MATERIALS &&
                player.enderChestInventory.getItem(0).count == 6, "background access alone does not become an ingredient source")
            val format = perform(player, inventory.preview, query.copy(scope = query.scope.copy(ready = emptyList())))
            ensure(format.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED), "complete ready set is still required")

            val observed = preview(player, inventory, query)
            player.enderChestInventory.setItem(0, ItemStack(Items.OAK_PLANKS, 5))
            val staleStock = perform(player, inventory.fill, applyPayload(query, observed))
            ensure(staleStock.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED) && menu.getSlot(1).item.isEmpty,
                "fresh command version cannot validate an old preview against externally changed Ender stock")

            val beforeReload = preview(player, inventory, query)
            val actual = player.server.recipeManager.byKey(stick).orElseThrow()
            val original = actual.value() as ShapedRecipe
            val replacement = ShapedRecipe(original.group, original.category(), original.pattern, original.getResultItem(player.registryAccess()))
            withRecipe(player, RecipeHolder(stick, replacement)) {
                val reloaded = perform(player, inventory.fill, applyPayload(query, beforeReload))
                ensure(reloaded.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED), "an equivalent reload still retires the old preview")
            }

            player.inventory.setItem(0, ItemStack(Items.OAK_PLANKS, 4))
            val beforeVanilla = preview(player, inventory, query)
            player.recipeBook.add(actual)
            menu.handlePlacement(false, actual, player) // Original native '+' path, with no extra-source substitution.
            val oldGrid = menu.slots.subList(1, 5).map { it.item.copy() }
            val staleNative = perform(player, inventory.fill, applyPayload(query, beforeVanilla))
            ensure(oldGrid.count { !it.isEmpty } == 2 && oldGrid.filter { !it.isEmpty }.all { it.count == 1 } &&
                menu.getSlot(0).item.`is`(Items.STICK) && player.inventory.getItem(0).count == 2 &&
                player.enderChestInventory.getItem(0).count == 5 &&
                staleNative.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED) &&
                oldGrid.indices.all { ItemStack.matches(oldGrid[it], menu.getSlot(it + 1).item) },
                "the original native recipe command still uses only its normal pool and makes the preceding preview stale")

            val beforeMove = preview(player, inventory, query)
            player.inventory.setItem(9, ItemStack.EMPTY)
            ensure(perform(player, inventory.fill, applyPayload(query, beforeMove)).result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED) &&
                player.enderChestInventory.getItem(0).count == 5 &&
                CarriedContainerAccess.accesses(player).none { it.token == ender.token },
                "moving the source before execution retires the old token, even with original-pool materials available")

            val originalOnly = query.copy(scope = RecipeFillScope(emptyList(), emptyList()))
            val oldPayload = applyPayload(originalOnly, preview(player, inventory, originalOnly))
            val oldRequest = request(player, inventory.fill, oldPayload)
            val oldHost = requireNotNull(CarriedContainerAccess.controller(menu).commandHost)
            HostCommands.retire(player, oldHost.attach, oldHost.epoch)
            ensure(HostCommands.execute(player, oldRequest).result == CommandFinal.Rejected(CommandRejection.HOST_RETIRED) &&
                perform(player, inventory.fill, oldPayload).result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED),
                "retiring the host revokes both the old command and use of its preview on a new binding")
            val fresh = preview(player, inventory, originalOnly)
            ensure(player.containerMenu === menu && perform(player, inventory.fill, applyPayload(originalOnly, fresh))
                .decode(inventory.fill).copies == 2 && player.inventory.getItem(0).isEmpty,
                "fresh qualification on the same genuine InventoryMenu can increase its single-fill grid")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun shapelessRefusesOffhandAndCursorAndCannotDiscardExistingInputs(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val id = ResourceLocation.fromNamespaceAndPath("latticeui", "fixture_recipe_shapeless")
            val recipe = ShapelessRecipe("", CraftingBookCategory.MISC, ItemStack(Items.EMERALD),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.APPLE), Ingredient.of(Items.BEETROOT)))
            withRecipe(player, RecipeHolder(id, recipe)) {
                val menu = player.inventoryMenu
                (0 until 36).forEach { player.inventory.setItem(it, ItemStack(Items.COBBLESTONE, 64)) }
                player.inventory.setItem(0, ItemStack(Items.APPLE, 4))
                player.inventory.setItem(40, ItemStack(Items.BEETROOT, 3))
                menu.carried = ItemStack(Items.BEETROOT, 2)
                menu.getSlot(4).set(ItemStack(Items.GOLD_INGOT, 7))
                val query = RecipeFillQuery(id, RecipeFillAmount.SINGLE, RecipeFillScope(emptyList(), emptyList()))
                val missing = preview(player, inventory, query)
                ensure(missing.ticket == null && missing.report.status == RecipeFillStatus.MISSING_MATERIALS,
                    "exactly the main/hotbar slots form the native player pool")
                player.inventory.setItem(1, ItemStack(Items.BEETROOT, 4))
                val blocked = preview(player, inventory, query)
                ensure(blocked.ticket == null && blocked.report.status == RecipeFillStatus.NO_RETURN_SPACE &&
                    player.inventory.getItem(0).count == 4 && player.inventory.getItem(1).count == 4 && menu.getSlot(4).item.count == 7,
                    "no legal return destination means no donor extraction or discarded input")
                player.inventory.setItem(2, ItemStack.EMPTY)
                val p = preview(player, inventory, query)
                ensure(perform(player, inventory.fill, applyPayload(query, p)).decode(inventory.fill).status == RecipeFillStatus.COMPLETE &&
                    menu.getSlot(1).item.`is`(Items.APPLE) && menu.getSlot(2).item.`is`(Items.BEETROOT) &&
                    menu.getSlot(3).item.isEmpty && menu.getSlot(4).item.isEmpty && menu.getSlot(0).item.`is`(Items.EMERALD) &&
                    ItemStack.matches(player.inventory.getItem(2), ItemStack(Items.GOLD_INGOT, 7)) &&
                    player.inventory.getItem(40).count == 3 && menu.carried.count == 2,
                    "shapeless grid fits and returns old stacks without touching offhand or the sole cursor")
            }
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun laterDonorCanBeDrainedToReturnDisplacedInput(helper: GameTestHelper) {
        withPlayer(helper) { player ->
            val menu = player.inventoryMenu
            val query = RecipeFillQuery(stick, RecipeFillAmount.SINGLE, RecipeFillScope(emptyList(), emptyList()))
            fun reset(later: Item) {
                (0 until 36).forEach { player.inventory.setItem(it, ItemStack(Items.COBBLESTONE, 64)) }
                player.inventory.setItem(0, ItemStack(Items.OAK_PLANKS, 16))
                player.inventory.setItem(1, ItemStack(later, 2))
                (1..4).forEach { menu.getSlot(it).set(ItemStack.EMPTY) }
                menu.getSlot(4).set(ItemStack(Items.GOLD_INGOT, 7))
            }
            for (later in listOf(Items.OAK_PLANKS, Items.BIRCH_PLANKS)) {
                reset(later)
                val constrained = preview(player, inventory, query)
                ensure(perform(player, inventory.fill, applyPayload(query, constrained)).decode(inventory.fill).status == RecipeFillStatus.COMPLETE &&
                    player.inventory.getItem(0).count == 16 && ItemStack.matches(player.inventory.getItem(1), ItemStack(Items.GOLD_INGOT, 7)) &&
                    (1..4).sumOf { if (menu.getSlot(it).item.`is`(later)) menu.getSlot(it).item.count else 0 } == 2 &&
                    menu.getSlot(0).item.`is`(Items.STICK),
                    "drain the later two-item donor, including an eligible plank substitution, to return the incompatible input")
            }
            reset(Items.BIRCH_PLANKS)
            player.inventory.setItem(2, ItemStack.EMPTY)
            val roomy = preview(player, inventory, query)
            ensure(perform(player, inventory.fill, applyPayload(query, roomy)).decode(inventory.fill).status == RecipeFillStatus.COMPLETE &&
                player.inventory.getItem(0).count == 14 && player.inventory.getItem(1).count == 2 &&
                ItemStack.matches(player.inventory.getItem(2), ItemStack(Items.GOLD_INGOT, 7)),
                "ordinary FIFO donor choice wins unchanged when it has legal return space")
        }
        helper.succeed()
    }

    @JvmStatic @GameTest(template = "inventory_menu_empty")
    fun realCraftingTableTargetAdapterKeepsItsPartialPolicyAndNativeResult(helper: GameTestHelper) {
        val target = RecipeFillCommands(ResourceLocation.fromNamespaceAndPath("latticeui", "fixture_crafting_table"),
            "latticeui:inventory_controls", setOf(LayoutKind.SHARED_OVERLAY))
        var callbacks = 0
        var shortWithdrawal = false
        var shortActual = 0
        var failAfterDonorTake = false
        var failedTakeCount = 0
        var revokeLaterDonorOnTake = false
        var laterDonorRevoked = false
        var replaceTargetAfterPlacement = false
        var targetGeneration = 0L
        var failBeforeApply = false
        var failAfterFirst = false
        var failAfterApply = false
        var rejectReturn = false
        var revokeReturnOnPartialApply = false
        var returnRevokedByTarget = false
        var revokeReturnOnInputWrite = false
        var revokeReturnOnFirstDeposit = false
        var returnRevokedByDeposit = false
        var revokeFallbackOnTake = false
        var fallbackRevoked = false
        var disableInputOnTake = false
        var inputEnabled = true
        ServerRecipeFills.register(target) { context ->
            val table = context.menu as? CraftingMenu ?: return@register null
            val original = (10 until 46).map {
                val native = table.getSlot(it)
                // Test a real inventory-backed donor with the same physical identity, not an independent test copy.
                if (native.containerSlot !in listOf(1, 2, 10, 11)) RecipeMaterialCell(native)
                else RecipeMaterialCell(object : Slot(native.container, native.containerSlot, native.x, native.y) {
                    override fun remove(amount: Int): ItemStack =
                        if (!shortWithdrawal || native.containerSlot != 2) super.remove(amount)
                        else super.remove((amount - 1).coerceAtLeast(0)).also { shortActual = it.count }
                    override fun onTake(player: Player, stack: ItemStack) {
                        super.onTake(player, stack)
                        if (disableInputOnTake && native.containerSlot == 2) inputEnabled = false
                        if (revokeFallbackOnTake && native.containerSlot == 2) fallbackRevoked = true
                        if (revokeLaterDonorOnTake && native.containerSlot == 1) laterDonorRevoked = true
                        if (failAfterDonorTake && native.containerSlot == 2) {
                            failedTakeCount = stack.count
                            error("fixture donor failed after returning its actual withdrawal")
                        }
                    }
                    override fun setByPlayer(stack: ItemStack, prior: ItemStack) {
                        if (rejectReturn && native.containerSlot == 11 && stack.`is`(Items.IRON_INGOT))
                            error("fixture rejected the second displaced input's return")
                        super.setByPlayer(stack, prior)
                        if (revokeReturnOnFirstDeposit && native.containerSlot == 10 && stack.`is`(Items.GOLD_INGOT))
                            returnRevokedByDeposit = true
                    }
                })
            }
            val eligible = original.filterNot { laterDonorRevoked && it.cellIndex == 2 }
            object : RecipeFillTarget {
                override val generation = targetGeneration
                override val width = 3
                override val height = 3
                override val inputs = (1..9).map {
                    val native = table.getSlot(it)
                    if (it != 4) RecipeMaterialCell(native)
                    else RecipeMaterialCell(object : Slot(native.container, native.containerSlot, native.x, native.y) {
                        override fun mayPlace(stack: ItemStack): Boolean = inputEnabled && super.mayPlace(stack)
                        override fun setByPlayer(stack: ItemStack, prior: ItemStack) {
                            super.setByPlayer(stack, prior)
                            if (revokeReturnOnInputWrite && stack.`is`(Items.SUGAR_CANE)) returnRevokedByTarget = true
                        }
                    })
                }
                override val originalMaterials = listOf(RecipeMaterialSource { eligible },
                    RecipeMaterialSource { eligible.map { RecipeMaterialCell(it.slot, it.inventoryIdentity, it.cellIndex) } })
                override val returns = original.filterNot {
                    fallbackRevoked && it.cellIndex == 12 || returnRevokedByTarget && it.cellIndex == 10 ||
                        returnRevokedByDeposit && it.cellIndex == 11
                }
                override val allowsPartialFill = true

                override fun applyInputs(context: ServerCommandContext, recipe: RecipeHolder<CraftingRecipe>,
                                         changes: List<RecipeInputChange>) {
                    callbacks++
                    if (failBeforeApply) error("fixture callback rejected before any input write")
                    table.beginPlacingRecipe()
                    try { super.applyInputs(context, recipe, if (failAfterFirst) changes.take(1) else changes) }
                    finally { table.finishPlacingRecipe(recipe) }
                    if (failAfterFirst) {
                        if (revokeReturnOnPartialApply) returnRevokedByTarget = true
                        error("fixture callback failed after one native input write")
                    }
                    if (failAfterApply) error("fixture callback failed after real native input placement")
                    if (replaceTargetAfterPlacement) targetGeneration++
                }
            }
        }
        withPlayer(helper) { player ->
            helper.setBlock(BlockPos.ZERO, Blocks.CRAFTING_TABLE)
            val pos = helper.absolutePos(BlockPos.ZERO)
            val provider = helper.level.getBlockState(pos).getMenuProvider(helper.level, pos)
            ensure(player.openMenu(provider).isPresent, "open the actual block's native host")
            val menu = player.containerMenu as CraftingMenu
            val slots = menu.slots.toList()
            player.inventory.setItem(9, ItemStack(Items.ENDER_CHEST))
            val ender = openReadyOnServer(player, 9, 1)
            player.inventory.setItem(0, ItemStack(Items.SUGAR_CANE, 2))
            val scope = RecipeFillScope(listOf(ender.token), emptyList())
            val query = RecipeFillQuery(paper, RecipeFillAmount.SINGLE, scope)
            val fifo = GameTestCarriedAccess.CommandFifo(player)
            var previewed: CommandFinal<RecipeFillPreview>? = null
            ensure(fifo.commands.submit(target.preview, query) { previewed = it } is CommandSubmission.Queued &&
                previewed == null && fifo.lastSequence == 1L, "real FIFO distinguishes queued from preview completion")
            fifo.acknowledge()
            val partial = (previewed as? CommandFinal.Completed)?.reply
                ?: throw GameTestAssertException("Expected fixture preview; got $previewed")
            ensure(partial.report.status == RecipeFillStatus.PARTIAL && partial.report.filledInputs == 2 &&
                partial.report.requiredInputs == 3, "aliased original cell must not be counted twice")
            var filled: CommandFinal<RecipeFillReport>? = null
            ensure(fifo.commands.submit(target.fill, applyPayload(query, partial)) { filled = it } is CommandSubmission.Queued &&
                filled == null && fifo.lastSequence == 2L, "same FIFO and wire codec queue the actual fill")
            fifo.acknowledge()
            ensure((filled as? CommandFinal.Completed)?.reply?.status == RecipeFillStatus.PARTIAL &&
                fifo.stock.playerInventory[0].isEmpty && callbacks == 1 &&
                menu.getSlot(0).item.isEmpty && player.inventory.getItem(0).isEmpty &&
                (1..9).count { menu.getSlot(it).item.`is`(Items.SUGAR_CANE) } == 2,
                "fixture opts into partial placement but its native result remains uncrafted")
            player.inventory.setItem(1, ItemStack(Items.SUGAR_CANE))
            val complete = preview(player, target, query)
            ensure(perform(player, target.fill, applyPayload(query, complete)).decode(target.fill).status == RecipeFillStatus.COMPLETE &&
                (4..6).all { menu.getSlot(it).item.`is`(Items.SUGAR_CANE) } &&
                menu.getSlot(0).item.`is`(Items.PAPER) && menu.getSlot(0).item.count == 3 &&
                menu.slots.indices.all { menu.slots[it] === slots[it] } && callbacks == 2,
                "same generic seam fills the real 3×3 shaped row and its own native recipe callback")

            player.inventory.setItem(1, ItemStack(Items.SUGAR_CANE, 1))
            player.inventory.setItem(2, ItemStack(Items.SUGAR_CANE, 4))
            val shortPreview = preview(player, target, query)
            shortWithdrawal = true
            val short = try { perform(player, target.fill, applyPayload(query, shortPreview)) } finally { shortWithdrawal = false }
            ensure(short.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                shortActual == 1 && callbacks == 2 && (4..6).all { menu.getSlot(it).item.count == 1 } &&
                short.stock?.stock?.playerInventory?.let { it[1].count == 1 && it[2].count == 4 } == true,
                "a real short removal restores that actual stack and earlier withdrawals before touching the grid")

            val beforeRefusal = preview(player, target, query)
            failBeforeApply = true
            val refused = try { perform(player, target.fill, applyPayload(query, beforeRefusal)) } finally { failBeforeApply = false }
            ensure(refused.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                callbacks == 3 && (4..6).all { menu.getSlot(it).item.count == 1 } &&
                refused.stock?.stock?.playerInventory?.let { it[1].count == 1 && it[2].count == 4 } == true,
                "a target rejecting before any writes refunds the verified full withdrawals")

            player.inventory.setItem(1, ItemStack(Items.SUGAR_CANE, 5))
            player.inventory.setItem(2, ItemStack.EMPTY)
            val increment = preview(player, target, query)
            val execute = request(player, target.fill, applyPayload(query, increment))
            failAfterApply = true
            val uncertain = try { HostCommands.execute(player, execute) } finally { failAfterApply = false }
            ensure(uncertain.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                uncertain.stock?.stock?.playerInventory?.get(1)?.count == 2 &&
                callbacks == 4 && (4..6).all { menu.getSlot(it).item.count == 2 } && menu.getSlot(0).item.count == 3 &&
                HostCommands.execute(player, execute).result == CommandFinal.Rejected(CommandRejection.OUT_OF_ORDER),
                "callback rejection after valid partial extractions does not refund material already placed in the grid")

            player.inventory.setItem(1, ItemStack(Items.SUGAR_CANE, 4))
            val beforePartialFailure = preview(player, target, query)
            failAfterFirst = true
            val partlyApplied = try { perform(player, target.fill, applyPayload(query, beforePartialFailure)) } finally { failAfterFirst = false }
            ensure(partlyApplied.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                callbacks == 5 && (4..6).map { menu.getSlot(it).item.count } == listOf(3, 2, 2) &&
                partlyApplied.stock?.stock?.playerInventory?.get(1)?.count == 3 && menu.getSlot(0).item.count == 3,
                "partial callback credit stays in the live grid; only the two verified uncredited items are restored")

            menu.getSlot(4).set(ItemStack(Items.GOLD_INGOT, 7))
            menu.getSlot(5).set(ItemStack(Items.IRON_INGOT, 6))
            menu.getSlot(6).set(ItemStack.EMPTY)
            player.inventory.setItem(1, ItemStack(Items.SUGAR_CANE, 3))
            val beforeDisplacing = preview(player, target, query)
            failAfterFirst = true
            revokeReturnOnPartialApply = true
            val displaced = try { perform(player, target.fill, applyPayload(query, beforeDisplacing)) }
                finally { failAfterFirst = false; revokeReturnOnPartialApply = false }
            ensure(displaced.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                callbacks == 6 && returnRevokedByTarget && menu.getSlot(4).item.`is`(Items.SUGAR_CANE) &&
                ItemStack.matches(menu.getSlot(5).item, ItemStack(Items.IRON_INGOT, 6)) && menu.getSlot(6).item.isEmpty &&
                displaced.stock?.stock?.playerInventory?.let { it[1].count == 2 &&
                    it[10].isEmpty && ItemStack.matches(it[11], ItemStack(Items.GOLD_INGOT, 7)) } == true,
                "after partial replacement, target-revoked return stays untouched; recover only the actual displaced input")

            returnRevokedByTarget = false
            player.inventory.setItem(11, ItemStack.EMPTY)
            menu.getSlot(4).set(ItemStack(Items.GOLD_INGOT, 7))
            player.inventory.setItem(1, ItemStack.EMPTY)
            player.inventory.setItem(2, ItemStack(Items.SUGAR_CANE, 3))
            val beforeFailedReturn = preview(player, target, query)
            rejectReturn = true
            revokeFallbackOnTake = true
            val returnFailure = try { perform(player, target.fill, applyPayload(query, beforeFailedReturn)) }
                finally { rejectReturn = false; revokeFallbackOnTake = false }
            ensure(returnFailure.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                callbacks == 7 && fallbackRevoked && (4..6).all { menu.getSlot(it).item.`is`(Items.SUGAR_CANE) } &&
                returnFailure.stock?.stock?.playerInventory?.let { it[2].isEmpty &&
                    ItemStack.matches(it[10], ItemStack(Items.GOLD_INGOT, 7)) && it[11].isEmpty && it[12].isEmpty &&
                    ItemStack.matches(it[13], ItemStack(Items.IRON_INGOT, 6)) &&
                    it.filter { stack -> stack.`is`(Items.GOLD_INGOT) }.sumOf { stack -> stack.count } == 7 } == true,
                "a refused return skips the revoked fallback, uses a current legal cell, and does not duplicate the earlier return")

            (4..6).forEach { menu.getSlot(it).set(ItemStack.EMPTY) }
            player.inventory.setItem(2, ItemStack(Items.SUGAR_CANE, 3))
            val beforePermissionChange = preview(player, target, query)
            disableInputOnTake = true
            val disabled = try {
                perform(player, target.fill, applyPayload(query, beforePermissionChange))
            } finally { disableInputOnTake = false }
            ensure(!inputEnabled && player.containerMenu === menu && callbacks == 7 &&
                disabled.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                disabled.stock?.stock?.playerInventory?.get(2)?.count == 3 &&
                (4..6).all { menu.getSlot(it).item.isEmpty } && menu.getSlot(0).item.isEmpty,
                "a genuine donor onTake can deny an input without changing the Menu; revalidation refunds the withdrawal")

            inputEnabled = true
            fallbackRevoked = false
            fun resetReturns() {
                (10..13).forEach { player.inventory.setItem(it, ItemStack.EMPTY) }
                menu.getSlot(4).set(ItemStack(Items.GOLD_INGOT, 7))
                menu.getSlot(5).set(ItemStack(Items.IRON_INGOT, 6))
                menu.getSlot(6).set(ItemStack.EMPTY)
                player.inventory.setItem(2, ItemStack(Items.SUGAR_CANE, 3))
            }
            resetReturns()
            val beforeInputRevocation = preview(player, target, query)
            revokeReturnOnInputWrite = true
            val inputRevoked = try { perform(player, target.fill, applyPayload(query, beforeInputRevocation)) }
                finally { revokeReturnOnInputWrite = false }
            ensure(returnRevokedByTarget && player.containerMenu === menu && callbacks == 8 &&
                inputRevoked.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                (4..6).all { menu.getSlot(it).item.`is`(Items.SUGAR_CANE) } &&
                inputRevoked.stock?.stock?.playerInventory?.let { it[10].isEmpty &&
                    ItemStack.matches(it[11], ItemStack(Items.GOLD_INGOT, 7)) &&
                    ItemStack.matches(it[12], ItemStack(Items.IRON_INGOT, 6)) } == true,
                "a successful native input setter revokes the planned return; never write there or report complete")

            returnRevokedByTarget = false
            resetReturns()
            val beforeDepositRevocation = preview(player, target, query)
            revokeReturnOnFirstDeposit = true
            val depositRevoked = try { perform(player, target.fill, applyPayload(query, beforeDepositRevocation)) }
                finally { revokeReturnOnFirstDeposit = false }
            ensure(returnRevokedByDeposit && player.containerMenu === menu && callbacks == 9 &&
                depositRevoked.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                (4..6).all { menu.getSlot(it).item.`is`(Items.SUGAR_CANE) } &&
                depositRevoked.stock?.stock?.playerInventory?.let { ItemStack.matches(it[10], ItemStack(Items.GOLD_INGOT, 7)) &&
                    it[11].isEmpty && ItemStack.matches(it[12], ItemStack(Items.IRON_INGOT, 6)) } == true,
                "a successful first return setter revokes the later return; retain the first, never write to the stale cell")

            returnRevokedByDeposit = false
            (4..6).forEach { menu.getSlot(it).set(ItemStack.EMPTY) }
            val firstDonor = ItemStack(Items.SUGAR_CANE)
            val secondDonor = ItemStack(Items.SUGAR_CANE, 2)
            val cursor = ItemStack(Items.DIAMOND, 2)
            player.inventory.setItem(1, firstDonor.copy())
            player.inventory.setItem(2, secondDonor.copy())
            menu.carried = cursor.copy()
            val beforeFailedTake = preview(player, target, query)
            failAfterDonorTake = true
            val failedTake = try { perform(player, target.fill, applyPayload(query, beforeFailedTake)) }
                finally { failAfterDonorTake = false }
            ensure(failedTake.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                failedTakeCount == secondDonor.count && callbacks == 9 &&
                (0..9).all { menu.getSlot(it).item.isEmpty } && ItemStack.matches(menu.carried, cursor) &&
                failedTake.stock?.stock?.let {
                    ItemStack.matches(it.playerInventory[1], firstDonor) &&
                        ItemStack.matches(it.playerInventory[2], secondDonor) && ItemStack.matches(it.cursor, cursor)
                } == true,
                "a donor throwing in onTake refunds both measured withdrawals and settles with an unchanged cursor receipt")

            player.enderChestInventory.setItem(0, ItemStack(Items.SUGAR_CANE, 8))
            val beforeDonorRevocation = preview(player, target, query)
            revokeLaterDonorOnTake = true
            val revokedDonor = try { perform(player, target.fill, applyPayload(query, beforeDonorRevocation)) }
                finally { revokeLaterDonorOnTake = false }
            ensure(laterDonorRevoked && revokedDonor.result ==
                CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                callbacks == 9 && (0..9).all { menu.getSlot(it).item.isEmpty } &&
                revokedDonor.stock?.stock?.let {
                    ItemStack.matches(it.playerInventory[1], firstDonor) && ItemStack.matches(it.playerInventory[2], secondDonor)
                } == true && player.enderChestInventory.getItem(0).count == 8,
                "a donor callback revoking the next original cell neither touches that still-writable cell nor falls back to unselected Ender stock")

            laterDonorRevoked = false
            val beforeTargetGeneration = preview(player, target, query)
            val generationRequest = request(player, target.fill, applyPayload(query, beforeTargetGeneration))
            replaceTargetAfterPlacement = true
            val replacedTarget = try { HostCommands.execute(player, generationRequest) }
                finally { replaceTargetAfterPlacement = false }
            ensure(targetGeneration == 1L && player.containerMenu === menu &&
                replacedTarget.result == CommandFinal.Rejected(CommandRejection.REFRESH_REQUIRED, mayHaveApplied = true) &&
                callbacks == 10 && (4..6).all { ItemStack.matches(menu.getSlot(it).item, firstDonor) } &&
                menu.getSlot(0).item.`is`(Items.PAPER) &&
                replacedTarget.stock?.stock?.let {
                    it.playerInventory[1].isEmpty && it.playerInventory[2].isEmpty && ItemStack.matches(it.cursor, cursor)
                } == true && HostCommands.execute(player, generationRequest).result == CommandFinal.Rejected(CommandRejection.OUT_OF_ORDER),
                "the same Menu and exact old grid cannot prove completion once native placement replaces the target generation")
        }
        helper.succeed()
    }

    private inline fun withRecipe(player: ServerPlayer, holder: RecipeHolder<CraftingRecipe>, test: () -> Unit) {
        val manager = player.server.recipeManager
        val original = manager.recipes.toList()
        manager.replaceRecipes(original.filterNot { it.id() == holder.id() } + holder)
        try { test() } finally { manager.replaceRecipes(original) }
    }
}

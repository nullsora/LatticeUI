package com.nullsora.latticeui.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import java.util.function.Consumer;

/** Server inventory contract only: display mapping, visibility and input routing require client verification. */
@GameTestHolder("latticeui")
@PrefixGameTestTemplate(false)
public final class InventoryMenuGameTests {
    private static final ResourceLocation EMPTY_TEMPLATE = ResourceLocation.fromNamespaceAndPath("latticeui", "inventory_menu_empty");

    static {
        // All tests share an in-memory 1x1x1 template, avoiding a generated-world file or a test-only resource pack.
        // The class is loaded by NeoForge's GameTest scan only in a development GameTest run.
        NeoForge.EVENT_BUS.addListener(InventoryMenuGameTests::registerEmptyTemplate);
    }

    private InventoryMenuGameTests() {
    }

    private static void registerEmptyTemplate(ServerStartingEvent event) {
        if (!(event.getServer() instanceof net.minecraft.gametest.framework.GameTestServer)) {
            return;
        }
        CompoundTag tag = new CompoundTag();
        ListTag size = new ListTag();
        size.add(IntTag.valueOf(1));
        size.add(IntTag.valueOf(1));
        size.add(IntTag.valueOf(1));
        tag.put("size", size);
        tag.put("blocks", new ListTag());
        tag.put("palette", new ListTag());
        tag.put("entities", new ListTag());
        HolderGetter<Block> blocks = event.getServer().registryAccess().lookupOrThrow(Registries.BLOCK);
        event.getServer().getStructureManager().getOrCreate(EMPTY_TEMPLATE).load(blocks, tag);
    }

    private static Player player(GameTestHelper helper) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.moveTo(helper.absolutePos(new BlockPos(0, 0, 0)), 0, 0);
        return player;
    }

    @SuppressWarnings("removal")
    private static ServerPlayer craftingPlayer(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.moveTo(helper.absolutePos(new BlockPos(0, 0, 0)), 0, 0);
        return player;
    }

    @GameTest(template = "inventory_menu_empty")
    public static void craftingResultUpdatesAndNormalPickupConsumesInputs(GameTestHelper helper) {
        ServerPlayer player = craftingPlayer(helper);
        InventoryMenu menu = player.inventoryMenu;
        check(menu == player.containerMenu, "crafting uses the live inventory menu");
        check(menu.getSlot(0) instanceof ResultSlot && menu.getSlot(0).index == 0,
                "crafting output remains native ResultSlot at menu index 0");
        for (int index = 1; index <= 4; index++) {
            check(menu.getSlot(index).container == menu.getCraftSlots() &&
                    menu.getSlot(index).getContainerSlot() == index - 1,
                    "craft input must retain native menu index " + index);
        }
        menu.getSlot(1).set(new ItemStack(Items.OAK_LOG, 2));
        stack(menu.getSlot(0).getItem(), Items.OAK_PLANKS, 4, "computed recipe result");
        menu.clicked(0, 0, ClickType.PICKUP, player);
        stack(menu.getCarried(), Items.OAK_PLANKS, 4, "crafted cursor");
        stack(menu.getSlot(1).getItem(), Items.OAK_LOG, 1, "consumed exactly one log");
        stack(menu.getSlot(0).getItem(), Items.OAK_PLANKS, 4, "second result recalculated");
        menu.getSlot(1).set(ItemStack.EMPTY);
        empty(menu.getSlot(0).getItem(), "result cleared after removing inputs");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void shiftCraftingUsesResultCallbackAndProducesEveryOutput(GameTestHelper helper) {
        ServerPlayer player = craftingPlayer(helper);
        InventoryMenu menu = player.inventoryMenu;
        int[] crafted = {0};
        Consumer<PlayerEvent.ItemCraftedEvent> callback = event -> {
            if (event.getEntity() == player) {
                stack(event.getCrafting(), Items.OAK_PLANKS, 4, "craft event output");
                check(event.getInventory() == menu.getCraftSlots(), "craft event receives actual input matrix");
                crafted[0]++;
            }
        };
        NeoForge.EVENT_BUS.addListener(callback);
        try {
            menu.getSlot(1).set(new ItemStack(Items.OAK_LOG, 3));
            menu.clicked(0, 0, ClickType.QUICK_MOVE, player);
            empty(menu.getSlot(1).getItem(), "shift consumed three logs");
            empty(menu.getSlot(0).getItem(), "no recipe after shift");
            int outputCount = 0;
            for (int index = 0; index < 36; index++) {
                ItemStack stack = player.getInventory().getItem(index);
                if (stack.is(Items.OAK_PLANKS)) outputCount += stack.getCount();
            }
            check(outputCount == 12, "shift must put exactly 12 planks in inventory; got " + outputCount);
            empty(menu.getCarried(), "shift cursor");
            check(crafted[0] == 3, "one native crafting callback per recipe execution; got " + crafted[0]);
        } finally {
            NeoForge.EVENT_BUS.unregister(callback);
        }
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void craftingRemainderStaysInMatrixAndOutputCannotAcceptItems(GameTestHelper helper) {
        ServerPlayer player = craftingPlayer(helper);
        InventoryMenu menu = player.inventoryMenu;
        menu.getSlot(1).set(new ItemStack(Items.HONEY_BOTTLE));
        stack(menu.getSlot(0).getItem(), Items.SUGAR, 3, "honey recipe result");
        menu.setCarried(new ItemStack(Items.APPLE, 2));
        menu.clicked(0, 0, ClickType.PICKUP, player);
        stack(menu.getCarried(), Items.APPLE, 2, "cannot put apple into output");
        stack(menu.getSlot(0).getItem(), Items.SUGAR, 3, "blocked output unchanged");
        menu.setCarried(ItemStack.EMPTY);
        menu.clicked(0, 0, ClickType.PICKUP, player);
        stack(menu.getCarried(), Items.SUGAR, 3, "crafted sugar");
        stack(menu.getSlot(1).getItem(), Items.GLASS_BOTTLE, 1, "honey remainder in input slot");
        empty(menu.getSlot(0).getItem(), "honey result consumed");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void shiftCraftingLeavesNativeRemainderInInputSlot(GameTestHelper helper) {
        ServerPlayer player = craftingPlayer(helper);
        InventoryMenu menu = player.inventoryMenu;
        menu.getSlot(1).set(new ItemStack(Items.HONEY_BOTTLE));
        menu.clicked(0, 0, ClickType.QUICK_MOVE, player);
        stack(menu.getSlot(1).getItem(), Items.GLASS_BOTTLE, 1, "shift honey remainder");
        empty(menu.getSlot(0).getItem(), "shift sugar output consumed");
        int sugar = 0;
        for (int index = 0; index < 36; index++) {
            ItemStack item = player.getInventory().getItem(index);
            if (item.is(Items.SUGAR)) sugar += item.getCount();
        }
        check(sugar == 3, "shift sugar recipe must yield 3 sugar, got " + sugar);
        empty(menu.getCarried(), "shift honey cursor");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void outputCannotSwapWithHotbarOrEnterQuickCraft(GameTestHelper helper) {
        ServerPlayer player = craftingPlayer(helper);
        InventoryMenu menu = player.inventoryMenu;
        menu.getSlot(1).set(new ItemStack(Items.OAK_LOG));
        player.getInventory().setItem(0, new ItemStack(Items.CARROT, 2));
        menu.clicked(0, 0, ClickType.SWAP, player);
        stack(menu.getSlot(0).getItem(), Items.OAK_PLANKS, 4, "hotbar item cannot replace output");
        stack(menu.getSlot(36).getItem(), Items.CARROT, 2, "hotbar remains unchanged");
        stack(menu.getSlot(1).getItem(), Items.OAK_LOG, 1, "swap did not consume input");
        menu.setCarried(new ItemStack(Items.APPLE, 4));
        menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT, player);
        menu.clicked(0, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT, player);
        menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT, player);
        stack(menu.getCarried(), Items.APPLE, 4, "quick craft cannot place in output");
        stack(menu.getSlot(0).getItem(), Items.OAK_PLANKS, 4, "quick craft leaves result");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void doubleCollectSkipsResultButCanCollectCraftInputs(GameTestHelper helper) {
        ServerPlayer player = craftingPlayer(helper);
        InventoryMenu menu = player.inventoryMenu;
        menu.getSlot(1).set(new ItemStack(Items.OAK_LOG, 2));
        menu.setCarried(new ItemStack(Items.OAK_PLANKS, 1));
        menu.clicked(3, 0, ClickType.PICKUP_ALL, player);
        stack(menu.getCarried(), Items.OAK_PLANKS, 1, "double collect excludes crafted output");
        stack(menu.getSlot(0).getItem(), Items.OAK_PLANKS, 4, "double collect does not craft");
        menu.getSlot(2).set(new ItemStack(Items.OAK_LOG, 3));
        menu.setCarried(new ItemStack(Items.OAK_LOG, 1));
        menu.clicked(3, 0, ClickType.PICKUP_ALL, player);
        stack(menu.getCarried(), Items.OAK_LOG, 6, "double collect can scan two crafting inputs");
        empty(menu.getSlot(1).getItem(), "first collected input");
        empty(menu.getSlot(2).getItem(), "second collected input");
        empty(menu.getSlot(0).getItem(), "result recomputed after collecting inputs");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void fullInventoryStopsShiftCraftWithoutConsumingIngredients(GameTestHelper helper) {
        ServerPlayer player = craftingPlayer(helper);
        InventoryMenu menu = player.inventoryMenu;
        for (int index = 0; index < 36; index++) {
            player.getInventory().setItem(index, new ItemStack(Items.COBBLESTONE, 64));
        }
        menu.getSlot(1).set(new ItemStack(Items.OAK_LOG, 2));
        menu.clicked(0, 0, ClickType.QUICK_MOVE, player);
        stack(menu.getSlot(1).getItem(), Items.OAK_LOG, 2, "failed shift retains materials");
        stack(menu.getSlot(0).getItem(), Items.OAK_PLANKS, 4, "failed shift retains output");
        empty(menu.getCarried(), "failed shift leaves cursor empty");
        menu.clicked(0, 0, ClickType.PICKUP, player);
        stack(menu.getCarried(), Items.OAK_PLANKS, 4, "normal pickup works even when inventory is full");
        stack(menu.getSlot(1).getItem(), Items.OAK_LOG, 1, "normal pickup consumes once");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void serverMenuCloseReturnsCraftInputsAndCursorExactlyOnce(GameTestHelper helper) {
        ServerPlayer player = craftingPlayer(helper);
        InventoryMenu menu = player.inventoryMenu;
        menu.getSlot(1).set(new ItemStack(Items.OAK_LOG, 2));
        menu.getSlot(4).set(new ItemStack(Items.HONEY_BOTTLE, 1));
        menu.setCarried(new ItemStack(Items.APPLE, 3));
        // The close packet invokes ServerPlayer.doCloseContainer, not the client Screen.removed hook.
        player.doCloseContainer();
        empty(menu.getSlot(1).getItem(), "closed input one");
        empty(menu.getSlot(4).getItem(), "closed input four");
        empty(menu.getSlot(0).getItem(), "closed output");
        empty(menu.getCarried(), "closed cursor");
        int logs = 0;
        int honey = 0;
        int apples = 0;
        for (int index = 0; index < 36; index++) {
            ItemStack item = player.getInventory().getItem(index);
            if (item.is(Items.OAK_LOG)) logs += item.getCount();
            if (item.is(Items.HONEY_BOTTLE)) honey += item.getCount();
            if (item.is(Items.APPLE)) apples += item.getCount();
        }
        check(logs == 2 && honey == 1 && apples == 3,
                "close must return inputs and cursor once, got logs=" + logs + ", honey=" + honey + ", apples=" + apples);
        player.doCloseContainer();
        int total = 0;
        for (int index = 0; index < 36; index++) {
            ItemStack item = player.getInventory().getItem(index);
            if (item.is(Items.OAK_LOG) || item.is(Items.HONEY_BOTTLE) || item.is(Items.APPLE)) total += item.getCount();
        }
        check(total == 6, "repeat close must not duplicate returned materials or cursor");
        helper.succeed();
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new GameTestAssertException(message);
        }
    }

    private static void stack(ItemStack stack, Item item, int count, String location) {
        check(stack.is(item) && stack.getCount() == count,
                location + ": expected " + item + " x" + count + ", got " + stack);
    }

    private static void empty(ItemStack stack, String location) {
        check(stack.isEmpty(), location + ": expected empty, got " + stack);
    }

    @GameTest(template = "inventory_menu_empty")
    public static void actualSlotsAndInventoryCapacity(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        check(menu == player.containerMenu, "must use the player's active InventoryMenu");
        check(menu.slots.size() == 46, "InventoryMenu retains all 46 native slots without a carried container session");
        check(player.getInventory().getContainerSize() == 41, "player inventory capacity must be unchanged");

        for (int slotId = 9; slotId < 45; slotId++) {
            Slot slot = menu.getSlot(slotId);
            int inventoryIndex = slotId < 36 ? slotId : slotId - 36;
            check(slot.container == player.getInventory() && slot.getContainerSlot() == inventoryIndex,
                    "menu slot " + slotId + " must point at player inventory index " + inventoryIndex);
            Item item = slotId < 36 ? Items.APPLE : Items.CARROT;
            player.getInventory().setItem(inventoryIndex, new ItemStack(item, 1));
            check(slot.getItem().is(item), "menu slot " + slotId + " must read the real inventory");
        }
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void shiftMovesBetweenInventoryAndHotbar(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        player.getInventory().setItem(9, new ItemStack(Items.APPLE, 5));
        menu.clicked(9, 0, ClickType.QUICK_MOVE, player);
        empty(player.getInventory().getItem(9), "shift from main inventory");
        stack(player.getInventory().getItem(0), Items.APPLE, 5, "shift to hotbar");

        menu.clicked(36, 0, ClickType.QUICK_MOVE, player);
        empty(player.getInventory().getItem(0), "shift from hotbar");
        stack(player.getInventory().getItem(9), Items.APPLE, 5, "shift back to main inventory");
        empty(menu.getCarried(), "shift cursor");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void hiddenEquivalentKeepsShiftAndAutoEquip(GameTestHelper helper) {
        // Hidden base modules are a client-only display choice. No server visibility bit is sent to
        // InventoryMenu; running the same server clicks with either display choice has identical results.
        Player visible = player(helper);
        Player hiddenEquivalent = player(helper);
        for (Player player : new Player[]{visible, hiddenEquivalent}) {
            player.getInventory().setItem(9, new ItemStack(Items.IRON_HELMET));
            player.getInventory().setItem(10, new ItemStack(Items.APPLE, 3));
            player.inventoryMenu.clicked(9, 0, ClickType.QUICK_MOVE, player);
            player.inventoryMenu.clicked(10, 0, ClickType.QUICK_MOVE, player);
            empty(player.getInventory().getItem(9), "auto-equip source");
            stack(player.inventoryMenu.getSlot(5).getItem(), Items.IRON_HELMET, 1, "hidden-capable armor slot");
            stack(player.getInventory().getItem(0), Items.APPLE, 3, "hidden-capable hotbar");
        }
        for (int i = 0; i < 46; i++) {
            ItemStack first = visible.inventoryMenu.getSlot(i).getItem();
            ItemStack second = hiddenEquivalent.inventoryMenu.getSlot(i).getItem();
            check(ItemStack.isSameItemSameComponents(first, second) && first.getCount() == second.getCount(),
                    "display-only visibility must not change server slot " + i);
        }
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void leftRightPickupAndPlace(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        player.getInventory().setItem(9, new ItemStack(Items.APPLE, 5));
        menu.clicked(9, 1, ClickType.PICKUP, player); // Right click takes the larger half.
        stack(menu.getCarried(), Items.APPLE, 3, "right-click cursor");
        stack(menu.getSlot(9).getItem(), Items.APPLE, 2, "right-click source");
        menu.clicked(36, 1, ClickType.PICKUP, player); // Right click places one.
        stack(menu.getSlot(36).getItem(), Items.APPLE, 1, "right-click destination");
        stack(menu.getCarried(), Items.APPLE, 2, "right-click remainder");
        menu.clicked(37, 0, ClickType.PICKUP, player); // Left click places the remainder.
        stack(menu.getSlot(37).getItem(), Items.APPLE, 2, "left-click destination");
        empty(menu.getCarried(), "cursor after place");
        menu.clicked(37, 0, ClickType.PICKUP, player);
        empty(menu.getSlot(37).getItem(), "left-click pickup source");
        stack(menu.getCarried(), Items.APPLE, 2, "left-click pickup cursor");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void numberSwapUsesOriginalHotbarIndex(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        player.getInventory().setItem(9, new ItemStack(Items.APPLE, 2));
        player.getInventory().setItem(3, new ItemStack(Items.CARROT, 4));
        menu.clicked(9, 3, ClickType.SWAP, player);
        stack(menu.getSlot(9).getItem(), Items.CARROT, 4, "swapped main slot");
        stack(menu.getSlot(39).getItem(), Items.APPLE, 2, "hotbar key 3 must address slot 39");
        empty(menu.getCarried(), "swap cursor");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void dropOneAndWholeStack(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        player.getInventory().setItem(9, new ItemStack(Items.APPLE, 4));
        menu.clicked(9, 0, ClickType.THROW, player);
        stack(menu.getSlot(9).getItem(), Items.APPLE, 3, "drop-one remainder");
        menu.clicked(9, 1, ClickType.THROW, player);
        empty(menu.getSlot(9).getItem(), "drop-stack remainder");
        empty(menu.getCarried(), "drop cursor");
        AABB nearPlayer = new AABB(player.blockPosition()).inflate(5);
        int dropped = helper.getLevel().getEntitiesOfClass(ItemEntity.class, nearPlayer).stream()
                .filter(entity -> entity.getItem().is(Items.APPLE))
                .mapToInt(entity -> entity.getItem().getCount()).sum();
        check(dropped == 4, "dropped items must exist in the world exactly once; got " + dropped);
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void quickCraftDistributesAcrossMainAndHotbar(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        menu.setCarried(new ItemStack(Items.APPLE, 8));
        menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT, player);
        menu.clicked(9, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT, player);
        menu.clicked(36, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT, player);
        menu.clicked(-999, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT, player);
        stack(menu.getSlot(9).getItem(), Items.APPLE, 4, "drag main slot");
        stack(menu.getSlot(36).getItem(), Items.APPLE, 4, "drag hotbar slot");
        empty(menu.getCarried(), "drag remainder");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void doubleCollectIncludesHiddenEquivalentSlots(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        player.getInventory().setItem(9, new ItemStack(Items.APPLE, 6));
        player.getInventory().setItem(0, new ItemStack(Items.APPLE, 7));
        player.getInventory().setItem(10, new ItemStack(Items.CARROT, 2));
        menu.setCarried(new ItemStack(Items.APPLE, 1));
        menu.clicked(11, 0, ClickType.PICKUP_ALL, player); // Empty target; scan every real slot.
        stack(menu.getCarried(), Items.APPLE, 14, "collected cursor");
        empty(menu.getSlot(9).getItem(), "collected main slot");
        empty(menu.getSlot(36).getItem(), "collected hotbar slot even when visually hidden");
        stack(menu.getSlot(10).getItem(), Items.CARROT, 2, "unrelated item");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void armorSlotsKeepTheirNativeRestrictionsAndEquipment(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        Item[] armor = {Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS};
        EquipmentSlot[] slots = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
        for (int i = 0; i < armor.length; i++) {
            Slot slot = menu.getSlot(5 + i);
            check(slot.container == player.getInventory() && slot.getContainerSlot() == 39 - i,
                    "armor menu slot " + (5 + i) + " must keep its original inventory index");
            check(slot.getNoItemIcon() != null && slot.getMaxStackSize() == 1,
                    "armor slot must retain its native icon and stack limit");
            check(slot.mayPlace(new ItemStack(armor[i])) && !slot.mayPlace(new ItemStack(Items.APPLE)),
                    "armor slot must accept only the matching wearable item");
            menu.setCarried(new ItemStack(Items.APPLE));
            menu.clicked(5 + i, 0, ClickType.PICKUP, player);
            empty(slot.getItem(), "illegal armor placement");
            stack(menu.getCarried(), Items.APPLE, 1, "illegal armor stays on cursor");
            menu.setCarried(new ItemStack(armor[i]));
            menu.clicked(5 + i, 0, ClickType.PICKUP, player);
            stack(slot.getItem(), armor[i], 1, "equipped armor");
            stack(player.getItemBySlot(slots[i]), armor[i], 1, "real player equipment");
            empty(menu.getCarried(), "cursor after equipping");
            menu.clicked(5 + i, 0, ClickType.PICKUP, player);
            empty(slot.getItem(), "armor removed");
            stack(menu.getCarried(), armor[i], 1, "removed armor on cursor");
            menu.setCarried(ItemStack.EMPTY);
        }
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void bindingCurseBlocksSurvivalRemovalAndHotbarSwap(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        ItemStack boundHelmet = new ItemStack(Items.IRON_HELMET);
        boundHelmet.enchant(helper.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(Enchantments.BINDING_CURSE), 1);
        menu.getSlot(5).setByPlayer(boundHelmet);
        player.getInventory().setItem(0, new ItemStack(Items.GOLDEN_HELMET));
        check(!menu.getSlot(5).mayPickup(player), "survival player cannot remove bound armor");
        menu.clicked(5, 0, ClickType.PICKUP, player);
        menu.clicked(5, 0, ClickType.QUICK_MOVE, player);
        menu.clicked(5, 0, ClickType.SWAP, player);
        stack(menu.getSlot(5).getItem(), Items.IRON_HELMET, 1, "bound helmet remains equipped");
        stack(player.getInventory().getItem(0), Items.GOLDEN_HELMET, 1, "hotbar swap cannot bypass curse");
        empty(menu.getCarried(), "bound armor did not reach cursor");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void hiddenEquivalentAutoEquipsArmorAndOffhandAndShiftReturnsBoth(GameTestHelper helper) {
        // Hiding either client module must not change the unchanged server InventoryMenu route.
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        player.getInventory().setItem(9, new ItemStack(Items.IRON_HELMET));
        player.getInventory().setItem(10, new ItemStack(Items.SHIELD));
        menu.clicked(9, 0, ClickType.QUICK_MOVE, player);
        menu.clicked(10, 0, ClickType.QUICK_MOVE, player);
        empty(menu.getSlot(9).getItem(), "armor auto-equip source");
        empty(menu.getSlot(10).getItem(), "offhand auto-equip source");
        stack(menu.getSlot(5).getItem(), Items.IRON_HELMET, 1, "auto-equipped helmet");
        stack(menu.getSlot(45).getItem(), Items.SHIELD, 1, "auto-equipped shield");
        stack(player.getItemBySlot(EquipmentSlot.HEAD), Items.IRON_HELMET, 1, "helmet belongs to player");
        stack(player.getItemBySlot(EquipmentSlot.OFFHAND), Items.SHIELD, 1, "offhand belongs to player");
        menu.clicked(5, 0, ClickType.QUICK_MOVE, player);
        menu.clicked(45, 0, ClickType.QUICK_MOVE, player);
        empty(menu.getSlot(5).getItem(), "shift-removal of helmet");
        empty(menu.getSlot(45).getItem(), "shift-removal of shield");
        stack(menu.getSlot(9).getItem(), Items.IRON_HELMET, 1, "helmet returned to main inventory");
        stack(menu.getSlot(10).getItem(), Items.SHIELD, 1, "shield returned to main inventory");
        empty(menu.getCarried(), "shift route cursor");
        helper.succeed();
    }

    @GameTest(template = "inventory_menu_empty")
    public static void offhandAllowsDirectPickupAndVanillaSwapButtons(GameTestHelper helper) {
        Player player = player(helper);
        InventoryMenu menu = player.inventoryMenu;
        Slot offhand = menu.getSlot(45);
        check(offhand.container == player.getInventory() && offhand.getContainerSlot() == 40,
                "offhand must remain player inventory slot 40");
        check(offhand.getNoItemIcon() != null, "offhand must retain the shield empty-slot icon");
        menu.setCarried(new ItemStack(Items.APPLE, 3));
        menu.clicked(45, 0, ClickType.PICKUP, player);
        stack(offhand.getItem(), Items.APPLE, 3, "directly placed offhand item");
        empty(menu.getCarried(), "offhand pickup cursor");
        player.getInventory().setItem(0, new ItemStack(Items.CARROT, 2));
        menu.clicked(45, 0, ClickType.SWAP, player);
        stack(offhand.getItem(), Items.CARROT, 2, "number key swaps into offhand");
        stack(player.getInventory().getItem(0), Items.APPLE, 3, "number key old offhand item");
        menu.clicked(36, 40, ClickType.SWAP, player);
        stack(offhand.getItem(), Items.APPLE, 3, "offhand key swaps with hotbar");
        stack(menu.getSlot(36).getItem(), Items.CARROT, 2, "hotbar receives old offhand item");
        empty(menu.getCarried(), "swap cursor");
        helper.succeed();
    }
}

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
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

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
        check(menu.slots.size() == 46, "InventoryMenu must retain all 46 real slots");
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
}

package io.github.thebusybiscuit.slimefun4.implementation.items;

import java.io.File;
import java.nio.file.Files;

import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.Event;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.github.bakedlibs.dough.items.CustomItemStack;
import io.github.thebusybiscuit.slimefun4.api.events.PlayerRightClickEvent;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.core.handlers.ItemUseHandler;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.SlimefunItems;
import io.github.thebusybiscuit.slimefun4.implementation.items.backpacks.Cooler;
import io.github.thebusybiscuit.slimefun4.implementation.items.food.Juice;
import io.github.thebusybiscuit.slimefun4.implementation.items.magical.talismans.Talisman;
import io.github.thebusybiscuit.slimefun4.implementation.items.medical.Bandage;
import io.github.thebusybiscuit.slimefun4.implementation.items.medical.Splint;
import io.github.thebusybiscuit.slimefun4.implementation.items.medical.Vitamins;
import io.github.thebusybiscuit.slimefun4.implementation.listeners.BackpackListener;
import io.github.thebusybiscuit.slimefun4.implementation.listeners.CoolerListener;
import io.github.thebusybiscuit.slimefun4.test.TestUtilities;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;

class TestWorldConsumableToggles {

    private static ServerMock server;
    private static Slimefun plugin;
    private static World worldA;
    private static World worldB;
    private static Talisman talisman;
    private static Juice juice;
    private static Bandage bandage;
    private static Splint splint;
    private static Vitamins vitamins;
    private static Cooler cooler;
    private static CoolerListener coolerListener;
    private static World dungeon;

    @BeforeAll
    static void load() throws Exception {
        server = MockBukkit.mock();
        plugin = MockBukkit.load(Slimefun.class);
        worldA = server.addSimpleWorld("world_a");
        worldB = server.addSimpleWorld("world_b");

        File dir = new File(plugin.getDataFolder(), "world-settings");
        dir.mkdirs();
        Files.writeString(new File(dir, "world_a.yml").toPath(), "disabled-effects: [TALISMANS, CONSUMABLE_EFFECTS]\n");
        Files.writeString(new File(dir, "world_b.yml").toPath(), "enabled: true\n");
        // worlddungeon_1 is not on the whitelist, so Slimefun is off there, except for the whitelisted items
        dungeon = server.addSimpleWorld("worlddungeon_1");
        Files.writeString(new File(dir, "worlds.yml").toPath(), "whitelist:\n  enable: true\n  worlds: [world_a, world_b]\nwhitelist-items: [WORLD_TEST_SPLINT, WORLD_TEST_JUICE, ANVIL_TALISMAN]\n");
        Slimefun.getWorldSettingsService().reload();

        ItemGroup group = new ItemGroup(new NamespacedKey(plugin, "world_consumable_test"), CustomItemStack.create(Material.SNOWBALL, "Test"));

        talisman = new Talisman(SlimefunItems.TALISMAN_ANVIL, new ItemStack[] {}, true, false, "anvil");
        talisman.register(plugin);

        SlimefunItemStack juiceItem = new SlimefunItemStack("WORLD_TEST_JUICE", Color.RED, new PotionEffect(PotionEffectType.ABSORPTION, 6, 0), "&4Juice");
        juice = new Juice(group, juiceItem, RecipeType.NULL, new ItemStack[9]);
        juice.register(plugin);

        SlimefunItemStack bandageItem = new SlimefunItemStack("WORLD_TEST_BANDAGE", Material.WHITE_WOOL, "&cBandage");
        bandage = new Bandage(group, bandageItem, RecipeType.NULL, new ItemStack[9], new ItemStack(Material.WHITE_WOOL), 1);
        bandage.register(plugin);

        SlimefunItemStack splintItem = new SlimefunItemStack("WORLD_TEST_SPLINT", Material.STICK, "&cSplint");
        splint = new Splint(group, splintItem, RecipeType.NULL, new ItemStack[9], new ItemStack(Material.STICK));
        splint.register(plugin);

        SlimefunItemStack vitaminsItem = new SlimefunItemStack("WORLD_TEST_VITAMINS", Material.NETHER_WART, "&cVitamins");
        vitamins = new Vitamins(group, vitaminsItem, RecipeType.NULL, new ItemStack[9]);
        vitamins.register(plugin);

        SlimefunItemStack coolerItem = new SlimefunItemStack("WORLD_TEST_COOLER", Material.SNOWBALL, "&6Cooler", "", "&7ID: <ID>");
        cooler = new Cooler(18, group, coolerItem, RecipeType.NULL, new ItemStack[9]);
        cooler.register(plugin);
        coolerListener = new CoolerListener(plugin, cooler);
    }

    @AfterAll
    static void unload() {
        new File(plugin.getDataFolder(), "world-settings/worlds.yml").delete();
        MockBukkit.unmock();
    }

    private Player playerIn(World world) throws InterruptedException {
        Player p = server.addPlayer();
        TestUtilities.awaitProfile(p);
        p.teleport(world.getSpawnLocation());
        return p;
    }

    private boolean triggerTalisman(Player p) {
        p.getInventory().clear();
        p.getInventory().setItem(9, talisman.getItem().clone());
        ItemStack pickaxe = new ItemStack(Material.IRON_PICKAXE);
        p.getInventory().setItemInMainHand(pickaxe);
        return Talisman.trigger(new PlayerItemBreakEvent(p, pickaxe), talisman, false);
    }

    @Test
    void talismanDoesNotTriggerWhenDisabled() throws Exception {
        Player a = playerIn(worldA);
        Player b = playerIn(worldB);

        Assertions.assertFalse(triggerTalisman(a));
        Assertions.assertTrue(a.getInventory().containsAtLeast(talisman.getItem(), 1));

        Assertions.assertTrue(triggerTalisman(b));
    }

    @Test
    void juiceGivesNoEffectWhenDisabled() throws Exception {
        Player a = playerIn(worldA);
        Player b = playerIn(worldB);

        for (Player p : new Player[] { a, b }) {
            ItemStack stack = juice.getItem().clone();
            p.getInventory().setItemInMainHand(stack);
            juice.getItemHandler().onConsume(new PlayerItemConsumeEvent(p, stack, EquipmentSlot.HAND), p, stack);
        }

        Assertions.assertFalse(a.hasPotionEffect(PotionEffectType.ABSORPTION));
        Assertions.assertTrue(b.hasPotionEffect(PotionEffectType.ABSORPTION));
    }

    private void rightClick(Player p, SlimefunItem item, ItemUseHandler handler) {
        p.setHealth(5);
        p.getInventory().setItemInMainHand(item.getItem().clone().asQuantity(3));
        PlayerInteractEvent interact = new PlayerInteractEvent(p, Action.RIGHT_CLICK_AIR, p.getInventory().getItemInMainHand(), null, BlockFace.SELF, EquipmentSlot.HAND);
        handler.onRightClick(new PlayerRightClickEvent(interact));
    }

    @Test
    void vitaminsAreNotPlantedWhenDisabled() throws Exception {
        Player a = playerIn(worldA);
        a.setFireTicks(100);
        a.getInventory().setItemInMainHand(vitamins.getItem().clone().asQuantity(3));
        PlayerInteractEvent interact = new PlayerInteractEvent(a, Action.RIGHT_CLICK_BLOCK, a.getInventory().getItemInMainHand(), a.getWorld().getBlockAt(0, 63, 0), BlockFace.UP, EquipmentSlot.HAND);
        PlayerRightClickEvent event = new PlayerRightClickEvent(interact);
        vitamins.getItemHandler().onRightClick(event);

        // No effect, nothing consumed, but the item still cannot be planted as vanilla nether wart
        Assertions.assertEquals(100, a.getFireTicks());
        Assertions.assertEquals(3, a.getInventory().getItemInMainHand().getAmount());
        Assertions.assertEquals(Event.Result.DENY, event.useItem());
    }

    @Test
    void bandageNotUsedWhenDisabled() throws Exception {
        Player a = playerIn(worldA);

        rightClick(a, bandage, bandage.getItemHandler());

        Assertions.assertEquals(5, a.getHealth());
        Assertions.assertEquals(3, a.getInventory().getItemInMainHand().getAmount());
    }

    @Test
    void splintOnlyUsedWhereEnabled() throws Exception {
        Player a = playerIn(worldA);
        Player b = playerIn(worldB);

        rightClick(a, splint, splint.getItemHandler());
        rightClick(b, splint, splint.getItemHandler());

        Assertions.assertEquals(3, a.getInventory().getItemInMainHand().getAmount());
        Assertions.assertEquals(2, b.getInventory().getItemInMainHand().getAmount());
    }

    @Test
    void coolerDoesNotFeedWhenDisabled() throws Exception {
        Player a = playerIn(worldA);
        Player b = playerIn(worldB);

        for (Player p : new Player[] { a, b }) {
            PlayerProfile profile = PlayerProfile.find(p).orElseThrow();
            PlayerBackpack backpack = profile.createBackpack(cooler.getSize());
            backpack.getInventory().setItem(0, juice.getItem().clone());
            ItemStack personalCooler = cooler.getItem().clone();
            new BackpackListener().setBackpackId(p, personalCooler, 1, backpack.getId());
            p.getInventory().setItem(7, personalCooler);

            coolerListener.onHungerLoss(new FoodLevelChangeEvent(p, 16));

            boolean juiceStillThere = backpack.getInventory().getItem(0) != null;
            if (p == a) {
                Assertions.assertTrue(juiceStillThere);
                Assertions.assertFalse(p.hasPotionEffect(PotionEffectType.ABSORPTION));
            } else {
                Assertions.assertFalse(juiceStillThere);
                Assertions.assertTrue(p.hasPotionEffect(PotionEffectType.ABSORPTION));
            }
        }
    }

    @Test
    void whitelistedItemsWorkInDungeonWorlds() throws Exception {
        Assertions.assertFalse(Slimefun.getWorldSettingsService().isWorldEnabled(dungeon));
        Player p = playerIn(dungeon);

        // Whitelisted: the splint heals and is used up, the juice gives its effect, the talisman triggers
        rightClick(p, splint, splint.getItemHandler());
        Assertions.assertEquals(2, p.getInventory().getItemInMainHand().getAmount());

        ItemStack stack = juice.getItem().clone();
        p.getInventory().setItemInMainHand(stack);
        juice.getItemHandler().onConsume(new PlayerItemConsumeEvent(p, stack, EquipmentSlot.HAND), p, stack);
        Assertions.assertTrue(p.hasPotionEffect(PotionEffectType.ABSORPTION));

        Assertions.assertTrue(talisman.getId().equals("ANVIL_TALISMAN"));
        Assertions.assertTrue(triggerTalisman(p));

        // Not whitelisted: vitamins do nothing and are not used up
        p.setFireTicks(100);
        p.getInventory().setItemInMainHand(vitamins.getItem().clone().asQuantity(3));
        PlayerInteractEvent interact = new PlayerInteractEvent(p, Action.RIGHT_CLICK_AIR, p.getInventory().getItemInMainHand(), null, BlockFace.SELF, EquipmentSlot.HAND);
        vitamins.getItemHandler().onRightClick(new PlayerRightClickEvent(interact));
        Assertions.assertEquals(100, p.getFireTicks());
        Assertions.assertEquals(3, p.getInventory().getItemInMainHand().getAmount());
    }
}

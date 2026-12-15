package io.github.thebusybiscuit.slimefun4.utils;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.bakedlibs.dough.items.CustomItemStack;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.attributes.Soulbound;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;

import be.seeseemelk.mockbukkit.MockBukkit;

class TestSoulboundItem {

    private static Slimefun plugin;

    @BeforeAll
    public static void load() {
        MockBukkit.mock();
        plugin = MockBukkit.load(Slimefun.class);
    }

    @AfterAll
    public static void unload() {
        MockBukkit.unmock();
    }

    @Test
    @DisplayName("Verify that null and air throw Illegal Argument Exceptions")
    void testNullAndAir() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> SlimefunUtils.setSoulbound(null, true));

        ItemStack item = new ItemStack(Material.AIR);
        Assertions.assertThrows(IllegalArgumentException.class, () -> SlimefunUtils.setSoulbound(item, true));

        Assertions.assertFalse(SlimefunUtils.isSoulbound(null));
        Assertions.assertFalse(SlimefunUtils.isSoulbound(item));
    }

    @Test
    @DisplayName("Test whether an Item can be marked as soulbound")
    void testSetSoulbound() {
        ItemStack item = CustomItemStack.create(Material.DIAMOND, "&cI wanna be soulbound!");

        Assertions.assertFalse(SlimefunUtils.isSoulbound(item));

        SlimefunUtils.setSoulbound(item, true);
        Assertions.assertTrue(SlimefunUtils.isSoulbound(item));
        Assertions.assertTrue(item.getItemMeta().hasLore());

        SlimefunUtils.setSoulbound(item, false);
        Assertions.assertFalse(SlimefunUtils.isSoulbound(item));
        Assertions.assertFalse(item.getItemMeta().hasLore());
    }

    @Test
    @DisplayName("Make sure that marking an item as soulbound twice has no effect")
    void testDoubleCalls() {
        ItemStack item = CustomItemStack.create(Material.DIAMOND, "&cI wanna be soulbound!");

        SlimefunUtils.setSoulbound(item, true);
        SlimefunUtils.setSoulbound(item, true);

        Assertions.assertTrue(SlimefunUtils.isSoulbound(item));
        Assertions.assertTrue(item.getItemMeta().hasLore());

        SlimefunUtils.setSoulbound(item, false);
        SlimefunUtils.setSoulbound(item, false);

        Assertions.assertFalse(SlimefunUtils.isSoulbound(item));
        Assertions.assertFalse(item.getItemMeta().hasLore());
    }

    @Test
    @DisplayName("Test that soulbound Slimefun Items are soulbound")
    void testSoulboundSlimefunItem() {
        SlimefunItem item = new SoulboundMock(new ItemGroup(new NamespacedKey(plugin, "soulbound_itemgroup"), CustomItemStack.create(Material.REDSTONE, "&4Walshrus forever")));
        item.register(plugin);

        Assertions.assertTrue(SlimefunUtils.isSoulbound(item.getItem()));
    }

    @Test
    @DisplayName("Soulbound keeps working in worlds where Slimefun or the item is switched off")
    void testSoulboundIgnoresWorldSettings() {
        SlimefunItem item = new SoulboundMock("MOCK_SOULBOUND_WORLDS", new ItemGroup(new NamespacedKey(plugin, "soulbound_worlds"), CustomItemStack.create(Material.REDSTONE, "&4Worlds")));
        item.register(plugin);

        World itemOff = MockBukkit.getMock().addSimpleWorld("soulbound_item_off");
        World worldOff = MockBukkit.getMock().addSimpleWorld("soulbound_world_off");
        Slimefun.getWorldSettingsService().setEnabled(itemOff, item, false);
        Slimefun.getWorldSettingsService().setEnabled(worldOff, false);

        Assertions.assertTrue(item.isDisabledIn(itemOff));
        Assertions.assertTrue(item.isDisabledIn(worldOff));
        Assertions.assertTrue(SlimefunUtils.isSoulbound(item.getItem(), itemOff));
        Assertions.assertTrue(SlimefunUtils.isSoulbound(item.getItem(), worldOff));

        ItemStack runed = CustomItemStack.create(Material.DIAMOND_SWORD, "&cRuned");
        SlimefunUtils.setSoulbound(runed, true);
        Assertions.assertTrue(SlimefunUtils.isSoulbound(runed, worldOff));
    }

    private class SoulboundMock extends SlimefunItem implements Soulbound {

        public SoulboundMock(ItemGroup itemGroup) {
            this("MOCK_SOULBOUND", itemGroup);
        }

        public SoulboundMock(String id, ItemGroup itemGroup) {
            super(itemGroup, new SlimefunItemStack(id, Material.REDSTONE, "&4Almighty Redstone"), RecipeType.NULL, new ItemStack[9]);
        }

    }

}

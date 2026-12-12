package io.github.thebusybiscuit.slimefun4.storage.sql;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.github.thebusybiscuit.slimefun4.test.mocks.MockItemMetaDeserialization;

import be.seeseemelk.mockbukkit.MockBukkit;

class TestInventorySerializer {

    @BeforeAll
    static void load() {
        MockBukkit.mock();
        MockItemMetaDeserialization.register();
    }

    @AfterAll
    static void unload() {
        MockItemMetaDeserialization.unregister();
        MockBukkit.unmock();
    }

    @Test
    void roundTripsFiftyFourSlotsWithCustomLoreAndMeta() throws Exception {
        Map<Integer, ItemStack> items = new HashMap<>();
        for (int i = 0; i < 54; i++) {
            ItemStack stack = new ItemStack(Material.DIAMOND_SWORD, 1);
            ItemMeta meta = stack.getItemMeta();
            meta.setDisplayName("Blade #" + i);
            meta.setLore(List.of("Line 1 " + "x".repeat(200), "Line 2"));
            stack.setItemMeta(meta);
            items.put(i, stack);
        }
        String serialized = InventorySerializer.serialize("TEST_MACHINE", items);
        Map<Integer, ItemStack> restored = InventorySerializer.deserializeSlots(serialized);
        Assertions.assertEquals(54, restored.size());
        Assertions.assertEquals("Blade #53", restored.get(53).getItemMeta().getDisplayName());
        Assertions.assertEquals(List.of("Line 1 " + "x".repeat(200), "Line 2"), restored.get(0).getItemMeta().getLore());
    }

    @Test
    void roundTripsFiftyFourSlotsWithDifferentMaterialsAndAmounts() throws Exception {
        Material[] materials = { Material.STONE, Material.DIAMOND, Material.IRON_INGOT, Material.APPLE };
        Map<Integer, ItemStack> items = new HashMap<>();
        for (int i = 0; i < 54; i++) {
            items.put(i, new ItemStack(materials[i % materials.length], (i % 64) + 1));
        }

        Map<Integer, ItemStack> restored = InventorySerializer.deserializeSlots(InventorySerializer.serialize("TEST_MACHINE", items));

        Assertions.assertEquals(54, restored.size());
        for (int i = 0; i < 54; i++) {
            Assertions.assertEquals(materials[i % materials.length], restored.get(i).getType());
            Assertions.assertEquals((i % 64) + 1, restored.get(i).getAmount());
        }
    }

    @Test
    void throwsOnCorruptedYaml() {
        Assertions.assertThrows(InvalidConfigurationException.class,
            () -> InventorySerializer.deserializeSlots(":::not: [valid: yaml"));
    }

    @Test
    void writesPresetAndSkipsNullSlots() throws Exception {
        Map<Integer, ItemStack> items = new HashMap<>();
        items.put(3, new ItemStack(Material.STONE, 5));
        items.put(4, null);

        YamlConfiguration yaml = InventorySerializer.deserializeToYaml(InventorySerializer.serialize("MY_PRESET", items));
        Assertions.assertEquals("MY_PRESET", yaml.getString("preset"));
        Assertions.assertTrue(yaml.contains("3"));
        Assertions.assertFalse(yaml.contains("4"));
        Assertions.assertEquals(1, InventorySerializer.deserializeSlots(yaml.saveToString()).size());
    }
}

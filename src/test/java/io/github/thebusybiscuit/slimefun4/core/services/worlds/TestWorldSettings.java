package io.github.thebusybiscuit.slimefun4.core.services.worlds;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import be.seeseemelk.mockbukkit.MockBukkit;
import io.github.bakedlibs.dough.config.Config;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.worlds.SlimefunEffect;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.test.TestUtilities;

class TestWorldSettings {

    private static Slimefun plugin;
    private static SlimefunItem jetpack;
    private static SlimefunItem testItem;

    @TempDir
    File tempDir;

    @BeforeAll
    static void load() {
        MockBukkit.mock();
        plugin = MockBukkit.load(Slimefun.class);

        jetpack = Slimefun.getRegistry().getSlimefunItemIds().get("JETPACK");
        if (jetpack == null) {
            jetpack = TestUtilities.mockSlimefunItem(plugin, "JETPACK", new ItemStack(Material.BOOK));
            jetpack.register(plugin);
        }

        testItem = TestUtilities.mockSlimefunItem(plugin, "WS_TEST_ITEM", new ItemStack(Material.BOOK));
        testItem.register(plugin);
    }

    @AfterAll
    static void unload() {
        MockBukkit.unmock();
    }

    private Config config(String yaml) throws Exception {
        File file = new File(tempDir, "world-" + System.nanoTime() + ".yml");
        java.nio.file.Files.writeString(file.toPath(), yaml);
        return new Config(file);
    }

    private static List<LogRecord> capture(Logger logger, Runnable action) {
        List<LogRecord> records = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.setUseParentHandlers(false);
        logger.addHandler(handler);
        try {
            action.run();
        } finally {
            logger.removeHandler(handler);
        }
        return records;
    }

    private WorldSettings parse(Config config, String world) {
        Logger logger = Logger.getLogger("TestWorldSettings-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        return WorldSettings.fromConfig(config, world, Slimefun.getRegistry().getAllSlimefunItems(), logger);
    }

    @Test
    void listsDisableItemsAddonsAndEffects() throws Exception {
        Config config = config("disabled-items: [jetpack]\ndisabled-addons: [Slimefun]\ndisabled-effects: [radiation, Talismans]\n");
        WorldSettings settings = parse(config, "w");

        Assertions.assertTrue(settings.isItemDisabled(jetpack));
        Assertions.assertTrue(settings.isItemDisabled(testItem));
        Assertions.assertTrue(settings.isAddonDisabled("Slimefun"));
        Assertions.assertTrue(settings.isEffectDisabled(SlimefunEffect.RADIATION));
        Assertions.assertTrue(settings.isEffectDisabled(SlimefunEffect.TALISMANS));
        Assertions.assertFalse(settings.isEffectDisabled(SlimefunEffect.ARMOR_EFFECTS));
    }

    @Test
    void itemListOnlyDisablesListedItem() throws Exception {
        WorldSettings settings = parse(config("disabled-items: [jetpack]\n"), "w");

        Assertions.assertTrue(settings.isItemDisabled(jetpack));
        Assertions.assertFalse(settings.isItemDisabled(testItem));
        Assertions.assertTrue(settings.getDisabledItemIds().contains("JETPACK"));
    }

    @Test
    void legacyFalseLinesStillDisable() throws Exception {
        WorldSettings settings = parse(config("slimefun:\n  WS_TEST_ITEM: false\n"), "w");
        Assertions.assertTrue(settings.isItemDisabled(testItem));
        Assertions.assertFalse(settings.isItemDisabled(jetpack));
        Assertions.assertTrue(settings.getDisabledItemIds().contains("WS_TEST_ITEM"));

        WorldSettings addonOff = parse(config("slimefun:\n  enabled: false\n"), "w");
        Assertions.assertTrue(addonOff.isAddonDisabled("Slimefun"));
        Assertions.assertTrue(addonOff.isItemDisabled(testItem));
        Assertions.assertTrue(addonOff.isItemDisabled(jetpack));
    }

    @Test
    void legacyAllTrueDisablesNothing() throws Exception {
        StringBuilder yaml = new StringBuilder("slimefun:\n  enabled: true\n");
        for (SlimefunItem item : Slimefun.getRegistry().getAllSlimefunItems()) {
            yaml.append("  ").append(item.getId()).append(": true\n");
        }

        WorldSettings settings = parse(config(yaml.toString()), "w");
        Assertions.assertTrue(settings.getDisabledItemIds().isEmpty());
        Assertions.assertFalse(settings.isAddonDisabled("Slimefun"));
        Assertions.assertFalse(settings.isItemDisabled(testItem));
    }

    @Test
    void unknownNamesWarnOnceAndAreIgnored() throws Exception {
        Config config = config("disabled-items: [NOPE]\ndisabled-effects: [LASERS]\ndisabled-addons: [Ghost]\n");
        Logger logger = Logger.getLogger("TestWorldSettings-unknown");
        WorldSettings[] result = new WorldSettings[1];

        List<LogRecord> records = capture(logger, () -> result[0] = WorldSettings.fromConfig(config, "moon", Slimefun.getRegistry().getAllSlimefunItems(), logger));

        Assertions.assertEquals(3, records.size());
        for (LogRecord record : records) {
            Assertions.assertEquals(Level.WARNING, record.getLevel());
            Assertions.assertTrue(record.getMessage().contains("moon"));
        }
        Assertions.assertTrue(result[0].getDisabledItemIds().isEmpty());
        Assertions.assertFalse(result[0].isAddonDisabled("Ghost"));
        for (SlimefunEffect effect : SlimefunEffect.values()) {
            Assertions.assertFalse(result[0].isEffectDisabled(effect));
        }
    }

    @Test
    void worldOffDisablesEverything() throws Exception {
        Assertions.assertFalse(parse(config("enabled: false\n"), "w").isWorldEnabled());
        Assertions.assertTrue(parse(config("enabled: true\n"), "w").isWorldEnabled());
        Assertions.assertTrue(WorldSettings.allEnabled().isWorldEnabled());
    }

    @Test
    void missingKeysGetEmptyDefaults() throws Exception {
        Config config = config("");
        parse(config, "w");

        Assertions.assertFalse(config.contains("enabled"));
        for (String key : new String[] { "disabled-items", "disabled-addons", "disabled-effects" }) {
            Assertions.assertTrue(config.contains(key), key);
            Assertions.assertTrue(config.getStringList(key).isEmpty(), key);
        }
    }

    @Test
    void enabledAcceptsBooleanAndStrings() throws Exception {
        Assertions.assertFalse(parse(config("enabled: \"FALSE\"\n"), "w").isWorldEnabled());
        Assertions.assertTrue(parse(config("enabled: \"True\"\n"), "w").isWorldEnabled());
    }

    @Test
    void invalidEnabledWarnsAndKeepsWorldEnabled() throws Exception {
        Config config = config("enabled: maybe-not\n");
        Logger logger = Logger.getLogger("TestWorldSettings-enabled");
        WorldSettings[] result = new WorldSettings[1];

        List<LogRecord> records = capture(logger, () -> result[0] = WorldSettings.fromConfig(config, "moon", Slimefun.getRegistry().getAllSlimefunItems(), logger));

        Assertions.assertTrue(result[0].isWorldEnabled());
        Assertions.assertEquals(1, records.size());
        Assertions.assertEquals(Level.WARNING, records.get(0).getLevel());
        Assertions.assertTrue(records.get(0).getMessage().contains("moon"));
    }

    @Test
    void scalarInsteadOfListWarnsAndIsEmpty() throws Exception {
        Config config = config("disabled-items: JETPACK\ndisabled-addons:\n  a: b\n");
        Logger logger = Logger.getLogger("TestWorldSettings-scalar");
        WorldSettings[] result = new WorldSettings[1];

        List<LogRecord> records = capture(logger, () -> result[0] = WorldSettings.fromConfig(config, "moon", Slimefun.getRegistry().getAllSlimefunItems(), logger));

        Assertions.assertEquals(2, records.size());
        Assertions.assertTrue(records.get(0).getMessage().contains("disabled-items") && records.get(0).getMessage().contains("moon"));
        Assertions.assertTrue(records.get(1).getMessage().contains("disabled-addons") && records.get(1).getMessage().contains("moon"));
        Assertions.assertTrue(result[0].getDisabledItemIds().isEmpty());
        Assertions.assertFalse(result[0].isAddonDisabled("a"));
    }

    @Test
    void duplicateUnknownNamesWarnOnce() throws Exception {
        Config config = config("disabled-items: [NOPE, nope, ' Nope ']\n");
        Logger logger = Logger.getLogger("TestWorldSettings-dupes");

        List<LogRecord> records = capture(logger, () -> WorldSettings.fromConfig(config, "moon", Slimefun.getRegistry().getAllSlimefunItems(), logger));

        Assertions.assertEquals(1, records.size());
    }

    @Test
    void effectParseIsCaseInsensitive() {
        Assertions.assertEquals(SlimefunEffect.TALISMANS, SlimefunEffect.parse(" talismans ").orElseThrow());
        Assertions.assertTrue(SlimefunEffect.parse("lasers").isEmpty());
    }

    @Test
    void enabledFalseLogsHintToUseWorldsYml() throws Exception {
        Config config = config("enabled: false\n");
        Logger logger = Logger.getLogger("TestWorldSettings-hint");
        WorldSettings[] result = new WorldSettings[1];

        List<LogRecord> records = capture(logger, () -> result[0] = WorldSettings.fromConfig(config, "mars", Slimefun.getRegistry().getAllSlimefunItems(), logger));

        Assertions.assertFalse(result[0].isWorldEnabled());
        Assertions.assertEquals(1, records.size());
        Assertions.assertTrue(records.get(0).getMessage().contains("worlds.yml"));
    }
}

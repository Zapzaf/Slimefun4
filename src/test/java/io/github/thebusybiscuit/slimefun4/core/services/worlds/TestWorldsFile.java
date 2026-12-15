package io.github.thebusybiscuit.slimefun4.core.services.worlds;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestWorldsFile {

    @TempDir
    File tempDir;

    private final List<LogRecord> records = new ArrayList<>();

    private WorldsFile load(String yaml) throws Exception {
        File file = new File(tempDir, "worlds-" + System.nanoTime() + ".yml");
        Files.writeString(file.toPath(), yaml);

        Logger logger = Logger.getLogger("TestWorldsFile-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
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
        });

        return WorldsFile.load(file, logger);
    }

    private long warnings() {
        return records.stream().filter(r -> r.getLevel() == Level.WARNING).count();
    }

    @Test
    void defaultContentIsTheWhitelistExample() throws Exception {
        WorldsFile worlds = load(WorldsFile.DEFAULT_CONTENT);

        Assertions.assertEquals(WorldsFile.Mode.WHITELIST, worlds.getMode());
        Assertions.assertTrue(worlds.allows("world"));
        Assertions.assertTrue(worlds.allows("world_nether"));
        Assertions.assertTrue(worlds.allows("world_end"));
        Assertions.assertFalse(worlds.allows("disabled_world"));
        Assertions.assertFalse(worlds.allows("resources"));
        Assertions.assertEquals(0, warnings());
    }

    @Test
    void whitelistAllowsOnlyListedWorldsIgnoringCase() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: true\n  worlds:\n    - World\n    - MINING\nblacklist:\n  enable: false\n  worlds: []\n");

        Assertions.assertTrue(worlds.allows("world"));
        Assertions.assertTrue(worlds.allows("Mining"));
        Assertions.assertFalse(worlds.allows("world_nether"));
    }

    @Test
    void whitelistWinsOverBlacklist() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: true\n  worlds: [world]\nblacklist:\n  enable: true\n  worlds: [world, other]\n");

        Assertions.assertEquals(WorldsFile.Mode.WHITELIST, worlds.getMode());
        Assertions.assertTrue(worlds.allows("world"));
        Assertions.assertFalse(worlds.allows("other"));
        Assertions.assertFalse(worlds.allows("third"));
        Assertions.assertEquals(1, warnings());
    }

    @Test
    void blacklistBlocksOnlyListedWorlds() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: false\n  worlds: [world]\nblacklist:\n  enable: true\n  worlds: [Disabled_World]\n");

        Assertions.assertEquals(WorldsFile.Mode.BLACKLIST, worlds.getMode());
        Assertions.assertFalse(worlds.allows("disabled_world"));
        Assertions.assertTrue(worlds.allows("world"));
        Assertions.assertTrue(worlds.allows("anything_else"));
        Assertions.assertEquals(0, warnings());
    }

    @Test
    void bothOffAllowsEveryWorld() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: false\n  worlds: [world]\nblacklist:\n  enable: false\n  worlds: [world]\n");

        Assertions.assertEquals(WorldsFile.Mode.ALL, worlds.getMode());
        Assertions.assertTrue(worlds.allows("world"));
        Assertions.assertTrue(worlds.allows("other"));
    }

    @Test
    void emptyWhitelistWarnsAndAllowsNothing() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: true\n  worlds: []\n");

        Assertions.assertFalse(worlds.allows("world"));
        Assertions.assertEquals(1, warnings());
    }

    @Test
    void brokenFileWarnsAndAllowsEveryWorld() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: true\n  worlds: [world\n  : : :\n");

        Assertions.assertEquals(WorldsFile.Mode.ALL, worlds.getMode());
        Assertions.assertTrue(worlds.allows("anything"));
        Assertions.assertEquals(1, warnings());
    }

    @Test
    void invalidEnableValueWarnsAndCountsAsOff() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: yes-please\n  worlds: [world]\n");

        Assertions.assertEquals(WorldsFile.Mode.ALL, worlds.getMode());
        Assertions.assertTrue(worlds.allows("other"));
        Assertions.assertEquals(1, warnings());
    }

    @Test
    void allowAllNeedsNoFile() {
        Assertions.assertTrue(WorldsFile.allowAll().allows("anything"));
        Assertions.assertEquals(WorldsFile.Mode.ALL, WorldsFile.allowAll().getMode());
    }

    @Test
    void defaultContentWhitelistsFoodAndMedicalItems() throws Exception {
        WorldsFile worlds = load(WorldsFile.DEFAULT_CONTENT);

        for (String id : new String[] { "BANDAGE", "SPLINT", "MEDICINE", "VITAMINS", "RAG", "BEEF_JERKY", "APPLE_JUICE", "GOLDEN_APPLE_JUICE", "COOLER" }) {
            Assertions.assertTrue(worlds.isItemWhitelisted(id), id);
        }

        Assertions.assertFalse(worlds.isItemWhitelisted("WIND_STAFF"));
    }

    @Test
    void whitelistItemsIgnoreCaseAndStayEmptyWhenMissing() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: true\n  worlds: [world]\nwhitelist-items:\n  - bandage\n  - ' Splint '\n");

        Assertions.assertTrue(worlds.isItemWhitelisted("BANDAGE"));
        Assertions.assertTrue(worlds.isItemWhitelisted("SPLINT"));
        Assertions.assertFalse(worlds.isItemWhitelisted("MEDICINE"));

        WorldsFile none = load("whitelist:\n  enable: true\n  worlds: [world]\n");
        Assertions.assertFalse(none.isItemWhitelisted("BANDAGE"));
        Assertions.assertFalse(WorldsFile.allowAll().isItemWhitelisted("BANDAGE"));
    }

    @Test
    void whitelistItemsMustBeAList() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: true\n  worlds: [world]\nwhitelist-items: BANDAGE\n");

        Assertions.assertFalse(worlds.isItemWhitelisted("BANDAGE"));
        Assertions.assertEquals(1, warnings());
    }

    @Test
    void whitelistItemsAreReadEvenIfBothModesAreOff() throws Exception {
        WorldsFile worlds = load("whitelist:\n  enable: false\nwhitelist-items: [BANDAGE]\n");
        Assertions.assertTrue(worlds.isItemWhitelisted("BANDAGE"));
    }
}

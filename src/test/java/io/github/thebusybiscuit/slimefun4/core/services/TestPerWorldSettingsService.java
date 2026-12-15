package io.github.thebusybiscuit.slimefun4.core.services;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.worlds.SlimefunEffect;
import io.github.thebusybiscuit.slimefun4.core.services.worlds.WorldsFile;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.test.TestUtilities;

class TestPerWorldSettingsService {

    private static ServerMock server;
    private static Slimefun plugin;
    private static SlimefunItem item;
    private static World worldA;
    private static World worldB;

    private PerWorldSettingsService service;

    @BeforeAll
    static void load() {
        server = MockBukkit.mock();
        plugin = MockBukkit.load(Slimefun.class);

        item = TestUtilities.mockSlimefunItem(plugin, "PWS_TEST_ITEM", new ItemStack(Material.BOOK));
        item.register(plugin);

        worldA = server.addSimpleWorld("world_a");
        worldB = server.addSimpleWorld("world_b");
    }

    @AfterAll
    static void unload() {
        MockBukkit.unmock();
    }

    @BeforeEach
    void setUp() {
        service = new PerWorldSettingsService(plugin);
        service.getFile(worldA).delete();
        service.getFile(worldB).delete();
        service.getWorldsFile().delete();
    }

    private void writeWorlds(String yaml) throws Exception {
        File file = service.getWorldsFile();
        file.getParentFile().mkdirs();
        Files.writeString(file.toPath(), yaml);
    }

    private void write(World world, String yaml) throws Exception {
        File file = service.getFile(world);
        file.getParentFile().mkdirs();
        Files.writeString(file.toPath(), yaml);
    }

    @Test
    void isEffectEnabledFollowsList() throws Exception {
        write(worldA, "disabled-effects: [ARMOR_EFFECTS]\n");

        Assertions.assertFalse(service.isEffectEnabled(worldA, SlimefunEffect.ARMOR_EFFECTS));
        Assertions.assertTrue(service.isEffectEnabled(worldA, SlimefunEffect.RADIATION));
        Assertions.assertTrue(service.isEffectEnabled(worldB, SlimefunEffect.ARMOR_EFFECTS));

        write(worldB, "enabled: false\n");
        service.reload();
        Assertions.assertFalse(service.isEffectEnabled(worldB, SlimefunEffect.RADIATION));
    }

    @Test
    void isAddonEnabledIsFixed() throws Exception {
        Assertions.assertTrue(service.isAddonEnabled(worldB, plugin));

        write(worldA, "disabled-addons: [slimefun]\n");
        Assertions.assertFalse(service.isAddonEnabled(worldA, plugin));
        Assertions.assertFalse(service.isEnabled(worldA, item));
        Assertions.assertTrue(service.isEnabled(worldB, item));
    }

    @Test
    void setEnabledThenSaveRoundTrips() {
        service.setEnabled(worldA, item, false);
        Assertions.assertFalse(service.isEnabled(worldA, item));
        service.save(worldA);

        Assertions.assertTrue(service.reload() >= 2);
        Assertions.assertFalse(service.isEnabled(worldA, item));
        Assertions.assertTrue(service.isEnabled(worldB, item));

        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(service.getFile(worldA));
        Assertions.assertTrue(yaml.getStringList("disabled-items").contains("PWS_TEST_ITEM"));
        Assertions.assertFalse(yaml.contains("enabled"));

        service.setEnabled(worldA, false);
        service.save(worldA);
        service.reload();
        Assertions.assertFalse(service.isWorldEnabled(worldA));
        Assertions.assertFalse(YamlConfiguration.loadConfiguration(service.getFile(worldA)).getBoolean("enabled", true));
    }

    @Test
    void reloadPicksUpFileEdits() throws Exception {
        service.load(worldA);
        service.load(worldB);
        Assertions.assertTrue(service.isEnabled(worldA, item));

        write(worldA, "disabled-items: [PWS_TEST_ITEM]\n");
        Assertions.assertTrue(service.reload() >= 2);

        Assertions.assertFalse(service.isEnabled(worldA, item));
        Assertions.assertTrue(service.isEnabled(worldB, item));
    }

    @Test
    void reloadSwapsSnapshotAtomically() throws Exception {
        write(worldA, "disabled-items: [PWS_TEST_ITEM]\ndisabled-effects: [TALISMANS]\n");
        service.reload();

        AtomicBoolean running = new AtomicBoolean(true);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Thread reader = new Thread(() -> {
            try {
                while (running.get()) {
                    // The file never changes, so old and new snapshot give the same answers
                    if (service.isEnabled(worldA, item) || service.isEffectEnabled(worldA, SlimefunEffect.TALISMANS)) {
                        throw new AssertionError("Saw a half-built snapshot");
                    }
                    if (!service.isEnabled(worldB, item)) {
                        throw new AssertionError("Saw a wrong snapshot for world_b");
                    }
                }
            } catch (Throwable x) {
                failure.set(x);
            }
        });
        reader.start();

        try {
            for (int i = 0; i < 50; i++) {
                service.reload();
            }
        } finally {
            running.set(false);
            reader.join(10_000);
        }

        Assertions.assertNull(failure.get());
    }

    @Test
    void noFileIsCreatedForNewWorlds() throws Exception {
        World fresh = server.addSimpleWorld("world_fresh");
        service.getFile(fresh).delete();
        writeWorlds("whitelist:\n  enable: false\n");
        service.forceSaveOnLoad = true;

        service.load(fresh);
        service.reload();

        // worlds.yml decides where Slimefun works, so new worlds (e.g. dungeon instances) get no empty file
        Assertions.assertFalse(service.getFile(fresh).exists());
        Assertions.assertTrue(service.isEnabled(fresh, item));
        Assertions.assertTrue(service.isEffectEnabled(fresh, SlimefunEffect.RADIATION));
    }

    @Test
    void existingFileIsNotRewrittenOnLoad() throws Exception {
        write(worldA, "disabled-items: [PWS_TEST_ITEM]\n");
        service.forceSaveOnLoad = true;

        service.load(worldA);
        service.reload();

        Assertions.assertEquals("disabled-items: [PWS_TEST_ITEM]\n", Files.readString(service.getFile(worldA).toPath()));
        Assertions.assertFalse(service.isEnabled(worldA, item));
    }

    @Test
    void legacyLinesSurviveLoadAndSave() throws Exception {
        write(worldA, "slimefun:\n  PWS_TEST_ITEM: true\n  enabled: true\n");
        service.load(worldA);
        Assertions.assertTrue(service.isEnabled(worldA, item));

        service.save(worldA);

        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(service.getFile(worldA));
        Assertions.assertTrue(yaml.contains("slimefun.PWS_TEST_ITEM"));
        Assertions.assertTrue(yaml.getBoolean("slimefun.PWS_TEST_ITEM"));
        Assertions.assertTrue(yaml.contains("slimefun.enabled"));

        service.setEnabled(worldA, item, false);
        service.save(worldA);
        yaml = YamlConfiguration.loadConfiguration(service.getFile(worldA));
        Assertions.assertFalse(yaml.getBoolean("slimefun.PWS_TEST_ITEM"));
        List<String> disabled = yaml.getStringList("disabled-items");
        Assertions.assertTrue(disabled.contains("PWS_TEST_ITEM"));
    }

    @Test
    void saveKeepsUnknownItemIds() throws Exception {
        write(worldA, "disabled-items: [NOT_REGISTERED_ID]\n");
        service.load(worldA);

        service.setEnabled(worldA, item, false);
        service.save(worldA);

        List<String> disabled = YamlConfiguration.loadConfiguration(service.getFile(worldA)).getStringList("disabled-items");
        Assertions.assertTrue(disabled.contains("NOT_REGISTERED_ID"));
        Assertions.assertTrue(disabled.contains("PWS_TEST_ITEM"));

        service.setEnabled(worldA, item, true);
        service.save(worldA);
        disabled = YamlConfiguration.loadConfiguration(service.getFile(worldA)).getStringList("disabled-items");
        Assertions.assertTrue(disabled.contains("NOT_REGISTERED_ID"));
        Assertions.assertFalse(disabled.contains("PWS_TEST_ITEM"));
    }

    @Test
    void worldsYmlWhitelistSwitchesOtherWorldsOff() throws Exception {
        writeWorlds("whitelist:\n  enable: true\n  worlds: [WORLD_A]\nblacklist:\n  enable: false\n  worlds: [world_a]\n");
        service.reload();

        Assertions.assertTrue(service.isWorldEnabled(worldA));
        Assertions.assertTrue(service.isEnabled(worldA, item));

        Assertions.assertFalse(service.isWorldEnabled(worldB));
        Assertions.assertFalse(service.isEnabled(worldB, item));
        Assertions.assertFalse(service.isEffectEnabled(worldB, SlimefunEffect.RADIATION));
        Assertions.assertFalse(service.isAddonEnabled(worldB, plugin));
    }

    @Test
    void worldsYmlBlacklistAndReload() throws Exception {
        writeWorlds("whitelist:\n  enable: false\n  worlds: []\nblacklist:\n  enable: true\n  worlds: [world_b]\n");
        service.reload();

        Assertions.assertTrue(service.isEnabled(worldA, item));
        Assertions.assertFalse(service.isEnabled(worldB, item));

        writeWorlds("whitelist:\n  enable: false\n  worlds: []\nblacklist:\n  enable: false\n  worlds: [world_b]\n");
        service.reload();
        Assertions.assertTrue(service.isEnabled(worldB, item));
    }

    @Test
    void perWorldListsStillApplyInAllowedWorlds() throws Exception {
        writeWorlds("whitelist:\n  enable: true\n  worlds: [world_a, world_b]\n");
        write(worldA, "disabled-items: [PWS_TEST_ITEM]\n");
        service.reload();

        Assertions.assertTrue(service.isWorldEnabled(worldA));
        Assertions.assertFalse(service.isEnabled(worldA, item));
        Assertions.assertTrue(service.isEnabled(worldB, item));
    }

    @Test
    void worldsYmlIsCreatedWithTheDefaultOnFirstLoad() throws Exception {
        service.forceSaveOnLoad = true;
        service.reload();

        File file = service.getWorldsFile();
        Assertions.assertTrue(file.exists());
        Assertions.assertEquals(WorldsFile.DEFAULT_CONTENT, Files.readString(file.toPath()));

        // world_a is not in the default whitelist
        Assertions.assertFalse(service.isWorldEnabled(worldA));
        file.delete();
    }

    @Test
    void missingWorldsYmlInUnitTestsAllowsEverything() {
        service.reload();

        Assertions.assertFalse(service.getWorldsFile().exists());
        Assertions.assertTrue(service.isWorldEnabled(worldA));
    }

    @Test
    void worldNamedWorldsDoesNotClashWithWorldsYml() {
        World worlds = server.addSimpleWorld("worlds");
        Assertions.assertNotEquals(service.getWorldsFile(), service.getFile(worlds));
    }

    @Test
    void whitelistedItemsWorkInWorldsThatAreSwitchedOff() throws Exception {
        SlimefunItem other = TestUtilities.mockSlimefunItem(plugin, "PWS_OTHER_ITEM", new ItemStack(Material.PAPER));
        other.register(plugin);

        writeWorlds("whitelist:\n  enable: true\n  worlds: [world_a]\nwhitelist-items: [pws_test_item]\n");
        service.reload();

        // world_b is a "dungeon": Slimefun is off there, but the whitelisted item works with its effects
        Assertions.assertFalse(service.isWorldEnabled(worldB));
        Assertions.assertTrue(service.isEnabled(worldB, item));
        Assertions.assertFalse(item.isDisabledIn(worldB));
        Assertions.assertTrue(service.isEffectEnabled(worldB, SlimefunEffect.CONSUMABLE_EFFECTS, item));
        Assertions.assertFalse(service.isEffectEnabled(worldB, SlimefunEffect.CONSUMABLE_EFFECTS));

        Assertions.assertFalse(service.isEnabled(worldB, other));
        Assertions.assertFalse(service.isEffectEnabled(worldB, SlimefunEffect.CONSUMABLE_EFFECTS, other));

        // In an allowed world nothing changes
        Assertions.assertTrue(service.isEnabled(worldA, other));
        Assertions.assertTrue(service.isEffectEnabled(worldA, SlimefunEffect.CONSUMABLE_EFFECTS, other));
    }

    @Test
    void perWorldListsWinOverWhitelistItems() throws Exception {
        writeWorlds("whitelist:\n  enable: true\n  worlds: [world_a]\nwhitelist-items: [PWS_TEST_ITEM]\n");
        write(worldB, "disabled-items: [PWS_TEST_ITEM]\n");
        service.reload();
        Assertions.assertFalse(service.isEnabled(worldB, item));

        write(worldB, "disabled-effects: [CONSUMABLE_EFFECTS]\n");
        service.reload();
        Assertions.assertTrue(service.isEnabled(worldB, item));
        Assertions.assertFalse(service.isEffectEnabled(worldB, SlimefunEffect.CONSUMABLE_EFFECTS, item));
    }
}

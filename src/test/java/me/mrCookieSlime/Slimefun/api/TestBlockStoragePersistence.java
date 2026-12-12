package me.mrCookieSlime.Slimefun.api;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import be.seeseemelk.mockbukkit.entity.PlayerMock;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.AutoSavingService;
import io.github.thebusybiscuit.slimefun4.core.services.BackupService;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.listeners.WorldListener;
import io.github.thebusybiscuit.slimefun4.implementation.tasks.TickerTask;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.InventoryRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.InventorySerializer;
import io.github.thebusybiscuit.slimefun4.storage.sql.SqlBlockStorageBackend;
import io.github.thebusybiscuit.slimefun4.storage.sql.StorageConfig;
import io.github.thebusybiscuit.slimefun4.test.TestUtilities;
import io.github.thebusybiscuit.slimefun4.test.mocks.MockItemMetaDeserialization;

import me.mrCookieSlime.CSCoreLibPlugin.Configuration.Config;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.MenuListener;
import me.mrCookieSlime.Slimefun.Objects.handlers.BlockTicker;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.inventory.UniversalBlockMenu;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;

/**
 * Block data, inventories and chunk data must survive a restart: they are written to the SQL backend
 * and loaded again by a fresh {@link BlockStorage}.
 */
class TestBlockStoragePersistence {

    private static final String TICKING_ID = "PERSISTENCE_TEST_TICKING_BLOCK";
    private static final String MACHINE_ID = "PERSISTENCE_TEST_MACHINE";
    private static final String UNIVERSAL_ID = "PERSISTENCE_TEST_UNIVERSAL";
    private static final String BLOCKING_TICKER_ID = "PERSISTENCE_TEST_BLOCKING_TICKER";

    private static volatile CountDownLatch tickEntered = new CountDownLatch(1);
    private static volatile CountDownLatch tickRelease = new CountDownLatch(0);

    private static ServerMock server;
    private static Slimefun plugin;

    @BeforeAll
    public static void load() {
        server = MockBukkit.mock();
        plugin = MockBukkit.load(Slimefun.class);
        MockItemMetaDeserialization.register();

        // Tickers are disabled in the unit test config
        Slimefun.getCfg().setValue("URID.enable-tickers", true);
        SlimefunItem ticking = TestUtilities.mockSlimefunItem(plugin, TICKING_ID, new ItemStack(Material.FURNACE));
        ticking.addItemHandler(new BlockTicker() {

            @Override
            public boolean isSynchronized() {
                return false;
            }

            @Override
            public void tick(Block b, SlimefunItem item, Config data) {
                // Not ticked in this test
            }
        });
        ticking.register(plugin);

        SlimefunItem blocking = TestUtilities.mockSlimefunItem(plugin, BLOCKING_TICKER_ID, new ItemStack(Material.FURNACE));
        blocking.addItemHandler(new BlockTicker() {

            @Override
            public boolean isSynchronized() {
                return false;
            }

            @Override
            public void tick(Block b, SlimefunItem item, Config data) {
                // Keeps the async tick "in flight" until the test releases it
                tickEntered.countDown();

                try {
                    tickRelease.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        blocking.register(plugin);

        new TestPreset(MACHINE_ID, false);
        new TestPreset(UNIVERSAL_ID, true);

        new MenuListener(plugin);
    }

    @AfterAll
    public static void unload() {
        MockItemMetaDeserialization.unregister();
        MockBukkit.unmock();
    }

    @Test
    @DisplayName("Block ids, custom keys and energy charge survive a restart and the ticker is enabled again")
    void blocksAndExtraDataSurviveSimulatedRestart() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 10, 64, -20);

        BlockStorage.addBlockInfo(l, "id", TICKING_ID, true);
        BlockStorage.addBlockInfo(l, "owner", "some-player");
        BlockStorage.addBlockInfo(l, "energy-charge", "250");

        Assertions.assertTrue(Slimefun.getTickerTask().getLocations(l.getChunk()).contains(l));

        flush();
        List<BlockRow> rows = backend().loadBlocks(world.getName());
        Assertions.assertEquals(1, rows.size());
        Assertions.assertEquals(TICKING_ID, rows.get(0).blockId());

        Slimefun.getTickerTask().disableTicker(l);
        simulateRestart(world);

        Assertions.assertEquals(TICKING_ID, BlockStorage.checkID(l));
        Assertions.assertEquals("some-player", BlockStorage.getLocationInfo(l, "owner"));
        Assertions.assertEquals("250", BlockStorage.getLocationInfo(l, "energy-charge"));
        Assertions.assertTrue(Slimefun.getTickerTask().getLocations(l.getChunk()).contains(l));
    }

    @Test
    @DisplayName("Deleted and moved blocks stay deleted and moved after a restart")
    void deletedAndMovedBlocksPersistAcrossSimulatedRestart() {
        World world = TestUtilities.createWorld(server);
        Location deleted = new Location(world, 1, 70, 1);
        Location from = new Location(world, 2, 70, 2);
        Location to = new Location(world, 3, 70, 3);

        BlockStorage.addBlockInfo(deleted, "id", TICKING_ID);
        BlockStorage.addBlockInfo(from, "id", TICKING_ID);
        BlockStorage.addBlockInfo(from, "owner", "mover");
        flush();

        BlockStorage.deleteLocationInfoUnsafely(deleted, true);
        BlockStorage.moveLocationInfoUnsafely(from, to);
        simulateRestart(world);

        Assertions.assertFalse(BlockStorage.hasBlockInfo(deleted));
        Assertions.assertFalse(BlockStorage.hasBlockInfo(from));
        Assertions.assertEquals(TICKING_ID, BlockStorage.checkID(to));
        Assertions.assertEquals("mover", BlockStorage.getLocationInfo(to, "owner"));
    }

    @Test
    @DisplayName("Block inventories (saved directly or on close) and universal inventories survive a restart")
    void blockInventoryAndUniversalInventorySurviveSimulatedRestart() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location saved = new Location(world, 5, 64, 5);
        Location closed = new Location(world, 6, 64, 6);
        Location universalBlock = new Location(world, 7, 64, 7);

        BlockStorage.addBlockInfo(saved, "id", MACHINE_ID);
        BlockStorage.addBlockInfo(closed, "id", MACHINE_ID);
        BlockStorage.addBlockInfo(universalBlock, "id", UNIVERSAL_ID);

        // Saved through BlockMenu#save
        BlockMenu savedMenu = BlockStorage.getInventory(saved);
        savedMenu.replaceExistingItem(10, new ItemStack(Material.DIAMOND, 7));
        savedMenu.save(saved);
        Assertions.assertFalse(savedMenu.isDirty());

        // Saved when the player closes the menu
        BlockMenu closedMenu = BlockStorage.getInventory(closed);
        PlayerMock player = server.addPlayer();
        closedMenu.open(player);
        closedMenu.replaceExistingItem(11, new ItemStack(Material.APPLE, 3));
        player.closeInventory();
        Assertions.assertFalse(closedMenu.isDirty(), "MenuListener should save a dirty BlockMenu on close");

        // Universal inventory
        UniversalBlockMenu universal = BlockStorage.getUniversalInventory(universalBlock);
        universal.replaceExistingItem(12, new ItemStack(Material.EMERALD, 5));
        universal.save();

        Slimefun.getRegistry().getUniversalInventories().clear();
        BlockStorage.resetUniversalInventoriesLoaded();
        simulateRestart(world);

        BlockMenu restoredSaved = BlockStorage.getInventory(saved);
        Assertions.assertNotSame(savedMenu, restoredSaved);
        assertItem(restoredSaved.getItemInSlot(10), Material.DIAMOND, 7);

        BlockMenu restoredClosed = BlockStorage.getInventory(closed);
        Assertions.assertNotSame(closedMenu, restoredClosed);
        assertItem(restoredClosed.getItemInSlot(11), Material.APPLE, 3);

        UniversalBlockMenu restoredUniversal = BlockStorage.getUniversalInventory(UNIVERSAL_ID);
        Assertions.assertNotSame(universal, restoredUniversal);
        assertItem(restoredUniversal.getItemInSlot(12), Material.EMERALD, 5);
    }

    @Test
    @DisplayName("BlockStorage#save persists dirty block inventories")
    void storageSavePersistsDirtyInventories() {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 8, 64, 8);

        BlockStorage.addBlockInfo(l, "id", MACHINE_ID);
        BlockMenu menu = BlockStorage.getInventory(l);
        menu.replaceExistingItem(13, new ItemStack(Material.GOLD_INGOT, 9));

        BlockStorage.getStorage(world).save();
        Assertions.assertFalse(menu.isDirty());
        Assertions.assertEquals(0, Slimefun.getBlockStorageWriteQueue().getPendingCount());

        simulateRestart(world);
        assertItem(BlockStorage.getInventory(l).getItemInSlot(13), Material.GOLD_INGOT, 9);
    }

    @Test
    @DisplayName("A destroyed block's inventory is not restored")
    void destroyedInventoryIsDeleted() {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 9, 64, 9);

        BlockStorage.addBlockInfo(l, "id", MACHINE_ID);
        BlockMenu menu = BlockStorage.getInventory(l);
        menu.replaceExistingItem(10, new ItemStack(Material.DIAMOND, 1));
        menu.save(l);
        flush();

        BlockStorage.deleteLocationInfoUnsafely(l, true);
        simulateRestart(world);

        Assertions.assertFalse(BlockStorage.getStorage(world).hasInventory(l));
    }

    @Test
    @DisplayName("Chunk info survives a restart")
    void chunkInfoSurvivesSimulatedRestart() throws Exception {
        World world = TestUtilities.createWorld(server);

        BlockStorage.setChunkInfo(world, 3, -4, "resource", "42");
        BlockStorage.saveChunks();

        List<ChunkRow> rows = backend().loadChunks(world.getName());
        Assertions.assertEquals(1, rows.size());

        Slimefun.getRegistry().getChunks().clear();
        simulateRestart(world);

        Assertions.assertTrue(BlockStorage.hasChunkInfo(world, 3, -4));
        Assertions.assertEquals("42", BlockStorage.getChunkInfo(world, 3, -4, "resource"));
    }

    @Test
    @DisplayName("A volatile update on an existing block keeps its id and the other keys")
    void volatileUpdatesDoNotLoseTheBlock() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 11, 64, 11);

        BlockStorage.addBlockInfo(l, "id", TICKING_ID);
        BlockStorage.addBlockInfo(l, "owner", "someone");
        flush();

        BlockStorage.addBlockInfo(l, "energy-charge", "10");
        flush();

        Map<String, String> data = loadedData(world, l);
        Assertions.assertEquals(TICKING_ID, data.get("id"));
        Assertions.assertEquals("someone", data.get("owner"));
        Assertions.assertEquals("10", data.get("energy-charge"));
    }

    @Test
    @DisplayName("A world whose inventories cannot be loaded is not registered and its stored rows stay untouched")
    void failedInventoryLoadDoesNotRegisterTheWorld() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 20, 64, 20);

        BlockStorage.addBlockInfo(l, "id", MACHINE_ID);
        BlockMenu menu = BlockStorage.getInventory(l);
        menu.replaceExistingItem(10, new ItemStack(Material.DIAMOND, 4));
        menu.save(l);
        BlockStorage.setChunkInfo(world, 5, 5, "resource-a", "1");
        BlockStorage.setChunkInfo(world, 5, 5, "resource-b", "2");
        flush();

        // As after a restart: no chunk data in memory yet
        Slimefun.getRegistry().getChunks().clear();

        try (FailingBackend failing = new FailingBackend(true, false, false)) {
            List<LogRecord> logs = withBackend(failing, () -> {
                Slimefun.getRegistry().getWorlds().remove(world.getName());
                new BlockStorage(world);

                Assertions.assertNull(BlockStorage.getStorage(world));
                Assertions.assertEquals(3, failing.inventoryLoads, "one attempt and two retries");

                // A second attempt right after the failure does not stall the main thread again
                new BlockStorage(world);
                Assertions.assertEquals(3, failing.inventoryLoads);
                Assertions.assertNull(BlockStorage.getStorage(world));

                // Nothing can create an empty inventory or overwrite the block or the chunk data
                Assertions.assertNull(BlockStorage.getInventory(l));
                BlockStorage.addBlockInfo(l, "id", TICKING_ID);
                BlockStorage.setChunkInfo(world, 5, 5, "resource-a", "9");
                saveEverything();
            });

            Assertions.assertTrue(logs.stream().anyMatch(r -> r.getLevel() == Level.SEVERE && r.getMessage().contains(world.getName())), "the failure must be logged as SEVERE naming the world");
        }

        Assertions.assertEquals(MACHINE_ID, backend().loadBlocks(world.getName()).get(0).blockId());
        assertItem(storedInventory(world, l).get(10), Material.DIAMOND, 4);

        List<ChunkRow> chunks = backend().loadChunks(world.getName());
        Assertions.assertEquals(1, chunks.size());
        com.google.gson.JsonObject chunkData = com.google.gson.JsonParser.parseString(chunks.get(0).jsonData()).getAsJsonObject();
        Assertions.assertEquals("1", chunkData.get("resource-a").getAsString());
        Assertions.assertEquals("2", chunkData.get("resource-b").getAsString());

        // Once the database works again, the world loads with everything
        BlockStorage.forgetFailedWorldLoads();
        simulateRestart(world);
        Assertions.assertEquals(MACHINE_ID, BlockStorage.checkID(l));
        assertItem(BlockStorage.getInventory(l).getItemInSlot(10), Material.DIAMOND, 4);
        Assertions.assertEquals("2", BlockStorage.getChunkInfo(world, 5, 5, "resource-b"));
    }

    @Test
    @DisplayName("A connection timeout is not retried: the pool already waited for a connection")
    void connectionTimeoutIsNotRetried() throws Exception {
        World world = TestUtilities.createWorld(server);

        try (FailingBackend failing = new FailingBackend(true, false, true)) {
            withBackend(failing, () -> {
                Slimefun.getRegistry().getWorlds().remove(world.getName());
                new BlockStorage(world);

                Assertions.assertNull(BlockStorage.getStorage(world));
                Assertions.assertEquals(1, failing.inventoryLoads, "a connection timeout must not be retried");
            });
        }

        BlockStorage.forgetFailedWorldLoads();
        simulateRestart(world);
    }

    @Test
    @DisplayName("Saving a menu with a Location that has a yaw, pitch or fractional coordinates still saves it")
    void menuSavesWithNonBlockLocation() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 24, 64, 24);

        BlockStorage.addBlockInfo(l, "id", MACHINE_ID);
        BlockMenu menu = BlockStorage.getInventory(l);
        menu.replaceExistingItem(10, new ItemStack(Material.GOLD_INGOT, 3));
        menu.save(new Location(world, 24.5, 64.2, 24.7, 90F, 45F));
        flush();

        Assertions.assertFalse(menu.isDirty());
        assertItem(storedInventory(world, l).get(10), Material.GOLD_INGOT, 3);
    }

    @Test
    @DisplayName("Universal inventories that cannot be loaded are never replaced by empty ones")
    void failedUniversalInventoryLoadDoesNotOverwriteThem() throws Exception {
        World loaded = TestUtilities.createWorld(server);
        World world = TestUtilities.createWorld(server);

        BlockStorage.addBlockInfo(new Location(loaded, 21, 64, 21), "id", UNIVERSAL_ID);
        UniversalBlockMenu universal = BlockStorage.getUniversalInventory(UNIVERSAL_ID);
        universal.replaceExistingItem(14, new ItemStack(Material.EMERALD, 6));
        universal.save();
        flush();

        // As after a restart: the universal inventories still have to be loaded
        Slimefun.getRegistry().getUniversalInventories().clear();
        BlockStorage.resetUniversalInventoriesLoaded();

        try (FailingBackend failing = new FailingBackend(false, true, false)) {
            withBackend(failing, () -> {
                Slimefun.getRegistry().getWorlds().remove(world.getName());
                new BlockStorage(world);

                Assertions.assertNull(BlockStorage.getStorage(world));
                Assertions.assertEquals(3, failing.universalLoads, "one attempt and two retries");

                // Placing a universal block in a world that is loaded must not create an empty inventory
                BlockStorage.addBlockInfo(new Location(loaded, 22, 64, 22), "id", UNIVERSAL_ID);
                Assertions.assertNull(BlockStorage.getUniversalInventory(UNIVERSAL_ID));
                saveEverything();
            });
        }

        Map<Integer, ItemStack> stored = InventorySerializer.deserializeSlots(backend().loadUniversalInventories().get(UNIVERSAL_ID));
        assertItem(stored.get(14), Material.EMERALD, 6);

        BlockStorage.forgetFailedWorldLoads();
        simulateRestart(world);
        assertItem(BlockStorage.getUniversalInventory(UNIVERSAL_ID).getItemInSlot(14), Material.EMERALD, 6);
    }

    @Test
    @DisplayName("Saving a menu after its block was destroyed does not bring its items back")
    void destroyedMenuIsNotSavedAgain() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 23, 64, 23);

        BlockStorage.addBlockInfo(l, "id", MACHINE_ID);
        BlockMenu menu = BlockStorage.getInventory(l);
        menu.replaceExistingItem(10, new ItemStack(Material.DIAMOND, 2));
        menu.save(l);
        flush();

        // Edited again, then destroyed before the (deferred) save ran
        menu.replaceExistingItem(11, new ItemStack(Material.APPLE, 1));
        BlockStorage.deleteLocationInfoUnsafely(l, true);
        menu.save(l);
        flush();

        Assertions.assertTrue(storedInventory(world, l).isEmpty(), "the destroyed inventory must stay deleted");

        // A new machine placed there starts empty
        BlockStorage.addBlockInfo(l, "id", MACHINE_ID);
        simulateRestart(world);
        BlockMenu newMenu = BlockStorage.getInventory(l);
        Assertions.assertNull(newMenu.getItemInSlot(10));
        Assertions.assertNull(newMenu.getItemInSlot(11));
    }

    @Test
    @DisplayName("Unloading a world and loading it again before the next tick keeps the new BlockStorage")
    void worldUnloadThenImmediateReloadKeepsWorldRegisteredAndSavesBlocks() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location before = new Location(world, 30, 64, 30);
        Location after = new Location(world, 31, 64, 31);

        BlockStorage.addBlockInfo(before, "id", TICKING_ID);
        BlockStorage unloaded = BlockStorage.getStorage(world);

        new WorldListener(plugin).onWorldUnload(new WorldUnloadEvent(world));
        Assertions.assertTrue(unloaded.isMarkedForRemoval());
        Assertions.assertNull(BlockStorage.getStorage(world), "An unloaded world must not stay registered");

        // Loaded again before the ticker ran
        BlockStorage reloaded = BlockStorage.getOrCreate(world);
        Assertions.assertNotSame(unloaded, reloaded);
        Slimefun.getTickerTask().run();

        Assertions.assertSame(reloaded, BlockStorage.getStorage(world), "The ticker must not evict the newly loaded BlockStorage");
        Assertions.assertEquals(TICKING_ID, BlockStorage.checkID(before));

        BlockStorage.addBlockInfo(after, "id", TICKING_ID);
        flush();

        Assertions.assertEquals(TICKING_ID, loadedData(world, after).get("id"), "Blocks placed after the reload must be saved");
        Assertions.assertEquals(TICKING_ID, loadedData(world, before).get("id"));
    }

    @Test
    @DisplayName("A deletion queued for a world that was unloaded waits for the world instead of breaking the tick")
    void queuedDeletionForAnUnloadedWorldWaitsForItsReload() throws Exception {
        World unloadedWorld = TestUtilities.createWorld(server);
        World loadedWorld = TestUtilities.createWorld(server);
        Location deleted = new Location(unloadedWorld, 33, 64, 33);
        Location from = new Location(loadedWorld, 34, 64, 34);
        Location to = new Location(loadedWorld, 35, 64, 35);

        BlockStorage.addBlockInfo(deleted, "id", TICKING_ID);
        BlockStorage.addBlockInfo(from, "id", TICKING_ID);

        TickerTask ticker = new TickerTask();
        ticker.queueDelete(deleted, true);
        new WorldListener(plugin).onWorldUnload(new WorldUnloadEvent(unloadedWorld));
        ticker.queueMove(from, to);

        List<LogRecord> logs = captureLogs(ticker::run);
        Assertions.assertTrue(logs.stream().noneMatch(r -> r.getLevel() == Level.SEVERE), "The tick must not fail");
        Assertions.assertEquals(TICKING_ID, BlockStorage.checkID(to), "The other queued changes must still be applied");
        Assertions.assertTrue(ticker.isDeletedSoon(deleted), "The deletion must wait for its world");

        // Saved when the world was unloaded, deleted once it is loaded again
        BlockStorage.getOrCreate(unloadedWorld);
        Assertions.assertEquals(TICKING_ID, BlockStorage.checkID(deleted));
        ticker.run();

        Assertions.assertFalse(BlockStorage.hasBlockInfo(deleted));
        flush();
        Assertions.assertTrue(backend().loadBlocks(unloadedWorld.getName()).isEmpty());
    }

    @Test
    @DisplayName("getOrCreate and the constructor replace a BlockStorage that was marked for removal")
    void markedStorageIsReplacedOnTheNextLoad() {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 32, 64, 32);
        BlockStorage.addBlockInfo(l, "id", TICKING_ID);

        // Still registered, e.g. when another plugin unloads the world without the event reaching us
        BlockStorage marked = BlockStorage.getStorage(world);
        marked.saveAndRemove();

        BlockStorage fresh = BlockStorage.getOrCreate(world);
        Assertions.assertNotSame(marked, fresh);
        Assertions.assertSame(fresh, BlockStorage.getStorage(world));
        Assertions.assertEquals(TICKING_ID, BlockStorage.checkID(l));

        fresh.saveAndRemove();
        new BlockStorage(world);
        BlockStorage constructed = BlockStorage.getStorage(world);
        Assertions.assertNotSame(fresh, constructed);
        Assertions.assertFalse(constructed.isMarkedForRemoval());
        Assertions.assertEquals(TICKING_ID, BlockStorage.checkID(l));
    }

    @Test
    @DisplayName("TickerTask#haltAndDrain applies moves and deletions queued after the last async tick")
    void tickerHaltAndDrainProcessesPendingMovesAndDeletesEvenAfterAsyncTick() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location deleted = new Location(world, 40, 64, 40);
        Location from = new Location(world, 41, 64, 41);
        Location to = new Location(world, 42, 64, 42);

        BlockStorage.addBlockInfo(deleted, "id", TICKING_ID);
        BlockStorage.addBlockInfo(from, "id", TICKING_ID);
        BlockStorage.addBlockInfo(from, "owner", "mover");
        flush();

        TickerTask ticker = new TickerTask();
        ticker.run();

        ticker.queueDelete(deleted, true);
        ticker.queueMove(from, to);
        ticker.haltAndDrain(5000);

        // Applied right away, before anything is written to the database
        Assertions.assertTrue(ticker.isHalted());
        Assertions.assertFalse(ticker.isDeletedSoon(deleted));
        Assertions.assertFalse(ticker.isMovedSoon(from));
        Assertions.assertFalse(BlockStorage.hasBlockInfo(deleted));
        Assertions.assertFalse(BlockStorage.hasBlockInfo(from));
        Assertions.assertEquals("mover", BlockStorage.getLocationInfo(to, "owner"));

        flush();
        List<BlockRow> rows = backend().loadBlocks(world.getName());
        Assertions.assertEquals(1, rows.size());
        Assertions.assertEquals(42, rows.get(0).key().x());
    }

    @Test
    @DisplayName("TickerTask#haltAndDrain waits for an async tick that is still running")
    void tickerHaltAndDrainWaitsForAnInFlightAsyncTick() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location ticking = new Location(world, 50, 64, 50);
        Location from = new Location(world, 51, 64, 51);
        Location to = new Location(world, 52, 64, 52);

        TickerTask ticker = blockingTicker(ticking);
        BlockStorage.addBlockInfo(from, "id", TICKING_ID);
        Thread asyncTick = startBlockedTick(ticker);

        try {
            ticker.queueMove(from, to);

            Thread drain = new Thread(() -> ticker.haltAndDrain(5000), "Test haltAndDrain");
            drain.start();
            drain.join(300);
            Assertions.assertTrue(drain.isAlive(), "haltAndDrain must wait for the async tick that is still running");

            tickRelease.countDown();
            drain.join(5000);
            Assertions.assertFalse(drain.isAlive());
            asyncTick.join(5000);

            Assertions.assertFalse(BlockStorage.hasBlockInfo(from));
            Assertions.assertEquals(TICKING_ID, BlockStorage.checkID(to));
            Assertions.assertFalse(ticker.isMovedSoon(from));
        } finally {
            tickRelease.countDown();
            asyncTick.join(5000);
        }
    }

    @Test
    @DisplayName("TickerTask#haltAndDrain drains anyway (with a warning) if an async tick does not finish in time")
    void tickerHaltAndDrainDrainsAnywayAfterTheTimeout() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location ticking = new Location(world, 53, 64, 53);
        Location deleted = new Location(world, 54, 64, 54);
        Location from = new Location(world, 55, 64, 55);
        Location to = new Location(world, 56, 64, 56);

        TickerTask ticker = blockingTicker(ticking);
        BlockStorage.addBlockInfo(deleted, "id", TICKING_ID);
        BlockStorage.addBlockInfo(from, "id", TICKING_ID);
        Thread asyncTick = startBlockedTick(ticker);

        try {
            ticker.queueDelete(deleted, true);
            ticker.queueMove(from, to);

            List<LogRecord> logs = captureLogs(() -> ticker.haltAndDrain(200));

            Assertions.assertTrue(asyncTick.isAlive(), "The stuck tick is still running");
            Assertions.assertTrue(logs.stream().anyMatch(r -> r.getLevel() == Level.WARNING), "Giving up on the async tick must be logged");
            Assertions.assertFalse(BlockStorage.hasBlockInfo(deleted));
            Assertions.assertFalse(BlockStorage.hasBlockInfo(from));
            Assertions.assertEquals(TICKING_ID, BlockStorage.checkID(to));
        } finally {
            tickRelease.countDown();
            asyncTick.join(5000);
        }
    }

    @Test
    @DisplayName("The backup zip contains a valid copy of the SQLite database as blocks.db")
    void backupServiceCreatesValidZipContainingBlocksDbForSqlite(@TempDir File directory) throws Exception {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 60, 64, 60);
        BlockStorage.addBlockInfo(l, "id", TICKING_ID);
        flush();

        List<LogRecord> logs = captureLogs(() -> new BackupService(directory).run(backend()));
        Assertions.assertTrue(logs.stream().noneMatch(r -> r.getLevel().intValue() >= Level.WARNING.intValue()), "The backup must not log a warning");

        File[] files = directory.listFiles();
        Assertions.assertNotNull(files);
        Assertions.assertEquals(1, files.length, "Only the zip must be left: " + Arrays.toString(files));
        Assertions.assertTrue(files[0].getName().endsWith(".zip"));

        File extracted = new File(directory, "extracted.db");

        try (ZipFile zip = new ZipFile(files[0])) {
            Assertions.assertEquals(1, zip.size());
            ZipEntry entry = zip.getEntry("blocks.db");
            Assertions.assertNotNull(entry);

            try (InputStream input = zip.getInputStream(entry)) {
                Files.copy(input, extracted.toPath());
            }
        }

        byte[] header = new byte[16];

        try (InputStream input = Files.newInputStream(extracted.toPath())) {
            Assertions.assertEquals(16, input.readNBytes(header, 0, 16));
        }

        Assertions.assertArrayEquals("SQLite format 3\0".getBytes(StandardCharsets.US_ASCII), header);

        try (SqlBlockStorageBackend copy = new SqlBlockStorageBackend(StorageConfig.sqlite(extracted))) {
            List<BlockRow> rows = copy.loadBlocks(world.getName());
            Assertions.assertEquals(1, rows.size());
            Assertions.assertEquals(TICKING_ID, rows.get(0).blockId());
        }
    }

    @Test
    @DisplayName("The auto-save snapshots dirty menus and writes them with its own flush")
    void autoSaveSnapshotsDirtyMenusAndFlushesThem() throws Exception {
        World world = TestUtilities.createWorld(server);
        Location l = new Location(world, 61, 64, 61);

        BlockStorage.addBlockInfo(l, "id", MACHINE_ID);
        BlockMenu menu = BlockStorage.getInventory(l);
        menu.replaceExistingItem(10, new ItemStack(Material.IRON_INGOT, 4));
        Assertions.assertTrue(menu.isDirty());

        captureLogs(() -> {
            new AutoSavingService().saveAllBlocks();
            server.getScheduler().waitAsyncTasksFinished();
        });

        Assertions.assertFalse(menu.isDirty());
        Assertions.assertEquals(0, Slimefun.getBlockStorageWriteQueue().getPendingCount());
        assertItem(storedInventory(world, l).get(10), Material.IRON_INGOT, 4);
    }

    /**
     * A new {@link TickerTask} that ticks a block whose async ticker blocks until {@link #tickRelease}.
     */
    private static TickerTask blockingTicker(Location ticking) {
        BlockStorage.addBlockInfo(ticking, "id", BLOCKING_TICKER_ID);
        ticking.getChunk();

        TickerTask ticker = new TickerTask();
        ticker.enableTicker(ticking);
        return ticker;
    }

    private static Thread startBlockedTick(TickerTask ticker) throws InterruptedException {
        tickEntered = new CountDownLatch(1);
        tickRelease = new CountDownLatch(1);

        Thread asyncTick = new Thread(ticker::run, "Test async tick");
        asyncTick.start();
        Assertions.assertTrue(tickEntered.await(5, TimeUnit.SECONDS), "The async tick never started");
        return asyncTick;
    }

    private static Map<Integer, ItemStack> storedInventory(World world, Location l) throws Exception {
        for (InventoryRow row : backend().loadInventories(world.getName())) {
            if (row.key().x() == l.getBlockX() && row.key().y() == l.getBlockY() && row.key().z() == l.getBlockZ()) {
                return InventorySerializer.deserializeSlots(row.yamlContents());
            }
        }

        return Map.of();
    }

    private static void saveEverything() {
        for (BlockStorage storage : Slimefun.getRegistry().getWorlds().values()) {
            storage.save();
        }

        BlockStorage.saveChunks();
    }

    /**
     * Runs the given code with another block storage backend, capturing (and silencing) Slimefun's log.
     */
    private static List<LogRecord> withBackend(SqlBlockStorageBackend replacement, ThrowingRunnable runnable) throws Exception {
        Field field = Slimefun.class.getDeclaredField("blockStorageBackend");
        field.setAccessible(true);
        Object original = field.get(plugin);

        return captureLogs(() -> {
            try {
                field.set(plugin, replacement);
                runnable.run();
            } finally {
                field.set(plugin, original);
            }
        });
    }

    /**
     * Runs the given code, capturing (and silencing) Slimefun's log.
     */
    private static List<LogRecord> captureLogs(ThrowingRunnable runnable) throws Exception {
        Logger logger = plugin.getLogger();
        boolean useParentHandlers = logger.getUseParentHandlers();
        // Other threads (e.g. an async flush) may log too
        List<LogRecord> records = Collections.synchronizedList(new ArrayList<>());
        Handler handler = new Handler() {

            @Override
            public void publish(LogRecord logRecord) {
                records.add(logRecord);
            }

            @Override
            public void flush() {
                // Nothing to flush
            }

            @Override
            public void close() {
                // Nothing to close
            }
        };

        logger.addHandler(handler);
        logger.setUseParentHandlers(false);

        try {
            runnable.run();
        } finally {
            logger.removeHandler(handler);
            logger.setUseParentHandlers(useParentHandlers);
        }

        return records;
    }

    @FunctionalInterface
    private interface ThrowingRunnable {

        void run() throws Exception;
    }

    /**
     * A backend on the same database file whose inventory reads fail, either with a plain
     * {@link SQLException} or with the connection timeout that a pool reports.
     */
    private static class FailingBackend extends SqlBlockStorageBackend {

        private final boolean failInventories;
        private final boolean failUniversalInventories;
        private final boolean connectionTimeout;
        private int inventoryLoads;
        private int universalLoads;

        FailingBackend(boolean failInventories, boolean failUniversalInventories, boolean connectionTimeout) throws SQLException {
            super(StorageConfig.sqlite(currentDatabaseFile()));
            this.failInventories = failInventories;
            this.failUniversalInventories = failUniversalInventories;
            this.connectionTimeout = connectionTimeout;
        }

        private static File currentDatabaseFile() {
            return Slimefun.getBlockStorageBackend().getSqliteFile().orElseThrow();
        }

        private SQLException failure() {
            return connectionTimeout ? new SQLTransientConnectionException("Simulated connection timeout") : new SQLException("Simulated failure");
        }

        @Override
        public List<InventoryRow> loadInventories(String worldName) throws SQLException {
            inventoryLoads++;

            if (failInventories) {
                throw failure();
            }

            return super.loadInventories(worldName);
        }

        @Override
        public Map<String, String> loadUniversalInventories() throws SQLException {
            universalLoads++;

            if (failUniversalInventories) {
                throw failure();
            }

            return super.loadUniversalInventories();
        }
    }

    private static Map<String, String> loadedData(World world, Location l) throws Exception {
        for (BlockRow row : backend().loadBlocks(world.getName())) {
            if (row.key().x() == l.getBlockX() && row.key().y() == l.getBlockY() && row.key().z() == l.getBlockZ()) {
                BlockInfoConfig cfg = new BlockInfoConfig();
                com.google.gson.JsonObject json = com.google.gson.JsonParser.parseString(row.jsonData()).getAsJsonObject();
                json.entrySet().forEach(entry -> cfg.setValue(entry.getKey(), entry.getValue().getAsString()));
                return cfg.getMap();
            }
        }

        return Map.of();
    }

    private static void assertItem(ItemStack item, Material type, int amount) {
        Assertions.assertNotNull(item);
        Assertions.assertEquals(type, item.getType());
        Assertions.assertEquals(amount, item.getAmount());
    }

    private static SqlBlockStorageBackend backend() {
        return Slimefun.getBlockStorageBackend();
    }

    private static void flush() {
        Slimefun.getBlockStorageWriteQueue().flushNow();
    }

    private static void simulateRestart(World world) {
        flush();
        Slimefun.getRegistry().getWorlds().remove(world.getName());
        new BlockStorage(world);
        Assertions.assertNotNull(BlockStorage.getStorage(world));
    }

    private static class TestPreset extends BlockMenuPreset {

        TestPreset(String id, boolean universal) {
            super(id, "Persistence Test", universal);
        }

        @Override
        public void init() {
            setSize(27);

            for (int i = 0; i < 9; i++) {
                addItem(i, new ItemStack(Material.GLASS_PANE), (p, slot, item, action) -> false);
            }
        }

        @Override
        public boolean canOpen(Block b, Player p) {
            return true;
        }

        @Override
        public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
            return new int[0];
        }
    }
}

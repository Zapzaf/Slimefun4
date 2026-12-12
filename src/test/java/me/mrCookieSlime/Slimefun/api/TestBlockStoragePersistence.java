package me.mrCookieSlime.Slimefun.api;

import java.io.File;
import java.lang.reflect.Field;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import be.seeseemelk.mockbukkit.entity.PlayerMock;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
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

        Logger logger = plugin.getLogger();
        boolean useParentHandlers = logger.getUseParentHandlers();
        List<LogRecord> records = new ArrayList<>();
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
            field.set(plugin, replacement);
            runnable.run();
        } finally {
            field.set(plugin, original);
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

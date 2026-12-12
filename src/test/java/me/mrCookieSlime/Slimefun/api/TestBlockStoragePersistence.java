package me.mrCookieSlime.Slimefun.api;

import java.util.List;
import java.util.Map;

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
import io.github.thebusybiscuit.slimefun4.storage.sql.SqlBlockStorageBackend;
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

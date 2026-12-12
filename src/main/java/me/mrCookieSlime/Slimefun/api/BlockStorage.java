package me.mrCookieSlime.Slimefun.api;

import java.io.IOException;
import java.io.StringWriter;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

import org.apache.commons.lang.Validate;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.ItemStack;

import com.google.common.collect.ImmutableMap;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;

import io.github.bakedlibs.dough.blocks.BlockPosition;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.BlockRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkKey;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.ChunkRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageRecords.InventoryRow;
import io.github.thebusybiscuit.slimefun4.storage.sql.BlockStorageWriteQueue;
import io.github.thebusybiscuit.slimefun4.storage.sql.InventorySerializer;
import io.github.thebusybiscuit.slimefun4.storage.sql.SqlBlockStorageBackend;
import io.github.thebusybiscuit.slimefun4.utils.NumberUtils;

import me.mrCookieSlime.CSCoreLibPlugin.Configuration.Config;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.inventory.UniversalBlockMenu;

// This class really needs a VERY big overhaul
public class BlockStorage {

    private static final EmptyBlockData emptyBlockData = new EmptyBlockData();

    /*
     * Changes to one location are queued while holding its lock, reading the current state of that
     * location. Threads can then never queue an older state after a newer one (the async tickers write
     * to blocks while the main thread places and breaks them).
     */
    private static final Object[] PERSIST_LOCKS = new Object[64];

    static {
        for (int i = 0; i < PERSIST_LOCKS.length; i++) {
            PERSIST_LOCKS[i] = new Object();
        }
    }

    private final World world;
    private final Map<Location, Config> storage = new ConcurrentHashMap<>();
    private final Map<Location, BlockMenu> inventories = new ConcurrentHashMap<>();

    private static volatile boolean universalInventoriesLoaded = false;

    /*
     * Loading a world runs on the main thread: a few quick retries for transient database errors,
     * then the world is left unregistered rather than registered with partial data.
     */
    private static final long[] LOAD_RETRY_DELAYS_MS = { 250, 500 };

    /**
     * No retry is started once loading a world has taken this long, e.g. because a MySQL server is slow
     * to answer. Connection timeouts are never retried: the pool already waited for a connection.
     */
    private static final long LOAD_RETRY_BUDGET_MS = 1000;

    /**
     * After a world failed to load, new attempts for it are skipped for this long, so repeated calls
     * cannot stall the main thread with the retries again and again.
     */
    static final long FAILED_LOAD_COOLDOWN_MS = 60_000;

    private static final Map<String, FailedLoad> failedWorldLoads = new ConcurrentHashMap<>();

    /** A failed load of a world, only valid for the backend it failed with (a reload gets a new one). */
    private record FailedLoad(SqlBlockStorageBackend backend, long timestamp) {}

    /** The rows of one world, plus the universal inventories if they were not loaded yet. */
    private record LoadedRows(List<BlockRow> blocks, List<ChunkRow> chunks, List<InventoryRow> inventories, @Nullable Map<String, String> universalInventories) {}

    private int changes = 0;
    private AtomicBoolean isMarkedForRemoval = new AtomicBoolean(false);

    @Nullable
    public static BlockStorage getStorage(@Nonnull World world) {
        return Slimefun.getRegistry().getWorlds().get(world.getName());
    }

    @Nonnull
    public static BlockStorage getOrCreate(@Nonnull World world) {
        BlockStorage storage = Slimefun.getRegistry().getWorlds().get(world.getName());

        // A storage marked for removal belongs to an unloaded world: the world was loaded again
        if (storage == null || storage.isMarkedForRemoval()) {
            return new BlockStorage(world);
        } else {
            return storage;
        }
    }

    private static String serializeChunk(World world, int x, int z) {
        return world.getName() + ";Chunk;" + x + ';' + z;
    }

    @Nonnull
    private static BlockKey toBlockKey(@Nonnull Location l) {
        return new BlockKey(l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }

    @Nonnull
    private static Object persistLock(@Nonnull Object key) {
        return PERSIST_LOCKS[(key.hashCode() & 0x7fffffff) % PERSIST_LOCKS.length];
    }

    @Nullable
    private static BlockStorageWriteQueue getWriteQueue() {
        return Slimefun.instance() == null ? null : Slimefun.getBlockStorageWriteQueue();
    }

    /**
     * Creates and registers the {@link BlockStorage} of the given {@link World}, loading its blocks,
     * inventories and chunk data from the database.
     * <p>
     * If the database cannot be read, the world is <strong>not registered</strong>: its Slimefun blocks
     * do not work, and changes to its block data, inventories and chunk data are rejected (with a
     * warning), so the stored data is never overwritten by an incomplete copy. A later call (e.g. the
     * next time the world loads) tries again, but not within {@link #FAILED_LOAD_COOLDOWN_MS} of a
     * failed attempt.
     * <p>
     * If the world already has a registered {@link BlockStorage}, nothing happens, unless that one
     * was marked for removal (its world was unloaded): then it is replaced.
     *
     * @param w
     *            The {@link World}
     */
    public BlockStorage(World w) {
        this.world = w;

        if (world.getName().indexOf('.') != -1) {
            throw new IllegalArgumentException("Slimefun cannot deal with World names that contain a dot: " + w.getName());
        }

        BlockStorage existing = Slimefun.getRegistry().getWorlds().get(w.getName());

        if (existing != null) {
            if (!existing.isMarkedForRemoval()) {
                // Cancel the loading process if the world was already loaded
                return;
            }

            /*
             * Left over from an unload of this world (it was saved then): it must never stay registered
             * for the loaded world, not even if loading fails below.
             */
            Slimefun.getRegistry().getWorlds().remove(w.getName(), existing);
        }

        SqlBlockStorageBackend backend = Slimefun.getBlockStorageBackend();

        if (backend == null) {
            Slimefun.logger().log(Level.SEVERE, "The block storage is not available, Slimefun blocks in World \"{0}\" will not work", w.getName());
            return;
        }

        FailedLoad failed = failedWorldLoads.get(w.getName());

        if (failed != null && failed.backend() == backend && System.currentTimeMillis() - failed.timestamp() < FAILED_LOAD_COOLDOWN_MS) {
            Slimefun.logger().log(Level.WARNING, "Not loading the Slimefun blocks of World \"{0}\" yet, the last attempt failed less than {1} seconds ago", new Object[] { w.getName(), FAILED_LOAD_COOLDOWN_MS / 1000 });
            return;
        }

        Slimefun.logger().log(Level.INFO, "Loading Blocks for World \"{0}\"", w.getName());
        Slimefun.logger().log(Level.INFO, "This may take a long time...");

        LoadedRows rows = queryWithRetries(backend);

        if (rows == null) {
            failedWorldLoads.put(w.getName(), new FailedLoad(backend, System.currentTimeMillis()));
            return;
        }

        failedWorldLoads.remove(w.getName());

        loadBlocks(rows.blocks());
        loadChunks(rows.chunks());
        loadInventories(rows.inventories());
        loadUniversalInventories(rows.universalInventories());

        Slimefun.getRegistry().getWorlds().put(world.getName(), this);
    }

    /**
     * <strong>Do not call this method!</strong>
     * This method is used for internal purposes only: it forgets all failed world loads, so the next
     * {@link BlockStorage} of such a world loads right away (e.g. after the block storage was closed).
     */
    public static void forgetFailedWorldLoads() {
        failedWorldLoads.clear();
    }

    @Nullable
    private LoadedRows queryWithRetries(SqlBlockStorageBackend backend) {
        String name = world.getName();
        long start = System.currentTimeMillis();
        Exception lastError = null;

        for (int attempt = 0; attempt <= LOAD_RETRY_DELAYS_MS.length; attempt++) {
            if (attempt > 0) {
                if (lastError instanceof SQLTransientConnectionException || System.currentTimeMillis() - start > LOAD_RETRY_BUDGET_MS) {
                    break;
                }

                try {
                    Thread.sleep(LOAD_RETRY_DELAYS_MS[attempt - 1]);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            try {
                Map<String, String> universal = universalInventoriesLoaded ? null : backend.loadUniversalInventories();
                return new LoadedRows(backend.loadBlocks(name), backend.loadChunks(name), backend.loadInventories(name), universal);
            } catch (SQLException | RuntimeException x) {
                lastError = x;
            }
        }

        Exception cause = lastError;
        Slimefun.logger().log(Level.SEVERE, cause, () -> "Could not load the Slimefun blocks of World \"" + name + "\" from the database (" + cause + "). "
            + "The world is not registered: its Slimefun blocks will not work and changes to their blocks and chunk data are not saved, so the stored data stays untouched. "
            + "Slimefun tries again when the world is loaded the next time (at most once every " + (FAILED_LOAD_COOLDOWN_MS / 1000) + " seconds).");
        return null;
    }

    private void loadBlocks(List<BlockRow> rows) {
        long start = System.currentTimeMillis();
        long totalBlocks = 0;

        for (BlockRow row : rows) {
            if (loadBlock(row)) {
                totalBlocks++;
            }
        }

        if (totalBlocks > 0) {
            long time = (System.currentTimeMillis() - start);
            Slimefun.logger().log(Level.INFO, "Loaded a total of {0} Blocks for World \"{1}\" in {2}ms", new Object[] { totalBlocks, world.getName(), time });
            Slimefun.logger().log(Level.INFO, "Avg: {0}ms/Block", NumberUtils.roundDecimalNumber((double) time / (double) totalBlocks));
        }
    }

    private boolean loadBlock(BlockRow row) {
        BlockKey key = row.key();
        Location l = new Location(world, key.x(), key.y(), key.z());

        try {
            Config blockInfo = parseBlockInfo(l, row.jsonData());

            if (blockInfo == null || !blockInfo.contains("id")) {
                return false;
            }

            if (storage.putIfAbsent(l, blockInfo) != null) {
                // Locations are unique in the database, this should not happen
                if (Slimefun.getRegistry().logDuplicateBlockEntries()) {
                    Slimefun.logger().log(Level.INFO, "Ignoring duplicate block @ %d, %d, %d (%s -> %s)".formatted(l.getBlockX(), l.getBlockY(), l.getBlockZ(), blockInfo.getString("id"), storage.get(l).getString("id")));
                }

                return false;
            }

            if (Slimefun.getRegistry().getTickerBlocks().contains(row.blockId())) {
                Slimefun.getTickerTask().enableTicker(l);
            }

            return true;
        } catch (Exception x) {
            Slimefun.logger().log(Level.WARNING, x, () -> "Failed to load the Slimefun block " + row.blockId() + " @ " + key + " for Slimefun " + Slimefun.getVersion());
            return false;
        }
    }

    private void loadChunks(List<ChunkRow> rows) {
        for (ChunkRow row : rows) {
            ChunkKey key = row.key();

            try {
                BlockInfoConfig data = new BlockInfoConfig(parseJSON(row.jsonData()));
                Slimefun.getRegistry().getChunks().put(serializeChunk(world, key.chunkX(), key.chunkZ()), data);
            } catch (Exception x) {
                Slimefun.logger().log(Level.WARNING, x, () -> "Failed to load the chunk data " + key + " for Slimefun " + Slimefun.getVersion());
            }
        }
    }

    private void loadInventories(List<InventoryRow> rows) {
        for (InventoryRow row : rows) {
            BlockKey key = row.key();

            try {
                Location l = new Location(world, key.x(), key.y(), key.z());
                BlockMenuPreset preset = BlockMenuPreset.getPreset(row.presetId());

                if (preset == null) {
                    // This storage is not registered yet, so look up the id directly
                    Config blockInfo = storage.get(l);
                    preset = BlockMenuPreset.getPreset(blockInfo == null ? null : blockInfo.getString("id"));
                }

                if (preset != null) {
                    inventories.put(l, new BlockMenu(preset, l, InventorySerializer.deserializeToYaml(row.yamlContents())));
                }
            } catch (Exception x) {
                Slimefun.logger().log(Level.SEVERE, x, () -> "An Error occurred while loading this Block Inventory: " + key);
            }
        }
    }

    private static synchronized void loadUniversalInventories(@Nullable Map<String, String> rows) {
        // Null if they were already loaded when the rows were read
        if (rows == null || universalInventoriesLoaded) {
            return;
        }

        for (Map.Entry<String, String> row : rows.entrySet()) {
            try {
                BlockMenuPreset preset = BlockMenuPreset.getPreset(row.getKey());

                if (preset != null) {
                    Slimefun.getRegistry().getUniversalInventories().put(preset.getID(), new UniversalBlockMenu(preset, InventorySerializer.deserializeToYaml(row.getValue())));
                }
            } catch (Exception x) {
                Slimefun.logger().log(Level.SEVERE, x, () -> "An Error occurred while loading this universal Inventory: " + row.getKey());
            }
        }

        universalInventoriesLoaded = true;
    }

    /**
     * <strong>Do not call this method!</strong>
     * This method is used for internal purposes only: it makes the next {@link BlockStorage} load the
     * universal inventories again, e.g. after the block storage was closed in {@link Slimefun#onDisable()}.
     */
    public static void resetUniversalInventoriesLoaded() {
        universalInventoriesLoaded = false;
    }

    /**
     * Counts the changes that are not written yet: the changes queued for the database (of all
     * worlds) plus the unsaved changes of the inventories of this world and the universal inventories.
     */
    public void computeChanges() {
        BlockStorageWriteQueue writeQueue = getWriteQueue();
        changes = writeQueue == null ? 0 : writeQueue.getPendingCount();

        Map<Location, BlockMenu> inventories2 = new HashMap<>(inventories);
        for (Map.Entry<Location, BlockMenu> entry : inventories2.entrySet()) {
            changes += entry.getValue().getUnsavedChanges();
        }

        Map<String, UniversalBlockMenu> universalInventories2 = new HashMap<>(Slimefun.getRegistry().getUniversalInventories());
        for (Map.Entry<String, UniversalBlockMenu> entry : universalInventories2.entrySet()) {
            changes += entry.getValue().getUnsavedChanges();
        }
    }

    public int getChanges() {
        return changes;
    }

    /**
     * Queues the contents of every dirty inventory and writes all queued changes to the database.
     * Block data itself is queued as soon as it changes.
     */
    public void save() {
        computeChanges();

        if (changes == 0) {
            return;
        }

        Slimefun.logger().log(Level.INFO, "Saving block data for world \"{0}\" ({1} change(s) queued)", new Object[] { world.getName(), changes });

        queueDirtyInventories();
        queueDirtyUniversalInventories();

        BlockStorageWriteQueue writeQueue = getWriteQueue();

        if (writeQueue != null) {
            writeQueue.flushNow();
        }

        changes = 0;
    }

    /**
     * <strong>Do not call this method!</strong>
     * This method is used for internal purposes only: it queues the contents of every dirty
     * {@link BlockMenu} of this world for the database, without writing them yet. Call it on the main
     * thread (or while Slimefun shuts down), so the snapshots are taken right away.
     *
     * @return The number of dirty inventories that were queued
     */
    public int queueDirtyInventories() {
        int dirty = 0;

        for (Map.Entry<Location, BlockMenu> entry : new HashMap<>(inventories).entrySet()) {
            if (entry.getValue().isDirty()) {
                dirty++;
                entry.getValue().save(entry.getKey());
            }
        }

        return dirty;
    }

    /**
     * <strong>Do not call this method!</strong>
     * This method is used for internal purposes only: it queues the contents of every dirty
     * {@link UniversalBlockMenu} for the database, without writing them yet. Call it on the main thread
     * (or while Slimefun shuts down), so the snapshots are taken right away.
     *
     * @return The number of dirty universal inventories that were queued
     */
    public static int queueDirtyUniversalInventories() {
        int dirty = 0;

        for (UniversalBlockMenu menu : new ArrayList<>(Slimefun.getRegistry().getUniversalInventories().values())) {
            if (menu.isDirty()) {
                dirty++;
                menu.save();
            }
        }

        return dirty;
    }

    /**
     * <strong>Do not call this method!</strong>
     * This method is used for internal purposes only: it queues the contents of every dirty
     * {@link BlockMenu} of every registered world and of every dirty {@link UniversalBlockMenu} for the
     * database, without writing them yet. Call it on the main thread (or while Slimefun shuts down).
     *
     * @return The number of dirty inventories that were queued
     */
    public static int queueAllDirtyInventories() {
        int dirty = 0;

        for (BlockStorage storage : new ArrayList<>(Slimefun.getRegistry().getWorlds().values())) {
            dirty += storage.queueDirtyInventories();
        }

        return dirty + queueDirtyUniversalInventories();
    }

    public void saveAndRemove() {
        save();
        saveChunks();
        isMarkedForRemoval.set(true);
    }

    public boolean isMarkedForRemoval() {
        return isMarkedForRemoval.get();
    }

    /**
     * Writes all queued changes (chunk data is queued as soon as it changes) to the database.
     */
    public static void saveChunks() {
        BlockStorageWriteQueue writeQueue = getWriteQueue();

        if (writeQueue != null) {
            writeQueue.flushNow();
        }
    }

    /**
     * This will return an {@link ImmutableMap} of the underline {@code Map<String, Config>} of
     * this worlds {@link BlockStorage}.
     *
     * @return An {@link ImmutableMap} of the raw data.
     */
    @Nonnull
    public Map<Location, Config> getRawStorage() {
        return ImmutableMap.copyOf(this.storage);
    }

    /**
     * This will return an {@link ImmutableMap} of the underline {@code Map<String, Config>} of
     * this worlds {@link BlockStorage}. If there is no registered world then this will return null.
     *
     * @param world
     *            The world of which to fetch the data from.
     * @return An {@link ImmutableMap} of the raw data or null if the world isn't registered.
     */
    @Nullable
    public static Map<Location, Config> getRawStorage(@Nonnull World world) {
        Validate.notNull(world, "World cannot be null!");

        BlockStorage storage = getStorage(world);
        if (storage != null) {
            return storage.getRawStorage();
        } else {
            return null;
        }
    }

    public static void store(Block block, ItemStack item) {
        SlimefunItem sfitem = SlimefunItem.getByItem(item);

        if (sfitem != null) {
            addBlockInfo(block, "id", sfitem.getId(), true);
        }
    }

    public static void store(Block block, String item) {
        addBlockInfo(block, "id", item, true);
    }

    /**
     * Retrieves the SlimefunItem's ItemStack from the specified Block.
     * If the specified Block is registered in BlockStorage,
     * its data will be erased from it, regardless of the returned value.
     *
     * @param block
     *            the block to retrieve the ItemStack from
     * 
     * @return the SlimefunItem's ItemStack corresponding to the block if it has one, otherwise null
     */
    @Nullable
    public static ItemStack retrieve(@Nonnull Block block) {
        SlimefunItem item = check(block);

        if (item == null) {
            return null;
        } else {
            clearBlockInfo(block);
            return item.getItem();
        }
    }

    @Nonnull
    public static Config getLocationInfo(Location l) {
        BlockStorage storage = getStorage(l.getWorld());

        if (storage == null) {
            return emptyBlockData;
        }

        Config cfg = storage.storage.get(l);
        return cfg == null ? emptyBlockData : cfg;
    }

    @Nonnull
    private static Map<String, String> parseJSON(String json) {
        Map<String, String> map = new ConcurrentHashMap<>(); // shared between the main thread and async tickers

        if (json != null && json.length() > 2) {
            JsonParser parser = new JsonParser();
            JsonObject obj = parser.parse(json).getAsJsonObject();

            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                map.put(entry.getKey(), entry.getValue().getAsString());
            }
        }

        return map;
    }

    private static BlockInfoConfig parseBlockInfo(Location l, String json) {
        try {
            return new BlockInfoConfig(parseJSON(json));
        } catch (Exception x) {
            Logger logger = Slimefun.logger();
            logger.log(Level.WARNING, x.getClass().getName());
            logger.log(Level.WARNING, "Failed to parse BlockInfo for Block @ {0}, {1}, {2}", new Object[] { l.getBlockX(), l.getBlockY(), l.getBlockZ() });
            logger.log(Level.WARNING, json);
            logger.log(Level.WARNING, "");
            logger.log(Level.WARNING, "IGNORE THIS ERROR UNLESS IT IS SPAMMING");
            logger.log(Level.WARNING, "");
            logger.log(Level.SEVERE, x, () -> "An Error occurred while parsing Block Info for Slimefun " + Slimefun.getVersion());
            return null;
        }
    }

    private static String serializeBlockInfo(Config cfg) {
        StringWriter string = new StringWriter();

        try (JsonWriter writer = new JsonWriter(string)) {
            writer.setLenient(true);
            writer.beginObject();

            for (String key : cfg.getKeys()) {
                String value = cfg.getString(key);

                // The key may have been removed by another thread in the meantime
                if (value != null) {
                    writer.name(key).value(value);
                }
            }

            writer.endObject();
            return string.toString();
        } catch (IOException x) {
            Slimefun.logger().log(Level.SEVERE, "An error occurred while serializing BlockInfo", x);
            return null;
        }
    }

    public static String getLocationInfo(Location l, String key) {
        return getLocationInfo(l).getString(key);
    }

    public static String getLocationInfo(BlockPosition l, String key) {
        return getLocationInfo(l.toLocation()).getString(key);
    }

    public static void addBlockInfo(Location l, String key, String value) {
        addBlockInfo(l, key, value, false);
    }

    public static void addBlockInfo(BlockPosition l, String key, String value) {
        addBlockInfo(l.toLocation(), key, value, false);
    }

    public static void addBlockInfo(Block block, String key, String value) {
        addBlockInfo(block.getLocation(), key, value);
    }

    public static void addBlockInfo(Block block, String key, String value, boolean updateTicker) {
        addBlockInfo(block.getLocation(), key, value, updateTicker);
    }

    public static void addBlockInfo(BlockPosition l, String key, String value, boolean updateTicker) {
        addBlockInfo(l.toLocation(), key, value, updateTicker);
    }

    public static void addBlockInfo(Location l, String key, String value, boolean updateTicker) {
        BlockStorage storage = getStorage(l.getWorld());

        if (storage == null) {
            // Logs the "non-registered World" warning
            setBlockInfo(l, new BlockInfoConfig(), updateTicker, true);
            return;
        }

        /*
         * Get or create the data atomically. Async tickers (e.g. the energy network) write to
         * block data while players place blocks on the main thread. With a separate get and put,
         * an async write that read "no data" could overwrite a block that was just placed, and the
         * block would lose its id and turn into a vanilla block.
         */
        boolean[] created = { false };
        Config cfg = storage.storage.computeIfAbsent(l, k -> {
            created[0] = true;
            return new BlockInfoConfig();
        });
        cfg.setValue(key, value);

        // Only changes to other keys of an existing block (e.g. "energy-charge") can wait for the periodic flush
        boolean structural = created[0] || "id".equals(key);
        setBlockInfo(l, cfg, updateTicker, structural);
    }

    public static boolean hasBlockInfo(Block block) {
        return hasBlockInfo(block.getLocation());
    }

    public static boolean hasBlockInfo(Location l) {
        BlockStorage storage = getStorage(l.getWorld());

        if (storage != null) {
            Config cfg = storage.storage.get(l);
            return cfg != null && cfg.getString("id") != null;
        } else {
            return false;
        }
    }

    private static void setBlockInfo(Location l, Config cfg, boolean updateTicker, boolean structural) {
        BlockStorage storage = getStorage(l.getWorld());

        if (storage == null) {
            Slimefun.logger().warning("Could not set Block info for non-registered World '" + l.getWorld().getName() + "'. Is some plugin trying to store data in a fake world?");
            return;
        }

        storage.storage.put(l, cfg);
        String id = cfg.getString("id");
        BlockMenuPreset preset = BlockMenuPreset.getPreset(id);

        if (preset != null) {
            if (BlockMenuPreset.isUniversalInventory(id)) {
                // A new (empty) universal inventory saves itself: never do that before the stored ones were loaded
                if (universalInventoriesLoaded) {
                    Slimefun.getRegistry().getUniversalInventories().computeIfAbsent(id, key -> new UniversalBlockMenu(preset));
                }
            } else if (!storage.hasInventory(l)) {
                // All saved inventories of this world were loaded with it, so this block has none yet
                storage.loadInventory(l, preset);
            }
        }

        persistBlock(storage, l, structural);

        if (updateTicker && id != null) {
            SlimefunItem item = SlimefunItem.getById(id);

            if (item != null
                && l.getWorld() != null
                && item.isTicking()
                && !item.isDisabledIn(l.getWorld())
            ) {
                Slimefun.getTickerTask().enableTicker(l);
            }
        }
    }

    /**
     * Queues the current state of the given {@link Location} for the database: an upsert if it holds a
     * Slimefun block, otherwise a delete. The JSON is a snapshot taken now, so this is safe on any thread.
     *
     * @param storage
     *            The {@link BlockStorage} of the {@link Location}'s {@link World}
     * @param l
     *            The {@link Location}
     * @param structural
     *            Whether the change must be written soon (placed, moved, removed or id changed) rather
     *            than with the periodic flush
     */
    private static void persistBlock(BlockStorage storage, Location l, boolean structural) {
        BlockStorageWriteQueue writeQueue = getWriteQueue();

        if (writeQueue == null) {
            return;
        }

        BlockKey key = toBlockKey(l);

        synchronized (persistLock(key)) {
            Config cfg = storage.storage.get(l);
            String id = cfg == null ? null : cfg.getString("id");

            if (id != null) {
                String json = serializeBlockInfo(cfg);

                if (json != null) {
                    writeQueue.queueBlockUpsert(key, id, json, structural);
                }
            } else if (structural) {
                /*
                 * No Slimefun block (anymore). Volatile writes to such a location (e.g. a charge for a
                 * block that was just broken) change nothing: the change that removed the block queued
                 * the delete.
                 */
                writeQueue.queueBlockDelete(key);
            }
        }
    }

    public static void setBlockInfo(Block b, String json, boolean updateTicker) {
        setBlockInfo(b.getLocation(), json, updateTicker);
    }

    public static void setBlockInfo(Location l, String json, boolean updateTicker) {
        Config blockInfo = json == null ? new BlockInfoConfig() : parseBlockInfo(l, json);

        if (blockInfo == null) {
            return;
        }

        setBlockInfo(l, blockInfo, updateTicker, true);
    }

    public static void clearBlockInfo(Block block) {
        clearBlockInfo(block.getLocation());
    }

    public static void clearBlockInfo(Location l) {
        clearBlockInfo(l, true);
    }

    public static void clearBlockInfo(Block b, boolean destroy) {
        clearBlockInfo(b.getLocation(), destroy);
    }

    public static void clearBlockInfo(Location l, boolean destroy) {
        Slimefun.getTickerTask().queueDelete(l, destroy);
    }

    public static void clearAllBlockInfoAtChunk(Chunk chunk, boolean destroy) {
        clearAllBlockInfoAtChunk(chunk.getWorld(), chunk.getX(), chunk.getZ(), destroy);
    }

    public static void clearAllBlockInfoAtChunk(World world, int chunkX, int chunkZ, boolean destroy) {
        BlockStorage blockStorage = getStorage(world);
        if (blockStorage == null) {
            return;
        }
        Map<Location, Boolean> toClear = new HashMap<>();
        // Unsafe: get raw storage for this world
        for (Location location : blockStorage.storage.keySet()) {
            if (location.getBlockX() >> 4 == chunkX && location.getBlockZ() >> 4 == chunkZ) {
                toClear.put(location, destroy);
            }
        }
        Slimefun.getTickerTask().queueDelete(toClear);
    }

    /**
     * <strong>Do not call this method!</strong>.
     * This method is used for internal purposes only.
     * 
     * @param l
     *            The {@link Location}
     * @param destroy
     *            Whether to completely destroy the block data
     */
    public static void deleteLocationInfoUnsafely(Location l, boolean destroy) {
        BlockStorage storage = getStorage(l.getWorld());

        if (storage == null) {
            throw new IllegalStateException("World \"" + l.getWorld().getName() + "\" seems to have been deleted. Do not call unsafe methods directly!");
        }

        if (hasBlockInfo(l)) {
            storage.storage.remove(l);
            persistBlock(storage, l, true);
        }

        if (destroy) {
            if (storage.hasInventory(l)) {
                storage.clearInventory(l);
            }

            BlockStorageWriteQueue writeQueue = getWriteQueue();

            if (writeQueue != null) {
                writeQueue.queueInventoryDelete(toBlockKey(l));
            }

            UniversalBlockMenu universalInventory = getUniversalInventory(l);

            if (universalInventory != null) {
                universalInventory.close();
                universalInventory.save();
            }

            Slimefun.getTickerTask().disableTicker(l);
        }
    }

    @ParametersAreNonnullByDefault
    public static void moveBlockInfo(Location from, Location to) {
        Slimefun.getTickerTask().queueMove(from, to);
    }

    /**
     * <strong>Do not call this method!</strong>.
     * This method is used for internal purposes only.
     * 
     * @param from
     *            The origin {@link Location}
     * @param to
     *            The destination {@link Location}
     */
    @ParametersAreNonnullByDefault
    public static void moveLocationInfoUnsafely(Location from, Location to) {
        if (!hasBlockInfo(from)) {
            return;
        }

        BlockStorage storage = getStorage(from.getWorld());
        Config previousData = getLocationInfo(from);
        setBlockInfo(to, previousData, true, true);

        if (storage.inventories.containsKey(from)) {
            BlockMenu menu = storage.inventories.get(from);
            storage.inventories.put(to, menu);
            storage.clearInventory(from);
            menu.move(to);
        }

        storage.storage.remove(from);
        persistBlock(storage, from, true);

        Slimefun.getTickerTask().disableTicker(from);
    }

    @Nullable
    public static SlimefunItem check(@Nonnull Block b) {
        String id = checkID(b);
        return id == null ? null : SlimefunItem.getById(id);
    }

    @Nullable
    public static SlimefunItem check(@Nonnull Location l) {
        String id = checkID(l);
        return id == null ? null : SlimefunItem.getById(id);
    }

    public static boolean check(Block block, String slimefunItem) {
        String id = checkID(block);
        return id != null && id.equals(slimefunItem);
    }

    @Nullable
    public static String checkID(@Nonnull Block b) {
        // Only access the BlockState when on the main thread
        if (Bukkit.isPrimaryThread() && Slimefun.getBlockDataService().isTileEntity(b.getType())) {
            Optional<String> blockData = Slimefun.getBlockDataService().getBlockData(b);

            if (blockData.isPresent()) {
                return blockData.get();
            }
        }

        return checkID(b.getLocation());
    }

    @Nullable
    public static String checkID(@Nonnull Location l) {
        return getLocationInfo(l, "id");
    }

    public static boolean check(@Nonnull Location l, @Nullable String slimefunItem) {
        if (slimefunItem == null) {
            return false;
        }

        String id = checkID(l);
        return id != null && id.equals(slimefunItem);
    }

    public static boolean isWorldLoaded(@Nonnull World world) {
        return Slimefun.getRegistry().getWorlds().containsKey(world.getName());
    }

    public BlockMenu loadInventory(Location l, BlockMenuPreset preset) {
        if (preset == null) {
            return null;
        }

        BlockMenu menu = new BlockMenu(preset, l);
        inventories.put(l, menu);
        return menu;
    }

    /**
     * Reload a BlockMenu based on the preset. This method is solely for if you wish to reload
     * based on data from the preset.
     *
     * @param l
     *            The location of the Block.
     */
    public void reloadInventory(Location l) {
        BlockMenu menu = this.inventories.get(l);

        if (menu != null) {
            menu.reload();
        }
    }

    public void clearInventory(Location l) {
        BlockMenu menu = getInventory(l);

        if (menu != null) {
            for (HumanEntity human : new ArrayList<>(menu.toInventory().getViewers())) {
                // Prevents "java.lang.IllegalStateException: Asynchronous entity add!"
                // when closing the inventory while holding an item
                Slimefun.runSync(human::closeInventory);
            }

            inventories.get(l).delete(l);
            inventories.remove(l);
        }
    }

    public boolean hasInventory(Location l) {
        return inventories.containsKey(l);
    }

    /**
     * <strong>Do not call this method!</strong>
     * This method is used for internal purposes only: it checks whether the given {@link BlockMenu} is
     * (still) the inventory at the given {@link Location}, without creating one.
     *
     * @param l
     *            The {@link Location}
     * @param menu
     *            The {@link BlockMenu}
     *
     * @return Whether this exact {@link BlockMenu} is registered at that {@link Location}
     */
    public static boolean isInventoryAt(@Nonnull Location l, @Nonnull BlockMenu menu) {
        // Compared by block, so a Location with a yaw, pitch or fractional coordinates still matches
        Location own = menu.getLocation();

        if (own == null || own.getWorld() == null || l.getWorld() == null
            || !own.getWorld().getName().equals(l.getWorld().getName())
            || own.getBlockX() != l.getBlockX() || own.getBlockY() != l.getBlockY() || own.getBlockZ() != l.getBlockZ()) {
            return false;
        }

        BlockStorage storage = getStorage(own.getWorld());
        return storage != null && storage.inventories.get(own) == menu;
    }

    public static boolean hasUniversalInventory(String id) {
        return Slimefun.getRegistry().getUniversalInventories().containsKey(id);
    }

    public static UniversalBlockMenu getUniversalInventory(Block block) {
        return getUniversalInventory(block.getLocation());
    }

    public static UniversalBlockMenu getUniversalInventory(Location l) {
        String id = checkID(l);
        return id == null ? null : getUniversalInventory(id);
    }

    public static UniversalBlockMenu getUniversalInventory(String id) {
        return Slimefun.getRegistry().getUniversalInventories().get(id);
    }

    public static BlockMenu getInventory(Block b) {
        return getInventory(b.getLocation());
    }

    public static boolean hasInventory(Block b) {
        BlockStorage storage = getStorage(b.getWorld());

        if (storage == null) {
            return false;
        } else {
            return storage.hasInventory(b.getLocation());
        }
    }

    public static BlockMenu getInventory(Location l) {
        BlockStorage storage = getStorage(l.getWorld());

        if (storage == null) {
            return null;
        }

        BlockMenu menu = storage.inventories.get(l);

        if (menu != null) {
            return menu;
        } else {
            return storage.loadInventory(l, BlockMenuPreset.getPreset(checkID(l)));
        }
    }

    public static Config getChunkInfo(World world, int x, int z) {
        try {
            if (!isWorldLoaded(world)) {
                return emptyBlockData;
            }

            String key = serializeChunk(world, x, z);
            BlockInfoConfig cfg = Slimefun.getRegistry().getChunks().get(key);

            if (cfg == null) {
                cfg = new BlockInfoConfig();
                Slimefun.getRegistry().getChunks().put(key, cfg);
            }

            return cfg;
        } catch (Exception e) {
            Slimefun.logger().log(Level.SEVERE, e, () -> "Failed to parse ChunkInfo for Slimefun " + Slimefun.getVersion());
            return emptyBlockData;
        }
    }

    public static void setChunkInfo(World world, int x, int z, String key, String value) {
        if (!isWorldLoaded(world)) {
            /*
             * The stored chunk data of this world was not loaded: a new entry with only this key would
             * replace all the other stored keys of that chunk.
             */
            Slimefun.logger().warning("Could not set Chunk info for non-registered World '" + world.getName() + "'. Is some plugin trying to store data in a fake world?");
            return;
        }

        String serializedChunk = serializeChunk(world, x, z);
        BlockInfoConfig cfg = Slimefun.getRegistry().getChunks().computeIfAbsent(serializedChunk, k -> new BlockInfoConfig());
        cfg.setValue(key, value);

        persistChunk(world, x, z);
    }

    private static void persistChunk(World world, int x, int z) {
        BlockStorageWriteQueue writeQueue = getWriteQueue();

        if (writeQueue == null) {
            return;
        }

        ChunkKey key = new ChunkKey(world.getName(), x, z);

        synchronized (persistLock(key)) {
            BlockInfoConfig cfg = Slimefun.getRegistry().getChunks().get(serializeChunk(world, x, z));

            // Saving empty chunk data is pointless
            if (cfg == null || cfg.getKeys().isEmpty()) {
                writeQueue.queueChunkDelete(key);
            } else {
                writeQueue.queueChunkUpsert(key, cfg.toJSON());
            }
        }
    }

    public static boolean hasChunkInfo(World world, int x, int z) {
        String serializedChunk = serializeChunk(world, x, z);
        return Slimefun.getRegistry().getChunks().containsKey(serializedChunk);
    }

    public static String getChunkInfo(World world, int x, int z, String key) {
        return getChunkInfo(world, x, z).getString(key);
    }

    public static String getBlockInfoAsJson(Block block) {
        return getBlockInfoAsJson(block.getLocation());
    }

    public static String getBlockInfoAsJson(Location l) {
        return serializeBlockInfo(getLocationInfo(l));
    }

    public boolean hasUniversalInventory(Block block) {
        return hasUniversalInventory(block.getLocation());
    }

    public boolean hasUniversalInventory(Location l) {
        String id = checkID(l);
        return id != null && hasUniversalInventory(id);
    }
}
